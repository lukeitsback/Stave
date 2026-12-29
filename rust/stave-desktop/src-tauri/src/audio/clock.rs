use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

use crate::playback::clock::PositionClock;

struct NativeClockAnchor {
    anchor_media_s: f64,
    anchor_consumed_frames: u64,
    out_sample_rate: f64,
    duration_s: f64,
    playing: bool,
    effective_rate: f64,
    stretcher_latency_s: f64,
}

/// Authoritative playback position clock driven by consumed WASAPI output frames
/// minus ring-buffer and stretcher latency.
///
/// The CPAL real-time callback updates ONLY `consumed_frames` (`AtomicU64`) and
/// `ring_buffered_frames` (`AtomicUsize`), guaranteeing zero locks/allocations in RT audio.
pub struct NativePositionClock {
    consumed_frames: Arc<AtomicU64>,
    ring_buffered_frames: Arc<AtomicUsize>,
    anchor: Mutex<NativeClockAnchor>,
}

impl Default for NativePositionClock {
    fn default() -> Self {
        Self::new()
    }
}

impl NativePositionClock {
    pub fn new() -> Self {
        Self {
            consumed_frames: Arc::new(AtomicU64::new(0)),
            ring_buffered_frames: Arc::new(AtomicUsize::new(0)),
            anchor: Mutex::new(NativeClockAnchor {
                anchor_media_s: 0.0,
                anchor_consumed_frames: 0,
                out_sample_rate: 48_000.0,
                duration_s: 0.0,
                playing: false,
                effective_rate: 1.0,
                stretcher_latency_s: 0.0,
            }),
        }
    }

    pub fn consumed_frames_handle(&self) -> Arc<AtomicU64> {
        Arc::clone(&self.consumed_frames)
    }

    pub fn ring_buffered_frames_handle(&self) -> Arc<AtomicUsize> {
        Arc::clone(&self.ring_buffered_frames)
    }

    fn played_media_locked(&self, g: &NativeClockAnchor) -> f64 {
        let consumed = self.consumed_frames.load(Ordering::Acquire);
        let delta_frames = consumed.saturating_sub(g.anchor_consumed_frames);
        let out_sr = g.out_sample_rate.max(1.0);
        if g.playing {
            g.anchor_media_s + ((delta_frames as f64) / out_sr) * g.effective_rate
        } else {
            g.anchor_media_s
        }
    }

    fn compute_locked(&self, g: &NativeClockAnchor) -> f64 {
        let raw = self.played_media_locked(g);
        // Apply algorithmic stretcher latency strictly at read time so re-anchoring
        // on set_rate / set_playing never compounds or stalls on repeated updates.
        // Note: `consumed_frames` increments only inside the CPAL callback when frames
        // are popped from the ring and sent to WASAPI, so unread ring frames are already excluded.
        let pos = (raw - g.stretcher_latency_s).max(0.0);
        if g.duration_s > 0.0 {
            pos.clamp(0.0, g.duration_s)
        } else {
            pos
        }
    }

    pub fn set_output_sample_rate(&self, sample_rate: u32) {
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        let played = self.played_media_locked(&g);
        g.anchor_media_s = played;
        g.anchor_consumed_frames = self.consumed_frames.load(Ordering::Acquire);
        g.out_sample_rate = sample_rate.max(1) as f64;
    }

    pub fn set_stretcher_latency_seconds(&self, latency_s: f64) {
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        g.stretcher_latency_s = if latency_s.is_finite() && latency_s > 0.0 {
            latency_s
        } else {
            0.0
        };
    }

    pub fn anchor_decoded_position(&self, media_s: f64, effective_rate: f64) {
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        g.anchor_media_s = media_s.max(0.0);
        g.anchor_consumed_frames = self.consumed_frames.load(Ordering::Acquire);
        g.effective_rate = if effective_rate.is_finite() {
            effective_rate.clamp(0.5, 2.0)
        } else {
            1.0
        };
    }
}

impl PositionClock for NativePositionClock {
    fn position_seconds(&self) -> f64 {
        let g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        self.compute_locked(&g)
    }

    fn duration_seconds(&self) -> f64 {
        self.anchor
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .duration_s
    }

    fn is_playing(&self) -> bool {
        self.anchor
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .playing
    }

    fn report_renderer_sample(
        &self,
        position_s: f64,
        duration_s: Option<f64>,
        playing: bool,
        rate: f64,
    ) {
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(d) = duration_s {
            if d.is_finite() && d > 0.0 {
                g.duration_s = d;
            }
        }
        if position_s.is_finite() {
            g.anchor_media_s = if g.duration_s > 0.0 {
                position_s.clamp(0.0, g.duration_s)
            } else {
                position_s.max(0.0)
            };
        }
        g.anchor_consumed_frames = self.consumed_frames.load(Ordering::Acquire);
        g.playing = playing;
        g.effective_rate = if rate.is_finite() {
            rate.clamp(0.5, 2.0)
        } else {
            1.0
        };
    }

    fn set_playing(&self, playing: bool, rate: f64) {
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        let played = self.played_media_locked(&g);
        g.anchor_media_s = played;
        g.anchor_consumed_frames = self.consumed_frames.load(Ordering::Acquire);
        g.playing = playing;
        g.effective_rate = if rate.is_finite() {
            rate.clamp(0.5, 2.0)
        } else {
            1.0
        };
    }

    fn set_duration(&self, duration_s: f64) {
        if !duration_s.is_finite() || duration_s <= 0.0 {
            return;
        }
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        g.duration_s = duration_s;
        if g.anchor_media_s > duration_s {
            g.anchor_media_s = duration_s;
        }
    }

    fn set_rate(&self, rate: f64) {
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        let played = self.played_media_locked(&g);
        g.anchor_media_s = played;
        g.anchor_consumed_frames = self.consumed_frames.load(Ordering::Acquire);
        g.effective_rate = if rate.is_finite() {
            rate.clamp(0.5, 2.0)
        } else {
            1.0
        };
    }

    fn reset_for_track(&self, duration_s: f64, resume_at_s: f64) {
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        let dur = if duration_s.is_finite() && duration_s > 0.0 {
            duration_s
        } else {
            0.0
        };
        let pos = if resume_at_s.is_finite() && resume_at_s > 0.0 {
            if dur > 0.0 {
                resume_at_s.min(dur)
            } else {
                resume_at_s
            }
        } else {
            0.0
        };
        g.duration_s = dur;
        g.anchor_media_s = pos;
        g.anchor_consumed_frames = self.consumed_frames.load(Ordering::Acquire);
        g.playing = false;
        g.stretcher_latency_s = 0.0;
    }

    fn seek_optimistic(&self, target_s: f64) {
        if !target_s.is_finite() {
            return;
        }
        let mut g = self.anchor.lock().unwrap_or_else(|e| e.into_inner());
        let max = if g.duration_s > 0.0 {
            g.duration_s
        } else {
            target_s.max(0.0)
        };
        g.anchor_media_s = target_s.clamp(0.0, max);
        g.anchor_consumed_frames = self.consumed_frames.load(Ordering::Acquire);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_clock_tracks_frames_rates_and_latency_compensation() {
        let clock = NativePositionClock::new();
        clock.set_output_sample_rate(48_000);
        clock.reset_for_track(120.0, 10.0);
        clock.set_playing(true, 1.0);
        // Simulate 48,000 consumed frames (1.0 s) — ring buffer frames are NOT in consumed_frames.
        clock
            .ring_buffered_frames_handle()
            .store(4_800, Ordering::Release);
        clock
            .consumed_frames_handle()
            .store(48_000, Ordering::Release);
        let p = clock.position_seconds();
        assert!((p - 11.0).abs() < 1e-4, "p={p}");

        // Switch to 2.0x with 0.04 s stretcher latency; read-time subtraction must NOT compound on re-anchor.
        clock.set_stretcher_latency_seconds(0.04);
        clock.set_rate(2.0);
        clock.set_rate(2.0); // repeated update (e.g. Party drift tick) must never stall or subtract twice
        assert!((clock.position_seconds() - 10.96).abs() < 1e-4);

        clock
            .consumed_frames_handle()
            .store(96_000, Ordering::Release); // +1.0 s out at 2.0x -> +2.0 s media
        let p2 = clock.position_seconds();
        // expected played = 11.0 + 2.0 = 13.0; minus 0.04 s stretcher latency = 12.96
        assert!((p2 - 12.96).abs() < 1e-4, "p2={p2}");

        // Switch to 0.5x without stretcher latency
        clock.set_stretcher_latency_seconds(0.0);
        clock.set_rate(0.5);
        clock
            .consumed_frames_handle()
            .store(144_000, Ordering::Release); // +1.0 s out at 0.5x -> +0.5 s media
        let p3 = clock.position_seconds();
        assert!((p3 - 13.5).abs() < 1e-4, "p3={p3}");
    }
}
