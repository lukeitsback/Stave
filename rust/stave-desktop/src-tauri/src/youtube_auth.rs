use serde::{Deserialize, Serialize};
use stave_core::{redact_sensitive_data, StreamResolver, YouTubeAuthCredentials};

use crate::i18n::encode_i18n_msg;

const KEYRING_SERVICE: &str = "com.stavemusic.desktop";
const KEYRING_USER: &str = "youtube_auth_v1";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DesktopYouTubeAuthStatus {
    pub is_authenticated: bool,
    pub auth_expired: bool,
    pub auth_user: String,
    pub storage_backend: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct StoredCreds {
    cookie: String,
    sapisid: String,
    authuser: String,
}

impl Drop for StoredCreds {
    fn drop(&mut self) {
        self.cookie.clear();
        self.sapisid.clear();
    }
}

pub fn extract_sapisid(cookie: &str) -> Option<String> {
    for part in cookie.split(';') {
        let trimmed = part.trim();
        if let Some((name, val)) = trimmed.split_once('=') {
            let key = name.trim();
            if key == "SAPISID" || key == "__Secure-3PAPISID" || key == "__Secure-1PAPISID" {
                let clean = val.trim();
                if !clean.is_empty() {
                    return Some(clean.to_string());
                }
            }
        }
    }
    None
}

pub fn validate_credentials(
    raw_cookie: &str,
    raw_sapisid: Option<&str>,
    raw_authuser: Option<&str>,
) -> Result<YouTubeAuthCredentials, String> {
    let cookie = raw_cookie.trim().to_string();
    if cookie.is_empty() {
        return Err(encode_i18n_msg("rust.youtube.cookieRequired", &[]));
    }
    if cookie.contains(['\r', '\n']) {
        return Err(encode_i18n_msg("rust.youtube.cookieInvalidChars", &[]));
    }
    let sapisid = raw_sapisid
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .or_else(|| extract_sapisid(&cookie))
        .ok_or_else(|| encode_i18n_msg("rust.youtube.sapisidMissing", &[]))?;
    let authuser = raw_authuser
        .map(str::trim)
        .filter(|s| !s.is_empty() && s.chars().all(|c| c.is_ascii_digit()))
        .unwrap_or("0")
        .to_string();

    Ok(YouTubeAuthCredentials {
        cookie,
        sapisid,
        authuser,
    })
}

fn open_entry() -> Result<keyring::Entry, String> {
    keyring::Entry::new(KEYRING_SERVICE, KEYRING_USER).map_err(|e| {
        encode_i18n_msg(
            "rust.youtube.keyringUnavailable",
            &[("error", redact_sensitive_data(&e.to_string()))],
        )
    })
}

pub fn save_to_keyring(creds: &YouTubeAuthCredentials) -> Result<(), String> {
    let entry = open_entry()?;
    let payload = serde_json::to_string(&StoredCreds {
        cookie: creds.cookie.clone(),
        sapisid: creds.sapisid.clone(),
        authuser: creds.authuser.clone(),
    })
    .map_err(|_| encode_i18n_msg("rust.youtube.serializeError", &[]))?;
    entry.set_password(&payload).map_err(|e| {
        encode_i18n_msg(
            "rust.youtube.saveFailed",
            &[("error", redact_sensitive_data(&e.to_string()))],
        )
    })
}

pub fn load_from_keyring() -> Result<Option<YouTubeAuthCredentials>, String> {
    let entry = open_entry()?;
    let raw = match entry.get_password() {
        Ok(pw) => pw,
        Err(keyring::Error::NoEntry) => return Ok(None),
        Err(e) => {
            return Err(encode_i18n_msg(
                "rust.youtube.readFailed",
                &[("error", redact_sensitive_data(&e.to_string()))],
            ));
        }
    };
    let parsed: StoredCreds = serde_json::from_str(&raw)
        .map_err(|_| encode_i18n_msg("rust.youtube.corruptedCredentials", &[]))?;
    Ok(Some(YouTubeAuthCredentials {
        cookie: parsed.cookie.clone(),
        sapisid: parsed.sapisid.clone(),
        authuser: parsed.authuser.clone(),
    }))
}

pub fn clear_from_keyring() -> Result<(), String> {
    let entry = open_entry()?;
    match entry.delete_credential() {
        Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
        Err(e) => Err(encode_i18n_msg(
            "rust.youtube.clearFailed",
            &[("error", redact_sensitive_data(&e.to_string()))],
        )),
    }
}

pub fn hydrate_resolver_from_keyring(resolver: &StreamResolver) -> Result<bool, String> {
    if let Some(creds) = load_from_keyring()? {
        resolver
            .set_youtube_auth(creds)
            .map_err(|e| redact_sensitive_data(&e.to_string()))?;
        return Ok(true);
    }
    Ok(false)
}

pub fn status_from_resolver(
    resolver: &StreamResolver,
    auth_user: String,
) -> DesktopYouTubeAuthStatus {
    let st = resolver.youtube_auth_status();
    DesktopYouTubeAuthStatus {
        is_authenticated: st.is_authenticated,
        auth_expired: st.auth_expired,
        auth_user,
        storage_backend: "OS Keyring (Credential Manager)".to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extract_and_validate_credentials_without_leaking() {
        let cookie = "SID=abc; SAPISID=dummy_val_123; HSID=xyz";
        let creds = validate_credentials(cookie, None, Some("1")).expect("valid");
        assert_eq!(creds.sapisid, "dummy_val_123");
        assert_eq!(creds.authuser, "1");
        let dbg = format!("{creds:?}");
        assert!(!dbg.contains("dummy_val_123"));
        assert!(dbg.contains("[REDACTED]"));

        assert!(validate_credentials("", None, None).is_err());
        assert!(validate_credentials("SID=abc\r\nEvil: 1", Some("x"), None).is_err());
        assert!(validate_credentials("SID=abc", None, None).is_err());
    }
}
