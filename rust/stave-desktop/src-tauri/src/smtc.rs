use std::collections::VecDeque;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::time::Duration;

use souvlaki::{
    MediaControlEvent, MediaControls, MediaMetadata, MediaPlayback, MediaPosition, PlatformConfig,
};
use stave_core::{redact_sensitive_data, DiagnosticsBuffer};

const MAX_SMTC_EVENTS: usize = 100;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SmtcCommand {
    Play,
    Pause,
    Toggle,
    Next,
    Previous,
    Stop,
}

impl SmtcCommand {
    pub fn as_str(self) -> &'static str {
        match self {
            SmtcCommand::Play => "play",
            SmtcCommand::Pause => "pause",
            SmtcCommand::Toggle => "toggle",
            SmtcCommand::Next => "next",
            SmtcCommand::Previous => "previous",
            SmtcCommand::Stop => "stop",
        }
    }
}

pub type MediaEventCallback = Arc<dyn Fn(SmtcCommand) + Send + Sync>;
pub type ShowWindowCallback = Arc<dyn Fn() + Send + Sync>;

pub struct SmtcController {
    controls: Arc<Mutex<Option<MediaControls>>>,
    smtc_status: Arc<Mutex<String>>,
    events_log: Arc<Mutex<VecDeque<String>>>,
    diagnostics: Option<Arc<DiagnosticsBuffer>>,
    hwnd_raw: AtomicUsize,
    host_thread: Mutex<Option<std::thread::JoinHandle<()>>>,
}

impl Default for SmtcController {
    fn default() -> Self {
        Self::new()
    }
}

impl SmtcController {
    pub fn new() -> Self {
        Self {
            controls: Arc::new(Mutex::new(None)),
            smtc_status: Arc::new(Mutex::new("pending".to_string())),
            events_log: Arc::new(Mutex::new(VecDeque::with_capacity(MAX_SMTC_EVENTS))),
            diagnostics: None,
            hwnd_raw: AtomicUsize::new(0),
            host_thread: Mutex::new(None),
        }
    }

    pub fn with_diagnostics(diagnostics: Arc<DiagnosticsBuffer>) -> Self {
        Self {
            diagnostics: Some(diagnostics),
            ..Self::new()
        }
    }

    fn record_error(&self, op: &str, err: impl std::fmt::Debug) {
        let detail = format!("{op}_error: {}", redact_sensitive_data(&format!("{err:?}")));
        *self.smtc_status.lock().unwrap_or_else(|e| e.into_inner()) = detail.clone();
        if let Some(diag) = &self.diagnostics {
            diag.log("smtc", &detail);
        }
    }

    fn record_op_result<E: std::fmt::Debug>(&self, op: &str, res: Result<(), E>) {
        if let Err(err) = res {
            self.record_error(op, err);
        }
    }

    /// Starts a permanent, invisible top-level Win32 host window (`parent=None`,
    /// no `WS_VISIBLE`, `WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE`) on a dedicated
    /// message-pump thread. Hosts both `souvlaki::MediaControls` (so hardware
    /// media keys survive WebView destruction in Phase 2c) and single-instance
    /// `WM_APP_SHOW_WINDOW` wake messages.
    #[cfg(target_os = "windows")]
    pub fn start_invisible_host(
        self: &Arc<Self>,
        instance_key: &str,
        on_media_event: MediaEventCallback,
        on_show_window: ShowWindowCallback,
    ) {
        use std::os::windows::ffi::OsStrExt;
        use windows::core::PCWSTR;
        use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
        use windows::Win32::System::LibraryLoader::GetModuleHandleW;
        use windows::Win32::UI::WindowsAndMessaging::{
            CreateWindowExW, DefWindowProcW, DispatchMessageW, GetMessageW, GetWindowLongPtrW,
            RegisterClassW, SetWindowLongPtrW, TranslateMessage, CREATESTRUCTW, GWLP_USERDATA, MSG,
            WM_CREATE, WM_DESTROY, WNDCLASSW, WS_EX_NOACTIVATE, WS_EX_TOOLWINDOW, WS_OVERLAPPED,
        };

        struct HostUserData {
            on_show: ShowWindowCallback,
        }

        unsafe extern "system" fn smtc_wnd_proc(
            hwnd: HWND,
            msg: u32,
            wparam: WPARAM,
            lparam: LPARAM,
        ) -> LRESULT {
            if msg == WM_CREATE {
                let cs = lparam.0 as *const CREATESTRUCTW;
                if !cs.is_null() {
                    let ptr = (*cs).lpCreateParams as isize;
                    SetWindowLongPtrW(hwnd, GWLP_USERDATA, ptr);
                }
                return LRESULT(0);
            }
            if msg == crate::single_instance::WM_APP_SHOW_WINDOW {
                let ptr = GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *const HostUserData;
                if !ptr.is_null() {
                    ((*ptr).on_show)();
                }
                return LRESULT(0);
            }
            if msg == WM_DESTROY {
                return LRESULT(0);
            }
            DefWindowProcW(hwnd, msg, wparam, lparam)
        }

        let ctrl = Arc::clone(self);
        let class_str = crate::single_instance::host_window_class_name(instance_key);
        let (ready_tx, ready_rx) = mpsc::channel::<()>();

        let spawned = std::thread::Builder::new()
            .name("stave-smtc-hwnd".to_string())
            .spawn(move || unsafe {
                let hinst = match GetModuleHandleW(None) {
                    Ok(h) => h,
                    Err(e) => {
                        ctrl.record_error("hinstance", e);
                        let _ = ready_tx.send(());
                        return;
                    }
                };
                let class_wide: Vec<u16> = std::ffi::OsStr::new(&class_str)
                    .encode_wide()
                    .chain(std::iter::once(0))
                    .collect();
                let title_wide: Vec<u16> = std::ffi::OsStr::new("Stave SMTC Host")
                    .encode_wide()
                    .chain(std::iter::once(0))
                    .collect();

                let wc = WNDCLASSW {
                    lpfnWndProc: Some(smtc_wnd_proc),
                    hInstance: hinst.into(),
                    lpszClassName: PCWSTR(class_wide.as_ptr()),
                    ..Default::default()
                };
                let _ = RegisterClassW(&wc);

                let user_data = Box::into_raw(Box::new(HostUserData {
                    on_show: on_show_window,
                }));

                // Top-level invisible window: parent=None (NOT HWND_MESSAGE!), no WS_VISIBLE.
                let hwnd = match CreateWindowExW(
                    WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
                    PCWSTR(class_wide.as_ptr()),
                    PCWSTR(title_wide.as_ptr()),
                    WS_OVERLAPPED,
                    0,
                    0,
                    0,
                    0,
                    None,
                    None,
                    Some(hinst.into()),
                    Some(user_data as *const core::ffi::c_void),
                ) {
                    Ok(h) => h,
                    Err(e) => {
                        drop(Box::from_raw(user_data));
                        ctrl.record_error("create_hwnd", e);
                        let _ = ready_tx.send(());
                        return;
                    }
                };

                ctrl.hwnd_raw.store(hwnd.0 as usize, Ordering::SeqCst);

                let config = PlatformConfig {
                    dbus_name: "stave_desktop",
                    display_name: "Stave",
                    hwnd: Some(hwnd.0),
                };

                match MediaControls::new(config) {
                    Ok(mut media_controls) => {
                        let events_log = Arc::clone(&ctrl.events_log);
                        let attach_res = media_controls.attach(move |event: MediaControlEvent| {
                            let cmd = match event {
                                MediaControlEvent::Play => Some(SmtcCommand::Play),
                                MediaControlEvent::Pause => Some(SmtcCommand::Pause),
                                MediaControlEvent::Toggle => Some(SmtcCommand::Toggle),
                                MediaControlEvent::Next => Some(SmtcCommand::Next),
                                MediaControlEvent::Previous => Some(SmtcCommand::Previous),
                                MediaControlEvent::Stop => Some(SmtcCommand::Stop),
                                _ => None,
                            };
                            if let Some(c) = cmd {
                                {
                                    let mut log =
                                        events_log.lock().unwrap_or_else(|e| e.into_inner());
                                    if log.len() >= MAX_SMTC_EVENTS {
                                        log.pop_front();
                                    }
                                    log.push_back(c.as_str().to_string());
                                }
                                (on_media_event)(c);
                            }
                        });
                        match attach_res {
                            Ok(()) => {
                                *ctrl.controls.lock().unwrap_or_else(|e| e.into_inner()) =
                                    Some(media_controls);
                                *ctrl.smtc_status.lock().unwrap_or_else(|e| e.into_inner()) =
                                    "ok_attached_invisible_hwnd".to_string();
                            }
                            Err(err) => {
                                ctrl.record_error("attach", err);
                            }
                        }
                    }
                    Err(err) => {
                        ctrl.record_error("init", err);
                    }
                }

                let _ = ready_tx.send(());

                let mut msg = MSG::default();
                while GetMessageW(&mut msg, None, 0, 0).as_bool() {
                    let _ = TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }

                // Clear MediaControls before freeing user data / destroying window.
                *ctrl.controls.lock().unwrap_or_else(|e| e.into_inner()) = None;
                SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
                drop(Box::from_raw(user_data));
                ctrl.hwnd_raw.store(0, Ordering::SeqCst);
            });

        match spawned {
            Ok(handle) => {
                *self.host_thread.lock().unwrap_or_else(|e| e.into_inner()) = Some(handle);
                let _ = ready_rx.recv_timeout(Duration::from_secs(5));
            }
            Err(err) => {
                self.record_error("spawn_thread", err);
            }
        }
    }

    #[cfg(not(target_os = "windows"))]
    pub fn start_invisible_host(
        self: &Arc<Self>,
        _instance_key: &str,
        on_media_event: MediaEventCallback,
        _on_show_window: ShowWindowCallback,
    ) {
        let config = PlatformConfig {
            dbus_name: "stave_desktop",
            display_name: "Stave",
            hwnd: None,
        };
        match MediaControls::new(config) {
            Ok(mut media_controls) => {
                let events_log = Arc::clone(&self.events_log);
                match media_controls.attach(move |event: MediaControlEvent| {
                    let cmd = match event {
                        MediaControlEvent::Play => Some(SmtcCommand::Play),
                        MediaControlEvent::Pause => Some(SmtcCommand::Pause),
                        MediaControlEvent::Toggle => Some(SmtcCommand::Toggle),
                        MediaControlEvent::Next => Some(SmtcCommand::Next),
                        MediaControlEvent::Previous => Some(SmtcCommand::Previous),
                        MediaControlEvent::Stop => Some(SmtcCommand::Stop),
                        _ => None,
                    };
                    if let Some(c) = cmd {
                        {
                            let mut log = events_log.lock().unwrap_or_else(|e| e.into_inner());
                            if log.len() >= MAX_SMTC_EVENTS {
                                log.pop_front();
                            }
                            log.push_back(c.as_str().to_string());
                        }
                        (on_media_event)(c);
                    }
                }) {
                    Ok(()) => {
                        *self.controls.lock().unwrap_or_else(|e| e.into_inner()) =
                            Some(media_controls);
                        *self.smtc_status.lock().unwrap_or_else(|e| e.into_inner()) =
                            "ok_attached".to_string();
                    }
                    Err(err) => self.record_error("attach", err),
                }
            }
            Err(err) => self.record_error("init", err),
        }
    }

    pub fn shutdown(&self) {
        #[cfg(target_os = "windows")]
        {
            let raw = self.hwnd_raw.load(Ordering::SeqCst);
            if raw != 0 {
                unsafe {
                    let _ = windows::Win32::UI::WindowsAndMessaging::PostMessageW(
                        Some(windows::Win32::Foundation::HWND(
                            raw as *mut core::ffi::c_void,
                        )),
                        windows::Win32::UI::WindowsAndMessaging::WM_QUIT,
                        windows::Win32::Foundation::WPARAM(0),
                        windows::Win32::Foundation::LPARAM(0),
                    );
                }
            }
        }
        if let Some(handle) = self
            .host_thread
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            let _ = handle.join();
        }
        *self.controls.lock().unwrap_or_else(|e| e.into_inner()) = None;
    }

    pub fn set_metadata(&self, title: &str, artist: &str, album: &str, duration_secs: Option<u64>) {
        let mut guard = self.controls.lock().unwrap_or_else(|e| e.into_inner());
        let res = guard.as_mut().map(|controls| {
            let metadata = MediaMetadata {
                title: Some(title),
                artist: Some(artist),
                album: Some(album),
                duration: duration_secs.map(Duration::from_secs),
                ..Default::default()
            };
            controls.set_metadata(metadata)
        });
        drop(guard);
        if let Some(res) = res {
            self.record_op_result("set_metadata", res);
        }
    }

    pub fn set_playback(&self, playing: bool, position_secs: Option<u64>) {
        let mut guard = self.controls.lock().unwrap_or_else(|e| e.into_inner());
        let res = guard.as_mut().map(|controls| {
            let progress = position_secs.map(|secs| MediaPosition(Duration::from_secs(secs)));
            let playback = if playing {
                MediaPlayback::Playing { progress }
            } else {
                MediaPlayback::Paused { progress }
            };
            controls.set_playback(playback)
        });
        drop(guard);
        if let Some(res) = res {
            self.record_op_result("set_playback", res);
        }
    }

    pub fn status(&self) -> String {
        self.smtc_status
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    pub fn events(&self) -> Vec<String> {
        self.events_log
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .cloned()
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_smtc_errors_are_recorded_and_logged_with_redaction() {
        let diag = Arc::new(DiagnosticsBuffer::new(16));
        let smtc = SmtcController::with_diagnostics(Arc::clone(&diag));
        smtc.record_op_result(
            "set_metadata",
            Err::<(), _>("failed url=https://rr1.googlevideo.com/v?sig=SMTC_SECRET_SIG"),
        );
        let status1 = smtc.status();
        assert!(status1.starts_with("set_metadata_error:"));
        assert!(!status1.contains("SMTC_SECRET_SIG"));

        smtc.record_op_result("set_playback", Err::<(), _>("COM failure"));
        let status2 = smtc.status();
        assert!(status2.starts_with("set_playback_error:"));
        assert!(status2.contains("COM failure"));

        let logs = diag.export_text();
        assert!(logs.contains("set_metadata_error:"));
        assert!(logs.contains("set_playback_error:"));
        assert!(!logs.contains("SMTC_SECRET_SIG"));
    }
}
