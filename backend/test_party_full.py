import asyncio
import json
import base64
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


class _MockWebSocket:
    def __init__(self, headers=None, subprotocols=None, query_params=None):
        self.headers = headers or {}
        self.scope = {"subprotocols": subprotocols or []}
        self.query_params = query_params or {}
        self.sent_messages = []
        self.closed = False
        self.close_code = None
        self.close_reason = None
        self.accepted = False
        self.accepted_subprotocol = None
        self._incoming = asyncio.Queue()

    async def accept(self, subprotocol=None):
        self.accepted = True
        self.accepted_subprotocol = subprotocol

    async def send_json(self, data):
        self.sent_messages.append(data)

    async def receive_json(self):
        return await self._incoming.get()

    def push_message(self, msg):
        self._incoming.put_nowait(msg)

    async def close(self, code=1000, reason=""):
        self.closed = True
        self.close_code = code
        self.close_reason = reason


class TestPartyFull(unittest.IsolatedAsyncioTestCase):

    def setUp(self):
        backend_main.party_rooms.clear()
        backend_main._ensure_master_codes()

    async def test_room_creation_authorization(self):
        # 1. No credentials -> 403
        with self.assertRaises(Exception) as ctx:
            await backend_main.create_party_room(_FakeRequest(), backend_main.PartyCreateRequest())
        self.assertEqual(ctx.exception.status_code, 403)

        # 2. Master code -> 200 with roomCode & hostToken
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        self.assertIn("roomCode", res)
        self.assertIn("hostToken", res)
        self.assertEqual(len(res["roomCode"]), 6)
        self.assertTrue(len(res["hostToken"]) >= 20)

    async def test_room_query_and_cleanup(self):
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        code = res["roomCode"]

        # GET room state
        state = await backend_main.get_party_room(code)
        self.assertEqual(state["roomCode"], code)
        self.assertEqual(state["participants"], [])
        self.assertEqual(state["queue"], [])
        self.assertFalse(state["isPlaying"])

        # GET non-existent room -> 404
        with self.assertRaises(Exception) as ctx:
            await backend_main.get_party_room("NONEX1")
        self.assertEqual(ctx.exception.status_code, 404)

    async def test_host_termination_removes_room_and_notifies(self):
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        code = res["roomCode"]
        host_token = res["hostToken"]

        # Aggancia un partecipante fittizio per verificare la notifica di terminazione
        mock_ws = _MockWebSocket()
        backend_main.party_rooms[code]["sockets"]["guest_1"] = mock_ws

        # 403 senza hostToken: la stanza NON deve essere terminata
        with self.assertRaises(Exception) as ctx:
            await backend_main.terminate_party_room(code, _FakeRequest())
        self.assertEqual(ctx.exception.status_code, 403)
        state = await backend_main.get_party_room(code)
        self.assertEqual(state["roomCode"], code)

        # 200 con hostToken: stanza rimossa e partecipanti notificati
        term = await backend_main.terminate_party_room(
            code, _FakeRequest({"x-party-host-token": host_token})
        )
        self.assertTrue(term["success"])
        self.assertTrue(any(m.get("type") == "party_terminated" for m in mock_ws.sent_messages))
        self.assertTrue(mock_ws.closed)

        with self.assertRaises(Exception) as ctx2:
            await backend_main.get_party_room(code)
        self.assertEqual(ctx2.exception.status_code, 404)

    async def test_guest_entitlement_gate(self):
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        code = res["roomCode"]

        # Anonimo (nessuna credenziale): consentito finché il flag di hardening è disattivo.
        state = await backend_main.get_party_room(code, _FakeRequest())
        self.assertEqual(state["roomCode"], code)

        free_id = f"free_{os.urandom(4).hex()}"
        pro_id = f"pro_{os.urandom(4).hex()}"
        now = time.time()
        with backend_main._open_cache_db() as conn:
            for uid, tier in ((free_id, "free"), (pro_id, "pro")):
                conn.execute(
                    """
                    INSERT OR REPLACE INTO users (id, username, email, password_hash, salt, account_tier, license_code, created_at, last_login, display_name, avatar_url)
                    VALUES (?, ?, '', '', '', ?, '', ?, ?, '', '')
                    """,
                    (uid, uid, tier, now, now)
                )

        try:
            free_token = backend_main._generate_auth_token(free_id, device_id="dev_free")
            pro_token = backend_main._generate_auth_token(pro_id, device_id="dev_pro")

            # Account Free con token -> 403
            with self.assertRaises(Exception) as ctx:
                await backend_main.get_party_room(code, _FakeRequest({"Authorization": f"Bearer {free_token}"}))
            self.assertEqual(ctx.exception.status_code, 403)

            # Account Pro con token -> 200
            state_pro = await backend_main.get_party_room(code, _FakeRequest({"Authorization": f"Bearer {pro_token}"}))
            self.assertEqual(state_pro["roomCode"], code)
        finally:
            with backend_main._open_cache_db() as conn:
                conn.execute("DELETE FROM users WHERE id IN (?, ?)", (free_id, pro_id))

    async def test_websocket_auth_via_headers(self):
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        code = res["roomCode"]
        host_token = res["hostToken"]

        old_api_key = backend_main.API_KEY
        try:
            backend_main.API_KEY = "test-secret-key"
            ws_bad = _MockWebSocket(headers={"x-party-participant-id": "p1"})
            await backend_main.party_websocket(ws_bad, code)
            self.assertTrue(ws_bad.closed)
            self.assertEqual(ws_bad.close_code, 1008)

            ws_host = _MockWebSocket(headers={
                "x-api-key": "test-secret-key",
                "x-party-participant-id": "host-p1",
                "x-party-display-name": "Host User",
                "x-party-host-token": host_token
            })
            task = asyncio.create_task(backend_main.party_websocket(ws_host, code))
            await asyncio.sleep(0.05)
            self.assertTrue(ws_host.accepted)

            state = await backend_main.get_party_room(code)
            self.assertEqual(len(state["participants"]), 1)
            self.assertTrue(state["participants"][0]["isHost"])
            self.assertEqual(state["participants"][0]["name"], "Host User")

            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass
        finally:
            backend_main.API_KEY = old_api_key

    async def test_websocket_auth_via_subprotocol(self):
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        code = res["roomCode"]

        old_api_key = backend_main.API_KEY
        try:
            backend_main.API_KEY = "test-secret-key"
            envelope = json.dumps({
                "apiKey": "test-secret-key",
                "participantId": "guest-sub-1",
                "displayName": "Subprotocol Guest",
                "hostToken": ""
            })
            subprotocol = "sonora-auth." + base64.urlsafe_b64encode(envelope.encode()).decode().rstrip("=")

            ws_guest = _MockWebSocket(subprotocols=[subprotocol])
            task = asyncio.create_task(backend_main.party_websocket(ws_guest, code))
            await asyncio.sleep(0.05)
            self.assertTrue(ws_guest.accepted)

            state = await backend_main.get_party_room(code)
            self.assertEqual(len(state["participants"]), 1)
            self.assertFalse(state["participants"][0]["isHost"])
            self.assertEqual(state["participants"][0]["name"], "Subprotocol Guest")

            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass
        finally:
            backend_main.API_KEY = old_api_key

    async def test_websocket_query_credentials_are_rejected(self):
        """Le credenziali (api_key/token) NON devono essere accettate dalla query string:
        l'autenticazione avviene solo via header o envelope subprotocol `sonora-auth.`."""
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        code = res["roomCode"]

        old_api_key = backend_main.API_KEY
        try:
            backend_main.API_KEY = "test-secret-key"
            ws_query = _MockWebSocket(query_params={
                "api_key": "test-secret-key",
                "participant_id": "guest-query-1",
                "name": "Query Guest"
            })
            task = asyncio.create_task(backend_main.party_websocket(ws_query, code))
            await asyncio.sleep(0.05)
            # Nessuna credenziale valida (solo query) -> socket rifiutata e chiusa.
            self.assertFalse(ws_query.accepted)
            self.assertTrue(ws_query.closed)

            state = await backend_main.get_party_room(code)
            self.assertEqual(len(state["participants"]), 0)

            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass
        finally:
            backend_main.API_KEY = old_api_key

    async def test_party_flow_queue_and_permissions(self):
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        code = res["roomCode"]
        host_token = res["hostToken"]

        ws_host = _MockWebSocket(headers={
            "x-party-participant-id": "host-1",
            "x-party-display-name": "Host",
            "x-party-host-token": host_token
        })
        ws_guest = _MockWebSocket(headers={
            "x-party-participant-id": "guest-1",
            "x-party-display-name": "Guest"
        })

        task_host = asyncio.create_task(backend_main.party_websocket(ws_host, code))
        task_guest = asyncio.create_task(backend_main.party_websocket(ws_guest, code))
        await asyncio.sleep(0.05)

        # 1. Guest add_track is DENIED while allowGuestControls is False (enforced server-side)
        ws_guest.push_message({
            "action": "add_track",
            "track": {
                "id": "t1",
                "title": "Song 1",
                "artist": "Artist 1",
                "durationSeconds": 180
            }
        })
        await asyncio.sleep(0.05)
        state_denied = await backend_main.get_party_room(code)
        self.assertEqual(len(state_denied["queue"]), 0, "Guest senza permessi NON deve aggiungere tracce")
        self.assertFalse(state_denied["allowGuestControls"])

        # 2. Host adds the first track (host sempre autorizzato)
        ws_host.push_message({
            "action": "add_track",
            "track": {
                "id": "t1",
                "title": "Song 1",
                "artist": "Artist 1",
                "durationSeconds": 180
            }
        })
        await asyncio.sleep(0.05)
        self.assertTrue(len(ws_host.sent_messages) >= 2)
        latest_state = ws_host.sent_messages[-1]
        self.assertEqual(len(latest_state["queue"]), 1)
        self.assertEqual(latest_state["queue"][0]["track"]["id"], "t1")
        self.assertEqual(latest_state["queue"][0]["addedByName"], "Host")
        self.assertTrue(latest_state["isPlaying"])
        self.assertEqual(latest_state["currentQueueItemId"], latest_state["queue"][0]["queueItemId"])
        q1_id = latest_state["currentQueueItemId"]

        # 3. Host adds a second track
        ws_host.push_message({
            "action": "add_track",
            "track": {
                "id": "t2",
                "title": "Song 2",
                "artist": "Artist 2",
                "durationSeconds": 240
            }
        })
        await asyncio.sleep(0.05)
        latest_state = ws_host.sent_messages[-1]
        self.assertEqual(len(latest_state["queue"]), 2)
        q2_id = latest_state["queue"][1]["queueItemId"]

        # 4. Guest tries to pause when allowGuestControls is False (should be IGNORED)
        self.assertFalse(latest_state["allowGuestControls"])
        ws_guest.push_message({
            "action": "play_pause",
            "isPlaying": False
        })
        await asyncio.sleep(0.05)
        state_now = await backend_main.get_party_room(code)
        self.assertTrue(state_now["isPlaying"])

        # 4. Host enables guest controls
        ws_host.push_message({
            "action": "set_permissions",
            "allowGuestControls": True
        })
        await asyncio.sleep(0.05)
        latest_state = ws_host.sent_messages[-1]
        self.assertTrue(latest_state["allowGuestControls"])

        # 5. Now guest pauses
        ws_guest.push_message({
            "action": "play_pause",
            "isPlaying": False
        })
        await asyncio.sleep(0.05)
        latest_state = ws_host.sent_messages[-1]
        self.assertFalse(latest_state["isPlaying"])

        # 6. Guest moves track 2 to position 0
        ws_guest.push_message({
            "action": "move_track",
            "queueItemId": q2_id,
            "toIndex": 0
        })
        await asyncio.sleep(0.05)
        latest_state = ws_host.sent_messages[-1]
        self.assertEqual(latest_state["queue"][0]["queueItemId"], q2_id)
        self.assertEqual(latest_state["queue"][1]["queueItemId"], q1_id)

        # 7. Host syncs playback position (broadcast excludes host to prevent echo)
        host_msg_count_before = len(ws_host.sent_messages)
        ws_host.push_message({
            "action": "sync_playback",
            "queueItemId": q2_id,
            "isPlaying": True,
            "positionMs": 45000
        })
        await asyncio.sleep(0.05)
        self.assertEqual(len(ws_host.sent_messages), host_msg_count_before)
        latest_state = ws_guest.sent_messages[-1]
        self.assertTrue(latest_state["isPlaying"])
        self.assertEqual(latest_state["positionMs"], 45000)
        self.assertEqual(latest_state["positionSeconds"], 45)

        # 8. Guest removes current track
        ws_guest.push_message({
            "action": "remove_track",
            "queueItemId": q2_id
        })
        await asyncio.sleep(0.05)
        latest_state = ws_host.sent_messages[-1]
        self.assertEqual(len(latest_state["queue"]), 1)
        self.assertEqual(latest_state["queue"][0]["queueItemId"], q1_id)
        self.assertEqual(latest_state["currentQueueItemId"], q1_id)

        # 9. Next / Previous wrapping tests
        ws_host.push_message({
            "action": "add_track",
            "track": {
                "id": "t3",
                "title": "Song 3",
                "artist": "Artist 3",
                "durationSeconds": 200
            }
        })
        await asyncio.sleep(0.05)
        latest_state = ws_host.sent_messages[-1]
        self.assertEqual(len(latest_state["queue"]), 2)
        q3_id = latest_state["queue"][1]["queueItemId"]

        # Call next
        ws_guest.push_message({"action": "next"})
        await asyncio.sleep(0.05)
        latest_state = ws_host.sent_messages[-1]
        self.assertEqual(latest_state["currentQueueItemId"], q3_id)

        # Call previous
        ws_guest.push_message({"action": "previous"})
        await asyncio.sleep(0.05)
        latest_state = ws_host.sent_messages[-1]
        self.assertEqual(latest_state["currentQueueItemId"], q1_id)

        task_host.cancel()
        task_guest.cancel()
        for t in (task_host, task_guest):
            try:
                await t
            except asyncio.CancelledError:
                pass

    async def test_reconnection_preserves_slot(self):
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-HOST-01")
        )
        code = res["roomCode"]

        # Guest connects with socket 1
        ws_guest1 = _MockWebSocket(headers={
            "x-party-participant-id": "guest-reconnect-test",
            "x-party-display-name": "Guest Old"
        })
        task1 = asyncio.create_task(backend_main.party_websocket(ws_guest1, code))
        await asyncio.sleep(0.05)

        # Guest reconnects with socket 2 (same participant ID) before socket 1 terminates
        ws_guest2 = _MockWebSocket(headers={
            "x-party-participant-id": "guest-reconnect-test",
            "x-party-display-name": "Guest New"
        })
        task2 = asyncio.create_task(backend_main.party_websocket(ws_guest2, code))
        await asyncio.sleep(0.05)

        # Socket 1 closes
        task1.cancel()
        try:
            await task1
        except asyncio.CancelledError:
            pass
        await asyncio.sleep(0.05)

        # Room must still have the guest connected via socket 2
        state = await backend_main.get_party_room(code)
        self.assertEqual(len(state["participants"]), 1)
        self.assertEqual(state["participants"][0]["id"], "guest-reconnect-test")
        self.assertEqual(state["participants"][0]["name"], "Guest New")

        task2.cancel()
        try:
            await task2
        except asyncio.CancelledError:
            pass

    async def test_cross_platform_android_web_interoperability(self):
        # 1. Android Phone creates Room
        res = await backend_main.create_party_room(
            _FakeRequest(),
            backend_main.PartyCreateRequest(license_code="SONORA-VIP-2026", device_id="DEV-PHONE-HOST")
        )
        code = res["roomCode"]
        host_token = res["hostToken"]

        # 2. Android Phone connects as Host via HTTP upgrade headers (standard Kotlin PartyClient)
        ws_phone = _MockWebSocket(headers={
            "x-party-participant-id": "android-phone-001",
            "x-party-display-name": "Luca (Android)",
            "x-party-host-token": host_token
        })
        task_phone = asyncio.create_task(backend_main.party_websocket(ws_phone, code))
        await asyncio.sleep(0.05)

        # 3. Web Player connects as Guest via Sec-WebSocket-Protocol envelope
        web_envelope = {
            "apiKey": "",
            "participantId": "web-browser-002",
            "displayName": "Chrome (PC)",
            "hostToken": "",
            "licenseCode": "SONORA-VIP-2026"
        }
        b64_env = base64.urlsafe_b64encode(json.dumps(web_envelope).encode("utf-8")).decode("utf-8")
        ws_web = _MockWebSocket(
            subprotocols=[f"sonora-auth.{b64_env}"],
            query_params={"user_id": "web-browser-002"}
        )
        task_web = asyncio.create_task(backend_main.party_websocket(ws_web, code))
        await asyncio.sleep(0.05)

        self.assertTrue(ws_web.accepted)
        self.assertEqual(ws_web.accepted_subprotocol, f"sonora-auth.{b64_env}")

        # Both clients should receive state broadcast with 2 participants
        self.assertTrue(len(ws_phone.sent_messages) > 0)
        self.assertTrue(len(ws_web.sent_messages) > 0)
        state = ws_web.sent_messages[-1]
        self.assertEqual(state["type"], "state")
        self.assertEqual(len(state["participants"]), 2)
        self.assertTrue(state["participants"][0]["isHost"])
        self.assertEqual(state["participants"][0]["name"], "Luca (Android)")
        self.assertFalse(state["participants"][1]["isHost"])
        self.assertEqual(state["participants"][1]["name"], "Chrome (PC)")

        # 4. Web sends NTP ping (using party_ping action)
        ws_web.push_message({"action": "party_ping", "type": "party_ping", "clientSendMs": 1726000000000})
        await asyncio.sleep(0.05)
        pong = ws_web.sent_messages[-1]
        self.assertEqual(pong["type"], "party_pong")
        self.assertEqual(pong["clientSendMs"], 1726000000000)

        # 5. Android Host enables guest controls via set_permissions
        ws_phone.push_message({"action": "set_permissions", "allowGuestControls": True})
        await asyncio.sleep(0.05)
        web_state = ws_web.sent_messages[-1]
        self.assertTrue(web_state["allowGuestControls"])

        # 6. Web Guest adds track to queue
        ws_web.push_message({
            "action": "host_play_track",
            "type": "play_track",
            "track": {
                "id": "cross_sync_1",
                "title": "Cross-Platform Anthem",
                "artist": "Sonora Ensemble",
                "durationSeconds": 240
            }
        })
        await asyncio.sleep(0.05)

        phone_state = ws_phone.sent_messages[-1]
        self.assertTrue(phone_state["isPlaying"])
        self.assertEqual(len(phone_state["queue"]), 1)
        self.assertEqual(phone_state["queue"][0]["track"]["title"], "Cross-Platform Anthem")
        self.assertEqual(phone_state["queue"][0]["addedByName"], "Chrome (PC)")

        # 7. Web sends play_pause with explicit positionSeconds (W13 seek synchronization)
        ws_web.push_message({
            "action": "play_pause",
            "isPlaying": True,
            "positionSeconds": 65
        })
        await asyncio.sleep(0.05)
        seek_state = ws_phone.sent_messages[-1]
        self.assertTrue(seek_state["isPlaying"])
        self.assertEqual(seek_state["positionSeconds"], 65)
        self.assertEqual(seek_state["positionMs"], 65000)

        # 8. Web sends stop action
        ws_web.push_message({
            "action": "stop"
        })
        await asyncio.sleep(0.05)
        stop_state = ws_phone.sent_messages[-1]
        self.assertFalse(stop_state["isPlaying"])
        self.assertEqual(stop_state["positionSeconds"], 0)
        self.assertEqual(stop_state["positionMs"], 0)

        task_phone.cancel()
        task_web.cancel()
        for t in (task_phone, task_web):
            try:
                await t
            except asyncio.CancelledError:
                pass


if __name__ == "__main__":
    unittest.main()
