use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use futures_util::StreamExt;
use reqwest::redirect::Policy;
use reqwest::Url;
use serde::Serialize;
use stave_core::stream::validate_public_https_host;
use stave_core::{
    redact_sensitive_data, AudioQualityPreference, DiagnosticsBuffer, DownloadedTrackEntry,
    LibraryStore, PublicIpDnsResolver, StaveError, StreamResolver, StreamResult, StreamSource,
    Track,
};
use tauri::{AppHandle, Emitter};
use tokio::io::AsyncWriteExt;

pub const MAX_DOWNLOAD_BYTES: u64 = 200 * 1024 * 1024;
const MAX_REDIRECT_HOPS: usize = 5;
const FALLBACK_USER_AGENT: &str = "StaveDesktop/0.1";

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadProgressEvent {
    pub track_id: String,
    pub status: String,
    pub downloaded_bytes: u64,
    pub total_bytes: Option<u64>,
    pub error: Option<String>,
}

pub fn safe_download_stem(track_id: &str) -> String {
    let mut h: u64 = 14695981039346656037u64;
    for b in track_id.trim().as_bytes() {
        h ^= *b as u64;
        h = h.wrapping_mul(1099511628211);
    }
    format!("dl_{h:016x}")
}

pub fn ext_for_content_type(content_type: &str) -> &'static str {
    let lower = content_type.to_ascii_lowercase();
    if lower.contains("webm") {
        "webm"
    } else if lower.contains("ogg") || lower.contains("opus") {
        "ogg"
    } else if lower.contains("flac") {
        "flac"
    } else if lower.contains("mpeg") || lower.contains("mp3") {
        "mp3"
    } else if lower.contains("wav") {
        "wav"
    } else {
        "m4a"
    }
}

fn is_googlevideo_host(raw_url: &str) -> bool {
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

fn parse_total_from_content_range(content_range: Option<&str>) -> Option<u64> {
    let raw = content_range?.trim();
    let (_unit, rest) = raw.split_once(' ')?;
    let (_range, total_str) = rest.split_once('/')?;
    let total = total_str.trim();
    if total == "*" {
        return None;
    }
    total.parse::<u64>().ok()
}

pub fn ensure_contained_non_symlink(path: &Path, root: &Path) -> Option<PathBuf> {
    let meta = std::fs::symlink_metadata(path).ok()?;
    if meta.file_type().is_symlink() || !meta.is_file() {
        return None;
    }
    let canon_root = std::fs::canonicalize(root).ok()?;
    let canon_path = std::fs::canonicalize(path).ok()?;
    if !canon_path.starts_with(&canon_root) {
        return None;
    }
    Some(canon_path)
}

pub struct DownloadManager {
    downloads_dir: PathBuf,
    http: reqwest::Client,
    resolver: Arc<StreamResolver>,
    library: Arc<LibraryStore>,
    diagnostics: Arc<DiagnosticsBuffer>,
    allow_insecure_for_tests: bool,
    app_handle: Mutex<Option<AppHandle>>,
    active_downloads: Mutex<HashMap<String, DownloadProgressEvent>>,
}

impl DownloadManager {
    pub fn new(
        downloads_dir: PathBuf,
        resolver: Arc<StreamResolver>,
        library: Arc<LibraryStore>,
        diagnostics: Arc<DiagnosticsBuffer>,
    ) -> Result<Self, String> {
        Self::new_inner(downloads_dir, resolver, library, diagnostics, false)
    }

    #[cfg(test)]
    pub fn new_for_tests(
        downloads_dir: PathBuf,
        resolver: Arc<StreamResolver>,
        library: Arc<LibraryStore>,
        diagnostics: Arc<DiagnosticsBuffer>,
    ) -> Result<Self, String> {
        Self::new_inner(downloads_dir, resolver, library, diagnostics, true)
    }

    fn new_inner(
        downloads_dir: PathBuf,
        resolver: Arc<StreamResolver>,
        library: Arc<LibraryStore>,
        diagnostics: Arc<DiagnosticsBuffer>,
        allow_insecure_for_tests: bool,
    ) -> Result<Self, String> {
        let _ = std::fs::create_dir_all(&downloads_dir);
        let http = reqwest::Client::builder()
            .dns_resolver(Arc::new(PublicIpDnsResolver::new(allow_insecure_for_tests)))
            .redirect(Policy::none())
            .connect_timeout(Duration::from_secs(15))
            .timeout(Duration::from_secs(300))
            .build()
            .map_err(|e| format!("failed to build download client: {e}"))?;
        Ok(Self {
            downloads_dir,
            http,
            resolver,
            library,
            diagnostics,
            allow_insecure_for_tests,
            app_handle: Mutex::new(None),
            active_downloads: Mutex::new(HashMap::new()),
        })
    }

    pub fn downloads_dir(&self) -> &Path {
        &self.downloads_dir
    }

    pub fn set_app_handle(&self, handle: AppHandle) {
        if let Ok(mut guard) = self.app_handle.lock() {
            *guard = Some(handle);
        }
    }

    pub fn active_downloads(&self) -> Vec<DownloadProgressEvent> {
        self.active_downloads
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .values()
            .cloned()
            .collect()
    }

    fn emit_progress(&self, event: DownloadProgressEvent) {
        {
            let mut active = self
                .active_downloads
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if event.status == "completed" || event.status == "error" {
                active.remove(&event.track_id);
            } else {
                active.insert(event.track_id.clone(), event.clone());
            }
        }
        if let Ok(guard) = self.app_handle.lock() {
            if let Some(app) = guard.as_ref() {
                let _ = app.emit("download-progress", &event);
            }
        }
    }

    fn fail_download(&self, track_id: &str, downloaded_bytes: u64, msg: String) -> String {
        let safe = redact_sensitive_data(&msg);
        self.diagnostics
            .log("downloads", &format!("Download failed: {safe}"));
        self.emit_progress(DownloadProgressEvent {
            track_id: track_id.to_string(),
            status: "error".to_string(),
            downloaded_bytes,
            total_bytes: None,
            error: Some(safe.clone()),
        });
        safe
    }

    async fn fetch_stream_response(
        &self,
        stream: &StreamResult,
    ) -> Result<reqwest::Response, (u16, String)> {
        let mut current_url = stream.url.clone();
        for hop in 0..=MAX_REDIRECT_HOPS {
            let parsed = Url::parse(&current_url)
                .map_err(|_| (0u16, "URL stream non valido per download.".to_string()))?;
            if validate_public_https_host(&current_url, self.allow_insecure_for_tests).is_none() {
                return Err((0u16, "Host stream non consentito per download.".to_string()));
            }
            let mut req = self
                .http
                .get(parsed.clone())
                .header(reqwest::header::RANGE, "bytes=0-");
            if is_googlevideo_host(&current_url) {
                if let Some(ua) = self.resolver.client_user_agent_for(&stream.client_name) {
                    req = req.header(reqwest::header::USER_AGENT, ua);
                }
            } else {
                req = req.header(reqwest::header::USER_AGENT, FALLBACK_USER_AGENT);
            }

            let resp = req
                .send()
                .await
                .map_err(|e| (0u16, redact_sensitive_data(&e.to_string())))?;
            if resp.status().is_redirection() {
                if hop == MAX_REDIRECT_HOPS {
                    return Err((0u16, "Troppi redirect durante il download.".to_string()));
                }
                let loc = resp
                    .headers()
                    .get(reqwest::header::LOCATION)
                    .and_then(|v| v.to_str().ok())
                    .ok_or_else(|| (0u16, "Redirect senza header Location.".to_string()))?;
                current_url = parsed
                    .join(loc)
                    .map_err(|_| (0u16, "URL redirect non valido.".to_string()))?
                    .to_string();
                continue;
            }
            let status = resp.status();
            if !status.is_success() {
                let code = status.as_u16();
                return Err((
                    code,
                    format!("Download rifiutato dal server (HTTP {code})."),
                ));
            }
            return Ok(resp);
        }
        Err((0u16, "Nessuna risposta dallo stream.".to_string()))
    }

    pub async fn download_track(
        &self,
        track: Track,
        quality: AudioQualityPreference,
    ) -> Result<DownloadedTrackEntry, String> {
        let track_id = track.id.trim().to_string();
        if track_id.is_empty() || track.title.trim().is_empty() {
            return Err("Brano non valido per il download.".to_string());
        }
        std::fs::create_dir_all(&self.downloads_dir).map_err(|e| {
            self.fail_download(
                &track_id,
                0,
                format!("Impossibile creare cartella download: {e}"),
            )
        })?;

        self.emit_progress(DownloadProgressEvent {
            track_id: track_id.clone(),
            status: "resolving".to_string(),
            downloaded_bytes: 0,
            total_bytes: None,
            error: None,
        });

        let initial_stream = self
            .resolver
            .resolve_stream_with_quality(&track, &[], quality)
            .await
            .map_err(|e| self.fail_download(&track_id, 0, e.to_string()))?;

        let response = match self.fetch_stream_response(&initial_stream).await {
            Ok(resp) => resp,
            Err((403, first_err)) => {
                // Single 403 recovery matching proxy.rs; never retry past a bot challenge.
                self.diagnostics.log(
                    "downloads",
                    &format!("Initial stream returned HTTP 403 ({first_err}); retrying once"),
                );
                self.resolver
                    .report_stream_failure(Some(&track_id), Some(&initial_stream.url));
                self.resolver.invalidate_track_cache(&track_id);

                let mut exclude_clients = Vec::new();
                match initial_stream.source {
                    StreamSource::Piped => exclude_clients.push("PIPED".to_string()),
                    StreamSource::Audius => exclude_clients.push("AUDIUS".to_string()),
                    StreamSource::InnerTube => {}
                }

                let recovered_stream = match self
                    .resolver
                    .resolve_stream_with_quality(&track, &exclude_clients, quality)
                    .await
                {
                    Ok(s) => s,
                    Err(StaveError::BotChallenge(msg)) => {
                        return Err(self.fail_download(
                            &track_id,
                            0,
                            format!("Download bloccato da verifica anti-bot YouTube: {msg}"),
                        ));
                    }
                    Err(e) => return Err(self.fail_download(&track_id, 0, e.to_string())),
                };

                self.fetch_stream_response(&recovered_stream)
                    .await
                    .map_err(|(_code, msg)| self.fail_download(&track_id, 0, msg))?
            }
            Err((_code, msg)) => return Err(self.fail_download(&track_id, 0, msg)),
        };

        let content_range_total = parse_total_from_content_range(
            response
                .headers()
                .get(reqwest::header::CONTENT_RANGE)
                .and_then(|v| v.to_str().ok()),
        );
        let total_bytes = response.content_length().or(content_range_total);
        if total_bytes.is_some_and(|len| len > MAX_DOWNLOAD_BYTES) {
            return Err(self.fail_download(
                &track_id,
                0,
                "File audio oltre il limite di sicurezza (200 MB).".to_string(),
            ));
        }
        let content_type = response
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .map(|s| {
                s.split(';')
                    .next()
                    .unwrap_or("audio/mp4")
                    .trim()
                    .to_string()
            })
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "audio/mp4".to_string());

        let ext = ext_for_content_type(&content_type);
        let file_name = format!("{}.{ext}", safe_download_stem(&track_id));
        let tmp_name = format!("{file_name}.tmp");
        let final_path = self.downloads_dir.join(&file_name);
        let tmp_path = self.downloads_dir.join(&tmp_name);

        if let Ok(meta) = std::fs::symlink_metadata(&final_path) {
            if meta.file_type().is_symlink() {
                return Err(self.fail_download(
                    &track_id,
                    0,
                    "Percorso di destinazione non sicuro (symlink).".to_string(),
                ));
            }
        }
        if let Ok(meta) = std::fs::symlink_metadata(&tmp_path) {
            if meta.file_type().is_symlink() {
                return Err(self.fail_download(
                    &track_id,
                    0,
                    "Percorso temporaneo non sicuro (symlink).".to_string(),
                ));
            }
        }

        let mut file = tokio::fs::File::create(&tmp_path)
            .await
            .map_err(|e| self.fail_download(&track_id, 0, format!("Errore creazione file: {e}")))?;
        let mut body = response.bytes_stream();
        let mut written: u64 = 0;
        let mut last_emit: u64 = 0;

        while let Some(chunk_res) = body.next().await {
            let chunk = match chunk_res {
                Ok(c) => c,
                Err(e) => {
                    let _ = tokio::fs::remove_file(&tmp_path).await;
                    return Err(self.fail_download(&track_id, written, e.to_string()));
                }
            };
            written = written.saturating_add(chunk.len() as u64);
            if written > MAX_DOWNLOAD_BYTES {
                let _ = tokio::fs::remove_file(&tmp_path).await;
                return Err(self.fail_download(
                    &track_id,
                    written,
                    "Download interrotto: superato il limite di 200 MB.".to_string(),
                ));
            }
            if let Err(e) = file.write_all(&chunk).await {
                let _ = tokio::fs::remove_file(&tmp_path).await;
                return Err(self.fail_download(
                    &track_id,
                    written,
                    format!("Errore scrittura download: {e}"),
                ));
            }
            if written.saturating_sub(last_emit) >= 256 * 1024 {
                last_emit = written;
                self.emit_progress(DownloadProgressEvent {
                    track_id: track_id.clone(),
                    status: "downloading".to_string(),
                    downloaded_bytes: written,
                    total_bytes,
                    error: None,
                });
            }
        }

        if written == 0 {
            let _ = tokio::fs::remove_file(&tmp_path).await;
            return Err(self.fail_download(&track_id, 0, "Stream audio vuoto.".to_string()));
        }
        if let Err(e) = file.flush().await {
            let _ = tokio::fs::remove_file(&tmp_path).await;
            return Err(self.fail_download(
                &track_id,
                written,
                format!("Errore flush download: {e}"),
            ));
        }
        drop(file);

        if final_path.exists() {
            let _ = tokio::fs::remove_file(&final_path).await;
        }
        if let Err(e) = tokio::fs::rename(&tmp_path, &final_path).await {
            let _ = tokio::fs::remove_file(&tmp_path).await;
            return Err(self.fail_download(
                &track_id,
                written,
                format!("Errore finalizzazione download: {e}"),
            ));
        }

        let entry = DownloadedTrackEntry {
            track_id: track_id.clone(),
            file_path: file_name,
            content_type,
            bytes: written,
            downloaded_at: std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0),
            track,
        };
        if let Err(e) = self.library.upsert_downloaded_track(&entry) {
            let _ = tokio::fs::remove_file(&final_path).await;
            return Err(self.fail_download(&track_id, written, e.to_string()));
        }

        self.diagnostics.log(
            "downloads",
            &format!("Downloaded offline track ({} bytes)", entry.bytes),
        );
        self.emit_progress(DownloadProgressEvent {
            track_id,
            status: "completed".to_string(),
            downloaded_bytes: written,
            total_bytes: Some(written),
            error: None,
        });
        Ok(entry)
    }

    pub fn remove_download(&self, track_id: &str) -> Result<bool, String> {
        let removed = self
            .library
            .remove_downloaded_track(track_id)
            .map_err(|e| redact_sensitive_data(&e.to_string()))?;
        if let Some(rel) = removed {
            let candidate = self.downloads_dir.join(rel);
            if let Some(safe) = ensure_contained_non_symlink(&candidate, &self.downloads_dir) {
                let _ = std::fs::remove_file(safe);
            }
            return Ok(true);
        }
        Ok(false)
    }

    pub fn clear_all(&self) -> Result<usize, String> {
        let paths = self
            .library
            .clear_downloaded_tracks()
            .map_err(|e| redact_sensitive_data(&e.to_string()))?;
        let mut count = 0usize;
        for rel in paths {
            let candidate = self.downloads_dir.join(rel);
            if let Some(safe) = ensure_contained_non_symlink(&candidate, &self.downloads_dir) {
                if std::fs::remove_file(safe).is_ok() {
                    count += 1;
                }
            }
        }
        Ok(count)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::{header, HeaderMap, StatusCode};
    use axum::response::IntoResponse;
    use axum::routing::{get, post};
    use axum::Router;
    use serde_json::json;
    use stave_core::StreamConfig;
    use std::sync::atomic::{AtomicUsize, Ordering};

    fn temp_dl_dir(tag: &str) -> PathBuf {
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!("stave_dl_test_{tag}_{nanos}"));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn test_track() -> Track {
        Track {
            id: "dl_test_1".to_string(),
            title: "Test Song".to_string(),
            artist: "Test Artist".to_string(),
            album: "Test Album".to_string(),
            cover_url: String::new(),
            duration_seconds: 180,
            is_liked: false,
            stream_url: None,
            album_id: None,
            artist_id: None,
            added_at: 0,
        }
    }

    fn make_mock_resolver(
        base_url: &str,
        diagnostics: Arc<DiagnosticsBuffer>,
    ) -> Arc<StreamResolver> {
        let cfg = StreamConfig {
            player_url: format!("{base_url}/youtubei/v1/player"),
            search_url: format!("{base_url}/youtubei/v1/search"),
            visitor_data_url: format!("{base_url}/sw.js_data"),
            enable_public_fallbacks: false,
            allow_insecure_endpoints_for_tests: true,
            bot_cooldown: Duration::from_secs(60),
            ..StreamConfig::default()
        };
        Arc::new(StreamResolver::new(cfg, diagnostics).unwrap())
    }

    #[test]
    fn safe_download_stem_is_deterministic_and_alphanumeric() {
        let a = safe_download_stem("../../etc/passwd");
        let b = safe_download_stem("../../etc/passwd");
        assert_eq!(a, b);
        assert!(a.starts_with("dl_"));
        assert!(a.chars().all(|c| c.is_ascii_alphanumeric() || c == '_'));
    }

    #[test]
    fn ext_for_content_type_maps_known_audio_types() {
        assert_eq!(ext_for_content_type("audio/webm; codecs=opus"), "webm");
        assert_eq!(ext_for_content_type("audio/ogg"), "ogg");
        assert_eq!(ext_for_content_type("audio/flac"), "flac");
        assert_eq!(ext_for_content_type("audio/mpeg"), "mp3");
        assert_eq!(ext_for_content_type("audio/mp4"), "m4a");
    }

    #[test]
    fn parse_content_range_extracts_total() {
        assert_eq!(
            parse_total_from_content_range(Some("bytes 0-15/1024")),
            Some(1024)
        );
        assert_eq!(parse_total_from_content_range(Some("bytes 0-15/*")), None);
        assert_eq!(parse_total_from_content_range(None), None);
    }

    #[tokio::test]
    async fn download_track_sends_range_and_user_agent_and_writes_atomically() {
        let dir = temp_dl_dir("headers_206");
        let dl_dir = dir.join("downloads");
        let audio_bytes = b"STAVE_MOCK_AUDIO_PAYLOAD_206".to_vec();
        let payload_clone = audio_bytes.clone();

        let audio_app = Router::new().route(
            "/audio/ok",
            get(move |headers: HeaderMap| {
                let bytes = payload_clone.clone();
                async move {
                    let has_range = headers
                        .get(header::RANGE)
                        .and_then(|v| v.to_str().ok())
                        .is_some_and(|r| r == "bytes=0-");
                    let has_ua = headers
                        .get(header::USER_AGENT)
                        .and_then(|v| v.to_str().ok())
                        .is_some_and(|u| !u.trim().is_empty());
                    if !has_range || !has_ua {
                        return (StatusCode::FORBIDDEN, "missing headers").into_response();
                    }
                    let len = bytes.len();
                    (
                        StatusCode::PARTIAL_CONTENT,
                        [
                            (header::CONTENT_TYPE, "audio/mp4".to_string()),
                            (header::CONTENT_RANGE, format!("bytes 0-{}/{len}", len - 1)),
                        ],
                        bytes,
                    )
                        .into_response()
                }
            }),
        );
        let audio_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let audio_port = audio_listener.local_addr().unwrap().port();
        let audio_task = tokio::spawn(async move {
            let _ = axum::serve(audio_listener, audio_app).await;
        });

        let stream_url = format!("http://127.0.0.1:{audio_port}/audio/ok");
        let yt_app = Router::new()
            .route(
                "/youtubei/v1/search",
                post(|| async {
                    axum::Json(json!({
                        "contents": {
                            "twoColumnSearchResultsRenderer": {
                                "primaryContents": {
                                    "sectionListRenderer": {
                                        "contents": [{
                                            "itemSectionRenderer": {
                                                "contents": [{
                                                    "videoRenderer": {
                                                        "videoId": "vid12345678",
                                                        "title": { "runs": [{ "text": "Test Song" }] },
                                                        "ownerText": { "runs": [{ "text": "Test Artist - Topic" }] },
                                                        "lengthText": { "simpleText": "3:00" }
                                                    }
                                                }]
                                            }
                                        }]
                                    }
                                }
                            }
                        }
                    }))
                }),
            )
            .route(
                "/youtubei/v1/player",
                post(move || {
                    let url = stream_url.clone();
                    async move {
                        axum::Json(json!({
                            "playabilityStatus": { "status": "OK" },
                            "streamingData": {
                                "adaptiveFormats": [{
                                    "itag": 140,
                                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                                    "bitrate": 128000,
                                    "url": url
                                }]
                            }
                        }))
                    }
                }),
            );
        let yt_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let yt_port = yt_listener.local_addr().unwrap().port();
        let yt_task = tokio::spawn(async move {
            let _ = axum::serve(yt_listener, yt_app).await;
        });

        let diagnostics = Arc::new(DiagnosticsBuffer::new(32));
        let library = Arc::new(LibraryStore::open_in_memory().unwrap());
        let resolver = make_mock_resolver(
            &format!("http://127.0.0.1:{yt_port}"),
            Arc::clone(&diagnostics),
        );
        let mgr = DownloadManager::new_for_tests(
            dl_dir.clone(),
            resolver,
            Arc::clone(&library),
            diagnostics,
        )
        .unwrap();

        let entry = mgr
            .download_track(test_track(), AudioQualityPreference::Auto)
            .await
            .expect("download should succeed with Range + UA");
        assert_eq!(entry.bytes, audio_bytes.len() as u64);
        assert_eq!(
            std::fs::read(dl_dir.join(&entry.file_path)).unwrap(),
            audio_bytes
        );
        assert!(library.get_downloaded_track("dl_test_1").unwrap().is_some());
        let leftovers: Vec<_> = std::fs::read_dir(&dl_dir)
            .unwrap()
            .filter_map(Result::ok)
            .filter(|e| e.file_name().to_string_lossy().ends_with(".tmp"))
            .collect();
        assert!(leftovers.is_empty(), "no .tmp files should remain");

        audio_task.abort();
        yt_task.abort();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn download_track_recovers_once_from_http_403() {
        let dir = temp_dl_dir("recover_403");
        let dl_dir = dir.join("downloads");
        let player_hits = Arc::new(AtomicUsize::new(0));
        let player_hits_srv = Arc::clone(&player_hits);
        let audio_bytes = b"RECOVERED_AUDIO".to_vec();
        let bytes_clone = audio_bytes.clone();

        let audio_app = Router::new()
            .route(
                "/audio/expired",
                get(|| async { (StatusCode::FORBIDDEN, "expired").into_response() }),
            )
            .route(
                "/audio/fresh",
                get(move || {
                    let b = bytes_clone.clone();
                    async move {
                        (StatusCode::OK, [(header::CONTENT_TYPE, "audio/mp4")], b).into_response()
                    }
                }),
            );
        let audio_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let audio_port = audio_listener.local_addr().unwrap().port();
        let audio_task = tokio::spawn(async move {
            let _ = axum::serve(audio_listener, audio_app).await;
        });

        let yt_app = Router::new()
            .route(
                "/youtubei/v1/search",
                post(|| async {
                    axum::Json(json!({
                        "contents": {
                            "twoColumnSearchResultsRenderer": {
                                "primaryContents": {
                                    "sectionListRenderer": {
                                        "contents": [{
                                            "itemSectionRenderer": {
                                                "contents": [{
                                                    "videoRenderer": {
                                                        "videoId": "vid12345678",
                                                        "title": { "runs": [{ "text": "Test Song" }] },
                                                        "ownerText": { "runs": [{ "text": "Test Artist - Topic" }] },
                                                        "lengthText": { "simpleText": "3:00" }
                                                    }
                                                }]
                                            }
                                        }]
                                    }
                                }
                            }
                        }
                    }))
                }),
            )
            .route(
                "/youtubei/v1/player",
                post(move || {
                    let hit = player_hits_srv.fetch_add(1, Ordering::SeqCst);
                    let url = if hit == 0 {
                        format!("http://127.0.0.1:{audio_port}/audio/expired")
                    } else {
                        format!("http://127.0.0.1:{audio_port}/audio/fresh")
                    };
                    async move {
                        axum::Json(json!({
                            "playabilityStatus": { "status": "OK" },
                            "streamingData": {
                                "adaptiveFormats": [{
                                    "itag": 140,
                                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                                    "bitrate": 128000,
                                    "url": url
                                }]
                            }
                        }))
                    }
                }),
            );
        let yt_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let yt_port = yt_listener.local_addr().unwrap().port();
        let yt_task = tokio::spawn(async move {
            let _ = axum::serve(yt_listener, yt_app).await;
        });

        let diagnostics = Arc::new(DiagnosticsBuffer::new(32));
        let library = Arc::new(LibraryStore::open_in_memory().unwrap());
        let resolver = make_mock_resolver(
            &format!("http://127.0.0.1:{yt_port}"),
            Arc::clone(&diagnostics),
        );
        let mgr = DownloadManager::new_for_tests(
            dl_dir.clone(),
            resolver,
            Arc::clone(&library),
            diagnostics,
        )
        .unwrap();

        let entry = mgr
            .download_track(test_track(), AudioQualityPreference::Auto)
            .await
            .expect("download should recover once from 403");
        assert!(player_hits.load(Ordering::SeqCst) >= 2);
        assert_eq!(
            std::fs::read(dl_dir.join(&entry.file_path)).unwrap(),
            audio_bytes
        );

        audio_task.abort();
        yt_task.abort();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
