use std::sync::RwLock;

use serde::{Deserialize, Serialize};

pub const I18N_MSG_PREFIX: &str = "stave_i18n:";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct NativeLocaleStrings {
    pub tray_paused: String,
    pub tray_reopening: String,
    pub tray_play_pause: String,
    pub tray_play: String,
    pub tray_pause: String,
    pub tray_prev: String,
    pub tray_next: String,
    pub tray_show: String,
    pub tray_quit: String,
    pub tray_stopped_title: String,
    pub dialog_choose_cover: String,
    pub dialog_images_filter: String,
    pub dialog_export_m3u: String,
    pub dialog_m3u_filter: String,
    pub dialog_playlist_filter: String,
    pub imported_playlist_title: String,
    pub discord_playing_fallback: String,
}

impl NativeLocaleStrings {
    pub fn italian() -> Self {
        Self {
            tray_paused: "Stave — In pausa".to_string(),
            tray_reopening: "Stave — Riapertura...".to_string(),
            tray_play_pause: "Riproduci / Pausa".to_string(),
            tray_play: "Riproduci".to_string(),
            tray_pause: "Pausa".to_string(),
            tray_prev: "Brano precedente".to_string(),
            tray_next: "Brano successivo".to_string(),
            tray_show: "Mostra Stave".to_string(),
            tray_quit: "Esci".to_string(),
            tray_stopped_title: "Riproduzione interrotta".to_string(),
            dialog_choose_cover: "Scegli copertina playlist".to_string(),
            dialog_images_filter: "Immagini".to_string(),
            dialog_export_m3u: "Esporta playlist M3U8".to_string(),
            dialog_m3u_filter: "Playlist M3U8".to_string(),
            dialog_playlist_filter: "Playlist".to_string(),
            imported_playlist_title: "Playlist importata".to_string(),
            discord_playing_fallback: "In riproduzione".to_string(),
        }
    }

    pub fn english() -> Self {
        Self {
            tray_paused: "Stave — Paused".to_string(),
            tray_reopening: "Stave — Reopening...".to_string(),
            tray_play_pause: "Play / Pause".to_string(),
            tray_play: "Play".to_string(),
            tray_pause: "Pause".to_string(),
            tray_prev: "Previous track".to_string(),
            tray_next: "Next track".to_string(),
            tray_show: "Show Stave".to_string(),
            tray_quit: "Quit".to_string(),
            tray_stopped_title: "Playback stopped".to_string(),
            dialog_choose_cover: "Choose playlist cover".to_string(),
            dialog_images_filter: "Images".to_string(),
            dialog_export_m3u: "Export M3U8 playlist".to_string(),
            dialog_m3u_filter: "M3U8 Playlist".to_string(),
            dialog_playlist_filter: "Playlists".to_string(),
            imported_playlist_title: "Imported playlist".to_string(),
            discord_playing_fallback: "Playing".to_string(),
        }
    }
}

pub fn default_strings_for_locale(locale: &str) -> NativeLocaleStrings {
    if is_italian_tag(locale) {
        NativeLocaleStrings::italian()
    } else {
        NativeLocaleStrings::english()
    }
}

pub fn is_italian_tag(raw: &str) -> bool {
    let tag = raw.trim().to_ascii_lowercase();
    tag == "it" || tag.starts_with("it-") || tag.starts_with("it_")
}

#[cfg(windows)]
pub fn detect_os_locale_is_italian() -> bool {
    use windows::Win32::Globalization::GetUserDefaultLocaleName;
    let mut buf = [0u16; 85];
    // SAFETY: `buf` is a valid mutable UTF-16 buffer of length LOCALE_NAME_MAX_LENGTH (85).
    let len = unsafe { GetUserDefaultLocaleName(&mut buf) };
    if len <= 1 {
        return false;
    }
    let slice_len = (len as usize).saturating_sub(1).min(buf.len());
    let name = String::from_utf16_lossy(&buf[..slice_len]);
    is_italian_tag(&name)
}

#[cfg(not(windows))]
pub fn detect_os_locale_is_italian() -> bool {
    for var in ["LC_ALL", "LC_MESSAGES", "LANG"] {
        if let Ok(val) = std::env::var(var) {
            if !val.trim().is_empty() {
                return is_italian_tag(&val);
            }
        }
    }
    false
}

pub fn resolve_native_locale(pref: &str) -> &'static str {
    match pref.trim().to_ascii_lowercase().as_str() {
        "it" => "it",
        "en" => "en",
        _ => {
            if detect_os_locale_is_italian() {
                "it"
            } else {
                "en"
            }
        }
    }
}

pub struct NativeLocaleState {
    locale: RwLock<String>,
    strings: RwLock<NativeLocaleStrings>,
}

impl NativeLocaleState {
    pub fn new(locale: &str) -> Self {
        let normalized = if is_italian_tag(locale) { "it" } else { "en" };
        Self {
            locale: RwLock::new(normalized.to_string()),
            strings: RwLock::new(default_strings_for_locale(normalized)),
        }
    }

    pub fn get(&self) -> NativeLocaleStrings {
        self.strings
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    pub fn locale(&self) -> String {
        self.locale
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    pub fn update(&self, locale: &str, strings: NativeLocaleStrings) {
        let normalized = if is_italian_tag(locale) { "it" } else { "en" };
        *self.locale.write().unwrap_or_else(|e| e.into_inner()) = normalized.to_string();
        *self.strings.write().unwrap_or_else(|e| e.into_inner()) = strings;
    }
}

fn escape_param_value(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        match ch {
            '%' => out.push_str("%25"),
            '|' => out.push_str("%7C"),
            '=' => out.push_str("%3D"),
            '\r' => out.push_str("%0D"),
            '\n' => out.push_str("%0A"),
            _ => out.push(ch),
        }
    }
    out
}

pub fn encode_i18n_msg(key: &str, params: &[(&str, String)]) -> String {
    if params.is_empty() {
        return format!("{I18N_MSG_PREFIX}{key}");
    }
    let mut out = format!("{I18N_MSG_PREFIX}{key}");
    for (k, v) in params {
        out.push('|');
        out.push_str(k);
        out.push('=');
        out.push_str(&escape_param_value(v));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolves_native_locale_explicit_and_tags() {
        assert_eq!(resolve_native_locale("it"), "it");
        assert_eq!(resolve_native_locale("en"), "en");
        assert!(is_italian_tag("it-IT"));
        assert!(is_italian_tag("it_CH"));
        assert!(is_italian_tag("IT"));
        assert!(!is_italian_tag("en-US"));
        assert!(!is_italian_tag("fr-FR"));
        assert!(!is_italian_tag(""));
    }

    #[test]
    fn native_locale_state_defaults_and_updates() {
        let state = NativeLocaleState::new("en");
        assert_eq!(state.locale(), "en");
        assert_eq!(state.get().tray_paused, "Stave — Paused");
        assert_eq!(state.get().tray_quit, "Quit");
        assert_eq!(state.get().discord_playing_fallback, "Playing");

        let it = NativeLocaleStrings::italian();
        state.update("it", it.clone());
        assert_eq!(state.locale(), "it");
        assert_eq!(state.get(), it);
    }

    #[test]
    fn encode_i18n_msg_escapes_delimiters() {
        assert_eq!(
            encode_i18n_msg("rust.playback.queueCleared", &[]),
            "stave_i18n:rust.playback.queueCleared"
        );
        assert_eq!(
            encode_i18n_msg("rust.updater.httpError", &[("status", "503".to_string())]),
            "stave_i18n:rust.updater.httpError|status=503"
        );
        assert_eq!(
            encode_i18n_msg(
                "rust.youtube.saveFailed",
                &[("error", "a=b|c%d\ne".to_string())]
            ),
            "stave_i18n:rust.youtube.saveFailed|error=a%3Db%7Cc%25d%0Ae"
        );
    }
}
