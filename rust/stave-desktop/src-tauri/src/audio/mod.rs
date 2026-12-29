pub mod clock;
pub mod decoder;
pub mod device_watch;
pub mod dsp;
pub mod engine;
pub mod fft;
pub mod source;

use std::path::PathBuf;

use stave_core::{StreamResult, Track};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct NativeDspSettings {
    pub eq_enabled: bool,
    pub eq_gains: [f32; 5],
    pub bass_boost_db: f32,
    pub loudness_enabled: bool,
    pub loudness_db: Option<f32>,
    pub recommended_gain_db: f32,
}

impl Default for NativeDspSettings {
    fn default() -> Self {
        Self {
            eq_enabled: false,
            eq_gains: [0.0; 5],
            bass_boost_db: 0.0,
            loudness_enabled: true,
            loudness_db: None,
            recommended_gain_db: 0.0,
        }
    }
}

#[derive(Debug, Clone)]
#[allow(clippy::large_enum_variant)]
pub enum NativeTrackSource {
    LocalFile {
        path: PathBuf,
        root_dir: PathBuf,
        track_id: String,
        duration_hint_s: Option<f64>,
        loudness_db: Option<f32>,
        recommended_gain_db: f32,
    },
    RemoteStream {
        track: Track,
        stream: StreamResult,
        duration_hint_s: Option<f64>,
        recommended_gain_db: f32,
    },
}

#[derive(Debug, Clone)]
pub enum NativeEngineEvent {
    Playing,
    Paused,
    Duration(f64),
    Buffering(bool),
    Ended,
    Error(String),
    Recovered403 {
        container: String,
        gap_ms: u64,
        fell_back_to_aac: bool,
        reprobed: bool,
        track_id: String,
    },
    DeviceHotSwapped {
        sample_rate: u32,
        channels: u16,
        reason: String,
    },
    FirstFrameReady {
        track_id: String,
        latency_ms: u64,
    },
}
