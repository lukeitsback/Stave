use std::path::Path;

use serde::{Deserialize, Serialize};
use tauri::{PhysicalPosition, PhysicalSize, WebviewWindow};

const FILE_NAME: &str = "window_state.json";
const MIN_WIDTH: u32 = 820;
const MIN_HEIGHT: u32 = 580;
const MAX_DIMENSION: u32 = 16_384;
const MAX_ABS_POS: i32 = 16_384;

const ALLOWED_VIEWS: &[&str] = &["home", "search", "library", "party", "stats"];
const ALLOWED_LIBRARY_TABS: &[&str] = &[
    "likes",
    "playlists",
    "albums",
    "artists",
    "downloads",
    "local",
];

/// In-memory UI view/tab state restored when the WebView2 window is recreated from tray.
/// Explicitly excludes search query text and open modals by design.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UiResumeState {
    pub active_view: String,
    pub active_library_tab: String,
}

impl Default for UiResumeState {
    fn default() -> Self {
        Self {
            active_view: "home".to_string(),
            active_library_tab: "likes".to_string(),
        }
    }
}

impl UiResumeState {
    pub fn sanitized(view: &str, library_tab: &str) -> Self {
        let v = view.trim().to_ascii_lowercase();
        let t = library_tab.trim().to_ascii_lowercase();
        Self {
            active_view: if ALLOWED_VIEWS.contains(&v.as_str()) {
                v
            } else {
                "home".to_string()
            },
            active_library_tab: if ALLOWED_LIBRARY_TABS.contains(&t.as_str()) {
                t
            } else {
                "likes".to_string()
            },
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WindowGeometry {
    pub width: u32,
    pub height: u32,
    pub x: Option<i32>,
    pub y: Option<i32>,
    pub maximized: bool,
}

impl WindowGeometry {
    pub fn sanitized(mut self) -> Option<Self> {
        if self.width < MIN_WIDTH || self.height < MIN_HEIGHT {
            return None;
        }
        if self.width > MAX_DIMENSION || self.height > MAX_DIMENSION {
            return None;
        }
        match (self.x, self.y) {
            (Some(x), Some(y)) if x.abs() <= MAX_ABS_POS && y.abs() <= MAX_ABS_POS => {}
            _ => {
                self.x = None;
                self.y = None;
            }
        }
        Some(self)
    }
}

pub fn load_window_geometry(data_dir: &Path) -> Option<WindowGeometry> {
    let raw = std::fs::read_to_string(data_dir.join(FILE_NAME)).ok()?;
    let parsed: WindowGeometry = serde_json::from_str(&raw).ok()?;
    parsed.sanitized()
}

pub fn save_window_geometry(data_dir: &Path, geom: &WindowGeometry) -> std::io::Result<()> {
    let Some(clean) = geom.clone().sanitized() else {
        return Ok(());
    };
    let json = serde_json::to_vec_pretty(&clean)
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
    let target = data_dir.join(FILE_NAME);
    let tmp = data_dir.join(format!("{FILE_NAME}.tmp"));
    std::fs::write(&tmp, json)?;
    std::fs::rename(&tmp, &target)?;
    Ok(())
}

pub fn restore_window(window: &WebviewWindow, data_dir: &Path) {
    let Some(geom) = load_window_geometry(data_dir) else {
        return;
    };
    let _ = window.set_size(PhysicalSize::new(geom.width, geom.height));
    if let (Some(x), Some(y)) = (geom.x, geom.y) {
        let _ = window.set_position(PhysicalPosition::new(x, y));
    }
    if geom.maximized {
        let _ = window.maximize();
    }
}

pub fn capture_and_save_window(window: &WebviewWindow, data_dir: &Path) {
    let maximized = window.is_maximized().unwrap_or(false);
    // Keep last normal bounds if maximized; otherwise persist current inner size & outer position.
    let existing = load_window_geometry(data_dir);
    let geom = if maximized {
        WindowGeometry {
            width: existing.as_ref().map(|g| g.width).unwrap_or(1120),
            height: existing.as_ref().map(|g| g.height).unwrap_or(740),
            x: existing.as_ref().and_then(|g| g.x),
            y: existing.as_ref().and_then(|g| g.y),
            maximized: true,
        }
    } else {
        let Ok(size) = window.inner_size() else {
            return;
        };
        let pos = window.outer_position().ok();
        WindowGeometry {
            width: size.width,
            height: size.height,
            x: pos.map(|p| p.x),
            y: pos.map(|p| p.y),
            maximized: false,
        }
    };
    let _ = save_window_geometry(data_dir, &geom);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_valid_geometry_and_rejects_too_small_or_corrupt() {
        let dir = std::env::temp_dir().join(format!("stave_win_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();

        let valid = WindowGeometry {
            width: 1280,
            height: 800,
            x: Some(120),
            y: Some(80),
            maximized: false,
        };
        save_window_geometry(&dir, &valid).unwrap();
        assert_eq!(load_window_geometry(&dir), Some(valid));

        // Too-small geometry is rejected without crashing
        let tiny = WindowGeometry {
            width: 200,
            height: 100,
            x: Some(0),
            y: Some(0),
            maximized: false,
        };
        assert_eq!(tiny.sanitized(), None);

        // Out-of-bounds position is cleared while preserving valid size
        let offscreen = WindowGeometry {
            width: 1024,
            height: 700,
            x: Some(999_999),
            y: Some(-500_000),
            maximized: true,
        };
        assert_eq!(
            offscreen.sanitized(),
            Some(WindowGeometry {
                width: 1024,
                height: 700,
                x: None,
                y: None,
                maximized: true,
            })
        );

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn ui_resume_state_sanitizes_views_and_tabs() {
        let ok = UiResumeState::sanitized("library", "playlists");
        assert_eq!(ok.active_view, "library");
        assert_eq!(ok.active_library_tab, "playlists");

        let bad = UiResumeState::sanitized("evil_modal", "../secret");
        assert_eq!(bad, UiResumeState::default());

        let mixed = UiResumeState::sanitized("PARTY", "LOCAL");
        assert_eq!(mixed.active_view, "party");
        assert_eq!(mixed.active_library_tab, "local");
    }
}
