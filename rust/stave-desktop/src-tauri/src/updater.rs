use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use futures_util::StreamExt;
use reqwest::redirect::Policy;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use stave_core::stream::validate_public_https_host;
use stave_core::{redact_sensitive_data, PublicIpDnsResolver};
use tokio::io::AsyncWriteExt;

use crate::i18n::encode_i18n_msg;

pub const DEFAULT_GITHUB_RELEASES_URL: &str =
    "https://api.github.com/repos/lukeitsback/Stave/releases/latest";

const MAX_MANIFEST_BYTES: usize = 512 * 1024;
const MAX_INSTALLER_BYTES: u64 = 150 * 1024 * 1024;
const MAX_REDIRECT_HOPS: usize = 5;
const PROGRESS_EMIT_INTERVAL: Duration = Duration::from_millis(120);

const ALLOWED_DOWNLOAD_HOSTS: &[&str] = &[
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
];

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DesktopUpdateInfo {
    pub configured: bool,
    pub current_version: String,
    pub latest_version: Option<String>,
    pub update_available: bool,
    pub release_notes: Option<String>,
    pub download_url: Option<String>,
    pub published_at: Option<String>,
    pub error: Option<String>,
    #[serde(default)]
    pub asset_name: Option<String>,
    #[serde(default)]
    pub asset_size: Option<u64>,
    #[serde(default)]
    pub expected_sha256: Option<String>,
    #[serde(default)]
    pub release_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DesktopUpdateProgress {
    pub phase: String,
    pub downloaded_bytes: u64,
    pub total_bytes: Option<u64>,
    pub percent: Option<u8>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct UpdateManifest {
    version: String,
    #[serde(default)]
    notes: String,
    #[serde(default)]
    download_url: String,
    #[serde(default)]
    published_at: String,
    #[serde(default)]
    sha256: String,
    #[serde(default)]
    asset_name: String,
    #[serde(default)]
    asset_size: Option<u64>,
    #[serde(default)]
    release_url: String,
}

impl DesktopUpdateInfo {
    fn unconfigured(current_ver: String) -> Self {
        Self {
            configured: false,
            current_version: current_ver,
            latest_version: None,
            update_available: false,
            release_notes: None,
            download_url: None,
            published_at: None,
            error: None,
            asset_name: None,
            asset_size: None,
            expected_sha256: None,
            release_url: None,
        }
    }

    fn error_state(current_ver: String, error: String) -> Self {
        Self {
            configured: true,
            current_version: current_ver,
            latest_version: None,
            update_available: false,
            release_notes: None,
            download_url: None,
            published_at: None,
            error: Some(error),
            asset_name: None,
            asset_size: None,
            expected_sha256: None,
            release_url: None,
        }
    }
}

pub fn current_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

fn resolve_update_url_from_raw(raw: Option<&str>) -> Option<String> {
    match raw.map(str::trim).filter(|s| !s.is_empty()) {
        Some(v)
            if v.eq_ignore_ascii_case("off")
                || v.eq_ignore_ascii_case("disabled")
                || v.eq_ignore_ascii_case("none") =>
        {
            None
        }
        Some(v) => Some(v.to_string()),
        None => Some(DEFAULT_GITHUB_RELEASES_URL.to_string()),
    }
}

pub fn resolve_update_url() -> Option<String> {
    let env_val = std::env::var("STAVE_DESKTOP_UPDATE_URL")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or_else(|| {
            option_env!("STAVE_DESKTOP_UPDATE_URL")
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
        });
    resolve_update_url_from_raw(env_val.as_deref())
}

pub fn parse_semver(raw: &str) -> Option<(u64, u64, u64)> {
    let cleaned = raw.trim().trim_start_matches(['v', 'V']);
    let core = cleaned.split(['-', '+']).next()?;
    let mut parts = core.split('.');
    let major = parts.next()?.parse::<u64>().ok()?;
    let minor = parts.next().unwrap_or("0").parse::<u64>().ok()?;
    let patch = parts.next().unwrap_or("0").parse::<u64>().ok()?;
    Some((major, minor, patch))
}

pub fn is_newer_version(latest: &str, current: &str) -> bool {
    match (parse_semver(latest), parse_semver(current)) {
        (Some(l), Some(c)) => l > c,
        _ => false,
    }
}

fn normalize_sha256_hex(raw: &str) -> Option<String> {
    let trimmed = raw
        .trim()
        .trim_matches(|c: char| matches!(c, '`' | '"' | '\'' | ',' | ';' | '.' | '(' | ')'));
    let hex = trimmed
        .strip_prefix("sha256:")
        .or_else(|| trimmed.strip_prefix("SHA256:"))
        .unwrap_or(trimmed);
    if hex.len() == 64 && hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        Some(hex.to_ascii_lowercase())
    } else {
        None
    }
}

fn extract_sha256_from_release_body(body: &str) -> Option<String> {
    for line in body.lines() {
        let lower = line.to_ascii_lowercase();
        if !lower.contains("sha-256") && !lower.contains("sha256") {
            continue;
        }
        for token in line.split(|c: char| c.is_whitespace() || c == '|' || c == '=') {
            if let Some(hex) = normalize_sha256_hex(token) {
                return Some(hex);
            }
        }
    }
    None
}

pub fn is_allowed_download_url(raw: &str, extra_allowed_host: Option<&str>) -> Option<String> {
    let trimmed = raw.trim();
    validate_public_https_host(trimmed, false)?;
    let parsed = reqwest::Url::parse(trimmed).ok()?;
    if parsed.scheme() != "https" {
        return None;
    }
    let host = parsed.host_str()?.to_ascii_lowercase();
    let allowed_default = ALLOWED_DOWNLOAD_HOSTS
        .iter()
        .any(|allowed| host == *allowed);
    let allowed_extra = extra_allowed_host
        .map(str::trim)
        .filter(|h| !h.is_empty())
        .map(|h| host == h.to_ascii_lowercase())
        .unwrap_or(false);
    if allowed_default || allowed_extra {
        Some(parsed.to_string())
    } else {
        None
    }
}

pub fn sanitize_installer_filename(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.contains("..")
        || trimmed.len() > 160
    {
        return None;
    }
    if !trimmed
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
    {
        return None;
    }
    if !trimmed.to_ascii_lowercase().ends_with(".exe") {
        return None;
    }
    Some(trimmed.to_string())
}

fn select_windows_installer_asset<'a>(
    assets: &'a [serde_json::Value],
) -> Option<&'a serde_json::Value> {
    let mut fallback: Option<&serde_json::Value> = None;
    for asset in assets {
        let Some(name) = asset.get("name").and_then(|v| v.as_str()) else {
            continue;
        };
        let lower = name.to_ascii_lowercase();
        if lower.ends_with("_x64-setup.exe") {
            return Some(asset);
        }
        if fallback.is_none()
            && lower.ends_with(".exe")
            && lower.contains("x64")
            && lower.contains("setup")
        {
            fallback = Some(asset);
        }
    }
    fallback
}

fn evaluate_github_release_json(
    value: &serde_json::Value,
    current_ver: &str,
) -> Result<DesktopUpdateInfo, String> {
    let is_draft = value.get("draft").and_then(|v| v.as_bool()).unwrap_or(false);
    let is_prerelease = value
        .get("prerelease")
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    if is_draft || is_prerelease {
        return Ok(DesktopUpdateInfo {
            configured: true,
            current_version: current_ver.to_string(),
            latest_version: None,
            update_available: false,
            release_notes: None,
            download_url: None,
            published_at: None,
            error: None,
            asset_name: None,
            asset_size: None,
            expected_sha256: None,
            release_url: None,
        });
    }

    let raw_tag = value
        .get("tag_name")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .unwrap_or("");
    let version = raw_tag.trim_start_matches(['v', 'V']).trim().to_string();
    if parse_semver(&version).is_none() {
        return Err(encode_i18n_msg("rust.updater.invalidVersion", &[]));
    }

    let body_text = value
        .get("body")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty());

    let published_at = value
        .get("published_at")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string);

    let release_url = value
        .get("html_url")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .and_then(|u| {
            validate_public_https_host(u, false)?;
            Some(u.to_string())
        });

    let selected_asset = value
        .get("assets")
        .and_then(|v| v.as_array())
        .and_then(|arr| select_windows_installer_asset(arr));

    let (asset_name, asset_size, download_url, expected_sha256) = if let Some(asset) = selected_asset
    {
        let name = asset
            .get("name")
            .and_then(|v| v.as_str())
            .and_then(sanitize_installer_filename);
        let size = asset.get("size").and_then(|v| v.as_u64());
        let raw_dl = asset
            .get("browser_download_url")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let clean_dl = match raw_dl {
            Some(url) => Some(
                is_allowed_download_url(url, None)
                    .ok_or_else(|| encode_i18n_msg("rust.updater.insecureDownloadUrl", &[]))?,
            ),
            None => None,
        };
        let digest_sha = asset
            .get("digest")
            .and_then(|v| v.as_str())
            .and_then(normalize_sha256_hex)
            .or_else(|| body_text.and_then(extract_sha256_from_release_body));
        (name, size, clean_dl, digest_sha)
    } else {
        (None, None, None, None)
    };

    let available = is_newer_version(&version, current_ver);

    Ok(DesktopUpdateInfo {
        configured: true,
        current_version: current_ver.to_string(),
        latest_version: Some(version),
        update_available: available,
        release_notes: body_text.map(ToString::to_string),
        download_url,
        published_at,
        error: None,
        asset_name,
        asset_size,
        expected_sha256,
        release_url,
    })
}

pub fn evaluate_manifest_json(body: &str, current_ver: &str) -> Result<DesktopUpdateInfo, String> {
    let value: serde_json::Value = serde_json::from_str(body)
        .map_err(|_| encode_i18n_msg("rust.updater.invalidManifest", &[]))?;

    if value.get("tag_name").and_then(|v| v.as_str()).is_some() {
        return evaluate_github_release_json(&value, current_ver);
    }

    let manifest: UpdateManifest = serde_json::from_value(value)
        .map_err(|_| encode_i18n_msg("rust.updater.invalidManifest", &[]))?;
    if parse_semver(&manifest.version).is_none() {
        return Err(encode_i18n_msg("rust.updater.invalidVersion", &[]));
    }
    let clean_download = if manifest.download_url.trim().is_empty() {
        None
    } else {
        validate_public_https_host(manifest.download_url.trim(), false)
            .ok_or_else(|| encode_i18n_msg("rust.updater.insecureDownloadUrl", &[]))?;
        Some(manifest.download_url.trim().to_string())
    };
    let clean_release_url = if manifest.release_url.trim().is_empty() {
        None
    } else {
        validate_public_https_host(manifest.release_url.trim(), false)
            .map(|_| manifest.release_url.trim().to_string())
    };
    let expected_sha256 = if manifest.sha256.trim().is_empty() {
        None
    } else {
        normalize_sha256_hex(&manifest.sha256)
    };
    let asset_name = if manifest.asset_name.trim().is_empty() {
        clean_download
            .as_deref()
            .and_then(|u| reqwest::Url::parse(u).ok())
            .and_then(|u| u.path_segments()?.next_back().map(ToString::to_string))
            .and_then(|s| sanitize_installer_filename(&s))
    } else {
        sanitize_installer_filename(&manifest.asset_name)
    };
    let available = is_newer_version(&manifest.version, current_ver);
    Ok(DesktopUpdateInfo {
        configured: true,
        current_version: current_ver.to_string(),
        latest_version: Some(manifest.version.trim().to_string()),
        update_available: available,
        release_notes: if manifest.notes.trim().is_empty() {
            None
        } else {
            Some(manifest.notes.trim().to_string())
        },
        download_url: clean_download,
        published_at: if manifest.published_at.trim().is_empty() {
            None
        } else {
            Some(manifest.published_at.trim().to_string())
        },
        error: None,
        asset_name,
        asset_size: manifest.asset_size,
        expected_sha256,
        release_url: clean_release_url,
    })
}

pub async fn check_for_updates(override_url: Option<&str>) -> DesktopUpdateInfo {
    let cur = current_version().to_string();
    let url = override_url
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .or_else(resolve_update_url);

    let Some(endpoint) = url else {
        return DesktopUpdateInfo::unconfigured(cur);
    };

    if validate_public_https_host(&endpoint, false).is_none() {
        return DesktopUpdateInfo::error_state(
            cur,
            encode_i18n_msg("rust.updater.invalidEndpoint", &[]),
        );
    }

    let client = match reqwest::Client::builder()
        .dns_resolver(Arc::new(PublicIpDnsResolver::new(false)))
        .redirect(Policy::none())
        .connect_timeout(Duration::from_secs(10))
        .timeout(Duration::from_secs(15))
        .build()
    {
        Ok(c) => c,
        Err(e) => {
            return DesktopUpdateInfo::error_state(cur, redact_sensitive_data(&e.to_string()));
        }
    };

    let resp = match client
        .get(&endpoint)
        .header(reqwest::header::USER_AGENT, format!("Stave-Desktop/{cur}"))
        .header(reqwest::header::ACCEPT, "application/vnd.github+json")
        .send()
        .await
    {
        Ok(r) => r,
        Err(e) => {
            return DesktopUpdateInfo::error_state(cur, redact_sensitive_data(&e.to_string()));
        }
    };

    if !resp.status().is_success() {
        let status = resp.status().as_u16();
        return DesktopUpdateInfo::error_state(
            cur,
            encode_i18n_msg(
                "rust.updater.httpError",
                &[("status", status.to_string())],
            ),
        );
    }

    let body = match resp.text().await {
        Ok(b) if b.len() <= MAX_MANIFEST_BYTES => b,
        _ => {
            return DesktopUpdateInfo::error_state(
                cur,
                encode_i18n_msg("rust.updater.manifestTooLarge", &[]),
            );
        }
    };

    match evaluate_manifest_json(&body, &cur) {
        Ok(info) => info,
        Err(msg) => DesktopUpdateInfo::error_state(cur, msg),
    }
}

pub fn cleanup_partial_updates(data_dir: &Path) {
    let updates_dir = data_dir.join("updates");
    let Ok(entries) = std::fs::read_dir(&updates_dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.extension().and_then(|e| e.to_str()) == Some("part") {
            let _ = std::fs::remove_file(&path);
        }
    }
}

fn hex_encode_lower(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        use std::fmt::Write;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

fn compute_percent(downloaded: u64, total: Option<u64>) -> Option<u8> {
    let t = total.filter(|&v| v > 0)?;
    let pct = ((downloaded as u128 * 100) / (t as u128)).min(100);
    Some(pct as u8)
}

async fn stream_verify_and_commit<S, B, E, F>(
    mut stream: S,
    total_bytes: Option<u64>,
    sanitized_filename: &str,
    expected_sha256: &str,
    updates_dir: &Path,
    mut on_progress: F,
) -> Result<PathBuf, String>
where
    S: futures_util::Stream<Item = Result<B, E>> + Unpin,
    B: AsRef<[u8]>,
    E: std::fmt::Display,
    F: FnMut(DesktopUpdateProgress),
{
    let expected = normalize_sha256_hex(expected_sha256)
        .ok_or_else(|| encode_i18n_msg("rust.updater.missingChecksum", &[]))?;

    if let Some(total) = total_bytes {
        if total > MAX_INSTALLER_BYTES {
            return Err(encode_i18n_msg("rust.updater.fileTooLarge", &[]));
        }
    }

    tokio::fs::create_dir_all(updates_dir)
        .await
        .map_err(|e| redact_sensitive_data(&e.to_string()))?;

    let part_path = updates_dir.join(format!("{sanitized_filename}.part"));
    let final_path = updates_dir.join(sanitized_filename);

    let _ = tokio::fs::remove_file(&part_path).await;
    let mut file = tokio::fs::File::create(&part_path)
        .await
        .map_err(|e| redact_sensitive_data(&e.to_string()))?;

    let mut hasher = Sha256::new();
    let mut downloaded: u64 = 0;
    let mut last_emit = Instant::now() - PROGRESS_EMIT_INTERVAL;
    let mut last_pct: Option<u8> = None;

    let stream_res: Result<(), String> = async {
        while let Some(chunk_res) = stream.next().await {
            let chunk = chunk_res.map_err(|e| redact_sensitive_data(&e.to_string()))?;
            let bytes = chunk.as_ref();
            downloaded = downloaded
                .checked_add(bytes.len() as u64)
                .ok_or_else(|| encode_i18n_msg("rust.updater.fileTooLarge", &[]))?;
            if downloaded > MAX_INSTALLER_BYTES {
                return Err(encode_i18n_msg("rust.updater.fileTooLarge", &[]));
            }
            file.write_all(bytes)
                .await
                .map_err(|e| redact_sensitive_data(&e.to_string()))?;
            hasher.update(bytes);

            let pct = compute_percent(downloaded, total_bytes);
            if last_emit.elapsed() >= PROGRESS_EMIT_INTERVAL || pct != last_pct {
                on_progress(DesktopUpdateProgress {
                    phase: "downloading".to_string(),
                    downloaded_bytes: downloaded,
                    total_bytes,
                    percent: pct,
                });
                last_emit = Instant::now();
                last_pct = pct;
            }
        }
        file.flush()
            .await
            .map_err(|e| redact_sensitive_data(&e.to_string()))?;
        Ok(())
    }
    .await;

    drop(file);

    if let Err(err) = stream_res {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(err);
    }

    on_progress(DesktopUpdateProgress {
        phase: "verifying".to_string(),
        downloaded_bytes: downloaded,
        total_bytes: total_bytes.or(Some(downloaded)),
        percent: Some(100),
    });

    let actual_hex = hex_encode_lower(&hasher.finalize());
    if actual_hex != expected {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(encode_i18n_msg("rust.updater.sha256Mismatch", &[]));
    }

    if final_path.exists() {
        let _ = tokio::fs::remove_file(&final_path).await;
    }
    tokio::fs::rename(&part_path, &final_path)
        .await
        .map_err(|e| {
            let _ = std::fs::remove_file(&part_path);
            redact_sensitive_data(&e.to_string())
        })?;

    Ok(final_path)
}

pub async fn download_and_verify_installer<F>(
    download_url: &str,
    asset_name: &str,
    expected_sha256: &str,
    extra_allowed_host: Option<&str>,
    updates_dir: &Path,
    on_progress: F,
) -> Result<PathBuf, String>
where
    F: FnMut(DesktopUpdateProgress),
{
    let _ = normalize_sha256_hex(expected_sha256)
        .ok_or_else(|| encode_i18n_msg("rust.updater.missingChecksum", &[]))?;
    let sanitized_name = sanitize_installer_filename(asset_name)
        .ok_or_else(|| encode_i18n_msg("rust.updater.invalidManifest", &[]))?;

    let client = reqwest::Client::builder()
        .dns_resolver(Arc::new(PublicIpDnsResolver::new(false)))
        .redirect(Policy::none())
        .connect_timeout(Duration::from_secs(15))
        .timeout(Duration::from_secs(300))
        .build()
        .map_err(|e| redact_sensitive_data(&e.to_string()))?;

    let mut current_url = download_url.trim().to_string();
    let user_agent = format!("Stave-Desktop/{}", current_version());

    let mut response = None;
    for hop in 0..=MAX_REDIRECT_HOPS {
        let validated = is_allowed_download_url(&current_url, extra_allowed_host)
            .ok_or_else(|| encode_i18n_msg("rust.updater.hostNotAllowed", &[]))?;
        let resp = client
            .get(&validated)
            .header(reqwest::header::USER_AGENT, &user_agent)
            .send()
            .await
            .map_err(|e| redact_sensitive_data(&e.to_string()))?;

        if resp.status().is_redirection() {
            if hop == MAX_REDIRECT_HOPS {
                return Err(encode_i18n_msg("rust.updater.tooManyRedirects", &[]));
            }
            let location = resp
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|h| h.to_str().ok())
                .ok_or_else(|| encode_i18n_msg("rust.updater.hostNotAllowed", &[]))?;
            let base = reqwest::Url::parse(&validated)
                .map_err(|_| encode_i18n_msg("rust.updater.hostNotAllowed", &[]))?;
            let next_url = base
                .join(location.trim())
                .map_err(|_| encode_i18n_msg("rust.updater.hostNotAllowed", &[]))?;
            current_url = next_url.to_string();
            continue;
        }

        response = Some(resp);
        break;
    }

    let resp = response.ok_or_else(|| encode_i18n_msg("rust.updater.tooManyRedirects", &[]))?;
    if !resp.status().is_success() {
        return Err(encode_i18n_msg(
            "rust.updater.httpError",
            &[("status", resp.status().as_u16().to_string())],
        ));
    }

    let total_bytes = resp.content_length();
    stream_verify_and_commit(
        resp.bytes_stream(),
        total_bytes,
        &sanitized_name,
        expected_sha256,
        updates_dir,
        on_progress,
    )
    .await
}

#[cfg(test)]
mod tests {
    use super::*;

    const SAMPLE_SHA256: &str = "5e4a5363b2502e29280a3a591042ff5ce3c2a06b498d7a57986a03168e77362f";

    #[test]
    fn semver_compare_handles_prefixes_and_prerelease() {
        assert!(is_newer_version("v1.2.0", "1.1.9"));
        assert!(is_newer_version("0.2.0", "0.1.0"));
        assert!(!is_newer_version("0.1.0", "0.1.0"));
        assert!(!is_newer_version("0.0.9", "0.1.0"));
        assert!(!is_newer_version("not-a-version", "0.1.0"));
    }

    #[test]
    fn resolve_update_url_defaults_to_github_and_respects_off() {
        assert_eq!(
            resolve_update_url_from_raw(None).as_deref(),
            Some(DEFAULT_GITHUB_RELEASES_URL)
        );
        assert_eq!(
            resolve_update_url_from_raw(Some("   ")).as_deref(),
            Some(DEFAULT_GITHUB_RELEASES_URL)
        );
        assert_eq!(resolve_update_url_from_raw(Some("off")), None);
        assert_eq!(resolve_update_url_from_raw(Some("DISABLED")), None);
        assert_eq!(resolve_update_url_from_raw(Some("none")), None);
        assert_eq!(
            resolve_update_url_from_raw(Some("https://example.com/update.json")).as_deref(),
            Some("https://example.com/update.json")
        );
    }

    #[test]
    fn github_release_json_parses_asset_and_sha256_digest() {
        let body = format!(
            r#"{{
              "tag_name": "v0.2.1",
              "name": "Stave Desktop 0.2.1",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-12-30T01:00:00Z",
              "html_url": "https://github.com/lukeitsback/Stave/releases/tag/v0.2.1",
              "body": "Bugfixes and in-app updater.",
              "assets": [
                {{
                  "name": "notes.txt",
                  "size": 120,
                  "browser_download_url": "https://github.com/lukeitsback/Stave/releases/download/v0.2.1/notes.txt"
                }},
                {{
                  "name": "Stave_0.2.1_x64-setup.exe",
                  "size": 5137670,
                  "digest": "sha256:{SAMPLE_SHA256}",
                  "browser_download_url": "https://github.com/lukeitsback/Stave/releases/download/v0.2.1/Stave_0.2.1_x64-setup.exe"
                }}
              ]
            }}"#
        );

        let info = evaluate_manifest_json(&body, "0.2.0").unwrap();
        assert!(info.configured);
        assert!(info.update_available);
        assert_eq!(info.latest_version.as_deref(), Some("0.2.1"));
        assert_eq!(
            info.asset_name.as_deref(),
            Some("Stave_0.2.1_x64-setup.exe")
        );
        assert_eq!(info.asset_size, Some(5137670));
        assert_eq!(info.expected_sha256.as_deref(), Some(SAMPLE_SHA256));
        assert_eq!(
            info.download_url.as_deref(),
            Some("https://github.com/lukeitsback/Stave/releases/download/v0.2.1/Stave_0.2.1_x64-setup.exe")
        );
    }

    #[test]
    fn github_release_json_falls_back_to_body_sha256() {
        let upper = SAMPLE_SHA256.to_ascii_uppercase();
        let body = format!(
            r#"{{
              "tag_name": "v0.3.0",
              "draft": false,
              "prerelease": false,
              "body": "Checksums:\n- **SHA-256**: `{upper}`\n",
              "assets": [
                {{
                  "name": "Stave_0.3.0_x64-setup.exe",
                  "size": 5137670,
                  "browser_download_url": "https://github.com/lukeitsback/Stave/releases/download/v0.3.0/Stave_0.3.0_x64-setup.exe"
                }}
              ]
            }}"#
        );
        let info = evaluate_manifest_json(&body, "0.2.0").unwrap();
        assert_eq!(info.expected_sha256.as_deref(), Some(SAMPLE_SHA256));
    }

    #[test]
    fn download_host_whitelist_rejects_untrusted_and_private_hosts() {
        assert!(is_allowed_download_url(
            "https://github.com/lukeitsback/Stave/releases/download/v0.2.0/Stave_0.2.0_x64-setup.exe",
            None
        )
        .is_some());
        assert!(is_allowed_download_url(
            "https://objects.githubusercontent.com/github-production-release-asset/123",
            None
        )
        .is_some());
        assert!(is_allowed_download_url(
            "https://release-assets.githubusercontent.com/abc",
            None
        )
        .is_some());
        assert!(is_allowed_download_url(
            "https://evil.example/Stave_0.2.0_x64-setup.exe",
            None
        )
        .is_none());
        assert!(is_allowed_download_url(
            "http://github.com/lukeitsback/Stave/releases/download/v0.2.0/a.exe",
            None
        )
        .is_none());
        assert!(is_allowed_download_url("https://127.0.0.1/a.exe", None).is_none());
        assert!(is_allowed_download_url(
            "https://updates.example.com/a.exe",
            Some("updates.example.com")
        )
        .is_some());
    }

    #[test]
    fn sanitize_installer_filename_rejects_traversal_and_non_exe() {
        assert_eq!(
            sanitize_installer_filename("Stave_0.2.0_x64-setup.exe").as_deref(),
            Some("Stave_0.2.0_x64-setup.exe")
        );
        assert!(sanitize_installer_filename("../evil.exe").is_none());
        assert!(sanitize_installer_filename("sub/Stave.exe").is_none());
        assert!(sanitize_installer_filename("sub\\Stave.exe").is_none());
        assert!(sanitize_installer_filename("Stave_0.2.0.msi").is_none());
        assert!(sanitize_installer_filename("Stave 0.2.0.exe").is_none());
        assert!(sanitize_installer_filename("").is_none());
    }

    #[test]
    fn evaluate_manifest_validates_https_download_url() {
        let ok = r#"{"version":"0.2.0","notes":"Bugfix","downloadUrl":"https://github.com/stave/releases/stave.exe","publishedAt":"2026-12-27"}"#;
        let info = evaluate_manifest_json(ok, "0.1.0").unwrap();
        assert!(info.configured);
        assert!(info.update_available);
        assert_eq!(info.latest_version.as_deref(), Some("0.2.0"));

        let bad_http = r#"{"version":"0.2.0","downloadUrl":"http://evil.example/a.exe"}"#;
        assert!(evaluate_manifest_json(bad_http, "0.1.0").is_err());

        let bad_ssrf = r#"{"version":"0.2.0","downloadUrl":"https://127.0.0.1/a.exe"}"#;
        assert!(evaluate_manifest_json(bad_ssrf, "0.1.0").is_err());
    }

    #[tokio::test]
    async fn stream_verify_accepts_matching_sha256_and_deletes_part_on_mismatch() {
        let tmp_dir = std::env::temp_dir().join(format!(
            "stave_updater_test_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let payload = b"stave-installer-test-bytes".to_vec();
        let expected_hex = hex_encode_lower(&Sha256::digest(&payload));

        // Passing checksum
        let mut phases = Vec::new();
        let ok_stream = futures_util::stream::iter(vec![
            Ok::<Vec<u8>, std::io::Error>(payload[..10].to_vec()),
            Ok::<Vec<u8>, std::io::Error>(payload[10..].to_vec()),
        ]);
        let final_path = stream_verify_and_commit(
            ok_stream,
            Some(payload.len() as u64),
            "Stave_test_x64-setup.exe",
            &expected_hex,
            &tmp_dir,
            |p| phases.push(p.phase),
        )
        .await
        .expect("matching checksum should succeed");
        assert!(final_path.exists());
        assert_eq!(std::fs::read(&final_path).unwrap(), payload);
        assert!(phases.contains(&"downloading".to_string()));
        assert!(phases.contains(&"verifying".to_string()));
        assert!(!tmp_dir.join("Stave_test_x64-setup.exe.part").exists());

        // Mismatch checksum must fail and remove .part
        let bad_stream = futures_util::stream::iter(vec![Ok::<Vec<u8>, std::io::Error>(
            b"corrupted-payload".to_vec(),
        )]);
        let err = stream_verify_and_commit(
            bad_stream,
            Some(17),
            "Stave_bad_x64-setup.exe",
            &expected_hex,
            &tmp_dir,
            |_| {},
        )
        .await
        .expect_err("mismatching checksum must fail");
        assert!(err.contains("rust.updater.sha256Mismatch"));
        assert!(!tmp_dir.join("Stave_bad_x64-setup.exe.part").exists());
        assert!(!tmp_dir.join("Stave_bad_x64-setup.exe").exists());

        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    #[tokio::test]
    #[ignore = "live network check against GitHub Releases API"]
    async fn live_github_latest_release_parses_cleanly() {
        let info = check_for_updates(Some(DEFAULT_GITHUB_RELEASES_URL)).await;
        println!("LIVE_UPDATE_INFO={info:#?}");
        assert!(info.configured);
        assert!(info.error.is_none(), "unexpected error: {:?}", info.error);
        assert!(info.latest_version.is_some());
        assert!(info.asset_name.is_some());
        assert!(info.download_url.is_some());
        assert!(info.expected_sha256.is_some());
    }
}
