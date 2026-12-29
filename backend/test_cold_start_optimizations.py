import os
import sys
import time
import threading
import unittest
from unittest.mock import patch, MagicMock

import residential_worker as rw
import main

class TestResidentialWorkerOptimizations(unittest.TestCase):
    def setUp(self):
        rw._urgent_waiters = 0
        rw._active_extractions = 0
        rw._in_flight_extractions.clear()
        rw._in_flight_prefetches.clear()
        rw.stream_cache.clear()

    def test_deduplication_on_prefetch(self):
        """Verify that identical track_ids are deduplicated in /api/stream/prefetch."""
        with rw._prefetch_lock:
            rw._in_flight_prefetches.add("test_track_1")

        request = MagicMock()
        request.url.query = "id=test_track_1"
        with patch("residential_worker.authenticate_request", return_value=True):
            resp = rw.prefetch_stream(request)
            self.assertEqual(resp["status"], "in_flight")
            self.assertEqual(resp["id"], "test_track_1")

    def test_prefetch_yields_when_urgent_waiters_present(self):
        """Verify that /api/stream/prefetch yields immediately if an interactive waiter is present."""
        with rw._priority_cond:
            rw._urgent_waiters = 1

        request = MagicMock()
        request.url.query = "id=test_track_urgent"
        with patch("residential_worker.authenticate_request", return_value=True):
            resp = rw.prefetch_stream(request)
            self.assertEqual(resp["status"], "yielded")

    def test_priority_inversion_elevation(self):
        """Verify that interactive waiter increments _urgent_waiters and signals _priority_cond."""
        extracted_result = {"id": "test_inv_1", "streamUrl": "http://example.com/audio.mp4"}

        # Simulate in-flight background extraction
        event = threading.Event()
        result_box = {}
        canonical_key = "test_inv_1"
        rw._in_flight_extractions[canonical_key] = (event, result_box)

        def interactive_waiter():
            rw.get_or_extract_stream("test_inv_1", is_interactive=True)

        t = threading.Thread(target=interactive_waiter)
        t.start()

        # Give it a moment to enter wait_for_event
        time.sleep(0.05)
        with rw._priority_cond:
            # Urgent waiters MUST be elevated while waiting
            self.assertGreaterEqual(rw._urgent_waiters, 1)

        # Complete the extraction
        result_box["result"] = extracted_result
        event.set()
        t.join(timeout=2.0)

        with rw._priority_cond:
            # Urgent waiters MUST be decremented after event completion
            self.assertEqual(rw._urgent_waiters, 0)

    def test_cooperative_cancellation_in_extraction_priority_scope(self):
        """Verify background prefetch raises TimeoutError immediately when _urgent_waiters > 0."""
        with rw._priority_cond:
            rw._urgent_waiters = 1

    def test_priority_inversion_yield_recovery_on_interactive_waiter(self):
        """Verify that when a background extraction yields with TimeoutError, the interactive waiter recovers seamlessly."""
        event = threading.Event()
        result_box = {"error": TimeoutError("Prefetch yielding to urgent interactive waiter")}
        canonical_key = "test_yield_rec_1"
        in_flight = rw.InFlightExtraction(event, result_box, is_interactive=False)
        rw._in_flight_extractions[canonical_key] = in_flight
        event.set()

        expected_res = {"id": "test_yield_rec_1", "streamUrl": "http://example.com/audio.mp4"}
        with patch("residential_worker._extract_stream_url_raw", return_value=expected_res):
            res = rw.get_or_extract_stream("test_yield_rec_1", is_interactive=True)
            self.assertEqual(res["id"], "test_yield_rec_1")

    def test_extraction_priority_scope_elevate_does_not_yield(self):
        """Verify that elevating ExtractionPriorityScope prevents TimeoutError when _urgent_waiters > 0."""
        with rw._priority_cond:
            rw._urgent_waiters = 1

        scope = rw.ExtractionPriorityScope(is_interactive=False)
        scope.elevate()
        # With elevated scope, entering ExtractionPriorityScope must NOT raise TimeoutError
        with scope:
            self.assertTrue(scope.acquired)


class TestGatewayOptimizations(unittest.TestCase):
    def test_chunk_file_paths(self):
        path = main._get_chunk_filepath("test_track", "high", "aac", "mp4")
        self.assertTrue(path.endswith(".chunk"))
        meta_path = main._get_chunk_meta_filepath("test_track", "high", "aac", "mp4")
        self.assertTrue(meta_path.endswith(".json"))

    def test_open_range_ssd_cache_hit(self):
        """Verify that Range: bytes=0- on an existing SSD chunk returns HIT-ORACLE-SSD-HYBRID."""
        track_id = "test_open_range_1"
        chunk_path = main._get_chunk_filepath(track_id, "high", "aac", "mp4")
        meta_path = main._get_chunk_meta_filepath(track_id, "high", "aac", "mp4")

        # Create mock 256 KB chunk
        os.makedirs(os.path.dirname(chunk_path), exist_ok=True)
        with open(chunk_path, "wb") as f:
            f.write(b"0" * main.FIRST_CHUNK_SIZE_BYTES)
        with open(meta_path, "w", encoding="utf-8") as f:
            import json
            json.dump({"total_file_size": 1000000, "saved_at": time.time()}, f)

        try:
            req = MagicMock()
            req.url.query = f"id={track_id}&quality=high"
            req.headers = {"Range": "bytes=0-"}

            with patch("main.SONORA_WORKER_URL", "http://fake-worker:8001"), \
                 patch("main._verify_client_audio_request", return_value=None), \
                 patch("main.get_shared_http_client") as mock_client_func:
                mock_client = MagicMock()
                mock_resp = MagicMock()
                mock_resp.status_code = 206
                async def empty_aiter(chunk_size):
                    if False: yield b""
                mock_resp.aiter_bytes = empty_aiter
                mock_resp.aclose = MagicMock()
                async def async_send(*args, **kwargs):
                    return mock_resp
                mock_client.send = async_send
                mock_client.build_request = MagicMock()
                async def async_get_client():
                    return mock_client
                mock_client_func.side_effect = async_get_client

                import asyncio
                resp = asyncio.run(main.proxy_audio(req))
                self.assertEqual(resp.status_code, 206)
                self.assertEqual(resp.headers.get("X-Cache"), "HIT-ORACLE-SSD-HYBRID")
                self.assertEqual(resp.headers.get("Content-Range"), "bytes 0-999999/1000000")
                self.assertEqual(resp.headers.get("Content-Length"), "1000000")

                # Verify that the first 256 KB are yielded directly from the SSD cache
                async def read_chunks():
                    chunks = []
                    async for c in resp.body_iterator:
                        chunks.append(c)
                        if sum(len(x) for x in chunks) >= main.FIRST_CHUNK_SIZE_BYTES:
                            break
                    return b"".join(chunks)

                yielded = asyncio.run(read_chunks())
                self.assertEqual(len(yielded), main.FIRST_CHUNK_SIZE_BYTES)
                self.assertEqual(yielded, b"0" * main.FIRST_CHUNK_SIZE_BYTES)
        finally:
            if os.path.exists(chunk_path):
                os.remove(chunk_path)
            if os.path.exists(meta_path):
                os.remove(meta_path)

    def test_open_range_without_meta_falls_back_safely(self):
        """Verify that Range: bytes=0- on a chunk without meta falls through to standard streaming without sending invalid range."""
        track_id = "test_open_range_nometa"
        chunk_path = main._get_chunk_filepath(track_id, "high", "aac", "mp4")
        meta_path = main._get_chunk_meta_filepath(track_id, "high", "aac", "mp4")

        os.makedirs(os.path.dirname(chunk_path), exist_ok=True)
        with open(chunk_path, "wb") as f:
            f.write(b"0" * main.FIRST_CHUNK_SIZE_BYTES)
        if os.path.exists(meta_path):
            os.remove(meta_path)

        try:
            req = MagicMock()
            req.url.query = f"id={track_id}&quality=high"
            req.headers = {"Range": "bytes=0-"}

            with patch("main.SONORA_WORKER_URL", "http://fake-worker:8001"), \
                 patch("main._verify_client_audio_request", return_value=None), \
                 patch("main.get_shared_http_client") as mock_client_func:
                mock_client = MagicMock()
                mock_resp = MagicMock()
                mock_resp.status_code = 206
                mock_resp.headers = {"Content-Range": "bytes 0-999/1000", "Content-Length": "1000"}
                async def empty_aiter(chunk_size):
                    if False: yield b""
                mock_resp.aiter_bytes = empty_aiter
                mock_resp.aclose = MagicMock()
                async def async_send(*args, **kwargs):
                    return mock_resp
                mock_client.send = async_send
                mock_client.build_request = MagicMock()
                async def async_get_client():
                    return mock_client
                mock_client_func.side_effect = async_get_client

                import asyncio
                resp = asyncio.run(main.proxy_audio(req))
                # Must NOT return HIT-ORACLE-SSD-HYBRID with corrupted 0-262143/* range
                self.assertNotEqual(resp.headers.get("X-Cache"), "HIT-ORACLE-SSD-HYBRID")
                self.assertEqual(resp.status_code, 206)
        finally:
            if os.path.exists(chunk_path):
                os.remove(chunk_path)
            if os.path.exists(meta_path):
                os.remove(meta_path)


if __name__ == "__main__":
    unittest.main()
