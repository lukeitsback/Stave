//! Pure-Rust single-instance guard for Stave Desktop.
//!
//! Uses a per-data-dir named Win32 mutex so isolated benchmark/test instances
//! using distinct `STAVE_DATA_DIR` values can run independently, while launching
//! a second copy against the same user profile wakes and focuses the existing
//! window (even when hidden to the system tray) via the permanent invisible
//! SMTC host `HWND`.

use std::path::{Path, PathBuf};

#[cfg(target_os = "windows")]
pub const WM_APP_SHOW_WINDOW: u32 = 0x8001; // WM_APP + 1

pub const HOST_WINDOW_CLASS_PREFIX: &str = "StaveDesktopHost_";

pub fn resolve_early_data_dir() -> PathBuf {
    if let Ok(raw) = std::env::var("STAVE_DATA_DIR") {
        let trimmed = raw.trim();
        if !trimmed.is_empty() {
            return PathBuf::from(trimmed);
        }
    }
    #[cfg(target_os = "windows")]
    if let Ok(app_data) = std::env::var("APPDATA") {
        let trimmed = app_data.trim();
        if !trimmed.is_empty() {
            return PathBuf::from(trimmed).join("com.stavemusic.desktop");
        }
    }
    #[cfg(not(target_os = "windows"))]
    if let Ok(home) = std::env::var("HOME") {
        let trimmed = home.trim();
        if !trimmed.is_empty() {
            return PathBuf::from(trimmed).join(".local/share/com.stavemusic.desktop");
        }
    }
    std::env::temp_dir().join("com.stavemusic.desktop")
}

/// Deterministic 64-bit FNV-1a hex key derived from the canonical/lowercased data directory.
pub fn instance_key_for_dir(data_dir: &Path) -> String {
    let normalized = std::fs::canonicalize(data_dir)
        .unwrap_or_else(|_| data_dir.to_path_buf())
        .to_string_lossy()
        .to_ascii_lowercase();
    let mut hash: u64 = 0xcbf29ce484222325;
    for byte in normalized.as_bytes() {
        hash ^= u64::from(*byte);
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("{hash:016x}")
}

pub fn host_window_class_name(instance_key: &str) -> String {
    format!("{HOST_WINDOW_CLASS_PREFIX}{instance_key}")
}

pub struct SingleInstanceGuard {
    #[cfg(target_os = "windows")]
    handle: usize,
}

impl Drop for SingleInstanceGuard {
    fn drop(&mut self) {
        #[cfg(target_os = "windows")]
        if self.handle != 0 {
            unsafe {
                let _ = windows::Win32::Foundation::CloseHandle(
                    windows::Win32::Foundation::HANDLE(self.handle as *mut core::ffi::c_void),
                );
            }
            self.handle = 0;
        }
    }
}

pub enum InstanceAcquireResult {
    Primary(SingleInstanceGuard),
    SecondarySignaled,
}

#[cfg(target_os = "windows")]
fn to_wide_null(s: &str) -> Vec<u16> {
    use std::os::windows::ffi::OsStrExt;
    std::ffi::OsStr::new(s)
        .encode_wide()
        .chain(std::iter::once(0))
        .collect()
}

#[cfg(target_os = "windows")]
pub fn acquire(instance_key: &str) -> InstanceAcquireResult {
    use windows::core::PCWSTR;
    use windows::Win32::Foundation::{GetLastError, ERROR_ALREADY_EXISTS, LPARAM, WPARAM};
    use windows::Win32::System::Threading::CreateMutexW;
    use windows::Win32::UI::WindowsAndMessaging::{
        AllowSetForegroundWindow, FindWindowW, GetWindowThreadProcessId, PostMessageW,
    };

    let mutex_name = to_wide_null(&format!("Local\\StaveDesktopMutex_{instance_key}"));
    let handle = unsafe { CreateMutexW(None, false, PCWSTR(mutex_name.as_ptr())) };
    let Ok(handle) = handle else {
        return InstanceAcquireResult::Primary(SingleInstanceGuard { handle: 0 });
    };
    let last_err = unsafe { GetLastError() };
    if last_err == ERROR_ALREADY_EXISTS {
        unsafe {
            let _ = windows::Win32::Foundation::CloseHandle(handle);
        }
        let class_name = to_wide_null(&host_window_class_name(instance_key));
        for _ in 0..10 {
            if let Ok(hwnd) = unsafe { FindWindowW(PCWSTR(class_name.as_ptr()), None) } {
                if !hwnd.0.is_null() {
                    let mut pid: u32 = 0;
                    unsafe {
                        let _ = GetWindowThreadProcessId(hwnd, Some(&mut pid));
                        if pid != 0 {
                            let _ = AllowSetForegroundWindow(pid);
                        }
                        let _ = PostMessageW(Some(hwnd), WM_APP_SHOW_WINDOW, WPARAM(0), LPARAM(0));
                    }
                    break;
                }
            }
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
        return InstanceAcquireResult::SecondarySignaled;
    }

    InstanceAcquireResult::Primary(SingleInstanceGuard {
        handle: handle.0 as usize,
    })
}

#[cfg(not(target_os = "windows"))]
pub fn acquire(_instance_key: &str) -> InstanceAcquireResult {
    InstanceAcquireResult::Primary(SingleInstanceGuard {})
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn instance_key_is_deterministic_and_hex() {
        let p = PathBuf::from(r"C:\Temp\StaveBench");
        let k1 = instance_key_for_dir(&p);
        let k2 = instance_key_for_dir(&p);
        assert_eq!(k1, k2);
        assert_eq!(k1.len(), 16);
        assert!(k1.chars().all(|c| c.is_ascii_hexdigit()));
    }

    #[cfg(target_os = "windows")]
    #[test]
    fn single_instance_mutex_blocks_duplicate_and_releases_on_drop() {
        let key = format!("test_{}_{}", std::process::id(), 0x51a7_u32);
        let first = acquire(&key);
        let guard = match first {
            InstanceAcquireResult::Primary(g) => g,
            InstanceAcquireResult::SecondarySignaled => panic!("expected primary"),
        };
        let second = acquire(&key);
        assert!(matches!(second, InstanceAcquireResult::SecondarySignaled));
        drop(guard);
        let third = acquire(&key);
        assert!(matches!(third, InstanceAcquireResult::Primary(_)));
    }
}
