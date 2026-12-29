use std::sync::Arc;
use std::time::Duration;

use reqwest::redirect::Policy;
use serde::{Deserialize, Serialize};
use stave_core::stream::validate_public_https_host;
use stave_core::{redact_sensitive_data, PublicIpDnsResolver};

use crate::i18n::encode_i18n_msg;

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
}

pub fn current_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

pub fn resolve_update_url() -> Option<String> {
    std::env::var("STAVE_DESKTOP_UPDATE_URL")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or_else(|| {
            option_env!("STAVE_DESKTOP_UPDATE_URL")
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
        })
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

pub fn evaluate_manifest_json(body: &str, current_ver: &str) -> Result<DesktopUpdateInfo, String> {
    let manifest: UpdateManifest = serde_json::from_str(body)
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
        return DesktopUpdateInfo {
            configured: false,
            current_version: cur,
            latest_version: None,
            update_available: false,
            release_notes: None,
            download_url: None,
            published_at: None,
            error: None,
        };
    };

    if validate_public_https_host(&endpoint, false).is_none() {
        return DesktopUpdateInfo {
            configured: true,
            current_version: cur,
            latest_version: None,
            update_available: false,
            release_notes: None,
            download_url: None,
            published_at: None,
            error: Some(encode_i18n_msg("rust.updater.invalidEndpoint", &[])),
        };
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
            return DesktopUpdateInfo {
                configured: true,
                current_version: cur,
                latest_version: None,
                update_available: false,
                release_notes: None,
                download_url: None,
                published_at: None,
                error: Some(redact_sensitive_data(&e.to_string())),
            };
        }
    };

    let resp = match client.get(&endpoint).send().await {
        Ok(r) => r,
        Err(e) => {
            return DesktopUpdateInfo {
                configured: true,
                current_version: cur,
                latest_version: None,
                update_available: false,
                release_notes: None,
                download_url: None,
                published_at: None,
                error: Some(redact_sensitive_data(&e.to_string())),
            };
        }
    };

    if !resp.status().is_success() {
        let status = resp.status().as_u16();
        return DesktopUpdateInfo {
            configured: true,
            current_version: cur,
            latest_version: None,
            update_available: false,
            release_notes: None,
            download_url: None,
            published_at: None,
            error: Some(encode_i18n_msg(
                "rust.updater.httpError",
                &[("status", status.to_string())],
            )),
        };
    }

    let body = match resp.text().await {
        Ok(b) if b.len() <= 256 * 1024 => b,
        _ => {
            return DesktopUpdateInfo {
                configured: true,
                current_version: cur,
                latest_version: None,
                update_available: false,
                release_notes: None,
                download_url: None,
                published_at: None,
                error: Some(encode_i18n_msg("rust.updater.manifestTooLarge", &[])),
            };
        }
    };

    match evaluate_manifest_json(&body, &cur) {
        Ok(info) => info,
        Err(msg) => DesktopUpdateInfo {
            configured: true,
            current_version: cur,
            latest_version: None,
            update_available: false,
            release_notes: None,
            download_url: None,
            published_at: None,
            error: Some(msg),
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn semver_compare_handles_prefixes_and_prerelease() {
        assert!(is_newer_version("v1.2.0", "1.1.9"));
        assert!(is_newer_version("0.2.0", "0.1.0"));
        assert!(!is_newer_version("0.1.0", "0.1.0"));
        assert!(!is_newer_version("0.0.9", "0.1.0"));
        assert!(!is_newer_version("not-a-version", "0.1.0"));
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
    async fn unconfigured_update_check_returns_clean_status() {
        let info = check_for_updates(None).await;
        // When STAVE_DESKTOP_UPDATE_URL is not set, configured must be false with no error
        if resolve_update_url().is_none() {
            assert!(!info.configured);
            assert!(info.error.is_none());
            assert!(!info.update_available);
        }
    }
}
