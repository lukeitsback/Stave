import os
import sys
import time
import json
import unittest
from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
os.environ["SONORA_CACHE_DB"] = os.path.join(os.path.dirname(os.path.abspath(__file__)), "test_community.sqlite3")

import main
from main import app, _open_cache_db, _create_token, party_rooms


class TestCommunityAndFriends(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.client = TestClient(app)

    def setUp(self):
        with _open_cache_db() as conn:
            conn.execute("DELETE FROM friendships")
            conn.execute("DELETE FROM party_invitations")
            conn.execute("DELETE FROM user_devices")
            conn.execute("DELETE FROM user_cloud_libraries")
            conn.execute("DELETE FROM users WHERE id LIKE 'test_user_%'")

            now = time.time()
            conn.execute(
                """
                INSERT OR REPLACE INTO users (id, username, email, password_hash, salt, account_tier, display_name, avatar_url, bio, created_at, last_login)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                ("test_user_alice", "alice", "alice@test.com", "hash", "salt", "pro", "Alice Wonderland", "https://img.test/alice.jpg", "Music lover 🎵", now, now)
            )
            conn.execute(
                """
                INSERT OR REPLACE INTO users (id, username, email, password_hash, salt, account_tier, display_name, avatar_url, bio, created_at, last_login)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                ("test_user_bob", "bob", "bob@test.com", "hash", "salt", "free", "Bob Builder", "https://img.test/bob.jpg", "Building sounds 🔨", now, now)
            )
            conn.execute(
                """
                INSERT OR REPLACE INTO users (id, username, email, password_hash, salt, account_tier, display_name, avatar_url, bio, created_at, last_login)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                ("test_user_charlie", "charlie", "charlie@test.com", "hash", "salt", "free", "Charlie Chaplin", "", "", now, now)
            )

            recents = [
                {
                    "id": "trk_1",
                    "title": "Starboy",
                    "artist": "The Weeknd",
                    "albumArtUrl": "https://img.test/starboy.jpg",
                    "timestamp": now - 60
                }
            ]
            conn.execute(
                """
                INSERT OR REPLACE INTO user_cloud_libraries (user_id, playlists_json, liked_tracks_json, recently_played_json, updated_at)
                VALUES (?, '[]', '[]', ?, ?)
                """,
                ("test_user_alice", json.dumps(recents), now)
            )

        party_rooms.clear()

    def tearDown(self):
        party_rooms.clear()

    def get_auth_header(self, user_id: str) -> dict:
        token = _create_token(user_id)
        return {"Authorization": f"Bearer {token}"}

    def test_friend_request_and_acceptance_symmetric(self):
        alice_header = self.get_auth_header("test_user_alice")
        bob_header = self.get_auth_header("test_user_bob")

        # 1. Alice cannot friend herself
        res = self.client.post("/api/friends/request", json={"target_user_id": "test_user_alice"}, headers=alice_header)
        self.assertEqual(res.status_code, 400)
        self.assertIn("te stesso", res.json()["detail"])

        # 2. Alice sends friend request to Bob
        res = self.client.post("/api/friends/request", json={"target_user_id": "test_user_bob"}, headers=alice_header)
        self.assertEqual(res.status_code, 200)
        self.assertEqual(res.json()["status"], "pending")

        # 3. Duplicate request returns 400
        res = self.client.post("/api/friends/request", json={"target_user_id": "test_user_bob"}, headers=alice_header)
        self.assertEqual(res.status_code, 400)

        # 4. Check Bob's incoming requests
        res = self.client.get("/api/friends/requests", headers=bob_header)
        self.assertEqual(res.status_code, 200)
        data = res.json()
        self.assertEqual(len(data["incoming"]), 1)
        req = data["incoming"][0]
        self.assertEqual(req["user_id"], "test_user_alice")
        self.assertEqual(req["display_name"], "Alice Wonderland")
        self.assertTrue(req["is_pro"])

        # Check Alice's outgoing requests
        res = self.client.get("/api/friends/requests", headers=alice_header)
        self.assertEqual(res.status_code, 200)
        data = res.json()
        self.assertEqual(len(data["outgoing"]), 1)
        self.assertEqual(data["outgoing"][0]["user_id"], "test_user_bob")

        # 5. Bob accepts Alice's request
        res = self.client.post("/api/friends/respond", json={"request_id": req["request_id"], "action": "accept"}, headers=bob_header)
        self.assertEqual(res.status_code, 200)
        self.assertEqual(res.json()["action"], "accept")

        # 6. Verify symmetric database records: dual rows
        with _open_cache_db() as conn:
            rows = conn.execute("SELECT user_id, friend_id, status FROM friendships WHERE status = 'accepted'").fetchall()
            pairs = {(r[0], r[1]) for r in rows}
            self.assertIn(("test_user_alice", "test_user_bob"), pairs)
            self.assertIn(("test_user_bob", "test_user_alice"), pairs)

        # 7. Bob checks friends list: should see Alice with her recently played track
        res = self.client.get("/api/friends", headers=bob_header)
        self.assertEqual(res.status_code, 200)
        friends = res.json()["friends"]
        self.assertEqual(len(friends), 1)
        self.assertEqual(friends[0]["id"], "test_user_alice")
        self.assertEqual(friends[0]["display_name"], "Alice Wonderland")
        self.assertIsNotNone(friends[0]["last_track"])
        self.assertEqual(friends[0]["last_track"]["title"], "Starboy")

        # 8. Alice checks friends list: should see Bob
        res = self.client.get("/api/friends", headers=alice_header)
        self.assertEqual(res.status_code, 200)
        friends = res.json()["friends"]
        self.assertEqual(len(friends), 1)
        self.assertEqual(friends[0]["id"], "test_user_bob")

        # 9. Requests lists are now empty
        res = self.client.get("/api/friends/requests", headers=bob_header)
        self.assertEqual(len(res.json()["incoming"]), 0)
        self.assertEqual(len(res.json()["outgoing"]), 0)

        # 10. Remove friendship
        res = self.client.delete("/api/friends/test_user_bob", headers=alice_header)
        self.assertEqual(res.status_code, 200)
        with _open_cache_db() as conn:
            rows = conn.execute("SELECT * FROM friendships").fetchall()
            self.assertEqual(len(rows), 0)

    def test_cross_request_auto_accept(self):
        alice_header = self.get_auth_header("test_user_alice")
        bob_header = self.get_auth_header("test_user_bob")

        # Alice requests Bob
        res1 = self.client.post("/api/friends/request", json={"target_user_id": "test_user_bob"}, headers=alice_header)
        self.assertEqual(res1.status_code, 200)
        self.assertEqual(res1.json()["status"], "pending")

        # Bob requests Alice -> auto-accepts!
        res2 = self.client.post("/api/friends/request", json={"target_user_id": "test_user_alice"}, headers=bob_header)
        self.assertEqual(res2.status_code, 200)
        self.assertEqual(res2.json()["status"], "accepted")

        # Verify both are friends
        res = self.client.get("/api/friends", headers=alice_header)
        self.assertEqual(len(res.json()["friends"]), 1)

    def test_party_invitations_full_lifecycle(self):
        alice_header = self.get_auth_header("test_user_alice")
        bob_header = self.get_auth_header("test_user_bob")

        # 1. Create party room
        res = self.client.post("/api/party/rooms", headers=alice_header)
        self.assertEqual(res.status_code, 200)
        room_code = res.json()["roomCode"]

        # 2. Alice invites Bob to the party room
        res = self.client.post("/api/party/invitations", json={"room_code": room_code, "receiver_id": "test_user_bob"}, headers=alice_header)
        self.assertEqual(res.status_code, 200)
        invite_id = res.json()["invitation_id"]
        self.assertTrue(invite_id.startswith("pinv_"))

        # 3. Bob queries pending invitations
        res = self.client.get("/api/party/invitations/pending", headers=bob_header)
        self.assertEqual(res.status_code, 200)
        invites = res.json()["invitations"]
        self.assertEqual(len(invites), 1)
        self.assertEqual(invites[0]["id"], invite_id)
        self.assertEqual(invites[0]["room_code"], room_code)
        self.assertEqual(invites[0]["sender_display_name"], "Alice Wonderland")

        # 4. Bob accepts the invitation
        res = self.client.post(f"/api/party/invitations/{invite_id}/respond", json={"action": "accept"}, headers=bob_header)
        self.assertEqual(res.status_code, 200)
        self.assertEqual(res.json()["action"], "accept")
        self.assertEqual(res.json()["room_code"], room_code)

        # 5. Pending invites is now empty
        res = self.client.get("/api/party/invitations/pending", headers=bob_header)
        self.assertEqual(len(res.json()["invitations"]), 0)

    def test_party_invitations_anti_ghost_prevention(self):
        alice_header = self.get_auth_header("test_user_alice")
        bob_header = self.get_auth_header("test_user_bob")

        # Create party room
        res = self.client.post("/api/party/rooms", headers=alice_header)
        room_code = res.json()["roomCode"]

        # Invite Bob
        res = self.client.post("/api/party/invitations", json={"room_code": room_code, "receiver_id": "test_user_bob"}, headers=alice_header)
        invite_id = res.json()["invitation_id"]

        # Simulate room closing / host leaving
        party_rooms.clear()

        # Bob polls pending invitations -> dead room detected, invite purged/expired, 0 invites returned!
        res = self.client.get("/api/party/invitations/pending", headers=bob_header)
        self.assertEqual(res.status_code, 200)
        self.assertEqual(len(res.json()["invitations"]), 0)

        # Bob tries to accept expired invite -> rejected!
        res = self.client.post(f"/api/party/invitations/{invite_id}/respond", json={"action": "accept"}, headers=bob_header)
        self.assertEqual(res.status_code, 400)
        self.assertIn("già terminata", res.json()["detail"])


if __name__ == "__main__":
    unittest.main()
