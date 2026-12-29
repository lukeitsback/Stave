use std::f32::consts::PI;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

pub const FFT_SIZE: usize = 256;
pub const BIN_COUNT: usize = FFT_SIZE / 2; // 128
pub const BAR_COUNT: usize = 24;
const USABLE_BINS: usize = 92; // floor(128 * 0.72), matching VisualizerCanvas.svelte
const SMOOTHING: f32 = 0.78;
const MIN_DB: f32 = -100.0;
const MAX_DB: f32 = -30.0;
const EMIT_INTERVAL: Duration = Duration::from_millis(33); // ~30 FPS

/// Lightweight pure-Rust 256-sample Radix-2 FFT producing 24 smoothed bars (`0..=255`).
/// Gated by an `AtomicBool`: when disabled (hidden/paused/unsubscribed), pushing samples
/// costs a single relaxed atomic load and zero allocations or trigonometry.
pub struct NativeFftAnalyzer {
    enabled: Arc<AtomicBool>,
    hann: [f32; FFT_SIZE],
    ring: [f32; FFT_SIZE],
    write_pos: usize,
    filled: usize,
    prev_mags: [f32; BIN_COUNT],
    last_emit: Instant,
    work_re: [f32; FFT_SIZE],
    work_im: [f32; FFT_SIZE],
}

impl NativeFftAnalyzer {
    pub fn new(enabled: Arc<AtomicBool>) -> Self {
        let mut hann = [0.0_f32; FFT_SIZE];
        for (i, slot) in hann.iter_mut().enumerate() {
            *slot = 0.5 * (1.0 - (2.0 * PI * i as f32 / (FFT_SIZE - 1) as f32).cos());
        }
        Self {
            enabled,
            hann,
            ring: [0.0; FFT_SIZE],
            write_pos: 0,
            filled: 0,
            prev_mags: [0.0; BIN_COUNT],
            last_emit: Instant::now() - EMIT_INTERVAL,
            work_re: [0.0; FFT_SIZE],
            work_im: [0.0; FFT_SIZE],
        }
    }

    pub fn is_enabled(&self) -> bool {
        self.enabled.load(Ordering::Relaxed)
    }

    pub fn push_stereo_and_maybe_compute(&mut self, stereo: &[f32]) -> Option<[u8; BAR_COUNT]> {
        if !self.enabled.load(Ordering::Relaxed) {
            return None;
        }
        let frames = stereo.len() / 2;
        for f in 0..frames {
            let mono = 0.5 * (stereo[f * 2] + stereo[f * 2 + 1]);
            self.ring[self.write_pos] = mono;
            self.write_pos = (self.write_pos + 1) & (FFT_SIZE - 1);
            if self.filled < FFT_SIZE {
                self.filled += 1;
            }
        }
        if self.filled < FFT_SIZE {
            return None;
        }
        let now = Instant::now();
        if now.duration_since(self.last_emit) < EMIT_INTERVAL {
            return None;
        }
        self.last_emit = now;
        Some(self.compute_bars())
    }

    fn compute_bars(&mut self) -> [u8; BAR_COUNT] {
        // Copy ring in chronological order with Hann window applied.
        for i in 0..FFT_SIZE {
            let idx = (self.write_pos + i) & (FFT_SIZE - 1);
            self.work_re[i] = self.ring[idx] * self.hann[i];
            self.work_im[i] = 0.0;
        }

        // Bit-reversal permutation.
        let mut j = 0usize;
        for i in 1..FFT_SIZE {
            let mut bit = FFT_SIZE >> 1;
            while j & bit != 0 {
                j ^= bit;
                bit >>= 1;
            }
            j ^= bit;
            if i < j {
                self.work_re.swap(i, j);
                self.work_im.swap(i, j);
            }
        }

        // Iterative Cooley-Tukey Radix-2 butterflies.
        let mut len = 2usize;
        while len <= FFT_SIZE {
            let ang = -2.0 * PI / len as f32;
            let wlen_re = ang.cos();
            let wlen_im = ang.sin();
            let half = len >> 1;
            let mut i = 0;
            while i < FFT_SIZE {
                let mut w_re = 1.0_f32;
                let mut w_im = 0.0_f32;
                for k in 0..half {
                    let u_re = self.work_re[i + k];
                    let u_im = self.work_im[i + k];
                    let v_re =
                        self.work_re[i + k + half] * w_re - self.work_im[i + k + half] * w_im;
                    let v_im =
                        self.work_re[i + k + half] * w_im + self.work_im[i + k + half] * w_re;
                    self.work_re[i + k] = u_re + v_re;
                    self.work_im[i + k] = u_im + v_im;
                    self.work_re[i + k + half] = u_re - v_re;
                    self.work_im[i + k + half] = u_im - v_im;
                    let next_re = w_re * wlen_re - w_im * wlen_im;
                    w_im = w_re * wlen_im + w_im * wlen_re;
                    w_re = next_re;
                }
                i += len;
            }
            len <<= 1;
        }

        let scale = 1.0 / FFT_SIZE as f32;
        let mut bins_u8 = [0u8; BIN_COUNT];
        for (b, slot) in bins_u8.iter_mut().enumerate() {
            let mag = (self.work_re[b] * self.work_re[b] + self.work_im[b] * self.work_im[b])
                .sqrt()
                * scale;
            let smoothed = SMOOTHING * self.prev_mags[b] + (1.0 - SMOOTHING) * mag;
            self.prev_mags[b] = smoothed;
            let db = if smoothed > 1e-10 {
                20.0 * smoothed.log10()
            } else {
                MIN_DB
            };
            let norm = ((db - MIN_DB) / (MAX_DB - MIN_DB)).clamp(0.0, 1.0);
            *slot = (norm * 255.0).round() as u8;
        }

        let mut bars = [0u8; BAR_COUNT];
        for (i, bar) in bars.iter_mut().enumerate() {
            let start = (i * USABLE_BINS) / BAR_COUNT;
            let end = (((i + 1) * USABLE_BINS) / BAR_COUNT)
                .max(start + 1)
                .min(BIN_COUNT);
            let mut sum = 0u32;
            let mut count = 0u32;
            for &v in &bins_u8[start..end] {
                sum += u32::from(v);
                count += 1;
            }
            *bar = sum.checked_div(count).unwrap_or(0) as u8;
        }
        bars
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fft_returns_none_when_disabled_and_peaks_on_sine_when_enabled() {
        let enabled = Arc::new(AtomicBool::new(false));
        let mut fft = NativeFftAnalyzer::new(Arc::clone(&enabled));
        let mut stereo = Vec::with_capacity(FFT_SIZE * 2);
        for i in 0..FFT_SIZE {
            // Bin ~16 at 48 kHz => 3000 Hz
            let s = (2.0 * PI * 16.0 * i as f32 / FFT_SIZE as f32).sin() * 0.8;
            stereo.push(s);
            stereo.push(s);
        }
        assert!(fft.push_stereo_and_maybe_compute(&stereo).is_none());

        enabled.store(true, Ordering::SeqCst);
        let bars = fft
            .push_stereo_and_maybe_compute(&stereo)
            .expect("expected 24 bars");
        assert!(bars.iter().any(|&v| v > 120));
        let peak_bar = bars
            .iter()
            .enumerate()
            .max_by_key(|(_, v)| **v)
            .map(|(i, _)| i)
            .unwrap();
        // Bin 16 out of USABLE_BINS 92 maps to bar ~4
        assert!((3..=5).contains(&peak_bar), "peak_bar={peak_bar}");
    }
}
