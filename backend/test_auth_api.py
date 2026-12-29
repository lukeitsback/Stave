import base64
import hashlib
import hmac as hmac_mod
import json
import sys
import os
import unittest
import secrets
from fastapi import HTTPException

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from main import (
    _hash_password,
    _verify_password,
    _generate_auth_token,
    _verify_auth_token,
    register_user,
    login_user,
    refresh_auth,
    redeem_license,
    admin_generate_licenses,
    admin_list_licenses,
    admin_revoke_license,
    AdminGenerateLicensesRequest,
    AdminRevokeLicenseRequest,
    LicenseRedeemRequest,
    UserRegisterRequest,
    UserLoginRequest,
    UserRefreshRequest,
    UserRedeemProRequest,
    ForgotPasswordRequest,
    VerifyResetCodeRequest,
    ResetPasswordRequest,
    forgot_password_endpoint,
    verify_reset_code_endpoint,
    reset_password_endpoint,
    verify_login,
    resend_login_code,
    VerifyLoginRequest,
    ResendLoginCodeRequest,
)
from fastapi import BackgroundTasks
import reset_password as reset_pw_cli
import main as backend_main
import licenses

# La suite gira in SMTP_DEV_MODE: la registrazione/login senza mailer reale è consentita
# solo in questa modalità esplicita di sviluppo. I test che verificano il fail-fast la
# disattivano puntualmente (es. test_service_unconfigured_503).
backend_main.SMTP_DEV_MODE = True

class TestAuthSystem(unittest.TestCase):
    def test_password_hashing(self):
        pwd = "SecretPassword123!"
        h, salt = _hash_password(pwd)
        self.assertTrue(_verify_password(pwd, salt, h))
        self.assertFalse(_verify_password("WrongPassword", salt, h))

    def test_auth_token(self):
        uid = "user_123456"
        token = _generate_auth_token(uid)
        verified_uid = _verify_auth_token(token)
        self.assertEqual(uid, verified_uid)
        self.assertIsNone(_verify_auth_token("invalid.token.payload"))

    def test_register_and_login(self):
        username = f"testuser_{os.urandom(4).hex()}"
        pwd = "TestPassword456"
        res = register_user(UserRegisterRequest(username=username, password=pwd, email=f"{username}@test.com"))
        self.assertTrue(res["success"])
        self.assertEqual(res["user"]["account_tier"], "free")
        self.assertIsNotNone(res["token"])

        # Login
        login_res = login_user(UserLoginRequest(username=username, password=pwd))
        self.assertTrue(login_res["success"])
        self.assertEqual(login_res["user"]["username"], username)
        self.assertEqual(login_res["user"]["account_tier"], "free")

    def test_register_503_when_mailer_unconfigured(self):
        """Senza mailer reale e senza SMTP_DEV_MODE la registrazione deve fallire con 503,
        evitando la creazione di account orfani non verificati."""
        old = (backend_main.SMTP_HOST, backend_main.SMTP_USER, backend_main.SMTP_PASSWORD, backend_main.SMTP_DEV_MODE)
        try:
            backend_main.SMTP_HOST = ""
            backend_main.SMTP_USER = ""
            backend_main.SMTP_PASSWORD = ""
            backend_main.SMTP_DEV_MODE = False
            with self.assertRaises(HTTPException) as ctx:
                register_user(UserRegisterRequest(
                    username=f"nomail_{secrets.token_hex(4)}",
                    password="ValidPassword123!",
                    email="nomail@test.com",
                ))
            self.assertEqual(ctx.exception.status_code, 503)
            with backend_main._open_cache_db() as conn:
                row = conn.execute("SELECT id FROM users WHERE email = 'nomail@test.com'").fetchone()
            self.assertIsNone(row, "Nessun account orfano deve essere creato senza verifica")
        finally:
            (backend_main.SMTP_HOST, backend_main.SMTP_USER, backend_main.SMTP_PASSWORD, backend_main.SMTP_DEV_MODE) = old

    def test_login_503_when_mailer_unconfigured(self):
        """Senza mailer reale e senza SMTP_DEV_MODE il login di un account con email deve
        fallire con 503 invece di autenticare senza codice OTP."""
        username = f"nomail_log_{secrets.token_hex(4)}"
        register_user(UserRegisterRequest(username=username, password="ValidPassword123!", email=f"{username}@test.com"))
        old = (backend_main.SMTP_HOST, backend_main.SMTP_USER, backend_main.SMTP_PASSWORD, backend_main.SMTP_DEV_MODE)
        try:
            backend_main.SMTP_HOST = ""
            backend_main.SMTP_USER = ""
            backend_main.SMTP_PASSWORD = ""
            backend_main.SMTP_DEV_MODE = False
            with self.assertRaises(HTTPException) as ctx:
                login_user(UserLoginRequest(username=username, password="ValidPassword123!"))
            self.assertEqual(ctx.exception.status_code, 503)
        finally:
            (backend_main.SMTP_HOST, backend_main.SMTP_USER, backend_main.SMTP_PASSWORD, backend_main.SMTP_DEV_MODE) = old


class TestLicenseSecurity(unittest.TestCase):
    """Regressioni per i buchi chiusi: bypass 'D', auto-registrazione, segreto token."""

    def test_d_prefix_bypass_is_closed(self):
        # Un tempo qualsiasi codice con secondo blocco iniziante per "D" passava
        # la verifica senza checksum. Deve essere rifiutato.
        self.assertFalse(licenses.verify_complex_code("SONORA-DAAAA-BBBBB-CCCCC-DDDDD-EEEEE"))
        self.assertFalse(licenses.verify_complex_code("SONORA-D1234-5678X-9ABCD-WRDLH-5RASD"))

    def test_valid_generator_codes_still_pass_offline_verification(self):
        # I codici generati dal tool restano algoritmicamente coerenti (usati solo
        # come sanity check locale del generatore, non per l'attivazione).
        code = licenses.generate_complex_code()
        self.assertTrue(licenses.verify_complex_code(code))
        self.assertFalse(licenses.verify_complex_code(code[:-1] + ("0" if code[-1] != "0" else "2")))

    def test_master_codes_are_not_algorithmically_valid(self):
        # I master code non passano la verifica algoritmica: esistono solo nel DB.
        self.assertFalse(licenses.verify_complex_code("SONORA-VIP-2026"))

    def test_unknown_code_is_rejected_without_auto_registration(self):
        # Un codice valido secondo l'algoritmo ma ASSENTE dal database deve essere
        # rifiutato e non deve lasciare righe nel DB (niente auto-registrazione).
        code = licenses.generate_complex_code()
        with self.assertRaises(Exception) as ctx:
            redeem_license(LicenseRedeemRequest(code=code, device_id="DEV-TEST-TEST"))
        self.assertEqual(ctx.exception.status_code, 400)
        with backend_main._open_cache_db() as conn:
            row = conn.execute("SELECT status FROM licenses WHERE code = ?", (code,)).fetchone()
        self.assertIsNone(row)

    def test_master_code_redeem_works_via_database(self):
        backend_main._ensure_master_codes()
        res = redeem_license(LicenseRedeemRequest(code="SONORA-VIP-2026", device_id="DEV-TEST-TEST"))
        self.assertTrue(res["success"])
        # I master non si consumano: restano MASTER su un secondo riscatto.
        with backend_main._open_cache_db() as conn:
            row = conn.execute("SELECT status FROM licenses WHERE code = 'SONORA-VIP-2026'").fetchone()
        self.assertEqual(row[0], "MASTER")


class TestTokenSecretSeparation(unittest.TestCase):
    """Il segreto dei token non deve coincidere con l'API key distribuita nell'APK."""

    def test_tokens_are_not_signed_with_api_key(self):
        # Un attaccante con l'API key (estratta dall'APK) firma un token falso:
        # deve essere rifiutato perché la firma usa AUTH_TOKEN_SECRET.
        uid = "user_victim"
        raw = json.dumps({"uid": uid, "exp": __import__("time").time() + 3600}).encode("utf-8")
        forged_sig = hmac_mod.new(
            backend_main.STREAM_PROXY_SECRET.encode("utf-8"), raw, hashlib.sha256
        ).hexdigest()
        forged = base64.urlsafe_b64encode(raw).decode("utf-8") + "." + forged_sig
        self.assertIsNone(_verify_auth_token(forged))

    def test_legitimate_tokens_still_verify(self):
        token = _generate_auth_token("user_ok")
        self.assertEqual(_verify_auth_token(token), "user_ok")

    def test_secret_is_not_api_key_when_configured(self):
        # Con l'API key impostata, AUTH_TOKEN_SECRET non deve mai esserle uguale.
        self.assertNotEqual(backend_main.AUTH_TOKEN_SECRET, backend_main.STREAM_PROXY_SECRET)


class TestTokenLifecycle(unittest.TestCase):
    """Access token breve + refresh token con tipi distinti."""

    def test_access_token_is_not_a_refresh_token(self):
        access = _generate_auth_token("user_a")
        self.assertIsNone(_verify_auth_token(access, expected_type="refresh"))
        refresh = _generate_auth_token("user_a", token_type="refresh")
        self.assertIsNone(_verify_auth_token(refresh, expected_type="access"))
        self.assertEqual("user_a", _verify_auth_token(refresh, expected_type="refresh"))

    def test_refresh_endpoint_rotates_tokens(self):
        username = f"testuser_{os.urandom(4).hex()}"
        reg = register_user(UserRegisterRequest(username=username, password="LongPassword123", email=f"{username}@test.com"))
        self.assertTrue(reg["success"])
        refresh_token = reg["refresh_token"]
        self.assertIsNotNone(refresh_token)

        res = refresh_auth(UserRefreshRequest(refresh_token=refresh_token))
        self.assertTrue(res["success"])
        self.assertEqual(res["user"]["username"], username)
        self.assertNotEqual(res["token"], reg["token"])
        self.assertNotEqual(res["refresh_token"], refresh_token)
        self.assertEqual(res["user"]["id"], reg["user"]["id"])

    def test_refresh_rejects_access_tokens(self):
        username = f"testuser_{os.urandom(4).hex()}"
        reg = register_user(UserRegisterRequest(
            username=username, password="LongPassword123", email=f"{username}@test.com"))
        with self.assertRaises(Exception) as ctx:
            refresh_auth(UserRefreshRequest(refresh_token=reg["token"]))
        self.assertEqual(ctx.exception.status_code, 401)

    def test_refresh_rejects_garbage(self):
        with self.assertRaises(Exception) as ctx:
            refresh_auth(UserRefreshRequest(refresh_token="non.un.token"))
        self.assertEqual(ctx.exception.status_code, 401)


class TestPasswordPolicy(unittest.TestCase):

    def test_short_passwords_are_rejected(self):
        username = f"testuser_{os.urandom(3).hex()}"
        with self.assertRaises(Exception) as ctx:
            register_user(UserRegisterRequest(
                username=username, password="123", email=f"{username}@test.com"))
        self.assertEqual(ctx.exception.status_code, 400)
        self.assertIn("8 caratteri", ctx.exception.detail)

    def test_passwords_keep_leading_trailing_spaces(self):
        username = f"testuser_{os.urandom(4).hex()}"
        reg = register_user(UserRegisterRequest(username=username, password="  Spaziata123  ", email=f"{username}@test.com"))
        self.assertTrue(reg["success"])
        # Login con la password esatta (spazi inclusi)
        ok = login_user(UserLoginRequest(username=username, password="  Spaziata123  "))
        self.assertTrue(ok["success"])
        # La versione "strippata" non deve funzionare
        with self.assertRaises(Exception):
            login_user(UserLoginRequest(username=username, password="Spaziata123"))


class TestRateLimiting(unittest.TestCase):

    def setUp(self):
        # Isolamento: i limitatori sono globali al processo e gli altri test
        # consumano già parte del budget per-IP "local".
        backend_main._auth_ip_limiter._events.clear()
        backend_main._login_failure_limiter._events.clear()

    def test_failed_logins_get_locked_out(self):
        username = f"bruteforce_{os.urandom(4).hex()}"
        # 10 fallimenti consecutivi...
        for _ in range(10):
            with self.assertRaises(Exception):
                login_user(UserLoginRequest(username=username, password="sbagliata123"))
        # ...l'11° è rifiutato con 429 anche se le credenziali fossero giuste.
        with self.assertRaises(Exception) as ctx:
            login_user(UserLoginRequest(username=username, password="sbagliata123"))
        self.assertEqual(ctx.exception.status_code, 429)

    def test_rate_limiter_resets_after_success_key(self):
        limiter = backend_main._RateLimiter(max_events=2, window_seconds=60)
        self.assertTrue(limiter.allow("k"))
        self.assertTrue(limiter.allow("k"))
        self.assertFalse(limiter.allow("k"))
        limiter.reset("k")
        self.assertTrue(limiter.allow("k"))


class _FakeRequest:
    def __init__(self, headers: dict):
        self.headers = headers


class TestAdminLicenses(unittest.TestCase):
    """Flusso operativo completo: genera sul server -> riscatta -> revoca."""

    ADMIN_KEY = "test-admin-key-123"

    def setUp(self):
        self._old_key = backend_main.ADMIN_API_KEY
        backend_main.ADMIN_API_KEY = self.ADMIN_KEY
        self.req_ok = _FakeRequest({"X-Admin-Key": self.ADMIN_KEY})
        self.req_bad = _FakeRequest({"X-Admin-Key": "sbagliata"})

    def tearDown(self):
        backend_main.ADMIN_API_KEY = self._old_key

    def test_generate_creates_redeemable_codes(self):
        res = admin_generate_licenses(AdminGenerateLicensesRequest(count=2), request=self.req_ok)
        self.assertTrue(res["success"])
        self.assertEqual(res["count"], 2)
        # End-to-end: un codice generato dal server si riscatta subito, perché
        # è già nel database giusto (il workflow che prima richiedeva copiare il DB).
        redeem = redeem_license(LicenseRedeemRequest(code=res["codes"][0], device_id="DEV-ADM1-NTE1"))
        self.assertTrue(redeem["success"])

    def test_device_locked_generation(self):
        res = admin_generate_licenses(
            AdminGenerateLicensesRequest(device_id="DEV-7B2K-9X4M"), request=self.req_ok)
        code = res["codes"][0]
        ok = redeem_license(LicenseRedeemRequest(code=code, device_id="DEV-7B2K-9X4M"))
        self.assertTrue(ok["success"])
        with self.assertRaises(Exception) as ctx:
            redeem_license(LicenseRedeemRequest(code=code, device_id="DEV-9999-AAAA"))
        self.assertEqual(ctx.exception.status_code, 403)

    def test_wrong_admin_key_rejected(self):
        with self.assertRaises(Exception) as ctx:
            admin_generate_licenses(AdminGenerateLicensesRequest(), request=self.req_bad)
        self.assertEqual(ctx.exception.status_code, 401)

    def test_admin_disabled_without_key_configured(self):
        backend_main.ADMIN_API_KEY = ""
        with self.assertRaises(Exception) as ctx:
            admin_generate_licenses(AdminGenerateLicensesRequest(), request=self.req_ok)
        self.assertEqual(ctx.exception.status_code, 503)

    def test_revoke_blocks_redemption(self):
        gen = admin_generate_licenses(AdminGenerateLicensesRequest(), request=self.req_ok)
        code = gen["codes"][0]
        rev = admin_revoke_license(AdminRevokeLicenseRequest(code=code), request=self.req_ok)
        self.assertTrue(rev["success"])
        with self.assertRaises(Exception) as ctx:
            redeem_license(LicenseRedeemRequest(code=code, device_id="DEV-ADM1-NTE1"))
        self.assertEqual(ctx.exception.status_code, 403)

    def test_revoke_unknown_code_is_404(self):
        with self.assertRaises(Exception) as ctx:
            admin_revoke_license(AdminRevokeLicenseRequest(code="SONORA-NON-ESISTE-00000-00000"), request=self.req_ok)
        self.assertEqual(ctx.exception.status_code, 404)

    def test_list_returns_generated_codes(self):
        gen = admin_generate_licenses(
            AdminGenerateLicensesRequest(count=1, note="list-test"), request=self.req_ok)
        listing = admin_list_licenses(limit=10, request=self.req_ok)
        self.assertTrue(listing["success"])
        codes = [entry["code"] for entry in listing["licenses"]]
        self.assertIn(gen["codes"][0], codes)


class TestPartyHostEnforcement(unittest.TestCase):
    """Creare una stanza richiede una prova Pro valida, verificata dal server."""

    ADMIN_KEY = "test-admin-key-123"

    def setUp(self):
        self._old_key = backend_main.ADMIN_API_KEY
        backend_main.ADMIN_API_KEY = self.ADMIN_KEY
        self.admin_req = _FakeRequest({"X-Admin-Key": self.ADMIN_KEY})

    def tearDown(self):
        backend_main.ADMIN_API_KEY = self._old_key

    def _create(self, headers: dict, body=None):
        import asyncio
        request = _FakeRequest(headers)
        return asyncio.run(backend_main.create_party_room(request, body))

    def test_no_proof_rejected(self):
        with self.assertRaises(Exception) as ctx:
            self._create({})
        self.assertEqual(ctx.exception.status_code, 403)

    def test_pro_account_token_accepted(self):
        username = f"partyhost_{os.urandom(4).hex()}"
        reg = register_user(UserRegisterRequest(
            username=username, password="LongPassword123", email=f"{username}@test.com"))
        with backend_main._open_cache_db() as conn:
            conn.execute("UPDATE users SET account_tier = 'pro' WHERE id = ?", (reg["user"]["id"],))
        res = self._create({"Authorization": f"Bearer {reg['token']}"})
        self.assertIn("roomCode", res)
        self.assertIn("hostToken", res)

    def test_free_account_token_rejected(self):
        username = f"partyfree_{os.urandom(4).hex()}"
        reg = register_user(UserRegisterRequest(
            username=username, password="LongPassword123", email=f"{username}@test.com"))
        with self.assertRaises(Exception) as ctx:
            self._create({"Authorization": f"Bearer {reg['token']}"})
        self.assertEqual(ctx.exception.status_code, 403)

    def test_device_license_accepted_only_on_bound_device(self):
        gen = admin_generate_licenses(
            AdminGenerateLicensesRequest(device_id="DEV-7B2K-9X4M"), request=self.admin_req)
        code = gen["codes"][0]
        redeem_license(LicenseRedeemRequest(code=code, device_id="DEV-7B2K-9X4M"))
        body = backend_main.PartyCreateRequest(license_code=code, device_id="DEV-7B2K-9X4M")
        res = self._create({}, body)
        self.assertIn("roomCode", res)
        # Altro dispositivo con lo stesso codice: rifiutato.
        with self.assertRaises(Exception) as ctx:
            self._create({}, backend_main.PartyCreateRequest(license_code=code, device_id="DEV-9999-AAAA"))
        self.assertEqual(ctx.exception.status_code, 403)


class TestBackendHardening(unittest.TestCase):

    def test_register_duplicate_is_not_enumerable(self):
        username = f"enum_{os.urandom(4).hex()}"
        reg = register_user(UserRegisterRequest(username=username, password="LongPassword123", email=f"{username}@test.com"))
        self.assertTrue(reg["success"])
        with self.assertRaises(Exception) as ctx:
            register_user(UserRegisterRequest(username=username, password="LongPassword456", email=f"{username}@test.com"))
        self.assertEqual(ctx.exception.status_code, 400)
        self.assertNotIn("già in uso", ctx.exception.detail)

    def test_sync_library_rejects_oversized_payload(self):
        username = f"sync_{os.urandom(4).hex()}"
        reg = register_user(UserRegisterRequest(
            username=username, password="LongPassword123", email=f"{username}@test.com"))
        request = _FakeRequest({"Authorization": f"Bearer {reg['token']}"})
        huge = "x" * (backend_main.MAX_SYNC_LIBRARY_CHARS + 1)
        with self.assertRaises(Exception) as ctx:
            backend_main.sync_user_library(
                backend_main.SyncLibraryRequest(playlists_json=huge, liked_tracks_json="[]"),
                request)
class TestUserSearchAndProfiles(unittest.TestCase):

    def test_search_users_and_get_profile(self):
        unique_prefix = f"user_{os.urandom(3).hex()}"
        u1_name = f"{unique_prefix}_alice"
        u2_name = f"{unique_prefix}_bob"

        # Register users
        reg1 = register_user(UserRegisterRequest(
            username=u1_name, password="Password123", email=f"{u1_name}@test.com"
        ))
        reg2 = register_user(UserRegisterRequest(
            username=u2_name, password="Password123", email=f"{u2_name}@test.com"
        ))
        self.assertTrue(reg1["success"])
        self.assertTrue(reg2["success"])

        # Sync library for alice with 1 public playlist, 1 private playlist, and recent tracks
        req_auth = _FakeRequest({"Authorization": f"Bearer {reg1['token']}"})
        dummy_playlists = json.dumps([
            {"id": "p1", "title": "Alice Public Vibes", "isPublic": True, "tracks": [{"id": "t1", "title": "Track 1"}]},
            {"id": "p2", "title": "Alice Secret Songs", "isPublic": False, "tracks": [{"id": "t2", "title": "Secret Track"}]}
        ])
        dummy_recents = json.dumps([
            {"id": "r1", "title": "Recent Hit", "artist": "Pop Star"}
        ])
        backend_main.sync_user_library(
            backend_main.SyncLibraryRequest(
                playlists_json=dummy_playlists,
                liked_tracks_json="[]",
                recently_played_json=dummy_recents
            ),
            req_auth
        )

        # 1. Search users by prefix
        search_res = backend_main.search_users(q=unique_prefix)
        users = search_res["users"]
        self.assertGreaterEqual(len(users), 2)
        found_alice = next((u for u in users if u["username"] == u1_name), None)
        self.assertIsNotNone(found_alice)
        self.assertNotIn("password_hash", found_alice)
        self.assertNotIn("email", found_alice)

        # 2. Search users empty query
        empty_res = backend_main.search_users(q="")
        self.assertEqual(empty_res["users"], [])

        # 3. Get public user profile (should only include public playlist and recent tracks)
        profile = backend_main.get_public_user_profile(target=u1_name)
        self.assertEqual(profile["username"], u1_name)
        self.assertEqual(len(profile["playlists"]), 1)
        self.assertEqual(profile["playlists"][0]["title"], "Alice Public Vibes")
        self.assertEqual(len(profile["recent_tracks"]), 1)
        self.assertEqual(profile["recent_tracks"][0]["title"], "Recent Hit")

        # 4. Get non-existent user profile
        with self.assertRaises(Exception) as ctx:
            backend_main.get_public_user_profile(target="non_existent_user_99999")
        self.assertEqual(ctx.exception.status_code, 404)


class TestUserProfileAndAvatarSync(unittest.TestCase):

    def test_update_profile_and_avatar_upload(self):
        username = f"avataruser_{int(backend_main.time.time())}"
        reg = backend_main.register_user(
            backend_main.UserRegisterRequest(
                username=username,
                password="UserPass123!",
                email=f"{username}@example.com",
                display_name="Avatar Initial"
            )
        )
        token = reg["token"]
        user_id = reg["user"]["id"]

        class DummyRequest:
            def __init__(self, token):
                self.headers = {"Authorization": f"Bearer {token}"}
                self.client = type("Client", (), {"host": "127.0.0.1"})

        req = DummyRequest(token)

        # 1. Update Display Name
        up_res = backend_main.update_user_profile(
            backend_main.UpdateProfileRequest(display_name="Avatar Master"),
            request=req
        )
        self.assertTrue(up_res["success"])

        # 2. Upload Avatar as Base64 JPEG dummy bytes
        dummy_jpeg = b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x01\x00`\x00`\x00\x00\xff\xdb\x00C\x00"
        b64_str = base64.b64encode(dummy_jpeg).decode("utf-8")

        av_res = backend_main.upload_user_avatar(
            backend_main.UploadAvatarRequest(avatar_base64=f"data:image/jpeg;base64,{b64_str}"),
            request=req
        )
        self.assertTrue(av_res["success"])
        self.assertIn(f"/api/user/avatar/{user_id}", av_res["avatar_url"])

        # 3. Check /api/auth/me returns updated avatar_url and display_name
        me_res = backend_main.get_current_user_profile(request=req)
        self.assertEqual(me_res["user"]["display_name"], "Avatar Master")
        self.assertIn(f"/api/user/avatar/{user_id}", me_res["user"]["avatar_url"])

        # 4. Get Avatar file endpoint
        file_resp = backend_main.get_user_avatar(user_id=user_id)
        self.assertEqual(file_resp.media_type, "image/jpeg")

        # 5. Upload and Get Playlist Cover
        pl_res = backend_main.upload_playlist_cover(
            backend_main.UploadPlaylistCoverRequest(
                playlist_id="pl_summer_2026",
                cover_base64=f"data:image/jpeg;base64,{b64_str}"
            ),
            request=req
        )
        self.assertTrue(pl_res["success"])
        self.assertIn(f"/api/user/playlist/cover/{user_id}/pl_summer_2026", pl_res["custom_cover_url"])

        # 6. Retrieve Playlist Cover
        pl_file_resp = backend_main.get_playlist_cover(user_id=user_id, playlist_id="pl_summer_2026")
        self.assertEqual(pl_file_resp.media_type, "image/jpeg")


class TestClientIpAndProxyHardening(unittest.TestCase):
    def test_direct_untrusted_connection_ignores_spoofed_headers(self):
        class UntrustedRequest:
            client = type("Client", (), {"host": "203.0.113.10"})()
            headers = {
                "CF-Connecting-IP": "1.1.1.1",
                "X-Forwarded-For": "8.8.8.8, 1.1.1.1",
                "X-Real-IP": "9.9.9.9"
            }
        self.assertEqual(backend_main._client_ip(UntrustedRequest()), "203.0.113.10")

    def test_trusted_proxy_extracts_cf_connecting_ip(self):
        class CloudflareProxyRequest:
            client = type("Client", (), {"host": "127.0.0.1"})()
            headers = {"CF-Connecting-IP": "198.51.100.25"}
        self.assertEqual(backend_main._client_ip(CloudflareProxyRequest()), "198.51.100.25")

    def test_trusted_proxy_extracts_forwarded_for_client(self):
        class ReverseProxyRequest:
            client = type("Client", (), {"host": "127.0.0.1"})()
            headers = {"X-Forwarded-For": "198.51.100.40, 10.0.0.1"}
        self.assertEqual(backend_main._client_ip(ReverseProxyRequest()), "198.51.100.40")

    def test_direct_lan_connection_returns_client_ip(self):
        class LanRequest:
            client = type("Client", (), {"host": "192.168.1.55"})()
            headers = {}
        self.assertEqual(backend_main._client_ip(LanRequest()), "192.168.1.55")


class TestTokenVersionAndRevocation(unittest.TestCase):
    def setUp(self):
        self.username = f"revoc_user_{secrets.token_hex(4)}"
        self.password = "Secr3tPassword123!"
        reg = backend_main.register_user(
            backend_main.UserRegisterRequest(
                username=self.username,
                password=self.password,
                email=f"{self.username}@test.com"
            )
        )
        self.token_v1 = reg["token"]
        self.refresh_v1 = reg["refresh_token"]
        self.user_id = reg["user"]["id"]

    def test_logout_all_invalidates_active_sessions(self):
        class DummyRequest:
            def __init__(self, token):
                self.headers = {"Authorization": f"Bearer {token}"}
                self.client = type("Client", (), {"host": "127.0.0.1"})()

        # Token iniziale v1 valido
        me = backend_main.get_current_user_profile(DummyRequest(self.token_v1))
        self.assertEqual(me["user"]["username"], self.username)

        # Invalida tutte le sessioni
        res = backend_main.logout_all_sessions(DummyRequest(self.token_v1))
        self.assertTrue(res["success"])

        # Il vecchio token v1 ora deve fallire l'autenticazione
        with self.assertRaises(HTTPException) as ctx:
            backend_main.get_current_user_profile(DummyRequest(self.token_v1))
        self.assertEqual(ctx.exception.status_code, 401)

        # Anche il vecchio refresh token deve fallire
        with self.assertRaises(HTTPException) as ctx_ref:
            backend_main.refresh_auth(
                backend_main.UserRefreshRequest(refresh_token=self.refresh_v1)
            )
        self.assertEqual(ctx_ref.exception.status_code, 401)

        # Un nuovo login genera token con la nuova versione
        login_res = backend_main.login_user(
            backend_main.UserLoginRequest(username=self.username, password=self.password)
        )
        token_v2 = login_res["token"]
        me_v2 = backend_main.get_current_user_profile(DummyRequest(token_v2))
        self.assertEqual(me_v2["user"]["username"], self.username)


class TestAdminSystemStatus(unittest.TestCase):
    def setUp(self):
        self.orig_admin_key = backend_main.ADMIN_API_KEY
        backend_main.ADMIN_API_KEY = "test-secret-key-123"

    def tearDown(self):
        backend_main.ADMIN_API_KEY = self.orig_admin_key

    def test_admin_system_security_and_metrics(self):
        class Req:
            def __init__(self, headers):
                self.headers = headers
                self.client = type("Client", (), {"host": "127.0.0.1"})()

        # Rifiutato senza header
        with self.assertRaises(HTTPException) as ctx:
            backend_main.admin_system_status(Req({}))
        self.assertEqual(ctx.exception.status_code, 401)

        # Rifiutato con header errato
        with self.assertRaises(HTTPException) as ctx:
            backend_main.admin_system_status(Req({"X-Admin-Key": "wrong-secret"}))
        self.assertEqual(ctx.exception.status_code, 401)

        # Accettato con chiave corretta
        status = backend_main.admin_system_status(Req({"X-Admin-Key": "test-secret-key-123"}))
        self.assertEqual(status["status"], "healthy")
        self.assertIn("uptime_seconds", status)
        self.assertIn("database_size_bytes", status)
        self.assertIn("disk", status)
        self.assertIn("party", status)
        self.assertIn("limits", status)
        self.assertIn("versions", status)
        self.assertEqual(status["limits"]["anyio_thread_limit"], backend_main.ANYIO_THREAD_LIMIT)


class TestPasswordResetSystem(unittest.TestCase):
    def setUp(self):
        self.orig_debug = backend_main.SONORA_DEBUG
        self.orig_smtp_dev = backend_main.SMTP_DEV_MODE
        self.orig_smtp_host = backend_main.SMTP_HOST
        backend_main.SONORA_DEBUG = True
        backend_main._auth_ip_limiter._events.clear()
        try:
            with backend_main._open_cache_db() as conn:
                conn.execute("DELETE FROM auth_rate_limits")
        except Exception:
            pass

    def tearDown(self):
        backend_main.SONORA_DEBUG = self.orig_debug
        backend_main.SMTP_DEV_MODE = self.orig_smtp_dev
        backend_main.SMTP_HOST = self.orig_smtp_host
        try:
            with backend_main._open_cache_db() as conn:
                conn.execute("DELETE FROM auth_rate_limits")
        except Exception:
            pass

    def test_password_policy_complexity(self):
        import unittest.mock
        # Meno di 8 caratteri
        with self.assertRaises(HTTPException) as ctx:
            backend_main._validate_password_policy("Abc1!")
        self.assertEqual(ctx.exception.status_code, 400)
        self.assertIn("8 caratteri", ctx.exception.detail)

        # Più di 128 caratteri
        with self.assertRaises(HTTPException) as ctx:
            backend_main._validate_password_policy("A" * 129)
        self.assertEqual(ctx.exception.status_code, 400)
        self.assertIn("128 caratteri", ctx.exception.detail)

        # Solo lettere
        with self.assertRaises(HTTPException) as ctx:
            backend_main._validate_password_policy("SoloLettereSenzaNumeri")
        self.assertEqual(ctx.exception.status_code, 400)
        self.assertIn("numero o simbolo", ctx.exception.detail)

        # Solo numeri
        with self.assertRaises(HTTPException) as ctx:
            backend_main._validate_password_policy("1234567890")
        self.assertEqual(ctx.exception.status_code, 400)
        self.assertIn("almeno una lettera", ctx.exception.detail)

        # Valida
        backend_main._validate_password_policy("PasswordSicura2026!")

    def test_service_unconfigured_503(self):
        backend_main.SONORA_DEBUG = False
        backend_main.SMTP_DEV_MODE = False
        backend_main.SMTP_HOST = ""
        with self.assertRaises(HTTPException) as ctx:
            forgot_password_endpoint(
                ForgotPasswordRequest(identifier="qualsiasi"),
                background_tasks=BackgroundTasks()
            )
        self.assertEqual(ctx.exception.status_code, 503)

    def test_anti_enumeration_invariance(self):
        username = f"exist_{secrets.token_hex(4)}"
        email = f"{username}@test.com"
        register_user(UserRegisterRequest(username=username, password="ValidPassword123!", email=email))

        bg = BackgroundTasks()
        # Utente esistente
        res_exist = forgot_password_endpoint(
            ForgotPasswordRequest(identifier=username),
            background_tasks=bg
        )
        self.assertTrue(res_exist["success"])
        expected_msg = "Se l'account esiste, abbiamo inviato un codice di ripristino all'indirizzo email associato."
        self.assertEqual(res_exist["message"], expected_msg)
        self.assertNotIn("email", res_exist)
        self.assertNotIn("masked", str(res_exist))

        # Utente non esistente
        res_non_exist = forgot_password_endpoint(
            ForgotPasswordRequest(identifier="fantasma_utente_non_esiste"),
            background_tasks=bg
        )
        self.assertTrue(res_non_exist["success"])
        self.assertEqual(res_non_exist["message"], expected_msg)
        self.assertNotIn("email", res_non_exist)

    def test_single_active_otp_and_invalidation(self):
        username = f"otp_usr_{secrets.token_hex(4)}"
        email = f"{username}@test.com"
        register_user(UserRegisterRequest(username=username, password="ValidPassword123!", email=email))

        bg = BackgroundTasks()
        # Prima richiesta OTP
        forgot_password_endpoint(ForgotPasswordRequest(identifier=email), background_tasks=bg)

        with backend_main._open_cache_db() as conn:
            uid = conn.execute("SELECT id FROM users WHERE username = ?", (username,)).fetchone()[0]
            rows = conn.execute("SELECT id, used FROM password_resets WHERE user_id = ? ORDER BY created_at ASC", (uid,)).fetchall()
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0][1], 0)

        # Seconda richiesta (resend)
        forgot_password_endpoint(ForgotPasswordRequest(identifier=username), background_tasks=bg)

        with backend_main._open_cache_db() as conn:
            rows = conn.execute("SELECT id, used FROM password_resets WHERE user_id = ? ORDER BY created_at ASC", (uid,)).fetchall()
            self.assertEqual(len(rows), 2)
            # Il primo record è stato invalidato (used = 1), il secondo è attivo (used = 0)
            self.assertEqual(rows[0][1], 1)
            self.assertEqual(rows[1][1], 0)

    def test_brute_force_lockout(self):
        import unittest.mock
        username = f"lock_{secrets.token_hex(4)}"
        email = f"{username}@test.com"
        register_user(UserRegisterRequest(username=username, password="ValidPassword123!", email=email))

        with unittest.mock.patch("secrets.randbelow", return_value=123456 - 100000):
            forgot_password_endpoint(ForgotPasswordRequest(identifier=username), background_tasks=BackgroundTasks())

        # 4 tentativi errati
        for attempt in range(1, 5):
            with self.assertRaises(HTTPException) as ctx:
                verify_reset_code_endpoint(VerifyResetCodeRequest(identifier=username, code="999999"))
            self.assertEqual(ctx.exception.status_code, 400)
            self.assertIn(f"Tentativi rimasti: {5 - attempt}", ctx.exception.detail)

        # 5° tentativo errato -> blocco
        with self.assertRaises(HTTPException) as ctx:
            verify_reset_code_endpoint(VerifyResetCodeRequest(identifier=username, code="999999"))
        self.assertEqual(ctx.exception.status_code, 400)
        self.assertIn("bloccato", ctx.exception.detail)

        # Tentativo successivo anche col codice corretto fallisce perché bloccato
        with self.assertRaises(HTTPException) as ctx:
            verify_reset_code_endpoint(VerifyResetCodeRequest(identifier=username, code="123456"))
        self.assertEqual(ctx.exception.status_code, 400)

    def test_full_reset_flow_and_session_revocation(self):
        import unittest.mock
        username = f"flow_{secrets.token_hex(4)}"
        email = f"{username}@test.com"
        register_user(UserRegisterRequest(username=username, password="OldPassword123!", email=email))

        # Login iniziale per ottenere access e refresh token
        login_res = login_user(UserLoginRequest(username=username, password="OldPassword123!"))
        token_v1 = login_res["token"]
        refresh_v1 = login_res["refresh_token"]

        class DummyReq:
            def __init__(self, t):
                self.headers = {"Authorization": f"Bearer {t}"}
        
        # Token v1 valido
        me = backend_main.get_current_user_profile(DummyReq(token_v1))
        self.assertEqual(me["user"]["username"], username)

        # Richiesta forgot password con OTP fisso
        with unittest.mock.patch("secrets.randbelow", return_value=654321 - 100000):
            forgot_password_endpoint(ForgotPasswordRequest(identifier=username), background_tasks=BackgroundTasks())

        # Verifica codice corretto
        verify_res = verify_reset_code_endpoint(VerifyResetCodeRequest(identifier=username, code="654321"))
        self.assertTrue(verify_res["success"])
        reset_token = verify_res["reset_token"]
        masked_email = verify_res["masked_email"]
        self.assertTrue(masked_email.startswith(username[:1]))
        self.assertIn("***", masked_email)

        # Reset password
        reset_res = reset_password_endpoint(ResetPasswordRequest(
            reset_token=reset_token,
            new_password="NewSecurePassword456!"
        ))
        self.assertTrue(reset_res["success"])

        # Riutilizzo del reset_token deve fallire (monouso)
        with self.assertRaises(HTTPException) as ctx:
            reset_password_endpoint(ResetPasswordRequest(
                reset_token=reset_token,
                new_password="AnotherPassword789!"
            ))
        self.assertEqual(ctx.exception.status_code, 401)

        # Login con vecchia password deve fallire
        with self.assertRaises(HTTPException) as ctx:
            login_user(UserLoginRequest(username=username, password="OldPassword123!"))
        self.assertEqual(ctx.exception.status_code, 401)

        # Login con nuova password ha successo
        new_login = login_user(UserLoginRequest(username=username, password="NewSecurePassword456!"))
        self.assertTrue(new_login["success"])

        # I vecchi token (token_v1 e refresh_v1) devono essere IMMEDIATAMENTE invalidati
        with self.assertRaises(HTTPException) as ctx:
            backend_main.get_current_user_profile(DummyReq(token_v1))
        self.assertEqual(ctx.exception.status_code, 401)

        with self.assertRaises(HTTPException) as ctx:
            refresh_auth(UserRefreshRequest(refresh_token=refresh_v1))
        self.assertEqual(ctx.exception.status_code, 401)

    def test_persistent_rate_limiting(self):
        target = f"ratelimit_{secrets.token_hex(4)}"
        email = f"{target}@test.com"
        register_user(UserRegisterRequest(username=target, password="Password123!", email=email))

        class ReqWithIp:
            def __init__(self, ip):
                self.client = type("Client", (), {"host": ip})()
                self.headers = {}

        # 3 richieste permesse per il target
        for _ in range(3):
            res = forgot_password_endpoint(
                ForgotPasswordRequest(identifier=target),
                background_tasks=BackgroundTasks(),
                request=ReqWithIp("10.0.0.1")
            )
            self.assertTrue(res["success"])

        # La 4a richiesta per lo stesso target (anche da un IP diverso) deve restituire 429
        with self.assertRaises(HTTPException) as ctx:
            forgot_password_endpoint(
                ForgotPasswordRequest(identifier=target),
                background_tasks=BackgroundTasks(),
                request=ReqWithIp("10.0.0.2")
            )
        self.assertEqual(ctx.exception.status_code, 429)
        self.assertIn("Troppe richieste per questo account", ctx.exception.detail)

    def test_cli_reset_password(self):
        username = f"cli_usr_{secrets.token_hex(4)}"
        email = f"{username}@test.com"
        register_user(UserRegisterRequest(username=username, password="OriginalPass123!", email=email))

        old_login = login_user(UserLoginRequest(username=username, password="OriginalPass123!"))
        old_token = old_login["token"]

        # Esecuzione reset CLI
        ok = reset_pw_cli.reset_user_password(username, "NewCliPassword2026#")
        self.assertTrue(ok)

        # Login con vecchia password fallisce
        with self.assertRaises(HTTPException):
            login_user(UserLoginRequest(username=username, password="OriginalPass123!"))

        # Login con nuova password funziona
        new_login = login_user(UserLoginRequest(username=username, password="NewCliPassword2026#"))
        self.assertTrue(new_login["success"])

        # Vecchio token invalidato
        class DummyReq:
            def __init__(self, t):
                self.headers = {"Authorization": f"Bearer {t}"}
        with self.assertRaises(HTTPException):
            backend_main.get_current_user_profile(DummyReq(old_token))


class TestVipPassSystem(unittest.IsolatedAsyncioTestCase):
    async def test_vip_pass_lifecycle(self):
        username = f"vip_usr_{secrets.token_hex(4)}"
        email = f"{username}@test.com"
        register_user(UserRegisterRequest(username=username, password="VipPassword123!", email=email))
        login_res = login_user(UserLoginRequest(username=username, password="VipPassword123!"))
        token = login_res["token"]
        user_id = login_res["user"]["id"]

        class DummyReq:
            def __init__(self, t):
                self.headers = {"Authorization": f"Bearer {t}"}

        req = DummyReq(token)

        # 1. Stato Iniziale: nessun pass attivo, può riscattare
        status1 = backend_main.get_vip_pass_status(req)
        self.assertFalse(status1["is_active"])
        self.assertFalse(status1["is_permanent_pro"])
        self.assertTrue(status1["can_claim_today"])
        self.assertEqual(status1["remaining_seconds"], 0)

        # 2. Primo Riscatto: successo, 3600s assegnati
        claim1 = await backend_main.claim_daily_vip_pass(req)
        self.assertTrue(claim1["success"])
        self.assertEqual(claim1["remaining_seconds"], 3600)
        self.assertFalse(claim1["can_claim_today"])
        self.assertGreater(claim1["vip_expiry"], 0)

        # 3. Stato dopo il riscatto: attivo
        status2 = backend_main.get_vip_pass_status(req)
        self.assertTrue(status2["is_active"])
        self.assertGreater(status2["remaining_seconds"], 3550)
        self.assertFalse(status2["can_claim_today"])

        # 4. Secondo riscatto mentre è ancora attivo: restituisce lo stato attuale senza aggiungere ore extra
        claim2 = await backend_main.claim_daily_vip_pass(req)
        self.assertTrue(claim2["success"])
        self.assertEqual(claim2["vip_expiry"], claim1["vip_expiry"])

        # 5. Sonora Party autorizzato per utenti con Pass VIP attivo
        party_allowed = backend_main._party_host_authorized(req, None)
        self.assertTrue(party_allowed)

        # 6. Simulazione scadenza pass nello stesso giorno solare
        with backend_main._open_cache_db() as conn:
            conn.execute(
                "UPDATE users SET vip_expiry = ? WHERE id = ?",
                (backend_main.time.time() - 10, user_id)
            )

        status3 = backend_main.get_vip_pass_status(req)
        self.assertFalse(status3["is_active"])
        self.assertFalse(status3["can_claim_today"])  # Già usato oggi!
        self.assertEqual(status3["remaining_seconds"], 0)

        # Tentativo di secondo riscatto nello stesso giorno -> HTTP 400
        with self.assertRaises(HTTPException) as ex_ctx:
            await backend_main.claim_daily_vip_pass(req)
        self.assertEqual(ex_ctx.exception.status_code, 400)
        self.assertIn("già utilizzato il tuo Pass VIP per oggi", ex_ctx.exception.detail)

        # 7. Simulazione giorno successivo: reset del limite giornaliero
        with backend_main._open_cache_db() as conn:
            conn.execute(
                "UPDATE users SET vip_last_claim_date = '2020-01-01' WHERE id = ?",
                (user_id,)
            )

        status4 = backend_main.get_vip_pass_status(req)
        self.assertTrue(status4["can_claim_today"])  # Nuovo giorno, può riscattare!

        claim3 = await backend_main.claim_daily_vip_pass(req)
        self.assertTrue(claim3["success"])
        self.assertEqual(claim3["remaining_seconds"], 3600)

    async def test_vip_pass_permanent_pro_bypass(self):
        username = f"pro_usr_{secrets.token_hex(4)}"
        register_user(UserRegisterRequest(username=username, password="ProPassword123!", email=f"{username}@test.com"))
        login_res = login_user(UserLoginRequest(username=username, password="ProPassword123!"))
        token = login_res["token"]
        user_id = login_res["user"]["id"]

        with backend_main._open_cache_db() as conn:
            conn.execute("UPDATE users SET account_tier = 'pro' WHERE id = ?", (user_id,))

        class DummyReq:
            def __init__(self, t):
                self.headers = {"Authorization": f"Bearer {t}"}

        req = DummyReq(token)
        status = backend_main.get_vip_pass_status(req)
        self.assertTrue(status["is_permanent_pro"])
        self.assertTrue(status["is_active"])

        claim = await backend_main.claim_daily_vip_pass(req)
        self.assertTrue(claim["is_permanent_pro"])

    def test_email_verification_registration_flow(self):
        username = f"verify_{secrets.token_hex(4)}"
        email = f"{username}@test.com"
        password = "SecurePassword123!"

        # Abilita simulazione mailer
        old_smtp = backend_main.SMTP_HOST
        old_user = backend_main.SMTP_USER
        old_pwd = backend_main.SMTP_PASSWORD
        old_dev = backend_main.SMTP_DEV_MODE
        backend_main.SMTP_HOST = "smtp.test.com"
        backend_main.SMTP_USER = "test@test.com"
        backend_main.SMTP_PASSWORD = "testpassword"
        backend_main.SMTP_DEV_MODE = True

        try:
            bg = BackgroundTasks()
            res = backend_main.register_user(
                UserRegisterRequest(username=username, password=password, email=email),
                background_tasks=bg
            )
            self.assertTrue(res["success"])
            self.assertTrue(res["requires_verification"])

            # 1. Verifica che i dati siano in pending_registrations e non ancora in users
            with backend_main._open_cache_db() as conn:
                pending = conn.execute("SELECT id, code_hash, code_salt FROM pending_registrations WHERE username = ?", (username,)).fetchone()
                self.assertIsNotNone(pending)
                user_in_db = conn.execute("SELECT id FROM users WHERE username = ?", (username,)).fetchone()
                self.assertIsNone(user_in_db)

                # Imposta un codice OTP noto per il test
                test_code = "654321"
                c_hash, c_salt = backend_main._hash_otp(test_code)
                conn.execute("UPDATE pending_registrations SET code_hash = ?, code_salt = ? WHERE username = ?", (c_hash, c_salt, username))

            # 2. Codice errato: deve fallire
            with self.assertRaises(HTTPException) as ex:
                backend_main.verify_registration(backend_main.VerifyRegistrationRequest(username=username, code="000000"))
            self.assertEqual(ex.exception.status_code, 400)
            self.assertIn("Codice errato", ex.exception.detail)

            # 3. Codice corretto: deve attivare l'account
            verify_res = backend_main.verify_registration(backend_main.VerifyRegistrationRequest(username=username, code="654321"))
            self.assertTrue(verify_res["success"])
            self.assertIsNotNone(verify_res["token"])
            self.assertEqual(verify_res["user"]["username"], username)

            # 4. Verifica che sia ora in users e rimosso da pending_registrations
            with backend_main._open_cache_db() as conn:
                pending_after = conn.execute("SELECT id FROM pending_registrations WHERE username = ?", (username,)).fetchone()
                self.assertIsNone(pending_after)
                user_after = conn.execute("SELECT id, email FROM users WHERE username = ?", (username,)).fetchone()
                self.assertIsNotNone(user_after)
                self.assertEqual(user_after[1], email)

            # 5. Tentativo di registrazione duplicata: deve essere rifiutato
            with self.assertRaises(HTTPException) as ex_dup:
                backend_main.register_user(
                    UserRegisterRequest(username=username, password=password, email=email),
                    background_tasks=bg
                )
            self.assertEqual(ex_dup.exception.status_code, 400)
        finally:
            backend_main.SMTP_HOST = old_smtp
            backend_main.SMTP_USER = old_user
            backend_main.SMTP_PASSWORD = old_pwd
            backend_main.SMTP_DEV_MODE = old_dev

class TestTwoFactorAuthLogin(unittest.TestCase):
    def setUp(self):
        backend_main._login_otp_email_limiter._events.clear()
        backend_main._auth_ip_limiter._events.clear()
        backend_main._login_failure_limiter._events.clear()
        self.username = f"user2fa_{secrets.token_hex(4)}"
        self.password = "Secur3P@ssw0rd!"
        self.email = f"{self.username}@sonora-test.com"
        pwd_hash, salt = backend_main._hash_password(self.password)
        self.user_id = f"user_{secrets.token_hex(8)}"
        now = backend_main.time.time()
        with backend_main._open_cache_db() as conn:
            conn.execute(
                """
                INSERT INTO users (id, username, email, password_hash, salt, account_tier, license_code, created_at, last_login, display_name, avatar_url)
                VALUES (?, ?, ?, ?, ?, 'free', NULL, ?, ?, ?, '')
                """,
                (self.user_id, self.username, self.email, pwd_hash, salt, now, now, "Test 2FA User")
            )

    def test_2fa_login_success_flow(self):
        old_smtp = backend_main.SMTP_HOST
        old_user = backend_main.SMTP_USER
        old_pwd = backend_main.SMTP_PASSWORD
        old_dev = backend_main.SMTP_DEV_MODE
        try:
            backend_main.SMTP_HOST = "smtp.test.sonora"
            backend_main.SMTP_USER = "test@sonora.com"
            backend_main.SMTP_PASSWORD = "test_password"
            backend_main.SMTP_DEV_MODE = True

            bg = BackgroundTasks()
            login_res = backend_main.login_user(
                UserLoginRequest(username=self.username, password=self.password),
                background_tasks=bg
            )
            self.assertTrue(login_res["success"])
            self.assertTrue(login_res["requires_2fa"])
            ticket = login_res.get("login_ticket")
            self.assertIsNotNone(ticket)
            self.assertGreater(len(ticket), 20)
            self.assertIn("*", login_res.get("email_masked", ""))

            # Imposta OTP noto nel DB per testare la verifica
            fixed_otp = "123456"
            c_hash, c_salt = backend_main._hash_otp(fixed_otp)
            with backend_main._open_cache_db() as conn:
                conn.execute(
                    "UPDATE pending_logins SET code_hash = ?, code_salt = ? WHERE ticket = ?",
                    (c_hash, c_salt, ticket)
                )

            # Verifica codice errato
            with self.assertRaises(HTTPException) as ctx:
                verify_login(VerifyLoginRequest(login_ticket=ticket, code="999999"))
            self.assertEqual(ctx.exception.status_code, 400)
            self.assertIn("Tentativi rimasti: 4", ctx.exception.detail)

            # Verifica codice corretto
            verify_res = verify_login(VerifyLoginRequest(login_ticket=ticket, code=fixed_otp))
            self.assertTrue(verify_res["success"])
            self.assertIsNotNone(verify_res.get("token"))
            self.assertIsNotNone(verify_res.get("refresh_token"))
            self.assertEqual(verify_res["user"]["username"], self.username)

            # Il ticket deve essere stato consumato
            with backend_main._open_cache_db() as conn:
                row = conn.execute("SELECT ticket FROM pending_logins WHERE ticket = ?", (ticket,)).fetchone()
                self.assertIsNone(row)
        finally:
            backend_main.SMTP_HOST = old_smtp
            backend_main.SMTP_USER = old_user
            backend_main.SMTP_PASSWORD = old_pwd
            backend_main.SMTP_DEV_MODE = old_dev

    def test_2fa_login_max_attempts_lockout(self):
        old_smtp = backend_main.SMTP_HOST
        old_user = backend_main.SMTP_USER
        old_pwd = backend_main.SMTP_PASSWORD
        old_dev = backend_main.SMTP_DEV_MODE
        try:
            backend_main.SMTP_HOST = "smtp.test.sonora"
            backend_main.SMTP_USER = "test@sonora.com"
            backend_main.SMTP_PASSWORD = "test_password"
            backend_main.SMTP_DEV_MODE = True

            login_res = backend_main.login_user(
                UserLoginRequest(username=self.username, password=self.password)
            )
            ticket = login_res["login_ticket"]

            # 4 tentativi falliti
            for i in range(4):
                with self.assertRaises(HTTPException):
                    verify_login(VerifyLoginRequest(login_ticket=ticket, code="000000"))

            # 5° tentativo fallito: blocco e rimozione ticket
            with self.assertRaises(HTTPException) as ctx:
                verify_login(VerifyLoginRequest(login_ticket=ticket, code="000000"))
            self.assertIn("Limite tentativi superato", ctx.exception.detail)

            # Il ticket non esiste più
            with backend_main._open_cache_db() as conn:
                row = conn.execute("SELECT ticket FROM pending_logins WHERE ticket = ?", (ticket,)).fetchone()
                self.assertIsNone(row)
        finally:
            backend_main.SMTP_HOST = old_smtp
            backend_main.SMTP_USER = old_user
            backend_main.SMTP_PASSWORD = old_pwd
            backend_main.SMTP_DEV_MODE = old_dev

    def test_2fa_pruning_on_relogin(self):
        old_smtp = backend_main.SMTP_HOST
        old_user = backend_main.SMTP_USER
        old_pwd = backend_main.SMTP_PASSWORD
        old_dev = backend_main.SMTP_DEV_MODE
        try:
            backend_main.SMTP_HOST = "smtp.test.sonora"
            backend_main.SMTP_USER = "test@sonora.com"
            backend_main.SMTP_PASSWORD = "test_password"
            backend_main.SMTP_DEV_MODE = True

            res1 = backend_main.login_user(UserLoginRequest(username=self.username, password=self.password))
            ticket1 = res1["login_ticket"]

            res2 = backend_main.login_user(UserLoginRequest(username=self.username, password=self.password))
            ticket2 = res2["login_ticket"]

            self.assertNotEqual(ticket1, ticket2)

            with backend_main._open_cache_db() as conn:
                row1 = conn.execute("SELECT ticket FROM pending_logins WHERE ticket = ?", (ticket1,)).fetchone()
                self.assertIsNone(row1)
                row2 = conn.execute("SELECT ticket FROM pending_logins WHERE ticket = ?", (ticket2,)).fetchone()
                self.assertIsNotNone(row2)
        finally:
            backend_main.SMTP_HOST = old_smtp
            backend_main.SMTP_USER = old_user
            backend_main.SMTP_PASSWORD = old_pwd
            backend_main.SMTP_DEV_MODE = old_dev

    def test_2fa_resend_cooldown_and_antibombing(self):
        old_smtp = backend_main.SMTP_HOST
        old_user = backend_main.SMTP_USER
        old_pwd = backend_main.SMTP_PASSWORD
        old_dev = backend_main.SMTP_DEV_MODE
        try:
            backend_main.SMTP_HOST = "smtp.test.sonora"
            backend_main.SMTP_USER = "test@sonora.com"
            backend_main.SMTP_PASSWORD = "test_password"
            backend_main.SMTP_DEV_MODE = True

            res = backend_main.login_user(UserLoginRequest(username=self.username, password=self.password))
            ticket = res["login_ticket"]

            # Rinvio immediato: deve dare 429 cooldown
            with self.assertRaises(HTTPException) as ctx:
                resend_login_code(ResendLoginCodeRequest(login_ticket=ticket))
            self.assertEqual(ctx.exception.status_code, 429)
            self.assertIn("Attendi ancora", ctx.exception.detail)

            # Simula decorso tempo > 60 secondi
            now = backend_main.time.time()
            with backend_main._open_cache_db() as conn:
                conn.execute("UPDATE pending_logins SET last_resend = ? WHERE ticket = ?", (now - 70, ticket))

            # Rinvio con successo
            resend_res = resend_login_code(ResendLoginCodeRequest(login_ticket=ticket))
            self.assertTrue(resend_res["success"])
        finally:
            backend_main.SMTP_HOST = old_smtp
            backend_main.SMTP_USER = old_user
            backend_main.SMTP_PASSWORD = old_pwd
            backend_main.SMTP_DEV_MODE = old_dev

if __name__ == "__main__":
    unittest.main()


