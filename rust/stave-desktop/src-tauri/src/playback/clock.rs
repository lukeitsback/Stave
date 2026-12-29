//! Authoritative playback position clock abstraction.
//!
//! Implemented by the native WASAPI audio engine (`NativePositionClock`)
//! directly from consumed hardware frames so all consumers (lyrics, Party sync,
//! SMTC, Discord RPC, and UI tick emitter) share a single source of truth.

pub trait PositionClock: Send + Sync {
    fn position_seconds(&self) -> f64;
    fn duration_seconds(&self) -> f64;
    fn is_playing(&self) -> bool;
    fn report_renderer_sample(
        &self,
        position_s: f64,
        duration_s: Option<f64>,
        playing: bool,
        rate: f64,
    );
    fn set_playing(&self, playing: bool, rate: f64);
    fn set_duration(&self, duration_s: f64);
    fn set_rate(&self, rate: f64);
    fn reset_for_track(&self, duration_s: f64, resume_at_s: f64);
    fn seek_optimistic(&self, target_s: f64);
}
