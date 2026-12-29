use std::path::Path;

use serde::{Deserialize, Serialize};

pub const GPU_COMPOSITING_FILE: &str = "gpu_compositing.json";
pub const DISABLE_GPU_COMPOSITING_ARG: &str = "--disable-gpu-compositing";
pub const ENV_OVERRIDE_KEY: &str = "STAVE_DISABLE_GPU_COMPOSITING";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct GpuCompositingPref {
    pub disable_gpu_compositing: bool,
}

impl Default for GpuCompositingPref {
    fn default() -> Self {
        Self {
            disable_gpu_compositing: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct GpuCompositingSettingStatus {
    pub disable_gpu_compositing: bool,
    pub active_this_session: bool,
    pub restart_required: bool,
}

fn pref_path(data_dir: &Path) -> std::path::PathBuf {
    data_dir.join(GPU_COMPOSITING_FILE)
}

pub fn load_pref(data_dir: &Path) -> bool {
    let path = pref_path(data_dir);
    let Ok(raw) = std::fs::read_to_string(path) else {
        return GpuCompositingPref::default().disable_gpu_compositing;
    };
    serde_json::from_str::<GpuCompositingPref>(&raw)
        .map(|p| p.disable_gpu_compositing)
        .unwrap_or(GpuCompositingPref::default().disable_gpu_compositing)
}

pub fn save_pref(data_dir: &Path, disable_gpu_compositing: bool) -> Result<(), String> {
    std::fs::create_dir_all(data_dir).map_err(|e| format!("failed to create data dir: {e}"))?;
    let path = pref_path(data_dir);
    let tmp = data_dir.join(format!("{GPU_COMPOSITING_FILE}.tmp"));
    let payload = serde_json::to_string_pretty(&GpuCompositingPref {
        disable_gpu_compositing,
    })
    .map_err(|e| format!("failed to serialize gpu compositing pref: {e}"))?;
    std::fs::write(&tmp, payload.as_bytes())
        .map_err(|e| format!("failed to write temp gpu compositing pref: {e}"))?;
    if path.exists() {
        let _ = std::fs::remove_file(&path);
    }
    std::fs::rename(&tmp, &path)
        .map_err(|e| format!("failed to rename gpu compositing pref: {e}"))?;
    Ok(())
}

pub fn parse_env_override(val: &str) -> Option<bool> {
    match val.trim().to_ascii_lowercase().as_str() {
        "1" | "true" | "yes" | "on" => Some(true),
        "0" | "false" | "no" | "off" => Some(false),
        _ => None,
    }
}

pub fn resolve_startup_flag(data_dir: &Path) -> bool {
    if let Ok(raw) = std::env::var(ENV_OVERRIDE_KEY) {
        if let Some(override_val) = parse_env_override(&raw) {
            return override_val;
        }
    }
    load_pref(data_dir)
}

pub fn append_flag_without_duplication(existing: &str, flag: &str) -> String {
    let already_present = existing
        .split_whitespace()
        .any(|token| token.eq_ignore_ascii_case(flag));
    if already_present {
        existing.trim().to_string()
    } else if existing.trim().is_empty() {
        flag.to_string()
    } else {
        format!("{} {flag}", existing.trim())
    }
}

pub fn apply_startup_browser_arg(data_dir: &Path) -> bool {
    let disable = resolve_startup_flag(data_dir);
    if disable {
        let existing = std::env::var("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS").unwrap_or_default();
        let updated = append_flag_without_duplication(&existing, DISABLE_GPU_COMPOSITING_ARG);
        // Safe here: called before Tauri / WebView2 worker threads are spawned.
        std::env::set_var("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS", updated);
    }
    disable
}

pub fn build_status(data_dir: &Path, active_this_session: bool) -> GpuCompositingSettingStatus {
    let disable_gpu_compositing = load_pref(data_dir);
    GpuCompositingSettingStatus {
        disable_gpu_compositing,
        active_this_session,
        restart_required: disable_gpu_compositing != active_this_session,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_pref_is_disabled_true_and_roundtrips() {
        let dir = std::env::temp_dir().join(format!(
            "stave_gpu_pref_test_{}_{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        assert!(load_pref(&dir));

        save_pref(&dir, false).expect("save false");
        assert!(!load_pref(&dir));
        let st = build_status(&dir, true);
        assert!(!st.disable_gpu_compositing);
        assert!(st.active_this_session);
        assert!(st.restart_required);

        save_pref(&dir, true).expect("save true");
        assert!(load_pref(&dir));
        let st2 = build_status(&dir, true);
        assert!(!st2.restart_required);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn env_override_parsing_matches_expected_values() {
        assert_eq!(parse_env_override("1"), Some(true));
        assert_eq!(parse_env_override("true"), Some(true));
        assert_eq!(parse_env_override("0"), Some(false));
        assert_eq!(parse_env_override("FALSE"), Some(false));
        assert_eq!(parse_env_override("maybe"), None);
    }

    #[test]
    fn append_flag_never_duplicates() {
        assert_eq!(
            append_flag_without_duplication("", DISABLE_GPU_COMPOSITING_ARG),
            "--disable-gpu-compositing"
        );
        assert_eq!(
            append_flag_without_duplication("--foo=1", DISABLE_GPU_COMPOSITING_ARG),
            "--foo=1 --disable-gpu-compositing"
        );
        assert_eq!(
            append_flag_without_duplication(
                "--foo=1 --disable-gpu-compositing --bar",
                DISABLE_GPU_COMPOSITING_ARG
            ),
            "--foo=1 --disable-gpu-compositing --bar"
        );
    }
}
