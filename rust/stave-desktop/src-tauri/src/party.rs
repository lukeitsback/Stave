use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use futures_util::{SinkExt, StreamExt};
use rand::rngs::OsRng;
use rand::Rng;
use reqwest::Url;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use stave_core::DiagnosticsBuffer;
use tauri::{AppHandle, Emitter};
use tokio::runtime::Handle;
use tokio::sync::mpsc;
use tokio::task::JoinHandle;
use tokio_tungstenite::tungstenite::Message;

pub const ROOM_CODE_ALPHABET: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
pub const ROOM_CODE_LENGTH: usize = 6;
pub const MAX_QUEUE_SIZE: usize = 500;
pub const MAX_IMPORT_BATCH: usize = 50;
pub const MAX_PARTICIPANT_ID_LEN: usize = 80;
pub const MAX_DISPLAY_NAME_LEN: usize = 32;
pub const MAX_TRACK_ID_LEN: usize = 160;
pub const MAX_TEXT_LEN: usize = 240;
pub const MAX_COVER_URL_LEN: usize = 1000;
pub const MAX_DURATION_SECONDS: i32 = 24 * 60 * 60;

const HEARTBEAT_INTERVAL: Duration = Duration::from_secs(25);
const DISCOVERY_TIMEOUT: Duration = Duration::from_secs(6);
const HOST_DEPARTURE_GRACE: Duration = Duration::from_secs(8);
const MAX_RECONNECT_ATTEMPTS: u32 = 5;

const NTP_WINDOW_SIZE: usize = 16;
const NTP_HANDOFF_MULTIPLIER: f64 = 2.5;
const NTP_MIN_SAMPLES_IQR: usize = 5;
const NTP_MAX_VALID_RTT_MS: i64 = 4_000;
const NTP_BURST_COUNT: usize = 5;
const NTP_BURST_INTERVAL: Duration = Duration::from_millis(250);
const NTP_STEADY_INTERVAL: Duration = Duration::from_secs(30);

use crate::i18n::encode_i18n_msg;

const MISSING_RELAY_CONFIG_KEY: &str = "rust.party.relayNotConfigured";
const WIRE_HOST_ENDED_REASON: &str = "The host ended the Party session.";
const LEGACY_IT_HOST_ENDED_REASON: &str = "L'host ha terminato la sessione Party.";

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn clamp_chars(raw: &str, max_chars: usize) -> String {
    raw.chars().take(max_chars).collect()
}

pub fn generate_room_code() -> String {
    let mut rng = OsRng;
    (0..ROOM_CODE_LENGTH)
        .map(|_| {
            let idx = rng.gen_range(0..ROOM_CODE_ALPHABET.len());
            ROOM_CODE_ALPHABET[idx] as char
        })
        .collect()
}

pub fn sanitize_room_code(raw: &str) -> String {
    raw.to_ascii_uppercase()
        .chars()
        .filter(|c| c.is_ascii() && ROOM_CODE_ALPHABET.contains(&(*c as u8)))
        .take(ROOM_CODE_LENGTH)
        .collect()
}

pub fn sanitize_display_name(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return "Guest".to_string();
    }
    clamp_chars(trimmed, MAX_DISPLAY_NAME_LEN)
}

pub fn generate_item_id() -> String {
    const URL_SAFE: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let mut rng = OsRng;
    (0..12)
        .map(|_| {
            let idx = rng.gen_range(0..URL_SAFE.len());
            URL_SAFE[idx] as char
        })
        .collect()
}

pub fn generate_participant_id() -> String {
    let mut bytes = [0u8; 8];
    OsRng.fill(&mut bytes);
    let hex: String = bytes.iter().map(|b| format!("{b:02x}")).collect();
    format!("desk_{hex}")
}

pub fn redact_party_secrets(raw: &str) -> String {
    let mut out = stave_core::redact_sensitive_data(raw);
    for needle in ["apikey=", "access_token=", "token=", "sig=", "lsig="] {
        out = redact_query_param(&out, needle);
    }
    out = redact_json_field(&out, "\"access_token\"");
    out = redact_json_field(&out, "\"apikey\"");
    out
}

fn redact_query_param(input: &str, key_eq: &str) -> String {
    let lower = input.to_ascii_lowercase();
    let key_lower = key_eq.to_ascii_lowercase();
    let mut result = String::with_capacity(input.len());
    let mut pos = 0;
    while let Some(rel) = lower[pos..].find(&key_lower) {
        let start = pos + rel;
        let val_start = start + key_eq.len();
        result.push_str(&input[pos..val_start]);
        let end_rel = input[val_start..]
            .find(['&', ' ', '\t', '\r', '\n', '"', '\''])
            .unwrap_or(input.len() - val_start);
        result.push_str("[REDACTED]");
        pos = val_start + end_rel;
    }
    result.push_str(&input[pos..]);
    result
}

fn redact_json_field(input: &str, quoted_key: &str) -> String {
    let lower = input.to_ascii_lowercase();
    let key_lower = quoted_key.to_ascii_lowercase();
    let mut result = String::with_capacity(input.len());
    let mut pos = 0;
    while let Some(rel) = lower[pos..].find(&key_lower) {
        let start = pos + rel;
        let after_key = start + quoted_key.len();
        result.push_str(&input[pos..after_key]);
        let rest = &input[after_key..];
        if let Some(colon_rel) = rest.find(':') {
            let after_colon = colon_rel + 1;
            let trimmed_ws_len = rest[after_colon..]
                .find(|c: char| !c.is_whitespace())
                .unwrap_or(0);
            let q_pos = after_colon + trimmed_ws_len;
            if rest[q_pos..].starts_with('"') {
                result.push_str(&rest[..q_pos + 1]);
                let val_rest = &rest[q_pos + 1..];
                if let Some(close_rel) = val_rest.find('"') {
                    result.push_str("[REDACTED]\"");
                    pos = after_key + q_pos + 1 + close_rel + 1;
                    continue;
                }
            }
        }
        pos = after_key;
    }
    result.push_str(&input[pos..]);
    result
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PartyTrack {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    #[serde(default)]
    pub cover_url: String,
    #[serde(default)]
    pub duration_seconds: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PartyParticipant {
    #[serde(default)]
    pub id: String,
    #[serde(default = "default_guest_name")]
    pub name: String,
    #[serde(default)]
    pub is_host: bool,
    #[serde(default)]
    pub joined_at: f64,
}

fn default_guest_name() -> String {
    "Guest".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PartyQueueItem {
    #[serde(default)]
    pub queue_item_id: String,
    pub track: PartyTrack,
    #[serde(default)]
    pub added_by_id: String,
    #[serde(default = "default_guest_name")]
    pub added_by_name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PartyWireState {
    #[serde(default = "default_state_type", rename = "type")]
    pub msg_type: String,
    #[serde(default)]
    pub host_id: String,
    #[serde(default)]
    pub server_sent_at_ms: i64,
    #[serde(default)]
    pub room_code: String,
    #[serde(default)]
    pub participants: Vec<PartyParticipant>,
    #[serde(default)]
    pub queue: Vec<PartyQueueItem>,
    #[serde(default)]
    pub current_queue_item_id: Option<String>,
    #[serde(default)]
    pub is_playing: bool,
    #[serde(default)]
    pub position_seconds: i32,
    #[serde(default)]
    pub position_ms: i64,
    #[serde(default)]
    pub playback_updated_at_ms: i64,
    #[serde(default)]
    pub allow_guest_controls: bool,
    #[serde(default)]
    pub revision: i32,
}

fn default_state_type() -> String {
    "state".to_string()
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PartyUiState {
    pub is_connecting: bool,
    pub is_connected: bool,
    pub is_reconnecting: bool,
    pub room_code: String,
    pub is_host: bool,
    pub participants: Vec<PartyParticipant>,
    pub queue: Vec<PartyQueueItem>,
    pub current_queue_item_id: Option<String>,
    pub remote_is_playing: bool,
    pub position_seconds: i32,
    pub position_ms: i64,
    pub playback_updated_at_ms: i64,
    pub listen_along_enabled: bool,
    pub allow_guest_controls: bool,
    pub error: Option<String>,
    pub ntp_offset_ms: i64,
    pub ntp_rtt_ms: i64,
    pub is_clock_synced: bool,
    pub host_id: String,
    pub revision: i32,
    pub server_sent_at_ms: i64,
}

impl PartyUiState {
    fn apply_wire(&mut self, wire: &PartyWireState, is_host: bool) {
        self.room_code = wire.room_code.clone();
        self.is_host = is_host;
        self.host_id = wire.host_id.clone();
        self.participants = wire.participants.clone();
        self.queue = wire.queue.clone();
        self.current_queue_item_id = wire.current_queue_item_id.clone();
        self.remote_is_playing = wire.is_playing;
        self.position_seconds = wire.position_seconds.max(0);
        self.position_ms = wire.position_ms.max(0);
        self.playback_updated_at_ms = wire.playback_updated_at_ms;
        self.allow_guest_controls = wire.allow_guest_controls;
        self.revision = wire.revision;
        self.server_sent_at_ms = wire.server_sent_at_ms;
    }
}

pub fn parse_duration_seconds(value: Option<&Value>) -> i32 {
    let Some(val) = value else { return 0 };
    if let Some(num) = val.as_f64() {
        if !num.is_finite() {
            return 0;
        }
        return (num as i32).clamp(0, MAX_DURATION_SECONDS);
    }
    let Some(raw) = val.as_str() else { return 0 };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return 0;
    }
    if trimmed.contains(':') {
        let parts: Vec<&str> = trimmed.split(':').collect();
        let parsed = match parts.as_slice() {
            [m, s] => match (m.parse::<i32>(), s.parse::<i32>()) {
                (Ok(mm), Ok(ss)) if mm >= 0 && ss >= 0 => {
                    Some(mm.saturating_mul(60).saturating_add(ss))
                }
                _ => None,
            },
            [h, m, s] => match (h.parse::<i32>(), m.parse::<i32>(), s.parse::<i32>()) {
                (Ok(hh), Ok(mm), Ok(ss)) if hh >= 0 && mm >= 0 && ss >= 0 => Some(
                    hh.saturating_mul(3600)
                        .saturating_add(mm.saturating_mul(60))
                        .saturating_add(ss),
                ),
                _ => None,
            },
            _ => None,
        };
        return parsed.unwrap_or(0).clamp(0, MAX_DURATION_SECONDS);
    }
    trimmed
        .parse::<f64>()
        .ok()
        .filter(|v| v.is_finite())
        .map(|v| (v as i32).clamp(0, MAX_DURATION_SECONDS))
        .unwrap_or(0)
}

pub fn sanitize_track(raw: Option<&Value>) -> Option<PartyTrack> {
    let obj = raw?.as_object()?;
    let id = value_to_string(obj.get("id"))
        .trim()
        .chars()
        .take(MAX_TRACK_ID_LEN)
        .collect::<String>();
    let title = value_to_string(obj.get("title"))
        .trim()
        .chars()
        .take(MAX_TEXT_LEN)
        .collect::<String>();
    if id.is_empty() || title.is_empty() {
        return None;
    }
    let artist_raw = value_to_string(obj.get("artist"));
    let artist = if artist_raw.trim().is_empty() {
        "Unknown Artist".to_string()
    } else {
        clamp_chars(artist_raw.trim(), MAX_TEXT_LEN)
    };
    let album = clamp_chars(value_to_string(obj.get("album")).trim(), MAX_TEXT_LEN);
    let cover_url = clamp_chars(
        value_to_string(obj.get("coverUrl")).trim(),
        MAX_COVER_URL_LEN,
    );
    let duration_seconds =
        parse_duration_seconds(obj.get("durationSeconds").or_else(|| obj.get("duration")));
    Some(PartyTrack {
        id,
        title,
        artist,
        album,
        cover_url,
        duration_seconds,
    })
}

pub fn track_to_party_json(track: &PartyTrack) -> Value {
    json!({
        "id": clamp_chars(track.id.trim(), MAX_TRACK_ID_LEN),
        "title": clamp_chars(track.title.trim(), MAX_TEXT_LEN),
        "artist": if track.artist.trim().is_empty() {
            "Unknown Artist".to_string()
        } else {
            clamp_chars(track.artist.trim(), MAX_TEXT_LEN)
        },
        "album": clamp_chars(track.album.trim(), MAX_TEXT_LEN),
        "coverUrl": clamp_chars(track.cover_url.trim(), MAX_COVER_URL_LEN),
        "durationSeconds": track.duration_seconds.clamp(0, MAX_DURATION_SECONDS),
    })
}

fn value_to_string(val: Option<&Value>) -> String {
    match val {
        Some(Value::String(s)) => s.clone(),
        Some(Value::Number(n)) => n.to_string(),
        Some(Value::Bool(b)) => b.to_string(),
        _ => String::new(),
    }
}

fn get_long_or_none(obj: &serde_json::Map<String, Value>, key: &str) -> Option<i64> {
    let val = obj.get(key)?;
    if let Some(n) = val.as_i64() {
        return Some(n);
    }
    if let Some(f) = val.as_f64() {
        if f.is_finite() {
            return Some(f as i64);
        }
        return None;
    }
    val.as_str().and_then(|s| s.trim().parse::<i64>().ok())
}

fn get_double_or_none(obj: &serde_json::Map<String, Value>, key: &str) -> Option<f64> {
    let val = obj.get(key)?;
    if let Some(f) = val.as_f64() {
        return if f.is_finite() { Some(f) } else { None };
    }
    val.as_str()
        .and_then(|s| s.trim().parse::<f64>().ok())
        .filter(|v| v.is_finite())
}

fn get_strict_bool(obj: &serde_json::Map<String, Value>, key: &str) -> Option<bool> {
    obj.get(key).and_then(Value::as_bool)
}

fn get_strict_bool_or_false(obj: &serde_json::Map<String, Value>, key: &str) -> bool {
    get_strict_bool(obj, key) == Some(true)
}

fn resolve_explicit_position_ms(obj: &serde_json::Map<String, Value>) -> Option<i64> {
    if let Some(ms) = get_long_or_none(obj, "positionMs") {
        return Some(ms);
    }
    if let Some(sec) = get_long_or_none(obj, "positionSeconds") {
        return Some(sec.saturating_mul(1000));
    }
    get_double_or_none(obj, "position").map(|p| (p * 1000.0) as i64)
}

/// Pure, deterministic authoritative host engine matching Android's `PartyHostEngine`.
pub struct PartyHostEngine {
    pub room_code: String,
    pub host_id: String,
    participants: Vec<PartyParticipant>,
    queue: Vec<PartyQueueItem>,
    current_queue_item_id: Option<String>,
    is_playing: bool,
    position_ms: i64,
    playback_updated_at_ms: i64,
    allow_guest_controls: bool,
    revision: i32,
    clock_fn: Box<dyn Fn() -> i64 + Send + Sync>,
    item_id_fn: Box<dyn Fn() -> String + Send + Sync>,
}

impl PartyHostEngine {
    pub fn new(host_id: String, host_display_name: &str) -> Self {
        Self::with_hooks(
            generate_room_code(),
            host_id,
            host_display_name,
            Box::new(now_ms),
            Box::new(generate_item_id),
        )
    }

    pub fn with_hooks(
        room_code: String,
        host_id: String,
        host_display_name: &str,
        clock_fn: Box<dyn Fn() -> i64 + Send + Sync>,
        item_id_fn: Box<dyn Fn() -> String + Send + Sync>,
    ) -> Self {
        let now = clock_fn();
        let host = PartyParticipant {
            id: host_id.clone(),
            name: sanitize_display_name(host_display_name),
            is_host: true,
            joined_at: now as f64 / 1000.0,
        };
        Self {
            room_code,
            host_id,
            participants: vec![host],
            queue: Vec::new(),
            current_queue_item_id: None,
            is_playing: false,
            position_ms: 0,
            playback_updated_at_ms: now,
            allow_guest_controls: false,
            revision: 1,
            clock_fn,
            item_id_fn,
        }
    }

    pub fn register_guest(&mut self, participant_id: &str, display_name: &str) -> PartyWireState {
        let safe_id = clamp_chars(participant_id.trim(), MAX_PARTICIPANT_ID_LEN);
        if safe_id.is_empty() || safe_id == self.host_id {
            return self.snapshot();
        }
        let name = sanitize_display_name(display_name);
        if let Some(existing) = self.participants.iter_mut().find(|p| p.id == safe_id) {
            existing.name = name;
        } else {
            self.participants.push(PartyParticipant {
                id: safe_id,
                name,
                is_host: false,
                joined_at: (self.clock_fn)() as f64 / 1000.0,
            });
        }
        self.revision += 1;
        self.snapshot()
    }

    pub fn remove_participant(&mut self, participant_id: &str) -> Option<PartyWireState> {
        let safe_id = participant_id.trim();
        if safe_id.is_empty() || safe_id == self.host_id {
            return None;
        }
        let idx = self
            .participants
            .iter()
            .position(|p| p.id == safe_id && !p.is_host)?;
        self.participants.remove(idx);
        self.revision += 1;
        Some(self.snapshot())
    }

    pub fn handle_ping(&self, from_id: &str, client_send_ms: i64) -> Value {
        let t2 = (self.clock_fn)();
        let t3 = (self.clock_fn)();
        json!({
            "toId": from_id,
            "hostId": self.host_id,
            "clientSendMs": client_send_ms,
            "serverRecvAtMs": t2,
            "serverSentAtMs": t3,
        })
    }

    pub fn handle_command(
        &mut self,
        from_id: &str,
        action: &str,
        payload: &Value,
    ) -> Option<PartyWireState> {
        let participant = self.participants.iter().find(|p| p.id == from_id)?.clone();
        let obj = payload.as_object()?;
        let is_host = from_id == self.host_id && participant.is_host;
        let can_control = is_host || self.allow_guest_controls;
        let now = (self.clock_fn)();
        let mut changed = false;

        match action {
            "add_track" => {
                if can_control && self.queue.len() < MAX_QUEUE_SIZE {
                    if let Some(track) = sanitize_track(obj.get("track")) {
                        let should_start = self.current_queue_item_id.is_none();
                        let item_id = (self.item_id_fn)();
                        self.queue.push(PartyQueueItem {
                            queue_item_id: item_id.clone(),
                            track,
                            added_by_id: from_id.to_string(),
                            added_by_name: participant.name,
                        });
                        if should_start {
                            self.current_queue_item_id = Some(item_id);
                            self.position_ms = 0;
                            self.playback_updated_at_ms = now;
                            self.is_playing = true;
                        }
                        changed = true;
                    }
                }
            }
            "host_set_current" => {
                if is_host {
                    if let Some(track) = sanitize_track(obj.get("track")) {
                        if let Some(item_id) =
                            self.find_or_append_track(track, from_id, &participant.name)
                        {
                            self.current_queue_item_id = Some(item_id);
                            self.position_ms =
                                get_long_or_none(obj, "positionMs").unwrap_or(0).max(0);
                            self.is_playing = get_strict_bool_or_false(obj, "isPlaying");
                            self.playback_updated_at_ms = now;
                            changed = true;
                        }
                    }
                }
            }
            "host_play_track" | "play_track_now" => {
                if can_control {
                    if let Some(track) = sanitize_track(obj.get("track")) {
                        if let Some(item_id) =
                            self.find_or_append_track(track, from_id, &participant.name)
                        {
                            self.current_queue_item_id = Some(item_id);
                            self.position_ms = 0;
                            self.is_playing = true;
                            self.playback_updated_at_ms = now;
                            changed = true;
                        }
                    }
                }
            }
            "remove_track" => {
                if can_control {
                    let item_id = value_to_string(obj.get("queueItemId"));
                    if let Some(old_index) =
                        self.queue.iter().position(|it| it.queue_item_id == item_id)
                    {
                        let was_current =
                            self.current_queue_item_id.as_deref() == Some(item_id.as_str());
                        self.queue.remove(old_index);
                        if was_current {
                            if self.queue.is_empty() {
                                self.current_queue_item_id = None;
                                self.is_playing = false;
                            } else {
                                let replacement = old_index.min(self.queue.len() - 1);
                                self.current_queue_item_id =
                                    Some(self.queue[replacement].queue_item_id.clone());
                                self.is_playing = true;
                            }
                            self.position_ms = 0;
                            self.playback_updated_at_ms = now;
                        }
                        changed = true;
                    }
                }
            }
            "move_track" => {
                if can_control {
                    let item_id = value_to_string(obj.get("queueItemId"));
                    let target_id = value_to_string(obj.get("targetQueueItemId"));
                    let place_after = get_strict_bool_or_false(obj, "placeAfter");
                    if let Some(old_index) =
                        self.queue.iter().position(|it| it.queue_item_id == item_id)
                    {
                        if !target_id.is_empty() {
                            if let Some(target_index) = self
                                .queue
                                .iter()
                                .position(|it| it.queue_item_id == target_id)
                            {
                                if target_index != old_index {
                                    let moved = self.queue.remove(old_index);
                                    if let Some(dest) = self
                                        .queue
                                        .iter()
                                        .position(|it| it.queue_item_id == target_id)
                                    {
                                        let insert_at = if place_after { dest + 1 } else { dest };
                                        self.queue.insert(insert_at, moved);
                                        changed = true;
                                    } else {
                                        self.queue.insert(old_index, moved);
                                    }
                                }
                            }
                        } else if !self.queue.is_empty() {
                            let requested = get_long_or_none(obj, "toIndex")
                                .unwrap_or(old_index as i64)
                                .clamp(0, (self.queue.len() - 1) as i64)
                                as usize;
                            if requested != old_index {
                                let moved = self.queue.remove(old_index);
                                self.queue.insert(requested, moved);
                                changed = true;
                            }
                        }
                    }
                }
            }
            "import_playlist" | "add_tracks_batch" => {
                if can_control {
                    let mut added_count = 0usize;
                    if let Some(arr) = obj.get("tracks").and_then(Value::as_array) {
                        for raw in arr.iter().take(MAX_IMPORT_BATCH) {
                            if self.queue.len() >= MAX_QUEUE_SIZE {
                                break;
                            }
                            if let Some(track) = sanitize_track(Some(raw)) {
                                self.queue.push(PartyQueueItem {
                                    queue_item_id: (self.item_id_fn)(),
                                    track,
                                    added_by_id: from_id.to_string(),
                                    added_by_name: participant.name.clone(),
                                });
                                added_count += 1;
                            }
                        }
                    }
                    if added_count > 0 {
                        if self.current_queue_item_id.is_none() {
                            if let Some(first) = self.queue.first() {
                                self.current_queue_item_id = Some(first.queue_item_id.clone());
                                self.position_ms = 0;
                                self.playback_updated_at_ms = now;
                            }
                        }
                        changed = true;
                    }
                }
            }
            "play_track" => {
                if can_control {
                    let item_id = value_to_string(obj.get("queueItemId"));
                    if self.queue.iter().any(|it| it.queue_item_id == item_id) {
                        self.current_queue_item_id = Some(item_id);
                        self.position_ms = 0;
                        self.playback_updated_at_ms = now;
                        self.is_playing = true;
                        changed = true;
                    }
                }
            }
            "play_pause" => {
                if can_control {
                    if let Some(pos_ms) = resolve_explicit_position_ms(obj) {
                        self.position_ms = pos_ms.max(0);
                    } else if self.is_playing {
                        let elapsed = (now - self.playback_updated_at_ms).max(0);
                        self.position_ms = self.position_ms.saturating_add(elapsed);
                    }
                    let target_playing =
                        get_strict_bool(obj, "isPlaying").unwrap_or(!self.is_playing);
                    self.is_playing =
                        if self.current_queue_item_id.is_none() || self.queue.is_empty() {
                            false
                        } else {
                            target_playing
                        };
                    self.playback_updated_at_ms = now;
                    changed = true;
                }
            }
            "stop" => {
                if can_control {
                    self.is_playing = false;
                    self.position_ms = 0;
                    self.playback_updated_at_ms = now;
                    changed = true;
                }
            }
            "next" | "previous" => {
                if can_control && !self.queue.is_empty() {
                    let current_index = self
                        .current_queue_item_id
                        .as_deref()
                        .and_then(|cid| self.queue.iter().position(|it| it.queue_item_id == cid))
                        .unwrap_or(0);
                    let len = self.queue.len() as i64;
                    let delta = if action == "next" { 1 } else { -1 };
                    let new_index = (current_index as i64 + delta).rem_euclid(len) as usize;
                    self.current_queue_item_id = Some(self.queue[new_index].queue_item_id.clone());
                    self.position_ms = 0;
                    self.playback_updated_at_ms = now;
                    self.is_playing = true;
                    changed = true;
                }
            }
            "set_permissions" | "host_control" => {
                if is_host {
                    self.allow_guest_controls = get_strict_bool_or_false(obj, "allowGuestControls");
                    changed = true;
                }
            }
            "sync_playback" if can_control => {
                if let Some(qid_val) = obj.get("queueItemId") {
                    if !qid_val.is_null() {
                        let item_id = qid_val.as_str().unwrap_or("").trim();
                        if item_id.is_empty() {
                            self.current_queue_item_id = None;
                        } else if self.queue.iter().any(|it| it.queue_item_id == item_id) {
                            self.current_queue_item_id = Some(item_id.to_string());
                        }
                    }
                }
                self.is_playing = get_strict_bool_or_false(obj, "isPlaying");
                if let Some(pos_ms) = resolve_explicit_position_ms(obj) {
                    self.position_ms = pos_ms.max(0);
                }
                if let Some(dur) = get_long_or_none(obj, "durationSeconds") {
                    if dur > 0 {
                        let clamped = dur.clamp(0, MAX_DURATION_SECONDS as i64) as i32;
                        if let Some(cid) = self.current_queue_item_id.as_deref() {
                            if let Some(item) =
                                self.queue.iter_mut().find(|it| it.queue_item_id == cid)
                            {
                                item.track.duration_seconds = clamped;
                            }
                        }
                    }
                }
                if self.current_queue_item_id.is_none() {
                    self.is_playing = false;
                    self.position_ms = 0;
                }
                self.playback_updated_at_ms = now;
                changed = true;
            }
            _ => {}
        }

        if changed {
            self.revision += 1;
            Some(self.snapshot())
        } else {
            None
        }
    }

    pub fn sync_host_playback(
        &mut self,
        queue_item_id: Option<&str>,
        is_playing: bool,
        position_ms: i64,
        duration_seconds: Option<i32>,
    ) -> PartyWireState {
        let mut map = serde_json::Map::new();
        if let Some(qid) = queue_item_id {
            map.insert("queueItemId".to_string(), Value::String(qid.to_string()));
        }
        map.insert("isPlaying".to_string(), Value::Bool(is_playing));
        map.insert("positionMs".to_string(), Value::from(position_ms.max(0)));
        if let Some(dur) = duration_seconds {
            if dur > 0 {
                map.insert("durationSeconds".to_string(), Value::from(dur));
            }
        }
        let host_id = self.host_id.clone();
        self.handle_command(&host_id, "sync_playback", &Value::Object(map))
            .unwrap_or_else(|| self.snapshot())
    }

    pub fn snapshot(&self) -> PartyWireState {
        let mut participants = self.participants.clone();
        participants.sort_by(|a, b| {
            (!a.is_host)
                .cmp(&(!b.is_host))
                .then_with(|| a.joined_at.total_cmp(&b.joined_at))
        });
        PartyWireState {
            msg_type: "state".to_string(),
            host_id: self.host_id.clone(),
            server_sent_at_ms: (self.clock_fn)(),
            room_code: self.room_code.clone(),
            participants,
            queue: self.queue.clone(),
            current_queue_item_id: self.current_queue_item_id.clone(),
            is_playing: self.is_playing,
            position_seconds: (self.position_ms / 1000).max(0) as i32,
            position_ms: self.position_ms.max(0),
            playback_updated_at_ms: self.playback_updated_at_ms,
            allow_guest_controls: self.allow_guest_controls,
            revision: self.revision,
        }
    }

    pub fn build_terminated_payload(&self, reason: &str) -> Value {
        json!({
            "hostId": self.host_id,
            "reason": reason,
        })
    }

    fn find_or_append_track(
        &mut self,
        track: PartyTrack,
        added_by_id: &str,
        added_by_name: &str,
    ) -> Option<String> {
        if let Some(existing) = self.queue.iter().find(|it| it.track.id == track.id) {
            return Some(existing.queue_item_id.clone());
        }
        if self.queue.len() >= MAX_QUEUE_SIZE {
            return None;
        }
        let item_id = (self.item_id_fn)();
        self.queue.push(PartyQueueItem {
            queue_item_id: item_id.clone(),
            track,
            added_by_id: added_by_id.to_string(),
            added_by_name: added_by_name.to_string(),
        });
        Some(item_id)
    }
}

#[derive(Debug, Clone, Copy)]
struct NtpSample {
    rtt_ms: i64,
    offset_ms: i64,
}

/// Symmetric 4-timestamp NTP synchronizer with bootstrap min-RTT, IQR filter,
/// and 3-spike handoff reset matching Android's `PartyNtpSynchronizer`.
#[derive(Debug, Default)]
pub struct PartyNtpSynchronizer {
    samples: Vec<NtpSample>,
    consecutive_spikes: u32,
    pub estimated_offset_ms: i64,
    pub last_rtt_ms: i64,
    pub is_synchronized: bool,
}

impl PartyNtpSynchronizer {
    pub fn on_pong(&mut self, t1: i64, t2: i64, t3: i64, t4: i64) {
        let rtt = (t4 - t1) - (t3 - t2);
        if rtt <= 0 || rtt > NTP_MAX_VALID_RTT_MS {
            return;
        }
        let offset = ((t1 - t2) + (t4 - t3)) / 2;
        let avg_rtt = if self.samples.is_empty() {
            rtt as f64
        } else {
            self.samples.iter().map(|s| s.rtt_ms as f64).sum::<f64>() / self.samples.len() as f64
        };
        if (rtt as f64) > avg_rtt * NTP_HANDOFF_MULTIPLIER {
            self.consecutive_spikes += 1;
            if self.consecutive_spikes >= 3 {
                self.samples.clear();
                self.consecutive_spikes = 0;
            }
        } else {
            self.consecutive_spikes = 0;
        }

        if self.samples.len() >= NTP_WINDOW_SIZE {
            self.samples.remove(0);
        }
        self.samples.push(NtpSample {
            rtt_ms: rtt,
            offset_ms: offset,
        });
        self.last_rtt_ms = rtt;
        self.recompute();
    }

    fn recompute(&mut self) {
        if self.samples.is_empty() {
            return;
        }
        if self.samples.len() < NTP_MIN_SAMPLES_IQR {
            if let Some(best) = self.samples.iter().min_by_key(|s| s.rtt_ms) {
                self.estimated_offset_ms = best.offset_ms;
                self.is_synchronized = true;
            }
            return;
        }
        let mut sorted = self.samples.clone();
        sorted.sort_by_key(|s| s.rtt_ms);
        let q1 = sorted[sorted.len() / 4].rtt_ms;
        let q3 = sorted[(sorted.len() * 3) / 4].rtt_ms;
        let iqr = (q3 - q1).max(1);
        let max_allowed = q3 + ((1.5 * iqr as f64) as i64);
        let valid: Vec<NtpSample> = sorted
            .into_iter()
            .filter(|s| s.rtt_ms <= max_allowed)
            .collect();
        if valid.is_empty() {
            return;
        }
        let take_n = valid.len().div_ceil(2);
        let sum: i64 = valid.iter().take(take_n).map(|s| s.offset_ms).sum();
        self.estimated_offset_ms = sum / take_n as i64;
        self.is_synchronized = true;
    }

    pub fn reset(&mut self) {
        self.samples.clear();
        self.consecutive_spikes = 0;
        self.estimated_offset_ms = 0;
        self.last_rtt_ms = 0;
        self.is_synchronized = false;
    }
}

#[derive(Debug, Clone)]
pub struct PartyRelayConfig {
    pub supabase_url: String,
    pub anon_key: String,
}

impl PartyRelayConfig {
    pub fn from_env_or_build() -> Self {
        let url = std::env::var("STAVE_PARTY_SUPABASE_URL")
            .ok()
            .filter(|s| !s.trim().is_empty())
            .or_else(|| {
                std::env::var("SONORA_PARTY_SUPABASE_URL")
                    .ok()
                    .filter(|s| !s.trim().is_empty())
            })
            .or_else(|| option_env!("STAVE_PARTY_SUPABASE_URL").map(ToString::to_string))
            .unwrap_or_default();
        let key = std::env::var("STAVE_PARTY_SUPABASE_ANON_KEY")
            .ok()
            .filter(|s| !s.trim().is_empty())
            .or_else(|| {
                std::env::var("SONORA_PARTY_SUPABASE_ANON_KEY")
                    .ok()
                    .filter(|s| !s.trim().is_empty())
            })
            .or_else(|| option_env!("STAVE_PARTY_SUPABASE_ANON_KEY").map(ToString::to_string))
            .unwrap_or_default();
        Self {
            supabase_url: url.trim().to_string(),
            anon_key: key.trim().to_string(),
        }
    }

    pub fn is_configured(&self) -> bool {
        !self.supabase_url.trim().is_empty() && !self.anon_key.trim().is_empty()
    }

    fn parse_endpoint(&self, allow_insecure_loopback: bool) -> Result<(String, String), String> {
        let raw = self.supabase_url.trim().trim_end_matches('/');
        if raw.is_empty() {
            return Err(encode_i18n_msg("rust.party.relayUrlMissing", &[]));
        }
        let parsed =
            Url::parse(raw).map_err(|_| encode_i18n_msg("rust.party.relayUrlInvalid", &[]))?;
        let host = parsed
            .host_str()
            .ok_or_else(|| encode_i18n_msg("rust.party.relayHostMissing", &[]))?
            .to_ascii_lowercase();
        let is_loopback = host == "127.0.0.1" || host == "localhost" || host == "::1";
        let ws_scheme = match parsed.scheme() {
            "https" | "wss" => "wss",
            "http" | "ws" if allow_insecure_loopback && is_loopback => "ws",
            "http" | "ws" => {
                return Err(encode_i18n_msg("rust.party.relayHttpsRequired", &[]));
            }
            _ => return Err(encode_i18n_msg("rust.party.relaySchemeUnsupported", &[])),
        };
        let authority = match parsed.port() {
            Some(port) => format!("{host}:{port}"),
            None => host,
        };
        let path = parsed
            .path()
            .trim_end_matches('/')
            .trim_end_matches("/realtime/v1/websocket")
            .trim_end_matches('/');
        Ok((
            ws_scheme.to_string(),
            format!("{authority}{path}/realtime/v1/websocket"),
        ))
    }

    pub fn build_websocket_url(&self, allow_insecure_loopback: bool) -> Result<String, String> {
        let key = self.anon_key.trim();
        if key.is_empty() {
            return Err(encode_i18n_msg("rust.party.relayAnonKeyMissing", &[]));
        }
        let (ws_scheme, endpoint_path) = self.parse_endpoint(allow_insecure_loopback)?;
        let mut url = Url::parse(&format!("{ws_scheme}://{endpoint_path}"))
            .map_err(|_| encode_i18n_msg("rust.party.relayWsUrlInvalid", &[]))?;
        url.query_pairs_mut()
            .append_pair("apikey", key)
            .append_pair("vsn", "1.0.0");
        Ok(url.to_string())
    }

    pub fn redacted_endpoint(&self, allow_insecure_loopback: bool) -> String {
        match self.parse_endpoint(allow_insecure_loopback) {
            Ok((scheme, path)) => format!("{scheme}://{path}"),
            Err(_) => "wss://[invalid-relay]".to_string(),
        }
    }

    pub fn should_send_access_token(&self) -> bool {
        self.anon_key.trim().starts_with("eyJ")
    }
}

struct ActiveSession {
    room_code: String,
    is_host: bool,
    tx: mpsc::UnboundedSender<String>,
    host_engine: Option<Arc<Mutex<PartyHostEngine>>>,
    leaving: Arc<AtomicBool>,
    task: JoinHandle<()>,
}

pub type PartyStateListener = Arc<dyn Fn(&PartyUiState) + Send + Sync>;

pub struct PartyManager {
    rt_handle: Handle,
    diagnostics: Arc<DiagnosticsBuffer>,
    participant_id: String,
    relay_config: PartyRelayConfig,
    ui_state: Arc<Mutex<PartyUiState>>,
    app_handle: Arc<Mutex<Option<AppHandle>>>,
    state_listener: Arc<Mutex<Option<PartyStateListener>>>,
    session: Mutex<Option<ActiveSession>>,
    ref_counter: Arc<AtomicU64>,
}

impl PartyManager {
    pub fn new(rt_handle: Handle, diagnostics: Arc<DiagnosticsBuffer>) -> Self {
        Self {
            rt_handle,
            diagnostics,
            participant_id: generate_participant_id(),
            relay_config: PartyRelayConfig::from_env_or_build(),
            ui_state: Arc::new(Mutex::new(PartyUiState::default())),
            app_handle: Arc::new(Mutex::new(None)),
            state_listener: Arc::new(Mutex::new(None)),
            session: Mutex::new(None),
            ref_counter: Arc::new(AtomicU64::new(1)),
        }
    }

    pub fn set_app_handle(&self, handle: AppHandle) {
        if let Ok(mut guard) = self.app_handle.lock() {
            *guard = Some(handle);
        }
    }

    pub fn set_state_listener(&self, listener: PartyStateListener) {
        if let Ok(mut guard) = self.state_listener.lock() {
            *guard = Some(listener);
        }
    }

    pub fn get_state(&self) -> PartyUiState {
        self.ui_state.lock().map(|g| g.clone()).unwrap_or_default()
    }

    fn next_ref(&self) -> String {
        self.ref_counter.fetch_add(1, Ordering::Relaxed).to_string()
    }

    fn emit_state(&self) {
        let snapshot = self.get_state();
        if let Ok(guard) = self.app_handle.lock() {
            if let Some(app) = guard.as_ref() {
                let _ = app.emit("party-state", &snapshot);
            }
        }
        let listener = self.state_listener.lock().ok().and_then(|g| g.clone());
        if let Some(cb) = listener {
            cb(&snapshot);
        }
    }

    fn update_ui<F>(&self, f: F)
    where
        F: FnOnce(&mut PartyUiState),
    {
        if let Ok(mut guard) = self.ui_state.lock() {
            f(&mut guard);
        }
        self.emit_state();
    }

    pub fn create_room(
        self: &Arc<Self>,
        display_name: String,
        initial_track: Option<PartyTrack>,
        initial_pos_ms: i64,
        initial_playing: bool,
    ) -> Result<PartyUiState, String> {
        if !self.relay_config.is_configured() {
            let msg = encode_i18n_msg(MISSING_RELAY_CONFIG_KEY, &[]);
            self.update_ui(|s| {
                *s = PartyUiState {
                    error: Some(msg.clone()),
                    ..PartyUiState::default()
                };
            });
            return Err(msg);
        }
        self.leave_room_internal(false);

        let safe_name = sanitize_display_name(&display_name);
        let mut engine = PartyHostEngine::new(self.participant_id.clone(), &safe_name);
        if let Some(track) = initial_track {
            let payload = json!({
                "track": track_to_party_json(&track),
                "positionMs": initial_pos_ms.max(0),
                "isPlaying": initial_playing,
            });
            engine.handle_command(&self.participant_id, "host_set_current", &payload);
        }
        let room_code = engine.room_code.clone();
        let initial_wire = engine.snapshot();
        let engine_arc = Arc::new(Mutex::new(engine));

        self.update_ui(|s| {
            *s = PartyUiState {
                is_connecting: true,
                room_code: room_code.clone(),
                is_host: true,
                listen_along_enabled: true,
                ..PartyUiState::default()
            };
            s.apply_wire(&initial_wire, true);
        });

        self.start_session(room_code, safe_name, true, Some(engine_arc));
        Ok(self.get_state())
    }

    pub fn join_room(
        self: &Arc<Self>,
        room_code: String,
        display_name: String,
    ) -> Result<PartyUiState, String> {
        let normalized = sanitize_room_code(&room_code);
        if normalized.len() != ROOM_CODE_LENGTH {
            let msg = encode_i18n_msg("rust.party.invalidCode", &[]);
            self.update_ui(|s| {
                *s = PartyUiState {
                    error: Some(msg.clone()),
                    ..PartyUiState::default()
                };
            });
            return Err(msg);
        }
        if !self.relay_config.is_configured() {
            let msg = encode_i18n_msg(MISSING_RELAY_CONFIG_KEY, &[]);
            self.update_ui(|s| {
                *s = PartyUiState {
                    room_code: normalized,
                    error: Some(msg.clone()),
                    ..PartyUiState::default()
                };
            });
            return Err(msg);
        }
        self.leave_room_internal(false);

        let safe_name = sanitize_display_name(&display_name);
        self.update_ui(|s| {
            *s = PartyUiState {
                is_connecting: true,
                room_code: normalized.clone(),
                is_host: false,
                listen_along_enabled: true,
                ..PartyUiState::default()
            };
        });

        self.start_session(normalized, safe_name, false, None);
        Ok(self.get_state())
    }

    pub fn leave_room(&self) -> PartyUiState {
        self.leave_room_internal(true);
        self.get_state()
    }

    fn leave_room_internal(&self, reset_ui: bool) {
        let previous = self.session.lock().ok().and_then(|mut g| g.take());
        if let Some(sess) = previous {
            sess.leaving.store(true, Ordering::SeqCst);
            let topic = format!("realtime:stave-party-{}", sess.room_code);
            if sess.is_host {
                if let Some(eng) = &sess.host_engine {
                    if let Ok(guard) = eng.lock() {
                        let term = guard.build_terminated_payload(WIRE_HOST_ENDED_REASON);
                        let frame = json!({
                            "topic": topic,
                            "event": "broadcast",
                            "payload": {
                                "type": "broadcast",
                                "event": "party_terminated",
                                "payload": term,
                            },
                            "ref": self.next_ref(),
                        });
                        let _ = sess.tx.send(frame.to_string());
                    }
                }
            } else {
                let bye = json!({
                    "topic": topic,
                    "event": "broadcast",
                    "payload": {
                        "type": "broadcast",
                        "event": "guest_bye",
                        "payload": { "participantId": self.participant_id },
                    },
                    "ref": self.next_ref(),
                });
                let _ = sess.tx.send(bye.to_string());
            }
            let leave_frame = json!({
                "topic": topic,
                "event": "phx_leave",
                "payload": {},
                "ref": self.next_ref(),
            });
            let _ = sess.tx.send(leave_frame.to_string());
            let task = sess.task;
            self.rt_handle.spawn(async move {
                tokio::time::sleep(Duration::from_millis(80)).await;
                task.abort();
            });
        }
        if reset_ui {
            self.update_ui(|s| *s = PartyUiState::default());
        }
    }

    pub fn set_listen_along(&self, enabled: bool) -> PartyUiState {
        self.update_ui(|s| s.listen_along_enabled = enabled);
        self.get_state()
    }

    pub fn dispatch_action(&self, action: &str, payload: Value) -> Result<PartyUiState, String> {
        let (is_host, room_code, tx, host_engine) = {
            let guard = self
                .session
                .lock()
                .map_err(|_| encode_i18n_msg("rust.party.stateUnavailable", &[]))?;
            let Some(sess) = guard.as_ref() else {
                return Err(encode_i18n_msg("rust.party.notConnected", &[]));
            };
            (
                sess.is_host,
                sess.room_code.clone(),
                sess.tx.clone(),
                sess.host_engine.clone(),
            )
        };

        if is_host {
            let eng = host_engine
                .ok_or_else(|| encode_i18n_msg("rust.party.hostEngineUnavailable", &[]))?;
            let updated = eng
                .lock()
                .map_err(|_| encode_i18n_msg("rust.party.hostEngineLockFailed", &[]))?
                .handle_command(&self.participant_id, action, &payload);
            if let Some(wire) = updated {
                self.broadcast_state(&tx, &room_code, &wire);
                self.update_ui(|s| s.apply_wire(&wire, true));
            }
        } else {
            let mut envelope = payload.as_object().cloned().unwrap_or_default();
            envelope.insert(
                "fromId".to_string(),
                Value::String(self.participant_id.clone()),
            );
            envelope.insert("action".to_string(), Value::String(action.to_string()));
            let frame = json!({
                "topic": format!("realtime:stave-party-{room_code}"),
                "event": "broadcast",
                "payload": {
                    "type": "broadcast",
                    "event": "cmd",
                    "payload": Value::Object(envelope),
                },
                "ref": self.next_ref(),
            });
            let _ = tx.send(frame.to_string());
        }
        Ok(self.get_state())
    }

    pub fn sync_host_playback(
        &self,
        queue_item_id: Option<String>,
        is_playing: bool,
        position_ms: i64,
        duration_seconds: Option<i32>,
    ) {
        let (is_host, room_code, tx, host_engine) = {
            let Ok(guard) = self.session.lock() else {
                return;
            };
            let Some(sess) = guard.as_ref() else {
                return;
            };
            if !sess.is_host {
                return;
            }
            (
                sess.is_host,
                sess.room_code.clone(),
                sess.tx.clone(),
                sess.host_engine.clone(),
            )
        };
        if !is_host {
            return;
        }
        if let Some(eng) = host_engine {
            let wire = eng.lock().ok().map(|mut e| {
                e.sync_host_playback(
                    queue_item_id.as_deref(),
                    is_playing,
                    position_ms,
                    duration_seconds,
                )
            });
            if let Some(w) = wire {
                self.broadcast_state(&tx, &room_code, &w);
                self.update_ui(|s| s.apply_wire(&w, true));
            }
        }
    }

    fn broadcast_state(
        &self,
        tx: &mpsc::UnboundedSender<String>,
        room_code: &str,
        wire: &PartyWireState,
    ) {
        let frame = json!({
            "topic": format!("realtime:stave-party-{room_code}"),
            "event": "broadcast",
            "payload": {
                "type": "broadcast",
                "event": "state",
                "payload": wire,
            },
            "ref": self.next_ref(),
        });
        let _ = tx.send(frame.to_string());
    }

    fn start_session(
        self: &Arc<Self>,
        room_code: String,
        display_name: String,
        is_host: bool,
        host_engine: Option<Arc<Mutex<PartyHostEngine>>>,
    ) {
        let (tx, mut rx) = mpsc::unbounded_channel::<String>();
        let leaving = Arc::new(AtomicBool::new(false));
        let manager = Arc::clone(self);
        let room_for_task = room_code.clone();
        let name_for_task = display_name.clone();
        let tx_for_task = tx.clone();
        let engine_for_task = host_engine.clone();
        let leaving_for_task = Arc::clone(&leaving);

        let task = self.rt_handle.spawn(async move {
            let topic = format!("realtime:stave-party-{room_for_task}");
            let mut attempt: u32 = 0;
            let mut known_host_id: Option<String> = if is_host {
                Some(manager.participant_id.clone())
            } else {
                None
            };
            let mut last_accepted_revision: i32 = -1;
            let mut re_hello_sent = false;
            let mut had_connected = false;
            let ntp = Arc::new(Mutex::new(PartyNtpSynchronizer::default()));

            while !leaving_for_task.load(Ordering::SeqCst) {
                let ws_url = match manager.relay_config.build_websocket_url(false) {
                    Ok(u) => u,
                    Err(err) => {
                        let safe = redact_party_secrets(&err);
                        manager.update_ui(|s| {
                            s.is_connecting = false;
                            s.is_connected = false;
                            s.is_reconnecting = false;
                            s.error = Some(safe);
                        });
                        return;
                    }
                };

                let connect_res = tokio_tungstenite::connect_async(&ws_url).await;
                let ws_stream = match connect_res {
                    Ok((stream, _)) => stream,
                    Err(err) => {
                        let safe = redact_party_secrets(&err.to_string());
                        manager.diagnostics.log(
                            "party",
                            &format!(
                                "Relay WS connect failed ({}): {safe}",
                                manager.relay_config.redacted_endpoint(false)
                            ),
                        );
                        attempt += 1;
                        if leaving_for_task.load(Ordering::SeqCst) || attempt > MAX_RECONNECT_ATTEMPTS {
                            manager.update_ui(|s| {
                                s.is_connecting = false;
                                s.is_connected = false;
                                s.is_reconnecting = false;
                                s.error = Some(safe);
                            });
                            return;
                        }
                        let backoff_secs = [1u64, 2, 4, 8, 15][(attempt as usize - 1).min(4)];
                        manager.update_ui(|s| {
                            s.is_connecting = !had_connected;
                            s.is_reconnecting = had_connected;
                            s.error = Some(format!("Riconnessione al relay ({attempt}/{MAX_RECONNECT_ATTEMPTS})..."));
                        });
                        tokio::time::sleep(Duration::from_secs(backoff_secs)).await;
                        continue;
                    }
                };

                let (mut sink, mut stream) = ws_stream.split();
                let join_ref = manager.next_ref();
                let mut join_payload = serde_json::Map::new();
                join_payload.insert(
                    "config".to_string(),
                    json!({
                        "broadcast": { "self": false, "ack": false },
                        "presence": { "enabled": true, "key": manager.participant_id },
                        "private": false,
                    }),
                );
                if manager.relay_config.should_send_access_token() {
                    join_payload.insert(
                        "access_token".to_string(),
                        Value::String(manager.relay_config.anon_key.clone()),
                    );
                }
                let join_frame = json!({
                    "topic": topic,
                    "event": "phx_join",
                    "payload": Value::Object(join_payload),
                    "ref": join_ref,
                    "join_ref": join_ref,
                });
                if sink.send(Message::Text(join_frame.to_string().into())).await.is_err() {
                    attempt += 1;
                    continue;
                }

                let mut heartbeat_task: Option<JoinHandle<()>> = None;
                let mut ntp_task: Option<JoinHandle<()>> = None;
                let mut discovery_task: Option<JoinHandle<()>> = None;
                let mut host_grace_task: Option<JoinHandle<()>> = None;
                let mut fatal_exit = false;

                loop {
                    tokio::select! {
                        outgoing = rx.recv() => {
                            let Some(text) = outgoing else {
                                fatal_exit = true;
                                break;
                            };
                            if sink.send(Message::Text(text.into())).await.is_err() {
                                break;
                            }
                        }
                        incoming = stream.next() => {
                            let Some(Ok(msg)) = incoming else {
                                break;
                            };
                            let text = match msg {
                                Message::Text(t) => t.to_string(),
                                Message::Close(_) => break,
                                _ => continue,
                            };
                            let Ok(root) = serde_json::from_str::<Value>(&text) else {
                                continue;
                            };
                            let event = root.get("event").and_then(Value::as_str).unwrap_or("");
                            let frame_topic = root.get("topic").and_then(Value::as_str).unwrap_or("");
                            let payload = root.get("payload").cloned().unwrap_or(Value::Object(Default::default()));
                            let frame_ref = root.get("ref").and_then(Value::as_str).unwrap_or("");

                            match event {
                                "phx_reply" if frame_topic == topic && frame_ref == join_ref => {
                                    let status = payload.get("status").and_then(Value::as_str).unwrap_or("");
                                    if status != "ok" {
                                        let reason = payload
                                            .get("response")
                                            .map(|r| redact_party_secrets(&r.to_string()))
                                            .unwrap_or_else(|| {
                                                encode_i18n_msg("rust.party.relayAccessDenied", &[])
                                            });
                                        manager.update_ui(|s| {
                                            s.is_connecting = false;
                                            s.is_connected = false;
                                            s.is_reconnecting = false;
                                            s.error = Some(reason);
                                        });
                                        fatal_exit = true;
                                        break;
                                    }

                                    attempt = 0;
                                    let was_reconnect = had_connected;
                                    had_connected = true;
                                    if was_reconnect {
                                        if let Ok(mut n) = ntp.lock() {
                                            n.reset();
                                        }
                                    }

                                    // Track presence
                                    let track_frame = json!({
                                        "topic": topic,
                                        "event": "presence",
                                        "payload": {
                                            "type": "presence",
                                            "event": "track",
                                            "payload": {
                                                "participantId": manager.participant_id,
                                                "name": name_for_task,
                                                "isHost": is_host,
                                            }
                                        },
                                        "ref": manager.next_ref(),
                                    });
                                    let _ = tx_for_task.send(track_frame.to_string());

                                    // 25s Phoenix heartbeat
                                    if let Some(h) = heartbeat_task.take() {
                                        h.abort();
                                    }
                                    let hb_tx = tx_for_task.clone();
                                    let hb_mgr = Arc::clone(&manager);
                                    let hb_leave = Arc::clone(&leaving_for_task);
                                    heartbeat_task = Some(tokio::spawn(async move {
                                        let mut ticker = tokio::time::interval(HEARTBEAT_INTERVAL);
                                        ticker.tick().await;
                                        while !hb_leave.load(Ordering::SeqCst) {
                                            ticker.tick().await;
                                            let hb = json!({
                                                "topic": "phoenix",
                                                "event": "heartbeat",
                                                "payload": {},
                                                "ref": hb_mgr.next_ref(),
                                            });
                                            if hb_tx.send(hb.to_string()).is_err() {
                                                break;
                                            }
                                        }
                                    }));

                                    if is_host {
                                        if let Some(eng) = &engine_for_task {
                                            if let Ok(guard) = eng.lock() {
                                                let wire = guard.snapshot();
                                                manager.broadcast_state(&tx_for_task, &room_for_task, &wire);
                                                manager.update_ui(|s| {
                                                    s.is_connecting = false;
                                                    s.is_connected = true;
                                                    s.is_reconnecting = false;
                                                    s.error = None;
                                                    s.apply_wire(&wire, true);
                                                });
                                            }
                                        }
                                    } else {
                                        re_hello_sent = false;
                                        let hello = json!({
                                            "topic": topic,
                                            "event": "broadcast",
                                            "payload": {
                                                "type": "broadcast",
                                                "event": "guest_hello",
                                                "payload": {
                                                    "participantId": manager.participant_id,
                                                    "displayName": name_for_task,
                                                }
                                            },
                                            "ref": manager.next_ref(),
                                        });
                                        let _ = tx_for_task.send(hello.to_string());

                                        if let Some(d) = discovery_task.take() {
                                            d.abort();
                                        }
                                        let d_mgr = Arc::clone(&manager);
                                        let d_leave = Arc::clone(&leaving_for_task);
                                        let d_room = room_for_task.clone();
                                        discovery_task = Some(tokio::spawn(async move {
                                            tokio::time::sleep(DISCOVERY_TIMEOUT).await;
                                            if d_leave.load(Ordering::SeqCst) {
                                                return;
                                            }
                                            let st = d_mgr.get_state();
                                            if st.room_code == d_room && !st.is_connected {
                                                d_mgr.update_ui(|s| {
                                                    s.is_connecting = false;
                                                    s.is_connected = false;
                                                    s.is_reconnecting = false;
                                                    s.error = Some(encode_i18n_msg("rust.party.noHostFound", &[]));
                                                });
                                            }
                                        }));
                                    }
                                }
                                "broadcast" if frame_topic == topic => {
                                    let b_event = payload.get("event").and_then(Value::as_str).unwrap_or("");
                                    let inner = payload.get("payload").cloned().unwrap_or(Value::Object(Default::default()));
                                    if is_host {
                                        let Some(eng) = &engine_for_task else { continue };
                                        match b_event {
                                            "guest_hello" => {
                                                let pid = inner.get("participantId").and_then(Value::as_str).unwrap_or("");
                                                let dname = inner.get("displayName").and_then(Value::as_str).unwrap_or("Guest");
                                                if !pid.trim().is_empty() {
                                                    let wire = eng.lock().ok().map(|mut e| e.register_guest(pid, dname));
                                                    if let Some(w) = wire {
                                                        manager.broadcast_state(&tx_for_task, &room_for_task, &w);
                                                        manager.update_ui(|s| s.apply_wire(&w, true));
                                                    }
                                                }
                                            }
                                            "guest_bye" => {
                                                let pid = inner.get("participantId").and_then(Value::as_str).unwrap_or("");
                                                if !pid.trim().is_empty() {
                                                    let wire = eng.lock().ok().and_then(|mut e| e.remove_participant(pid));
                                                    if let Some(w) = wire {
                                                        manager.broadcast_state(&tx_for_task, &room_for_task, &w);
                                                        manager.update_ui(|s| s.apply_wire(&w, true));
                                                    }
                                                }
                                            }
                                            "party_ping" => {
                                                let from_id = inner.get("fromId").and_then(Value::as_str).unwrap_or("");
                                                let t1 = inner.get("clientSendMs").and_then(Value::as_i64);
                                                if let Some(client_send) = t1 {
                                                    if !from_id.is_empty() && from_id != manager.participant_id {
                                                        if let Ok(guard) = eng.lock() {
                                                            let pong = guard.handle_ping(from_id, client_send);
                                                            let frame = json!({
                                                                "topic": topic,
                                                                "event": "broadcast",
                                                                "payload": {
                                                                    "type": "broadcast",
                                                                    "event": "party_pong",
                                                                    "payload": pong,
                                                                },
                                                                "ref": manager.next_ref(),
                                                            });
                                                            let _ = tx_for_task.send(frame.to_string());
                                                        }
                                                    }
                                                }
                                            }
                                            "cmd" => {
                                                let from_id = inner.get("fromId").and_then(Value::as_str).unwrap_or("");
                                                let action = inner.get("action").and_then(Value::as_str).unwrap_or("");
                                                if !from_id.is_empty() && !action.is_empty() && from_id != manager.participant_id {
                                                    let wire = eng.lock().ok().and_then(|mut e| e.handle_command(from_id, action, &inner));
                                                    if let Some(w) = wire {
                                                        manager.broadcast_state(&tx_for_task, &room_for_task, &w);
                                                        manager.update_ui(|s| s.apply_wire(&w, true));
                                                    }
                                                }
                                            }
                                            _ => {}
                                        }
                                    } else {
                                        match b_event {
                                            "state" => {
                                                let Ok(mut wire) = serde_json::from_value::<PartyWireState>(inner.clone()) else {
                                                    continue;
                                                };
                                                // Strict zero-trust boolean check
                                                wire.allow_guest_controls = inner
                                                    .get("allowGuestControls")
                                                    .and_then(Value::as_bool)
                                                    == Some(true);

                                                if known_host_id.is_none() && !wire.host_id.is_empty() {
                                                    known_host_id = Some(wire.host_id.clone());
                                                } else if let Some(pinned) = &known_host_id {
                                                    if !wire.host_id.is_empty() && wire.host_id != *pinned {
                                                        continue;
                                                    }
                                                }
                                                if !wire.room_code.is_empty() && wire.room_code != room_for_task {
                                                    continue;
                                                }
                                                if wire.revision < last_accepted_revision {
                                                    continue;
                                                }
                                                last_accepted_revision = wire.revision;

                                                if let Some(d) = discovery_task.take() {
                                                    d.abort();
                                                }
                                                if let Some(g) = host_grace_task.take() {
                                                    g.abort();
                                                }
                                                if ntp_task.is_none() {
                                                    let n_tx = tx_for_task.clone();
                                                    let n_topic = topic.clone();
                                                    let n_mgr = Arc::clone(&manager);
                                                    let n_leave = Arc::clone(&leaving_for_task);
                                                    ntp_task = Some(tokio::spawn(async move {
                                                        let mut count = 0usize;
                                                        while !n_leave.load(Ordering::SeqCst) {
                                                            let ping = json!({
                                                                "topic": n_topic,
                                                                "event": "broadcast",
                                                                "payload": {
                                                                    "type": "broadcast",
                                                                    "event": "party_ping",
                                                                    "payload": {
                                                                        "fromId": n_mgr.participant_id,
                                                                        "clientSendMs": now_ms(),
                                                                    }
                                                                },
                                                                "ref": n_mgr.next_ref(),
                                                            });
                                                            if n_tx.send(ping.to_string()).is_err() {
                                                                break;
                                                            }
                                                            count += 1;
                                                            let wait = if count < NTP_BURST_COUNT {
                                                                NTP_BURST_INTERVAL
                                                            } else {
                                                                NTP_STEADY_INTERVAL
                                                            };
                                                            tokio::time::sleep(wait).await;
                                                        }
                                                    }));
                                                }

                                                if !wire.participants.iter().any(|p| p.id == manager.participant_id) && !re_hello_sent {
                                                    re_hello_sent = true;
                                                    let hello = json!({
                                                        "topic": topic,
                                                        "event": "broadcast",
                                                        "payload": {
                                                            "type": "broadcast",
                                                            "event": "guest_hello",
                                                            "payload": {
                                                                "participantId": manager.participant_id,
                                                                "displayName": name_for_task,
                                                            }
                                                        },
                                                        "ref": manager.next_ref(),
                                                    });
                                                    let _ = tx_for_task.send(hello.to_string());
                                                }

                                                manager.update_ui(|s| {
                                                    s.is_connecting = false;
                                                    s.is_connected = true;
                                                    s.is_reconnecting = false;
                                                    s.error = None;
                                                    s.apply_wire(&wire, false);
                                                });
                                            }
                                            "party_pong" => {
                                                let to_id = inner.get("toId").and_then(Value::as_str).unwrap_or("");
                                                if to_id != manager.participant_id {
                                                    continue;
                                                }
                                                let host_id = inner.get("hostId").and_then(Value::as_str).unwrap_or("");
                                                if let Some(pinned) = &known_host_id {
                                                    if !host_id.is_empty() && host_id != *pinned {
                                                        continue;
                                                    }
                                                }
                                                let (Some(t1), Some(t2), Some(t3)) = (
                                                    inner.get("clientSendMs").and_then(Value::as_i64),
                                                    inner.get("serverRecvAtMs").and_then(Value::as_i64),
                                                    inner.get("serverSentAtMs").and_then(Value::as_i64),
                                                ) else {
                                                    continue;
                                                };
                                                let t4 = now_ms();
                                                let (offset, rtt, synced) = if let Ok(mut n) = ntp.lock() {
                                                    n.on_pong(t1, t2, t3, t4);
                                                    (n.estimated_offset_ms, n.last_rtt_ms, n.is_synchronized)
                                                } else {
                                                    continue;
                                                };
                                                manager.update_ui(|s| {
                                                    s.ntp_offset_ms = offset;
                                                    s.ntp_rtt_ms = rtt;
                                                    s.is_clock_synced = synced;
                                                });
                                            }
                                            "party_terminated" => {
                                                let host_id = inner.get("hostId").and_then(Value::as_str).unwrap_or("");
                                                if let Some(pinned) = &known_host_id {
                                                    if !host_id.is_empty() && host_id != *pinned {
                                                        continue;
                                                    }
                                                }
                                                let raw_reason = inner
                                                    .get("reason")
                                                    .and_then(Value::as_str)
                                                    .map(str::trim);
                                                let reason = match raw_reason {
                                                    None
                                                    | Some("")
                                                    | Some(WIRE_HOST_ENDED_REASON)
                                                    | Some(LEGACY_IT_HOST_ENDED_REASON) => {
                                                        encode_i18n_msg("rust.party.hostTerminated", &[])
                                                    }
                                                    Some(custom) => redact_party_secrets(custom),
                                                };
                                                leaving_for_task.store(true, Ordering::SeqCst);
                                                manager.update_ui(|s| {
                                                    *s = PartyUiState {
                                                        error: Some(reason),
                                                        ..PartyUiState::default()
                                                    };
                                                });
                                                fatal_exit = true;
                                                break;
                                            }
                                            _ => {}
                                        }
                                    }
                                }
                                "presence_diff" if frame_topic == topic => {
                                    let joins_obj = payload.get("joins").and_then(Value::as_object);
                                    let leaves_obj = payload.get("leaves").and_then(Value::as_object);
                                    let joined_ids: HashSet<String> = joins_obj
                                        .map(|m| m.keys().cloned().collect())
                                        .unwrap_or_default();
                                    let real_leaves: Vec<String> = leaves_obj
                                        .map(|m| m.keys().filter(|k| !joined_ids.contains(*k)).cloned().collect())
                                        .unwrap_or_default();
                                    if is_host {
                                        if let Some(eng) = &engine_for_task {
                                            let mut updated: Option<PartyWireState> = None;
                                            if let Ok(mut guard) = eng.lock() {
                                                for left_id in &real_leaves {
                                                    if let Some(cand) = guard.remove_participant(left_id) {
                                                        updated = Some(cand);
                                                    }
                                                }
                                            }
                                            if let Some(w) = updated {
                                                manager.broadcast_state(&tx_for_task, &room_for_task, &w);
                                                manager.update_ui(|s| s.apply_wire(&w, true));
                                            }
                                        }
                                    } else {
                                        let host_back = known_host_id
                                            .as_ref()
                                            .is_some_and(|h| joined_ids.contains(h));
                                        if host_back {
                                            if let Some(g) = host_grace_task.take() {
                                                g.abort();
                                            }
                                        } else {
                                            let host_left_flag = leaves_obj.is_some_and(|m| {
                                                real_leaves.iter().any(|k| {
                                                    m.get(k)
                                                        .and_then(|v| v.get("metas"))
                                                        .and_then(Value::as_array)
                                                        .is_some_and(|arr| {
                                                            arr.iter().any(|meta| {
                                                                meta.get("isHost").and_then(Value::as_bool) == Some(true)
                                                            })
                                                        })
                                                })
                                            });
                                            let pinned_left = known_host_id
                                                .as_ref()
                                                .is_some_and(|h| real_leaves.contains(h));
                                            if (host_left_flag || pinned_left) && host_grace_task.is_none() {
                                                let g_mgr = Arc::clone(&manager);
                                                let g_leave = Arc::clone(&leaving_for_task);
                                                host_grace_task = Some(tokio::spawn(async move {
                                                    tokio::time::sleep(HOST_DEPARTURE_GRACE).await;
                                                    if g_leave.load(Ordering::SeqCst) {
                                                        return;
                                                    }
                                                    g_leave.store(true, Ordering::SeqCst);
                                                    g_mgr.update_ui(|s| {
                                                        *s = PartyUiState {
                                                            error: Some(encode_i18n_msg("rust.party.hostLeft", &[])),
                                                            ..PartyUiState::default()
                                                        };
                                                    });
                                                }));
                                            }
                                        }
                                    }
                                }
                                "phx_close" | "phx_error" => {
                                    break;
                                }
                                _ => {}
                            }
                        }
                    }
                }

                if let Some(h) = heartbeat_task.take() {
                    h.abort();
                }
                if let Some(n) = ntp_task.take() {
                    n.abort();
                }
                if let Some(d) = discovery_task.take() {
                    d.abort();
                }
                if let Some(g) = host_grace_task.take() {
                    g.abort();
                }

                if fatal_exit || leaving_for_task.load(Ordering::SeqCst) {
                    return;
                }
                attempt += 1;
                if attempt > MAX_RECONNECT_ATTEMPTS {
                    manager.update_ui(|s| {
                        s.is_connecting = false;
                        s.is_connected = false;
                        s.is_reconnecting = false;
                        s.error = Some(encode_i18n_msg("rust.party.relayLost", &[]));
                    });
                    return;
                }
                let backoff_secs = [1u64, 2, 4, 8, 15][(attempt as usize - 1).min(4)];
                manager.update_ui(|s| {
                    s.is_reconnecting = had_connected;
                    s.is_connecting = !had_connected;
                });
                tokio::time::sleep(Duration::from_secs(backoff_secs)).await;
            }
        });

        if let Ok(mut guard) = self.session.lock() {
            *guard = Some(ActiveSession {
                room_code,
                is_host,
                tx,
                host_engine,
                leaving,
                task,
            });
        }
    }
}

impl Drop for PartyManager {
    fn drop(&mut self) {
        if let Ok(mut guard) = self.session.lock() {
            if let Some(sess) = guard.take() {
                sess.leaving.store(true, Ordering::SeqCst);
                sess.task.abort();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicI64;

    fn test_engine() -> (PartyHostEngine, Arc<AtomicI64>) {
        let clock = Arc::new(AtomicI64::new(100_000));
        let counter = Arc::new(AtomicU64::new(1));
        let c_clone = Arc::clone(&clock);
        let i_clone = Arc::clone(&counter);
        let engine = PartyHostEngine::with_hooks(
            "AB23CD".to_string(),
            "host_1".to_string(),
            "Host",
            Box::new(move || c_clone.load(Ordering::SeqCst)),
            Box::new(move || format!("item_{}", i_clone.fetch_add(1, Ordering::SeqCst))),
        );
        (engine, clock)
    }

    fn sample_track(id: &str, title: &str) -> Value {
        json!({
            "id": id,
            "title": title,
            "artist": "Artist",
            "album": "Album",
            "coverUrl": "https://cdn.example/cover.jpg",
            "durationSeconds": 180
        })
    }

    #[test]
    fn room_code_sanitizes_alphabet_and_length() {
        let code = generate_room_code();
        assert_eq!(code.len(), ROOM_CODE_LENGTH);
        assert!(code.bytes().all(|b| ROOM_CODE_ALPHABET.contains(&b)));
        assert_eq!(sanitize_room_code("ab01io23cd99"), "AB23CD");
        assert_eq!(sanitize_display_name("   "), "Guest");
    }

    #[test]
    fn zero_trust_permissions_and_strict_booleans() {
        let (mut eng, _) = test_engine();
        eng.register_guest("g1", "Luca");
        assert!(!eng.snapshot().allow_guest_controls);

        // Guest denied when allowGuestControls = false
        assert!(eng
            .handle_command(
                "g1",
                "add_track",
                &json!({ "track": sample_track("t1", "Song 1") })
            )
            .is_none());

        // Host rejects truthy non-boolean strings/ints for set_permissions
        let w = eng
            .handle_command(
                "host_1",
                "set_permissions",
                &json!({ "allowGuestControls": "true" }),
            )
            .expect("host command succeeds");
        assert!(!w.allow_guest_controls);
        let w = eng
            .handle_command(
                "host_1",
                "set_permissions",
                &json!({ "allowGuestControls": 1 }),
            )
            .expect("host command succeeds");
        assert!(!w.allow_guest_controls);

        // Real boolean true unlocks guest queue/playback controls
        let w = eng
            .handle_command(
                "host_1",
                "set_permissions",
                &json!({ "allowGuestControls": true }),
            )
            .expect("host command succeeds");
        assert!(w.allow_guest_controls);

        // Guest still CANNOT escalate/change permissions or call host_set_current
        assert!(eng
            .handle_command(
                "g1",
                "set_permissions",
                &json!({ "allowGuestControls": false })
            )
            .is_none());
        assert!(eng
            .handle_command(
                "g1",
                "host_set_current",
                &json!({ "track": sample_track("t9", "Hijack") })
            )
            .is_none());

        // Guest can add track now
        let w = eng
            .handle_command(
                "g1",
                "add_track",
                &json!({ "track": sample_track("t1", "Song 1") }),
            )
            .expect("guest add_track allowed");
        assert_eq!(w.queue.len(), 1);
        assert_eq!(w.current_queue_item_id.as_deref(), Some("item_1"));
        assert!(w.is_playing);
    }

    #[test]
    fn queue_mutations_move_remove_next_prev_and_batch_caps() {
        let (mut eng, clock) = test_engine();
        eng.handle_command(
            "host_1",
            "add_track",
            &json!({ "track": sample_track("t1", "A") }),
        );
        eng.handle_command(
            "host_1",
            "add_track",
            &json!({ "track": sample_track("t2", "B") }),
        );
        eng.handle_command(
            "host_1",
            "add_track",
            &json!({ "track": sample_track("t3", "C") }),
        );

        // Move item_3 before item_1
        let w = eng
            .handle_command(
                "host_1",
                "move_track",
                &json!({ "queueItemId": "item_3", "targetQueueItemId": "item_1", "placeAfter": false }),
            )
            .unwrap();
        let ids: Vec<&str> = w.queue.iter().map(|i| i.queue_item_id.as_str()).collect();
        assert_eq!(ids, vec!["item_3", "item_1", "item_2"]);

        // Move by toIndex
        let w = eng
            .handle_command(
                "host_1",
                "move_track",
                &json!({ "queueItemId": "item_3", "toIndex": 2 }),
            )
            .unwrap();
        let ids: Vec<&str> = w.queue.iter().map(|i| i.queue_item_id.as_str()).collect();
        assert_eq!(ids, vec!["item_1", "item_2", "item_3"]);

        // Next/Previous wraparound
        let w = eng
            .handle_command("host_1", "previous", &json!({}))
            .unwrap();
        assert_eq!(w.current_queue_item_id.as_deref(), Some("item_3"));
        let w = eng.handle_command("host_1", "next", &json!({})).unwrap();
        assert_eq!(w.current_queue_item_id.as_deref(), Some("item_1"));

        // Play/pause advances position when pausing without explicit positionMs
        clock.store(105_000, Ordering::SeqCst);
        let w = eng
            .handle_command("host_1", "play_pause", &json!({}))
            .unwrap();
        assert!(!w.is_playing);
        assert_eq!(w.position_ms, 5_000);

        // Remove current selects replacement
        let w = eng
            .handle_command(
                "host_1",
                "remove_track",
                &json!({ "queueItemId": "item_1" }),
            )
            .unwrap();
        assert_eq!(w.current_queue_item_id.as_deref(), Some("item_2"));

        // Import batch capped at MAX_IMPORT_BATCH (50)
        let batch: Vec<Value> = (0..75)
            .map(|i| sample_track(&format!("b{i}"), &format!("Track {i}")))
            .collect();
        let w = eng
            .handle_command("host_1", "import_playlist", &json!({ "tracks": batch }))
            .unwrap();
        assert_eq!(w.queue.len(), 2 + MAX_IMPORT_BATCH);

        // Stop resets playback
        let w = eng.handle_command("host_1", "stop", &json!({})).unwrap();
        assert!(!w.is_playing);
        assert_eq!(w.position_ms, 0);
    }

    #[test]
    fn ntp_synchronizer_bootstrap_iqr_and_handoff_reset() {
        let mut ntp = PartyNtpSynchronizer::default();
        // Reject invalid RTT
        ntp.on_pong(1000, 1000, 1000, 1000);
        assert!(!ntp.is_synchronized);
        ntp.on_pong(1000, 1000, 1000, 6000);
        assert!(!ntp.is_synchronized);

        // Bootstrap min RTT (< 5 samples): host is 500ms behind client -> offset = +500
        ntp.on_pong(1000, 520, 520, 1040); // rtt 40, offset 500
        ntp.on_pong(2000, 1550, 1550, 2120); // rtt 120, offset 510
        assert!(ntp.is_synchronized);
        assert_eq!(ntp.estimated_offset_ms, 500);

        // Fill steady samples around rtt=40ms + 1 bufferbloat spike (rtt=400ms)
        for i in 0..4 {
            let base = 3000 + i * 1000;
            ntp.on_pong(base, base - 480, base - 480, base + 40);
        }
        ntp.on_pong(9000, 8600, 8600, 9400); // outlier rtt 400
        assert!((ntp.estimated_offset_ms - 500).abs() <= 5);

        // 3 consecutive huge spikes reset window (Wi-Fi <-> 5G handoff)
        ntp.on_pong(10000, 10100, 10100, 10800);
        ntp.on_pong(11000, 11100, 11100, 11800);
        ntp.on_pong(12000, 12100, 12100, 12800);
        assert!(ntp.samples.len() <= 2);
    }

    #[test]
    fn relay_config_enforces_https_redacts_secrets_and_gates_access_token() {
        let http_cfg = PartyRelayConfig {
            supabase_url: "http://example.supabase.co".to_string(),
            anon_key: "sb_publishable_secret123".to_string(),
        };
        assert!(http_cfg.build_websocket_url(false).is_err());

        let https_cfg = PartyRelayConfig {
            supabase_url: "https://demo.supabase.co".to_string(),
            anon_key: "sb_publishable_secret123".to_string(),
        };
        assert!(!https_cfg.should_send_access_token());
        let ws = https_cfg.build_websocket_url(false).unwrap();
        assert!(ws.starts_with("wss://demo.supabase.co/realtime/v1/websocket?"));
        assert!(ws.contains("vsn=1.0.0"));
        assert!(!https_cfg.redacted_endpoint(false).contains("secret123"));

        let jwt_cfg = PartyRelayConfig {
            supabase_url: "https://demo.supabase.co".to_string(),
            anon_key: "eyJhbGciOiJIUzI1NiJ9.dummy".to_string(),
        };
        assert!(jwt_cfg.should_send_access_token());

        let leaked = "wss://demo.supabase.co/ws?apikey=SUPERSECRET&access_token=TOK123";
        let redacted = redact_party_secrets(leaked);
        assert!(!redacted.contains("SUPERSECRET"));
        assert!(!redacted.contains("TOK123"));
        assert!(redacted.contains("[REDACTED]"));
    }

    #[test]
    fn parse_duration_seconds_handles_formats() {
        assert_eq!(parse_duration_seconds(Some(&json!(215.9))), 215);
        assert_eq!(parse_duration_seconds(Some(&json!("3:45"))), 225);
        assert_eq!(parse_duration_seconds(Some(&json!("1:02:03"))), 3723);
        assert_eq!(parse_duration_seconds(Some(&json!(-10))), 0);
        assert_eq!(parse_duration_seconds(Some(&json!("bad"))), 0);
    }
}
