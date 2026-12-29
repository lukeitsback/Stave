use std::collections::HashSet;
use std::net::IpAddr;
use std::path::{Path as FsPath, PathBuf};
use std::str::FromStr;
use std::sync::Arc;

use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, HeaderValue, Method, StatusCode, Uri};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::Router;
use rand::RngCore;
use stave_core::{LibraryStore, Playlist, Track};
use tokio::io::AsyncReadExt;
use tokio::task::JoinHandle;

const MAX_COVER_BYTES: u64 = 10 * 1024 * 1024;
const DEFAULT_ALLOWED_ORIGIN: &str = "http://tauri.localhost";
const ALLOWED_ORIGINS: &[&str] = &[
    "http://tauri.localhost",
    "https://tauri.localhost",
    "tauri://localhost",
    #[cfg(debug_assertions)]
    "http://localhost:1420",
    #[cfg(debug_assertions)]
    "http://127.0.0.1:1420",
];

pub struct ProxyState {
    port: u16,
    session_token: String,
    library: Arc<LibraryStore>,
    local_covers_dir: PathBuf,
    backup_media_dir: PathBuf,
}

pub fn is_loopback_url(url: &str) -> bool {
    let Ok(parsed) = reqwest::Url::parse(url.trim()) else {
        return false;
    };
    if !matches!(parsed.scheme(), "http" | "https") {
        return false;
    }
    let Some(host) = parsed.host_str() else {
        return false;
    };
    if host.eq_ignore_ascii_case("localhost") {
        return true;
    }
    let bare = host
        .strip_prefix('[')
        .and_then(|s| s.strip_suffix(']'))
        .unwrap_or(host);
    IpAddr::from_str(bare).is_ok_and(|ip| ip.is_loopback())
}

pub fn sanitize_track_for_persistence(mut track: Track) -> Track {
    if is_loopback_url(&track.cover_url) {
        track.cover_url.clear();
    }
    if track.stream_url.as_deref().is_some_and(is_loopback_url) {
        track.stream_url = None;
    }
    track
}

impl ProxyState {
    pub fn local_cover_url_for(&self, track_id: &str) -> String {
        format!(
            "http://127.0.0.1:{}/s/{}/cover/{track_id}",
            self.port, self.session_token
        )
    }

    pub fn playlist_cover_url_for(&self, playlist_id: &str) -> String {
        format!(
            "http://127.0.0.1:{}/s/{}/playlist-cover/{}",
            self.port,
            self.session_token,
            percent_encode_path_segment(playlist_id)
        )
    }

    pub fn rewrite_track_cover_with_set(
        &self,
        mut track: Track,
        local_covers: &HashSet<String>,
    ) -> Track {
        if track.id.starts_with("local_") {
            if local_covers.contains(&track.id) {
                track.cover_url = self.local_cover_url_for(&track.id);
            } else if is_loopback_url(&track.cover_url) {
                track.cover_url.clear();
            }
        } else if is_loopback_url(&track.cover_url) {
            track.cover_url.clear();
        }
        track
    }

    pub fn rewrite_playlist_with_set(
        &self,
        mut pl: Playlist,
        local_covers: &HashSet<String>,
    ) -> Playlist {
        let has_cover = self
            .library
            .resolve_playlist_cover_path(&pl.id)
            .ok()
            .flatten()
            .is_some_and(|p| resolve_contained_file_path(&p, &self.backup_media_dir).is_some());
        if has_cover {
            pl.custom_cover_url = Some(self.playlist_cover_url_for(&pl.id));
        } else if pl.custom_cover_url.as_deref().is_some_and(is_loopback_url) {
            pl.custom_cover_url = None;
        }
        pl.tracks = pl
            .tracks
            .into_iter()
            .map(|t| self.rewrite_track_cover_with_set(t, local_covers))
            .collect();
        pl
    }

    pub fn rewrite_track_cover_for_ui(&self, mut track: Track) -> Track {
        if track.id.starts_with("local_") {
            let has_cover = self
                .library
                .resolve_local_cover_path(&track.id)
                .ok()
                .flatten()
                .is_some_and(|p| resolve_contained_file_path(&p, &self.local_covers_dir).is_some());
            if has_cover {
                track.cover_url = self.local_cover_url_for(&track.id);
            } else if is_loopback_url(&track.cover_url) {
                track.cover_url.clear();
            }
        } else if is_loopback_url(&track.cover_url) {
            track.cover_url.clear();
        }
        track
    }

    pub fn rewrite_playlist_for_ui(&self, mut pl: Playlist) -> Playlist {
        let has_cover = self
            .library
            .resolve_playlist_cover_path(&pl.id)
            .ok()
            .flatten()
            .is_some_and(|p| resolve_contained_file_path(&p, &self.backup_media_dir).is_some());
        if has_cover {
            pl.custom_cover_url = Some(self.playlist_cover_url_for(&pl.id));
        } else if pl.custom_cover_url.as_deref().is_some_and(is_loopback_url) {
            pl.custom_cover_url = None;
        }
        pl.tracks = pl
            .tracks
            .into_iter()
            .map(|t| self.rewrite_track_cover_for_ui(t))
            .collect();
        pl
    }

    pub fn port(&self) -> u16 {
        self.port
    }
}

fn gen_hex_token(num_bytes: usize) -> String {
    let mut bytes = vec![0u8; num_bytes];
    rand::thread_rng().fill_bytes(&mut bytes);
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn percent_encode_path_segment(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for byte in raw.bytes() {
        let is_unreserved =
            byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'.' | b'_' | b'~');
        if is_unreserved {
            out.push(byte as char);
        } else {
            out.push('%');
            let hi = (byte >> 4) & 0x0f;
            let lo = byte & 0x0f;
            out.push(
                char::from_digit(u32::from(hi), 16)
                    .unwrap_or('0')
                    .to_ascii_uppercase(),
            );
            out.push(
                char::from_digit(u32::from(lo), 16)
                    .unwrap_or('0')
                    .to_ascii_uppercase(),
            );
        }
    }
    out
}

fn percent_decode_path_segment(raw: &str) -> Option<String> {
    let bytes = raw.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return None;
            }
            let hi = (bytes[i + 1] as char).to_digit(16)?;
            let lo = (bytes[i + 2] as char).to_digit(16)?;
            out.push(((hi << 4) | lo) as u8);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    let len_diff = std::hint::black_box(a.len() ^ b.len());
    if len_diff != 0 {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff = std::hint::black_box(diff | std::hint::black_box(x ^ y));
    }
    std::hint::black_box(diff) == 0
}

fn resolve_allowed_origin(req_origin: Option<&HeaderValue>) -> Option<&'static str> {
    match req_origin {
        None => Some(DEFAULT_ALLOWED_ORIGIN),
        Some(value) => value
            .to_str()
            .ok()
            .and_then(|origin| ALLOWED_ORIGINS.iter().copied().find(|&o| o == origin)),
    }
}

fn apply_cors_headers(resp: &mut Response, allowed_origin: Option<&'static str>) {
    if let Some(origin) = allowed_origin {
        resp.headers_mut().insert(
            header::ACCESS_CONTROL_ALLOW_ORIGIN,
            HeaderValue::from_static(origin),
        );
    }
    resp.headers_mut().insert(
        header::ACCESS_CONTROL_EXPOSE_HEADERS,
        HeaderValue::from_static("Content-Length"),
    );
    resp.headers_mut().insert(
        header::ACCESS_CONTROL_ALLOW_METHODS,
        HeaderValue::from_static("GET, HEAD, OPTIONS"),
    );
    resp.headers_mut().insert(
        header::ACCESS_CONTROL_ALLOW_HEADERS,
        HeaderValue::from_static("Range"),
    );
    resp.headers_mut()
        .insert(header::VARY, HeaderValue::from_static("Origin"));
}

#[allow(clippy::result_large_err)]
fn authorize_request(
    state: &ProxyState,
    token: &str,
    headers: &HeaderMap,
) -> Result<&'static str, Response> {
    if !constant_time_eq(token.as_bytes(), state.session_token.as_bytes()) {
        return Err(error_response(
            StatusCode::FORBIDDEN,
            "invalid session token",
            None,
        ));
    }

    let Some(origin) = resolve_allowed_origin(headers.get(header::ORIGIN)) else {
        return Err(error_response(
            StatusCode::FORBIDDEN,
            "origin not allowed",
            None,
        ));
    };

    Ok(origin)
}

fn error_response(
    status: StatusCode,
    message: &'static str,
    allowed_origin: Option<&'static str>,
) -> Response {
    let mut resp = (status, message).into_response();
    apply_cors_headers(&mut resp, allowed_origin);
    resp
}

fn image_content_type_for_path(path: &str, bytes: &[u8]) -> &'static str {
    match FsPath::new(path)
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| e.to_ascii_lowercase())
        .as_deref()
    {
        Some("png") => return "image/png",
        Some("webp") => return "image/webp",
        Some("gif") => return "image/gif",
        Some("jpg") | Some("jpeg") => return "image/jpeg",
        _ => {}
    }

    if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        "image/png"
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        "image/webp"
    } else if bytes.starts_with(b"GIF8") {
        "image/gif"
    } else {
        "image/jpeg"
    }
}

async fn serve_cover_file(path: Option<String>, method: Method, origin: &'static str) -> Response {
    serve_cover_file_with_limit(path, method, origin, MAX_COVER_BYTES).await
}

fn cover_error_response(
    status: StatusCode,
    message: &'static str,
    origin: &'static str,
) -> Response {
    let mut resp = (status, message).into_response();
    apply_cors_headers(&mut resp, Some(origin));
    resp
}

async fn serve_cover_file_with_limit(
    path: Option<String>,
    method: Method,
    origin: &'static str,
    max_bytes: u64,
) -> Response {
    let Some(path) = path else {
        return cover_error_response(StatusCode::NOT_FOUND, "cover not found", origin);
    };

    let file = match tokio::fs::File::open(&path).await {
        Ok(f) => f,
        Err(_) => return cover_error_response(StatusCode::NOT_FOUND, "cover not found", origin),
    };
    let meta = match file.metadata().await {
        Ok(m) if m.is_file() => m,
        _ => return cover_error_response(StatusCode::NOT_FOUND, "cover not found", origin),
    };
    if meta.len() > max_bytes {
        return cover_error_response(StatusCode::PAYLOAD_TOO_LARGE, "cover too large", origin);
    }

    let (bytes, content_type, content_len) = if method == Method::HEAD {
        let ct = image_content_type_for_path(&path, &[]);
        (Vec::new(), ct, meta.len())
    } else {
        let mut buf = Vec::with_capacity(meta.len().min(max_bytes) as usize);
        if file
            .take(max_bytes.saturating_add(1))
            .read_to_end(&mut buf)
            .await
            .is_err()
        {
            return cover_error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                "failed to read cover",
                origin,
            );
        }
        if buf.len() as u64 > max_bytes {
            return cover_error_response(StatusCode::PAYLOAD_TOO_LARGE, "cover too large", origin);
        }
        let ct = image_content_type_for_path(&path, &buf);
        let len = buf.len() as u64;
        (buf, ct, len)
    };

    let body = if method == Method::HEAD {
        Body::empty()
    } else {
        Body::from(bytes)
    };
    let mut resp = Response::builder()
        .status(StatusCode::OK)
        .body(body)
        .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response());
    resp.headers_mut()
        .insert(header::CONTENT_TYPE, HeaderValue::from_static(content_type));
    if let Ok(v) = HeaderValue::from_str(&content_len.to_string()) {
        resp.headers_mut().insert(header::CONTENT_LENGTH, v);
    }
    resp.headers_mut().insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static("private, max-age=3600"),
    );
    apply_cors_headers(&mut resp, Some(origin));
    resp
}

async fn handle_local_cover(
    State(state): State<Arc<ProxyState>>,
    Path((token, track_id)): Path<(String, String)>,
    method: Method,
    headers: HeaderMap,
) -> Response {
    let origin = match authorize_request(&state, &token, &headers) {
        Ok(origin) => origin,
        Err(resp) => return resp,
    };
    if method == Method::OPTIONS {
        let mut resp = StatusCode::NO_CONTENT.into_response();
        apply_cors_headers(&mut resp, Some(origin));
        return resp;
    }
    let path = match state.library.resolve_local_cover_path(&track_id) {
        Ok(Some(raw)) => resolve_contained_file_path(&raw, &state.local_covers_dir),
        Ok(None) => None,
        Err(_) => {
            return error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                "failed to resolve cover",
                Some(origin),
            );
        }
    };
    serve_cover_file(path, method, origin).await
}

pub fn is_valid_local_audio_path(raw_file: &str, folder_root: &str) -> bool {
    resolve_contained_file_path(raw_file, FsPath::new(folder_root)).is_some()
}

fn resolve_contained_file_path(raw_path: &str, base_dir: &FsPath) -> Option<String> {
    let candidate = FsPath::new(raw_path);
    let link_meta = std::fs::symlink_metadata(candidate).ok()?;
    if link_meta.file_type().is_symlink() || !link_meta.is_file() {
        return None;
    }
    let canonical_base = std::fs::canonicalize(base_dir).ok()?;
    let canonical_file = std::fs::canonicalize(candidate).ok()?;
    if canonical_file.starts_with(&canonical_base) && canonical_file != canonical_base {
        Some(canonical_file.to_string_lossy().to_string())
    } else {
        None
    }
}

async fn handle_playlist_cover(
    State(state): State<Arc<ProxyState>>,
    Path((token, _)): Path<(String, String)>,
    uri: Uri,
    method: Method,
    headers: HeaderMap,
) -> Response {
    let origin = match authorize_request(&state, &token, &headers) {
        Ok(origin) => origin,
        Err(resp) => return resp,
    };
    if method == Method::OPTIONS {
        let mut resp = StatusCode::NO_CONTENT.into_response();
        apply_cors_headers(&mut resp, Some(origin));
        return resp;
    }
    let prefix = format!("/s/{token}/playlist-cover/");
    let Some(raw_playlist_id) = uri.path().strip_prefix(&prefix) else {
        return error_response(StatusCode::BAD_REQUEST, "invalid route path", Some(origin));
    };
    let Some(playlist_id) = percent_decode_path_segment(raw_playlist_id) else {
        return error_response(
            StatusCode::BAD_REQUEST,
            "invalid playlist id encoding",
            Some(origin),
        );
    };
    let path = match state.library.resolve_playlist_cover_path(&playlist_id) {
        Ok(Some(raw)) => resolve_contained_file_path(&raw, &state.backup_media_dir),
        Ok(None) => None,
        Err(_) => {
            return error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                "failed to resolve playlist cover",
                Some(origin),
            );
        }
    };
    serve_cover_file(path, method, origin).await
}

/// Starts the loopback-only HTTP cover proxy (`/cover/` and `/playlist-cover/`)
/// protected by an ephemeral port and per-process random session token.
pub async fn start_loopback_proxy(
    library: Arc<LibraryStore>,
    local_covers_dir: PathBuf,
    backup_media_dir: PathBuf,
) -> Result<(u16, Arc<ProxyState>, JoinHandle<()>), String> {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
        .await
        .map_err(|e| format!("failed to bind loopback proxy: {e}"))?;
    let port = listener
        .local_addr()
        .map_err(|e| format!("failed to read proxy port: {e}"))?
        .port();

    let state = Arc::new(ProxyState {
        port,
        session_token: gen_hex_token(16),
        library,
        local_covers_dir,
        backup_media_dir,
    });

    let router = Router::new()
        .route(
            "/s/{token}/cover/{track_id}",
            get(handle_local_cover)
                .head(handle_local_cover)
                .options(handle_local_cover),
        )
        .route(
            "/s/{token}/playlist-cover/{playlist_id}",
            get(handle_playlist_cover)
                .head(handle_playlist_cover)
                .options(handle_playlist_cover),
        )
        .with_state(Arc::clone(&state));

    let task = tokio::spawn(async move {
        let _ = axum::serve(listener, router).await;
    });

    Ok((port, state, task))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    use stave_core::LocalFileRecord;

    static TEMP_SEQ: AtomicU64 = AtomicU64::new(0);

    fn temp_test_dir(label: &str) -> PathBuf {
        let seq = TEMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!(
            "stave_proxy_test_{label}_{}_{seq}",
            std::process::id()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn make_memory_library() -> Arc<LibraryStore> {
        Arc::new(LibraryStore::open_in_memory().unwrap())
    }

    #[tokio::test]
    async fn test_proxy_auth_cors_and_origin_enforcement() {
        let dir = temp_test_dir("auth");
        let cover_path = dir.join("cover.png");
        let png_bytes: Vec<u8> = vec![
            0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D,
        ];
        std::fs::write(&cover_path, &png_bytes).unwrap();
        let library = make_memory_library();
        let folder = library
            .add_local_folder(&dir.to_string_lossy(), &dir.to_string_lossy())
            .unwrap();
        let track_id = "local_auth_cover".to_string();
        let audio_path = dir.join("dummy.flac");
        std::fs::write(&audio_path, b"fake").unwrap();
        library
            .upsert_local_track(
                &Track {
                    id: track_id.clone(),
                    title: "Auth Cover".to_string(),
                    artist: "Artist".to_string(),
                    ..Default::default()
                },
                &LocalFileRecord {
                    track_id: track_id.clone(),
                    folder_id: folder.id,
                    canonical_path: audio_path.to_string_lossy().to_string(),
                    modified_unix_ms: 1,
                    file_size_bytes: 4,
                    duration_ms: 1000,
                    title_norm: "auth cover".to_string(),
                    artist_norm: "artist".to_string(),
                    cover_path: Some(cover_path.to_string_lossy().to_string()),
                    replaygain_db: None,
                    missing_since: None,
                },
            )
            .unwrap();

        let (port, proxy, proxy_task) = start_loopback_proxy(library, dir.clone(), dir.clone())
            .await
            .unwrap();

        let valid_url = proxy.local_cover_url_for(&track_id);
        let client = reqwest::Client::new();

        // 1. Wrong session token -> 403 with NO ACAO header (even when Origin is valid)
        let bad_resp = client
            .get(format!(
                "http://127.0.0.1:{port}/s/badtoken/cover/{track_id}"
            ))
            .header(header::ORIGIN, "http://tauri.localhost")
            .send()
            .await
            .unwrap();
        assert_eq!(bad_resp.status(), StatusCode::FORBIDDEN);
        assert!(bad_resp
            .headers()
            .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
            .is_none());

        let bad_no_origin = client
            .get(format!(
                "http://127.0.0.1:{port}/s/badtoken/cover/{track_id}"
            ))
            .send()
            .await
            .unwrap();
        assert_eq!(bad_no_origin.status(), StatusCode::FORBIDDEN);
        assert!(bad_no_origin
            .headers()
            .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
            .is_none());

        // 2. Valid token, absent Origin -> 200 + ACAO http://tauri.localhost + Content-Length exposed
        let no_origin = client.get(&valid_url).send().await.unwrap();
        assert_eq!(no_origin.status(), StatusCode::OK);
        assert_eq!(
            no_origin
                .headers()
                .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
                .and_then(|v| v.to_str().ok()),
            Some("http://tauri.localhost")
        );
        assert_eq!(
            no_origin
                .headers()
                .get(header::ACCESS_CONTROL_EXPOSE_HEADERS)
                .and_then(|v| v.to_str().ok()),
            Some("Content-Length")
        );

        // 3. Allowed Origin http://tauri.localhost -> 200
        let ok_origin = client
            .get(&valid_url)
            .header(header::ORIGIN, "http://tauri.localhost")
            .send()
            .await
            .unwrap();
        assert_eq!(ok_origin.status(), StatusCode::OK);
        assert_eq!(
            ok_origin
                .headers()
                .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
                .and_then(|v| v.to_str().ok()),
            Some("http://tauri.localhost")
        );

        // 4. Evil Origin -> 403
        let evil_origin = client
            .get(&valid_url)
            .header(header::ORIGIN, "https://evil.example")
            .send()
            .await
            .unwrap();
        assert_eq!(evil_origin.status(), StatusCode::FORBIDDEN);
        assert!(evil_origin
            .headers()
            .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
            .is_none());

        // 4b. Non-UTF-8 Origin -> 403 with no ACAO header
        let non_utf8_origin = client
            .get(&valid_url)
            .header(
                header::ORIGIN,
                HeaderValue::from_bytes(b"https://\xff.example").unwrap(),
            )
            .send()
            .await
            .unwrap();
        assert_eq!(non_utf8_origin.status(), StatusCode::FORBIDDEN);
        assert!(non_utf8_origin
            .headers()
            .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
            .is_none());

        // 5. OPTIONS preflight -> 204 + CORS headers (no Accept-Ranges)
        let preflight = client
            .request(reqwest::Method::OPTIONS, &valid_url)
            .header(header::ORIGIN, "http://localhost:1420")
            .send()
            .await
            .unwrap();
        assert_eq!(preflight.status(), StatusCode::NO_CONTENT);
        assert_eq!(
            preflight
                .headers()
                .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
                .and_then(|v| v.to_str().ok()),
            Some("http://localhost:1420")
        );
        assert_eq!(
            preflight
                .headers()
                .get(header::ACCESS_CONTROL_ALLOW_METHODS)
                .and_then(|v| v.to_str().ok()),
            Some("GET, HEAD, OPTIONS")
        );
        assert_eq!(
            preflight
                .headers()
                .get(header::ACCESS_CONTROL_ALLOW_HEADERS)
                .and_then(|v| v.to_str().ok()),
            Some("Range")
        );
        assert!(preflight.headers().get(header::ACCEPT_RANGES).is_none());
        assert_eq!(
            preflight
                .headers()
                .get(header::VARY)
                .and_then(|v| v.to_str().ok()),
            Some("Origin")
        );

        proxy_task.abort();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn test_proxy_local_cover_and_playlist_cover_endpoints() {
        let dir = temp_test_dir("local_cover");
        let audio_path = dir.join("song.mp3");
        let cover_path = dir.join("cover.png");
        let playlist_cover_path = dir.join("pl_cover.png");
        let png_bytes: Vec<u8> = vec![
            0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D,
        ];
        std::fs::write(&audio_path, b"fake").unwrap();
        std::fs::write(&cover_path, &png_bytes).unwrap();
        std::fs::write(&playlist_cover_path, &png_bytes).unwrap();

        let library = make_memory_library();
        let folder = library
            .add_local_folder(&dir.to_string_lossy(), &dir.to_string_lossy())
            .unwrap();
        let track_id = "local_fedcba9876543210".to_string();
        let track = Track {
            id: track_id.clone(),
            title: "Covered".to_string(),
            artist: "Artist".to_string(),
            cover_url: "http://127.0.0.1:9999/s/old/cover/stale".to_string(),
            ..Default::default()
        };
        let record = LocalFileRecord {
            track_id: track_id.clone(),
            folder_id: folder.id,
            canonical_path: audio_path.to_string_lossy().to_string(),
            modified_unix_ms: 1,
            file_size_bytes: 4,
            duration_ms: 1000,
            title_norm: "covered".to_string(),
            artist_norm: "artist".to_string(),
            cover_path: Some(cover_path.to_string_lossy().to_string()),
            replaygain_db: None,
            missing_since: None,
        };
        library.upsert_local_track(&track, &record).unwrap();

        let pl = library.create_playlist("My PL", "desc").unwrap();
        let file_uri = reqwest::Url::from_file_path(&playlist_cover_path)
            .unwrap()
            .to_string();
        library
            .set_playlist_custom_cover(&pl.id, Some(&file_uri))
            .unwrap();
        library.add_track_to_playlist(&pl.id, &track).unwrap();

        let (_port, proxy, proxy_task) =
            start_loopback_proxy(Arc::clone(&library), dir.clone(), dir.clone())
                .await
                .unwrap();

        let client = reqwest::Client::new();

        // Local track cover -> 200 image/png
        let cov = client
            .get(proxy.local_cover_url_for(&track_id))
            .send()
            .await
            .unwrap();
        assert_eq!(cov.status(), StatusCode::OK);
        assert_eq!(
            cov.headers()
                .get(header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok()),
            Some("image/png")
        );
        assert_eq!(
            cov.headers()
                .get(header::CACHE_CONTROL)
                .and_then(|v| v.to_str().ok()),
            Some("private, max-age=3600")
        );
        assert_eq!(cov.bytes().await.unwrap().as_ref(), png_bytes.as_slice());

        // Playlist custom cover inside backup_media_dir -> 200 image/png
        let pl_cov = client
            .get(proxy.playlist_cover_url_for(&pl.id))
            .send()
            .await
            .unwrap();
        assert_eq!(pl_cov.status(), StatusCode::OK);
        assert_eq!(
            pl_cov
                .headers()
                .get(header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok()),
            Some("image/png")
        );
        assert_eq!(pl_cov.bytes().await.unwrap().as_ref(), png_bytes.as_slice());

        // Playlist custom cover outside backup_media_dir -> 404 (never read/served)
        let outside_dir = temp_test_dir("local_cover_outside");
        let outside_cover_path = outside_dir.join("secret.png");
        std::fs::write(&outside_cover_path, &png_bytes).unwrap();
        let pl_outside = library.create_playlist("Outside PL", "desc").unwrap();
        let outside_uri = reqwest::Url::from_file_path(&outside_cover_path)
            .unwrap()
            .to_string();
        library
            .set_playlist_custom_cover(&pl_outside.id, Some(&outside_uri))
            .unwrap();
        let outside_resp = client
            .get(proxy.playlist_cover_url_for(&pl_outside.id))
            .send()
            .await
            .unwrap();
        assert_eq!(outside_resp.status(), StatusCode::NOT_FOUND);
        let pl_outside_loaded = library.get_playlist(&pl_outside.id).unwrap().unwrap();
        let rewritten_outside = proxy.rewrite_playlist_for_ui(pl_outside_loaded);
        assert_ne!(
            rewritten_outside.custom_cover_url,
            Some(proxy.playlist_cover_url_for(&pl_outside.id))
        );
        let _ = std::fs::remove_dir_all(&outside_dir);

        // Missing covers -> 404
        assert_eq!(
            client
                .get(proxy.local_cover_url_for("local_missing"))
                .send()
                .await
                .unwrap()
                .status(),
            StatusCode::NOT_FOUND
        );
        assert_eq!(
            client
                .get(proxy.playlist_cover_url_for("pl_missing"))
                .send()
                .await
                .unwrap()
                .status(),
            StatusCode::NOT_FOUND
        );

        // Wrong token -> 403 with NO ACAO
        let bad_cov = client
            .get(format!(
                "http://127.0.0.1:{}/s/bad/cover/{track_id}",
                proxy.port()
            ))
            .header(header::ORIGIN, "http://tauri.localhost")
            .send()
            .await
            .unwrap();
        assert_eq!(bad_cov.status(), StatusCode::FORBIDDEN);
        assert!(bad_cov
            .headers()
            .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
            .is_none());

        // UI rewrite helpers and persistence sanitizer
        let rewritten_track = proxy.rewrite_track_cover_for_ui(track.clone());
        assert_eq!(
            rewritten_track.cover_url,
            proxy.local_cover_url_for(&track_id)
        );
        let pl_loaded = library.get_playlist(&pl.id).unwrap().unwrap();
        let rewritten_pl = proxy.rewrite_playlist_for_ui(pl_loaded);
        assert_eq!(
            rewritten_pl.custom_cover_url,
            Some(proxy.playlist_cover_url_for(&pl.id))
        );
        assert_eq!(
            rewritten_pl.tracks[0].cover_url,
            proxy.local_cover_url_for(&track_id)
        );
        let sanitized = sanitize_track_for_persistence(rewritten_track);
        assert!(sanitized.cover_url.is_empty());

        proxy_task.abort();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn is_loopback_url_handles_ipv4_ipv6_and_localhost_variants() {
        for url in [
            "http://127.0.0.1:8080/a",
            "http://127.0.0.1/a",
            "https://127.0.0.1:8443/a",
            "http://127.0.0.2:9000/b",
            "http://localhost/c",
            "https://localhost:3000/c",
            "http://LOCALHOST:1234/d",
            "http://[::1]/e",
            "https://[::1]:443/f",
        ] {
            assert!(is_loopback_url(url), "expected loopback for {url}");
        }
        for url in [
            "",
            "not-a-url",
            "https://example.com/a",
            "http://localhost.evil.com/a",
            "ftp://127.0.0.1/a",
            "file:///C:/cover.jpg",
        ] {
            assert!(!is_loopback_url(url), "expected non-loopback for {url}");
        }
    }

    #[tokio::test]
    async fn serve_cover_file_enforces_size_limit_and_omits_accept_ranges() {
        let dir = temp_test_dir("cover_limit");
        let small_path = dir.join("small.png");
        let small_bytes = [0x89u8, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4];
        std::fs::write(&small_path, small_bytes).unwrap();

        let resp_ok = serve_cover_file_with_limit(
            Some(small_path.to_string_lossy().into_owned()),
            Method::GET,
            DEFAULT_ALLOWED_ORIGIN,
            64,
        )
        .await;
        assert_eq!(resp_ok.status(), StatusCode::OK);
        assert!(resp_ok.headers().get(header::ACCEPT_RANGES).is_none());
        assert_eq!(
            resp_ok
                .headers()
                .get(header::ACCESS_CONTROL_EXPOSE_HEADERS)
                .and_then(|v| v.to_str().ok()),
            Some("Content-Length")
        );

        let large_path = dir.join("large.png");
        std::fs::write(&large_path, vec![0u8; 128]).unwrap();
        let resp_large = serve_cover_file_with_limit(
            Some(large_path.to_string_lossy().into_owned()),
            Method::GET,
            DEFAULT_ALLOWED_ORIGIN,
            64,
        )
        .await;
        assert_eq!(resp_large.status(), StatusCode::PAYLOAD_TOO_LARGE);
        assert!(resp_large.headers().get(header::ACCEPT_RANGES).is_none());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn test_proxy_rejects_outside_and_symlink_local_cover_and_local_audio() {
        let dir = temp_test_dir("containment_guard");
        let music_dir = dir.join("music");
        let local_covers_dir = dir.join("local_covers");
        let backup_media_dir = dir.join("backup_media");
        let outside_dir = dir.join("outside");
        for d in [
            &music_dir,
            &local_covers_dir,
            &backup_media_dir,
            &outside_dir,
        ] {
            std::fs::create_dir_all(d).unwrap();
        }

        let valid_audio = music_dir.join("ok.flac");
        std::fs::write(&valid_audio, b"OK_AUDIO").unwrap();
        let secret_png = outside_dir.join("secret.png");
        let secret_png_bytes = b"\x89PNG\r\n\x1a\nSECRET_PNG";
        std::fs::write(&secret_png, secret_png_bytes).unwrap();
        let secret_audio = outside_dir.join("secret.flac");
        let secret_audio_bytes = b"SECRET_AUDIO_DATA";
        std::fs::write(&secret_audio, secret_audio_bytes).unwrap();

        let library = make_memory_library();
        let folder = library
            .add_local_folder(&music_dir.to_string_lossy(), &music_dir.to_string_lossy())
            .unwrap();

        let cov_track = Track {
            id: "local_outside_cov".to_string(),
            title: "Outside Cover".to_string(),
            artist: "Artist".to_string(),
            ..Default::default()
        };
        library
            .upsert_local_track(
                &cov_track,
                &LocalFileRecord {
                    track_id: cov_track.id.clone(),
                    folder_id: folder.id,
                    canonical_path: valid_audio.to_string_lossy().to_string(),
                    modified_unix_ms: 1,
                    file_size_bytes: 8,
                    duration_ms: 1000,
                    title_norm: "outside cover".to_string(),
                    artist_norm: "artist".to_string(),
                    cover_path: Some(secret_png.to_string_lossy().to_string()),
                    replaygain_db: None,
                    missing_since: None,
                },
            )
            .unwrap();

        let (_port, proxy, proxy_task) = start_loopback_proxy(
            Arc::clone(&library),
            local_covers_dir.clone(),
            backup_media_dir,
        )
        .await
        .unwrap();

        let client = reqwest::Client::new();

        let cov_resp = client
            .get(proxy.local_cover_url_for(&cov_track.id))
            .send()
            .await
            .unwrap();
        assert_eq!(cov_resp.status(), StatusCode::NOT_FOUND);
        assert!(!cov_resp
            .bytes()
            .await
            .unwrap()
            .windows(b"SECRET_PNG".len())
            .any(|w| w == b"SECRET_PNG"));
        let rewritten_cov = proxy.rewrite_track_cover_for_ui(cov_track.clone());
        assert_ne!(
            rewritten_cov.cover_url,
            proxy.local_cover_url_for(&cov_track.id)
        );
        assert!(!is_valid_local_audio_path(
            &secret_audio.to_string_lossy(),
            &music_dir.to_string_lossy()
        ));

        // Best-effort symlink checks when the OS allows creating file symlinks.
        let sym_cov = local_covers_dir.join("link.png");
        let sym_aud = music_dir.join("link.flac");
        #[cfg(windows)]
        let sym_ok = std::os::windows::fs::symlink_file(&secret_png, &sym_cov).is_ok()
            && std::os::windows::fs::symlink_file(&secret_audio, &sym_aud).is_ok();
        #[cfg(unix)]
        let sym_ok = std::os::unix::fs::symlink(&secret_png, &sym_cov).is_ok()
            && std::os::unix::fs::symlink(&secret_audio, &sym_aud).is_ok();
        #[cfg(not(any(windows, unix)))]
        let sym_ok = false;
        if sym_ok {
            let sym_track = Track {
                id: "local_symlink".to_string(),
                title: "Symlink".to_string(),
                artist: "Artist".to_string(),
                ..Default::default()
            };
            library
                .upsert_local_track(
                    &sym_track,
                    &LocalFileRecord {
                        track_id: sym_track.id.clone(),
                        folder_id: folder.id,
                        canonical_path: sym_aud.to_string_lossy().to_string(),
                        modified_unix_ms: 1,
                        file_size_bytes: 8,
                        duration_ms: 1000,
                        title_norm: "symlink".to_string(),
                        artist_norm: "artist".to_string(),
                        cover_path: Some(sym_cov.to_string_lossy().to_string()),
                        replaygain_db: None,
                        missing_since: None,
                    },
                )
                .unwrap();
            assert_eq!(
                client
                    .get(proxy.local_cover_url_for(&sym_track.id))
                    .send()
                    .await
                    .unwrap()
                    .status(),
                StatusCode::NOT_FOUND
            );
            assert!(!is_valid_local_audio_path(
                &sym_aud.to_string_lossy(),
                &music_dir.to_string_lossy()
            ));
        }

        proxy_task.abort();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn test_proxy_playlist_cover_percent_encodes_and_decodes_special_ids() {
        let dir = temp_test_dir("pl_cover_pct");
        let backup_media_dir = dir.join("backup_media");
        let covers_dir = backup_media_dir.join("playlist_covers");
        std::fs::create_dir_all(&covers_dir).unwrap();
        let cover_bytes = b"\x89PNG\r\n\x1a\nSPECIAL_ID_COVER";
        let cover_path = covers_dir.join("special.png");
        std::fs::write(&cover_path, cover_bytes).unwrap();

        let library = make_memory_library();
        let special_id = "pl #1/2 100%20 caffè";
        let import_json = serde_json::json!({
            "playlists": [{
                "id": special_id,
                "title": "Special ID",
                "tracks": []
            }]
        });
        stave_core::import_backup_from_reader(
            &library,
            std::io::Cursor::new(serde_json::to_vec(&import_json).unwrap()),
            &backup_media_dir,
            stave_core::BackupImportMode::Merge,
        )
        .unwrap();
        assert!(library
            .set_playlist_custom_cover(special_id, Some(&cover_path.to_string_lossy()))
            .unwrap());

        let (port, proxy, proxy_task) =
            start_loopback_proxy(Arc::clone(&library), dir.clone(), backup_media_dir)
                .await
                .unwrap();

        let url = proxy.playlist_cover_url_for(special_id);
        let segment = url.rsplit('/').next().unwrap();
        assert!(
            !segment.contains('#') && !segment.contains(' ') && !url.contains("/pl #1/2"),
            "playlist_id must be percent-encoded as a single URL segment: {url}"
        );

        let client = reqwest::Client::new();
        let resp = client.get(&url).send().await.unwrap();
        let status = resp.status();
        let body = resp.bytes().await.unwrap();
        assert_eq!(
            status,
            StatusCode::OK,
            "url was {url}, body was {:?}",
            String::from_utf8_lossy(&body)
        );
        assert_eq!(body.as_ref(), cover_bytes);

        let bad_url = format!(
            "http://127.0.0.1:{port}/s/{}/playlist-cover/%ZZ",
            proxy.session_token
        );
        let bad_resp = client.get(&bad_url).send().await.unwrap();
        assert_eq!(bad_resp.status(), StatusCode::BAD_REQUEST);

        proxy_task.abort();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn test_proxy_audio_routes_are_removed() {
        let dir = temp_test_dir("no_audio_routes");
        let library = make_memory_library();
        let (port, proxy, proxy_task) = start_loopback_proxy(library, dir.clone(), dir.clone())
            .await
            .unwrap();
        let client = reqwest::Client::new();
        for route in ["stream/abc", "local/local_1", "downloaded/t1"] {
            let resp = client
                .get(format!(
                    "http://127.0.0.1:{port}/s/{}/{route}",
                    proxy.session_token
                ))
                .send()
                .await
                .unwrap();
            assert_eq!(resp.status(), StatusCode::NOT_FOUND, "route={route}");
        }
        proxy_task.abort();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
