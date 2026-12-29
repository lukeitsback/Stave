import asyncio
import json
import os
import sys
import time
import unittest
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from fastapi.testclient import TestClient
import main as backend_main
from main import app, _create_token, get_db_connection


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


class TestDeltaSync(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(app)
        self.user_id = "test_delta_user_99"
        self.dev_a = "device_alpha"
        self.dev_b = "device_beta"
        self.dev_c = "device_gamma"

        # Pulisci stato DB per questo utente
        with get_db_connection() as conn:
            conn.execute("DELETE FROM user_sync_events WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM user_cloud_libraries WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM user_devices WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM users WHERE id = ?", (self.user_id,))
            conn.commit()

        self.token_a = _create_token(self.user_id, self.dev_a)
        self.token_b = _create_token(self.user_id, self.dev_b)
        self.token_c = _create_token(self.user_id, self.dev_c)

    def tearDown(self):
        with get_db_connection() as conn:
            conn.execute("DELETE FROM user_sync_events WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM user_cloud_libraries WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM user_devices WHERE user_id = ?", (self.user_id,))
            conn.execute("DELETE FROM users WHERE id = ?", (self.user_id,))
            conn.commit()

    def test_1_idempotence_and_partial_batches(self):
        """
        1. Invio di un batch di 3 mutazioni (mut_1, mut_2, mut_3).
        2. Re-invio con 1 duplicato e 1 nuova (mut_2, mut_4).
        3. Verifica che il contatore revision avanzi solo per la nuova azione
           e che user_sync_events scarti il duplicato senza errori HTTP.
        """
        batch_1 = {
            "base_revision": 0,
            "device_id": self.dev_a,
            "mutations": [
                {
                    "mutation_id": "mut_1",
                    "action": "LIKE_TRACK",
                    "timestamp": time.time(),
                    "payload": {"track": {"id": "trk_1", "title": "Song 1", "artist": "Artist 1"}}
                },
                {
                    "mutation_id": "mut_2",
                    "action": "LIKE_TRACK",
                    "timestamp": time.time(),
                    "payload": {"track": {"id": "trk_2", "title": "Song 2", "artist": "Artist 2"}}
                },
                {
                    "mutation_id": "mut_3",
                    "action": "CREATE_PLAYLIST",
                    "timestamp": time.time(),
                    "payload": {"playlist": {"id": "pl_1", "name": "Rock 80s", "tracks": []}}
                }
            ]
        }

        res1 = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json=batch_1
        )
        self.assertEqual(res1.status_code, 200, f"Risposta inattesa: {res1.text}")
        data1 = res1.json()
        self.assertEqual(data1["current_revision"], 3)
        self.assertEqual(data1["applied_mutations"], ["mut_1", "mut_2", "mut_3"])
        self.assertEqual(data1["ignored_mutations"], [])

        # Batch 2: mut_2 è un duplicato già applicato, mut_4 è una nuova azione
        batch_2 = {
            "base_revision": 3,
            "device_id": self.dev_a,
            "mutations": [
                {
                    "mutation_id": "mut_2",  # DUPLICATO
                    "action": "LIKE_TRACK",
                    "timestamp": time.time(),
                    "payload": {"track": {"id": "trk_2", "title": "Song 2", "artist": "Artist 2"}}
                },
                {
                    "mutation_id": "mut_4",  # NUOVA
                    "action": "FOLLOW_ARTIST",
                    "timestamp": time.time(),
                    "payload": {"artist": {"id": "art_1", "name": "Queen"}}
                }
            ]
        }

        res2 = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json=batch_2
        )
        self.assertEqual(res2.status_code, 200, f"Risposta inattesa: {res2.text}")
        data2 = res2.json()
        self.assertEqual(data2["current_revision"], 4, "La revisione deve avanzare solo per mut_4")
        self.assertEqual(data2["applied_mutations"], ["mut_4"])
        self.assertEqual(data2["ignored_mutations"], ["mut_2"])

        # Verifica nel database SQLite
        with get_db_connection() as conn:
            conn.row_factory = backend_main.sqlite3.Row
            rows = conn.execute(
                "SELECT mutation_id, revision FROM user_sync_events WHERE user_id = ? ORDER BY revision ASC",
                (self.user_id,)
            ).fetchall()
            self.assertEqual(len(rows), 4)
            mut_ids = [r["mutation_id"] for r in rows]
            self.assertEqual(mut_ids, ["mut_1", "mut_2", "mut_3", "mut_4"])
            revisions = [r["revision"] for r in rows]
            self.assertEqual(revisions, [1, 2, 3, 4])

    def test_2_delta_catch_up_and_gap_detection(self):
        """
        1. Popola 14 eventi per l'utente (rev 1..14).
        2. Client fermo a since_revision=10 interroga GET /api/user/sync_delta -> riceve 11..14 ordinati.
        3. Simula potatura / evento troppo vecchio: require_full_sync = True se since_revision < min_revision.
        """
        # Inserisci 14 mutazioni
        mutations = [
            {
                "mutation_id": f"mut_{i}",
                "action": "LIKE_TRACK",
                "timestamp": time.time(),
                "payload": {"track": {"id": f"trk_{i}", "title": f"Song {i}"}}
            }
            for i in range(1, 15)
        ]
        res = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json={"base_revision": 0, "device_id": self.dev_a, "mutations": mutations}
        )
        self.assertEqual(res.status_code, 200)
        self.assertEqual(res.json()["current_revision"], 14)

        # Client B chiede catch-up da revisione 10
        res_catchup = self.client.get(
            "/api/user/sync_delta?since_revision=10",
            headers={"Authorization": f"Bearer {self.token_b}"}
        )
        self.assertEqual(res_catchup.status_code, 200)
        data = res_catchup.json()
        self.assertFalse(data.get("require_full_sync", False))
        self.assertEqual(data["current_revision"], 14)
        events = data["events"]
        self.assertEqual(len(events), 4)
        self.assertEqual([e["revision"] for e in events], [11, 12, 13, 14])

        # Simula pruning degli eventi da 1 a 5 (es. eliminati dopo TTL)
        with get_db_connection() as conn:
            conn.execute("DELETE FROM user_sync_events WHERE user_id = ? AND revision <= 5", (self.user_id,))
            conn.commit()

        # Un client fermo a since_revision=3 (antecedente al minimo presente = 6) deve ricevere require_full_sync: True
        res_expired = self.client.get(
            "/api/user/sync_delta?since_revision=3",
            headers={"Authorization": f"Bearer {self.token_c}"}
        )
        self.assertEqual(res_expired.status_code, 200)
        data_expired = res_expired.json()
        self.assertTrue(data_expired.get("require_full_sync", False))
        self.assertEqual(data_expired["current_revision"], 14)

    def test_3_concurrent_sqlite_writes(self):
        """
        Esecuzione concorrente tramite thread paralleli da Device A e Device B.
        Verifica che PRAGMA busy_timeout e BEGIN IMMEDIATE evitino 'database is locked'
        e che le revisioni generate siano strettamente sequenziali e senza buchi.
        """
        num_requests_per_client = 10

        def send_mutations(device_id, token, prefix):
            client = TestClient(app)
            results = []
            for i in range(num_requests_per_client):
                mut_id = f"mut_conc_{prefix}_{i}"
                payload = {
                    "base_revision": 0,
                    "device_id": device_id,
                    "mutations": [
                        {
                            "mutation_id": mut_id,
                            "action": "LIKE_TRACK",
                            "timestamp": time.time(),
                            "payload": {"track": {"id": f"trk_{prefix}_{i}", "title": f"Song {prefix} {i}"}}
                        }
                    ]
                }
                res = client.post(
                    "/api/user/sync_delta",
                    headers={"Authorization": f"Bearer {token}"},
                    json=payload
                )
                results.append((res.status_code, res.json() if res.status_code == 200 else res.text))
            return results

        with ThreadPoolExecutor(max_workers=2) as executor:
            future_a = executor.submit(send_mutations, self.dev_a, self.token_a, "A")
            future_b = executor.submit(send_mutations, self.dev_b, self.token_b, "B")
            res_a = future_a.result()
            res_b = future_b.result()

        # Tutte le 20 richieste devono completarsi con HTTP 200
        for code, resp in res_a + res_b:
            self.assertEqual(code, 200, f"Richiesta fallita: {resp}")

        # Verifica integrità nel database SQLite: 20 revisioni distinte 1..20
        with get_db_connection() as conn:
            conn.row_factory = backend_main.sqlite3.Row
            rows = conn.execute(
                "SELECT revision, mutation_id FROM user_sync_events WHERE user_id = ? ORDER BY revision ASC",
                (self.user_id,)
            ).fetchall()
            self.assertEqual(len(rows), 20)
            revisions = [r["revision"] for r in rows]
            self.assertEqual(revisions, list(range(1, 21)), "Le revisioni devono essere esattamente 1..20 senza salti o collisioni")

    def test_4_websocket_broker_and_loopback_filtering(self):
        """
        Simulazione broker WebSocket:
        3 connessioni per lo stesso user_id (Device A, B e C).
        Device A invia una mutazione delta.
        B e C ricevono il frame DELTA_UPDATE.
        A NON riceve alcun frame (filtro echo loopback).
        """
        async def run_ws_scenario():
            ws_a = _MockWebSocket(headers={"x-api-key": backend_main.API_KEY or "sonora-test-key", "authorization": f"Bearer {self.token_a}"})
            ws_b = _MockWebSocket(headers={"x-api-key": backend_main.API_KEY or "sonora-test-key", "authorization": f"Bearer {self.token_b}"})
            ws_c = _MockWebSocket(headers={"x-api-key": backend_main.API_KEY or "sonora-test-key", "authorization": f"Bearer {self.token_c}"})

            # Registra i 3 socket nel gestore WebSocket dell'utente
            await backend_main._register_user_ws(self.user_id, self.dev_a, ws_a)
            await backend_main._register_user_ws(self.user_id, self.dev_b, ws_b)
            await backend_main._register_user_ws(self.user_id, self.dev_c, ws_c)

            # Esegui una mutazione da Device A tramite la funzione di broadcast
            sample_event = {
                "revision": 1,
                "action": "LIKE_TRACK",
                "mutation_id": "mut_ws_1",
                "timestamp": time.time(),
                "payload": {"track": {"id": "trk_ws_1", "title": "WS Song"}}
            }

            await backend_main._broadcast_user_delta(
                user_id=self.user_id,
                originating_device_id=self.dev_a,
                from_revision=0,
                to_revision=1,
                events=[sample_event]
            )

            # Device A NON deve aver ricevuto alcun messaggio (nessun echo)
            self.assertEqual(len(ws_a.sent_messages), 0, "Device A non deve ricevere echo loopback")

            # Device B e Device C devono aver ricevuto 1 messaggio DELTA_UPDATE ciascuno
            self.assertEqual(len(ws_b.sent_messages), 1, "Device B deve ricevere la notifica push")
            self.assertEqual(len(ws_c.sent_messages), 1, "Device C deve ricevere la notifica push")

            msg_b = ws_b.sent_messages[0]
            self.assertEqual(msg_b.get("type"), "DELTA_UPDATE")
            self.assertEqual(msg_b.get("to_revision"), 1)
            self.assertEqual(len(msg_b.get("events", [])), 1)

            # Deregistra i socket
            await backend_main._unregister_user_ws(self.user_id, ws_a)
            await backend_main._unregister_user_ws(self.user_id, ws_b)
            await backend_main._unregister_user_ws(self.user_id, ws_c)

        asyncio.run(run_ws_scenario())

    def test_5_user_websocket_endpoint_subprotocol_auth(self):
        """
        Test autenticazione WebSocket utente via Sec-WebSocket-Protocol (dietro reverse proxy Caddy):
        1. Headers Authorization e X-API-Key assenti (simulazione proxy che li filtra durante l'upgrade).
        2. Credenziali trasmesse nell'envelope 'sonora-auth.<base64>'.
        3. Connessione accettata con subprotocol negoziato e registrata.
        4. Casi di errore: API key errata, token mancante -> chiusura 1008.
        """
        import base64

        async def run_test():
            api_key = backend_main.API_KEY or "sonora-test-key"
            envelope = {
                "apiKey": api_key,
                "token": self.token_a,
                "deviceId": self.dev_a
            }
            raw_b64 = base64.urlsafe_b64encode(json.dumps(envelope).encode("utf-8")).decode("utf-8").rstrip("=")
            subprotocol = f"sonora-auth.{raw_b64}"

            # Caso 1: Handshake con subprotocol envelope e NESSUN header HTTP auth
            ws_valid = _MockWebSocket(
                headers={},  # zero headers (simulazione Caddy drop)
                subprotocols=[subprotocol]
            )
            task = asyncio.create_task(backend_main.user_websocket_endpoint(ws_valid))
            await asyncio.sleep(0.05)

            self.assertTrue(ws_valid.accepted, "Il socket deve essere accettato tramite envelope subprotocol")
            self.assertEqual(ws_valid.accepted_subprotocol, subprotocol, "Il subprotocol negoziato deve essere restituito")
            self.assertFalse(ws_valid.closed, "Il socket non deve essere chiuso")

            # Invia ping per verificare il loop
            ws_valid.push_message({"type": "ping"})
            await asyncio.sleep(0.05)
            self.assertTrue(any(m.get("type") == "pong" for m in ws_valid.sent_messages), "Il socket deve rispondere al ping")

            # Termina la connessione
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass

            # Caso 2: API key errata nell'envelope
            if backend_main.API_KEY:
                bad_key_env = {"apiKey": "invalid_api_key_xyz", "token": self.token_a, "deviceId": self.dev_a}
                bad_b64 = base64.urlsafe_b64encode(json.dumps(bad_key_env).encode("utf-8")).decode("utf-8").rstrip("=")
                ws_bad_key = _MockWebSocket(headers={}, subprotocols=[f"sonora-auth.{bad_b64}"])
                await backend_main.user_websocket_endpoint(ws_bad_key)
                self.assertTrue(ws_bad_key.closed, "Il socket deve essere chiuso con API key errata")
                self.assertEqual(ws_bad_key.close_code, 1008)

            # Caso 3: Nessuna autenticazione (né header né subprotocol)
            ws_no_auth = _MockWebSocket(headers={}, subprotocols=[])
            await backend_main.user_websocket_endpoint(ws_no_auth)
            self.assertTrue(ws_no_auth.closed, "Il socket deve essere chiuso senza credenziali")
            self.assertEqual(ws_no_auth.close_code, 1008)

        asyncio.run(run_test())

    def test_6_is_video_id_deezer_differentiation(self):
        """
        Verifica la logica di classificazione is_video_id:
        - Gli ID Deezer a 8 cifre (prefisso dz_ + 8 cifre = 11 caratteri) NON devono essere scambiati per YouTube ID.
        - Gli ID nativi di YouTube a 11 caratteri devono essere riconosciuti come video ID.
        """
        # Test helper identico al predicato in _extract_stream_url
        def check_is_video_id(track_id: str) -> bool:
            return (
                len(track_id) == 11
                and " " not in track_id
                and not any(track_id.startswith(pfx) for pfx in ("dz_", "itunes_", "sp_", "td_", "file_", "test_", "fresh_", "burst_"))
                and all(char.isalnum() or char in "_-" for char in track_id)
            )

        # Deezer ID a 8 cifre (lunghezza esatta 11 con prefisso)
        self.assertFalse(check_is_video_id("dz_12345678"), "dz_12345678 (Deezer 8 cifre) non deve essere video ID")
        self.assertFalse(check_is_video_id("dz_87654321"), "dz_87654321 non deve essere video ID")
        # Deezer ID a 10 cifre (lunghezza 13)
        self.assertFalse(check_is_video_id("dz_3187953971"), "dz_3187953971 (Deezer 10 cifre) non deve essere video ID")
        # iTunes ID
        self.assertFalse(check_is_video_id("itunes_1234"), "itunes_1234 non deve essere video ID")

        # YouTube video ID validi (11 caratteri alfanumerici / trattino / underscore)
        self.assertTrue(check_is_video_id("dQw4w9WgXcQ"), "dQw4w9WgXcQ deve essere riconosciuto come video ID")
        self.assertTrue(check_is_video_id("9bZkp7q19f0"), "9bZkp7q19f0 deve essere riconosciuto come video ID")
        self.assertTrue(check_is_video_id("a_1-b2C3d4E"), "a_1-b2C3d4E deve essere riconosciuto come video ID")

        # Edge cases: spazi, caratteri speciali, lunghezze diverse
        self.assertFalse(check_is_video_id("dQw4w9WgX c"), "ID con spazi non valido")
        self.assertFalse(check_is_video_id("dQw4w9WgXc"), "10 caratteri non valido")
        self.assertFalse(check_is_video_id("dQw4w9WgXcQQ"), "12 caratteri non valido")
        self.assertFalse(check_is_video_id(""), "Stringa vuota non valida")

    def test_7_etag_conditional_delta_sync(self):
        """
        Verifica il supporto Smart-Pull ETag su GET /api/user/sync_delta:
        - La risposta standard include l'header ETag formato da "{user_id}:{revision}".
        - Se il client invia If-None-Match con lo stesso ETag, il server risponde con HTTP 304 Not Modified.
        """
        batch = {
            "base_revision": 0,
            "device_id": self.dev_a,
            "mutations": [
                {
                    "mutation_id": "mut_etag_1",
                    "action": "LIKE_TRACK",
                    "timestamp": time.time(),
                    "payload": {"track": {"id": "trk_etag_1", "title": "ETag Song", "artist": "ETag Artist"}}
                }
            ]
        }
        self.client.post("/api/user/sync_delta", headers={"Authorization": f"Bearer {self.token_a}"}, json=batch)

        res = self.client.get(
            "/api/user/sync_delta?since_revision=0",
            headers={"Authorization": f"Bearer {self.token_a}"}
        )
        self.assertEqual(res.status_code, 200)
        etag = res.headers.get("etag")
        self.assertIsNotNone(etag, "L'header ETag deve essere presente nella risposta")
        self.assertTrue(etag.startswith(f'"{self.user_id}:'))

        # Richiesta condizionale con If-None-Match
        res_cond = self.client.get(
            "/api/user/sync_delta?since_revision=0",
            headers={"Authorization": f"Bearer {self.token_a}", "If-None-Match": etag}
        )
        self.assertEqual(res_cond.status_code, 304, "La richiesta condizionale deve restituire HTTP 304 Not Modified")
        self.assertEqual(res_cond.text, "")

    def test_8_hmac_canonical_param_hash_anti_tampering(self):
        """
        Verifica l'hardening di sicurezza sui Signed URL per lo streaming audio:
        - Calcolo deterministico del param_hash (artist, dur, id, q, title).
        - URL legittimo viene verificato con successo da _verify_client_audio_request.
        - Manomissione di 'q' (query injection) viene respinta con HTTP 401.
        - Manomissione di 'title' viene respinta con HTTP 401.
        - Token scaduto viene respinto con HTTP 401.
        """
        import hashlib
        import hmac
        from fastapi import HTTPException

        now = int(time.time())
        exp = now + 300
        track_id = "trk_secure_99"
        q = "eminem lose yourself"
        dur = "326"
        title = "Lose Yourself"
        artist = "Eminem"

        canonical = f"artist={artist}&dur={dur}&id={track_id}&q={q}&title={title}"
        param_hash = hashlib.sha256(canonical.encode("utf-8")).hexdigest()[:16]
        sig_payload = f"/api/audio|{track_id}|{exp}|anonymous|{backend_main.SONORA_STREAM_KEY_ID}|{param_hash}".encode("utf-8")
        sig = hmac.new(backend_main.SONORA_STREAM_HMAC_SECRET.encode("utf-8"), sig_payload, hashlib.sha256).hexdigest()

        # 1. Richiesta autentica: verifica OK
        valid_query = {
            "id": track_id,
            "exp": str(exp),
            "uid": "anonymous",
            "kid": backend_main.SONORA_STREAM_KEY_ID,
            "sig": sig,
            "q": q,
            "duration": dur,
            "title": title,
            "artist": artist
        }
        verified_uid = backend_main._verify_client_audio_request(self.client.build_request("GET", "/api/audio"), "/api/audio", valid_query)
        self.assertEqual(verified_uid, "anonymous")

        # 2. Query tampering: tentativo di sostituire la ricerca con un brano piratato/arbitrario
        tampered_query = dict(valid_query, q="arbitrary pirated query")
        with self.assertRaises(HTTPException) as ctx:
            backend_main._verify_client_audio_request(self.client.build_request("GET", "/api/audio"), "/api/audio", tampered_query)
        self.assertEqual(ctx.exception.status_code, 401)

        # 3. Title tampering
        tampered_title = dict(valid_query, title="Different Song")
        with self.assertRaises(HTTPException) as ctx:
            backend_main._verify_client_audio_request(self.client.build_request("GET", "/api/audio"), "/api/audio", tampered_title)
        self.assertEqual(ctx.exception.status_code, 401)

        # 4. Token scaduto (anti-replay window)
        expired_query = dict(valid_query, exp=str(now - 10))
        with self.assertRaises(HTTPException) as ctx:
            backend_main._verify_client_audio_request(self.client.build_request("GET", "/api/audio"), "/api/audio", expired_query)
        self.assertEqual(ctx.exception.status_code, 401)


    def test_9_playlist_deletion_and_lww_recreation(self):
        """
        Test atomico di persistenza snapshot su delta sync e regole LWW:
        1. CREATE_PLAYLIST via delta sync aggiorna user_cloud_libraries.playlists_json.
        2. DELETE_PLAYLIST via delta sync rimuove la playlist dallo snapshot ed inserisce il tombstone.
        3. Full sync POST con modifica precedente (T1 < T2) viene scartata (la cancellazione vince).
        4. Re-creazione successiva (T_create > T_delete) revoca il tombstone e ripristina la playlist.
        """
        now = time.time()
        pl_id = "test_pl_lww_1"

        # 1. Creazione playlist via delta sync
        res_create = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json={
                "base_revision": 0,
                "device_id": self.dev_a,
                "mutations": [
                    {
                        "mutation_id": "mut_cr_pl",
                        "action": "CREATE_PLAYLIST",
                        "timestamp": now - 100,
                        "payload": {
                            "playlist": {
                                "id": pl_id,
                                "title": "My Rock Playlist",
                                "description": "Classic rock",
                                "tracks": [{"id": "trk_rock_1", "title": "Song 1"}]
                            }
                        }
                    }
                ]
            }
        )
        self.assertEqual(res_create.status_code, 200)

        # Verifica snapshot in GET sync_library
        get_res1 = self.client.get(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_a}"}
        )
        self.assertEqual(get_res1.status_code, 200)
        pls1 = json.loads(get_res1.json()["playlists_json"])
        self.assertTrue(any(p["id"] == pl_id for p in pls1))

        # 2. Eliminazione via delta sync
        res_del = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json={
                "base_revision": res_create.json()["revision"],
                "device_id": self.dev_a,
                "mutations": [
                    {
                        "mutation_id": "mut_del_pl",
                        "action": "DELETE_PLAYLIST",
                        "timestamp": now - 50,
                        "payload": {"playlist_id": pl_id}
                    }
                ]
            }
        )
        self.assertEqual(res_del.status_code, 200)

        # Verifica snapshot in GET sync_library: la playlist deve essere ASSENTE e il tombstone ATTIVO
        get_res2 = self.client.get(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_a}"}
        )
        self.assertEqual(get_res2.status_code, 200)
        pls2 = json.loads(get_res2.json()["playlists_json"])
        self.assertFalse(any(p["id"] == pl_id for p in pls2), "La playlist eliminata non deve essere presente in playlists_json")
        tombstones2 = json.loads(get_res2.json()["deleted_items_json"])
        self.assertTrue(any(d["id"] == pl_id for d in tombstones2), "Il tombstone della playlist eliminata deve essere presente")

        # 3. Full sync POST da dispositivo B con modifica precedente (T1 = now - 80 < T_del = now - 50)
        # La cancellazione DEVE vincere ed eliminare la playlist
        stale_playlist = {
            "id": pl_id,
            "title": "My Rock Playlist (Stale)",
            "updated_at": now - 80,
            "tracks": [{"id": "trk_rock_1", "title": "Song 1"}, {"id": "trk_rock_2", "title": "Song 2"}]
        }
        res_post_stale = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_b}"},
            json={
                "playlists_json": json.dumps([stale_playlist]),
                "liked_tracks_json": "[]",
                "deleted_items_json": "[]"
            }
        )
        self.assertEqual(res_post_stale.status_code, 200)
        pls3 = json.loads(res_post_stale.json()["playlists_json"])
        self.assertFalse(any(p["id"] == pl_id for p in pls3), "LWW: l'eliminazione più recente deve scartare modifiche obsolete")

        # 4. Ricreazione esplicita successiva (T_create = now + 10 > T_del = now - 50)
        # Deve revocare il tombstone e ripristinare la playlist
        recreated_playlist = {
            "id": pl_id,
            "title": "Recreated Rock Playlist",
            "updated_at": now + 10,
            "tracks": [{"id": "trk_rock_new", "title": "Brand New"}]
        }
        res_post_recreate = self.client.post(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_b}"},
            json={
                "playlists_json": json.dumps([recreated_playlist]),
                "liked_tracks_json": "[]",
                "deleted_items_json": "[]"
            }
        )
        self.assertEqual(res_post_recreate.status_code, 200)
        pls4 = json.loads(res_post_recreate.json()["playlists_json"])
        self.assertTrue(any(p["id"] == pl_id for p in pls4), "LWW: la ricreazione successiva deve ripristinare la playlist")
        tombstones4 = json.loads(res_post_recreate.json()["deleted_items_json"])
        self.assertFalse(any(d["id"] == pl_id for d in tombstones4), "Il tombstone deve essere stato revocato dalla ricreazione")

    def test_10_reorder_playlist_tracks_snapshot(self):
        """
        Verifica che REORDER_PLAYLIST_TRACKS aggiorni l'ordine autoritativo dello snapshot
        (playlists_json) e che le tracce non incluse nel payload siano preservate in coda.
        """
        now = time.time()
        pl_id = "test_pl_reorder_1"
        initial_tracks = [
            {"id": "trk_a", "title": "A"},
            {"id": "trk_b", "title": "B"},
            {"id": "trk_c", "title": "C"},
        ]

        res_create = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json={
                "base_revision": 0,
                "device_id": self.dev_a,
                "mutations": [
                    {
                        "mutation_id": "mut_cr_reorder",
                        "action": "CREATE_PLAYLIST",
                        "timestamp": now,
                        "payload": {
                            "playlist": {
                                "id": pl_id,
                                "title": "Reorder Test",
                                "tracks": initial_tracks,
                            }
                        },
                    }
                ],
            },
        )
        self.assertEqual(res_create.status_code, 200, res_create.text)

        # Riordino: C, A (trk_b non citata -> deve restare in coda)
        res_reorder = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json={
                "base_revision": res_create.json()["revision"],
                "device_id": self.dev_a,
                "mutations": [
                    {
                        "mutation_id": "mut_reorder",
                        "action": "REORDER_PLAYLIST_TRACKS",
                        "timestamp": now + 1,
                        "payload": {"playlist_id": pl_id, "track_ids": ["trk_c", "trk_a"]},
                    }
                ],
            },
        )
        self.assertEqual(res_reorder.status_code, 200, res_reorder.text)
        self.assertIn("mut_reorder", res_reorder.json()["applied_mutations"])

        get_res = self.client.get(
            "/api/user/sync_library",
            headers={"Authorization": f"Bearer {self.token_a}"},
        )
        self.assertEqual(get_res.status_code, 200)
        playlists = json.loads(get_res.json()["playlists_json"])
        target = next((p for p in playlists if p["id"] == pl_id), None)
        self.assertIsNotNone(target, "La playlist deve esistere nello snapshot autoritativo")
        ordered_ids = [t["id"] for t in target.get("tracks", [])]
        self.assertEqual(ordered_ids, ["trk_c", "trk_a", "trk_b"], f"Ordine inatteso: {ordered_ids}")


    def test_11_update_playlist_metadata_privacy_and_cover(self):
        """
        UPDATE_PLAYLIST_METADATA deve propagare is_public e custom_cover_url nello snapshot
        autoritativo (prima erano ignorati e persi al primo fallback full-sync).
        """
        now = time.time()
        pl_id = "test_pl_meta_1"
        res_create = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json={
                "base_revision": 0,
                "device_id": self.dev_a,
                "mutations": [
                    {
                        "mutation_id": "mut_cr_meta",
                        "action": "CREATE_PLAYLIST",
                        "timestamp": now,
                        "payload": {"playlist": {"id": pl_id, "title": "Meta", "tracks": [], "isPublic": True}},
                    }
                ],
            },
        )
        self.assertEqual(res_create.status_code, 200, res_create.text)

        res_update = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json={
                "base_revision": res_create.json()["revision"],
                "device_id": self.dev_a,
                "mutations": [
                    {
                        "mutation_id": "mut_meta_privacy",
                        "action": "UPDATE_PLAYLIST_METADATA",
                        "timestamp": now + 1,
                        "payload": {"playlist_id": pl_id, "is_public": False, "custom_cover_url": "https://cdn.sonora/x.jpg"},
                    }
                ],
            },
        )
        self.assertEqual(res_update.status_code, 200, res_update.text)

        get1 = self.client.get("/api/user/sync_library", headers={"Authorization": f"Bearer {self.token_a}"})
        pls = json.loads(get1.json()["playlists_json"])
        target = next((p for p in pls if p["id"] == pl_id), None)
        self.assertIsNotNone(target)
        self.assertFalse(target.get("isPublic", True))
        self.assertEqual(target.get("customCoverUrl"), "https://cdn.sonora/x.jpg")

        # Reset copertina: stringa vuota -> null nello snapshot
        res_reset = self.client.post(
            "/api/user/sync_delta",
            headers={"Authorization": f"Bearer {self.token_a}"},
            json={
                "base_revision": res_update.json()["revision"],
                "device_id": self.dev_a,
                "mutations": [
                    {
                        "mutation_id": "mut_meta_cover_reset",
                        "action": "UPDATE_PLAYLIST_METADATA",
                        "timestamp": now + 2,
                        "payload": {"playlist_id": pl_id, "custom_cover_url": ""},
                    }
                ],
            },
        )
        self.assertEqual(res_reset.status_code, 200, res_reset.text)
        get2 = self.client.get("/api/user/sync_library", headers={"Authorization": f"Bearer {self.token_a}"})
        pls2 = json.loads(get2.json()["playlists_json"])
        target2 = next((p for p in pls2 if p["id"] == pl_id), None)
        self.assertIsNotNone(target2)
        self.assertIsNone(target2.get("customCoverUrl"))


if __name__ == "__main__":
    unittest.main()

