"""Creates a deterministic, isolated STAVE_DATA_DIR fixture for RAM benchmarks.

Uses only Python stdlib so it runs reproducibly on Windows without extra deps.
"""

from __future__ import annotations

import hashlib
import json
import math
import os
import shutil
import sqlite3
import struct
import sys
import time
import wave
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")

SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS tracks (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    album TEXT NOT NULL DEFAULT '',
    cover_url TEXT NOT NULL DEFAULT '',
    duration_seconds INTEGER NOT NULL DEFAULT 0,
    album_id TEXT,
    artist_id TEXT,
    added_at INTEGER NOT NULL DEFAULT 0,
    is_local INTEGER NOT NULL DEFAULT 0,
    replaygain_db REAL,
    extra_json TEXT
);
CREATE TABLE IF NOT EXISTS liked_tracks (
    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
    liked_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS playlists (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    cover_url TEXT NOT NULL DEFAULT '',
    custom_cover_url TEXT,
    is_public INTEGER NOT NULL DEFAULT 1,
    featured_artists TEXT NOT NULL DEFAULT '',
    updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS playlist_tracks (
    playlist_id TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
    track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
    position INTEGER NOT NULL,
    added_at INTEGER NOT NULL,
    PRIMARY KEY (playlist_id, track_id)
);
CREATE INDEX IF NOT EXISTS idx_playlist_tracks_pos ON playlist_tracks(playlist_id, position);
CREATE TABLE IF NOT EXISTS recently_played (
    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
    played_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS local_folders (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    path TEXT NOT NULL UNIQUE,
    canonical_path TEXT NOT NULL UNIQUE,
    added_at INTEGER NOT NULL,
    last_scanned_at INTEGER
);
CREATE TABLE IF NOT EXISTS local_files_index (
    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
    folder_id INTEGER NOT NULL REFERENCES local_folders(id) ON DELETE CASCADE,
    canonical_path TEXT NOT NULL UNIQUE,
    modified_unix_ms INTEGER NOT NULL,
    file_size_bytes INTEGER NOT NULL,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    title_norm TEXT NOT NULL DEFAULT '',
    artist_norm TEXT NOT NULL DEFAULT '',
    cover_path TEXT,
    replaygain_db REAL,
    missing_since INTEGER
);
CREATE TABLE IF NOT EXISTS saved_albums (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    cover_url TEXT NOT NULL DEFAULT '',
    release_year TEXT NOT NULL DEFAULT '',
    record_type TEXT NOT NULL DEFAULT 'album',
    tracks_json TEXT NOT NULL DEFAULT '[]',
    extra_json TEXT,
    saved_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS kv_meta (
    key TEXT PRIMARY KEY,
    value_json TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS listening_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    track_id TEXT NOT NULL,
    artist TEXT NOT NULL,
    title TEXT NOT NULL,
    album TEXT NOT NULL DEFAULT '',
    cover_url TEXT NOT NULL DEFAULT '',
    duration_seconds INTEGER NOT NULL DEFAULT 0,
    listened_seconds INTEGER NOT NULL DEFAULT 0,
    event_type TEXT NOT NULL,
    played_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_listening_events_played_at ON listening_events(played_at);
CREATE INDEX IF NOT EXISTS idx_listening_events_track_id ON listening_events(track_id);
CREATE TABLE IF NOT EXISTS downloaded_tracks (
    track_id TEXT PRIMARY KEY,
    file_path TEXT NOT NULL,
    content_type TEXT NOT NULL,
    bytes INTEGER NOT NULL DEFAULT 0,
    downloaded_at INTEGER NOT NULL,
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    album TEXT NOT NULL DEFAULT '',
    cover_url TEXT NOT NULL DEFAULT '',
    duration_seconds INTEGER NOT NULL DEFAULT 0,
    album_id TEXT,
    artist_id TEXT,
    is_local INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS followed_artists (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    image_url TEXT NOT NULL DEFAULT '',
    fan_count INTEGER NOT NULL DEFAULT 0,
    monthly_listeners TEXT NOT NULL DEFAULT '',
    followed_at INTEGER NOT NULL
);
"""


def write_bench_wav(path: Path, duration_sec: int = 90, sample_rate: int = 48_000) -> None:
    """Writes a pleasant low-amplitude stereo harmonic pad WAV (deterministic)."""
    path.parent.mkdir(parents=True, exist_ok=True)
    chunk_frames = 4096
    total_frames = duration_sec * sample_rate
    freqs = (220.0, 277.18, 329.63, 440.0)
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        frame_idx = 0
        while frame_idx < total_frames:
            n = min(chunk_frames, total_frames - frame_idx)
            buf = bytearray(n * 4)
            for i in range(n):
                t = (frame_idx + i) / sample_rate
                env = 0.75 + 0.25 * math.sin(2.0 * math.pi * 0.5 * t)
                l = 0.0
                r = 0.0
                for k, f in enumerate(freqs):
                    val = math.sin(2.0 * math.pi * f * t)
                    if k % 2 == 0:
                        l += val
                    else:
                        r += val
                sl = int(max(-1.0, min(1.0, l * 0.14 * env)) * 32767)
                sr = int(max(-1.0, min(1.0, r * 0.14 * env)) * 32767)
                struct.pack_into("<hh", buf, i * 4, sl, sr)
            wf.writeframesraw(buf)
            frame_idx += n


def compute_local_id(canonical_path: str) -> str:
    norm = canonical_path
    if os.name == "nt" and norm.startswith("\\\\?\\") and len(norm) >= 6 and norm[5] == ":":
        norm = norm[4:]
    digest = hashlib.sha256(norm.encode("utf-8")).hexdigest()[:16]
    return f"local_{digest}"


def main() -> None:
    base_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent / "bench_data"
    if base_dir.exists():
        # Preserve only if exact wav exists and DB will be cleanly recreated
        for sub in ("stave_library.sqlite3", "stave_library.sqlite3-wal", "stave_library.sqlite3-shm"):
            p = base_dir / sub
            if p.exists():
                p.unlink()
    base_dir.mkdir(parents=True, exist_ok=True)
    for d in ("local_covers", "backup_media", "downloads", "music"):
        (base_dir / d).mkdir(exist_ok=True)

    wav_path = (base_dir / "music" / "bench_track.wav").resolve()
    if not wav_path.exists() or wav_path.stat().st_size < 1_000_000:
        write_bench_wav(wav_path, duration_sec=90, sample_rate=48_000)

    folder_path = str((base_dir / "music").resolve())
    file_path = str(wav_path)
    st = wav_path.stat()
    now_ms = int(time.time() * 1000)
    track_id = compute_local_id(file_path)

    # Window geometry matching the design spec baseline (1120x740)
    (base_dir / "window_state.json").write_text(
        json.dumps({"width": 1120, "height": 740, "x": 100, "y": 80, "maximized": False}, indent=2),
        encoding="utf-8",
    )

    db_path = base_dir / "stave_library.sqlite3"
    conn = sqlite3.connect(str(db_path))
    conn.execute("PRAGMA journal_mode = WAL;")
    conn.execute("PRAGMA foreign_keys = ON;")
    conn.executescript(SCHEMA_SQL)
    conn.execute("PRAGMA user_version = 3;")

    # Local folder + bench track
    conn.execute(
        "INSERT INTO local_folders (path, canonical_path, added_at, last_scanned_at) VALUES (?, ?, ?, ?)",
        (folder_path, folder_path, now_ms, now_ms),
    )
    folder_id = conn.execute("SELECT id FROM local_folders WHERE canonical_path = ?", (folder_path,)).fetchone()[0]

    bench_track = {
        "id": track_id,
        "title": "Bench Harmonic Pad",
        "artist": "Stave Bench",
        "album": "RAM Protocol v1",
        "coverUrl": "",
        "durationSeconds": 90,
        "albumId": None,
        "artistId": None,
        "isLiked": True,
        "streamUrl": None,
        "addedAt": now_ms,
    }
    conn.execute(
        """INSERT INTO tracks (id, title, artist, album, cover_url, duration_seconds, album_id, artist_id, added_at, is_local, replaygain_db)
           VALUES (?, ?, ?, ?, '', 90, NULL, NULL, ?, 1, 0.0)""",
        (track_id, bench_track["title"], bench_track["artist"], bench_track["album"], now_ms),
    )
    conn.execute(
        """INSERT INTO local_files_index (track_id, folder_id, canonical_path, modified_unix_ms, file_size_bytes, duration_ms, title_norm, artist_norm, cover_path, replaygain_db, missing_since)
           VALUES (?, ?, ?, ?, ?, 90000, 'bench harmonic pad', 'stave bench', NULL, 0.0, NULL)""",
        (track_id, folder_id, file_path, int(st.st_mtime * 1000), st.st_size),
    )
    conn.execute("INSERT INTO liked_tracks (track_id, liked_at) VALUES (?, ?)", (track_id, now_ms))
    conn.execute("INSERT INTO recently_played (track_id, played_at) VALUES (?, ?)", (track_id, now_ms))

    # Fixed realistic library rows: 99 more liked tracks (100 total), 5 playlists, 20 recently played
    extra_ids: list[str] = []
    for i in range(1, 100):
        tid = f"dz_bench_{i:04d}"
        extra_ids.append(tid)
        ts = now_ms - i * 1000
        conn.execute(
            """INSERT INTO tracks (id, title, artist, album, cover_url, duration_seconds, album_id, artist_id, added_at, is_local)
               VALUES (?, ?, ?, ?, '', ?, ?, ?, ?, 0)""",
            (
                tid,
                f"Benchmark Track {i:02d}",
                f"Artist {(i % 12) + 1:02d}",
                f"Album {(i % 8) + 1:02d}",
                180 + (i % 60),
                f"alb_{(i % 8) + 1:02d}",
                f"art_{(i % 12) + 1:02d}",
                ts,
            ),
        )
        conn.execute("INSERT INTO liked_tracks (track_id, liked_at) VALUES (?, ?)", (tid, ts))
        if i < 20:
            conn.execute("INSERT INTO recently_played (track_id, played_at) VALUES (?, ?)", (tid, ts))

    for p in range(1, 6):
        pid = f"pl_bench_{p:02d}"
        conn.execute(
            "INSERT INTO playlists (id, title, description, cover_url, is_public, featured_artists, updated_at) VALUES (?, ?, ?, '', 1, '', ?)",
            (pid, f"Playlist Bench {p}", "Fixture RAM benchmark", now_ms - p * 5000),
        )
        start = (p - 1) * 18
        for pos, tid in enumerate(extra_ids[start : start + 18]):
            conn.execute(
                "INSERT INTO playlist_tracks (playlist_id, track_id, position, added_at) VALUES (?, ?, ?, ?)",
                (pid, tid, pos, now_ms - pos * 100),
            )

    settings = {
        "theme": "dark",
        "loudnessEnabled": True,
        "eqEnabled": True,
        "eqGains": [2.0, 0.5, 0.0, 1.0, 2.5],
        "bassBoostDb": 2.0,
        "volume": 0.05,
        "audioQuality": "auto",
        "playbackRate": 1.0,
        "shuffleEnabled": False,
        "repeatMode": "one",
        "autoplayEnabled": False,
        "closeToTray": True,
        "discordRpcEnabled": False,
    }
    conn.execute(
        "INSERT OR REPLACE INTO kv_meta (key, value_json, updated_at) VALUES (?, ?, ?)",
        ("desktop_settings", json.dumps(settings), now_ms),
    )

    session = {
        "queue": [bench_track],
        "currentIndex": 0,
        "positionSeconds": 0.0,
    }
    conn.execute(
        "INSERT OR REPLACE INTO kv_meta (key, value_json, updated_at) VALUES (?, ?, ?)",
        ("playback_session", json.dumps(session), now_ms),
    )

    conn.commit()
    conn.execute("PRAGMA wal_checkpoint(TRUNCATE);")
    conn.close()

    print(
        json.dumps(
            {
                "dataDir": str(base_dir.resolve()),
                "benchTrackId": track_id,
                "wavPath": file_path,
                "wavBytes": st.st_size,
                "likedCount": 100,
                "playlistCount": 5,
                "recentlyPlayedCount": 20,
            },
            indent=2,
        )
    )


if __name__ == "__main__":
    main()
