use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};

use symphonia::core::audio::GenericAudioBufferRef;
use symphonia::core::codecs::audio::{AudioDecoder, AudioDecoderOptions};
use symphonia::core::codecs::registry::CodecRegistry;
use symphonia::core::codecs::CodecParameters;
use symphonia::core::common::Tier;
use symphonia::core::errors::Error as SymError;
use symphonia::core::formats::probe::Hint;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo, TrackType};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::units::Time;
use symphonia_opus::OpusDecoder;

const SQRT_HALF: f32 = std::f32::consts::FRAC_1_SQRT_2; // 0.70710677
const NORM_3CH: f32 = 1.0 + SQRT_HALF;
const NORM_5_1: f32 = 1.0 + SQRT_HALF + SQRT_HALF;

pub fn codec_registry() -> &'static CodecRegistry {
    static REGISTRY: OnceLock<CodecRegistry> = OnceLock::new();
    REGISTRY.get_or_init(|| {
        let mut reg = CodecRegistry::new();
        symphonia::default::register_enabled_codecs(&mut reg);
        // symphonia-opus is pure-Rust (#![forbid(unsafe_code)]) registered at Tier::Fallback.
        reg.register_audio_decoder_at_tier::<OpusDecoder>(Tier::Fallback);
        reg
    })
}

#[derive(Debug)]
pub enum DecodePacketResult {
    Samples {
        frames: usize,
        pts_secs: Option<f64>,
    },
    Eof,
    Cancelled,
    Recoverable403,
    Fatal(String),
}

#[derive(Debug)]
pub enum SeekOutcome {
    Seeked(f64),
    ReachedEof,
    Cancelled,
    Recoverable403,
    Failed(String),
}

pub struct DecodedStream {
    pub format: Box<dyn FormatReader>,
    pub decoder: Box<dyn AudioDecoder>,
    pub track_id: u32,
    pub sample_rate: u32,
    pub channels: usize,
    pub duration_secs: Option<f64>,
    pub codec_name: String,
    pub is_webm_like: bool,
    expired_403_flag: Option<Arc<AtomicBool>>,
    scratch: Vec<f32>,
}

impl DecodedStream {
    pub fn open(
        source: Box<dyn MediaSource>,
        ext_hint: Option<&str>,
        mime_hint: Option<&str>,
        expired_403_flag: Option<Arc<AtomicBool>>,
    ) -> Result<Self, String> {
        let mss = MediaSourceStream::new(source, Default::default());
        let mut hint = Hint::new();
        if let Some(ext) = ext_hint {
            hint.with_extension(ext);
        }
        if let Some(mime) = mime_hint {
            hint.mime_type(mime);
        }
        let is_webm_like = ext_hint.is_some_and(|e| e.eq_ignore_ascii_case("webm"))
            || mime_hint.is_some_and(|m| m.to_ascii_lowercase().contains("webm"));

        let probed = symphonia::default::get_probe()
            .probe(
                &hint,
                mss,
                FormatOptions::default(),
                MetadataOptions::default(),
            )
            .map_err(|e| format!("probe failed: {e}"))?;

        let track = probed
            .default_track(TrackType::Audio)
            .ok_or_else(|| "no audio track in container".to_string())?;
        let track_id = track.id;
        let track_tb = track.time_base;
        let track_dur = track.duration;
        let track_num_frames = track.num_frames;
        let audio_params = match &track.codec_params {
            Some(CodecParameters::Audio(p)) => p.clone(),
            _ => return Err("default track has no audio codec params".to_string()),
        };

        let sample_rate = audio_params
            .sample_rate
            .unwrap_or(48_000)
            .clamp(8_000, 192_000);
        let channels = audio_params
            .channels
            .as_ref()
            .map(|c| c.count())
            .unwrap_or(2)
            .max(1);
        let duration_secs = match (track_dur, track_tb, track_num_frames) {
            (Some(dur), Some(tb), _) => tb.calc_duration(dur).map(|t| t.as_secs_f64()),
            (_, _, Some(nf)) if sample_rate > 0 => Some(nf as f64 / sample_rate as f64),
            _ => None,
        };
        let codec_name = codec_registry()
            .get_audio_decoder(audio_params.codec)
            .map(|info| info.codec.info.short_name.to_string())
            .unwrap_or_else(|| format!("{:?}", audio_params.codec));

        let decoder = codec_registry()
            .make_audio_decoder(&audio_params, &AudioDecoderOptions::default())
            .map_err(|e| format!("make_audio_decoder({codec_name}) failed: {e}"))?;

        Ok(Self {
            format: probed,
            decoder,
            track_id,
            sample_rate,
            channels,
            duration_secs,
            codec_name,
            is_webm_like,
            expired_403_flag,
            scratch: Vec::with_capacity(8192),
        })
    }

    fn is_expired_403(&self) -> bool {
        self.expired_403_flag
            .as_ref()
            .is_some_and(|f| f.load(Ordering::Acquire))
    }

    /// Seeks to `seconds` using `effective_duration_hint` to handle known live WebM/Opus
    /// `seekEndEofOk: false` cleanly by returning `SeekOutcome::ReachedEof` instead of hanging.
    pub fn seek_seconds(
        &mut self,
        seconds: f64,
        effective_duration_hint: Option<f64>,
    ) -> SeekOutcome {
        let clamped = seconds.max(0.0);
        let known_dur = self.duration_secs.or(effective_duration_hint);
        if let Some(dur) = known_dur {
            if dur > 0.0 && clamped >= (dur - 0.15).max(0.0) {
                return SeekOutcome::ReachedEof;
            }
        }
        let Some(target_time) = Time::try_from_secs_f64(clamped) else {
            return SeekOutcome::Failed(format!("invalid seek time: {seconds}"));
        };
        match self.format.seek(
            SeekMode::Coarse,
            SeekTo::Time {
                time: target_time,
                track_id: Some(self.track_id),
            },
        ) {
            Ok(res) => {
                self.decoder.reset();
                let actual = self
                    .format
                    .tracks()
                    .iter()
                    .find(|t| t.id == self.track_id)
                    .and_then(|t| t.time_base)
                    .and_then(|tb| tb.calc_time(res.actual_ts))
                    .map(|t| t.as_secs_f64())
                    .unwrap_or(clamped);
                SeekOutcome::Seeked(actual)
            }
            Err(e) => {
                if matches!(&e, SymError::IoError(ioe) if ioe.kind() == std::io::ErrorKind::ConnectionAborted)
                {
                    return SeekOutcome::Cancelled;
                }
                if self.is_expired_403() {
                    return SeekOutcome::Recoverable403;
                }
                if self.is_webm_like {
                    if let Some(dur) = known_dur {
                        if clamped >= (dur - 1.0).max(0.0) {
                            return SeekOutcome::ReachedEof;
                        }
                    }
                }
                SeekOutcome::Failed(format!("seek({seconds:.2}s) failed: {e}"))
            }
        }
    }

    pub fn next_stereo_packet(&mut self, out_stereo: &mut Vec<f32>) -> DecodePacketResult {
        if self.is_expired_403() {
            return DecodePacketResult::Recoverable403;
        }
        let tb = self
            .format
            .tracks()
            .iter()
            .find(|t| t.id == self.track_id)
            .and_then(|t| t.time_base);

        let mut consecutive_decode_errors = 0u32;
        let mut consecutive_resets = 0u32;
        loop {
            let packet = match self.format.next_packet() {
                Ok(Some(p)) => p,
                Ok(None) => return DecodePacketResult::Eof,
                Err(SymError::ResetRequired) => {
                    consecutive_resets = consecutive_resets.saturating_add(1);
                    if consecutive_resets > 8 {
                        return DecodePacketResult::Fatal(
                            "too many consecutive stream resets".to_string(),
                        );
                    }
                    self.decoder.reset();
                    continue;
                }
                Err(SymError::IoError(ref ioe))
                    if ioe.kind() == std::io::ErrorKind::ConnectionAborted =>
                {
                    return DecodePacketResult::Cancelled;
                }
                Err(SymError::IoError(ref ioe))
                    if ioe.kind() == std::io::ErrorKind::UnexpectedEof =>
                {
                    if self.is_expired_403() {
                        return DecodePacketResult::Recoverable403;
                    }
                    return DecodePacketResult::Eof;
                }
                Err(SymError::IoError(ref ioe))
                    if ioe.kind() == std::io::ErrorKind::PermissionDenied
                        || self.is_expired_403() =>
                {
                    return DecodePacketResult::Recoverable403;
                }
                Err(e) => {
                    if self.is_expired_403() {
                        return DecodePacketResult::Recoverable403;
                    }
                    return DecodePacketResult::Fatal(format!("next_packet failed: {e}"));
                }
            };
            if packet.track_id != self.track_id {
                continue;
            }
            let pts_secs = tb
                .and_then(|t| t.calc_time(packet.pts))
                .map(|tm| tm.as_secs_f64());
            match self.decoder.decode(&packet) {
                Ok(buf_ref) => {
                    let frames =
                        copy_generic_to_stereo_f32(&buf_ref, &mut self.scratch, out_stereo);
                    return DecodePacketResult::Samples { frames, pts_secs };
                }
                Err(SymError::DecodeError(_)) => {
                    consecutive_decode_errors = consecutive_decode_errors.saturating_add(1);
                    if consecutive_decode_errors > 16 {
                        return DecodePacketResult::Fatal(
                            "too many consecutive decode errors".to_string(),
                        );
                    }
                    continue;
                }
                Err(e) => {
                    if matches!(&e, SymError::IoError(ioe) if ioe.kind() == std::io::ErrorKind::ConnectionAborted)
                    {
                        return DecodePacketResult::Cancelled;
                    }
                    if self.is_expired_403() {
                        return DecodePacketResult::Recoverable403;
                    }
                    return DecodePacketResult::Fatal(format!("decode failed: {e}"));
                }
            }
        }
    }
}

/// Pure ITU-R BS.775 multi-channel downmix to interleaved stereo f32.
/// Declared downmix formulas:
/// - 1ch (Mono): L = R = C0
/// - 2ch (Stereo): L = C0, R = C1
/// - 3ch (L, R, C): L' = (L + 0.707*C) / 1.707, R' = (R + 0.707*C) / 1.707
/// - 4ch (L, R, Ls, Rs): L' = (L + 0.707*Ls) / 1.707, R' = (R + 0.707*Rs) / 1.707
/// - 6ch (5.1: L, R, C, LFE, Ls, Rs): L' = (L + 0.707*C + 0.707*Ls) / 2.414, R' = (R + 0.707*C + 0.707*Rs) / 2.414
/// - Other >2ch: even channels averaged to L, odd channels averaged to R.
pub fn downmix_interleaved_to_stereo(
    src: &[f32],
    ch: usize,
    frames: usize,
    out_stereo: &mut Vec<f32>,
) {
    let ch = ch.max(1);
    out_stereo.reserve(frames * 2);
    match ch {
        1 => {
            for &s in src.iter().take(frames) {
                out_stereo.push(s);
                out_stereo.push(s);
            }
        }
        2 => {
            out_stereo.extend_from_slice(&src[..frames * 2]);
        }
        3 => {
            for f in 0..frames {
                let b = f * 3;
                let c = src[b + 2] * SQRT_HALF;
                out_stereo.push((src[b] + c) / NORM_3CH);
                out_stereo.push((src[b + 1] + c) / NORM_3CH);
            }
        }
        4 => {
            for f in 0..frames {
                let b = f * 4;
                out_stereo.push((src[b] + src[b + 2] * SQRT_HALF) / NORM_3CH);
                out_stereo.push((src[b + 1] + src[b + 3] * SQRT_HALF) / NORM_3CH);
            }
        }
        6 => {
            for f in 0..frames {
                let b = f * 6;
                let c = src[b + 2] * SQRT_HALF;
                out_stereo.push((src[b] + c + src[b + 4] * SQRT_HALF) / NORM_5_1);
                out_stereo.push((src[b + 1] + c + src[b + 5] * SQRT_HALF) / NORM_5_1);
            }
        }
        _ => {
            for f in 0..frames {
                let b = f * ch;
                let mut l = 0.0_f32;
                let mut r = 0.0_f32;
                let mut lc = 0usize;
                let mut rc = 0usize;
                for i in 0..ch {
                    if i % 2 == 0 {
                        l += src[b + i];
                        lc += 1;
                    } else {
                        r += src[b + i];
                        rc += 1;
                    }
                }
                out_stereo.push(if lc > 0 { l / lc as f32 } else { 0.0 });
                out_stereo.push(if rc > 0 { r / rc as f32 } else { 0.0 });
            }
        }
    }
}

fn copy_generic_to_stereo_f32(
    buf_ref: &GenericAudioBufferRef<'_>,
    scratch: &mut Vec<f32>,
    out_stereo: &mut Vec<f32>,
) -> usize {
    let ch = buf_ref.spec().channels().count().max(1);
    let frames = buf_ref.frames();
    scratch.clear();
    buf_ref.copy_to_vec_interleaved(scratch);
    downmix_interleaved_to_stereo(scratch, ch, frames, out_stereo);
    frames
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn downmix_5_1_preserves_center_and_avoids_clipping() {
        // L=1, R=1, C=1, LFE=0.5, Ls=1, Rs=1
        let src = [1.0_f32, 1.0, 1.0, 0.5, 1.0, 1.0];
        let mut out = Vec::new();
        downmix_interleaved_to_stereo(&src, 6, 1, &mut out);
        assert_eq!(out.len(), 2);
        assert!((out[0] - out[1]).abs() < 1e-6);
        assert!(out[0] <= 1.0001 && out[0] > 0.99);

        // Center-only signal contributes equally to L and R
        let c_only = [0.0_f32, 0.0, 1.0, 0.0, 0.0, 0.0];
        out.clear();
        downmix_interleaved_to_stereo(&c_only, 6, 1, &mut out);
        assert!(out[0] > 0.25 && (out[0] - out[1]).abs() < 1e-6);
    }

    #[test]
    fn downmix_mono_duplicates_to_both_channels() {
        let mut out = Vec::new();
        downmix_interleaved_to_stereo(&[0.25, -0.5], 1, 2, &mut out);
        assert_eq!(out, vec![0.25, 0.25, -0.5, -0.5]);
    }
}
