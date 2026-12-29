use std::io::Write;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{App, AppHandle, Manager, WebviewWindowBuilder};

use crate::commands::AppState;
use crate::i18n::{NativeLocaleState, NativeLocaleStrings};

const TRAY_ID: &str = "stave-tray";
const MAX_LABEL_CHARS: usize = 60;

fn truncate_chars(input: &str, max_chars: usize) -> String {
    let mut chars = input.chars();
    let collected: String = chars.by_ref().take(max_chars).collect();
    if chars.next().is_some() {
        format!("{collected}…")
    } else {
        collected
    }
}

struct InFlightGuard<'a>(&'a AtomicBool);
impl Drop for InFlightGuard<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::SeqCst);
    }
}

pub fn destroy_main_to_tray(app: &AppHandle) {
    let app_clone = app.clone();
    // Always destroy on a separate thread to avoid synchronous WebView2 CloseRequested deadlock.
    let _ = std::thread::Builder::new()
        .name("stave-window-destroy".to_string())
        .spawn(move || {
            if let Some(win) = app_clone.get_webview_window("main") {
                let _ = win.destroy();
            }
        });
}

pub fn show_main_window(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        crate::webview_memory::set_normal_memory(&window);
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
        if let Some(state) = app.try_state::<AppState>() {
            state.playback.set_window_visible(true);
            state.playback.sync_tray_now();
        }
        return;
    }

    let Some(state) = app.try_state::<AppState>() else {
        return;
    };
    if state.tray.is_quitting() {
        return;
    }
    if state.tray.reopen_in_flight.swap(true, Ordering::SeqCst) {
        return;
    }

    // Immediate visual feedback in tray tooltip while WebView2 boots.
    if let Some(tray) = app.tray_by_id(TRAY_ID) {
        let _ = tray.set_tooltip(Some(state.native_locale.get().tray_reopening));
    }

    let origin = Instant::now();
    state.tray.begin_reopen(origin);
    let data_dir = state.data_dir.clone();
    let app_clone = app.clone();

    // Recreate WebView2 window on a separate OS thread to prevent WebView2 deadlocks.
    let spawn_res = std::thread::Builder::new()
        .name("stave-window-reopen".to_string())
        .spawn(move || {
            let Some(st) = app_clone.try_state::<AppState>() else {
                return;
            };
            let _guard = InFlightGuard(&st.tray.reopen_in_flight);

            if let Some(existing) = app_clone.get_webview_window("main") {
                crate::webview_memory::set_normal_memory(&existing);
                let _ = existing.unminimize();
                let _ = existing.show();
                let _ = existing.set_focus();
                st.playback.set_window_visible(true);
                st.playback.sync_tray_now();
                return;
            }

            let Some(mut cfg) = app_clone.config().app.windows.first().cloned() else {
                st.diagnostics
                    .log("tray", "No window configuration found for recreate");
                return;
            };
            cfg.visible = false;

            match WebviewWindowBuilder::from_config(&app_clone, &cfg) {
                Ok(builder) => match builder.build() {
                    Ok(win) => {
                        crate::window_state::restore_window(&win, &data_dir);
                        let _ = win.show();
                        let _ = win.set_focus();
                        let visible_ms = origin.elapsed().as_millis() as u64;
                        st.tray.record_visible_ms(visible_ms);
                        st.playback.set_window_visible(true);
                        st.playback.sync_tray_now();
                    }
                    Err(err) => {
                        st.diagnostics.log(
                            "tray",
                            &format!(
                                "Window recreate build failed: {}",
                                stave_core::redact_sensitive_data(&err.to_string())
                            ),
                        );
                    }
                },
                Err(err) => {
                    st.diagnostics.log(
                        "tray",
                        &format!(
                            "Window recreate from_config failed: {}",
                            stave_core::redact_sensitive_data(&err.to_string())
                        ),
                    );
                }
            }
        });

    if spawn_res.is_err() {
        state.tray.reopen_in_flight.store(false, Ordering::SeqCst);
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FormattedTrayLabels {
    pub status: String,
    pub play_pause: String,
    pub tooltip: String,
}

pub fn format_tray_labels(
    strings: &NativeLocaleStrings,
    title: &str,
    artist: &str,
    playing: bool,
) -> FormattedTrayLabels {
    let trimmed_title = title.trim();
    let trimmed_artist = artist.trim();
    let status = if trimmed_title.is_empty() {
        strings.tray_paused.clone()
    } else {
        let prefix = if playing { "▶" } else { "❚❚" };
        let combined = if trimmed_artist.is_empty() {
            trimmed_title.to_string()
        } else {
            format!("{trimmed_title} — {trimmed_artist}")
        };
        format!("{prefix} {}", truncate_chars(&combined, MAX_LABEL_CHARS))
    };
    let play_pause = if playing {
        strings.tray_pause.clone()
    } else {
        strings.tray_play.clone()
    };
    let tooltip = if trimmed_title.is_empty() {
        "Stave".to_string()
    } else {
        truncate_chars(&format!("Stave — {status}"), 120)
    };
    FormattedTrayLabels {
        status,
        play_pause,
        tooltip,
    }
}

pub struct TrayController {
    locale: Arc<NativeLocaleState>,
    status_item: Mutex<Option<MenuItem<tauri::Wry>>>,
    play_pause_item: Mutex<Option<MenuItem<tauri::Wry>>>,
    prev_item: Mutex<Option<MenuItem<tauri::Wry>>>,
    next_item: Mutex<Option<MenuItem<tauri::Wry>>>,
    show_item: Mutex<Option<MenuItem<tauri::Wry>>>,
    quit_item: Mutex<Option<MenuItem<tauri::Wry>>>,
    last_playback: Mutex<(String, String, bool)>,
    close_to_tray: AtomicBool,
    quitting: AtomicBool,
    pub reopen_in_flight: AtomicBool,
    reopen_origin: Mutex<Option<Instant>>,
    reopen_cycle: AtomicU32,
    visible_ms: AtomicU64,
    hydrated_ms: AtomicU64,
    interactive_ms: AtomicU64,
}

impl TrayController {
    pub fn new(close_to_tray: bool) -> Self {
        Self::new_with_locale(close_to_tray, Arc::new(NativeLocaleState::new("en")))
    }

    pub fn new_with_locale(close_to_tray: bool, locale: Arc<NativeLocaleState>) -> Self {
        Self {
            locale,
            status_item: Mutex::new(None),
            play_pause_item: Mutex::new(None),
            prev_item: Mutex::new(None),
            next_item: Mutex::new(None),
            show_item: Mutex::new(None),
            quit_item: Mutex::new(None),
            last_playback: Mutex::new((String::new(), String::new(), false)),
            close_to_tray: AtomicBool::new(close_to_tray),
            quitting: AtomicBool::new(false),
            reopen_in_flight: AtomicBool::new(false),
            reopen_origin: Mutex::new(None),
            reopen_cycle: AtomicU32::new(0),
            visible_ms: AtomicU64::new(0),
            hydrated_ms: AtomicU64::new(0),
            interactive_ms: AtomicU64::new(0),
        }
    }

    pub fn stopped_title(&self) -> String {
        self.locale.get().tray_stopped_title
    }

    pub fn set_close_to_tray(&self, enabled: bool) {
        self.close_to_tray.store(enabled, Ordering::Relaxed);
    }

    pub fn should_close_to_tray(&self) -> bool {
        self.close_to_tray.load(Ordering::Relaxed) && !self.quitting.load(Ordering::Relaxed)
    }

    pub fn mark_quitting(&self) {
        self.quitting.store(true, Ordering::SeqCst);
    }

    pub fn is_quitting(&self) -> bool {
        self.quitting.load(Ordering::Acquire)
    }

    pub fn begin_reopen(&self, origin: Instant) {
        self.reopen_cycle.fetch_add(1, Ordering::SeqCst);
        self.visible_ms.store(0, Ordering::SeqCst);
        self.hydrated_ms.store(0, Ordering::SeqCst);
        self.interactive_ms.store(0, Ordering::SeqCst);
        *self.reopen_origin.lock().unwrap_or_else(|e| e.into_inner()) = Some(origin);
    }

    pub fn record_visible_ms(&self, ms: u64) {
        self.visible_ms.store(ms, Ordering::SeqCst);
    }

    pub fn report_reopen_phase(
        &self,
        data_dir: &Path,
        phase: &str,
        playback_position_s: f64,
        is_playing: bool,
    ) {
        let elapsed = self
            .reopen_origin
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .map(|t| t.elapsed().as_millis() as u64);
        let Some(ms) = elapsed else {
            return;
        };
        match phase {
            "hydrated" => self.hydrated_ms.store(ms, Ordering::SeqCst),
            "interactive" => {
                self.interactive_ms.store(ms, Ordering::SeqCst);
                if std::env::var("STAVE_RECORD_REOPEN_METRICS").ok().as_deref() == Some("1") {
                    let entry = serde_json::json!({
                        "cycle": self.reopen_cycle.load(Ordering::SeqCst),
                        "visibleMs": self.visible_ms.load(Ordering::SeqCst),
                        "hydratedMs": self.hydrated_ms.load(Ordering::SeqCst),
                        "interactiveMs": ms,
                        "playbackPositionS": (playback_position_s * 100.0).round() / 100.0,
                        "isPlaying": is_playing,
                    });
                    let target = data_dir.join("reopen_metrics.jsonl");
                    if let Ok(mut file) = std::fs::OpenOptions::new()
                        .create(true)
                        .append(true)
                        .open(target)
                    {
                        let _ = writeln!(file, "{entry}");
                    }
                }
            }
            _ => {}
        }
    }

    pub fn setup(&self, app: &App) -> tauri::Result<()> {
        let strings = self.locale.get();
        let status = MenuItem::with_id(
            app,
            "tray_status",
            &strings.tray_paused,
            false,
            None::<&str>,
        )?;
        let sep_top = PredefinedMenuItem::separator(app)?;
        let play_pause = MenuItem::with_id(
            app,
            "tray_play_pause",
            &strings.tray_play_pause,
            true,
            None::<&str>,
        )?;
        let prev = MenuItem::with_id(app, "tray_prev", &strings.tray_prev, true, None::<&str>)?;
        let next = MenuItem::with_id(app, "tray_next", &strings.tray_next, true, None::<&str>)?;
        let sep_bottom = PredefinedMenuItem::separator(app)?;
        let show = MenuItem::with_id(app, "tray_show", &strings.tray_show, true, None::<&str>)?;
        let quit = MenuItem::with_id(app, "tray_quit", &strings.tray_quit, true, None::<&str>)?;

        let menu = Menu::with_items(
            app,
            &[
                &status,
                &sep_top,
                &play_pause,
                &prev,
                &next,
                &sep_bottom,
                &show,
                &quit,
            ],
        )?;

        *self.status_item.lock().unwrap_or_else(|e| e.into_inner()) = Some(status);
        *self
            .play_pause_item
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = Some(play_pause);
        *self.prev_item.lock().unwrap_or_else(|e| e.into_inner()) = Some(prev);
        *self.next_item.lock().unwrap_or_else(|e| e.into_inner()) = Some(next);
        *self.show_item.lock().unwrap_or_else(|e| e.into_inner()) = Some(show);
        *self.quit_item.lock().unwrap_or_else(|e| e.into_inner()) = Some(quit);

        let mut builder = TrayIconBuilder::with_id(TRAY_ID)
            .tooltip("Stave")
            .menu(&menu)
            .show_menu_on_left_click(false)
            .on_menu_event(|app, event| match event.id().as_ref() {
                "tray_play_pause" => {
                    if let Some(state) = app.try_state::<AppState>() {
                        state.playback.toggle_play();
                    }
                }
                "tray_prev" => {
                    if let Some(state) = app.try_state::<AppState>() {
                        state.playback.prev();
                    }
                }
                "tray_next" => {
                    if let Some(state) = app.try_state::<AppState>() {
                        state.playback.next();
                    }
                }
                "tray_show" => show_main_window(app),
                "tray_quit" => {
                    if let Some(state) = app.try_state::<AppState>() {
                        state.tray.mark_quitting();
                        state.playback.flush_on_shutdown();
                        state.smtc.shutdown();
                    }
                    app.exit(0);
                }
                _ => {}
            })
            .on_tray_icon_event(|tray, event| match event {
                TrayIconEvent::Click {
                    button: MouseButton::Left,
                    button_state: MouseButtonState::Up,
                    ..
                }
                | TrayIconEvent::DoubleClick {
                    button: MouseButton::Left,
                    ..
                } => show_main_window(tray.app_handle()),
                _ => {}
            });

        if let Some(icon) = app.default_window_icon() {
            builder = builder.icon(icon.clone());
        }

        builder.build(app)?;
        Ok(())
    }

    pub fn apply_locale_strings(&self, app: &AppHandle) {
        let strings = self.locale.get();
        if let Some(item) = self
            .prev_item
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = item.set_text(&strings.tray_prev);
        }
        if let Some(item) = self
            .next_item
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = item.set_text(&strings.tray_next);
        }
        if let Some(item) = self
            .show_item
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = item.set_text(&strings.tray_show);
        }
        if let Some(item) = self
            .quit_item
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = item.set_text(&strings.tray_quit);
        }
        let (title, artist, playing) = self
            .last_playback
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        self.update_playback(app, &title, &artist, playing);
    }

    pub fn update_playback(&self, app: &AppHandle, title: &str, artist: &str, playing: bool) {
        *self.last_playback.lock().unwrap_or_else(|e| e.into_inner()) =
            (title.to_string(), artist.to_string(), playing);
        let strings = self.locale.get();
        let labels = format_tray_labels(&strings, title, artist, playing);

        if let Some(item) = self
            .status_item
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = item.set_text(&labels.status);
        }
        if let Some(item) = self
            .play_pause_item
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = item.set_text(&labels.play_pause);
        }
        if let Some(tray) = app.tray_by_id(TRAY_ID) {
            let _ = tray.set_tooltip(Some(labels.tooltip));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tray_labels_localize_independent_of_webview() {
        let locale = Arc::new(NativeLocaleState::new("en"));
        let ctrl = TrayController::new_with_locale(true, Arc::clone(&locale));

        let idle_en = format_tray_labels(&ctrl.locale.get(), "", "", false);
        assert_eq!(idle_en.status, "Stave — Paused");
        assert_eq!(idle_en.play_pause, "Play");
        assert_eq!(idle_en.tooltip, "Stave");
        assert_eq!(ctrl.stopped_title(), "Playback stopped");

        let playing_en = format_tray_labels(&ctrl.locale.get(), "Track One", "Artist A", true);
        assert_eq!(playing_en.status, "▶ Track One — Artist A");
        assert_eq!(playing_en.play_pause, "Pause");
        assert!(playing_en.tooltip.contains("Track One"));

        // Switch locale dynamically (e.g. from settings or restart with persisted EN/IT)
        locale.update("it", NativeLocaleStrings::italian());
        let idle_it = format_tray_labels(&ctrl.locale.get(), "", "", false);
        assert_eq!(idle_it.status, "Stave — In pausa");
        assert_eq!(idle_it.play_pause, "Riproduci");
        assert_eq!(ctrl.stopped_title(), "Riproduzione interrotta");
    }
}
