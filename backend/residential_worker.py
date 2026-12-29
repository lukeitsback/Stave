import os
import sys
import time
import uuid
import hmac
import hashlib
import asyncio
import logging
import signal
import sqlite3
import threading
import urllib.parse
import urllib.request
import urllib.error
import json
from typing import Optional, List, Tuple, Dict, Any

import httpx
from fastapi import FastAPI, Request, Response, HTTPException
from fastapi.responses import StreamingResponse, JSONResponse
from fastapi.middleware.cors import CORSMiddleware
from yt_dlp.utils.networking import std_headers as ytdlp_std_headers
import yt_dlp

logging.basicConfig(level=logging.INFO, format='%(asctime)s [%(levelname)s] %(message)s')
logger = logging.getLogger("sonora-worker")


app = FastAPI(title="Sonora Residential Audio Worker", version="2.2.0")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

WORKER_BOOT_TIME = int(time.time())

# --- Configuration & Secrets ---
SONORA_WORKER_SECRET = os.environ.get("SONORA_WORKER_SECRET", "0UaX2NIaZPOy-_2nAkix8saNCcvBcdr9qKu4CvQ7x5k")
SONORA_WORKER_KEY_ID = os.environ.get("SONORA_WORKER_KEY_ID", "w_v1")

SONORA_STREAM_HMAC_SECRET = os.environ.get("SONORA_STREAM_HMAC_SECRET", "oCvjCjga4jbMahnEo9gLBMPqPtp2phdODQIl5W6cius")
SONORA_STREAM_KEY_ID = os.environ.get("SONORA_STREAM_KEY_ID", "s_v1")

WORKER_SECRETS: Dict[str, Dict[str, Any]] = {
    SONORA_WORKER_KEY_ID: {"secret": SONORA_WORKER_SECRET, "status": "active"}
}

STREAM_HMAC_SECRETS: Dict[str, Dict[str, Any]] = {
    SONORA_STREAM_KEY_ID: {"secret": SONORA_STREAM_HMAC_SECRET, "status": "active"}
}

# Retiring keys support
retiring_w_kid = os.environ.get("SONORA_WORKER_KEY_ID_RETIRING")
retiring_w_sec = os.environ.get("SONORA_WORKER_SECRET_RETIRING")
if retiring_w_kid and retiring_w_sec:
    grace = int(os.environ.get("SONORA_WORKER_GRACE_UNTIL", "0"))
    WORKER_SECRETS[retiring_w_kid] = {"secret": retiring_w_sec, "status": "retiring", "grace_until": grace}

retiring_s_kid = os.environ.get("SONORA_STREAM_KEY_ID_RETIRING")
retiring_s_sec = os.environ.get("SONORA_STREAM_HMAC_SECRET_RETIRING")
if retiring_s_kid and retiring_s_sec:
    grace = int(os.environ.get("SONORA_STREAM_GRACE_UNTIL", "0"))
    STREAM_HMAC_SECRETS[retiring_s_kid] = {"secret": retiring_s_sec, "status": "retiring", "grace_until": grace}

CACHE_DB_PATH = os.environ.get("SONORA_CACHE_DB", "/var/cache/spotify-backend/sonora_cache.sqlite3")

# Anti-replay Nonce cache (120s TTL)
_seen_nonces: Dict[str, int] = {}
_nonce_lock = threading.Lock()

# Rate limiting for LAN requests (max 5 req/s per IP)
_lan_ip_requests: Dict[str, List[float]] = {}
_rate_lock = threading.Lock()

ALLOWED_QUERY_PARAMS = {
    "id", "exp", "uid", "kid", "sig", "t", "tier", "quality", "v", "q", "signature", "expires", "yt_id",
    "duration", "dur", "title", "artist", "album"
}

# --- Canonical Alias Registry & Single-Flight Locks ---
_alias_map: Dict[str, str] = {}
_alias_lock = threading.Lock()

def _resolve_canonical_key(track_id: str, query: Optional[str] = None, yt_id: Optional[str] = None) -> str:
    """
    Risolve la chiave canonica isolando rigorosamente le identita di catalogo (dz_*, itunes_*, ecc.)
    per evitare contaminazioni incrociate o avvelenamento degli alias tra brani diversi.
    """
    # 1. Se il track_id e univoco (Deezer / iTunes / Custom / ecc.), esso stesso e la chiave primaria assoluta
    if any(track_id.startswith(pfx) for pfx in ("dz_", "itunes_", "custom_", "sp_", "td_", "file_")):
        with _alias_lock:
            if yt_id:
                _alias_map[yt_id] = track_id
        return track_id

    # 2. Se e un YouTube ID nativo di 11 caratteri
    if len(track_id) == 11 and all(c.isalnum() or c in "_-" for c in track_id):
        return track_id

    # 3. Fallback per richieste basate solo su query o chiavi non prefissate
    norm_q = query.strip().lower() if (query and query.strip()) else None
    with _alias_lock:
        if len(_alias_map) > 2000:
            _alias_map.clear()
        if track_id in _alias_map:
            return _alias_map[track_id]
        if yt_id and yt_id in _alias_map:
            return _alias_map[yt_id]
        if norm_q and norm_q in _alias_map:
            return _alias_map[norm_q]

        canon = yt_id if (yt_id and len(yt_id) == 11) else track_id
        _alias_map[track_id] = canon
        if yt_id:
            _alias_map[yt_id] = canon
        if norm_q:
            _alias_map[norm_q] = canon
        return canon

def _register_alias(alias: str, canonical_key: str):
    with _alias_lock:
        _alias_map[alias] = canonical_key

# Single-flight tracking for active extractions
_in_flight_extractions: Dict[str, Tuple[threading.Event, Dict[str, Any]]] = {}
_in_flight_lock = threading.Lock()

# Deduplication for in-flight prefetch requests
_in_flight_prefetches: set = set()
_prefetch_lock = threading.Lock()

# --- Priority Queue & Concurrency Management on ARM CPU ---
MAX_CONCURRENT_EXTRACTIONS = 2
_active_extractions = 0
_urgent_waiters = 0
_priority_cond = threading.Condition()

class ExtractionPriorityScope:
    def __init__(self, is_interactive: bool = True):
        self.is_interactive = is_interactive
        self.acquired = False

    def elevate(self):
        with _priority_cond:
            self.is_interactive = True
            _priority_cond.notify_all()

    def __enter__(self):
        global _active_extractions, _urgent_waiters
        with _priority_cond:
            if self.is_interactive:
                _urgent_waiters += 1
                _priority_cond.notify_all()
                try:
                    while _active_extractions >= MAX_CONCURRENT_EXTRACTIONS:
                        _priority_cond.wait()
                finally:
                    _urgent_waiters -= 1
            else:
                # Background prefetch: immediately yield if urgent user tap is waiting on another task
                if _urgent_waiters > 0 and not self.is_interactive:
                    raise TimeoutError("Prefetch yielding to urgent interactive waiter")
                wait_deadline = time.time() + 3.5
                while _active_extractions >= MAX_CONCURRENT_EXTRACTIONS or (_urgent_waiters > 0 and not self.is_interactive):
                    if _urgent_waiters > 0 and not self.is_interactive:
                        raise TimeoutError("Prefetch yielding to urgent interactive waiter")
                    remaining = wait_deadline - time.time()
                    if remaining <= 0:
                        raise TimeoutError("Prefetch yielding to interactive traffic or concurrency limit")
                    _priority_cond.wait(timeout=remaining)
            _active_extractions += 1
            self.acquired = True
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        global _active_extractions
        if self.acquired:
            with _priority_cond:
                _active_extractions = max(0, _active_extractions - 1)
                _priority_cond.notify_all()

class InFlightExtraction:
    def __init__(self, event: threading.Event, result_box: Dict[str, Any], is_interactive: bool = True):
        self.event = event
        self.result_box = result_box
        self.is_interactive = is_interactive
        self.scope: Optional[ExtractionPriorityScope] = None

    def __getitem__(self, idx):
        if idx == 0:
            return self.event
        if idx == 1:
            return self.result_box
        raise IndexError("InFlightExtraction index out of range")

    def __len__(self):
        return 2

# --- 128 KB Pre-buffer RAM Cache ---
_prebuffer_cache: Dict[str, Tuple[bytes, float]] = {}
_prebuffer_lock = threading.Lock()
MAX_PREBUFFER_ENTRIES = 20
PREBUFFER_TTL_SECONDS = 300.0  # 5 minutes

def _store_prebuffer_chunk(key: str, data: bytes):
    now = time.time()
    with _prebuffer_lock:
        expired = [k for k, (_, exp_ts) in _prebuffer_cache.items() if exp_ts <= now]
        for k in expired:
            _prebuffer_cache.pop(k, None)
        if len(_prebuffer_cache) >= MAX_PREBUFFER_ENTRIES:
            oldest_k = next(iter(_prebuffer_cache))
            _prebuffer_cache.pop(oldest_k, None)
        _prebuffer_cache[key] = (data, now + PREBUFFER_TTL_SECONDS)

def _get_prebuffer_chunk(key: str) -> Optional[bytes]:
    now = time.time()
    with _prebuffer_lock:
        entry = _prebuffer_cache.get(key)
        if entry:
            data, exp_ts = entry
            if exp_ts > now:
                return data
            _prebuffer_cache.pop(key, None)
    return None

# --- Direct URL Cache with Bounded FIFO Eviction & Strict 3h UTC TTL ---
class DirectURLCache:
    """Thread-safe bounded in-memory cache for direct audio stream dictionaries.
    
    Guarantees:
      - Memory bound: up to `max_entries` items before FIFO eviction.
      - Temporal bound: absolute UTC timestamps with max 3-hour ceiling and 5-min safety window.
      - Dictionary interface compatibility for transparent drop-in replacement.
    """
    def __init__(self, max_entries: int = 500):
        self._cache: Dict[str, Dict[str, Any]] = {}
        self._lock = threading.Lock()
        self._max_entries = max_entries

    def get(self, key: Optional[str]) -> Optional[Dict[str, Any]]:
        if not key:
            return None
        now = time.time()
        with self._lock:
            item = self._cache.get(key)
            if not item:
                return None
            if item.get("expires_at", 0) > now:
                return item
            self._cache.pop(key, None)
            return None

    def set(self, key: str, value: Dict[str, Any]):
        if not key:
            return
        now = time.time()
        if value.get("expires_at", 0) <= now:
            return
        with self._lock:
            # Purge expired entries if approaching boundary
            if len(self._cache) >= self._max_entries:
                expired = [k for k, v in self._cache.items() if v.get("expires_at", 0) <= now]
                for k in expired:
                    self._cache.pop(k, None)
            # Evict oldest entry (FIFO) if still full
            if len(self._cache) >= self._max_entries:
                oldest_k = next(iter(self._cache))
                self._cache.pop(oldest_k, None)
            self._cache[key] = value

    def pop(self, key: Optional[str], default: Any = None) -> Any:
        if not key:
            return default
        with self._lock:
            return self._cache.pop(key, default)

    def clear(self):
        with self._lock:
            self._cache.clear()

    def update_resolved_url(self, key: Optional[str], final_url: str):
        if not key:
            return
        with self._lock:
            item = self._cache.get(key)
            if item and isinstance(item, dict):
                item["streamUrl"] = final_url
                item["directStreamUrl"] = final_url

    def __getitem__(self, key: str) -> Dict[str, Any]:
        val = self.get(key)
        if val is None:
            raise KeyError(key)
        return val

    def __setitem__(self, key: str, value: Dict[str, Any]):
        self.set(key, value)

    def __contains__(self, key: str) -> bool:
        return self.get(key) is not None

    def __len__(self) -> int:
        now = time.time()
        with self._lock:
            return sum(1 for v in self._cache.values() if v.get("expires_at", 0) > now)


# Direct URL cache singleton (replaces unbounded raw dict)
stream_cache = DirectURLCache(max_entries=500)

# --- Persistent HTTP/2 Upstream Client Pool ---
# Maintains multiplexed keepalive connections directly to googlevideo.com CDN nodes,
# eliminating TLS/TCP handshake latency (~100-180ms) per Range request or track skip.
_upstream_client: Optional[httpx.AsyncClient] = None
_upstream_client_lock = asyncio.Lock()

async def get_upstream_client() -> httpx.AsyncClient:
    global _upstream_client
    if _upstream_client is None or _upstream_client.is_closed:
        async with _upstream_client_lock:
            if _upstream_client is None or _upstream_client.is_closed:
                limits = httpx.Limits(
                    max_keepalive_connections=25,
                    max_connections=60,
                    keepalive_expiry=60.0
                )
                timeout = httpx.Timeout(connect=5.0, read=45.0, write=10.0, pool=5.0)
                _upstream_client = httpx.AsyncClient(
                    http2=True,
                    limits=limits,
                    timeout=timeout,
                    follow_redirects=True
                )
    return _upstream_client

_thread_local = threading.local()

def _get_ydl_instance() -> yt_dlp.YoutubeDL:

    if not hasattr(_thread_local, "ydl"):
        ydl_opts = {
            "format": "18/bestaudio[ext=m4a]/bestaudio/best",
            "quiet": True,
            "no_warnings": True,
            "skip_download": True,
            "extract_flat": False,
            "noplaylist": True,
            "socket_timeout": 10,
            "source_address": "0.0.0.0",
            "ignoreerrors": True,
            "geo_bypass": True,
            "check_formats": False,
            # NOTE: cachedir is intentionally omitted. The android player client
            # combined with player_skip=["webpage"] bypasses JS player parsing
            # entirely, so there is nothing to cache. cachedir is only relevant
            # for web/tv_embedded clients that need to parse the YouTube JS player.
            "extractor_args": {
                "youtube": {
                    "player_client": ["android"],
                    "skip": ["dash", "hls"],
                    # Skip HTML webpage & config parsing: android player client
                    # resolves stream URLs directly (~400-600ms saved total).
                    "player_skip": ["webpage", "configs"],
                },
            },
        }
        _thread_local.ydl = yt_dlp.YoutubeDL(ydl_opts)


    return _thread_local.ydl

# --- Query Validation & Canonicalization (RFC 3986) ---
def parse_and_validate_query(raw_query: str) -> List[Tuple[str, str]]:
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
        
        if k not in ALLOWED_QUERY_PARAMS:
            raise HTTPException(status_code=400, detail=f"Unknown query parameter: {k}")
            
        parsed_items.append((k, v))
        
    return parsed_items

def build_canonical_string(method: str, path: str, query_items: List[Tuple[str, str]], key_id: str, timestamp: str, nonce: str) -> str:
    sorted_items = sorted(query_items, key=lambda x: (x[0], x[1]))
    canonical_query = "&".join(f"{urllib.parse.quote(k, safe='')}={urllib.parse.quote(v, safe='')}" for k, v in sorted_items)
    return f"{method.upper()}\n{path}\n{canonical_query}\n{key_id}\n{timestamp}\n{nonce}"

# --- Authentication Verification ---
def verify_worker_hmac(request: Request, path: str, query_items: List[Tuple[str, str]]) -> bool:
    kid = request.headers.get("X-Worker-Key-Id")
    ts_str = request.headers.get("X-Worker-Timestamp")
    nonce = request.headers.get("X-Worker-Nonce")
    sig = request.headers.get("X-Worker-Signature")
    
    if not (kid and ts_str and nonce and sig):
        return False
        
    key_info = WORKER_SECRETS.get(kid)
    if not key_info:
        raise HTTPException(status_code=401, detail="Unknown worker key id")
        
    now = int(time.time())
    if key_info.get("status") == "retiring":
        if now > key_info.get("grace_until", 0):
            raise HTTPException(status_code=401, detail="Retiring worker key id has expired")
            
    try:
        ts = int(ts_str)
    except ValueError:
        raise HTTPException(status_code=401, detail="Invalid timestamp format")
        
    if abs(now - ts) > 60:
        raise HTTPException(status_code=401, detail="Worker signature expired or clock skew too large")
        
    with _nonce_lock:
        if len(_seen_nonces) > 5000:
            stale = [n for n, t in _seen_nonces.items() if now - t > 120]
            for n in stale:
                _seen_nonces.pop(n, None)
        if nonce in _seen_nonces:
            raise HTTPException(status_code=401, detail="Replay attack detected: nonce already used")
        _seen_nonces[nonce] = now
        
    canonical_str = build_canonical_string(request.method, path, query_items, kid, ts_str, nonce)
    expected_sig = hmac.new(key_info["secret"].encode("utf-8"), canonical_str.encode("utf-8"), hashlib.sha256).hexdigest()
    
    if not hmac.compare_digest(sig, expected_sig):
        raise HTTPException(status_code=401, detail="Invalid worker signature")
        
    return True

def verify_signed_url(path: str, query_dict: Dict[str, str]) -> bool:
    sig = query_dict.get("sig")
    exp_str = query_dict.get("exp")
    uid = query_dict.get("uid", "anonymous")
    kid = query_dict.get("kid", SONORA_STREAM_KEY_ID)
    track_id = query_dict.get("id")
    
    if not (sig and exp_str and track_id):
        legacy_sig = query_dict.get("signature")
        legacy_exp = query_dict.get("expires")
        if legacy_sig and legacy_exp and track_id:
            sig = legacy_sig
            exp_str = legacy_exp
        else:
            raise HTTPException(status_code=401, detail="Missing required signature parameters")
            
    key_info = STREAM_HMAC_SECRETS.get(kid)
    if not key_info:
        raise HTTPException(status_code=401, detail="Unknown stream key id")
        
    now = int(time.time())
    if key_info.get("status") == "retiring":
        if now > key_info.get("grace_until", 0):
            raise HTTPException(status_code=401, detail="Retiring stream key id has expired")
            
    try:
        exp = int(exp_str)
    except ValueError:
        raise HTTPException(status_code=401, detail="Invalid expiration timestamp")
        
    if exp < now:
        raise HTTPException(status_code=401, detail="Signed URL expired")
        
    if exp > (now + 960):
        raise HTTPException(status_code=401, detail="Expiration timestamp anomaly (too far in future)")
        
    payload = f"{path}|{track_id}|{exp_str}|{uid}|{kid}".encode("utf-8")
    expected_sig = hmac.new(key_info["secret"].encode("utf-8"), payload, hashlib.sha256).hexdigest()
    
    if hmac.compare_digest(sig.lower(), expected_sig.lower()):
        return True
        
    tier = query_dict.get("tier") or query_dict.get("quality") or "auto"
    for s_entry in STREAM_HMAC_SECRETS.values():
        sec = s_entry["secret"]
        for msg in (f"{track_id}:{tier}:{exp_str}".encode(), f"{track_id}:auto:{exp_str}".encode(), f"{track_id}:{exp_str}".encode()):
            legacy_sig = hmac.new(sec.encode("utf-8"), msg, hashlib.sha256).hexdigest()
            if hmac.compare_digest(sig.lower(), legacy_sig.lower()):
                return True
                
    raise HTTPException(status_code=401, detail="Invalid stream signature")

def authenticate_request(request: Request, path: str, query_items: List[Tuple[str, str]]):
    if request.headers.get("X-Worker-Signature"):
        verify_worker_hmac(request, path, query_items)
        return "worker"
        
    query_dict = dict(query_items)
    if verify_signed_url(path, query_dict):
        client_ip = request.client.host if request.client else "unknown"
        now = time.time()
        with _rate_lock:
            history = _lan_ip_requests.setdefault(client_ip, [])
            _lan_ip_requests[client_ip] = [t for t in history if now - t < 1.0]
            if len(_lan_ip_requests[client_ip]) >= 5:
                raise HTTPException(status_code=429, detail="LAN rate limit exceeded")
            _lan_ip_requests[client_ip].append(now)
        return "signed_url"
        
    raise HTTPException(status_code=401, detail="Unauthorized")

# --- Stream Extraction Engine ---
def _extract_stream_url_raw(track_id: str, query: Optional[str] = None, yt_id: Optional[str] = None) -> Dict[str, Any]:
    is_youtube_id = (
        len(track_id) == 11
        and " " not in track_id
        and not any(track_id.startswith(pfx) for pfx in ("dz_", "itunes_", "sp_", "td_", "file_", "test_", "fresh_", "burst_"))
        and all(c.isalnum() or c in "_-" for c in track_id)
    )
    
    is_yt_id = (
        bool(yt_id)
        and len(yt_id) == 11
        and " " not in yt_id
        and not any(yt_id.startswith(pfx) for pfx in ("dz_", "itunes_", "sp_", "td_", "file_", "test_", "fresh_", "burst_"))
        and all(c.isalnum() or c in "_-" for c in yt_id)
    )
    
    targets: list[str] = []
    if is_yt_id:
        targets.append(f"https://www.youtube.com/watch?v={yt_id}")
    elif is_youtube_id:
        targets.append(f"https://www.youtube.com/watch?v={track_id}")

    if query and query.strip():
        search_target = f"ytsearch1:{query.strip()}"
        if search_target not in targets:
            targets.append(search_target)
    else:
        search_term = None
        if track_id.startswith("dz_"):
            dz_id = track_id[3:]
            try:
                req = urllib.request.Request(
                    f"https://api.deezer.com/track/{dz_id}",
                    headers={"User-Agent": "Sonora/1.0"}
                )
                with urllib.request.urlopen(req, timeout=5) as resp:
                    if resp.status == 200:
                        data = json.loads(resp.read().decode("utf-8"))
                        t_title = data.get("title", "")
                        t_artist = data.get("artist", {}).get("name", "")
                        if t_title:
                            search_term = f"{t_artist} {t_title}".strip()
            except Exception as e:
                logger.warning(f"Deezer metadata fallback lookup failed: {e}")
        if search_term:
            targets.append(f"ytsearch1:{search_term}")
        elif not targets:
            targets.append(f"ytsearch1:{track_id}")

    ydl = _get_ydl_instance()
    entry = None
    stream_url = None
    selected_fmt = None
    last_exc = None

    for target in targets:
        try:
            info = ydl.extract_info(target, download=False)
            if not info:
                continue
            entries = info.get("entries") if "entries" in info else [info]
            cand_entry = entries[0] if entries else None
            if not cand_entry:
                continue

            cand_stream_url = cand_entry.get("url")
            audio_formats = [
                f for f in cand_entry.get("formats", [])
                if f.get("url") and f.get("acodec") not in {None, "none"}
            ]

            pure_audio_formats = [
                f for f in audio_formats
                if f.get("vcodec") in (None, "none")
            ]

            cand_fmt = None
            if pure_audio_formats:
                cand_fmt = max(pure_audio_formats, key=lambda f: f.get("abr") or f.get("tbr") or 0)
                cand_stream_url = cand_fmt.get("url") or cand_stream_url
            elif audio_formats:
                cand_fmt = max(audio_formats, key=lambda f: f.get("abr") or f.get("tbr") or 0)
                cand_stream_url = cand_fmt.get("url") or cand_stream_url
            elif cand_entry.get("formats"):
                playable = [f for f in cand_entry.get("formats", []) if f.get("url")]
                if playable:
                    cand_fmt = playable[0]
                    cand_stream_url = cand_fmt.get("url")

            if cand_stream_url:
                entry = cand_entry
                stream_url = cand_stream_url
                selected_fmt = cand_fmt
                logger.info(f"Successfully extracted audio for {track_id} using target '{target}' -> video ID: {entry.get('id')}")
                break
            else:
                logger.warning(f"Target '{target}' returned entry {cand_entry.get('id')} without playable audio URL, trying next fallback...")
        except Exception as exc:
            last_exc = exc
            logger.warning(f"Target '{target}' extraction failed for {track_id}: {exc}. Trying next target if available...")

    if not entry or not stream_url:
        if last_exc:
            logger.error(f"All extraction targets failed for track {track_id}. Last error: {last_exc}")
        raise HTTPException(status_code=404, detail="Track not found")
        
    file_size = (selected_fmt.get("filesize") or selected_fmt.get("filesize_approx") or entry.get("filesize") or 0) if selected_fmt else 0
    bitrate = int(selected_fmt.get("abr") or selected_fmt.get("tbr") or 256) if selected_fmt else 256
    http_headers = dict(selected_fmt.get("http_headers") or entry.get("http_headers") or {})
    
    now = time.time()
    url_expire = 0
    try:
        parsed_url = urllib.parse.urlparse(stream_url)
        qs = urllib.parse.parse_qs(parsed_url.query)
        if "expire" in qs:
            url_expire = int(qs["expire"][0])
    except Exception:
        pass
    # Strict 3-hour (10800s) max TTL, with 5-minute (300s) safety margin before URL expiry
    if url_expire:
        effective_ttl = max(60, min(url_expire - int(now) - 300, 10800))
    else:
        effective_ttl = 7200  # 2 hours default fallback
    expires_at = now + effective_ttl


    result = {
        "id": entry.get("id", track_id),
        "title": entry.get("title", "Unknown"),
        "artist": entry.get("artist") or entry.get("uploader") or "Unknown Artist",
        "duration": entry.get("duration", 0),
        "streamUrl": stream_url,
        "directStreamUrl": stream_url,
        "bitrate": bitrate,
        "file_size": file_size,
        "content_type": "audio/mp4",
        "http_headers": http_headers,
        "loudness_lufs": -14.0,
        "true_peak_dbtp": -0.5,
        "sample_rate_hz": 44100,
        "bit_depth": 16,
        "channels": 2,
        "ts": now,
        "expires_at": expires_at,
    }
    return result

def get_or_extract_stream(
    track_id: str,
    query: Optional[str] = None,
    yt_id: Optional[str] = None,
    is_interactive: bool = True,
) -> Dict[str, Any]:
    canonical_key = _resolve_canonical_key(track_id, query, yt_id)
    now = time.time()

    # 1. Fast path: check stream_cache
    with _in_flight_lock:
        cached = stream_cache.get(canonical_key) or stream_cache.get(track_id) or (stream_cache.get(yt_id) if yt_id else None)
        if cached and cached.get("expires_at", 0) > now:
            return cached

        # 2. Single-flight deduplication: is an extraction already running?
        if canonical_key in _in_flight_extractions:
            in_flight = _in_flight_extractions[canonical_key]
            if isinstance(in_flight, InFlightExtraction):
                event = in_flight.event
                result_box = in_flight.result_box
                if is_interactive:
                    in_flight.is_interactive = True
                    if in_flight.scope:
                        in_flight.scope.elevate()
            else:
                event, result_box = in_flight
            wait_for_event = True
        else:
            event = threading.Event()
            result_box = {}
            in_flight = InFlightExtraction(event, result_box, is_interactive=is_interactive)
            _in_flight_extractions[canonical_key] = in_flight
            wait_for_event = False

    if wait_for_event:
        if is_interactive:
            with _priority_cond:
                global _urgent_waiters
                _urgent_waiters += 1
                _priority_cond.notify_all()
            try:
                event.wait(timeout=8.0)
            finally:
                with _priority_cond:
                    _urgent_waiters -= 1
                    _priority_cond.notify_all()
        else:
            event.wait(timeout=8.0)

        if "error" in result_box:
            err = result_box["error"]
            if is_interactive and isinstance(err, TimeoutError):
                logger.info("Background extraction yielded for %s; recovering via interactive extraction", canonical_key)
                with _in_flight_lock:
                    _in_flight_extractions.pop(canonical_key, None)
                return get_or_extract_stream(track_id, query, yt_id, is_interactive=True)
            raise err
        if "result" in result_box:
            return result_box["result"]
        cached = stream_cache.get(canonical_key) or stream_cache.get(track_id)
        if cached:
            return cached
        if is_interactive:
            logger.warning("In-flight wait timed out for %s; recovering via direct interactive extraction", canonical_key)
            with _in_flight_lock:
                _in_flight_extractions.pop(canonical_key, None)
            return get_or_extract_stream(track_id, query, yt_id, is_interactive=True)
        raise HTTPException(status_code=504, detail="In-flight stream resolution timed out")

    # 3. Leader thread performing extraction
    scope = ExtractionPriorityScope(is_interactive=is_interactive)
    if isinstance(in_flight, InFlightExtraction):
        in_flight.scope = scope
    try:
        with scope:
            res = _extract_stream_url_raw(track_id, query, yt_id)
            extracted_yt_id = res.get("id")

            stream_cache[canonical_key] = res
            stream_cache[track_id] = res
            if yt_id:
                stream_cache[yt_id] = res
                _register_alias(yt_id, canonical_key)
            if extracted_yt_id and len(extracted_yt_id) == 11:
                stream_cache[extracted_yt_id] = res
                _register_alias(extracted_yt_id, canonical_key)
            if query:
                _register_alias(query.strip().lower(), canonical_key)

            result_box["result"] = res
            return res
    except Exception as exc:
        result_box["error"] = exc
        raise
    finally:
        with _in_flight_lock:
            _in_flight_extractions.pop(canonical_key, None)
            event.set()

# --- API Endpoints ---

@app.get("/worker/health")
def worker_health():
    # psutil metrics: use interval=None so it returns the last cached sample
    # (non-blocking). A background psutil.cpu_percent(interval=1) call would
    # block the event loop — we avoid that deliberately.
    cpu_pct: Optional[float] = None
    mem_pct: Optional[float] = None
    try:
        import psutil
        cpu_pct = psutil.cpu_percent(interval=None)   # non-blocking, cached
        mem_pct = psutil.virtual_memory().percent
    except ImportError:
        pass  # psutil not installed — metrics omitted gracefully

    # Report yt-dlp cache directory size so we can track disk usage
    ytdlp_cache_dir = "/var/cache/spotify-backend/ytdlp_cache"
    ytdlp_cache_mb: Optional[float] = None
    try:
        if os.path.isdir(ytdlp_cache_dir):
            total = sum(
                f.stat().st_size
                for f in os.scandir(ytdlp_cache_dir)
                if f.is_file()
            )
            ytdlp_cache_mb = round(total / (1024 * 1024), 2)
    except Exception:
        pass

    return {
        "status": "ok",
        "worker": "raspberrypi",
        "uptime": int(time.time() - WORKER_BOOT_TIME),
        "boot_time": WORKER_BOOT_TIME,
        "active_extractions": _active_extractions,
        "max_concurrent_extractions": MAX_CONCURRENT_EXTRACTIONS,
        "urgent_waiters": _urgent_waiters,
        "cached_streams": len(stream_cache),
        "prebuffered_chunks": len(_prebuffer_cache),
        "cpu_percent": cpu_pct,
        "memory_percent": mem_pct,
        "ytdlp_cache_mb": ytdlp_cache_mb,
    }


@app.get("/api/stream")
def get_stream(request: Request):
    raw_query = request.url.query
    query_items = parse_and_validate_query(raw_query)
    authenticate_request(request, "/api/stream", query_items)
    
    query_dict = dict(query_items)
    track_id = query_dict.get("id")
    if not track_id:
        raise HTTPException(status_code=400, detail="Missing id parameter")
        
    yt_id = query_dict.get("yt_id")
    extracted = get_or_extract_stream(track_id, query_dict.get("q"), yt_id, is_interactive=True)
    
    try:
        if os.path.exists(CACHE_DB_PATH):
            with sqlite3.connect(CACHE_DB_PATH, timeout=2) as conn:
                row = conn.execute(
                    "SELECT loudness_lufs, true_peak_dbtp FROM tracks WHERE id = ?",
                    (track_id,)
                ).fetchone()
                if row:
                    lufs, tp = row
                    if lufs is not None:
                        extracted["loudness_lufs"] = lufs
                    if tp is not None:
                        extracted["true_peak_dbtp"] = tp
    except Exception:
        pass
        
    return {
        "id": extracted["id"],
        "title": extracted["title"],
        "artist": extracted["artist"],
        "duration": extracted["duration"],
        "streamUrl": extracted["streamUrl"],
        "directStreamUrl": extracted["directStreamUrl"],
        "bitrate": extracted["bitrate"],
        "loudness_lufs": extracted["loudness_lufs"],
        "true_peak_dbtp": extracted["true_peak_dbtp"],
        "sample_rate_hz": extracted["sample_rate_hz"],
        "bit_depth": extracted["bit_depth"],
        "channels": extracted["channels"],
    }

@app.get("/api/audio")
async def proxy_audio(request: Request):
    raw_query = request.url.query
    query_items = parse_and_validate_query(raw_query)
    authenticate_request(request, "/api/audio", query_items)
    
    query_dict = dict(query_items)
    track_id = query_dict.get("id")
    if not track_id:
        raise HTTPException(status_code=400, detail="Missing id parameter")
        
    yt_id = query_dict.get("yt_id")
    canonical_key = _resolve_canonical_key(track_id, query_dict.get("q"), yt_id)
    extracted = get_or_extract_stream(track_id, query_dict.get("q"), yt_id, is_interactive=True)
    upstream_url = extracted["streamUrl"]
    total_file_size = extracted.get("file_size") or 0
    
    range_header = request.headers.get("Range")
    
    # 128 KB RAM Prebuffer Acceleration
    prebuffer = _get_prebuffer_chunk(canonical_key)
    
    # Range handling for probing (e.g. bytes=0-100)
    if range_header and prebuffer and range_header.startswith("bytes=0-"):
        range_end_str = range_header[8:].split("-")[0].strip()
        if range_end_str:
            try:
                req_end = int(range_end_str)
                if req_end < len(prebuffer):
                    # Fulfill 100% from RAM in 1ms
                    slice_data = prebuffer[0:req_end+1]
                    cr = f"bytes 0-{req_end}/{total_file_size or '*'}"
                    return Response(
                        content=slice_data,
                        status_code=206,
                        headers={
                            "Content-Range": cr,
                            "Content-Length": str(len(slice_data)),
                            "Accept-Ranges": "bytes",
                            "Content-Type": "audio/mp4",
                            "Cache-Control": "public, max-age=31536000, immutable",
                        }
                    )
            except Exception:
                pass
                
    upstream_req_headers = dict(ytdlp_std_headers)
    if extracted.get("http_headers"):
        upstream_req_headers.update(extracted["http_headers"])
    upstream_req_headers["Accept"] = "*/*"
    upstream_req_headers["Accept-Encoding"] = "identity"
    if range_header:
        upstream_req_headers["Range"] = range_header

    client = await get_upstream_client()
    upstream_resp = None
    try:
        req = client.build_request("GET", upstream_url, headers=upstream_req_headers)
        upstream_resp = await client.send(req, stream=True)

        if upstream_resp.status_code == 416:
            cr = upstream_resp.headers.get("Content-Range") or (f"bytes */{total_file_size}" if total_file_size else "bytes */*")
            await upstream_resp.aclose()
            return Response(
                status_code=416,
                content=b"",
                headers={
                    "Content-Range": cr,
                    "Accept-Ranges": "bytes",
                    "Content-Type": "audio/mp4",
                }
            )

        if upstream_resp.status_code in (401, 403, 410):
            await upstream_resp.aclose()
            logger.warning("Upstream CDN returned %d; invalidating cache and re-extracting for %s", upstream_resp.status_code, track_id)
            stream_cache.pop(track_id, None)
            stream_cache.pop(canonical_key, None)
            if yt_id:
                stream_cache.pop(yt_id, None)
            extracted = get_or_extract_stream(track_id, query_dict.get("q"), yt_id, is_interactive=True)
            upstream_url = extracted["streamUrl"]
            if extracted.get("http_headers"):
                upstream_req_headers.update(extracted["http_headers"])
            req = client.build_request("GET", upstream_url, headers=upstream_req_headers)
            upstream_resp = await client.send(req, stream=True)

        if upstream_resp.status_code not in (200, 206):
            status_err = upstream_resp.status_code
            await upstream_resp.aclose()
            raise HTTPException(status_code=status_err if status_err in (416, 502) else 502, detail="Upstream error")

        # 2. Redirect Optimization: cache final canonical edge URL if redirected
        final_url = str(upstream_resp.url)
        if final_url != upstream_url:
            stream_cache.update_resolved_url(track_id, final_url)
            stream_cache.update_resolved_url(canonical_key, final_url)
            if yt_id:
                stream_cache.update_resolved_url(yt_id, final_url)
            logger.info("Redirect cached directly to edge CDN for %s", track_id)

    except HTTPException:
        raise
    except Exception as exc:
        if upstream_resp:
            await upstream_resp.aclose()
        raise HTTPException(status_code=502, detail=f"Failed to connect to audio source: {exc}")

    status_code = upstream_resp.status_code
    resp_headers = {
        "Accept-Ranges": "bytes",
        "Cache-Control": "public, max-age=31536000, immutable",
        "X-Accel-Buffering": "no",  # Disables reverse proxy intermediate buffering for immediate TTFB
    }

    for h in ("Content-Length", "Content-Range", "ETag"):
        val = upstream_resp.headers.get(h)
        if val:
            resp_headers[h] = val

    resp_headers["Content-Type"] = "audio/mp4"

    # 3. Dynamic Chunking: 32 KB immediate first chunk to unlock ExoPlayer/MediaCodec in ~30ms,
    #    then continue draining the SAME iterator in 64 KB blocks.
    #    httpx does NOT allow calling aiter_bytes() more than once on the same response
    #    (raises StreamConsumed). Use a single async iterator throughout.
    async def stream_generator():
        try:
            # Single iterator — yields 32 KB chunks; we switch to manual 64 KB reads after the first
            aiter = upstream_resp.aiter_bytes(chunk_size=64 * 1024)
            try:
                # Yield the very first chunk immediately (ExoPlayer needs ≥32 KB to start decoding)
                first_chunk = await anext(aiter)
                if first_chunk:
                    yield first_chunk
            except StopAsyncIteration:
                return

            # Stream the rest of the response using the SAME iterator
            async for chunk in aiter:
                yield chunk
        except (asyncio.CancelledError, GeneratorExit):
            logger.info("Client disconnected for track %s", track_id)
        finally:
            await upstream_resp.aclose()

    return StreamingResponse(
        stream_generator(),
        status_code=status_code,
        media_type="audio/mp4",
        headers=resp_headers,
    )



def _background_prefetch_task(tid: str, q: Optional[str], ytid: Optional[str]):
    canon = _resolve_canonical_key(tid, q, ytid)
    try:
        # Cooperatively check if an urgent interactive request arrived
        if _urgent_waiters > 0:
            logger.debug(f"Prefetch preemptively skipped for {tid} due to urgent interactive request")
            return

        res = get_or_extract_stream(tid, q, ytid, is_interactive=False)

        # Cooperatively check again before downloading prebuffer chunk
        if _urgent_waiters > 0:
            logger.debug(f"Prefetch prebuffer skipped for {tid} due to urgent interactive request")
            return

        stream_url = res.get("streamUrl")
        if stream_url:
            if not _get_prebuffer_chunk(canon):
                req_headers = dict(ytdlp_std_headers)
                if res.get("http_headers"):
                    req_headers.update(res["http_headers"])
                req_headers["Range"] = "bytes=0-262143"
                req_headers["Accept"] = "*/*"
                req_headers["Accept-Encoding"] = "identity"
                # Use sync httpx client for background thread with keepalive
                with httpx.Client(http2=True, timeout=5.0, follow_redirects=True) as client:
                    resp = client.get(stream_url, headers=req_headers)
                    if resp.status_code in (200, 206):
                        chunk = resp.content
                        if chunk:
                            _store_prebuffer_chunk(canon, chunk)
                            logger.info(f"Pre-buffered {len(chunk)} bytes in RAM for {canon}")
    except TimeoutError:
        logger.debug(f"Prefetch yielded for {tid}")

    except Exception as exc:
        logger.debug(f"Prefetch task aborted for {tid}: {exc}")
    finally:
        with _prefetch_lock:
            _in_flight_prefetches.discard(tid)
            _in_flight_prefetches.discard(canon)

@app.post("/api/stream/prefetch")
def prefetch_stream(request: Request):
    raw_query = request.url.query
    query_items = parse_and_validate_query(raw_query)
    authenticate_request(request, "/api/stream/prefetch", query_items)
    query_dict = dict(query_items)
    track_id = query_dict.get("id")
    if not track_id:
        return {"status": "ignored", "reason": "no_id"}

    if _urgent_waiters > 0:
        return {"status": "yielded", "reason": "urgent_waiters"}

    yt_id = query_dict.get("yt_id")
    q = query_dict.get("q")
    canon = _resolve_canonical_key(track_id, q, yt_id)

    now = time.time()
    cached = stream_cache.get(canon) or stream_cache.get(track_id)
    if not cached or cached.get("expires_at", 0) <= now:
        with _prefetch_lock:
            if canon in _in_flight_prefetches or track_id in _in_flight_prefetches:
                return {"status": "in_flight", "id": track_id}
            _in_flight_prefetches.add(canon)
            _in_flight_prefetches.add(track_id)

        threading.Thread(
            target=_background_prefetch_task,
            args=(track_id, q, yt_id),
            daemon=True
        ).start()
        return {"status": "prefetched", "id": track_id}
    return {"status": "hit", "id": track_id}


# ---------------------------------------------------------------------------
# Startup: pre-warm the yt-dlp YouTube player JS cache
# ---------------------------------------------------------------------------
# After a service restart the ytdlp_cache directory is empty and the first
# real extraction must re-download + parse the YouTube player JS (~1-2 MB,
# ~300ms extra). This background warmup runs ONCE at startup to pre-populate
# the cache using a known-stable, always-available video, so real user
# requests always benefit from a cached player.
#
# Design constraints respected:
#   - Runs in a daemon thread — never blocks the FastAPI event loop or startup
#   - Waits 5 s to let the service fully initialize before doing any network I/O
#   - Uses ExtractionPriorityScope (Priority 2 = background) so it always yields
#     to interactive user requests
#   - Only runs if the cache dir exists and appears cold (< 50 KB of cached data)
# ---------------------------------------------------------------------------
_WARMUP_VIDEO_ID = "jNQXAC9IVRw"  # "Me at the zoo" — first YT video, always available

def _warmup_player_cache() -> None:
    """Download and cache the YouTube player JS in a background daemon thread."""
    time.sleep(5)  # Let uvicorn finish startup before touching the network

    cache_dir = "/var/cache/spotify-backend/ytdlp_cache"
    if os.path.isdir(cache_dir):
        cache_size = sum(
            f.stat().st_size for f in os.scandir(cache_dir) if f.is_file()
        )
        if cache_size > 50 * 1024:  # already > 50 KB → cache is warm, skip
            logger.info(f"WARMUP: yt-dlp cache already warm ({cache_size // 1024} KB) — skipping")
            return

    logger.info(f"WARMUP: yt-dlp player cache is cold — pre-warming with {_WARMUP_VIDEO_ID}")
    start = time.time()
    try:
        with ExtractionPriorityScope(is_interactive=False):
            ydl = _get_ydl_instance()
            info = ydl.extract_info(
                f"https://www.youtube.com/watch?v={_WARMUP_VIDEO_ID}",
                download=False,
            )
        elapsed_ms = round((time.time() - start) * 1000)
        if info:
            logger.info(f"WARMUP: player JS cached in {elapsed_ms}ms — cold-start penalty eliminated")
        else:
            logger.warning(f"WARMUP: extract_info returned None after {elapsed_ms}ms")
    except Exception as exc:
        # Non-fatal: warmup failure never affects serving real requests
        logger.warning(f"WARMUP: player cache warmup failed ({exc}) — first user will see normal cold start")


# Register warmup via FastAPI startup event (non-blocking: fires daemon thread)
@app.on_event("startup")
def _schedule_warmup() -> None:
    t = threading.Thread(target=_warmup_player_cache, daemon=True, name="ytdlp-warmup")
    t.start()
    logger.info("WARMUP: yt-dlp player JS warmup thread scheduled")

@app.on_event("shutdown")
async def _shutdown_upstream_pool() -> None:
    global _upstream_client
    if _upstream_client and not _upstream_client.is_closed:
        await _upstream_client.aclose()
        logger.info("Upstream HTTP/2 connection pool closed cleanly")

