//! Best-effort WebView2 memory usage target control.
//!
//! Signals Chromium/WebView2 to lower its memory usage target while the main
//! window is minimized or hidden to the system tray, and restores `NORMAL`
//! before showing the window again.

/// Hint WebView2 to enter `COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW`.
#[cfg(target_os = "windows")]
pub fn set_low_memory(window: &tauri::WebviewWindow) {
    use webview2_com::Microsoft::Web::WebView2::Win32::COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW;
    apply_memory_level(window, COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW);
}

/// Hint WebView2 to return to `COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL`.
#[cfg(target_os = "windows")]
pub fn set_normal_memory(window: &tauri::WebviewWindow) {
    use webview2_com::Microsoft::Web::WebView2::Win32::COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL;
    apply_memory_level(window, COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL);
}

#[cfg(target_os = "windows")]
fn apply_memory_level(
    window: &tauri::WebviewWindow,
    level: webview2_com::Microsoft::Web::WebView2::Win32::COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL,
) {
    use webview2_com::Microsoft::Web::WebView2::Win32::ICoreWebView2_19;
    use windows_core::Interface;

    let _ = window.with_webview(move |wv| unsafe {
        if let Ok(core) = wv.controller().CoreWebView2() {
            if let Ok(wv19) = core.cast::<ICoreWebView2_19>() {
                let _ = wv19.SetMemoryUsageTargetLevel(level);
            }
        }
    });
}

#[cfg(not(target_os = "windows"))]
pub fn set_low_memory(_window: &tauri::WebviewWindow) {}

#[cfg(not(target_os = "windows"))]
pub fn set_normal_memory(_window: &tauri::WebviewWindow) {}
