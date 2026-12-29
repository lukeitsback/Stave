use std::f64::consts::PI;
use std::num::{NonZeroU16, NonZeroU32};

use wsola::TimeStretch;

pub const EQ_FREQUENCIES: [f64; 5] = [60.0, 230.0, 910.0, 3600.0, 14000.0];
pub const EQ_PEAKING_Q: f64 = 1.1;
pub const BASS_BOOST_FREQ: f64 = 80.0;
pub const SOFT_LIMITER_THRESHOLD_DB: f64 = -3.0;
pub const SOFT_LIMITER_CEILING_DB: f64 = -1.0;
pub const LOUDNESS_MIN_GAIN_DB: f32 = -15.0;
pub const LOUDNESS_MAX_GAIN_DB: f32 = 3.0;
const VOLUME_RAMP_SECONDS: f64 = 0.005; // 5 ms smooth ramp prevents zipper noise

#[inline]
pub fn db_to_linear(db: f64) -> f64 {
    10.0_f64.powf(db / 20.0)
}

#[inline]
pub fn linear_to_db(lin: f64) -> f64 {
    if lin <= 1e-12 {
        -120.0
    } else {
        20.0 * lin.log10()
    }
}

/// Exact parity with `src/lib/audioMath.ts::effectiveLoudnessLinearGain`.
pub fn effective_loudness_linear_gain(
    loudness_db: Option<f32>,
    recommended_gain_db: f32,
    enabled: bool,
) -> f32 {
    if !enabled || !recommended_gain_db.is_finite() {
        return 1.0;
    }
    let Some(ldb) = loudness_db else {
        return 1.0;
    };
    if !ldb.is_finite() {
        return 1.0;
    }
    let clamped = recommended_gain_db.clamp(LOUDNESS_MIN_GAIN_DB, LOUDNESS_MAX_GAIN_DB);
    db_to_linear(f64::from(clamped)) as f32
}

#[derive(Clone, Debug)]
pub struct BiquadStereo {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    z1_l: f64,
    z2_l: f64,
    z1_r: f64,
    z2_r: f64,
    bypass: bool,
}

impl BiquadStereo {
    pub fn identity() -> Self {
        Self {
            b0: 1.0,
            b1: 0.0,
            b2: 0.0,
            a1: 0.0,
            a2: 0.0,
            z1_l: 0.0,
            z2_l: 0.0,
            z1_r: 0.0,
            z2_r: 0.0,
            bypass: true,
        }
    }

    pub fn set_lowshelf(&mut self, sample_rate: f64, freq: f64, gain_db: f64) {
        if gain_db.abs() < 0.01 {
            self.bypass = true;
            return;
        }
        self.bypass = false;
        let a = 10.0_f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * (freq.min(sample_rate * 0.45) / sample_rate);
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let alpha = sin_w0 / 2.0 * (2.0_f64).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;

        let b0 = a * ((a + 1.0) - (a - 1.0) * cos_w0 + two_sqrt_a_alpha);
        let b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cos_w0);
        let b2 = a * ((a + 1.0) - (a - 1.0) * cos_w0 - two_sqrt_a_alpha);
        let a0 = (a + 1.0) + (a - 1.0) * cos_w0 + two_sqrt_a_alpha;
        let a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cos_w0);
        let a2 = (a + 1.0) + (a - 1.0) * cos_w0 - two_sqrt_a_alpha;

        self.b0 = b0 / a0;
        self.b1 = b1 / a0;
        self.b2 = b2 / a0;
        self.a1 = a1 / a0;
        self.a2 = a2 / a0;
    }

    pub fn set_highshelf(&mut self, sample_rate: f64, freq: f64, gain_db: f64) {
        if gain_db.abs() < 0.01 {
            self.bypass = true;
            return;
        }
        self.bypass = false;
        let a = 10.0_f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * (freq.min(sample_rate * 0.45) / sample_rate);
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let alpha = sin_w0 / 2.0 * (2.0_f64).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;

        let b0 = a * ((a + 1.0) + (a - 1.0) * cos_w0 + two_sqrt_a_alpha);
        let b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w0);
        let b2 = a * ((a + 1.0) + (a - 1.0) * cos_w0 - two_sqrt_a_alpha);
        let a0 = (a + 1.0) - (a - 1.0) * cos_w0 + two_sqrt_a_alpha;
        let a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cos_w0);
        let a2 = (a + 1.0) - (a - 1.0) * cos_w0 - two_sqrt_a_alpha;

        self.b0 = b0 / a0;
        self.b1 = b1 / a0;
        self.b2 = b2 / a0;
        self.a1 = a1 / a0;
        self.a2 = a2 / a0;
    }

    pub fn set_peaking(&mut self, sample_rate: f64, freq: f64, q: f64, gain_db: f64) {
        if gain_db.abs() < 0.01 {
            self.bypass = true;
            return;
        }
        self.bypass = false;
        let a = 10.0_f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * (freq.min(sample_rate * 0.45) / sample_rate);
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / (2.0 * q);

        let b0 = 1.0 + alpha * a;
        let b1 = -2.0 * cos_w0;
        let b2 = 1.0 - alpha * a;
        let a0 = 1.0 + alpha / a;
        let a1 = -2.0 * cos_w0;
        let a2 = 1.0 - alpha / a;

        self.b0 = b0 / a0;
        self.b1 = b1 / a0;
        self.b2 = b2 / a0;
        self.a1 = a1 / a0;
        self.a2 = a2 / a0;
    }

    pub fn reset(&mut self) {
        self.z1_l = 0.0;
        self.z2_l = 0.0;
        self.z1_r = 0.0;
        self.z2_r = 0.0;
    }

    #[inline]
    pub fn process_frame(&mut self, l: f32, r: f32) -> (f32, f32) {
        if self.bypass {
            return (l, r);
        }
        let xl = l as f64;
        let yl = self.b0 * xl + self.z1_l;
        self.z1_l = self.b1 * xl - self.a1 * yl + self.z2_l;
        self.z2_l = self.b2 * xl - self.a2 * yl;

        let xr = r as f64;
        let yr = self.b0 * xr + self.z1_r;
        self.z1_r = self.b1 * xr - self.a1 * yr + self.z2_r;
        self.z2_r = self.b2 * xr - self.a2 * yr;

        (yl as f32, yr as f32)
    }
}

/// Pure-Rust stereo sample-rate converter (cubic Hermite interpolation).
/// Handles arbitrary sample rates (`8–192 kHz` -> device rate) AND Party `±1.5%` micro-stretch.
pub struct CubicResampler {
    in_rate: f64,
    out_rate: f64,
    micro_ratio: f64,
    step: f64,
    frac: f64,
    hist: [(f32, f32); 4],
    primed: usize,
}

impl CubicResampler {
    pub fn new(in_rate: u32, out_rate: u32) -> Self {
        let ir = in_rate.max(1) as f64;
        let or = out_rate.max(1) as f64;
        Self {
            in_rate: ir,
            out_rate: or,
            micro_ratio: 1.0,
            step: ir / or,
            frac: 0.0,
            hist: [(0.0, 0.0); 4],
            primed: 0,
        }
    }

    pub fn set_rates(&mut self, in_rate: u32, out_rate: u32) {
        self.in_rate = in_rate.max(1) as f64;
        self.out_rate = out_rate.max(1) as f64;
        self.step = (self.in_rate / self.out_rate) * self.micro_ratio;
    }

    pub fn set_micro_ratio(&mut self, ratio: f64) {
        self.micro_ratio = if ratio.is_finite() {
            ratio.clamp(0.95, 1.05)
        } else {
            1.0
        };
        self.step = (self.in_rate / self.out_rate) * self.micro_ratio;
    }

    pub fn is_bypassed(&self) -> bool {
        (self.in_rate - self.out_rate).abs() < 0.5 && (self.micro_ratio - 1.0).abs() < 1e-6
    }

    pub fn reset(&mut self) {
        self.frac = 0.0;
        self.hist = [(0.0, 0.0); 4];
        self.primed = 0;
    }

    #[inline]
    fn hermite(y0: f32, y1: f32, y2: f32, y3: f32, t: f32) -> f32 {
        let c0 = y1;
        let c1 = 0.5 * (y2 - y0);
        let c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3;
        let c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2);
        ((c3 * t + c2) * t + c1) * t + c0
    }

    pub fn process(&mut self, input_stereo: &[f32], out_stereo: &mut Vec<f32>) {
        if self.is_bypassed() {
            out_stereo.extend_from_slice(input_stereo);
            return;
        }
        let frames = input_stereo.len() / 2;
        for i in 0..frames {
            let s = (input_stereo[i * 2], input_stereo[i * 2 + 1]);
            self.hist[0] = self.hist[1];
            self.hist[1] = self.hist[2];
            self.hist[2] = self.hist[3];
            self.hist[3] = s;
            if self.primed < 4 {
                self.primed += 1;
                if self.primed < 4 {
                    continue;
                }
            }
            while self.frac < 1.0 {
                let t = self.frac as f32;
                let l = Self::hermite(
                    self.hist[0].0,
                    self.hist[1].0,
                    self.hist[2].0,
                    self.hist[3].0,
                    t,
                );
                let r = Self::hermite(
                    self.hist[0].1,
                    self.hist[1].1,
                    self.hist[2].1,
                    self.hist[3].1,
                    t,
                );
                out_stereo.push(l);
                out_stereo.push(r);
                self.frac += self.step;
            }
            self.frac -= 1.0;
        }
    }
}

/// Abstract time-stretcher trait so the stretch backend can be swapped after user A/B verdict
/// without changing the engine or PositionClock.
pub trait TimeStretcher: Send {
    fn set_sample_rate(&mut self, sample_rate: u32);
    fn set_rate(&mut self, rate: f64);
    fn is_bypassed(&self) -> bool;
    fn latency_seconds(&self) -> f64;
    fn reset(&mut self);
    fn process(&mut self, input_stereo: &[f32], out_stereo: &mut Vec<f32>);
}

/// Pure-Rust WSOLA stretcher (`wsola =0.3.0`).
/// IMPORTANT: `wsola::TimeStretch::pull` requires `out.len()` to be an exact multiple of
/// `min_output_buff_size()`.
pub struct WsolaTimeStretcher {
    sample_rate: u32,
    rate: f64,
    inner: TimeStretch,
    pull_buf: Vec<f32>,
    buffered_out_frames: usize,
}

impl WsolaTimeStretcher {
    fn make_inner(sample_rate: u32, rate: f64) -> TimeStretch {
        let sr = NonZeroU32::new(sample_rate.max(8_000)).unwrap();
        let ch = NonZeroU16::new(2).unwrap();
        let mut inner = TimeStretch::new(sr, ch).expect("wsola TimeStretch::new");
        inner.set_tempo(rate.clamp(0.5, 2.0) as f32);
        inner
    }

    pub fn new(sample_rate: u32) -> Self {
        let sr = sample_rate.max(8_000);
        let inner = Self::make_inner(sr, 1.0);
        let min_out = inner.min_output_buff_size().max(2);
        Self {
            sample_rate: sr,
            rate: 1.0,
            inner,
            pull_buf: vec![0.0; min_out * 4],
            buffered_out_frames: 0,
        }
    }

    fn drain_aligned(&mut self, out_stereo: &mut Vec<f32>) {
        let min_out = self.inner.min_output_buff_size().max(2);
        if self.pull_buf.len() < min_out || !self.pull_buf.len().is_multiple_of(min_out) {
            self.pull_buf.resize(min_out * 4, 0.0);
        }
        loop {
            match self.inner.pull(&mut self.pull_buf) {
                Ok(n) if n > 0 => {
                    out_stereo.extend_from_slice(&self.pull_buf[..n]);
                }
                Ok(_) | Err(wsola::Error::NotEnoughInput) => break,
                Err(_) => break,
            }
        }
    }
}

impl TimeStretcher for WsolaTimeStretcher {
    fn set_sample_rate(&mut self, sample_rate: u32) {
        let sr = sample_rate.max(8_000);
        if sr == self.sample_rate {
            return;
        }
        self.sample_rate = sr;
        let inner = Self::make_inner(sr, self.rate);
        let min_out = inner.min_output_buff_size().max(2);
        self.inner = inner;
        self.pull_buf.resize(min_out * 4, 0.0);
        self.buffered_out_frames = 0;
    }

    fn set_rate(&mut self, rate: f64) {
        let clamped = if rate.is_finite() {
            rate.clamp(0.5, 2.0)
        } else {
            1.0
        };
        if (clamped - self.rate).abs() < 1e-4 {
            return;
        }
        let was_bypassed = self.is_bypassed();
        self.rate = clamped;
        self.inner.set_tempo(clamped as f32);
        if was_bypassed != self.is_bypassed() {
            self.reset();
        }
    }

    fn is_bypassed(&self) -> bool {
        (self.rate - 1.0).abs() < 1e-4
    }

    fn latency_seconds(&self) -> f64 {
        if self.is_bypassed() {
            0.0
        } else {
            let algo_frames = (self.sample_rate as f64) * 0.04;
            (algo_frames + self.buffered_out_frames as f64) / self.sample_rate as f64
        }
    }

    fn reset(&mut self) {
        self.inner = Self::make_inner(self.sample_rate, self.rate);
        self.buffered_out_frames = 0;
    }

    fn process(&mut self, input_stereo: &[f32], out_stereo: &mut Vec<f32>) {
        if self.is_bypassed() {
            out_stereo.extend_from_slice(input_stereo);
            self.buffered_out_frames = 0;
            return;
        }
        let even = (input_stereo.len() / 2) * 2;
        if even == 0 {
            return;
        }
        self.inner.push(&input_stereo[..even]);
        let before = out_stereo.len();
        self.drain_aligned(out_stereo);
        let pushed_frames = even / 2;
        let pulled_frames = (out_stereo.len() - before) / 2;
        let expected_out = (pushed_frames as f64 / self.rate) as usize;
        self.buffered_out_frames = expected_out.saturating_sub(pulled_frames);
    }
}

#[derive(Clone, Debug, Default)]
pub struct PeakStats {
    pub raw_peak: f32,
    pub output_peak: f32,
    pub hard_clipped_samples: usize,
    pub limiter_engaged_samples: usize,
    pub total_samples: usize,
}

#[inline]
pub fn apply_soft_knee_limiter(x: f32, stats: &mut PeakStats) -> f32 {
    let thresh = db_to_linear(SOFT_LIMITER_THRESHOLD_DB) as f32; // ~0.70795
    let ceil = db_to_linear(SOFT_LIMITER_CEILING_DB) as f32; // ~0.89125
    let ax = x.abs();
    if ax > stats.raw_peak {
        stats.raw_peak = ax;
    }
    stats.total_samples += 1;
    let out = if ax <= thresh {
        x
    } else {
        stats.limiter_engaged_samples += 1;
        let span = (ceil - thresh).max(1e-6);
        let over = (ax - thresh) / span;
        let shaped = thresh + span * over.tanh();
        x.signum() * shaped.min(ceil)
    };
    let ao = out.abs();
    if ao > stats.output_peak {
        stats.output_peak = ao;
    }
    if ao >= 0.9999 {
        stats.hard_clipped_samples += 1;
    }
    out
}

pub struct DspChain {
    sample_rate: f64,
    eq_enabled: bool,
    eq_gains_db: [f64; 5],
    eq_active: bool,
    bass_boost_db: f64,
    bass_active: bool,
    loudness_enabled: bool,
    loudness_db: Option<f32>,
    recommended_gain_db: f32,
    loudness_gain: f32,
    loudness_active: bool,
    target_linear_volume: f32,
    current_linear_volume: f32,
    volume_step: f32,
    eq_filters: [BiquadStereo; 5],
    bass_filter: BiquadStereo,
    pub stats: PeakStats,
}

impl DspChain {
    pub fn new(sample_rate: u32) -> Self {
        let mut chain = Self {
            sample_rate: sample_rate.max(1) as f64,
            eq_enabled: false,
            eq_gains_db: [0.0; 5],
            eq_active: false,
            bass_boost_db: 0.0,
            bass_active: false,
            loudness_enabled: true,
            loudness_db: None,
            recommended_gain_db: 0.0,
            loudness_gain: 1.0,
            loudness_active: false,
            target_linear_volume: 0.85,
            current_linear_volume: 0.85,
            volume_step: 0.0,
            eq_filters: std::array::from_fn(|_| BiquadStereo::identity()),
            bass_filter: BiquadStereo::identity(),
            stats: PeakStats::default(),
        };
        chain.rebuild_filters();
        chain
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) {
        self.sample_rate = sample_rate.max(1) as f64;
        self.rebuild_filters();
    }

    pub fn set_dsp(&mut self, settings: &super::NativeDspSettings) {
        self.eq_enabled = settings.eq_enabled;
        self.eq_gains_db = settings.eq_gains.map(|g| {
            if g.is_finite() {
                f64::from(g).clamp(-12.0, 12.0)
            } else {
                0.0
            }
        });
        self.bass_boost_db = if settings.bass_boost_db.is_finite() {
            f64::from(settings.bass_boost_db).clamp(0.0, 9.0)
        } else {
            0.0
        };
        self.loudness_enabled = settings.loudness_enabled;
        self.loudness_db = settings.loudness_db;
        self.recommended_gain_db = settings.recommended_gain_db;
        self.loudness_gain = effective_loudness_linear_gain(
            self.loudness_db,
            self.recommended_gain_db,
            self.loudness_enabled,
        );
        self.loudness_active = (self.loudness_gain - 1.0).abs() > 1e-4;
        self.rebuild_filters();
    }

    pub fn set_volume_linear(&mut self, volume: f64, temp_factor: f64) {
        let v = if volume.is_finite() {
            volume.clamp(0.0, 1.0)
        } else {
            0.0
        };
        let t = if temp_factor.is_finite() {
            temp_factor.clamp(0.0, 1.0)
        } else {
            1.0
        };
        let target = (v * t) as f32;
        if (target - self.target_linear_volume).abs() < 1e-5 {
            return;
        }
        self.target_linear_volume = target;
        let ramp_frames = (self.sample_rate * VOLUME_RAMP_SECONDS).max(1.0) as f32;
        self.volume_step = (target - self.current_linear_volume) / ramp_frames;
    }

    pub fn is_eq_bypassed(&self) -> bool {
        !self.eq_active
    }

    pub fn is_bass_bypassed(&self) -> bool {
        !self.bass_active
    }

    pub fn is_loudness_bypassed(&self) -> bool {
        !self.loudness_active
    }

    pub fn reset(&mut self) {
        for f in &mut self.eq_filters {
            f.reset();
        }
        self.bass_filter.reset();
    }

    fn rebuild_filters(&mut self) {
        self.eq_active = self.eq_enabled && self.eq_gains_db.iter().any(|g| g.abs() >= 0.01);
        for (i, freq) in EQ_FREQUENCIES.iter().enumerate() {
            let gain = if self.eq_active {
                self.eq_gains_db[i]
            } else {
                0.0
            };
            match i {
                0 => self.eq_filters[i].set_lowshelf(self.sample_rate, *freq, gain),
                4 => self.eq_filters[i].set_highshelf(self.sample_rate, *freq, gain),
                _ => self.eq_filters[i].set_peaking(self.sample_rate, *freq, EQ_PEAKING_Q, gain),
            }
        }
        self.bass_active = self.bass_boost_db >= 0.01;
        self.bass_filter.set_lowshelf(
            self.sample_rate,
            BASS_BOOST_FREQ,
            if self.bass_active {
                self.bass_boost_db
            } else {
                0.0
            },
        );
    }

    pub fn process_stereo_in_place(&mut self, samples: &mut [f32]) {
        let eq_active = self.eq_active;
        let bass_active = self.bass_active;
        let loudness_active = self.loudness_active;
        let loudness_gain = self.loudness_gain;
        let frames = samples.len() / 2;

        for i in 0..frames {
            let mut l = samples[i * 2];
            let mut r = samples[i * 2 + 1];

            if eq_active {
                for f in &mut self.eq_filters {
                    (l, r) = f.process_frame(l, r);
                }
            }
            if bass_active {
                (l, r) = self.bass_filter.process_frame(l, r);
            }
            if loudness_active {
                l *= loudness_gain;
                r *= loudness_gain;
            }

            // Smooth linear volume ramp (exact Web Audio linear curve parity)
            if (self.current_linear_volume - self.target_linear_volume).abs() > 1e-5 {
                self.current_linear_volume += self.volume_step;
                if (self.volume_step > 0.0
                    && self.current_linear_volume >= self.target_linear_volume)
                    || (self.volume_step < 0.0
                        && self.current_linear_volume <= self.target_linear_volume)
                {
                    self.current_linear_volume = self.target_linear_volume;
                    self.volume_step = 0.0;
                }
            }
            let vol = self.current_linear_volume;
            l *= vol;
            r *= vol;

            // Soft-knee limiter (-3 dBFS knee, -1 dBFS ceiling) prevents hard clipping
            l = apply_soft_knee_limiter(l, &mut self.stats);
            r = apply_soft_knee_limiter(r, &mut self.stats);

            samples[i * 2] = l;
            samples[i * 2 + 1] = r;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zero_cost_bypass_flags_match_settings() {
        let mut dsp = DspChain::new(48_000);
        dsp.set_dsp(&super::super::NativeDspSettings {
            eq_enabled: false,
            eq_gains: [12.0; 5],
            bass_boost_db: 0.0,
            loudness_enabled: false,
            loudness_db: Some(-14.0),
            recommended_gain_db: 3.0,
        });
        assert!(dsp.is_eq_bypassed());
        assert!(dsp.is_bass_bypassed());
        assert!(dsp.is_loudness_bypassed());

        let rs = CubicResampler::new(48_000, 48_000);
        assert!(rs.is_bypassed());
        let st = WsolaTimeStretcher::new(48_000);
        assert!(st.is_bypassed());
    }

    #[test]
    fn soft_knee_limiter_holds_ceiling_under_worst_case_boost() {
        let mut dsp = DspChain::new(48_000);
        dsp.set_dsp(&super::super::NativeDspSettings {
            eq_enabled: true,
            eq_gains: [12.0; 5],
            bass_boost_db: 9.0,
            loudness_enabled: true,
            loudness_db: Some(-20.0),
            recommended_gain_db: 3.0,
        });
        dsp.set_volume_linear(1.0, 1.0);
        // Settle volume ramp immediately for test
        dsp.current_linear_volume = 1.0;

        let mut buf = Vec::with_capacity(4800 * 2);
        for i in 0..4800 {
            let s = (2.0 * PI * 80.0 * i as f64 / 48_000.0).sin() as f32 * 0.9;
            buf.push(s);
            buf.push(s);
        }
        dsp.process_stereo_in_place(&mut buf);
        let ceil = db_to_linear(SOFT_LIMITER_CEILING_DB) as f32;
        assert_eq!(dsp.stats.hard_clipped_samples, 0);
        assert!(dsp.stats.raw_peak > 1.0);
        assert!(dsp.stats.output_peak <= ceil + 1e-4);
    }

    #[test]
    fn party_micro_ratio_uses_resampler_not_wsola() {
        let mut rs = CubicResampler::new(48_000, 48_000);
        assert!(rs.is_bypassed());
        rs.set_micro_ratio(1.015);
        assert!(!rs.is_bypassed());
        let st = WsolaTimeStretcher::new(48_000);
        assert!(st.is_bypassed());
    }
}
