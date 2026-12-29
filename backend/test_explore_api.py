import sys
import os
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from main import (
    get_explore_charts,
    get_explore_playlists,
    get_curated_playlist_details,
    _extract_distinct_artists,
    _persistent_cache_get_swr,
    _persistent_cache_put,
    CURATED_EXPLORE_SECTIONS,
    DEEZER_COUNTRY_CHART_IDS,
)

class TestExploreApi(unittest.TestCase):
    def test_explore_playlists_structure(self):
        res = get_explore_playlists()
        self.assertIn("sections", res)
        sections = res["sections"]
        self.assertGreaterEqual(len(sections), 3)
        for sec in sections:
            self.assertIn("id", sec)
            self.assertIn("title", sec)
            self.assertIn("playlists", sec)
            self.assertTrue(len(sec["playlists"]) > 0)
            for pl in sec["playlists"]:
                self.assertIn("id", pl)
                self.assertIn("title", pl)
                self.assertIn("coverUrl", pl)
                self.assertIn("category", pl)

    def test_deezer_country_chart_ids(self):
        self.assertEqual(DEEZER_COUNTRY_CHART_IDS.get("IT"), "1116187241")
        self.assertEqual(DEEZER_COUNTRY_CHART_IDS.get("GLOBAL"), "3155776842")

    def test_explore_charts_structure(self):
        res = get_explore_charts(country="IT", limit=10, force_refresh=True)
        self.assertIn("country", res)
        self.assertEqual(res["country"], "IT")
        self.assertIn("tracks", res)
        tracks = res["tracks"]
        self.assertGreater(len(tracks), 0)
        first = tracks[0]
        self.assertIn("id", first)
        self.assertIn("title", first)
        self.assertIn("artist", first)
        self.assertIn("coverUrl", first)
        self.assertNotEqual(first["title"].strip().lower(), "da dio")

    def test_curated_playlist_details(self):
        # Test chart as playlist
        chart_res = get_curated_playlist_details("chart_it", force_refresh=True)
        self.assertEqual(chart_res["id"], "chart_it")
        self.assertIn("title", chart_res)
        self.assertIn("tracks", chart_res)
        self.assertGreater(len(chart_res["tracks"]), 0)

        # Test curated playlist fallback / Deezer
        res = get_curated_playlist_details("curated_gym", source="deezer_playlist_155017031", force_refresh=True)
        self.assertEqual(res["id"], "curated_gym")
        self.assertIn("title", res)
        self.assertIn("tracks", res)
        self.assertGreater(len(res["tracks"]), 0)

    def test_extract_distinct_artists(self):
        sample_tracks = [
            {"artist": "Taylor Swift & STELLA LEFTY", "title": "Cruel Summer (feat. Drake)"},
            {"artist": "Taylor Swift", "title": "Anti-Hero"},
            {"artist": "AC/DC", "title": "Back in Black"},
            {"artist": "Future ft. Travis Scott", "title": "Type Shit (feat. Playboi Carti & Metro Boomin)"},
        ]
        artists = _extract_distinct_artists(sample_tracks, max_artists=5)
        self.assertIn("Taylor Swift", artists)
        self.assertIn("STELLA LEFTY", artists)
        self.assertIn("Drake", artists)
        self.assertIn("AC/DC", artists)
        self.assertIn("Future", artists)

    def test_swr_caching(self):
        _persistent_cache_put("test_ns", "test_key", {"msg": "hello"}, ttl_seconds=1)
        data, is_stale = _persistent_cache_get_swr("test_ns", "test_key")
        self.assertIsNotNone(data)
        self.assertFalse(is_stale)
        self.assertEqual(data.get("msg"), "hello")

if __name__ == "__main__":
    unittest.main()
