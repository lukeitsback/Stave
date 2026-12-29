use std::collections::HashSet;
use std::path::{Component, Path};
use std::sync::atomic::{AtomicI64, AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection, OptionalExtension, Row};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use url::Url;

use crate::error::{StaveError, StaveResult};
use crate::models::{Album, Artist, Playlist, Track};

const RECENTLY_PLAYED_LIMIT: i64 = 200;
const DESKTOP_SETTINGS_KEY: &str = "desktop_settings";
const PLAYBACK_SESSION_KEY: &str = "playback_session";
const MAX_PLAYBACK_SESSION_QUEUE: usize = 100;
const SCHEMA_USER_VERSION: i64 = 4;
pub(crate) const ANDROID_PLAYLIST_EXTRAS_KEY: &str = "android_backup_playlist_extras_json";

const SCHEMA_SQL: &str = r#"
CREATE TABLE IF NOT EXISTS tracks (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    album TEXT NOT NULL DEFAULT '',
    cover_url TEXT NOT NULL DEFAULT '',
    duration_seconds INTEGER NOT NULL DEFAULT 0,
    album_id TEXT,
    artist_id TEXT,
    added_at INTEGER NOT NULL DEFAULT 0,
    is_local INTEGER NOT NULL DEFAULT 0,
    replaygain_db REAL,
    extra_json TEXT
);

CREATE TABLE IF NOT EXISTS liked_tracks (
    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
    liked_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS playlists (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    cover_url TEXT NOT NULL DEFAULT '',
    custom_cover_url TEXT,
    is_public INTEGER NOT NULL DEFAULT 1,
    featured_artists TEXT NOT NULL DEFAULT '',
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS playlist_tracks (
    playlist_id TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
    track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
    position INTEGER NOT NULL,
    added_at INTEGER NOT NULL,
    PRIMARY KEY (playlist_id, track_id)
);

CREATE INDEX IF NOT EXISTS idx_playlist_tracks_pos ON playlist_tracks(playlist_id, position);

CREATE TABLE IF NOT EXISTS recently_played (
    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
    played_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS local_folders (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    path TEXT NOT NULL UNIQUE,
    canonical_path TEXT NOT NULL UNIQUE,
    added_at INTEGER NOT NULL,
    last_scanned_at INTEGER
);

CREATE TABLE IF NOT EXISTS local_files_index (
    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
    folder_id INTEGER NOT NULL REFERENCES local_folders(id) ON DELETE CASCADE,
    canonical_path TEXT NOT NULL UNIQUE,
    modified_unix_ms INTEGER NOT NULL,
    file_size_bytes INTEGER NOT NULL,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    title_norm TEXT NOT NULL DEFAULT '',
    artist_norm TEXT NOT NULL DEFAULT '',
    cover_path TEXT,
    replaygain_db REAL,
    missing_since INTEGER
);

CREATE TABLE IF NOT EXISTS saved_albums (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    cover_url TEXT NOT NULL DEFAULT '',
    release_year TEXT NOT NULL DEFAULT '',
    record_type TEXT NOT NULL DEFAULT 'album',
    tracks_json TEXT NOT NULL DEFAULT '[]',
    extra_json TEXT,
    saved_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS kv_meta (
    key TEXT PRIMARY KEY,
    value_json TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS listening_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    track_id TEXT NOT NULL,
    artist TEXT NOT NULL,
    title TEXT NOT NULL,
    album TEXT NOT NULL DEFAULT '',
    cover_url TEXT NOT NULL DEFAULT '',
    duration_seconds INTEGER NOT NULL DEFAULT 0,
    listened_seconds INTEGER NOT NULL DEFAULT 0,
    event_type TEXT NOT NULL,
    played_at INTEGER NOT NULL,
    started_at INTEGER,
    artist_id TEXT,
    album_id TEXT,
    source TEXT,
    is_party INTEGER NOT NULL DEFAULT 0,
    playback_rate REAL NOT NULL DEFAULT 1.0
);

CREATE INDEX IF NOT EXISTS idx_listening_events_played_at ON listening_events(played_at);
CREATE INDEX IF NOT EXISTS idx_listening_events_track_id ON listening_events(track_id);
CREATE INDEX IF NOT EXISTS idx_listening_events_played_track ON listening_events(played_at, track_id);

CREATE TABLE IF NOT EXISTS downloaded_tracks (
    track_id TEXT PRIMARY KEY,
    file_path TEXT NOT NULL,
    content_type TEXT NOT NULL,
    bytes INTEGER NOT NULL DEFAULT 0,
    downloaded_at INTEGER NOT NULL,
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    album TEXT NOT NULL DEFAULT '',
    cover_url TEXT NOT NULL DEFAULT '',
    duration_seconds INTEGER NOT NULL DEFAULT 0,
    album_id TEXT,
    artist_id TEXT,
    is_local INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS followed_artists (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    image_url TEXT NOT NULL DEFAULT '',
    fan_count INTEGER NOT NULL DEFAULT 0,
    monthly_listeners TEXT NOT NULL DEFAULT '',
    followed_at INTEGER NOT NULL
);
"#;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum ListeningEventKind {
    Complete,
    Partial,
    Skip,
    Replay,
}

impl ListeningEventKind {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Complete => "complete",
            Self::Partial => "partial",
            Self::Skip => "skip",
            Self::Replay => "replay",
        }
    }

    fn affinity_delta(self) -> f64 {
        match self {
            Self::Complete => 1.0,
            Self::Replay => 1.5,
            Self::Partial => 0.3,
            Self::Skip => -0.5,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ListeningEventMeta {
    pub started_at: Option<i64>,
    pub source: Option<String>,
    pub is_party: bool,
    pub playback_rate: Option<f32>,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ListeningPeriodComparison {
    pub total_seconds: u64,
    pub total_plays: u64,
    pub unique_tracks: u64,
    pub unique_artists: u64,
    pub completion_rate_pct: f64,
    pub skip_rate_pct: f64,
    pub session_count: u64,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct HeatmapCell {
    pub day_of_week: u8,
    pub slot: u8,
    pub seconds: u64,
    pub play_count: u64,
    pub level: u8,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ArtistListeningStat {
    pub artist: String,
    pub artist_id: Option<String>,
    pub image_url: String,
    pub play_count: u64,
    pub total_seconds: u64,
    pub share_pct: f64,
    pub rank_delta: Option<i32>,
    pub is_new: bool,
    pub unique_tracks: u64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackListeningStat {
    pub track: Track,
    pub play_count: u64,
    pub total_seconds: u64,
    pub share_pct: f64,
    pub rank_delta: Option<i32>,
    pub is_new: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AlbumListeningStat {
    pub album: String,
    pub album_id: Option<String>,
    pub artist: String,
    pub artist_id: Option<String>,
    pub cover_url: String,
    pub play_count: u64,
    pub total_seconds: u64,
    pub share_pct: f64,
    pub rank_delta: Option<i32>,
    pub is_new: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MostRepeatedDayStat {
    pub track: Track,
    pub play_count: u64,
    pub day_key: String,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct DiscoveryStats {
    pub new_artists_count: u64,
    pub new_tracks_count: u64,
    pub replay_plays: u64,
    pub replay_share_pct: f64,
    pub most_repeated_in_day: Option<MostRepeatedDayStat>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DailyListeningBucket {
    pub day_key: String,
    pub iso_date: String,
    pub range_label: Option<String>,
    pub seconds: u64,
    pub play_count: u64,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ListeningStats {
    pub total_seconds: u64,
    pub total_plays: u64,
    pub unique_tracks: u64,
    pub unique_artists: u64,
    pub completed_plays: u64,
    pub skipped_plays: u64,
    pub completion_rate_pct: f64,
    pub skip_rate_pct: f64,
    pub session_count: u64,
    pub avg_session_seconds: u64,
    pub current_streak_days: u64,
    pub longest_streak_days: u64,
    pub active_days: u64,
    pub period_days: u32,
    pub has_any_historical_plays: bool,
    pub previous_period: Option<ListeningPeriodComparison>,
    pub activity_granularity: String,
    pub activity_avg_seconds: u64,
    pub heatmap: Vec<HeatmapCell>,
    pub peak_day_of_week: Option<u8>,
    pub peak_slot: Option<u8>,
    pub top_artists: Vec<ArtistListeningStat>,
    pub top_tracks: Vec<TrackListeningStat>,
    pub top_albums: Vec<AlbumListeningStat>,
    pub daily_minutes: Vec<DailyListeningBucket>,
    pub discovery: DiscoveryStats,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DailyMix {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub accent_label: String,
    pub tracks: Vec<Track>,
}

const RECENT_SEARCHES_KEY: &str = "recent_searches";
const MAX_RECENT_SEARCHES: usize = 15;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadedTrackEntry {
    pub track_id: String,
    pub file_path: String,
    pub content_type: String,
    pub bytes: u64,
    pub downloaded_at: i64,
    pub track: Track,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LocalFolder {
    pub id: i64,
    pub path: String,
    pub canonical_path: String,
    pub added_at: i64,
    pub last_scanned_at: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LocalFileRecord {
    pub track_id: String,
    pub folder_id: i64,
    pub canonical_path: String,
    pub modified_unix_ms: i64,
    pub file_size_bytes: u64,
    pub duration_ms: i64,
    pub title_norm: String,
    pub artist_norm: String,
    pub cover_path: Option<String>,
    pub replaygain_db: Option<f32>,
    pub missing_since: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LocalTrackEntry {
    pub track: Track,
    pub folder_id: i64,
    pub replaygain_db: Option<f32>,
    pub has_cover: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct DesktopSettings {
    pub theme: String,
    pub language: String,
    pub loudness_enabled: bool,
    pub eq_enabled: bool,
    pub eq_gains: [f32; 5],
    pub bass_boost_db: f32,
    pub volume: f32,
    pub audio_quality: String,
    pub shuffle_enabled: bool,
    pub repeat_mode: String,
    pub autoplay_enabled: bool,
    pub close_to_tray: bool,
    pub playback_rate: f32,
    pub discord_rpc_enabled: bool,
}

impl Default for DesktopSettings {
    fn default() -> Self {
        Self {
            theme: "system".to_string(),
            language: "system".to_string(),
            loudness_enabled: true,
            eq_enabled: false,
            eq_gains: [0.0; 5],
            bass_boost_db: 0.0,
            volume: 0.85,
            audio_quality: "auto".to_string(),
            shuffle_enabled: false,
            repeat_mode: "off".to_string(),
            autoplay_enabled: true,
            close_to_tray: true,
            playback_rate: 1.0,
            discord_rpc_enabled: false,
        }
    }
}

impl DesktopSettings {
    fn sanitized(&self) -> Self {
        let theme = match self.theme.trim().to_ascii_lowercase().as_str() {
            "light" => "light",
            "dark" => "dark",
            _ => "system",
        }
        .to_string();

        let language = match self.language.trim().to_ascii_lowercase().as_str() {
            "it" => "it",
            "en" => "en",
            _ => "system",
        }
        .to_string();

        let eq_gains = self.eq_gains.map(|g| {
            if g.is_finite() {
                normalize_zero(g.clamp(-12.0, 12.0))
            } else {
                0.0
            }
        });

        let bass_boost_db = if self.bass_boost_db.is_finite() {
            normalize_zero(self.bass_boost_db.clamp(0.0, 9.0))
        } else {
            0.0
        };

        let volume = if self.volume.is_finite() {
            normalize_zero(self.volume.clamp(0.0, 1.0))
        } else {
            0.85
        };

        let audio_quality = match self.audio_quality.trim().to_ascii_lowercase().as_str() {
            "high" => "high",
            "medium" => "medium",
            _ => "auto",
        }
        .to_string();

        let repeat_mode = match self.repeat_mode.trim().to_ascii_lowercase().as_str() {
            "all" => "all",
            "one" => "one",
            _ => "off",
        }
        .to_string();

        let playback_rate = if self.playback_rate.is_finite() {
            normalize_zero(self.playback_rate.clamp(0.5, 2.0))
        } else {
            1.0
        };

        Self {
            theme,
            language,
            loudness_enabled: self.loudness_enabled,
            eq_enabled: self.eq_enabled,
            eq_gains,
            bass_boost_db,
            volume,
            audio_quality,
            shuffle_enabled: self.shuffle_enabled,
            repeat_mode,
            autoplay_enabled: self.autoplay_enabled,
            close_to_tray: self.close_to_tray,
            playback_rate,
            discord_rpc_enabled: self.discord_rpc_enabled,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct PlaybackSession {
    pub queue: Vec<Track>,
    pub current_index: i32,
    pub position_seconds: f64,
}

impl Default for PlaybackSession {
    fn default() -> Self {
        Self {
            queue: Vec::new(),
            current_index: -1,
            position_seconds: 0.0,
        }
    }
}

impl PlaybackSession {
    pub fn sanitized(&self) -> Self {
        let selected_id: Option<String> = usize::try_from(self.current_index)
            .ok()
            .and_then(|idx| self.queue.get(idx))
            .map(|t| t.id.trim().to_string())
            .filter(|id| !id.is_empty());

        let mut seen = HashSet::new();
        let mut queue = Vec::with_capacity(self.queue.len().min(MAX_PLAYBACK_SESSION_QUEUE));
        for raw_track in &self.queue {
            if queue.len() >= MAX_PLAYBACK_SESSION_QUEUE {
                break;
            }
            let id = raw_track.id.trim();
            if id.is_empty() || !seen.insert(id.to_string()) {
                continue;
            }
            let mut track = raw_track.clone();
            track.id = id.to_string();
            track.stream_url = None;
            queue.push(track);
        }

        let current_index = selected_id
            .as_deref()
            .and_then(|target_id| queue.iter().position(|t| t.id == target_id))
            .and_then(|idx| i32::try_from(idx).ok())
            .unwrap_or(-1);

        let position_seconds = if current_index < 0
            || !self.position_seconds.is_finite()
            || self.position_seconds < 0.0
        {
            0.0
        } else {
            let max_dur = queue
                .get(current_index as usize)
                .map(|t| t.duration_seconds)
                .unwrap_or(0);
            let clamped = if max_dur > 0 {
                self.position_seconds.min(max_dur as f64)
            } else {
                self.position_seconds
            };
            if clamped == 0.0 {
                0.0
            } else {
                clamped
            }
        };

        Self {
            queue,
            current_index,
            position_seconds,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LibrarySnapshot {
    pub liked_tracks: Vec<Track>,
    pub liked_track_ids: Vec<String>,
    pub playlists: Vec<Playlist>,
    pub saved_albums: Vec<Album>,
    pub saved_album_ids: Vec<String>,
    pub followed_artists: Vec<Artist>,
    pub followed_artist_ids: Vec<String>,
    pub recently_played: Vec<Track>,
    pub local_folders: Vec<LocalFolder>,
    pub local_tracks: Vec<LocalTrackEntry>,
    pub settings: DesktopSettings,
}

pub struct LibraryStore {
    conn: Mutex<Connection>,
    last_ts_ms: AtomicI64,
}

fn normalize_zero(v: f32) -> f32 {
    if v == 0.0 {
        0.0
    } else {
        v
    }
}

fn db_err(err: rusqlite::Error) -> StaveError {
    StaveError::Database(err.to_string())
}

fn now_unix_ms() -> i64 {
    let millis = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis();
    i64::try_from(millis).unwrap_or(i64::MAX)
}

fn generate_playlist_id(title: &str) -> String {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_nanos();
    let mut hasher = Sha256::new();
    hasher.update(std::process::id().to_le_bytes());
    hasher.update(seq.to_le_bytes());
    hasher.update(nanos.to_le_bytes());
    hasher.update(title.as_bytes());
    let digest = hasher.finalize();
    let mut id = String::with_capacity(19);
    id.push_str("pl_");
    for byte in &digest[..8] {
        use std::fmt::Write;
        let _ = write!(&mut id, "{byte:02x}");
    }
    id
}

fn ensure_listening_events_v4_columns(conn: &Connection) -> StaveResult<()> {
    let mut existing: HashSet<String> = HashSet::new();
    {
        let mut stmt = conn
            .prepare("PRAGMA table_info(listening_events)")
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], |r| r.get::<_, String>(1))
            .map_err(db_err)?;
        for row in rows {
            existing.insert(row.map_err(db_err)?.to_ascii_lowercase());
        }
    }

    const V4_COLUMNS: &[(&str, &str)] = &[
        ("started_at", "INTEGER"),
        ("artist_id", "TEXT"),
        ("album_id", "TEXT"),
        ("source", "TEXT"),
        ("is_party", "INTEGER NOT NULL DEFAULT 0"),
        ("playback_rate", "REAL NOT NULL DEFAULT 1.0"),
    ];

    for (col_name, col_def) in V4_COLUMNS {
        if !existing.contains(*col_name) {
            conn.execute_batch(&format!(
                "ALTER TABLE listening_events ADD COLUMN {col_name} {col_def};"
            ))
            .map_err(db_err)?;
        }
    }

    conn.execute_batch(
        "CREATE INDEX IF NOT EXISTS idx_listening_events_played_track ON listening_events(played_at, track_id);
         UPDATE listening_events
         SET artist_id = COALESCE(
                 NULLIF(TRIM(artist_id), ''),
                 (SELECT NULLIF(TRIM(t.artist_id), '') FROM tracks t WHERE t.id = listening_events.track_id),
                 (SELECT NULLIF(TRIM(d.artist_id), '') FROM downloaded_tracks d WHERE d.track_id = listening_events.track_id)
             ),
             album_id = COALESCE(
                 NULLIF(TRIM(album_id), ''),
                 (SELECT NULLIF(TRIM(t.album_id), '') FROM tracks t WHERE t.id = listening_events.track_id),
                 (SELECT NULLIF(TRIM(d.album_id), '') FROM downloaded_tracks d WHERE d.track_id = listening_events.track_id)
             )
         WHERE artist_id IS NULL OR album_id IS NULL;",
    )
    .map_err(db_err)?;

    Ok(())
}

fn init_connection(conn: &Connection) -> StaveResult<()> {
    conn.execute_batch(
        "PRAGMA busy_timeout = 5000;
         PRAGMA journal_mode = WAL;
         PRAGMA synchronous = NORMAL;
         PRAGMA foreign_keys = ON;
         PRAGMA cache_size = -4000;",
    )
    .map_err(db_err)?;

    let current_version: i64 = conn
        .query_row("PRAGMA user_version", [], |r| r.get(0))
        .map_err(db_err)?;
    if !(0..=SCHEMA_USER_VERSION).contains(&current_version) {
        return Err(StaveError::Database(format!(
            "unsupported database schema version {current_version} (supported max: {SCHEMA_USER_VERSION})"
        )));
    }
    if current_version < SCHEMA_USER_VERSION {
        run_immediate_tx(conn, |tx| {
            let locked_version: i64 = tx
                .query_row("PRAGMA user_version", [], |r| r.get(0))
                .map_err(db_err)?;
            if !(0..=SCHEMA_USER_VERSION).contains(&locked_version) {
                return Err(StaveError::Database(format!(
                    "unsupported database schema version {locked_version} (supported max: {SCHEMA_USER_VERSION})"
                )));
            }
            if locked_version < SCHEMA_USER_VERSION {
                tx.execute_batch(SCHEMA_SQL).map_err(db_err)?;
                ensure_listening_events_v4_columns(tx)?;
                tx.execute_batch(&format!("PRAGMA user_version = {SCHEMA_USER_VERSION};"))
                    .map_err(db_err)?;
            }
            Ok(())
        })?;
    }
    Ok(())
}

struct RollbackGuard<'a> {
    conn: &'a Connection,
    active: bool,
}

impl Drop for RollbackGuard<'_> {
    fn drop(&mut self) {
        if self.active {
            let _ = self.conn.execute_batch("ROLLBACK");
        }
    }
}

fn run_immediate_tx<T, F>(conn: &Connection, f: F) -> StaveResult<T>
where
    F: FnOnce(&Connection) -> StaveResult<T>,
{
    conn.execute_batch("BEGIN IMMEDIATE").map_err(db_err)?;
    let mut guard = RollbackGuard { conn, active: true };
    let value = f(conn)?;
    conn.execute_batch("COMMIT").map_err(db_err)?;
    guard.active = false;
    Ok(value)
}

fn map_track_row(row: &Row<'_>) -> rusqlite::Result<Track> {
    let is_liked_i64: i64 = row.get("is_liked")?;
    Ok(Track {
        id: row.get("id")?,
        title: row.get("title")?,
        artist: row.get("artist")?,
        album: row.get("album")?,
        cover_url: row.get("cover_url")?,
        duration_seconds: row.get("duration_seconds")?,
        is_liked: is_liked_i64 != 0,
        stream_url: None,
        album_id: row.get("album_id")?,
        artist_id: row.get("artist_id")?,
        added_at: row.get("added_at")?,
    })
}

fn map_local_folder_row(row: &Row<'_>) -> rusqlite::Result<LocalFolder> {
    Ok(LocalFolder {
        id: row.get("id")?,
        path: row.get("path")?,
        canonical_path: row.get("canonical_path")?,
        added_at: row.get("added_at")?,
        last_scanned_at: row.get("last_scanned_at")?,
    })
}

fn map_local_file_record_row(row: &Row<'_>) -> rusqlite::Result<LocalFileRecord> {
    let size_i64: i64 = row.get("file_size_bytes")?;
    let replaygain: Option<f64> = row.get("replaygain_db")?;
    Ok(LocalFileRecord {
        track_id: row.get("track_id")?,
        folder_id: row.get("folder_id")?,
        canonical_path: row.get("canonical_path")?,
        modified_unix_ms: row.get("modified_unix_ms")?,
        file_size_bytes: u64::try_from(size_i64).unwrap_or(0),
        duration_ms: row.get("duration_ms")?,
        title_norm: row.get("title_norm")?,
        artist_norm: row.get("artist_norm")?,
        cover_path: row.get("cover_path")?,
        replaygain_db: replaygain.map(|v| v as f32),
        missing_since: row.get("missing_since")?,
    })
}

fn normalize_required_id<'a>(id: &'a str, label: &str) -> StaveResult<&'a str> {
    let trimmed = id.trim();
    if trimmed.is_empty() {
        return Err(StaveError::InvalidInput(format!("{label} cannot be empty")));
    }
    Ok(trimmed)
}

fn strip_verbatim_drive_prefix(raw: &str) -> &str {
    if let Some(rest) = raw.strip_prefix(r"\\?\") {
        let is_unc = rest
            .get(..4)
            .is_some_and(|prefix| prefix.eq_ignore_ascii_case(r"UNC\"));
        let bytes = rest.as_bytes();
        let is_drive = !is_unc
            && bytes.first().is_some_and(u8::is_ascii_alphabetic)
            && bytes.get(1) == Some(&b':')
            && matches!(bytes.get(2), Some(b'\\') | Some(b'/') | None);
        if is_drive {
            return rest;
        }
    }
    raw
}

fn normalize_folder_components(raw: &str) -> Vec<String> {
    let stripped = strip_verbatim_drive_prefix(raw.trim());
    Path::new(stripped)
        .components()
        .filter_map(|comp| match comp {
            Component::CurDir => None,
            other => {
                let s = other.as_os_str().to_string_lossy();
                #[cfg(windows)]
                {
                    Some(s.to_ascii_lowercase())
                }
                #[cfg(not(windows))]
                {
                    Some(s.into_owned())
                }
            }
        })
        .collect()
}

fn is_remote_or_virtual_uri(raw: &str) -> bool {
    let lower = raw.to_ascii_lowercase();
    lower.starts_with("http://")
        || lower.starts_with("https://")
        || lower.starts_with("zip://")
        || lower.starts_with("data:")
        || lower.starts_with("content://")
}

fn resolve_local_cover_uri(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || is_remote_or_virtual_uri(trimmed) {
        return None;
    }
    if trimmed
        .get(..7)
        .is_some_and(|prefix| prefix.eq_ignore_ascii_case("file://"))
    {
        let parsed = Url::parse(trimmed).ok()?;
        // Reject non-local file:// hosts (on Windows, Url::to_file_path maps them to UNC paths).
        if parsed.host_str().is_some_and(|host| !host.is_empty()) {
            return None;
        }
        let path = parsed.to_file_path().ok()?;
        return Some(path.to_string_lossy().into_owned());
    }
    Some(trimmed.to_string())
}

fn compact_playlist_positions(conn: &Connection, playlist_id: &str) -> StaveResult<()> {
    let mut stmt = conn
        .prepare(
            "SELECT track_id
             FROM playlist_tracks
             WHERE playlist_id = ?1
             ORDER BY position ASC, added_at ASC, track_id ASC",
        )
        .map_err(db_err)?;
    let track_ids: Vec<String> = stmt
        .query_map([playlist_id], |r| r.get(0))
        .map_err(db_err)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(db_err)?;
    drop(stmt);

    let mut update = conn
        .prepare(
            "UPDATE playlist_tracks
             SET position = ?1
             WHERE playlist_id = ?2 AND track_id = ?3",
        )
        .map_err(db_err)?;
    for (idx, tid) in track_ids.iter().enumerate() {
        let pos = i64::try_from(idx).unwrap_or(i64::MAX);
        update
            .execute(params![pos, playlist_id, tid])
            .map_err(db_err)?;
    }
    Ok(())
}

fn fetch_playlist_tracks(conn: &Connection, playlist_id: &str) -> StaveResult<Vec<Track>> {
    let mut stmt = conn
        .prepare(
            "SELECT t.id, t.title, t.artist, t.album, t.cover_url, t.duration_seconds,
                    t.album_id, t.artist_id, t.added_at,
                    CASE WHEN l.track_id IS NOT NULL THEN 1 ELSE 0 END AS is_liked
             FROM playlist_tracks pt
             INNER JOIN tracks t ON t.id = pt.track_id
             LEFT JOIN liked_tracks l ON l.track_id = t.id
             WHERE pt.playlist_id = ?1
             ORDER BY pt.position ASC, pt.added_at ASC, t.id ASC",
        )
        .map_err(db_err)?;
    let tracks = stmt
        .query_map([playlist_id], map_track_row)
        .map_err(db_err)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(db_err)?;
    Ok(tracks)
}

fn upsert_local_file_record_tx(conn: &Connection, record: &LocalFileRecord) -> StaveResult<()> {
    let size_i64 = i64::try_from(record.file_size_bytes).unwrap_or(i64::MAX);
    let rg_f64 = record.replaygain_db.map(f64::from);
    conn.execute(
        "INSERT INTO local_files_index (
            track_id, folder_id, canonical_path, modified_unix_ms, file_size_bytes,
            duration_ms, title_norm, artist_norm, cover_path, replaygain_db, missing_since
        ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)
        ON CONFLICT(track_id) DO UPDATE SET
            folder_id = excluded.folder_id,
            canonical_path = excluded.canonical_path,
            modified_unix_ms = excluded.modified_unix_ms,
            file_size_bytes = excluded.file_size_bytes,
            duration_ms = excluded.duration_ms,
            title_norm = excluded.title_norm,
            artist_norm = excluded.artist_norm,
            cover_path = excluded.cover_path,
            replaygain_db = excluded.replaygain_db,
            missing_since = excluded.missing_since",
        params![
            record.track_id.trim(),
            record.folder_id,
            record.canonical_path,
            record.modified_unix_ms,
            size_i64,
            record.duration_ms,
            record.title_norm,
            record.artist_norm,
            record.cover_path,
            rg_f64,
            record.missing_since,
        ],
    )
    .map_err(db_err)?;
    Ok(())
}

fn upsert_local_track_row_tx(
    conn: &Connection,
    track: &Track,
    replaygain_db: Option<f32>,
    fallback_added_at: i64,
) -> StaveResult<()> {
    let added_at = if track.added_at > 0 {
        track.added_at
    } else {
        fallback_added_at
    };
    let rg_f64 = replaygain_db.map(f64::from);
    conn.execute(
        "INSERT INTO tracks (
            id, title, artist, album, cover_url, duration_seconds,
            album_id, artist_id, added_at, is_local, replaygain_db, extra_json
        ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, 1, ?10, NULL)
        ON CONFLICT(id) DO UPDATE SET
            title = excluded.title,
            artist = excluded.artist,
            album = excluded.album,
            cover_url = excluded.cover_url,
            duration_seconds = excluded.duration_seconds,
            album_id = excluded.album_id,
            artist_id = excluded.artist_id,
            added_at = CASE WHEN tracks.added_at > 0 THEN tracks.added_at ELSE excluded.added_at END,
            is_local = 1,
            replaygain_db = excluded.replaygain_db",
        params![
            track.id.trim(),
            track.title,
            track.artist,
            track.album,
            track.cover_url,
            track.duration_seconds,
            track.album_id,
            track.artist_id,
            added_at,
            rg_f64,
        ],
    )
    .map_err(db_err)?;
    Ok(())
}

fn upsert_track_preserving_local_tx(
    conn: &Connection,
    track: &Track,
    fallback_added_at: i64,
) -> StaveResult<()> {
    let added_at = if track.added_at > 0 {
        track.added_at
    } else {
        fallback_added_at
    };
    conn.execute(
        "INSERT INTO tracks (
            id, title, artist, album, cover_url, duration_seconds,
            album_id, artist_id, added_at, is_local, replaygain_db, extra_json
        ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, 0, NULL, NULL)
        ON CONFLICT(id) DO UPDATE SET
            title = CASE WHEN tracks.is_local = 1 THEN tracks.title ELSE excluded.title END,
            artist = CASE WHEN tracks.is_local = 1 THEN tracks.artist ELSE excluded.artist END,
            album = CASE WHEN tracks.is_local = 1 THEN tracks.album ELSE excluded.album END,
            cover_url = CASE WHEN tracks.is_local = 1 THEN tracks.cover_url ELSE excluded.cover_url END,
            duration_seconds = CASE WHEN tracks.is_local = 1 THEN tracks.duration_seconds ELSE excluded.duration_seconds END,
            album_id = CASE WHEN tracks.is_local = 1 THEN tracks.album_id ELSE excluded.album_id END,
            artist_id = CASE WHEN tracks.is_local = 1 THEN tracks.artist_id ELSE excluded.artist_id END,
            added_at = CASE WHEN tracks.added_at > 0 THEN tracks.added_at ELSE excluded.added_at END",
        params![
            track.id.trim(),
            track.title,
            track.artist,
            track.album,
            track.cover_url,
            track.duration_seconds,
            track.album_id,
            track.artist_id,
            added_at,
        ],
    )
    .map_err(db_err)?;
    Ok(())
}

impl LibraryStore {
    pub fn open(path: impl AsRef<Path>) -> StaveResult<Self> {
        let path = path.as_ref();
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                std::fs::create_dir_all(parent).map_err(|e| StaveError::Io(e.to_string()))?;
            }
        }
        let conn = Connection::open(path).map_err(db_err)?;
        init_connection(&conn)?;
        let store = Self {
            conn: Mutex::new(conn),
            last_ts_ms: AtomicI64::new(0),
        };
        store.maintenance_checkpoint();
        Ok(store)
    }

    pub fn maintenance_checkpoint(&self) {
        let conn = self.lock_conn();
        let _ = conn.execute_batch("PRAGMA wal_checkpoint(PASSIVE); PRAGMA shrink_memory;");
    }

    pub fn open_in_memory() -> StaveResult<Self> {
        let conn = Connection::open_in_memory().map_err(db_err)?;
        init_connection(&conn)?;
        Ok(Self {
            conn: Mutex::new(conn),
            last_ts_ms: AtomicI64::new(0),
        })
    }

    fn lock_conn(&self) -> std::sync::MutexGuard<'_, Connection> {
        self.conn.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub(crate) fn next_timestamp_ms(&self) -> i64 {
        let now = now_unix_ms();
        loop {
            let prev = self.last_ts_ms.load(Ordering::Relaxed);
            let next = if now > prev {
                now
            } else {
                prev.saturating_add(1)
            };
            if self
                .last_ts_ms
                .compare_exchange_weak(prev, next, Ordering::Relaxed, Ordering::Relaxed)
                .is_ok()
            {
                return next;
            }
        }
    }

    #[allow(dead_code)] // Used by backup.rs transactional restore (Task 2).
    pub(crate) fn with_immediate_tx<T, F>(&self, f: F) -> StaveResult<T>
    where
        F: FnOnce(&Connection) -> StaveResult<T>,
    {
        let conn = self.lock_conn();
        run_immediate_tx(&conn, f)
    }

    pub fn snapshot(&self) -> StaveResult<LibrarySnapshot> {
        let conn = self.lock_conn();
        let liked_tracks = Self::get_liked_tracks_conn(&conn)?;
        let liked_track_ids = liked_tracks.iter().map(|t| t.id.clone()).collect();
        let playlists = Self::list_playlists_conn(&conn)?;
        let saved_albums = Self::get_saved_albums_conn(&conn)?;
        let saved_album_ids = saved_albums.iter().map(|a| a.id.clone()).collect();
        let followed_artists = Self::get_followed_artists_conn(&conn)?;
        let followed_artist_ids = followed_artists.iter().map(|a| a.id.clone()).collect();
        let recently_played = Self::get_recently_played_conn(&conn, RECENTLY_PLAYED_LIMIT)?;
        let local_folders = Self::list_local_folders_conn(&conn)?;
        let local_tracks = Self::list_local_tracks_conn(&conn)?;
        let settings = Self::get_desktop_settings_conn(&conn)?;
        Ok(LibrarySnapshot {
            liked_tracks,
            liked_track_ids,
            playlists,
            saved_albums,
            saved_album_ids,
            followed_artists,
            followed_artist_ids,
            recently_played,
            local_folders,
            local_tracks,
            settings,
        })
    }

    // --- Followed Artists ---

    pub fn get_followed_artists(&self) -> StaveResult<Vec<Artist>> {
        let conn = self.lock_conn();
        Self::get_followed_artists_conn(&conn)
    }

    fn get_followed_artists_conn(conn: &Connection) -> StaveResult<Vec<Artist>> {
        let mut stmt = conn
            .prepare(
                "SELECT id, name, image_url, fan_count, monthly_listeners
                 FROM followed_artists
                 ORDER BY followed_at DESC, id ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], |r| {
                Ok(Artist {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    image_url: r.get(2)?,
                    fan_count: r.get::<_, i32>(3)?.max(0),
                    monthly_listeners: r.get(4)?,
                })
            })
            .map_err(db_err)?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row.map_err(db_err)?);
        }
        Ok(out)
    }

    pub fn toggle_follow_artist(&self, artist: &Artist) -> StaveResult<bool> {
        let artist_id = normalize_required_id(&artist.id, "artist id")?;
        let name = artist.name.trim();
        if name.is_empty() {
            return Err(StaveError::InvalidInput(
                "artist name must not be empty".to_string(),
            ));
        }
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let exists: Option<i64> = tx
                .query_row(
                    "SELECT 1 FROM followed_artists WHERE id = ?1",
                    [artist_id],
                    |r| r.get(0),
                )
                .optional()
                .map_err(db_err)?;
            if exists.is_some() {
                tx.execute("DELETE FROM followed_artists WHERE id = ?1", [artist_id])
                    .map_err(db_err)?;
                return Ok(false);
            }
            tx.execute(
                "INSERT INTO followed_artists (id, name, image_url, fan_count, monthly_listeners, followed_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                params![
                    artist_id,
                    name,
                    artist.image_url.trim(),
                    artist.fan_count.max(0),
                    artist.monthly_listeners.trim(),
                    now,
                ],
            )
            .map_err(db_err)?;
            Ok(true)
        })
    }

    // --- Saved Albums ---

    pub fn get_saved_albums(&self) -> StaveResult<Vec<Album>> {
        let conn = self.lock_conn();
        Self::get_saved_albums_conn(&conn)
    }

    fn get_saved_albums_conn(conn: &Connection) -> StaveResult<Vec<Album>> {
        let mut stmt = conn
            .prepare(
                "SELECT id, title, artist, cover_url, release_year, record_type, tracks_json
                 FROM saved_albums
                 ORDER BY saved_at DESC, id ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], |r| {
                let tracks_json: String = r.get(6)?;
                let mut tracks: Vec<Track> = serde_json::from_str(&tracks_json).unwrap_or_default();
                for t in &mut tracks {
                    t.stream_url = None;
                }
                Ok(Album {
                    id: r.get(0)?,
                    title: r.get(1)?,
                    artist: r.get(2)?,
                    cover_url: r.get(3)?,
                    release_year: r.get(4)?,
                    record_type: r.get(5)?,
                    tracks,
                })
            })
            .map_err(db_err)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(db_err)?;
        Ok(rows)
    }

    pub fn toggle_saved_album(&self, album: &Album) -> StaveResult<bool> {
        let album_id = normalize_required_id(&album.id, "album id")?;
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let exists: bool = tx
                .query_row(
                    "SELECT 1 FROM saved_albums WHERE id = ?1",
                    [album_id],
                    |_| Ok(true),
                )
                .optional()
                .map_err(db_err)?
                .unwrap_or(false);
            if exists {
                tx.execute("DELETE FROM saved_albums WHERE id = ?1", [album_id])
                    .map_err(db_err)?;
                Ok(false)
            } else {
                let sanitized_tracks: Vec<Track> = album
                    .tracks
                    .iter()
                    .cloned()
                    .map(|mut t| {
                        t.stream_url = None;
                        t
                    })
                    .collect();
                let tracks_json = serde_json::to_string(&sanitized_tracks).map_err(|e| {
                    StaveError::InvalidInput(format!("failed to serialize album tracks: {e}"))
                })?;
                let record_type = if album.record_type.trim().is_empty() {
                    "album"
                } else {
                    album.record_type.trim()
                };
                tx.execute(
                    "INSERT INTO saved_albums (
                        id, title, artist, cover_url, release_year, record_type, tracks_json, extra_json, saved_at
                     ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, NULL, ?8)",
                    params![
                        album_id,
                        album.title.trim(),
                        album.artist.trim(),
                        album.cover_url.trim(),
                        album.release_year.trim(),
                        record_type,
                        tracks_json,
                        now,
                    ],
                )
                .map_err(db_err)?;
                Ok(true)
            }
        })
    }

    pub fn update_saved_album_if_present(&self, album: &Album) -> StaveResult<bool> {
        let id = album.id.trim();
        if id.is_empty() {
            return Ok(false);
        }
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let existing_tracks_json: Option<String> = tx
                .query_row(
                    "SELECT tracks_json FROM saved_albums WHERE id = ?1",
                    [id],
                    |r| r.get(0),
                )
                .optional()
                .map_err(db_err)?;
            let Some(prev_tracks_json) = existing_tracks_json else {
                return Ok(false);
            };
            let next_tracks_json = if album.tracks.is_empty() {
                prev_tracks_json
            } else {
                let sanitized_tracks: Vec<Track> = album
                    .tracks
                    .iter()
                    .cloned()
                    .map(|mut t| {
                        t.stream_url = None;
                        t
                    })
                    .collect();
                serde_json::to_string(&sanitized_tracks).map_err(|e| {
                    StaveError::InvalidInput(format!("failed to serialize album tracks: {e}"))
                })?
            };
            let record_type = if album.record_type.trim().is_empty() {
                "album"
            } else {
                album.record_type.trim()
            };
            tx.execute(
                "UPDATE saved_albums
                 SET title = CASE WHEN ?2 != '' THEN ?2 ELSE title END,
                     artist = CASE WHEN ?3 != '' THEN ?3 ELSE artist END,
                     cover_url = CASE WHEN ?4 != '' THEN ?4 ELSE cover_url END,
                     release_year = CASE WHEN ?5 != '' THEN ?5 ELSE release_year END,
                     record_type = ?6,
                     tracks_json = ?7
                 WHERE id = ?1",
                params![
                    id,
                    album.title.trim(),
                    album.artist.trim(),
                    album.cover_url.trim(),
                    album.release_year.trim(),
                    record_type,
                    next_tracks_json,
                ],
            )
            .map_err(db_err)?;
            Ok(true)
        })
    }

    // --- Likes ---

    pub fn toggle_like(&self, track: &Track) -> StaveResult<bool> {
        let track_id = normalize_required_id(&track.id, "track id")?;
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let exists: bool = tx
                .query_row(
                    "SELECT 1 FROM liked_tracks WHERE track_id = ?1",
                    [track_id],
                    |_| Ok(true),
                )
                .optional()
                .map_err(db_err)?
                .unwrap_or(false);
            if exists {
                tx.execute("DELETE FROM liked_tracks WHERE track_id = ?1", [track_id])
                    .map_err(db_err)?;
                Ok(false)
            } else {
                upsert_track_preserving_local_tx(tx, track, now)?;
                tx.execute(
                    "INSERT INTO liked_tracks (track_id, liked_at) VALUES (?1, ?2)
                     ON CONFLICT(track_id) DO UPDATE SET liked_at = excluded.liked_at",
                    params![track_id, now],
                )
                .map_err(db_err)?;
                Ok(true)
            }
        })
    }

    pub fn set_like(&self, track: &Track, liked: bool) -> StaveResult<()> {
        let track_id = normalize_required_id(&track.id, "track id")?;
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            if liked {
                upsert_track_preserving_local_tx(tx, track, now)?;
                tx.execute(
                    "INSERT INTO liked_tracks (track_id, liked_at) VALUES (?1, ?2)
                     ON CONFLICT(track_id) DO NOTHING",
                    params![track_id, now],
                )
                .map_err(db_err)?;
            } else {
                tx.execute("DELETE FROM liked_tracks WHERE track_id = ?1", [track_id])
                    .map_err(db_err)?;
            }
            Ok(())
        })
    }

    pub fn get_liked_tracks(&self) -> StaveResult<Vec<Track>> {
        let conn = self.lock_conn();
        Self::get_liked_tracks_conn(&conn)
    }

    pub(crate) fn get_liked_tracks_conn(conn: &Connection) -> StaveResult<Vec<Track>> {
        let mut stmt = conn
            .prepare(
                "SELECT t.id, t.title, t.artist, t.album, t.cover_url, t.duration_seconds,
                        t.album_id, t.artist_id, t.added_at, 1 AS is_liked
                 FROM liked_tracks l
                 INNER JOIN tracks t ON t.id = l.track_id
                 ORDER BY l.liked_at DESC, t.id ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], map_track_row)
            .map_err(db_err)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(db_err)?;
        Ok(rows)
    }

    pub fn get_liked_track_ids(&self) -> StaveResult<Vec<String>> {
        let conn = self.lock_conn();
        let mut stmt = conn
            .prepare("SELECT track_id FROM liked_tracks ORDER BY liked_at DESC, track_id ASC")
            .map_err(db_err)?;
        let ids = stmt
            .query_map([], |r| r.get(0))
            .map_err(db_err)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(db_err)?;
        Ok(ids)
    }

    // --- Playlists ---

    pub fn list_playlists(&self) -> StaveResult<Vec<Playlist>> {
        let conn = self.lock_conn();
        Self::list_playlists_conn(&conn)
    }

    pub(crate) fn list_playlists_conn(conn: &Connection) -> StaveResult<Vec<Playlist>> {
        let mut stmt = conn
            .prepare(
                "SELECT id, title, description, cover_url, custom_cover_url,
                        is_public, featured_artists, updated_at
                 FROM playlists
                 ORDER BY updated_at DESC, id ASC",
            )
            .map_err(db_err)?;
        let mut playlists: Vec<Playlist> = stmt
            .query_map([], |row| {
                let is_public_i64: i64 = row.get("is_public")?;
                Ok(Playlist {
                    id: row.get("id")?,
                    title: row.get("title")?,
                    description: row.get("description")?,
                    cover_url: row.get("cover_url")?,
                    track_count: 0,
                    tracks: Vec::new(),
                    custom_cover_url: row.get("custom_cover_url")?,
                    is_public: is_public_i64 != 0,
                    featured_artists: row.get("featured_artists")?,
                    updated_at: row.get("updated_at")?,
                })
            })
            .map_err(db_err)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(db_err)?;
        drop(stmt);

        for playlist in &mut playlists {
            let tracks = fetch_playlist_tracks(conn, &playlist.id)?;
            playlist.track_count = i32::try_from(tracks.len()).unwrap_or(i32::MAX);
            playlist.tracks = tracks;
        }
        Ok(playlists)
    }

    pub fn get_playlist(&self, playlist_id: &str) -> StaveResult<Option<Playlist>> {
        let playlist_id = playlist_id.trim();
        let conn = self.lock_conn();
        let mut playlist = conn
            .query_row(
                "SELECT id, title, description, cover_url, custom_cover_url,
                        is_public, featured_artists, updated_at
                 FROM playlists
                 WHERE id = ?1",
                [playlist_id],
                |row| {
                    let is_public_i64: i64 = row.get("is_public")?;
                    Ok(Playlist {
                        id: row.get("id")?,
                        title: row.get("title")?,
                        description: row.get("description")?,
                        cover_url: row.get("cover_url")?,
                        track_count: 0,
                        tracks: Vec::new(),
                        custom_cover_url: row.get("custom_cover_url")?,
                        is_public: is_public_i64 != 0,
                        featured_artists: row.get("featured_artists")?,
                        updated_at: row.get("updated_at")?,
                    })
                },
            )
            .optional()
            .map_err(db_err)?;
        if let Some(ref mut pl) = playlist {
            let tracks = fetch_playlist_tracks(&conn, &pl.id)?;
            pl.track_count = i32::try_from(tracks.len()).unwrap_or(i32::MAX);
            pl.tracks = tracks;
        }
        Ok(playlist)
    }

    pub fn create_playlist(&self, title: &str, description: &str) -> StaveResult<Playlist> {
        let trimmed_title = title.trim();
        if trimmed_title.is_empty() {
            return Err(StaveError::InvalidInput(
                "playlist title cannot be blank".to_string(),
            ));
        }
        let id = generate_playlist_id(trimmed_title);
        let desc = description.trim().to_string();
        let updated_at = self.next_timestamp_ms();
        let conn = self.lock_conn();
        conn.execute(
            "INSERT INTO playlists (
                id, title, description, cover_url, custom_cover_url,
                is_public, featured_artists, updated_at
            ) VALUES (?1, ?2, ?3, '', NULL, 1, '', ?4)",
            params![id, trimmed_title, desc, updated_at],
        )
        .map_err(db_err)?;
        Ok(Playlist {
            id,
            title: trimmed_title.to_string(),
            description: desc,
            cover_url: String::new(),
            track_count: 0,
            tracks: Vec::new(),
            custom_cover_url: None,
            is_public: true,
            featured_artists: String::new(),
            updated_at,
        })
    }

    pub fn rename_playlist(
        &self,
        playlist_id: &str,
        new_title: &str,
        new_description: Option<&str>,
    ) -> StaveResult<bool> {
        let playlist_id = playlist_id.trim();
        let trimmed_title = new_title.trim();
        if trimmed_title.is_empty() {
            return Err(StaveError::InvalidInput(
                "playlist title cannot be blank".to_string(),
            ));
        }
        let updated_at = self.next_timestamp_ms();
        let conn = self.lock_conn();
        let changed = if let Some(desc) = new_description {
            conn.execute(
                "UPDATE playlists
                 SET title = ?1, description = ?2, updated_at = ?3
                 WHERE id = ?4",
                params![trimmed_title, desc.trim(), updated_at, playlist_id],
            )
            .map_err(db_err)?
        } else {
            conn.execute(
                "UPDATE playlists
                 SET title = ?1, updated_at = ?2
                 WHERE id = ?3",
                params![trimmed_title, updated_at, playlist_id],
            )
            .map_err(db_err)?
        };
        Ok(changed > 0)
    }

    pub fn delete_playlist(&self, playlist_id: &str) -> StaveResult<bool> {
        let playlist_id = playlist_id.trim();
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let changed = tx
                .execute("DELETE FROM playlists WHERE id = ?1", [playlist_id])
                .map_err(db_err)?;
            if changed > 0 {
                if let Some(raw) = Self::get_kv_conn(tx, ANDROID_PLAYLIST_EXTRAS_KEY)? {
                    if let Ok(serde_json::Value::Object(mut map)) =
                        serde_json::from_str::<serde_json::Value>(&raw)
                    {
                        if map.remove(playlist_id).is_some() {
                            if map.is_empty() {
                                tx.execute(
                                    "DELETE FROM kv_meta WHERE key = ?1",
                                    [ANDROID_PLAYLIST_EXTRAS_KEY],
                                )
                                .map_err(db_err)?;
                            } else if let Ok(updated) = serde_json::to_string(&map) {
                                tx.execute(
                                    "INSERT INTO kv_meta (key, value_json, updated_at) VALUES (?1, ?2, ?3)
                                     ON CONFLICT(key) DO UPDATE SET
                                         value_json = excluded.value_json,
                                         updated_at = excluded.updated_at",
                                    params![ANDROID_PLAYLIST_EXTRAS_KEY, updated, now],
                                )
                                .map_err(db_err)?;
                            }
                        }
                    }
                }
            }
            Ok(changed > 0)
        })
    }

    pub(crate) fn create_playlist_with_tracks_atomic(
        &self,
        title: &str,
        description: &str,
        items: &[(Track, bool)],
    ) -> StaveResult<(Playlist, usize, usize)> {
        self.create_playlist_with_tracks_and_cover_atomic(title, description, "", items)
    }

    pub(crate) fn create_playlist_with_tracks_and_cover_atomic(
        &self,
        title: &str,
        description: &str,
        cover_url: &str,
        items: &[(Track, bool)],
    ) -> StaveResult<(Playlist, usize, usize)> {
        let trimmed_title = title.trim();
        if trimmed_title.is_empty() {
            return Err(StaveError::InvalidInput(
                "playlist title cannot be blank".to_string(),
            ));
        }
        let id = generate_playlist_id(trimmed_title);
        let desc = description.trim().to_string();
        let trimmed_cover = cover_url.trim().to_string();
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            tx.execute(
                "INSERT INTO playlists (
                    id, title, description, cover_url, custom_cover_url,
                    is_public, featured_artists, updated_at
                ) VALUES (?1, ?2, ?3, ?4, NULL, 1, '', ?5)",
                params![id, trimmed_title, desc, trimmed_cover, now],
            )
            .map_err(db_err)?;

            let mut seen_ids = HashSet::new();
            let mut next_pos: i64 = 0;
            let mut matched_catalog = 0usize;
            let mut fallback_imported = 0usize;

            for (track, is_matched) in items {
                let track_id = normalize_required_id(&track.id, "track id")?;
                upsert_track_preserving_local_tx(tx, track, now)?;
                if seen_ids.insert(track_id.to_string()) {
                    tx.execute(
                        "INSERT INTO playlist_tracks (playlist_id, track_id, position, added_at)
                         VALUES (?1, ?2, ?3, ?4)",
                        params![id, track_id, next_pos, now],
                    )
                    .map_err(db_err)?;
                    next_pos = next_pos.saturating_add(1);
                    if *is_matched {
                        matched_catalog += 1;
                    } else {
                        fallback_imported += 1;
                    }
                }
            }

            let tracks = fetch_playlist_tracks(tx, &id)?;
            let playlist = Playlist {
                id,
                title: trimmed_title.to_string(),
                description: desc,
                cover_url: trimmed_cover,
                track_count: i32::try_from(tracks.len()).unwrap_or(i32::MAX),
                tracks,
                custom_cover_url: None,
                is_public: true,
                featured_artists: String::new(),
                updated_at: now,
            };
            Ok((playlist, matched_catalog, fallback_imported))
        })
    }

    pub fn add_track_to_playlist(&self, playlist_id: &str, track: &Track) -> StaveResult<bool> {
        let playlist_id = playlist_id.trim();
        let track_id = normalize_required_id(&track.id, "track id")?;
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let playlist_exists: bool = tx
                .query_row(
                    "SELECT 1 FROM playlists WHERE id = ?1",
                    [playlist_id],
                    |_| Ok(true),
                )
                .optional()
                .map_err(db_err)?
                .unwrap_or(false);
            if !playlist_exists {
                return Err(StaveError::NotFound(format!(
                    "playlist not found: {playlist_id}"
                )));
            }

            upsert_track_preserving_local_tx(tx, track, now)?;

            let already_present: bool = tx
                .query_row(
                    "SELECT 1 FROM playlist_tracks WHERE playlist_id = ?1 AND track_id = ?2",
                    params![playlist_id, track_id],
                    |_| Ok(true),
                )
                .optional()
                .map_err(db_err)?
                .unwrap_or(false);
            if already_present {
                return Ok(false);
            }

            let next_pos: i64 = tx
                .query_row(
                    "SELECT COALESCE(MAX(position), -1) + 1
                     FROM playlist_tracks
                     WHERE playlist_id = ?1",
                    [playlist_id],
                    |r| r.get(0),
                )
                .map_err(db_err)?;

            tx.execute(
                "INSERT INTO playlist_tracks (playlist_id, track_id, position, added_at)
                 VALUES (?1, ?2, ?3, ?4)",
                params![playlist_id, track_id, next_pos, now],
            )
            .map_err(db_err)?;

            tx.execute(
                "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
                params![now, playlist_id],
            )
            .map_err(db_err)?;

            Ok(true)
        })
    }

    pub fn remove_track_from_playlist(
        &self,
        playlist_id: &str,
        track_id: &str,
    ) -> StaveResult<bool> {
        let playlist_id = playlist_id.trim();
        let track_id = track_id.trim();
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let changed = tx
                .execute(
                    "DELETE FROM playlist_tracks WHERE playlist_id = ?1 AND track_id = ?2",
                    params![playlist_id, track_id],
                )
                .map_err(db_err)?;
            if changed == 0 {
                return Ok(false);
            }
            compact_playlist_positions(tx, playlist_id)?;
            tx.execute(
                "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
                params![now, playlist_id],
            )
            .map_err(db_err)?;
            Ok(true)
        })
    }

    pub fn reorder_playlist_track(
        &self,
        playlist_id: &str,
        track_id: &str,
        to_index: usize,
    ) -> StaveResult<Vec<Track>> {
        let playlist_id = playlist_id.trim();
        let track_id = track_id.trim();
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let playlist_exists: bool = tx
                .query_row(
                    "SELECT 1 FROM playlists WHERE id = ?1",
                    [playlist_id],
                    |_| Ok(true),
                )
                .optional()
                .map_err(db_err)?
                .unwrap_or(false);
            if !playlist_exists {
                return Err(StaveError::NotFound(format!(
                    "playlist not found: {playlist_id}"
                )));
            }

            let mut stmt = tx
                .prepare(
                    "SELECT track_id
                     FROM playlist_tracks
                     WHERE playlist_id = ?1
                     ORDER BY position ASC, added_at ASC, track_id ASC",
                )
                .map_err(db_err)?;
            let mut ids: Vec<String> = stmt
                .query_map([playlist_id], |r| r.get(0))
                .map_err(db_err)?
                .collect::<Result<Vec<_>, _>>()
                .map_err(db_err)?;
            drop(stmt);

            let Some(from_index) = ids.iter().position(|id| id == track_id) else {
                return Err(StaveError::NotFound(format!(
                    "track {track_id} not in playlist {playlist_id}"
                )));
            };

            let moved = ids.remove(from_index);
            let target = to_index.min(ids.len());
            ids.insert(target, moved);

            let mut update = tx
                .prepare(
                    "UPDATE playlist_tracks
                     SET position = ?1
                     WHERE playlist_id = ?2 AND track_id = ?3",
                )
                .map_err(db_err)?;
            for (idx, tid) in ids.iter().enumerate() {
                let pos = i64::try_from(idx).unwrap_or(i64::MAX);
                update
                    .execute(params![pos, playlist_id, tid])
                    .map_err(db_err)?;
            }
            drop(update);

            tx.execute(
                "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
                params![now, playlist_id],
            )
            .map_err(db_err)?;

            fetch_playlist_tracks(tx, playlist_id)
        })
    }

    pub fn set_playlist_custom_cover(
        &self,
        playlist_id: &str,
        custom_cover_url: Option<&str>,
    ) -> StaveResult<bool> {
        let playlist_id = playlist_id.trim();
        let normalized = custom_cover_url
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let updated_at = self.next_timestamp_ms();
        let conn = self.lock_conn();
        let changed = conn
            .execute(
                "UPDATE playlists
                 SET custom_cover_url = ?1, updated_at = ?2
                 WHERE id = ?3",
                params![normalized, updated_at, playlist_id],
            )
            .map_err(db_err)?;
        Ok(changed > 0)
    }

    // --- History ---

    pub fn record_play(&self, track: &Track) -> StaveResult<()> {
        let track_id = normalize_required_id(&track.id, "track id")?;
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            upsert_track_preserving_local_tx(tx, track, now)?;
            tx.execute(
                "INSERT INTO recently_played (track_id, played_at) VALUES (?1, ?2)
                 ON CONFLICT(track_id) DO UPDATE SET played_at = excluded.played_at",
                params![track_id, now],
            )
            .map_err(db_err)?;
            tx.execute(
                "DELETE FROM recently_played
                 WHERE track_id NOT IN (
                     SELECT track_id
                     FROM recently_played
                     ORDER BY played_at DESC, track_id ASC
                     LIMIT ?1
                 )",
                [RECENTLY_PLAYED_LIMIT],
            )
            .map_err(db_err)?;
            Ok(())
        })
    }

    pub fn get_recently_played(&self, limit: usize) -> StaveResult<Vec<Track>> {
        let limit_i64 = i64::try_from(limit).unwrap_or(i64::MAX);
        let conn = self.lock_conn();
        Self::get_recently_played_conn(&conn, limit_i64)
    }

    pub(crate) fn get_recently_played_conn(
        conn: &Connection,
        limit: i64,
    ) -> StaveResult<Vec<Track>> {
        if limit <= 0 {
            return Ok(Vec::new());
        }
        let mut stmt = conn
            .prepare(
                "SELECT t.id, t.title, t.artist, t.album, t.cover_url, t.duration_seconds,
                        t.album_id, t.artist_id, t.added_at,
                        CASE WHEN l.track_id IS NOT NULL THEN 1 ELSE 0 END AS is_liked
                 FROM recently_played r
                 INNER JOIN tracks t ON t.id = r.track_id
                 LEFT JOIN liked_tracks l ON l.track_id = t.id
                 ORDER BY r.played_at DESC, t.id ASC
                 LIMIT ?1",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map([limit], map_track_row)
            .map_err(db_err)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(db_err)?;
        Ok(rows)
    }

    pub fn clear_recently_played(&self) -> StaveResult<()> {
        let conn = self.lock_conn();
        conn.execute("DELETE FROM recently_played", [])
            .map_err(db_err)?;
        Ok(())
    }

    // --- Local folders & resolver helpers ---

    pub fn list_local_folders(&self) -> StaveResult<Vec<LocalFolder>> {
        let conn = self.lock_conn();
        Self::list_local_folders_conn(&conn)
    }

    fn list_local_folders_conn(conn: &Connection) -> StaveResult<Vec<LocalFolder>> {
        let mut stmt = conn
            .prepare(
                "SELECT id, path, canonical_path, added_at, last_scanned_at
                 FROM local_folders
                 ORDER BY id ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], map_local_folder_row)
            .map_err(db_err)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(db_err)?;
        Ok(rows)
    }

    pub fn add_local_folder(&self, path: &str, canonical_path: &str) -> StaveResult<LocalFolder> {
        let trimmed_path = path.trim();
        let trimmed_canonical = canonical_path.trim();
        if trimmed_path.is_empty() || trimmed_canonical.is_empty() {
            return Err(StaveError::InvalidInput(
                "folder path cannot be empty".to_string(),
            ));
        }
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let new_comps = normalize_folder_components(trimmed_canonical);
            let existing_folders = Self::list_local_folders_conn(tx)?;
            for existing in existing_folders {
                let existing_comps = normalize_folder_components(&existing.canonical_path);
                if existing.canonical_path == trimmed_canonical
                    || existing.path == trimmed_path
                    || (!new_comps.is_empty() && new_comps == existing_comps)
                {
                    return Ok(existing);
                }
                if !existing_comps.is_empty()
                    && new_comps.len() > existing_comps.len()
                    && new_comps[..existing_comps.len()] == existing_comps[..]
                {
                    return Err(StaveError::InvalidInput(format!(
                        "folder '{trimmed_path}' is already covered by registered parent folder '{}'",
                        existing.path
                    )));
                }
                if !new_comps.is_empty()
                    && existing_comps.len() > new_comps.len()
                    && existing_comps[..new_comps.len()] == new_comps[..]
                {
                    return Err(StaveError::InvalidInput(format!(
                        "folder '{trimmed_path}' conflicts with registered subfolder '{}'",
                        existing.path
                    )));
                }
            }

            tx.execute(
                "INSERT INTO local_folders (path, canonical_path, added_at, last_scanned_at)
                 VALUES (?1, ?2, ?3, NULL)",
                params![trimmed_path, trimmed_canonical, now],
            )
            .map_err(db_err)?;
            let id = tx.last_insert_rowid();
            Ok(LocalFolder {
                id,
                path: trimmed_path.to_string(),
                canonical_path: trimmed_canonical.to_string(),
                added_at: now,
                last_scanned_at: None,
            })
        })
    }

    pub fn remove_local_folder(&self, folder_id: i64) -> StaveResult<Vec<String>> {
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let mut stmt = tx
                .prepare("SELECT track_id, cover_path FROM local_files_index WHERE folder_id = ?1")
                .map_err(db_err)?;
            let entries: Vec<(String, Option<String>)> = stmt
                .query_map([folder_id], |r| Ok((r.get(0)?, r.get(1)?)))
                .map_err(db_err)?
                .collect::<Result<Vec<_>, _>>()
                .map_err(db_err)?;
            drop(stmt);

            let mut covers = Vec::new();
            let mut track_ids = Vec::with_capacity(entries.len());
            for (tid, cov) in entries {
                track_ids.push(tid);
                if let Some(path) = cov {
                    if !path.trim().is_empty() {
                        covers.push(path);
                    }
                }
            }

            let mut affected_playlists = HashSet::new();
            {
                let mut pl_stmt = tx
                    .prepare("SELECT DISTINCT playlist_id FROM playlist_tracks WHERE track_id = ?1")
                    .map_err(db_err)?;
                for tid in &track_ids {
                    for pid in pl_stmt
                        .query_map([tid], |r| r.get::<_, String>(0))
                        .map_err(db_err)?
                    {
                        affected_playlists.insert(pid.map_err(db_err)?);
                    }
                }
            }

            tx.execute("DELETE FROM local_folders WHERE id = ?1", [folder_id])
                .map_err(db_err)?;

            let mut delete_track = tx
                .prepare("DELETE FROM tracks WHERE id = ?1 AND is_local = 1")
                .map_err(db_err)?;
            for tid in &track_ids {
                delete_track.execute([tid]).map_err(db_err)?;
            }
            drop(delete_track);

            for pid in affected_playlists {
                compact_playlist_positions(tx, &pid)?;
                tx.execute(
                    "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
                    params![now, pid],
                )
                .map_err(db_err)?;
            }

            Ok(covers)
        })
    }

    pub fn mark_folder_scanned(&self, folder_id: i64, scanned_at_ms: i64) -> StaveResult<()> {
        let conn = self.lock_conn();
        conn.execute(
            "UPDATE local_folders SET last_scanned_at = ?1 WHERE id = ?2",
            params![scanned_at_ms, folder_id],
        )
        .map_err(db_err)?;
        Ok(())
    }

    pub fn list_local_index_for_folder(&self, folder_id: i64) -> StaveResult<Vec<LocalFileRecord>> {
        let conn = self.lock_conn();
        let mut stmt = conn
            .prepare(
                "SELECT track_id, folder_id, canonical_path, modified_unix_ms, file_size_bytes,
                        duration_ms, title_norm, artist_norm, cover_path, replaygain_db, missing_since
                 FROM local_files_index
                 WHERE folder_id = ?1
                 ORDER BY canonical_path ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map([folder_id], map_local_file_record_row)
            .map_err(db_err)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(db_err)?;
        Ok(rows)
    }

    pub fn upsert_local_track(&self, track: &Track, record: &LocalFileRecord) -> StaveResult<()> {
        let track_id = normalize_required_id(&track.id, "track id")?;
        if track_id != record.track_id.trim() {
            return Err(StaveError::InvalidInput(
                "track.id must match record.track_id".to_string(),
            ));
        }
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            upsert_local_track_row_tx(tx, track, record.replaygain_db, now)?;
            upsert_local_file_record_tx(tx, record)?;
            Ok(())
        })
    }

    pub fn rematch_local_track(
        &self,
        old_track_id: &str,
        new_track: &Track,
        new_record: &LocalFileRecord,
    ) -> StaveResult<()> {
        let old_track_id = normalize_required_id(old_track_id, "old_track_id")?;
        let new_track_id = normalize_required_id(&new_track.id, "new_track.id")?;
        if new_track_id != new_record.track_id.trim() {
            return Err(StaveError::InvalidInput(
                "new_track.id must match new_record.track_id".to_string(),
            ));
        }
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let preserved_added_at = if old_track_id != new_track_id {
                tx.query_row(
                    "SELECT added_at FROM tracks WHERE id = ?1 AND is_local = 1",
                    [old_track_id],
                    |r| r.get::<_, i64>(0),
                )
                .optional()
                .map_err(db_err)?
                .filter(|&ts| ts > 0)
                .unwrap_or(now)
            } else {
                now
            };
            upsert_local_track_row_tx(tx, new_track, new_record.replaygain_db, preserved_added_at)?;

            let mut affected_playlists = HashSet::new();
            if old_track_id != new_track_id {
                tx.execute(
                    "INSERT INTO liked_tracks (track_id, liked_at)
                     SELECT ?2, liked_at FROM liked_tracks WHERE track_id = ?1
                     ON CONFLICT(track_id) DO UPDATE SET
                         liked_at = MAX(liked_tracks.liked_at, excluded.liked_at)",
                    params![old_track_id, new_track_id],
                )
                .map_err(db_err)?;

                let mut pl_stmt = tx
                    .prepare("SELECT playlist_id FROM playlist_tracks WHERE track_id = ?1")
                    .map_err(db_err)?;
                for pid in pl_stmt
                    .query_map([old_track_id], |r| r.get::<_, String>(0))
                    .map_err(db_err)?
                {
                    affected_playlists.insert(pid.map_err(db_err)?);
                }
                drop(pl_stmt);

                tx.execute(
                    "INSERT OR IGNORE INTO playlist_tracks (playlist_id, track_id, position, added_at)
                     SELECT playlist_id, ?2, position, added_at
                     FROM playlist_tracks
                     WHERE track_id = ?1",
                    params![old_track_id, new_track_id],
                )
                .map_err(db_err)?;

                tx.execute(
                    "INSERT INTO recently_played (track_id, played_at)
                     SELECT ?2, played_at FROM recently_played WHERE track_id = ?1
                     ON CONFLICT(track_id) DO UPDATE SET
                         played_at = MAX(recently_played.played_at, excluded.played_at)",
                    params![old_track_id, new_track_id],
                )
                .map_err(db_err)?;

                // Remove old index row BEFORE upserting new_record so UNIQUE canonical_path cannot collide.
                tx.execute(
                    "DELETE FROM local_files_index WHERE track_id = ?1",
                    [old_track_id],
                )
                .map_err(db_err)?;
                tx.execute(
                    "DELETE FROM tracks WHERE id = ?1 AND is_local = 1",
                    [old_track_id],
                )
                .map_err(db_err)?;
            }

            upsert_local_file_record_tx(tx, new_record)?;

            for pid in affected_playlists {
                compact_playlist_positions(tx, &pid)?;
                tx.execute(
                    "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
                    params![now, pid],
                )
                .map_err(db_err)?;
            }
            Ok(())
        })
    }

    pub fn remove_local_tracks_by_ids(&self, track_ids: &[String]) -> StaveResult<()> {
        if track_ids.is_empty() {
            return Ok(());
        }
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            let mut affected_playlists = HashSet::new();
            {
                let mut pl_stmt = tx
                    .prepare(
                        "SELECT DISTINCT pt.playlist_id
                         FROM playlist_tracks pt
                         INNER JOIN tracks t ON t.id = pt.track_id
                         WHERE pt.track_id = ?1 AND t.is_local = 1",
                    )
                    .map_err(db_err)?;
                for tid in track_ids {
                    let tid = tid.trim();
                    for pid in pl_stmt
                        .query_map([tid], |r| r.get::<_, String>(0))
                        .map_err(db_err)?
                    {
                        affected_playlists.insert(pid.map_err(db_err)?);
                    }
                }
            }

            let mut del_index = tx
                .prepare("DELETE FROM local_files_index WHERE track_id = ?1")
                .map_err(db_err)?;
            let mut del_track = tx
                .prepare("DELETE FROM tracks WHERE id = ?1 AND is_local = 1")
                .map_err(db_err)?;
            for tid in track_ids {
                let tid = tid.trim();
                del_index.execute([tid]).map_err(db_err)?;
                del_track.execute([tid]).map_err(db_err)?;
            }
            drop(del_index);
            drop(del_track);

            for pid in affected_playlists {
                compact_playlist_positions(tx, &pid)?;
                tx.execute(
                    "UPDATE playlists SET updated_at = ?1 WHERE id = ?2",
                    params![now, pid],
                )
                .map_err(db_err)?;
            }
            Ok(())
        })
    }

    pub fn list_local_tracks(&self) -> StaveResult<Vec<LocalTrackEntry>> {
        let conn = self.lock_conn();
        Self::list_local_tracks_conn(&conn)
    }

    fn list_local_tracks_conn(conn: &Connection) -> StaveResult<Vec<LocalTrackEntry>> {
        let mut stmt = conn
            .prepare(
                "SELECT t.id, t.title, t.artist, t.album, t.cover_url, t.duration_seconds,
                        t.album_id, t.artist_id, t.added_at,
                        CASE WHEN l.track_id IS NOT NULL THEN 1 ELSE 0 END AS is_liked,
                        i.folder_id, i.replaygain_db, i.cover_path
                 FROM local_files_index i
                 INNER JOIN tracks t ON t.id = i.track_id
                 LEFT JOIN liked_tracks l ON l.track_id = t.id
                 ORDER BY t.artist ASC, t.title ASC, t.id ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], |row| {
                let track = map_track_row(row)?;
                let folder_id: i64 = row.get("folder_id")?;
                let replaygain: Option<f64> = row.get("replaygain_db")?;
                let cover_path: Option<String> = row.get("cover_path")?;
                let has_cover = cover_path.is_some_and(|p| !p.trim().is_empty());
                Ok(LocalTrackEntry {
                    track,
                    folder_id,
                    replaygain_db: replaygain.map(|v| v as f32),
                    has_cover,
                })
            })
            .map_err(db_err)?
            .collect::<Result<Vec<_>, _>>()
            .map_err(db_err)?;
        Ok(rows)
    }

    pub fn resolve_local_file_path(&self, track_id: &str) -> StaveResult<Option<String>> {
        let track_id = track_id.trim();
        let conn = self.lock_conn();
        conn.query_row(
            "SELECT canonical_path FROM local_files_index WHERE track_id = ?1",
            [track_id],
            |r| r.get(0),
        )
        .optional()
        .map_err(db_err)
    }

    pub fn resolve_local_file_with_folder(
        &self,
        track_id: &str,
    ) -> StaveResult<Option<(String, String)>> {
        let track_id = track_id.trim();
        let conn = self.lock_conn();
        conn.query_row(
            "SELECT i.canonical_path, f.canonical_path
             FROM local_files_index i
             INNER JOIN local_folders f ON f.id = i.folder_id
             WHERE i.track_id = ?1",
            [track_id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .map_err(db_err)
    }

    pub fn resolve_local_replaygain(&self, track_id: &str) -> StaveResult<Option<f32>> {
        let track_id = track_id.trim();
        let conn = self.lock_conn();
        let value: Option<Option<f64>> = conn
            .query_row(
                "SELECT replaygain_db FROM local_files_index WHERE track_id = ?1",
                [track_id],
                |r| r.get(0),
            )
            .optional()
            .map_err(db_err)?;
        Ok(value.flatten().map(|v| v as f32))
    }

    pub fn list_local_cover_track_ids(&self) -> StaveResult<HashSet<String>> {
        let rows: Vec<(String, String)> = {
            let conn = self.lock_conn();
            let mut stmt = conn
                .prepare(
                    "SELECT track_id, cover_path
                     FROM local_files_index
                     WHERE cover_path IS NOT NULL AND TRIM(cover_path) != ''",
                )
                .map_err(db_err)?;
            let collected = stmt
                .query_map([], |r| Ok((r.get(0)?, r.get(1)?)))
                .map_err(db_err)?
                .collect::<Result<Vec<_>, _>>()
                .map_err(db_err)?;
            collected
        };
        let mut ids = HashSet::new();
        for (track_id, cover_path) in rows {
            if Path::new(&cover_path).is_file() {
                ids.insert(track_id);
            }
        }
        Ok(ids)
    }

    pub fn resolve_local_cover_path(&self, track_id: &str) -> StaveResult<Option<String>> {
        let track_id = track_id.trim();
        let conn = self.lock_conn();
        let value: Option<Option<String>> = conn
            .query_row(
                "SELECT cover_path FROM local_files_index WHERE track_id = ?1",
                [track_id],
                |r| r.get(0),
            )
            .optional()
            .map_err(db_err)?;
        Ok(value.flatten().filter(|s| !s.trim().is_empty()))
    }

    pub fn resolve_playlist_cover_path(&self, playlist_id: &str) -> StaveResult<Option<String>> {
        let playlist_id = playlist_id.trim();
        let conn = self.lock_conn();
        let value: Option<Option<String>> = conn
            .query_row(
                "SELECT custom_cover_url FROM playlists WHERE id = ?1",
                [playlist_id],
                |r| r.get(0),
            )
            .optional()
            .map_err(db_err)?;
        Ok(value
            .flatten()
            .and_then(|raw| resolve_local_cover_uri(&raw)))
    }

    // --- Settings & KV ---

    pub fn get_desktop_settings(&self) -> StaveResult<DesktopSettings> {
        let conn = self.lock_conn();
        Self::get_desktop_settings_conn(&conn)
    }

    pub(crate) fn get_desktop_settings_conn(conn: &Connection) -> StaveResult<DesktopSettings> {
        let raw = Self::get_kv_conn(conn, DESKTOP_SETTINGS_KEY)?;
        let Some(json) = raw else {
            return Ok(DesktopSettings::default());
        };
        let parsed: DesktopSettings =
            serde_json::from_str(&json).unwrap_or_else(|_| DesktopSettings::default());
        Ok(parsed.sanitized())
    }

    pub(crate) fn has_desktop_settings_conn(conn: &Connection) -> StaveResult<bool> {
        Ok(Self::get_kv_conn(conn, DESKTOP_SETTINGS_KEY)?.is_some())
    }

    pub(crate) fn save_desktop_settings_conn(
        conn: &Connection,
        settings: &DesktopSettings,
        now_ms: i64,
    ) -> StaveResult<()> {
        let sanitized = settings.sanitized();
        let json = serde_json::to_string(&sanitized)
            .map_err(|e| StaveError::InvalidInput(format!("failed to serialize settings: {e}")))?;
        conn.execute(
            "INSERT INTO kv_meta (key, value_json, updated_at) VALUES (?1, ?2, ?3)
             ON CONFLICT(key) DO UPDATE SET
                 value_json = excluded.value_json,
                 updated_at = excluded.updated_at",
            params![DESKTOP_SETTINGS_KEY, json, now_ms],
        )
        .map_err(db_err)?;
        Ok(())
    }

    pub fn save_desktop_settings(&self, settings: &DesktopSettings) -> StaveResult<()> {
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        Self::save_desktop_settings_conn(&conn, settings, now)
    }

    pub fn get_playback_session(&self) -> StaveResult<PlaybackSession> {
        let conn = self.lock_conn();
        let raw = Self::get_kv_conn(&conn, PLAYBACK_SESSION_KEY)?;
        let Some(json) = raw else {
            return Ok(PlaybackSession::default());
        };
        let parsed: PlaybackSession =
            serde_json::from_str(&json).unwrap_or_else(|_| PlaybackSession::default());
        Ok(parsed.sanitized())
    }

    pub fn save_playback_session(&self, session: &PlaybackSession) -> StaveResult<PlaybackSession> {
        let sanitized = session.sanitized();
        let json = serde_json::to_string(&sanitized).map_err(|e| {
            StaveError::InvalidInput(format!("failed to serialize playback session: {e}"))
        })?;
        self.set_kv(PLAYBACK_SESSION_KEY, &json)?;
        Ok(sanitized)
    }

    pub fn get_kv(&self, key: &str) -> StaveResult<Option<String>> {
        let key = key.trim();
        let conn = self.lock_conn();
        Self::get_kv_conn(&conn, key)
    }

    fn get_kv_conn(conn: &Connection, key: &str) -> StaveResult<Option<String>> {
        conn.query_row(
            "SELECT value_json FROM kv_meta WHERE key = ?1",
            [key],
            |r| r.get(0),
        )
        .optional()
        .map_err(db_err)
    }

    pub fn set_kv(&self, key: &str, value_json: &str) -> StaveResult<()> {
        let key = normalize_required_id(key, "kv key")?;
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        conn.execute(
            "INSERT INTO kv_meta (key, value_json, updated_at) VALUES (?1, ?2, ?3)
             ON CONFLICT(key) DO UPDATE SET
                 value_json = excluded.value_json,
                 updated_at = excluded.updated_at",
            params![key, value_json, now],
        )
        .map_err(db_err)?;
        Ok(())
    }

    // --- Transactional backup hooks ---

    pub fn upsert_track_preserving_local(&self, track: &Track) -> StaveResult<()> {
        let _ = normalize_required_id(&track.id, "track id")?;
        let now = self.next_timestamp_ms();
        let conn = self.lock_conn();
        upsert_track_preserving_local_tx(&conn, track, now)
    }

    pub fn clear_non_local_library_for_replace(&self) -> StaveResult<()> {
        let conn = self.lock_conn();
        run_immediate_tx(&conn, |tx| {
            tx.execute_batch(
                "DELETE FROM liked_tracks;
                 DELETE FROM playlist_tracks;
                 DELETE FROM playlists;
                 DELETE FROM saved_albums;
                 DELETE FROM followed_artists;
                 DELETE FROM recently_played;
                 DELETE FROM tracks WHERE is_local = 0;",
            )
            .map_err(db_err)?;
            Ok(())
        })
    }

    pub fn record_listening_event(
        &self,
        track: &Track,
        listened_seconds: i32,
        event_type: ListeningEventKind,
    ) -> StaveResult<()> {
        self.record_listening_event_with_meta(
            track,
            listened_seconds,
            event_type,
            &ListeningEventMeta::default(),
        )
    }

    pub fn record_listening_event_with_meta(
        &self,
        track: &Track,
        listened_seconds: i32,
        event_type: ListeningEventKind,
        meta: &ListeningEventMeta,
    ) -> StaveResult<()> {
        let track_id = track.id.trim();
        let title = track.title.trim();
        if track_id.is_empty() || title.is_empty() {
            return Ok(());
        }
        let artist = if track.artist.trim().is_empty() {
            "Artista sconosciuto"
        } else {
            track.artist.trim()
        };
        let safe_listened = listened_seconds.clamp(0, 24 * 60 * 60);
        let safe_duration = track.duration_seconds.clamp(0, 24 * 60 * 60);
        let now_ms = now_unix_ms();
        let artist_id = clean_opt_str(track.artist_id.as_deref());
        let album_id = clean_opt_str(track.album_id.as_deref());
        let started_at = meta
            .started_at
            .filter(|&ts| ts > 0 && ts <= now_ms.saturating_add(60_000));
        let source = sanitize_listening_source(track_id, meta.source.as_deref());
        let is_party = i64::from(meta.is_party);
        let playback_rate = meta
            .playback_rate
            .filter(|r| r.is_finite())
            .map(|r| (r as f64).clamp(0.5, 2.0))
            .unwrap_or(1.0);

        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        // Auto-promote to Replay if same track was completed/replayed within last 24h
        let effective_kind = if event_type == ListeningEventKind::Complete {
            let cutoff = now_ms - 86_400_000;
            let recent_complete: i64 = conn
                .query_row(
                    "SELECT COUNT(*) FROM listening_events
                     WHERE track_id = ?1 AND event_type IN ('complete', 'replay') AND played_at >= ?2",
                    params![track_id, cutoff],
                    |r| r.get(0),
                )
                .unwrap_or(0);
            if recent_complete > 0 {
                ListeningEventKind::Replay
            } else {
                event_type
            }
        } else {
            event_type
        };
        conn.execute(
            "INSERT INTO listening_events (
                track_id, artist, title, album, cover_url,
                duration_seconds, listened_seconds, event_type, played_at,
                started_at, artist_id, album_id, source, is_party, playback_rate
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15)",
            params![
                track_id,
                artist,
                title,
                track.album.trim(),
                track.cover_url.trim(),
                safe_duration,
                safe_listened,
                effective_kind.as_str(),
                now_ms,
                started_at,
                artist_id,
                album_id,
                source,
                is_party,
                playback_rate,
            ],
        )
        .map_err(db_err)?;
        Ok(())
    }

    pub fn get_listening_stats(&self, range_days: u32) -> StaveResult<ListeningStats> {
        self.get_listening_stats_with_tz(range_days, 0)
    }

    pub fn get_listening_stats_with_tz(
        &self,
        range_days: u32,
        tz_offset_minutes: i32,
    ) -> StaveResult<ListeningStats> {
        self.get_listening_stats_at(range_days, tz_offset_minutes, now_unix_ms())
    }

    fn get_listening_stats_at(
        &self,
        range_days: u32,
        tz_offset_minutes: i32,
        now_ms: i64,
    ) -> StaveResult<ListeningStats> {
        use std::collections::{BTreeMap, HashMap};

        #[derive(Clone)]
        struct RawEvent {
            track_id: String,
            artist: String,
            artist_key: String,
            title: String,
            album: String,
            cover_url: String,
            duration_seconds: u64,
            listened_seconds: u64,
            event_type: String,
            played_at: i64,
            started_at: Option<i64>,
            artist_id: Option<String>,
            album_id: Option<String>,
            local_day: i64,
            local_ts: i64,
            is_valid: bool,
            is_completed: bool,
            is_skip: bool,
        }

        #[derive(Default)]
        struct ArtistAgg {
            display_counts: HashMap<String, (u64, i64)>,
            artist_id: Option<String>,
            artist_id_ts: i64,
            best_cover: String,
            best_cover_sec: u64,
            play_count: u64,
            total_seconds: u64,
            tracks: HashSet<String>,
        }

        #[derive(Clone)]
        struct TrackAgg {
            track: Track,
            play_count: u64,
            total_seconds: u64,
            latest_ts: i64,
        }

        #[derive(Clone)]
        struct AlbumAgg {
            album: String,
            album_id: Option<String>,
            artist: String,
            artist_id: Option<String>,
            cover_url: String,
            play_count: u64,
            total_seconds: u64,
            latest_ts: i64,
        }

        fn pick_display_name(counts: &HashMap<String, (u64, i64)>, fallback: &str) -> String {
            counts
                .iter()
                .max_by(|a, b| a.1 .0.cmp(&b.1 .0).then_with(|| a.1 .1.cmp(&b.1 .1)))
                .map(|(name, _)| name.clone())
                .unwrap_or_else(|| fallback.to_string())
        }

        fn round_1dec(v: f64) -> f64 {
            (v * 10.0).round() / 10.0
        }

        struct WindowAggs {
            total_seconds: u64,
            total_plays: u64,
            completed_plays: u64,
            skipped_plays: u64,
            unique_tracks: u64,
            unique_artists: u64,
            session_count: u64,
            artists: HashMap<String, ArtistAgg>,
            tracks: HashMap<String, TrackAgg>,
            albums: HashMap<String, AlbumAgg>,
        }

        fn build_window_aggs(events: &[&RawEvent]) -> WindowAggs {
            let mut total_seconds: u64 = 0;
            let mut total_plays: u64 = 0;
            let mut completed_plays: u64 = 0;
            let mut skipped_plays: u64 = 0;
            let mut unique_tracks: HashSet<String> = HashSet::new();
            let mut unique_artists: HashSet<String> = HashSet::new();
            let mut artists: HashMap<String, ArtistAgg> = HashMap::new();
            let mut tracks: HashMap<String, TrackAgg> = HashMap::new();
            let mut albums: HashMap<String, AlbumAgg> = HashMap::new();

            let mut session_count: u64 = 0;
            let mut prev_end_ms: Option<i64> = None;

            for ev in events {
                if ev.is_skip {
                    skipped_plays = skipped_plays.saturating_add(1);
                    continue;
                }
                if !ev.is_valid {
                    continue;
                }

                total_seconds = total_seconds.saturating_add(ev.listened_seconds);
                total_plays = total_plays.saturating_add(1);
                if ev.is_completed {
                    completed_plays = completed_plays.saturating_add(1);
                }

                unique_tracks.insert(ev.track_id.clone());
                unique_artists.insert(ev.artist_key.clone());

                let eff_start = ev.started_at.unwrap_or_else(|| {
                    ev.played_at
                        .saturating_sub((ev.listened_seconds as i64) * 1000)
                });
                if let Some(last_end) = prev_end_ms {
                    if eff_start.saturating_sub(last_end) > 30 * 60 * 1000 {
                        session_count = session_count.saturating_add(1);
                    }
                    prev_end_ms = Some(last_end.max(ev.played_at));
                } else {
                    session_count = 1;
                    prev_end_ms = Some(ev.played_at);
                }

                let a_entry = artists.entry(ev.artist_key.clone()).or_default();
                let dc = a_entry
                    .display_counts
                    .entry(ev.artist.clone())
                    .or_insert((0, ev.played_at));
                dc.0 = dc.0.saturating_add(1);
                if ev.played_at > dc.1 {
                    dc.1 = ev.played_at;
                }
                if let Some(aid) = &ev.artist_id {
                    if a_entry.artist_id.is_none() || ev.played_at >= a_entry.artist_id_ts {
                        a_entry.artist_id = Some(aid.clone());
                        a_entry.artist_id_ts = ev.played_at;
                    }
                }
                if !ev.cover_url.is_empty()
                    && (a_entry.best_cover.is_empty()
                        || ev.listened_seconds >= a_entry.best_cover_sec)
                {
                    a_entry.best_cover = ev.cover_url.clone();
                    a_entry.best_cover_sec = ev.listened_seconds;
                }
                a_entry.play_count = a_entry.play_count.saturating_add(1);
                a_entry.total_seconds = a_entry.total_seconds.saturating_add(ev.listened_seconds);
                a_entry.tracks.insert(ev.track_id.clone());

                let t_entry = tracks
                    .entry(ev.track_id.clone())
                    .or_insert_with(|| TrackAgg {
                        track: Track {
                            id: ev.track_id.clone(),
                            title: ev.title.clone(),
                            artist: ev.artist.clone(),
                            album: ev.album.clone(),
                            cover_url: ev.cover_url.clone(),
                            duration_seconds: ev.duration_seconds.min(i32::MAX as u64) as i32,
                            is_liked: false,
                            stream_url: None,
                            album_id: ev.album_id.clone(),
                            artist_id: ev.artist_id.clone(),
                            added_at: ev.played_at,
                        },
                        play_count: 0,
                        total_seconds: 0,
                        latest_ts: ev.played_at,
                    });
                t_entry.play_count = t_entry.play_count.saturating_add(1);
                t_entry.total_seconds = t_entry.total_seconds.saturating_add(ev.listened_seconds);
                if ev.played_at >= t_entry.latest_ts {
                    t_entry.latest_ts = ev.played_at;
                    if !ev.title.is_empty() {
                        t_entry.track.title = ev.title.clone();
                    }
                    if !ev.artist.is_empty() {
                        t_entry.track.artist = ev.artist.clone();
                    }
                    if !ev.album.is_empty() {
                        t_entry.track.album = ev.album.clone();
                    }
                    if !ev.cover_url.is_empty() {
                        t_entry.track.cover_url = ev.cover_url.clone();
                    }
                    if ev.duration_seconds > 0 {
                        t_entry.track.duration_seconds =
                            ev.duration_seconds.min(i32::MAX as u64) as i32;
                    }
                    if ev.album_id.is_some() {
                        t_entry.track.album_id = ev.album_id.clone();
                    }
                    if ev.artist_id.is_some() {
                        t_entry.track.artist_id = ev.artist_id.clone();
                    }
                } else {
                    if t_entry.track.cover_url.is_empty() && !ev.cover_url.is_empty() {
                        t_entry.track.cover_url = ev.cover_url.clone();
                    }
                    if t_entry.track.album_id.is_none() && ev.album_id.is_some() {
                        t_entry.track.album_id = ev.album_id.clone();
                    }
                    if t_entry.track.artist_id.is_none() && ev.artist_id.is_some() {
                        t_entry.track.artist_id = ev.artist_id.clone();
                    }
                }

                let album_trimmed = ev.album.trim();
                if !album_trimmed.is_empty() {
                    let album_key = if let Some(aid) = &ev.album_id {
                        format!("id::{aid}")
                    } else {
                        format!("name::{}::{}", album_trimmed.to_lowercase(), ev.artist_key)
                    };
                    let al_entry = albums.entry(album_key).or_insert_with(|| AlbumAgg {
                        album: album_trimmed.to_string(),
                        album_id: ev.album_id.clone(),
                        artist: ev.artist.clone(),
                        artist_id: ev.artist_id.clone(),
                        cover_url: ev.cover_url.clone(),
                        play_count: 0,
                        total_seconds: 0,
                        latest_ts: ev.played_at,
                    });
                    al_entry.play_count = al_entry.play_count.saturating_add(1);
                    al_entry.total_seconds =
                        al_entry.total_seconds.saturating_add(ev.listened_seconds);
                    if ev.played_at >= al_entry.latest_ts {
                        al_entry.latest_ts = ev.played_at;
                        if al_entry.album_id.is_none() && ev.album_id.is_some() {
                            al_entry.album_id = ev.album_id.clone();
                        }
                        if al_entry.artist_id.is_none() && ev.artist_id.is_some() {
                            al_entry.artist_id = ev.artist_id.clone();
                        }
                        if !ev.cover_url.is_empty() {
                            al_entry.cover_url = ev.cover_url.clone();
                        }
                    } else if al_entry.cover_url.is_empty() && !ev.cover_url.is_empty() {
                        al_entry.cover_url = ev.cover_url.clone();
                    }
                }
            }

            WindowAggs {
                total_seconds,
                total_plays,
                completed_plays,
                skipped_plays,
                unique_tracks: unique_tracks.len() as u64,
                unique_artists: unique_artists.len() as u64,
                session_count,
                artists,
                tracks,
                albums,
            }
        }

        let tz_offset_ms = (tz_offset_minutes.clamp(-840, 840) as i64).saturating_mul(60_000);
        let today_day = now_ms.saturating_add(tz_offset_ms).div_euclid(86_400_000);
        let (current_start_day, prev_start_day, prev_end_day) = if range_days > 0 {
            let span = range_days as i64;
            let curr_start = today_day.saturating_sub(span.saturating_sub(1));
            let p_start = curr_start.saturating_sub(span);
            let p_end = curr_start.saturating_sub(1);
            (Some(curr_start), Some(p_start), Some(p_end))
        } else {
            (None, None, None)
        };

        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());

        // Single chronological scan of listening_events
        let mut all_events: Vec<RawEvent> = Vec::new();
        {
            let mut stmt = conn
                .prepare(
                    "SELECT track_id, artist, title, album, cover_url,
                            duration_seconds, listened_seconds, event_type, played_at,
                            started_at, artist_id, album_id
                     FROM listening_events
                     ORDER BY played_at ASC, id ASC",
                )
                .map_err(db_err)?;
            let rows = stmt
                .query_map([], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, String>(3)?,
                        r.get::<_, String>(4)?,
                        r.get::<_, i64>(5)?,
                        r.get::<_, i64>(6)?,
                        r.get::<_, String>(7)?,
                        r.get::<_, i64>(8)?,
                        r.get::<_, Option<i64>>(9)?,
                        r.get::<_, Option<String>>(10)?,
                        r.get::<_, Option<String>>(11)?,
                    ))
                })
                .map_err(db_err)?;
            for row in rows {
                let (
                    track_id,
                    artist_raw,
                    title,
                    album,
                    cover_url,
                    dur_raw,
                    listened_raw,
                    event_type,
                    played_at,
                    started_at,
                    artist_id,
                    album_id,
                ) = row.map_err(db_err)?;
                let artist = {
                    let trimmed = artist_raw.trim();
                    if trimmed.is_empty() {
                        "Artista sconosciuto".to_string()
                    } else {
                        trimmed.to_string()
                    }
                };
                let artist_key = artist.to_lowercase();
                let dur = dur_raw.max(0) as u64;
                let listened = listened_raw.max(0) as u64;
                let is_valid = is_valid_listening_event(listened, dur, &event_type);
                let is_completed =
                    is_valid && is_completed_listening_event(listened, dur, &event_type);
                let is_skip = listened >= 3 && !is_valid;
                let event_ts = started_at.filter(|&ts| ts > 0).unwrap_or(played_at);
                let local_ts = event_ts.saturating_add(tz_offset_ms);
                let local_day = played_at
                    .saturating_add(tz_offset_ms)
                    .div_euclid(86_400_000);
                all_events.push(RawEvent {
                    track_id,
                    artist,
                    artist_key,
                    title,
                    album,
                    cover_url,
                    duration_seconds: dur,
                    listened_seconds: listened,
                    event_type,
                    played_at,
                    started_at: started_at.filter(|&ts| ts > 0),
                    artist_id: clean_opt_str(artist_id.as_deref()),
                    album_id: clean_opt_str(album_id.as_deref()),
                    local_day,
                    local_ts,
                    is_valid,
                    is_completed,
                    is_skip,
                });
            }
        }

        // Enrichment lookup tables (optional metadata; never drop events if missing)
        let mut track_meta: HashMap<String, (Option<String>, Option<String>, String, String)> =
            HashMap::new();
        {
            if let Ok(mut stmt) =
                conn.prepare("SELECT id, album_id, artist_id, cover_url, album FROM tracks")
            {
                if let Ok(rows) = stmt.query_map([], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, Option<String>>(1)?,
                        r.get::<_, Option<String>>(2)?,
                        r.get::<_, String>(3)?,
                        r.get::<_, String>(4)?,
                    ))
                }) {
                    for row in rows.flatten() {
                        track_meta.insert(
                            row.0,
                            (
                                clean_opt_str(row.1.as_deref()),
                                clean_opt_str(row.2.as_deref()),
                                row.3,
                                row.4,
                            ),
                        );
                    }
                }
            }
            if let Ok(mut stmt) = conn.prepare(
                "SELECT track_id, album_id, artist_id, cover_url, album FROM downloaded_tracks",
            ) {
                if let Ok(rows) = stmt.query_map([], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, Option<String>>(1)?,
                        r.get::<_, Option<String>>(2)?,
                        r.get::<_, String>(3)?,
                        r.get::<_, String>(4)?,
                    ))
                }) {
                    for row in rows.flatten() {
                        track_meta
                            .entry(row.0)
                            .and_modify(|e| {
                                if e.0.is_none() {
                                    e.0 = clean_opt_str(row.1.as_deref());
                                }
                                if e.1.is_none() {
                                    e.1 = clean_opt_str(row.2.as_deref());
                                }
                                if e.2.is_empty() {
                                    e.2 = row.3.clone();
                                }
                                if e.3.is_empty() {
                                    e.3 = row.4.clone();
                                }
                            })
                            .or_insert_with(|| {
                                (
                                    clean_opt_str(row.1.as_deref()),
                                    clean_opt_str(row.2.as_deref()),
                                    row.3,
                                    row.4,
                                )
                            });
                    }
                }
            }
        }

        let mut liked_ids: HashSet<String> = HashSet::new();
        if let Ok(mut stmt) = conn.prepare("SELECT track_id FROM liked_tracks") {
            if let Ok(rows) = stmt.query_map([], |r| r.get::<_, String>(0)) {
                for id in rows.flatten() {
                    liked_ids.insert(id);
                }
            }
        }

        let mut followed_artist_meta: HashMap<String, (String, String)> = HashMap::new();
        if let Ok(mut stmt) = conn.prepare("SELECT id, name, image_url FROM followed_artists") {
            if let Ok(rows) = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                ))
            }) {
                for (id, name, img) in rows.flatten() {
                    let key = name.trim().to_lowercase();
                    if !key.is_empty() {
                        followed_artist_meta.insert(key, (id, img));
                    }
                }
            }
        }

        let mut saved_album_meta: HashMap<String, (String, String)> = HashMap::new();
        if let Ok(mut stmt) = conn.prepare("SELECT id, title, artist, cover_url FROM saved_albums")
        {
            if let Ok(rows) = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                ))
            }) {
                for (id, title, artist, cover) in rows.flatten() {
                    let key = format!(
                        "{}::{}",
                        title.trim().to_lowercase(),
                        artist.trim().to_lowercase()
                    );
                    saved_album_meta.insert(key, (id, cover));
                }
            }
        }
        drop(conn);

        // Enrich events with fallback IDs/covers before window bucketing
        for ev in &mut all_events {
            if let Some((alb_id, art_id, cov, alb)) = track_meta.get(&ev.track_id) {
                if ev.album_id.is_none() {
                    ev.album_id = alb_id.clone();
                }
                if ev.artist_id.is_none() {
                    ev.artist_id = art_id.clone();
                }
                if ev.cover_url.is_empty() && !cov.is_empty() {
                    ev.cover_url = cov.clone();
                }
                if ev.album.is_empty() && !alb.is_empty() {
                    ev.album = alb.clone();
                }
            }
            if ev.artist_id.is_none() {
                if let Some((fid, _)) = followed_artist_meta.get(&ev.artist_key) {
                    ev.artist_id = Some(fid.clone());
                }
            }
            if ev.album_id.is_none() && !ev.album.is_empty() {
                let key = format!("{}::{}", ev.album.trim().to_lowercase(), ev.artist_key);
                if let Some((sid, _)) = saved_album_meta.get(&key) {
                    ev.album_id = Some(sid.clone());
                }
            }
        }

        // First-ever valid play tracking across ALL history
        let mut first_track_day: HashMap<String, i64> = HashMap::new();
        let mut first_artist_day: HashMap<String, i64> = HashMap::new();
        let mut has_any_historical_plays = false;

        let mut current_events: Vec<&RawEvent> = Vec::new();
        let mut prev_events: Vec<&RawEvent> = Vec::new();
        let mut seen_tracks_before_current: HashSet<String> = HashSet::new();

        for ev in &all_events {
            if ev.is_valid {
                has_any_historical_plays = true;
                first_track_day
                    .entry(ev.track_id.clone())
                    .or_insert(ev.local_day);
                first_artist_day
                    .entry(ev.artist_key.clone())
                    .or_insert(ev.local_day);
            }
            let in_current = match current_start_day {
                Some(cs) => ev.local_day >= cs && ev.local_day <= today_day,
                None => true,
            };
            if in_current {
                current_events.push(ev);
            } else if ev.is_valid {
                if current_start_day.is_some_and(|cs| ev.local_day < cs) {
                    seen_tracks_before_current.insert(ev.track_id.clone());
                }
                if let (Some(ps), Some(pe)) = (prev_start_day, prev_end_day) {
                    if ev.local_day >= ps && ev.local_day <= pe {
                        prev_events.push(ev);
                    }
                }
            } else if let (Some(ps), Some(pe)) = (prev_start_day, prev_end_day) {
                if ev.local_day >= ps && ev.local_day <= pe {
                    prev_events.push(ev);
                }
            }
        }

        let WindowAggs {
            total_seconds,
            total_plays,
            completed_plays,
            skipped_plays,
            unique_tracks,
            unique_artists,
            session_count,
            artists: artist_map,
            tracks: track_map,
            albums: album_map,
        } = build_window_aggs(&current_events);

        let completion_rate_pct = if total_plays > 0 {
            round_1dec((completed_plays as f64 / total_plays as f64) * 100.0)
        } else {
            0.0
        };
        let total_considered = total_plays.saturating_add(skipped_plays);
        let skip_rate_pct = if total_considered > 0 {
            round_1dec((skipped_plays as f64 / total_considered as f64) * 100.0)
        } else {
            0.0
        };
        let avg_session_seconds = total_seconds.checked_div(session_count).unwrap_or(0);

        // Previous period stats and rank maps
        let (previous_period, prev_artist_ranks, prev_track_ranks, prev_album_ranks, has_prev) =
            if range_days > 0 {
                let WindowAggs {
                    total_seconds: p_sec,
                    total_plays: p_plays,
                    completed_plays: p_comp,
                    skipped_plays: p_skip,
                    unique_tracks: p_ut,
                    unique_artists: p_ua,
                    session_count: p_sess,
                    artists: p_artists,
                    tracks: p_tracks,
                    albums: p_albums,
                } = build_window_aggs(&prev_events);
                if p_plays > 0 {
                    let p_comp_rate = round_1dec((p_comp as f64 / p_plays as f64) * 100.0);
                    let p_tot_cons = p_plays.saturating_add(p_skip);
                    let p_skip_rate = if p_tot_cons > 0 {
                        round_1dec((p_skip as f64 / p_tot_cons as f64) * 100.0)
                    } else {
                        0.0
                    };

                    let mut pa_vec: Vec<(String, u64, u64)> = p_artists
                        .into_iter()
                        .map(|(k, v)| (k, v.total_seconds, v.play_count))
                        .collect();
                    pa_vec.sort_by(|a, b| {
                        b.1.cmp(&a.1)
                            .then_with(|| b.2.cmp(&a.2))
                            .then_with(|| a.0.cmp(&b.0))
                    });
                    let pa_ranks: HashMap<String, usize> = pa_vec
                        .into_iter()
                        .enumerate()
                        .map(|(i, (k, _, _))| (k, i))
                        .collect();

                    let mut pt_vec: Vec<(String, u64, u64)> = p_tracks
                        .into_iter()
                        .map(|(k, v)| (k, v.total_seconds, v.play_count))
                        .collect();
                    pt_vec.sort_by(|a, b| {
                        b.1.cmp(&a.1)
                            .then_with(|| b.2.cmp(&a.2))
                            .then_with(|| a.0.cmp(&b.0))
                    });
                    let pt_ranks: HashMap<String, usize> = pt_vec
                        .into_iter()
                        .enumerate()
                        .map(|(i, (k, _, _))| (k, i))
                        .collect();

                    let mut pal_vec: Vec<(String, u64, u64)> = p_albums
                        .into_iter()
                        .map(|(k, v)| (k, v.total_seconds, v.play_count))
                        .collect();
                    pal_vec.sort_by(|a, b| {
                        b.1.cmp(&a.1)
                            .then_with(|| b.2.cmp(&a.2))
                            .then_with(|| a.0.cmp(&b.0))
                    });
                    let pal_ranks: HashMap<String, usize> = pal_vec
                        .into_iter()
                        .enumerate()
                        .map(|(i, (k, _, _))| (k, i))
                        .collect();

                    (
                        Some(ListeningPeriodComparison {
                            total_seconds: p_sec,
                            total_plays: p_plays,
                            unique_tracks: p_ut,
                            unique_artists: p_ua,
                            completion_rate_pct: p_comp_rate,
                            skip_rate_pct: p_skip_rate,
                            session_count: p_sess,
                        }),
                        pa_ranks,
                        pt_ranks,
                        pal_ranks,
                        true,
                    )
                } else {
                    (None, HashMap::new(), HashMap::new(), HashMap::new(), false)
                }
            } else {
                (None, HashMap::new(), HashMap::new(), HashMap::new(), false)
            };

        // Top Artists (<= 10)
        let mut sorted_artists: Vec<(String, String, ArtistAgg)> = artist_map
            .into_iter()
            .map(|(k, v)| {
                let display = pick_display_name(&v.display_counts, &k);
                (k, display, v)
            })
            .collect();
        sorted_artists.sort_by(|a, b| {
            b.2.total_seconds
                .cmp(&a.2.total_seconds)
                .then_with(|| b.2.play_count.cmp(&a.2.play_count))
                .then_with(|| a.1.to_lowercase().cmp(&b.1.to_lowercase()))
        });
        sorted_artists.truncate(10);
        let top_artists: Vec<ArtistListeningStat> = sorted_artists
            .into_iter()
            .enumerate()
            .map(|(rank, (key, name, agg))| {
                let followed = followed_artist_meta.get(&key);
                let artist_id = agg.artist_id.or_else(|| followed.map(|(id, _)| id.clone()));
                let image_url = followed
                    .map(|(_, img)| img.as_str())
                    .filter(|s| !s.trim().is_empty())
                    .map(str::to_string)
                    .unwrap_or(agg.best_cover);
                let prev_rank = prev_artist_ranks.get(&key).copied();
                ArtistListeningStat {
                    artist: name,
                    artist_id,
                    image_url,
                    play_count: agg.play_count,
                    total_seconds: agg.total_seconds,
                    share_pct: if total_seconds > 0 {
                        round_1dec((agg.total_seconds as f64 / total_seconds as f64) * 100.0)
                    } else {
                        0.0
                    },
                    rank_delta: prev_rank.map(|p| p as i32 - rank as i32),
                    is_new: has_prev && prev_rank.is_none(),
                    unique_tracks: agg.tracks.len() as u64,
                }
            })
            .collect();

        // Top Tracks (<= 10)
        let mut sorted_tracks: Vec<(String, TrackAgg)> = track_map.into_iter().collect();
        sorted_tracks.sort_by(|a, b| {
            b.1.total_seconds
                .cmp(&a.1.total_seconds)
                .then_with(|| b.1.play_count.cmp(&a.1.play_count))
                .then_with(|| a.1.track.title.cmp(&b.1.track.title))
        });
        sorted_tracks.truncate(10);
        let top_tracks: Vec<TrackListeningStat> = sorted_tracks
            .into_iter()
            .enumerate()
            .map(|(rank, (tid, mut agg))| {
                agg.track.is_liked = liked_ids.contains(&tid);
                let prev_rank = prev_track_ranks.get(&tid).copied();
                TrackListeningStat {
                    track: agg.track,
                    play_count: agg.play_count,
                    total_seconds: agg.total_seconds,
                    share_pct: if total_seconds > 0 {
                        round_1dec((agg.total_seconds as f64 / total_seconds as f64) * 100.0)
                    } else {
                        0.0
                    },
                    rank_delta: prev_rank.map(|p| p as i32 - rank as i32),
                    is_new: has_prev && prev_rank.is_none(),
                }
            })
            .collect();

        // Top Albums (<= 10)
        let mut sorted_albums: Vec<(String, AlbumAgg)> = album_map.into_iter().collect();
        sorted_albums.sort_by(|a, b| {
            b.1.total_seconds
                .cmp(&a.1.total_seconds)
                .then_with(|| b.1.play_count.cmp(&a.1.play_count))
                .then_with(|| a.1.album.cmp(&b.1.album))
        });
        sorted_albums.truncate(10);
        let top_albums: Vec<AlbumListeningStat> = sorted_albums
            .into_iter()
            .enumerate()
            .map(|(rank, (akey, agg))| {
                let saved_key = format!(
                    "{}::{}",
                    agg.album.trim().to_lowercase(),
                    agg.artist.trim().to_lowercase()
                );
                let saved = saved_album_meta.get(&saved_key);
                let album_id = agg.album_id.or_else(|| saved.map(|(id, _)| id.clone()));
                let cover_url = if !agg.cover_url.is_empty() {
                    agg.cover_url
                } else {
                    saved.map(|(_, c)| c.clone()).unwrap_or_default()
                };
                let prev_rank = prev_album_ranks.get(&akey).copied();
                AlbumListeningStat {
                    album: agg.album,
                    album_id,
                    artist: agg.artist,
                    artist_id: agg.artist_id,
                    cover_url,
                    play_count: agg.play_count,
                    total_seconds: agg.total_seconds,
                    share_pct: if total_seconds > 0 {
                        round_1dec((agg.total_seconds as f64 / total_seconds as f64) * 100.0)
                    } else {
                        0.0
                    },
                    rank_delta: prev_rank.map(|p| p as i32 - rank as i32),
                    is_new: has_prev && prev_rank.is_none(),
                }
            })
            .collect();

        // Active days & streaks (local calendar days, valid plays only)
        let mut day_totals: BTreeMap<i64, (u64, u64)> = BTreeMap::new();
        let mut heatmap_raw: [[(u64, u64); 4]; 7] = [[(0, 0); 4]; 7];
        let mut new_tracks_set: HashSet<String> = HashSet::new();
        let mut new_artists_set: HashSet<String> = HashSet::new();
        let mut seen_tracks_in_window: HashSet<String> = HashSet::new();
        let mut replay_plays: u64 = 0;
        let mut track_day_counts: HashMap<(String, i64), (u64, i64, Track)> = HashMap::new();

        for ev in &current_events {
            if !ev.is_valid {
                continue;
            }
            let d = day_totals.entry(ev.local_day).or_insert((0, 0));
            d.0 = d.0.saturating_add(ev.listened_seconds);
            d.1 = d.1.saturating_add(1);

            let ev_local_day = ev.local_ts.div_euclid(86_400_000);
            let ev_dow = (ev_local_day + 3).rem_euclid(7) as usize;
            let ms_of_day = ev.local_ts.rem_euclid(86_400_000);
            let hour = ms_of_day / 3_600_000;
            let slot = (hour / 6).clamp(0, 3) as usize;
            let cell = &mut heatmap_raw[ev_dow][slot];
            cell.0 = cell.0.saturating_add(ev.listened_seconds);
            cell.1 = cell.1.saturating_add(1);

            if let Some(cs) = current_start_day {
                if first_track_day
                    .get(&ev.track_id)
                    .copied()
                    .unwrap_or(ev.local_day)
                    >= cs
                {
                    new_tracks_set.insert(ev.track_id.clone());
                }
                if first_artist_day
                    .get(&ev.artist_key)
                    .copied()
                    .unwrap_or(ev.local_day)
                    >= cs
                {
                    new_artists_set.insert(ev.artist_key.clone());
                }
            } else {
                new_tracks_set.insert(ev.track_id.clone());
                new_artists_set.insert(ev.artist_key.clone());
            }

            let is_replay_ev = ev.event_type == "replay"
                || seen_tracks_before_current.contains(&ev.track_id)
                || seen_tracks_in_window.contains(&ev.track_id);
            if is_replay_ev {
                replay_plays = replay_plays.saturating_add(1);
            }
            seen_tracks_in_window.insert(ev.track_id.clone());

            let entry = track_day_counts
                .entry((ev.track_id.clone(), ev.local_day))
                .or_insert_with(|| {
                    (
                        0,
                        ev.played_at,
                        Track {
                            id: ev.track_id.clone(),
                            title: ev.title.clone(),
                            artist: ev.artist.clone(),
                            album: ev.album.clone(),
                            cover_url: ev.cover_url.clone(),
                            duration_seconds: ev.duration_seconds.min(i32::MAX as u64) as i32,
                            is_liked: liked_ids.contains(&ev.track_id),
                            stream_url: None,
                            album_id: ev.album_id.clone(),
                            artist_id: ev.artist_id.clone(),
                            added_at: ev.played_at,
                        },
                    )
                });
            entry.0 = entry.0.saturating_add(1);
            if ev.played_at >= entry.1 {
                entry.1 = ev.played_at;
                if !ev.cover_url.is_empty() {
                    entry.2.cover_url = ev.cover_url.clone();
                }
            }
        }

        let active_days = day_totals.len() as u64;
        let active_day_set: HashSet<i64> = day_totals.keys().copied().collect();
        let mut current_streak_days: u64 = 0;
        let mut cursor_day = if active_day_set.contains(&today_day) {
            today_day
        } else {
            today_day - 1
        };
        while active_day_set.contains(&cursor_day) {
            current_streak_days = current_streak_days.saturating_add(1);
            cursor_day -= 1;
        }
        let mut longest_streak_days: u64 = 0;
        let mut run: u64 = 0;
        let mut prev_active: Option<i64> = None;
        for &d in day_totals.keys() {
            if prev_active == Some(d - 1) {
                run = run.saturating_add(1);
            } else {
                run = 1;
            }
            if run > longest_streak_days {
                longest_streak_days = run;
            }
            prev_active = Some(d);
        }

        // Period span & zero-filled activity buckets
        let (period_days, activity_granularity, daily_minutes) = if range_days == 7
            || range_days == 30
        {
            let start = today_day - (range_days as i64 - 1);
            let buckets: Vec<DailyListeningBucket> = (start..=today_day)
                .map(|day_idx| {
                    let (sec, cnt) = day_totals.get(&day_idx).copied().unwrap_or((0, 0));
                    DailyListeningBucket {
                        day_key: format_utc_day_label(day_idx),
                        iso_date: format_iso_date(day_idx),
                        range_label: None,
                        seconds: sec,
                        play_count: cnt,
                    }
                })
                .collect();
            (range_days, "day".to_string(), buckets)
        } else if range_days == 90 {
            let start = today_day - 89;
            let start_mon = start - (start + 3).rem_euclid(7);
            let end_mon = today_day - (today_day + 3).rem_euclid(7);
            let mut week_totals: BTreeMap<i64, (u64, u64)> = BTreeMap::new();
            for (&day_idx, &(sec, cnt)) in &day_totals {
                let mon = day_idx - (day_idx + 3).rem_euclid(7);
                let w = week_totals.entry(mon).or_insert((0, 0));
                w.0 = w.0.saturating_add(sec);
                w.1 = w.1.saturating_add(cnt);
            }
            let mut buckets = Vec::new();
            let mut mon = start_mon;
            while mon <= end_mon {
                let (sec, cnt) = week_totals.get(&mon).copied().unwrap_or((0, 0));
                let sun = (mon + 6).min(today_day);
                buckets.push(DailyListeningBucket {
                    day_key: format_utc_day_label(mon),
                    iso_date: format_iso_date(mon),
                    range_label: Some(format!(
                        "{}–{}",
                        format_utc_day_label(mon),
                        format_utc_day_label(sun)
                    )),
                    seconds: sec,
                    play_count: cnt,
                });
                mon += 7;
            }
            (90, "week".to_string(), buckets)
        } else {
            // Tutto (range_days == 0)
            if let (Some(&min_day), Some(&max_day)) =
                (day_totals.keys().next(), day_totals.keys().next_back())
            {
                let end_day = max_day.max(today_day);
                let span_days = (end_day - min_day + 1).max(1);
                if span_days <= 31 {
                    let start = min_day.min(end_day - 6);
                    let buckets = (start..=end_day)
                        .map(|day_idx| {
                            let (sec, cnt) = day_totals.get(&day_idx).copied().unwrap_or((0, 0));
                            DailyListeningBucket {
                                day_key: format_utc_day_label(day_idx),
                                iso_date: format_iso_date(day_idx),
                                range_label: None,
                                seconds: sec,
                                play_count: cnt,
                            }
                        })
                        .collect();
                    (
                        span_days.min(u32::MAX as i64) as u32,
                        "day".to_string(),
                        buckets,
                    )
                } else if span_days <= 180 {
                    let start_mon = min_day - (min_day + 3).rem_euclid(7);
                    let end_mon = end_day - (end_day + 3).rem_euclid(7);
                    let mut week_totals: BTreeMap<i64, (u64, u64)> = BTreeMap::new();
                    for (&day_idx, &(sec, cnt)) in &day_totals {
                        let mon = day_idx - (day_idx + 3).rem_euclid(7);
                        let w = week_totals.entry(mon).or_insert((0, 0));
                        w.0 = w.0.saturating_add(sec);
                        w.1 = w.1.saturating_add(cnt);
                    }
                    let mut buckets = Vec::new();
                    let mut mon = start_mon;
                    while mon <= end_mon {
                        let (sec, cnt) = week_totals.get(&mon).copied().unwrap_or((0, 0));
                        let sun = (mon + 6).min(end_day);
                        buckets.push(DailyListeningBucket {
                            day_key: format_utc_day_label(mon),
                            iso_date: format_iso_date(mon),
                            range_label: Some(format!(
                                "{}–{}",
                                format_utc_day_label(mon),
                                format_utc_day_label(sun)
                            )),
                            seconds: sec,
                            play_count: cnt,
                        });
                        mon += 7;
                    }
                    (
                        span_days.min(u32::MAX as i64) as u32,
                        "week".to_string(),
                        buckets,
                    )
                } else {
                    let (start_y, start_m, _) = civil_from_days(min_day);
                    let (end_y, end_m, _) = civil_from_days(end_day);
                    let mut month_totals: BTreeMap<(i64, u32), (u64, u64)> = BTreeMap::new();
                    for (&day_idx, &(sec, cnt)) in &day_totals {
                        let (y, m, _) = civil_from_days(day_idx);
                        let mt = month_totals.entry((y, m)).or_insert((0, 0));
                        mt.0 = mt.0.saturating_add(sec);
                        mt.1 = mt.1.saturating_add(cnt);
                    }
                    let mut buckets = Vec::new();
                    let mut y = start_y;
                    let mut m = start_m;
                    while (y, m) <= (end_y, end_m) {
                        let (sec, cnt) = month_totals.get(&(y, m)).copied().unwrap_or((0, 0));
                        buckets.push(DailyListeningBucket {
                            day_key: format!("{m:02}/{:02}", y.rem_euclid(100)),
                            iso_date: format!("{y:04}-{m:02}"),
                            range_label: None,
                            seconds: sec,
                            play_count: cnt,
                        });
                        if m == 12 {
                            y += 1;
                            m = 1;
                        } else {
                            m += 1;
                        }
                    }
                    (
                        span_days.min(u32::MAX as i64) as u32,
                        "month".to_string(),
                        buckets,
                    )
                }
            } else {
                (0, "day".to_string(), Vec::new())
            }
        };

        let activity_avg_seconds = if daily_minutes.is_empty() {
            0
        } else {
            total_seconds / (daily_minutes.len() as u64)
        };

        // Heatmap quantization (7 x 4)
        let mut max_cell_sec: u64 = 0;
        let mut peak_day_of_week: Option<u8> = None;
        let mut peak_slot: Option<u8> = None;
        for (d_idx, row) in heatmap_raw.iter().enumerate() {
            for (s_idx, &(sec, _)) in row.iter().enumerate() {
                if sec > max_cell_sec {
                    max_cell_sec = sec;
                    peak_day_of_week = Some(d_idx as u8);
                    peak_slot = Some(s_idx as u8);
                }
            }
        }
        let mut heatmap = Vec::with_capacity(28);
        for (d_idx, row) in heatmap_raw.iter().enumerate() {
            for (s_idx, &(sec, cnt)) in row.iter().enumerate() {
                let level = if sec == 0 || max_cell_sec == 0 {
                    0
                } else {
                    let ratio = sec as f64 / max_cell_sec as f64;
                    if ratio <= 0.25 {
                        1
                    } else if ratio <= 0.50 {
                        2
                    } else if ratio <= 0.75 {
                        3
                    } else {
                        4
                    }
                };
                heatmap.push(HeatmapCell {
                    day_of_week: d_idx as u8,
                    slot: s_idx as u8,
                    seconds: sec,
                    play_count: cnt,
                    level,
                });
            }
        }

        // Discovery stats
        let most_repeated_in_day = track_day_counts
            .into_iter()
            .filter(|(_, (cnt, _, _))| *cnt >= 2)
            .max_by(|a, b| {
                a.1 .0
                    .cmp(&b.1 .0)
                    .then_with(|| a.1 .1.cmp(&b.1 .1))
                    .then_with(|| b.0 .0.cmp(&a.0 .0))
            })
            .map(
                |((_, day_idx), (play_count, _, track))| MostRepeatedDayStat {
                    track,
                    play_count,
                    day_key: format_utc_day_label(day_idx),
                },
            );

        let replay_share_pct = if total_plays > 0 {
            round_1dec((replay_plays as f64 / total_plays as f64) * 100.0)
        } else {
            0.0
        };

        let discovery = DiscoveryStats {
            new_artists_count: new_artists_set.len() as u64,
            new_tracks_count: new_tracks_set.len() as u64,
            replay_plays,
            replay_share_pct,
            most_repeated_in_day,
        };

        Ok(ListeningStats {
            total_seconds,
            total_plays,
            unique_tracks,
            unique_artists,
            completed_plays,
            skipped_plays,
            completion_rate_pct,
            skip_rate_pct,
            session_count,
            avg_session_seconds,
            current_streak_days,
            longest_streak_days,
            active_days,
            period_days,
            has_any_historical_plays,
            previous_period,
            activity_granularity,
            activity_avg_seconds,
            heatmap,
            peak_day_of_week,
            peak_slot,
            top_artists,
            top_tracks,
            top_albums,
            daily_minutes,
            discovery,
        })
    }

    pub fn get_daily_mixes(&self, utc_day_seed: i64) -> StaveResult<Vec<DailyMix>> {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());

        // Gather affinity scores from listening_events
        let mut track_scores: std::collections::HashMap<String, f64> =
            std::collections::HashMap::new();
        let mut artist_scores: std::collections::HashMap<String, f64> =
            std::collections::HashMap::new();
        {
            let mut stmt = conn
                .prepare("SELECT track_id, artist, event_type FROM listening_events")
                .map_err(db_err)?;
            let rows = stmt
                .query_map([], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                    ))
                })
                .map_err(db_err)?;
            for row in rows {
                let (tid, artist, ev) = row.map_err(db_err)?;
                let kind = match ev.as_str() {
                    "complete" => ListeningEventKind::Complete,
                    "replay" => ListeningEventKind::Replay,
                    "skip" => ListeningEventKind::Skip,
                    _ => ListeningEventKind::Partial,
                };
                let delta = kind.affinity_delta();
                *track_scores.entry(tid).or_insert(0.0) += delta;
                *artist_scores.entry(artist.to_lowercase()).or_insert(0.0) += delta;
            }
        }

        // Gather liked IDs (+1.2 bonus)
        let mut liked_ids: HashSet<String> = HashSet::new();
        {
            let mut stmt = conn
                .prepare("SELECT track_id FROM liked_tracks")
                .map_err(db_err)?;
            let rows = stmt
                .query_map([], |r| r.get::<_, String>(0))
                .map_err(db_err)?;
            for row in rows {
                let tid = row.map_err(db_err)?;
                *track_scores.entry(tid.clone()).or_insert(0.0) += 1.2;
                liked_ids.insert(tid);
            }
        }

        // Collect all known tracks from library
        let mut all_tracks: Vec<Track> = Vec::new();
        {
            let mut stmt = conn
                .prepare(
                    "SELECT id, title, artist, album, cover_url, duration_seconds, album_id, artist_id, added_at
                     FROM tracks
                     ORDER BY added_at DESC, id ASC",
                )
                .map_err(db_err)?;
            let rows = stmt
                .query_map([], |r| {
                    let id: String = r.get(0)?;
                    let is_liked = liked_ids.contains(&id);
                    Ok(Track {
                        id,
                        title: r.get(1)?,
                        artist: r.get(2)?,
                        album: r.get(3)?,
                        cover_url: r.get(4)?,
                        duration_seconds: r.get::<_, i32>(5)?.max(0),
                        is_liked,
                        stream_url: None,
                        album_id: r.get(6)?,
                        artist_id: r.get(7)?,
                        added_at: r.get(8)?,
                    })
                })
                .map_err(db_err)?;
            for row in rows {
                all_tracks.push(row.map_err(db_err)?);
            }
        }

        if all_tracks.len() < 4 {
            return Ok(Vec::new());
        }

        // Deterministic day-seeded jitter so mixes refresh daily without random flicker
        let seeded_rank = |track_id: &str, salt: u64| -> f64 {
            let mut h: u64 = 14695981039346656037u64
                ^ (utc_day_seed as u64).wrapping_mul(0x9e3779b97f4a7c15)
                ^ salt;
            for b in track_id.bytes() {
                h ^= b as u64;
                h = h.wrapping_mul(1099511628211);
            }
            ((h % 1000) as f64) / 10000.0
        };

        let mut scored: Vec<(Track, f64)> = all_tracks
            .into_iter()
            .map(|t| {
                let ts = track_scores.get(&t.id).copied().unwrap_or(0.0);
                let ascore = artist_scores
                    .get(&t.artist.to_lowercase())
                    .copied()
                    .unwrap_or(0.0);
                let total = (ts + ascore * 0.4 + seeded_rank(&t.id, 1)).clamp(-10.0, 20.0);
                (t, total)
            })
            .collect();
        scored.sort_by(|a, b| b.1.total_cmp(&a.1).then_with(|| a.0.id.cmp(&b.0.id)));

        let mix_defs: [(&str, &str, &str, &str); 4] = [
            (
                "daily_mix_1",
                "Daily Mix 1",
                "I tuoi brani più amati",
                "TOP AFFINITÀ",
            ),
            (
                "daily_mix_2",
                "Daily Mix 2",
                "Basato sui tuoi artisti",
                "PER TE",
            ),
            (
                "daily_mix_3",
                "Daily Mix 3",
                "Preferiti e riscoperte",
                "SCOPERTA",
            ),
            (
                "daily_mix_4",
                "Daily Mix 4",
                "Selezione fresca di oggi",
                "OGGI",
            ),
        ];

        let max_per_mix = 12usize;
        let mix_count = (scored.len() / 3).clamp(1, mix_defs.len());
        let max_total = mix_count * max_per_mix;
        let mut buckets: Vec<Vec<Track>> = vec![Vec::new(); mix_count];
        for (idx, (t, _score)) in scored.into_iter().take(max_total).enumerate() {
            buckets[idx % mix_count].push(t);
        }

        let mut mixes: Vec<DailyMix> = Vec::new();
        for (mix_idx, bucket) in buckets.into_iter().enumerate() {
            if !bucket.is_empty() {
                let (id, title, subtitle, accent) = mix_defs[mix_idx];
                mixes.push(DailyMix {
                    id: id.to_string(),
                    title: title.to_string(),
                    subtitle: subtitle.to_string(),
                    accent_label: accent.to_string(),
                    tracks: bucket,
                });
            }
        }

        Ok(mixes)
    }

    pub fn upsert_downloaded_track(&self, entry: &DownloadedTrackEntry) -> StaveResult<()> {
        let track_id = entry.track_id.trim();
        let file_path = entry.file_path.trim();
        if track_id.is_empty() || file_path.is_empty() {
            return Err(StaveError::InvalidInput(
                "downloaded track id and file path must not be empty".to_string(),
            ));
        }
        let now = if entry.downloaded_at > 0 {
            entry.downloaded_at
        } else {
            now_unix_ms()
        };
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        conn.execute(
            "INSERT INTO downloaded_tracks (
                track_id, file_path, content_type, bytes, downloaded_at,
                title, artist, album, cover_url, duration_seconds, album_id, artist_id, is_local
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, 0)
             ON CONFLICT(track_id) DO UPDATE SET
                file_path = excluded.file_path,
                content_type = excluded.content_type,
                bytes = excluded.bytes,
                downloaded_at = excluded.downloaded_at,
                title = excluded.title,
                artist = excluded.artist,
                album = excluded.album,
                cover_url = excluded.cover_url,
                duration_seconds = excluded.duration_seconds,
                album_id = excluded.album_id,
                artist_id = excluded.artist_id",
            params![
                track_id,
                file_path,
                entry.content_type.trim(),
                entry.bytes as i64,
                now,
                entry.track.title.trim(),
                entry.track.artist.trim(),
                entry.track.album.trim(),
                entry.track.cover_url.trim(),
                entry.track.duration_seconds.max(0),
                entry.track.album_id.as_deref(),
                entry.track.artist_id.as_deref(),
            ],
        )
        .map_err(db_err)?;
        Ok(())
    }

    pub fn get_downloaded_track(
        &self,
        track_id: &str,
    ) -> StaveResult<Option<DownloadedTrackEntry>> {
        let trimmed = track_id.trim();
        if trimmed.is_empty() {
            return Ok(None);
        }
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let mut stmt = conn
            .prepare(
                "SELECT track_id, file_path, content_type, bytes, downloaded_at,
                        title, artist, album, cover_url, duration_seconds, album_id, artist_id
                 FROM downloaded_tracks WHERE track_id = ?1",
            )
            .map_err(db_err)?;
        let res = stmt
            .query_row(params![trimmed], row_to_downloaded_track)
            .optional()
            .map_err(db_err)?;
        Ok(res)
    }

    pub fn list_downloaded_tracks(&self) -> StaveResult<Vec<DownloadedTrackEntry>> {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let mut stmt = conn
            .prepare(
                "SELECT track_id, file_path, content_type, bytes, downloaded_at,
                        title, artist, album, cover_url, duration_seconds, album_id, artist_id
                 FROM downloaded_tracks
                 ORDER BY downloaded_at DESC, track_id ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], row_to_downloaded_track)
            .map_err(db_err)?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row.map_err(db_err)?);
        }
        Ok(out)
    }

    pub fn remove_downloaded_track(&self, track_id: &str) -> StaveResult<Option<String>> {
        let trimmed = track_id.trim();
        if trimmed.is_empty() {
            return Ok(None);
        }
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let existing_path: Option<String> = conn
            .query_row(
                "SELECT file_path FROM downloaded_tracks WHERE track_id = ?1",
                params![trimmed],
                |r| r.get(0),
            )
            .optional()
            .map_err(db_err)?;
        conn.execute(
            "DELETE FROM downloaded_tracks WHERE track_id = ?1",
            params![trimmed],
        )
        .map_err(db_err)?;
        Ok(existing_path)
    }

    pub fn clear_downloaded_tracks(&self) -> StaveResult<Vec<String>> {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let mut stmt = conn
            .prepare("SELECT file_path FROM downloaded_tracks")
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], |r| r.get::<_, String>(0))
            .map_err(db_err)?;
        let mut paths = Vec::new();
        for row in rows {
            paths.push(row.map_err(db_err)?);
        }
        conn.execute("DELETE FROM downloaded_tracks", [])
            .map_err(db_err)?;
        Ok(paths)
    }

    pub fn get_recent_searches(&self) -> StaveResult<Vec<String>> {
        let raw = self.get_kv(RECENT_SEARCHES_KEY)?;
        let Some(json_str) = raw else {
            return Ok(Vec::new());
        };
        let list: Vec<String> = serde_json::from_str(&json_str).unwrap_or_default();
        Ok(list
            .into_iter()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .take(MAX_RECENT_SEARCHES)
            .collect())
    }

    pub fn push_recent_search(&self, query: &str) -> StaveResult<Vec<String>> {
        let trimmed = query.trim();
        let mut list = self.get_recent_searches()?;
        if trimmed.len() < 2 {
            return Ok(list);
        }
        let lower = trimmed.to_lowercase();
        list.retain(|item| item.to_lowercase() != lower);
        list.insert(0, trimmed.chars().take(120).collect());
        list.truncate(MAX_RECENT_SEARCHES);
        let serialized = serde_json::to_string(&list)
            .map_err(|e| StaveError::Database(format!("serialize recent searches: {e}")))?;
        self.set_kv(RECENT_SEARCHES_KEY, &serialized)?;
        Ok(list)
    }

    pub fn remove_recent_search(&self, query: &str) -> StaveResult<Vec<String>> {
        let lower = query.trim().to_lowercase();
        let mut list = self.get_recent_searches()?;
        list.retain(|item| item.to_lowercase() != lower);
        let serialized = serde_json::to_string(&list)
            .map_err(|e| StaveError::Database(format!("serialize recent searches: {e}")))?;
        self.set_kv(RECENT_SEARCHES_KEY, &serialized)?;
        Ok(list)
    }

    pub fn clear_recent_searches(&self) -> StaveResult<()> {
        self.set_kv(RECENT_SEARCHES_KEY, "[]")
    }

    pub fn export_playlist_m3u_content(&self, playlist_id: &str) -> StaveResult<Option<String>> {
        let pid = playlist_id.trim();
        if pid.is_empty() {
            return Ok(None);
        }
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let title: Option<String> = conn
            .query_row(
                "SELECT title FROM playlists WHERE id = ?1",
                params![pid],
                |r| r.get(0),
            )
            .optional()
            .map_err(db_err)?;
        let Some(pl_title) = title else {
            return Ok(None);
        };
        let mut stmt = conn
            .prepare(
                "SELECT t.id, t.title, t.artist, t.duration_seconds, lfi.canonical_path
                 FROM playlist_tracks pt
                 JOIN tracks t ON t.id = pt.track_id
                 LEFT JOIN local_files_index lfi ON lfi.track_id = t.id
                 WHERE pt.playlist_id = ?1
                 ORDER BY pt.position ASC, pt.added_at ASC",
            )
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![pid], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, i32>(3)?,
                    r.get::<_, Option<String>>(4)?,
                ))
            })
            .map_err(db_err)?;
        let sanitize_line = |s: &str| s.replace(['\r', '\n'], " ");
        let mut out = format!("#EXTM3U\n#PLAYLIST:{}\n", sanitize_line(&pl_title));
        for row in rows {
            let (id, title, artist, dur, local_path) = row.map_err(db_err)?;
            let safe_dur = dur.max(0);
            out.push_str(&format!(
                "#EXTINF:{safe_dur},{} - {}\n",
                sanitize_line(&artist),
                sanitize_line(&title)
            ));
            let target = local_path
                .filter(|p| !p.trim().is_empty())
                .unwrap_or_else(|| format!("stave://track/{id}"));
            out.push_str(&format!("{}\n", sanitize_line(&target)));
        }
        Ok(Some(out))
    }
}

fn row_to_downloaded_track(r: &rusqlite::Row<'_>) -> rusqlite::Result<DownloadedTrackEntry> {
    let track_id: String = r.get(0)?;
    let bytes_raw: i64 = r.get(3)?;
    let downloaded_at: i64 = r.get(4)?;
    Ok(DownloadedTrackEntry {
        track_id: track_id.clone(),
        file_path: r.get(1)?,
        content_type: r.get(2)?,
        bytes: bytes_raw.max(0) as u64,
        downloaded_at,
        track: Track {
            id: track_id,
            title: r.get(5)?,
            artist: r.get(6)?,
            album: r.get(7)?,
            cover_url: r.get(8)?,
            duration_seconds: r.get::<_, i32>(9)?.max(0),
            is_liked: false,
            stream_url: None,
            album_id: r.get(10)?,
            artist_id: r.get(11)?,
            added_at: downloaded_at,
        },
    })
}

fn clean_opt_str(raw: Option<&str>) -> Option<String> {
    raw.map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn sanitize_listening_source(track_id: &str, raw: Option<&str>) -> Option<String> {
    if let Some(src) = raw.map(str::trim).filter(|s| !s.is_empty()) {
        return match src {
            "local" | "downloaded" | "innerTube" | "piped" | "audius" => Some(src.to_string()),
            _ => None,
        };
    }
    if track_id.starts_with("local_") {
        Some("local".to_string())
    } else {
        None
    }
}

fn is_valid_listening_event(
    listened_seconds: u64,
    duration_seconds: u64,
    event_type: &str,
) -> bool {
    if listened_seconds >= 30 {
        return true;
    }
    if listened_seconds < 3 {
        return false;
    }
    if duration_seconds > 0 && (listened_seconds as f64 / duration_seconds as f64) >= 0.50 {
        return true;
    }
    matches!(event_type, "complete" | "replay")
}

fn is_completed_listening_event(
    listened_seconds: u64,
    duration_seconds: u64,
    event_type: &str,
) -> bool {
    if duration_seconds > 0 {
        (listened_seconds as f64 / duration_seconds as f64) >= 0.90
    } else {
        matches!(event_type, "complete" | "replay") && listened_seconds >= 3
    }
}

fn civil_from_days(days_since_epoch: i64) -> (i64, u32, u32) {
    // Howard Hinnant civil-from-days algorithm (no chrono dependency needed)
    let z = days_since_epoch + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    let year = if m <= 2 { y + 1 } else { y };
    (year, m, d)
}

fn format_utc_day_label(days_since_epoch: i64) -> String {
    let (_, m, d) = civil_from_days(days_since_epoch);
    format!("{d:02}/{m:02}")
}

fn format_iso_date(days_since_epoch: i64) -> String {
    let (y, m, d) = civil_from_days(days_since_epoch);
    format!("{y:04}-{m:02}-{d:02}")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    struct TempDirGuard {
        path: PathBuf,
    }

    impl TempDirGuard {
        fn new(prefix: &str) -> Self {
            static COUNTER: AtomicU64 = AtomicU64::new(0);
            let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "stave_lib_test_{prefix}_{}_{}",
                std::process::id(),
                seq
            ));
            let _ = std::fs::remove_dir_all(&path);
            std::fs::create_dir_all(&path).expect("create temp dir");
            Self { path }
        }
    }

    impl Drop for TempDirGuard {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.path);
        }
    }

    fn make_track(id: &str, title: &str) -> Track {
        Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: format!("Artist {id}"),
            album: format!("Album {id}"),
            cover_url: format!("https://example.com/{id}.jpg"),
            duration_seconds: 180,
            is_liked: false,
            stream_url: Some(format!("https://ephemeral.example/{id}?sig=secret")),
            album_id: Some(format!("alb_{id}")),
            artist_id: Some(format!("art_{id}")),
            added_at: 1_700_000_000_000,
        }
    }

    fn make_local_record(track_id: &str, folder_id: i64, canonical_path: &str) -> LocalFileRecord {
        LocalFileRecord {
            track_id: track_id.to_string(),
            folder_id,
            canonical_path: canonical_path.to_string(),
            modified_unix_ms: 1_700_000_123_000,
            file_size_bytes: 4_200_000,
            duration_ms: 205_000,
            title_norm: "song title".to_string(),
            artist_norm: "artist name".to_string(),
            cover_path: Some(format!("C:\\covers\\{track_id}.jpg")),
            replaygain_db: Some(-4.5),
            missing_since: None,
        }
    }

    #[test]
    fn schema_init_wal_and_reopen_persistence() {
        let dir = TempDirGuard::new("wal");
        let db_path = dir.path.join("nested").join("library.sqlite3");

        {
            let store = LibraryStore::open(&db_path).expect("open file db");
            let conn = store.conn.lock().unwrap_or_else(|e| e.into_inner());
            let journal_mode: String = conn
                .query_row("PRAGMA journal_mode", [], |r| r.get(0))
                .expect("query journal_mode");
            assert_eq!(journal_mode.to_lowercase(), "wal");

            let foreign_keys: i64 = conn
                .query_row("PRAGMA foreign_keys", [], |r| r.get(0))
                .expect("query foreign_keys");
            assert_eq!(foreign_keys, 1);

            let user_version: i64 = conn
                .query_row("PRAGMA user_version", [], |r| r.get(0))
                .expect("query user_version");
            assert_eq!(user_version, SCHEMA_USER_VERSION);

            let busy_timeout: i64 = conn
                .query_row("PRAGMA busy_timeout", [], |r| r.get(0))
                .expect("query busy_timeout");
            assert_eq!(busy_timeout, 5000);

            drop(conn);

            let t = make_track("t1", "Persisted Song");
            assert!(store.toggle_like(&t).expect("toggle like"));
            let pl = store
                .create_playlist("Road Trip", "Desc")
                .expect("create pl");
            assert!(store.add_track_to_playlist(&pl.id, &t).expect("add track"));
            store.record_play(&t).expect("record play");
        }

        let reopened = LibraryStore::open(&db_path).expect("reopen file db");
        let snap = reopened.snapshot().expect("snapshot");
        assert_eq!(snap.liked_tracks.len(), 1);
        assert_eq!(snap.liked_tracks[0].id, "t1");
        assert!(snap.liked_tracks[0].is_liked);
        // Ephemeral stream_url must never be persisted
        assert_eq!(snap.liked_tracks[0].stream_url, None);
        assert_eq!(snap.playlists.len(), 1);
        assert_eq!(snap.playlists[0].tracks.len(), 1);
        assert_eq!(snap.playlists[0].tracks[0].stream_url, None);
        assert_eq!(snap.recently_played.len(), 1);
        assert_eq!(snap.recently_played[0].id, "t1");
    }

    #[test]
    fn likes_toggle_set_order_and_hydration() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let t1 = make_track("t1", "First");
        let t2 = make_track("t2", "Second");
        let t3 = make_track("t3", "Third");

        assert!(store.toggle_like(&t1).expect("like t1"));
        assert!(store.toggle_like(&t2).expect("like t2"));
        store.set_like(&t3, true).expect("set like t3");
        // Idempotent set_like(true)
        store.set_like(&t3, true).expect("set like t3 again");

        let liked = store.get_liked_tracks().expect("get liked");
        let ids: Vec<&str> = liked.iter().map(|t| t.id.as_str()).collect();
        assert_eq!(ids, vec!["t3", "t2", "t1"]);
        assert!(liked.iter().all(|t| t.is_liked));
        assert!(liked.iter().all(|t| t.stream_url.is_none()));
        assert_eq!(
            store.get_liked_track_ids().expect("ids"),
            vec!["t3", "t2", "t1"]
        );

        assert!(!store.toggle_like(&t2).expect("unlike t2"));
        assert_eq!(store.get_liked_track_ids().expect("ids"), vec!["t3", "t1"]);

        store.set_like(&t1, false).expect("unset t1");
        assert_eq!(store.get_liked_track_ids().expect("ids"), vec!["t3"]);
    }

    #[test]
    fn playlist_crud_ordering_reorder_and_delete_cascade() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        assert!(matches!(
            store.create_playlist("   ", "blank"),
            Err(StaveError::InvalidInput(_))
        ));

        let pl = store
            .create_playlist("Mix One", "Initial")
            .expect("create pl");
        assert!(pl.id.starts_with("pl_"));
        assert_eq!(pl.id.len(), 19);

        let pl2 = store.create_playlist("Mix Two", "").expect("create pl2");
        assert_ne!(pl.id, pl2.id);

        assert!(store
            .rename_playlist(&pl.id, "Mix One Renamed", Some("Updated"))
            .expect("rename"));
        assert!(!store
            .rename_playlist("pl_missing", "Nope", None)
            .expect("rename missing"));
        let fetched = store
            .get_playlist(&pl.id)
            .expect("get pl")
            .expect("pl exists");
        assert_eq!(fetched.title, "Mix One Renamed");
        assert_eq!(fetched.description, "Updated");

        assert!(matches!(
            store.add_track_to_playlist("pl_missing", &make_track("x", "X")),
            Err(StaveError::NotFound(_))
        ));

        let t1 = make_track("t1", "One");
        let t2 = make_track("t2", "Two");
        let t3 = make_track("t3", "Three");
        let t4 = make_track("t4", "Four");
        store.set_like(&t2, true).expect("like t2");

        assert!(store.add_track_to_playlist(&pl.id, &t1).expect("add t1"));
        assert!(!store.add_track_to_playlist(&pl.id, &t1).expect("dup t1"));
        assert!(store.add_track_to_playlist(&pl.id, &t2).expect("add t2"));
        assert!(store.add_track_to_playlist(&pl.id, &t3).expect("add t3"));
        assert!(store.add_track_to_playlist(&pl.id, &t4).expect("add t4"));

        // Move forward: t1 (0) -> 2 => [t2, t3, t1, t4]
        let order = store
            .reorder_playlist_track(&pl.id, "t1", 2)
            .expect("move forward");
        assert_eq!(
            order.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(),
            vec!["t2", "t3", "t1", "t4"]
        );
        assert!(order[0].is_liked);
        assert!(!order[1].is_liked);

        // Move backward: t4 (3) -> 1 => [t2, t4, t3, t1]
        let order = store
            .reorder_playlist_track(&pl.id, "t4", 1)
            .expect("move backward");
        assert_eq!(
            order.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(),
            vec!["t2", "t4", "t3", "t1"]
        );

        // Move to 0: t3 (2) -> 0 => [t3, t2, t4, t1]
        let order = store
            .reorder_playlist_track(&pl.id, "t3", 0)
            .expect("move to 0");
        assert_eq!(
            order.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(),
            vec!["t3", "t2", "t4", "t1"]
        );

        // Move beyond end: t3 (0) -> 99 => [t2, t4, t1, t3]
        let order = store
            .reorder_playlist_track(&pl.id, "t3", 99)
            .expect("move beyond end");
        assert_eq!(
            order.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(),
            vec!["t2", "t4", "t1", "t3"]
        );

        // Remove middle element and check compaction
        assert!(store
            .remove_track_from_playlist(&pl.id, "t4")
            .expect("remove t4"));
        assert!(!store
            .remove_track_from_playlist(&pl.id, "t4")
            .expect("remove t4 again"));
        let after_remove = store.get_playlist(&pl.id).expect("get").expect("exists");
        assert_eq!(after_remove.track_count, 3);
        assert_eq!(
            after_remove
                .tracks
                .iter()
                .map(|t| t.id.as_str())
                .collect::<Vec<_>>(),
            vec!["t2", "t1", "t3"]
        );

        // Playlist custom cover resolver: local vs file:// vs remote/zip
        assert!(store
            .set_playlist_custom_cover(&pl.id, Some("https://example.com/cov.jpg"))
            .expect("set remote cover"));
        assert_eq!(
            store.resolve_playlist_cover_path(&pl.id).expect("resolve"),
            None
        );
        assert!(store
            .set_playlist_custom_cover(&pl.id, Some("zip://covers/pl.jpg"))
            .expect("set zip cover"));
        assert_eq!(
            store.resolve_playlist_cover_path(&pl.id).expect("resolve"),
            None
        );
        assert!(store
            .set_playlist_custom_cover(&pl.id, Some("file:///C:/Music/cover.png"))
            .expect("set file url"));
        assert_eq!(
            store.resolve_playlist_cover_path(&pl.id).expect("resolve"),
            Some("C:\\Music\\cover.png".to_string())
        );
        assert!(store
            .set_playlist_custom_cover(&pl.id, Some("C:\\Music\\cover2.png"))
            .expect("set local path"));
        assert_eq!(
            store.resolve_playlist_cover_path(&pl.id).expect("resolve"),
            Some("C:\\Music\\cover2.png".to_string())
        );

        // Verify delete cascades playlist_tracks
        assert!(store.delete_playlist(&pl.id).expect("delete pl"));
        assert!(!store.delete_playlist(&pl.id).expect("delete pl again"));
        assert!(store.get_playlist(&pl.id).expect("get deleted").is_none());
        let conn = store.conn.lock().unwrap_or_else(|e| e.into_inner());
        let remaining_refs: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM playlist_tracks WHERE playlist_id = ?1",
                [&pl.id],
                |r| r.get(0),
            )
            .expect("count refs");
        assert_eq!(remaining_refs, 0);
    }

    #[test]
    fn recently_played_ordering_dedupe_and_cap_200() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        for i in 0..205 {
            let t = make_track(&format!("t_{i}"), &format!("Track {i}"));
            store.record_play(&t).expect("record play");
        }
        // Re-play oldest surviving track t_5 -> moves to front, no duplicate
        let replay = make_track("t_5", "Track 5");
        store.record_play(&replay).expect("replay t_5");

        let history = store.get_recently_played(300).expect("get history");
        assert_eq!(history.len(), 200);
        assert_eq!(history[0].id, "t_5");
        assert_eq!(history[1].id, "t_204");
        assert_eq!(history[199].id, "t_6");
        assert!(history.iter().all(|t| t.stream_url.is_none()));

        let limited = store.get_recently_played(5).expect("limited");
        assert_eq!(limited.len(), 5);

        store.clear_recently_played().expect("clear");
        assert!(store.get_recently_played(50).expect("empty").is_empty());
    }

    #[test]
    fn local_folders_upsert_rematch_and_remove_preserving_remote() {
        let store = LibraryStore::open_in_memory().expect("open memory");

        let f1 = store
            .add_local_folder("C:\\Music", "c:\\music")
            .expect("add folder");
        let f1_dup = store
            .add_local_folder("C:\\Music\\", "c:\\music")
            .expect("idempotent add");
        assert_eq!(f1.id, f1_dup.id);
        store
            .mark_folder_scanned(f1.id, 1_700_000_555_000)
            .expect("mark scanned");
        assert_eq!(
            store.list_local_folders().expect("folders")[0].last_scanned_at,
            Some(1_700_000_555_000)
        );

        let local_t = Track {
            id: "local_old".to_string(),
            title: "My Song".to_string(),
            artist: "My Artist".to_string(),
            album: "Local".to_string(),
            cover_url: String::new(),
            duration_seconds: 205,
            is_liked: false,
            stream_url: None,
            album_id: None,
            artist_id: None,
            added_at: 1_700_000_000_000,
        };
        let rec_old = make_local_record("local_old", f1.id, "c:\\music\\song.flac");
        store
            .upsert_local_track(&local_t, &rec_old)
            .expect("upsert local");
        assert_eq!(
            store.resolve_local_file_path("local_old").expect("path"),
            Some("c:\\music\\song.flac".to_string())
        );
        assert_eq!(
            store.resolve_local_replaygain("local_old").expect("rg"),
            Some(-4.5)
        );
        assert_eq!(
            store.resolve_local_cover_path("local_old").expect("cover"),
            Some("C:\\covers\\local_old.jpg".to_string())
        );

        // upsert_track_preserving_local must NOT overwrite local track metadata/replaygain
        let mut fake_remote = local_t.clone();
        fake_remote.title = "OVERWRITTEN".to_string();
        store
            .upsert_track_preserving_local(&fake_remote)
            .expect("preserve local");
        let locals = store.list_local_tracks().expect("list local");
        assert_eq!(locals.len(), 1);
        assert_eq!(locals[0].track.title, "My Song");
        assert_eq!(locals[0].replaygain_db, Some(-4.5));
        assert!(locals[0].has_cover);

        // Add remote track and local track into likes, playlist, history
        let remote_t = make_track("rem_1", "Remote Song");
        store.set_like(&remote_t, true).expect("like remote");
        store.set_like(&local_t, true).expect("like local");
        let pl = store.create_playlist("Mixed", "").expect("create pl");
        assert!(store
            .add_track_to_playlist(&pl.id, &remote_t)
            .expect("add remote"));
        assert!(store
            .add_track_to_playlist(&pl.id, &local_t)
            .expect("add local"));
        store.record_play(&local_t).expect("play local");

        // Rematch local_old -> local_new (same canonical path!)
        let mut new_t = local_t.clone();
        new_t.id = "local_new".to_string();
        new_t.title = "My Song Rematched".to_string();
        let mut rec_new = make_local_record("local_new", f1.id, "c:\\music\\song.flac");
        rec_new.replaygain_db = Some(-3.0);
        store
            .rematch_local_track("local_old", &new_t, &rec_new)
            .expect("rematch");

        assert!(store
            .resolve_local_file_path("local_old")
            .expect("old gone")
            .is_none());
        assert_eq!(
            store
                .resolve_local_file_path("local_new")
                .expect("new path"),
            Some("c:\\music\\song.flac".to_string())
        );
        assert_eq!(
            store.resolve_local_replaygain("local_new").expect("new rg"),
            Some(-3.0)
        );
        let liked_ids = store.get_liked_track_ids().expect("liked ids");
        assert!(liked_ids.contains(&"local_new".to_string()));
        assert!(!liked_ids.contains(&"local_old".to_string()));
        assert!(liked_ids.contains(&"rem_1".to_string()));

        let pl_after = store.get_playlist(&pl.id).expect("get pl").expect("exists");
        assert_eq!(
            pl_after
                .tracks
                .iter()
                .map(|t| t.id.as_str())
                .collect::<Vec<_>>(),
            vec!["rem_1", "local_new"]
        );
        assert_eq!(
            store.get_recently_played(10).expect("hist")[0].id,
            "local_new"
        );

        // Removing folder deletes local index & local track, returns covers, preserves remote track
        let covers = store.remove_local_folder(f1.id).expect("remove folder");
        assert_eq!(covers, vec!["C:\\covers\\local_new.jpg".to_string()]);
        assert!(store
            .list_local_folders()
            .expect("folders empty")
            .is_empty());
        assert!(store.list_local_tracks().expect("locals empty").is_empty());
        assert_eq!(
            store.get_liked_track_ids().expect("remote still liked"),
            vec!["rem_1"]
        );
        let pl_final = store.get_playlist(&pl.id).expect("get pl").expect("exists");
        assert_eq!(
            pl_final
                .tracks
                .iter()
                .map(|t| t.id.as_str())
                .collect::<Vec<_>>(),
            vec!["rem_1"]
        );
    }

    #[test]
    fn desktop_settings_clamping_and_kv_roundtrip() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let defaults = store.get_desktop_settings().expect("defaults");
        assert_eq!(defaults, DesktopSettings::default());

        let dirty = DesktopSettings {
            theme: "invalid_theme".to_string(),
            language: "fr_FR".to_string(),
            loudness_enabled: false,
            eq_enabled: true,
            eq_gains: [-25.0, f32::NAN, 3.5, f32::INFINITY, 20.0],
            bass_boost_db: 99.0,
            volume: -0.5,
            audio_quality: "   ".to_string(),
            shuffle_enabled: false,
            repeat_mode: "off".to_string(),
            autoplay_enabled: false,
            close_to_tray: false,
            playback_rate: 9.0,
            discord_rpc_enabled: true,
        };
        store.save_desktop_settings(&dirty).expect("save dirty");
        let clean = store.get_desktop_settings().expect("load clean");
        assert_eq!(clean.theme, "system");
        assert_eq!(clean.language, "system");
        assert!(!clean.loudness_enabled);
        assert!(clean.eq_enabled);
        assert_eq!(clean.eq_gains, [-12.0, 0.0, 3.5, 0.0, 12.0]);
        assert_eq!(clean.bass_boost_db, 9.0);
        assert_eq!(clean.volume, 0.0);
        assert_eq!(clean.audio_quality, "auto");
        assert_eq!(clean.playback_rate, 2.0);
        assert!(clean.discord_rpc_enabled);

        // Also sanitize corrupted raw JSON stored directly in kv_meta
        store
            .set_kv(
                "desktop_settings",
                r#"{"theme":"DARK","language":"EN","volume":2.5,"bassBoostDb":-3.0,"eqGains":[100,-100,1,2,3]}"#,
            )
            .expect("raw kv");
        let from_raw = store.get_desktop_settings().expect("sanitized raw");
        assert_eq!(from_raw.theme, "dark");
        assert_eq!(from_raw.language, "en");
        assert_eq!(from_raw.volume, 1.0);
        assert_eq!(from_raw.bass_boost_db, 0.0);
        assert_eq!(from_raw.eq_gains, [12.0, -12.0, 1.0, 2.0, 3.0]);

        assert_eq!(store.get_kv("missing").expect("missing kv"), None);
        store
            .set_kv("sync_cursor", r#"{"rev":42}"#)
            .expect("set kv");
        assert_eq!(
            store.get_kv("sync_cursor").expect("get kv"),
            Some(r#"{"rev":42}"#.to_string())
        );
    }

    #[test]
    fn clear_non_local_library_preserves_local_folders_and_index() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let folder = store
            .add_local_folder("D:\\Audio", "d:\\audio")
            .expect("add folder");
        let local_t = Track {
            id: "loc_1".to_string(),
            title: "Local Track".to_string(),
            artist: "Local Artist".to_string(),
            ..Track::default()
        };
        let rec = make_local_record("loc_1", folder.id, "d:\\audio\\a.mp3");
        store.upsert_local_track(&local_t, &rec).expect("upsert");

        let remote_t = make_track("rem_1", "Remote Track");
        store.set_like(&remote_t, true).expect("like remote");
        store.set_like(&local_t, true).expect("like local");
        let pl = store.create_playlist("Temp", "").expect("create pl");
        store
            .add_track_to_playlist(&pl.id, &remote_t)
            .expect("add remote");
        store
            .add_track_to_playlist(&pl.id, &local_t)
            .expect("add local");
        store.record_play(&remote_t).expect("play remote");

        store
            .clear_non_local_library_for_replace()
            .expect("clear non local");

        assert!(store.get_liked_tracks().expect("liked").is_empty());
        assert!(store.list_playlists().expect("playlists").is_empty());
        assert!(store.get_recently_played(10).expect("history").is_empty());
        assert_eq!(store.list_local_folders().expect("folders").len(), 1);
        assert_eq!(
            store
                .list_local_index_for_folder(folder.id)
                .expect("index")
                .len(),
            1
        );
        assert_eq!(store.list_local_tracks().expect("local tracks").len(), 1);
    }

    #[test]
    fn rematch_handles_existing_target_conflicts_and_same_id() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let folder = store
            .add_local_folder("C:\\Lib", "c:\\lib")
            .expect("add folder");
        let old_t = make_track("loc_old", "Old");
        let existing_t = make_track("loc_target", "Target");
        let tail_t = make_track("tail", "Tail");

        let rec_old = make_local_record("loc_old", folder.id, "c:\\lib\\file.flac");
        store.upsert_local_track(&old_t, &rec_old).expect("old");
        store.set_like(&old_t, true).expect("like old");
        store.set_like(&existing_t, true).expect("like target");
        let pl = store.create_playlist("Overlap", "").expect("pl");
        store
            .add_track_to_playlist(&pl.id, &old_t)
            .expect("add old");
        store
            .add_track_to_playlist(&pl.id, &existing_t)
            .expect("add target");
        store
            .add_track_to_playlist(&pl.id, &tail_t)
            .expect("add tail");
        store.record_play(&existing_t).expect("play target");
        store.record_play(&old_t).expect("play old");

        // Rematch when target already has rows in liked_tracks, playlist_tracks, recently_played
        let rec_new = make_local_record("loc_target", folder.id, "c:\\lib\\file.flac");
        store
            .rematch_local_track("loc_old", &existing_t, &rec_new)
            .expect("rematch conflict");

        let pl_after = store.get_playlist(&pl.id).expect("get pl").expect("exists");
        assert_eq!(
            pl_after
                .tracks
                .iter()
                .map(|t| t.id.as_str())
                .collect::<Vec<_>>(),
            vec!["loc_target", "tail"]
        );
        // Same-id rematch must preserve likes/playlist membership
        let mut updated_rec = rec_new;
        updated_rec.replaygain_db = Some(-1.25);
        store
            .rematch_local_track("loc_target", &existing_t, &updated_rec)
            .expect("same id rematch");
        assert!(store
            .get_liked_track_ids()
            .expect("likes")
            .contains(&"loc_target".to_string()));
        assert_eq!(
            store.resolve_local_replaygain("loc_target").expect("rg"),
            Some(-1.25)
        );

        // remove_local_tracks_by_ids removes local track cleanly while preserving non-local track
        store
            .remove_local_tracks_by_ids(&["loc_target".to_string(), "tail".to_string()])
            .expect("remove by ids");
        assert!(store.list_local_tracks().expect("empty").is_empty());
        assert_eq!(
            store
                .get_playlist(&pl.id)
                .expect("get")
                .expect("exists")
                .tracks
                .iter()
                .map(|t| t.id.as_str())
                .collect::<Vec<_>>(),
            vec!["tail"]
        );
    }

    #[test]
    fn with_immediate_tx_rolls_back_on_error() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let res: StaveResult<()> = store.with_immediate_tx(|tx| {
            tx.execute(
                "INSERT INTO kv_meta (key, value_json, updated_at) VALUES ('k1', '\"v1\"', 1)",
                [],
            )
            .map_err(db_err)?;
            Err(StaveError::InvalidInput("abort tx".to_string()))
        });
        assert!(matches!(res, Err(StaveError::InvalidInput(_))));
        assert_eq!(store.get_kv("k1").expect("get kv"), None);

        // Subsequent write succeeds cleanly after rollback
        store.set_kv("k_after", "\"ok\"").expect("write after err");
        assert_eq!(
            store.get_kv("k_after").expect("get after err"),
            Some("\"ok\"".to_string())
        );

        // Panic inside transaction also rolls back via RAII guard and leaves connection usable
        let panic_res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let _: StaveResult<()> = store.with_immediate_tx(|tx| {
                tx.execute(
                    "INSERT INTO kv_meta (key, value_json, updated_at) VALUES ('k_panic', '\"bad\"', 2)",
                    [],
                )
                .map_err(db_err)?;
                panic!("simulated panic in tx");
            });
        }));
        assert!(panic_res.is_err());
        assert_eq!(store.get_kv("k_panic").expect("get panic kv"), None);
        store
            .set_kv("k_post_panic", "\"alive\"")
            .expect("write after panic");
        assert_eq!(
            store.get_kv("k_post_panic").expect("get post panic"),
            Some("\"alive\"".to_string())
        );
    }

    #[test]
    fn resolve_local_cover_uri_utf8_and_strict_file_urls() {
        // Multi-byte UTF-8 path (byte 7 falls inside a CJK character) must never panic
        assert_eq!(
            resolve_local_cover_uri("日本語.jpg"),
            Some("日本語.jpg".to_string())
        );
        // Non-local file:// host must be rejected
        assert_eq!(
            resolve_local_cover_uri("file://example.com/cover.png"),
            None
        );
        assert_eq!(resolve_local_cover_uri("file://evil.com/share/x.png"), None);
        // Malformed file:// URI must be rejected (no lossy fallback)
        assert_eq!(resolve_local_cover_uri("file://"), None);
        assert_eq!(resolve_local_cover_uri("file://[bad"), None);
        // Valid local file:// URL round-trip
        assert_eq!(
            resolve_local_cover_uri("file:///C:/Music/cover%20art.png"),
            Some("C:\\Music\\cover art.png".to_string())
        );
    }

    #[test]
    fn desktop_settings_persists_shuffle_and_sanitizes_repeat_mode() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        // Legacy JSON without shuffleEnabled/repeatMode must deserialize cleanly to defaults.
        store
            .set_kv(
                DESKTOP_SETTINGS_KEY,
                r#"{"theme":"dark","volume":0.6,"loudnessEnabled":false}"#,
            )
            .expect("seed legacy settings");
        let legacy = store.get_desktop_settings().expect("read legacy");
        assert_eq!(legacy.theme, "dark");
        assert!(!legacy.shuffle_enabled);
        assert_eq!(legacy.repeat_mode, "off");

        let mut custom = legacy;
        custom.shuffle_enabled = true;
        custom.repeat_mode = "ALL".to_string();
        store.save_desktop_settings(&custom).expect("save all");
        let loaded = store.get_desktop_settings().expect("load all");
        assert!(loaded.shuffle_enabled);
        assert_eq!(loaded.repeat_mode, "all");

        custom.repeat_mode = "one".to_string();
        store.save_desktop_settings(&custom).expect("save one");
        assert_eq!(
            store.get_desktop_settings().expect("load one").repeat_mode,
            "one"
        );

        custom.repeat_mode = "invalid-mode".to_string();
        store.save_desktop_settings(&custom).expect("save invalid");
        assert_eq!(
            store
                .get_desktop_settings()
                .expect("load invalid")
                .repeat_mode,
            "off"
        );
    }

    #[test]
    fn playback_session_roundtrip_dedupes_caps_and_sanitizes() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        assert_eq!(
            store.get_playback_session().expect("empty default"),
            PlaybackSession::default()
        );

        // Build > 100 tracks with duplicates, blank id, and stream_url populated.
        let mut raw_queue = vec![make_track("", "blank"), make_track("t0", "Zero")];
        raw_queue.push(make_track("t0", "Duplicate Zero"));
        for i in 1..115 {
            raw_queue.push(make_track(&format!("t{i}"), &format!("Track {i}")));
        }
        let saved = store
            .save_playback_session(&PlaybackSession {
                queue: raw_queue,
                current_index: 4, // points to t2 (after blank + dup)
                position_seconds: 999.0,
            })
            .expect("save session");
        assert_eq!(saved.queue.len(), MAX_PLAYBACK_SESSION_QUEUE);
        assert_eq!(saved.queue[0].id, "t0");
        assert_eq!(saved.queue[1].id, "t1");
        assert!(saved.queue.iter().all(|t| t.stream_url.is_none()));
        assert_eq!(saved.queue[saved.current_index as usize].id, "t2");
        assert_eq!(saved.position_seconds, 180.0);

        let reloaded = store.get_playback_session().expect("reload session");
        assert_eq!(reloaded, saved);

        // Corrupted JSON falls back cleanly to empty default session.
        store
            .set_kv(PLAYBACK_SESSION_KEY, "{not-json")
            .expect("corrupt kv");
        assert_eq!(
            store.get_playback_session().expect("corrupt fallback"),
            PlaybackSession::default()
        );

        // Out-of-range index resets position_seconds to 0.0.
        let bad_idx = store
            .save_playback_session(&PlaybackSession {
                queue: vec![make_track("only", "Only")],
                current_index: 5,
                position_seconds: 42.0,
            })
            .expect("save bad index");
        assert_eq!(bad_idx.current_index, -1);
        assert_eq!(bad_idx.position_seconds, 0.0);
    }

    #[test]
    fn remove_local_folder_and_tracks_compact_playlist_positions() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let folder = store
            .add_local_folder("C:\\MusicA", "c:\\musica")
            .expect("add folder");
        let t_remote_1 = make_track("r1", "Remote 1");
        let t_remote_2 = make_track("r2", "Remote 2");
        let t_loc_1 = make_track("local_a", "Local A");
        let t_loc_2 = make_track("local_b", "Local B");
        store
            .upsert_local_track(
                &t_loc_1,
                &make_local_record("local_a", folder.id, "c:\\a.mp3"),
            )
            .expect("upsert a");
        store
            .upsert_local_track(
                &t_loc_2,
                &make_local_record("local_b", folder.id, "c:\\b.mp3"),
            )
            .expect("upsert b");

        let pl = store.create_playlist("Mix", "").expect("create pl");
        store
            .add_track_to_playlist(&pl.id, &t_loc_1)
            .expect("add loc_a");
        store
            .add_track_to_playlist(&pl.id, &t_remote_1)
            .expect("add r1");
        store
            .add_track_to_playlist(&pl.id, &t_loc_2)
            .expect("add loc_b");
        store
            .add_track_to_playlist(&pl.id, &t_remote_2)
            .expect("add r2");

        // Remove single local track and verify positions are compacted to 0, 1, 2.
        store
            .remove_local_tracks_by_ids(&["local_a".to_string()])
            .expect("remove loc_a");
        let conn = store.lock_conn();
        let positions: Vec<(String, i64)> = conn
            .prepare(
                "SELECT track_id, position FROM playlist_tracks WHERE playlist_id = ?1 ORDER BY position ASC",
            )
            .expect("prep")
            .query_map([&pl.id], |r| Ok((r.get(0)?, r.get(1)?)))
            .expect("query")
            .collect::<Result<Vec<_>, _>>()
            .expect("collect");
        drop(conn);
        assert_eq!(
            positions,
            vec![
                ("r1".to_string(), 0),
                ("local_b".to_string(), 1),
                ("r2".to_string(), 2),
            ]
        );

        // Remove entire folder and verify remaining playlist positions are compacted to 0, 1.
        store.remove_local_folder(folder.id).expect("remove folder");
        let conn = store.lock_conn();
        let positions_after: Vec<(String, i64)> = conn
            .prepare(
                "SELECT track_id, position FROM playlist_tracks WHERE playlist_id = ?1 ORDER BY position ASC",
            )
            .expect("prep")
            .query_map([&pl.id], |r| Ok((r.get(0)?, r.get(1)?)))
            .expect("query")
            .collect::<Result<Vec<_>, _>>()
            .expect("collect");
        drop(conn);
        assert_eq!(
            positions_after,
            vec![("r1".to_string(), 0), ("r2".to_string(), 1)]
        );
    }

    #[test]
    fn list_local_cover_track_ids_returns_existing_covers_only() {
        let dir = TempDirGuard::new("local_covers");
        let cover_file = dir.path.join("present.jpg");
        std::fs::write(&cover_file, b"fake-jpeg").expect("write cover");
        let missing_file = dir.path.join("missing.jpg");

        let store = LibraryStore::open_in_memory().expect("open memory");
        let folder = store
            .add_local_folder("C:\\Music", "c:\\music")
            .expect("add folder");

        let mut rec_present = make_local_record("local_present", folder.id, "c:\\p.mp3");
        rec_present.cover_path = Some(cover_file.to_string_lossy().into_owned());
        store
            .upsert_local_track(&make_track("local_present", "Present"), &rec_present)
            .expect("upsert present");

        let mut rec_missing = make_local_record("local_missing", folder.id, "c:\\m.mp3");
        rec_missing.cover_path = Some(missing_file.to_string_lossy().into_owned());
        store
            .upsert_local_track(&make_track("local_missing", "Missing"), &rec_missing)
            .expect("upsert missing");

        let mut rec_none = make_local_record("local_none", folder.id, "c:\\n.mp3");
        rec_none.cover_path = None;
        store
            .upsert_local_track(&make_track("local_none", "None"), &rec_none)
            .expect("upsert none");

        let ids = store.list_local_cover_track_ids().expect("list cover ids");
        assert!(ids.contains("local_present"));
        assert!(!ids.contains("local_missing"));
        assert!(!ids.contains("local_none"));
        assert_eq!(ids.len(), 1);
    }

    #[test]
    fn saved_albums_toggle_update_in_place_and_snapshot() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let stub = Album {
            id: "alb_42".to_string(),
            title: "Random Access".to_string(),
            artist: "Daft Punk".to_string(),
            cover_url: "https://example.com/ram.jpg".to_string(),
            release_year: "2013".to_string(),
            record_type: "album".to_string(),
            tracks: Vec::new(),
        };
        assert!(!store
            .update_saved_album_if_present(&stub)
            .expect("update absent"));
        assert!(store.toggle_saved_album(&stub).expect("save album"));

        let enriched = Album {
            tracks: vec![make_track("dz_1", "Get Lucky")],
            ..stub.clone()
        };
        assert!(store
            .update_saved_album_if_present(&enriched)
            .expect("update present"));

        let snap = store.snapshot().expect("snapshot");
        assert_eq!(snap.saved_album_ids, vec!["alb_42".to_string()]);
        assert_eq!(snap.saved_albums.len(), 1);
        assert_eq!(snap.saved_albums[0].tracks.len(), 1);
        assert!(snap.saved_albums[0].tracks[0].stream_url.is_none());

        // Refreshing with empty tracks must keep existing tracks and never remove the album.
        assert!(store
            .update_saved_album_if_present(&stub)
            .expect("update empty tracks"));
        assert_eq!(store.get_saved_albums().expect("get")[0].tracks.len(), 1);

        assert!(!store.toggle_saved_album(&stub).expect("remove album"));
        assert!(store.get_saved_albums().expect("empty").is_empty());
    }

    #[test]
    fn desktop_settings_defaults_and_sanitizes_autoplay_tray_and_quality() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        store
            .set_kv(
                DESKTOP_SETTINGS_KEY,
                r#"{"theme":"dark","audioQuality":"INVALID"}"#,
            )
            .expect("seed legacy");
        let loaded = store.get_desktop_settings().expect("load legacy");
        assert!(loaded.autoplay_enabled);
        assert!(loaded.close_to_tray);
        assert_eq!(loaded.audio_quality, "auto");

        let mut custom = loaded;
        custom.autoplay_enabled = false;
        custom.close_to_tray = false;
        custom.audio_quality = "HIGH".to_string();
        store.save_desktop_settings(&custom).expect("save");
        let reloaded = store.get_desktop_settings().expect("reload");
        assert!(!reloaded.autoplay_enabled);
        assert!(!reloaded.close_to_tray);
        assert_eq!(reloaded.audio_quality, "high");

        custom.audio_quality = "Medium".to_string();
        store.save_desktop_settings(&custom).expect("save med");
        assert_eq!(
            store
                .get_desktop_settings()
                .expect("reload med")
                .audio_quality,
            "medium"
        );
    }

    #[test]
    fn future_user_version_rejected_without_modification() {
        let dir = TempDirGuard::new("future_ver");
        let db_path = dir.path.join("future.sqlite3");

        {
            let conn = Connection::open(&db_path).expect("open raw");
            conn.execute_batch("PRAGMA user_version = 99;")
                .expect("set future version");
        }

        let err = LibraryStore::open(&db_path);
        match err {
            Err(StaveError::Database(_)) => {}
            Err(other) => panic!("expected Database error for future user_version, got {other:?}"),
            Ok(_) => panic!("expected Database error for future user_version, got Ok"),
        }

        let conn = Connection::open(&db_path).expect("reopen raw");
        let ver: i64 = conn
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .expect("query user_version");
        assert_eq!(ver, 99);
        drop(conn);

        let neg_path = dir.path.join("negative.sqlite3");
        {
            let conn = Connection::open(&neg_path).expect("open raw neg");
            conn.execute_batch("PRAGMA user_version = -1;")
                .expect("set negative version");
        }

        let neg_err = LibraryStore::open(&neg_path);
        match neg_err {
            Err(StaveError::Database(_)) => {}
            Err(other) => {
                panic!("expected Database error for negative user_version, got {other:?}")
            }
            Ok(_) => panic!("expected Database error for negative user_version, got Ok"),
        }

        let conn = Connection::open(&neg_path).expect("reopen raw neg");
        let neg_ver: i64 = conn
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .expect("query neg user_version");
        assert_eq!(neg_ver, -1);
    }

    #[test]
    fn add_local_folder_rejects_nested_and_parent_conflicts_allows_siblings_and_same() {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let root = store
            .add_local_folder("C:\\Music", "C:\\Music")
            .expect("add root folder");

        // Exact same path (and trailing slash) remains idempotent.
        let same = store
            .add_local_folder("C:\\Music\\", "C:\\Music\\")
            .expect("same folder with trailing slash");
        assert_eq!(same.id, root.id);

        // Nested child and deep child are rejected with InvalidInput.
        assert!(matches!(
            store.add_local_folder("C:\\Music\\Rock", "C:\\Music\\Rock"),
            Err(StaveError::InvalidInput(_))
        ));
        assert!(matches!(
            store.add_local_folder("C:\\Music\\Rock\\90s", "C:\\Music\\Rock\\90s"),
            Err(StaveError::InvalidInput(_))
        ));

        // Sibling with shared string prefix must be allowed.
        let sibling = store
            .add_local_folder("C:\\Music2", "C:\\Music2")
            .expect("sibling folder allowed");
        assert_ne!(sibling.id, root.id);

        // Adding parent of an already-registered child is rejected with InvalidInput.
        let child = store
            .add_local_folder("D:\\Archive\\Sub", "D:\\Archive\\Sub")
            .expect("add child first");
        assert!(matches!(
            store.add_local_folder("D:\\Archive", "D:\\Archive"),
            Err(StaveError::InvalidInput(_))
        ));
        let folders = store.list_local_folders().expect("list folders");
        assert_eq!(folders.len(), 3);
        assert!(folders.iter().any(|f| f.id == child.id));
    }

    #[test]
    fn trimmed_ids_are_consistent_across_albums_likes_playlists_history_and_kv() {
        let store = LibraryStore::open_in_memory().expect("open memory");

        let album = Album {
            id: " alb_42 ".to_string(),
            title: "Padded Album".to_string(),
            artist: "Artist".to_string(),
            ..Album::default()
        };
        assert!(store.toggle_saved_album(&album).expect("save padded album"));
        assert!(!store
            .toggle_saved_album(&album)
            .expect("unsave padded album without UNIQUE error"));
        assert!(store.get_saved_albums().expect("saved albums").is_empty());

        let t1_padded = make_track(" t1 ", "One");
        let t1_clean = make_track("t1", "One");
        assert!(store.toggle_like(&t1_padded).expect("like padded"));
        assert!(!store.toggle_like(&t1_clean).expect("unlike clean"));
        assert!(store.get_liked_track_ids().expect("empty likes").is_empty());

        let pl = store.create_playlist("Trim PL", "").expect("pl");
        let pl_padded = format!(" {} ", pl.id);
        let t2_padded = make_track(" t2 ", "Two");
        let t2_clean = make_track("t2", "Two");
        assert!(store
            .add_track_to_playlist(&pl_padded, &t2_padded)
            .expect("add padded"));
        assert!(!store
            .add_track_to_playlist(&pl.id, &t2_clean)
            .expect("duplicate clean must return false"));
        let loaded_pl = store
            .get_playlist(&pl_padded)
            .expect("get padded pl")
            .expect("exists");
        assert_eq!(loaded_pl.tracks.len(), 1);
        assert_eq!(loaded_pl.tracks[0].id, "t2");

        let t3_padded = make_track(" t3 ", "Three");
        let t3_clean = make_track("t3", "Three");
        store.record_play(&t3_padded).expect("play padded");
        store.record_play(&t3_clean).expect("play clean");
        let recent = store.get_recently_played(10).expect("recent");
        assert_eq!(recent.len(), 1);
        assert_eq!(recent[0].id, "t3");

        store.set_kv(" my_key ", "\"v1\"").expect("set padded kv");
        assert_eq!(
            store.get_kv("my_key").expect("get clean kv"),
            Some("\"v1\"".to_string())
        );
    }

    #[test]
    fn rematch_and_local_removal_preserve_remote_added_at_max_liked_at_and_bump_playlist_updated_at(
    ) {
        let store = LibraryStore::open_in_memory().expect("open memory");
        let f1 = store.add_local_folder("C:\\F1", "C:\\F1").expect("add f1");
        let f2 = store.add_local_folder("C:\\F2", "C:\\F2").expect("add f2");

        // 1. rematch_local_track must NOT delete a non-local track row.
        let remote = make_track("rem_keep", "Remote Keep");
        store.set_like(&remote, true).expect("like remote");
        let new_loc = Track {
            id: "loc_after_rem".to_string(),
            title: "Local Replacement".to_string(),
            artist: "Artist".to_string(),
            added_at: 0,
            ..Track::default()
        };
        let rec_new_loc = make_local_record("loc_after_rem", f1.id, "c:\\f1\\new.flac");
        store
            .rematch_local_track("rem_keep", &new_loc, &rec_new_loc)
            .expect("rematch against remote id");
        assert!(
            store
                .get_liked_track_ids()
                .expect("likes")
                .contains(&"rem_keep".to_string()),
            "non-local track row must never be deleted by rematch_local_track"
        );

        // 2. Preserve old local track's added_at when new_track.added_at == 0, keep MAX(liked_at),
        //    and bump playlists.updated_at on affected playlists only.
        let old_loc = Track {
            id: "loc_orig".to_string(),
            title: "Orig Local".to_string(),
            artist: "Artist".to_string(),
            added_at: 1_600_000_000_000,
            ..Track::default()
        };
        let rec_old = make_local_record("loc_orig", f1.id, "c:\\f1\\orig.flac");
        store
            .upsert_local_track(&old_loc, &rec_old)
            .expect("old loc");

        let target_loc = Track {
            id: "loc_dest".to_string(),
            title: "Dest Local".to_string(),
            artist: "Artist".to_string(),
            added_at: 0,
            ..Track::default()
        };
        let rec_dest = make_local_record("loc_dest", f2.id, "c:\\f2\\dest.flac");
        store
            .upsert_local_track(&target_loc, &rec_dest)
            .expect("dest loc");

        // target gets OLDER liked_at, old_loc gets NEWER liked_at.
        store.set_like(&target_loc, true).expect("like dest older");
        store.set_like(&old_loc, true).expect("like orig newer");
        let orig_liked_at: i64 = store
            .with_immediate_tx(|tx| {
                tx.query_row(
                    "SELECT liked_at FROM liked_tracks WHERE track_id = 'loc_orig'",
                    [],
                    |r| r.get(0),
                )
                .map_err(db_err)
            })
            .expect("orig liked_at");

        let pl_affected = store.create_playlist("Affected", "").expect("pl affected");
        let pl_untouched = store
            .create_playlist("Untouched", "")
            .expect("pl untouched");
        store
            .add_track_to_playlist(&pl_affected.id, &old_loc)
            .expect("add old to affected");
        let updated_before_rematch = store
            .get_playlist(&pl_affected.id)
            .unwrap()
            .unwrap()
            .updated_at;
        let untouched_before = store
            .get_playlist(&pl_untouched.id)
            .unwrap()
            .unwrap()
            .updated_at;

        store
            .rematch_local_track("loc_orig", &target_loc, &rec_dest)
            .expect("rematch loc_orig -> loc_dest");

        let dest_added_at: i64 = store
            .with_immediate_tx(|tx| {
                tx.query_row(
                    "SELECT added_at FROM tracks WHERE id = 'loc_dest'",
                    [],
                    |r| r.get(0),
                )
                .map_err(db_err)
            })
            .expect("dest added_at");
        // Verify old_loc's added_at is preserved on a fresh rematch target too.
        let fresh_target = Track {
            id: "loc_fresh_target".to_string(),
            title: "Fresh Target".to_string(),
            artist: "Artist".to_string(),
            added_at: 0,
            ..Track::default()
        };
        let rec_fresh = make_local_record("loc_fresh_target", f2.id, "c:\\f2\\fresh.flac");
        let orig_old2 = Track {
            id: "loc_orig2".to_string(),
            title: "Orig 2".to_string(),
            artist: "Artist".to_string(),
            added_at: 1_555_000_000_000,
            ..Track::default()
        };
        store
            .upsert_local_track(
                &orig_old2,
                &make_local_record("loc_orig2", f1.id, "c:\\f1\\orig2.flac"),
            )
            .expect("orig2");
        store
            .rematch_local_track("loc_orig2", &fresh_target, &rec_fresh)
            .expect("rematch orig2 -> fresh");
        let fresh_added_at: i64 = store
            .with_immediate_tx(|tx| {
                tx.query_row(
                    "SELECT added_at FROM tracks WHERE id = 'loc_fresh_target'",
                    [],
                    |r| r.get(0),
                )
                .map_err(db_err)
            })
            .expect("fresh added_at");
        assert_eq!(fresh_added_at, 1_555_000_000_000);
        let _ = dest_added_at;

        let dest_liked_at: i64 = store
            .with_immediate_tx(|tx| {
                tx.query_row(
                    "SELECT liked_at FROM liked_tracks WHERE track_id = 'loc_dest'",
                    [],
                    |r| r.get(0),
                )
                .map_err(db_err)
            })
            .expect("dest liked_at");
        assert_eq!(dest_liked_at, orig_liked_at, "liked_at must keep MAX");

        let after_rematch = store
            .get_playlist(&pl_affected.id)
            .unwrap()
            .unwrap()
            .updated_at;
        assert!(after_rematch > updated_before_rematch);
        assert_eq!(
            store
                .get_playlist(&pl_untouched.id)
                .unwrap()
                .unwrap()
                .updated_at,
            untouched_before
        );

        // 3. remove_local_tracks_by_ids bumps playlists.updated_at
        store
            .remove_local_tracks_by_ids(&["loc_dest".to_string()])
            .expect("remove loc_dest");
        let after_remove_ids = store
            .get_playlist(&pl_affected.id)
            .unwrap()
            .unwrap()
            .updated_at;
        assert!(after_remove_ids > after_rematch);

        // 4. remove_local_folder bumps playlists.updated_at
        store
            .add_track_to_playlist(&pl_affected.id, &new_loc)
            .expect("add new_loc");
        let before_remove_folder = store
            .get_playlist(&pl_affected.id)
            .unwrap()
            .unwrap()
            .updated_at;
        let _ = store.remove_local_folder(f1.id).expect("remove f1");
        let after_remove_folder = store
            .get_playlist(&pl_affected.id)
            .unwrap()
            .unwrap()
            .updated_at;
        assert!(after_remove_folder > before_remove_folder);
        assert_eq!(
            store
                .get_playlist(&pl_untouched.id)
                .unwrap()
                .unwrap()
                .updated_at,
            untouched_before
        );
    }

    #[test]
    fn test_delete_playlist_removes_orphaned_backup_playlist_extras() {
        let store = LibraryStore::open_in_memory().expect("open library");
        let pl_keep = store.create_playlist("Keep", "").expect("create keep");
        let pl_del = store.create_playlist("Delete", "").expect("create delete");
        let extras = serde_json::json!({
            pl_keep.id.clone(): { "createdAt": 111 },
            pl_del.id.clone(): { "createdAt": 222 }
        });
        store
            .set_kv("android_backup_playlist_extras_json", &extras.to_string())
            .expect("seed extras");

        assert!(store.delete_playlist(&pl_del.id).expect("delete pl_del"));

        let raw = store
            .get_kv("android_backup_playlist_extras_json")
            .expect("read extras")
            .expect("pl_keep extra must remain");
        let parsed: serde_json::Value = serde_json::from_str(&raw).expect("parse extras");
        assert!(parsed.get(&pl_del.id).is_none());
        assert!(parsed.get(&pl_keep.id).is_some());

        assert!(store.delete_playlist(&pl_keep.id).expect("delete pl_keep"));
        let after_all = store
            .get_kv("android_backup_playlist_extras_json")
            .expect("read extras after deleting all");
        assert!(
            after_all.is_none() || after_all.as_deref() == Some("{}"),
            "expected empty or deleted extras key, got {after_all:?}"
        );
    }

    #[test]
    fn test_list_local_cover_track_ids_filters_missing_files() {
        let dir = TempDirGuard::new("list_covers");
        let cover_ok = dir.path.join("ok.jpg");
        std::fs::write(&cover_ok, b"ok").expect("write cover");
        let cover_missing = dir.path.join("missing.jpg");

        let store = LibraryStore::open_in_memory().expect("open library");
        let folder = store
            .add_local_folder(&dir.path.to_string_lossy(), &dir.path.to_string_lossy())
            .expect("add folder");
        let t_ok = make_track("local_ok_cov", "OK");
        let t_miss = make_track("local_miss_cov", "Miss");
        store
            .upsert_local_track(
                &t_ok,
                &LocalFileRecord {
                    track_id: t_ok.id.clone(),
                    folder_id: folder.id,
                    canonical_path: dir.path.join("ok.wav").to_string_lossy().to_string(),
                    modified_unix_ms: 1,
                    file_size_bytes: 100,
                    duration_ms: 1000,
                    title_norm: "ok".to_string(),
                    artist_norm: "artist".to_string(),
                    cover_path: Some(cover_ok.to_string_lossy().to_string()),
                    replaygain_db: None,
                    missing_since: None,
                },
            )
            .expect("upsert ok");
        store
            .upsert_local_track(
                &t_miss,
                &LocalFileRecord {
                    track_id: t_miss.id.clone(),
                    folder_id: folder.id,
                    canonical_path: dir.path.join("miss.wav").to_string_lossy().to_string(),
                    modified_unix_ms: 1,
                    file_size_bytes: 100,
                    duration_ms: 1000,
                    title_norm: "miss".to_string(),
                    artist_norm: "artist".to_string(),
                    cover_path: Some(cover_missing.to_string_lossy().to_string()),
                    replaygain_db: None,
                    missing_since: None,
                },
            )
            .expect("upsert miss");

        let ids = store.list_local_cover_track_ids().expect("list cover ids");
        assert!(ids.contains("local_ok_cov"));
        assert!(!ids.contains("local_miss_cov"));
    }

    #[test]
    fn schema_v1_migrates_to_v2_preserving_data_and_creating_new_tables() {
        let dir = TempDirGuard::new("mig_v1_v2");
        let db_path = dir.path.join("lib.sqlite3");
        {
            let conn = Connection::open(&db_path).expect("open v1");
            conn.execute_batch(
                "CREATE TABLE tracks (id TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL DEFAULT '', cover_url TEXT NOT NULL DEFAULT '', duration_seconds INTEGER NOT NULL DEFAULT 0, album_id TEXT, artist_id TEXT, added_at INTEGER NOT NULL DEFAULT 0, is_local INTEGER NOT NULL DEFAULT 0, replaygain_db REAL, extra_json TEXT);
                 INSERT INTO tracks (id, title, artist) VALUES ('t_keep', 'Keep Me', 'Artist');
                 PRAGMA user_version = 1;",
            )
            .expect("seed v1");
        }
        let store = LibraryStore::open(&db_path).expect("migrate v2");
        let conn = store.conn.lock().unwrap();
        let ver: i64 = conn
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .unwrap();
        assert_eq!(ver, SCHEMA_USER_VERSION);
        let kept: String = conn
            .query_row("SELECT title FROM tracks WHERE id = 't_keep'", [], |r| {
                r.get(0)
            })
            .unwrap();
        assert_eq!(kept, "Keep Me");
        for tbl in ["listening_events", "downloaded_tracks", "followed_artists"] {
            let exists: i64 = conn
                .query_row(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name=?1",
                    params![tbl],
                    |r| r.get(0),
                )
                .unwrap();
            assert_eq!(exists, 1, "missing table {tbl}");
        }
    }

    #[test]
    fn listening_stats_and_daily_mixes_are_accurate_and_non_overlapping() {
        let dir = TempDirGuard::new("stats_mix");
        let store = LibraryStore::open(dir.path.join("lib.sqlite3")).expect("open");
        for i in 0..16 {
            let t = make_track(&format!("mx_{i}"), &format!("Mix Track {i}"));
            store.record_play(&t).unwrap();
            if i < 3 {
                store.toggle_like(&t).unwrap();
            }
        }
        let t0 = make_track("mx_0", "Mix Track 0");
        let t1 = make_track("mx_1", "Mix Track 1");
        store
            .record_listening_event(&t0, 180, ListeningEventKind::Complete)
            .unwrap();
        store
            .record_listening_event(&t0, 180, ListeningEventKind::Complete)
            .unwrap(); // auto-promoted to replay
        store
            .record_listening_event(&t1, 15, ListeningEventKind::Skip)
            .unwrap();

        let stats = store.get_listening_stats(7).unwrap();
        assert_eq!(stats.total_seconds, 360);
        assert_eq!(stats.total_plays, 2);
        assert_eq!(stats.skipped_plays, 1);
        assert_eq!(stats.unique_tracks, 1);
        assert_eq!(stats.unique_artists, 1);
        assert_eq!(stats.top_tracks[0].track.id, "mx_0");
        assert_eq!(stats.top_artists.len(), 1);
        assert!(stats.unique_artists <= stats.unique_tracks);
        assert!(stats.unique_tracks <= stats.total_plays);

        let mixes_a = store.get_daily_mixes(20_000).unwrap();
        let mixes_b = store.get_daily_mixes(20_000).unwrap();
        assert_eq!(mixes_a, mixes_b);
        assert_eq!(mixes_a.len(), 4);

        let mut seen = HashSet::new();
        for mix in &mixes_a {
            assert_eq!(mix.tracks.len(), 4, "expected balanced 4 tracks per mix");
            for t in &mix.tracks {
                assert!(seen.insert(t.id.clone()), "overlap detected for {}", t.id);
            }
        }
    }

    #[test]
    fn downloads_custom_cover_recent_searches_and_m3u_export() {
        let dir = TempDirGuard::new("m4_library");
        let store = LibraryStore::open(dir.path.join("lib.sqlite3")).expect("open");

        // Downloads CRUD
        let t = make_track("dl_1", "Offline Song");
        store
            .upsert_downloaded_track(&DownloadedTrackEntry {
                track_id: t.id.clone(),
                file_path: "dl_1.m4a".to_string(),
                content_type: "audio/mp4".to_string(),
                bytes: 1024,
                downloaded_at: 100,
                track: t.clone(),
            })
            .unwrap();
        assert!(store.get_downloaded_track("dl_1").unwrap().is_some());
        assert_eq!(store.list_downloaded_tracks().unwrap().len(), 1);
        assert_eq!(
            store.remove_downloaded_track("dl_1").unwrap().as_deref(),
            Some("dl_1.m4a")
        );
        assert!(store.list_downloaded_tracks().unwrap().is_empty());

        // Recent searches dedupe & cap 15
        for i in 0..18 {
            store.push_recent_search(&format!("Query {i}")).unwrap();
        }
        store.push_recent_search("query 10").unwrap();
        let recents = store.get_recent_searches().unwrap();
        assert_eq!(recents.len(), 15);
        assert_eq!(recents[0], "query 10");
        let recents = store.remove_recent_search("query 10").unwrap();
        assert!(!recents.iter().any(|s| s.eq_ignore_ascii_case("query 10")));
        store.clear_recent_searches().unwrap();
        assert!(store.get_recent_searches().unwrap().is_empty());

        // Custom playlist cover + M3U export
        let pl = store.create_playlist("M3U Test", "desc").unwrap();
        assert!(store
            .set_playlist_custom_cover(&pl.id, Some("custom_cover.jpg"))
            .unwrap());
        store.add_track_to_playlist(&pl.id, &t).unwrap();
        let m3u = store
            .export_playlist_m3u_content(&pl.id)
            .unwrap()
            .expect("m3u exists");
        assert!(m3u.starts_with("#EXTM3U\n#PLAYLIST:M3U Test\n"));
        assert!(m3u.contains("#EXTINF:180,Artist dl_1 - Offline Song\n"));
        assert!(m3u.contains("stave://track/dl_1\n"));
    }

    #[test]
    fn followed_artists_toggle_and_snapshot() {
        let dir = TempDirGuard::new("followed_artists");
        let store = LibraryStore::open(dir.path.join("lib.sqlite3")).expect("open");

        let artist = Artist {
            id: "  art_27  ".to_string(),
            name: "Daft Punk".to_string(),
            image_url: "https://cdn.example/dp.jpg".to_string(),
            monthly_listeners: "10M ascoltatori".to_string(),
            fan_count: 1_500_000,
        };
        assert!(store.toggle_follow_artist(&artist).expect("follow"));
        let snap = store.snapshot().expect("snapshot");
        assert_eq!(snap.followed_artist_ids, vec!["art_27"]);
        assert_eq!(snap.followed_artists.len(), 1);
        assert_eq!(snap.followed_artists[0].name, "Daft Punk");

        // Second toggle with padded id unfollows cleanly
        assert!(!store.toggle_follow_artist(&artist).expect("unfollow"));
        assert!(store.get_followed_artists().expect("list").is_empty());

        // Validation rejects empty id or name
        let bad = Artist {
            id: "   ".to_string(),
            name: "No ID".to_string(),
            ..Artist::default()
        };
        assert!(store.toggle_follow_artist(&bad).is_err());
    }

    #[test]
    fn maintenance_checkpoint_runs_cleanly_on_wal_db() {
        let dir = TempDirGuard::new("maintenance_checkpoint");
        let db_path = dir.path.join("lib.sqlite3");
        let store = LibraryStore::open(&db_path).expect("open");

        let track = Track {
            id: "chk_1".to_string(),
            title: "Checkpoint Song".to_string(),
            artist: "Tester".to_string(),
            album: "WAL".to_string(),
            duration_seconds: 120,
            ..Track::default()
        };
        assert!(store.toggle_like(&track).expect("like"));
        store.maintenance_checkpoint();

        let mode: String = store
            .lock_conn()
            .query_row("PRAGMA journal_mode", [], |r| r.get(0))
            .expect("journal_mode");
        assert_eq!(mode.to_ascii_lowercase(), "wal");
        assert!(store
            .snapshot()
            .expect("snapshot")
            .liked_track_ids
            .contains(&"chk_1".to_string()));
    }

    #[test]
    fn migration_v3_to_v4_is_additive_idempotent_and_preserves_v3_reads_and_backup() {
        let dir = TempDirGuard::new("mig_v3_v4");
        let db_path = dir.path.join("lib_v3.sqlite3");
        let media_dir = dir.path.join("media");
        let backup_zip = dir.path.join("backup.zip");
        std::fs::create_dir_all(&media_dir).unwrap();
        let now_ms = now_unix_ms();

        // Seed an exact v3 schema (without started_at, artist_id, album_id, source, is_party, playback_rate)
        {
            let conn = Connection::open(&db_path).expect("open v3");
            conn.execute_batch(
                "CREATE TABLE tracks (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    album TEXT NOT NULL DEFAULT '',
                    cover_url TEXT NOT NULL DEFAULT '',
                    duration_seconds INTEGER NOT NULL DEFAULT 0,
                    album_id TEXT,
                    artist_id TEXT,
                    added_at INTEGER NOT NULL DEFAULT 0,
                    is_local INTEGER NOT NULL DEFAULT 0,
                    replaygain_db REAL,
                    extra_json TEXT
                );
                CREATE TABLE liked_tracks (
                    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
                    liked_at INTEGER NOT NULL
                );
                CREATE TABLE playlists (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    description TEXT NOT NULL DEFAULT '',
                    cover_url TEXT NOT NULL DEFAULT '',
                    custom_cover_url TEXT,
                    is_public INTEGER NOT NULL DEFAULT 1,
                    featured_artists TEXT NOT NULL DEFAULT '',
                    updated_at INTEGER NOT NULL
                );
                CREATE TABLE playlist_tracks (
                    playlist_id TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                    track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                    position INTEGER NOT NULL,
                    added_at INTEGER NOT NULL,
                    PRIMARY KEY (playlist_id, track_id)
                );
                CREATE TABLE recently_played (
                    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
                    played_at INTEGER NOT NULL
                );
                CREATE TABLE local_folders (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    path TEXT NOT NULL UNIQUE,
                    canonical_path TEXT NOT NULL UNIQUE,
                    added_at INTEGER NOT NULL,
                    last_scanned_at INTEGER
                );
                CREATE TABLE local_files_index (
                    track_id TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,
                    folder_id INTEGER NOT NULL REFERENCES local_folders(id) ON DELETE CASCADE,
                    canonical_path TEXT NOT NULL UNIQUE,
                    modified_unix_ms INTEGER NOT NULL,
                    file_size_bytes INTEGER NOT NULL,
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    title_norm TEXT NOT NULL DEFAULT '',
                    artist_norm TEXT NOT NULL DEFAULT '',
                    cover_path TEXT,
                    replaygain_db REAL,
                    missing_since INTEGER
                );
                CREATE TABLE saved_albums (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    cover_url TEXT NOT NULL DEFAULT '',
                    release_year TEXT NOT NULL DEFAULT '',
                    record_type TEXT NOT NULL DEFAULT 'album',
                    tracks_json TEXT NOT NULL DEFAULT '[]',
                    extra_json TEXT,
                    saved_at INTEGER NOT NULL
                );
                CREATE TABLE kv_meta (
                    key TEXT PRIMARY KEY,
                    value_json TEXT NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                CREATE TABLE listening_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    track_id TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    title TEXT NOT NULL,
                    album TEXT NOT NULL DEFAULT '',
                    cover_url TEXT NOT NULL DEFAULT '',
                    duration_seconds INTEGER NOT NULL DEFAULT 0,
                    listened_seconds INTEGER NOT NULL DEFAULT 0,
                    event_type TEXT NOT NULL,
                    played_at INTEGER NOT NULL
                );
                CREATE TABLE downloaded_tracks (
                    track_id TEXT PRIMARY KEY,
                    file_path TEXT NOT NULL,
                    content_type TEXT NOT NULL,
                    bytes INTEGER NOT NULL DEFAULT 0,
                    downloaded_at INTEGER NOT NULL,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    album TEXT NOT NULL DEFAULT '',
                    cover_url TEXT NOT NULL DEFAULT '',
                    duration_seconds INTEGER NOT NULL DEFAULT 0,
                    album_id TEXT,
                    artist_id TEXT,
                    is_local INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE followed_artists (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    image_url TEXT NOT NULL DEFAULT '',
                    fan_count INTEGER NOT NULL DEFAULT 0,
                    monthly_listeners TEXT NOT NULL DEFAULT '',
                    followed_at INTEGER NOT NULL
                );
                PRAGMA user_version = 3;",
            )
            .expect("seed v3 schema");
            conn.execute(
                "INSERT INTO tracks (id, title, artist, album, cover_url, duration_seconds, album_id, artist_id, added_at)
                 VALUES ('trk_v3', 'Legacy Song', 'tha Supreme', '23 6451', 'https://example.com/c.jpg', 200, 'alb_23', 'art_thasup', ?1)",
                params![now_ms],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO liked_tracks (track_id, liked_at) VALUES ('trk_v3', ?1)",
                params![now_ms],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO listening_events (track_id, artist, title, album, cover_url, duration_seconds, listened_seconds, event_type, played_at)
                 VALUES ('trk_v3', 'tha Supreme', 'Legacy Song', '23 6451', 'https://example.com/c.jpg', 200, 185, 'complete', ?1)",
                params![now_ms - 3_600_000],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO listening_events (track_id, artist, title, album, cover_url, duration_seconds, listened_seconds, event_type, played_at)
                 VALUES ('trk_orphan', 'Ghost Artist', 'Orphan Song', '', '', 180, 12, 'skip', ?1)",
                params![now_ms - 1_800_000],
            )
            .unwrap();
        }

        // Migrate v3 -> v4
        let store = LibraryStore::open(&db_path).expect("migrate v3 to v4");
        {
            let conn = store.lock_conn();
            let ver: i64 = conn
                .query_row("PRAGMA user_version", [], |r| r.get(0))
                .unwrap();
            assert_eq!(ver, 4);

            // Idempotency check
            ensure_listening_events_v4_columns(&conn).expect("idempotent second pass");

            // Check backfilled columns & safe defaults
            let (started, art_id, alb_id, src, party, rate): (
                Option<i64>,
                Option<String>,
                Option<String>,
                Option<String>,
                i64,
                f64,
            ) = conn
                .query_row(
                    "SELECT started_at, artist_id, album_id, source, is_party, playback_rate
                     FROM listening_events WHERE track_id = 'trk_v3'",
                    [],
                    |r| {
                        Ok((
                            r.get(0)?,
                            r.get(1)?,
                            r.get(2)?,
                            r.get(3)?,
                            r.get(4)?,
                            r.get(5)?,
                        ))
                    },
                )
                .unwrap();
            assert_eq!(started, None);
            assert_eq!(art_id.as_deref(), Some("art_thasup"));
            assert_eq!(alb_id.as_deref(), Some("alb_23"));
            assert_eq!(src, None);
            assert_eq!(party, 0);
            assert!((rate - 1.0).abs() < 1e-6);

            // Reading v3 columns explicitly still works untouched
            let (tid, ev_type, sec): (String, String, i64) = conn
                .query_row(
                    "SELECT track_id, event_type, listened_seconds FROM listening_events WHERE track_id = 'trk_v3'",
                    [],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                )
                .unwrap();
            assert_eq!(
                (tid.as_str(), ev_type.as_str(), sec),
                ("trk_v3", "complete", 185)
            );
        }

        // Re-open store to confirm idempotency across restarts
        drop(store);
        let store = LibraryStore::open(&db_path).expect("reopen v4");
        let stats = store.get_listening_stats_with_tz(30, 60).unwrap();
        assert_eq!(stats.total_plays, 1);
        assert_eq!(stats.skipped_plays, 1);
        assert_eq!(stats.total_seconds, 185);
        assert_eq!(stats.unique_tracks, 1);
        assert_eq!(stats.unique_artists, 1);
        assert_eq!(
            stats.top_tracks[0].track.artist_id.as_deref(),
            Some("art_thasup")
        );
        assert_eq!(
            stats.top_tracks[0].track.album_id.as_deref(),
            Some("alb_23")
        );
        assert!(stats.top_tracks[0].track.is_liked);
        assert_eq!(stats.top_albums.len(), 1);
        assert_eq!(stats.top_albums[0].album_id.as_deref(), Some("alb_23"));

        // Backup & restore roundtrip on migrated v4 DB
        crate::backup::export_backup_to_zip(&store, &backup_zip, &media_dir)
            .expect("export backup from v4");
        let restored_path = dir.path.join("restored.sqlite3");
        let restored = LibraryStore::open(&restored_path).expect("open restored");
        let summary = crate::backup::import_backup_from_path(
            &restored,
            &backup_zip,
            &media_dir,
            crate::backup::BackupImportMode::Merge,
        )
        .expect("import backup into v4");
        assert_eq!(summary.liked_count, 1);
        assert!(restored
            .snapshot()
            .unwrap()
            .liked_track_ids
            .contains(&"trk_v3".to_string()));
    }

    #[test]
    fn listening_stats_invariants_tz_buckets_deltas_sessions_and_discovery() {
        let dir = TempDirGuard::new("stats_engine_full");
        let store = LibraryStore::open(dir.path.join("lib.sqlite3")).expect("open");

        let insert = |track_id: &str,
                      artist: &str,
                      title: &str,
                      album: &str,
                      dur: i64,
                      listened: i64,
                      ev_type: &str,
                      played_at: i64,
                      started_at: Option<i64>| {
            let conn = store.lock_conn();
            conn.execute(
                "INSERT INTO listening_events (
                    track_id, artist, title, album, cover_url,
                    duration_seconds, listened_seconds, event_type, played_at,
                    started_at, artist_id, album_id, source, is_party, playback_rate
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, NULL, NULL, 'innerTube', 0, 1.0)",
                params![
                    track_id,
                    artist,
                    title,
                    album,
                    "https://example.com/art.jpg",
                    dur,
                    listened,
                    ev_type,
                    played_at,
                    started_at
                ],
            )
            .unwrap();
        };

        let day_ms: i64 = 86_400_000;
        // Reference time: 2026-12-29 12:00:00 UTC -> local (+01:00) 13:00:00
        let now_ms: i64 = 20_816 * day_ms + 12 * 3_600_000;
        let tz = 60; // UTC+1

        // Current 7d window: days [today-6 ..= today]
        // 1. Short interlude (25s dur, 15s listened = 60%) -> VALID PLAY (not completed <90%)
        insert(
            "short_1",
            "Interlude Art",
            "Intro",
            "Mini",
            25,
            15,
            "skip",
            now_ms - 3_600_000,
            None,
        );
        // 2. Long song (600s dur, 40s listened) -> VALID PLAY (not completed)
        insert(
            "long_1",
            "Prog Band",
            "Epic",
            "Suite",
            600,
            40,
            "skip",
            now_ms - 2_000_000,
            None,
        );
        // 3. True skip (200s dur, 15s listened) -> SKIP ONLY (excluded from uniques/tops/time)
        insert(
            "skip_only",
            "Ghost Skip",
            "Nope",
            "Bad",
            200,
            15,
            "skip",
            now_ms - 1_500_000,
            None,
        );
        // 4. Case-insensitive artist merge + same-day repeat (played at 00:30 CET = 23:30 UTC prev day!)
        let utc_2330_prev_day = 20_815 * day_ms + 23 * 3_600_000 + 30 * 60_000; // 2026-12-29 00:30 CET (today!)
        insert(
            "t_dup",
            "tha Supreme",
            "blun7",
            "23 6451",
            200,
            190,
            "complete",
            utc_2330_prev_day,
            None,
        );
        insert(
            "t_dup",
            "Tha Supreme",
            "blun7",
            "23 6451",
            200,
            185,
            "replay",
            utc_2330_prev_day + 300_000,
            None,
        );
        // 5. Previous session (>30m gap), yesterday
        insert(
            "t_prev",
            "tha Supreme",
            "m%n",
            "23 6451",
            180,
            170,
            "complete",
            now_ms - day_ms,
            None,
        );

        // Previous 7d window (10 days ago): t_prev was #1
        insert(
            "t_prev",
            "Lazza",
            "CENERE",
            "SIRIO",
            200,
            190,
            "complete",
            now_ms - 10 * day_ms,
            None,
        );
        insert(
            "t_old",
            "Lazza",
            "Uscito di galera",
            "SIRIO",
            200,
            185,
            "complete",
            now_ms - 10 * day_ms + 300_000,
            None,
        );

        let stats = store.get_listening_stats_at(7, tz, now_ms).unwrap();
        // Valid plays: short_1 (15), long_1 (40), t_dup (190), t_dup (185), t_prev (170) => 5 valid, 1 skip
        assert_eq!(stats.total_plays, 5);
        assert_eq!(stats.skipped_plays, 1);
        assert_eq!(stats.total_seconds, 15 + 40 + 190 + 185 + 170);
        // Completed (>=90%): t_dup (190/200=95%), t_dup (185/200=92.5%), t_prev (170/180=94.4%) => 3/5 = 60%
        assert_eq!(stats.completed_plays, 3);
        assert!((stats.completion_rate_pct - 60.0).abs() < 0.2);
        // Skip rate: 1 / 6 = 16.7%
        assert!((stats.skip_rate_pct - 16.7).abs() < 0.2);
        // Unique counts exclude skip_only and merge case-insensitively ("tha Supreme" == "Tha Supreme")
        assert_eq!(stats.unique_tracks, 4);
        assert_eq!(stats.unique_artists, 3);
        assert!(stats.unique_artists <= stats.unique_tracks);
        assert!(stats.unique_tracks <= stats.total_plays);
        assert!(!stats.top_artists.iter().any(|a| a.artist == "Ghost Skip"));
        assert_eq!(stats.top_artists[0].artist.to_lowercase(), "tha supreme");
        assert_eq!(stats.top_artists[0].play_count, 3);
        assert!(stats.top_artists[0].is_new);

        // Zero-filled 7-day buckets, with utc_2330_prev_day mapped to TODAY in UTC+1
        assert_eq!(stats.daily_minutes.len(), 7);
        assert_eq!(stats.activity_granularity, "day");
        let today_bucket = stats.daily_minutes.last().unwrap();
        assert_eq!(today_bucket.play_count, 4); // short_1 + long_1 + 2x t_dup (at 00:30 CET)

        // Sessions: yesterday (1) + 00:30 CET today (2) + ~11:00-12:00 CET today (3)
        assert_eq!(stats.session_count, 3);
        assert_eq!(stats.current_streak_days, 2);
        assert_eq!(stats.longest_streak_days, 2);
        assert_eq!(stats.active_days, 2);

        // Previous period populated
        let prev = stats.previous_period.as_ref().expect("previous period");
        assert_eq!(prev.total_plays, 2);
        assert_eq!(prev.total_seconds, 375);

        // Discovery: t_prev existed in prev window -> replay; t_dup repeated in same day -> mostRepeatedInDay
        assert_eq!(stats.discovery.new_tracks_count, 3); // short_1, long_1, t_dup
        assert_eq!(stats.discovery.new_artists_count, 3);
        assert!(stats.discovery.replay_plays >= 2);
        let rep = stats
            .discovery
            .most_repeated_in_day
            .as_ref()
            .expect("most repeated");
        assert_eq!(rep.track.id, "t_dup");
        assert_eq!(rep.play_count, 2);

        // Heatmap always has 28 cells (7x4)
        assert_eq!(stats.heatmap.len(), 28);
        assert!(stats.peak_day_of_week.is_some());
        assert!(stats.peak_slot.is_some());

        // 90-day uses weekly granularity
        let stats_90 = store.get_listening_stats_at(90, tz, now_ms).unwrap();
        assert_eq!(stats_90.activity_granularity, "week");
        assert!(stats_90.daily_minutes.len() >= 12);

        // Empty window with historical plays sets has_any_historical_plays = true
        let empty_store = LibraryStore::open(dir.path.join("empty.sqlite3")).expect("open empty");
        let empty_stats = empty_store.get_listening_stats_at(30, tz, now_ms).unwrap();
        assert_eq!(empty_stats.total_plays, 0);
        assert!(!empty_stats.has_any_historical_plays);
        assert!(empty_stats.daily_minutes.len() == 30);
    }
}
