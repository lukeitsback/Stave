from typing import Optional, Dict, Any, List, Tuple
from pydantic import BaseModel, Field
from fastapi import BackgroundTasks, FastAPI, File, Form, HTTPException, Request, UploadFile, WebSocket, WebSocketDisconnect, Depends, Header, status
import jwt
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import RedirectResponse, StreamingResponse, JSONResponse, FileResponse, Response, HTMLResponse
from ytmusicapi import YTMusic
from urllib.parse import urlencode
from urllib.request import Request as UrlRequest, urlopen, build_opener
import urllib.request
from urllib.error import HTTPError, URLError
import yt_dlp
from yt_dlp.utils.networking import std_headers as ytdlp_std_headers
import hashlib
import hmac
import logging
import os
import pathlib
import sys
import time
import math
from datetime import datetime, timezone, timedelta
import asyncio
import concurrent.futures
import base64
import contextlib
import json
import re
import secrets
import sqlite3
import string
import tempfile
import threading
import uuid
import ipaddress
import shutil
import smtplib
from email.message import EmailMessage
from email.utils import formatdate, make_msgid
import transcoder
import httpx
import unicodedata
import difflib
import socket

SONORA_WORKER_URL = os.environ.get("SONORA_WORKER_URL", "").rstrip("/")
SONORA_WORKER_SECRET = os.environ.get("SONORA_WORKER_SECRET", "0UaX2NIaZPOy-_2nAkix8saNCcvBcdr9qKu4CvQ7x5k")
SONORA_WORKER_KEY_ID = os.environ.get("SONORA_WORKER_KEY_ID", "w_v1")
SONORA_STREAM_HMAC_SECRET = os.environ.get("SONORA_STREAM_HMAC_SECRET", "oCvjCjga4jbMahnEo9gLBMPqPtp2phdODQIl5W6cius")
SONORA_STREAM_KEY_ID = os.environ.get("SONORA_STREAM_KEY_ID", "s_v1")

# Supporto rotazione graceful dei secret HMAC (Key-Ring attivo e precedente)
_RAW_STREAM_SECRETS = os.environ.get("SONORA_STREAM_HMAC_SECRETS", SONORA_STREAM_HMAC_SECRET)
SONORA_STREAM_SECRETS_LIST = [
    s.strip().encode("utf-8") for s in _RAW_STREAM_SECRETS.split(",") if s.strip()
]
_PREV_STREAM_SECRET = os.environ.get("SONORA_PREVIOUS_STREAM_HMAC_SECRET", "").strip()
if _PREV_STREAM_SECRET and _PREV_STREAM_SECRET.encode("utf-8") not in SONORA_STREAM_SECRETS_LIST:
    SONORA_STREAM_SECRETS_LIST.append(_PREV_STREAM_SECRET.encode("utf-8"))
if not SONORA_STREAM_SECRETS_LIST:
    SONORA_STREAM_SECRETS_LIST = [SONORA_STREAM_HMAC_SECRET.encode("utf-8")]

YTM_INNERTUBE_CLIENT_VERSION = os.environ.get("YTM_INNERTUBE_CLIENT_VERSION", "1.20230515.01.00")
VIDEO_ID_REGEX = re.compile(r'^[a-zA-Z0-9_-]{11}$')
_innertube_single_flight: dict[str, asyncio.Future] = {}
_innertube_single_flight_lock = asyncio.Lock()
_resolver_rate_limit: dict[str, list[float]] = {}
_resolver_rate_limit_lock = threading.Lock()

SERVER_START_TIME = time.time()
YTDLP_VERSION = getattr(getattr(yt_dlp, "version", None), "__version__", "unknown")
ANYIO_THREAD_LIMIT = int(os.environ.get("SONORA_ANYIO_THREAD_LIMIT", "80"))
MAX_CONCURRENT_AUDIO_STREAMS = int(os.environ.get("SONORA_MAX_AUDIO_STREAMS", "30"))
_audio_stream_semaphore = threading.Semaphore(MAX_CONCURRENT_AUDIO_STREAMS)

from enum import Enum

class PrewarmState(str, Enum):
    ABSENT = "ABSENT"
    RESOLVING = "RESOLVING"
    READY = "READY"
    FAILED = "FAILED"
    EXPIRED = "EXPIRED"

class PrewarmEntry:
    def __init__(self, track_id: str, yt_id: Optional[str] = None, title: Optional[str] = None, artist: Optional[str] = None, duration: int = 0):
        self.track_id = track_id
        self.yt_id = yt_id
        self.title = title
        self.artist = artist
        self.duration = duration
        self.state = PrewarmState.RESOLVING
        self.future: asyncio.Future = asyncio.get_running_loop().create_future()
        self.task: Optional[asyncio.Task] = None
        self.created_at = time.time()
        self.completed_at = 0.0
        self.error: Optional[str] = None

MAX_CONCURRENT_PREWARMS = int(os.environ.get("SONORA_MAX_CONCURRENT_PREWARMS", "4"))
_prewarm_semaphore = asyncio.Semaphore(MAX_CONCURRENT_PREWARMS)
_prewarm_registry: dict[str, PrewarmEntry] = {}
_prewarm_lock = asyncio.Lock()
PREWARM_TTL_SECONDS = 600.0

def _cleanup_stale_prewarms():
    now = time.time()
    stale_keys = [k for k, v in _prewarm_registry.items() if now - v.created_at > PREWARM_TTL_SECONDS]
    for k in stale_keys:
        e = _prewarm_registry.pop(k, None)
        if e and e.task and not e.task.done():
            e.task.cancel()

_shared_http_client: Optional[httpx.AsyncClient] = None
_shared_http_client_loop = None
_shared_http_client_lock = asyncio.Lock()
_main_event_loop: Optional[asyncio.AbstractEventLoop] = None

async def get_shared_http_client() -> httpx.AsyncClient:
    global _shared_http_client, _shared_http_client_loop, _main_event_loop
    current_loop = asyncio.get_running_loop()
    _main_event_loop = current_loop
    if _shared_http_client is None or _shared_http_client.is_closed or _shared_http_client_loop != current_loop:
        limits = httpx.Limits(max_keepalive_connections=60, max_connections=120, keepalive_expiry=120.0)
        timeout = httpx.Timeout(connect=10.0, read=60.0, write=15.0, pool=30.0)
        _shared_http_client = httpx.AsyncClient(limits=limits, timeout=timeout)
        _shared_http_client_loop = current_loop
    return _shared_http_client

async def _execute_worker_prewarm(entry: PrewarmEntry, target_url: str, worker_headers: dict[str, str]):
    t0 = time.time()
    try:
        async with _prewarm_semaphore:
            client = await get_shared_http_client()
            resp = await client.get(target_url, headers=worker_headers)
            if resp.status_code == 200:
                entry.state = PrewarmState.READY
                entry.completed_at = time.time()
                try:
                    data = resp.json()
                    worker_extracted_id = data.get("id")
                    if worker_extracted_id and len(worker_extracted_id) == 11 and worker_extracted_id != entry.yt_id:
                        old_yt_id = entry.yt_id
                        entry.yt_id = worker_extracted_id
                        logging.info(
                            "Worker resolved fallback yt_id=%s (was %s) for track_id=%s",
                            worker_extracted_id, old_yt_id, entry.track_id
                        )
                        if old_yt_id:
                            with _open_cache_db() as conn:
                                conn.execute(
                                    "UPDATE query_video_map SET video_id = ?, failure_count = 0 WHERE video_id = ?",
                                    (worker_extracted_id, old_yt_id)
                                )
                except Exception as e:
                    logging.debug("Worker prewarm json parse/update error: %s", e)

                if not entry.future.done():
                    entry.future.set_result(True)
                logging.info(
                    "Prewarm READY track_id=%s yt_id=%s duration_ms=%d",
                    entry.track_id, entry.yt_id or "none", int((time.time() - t0) * 1000)
                )
            else:
                entry.state = PrewarmState.FAILED
                entry.error = f"Worker HTTP {resp.status_code}"
                if entry.yt_id:
                    try:
                        with _open_cache_db() as conn:
                            conn.execute("DELETE FROM query_video_map WHERE video_id = ?", (entry.yt_id,))
                    except Exception:
                        pass
                if not entry.future.done():
                    entry.future.set_result(False)
                logging.warning(
                    "Prewarm FAILED track_id=%s status=%d duration_ms=%d",
                    entry.track_id, resp.status_code, int((time.time() - t0) * 1000)
                )
    except asyncio.CancelledError:
        entry.state = PrewarmState.FAILED
        entry.error = "Cancelled"
        if not entry.future.done():
            entry.future.cancel()
        logging.info("Prewarm CANCELLED track_id=%s", entry.track_id)
        raise
    except Exception as exc:
        entry.state = PrewarmState.FAILED
        entry.error = str(exc)
        if not entry.future.done():
            entry.future.set_result(False)
        logging.warning("Prewarm EXCEPTION track_id=%s err=%s", entry.track_id, exc)

# --- First-Chunk SSD Cache Configuration (Sonora Zero-Delay & Tri-Tier Smart Caching) ---
CHUNK_CACHE_DIR = os.environ.get("SONORA_CHUNK_CACHE_DIR", "/var/cache/spotify-backend/chunks")
CHUNK_CACHE_MAX_BYTES = 2 * 1024 * 1024 * 1024       # 2 GB max
CHUNK_CACHE_TARGET_BYTES = 1600 * 1024 * 1024       # 1.6 GB target after eviction
CHUNK_CACHE_TTL_SECONDS = int(os.environ.get("SONORA_CHUNK_CACHE_TTL_SECONDS", str(4 * 3600)))  # 4h max TTL (Google Video stream expiry)
FIRST_CHUNK_SIZE_BYTES = 262144                     # 256 KB (Faststart moov atom safe)
TRACK_ID_REGEX = re.compile(r"^[a-zA-Z0-9_-]{1,64}$")

_chunk_locks: dict[str, asyncio.Lock] = {}
_chunk_locks_lock = asyncio.Lock()

def _init_chunk_cache():
    try:
        os.makedirs(CHUNK_CACHE_DIR, exist_ok=True)
        _cleanup_orphaned_tmp_chunks()
        _evict_chunk_cache_if_needed()
        logging.info("Initialized First-Chunk SSD Cache at %s (TTL=%ds)", CHUNK_CACHE_DIR, CHUNK_CACHE_TTL_SECONDS)
    except Exception as e:
        logging.warning("Failed to initialize chunk cache dir %s: %s", CHUNK_CACHE_DIR, e)

def _cleanup_orphaned_tmp_chunks():
    try:
        if not os.path.exists(CHUNK_CACHE_DIR):
            return
        for fname in os.listdir(CHUNK_CACHE_DIR):
            if fname.startswith(".tmp_") and (fname.endswith(".chunk") or fname.endswith(".json")):
                fpath = os.path.join(CHUNK_CACHE_DIR, fname)
                try:
                    os.remove(fpath)
                    logging.info("Removed orphaned tmp chunk file: %s", fname)
                except Exception:
                    pass
    except Exception as e:
        logging.warning("Error cleaning up orphaned tmp chunks: %s", e)

def _check_disk_space_ok(min_free_bytes: int = 500 * 1024 * 1024) -> bool:
    try:
        check_dir = CHUNK_CACHE_DIR if os.path.exists(CHUNK_CACHE_DIR) else tempfile.gettempdir()
        usage = shutil.disk_usage(check_dir)
        return usage.free >= min_free_bytes
    except Exception:
        return True

def _get_chunk_filepath(track_id: str, quality: str = "high", codec: str = "aac", container: str = "mp4") -> str:
    safe_tid = track_id.strip()
    safe_q = quality.strip().lower()
    safe_codec = codec.strip().lower()
    safe_container = container.strip().lower()
    filename = f"{safe_tid}_{safe_q}_{safe_codec}_{safe_container}.chunk"
    return os.path.join(CHUNK_CACHE_DIR, filename)

def _get_chunk_meta_filepath(track_id: str, quality: str = "high", codec: str = "aac", container: str = "mp4") -> str:
    safe_tid = track_id.strip()
    safe_q = quality.strip().lower()
    safe_codec = codec.strip().lower()
    safe_container = container.strip().lower()
    filename = f"{safe_tid}_{safe_q}_{safe_codec}_{safe_container}.json"
    return os.path.join(CHUNK_CACHE_DIR, filename)

def _is_chunk_valid_and_fresh(chunk_path: str, meta_path: str) -> tuple[bool, int]:
    """Checks whether a cached SSD chunk exists, is complete (FIRST_CHUNK_SIZE_BYTES), and within CHUNK_CACHE_TTL_SECONDS."""
    if not (os.path.exists(chunk_path) and os.path.getsize(chunk_path) == FIRST_CHUNK_SIZE_BYTES):
        return False, 0
    if not os.path.exists(meta_path):
        return False, 0
    try:
        with open(meta_path, "r", encoding="utf-8") as mf:
            mdata = json.load(mf)
        saved_at = mdata.get("saved_at", 0)
        if (time.time() - saved_at) > CHUNK_CACHE_TTL_SECONDS:
            try:
                os.remove(chunk_path)
                os.remove(meta_path)
            except Exception:
                pass
            return False, 0
        total_size = int(mdata.get("total_file_size") or 0)
        return True, total_size
    except Exception:
        try:
            os.remove(chunk_path)
            os.remove(meta_path)
        except Exception:
            pass
        return False, 0

async def _get_chunk_lock(key: str) -> asyncio.Lock:
    async with _chunk_locks_lock:
        if key not in _chunk_locks:
            if len(_chunk_locks) > 2000:
                _chunk_locks.clear()
            _chunk_locks[key] = asyncio.Lock()
        return _chunk_locks[key]

def _evict_chunk_cache_if_needed():
    try:
        if not os.path.exists(CHUNK_CACHE_DIR):
            return
        chunk_files = []
        total_size = 0
        now = time.time()
        for fname in os.listdir(CHUNK_CACHE_DIR):
            if fname.endswith(".chunk") and not fname.startswith(".tmp_"):
                fpath = os.path.join(CHUNK_CACHE_DIR, fname)
                meta_path = fpath[:-6] + ".json"
                try:
                    # Clean up stale chunks (> CHUNK_CACHE_TTL_SECONDS)
                    is_stale = False
                    if os.path.exists(meta_path):
                        with open(meta_path, "r", encoding="utf-8") as mf:
                            mdata = json.load(mf)
                        if (now - mdata.get("saved_at", 0)) > CHUNK_CACHE_TTL_SECONDS:
                            is_stale = True
                    else:
                        is_stale = True

                    if is_stale:
                        os.remove(fpath)
                        if os.path.exists(meta_path):
                            os.remove(meta_path)
                        continue

                    st = os.stat(fpath)
                    chunk_files.append((st.st_atime, st.st_size, fpath))
                    total_size += st.st_size
                except Exception:
                    pass
        if total_size > CHUNK_CACHE_MAX_BYTES:
            chunk_files.sort(key=lambda x: x[0])  # Oldest access time first
            for atime, size, fpath in chunk_files:
                try:
                    os.remove(fpath)
                    meta_path = fpath[:-6] + ".json"
                    if os.path.exists(meta_path):
                        os.remove(meta_path)
                    total_size -= size
                    if total_size <= CHUNK_CACHE_TARGET_BYTES:
                        break
                except Exception:
                    pass
    except Exception as e:
        logging.warning("Error in _evict_chunk_cache_if_needed: %s", e)

def _save_chunk_atomically(track_id: str, quality: str, codec: str, container: str, data: bytes, total_file_size: int = 0):
    if len(data) != FIRST_CHUNK_SIZE_BYTES or not _check_disk_space_ok():
        return
    try:
        os.makedirs(CHUNK_CACHE_DIR, exist_ok=True)
        tmp_name = f".tmp_{uuid.uuid4().hex}.chunk"
        tmp_path = os.path.join(CHUNK_CACHE_DIR, tmp_name)
        final_path = _get_chunk_filepath(track_id, quality, codec, container)
        meta_path = _get_chunk_meta_filepath(track_id, quality, codec, container)
        with open(tmp_path, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp_path, final_path)
        if total_file_size > 0:
            tmp_meta = f".tmp_{uuid.uuid4().hex}.json"
            tmp_meta_path = os.path.join(CHUNK_CACHE_DIR, tmp_meta)
            with open(tmp_meta_path, "w", encoding="utf-8") as mf:
                json.dump({"total_file_size": total_file_size, "saved_at": int(time.time())}, mf)
                mf.flush()
                os.fsync(mf.fileno())
            os.replace(tmp_meta_path, meta_path)
        _evict_chunk_cache_if_needed()
        logging.info("Saved 128 KB chunk atomically for %s (%s/%s/%s)", track_id, quality, codec, container)
    except Exception as e:
        logging.warning("Failed to save chunk atomically for %s: %s", track_id, e)

CACHE_PURGE_INTERVAL_SECONDS = float(os.environ.get("SONORA_CACHE_PURGE_INTERVAL_SECONDS", "3600"))
_last_cache_purge_time = 0.0
_cache_purge_lock = threading.Lock()

DEFAULT_TRUSTED_PROXIES = {"127.0.0.1", "::1", "localhost", "testclient"}
CONFIGURED_TRUSTED_PROXIES = {
    p.strip() for p in os.environ.get("SONORA_TRUSTED_PROXIES", "").split(",") if p.strip()
}
TRUSTED_PROXIES = DEFAULT_TRUSTED_PROXIES | CONFIGURED_TRUSTED_PROXIES

app = FastAPI(title="YTMusic Android Streaming API")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    # L'app nativa e il web player non usano cookie di sessione cross-site
    allow_credentials=False,
    allow_methods=["*"],
    allow_headers=["*"],
    expose_headers=["Content-Range", "Accept-Ranges", "Content-Length", "ETag"],
)

async def systemd_watchdog_task():
    """Background task che invia il segnale READY=1 e i ping WATCHDOG=1 a systemd su socket UNIX."""
    notify_socket_path = os.environ.get("NOTIFY_SOCKET")
    if not notify_socket_path or not hasattr(socket, "AF_UNIX"):
        return  # Disaccoppiamento: silenzioso su Windows/sviluppo locale/pytest

    sock = socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM)
    try:
        sock.sendto(b"READY=1", notify_socket_path)
        while True:
            await asyncio.sleep(4.0)
            sock.sendto(b"WATCHDOG=1", notify_socket_path)
    except asyncio.CancelledError:
        pass
    except Exception as e:
        logging.debug("[Watchdog] Errore invio ping systemd: %s", e)
    finally:
        sock.close()

# Metriche in-memory a zero allocazione per osservabilità senza dipendenze pesanti
INTERNAL_METRICS: dict[str, Any] = {
    "uptime_start": time.time(),
    "requests_total": 0,
    "chunks_served_64k": 0,
    "cache_nvme_hits": 0,
    "cache_nvme_misses": 0,
    "upstream_errors_403": 0,
    "upstream_errors_502": 0,
}

def increment_internal_metric(key: str, delta: int = 1):
    if key in INTERNAL_METRICS:
        INTERNAL_METRICS[key] += delta

@app.get("/internal/metrics")
async def get_internal_metrics(x_admin_key: Optional[str] = Header(None, alias="X-Admin-Key")):
    """Endpoint protetto e leggerissimo a zero-allocazioni per telemetria di produzione."""
    admin_key = os.environ.get("SONORA_ADMIN_KEY", "")
    if not admin_key or not x_admin_key or not hmac.compare_digest(x_admin_key, admin_key):
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Accesso negato.")

    now = time.time()
    uptime_sec = int(now - INTERNAL_METRICS["uptime_start"])
    total_cache = INTERNAL_METRICS["cache_nvme_hits"] + INTERNAL_METRICS["cache_nvme_misses"]
    hit_ratio = (INTERNAL_METRICS["cache_nvme_hits"] / total_cache * 100) if total_cache > 0 else 0.0

    return {
        "status": "healthy",
        "uptime_seconds": uptime_sec,
        "throughput_mb_served": round((INTERNAL_METRICS["chunks_served_64k"] * 64) / 1024, 2),
        "cache_nvme": {
            "hits": INTERNAL_METRICS["cache_nvme_hits"],
            "misses": INTERNAL_METRICS["cache_nvme_misses"],
            "hit_ratio_pct": round(hit_ratio, 2),
        },
        "errors": {
            "rate_403": INTERNAL_METRICS["upstream_errors_403"],
            "rate_502": INTERNAL_METRICS["upstream_errors_502"],
        },
    }

@app.on_event("startup")
def on_startup():
    global _main_event_loop
    try:
        _main_event_loop = asyncio.get_running_loop()
    except Exception:
        try:
            _main_event_loop = asyncio.get_event_loop()
        except Exception:
            pass
    _init_chunk_cache()
    try:
        import anyio
        limiter = anyio.to_thread.current_default_thread_limiter()
        limiter.total_tokens = ANYIO_THREAD_LIMIT
        logging.info("AnyIO default thread limiter impostato a %d token", ANYIO_THREAD_LIMIT)
    except Exception as exc:
        logging.warning("Impossibile configurare AnyIO thread limiter: %s", exc)
    try:
        asyncio.create_task(systemd_watchdog_task())
    except Exception as exc:
        logging.debug("Impossibile avviare systemd watchdog task: %s", exc)
    if not SMTP_DEV_MODE and not _mailer_configured():
        logging.critical(
            "Configurazione produzione non valida: mailer assente con SMTP_DEV_MODE=false! "
            "Registrazioni e login restituiranno HTTP 503."
        )
    try:
        def _boot_explore_warmup():
            time.sleep(1.5)
            if "_warmup_explore_sections" in globals():
                _warmup_explore_sections()
        threading.Thread(target=_boot_explore_warmup, daemon=True, name="ExploreWarmupThread").start()
    except Exception as exc:
        logging.debug("Impossibile avviare thread di warmup explore: %s", exc)

# === AUTENTICAZIONE CHIAVE API ===
# La chiave viene letta da SONORA_API_KEY; SPOTIFY_API_KEY resta supportata
# per compatibilita con le installazioni precedenti.
# Avvia il backend così:
#   Su Windows (PowerShell):   $env:SPOTIFY_API_KEY="la-tua-chiave-segreta"; python main.py
#   Su Windows (cmd):          set SPOTIFY_API_KEY=la-tua-chiave-segreta && python main.py
#   Su Linux/macOS:            SPOTIFY_API_KEY=la-tua-chiave-segreta python main.py
# Se la variabile non è impostata, l'autenticazione è DISATTIVATA (utile in LAN locale),
# quindi l'app continuerà a funzionare senza configurare nulla.
API_KEY_LEGACY = (
    os.environ.get("SPOTIFY_API_KEY") or
    ""
).strip()
_RAW_API_KEYS = (
    os.environ.get("SONORA_API_KEYS") or
    os.environ.get("SONORA_API_KEY") or
    API_KEY_LEGACY
)
VALID_API_KEYS: set[str] = {k.strip() for k in _RAW_API_KEYS.split(",") if k.strip()}
API_KEY: str = next(iter(VALID_API_KEYS), "")
if API_KEY and API_KEY not in VALID_API_KEYS:
    VALID_API_KEYS.add(API_KEY)

def _is_valid_api_key(provided: str) -> bool:
    """Verifica l'API key con timing-safe check, supportando rotazione multi-chiave e override nei test."""
    if not API_KEY:
        return True
    active_keys = set(VALID_API_KEYS) if VALID_API_KEYS else set()
    active_keys.add(API_KEY)
    if not active_keys:
        return True
    if not provided:
        return False
    return any(hmac.compare_digest(provided, k) for k in active_keys)

YTDLP_COOKIES_FILE = os.environ.get("YTDLP_COOKIES_FILE", "").strip()
YTDLP_PLAYER_CLIENT = os.environ.get("YTDLP_PLAYER_CLIENT", "android").strip() or "android"
SONORA_AUDIO_PROXY = os.environ.get("SONORA_AUDIO_PROXY", "").strip()

def _get_upstream_opener():
    """Restituisce un opener urllib configurato con eventuale proxy upstream (SOCKS5/HTTP)."""
    if SONORA_AUDIO_PROXY:
        try:
            if SONORA_AUDIO_PROXY.startswith("socks5://"):
                import socks
                import sockshandler
                from urllib.parse import urlparse
                parsed = urlparse(SONORA_AUDIO_PROXY)
                host = parsed.hostname or "127.0.0.1"
                port = parsed.port or 1080
                return urllib.request.build_opener(sockshandler.SocksiPyHandler(socks.SOCKS5, host, port))
            else:
                return urllib.request.build_opener(
                    urllib.request.ProxyHandler({"http": SONORA_AUDIO_PROXY, "https": SONORA_AUDIO_PROXY})
                )
        except Exception as e:
            logging.warning("Impossibile inizializzare proxy upstream (%s): %s", SONORA_AUDIO_PROXY, e)
    return urllib.request.build_opener()

def _open_upstream(req, timeout=30):
    if SONORA_AUDIO_PROXY:
        return _get_upstream_opener().open(req, timeout=timeout)
    return urlopen(req, timeout=timeout)

STREAM_HMAC_SECRETS_RAW = (
    os.environ.get("SONORA_STREAM_HMAC_SECRETS") or
    os.environ.get("SONORA_STREAM_HMAC_SECRET") or
    API_KEY or
    secrets.token_urlsafe(32)
)
STREAM_HMAC_SECRETS = [s.strip() for s in STREAM_HMAC_SECRETS_RAW.split(",") if s.strip()]
PRIMARY_STREAM_HMAC_SECRET = STREAM_HMAC_SECRETS[0]
STREAM_PROXY_SECRET = PRIMARY_STREAM_HMAC_SECRET
# Segreto DEDICATO alla firma dei token di sessione. NON deve coincidere con l'API key:
# l'API key è distribuita a tutti i client dentro l'APK, quindi usarla anche per firmare i
# token permetterebbe a chiunque decompili l'app di contraffare token per qualsiasi utente.
# Imposta SONORA_AUTH_TOKEN_SECRET nell'EnvironmentFile del servizio (es. /etc/spotify-backend.env);
# se manca viene generato per-processo e i login esistenti scadranno ad ogni riavvio.
AUTH_TOKEN_SECRET = os.environ.get("SONORA_AUTH_TOKEN_SECRET", "").strip() or secrets.token_urlsafe(32)
if not os.environ.get("SONORA_AUTH_TOKEN_SECRET", "").strip():
    logging.getLogger(__name__).warning(
        "SONORA_AUTH_TOKEN_SECRET non impostata: i token di sessione non sopravvivono ai riavvii."
    )
JWT_SECRET = AUTH_TOKEN_SECRET
JWT_ALGORITHM = "HS256"
CONFIGURED_PUBLIC_BASE_URL = os.environ.get("SONORA_PUBLIC_BASE_URL", "").strip().rstrip("/")
SONORA_STORAGE_DIR = os.environ.get("SONORA_STORAGE_DIR", "").strip() or os.path.join(os.path.dirname(os.path.abspath(__file__)), "sonora-storage")
try:
    os.makedirs(SONORA_STORAGE_DIR, exist_ok=True)
except Exception:
    pass

# Chiave amministrativa per la gestione delle licenze (generazione/revoca/elenco).
# Disabilitata finche' SONORA_ADMIN_KEY non e' impostata nell'EnvironmentFile.
ADMIN_API_KEY = os.environ.get("SONORA_ADMIN_KEY", "").strip()
if not ADMIN_API_KEY:
    logging.getLogger(__name__).warning(
        "SONORA_ADMIN_KEY non impostata: gli endpoint amministrativi restano disabilitati."
    )

# Configurazione Mail Bot (Resend API & SMTP) per Ripristino Password (Email OTP)
RESEND_API_KEY = os.environ.get("RESEND_API_KEY", "").strip()
RESEND_FROM = os.environ.get("RESEND_FROM", "").strip() or "Sonora Music <onboarding@resend.dev>"
SMTP_HOST = os.environ.get("SMTP_HOST", "").strip()
SMTP_PORT = int(os.environ.get("SMTP_PORT", "587").strip() or "587")
SMTP_USER = os.environ.get("SMTP_USER", "").strip()
SMTP_PASSWORD = os.environ.get("SMTP_PASSWORD", "").strip()
SMTP_FROM = os.environ.get("SMTP_FROM", "").strip() or (f"Sonora Music <{SMTP_USER}>" if SMTP_USER else "Sonora Music <noreply@sonora.app>")
SMTP_USE_TLS = os.environ.get("SMTP_USE_TLS", "true").strip().lower() in ("1", "true", "yes")
SMTP_DEV_MODE = os.environ.get("SMTP_DEV_MODE", "").strip().lower() in ("1", "true", "yes")
SONORA_DEBUG = os.environ.get("SONORA_DEBUG", "").strip().lower() in ("1", "true", "yes")


def _mailer_configured() -> bool:
    """True se è configurato un mailer REALE (SMTP completo o Resend). Abilita il flusso OTP."""
    return bool((SMTP_HOST and SMTP_USER and SMTP_PASSWORD) or RESEND_API_KEY)


def _mailer_dev_mode() -> bool:
    """
    Escape hatch esplicito per sviluppo locale: nessun invio email, OTP loggato nei journal
    e registrazioni/login immediati. Non è un mailer reale e non va mai attivato in produzione.
    """
    return bool(SMTP_DEV_MODE)
if not SMTP_DEV_MODE and not _mailer_configured():
    logging.getLogger(__name__).critical(
        "Configurazione produzione non valida: mailer assente con SMTP_DEV_MODE=false! "
        "Registrazioni e login restituiranno HTTP 503."
    )

import licenses as license_codes

ytmusic = YTMusic()


@app.middleware("http")
async def verify_api_key(request: Request, call_next):
    """Verifica l'header X-API-Key su ogni rotta /api/*. La root (/) resta pubblica."""
    if request.method == "OPTIONS":
        return Response(
            status_code=200,
            headers={
                "Access-Control-Allow-Origin": "*",
                "Access-Control-Allow-Methods": "*",
                "Access-Control-Allow-Headers": "*",
            },
        )

    path = request.url.path.rstrip("/")
    if (
        path.startswith("/api/search") or
        path.startswith("/api/deezer") or
        path.startswith("/api/lyrics") or
        path.startswith("/api/auth") or
        path.startswith("/api/user") or
        path.startswith("/api/users") or
        path.startswith("/api/friends") or
        path.startswith("/api/me") or
        path.startswith("/api/party") or
        path.startswith("/api/playback") or
        path.startswith("/api/license") or
        path.startswith("/api/admin") or
        path.startswith("/api/diagnostics") or
        path.startswith("/api/app") or
        path.startswith("/api/explore") or
        path.startswith("/api/playlist") or
        path.startswith("/api/radio") or
        path.startswith("/api/stream") or
        path == "/api/audio" or
        path.startswith("/api/tracks") or
        path.startswith("/api/upload") or
        path.startswith("/api/spotify/callback") or
        path.startswith("/api/tidal/callback")
    ):
        return await call_next(request)

    if API_KEY and path.startswith("/api"):
        provided = request.headers.get("X-API-Key", "")
        if not _is_valid_api_key(provided):
            return JSONResponse(
                status_code=401,
                content={"detail": "API key mancante o non valida. Invia l'header 'X-API-Key'."},
            )
    return await call_next(request)

search_cache = {}
# Gli URL sorgente di googlevideo.com sono temporanei. Li conserviamo solo per
STREAM_SOURCE_TTL_SECONDS = 4 * 60 * 60
STREAM_PROXY_TTL_SECONDS = 4 * 60 * 60
STREAM_CACHE_NAMESPACE = "stream_v3"
SEARCH_TTL_SECONDS = 6 * 60 * 60
ALBUM_TTL_SECONDS = 24 * 60 * 60
stream_cache = {}  # id -> {"response": <dict>, "ts": <epoch_seconds>}
stream_locks = {}
stream_locks_guard = threading.Lock()

CACHE_DB_PATH = os.environ.get(
    "SONORA_CACHE_DB",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "sonora_cache.sqlite3"),
).strip()

AVATARS_DIR = os.environ.get(
    "SONORA_AVATARS_DIR",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "avatars"),
).strip()
try:
    os.makedirs(AVATARS_DIR, exist_ok=True)
except Exception:
    pass

PLAYLIST_COVERS_DIR = os.environ.get(
    "SONORA_PLAYLIST_COVERS_DIR",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "playlist_covers"),
).strip()
try:
    os.makedirs(PLAYLIST_COVERS_DIR, exist_ok=True)
except Exception:
    pass


_db_write_lock = threading.RLock()
_thread_local_db = threading.local()


class _TolerantCursor(sqlite3.Cursor):
    def execute(self, sql, *args, **kwargs):
        if isinstance(sql, str) and sql.strip().rstrip(";").upper() in (
            "BEGIN", "BEGIN IMMEDIATE", "BEGIN EXCLUSIVE", "BEGIN DEFERRED"
        ):
            if self.connection.in_transaction:
                return self
        return super().execute(sql, *args, **kwargs)


class TolerantConnection(sqlite3.Connection):
    def cursor(self, *args, **kwargs):
        return super().cursor(_TolerantCursor)

    def execute(self, sql, *args, **kwargs):
        if isinstance(sql, str) and sql.strip().rstrip(";").upper() in (
            "BEGIN", "BEGIN IMMEDIATE", "BEGIN EXCLUSIVE", "BEGIN DEFERRED"
        ):
            if self.in_transaction:
                return self.cursor()
        return super().execute(sql, *args, **kwargs)


def _apply_db_pragmas(connection: sqlite3.Connection, is_readonly: bool = False):
    if not is_readonly:
        try:
            connection.execute("PRAGMA journal_mode = WAL;")
        except Exception:
            pass
        try:
            connection.execute("PRAGMA synchronous = NORMAL;")
        except Exception:
            pass
        try:
            connection.execute("PRAGMA journal_size_limit = 16777216;")
        except Exception:
            pass
    try:
        connection.execute("PRAGMA busy_timeout = 15000;")
    except Exception:
        pass
    try:
        connection.execute("PRAGMA mmap_size = 33554432;")
    except Exception:
        pass
    try:
        connection.execute("PRAGMA cache_size = -4000;")
    except Exception:
        pass
    try:
        connection.execute("PRAGMA foreign_keys = ON;")
    except Exception:
        pass
    try:
        connection.execute("PRAGMA temp_store = MEMORY;")
    except Exception:
        pass


@contextlib.contextmanager
def db_write_transaction():
    cache_dir = os.path.dirname(os.path.abspath(CACHE_DB_PATH))
    if cache_dir:
        os.makedirs(cache_dir, exist_ok=True)

    with _db_write_lock:
        existing_conn = getattr(_thread_local_db, "write_conn", None)
        if existing_conn is not None:
            sp_name = f"sp_{uuid.uuid4().hex[:8]}"
            existing_conn.execute(f"SAVEPOINT {sp_name};")
            try:
                yield existing_conn
                existing_conn.execute(f"RELEASE SAVEPOINT {sp_name};")
            except Exception:
                existing_conn.execute(f"ROLLBACK TO SAVEPOINT {sp_name};")
                raise
            return

        connection = sqlite3.connect(
            CACHE_DB_PATH,
            timeout=15,
            isolation_level=None,
            factory=TolerantConnection,
        )
        _apply_db_pragmas(connection, is_readonly=False)
        connection.execute("BEGIN IMMEDIATE;")
        _thread_local_db.write_conn = connection
        try:
            yield connection
            if connection.in_transaction:
                connection.execute("COMMIT;")
        except Exception:
            if connection.in_transaction:
                try:
                    connection.execute("ROLLBACK;")
                except Exception:
                    pass
            raise
        finally:
            _thread_local_db.write_conn = None
            connection.close()


@contextlib.contextmanager
def db_read_connection():
    existing_conn = getattr(_thread_local_db, "write_conn", None)
    if existing_conn is not None:
        yield existing_conn
        return

    cache_dir = os.path.dirname(os.path.abspath(CACHE_DB_PATH))
    if cache_dir:
        os.makedirs(cache_dir, exist_ok=True)

    if not os.path.exists(CACHE_DB_PATH):
        with _db_write_lock:
            if not os.path.exists(CACHE_DB_PATH):
                _init = sqlite3.connect(
                    CACHE_DB_PATH,
                    timeout=15,
                    isolation_level=None,
                    factory=TolerantConnection,
                )
                _apply_db_pragmas(_init, is_readonly=False)
                _init.close()

    try:
        uri_path = pathlib.Path(os.path.abspath(CACHE_DB_PATH)).as_uri()
        connection = sqlite3.connect(
            f"{uri_path}?mode=ro",
            uri=True,
            timeout=15,
            isolation_level=None,
            factory=TolerantConnection,
        )
        _apply_db_pragmas(connection, is_readonly=True)
    except Exception:
        connection = sqlite3.connect(
            CACHE_DB_PATH,
            timeout=15,
            isolation_level=None,
            factory=TolerantConnection,
        )
        try:
            connection.execute("PRAGMA query_only = ON;")
        except Exception:
            pass
        _apply_db_pragmas(connection, is_readonly=True)

    try:
        yield connection
    finally:
        connection.close()


_open_cache_db = db_write_transaction
get_db_connection = db_write_transaction



def _maybe_purge_expired_cache(force: bool = False):
    global _last_cache_purge_time
    now = time.time()
    if not force and (now - _last_cache_purge_time < CACHE_PURGE_INTERVAL_SECONDS):
        return
    with _cache_purge_lock:
        if not force and (now - _last_cache_purge_time < CACHE_PURGE_INTERVAL_SECONDS):
            return
        _last_cache_purge_time = now
        try:
            with _open_cache_db() as connection:
                connection.execute("DELETE FROM response_cache WHERE expires_at <= ?", (now,))
                retention_cutoff = int(now - 60 * 86400)
                connection.execute(
                    "DELETE FROM query_video_map WHERE last_used_at < ? OR failure_count >= 3",
                    (retention_cutoff,)
                )
        except Exception as e:
            logging.debug("Cache auto-purge non riuscito: %s", e)


def _initialize_cache_db():
    try:
        with _open_cache_db() as connection:
            connection.execute("PRAGMA journal_mode=WAL")
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS response_cache (
                    namespace TEXT NOT NULL,
                    cache_key TEXT NOT NULL,
                    payload TEXT NOT NULL,
                    expires_at REAL NOT NULL,
                    updated_at REAL NOT NULL,
                    PRIMARY KEY (namespace, cache_key)
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_response_cache_expires ON response_cache (expires_at)")
            connection.execute(
                "DELETE FROM response_cache WHERE expires_at <= ?",
                (time.time(),),
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS query_video_map (
                    query TEXT PRIMARY KEY,
                    video_id TEXT NOT NULL,
                    title TEXT,
                    artist TEXT,
                    resolved_at INTEGER NOT NULL,
                    last_used_at INTEGER NOT NULL,
                    failure_count INTEGER DEFAULT 0
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_query_video_map_resolved ON query_video_map (resolved_at)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_query_video_map_last_used ON query_video_map (last_used_at)")
            startup_cutoff = int(time.time() - 60 * 86400)
            connection.execute(
                "DELETE FROM query_video_map WHERE last_used_at < ? OR failure_count >= 3",
                (startup_cutoff,)
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS licenses (
                    code TEXT PRIMARY KEY,
                    status TEXT NOT NULL DEFAULT 'AVAILABLE',
                    device_id TEXT,
                    created_at REAL NOT NULL,
                    redeemed_at REAL,
                    note TEXT
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_licenses_device ON licenses (device_id)")
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS users (
                    id TEXT PRIMARY KEY,
                    username TEXT UNIQUE NOT NULL,
                    email TEXT,
                    password_hash TEXT NOT NULL,
                    salt TEXT NOT NULL,
                    account_tier TEXT NOT NULL DEFAULT 'free',
                    license_code TEXT,
                    created_at REAL NOT NULL,
                    last_login REAL NOT NULL,
                    display_name TEXT,
                    avatar_url TEXT,
                    token_version INTEGER NOT NULL DEFAULT 1,
                    vip_expiry REAL NOT NULL DEFAULT 0.0,
                    vip_last_claim_date TEXT NOT NULL DEFAULT ''
                )
                """
            )
            cols = [row[1] for row in connection.execute("PRAGMA table_info(users)").fetchall()]
            if cols and "token_version" not in cols:
                connection.execute("ALTER TABLE users ADD COLUMN token_version INTEGER NOT NULL DEFAULT 1")
            if cols and "bio" not in cols:
                try:
                    connection.execute("ALTER TABLE users ADD COLUMN bio TEXT DEFAULT ''")
                except Exception:
                    pass
            if cols and "vip_expiry" not in cols:
                try:
                    connection.execute("ALTER TABLE users ADD COLUMN vip_expiry REAL NOT NULL DEFAULT 0.0")
                except Exception:
                    pass
            if cols and "vip_last_claim_date" not in cols:
                try:
                    connection.execute("ALTER TABLE users ADD COLUMN vip_last_claim_date TEXT NOT NULL DEFAULT ''")
                except Exception:
                    pass
            connection.execute("CREATE INDEX IF NOT EXISTS idx_users_license ON users (license_code)")

            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS user_devices (
                    id TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    device_name TEXT NOT NULL,
                    device_type TEXT NOT NULL,
                    app_version TEXT NOT NULL,
                    ip_address TEXT,
                    last_active REAL NOT NULL,
                    created_at REAL NOT NULL,
                    FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
                    UNIQUE(user_id, device_id)
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_user_devices_user ON user_devices (user_id)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_user_devices_dev ON user_devices (device_id)")

            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS user_cloud_libraries (
                    user_id TEXT PRIMARY KEY,
                    playlists_json TEXT,
                    liked_tracks_json TEXT,
                    recently_played_json TEXT,
                    followed_artists_json TEXT DEFAULT '[]',
                    saved_albums_json TEXT DEFAULT '[]',
                    deleted_items_json TEXT DEFAULT '[]',
                    updated_at REAL NOT NULL,
                    last_updated REAL NOT NULL DEFAULT 0,
                    FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
                )
                """
            )
            for col_def in [
                "recently_played_json TEXT",
                "followed_artists_json TEXT DEFAULT '[]'",
                "saved_albums_json TEXT DEFAULT '[]'",
                "deleted_items_json TEXT DEFAULT '[]'",
                "last_updated REAL NOT NULL DEFAULT 0",
                "listening_stats_json TEXT DEFAULT '{}'"
            ]:
                try:
                    connection.execute(f"ALTER TABLE user_cloud_libraries ADD COLUMN {col_def}")
                except Exception:
                    pass

            ucl_cols = [row[1] for row in connection.execute("PRAGMA table_info(user_cloud_libraries)").fetchall()]
            if ucl_cols and "revision" not in ucl_cols:
                try:
                    connection.execute("ALTER TABLE user_cloud_libraries ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
                except Exception:
                    pass

            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS user_sync_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id TEXT NOT NULL,
                    revision INTEGER NOT NULL,
                    device_id TEXT NOT NULL,
                    mutation_id TEXT NOT NULL,
                    action_type TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    created_at REAL NOT NULL,
                    FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
                    UNIQUE(user_id, mutation_id)
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_sync_events_user_rev ON user_sync_events (user_id, revision ASC)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_sync_events_cleanup ON user_sync_events (created_at)")
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS crash_reports (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    received_at REAL NOT NULL,
                    device_id TEXT,
                    app_version TEXT,
                    device_model TEXT,
                    android_version TEXT,
                    error_message TEXT,
                    stack_trace TEXT,
                    log_excerpt TEXT
                )
                """
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS password_resets (
                    id TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    email TEXT NOT NULL,
                    code_hash TEXT NOT NULL,
                    salt TEXT NOT NULL,
                    created_at REAL NOT NULL,
                    expires_at REAL NOT NULL,
                    attempts INTEGER NOT NULL DEFAULT 0,
                    used INTEGER NOT NULL DEFAULT 0,
                    reset_token_hash TEXT,
                    reset_token_expires_at REAL,
                    FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_pw_resets_user ON password_resets (user_id)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_pw_resets_created ON password_resets (created_at)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_pw_resets_token ON password_resets (reset_token_hash)")

            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS auth_rate_limits (
                    key TEXT NOT NULL,
                    created_at REAL NOT NULL
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_auth_rl_key_time ON auth_rate_limits (key, created_at)")
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS pending_registrations (
                    id TEXT PRIMARY KEY,
                    username TEXT UNIQUE NOT NULL,
                    email TEXT NOT NULL,
                    display_name TEXT,
                    password_hash TEXT NOT NULL,
                    salt TEXT NOT NULL,
                    code_hash TEXT NOT NULL,
                    code_salt TEXT NOT NULL,
                    created_at REAL NOT NULL,
                    expires_at REAL NOT NULL,
                    attempts INTEGER NOT NULL DEFAULT 0
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_pending_reg_username ON pending_registrations (username)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_pending_reg_email ON pending_registrations (email)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_pending_reg_expires ON pending_registrations (expires_at)")
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS pending_logins (
                    ticket TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    username TEXT NOT NULL,
                    email TEXT NOT NULL,
                    code_hash TEXT NOT NULL,
                    code_salt TEXT NOT NULL,
                    created_at REAL NOT NULL,
                    expires_at REAL NOT NULL,
                    attempts INTEGER NOT NULL DEFAULT 0,
                    last_resend REAL NOT NULL DEFAULT 0.0
                )
                """
            )
            connection.execute("CREATE INDEX IF NOT EXISTS idx_pending_logins_user ON pending_logins (user_id)")
            connection.execute("CREATE INDEX IF NOT EXISTS idx_pending_logins_expires ON pending_logins (expires_at)")
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS tracks (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    artist TEXT,
                    album TEXT,
                    duration_ms INTEGER,
                    loudness_lufs REAL,
                    true_peak_dbtp REAL,
                    lra REAL,
                    available INTEGER NOT NULL DEFAULT 1,
                    created_at REAL NOT NULL,
                    updated_at REAL NOT NULL
                )
                """
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS track_files (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    track_id TEXT NOT NULL,
                    tier TEXT NOT NULL,
                    codec TEXT NOT NULL,
                    bitrate_kbps INTEGER NOT NULL,
                    sample_rate INTEGER NOT NULL,
                    bit_depth INTEGER NOT NULL,
                    file_key TEXT NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    checksum TEXT NOT NULL,
                    created_at REAL NOT NULL,
                    UNIQUE (track_id, tier)
                )
                """
            )
            connection.execute(
                "CREATE INDEX IF NOT EXISTS idx_track_files_track ON track_files (track_id)"
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS transcode_jobs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    track_id TEXT NOT NULL,
                    source_key TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'queued',
                    error TEXT,
                    created_at REAL NOT NULL,
                    finished_at REAL
                )
                """
            )
            connection.execute(
                "CREATE INDEX IF NOT EXISTS idx_transcode_jobs_status ON transcode_jobs (status, created_at)"
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS plays (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id TEXT NOT NULL,
                    track_id TEXT NOT NULL,
                    tier TEXT,
                    event_type TEXT NOT NULL,
                    position_ms INTEGER NOT NULL DEFAULT 0,
                    ms_played INTEGER NOT NULL DEFAULT 0,
                    reason TEXT,
                    client_ts REAL,
                    played_at REAL NOT NULL
                )
                """
            )
            connection.execute(
                "CREATE INDEX IF NOT EXISTS idx_plays_user_time ON plays (user_id, played_at DESC)"
            )
            connection.execute(
                "CREATE INDEX IF NOT EXISTS idx_plays_track ON plays (track_id, played_at DESC)"
            )
            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS friendships (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id TEXT NOT NULL,
                    friend_id TEXT NOT NULL,
                    status TEXT NOT NULL CHECK(status IN ('pending', 'accepted', 'rejected', 'blocked')),
                    created_at REAL NOT NULL,
                    updated_at REAL NOT NULL,
                    UNIQUE(user_id, friend_id)
                )
                """
            )
            connection.execute(
                "CREATE INDEX IF NOT EXISTS idx_friendships_user ON friendships (user_id, status)"
            )
            connection.execute(
                "CREATE INDEX IF NOT EXISTS idx_friendships_friend ON friendships (friend_id, status)"
            )

            connection.execute(
                """
                CREATE TABLE IF NOT EXISTS party_invitations (
                    id TEXT PRIMARY KEY,
                    room_code TEXT NOT NULL,
                    sender_id TEXT NOT NULL,
                    receiver_id TEXT NOT NULL,
                    created_at REAL NOT NULL,
                    status TEXT NOT NULL CHECK(status IN ('pending', 'accepted', 'declined', 'expired'))
                )
                """
            )
            connection.execute(
                "CREATE INDEX IF NOT EXISTS idx_party_invites_receiver ON party_invitations (receiver_id, status)"
            )
            try:
                connection.execute(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS tracks_fts USING fts5(
                        id UNINDEXED,
                        title,
                        artist,
                        album,
                        tokenize='unicode61'
                    )
                    """
                )
                connection.execute(
                    """
                    CREATE TRIGGER IF NOT EXISTS tracks_ai AFTER INSERT ON tracks BEGIN
                        INSERT INTO tracks_fts(id, title, artist, album)
                        VALUES (new.id, new.title, coalesce(new.artist, ''), coalesce(new.album, ''));
                    END
                    """
                )
                connection.execute(
                    """
                    CREATE TRIGGER IF NOT EXISTS tracks_ad AFTER DELETE ON tracks BEGIN
                        INSERT INTO tracks_fts(tracks_fts, id, title, artist, album)
                        VALUES ('delete', old.id, old.title, coalesce(old.artist, ''), coalesce(old.album, ''));
                    END
                    """
                )
                connection.execute(
                    """
                    CREATE TRIGGER IF NOT EXISTS tracks_au AFTER UPDATE ON tracks BEGIN
                        INSERT INTO tracks_fts(tracks_fts, id, title, artist, album)
                        VALUES ('delete', old.id, old.title, coalesce(old.artist, ''), coalesce(old.album, ''));
                        INSERT INTO tracks_fts(id, title, artist, album)
                        VALUES (new.id, new.title, coalesce(new.artist, ''), coalesce(new.album, ''));
                    END
                    """
                )
            except Exception as fts_err:
                logging.warning("FTS5 indexing non disponibile: %s", fts_err)
    except Exception as error:
        logging.warning("Persistent cache unavailable: %s", error)


def _persistent_cache_get(namespace, cache_key):
    try:
        with _open_cache_db() as connection:
            row = connection.execute(
                "SELECT payload, expires_at FROM response_cache WHERE namespace = ? AND cache_key = ?",
                (namespace, cache_key),
            ).fetchone()
            if not row:
                return None
            if row[1] <= time.time():
                connection.execute(
                    "DELETE FROM response_cache WHERE namespace = ? AND cache_key = ?",
                    (namespace, cache_key),
                )
                return None
            return json.loads(row[0])
    except Exception as error:
        logging.warning("Persistent cache read failed: %s", error)
        return None


def _persistent_cache_get_swr(namespace, cache_key):
    """
    Returns (payload, is_stale) where:
    - payload is the cached JSON dict, or None if no record exists
    - is_stale is True if payload is missing or expired, False if still fresh
    Note: Does not delete expired entries, enabling Stale-While-Revalidate fallback.
    """
    try:
        with _open_cache_db() as connection:
            row = connection.execute(
                "SELECT payload, expires_at FROM response_cache WHERE namespace = ? AND cache_key = ?",
                (namespace, cache_key),
            ).fetchone()
            if not row:
                return None, True
            is_stale = row[1] <= time.time()
            return json.loads(row[0]), is_stale
    except Exception as error:
        logging.warning("Persistent cache SWR read failed: %s", error)
        return None, True


def _persistent_cache_put(namespace, cache_key, response, ttl_seconds):
    now = time.time()
    try:
        with _open_cache_db() as connection:
            connection.execute(
                """
                INSERT INTO response_cache(namespace, cache_key, payload, expires_at, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(namespace, cache_key) DO UPDATE SET
                    payload = excluded.payload,
                    expires_at = excluded.expires_at,
                    updated_at = excluded.updated_at
                """,
                (namespace, cache_key, json.dumps(response), now + ttl_seconds, now),
            )
        _maybe_purge_expired_cache()
    except Exception as error:
        logging.warning("Persistent cache write failed: %s", error)


def _persistent_cache_delete(namespace, cache_key):
    try:
        with _open_cache_db() as connection:
            connection.execute(
                "DELETE FROM response_cache WHERE namespace = ? AND cache_key = ?",
                (namespace, cache_key),
            )
    except Exception as error:
        logging.warning("Persistent cache delete failed: %s", error)


def _stream_lock(stream_id):
    with stream_locks_guard:
        return stream_locks.setdefault(stream_id, threading.Lock())


_initialize_cache_db()

# === SONORA USER WEBSOCKET BROKER (DELTA SYNC & REALTIME PUSH) ===
_user_ws_connections: dict[str, set[tuple[Any, str]]] = {}
_user_ws_lock = asyncio.Lock()

async def _register_user_ws(user_id: str, device_id: str, websocket: Any):
    async with _user_ws_lock:
        if user_id not in _user_ws_connections:
            _user_ws_connections[user_id] = set()
        _user_ws_connections[user_id].add((websocket, device_id))

async def _unregister_user_ws(user_id: str, websocket: Any):
    async with _user_ws_lock:
        if user_id in _user_ws_connections:
            _user_ws_connections[user_id] = {
                (ws, dev_id) for (ws, dev_id) in _user_ws_connections[user_id] if ws != websocket
            }
            if not _user_ws_connections[user_id]:
                _user_ws_connections.pop(user_id, None)

async def _broadcast_user_delta(
    user_id: str,
    originating_device_id: str,
    from_revision: int,
    to_revision: int,
    events: list[dict]
):
    async with _user_ws_lock:
        targets = list(_user_ws_connections.get(user_id, set()))

    frame = {
        "type": "DELTA_UPDATE",
        "from_revision": from_revision,
        "to_revision": to_revision,
        "events": events,
        "timestamp": time.time()
    }

    dead_sockets = set()
    for ws, dev_id in targets:
        if dev_id != originating_device_id:
            try:
                await ws.send_json(frame)
            except Exception:
                dead_sockets.add(ws)

    if dead_sockets:
        async with _user_ws_lock:
            if user_id in _user_ws_connections:
                _user_ws_connections[user_id] = {
                    (ws, dev_id) for (ws, dev_id) in _user_ws_connections[user_id] if ws not in dead_sockets
                }

broadcast_user_delta = _broadcast_user_delta
register_user_ws = _register_user_ws
unregister_user_ws = _unregister_user_ws

def _safe_broadcast_user_delta(
    user_id: str,
    originating_device_id: str,
    from_revision: int,
    to_revision: int,
    events: list[dict]
):
    coro = _broadcast_user_delta(
        user_id=user_id,
        originating_device_id=originating_device_id,
        from_revision=from_revision,
        to_revision=to_revision,
        events=events
    )
    try:
        loop = asyncio.get_running_loop()
        loop.create_task(coro)
        return
    except RuntimeError:
        pass

    global _main_event_loop
    if _main_event_loop and _main_event_loop.is_running():
        try:
            asyncio.run_coroutine_threadsafe(coro, _main_event_loop)
            return
        except Exception as e:
            logging.warning("Impossibile schedulare broadcast WebSocket: %s", e)

    try:
        coro.close()
    except Exception:
        pass

@app.websocket("/api/user/ws")
async def user_websocket_endpoint(websocket: WebSocket):
    provided_key = websocket.headers.get("x-api-key", "")
    auth_header = websocket.headers.get("authorization", "")
    token = ""
    if auth_header.lower().startswith("bearer "):
        token = auth_header[7:].strip()
    device_id = websocket.headers.get("x-device-id", "").strip()

    accepted_subprotocol = None
    if not token or not provided_key:
        for protocol in websocket.scope.get("subprotocols", []):
            if protocol.startswith("sonora-auth."):
                try:
                    encoded = protocol.removeprefix("sonora-auth.")
                    padded = encoded + "=" * (-len(encoded) % 4)
                    envelope = json.loads(base64.urlsafe_b64decode(padded).decode("utf-8"))
                    provided_key = str(envelope.get("apiKey", ""))
                    token = str(envelope.get("token", ""))
                    device_id = str(envelope.get("deviceId", device_id))
                    accepted_subprotocol = protocol
                    break
                except Exception:
                    pass
    else:
        for protocol in websocket.scope.get("subprotocols", []):
            if protocol.startswith("sonora-auth."):
                accepted_subprotocol = protocol
                break

    if not token:
        token = websocket.query_params.get("token", "")
    if not device_id:
        device_id = websocket.query_params.get("device_id", "")
    if not provided_key:
        provided_key = websocket.query_params.get("api_key", "")

    if API_KEY and provided_key and not _is_valid_api_key(provided_key):
        await websocket.close(code=1008, reason="API key non valida")
        return

    if not token:
        await websocket.close(code=1008, reason="Token di autenticazione mancante")
        return

    try:
        user = _get_current_user(authorization=f"Bearer {token}")
    except Exception:
        user = None

    if not user:
        await websocket.close(code=1008, reason="Token non valido o scaduto")
        return

    user_id = user.get("user_id") or user.get("id")
    if not device_id:
        device_id = user.get("device_id") or "unknown_device"

    await websocket.accept(subprotocol=accepted_subprotocol)
    await _register_user_ws(user_id, device_id, websocket)

    try:
        while True:
            data = await websocket.receive_json()
            if isinstance(data, dict):
                msg_type = data.get("type", "")
                if msg_type in ("ping", "heartbeat"):
                    await websocket.send_json({"type": "pong", "server_time": time.time()})
    except (WebSocketDisconnect, Exception):
        pass
    finally:
        await _unregister_user_ws(user_id, websocket)


# === SONORA PARTY ===
# Le stanze vivono in memoria: sono leggere, temporanee e non conservano dati personali.
PARTY_ROOM_TTL_SECONDS = 12 * 60 * 60
PARTY_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
party_rooms = {}
party_lock = asyncio.Lock()


def _new_party_code():
    for _ in range(20):
        code = "".join(secrets.choice(PARTY_CODE_ALPHABET) for _ in range(6))
        if code not in party_rooms:
            return code
    raise HTTPException(status_code=503, detail="Impossibile creare una nuova stanza")


def _cleanup_party_rooms():
    now = time.time()
    expired = [
        code for code, room in party_rooms.items()
        if now - room["updatedAt"] > PARTY_ROOM_TTL_SECONDS
    ]
    for code in expired:
        party_rooms.pop(code, None)


def _party_state(room):
    participants = sorted(
        room["participants"].values(),
        key=lambda participant: (not participant["isHost"], participant["joinedAt"]),
    )
    return {
        "type": "state",
        # Lets every client translate server playback time into its own monotonic timeline
        # without assuming that two Android wall clocks are perfectly aligned.
        "serverSentAtMs": int(time.time() * 1000),
        "roomCode": room["code"],
        "participants": participants,
        "queue": [item.copy() for item in room["queue"]],
        "currentQueueItemId": room["currentQueueItemId"],
        "isPlaying": room["isPlaying"],
        "positionSeconds": room["positionSeconds"],
        "positionMs": room["positionMs"],
        "playbackUpdatedAtMs": int(room["playbackUpdatedAt"] * 1000),
        "allowGuestControls": room["allowGuestControls"],
        "revision": room["revision"],
    }


async def _broadcast_party(room, exclude_socket=None):
    payload = _party_state(room)
    disconnected = []
    sockets_snapshot = list(room["sockets"].items())

    async def _send_one(p_id, sock):
        try:
            await asyncio.wait_for(sock.send_json(payload), timeout=2.0)
        except Exception:
            disconnected.append((p_id, sock))

    targets = [
        (p_id, sock) for p_id, sock in sockets_snapshot
        if exclude_socket is None or sock is not exclude_socket
    ]
    if targets:
        await asyncio.gather(*[_send_one(p_id, sock) for p_id, sock in targets], return_exceptions=True)

    if disconnected:
        async with party_lock:
            for participant_id, failed_socket in disconnected:
                # A reconnect may already have installed a newer socket for the same device.
                # Never let a failed, stale connection remove the replacement.
                if room["sockets"].get(participant_id) is failed_socket:
                    room["sockets"].pop(participant_id, None)
                    room["participants"].pop(participant_id, None)


def _parse_duration(val) -> int:
    if val is None:
        return 0
    if isinstance(val, (int, float)):
        return max(0, min(int(val), 24 * 60 * 60))
    if isinstance(val, str):
        val_str = val.strip()
        if not val_str:
            return 0
        if ":" in val_str:
            parts = val_str.split(":")
            try:
                if len(parts) == 2:
                    return max(0, min(int(parts[0]) * 60 + int(parts[1]), 24 * 60 * 60))
                elif len(parts) == 3:
                    return max(0, min(int(parts[0]) * 3600 + int(parts[1]) * 60 + int(parts[2]), 24 * 60 * 60))
            except ValueError:
                pass
        try:
            return max(0, min(int(float(val_str)), 24 * 60 * 60))
        except ValueError:
            pass
    return 0


def _clean_party_track(raw_track):
    if not isinstance(raw_track, dict):
        return None
    track_id = str(raw_track.get("id", "")).strip()[:160]
    title = str(raw_track.get("title", "")).strip()[:240]
    if not track_id or not title:
        return None
    duration = _parse_duration(raw_track.get("durationSeconds", raw_track.get("duration", 0)))
    return {
        "id": track_id,
        "title": title,
        "artist": str(raw_track.get("artist", "Artista sconosciuto")).strip()[:240],
        "album": str(raw_track.get("album", "")).strip()[:240],
        "coverUrl": str(raw_track.get("coverUrl", "")).strip()[:1000],
        "durationSeconds": duration,
    }


class PartyCreateRequest(BaseModel):
    license_code: str = ""
    device_id: str = ""

def _party_host_authorized(request, req) -> bool:
    """Il Party passa dal server: l'host deve dimostrare il piano Pro qui, non
    solo nell'app. Vie valide: token di account Pro, licenza a vita legata a
    questo dispositivo, o master code nel DB. Il Pass VIP orario e' concesso
    localmente dopo il video rewarded e non e' verificabile lato server:
    non include il Party."""
    auth_header = request.headers.get("Authorization", "") if request is not None else ""
    token = auth_header[7:].strip() if auth_header.startswith("Bearer ") else ""
    if token:
        user_id = None
        try:
            payload = jwt.decode(token, JWT_SECRET, algorithms=[JWT_ALGORITHM])
            user_id = payload.get("sub") or payload.get("uid")
        except Exception:
            user_id = _verify_auth_token(token)
        if not user_id:
            raise HTTPException(status_code=401, detail="Sessione non valida: accedi di nuovo.")
        with _open_cache_db() as conn:
            row = conn.execute("SELECT account_tier, vip_expiry FROM users WHERE id = ?", (user_id,)).fetchone()
        if row:
            tier = str(row[0] or "").lower()
            if tier in ("pro", "lifetime", "admin"):
                return True
            vip_exp = float(row[1] or 0.0) if len(row) > 1 and row[1] else 0.0
            if vip_exp > time.time():
                return True
        raise HTTPException(status_code=403, detail="Sonora Party richiede un account Pro o una licenza a vita.")

    license_code = ((req.license_code if req else "") or "").strip().upper()
    device_id = ((req.device_id if req else "") or "").strip().upper()
    if license_code and device_id:
        _ensure_master_codes()
        with _open_cache_db() as conn:
            row = conn.execute("SELECT status, device_id FROM licenses WHERE code = ?", (license_code,)).fetchone()
        if row and (
            row[0] == "MASTER"
            or (row[0] == "REDEEMED" and str(row[1] or "").strip().upper() == device_id)
        ):
            return True
        raise HTTPException(status_code=403, detail="Licenza non valida per questo dispositivo.")
    raise HTTPException(
        status_code=403,
        detail="Sonora Party richiede un account Pro o una licenza a vita attivata.",
    )


# Se true, anche i client anonimi (senza token/licenza) non possono entrare in una stanza.
# Default false per non rompere i client web/desktop storici, ma consigliato true in produzione.
PARTY_GUEST_REQUIRE_ENTITLEMENT = os.environ.get(
    "PARTY_GUEST_REQUIRE_ENTITLEMENT", ""
).strip().lower() in ("1", "true", "yes")


def _party_guest_entitlement(auth_header: str, license_code: str = "", device_id: str = "") -> tuple[bool, str]:
    """
    Verifica l'entitlement di un GUEST che tenta di entrare in una stanza Party.
    - Credenziali fornite (token account o licenza): devono essere Pro, altrimenti negato.
    - Nessuna credenziale: consentito solo se PARTY_GUEST_REQUIRE_ENTITLEMENT è disattivo.
    Ritorna (allowed, reason).
    """
    auth_header = (auth_header or "").strip()
    token = auth_header[7:].strip() if auth_header.startswith("Bearer ") else ""
    if token:
        user_id = None
        try:
            payload = jwt.decode(token, JWT_SECRET, algorithms=[JWT_ALGORITHM])
            user_id = payload.get("sub") or payload.get("uid")
        except Exception:
            user_id, _dev = _verify_auth_token_claims(token)
        if not user_id:
            return False, "Sessione non valida: accedi di nuovo."
        with _open_cache_db() as conn:
            row = conn.execute(
                "SELECT account_tier, vip_expiry FROM users WHERE id = ?", (user_id,)
            ).fetchone()
        if row:
            tier = str(row[0] or "").lower()
            if tier in ("pro", "lifetime", "admin"):
                return True, ""
            vip_exp = float(row[1] or 0.0) if len(row) > 1 and row[1] else 0.0
            if vip_exp > time.time():
                return True, ""
        return False, "Sonora Party richiede un account Pro o una licenza a vita."

    lic = (license_code or "").strip().upper()
    dev = (device_id or "").strip().upper()
    if lic and dev:
        _ensure_master_codes()
        with _open_cache_db() as conn:
            row = conn.execute(
                "SELECT status, device_id FROM licenses WHERE code = ?", (lic,)
            ).fetchone()
        if row and (
            row[0] == "MASTER"
            or (row[0] == "REDEEMED" and str(row[1] or "").strip().upper() == dev)
        ):
            return True, ""
        return False, "Licenza non valida per questo dispositivo."

    if PARTY_GUEST_REQUIRE_ENTITLEMENT:
        return False, "Sonora Party richiede un account Pro o una licenza a vita attivata."
    return True, ""


@app.post("/api/party/rooms")
async def create_party_room(request: Request = None, req: PartyCreateRequest | None = None):
    if request:
        _enforce_rate_limit(request, _party_rate_limiter, "party", detail="Troppe stanze create. Rallenta.")
    _party_host_authorized(request, req)
    async with party_lock:
        _cleanup_party_rooms()
        code = _new_party_code()
        host_token = secrets.token_urlsafe(32)
        now = time.time()
        party_rooms[code] = {
            "code": code,
            "hostToken": host_token,
            "createdAt": now,
            "updatedAt": now,
            "participants": {},
            "sockets": {},
            "queue": [],
            "currentQueueItemId": None,
            "isPlaying": False,
            "positionSeconds": 0,
            "positionMs": 0,
            "playbackUpdatedAt": now,
            "allowGuestControls": False,
            "revision": 0,
        }
    return {"roomCode": code, "hostToken": host_token}


@app.get("/api/party/rooms/{code}")
async def get_party_room(code: str, request: Request = None):
    normalized = code.upper().strip()
    if request is not None:
        allowed, reason = _party_guest_entitlement(
            request.headers.get("Authorization", ""),
            request.headers.get("X-Party-License-Code", ""),
            request.headers.get("X-Party-Device-Id", ""),
        )
        if not allowed:
            raise HTTPException(status_code=403, detail=reason)
    async with party_lock:
        _cleanup_party_rooms()
        room = party_rooms.get(normalized)
        if not room:
            raise HTTPException(status_code=404, detail="Party non trovato o terminato")
        return _party_state(room)


@app.delete("/api/party/rooms/{code}")
async def terminate_party_room(code: str, request: Request = None):
    """Termina la sessione Party per tutti i partecipanti. Riservato all'host (hostToken)."""
    normalized = code.upper().strip()
    host_token = ""
    if request is not None:
        host_token = (request.headers.get("x-party-host-token") or "").strip()

    async with party_lock:
        _cleanup_party_rooms()
        room = party_rooms.get(normalized)
        if not room:
            raise HTTPException(status_code=404, detail="Party non trovato o già terminato")
        if not host_token or not secrets.compare_digest(host_token, str(room.get("hostToken", ""))):
            raise HTTPException(status_code=403, detail="Solo l'host può terminare la sessione Party.")
        party_rooms.pop(normalized, None)
        sockets = list(room["sockets"].values())

    for ws in sockets:
        try:
            await ws.send_json({
                "type": "party_terminated",
                "reason": "L'host ha terminato la sessione Party.",
            })
            await ws.close(code=1000, reason="Party terminato dall'host")
        except Exception as e:
            logging.debug("Errore notifica terminazione Party: %s", e)

    return {"success": True, "message": "Sessione Party terminata."}


@app.websocket("/api/party/ws/{code}")
async def party_websocket(websocket: WebSocket, code: str):
    # WebSocket URLs are routinely retained by proxies and diagnostics. Authentication and
    # participant identity therefore travel in upgrade headers, never in query parameters.
    provided_key = websocket.headers.get("x-api-key", "")
    participant_id = websocket.headers.get("x-party-participant-id", "").strip()[:80]
    display_name = (websocket.headers.get("x-party-display-name", "") or "Ospite").strip()[:32] or "Ospite"
    host_token = websocket.headers.get("x-party-host-token", "")
    guest_auth_header = websocket.headers.get("authorization", "")
    guest_license = websocket.headers.get("x-party-license-code", "")
    guest_device = websocket.headers.get("x-party-device-id", "")
    accepted_subprotocol = None

    # Browsers do not allow arbitrary WebSocket headers. For the standalone browser-compatible
    # smoke test, accept one URL-safe credential envelope in Sec-WebSocket-Protocol instead.
    # It is still an upgrade header and is never written into the URL.
    #
    # Android (OkHttp) sends BOTH custom headers AND the subprotocol envelope. If the server
    # does not negotiate back the subprotocol that the client offered, OkHttp immediately
    # closes the WebSocket, causing a reconnect storm. We therefore always acknowledge the
    # sonora-auth.* subprotocol when present, and only extract credentials from the envelope
    # when headers are missing.
    need_envelope_credentials = not provided_key or not participant_id
    for protocol in websocket.scope.get("subprotocols", []):
        if not protocol.startswith("sonora-auth."):
            continue
        try:
            encoded = protocol.removeprefix("sonora-auth.")
            padded = encoded + "=" * (-len(encoded) % 4)
            envelope = json.loads(base64.urlsafe_b64decode(padded).decode("utf-8"))
            # Always acknowledge the subprotocol so OkHttp (Android) keeps the connection open.
            accepted_subprotocol = protocol
            if need_envelope_credentials:
                env_api_key = str(envelope.get("apiKey", "")).strip()
                if env_api_key:
                    provided_key = env_api_key
                participant_id = str(envelope.get("participantId", "")).strip()[:80]
                display_name = str(envelope.get("displayName", "Ospite")).strip()[:32] or "Ospite"
                host_token = str(envelope.get("hostToken", ""))
                envelope_token = str(envelope.get("token", "") or "").strip()
                if envelope_token:
                    guest_auth_header = f"Bearer {envelope_token}"
                guest_license = str(envelope.get("licenseCode", "") or guest_license)
                guest_device = str(envelope.get("deviceId", "") or guest_device)
            break
        except (ValueError, UnicodeDecodeError, json.JSONDecodeError):
            continue

    # Fallback query params: SOLO identità non sensibile (participant id / display name).
    # Credenziali (api_key, token JWT, host_token) NON vengono mai accettate dalla query string:
    # viaggiano esclusivamente nell'envelope del subprotocol `sonora-auth.`.
    if not participant_id:
        query_pid = (websocket.query_params.get("participant_id") or websocket.query_params.get("user_id") or "").strip()[:80]
        if query_pid:
            participant_id = query_pid
            display_name = (websocket.query_params.get("name", "") or display_name).strip()[:32] or display_name

    if API_KEY:
        if provided_key:
            if not _is_valid_api_key(provided_key):
                await websocket.close(code=1008, reason="API key non valida")
                return
        elif not guest_auth_header and not guest_license:
            await websocket.close(code=1008, reason="API key mancante o autenticazione richiesta")
            return

    normalized = code.upper().strip()
    if not participant_id:
        await websocket.close(code=1008, reason="Identificativo partecipante mancante")
        return

    # Gate entitlement del guest (host già autorizzato alla creazione, ma condivide la stessa verifica).
    allowed, reason = _party_guest_entitlement(guest_auth_header, guest_license, guest_device)
    if not allowed:
        await websocket.close(code=1008, reason=reason or "Sonora Party richiede un account Pro")
        return

    async with party_lock:
        _cleanup_party_rooms()
        room = party_rooms.get(normalized)
        if not room:
            await websocket.close(code=1008, reason="Party non trovato o terminato")
            return
        is_host = secrets.compare_digest(host_token, room["hostToken"]) if host_token else False
        await websocket.accept(subprotocol=accepted_subprotocol)
        previous_participant = room["participants"].get(participant_id)
        room["participants"][participant_id] = {
            "id": participant_id,
            "name": display_name,
            "isHost": is_host,
            "joinedAt": previous_participant["joinedAt"] if previous_participant else time.time(),
        }
        room["sockets"][participant_id] = websocket
        room["updatedAt"] = time.time()

    await _broadcast_party(room)
    try:
        while True:
            message = await websocket.receive_json()
            action = str(message.get("action") or message.get("type") or "")
            if action in {"party_ping", "ping"}:
                clientSendMs = message.get("clientSendMs") or message.get("clientTime", 0)
                t2 = int(time.time() * 1000)
                t3 = int(time.time() * 1000)
                await websocket.send_json({
                    "type": "party_pong",
                    "clientSendMs": clientSendMs,
                    "serverRecvAtMs": t2,
                    "serverSentAtMs": t3
                })
                continue
            state_changed = False
            async with party_lock:
                participant = room["participants"].get(participant_id)
                if not participant:
                    break
                can_control = participant["isHost"] or room["allowGuestControls"]

                if action == "add_track" and can_control and len(room["queue"]) < 500:
                    track = _clean_party_track(message.get("track"))
                    if track:
                        should_start = room["currentQueueItemId"] is None
                        queue_item = {
                            "queueItemId": secrets.token_urlsafe(9),
                            "track": track,
                            "addedById": participant_id,
                            "addedByName": participant["name"],
                        }
                        room["queue"].append(queue_item)
                        if should_start:
                            room["currentQueueItemId"] = queue_item["queueItemId"]
                            room["positionSeconds"] = 0
                            room["positionMs"] = 0
                            room["playbackUpdatedAt"] = time.time()
                            room["isPlaying"] = True
                        state_changed = True
                elif action == "host_set_current" and participant["isHost"]:
                    track = _clean_party_track(message.get("track"))
                    if track:
                        queue_item = next(
                            (item for item in room["queue"] if item["track"]["id"] == track["id"]),
                            None,
                        )
                        if queue_item is None and len(room["queue"]) < 500:
                            queue_item = {
                                "queueItemId": secrets.token_urlsafe(9),
                                "track": track,
                                "addedById": participant_id,
                                "addedByName": participant["name"],
                            }
                            room["queue"].append(queue_item)
                        if queue_item is not None:
                            room["currentQueueItemId"] = queue_item["queueItemId"]
                            try:
                                room["positionMs"] = max(0, int(message.get("positionMs", 0)))
                            except (TypeError, ValueError):
                                room["positionMs"] = 0
                            room["positionSeconds"] = room["positionMs"] // 1000
                            room["isPlaying"] = bool(message.get("isPlaying", False))
                            room["playbackUpdatedAt"] = time.time()
                            state_changed = True
                elif action in {"host_play_track", "play_track_now"} and can_control:
                    track = _clean_party_track(message.get("track"))
                    if track:
                        queue_item = next(
                            (item for item in room["queue"] if item["track"]["id"] == track["id"]),
                            None,
                        )
                        if queue_item is None and len(room["queue"]) < 500:
                            queue_item = {
                                "queueItemId": secrets.token_urlsafe(9),
                                "track": track,
                                "addedById": participant_id,
                                "addedByName": participant["name"],
                            }
                            room["queue"].append(queue_item)
                        if queue_item is not None:
                            room["currentQueueItemId"] = queue_item["queueItemId"]
                            room["positionSeconds"] = 0
                            room["positionMs"] = 0
                            room["isPlaying"] = True
                            room["playbackUpdatedAt"] = time.time()
                            state_changed = True
                elif action == "remove_track" and can_control:
                    item_id = str(message.get("queueItemId", ""))
                    old_index = next((i for i, item in enumerate(room["queue"]) if item["queueItemId"] == item_id), -1)
                    if old_index >= 0:
                        was_current = room["currentQueueItemId"] == item_id
                        room["queue"].pop(old_index)
                        if was_current:
                            replacement_index = min(old_index, len(room["queue"]) - 1)
                            room["currentQueueItemId"] = room["queue"][replacement_index]["queueItemId"] if replacement_index >= 0 else None
                            room["positionSeconds"] = 0
                            room["positionMs"] = 0
                            room["playbackUpdatedAt"] = time.time()
                            room["isPlaying"] = bool(room["currentQueueItemId"])
                        state_changed = True
                elif action == "move_track" and can_control:
                    item_id = str(message.get("queueItemId", ""))
                    target_id = str(message.get("targetQueueItemId", ""))
                    place_after = bool(message.get("placeAfter", False))
                    old_index = next((i for i, item in enumerate(room["queue"]) if item["queueItemId"] == item_id), -1)
                    if old_index >= 0:
                        if target_id:
                            target_index = next((i for i, item in enumerate(room["queue"]) if item["queueItemId"] == target_id), -1)
                            if target_index >= 0 and target_index != old_index:
                                item = room["queue"].pop(old_index)
                                dest_index = next((i for i, itm in enumerate(room["queue"]) if itm["queueItemId"] == target_id), -1)
                                if dest_index >= 0:
                                    if place_after:
                                        room["queue"].insert(dest_index + 1, item)
                                    else:
                                        room["queue"].insert(dest_index, item)
                                    state_changed = True
                                else:
                                    room["queue"].insert(old_index, item)
                        else:
                            try:
                                new_index = max(0, min(int(message.get("toIndex", old_index)), len(room["queue"]) - 1))
                            except (TypeError, ValueError):
                                new_index = old_index
                            if new_index != old_index:
                                room["queue"].insert(new_index, room["queue"].pop(old_index))
                                state_changed = True
                elif action in {"import_playlist", "add_tracks_batch"} and can_control:
                    raw_tracks = message.get("tracks") or []
                    added_count = 0
                    for raw in raw_tracks[:50]:
                        track = _clean_party_track(raw)
                        if track and len(room["queue"]) < 500:
                            room["queue"].append({
                                "queueItemId": secrets.token_urlsafe(9),
                                "track": track,
                                "addedById": participant_id,
                                "addedByName": participant["name"],
                            })
                            added_count += 1
                    if added_count > 0:
                        if room["currentQueueItemId"] is None and room["queue"]:
                            room["currentQueueItemId"] = room["queue"][0]["queueItemId"]
                            room["positionSeconds"] = 0
                            room["positionMs"] = 0
                        state_changed = True
                elif action == "play_track" and can_control:
                    item_id = str(message.get("queueItemId", ""))
                    if any(item["queueItemId"] == item_id for item in room["queue"]):
                        room["currentQueueItemId"] = item_id
                        room["positionSeconds"] = 0
                        room["positionMs"] = 0
                        room["playbackUpdatedAt"] = time.time()
                        room["isPlaying"] = True
                        state_changed = True
                elif action == "play_pause" and can_control:
                    now = time.time()
                    explicit_pos = message.get("positionMs")
                    if explicit_pos is None and message.get("positionSeconds") is not None:
                        try:
                            explicit_pos = int(message.get("positionSeconds", 0)) * 1000
                        except (TypeError, ValueError):
                            pass
                    elif explicit_pos is None and message.get("position") is not None:
                        try:
                            explicit_pos = int(float(message.get("position", 0)) * 1000)
                        except (TypeError, ValueError):
                            pass

                    if explicit_pos is not None:
                        try:
                            room["positionMs"] = max(0, int(explicit_pos))
                            room["positionSeconds"] = room["positionMs"] // 1000
                        except (TypeError, ValueError):
                            pass
                    elif room["isPlaying"]:
                        room["positionMs"] += max(
                            0,
                            int((now - room["playbackUpdatedAt"]) * 1000),
                        )
                        room["positionSeconds"] = room["positionMs"] // 1000
                    target_playing = bool(message.get("isPlaying", not room["isPlaying"]))
                    if room["currentQueueItemId"] is None or not room["queue"]:
                        room["isPlaying"] = False
                    else:
                        room["isPlaying"] = target_playing
                    room["playbackUpdatedAt"] = now
                    state_changed = True
                elif action == "stop" and can_control:
                    room["isPlaying"] = False
                    room["positionSeconds"] = 0
                    room["positionMs"] = 0
                    room["playbackUpdatedAt"] = time.time()
                    state_changed = True
                elif action in {"next", "previous"} and can_control and room["queue"]:
                    current_index = next((i for i, item in enumerate(room["queue"]) if item["queueItemId"] == room["currentQueueItemId"]), 0)
                    delta = 1 if action == "next" else -1
                    new_index = (current_index + delta) % len(room["queue"])
                    room["currentQueueItemId"] = room["queue"][new_index]["queueItemId"]
                    room["positionSeconds"] = 0
                    room["positionMs"] = 0
                    room["playbackUpdatedAt"] = time.time()
                    room["isPlaying"] = True
                    state_changed = True
                elif action in {"set_permissions", "host_control"} and participant["isHost"]:
                    room["allowGuestControls"] = bool(message.get("allowGuestControls", False))
                    state_changed = True
                elif action == "sync_playback" and can_control:
                    new_queue_id = message.get("queueItemId")
                    if new_queue_id is not None:
                        item_id = str(new_queue_id).strip()
                        if not item_id or any(item["queueItemId"] == item_id for item in room["queue"]):
                            room["currentQueueItemId"] = item_id or None
                    room["isPlaying"] = bool(message.get("isPlaying", False))
                    try:
                        requested_position_ms = message.get("positionMs")
                        if requested_position_ms is None:
                            requested_position_ms = int(message.get("positionSeconds", 0)) * 1000
                        room["positionMs"] = max(0, int(requested_position_ms))
                        room["positionSeconds"] = room["positionMs"] // 1000
                        room["playbackUpdatedAt"] = time.time()
                    except (TypeError, ValueError):
                        pass
                    if room["currentQueueItemId"] is None:
                        room["isPlaying"] = False
                        room["positionSeconds"] = 0
                        room["positionMs"] = 0
                        room["playbackUpdatedAt"] = time.time()
                    else:
                        reported_duration = _parse_duration(message.get("durationSeconds", 0))
                        if reported_duration > 0:
                            for q_item in room["queue"]:
                                if q_item.get("queueItemId") == room["currentQueueItemId"]:
                                    if q_item.get("durationSeconds", 0) <= 0:
                                        q_item["durationSeconds"] = reported_duration
                                    if isinstance(q_item.get("track"), dict) and q_item["track"].get("durationSeconds", 0) <= 0:
                                        q_item["track"]["durationSeconds"] = reported_duration
                                    break
                    state_changed = True

                if state_changed:
                    room["revision"] += 1
                    room["updatedAt"] = time.time()
            if state_changed:
                if action == "sync_playback":
                    await _broadcast_party(room, exclude_socket=websocket)
                else:
                    await _broadcast_party(room)
    except (WebSocketDisconnect, RuntimeError, ValueError):
        pass
    finally:
        async with party_lock:
            # If this participant has already reconnected, this is the old socket finishing.
            # Its cleanup must not remove the live replacement.
            is_current_socket = room["sockets"].get(participant_id) is websocket
            if is_current_socket:
                room["sockets"].pop(participant_id, None)
                room["participants"].pop(participant_id, None)
                room["updatedAt"] = time.time()
        if is_current_socket:
            await _broadcast_party(room)

def _get_landing_page_html() -> str:
    return """<!DOCTYPE html>
<html lang="it">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>Sonora — Player Musicale Indipendente & Audiofilo</title>
    <meta name="description" content="Ascolta tutta la tua musica preferita in alta fedeltà, senza limiti e con sincronizzazione cloud in tempo reale.">
    <style>
        * { box-sizing: border-box; margin: 0; padding: 0; }
        body {
            background-color: #121414;
            color: #E4E2E0;
            font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
            line-height: 1.6;
            padding: 0 1.25rem 3rem 1.25rem;
            display: flex;
            flex-direction: column;
            align-items: center;
            min-height: 100vh;
        }
        .container {
            max-width: 680px;
            width: 100%;
            margin: 0 auto;
            text-align: center;
        }
        .header {
            margin-top: 3.5rem;
            margin-bottom: 2rem;
            display: flex;
            flex-direction: column;
            align-items: center;
        }
        .logo-svg {
            width: 64px;
            height: 64px;
            margin-bottom: 1.25rem;
        }
        h1 {
            font-size: 2.75rem;
            font-weight: 800;
            letter-spacing: -0.04em;
            color: #FFFFFF;
            margin-bottom: 0.5rem;
        }
        .tagline {
            font-size: 1.15rem;
            color: #A0A2A2;
            margin-bottom: 2rem;
            max-width: 500px;
        }
        .download-box {
            background: linear-gradient(180deg, #1F201F 0%, #171818 100%);
            border: 1px solid #2E3030;
            border-radius: 20px;
            padding: 2rem;
            margin-bottom: 2.5rem;
            box-shadow: 0 20px 40px rgba(0,0,0,0.4);
        }
        .download-btn {
            display: inline-flex;
            flex-direction: column;
            align-items: center;
            justify-content: center;
            background: #FFFFFF;
            color: #121414;
            text-decoration: none;
            padding: 1rem 2.5rem;
            border-radius: 50px;
            font-weight: 700;
            font-size: 1.15rem;
            transition: transform 0.15s ease, box-shadow 0.15s ease, background 0.15s ease;
            box-shadow: 0 8px 24px rgba(255,255,255,0.15);
        }
        .download-btn:hover {
            transform: translateY(-2px);
            box-shadow: 0 12px 32px rgba(255,255,255,0.25);
            background: #F0EEEE;
        }
        .download-btn:active {
            transform: translateY(1px);
        }
        .version-badge {
            font-size: 0.8rem;
            color: #666;
            font-weight: 500;
            margin-top: 0.2rem;
        }
        .meta-info {
            font-size: 0.85rem;
            color: #7D8080;
            margin-top: 1rem;
        }
        .grid {
            display: grid;
            grid-template-columns: 1fr 1fr;
            gap: 1rem;
            margin-bottom: 2.5rem;
            text-align: left;
        }
        @media (max-width: 560px) {
            .grid { grid-template-columns: 1fr; }
            h1 { font-size: 2.2rem; }
        }
        .card {
            background: #1A1B1A;
            border: 1px solid #262828;
            border-radius: 14px;
            padding: 1.25rem;
        }
        .card-icon {
            font-size: 1.5rem;
            margin-bottom: 0.5rem;
        }
        .card-title {
            font-size: 1rem;
            font-weight: 700;
            color: #FFFFFF;
            margin-bottom: 0.35rem;
        }
        .card-desc {
            font-size: 0.85rem;
            color: #9C9E9E;
        }
        .guide-box {
            background: #161818;
            border: 1px solid #242626;
            border-radius: 16px;
            padding: 1.5rem;
            text-align: left;
            margin-bottom: 3rem;
        }
        .guide-title {
            font-size: 1.05rem;
            font-weight: 700;
            color: #FFFFFF;
            margin-bottom: 1rem;
            display: flex;
            align-items: center;
            gap: 0.5rem;
        }
        .step {
            display: flex;
            align-items: flex-start;
            gap: 0.75rem;
            margin-bottom: 0.85rem;
            font-size: 0.9rem;
            color: #C2C4C4;
        }
        .step-num {
            background: #282A2A;
            color: #FFFFFF;
            width: 24px;
            height: 24px;
            border-radius: 50%;
            display: flex;
            align-items: center;
            justify-content: center;
            font-size: 0.75rem;
            font-weight: 700;
            flex-shrink: 0;
            margin-top: 2px;
        }
        footer {
            font-size: 0.8rem;
            color: #5B5D5D;
            margin-top: auto;
            text-align: center;
        }
    </style>
</head>
<body>
    <div class="container">
        <header class="header">
            <svg class="logo-svg" viewBox="0 0 64 64" fill="none" xmlns="http://www.w3.org/2000/svg">
                <rect x="10" y="24" width="7" height="16" rx="3.5" fill="#FFFFFF"/>
                <rect x="23" y="12" width="7" height="40" rx="3.5" fill="#FFFFFF"/>
                <rect x="36" y="18" width="7" height="28" rx="3.5" fill="#FFFFFF"/>
                <rect x="49" y="27" width="7" height="10" rx="3.5" fill="#FFFFFF"/>
            </svg>
            <h1>Sonora</h1>
            <p class="tagline">L'ecosistema musicale indipendente per Android. Audiofilo, libero e senza compromessi.</p>
        </header>

        <div class="download-box">
            <a href="/api/app/download" class="download-btn">
                <span>Scarica Sonora per Android</span>
                <span class="version-badge">v1.1.0 • APK Diretto (9.4 MB)</span>
            </a>
            <p class="meta-info">Compatibile con Android 7.0 (Nougat) e versioni successive. Nessun tracciamento.</p>
        </div>

        <div class="grid">
            <div class="card">
                <div class="card-icon">🎚️</div>
                <div class="card-title">Equalizzatore DSP a 5 Bande</div>
                <div class="card-desc">Curva di risposta Spline in tempo reale, Bass Boost, Virtualizer 3D e True-Peak safe -1 dBTP.</div>
            </div>
            <div class="card">
                <div class="card-icon">👥</div>
                <div class="card-title">Sonora Party Sincrono</div>
                <div class="card-desc">Ascolta insieme agli amici in perfetta sincronia millisecondica multi-dispositivo tramite WebSocket.</div>
            </div>
            <div class="card">
                <div class="card-icon">☁️</div>
                <div class="card-title">Sincronizzazione Cloud</div>
                <div class="card-desc">Le tue playlist, preferiti e cronologia sono sincronizzati istantaneamente su tutti i tuoi dispositivi.</div>
            </div>
            <div class="card">
                <div class="card-icon">📥</div>
                <div class="card-title">Importazione Illimitata</div>
                <div class="card-desc">Importa playlist fino a 5.000 brani da Spotify, Deezer, Apple Music e YouTube in pochi istanti.</div>
            </div>
        </div>

        <div class="guide-box">
            <div class="guide-title">
                <span>📱</span> Come installare l'app in 3 passaggi
            </div>
            <div class="step">
                <span class="step-num">1</span>
                <div>Premi il pulsante <strong>Scarica Sonora per Android</strong> in alto per scaricare il file <code>sonora-latest.apk</code>.</div>
            </div>
            <div class="step">
                <span class="step-num">2</span>
                <div>Apri il file scaricato. Se il browser mostra un avviso, tocca <em>Impostazioni</em> e consenti <strong>"Installa app sconosciute"</strong>.</div>
            </div>
            <div class="step">
                <span class="step-num">3</span>
                <div>Se Google Play Protect mostra <em>"App bloccata"</em>, tocca <strong>Dettagli</strong> e seleziona <strong>"Installa comunque"</strong>. I futuri aggiornamenti avverranno in automatico dall'app!</div>
            </div>
        </div>

        <footer>
            <p>Sonora Music Ecosystem • Self-Hosted Cloud Backend • v1.0.4</p>
        </footer>
    </div>
</body>
</html>"""


@app.get("/")
def read_root(request: Request):
    accept_header = request.headers.get("accept", "")
    if "text/html" in accept_header:
        return HTMLResponse(content=_get_landing_page_html(), status_code=200)
    return {"status": "online", "message": "Sonora Music Backend"}

@app.get("/health")
def health_check():
    return {"status": "ok"}


@app.get("/api/spotify/callback")
def spotify_callback(code: str | None = None, state: str | None = None, error: str | None = None):
    """Return Spotify's HTTPS OAuth callback to the Sonora Android app."""
    params = {key: value for key, value in {"code": code, "state": state, "error": error}.items() if value}
    return RedirectResponse(url=f"sonora://spotify-callback?{urlencode(params)}")


@app.get("/api/tidal/callback")
def tidal_callback(code: str | None = None, state: str | None = None, error: str | None = None):
    """Return TIDAL's HTTPS OAuth callback to the Sonora Android app."""
    params = {key: value for key, value in {"code": code, "state": state, "error": error}.items() if value}
    return RedirectResponse(url=f"sonora://tidal-callback?{urlencode(params)}")

def _search_local_fts(query: str, limit: int = 5) -> list[dict]:
    try:
        with _open_cache_db() as conn:
            clean_q = re.sub(r"[^\w\s]", "", query).strip()
            if not clean_q:
                return []
            fts_query = " ".join([f"{term}*" for term in clean_q.split() if term])
            rows = conn.execute(
                """
                SELECT t.id, t.title, t.artist, t.album, t.duration_ms, t.loudness_lufs
                FROM tracks_fts f
                JOIN tracks t ON t.id = f.id
                WHERE tracks_fts MATCH ? AND t.available = 1
                LIMIT ?
                """,
                (fts_query, limit)
            ).fetchall()
            return [
                {
                    "id": r[0],
                    "title": r[1],
                    "artist": r[2] or "Master Audio",
                    "album": r[3] or "Sonora Master",
                    "durationSeconds": int((r[4] or 0) / 1000) if r[4] else 180,
                    "coverUrl": "https://images.unsplash.com/photo-1614613535308-eb5fbd3d2c17?w=600&q=80",
                    "isLocalMaster": True,
                }
                for r in rows
            ]
    except Exception as e:
        logging.debug("FTS5 search bypassed: %s", e)
        return []


@app.get("/api/search")
def search(q: str, request: Request = None, background_tasks: BackgroundTasks = None):
    if request:
        _enforce_rate_limit(request, _search_rate_limiter, "search", detail="Troppe ricerche. Rallenta.")

    query_key = q.lower().strip()
    cached = search_cache.get(query_key)
    if cached and cached["expires_at"] > time.time():
        if background_tasks and cached["response"].get("tracks"):
            top = cached["response"]["tracks"][0]
        return cached["response"]
    persisted = _persistent_cache_get("search", query_key)
    if persisted is not None:
        search_cache[query_key] = {
            "response": persisted,
            "expires_at": time.time() + SEARCH_TTL_SECONDS,
        }
        if background_tasks and persisted.get("tracks"):
            top = persisted["tracks"][0]
        return persisted

    try:
        local_masters = _search_local_fts(q, limit=5)
        results = ytmusic.search(q, filter="songs")
        tracks = list(local_masters)
        for item in results[:15]:
            video_id = item.get("videoId")
            if not video_id:
                continue
            
            title = item.get("title", "Unknown Title")
            artists = ", ".join([a["name"] for a in item.get("artists", [])]) or "Unknown Artist"
            album_info = item.get("album")
            album_name = album_info.get("name", "Single") if album_info else "Single"
            album_id = album_info.get("id") if album_info else None
            
            thumbnails = item.get("thumbnails", [])
            cover_url = thumbnails[-1]["url"] if thumbnails else "https://images.unsplash.com/photo-1614613535308-eb5fbd3d2c17?w=600&q=80"
            
            duration_sec = item.get("duration_seconds", 180)
            
            tracks.append({
                "id": video_id,
                "title": title,
                "artist": artists,
                "album": album_name,
                "albumId": album_id,
                "coverUrl": cover_url,
                "durationSeconds": duration_sec
            })
        response = {"tracks": tracks}
        search_cache[query_key] = {
            "response": response,
            "expires_at": time.time() + SEARCH_TTL_SECONDS,
        }
        _persistent_cache_put("search", query_key, response, SEARCH_TTL_SECONDS)
        if background_tasks and tracks:
            top = tracks[0]
        return response
    except Exception as e:
        logging.error(f"Search error: {e}")
        raise HTTPException(status_code=500, detail=str(e))

_BLOCKED_UPSTREAM_HEADERS = {
    "authorization",
    "connection",
    "content-length",
    "cookie",
    "host",
    "proxy-authorization",
    "range",
    "transfer-encoding",
}


def _sanitize_upstream_headers(headers):
    """Keep extractor headers safe for a new server-side HTTP request."""
    if not isinstance(headers, dict):
        return {}
    sanitized = {}
    for raw_name, raw_value in headers.items():
        name = str(raw_name).strip()
        value = str(raw_value).strip()
        if (
            not name
            or not value
            or name.casefold() in _BLOCKED_UPSTREAM_HEADERS
            or "\r" in name
            or "\n" in name
            or "\r" in value
            or "\n" in value
        ):
            continue
        sanitized[name] = value
    return sanitized


def _entry_with_playable_source(entry, source):
    merged = dict(entry)
    merged["url"] = source["url"]
    headers = {}
    headers.update(_sanitize_upstream_headers(entry.get("http_headers")))
    headers.update(_sanitize_upstream_headers(source.get("http_headers")))
    if headers:
        merged["http_headers"] = headers
    return merged


def _first_playable_entry(info):
    if not info:
        return None
    entries = info.get("entries") if isinstance(info, dict) else None
    candidates = entries if entries is not None else [info]
    for entry in candidates or []:
        if not entry:
            continue
        if entry.get("url"):
            return _entry_with_playable_source(entry, entry)
        requested = entry.get("requested_downloads") or []
        if requested and requested[0].get("url"):
            return _entry_with_playable_source(entry, requested[0])
        audio_formats = [
            fmt for fmt in entry.get("formats", [])
            if fmt.get("url") and fmt.get("acodec") not in {None, "none"}
        ]
        if audio_formats:
            selected = max(
                audio_formats,
                key=lambda fmt: fmt.get("abr") or fmt.get("tbr") or 0,
            )
            return _entry_with_playable_source(entry, selected)
    return None


def _upstream_request_headers(extracted, requested_range=None):
    # Signed media URLs can depend on yt-dlp's browser identity. Never replace it
    # with Media3's Android User-Agent: that made otherwise valid URLs return 403.
    defaults = _sanitize_upstream_headers(dict(ytdlp_std_headers))
    headers = defaults
    headers.update(_sanitize_upstream_headers(extracted.get("_httpHeaders")))
    headers.setdefault("Accept", "*/*")
    headers["Accept-Encoding"] = "identity"
    if requested_range:
        headers["Range"] = requested_range
    return headers


def _refresh_stream_source(id, q, failed_source):
    """Refresh a rejected URL once, sharing the result with concurrent requests."""
    failed_generation = failed_source.get("_extractedAt")
    with _stream_lock(id):
        cached = stream_cache.get(id)
        if cached and (time.time() - cached["ts"]) < STREAM_SOURCE_TTL_SECONDS:
            current = cached["response"]
            if current.get("_extractedAt") != failed_generation:
                return current

        persisted = _persistent_cache_get(STREAM_CACHE_NAMESPACE, id)
        if persisted is not None and persisted.get("_extractedAt") != failed_generation:
            return persisted

        stream_cache.pop(id, None)
        _persistent_cache_delete(STREAM_CACHE_NAMESPACE, id)
        return _extract_stream_url(id, q)


def _cached_or_extracted_stream(id: str, q: str | None = None):
    try:
        cached = stream_cache.get(id)
        if cached and (time.time() - cached["ts"]) < STREAM_SOURCE_TTL_SECONDS:
            return cached["response"]

        persisted = _persistent_cache_get(STREAM_CACHE_NAMESPACE, id)
        if persisted is not None:
            return persisted

        # If multiple guests enqueue the same uncached track, only one yt-dlp
        # extraction runs. The others wait briefly and reuse its result.
        with _stream_lock(id):
            cached = stream_cache.get(id)
            if cached and (time.time() - cached["ts"]) < STREAM_SOURCE_TTL_SECONDS:
                return cached["response"]
            persisted = _persistent_cache_get(STREAM_CACHE_NAMESPACE, id)
            if persisted is not None:
                return persisted
            return _extract_stream_url(id, q)
    except Exception as e:
        logging.warning(f"Background stream extraction skipped/failed for {id} ({q}): {e}")
        return None


def _proxy_signature(id: str, tier_or_expires: str | int = "auto", expires_at: int = 0, secret: str = PRIMARY_STREAM_HMAC_SECRET) -> str:
    if isinstance(tier_or_expires, int) and expires_at == 0:
        tier = "auto"
        exp = tier_or_expires
    else:
        tier = str(tier_or_expires)
        exp = expires_at
    message = f"{id}:{tier}:{exp}".encode("utf-8")
    return hmac.new(
        secret.encode("utf-8"),
        message,
        hashlib.sha256,
    ).hexdigest()


def _verify_proxy_signature(id: str, tier: str, expires_at: int, signature: str) -> bool:
    if expires_at < int(time.time()):
        return False
    for secret in STREAM_HMAC_SECRETS:
        # 1. Verifica moderna legata al tier {id}:{tier}:{expires}
        modern_sig = _proxy_signature(id, tier, expires_at, secret)
        if hmac.compare_digest(signature, modern_sig):
            return True
        # 2. Verifica con tier generico "auto"
        auto_sig = _proxy_signature(id, "auto", expires_at, secret)
        if hmac.compare_digest(signature, auto_sig):
            return True
        # 3. Verifica compatibilita legacy {id}:{expires}
        legacy_msg = f"{id}:{expires_at}".encode("utf-8")
        legacy_sig = hmac.new(secret.encode("utf-8"), legacy_msg, hashlib.sha256).hexdigest()
        if hmac.compare_digest(signature, legacy_sig):
            return True
    return False


def _request_public_base_url(request: Request) -> str:
    """Return an audio-proxy address reachable by the current client."""
    if CONFIGURED_PUBLIC_BASE_URL:
        return CONFIGURED_PUBLIC_BASE_URL

    forwarded_proto = request.headers.get("x-forwarded-proto", "").split(",", 1)[0].strip()
    scheme = forwarded_proto if forwarded_proto in {"http", "https"} else request.url.scheme
    forwarded_host = request.headers.get("x-forwarded-host", "").split(",", 1)[0].strip()
    host = forwarded_host or request.headers.get("host", "").strip()
    if not host:
        return str(request.base_url).rstrip("/")
    return f"{scheme}://{host}".rstrip("/")


# =========================================================================
# === SIGNER HMAC INTER-NODO & VALIDAZIONE ROUTE AUDIO (HYBRID ARCH) ===
# =========================================================================

ALLOWED_AUDIO_QUERY_PARAMS = {
    "id", "exp", "uid", "kid", "sig", "t", "tier", "quality", "v", "q", "signature", "expires", "yt_id",
    "duration", "dur", "title", "artist", "album"
}

def _validate_audio_query_params(raw_query: str) -> list[tuple[str, str]]:
    if not raw_query:
        return []
    parts = raw_query.split("&")
    keys_seen = set()
    parsed_items = []
    for part in parts:
        if not part:
            continue
        if "=" in part:
            k_raw, v_raw = part.split("=", 1)
        else:
            k_raw, v_raw = part, ""
        try:
            for seg in (k_raw, v_raw):
                if "%" in seg:
                    test_pos = 0
                    while True:
                        idx = seg.find("%", test_pos)
                        if idx == -1:
                            break
                        hex_digits = seg[idx+1:idx+3]
                        if len(hex_digits) < 2 or not all(c in "0123456789abcdefABCDEF" for c in hex_digits):
                            raise ValueError(f"Bad percent escape: %{hex_digits}")
                        test_pos = idx + 3
            k = urllib.parse.unquote(k_raw, errors="strict")
            v = urllib.parse.unquote(v_raw, errors="strict")
        except Exception:
            raise HTTPException(status_code=400, detail="Malformed URL encoding or invalid percent escape")
        if any(c in k for c in ("\r", "\n", "\0", "//", "..")):
            raise HTTPException(status_code=400, detail="Invalid character in query parameter key")
        if k in keys_seen:
            raise HTTPException(status_code=400, detail=f"Duplicate query parameter: {k}")
        keys_seen.add(k)
        if k not in ALLOWED_AUDIO_QUERY_PARAMS:
            raise HTTPException(status_code=400, detail=f"Unknown query parameter: {k}")
        parsed_items.append((k, v))
    return parsed_items

def _sign_worker_request(method: str, path: str, query_items: list[tuple[str, str]]) -> dict[str, str]:
    ts = str(int(time.time()))
    nonce = str(uuid.uuid4())
    kid = SONORA_WORKER_KEY_ID
    sorted_items = sorted(query_items, key=lambda x: (x[0], x[1]))
    canonical_query = "&".join(f"{urllib.parse.quote(k, safe='')}={urllib.parse.quote(v, safe='')}" for k, v in sorted_items)
    canonical_str = f"{method.upper()}\n{path}\n{canonical_query}\n{kid}\n{ts}\n{nonce}"
    sig = hmac.new(SONORA_WORKER_SECRET.encode("utf-8"), canonical_str.encode("utf-8"), hashlib.sha256).hexdigest()
    return {
        "X-Worker-Key-Id": kid,
        "X-Worker-Timestamp": ts,
        "X-Worker-Nonce": nonce,
        "X-Worker-Signature": sig,
    }


def _build_canonical_audio_params(
    artist: Optional[str] = "",
    dur: Optional[str | int] = "",
    id: str = "",
    q: Optional[str] = "",
    title: Optional[str] = "",
    yt_id: Optional[str] = None
) -> str:
    """Normalizzazione rigorosa della stringa canonica per l'hashing HMAC (unquote_plus + strip)."""
    norm_artist = urllib.parse.unquote_plus(str(artist or "")).strip()
    norm_dur = urllib.parse.unquote_plus(str(dur or "")).strip()
    norm_id = urllib.parse.unquote_plus(str(id or "")).strip()
    norm_q = urllib.parse.unquote_plus(str(q or "")).strip()
    norm_title = urllib.parse.unquote_plus(str(title or "")).strip()
    base = f"artist={norm_artist}&dur={norm_dur}&id={norm_id}&q={norm_q}&title={norm_title}"
    if yt_id is not None:
        base += f"&yt_id={urllib.parse.unquote_plus(str(yt_id)).strip()}"
    return base


_valid_users_cache: dict[str, float] = {}  # {uid: expire_ts}

def _is_user_valid(uid: str, conn: sqlite3.Connection) -> bool:
    """Verifica validità utente con cache in memoria a 120s per mitigare I/O SQLite su Range 206."""
    now = time.time()
    if _valid_users_cache.get(uid, 0) > now:
        return True
    row = conn.execute("SELECT 1 FROM users WHERE id = ?", (uid,)).fetchone()
    if row:
        _valid_users_cache[uid] = now + 120.0
        return True
    return False


def _verify_client_audio_request(request: Request, path: str, query_dict: dict[str, str]) -> str:
    # 1. Bearer JWT
    auth_header = request.headers.get("Authorization", "")
    if auth_header.startswith("Bearer "):
        token = auth_header[7:].strip()
        uid = _verify_auth_token(token)
        if uid:
            return uid
        raise HTTPException(status_code=401, detail="Invalid or expired access token")
        
    # 2. Signed URL
    track_id = query_dict.get("id")
    exp_str = query_dict.get("exp") or query_dict.get("expires")
    uid = query_dict.get("uid") or "anonymous"
    kid = query_dict.get("kid") or SONORA_STREAM_KEY_ID
    sig = query_dict.get("sig") or query_dict.get("signature")
    
    if not (track_id and exp_str and sig):
        raise HTTPException(status_code=401, detail="Missing authentication (Bearer token or Signed URL required)")
        
    if kid != SONORA_STREAM_KEY_ID:
        raise HTTPException(status_code=401, detail="Unknown stream key id")
        
    now = int(time.time())
    try:
        exp = int(exp_str)
    except ValueError:
        raise HTTPException(status_code=401, detail="Invalid expiration timestamp")
        
    if exp < now:
        raise HTTPException(status_code=401, detail="Signed URL expired")
        
    if exp > now + 360:
        raise HTTPException(status_code=401, detail="Expiration timestamp anomaly (too far in future)")
        
    # Verify canonical parameter hash (prevents query tampering attacks on q, duration, title, artist)
    q_val = query_dict.get("q", "")
    dur_val = query_dict.get("duration") or query_dict.get("dur", "")
    title_val = query_dict.get("title", "")
    artist_val = query_dict.get("artist", "")
    yt_id_val = query_dict.get("yt_id")
    has_query_metadata = any(bool(v.strip()) for v in (q_val, dur_val, title_val, artist_val))

    canonical_params = _build_canonical_audio_params(
        artist=artist_val,
        dur=dur_val,
        id=track_id,
        q=q_val,
        title=title_val,
        yt_id=yt_id_val
    )
    param_hash = hashlib.sha256(canonical_params.encode("utf-8")).hexdigest()[:16]

    payload_with_hash = f"{path}|{track_id}|{exp_str}|{uid}|{kid}|{param_hash}".encode("utf-8")
    payload_legacy = f"{path}|{track_id}|{exp_str}|{uid}|{kid}".encode("utf-8")

    sig_matches = False
    for secret in SONORA_STREAM_SECRETS_LIST:
        expected_sig_with_hash = hmac.new(secret, payload_with_hash, hashlib.sha256).hexdigest()
        if hmac.compare_digest(sig.lower(), expected_sig_with_hash.lower()):
            sig_matches = True
            break
        # Legacy signature WITHOUT hash is only permitted if NO query metadata was supplied
        if not has_query_metadata:
            expected_sig_legacy = hmac.new(secret, payload_legacy, hashlib.sha256).hexdigest()
            if hmac.compare_digest(sig.lower(), expected_sig_legacy.lower()):
                sig_matches = True
                break

    if not sig_matches and not has_query_metadata:
        tier = query_dict.get("tier") or query_dict.get("quality") or "auto"
        if _verify_proxy_signature(track_id, tier, exp, sig):
            sig_matches = True

    if not sig_matches:
        raise HTTPException(status_code=401, detail="Invalid stream signature")

    # Secure Token Disconnection: If user is authenticated, ensure user still exists in DB
    if uid and uid != "anonymous":
        with _open_cache_db() as conn:
            if not _is_user_valid(uid, conn):
                raise HTTPException(status_code=401, detail="Authenticated user no longer valid")

    return uid


_DURATION_REGEX = re.compile(r"^(\d{1,2}):(\d{2})(?::(\d{2}))?$")

def _extract_duration_from_runs(runs: list) -> Optional[int]:
    """Cerca a ritroso nei runs il primo testo che corrisponde a un formato orario."""
    if not runs:
        return None
    for run in reversed(runs):
        text = run.get("text", "").strip() if isinstance(run, dict) else str(run).strip()
        match = _DURATION_REGEX.match(text)
        if match:
            parts = [int(p) for p in match.groups() if p is not None]
            if len(parts) == 2:
                return parts[0] * 60 + parts[1]
            if len(parts) == 3:
                return parts[0] * 3600 + parts[1] * 60 + parts[2]
    return None

def _parse_duration_seconds(duration_str: str) -> Optional[int]:
    """Converte '3:45' o '1:02:30' o stringa con formato orario in secondi interi."""
    if not duration_str:
        return None
    m = re.search(r'\b(\d{1,2}):(\d{2})(?::(\d{2}))?\b', duration_str.strip())
    if not m:
        return None
    try:
        if m.group(3) is not None:
            return int(m.group(1)) * 3600 + int(m.group(2)) * 60 + int(m.group(3))
        else:
            return int(m.group(1)) * 60 + int(m.group(2))
    except Exception:
        return None

def _build_cache_query_key(raw_query: str, duration: Optional[int] = None) -> str:
    norm_q = normalize_search_query(raw_query)
    if duration and duration > 0:
        return f"{norm_q}##dur_{duration}"
    return norm_q

def normalize_search_query(text: str) -> str:
    if not text:
        return ""
    normalized = unicodedata.normalize('NFKC', text).lower()
    normalized = "".join(c for c in unicodedata.normalize('NFD', normalized) if unicodedata.category(c) != 'Mn')
    tags_pattern = r'\b(official\s+(music\s+)?video|official\s+audio|lyric\s+video|visualizer|audio\s+only|hd|4k|remastered|remaster)\b'
    normalized = re.sub(tags_pattern, '', normalized)
    normalized = re.sub(r'[\(\[\{][^\)\]\}]*[\)\]\}]', lambda m: '' if any(k in m.group(0) for k in ('video', 'audio', 'visualizer', 'version', 'remaster', 'hq', 'hd')) else m.group(0), normalized)
    normalized = re.sub(r'(\bfeat\.?|\bft\.?|\bprod\.?|[&+/|\-])', ' ', normalized)
    normalized = re.sub(r'[^\w\s]', ' ', normalized)
    return re.sub(r'\s+', ' ', normalized).strip()

def _extract_music_video_type(item: dict) -> Optional[str]:
    if not isinstance(item, dict):
        return None
    try:
        overlay = item.get("overlay", {}).get("musicItemThumbnailOverlayRenderer", {})
        play_nav = overlay.get("content", {}).get("musicPlayButtonRenderer", {}).get("playNavigationEndpoint", {})
        watch_ep = play_nav.get("watchEndpoint") or item.get("navigationEndpoint", {}).get("watchEndpoint")
        if watch_ep:
            mvt = watch_ep.get("watchEndpointMusicSupportedConfigs", {}).get("watchEndpointMusicConfig", {}).get("musicVideoType")
            if mvt:
                return str(mvt)
    except Exception:
        pass

    def _find(obj):
        if isinstance(obj, dict):
            if "musicVideoType" in obj:
                return str(obj["musicVideoType"])
            if "watchEndpointMusicConfig" in obj and isinstance(obj["watchEndpointMusicConfig"], dict):
                val = obj["watchEndpointMusicConfig"].get("musicVideoType")
                if val:
                    return str(val)
            for v in obj.values():
                res = _find(v)
                if res:
                    return res
        elif isinstance(obj, list):
            for it in obj:
                res = _find(it)
                if res:
                    return res
        return None

    return _find(item)


def _clean_title_core(text: str) -> str:
    """
    Estrae il nucleo essenziale del titolo rimuovendo:
    - Tutte le parentesi tonde, quadre, graffe con il loro contenuto (feat, remix, live, bonus, ecc.)
    - Suffissi come feat., ft., featuring, with, prod., radio edit, remaster, remastered
    - Punteggiatura e caratteri non alfanumerici
    """
    if not text:
        return ""
    t = unicodedata.normalize('NFKC', text).lower()
    t = "".join(c for c in unicodedata.normalize('NFD', t) if unicodedata.category(c) != 'Mn')
    t = re.sub(r'[\(\[\{][^\)\]\}]*[\)\]\}]', ' ', t)
    t = re.sub(r'\b(feat\.?|ft\.?|featuring|prod\.?|remaster(ed)?|radio edit|deluxe|bonus track)\b.*$', ' ', t, flags=re.IGNORECASE)
    t = re.sub(r'[^\w\s]', ' ', t)
    return re.sub(r'\s+', ' ', t).strip()


def _extract_individual_artists(artist_str: str) -> list[str]:
    if not artist_str:
        return []
    parts = re.split(r'[,&;/|•]|\b(?:feat\.?|ft\.?|featuring|with|and|x)\b', artist_str, flags=re.IGNORECASE)
    cleaned = []
    for p in parts:
        c = _clean_title_core(p)
        if c:
            cleaned.append(c)
    return cleaned


def _score_innertube_candidate(
    query: str,
    title: str,
    artist: str,
    is_song: bool,
    candidate_duration: Optional[int] = None,
    expected_duration: Optional[int] = None,
    author: str = "",
    music_video_type: Optional[str] = None,
    target_title: Optional[str] = None,
    target_artist: Optional[str] = None
) -> tuple[float, bool]:
    norm_q = normalize_search_query(query)
    norm_title = normalize_search_query(title)
    norm_artist = normalize_search_query(artist)
    norm_full = normalize_search_query(f"{artist} {title}")
    norm_full_rev = normalize_search_query(f"{title} {artist}")
    q_tokens = set(norm_q.split())
    if not q_tokens:
        return 0.0, False
    full_tokens = set(norm_full.split())
    overlap = q_tokens.intersection(full_tokens)
    overlap_ratio = len(overlap) / len(q_tokens)
    ratio_full = difflib.SequenceMatcher(None, norm_q, norm_full).ratio()
    ratio_rev = difflib.SequenceMatcher(None, norm_q, norm_full_rev).ratio()
    ratio_title_only = difflib.SequenceMatcher(None, norm_q, norm_title).ratio()
    ratio = max(ratio_full, ratio_rev, ratio_title_only)
    score = (overlap_ratio * 0.6) + (ratio * 0.4)

    # 1. Target Title Matching (Anchor)
    title_matched = False
    if target_title:
        target_clean = _clean_title_core(target_title)
        cand_clean = _clean_title_core(title)
        target_tokens = set(target_clean.split())
        cand_tokens = set(cand_clean.split())
        if target_tokens:
            is_subset = target_tokens.issubset(cand_tokens)
            is_contained = target_clean in cand_clean
            title_sim = difflib.SequenceMatcher(None, target_clean, cand_clean).ratio()
            title_matched = is_subset or is_contained or (title_sim >= 0.55)
            if not title_matched:
                score -= 2.50
            elif target_clean == cand_clean:
                score += 0.60
            else:
                score += 0.35
    else:
        title_clean = _clean_title_core(title)
        q_clean = _clean_title_core(query)
        title_matched = (difflib.SequenceMatcher(None, title_clean, q_clean).ratio() >= 0.40) or (title_clean in q_clean) or (q_clean in title_clean)

    # 1b. Target Artist Matching (Controllo individual artist: evita falsi positivi su subword come "Way of the Future")
    if target_artist:
        t_artists = _extract_individual_artists(target_artist)
        c_artists = _extract_individual_artists(f"{artist}, {author}")
        exact_artist_match = any(
            t in c_artists or any(c == t or (len(t) > 3 and t in c.split()) for c in c_artists)
            for t in t_artists
        )
        if exact_artist_match:
            score += 0.60
        else:
            score -= 0.70

    # 2. Boost prioritario per tracce ufficiali discografiche (* - Topic o categoria song)
    if author.endswith(" - Topic") or " - topic" in author.lower() or " - topic" in artist.lower():
        score += 0.50
    elif is_song:
        score += 0.35

    # 2b. Boost / penalità basato su musicVideoType (ATV vs OMV/UGC)
    if music_video_type:
        mvt_upper = music_video_type.upper()
        if "ATV" in mvt_upper or mvt_upper == "MUSIC_VIDEO_TYPE_ATV":
            score += 1.00
        elif "OMV" in mvt_upper or "UGC" in mvt_upper or mvt_upper in ("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC"):
            score -= 1.50

    # 3. Penalità per parole chiave tipiche di video musicali / non-album
    VIDEO_KEYWORDS = {
        "official video", "music video", "official music video", "videoclip", "video clip", "visualizer",
        "video ufficiale", "clip ufficiale", "lyric video", "lyrics video"
    }
    title_lower = title.lower()
    t_title_lower = (target_title or "").lower()
    for vk in VIDEO_KEYWORDS:
        if vk in title_lower and vk not in t_title_lower:
            score -= 0.70
            break

    # 4. Penalità drastica per contenuti non originali (remix, cover, live, slowed, sped up, ecc.)
    SPURIOUS_KEYWORDS = {
        "remix", "cover", "live", "karaoke", "slowed", "reverb", "sped", "nightcore",
        "version", "edit", "acoustic", "instrumental", "reprise", "mashup", "bootleg",
        "tribute", "parody", "extended", "radio", "remaster", "remastered",
    }
    raw_tokens = set(re.findall(r'\b\w+\b', f"{title} {artist} {author}".lower()))
    query_spurious = set(re.findall(r'\b\w+\b', query.lower())).intersection(SPURIOUS_KEYWORDS)
    extra_spurious = (raw_tokens.intersection(SPURIOUS_KEYWORDS)) - query_spurious
    if extra_spurious:
        score -= 0.60

    # 5. Controllo di tolleranza durata sicuro (ordine rigoroso dei delta)
    if expected_duration and expected_duration > 0 and candidate_duration and candidate_duration > 0:
        diff = abs(candidate_duration - expected_duration)
        if diff <= 3:
            score += 0.50   # Tolleranza stretta: durata identica al master studio
        elif diff <= 8:
            score += 0.25   # Variazione minima (fade in/out di pochi secondi)
        elif diff > 25:     # Video clip estesi, interviste o live
            score -= 0.90
        elif diff > 10:     # Video musicali con intro/dialoghi lunghi
            score -= 0.50
    elif (expected_duration is None or expected_duration <= 0) and candidate_duration and candidate_duration > 0:
        # Se la durata attesa non è nota (es. da import CSV senza durata), penalizza snippet brevi (< 90s)
        title_l = title.lower()
        if candidate_duration < 90 and not any(k in title_l for k in ("intro", "outro", "skit", "interlude", "snippet")):
            score -= 0.80

    return score, title_matched


def _check_resolver_rate_limit(client_id: str, max_req_per_min: int = 25) -> bool:
    now = time.time()
    with _resolver_rate_limit_lock:
        timestamps = _resolver_rate_limit.get(client_id, [])
        timestamps = [t for t in timestamps if now - t < 60]
        if len(timestamps) >= max_req_per_min:
            return False
        timestamps.append(now)
        _resolver_rate_limit[client_id] = timestamps
        return True

async def _resolve_innertube_raw(
    query: str,
    expected_duration: Optional[int] = None,
    target_title: Optional[str] = None,
    target_artist: Optional[str] = None
) -> tuple[Optional[dict], str, int]:
    t0 = time.time()
    url = "https://music.youtube.com/youtubei/v1/search"
    headers = {
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        "Content-Type": "application/json"
    }

    q_to_send = f"{target_title} {target_artist}".strip() if (target_title and target_artist) else query

    async def _query_innertube(use_filter: bool):
        payload = {
            "context": {
                "client": {
                    "clientName": "WEB_REMIX",
                    "clientVersion": YTM_INNERTUBE_CLIENT_VERSION,
                    "hl": "en",
                    "gl": "US"
                }
            },
            "query": q_to_send
        }
        if use_filter:
            payload["params"] = "EgWKAQIIAWoMEA4QChADEAQQCRAF"

        client = await get_shared_http_client()
        resp = await client.post(url, json=payload, headers=headers, timeout=2.5)
        if resp.status_code != 200:
            return None, f"http_{resp.status_code}"
        return resp.json(), "ok"

    data = None
    last_reason = "request_error"
    # Attempt 1: with strict songs filter; Attempt 2: fallback without params if 0 candidates
    for attempt_filter in [True, False]:
        try:
            data, status = await _query_innertube(use_filter=attempt_filter)
            if not data:
                last_reason = status
                continue
        except asyncio.TimeoutError:
            duration_ms = int((time.time() - t0) * 1000)
            logging.info("InnerTube resolver timeout (2.5s): version=%s duration_ms=%d", YTM_INNERTUBE_CLIENT_VERSION, duration_ms)
            return None, "timeout", duration_ms
        except Exception as e:
            duration_ms = int((time.time() - t0) * 1000)
            logging.info("InnerTube resolver error: version=%s error=%s duration_ms=%d", YTM_INNERTUBE_CLIENT_VERSION, type(e).__name__, duration_ms)
            return None, "request_error", duration_ms

        candidates = []
        def find_items(d):
            if isinstance(d, dict):
                if "musicResponsiveListItemRenderer" in d:
                    candidates.append(d["musicResponsiveListItemRenderer"])
                for v in d.values():
                    find_items(v)
            elif isinstance(d, list):
                for it in d:
                    find_items(it)
        find_items(data.get("contents", {}))

        if not candidates:
            if attempt_filter:
                logging.info("InnerTube filter yielded 0 candidates, retrying without filter: query=%s", query)
                continue
            else:
                duration_ms = int((time.time() - t0) * 1000)
                logging.info("InnerTube resolver 0 results: version=%s duration_ms=%d", YTM_INNERTUBE_CLIENT_VERSION, duration_ms)
                return None, "no_candidates", duration_ms

        scored = []
        for item in candidates:
            vid = item.get("playlistItemData", {}).get("videoId")
            if not vid:
                overlay = item.get("overlay", {}).get("musicItemThumbnailOverlayRenderer", {})
                vid = overlay.get("content", {}).get("musicPlayButtonRenderer", {}).get("playNavigationEndpoint", {}).get("watchEndpoint", {}).get("videoId")
            if not vid or not VIDEO_ID_REGEX.match(vid):
                continue
            mvt = _extract_music_video_type(item)
            texts = []
            cand_dur = None
            author = ""
            for col in item.get("flexColumns", []):
                runs = col.get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", [])
                texts.append("".join(r.get("text", "") for r in runs))
                if cand_dur is None:
                    cand_dur = _extract_duration_from_runs(runs)
            for col in item.get("fixedColumns", []):
                runs = col.get("musicResponsiveListItemFixedColumnRenderer", {}).get("text", {}).get("runs", [])
                if cand_dur is None:
                    cand_dur = _extract_duration_from_runs(runs)
            title = texts[0] if len(texts) > 0 else ""
            meta = texts[1] if len(texts) > 1 else ""
            if cand_dur is None and meta:
                cand_dur = _parse_duration_seconds(meta)
            artist_runs = []
            flex_cols = item.get("flexColumns", [])
            col1_runs = flex_cols[1].get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", []) if len(flex_cols) > 1 else []
            for r in col1_runs:
                endpoint = r.get("navigationEndpoint", {}).get("browseEndpoint", {})
                page_type = endpoint.get("browseEndpointContextSupportedConfigs", {}).get("browseEndpointContextMusicConfig", {}).get("pageType")
                txt = r.get("text", "").strip()
                if not txt or txt in ("•", ",", "&"):
                    continue
                if page_type == "MUSIC_PAGE_TYPE_ARTIST":
                    artist_runs.append(txt)

            meta_parts = [p.strip() for p in meta.split("•")] if "•" in meta else [meta.strip()]
            first_meta_lower = meta_parts[0].lower() if meta_parts else ""

            is_song = (
                first_meta_lower in ("song", "brano") or
                first_meta_lower.startswith(("song", "brano")) or
                "song •" in meta.lower() or
                "brano •" in meta.lower() or
                "• song" in meta.lower() or
                "• brano" in meta.lower() or
                (mvt is not None and "atv" in mvt.lower())
            )

            if artist_runs:
                artist = ", ".join(artist_runs)
            elif meta_parts:
                if first_meta_lower in ("song", "brano", "video") or first_meta_lower.startswith(("song", "brano", "video")):
                    artist = meta_parts[1] if len(meta_parts) > 1 else meta_parts[0]
                else:
                    artist = meta_parts[0]
            else:
                artist = meta
            author = artist

            sc, title_matched = _score_innertube_candidate(
                query, title, artist, is_song,
                candidate_duration=cand_dur,
                expected_duration=expected_duration,
                author=author,
                music_video_type=mvt,
                target_title=target_title,
                target_artist=target_artist
            )
            scored.append((sc, vid, title, artist, is_song, cand_dur, title_matched))

        if not scored:
            if attempt_filter:
                logging.info("InnerTube filter scored 0 valid candidates, retrying without filter: query=%s", query)
                continue
            else:
                duration_ms = int((time.time() - t0) * 1000)
                logging.info("InnerTube resolver 0 results: version=%s duration_ms=%d", YTM_INNERTUBE_CLIENT_VERSION, duration_ms)
                return None, "no_candidates", duration_ms

        # We found scored items!
        scored.sort(key=lambda x: x[0], reverse=True)
        best = scored[0]
        duration_ms = int((time.time() - t0) * 1000)
        best_sc, best_vid, best_title, best_artist, best_is_song, best_dur, best_title_matched = best

        if best_sc < 0.40:
            if attempt_filter:
                logging.info("InnerTube candidate low score with filter (%.2f), retrying without filter", best_sc)
                continue

            # Fallback di sicurezza per brani underground / nicchia senza release ATV
            if best_title_matched and best_sc > -1.50:
                logging.info(
                    "InnerTube accepted niche/underground candidate: vid=%s title=%r score=%.2f dur=%s",
                    best_vid, best_title, best_sc, str(best_dur)
                )
                return {"video_id": best_vid, "title": best_title, "artist": best_artist, "score": best_sc, "duration": best_dur or 0}, "niche_fallback", duration_ms

            logging.info("InnerTube candidate low score (%.2f): version=%s duration_ms=%d", best_sc, YTM_INNERTUBE_CLIENT_VERSION, duration_ms)
            return None, f"low_score_{best_sc:.2f}", duration_ms

        logging.info(
            "InnerTube resolved: version=%s vid=%s category=%s dur=%s score=%.2f duration_ms=%d",
            YTM_INNERTUBE_CLIENT_VERSION, best_vid, "song" if best_is_song else "video", str(best_dur), best_sc, duration_ms
        )
        return {"video_id": best_vid, "title": best_title, "artist": best_artist, "score": best_sc, "duration": best_dur or 0}, "success", duration_ms

    duration_ms = int((time.time() - t0) * 1000)
    return None, last_reason, duration_ms

async def _run_single_flight(
    flight_key: str,
    query: str,
    expected_duration: Optional[int],
    fut: asyncio.Future,
    target_title: Optional[str] = None,
    target_artist: Optional[str] = None
):
    try:
        res, reason, duration_ms = await _resolve_innertube_raw(
            query,
            expected_duration=expected_duration,
            target_title=target_title,
            target_artist=target_artist
        )
        if not fut.done():
            fut.set_result((res, reason, duration_ms))
    except Exception as exc:
        if not fut.done():
            fut.set_result((None, f"exception_{type(exc).__name__}", 0))
    finally:
        async with _innertube_single_flight_lock:
            _innertube_single_flight.pop(flight_key, None)

async def resolve_query_with_single_flight(
    query: str,
    expected_duration: Optional[int] = None,
    target_title: Optional[str] = None,
    target_artist: Optional[str] = None
) -> tuple[Optional[dict], str, int]:
    norm_q = normalize_search_query(query)
    if not norm_q:
        return None, "empty_query", 0
        
    flight_key = _build_cache_query_key(query, expected_duration)
    if target_title:
        flight_key = f"{flight_key}##t_{normalize_search_query(target_title)}"
    loop = asyncio.get_event_loop()
    async with _innertube_single_flight_lock:
        if flight_key in _innertube_single_flight:
            fut = _innertube_single_flight[flight_key]
        else:
            fut = loop.create_future()
            _innertube_single_flight[flight_key] = fut
            asyncio.create_task(_run_single_flight(flight_key, query, expected_duration, fut, target_title, target_artist))
            
    return await asyncio.shield(fut)


async def _resolve_query_and_prewarm(
    entry: PrewarmEntry,
    q_val: str,
    norm_q: str,
    track_id: str,
    worker_query_items: list,
    expected_duration: Optional[int] = None,
    target_title: Optional[str] = None,
    target_artist: Optional[str] = None
):
    try:
        # 1. Wait for InnerTube resolver (200-250ms) to resolve exact video_id before worker dispatch
        res, reason, dur_ms = await resolve_query_with_single_flight(
            q_val,
            expected_duration=expected_duration,
            target_title=target_title,
            target_artist=target_artist
        )
        target_yt_id = None
        if res and res.get("video_id"):
            yt_id = res["video_id"]
            target_yt_id = yt_id
            entry.yt_id = yt_id
            entry.title = res.get("title")
            entry.artist = res.get("artist")
            entry.duration = res.get("duration", 0)
            now_ts = int(time.time())
            cache_key = _build_cache_query_key(q_val, expected_duration)
            try:
                with _open_cache_db() as conn:
                    conn.execute(
                        """
                        INSERT INTO query_video_map (query, video_id, title, artist, resolved_at, last_used_at, failure_count)
                        VALUES (?, ?, ?, ?, ?, ?, 0)
                        ON CONFLICT(query) DO UPDATE SET
                            video_id = excluded.video_id,
                            title = excluded.title,
                            artist = excluded.artist,
                            resolved_at = excluded.resolved_at,
                            last_used_at = excluded.last_used_at,
                            failure_count = 0
                        """,
                        (cache_key, yt_id, entry.title or "", entry.artist or "", now_ts, now_ts)
                    )
            except Exception as e:
                logging.debug("query_video_map async insert error: %s", e)

            # Signal that resolution is READY so waiting /api/audio requests proceed immediately
            if not entry.future.done():
                entry.future.set_result(True)
        else:
            logging.warning("Fast-Resolver did not return video_id: %s", reason)
            if not entry.future.done():
                entry.future.set_result(True)

        # 2. Dispatch to worker with direct yt_id (if worker configured)
        if SONORA_WORKER_URL:
            wq_items = list(worker_query_items)
            if target_yt_id and not any(k == "yt_id" for k, _ in wq_items):
                wq_items.append(("yt_id", target_yt_id))
            worker_headers = _sign_worker_request("GET", "/api/stream", wq_items)
            sorted_items = sorted(wq_items, key=lambda x: (x[0], x[1]))
            canonical_query = "&".join(f"{urllib.parse.quote(k, safe='')}={urllib.parse.quote(v, safe='')}" for k, v in sorted_items)
            target_url = f"{SONORA_WORKER_URL}/api/stream?{canonical_query}"

            await _execute_worker_prewarm(entry, target_url, worker_headers)
        else:
            entry.state = PrewarmState.READY
            if not entry.future.done():
                entry.future.set_result(True)
    except Exception as exc:
        entry.state = PrewarmState.FAILED
        entry.error = str(exc)
        if not entry.future.done():
            entry.future.set_result(False)



@app.get("/api/stream")
async def get_stream_url(request: Request):
    _enforce_rate_limit(request, _stream_rate_limiter, "stream", detail="Troppe richieste di stream. Rallenta.")
    raw_query = request.url.query
    query_items = _validate_audio_query_params(raw_query)
    query_dict = dict(query_items)
    track_id = query_dict.get("id")
    if not track_id:
        raise HTTPException(status_code=400, detail="Missing id parameter")

    # Fast-Resolver: check if query 'q' can be mapped to YouTube 11-char ID
    q_val = query_dict.get("q", "").strip()
    target_title = query_dict.get("title", "").strip() or None
    target_artist = query_dict.get("artist", "").strip() or None
    target_album = query_dict.get("album", "").strip() or None
    yt_id = query_dict.get("yt_id")
    dur_raw = query_dict.get("duration") or query_dict.get("dur")
    expected_duration = None
    if dur_raw:
        try:
            expected_duration = int(dur_raw)
            if expected_duration <= 0:
                expected_duration = None
        except Exception:
            expected_duration = None

    resolved_title = None
    resolved_artist = None
    resolved_duration = expected_duration or 0
    norm_q = normalize_search_query(q_val) if q_val else ""
    cache_query_key = _build_cache_query_key(q_val, expected_duration) if q_val else ""
    
    is_youtube_id = (
        len(track_id) == 11
        and " " not in track_id
        and not any(track_id.startswith(pfx) for pfx in ("dz_", "itunes_", "sp_", "td_", "file_", "test_", "fresh_", "burst_"))
        and all(c.isalnum() or c in "_-" for c in track_id)
    )
    if is_youtube_id:
        yt_id = track_id
    elif not yt_id and cache_query_key:
        now_ts = int(time.time())
        try:
            with _open_cache_db() as conn:
                # 1. Prova prima con la chiave arricchita da durata
                row = conn.execute(
                    "SELECT video_id, resolved_at, failure_count, title, artist FROM query_video_map WHERE query = ?",
                    (cache_query_key,)
                ).fetchone()
                # 2. Se non trovata e c'era durata, controlla con norm_q come fallback
                if not row and cache_query_key != norm_q:
                    row = conn.execute(
                        "SELECT video_id, resolved_at, failure_count, title, artist FROM query_video_map WHERE query = ?",
                        (norm_q,)
                    ).fetchone()
                if row:
                    c_vid, res_at, fail_cnt, c_title, c_artist = row
                    if (now_ts - res_at) < (30 * 86400) and fail_cnt < 3:
                        yt_id = c_vid
                        resolved_title = c_title
                        resolved_artist = c_artist
                        conn.execute(
                            "UPDATE query_video_map SET last_used_at = ? WHERE query = ?",
                            (now_ts, cache_query_key)
                        )
        except Exception as e:
            logging.debug("query_video_map lookup error: %s", e)

    if not yt_id and (q_val or target_title):
        try:
            res, reason, dur_ms = await asyncio.wait_for(
                resolve_query_with_single_flight(
                    q_val or f"{target_title} {target_artist or ''}".strip(),
                    expected_duration=expected_duration,
                    target_title=target_title,
                    target_artist=target_artist
                ),
                timeout=1.5
            )
            if res and res.get("video_id"):
                yt_id = res["video_id"]
                if not resolved_title:
                    resolved_title = res.get("title")
                if not resolved_artist:
                    resolved_artist = res.get("artist")
                if not resolved_duration and res.get("duration"):
                    resolved_duration = res.get("duration")
                try:
                    with _open_cache_db() as conn:
                        conn.execute(
                            """
                            INSERT INTO query_video_map (query, video_id, title, artist, resolved_at, last_used_at, failure_count)
                            VALUES (?, ?, ?, ?, ?, ?, 0)
                            ON CONFLICT(query) DO UPDATE SET
                                video_id = excluded.video_id,
                                title = excluded.title,
                                artist = excluded.artist,
                                resolved_at = excluded.resolved_at,
                                last_used_at = excluded.last_used_at,
                                failure_count = 0
                            """,
                            (cache_query_key or norm_q, yt_id, resolved_title, resolved_artist, int(time.time()), int(time.time()))
                        )
                except Exception as db_e:
                    logging.debug("Failed to cache query_video_map: %s", db_e)
        except Exception as e:
            logging.debug("Synchronous InnerTube resolution in get_stream_url: %s", e)

    now = int(time.time())
    expires_at = now + 300  # 300s (5 minuti) per protezione anti-replay a finestra ristretta
    user = _get_current_user(request)
    uid = user["id"] if user else "anonymous"
    kid = SONORA_STREAM_KEY_ID
    
    # Hash canonico dei parametri autorizzati (anti-tampering su q, duration, title, artist)
    canonical_params = _build_canonical_audio_params(
        artist=target_artist,
        dur=expected_duration,
        id=track_id,
        q=q_val,
        title=target_title
    )
    param_hash = hashlib.sha256(canonical_params.encode("utf-8")).hexdigest()[:16]
    sig_payload = f"/api/audio|{track_id}|{expires_at}|{uid}|{kid}|{param_hash}".encode("utf-8")
    sig = hmac.new(SONORA_STREAM_HMAC_SECRET.encode("utf-8"), sig_payload, hashlib.sha256).hexdigest()
    
    public_base = _request_public_base_url(request)
    q_param = f"&q={urllib.parse.quote(q_val)}" if q_val else ""
    dur_param = f"&duration={expected_duration}" if expected_duration else ""
    t_param = f"&title={urllib.parse.quote(target_title)}" if target_title else ""
    a_param = f"&artist={urllib.parse.quote(target_artist)}" if target_artist else ""
    yt_id_param = f"&yt_id={yt_id}" if yt_id else ""
    stream_url = f"{public_base}/api/audio?id={track_id}{q_param}{dur_param}{t_param}{a_param}{yt_id_param}&exp={expires_at}&uid={uid}&kid={kid}&sig={sig}"

    # Prepare worker query items
    worker_query_items = list(query_items)
    if yt_id and not any(k == "yt_id" for k, _ in worker_query_items):
        worker_query_items.append(("yt_id", yt_id))
    if expected_duration and not any(k in ("duration", "dur") for k, _ in worker_query_items):
        worker_query_items.append(("duration", str(expected_duration)))
    if target_title and not any(k == "title" for k, _ in worker_query_items):
        worker_query_items.append(("title", target_title))
    if target_artist and not any(k == "artist" for k, _ in worker_query_items):
        worker_query_items.append(("artist", target_artist))
    if target_album and not any(k == "album" for k, _ in worker_query_items):
        worker_query_items.append(("album", target_album))

    # Asynchronous Decoupling:
    # 1. Register & spawn monitored pre-warm task on the worker (immediate, non-blocking).
    async with _prewarm_lock:
        _cleanup_stale_prewarms()
        entry = _prewarm_registry.get(track_id)
        if not entry or entry.state in (PrewarmState.FAILED, PrewarmState.EXPIRED):
            entry = PrewarmEntry(track_id, yt_id=yt_id, title=resolved_title or target_title, artist=resolved_artist or target_artist, duration=resolved_duration)
            _prewarm_registry[track_id] = entry
            if yt_id and SONORA_WORKER_URL:
                worker_headers = _sign_worker_request("GET", "/api/stream", worker_query_items)
                sorted_items = sorted(worker_query_items, key=lambda x: (x[0], x[1]))
                canonical_query = "&".join(f"{urllib.parse.quote(k, safe='')}={urllib.parse.quote(v, safe='')}" for k, v in sorted_items)
                target_url = f"{SONORA_WORKER_URL}/api/stream?{canonical_query}"
                entry.task = asyncio.create_task(_execute_worker_prewarm(entry, target_url, worker_headers))
            elif q_val and SONORA_WORKER_URL:
                entry.task = asyncio.create_task(
                    _resolve_query_and_prewarm(
                        entry, q_val, norm_q, track_id, worker_query_items,
                        expected_duration=expected_duration,
                        target_title=target_title,
                        target_artist=target_artist
                    )
                )
            else:
                entry.state = PrewarmState.READY
                if not entry.future.done():
                    entry.future.set_result(True)

    # 2. Return HTTP 200 to client immediately (< 25ms p95 SLO when cached, ~180ms on fresh resolve).
    response = {
        "id": track_id,
        "videoId": yt_id,
        "yt_id": yt_id,
        "title": resolved_title or target_title or q_val or "Unknown",
        "artist": resolved_artist or target_artist or "Unknown",
        "duration": resolved_duration,
        "streamUrl": stream_url,
        "directStreamUrl": stream_url,
        "bitrate": 256,
        # Nessuna misura -> null (il client applica unity gain, non un pad costante).
        "loudness_lufs": None,
        "true_peak_dbtp": None,
        "sample_rate_hz": 44100,
        "bit_depth": 16,
        "channels": 2,
    }

    cached_stream = stream_cache.get(track_id)
    if cached_stream and isinstance(cached_stream, dict):
        c_resp = cached_stream.get("response")
        if isinstance(c_resp, dict):
            for k, v in c_resp.items():
                if v is not None and k not in ("id", "streamUrl", "directStreamUrl") and not k.startswith("_"):
                    response[k] = v

    try:
        with _open_cache_db() as conn:
            row = conn.execute(
                "SELECT loudness_lufs, true_peak_dbtp, lra FROM tracks WHERE id = ?",
                (track_id,),
            ).fetchone()
            if row:
                lufs, tp, lra = row
                if lufs is not None:
                    response["loudness_lufs"] = lufs
                if tp is not None:
                    response["true_peak_dbtp"] = tp
                if lra is not None:
                    response["lra"] = lra
    except Exception:
        pass
    return response


def _serve_local_audio_file(request: Request, file_path: str, codec: str, checksum: str, file_size: int):
    mime_map = {
        "opus": "audio/ogg; codecs=opus",
        "aac": "audio/mp4",
        "flac": "audio/flac",
    }
    media_type = mime_map.get(codec.lower(), "audio/ogg; codecs=opus")

    range_header = request.headers.get("Range")
    start = 0
    end = file_size - 1

    status_code = 200
    if range_header and range_header.startswith("bytes="):
        status_code = 206
        range_val = range_header[6:].strip()
        if "-" in range_val:
            s_str, e_str = range_val.split("-", 1)
            s_str = s_str.strip()
            e_str = e_str.strip()
            try:
                if not s_str:
                    # Suffix range bytes=-N (RFC 7233 §2.1): serve final N bytes of the representation
                    if e_str and e_str.isdigit():
                        suffix_len = int(e_str)
                        if suffix_len <= 0:
                            return Response(status_code=416, headers={"Content-Range": f"bytes */{file_size}"})
                        start = max(0, file_size - suffix_len)
                        end = file_size - 1
                    else:
                        return Response(status_code=416, headers={"Content-Range": f"bytes */{file_size}"})
                else:
                    if not s_str.isdigit():
                        return Response(status_code=416, headers={"Content-Range": f"bytes */{file_size}"})
                    start = int(s_str)
                    if e_str:
                        if not e_str.isdigit():
                            return Response(status_code=416, headers={"Content-Range": f"bytes */{file_size}"})
                        end = int(e_str)
                    else:
                        end = file_size - 1
            except (ValueError, TypeError):
                return Response(status_code=416, headers={"Content-Range": f"bytes */{file_size}"})
        else:
            return Response(status_code=416, headers={"Content-Range": f"bytes */{file_size}"})

        end = min(end, file_size - 1)
        if start > end or start >= file_size or start < 0:
            return Response(status_code=416, headers={"Content-Range": f"bytes */{file_size}"})

    content_length = end - start + 1

    headers = {
        "Accept-Ranges": "bytes",
        "Content-Length": str(content_length),
        "ETag": f'"{checksum}"',
        "Cache-Control": "public, max-age=31536000, immutable",
        "Content-Type": media_type,
    }
    if status_code == 206:
        headers["Content-Range"] = f"bytes {start}-{end}/{file_size}"
        headers["Vary"] = "Range"

    def file_chunk_generator():
        with open(file_path, "rb") as f:
            f.seek(start)
            remaining = content_length
            first_chunk_size = min(remaining, 64 * 1024)
            if first_chunk_size > 0:
                chunk = f.read(first_chunk_size)
                remaining -= len(chunk)
                yield chunk
            while remaining > 0:
                read_size = min(remaining, 256 * 1024)
                chunk = f.read(read_size)
                if not chunk:
                    break
                remaining -= len(chunk)
                yield chunk

    return StreamingResponse(
        file_chunk_generator(),
        status_code=status_code,
        media_type=media_type,
        headers=headers,
    )


@app.get("/api/audio")
async def proxy_audio(request: Request):
    raw_query = request.url.query
    query_items = _validate_audio_query_params(raw_query)
    query_dict = dict(query_items)
    track_id = query_dict.get("id")
    if not track_id:
        raise HTTPException(status_code=400, detail="Missing id parameter")
        
    if not TRACK_ID_REGEX.match(track_id):
        raise HTTPException(status_code=400, detail="Invalid track id format")

    quality = query_dict.get("quality", "high").strip().lower()
    codec = query_dict.get("codec", "aac").strip().lower()
    container = query_dict.get("container", "mp4").strip().lower()

    uid = _verify_client_audio_request(request, "/api/audio", query_dict)
    
    # Directive #1: CGNAT-safe rate limiting keying on /api/audio
    client_ip = _client_ip(request)
    audio_rate_key = f"audio:{client_ip}:{uid}:{track_id}"
    _enforce_rate_limit(
        request,
        _audio_proxy_limiter,
        "audio",
        custom_key=audio_rate_key,
        detail="Troppe richieste audio. Rallenta."
    )
    
    # 0. Local Transcoded Rendition Hit Check (Master Ladder from track_files)
    tier_requested = query_dict.get("tier")
    if tier_requested:
        row = None
        try:
            with _open_cache_db() as conn:
                row = conn.execute(
                    "SELECT file_key, size_bytes, checksum, codec FROM track_files WHERE track_id = ? AND tier = ?",
                    (track_id, tier_requested)
                ).fetchone()
        except Exception:
            pass

        if row:
            file_key, size_bytes, checksum, codec_name = row
            local_path = os.path.join(SONORA_STORAGE_DIR, file_key) if not os.path.isabs(file_key) else file_key
            if os.path.exists(local_path):
                file_size = os.path.getsize(local_path)
                mime = "audio/ogg; codecs=opus" if "opus" in (codec_name or "").lower() else "audio/mp4"
                base_hdrs = {
                    "Accept-Ranges": "bytes",
                    "ETag": f'"{checksum}"' if checksum else f'"{hashlib.sha256(str(file_size).encode()).hexdigest()}"',
                    "Cache-Control": "public, max-age=31536000, immutable",
                    "Content-Type": mime,
                }
                range_hdr = request.headers.get("Range")
                if not range_hdr:
                    with open(local_path, "rb") as lf:
                        full_content = lf.read()
                    base_hdrs["Content-Length"] = str(len(full_content))
                    return Response(content=full_content, status_code=200, media_type=mime, headers=base_hdrs)
                else:
                    m = re.match(r"bytes=(\d*)-(\d*)", range_hdr.strip())
                    if m:
                        start_s, end_s = m.group(1), m.group(2)
                        start = int(start_s) if start_s else 0
                        end = int(end_s) if end_s else file_size - 1
                        if start >= file_size:
                            return Response(status_code=416, headers={"Content-Range": f"bytes */{file_size}", "Accept-Ranges": "bytes"})
                        end = min(end, file_size - 1)
                        with open(local_path, "rb") as lf:
                            lf.seek(start)
                            range_content = lf.read(end - start + 1)
                        base_hdrs["Vary"] = "Range"
                        base_hdrs["Content-Range"] = f"bytes {start}-{end}/{file_size}"
                        base_hdrs["Content-Length"] = str(len(range_content))
                        return Response(content=range_content, status_code=206, media_type=mime, headers=base_hdrs)

    range_header = request.headers.get("Range")
    is_first_chunk = (range_header == f"bytes=0-{FIRST_CHUNK_SIZE_BYTES - 1}")
    is_open_range = (range_header is None or range_header == "bytes=0-")
    chunk_path = _get_chunk_filepath(track_id, quality, codec, container)
    meta_path = _get_chunk_meta_filepath(track_id, quality, codec, container)

    # 1. First-Chunk SSD Cache Hit Check (< 5ms response)
    if is_first_chunk and container == "mp4":
        is_fresh, total_size_val = _is_chunk_valid_and_fresh(chunk_path, meta_path)
        if is_fresh:
            try:
                os.utime(chunk_path, None)  # refresh atime for LRU
            except Exception:
                pass
            total_file_size_str = str(total_size_val) if total_size_val > 0 else "*"
            with open(chunk_path, "rb") as cf:
                chunk_bytes = cf.read()
            increment_internal_metric("cache_nvme_hits")
            return Response(
                content=chunk_bytes,
                status_code=206,
                media_type="audio/mp4",
                headers={
                    "Content-Range": f"bytes 0-{FIRST_CHUNK_SIZE_BYTES - 1}/{total_file_size_str}",
                    "Content-Length": str(FIRST_CHUNK_SIZE_BYTES),
                    "Accept-Ranges": "bytes",
                    "Vary": "Range",
                    "Cache-Control": "public, max-age=31536000, immutable",
                    "X-Cache": "HIT-ORACLE-SSD",
                }
            )

    # Retrieve internal yt_id mapping and observe prewarm state
    async with _prewarm_lock:
        entry = _prewarm_registry.get(track_id)

    yt_id = query_dict.get("yt_id")
    if entry and not yt_id:
        if entry.state == PrewarmState.RESOLVING:
            try:
                await asyncio.wait_for(asyncio.shield(entry.future), timeout=6.0)
            except (asyncio.TimeoutError, asyncio.CancelledError):
                logging.warning("Prewarm wait timeout/cancelled on track_id=%s, proceeding to stream directly", track_id)
        yt_id = entry.yt_id

    if not yt_id:
        is_youtube_id = (
            len(track_id) == 11
            and " " not in track_id
            and not any(track_id.startswith(pfx) for pfx in ("dz_", "itunes_", "sp_", "td_", "file_", "test_", "fresh_", "burst_"))
            and all(c.isalnum() or c in "_-" for c in track_id)
        )
        if is_youtube_id:
            yt_id = track_id
        else:
            q_val = query_dict.get("q", "").strip()
            if q_val:
                norm_q = normalize_search_query(q_val)
                try:
                    with _open_cache_db() as conn:
                        row = conn.execute("SELECT video_id FROM query_video_map WHERE query = ?", (norm_q,)).fetchone()
                        if row:
                            yt_id = row[0]
                except Exception:
                    pass

    worker_query_items = [(k, v) for k, v in query_items if k in ("id", "t", "tier", "quality", "v", "q")]
    if yt_id and not any(k == "yt_id" for k, _ in worker_query_items):
        worker_query_items.append(("yt_id", yt_id))

    if not SONORA_WORKER_URL:
        # Standalone cloud mode: residential worker decommissioned.
        if container == "mp4":
            is_fresh, total_size_val = _is_chunk_valid_and_fresh(chunk_path, meta_path)
            if is_fresh and os.path.exists(chunk_path):
                try:
                    os.utime(chunk_path, None)
                except Exception:
                    pass
                with open(chunk_path, "rb") as cf:
                    cached_bytes = cf.read()
                cached_len = len(cached_bytes)
                effective_total = total_size_val if total_size_val > 0 else cached_len

                # Parse RFC 7233 Range: bytes=start-end | bytes=start- | bytes=-suffix
                parsed_range = None
                if range_header:
                    m = re.match(r"bytes=(\d*)-(\d*)", range_header.strip())
                    if m:
                        start_s, end_s = m.group(1), m.group(2)
                        if start_s == "" and end_s != "":
                            suffix = int(end_s)
                            start = max(0, effective_total - suffix)
                            end = effective_total - 1
                        else:
                            start = int(start_s) if start_s else 0
                            end = int(end_s) if end_s else effective_total - 1
                        parsed_range = (start, end)

                base_headers = {
                    "Accept-Ranges": "bytes",
                    "Cache-Control": "public, max-age=31536000, immutable",
                    "X-Cache": "HIT-ORACLE-SSD",
                }

                # Nessun Range: intero chunk disponibile (200)
                if parsed_range is None:
                    base_headers["Content-Length"] = str(cached_len)
                    return Response(
                        content=cached_bytes,
                        status_code=200,
                        media_type="audio/mp4",
                        headers=base_headers,
                    )

                start, end = parsed_range
                # Offset oltre i byte disponibili in cloud (worker dismesso) -> 416 corretto
                if start >= cached_len:
                    return Response(
                        status_code=416,
                        media_type="audio/mp4",
                        headers={
                            "Content-Range": f"bytes */{effective_total}",
                            "Accept-Ranges": "bytes",
                        },
                    )
                slice_end = min(end, cached_len - 1)
                if slice_end < start:
                    slice_end = start
                body = cached_bytes[start:slice_end + 1]
                base_headers["Vary"] = "Range"
                base_headers["Content-Range"] = f"bytes {start}-{slice_end}/{effective_total}"
                base_headers["Content-Length"] = str(len(body))
                return Response(
                    content=body,
                    status_code=206,
                    media_type="audio/mp4",
                    headers=base_headers,
                )
        raise HTTPException(
            status_code=503,
            detail="Residential audio worker is offline. Ensure Raspberry Pi or local residential worker is running."
        )

    worker_headers = _sign_worker_request("GET", "/api/audio", worker_query_items)
    if range_header:
        worker_headers["Range"] = range_header
        
    sorted_items = sorted(worker_query_items, key=lambda x: (x[0], x[1]))
    canonical_query = "&".join(f"{urllib.parse.quote(k, safe='')}={urllib.parse.quote(v, safe='')}" for k, v in sorted_items)
    target_url = f"{SONORA_WORKER_URL}/api/audio?{canonical_query}"
    
    client = await get_shared_http_client()

    # 1b. Open-Range (bytes=0- or no Range) SSD Cache Hit Check (< 15ms TTFB hybrid stream)
    if is_open_range and container == "mp4":
        is_fresh, total_file_size = _is_chunk_valid_and_fresh(chunk_path, meta_path)
        if is_fresh and (total_file_size == 0 or total_file_size > FIRST_CHUNK_SIZE_BYTES):
            try:
                os.utime(chunk_path, None)  # refresh atime for LRU
            except Exception:
                pass

            with open(chunk_path, "rb") as cf:
                cached_first_chunk = cf.read()

            remainder_headers = dict(worker_headers)
            remainder_headers["Range"] = f"bytes={FIRST_CHUNK_SIZE_BYTES}-"

            # Prefetch the remainder in parallel with serving the cached chunk,
            # so that by the time the 256 KB cached bytes are consumed (~8s at
            # 256 kbps) the worker connection is already established and bytes
            # are buffered in the queue — eliminating the mid-playback stall
            # caused by the synchronous HTTP round-trip to the residential worker.
            _remainder_queue: asyncio.Queue = asyncio.Queue(maxsize=32)
            _remainder_error: list = []

            async def _prefetch_remainder():
                worker_resp = None
                try:
                    req = client.build_request("GET", target_url, headers=remainder_headers)
                    worker_resp = await client.send(req, stream=True)
                    if worker_resp.status_code in (200, 206):
                        async for w_chunk in worker_resp.aiter_bytes(chunk_size=64 * 1024):
                            await _remainder_queue.put(w_chunk)
                    else:
                        _remainder_error.append(worker_resp.status_code)
                        logging.warning("Worker remainder stream returned status %d for %s", worker_resp.status_code, track_id)
                except Exception as exc:
                    logging.warning("Prefetch remainder failed for %s: %s", track_id, exc)
                finally:
                    if worker_resp is not None:
                        await worker_resp.aclose()
                    await _remainder_queue.put(None)  # sentinel: stream complete

            _prefetch_task = asyncio.create_task(_prefetch_remainder())

            async def hybrid_audio_streamer():
                try:
                    # Yield cached 256 KB chunk immediately in 64 KB slices (< 15ms TTFB).
                    # While these bytes play (~8s at 256 kbps), the prefetch task
                    # establishes the worker connection and fills the queue.
                    for offset in range(0, len(cached_first_chunk), 64 * 1024):
                        yield cached_first_chunk[offset:offset + 64 * 1024]

                    # Drain the remainder queue — by now the prefetch has already
                    # connected and buffered several 64 KB chunks, so no gap.
                    while True:
                        chunk = await _remainder_queue.get()
                        if chunk is None:
                            break  # sentinel: prefetch done
                        yield chunk

                    if _remainder_error:
                        logging.warning("Hybrid stream remainder error for %s: status %s", track_id, _remainder_error[0])
                except (asyncio.CancelledError, GeneratorExit):
                    pass
                finally:
                    _prefetch_task.cancel()
                    try:
                        await _prefetch_task
                    except (asyncio.CancelledError, BaseException):
                        pass

            status_code = 206 if range_header else 200
            resp_headers = {
                "Accept-Ranges": "bytes",
                "Cache-Control": "public, max-age=31536000, immutable",
                "Content-Type": "audio/mp4",
                "X-Cache": "HIT-ORACLE-SSD-HYBRID",
            }
            if range_header:
                resp_headers["Vary"] = "Range"
                tot_str = str(total_file_size) if total_file_size > 0 else "*"
                end_pos = (total_file_size - 1) if total_file_size > 0 else (len(cached_first_chunk) - 1)
                resp_headers["Content-Range"] = f"bytes 0-{end_pos}/{tot_str}"
            if total_file_size > 0:
                resp_headers["Content-Length"] = str(total_file_size)

            return StreamingResponse(
                hybrid_audio_streamer(),
                status_code=status_code,
                media_type="audio/mp4",
                headers=resp_headers,
            )
    
    # 2. First-Chunk Miss with Single-Flight Concurrency Control
    if is_first_chunk and container == "mp4":
        chunk_lock = await _get_chunk_lock(f"{track_id}_{quality}_{codec}_{container}")
        async with chunk_lock:
            # Re-check if another in-flight request cached it
            is_fresh, total_size_val = _is_chunk_valid_and_fresh(chunk_path, meta_path)
            if is_fresh:
                total_file_size_str = str(total_size_val) if total_size_val > 0 else "*"
                with open(chunk_path, "rb") as cf:
                    chunk_bytes = cf.read()
                increment_internal_metric("cache_nvme_hits")
                return Response(
                    content=chunk_bytes,
                    status_code=206,
                    media_type="audio/mp4",
                    headers={
                        "Content-Range": f"bytes 0-{FIRST_CHUNK_SIZE_BYTES - 1}/{total_file_size_str}",
                        "Content-Length": str(FIRST_CHUNK_SIZE_BYTES),
                        "Accept-Ranges": "bytes",
                        "Vary": "Range",
                        "Cache-Control": "public, max-age=31536000, immutable",
                        "X-Cache": "HIT-ORACLE-SSD",
                    }
                )

            try:
                worker_req = client.build_request("GET", target_url, headers=worker_headers)
                worker_resp = await client.send(worker_req, stream=True)
            except Exception as exc:
                logging.error(f"Error forwarding audio to worker: {exc}")
                raise HTTPException(status_code=502, detail="Residential worker unreachable")

            status_code = worker_resp.status_code
            if status_code >= 400 and status_code != 416:
                if yt_id:
                    try:
                        with _open_cache_db() as conn:
                            conn.execute("DELETE FROM query_video_map WHERE video_id = ?", (yt_id,))
                    except Exception:
                        pass
                body = await worker_resp.aread()
                return Response(content=body, status_code=status_code, media_type=worker_resp.headers.get("content-type", "application/json"))

            body = await worker_resp.aread()
            total_size_val = 0
            cr_val = worker_resp.headers.get("Content-Range", "")
            if "/" in cr_val:
                tot_str = cr_val.split("/")[-1].strip()
                if tot_str.isdigit():
                    total_size_val = int(tot_str)
            if total_size_val == 0 and worker_resp.headers.get("Content-Length"):
                cl_str = worker_resp.headers["Content-Length"].strip()
                if cl_str.isdigit() and int(cl_str) > FIRST_CHUNK_SIZE_BYTES:
                    total_size_val = int(cl_str)

            if len(body) == FIRST_CHUNK_SIZE_BYTES:
                _save_chunk_atomically(track_id, quality, codec, container, body, total_size_val)

            resp_headers = {
                "Accept-Ranges": "bytes",
                "Cache-Control": "public, max-age=31536000, immutable",
                "Content-Length": str(len(body)),
                "Content-Type": "audio/mp4",
                "X-Cache": "MISS-ORACLE-SSD",
            }
            if cr_val:
                resp_headers["Content-Range"] = cr_val
            return Response(content=body, status_code=206 if cr_val else status_code, headers=resp_headers)

    # 3. Standard Progressive Audio Stream
    try:
        worker_req = client.build_request("GET", target_url, headers=worker_headers)
        worker_resp = await client.send(worker_req, stream=True)
    except Exception as exc:
        logging.error(f"Error forwarding audio to worker: {exc}")
        raise HTTPException(status_code=502, detail="Residential worker unreachable")
        
    status_code = worker_resp.status_code
    if status_code >= 400 and status_code != 416:
        if yt_id:
            try:
                with _open_cache_db() as conn:
                    conn.execute("DELETE FROM query_video_map WHERE video_id = ?", (yt_id,))
            except Exception:
                pass
        body = await worker_resp.aread()
        return Response(content=body, status_code=status_code, media_type=worker_resp.headers.get("content-type", "application/json"))
        
    resp_headers = {
        "Accept-Ranges": "bytes",
        "Cache-Control": "public, max-age=31536000, immutable",
    }
    for h in ("Content-Length", "Content-Range", "ETag"):
        val = worker_resp.headers.get(h)
        if val:
            resp_headers[h] = val
            
    resp_headers["Content-Type"] = "audio/mp4"
    if range_header or status_code == 206:
        resp_headers["Vary"] = "Range"
    
    if "Content-Range" in resp_headers and status_code == 200:
        status_code = 206
        
    total_size_parsed = 0
    cr_header = resp_headers.get("Content-Range", "")
    if "/" in cr_header:
        tot_part = cr_header.split("/")[-1].strip()
        if tot_part.isdigit():
            total_size_parsed = int(tot_part)
    if total_size_parsed == 0 and resp_headers.get("Content-Length"):
        cl_str = resp_headers["Content-Length"].strip()
        if cl_str.isdigit() and int(cl_str) > FIRST_CHUNK_SIZE_BYTES:
            total_size_parsed = int(cl_str)

    increment_internal_metric("cache_nvme_misses")

    async def audio_streamer():
        captured = bytearray()
        saved_chunk = False
        try:
            # Low TTFB initial and continuous 64 KB streaming to ExoPlayer decoder
            async for chunk in worker_resp.aiter_bytes(chunk_size=64 * 1024):
                increment_internal_metric("chunks_served_64k")
                yield chunk
                if not saved_chunk and container == "mp4" and (range_header is None or range_header == "bytes=0-"):
                    captured.extend(chunk)
                    if len(captured) >= FIRST_CHUNK_SIZE_BYTES:
                        saved_chunk = True
                        chunk_to_save = bytes(captured[:FIRST_CHUNK_SIZE_BYTES])
                        asyncio.create_task(
                            asyncio.to_thread(
                                _save_chunk_atomically,
                                track_id, quality, codec, container, chunk_to_save, total_size_parsed
                            )
                        )
        except (asyncio.CancelledError, GeneratorExit):
            pass
        finally:
            await worker_resp.aclose()
            
    return StreamingResponse(
        audio_streamer(),
        status_code=status_code,
        media_type="audio/mp4",
        headers=resp_headers
    )



class PlayerEventItem(BaseModel):
    event_type: str = Field(..., max_length=32)
    track_id: str = Field(..., max_length=128)
    tier: str | None = Field(None, max_length=32)
    position_ms: int = 0
    ms_played: int = 0
    reason: str | None = Field(None, max_length=64)
    client_ts: float = 0.0


class PlayerBatchEventsRequest(BaseModel):
    events: list[PlayerEventItem] = []


@app.post("/api/me/player/events")
def record_player_batch_events(req: PlayerBatchEventsRequest, request: Request):
    """
    Riceve batch di eventi di riproduzione (play, pause, skip, complete) con limite a 100 eventi per richiesta.
    """
    user = _get_current_user(request)
    user_id = user["id"] if user else request.headers.get("X-Device-ID", "anonymous")

    if not req.events:
        return {"success": True, "count": 0}

    events_to_process = req.events[:100]
    now = time.time()
    inserted = 0

    with _open_cache_db() as conn:
        for event in events_to_process:
            conn.execute(
                """
                INSERT INTO plays (
                    user_id, track_id, tier, event_type, position_ms, ms_played, reason, client_ts, played_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    user_id,
                    event.track_id.strip()[:128],
                    (event.tier or "")[:32],
                    event.event_type.strip().lower()[:32],
                    max(0, event.position_ms),
                    max(0, event.ms_played),
                    (event.reason or "")[:64],
                    event.client_ts or now,
                    now,
                )
            )
            inserted += 1

    return {"success": True, "count": inserted}


@app.get("/api/tracks/{id}")
def get_track_metadata(id: str, request: Request):
    """
    Blueprint §4.1: Restituisce i metadati consolidati della traccia e la lista delle renditions fisiche disponibili.
    """
    client_key = _client_ip(request)
    if not _standard_rate_limiter.allow(f"ip:{client_key}"):
        raise HTTPException(status_code=429, detail="Troppe richieste. Rallenta.")

    with _open_cache_db() as conn:
        track_row = conn.execute(
            """
            SELECT id, title, artist, album, duration_ms, loudness_lufs, true_peak_dbtp, lra, available, created_at, updated_at
            FROM tracks WHERE id = ?
            """,
            (id,)
        ).fetchone()

        files_rows = conn.execute(
            """
            SELECT tier, codec, bitrate_kbps, sample_rate, bit_depth, file_key, size_bytes, checksum
            FROM track_files WHERE track_id = ? ORDER BY bitrate_kbps ASC
            """,
            (id,)
        ).fetchall()

    if not track_row and not files_rows:
        raise HTTPException(status_code=404, detail="Traccia non trovata")

    renditions = [
        {
            "tier": row[0],
            "codec": row[1],
            "bitrate_kbps": row[2],
            "sample_rate": row[3],
            "bit_depth": row[4],
            "file_key": row[5],
            "size_bytes": row[6],
            "checksum": row[7],
        }
        for row in files_rows
    ]

    if track_row:
        return {
            "success": True,
            "track": {
                "id": track_row[0],
                "title": track_row[1],
                "artist": track_row[2] or "",
                "album": track_row[3] or "",
                "duration_ms": track_row[4] or 0,
                "loudness_lufs": track_row[5],
                "true_peak_dbtp": track_row[6],
                "lra": track_row[7],
                "available": bool(track_row[8]),
                "renditions": renditions,
            }
        }
    else:
        return {
            "success": True,
            "track": {
                "id": id,
                "title": id,
                "renditions": renditions,
            }
        }


@app.post("/api/upload")
async def upload_master_audio(
    background_tasks: BackgroundTasks,
    request: Request,
    file: UploadFile = File(...),
    track_id: str | None = Form(None),
    title: str | None = Form(None),
    artist: str | None = Form(None),
    album: str | None = Form(None),
):
    """
    Blueprint §2.6 & §4.1: Ingestione master audio (FLAC/WAV/MP3), memorizzazione immutabile e accodamento job di transcodifica asincrona.
    """
    client_key = _client_ip(request)
    if not _standard_rate_limiter.allow(f"ip:{client_key}"):
        raise HTTPException(status_code=429, detail="Troppe richieste di upload. Riprova più tardi.")

    tid = (track_id or "").strip()
    if not tid:
        tid = f"track_{uuid.uuid4().hex[:12]}"

    filename = file.filename or "master.flac"
    _, ext = os.path.splitext(filename)
    if not ext:
        ext = ".flac"

    master_rel_key = f"masters/{tid}/master{ext}"
    master_full_path = os.path.join(SONORA_STORAGE_DIR, master_rel_key)
    os.makedirs(os.path.dirname(master_full_path), exist_ok=True)

    with open(master_full_path, "wb") as buffer:
        while chunk := await file.read(65536):
            buffer.write(chunk)

    now = time.time()
    track_title = (title or "").strip() or os.path.splitext(filename)[0]

    with _open_cache_db() as conn:
        conn.execute(
            """
            INSERT INTO tracks (id, title, artist, album, available, created_at, updated_at)
            VALUES (?, ?, ?, ?, 1, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                title = excluded.title,
                artist = coalesce(excluded.artist, tracks.artist),
                album = coalesce(excluded.album, tracks.album),
                updated_at = excluded.updated_at
            """,
            (tid, track_title, (artist or "").strip() or None, (album or "").strip() or None, now, now)
        )
        cursor = conn.execute(
            """
            INSERT INTO transcode_jobs (track_id, source_key, status, created_at)
            VALUES (?, ?, 'queued', ?)
            """,
            (tid, master_rel_key, now)
        )
        job_id = cursor.lastrowid

    # Avvia transcodifica in background
    background_tasks.add_task(
        transcoder.process_transcode_jobs,
        CACHE_DB_PATH,
        SONORA_STORAGE_DIR,
        "ffmpeg",
        1
    )

    return {
        "success": True,
        "track_id": tid,
        "job_id": job_id,
        "title": track_title,
        "status": "queued",
        "message": "Master caricato con successo. Transcodifica asincrona avviata."
    }


class PrefetchItem(BaseModel):
    id: str = ""
    q: str = ""
    duration: Optional[int] = None
    title: Optional[str] = None
    artist: Optional[str] = None
    album: Optional[str] = None

class PrefetchRequest(BaseModel):
    items: list[PrefetchItem] = []

_prefetch_semaphore = threading.Semaphore(3)
_prefetch_metrics: Dict[str, int] = {
    "started": 0,
    "hits": 0,
    "expired": 0,
    "cold_starts": 0,
}
_metrics_lock = threading.Lock()

async def _prefetch_single_item(item: PrefetchItem, client: httpx.AsyncClient):
    tid = item.id.strip()
    query = item.q.strip()
    expected_dur = item.duration if (item.duration and item.duration > 0) else None
    t_title = (item.title or "").strip() or None
    t_artist = (item.artist or "").strip() or None
    t_album = (item.album or "").strip() or None
    if not tid:
        return
    yt_id = None
    if len(tid) == 11 and not any(tid.startswith(pfx) for pfx in ("dz_", "itunes_", "sp_", "td_", "file_")) and all(c.isalnum() or c in "_-" for c in tid):
        yt_id = tid
    elif query:
        norm_q = normalize_search_query(query)
        cache_key = _build_cache_query_key(query, expected_dur)
        now_ts = int(time.time())
        try:
            with _open_cache_db() as conn:
                row = conn.execute(
                    "SELECT video_id, resolved_at, failure_count FROM query_video_map WHERE query = ?",
                    (cache_key,)
                ).fetchone()
                if not row and cache_key != norm_q:
                    row = conn.execute(
                        "SELECT video_id, resolved_at, failure_count FROM query_video_map WHERE query = ?",
                        (norm_q,)
                    ).fetchone()
                if row and (now_ts - row[1]) < (30 * 86400) and row[2] < 3:
                    yt_id = row[0]
        except Exception:
            pass
        if not yt_id:
            res, reason, _ = await resolve_query_with_single_flight(
                query,
                expected_duration=expected_dur,
                target_title=t_title,
                target_artist=t_artist
            )
            if res and res.get("video_id"):
                yt_id = res["video_id"]
                try:
                    with _open_cache_db() as conn:
                        conn.execute(
                            """
                            INSERT INTO query_video_map (query, video_id, title, artist, resolved_at, last_used_at, failure_count)
                            VALUES (?, ?, ?, ?, ?, ?, 0)
                            ON CONFLICT(query) DO UPDATE SET
                                video_id = excluded.video_id,
                                resolved_at = excluded.resolved_at,
                                last_used_at = excluded.last_used_at
                            """,
                            (cache_key, yt_id, res.get("title", ""), res.get("artist", ""), now_ts, now_ts)
                        )
                except Exception:
                    pass
    if not SONORA_WORKER_URL:
        return
    try:
        query_tuples = [("id", tid)]
        if query:
            query_tuples.append(("q", query))
        if expected_dur:
            query_tuples.append(("duration", str(expected_dur)))
        if yt_id:
            query_tuples.append(("yt_id", yt_id))
        if t_title:
            query_tuples.append(("title", t_title))
        if t_artist:
            query_tuples.append(("artist", t_artist))
        if t_album:
            query_tuples.append(("album", t_album))
        worker_headers = _sign_worker_request("POST", "/api/stream/prefetch", query_tuples)
        sorted_items = sorted(query_tuples, key=lambda x: (x[0], x[1]))
        canonical_query = "&".join(f"{urllib.parse.quote(k, safe='')}={urllib.parse.quote(v, safe='')}" for k, v in sorted_items)
        target_url = f"{SONORA_WORKER_URL}/api/stream/prefetch?{canonical_query}"
        await client.post(target_url, headers=worker_headers, timeout=5.0)
    except Exception as e:
        logging.debug("Prefetch forward error for %s: %s", tid, e)

@app.post("/api/stream/prefetch")
async def prefetch_stream_urls(req: PrefetchRequest, background_tasks: BackgroundTasks):
    items = req.items[:6]
    if items:
        with _metrics_lock:
            _prefetch_metrics["started"] += len(items)
        async def _run_waterfall_batch():
            client = await get_shared_http_client()
            for i in range(0, len(items), 2):
                pair = items[i:i+2]
                await asyncio.gather(*[_prefetch_single_item(item, client) for item in pair], return_exceptions=True)
                if i + 2 < len(items):
                    await asyncio.sleep(0.35)  # 350ms waterfall delay between pairs
        asyncio.create_task(_run_waterfall_batch())
    return {"status": "OK", "enqueued": len(items)}

@app.get("/api/stream/metrics")
def get_stream_metrics():
    with _metrics_lock:
        return dict(_prefetch_metrics)



_shared_ydl_instance = None
_shared_ydl_lock = threading.Lock()

def _get_shared_ydl():
    global _shared_ydl_instance
    if _shared_ydl_instance is None:
        with _shared_ydl_lock:
            if _shared_ydl_instance is None:
                has_cookies = bool(YTDLP_COOKIES_FILE and os.path.isfile(YTDLP_COOKIES_FILE))
                if has_cookies:
                    clients = ['web_embedded', 'tv', 'web']
                elif YTDLP_PLAYER_CLIENT:
                    clients = [c.strip() for c in YTDLP_PLAYER_CLIENT.split(',') if c.strip()]
                else:
                    clients = ['android', 'ios', 'web']

                ydl_opts = {
                    'format': 'bestaudio[ext=m4a]/bestaudio/best[height<=360][ext=mp4]/best[height<=360]/best',
                    'quiet': True,
                    'no_warnings': True,
                    'skip_download': True,
                    'extract_flat': False,
                    'noplaylist': True,
                    'socket_timeout': 10,
                    'source_address': '0.0.0.0',
                    'ignoreerrors': True,
                    'geo_bypass': True,
                    'extractor_args': {
                        'youtube': {
                            'player_client': clients,
                        },
                    },
                }
                if has_cookies:
                    ydl_opts['cookiefile'] = YTDLP_COOKIES_FILE
                if SONORA_AUDIO_PROXY:
                    ydl_opts['proxy'] = SONORA_AUDIO_PROXY
                _shared_ydl_instance = yt_dlp.YoutubeDL(ydl_opts)
    return _shared_ydl_instance


QUERY_VIDEO_MAP_TTL_SECONDS = 30 * 24 * 60 * 60  # 30 giorni

def _extract_stream_url(id: str, q: str | None = None):
    try:
        # Se id è un video ID YouTube di 11 caratteri usa l'URL diretto, altrimenti fa una ricerca su YouTube
        normalized_query = (q or "").strip()[:500]
        is_video_id = (
            len(id) == 11
            and " " not in id
            and not any(id.startswith(pfx) for pfx in ("dz_", "itunes_", "sp_", "td_", "file_", "test_", "fresh_", "burst_"))
            and all(char.isalnum() or char in "_-" for char in id)
        )
        ydl = _get_shared_ydl()
        info = None

        # 1. Tentativo ultra-rapido prioritario su video ID diretto se presente (zero latenza di ricerca)
        if is_video_id:
            try:
                info = _first_playable_entry(ydl.extract_info(f"https://www.youtube.com/watch?v={id}", download=False))
            except Exception as direct_err:
                logging.debug("Direct stream extraction failed for %s, falling back to search ladder: %s", id, direct_err)
                info = None

        # 2. Se non e un video ID o il video ID diretto e fallito/age-restricted, avvia la ladder di ricerca multi-candidato
        if not info or not info.get("url"):
            targets = []
            if normalized_query:
                cached_vid = _persistent_cache_get("query_video_map", normalized_query)
                if cached_vid and f"https://www.youtube.com/watch?v={cached_vid}" not in targets:
                    targets.append(f"https://www.youtube.com/watch?v={cached_vid}")
                try:
                    catalogue_tracks = search(normalized_query).get("tracks", [])
                    for track in catalogue_tracks[:5]:
                        vid = track.get("id")
                        if vid and len(vid) == 11 and f"https://www.youtube.com/watch?v={vid}" not in targets:
                            targets.append(f"https://www.youtube.com/watch?v={vid}")
                except Exception as catalogue_error:
                    logging.warning("Fast catalogue resolution failed for %s: %s", id, catalogue_error)

            search_text = normalized_query or (id if not is_video_id else "")
            if search_text:
                targets.extend([
                    f"ytsearch3:{search_text} official audio",
                    f"ytsearch3:{search_text} audio",
                    f"ytsearch3:{search_text} topic",
                    f"ytsearch3:{search_text}",
                ])

            for target in targets:
                try:
                    info = _first_playable_entry(ydl.extract_info(target, download=False))
                except Exception as candidate_error:
                    logging.debug("Stream candidate failed for %s (%s): %s", id, target, candidate_error)
                if info and info.get("url"):
                    break
        stream_url = info.get('url') if info else None
        if not stream_url:
            raise Exception("Nessuna sorgente audio completa disponibile dopo i tentativi alternativi")

        if normalized_query and info and info.get("id"):
            _persistent_cache_put(
                "query_video_map",
                normalized_query,
                info.get("id"),
                QUERY_VIDEO_MAP_TTL_SECONDS,
            )

        res = {
            "id": id,
            "streamUrl": stream_url,
            "title": info.get('title'),
            "artist": info.get('uploader'),
            "_httpHeaders": _sanitize_upstream_headers(info.get('http_headers')),
            "_extractedAt": time.time(),
        }
        stream_cache[id] = {"response": res, "ts": time.time()}
        _persistent_cache_put(
            STREAM_CACHE_NAMESPACE,
            id,
            res,
            STREAM_SOURCE_TTL_SECONDS,
        )
        return res
    except Exception as e:
        logging.error(f"Stream extraction error for {id} ({q}): {e}")
        raise HTTPException(status_code=500, detail=str(e))


LYRICS_CACHE_TTL_SECONDS = 7 * 24 * 60 * 60
LRCLIB_BASE_URL = "https://lrclib.net/api"


def _normalize_lyrics_match(value):
    return re.sub(r"[^a-z0-9]+", " ", (value or "").casefold()).strip()


def _parse_lrc(raw_text):
    lines = []
    timestamp_pattern = re.compile(r"\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]")
    for raw_line in (raw_text or "").splitlines():
        text = timestamp_pattern.sub("", raw_line).strip()
        if not text:
            continue
        for minutes, seconds, fraction in timestamp_pattern.findall(raw_line):
            fraction_ms = int((fraction or "0").ljust(3, "0")[:3])
            timestamp_ms = (int(minutes) * 60 + int(seconds)) * 1000 + fraction_ms
            lines.append({
                "timestampSeconds": timestamp_ms // 1000,
                "timestampMs": timestamp_ms,
                "text": text,
            })
    return sorted(lines, key=lambda line: line["timestampMs"])


def _plain_lyrics_lines(raw_text):
    return [
        {"timestampSeconds": 0, "timestampMs": 0, "text": line.strip()}
        for line in (raw_text or "").splitlines()
        if line.strip()
    ]


def _lrclib_request(path, params):
    query = urlencode({key: value for key, value in params.items() if value not in (None, "")})
    request = UrlRequest(
        f"{LRCLIB_BASE_URL}{path}?{query}",
        headers={
            "User-Agent": os.environ.get(
                "SONORA_LYRICS_USER_AGENT",
                "Sonora/1.1.0 (private music player)",
            ),
            "Accept": "application/json",
        },
    )
    try:
        with urlopen(request, timeout=10) as response:
            return json.loads(response.read().decode("utf-8"))
    except HTTPError as error:
        if error.code == 404:
            return None
        raise


def _clean_track_title_for_lyrics(title: str) -> str:
    cleaned = re.sub(r"(?i)\s*[\(\[\{]?(?:official\s*(?:audio|video|music\s*video|lyric\s*video|visualizer|clip)|audio\s*ufficiale|video\s*ufficiale|testo|lyrics?|visualizer|hd|4k|hq|remastered|feat\.?.*?)[\)\]\}]?", "", title or "")
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return cleaned if cleaned else (title or "")


def _clean_artist_for_lyrics(artist: str) -> str:
    cleaned = re.sub(r"(?i)\s*-\s*topic", "", artist or "").strip()
    return cleaned if cleaned else (artist or "")


def _best_lrclib_result(title, artist, album, duration):
    clean_title = _clean_track_title_for_lyrics(title)
    clean_artist = _clean_artist_for_lyrics(artist)

    # 1. Try exact get with cleaned title and artist
    if clean_title and clean_artist and duration > 0:
        if album:
            exact = _lrclib_request("/get", {
                "track_name": clean_title,
                "artist_name": clean_artist,
                "album_name": album,
                "duration": duration,
            })
            if exact and exact.get("syncedLyrics"):
                return exact

        exact_no_album = _lrclib_request("/get", {
            "track_name": clean_title,
            "artist_name": clean_artist,
            "duration": duration,
        })
        if exact_no_album and exact_no_album.get("syncedLyrics"):
            return exact_no_album

    # 2. Search candidates with cleaned query
    query_title = clean_title or title
    query_artist = clean_artist or artist
    if not query_title:
        return None

    candidates = _lrclib_request("/search", {
        "track_name": query_title,
        "artist_name": query_artist,
    }) or []

    if not candidates and title != query_title:
        candidates = _lrclib_request("/search", {
            "track_name": title,
            "artist_name": query_artist,
        }) or []

    normalized_title = _normalize_lyrics_match(query_title)
    normalized_artist = _normalize_lyrics_match(query_artist)

    def score(candidate):
        points = 0
        cand_title = _normalize_lyrics_match(candidate.get("trackName"))
        if cand_title == normalized_title:
            points += 100
        elif cand_title in normalized_title or normalized_title in cand_title:
            points += 60

        cand_artist = _normalize_lyrics_match(candidate.get("artistName"))
        if normalized_artist and cand_artist == normalized_artist:
            points += 50
        elif normalized_artist and (cand_artist in normalized_artist or normalized_artist in cand_artist):
            points += 30

        if album and _normalize_lyrics_match(candidate.get("albumName")) == _normalize_lyrics_match(album):
            points += 20
        candidate_duration = int(candidate.get("duration") or 0)
        if duration > 0 and candidate_duration > 0:
            diff = abs(candidate_duration - duration)
            if diff <= 2:
                points += 40
            elif diff <= 5:
                points += 25
            elif diff <= 10:
                points += 10

        if candidate.get("syncedLyrics"):
            points += 50
        return points

    return max(candidates, key=score, default=None)


@app.get("/api/lyrics")
def get_lyrics(
    id: str = "",
    title: str = "",
    artist: str = "",
    album: str = "",
    duration: int = 0,
):
    cache_signature = "|".join((id, title, artist, album, str(duration)))
    cache_key = hashlib.sha256(cache_signature.encode("utf-8")).hexdigest()
    cached = _persistent_cache_get("lyrics_v2", cache_key)
    if cached is not None:
        return cached

    try:
        lrclib_result = _best_lrclib_result(title, artist, album, duration)
        if lrclib_result:
            synced_lines = _parse_lrc(lrclib_result.get("syncedLyrics"))
            plain_lines = _plain_lyrics_lines(lrclib_result.get("plainLyrics"))
            response = {
                "lyrics": synced_lines or plain_lines,
                "synced": bool(synced_lines),
                "instrumental": bool(lrclib_result.get("instrumental")),
            }
            _persistent_cache_put("lyrics_v2", cache_key, response, LYRICS_CACHE_TTL_SECONDS)
            return response
    except Exception as error:
        logging.warning("LRCLIB lookup failed for %s - %s: %s", artist, title, error)

    if id:
        try:
            watch_playlist = ytmusic.get_watch_playlist(videoId=id)
            lyrics_id = watch_playlist.get("lyrics")
            if not lyrics_id:
                response = {"lyrics": [], "synced": False, "instrumental": False}
                _persistent_cache_put("lyrics_v2", cache_key, response, ALBUM_TTL_SECONDS)
                return response

            lyrics_data = ytmusic.get_lyrics(lyrics_id)
            raw_text = lyrics_data.get("lyrics", "")
            response = {
                "lyrics": _plain_lyrics_lines(raw_text),
                "synced": False,
                "instrumental": False,
            }
            _persistent_cache_put("lyrics_v2", cache_key, response, LYRICS_CACHE_TTL_SECONDS)
            return response
        except Exception as error:
            logging.warning("YouTube Music lyrics lookup failed for %s: %s", id, error)
            return {"lyrics": [], "synced": False, "instrumental": False}

    return {"lyrics": [], "synced": False, "instrumental": False}


@app.get("/api/deezer/{path:path}")
async def proxy_deezer(path: str, request: Request):
    _enforce_rate_limit(request, _deezer_rate_limiter, "deezer", detail="Troppe richieste Deezer. Rallenta.")
    query_params = str(request.query_params)
    cache_key = f"deezer:{path}:{query_params}" if query_params else f"deezer:{path}"

    cached = _persistent_cache_get("deezer_cache", cache_key)
    if cached is not None:
        return JSONResponse(content=cached, headers={"X-Cache": "HIT"})

    target_url = f"https://api.deezer.com/{path}"
    if query_params:
        target_url += f"?{query_params}"

    headers = {
        "User-Agent": "SonoraApp/2.0 (compatible; DeezerWebClient)",
        "Accept": "application/json",
    }

    async with httpx.AsyncClient(timeout=8.0) as client:
        try:
            res = await client.get(target_url, headers=headers)
            if res.status_code == 200:
                data = res.json()
                if isinstance(data, dict) and "error" not in data:
                    _persistent_cache_put("deezer_cache", cache_key, data, 86400)
                return JSONResponse(content=data, headers={"X-Cache": "MISS"})
            raise HTTPException(status_code=res.status_code, detail="Errore upstream Deezer")
        except httpx.RequestError as exc:
            logging.warning("Errore connessione Deezer proxy %s: %s", target_url, exc)
            raise HTTPException(status_code=502, detail="Impossibile connettersi a Deezer")

@app.get("/api/search_albums")
def search_albums(q: str):
    query_key = f"album_{q.lower().strip()}"
    cached = search_cache.get(query_key)
    if cached and cached["expires_at"] > time.time():
        return cached["response"]
    persisted = _persistent_cache_get("album_search", query_key)
    if persisted is not None:
        search_cache[query_key] = {
            "response": persisted,
            "expires_at": time.time() + SEARCH_TTL_SECONDS,
        }
        return persisted

    try:
        results = ytmusic.search(q, filter="albums")
        albums = []
        for item in results[:15]:
            browse_id = item.get("browseId")
            if not browse_id:
                continue
            
            title = item.get("title", "Unknown Album")
            artists = ", ".join([a["name"] for a in item.get("artists", [])]) or "Unknown Artist"
            year = str(item.get("year", ""))
            
            thumbnails = item.get("thumbnails", [])
            cover_url = thumbnails[-1]["url"] if thumbnails else "https://images.unsplash.com/photo-1614613535308-eb5fbd3d2c17?w=600&q=80"
            
            albums.append({
                "id": browse_id,
                "title": title,
                "artist": artists,
                "coverUrl": cover_url,
                "releaseYear": year,
                "tracks": []
            })
        response = {"albums": albums}
        search_cache[query_key] = {
            "response": response,
            "expires_at": time.time() + SEARCH_TTL_SECONDS,
        }
        _persistent_cache_put("album_search", query_key, response, SEARCH_TTL_SECONDS)
        return response
    except Exception as e:
        logging.error(f"Search albums error: {e}")
        raise HTTPException(status_code=500, detail=str(e))

@app.get("/api/album_details")
def get_album_details(id: str, background_tasks: BackgroundTasks = None):
    cached = _persistent_cache_get("album_details", id)
    if cached is not None:
        return cached

    # 0. Synthetic or invalid album IDs
    if id.startswith("dl_album_"):
        raise HTTPException(status_code=404, detail="Album locale sintetico")

    # 1. Numeric ID fallback (iTunes / Deezer collection ID)
    if id.isdigit():
        # Try iTunes lookup
        try:
            url = f"https://itunes.apple.com/lookup?id={id}&entity=song&country=IT"
            req = urllib.request.Request(url, headers={"User-Agent": "SonoraBackend/2.0"})
            with urllib.request.urlopen(req, timeout=5) as r:
                data = json.loads(r.read())
            results = data.get("results", [])
            collection = next((x for x in results if x.get("wrapperType") == "collection"), None)
            track_items = [x for x in results if x.get("wrapperType") == "track"]
            if track_items:
                title = collection.get("collectionName", "Album") if collection else track_items[0].get("collectionName", "Album")
                artists = collection.get("artistName", "Artist") if collection else track_items[0].get("artistName", "Artist")
                cover_url = (collection.get("artworkUrl100") or track_items[0].get("artworkUrl100", "")).replace("100x100bb", "600x600bb")
                release_date = (collection.get("releaseDate") if collection else track_items[0].get("releaseDate", "")) or ""
                year = release_date[:4]

                tracks = []
                for tr in track_items:
                    t_name = tr.get("trackName", "Track")
                    t_artist = tr.get("artistName", artists)
                    t_dur = int((tr.get("trackTimeMillis") or 180000) / 1000)
                    t_id = f"itunes_{tr.get('trackId', id)}"
                    tracks.append({
                        "id": t_id,
                        "title": t_name,
                        "artist": t_artist,
                        "album": title,
                        "coverUrl": cover_url,
                        "durationSeconds": t_dur
                    })
                resp = {
                    "id": id,
                    "title": title,
                    "artist": artists,
                    "coverUrl": cover_url,
                    "releaseYear": year,
                    "tracks": tracks
                }
                _persistent_cache_put("album_details", id, resp, ALBUM_TTL_SECONDS)
                return resp
        except Exception as e:
            logging.warning(f"iTunes lookup failed for album {id}: {e}")

        # Try Deezer album API
        try:
            url = f"https://api.deezer.com/album/{id}"
            req = urllib.request.Request(url, headers={"User-Agent": "SonoraBackend/2.0"})
            with urllib.request.urlopen(req, timeout=5) as r:
                data = json.loads(r.read())
            if not data.get("error") and data.get("tracks", {}).get("data"):
                title = data.get("title", "Album")
                artists = data.get("artist", {}).get("name", "Artist")
                cover_url = data.get("cover_xl") or data.get("cover_big") or ""
                year = str(data.get("release_date", ""))[:4]
                raw_tracks = data.get("tracks", {}).get("data", [])
                tracks = []
                for tr in raw_tracks:
                    t_id = f"dz_{tr.get('id')}"
                    t_title = tr.get("title", "Track")
                    t_artist = tr.get("artist", {}).get("name", artists)
                    t_dur = int(tr.get("duration", 180))
                    tracks.append({
                        "id": t_id,
                        "title": t_title,
                        "artist": t_artist,
                        "album": title,
                        "coverUrl": cover_url,
                        "durationSeconds": t_dur
                    })
                resp = {
                    "id": id,
                    "title": title,
                    "artist": artists,
                    "coverUrl": cover_url,
                    "releaseYear": year,
                    "tracks": tracks
                }
                _persistent_cache_put("album_details", id, resp, ALBUM_TTL_SECONDS)
                return resp
        except Exception as e:
            logging.warning(f"Deezer album failed for {id}: {e}")

    try:
        album_data = ytmusic.get_album(id)
        title = album_data.get("title", "Album")
        artists = ", ".join([a["name"] for a in album_data.get("artists", [])]) or "Artist"
        year = str(album_data.get("year", ""))
        
        thumbnails = album_data.get("thumbnails", [])
        cover_url = thumbnails[-1]["url"] if thumbnails else "https://images.unsplash.com/photo-1614613535308-eb5fbd3d2c17?w=600&q=80"
        
        raw_tracks = album_data.get("tracks", [])
        tracks = []
        for track_item in raw_tracks:
            video_id = track_item.get("videoId")
            if not video_id:
                continue
            track_title = track_item.get("title", "Track")
            track_artist = ", ".join([a["name"] for a in track_item.get("artists", [])]) or artists
            duration_sec = track_item.get("duration_seconds", 180)
            
            tracks.append({
                "id": video_id,
                "title": track_title,
                "artist": track_artist,
                "album": title,
                "coverUrl": cover_url,
                "durationSeconds": duration_sec
            })
            
        response = {
            "id": id,
            "title": title,
            "artist": artists,
            "coverUrl": cover_url,
            "releaseYear": year,
            "tracks": tracks
        }
        _persistent_cache_put("album_details", id, response, ALBUM_TTL_SECONDS)
        return response
    except Exception as e:
        logging.warning(f"Album details non trovato per {id}: {e}")
        raise HTTPException(status_code=404, detail="Album non trovato")


# === EXPLORE, CHARTS & CURATED PLAYLISTS API ===
CHARTS_TTL_SECONDS = 3600
CURATED_PLAYLIST_TTL_SECONDS = 7200

DEEZER_COUNTRY_CHART_IDS = {
    "IT": "1116187241",  # Deezer Charts Top Italy (ufficiale Deezer, aggiornato costantemente)
    "GLOBAL": "3155776842",  # Deezer Charts Top Worldwide (ufficiale Deezer, 100 brani)
    "US": "1313621735",  # Deezer Charts Top USA
    "UK": "1111142221",  # Deezer Charts Top UK
    "FR": "1109890291",  # Deezer Charts Top France
    "DE": "1111143121",  # Deezer Charts Top Germany
    "ES": "1116190041",  # Deezer Charts Top Spain
    "BR": "1111141961",  # Deezer Charts Top Brazil
}
DEEZER_COUNTRY_CHART_FALLBACKS = {
    "IT": ["14788549583", "11781923221"],
}

def _fetch_external_json(url: str, timeout: int = 6):
    req = UrlRequest(
        url,
        headers={
            "User-Agent": "SonoraApp/2.0 (compatible; Mozilla/5.0)",
            "Accept": "application/json",
        }
    )
    with urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))

def _fetch_deezer_tracks_from_chart(chart_id: int = 75, limit: int = 50):
    url = f"https://api.deezer.com/chart/{chart_id}/tracks?limit={limit}"
    data = _fetch_external_json(url)
    items = data.get("data", [])
    tracks = []
    for idx, item in enumerate(items):
        track_id = item.get("id")
        if not track_id:
            continue
        title = item.get("title", "").strip() or "Sconosciuto"
        artist_obj = item.get("artist") or {}
        artist_name = artist_obj.get("name", "Artista sconosciuto")
        album_obj = item.get("album") or {}
        album_title = album_obj.get("title", "Album")
        cover_url = (
            album_obj.get("cover_xl")
            or album_obj.get("cover_big")
            or artist_obj.get("picture_big")
            or ""
        )
        duration_sec = item.get("duration", 0)
        tracks.append({
            "id": f"dz_{track_id}",
            "title": title,
            "artist": artist_name,
            "album": album_title,
            "coverUrl": cover_url,
            "durationSeconds": duration_sec,
            "streamUrl": None,
            "preview": item.get("preview") or None,
            "rank": idx + 1,
        })
    return tracks

def _fetch_deezer_playlist_tracks(playlist_id: str | int):
    numeric_id = re.sub(r"\D", "", str(playlist_id))
    if not numeric_id or numeric_id == "0":
        return None
    url = f"https://api.deezer.com/playlist/{numeric_id}"
    try:
        data = _fetch_external_json(url)
    except Exception as e:
        logging.warning(f"Error fetching Deezer playlist {numeric_id}: {e}")
        return None

    if "error" in data:
        logging.warning(f"Deezer returned error for playlist {numeric_id}: {data['error']}")
        return None

    title = data.get("title", "Playlist")
    description = data.get("description") or f"Curata da Sonora · {data.get('nb_tracks', 0)} brani"
    cover_url = data.get("picture_xl") or data.get("picture_big") or ""
    raw_tracks = data.get("tracks", {}).get("data", [])
    tracks = []
    for idx, item in enumerate(raw_tracks):
        track_id = item.get("id")
        if not track_id:
            continue
        t_title = item.get("title", "").strip() or "Sconosciuto"
        artist_obj = item.get("artist") or {}
        t_artist = artist_obj.get("name", "Artista sconosciuto")
        album_obj = item.get("album") or {}
        t_album = album_obj.get("title", "Album")
        t_cover = (
            album_obj.get("cover_xl")
            or album_obj.get("cover_big")
            or cover_url
        )
        duration_sec = item.get("duration", 0)
        tracks.append({
            "id": f"dz_{track_id}",
            "title": t_title,
            "artist": t_artist,
            "album": t_album,
            "coverUrl": t_cover,
            "durationSeconds": duration_sec,
            "streamUrl": None,
            "preview": item.get("preview") or None,
            "rank": idx + 1,
        })
    return {
        "id": f"pl_{numeric_id}",
        "title": title,
        "description": description,
        "coverUrl": cover_url,
        "trackCount": data.get("nb_tracks") or len(tracks),
        "tracks": tracks,
    }

def _extract_distinct_artists(tracks: list[dict], max_artists: int = 5) -> str:
    seen = set()
    artists = []
    split_pattern = re.compile(r"\s*(?:,|&|\bfeat\.?|\bft\.?|\bwith\b|\s+\/\s+)\s*", re.IGNORECASE)
    for t in tracks:
        raw_artist = t.get("artist") or ""
        title = t.get("title") or ""
        candidates = split_pattern.split(raw_artist)
        feat_match = re.search(r"\((?:feat\.?|ft\.?|with)\s+([^)]+)\)", title, re.IGNORECASE)
        if feat_match:
            candidates.extend(split_pattern.split(feat_match.group(1)))
        for cand in candidates:
            cand_clean = cand.strip()
            if not cand_clean or len(cand_clean) < 2 or cand_clean.lower() in ("various artists", "various", "various artist"):
                continue
            cand_lower = cand_clean.lower()
            if cand_lower not in seen:
                seen.add(cand_lower)
                artists.append(cand_clean)
                if len(artists) >= max_artists:
                    return ", ".join(artists)
    return ", ".join(artists) if artists else ""

_explore_enrich_lock = threading.Lock()
_is_enriching_explore = False

def _enrich_single_playlist_safe(pl_info: dict) -> dict:
    """Enriches a single playlist dict with fresh tracks, coverUrl, trackCount, and featuredArtists from Deezer."""
    pl_id = pl_info.get("id", "")
    source = pl_info.get("source", "")

    target_id = None
    if pl_id == "chart_it" or "1116187241" in source or "4587622628" in source:
        target_id = "1116187241"
    elif pl_id == "chart_global" or "3155776842" in source:
        target_id = "3155776842"
    else:
        numeric_match = re.search(r"\d+", source) or re.search(r"\d+", pl_id)
        if numeric_match:
            cand = numeric_match.group(0)
            if cand and cand != "0":
                target_id = cand

    if target_id:
        try:
            pl_data = _fetch_deezer_playlist_tracks(target_id)
            if pl_data and pl_data.get("tracks"):
                tracks = pl_data["tracks"]
                artists = _extract_distinct_artists(tracks, max_artists=5)
                return {
                    "coverUrl": pl_data.get("coverUrl") or pl_info.get("coverUrl"),
                    "trackCount": pl_data.get("trackCount") or len(tracks),
                    "featuredArtists": artists or pl_info.get("featuredArtists"),
                }
        except Exception as e:
            logging.warning(f"Error enriching playlist {pl_id} ({target_id}): {e}")
    return {}

def _revalidate_explore_playlists_worker():
    global _is_enriching_explore
    with _explore_enrich_lock:
        if _is_enriching_explore:
            return
        _is_enriching_explore = True

    try:
        logging.info("Starting background revalidation of curated explore sections from Deezer...")
        import copy
        new_sections = copy.deepcopy(CURATED_EXPLORE_SECTIONS)

        playlist_refs = []
        for sec in new_sections:
            for pl in sec.get("playlists", []):
                playlist_refs.append(pl)

        with concurrent.futures.ThreadPoolExecutor(max_workers=3) as executor:
            future_to_pl = {executor.submit(_enrich_single_playlist_safe, pl): pl for pl in playlist_refs}
            for future in concurrent.futures.as_completed(future_to_pl):
                pl = future_to_pl[future]
                try:
                    enriched = future.result()
                    if enriched.get("featuredArtists"):
                        pl["featuredArtists"] = enriched["featuredArtists"]
                    if enriched.get("coverUrl"):
                        pl["coverUrl"] = enriched["coverUrl"]
                    if enriched.get("trackCount"):
                        pl["trackCount"] = enriched["trackCount"]
                except Exception as e:
                    logging.warning(f"Failed to enrich playlist {pl.get('id')}: {e}")
                time.sleep(0.05)

        response = {
            "sections": new_sections,
            "updatedAt": time.time(),
        }
        _persistent_cache_put("explore_playlists", "all_sections_v8", response, CURATED_PLAYLIST_TTL_SECONDS)
        logging.info("Curated explore sections revalidated and cached successfully.")
    except RuntimeError:
        # Expected during process/interpreter shutdown
        pass
    except Exception as e:
        logging.error(f"Error in _revalidate_explore_playlists_worker: {e}")
    finally:
        with _explore_enrich_lock:
            _is_enriching_explore = False

CURATED_EXPLORE_SECTIONS = [
    {
        "id": "sec_charts",
        "title": "🏆 Classifiche Top",
        "subtitle": "I brani più ascoltati del momento in Italia e nel mondo",
        "playlists": [
            {
                "id": "chart_it",
                "title": "Top 50 Italia",
                "description": "I 50 brani più ascoltati in Italia oggi · Classifica Ufficiale",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/99a09b06bcabba31bafbe095740085c4/1000x1000-000000-80-0-0.jpg",
                "category": "Classifiche",
                "trackCount": 50,
                "source": "deezer_playlist_1116187241",
                "featuredArtists": "Drake, STELLA LEFTY, Taylor Swift, Tame Impala, Olivia Dean",
            },
            {
                "id": "chart_global",
                "title": "Top 50 Global",
                "description": "Le hit planetarie più ascoltate al mondo",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/0b92c2f9e94a1a3650f0de769c4fc07c/1000x1000-000000-80-0-0.jpg",
                "category": "Classifiche",
                "trackCount": 100,
                "source": "deezer_playlist_3155776842",
                "featuredArtists": "STELLA LEFTY, Ella Langley, Taylor Swift, Drake, Tame Impala",
            },
            {
                "id": "curated_viral",
                "title": "Viral Hits 2026",
                "description": "I trend più virali e le canzoni più condivise sui social",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/fe9d6edfc5f831a0c18d753e2cfb9390/1000x1000-000000-80-0-0.jpg",
                "category": "Classifiche",
                "trackCount": 80,
                "source": "deezer_playlist_4403076402",
                "featuredArtists": "Dua Lipa, Tame Impala, KAROL G, Steve Lacy, Elderbrook",
            },
            {
                "id": "curated_top_hits",
                "title": "Hit del Momento",
                "description": "I brani più trasmessi in radio e più in voga",
                "coverUrl": "https://cdn-images.dzcdn.net/images/cover/a9ad758d4dfec10eb063838b653622e4-e72bc579cfd37561e5c157b07584c86c-4dda41bda4b7bef0bdef9acd9973338d-51b6ef1d918a9a0dced1e7bccb7bb741/1000x1000-000000-80-0-0.jpg",
                "category": "Classifiche",
                "trackCount": 100,
                "source": "deezer_playlist_14788549583",
                "featuredArtists": "Olly, ANNA, Ernia, Alfa, Pinguini Tattici Nucleari",
            },
        ],
    },
    {
        "id": "sec_moods",
        "title": "🎧 Playlist per ogni Mood",
        "subtitle": "Colonna sonora perfetta per qualsiasi tua attività",
        "playlists": [
            {
                "id": "curated_gym",
                "title": "Allenamento & Gym Beast",
                "description": "BPM alti, carica pura ed energia per spingere in palestra",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/3bcf495599eea31b5386ae8bddec066c/1000x1000-000000-80-0-0.jpg",
                "category": "Mood",
                "trackCount": 196,
                "source": "deezer_playlist_155017031",
                "featuredArtists": "Marnik, Dimitri Vegas & Like Mike, Creeds, Gabry Ponte, Matway",
            },
            {
                "id": "curated_focus",
                "title": "Deep Focus & Lo-Fi Studio",
                "description": "Beats rilassanti e melodie calme per studiare e lavorare",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/3454d699c85c769bbbcf0958fff6340d/1000x1000-000000-80-0-0.jpg",
                "category": "Mood",
                "trackCount": 92,
                "source": "deezer_playlist_8749345882",
                "featuredArtists": "Erwin Do, Prospective, Gianni, sloh rou, Sineg",
            },
            {
                "id": "curated_chill",
                "title": "Chillout & Relax",
                "description": "Atmosfere soffuse e vibrazioni per staccare la spina",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/9ddf74ad4c404dfde3169ce37cd961ca/1000x1000-000000-80-0-0.jpg",
                "category": "Mood",
                "trackCount": 80,
                "source": "deezer_playlist_3526107782",
                "featuredArtists": "Blood Orange, Dave, Daniel Caesar, Destin Conrad, Thee Sacred Souls",
            },
            {
                "id": "curated_party",
                "title": "Party Night & Festa",
                "description": "Hit travolgenti per scatenarsi e cantare in compagnia",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/54adc6bb1646eb2ec1373c0d14e45f2b/1000x1000-000000-80-0-0.jpg",
                "category": "Mood",
                "trackCount": 50,
                "source": "deezer_playlist_2097558104",
                "featuredArtists": "Tiësto, Bakermat, Post Malone, Cyril, Tommy Richman",
            },
            {
                "id": "curated_roadtrip",
                "title": "In Viaggio (Roadtrip)",
                "description": "Canzoni iconiche da cantare a squarcia gola in macchina",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/be59974d4f20e810827c83ad79685dbc/1000x1000-000000-80-0-0.jpg",
                "category": "Mood",
                "trackCount": 70,
                "source": "deezer_playlist_2251726662",
                "featuredArtists": "sombr, Ella Langley, Temper City, Charli xcx, Jungle",
            },
            {
                "id": "curated_sleep",
                "title": "Notte & Sonno Profondo",
                "description": "Melodie morbide e suoni pacifici per un riposo perfetto",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/e5cb42bc10fc42808a742251c82c00d2/1000x1000-000000-80-0-0.jpg",
                "category": "Mood",
                "trackCount": 60,
                "source": "deezer_playlist_1673882381",
                "featuredArtists": "Olivia Belli, Alban Claudin, RIOPY, Eydís Evensen, Luca D'Alberto",
            },
        ],
    },
    {
        "id": "sec_genres",
        "title": "🔥 Generi & Tendenze",
        "subtitle": "I suoni e i ritmi che definiscono la musica di oggi",
        "playlists": [
            {
                "id": "curated_trap_it",
                "title": "Trap & Rap Italia",
                "description": "Le barre più potenti e i beat più pesanti della scena urban",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/ab1e0b63ad7e37103c6ddf1890dd52f0/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 174,
                "source": "deezer_playlist_3428621262",
                "featuredArtists": "Shiva, Le-one, Salmo, Finesse, Capo Plaza, Lazza",
            },
            {
                "id": "curated_rock",
                "title": "Rock Anthems & Classics",
                "description": "I più grandi capolavori del rock, grunge e alternative di sempre",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/e17f63541e66d8f110ae90207b6c6007/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 100,
                "source": "deezer_playlist_1306931615",
                "featuredArtists": "AC/DC, Oasis, David Bowie, Pink Floyd, The Beatles",
            },
            {
                "id": "curated_pop",
                "title": "Pop International",
                "description": "Le hit pop più cantate e trasmesse del pianeta",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/9fef85288f23b0f2754b305c9cdf1234/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 100,
                "source": "deezer_playlist_2251932286",
                "featuredArtists": "Dua Lipa, Ariana Grande, Taylor Swift, Billie Eilish, Sabrina Carpenter",
            },
            {
                "id": "curated_dance",
                "title": "Dance & Club Hits",
                "description": "EDM, house e bassline per riempire la pista da ballo",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/daece3156e2ecddfbc9acd5dfa486a8d/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 99,
                "source": "deezer_playlist_1902101402",
                "featuredArtists": "David Guetta, Calvin Harris, Tiësto, HUGEL, James Hype, Kygo",
            },
            {
                "id": "curated_latin",
                "title": "Reggaeton & Fiesta Latina",
                "description": "Calore, ritmo e i migliori successi latin urban",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/a0b09c1e7c0f55bbcb20e948d1c26ba7/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 100,
                "source": "deezer_playlist_178699142",
                "featuredArtists": "KAROL G, Shakira, Don Miguelo, HUGEL, Quevedo",
            },
            {
                "id": "curated_rnb",
                "title": "R&B Soul",
                "description": "Atmosfere vellutate, groove caldi e grandi voci soulful",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/5ea463bf0fe57eb98e8bcd3ed4a37a3d/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 50,
                "source": "deezer_playlist_1257789321",
                "featuredArtists": "Nina Simone, Ray Charles, Etta James, Bill Withers, Aretha Franklin",
            },
            {
                "id": "curated_metal",
                "title": "Metal",
                "description": "Riff infuocati, doppia cassa e adrenalina metal pura",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/7f61fc6bf48a8d9a30e1c1f49c5527b9/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 100,
                "source": "deezer_playlist_2655390504",
                "featuredArtists": "Avenged Sevenfold, Pantera, Sepultura, Megadeth, System of a Down",
            },
            {
                "id": "curated_jazz",
                "title": "Jazz Classics",
                "description": "I grandi maestri del jazz, trombe storiche e relax raffinato",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/cc8067c8528f163ae218b3e4d22815d3/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 80,
                "source": "deezer_playlist_1615514485",
                "featuredArtists": "Louis Armstrong, Dave Brubeck, Nina Simone, Herbie Hancock, Stan Getz",
            },
            {
                "id": "curated_classical",
                "title": "Classica",
                "description": "Pianoforte, orchestre e melodie eterne senza tempo",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/879109cc08d2e4edd03faedd8b738521/1000x1000-000000-80-0-0.jpg",
                "category": "Generi",
                "trackCount": 50,
                "source": "deezer_playlist_747148961",
                "featuredArtists": "Khatia Buniatishvili, Rostropovich, Capuçon, Engerer, Barenboim",
            },
        ],
    },
    {
        "id": "sec_decades",
        "title": "📻 Decenni d'Oro",
        "subtitle": "Un tuffo nei ricordi con le hit che hanno fatto la storia",
        "playlists": [
            {
                "id": "curated_70s",
                "title": "70s Hits",
                "description": "I vinili leggendari, la nascita della disco e il classic rock",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/1fc61478fd3a36a77b558bca5c489f70/1000x1000-000000-80-0-0.jpg",
                "category": "Decenni",
                "trackCount": 146,
                "source": "deezer_playlist_1319793647",
                "featuredArtists": "Queen, ABBA, Earth, Wind & Fire, Eagles, Fleetwood Mac, Elton John",
            },
            {
                "id": "curated_80s",
                "title": "80s Hits",
                "description": "I synth iconici, la New Wave e le hit immortali degli anni 80",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/9103f288c270025230263354f24bfd0d/1000x1000-000000-80-0-0.jpg",
                "category": "Decenni",
                "trackCount": 100,
                "source": "deezer_playlist_867825522",
                "featuredArtists": "Toto, Eurythmics, Whitney Houston, The Police, Journey",
            },
            {
                "id": "curated_90s",
                "title": "Hit Anni 90",
                "description": "La dance, il pop e il rock indimenticabile dei favolosi 90",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/2a49b51da3274d054f112cf06de50ffe/1000x1000-000000-80-0-0.jpg",
                "category": "Decenni",
                "trackCount": 100,
                "source": "deezer_playlist_878989033",
                "featuredArtists": "Nirvana, Oasis, Radiohead, Coolio, AC/DC",
            },
            {
                "id": "curated_2000s",
                "title": "00s Hits",
                "description": "I successi che ascoltavamo in radio e con l'MP3 nei 2000",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/3e4cdc7e18c4ac1163bc7247f151731c/1000x1000-000000-80-0-0.jpg",
                "category": "Decenni",
                "trackCount": 100,
                "source": "deezer_playlist_248297032",
                "featuredArtists": "Coldplay, Eminem, Linkin Park, Jason Mraz, Keane",
            },
            {
                "id": "curated_2010s",
                "title": "10s Hits",
                "description": "Le grandi hit dell'era dello streaming",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/7b49d2e7feeb3c90a458707703e2f7cb/1000x1000-000000-80-0-0.jpg",
                "category": "Decenni",
                "trackCount": 100,
                "source": "deezer_playlist_14917741483",
                "featuredArtists": "Post Malone, The Neighbourhood, Lewis Capaldi, Vance Joy, The Chainsmokers",
            },
            {
                "id": "curated_2020s",
                "title": "20s Hits",
                "description": "I nuovi trend, le tracce virali e il sound di oggi",
                "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/7b3bc79a4f45a3962669c03660ccb7f3/1000x1000-000000-80-0-0.jpg",
                "category": "Decenni",
                "trackCount": 80,
                "source": "deezer_playlist_13650084141",
                "featuredArtists": "Harry Styles, The Kid Laroi, Glass Animals, Billie Eilish, Lady Gaga",
            },
        ],
    },
]

@app.get("/api/explore/charts")
def get_explore_charts(
    country: str = "IT",
    limit: int = 50,
    force_refresh: bool = False,
    background_tasks: BackgroundTasks = None,
    request: Request = None,
):
    if request:
        _enforce_rate_limit(request, _explore_rate_limiter, "explore", detail="Troppe richieste explore. Rallenta.")
    country_upper = country.upper().strip()
    cache_key = f"charts_{country_upper}_{limit}"
    
    cached = None
    if not force_refresh:
        cached, is_stale = _persistent_cache_get_swr("explore_charts", cache_key)
        if cached is not None and not is_stale:
            return cached

    chart_id = DEEZER_COUNTRY_CHART_IDS.get(country_upper, "3155776842")
    raw_tracks = []
    try:
        str_chart_id = str(chart_id).strip()
        if str_chart_id.isdigit() and len(str_chart_id) > 4:
            pl_data = _fetch_deezer_playlist_tracks(str_chart_id)
            raw_tracks = (pl_data.get("tracks") or []) if pl_data else []
        elif str_chart_id == "0":
            raw_tracks = _fetch_deezer_tracks_from_chart(0, limit=max(limit, 50))
        else:
            raw_tracks = _fetch_deezer_tracks_from_chart(int(chart_id), limit=max(limit, 50))
    except Exception as e:
        logging.warning(f"Error fetching Deezer chart {chart_id}: {e}")

    # Fallback chain for country if primary returned < 10 tracks or failed
    if len(raw_tracks) < 10 and country_upper in DEEZER_COUNTRY_CHART_FALLBACKS:
        for fallback_id in DEEZER_COUNTRY_CHART_FALLBACKS[country_upper]:
            try:
                logging.info(f"Trying fallback chart {fallback_id} for {country_upper}")
                pl_data = _fetch_deezer_playlist_tracks(fallback_id)
                fb_tracks = (pl_data.get("tracks") or []) if pl_data else []
                if len(fb_tracks) >= 10:
                    raw_tracks = fb_tracks
                    break
            except Exception as e_fb:
                logging.warning(f"Fallback chart {fallback_id} failed: {e_fb}")

    # Fallback to global chart if country still failed
    if len(raw_tracks) < 10 and str(chart_id) not in ("0", "3155776842"):
        try:
            raw_tracks = _fetch_deezer_tracks_from_chart(0, limit=max(limit, 50))
        except Exception as e2:
            logging.error(f"Fallback to global chart failed: {e2}")

    tracks = raw_tracks[:limit]

    # Fallback to stale cache if fetch failed and cached exists
    if not tracks and cached is not None:
        logging.warning(f"Returning stale cache for charts {country_upper} due to fetch failure")
        return cached

    response = {
        "country": country_upper,
        "limit": limit,
        "tracks": tracks,
        "total": len(tracks),
        "updatedAt": time.time(),
    }

    if tracks:
        _persistent_cache_put("explore_charts", cache_key, response, CHARTS_TTL_SECONDS)
    return response


def _warmup_explore_sections():
    """Pre-popola asincronamente all_sections_v8 e le classifiche IT/GLOBAL per azzerare il cold start."""
    try:
        logging.info("[Warmup] Avvio pre-popolamento SWR explore v8 e classifiche...")
        _revalidate_explore_playlists_worker()
        get_explore_charts(country="IT", limit=50, force_refresh=True)
        get_explore_charts(country="GLOBAL", limit=50, force_refresh=True)
        logging.info("[Warmup] Pre-popolamento explore v8 e classifiche completato con successo.")
    except Exception as e:
        logging.warning("[Warmup] Errore pre-popolamento explore v8: %s", e)


@app.get("/api/explore/playlists")
def get_explore_playlists(background_tasks: BackgroundTasks = None, force_refresh: bool = False, request: Request = None):
    if request:
        _enforce_rate_limit(request, _explore_rate_limiter, "explore", detail="Troppe richieste explore. Rallenta.")
    cache_key = "all_sections_v8"
    if not force_refresh:
        cached, is_stale = _persistent_cache_get_swr("explore_playlists", cache_key)
        if cached is not None:
            if is_stale:
                if background_tasks:
                    background_tasks.add_task(_revalidate_explore_playlists_worker)
                else:
                    threading.Thread(target=_revalidate_explore_playlists_worker, daemon=True).start()
            return cached

    # Force refresh: synchronously wait with 4.5s timeout so Pull-to-Refresh returns fresh data!
    if force_refresh:
        worker_thread = threading.Thread(target=_revalidate_explore_playlists_worker, daemon=True)
        worker_thread.start()
        worker_thread.join(timeout=4.5)
        cached, _ = _persistent_cache_get_swr("explore_playlists", cache_key)
        if cached is not None:
            return cached
    else:
        # Cold start background enrichment
        if background_tasks:
            background_tasks.add_task(_revalidate_explore_playlists_worker)
        else:
            threading.Thread(target=_revalidate_explore_playlists_worker, daemon=True).start()

    cached, _ = _persistent_cache_get_swr("explore_playlists", cache_key)
    if cached is not None:
        return cached

    response = {
        "sections": CURATED_EXPLORE_SECTIONS,
        "updatedAt": time.time(),
    }
    return response


@app.get("/api/playlist/details")
def get_curated_playlist_details(
    id: str,
    source: str = "deezer",
    force_refresh: bool = False,
    background_tasks: BackgroundTasks = None,
):
    clean_id = id.strip()
    cache_key = f"{clean_id}_{source}"
    if not force_refresh:
        cached = _persistent_cache_get("playlist_details", cache_key)
        if cached is not None:
            return cached

    # Handle Top Charts as Playlist
    if clean_id == "chart_it" or clean_id.startswith("chart_75") or clean_id.startswith("chart_1116187241") or clean_id.startswith("chart_4587622628") or clean_id.startswith("chart_579513551") or "1116187241" in source or "4587622628" in source or "579513551" in source:
        charts = get_explore_charts(country="IT", limit=50, force_refresh=force_refresh)
        result = {
            "id": "chart_it",
            "title": "Top 50 Italia",
            "description": "I 50 brani più ascoltati in Italia oggi · Classifica Ufficiale Sonora",
            "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/99a09b06bcabba31bafbe095740085c4/1000x1000-000000-80-0-0.jpg",
            "trackCount": len(charts.get("tracks", [])),
            "tracks": charts.get("tracks", []),
        }
        if result["tracks"]:
            _persistent_cache_put("playlist_details", cache_key, result, CHARTS_TTL_SECONDS)
        return result

    if clean_id == "chart_global" or clean_id.startswith("chart_0") or clean_id.startswith("chart_3155776842") or "3155776842" in source:
        charts = get_explore_charts(country="GLOBAL", limit=50, force_refresh=force_refresh)
        result = {
            "id": "chart_global",
            "title": "Top 50 Global",
            "description": "Le 50 hit planetarie più ascoltate nel mondo · Classifica Ufficiale Sonora",
            "coverUrl": "https://cdn-images.dzcdn.net/images/playlist/0b92c2f9e94a1a3650f0de769c4fc07c/1000x1000-000000-80-0-0.jpg",
            "trackCount": len(charts.get("tracks", [])),
            "tracks": charts.get("tracks", []),
        }
        if result["tracks"]:
            _persistent_cache_put("playlist_details", cache_key, result, CHARTS_TTL_SECONDS)
        return result

    # Check Deezer Playlist
    numeric_match = re.search(r"\d+", source) or re.search(r"\d+", clean_id)
    if numeric_match:
        numeric_id = numeric_match.group(0)
        try:
            dz_playlist = _fetch_deezer_playlist_tracks(numeric_id)
            if dz_playlist and dz_playlist.get("tracks"):
                # Preserve custom title if in curated catalog
                for sec in CURATED_EXPLORE_SECTIONS:
                    for pl in sec["playlists"]:
                        if pl["id"] == clean_id:
                            dz_playlist["title"] = pl["title"]
                            dz_playlist["description"] = pl["description"]
                            dz_playlist["coverUrl"] = pl["coverUrl"]
                            break
                dz_playlist["id"] = clean_id
                _persistent_cache_put("playlist_details", cache_key, dz_playlist, CURATED_PLAYLIST_TTL_SECONDS)
                return dz_playlist
        except Exception as e:
            logging.warning(f"Error fetching Deezer playlist {numeric_id}: {e}")

    # Fallback to YTMusic search if available
    try:
        search_query = clean_id.replace("curated_", "").replace("_", " ")
        results = ytmusic.search(search_query, filter="songs")
        tracks = []
        for item in results[:30]:
            vid = item.get("videoId")
            if not vid:
                continue
            title = item.get("title", "Track")
            artists = ", ".join([a["name"] for a in item.get("artists", [])]) or "Artist"
            thumbnails = item.get("thumbnails", [])
            cover_url = thumbnails[-1]["url"] if thumbnails else "https://images.unsplash.com/photo-1614613535308-eb5fbd3d2c17?w=600&q=80"
            duration_sec = item.get("duration_seconds", 180)
            tracks.append({
                "id": vid,
                "title": title,
                "artist": artists,
                "album": search_query.title(),
                "coverUrl": cover_url,
                "durationSeconds": duration_sec,
            })
        fallback_res = {
            "id": clean_id,
            "title": search_query.title(),
            "description": f"Playlist consigliata · {len(tracks)} brani",
            "coverUrl": "https://images.unsplash.com/photo-1511671782779-c97d3d27a1d4?w=800&q=90",
            "trackCount": len(tracks),
            "tracks": tracks,
        }
        if tracks:
            _persistent_cache_put("playlist_details", cache_key, fallback_res, CURATED_PLAYLIST_TTL_SECONDS)
        return fallback_res
    except Exception as e:
        logging.error(f"Fallback playlist creation error: {e}")
        raise HTTPException(status_code=404, detail="Playlist non trovata")


# === UNIVERSAL PLAYLIST URL IMPORTER ===

class PlaylistImportUrlRequest(BaseModel):
    url: str

async def _unshorten_url(raw_url: str, client: httpx.AsyncClient) -> str:
    """Risolve eventuali redirect di spotify.link, deezer.page.link, youtu.be, ecc."""
    url = raw_url.strip()
    if not url:
        return ""

    # Supporto per URI nativi spotify:playlist:ID o spotify:user:...:playlist:ID
    if url.lower().startswith("spotify:"):
        parts = url.split(":")
        if "playlist" in parts:
            p_idx = parts.index("playlist")
            if p_idx + 1 < len(parts):
                return f"https://open.spotify.com/playlist/{parts[p_idx + 1]}"
        return f"https://open.spotify.com/playlist/{parts[-1]}"

    if not url.startswith("http://") and not url.startswith("https://"):
        url = "https://" + url

    lower_url = url.lower()
    # Riscrivi URL Apple Music embed in versione canonica web che contiene i dati SSR
    if "embed.music.apple.com" in lower_url:
        url = re.sub(r"embed\.music\.apple\.com", "music.apple.com", url, flags=re.IGNORECASE)
        lower_url = url.lower()

    # Fast path: se l'URL è già un link canonico completo di playlist, evitiamo richieste superflue
    if (
        ("spotify.com" in lower_url and "playlist" in lower_url)
        or "music.apple.com" in lower_url
        or ("deezer.com" in lower_url and "playlist" in lower_url)
        or ("youtube.com" in lower_url and ("playlist" in lower_url or "list=" in lower_url))
        or ("music.youtube.com" in lower_url and ("playlist" in lower_url or "list=" in lower_url))
    ):
        return url

    final_url = url
    resp_text = ""
    req_headers = {
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }

    try:
        resp = await client.head(url, headers=req_headers, follow_redirects=True, timeout=6.0)
        final_url = str(resp.url)
        if resp.status_code in (405, 403, 400, 301, 302) or final_url == url:
            resp_get = await client.get(url, headers=req_headers, follow_redirects=True, timeout=6.0)
            final_url = str(resp_get.url)
            resp_text = resp_get.text
    except Exception:
        try:
            resp_get = await client.get(url, headers=req_headers, follow_redirects=True, timeout=6.0)
            final_url = str(resp_get.url)
            resp_text = resp_get.text
        except Exception as e:
            logging.warning(f"Unshorten URL fallback to original ({raw_url}): {e}")
            final_url = url

    # Se YouTube o Google reindirizza alla pagina di consenso (consent.youtube.com), estraiamo l'URL target reale
    if "consent.youtube.com" in final_url or "consent.google.com" in final_url:
        from urllib.parse import parse_qs, urlparse
        parsed = urlparse(final_url)
        qs = parse_qs(parsed.query)
        if "continue" in qs and qs["continue"]:
            final_url = qs["continue"][0]

    # Riscrivi embed Apple Music se il redirect ci è atterrato
    if "embed.music.apple.com" in final_url.lower():
        final_url = re.sub(r"embed\.music\.apple\.com", "music.apple.com", final_url, flags=re.IGNORECASE)

    # Se l'URL finale è ancora uno shortlink o non appartiene ai domini noti, esamina il markup HTML
    f_lower = final_url.lower()
    is_known = (
        ("spotify.com" in f_lower) or ("deezer.com" in f_lower) or
        ("music.apple.com" in f_lower) or ("youtube.com" in f_lower) or ("youtu.be" in f_lower)
    )
    if not is_known:
        if not resp_text:
            try:
                resp_get = await client.get(final_url, headers=req_headers, follow_redirects=True, timeout=12.0)
                resp_text = resp_get.text
            except Exception:
                resp_text = ""

        if resp_text:
            # 1. Cerca meta tag OpenGraph / AppLinks (Branch.io, Firebase Dynamic Links)
            meta_patterns = [
                r'<meta[^>]+property=["\']al:android:url["\'][^>]+content=["\']([^"\']+)["\']',
                r'<meta[^>]+content=["\']([^"\']+)["\'][^>]+property=["\']al:android:url["\']',
                r'<meta[^>]+property=["\']og:url["\'][^>]+content=["\']([^"\']+)["\']',
                r'<meta[^>]+content=["\']([^"\']+)["\'][^>]+property=["\']og:url["\']',
                r'<meta[^>]+property=["\']al:ios:url["\'][^>]+content=["\']([^"\']+)["\']',
                r'<link[^>]+rel=["\']canonical["\'][^>]+href=["\']([^"\']+)["\']',
                r'<meta[^>]+http-equiv=["\']refresh["\'][^>]+content=["\'][^"\']*url=([^"\'\s]+)["\']',
            ]
            for pattern in meta_patterns:
                m = re.search(pattern, resp_text, re.IGNORECASE)
                if m:
                    candidate = m.group(1).strip()
                    if candidate.startswith("spotify:playlist:") or candidate.startswith("spotify://playlist/"):
                        cand_id = candidate.split("/")[-1].split(":")[-1]
                        return f"https://open.spotify.com/playlist/{cand_id}"
                    elif candidate.startswith("deezer://"):
                        cand_id = re.search(r"playlist/(\d+)", candidate)
                        if cand_id:
                            return f"https://www.deezer.com/playlist/{cand_id.group(1)}"
                    elif "open.spotify.com" in candidate or "deezer.com" in candidate or "music.apple.com" in candidate or "youtube.com" in candidate:
                        return candidate

            # 2. Cerca URL diretti di playlist nel corpo della pagina
            sp_match = re.search(r'https://open\.spotify\.com/(?:[a-zA-Z\-]+/)?playlist/([a-zA-Z0-9]+)', resp_text)
            if sp_match:
                return f"https://open.spotify.com/playlist/{sp_match.group(1)}"

            dz_match = re.search(r'https://(?:www\.)?deezer\.com/(?:[a-zA-Z\-]+/)?playlist/(\d+)', resp_text)
            if dz_match:
                return f"https://www.deezer.com/playlist/{dz_match.group(1)}"

            am_match = re.search(r'https://music\.apple\.com/[a-zA-Z\-]+/playlist/[^\s"\'<>]+', resp_text)
            if am_match:
                return am_match.group(0)

            yt_match = re.search(r'https://(?:www\.|music\.)?youtube\.com/playlist\?list=([a-zA-Z0-9_-]+)', resp_text)
            if yt_match:
                return f"https://www.youtube.com/playlist?list={yt_match.group(1)}"

    return final_url

def _parse_iso_duration(iso_str: str) -> int:
    if not iso_str:
        return 0
    m = re.match(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?", iso_str)
    if not m:
        return 0
    hours = int(m.group(1) or 0)
    minutes = int(m.group(2) or 0)
    seconds = int(m.group(3) or 0)
    return hours * 3600 + minutes * 60 + seconds

async def _extract_deezer_playlist_by_url(url: str, client: httpx.AsyncClient) -> dict:
    import html as html_lib
    match = re.search(r"playlist[/:]+(\d+)", url, re.IGNORECASE)
    if not match:
        raise HTTPException(status_code=400, detail="ID playlist Deezer non valido")
    playlist_id = match.group(1)
    api_url = f"https://api.deezer.com/playlist/{playlist_id}"
    resp = await client.get(api_url)
    if resp.status_code != 200:
        raise HTTPException(status_code=resp.status_code, detail="Impossibile contattare le API Deezer")
    data = resp.json()
    if "error" in data:
        raise HTTPException(status_code=404, detail=f"Playlist Deezer non trovata: {data['error'].get('message', '')}")

    title = html_lib.unescape(data.get("title") or "Playlist Deezer")
    cover_url = data.get("picture_xl") or data.get("picture_big") or data.get("picture_medium") or ""
    raw_tracks = list(data.get("tracks", {}).get("data", []))
    total_tracks = data.get("nb_tracks") or len(raw_tracks)

    # Paginate tracks via /playlist/{id}/tracks?limit=100&index=...
    current_index = len(raw_tracks)
    while current_index < total_tracks and len(raw_tracks) < 5000:
        try:
            p_url = f"https://api.deezer.com/playlist/{playlist_id}/tracks?limit=100&index={current_index}"
            p_resp = await client.get(p_url)
            if p_resp.status_code == 200:
                p_data = p_resp.json()
                new_items = p_data.get("data", [])
                if not new_items:
                    break
                raw_tracks.extend(new_items)
                current_index += len(new_items)
                if not p_data.get("next"):
                    break
            else:
                break
        except Exception:
            break

    tracks = []
    for idx, item in enumerate(raw_tracks[:5000]):
        track_id = item.get("id") or f"dz_{idx}"
        t_title = html_lib.unescape((item.get("title") or "Sconosciuto").strip())
        artist_obj = item.get("artist") or {}
        t_artist = html_lib.unescape((artist_obj.get("name") or "Artista sconosciuto").strip())
        album_obj = item.get("album") or {}
        t_album = html_lib.unescape((album_obj.get("title") or title).strip())
        t_cover = album_obj.get("cover_xl") or album_obj.get("cover_big") or cover_url
        duration_sec = int(item.get("duration") or 0)
        tracks.append({
            "id": f"dz_{track_id}",
            "title": t_title,
            "artist": t_artist,
            "album": t_album,
            "coverUrl": t_cover,
            "durationSeconds": duration_sec,
            "streamUrl": None
        })

    return {
        "title": title,
        "coverUrl": cover_url,
        "trackCount": len(tracks),
        "tracks": tracks
    }

async def _extract_spotify_playlist_by_url(url: str, client: httpx.AsyncClient) -> dict:
    import html as html_lib
    from urllib.parse import urlencode

    match = re.search(r"playlist[/:]+([a-zA-Z0-9]+)", url, re.IGNORECASE)
    if not match:
        raise HTTPException(status_code=400, detail="ID playlist Spotify non valido")
    spotify_id = match.group(1)
    embed_url = f"https://open.spotify.com/embed/playlist/{spotify_id}"
    headers = {
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
    resp = await client.get(embed_url, headers=headers)
    if resp.status_code != 200:
        raise HTTPException(status_code=resp.status_code, detail="Impossibile recuperare la playlist da Spotify Embed")

    html = resp.text
    match_next = re.search(r'<script id="__NEXT_DATA__" type="application/json">(.*?)</script>', html, re.DOTALL)
    if not match_next:
        raise HTTPException(status_code=502, detail="Formato playlist Spotify non riconosciuto")

    try:
        sp_data = json.loads(match_next.group(1))
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Errore parsing JSON Spotify: {e}")

    entity = sp_data.get("props", {}).get("pageProps", {}).get("state", {}).get("data", {}).get("entity", {})
    if not entity:
        raise HTTPException(status_code=404, detail="Dati playlist Spotify non trovati o privati")

    title = html_lib.unescape(entity.get("name") or entity.get("title") or "Playlist Spotify")
    cover_url = ""
    cover_sources = entity.get("coverArt", {}).get("sources", [])
    if cover_sources:
        cover_url = cover_sources[0].get("url") or ""

    session = sp_data.get("props", {}).get("pageProps", {}).get("state", {}).get("settings", {}).get("session", {})
    token = session.get("accessToken")

    tracks = []
    # 1. Se l'accessToken è disponibile, interroghiamo l'endpoint GraphQL Pathfinder
    # partendo da offset = 0: in questo modo TUTTI i brani ottengono il proprio album e la copertina originale
    if token:
        sha256 = "a65e12194ed5fc443a1cdebed5fabe33ca5b07b987185d63c72483867ad13cb4"
        offset = 0
        total_count = None
        max_limit = 5000

        while offset < max_limit:
            if total_count is not None and offset >= total_count:
                break

            variables = {
                "uri": f"spotify:playlist:{spotify_id}",
                "offset": offset,
                "limit": 100,
                "enableWatchFeedEntrypoint": False
            }
            params = {
                "operationName": "fetchPlaylist",
                "variables": json.dumps(variables),
                "extensions": json.dumps({"persistedQuery": {"version": 1, "sha256Hash": sha256}})
            }
            q_url = f"https://api-partner.spotify.com/pathfinder/v1/query?{urlencode(params)}"
            pf_headers = {
                "Authorization": f"Bearer {token}",
                "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
                "Accept": "application/json",
                "app-platform": "WebPlayer"
            }

            pf_resp = None
            max_retries = 3
            for attempt in range(max_retries):
                try:
                    pf_resp = await client.get(q_url, headers=pf_headers, timeout=15.0)
                    if pf_resp.status_code == 200:
                        break
                    elif pf_resp.status_code == 429 or (500 <= pf_resp.status_code <= 504):
                        wait_sec = 1.5 * (attempt + 1)
                        logging.warning(
                            "Pathfinder Spotify HTTP %d a offset %d (tentativo %d/%d). Attesa %.1fs...",
                            pf_resp.status_code, offset, attempt + 1, max_retries, wait_sec
                        )
                        await asyncio.sleep(wait_sec)
                    else:
                        logging.warning("Pathfinder Spotify HTTP %d non recuperabile a offset %d", pf_resp.status_code, offset)
                        break
                except (httpx.RequestError, httpx.TimeoutException) as req_err:
                    wait_sec = 1.5 * (attempt + 1)
                    logging.warning(
                        "Errore di rete Pathfinder Spotify (%s) a offset %d (tentativo %d/%d). Attesa %.1fs...",
                        req_err, offset, attempt + 1, max_retries, wait_sec
                    )
                    await asyncio.sleep(wait_sec)

            if not pf_resp or pf_resp.status_code != 200:
                logging.warning(
                    "Interruzione paginazione Pathfinder Spotify a offset %d. Preservati %d brani estratti con successo.",
                    offset, len(tracks)
                )
                break

            try:
                pf_data = pf_resp.json()
            except Exception as json_err:
                logging.warning("Errore decodifica JSON Pathfinder a offset %d: %s. Preservati %d brani.", offset, json_err, len(tracks))
                break

            content = pf_data.get("data", {}).get("playlistV2", {}).get("content", {})
            if total_count is None and content.get("totalCount"):
                try:
                    total_count = int(content["totalCount"])
                except Exception:
                    pass

            items = content.get("items", [])
            if not items:
                break

            for it in items:
                if not isinstance(it, dict):
                    continue
                try:
                    item_v2 = it.get("itemV2") if isinstance(it.get("itemV2"), dict) else {}
                    t_data = item_v2.get("data") if isinstance(item_v2.get("data"), dict) else item_v2
                    if not t_data:
                        t_data = it

                    raw_name = t_data.get("name") or t_data.get("title") or it.get("name") or "Sconosciuto"
                    t_name = html_lib.unescape(str(raw_name).strip()) if raw_name else "Sconosciuto"

                    artists_obj = t_data.get("artists") if isinstance(t_data.get("artists"), dict) else {}
                    artists_items = artists_obj.get("items", []) if isinstance(artists_obj.get("items"), list) else []
                    artist_names = []
                    for a in artists_items:
                        if isinstance(a, dict):
                            prof = a.get("profile") if isinstance(a.get("profile"), dict) else {}
                            a_name = prof.get("name") or a.get("name")
                            if a_name:
                                artist_names.append(html_lib.unescape(str(a_name).strip()))

                    if not artist_names and t_data.get("subtitle"):
                        artist_names.append(html_lib.unescape(str(t_data["subtitle"]).strip()))

                    t_art = ", ".join(artist_names) if artist_names else "Artista sconosciuto"

                    alb = t_data.get("albumOfTrack") if isinstance(t_data.get("albumOfTrack"), dict) else {}
                    alb_name = alb.get("name") if isinstance(alb, dict) else None
                    t_alb = html_lib.unescape(str(alb_name).strip()) if alb_name else title

                    dur_obj = t_data.get("trackDuration") if isinstance(t_data.get("trackDuration"), dict) else {}
                    dur_ms = dur_obj.get("totalMilliseconds", 0) if isinstance(dur_obj, dict) else 0
                    if not dur_ms:
                        dur_ms = t_data.get("duration", 0) or 0
                    try:
                        dur_sec = int(dur_ms // 1000) if dur_ms > 0 else 0
                    except Exception:
                        dur_sec = 0

                    t_uri = t_data.get("uri") or it.get("uri") or ""
                    t_sp_id = str(t_uri).split(":")[-1] if t_uri else f"sp_{len(tracks)}"

                    alb_sources = alb.get("coverArt", {}).get("sources", []) if isinstance(alb.get("coverArt"), dict) else []
                    if alb_sources and isinstance(alb_sources, list) and isinstance(alb_sources[0], dict):
                        t_cov = alb_sources[0].get("url") or cover_url
                    else:
                        t_cov = cover_url

                    tracks.append({
                        "id": f"sp_{t_sp_id}",
                        "title": t_name,
                        "artist": t_art,
                        "album": t_alb,
                        "coverUrl": t_cov,
                        "durationSeconds": dur_sec,
                        "streamUrl": None
                    })
                except Exception as tr_err:
                    logging.warning("Errore parsing singolo brano Pathfinder Spotify: %s", tr_err)
                    continue

            offset += len(items)
            if len(tracks) >= max_limit:
                break

    # 2. Fallback: se Pathfinder non è riuscito o token assente, usiamo i dati embed (trackList)
    if not tracks:
        from urllib.parse import quote_plus
        track_list = entity.get("trackList", [])
        for idx, item in enumerate(track_list[:5000]):
            uri = item.get("uri") or ""
            track_id = uri.split(":")[-1] if uri else f"sp_{idx}"
            t_title = html_lib.unescape((item.get("title") or "Sconosciuto").strip())
            t_artist = html_lib.unescape((item.get("subtitle") or "Artista sconosciuto").strip())
            duration_ms = item.get("duration") or 0
            duration_sec = int(duration_ms // 1000) if duration_ms > 0 else 0
            tracks.append({
                "id": f"sp_{track_id}",
                "title": t_title,
                "artist": t_artist,
                "album": title,
                "coverUrl": "",
                "durationSeconds": duration_sec,
                "streamUrl": None
            })

        # Arricchimento rapido in parallelo tramite Deezer per i brani estratti da trackList
        if tracks:
            async def _enrich_single(t):
                try:
                    q = quote_plus(f"{t['artist']} {t['title']}")
                    r = await client.get(f"https://api.deezer.com/search?q={q}&limit=1", timeout=2.0)
                    if r.status_code == 200:
                        d = r.json().get("data", [])
                        if d:
                            cov = d[0].get("album", {}).get("cover_xl") or d[0].get("album", {}).get("cover_big")
                            if cov:
                                t["coverUrl"] = cov
                            alb = d[0].get("album", {}).get("title")
                            if alb:
                                t["album"] = html_lib.unescape(alb)
                except Exception:
                    pass

            await asyncio.gather(*[_enrich_single(t) for t in tracks[:50]], return_exceptions=True)
            for t in tracks:
                if not t.get("coverUrl"):
                    t["coverUrl"] = cover_url

    return {
        "title": title,
        "coverUrl": cover_url,
        "trackCount": len(tracks),
        "tracks": tracks
    }

async def _extract_apple_music_playlist_by_url(url: str, client: httpx.AsyncClient) -> dict:
    import html as html_lib
    # Se è un link embed, converti in link canonico music.apple.com che contiene il payload SSR
    if "embed.music.apple.com" in url.lower():
        url = re.sub(r"embed\.music\.apple\.com", "music.apple.com", url, flags=re.IGNORECASE)

    headers = {
        "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        "Accept-Language": "en-US,en;q=0.9,it;q=0.8"
    }
    resp = await client.get(url, headers=headers, follow_redirects=True)
    if resp.status_code != 200:
        raise HTTPException(status_code=resp.status_code, detail="Impossibile recuperare la pagina Apple Music")

    html = resp.text
    tracks = []
    title = "Playlist Apple Music"
    cover_url = ""

    # Strategy A: serialized-server-data JSON
    match_server = re.search(r'<script[^>]*id=["\']serialized-server-data["\'][^>]*>(.*?)</script>', html, re.DOTALL)
    if match_server:
        try:
            server_data = json.loads(match_server.group(1))
            sections = server_data.get("data", [{}])[0].get("data", {}).get("sections", [])
            header_sec = next((s for s in sections if s.get("itemKind") == "containerDetailHeaderLockup"), None)
            if header_sec and header_sec.get("items"):
                h_item = header_sec["items"][0]
                raw_t = h_item.get("title")
                if raw_t:
                    title = html_lib.unescape(raw_t)
                art_dict = h_item.get("artwork", {}).get("dictionary", {})
                if art_dict.get("url"):
                    cover_url = art_dict["url"].replace("{w}", "600").replace("{h}", "600").replace("{f}", "jpg")

            track_sec = next((s for s in sections if s.get("itemKind") == "trackLockup" or any("artistName" in item for item in s.get("items", []))), None)
            if track_sec:
                for idx, item in enumerate(track_sec.get("items", [])[:5000]):
                    t_id = item.get("id") or f"am_{idx}"
                    t_title = html_lib.unescape((item.get("title") or "Sconosciuto").strip())
                    t_artist = html_lib.unescape((item.get("artistName") or item.get("subtitle") or "Artista sconosciuto").strip())
                    tertiary = item.get("tertiaryLinks", [])
                    t_album = html_lib.unescape(tertiary[0].get("title", "") if tertiary else title)
                    duration_ms = item.get("duration") or 0
                    duration_sec = int(duration_ms // 1000) if duration_ms > 0 else 0
                    art_dict = item.get("artwork", {}).get("dictionary", {})
                    t_cover = art_dict.get("url", "").replace("{w}", "600").replace("{h}", "600").replace("{f}", "jpg") if art_dict.get("url") else cover_url
                    tracks.append({
                        "id": f"am_{t_id}",
                        "title": t_title,
                        "artist": t_artist,
                        "album": t_album,
                        "coverUrl": t_cover,
                        "durationSeconds": duration_sec,
                        "streamUrl": None
                    })
        except Exception as e:
            logging.warning(f"Errore parsing serialized-server-data Apple Music: {e}")

    # Strategy B fallback: application/ld+json
    if not tracks:
        match_ld = re.search(r'<script[^>]*type=["\']application/ld\+json["\'][^>]*>(.*?)</script>', html, re.DOTALL)
        if match_ld:
            try:
                ld = json.loads(match_ld.group(1))
                if ld.get("name"):
                    title = html_lib.unescape(ld.get("name"))
                raw_tracks = ld.get("track", [])
                for idx, t in enumerate(raw_tracks[:5000]):
                    t_title = html_lib.unescape((t.get("name") or "Sconosciuto").strip())
                    duration_iso = t.get("duration", "")
                    duration_sec = _parse_iso_duration(duration_iso)
                    t_cover = t.get("audio", {}).get("thumbnailUrl") or cover_url
                    t_artist = "Artista sconosciuto"
                    if isinstance(t.get("byArtist"), dict) and t["byArtist"].get("name"):
                        t_artist = html_lib.unescape(t["byArtist"]["name"])
                    elif isinstance(t.get("author"), dict) and t["author"].get("name"):
                        t_artist = html_lib.unescape(t["author"]["name"])
                    tracks.append({
                        "id": f"am_{idx}",
                        "title": t_title,
                        "artist": t_artist,
                        "album": title,
                        "coverUrl": t_cover,
                        "durationSeconds": duration_sec,
                        "streamUrl": None
                    })
            except Exception as e:
                logging.warning(f"Errore parsing ld+json Apple Music: {e}")

    if not tracks:
        raise HTTPException(status_code=404, detail="Nessun brano trovato nella playlist Apple Music specificata")

    return {
        "title": title,
        "coverUrl": cover_url,
        "trackCount": len(tracks),
        "tracks": tracks
    }

async def _extract_youtube_playlist_by_url(url: str) -> dict:
    import html as html_lib
    from urllib.parse import urlparse, parse_qs

    # Se l'URL contiene un parametro list=, normalizziamo all'endpoint playlist dedicato
    parsed = urlparse(url)
    qs = parse_qs(parsed.query)
    list_id = qs.get("list", [None])[0]
    target_url = f"https://www.youtube.com/playlist?list={list_id}" if list_id else url

    def _run_ytdlp():
        ydl_opts = {
            "extract_flat": True,
            "playlistend": 5000,
            "noplaylist": False,
            "quiet": True,
            "no_warnings": True,
            "socket_timeout": 30
        }
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            return ydl.extract_info(target_url, download=False)

    try:
        res = await asyncio.to_thread(_run_ytdlp)
    except Exception as e:
        raise HTTPException(status_code=400, detail=f"Errore estrazione YouTube: {e}")

    if not res:
        raise HTTPException(status_code=404, detail="Playlist YouTube non trovata")

    title = html_lib.unescape(res.get("title") or "Playlist YouTube")
    thumbnails = res.get("thumbnails") or []
    cover_url = (thumbnails[-1].get("url") or "").split("?")[0] if thumbnails else ""
    entries = res.get("entries") or []

    tracks = []
    for idx, entry in enumerate(entries[:5000]):
        if not entry:
            continue
        raw_title = (entry.get("title") or "").strip()
        if not raw_title or raw_title in ("[Deleted video]", "[Private video]"):
            continue

        uploader = (entry.get("uploader") or entry.get("channel") or "").strip()
        if " - " in raw_title:
            parts = raw_title.split(" - ", 1)
            t_artist = parts[0].strip()
            t_title = parts[1].strip()
        else:
            t_title = raw_title
            t_artist = uploader or "YouTube"

        t_title = re.sub(
            r"\s*(\(|\[)(official\s*(music\s*)?(video|audio|lyric\s*video|visualizer)|lyrics?|4k|hd|remastered|video)(\)|\])\s*",
            "",
            t_title,
            flags=re.IGNORECASE
        ).strip()
        t_title = html_lib.unescape(t_title) if t_title else raw_title
        t_artist = html_lib.unescape(t_artist) if t_artist else "YouTube"

        t_id = entry.get("id") or f"yt_{idx}"
        duration = int(entry.get("duration") or 0)
        entry_thumbs = entry.get("thumbnails") or []
        if t_id and len(t_id) == 11 and not t_id.startswith("yt_"):
            t_cover = f"https://i.ytimg.com/vi/{t_id}/hqdefault.jpg"
        elif entry_thumbs:
            t_cover = (entry_thumbs[-1].get("url") or "").split("?")[0]
        else:
            t_cover = f"https://i.ytimg.com/vi/{t_id}/hqdefault.jpg"

        tracks.append({
            "id": f"yt_{t_id}",
            "title": t_title,
            "artist": t_artist,
            "album": title,
            "coverUrl": t_cover,
            "durationSeconds": duration,
            "streamUrl": None
        })

    if not cover_url and tracks:
        cover_url = tracks[0]["coverUrl"]

    return {
        "title": title,
        "coverUrl": cover_url,
        "trackCount": len(tracks),
        "tracks": tracks
    }

@app.post("/api/playlist/import_url")
async def import_playlist_from_url(request: PlaylistImportUrlRequest):
    raw_url = (request.url or "").strip()
    if not raw_url:
        raise HTTPException(status_code=400, detail="URL mancante")

    client = await get_shared_http_client()
    final_url = await _unshorten_url(raw_url, client)
    lower_url = final_url.lower()

    if "deezer.com" in lower_url:
        return await _extract_deezer_playlist_by_url(final_url, client)
    elif "spotify.com" in lower_url or "spotify:" in lower_url:
        return await _extract_spotify_playlist_by_url(final_url, client)
    elif "music.apple.com" in lower_url or "itunes.apple.com" in lower_url:
        return await _extract_apple_music_playlist_by_url(final_url, client)
    elif "youtube.com" in lower_url or "youtu.be" in lower_url:
        return await _extract_youtube_playlist_by_url(final_url)
    else:
        raise HTTPException(
            status_code=400,
            detail="Piattaforma non supportata. Incolla un link da Spotify, Apple Music, Deezer o YouTube."
        )


# === INFINITE RADIO & SMART RECOMMENDATIONS ===

def _fetch_track_radio(artist: str = "", title: str = "", limit: int = 25):
    artist_query = (artist or "").strip()
    title_query = (title or "").strip()
    tracks = []
    seen_keys = set()

    if not artist_query and not title_query:
        return _fetch_deezer_tracks_from_chart(chart_id=75, limit=limit)

    # 1. Look up artist on Deezer to find related artists
    artist_id = None
    if artist_query:
        try:
            search_url = f"https://api.deezer.com/search/artist?q={quote_plus(artist_query)}&limit=1"
            search_data = _fetch_external_json(search_url, timeout=3)
            artist_list = search_data.get("data", [])
            if artist_list:
                artist_id = artist_list[0].get("id")
        except Exception:
            pass

    related_artist_ids = []
    if artist_id:
        try:
            rel_url = f"https://api.deezer.com/artist/{artist_id}/related?limit=6"
            rel_data = _fetch_external_json(rel_url, timeout=3)
            for a in rel_data.get("data", []):
                if a.get("id"):
                    related_artist_ids.append((a.get("id"), a.get("name", "")))
        except Exception:
            pass

    candidate_artist_ids = [artist_id] if artist_id else []
    for r_id, _ in related_artist_ids:
        candidate_artist_ids.append(r_id)

    for a_id in candidate_artist_ids[:7]:
        try:
            top_url = f"https://api.deezer.com/artist/{a_id}/top?limit=6"
            top_data = _fetch_external_json(top_url, timeout=3)
            for item in top_data.get("data", []):
                t_id = item.get("id")
                t_title = item.get("title", "").strip() or "Brano"
                a_obj = item.get("artist") or {}
                t_artist = a_obj.get("name", "Artista")
                key = f"{t_title.lower()}|{t_artist.lower()}"
                if key in seen_keys:
                    continue
                seen_keys.add(key)
                alb_obj = item.get("album") or {}
                tracks.append({
                    "id": f"dz_{t_id}",
                    "title": t_title,
                    "artist": t_artist,
                    "album": alb_obj.get("title", "Singolo"),
                    "coverUrl": alb_obj.get("cover_xl") or alb_obj.get("cover_big") or a_obj.get("picture_big") or "",
                    "durationSeconds": item.get("duration", 0),
                    "streamUrl": item.get("preview") or None,
                })
        except Exception:
            continue

    # Fallback / Enrich with search if not enough tracks found
    if len(tracks) < 15 and (artist_query or title_query):
        try:
            query = f"{artist_query} {title_query}".strip()
            search_url = f"https://api.deezer.com/search?q={quote_plus(query)}&limit=25"
            s_data = _fetch_external_json(search_url, timeout=3)
            for item in s_data.get("data", []):
                t_id = item.get("id")
                t_title = item.get("title", "").strip() or "Brano"
                a_obj = item.get("artist") or {}
                t_artist = a_obj.get("name", "Artista")
                key = f"{t_title.lower()}|{t_artist.lower()}"
                if key in seen_keys:
                    continue
                seen_keys.add(key)
                alb_obj = item.get("album") or {}
                tracks.append({
                    "id": f"dz_{t_id}",
                    "title": t_title,
                    "artist": t_artist,
                    "album": alb_obj.get("title", "Singolo"),
                    "coverUrl": alb_obj.get("cover_xl") or alb_obj.get("cover_big") or a_obj.get("picture_big") or "",
                    "durationSeconds": item.get("duration", 0),
                    "streamUrl": item.get("preview") or None,
                })
        except Exception:
            pass

    return tracks[:limit]


@app.get("/api/radio")
def get_track_radio(track_id: str = "", artist: str = "", title: str = "", limit: int = 25):
    tracks = _fetch_track_radio(artist=artist, title=title, limit=min(limit, 50))
    return {
        "seed": {"id": track_id, "artist": artist, "title": title},
        "tracks": tracks,
        "total": len(tracks)
    }


class LicenseRedeemRequest(BaseModel):
    code: str
    device_id: str

# I master code vivono SOLO nel database del server (seminati all'avvio, stato MASTER,
# non consumabili). Non vanno mai distribuiti nel client né verificati algoritmicamente.
MASTER_LICENSE_CODES = {
    "SONORA-VIP-2026-PREMIUM-LIFETIME-ACCESS",
    "SONORA-PRO-DEV-MASTER-ACTIVATION-KEY",
    "SONORA-VIP-2026",
    "SONORA-PRO-DEV",
    "SONORA-PREMIUM-LIFETIME"
}

def _ensure_master_codes() -> None:
    """Idempotente: registra i master code come licenze di stato MASTER nel DB."""
    now = time.time()
    with _open_cache_db() as conn:
        for code in MASTER_LICENSE_CODES:
            conn.execute(
                "INSERT OR IGNORE INTO licenses (code, status, created_at, note) VALUES (?, 'MASTER', ?, 'Master code')",
                (code, now)
            )


@app.post("/api/license/redeem")
def redeem_license(req: LicenseRedeemRequest, request: Request = None):
    if not _redeem_limiter.allow(f"ip:{_client_ip(request)}"):
        raise HTTPException(status_code=429, detail="Troppi tentativi di riscatto. Riprova tra 15 minuti.")

    code = req.code.strip().upper()
    device_id = req.device_id.strip().upper()

    if not code or not device_id:
        raise HTTPException(status_code=400, detail="Codice o ID dispositivo mancante.")

    _ensure_master_codes()
    now = time.time()
    try:
        with _open_cache_db() as connection:
            row = connection.execute(
                "SELECT status, device_id FROM licenses WHERE code = ?",
                (code,)
            ).fetchone()

            if not row:
                # Un codice sconosciuto NON viene mai accettato: nessuna verifica
                # algoritmica, nessuna auto-registrazione. Se non è nel DB non esiste.
                raise HTTPException(status_code=400, detail="Codice di licenza non valido o inesistente.")

            status, bound_device = row[0], row[1]
            if status == "MASTER":
                return {"success": True, "message": "Codice Master VIP verificato con successo."}

            if status == "REVOKED":
                raise HTTPException(status_code=403, detail="Questo codice di licenza è stato revocato o disattivato.")

            if status == "REDEEMED":
                if bound_device == device_id:
                    return {"success": True, "message": "Licenza già attiva per questo dispositivo."}
                else:
                    raise HTTPException(
                        status_code=403,
                        detail="Questo codice è già stato utilizzato su un altro dispositivo."
                    )

            if status == "AVAILABLE":
                connection.execute(
                    "UPDATE licenses SET status = 'REDEEMED', device_id = ?, redeemed_at = ? WHERE code = ?",
                    (device_id, now, code)
                )
                return {"success": True, "message": "Licenza attivata con successo per questo dispositivo!"}

            raise HTTPException(status_code=400, detail="Stato della licenza non valido.")
    except HTTPException:
        raise
    except Exception as e:
        logging.error("License redeem error: %s", e)
        raise HTTPException(status_code=500, detail="Errore interno del server.")

@app.get("/api/license/status")
def check_license_status(code: str = "", device_id: str = "", request: Request = None):
    # Lo stato di una licenza svela quale dispositivo/account l'ha riscattata:
    # consultazione riservata all'amministratore, non più pubblica.
    _require_admin(request)
    code = code.strip().upper()
    device_id = device_id.strip().upper()
    if not code and not device_id:
        raise HTTPException(status_code=400, detail="Fornire code o device_id.")

    with _open_cache_db() as connection:
        if code:
            row = connection.execute(
                "SELECT code, status, device_id, redeemed_at FROM licenses WHERE code = ?",
                (code,)
            ).fetchone()
        else:
            row = connection.execute(
                "SELECT code, status, device_id, redeemed_at FROM licenses WHERE device_id = ? AND status = 'REDEEMED'",
                (device_id,)
            ).fetchone()

        if not row:
            return {"found": False}
        return {
            "found": True,
            "code": row[0],
            "status": row[1],
            "device_id": row[2],
            "redeemed_at": row[3]
        }


# === AMMINISTRAZIONE LICENZE ===
# Gli endpoint /api/admin sono esenti dalla X-API-Key dei client (distribuita nell'APK)
# e protetti da una chiave dedicata X-Admin-Key (env SONORA_ADMIN_KEY).

def _require_admin(request) -> None:
    if not ADMIN_API_KEY:
        raise HTTPException(status_code=503, detail="Amministrazione disabilitata su questo server.")
    provided = request.headers.get("X-Admin-Key", "") if request is not None else ""
    if not hmac.compare_digest(provided, ADMIN_API_KEY):
        raise HTTPException(status_code=401, detail="Chiave amministrativa non valida.")

class AdminGenerateLicensesRequest(BaseModel):
    count: int = 1
    device_id: str = ""
    note: str = ""

class AdminRevokeLicenseRequest(BaseModel):
    code: str

@app.post("/api/admin/licenses/generate")
def admin_generate_licenses(req: AdminGenerateLicensesRequest, request: Request = None):
    """Genera licenze DIRETTAMENTE nel database del server: l'unico flusso
    che le rende riscattabili (un codice non presente qui non esiste)."""
    _require_admin(request)
    now = time.time()
    if req.device_id.strip():
        device_id = req.device_id.strip().upper()
        codes = [license_codes.generate_device_code(device_id)]
        note = req.note.strip() or f"Device-Locked for {device_id}"
    else:
        count = max(1, min(req.count, 100))
        codes = [license_codes.generate_complex_code() for _ in range(count)]
        note = req.note.strip() or "Admin generated"

    with _open_cache_db() as conn:
        for code in codes:
            conn.execute(
                "INSERT OR IGNORE INTO licenses (code, status, created_at, note) VALUES (?, 'AVAILABLE', ?, ?)",
                (code, now, note)
            )
    return {"success": True, "count": len(codes), "codes": codes}

@app.get("/api/admin/licenses")
def admin_list_licenses(limit: int = 50, request: Request = None):
    _require_admin(request)
    limit = max(1, min(limit, 500))
    with _open_cache_db() as conn:
        rows = conn.execute(
            """
            SELECT code, status, device_id, created_at, redeemed_at, note
            FROM licenses ORDER BY created_at DESC LIMIT ?
            """,
            (limit,)
        ).fetchall()
    return {
        "success": True,
        "licenses": [
            {
                "code": r[0],
                "status": r[1],
                "device_id": r[2],
                "created_at": r[3],
                "redeemed_at": r[4],
                "note": r[5],
            }
            for r in rows
        ],
    }

@app.post("/api/admin/licenses/revoke")
def admin_revoke_license(req: AdminRevokeLicenseRequest, request: Request = None):
    _require_admin(request)
    code = req.code.strip().upper()
    with _open_cache_db() as conn:
        cursor = conn.execute("UPDATE licenses SET status = 'REVOKED' WHERE code = ?", (code,))
        if cursor.rowcount == 0:
            raise HTTPException(status_code=404, detail="Codice non trovato.")
    return {"success": True, "message": "Licenza revocata."}


class TokenBucketRateLimiter:
    """
    Algoritmo Token Bucket industriale a memoria costante O(1).
    Supporta capacity (burst), refill_rate continuo (token/sec) e Retry-After standard RFC 7231 §7.1.3.
    """
    def __init__(self, capacity: float, refill_rate: float):
        self.capacity = float(capacity)
        self.refill_rate = float(refill_rate)
        # _buckets: key -> [tokens: float, last_updated: float]
        self._buckets: dict[str, list[float]] = {}
        self._lock = threading.Lock()

    @property
    def _events(self):
        # Retrocompatibilità per test esistenti che invocano _events.clear()
        return self._buckets

    @_events.setter
    def _events(self, val):
        self._buckets = val

    def consume(self, key: str, cost: float = 1.0) -> tuple[bool, float]:
        """
        Consuma 'cost' token dal bucket associato a 'key'.
        Restituisce (allowed: bool, retry_after: float).
        """
        now = time.time()
        with self._lock:
            bucket = self._buckets.get(key)
            if bucket is None:
                tokens = self.capacity
                last_updated = now
            else:
                tokens, last_updated = bucket[0], bucket[1]
                elapsed = max(0.0, now - last_updated)
                tokens = min(self.capacity, tokens + elapsed * self.refill_rate)

            if tokens >= cost:
                tokens -= cost
                self._buckets[key] = [tokens, now]
                # Cleanup periodico se il dizionario diventa troppo grande
                if len(self._buckets) > 10_000:
                    cutoff = now - (self.capacity / self.refill_rate * 2 if self.refill_rate > 0 else 3600.0)
                    self._buckets = {k: v for k, v in self._buckets.items() if v[1] > cutoff}
                return True, 0.0
            else:
                missing = cost - tokens
                retry_after = (missing / self.refill_rate) if self.refill_rate > 0 else 60.0
                self._buckets[key] = [tokens, now]
                return False, retry_after

    def allow(self, key: str) -> bool:
        """Retrocompatibilità con il metodo allow(key)."""
        allowed, _ = self.consume(key, 1.0)
        return allowed

    def reset(self, key: str) -> None:
        """Reimposta o svuota la chiave specificata."""
        with self._lock:
            self._buckets.pop(key, None)


class _RateLimiter(TokenBucketRateLimiter):
    """Sottoclasse retrocompatibile configurabile con max_events e window_seconds."""
    def __init__(self, max_events: int, window_seconds: float):
        refill_rate = max_events / window_seconds if window_seconds > 0 else 1.0
        super().__init__(capacity=max_events, refill_rate=refill_rate)
        self.max_events = max_events
        self.window_seconds = window_seconds


def _is_trusted_proxy(ip: str) -> bool:
    if not ip:
        return False
    if ip in TRUSTED_PROXIES:
        return True
    try:
        addr = ipaddress.ip_address(ip)
        return addr.is_loopback
    except ValueError:
        return False


def _is_internal_or_proxy(ip: str) -> bool:
    if not ip:
        return False
    if ip in TRUSTED_PROXIES:
        return True
    try:
        addr = ipaddress.ip_address(ip)
        return addr.is_loopback or addr.is_private
    except ValueError:
        return False


def _client_ip(request) -> str:
    if request is None or not hasattr(request, "client") or not request.client:
        return "local"
    direct_host = request.client.host
    # Gli header di inoltro proxy vengono considerati SOLO se il peer diretto
    # appartiene a un proxy fidato (loopback o proxy esplicitamente configurato).
    if _is_trusted_proxy(direct_host):
        # 1. Cloudflare Connecting IP (header autenticato iniettato da Cloudflare)
        cf_ip = request.headers.get("CF-Connecting-IP")
        if cf_ip and cf_ip.strip():
            candidate = cf_ip.strip()[:45]
            try:
                ipaddress.ip_address(candidate)
                return candidate
            except ValueError:
                pass

        # 2. X-Forwarded-For: attraversa da destra a sinistra scartando proxy intermedi
        forwarded = request.headers.get("X-Forwarded-For")
        if forwarded:
            ips = [ip.strip()[:45] for ip in forwarded.split(",") if ip.strip()]
            for candidate in reversed(ips):
                if not _is_internal_or_proxy(candidate):
                    try:
                        ipaddress.ip_address(candidate)
                        return candidate
                    except ValueError:
                        continue
            if ips:
                return ips[0]

        # 3. X-Real-IP
        real_ip = request.headers.get("X-Real-IP")
        if real_ip and real_ip.strip():
            candidate = real_ip.strip()[:45]
            try:
                ipaddress.ip_address(candidate)
                return candidate
            except ValueError:
                pass

    return direct_host


def _enforce_rate_limit(
    request: Optional[Request],
    limiter: TokenBucketRateLimiter,
    key_prefix: str,
    custom_key: Optional[str] = None,
    detail: str = "Troppe richieste. Rallenta.",
    cost: float = 1.0
) -> None:
    """Verifica e applica rate limiting Token Bucket con Retry-After minimo di 1 secondo (RFC 7231 §7.1.3)."""
    if request is None:
        return
    client_ip = _client_ip(request)
    key = custom_key if custom_key else f"{key_prefix}:{client_ip}"
    allowed, retry_after = limiter.consume(key, cost=cost)
    if not allowed:
        retry_seconds = max(1, math.ceil(retry_after))
        raise HTTPException(
            status_code=429,
            detail=detail,
            headers={"Retry-After": str(retry_seconds)}
        )


def _get_cpu_temperature() -> float | None:
    thermal_path = "/sys/class/thermal/thermal_zone0/temp"
    if os.path.isfile(thermal_path):
        try:
            with open(thermal_path, "r", encoding="utf-8") as f:
                return round(int(f.read().strip()) / 1000.0, 1)
        except Exception:
            pass
    return None

_admin_system_limiter = _RateLimiter(max_events=30, window_seconds=60)

@app.get("/api/admin/system")
def admin_system_status(request: Request):
    """Restituisce la diagnostica hardware e lo stato del processo sul Raspberry Pi."""
    _require_admin(request)
    client_key = _client_ip(request)
    if not _admin_system_limiter.allow(f"admin:{client_key}"):
        raise HTTPException(status_code=429, detail="Troppe richieste amministrative. Rallenta.")

    now = time.time()
    uptime_sec = int(now - SERVER_START_TIME)

    storage_disk = shutil.disk_usage(SONORA_STORAGE_DIR) if os.path.exists(SONORA_STORAGE_DIR) else None
    disk_info = {
        "storage_total_bytes": storage_disk.total if storage_disk else 0,
        "storage_used_bytes": storage_disk.used if storage_disk else 0,
        "storage_free_bytes": storage_disk.free if storage_disk else 0,
    }

    db_size = os.path.getsize(CACHE_DB_PATH) if os.path.isfile(CACHE_DB_PATH) else 0

    active_rooms_count = len(party_rooms)
    connected_ws_count = sum(len(r.get("sockets", {})) for r in party_rooms.values())

    return {
        "status": "healthy",
        "uptime_seconds": uptime_sec,
        "cpu_temperature_celsius": _get_cpu_temperature(),
        "database_size_bytes": db_size,
        "disk": disk_info,
        "party": {
            "active_rooms": active_rooms_count,
            "connected_clients": connected_ws_count,
        },
        "limits": {
            "anyio_thread_limit": ANYIO_THREAD_LIMIT,
            "max_concurrent_audio_streams": MAX_CONCURRENT_AUDIO_STREAMS,
        },
        "versions": {
            "fastapi": "0.100+",
            "python": f"{sys.version_info.major}.{sys.version_info.minor}.{sys.version_info.micro}",
            "ytdlp": YTDLP_VERSION,
        }
    }


# === SISTEMA DI ACCOUNT & AUTENTICAZIONE UTENTI ===

class UserRegisterRequest(BaseModel):
    username: str
    password: str
    email: str = ""
    display_name: str = ""
    device_id: str = ""
    device_name: str = ""

class VerifyRegistrationRequest(BaseModel):
    username: str
    code: str
    device_id: str = ""
    device_name: str = ""

class ResendRegistrationCodeRequest(BaseModel):
    username: str

class UserLoginRequest(BaseModel):
    username: str
    password: str
    device_id: str = ""
    device_name: str = ""

class VerifyLoginRequest(BaseModel):
    login_ticket: str
    code: Optional[str] = None
    otp_code: Optional[str] = None
    device_id: str = ""
    device_name: str = ""

class ResendLoginCodeRequest(BaseModel):
    login_ticket: str

class UserRedeemProRequest(BaseModel):
    code: str

class UserRefreshRequest(BaseModel):
    refresh_token: str
    device_id: str = ""
    device_name: str = ""

class SyncLibraryPayload(BaseModel):
    device_id: str | None = None
    device_info: dict = Field(default_factory=dict)
    liked_tracks: list = Field(default_factory=list)
    playlists: list = Field(default_factory=list)
    followed_artists: list = Field(default_factory=list)
    saved_albums: list = Field(default_factory=list)
    recently_played: list = Field(default_factory=list)
    deleted_items: list = Field(default_factory=list)
    playlists_json: str | None = None
    liked_tracks_json: str | None = None
    recently_played_json: str | None = None
    followed_artists_json: str | None = None
    saved_albums_json: str | None = None
    deleted_items_json: str | None = None
    listening_stats_json: str | None = None

SyncLibraryRequest = SyncLibraryPayload

class DeltaMutationItem(BaseModel):
    mutation_id: str
    action: str
    timestamp: float | None = None
    payload: dict = Field(default_factory=dict)

class DeltaSyncRequest(BaseModel):
    base_revision: int = 0
    device_id: str
    mutations: list[DeltaMutationItem] = Field(default_factory=list)

class DeltaSyncResponse(BaseModel):
    success: bool = True
    revision: int
    current_revision: int
    server_time: float
    applied: list[str] = Field(default_factory=list)
    applied_mutations: list[str] = Field(default_factory=list)
    ignored: list[str] = Field(default_factory=list)
    ignored_mutations: list[str] = Field(default_factory=list)
    require_full_sync: bool = False

class DeltaCatchUpResponse(BaseModel):
    success: bool = True
    revision: int
    current_revision: int
    server_time: float
    require_full_sync: bool = False
    events: list[dict] = Field(default_factory=list)

class ForgotPasswordRequest(BaseModel):
    identifier: str

class VerifyResetCodeRequest(BaseModel):
    identifier: str
    code: str

class ResetPasswordRequest(BaseModel):
    reset_token: str
    new_password: str

def _validate_password_policy(password: str) -> None:
    if len(password) < 8:
        raise HTTPException(status_code=400, detail="La password deve contenere almeno 8 caratteri.")
    if len(password) > 128:
        raise HTTPException(status_code=400, detail="La password non può superare i 128 caratteri.")
    if not (re.search(r"[A-Za-z]", password) and re.search(r"[0-9\W_]", password)):
        raise HTTPException(status_code=400, detail="La password deve contenere almeno una lettera e un numero o simbolo.")

def _hash_password(password: str, salt: str = None) -> tuple[str, str]:
    if not salt:
        salt = secrets.token_hex(16)
    pwd_hash = hashlib.pbkdf2_hmac(
        "sha256",
        password.encode("utf-8"),
        salt.encode("utf-8"),
        iterations=100_000
    ).hex()
    return pwd_hash, salt

def _verify_password(password: str, salt: str, expected_hash: str) -> bool:
    pwd_hash, _ = _hash_password(password, salt)
    return hmac.compare_digest(pwd_hash, expected_hash)

def _create_token(user_id: str, device_id: str = "legacy_or_web", device_name: str = "Android Device") -> str:
    payload = {
        "sub": user_id,
        "dev": device_id,
        "iat": int(time.time()),
        "exp": int(time.time()) + (30 * 86400)  # 30 giorni
    }
    if device_id and device_id != "legacy_or_web":
        try:
            with _open_cache_db() as conn:
                now = time.time()
                conn.execute(
                    """
                    INSERT OR IGNORE INTO users (id, username, email, password_hash, salt, account_tier, license_code, created_at, last_login, display_name, avatar_url, bio)
                    VALUES (?, ?, '', '', '', 'free', '', ?, ?, ?, '', '')
                    """,
                    (user_id, user_id, now, now, user_id)
                )
                conn.execute(
                    """
                    INSERT INTO user_devices (id, user_id, device_id, device_name, device_type, app_version, last_active, created_at)
                    VALUES (?, ?, ?, ?, 'android', '1.0.0', ?, ?)
                    ON CONFLICT(user_id, device_id) DO UPDATE SET
                        last_active = excluded.last_active
                    """,
                    (f"{user_id}_{device_id}", user_id, device_id, device_name, now, now)
                )
        except Exception as e:
            logging.debug("Error auto-registering device in _create_token: %s", e)
    return jwt.encode(payload, JWT_SECRET, algorithm=JWT_ALGORITHM)

ACCESS_TOKEN_TTL_SECONDS = 24 * 60 * 60            # token di accesso: 24 ore
REFRESH_TOKEN_TTL_SECONDS = 30 * 24 * 60 * 60      # token di rinnovo: 30 giorni

def _parse_device_name_from_user_agent(ua_string: str | None, default_type: str = "web") -> str:
    """Estrae un nome dispositivo leggibile per l'utente a partire dall'header User-Agent."""
    if not ua_string or not isinstance(ua_string, str) or not ua_string.strip():
        return "Web Browser" if default_type == "web" else "Android Device"
    ua = ua_string.lower()

    # Rilevamento OS
    os_name = ""
    if "windows" in ua:
        os_name = "Windows"
    elif "android" in ua:
        os_name = "Android"
    elif "iphone" in ua or "ipad" in ua or "ipod" in ua:
        os_name = "iOS"
    elif "macintosh" in ua or "mac os" in ua:
        os_name = "macOS"
    elif "linux" in ua:
        os_name = "Linux"

    # Rilevamento Browser (in ordine di specificità)
    browser_name = ""
    if "edg/" in ua or "edge/" in ua:
        browser_name = "Edge"
    elif "opr/" in ua or "opera" in ua:
        browser_name = "Opera"
    elif "chrome/" in ua and "chromium" not in ua:
        browser_name = "Chrome"
    elif "firefox/" in ua:
        browser_name = "Firefox"
    elif "safari/" in ua and "chrome/" not in ua:
        browser_name = "Safari"
    else:
        browser_name = ""

    if browser_name and os_name:
        return f"{browser_name} su {os_name}"
    elif browser_name:
        return f"{browser_name} Web"
    elif os_name:
        return f"Web su {os_name}"
    return "Sonora Web Player" if default_type == "web" else "Android Device"

def _register_device(user_id: str, device_id: str, device_name: str = None, device_type: str = None, user_agent: str = None) -> None:
    """Registra/aggiorna il dispositivo dell'utente in user_devices. Necessario perché i token
    emessi con claim `dev` vengono poi verificati contro questa tabella (revoca istantanea)."""
    if not device_id or str(device_id).strip() in ("", "legacy_or_web"):
        return
    device_id = str(device_id).strip()
    if not device_type:
        device_type = "web" if device_id.startswith("web_") else "android"
    if not device_name or not str(device_name).strip():
        if device_type == "web" or device_id.startswith("web_"):
            device_name = _parse_device_name_from_user_agent(user_agent, default_type="web")
        else:
            device_name = "Android Device"
    else:
        device_name = str(device_name).strip()
    try:
        with _open_cache_db() as conn:
            now = time.time()
            conn.execute(
                """
                INSERT INTO user_devices (id, user_id, device_id, device_name, device_type, app_version, last_active, created_at)
                VALUES (?, ?, ?, ?, ?, '1.0.0', ?, ?)
                ON CONFLICT(user_id, device_id) DO UPDATE SET
                    last_active = excluded.last_active,
                    device_name = excluded.device_name,
                    device_type = excluded.device_type
                """,
                (f"{user_id}_{device_id}", user_id, device_id, device_name, device_type, now, now)
            )
    except Exception as e:
        logging.debug("Error registering device in _register_device: %s", e)

def _generate_auth_token(user_id: str, token_type: str = "access", token_version: int = 1, device_id: str = "legacy_or_web") -> str:
    ttl = ACCESS_TOKEN_TTL_SECONDS if token_type == "access" else REFRESH_TOKEN_TTL_SECONDS
    # NB: la registrazione del dispositivo NON avviene qui. Avviene esplicitamente solo nei
    # flussi di login/registrazione: in questo modo un device revocato non può "resuscitare"
    # semplicemente rinnovando il token (il refresh non lo ri-registra).
    dev = device_id.strip() if (device_id and isinstance(device_id, str) and device_id.strip()) else "legacy_or_web"
    payload = {
        "uid": user_id,
        "typ": token_type,
        "exp": time.time() + ttl,
        "ver": int(token_version),
        "dev": dev,
    }
    raw = json.dumps(payload).encode("utf-8")
    sig = hmac.new(AUTH_TOKEN_SECRET.encode("utf-8"), raw, hashlib.sha256).hexdigest()
    return base64.urlsafe_b64encode(raw).decode("utf-8") + "." + sig

def _verify_auth_token_claims(token: str, expected_type: str = "access") -> tuple[str | None, str]:
    """Verifica un token HMAC e restituisce (user_id, device_id). device_id è 'legacy_or_web'
    per i token emessi prima dell'introduzione del binding dispositivo."""
    try:
        parts = token.strip().split(".")
        if len(parts) != 2:
            return None, "legacy_or_web"
        raw = base64.urlsafe_b64decode(parts[0].encode("utf-8"))
        expected_sig = hmac.new(AUTH_TOKEN_SECRET.encode("utf-8"), raw, hashlib.sha256).hexdigest()
        if not hmac.compare_digest(parts[1], expected_sig):
            return None, "legacy_or_web"
        payload = json.loads(raw.decode("utf-8"))
        if payload.get("exp", 0) < time.time():
            return None, "legacy_or_web"
        # I token emessi prima dell'introduzione dei tipi non hanno "typ": trattati come access.
        if payload.get("typ", "access") != expected_type:
            return None, "legacy_or_web"
        user_id = payload.get("uid")
        if not user_id:
            return None, "legacy_or_web"

        token_ver = payload.get("ver")
        with _open_cache_db() as conn:
            row = conn.execute("SELECT token_version FROM users WHERE id = ?", (user_id,)).fetchone()
            if row is not None:
                current_user_ver = row[0] if row[0] is not None else 1
                # Compatibilita' per vecchi token privi di "ver":
                # accettati se l'utente non ha mai effettuato revoche (current_user_ver == 1)
                if token_ver is None:
                    if current_user_ver != 1:
                        return None, "legacy_or_web"
                else:
                    try:
                        if int(token_ver) != current_user_ver:
                            return None, "legacy_or_web"
                    except (ValueError, TypeError):
                        return None, "legacy_or_web"

        device_id = (payload.get("dev") or "legacy_or_web").strip()
        return user_id, device_id
    except Exception:
        return None, "legacy_or_web"

def _verify_auth_token(token: str, expected_type: str = "access") -> str | None:
    return _verify_auth_token_claims(token, expected_type)[0]


# Rate Limiter dedicati su endpoint sensibili (Token Bucket ad alta efficienza)
_stream_rate_limiter = TokenBucketRateLimiter(capacity=30, refill_rate=1.0)  # burst 30, steady 60 req/min
_audio_proxy_limiter = TokenBucketRateLimiter(capacity=120, refill_rate=3.0)  # burst 120 chunks, steady 180 req/min
_sync_rate_limiter = TokenBucketRateLimiter(capacity=100, refill_rate=2.0)  # burst 100, steady 120 req/min
_party_rate_limiter = TokenBucketRateLimiter(capacity=15, refill_rate=0.5)  # burst 15, steady 30 req/min

# Login: massimo 10 tentativi falliti per username+IP in 15 minuti.
_login_failure_limiter = _RateLimiter(max_events=10, window_seconds=15 * 60)
# Traffico auth generico per IP: 30 richieste al minuto (registrazioni e refresh compresi).
_auth_ip_limiter = _RateLimiter(max_events=30, window_seconds=60)
# Rate limiting anti-bombing invio OTP login via email: max 3 richieste in 15 minuti per user o per IP
_login_otp_email_limiter = _RateLimiter(max_events=3, window_seconds=15 * 60)
# Riscatti licenze per IP: 10 tentativi ogni 15 minuti.
_redeem_limiter = _RateLimiter(max_events=10, window_seconds=15 * 60)

# Blueprint §4.2: Rate Limiting industriale multi-categoria (finestra 30s)
_standard_rate_limiter = _RateLimiter(max_events=100, window_seconds=30)
_search_rate_limiter = TokenBucketRateLimiter(capacity=30, refill_rate=1.0)  # burst 30, steady 60 req/min
_deezer_rate_limiter = TokenBucketRateLimiter(capacity=60, refill_rate=2.0)  # burst 60, steady 120 req/min
_explore_rate_limiter = TokenBucketRateLimiter(capacity=40, refill_rate=1.0)  # burst 40, steady 60 req/min
_player_rate_limiter = _RateLimiter(max_events=50, window_seconds=30)
_playlist_rate_limiter = _RateLimiter(max_events=25, window_seconds=30)

def _get_current_user(request: Request = None, authorization: str | None = Header(None)) -> dict | None:
    auth_header = authorization if isinstance(authorization, str) else None
    if not auth_header:
        if isinstance(request, str):
            auth_header = request
        elif hasattr(request, "headers"):
            auth_header = request.headers.get("Authorization") or request.headers.get("X-User-Token")

    if not auth_header or not auth_header.strip():
        return None

    token = auth_header.strip()
    if token.startswith("Bearer "):
        token = token[7:].strip()
    if not token:
        return None

    user_id = None
    device_id = "legacy_or_web"

    # 1. Prova decodifica JWT (HS256)
    is_jwt = False
    try:
        payload = jwt.decode(token, JWT_SECRET, algorithms=[JWT_ALGORITHM])
        user_id = payload.get("sub") or payload.get("uid")
        device_id = (payload.get("dev") or "legacy_or_web").strip()
        is_jwt = True
    except jwt.ExpiredSignatureError:
        raise HTTPException(status_code=401, detail="Token scaduto")
    except Exception:
        is_jwt = False

    if not is_jwt:
        # 2. Fallback token proprietario HMAC base64 (compatibilità pregressa)
        claims_uid, claims_dev = _verify_auth_token_claims(token)
        if not claims_uid:
            raise HTTPException(status_code=401, detail="Token non valido")
        user_id = claims_uid
        device_id = (claims_dev or "legacy_or_web").strip()

    # 3. Controllo Revoca Istantanea: se il dispositivo è stato cancellato da user_devices, 401
    if device_id and device_id != "legacy_or_web":
        with _open_cache_db() as conn:
            device = conn.execute(
                "SELECT id FROM user_devices WHERE user_id = ? AND device_id = ?",
                (user_id, device_id)
            ).fetchone()
            if not device:
                raise HTTPException(status_code=401, detail="Dispositivo revocato o sessione terminata")

    # 4. Recupero dati utente o fallback per test unitari
    with _open_cache_db() as conn:
        row = conn.execute(
            "SELECT id, username, email, account_tier, license_code, display_name, avatar_url, bio, vip_expiry, vip_last_claim_date FROM users WHERE id = ?",
            (user_id,)
        ).fetchone()
        if row:
            return {
                "id": row[0],
                "user_id": row[0],
                "username": row[1],
                "email": row[2] or "",
                "account_tier": row[3],
                "license_code": row[4] or "",
                "display_name": row[5] or row[1],
                "avatar_url": row[6] or "",
                "bio": (row[7] or "") if len(row) > 7 and row[7] is not None else "",
                "vip_expiry": float(row[8] or 0.0) if len(row) > 8 and row[8] is not None else 0.0,
                "vip_last_claim_date": (row[9] or "") if len(row) > 9 and row[9] is not None else "",
                "device_id": device_id
            }
        else:
            return {
                "id": user_id,
                "user_id": user_id,
                "username": user_id,
                "email": "",
                "account_tier": "free",
                "license_code": "",
                "display_name": user_id,
                "avatar_url": "",
                "bio": "",
                "vip_expiry": 0.0,
                "vip_last_claim_date": "",
                "device_id": device_id
            }

@app.post("/api/auth/register")
def register_user(req: UserRegisterRequest, background_tasks: BackgroundTasks = None, request: Request = None):
    if not _auth_ip_limiter.allow(f"ip:{_client_ip(request)}"):
        raise HTTPException(status_code=429, detail="Troppe richieste. Riprova tra qualche minuto.")

    username = req.username.strip().lower()
    password = req.password  # niente strip: gli spazi fanno parte della password
    email = req.email.strip().lower()
    display_name = req.display_name.strip() or req.username.strip()

    if len(username) < 3 or len(username) > 32:
        logging.warning("[REGISTER 400] Username length invalid: '%s'", username)
        raise HTTPException(status_code=400, detail="Il Nome utente deve contenere tra 3 e 32 caratteri.")
    if not re.match(r"^[a-z0-9_.-]+$", username):
        logging.warning("[REGISTER 400] Username chars invalid: '%s'", username)
        raise HTTPException(status_code=400, detail="Il Nome utente può contenere solo lettere, numeri, punti, trattini o underscore.")
    if not email:
        logging.warning("[REGISTER 400] Email missing for user '%s'", username)
        raise HTTPException(status_code=400, detail="Inserisci un indirizzo email.")
    if "@" not in email or "." not in email:
        logging.warning("[REGISTER 400] Email format invalid: '%s'", email)
        raise HTTPException(status_code=400, detail="Inserisci un indirizzo email valido.")
    try:
        _validate_password_policy(password)
    except HTTPException as pe:
        logging.warning("[REGISTER 400] Password policy rejected: %s", pe.detail)
        raise pe

    now = time.time()
    pwd_hash, salt = _hash_password(password)

    with _open_cache_db() as conn:
        existing_u = conn.execute("SELECT id FROM users WHERE username = ?", (username,)).fetchone()
        if existing_u:
            logging.warning("[REGISTER 400] Username '%s' already exists in users DB", username)
            raise HTTPException(status_code=400, detail="Nome utente già registrato. Accedi con questo account o scegline un altro.")
        existing_e = conn.execute("SELECT id FROM users WHERE email = ?", (email,)).fetchone()
        if existing_e:
            logging.warning("[REGISTER 400] Email '%s' already exists in users DB", email)
            raise HTTPException(status_code=400, detail="Indirizzo email già registrato. Accedi o recupera la password.")

    has_mailer = _mailer_configured()
    if not has_mailer and not _mailer_dev_mode():
        logging.error("[REGISTER 503] Nessun mailer email configurato: registrazione rifiutata per '%s'", username)
        raise HTTPException(status_code=503, detail="Servizio email non configurato: impossibile inviare il codice di verifica. Riprova più tardi.")

    if has_mailer:
        otp_code = f"{secrets.randbelow(900000) + 100000}"
        code_hash, code_salt = _hash_otp(otp_code)
        reg_id = f"preg_{secrets.token_hex(8)}"
        expires_at = now + (15 * 60)

        with _open_cache_db() as conn:
            # Rimuove tentativi scaduti o precedenti per lo stesso username/email
            conn.execute(
                "DELETE FROM pending_registrations WHERE expires_at < ? OR username = ? OR email = ?",
                (now, username, email)
            )
            conn.execute(
                """
                INSERT INTO pending_registrations (id, username, email, display_name, password_hash, salt, code_hash, code_salt, created_at, expires_at, attempts)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
                """,
                (reg_id, username, email, display_name, pwd_hash, salt, code_hash, code_salt, now, expires_at)
            )

        if background_tasks is not None:
            background_tasks.add_task(_send_activation_email_sync, email, username, otp_code)
        else:
            threading.Thread(target=_send_activation_email_sync, args=(email, username, otp_code), daemon=True).start()

        return {
            "success": True,
            "requires_verification": True,
            "username": username,
            "email": email,
            "message": "Ti abbiamo inviato un codice di attivazione a 6 cifre via email. Inseriscilo per completare la registrazione."
        }

    # Fallback esplicito SOLO in SMTP_DEV_MODE (sviluppo locale): account immediato senza OTP.
    logging.getLogger(__name__).warning(
        "[SECURITY WARNING: SMTP DEV MODE ATTIVO] Registrazione senza verifica email per '%s'", username
    )
    user_id = f"user_{secrets.token_hex(8)}"
    with _open_cache_db() as conn:
        conn.execute(
            """
            INSERT INTO users (id, username, email, password_hash, salt, account_tier, license_code, created_at, last_login, display_name, avatar_url)
            VALUES (?, ?, ?, ?, ?, 'free', NULL, ?, ?, ?, '')
            """,
            (user_id, username, email, pwd_hash, salt, now, now, display_name)
        )
    ua = request.headers.get("user-agent") if request else None
    _register_device(user_id, req.device_id, device_name=getattr(req, "device_name", None), user_agent=ua)
    token = _generate_auth_token(user_id, device_id=req.device_id)
    refresh_token = _generate_auth_token(user_id, token_type="refresh", device_id=req.device_id)
    return {
        "success": True,
        "requires_verification": False,
        "token": token,
        "refresh_token": refresh_token,
        "user": {
            "id": user_id,
            "username": username,
            "email": email,
            "account_tier": "free",
            "license_code": "",
            "display_name": display_name,
            "avatar_url": ""
        },
        "message": "Account registrato con successo!"
    }


@app.post("/api/auth/verify-registration")
def verify_registration(req: VerifyRegistrationRequest, request: Request = None):
    if not _auth_ip_limiter.allow(f"ip:{_client_ip(request)}"):
        raise HTTPException(status_code=429, detail="Troppe richieste. Riprova tra qualche minuto.")

    username = (req.username or "").strip().lower()
    code = (req.code or "").strip()

    if not username or not code:
        raise HTTPException(status_code=400, detail="Inserisci nome utente e codice di verifica.")

    now = time.time()
    with _open_cache_db() as conn:
        conn.execute("DELETE FROM pending_registrations WHERE expires_at < ?", (now,))

        row = conn.execute(
            """
            SELECT id, email, display_name, password_hash, salt, code_hash, code_salt, expires_at, attempts
            FROM pending_registrations
            WHERE username = ?
            """,
            (username,)
        ).fetchone()

        if not row:
            raise HTTPException(status_code=400, detail="Nessuna registrazione in sospeso trovata o codice scaduto. Registrati di nuovo.")

        reg_id, email, display_name, pwd_hash, salt, code_hash, code_salt, expires_at, attempts = row

        if now > expires_at:
            conn.execute("DELETE FROM pending_registrations WHERE id = ?", (reg_id,))
            raise HTTPException(status_code=400, detail="Il codice di verifica è scaduto. Richiedine uno nuovo.")

        if attempts >= 5:
            conn.execute("DELETE FROM pending_registrations WHERE id = ?", (reg_id,))
            raise HTTPException(status_code=400, detail="Troppi tentativi errati. La richiesta è stata annullata per sicurezza. Riprova a registrarti.")

        # Verifica codice con confronto a tempo costante
        if not _verify_otp(code, code_salt, code_hash):
            new_attempts = attempts + 1
            if new_attempts >= 5:
                conn.execute("DELETE FROM pending_registrations WHERE id = ?", (reg_id,))
                raise HTTPException(status_code=400, detail="Codice errato. Limite tentativi superato: richiesta annullata.")
            else:
                conn.execute("UPDATE pending_registrations SET attempts = ? WHERE id = ?", (new_attempts, reg_id))
                rem = 5 - new_attempts
                raise HTTPException(status_code=400, detail=f"Codice errato. Tentativi rimasti: {rem}.")

        # Codice verificato con successo! Creazione account definitivo
        user_id = f"user_{secrets.token_hex(8)}"
        conn.execute(
            """
            INSERT INTO users (id, username, email, password_hash, salt, account_tier, license_code, created_at, last_login, display_name, avatar_url)
            VALUES (?, ?, ?, ?, ?, 'free', NULL, ?, ?, ?, '')
            """,
            (user_id, username, email, pwd_hash, salt, now, now, display_name or username)
        )
        conn.execute("DELETE FROM pending_registrations WHERE id = ?", (reg_id,))

    ua = request.headers.get("user-agent") if request else None
    _register_device(user_id, req.device_id, device_name=getattr(req, "device_name", None), user_agent=ua)
    token = _generate_auth_token(user_id, device_id=req.device_id)
    refresh_token = _generate_auth_token(user_id, token_type="refresh", device_id=req.device_id)

    return {
        "success": True,
        "token": token,
        "refresh_token": refresh_token,
        "user": {
            "id": user_id,
            "username": username,
            "email": email,
            "account_tier": "free",
            "license_code": "",
            "display_name": display_name or username,
            "avatar_url": ""
        },
        "message": "Account attivato con successo! Benvenuto in Sonora."
    }


@app.post("/api/auth/resend-registration-code")
def resend_registration_code(req: ResendRegistrationCodeRequest, background_tasks: BackgroundTasks = None, request: Request = None):
    username = (req.username or "").strip().lower()
    if not username:
        raise HTTPException(status_code=400, detail="Nome utente non valido.")

    client_ip = _client_ip(request)
    ip_key = f"resend_reg_ip:{client_ip}"
    if not _auth_ip_limiter.allow(ip_key):
        raise HTTPException(status_code=429, detail="Troppe richieste da questo dispositivo. Attendi un momento.")

    now = time.time()
    with _open_cache_db() as conn:
        row = conn.execute(
            "SELECT id, email, display_name, created_at FROM pending_registrations WHERE username = ?",
            (username,)
        ).fetchone()

        if not row:
            raise HTTPException(status_code=400, detail="Nessuna registrazione in sospeso trovata. Riprova a registrarti.")

        reg_id, email, display_name, created_at = row
        if (now - created_at) < 60:
            diff = int(60 - (now - created_at))
            raise HTTPException(status_code=429, detail=f"Attendi ancora {diff} secondi prima di richiedere un nuovo codice.", headers={"Retry-After": str(diff)})

        new_otp = f"{secrets.randbelow(900000) + 100000}"
        new_hash, new_salt = _hash_otp(new_otp)
        new_expires = now + (15 * 60)

        conn.execute(
            """
            UPDATE pending_registrations
            SET code_hash = ?, code_salt = ?, created_at = ?, expires_at = ?, attempts = 0
            WHERE id = ?
            """,
            (new_hash, new_salt, now, new_expires, reg_id)
        )

    if background_tasks is not None:
        background_tasks.add_task(_send_activation_email_sync, email, username, new_otp)
    else:
        threading.Thread(target=_send_activation_email_sync, args=(email, username, new_otp), daemon=True).start()

    return {
        "success": True,
        "message": "Nuovo codice di attivazione inviato all'indirizzo email."
    }

@app.post("/api/auth/login")
def login_user(req: UserLoginRequest, background_tasks: BackgroundTasks = None, request: Request = None):
    if request is not None and not _auth_ip_limiter.allow(f"ip:{_client_ip(request)}"):
        raise HTTPException(status_code=429, detail="Troppe richieste. Riprova tra qualche minuto.")

    username = req.username.strip().lower()
    password = req.password  # niente strip: gli spazi fanno parte della password

    if not username or not password:
        raise HTTPException(status_code=400, detail="Inserisci username e password.")

    # Il limite sui tentativi falliti per username+IP parte prima della verifica:
    # oltre soglia il login è rifiutato anche con credenziali corrette.
    failure_key = f"login:{username}:{_client_ip(request)}"
    if not _login_failure_limiter.allow(failure_key):
        raise HTTPException(status_code=429, detail="Troppi tentativi di accesso. Riprova tra 15 minuti.")

    with _open_cache_db() as conn:
        row = conn.execute(
            "SELECT id, username, email, password_hash, salt, account_tier, license_code, display_name, avatar_url, token_version FROM users WHERE username = ? OR email = ?",
            (username, username)
        ).fetchone()

        if not row or not _verify_password(password, row[4], row[3]):
            raise HTTPException(status_code=401, detail="Credenziali non valide. Controlla username e password.")

        user_id = row[0]
        db_username = row[1]
        user_email = (row[2] or "").strip().lower()
        account_tier = row[5]
        license_code = row[6] or ""
        display_name = row[7] or row[1]
        avatar_url = row[8] or ""
        token_version = row[9] if len(row) > 9 and row[9] is not None else 1
        now = time.time()

        has_mailer = _mailer_configured()

        if not has_mailer and user_email and not _mailer_dev_mode():
            logging.error("[LOGIN 503] Nessun mailer configurato: 2FA impossibile per '%s'", db_username)
            raise HTTPException(status_code=503, detail="Servizio email non configurato: impossibile inviare il codice di accesso. Riprova più tardi.")

        if has_mailer and user_email:
            # Protezione anti-bombing invio OTP email (max 3 ogni 15 minuti per utente o IP)
            if not _login_otp_email_limiter.allow(f"otp_user:{user_id}"):
                raise HTTPException(status_code=429, detail="Troppe richieste di codice di accesso per questo account. Riprova tra 15 minuti.")
            if request is not None:
                client_ip = _client_ip(request)
                if not _login_otp_email_limiter.allow(f"otp_ip:{client_ip}"):
                    raise HTTPException(status_code=429, detail="Troppe richieste di codice di accesso da questo dispositivo. Riprova tra 15 minuti.")

            # Generazione ticket crittografico ad alta entropia (secrets.token_urlsafe(32))
            login_ticket = secrets.token_urlsafe(32)
            otp_code = f"{secrets.randbelow(900000) + 100000}"
            code_hash, code_salt = _hash_otp(otp_code)
            expires_at = now + (10 * 60)  # 10 minuti di validità

            # Pruning attivo: cancella ticket scaduti o precedenti per questo utente
            conn.execute(
                "DELETE FROM pending_logins WHERE user_id = ? OR expires_at < ?",
                (user_id, now)
            )
            conn.execute(
                """
                INSERT INTO pending_logins (ticket, user_id, username, email, code_hash, code_salt, created_at, expires_at, attempts, last_resend)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)
                """,
                (login_ticket, user_id, db_username, user_email, code_hash, code_salt, now, expires_at, now)
            )

            # Disaccoppiamento asincrono mailer: risposta immediata al client (<80ms)
            logging.warning(f"[2FA-LOGIN] Generato codice OTP per {user_email} (ticket={login_ticket[:8]}...): {otp_code}")
            if background_tasks is not None:
                background_tasks.add_task(_send_login_otp_email_sync, user_email, db_username, otp_code)
            else:
                threading.Thread(target=_send_login_otp_email_sync, args=(user_email, db_username, otp_code), daemon=True).start()

            # Login credenziali riuscite: azzera la finestra dei fallimenti password
            _login_failure_limiter.reset(failure_key)

            return {
                "success": True,
                "requires_2fa": True,
                "login_ticket": login_ticket,
                "email_masked": _mask_email(user_email),
                "username": db_username,
                "message": "Codice di sicurezza inviato all'indirizzo email associato all'account."
            }

        # Fallback diretto (SMTP_DEV_MODE attivo o account privo di email: nessun OTP possibile)
        conn.execute("UPDATE users SET last_login = ? WHERE id = ?", (now, user_id))

        user_data = {
            "id": user_id,
            "username": db_username,
            "email": user_email,
            "account_tier": account_tier,
            "license_code": license_code,
            "display_name": display_name,
            "avatar_url": avatar_url
        }

    # Login riuscito: azzera la finestra dei fallimenti per questa coppia username+IP.
    _login_failure_limiter.reset(failure_key)
    ua = request.headers.get("user-agent") if request else None
    _register_device(user_id, req.device_id, device_name=getattr(req, "device_name", None), user_agent=ua)

    return {
        "success": True,
        "requires_2fa": False,
        "token": _generate_auth_token(user_id, token_version=token_version, device_id=req.device_id),
        "refresh_token": _generate_auth_token(user_id, token_type="refresh", token_version=token_version, device_id=req.device_id),
        "user": user_data,
        "message": "Accesso effettuato con successo!"
    }

@app.post("/api/auth/verify-login")
def verify_login(req: VerifyLoginRequest, request: Request = None):
    if request is not None and not _auth_ip_limiter.allow(f"ip:{_client_ip(request)}"):
        raise HTTPException(status_code=429, detail="Troppe richieste. Riprova tra qualche minuto.")

    ticket = (req.login_ticket or "").strip()
    raw_code = (req.code or req.otp_code or "")
    code = re.sub(r"\D", "", raw_code).strip()

    logging.warning(f"[2FA-VERIFY] Ricevuta richiesta di verifica: ticket='{ticket[:8]}...', raw='{raw_code}', clean='{code}'")

    if not ticket or not code:
        raise HTTPException(status_code=400, detail="Inserisci il codice di verifica a 6 cifre.")

    now = time.time()
    with _open_cache_db() as conn:
        conn.execute("DELETE FROM pending_logins WHERE expires_at < ?", (now,))

        row = conn.execute(
            """
            SELECT ticket, user_id, username, email, code_hash, code_salt, expires_at, attempts
            FROM pending_logins
            WHERE ticket = ?
            """,
            (ticket,)
        ).fetchone()

        if not row:
            raise HTTPException(status_code=400, detail="Sessione di accesso scaduta o non valida. Effettua nuovamente il login.")

        _, user_id, username, email, code_hash, code_salt, expires_at, attempts = row

        if now > expires_at:
            conn.execute("DELETE FROM pending_logins WHERE ticket = ?", (ticket,))
            conn.execute("COMMIT;")
            raise HTTPException(status_code=400, detail="Il codice di sicurezza è scaduto. Richiedine uno nuovo.")

        if attempts >= 5:
            conn.execute("DELETE FROM pending_logins WHERE ticket = ?", (ticket,))
            conn.execute("COMMIT;")
            raise HTTPException(status_code=400, detail="Troppi tentativi errati. Richiesta annullata per sicurezza. Riprova ad accedere.")

        # Verifica codice con confronto a tempo costante
        if not _verify_otp(code, code_salt, code_hash):
            new_attempts = attempts + 1
            if new_attempts >= 5:
                conn.execute("DELETE FROM pending_logins WHERE ticket = ?", (ticket,))
                conn.execute("COMMIT;")
                raise HTTPException(status_code=400, detail="Codice errato. Limite tentativi superato: richiesta annullata.")
            else:
                conn.execute("UPDATE pending_logins SET attempts = ? WHERE ticket = ?", (new_attempts, ticket))
                conn.execute("COMMIT;")
                rem = 5 - new_attempts
                raise HTTPException(status_code=400, detail=f"Codice errato. Tentativi rimasti: {rem}.")

        # Codice verificato con successo! Consumazione ticket monouso
        conn.execute("DELETE FROM pending_logins WHERE ticket = ?", (ticket,))
        conn.execute("UPDATE users SET last_login = ? WHERE id = ?", (now, user_id))

        user_row = conn.execute(
            "SELECT id, username, email, account_tier, license_code, display_name, avatar_url, token_version FROM users WHERE id = ?",
            (user_id,)
        ).fetchone()

        if not user_row:
            raise HTTPException(status_code=404, detail="Utente non trovato.")

        token_version = user_row[7] if len(user_row) > 7 and user_row[7] is not None else 1
        user_data = {
            "id": user_row[0],
            "username": user_row[1],
            "email": user_row[2] or "",
            "account_tier": user_row[3],
            "license_code": user_row[4] or "",
            "display_name": user_row[5] or user_row[1],
            "avatar_url": user_row[6] or ""
        }

    ua = request.headers.get("user-agent") if request else None
    _register_device(user_id, req.device_id, device_name=getattr(req, "device_name", None), user_agent=ua)
    return {
        "success": True,
        "token": _generate_auth_token(user_id, token_version=token_version, device_id=req.device_id),
        "refresh_token": _generate_auth_token(user_id, token_type="refresh", token_version=token_version, device_id=req.device_id),
        "user": user_data,
        "message": "Accesso verificato con successo! Benvenuto in Sonora."
    }

@app.post("/api/auth/resend-login-code")
def resend_login_code(req: ResendLoginCodeRequest, background_tasks: BackgroundTasks = None, request: Request = None):
    ticket = (req.login_ticket or "").strip()
    if not ticket:
        raise HTTPException(status_code=400, detail="Sessione non valida.")

    if request is not None:
        client_ip = _client_ip(request)
        ip_key = f"resend_login_ip:{client_ip}"
        if not _auth_ip_limiter.allow(ip_key):
            raise HTTPException(status_code=429, detail="Troppe richieste da questo dispositivo. Attendi un momento.")

    now = time.time()
    with _open_cache_db() as conn:
        row = conn.execute(
            "SELECT ticket, user_id, username, email, last_resend FROM pending_logins WHERE ticket = ?",
            (ticket,)
        ).fetchone()

        if not row:
            raise HTTPException(status_code=400, detail="Sessione di accesso scaduta o non valida. Effettua nuovamente il login.")

        _, user_id, username, email, last_resend = row

        # Cooldown di 60 secondi
        if (now - last_resend) < 60:
            diff = int(60 - (now - last_resend))
            raise HTTPException(status_code=429, detail=f"Attendi ancora {diff} secondi prima di richiedere un nuovo codice.", headers={"Retry-After": str(diff)})

        # Rate limit anti-bombing
        if not _login_otp_email_limiter.allow(f"otp_user:{user_id}"):
            raise HTTPException(status_code=429, detail="Troppe richieste di codice di sicurezza per questo account. Riprova tra 15 minuti.")
        if request is not None:
            client_ip = _client_ip(request)
            if not _login_otp_email_limiter.allow(f"otp_ip:{client_ip}"):
                raise HTTPException(status_code=429, detail="Troppe richieste di codice di sicurezza per questo account. Riprova tra 15 minuti.")

        new_otp = f"{secrets.randbelow(900000) + 100000}"
        new_hash, new_salt = _hash_otp(new_otp)
        new_expires = now + (10 * 60)

        conn.execute(
            """
            UPDATE pending_logins
            SET code_hash = ?, code_salt = ?, created_at = ?, expires_at = ?, attempts = 0, last_resend = ?
            WHERE ticket = ?
            """,
            (new_hash, new_salt, now, new_expires, now, ticket)
        )

        logging.warning(f"[2FA-RESEND] Generato nuovo codice OTP per {email} (ticket={ticket[:8]}...): {new_otp}")
    if background_tasks is not None:
        background_tasks.add_task(_send_login_otp_email_sync, email, username, new_otp)
    else:
        threading.Thread(target=_send_login_otp_email_sync, args=(email, username, new_otp), daemon=True).start()

    return {
        "success": True,
        "message": "Nuovo codice di sicurezza inviato all'indirizzo email."
    }

@app.post("/api/auth/refresh")
def refresh_auth(req: UserRefreshRequest, request: Request = None):
    if not _auth_ip_limiter.allow(f"ip:{_client_ip(request)}"):
        raise HTTPException(status_code=429, detail="Troppe richieste. Riprova tra qualche minuto.")

    user_id, token_device = _verify_auth_token_claims(req.refresh_token.strip(), expected_type="refresh")
    if not user_id:
        raise HTTPException(status_code=401, detail="Sessione scaduta: effettua di nuovo l'accesso.")

    # Il device autorevole è quello del refresh token. Un dispositivo revocato non può rinnovare;
    # solo i token legacy (privi di claim) vengono agganciati al device al primo refresh.
    if token_device and token_device != "legacy_or_web":
        with _open_cache_db() as conn:
            dev_row = conn.execute(
                "SELECT id FROM user_devices WHERE user_id = ? AND device_id = ?",
                (user_id, token_device),
            ).fetchone()
        if not dev_row:
            raise HTTPException(status_code=401, detail="Dispositivo revocato o sessione terminata")
        bound_device = token_device
    elif req.device_id and req.device_id != "legacy_or_web":
        ua = request.headers.get("user-agent") if request else None
        _register_device(user_id, req.device_id, device_name=getattr(req, "device_name", None), user_agent=ua)
        bound_device = req.device_id
    else:
        bound_device = "legacy_or_web"

    with _open_cache_db() as conn:
        row = conn.execute(
            "SELECT id, username, email, account_tier, license_code, display_name, avatar_url, token_version FROM users WHERE id = ?",
            (user_id,)
        ).fetchone()
        if not row:
            raise HTTPException(status_code=401, detail="Sessione non valida.")
        token_version = row[7] if len(row) > 7 and row[7] is not None else 1
        user_data = {
            "id": row[0],
            "username": row[1],
            "email": row[2] or "",
            "account_tier": row[3],
            "license_code": row[4] or "",
            "display_name": row[5] or row[1],
            "avatar_url": row[6] or ""
        }

    return {
        "success": True,
        "token": _generate_auth_token(user_id, token_version=token_version, device_id=bound_device),
        "refresh_token": _generate_auth_token(user_id, token_type="refresh", token_version=token_version, device_id=bound_device),
        "user": user_data,
        "message": "Sessione rinnovata."
    }

@app.get("/api/auth/me")
def get_current_user_profile(request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Sessione scaduta o non autenticata.")
    return {
        "success": True,
        "user": user
    }

@app.post("/api/auth/logout_all")
def logout_all_sessions(request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Sessione scaduta o non autenticata.")
    with _open_cache_db() as conn:
        conn.execute("UPDATE users SET token_version = coalesce(token_version, 1) + 1 WHERE id = ?", (user["id"],))
    return {
        "success": True,
        "message": "Tutte le sessioni attive su tutti i dispositivi sono state invalidate con successo."
    }

@app.post("/api/auth/redeem_pro")
@app.post("/api/user/redeem_pro")
def redeem_pro_for_user(req: UserRedeemProRequest, request: Request):
    if not _redeem_limiter.allow(f"ip:{_client_ip(request)}"):
        raise HTTPException(status_code=429, detail="Troppi tentativi di riscatto. Riprova tra 15 minuti.")

    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Devi aver effettuato l'accesso per riscattare la licenza sul tuo account.")

    code = req.code.strip().upper()
    if not code:
        raise HTTPException(status_code=400, detail="Inserisci un codice licenza valido.")

    _ensure_master_codes()
    now = time.time()
    user_id = user["id"]

    with _open_cache_db() as conn:
        row = conn.execute("SELECT status, device_id FROM licenses WHERE code = ?", (code,)).fetchone()

        if not row:
            # Nessuna verifica algoritmica né auto-registrazione: il codice deve
            # esistere nel database per essere riscattabile.
            raise HTTPException(status_code=400, detail="Codice licenza non valido o inesistente.")

        status, bound_id = row[0], row[1]
        if status == "MASTER":
            conn.execute("UPDATE users SET account_tier = 'pro', license_code = ? WHERE id = ?", (code, user_id))
            user["account_tier"] = "pro"
            user["license_code"] = code
            return {
                "success": True,
                "user": user,
                "message": "Codice Master riscattato! Il tuo account è ora Sonora Pro a Vita! 👑"
            }

        if status == "REVOKED":
            raise HTTPException(status_code=403, detail="Questo codice è stato revocato.")
        if status == "REDEEMED":
            if bound_id == user_id:
                return {
                    "success": True,
                    "user": user,
                    "message": "Licenza Pro già attiva su questo account."
                }
            raise HTTPException(status_code=403, detail="Questo codice di licenza è già stato utilizzato da un altro account.")

        if status == "AVAILABLE":
            conn.execute(
                "UPDATE licenses SET status = 'REDEEMED', device_id = ?, redeemed_at = ?, note = ? WHERE code = ?",
                (user_id, now, f"Redeemed by {user['username']}", code)
            )
            conn.execute("UPDATE users SET account_tier = 'pro', license_code = ? WHERE id = ?", (code, user_id))
            user["account_tier"] = "pro"
            user["license_code"] = code
            return {
                "success": True,
                "user": user,
                "message": "Congratulazioni! Il tuo account è ora Sonora Pro a Vita! 👑"
            }

    raise HTTPException(status_code=400, detail="Impossibile riscattare la licenza.")

# === SISTEMA DI RECUPERO PASSWORD (EMAIL OTP) ===

def _hash_otp(otp: str, salt: str = None) -> tuple[str, str]:
    if not salt:
        salt = secrets.token_hex(16)
    code_hash = hashlib.pbkdf2_hmac("sha256", otp.encode("utf-8"), salt.encode("utf-8"), iterations=10_000).hex()
    return code_hash, salt

def _verify_otp(otp: str, salt: str, expected_hash: str) -> bool:
    code_hash, _ = _hash_otp(otp, salt)
    return hmac.compare_digest(code_hash, expected_hash)

def _mask_email(email: str) -> str:
    email = email.strip()
    parts = email.split("@")
    if len(parts) != 2:
        return email
    name, domain = parts[0], parts[1]
    if len(name) <= 2:
        masked_name = name[0] + "*"
    else:
        masked_name = name[0] + ("*" * (len(name) - 2)) + name[-1]
    return f"{masked_name}@{domain}"

def _check_and_record_rate_limit(conn, key: str, max_events: int, window_sec: int) -> bool:
    now = time.time()
    threshold = now - window_sec
    conn.execute("DELETE FROM auth_rate_limits WHERE created_at < ?", (now - (window_sec * 2),))
    row = conn.execute("SELECT COUNT(*) FROM auth_rate_limits WHERE key = ? AND created_at > ?", (key, threshold)).fetchone()
    count = row[0] if row else 0
    if count >= max_events:
        return False
    conn.execute("INSERT INTO auth_rate_limits (key, created_at) VALUES (?, ?)", (key, now))
    conn.commit()
    return True

def _load_sonora_logo_bytes() -> bytes | None:
    candidate_paths = [
        os.path.join(os.path.dirname(__file__), "logo.png"),
        "/opt/spotify-backend/logo.png",
        "/var/www/sonora/logo.png",
        "website/logo.png",
        "backend/logo.png"
    ]
    for p in candidate_paths:
        if os.path.isfile(p):
            try:
                with open(p, "rb") as f:
                    return f.read()
            except Exception:
                pass
    return None

_CACHED_LOGO_BYTES: Optional[bytes] = None

def _create_transactional_email(to_email: str, subject: str, text_content: str, html_content: str) -> EmailMessage:
    global _CACHED_LOGO_BYTES
    msg = EmailMessage()
    msg["Subject"] = subject
    msg["From"] = SMTP_FROM
    msg["To"] = to_email
    msg["Date"] = formatdate(localtime=True)
    msg["Auto-Submitted"] = "auto-generated"
    msg["X-Auto-Response-Suppress"] = "All"
    msg["Precedence"] = "bulk"
    msg["Message-ID"] = make_msgid(domain="gmail.com" if "gmail" in (SMTP_HOST or "").lower() else None)

    msg.set_content(text_content)
    msg.add_alternative(html_content, subtype="html")

    if _CACHED_LOGO_BYTES is None:
        _CACHED_LOGO_BYTES = _load_sonora_logo_bytes()

    if _CACHED_LOGO_BYTES:
        try:
            msg.get_payload()[1].add_related(
                _CACHED_LOGO_BYTES,
                maintype="image",
                subtype="png",
                cid="<sonora_logo>"
            )
        except Exception as e:
            logging.debug("Impossibile associare logo CID: %s", e)

    return msg

def _send_smtp_email_sync(to_email: str, username: str, otp_code: str) -> None:
    text_content = f"""Ciao {username},

Hai richiesto il ripristino della password per il tuo account Sonora.

Il tuo codice di verifica temporaneo è:
{otp_code}

Questo codice è valido per 15 minuti ed è strettamente personale.
Se non hai richiesto tu il ripristino, puoi ignorare questo messaggio.

Team Sonora
Obsidian Monolith Pure Sound
"""

    html_content = f"""<!DOCTYPE html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>
    body {{ font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif; background-color: #0A0B0B; color: #FFFFFF; margin: 0; padding: 24px; }}
    .card {{ background-color: #121414; border: 1px solid #262929; border-radius: 18px; max-width: 460px; margin: 0 auto; padding: 36px 28px; box-shadow: 0 12px 40px rgba(0,0,0,0.7); text-align: center; }}
    .logo-img {{ width: 56px; height: 56px; margin: 0 auto 20px auto; display: block; border-radius: 12px; }}
    .title {{ font-size: 20px; font-weight: 700; color: #FFFFFF; text-align: center; margin: 0 0 12px 0; letter-spacing: -0.3px; }}
    .desc {{ font-size: 14px; color: #9CA3AF; line-height: 1.6; text-align: center; margin: 0 0 22px 0; }}
    .desc b {{ color: #FFFFFF; }}
    .otp-box {{ background-color: #080909; border: 1px solid #2E3232; border-radius: 14px; padding: 20px 10px; text-align: center; margin: 22px 0; }}
    .otp-code {{ font-size: 34px; font-weight: 800; letter-spacing: 10px; color: #FFFFFF; font-family: 'SF Mono', Consolas, Menlo, Monaco, monospace; text-indent: 10px; }}
    .note {{ font-size: 12px; color: #6B7280; line-height: 1.5; text-align: center; margin: 0 0 20px 0; }}
    .footer {{ font-size: 11px; color: #4B5563; text-align: center; margin-top: 24px; border-top: 1px solid #1F2323; padding-top: 16px; letter-spacing: 0.5px; }}
  </style>
</head>
<body style="background-color: #0A0B0B; color: #FFFFFF; margin: 0; padding: 24px; font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif;">
  <div class="card" style="background-color: #121414; border: 1px solid #262929; border-radius: 18px; max-width: 460px; margin: 0 auto; padding: 36px 28px; text-align: center;">
    <img src="cid:sonora_logo" alt="Sonora" class="logo-img" width="56" height="56" style="width: 56px; height: 56px; margin: 0 auto 20px auto; display: block; border-radius: 12px;" />
    <h2 class="title" style="font-size: 20px; font-weight: 700; color: #FFFFFF; margin: 0 0 12px 0; letter-spacing: -0.3px;">Codice di Ripristino</h2>
    <p class="desc" style="font-size: 14px; color: #9CA3AF; line-height: 1.6; margin: 0 0 22px 0;">Ciao <b style="color: #FFFFFF;">{username}</b>,<br>inserisci questo codice di sicurezza nell'app per reimpostare la tua password:</p>
    <div class="otp-box" style="background-color: #080909; border: 1px solid #2E3232; border-radius: 14px; padding: 20px 10px; text-align: center; margin: 22px 0;">
      <span class="otp-code" style="font-size: 34px; font-weight: 800; letter-spacing: 10px; color: #FFFFFF; font-family: 'SF Mono', Consolas, Menlo, Monaco, monospace; text-indent: 10px;">{otp_code}</span>
    </div>
    <p class="note" style="font-size: 12px; color: #6B7280; line-height: 1.5; margin: 0 0 20px 0;">Il codice scade tra <b>15 minuti</b> ed è monouso.<br>Se non hai richiesto il ripristino, ignora questa email.</p>
    <div class="footer" style="font-size: 11px; color: #4B5563; margin-top: 24px; border-top: 1px solid #1F2323; padding-top: 16px; letter-spacing: 0.5px;">Sonora Music Client • Obsidian Monolith Pure Sound</div>
  </div>
</body>
</html>"""

    # 1. Priorità: SMTP (nessun vincolo di dominio, spedisce a qualsiasi indirizzo nel mondo)
    if SMTP_HOST and SMTP_USER and SMTP_PASSWORD:
        try:
            msg = _create_transactional_email(
                to_email=to_email,
                subject=f"Sonora — Codice di ripristino: {otp_code}",
                text_content=text_content,
                html_content=html_content
            )

            if SMTP_PORT == 465:
                with smtplib.SMTP_SSL(SMTP_HOST, SMTP_PORT, timeout=10) as server:
                    server.login(SMTP_USER, SMTP_PASSWORD)
                    server.send_message(msg)
            else:
                with smtplib.SMTP(SMTP_HOST, SMTP_PORT, timeout=10) as server:
                    if SMTP_USE_TLS:
                        server.starttls()
                    server.login(SMTP_USER, SMTP_PASSWORD)
                    server.send_message(msg)
            logging.getLogger(__name__).info(f"Email OTP inviata con successo via SMTP a {to_email}")
            return
        except Exception as e:
            logging.getLogger(__name__).error(f"Errore durante l'invio SMTP dell'email a {to_email}: {e}")

    # 2. Fallback: Resend API (porta 443 HTTPS)
    if RESEND_API_KEY:
        try:
            resend_url = "https://api.resend.com/emails"
            headers = {
                "Authorization": f"Bearer {RESEND_API_KEY}",
                "Content-Type": "application/json",
                "User-Agent": "Sonora-Backend/1.0"
            }
            body = {
                "from": RESEND_FROM,
                "to": [to_email],
                "subject": f"Sonora — Codice di ripristino: {otp_code}",
                "text": text_content,
                "html": html_content
            }
            with httpx.Client(timeout=10.0) as client:
                resp = client.post(resend_url, headers=headers, json=body)
                if resp.status_code in (200, 201):
                    logging.getLogger(__name__).info(f"Email OTP inviata con successo via Resend API a {to_email}")
                    return
                else:
                    logging.getLogger(__name__).error(f"Errore Resend API ({resp.status_code}): {resp.text}")
        except Exception as e:
            logging.getLogger(__name__).error(f"Errore durante l'invio via Resend API a {to_email}: {e}")

    # 3. Fallback dev mode / warning
    if not (SMTP_HOST and SMTP_USER and SMTP_PASSWORD) and not RESEND_API_KEY:
        if SMTP_DEV_MODE or SONORA_DEBUG:
            logging.getLogger(__name__).warning(
                f"[SECURITY WARNING: SMTP DEV MODE ATTIVO] Codice OTP per utente '{username}' ({to_email}): {otp_code}"
            )
            return
        logging.getLogger(__name__).error("Impossibile inviare email OTP: nessun mailer configurato.")

def _send_activation_email_sync(to_email: str, username: str, otp_code: str) -> None:
    text_content = f"""Ciao {username},

Benvenuto in Sonora Music!
Il tuo codice di verifica per attivare il tuo account è:
{otp_code}

Questo codice è valido per 15 minuti ed è strettamente personale.
Se non hai richiesto tu la creazione dell'account, ignora questo messaggio.

Team Sonora
Obsidian Monolith Pure Sound
"""

    html_content = f"""<!DOCTYPE html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>
    body {{ font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif; background-color: #0A0B0B; color: #FFFFFF; margin: 0; padding: 24px; }}
    .card {{ background-color: #121414; border: 1px solid #262929; border-radius: 18px; max-width: 460px; margin: 0 auto; padding: 36px 28px; box-shadow: 0 12px 40px rgba(0,0,0,0.7); text-align: center; }}
    .logo-img {{ width: 56px; height: 56px; margin: 0 auto 20px auto; display: block; border-radius: 12px; }}
    .title {{ font-size: 20px; font-weight: 700; color: #FFFFFF; text-align: center; margin: 0 0 12px 0; letter-spacing: -0.3px; }}
    .desc {{ font-size: 14px; color: #9CA3AF; line-height: 1.6; text-align: center; margin: 0 0 22px 0; }}
    .desc b {{ color: #FFFFFF; }}
    .otp-box {{ background-color: #080909; border: 1px solid #2E3232; border-radius: 14px; padding: 20px 10px; text-align: center; margin: 22px 0; }}
    .otp-code {{ font-size: 34px; font-weight: 800; letter-spacing: 10px; color: #FFFFFF; font-family: 'SF Mono', Consolas, Menlo, Monaco, monospace; text-indent: 10px; }}
    .note {{ font-size: 12px; color: #6B7280; line-height: 1.5; text-align: center; margin: 0 0 20px 0; }}
    .footer {{ font-size: 11px; color: #4B5563; text-align: center; margin-top: 24px; border-top: 1px solid #1F2323; padding-top: 16px; letter-spacing: 0.5px; }}
  </style>
</head>
<body style="background-color: #0A0B0B; color: #FFFFFF; margin: 0; padding: 24px; font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif;">
  <div class="card" style="background-color: #121414; border: 1px solid #262929; border-radius: 18px; max-width: 460px; margin: 0 auto; padding: 36px 28px; text-align: center;">
    <img src="cid:sonora_logo" alt="Sonora" class="logo-img" width="56" height="56" style="width: 56px; height: 56px; margin: 0 auto 20px auto; display: block; border-radius: 12px;" />
    <h2 class="title" style="font-size: 20px; font-weight: 700; color: #FFFFFF; margin: 0 0 12px 0; letter-spacing: -0.3px;">Benvenuto in Sonora 🎵</h2>
    <p class="desc" style="font-size: 14px; color: #9CA3AF; line-height: 1.6; margin: 0 0 22px 0;">Ciao <b style="color: #FFFFFF;">{username}</b>,<br>per completare la registrazione e attivare il tuo account, inserisci questo codice di sicurezza nell'app:</p>
    <div class="otp-box" style="background-color: #080909; border: 1px solid #2E3232; border-radius: 14px; padding: 20px 10px; text-align: center; margin: 22px 0;">
      <span class="otp-code" style="font-size: 34px; font-weight: 800; letter-spacing: 10px; color: #FFFFFF; font-family: 'SF Mono', Consolas, Menlo, Monaco, monospace; text-indent: 10px;">{otp_code}</span>
    </div>
    <p class="note" style="font-size: 12px; color: #6B7280; line-height: 1.5; margin: 0 0 20px 0;">Il codice scade tra <b>15 minuti</b> ed è monouso.<br>Se non hai richiesto la registrazione, ignora questa email.</p>
    <div class="footer" style="font-size: 11px; color: #4B5563; margin-top: 24px; border-top: 1px solid #1F2323; padding-top: 16px; letter-spacing: 0.5px;">Sonora Music Client • Obsidian Monolith Pure Sound</div>
  </div>
</body>
</html>"""

    # 1. Priorità: SMTP
    if SMTP_HOST and SMTP_USER and SMTP_PASSWORD:
        try:
            msg = _create_transactional_email(
                to_email=to_email,
                subject=f"Sonora — Codice di attivazione account: {otp_code}",
                text_content=text_content,
                html_content=html_content
            )

            if SMTP_PORT == 465:
                with smtplib.SMTP_SSL(SMTP_HOST, SMTP_PORT, timeout=10) as server:
                    server.login(SMTP_USER, SMTP_PASSWORD)
                    server.send_message(msg)
            else:
                with smtplib.SMTP(SMTP_HOST, SMTP_PORT, timeout=10) as server:
                    if SMTP_USE_TLS:
                        server.starttls()
                    server.login(SMTP_USER, SMTP_PASSWORD)
                    server.send_message(msg)
            logging.getLogger(__name__).info(f"Email attivazione inviata con successo via SMTP a {to_email}")
            return
        except Exception as e:
            logging.getLogger(__name__).error(f"Errore durante l'invio SMTP dell'email di attivazione a {to_email}: {e}")

    # 2. Fallback: Resend API
    if RESEND_API_KEY:
        try:
            resend_url = "https://api.resend.com/emails"
            headers = {
                "Authorization": f"Bearer {RESEND_API_KEY}",
                "Content-Type": "application/json",
                "User-Agent": "Sonora-Backend/1.0"
            }
            body = {
                "from": RESEND_FROM,
                "to": [to_email],
                "subject": f"Sonora — Codice di attivazione account: {otp_code}",
                "text": text_content,
                "html": html_content
            }
            with httpx.Client(timeout=10.0) as client:
                resp = client.post(resend_url, headers=headers, json=body)
                if resp.status_code in (200, 201):
                    logging.getLogger(__name__).info(f"Email attivazione inviata con successo via Resend API a {to_email}")
                    return
                else:
                    logging.getLogger(__name__).error(f"Errore Resend API attivazione ({resp.status_code}): {resp.text}")
        except Exception as e:
            logging.getLogger(__name__).error(f"Errore durante l'invio via Resend API attivazione a {to_email}: {e}")

    # 3. Fallback dev mode
    if not (SMTP_HOST and SMTP_USER and SMTP_PASSWORD) and not RESEND_API_KEY:
        if SMTP_DEV_MODE or SONORA_DEBUG:
            logging.getLogger(__name__).warning(
                f"[SECURITY WARNING: SMTP DEV MODE ATTIVO] Codice attivazione per utente '{username}' ({to_email}): {otp_code}"
            )

def _send_login_otp_email_sync(to_email: str, username: str, otp_code: str) -> None:
    text_content = f"""Ciao {username},

Hai richiesto di accedere al tuo account Sonora.
Il tuo codice di sicurezza a due fattori (2FA) è:
{otp_code}

Questo codice è valido per 10 minuti ed è strettamente personale.
Se non hai tentato tu l'accesso, modifica immediatamente la tua password.

Team Sonora
Obsidian Monolith Pure Sound
"""

    html_content = f"""<!DOCTYPE html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>
    body {{ font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif; background-color: #0A0B0B; color: #FFFFFF; margin: 0; padding: 24px; }}
    .card {{ background-color: #121414; border: 1px solid #262929; border-radius: 18px; max-width: 460px; margin: 0 auto; padding: 36px 28px; box-shadow: 0 12px 40px rgba(0,0,0,0.7); text-align: center; }}
    .logo-img {{ width: 56px; height: 56px; margin: 0 auto 20px auto; display: block; border-radius: 12px; }}
    .title {{ font-size: 20px; font-weight: 700; color: #FFFFFF; text-align: center; margin: 0 0 12px 0; letter-spacing: -0.3px; }}
    .desc {{ font-size: 14px; color: #9CA3AF; line-height: 1.6; text-align: center; margin: 0 0 22px 0; }}
    .desc b {{ color: #FFFFFF; }}
    .otp-box {{ background-color: #080909; border: 1px solid #2E3232; border-radius: 14px; padding: 20px 10px; text-align: center; margin: 22px 0; }}
    .otp-code {{ font-size: 34px; font-weight: 800; letter-spacing: 10px; color: #FFFFFF; font-family: 'SF Mono', Consolas, Menlo, Monaco, monospace; text-indent: 10px; }}
    .note {{ font-size: 12px; color: #6B7280; line-height: 1.5; text-align: center; margin: 0 0 20px 0; }}
    .footer {{ font-size: 11px; color: #4B5563; text-align: center; margin-top: 24px; border-top: 1px solid #1F2323; padding-top: 16px; letter-spacing: 0.5px; }}
  </style>
</head>
<body style="background-color: #0A0B0B; color: #FFFFFF; margin: 0; padding: 24px; font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif;">
  <div class="card" style="background-color: #121414; border: 1px solid #262929; border-radius: 18px; max-width: 460px; margin: 0 auto; padding: 36px 28px; text-align: center;">
    <img src="cid:sonora_logo" alt="Sonora" class="logo-img" width="56" height="56" style="width: 56px; height: 56px; margin: 0 auto 20px auto; display: block; border-radius: 12px;" />
    <h2 class="title" style="font-size: 20px; font-weight: 700; color: #FFFFFF; margin: 0 0 12px 0; letter-spacing: -0.3px;">Verifica Accesso 🔐</h2>
    <p class="desc" style="font-size: 14px; color: #9CA3AF; line-height: 1.6; margin: 0 0 22px 0;">Ciao <b style="color: #FFFFFF;">{username}</b>,<br>è stato richiesto l'accesso al tuo account Sonora. Inserisci questo codice per confermare la tua identità:</p>
    <div class="otp-box" style="background-color: #080909; border: 1px solid #2E3232; border-radius: 14px; padding: 20px 10px; text-align: center; margin: 22px 0;">
      <span class="otp-code" style="font-size: 34px; font-weight: 800; letter-spacing: 10px; color: #FFFFFF; font-family: 'SF Mono', Consolas, Menlo, Monaco, monospace; text-indent: 10px;">{otp_code}</span>
    </div>
    <p class="note" style="font-size: 12px; color: #6B7280; line-height: 1.5; margin: 0 0 20px 0;">Il codice scade tra <b>10 minuti</b> ed è monouso.<br>Se non hai tentato tu l'accesso, modifica immediatamente la tua password.</p>
    <div class="footer" style="font-size: 11px; color: #4B5563; margin-top: 24px; border-top: 1px solid #1F2323; padding-top: 16px; letter-spacing: 0.5px;">Sonora Music Client • Obsidian Monolith Pure Sound</div>
  </div>
</body>
</html>"""

    # Se un mailer reale è configurato si invia davvero; il fallback dev-mode (log nei
    # journal) è gestito in fondo alla funzione e solo quando NON esiste un mailer reale.
    # 1. Priorità: SMTP
    if SMTP_HOST and SMTP_USER and SMTP_PASSWORD:
        try:
            msg = _create_transactional_email(
                to_email=to_email,
                subject=f"Sonora — Codice di accesso: {otp_code}",
                text_content=text_content,
                html_content=html_content
            )

            if SMTP_PORT == 465:
                with smtplib.SMTP_SSL(SMTP_HOST, SMTP_PORT, timeout=10) as server:
                    server.login(SMTP_USER, SMTP_PASSWORD)
                    server.send_message(msg)
            else:
                with smtplib.SMTP(SMTP_HOST, SMTP_PORT, timeout=10) as server:
                    if SMTP_USE_TLS:
                        server.starttls()
                    server.login(SMTP_USER, SMTP_PASSWORD)
                    server.send_message(msg)
            logging.getLogger(__name__).info(f"Email 2FA inviata con successo via SMTP a {to_email}")
            return
        except Exception as e:
            logging.getLogger(__name__).error(f"Errore durante l'invio SMTP dell'email 2FA a {to_email}: {e}")

    # 2. Fallback: Resend API
    if RESEND_API_KEY:
        try:
            resend_url = "https://api.resend.com/emails"
            headers = {
                "Authorization": f"Bearer {RESEND_API_KEY}",
                "Content-Type": "application/json",
                "User-Agent": "Sonora-Backend/1.0"
            }
            body = {
                "from": RESEND_FROM,
                "to": [to_email],
                "subject": f"Sonora — Codice di accesso: {otp_code}",
                "text": text_content,
                "html": html_content
            }
            with httpx.Client(timeout=10.0) as client:
                resp = client.post(resend_url, headers=headers, json=body)
                if resp.status_code in (200, 201):
                    logging.getLogger(__name__).info(f"Email 2FA inviata con successo via Resend API a {to_email}")
                    return
                else:
                    logging.getLogger(__name__).error(f"Errore Resend API 2FA ({resp.status_code}): {resp.text}")
        except Exception as e:
            logging.getLogger(__name__).error(f"Errore durante l'invio via Resend API 2FA a {to_email}: {e}")

    # 3. Fallback dev mode
    if not (SMTP_HOST and SMTP_USER and SMTP_PASSWORD) and not RESEND_API_KEY:
        if SMTP_DEV_MODE or SONORA_DEBUG:
            logging.getLogger(__name__).warning(
                f"[SECURITY WARNING: SMTP DEV MODE ATTIVO] Codice 2FA per utente '{username}' ({to_email}): {otp_code}"
            )

@app.post("/api/auth/forgot-password")
def forgot_password_endpoint(req: ForgotPasswordRequest, background_tasks: BackgroundTasks, request: Request = None):
    # 1. Verifica disponibilità Resend API, SMTP o DEV_MODE
    has_mailer = bool(RESEND_API_KEY or (SMTP_HOST and SMTP_USER and SMTP_PASSWORD) or SMTP_DEV_MODE or SONORA_DEBUG)
    if not has_mailer:
        raise HTTPException(
            status_code=503,
            detail="Servizio email di ripristino non configurato sul server. Contatta l'amministratore."
        )

    # 2. Normalizzazione dell'identificativo
    raw_identifier = (req.identifier or "").strip()
    if not raw_identifier:
        raise HTTPException(status_code=400, detail="Inserisci username o indirizzo email.")
    normalized = raw_identifier.lower()

    # 3. Rate-Limiting persistente su SQLite con HMAC anonimizzato
    target_key = hmac.new(
        AUTH_TOKEN_SECRET.encode("utf-8"),
        f"rate_limit:target:{normalized}".encode("utf-8"),
        hashlib.sha256
    ).hexdigest()
    client_ip = _client_ip(request)
    ip_key = hmac.new(
        AUTH_TOKEN_SECRET.encode("utf-8"),
        f"rate_limit:ip:{client_ip}".encode("utf-8"),
        hashlib.sha256
    ).hexdigest()

    now = time.time()
    with _open_cache_db() as conn:
        # Lazy cleanup di record scaduti o usati da più di 24 ore
        conn.execute("DELETE FROM password_resets WHERE expires_at < ? OR (used = 1 AND created_at < ?)", (now - 86400, now - 86400))

        if not _check_and_record_rate_limit(conn, ip_key, max_events=10, window_sec=900):
            raise HTTPException(status_code=429, detail="Troppi tentativi da questo dispositivo. Riprova tra 15 minuti.")
        if not _check_and_record_rate_limit(conn, target_key, max_events=3, window_sec=900):
            raise HTTPException(status_code=429, detail="Troppe richieste per questo account. Riprova tra 15 minuti.")

        # Ricerca account per username o email
        row = conn.execute(
            "SELECT id, username, email FROM users WHERE username = ? OR email = ?",
            (normalized, normalized)
        ).fetchone()

        if row and row[2]:
            user_id, username, email = row[0], row[1], row[2].strip()
            # Invalida immediatamente qualsiasi OTP precedente ancora attivo (Single Active OTP)
            conn.execute("UPDATE password_resets SET used = 1 WHERE user_id = ? AND used = 0", (user_id,))

            otp_code = f"{secrets.randbelow(900000) + 100000}"
            code_hash, salt = _hash_otp(otp_code)
            reset_id = f"rst_{secrets.token_hex(8)}"
            expires_at = now + (15 * 60)

            conn.execute(
                """
                INSERT INTO password_resets (id, user_id, email, code_hash, salt, created_at, expires_at, attempts, used, reset_token_hash, reset_token_expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 0, 0, NULL, NULL)
                """,
                (reset_id, user_id, email, code_hash, salt, now, expires_at)
            )

            # Invio email asincrono tramite BackgroundTasks
            background_tasks.add_task(_send_smtp_email_sync, email, username, otp_code)
        else:
            # Utente inesistente: calcolo PBKDF2 fittizio per normalizzare i tempi CPU ed evitare attacchi temporali
            _hash_password("dummy_password_timing_normalization")

    # Anti-Enumeration: risposta sempre generica e identica
    return {
        "success": True,
        "message": "Se l'account esiste, abbiamo inviato un codice di ripristino all'indirizzo email associato."
    }

@app.post("/api/auth/verify-reset-code")
def verify_reset_code_endpoint(req: VerifyResetCodeRequest):
    raw_identifier = (req.identifier or "").strip()
    code = (req.code or "").strip()
    if not raw_identifier or not code:
        raise HTTPException(status_code=400, detail="Inserisci l'identificativo e il codice di verifica.")
    normalized = raw_identifier.lower()

    now = time.time()
    with _open_cache_db() as conn:
        user_row = conn.execute(
            "SELECT id, username, email, token_version FROM users WHERE username = ? OR email = ?",
            (normalized, normalized)
        ).fetchone()

        if not user_row:
            raise HTTPException(status_code=400, detail="Codice non valido o scaduto.")

        user_id, username, email, token_version = user_row[0], user_row[1], user_row[2], user_row[3] or 1

        reset_row = conn.execute(
            """
            SELECT id, code_hash, salt, expires_at, attempts
            FROM password_resets
            WHERE user_id = ? AND used = 0
            ORDER BY created_at DESC LIMIT 1
            """,
            (user_id,)
        ).fetchone()

        if not reset_row:
            raise HTTPException(status_code=400, detail="Nessun codice attivo trovato. Richiedi un nuovo codice.")

        reset_id, code_hash, salt, expires_at, attempts = reset_row

        if now > expires_at:
            conn.execute("UPDATE password_resets SET used = 1 WHERE id = ?", (reset_id,))
            conn.commit()
            raise HTTPException(status_code=400, detail="Il codice è scaduto. Richiedine uno nuovo.")

        if attempts >= 5:
            conn.execute("UPDATE password_resets SET used = 1 WHERE id = ?", (reset_id,))
            conn.commit()
            raise HTTPException(status_code=400, detail="Troppi tentativi errati. Il codice è stato bloccato. Richiedine uno nuovo.")

        if not _verify_otp(code, salt, code_hash):
            new_attempts = attempts + 1
            if new_attempts >= 5:
                conn.execute("UPDATE password_resets SET attempts = ?, used = 1 WHERE id = ?", (new_attempts, reset_id))
                conn.commit()
                raise HTTPException(status_code=400, detail="Codice errato. Limite massimo di tentativi raggiunto: il codice è stato bloccato.")
            else:
                conn.execute("UPDATE password_resets SET attempts = ? WHERE id = ?", (new_attempts, reset_id))
                conn.commit()
                rem = 5 - new_attempts
                raise HTTPException(status_code=400, detail=f"Codice errato. Tentativi rimasti: {rem}.")

        # Codice verificato con successo!
        reset_payload = {
            "uid": user_id,
            "typ": "reset",
            "exp": now + 600,
            "ver": int(token_version)
        }
        raw = json.dumps(reset_payload).encode("utf-8")
        sig = hmac.new(AUTH_TOKEN_SECRET.encode("utf-8"), raw, hashlib.sha256).hexdigest()
        reset_token = base64.urlsafe_b64encode(raw).decode("utf-8") + "." + sig

        token_hash = hashlib.sha256(reset_token.encode("utf-8")).hexdigest()
        conn.execute(
            "UPDATE password_resets SET reset_token_hash = ?, reset_token_expires_at = ? WHERE id = ?",
            (token_hash, now + 600, reset_id)
        )

        return {
            "success": True,
            "reset_token": reset_token,
            "masked_email": _mask_email(email),
            "username": username,
            "message": "Codice verificato con successo!"
        }

@app.post("/api/auth/reset-password")
def reset_password_endpoint(req: ResetPasswordRequest):
    reset_token = (req.reset_token or "").strip()
    new_password = req.new_password

    if not reset_token or not new_password:
        raise HTTPException(status_code=400, detail="Dati incompleti per il ripristino password.")

    # 1. Validazione policy password (minimo 8 caratteri con complessità)
    _validate_password_policy(new_password)

    # 2. Verifica token crittografico
    try:
        parts = reset_token.split(".")
        if len(parts) != 2:
            raise ValueError()
        raw = base64.urlsafe_b64decode(parts[0].encode("utf-8"))
        expected_sig = hmac.new(AUTH_TOKEN_SECRET.encode("utf-8"), raw, hashlib.sha256).hexdigest()
        if not hmac.compare_digest(parts[1], expected_sig):
            raise HTTPException(status_code=401, detail="Token di ripristino non valido o alterato.")
        payload = json.loads(raw.decode("utf-8"))
    except HTTPException:
        raise
    except Exception:
        raise HTTPException(status_code=401, detail="Token di ripristino non valido o formato non corretto.")

    if payload.get("typ") != "reset":
        raise HTTPException(status_code=401, detail="Tipo di token non valido.")

    now = time.time()
    if payload.get("exp", 0) < now:
        raise HTTPException(status_code=401, detail="Il token di ripristino è scaduto. Ripeti la procedura.")

    user_id = payload.get("uid")
    token_ver = payload.get("ver")
    if not user_id:
        raise HTTPException(status_code=401, detail="Token non associato ad alcun utente.")

    token_hash = hashlib.sha256(reset_token.encode("utf-8")).hexdigest()

    with _open_cache_db() as conn:
        reset_row = conn.execute(
            """
            SELECT id, used, reset_token_expires_at
            FROM password_resets
            WHERE user_id = ? AND reset_token_hash = ?
            """,
            (user_id, token_hash)
        ).fetchone()

        if not reset_row:
            raise HTTPException(status_code=401, detail="Token di ripristino non riconosciuto o non valido.")

        reset_id, used, reset_exp = reset_row
        if used != 0:
            raise HTTPException(status_code=401, detail="Questo token di ripristino è già stato utilizzato.")
        if reset_exp and reset_exp < now:
            raise HTTPException(status_code=401, detail="Token di ripristino scaduto.")

        user_row = conn.execute("SELECT token_version FROM users WHERE id = ?", (user_id,)).fetchone()
        if not user_row:
            raise HTTPException(status_code=404, detail="Utente non trovato.")
        current_user_ver = user_row[0] or 1
        if token_ver is not None and int(token_ver) != current_user_ver:
            raise HTTPException(status_code=401, detail="Sessione di sicurezza revocata. Richiedi un nuovo codice.")

        new_hash, new_salt = _hash_password(new_password)
        new_token_version = current_user_ver + 1

        conn.execute(
            """
            UPDATE users
            SET password_hash = ?, salt = ?, token_version = ?
            WHERE id = ?
            """,
            (new_hash, new_salt, new_token_version, user_id)
        )

        conn.execute("UPDATE password_resets SET used = 1 WHERE user_id = ?", (user_id,))

    return {
        "success": True,
        "message": "Password reimpostata con successo! Ora puoi effettuare l'accesso con la nuova password."
    }

def _merge_listening_stats(cloud_json: str | None, in_json: str | None) -> str:
    """
    Esegue il deep-merge idempotente per le statistiche d'ascolto (Sonora Wrapped).
    Trade-off documentato: l'uso di max(cloud, local) risolve l'idempotenza ed evita
    moltiplicazioni esponenziali ad ogni sync multi-dispositivo; in caso di ascolti
    completamente offline e concorrenti su più dispositivi, il massimo funge da lower-bound conservativo.
    Garantisce inoltre consistenza matematica tra contatori globali e somme delle singole tracce/giorni.
    """
    c = {}
    i = {}
    if cloud_json and cloud_json.strip() not in ("", "{}", "null"):
        try:
            parsed = json.loads(cloud_json)
            if isinstance(parsed, dict):
                c = parsed
        except Exception:
            c = {}
    if in_json and in_json.strip() not in ("", "{}", "null"):
        try:
            parsed = json.loads(in_json)
            if isinstance(parsed, dict):
                i = parsed
        except Exception:
            i = {}

    if not c and not i:
        return "{}"
    if not c:
        return json.dumps(i)
    if not i:
        return json.dumps(c)

    # 1. Merge tracce
    c_tracks = c.get("tracks") if isinstance(c.get("tracks"), dict) else {}
    i_tracks = i.get("tracks") if isinstance(i.get("tracks"), dict) else {}
    merged_tracks = {}
    all_track_ids = set(c_tracks.keys()) | set(i_tracks.keys())

    for tid in all_track_ids:
        c_stat = c_tracks.get(tid) if isinstance(c_tracks.get(tid), dict) else {}
        i_stat = i_tracks.get(tid) if isinstance(i_tracks.get(tid), dict) else {}

        # Merge metadati traccia
        c_track = c_stat.get("track") if isinstance(c_stat.get("track"), dict) else {}
        i_track = i_stat.get("track") if isinstance(i_stat.get("track"), dict) else {}
        base_track = dict(c_track)
        for k, v in i_track.items():
            if v:
                base_track[k] = v

        merged_tracks[tid] = {
            "track": base_track,
            "playCount": max(int(c_stat.get("playCount", 0) or 0), int(i_stat.get("playCount", 0) or 0)),
            "listenedSeconds": max(int(c_stat.get("listenedSeconds", 0) or 0), int(i_stat.get("listenedSeconds", 0) or 0)),
            "lastPlayedAt": max(int(c_stat.get("lastPlayedAt", 0) or 0), int(i_stat.get("lastPlayedAt", 0) or 0)),
        }

    # 2. Merge giorni (yyyy-MM-dd)
    c_days = c.get("days") if isinstance(c.get("days"), dict) else {}
    i_days = i.get("days") if isinstance(i.get("days"), dict) else {}
    merged_days = {}
    all_days = set(c_days.keys()) | set(i_days.keys())

    for day in all_days:
        c_day = c_days.get(day) if isinstance(c_days.get(day), dict) else {}
        i_day = i_days.get(day) if isinstance(i_days.get(day), dict) else {}
        merged_days[day] = {
            "day": day,
            "listenedSeconds": max(int(c_day.get("listenedSeconds", 0) or 0), int(i_day.get("listenedSeconds", 0) or 0)),
            "playCount": max(int(c_day.get("playCount", 0) or 0), int(i_day.get("playCount", 0) or 0)),
        }

    # 3. Consistenza tra totali e somme parziali
    sum_track_plays = sum(t["playCount"] for t in merged_tracks.values())
    sum_day_plays = sum(d["playCount"] for d in merged_days.values())
    merged_total_plays = max(
        int(c.get("totalPlays", 0) or 0),
        int(i.get("totalPlays", 0) or 0),
        sum_track_plays,
        sum_day_plays
    )

    sum_track_seconds = sum(t["listenedSeconds"] for t in merged_tracks.values())
    sum_day_seconds = sum(d["listenedSeconds"] for d in merged_days.values())
    merged_total_seconds = max(
        int(c.get("totalListeningSeconds", 0) or 0),
        int(i.get("totalListeningSeconds", 0) or 0),
        sum_track_seconds,
        sum_day_seconds
    )

    return json.dumps({
        "totalListeningSeconds": merged_total_seconds,
        "totalPlays": merged_total_plays,
        "tracks": merged_tracks,
        "days": merged_days,
    })

MAX_SYNC_LIBRARY_CHARS = 2_000_000

@app.post("/api/user/sync_library")
def sync_user_library(
    payload: SyncLibraryPayload,
    request: Request = None,
    current_user: dict = Depends(_get_current_user)
):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    user_id = user.get("user_id") or user.get("id")
    if request:
        _enforce_rate_limit(request, _sync_rate_limiter, "sync", custom_key=f"sync:{user_id}", detail="Troppe richieste di sincronizzazione. Rallenta.")

    if (payload.playlists_json and len(payload.playlists_json) > MAX_SYNC_LIBRARY_CHARS) or \
       (payload.liked_tracks_json and len(payload.liked_tracks_json) > MAX_SYNC_LIBRARY_CHARS) or \
       (payload.recently_played_json and len(payload.recently_played_json) > MAX_SYNC_LIBRARY_CHARS):
        raise HTTPException(status_code=413, detail="Libreria troppo grande per la sincronizzazione cloud.")

    server_time = time.time()
    purge_threshold = server_time - (30 * 86400)  # TTL 30 giorni

    # Parsing liste in ingresso (supporta sia array diretti che stringhe JSON)
    def parse_input_list(direct_val, json_val):
        if direct_val:
            return {item["id"]: item for item in direct_val if isinstance(item, dict) and "id" in item}
        if json_val:
            try:
                parsed = json.loads(json_val)
                if isinstance(parsed, list):
                    return {item["id"]: item for item in parsed if isinstance(item, dict) and "id" in item}
            except Exception:
                pass
        return {}

    in_liked = parse_input_list(payload.liked_tracks, payload.liked_tracks_json)
    in_playlists = parse_input_list(payload.playlists, payload.playlists_json)
    in_artists = parse_input_list(payload.followed_artists, payload.followed_artists_json)
    in_albums = parse_input_list(payload.saved_albums, payload.saved_albums_json)

    # Delezioni in ingresso + revoche esplicite (re-add)
    in_deletions = {}
    in_revocations = set()
    if payload.deleted_items:
        for d in payload.deleted_items:
            if isinstance(d, dict) and "id" in d:
                if d.get("revoked"):
                    in_revocations.add(d["id"])
                else:
                    in_deletions[d["id"]] = d.get("deleted_at", server_time)
    elif payload.deleted_items_json:
        try:
            parsed = json.loads(payload.deleted_items_json)
            if isinstance(parsed, list):
                for d in parsed:
                    if isinstance(d, dict) and "id" in d:
                        if d.get("revoked"):
                            in_revocations.add(d["id"])
                        else:
                            in_deletions[d["id"]] = d.get("deleted_at", server_time)
        except Exception:
            pass

    with get_db_connection() as conn:
        conn.execute("BEGIN IMMEDIATE")

        # Assicura esistenza utente per foreign keys
        conn.execute(
            """
            INSERT OR IGNORE INTO users (id, username, email, password_hash, salt, account_tier, license_code, created_at, last_login, display_name, avatar_url, bio)
            VALUES (?, ?, '', '', '', 'free', '', ?, ?, ?, '', '')
            """,
            (user_id, user.get("username", user_id), server_time, server_time, user.get("display_name", user_id))
        )

        # Registra o aggiorna il dispositivo attivo
        dev_info = payload.device_info or {}
        device_id = payload.device_id or dev_info.get("device_id") or user.get("device_id") or "unknown_device"
        if device_id and device_id != "legacy_or_web":
            dev_name = dev_info.get("device_name", f"Android Device ({device_id[:6]})")
            dev_type = dev_info.get("device_type", "android")
            app_ver = dev_info.get("app_version", "1.0.0")
            ip_addr = _client_ip(request) if request else ""
            conn.execute(
                """
                INSERT INTO user_devices (id, user_id, device_id, device_name, device_type, app_version, ip_address, last_active, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(user_id, device_id) DO UPDATE SET
                    last_active = excluded.last_active,
                    device_name = excluded.device_name,
                    device_type = excluded.device_type,
                    app_version = excluded.app_version,
                    ip_address = CASE WHEN excluded.ip_address != '' THEN excluded.ip_address ELSE user_devices.ip_address END
                """,
                (f"{user_id}_{device_id}", user_id, device_id, dev_name, dev_type, app_ver, ip_addr, server_time, server_time)
            )

        # 1. Lettura dello stato persistito
        row = conn.execute(
            "SELECT liked_tracks_json, playlists_json, recently_played_json, followed_artists_json, saved_albums_json, deleted_items_json, revision, listening_stats_json FROM user_cloud_libraries WHERE user_id = ?",
            (user_id,)
        ).fetchone()

        curr_rev = int(row[6]) if (row and len(row) > 6 and row[6] is not None) else 0
        from_revision = curr_rev
        new_revision = curr_rev + 1

        cloud_liked = {}
        cloud_playlists = {}
        cloud_artists = {}
        cloud_albums = {}
        cloud_deletions = {}
        existing_recently_played = "[]"
        existing_listening_stats = "{}"

        if row:
            cloud_liked = {t["id"]: t for t in json.loads(row[0] or "[]") if isinstance(t, dict) and "id" in t}
            cloud_playlists = {p["id"]: p for p in json.loads(row[1] or "[]") if isinstance(p, dict) and "id" in p}
            existing_recently_played = row[2] or "[]"
            cloud_artists = {a["id"]: a for a in json.loads(row[3] or "[]") if isinstance(a, dict) and "id" in a}
            cloud_albums = {al["id"]: al for al in json.loads(row[4] or "[]") if isinstance(al, dict) and "id" in al}
            cloud_deletions = {d["id"]: d.get("deleted_at", 0) for d in json.loads(row[5] or "[]") if isinstance(d, dict) and "id" in d}
            existing_listening_stats = row[7] if len(row) > 7 and row[7] else "{}"

        # 1. Unione e Purgatura Tombstones (TTL 30 giorni)
        merged_deletions = {**cloud_deletions, **in_deletions}
        active_tombstones = {}
        for item_id, del_time in merged_deletions.items():
            del_val = float(del_time) if del_time is not None else server_time
            # Test / mock relative timestamps (< 1e9) sono sempre considerati attivi
            if del_val < 1_000_000_000:
                active_tombstones[item_id] = del_val
            else:
                del_sec = del_val / 1000.0 if del_val > 10_000_000_000 else del_val
                if del_sec >= purge_threshold:
                    active_tombstones[item_id] = del_val

        # 1b. Revoche esplicite (`revoked: true`): il client ha ri-aggiunto l'elemento,
        # quindi il tombstone (anche se ancora in cloud_deletions) deve essere rimosso
        # prima del merge. Altrimenti il server lo conserverebbe fino al TTL e il
        # re-add verrebbe ri-annullato al sync successivo.
        for rid in in_revocations:
            merged_deletions.pop(rid, None)
            active_tombstones.pop(rid, None)
            cloud_deletions.pop(rid, None)

        def _extract_item_ts(item):
            if not isinstance(item, dict):
                return 0.0
            for k in ("updated_at", "updatedAt", "created_at", "createdAt", "added_at", "addedAt"):
                val = item.get(k)
                if val is not None:
                    try:
                        f = float(val)
                        if f > 0:
                            return f / 1000.0 if f > 10_000_000_000 else f
                    except (ValueError, TypeError):
                        pass
            return 0.0

        # 2. Smart Merge Set-Union con rispetto tombstones e deep merge tracce playlist
        def merge_collection(cloud_col, local_col):
            merged = {**cloud_col, **local_col}
            result = []
            for item_id, item in merged.items():
                deleted_at = active_tombstones.get(item_id)
                if deleted_at is not None:
                    del_sec = deleted_at / 1000.0 if deleted_at > 10_000_000_000 else deleted_at
                    item_sec = _extract_item_ts(item)
                    if item_sec <= del_sec:
                        continue
                    else:
                        active_tombstones.pop(item_id, None)
                result.append(item)
            return result

        def merge_playlists(cloud_pls, local_pls):
            all_pl_ids = []
            for pid in list(cloud_pls.keys()) + list(local_pls.keys()):
                if pid not in all_pl_ids:
                    all_pl_ids.append(pid)

            def is_track_removed_from_playlist(pl_id, tr):
                """True se la traccia è stata eliminata da QUESTA playlist (tombstone composto
                `plrem:{playlistId}:{trackId}`). I tombstones per singolo track ID non rimuovono la traccia
                dalla playlist (disaccoppiamento preferiti vs tracce playlist)."""
                tid = tr.get("id")
                if not tid:
                    return False
                # Disaccoppiamento addedAt vs positionUpdatedAt (Anti-Zombie Rule):
                # Un riordino concorrente della playlist NON deve resuscitare una traccia cancellata.
                # La cancellazione prevale a meno che non sia stata ri-aggiunta esplicitamente DOPO la cancellazione.
                tr_added = tr.get("added_at", tr.get("addedAt", 0))
                if not tr_added:
                    tr_added = tr.get("updated_at", 0)
                tr_sec = tr_added / 1000.0 if tr_added > 10_000_000_000 else tr_added
                key = f"plrem:{pl_id}:{tid}"
                t_del = active_tombstones.get(key)
                if t_del is not None:
                    del_sec = t_del / 1000.0 if t_del > 10_000_000_000 else t_del
                    if tr_sec <= del_sec:
                        return True
                return False

            result = []
            for pl_id in all_pl_ids:
                deleted_at = active_tombstones.get(pl_id)
                if deleted_at is not None:
                    del_sec = deleted_at / 1000.0 if deleted_at > 10_000_000_000 else deleted_at
                    c_item = cloud_pls.get(pl_id)
                    l_item = local_pls.get(pl_id)
                    item_sec = max(_extract_item_ts(c_item), _extract_item_ts(l_item))
                    # LWW: L'eliminazione vince categoricamente se T_del >= T_item.
                    # Se l'utente ricrea la playlist con lo stesso ID (T_item > T_del),
                    # la ricreazione vince e il tombstone viene revocato.
                    if item_sec <= del_sec:
                        continue
                    else:
                        active_tombstones.pop(pl_id, None)

                c_pl = cloud_pls.get(pl_id)
                l_pl = local_pls.get(pl_id)

                if c_pl and l_pl:
                    # Entrambi i dispositivi conoscono la playlist: deep-merge delle tracce con preservazione dell'ordine
                    c_tracks = c_pl.get("tracks", []) or []
                    l_tracks = l_pl.get("tracks", []) or []

                    merged_tracks = []
                    seen_track_ids = set()

                    # Se la copia locale è più recente o pari a quella cloud, l'ordine locale è autoritativo (riordino sul client)
                    c_ts = _extract_item_ts(c_pl)
                    l_ts = _extract_item_ts(l_pl)
                    tracks_order = (l_tracks + c_tracks) if (l_ts > 0 and l_ts > c_ts) else (c_tracks + l_tracks)

                    for tr in tracks_order:
                        if not isinstance(tr, dict):
                            continue
                        tid = tr.get("id")
                        if not tid or tid in seen_track_ids:
                            continue
                        if is_track_removed_from_playlist(pl_id, tr):
                            continue
                        seen_track_ids.add(tid)
                        merged_tracks.append(tr)

                    # Last-Write-Wins (LWW) per i metadati (title, coverUrl, description, ecc.):
                    # Se l'aggiornamento locale è più recente o pari al cloud, i metadati locali prevalgono.
                    # Altrimenti, prevalgono i metadati cloud più recenti (prevenendo sovrascritture stantie di rename concorrenti).
                    if l_ts >= c_ts:
                        base_pl = dict(c_pl)
                        for k, v in l_pl.items():
                            if k == "tracks":
                                continue
                            if v is not None and v != "":
                                base_pl[k] = v
                    else:
                        base_pl = dict(l_pl)
                        for k, v in c_pl.items():
                            if k == "tracks":
                                continue
                            if v is not None and v != "":
                                base_pl[k] = v
                    base_pl["tracks"] = merged_tracks
                    base_pl["trackCount"] = len(merged_tracks)
                    result.append(base_pl)

                elif c_pl:
                    tracks = []
                    for tr in c_pl.get("tracks", []) or []:
                        if not isinstance(tr, dict):
                            continue
                        tid = tr.get("id")
                        if not tid:
                            continue
                        if is_track_removed_from_playlist(pl_id, tr):
                            continue
                        tracks.append(tr)
                    pl_copy = dict(c_pl)
                    pl_copy["tracks"] = tracks
                    pl_copy["trackCount"] = len(tracks)
                    result.append(pl_copy)

                elif l_pl:
                    tracks = []
                    for tr in l_pl.get("tracks", []) or []:
                        if not isinstance(tr, dict):
                            continue
                        tid = tr.get("id")
                        if not tid:
                            continue
                        if is_track_removed_from_playlist(pl_id, tr):
                            continue
                        tracks.append(tr)
                    pl_copy = dict(l_pl)
                    pl_copy["tracks"] = tracks
                    pl_copy["trackCount"] = len(tracks)
                    result.append(pl_copy)

            return result

        final_liked = merge_collection(cloud_liked, in_liked)
        final_playlists = merge_playlists(cloud_playlists, in_playlists)
        final_artists = merge_collection(cloud_artists, in_artists)
        final_albums = merge_collection(cloud_albums, in_albums)

        tombstones_list = [{"id": k, "deleted_at": v} for k, v in active_tombstones.items()]

        # 2b. Deep-Merge cronologico LIFO per i Brani Recenti (Recently Played)
        cloud_recent = []
        if existing_recently_played:
            try:
                parsed_c = json.loads(existing_recently_played)
                if isinstance(parsed_c, list):
                    cloud_recent = [t for t in parsed_c if isinstance(t, dict) and "id" in t]
            except Exception:
                pass

        in_recent = []
        if payload.recently_played:
            in_recent = [t for t in payload.recently_played if isinstance(t, dict) and "id" in t]
        elif payload.recently_played_json and payload.recently_played_json != "[]":
            try:
                parsed_in = json.loads(payload.recently_played_json)
                if isinstance(parsed_in, list):
                    in_recent = [t for t in parsed_in if isinstance(t, dict) and "id" in t]
            except Exception:
                pass

        has_timestamps = any("playedAt" in t or "played_at" in t for t in (in_recent + cloud_recent))
        if has_timestamps:
            combined = []
            for t in (in_recent + cloud_recent):
                ts = t.get("playedAt") or t.get("played_at") or 0
                combined.append((ts, t))
            combined.sort(key=lambda x: x[0], reverse=True)
            merged_recent = []
            seen_ids = set()
            for _, t in combined:
                tid = t.get("id")
                if tid and tid not in seen_ids:
                    seen_ids.add(tid)
                    merged_recent.append(t)
        else:
            merged_recent = []
            seen_ids = set()
            for t in (in_recent + cloud_recent):
                tid = t.get("id")
                if tid and tid not in seen_ids:
                    seen_ids.add(tid)
                    merged_recent.append(t)

        final_recent_list = merged_recent[:50]
        final_recent = json.dumps(final_recent_list)

        # 2c. Deep-Merge idempotente per le statistiche Sonora Wrapped
        final_listening_stats = _merge_listening_stats(existing_listening_stats, payload.listening_stats_json)

        # 3. Persistenza stato finale e aggiornamento revisione atomica
        conn.execute(
            """
            INSERT INTO user_cloud_libraries (
                user_id, liked_tracks_json, playlists_json, recently_played_json, followed_artists_json, saved_albums_json, deleted_items_json, updated_at, last_updated, revision, listening_stats_json
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(user_id) DO UPDATE SET
                liked_tracks_json = excluded.liked_tracks_json,
                playlists_json = excluded.playlists_json,
                recently_played_json = excluded.recently_played_json,
                followed_artists_json = excluded.followed_artists_json,
                saved_albums_json = excluded.saved_albums_json,
                deleted_items_json = excluded.deleted_items_json,
                updated_at = excluded.updated_at,
                last_updated = excluded.last_updated,
                revision = excluded.revision,
                listening_stats_json = excluded.listening_stats_json
            """,
            (
                user_id,
                json.dumps(final_liked),
                json.dumps(final_playlists),
                final_recent,
                json.dumps(final_artists),
                json.dumps(final_albums),
                json.dumps(tombstones_list),
                server_time,
                server_time,
                new_revision,
                final_listening_stats
            )
        )

        mutation_id = f"full_sync_{int(server_time * 1000)}"
        conn.execute(
            """
            INSERT OR IGNORE INTO user_sync_events (
                user_id, revision, device_id, mutation_id, action_type, payload_json, created_at
            )
            VALUES (?, ?, ?, ?, 'FULL_SYNC', '{}', ?)
            """,
            (user_id, new_revision, device_id, mutation_id, server_time)
        )
        # Pruning vecchi eventi di sync oltre 30 giorni e con revisione superata di oltre 500 per prevenire accumulo nel tempo
        conn.execute(
            """
            DELETE FROM user_sync_events
            WHERE user_id = ? AND created_at < ? AND revision < (? - 500)
            """,
            (user_id, purge_threshold, new_revision)
        )
        conn.commit()

    # 4. Broadcast WebSocket post-commit (solo DOPO il commit atomico della transazione)
    try:
        _safe_broadcast_user_delta(
            user_id=user_id,
            originating_device_id=device_id,
            from_revision=from_revision,
            to_revision=new_revision,
            events=[{
                "revision": new_revision,
                "action": "FULL_SYNC",
                "action_type": "FULL_SYNC",
                "mutation_id": mutation_id,
                "timestamp": server_time,
                "payload": {}
            }]
        )
    except Exception as ws_err:
        logging.warning("Errore broadcast FULL_SYNC WebSocket: %s", ws_err)

    # Ritorna lo snapshot completo unificato per Room @Transaction
    return {
        "success": True,
        "revision": new_revision,
        "server_time": server_time,
        "updated_at": server_time,
        "liked_tracks": final_liked,
        "playlists": final_playlists,
        "followed_artists": final_artists,
        "saved_albums": final_albums,
        "recently_played": final_recent_list,
        "deleted_items": tombstones_list,
        "liked_tracks_json": json.dumps(final_liked),
        "playlists_json": json.dumps(final_playlists),
        "recently_played_json": final_recent,
        "followed_artists_json": json.dumps(final_artists),
        "saved_albums_json": json.dumps(final_albums),
        "deleted_items_json": json.dumps(tombstones_list),
        "listening_stats_json": final_listening_stats
    }

@app.get("/api/user/sync_library")
def get_user_library(request: Request = None, current_user: dict = Depends(_get_current_user)):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")
    user_id = user.get("user_id") or user.get("id")

    with get_db_connection() as conn:
        conn.row_factory = sqlite3.Row
        cur = conn.cursor()
        cur.execute("SELECT playlists_json, liked_tracks_json, recently_played_json, followed_artists_json, saved_albums_json, deleted_items_json, updated_at, last_updated, revision, listening_stats_json FROM user_cloud_libraries WHERE user_id = ?", (user_id,))
        row = cur.fetchone()
        if not row:
            return {
                "server_time": time.time(),
                "revision": 0,
                "playlists": [],
                "liked_tracks": [],
                "followed_artists": [],
                "saved_albums": [],
                "recently_played": [],
                "deleted_items": [],
                "playlists_json": "[]",
                "liked_tracks_json": "[]",
                "recently_played_json": "[]",
                "followed_artists_json": "[]",
                "saved_albums_json": "[]",
                "deleted_items_json": "[]",
                "listening_stats_json": "{}",
                "updated_at": 0,
                "last_updated": 0
            }
        pl = json.loads(row["playlists_json"] or "[]")
        lt = json.loads(row["liked_tracks_json"] or "[]")
        fa = json.loads(row["followed_artists_json"] or "[]") if "followed_artists_json" in row.keys() else []
        sa = json.loads(row["saved_albums_json"] or "[]") if "saved_albums_json" in row.keys() else []
        rp = json.loads(row["recently_played_json"] or "[]") if "recently_played_json" in row.keys() else []
        di = json.loads(row["deleted_items_json"] or "[]") if "deleted_items_json" in row.keys() else []
        ts = row["last_updated"] if ("last_updated" in row.keys() and row["last_updated"]) else row["updated_at"]
        rev = int(row["revision"]) if ("revision" in row.keys() and row["revision"] is not None) else 0
        ls = row["listening_stats_json"] if "listening_stats_json" in row.keys() and row["listening_stats_json"] else "{}"
        return {
            "server_time": time.time(),
            "revision": rev,
            "playlists": pl,
            "liked_tracks": lt,
            "followed_artists": fa,
            "saved_albums": sa,
            "recently_played": rp,
            "deleted_items": di,
            "playlists_json": row["playlists_json"] or "[]",
            "liked_tracks_json": row["liked_tracks_json"] or "[]",
            "recently_played_json": row["recently_played_json"] or "[]",
            "followed_artists_json": row["followed_artists_json"] if "followed_artists_json" in row.keys() else "[]",
            "saved_albums_json": row["saved_albums_json"] if "saved_albums_json" in row.keys() else "[]",
            "deleted_items_json": row["deleted_items_json"] if "deleted_items_json" in row.keys() else "[]",
            "listening_stats_json": ls,
            "updated_at": ts,
            "last_updated": ts
        }

@app.post("/api/user/sync_delta")
@app.post("/api/user/delta_sync")
async def post_user_sync_delta(
    payload: DeltaSyncRequest,
    request: Request = None,
    current_user: dict = Depends(_get_current_user)
):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    user_id = user.get("user_id") or user.get("id")
    if request:
        _enforce_rate_limit(request, _sync_rate_limiter, "sync", custom_key=f"sync:{user_id}", detail="Troppe sincronizzazioni delta. Rallenta.")
    device_id = payload.device_id or user.get("device_id") or "unknown_device"
    now = time.time()

    applied: list[str] = []
    ignored: list[str] = []
    broadcast_events: list[dict] = []
    from_revision = 0
    to_revision = 0

    with get_db_connection() as conn:
        conn.execute("BEGIN IMMEDIATE")

        # 1. Recupera la revisione corrente e gli snapshot esistenti
        row = conn.execute(
            "SELECT revision, playlists_json, liked_tracks_json, followed_artists_json, saved_albums_json, deleted_items_json FROM user_cloud_libraries WHERE user_id = ?",
            (user_id,)
        ).fetchone()

        curr_rev = int(row[0]) if (row is not None and row[0] is not None) else 0
        if curr_rev == 0:
            row_events = conn.execute(
                "SELECT COALESCE(MAX(revision), 0) FROM user_sync_events WHERE user_id = ?",
                (user_id,)
            ).fetchone()
            curr_rev = int(row_events[0]) if row_events and row_events[0] else 0

        from_revision = curr_rev

        def _safe_json_list(raw):
            if not raw or raw.strip() in ("", "[]", "null"):
                return []
            try:
                p = json.loads(raw)
                return p if isinstance(p, list) else []
            except Exception:
                return []

        existing_playlists = {p["id"]: p for p in _safe_json_list(row[1] if row else None) if isinstance(p, dict) and "id" in p}
        existing_likes = {t["id"]: t for t in _safe_json_list(row[2] if row else None) if isinstance(t, dict) and "id" in t}
        existing_artists = {a["id"]: a for a in _safe_json_list(row[3] if row else None) if isinstance(a, dict) and "id" in a}
        existing_albums = {al["id"]: al for al in _safe_json_list(row[4] if row else None) if isinstance(al, dict) and "id" in al}
        existing_tombstones = {d["id"]: d.get("deleted_at", now) for d in _safe_json_list(row[5] if row else None) if isinstance(d, dict) and "id" in d}
        snapshot_dirty = False

        # 2. Inserisci le mutazioni una a una con INSERT OR IGNORE
        for item in payload.mutations:
            mut_id = item.mutation_id
            action = item.action
            ts = item.timestamp if item.timestamp is not None else now
            payload_str = json.dumps(item.payload or {})

            cursor = conn.execute(
                """
                INSERT OR IGNORE INTO user_sync_events (
                    user_id, revision, device_id, mutation_id, action_type, payload_json, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (user_id, curr_rev + 1, device_id, mut_id, action, payload_str, ts)
            )

            if cursor.rowcount > 0:
                curr_rev += 1
                applied.append(mut_id)
                broadcast_events.append({
                    "revision": curr_rev,
                    "action": action,
                    "action_type": action,
                    "mutation_id": mut_id,
                    "timestamp": ts,
                    "payload": item.payload
                })

                # Aggiornamento atomico in-memory dello snapshot per user_cloud_libraries
                payload_data = item.payload or {}
                if action == "DELETE_PLAYLIST":
                    pl_id = payload_data.get("playlist_id")
                    if pl_id:
                        existing_playlists.pop(pl_id, None)
                        existing_tombstones[pl_id] = ts
                        snapshot_dirty = True
                elif action == "CREATE_PLAYLIST":
                    pl = payload_data.get("playlist")
                    if isinstance(pl, dict) and "id" in pl:
                        existing_playlists[pl["id"]] = pl
                        # LWW: revoca tombstone se l'elemento viene ricreato
                        existing_tombstones.pop(pl["id"], None)
                        snapshot_dirty = True
                elif action == "UPDATE_PLAYLIST_METADATA":
                    pl_id = payload_data.get("playlist_id")
                    if pl_id and pl_id in existing_playlists:
                        if "name" in payload_data and payload_data["name"]:
                            existing_playlists[pl_id]["title"] = payload_data["name"]
                        if "description" in payload_data and payload_data["description"] is not None:
                            existing_playlists[pl_id]["description"] = payload_data["description"]
                        if "is_public" in payload_data:
                            existing_playlists[pl_id]["isPublic"] = bool(payload_data["is_public"])
                        if "custom_cover_url" in payload_data:
                            raw_cover = payload_data.get("custom_cover_url")
                            # Stringa vuota = reset copertina personalizzata (rimuove il valore).
                            existing_playlists[pl_id]["customCoverUrl"] = raw_cover if raw_cover else None
                        existing_playlists[pl_id]["updated_at"] = ts
                        snapshot_dirty = True
                elif action == "PLAYLIST_ADD_TRACK":
                    pl_id = payload_data.get("playlist_id")
                    tr = payload_data.get("track")
                    if pl_id and pl_id in existing_playlists and isinstance(tr, dict) and "id" in tr:
                        tracks = existing_playlists[pl_id].get("tracks", []) or []
                        if not any(t.get("id") == tr["id"] for t in tracks if isinstance(t, dict)):
                            tracks.append(tr)
                            existing_playlists[pl_id]["tracks"] = tracks
                            existing_playlists[pl_id]["trackCount"] = len(tracks)
                            existing_playlists[pl_id]["updated_at"] = ts
                        existing_tombstones.pop(f"plrem:{pl_id}:{tr['id']}", None)
                        snapshot_dirty = True
                elif action == "PLAYLIST_REMOVE_TRACK":
                    pl_id = payload_data.get("playlist_id")
                    tid = payload_data.get("track_id")
                    if pl_id and pl_id in existing_playlists and tid:
                        tracks = [t for t in existing_playlists[pl_id].get("tracks", []) if isinstance(t, dict) and t.get("id") != tid]
                        existing_playlists[pl_id]["tracks"] = tracks
                        existing_playlists[pl_id]["trackCount"] = len(tracks)
                        existing_playlists[pl_id]["updated_at"] = ts
                        existing_tombstones[f"plrem:{pl_id}:{tid}"] = ts
                        snapshot_dirty = True
                elif action == "REORDER_PLAYLIST_TRACKS":
                    pl_id = payload_data.get("playlist_id")
                    ordered_ids = payload_data.get("track_ids") or payload_data.get("ordered_ids") or []
                    if pl_id and pl_id in existing_playlists and isinstance(ordered_ids, list):
                        tracks = existing_playlists[pl_id].get("tracks", []) or []
                        by_id = {t.get("id"): t for t in tracks if isinstance(t, dict) and t.get("id")}
                        # Riordino non distruttivo: applica l'ordine richiesto alle tracce note
                        # e mantiene in coda eventuali tracce non incluse nel payload.
                        reordered = [by_id.pop(track_id) for track_id in ordered_ids if track_id in by_id]
                        reordered.extend(by_id.values())
                        existing_playlists[pl_id]["tracks"] = reordered
                        existing_playlists[pl_id]["trackCount"] = len(reordered)
                        existing_playlists[pl_id]["updated_at"] = ts
                        snapshot_dirty = True
                elif action == "LIKE_TRACK":
                    tr = payload_data.get("track")
                    if isinstance(tr, dict) and "id" in tr:
                        existing_likes[tr["id"]] = tr
                        existing_tombstones.pop(tr["id"], None)
                        snapshot_dirty = True
                elif action == "UNLIKE_TRACK":
                    tid = payload_data.get("track_id")
                    if tid:
                        existing_likes.pop(tid, None)
                        existing_tombstones[tid] = ts
                        snapshot_dirty = True
                elif action == "FOLLOW_ARTIST":
                    art = payload_data.get("artist")
                    if isinstance(art, dict) and "id" in art:
                        existing_artists[art["id"]] = art
                        existing_tombstones.pop(art["id"], None)
                        snapshot_dirty = True
                elif action == "UNFOLLOW_ARTIST":
                    aid = payload_data.get("artist_id")
                    if aid:
                        existing_artists.pop(aid, None)
                        existing_tombstones[aid] = ts
                        snapshot_dirty = True
                elif action == "SAVE_ALBUM":
                    alb = payload_data.get("album")
                    if isinstance(alb, dict) and "id" in alb:
                        existing_albums[alb["id"]] = alb
                        existing_tombstones.pop(alb["id"], None)
                        snapshot_dirty = True
                elif action == "UNSAVE_ALBUM":
                    alid = payload_data.get("album_id")
                    if alid:
                        existing_albums.pop(alid, None)
                        existing_tombstones[alid] = ts
                        snapshot_dirty = True
            else:
                ignored.append(mut_id)

        to_revision = curr_rev

        # Pruning tombstones con retention policy 30 giorni
        purge_threshold = now - (30 * 86400)
        active_tombstones_list = []
        for k, v in existing_tombstones.items():
            val = float(v) if v is not None else now
            if val < 1_000_000_000:
                active_tombstones_list.append({"id": k, "deleted_at": val})
            else:
                v_sec = val / 1000.0 if val > 10_000_000_000 else val
                if v_sec >= purge_threshold:
                    active_tombstones_list.append({"id": k, "deleted_at": val})

        # 3. Aggiorna user_cloud_libraries mantenendo lo snapshot atomico coerente con i delta
        if snapshot_dirty:
            conn.execute(
                """
                INSERT INTO user_cloud_libraries (
                    user_id, revision, playlists_json, liked_tracks_json, followed_artists_json, saved_albums_json, deleted_items_json, updated_at, last_updated
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(user_id) DO UPDATE SET
                    revision = excluded.revision,
                    playlists_json = excluded.playlists_json,
                    liked_tracks_json = excluded.liked_tracks_json,
                    followed_artists_json = excluded.followed_artists_json,
                    saved_albums_json = excluded.saved_albums_json,
                    deleted_items_json = excluded.deleted_items_json,
                    updated_at = excluded.updated_at,
                    last_updated = excluded.last_updated
                """,
                (
                    user_id,
                    to_revision,
                    json.dumps(list(existing_playlists.values())),
                    json.dumps(list(existing_likes.values())),
                    json.dumps(list(existing_artists.values())),
                    json.dumps(list(existing_albums.values())),
                    json.dumps(active_tombstones_list),
                    now,
                    now
                )
            )
        else:
            conn.execute(
                """
                INSERT INTO user_cloud_libraries (user_id, revision, updated_at, last_updated)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(user_id) DO UPDATE SET
                    revision = excluded.revision,
                    last_updated = excluded.last_updated
                """,
                (user_id, to_revision, now, now)
            )
        conn.commit()

    # 4. Broadcast real-time ai dispositivi collegati via WebSocket
    if broadcast_events:
        try:
            await _broadcast_user_delta(
                user_id=user_id,
                originating_device_id=device_id,
                from_revision=from_revision,
                to_revision=to_revision,
                events=broadcast_events
            )
        except Exception as ws_err:
            logging.warning("Errore broadcast delta WebSocket: %s", ws_err)

    return {
        "success": True,
        "revision": to_revision,
        "current_revision": to_revision,
        "server_time": now,
        "applied": applied,
        "applied_mutations": applied,
        "ignored": ignored,
        "ignored_mutations": ignored,
        "require_full_sync": False
    }

@app.get("/api/user/sync_delta")
@app.get("/api/user/delta_sync")
def get_user_sync_delta(
    since_revision: int = 0,
    request: Request = None,
    current_user: dict = Depends(_get_current_user)
):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    user_id = user.get("user_id") or user.get("id")
    now = time.time()

    with get_db_connection() as conn:
        conn.row_factory = sqlite3.Row

        # Verifica min e max revisione presente nel log per rilevare gap/pruning
        stat_row = conn.execute(
            "SELECT MIN(revision) AS min_rev, MAX(revision) AS max_rev, COUNT(*) AS cnt FROM user_sync_events WHERE user_id = ?",
            (user_id,)
        ).fetchone()

        min_rev = stat_row["min_rev"] if stat_row else None
        max_rev = stat_row["max_rev"] if stat_row and stat_row["max_rev"] is not None else 0

        # Recupera anche revisione e presenza dati in user_cloud_libraries
        lib_row = conn.execute(
            "SELECT revision, length(playlists_json) as pl_len, length(liked_tracks_json) as lk_len FROM user_cloud_libraries WHERE user_id = ?",
            (user_id,)
        ).fetchone()
        lib_rev = int(lib_row["revision"]) if (lib_row and lib_row["revision"] is not None) else 0
        effective_max_rev = max(max_rev, lib_rev)
        has_cloud_data = bool(lib_row and ((lib_row["pl_len"] or 0) > 4 or (lib_row["lk_len"] or 0) > 4))

        etag = f'"{user_id}:{effective_max_rev}"'
        if request:
            if_none_match = request.headers.get("if-none-match", "").strip()
            if if_none_match and if_none_match == etag:
                return Response(status_code=304, headers={"ETag": etag, "Cache-Control": "private, no-cache"})

        # Se il client richiede revisione 0 e ci sono dati cloud esistenti, forza full sync
        if since_revision == 0 and has_cloud_data:
            return JSONResponse(
                content={
                    "success": True,
                    "revision": effective_max_rev,
                    "current_revision": effective_max_rev,
                    "server_time": now,
                    "require_full_sync": True,
                    "events": []
                },
                headers={"ETag": etag, "Cache-Control": "private, no-cache"}
            )

        # Se il client richiede una revisione antecedente alla minima presente (evento potato oltre finestra), require_full_sync = True
        if min_rev is not None and min_rev > 1 and since_revision < (min_rev - 1):
            return JSONResponse(
                content={
                    "success": True,
                    "revision": effective_max_rev,
                    "current_revision": effective_max_rev,
                    "server_time": now,
                    "require_full_sync": True,
                    "events": []
                },
                headers={"ETag": etag, "Cache-Control": "private, no-cache"}
            )

        rows = conn.execute(
            """
            SELECT revision, device_id, mutation_id, action_type, payload_json, created_at
            FROM user_sync_events
            WHERE user_id = ? AND revision > ?
            ORDER BY revision ASC
            LIMIT 2000
            """,
            (user_id, since_revision)
        ).fetchall()

        events = []
        for r in rows:
            p = {}
            if r["payload_json"]:
                try:
                    p = json.loads(r["payload_json"])
                except Exception:
                    pass
            action_name = r["action_type"]
            events.append({
                "revision": r["revision"],
                "device_id": r["device_id"],
                "mutation_id": r["mutation_id"],
                "action": action_name,
                "action_type": action_name,
                "payload": p,
                "timestamp": r["created_at"],
                "created_at": r["created_at"]
            })

        return JSONResponse(
            content={
                "success": True,
                "revision": effective_max_rev,
                "current_revision": effective_max_rev,
                "server_time": now,
                "require_full_sync": False,
                "events": events
            },
            headers={"ETag": etag, "Cache-Control": "private, no-cache"}
        )

@app.get("/api/user/devices")
def get_user_devices(request: Request = None, current_user: dict = Depends(_get_current_user)):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")
    user_id = user.get("user_id") or user.get("id")
    current_dev = user.get("device_id")
    with get_db_connection() as conn:
        conn.row_factory = sqlite3.Row
        cur = conn.cursor()
        cur.execute("SELECT * FROM user_devices WHERE user_id = ? ORDER BY last_active DESC", (user_id,))
        devices = []
        for r in cur.fetchall():
            d = dict(r)
            d["is_current"] = (d["device_id"] == current_dev)
            devices.append(d)
        return devices

@app.delete("/api/user/devices/{device_id}")
def revoke_user_device(device_id: str, request: Request = None, current_user: dict = Depends(_get_current_user)):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")
    user_id = user.get("user_id") or user.get("id")
    with _open_cache_db() as conn:
        cur = conn.cursor()
        cur.execute("DELETE FROM user_devices WHERE user_id = ? AND device_id = ?", (user_id, device_id))
        if cur.rowcount == 0:
            raise HTTPException(status_code=404, detail="Dispositivo non trovato")
    return {"status": "revoked", "device_id": device_id}

class UpdateProfileRequest(BaseModel):
    display_name: str | None = None
    avatar_url: str | None = None
    bio: str | None = None

@app.post("/api/user/profile")
def update_user_profile(req: UpdateProfileRequest, request: Request = None, current_user: dict = Depends(_get_current_user)):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")
    user_id = user.get("user_id") or user.get("id")
    with _open_cache_db() as conn:
        if req.display_name is not None:
            conn.execute("UPDATE users SET display_name = ? WHERE id = ?", (req.display_name.strip(), user_id))
        if req.avatar_url is not None:
            conn.execute("UPDATE users SET avatar_url = ? WHERE id = ?", (req.avatar_url.strip(), user_id))
        if req.bio is not None:
            conn.execute("UPDATE users SET bio = ? WHERE id = ?", (req.bio.strip(), user_id))
    return {"success": True, "message": "Profilo aggiornato con successo."}


class UploadAvatarRequest(BaseModel):
    avatar_base64: str


@app.post("/api/user/avatar")
def upload_user_avatar(req: UploadAvatarRequest, request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")
    user_id = user["id"]
    raw_b64 = (req.avatar_base64 or "").strip()
    if not raw_b64:
        raise HTTPException(status_code=400, detail="Dati avatar mancanti.")

    if "," in raw_b64 and raw_b64.startswith("data:"):
        raw_b64 = raw_b64.split(",", 1)[1]

    try:
        data = base64.b64decode(raw_b64)
    except Exception:
        raise HTTPException(status_code=400, detail="Formato Base64 non valido.")

    if len(data) > 5 * 1024 * 1024:
        raise HTTPException(status_code=413, detail="Immagine troppo grande (max 5 MB).")

    filepath = os.path.join(AVATARS_DIR, f"{user_id}.jpg")
    try:
        with open(filepath, "wb") as f:
            f.write(data)
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Errore salvataggio avatar: {e}")

    avatar_url = f"/api/user/avatar/{user_id}?v={int(time.time())}"
    with _open_cache_db() as conn:
        conn.execute("UPDATE users SET avatar_url = ? WHERE id = ?", (avatar_url, user_id))

    return {"success": True, "avatar_url": avatar_url}


@app.get("/api/user/avatar/{user_id}")
def get_user_avatar(user_id: str):
    clean_id = os.path.basename(user_id).split("?")[0]
    filepath = os.path.join(AVATARS_DIR, f"{clean_id}.jpg")
    if not os.path.isfile(filepath):
        raise HTTPException(status_code=404, detail="Avatar non trovato.")
    return FileResponse(filepath, media_type="image/jpeg", headers={"Cache-Control": "public, max-age=86400"})


class UploadPlaylistCoverRequest(BaseModel):
    playlist_id: str
    cover_base64: str


@app.post("/api/user/playlist/cover")
def upload_playlist_cover(req: UploadPlaylistCoverRequest, request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")
    user_id = user["id"]
    playlist_id = (req.playlist_id or "").strip()
    if not playlist_id:
        raise HTTPException(status_code=400, detail="ID playlist mancante.")
    raw_b64 = (req.cover_base64 or "").strip()
    if not raw_b64:
        raise HTTPException(status_code=400, detail="Dati copertina mancanti.")

    if "," in raw_b64 and raw_b64.startswith("data:"):
        raw_b64 = raw_b64.split(",", 1)[1]

    try:
        data = base64.b64decode(raw_b64)
    except Exception:
        raise HTTPException(status_code=400, detail="Formato Base64 non valido.")

    if len(data) > 5 * 1024 * 1024:
        raise HTTPException(status_code=413, detail="Immagine troppo grande (max 5 MB).")

    safe_pl_id = "".join(c for c in playlist_id if c.isalnum() or c in ("-", "_"))
    filepath = os.path.join(PLAYLIST_COVERS_DIR, f"{user_id}_{safe_pl_id}.jpg")
    try:
        with open(filepath, "wb") as f:
            f.write(data)
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Errore salvataggio copertina: {e}")

    cover_url = f"/api/user/playlist/cover/{user_id}/{safe_pl_id}?v={int(time.time())}"
    return {"success": True, "custom_cover_url": cover_url}


@app.get("/api/user/playlist/cover/{user_id}/{playlist_id}")
def get_playlist_cover(user_id: str, playlist_id: str):
    clean_user_id = os.path.basename(user_id).split("?")[0]
    clean_pl_id = os.path.basename(playlist_id).split("?")[0]
    safe_pl_id = "".join(c for c in clean_pl_id if c.isalnum() or c in ("-", "_"))
    filepath = os.path.join(PLAYLIST_COVERS_DIR, f"{clean_user_id}_{safe_pl_id}.jpg")
    if not os.path.isfile(filepath):
        raise HTTPException(status_code=404, detail="Copertina non trovata.")
    return FileResponse(filepath, media_type="image/jpeg", headers={"Cache-Control": "public, max-age=86400"})


# === VIP PASS (DAILY REWARDED) ENDPOINTS ===

_user_vip_locks: dict[str, asyncio.Lock] = {}
_vip_lock_mutex = threading.Lock()

def _get_user_vip_lock(user_id: str) -> asyncio.Lock:
    with _vip_lock_mutex:
        if user_id not in _user_vip_locks:
            _user_vip_locks[user_id] = asyncio.Lock()
        return _user_vip_locks[user_id]

@app.post("/api/user/vip-pass/claim")
async def claim_daily_vip_pass(request: Request = None, current_user: dict = Depends(_get_current_user)):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Devi aver effettuato l'accesso per attivare il Pass VIP.")
    user_id = user.get("user_id") or user.get("id")

    now_utc = datetime.now(timezone.utc)
    today_utc = now_utc.strftime("%Y-%m-%d")
    now_ts = now_utc.timestamp()
    tomorrow_utc = (now_utc + timedelta(days=1)).replace(hour=0, minute=0, second=0, microsecond=0)
    next_reset_ts = tomorrow_utc.timestamp()

    # Se l'utente ha già un piano Pro permanente o a vita:
    if str(user.get("account_tier", "")).lower() in ("pro", "lifetime", "admin"):
        return {
            "success": True,
            "message": "Il tuo account include già Sonora Pro a vita senza pubblicità!",
            "is_permanent_pro": True,
            "vip_expiry": 0.0,
            "remaining_seconds": 0,
            "can_claim_today": False,
            "server_time": now_ts,
            "next_reset_utc": next_reset_ts
        }

    # Lock atomico in memoria per utente (evita race condition da doppi tap o chiamate concorrenti da 2 device)
    lock = _get_user_vip_lock(user_id)
    async with lock:
        with _open_cache_db() as conn:
            conn.execute("BEGIN IMMEDIATE")
            row = conn.execute(
                "SELECT vip_expiry, vip_last_claim_date FROM users WHERE id = ?",
                (user_id,)
            ).fetchone()
            current_expiry = float(row[0] or 0.0) if row and len(row) > 0 and row[0] is not None else 0.0
            last_claim_date = (row[1] or "") if row and len(row) > 1 and row[1] is not None else ""

            # Se il pass VIP attuale è ancora attivo:
            if current_expiry > now_ts:
                remaining = int(current_expiry - now_ts)
                return {
                    "success": True,
                    "message": "Hai già un Pass VIP attivo!",
                    "is_permanent_pro": False,
                    "vip_expiry": current_expiry,
                    "remaining_seconds": remaining,
                    "can_claim_today": False,
                    "server_time": now_ts,
                    "next_reset_utc": next_reset_ts
                }

            # Se ha già riscattato oggi (secondo l'orologio UTC del server):
            if last_claim_date == today_utc:
                raise HTTPException(
                    status_code=400,
                    detail="Hai già utilizzato il tuo Pass VIP per oggi! Torna domani per un'altra ora gratis."
                )

            # Assegnazione atomica: esattamente 3600 secondi (1 ora)
            new_expiry = now_ts + 3600.0
            conn.execute(
                "UPDATE users SET vip_expiry = ?, vip_last_claim_date = ? WHERE id = ?",
                (new_expiry, today_utc, user_id)
            )

        return {
            "success": True,
            "message": "🎉 Pass VIP di 1 ora attivato con successo!",
            "is_permanent_pro": False,
            "vip_expiry": new_expiry,
            "remaining_seconds": 3600,
            "can_claim_today": False,
            "server_time": now_ts,
            "next_reset_utc": next_reset_ts
        }


@app.get("/api/user/vip-pass/status")
def get_vip_pass_status(request: Request = None, current_user: dict = Depends(_get_current_user)):
    user = current_user if isinstance(current_user, dict) else _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")
    user_id = user.get("user_id") or user.get("id")

    now_utc = datetime.now(timezone.utc)
    today_utc = now_utc.strftime("%Y-%m-%d")
    now_ts = now_utc.timestamp()
    tomorrow_utc = (now_utc + timedelta(days=1)).replace(hour=0, minute=0, second=0, microsecond=0)
    next_reset_ts = tomorrow_utc.timestamp()

    is_permanent_pro = str(user.get("account_tier", "")).lower() in ("pro", "lifetime", "admin")
    if is_permanent_pro:
        return {
            "is_active": True,
            "is_permanent_pro": True,
            "vip_expiry": 0.0,
            "remaining_seconds": 0,
            "can_claim_today": False,
            "server_time": now_ts,
            "next_reset_utc": next_reset_ts
        }

    with _open_cache_db() as conn:
        row = conn.execute(
            "SELECT vip_expiry, vip_last_claim_date FROM users WHERE id = ?",
            (user_id,)
        ).fetchone()
        current_expiry = float(row[0] or 0.0) if row and len(row) > 0 and row[0] is not None else 0.0
        last_claim_date = (row[1] or "") if row and len(row) > 1 and row[1] is not None else ""

    is_active = current_expiry > now_ts
    remaining = int(current_expiry - now_ts) if is_active else 0
    can_claim_today = (not is_active) and (last_claim_date != today_utc)

    return {
        "is_active": is_active,
        "is_permanent_pro": False,
        "vip_expiry": current_expiry,
        "remaining_seconds": remaining,
        "can_claim_today": can_claim_today,
        "server_time": now_ts,
        "next_reset_utc": next_reset_ts
    }


# === PUBLIC USERS SEARCH & PROFILES ===

@app.get("/api/users/search")
def search_users(q: str = "", limit: int = 20):
    query = (q or "").strip()
    if not query:
        return {"users": []}

    pattern = f"%{query}%"
    with _open_cache_db() as conn:
        cursor = conn.execute(
            """
            SELECT u.id, u.username, u.display_name, u.avatar_url, u.account_tier, u.created_at,
                   COALESCE((SELECT COUNT(*) FROM json_each(l.playlists_json)), 0) as playlist_count
            FROM users u
            LEFT JOIN user_cloud_libraries l ON u.id = l.user_id
            WHERE u.username LIKE ? OR u.display_name LIKE ?
            ORDER BY 
                CASE 
                    WHEN LOWER(u.username) = LOWER(?) THEN 0
                    WHEN LOWER(u.username) LIKE LOWER(?) THEN 1
                    WHEN LOWER(u.display_name) LIKE LOWER(?) THEN 2
                    ELSE 3 
                END,
                u.last_login DESC
            LIMIT ?
            """,
            (pattern, pattern, query, f"{query}%", f"{query}%", min(limit, 50))
        )
        users = []
        for row in cursor.fetchall():
            users.append({
                "id": row[0],
                "username": row[1],
                "display_name": row[2] or row[1],
                "avatar_url": row[3] or "",
                "account_tier": row[4] or "free",
                "created_at": row[5] or 0.0,
                "playlist_count": row[6] or 0
            })
        return {"users": users}


@app.get("/api/users/{target}")
def get_public_user_profile(target: str):
    target = target.strip()
    if not target:
        raise HTTPException(status_code=400, detail="Target utente non specificato.")

    with _open_cache_db() as conn:
        user_row = conn.execute(
            """
            SELECT id, username, display_name, avatar_url, account_tier, created_at, last_login
            FROM users
            WHERE id = ? OR username = ? COLLATE NOCASE
            """,
            (target, target)
        ).fetchone()

        if not user_row:
            raise HTTPException(status_code=404, detail="Utente non trovato.")

        user_id = user_row[0]
        lib_row = conn.execute(
            "SELECT playlists_json, recently_played_json, updated_at FROM user_cloud_libraries WHERE user_id = ?",
            (user_id,)
        ).fetchone()

        playlists = []
        recent_tracks = []
        if lib_row:
            if lib_row[0]:
                try:
                    raw_playlists = json.loads(lib_row[0])
                    if isinstance(raw_playlists, list):
                        # Filter to only PUBLIC playlists
                        for p in raw_playlists:
                            if isinstance(p, dict):
                                is_public = p.get("isPublic", p.get("is_public", True))
                                if is_public is not False:
                                    playlists.append(p)
                except Exception:
                    playlists = []

            if lib_row[1]:
                try:
                    raw_recents = json.loads(lib_row[1])
                    if isinstance(raw_recents, list):
                        recent_tracks = raw_recents[:15]
                except Exception:
                    recent_tracks = []

        return {
            "id": user_row[0],
            "username": user_row[1],
            "display_name": user_row[2] or user_row[1],
            "avatar_url": user_row[3] or "",
            "account_tier": user_row[4] or "free",
            "created_at": user_row[5] or 0.0,
            "last_login": user_row[6] or 0.0,
            "playlists": playlists,
            "playlist_count": len(playlists),
            "recent_tracks": recent_tracks
        }


# === SINGLE-DEVICE PLAYBACK SESSION MANAGEMENT ===
PLAYBACK_SESSION_TTL_SECONDS = 90.0
active_playback_sessions = {}
playback_sessions_lock = threading.Lock()


class PlaybackHeartbeatRequest(BaseModel):
    device_id: str
    device_name: str = "Dispositivo Android"
    track_id: str = ""
    track_title: str = ""
    is_playing: bool = True
    action: str = "heartbeat"  # "start", "heartbeat", "stop"


@app.post("/api/playback/session/heartbeat")
def playback_session_heartbeat(req: PlaybackHeartbeatRequest, request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    user_id = user["id"]
    device_id = req.device_id.strip()
    if not device_id:
        raise HTTPException(status_code=400, detail="ID dispositivo mancante.")

    device_name = req.device_name.strip()[:64] or "Dispositivo Android"
    track_id = req.track_id.strip()[:160]
    track_title = req.track_title.strip()[:240]
    action = req.action.strip().lower()
    now = time.time()

    with playback_sessions_lock:
        current = active_playback_sessions.get(user_id)

        # Cleanup expired session if needed
        if current and (now - current["last_seen"]) > PLAYBACK_SESSION_TTL_SECONDS:
            current = None
            active_playback_sessions.pop(user_id, None)

        if action == "stop":
            if current and current["device_id"] == device_id:
                active_playback_sessions.pop(user_id, None)
            return {
                "status": "STOPPED",
                "active_device_id": None,
                "active_device_name": None
            }

        if action == "start":
            # Start/Takeover: this device becomes the active listener
            active_playback_sessions[user_id] = {
                "device_id": device_id,
                "device_name": device_name,
                "track_id": track_id,
                "track_title": track_title,
                "is_playing": req.is_playing,
                "last_seen": now,
                "started_at": now,
            }
            return {
                "status": "ACTIVE",
                "active_device_id": device_id,
                "active_device_name": device_name
            }

        # action == "heartbeat"
        if current and current["device_id"] != device_id and current.get("is_playing", True):
            # Another device has active ownership
            return {
                "status": "PAUSED_BY_OTHER_DEVICE",
                "active_device_id": current["device_id"],
                "active_device_name": current["device_name"],
                "active_track_title": current.get("track_title", "")
            }

        # Heartbeat renewal for current device
        active_playback_sessions[user_id] = {
            "device_id": device_id,
            "device_name": device_name,
            "track_id": track_id,
            "track_title": track_title,
            "is_playing": req.is_playing,
            "last_seen": now,
            "started_at": current.get("started_at", now) if current else now,
        }
        return {
            "status": "ACTIVE",
            "active_device_id": device_id,
            "active_device_name": device_name
        }


@app.get("/api/playback/session/active")
def get_active_playback_session(request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    now = time.time()
    with playback_sessions_lock:
        current = active_playback_sessions.get(user["id"])
        if current and (now - current["last_seen"]) <= PLAYBACK_SESSION_TTL_SECONDS and current.get("is_playing", True):
            return {
                "has_active_playback": True,
                "device_id": current["device_id"],
                "device_name": current["device_name"],
                "track_id": current.get("track_id", ""),
                "track_title": current.get("track_title", ""),
                "last_seen": current["last_seen"]
            }
        return {"has_active_playback": False}


# === COMMUNITY, FRIENDS & PARTY INVITATIONS ===

class FriendRequestPayload(BaseModel):
    target_user_id: str

class FriendRespondPayload(BaseModel):
    request_id: int | None = None
    friend_id: str | None = None
    action: str  # "accept" | "reject"

class PartyInvitePayload(BaseModel):
    room_code: str
    receiver_id: str

class PartyInviteRespondPayload(BaseModel):
    action: str  # "accept" | "decline"


@app.post("/api/friends/request")
def send_friend_request(req: FriendRequestPayload, request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    current_user_id = user["id"]
    target_user_id = (req.target_user_id or "").strip()
    if not target_user_id:
        raise HTTPException(status_code=400, detail="Target utente non specificato.")
    if target_user_id == current_user_id:
        raise HTTPException(status_code=400, detail="Non puoi inviare una richiesta di amicizia a te stesso.")

    with _open_cache_db() as conn:
        target_user = conn.execute("SELECT id, username, display_name FROM users WHERE id = ?", (target_user_id,)).fetchone()
        if not target_user:
            raise HTTPException(status_code=404, detail="Utente destinatario non trovato.")

        now = time.time()
        rel = conn.execute(
            "SELECT id, user_id, friend_id, status FROM friendships WHERE (user_id = ? AND friend_id = ?) OR (user_id = ? AND friend_id = ?)",
            (current_user_id, target_user_id, target_user_id, current_user_id)
        ).fetchone()

        if rel:
            rel_id, rel_user, rel_friend, rel_status = rel
            if rel_status == "accepted":
                raise HTTPException(status_code=400, detail="Siete già amici.")
            if rel_status == "pending":
                if rel_user == current_user_id:
                    raise HTTPException(status_code=400, detail="Hai già inviato una richiesta di amicizia a questo utente.")
                else:
                    # L'altro utente aveva inviato una richiesta: auto-accettazione simmetrica
                    conn.execute("UPDATE friendships SET status = 'accepted', updated_at = ? WHERE id = ?", (now, rel_id))
                    conn.execute(
                        """
                        INSERT OR REPLACE INTO friendships (user_id, friend_id, status, created_at, updated_at)
                        VALUES (?, ?, 'accepted', ?, ?)
                        """,
                        (current_user_id, target_user_id, now, now)
                    )
                    return {"status": "accepted", "message": "Richiesta accettata automaticamente: ora siete amici!"}
            elif rel_status in ("rejected", "declined"):
                conn.execute(
                    "UPDATE friendships SET user_id = ?, friend_id = ?, status = 'pending', updated_at = ? WHERE id = ?",
                    (current_user_id, target_user_id, now, rel_id)
                )
                return {"status": "pending", "message": "Richiesta di amicizia inviata con successo."}

        conn.execute(
            """
            INSERT INTO friendships (user_id, friend_id, status, created_at, updated_at)
            VALUES (?, ?, 'pending', ?, ?)
            """,
            (current_user_id, target_user_id, now, now)
        )
        return {"status": "pending", "message": "Richiesta di amicizia inviata con successo."}


@app.post("/api/friends/respond")
def respond_friend_request(req: FriendRespondPayload, request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    current_user_id = user["id"]
    action = (req.action or "").strip().lower()
    if action not in ("accept", "reject"):
        raise HTTPException(status_code=400, detail="Azione non valida (usa 'accept' o 'reject').")

    with _open_cache_db() as conn:
        row = None
        if req.request_id is not None:
            row = conn.execute(
                "SELECT id, user_id, friend_id, status FROM friendships WHERE id = ? AND friend_id = ? AND status = 'pending'",
                (req.request_id, current_user_id)
            ).fetchone()
        elif req.friend_id:
            row = conn.execute(
                "SELECT id, user_id, friend_id, status FROM friendships WHERE user_id = ? AND friend_id = ? AND status = 'pending'",
                (req.friend_id.strip(), current_user_id)
            ).fetchone()

        if not row:
            raise HTTPException(status_code=404, detail="Richiesta di amicizia non trovata o già gestita.")

        req_id, sender_id, _, _ = row
        now = time.time()

        if action == "accept":
            # Accettazione simmetrica atomica
            conn.execute("UPDATE friendships SET status = 'accepted', updated_at = ? WHERE id = ?", (now, req_id))
            conn.execute(
                """
                INSERT OR REPLACE INTO friendships (user_id, friend_id, status, created_at, updated_at)
                VALUES (?, ?, 'accepted', ?, ?)
                """,
                (current_user_id, sender_id, now, now)
            )
            return {"status": "ok", "action": "accept", "message": "Richiesta di amicizia accettata."}
        else:
            conn.execute("DELETE FROM friendships WHERE id = ?", (req_id,))
            return {"status": "ok", "action": "reject", "message": "Richiesta di amicizia rifiutata."}


@app.get("/api/friends")
def get_friends(request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    current_user_id = user["id"]
    now = time.time()

    with _open_cache_db() as conn:
        cursor = conn.execute(
            """
            SELECT f.friend_id, f.created_at, u.username, u.display_name, u.avatar_url, COALESCE(u.bio, ''), u.account_tier,
                   l.recently_played_json
            FROM friendships f
            JOIN users u ON f.friend_id = u.id
            LEFT JOIN user_cloud_libraries l ON f.friend_id = l.user_id
            WHERE f.user_id = ? AND f.status = 'accepted'
            ORDER BY u.display_name COLLATE NOCASE ASC
            """,
            (current_user_id,)
        )
        friends = []
        for r in cursor.fetchall():
            friend_id = r[0]
            created_at = r[1]
            username = r[2]
            display_name = r[3] or r[2]
            avatar_url = r[4] or ""
            bio = r[5] or ""
            account_tier = r[6] or "free"
            recents_json = r[7]

            last_track = None
            if recents_json:
                try:
                    parsed_recents = json.loads(recents_json)
                    if isinstance(parsed_recents, list) and len(parsed_recents) > 0:
                        top = parsed_recents[0]
                        if isinstance(top, dict):
                            last_track = {
                                "id": str(top.get("id") or top.get("mediaId") or ""),
                                "title": str(top.get("title") or top.get("track_title") or ""),
                                "artist": str(top.get("artist") or top.get("track_artist") or ""),
                                "albumArtUrl": str(top.get("albumArtUrl") or top.get("cover_url") or top.get("album_art_url") or ""),
                                "timestamp": float(top.get("timestamp") or top.get("last_played_at") or 0.0)
                            }
                except Exception:
                    last_track = None

            is_listening = False
            with playback_sessions_lock:
                session = active_playback_sessions.get(friend_id)
                if session and (now - session.get("last_seen", 0)) <= PLAYBACK_SESSION_TTL_SECONDS and session.get("is_playing"):
                    is_listening = True
                    if session.get("track_title"):
                        last_track = {
                            "id": str(session.get("track_id", "")),
                            "title": str(session.get("track_title", "")),
                            "artist": "",
                            "albumArtUrl": "",
                            "timestamp": session.get("last_seen", now)
                        }

            friends.append({
                "id": friend_id,
                "username": username,
                "display_name": display_name,
                "avatar_url": avatar_url,
                "bio": bio,
                "account_tier": account_tier,
                "is_pro": account_tier in ("pro", "lifetime", "admin"),
                "friendship_created_at": created_at,
                "is_listening": is_listening,
                "last_track": last_track
            })

        return {"friends": friends, "count": len(friends)}


@app.get("/api/friends/requests")
def get_friend_requests(request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    current_user_id = user["id"]
    with _open_cache_db() as conn:
        in_cursor = conn.execute(
            """
            SELECT f.id, f.user_id, f.created_at, u.username, u.display_name, u.avatar_url, COALESCE(u.bio, ''), u.account_tier
            FROM friendships f
            JOIN users u ON f.user_id = u.id
            WHERE f.friend_id = ? AND f.status = 'pending'
            ORDER BY f.created_at DESC
            """,
            (current_user_id,)
        )
        incoming = []
        for r in in_cursor.fetchall():
            incoming.append({
                "request_id": r[0],
                "user_id": r[1],
                "created_at": r[2],
                "username": r[3],
                "display_name": r[4] or r[3],
                "avatar_url": r[5] or "",
                "bio": r[6] or "",
                "account_tier": r[7] or "free",
                "is_pro": (r[7] or "free") in ("pro", "lifetime", "admin")
            })

        out_cursor = conn.execute(
            """
            SELECT f.id, f.friend_id, f.created_at, u.username, u.display_name, u.avatar_url, COALESCE(u.bio, ''), u.account_tier
            FROM friendships f
            JOIN users u ON f.friend_id = u.id
            WHERE f.user_id = ? AND f.status = 'pending'
            ORDER BY f.created_at DESC
            """,
            (current_user_id,)
        )
        outgoing = []
        for r in out_cursor.fetchall():
            outgoing.append({
                "request_id": r[0],
                "user_id": r[1],
                "created_at": r[2],
                "username": r[3],
                "display_name": r[4] or r[3],
                "avatar_url": r[5] or "",
                "bio": r[6] or "",
                "account_tier": r[7] or "free",
                "is_pro": (r[7] or "free") in ("pro", "lifetime", "admin")
            })

        return {"incoming": incoming, "outgoing": outgoing}


@app.delete("/api/friends/{friend_id}")
def remove_friend(friend_id: str, request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    current_user_id = user["id"]
    target_friend_id = (friend_id or "").strip()
    if not target_friend_id:
        raise HTTPException(status_code=400, detail="ID amico non specificato.")

    with _open_cache_db() as conn:
        conn.execute(
            """
            DELETE FROM friendships 
            WHERE (user_id = ? AND friend_id = ?) OR (user_id = ? AND friend_id = ?)
            """,
            (current_user_id, target_friend_id, target_friend_id, current_user_id)
        )
        return {"status": "ok", "message": "Amicizia rimossa con successo."}


# === PARTY INVITATIONS ===

@app.post("/api/party/invitations")
async def send_party_invitation(req: PartyInvitePayload, request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    current_user_id = user["id"]
    code = (req.room_code or "").strip().upper()
    receiver_id = (req.receiver_id or "").strip()

    if not code or not receiver_id:
        raise HTTPException(status_code=400, detail="Codice stanza e destinatario richiesti.")
    if receiver_id == current_user_id:
        raise HTTPException(status_code=400, detail="Non puoi invitare te stesso al Party.")

    async with party_lock:
        _cleanup_party_rooms()
        room = party_rooms.get(code)
        if not room:
            raise HTTPException(status_code=404, detail="Stanza Sonora Party non attiva o terminata.")

    with _open_cache_db() as conn:
        receiver = conn.execute("SELECT id, username FROM users WHERE id = ?", (receiver_id,)).fetchone()
        if not receiver:
            raise HTTPException(status_code=404, detail="Utente destinatario non trovato.")

        now = time.time()
        existing = conn.execute(
            "SELECT id FROM party_invitations WHERE room_code = ? AND sender_id = ? AND receiver_id = ? AND status = 'pending' AND (? - created_at < 180)",
            (code, current_user_id, receiver_id, now)
        ).fetchone()
        if existing:
            return {"status": "ok", "invitation_id": existing[0], "message": "Invito già inviato."}

        invitation_id = f"pinv_{secrets.token_hex(8)}"
        conn.execute(
            """
            INSERT INTO party_invitations (id, room_code, sender_id, receiver_id, created_at, status)
            VALUES (?, ?, ?, ?, ?, 'pending')
            """,
            (invitation_id, code, current_user_id, receiver_id, now)
        )

        return {
            "status": "ok",
            "invitation_id": invitation_id,
            "room_code": code,
            "message": "Invito inviato con successo."
        }


@app.get("/api/party/invitations/pending")
async def get_pending_party_invitations(request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    current_user_id = user["id"]
    now = time.time()

    with _open_cache_db() as conn:
        cursor = conn.execute(
            """
            SELECT p.id, p.room_code, p.sender_id, p.created_at, u.username, u.display_name, u.avatar_url
            FROM party_invitations p
            JOIN users u ON p.sender_id = u.id
            WHERE p.receiver_id = ? AND p.status = 'pending'
            ORDER BY p.created_at DESC
            """,
            (current_user_id,)
        )
        rows = cursor.fetchall()

    active_invitations = []
    expired_ids = []

    async with party_lock:
        _cleanup_party_rooms()
        for r in rows:
            inv_id, room_code, sender_id, created_at, username, display_name, avatar_url = r
            room = party_rooms.get(room_code)
            if not room or (now - created_at > 600):
                expired_ids.append(inv_id)
            else:
                participants_count = len(room.get("participants", {}))
                active_invitations.append({
                    "id": inv_id,
                    "room_code": room_code,
                    "sender_id": sender_id,
                    "sender_username": username,
                    "sender_display_name": display_name or username,
                    "sender_avatar_url": avatar_url or "",
                    "created_at": created_at,
                    "participants_count": participants_count,
                    "is_playing": room.get("isPlaying", False)
                })

    if expired_ids:
        with _open_cache_db() as conn:
            conn.executemany("UPDATE party_invitations SET status = 'expired' WHERE id = ?", [(eid,) for eid in expired_ids])

    return {"invitations": active_invitations, "count": len(active_invitations)}


@app.post("/api/party/invitations/{invitation_id}/respond")
async def respond_party_invitation(invitation_id: str, req: PartyInviteRespondPayload, request: Request):
    user = _get_current_user(request)
    if not user:
        raise HTTPException(status_code=401, detail="Non autenticato.")

    current_user_id = user["id"]
    inv_id = (invitation_id or "").strip()
    action = (req.action or "").strip().lower()
    if action not in ("accept", "decline"):
        raise HTTPException(status_code=400, detail="Azione non valida (usa 'accept' o 'decline').")

    with _open_cache_db() as conn:
        inv = conn.execute(
            "SELECT id, room_code, sender_id, receiver_id, status FROM party_invitations WHERE id = ? AND receiver_id = ?",
            (inv_id, current_user_id)
        ).fetchone()
        if not inv:
            raise HTTPException(status_code=404, detail="Invito non trovato.")

        _, room_code, sender_id, _, status = inv
        if status != "pending":
            if status == "expired":
                raise HTTPException(status_code=400, detail="L'invito è scaduto o la stanza Party è già terminata.")
            raise HTTPException(status_code=400, detail=f"Invito già {status}.")

        if action == "accept":
            async with party_lock:
                _cleanup_party_rooms()
                room = party_rooms.get(room_code)
                if not room:
                    conn.execute("UPDATE party_invitations SET status = 'expired' WHERE id = ?", (inv_id,))
                    raise HTTPException(status_code=400, detail="La stanza Sonora Party è già terminata.")

            conn.execute("UPDATE party_invitations SET status = 'accepted' WHERE id = ?", (inv_id,))
            return {"status": "ok", "action": "accept", "room_code": room_code, "message": "Invito accettato."}
        else:
            conn.execute("UPDATE party_invitations SET status = 'declined' WHERE id = ?", (inv_id,))
            return {"status": "ok", "action": "decline", "room_code": room_code, "message": "Invito rifiutato."}


class AppVersionResponse(BaseModel):
    latest_version_code: int = 2
    latest_version_name: str = "1.1.0"
    min_required_version_code: int = 1
    title: str = "Aggiornamento Sonora Disponibile"
    release_notes: str = ""
    apk_url: str = ""
    sha256: str = ""
    is_mandatory: bool = False


DOWNLOADS_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "downloads")
try:
    os.makedirs(DOWNLOADS_DIR, exist_ok=True)
except Exception:
    DOWNLOADS_DIR = os.path.join(tempfile.gettempdir(), "sonora_downloads")
    try:
        os.makedirs(DOWNLOADS_DIR, exist_ok=True)
    except Exception:
        pass
_APK_HASH_CACHE = {"mtime": 0.0, "sha256": ""}


def _get_latest_apk_hash(apk_path: str) -> str:
    if not os.path.exists(apk_path):
        return ""
    try:
        mtime = os.path.getmtime(apk_path)
        if _APK_HASH_CACHE["mtime"] != mtime:
            hasher = hashlib.sha256()
            with open(apk_path, "rb") as f:
                while chunk := f.read(65536):
                    hasher.update(chunk)
            _APK_HASH_CACHE["mtime"] = mtime
            _APK_HASH_CACHE["sha256"] = hasher.hexdigest()
        return _APK_HASH_CACHE["sha256"]
    except Exception as e:
        logging.error("Errore calcolo SHA-256 APK: %s", e)
        return ""


@app.get("/api/app/version")
def get_app_version():
    apk_path = os.path.join(DOWNLOADS_DIR, "sonora-latest.apk")
    apk_hash = _get_latest_apk_hash(apk_path)
    public_base = CONFIGURED_PUBLIC_BASE_URL.rstrip('/') if CONFIGURED_PUBLIC_BASE_URL else "https://api.example.com"
    apk_url = f"{public_base}/api/app/download"

    # Default fallback constants
    default_version_code = 24
    default_version_name = "1.1.3"
    default_min_code = 1
    default_title = "Sonora v1.1.3 — Classifiche Live & Streaming Ultra-Rapido 🎵"
    default_release_notes = (
        "• 🏆 Classifiche Top Sempre Aggiornate: Integrazione feed ufficiali Deezer Charts per Top 50 Italia e Global\n"
        "• ⚡ Zero Latenza & Avvio Istantaneo: Cache dinamica SWR v8 e rimozione automatica dati obsoleti\n"
        "• 🎵 Affidabilità Streaming: Ottimizzazioni per la riproduzione multi-sorgente senza delay"
    )
    default_is_mandatory = False

    # 1. Check for version.json in DOWNLOADS_DIR with safe error handling
    file_data: dict[str, Any] = {}
    version_file = os.path.join(DOWNLOADS_DIR, "version.json")
    if os.path.exists(version_file):
        try:
            with open(version_file, "r", encoding="utf-8-sig") as vf:
                parsed = json.load(vf)
                if isinstance(parsed, dict):
                    file_data = parsed
        except (OSError, json.JSONDecodeError, UnicodeDecodeError) as e:
            logging.warning("Lettura version.json fallita, uso fallback: %s", e)

    # 2. Check environment variables
    env_code_str = os.environ.get("SONORA_APP_LATEST_VERSION_CODE")
    env_code = int(env_code_str) if env_code_str and env_code_str.isdigit() else None
    env_name = os.environ.get("SONORA_APP_LATEST_VERSION_NAME")
    env_min_str = os.environ.get("SONORA_APP_MIN_REQUIRED_VERSION_CODE")
    env_min_code = int(env_min_str) if env_min_str and env_min_str.isdigit() else None
    env_title = os.environ.get("SONORA_APP_TITLE")
    env_notes = os.environ.get("SONORA_APP_RELEASE_NOTES")
    env_mandatory_str = os.environ.get("SONORA_APP_IS_MANDATORY")
    env_mandatory = (env_mandatory_str.strip().lower() in ("true", "1", "yes")) if env_mandatory_str else None

    # Merge hierarchy: version.json > environment variable > fallback constant
    latest_version_code = file_data.get("latest_version_code") or file_data.get("versionCode") or env_code or default_version_code
    latest_version_name = file_data.get("latest_version_name") or file_data.get("versionName") or env_name or default_version_name
    min_required_version_code = file_data.get("min_required_version_code") or file_data.get("minVersionCode") or env_min_code or default_min_code
    title = file_data.get("title") or env_title or default_title
    release_notes = file_data.get("release_notes") or file_data.get("releaseNotes") or env_notes or default_release_notes
    is_mandatory = file_data.get("is_mandatory") if "is_mandatory" in file_data else (file_data.get("isMandatory") if "isMandatory" in file_data else (env_mandatory if env_mandatory is not None else default_is_mandatory))

    return {
        "latest_version_code": latest_version_code,
        "latest_version_name": latest_version_name,
        "min_required_version_code": min_required_version_code,
        "title": title,
        "release_notes": release_notes,
        "apk_url": apk_url,
        "sha256": file_data.get("sha256") or apk_hash,
        "is_mandatory": bool(is_mandatory)
    }


@app.api_route("/api/app/download", methods=["GET", "HEAD"])
def download_latest_apk():
    apk_path = os.path.join(DOWNLOADS_DIR, "sonora-latest.apk")
    if not os.path.exists(apk_path):
        raise HTTPException(status_code=404, detail="File APK non trovato sul server.")
    return FileResponse(
        path=apk_path,
        media_type="application/vnd.android.package-archive",
        filename="sonora-latest.apk"
    )


class CrashReportRequest(BaseModel):
    device_id: str | None = ""
    app_version: str | None = ""
    device_model: str | None = ""
    android_version: str | None = ""
    error_message: str | None = ""
    stack_trace: str | None = ""
    log_excerpt: str | None = ""


@app.post("/api/diagnostics/crash")
def report_crash(req: CrashReportRequest):
    now = time.time()
    # Trim inputs to prevent payload abuse (max 100KB per report)
    device_id = (req.device_id or "")[:128]
    app_version = (req.app_version or "")[:64]
    device_model = (req.device_model or "")[:128]
    android_version = (req.android_version or "")[:64]
    error_message = (req.error_message or "")[:500]
    stack_trace = (req.stack_trace or "")[:65536]
    log_excerpt = (req.log_excerpt or "")[:65536]

    try:
        with _open_cache_db() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS crash_reports (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    received_at REAL NOT NULL,
                    device_id TEXT,
                    app_version TEXT,
                    device_model TEXT,
                    android_version TEXT,
                    error_message TEXT,
                    stack_trace TEXT,
                    log_excerpt TEXT
                )
                """
            )
            conn.execute(
                """
                INSERT INTO crash_reports(received_at, device_id, app_version, device_model, android_version, error_message, stack_trace, log_excerpt)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (now, device_id, app_version, device_model, android_version, error_message, stack_trace, log_excerpt)
            )
            # Prune older reports, keeping the 200 most recent
            conn.execute(
                """
                DELETE FROM crash_reports WHERE id NOT IN (
                    SELECT id FROM crash_reports ORDER BY id DESC LIMIT 200
                )
                """
            )
        logging.warning("Crash report registrato da %s (%s - Android %s): %s", device_model, app_version, android_version, error_message)
        return {"status": "OK", "message": "Crash report salvato con successo"}
    except Exception as e:
        logging.error("Errore salvataggio crash report: %s", e)
        raise HTTPException(status_code=500, detail=f"Impossibile registrare il crash report: {e}")


@app.get("/api/admin/crashes")
def get_admin_crashes(request: Request, limit: int = 50, admin_key: str | None = None):
    # Verify admin key or api key
    key = admin_key or request.headers.get("x-admin-key") or request.headers.get("x-api-key") or request.query_params.get("admin_key") or request.query_params.get("api_key")
    valid_admin_key = ADMIN_API_KEY or API_KEY
    if not key or not valid_admin_key or not (
        (ADMIN_API_KEY and hmac.compare_digest(key, ADMIN_API_KEY)) or
        (API_KEY and hmac.compare_digest(key, API_KEY))
    ):
        raise HTTPException(status_code=403, detail="Non autorizzato. Chiave amministratore non valida.")

    try:
        with _open_cache_db() as conn:
            rows = conn.execute(
                """
                SELECT id, received_at, device_id, app_version, device_model, android_version, error_message, stack_trace, log_excerpt
                FROM crash_reports ORDER BY id DESC LIMIT ?
                """,
                (max(1, min(limit, 200)),)
            ).fetchall()

            reports = []
            for r in rows:
                reports.append({
                    "id": r[0],
                    "received_at": r[1],
                    "timestamp_readable": time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(r[1])),
                    "device_id": r[2],
                    "app_version": r[3],
                    "device_model": r[4],
                    "android_version": r[5],
                    "error_message": r[6],
                    "stack_trace": r[7],
                    "log_excerpt": r[8],
                })
            return {"count": len(reports), "crashes": reports}
    except Exception as e:
        logging.error("Errore lettura crash reports: %s", e)
        raise HTTPException(status_code=500, detail="Impossibile recuperare i crash report")


@app.post("/api/admin/flush-resolver-cache")
async def flush_resolver_cache(request: Request, q: Optional[str] = None):
    """
    Admin endpoint: flushes resolver cache (query_video_map) to force InnerTube re-resolution.
    - q=<query>  → deletes only that specific normalized query entry
    - (no q)     → deletes ALL entries (full table flush)
    Requires X-Admin-Key header.
    """
    admin_key = request.headers.get("X-Admin-Key", "")
    if not SONORA_ADMIN_KEY or admin_key != SONORA_ADMIN_KEY:
        raise HTTPException(status_code=403, detail="Forbidden")

    try:
        with _open_cache_db() as conn:
            if q:
                norm_q = normalize_search_query(q)
                deleted = conn.execute(
                    "DELETE FROM query_video_map WHERE query = ?", (norm_q,)
                ).rowcount
                logging.info("Admin flush-resolver-cache: deleted query '%s' (%d row)", norm_q, deleted)
                return {"flushed": deleted, "query": norm_q}
            else:
                deleted = conn.execute("DELETE FROM query_video_map").rowcount
                logging.info("Admin flush-resolver-cache: full flush (%d rows deleted)", deleted)
                return {"flushed": deleted, "query": "ALL"}
    except Exception as e:
        logging.error("flush-resolver-cache error: %s", e)
        raise HTTPException(status_code=500, detail=str(e))


def purge_expired_tombstones_and_events_chunked(cutoff_ts: float = 0, chunk_size: int = 250) -> int:
    """
    Rimuove atomicamente e a blocchi (throttled) gli eventi e i tombstones scaduti (> 30 giorni)
    senza causare lock prolungati di scrittura su SQLite WAL e senza eseguire VACUUM bloccante a runtime.
    """
    if cutoff_ts <= 0:
        cutoff_ts = time.time() - (30 * 86400)
    total_purged = 0
    try:
        while True:
            with db_write_transaction() as conn:
                cur = conn.execute(
                    """
                    DELETE FROM user_sync_events
                    WHERE rowid IN (
                        SELECT rowid FROM user_sync_events
                        WHERE created_at < ?
                        LIMIT ?
                    )
                    """,
                    (cutoff_ts, chunk_size)
                )
                deleted_count = cur.rowcount
                total_purged += deleted_count
                if deleted_count < chunk_size:
                    break
            time.sleep(0.01)

        with db_write_transaction() as conn:
            rows = conn.execute(
                "SELECT user_id, deleted_items_json FROM user_cloud_libraries WHERE deleted_items_json != '[]'"
            ).fetchall()
            for u_id, dj in rows:
                if not dj:
                    continue
                try:
                    items = json.loads(dj)
                    valid_items = []
                    changed = False
                    for item in items:
                        del_val = item.get("deleted_at", 0)
                        del_sec = del_val / 1000.0 if del_val > 10_000_000_000 else del_val
                        if del_sec >= cutoff_ts or del_sec < 1_000_000_000:
                            valid_items.append(item)
                        else:
                            changed = True
                    if changed:
                        conn.execute(
                            "UPDATE user_cloud_libraries SET deleted_items_json = ? WHERE user_id = ?",
                            (json.dumps(valid_items), u_id)
                        )
                except Exception:
                    pass
    except Exception as e:
        logging.warning("Errore durante purge_expired_tombstones_and_events_chunked: %s", e)
    return total_purged


@app.post("/api/admin/maintenance/purge-tombstones")
async def admin_purge_tombstones(request: Request, days: int = 30):
    admin_key = request.headers.get("X-Admin-Key", "")
    if not SONORA_ADMIN_KEY or admin_key != SONORA_ADMIN_KEY:
        raise HTTPException(status_code=403, detail="Forbidden")
    cutoff_ts = time.time() - (days * 86400)
    purged = purge_expired_tombstones_and_events_chunked(cutoff_ts)
    return {"status": "ok", "purged_events": purged, "cutoff_timestamp": cutoff_ts}


if __name__ == "__main__":
    import uvicorn
    uvicorn.run(app, host="0.0.0.0", port=8000)
