import io
import time
import unittest
from unittest.mock import patch, MagicMock

from fastapi import HTTPException
from starlette.requests import Request

import main


def request_for(headers=None, query=""):
    raw_headers = [(b"host", b"10.0.2.2:8000")]
    for name, value in (headers or {}).items():
        raw_headers.append((name.lower().encode("ascii"), value.encode("ascii")))
    return Request(
        {
            "type": "http",
            "method": "GET",
            "scheme": "http",
            "path": "/api/audio",
            "raw_path": b"/api/audio",
            "query_string": query.encode("ascii") if query else b"",
            "headers": raw_headers,
            "server": ("10.0.2.2", 8000),
            "client": ("10.0.2.15", 12345),
        }
    )


class FakeUpstream(io.BytesIO):
    status = 206
    headers = {
        "Content-Type": "audio/mp4",
        "Content-Length": "4",
        "Content-Range": "bytes 0-3/4",
        "Accept-Ranges": "bytes",
    }

    def __init__(self):
        super().__init__(b"test")


class StreamProxyTest(unittest.TestCase):
    def test_playable_entry_keeps_extractor_headers(self):
        result = main._first_playable_entry(
            {
                "entries": [
                    {
                        "title": "Track",
                        "http_headers": {"User-Agent": "ExtractorAgent"},
                        "requested_downloads": [
                            {
                                "url": "https://media.example.test/audio",
                                "http_headers": {"Referer": "https://youtube.com/"},
                            }
                        ],
                    }
                ]
            }
        )

        self.assertEqual("https://media.example.test/audio", result["url"])
        self.assertEqual("ExtractorAgent", result["http_headers"]["User-Agent"])
        self.assertEqual("https://youtube.com/", result["http_headers"]["Referer"])

    def test_upstream_headers_use_extractor_identity_and_range(self):
        headers = main._upstream_request_headers(
            {"_httpHeaders": {"User-Agent": "ExtractorAgent"}},
            "bytes=0-65535",
        )

        self.assertEqual("ExtractorAgent", headers["User-Agent"])
        self.assertEqual("identity", headers["Accept-Encoding"])
        self.assertEqual("bytes=0-65535", headers["Range"])

    def test_sensitive_or_malformed_headers_are_removed(self):
        headers = main._sanitize_upstream_headers(
            {
                "Cookie": "private=true",
                "Authorization": "secret",
                "X-Test": "ok",
                "X-Bad": "line\r\nbreak",
            }
        )

        self.assertEqual({"X-Test": "ok"}, headers)

    def test_stream_response_does_not_expose_internal_headers(self):
        import asyncio
        extracted = {
            "id": "video-id",
            "streamUrl": "https://media.example.test/audio",
            "title": "Track",
            "_httpHeaders": {"User-Agent": "ExtractorAgent"},
            "_extractedAt": 123.0,
        }
        main.stream_cache["video-id"] = {"response": extracted, "ts": time.time()}
        try:
            req = request_for(query="id=video-id&artist=Track+Artist")
            result = asyncio.run(main.get_stream_url(req))

            self.assertNotIn("_httpHeaders", result)
            self.assertNotIn("_extractedAt", result)
            self.assertEqual("video-id", result["id"])
            self.assertTrue(result["streamUrl"].startswith("http://10.0.2.2:8000/api/audio?"))
        finally:
            main.stream_cache.pop("video-id", None)

    def test_proxy_refreshes_one_rejected_source(self):
        stale = {
            "streamUrl": "https://media.example.test/stale",
            "_httpHeaders": {"User-Agent": "ExtractorAgent"},
            "_extractedAt": 1.0,
        }
        fresh = {
            "streamUrl": "https://media.example.test/fresh",
            "_httpHeaders": {"User-Agent": "ExtractorAgent"},
            "_extractedAt": 2.0,
        }
        main.stream_cache["video-id"] = {"response": stale, "ts": time.time()}
        try:
            with patch.object(main, "_extract_stream_url", return_value=fresh) as mock_extract:
                res = main._refresh_stream_source("video-id", "Track Artist", stale)
                self.assertEqual(res["streamUrl"], "https://media.example.test/fresh")
                mock_extract.assert_called_once_with("video-id", "Track Artist")
        finally:
            main.stream_cache.pop("video-id", None)

    def test_second_rejection_becomes_controlled_gateway_error(self):
        import asyncio
        expires = int(time.time()) + 300
        sig = main._proxy_signature("video-id", "high", expires)
        req = request_for(query=f"id=video-id&quality=high&expires={expires}&signature={sig}")

        with patch("main.SONORA_WORKER_URL", "http://fake-worker:8001"), \
             patch("main._verify_client_audio_request", return_value=None), \
             patch("main.get_shared_http_client") as mock_client_func:
            mock_client = MagicMock()
            async def async_send(*args, **kwargs):
                raise Exception("Worker unreachable after upstream rejection")
            mock_client.send = async_send
            mock_client.build_request = MagicMock()
            async def async_get_client():
                return mock_client
            mock_client_func.side_effect = async_get_client

            with self.assertRaises(HTTPException) as raised:
                asyncio.run(main.proxy_audio(req))
            self.assertEqual(502, raised.exception.status_code)


if __name__ == "__main__":
    unittest.main()
