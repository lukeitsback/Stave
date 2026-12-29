import unittest

from starlette.requests import Request

import main


def request_for(host: str, scheme: str = "http", forwarded: tuple[str, str] | None = None):
    headers = [(b"host", host.encode("ascii"))]
    if forwarded is not None:
        headers.extend(
            [
                (b"x-forwarded-proto", forwarded[0].encode("ascii")),
                (b"x-forwarded-host", forwarded[1].encode("ascii")),
            ]
        )
    return Request(
        {
            "type": "http",
            "method": "GET",
            "scheme": scheme,
            "path": "/api/stream",
            "raw_path": b"/api/stream",
            "query_string": b"",
            "headers": headers,
            "server": (host.split(":", 1)[0], 8000),
            "client": ("127.0.0.1", 12345),
        }
    )


class PublicBaseUrlTest(unittest.TestCase):
    def setUp(self):
        self.previous = main.CONFIGURED_PUBLIC_BASE_URL
        main.CONFIGURED_PUBLIC_BASE_URL = ""

    def tearDown(self):
        main.CONFIGURED_PUBLIC_BASE_URL = self.previous

    def test_preserves_emulator_visible_host(self):
        request = request_for("10.0.2.2:8000")
        self.assertEqual("http://10.0.2.2:8000", main._request_public_base_url(request))

    def test_honors_reverse_proxy_headers(self):
        request = request_for(
            "127.0.0.1:8000",
            forwarded=("https", "music.example.test"),
        )
        self.assertEqual("https://music.example.test", main._request_public_base_url(request))

    def test_explicit_override_wins(self):
        main.CONFIGURED_PUBLIC_BASE_URL = "https://configured.example.test"
        request = request_for("10.0.2.2:8000")
        self.assertEqual(
            "https://configured.example.test",
            main._request_public_base_url(request),
        )


if __name__ == "__main__":
    unittest.main()
