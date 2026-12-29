use std::collections::HashSet;

use rand::Rng;
use serde::{Deserialize, Serialize};
use stave_core::{ListeningEventKind, ListeningEventMeta, Track};

pub const PREFETCH_TTL_MS: u64 = 240_000;
pub const PARTY_HOST_HEARTBEAT_MS: u64 = 2_500;
pub const PARTY_DRIFT_DEADBAND_MS: i64 = 80;
pub const PARTY_DRIFT_SOFT_LIMIT_MS: i64 = 1_200;
pub const PARTY_HARD_SEEK_COOLDOWN_MS: i64 = 3_000;
pub const PARTY_MAX_ELAPSED_CLAMP_MS: i64 = 10_000;
pub const PARTY_FADE_VOLUME_FACTOR: f64 = 0.1;
pub const PARTY_FADE_RESTORE_MS: u64 = 40;
pub const MIN_PLAYBACK_RATE: f64 = 0.5;
pub const MAX_PLAYBACK_RATE: f64 = 2.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub enum RepeatMode {
    #[default]
    Off,
    All,
    One,
}

impl RepeatMode {
    pub fn as_str(self) -> &'static str {
        match self {
            RepeatMode::Off => "off",
            RepeatMode::All => "all",
            RepeatMode::One => "one",
        }
    }

    pub fn from_setting_str(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "all" => RepeatMode::All,
            "one" => RepeatMode::One,
            _ => RepeatMode::Off,
        }
    }

    pub fn cycle(self) -> Self {
        match self {
            RepeatMode::Off => RepeatMode::All,
            RepeatMode::All => RepeatMode::One,
            RepeatMode::One => RepeatMode::Off,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NextReason {
    Auto,
    Manual,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum PrevAction {
    SeekZero { target_index: i32 },
    PlayIndex { target_index: i32 },
    None,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct QueueState {
    pub queue: Vec<Track>,
    pub current_index: i32,
    pub shuffle_enabled: bool,
    pub repeat_mode: RepeatMode,
    pub shuffle_order: Vec<i32>,
    pub shuffle_cursor: i32,
}

pub fn build_shuffle_order_with_rng<F>(
    length: usize,
    current_index: i32,
    mut rng: F,
) -> (Vec<i32>, i32)
where
    F: FnMut() -> f64,
{
    if length == 0 {
        return (Vec::new(), -1);
    }
    let len_i32 = length as i32;
    let has_valid_current = current_index >= 0 && current_index < len_i32;
    let mut pool = Vec::with_capacity(length);
    for i in 0..len_i32 {
        if !has_valid_current || i != current_index {
            pool.push(i);
        }
    }
    if pool.len() > 1 {
        for i in (1..pool.len()).rev() {
            let r = rng();
            let raw_j = (r * (i as f64 + 1.0)).floor() as isize;
            let bounded_j = raw_j.clamp(0, i as isize) as usize;
            pool.swap(i, bounded_j);
        }
    }
    if has_valid_current {
        let mut order = Vec::with_capacity(length);
        order.push(current_index);
        order.extend(pool);
        (order, 0)
    } else {
        (pool, -1)
    }
}

pub fn build_shuffle_order(length: usize, current_index: i32) -> (Vec<i32>, i32) {
    let mut rng = rand::thread_rng();
    build_shuffle_order_with_rng(length, current_index, || rng.gen::<f64>())
}

impl QueueState {
    pub fn rebuild_shuffle(&mut self) {
        let (order, cursor) = build_shuffle_order(self.queue.len(), self.current_index);
        self.shuffle_order = order;
        self.shuffle_cursor = cursor;
    }

    pub fn set_linear_order(&mut self) {
        self.shuffle_order = (0..self.queue.len() as i32).collect();
        self.shuffle_cursor =
            if self.current_index >= 0 && self.current_index < self.queue.len() as i32 {
                self.current_index
            } else {
                -1
            };
    }

    pub fn effective_shuffle(&self) -> (Vec<i32>, i32) {
        let len = self.queue.len();
        if len == 0 {
            return (Vec::new(), -1);
        }
        let len_i32 = len as i32;
        if self.shuffle_order.len() == len {
            let mut seen = HashSet::with_capacity(len);
            let mut valid = true;
            for &idx in &self.shuffle_order {
                if idx < 0 || idx >= len_i32 || !seen.insert(idx) {
                    valid = false;
                    break;
                }
            }
            if valid {
                let cursor = if self.current_index >= 0 && self.current_index < len_i32 {
                    self.shuffle_order
                        .iter()
                        .position(|&x| x == self.current_index)
                        .map(|p| p as i32)
                        .unwrap_or(-1)
                } else {
                    -1
                };
                return (self.shuffle_order.clone(), cursor);
            }
        }
        build_shuffle_order(len, self.current_index)
    }

    pub fn resolve_next_index(&self, reason: NextReason) -> i32 {
        let len = self.queue.len();
        if len == 0 {
            return -1;
        }
        let len_i32 = len as i32;

        if reason == NextReason::Auto && self.repeat_mode == RepeatMode::One {
            return if self.current_index >= 0 && self.current_index < len_i32 {
                self.current_index
            } else {
                0
            };
        }

        if self.shuffle_enabled {
            let (order, cursor) = self.effective_shuffle();
            let next_cursor = cursor + 1;
            if next_cursor >= order.len() as i32 {
                return if self.repeat_mode == RepeatMode::All {
                    order.first().copied().unwrap_or(-1)
                } else {
                    -1
                };
            }
            return order.get(next_cursor as usize).copied().unwrap_or(-1);
        }

        let next_index = self.current_index + 1;
        if next_index >= len_i32 {
            return if self.repeat_mode == RepeatMode::All {
                0
            } else {
                -1
            };
        }
        next_index.max(0)
    }

    pub fn resolve_prev_index(&self) -> i32 {
        let len = self.queue.len();
        if len == 0 {
            return -1;
        }
        let len_i32 = len as i32;

        if self.shuffle_enabled {
            let (order, cursor) = self.effective_shuffle();
            let prev_cursor = cursor - 1;
            if prev_cursor < 0 {
                return if self.repeat_mode == RepeatMode::All {
                    order.last().copied().unwrap_or(-1)
                } else {
                    -1
                };
            }
            return order.get(prev_cursor as usize).copied().unwrap_or(-1);
        }

        let prev_index = self.current_index - 1;
        if prev_index < 0 {
            return if self.repeat_mode == RepeatMode::All {
                len_i32 - 1
            } else {
                -1
            };
        }
        prev_index
    }

    pub fn resolve_prev_action(&self, current_time: f64) -> PrevAction {
        let has_current =
            self.current_index >= 0 && (self.current_index as usize) < self.queue.len();
        if has_current && current_time > 3.0 {
            return PrevAction::SeekZero {
                target_index: self.current_index,
            };
        }
        let prev_idx = self.resolve_prev_index();
        if prev_idx >= 0 {
            return PrevAction::PlayIndex {
                target_index: prev_idx,
            };
        }
        if has_current {
            return PrevAction::SeekZero {
                target_index: self.current_index,
            };
        }
        PrevAction::None
    }

    pub fn get_upcoming_indices(&self) -> Vec<i32> {
        let len = self.queue.len();
        if len == 0 {
            return Vec::new();
        }
        if self.shuffle_enabled {
            let (order, cursor) = self.effective_shuffle();
            return if cursor < 0 {
                order
            } else {
                order.into_iter().skip((cursor + 1) as usize).collect()
            };
        }
        let start = if self.current_index < 0 {
            0
        } else {
            self.current_index + 1
        };
        (start..len as i32).collect()
    }

    fn remove_index_internal(&self, remove_idx: usize) -> QueueState {
        let remove_i32 = remove_idx as i32;
        let queue: Vec<Track> = self
            .queue
            .iter()
            .enumerate()
            .filter(|(i, _)| *i != remove_idx)
            .map(|(_, t)| t.clone())
            .collect();

        let mut current_index = self.current_index;
        if remove_i32 == current_index {
            current_index = -1;
        } else if remove_i32 < current_index {
            current_index -= 1;
        }

        let mut shuffle_order = Vec::new();
        let mut shuffle_cursor = self.shuffle_cursor;
        if self.shuffle_order.len() == self.queue.len() {
            let removed_pos = self.shuffle_order.iter().position(|&v| v == remove_i32);
            for &val in &self.shuffle_order {
                if val == remove_i32 {
                    continue;
                }
                shuffle_order.push(if val > remove_i32 { val - 1 } else { val });
            }
            if let Some(pos) = removed_pos {
                let pos_i32 = pos as i32;
                if pos_i32 < shuffle_cursor {
                    shuffle_cursor -= 1;
                } else if pos_i32 == shuffle_cursor {
                    shuffle_cursor = if current_index >= 0 {
                        shuffle_order
                            .iter()
                            .position(|&v| v == current_index)
                            .map(|p| p as i32)
                            .unwrap_or(-1)
                    } else {
                        -1
                    };
                }
            }
            if current_index >= 0 {
                shuffle_cursor = shuffle_order
                    .iter()
                    .position(|&v| v == current_index)
                    .map(|p| p as i32)
                    .unwrap_or(-1);
            }
        } else if !queue.is_empty() {
            let (order, cursor) = build_shuffle_order(queue.len(), current_index);
            return QueueState {
                queue,
                current_index,
                shuffle_enabled: self.shuffle_enabled,
                repeat_mode: self.repeat_mode,
                shuffle_order: order,
                shuffle_cursor: cursor,
            };
        } else {
            shuffle_cursor = -1;
        }

        QueueState {
            queue,
            current_index,
            shuffle_enabled: self.shuffle_enabled,
            repeat_mode: self.repeat_mode,
            shuffle_order,
            shuffle_cursor,
        }
    }

    pub fn insert_play_next(&self, track: Track) -> QueueState {
        if self.queue.is_empty() {
            return QueueState {
                queue: vec![track],
                current_index: -1,
                shuffle_enabled: self.shuffle_enabled,
                repeat_mode: self.repeat_mode,
                shuffle_order: vec![0],
                shuffle_cursor: -1,
            };
        }

        let existing = self.queue.iter().position(|t| t.id == track.id);
        if let Some(existing_idx) = existing {
            if existing_idx as i32 == self.current_index {
                return self.clone();
            }
        }

        let base = match existing {
            Some(idx) => self.remove_index_internal(idx),
            None => self.clone(),
        };
        let insert_at = if base.current_index < 0 {
            0usize
        } else {
            (base.current_index + 1) as usize
        };
        let insert_i32 = insert_at as i32;

        let mut queue = Vec::with_capacity(base.queue.len() + 1);
        queue.extend(base.queue.iter().take(insert_at).cloned());
        queue.push(track);
        queue.extend(base.queue.iter().skip(insert_at).cloned());

        let shifted_order: Vec<i32> = base
            .shuffle_order
            .iter()
            .map(|&idx| if idx >= insert_i32 { idx + 1 } else { idx })
            .collect();
        let effective_cursor = if base.current_index >= 0 {
            shifted_order
                .iter()
                .position(|&idx| idx == base.current_index)
                .map(|p| p as i32)
                .unwrap_or(-1)
        } else {
            -1
        };
        let shuffle_insert_at = if effective_cursor < 0 {
            0usize
        } else {
            (effective_cursor + 1) as usize
        };

        let mut shuffle_order = Vec::with_capacity(shifted_order.len() + 1);
        shuffle_order.extend(shifted_order.iter().take(shuffle_insert_at).copied());
        shuffle_order.push(insert_i32);
        shuffle_order.extend(shifted_order.iter().skip(shuffle_insert_at).copied());

        QueueState {
            queue,
            current_index: base.current_index,
            shuffle_enabled: base.shuffle_enabled,
            repeat_mode: base.repeat_mode,
            shuffle_order,
            shuffle_cursor: effective_cursor,
        }
    }

    pub fn append_to_queue(&self, track: Track) -> QueueState {
        if self.queue.is_empty() {
            return QueueState {
                queue: vec![track],
                current_index: -1,
                shuffle_enabled: self.shuffle_enabled,
                repeat_mode: self.repeat_mode,
                shuffle_order: vec![0],
                shuffle_cursor: -1,
            };
        }

        let existing = self.queue.iter().position(|t| t.id == track.id);
        if let Some(existing_idx) = existing {
            if existing_idx as i32 == self.current_index {
                return self.clone();
            }
        }

        let base = match existing {
            Some(idx) => self.remove_index_internal(idx),
            None => self.clone(),
        };
        let new_index = base.queue.len() as i32;
        let mut queue = base.queue;
        queue.push(track);
        let mut shuffle_order = base.shuffle_order;
        shuffle_order.push(new_index);
        let shuffle_cursor = if base.current_index >= 0 {
            shuffle_order
                .iter()
                .position(|&idx| idx == base.current_index)
                .map(|p| p as i32)
                .unwrap_or(-1)
        } else {
            -1
        };

        QueueState {
            queue,
            current_index: base.current_index,
            shuffle_enabled: base.shuffle_enabled,
            repeat_mode: base.repeat_mode,
            shuffle_order,
            shuffle_cursor,
        }
    }

    pub fn append_unique_tracks(&mut self, tracks: Vec<Track>) -> usize {
        let mut existing: HashSet<String> = self.queue.iter().map(|t| t.id.clone()).collect();
        let mut added = 0usize;
        for track in tracks {
            if existing.insert(track.id.clone()) {
                *self = self.append_to_queue(track);
                added += 1;
            }
        }
        added
    }

    pub fn move_item(&self, from_index: i32, to_index: i32) -> QueueState {
        let len = self.queue.len() as i32;
        if len < 2
            || from_index < 0
            || from_index >= len
            || to_index < 0
            || to_index >= len
            || from_index == to_index
        {
            return self.clone();
        }

        let mut queue = self.queue.clone();
        let moved = queue.remove(from_index as usize);
        queue.insert(to_index as usize, moved);

        let remap = |idx: i32| -> i32 {
            if idx == from_index {
                to_index
            } else if from_index < to_index && idx > from_index && idx <= to_index {
                idx - 1
            } else if from_index > to_index && idx >= to_index && idx < from_index {
                idx + 1
            } else {
                idx
            }
        };

        let current_index = if self.current_index >= 0 {
            remap(self.current_index)
        } else {
            -1
        };
        let shuffle_order: Vec<i32> = self.shuffle_order.iter().map(|&idx| remap(idx)).collect();
        let shuffle_cursor = if current_index >= 0 {
            shuffle_order
                .iter()
                .position(|&idx| idx == current_index)
                .map(|p| p as i32)
                .unwrap_or(-1)
        } else {
            -1
        };

        QueueState {
            queue,
            current_index,
            shuffle_enabled: self.shuffle_enabled,
            repeat_mode: self.repeat_mode,
            shuffle_order,
            shuffle_cursor,
        }
    }

    pub fn remove_item(&self, index: i32) -> (QueueState, bool) {
        if index < 0 || index >= self.queue.len() as i32 {
            return (self.clone(), false);
        }
        let removed_current = index == self.current_index;
        (self.remove_index_internal(index as usize), removed_current)
    }

    pub fn remove_fallback_index(prev_index: i32, remaining_len: usize) -> i32 {
        if remaining_len == 0 {
            -1
        } else {
            prev_index.max(0).min((remaining_len - 1) as i32)
        }
    }

    pub fn clear_upcoming(&self) -> QueueState {
        if self.current_index >= 0 && (self.current_index as usize) < self.queue.len() {
            let active = self.queue[self.current_index as usize].clone();
            return QueueState {
                queue: vec![active],
                current_index: 0,
                shuffle_enabled: self.shuffle_enabled,
                repeat_mode: self.repeat_mode,
                shuffle_order: vec![0],
                shuffle_cursor: 0,
            };
        }
        QueueState {
            queue: Vec::new(),
            current_index: -1,
            shuffle_enabled: self.shuffle_enabled,
            repeat_mode: self.repeat_mode,
            shuffle_order: Vec::new(),
            shuffle_cursor: -1,
        }
    }

    pub fn current_track(&self) -> Option<&Track> {
        usize::try_from(self.current_index)
            .ok()
            .and_then(|idx| self.queue.get(idx))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub enum SleepTimerMode {
    #[default]
    Off,
    Duration,
    EndOfTrack,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SleepTimerState {
    pub mode: SleepTimerMode,
    pub remaining_seconds: u32,
    pub selected_minutes: Option<u32>,
}

impl SleepTimerState {
    pub fn off() -> Self {
        Self::default()
    }

    pub fn start_duration_f64(minutes: f64) -> Self {
        let safe_minutes = if minutes.is_finite() {
            minutes.round().max(1.0) as u32
        } else {
            15
        };
        Self {
            mode: SleepTimerMode::Duration,
            remaining_seconds: safe_minutes.saturating_mul(60),
            selected_minutes: Some(safe_minutes),
        }
    }

    pub fn start_duration(minutes: u32) -> Self {
        Self::start_duration_f64(minutes as f64)
    }

    pub fn start_end_of_track() -> Self {
        Self {
            mode: SleepTimerMode::EndOfTrack,
            remaining_seconds: 0,
            selected_minutes: None,
        }
    }

    /// Returns `(next_state, expired, temp_volume_factor)`.
    pub fn tick(&self) -> (Self, bool, f64) {
        if self.mode != SleepTimerMode::Duration {
            return (*self, false, 1.0);
        }
        let next_remaining = self.remaining_seconds.saturating_sub(1);
        if next_remaining == 0 {
            return (Self::off(), true, 1.0);
        }
        let next = Self {
            mode: SleepTimerMode::Duration,
            remaining_seconds: next_remaining,
            selected_minutes: self.selected_minutes,
        };
        let fade = if next_remaining <= 3 {
            next_remaining as f64 / 4.0
        } else {
            1.0
        };
        (next, false, fade)
    }

    pub fn format_remaining(&self) -> String {
        match self.mode {
            SleepTimerMode::Off => String::new(),
            SleepTimerMode::EndOfTrack => {
                crate::i18n::encode_i18n_msg("rust.playback.sleepEndOfTrackShort", &[])
            }
            SleepTimerMode::Duration => {
                let mins = self.remaining_seconds / 60;
                let secs = self.remaining_seconds % 60;
                format!("{mins}:{secs:02}")
            }
        }
    }
}

pub fn classify_listening_event(
    listened_seconds: f64,
    duration_seconds: f64,
    ended_naturally: bool,
    is_error_skip: bool,
) -> Option<ListeningEventKind> {
    if is_error_skip {
        return None;
    }
    let listened = listened_seconds.round() as i64;
    if listened < 3 {
        return None;
    }
    let dur = duration_seconds.max(0.0);
    let ratio = if dur > 0.0 {
        listened as f64 / dur
    } else {
        0.0
    };
    if ended_naturally || (dur > 0.0 && ratio >= 0.90) {
        Some(ListeningEventKind::Complete)
    } else if listened >= 30 || (dur > 0.0 && ratio >= 0.50) {
        Some(ListeningEventKind::Partial)
    } else {
        Some(ListeningEventKind::Skip)
    }
}

#[derive(Debug)]
pub struct ListeningStatsTracker {
    pub track: Option<Track>,
    pub accumulated_seconds: f64,
    pub last_play_started_ms: Option<i64>,
    pub started_at_ms: Option<i64>,
    pub active_rate: f64,
    pub source: Option<String>,
    pub is_party: bool,
}

impl Default for ListeningStatsTracker {
    fn default() -> Self {
        Self {
            track: None,
            accumulated_seconds: 0.0,
            last_play_started_ms: None,
            started_at_ms: None,
            active_rate: 1.0,
            source: None,
            is_party: false,
        }
    }
}

fn clamp_tracker_rate(rate: f64) -> f64 {
    if rate.is_finite() {
        rate.clamp(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE)
    } else {
        1.0
    }
}

impl ListeningStatsTracker {
    pub fn on_play(&mut self, track: &Track, now_ms: i64, rate: f64) {
        let safe_rate = clamp_tracker_rate(rate);
        if self.track.as_ref().map(|t| t.id.as_str()) != Some(track.id.as_str()) {
            self.track = Some(track.clone());
            self.accumulated_seconds = 0.0;
            self.started_at_ms = Some(now_ms);
            self.active_rate = safe_rate;
            self.last_play_started_ms = Some(now_ms);
            return;
        }
        if self.started_at_ms.is_none() {
            self.started_at_ms = Some(now_ms);
        }
        if let Some(started) = self.last_play_started_ms {
            self.accumulated_seconds +=
                (((now_ms - started).max(0) as f64) / 1000.0) * self.active_rate;
            self.last_play_started_ms = Some(now_ms);
        } else {
            self.last_play_started_ms = Some(now_ms);
        }
        self.active_rate = safe_rate;
    }

    pub fn on_pause(&mut self, now_ms: i64) {
        if let Some(started) = self.last_play_started_ms.take() {
            self.accumulated_seconds +=
                (((now_ms - started).max(0) as f64) / 1000.0) * self.active_rate;
        }
    }

    pub fn on_rate_change(&mut self, now_ms: i64, new_rate: f64) {
        let safe_rate = clamp_tracker_rate(new_rate);
        if let Some(started) = self.last_play_started_ms {
            self.accumulated_seconds +=
                (((now_ms - started).max(0) as f64) / 1000.0) * self.active_rate;
            self.last_play_started_ms = Some(now_ms);
        }
        self.active_rate = safe_rate;
    }

    pub fn set_context(&mut self, source: Option<String>, is_party: bool) {
        self.source = source;
        self.is_party = is_party;
    }

    pub fn start_track(&mut self, track: &Track) {
        self.track = Some(track.clone());
        self.accumulated_seconds = 0.0;
        self.last_play_started_ms = None;
        self.started_at_ms = None;
        self.source = None;
        self.is_party = false;
    }

    pub fn flush(
        &mut self,
        now_ms: i64,
        fallback_duration_s: f64,
        ended_naturally: bool,
        is_error_skip: bool,
    ) -> Option<(Track, i32, ListeningEventKind, ListeningEventMeta)> {
        let track = self.track.take()?;
        let mut total = self.accumulated_seconds;
        if let Some(started) = self.last_play_started_ms.take() {
            total += (((now_ms - started).max(0) as f64) / 1000.0) * self.active_rate;
        }
        let started_at = self.started_at_ms.take();
        let source = self.source.take();
        let is_party = self.is_party;
        let playback_rate = Some(self.active_rate as f32);
        self.accumulated_seconds = 0.0;
        self.is_party = false;
        let dur = if track.duration_seconds > 0 {
            track.duration_seconds as f64
        } else {
            fallback_duration_s.max(0.0)
        };
        let kind = classify_listening_event(total, dur, ended_naturally, is_error_skip)?;
        let meta = ListeningEventMeta {
            started_at,
            source,
            is_party,
            playback_rate,
        };
        Some((track, total.round().max(0.0) as i32, kind, meta))
    }
}

pub fn should_prefetch_next(
    is_playing: bool,
    repeat_mode: RepeatMode,
    duration: f64,
    current_time: f64,
    current_index: i32,
    next_index: i32,
) -> bool {
    if !is_playing || repeat_mode == RepeatMode::One || duration <= 0.0 {
        return false;
    }
    if next_index < 0 || next_index == current_index {
        return false;
    }
    let remaining = duration - current_time;
    let ratio = current_time / duration;
    remaining <= 15.0 || ratio >= 0.75
}

pub fn is_prefetch_fresh(age_ms: u64) -> bool {
    age_ms < PREFETCH_TTL_MS
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EndOfQueueAction {
    AdvanceQueue,
    FetchRadioAndContinue,
    Stop,
}

pub fn resolve_end_of_queue_action(
    autoplay_enabled: bool,
    next_idx: i32,
    has_current_track: bool,
) -> EndOfQueueAction {
    if next_idx >= 0 {
        EndOfQueueAction::AdvanceQueue
    } else if autoplay_enabled && has_current_track {
        EndOfQueueAction::FetchRadioAndContinue
    } else {
        EndOfQueueAction::Stop
    }
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PartySyncInput {
    pub is_connected: bool,
    pub listen_along_enabled: bool,
    pub current_item_track_id: Option<String>,
    pub local_track_id: Option<String>,
    pub last_party_synced_track_id: Option<String>,
    pub remote_is_playing: bool,
    pub local_is_playing: bool,
    pub loading_track: bool,
    pub position_ms: i64,
    pub playback_updated_at_ms: i64,
    pub now_ms: i64,
    pub ntp_offset_ms: i64,
    pub local_position_ms: i64,
    pub user_playback_rate: f64,
    pub last_party_hard_seek_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PartySyncDecision {
    pub action: String,
    pub effective_rate: f64,
    pub target_ms: Option<i64>,
    pub fade_factor: Option<f64>,
    pub restore_after_ms: Option<u64>,
}

pub fn evaluate_party_guest_sync(input: &PartySyncInput) -> PartySyncDecision {
    if !input.is_connected || !input.listen_along_enabled {
        return PartySyncDecision {
            action: "none".to_string(),
            effective_rate: input.user_playback_rate,
            target_ms: None,
            fade_factor: None,
            restore_after_ms: None,
        };
    }
    let Some(remote_track_id) = input.current_item_track_id.as_deref() else {
        return PartySyncDecision {
            action: if input.local_is_playing {
                "pause".to_string()
            } else {
                "none".to_string()
            },
            effective_rate: input.user_playback_rate,
            target_ms: None,
            fade_factor: None,
            restore_after_ms: None,
        };
    };

    let server_now_ms = input.now_ms - input.ntp_offset_ms;
    let elapsed_ms = if input.remote_is_playing {
        (server_now_ms - input.playback_updated_at_ms).clamp(0, PARTY_MAX_ELAPSED_CLAMP_MS)
    } else {
        0
    };
    let target_ms = (input.position_ms + elapsed_ms).max(0);

    if input.local_track_id.as_deref() != Some(remote_track_id) {
        let action = if input.last_party_synced_track_id.as_deref() != Some(remote_track_id) {
            "loadTrack"
        } else {
            "none"
        };
        return PartySyncDecision {
            action: action.to_string(),
            effective_rate: input.user_playback_rate,
            target_ms: Some(target_ms),
            fade_factor: None,
            restore_after_ms: None,
        };
    }

    if !input.remote_is_playing {
        return PartySyncDecision {
            action: if input.local_is_playing {
                "pause".to_string()
            } else {
                "none".to_string()
            },
            effective_rate: input.user_playback_rate,
            target_ms: Some(target_ms),
            fade_factor: None,
            restore_after_ms: None,
        };
    }

    if !input.local_is_playing && !input.loading_track {
        return PartySyncDecision {
            action: "play".to_string(),
            effective_rate: input.user_playback_rate,
            target_ms: Some(target_ms),
            fade_factor: None,
            restore_after_ms: None,
        };
    }

    let drift_ms = target_ms - input.local_position_ms;
    let abs_drift = drift_ms.abs();
    if abs_drift <= PARTY_DRIFT_DEADBAND_MS {
        PartySyncDecision {
            action: "rateOnly".to_string(),
            effective_rate: input.user_playback_rate,
            target_ms: Some(target_ms),
            fade_factor: None,
            restore_after_ms: None,
        }
    } else if abs_drift <= PARTY_DRIFT_SOFT_LIMIT_MS {
        let stretch = if drift_ms > 0 { 1.015 } else { 0.985 };
        let effective =
            (input.user_playback_rate * stretch).clamp(MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE);
        PartySyncDecision {
            action: "rateOnly".to_string(),
            effective_rate: effective,
            target_ms: Some(target_ms),
            fade_factor: None,
            restore_after_ms: None,
        }
    } else if input.now_ms - input.last_party_hard_seek_ms >= PARTY_HARD_SEEK_COOLDOWN_MS {
        PartySyncDecision {
            action: "fadeSeek".to_string(),
            effective_rate: input.user_playback_rate,
            target_ms: Some(target_ms),
            fade_factor: Some(PARTY_FADE_VOLUME_FACTOR),
            restore_after_ms: Some(PARTY_FADE_RESTORE_MS),
        }
    } else {
        PartySyncDecision {
            action: "suppressedCooldown".to_string(),
            effective_rate: input.user_playback_rate,
            target_ms: Some(target_ms),
            fade_factor: None,
            restore_after_ms: None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(id: &str, dur: i32) -> Track {
        Track {
            id: id.to_string(),
            title: format!("Title {id}"),
            artist: "Artist".to_string(),
            album: "Album".to_string(),
            duration_seconds: dur,
            ..Track::default()
        }
    }

    #[test]
    fn tracker_scales_seconds_by_playback_rate_and_rate_changes() {
        let mut tracker = ListeningStatsTracker::default();
        let t = track("rate_t", 200);
        tracker.start_track(&t);
        tracker.set_context(Some("innerTube".to_string()), true);
        // 20s wall clock at 1.5x = 30s
        tracker.on_play(&t, 1_000, 1.5);
        // Switch to 2.0x after 20s wall clock
        tracker.on_rate_change(21_000, 2.0);
        // 15s wall clock at 2.0x = 30s -> total 60s
        let (_, listened, kind, meta) = tracker.flush(36_000, 200.0, false, false).expect("flush");
        assert_eq!(listened, 60);
        assert_eq!(kind, ListeningEventKind::Partial);
        assert_eq!(meta.started_at, Some(1_000));
        assert_eq!(meta.source.as_deref(), Some("innerTube"));
        assert!(meta.is_party);
        assert_eq!(meta.playback_rate, Some(2.0));
    }

    #[test]
    fn tracker_on_play_same_track_mid_playback_preserves_elapsed() {
        let mut tracker = ListeningStatsTracker::default();
        let t = track("same_t", 200);
        tracker.on_play(&t, 0, 1.0);
        // Pause and resume
        tracker.on_pause(25_000);
        tracker.on_play(&t, 60_000, 1.0);
        let (_, listened, kind, meta) = tracker.flush(75_000, 200.0, false, false).expect("flush");
        assert_eq!(listened, 40);
        assert_eq!(kind, ListeningEventKind::Partial);
        assert_eq!(meta.started_at, Some(0));
    }
}
