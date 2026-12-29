import unittest
import asyncio
from unittest.mock import patch, AsyncMock, MagicMock
from fastapi.testclient import TestClient
import os
import sys

# Ensure backend directory is in path
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from main import app, _unshorten_url, _parse_iso_duration


class TestPlaylistImport(unittest.TestCase):

    def setUp(self):
        self.client = TestClient(app)

    def test_parse_iso_duration(self):
        self.assertEqual(_parse_iso_duration("PT3M29S"), 209)
        self.assertEqual(_parse_iso_duration("PT1H2M3S"), 3723)
        self.assertEqual(_parse_iso_duration("PT45S"), 45)
        self.assertEqual(_parse_iso_duration(""), 0)
        self.assertEqual(_parse_iso_duration(None), 0)

    def test_unshorten_url(self):
        async def run_test():
            import httpx
            async with httpx.AsyncClient(follow_redirects=True) as client:
                res = await _unshorten_url("https://youtu.be/dQw4w9WgXcQ", client)
                self.assertIn("youtube.com", res)
        asyncio.run(run_test())

    def test_unshorten_spotify_uri(self):
        async def run_test():
            import httpx
            async with httpx.AsyncClient() as client:
                res = await _unshorten_url("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M", client)
                self.assertEqual(res, "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")
        asyncio.run(run_test())

    def test_unshorten_html_meta_tags(self):
        async def run_test():
            client = MagicMock()
            head_resp = MagicMock()
            head_resp.status_code = 200
            head_resp.url = "https://spotify.link/test12345"
            client.head = AsyncMock(return_value=head_resp)

            get_resp = MagicMock()
            get_resp.status_code = 200
            get_resp.url = "https://spotify.link/test12345"
            get_resp.text = '<html><head><meta property="al:android:url" content="https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M" /></head></html>'
            client.get = AsyncMock(return_value=get_resp)

            res = await _unshorten_url("https://spotify.link/test12345", client)
            self.assertEqual(res, "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")
        asyncio.run(run_test())

    def test_import_empty_url(self):
        response = self.client.post("/api/playlist/import_url", json={"url": ""})
        self.assertEqual(response.status_code, 400)

    def test_import_unsupported_url(self):
        response = self.client.post("/api/playlist/import_url", json={"url": "https://soundcloud.com/user/set"})
        self.assertEqual(response.status_code, 400)
        self.assertIn("Piattaforma non supportata", response.json()["detail"])

    def test_import_deezer_real(self):
        url = "https://www.deezer.com/playlist/1116187241"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertIn("title", data)
        self.assertIn("coverUrl", data)
        self.assertIn("tracks", data)
        self.assertGreater(data["trackCount"], 0)
        self.assertGreater(len(data["tracks"]), 0)
        track0 = data["tracks"][0]
        self.assertTrue(track0["title"])
        self.assertTrue(track0["artist"])
        self.assertIsNone(track0["streamUrl"])
        self.assertLessEqual(len(data["tracks"]), 300)

    def test_import_deezer_localized_url(self):
        url = "https://www.deezer.com/it/playlist/1116187241"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertGreater(len(data["tracks"]), 0)

    def test_import_spotify_real(self):
        url = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertIn("title", data)
        self.assertIn("tracks", data)
        self.assertGreater(len(data["tracks"]), 0)
        track0 = data["tracks"][0]
        self.assertTrue(track0["title"])
        self.assertTrue(track0["artist"])
        self.assertIsNone(track0["streamUrl"])
        self.assertLessEqual(len(data["tracks"]), 300)
        # Ensure individual track album cover is preserved (not replaced with playlist cover)
        self.assertNotEqual(track0.get("coverUrl"), data.get("coverUrl"))
        self.assertTrue(track0.get("coverUrl", "").startswith("http"))

    def test_import_spotify_uri(self):
        url = "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertGreater(len(data["tracks"]), 0)

    def test_import_apple_music_real(self):
        url = "https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertIn("title", data)
        self.assertIn("tracks", data)
        self.assertGreater(len(data["tracks"]), 0)
        track0 = data["tracks"][0]
        self.assertTrue(track0["title"])
        self.assertTrue(track0["artist"])
        self.assertIsNone(track0["streamUrl"])
        self.assertLessEqual(len(data["tracks"]), 300)

    def test_import_apple_music_embed(self):
        url = "https://embed.music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertGreater(len(data["tracks"]), 0)

    def test_import_youtube_real(self):
        url = "https://www.youtube.com/playlist?list=PLFgquLnL59alW3xmYiWRaoz0oM3H17Lth"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertIn("title", data)
        self.assertIn("tracks", data)
        self.assertGreater(len(data["tracks"]), 0)
        track0 = data["tracks"][0]
        self.assertTrue(track0["title"])
        self.assertTrue(track0["artist"])
        self.assertIsNone(track0["streamUrl"])
        self.assertLessEqual(len(data["tracks"]), 300)

    def test_import_youtube_watch_with_playlist(self):
        url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLFgquLnL59alW3xmYiWRaoz0oM3H17Lth"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertGreater(len(data["tracks"]), 0)

    def test_spotify_shortlink_mocked_unshorten(self):
        mock_unshorten = AsyncMock(return_value="https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")
        with patch("main._unshorten_url", mock_unshorten):
            response = self.client.post("/api/playlist/import_url", json={"url": "https://spotify.link/ABCxyz123"})
            self.assertEqual(response.status_code, 200)
            data = response.json()
            self.assertGreater(len(data["tracks"]), 0)

    def test_deezer_shortlink_mocked_unshorten(self):
        mock_unshorten = AsyncMock(return_value="https://www.deezer.com/playlist/1116187241")
        with patch("main._unshorten_url", mock_unshorten):
            response = self.client.post("/api/playlist/import_url", json={"url": "https://deezer.page.link/DEFuvw456"})
            self.assertEqual(response.status_code, 200)
            data = response.json()
            self.assertGreater(len(data["tracks"]), 0)


    def test_spotify_large_playlist_pagination(self):
        # Rock Classics has 200 tracks on Spotify
        url = "https://open.spotify.com/playlist/37i9dQZF1DWXRqgorJj26U"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertGreater(len(data["tracks"]), 100)
        self.assertGreaterEqual(data["trackCount"], 150)
        # Verify tracks across both pagination batches (0-99 and 100+) have real individual covers
        track0 = data["tracks"][0]
        track99 = data["tracks"][99]
        track100 = data["tracks"][100]
        self.assertNotEqual(track0.get("coverUrl"), data.get("coverUrl"))
        self.assertNotEqual(track99.get("coverUrl"), data.get("coverUrl"))
        self.assertNotEqual(track100.get("coverUrl"), data.get("coverUrl"))
        self.assertTrue(track0.get("coverUrl", "").startswith("http"))
        self.assertTrue(track99.get("coverUrl", "").startswith("http"))
        self.assertTrue(track100.get("coverUrl", "").startswith("http"))

    def test_deezer_large_playlist_pagination(self):
        # Deezer playlist 1306978785 has 180 tracks
        url = "https://www.deezer.com/it/playlist/1306978785"
        response = self.client.post("/api/playlist/import_url", json={"url": url})
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertGreater(len(data["tracks"]), 100)
        self.assertGreaterEqual(data["trackCount"], 150)


if __name__ == "__main__":
    unittest.main()

