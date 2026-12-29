use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{SampleFormat, Stream, StreamConfig};
use rtrb::{Consumer, Producer, RingBuffer};
use stave_core::{
    redact_sensitive_data, AudioQualityPreference, DiagnosticsBuffer, StreamResolver, StreamResult,
};
use tokio::runtime::Handle;

use crate::audio::clock::NativePositionClock;
use crate::audio::decoder::{DecodePacketResult, DecodedStream, SeekOutcome};
use crate::audio::device_watch::DeviceWatcher;
use crate::audio::dsp::{CubicResampler, DspChain, TimeStretcher, WsolaTimeStretcher};
use crate::audio::fft::{NativeFftAnalyzer, BAR_COUNT};
use crate::audio::source::{
    build_safe_http_client, hint_for_itag_and_mime, must_reprobe_after_recovery,
    open_contained_local_file, CancelToken, HttpRangeMediaSource, HttpSourceHandles,
    StreamProbeMeta,
};
use crate::audio::{NativeDspSettings, NativeEngineEvent, NativeTrackSource};
use crate::playback::clock::PositionClock;

const MAX_PRELOAD_STEREO_SAMPLES: usize = 48_000 * 2 / 4; // ~250 ms at 48 kHz (capped <= 512 KiB)
const WORKER_IDLE_POLL: Duration = Duration::from_millis(5);
const DEFAULT_SAMPLE_RATE: u32 = 48_000;
const RING_BUFFER_MS: u32 = 200;

pub type EngineEventCallback = Arc<dyn Fn(NativeEngineEvent) + Send + Sync>;
pub type FftCallback = Arc<dyn Fn([u8; BAR_COUNT]) + Send + Sync>;

pub enum EngineCommand {
    Load {
        source: NativeTrackSource,
        resume_at_seconds: f64,
        auto_play: bool,
        dsp: NativeDspSettings,
        user_rate: f64,
        party_micro_ratio: f64,
        volume: f64,
        temp_volume_factor: f64,
        cancel: CancelToken,
    },
    PreloadNext {
        track_id: String,
        source: NativeTrackSource,
        cancel: CancelToken,
    },
    Play,
    Pause,
    Stop,
    Seek(f64),
    FadeSeek {
        seconds: f64,
        fade_factor: f64,
        restore_after_ms: u64,
    },
    SetVolume(f64),
    SetTempVolumeFactor(f64),
    SetRates {
        user_rate: f64,
        party_micro_ratio: f64,
    },
    SetDsp(NativeDspSettings),
    SetQuality(AudioQualityPreference),
    Shutdown,
}

#[derive(Default)]
pub struct NativeRecoverySnapshot {
    pub total_recoveries: u64,
    pub last_container: String,
    pub last_gap_ms: u64,
    pub last_fell_back_to_aac: bool,
}

struct ActiveTrack {
    track_id: String,
    source: NativeTrackSource,
    decoder: DecodedStream,
    probe_meta: Option<StreamProbeMeta>,
    _http_handles: Option<HttpSourceHandles>,
    cancel: CancelToken,
    duration_hint_s: Option<f64>,
    reached_eof: bool,
    recovery_attempts: u32,
}

type OpenedSource = (
    String,
    DecodedStream,
    Option<StreamProbeMeta>,
    Option<HttpSourceHandles>,
    Option<f64>,
);

struct PreloadedTrack {
    track_id: String,
    source: NativeTrackSource,
    decoder: DecodedStream,
    probe_meta: Option<StreamProbeMeta>,
    _http_handles: Option<HttpSourceHandles>,
    cancel: CancelToken,
    initial_stereo_pcm: Vec<f32>,
    duration_hint_s: Option<f64>,
}

struct OutputHandle {
    _stream: Option<Stream>,
    sample_rate: u32,
    channels: u16,
    producer: Producer<f32>,
    stream_error: Arc<AtomicBool>,
    rt_playing: Arc<AtomicBool>,
    reset_ring: Arc<AtomicBool>,
}

impl OutputHandle {
    fn open_default_device(
        consumed_frames: Arc<AtomicU64>,
        ring_buffered_frames: Arc<AtomicUsize>,
        headless: bool,
    ) -> Self {
        let rt_playing = Arc::new(AtomicBool::new(false));
        let stream_error = Arc::new(AtomicBool::new(false));
        let reset_ring = Arc::new(AtomicBool::new(false));

        if headless {
            let cap = (DEFAULT_SAMPLE_RATE * RING_BUFFER_MS / 1000) as usize * 2;
            let (producer, _consumer) = RingBuffer::<f32>::new(cap.max(16_384));
            return Self {
                _stream: None,
                sample_rate: DEFAULT_SAMPLE_RATE,
                channels: 2,
                producer,
                stream_error,
                rt_playing,
                reset_ring,
            };
        }

        let host = cpal::default_host();
        let Some(device) = host.default_output_device() else {
            let cap = (DEFAULT_SAMPLE_RATE * RING_BUFFER_MS / 1000) as usize * 2;
            let (producer, _consumer) = RingBuffer::<f32>::new(cap.max(16_384));
            return Self {
                _stream: None,
                sample_rate: DEFAULT_SAMPLE_RATE,
                channels: 2,
                producer,
                stream_error,
                rt_playing,
                reset_ring,
            };
        };

        let Ok(default_cfg) = device.default_output_config() else {
            let cap = (DEFAULT_SAMPLE_RATE * RING_BUFFER_MS / 1000) as usize * 2;
            let (producer, _consumer) = RingBuffer::<f32>::new(cap.max(16_384));
            return Self {
                _stream: None,
                sample_rate: DEFAULT_SAMPLE_RATE,
                channels: 2,
                producer,
                stream_error,
                rt_playing,
                reset_ring,
            };
        };

        let sample_format = default_cfg.sample_format();
        let stream_cfg: StreamConfig = default_cfg.into();
        let sample_rate = stream_cfg.sample_rate.max(8_000);
        let channels = stream_cfg.channels.max(1);
        let cap_stereo = ((sample_rate as usize * RING_BUFFER_MS as usize) / 1000) * 2;
        let (producer, consumer) = RingBuffer::<f32>::new(cap_stereo.max(16_384));

        let err_flag = Arc::clone(&stream_error);
        let err_fn = move |_err| {
            err_flag.store(true, Ordering::Release);
        };

        let stream_res = match sample_format {
            SampleFormat::F32 => build_output_stream::<f32>(
                &device,
                stream_cfg,
                consumer,
                channels as usize,
                Arc::clone(&rt_playing),
                Arc::clone(&reset_ring),
                Arc::clone(&consumed_frames),
                Arc::clone(&ring_buffered_frames),
                err_fn,
            ),
            SampleFormat::I16 => build_output_stream::<i16>(
                &device,
                stream_cfg,
                consumer,
                channels as usize,
                Arc::clone(&rt_playing),
                Arc::clone(&reset_ring),
                Arc::clone(&consumed_frames),
                Arc::clone(&ring_buffered_frames),
                err_fn,
            ),
            SampleFormat::U16 => build_output_stream::<u16>(
                &device,
                stream_cfg,
                consumer,
                channels as usize,
                Arc::clone(&rt_playing),
                Arc::clone(&reset_ring),
                Arc::clone(&consumed_frames),
                Arc::clone(&ring_buffered_frames),
                err_fn,
            ),
            _ => {
                let err_f = Arc::clone(&stream_error);
                build_output_stream::<f32>(
                    &device,
                    stream_cfg,
                    consumer,
                    channels as usize,
                    Arc::clone(&rt_playing),
                    Arc::clone(&reset_ring),
                    Arc::clone(&consumed_frames),
                    Arc::clone(&ring_buffered_frames),
                    move |_| err_f.store(true, Ordering::Release),
                )
            }
        };

        match stream_res {
            Ok(stream) => {
                let _ = stream.play();
                Self {
                    _stream: Some(stream),
                    sample_rate,
                    channels,
                    producer,
                    stream_error,
                    rt_playing,
                    reset_ring,
                }
            }
            Err(_) => {
                let (fallback_prod, _fallback_cons) =
                    RingBuffer::<f32>::new(cap_stereo.max(16_384));
                Self {
                    _stream: None,
                    sample_rate,
                    channels,
                    producer: fallback_prod,
                    stream_error,
                    rt_playing,
                    reset_ring,
                }
            }
        }
    }
}

trait OutputSample: cpal::Sample + cpal::SizedSample {
    fn from_norm_f32(x: f32) -> Self;
}

impl OutputSample for f32 {
    #[inline]
    fn from_norm_f32(x: f32) -> Self {
        x.clamp(-1.0, 1.0)
    }
}

impl OutputSample for i16 {
    #[inline]
    fn from_norm_f32(x: f32) -> Self {
        (x.clamp(-1.0, 1.0) * i16::MAX as f32) as i16
    }
}

impl OutputSample for u16 {
    #[inline]
    fn from_norm_f32(x: f32) -> Self {
        (((x.clamp(-1.0, 1.0)) * 0.5 + 0.5) * u16::MAX as f32) as u16
    }
}

#[allow(clippy::too_many_arguments)]
fn build_output_stream<T>(
    device: &cpal::Device,
    cfg: StreamConfig,
    mut consumer: Consumer<f32>,
    channels: usize,
    rt_playing: Arc<AtomicBool>,
    reset_ring: Arc<AtomicBool>,
    consumed_frames: Arc<AtomicU64>,
    ring_buffered_frames: Arc<AtomicUsize>,
    err_fn: impl FnMut(cpal::Error) + Send + 'static,
) -> Result<Stream, cpal::Error>
where
    T: OutputSample,
{
    device.build_output_stream(
        cfg,
        move |data: &mut [T], _| {
            if reset_ring.swap(false, Ordering::AcqRel) {
                while consumer.pop().is_ok() {}
            }
            let frames = data.len() / channels.max(1);
            if !rt_playing.load(Ordering::Relaxed) {
                for slot in data.iter_mut() {
                    *slot = T::from_norm_f32(0.0);
                }
                ring_buffered_frames.store(consumer.slots() / 2, Ordering::Release);
                return;
            }
            let mut played = 0u64;
            for f in 0..frames {
                let base = f * channels;
                match (consumer.pop(), consumer.pop()) {
                    (Ok(l), Ok(r)) => {
                        played = played.saturating_add(1);
                        if channels == 1 {
                            data[base] = T::from_norm_f32(0.5 * (l + r));
                        } else {
                            data[base] = T::from_norm_f32(l);
                            data[base + 1] = T::from_norm_f32(r);
                            for c in 2..channels {
                                data[base + c] = T::from_norm_f32(0.0);
                            }
                        }
                    }
                    _ => {
                        for c in 0..channels {
                            data[base + c] = T::from_norm_f32(0.0);
                        }
                    }
                }
            }
            if played > 0 {
                consumed_frames.fetch_add(played, Ordering::Release);
            }
            ring_buffered_frames.store(consumer.slots() / 2, Ordering::Release);
        },
        err_fn,
        None,
    )
}

pub struct NativeAudioEngine {
    tx: mpsc::Sender<EngineCommand>,
    active_cancel: Arc<Mutex<CancelToken>>,
    preload_cancel: Arc<Mutex<CancelToken>>,
    #[cfg(any(debug_assertions, feature = "e2e"))]
    active_http_handles: Arc<Mutex<Option<HttpSourceHandles>>>,
    fft_subscribed: Arc<AtomicBool>,
    window_visible: Arc<AtomicBool>,
    fft_enabled: Arc<AtomicBool>,
    playing_flag: Arc<AtomicBool>,
    pub recovery_stats: Arc<Mutex<NativeRecoverySnapshot>>,
    thread: Mutex<Option<JoinHandle<()>>>,
}

impl NativeAudioEngine {
    #[allow(clippy::too_many_arguments)]
    pub fn start(
        rt_handle: Handle,
        resolver: Arc<StreamResolver>,
        diagnostics: Arc<DiagnosticsBuffer>,
        clock: Arc<NativePositionClock>,
        on_event: EngineEventCallback,
        on_fft: FftCallback,
        allow_insecure_for_tests: bool,
        headless: bool,
    ) -> Result<Arc<Self>, String> {
        let http = build_safe_http_client(allow_insecure_for_tests)?;
        let (tx, rx) = mpsc::channel::<EngineCommand>();
        let active_cancel = Arc::new(Mutex::new(CancelToken::new()));
        let preload_cancel = Arc::new(Mutex::new(CancelToken::new()));
        #[cfg(any(debug_assertions, feature = "e2e"))]
        let active_http_handles = Arc::new(Mutex::new(None));
        let fft_subscribed = Arc::new(AtomicBool::new(false));
        let window_visible = Arc::new(AtomicBool::new(true));
        let fft_enabled = Arc::new(AtomicBool::new(false));
        let playing_flag = Arc::new(AtomicBool::new(false));
        let recovery_stats = Arc::new(Mutex::new(NativeRecoverySnapshot::default()));

        #[cfg(any(debug_assertions, feature = "e2e"))]
        let worker_handles = Arc::clone(&active_http_handles);
        let worker_fft_enabled = Arc::clone(&fft_enabled);
        let worker_playing_flag = Arc::clone(&playing_flag);
        let worker_recovery_stats = Arc::clone(&recovery_stats);

        let thread = std::thread::Builder::new()
            .name("stave-audio-worker".to_string())
            .spawn(move || {
                let mut worker = AudioWorker {
                    rt_handle,
                    http,
                    resolver,
                    diagnostics,
                    clock,
                    on_event,
                    on_fft,
                    allow_insecure_for_tests,
                    headless,
                    rx,
                    #[cfg(any(debug_assertions, feature = "e2e"))]
                    active_http_handles: worker_handles,
                    fft: NativeFftAnalyzer::new(worker_fft_enabled),
                    playing_flag: worker_playing_flag,
                    recovery_stats: worker_recovery_stats,
                    output: None,
                    device_watcher: if headless {
                        None
                    } else {
                        Some(DeviceWatcher::start())
                    },
                    last_device_epoch: 0,
                    active: None,
                    preload: None,
                    dsp: DspChain::new(DEFAULT_SAMPLE_RATE),
                    resampler: CubicResampler::new(DEFAULT_SAMPLE_RATE, DEFAULT_SAMPLE_RATE),
                    stretcher: Box::new(WsolaTimeStretcher::new(DEFAULT_SAMPLE_RATE)),
                    quality: AudioQualityPreference::Auto,
                    playing: false,
                    user_rate: 1.0,
                    party_micro_ratio: 1.0,
                    volume: 0.85,
                    temp_volume_factor: 1.0,
                    fade_restore_at: None,
                    decode_buf: Vec::with_capacity(8192),
                    resample_buf: Vec::with_capacity(8192),
                    stretch_buf: Vec::with_capacity(8192),
                    pending_out: Vec::with_capacity(16384),
                    pending_out_pos: 0,
                    first_frame_pending: false,
                    load_started_at: None,
                    running: true,
                    current_dsp: NativeDspSettings::default(),
                };
                if let Some(dw) = &worker.device_watcher {
                    worker.last_device_epoch = dw.epoch();
                }
                worker.run();
            })
            .map_err(|e| format!("failed to spawn native audio worker: {e}"))?;

        Ok(Arc::new(Self {
            tx,
            active_cancel,
            preload_cancel,
            #[cfg(any(debug_assertions, feature = "e2e"))]
            active_http_handles,
            fft_subscribed,
            window_visible,
            fft_enabled,
            playing_flag,
            recovery_stats,
            thread: Mutex::new(Some(thread)),
        }))
    }

    fn update_fft_gate(&self) {
        let on = self.fft_subscribed.load(Ordering::Relaxed)
            && self.window_visible.load(Ordering::Relaxed)
            && self.playing_flag.load(Ordering::Relaxed);
        self.fft_enabled.store(on, Ordering::Relaxed);
    }

    pub fn set_fft_subscribed(&self, subscribed: bool) {
        self.fft_subscribed.store(subscribed, Ordering::Relaxed);
        self.update_fft_gate();
    }

    pub fn set_window_visible(&self, visible: bool) {
        self.window_visible.store(visible, Ordering::Relaxed);
        self.update_fft_gate();
    }

    pub fn sync_playing_gate(&self, playing: bool) {
        self.playing_flag.store(playing, Ordering::Relaxed);
        self.update_fft_gate();
    }

    #[allow(clippy::too_many_arguments)]
    pub fn load(
        &self,
        source: NativeTrackSource,
        resume_at_seconds: f64,
        auto_play: bool,
        dsp: NativeDspSettings,
        user_rate: f64,
        party_micro_ratio: f64,
        volume: f64,
        temp_volume_factor: f64,
    ) {
        let next_cancel = CancelToken::new();
        {
            let mut g = self.active_cancel.lock().unwrap_or_else(|e| e.into_inner());
            g.cancel();
            *g = next_cancel.clone();
        }
        let _ = self.tx.send(EngineCommand::Load {
            source,
            resume_at_seconds,
            auto_play,
            dsp,
            user_rate,
            party_micro_ratio,
            volume,
            temp_volume_factor,
            cancel: next_cancel,
        });
    }

    pub fn preload_next(&self, track_id: String, source: NativeTrackSource) {
        let next_cancel = CancelToken::new();
        {
            let mut g = self
                .preload_cancel
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            g.cancel();
            *g = next_cancel.clone();
        }
        let _ = self.tx.send(EngineCommand::PreloadNext {
            track_id,
            source,
            cancel: next_cancel,
        });
    }

    pub fn play(&self) {
        let _ = self.tx.send(EngineCommand::Play);
    }

    pub fn pause(&self) {
        let _ = self.tx.send(EngineCommand::Pause);
    }

    pub fn stop(&self) {
        self.active_cancel
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .cancel();
        let _ = self.tx.send(EngineCommand::Stop);
    }

    pub fn seek(&self, seconds: f64) {
        let _ = self.tx.send(EngineCommand::Seek(seconds));
    }

    pub fn fade_seek(&self, seconds: f64, fade_factor: f64, restore_after_ms: u64) {
        let _ = self.tx.send(EngineCommand::FadeSeek {
            seconds,
            fade_factor,
            restore_after_ms,
        });
    }

    pub fn set_volume(&self, volume: f64) {
        let _ = self.tx.send(EngineCommand::SetVolume(volume));
    }

    pub fn set_temp_volume_factor(&self, factor: f64) {
        let _ = self.tx.send(EngineCommand::SetTempVolumeFactor(factor));
    }

    pub fn set_rates(&self, user_rate: f64, party_micro_ratio: f64) {
        let _ = self.tx.send(EngineCommand::SetRates {
            user_rate,
            party_micro_ratio,
        });
    }

    pub fn set_dsp(&self, dsp: NativeDspSettings) {
        let _ = self.tx.send(EngineCommand::SetDsp(dsp));
    }

    pub fn set_audio_quality(&self, quality: AudioQualityPreference) {
        let _ = self.tx.send(EngineCommand::SetQuality(quality));
    }

    #[cfg(any(debug_assertions, feature = "e2e"))]
    pub fn arm_force_403_once(&self) -> bool {
        if let Some(handles) = self
            .active_http_handles
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            handles.force_403_once.store(true, Ordering::SeqCst);
            return true;
        }
        false
    }

    pub fn shutdown(&self) {
        self.active_cancel
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .cancel();
        self.preload_cancel
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .cancel();
        let _ = self.tx.send(EngineCommand::Shutdown);
        if let Some(t) = self.thread.lock().unwrap_or_else(|e| e.into_inner()).take() {
            let _ = t.join();
        }
    }
}

impl Drop for NativeAudioEngine {
    fn drop(&mut self) {
        self.shutdown();
    }
}

struct AudioWorker {
    rt_handle: Handle,
    http: reqwest::Client,
    resolver: Arc<StreamResolver>,
    diagnostics: Arc<DiagnosticsBuffer>,
    clock: Arc<NativePositionClock>,
    on_event: EngineEventCallback,
    on_fft: FftCallback,
    allow_insecure_for_tests: bool,
    headless: bool,
    rx: mpsc::Receiver<EngineCommand>,
    #[cfg(any(debug_assertions, feature = "e2e"))]
    active_http_handles: Arc<Mutex<Option<HttpSourceHandles>>>,
    fft: NativeFftAnalyzer,
    playing_flag: Arc<AtomicBool>,
    recovery_stats: Arc<Mutex<NativeRecoverySnapshot>>,
    output: Option<OutputHandle>,
    device_watcher: Option<DeviceWatcher>,
    last_device_epoch: u64,
    active: Option<ActiveTrack>,
    preload: Option<PreloadedTrack>,
    dsp: DspChain,
    resampler: CubicResampler,
    stretcher: Box<dyn TimeStretcher>,
    quality: AudioQualityPreference,
    playing: bool,
    user_rate: f64,
    party_micro_ratio: f64,
    volume: f64,
    temp_volume_factor: f64,
    fade_restore_at: Option<Instant>,
    decode_buf: Vec<f32>,
    resample_buf: Vec<f32>,
    stretch_buf: Vec<f32>,
    pending_out: Vec<f32>,
    pending_out_pos: usize,
    first_frame_pending: bool,
    load_started_at: Option<Instant>,
    running: bool,
    current_dsp: NativeDspSettings,
}

impl AudioWorker {
    #[inline]
    fn set_active_http_handles(
        &self,
        #[allow(unused_variables)] handles: Option<HttpSourceHandles>,
    ) {
        #[cfg(any(debug_assertions, feature = "e2e"))]
        {
            *self
                .active_http_handles
                .lock()
                .unwrap_or_else(|e| e.into_inner()) = handles;
        }
    }

    fn ensure_output(&mut self) -> &mut OutputHandle {
        if self.output.is_none() {
            let out = OutputHandle::open_default_device(
                self.clock.consumed_frames_handle(),
                self.clock.ring_buffered_frames_handle(),
                self.headless,
            );
            let sr = out.sample_rate;
            self.clock.set_output_sample_rate(sr);
            self.dsp.set_sample_rate(sr);
            self.stretcher.set_sample_rate(sr);
            let in_sr = self
                .active
                .as_ref()
                .map(|a| a.decoder.sample_rate)
                .unwrap_or(sr);
            self.resampler.set_rates(in_sr, sr);
            self.output = Some(out);
        }
        self.output.as_mut().unwrap()
    }

    fn effective_rate(&self) -> f64 {
        (self.user_rate * self.party_micro_ratio).clamp(0.5, 2.0)
    }

    fn set_playing_state(&mut self, playing: bool) {
        self.playing = playing;
        self.playing_flag.store(playing, Ordering::Relaxed);
        if let Some(out) = &self.output {
            out.rt_playing.store(playing, Ordering::Release);
        }
        self.clock.set_playing(playing, self.effective_rate());
        (self.on_event)(if playing {
            NativeEngineEvent::Playing
        } else {
            NativeEngineEvent::Paused
        });
    }

    fn open_source(
        &self,
        source: &NativeTrackSource,
        cancel: CancelToken,
        byte_offset_override: Option<u64>,
    ) -> Result<OpenedSource, String> {
        match source {
            NativeTrackSource::LocalFile {
                path,
                root_dir,
                track_id,
                duration_hint_s,
                ..
            } => {
                let file = open_contained_local_file(path, root_dir)
                    .map_err(|e| format!("failed to open local audio file: {e}"))?;
                let ext = path
                    .extension()
                    .and_then(|e| e.to_str())
                    .map(|s| s.to_ascii_lowercase());
                let decoded = DecodedStream::open(Box::new(file), ext.as_deref(), None, None)?;
                Ok((track_id.clone(), decoded, None, None, *duration_hint_s))
            }
            NativeTrackSource::RemoteStream {
                track,
                stream,
                duration_hint_s,
                ..
            } => {
                let ua = self.resolver.client_user_agent_for(&stream.client_name);
                let mut http_src = HttpRangeMediaSource::open(
                    self.rt_handle.clone(),
                    self.http.clone(),
                    stream.url.clone(),
                    ua.clone(),
                    cancel,
                    self.allow_insecure_for_tests,
                )
                .map_err(|e| format!("http stream open failed: {e}"))?;
                if let Some(offset) = byte_offset_override {
                    let _ = http_src.set_initial_offset(offset);
                }
                let (ext_hint, mime_hint) =
                    hint_for_itag_and_mime(stream.itag, http_src.content_type());
                let meta = StreamProbeMeta {
                    itag: stream.itag,
                    mime_hint: mime_hint.to_string(),
                    content_length: http_src.content_length(),
                    accepts_ranges: http_src.is_accepts_ranges(),
                    url: stream.url.clone(),
                    user_agent: ua,
                };
                let handles = http_src.clone_handles();
                let expired_flag = Arc::clone(&handles.expired_403);
                let decoded = DecodedStream::open(
                    Box::new(http_src),
                    Some(ext_hint),
                    Some(mime_hint),
                    Some(expired_flag),
                )?;
                Ok((
                    track.id.clone(),
                    decoded,
                    Some(meta),
                    Some(handles),
                    *duration_hint_s,
                ))
            }
        }
    }

    fn clear_audio_buffers(&mut self) {
        self.pending_out.clear();
        self.pending_out_pos = 0;
        self.resampler.reset();
        self.stretcher.reset();
        self.dsp.reset();
        if let Some(out) = &self.output {
            out.reset_ring.store(true, Ordering::Release);
        }
    }

    fn run(&mut self) {
        while self.running {
            // Drain all pending commands first so Skip/Load/Pause feel instantaneous.
            loop {
                match self.rx.try_recv() {
                    Ok(cmd) => self.handle_command(cmd),
                    Err(mpsc::TryRecvError::Empty) => break,
                    Err(mpsc::TryRecvError::Disconnected) => {
                        self.running = false;
                        break;
                    }
                }
                if !self.running {
                    break;
                }
            }
            if !self.running {
                break;
            }

            if let Some(restore_at) = self.fade_restore_at {
                if Instant::now() >= restore_at {
                    self.fade_restore_at = None;
                    self.temp_volume_factor = 1.0;
                    self.dsp
                        .set_volume_linear(self.volume, self.temp_volume_factor);
                }
            }

            // Detect device change (StreamError OR default device change with old device alive).
            let mut swap_reason: Option<&'static str> = None;
            if let Some(out) = &self.output {
                if out.stream_error.swap(false, Ordering::AcqRel) {
                    swap_reason = Some("stream_error");
                }
            }
            if swap_reason.is_none() {
                if let Some(dw) = &self.device_watcher {
                    let cur_epoch = dw.epoch();
                    if cur_epoch != self.last_device_epoch {
                        self.last_device_epoch = cur_epoch;
                        swap_reason = Some("default_device_changed");
                    }
                }
            }
            if let Some(reason) = swap_reason {
                self.hot_swap_output_device(reason);
            }

            if !self.playing || self.active.is_none() {
                std::thread::sleep(WORKER_IDLE_POLL);
                continue;
            }

            // Push pending DSP'd samples into ring buffer before decoding more.
            if self.pending_out_pos < self.pending_out.len() {
                self.flush_pending_to_ring();
                if self.pending_out_pos < self.pending_out.len() {
                    std::thread::sleep(Duration::from_millis(2));
                    continue;
                }
            }

            // Decode next packet from active track.
            let step = match self.active.as_mut() {
                Some(active) => {
                    if active.cancel.is_cancelled() {
                        continue;
                    }
                    self.decode_buf.clear();
                    active.decoder.next_stereo_packet(&mut self.decode_buf)
                }
                None => continue,
            };

            match step {
                DecodePacketResult::Samples { frames, pts_secs } => {
                    if frames == 0 {
                        continue;
                    }
                    self.process_decoded_chunk(pts_secs);
                }
                DecodePacketResult::Eof => {
                    let should_emit = {
                        if let Some(active) = self.active.as_mut() {
                            active.reached_eof = true;
                        }
                        true
                    };
                    if should_emit {
                        self.set_playing_state(false);
                        self.active = None;
                        self.set_active_http_handles(None);
                        (self.on_event)(NativeEngineEvent::Ended);
                    }
                }
                DecodePacketResult::Cancelled => {
                    self.active = None;
                    self.set_active_http_handles(None);
                    continue;
                }
                DecodePacketResult::Recoverable403 => {
                    self.recover_active_stream_403();
                }
                DecodePacketResult::Fatal(err) => {
                    let safe = redact_sensitive_data(&err);
                    self.diagnostics
                        .log("native_audio", &format!("Decode error: {safe}"));
                    self.set_playing_state(false);
                    self.active = None;
                    self.set_active_http_handles(None);
                    (self.on_event)(NativeEngineEvent::Error(safe));
                }
            }
        }
    }

    fn process_decoded_chunk(&mut self, _pts_secs: Option<f64>) {
        // 1. Sample rate conversion + Party ±1.5% micro-stretch (bypassed if identity).
        self.resample_buf.clear();
        self.resampler
            .process(&self.decode_buf, &mut self.resample_buf);

        // 2. WSOLA time-stretch for user speed 0.5x–2.0x (bypassed at 1.0x).
        self.stretch_buf.clear();
        self.stretcher
            .process(&self.resample_buf, &mut self.stretch_buf);
        self.clock
            .set_stretcher_latency_seconds(self.stretcher.latency_seconds());

        if self.stretch_buf.is_empty() {
            return;
        }

        // 3. EQ / Bass Boost / Loudness / Linear Volume / Soft-knee Limiter.
        self.dsp.process_stereo_in_place(&mut self.stretch_buf);

        // 4. On-demand 24-bar FFT (zero work when unsubscribed/hidden/paused).
        if let Some(bars) = self.fft.push_stereo_and_maybe_compute(&self.stretch_buf) {
            (self.on_fft)(bars);
        }

        // 5. Stage for lock-free ring buffer push.
        self.pending_out.clear();
        self.pending_out.extend_from_slice(&self.stretch_buf);
        self.pending_out_pos = 0;

        if self.first_frame_pending {
            self.first_frame_pending = false;
            if let Some(active) = &self.active {
                let lat_ms = self
                    .load_started_at
                    .take()
                    .map(|t| t.elapsed().as_millis() as u64)
                    .unwrap_or(0);
                (self.on_event)(NativeEngineEvent::FirstFrameReady {
                    track_id: active.track_id.clone(),
                    latency_ms: lat_ms,
                });
            }
        }

        self.flush_pending_to_ring();
    }

    fn flush_pending_to_ring(&mut self) {
        let _ = self.ensure_output();
        let Some(out) = self.output.as_mut() else {
            return;
        };
        while self.pending_out_pos + 1 < self.pending_out.len() {
            if out.producer.slots() < 2 {
                break;
            }
            let l = self.pending_out[self.pending_out_pos];
            let r = self.pending_out[self.pending_out_pos + 1];
            if out.producer.push(l).is_err() || out.producer.push(r).is_err() {
                break;
            }
            self.pending_out_pos += 2;
        }
        if self.pending_out_pos >= self.pending_out.len() {
            self.pending_out.clear();
            self.pending_out_pos = 0;
        }
    }

    fn hot_swap_output_device(&mut self, reason: &str) {
        let was_playing = self.playing;
        let saved_pos = self.clock.position_seconds();
        // Drop old stream cleanly before opening the new default device.
        self.output = None;
        let out = OutputHandle::open_default_device(
            self.clock.consumed_frames_handle(),
            self.clock.ring_buffered_frames_handle(),
            self.headless,
        );
        let new_sr = out.sample_rate;
        let new_ch = out.channels;
        out.rt_playing.store(was_playing, Ordering::Release);
        self.output = Some(out);

        self.clock.set_output_sample_rate(new_sr);
        self.dsp.set_sample_rate(new_sr);
        self.stretcher.set_sample_rate(new_sr);
        if let Some(active) = &self.active {
            self.resampler.set_rates(active.decoder.sample_rate, new_sr);
        }
        self.clear_audio_buffers();
        self.clock
            .anchor_decoded_position(saved_pos, self.effective_rate());
        self.diagnostics.log(
            "native_audio",
            &format!("Audio device hot-swapped ({reason}): {new_sr} Hz, {new_ch} ch"),
        );
        (self.on_event)(NativeEngineEvent::DeviceHotSwapped {
            sample_rate: new_sr,
            channels: new_ch,
            reason: reason.to_string(),
        });
    }

    fn handle_command(&mut self, cmd: EngineCommand) {
        match cmd {
            EngineCommand::Load {
                source,
                resume_at_seconds,
                auto_play,
                dsp,
                user_rate,
                party_micro_ratio,
                volume,
                temp_volume_factor,
                cancel,
            } => {
                self.load_started_at = Some(Instant::now());
                self.first_frame_pending = true;
                self.user_rate = user_rate.clamp(0.5, 2.0);
                self.party_micro_ratio = party_micro_ratio.clamp(0.95, 1.05);
                self.volume = volume.clamp(0.0, 1.0);
                self.temp_volume_factor = temp_volume_factor.clamp(0.0, 1.0);
                self.current_dsp = dsp;
                self.dsp.set_dsp(&dsp);
                self.dsp
                    .set_volume_linear(self.volume, self.temp_volume_factor);
                self.stretcher.set_rate(self.user_rate);
                self.resampler.set_micro_ratio(self.party_micro_ratio);

                let requested_track_id = match &source {
                    NativeTrackSource::LocalFile { track_id, .. } => track_id.as_str(),
                    NativeTrackSource::RemoteStream { track, .. } => track.id.as_str(),
                };

                // Fast-path: consume preloaded track decoder & first decoded frames!
                let preload_hit = self
                    .preload
                    .take()
                    .filter(|p| p.track_id == requested_track_id && resume_at_seconds <= 0.1);

                let opened = if let Some(pre) = preload_hit {
                    Ok((
                        pre.track_id,
                        pre.decoder,
                        pre.probe_meta,
                        pre._http_handles,
                        pre.duration_hint_s,
                        pre.source,
                        pre.cancel,
                        pre.initial_stereo_pcm,
                    ))
                } else {
                    self.open_source(&source, cancel.clone(), None).map(
                        |(tid, dec, meta, handles, hint)| {
                            (tid, dec, meta, handles, hint, source, cancel, Vec::new())
                        },
                    )
                };

                match opened {
                    Ok((
                        track_id,
                        mut decoder,
                        probe_meta,
                        http_handles,
                        duration_hint_s,
                        src,
                        tok,
                        pre_pcm,
                    )) => {
                        let out_sr = self.ensure_output().sample_rate;
                        self.resampler.set_rates(decoder.sample_rate, out_sr);
                        self.resampler.set_micro_ratio(self.party_micro_ratio);
                        self.clear_audio_buffers();

                        let effective_dur = decoder.duration_secs.or(duration_hint_s);
                        if let Some(d) = effective_dur {
                            if d > 0.0 {
                                (self.on_event)(NativeEngineEvent::Duration(d));
                            }
                        }
                        self.clock
                            .reset_for_track(effective_dur.unwrap_or(0.0), resume_at_seconds);

                        if resume_at_seconds > 0.1 {
                            match decoder.seek_seconds(resume_at_seconds, effective_dur) {
                                SeekOutcome::Seeked(actual) => {
                                    self.clock
                                        .anchor_decoded_position(actual, self.effective_rate());
                                }
                                SeekOutcome::ReachedEof => {
                                    self.active = None;
                                    self.set_playing_state(false);
                                    (self.on_event)(NativeEngineEvent::Ended);
                                    return;
                                }
                                SeekOutcome::Cancelled => {
                                    self.active = None;
                                    return;
                                }
                                SeekOutcome::Recoverable403 => {
                                    self.active = Some(ActiveTrack {
                                        track_id,
                                        source: src,
                                        decoder,
                                        probe_meta,
                                        _http_handles: http_handles,
                                        cancel: tok,
                                        duration_hint_s,
                                        reached_eof: false,
                                        recovery_attempts: 0,
                                    });
                                    self.recover_active_stream_403();
                                    return;
                                }
                                SeekOutcome::Failed(_) => {}
                            }
                        } else {
                            self.clock
                                .anchor_decoded_position(resume_at_seconds, self.effective_rate());
                        }

                        self.set_active_http_handles(http_handles.clone());
                        self.active = Some(ActiveTrack {
                            track_id,
                            source: src,
                            decoder,
                            probe_meta,
                            _http_handles: http_handles,
                            cancel: tok,
                            duration_hint_s,
                            reached_eof: false,
                            recovery_attempts: 0,
                        });
                        if !pre_pcm.is_empty() {
                            self.decode_buf.clear();
                            self.decode_buf.extend_from_slice(&pre_pcm);
                            self.process_decoded_chunk(Some(0.0));
                        }
                        self.set_playing_state(auto_play);
                    }
                    Err(err) => {
                        let safe = redact_sensitive_data(&err);
                        self.active = None;
                        self.set_active_http_handles(None);
                        self.set_playing_state(false);
                        (self.on_event)(NativeEngineEvent::Error(safe));
                    }
                }
            }
            EngineCommand::PreloadNext {
                track_id,
                source,
                cancel,
            } => {
                if let Ok((tid, mut decoder, probe_meta, http_handles, duration_hint_s)) =
                    self.open_source(&source, cancel.clone(), None)
                {
                    let mut pre_pcm = Vec::new();
                    while pre_pcm.len() < MAX_PRELOAD_STEREO_SAMPLES && !cancel.is_cancelled() {
                        match decoder.next_stereo_packet(&mut pre_pcm) {
                            DecodePacketResult::Samples { .. } => {}
                            _ => break,
                        }
                    }
                    if !cancel.is_cancelled() {
                        self.preload = Some(PreloadedTrack {
                            track_id: if tid.is_empty() { track_id } else { tid },
                            source,
                            decoder,
                            probe_meta,
                            _http_handles: http_handles,
                            cancel,
                            initial_stereo_pcm: pre_pcm,
                            duration_hint_s,
                        });
                    }
                }
            }
            EngineCommand::Play => {
                if self.active.is_some() {
                    self.set_playing_state(true);
                }
            }
            EngineCommand::Pause => {
                self.set_playing_state(false);
            }
            EngineCommand::Stop => {
                self.active = None;
                self.preload = None;
                self.set_active_http_handles(None);
                self.clear_audio_buffers();
                self.clock.seek_optimistic(0.0);
                self.set_playing_state(false);
            }
            EngineCommand::Seek(target_s) => {
                self.execute_seek(target_s);
            }
            EngineCommand::FadeSeek {
                seconds,
                fade_factor,
                restore_after_ms,
            } => {
                self.temp_volume_factor = fade_factor.clamp(0.0, 1.0);
                self.dsp
                    .set_volume_linear(self.volume, self.temp_volume_factor);
                self.execute_seek(seconds);
                self.fade_restore_at =
                    Some(Instant::now() + Duration::from_millis(restore_after_ms));
            }
            EngineCommand::SetVolume(vol) => {
                self.volume = vol.clamp(0.0, 1.0);
                self.dsp
                    .set_volume_linear(self.volume, self.temp_volume_factor);
            }
            EngineCommand::SetTempVolumeFactor(factor) => {
                self.temp_volume_factor = factor.clamp(0.0, 1.0);
                self.fade_restore_at = None;
                self.dsp
                    .set_volume_linear(self.volume, self.temp_volume_factor);
            }
            EngineCommand::SetRates {
                user_rate,
                party_micro_ratio,
            } => {
                self.user_rate = user_rate.clamp(0.5, 2.0);
                self.party_micro_ratio = party_micro_ratio.clamp(0.95, 1.05);
                self.stretcher.set_rate(self.user_rate);
                self.resampler.set_micro_ratio(self.party_micro_ratio);
                self.clock.set_rate(self.effective_rate());
            }
            EngineCommand::SetDsp(dsp) => {
                self.current_dsp = dsp;
                self.dsp.set_dsp(&dsp);
            }
            EngineCommand::SetQuality(q) => {
                self.quality = q;
            }
            EngineCommand::Shutdown => {
                self.running = false;
                self.playing = false;
                self.playing_flag.store(false, Ordering::Relaxed);
                self.active = None;
                self.preload = None;
                self.output = None;
            }
        }
    }

    fn execute_seek(&mut self, target_s: f64) {
        let outcome = {
            let Some(active) = self.active.as_mut() else {
                return;
            };
            let dur = active.decoder.duration_secs.or(active.duration_hint_s);
            active.decoder.seek_seconds(target_s, dur)
        };
        match outcome {
            SeekOutcome::Seeked(actual) => {
                self.clear_audio_buffers();
                self.clock
                    .anchor_decoded_position(actual, self.effective_rate());
            }
            SeekOutcome::ReachedEof => {
                self.active = None;
                self.set_playing_state(false);
                (self.on_event)(NativeEngineEvent::Ended);
            }
            SeekOutcome::Cancelled => {
                self.active = None;
            }
            SeekOutcome::Recoverable403 => {
                self.recover_active_stream_403();
            }
            SeekOutcome::Failed(err) => {
                let safe = redact_sensitive_data(&err);
                self.diagnostics
                    .log("native_audio", &format!("Seek failed: {safe}"));
            }
        }
    }

    fn recover_active_stream_403(&mut self) {
        let gap_start = Instant::now();
        let resume_pos = self.clock.position_seconds();
        let Some((track, failed_stream, old_meta, cancel, attempts)) =
            self.active.as_ref().and_then(|a| {
                if let NativeTrackSource::RemoteStream { track, stream, .. } = &a.source {
                    Some((
                        track.clone(),
                        stream.clone(),
                        a.probe_meta.clone(),
                        a.cancel.clone(),
                        a.recovery_attempts,
                    ))
                } else {
                    None
                }
            })
        else {
            self.set_playing_state(false);
            (self.on_event)(NativeEngineEvent::Error(crate::i18n::encode_i18n_msg(
                "rust.audio.localReadError",
                &[],
            )));
            return;
        };

        if attempts >= 2 {
            self.set_playing_state(false);
            self.active = None;
            (self.on_event)(NativeEngineEvent::Error(crate::i18n::encode_i18n_msg(
                "rust.audio.recovery403Exhausted",
                &[],
            )));
            return;
        }
        if cancel.is_cancelled() {
            return;
        }

        let was_opus = matches!(failed_stream.itag, 249..=251);
        self.resolver
            .report_stream_failure(Some(&track.id), Some(&failed_stream.url));
        self.resolver.invalidate_track_cache(&track.id);

        // Exclude failed client on re-resolution; when recovering from Opus, also allow
        // automatic fallback to itag 140 AAC.
        let mut exclude_clients = Vec::new();
        if !failed_stream.client_name.trim().is_empty() {
            exclude_clients.push(failed_stream.client_name.trim().to_ascii_uppercase());
        }
        let mut fell_back_to_aac = false;

        let fresh_res: Result<StreamResult, String> = self.rt_handle.block_on(async {
            match self
                .resolver
                .resolve_stream_with_quality(&track, &exclude_clients, self.quality)
                .await
            {
                Ok(s) => Ok(s),
                Err(_) if was_opus => {
                    // Explicit automatic fallback Opus -> AAC (Auto quality, exclude VISIONOS)
                    if !exclude_clients.iter().any(|c| c == "VISIONOS") {
                        exclude_clients.push("VISIONOS".to_string());
                    }
                    self.resolver
                        .resolve_stream_with_quality(
                            &track,
                            &exclude_clients,
                            AudioQualityPreference::Auto,
                        )
                        .await
                        .map_err(|e| redact_sensitive_data(&e.to_string()))
                }
                Err(e) => Err(redact_sensitive_data(&e.to_string())),
            }
        });

        let fresh_stream = match fresh_res {
            Ok(s) => {
                if was_opus && matches!(s.itag, 139..=141) {
                    fell_back_to_aac = true;
                }
                s
            }
            Err(err) => {
                self.diagnostics
                    .log("native_audio", &format!("403 recovery failed: {err}"));
                self.set_playing_state(false);
                self.active = None;
                (self.on_event)(NativeEngineEvent::Error(crate::i18n::encode_i18n_msg(
                    "rust.audio.recovery403Failed",
                    &[("error", stave_core::redact_sensitive_data(&err.to_string()))],
                )));
                return;
            }
        };

        let fresh_source = NativeTrackSource::RemoteStream {
            track: track.clone(),
            stream: fresh_stream.clone(),
            duration_hint_s: self.active.as_ref().and_then(|a| a.duration_hint_s),
            recommended_gain_db: self.current_dsp.recommended_gain_db,
        };

        let (ext_hint, _mime_hint) = hint_for_itag_and_mime(fresh_stream.itag, None);
        match self.open_source(&fresh_source, cancel.clone(), None) {
            Ok((track_id, mut decoder, new_meta, http_handles, duration_hint_s)) => {
                let reprobed = match (&old_meta, &new_meta) {
                    (Some(old), Some(fresh)) => must_reprobe_after_recovery(old, fresh),
                    _ => true,
                };
                let effective_dur = decoder.duration_secs.or(duration_hint_s);
                if resume_pos > 0.1 {
                    let _ = decoder.seek_seconds(resume_pos, effective_dur);
                }
                let out_sr = self.ensure_output().sample_rate;
                self.resampler.set_rates(decoder.sample_rate, out_sr);
                self.clear_audio_buffers();
                self.clock
                    .anchor_decoded_position(resume_pos, self.effective_rate());
                self.set_active_http_handles(http_handles.clone());
                self.active = Some(ActiveTrack {
                    track_id: track_id.clone(),
                    source: fresh_source,
                    decoder,
                    probe_meta: new_meta,
                    _http_handles: http_handles,
                    cancel,
                    duration_hint_s,
                    reached_eof: false,
                    recovery_attempts: attempts + 1,
                });
                let gap_ms = gap_start.elapsed().as_millis() as u64;
                let container = if ext_hint == "webm" {
                    "webm/opus".to_string()
                } else {
                    "mp4/aac".to_string()
                };
                {
                    let mut rs = self
                        .recovery_stats
                        .lock()
                        .unwrap_or_else(|e| e.into_inner());
                    rs.total_recoveries = rs.total_recoveries.saturating_add(1);
                    rs.last_container = container.clone();
                    rs.last_gap_ms = gap_ms;
                    rs.last_fell_back_to_aac = fell_back_to_aac;
                }
                self.diagnostics.log(
                    "native_audio",
                    &format!(
                        "Recovered from 403 ({container}) in {gap_ms} ms (reprobed={reprobed}, fallback_aac={fell_back_to_aac})"
                    ),
                );
                (self.on_event)(NativeEngineEvent::Recovered403 {
                    container,
                    gap_ms,
                    fell_back_to_aac,
                    reprobed,
                    track_id,
                });
            }
            Err(err) => {
                let safe = redact_sensitive_data(&err);
                self.set_playing_state(false);
                self.active = None;
                (self.on_event)(NativeEngineEvent::Error(format!(
                    "Re-open post 403 fallito: {safe}"
                )));
            }
        }
    }
}
