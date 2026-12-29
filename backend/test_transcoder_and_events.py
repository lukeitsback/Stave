import hashlib
import json
import os
import shutil
import tempfile
import time
import unittest
from fastapi.testclient import TestClient

# Imposta variabili ambiente prima di importare main
os.environ["SONORA_AUTH_TOKEN_SECRET"] = "test-secret-key-12345-67890"
os.environ["SONORA_API_KEY"] = "test-api-key"

import main
import transcoder

class TestTranscoderAndEvents(unittest.TestCase):

    def setUp(self):
        self.temp_dir = tempfile.mkdtemp(prefix="sonora_test_")
        self.db_path = os.path.join(self.temp_dir, "test_cache.sqlite3")
        self.storage_dir = os.path.join(self.temp_dir, "storage")
        os.makedirs(self.storage_dir, exist_ok=True)

        # Patch paths in main
        main.CACHE_DB_PATH = self.db_path
        main.SONORA_STORAGE_DIR = self.storage_dir
        main._initialize_cache_db()
        self.client = TestClient(main.app)

    def tearDown(self):
        shutil.rmtree(self.temp_dir, ignore_errors=True)

    def test_database_schema_and_tables(self):
        """Verifica che tutte le nuove tabelle del blueprint siano create correttamente."""
        with main._open_cache_db() as conn:
            tables = [row[0] for row in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()]
            self.assertIn("tracks", tables)
            self.assertIn("track_files", tables)
            self.assertIn("transcode_jobs", tables)
            self.assertIn("plays", tables)

            # Verifica vincolo UNIQUE (track_id, tier) su track_files
            conn.execute(
                """
                INSERT INTO track_files (track_id, tier, codec, bitrate_kbps, sample_rate, bit_depth, file_key, size_bytes, checksum, created_at)
                VALUES ('t1', 'opus-160', 'opus', 160, 48000, 16, 'k1', 100, 'hash1', 12345)
                """
            )
            # Second insert on same track_id and tier must fail due to UNIQUE constraint
            with self.assertRaises(Exception):
                conn.execute(
                    """
                    INSERT INTO track_files (track_id, tier, codec, bitrate_kbps, sample_rate, bit_depth, file_key, size_bytes, checksum, created_at)
                    VALUES ('t1', 'opus-160', 'opus', 160, 48000, 16, 'k2', 200, 'hash2', 12346)
                    """
                )

    def test_loudnorm_parser_linear_and_dynamic(self):
        """Verifica il parsing dell'output JSON di FFmpeg loudnorm e la gestione del fallback."""
        sample_linear_output = """
[Parsed_loudnorm_0 @ 000001f3e7a02c80] 
{
	"input_i" : "-18.52",
	"input_tp" : "-1.85",
	"input_lra" : "8.40",
	"input_thresh" : "-29.10",
	"output_i" : "-14.02",
	"output_tp" : "-1.01",
	"output_lra" : "7.90",
	"output_thresh" : "-24.60",
	"normalization_type" : "linear",
	"target_offset" : "0.02"
}
"""
        parsed = transcoder.parse_loudnorm_json(sample_linear_output)
        self.assertEqual(parsed["input_i"], -18.52)
        self.assertEqual(parsed["input_tp"], -1.85)
        self.assertEqual(parsed["input_lra"], 8.40)
        self.assertEqual(parsed["input_thresh"], -29.10)
        self.assertEqual(parsed["target_offset"], 0.02)
        self.assertEqual(parsed["normalization_type"], "linear")

        # Test fallback to dynamic
        sample_dynamic_output = """
{
	"input_i" : "-10.50",
	"input_tp" : "0.50",
	"input_lra" : "14.20",
	"input_thresh" : "-21.00",
	"normalization_type" : "dynamic",
	"target_offset" : "-3.50"
}
"""
        parsed_dyn = transcoder.parse_loudnorm_json(sample_dynamic_output)
        self.assertEqual(parsed_dyn["normalization_type"], "dynamic")
        self.assertEqual(parsed_dyn["input_i"], -10.50)

    def test_transcode_worker_idempotency(self):
        """Verifica che un job con renditions già presenti venga marcato done senza ricodificare."""
        track_id = "test_track_123"
        source_key = "masters/test_track_123/master.flac"
        source_path = os.path.join(self.storage_dir, source_key)
        os.makedirs(os.path.dirname(source_path), exist_ok=True)
        with open(source_path, "wb") as f:
            f.write(b"MOCK_FLAC_AUDIO_DATA_FOR_TESTING" * 100)

        # Inserisci renditions nel DB
        now = time.time()
        with main._open_cache_db() as conn:
            for tier in transcoder.LADDER_TIERS.keys():
                conn.execute(
                    """
                    INSERT INTO track_files (track_id, tier, codec, bitrate_kbps, sample_rate, bit_depth, file_key, size_bytes, checksum, created_at)
                    VALUES (?, ?, 'opus', 128, 48000, 16, 'k', 100, 'h', ?)
                    """,
                    (track_id, tier, now)
                )
            conn.execute(
                """
                INSERT INTO transcode_jobs (track_id, source_key, status, created_at)
                VALUES (?, ?, 'queued', ?)
                """,
                (track_id, source_key, now)
            )

        processed = transcoder.process_transcode_jobs(self.db_path, self.storage_dir, max_jobs=1)
        self.assertEqual(processed, 1)

        with main._open_cache_db() as conn:
            job = conn.execute("SELECT status, error FROM transcode_jobs WHERE track_id = ?", (track_id,)).fetchone()
            self.assertEqual(job[0], "done")
            self.assertIsNone(job[1])

    def test_audio_local_rendition_range_206_and_headers(self):
        """Verifica che /api/audio serva le rendition locali con HTTP 206, Range e header corretti."""
        track_id = "local_track_abc"
        tier = "opus-160"
        rel_key = f"tracks/{track_id}/{tier}.opus"
        full_path = os.path.join(self.storage_dir, rel_key)
        os.makedirs(os.path.dirname(full_path), exist_ok=True)

        audio_payload = b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ" * 500  # 18000 bytes
        with open(full_path, "wb") as f:
            f.write(audio_payload)

        sha256 = hashlib.sha256(audio_payload).hexdigest()
        file_size = len(audio_payload)

        # Registra in track_files
        with main._open_cache_db() as conn:
            conn.execute(
                """
                INSERT INTO track_files (track_id, tier, codec, bitrate_kbps, sample_rate, bit_depth, file_key, size_bytes, checksum, created_at)
                VALUES (?, ?, 'opus', 160, 48000, 16, ?, ?, ?, ?)
                """,
                (track_id, tier, rel_key, file_size, sha256, time.time())
            )

        expires = int(time.time()) + 300
        sig = main._proxy_signature(track_id, tier, expires)

        # 1. Richiesta completa
        resp = self.client.get(f"/api/audio?id={track_id}&tier={tier}&expires={expires}&signature={sig}")
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(resp.headers.get("accept-ranges"), "bytes")
        self.assertEqual(resp.headers.get("etag"), f'"{sha256}"')
        self.assertEqual(resp.headers.get("cache-control"), "public, max-age=31536000, immutable")
        self.assertIn("audio/ogg", resp.headers.get("content-type"))
        self.assertEqual(resp.content, audio_payload)

        # 2. Richiesta parziale Range bytes=0-499
        range_resp = self.client.get(
            f"/api/audio?id={track_id}&tier={tier}&expires={expires}&signature={sig}",
            headers={"Range": "bytes=0-499"}
        )
        self.assertEqual(range_resp.status_code, 206)
        self.assertEqual(range_resp.headers.get("content-range"), f"bytes 0-499/{file_size}")
        self.assertEqual(range_resp.headers.get("content-length"), "500")
        self.assertEqual(range_resp.content, audio_payload[0:500])

        # 3. Richiesta parziale Range bytes=500- (fino a fine file)
        range_end_resp = self.client.get(
            f"/api/audio?id={track_id}&tier={tier}&expires={expires}&signature={sig}",
            headers={"Range": "bytes=500-"}
        )
        self.assertEqual(range_end_resp.status_code, 206)
        self.assertEqual(range_end_resp.headers.get("content-range"), f"bytes 500-{file_size - 1}/{file_size}")
        self.assertEqual(range_end_resp.content, audio_payload[500:])

    def test_player_batch_events_endpoint(self):
        """Verifica l'ingestione batch degli eventi telemetrici con cap a 100."""
        events = []
        for i in range(120):
            events.append({
                "event_type": "complete" if i % 2 == 0 else "skip",
                "track_id": f"track_{i}",
                "tier": "opus-160",
                "position_ms": 180000,
                "ms_played": 180000 if i % 2 == 0 else 15000,
                "reason": "track_finished",
                "client_ts": time.time()
            })

        resp = self.client.post(
            "/api/me/player/events",
            json={"events": events},
            headers={"X-Device-ID": "test_device_uuid_999"}
        )
        self.assertEqual(resp.status_code, 200)
        data = resp.json()
        self.assertTrue(data["success"])
        # Cap a 100 eventi
        self.assertEqual(data["count"], 100)

        with main._open_cache_db() as conn:
            count = conn.execute("SELECT COUNT(*) FROM plays WHERE user_id = 'test_device_uuid_999'").fetchone()[0]
            self.assertEqual(count, 100)

            sample_row = conn.execute(
                "SELECT track_id, event_type, ms_played FROM plays WHERE user_id = 'test_device_uuid_999' ORDER BY id ASC LIMIT 1"
            ).fetchone()
            self.assertEqual(sample_row[0], "track_0")
            self.assertEqual(sample_row[1], "complete")
            self.assertEqual(sample_row[2], 180000)

    def test_upload_and_get_track_metadata(self):
        """Verifica l'upload di un master audio e il recupero metadati da /api/tracks/{id}."""
        track_id = "master_test_789"
        audio_content = b"RIFF....WAVEfmt ....dataMOCKAUDIO"

        # Upload
        resp = self.client.post(
            "/api/upload",
            data={
                "track_id": track_id,
                "title": "Sonora Master Song",
                "artist": "Master Artist",
                "album": "Master Album",
            },
            files={"file": ("master.flac", audio_content, "audio/flac")}
        )
        self.assertEqual(resp.status_code, 200)
        data = resp.json()
        self.assertTrue(data["success"])
        self.assertEqual(data["track_id"], track_id)
        self.assertEqual(data["status"], "queued")

        # Verifica record a database
        with main._open_cache_db() as conn:
            job = conn.execute("SELECT status, source_key FROM transcode_jobs WHERE track_id = ?", (track_id,)).fetchone()
            self.assertIsNotNone(job)
            self.assertIn(job[0], ("queued", "running", "done", "failed"))
            self.assertEqual(job[1], f"masters/{track_id}/master.flac")

            # Simuliamo inserimento rendition
            conn.execute(
                """
                INSERT INTO track_files (track_id, tier, codec, bitrate_kbps, sample_rate, bit_depth, file_key, size_bytes, checksum, created_at)
                VALUES (?, 'opus-160', 'opus', 160, 48000, 16, 'dummy_key', 5000, 'hash123', ?)
                """,
                (track_id, time.time())
            )

        # GET /api/tracks/{id}
        meta_resp = self.client.get(f"/api/tracks/{track_id}")
        self.assertEqual(meta_resp.status_code, 200)
        meta_data = meta_resp.json()
        self.assertTrue(meta_data["success"])
        self.assertEqual(meta_data["track"]["id"], track_id)
        self.assertEqual(meta_data["track"]["title"], "Sonora Master Song")
        self.assertEqual(meta_data["track"]["artist"], "Master Artist")
        self.assertEqual(len(meta_data["track"]["renditions"]), 1)
        self.assertEqual(meta_data["track"]["renditions"][0]["tier"], "opus-160")

    def test_fts5_local_catalog_search(self):
        """Verifica la ricerca istantanea FTS5 su tracce master locali."""
        now = time.time()
        with main._open_cache_db() as conn:
            conn.execute(
                """
                INSERT INTO tracks (id, title, artist, album, duration_ms, available, created_at, updated_at)
                VALUES ('fts_track_1', 'Starlight Symphony', 'Celestial Orchestra', 'Cosmic Dreams', 240000, 1, ?, ?)
                """,
                (now, now)
            )

        # Query FTS helper
        results = main._search_local_fts("Starlight", limit=5)
        self.assertEqual(len(results), 1)
        self.assertEqual(results[0]["id"], "fts_track_1")
        self.assertEqual(results[0]["title"], "Starlight Symphony")
        self.assertEqual(results[0]["artist"], "Celestial Orchestra")
        self.assertTrue(results[0]["isLocalMaster"])

if __name__ == "__main__":
    unittest.main()
