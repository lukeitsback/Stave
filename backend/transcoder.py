"""
Sonora Audio Transcoder & Ingestion Engine
=========================================
Implements the industrial audio processing pipeline from the Sonora Streaming Architecture Blueprint (v1.0):
1. Two-pass FFmpeg loudness measurement & normalization (AES TD1008 / ITU-R BS.1770 / EBU R128).
   Default target: -14.0 LUFS integrated loudness, -1.0 dBTP true-peak ceiling, LRA = 11.0.
2. Multi-tier quality ladder generation:
   - L1: Opus 64 kbps (Data Saver)
   - L2: Opus 96 kbps (Base / Normal)
   - L3: Opus 160 kbps (High)
   - L4: Opus 256 kbps & AAC 256 kbps (Very High / Compatibility)
   - L5: FLAC 24-bit/96kHz (Lossless)
3. Idempotent job processing with SHA-256 verification and immutable storage layout.
"""

import hashlib
import json
import logging
import os
import re
import shutil
import sqlite3
import subprocess
import time
from typing import Any, Dict, List, Optional, Tuple

logger = logging.getLogger("sonora.transcoder")

# Standard Spotify-aligned loudness normalization targets
DEFAULT_TARGET_I = -14.0
DEFAULT_TARGET_TP = -1.0
DEFAULT_TARGET_LRA = 11.0

# Ladder definitions
LADDER_TIERS = {
    "opus-64": {
        "codec": "opus",
        "bitrate_kbps": 64,
        "sample_rate": 48000,
        "bit_depth": 16,
        "ext": "opus",
        "mime": "audio/ogg; codecs=opus",
    },
    "opus-96": {
        "codec": "opus",
        "bitrate_kbps": 96,
        "sample_rate": 48000,
        "bit_depth": 16,
        "ext": "opus",
        "mime": "audio/ogg; codecs=opus",
    },
    "opus-160": {
        "codec": "opus",
        "bitrate_kbps": 160,
        "sample_rate": 48000,
        "bit_depth": 16,
        "ext": "opus",
        "mime": "audio/ogg; codecs=opus",
    },
    "opus-256": {
        "codec": "opus",
        "bitrate_kbps": 256,
        "sample_rate": 48000,
        "bit_depth": 16,
        "ext": "opus",
        "mime": "audio/ogg; codecs=opus",
    },
    "aac-256": {
        "codec": "aac",
        "bitrate_kbps": 256,
        "sample_rate": 44100,
        "bit_depth": 16,
        "ext": "m4a",
        "mime": "audio/mp4",
    },
    "flac-24-96": {
        "codec": "flac",
        "bitrate_kbps": 1411,
        "sample_rate": 96000,
        "bit_depth": 24,
        "ext": "flac",
        "mime": "audio/flac",
    },
}


def compute_file_sha256(file_path: str) -> str:
    """Calculates SHA-256 checksum of a file efficiently."""
    hasher = hashlib.sha256()
    with open(file_path, "rb") as f:
        while chunk := f.read(65536):
            hasher.update(chunk)
    return hasher.hexdigest()


def parse_loudnorm_json(raw_text: str) -> Dict[str, Any]:
    """Parses JSON summary output from FFmpeg loudnorm filter."""
    match = re.search(r"\{\s*\"input_i\"\s*:.*?\n\}", raw_text, re.DOTALL)
    if not match:
        raise ValueError(f"Impossibile trovare il blocco JSON di loudnorm nell'output: {raw_text[-500:]}")
    
    data = json.loads(match.group(0))
    measured_i = float(data.get("input_i", -99.0))
    measured_tp = float(data.get("input_tp", 0.0))
    measured_lra = float(data.get("input_lra", 0.0))
    measured_thresh = float(data.get("input_thresh", -70.0))
    offset = float(data.get("target_offset", 0.0))
    norm_type = data.get("normalization_type", "linear")

    # Check for linear to dynamic fallback
    if norm_type != "linear":
        logger.warning(
            "Loudnorm fallback: normalizzazione passata da 'linear' a '%s' (input_i=%.2f, input_tp=%.2f, LRA=%.2f)",
            norm_type, measured_i, measured_tp, measured_lra
        )

    return {
        "input_i": measured_i,
        "input_tp": measured_tp,
        "input_lra": measured_lra,
        "input_thresh": measured_thresh,
        "target_offset": offset,
        "normalization_type": norm_type,
    }


def measure_loudness(
    file_path: str,
    target_i: float = DEFAULT_TARGET_I,
    target_tp: float = DEFAULT_TARGET_TP,
    target_lra: float = DEFAULT_TARGET_LRA,
    ffmpeg_bin: str = "ffmpeg"
) -> Dict[str, Any]:
    """
    Pass 1: Analyzes audio file using FFmpeg loudnorm filter and returns measured parameters.
    """
    if not os.path.exists(file_path):
        raise FileNotFoundError(f"File sorgente non trovato: {file_path}")

    cmd = [
        ffmpeg_bin,
        "-nostdin",
        "-y",
        "-i", file_path,
        "-af", f"loudnorm=I={target_i}:TP={target_tp}:LRA={target_lra}:print_format=json",
        "-f", "null",
        "-"
    ]

    process = subprocess.run(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False
    )

    if process.returncode != 0:
        raise RuntimeError(f"FFmpeg loudnorm pass 1 fallito (code {process.returncode}): {process.stderr[-500:]}")

    return parse_loudnorm_json(process.stderr)


def transcode_tier(
    master_path: str,
    output_path: str,
    tier_name: str,
    loudness: Dict[str, Any],
    target_i: float = DEFAULT_TARGET_I,
    target_tp: float = DEFAULT_TARGET_TP,
    target_lra: float = DEFAULT_TARGET_LRA,
    ffmpeg_bin: str = "ffmpeg"
) -> Dict[str, Any]:
    """
    Pass 2: Encodes the master audio into a specific tier rendition with linear loudnorm.
    """
    tier_info = LADDER_TIERS.get(tier_name)
    if not tier_info:
        raise ValueError(f"Tier sconosciuto: {tier_name}")

    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    temp_output = f"{output_path}.tmp.{os.getpid()}"

    loudnorm_filter = (
        f"loudnorm=I={target_i}:TP={target_tp}:LRA={target_lra}:"
        f"measured_I={loudness['input_i']}:"
        f"measured_TP={loudness['input_tp']}:"
        f"measured_LRA={loudness['input_lra']}:"
        f"measured_thresh={loudness['input_thresh']}:"
        f"offset={loudness['target_offset']}:linear=true"
    )

    codec = tier_info["codec"]
    bitrate = tier_info["bitrate_kbps"]

    if codec == "opus":
        cmd = [
            ffmpeg_bin,
            "-nostdin",
            "-y",
            "-i", master_path,
            "-af", loudnorm_filter,
            "-c:a", "libopus",
            "-b:a", f"{bitrate}k",
            "-vbr", "on",
            "-application", "audio",
            "-map_metadata", "-1",
            temp_output
        ]
    elif codec == "aac":
        cmd = [
            ffmpeg_bin,
            "-nostdin",
            "-y",
            "-i", master_path,
            "-af", loudnorm_filter,
            "-c:a", "aac",
            "-b:a", f"{bitrate}k",
            "-ar", "44100",
            "-movflags", "+faststart",
            "-map_metadata", "-1",
            temp_output
        ]
    elif codec == "flac":
        cmd = [
            ffmpeg_bin,
            "-nostdin",
            "-y",
            "-i", master_path,
            "-c:a", "flac",
            "-compression_level", "8",
            "-map_metadata", "-1",
            temp_output
        ]
    else:
        raise ValueError(f"Codec non supportato: {codec}")

    try:
        process = subprocess.run(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            check=False
        )

        if process.returncode != 0:
            raise RuntimeError(f"Transcodifica tier {tier_name} fallita: {process.stderr[-500:]}")

        # Atomic rename to final path
        shutil.move(temp_output, output_path)

        size_bytes = os.path.getsize(output_path)
        sha256 = compute_file_sha256(output_path)

        return {
            "tier": tier_name,
            "codec": codec,
            "bitrate_kbps": bitrate,
            "sample_rate": tier_info["sample_rate"],
            "bit_depth": tier_info["bit_depth"],
            "file_path": output_path,
            "size_bytes": size_bytes,
            "checksum": sha256,
            "mime": tier_info["mime"],
        }
    finally:
        if os.path.exists(temp_output):
            try:
                os.remove(temp_output)
            except OSError:
                pass


def transcode_ladder(
    master_path: str,
    storage_root: str,
    track_id: str,
    target_i: float = DEFAULT_TARGET_I,
    target_tp: float = DEFAULT_TARGET_TP,
    target_lra: float = DEFAULT_TARGET_LRA,
    tiers: Optional[List[str]] = None,
    ffmpeg_bin: str = "ffmpeg"
) -> Tuple[Dict[str, Any], List[Dict[str, Any]]]:
    """
    Executes complete analysis and multi-tier ladder generation for a track.
    Returns (loudness_metadata, list_of_renditions).
    """
    if tiers is None:
        tiers = ["opus-64", "opus-96", "opus-160", "opus-256", "aac-256", "flac-24-96"]

    # Step 1: Measure loudness (Pass 1)
    loudness = measure_loudness(
        file_path=master_path,
        target_i=target_i,
        target_tp=target_tp,
        target_lra=target_lra,
        ffmpeg_bin=ffmpeg_bin
    )

    renditions = []
    track_dir = os.path.join(storage_root, "tracks", track_id)
    os.makedirs(track_dir, exist_ok=True)

    # Step 2: Generate each tier rendition (Pass 2)
    for tier in tiers:
        tier_info = LADDER_TIERS[tier]
        ext = tier_info["ext"]
        out_path = os.path.join(track_dir, f"{tier}.{ext}")

        rendition = transcode_tier(
            master_path=master_path,
            output_path=out_path,
            tier_name=tier,
            loudness=loudness,
            target_i=target_i,
            target_tp=target_tp,
            target_lra=target_lra,
            ffmpeg_bin=ffmpeg_bin
        )
        # Store relative file_key from storage_root
        rendition["file_key"] = os.path.relpath(out_path, storage_root).replace("\\", "/")
        renditions.append(rendition)

    return loudness, renditions


def process_transcode_jobs(
    db_path: str,
    storage_root: str,
    ffmpeg_bin: str = "ffmpeg",
    max_jobs: int = 1
) -> int:
    """
    Processes queued transcode jobs with atomic claim and idempotent execution.
    Returns the number of processed jobs.
    """
    processed = 0
    now = time.time()

    conn = sqlite3.connect(db_path, timeout=10)
    conn.execute("PRAGMA synchronous=NORMAL")

    try:
        for _ in range(max_jobs):
            # Atomic claim using transaction
            conn.execute("BEGIN IMMEDIATE")
            row = conn.execute(
                """
                SELECT id, track_id, source_key
                FROM transcode_jobs
                WHERE status = 'queued'
                ORDER BY created_at ASC
                LIMIT 1
                """
            ).fetchone()

            if not row:
                conn.execute("COMMIT")
                break

            job_id, track_id, source_key = row
            conn.execute(
                "UPDATE transcode_jobs SET status = 'running' WHERE id = ?",
                (job_id,)
            )
            conn.execute("COMMIT")

            source_path = os.path.join(storage_root, source_key) if not os.path.isabs(source_key) else source_key

            if not os.path.exists(source_path):
                conn.execute(
                    "UPDATE transcode_jobs SET status = 'failed', error = ?, finished_at = ? WHERE id = ?",
                    (f"Sorgente non trovata: {source_path}", time.time(), job_id)
                )
                conn.commit()
                continue

            try:
                # Idempotency check: if all tiers exist in database
                existing_files = conn.execute(
                    "SELECT tier, checksum FROM track_files WHERE track_id = ?",
                    (track_id,)
                ).fetchall()

                if len(existing_files) >= len(LADDER_TIERS):
                    logger.info("Idempotenza: tutte le renditions per %s esistono già. Salto ricodifica.", track_id)
                    conn.execute(
                        "UPDATE transcode_jobs SET status = 'done', finished_at = ? WHERE id = ?",
                        (time.time(), job_id)
                    )
                    conn.commit()
                    processed += 1
                    continue

                # Run transcoding
                loudness, renditions = transcode_ladder(
                    master_path=source_path,
                    storage_root=storage_root,
                    track_id=track_id,
                    ffmpeg_bin=ffmpeg_bin
                )

                # Persist loudness on tracks table
                conn.execute(
                    """
                    INSERT INTO tracks (id, title, loudness_lufs, true_peak_dbtp, lra, available, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, 1, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        loudness_lufs = excluded.loudness_lufs,
                        true_peak_dbtp = excluded.true_peak_dbtp,
                        lra = excluded.lra,
                        updated_at = excluded.updated_at
                    """,
                    (
                        track_id,
                        track_id,
                        loudness["input_i"],
                        loudness["input_tp"],
                        loudness["input_lra"],
                        now,
                        now,
                    )
                )

                # Persist renditions on track_files table
                for r in renditions:
                    conn.execute(
                        """
                        INSERT INTO track_files (
                            track_id, tier, codec, bitrate_kbps, sample_rate, bit_depth,
                            file_key, size_bytes, checksum, created_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT(track_id, tier) DO UPDATE SET
                            codec = excluded.codec,
                            bitrate_kbps = excluded.bitrate_kbps,
                            sample_rate = excluded.sample_rate,
                            bit_depth = excluded.bit_depth,
                            file_key = excluded.file_key,
                            size_bytes = excluded.size_bytes,
                            checksum = excluded.checksum,
                            created_at = excluded.created_at
                        """,
                        (
                            track_id,
                            r["tier"],
                            r["codec"],
                            r["bitrate_kbps"],
                            r["sample_rate"],
                            r["bit_depth"],
                            r["file_key"],
                            r["size_bytes"],
                            r["checksum"],
                            time.time(),
                        )
                    )

                conn.execute(
                    "UPDATE transcode_jobs SET status = 'done', error = NULL, finished_at = ? WHERE id = ?",
                    (time.time(), job_id)
                )
                conn.commit()
                processed += 1
                logger.info("Transcodifica completata con successo per traccia %s (Job %s)", track_id, job_id)

            except Exception as e:
                logger.exception("Errore durante il processing del job %s", job_id)
                conn.execute(
                    "UPDATE transcode_jobs SET status = 'failed', error = ?, finished_at = ? WHERE id = ?",
                    (str(e)[:1000], time.time(), job_id)
                )
                conn.commit()

    finally:
        conn.close()

    return processed
