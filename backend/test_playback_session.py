import os
import sys
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main as backend_main


class _FakeRequest:
    def __init__(self, headers: dict = None):
        self.headers = headers or {}


class TestPlaybackSession(unittest.TestCase):

    def setUp(self):
        backend_main.active_playback_sessions.clear()
        # La registrazione ora fallisce con 503 se non c'è un mailer: la suite gira in dev mode.
        self._orig_smtp_dev = backend_main.SMTP_DEV_MODE
        backend_main.SMTP_DEV_MODE = True
        # Register a test user
        self.username = f"user_session_{os.urandom(4).hex()}"
        reg = backend_main.register_user(
            backend_main.UserRegisterRequest(
                username=self.username,
                password="TestPassword123",
                email=f"{self.username}@test.com"
            )
        )
        self.user_id = reg["user"]["id"]
        self.token = reg["token"]
        self.auth_headers = {"Authorization": f"Bearer {self.token}"}

    def tearDown(self):
        backend_main.SMTP_DEV_MODE = self._orig_smtp_dev

    def test_unauthenticated_rejected(self):
        with self.assertRaises(Exception) as ctx:
            backend_main.playback_session_heartbeat(
                backend_main.PlaybackHeartbeatRequest(device_id="DEV-A"),
                _FakeRequest({})
            )
        self.assertEqual(ctx.exception.status_code, 401)

    def test_single_device_start_and_heartbeat(self):
        # 1. Device A starts playback
        res_start = backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Samsung S23",
                track_id="t1",
                track_title="Song 1",
                is_playing=True,
                action="start"
            ),
            _FakeRequest(self.auth_headers)
        )
        self.assertEqual(res_start["status"], "ACTIVE")
        self.assertEqual(res_start["active_device_id"], "DEV-A")

        # 2. Check active session
        active = backend_main.get_active_playback_session(_FakeRequest(self.auth_headers))
        self.assertTrue(active["has_active_playback"])
        self.assertEqual(active["device_id"], "DEV-A")
        self.assertEqual(active["device_name"], "Samsung S23")
        self.assertEqual(active["track_id"], "t1")

        # 3. Device A sends regular heartbeat -> remains ACTIVE
        res_hb = backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Samsung S23",
                track_id="t1",
                is_playing=True,
                action="heartbeat"
            ),
            _FakeRequest(self.auth_headers)
        )
        self.assertEqual(res_hb["status"], "ACTIVE")

    def test_multi_device_takeover_and_preemption(self):
        # 1. Device A starts playback
        backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Pixel 8",
                track_id="t1",
                track_title="Song 1",
                is_playing=True,
                action="start"
            ),
            _FakeRequest(self.auth_headers)
        )

        # 2. Device B takes over by starting playback with same account
        res_takeover = backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-B",
                device_name="Desktop PC",
                track_id="t2",
                track_title="Song 2",
                is_playing=True,
                action="start"
            ),
            _FakeRequest(self.auth_headers)
        )
        self.assertEqual(res_takeover["status"], "ACTIVE")
        self.assertEqual(res_takeover["active_device_id"], "DEV-B")

        # 3. Device A sends next heartbeat -> must be notified of PAUSED_BY_OTHER_DEVICE
        res_dev_a = backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Pixel 8",
                track_id="t1",
                is_playing=True,
                action="heartbeat"
            ),
            _FakeRequest(self.auth_headers)
        )
        self.assertEqual(res_dev_a["status"], "PAUSED_BY_OTHER_DEVICE")
        self.assertEqual(res_dev_a["active_device_id"], "DEV-B")
        self.assertEqual(res_dev_a["active_device_name"], "Desktop PC")

    def test_stop_releases_session(self):
        # Start on Device A
        backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Pixel 8",
                track_id="t1",
                is_playing=True,
                action="start"
            ),
            _FakeRequest(self.auth_headers)
        )

        # Device A stops
        res_stop = backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Pixel 8",
                action="stop"
            ),
            _FakeRequest(self.auth_headers)
        )
        self.assertEqual(res_stop["status"], "STOPPED")

        # Active check should now return False
        active = backend_main.get_active_playback_session(_FakeRequest(self.auth_headers))
        self.assertFalse(active["has_active_playback"])

    def test_session_ttl_is_90_seconds(self):
        self.assertEqual(backend_main.PLAYBACK_SESSION_TTL_SECONDS, 90.0)

    def test_heartbeat_at_50_seconds_maintains_session(self):
        # 1. Start on Device A
        backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Pixel 8",
                track_id="t1",
                is_playing=True,
                action="start"
            ),
            _FakeRequest(self.auth_headers)
        )

        # 2. Simulate 50 seconds passing (well beyond old 25s TTL, within new 90s TTL)
        with backend_main.playback_sessions_lock:
            backend_main.active_playback_sessions[self.user_id]["last_seen"] = time.time() - 50.0

        # Session must still be active
        active = backend_main.get_active_playback_session(_FakeRequest(self.auth_headers))
        self.assertTrue(active["has_active_playback"])
        self.assertEqual(active["device_id"], "DEV-A")

        # Heartbeat at 50s must succeed and stay ACTIVE
        res_hb = backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Pixel 8",
                track_id="t1",
                is_playing=True,
                action="heartbeat"
            ),
            _FakeRequest(self.auth_headers)
        )
        self.assertEqual(res_hb["status"], "ACTIVE")

    def test_heartbeat_after_90_seconds_expires_session(self):
        # 1. Start on Device A
        backend_main.playback_session_heartbeat(
            backend_main.PlaybackHeartbeatRequest(
                device_id="DEV-A",
                device_name="Pixel 8",
                track_id="t1",
                is_playing=True,
                action="start"
            ),
            _FakeRequest(self.auth_headers)
        )

        # 2. Simulate 95 seconds passing (beyond new 90s TTL)
        with backend_main.playback_sessions_lock:
            backend_main.active_playback_sessions[self.user_id]["last_seen"] = time.time() - 95.0

        # Session must be considered expired
        active = backend_main.get_active_playback_session(_FakeRequest(self.auth_headers))
        self.assertFalse(active["has_active_playback"])


if __name__ == "__main__":
    unittest.main()

