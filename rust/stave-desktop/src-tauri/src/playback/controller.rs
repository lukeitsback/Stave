use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock, RwLock, Weak};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::Serialize;
use stave_core::{
    compute_loudness_gain_db, compute_replaygain_db, redact_sensitive_data, AudioQualityPreference,
    CatalogClient, DesktopSettings, DiagnosticsBuffer, LibraryStore, PlaybackSession,
    StreamResolver, StreamSource, Track,
};
use tauri::{AppHandle, Emitter};
use tokio::runtime::Handle;
use tokio::sync::Notify;

use crate::audio::clock::NativePositionClock;
use crate::audio::engine::NativeAudioEngine;
use crate::audio::{NativeDspSettings, NativeEngineEvent, NativeTrackSource};
use crate::discord_rpc::{DiscordActivity, DiscordRpcController};
use crate::downloads::{ensure_contained_non_symlink, DownloadManager};
use crate::i18n::encode_i18n_msg;
use crate::party::{PartyManager, PartyTrack, PartyUiState};
use crate::playback::clock::PositionClock;
use crate::playback::queue::{
    evaluate_party_guest_sync, is_prefetch_fresh, resolve_end_of_queue_action,
    should_prefetch_next, EndOfQueueAction, ListeningStatsTracker, NextReason, PartySyncInput,
    PrevAction, QueueState, RepeatMode, SleepTimerMode, SleepTimerState, MAX_PLAYBACK_RATE,
    MIN_PLAYBACK_RATE, PARTY_HOST_HEARTBEAT_MS,
};
use crate::proxy::{sanitize_track_for_persistence, ProxyState};
use crate::smtc::{SmtcCommand, SmtcController};
use crate::tray::TrayController;

pub const CIRCUIT_BREAKER_THRESHOLD: u32 = 3;
const TICK_INTERVAL_MS: u64 = 250;
const SESSION_DEBOUNCE_MS: u64 = 600;
const SESSION_PERIODIC_SAVE_MS: u64 = 10_000;
const SPEED_PRESETS: [f64; 6] = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0];
const EQ_MIN_GAIN_DB: f32 = -12.0;
const EQ_MAX_GAIN_DB: f32 = 12.0;
const BASS_BOOST_MAX_DB: f32 = 9.0;
const MAX_SMTC_POSITION_SECS: u64 = i32::MAX as u64;

fn now_unix_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn stream_source_label(source: StreamSource) -> &'static str {
    match source {
        StreamSource::InnerTube => "innerTube",
        StreamSource::Piped => "piped",
        StreamSource::Audius => "audius",
    }
}

fn clamp_eq_gains(gains: [f32; 5]) -> [f32; 5] {
    [
        if gains[0].is_finite() {
            gains[0].clamp(EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)
        } else {
            0.0
        },
        if gains[1].is_finite() {
            gains[1].clamp(EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)
        } else {
            0.0
        },
        if gains[2].is_finite() {
            gains[2].clamp(EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)
        } else {
            0.0
        },
        if gains[3].is_finite() {
            gains[3].clamp(EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)
        } else {
            0.0
        },
        if gains[4].is_finite() {
            gains[4].clamp(EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)
        } else {
            0.0
        },
    ]
}

fn sanitize_smtc_timing(
    duration_seconds: f64,
    position_seconds: f64,
) -> (Option<u64>, Option<u64>) {
    let duration_opt = if duration_seconds.is_finite() && duration_seconds > 0.0 {
        Some((duration_seconds.round() as u64).min(MAX_SMTC_POSITION_SECS))
    } else {
        None
    };
    let position_opt = if !position_seconds.is_finite() {
        None
    } else {
        let max_secs = duration_opt
            .unwrap_or(MAX_SMTC_POSITION_SECS)
            .min(MAX_SMTC_POSITION_SECS);
        let clamped = position_seconds.clamp(0.0, max_secs as f64).floor() as u64;
        Some(clamped.min(max_secs))
    };
    (duration_opt, position_opt)
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaybackSnapshot {
    pub queue: Vec<Track>,
    pub current_index: i32,
    pub current_track: Option<Track>,
    pub shuffle_enabled: bool,
    pub repeat_mode: RepeatMode,
    pub upcoming_indices: Vec<i32>,
    pub active_track_key: Option<String>,
    pub active_stream_source: Option<String>,
    pub is_playing: bool,
    pub loading_track: bool,
    pub current_time: f64,
    pub duration: f64,
    pub volume: f64,
    pub eq_enabled: bool,
    pub eq_gains: [f32; 5],
    pub bass_boost_db: f32,
    pub loudness_enabled: bool,
    pub loudness_db: Option<f32>,
    pub recommended_gain_db: f32,
    pub playback_rate: f64,
    pub effective_playback_rate: f64,
    pub audio_quality: String,
    pub autoplay_enabled: bool,
    pub autoplay_loading: bool,
    pub sleep_timer: SleepTimerState,
    pub can_prev: bool,
    pub can_next: bool,
    pub stream_error: Option<String>,
    pub last_error: Option<String>,
    pub circuit_breaker_tripped: bool,
    pub consecutive_failures: u32,
    pub library_revision: u64,
    pub toast: Option<String>,
    pub toast_seq: u64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaybackTick {
    pub position_seconds: f64,
    pub duration_seconds: f64,
    pub is_playing: bool,
    pub sleep_remaining_seconds: u32,
}

#[derive(Debug, Clone)]
struct PrefetchedEntry {
    track_key: String,
    source: String,
    loudness_db: Option<f32>,
    recommended_gain_db: f32,
    native_source: Option<NativeTrackSource>,
    fetched_at: Instant,
}

#[derive(Debug, Clone)]
struct ResolvedStreamInfo {
    track_key: String,
    source: String,
    loudness_db: Option<f32>,
    recommended_gain_db: f32,
    native_source: Option<NativeTrackSource>,
    used_prefetch: bool,
}

struct ControllerInner {
    queue_state: QueueState,
    active_track_key: Option<String>,
    active_stream_source: Option<String>,
    loading_track: bool,
    is_playing: bool,
    stream_error: Option<String>,
    last_error: Option<String>,
    loudness_db: Option<f32>,
    recommended_gain_db: f32,
    volume: f64,
    last_non_zero_volume: f64,
    temp_volume_factor: f64,
    eq_enabled: bool,
    eq_gains: [f32; 5],
    bass_boost_db: f32,
    loudness_enabled: bool,
    playback_rate: f64,
    effective_playback_rate: f64,
    audio_quality: String,
    autoplay_enabled: bool,
    autoplay_loading: bool,
    sleep_timer: SleepTimerState,
    pending_restore_position: Option<f64>,
    pending_resume_seconds: Option<f64>,
    stream_loaded_for_attempt: bool,
    in_recovery: bool,
    stream_recovery_attempts: u32,
    consecutive_failures: u32,
    circuit_breaker_tripped: bool,
    prefetched: HashMap<String, PrefetchedEntry>,
    prefetch_in_flight: Option<String>,
    listening_tracker: ListeningStatsTracker,
    session_dirty: bool,
    session_dirty_since: Option<Instant>,
    last_session_save: Instant,
    settings_dirty: bool,
    settings_dirty_since: Option<Instant>,
    last_party_hard_seek_ms: i64,
    last_party_synced_track_id: Option<String>,
    library_revision: u64,
    toast: Option<String>,
    toast_seq: u64,
    play_seq: u64,
    autoplay_seq: u64,
    window_visible: bool,
    last_smtc_sync: Instant,
}

impl ControllerInner {
    fn new_from_settings_and_session(settings: &DesktopSettings, session: PlaybackSession) -> Self {
        let vol = if settings.volume.is_finite() {
            f64::from(settings.volume.clamp(0.0, 1.0))
        } else {
            0.85
        };
        let rate = if settings.playback_rate.is_finite() {
            f64::from(settings.playback_rate).clamp(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)
        } else {
            1.0
        };
        let bass = if settings.bass_boost_db.is_finite() {
            settings.bass_boost_db.clamp(0.0, BASS_BOOST_MAX_DB)
        } else {
            0.0
        };
        let repeat = RepeatMode::from_setting_str(&settings.repeat_mode);
        let has_valid_session = !session.queue.is_empty()
            && session.current_index >= 0
            && (session.current_index as usize) < session.queue.len();
        let mut queue_state = QueueState {
            queue: if has_valid_session {
                session.queue
            } else {
                Vec::new()
            },
            current_index: if has_valid_session {
                session.current_index
            } else {
                -1
            },
            shuffle_enabled: settings.shuffle_enabled,
            repeat_mode: repeat,
            shuffle_order: Vec::new(),
            shuffle_cursor: -1,
        };
        if queue_state.shuffle_enabled && !queue_state.queue.is_empty() {
            queue_state.rebuild_shuffle();
        } else {
            queue_state.set_linear_order();
        }
        let pending_restore = if has_valid_session && session.position_seconds > 0.0 {
            Some(session.position_seconds)
        } else {
            None
        };
        let now = Instant::now();
        Self {
            queue_state,
            active_track_key: None,
            active_stream_source: None,
            loading_track: false,
            is_playing: false,
            stream_error: None,
            last_error: None,
            loudness_db: None,
            recommended_gain_db: 0.0,
            volume: vol,
            last_non_zero_volume: if vol > 0.0 { vol } else { 0.85 },
            temp_volume_factor: 1.0,
            eq_enabled: settings.eq_enabled,
            eq_gains: clamp_eq_gains(settings.eq_gains),
            bass_boost_db: bass,
            loudness_enabled: settings.loudness_enabled,
            playback_rate: rate,
            effective_playback_rate: rate,
            audio_quality: {
                let q = settings.audio_quality.trim();
                if q.is_empty() {
                    "auto".to_string()
                } else {
                    q.to_string()
                }
            },
            autoplay_enabled: settings.autoplay_enabled,
            autoplay_loading: false,
            sleep_timer: SleepTimerState::off(),
            pending_restore_position: pending_restore,
            pending_resume_seconds: None,
            stream_loaded_for_attempt: false,
            in_recovery: false,
            stream_recovery_attempts: 0,
            consecutive_failures: 0,
            circuit_breaker_tripped: false,
            prefetched: HashMap::new(),
            prefetch_in_flight: None,
            listening_tracker: ListeningStatsTracker::default(),
            session_dirty: false,
            session_dirty_since: None,
            last_session_save: now,
            settings_dirty: false,
            settings_dirty_since: None,
            last_party_hard_seek_ms: 0,
            last_party_synced_track_id: None,
            library_revision: 0,
            toast: None,
            toast_seq: 0,
            play_seq: 0,
            autoplay_seq: 0,
            window_visible: true,
            last_smtc_sync: now - Duration::from_secs(1),
        }
    }

    fn set_toast(&mut self, msg: impl Into<String>) {
        self.toast = Some(msg.into());
        self.toast_seq = self.toast_seq.saturating_add(1);
    }

    fn mark_session_dirty(&mut self) {
        self.session_dirty = true;
        if self.session_dirty_since.is_none() {
            self.session_dirty_since = Some(Instant::now());
        }
    }

    fn mark_settings_dirty(&mut self) {
        self.settings_dirty = true;
        if self.settings_dirty_since.is_none() {
            self.settings_dirty_since = Some(Instant::now());
        }
    }

    fn snapshot_with_clock(&self, clock: &dyn PositionClock) -> PlaybackSnapshot {
        let current_track = self.queue_state.current_track().cloned();
        let current_time = clock.position_seconds();
        let duration = {
            let d = clock.duration_seconds();
            if d > 0.0 {
                d
            } else {
                current_track
                    .as_ref()
                    .map(|t| t.duration_seconds as f64)
                    .unwrap_or(0.0)
            }
        };
        let can_prev = !self.queue_state.queue.is_empty()
            && (current_time > 3.0 || self.queue_state.resolve_prev_index() >= 0);
        let can_next = self.queue_state.resolve_next_index(NextReason::Manual) >= 0;
        PlaybackSnapshot {
            queue: self.queue_state.queue.clone(),
            current_index: self.queue_state.current_index,
            current_track,
            shuffle_enabled: self.queue_state.shuffle_enabled,
            repeat_mode: self.queue_state.repeat_mode,
            upcoming_indices: self.queue_state.get_upcoming_indices(),
            active_track_key: self.active_track_key.clone(),
            active_stream_source: self.active_stream_source.clone(),
            is_playing: self.is_playing,
            loading_track: self.loading_track,
            current_time,
            duration,
            volume: self.volume,
            eq_enabled: self.eq_enabled,
            eq_gains: self.eq_gains,
            bass_boost_db: self.bass_boost_db,
            loudness_enabled: self.loudness_enabled,
            loudness_db: self.loudness_db,
            recommended_gain_db: self.recommended_gain_db,
            playback_rate: self.playback_rate,
            effective_playback_rate: self.effective_playback_rate,
            audio_quality: self.audio_quality.clone(),
            autoplay_enabled: self.autoplay_enabled,
            autoplay_loading: self.autoplay_loading,
            sleep_timer: self.sleep_timer,
            can_prev,
            can_next,
            stream_error: self.stream_error.clone(),
            last_error: self.last_error.clone(),
            circuit_breaker_tripped: self.circuit_breaker_tripped,
            consecutive_failures: self.consecutive_failures,
            library_revision: self.library_revision,
            toast: self.toast.clone(),
            toast_seq: self.toast_seq,
        }
    }

    fn current_session(&self, clock: &dyn PositionClock) -> PlaybackSession {
        let pos = if self.queue_state.current_index >= 0 {
            let p = clock.position_seconds();
            if p.is_finite() && p > 0.0 {
                p
            } else {
                0.0
            }
        } else {
            0.0
        };
        PlaybackSession {
            queue: self
                .queue_state
                .queue
                .iter()
                .cloned()
                .map(sanitize_track_for_persistence)
                .collect(),
            current_index: self.queue_state.current_index,
            position_seconds: pos,
        }
    }

    fn apply_playback_settings_onto(&self, target: &mut DesktopSettings) {
        target.loudness_enabled = self.loudness_enabled;
        target.eq_enabled = self.eq_enabled;
        target.eq_gains = self.eq_gains;
        target.bass_boost_db = self.bass_boost_db;
        target.volume = self.volume as f32;
        target.audio_quality = self.audio_quality.clone();
        target.shuffle_enabled = self.queue_state.shuffle_enabled;
        target.repeat_mode = self.queue_state.repeat_mode.as_str().to_string();
        target.autoplay_enabled = self.autoplay_enabled;
        target.playback_rate = self.playback_rate as f32;
    }
}

pub struct PlaybackControllerDeps {
    pub rt_handle: Handle,
    pub library: Arc<LibraryStore>,
    pub catalog: Arc<CatalogClient>,
    pub resolver: Arc<StreamResolver>,
    pub proxy: Arc<ProxyState>,
    pub downloads: Arc<DownloadManager>,
    pub diagnostics: Arc<DiagnosticsBuffer>,
    pub smtc: Arc<SmtcController>,
    pub tray: Arc<TrayController>,
    pub discord_rpc: Arc<DiscordRpcController>,
    pub party: Arc<PartyManager>,
    pub data_dir: PathBuf,
    pub allow_insecure_for_tests: bool,
    pub headless_audio_for_tests: bool,
}

pub struct PlaybackController {
    inner: Mutex<ControllerInner>,
    clock: Arc<NativePositionClock>,
    audio_quality: RwLock<AudioQualityPreference>,
    native_engine: Arc<NativeAudioEngine>,
    deps: PlaybackControllerDeps,
    app_handle: Mutex<Option<AppHandle>>,
    shutdown_flag: AtomicBool,
    shutdown_completed: AtomicBool,
    shutdown_notify: Notify,
    error_skip_count_for_tests: AtomicU64,
}

fn load_filtered_session(library: &LibraryStore, proxy: &ProxyState) -> PlaybackSession {
    let Ok(session) = library.get_playback_session() else {
        return PlaybackSession {
            queue: Vec::new(),
            current_index: -1,
            position_seconds: 0.0,
        };
    };
    let local_covers = library.list_local_cover_track_ids().unwrap_or_default();
    let selected_id = usize::try_from(session.current_index)
        .ok()
        .and_then(|idx| session.queue.get(idx))
        .map(|t| t.id.clone());

    let mut filtered_queue = Vec::with_capacity(session.queue.len());
    for track in session.queue {
        if track.id.starts_with("local_") {
            let exists = library
                .resolve_local_file_path(&track.id)
                .ok()
                .flatten()
                .is_some_and(|p| Path::new(&p).is_file());
            if !exists {
                continue;
            }
        }
        filtered_queue.push(proxy.rewrite_track_cover_with_set(track, &local_covers));
    }
    let current_index = selected_id
        .as_deref()
        .and_then(|target| filtered_queue.iter().position(|t| t.id == target))
        .and_then(|idx| i32::try_from(idx).ok())
        .unwrap_or(-1);
    let position_seconds = if current_index >= 0 {
        session.position_seconds
    } else {
        0.0
    };
    PlaybackSession {
        queue: filtered_queue,
        current_index,
        position_seconds,
    }
}

fn party_track_to_track(pt: &PartyTrack) -> Track {
    Track {
        id: pt.id.clone(),
        title: pt.title.clone(),
        artist: pt.artist.clone(),
        album: pt.album.clone(),
        cover_url: pt.cover_url.clone(),
        duration_seconds: pt.duration_seconds,
        ..Track::default()
    }
}

impl PlaybackController {
    pub fn new(deps: PlaybackControllerDeps) -> Arc<Self> {
        let settings = deps.library.get_desktop_settings().unwrap_or_default();
        let initial_quality = AudioQualityPreference::from_setting_str(&settings.audio_quality);
        let session = load_filtered_session(&deps.library, &deps.proxy);
        let clock = Arc::new(NativePositionClock::new());
        if let Some(track) = usize::try_from(session.current_index)
            .ok()
            .and_then(|idx| session.queue.get(idx))
        {
            clock.reset_for_track(track.duration_seconds as f64, session.position_seconds);
        }

        let self_weak_slot: Arc<OnceLock<Weak<PlaybackController>>> = Arc::new(OnceLock::new());
        let weak_for_events = Arc::clone(&self_weak_slot);
        let weak_for_fft = Arc::clone(&self_weak_slot);

        let native_engine = NativeAudioEngine::start(
            deps.rt_handle.clone(),
            Arc::clone(&deps.resolver),
            Arc::clone(&deps.diagnostics),
            Arc::clone(&clock),
            Arc::new(move |ev| {
                if let Some(ctrl) = weak_for_events.get().and_then(Weak::upgrade) {
                    ctrl.handle_native_engine_event(ev);
                }
            }),
            Arc::new(move |bars| {
                if let Some(ctrl) = weak_for_fft.get().and_then(Weak::upgrade) {
                    ctrl.emit_fft(&bars);
                }
            }),
            deps.allow_insecure_for_tests,
            deps.headless_audio_for_tests,
        )
        .expect("failed to start native audio engine");
        native_engine.set_audio_quality(initial_quality);

        let inner = ControllerInner::new_from_settings_and_session(&settings, session);
        let ctrl = Arc::new(Self {
            inner: Mutex::new(inner),
            clock,
            audio_quality: RwLock::new(initial_quality),
            native_engine,
            deps,
            app_handle: Mutex::new(None),
            shutdown_flag: AtomicBool::new(false),
            shutdown_completed: AtomicBool::new(false),
            shutdown_notify: Notify::new(),
            error_skip_count_for_tests: AtomicU64::new(0),
        });
        let _ = self_weak_slot.set(Arc::downgrade(&ctrl));
        ctrl
    }

    pub fn audio_quality(&self) -> AudioQualityPreference {
        *self.audio_quality.read().unwrap_or_else(|e| e.into_inner())
    }

    pub fn set_fft_subscribed(&self, subscribed: bool) {
        self.native_engine.set_fft_subscribed(subscribed);
    }

    #[cfg(any(debug_assertions, feature = "e2e"))]
    pub fn arm_native_force_403_once(&self) -> bool {
        self.native_engine.arm_force_403_once()
    }

    pub fn native_engine(&self) -> &Arc<NativeAudioEngine> {
        &self.native_engine
    }

    pub fn set_app_handle(&self, handle: AppHandle) {
        *self.app_handle.lock().unwrap_or_else(|e| e.into_inner()) = Some(handle);
    }

    pub fn position_clock(&self) -> Arc<dyn PositionClock> {
        Arc::clone(&self.clock) as Arc<dyn PositionClock>
    }

    pub fn start_background_loop(self: &Arc<Self>) {
        let ctrl = Arc::clone(self);
        self.deps.rt_handle.spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_millis(TICK_INTERVAL_MS));
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            let mut tick_count: u64 = 0;
            loop {
                tokio::select! {
                    _ = interval.tick() => {
                        tick_count = tick_count.wrapping_add(1);
                        ctrl.on_background_tick(tick_count);
                        if tick_count.is_multiple_of(4) {
                            ctrl.maybe_prefetch_next();
                        }
                    }
                    _ = ctrl.shutdown_notify.notified() => {
                        break;
                    }
                }
            }
        });
    }

    fn on_background_tick(&self, tick_count: u64) {
        if self.shutdown_flag.load(Ordering::Relaxed) {
            return;
        }
        let (
            tick_payload,
            sleep_expired,
            sleep_fade_factor,
            should_sync_party,
            save_sess,
            save_sett,
        ) = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let now = Instant::now();
            let current_pos_s = self.clock.position_seconds();
            if guard.is_playing && current_pos_s > 0.25 {
                if guard.stream_recovery_attempts > 0 || guard.in_recovery {
                    guard.stream_recovery_attempts = 0;
                    guard.in_recovery = false;
                }
                if guard.consecutive_failures > 0 {
                    guard.consecutive_failures = 0;
                }
            }

            let tick_payload = if guard.window_visible && guard.is_playing {
                Some(PlaybackTick {
                    position_seconds: current_pos_s,
                    duration_seconds: self.clock.duration_seconds(),
                    is_playing: guard.is_playing,
                    sleep_remaining_seconds: guard.sleep_timer.remaining_seconds,
                })
            } else {
                None
            };

            let mut sleep_expired = false;
            let mut sleep_fade_factor = None;
            if tick_count.is_multiple_of(4) && guard.sleep_timer.mode == SleepTimerMode::Duration {
                let (next, expired, factor) = guard.sleep_timer.tick();
                guard.sleep_timer = next;
                guard.temp_volume_factor = factor;
                sleep_fade_factor = Some(factor);
                if expired {
                    sleep_expired = true;
                    guard.is_playing = false;
                    self.clock.set_playing(false, guard.effective_playback_rate);
                    guard.listening_tracker.on_pause(now_unix_ms());
                    guard.set_toast(encode_i18n_msg("rust.playback.sleepExpired", &[]));
                    guard.mark_session_dirty();
                }
            }

            let should_sync_party = tick_count
                .is_multiple_of(PARTY_HOST_HEARTBEAT_MS / TICK_INTERVAL_MS)
                && guard.is_playing;

            let save_sess = if let Some(since) = guard.session_dirty_since {
                now.duration_since(since) >= Duration::from_millis(SESSION_DEBOUNCE_MS)
            } else {
                guard.is_playing
                    && now.duration_since(guard.last_session_save)
                        >= Duration::from_millis(SESSION_PERIODIC_SAVE_MS)
            };
            let sess_to_save = if save_sess {
                guard.session_dirty = false;
                guard.session_dirty_since = None;
                guard.last_session_save = now;
                Some(guard.current_session(self.clock.as_ref()))
            } else {
                None
            };

            let save_sett = if let Some(since) = guard.settings_dirty_since {
                now.duration_since(since) >= Duration::from_millis(300)
            } else {
                false
            };
            let sett_pending = if save_sett {
                guard.settings_dirty = false;
                guard.settings_dirty_since = None;
                true
            } else {
                false
            };

            (
                tick_payload,
                sleep_expired,
                sleep_fade_factor,
                should_sync_party,
                sess_to_save,
                sett_pending,
            )
        };

        if let Some(factor) = sleep_fade_factor {
            self.native_engine.set_temp_volume_factor(factor);
        }
        if sleep_expired {
            self.native_engine.pause();
            self.emit_state();
            self.sync_system_integrations(true);
        } else if let Some(tick) = tick_payload {
            self.emit_tick(tick);
        }
        if should_sync_party {
            self.sync_host_party_if_active();
        }
        if let Some(session) = save_sess {
            let lib = Arc::clone(&self.deps.library);
            self.deps.rt_handle.spawn_blocking(move || {
                let _ = lib.save_playback_session(&session);
            });
        }
        if save_sett {
            self.persist_settings_async();
        }
    }

    pub fn snapshot(&self) -> PlaybackSnapshot {
        let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.snapshot_with_clock(self.clock.as_ref())
    }

    pub fn apply_settings_to(&self, settings: &mut DesktopSettings) {
        let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.apply_playback_settings_onto(settings);
    }

    pub fn sync_external_settings(&self, settings: &DesktopSettings) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        if settings.volume.is_finite() {
            guard.volume = f64::from(settings.volume.clamp(0.0, 1.0));
        }
        if settings.playback_rate.is_finite() {
            let safe =
                f64::from(settings.playback_rate).clamp(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE);
            guard.playback_rate = safe;
            guard.effective_playback_rate = safe;
            guard.listening_tracker.on_rate_change(now_unix_ms(), safe);
        }
        guard.eq_enabled = settings.eq_enabled;
        guard.eq_gains = clamp_eq_gains(settings.eq_gains);
        if settings.bass_boost_db.is_finite() {
            guard.bass_boost_db = settings.bass_boost_db.clamp(0.0, BASS_BOOST_MAX_DB);
        }
        guard.loudness_enabled = settings.loudness_enabled;
        guard.autoplay_enabled = settings.autoplay_enabled;
        guard.audio_quality = settings.audio_quality.clone();
        let quality_pref = AudioQualityPreference::from_setting_str(&settings.audio_quality);
        *self
            .audio_quality
            .write()
            .unwrap_or_else(|e| e.into_inner()) = quality_pref;
        self.native_engine.set_audio_quality(quality_pref);
        guard.queue_state.shuffle_enabled = settings.shuffle_enabled;
        guard.queue_state.repeat_mode = RepeatMode::from_setting_str(&settings.repeat_mode);
        drop(guard);
        self.emit_state();
    }

    pub fn set_window_visible(&self, visible: bool) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.window_visible = visible;
        drop(guard);
        self.native_engine.set_window_visible(visible);
        if !visible {
            // Hard-stop FFT computation immediately even if WebView2 teardown skips JS onDestroy.
            self.native_engine.set_fft_subscribed(false);
        } else {
            self.emit_state();
        }
    }

    pub fn sync_tray_now(&self) {
        self.sync_system_integrations(true);
    }

    fn emit_fft(&self, bars: &[u8; crate::audio::fft::BAR_COUNT]) {
        if let Some(app) = self
            .app_handle
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = app.emit("playback-fft", bars.as_slice());
        }
    }

    pub fn handle_native_engine_event(self: &Arc<Self>, ev: NativeEngineEvent) {
        match ev {
            NativeEngineEvent::Playing => {
                self.native_engine.sync_playing_gate(true);
                {
                    let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
                    guard.is_playing = true;
                    guard.stream_error = None;
                    guard.consecutive_failures = 0;
                    guard.circuit_breaker_tripped = false;
                    self.clock.set_playing(true, guard.effective_playback_rate);
                    if let Some(t) = guard.queue_state.current_track().cloned() {
                        let rate = guard.effective_playback_rate;
                        guard.listening_tracker.on_play(&t, now_unix_ms(), rate);
                    }
                }
                self.emit_state();
                self.sync_system_integrations(true);
                self.sync_host_party_if_active();
            }
            NativeEngineEvent::Paused => {
                self.native_engine.sync_playing_gate(false);
                {
                    let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
                    guard.is_playing = false;
                    self.clock.set_playing(false, guard.effective_playback_rate);
                    guard.listening_tracker.on_pause(now_unix_ms());
                    guard.mark_session_dirty();
                }
                self.emit_state();
                self.sync_system_integrations(true);
                self.sync_host_party_if_active();
            }
            NativeEngineEvent::Duration(d) => {
                if d.is_finite() && d > 0.0 {
                    self.clock.set_duration(d);
                    self.emit_state();
                    self.sync_system_integrations(true);
                }
            }
            NativeEngineEvent::Buffering(buffering) => {
                let mut changed = false;
                {
                    let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
                    if guard.loading_track != buffering {
                        guard.loading_track = buffering;
                        changed = true;
                    }
                }
                if changed {
                    self.emit_state();
                }
            }
            NativeEngineEvent::Ended => {
                self.native_engine.sync_playing_gate(false);
                self.handle_track_ended();
            }
            NativeEngineEvent::Error(msg) => {
                self.native_engine.sync_playing_gate(false);
                self.handle_renderer_error(Some(msg));
            }
            NativeEngineEvent::Recovered403 {
                container,
                gap_ms,
                fell_back_to_aac,
                ..
            } => {
                self.deps.diagnostics.log(
                    "native_audio",
                    &format!(
                        "Stream recovered from 403 ({container}, {gap_ms} ms, fallback_aac={fell_back_to_aac})"
                    ),
                );
            }
            NativeEngineEvent::DeviceHotSwapped {
                sample_rate,
                channels,
                reason,
            } => {
                self.deps.diagnostics.log(
                    "native_audio",
                    &format!(
                        "Output device hot-swapped ({reason}): {sample_rate} Hz / {channels} ch"
                    ),
                );
            }
            NativeEngineEvent::FirstFrameReady { .. } => {}
        }
    }

    fn emit_state(&self) {
        let snap = self.snapshot();
        if let Some(app) = self
            .app_handle
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = app.emit("playback-state", &snap);
        }
    }

    fn emit_tick(&self, tick: PlaybackTick) {
        if let Some(app) = self
            .app_handle
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            let _ = app.emit("playback-tick", &tick);
        }
    }

    fn split_rates(user_rate: f64, effective_rate: f64) -> (f64, f64) {
        let u = if user_rate.is_finite() {
            user_rate.clamp(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)
        } else {
            1.0
        };
        let e = if effective_rate.is_finite() {
            effective_rate.clamp(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)
        } else {
            u
        };
        let micro = (e / u).clamp(0.95, 1.05);
        (u, micro)
    }

    fn apply_native_rate(&self, effective_rate: f64) {
        let user_rate = self
            .inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .playback_rate;
        let (u, micro) = Self::split_rates(user_rate, effective_rate);
        self.native_engine.set_rates(u, micro);
    }

    fn apply_native_dsp(
        &self,
        eq_enabled: bool,
        eq_gains: [f32; 5],
        bass_boost_db: f32,
        loudness_enabled: bool,
    ) {
        let (loudness_db, recommended_gain_db) = {
            let g = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            (g.loudness_db, g.recommended_gain_db)
        };
        self.native_engine.set_dsp(NativeDspSettings {
            eq_enabled,
            eq_gains,
            bass_boost_db,
            loudness_enabled,
            loudness_db,
            recommended_gain_db,
        });
    }

    fn persist_settings_async(&self) {
        let lib = Arc::clone(&self.deps.library);
        let overlay = {
            let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let mut s = DesktopSettings::default();
            guard.apply_playback_settings_onto(&mut s);
            s
        };
        self.deps.rt_handle.spawn_blocking(move || {
            let mut current = lib.get_desktop_settings().unwrap_or_default();
            current.loudness_enabled = overlay.loudness_enabled;
            current.eq_enabled = overlay.eq_enabled;
            current.eq_gains = overlay.eq_gains;
            current.bass_boost_db = overlay.bass_boost_db;
            current.volume = overlay.volume;
            current.audio_quality = overlay.audio_quality;
            current.shuffle_enabled = overlay.shuffle_enabled;
            current.repeat_mode = overlay.repeat_mode;
            current.autoplay_enabled = overlay.autoplay_enabled;
            current.playback_rate = overlay.playback_rate;
            let _ = lib.save_desktop_settings(&current);
        });
    }

    fn sync_system_integrations(&self, immediate: bool) {
        let (track, playing, pos_s, dur_s, tripped) = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if !immediate && guard.last_smtc_sync.elapsed() < Duration::from_millis(180) {
                return;
            }
            guard.last_smtc_sync = Instant::now();
            let track = guard.queue_state.current_track().cloned();
            let dur = {
                let d = self.clock.duration_seconds();
                if d > 0.0 {
                    d
                } else {
                    track
                        .as_ref()
                        .map(|t| t.duration_seconds as f64)
                        .unwrap_or(0.0)
                }
            };
            (
                track,
                guard.is_playing,
                self.clock.position_seconds(),
                dur,
                guard.circuit_breaker_tripped,
            )
        };

        let (title, artist, album) = match &track {
            Some(t) => (t.title.as_str(), t.artist.as_str(), t.album.as_str()),
            None => ("", "", ""),
        };
        let (dur_opt, pos_opt) = sanitize_smtc_timing(dur_s, pos_s);
        self.deps.smtc.set_metadata(title, artist, album, dur_opt);
        self.deps.smtc.set_playback(playing, pos_opt);

        if let Some(app) = self
            .app_handle
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            if tripped {
                self.deps.tray.update_playback(
                    app,
                    &self.deps.tray.stopped_title(),
                    "Stave",
                    false,
                );
            } else {
                self.deps.tray.update_playback(app, title, artist, playing);
            }
        }

        self.deps
            .discord_rpc
            .update(if playing && !title.trim().is_empty() {
                Some(DiscordActivity {
                    title: title.to_string(),
                    artist: artist.to_string(),
                    album: album.to_string(),
                    playing,
                    duration_seconds: dur_opt.unwrap_or(0),
                    position_seconds: pos_opt.unwrap_or(0),
                })
            } else {
                None
            });
    }

    fn flush_listening_event_async(&self, ended_naturally: bool, is_error_skip: bool) {
        if is_error_skip {
            self.error_skip_count_for_tests
                .fetch_add(1, Ordering::Relaxed);
        }
        let payload = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.listening_tracker.flush(
                now_unix_ms(),
                self.clock.duration_seconds(),
                ended_naturally,
                is_error_skip,
            )
        };
        if let Some((track, listened_seconds, kind, meta)) = payload {
            let clean = sanitize_track_for_persistence(track);
            let lib = Arc::clone(&self.deps.library);
            self.deps.rt_handle.spawn_blocking(move || {
                let _ = lib.record_listening_event_with_meta(&clean, listened_seconds, kind, &meta);
            });
        }
    }

    async fn resolve_stream_internal(
        &self,
        track: &Track,
        record_play: bool,
    ) -> Result<ResolvedStreamInfo, String> {
        let clean_track = sanitize_track_for_persistence(track.clone());
        let duration_hint_s =
            (clean_track.duration_seconds > 0).then_some(clean_track.duration_seconds as f64);

        if clean_track.id.starts_with("local_") {
            let lib = Arc::clone(&self.deps.library);
            let diag = Arc::clone(&self.deps.diagnostics);
            let track_for_db = clean_track.clone();
            let (file_path, folder_root, replaygain_db, recommended_gain_db) =
                tokio::task::spawn_blocking(move || {
                    let (file_path, folder_root) = lib
                        .resolve_local_file_with_folder(&track_for_db.id)
                        .map_err(|e| redact_sensitive_data(&e.to_string()))?
                        .ok_or_else(|| "local track not found".to_string())?;
                    if !crate::proxy::is_valid_local_audio_path(&file_path, &folder_root) {
                        return Err("local audio file is missing on disk".to_string());
                    }
                    let rg = lib
                        .resolve_local_replaygain(&track_for_db.id)
                        .map_err(|e| redact_sensitive_data(&e.to_string()))?;
                    let rec = compute_replaygain_db(rg);
                    if record_play {
                        if let Err(err) = lib.record_play(&track_for_db) {
                            diag.log("library", &format!("Failed to record local play: {err}"));
                        }
                    }
                    Ok::<_, String>((file_path, folder_root, rg, rec))
                })
                .await
                .map_err(|e| {
                    redact_sensitive_data(&format!("local stream lookup failed: {e}"))
                })??;
            let native_source = Some(NativeTrackSource::LocalFile {
                path: PathBuf::from(file_path),
                root_dir: PathBuf::from(folder_root),
                track_id: clean_track.id.clone(),
                duration_hint_s,
                loudness_db: replaygain_db,
                recommended_gain_db,
            });
            return Ok(ResolvedStreamInfo {
                track_key: clean_track.id,
                source: "local".to_string(),
                loudness_db: replaygain_db,
                recommended_gain_db,
                native_source,
                used_prefetch: false,
            });
        }

        // Offline downloaded fast-path.
        {
            let lib = Arc::clone(&self.deps.library);
            let downloads_dir = self.deps.downloads.downloads_dir().to_path_buf();
            let dl_root = downloads_dir.clone();
            let track_id = clean_track.id.clone();
            let track_for_db = clean_track.clone();
            let diag = Arc::clone(&self.deps.diagnostics);
            let hit = tokio::task::spawn_blocking(move || {
                let entry = lib.get_downloaded_track(&track_id).ok().flatten()?;
                let candidate = downloads_dir.join(&entry.file_path);
                let canon = ensure_contained_non_symlink(&candidate, &downloads_dir)?;
                if record_play {
                    if let Err(err) = lib.record_play(&track_for_db) {
                        diag.log(
                            "library",
                            &format!("Failed to record downloaded play: {err}"),
                        );
                    }
                }
                Some((entry, canon))
            })
            .await
            .ok()
            .flatten();
            if let Some((_entry, canon_path)) = hit {
                let native_source = Some(NativeTrackSource::LocalFile {
                    path: canon_path,
                    root_dir: dl_root,
                    track_id: clean_track.id.clone(),
                    duration_hint_s,
                    loudness_db: None,
                    recommended_gain_db: 0.0,
                });
                return Ok(ResolvedStreamInfo {
                    track_key: clean_track.id,
                    source: "downloaded".to_string(),
                    loudness_db: None,
                    recommended_gain_db: 0.0,
                    native_source,
                    used_prefetch: false,
                });
            }
        }

        let quality = self.audio_quality();
        let stream = self
            .deps
            .resolver
            .resolve_stream_with_quality(&clean_track, &[], quality)
            .await
            .map_err(|e| redact_sensitive_data(&e.to_string()))?;
        let recommended_gain_db = compute_loudness_gain_db(stream.loudness_db);
        let source = stream_source_label(stream.source).to_string();
        let loudness_db = stream.loudness_db;

        if record_play {
            let lib = Arc::clone(&self.deps.library);
            let diag = Arc::clone(&self.deps.diagnostics);
            let track_for_db = clean_track.clone();
            let _ = tokio::task::spawn_blocking(move || {
                if let Err(err) = lib.record_play(&track_for_db) {
                    diag.log("library", &format!("Failed to record play: {err}"));
                }
            })
            .await;
        }

        let track_key = clean_track.id.clone();
        let native_source = Some(NativeTrackSource::RemoteStream {
            track: clean_track,
            stream,
            duration_hint_s,
            recommended_gain_db,
        });
        Ok(ResolvedStreamInfo {
            track_key,
            source,
            loudness_db,
            recommended_gain_db,
            native_source,
            used_prefetch: false,
        })
    }

    fn spawn_prepare_and_start(
        self: &Arc<Self>,
        track: Track,
        resume_at_s: f64,
        is_recovery: bool,
    ) {
        let ctrl = Arc::clone(self);
        self.deps.rt_handle.spawn(async move {
            ctrl.prepare_and_start_track(track, resume_at_s, is_recovery)
                .await;
        });
    }

    async fn prepare_and_start_track(
        self: &Arc<Self>,
        track: Track,
        resume_at_s: f64,
        is_recovery: bool,
    ) {
        let (seq, flush_prev, cached_prefetch) = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.play_seq = guard.play_seq.saturating_add(1);
            let seq = guard.play_seq;
            guard.loading_track = true;
            guard.in_recovery = is_recovery;
            guard.stream_loaded_for_attempt = false;
            guard.stream_error = if is_recovery {
                Some(encode_i18n_msg("rust.playback.recovering", &[]))
            } else {
                None
            };

            let mut flush_prev = None;
            let mut cached_prefetch = None;
            if !is_recovery {
                if guard.listening_tracker.track.is_some() {
                    flush_prev = guard.listening_tracker.flush(
                        now_unix_ms(),
                        self.clock.duration_seconds(),
                        false,
                        false,
                    );
                }
                guard.listening_tracker.start_track(&track);
                guard.loudness_db = None;
                guard.recommended_gain_db = 0.0;
                guard.active_track_key = None;
                guard.active_stream_source = None;
                guard.stream_recovery_attempts = 0;
                guard.pending_resume_seconds = (resume_at_s > 0.0).then_some(resume_at_s);
                self.clock
                    .reset_for_track(track.duration_seconds as f64, resume_at_s);

                if let Some(entry) = guard.prefetched.remove(&track.id) {
                    if is_prefetch_fresh(entry.fetched_at.elapsed().as_millis() as u64) {
                        cached_prefetch = Some(entry);
                    }
                }
            } else {
                guard.prefetched.remove(&track.id);
                guard.pending_resume_seconds = (resume_at_s > 0.0).then_some(resume_at_s);
            }
            (seq, flush_prev, cached_prefetch)
        };
        self.emit_state();

        if let Some((prev_track, secs, kind, meta)) = flush_prev {
            let lib = Arc::clone(&self.deps.library);
            self.deps.rt_handle.spawn_blocking(move || {
                let _ = lib.record_listening_event_with_meta(&prev_track, secs, kind, &meta);
            });
        }

        let resolved_res = if let Some(entry) = cached_prefetch {
            Ok(ResolvedStreamInfo {
                track_key: entry.track_key,
                source: entry.source,
                loudness_db: entry.loudness_db,
                recommended_gain_db: entry.recommended_gain_db,
                native_source: entry.native_source,
                used_prefetch: true,
            })
        } else {
            self.resolve_stream_internal(&track, true).await
        };

        match resolved_res {
            Ok(info) => {
                let mut should_record_play = false;
                let (resume_target, dsp_cfg, user_rate, micro_ratio, volume, temp_factor) = {
                    let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
                    if guard.play_seq != seq {
                        return;
                    }
                    guard.active_track_key = Some(info.track_key.clone());
                    guard.active_stream_source = Some(info.source.clone());
                    let is_party = self.deps.party.get_state().is_connected;
                    guard
                        .listening_tracker
                        .set_context(Some(info.source.clone()), is_party);
                    guard.loudness_db = info.loudness_db;
                    guard.recommended_gain_db = info.recommended_gain_db;
                    guard.stream_loaded_for_attempt = true;
                    guard.in_recovery = false;
                    guard.loading_track = false;
                    guard.stream_error = None;
                    guard.last_error = None;
                    guard.mark_session_dirty();
                    if !is_recovery && info.used_prefetch {
                        should_record_play = true;
                    }
                    let (u_rate, m_ratio) =
                        Self::split_rates(guard.playback_rate, guard.effective_playback_rate);
                    let dsp_cfg = NativeDspSettings {
                        eq_enabled: guard.eq_enabled,
                        eq_gains: guard.eq_gains,
                        bass_boost_db: guard.bass_boost_db,
                        loudness_enabled: guard.loudness_enabled,
                        loudness_db: info.loudness_db,
                        recommended_gain_db: info.recommended_gain_db,
                    };
                    (
                        guard.pending_resume_seconds.take(),
                        dsp_cfg,
                        u_rate,
                        m_ratio,
                        guard.volume,
                        guard.temp_volume_factor,
                    )
                };

                if let Some(native_src) = info.native_source {
                    self.native_engine.load(
                        native_src,
                        resume_target.unwrap_or(0.0),
                        true,
                        dsp_cfg,
                        user_rate,
                        micro_ratio,
                        volume,
                        temp_factor,
                    );
                }

                if !is_recovery {
                    if should_record_play {
                        let lib = Arc::clone(&self.deps.library);
                        let clean = sanitize_track_for_persistence(track);
                        let _ = tokio::task::spawn_blocking(move || {
                            let _ = lib.record_play(&clean);
                        })
                        .await;
                    }
                    let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
                    guard.library_revision = guard.library_revision.saturating_add(1);
                }
                self.emit_state();
                self.sync_system_integrations(true);
            }
            Err(err) => {
                let action = {
                    let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
                    if guard.play_seq != seq {
                        return;
                    }
                    guard.loading_track = false;
                    guard.in_recovery = false;
                    guard.pending_resume_seconds = None;
                    guard.is_playing = false;
                    self.clock.set_playing(false, guard.effective_playback_rate);
                    let msg = if is_recovery {
                        encode_i18n_msg("rust.playback.recoveryFailed", &[])
                    } else {
                        encode_i18n_msg("rust.playback.startFailed", &[])
                    };
                    guard.stream_error = Some(msg);
                    guard.last_error = Some(redact_sensitive_data(&err));
                    guard.consecutive_failures = guard.consecutive_failures.saturating_add(1);
                    let tripped = guard.consecutive_failures >= CIRCUIT_BREAKER_THRESHOLD;
                    if tripped {
                        guard.circuit_breaker_tripped = true;
                        let cb_msg = encode_i18n_msg("rust.playback.circuitBreakerTripped", &[]);
                        guard.stream_error = Some(cb_msg.clone());
                        guard.set_toast(cb_msg);
                        None
                    } else if !guard.window_visible {
                        let next_idx = guard.queue_state.resolve_next_index(NextReason::Auto);
                        (next_idx >= 0).then_some(next_idx)
                    } else {
                        None
                    }
                };

                // Error skips MUST never count as user skips in listening stats.
                self.flush_listening_event_async(false, true);
                self.emit_state();
                self.sync_system_integrations(true);

                if let Some(next_idx) = action {
                    self.play_at(next_idx);
                }
            }
        }
    }

    pub fn play_track(self: &Arc<Self>, track: Track, source_queue: Vec<Track>) {
        self.play_track_with_resume(track, source_queue, 0.0);
    }

    pub fn play_track_with_resume(
        self: &Arc<Self>,
        track: Track,
        source_queue: Vec<Track>,
        resume_at_s: f64,
    ) {
        let selected = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.prefetched.clear();
            guard.pending_restore_position = None;
            guard.consecutive_failures = 0;
            guard.circuit_breaker_tripped = false;

            let mut deduped = Vec::with_capacity(source_queue.len() + 1);
            let mut seen = std::collections::HashSet::new();
            for item in source_queue {
                if seen.insert(item.id.clone()) {
                    deduped.push(item);
                }
            }
            if seen.insert(track.id.clone()) {
                deduped.insert(0, track.clone());
            }
            let idx = deduped.iter().position(|t| t.id == track.id).unwrap_or(0) as i32;
            guard.queue_state.queue = deduped;
            guard.queue_state.current_index = idx;
            if guard.queue_state.shuffle_enabled {
                guard.queue_state.rebuild_shuffle();
            } else {
                guard.queue_state.set_linear_order();
            }
            guard.mark_session_dirty();
            guard.queue_state.current_track().cloned()
        };
        if let Some(t) = selected {
            self.emit_state();
            self.spawn_prepare_and_start(t, resume_at_s.max(0.0), false);
        }
    }

    pub fn play_at(self: &Arc<Self>, index: i32) {
        let selected = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if index < 0 || (index as usize) >= guard.queue_state.queue.len() {
                return;
            }
            guard.pending_restore_position = None;
            guard.queue_state.current_index = index;
            if guard.queue_state.shuffle_enabled {
                if let Some(pos) = guard
                    .queue_state
                    .shuffle_order
                    .iter()
                    .position(|&x| x == index)
                {
                    guard.queue_state.shuffle_cursor = pos as i32;
                } else {
                    guard.queue_state.rebuild_shuffle();
                }
            } else {
                guard.queue_state.shuffle_cursor = index;
            }
            guard.mark_session_dirty();
            guard.queue_state.current_track().cloned()
        };
        if let Some(t) = selected {
            self.emit_state();
            self.spawn_prepare_and_start(t, 0.0, false);
        }
    }

    pub fn toggle_play(self: &Arc<Self>) {
        enum ToggleAction {
            None,
            StartFirst,
            Prepare(Box<Track>, f64),
        }
        let action = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            match guard.queue_state.current_track().cloned() {
                None => {
                    if !guard.queue_state.queue.is_empty() && !guard.loading_track {
                        guard.consecutive_failures = 0;
                        guard.circuit_breaker_tripped = false;
                        ToggleAction::StartFirst
                    } else {
                        ToggleAction::None
                    }
                }
                Some(track) => {
                    if guard.loading_track {
                        ToggleAction::None
                    } else if guard.active_track_key.is_none() {
                        let resume = guard
                            .pending_restore_position
                            .take()
                            .filter(|&p| p > 1.0)
                            .unwrap_or(0.0);
                        guard.consecutive_failures = 0;
                        guard.circuit_breaker_tripped = false;
                        ToggleAction::Prepare(Box::new(track), resume)
                    } else if guard.is_playing {
                        self.native_engine.pause();
                        ToggleAction::None
                    } else {
                        guard.consecutive_failures = 0;
                        guard.circuit_breaker_tripped = false;
                        self.native_engine.play();
                        ToggleAction::None
                    }
                }
            }
        };
        match action {
            ToggleAction::Prepare(t, resume) => self.spawn_prepare_and_start(*t, resume, false),
            ToggleAction::StartFirst => self.play_at(0),
            ToggleAction::None => {}
        }
    }

    pub fn play(self: &Arc<Self>) {
        let action = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let Some(track) = guard.queue_state.current_track().cloned() else {
                if !guard.queue_state.queue.is_empty() && !guard.loading_track {
                    drop(guard);
                    self.play_at(0);
                }
                return;
            };
            if guard.loading_track {
                return;
            }
            if guard.active_track_key.is_none() {
                let resume = guard
                    .pending_restore_position
                    .take()
                    .filter(|&p| p > 1.0)
                    .unwrap_or(0.0);
                Some((track, resume))
            } else {
                self.native_engine.play();
                None
            }
        };
        if let Some((t, resume)) = action {
            self.spawn_prepare_and_start(t, resume, false);
        }
    }

    pub fn pause(&self) {
        self.native_engine.pause();
    }

    pub fn stop(&self) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.is_playing = false;
            self.clock.set_playing(false, guard.effective_playback_rate);
            self.clock.seek_optimistic(0.0);
            guard.listening_tracker.on_pause(now_unix_ms());
        }
        self.native_engine.stop();
        self.emit_state();
        self.sync_system_integrations(true);
    }

    pub fn prev(self: &Arc<Self>) {
        let action = {
            let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard
                .queue_state
                .resolve_prev_action(self.clock.position_seconds())
        };
        match action {
            PrevAction::SeekZero { .. } => self.seek(0.0),
            PrevAction::PlayIndex { target_index } => self.play_at(target_index),
            PrevAction::None => {}
        }
    }

    pub fn next(self: &Arc<Self>) {
        let next_idx = {
            let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.queue_state.resolve_next_index(NextReason::Manual)
        };
        if next_idx >= 0 {
            self.play_at(next_idx);
        }
    }

    pub fn seek(&self, seconds: f64) {
        if !seconds.is_finite() {
            return;
        }
        let clamped = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let dur = self.clock.duration_seconds();
            let max = if dur > 0.0 { dur } else { seconds.max(0.0) };
            let c = seconds.clamp(0.0, max);
            if guard.active_track_key.is_none() && guard.queue_state.current_track().is_some() {
                guard.pending_restore_position = Some(c);
                self.clock.seek_optimistic(c);
                guard.mark_session_dirty();
                None
            } else {
                self.clock.seek_optimistic(c);
                guard.mark_session_dirty();
                Some(c)
            }
        };
        if let Some(c) = clamped {
            self.native_engine.seek(c);
        }
        self.emit_state();
        self.sync_system_integrations(false);
    }

    pub fn set_volume(&self, volume: f64) {
        let clamped = if volume.is_finite() {
            volume.clamp(0.0, 1.0)
        } else {
            return;
        };
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if clamped > 0.0 {
                guard.last_non_zero_volume = clamped;
            }
            guard.volume = clamped;
            guard.mark_settings_dirty();
        }
        self.native_engine.set_volume(clamped);
        self.emit_state();
    }

    pub fn toggle_mute(&self) {
        let target = {
            let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.volume > 0.0 {
                0.0
            } else if guard.last_non_zero_volume > 0.0 {
                guard.last_non_zero_volume
            } else {
                0.85
            }
        };
        self.set_volume(target);
    }

    pub fn toggle_shuffle(&self) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.queue_state.shuffle_enabled = !guard.queue_state.shuffle_enabled;
            if guard.queue_state.shuffle_enabled && !guard.queue_state.queue.is_empty() {
                guard.queue_state.rebuild_shuffle();
            } else {
                guard.queue_state.set_linear_order();
            }
            let msg = if guard.queue_state.shuffle_enabled {
                encode_i18n_msg("rust.playback.shuffleOn", &[])
            } else {
                encode_i18n_msg("rust.playback.shuffleOff", &[])
            };
            guard.set_toast(msg);
        }
        self.persist_settings_async();
        self.emit_state();
    }

    pub fn cycle_repeat(&self) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.queue_state.repeat_mode = guard.queue_state.repeat_mode.cycle();
            let msg = match guard.queue_state.repeat_mode {
                RepeatMode::All => encode_i18n_msg("rust.playback.repeatAll", &[]),
                RepeatMode::One => encode_i18n_msg("rust.playback.repeatOne", &[]),
                RepeatMode::Off => encode_i18n_msg("rust.playback.repeatOff", &[]),
            };
            guard.set_toast(msg);
        }
        self.persist_settings_async();
        self.emit_state();
    }

    pub fn play_next(&self, track: Track) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.queue_state = guard.queue_state.insert_play_next(track);
            guard.mark_session_dirty();
            guard.set_toast(encode_i18n_msg("rust.playback.playNext", &[]));
        }
        self.emit_state();
    }

    pub fn add_to_queue(&self, track: Track) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.queue_state = guard.queue_state.append_to_queue(track);
            guard.mark_session_dirty();
            guard.set_toast(encode_i18n_msg("rust.playback.addedToQueue", &[]));
        }
        self.emit_state();
    }

    pub fn move_queue_item(&self, from_index: i32, to_index: i32) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.queue_state = guard.queue_state.move_item(from_index, to_index);
            guard.mark_session_dirty();
        }
        self.emit_state();
    }

    pub fn remove_queue_item(self: &Arc<Self>, index: i32) {
        let fallback_to_play = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let prev_idx = guard.queue_state.current_index;
            let (next_state, removed_current) = guard.queue_state.remove_item(index);
            guard.queue_state = next_state;
            guard.mark_session_dirty();
            if removed_current {
                guard.prefetched.clear();
                if !guard.queue_state.queue.is_empty() {
                    Some(QueueState::remove_fallback_index(
                        prev_idx,
                        guard.queue_state.queue.len(),
                    ))
                } else {
                    guard.active_track_key = None;
                    guard.is_playing = false;
                    self.clock.reset_for_track(0.0, 0.0);
                    self.native_engine.pause();
                    None
                }
            } else {
                None
            }
        };
        if let Some(fb) = fallback_to_play {
            self.play_at(fb);
        } else {
            self.emit_state();
        }
    }

    pub fn clear_upcoming(&self) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.prefetched.clear();
            guard.queue_state = guard.queue_state.clear_upcoming();
            guard.mark_session_dirty();
            guard.set_toast(encode_i18n_msg("rust.playback.queueCleared", &[]));
        }
        self.emit_state();
    }

    pub fn seed_queue_if_empty(&self, tracks: Vec<Track>) {
        let mut changed = false;
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.queue_state.current_track().is_none() && !tracks.is_empty() {
                guard.queue_state.queue = tracks;
                guard.queue_state.set_linear_order();
                changed = true;
            }
        }
        if changed {
            self.emit_state();
        }
    }

    pub fn retry_stream(self: &Arc<Self>) {
        let target = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.stream_recovery_attempts = 0;
            guard.consecutive_failures = 0;
            guard.circuit_breaker_tripped = false;
            guard.in_recovery = false;
            guard
                .queue_state
                .current_track()
                .cloned()
                .map(|t| (t, self.clock.position_seconds()))
        };
        if let Some((t, pos)) = target {
            self.spawn_prepare_and_start(t, pos, false);
        }
    }

    pub fn set_playback_rate(&self, rate: f64) {
        if !rate.is_finite() {
            return;
        }
        let safe = (rate.clamp(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE) * 100.0).round() / 100.0;
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.playback_rate = safe;
            guard.effective_playback_rate = safe;
            guard.listening_tracker.on_rate_change(now_unix_ms(), safe);
            self.clock.set_rate(safe);
            guard.mark_settings_dirty();
            guard.set_toast(encode_i18n_msg(
                "rust.playback.speedSet",
                &[("rate", safe.to_string())],
            ));
        }
        self.apply_native_rate(safe);
        self.emit_state();
    }

    pub fn cycle_speed(&self) {
        let current = self
            .inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .playback_rate;
        let idx = SPEED_PRESETS
            .iter()
            .position(|&p| (p - current).abs() < 0.01)
            .unwrap_or(2);
        let next = SPEED_PRESETS[(idx + 1) % SPEED_PRESETS.len()];
        self.set_playback_rate(next);
    }

    pub fn set_eq(&self, enabled: bool, gains: [f32; 5], bass_boost_db: f32) {
        let clamped_gains = clamp_eq_gains(gains);
        let clamped_bass = if bass_boost_db.is_finite() {
            bass_boost_db.clamp(0.0, BASS_BOOST_MAX_DB)
        } else {
            0.0
        };
        let loudness_enabled = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.eq_enabled = enabled;
            guard.eq_gains = clamped_gains;
            guard.bass_boost_db = clamped_bass;
            guard.mark_settings_dirty();
            guard.loudness_enabled
        };
        self.apply_native_dsp(enabled, clamped_gains, clamped_bass, loudness_enabled);
        self.emit_state();
    }

    pub fn set_loudness(&self, enabled: bool) {
        let (eq_enabled, eq_gains, bass_boost_db) = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.loudness_enabled = enabled;
            (guard.eq_enabled, guard.eq_gains, guard.bass_boost_db)
        };
        self.apply_native_dsp(eq_enabled, eq_gains, bass_boost_db, enabled);
        self.persist_settings_async();
        self.emit_state();
    }

    pub fn set_autoplay(&self, enabled: bool) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.autoplay_enabled = enabled;
            guard.set_toast(if enabled {
                encode_i18n_msg("rust.playback.autoplayOn", &[])
            } else {
                encode_i18n_msg("rust.playback.autoplayOff", &[])
            });
        }
        self.persist_settings_async();
        self.emit_state();
    }

    pub fn set_audio_quality(&self, quality: String) {
        let trimmed = quality.trim();
        let clean = match trimmed {
            "high" | "medium" | "auto" => trimmed,
            _ => "auto",
        };
        let toast_key = match clean {
            "high" => "rust.playback.qualityHigh",
            "medium" => "rust.playback.qualityMedium",
            _ => "rust.playback.qualityAuto",
        };
        let quality_pref = AudioQualityPreference::from_setting_str(clean);
        *self
            .audio_quality
            .write()
            .unwrap_or_else(|e| e.into_inner()) = quality_pref;
        self.native_engine.set_audio_quality(quality_pref);
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.audio_quality = clean.to_string();
            guard.prefetched.clear();
            guard.set_toast(encode_i18n_msg(toast_key, &[]));
        }
        self.persist_settings_async();
        self.emit_state();
    }

    pub fn set_sleep_timer(&self, mode: SleepTimerMode, minutes: Option<u32>) {
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            guard.temp_volume_factor = 1.0;
            match mode {
                SleepTimerMode::Off => {
                    guard.sleep_timer = SleepTimerState::off();
                    guard.set_toast(encode_i18n_msg("rust.playback.sleepCancelled", &[]));
                }
                SleepTimerMode::Duration => {
                    let st = SleepTimerState::start_duration(minutes.unwrap_or(15));
                    guard.sleep_timer = st;
                    guard.set_toast(encode_i18n_msg(
                        "rust.playback.sleepDurationSet",
                        &[("minutes", st.selected_minutes.unwrap_or(15).to_string())],
                    ));
                }
                SleepTimerMode::EndOfTrack => {
                    guard.sleep_timer = SleepTimerState::start_end_of_track();
                    guard.set_toast(encode_i18n_msg("rust.playback.sleepEndOfTrackSet", &[]));
                }
            }
        }
        self.native_engine.set_temp_volume_factor(1.0);
        self.emit_state();
    }

    pub fn start_radio(self: &Arc<Self>, seed_track: Track) {
        let ctrl = Arc::clone(self);
        self.deps.rt_handle.spawn(async move {
            let (seq, same_active, exclude_ids) = {
                let mut guard = ctrl.inner.lock().unwrap_or_else(|e| e.into_inner());
                guard.autoplay_seq = guard.autoplay_seq.saturating_add(1);
                guard.autoplay_loading = true;
                let same_active = guard
                    .queue_state
                    .current_track()
                    .is_some_and(|t| t.id == seed_track.id)
                    && guard.is_playing;
                let exclude: Vec<String> = if same_active {
                    guard
                        .queue_state
                        .queue
                        .iter()
                        .map(|t| t.id.clone())
                        .collect()
                } else {
                    vec![seed_track.id.clone()]
                };
                (guard.autoplay_seq, same_active, exclude)
            };
            ctrl.emit_state();

            if !same_active {
                ctrl.play_track(seed_track.clone(), vec![seed_track.clone()]);
            }

            let res = ctrl.deps.catalog.fetch_track_radio(&seed_track, 30).await;
            let exclude_set: std::collections::HashSet<String> = exclude_ids.into_iter().collect();
            {
                let mut guard = ctrl.inner.lock().unwrap_or_else(|e| e.into_inner());
                if guard.autoplay_seq != seq {
                    return;
                }
                guard.autoplay_loading = false;
                match res {
                    Ok(list) => {
                        let filtered: Vec<Track> = list
                            .into_iter()
                            .filter(|t| t.id != seed_track.id && !exclude_set.contains(&t.id))
                            .take(18)
                            .collect();
                        if filtered.is_empty() {
                            guard.set_toast(encode_i18n_msg("rust.playback.radioNoSimilar", &[]));
                        } else if same_active {
                            let existing: std::collections::HashSet<String> = guard
                                .queue_state
                                .queue
                                .iter()
                                .map(|t| t.id.clone())
                                .collect();
                            let fresh: Vec<Track> = filtered
                                .into_iter()
                                .filter(|t| !existing.contains(&t.id))
                                .collect();
                            let count = fresh.len();
                            for t in fresh.into_iter().rev() {
                                guard.queue_state = guard.queue_state.insert_play_next(t);
                            }
                            guard.mark_session_dirty();
                            guard.set_toast(encode_i18n_msg(
                                "rust.playback.radioStartedQueued",
                                &[("count", count.to_string())],
                            ));
                        } else {
                            let added = guard.queue_state.append_unique_tracks(filtered);
                            guard.mark_session_dirty();
                            guard.set_toast(if added > 0 {
                                encode_i18n_msg(
                                    "rust.playback.radioStartedAdded",
                                    &[("count", added.to_string())],
                                )
                            } else {
                                encode_i18n_msg("rust.playback.radioNoSimilar", &[])
                            });
                        }
                    }
                    Err(_) => {
                        guard.set_toast(encode_i18n_msg("rust.playback.radioStartFailed", &[]));
                    }
                }
            }
            ctrl.emit_state();
        });
    }

    fn spawn_autoplay_continue(self: &Arc<Self>, seed_track: Track) {
        let ctrl = Arc::clone(self);
        self.deps.rt_handle.spawn(async move {
            let (seq, exclude_ids, start_index) = {
                let mut guard = ctrl.inner.lock().unwrap_or_else(|e| e.into_inner());
                guard.autoplay_seq = guard.autoplay_seq.saturating_add(1);
                guard.autoplay_loading = true;
                (
                    guard.autoplay_seq,
                    guard
                        .queue_state
                        .queue
                        .iter()
                        .map(|t| t.id.clone())
                        .collect::<Vec<_>>(),
                    guard.queue_state.queue.len() as i32,
                )
            };
            ctrl.emit_state();

            let res = ctrl.deps.catalog.fetch_track_radio(&seed_track, 30).await;
            let exclude_set: std::collections::HashSet<String> = exclude_ids.into_iter().collect();
            let advance_to = {
                let mut guard = ctrl.inner.lock().unwrap_or_else(|e| e.into_inner());
                if guard.autoplay_seq != seq {
                    return;
                }
                guard.autoplay_loading = false;
                match res {
                    Ok(list) => {
                        let filtered: Vec<Track> = list
                            .into_iter()
                            .filter(|t| t.id != seed_track.id && !exclude_set.contains(&t.id))
                            .take(15)
                            .collect();
                        let added = guard.queue_state.append_unique_tracks(filtered);
                        if added > 0 {
                            guard.mark_session_dirty();
                            guard.set_toast(encode_i18n_msg(
                                "rust.playback.autoplayAdded",
                                &[("count", added.to_string())],
                            ));
                            Some(start_index)
                        } else {
                            guard.is_playing = false;
                            ctrl.clock.set_playing(false, guard.effective_playback_rate);
                            guard.mark_session_dirty();
                            None
                        }
                    }
                    Err(_) => {
                        guard.is_playing = false;
                        ctrl.clock.set_playing(false, guard.effective_playback_rate);
                        guard.mark_session_dirty();
                        None
                    }
                }
            };
            ctrl.emit_state();
            if let Some(idx) = advance_to {
                ctrl.play_at(idx);
            } else {
                ctrl.sync_system_integrations(true);
            }
        });
    }

    fn maybe_prefetch_next(self: &Arc<Self>) {
        let target = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let next_idx = guard.queue_state.resolve_next_index(NextReason::Auto);
            let dur = self.clock.duration_seconds();
            let pos = self.clock.position_seconds();
            if !should_prefetch_next(
                guard.is_playing,
                guard.queue_state.repeat_mode,
                dur,
                pos,
                guard.queue_state.current_index,
                next_idx,
            ) {
                return;
            }
            let Some(next_track) = usize::try_from(next_idx)
                .ok()
                .and_then(|i| guard.queue_state.queue.get(i))
                .cloned()
            else {
                return;
            };
            if let Some(existing) = guard.prefetched.get(&next_track.id) {
                if is_prefetch_fresh(existing.fetched_at.elapsed().as_millis() as u64) {
                    return;
                }
            }
            if guard.prefetch_in_flight.as_deref() == Some(next_track.id.as_str()) {
                return;
            }
            guard.prefetch_in_flight = Some(next_track.id.clone());
            next_track
        };

        let ctrl = Arc::clone(self);
        self.deps.rt_handle.spawn(async move {
            let res = ctrl.resolve_stream_internal(&target, false).await;
            let mut guard = ctrl.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.prefetch_in_flight.as_deref() == Some(target.id.as_str()) {
                guard.prefetch_in_flight = None;
            }
            if let Ok(info) = res {
                let native_preload = info.native_source.clone();
                guard.prefetched.insert(
                    target.id.clone(),
                    PrefetchedEntry {
                        track_key: info.track_key,
                        source: info.source,
                        loudness_db: info.loudness_db,
                        recommended_gain_db: info.recommended_gain_db,
                        native_source: info.native_source,
                        fetched_at: Instant::now(),
                    },
                );
                drop(guard);
                if let Some(src) = native_preload {
                    ctrl.native_engine.preload_next(target.id.clone(), src);
                }
            }
        });
    }

    fn handle_track_ended(self: &Arc<Self>) {
        self.flush_listening_event_async(true, false);
        enum EndedAction {
            SleepStop,
            RepeatOne(Track),
            PlayIndex(i32),
            Autoplay(Track),
            Stop,
        }
        let action = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.sleep_timer.mode == SleepTimerMode::EndOfTrack {
                guard.sleep_timer = SleepTimerState::off();
                guard.temp_volume_factor = 1.0;
                guard.is_playing = false;
                self.clock.set_playing(false, guard.effective_playback_rate);
                guard.set_toast(encode_i18n_msg("rust.playback.sleepStoppedEndOfTrack", &[]));
                guard.mark_session_dirty();
                EndedAction::SleepStop
            } else if guard.queue_state.repeat_mode == RepeatMode::One {
                if let Some(t) = guard.queue_state.current_track().cloned() {
                    let prev_source = guard.active_stream_source.clone();
                    let is_party = self.deps.party.get_state().is_connected;
                    let rate = guard.effective_playback_rate;
                    self.clock.seek_optimistic(0.0);
                    guard.listening_tracker.start_track(&t);
                    guard.listening_tracker.set_context(prev_source, is_party);
                    guard.listening_tracker.on_play(&t, now_unix_ms(), rate);
                    guard.mark_session_dirty();
                    EndedAction::RepeatOne(t)
                } else {
                    EndedAction::Stop
                }
            } else {
                let next_idx = guard.queue_state.resolve_next_index(NextReason::Auto);
                let current = guard.queue_state.current_track().cloned();
                match resolve_end_of_queue_action(
                    guard.autoplay_enabled,
                    next_idx,
                    current.is_some(),
                ) {
                    EndOfQueueAction::AdvanceQueue => EndedAction::PlayIndex(next_idx),
                    EndOfQueueAction::FetchRadioAndContinue => {
                        EndedAction::Autoplay(current.unwrap())
                    }
                    EndOfQueueAction::Stop => {
                        guard.is_playing = false;
                        self.clock.set_playing(false, guard.effective_playback_rate);
                        guard.mark_session_dirty();
                        EndedAction::Stop
                    }
                }
            }
        };
        match action {
            EndedAction::SleepStop => {
                self.native_engine.set_temp_volume_factor(1.0);
                self.emit_state();
                self.sync_system_integrations(true);
            }
            EndedAction::RepeatOne(track) => {
                self.native_engine.seek(0.0);
                self.native_engine.play();
                let lib = Arc::clone(&self.deps.library);
                let clean = sanitize_track_for_persistence(track);
                let ctrl = Arc::clone(self);
                self.deps.rt_handle.spawn_blocking(move || {
                    let _ = lib.record_play(&clean);
                    let mut guard = ctrl.inner.lock().unwrap_or_else(|e| e.into_inner());
                    guard.library_revision = guard.library_revision.saturating_add(1);
                    drop(guard);
                    ctrl.emit_state();
                });
                self.sync_system_integrations(true);
            }
            EndedAction::PlayIndex(idx) => self.play_at(idx),
            EndedAction::Autoplay(track) => self.spawn_autoplay_continue(track),
            EndedAction::Stop => {
                self.emit_state();
                self.sync_system_integrations(true);
            }
        }
    }

    pub fn handle_renderer_error(self: &Arc<Self>, message: Option<String>) {
        enum ErrorAction {
            Recover(Box<Track>, f64),
            AdvanceInTray(i32),
            Stop,
        }
        let action = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let Some(track) = guard.queue_state.current_track().cloned() else {
                return;
            };
            if !guard.stream_loaded_for_attempt {
                return;
            }
            if !guard.in_recovery && guard.stream_recovery_attempts < 1 {
                guard.stream_recovery_attempts = guard.stream_recovery_attempts.saturating_add(1);
                ErrorAction::Recover(Box::new(track), self.clock.position_seconds())
            } else {
                guard.is_playing = false;
                guard.in_recovery = false;
                guard.loading_track = false;
                guard.pending_resume_seconds = None;
                self.clock.set_playing(false, guard.effective_playback_rate);
                guard.consecutive_failures = guard.consecutive_failures.saturating_add(1);
                let detail = message
                    .map(|m| redact_sensitive_data(&m))
                    .unwrap_or_else(|| {
                        encode_i18n_msg("rust.playback.streamRecoveryExhausted", &[])
                    });
                guard.last_error = Some(detail);
                if guard.consecutive_failures >= CIRCUIT_BREAKER_THRESHOLD {
                    guard.circuit_breaker_tripped = true;
                    let cb_msg = encode_i18n_msg("rust.playback.circuitBreakerTripped", &[]);
                    guard.stream_error = Some(cb_msg.clone());
                    guard.set_toast(cb_msg);
                    ErrorAction::Stop
                } else {
                    guard.stream_error = Some(encode_i18n_msg("rust.playback.streamError", &[]));
                    if !guard.window_visible {
                        let next_idx = guard.queue_state.resolve_next_index(NextReason::Auto);
                        if next_idx >= 0 {
                            ErrorAction::AdvanceInTray(next_idx)
                        } else {
                            ErrorAction::Stop
                        }
                    } else {
                        ErrorAction::Stop
                    }
                }
            }
        };

        match action {
            ErrorAction::Recover(track, resume_at) => {
                self.spawn_prepare_and_start(*track, resume_at, true);
            }
            ErrorAction::AdvanceInTray(idx) => {
                self.flush_listening_event_async(false, true);
                self.emit_state();
                self.sync_system_integrations(true);
                self.play_at(idx);
            }
            ErrorAction::Stop => {
                self.flush_listening_event_async(false, true);
                self.emit_state();
                self.sync_system_integrations(true);
            }
        }
    }

    pub fn handle_smtc_command(self: &Arc<Self>, cmd: SmtcCommand) {
        match cmd {
            SmtcCommand::Play => self.play(),
            SmtcCommand::Pause => self.pause(),
            SmtcCommand::Toggle => self.toggle_play(),
            SmtcCommand::Next => self.next(),
            SmtcCommand::Previous => self.prev(),
            SmtcCommand::Stop => self.stop(),
        }
    }

    pub fn sync_host_party_if_active(&self) {
        let party_state = self.deps.party.get_state();
        if !party_state.is_connected || !party_state.is_host {
            return;
        }
        let (track_id, playing) = {
            let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            (
                guard.queue_state.current_track().map(|t| t.id.clone()),
                guard.is_playing,
            )
        };
        let queue_item_id = track_id
            .as_deref()
            .and_then(|id| {
                party_state
                    .queue
                    .iter()
                    .find(|it| it.track.id == id)
                    .map(|it| it.queue_item_id.clone())
            })
            .or(party_state.current_queue_item_id);
        let pos_ms = (self.clock.position_seconds() * 1000.0).round() as i64;
        let dur_s = {
            let d = self.clock.duration_seconds();
            (d > 0.0).then(|| d.round() as i32)
        };
        self.deps
            .party
            .sync_host_playback(queue_item_id, playing, pos_ms.max(0), dur_s);
    }

    pub fn on_party_state_update(self: &Arc<Self>, next: &PartyUiState) {
        if !next.is_connected {
            let user_rate = {
                let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
                guard.last_party_synced_track_id = None;
                guard.effective_playback_rate = guard.playback_rate;
                self.clock.set_rate(guard.playback_rate);
                guard.playback_rate
            };
            self.apply_native_rate(user_rate);
            return;
        }

        let current_item = next
            .current_queue_item_id
            .as_deref()
            .and_then(|qid| next.queue.iter().find(|it| it.queue_item_id == qid));

        if next.is_host {
            let load_track = if let Some(item) = current_item {
                let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
                let cur_id = guard.queue_state.current_track().map(|t| t.id.as_str());
                if cur_id != Some(item.track.id.as_str())
                    && guard.last_party_synced_track_id.as_deref() != Some(item.track.id.as_str())
                {
                    guard.last_party_synced_track_id = Some(item.track.id.clone());
                    Some(party_track_to_track(&item.track))
                } else {
                    None
                }
            } else {
                None
            };
            if let Some(t) = load_track {
                self.play_track(t.clone(), vec![t]);
            }
            return;
        }

        let now_ms = now_unix_ms();
        let (decision, load_track_opt) = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let input = PartySyncInput {
                is_connected: next.is_connected,
                listen_along_enabled: next.listen_along_enabled,
                current_item_track_id: current_item.map(|it| it.track.id.clone()),
                local_track_id: guard.queue_state.current_track().map(|t| t.id.clone()),
                last_party_synced_track_id: guard.last_party_synced_track_id.clone(),
                remote_is_playing: next.remote_is_playing,
                local_is_playing: guard.is_playing,
                loading_track: guard.loading_track,
                position_ms: next.position_ms,
                playback_updated_at_ms: next.playback_updated_at_ms,
                now_ms,
                ntp_offset_ms: next.ntp_offset_ms,
                local_position_ms: (self.clock.position_seconds() * 1000.0).round() as i64,
                user_playback_rate: guard.playback_rate,
                last_party_hard_seek_ms: guard.last_party_hard_seek_ms,
            };
            let decision = evaluate_party_guest_sync(&input);
            let mut load_track_opt = None;
            match decision.action.as_str() {
                "loadTrack" => {
                    if let Some(item) = current_item {
                        guard.last_party_synced_track_id = Some(item.track.id.clone());
                        let resume_s = decision
                            .target_ms
                            .map(|ms| ms.max(0) as f64 / 1000.0)
                            .unwrap_or(0.0);
                        load_track_opt = Some((party_track_to_track(&item.track), resume_s));
                    }
                }
                "rateOnly" => {
                    guard.effective_playback_rate = decision.effective_rate;
                    self.clock.set_rate(decision.effective_rate);
                }
                "fadeSeek" => {
                    guard.last_party_hard_seek_ms = now_ms;
                    guard.effective_playback_rate = decision.effective_rate;
                    self.clock.set_rate(decision.effective_rate);
                    if let Some(ms) = decision.target_ms {
                        self.clock.seek_optimistic(ms.max(0) as f64 / 1000.0);
                    }
                }
                _ => {
                    guard.effective_playback_rate = decision.effective_rate;
                    self.clock.set_rate(decision.effective_rate);
                }
            }
            (decision, load_track_opt)
        };

        if let Some((t, resume_s)) = load_track_opt {
            self.play_track_with_resume(t.clone(), vec![t], resume_s);
            return;
        }
        match decision.action.as_str() {
            "pause" => self.native_engine.pause(),
            "play" => self.native_engine.play(),
            "rateOnly" => self.apply_native_rate(decision.effective_rate),
            "fadeSeek" => {
                self.apply_native_rate(decision.effective_rate);
                if let (Some(ms), Some(factor), Some(restore_ms)) = (
                    decision.target_ms,
                    decision.fade_factor,
                    decision.restore_after_ms,
                ) {
                    self.native_engine
                        .fade_seek(ms.max(0) as f64 / 1000.0, factor, restore_ms);
                }
            }
            _ => {
                if !next.listen_along_enabled {
                    self.apply_native_rate(decision.effective_rate);
                }
            }
        }
    }

    pub fn flush_on_shutdown(&self) {
        if self.shutdown_completed.swap(true, Ordering::SeqCst) {
            return;
        }
        self.shutdown_flag.store(true, Ordering::SeqCst);
        self.shutdown_notify.notify_waiters();
        self.native_engine.shutdown();
        let (stats_payload, session, dirty_settings_overlay) = {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let stats = guard.listening_tracker.flush(
                now_unix_ms(),
                self.clock.duration_seconds(),
                false,
                false,
            );
            let session = guard.current_session(self.clock.as_ref());
            guard.session_dirty = false;
            guard.session_dirty_since = None;
            let overlay = if guard.settings_dirty {
                guard.settings_dirty = false;
                guard.settings_dirty_since = None;
                let mut s = DesktopSettings::default();
                guard.apply_playback_settings_onto(&mut s);
                Some(s)
            } else {
                None
            };
            (stats, session, overlay)
        };
        if let Some(overlay) = dirty_settings_overlay {
            let mut current = self.deps.library.get_desktop_settings().unwrap_or_default();
            current.loudness_enabled = overlay.loudness_enabled;
            current.eq_enabled = overlay.eq_enabled;
            current.eq_gains = overlay.eq_gains;
            current.bass_boost_db = overlay.bass_boost_db;
            current.volume = overlay.volume;
            current.audio_quality = overlay.audio_quality;
            current.shuffle_enabled = overlay.shuffle_enabled;
            current.repeat_mode = overlay.repeat_mode;
            current.autoplay_enabled = overlay.autoplay_enabled;
            current.playback_rate = overlay.playback_rate;
            let _ = self.deps.library.save_desktop_settings(&current);
        }
        if let Some((track, secs, kind, meta)) = stats_payload {
            let clean = sanitize_track_for_persistence(track);
            let _ = self
                .deps
                .library
                .record_listening_event_with_meta(&clean, secs, kind, &meta);
        }
        let _ = self.deps.library.save_playback_session(&session);
        self.deps.library.maintenance_checkpoint();
    }

    #[cfg(test)]
    fn error_skip_count(&self) -> u64 {
        self.error_skip_count_for_tests.load(Ordering::Relaxed)
    }

    #[cfg(test)]
    fn test_trigger_sleep_tick(&self) {
        self.on_background_tick(4);
    }

    #[cfg(test)]
    fn force_test_state_for_error(&self, tracks: Vec<Track>, window_visible: bool) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.queue_state.queue = tracks;
        guard.queue_state.current_index = 0;
        guard.queue_state.set_linear_order();
        guard.stream_loaded_for_attempt = true;
        guard.stream_recovery_attempts = 1; // Skip retry to test consecutive failure circuit breaker
        guard.window_visible = window_visible;
        guard.is_playing = true;
        if let Some(t) = guard.queue_state.current_track().cloned() {
            let rate = guard.effective_playback_rate;
            guard
                .listening_tracker
                .on_play(&t, now_unix_ms() - 10_000, rate);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::downloads::DownloadManager;
    use crate::proxy::start_loopback_proxy;
    use stave_core::{CatalogConfig, StreamConfig};

    fn test_track(id: &str) -> Track {
        Track {
            id: id.to_string(),
            title: format!("Song {id}"),
            artist: "Test Artist".to_string(),
            album: "Test Album".to_string(),
            duration_seconds: 180,
            ..Track::default()
        }
    }

    async fn make_test_controller(rt: Handle) -> Arc<PlaybackController> {
        let diag = Arc::new(DiagnosticsBuffer::new(32));
        let library = Arc::new(LibraryStore::open_in_memory().expect("mem db"));
        let catalog = Arc::new(
            CatalogClient::new(CatalogConfig::default(), Arc::clone(&diag)).expect("catalog"),
        );
        let resolver = Arc::new(
            StreamResolver::new(StreamConfig::default(), Arc::clone(&diag)).expect("resolver"),
        );
        let tmp = std::env::temp_dir().join(format!(
            "stave_ctrl_test_{}_{}",
            std::process::id(),
            now_unix_ms()
        ));
        let covers = tmp.join("covers");
        let backup = tmp.join("backup");
        let dl = tmp.join("dl");
        let _ = std::fs::create_dir_all(&covers);
        let _ = std::fs::create_dir_all(&backup);
        let _ = std::fs::create_dir_all(&dl);
        let (_port, proxy, _task) = start_loopback_proxy(Arc::clone(&library), covers, backup)
            .await
            .expect("proxy");
        let downloads = Arc::new(
            DownloadManager::new(
                dl,
                Arc::clone(&resolver),
                Arc::clone(&library),
                Arc::clone(&diag),
            )
            .expect("downloads"),
        );
        let smtc = Arc::new(SmtcController::with_diagnostics(Arc::clone(&diag)));
        let tray = Arc::new(TrayController::new(true));
        let discord_rpc = DiscordRpcController::new(false);
        let party = Arc::new(PartyManager::new(rt.clone(), Arc::clone(&diag)));

        PlaybackController::new(PlaybackControllerDeps {
            rt_handle: rt,
            library,
            catalog,
            resolver,
            proxy,
            downloads,
            diagnostics: diag,
            smtc,
            tray,
            discord_rpc,
            party,
            data_dir: tmp,
            allow_insecure_for_tests: true,
            headless_audio_for_tests: true,
        })
    }

    #[tokio::test]
    async fn circuit_breaker_trips_after_three_failures_and_logs_zero_user_skips() {
        let ctrl = make_test_controller(Handle::current()).await;
        ctrl.force_test_state_for_error(
            vec![
                test_track("bad1"),
                test_track("bad2"),
                test_track("bad3"),
                test_track("good4"),
            ],
            false,
        );
        // Simulate 3 unrecoverable failures directly against the error handler.
        ctrl.handle_renderer_error(Some("upstream fail 1".to_string()));
        {
            let mut g = ctrl.inner.lock().unwrap();
            g.stream_loaded_for_attempt = true;
            g.stream_recovery_attempts = 1;
            g.window_visible = false;
            g.queue_state.current_index = 1;
        }
        ctrl.handle_renderer_error(Some("upstream fail 2".to_string()));
        {
            let mut g = ctrl.inner.lock().unwrap();
            g.stream_loaded_for_attempt = true;
            g.stream_recovery_attempts = 1;
            g.window_visible = false;
            g.queue_state.current_index = 2;
        }
        ctrl.handle_renderer_error(Some("upstream fail 3".to_string()));

        let snap = ctrl.snapshot();
        assert!(snap.circuit_breaker_tripped);
        assert_eq!(snap.consecutive_failures, 3);
        assert!(!snap.is_playing);
        assert_eq!(ctrl.error_skip_count(), 3);
        let stats = ctrl.deps.library.get_listening_stats(30).unwrap();
        assert_eq!(
            stats.total_plays, 0,
            "error skips must never record user skips"
        );
    }

    #[tokio::test]
    async fn sleep_timer_fade_and_expiry_updates_controller_state() {
        let ctrl = make_test_controller(Handle::current()).await;
        ctrl.set_sleep_timer(SleepTimerMode::Duration, Some(1));
        {
            let mut g = ctrl.inner.lock().unwrap();
            g.is_playing = true;
            g.sleep_timer.remaining_seconds = 2;
        }
        ctrl.test_trigger_sleep_tick();
        {
            let g = ctrl.inner.lock().unwrap();
            assert_eq!(g.sleep_timer.remaining_seconds, 1);
            assert!((g.temp_volume_factor - 0.25).abs() < 1e-6);
        }
        ctrl.test_trigger_sleep_tick();
        let snap = ctrl.snapshot();
        assert_eq!(snap.sleep_timer.mode, SleepTimerMode::Off);
        assert!(!snap.is_playing);
    }

    #[tokio::test]
    async fn session_restore_and_shutdown_flush_roundtrip() {
        let ctrl = make_test_controller(Handle::current()).await;
        {
            let mut g = ctrl.inner.lock().unwrap();
            g.queue_state.queue = vec![test_track("r1"), test_track("r2")];
            g.queue_state.current_index = 1;
            g.queue_state.set_linear_order();
        }
        ctrl.position_clock().reset_for_track(180.0, 42.5);
        ctrl.flush_on_shutdown();

        let restored = ctrl.deps.library.get_playback_session().unwrap();
        assert_eq!(restored.queue.len(), 2);
        assert_eq!(restored.current_index, 1);
        assert!((restored.position_seconds - 42.5).abs() < 0.01);
    }

    #[tokio::test]
    async fn party_guest_sync_drives_rate_and_fade_seek() {
        let ctrl = make_test_controller(Handle::current()).await;
        {
            let mut g = ctrl.inner.lock().unwrap();
            g.queue_state.queue = vec![test_track("p1")];
            g.queue_state.current_index = 0;
            g.is_playing = true;
            g.playback_rate = 1.0;
        }
        ctrl.position_clock().reset_for_track(180.0, 10.0);
        let now = now_unix_ms();
        let pstate = PartyUiState {
            is_connected: true,
            is_host: false,
            listen_along_enabled: true,
            remote_is_playing: true,
            current_queue_item_id: Some("qi1".to_string()),
            queue: vec![crate::party::PartyQueueItem {
                queue_item_id: "qi1".to_string(),
                track: PartyTrack {
                    id: "p1".to_string(),
                    title: "Party Song".to_string(),
                    artist: "DJ".to_string(),
                    album: "Club".to_string(),
                    cover_url: String::new(),
                    duration_seconds: 180,
                },
                added_by_id: "host".to_string(),
                added_by_name: "Host".to_string(),
            }],
            position_ms: 10_400, // +400ms ahead -> 1.015x micro-stretch
            playback_updated_at_ms: now,
            ntp_offset_ms: 0,
            ..PartyUiState::default()
        };
        ctrl.on_party_state_update(&pstate);
        assert!((ctrl.snapshot().effective_playback_rate - 1.015).abs() < 1e-6);

        let mut far = pstate;
        far.position_ms = 15_000; // +5000ms drift -> hard fade-seek
        ctrl.on_party_state_update(&far);
        assert!((ctrl.position_clock().position_seconds() - 15.0).abs() < 0.25);
    }

    #[tokio::test]
    async fn tracker_regression_same_track_restart_and_repeat_one_rearm() {
        let ctrl = make_test_controller(Handle::current()).await;
        let t = test_track("local_rep1");
        {
            let mut g = ctrl.inner.lock().unwrap();
            g.queue_state.queue = vec![t.clone()];
            g.queue_state.current_index = 0;
            g.queue_state.repeat_mode = RepeatMode::One;
            g.active_stream_source = Some("local".to_string());
            g.listening_tracker.start_track(&t);
            g.listening_tracker
                .set_context(Some("local".to_string()), false);
            g.listening_tracker.on_play(&t, now_unix_ms() - 45_000, 1.0);
        }

        // Repeat One track end flushes play #1 AND immediately re-arms last_play_started_ms for play #2
        ctrl.handle_track_ended();
        {
            let mut g = ctrl.inner.lock().unwrap();
            assert!(
                g.listening_tracker.last_play_started_ms.is_some(),
                "RepeatMode::One must re-arm last_play_started_ms immediately"
            );
            assert_eq!(g.listening_tracker.source.as_deref(), Some("local"));
            // Backdate play #2 start so same-track restart records >= 40s
            g.listening_tracker.last_play_started_ms = Some(now_unix_ms() - 40_000);
        }

        // Exercise real same-track restart path in prepare_and_start_track (is_recovery = false)
        ctrl.prepare_and_start_track(t.clone(), 0.0, false).await;
        // Wait briefly for spawn_blocking DB writes to finish
        tokio::time::sleep(Duration::from_millis(120)).await;
        let stats = ctrl.deps.library.get_listening_stats(7).unwrap();
        assert_eq!(
            stats.total_plays, 2,
            "expected both RepeatOne play #1 and same-track restart play #2 to be recorded"
        );
        assert!(
            stats.total_seconds >= 80,
            "expected >= 80s across both plays, got {}",
            stats.total_seconds
        );
    }

    #[tokio::test]
    async fn controller_set_playback_rate_updates_tracker_scaling() {
        let ctrl = make_test_controller(Handle::current()).await;
        let t = test_track("rate_ctrl");
        let start = now_unix_ms() - 20_000;
        {
            let mut g = ctrl.inner.lock().unwrap();
            g.queue_state.queue = vec![t.clone()];
            g.queue_state.current_index = 0;
            g.playback_rate = 1.0;
            g.effective_playback_rate = 1.0;
            g.listening_tracker.on_play(&t, start, 1.0);
        }
        ctrl.set_playback_rate(1.5);
        let (_, secs, _, meta) = {
            let mut g = ctrl.inner.lock().unwrap();
            assert!((g.listening_tracker.active_rate - 1.5).abs() < 1e-6);
            assert!(g.listening_tracker.accumulated_seconds >= 19.0);
            g.listening_tracker.last_play_started_ms = Some(now_unix_ms() - 20_000);
            g.listening_tracker
                .flush(now_unix_ms(), 180.0, false, false)
                .expect("flush scaled")
        };
        assert!(
            secs >= 48,
            "expected ~50s scaled (20*1.0 + 20*1.5), got {secs}"
        );
        assert_eq!(meta.playback_rate, Some(1.5));
    }
}
