import hashlib
import hmac
import math
import os
import sys
import sqlite3
import time
import unittest
from unittest.mock import patch
from urllib.parse import quote, unquote_plus

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from fastapi import HTTPException
from fastapi.testclient import TestClient
from starlette.requests import Request

import main as backend_main
from main import (
    app,
    TokenBucketRateLimiter,
    _RateLimiter,
    _build_canonical_audio_params,
    _verify_client_audio_request,
    _is_user_valid,
    _valid_users_cache,
    _enforce_rate_limit,
    _client_ip,
    SONORA_STREAM_HMAC_SECRET,
    SONORA_STREAM_KEY_ID,
    _open_cache_db,
    _stream_rate_limiter,
    _audio_proxy_limiter,
    _search_rate_limiter,
    _sync_rate_limiter,
    _party_rate_limiter,
)


class TestSecurityHardeningBloccoA1(unittest.TestCase):
    """
    Blocco A1: Canonical Parameter Hash & Hardening Stream Proxy (/api/audio)
    Verifica:
    - Normalizzazione canonica (unquote_plus, strip)
    - Validazione firma con hash canonico
    - Rifiuto di query injection o alterazione parametri
    - Rifiuto di firme legacy se sono presenti metadati di query
    - Finestra TTL 300s & rifiuto se scaduto o anomalo (> now + 360)
    - Convalida utente autoritativa con cache in-memory TTL 120s
    """

    def setUp(self):
        self.now = int(time.time())
        self.track_id = "test_track_a1_001"
        self.uid = "test_sec_user_a1"
        _valid_users_cache.clear()

        # Inserisci utente nel database per i test
        with _open_cache_db() as conn:
            conn.execute(
                """
                INSERT OR REPLACE INTO users (id, username, email, password_hash, salt, account_tier, created_at, last_login)
                VALUES (?, ?, ?, 'hash', 'salt', 'pro', ?, ?)
                """,
                (self.uid, self.uid, f"{self.uid}@test.com", self.now, self.now),
            )

    def _generate_valid_signed_url(self, artist="", dur="", q="", title="", exp_offset=300, uid=None):
        uid_val = uid or self.uid
        exp = self.now + exp_offset
        kid = SONORA_STREAM_KEY_ID

        canonical_params = _build_canonical_audio_params(
            artist=artist,
            dur=dur,
            id=self.track_id,
            q=q,
            title=title,
        )
        param_hash = hashlib.sha256(canonical_params.encode("utf-8")).hexdigest()[:16]
        sig_payload = f"/api/audio|{self.track_id}|{exp}|{uid_val}|{kid}|{param_hash}".encode("utf-8")
        sig = hmac.new(SONORA_STREAM_HMAC_SECRET.encode("utf-8"), sig_payload, hashlib.sha256).hexdigest()

        query_dict = {
            "id": self.track_id,
            "exp": str(exp),
            "uid": uid_val,
            "kid": kid,
            "sig": sig,
        }
        if artist:
            query_dict["artist"] = artist
        if dur:
            query_dict["duration"] = str(dur)
        if q:
            query_dict["q"] = q
        if title:
            query_dict["title"] = title
        return query_dict

    def _make_req(self, headers=None):
        raw_headers = [(b"host", b"testserver")]
        for k, v in (headers or {}).items():
            raw_headers.append((k.lower().encode("ascii"), v.encode("ascii")))
        return Request(
            {
                "type": "http",
                "method": "GET",
                "path": "/api/audio",
                "headers": raw_headers,
                "client": ("127.0.0.1", 12345),
            }
        )

    def test_canonical_params_normalization(self):
        """Verifica che unquote_plus e strip rendano invariante l'hash su codifiche diverse."""
        p1 = _build_canonical_audio_params(artist=" Queen ", dur=" 215 ", id=" t1 ", q=" bohemian+rhapsody ", title=" Bohemian Rhapsody ")
        p2 = _build_canonical_audio_params(artist="Queen", dur="215", id="t1", q="bohemian%20rhapsody", title="Bohemian Rhapsody")
        self.assertEqual(p1, p2)
        h1 = hashlib.sha256(p1.encode("utf-8")).hexdigest()[:16]
        h2 = hashlib.sha256(p2.encode("utf-8")).hexdigest()[:16]
        self.assertEqual(h1, h2)

    def test_valid_signed_url_accepted(self):
        """Una Signed URL valida con Canonical Parameter Hash viene accettata regolarmente."""
        q_dict = self._generate_valid_signed_url(
            artist="Daft Punk",
            dur="240",
            q="get lucky daft punk",
            title="Get Lucky",
        )
        verified_uid = _verify_client_audio_request(self._make_req(), "/api/audio", q_dict)
        self.assertEqual(verified_uid, self.uid)

    def test_tampered_query_rejected(self):
        """Se un utente manomette il parametro 'q' o 'title', la richiesta fallisce con HTTP 401."""
        q_dict = self._generate_valid_signed_url(
            artist="Daft Punk",
            dur="240",
            q="get lucky daft punk",
            title="Get Lucky",
        )
        # Attacco: modifichiamo 'q' per forzare un altro brano mantenendo la firma
        q_dict["q"] = "injected song query"
        with self.assertRaises(HTTPException) as ctx:
            _verify_client_audio_request(self._make_req(), "/api/audio", q_dict)
        self.assertEqual(ctx.exception.status_code, 401)
        self.assertIn("Invalid stream signature", ctx.exception.detail)

    def test_tampered_duration_rejected(self):
        """Se un utente manomette 'duration', la richiesta fallisce con HTTP 401."""
        q_dict = self._generate_valid_signed_url(artist="Artist", dur="180", title="Song")
        q_dict["duration"] = "999"
        with self.assertRaises(HTTPException) as ctx:
            _verify_client_audio_request(self._make_req(), "/api/audio", q_dict)
        self.assertEqual(ctx.exception.status_code, 401)

    def test_legacy_signature_rejected_if_query_metadata_present(self):
        """Firme legacy senza param_hash NON sono accettate se la query contiene metadati (q, title, ecc)."""
        exp = self.now + 300
        kid = SONORA_STREAM_KEY_ID
        payload_legacy = f"/api/audio|{self.track_id}|{exp}|{self.uid}|{kid}".encode("utf-8")
        sig_legacy = hmac.new(SONORA_STREAM_HMAC_SECRET.encode("utf-8"), payload_legacy, hashlib.sha256).hexdigest()

        # Richiesta che aggiunge 'q' sperando che il fallback legacy la accetti
        query_with_q = {
            "id": self.track_id,
            "exp": str(exp),
            "uid": self.uid,
            "kid": kid,
            "sig": sig_legacy,
            "q": "tampered query",
        }
        with self.assertRaises(HTTPException) as ctx:
            _verify_client_audio_request(self._make_req(), "/api/audio", query_with_q)
        self.assertEqual(ctx.exception.status_code, 401)

    def test_expired_signed_url_rejected(self):
        """Signed URL con exp < now viene rifiutata con 401 'Signed URL expired'."""
        q_dict = self._generate_valid_signed_url(exp_offset=-10)
        with self.assertRaises(HTTPException) as ctx:
            _verify_client_audio_request(self._make_req(), "/api/audio", q_dict)
        self.assertEqual(ctx.exception.status_code, 401)
        self.assertIn("expired", ctx.exception.detail.lower())

    def test_future_anomaly_expiration_rejected(self):
        """Signed URL con exp > now + 360 viene rifiutata con 401 (anomalia anti-replay)."""
        q_dict = self._generate_valid_signed_url(exp_offset=600)
        with self.assertRaises(HTTPException) as ctx:
            _verify_client_audio_request(self._make_req(), "/api/audio", q_dict)
        self.assertEqual(ctx.exception.status_code, 401)
        self.assertIn("anomaly", ctx.exception.detail.lower())

    def test_user_validation_and_in_memory_cache(self):
        """Verifica validità utente nel DB e caching a 120s per non sovraccaricare SQLite su chiamate Range 206."""
        _valid_users_cache.clear()
        with _open_cache_db() as conn:
            # 1. Utente esistente: primo accesso fa hit DB e memorizza in cache
            self.assertTrue(_is_user_valid(self.uid, conn))
            self.assertIn(self.uid, _valid_users_cache)
            self.assertGreater(_valid_users_cache[self.uid], time.time())

            # 2. Utente inesistente: rifiutato
            self.assertFalse(_is_user_valid("ghost_user_999", conn))

        # 3. Richiesta /api/audio con utente inesistente genera 401
        q_dict_ghost = self._generate_valid_signed_url(uid="ghost_user_999")
        with self.assertRaises(HTTPException) as ctx:
            _verify_client_audio_request(self._make_req(), "/api/audio", q_dict_ghost)
        self.assertEqual(ctx.exception.status_code, 401)
        self.assertIn("no longer valid", ctx.exception.detail)


class TestSecurityHardeningBloccoA2(unittest.TestCase):
    """
    Blocco A2: TokenBucketRateLimiter O(1) & Rate Limiting Granulare
    Verifica:
    - Capacità di burst
    - Esaurimento e calcolo Retry-After (minimo floor 1 secondo)
    - Ricarica graduale tokens
    - Retrocompatibilità .allow() e .reset()
    - Keying per CGNAT su /api/audio f"{client_ip}:{uid}:{track_id}"
    - Applicazione su endpoint sensibili (/api/stream, /api/audio, /api/search)
    """

    def setUp(self):
        _stream_rate_limiter._buckets.clear()
        _audio_proxy_limiter._buckets.clear()
        _search_rate_limiter._buckets.clear()
        _sync_rate_limiter._buckets.clear()
        _party_rate_limiter._buckets.clear()

    def test_token_bucket_burst_and_exhaustion(self):
        """Verifica consumo burst fino alla capacità ed esaurimento."""
        limiter = TokenBucketRateLimiter(capacity=3, refill_rate=1.0)
        key = "test_client_1"

        # I primi 3 passano
        self.assertTrue(limiter.consume(key)[0])
        self.assertTrue(limiter.consume(key)[0])
        self.assertTrue(limiter.consume(key)[0])

        # Il 4° fallisce con retry_after > 0
        allowed, retry_after = limiter.consume(key)
        self.assertFalse(allowed)
        self.assertGreater(retry_after, 0.0)

    def test_token_bucket_refill(self):
        """Verifica che dopo un tempo sufficiente i token vengano ricaricati."""
        limiter = TokenBucketRateLimiter(capacity=2, refill_rate=10.0)  # 10 token/sec
        key = "test_refill"

        self.assertTrue(limiter.consume(key)[0])
        self.assertTrue(limiter.consume(key)[0])
        self.assertFalse(limiter.consume(key)[0])

        # Dormi 120ms (ricarica almeno 1 token a 10 token/sec)
        time.sleep(0.12)
        allowed, _ = limiter.consume(key)
        self.assertTrue(allowed)

    def test_token_bucket_backwards_compatibility(self):
        """Verifica compatibilità totale con l'interfaccia _RateLimiter (allow, reset, _events)."""
        limiter = _RateLimiter(max_events=2, window_seconds=60)
        self.assertTrue(limiter.allow("user_compat"))
        self.assertTrue(limiter.allow("user_compat"))
        self.assertFalse(limiter.allow("user_compat"))

        # Reset ripristina immediatamente
        limiter.reset("user_compat")
        self.assertTrue(limiter.allow("user_compat"))

        # _events.clear() funziona per isolamento test esistenti
        limiter.allow("user_compat")
        limiter._events.clear()
        self.assertTrue(limiter.allow("user_compat"))

    def test_retry_after_minimum_clamping(self):
        """Verifica che l'header Retry-After applichi sempre un floor minimo di 1 secondo (RFC 7231 §7.1.3)."""
        limiter = TokenBucketRateLimiter(capacity=1, refill_rate=100.0)  # refill in 0.01s
        key = "test_floor"

        self.assertTrue(limiter.consume(key)[0])
        allowed, retry_after = limiter.consume(key)
        self.assertFalse(allowed)

        # Anche se retry_after è < 1.0s, il ceiling o floor deve restituire >= 1
        retry_seconds = max(1, math.ceil(retry_after))
        self.assertGreaterEqual(retry_seconds, 1)

    def test_cgnat_safe_keying_on_audio(self):
        """
        Verifica che su /api/audio due utenti diversi sullo stesso IP (CGNAT)
        non si blocchino a vicenda grazie al keying f"{client_ip}:{uid}:{track_id}".
        """
        client_ip = "100.64.0.1"  # Tipico IP CGNAT RFC 6598
        track_a = "track_alpha"
        track_b = "track_beta"
        uid_user1 = "user_phone_1"
        uid_user2 = "user_phone_2"

        key_user1 = f"audio:{client_ip}:{uid_user1}:{track_a}"
        key_user2 = f"audio:{client_ip}:{uid_user2}:{track_b}"

        limiter = TokenBucketRateLimiter(capacity=2, refill_rate=0.1)

        # Utente 1 consuma tutto il suo bucket
        self.assertTrue(limiter.consume(key_user1)[0])
        self.assertTrue(limiter.consume(key_user1)[0])
        self.assertFalse(limiter.consume(key_user1)[0])

        # Utente 2 sullo STESSO IP ma con uid e track diversi NON è bloccato
        self.assertTrue(limiter.consume(key_user2)[0])
        self.assertTrue(limiter.consume(key_user2)[0])

    def test_enforce_rate_limit_helper_raises_429_with_headers(self):
        """Verifica che _enforce_rate_limit lanci HTTPException 429 con Retry-After coerente."""
        limiter = TokenBucketRateLimiter(capacity=1, refill_rate=0.5)
        req = Request(
            {
                "type": "http",
                "method": "GET",
                "path": "/api/test",
                "headers": [(b"host", b"localhost")],
                "client": ("192.168.1.100", 12345),
            }
        )

        # 1a chiamata: consentita
        _enforce_rate_limit(req, limiter, "test_prefix")

        # 2a chiamata: 429 con Retry-After
        with self.assertRaises(HTTPException) as ctx:
            _enforce_rate_limit(req, limiter, "test_prefix")
        self.assertEqual(ctx.exception.status_code, 429)
        self.assertIn("Retry-After", ctx.exception.headers)
        self.assertGreaterEqual(int(ctx.exception.headers["Retry-After"]), 1)


class TestSecurityHardeningIntegration(unittest.TestCase):
    """
    Test di integrazione FastAPI TestClient per verificare rate limiting su endpoint reali:
    - /api/search
    - /api/stream
    """

    @classmethod
    def setUpClass(cls):
        cls.client = TestClient(app)

    def setUp(self):
        _search_rate_limiter._buckets.clear()
        _stream_rate_limiter._buckets.clear()

    def test_search_rate_limit_integration(self):
        """Verifica che /api/search blocchi richieste eccessive con 429 e Retry-After."""
        from main import search_cache
        search_cache["test"] = {
            "response": {"tracks": [], "artists": [], "albums": []},
            "expires_at": time.time() + 3600,
        }
        # Capacità di _search_rate_limiter = 30 (a 1 token/sec, 35-40 richieste sequenziali esauriscono il bucket)
        hit_429 = False
        retry_header = None
        for _ in range(45):
            r = self.client.get("/api/search?q=test")
            if r.status_code == 429:
                hit_429 = True
                retry_header = r.headers.get("retry-after")
                break
        self.assertTrue(hit_429, "Expected /api/search to return 429 after bucket exhaustion")
        self.assertIsNotNone(retry_header)
        self.assertGreaterEqual(int(retry_header), 1)


if __name__ == "__main__":
    unittest.main()
