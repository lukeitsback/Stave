import os
import tempfile
import unittest
from starlette.requests import Request
from main import _serve_local_audio_file

class TestRfc7233BackendAudit(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.NamedTemporaryFile(delete=False)
        # 16-byte dummy file: b'0123456789ABCDEF'
        self.content = b"0123456789ABCDEF"
        self.tmp.write(self.content)
        self.tmp.close()
        self.file_size = len(self.content)
        self.checksum = "test-etag-1234"

    def tearDown(self):
        if os.path.exists(self.tmp.name):
            os.unlink(self.tmp.name)

    def _make_request(self, range_header=None):
        headers = []
        if range_header:
            headers.append((b"range", range_header.encode("utf-8")))
        scope = {
            "type": "http",
            "method": "GET",
            "path": "/test/audio",
            "headers": headers,
        }
        return Request(scope)

    def _read_body(self, resp):
        if hasattr(resp, "body"):
            return resp.body
        if hasattr(resp, "body_iterator"):
            import asyncio
            async def _collect():
                chunks = []
                # Check if async iterable
                if hasattr(resp.body_iterator, "__aiter__"):
                    async for c in resp.body_iterator:
                        chunks.append(c)
                else:
                    for c in resp.body_iterator:
                        chunks.append(c)
                return b"".join(chunks)
            return asyncio.run(_collect())
        return b""

    def test_suffix_range_valid(self):
        """BUG-05: bytes=-4 serves last 4 bytes 'CDEF' with 206 and Content-Range 12-15/16"""
        req = self._make_request("bytes=-4")
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 206)
        self.assertEqual(resp.headers.get("Content-Range"), "bytes 12-15/16")
        self.assertEqual(resp.headers.get("Content-Length"), "4")
        self.assertEqual(resp.headers.get("Vary"), "Range")
        body = self._read_body(resp)
        self.assertEqual(body, b"CDEF")

    def test_suffix_range_larger_than_file(self):
        """RFC 7233 §2.1: suffix larger than file serves entire file with 206 and Content-Range 0-15/16"""
        req = self._make_request("bytes=-30")
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 206)
        self.assertEqual(resp.headers.get("Content-Range"), "bytes 0-15/16")
        self.assertEqual(resp.headers.get("Content-Length"), "16")
        body = self._read_body(resp)
        self.assertEqual(body, self.content)

    def test_suffix_range_zero(self):
        """RFC 7233 §2.1: suffix-length zero is unsatisfiable -> 416"""
        req = self._make_request("bytes=-0")
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 416)
        self.assertEqual(resp.headers.get("Content-Range"), "bytes */16")

    def test_suffix_range_malformed_string(self):
        """Invalid non-numeric suffix -> 416 instead of 500"""
        req = self._make_request("bytes=-abc")
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 416)
        self.assertEqual(resp.headers.get("Content-Range"), "bytes */16")

    def test_standard_range(self):
        """Standard range bytes=0-3 -> 206, Content-Range 0-3/16, body '0123'"""
        req = self._make_request("bytes=0-3")
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 206)
        self.assertEqual(resp.headers.get("Content-Range"), "bytes 0-3/16")
        self.assertEqual(resp.headers.get("Content-Length"), "4")
        self.assertEqual(resp.headers.get("Vary"), "Range")
        body = self._read_body(resp)
        self.assertEqual(body, b"0123")

    def test_open_ended_range(self):
        """bytes=10- -> 206, Content-Range 10-15/16, body 'ABCDEF'"""
        req = self._make_request("bytes=10-")
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 206)
        self.assertEqual(resp.headers.get("Content-Range"), "bytes 10-15/16")
        self.assertEqual(resp.headers.get("Content-Length"), "6")
        body = self._read_body(resp)
        self.assertEqual(body, b"ABCDEF")

    def test_out_of_bounds_range(self):
        """bytes=20-30 -> 416 Range Not Satisfiable"""
        req = self._make_request("bytes=20-30")
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 416)
        self.assertEqual(resp.headers.get("Content-Range"), "bytes */16")

    def test_missing_hyphen_syntax(self):
        """bytes=123 (no hyphen) -> 416 Range Not Satisfiable"""
        req = self._make_request("bytes=123")
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 416)
        self.assertEqual(resp.headers.get("Content-Range"), "bytes */16")

    def test_no_range_header(self):
        """No Range header -> 200 OK with full file"""
        req = self._make_request()
        resp = _serve_local_audio_file(req, self.tmp.name, "aac", self.checksum, self.file_size)
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(resp.headers.get("Content-Length"), "16")
        self.assertEqual(resp.headers.get("ETag"), f'"{self.checksum}"')
        self.assertIsNone(resp.headers.get("Content-Range"))
        body = self._read_body(resp)
        self.assertEqual(body, self.content)

if __name__ == "__main__":
    unittest.main()
