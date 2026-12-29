use std::collections::{HashMap, VecDeque};
use std::io::{self, Read, Seek, SeekFrom};
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use reqwest::redirect::Policy;
use reqwest::Url;
use stave_core::stream::validate_public_https_host;
use stave_core::PublicIpDnsResolver;
use symphonia::core::io::MediaSource;
use tokio::runtime::Handle;
use tokio::sync::Notify;

pub const PAGE_SIZE: usize = 128 * 1024; // 128 KiB
pub const MAX_CACHE_PAGES: usize = 32; // 4 MiB hard cap per active stream
pub const MAX_CACHE_BYTES: usize = PAGE_SIZE * MAX_CACHE_PAGES; // 4,194,304 B
const MAX_REDIRECT_HOPS: usize = 5;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const REQUEST_TIMEOUT: Duration = Duration::from_secs(30);
const FALLBACK_USER_AGENT: &str = "StaveDesktop/0.1";

/// Lightweight cooperative cancellation token that immediately wakes in-flight
/// async HTTP reads inside `tokio::select!`.
#[derive(Clone, Default)]
pub struct CancelToken {
    cancelled: Arc<AtomicBool>,
    notify: Arc<Notify>,
}

impl CancelToken {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        self.notify.notify_waiters();
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }

    pub async fn cancelled(&self) {
        loop {
            let notified = self.notify.notified();
            tokio::pin!(notified);
            // Register waiter BEFORE checking the flag so a concurrent cancel() can never lose a wakeup.
            notified.as_mut().enable();
            if self.is_cancelled() {
                return;
            }
            notified.await;
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct StreamProbeMeta {
    pub itag: i32,
    pub mime_hint: String,
    pub content_length: Option<u64>,
    pub accepts_ranges: bool,
    pub url: String,
    pub user_agent: Option<String>,
}

/// Raw byte-offset resume after 403/410 recovery is ONLY safe when itag,
/// container mime hint, and exact content length all match identically.
pub fn must_reprobe_after_recovery(old: &StreamProbeMeta, fresh: &StreamProbeMeta) -> bool {
    if old.itag != fresh.itag {
        return true;
    }
    if old.mime_hint != fresh.mime_hint {
        return true;
    }
    !matches!((old.content_length, fresh.content_length), (Some(a), Some(b)) if a == b)
}

pub fn hint_for_itag_and_mime(
    itag: i32,
    content_type: Option<&str>,
) -> (&'static str, &'static str) {
    if matches!(itag, 249..=251) {
        return ("webm", "audio/webm");
    }
    if matches!(itag, 139..=141) {
        return ("mp4", "audio/mp4");
    }
    if let Some(ct) = content_type {
        let lower = ct.to_ascii_lowercase();
        if lower.contains("webm") {
            return ("webm", "audio/webm");
        }
        if lower.contains("ogg") || lower.contains("opus") {
            return ("ogg", "audio/ogg");
        }
        if lower.contains("flac") {
            return ("flac", "audio/flac");
        }
        if lower.contains("mpeg") || lower.contains("mp3") {
            return ("mp3", "audio/mpeg");
        }
        if lower.contains("wav") {
            return ("wav", "audio/wav");
        }
    }
    ("mp4", "audio/mp4")
}

pub fn is_googlevideo_host(raw_url: &str) -> bool {
    let Some((_scheme, rest)) = raw_url.split_once("://") else {
        return false;
    };
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host_port = authority.rsplit('@').next().unwrap_or(authority);
    let host = host_port
        .split(':')
        .next()
        .unwrap_or("")
        .trim_end_matches('.')
        .to_ascii_lowercase();
    host == "googlevideo.com" || host.ends_with(".googlevideo.com")
}

pub fn build_safe_http_client(allow_insecure_for_tests: bool) -> Result<reqwest::Client, String> {
    reqwest::Client::builder()
        .dns_resolver(Arc::new(PublicIpDnsResolver::new(allow_insecure_for_tests)))
        .redirect(Policy::none())
        .connect_timeout(CONNECT_TIMEOUT)
        .timeout(REQUEST_TIMEOUT)
        .build()
        .map_err(|e| format!("failed to build native audio HTTP client: {e}"))
}

async fn send_validated_get(
    http: &reqwest::Client,
    initial_url: &str,
    user_agent: Option<&str>,
    range_header: Option<&str>,
    allow_insecure_for_tests: bool,
    cancel: &CancelToken,
) -> io::Result<(reqwest::Response, String, u32)> {
    let mut current_url = initial_url.to_string();
    let mut redirect_hops: u32 = 0;
    for hop in 0..=MAX_REDIRECT_HOPS {
        if cancel.is_cancelled() {
            return Err(io::Error::new(
                io::ErrorKind::ConnectionAborted,
                "stream cancelled",
            ));
        }
        let parsed = Url::parse(&current_url)
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "invalid stream url"))?;
        if validate_public_https_host(&current_url, allow_insecure_for_tests).is_none() {
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "stream host blocked by SSRF policy",
            ));
        }
        let mut req = http.get(parsed.clone());
        if let Some(rh) = range_header {
            req = req.header(reqwest::header::RANGE, rh);
        }
        let ua = if is_googlevideo_host(&current_url) {
            user_agent
        } else {
            user_agent.or(Some(FALLBACK_USER_AGENT))
        };
        if let Some(ua_val) = ua {
            req = req.header(reqwest::header::USER_AGENT, ua_val);
        }
        let resp = tokio::select! {
            _ = cancel.cancelled() => {
                return Err(io::Error::new(io::ErrorKind::ConnectionAborted, "stream cancelled"));
            }
            res = req.send() => {
                res.map_err(|e| io::Error::other(format!("http request failed: {e}")))?
            }
        };
        if resp.status().is_redirection() {
            if hop == MAX_REDIRECT_HOPS {
                return Err(io::Error::other("too many redirects"));
            }
            let loc = resp
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| {
                    io::Error::new(io::ErrorKind::InvalidData, "redirect missing Location")
                })?;
            let next_url = parsed
                .join(loc)
                .map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "invalid redirect url"))?
                .to_string();
            if validate_public_https_host(&next_url, allow_insecure_for_tests).is_none() {
                return Err(io::Error::new(
                    io::ErrorKind::PermissionDenied,
                    "redirect target blocked by SSRF policy",
                ));
            }
            current_url = next_url;
            redirect_hops = redirect_hops.saturating_add(1);
            continue;
        }
        return Ok((resp, current_url, redirect_hops));
    }
    Err(io::Error::other("redirect loop exceeded"))
}

struct PageCache {
    pages: HashMap<u64, Vec<u8>>,
    lru: VecDeque<u64>,
    total_bytes: usize,
}

impl PageCache {
    fn new() -> Self {
        Self {
            pages: HashMap::new(),
            lru: VecDeque::new(),
            total_bytes: 0,
        }
    }

    fn get(&mut self, page_idx: u64) -> Option<&[u8]> {
        if self.pages.contains_key(&page_idx) {
            if let Some(pos) = self.lru.iter().position(|&k| k == page_idx) {
                self.lru.remove(pos);
            }
            self.lru.push_back(page_idx);
            self.pages.get(&page_idx).map(Vec::as_slice)
        } else {
            None
        }
    }

    fn contains(&self, page_idx: u64) -> bool {
        self.pages.contains_key(&page_idx)
    }

    fn insert(&mut self, page_idx: u64, data: Vec<u8>) {
        if let Some(old) = self.pages.remove(&page_idx) {
            self.total_bytes = self.total_bytes.saturating_sub(old.len());
            if let Some(pos) = self.lru.iter().position(|&k| k == page_idx) {
                self.lru.remove(pos);
            }
        }
        while self.pages.len() >= MAX_CACHE_PAGES
            || self.total_bytes.saturating_add(data.len()) > MAX_CACHE_BYTES
        {
            let Some(evict) = self.lru.pop_front() else {
                break;
            };
            if let Some(removed) = self.pages.remove(&evict) {
                self.total_bytes = self.total_bytes.saturating_sub(removed.len());
            }
        }
        self.total_bytes = self.total_bytes.saturating_add(data.len());
        self.lru.push_back(page_idx);
        self.pages.insert(page_idx, data);
    }

    fn len(&self) -> usize {
        self.pages.len()
    }

    fn total_bytes(&self) -> usize {
        self.total_bytes
    }
}

#[derive(Clone, Debug)]
pub struct HttpSourceStats {
    pub bytes_fetched: u64,
    pub cache_hits: u64,
    pub cache_misses: u64,
    pub cached_pages: usize,
    pub peak_cache_bytes: u64,
    pub saw_200_fallback: bool,
    pub saw_chunked_no_len: bool,
    pub redirect_hops: u32,
    pub expired_403: bool,
}

#[derive(Clone)]
pub struct HttpSourceHandles {
    pub expired_403: Arc<AtomicBool>,
    pub bytes_fetched: Arc<AtomicU64>,
    pub cache_hits: Arc<AtomicU64>,
    pub cache_misses: Arc<AtomicU64>,
    pub peak_cache_bytes: Arc<AtomicU64>,
    pub saw_200_fallback: Arc<AtomicBool>,
    pub saw_chunked_no_len: Arc<AtomicBool>,
    pub redirect_hops: Arc<AtomicU64>,
    #[cfg(any(debug_assertions, feature = "e2e"))]
    pub force_403_once: Arc<AtomicBool>,
}

enum SequentialState {
    None,
    Streaming {
        resp: Option<reqwest::Response>,
        buffer: VecDeque<u8>,
        eof: bool,
    },
}

pub struct HttpRangeMediaSource {
    rt: Handle,
    http: reqwest::Client,
    url: String,
    user_agent: Option<String>,
    allow_insecure_for_tests: bool,
    pos: u64,
    content_length: Option<u64>,
    content_type: Option<String>,
    accepts_ranges: bool,
    cache: Mutex<PageCache>,
    sequential: SequentialState,
    cancel: CancelToken,
    pub handles: HttpSourceHandles,
}

impl HttpRangeMediaSource {
    pub fn open(
        rt: Handle,
        http: reqwest::Client,
        url: String,
        user_agent: Option<String>,
        cancel: CancelToken,
        allow_insecure_for_tests: bool,
    ) -> io::Result<Self> {
        let handles = HttpSourceHandles {
            expired_403: Arc::new(AtomicBool::new(false)),
            bytes_fetched: Arc::new(AtomicU64::new(0)),
            cache_hits: Arc::new(AtomicU64::new(0)),
            cache_misses: Arc::new(AtomicU64::new(0)),
            peak_cache_bytes: Arc::new(AtomicU64::new(0)),
            saw_200_fallback: Arc::new(AtomicBool::new(false)),
            saw_chunked_no_len: Arc::new(AtomicBool::new(false)),
            redirect_hops: Arc::new(AtomicU64::new(0)),
            #[cfg(any(debug_assertions, feature = "e2e"))]
            force_403_once: Arc::new(AtomicBool::new(false)),
        };

        let range_hdr = format!("bytes=0-{}", PAGE_SIZE - 1);
        let url_clone = url.clone();
        let ua_clone = user_agent.clone();
        let cancel_clone = cancel.clone();
        let http_clone = http.clone();

        let (mut resp, final_url, redirect_hops) = rt.block_on(send_validated_get(
            &http_clone,
            &url_clone,
            ua_clone.as_deref(),
            Some(&range_hdr),
            allow_insecure_for_tests,
            &cancel_clone,
        ))?;
        handles
            .redirect_hops
            .store(u64::from(redirect_hops), Ordering::Relaxed);

        let status = resp.status();
        if status == reqwest::StatusCode::FORBIDDEN || status == reqwest::StatusCode::GONE {
            handles.expired_403.store(true, Ordering::SeqCst);
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                format!("upstream status {}", status.as_u16()),
            ));
        }
        if !status.is_success() {
            return Err(io::Error::other(format!(
                "upstream status {}",
                status.as_u16()
            )));
        }

        let content_type = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .map(str::to_string);
        let accepts_ranges = status == reqwest::StatusCode::PARTIAL_CONTENT;
        let content_length = if accepts_ranges {
            resp.headers()
                .get(reqwest::header::CONTENT_RANGE)
                .and_then(|v| v.to_str().ok())
                .and_then(parse_content_range_total)
        } else {
            resp.headers()
                .get(reqwest::header::CONTENT_LENGTH)
                .and_then(|v| v.to_str().ok())
                .and_then(|s| s.parse::<u64>().ok())
        };

        let mut cache = PageCache::new();
        let sequential = if accepts_ranges {
            let cancel_body = cancel.clone();
            let first_chunk = rt.block_on(async move {
                tokio::select! {
                    _ = cancel_body.cancelled() => {
                        Err(io::Error::new(io::ErrorKind::ConnectionAborted, "stream cancelled"))
                    }
                    b = resp.bytes() => {
                        b.map(|v| v.to_vec()).map_err(|e| io::Error::other(format!("http body: {e}")))
                    }
                }
            })?;
            handles
                .bytes_fetched
                .fetch_add(first_chunk.len() as u64, Ordering::Relaxed);
            cache.insert(0, first_chunk);
            handles
                .peak_cache_bytes
                .fetch_max(cache.total_bytes() as u64, Ordering::Relaxed);
            SequentialState::None
        } else {
            // 200 OK instead of 206 Partial Content (or chunked without Content-Length):
            // stream incrementally into a bounded 4 MiB sliding buffer so 2-hour streams
            // never grow memory unboundedly.
            handles.saw_200_fallback.store(true, Ordering::Relaxed);
            if content_length.is_none() {
                handles.saw_chunked_no_len.store(true, Ordering::Relaxed);
            }
            let mut buffer = VecDeque::new();
            let mut eof = false;
            let initial_target = PAGE_SIZE.min(MAX_CACHE_BYTES);
            let cancel_body = cancel.clone();
            rt.block_on(async {
                while buffer.len() < initial_target {
                    let next = tokio::select! {
                        _ = cancel_body.cancelled() => {
                            return Err(io::Error::new(io::ErrorKind::ConnectionAborted, "stream cancelled"));
                        }
                        c = resp.chunk() => {
                            c.map_err(|e| io::Error::other(format!("http chunk: {e}")))?
                        }
                    };
                    match next {
                        Some(chunk) => {
                            handles
                                .bytes_fetched
                                .fetch_add(chunk.len() as u64, Ordering::Relaxed);
                            let room = MAX_CACHE_BYTES.saturating_sub(buffer.len());
                            if chunk.len() <= room {
                                buffer.extend(chunk.iter().copied());
                            } else {
                                buffer.extend(chunk.iter().take(room).copied());
                                break;
                            }
                        }
                        None => {
                            eof = true;
                            break;
                        }
                    }
                }
                Ok::<(), io::Error>(())
            })?;
            handles
                .peak_cache_bytes
                .fetch_max(buffer.len() as u64, Ordering::Relaxed);
            SequentialState::Streaming {
                resp: if eof { None } else { Some(resp) },
                buffer,
                eof,
            }
        };

        Ok(Self {
            rt,
            http,
            url: final_url,
            user_agent,
            allow_insecure_for_tests,
            pos: 0,
            content_length,
            content_type,
            accepts_ranges,
            cache: Mutex::new(cache),
            sequential,
            cancel,
            handles,
        })
    }

    pub fn clone_handles(&self) -> HttpSourceHandles {
        self.handles.clone()
    }

    pub fn content_length(&self) -> Option<u64> {
        self.content_length
    }

    pub fn content_type(&self) -> Option<&str> {
        self.content_type.as_deref()
    }

    pub fn is_accepts_ranges(&self) -> bool {
        self.accepts_ranges
    }

    pub fn current_pos(&self) -> u64 {
        self.pos
    }

    pub fn expired_403(&self) -> bool {
        self.handles.expired_403.load(Ordering::Acquire)
    }

    pub fn cached_pages(&self) -> usize {
        self.cache.lock().unwrap_or_else(|e| e.into_inner()).len()
    }

    pub fn stats(&self) -> HttpSourceStats {
        HttpSourceStats {
            bytes_fetched: self.handles.bytes_fetched.load(Ordering::Relaxed),
            cache_hits: self.handles.cache_hits.load(Ordering::Relaxed),
            cache_misses: self.handles.cache_misses.load(Ordering::Relaxed),
            cached_pages: self.cached_pages(),
            peak_cache_bytes: self.handles.peak_cache_bytes.load(Ordering::Relaxed),
            saw_200_fallback: self.handles.saw_200_fallback.load(Ordering::Relaxed),
            saw_chunked_no_len: self.handles.saw_chunked_no_len.load(Ordering::Relaxed),
            redirect_hops: self.handles.redirect_hops.load(Ordering::Relaxed) as u32,
            expired_403: self.expired_403(),
        }
    }

    fn check_forced_403(&self) -> io::Result<()> {
        #[cfg(any(debug_assertions, feature = "e2e"))]
        if self.handles.force_403_once.swap(false, Ordering::SeqCst) {
            self.handles.expired_403.store(true, Ordering::SeqCst);
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "forced 403 mid-stream",
            ));
        }
        Ok(())
    }

    fn fetch_page(
        &self,
        page_idx: u64,
        allow_coalesce_next: bool,
    ) -> io::Result<(Vec<u8>, Option<Vec<u8>>)> {
        if self.cancel.is_cancelled() {
            return Err(io::Error::new(
                io::ErrorKind::ConnectionAborted,
                "stream cancelled",
            ));
        }
        self.check_forced_403()?;

        let start = page_idx * PAGE_SIZE as u64;
        if let Some(total) = self.content_length {
            if start >= total {
                return Ok((Vec::new(), None));
            }
        }
        // Bounded 1-page pre-read coalesced into a single HTTP GET (strictly capped by LRU 32 pages / 4 MiB).
        let fetch_span = if allow_coalesce_next {
            PAGE_SIZE as u64 * 2
        } else {
            PAGE_SIZE as u64
        };
        let end = match self.content_length {
            Some(total) => (start + fetch_span - 1).min(total - 1),
            None => start + PAGE_SIZE as u64 - 1,
        };
        let range_hdr = format!("bytes={start}-{end}");
        let http = self.http.clone();
        let url = self.url.clone();
        let ua = self.user_agent.clone();
        let cancel = self.cancel.clone();
        let allow_insecure = self.allow_insecure_for_tests;
        let handles = self.handles.clone();

        let data = self.rt.block_on(async move {
            let (resp, _final_url, _hops) = send_validated_get(
                &http,
                &url,
                ua.as_deref(),
                Some(&range_hdr),
                allow_insecure,
                &cancel,
            )
            .await?;
            let status = resp.status();
            if status == reqwest::StatusCode::FORBIDDEN || status == reqwest::StatusCode::GONE {
                handles.expired_403.store(true, Ordering::SeqCst);
                return Err(io::Error::new(
                    io::ErrorKind::PermissionDenied,
                    format!("upstream status {}", status.as_u16()),
                ));
            }
            if !status.is_success() {
                return Err(io::Error::other(format!(
                    "upstream status {}",
                    status.as_u16()
                )));
            }
            tokio::select! {
                _ = cancel.cancelled() => {
                    Err(io::Error::new(io::ErrorKind::ConnectionAborted, "stream cancelled"))
                }
                b = resp.bytes() => {
                    b.map(|v| v.to_vec()).map_err(|e| io::Error::other(format!("http body: {e}")))
                }
            }
        })?;

        self.handles
            .bytes_fetched
            .fetch_add(data.len() as u64, Ordering::Relaxed);
        if data.len() > PAGE_SIZE {
            let second = data[PAGE_SIZE..].to_vec();
            let first = data[..PAGE_SIZE].to_vec();
            Ok((first, Some(second)))
        } else {
            Ok((data, None))
        }
    }

    fn read_sequential(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.check_forced_403()?;
        let SequentialState::Streaming { resp, buffer, eof } = &mut self.sequential else {
            return Ok(0);
        };

        if buffer.is_empty() && !*eof {
            if let Some(active_resp) = resp.as_mut() {
                let cancel = self.cancel.clone();
                let handles = self.handles.clone();
                let chunk_opt = self.rt.block_on(async {
                    tokio::select! {
                        _ = cancel.cancelled() => {
                            Err(io::Error::new(io::ErrorKind::ConnectionAborted, "stream cancelled"))
                        }
                        c = active_resp.chunk() => {
                            c.map_err(|e| io::Error::other(format!("http chunk: {e}")))
                        }
                    }
                })?;
                match chunk_opt {
                    Some(chunk) => {
                        handles
                            .bytes_fetched
                            .fetch_add(chunk.len() as u64, Ordering::Relaxed);
                        // Hard cap sequential buffer to MAX_CACHE_BYTES (4 MiB)
                        let keep = chunk.len().min(MAX_CACHE_BYTES);
                        while buffer.len().saturating_add(keep) > MAX_CACHE_BYTES {
                            buffer.pop_front();
                        }
                        buffer.extend(chunk.iter().take(keep).copied());
                        handles
                            .peak_cache_bytes
                            .fetch_max(buffer.len() as u64, Ordering::Relaxed);
                    }
                    None => {
                        *eof = true;
                        *resp = None;
                    }
                }
            } else {
                *eof = true;
            }
        }

        if buffer.is_empty() {
            return Ok(0);
        }
        let n = buf.len().min(buffer.len());
        for slot in buf.iter_mut().take(n) {
            *slot = buffer.pop_front().unwrap_or(0);
        }
        self.pos = self.pos.saturating_add(n as u64);
        Ok(n)
    }

    pub fn set_initial_offset(&mut self, offset: u64) -> io::Result<()> {
        if !self.accepts_ranges {
            return Err(io::Error::new(
                io::ErrorKind::Unsupported,
                "cannot seek non-range stream",
            ));
        }
        self.pos = match self.content_length {
            Some(total) => offset.min(total),
            None => offset,
        };
        Ok(())
    }
}

impl Read for HttpRangeMediaSource {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        if self.cancel.is_cancelled() {
            return Err(io::Error::new(
                io::ErrorKind::ConnectionAborted,
                "stream cancelled",
            ));
        }
        if !self.accepts_ranges {
            return self.read_sequential(buf);
        }
        if let Some(total) = self.content_length {
            if self.pos >= total {
                return Ok(0);
            }
        }

        let page_idx = self.pos / PAGE_SIZE as u64;
        let offset = (self.pos % PAGE_SIZE as u64) as usize;

        // Check LRU cache hit first.
        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(page) = cache.get(page_idx) {
                self.handles.cache_hits.fetch_add(1, Ordering::Relaxed);
                if offset >= page.len() {
                    return Ok(0);
                }
                let n = buf.len().min(page.len() - offset);
                buf[..n].copy_from_slice(&page[offset..offset + n]);
                self.pos = self.pos.saturating_add(n as u64);
                return Ok(n);
            }
        }

        // Decide bounded 1-page pre-read when next sequential page is missing.
        let want_next = {
            let next_idx = page_idx.saturating_add(1);
            let within_len = self
                .content_length
                .map(|total| next_idx * PAGE_SIZE as u64 <= total)
                .unwrap_or(false);
            let cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            within_len && !cache.contains(next_idx)
        };

        self.handles.cache_misses.fetch_add(1, Ordering::Relaxed);
        let (first, maybe_second) = self.fetch_page(page_idx, want_next)?;
        if first.is_empty() {
            return Ok(0);
        }
        let n = if offset < first.len() {
            let k = buf.len().min(first.len() - offset);
            buf[..k].copy_from_slice(&first[offset..offset + k]);
            k
        } else {
            0
        };
        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            cache.insert(page_idx, first);
            if let Some(second) = maybe_second {
                if !second.is_empty() {
                    cache.insert(page_idx.saturating_add(1), second);
                }
            }
            self.handles
                .peak_cache_bytes
                .fetch_max(cache.total_bytes() as u64, Ordering::Relaxed);
        }
        self.pos = self.pos.saturating_add(n as u64);
        Ok(n)
    }
}

impl Seek for HttpRangeMediaSource {
    fn seek(&mut self, style: SeekFrom) -> io::Result<u64> {
        if !self.accepts_ranges {
            return Err(io::Error::new(
                io::ErrorKind::Unsupported,
                "server returned 200 without range support",
            ));
        }
        let next = match style {
            SeekFrom::Start(p) => p as i128,
            SeekFrom::Current(d) => self.pos as i128 + d as i128,
            SeekFrom::End(d) => {
                let total = self.content_length.ok_or_else(|| {
                    io::Error::new(io::ErrorKind::Unsupported, "unknown content length")
                })?;
                total as i128 + d as i128
            }
        };
        if next < 0 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "seek before start",
            ));
        }
        let next_u64 = match self.content_length {
            Some(total) => (next as u64).min(total),
            None => next as u64,
        };
        self.pos = next_u64;
        Ok(self.pos)
    }
}

impl MediaSource for HttpRangeMediaSource {
    fn is_seekable(&self) -> bool {
        self.accepts_ranges && self.content_length.is_some()
    }

    fn byte_len(&self) -> Option<u64> {
        self.content_length
    }
}

fn parse_content_range_total(raw: &str) -> Option<u64> {
    let (_, total) = raw.rsplit_once('/')?;
    let trimmed = total.trim();
    if trimmed == "*" {
        return None;
    }
    trimmed.parse::<u64>().ok()
}

/// Safely opens a local or offline-downloaded file after verifying non-symlink containment.
pub fn open_contained_local_file(path: &Path, root_dir: &Path) -> io::Result<std::fs::File> {
    let meta = std::fs::symlink_metadata(path)?;
    if meta.file_type().is_symlink() || !meta.is_file() {
        return Err(io::Error::new(
            io::ErrorKind::PermissionDenied,
            "local audio path is not a regular file",
        ));
    }
    let canon_root = std::fs::canonicalize(root_dir)?;
    let canon_path = std::fs::canonicalize(path)?;
    if !canon_path.starts_with(&canon_root) {
        return Err(io::Error::new(
            io::ErrorKind::PermissionDenied,
            "local audio path escapes allowed root",
        ));
    }
    std::fs::File::open(canon_path)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn must_reprobe_checks_itag_mime_and_content_length() {
        let base = StreamProbeMeta {
            itag: 140,
            mime_hint: "mp4".to_string(),
            content_length: Some(5_000_000),
            accepts_ranges: true,
            url: "https://example.com/a".to_string(),
            user_agent: None,
        };
        assert!(!must_reprobe_after_recovery(&base, &base));

        let mut diff_itag = base.clone();
        diff_itag.itag = 251;
        assert!(must_reprobe_after_recovery(&base, &diff_itag));

        let mut diff_mime = base.clone();
        diff_mime.mime_hint = "webm".to_string();
        assert!(must_reprobe_after_recovery(&base, &diff_mime));

        let mut diff_len = base.clone();
        diff_len.content_length = Some(5_000_001);
        assert!(must_reprobe_after_recovery(&base, &diff_len));

        let mut unknown_len = base.clone();
        unknown_len.content_length = None;
        assert!(must_reprobe_after_recovery(&base, &unknown_len));
    }

    #[test]
    fn page_cache_strictly_caps_at_4_mib() {
        let mut cache = PageCache::new();
        for p in 0..80u64 {
            cache.insert(p, vec![p as u8; PAGE_SIZE]);
            assert!(cache.len() <= MAX_CACHE_PAGES);
            assert!(cache.total_bytes() <= MAX_CACHE_BYTES);
        }
        assert_eq!(cache.len(), MAX_CACHE_PAGES);
        assert_eq!(cache.total_bytes(), MAX_CACHE_BYTES);
        assert!(!cache.contains(0));
        assert!(cache.contains(79));
    }

    #[test]
    fn cancel_token_wakes_immediately() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_time()
            .build()
            .unwrap();
        let token = CancelToken::new();
        let t2 = token.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(15));
            t2.cancel();
        });
        let started = std::time::Instant::now();
        rt.block_on(token.cancelled());
        assert!(started.elapsed() < Duration::from_millis(200));
    }
}
