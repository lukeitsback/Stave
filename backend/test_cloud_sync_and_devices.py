import unittest
import time
import os
import sys
import sqlite3

# Ensure backend directory is in sys.path
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from fastapi.testclient import TestClient
from main import app, _create_token, get_db_connection

class TestCloudSyncAndDevices(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(app)
        self.user_id = "test_user_sync_123"
        self.dev1 = "dev_phone_alpha"
        self.dev2 = "dev_tablet_beta"
        with get_db_connection() as conn:
            conn.execute("DELETE FROM user_cloud_libraries WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM user_devices WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM users WHERE id = ?", (self.user_id,))
            conn.commit()
        self.token_dev1 = _create_token(self.user_id, self.dev1)
        self.token_dev2 = _create_token(self.user_id, self.dev2)

    def tearDown(self):
        with get_db_connection() as conn:
            conn.execute("DELETE FROM user_cloud_libraries WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM user_devices WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM users WHERE id = ?", (self.user_id,))
            conn.commit()

    def test_sync_merge_tombstones_and_revocation(self):
        # 1. Sync da Device 1: aggiunge traccia A e traccia B
        res1 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Pixel 8"},
                "liked_tracks": [{"id": "track_A", "added_at": 1000}, {"id": "track_B", "added_at": 1000}],
                "playlists": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res1.status_code, 200)
        self.assertIn("server_time", res1.json())
        self.assertEqual(len(res1.json()["liked_tracks"]), 2)

        # 2. Sync da Device 2: aggiunge traccia C ed elimina traccia A
        res2 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev2}"},
            json={
                "device_info": {"device_id": self.dev2, "device_name": "Galaxy Tab"},
                "liked_tracks": [{"id": "track_C", "added_at": 2000}],
                "playlists": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": [{"id": "track_A", "deleted_at": 2500}]
            }
        )
        self.assertEqual(res2.status_code, 200)
        final_tracks = [t["id"] for t in res2.json()["liked_tracks"]]
        self.assertIn("track_B", final_tracks)
        self.assertIn("track_C", final_tracks)
        self.assertNotIn("track_A", final_tracks)  # traccia A deve essere eliminata dal tombstone

        # 3. Verifica lista dispositivi
        devices_res = self.client.get(
            "/api/user/devices",
            headers={"Authorization": f"Bearer {self.token_dev1}"}
        )
        self.assertEqual(devices_res.status_code, 200)
        self.assertEqual(len(devices_res.json()), 2)

        # 4. Revoca Device 2 e verifica blocco immediato (HTTP 401)
        del_res = self.client.delete(
            f"/api/user/devices/{self.dev2}",
            headers={"Authorization": f"Bearer {self.token_dev1}"}
        )
        self.assertEqual(del_res.status_code, 200)

        blocked_res = self.client.get(
            "/api/user/devices",
            headers={"Authorization": f"Bearer {self.token_dev2}"}
        )
        self.assertEqual(blocked_res.status_code, 401)

    def test_playlist_track_removal_and_readd_revocation(self):
        # 1. Device 1 crea una playlist con tr_X
        res1 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "playlists": [{
                    "id": "pl_readd",
                    "title": "Re-add Test",
                    "tracks": [{"id": "tr_X", "title": "X"}]
                }],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res1.status_code, 200)
        self.assertEqual([t["id"] for t in res1.json()["playlists"][0]["tracks"]], ["tr_X"])

        # 2. Device 1 rimuove tr_X dalla playlist con tombstone composito plrem:
        res2 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "playlists": [{
                    "id": "pl_readd",
                    "title": "Re-add Test",
                    "tracks": []
                }],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": [{"id": "plrem:pl_readd:tr_X", "deleted_at": time.time()}]
            }
        )
        self.assertEqual(res2.status_code, 200)
        self.assertEqual(res2.json()["playlists"][0]["tracks"], [])
        self.assertIn("plrem:pl_readd:tr_X", [d["id"] for d in res2.json()["deleted_items"]])

        # 3. Device 1 ri-aggiunge tr_X e revoca esplicitamente il tombstone (revoked: true)
        res3 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "playlists": [{
                    "id": "pl_readd",
                    "title": "Re-add Test",
                    "tracks": [{"id": "tr_X", "title": "X"}]
                }],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": [{"id": "plrem:pl_readd:tr_X", "deleted_at": 0, "revoked": True}]
            }
        )
        self.assertEqual(res3.status_code, 200)
        self.assertEqual([t["id"] for t in res3.json()["playlists"][0]["tracks"]], ["tr_X"])
        # Il tombstone deve essere stato rimosso dallo stato persistito
        deleted_ids = [d["id"] for d in res3.json()["deleted_items"]]
        self.assertNotIn("plrem:pl_readd:tr_X", deleted_ids)

        # 4. Un sync successivo (stesso device) NON deve ri-filtrare tr_X
        res4 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "playlists": [{
                    "id": "pl_readd",
                    "title": "Re-add Test",
                    "tracks": [{"id": "tr_X", "title": "X"}]
                }],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res4.status_code, 200)
        self.assertEqual([t["id"] for t in res4.json()["playlists"][0]["tracks"]], ["tr_X"])
        self.assertNotIn("plrem:pl_readd:tr_X", [d["id"] for d in res4.json()["deleted_items"]])

    def test_secondary_device_empty_payload_does_not_wipe_playlists(self):
        # 1. Device 1 crea una playlist con 2 tracce
        res1 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device Primary"},
                "playlists": [{
                    "id": "pl_rock",
                    "title": "Classic Rock",
                    "tracks": [
                        {"id": "tr_1", "title": "Song 1"},
                        {"id": "tr_2", "title": "Song 2"}
                    ]
                }],
                "liked_tracks": [{"id": "fav_1", "title": "Favorite"}],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res1.status_code, 200)
        self.assertEqual(len(res1.json()["playlists"]), 1)
        self.assertEqual(len(res1.json()["playlists"][0]["tracks"]), 2)

        # 2. Device 2 (nuovo/secondario) si collega con 0 playlist e 0 likes (database locale vuoto)
        res2 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev2}"},
            json={
                "device_info": {"device_id": self.dev2, "device_name": "Device Secondary"},
                "playlists": [],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res2.status_code, 200)
        # Il server DEVE preservare la playlist e i preferiti creati da Device 1!
        self.assertEqual(len(res2.json()["playlists"]), 1)
        self.assertEqual(res2.json()["playlists"][0]["id"], "pl_rock")
        self.assertEqual(len(res2.json()["playlists"][0]["tracks"]), 2)
        self.assertEqual(len(res2.json()["liked_tracks"]), 1)

    def test_playlist_tracks_deep_merge_and_order_preservation(self):
        # 1. Device 1 crea playlist con tr_A e tr_B
        self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "playlists": [{
                    "id": "pl_workout",
                    "title": "Workout Hits",
                    "tracks": [
                        {"id": "tr_A", "title": "Alpha"},
                        {"id": "tr_B", "title": "Beta"}
                    ]
                }],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )

        # 2. Device 2 aggiunge tr_C alla stessa playlist Workout Hits
        res2 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev2}"},
            json={
                "device_info": {"device_id": self.dev2, "device_name": "Device 2"},
                "playlists": [{
                    "id": "pl_workout",
                    "title": "Workout Hits",
                    "tracks": [
                        {"id": "tr_C", "title": "Gamma"}
                    ]
                }],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res2.status_code, 200)
        pl = res2.json()["playlists"][0]
        track_ids = [t["id"] for t in pl["tracks"]]
        # L'unione deve contenere tr_A, tr_B, tr_C preservando l'ordine relativo
        self.assertEqual(track_ids, ["tr_A", "tr_B", "tr_C"])
        self.assertEqual(pl["trackCount"], 3)

        # 3. Device 1 elimina tr_B tramite tombstone esplicito
        res3 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "playlists": [],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": [{"id": "plrem:pl_workout:tr_B", "deleted_at": time.time()}]
            }
        )
        self.assertEqual(res3.status_code, 200)
        remaining_track_ids = [t["id"] for t in res3.json()["playlists"][0]["tracks"]]
        self.assertEqual(remaining_track_ids, ["tr_A", "tr_C"])
        self.assertEqual(res3.json()["playlists"][0]["trackCount"], 2)

    def test_recently_played_cross_device_merge(self):
        # 1. Dispositivo A ascolta canzone 1 e 2
        res_a = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device A"},
                "recently_played": [
                    {"id": "track_A1", "title": "Track A1", "playedAt": 1000},
                    {"id": "track_A2", "title": "Track A2", "playedAt": 900}
                ]
            }
        )
        self.assertEqual(res_a.status_code, 200)
        recent_a = [t["id"] for t in res_a.json()["recently_played"]]
        self.assertEqual(recent_a, ["track_A1", "track_A2"])

        # 2. Dispositivo B ascolta canzone B1 con timestamp più recente (1200)
        # e B2 con timestamp intermedio (950)
        res_b = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev2}"},
            json={
                "device_info": {"device_id": self.dev2, "device_name": "Device B"},
                "recently_played": [
                    {"id": "track_B1", "title": "Track B1", "playedAt": 1200},
                    {"id": "track_B2", "title": "Track B2", "playedAt": 950}
                ]
            }
        )
        self.assertEqual(res_b.status_code, 200)
        recent_b = [t["id"] for t in res_b.json()["recently_played"]]
        # L'unione cronologica per timestamp decrescente deve essere:
        # B1 (1200) -> A1 (1000) -> B2 (950) -> A2 (900)
        self.assertEqual(recent_b, ["track_B1", "track_A1", "track_B2", "track_A2"])

        # 3. GET sync_library deve restituire la cronologia unita a entrambi i dispositivi
        get_res = self.client.get(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"}
        )
        self.assertEqual(get_res.status_code, 200)
        get_recent = [t["id"] for t in get_res.json()["recently_played"]]
        self.assertEqual(get_recent, ["track_B1", "track_A1", "track_B2", "track_A2"])

    def test_listening_stats_cross_device_merge(self):
        import json
        # 1. Device 1 invia statistiche con Traccia 1 (5 ascolti, 500 sec)
        stats_dev1 = {
            "totalListeningSeconds": 500,
            "totalPlays": 5,
            "tracks": {
                "t1": {
                    "track": {"id": "t1", "title": "Track 1", "artist": "Artist 1"},
                    "playCount": 5,
                    "listenedSeconds": 500,
                    "lastPlayedAt": 1000
                }
            },
            "days": {
                "2026-09-12": {
                    "day": "2026-09-12",
                    "listenedSeconds": 500,
                    "playCount": 5
                }
            }
        }
        res1 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "listening_stats_json": json.dumps(stats_dev1)
            }
        )
        self.assertEqual(res1.status_code, 200)
        ret1 = json.loads(res1.json().get("listening_stats_json", "{}"))
        self.assertEqual(ret1["totalPlays"], 5)
        self.assertEqual(ret1["totalListeningSeconds"], 500)
        self.assertEqual(ret1["tracks"]["t1"]["playCount"], 5)

        # 2. Device 2 invia statistiche con Traccia 1 parziale (2 ascolti) e Traccia 2 (3 ascolti)
        stats_dev2 = {
            "totalListeningSeconds": 500,
            "totalPlays": 5,
            "tracks": {
                "t1": {
                    "track": {"id": "t1", "title": "Track 1", "artist": "Artist 1"},
                    "playCount": 2,
                    "listenedSeconds": 200,
                    "lastPlayedAt": 800
                },
                "t2": {
                    "track": {"id": "t2", "title": "Track 2", "artist": "Artist 2"},
                    "playCount": 3,
                    "listenedSeconds": 300,
                    "lastPlayedAt": 1100
                }
            },
            "days": {
                "2026-09-12": {
                    "day": "2026-09-12",
                    "listenedSeconds": 200,
                    "playCount": 2
                },
                "2026-09-11": {
                    "day": "2026-09-11",
                    "listenedSeconds": 300,
                    "playCount": 3
                }
            }
        }
        res2 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev2}"},
            json={
                "device_info": {"device_id": self.dev2, "device_name": "Device 2"},
                "listening_stats_json": json.dumps(stats_dev2)
            }
        )
        self.assertEqual(res2.status_code, 200)
        ret2 = json.loads(res2.json().get("listening_stats_json", "{}"))

        # Traccia 1 deve avere max(5, 2) = 5
        self.assertEqual(ret2["tracks"]["t1"]["playCount"], 5)
        self.assertEqual(ret2["tracks"]["t1"]["listenedSeconds"], 500)
        self.assertEqual(ret2["tracks"]["t1"]["lastPlayedAt"], 1000)

        # Traccia 2 deve essere presente con 3 ascolti, 300s
        self.assertEqual(ret2["tracks"]["t2"]["playCount"], 3)
        self.assertEqual(ret2["tracks"]["t2"]["listenedSeconds"], 300)

        # Totali coerenti con la somma delle tracce (5 + 3 = 8 ascolti, 500 + 300 = 800 sec)
        self.assertEqual(ret2["totalPlays"], 8)
        self.assertEqual(ret2["totalListeningSeconds"], 800)

        # 3. GET sync_library deve restituire lo stesso stato a Device 1
        get_res = self.client.get(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"}
        )
        self.assertEqual(get_res.status_code, 200)
        get_stats = json.loads(get_res.json().get("listening_stats_json", "{}"))
        self.assertEqual(get_stats["totalPlays"], 8)
        self.assertEqual(get_stats["totalListeningSeconds"], 800)
        self.assertEqual(get_stats["tracks"]["t1"]["playCount"], 5)
        self.assertEqual(get_stats["tracks"]["t2"]["playCount"], 3)

    def test_hmac_device_bound_token_revocation(self):
        """Un token HMAC emesso con device_id deve essere vincolato al dispositivo: alla
        rimozione da user_devices la sessione va in 401, mentre i token legacy restano validi."""
        import main as backend_main
        # Simula un login: il device viene registrato e il token vi è vincolato.
        backend_main._register_device(self.user_id, self.dev1)
        bound_token = backend_main._generate_auth_token(self.user_id, device_id=self.dev1)
        r = self.client.get("/api/auth/me", headers={"Authorization": f"Bearer {bound_token}"})
        self.assertEqual(r.status_code, 200, r.text)

        with get_db_connection() as conn:
            conn.execute(
                "DELETE FROM user_devices WHERE user_id = ? AND device_id = ?",
                (self.user_id, self.dev1),
            )
            conn.commit()

        r_revoked = self.client.get("/api/auth/me", headers={"Authorization": f"Bearer {bound_token}"})
        self.assertEqual(r_revoked.status_code, 401, "Il token del dispositivo revocato deve fallire")

        legacy_token = backend_main._generate_auth_token(self.user_id)
        r_legacy = self.client.get("/api/auth/me", headers={"Authorization": f"Bearer {legacy_token}"})
        self.assertEqual(r_legacy.status_code, 200, "I token legacy senza claim dev restano validi")

    def test_web_device_registration_and_revocation(self):
        """Verifica la registrazione automatica e la revoca istantanea per i client Web (W11 & B3)."""
        import main as backend_main
        web_dev_id = "web_test_uuid_abc123"

        # 1. Registrazione dispositivo Web
        backend_main._register_device(self.user_id, web_dev_id)

        # 2. Verifica user_devices
        with get_db_connection() as conn:
            conn.row_factory = sqlite3.Row
            row = conn.execute("SELECT * FROM user_devices WHERE user_id = ? AND device_id = ?", (self.user_id, web_dev_id)).fetchone()
            self.assertIsNotNone(row)
            self.assertEqual(row["device_type"], "web")
            self.assertEqual(row["device_name"], "Web Browser")

        # 3. Emissione token vincolato al dispositivo Web
        web_token = backend_main._generate_auth_token(self.user_id, device_id=web_dev_id)
        web_refresh = backend_main._generate_auth_token(self.user_id, token_type="refresh", device_id=web_dev_id)

        # 4. Richiesta autenticata OK
        r = self.client.get("/api/auth/me", headers={"Authorization": f"Bearer {web_token}"})
        self.assertEqual(r.status_code, 200)

        # 5. Revoca tramite endpoint DELETE /api/user/devices/{device_id}
        r_del = self.client.delete(f"/api/user/devices/{web_dev_id}", headers={"Authorization": f"Bearer {web_token}"})
        self.assertEqual(r_del.status_code, 200)
        self.assertEqual(r_del.json().get("status"), "revoked")

        # 6. Il token e il refresh token del web device revocato devono restituire 401 immediato
        r_revoked = self.client.get("/api/auth/me", headers={"Authorization": f"Bearer {web_token}"})
        self.assertEqual(r_revoked.status_code, 401, "Il token del dispositivo web revocato deve restituire 401")

        r_ref = self.client.post("/api/auth/refresh", json={"refresh_token": web_refresh, "device_id": web_dev_id})
        self.assertEqual(r_ref.status_code, 401, "Il refresh token del web device revocato non può rinnovare")

    def test_sync_playlists_lww_metadata(self):
        # 1. Device 1 syncs playlist with initial title at t=1000
        pl_id = "pl_lww_test_1"
        res1 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "liked_tracks": [],
                "playlists": [{
                    "id": pl_id,
                    "title": "Initial Title",
                    "updated_at": 1000,
                    "tracks": [{"id": "t1", "title": "Track 1"}]
                }],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res1.status_code, 200)

        # 2. Device 2 renames playlist to "Newer Title" at t=2000
        res2 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev2}"},
            json={
                "device_info": {"device_id": self.dev2, "device_name": "Device 2"},
                "liked_tracks": [],
                "playlists": [{
                    "id": pl_id,
                    "title": "Newer Title",
                    "updated_at": 2000,
                    "tracks": [{"id": "t1", "title": "Track 1"}]
                }],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res2.status_code, 200)

        # 3. Device 1 reconnects with a stale rename "Stale Rename" at t=1500 (1500 < 2000)
        res3 = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_dev1}"},
            json={
                "device_info": {"device_id": self.dev1, "device_name": "Device 1"},
                "liked_tracks": [],
                "playlists": [{
                    "id": pl_id,
                    "title": "Stale Rename",
                    "updated_at": 1500,
                    "tracks": [{"id": "t1", "title": "Track 1"}]
                }],
                "followed_artists": [],
                "saved_albums": [],
                "deleted_items": []
            }
        )
        self.assertEqual(res3.status_code, 200)
        merged_pls = res3.json()["playlists"]
        self.assertEqual(len(merged_pls), 1)
        # By LWW (Rule B8): "Newer Title" (2000) must win over "Stale Rename" (1500)
        self.assertEqual(merged_pls[0]["title"], "Newer Title")

    def test_user_redeem_pro_alias(self):
        # Clean up any leftover test user
        with get_db_connection() as conn:
            conn.execute("DELETE FROM users WHERE id = ? OR username = ?", ("usr_alias_test", "alias_user"))
            conn.commit()

        now = time.time()
        try:
            with get_db_connection() as conn:
                conn.execute(
                    "INSERT INTO users (id, username, email, password_hash, salt, account_tier, license_code, created_at, last_login, display_name, avatar_url) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    ("usr_alias_test", "alias_user", "alias@test.com", "hash", "salt", "free", None, now, now, "Alias User", None)
                )
                conn.commit()
            token = _create_token("usr_alias_test", "dev_alias")

            # Test POST /api/user/redeem_pro alias
            r = self.client.post(
                "/api/user/redeem_pro",
                headers={"Authorization": f"Bearer {token}"},
                json={"code": "SONORA-VIP-2026"}
            )
            self.assertEqual(r.status_code, 200)
            self.assertTrue(r.json().get("success"))
            self.assertEqual(r.json().get("user", {}).get("account_tier"), "pro")
        finally:
            with get_db_connection() as conn:
                conn.execute("DELETE FROM users WHERE id = ? OR username = ?", ("usr_alias_test", "alias_user"))
                conn.commit()

    def test_web_device_id_login_and_revocation(self):
        from main import _hash_password
        test_uid = "usr_web_revocation_test"
        test_username = "web_revocation_user"
        test_pwd = "Password123!"
        test_dev_id = "web_safari_mac_abc123"
        pwd_hash, salt = _hash_password(test_pwd)
        now = time.time()

        with get_db_connection() as conn:
            conn.execute("DELETE FROM users WHERE id = ? OR username = ?", (test_uid, test_username))
            conn.execute("DELETE FROM user_devices WHERE user_id = ?", (test_uid,))
            conn.execute(
                "INSERT INTO users (id, username, email, password_hash, salt, account_tier, license_code, created_at, last_login, display_name, avatar_url) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (test_uid, test_username, "web_revoc@test.com", pwd_hash, salt, "free", None, now, now, "Web Test User", None)
            )
            conn.commit()

        import main as backend_main
        old_smtp_dev = backend_main.SMTP_DEV_MODE
        backend_main.SMTP_DEV_MODE = True

        try:
            user_agent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
            login_res = self.client.post(
                "/api/auth/login",
                headers={"User-Agent": user_agent},
                json={
                    "username": test_username,
                    "password": test_pwd,
                    "device_id": test_dev_id
                }
            )
            self.assertEqual(login_res.status_code, 200)
            data = login_res.json()
            self.assertTrue(data.get("success"))
            token = data.get("token")
            refresh_tok = data.get("refresh_token")
            self.assertIsNotNone(token)
            self.assertIsNotNone(refresh_tok)

            devs_res = self.client.get(
                "/api/user/devices",
                headers={"Authorization": f"Bearer {token}"}
            )
            self.assertEqual(devs_res.status_code, 200)
            devices = devs_res.json()
            matched = [d for d in devices if d.get("device_id") == test_dev_id]
            self.assertEqual(len(matched), 1)
            self.assertEqual(matched[0].get("device_type"), "web")
            self.assertEqual(matched[0].get("device_name"), "Safari su macOS")
            self.assertTrue(matched[0].get("is_current"))

            del_res = self.client.delete(
                f"/api/user/devices/{test_dev_id}",
                headers={"Authorization": f"Bearer {token}"}
            )
            self.assertEqual(del_res.status_code, 200)
            self.assertEqual(del_res.json().get("status"), "revoked")

            blocked_res = self.client.get(
                "/api/user/devices",
                headers={"Authorization": f"Bearer {token}"}
            )
            self.assertEqual(blocked_res.status_code, 401)
            self.assertIn("revocato", blocked_res.json().get("detail", "").lower())

            refresh_blocked_res = self.client.post(
                "/api/auth/refresh",
                json={
                    "refresh_token": refresh_tok,
                    "device_id": test_dev_id
                }
            )
            self.assertEqual(refresh_blocked_res.status_code, 401)
            self.assertIn("revocato", refresh_blocked_res.json().get("detail", "").lower())
        finally:
            backend_main.SMTP_DEV_MODE = old_smtp_dev
            with get_db_connection() as conn:
                conn.execute("DELETE FROM users WHERE id = ? OR username = ?", (test_uid, test_username))
                conn.execute("DELETE FROM user_devices WHERE user_id = ?", (test_uid,))
                conn.commit()


if __name__ == "__main__":
    unittest.main()


