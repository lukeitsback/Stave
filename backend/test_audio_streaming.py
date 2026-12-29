import time
import unittest
from fastapi.testclient import TestClient
from main import app, stream_cache, _proxy_signature

class TestAudioStreamingEngine(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.client = TestClient(app)
        # Pre-popola una traccia nello stream cache in memoria per i test
        cls.test_track_id = "test_audio_track_001"
        stream_cache[cls.test_track_id] = {
            "ts": time.time(),
            "response": {
                "streamUrl": "https://example.com/audio/sample.m4a",
                "bitrate": 320,
                "duration": 210,
                "loudness_lufs": -14.2,
                "album_loudness_lufs": -13.8,
                "true_peak_dbtp": -0.6,
            }
        }

    def test_stream_metadata_contains_aes_loudness_fields(self):
        """Verifica che /api/stream restituisca i metadati BS.1770 / AES TD1008."""
        resp = self.client.get(
            f"/api/stream?id={self.test_track_id}&quality=ultra",
            headers={"X-API-Key": "test"},
        )
        self.assertEqual(resp.status_code, 200)
        data = resp.json()
        self.assertIn("streamUrl", data)
        self.assertEqual(data.get("bitrate"), 320)
        self.assertAlmostEqual(data.get("loudness_lufs"), -14.2, places=1)
        self.assertAlmostEqual(data.get("album_loudness_lufs"), -13.8, places=1)
        self.assertAlmostEqual(data.get("true_peak_dbtp"), -0.6, places=1)
        self.assertIn("sample_rate_hz", data)
        self.assertIn("bit_depth", data)
        self.assertIn("channels", data)

    def test_audio_proxy_signature_and_expiration(self):
        """Verifica la sicurezza HMAC dei link audio e rifiuto se scaduto."""
        # Firma scaduta
        expired_time = int(time.time()) - 100
        sig = _proxy_signature(self.test_track_id, expired_time)
        resp = self.client.get(
            f"/api/audio?id={self.test_track_id}&expires={expired_time}&signature={sig}",
            headers={"X-API-Key": "test"},
        )
        self.assertEqual(resp.status_code, 401)

        # Firma non valida
        valid_time = int(time.time()) + 3600
        resp_invalid = self.client.get(
            f"/api/audio?id={self.test_track_id}&expires={valid_time}&signature=invalid_sig",
            headers={"X-API-Key": "test"},
        )
        self.assertEqual(resp_invalid.status_code, 401)

    def test_ttfb_endpoint_responsiveness(self):
        """Benchmark TTFB su /api/stream in memoria (target < 50ms)."""
        start = time.perf_counter()
        resp = self.client.get(
            f"/api/stream?id={self.test_track_id}",
            headers={"X-API-Key": "test"},
        )
        elapsed_ms = (time.perf_counter() - start) * 1000
        self.assertEqual(resp.status_code, 200)
        # In locale con cache calda, deve rispondere in meno di 50ms
        self.assertLess(elapsed_ms, 50.0, f"TTFB troppo alto: {elapsed_ms:.2f}ms")

if __name__ == "__main__":
    unittest.main()
