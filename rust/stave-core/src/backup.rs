use std::collections::{BTreeMap, HashMap, HashSet};
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Deserializer, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use tokio::sync::Semaphore;
use tokio::task::JoinSet;
use url::Url;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

use crate::catalog::CatalogClient;
use crate::error::{StaveError, StaveResult};
use crate::library::{DesktopSettings, LibraryStore, ANDROID_PLAYLIST_EXTRAS_KEY};
use crate::models::{Album, Track};

pub const BACKUP_SCHEMA_VERSION: u32 = 1;
pub const BACKUP_JSON_ENTRY: &str = "backup.json";
pub const AVATAR_DIR_PREFIX: &str = "media/avatar/";
pub const COVERS_DIR_PREFIX: &str = "media/playlist_covers/";
pub const ZIP_MARKER_PREFIX: &str = "zip://";
pub const MAX_ENTRIES: usize = 200;
pub const MAX_ENTRY_BYTES: u64 = 25 * 1024 * 1024;
pub const MAX_TOTAL_ARCHIVE_BYTES: u64 = 100 * 1024 * 1024;
pub const MAX_IMPORT_TRACKS: usize = 5_000;

const ZIP_MAGIC: [u8; 4] = [0x50, 0x4B, 0x03, 0x04];
const ANDROID_BACKUP_EXTRA_KEY: &str = "android_backup_extra_json";
const RECENTLY_PLAYED_LIMIT: usize = 200;
const ENRICH_CONCURRENCY: usize = 4;
const ENRICH_SEARCH_LIMIT: usize = 5;
const DURATION_MATCH_TOLERANCE_SECS: i32 = 10;

const AUDIO_EXTENSIONS: &[&str] = &[
    "mp3", "flac", "m4a", "mp4", "wav", "ogg", "opus", "aac", "wma", "aiff", "alac", "webm",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum BackupImportMode {
    #[default]
    Merge,
    ReplaceAll,
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupImportSummary {
    pub mode: BackupImportMode,
    pub liked_count: usize,
    pub playlists_count: usize,
    pub recently_played_count: usize,
    pub media_restored_count: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct PlaylistFileTrack {
    pub title: String,
    pub artist: String,
    pub album: String,
    pub isrc: String,
    pub tidal_id: String,
    pub duration_seconds: i32,
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaylistImportSummary {
    pub playlist_id: String,
    pub title: String,
    pub total_parsed: usize,
    pub matched_catalog: usize,
    pub fallback_imported: usize,
}

fn de_null_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de> + Default,
{
    Ok(Option::<T>::deserialize(deserializer)?.unwrap_or_default())
}

fn de_null_true<'de, D>(deserializer: D) -> Result<bool, D::Error>
where
    D: Deserializer<'de>,
{
    Ok(Option::<bool>::deserialize(deserializer)?.unwrap_or(true))
}

fn de_null_user_id<'de, D>(deserializer: D) -> Result<String, D::Error>
where
    D: Deserializer<'de>,
{
    Ok(Option::<String>::deserialize(deserializer)?.unwrap_or_else(default_user_id))
}

fn de_null_plan<'de, D>(deserializer: D) -> Result<String, D::Error>
where
    D: Deserializer<'de>,
{
    Ok(Option::<String>::deserialize(deserializer)?.unwrap_or_else(default_plan))
}

fn default_user_id() -> String {
    "user_default".to_string()
}

fn default_plan() -> String {
    "Profilo Stave".to_string()
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct BackupUserProfile {
    #[serde(deserialize_with = "de_null_user_id")]
    id: String,
    #[serde(deserialize_with = "de_null_default")]
    name: String,
    #[serde(deserialize_with = "de_null_default")]
    avatar_url: String,
    #[serde(deserialize_with = "de_null_plan")]
    plan: String,
    #[serde(deserialize_with = "de_null_default")]
    bio: String,
    #[serde(flatten)]
    extra_fields: BTreeMap<String, Value>,
}

impl Default for BackupUserProfile {
    fn default() -> Self {
        Self {
            id: default_user_id(),
            name: String::new(),
            avatar_url: String::new(),
            plan: default_plan(),
            bio: String::new(),
            extra_fields: BTreeMap::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct BackupTrack {
    #[serde(deserialize_with = "de_null_default")]
    id: String,
    #[serde(deserialize_with = "de_null_default")]
    title: String,
    #[serde(deserialize_with = "de_null_default")]
    artist: String,
    #[serde(deserialize_with = "de_null_default")]
    album: String,
    #[serde(deserialize_with = "de_null_default")]
    cover_url: String,
    #[serde(deserialize_with = "de_null_default")]
    duration_seconds: i32,
    #[serde(deserialize_with = "de_null_default")]
    is_liked: bool,
    stream_url: Option<String>,
    album_id: Option<String>,
    artist_id: Option<String>,
    #[serde(deserialize_with = "de_null_default")]
    added_at: i64,
    #[serde(flatten)]
    extra_fields: BTreeMap<String, Value>,
}

impl BackupTrack {
    fn from_track(track: &Track, extra_fields: BTreeMap<String, Value>) -> Self {
        Self {
            id: track.id.clone(),
            title: track.title.clone(),
            artist: track.artist.clone(),
            album: track.album.clone(),
            cover_url: track.cover_url.clone(),
            duration_seconds: track.duration_seconds,
            is_liked: track.is_liked,
            stream_url: track.stream_url.clone(),
            album_id: track.album_id.clone(),
            artist_id: track.artist_id.clone(),
            added_at: track.added_at,
            extra_fields,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct BackupPlaylist {
    #[serde(deserialize_with = "de_null_default")]
    id: String,
    #[serde(deserialize_with = "de_null_default")]
    title: String,
    #[serde(deserialize_with = "de_null_default")]
    description: String,
    #[serde(deserialize_with = "de_null_default")]
    cover_url: String,
    #[serde(deserialize_with = "de_null_default")]
    track_count: i32,
    #[serde(deserialize_with = "de_null_default")]
    tracks: Vec<BackupTrack>,
    custom_cover_url: Option<String>,
    #[serde(default = "default_true", deserialize_with = "de_null_true")]
    is_public: bool,
    #[serde(deserialize_with = "de_null_default")]
    featured_artists: String,
    #[serde(deserialize_with = "de_null_default")]
    updated_at: i64,
    #[serde(flatten)]
    extra_fields: BTreeMap<String, Value>,
}

impl Default for BackupPlaylist {
    fn default() -> Self {
        Self {
            id: String::new(),
            title: String::new(),
            description: String::new(),
            cover_url: String::new(),
            track_count: 0,
            tracks: Vec::new(),
            custom_cover_url: None,
            is_public: true,
            featured_artists: String::new(),
            updated_at: 0,
            extra_fields: BTreeMap::new(),
        }
    }
}

fn de_null_schema_version<'de, D>(deserializer: D) -> Result<u32, D::Error>
where
    D: Deserializer<'de>,
{
    Ok(Option::<u32>::deserialize(deserializer)?.unwrap_or(BACKUP_SCHEMA_VERSION))
}

fn default_schema_version() -> u32 {
    BACKUP_SCHEMA_VERSION
}

fn validate_backup_schema_version(backup: &FullUserDataBackup) -> StaveResult<()> {
    if backup.schema_version == 0 || backup.schema_version > BACKUP_SCHEMA_VERSION {
        return Err(StaveError::InvalidInput(format!(
            "unsupported backup schemaVersion {} (supported: 1..={BACKUP_SCHEMA_VERSION})",
            backup.schema_version
        )));
    }
    Ok(())
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct FullUserDataBackup {
    #[serde(
        default = "default_schema_version",
        deserialize_with = "de_null_schema_version"
    )]
    schema_version: u32,
    #[serde(deserialize_with = "de_null_default")]
    profile: BackupUserProfile,
    #[serde(deserialize_with = "de_null_default")]
    liked_tracks: Vec<BackupTrack>,
    #[serde(deserialize_with = "de_null_default")]
    playlists: Vec<BackupPlaylist>,
    #[serde(deserialize_with = "de_null_default")]
    recent_searches: Vec<String>,
    #[serde(deserialize_with = "de_null_default")]
    audio_quality: String,
    #[serde(deserialize_with = "de_null_default")]
    crossfade_enabled: bool,
    #[serde(deserialize_with = "de_null_default")]
    volume_normalization: bool,
    #[serde(deserialize_with = "de_null_default")]
    wifi_only_download: bool,
    #[serde(deserialize_with = "de_null_default")]
    data_saver: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    desktop_settings: Option<DesktopSettings>,
    #[serde(skip_serializing_if = "Option::is_none")]
    saved_albums: Option<Vec<Value>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    followed_artists: Option<Vec<Value>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    recently_played_tracks: Option<Vec<BackupTrack>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    listening_stats: Option<Value>,
    #[serde(flatten)]
    extra_fields: BTreeMap<String, Value>,
}

impl Default for FullUserDataBackup {
    fn default() -> Self {
        Self {
            schema_version: BACKUP_SCHEMA_VERSION,
            profile: BackupUserProfile::default(),
            liked_tracks: Vec::new(),
            playlists: Vec::new(),
            recent_searches: Vec::new(),
            audio_quality: String::new(),
            crossfade_enabled: false,
            volume_normalization: false,
            wifi_only_download: false,
            data_saver: false,
            desktop_settings: None,
            saved_albums: None,
            followed_artists: None,
            recently_played_tracks: None,
            listening_stats: None,
            extra_fields: BTreeMap::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct StoredBackupExtra {
    #[serde(deserialize_with = "de_null_default")]
    profile: BackupUserProfile,
    #[serde(deserialize_with = "de_null_default")]
    recent_searches: Vec<String>,
    #[serde(deserialize_with = "de_null_default")]
    audio_quality: String,
    #[serde(deserialize_with = "de_null_default")]
    crossfade_enabled: bool,
    #[serde(deserialize_with = "de_null_default")]
    volume_normalization: bool,
    #[serde(deserialize_with = "de_null_default")]
    wifi_only_download: bool,
    #[serde(deserialize_with = "de_null_default")]
    data_saver: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    saved_albums: Option<Vec<Value>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    followed_artists: Option<Vec<Value>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    listening_stats: Option<Value>,
    #[serde(flatten)]
    extra_fields: BTreeMap<String, Value>,
}

impl StoredBackupExtra {
    fn from_backup(backup: &FullUserDataBackup) -> Self {
        Self {
            profile: backup.profile.clone(),
            recent_searches: backup.recent_searches.clone(),
            audio_quality: backup.audio_quality.clone(),
            crossfade_enabled: backup.crossfade_enabled,
            volume_normalization: backup.volume_normalization,
            wifi_only_download: backup.wifi_only_download,
            data_saver: backup.data_saver,
            saved_albums: backup.saved_albums.clone(),
            followed_artists: backup.followed_artists.clone(),
            listening_stats: backup.listening_stats.clone(),
            extra_fields: backup.extra_fields.clone(),
        }
    }
}

struct RestoredMediaGuard {
    created_files: Vec<PathBuf>,
    created_dirs: Vec<PathBuf>,
    restored_count: usize,
    committed: bool,
}

impl RestoredMediaGuard {
    fn new() -> Self {
        Self {
            created_files: Vec::new(),
            created_dirs: Vec::new(),
            restored_count: 0,
            committed: false,
        }
    }

    fn record_created_dir(&mut self, dir: PathBuf) {
        self.created_dirs.push(dir);
    }

    fn record_created_file(&mut self, path: PathBuf) {
        self.created_files.push(path);
        self.restored_count += 1;
    }

    fn record_reused(&mut self) {
        self.restored_count += 1;
    }

    fn commit(mut self) -> usize {
        self.committed = true;
        self.restored_count
    }
}

impl Drop for RestoredMediaGuard {
    fn drop(&mut self) {
        if self.committed {
            return;
        }
        for path in self.created_files.iter().rev() {
            let _ = fs::remove_file(path);
        }
        for dir in self.created_dirs.iter().rev() {
            let _ = fs::remove_dir(dir);
        }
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

fn next_temp_suffix() -> String {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
    format!("{}_{}", std::process::id(), seq)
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

fn is_windows_reserved_name(name: &str) -> bool {
    let trimmed = name.trim();
    let stem = trimmed
        .split('.')
        .next()
        .unwrap_or(trimmed)
        .trim_matches(|c: char| c.is_whitespace() || c == '_');
    matches!(
        stem.to_ascii_uppercase().as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    )
}

fn validate_safe_entry_name(raw_name: &str) -> StaveResult<()> {
    if raw_name.trim().is_empty() || raw_name.contains('\0') || raw_name.contains(':') {
        return Err(StaveError::InvalidInput(format!(
            "unsafe backup entry name: {raw_name}"
        )));
    }
    let normalized = raw_name.replace('\\', "/");
    if normalized.starts_with('/') || normalized.contains("..") {
        return Err(StaveError::InvalidInput(format!(
            "unsafe backup entry path: {raw_name}"
        )));
    }
    for segment in normalized.split('/').filter(|s| !s.is_empty()) {
        if is_windows_reserved_name(segment) {
            return Err(StaveError::InvalidInput(format!(
                "reserved Windows device name in backup entry: {raw_name}"
            )));
        }
    }
    Ok(())
}

fn sanitize_file_name(raw: &str, fallback: &str) -> String {
    let tail = raw.rsplit(['/', '\\']).next().unwrap_or(raw);
    let mut cleaned = String::with_capacity(tail.len());
    for ch in tail.chars() {
        if ch.is_ascii_alphanumeric() || matches!(ch, '.' | '_' | '-') {
            cleaned.push(ch);
        } else {
            cleaned.push('_');
        }
    }
    let trimmed = cleaned.trim_matches('_').trim_end_matches('.');
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        fallback.to_string()
    } else {
        trimmed.to_string()
    }
}

fn reject_if_symlink(path: &Path, label: &str) -> StaveResult<()> {
    if let Ok(meta) = fs::symlink_metadata(path) {
        if meta.file_type().is_symlink() {
            return Err(StaveError::InvalidInput(format!(
                "{label} must not be a symlink"
            )));
        }
    }
    Ok(())
}

fn ensure_inside_directory(base_dir: &Path, target: &Path) -> StaveResult<PathBuf> {
    reject_if_symlink(base_dir, "backup media root")?;
    let canonical_base = fs::canonicalize(base_dir)
        .map_err(|e| StaveError::Io(format!("failed to canonicalize backup dir: {e}")))?;

    let mut cur = target;
    loop {
        if cur == base_dir {
            break;
        }
        reject_if_symlink(cur, "backup media path")?;
        match cur.parent() {
            Some(parent) => cur = parent,
            None => break,
        }
    }

    let parent = target
        .parent()
        .ok_or_else(|| StaveError::InvalidInput("backup target has no parent".to_string()))?;
    let canonical_parent = fs::canonicalize(parent)
        .map_err(|e| StaveError::Io(format!("failed to canonicalize target parent: {e}")))?;
    let file_name = target
        .file_name()
        .ok_or_else(|| StaveError::InvalidInput("backup target has no file name".to_string()))?;
    let canonical_candidate = canonical_parent.join(file_name);

    if !canonical_candidate.starts_with(&canonical_base) || canonical_candidate == canonical_base {
        return Err(StaveError::InvalidInput(
            "backup media entry escapes destination directory".to_string(),
        ));
    }

    Ok(canonical_candidate)
}

fn read_bytes_capped<R: Read>(reader: &mut R, max_bytes: u64) -> StaveResult<Vec<u8>> {
    let limit = max_bytes.saturating_add(1);
    let mut buf = Vec::new();
    reader
        .take(limit)
        .read_to_end(&mut buf)
        .map_err(|e| StaveError::Io(format!("failed to read backup stream: {e}")))?;
    if (buf.len() as u64) > max_bytes {
        return Err(StaveError::InvalidInput(format!(
            "backup entry exceeds maximum allowed size of {} MiB",
            max_bytes / (1024 * 1024)
        )));
    }
    Ok(buf)
}

fn read_bytes_with_budget<R: Read>(
    reader: &mut R,
    max_entry_bytes: u64,
    remaining_total_bytes: &mut u64,
) -> StaveResult<Vec<u8>> {
    let effective_limit = max_entry_bytes.min(*remaining_total_bytes);
    let mut buf = Vec::new();
    reader
        .take(effective_limit.saturating_add(1))
        .read_to_end(&mut buf)
        .map_err(|e| StaveError::Io(format!("failed to read backup stream: {e}")))?;
    let read_len = buf.len() as u64;
    if read_len > max_entry_bytes {
        return Err(StaveError::InvalidInput(format!(
            "backup entry exceeds maximum allowed size of {} MiB",
            max_entry_bytes / (1024 * 1024)
        )));
    }
    if read_len > *remaining_total_bytes {
        return Err(StaveError::InvalidInput(format!(
            "backup archive exceeds maximum total decompressed size of {} MiB",
            MAX_TOTAL_ARCHIVE_BYTES / (1024 * 1024)
        )));
    }
    *remaining_total_bytes -= read_len;
    Ok(buf)
}

fn verify_unreferenced_entry_within_budget<R: Read>(
    reader: &mut R,
    max_entry_bytes: u64,
    remaining_total_bytes: &mut u64,
) -> StaveResult<()> {
    let mut scratch = [0u8; 8192];
    let mut entry_total = 0u64;
    loop {
        let n = reader
            .read(&mut scratch)
            .map_err(|e| StaveError::Io(format!("failed to read backup stream: {e}")))?;
        if n == 0 {
            break;
        }
        let chunk = n as u64;
        entry_total = entry_total.saturating_add(chunk);
        if entry_total > max_entry_bytes {
            return Err(StaveError::InvalidInput(format!(
                "backup entry exceeds maximum allowed size of {} MiB",
                max_entry_bytes / (1024 * 1024)
            )));
        }
        if chunk > *remaining_total_bytes {
            return Err(StaveError::InvalidInput(format!(
                "backup archive exceeds maximum total decompressed size of {} MiB",
                MAX_TOTAL_ARCHIVE_BYTES / (1024 * 1024)
            )));
        }
        *remaining_total_bytes -= chunk;
    }
    Ok(())
}

fn starts_with_prefix_ci(raw: &str, prefix: &str) -> bool {
    raw.get(..prefix.len())
        .is_some_and(|p| p.eq_ignore_ascii_case(prefix))
}

fn strip_prefix_ci<'a>(raw: &'a str, prefix: &str) -> Option<&'a str> {
    if starts_with_prefix_ci(raw, prefix) {
        raw.get(prefix.len()..)
    } else {
        None
    }
}

fn is_http_or_https_url(raw: &str) -> bool {
    let trimmed = raw.trim();
    starts_with_prefix_ci(trimmed, "http://") || starts_with_prefix_ci(trimmed, "https://")
}

fn resolve_local_file(raw_url: &str) -> Option<PathBuf> {
    let trimmed = raw_url.trim();
    if trimmed.is_empty()
        || starts_with_prefix_ci(trimmed, "http://")
        || starts_with_prefix_ci(trimmed, "https://")
        || starts_with_prefix_ci(trimmed, "content://")
        || starts_with_prefix_ci(trimmed, ZIP_MARKER_PREFIX)
        || starts_with_prefix_ci(trimmed, "data:")
    {
        return None;
    }

    let path = if starts_with_prefix_ci(trimmed, "file://") {
        let parsed = Url::parse(trimmed).ok()?;
        if parsed.host_str().is_some_and(|h| !h.is_empty()) {
            return None;
        }
        parsed.to_file_path().ok()?
    } else {
        PathBuf::from(trimmed)
    };

    let meta = fs::metadata(&path).ok()?;
    if meta.is_file() && meta.len() >= 1 && meta.len() <= MAX_ENTRY_BYTES {
        Some(path)
    } else {
        None
    }
}

fn resolve_contained_local_file(raw_url: &str, backup_media_dir: &Path) -> Option<PathBuf> {
    let candidate = resolve_local_file(raw_url)?;
    let link_meta = fs::symlink_metadata(&candidate).ok()?;
    if link_meta.file_type().is_symlink() || !link_meta.is_file() {
        return None;
    }
    let canonical_base = fs::canonicalize(backup_media_dir).ok()?;
    let canonical_file = fs::canonicalize(&candidate).ok()?;
    if canonical_file.starts_with(&canonical_base) && canonical_file != canonical_base {
        Some(canonical_file)
    } else {
        None
    }
}

fn sanitize_extension(path: &Path, fallback: &str) -> String {
    let raw = path
        .extension()
        .and_then(|s| s.to_str())
        .unwrap_or_default();
    let mut ext = String::new();
    for ch in raw.chars() {
        if ch.is_ascii_alphanumeric() {
            ext.push(ch.to_ascii_lowercase());
            if ext.len() >= 5 {
                break;
            }
        }
    }
    if ext.is_empty() {
        fallback.to_string()
    } else {
        ext
    }
}

fn load_kv_conn(conn: &Connection, key: &str) -> StaveResult<Option<String>> {
    conn.query_row(
        "SELECT value_json FROM kv_meta WHERE key = ?1",
        [key],
        |r| r.get(0),
    )
    .optional()
    .map_err(db_err)
}

fn save_kv_conn(conn: &Connection, key: &str, value_json: &str, now: i64) -> StaveResult<()> {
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

fn load_all_track_extras_conn(
    conn: &Connection,
) -> StaveResult<HashMap<String, BTreeMap<String, Value>>> {
    let mut stmt = conn
        .prepare("SELECT id, extra_json FROM tracks WHERE extra_json IS NOT NULL")
        .map_err(db_err)?;
    let rows = stmt
        .query_map([], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
        })
        .map_err(db_err)?;
    let mut map = HashMap::new();
    for row in rows {
        let (id, raw) = row.map_err(db_err)?;
        if let Ok(extras) = serde_json::from_str::<BTreeMap<String, Value>>(&raw) {
            if !extras.is_empty() {
                map.insert(id, extras);
            }
        }
    }
    Ok(map)
}

fn upsert_backup_track_conn(
    conn: &Connection,
    track: &BackupTrack,
    fallback_added_at: i64,
    _replace_extra: bool,
) -> StaveResult<()> {
    let track_id = track.id.trim();
    let added_at = if track.added_at > 0 {
        track.added_at
    } else {
        fallback_added_at
    };

    let incoming_extra_json = if track.extra_fields.is_empty() {
        None
    } else {
        Some(serde_json::to_string(&track.extra_fields).map_err(|e| {
            StaveError::InvalidInput(format!("failed to serialize track extras: {e}"))
        })?)
    };

    conn.execute(
        "INSERT INTO tracks (
            id, title, artist, album, cover_url, duration_seconds,
            album_id, artist_id, added_at, is_local, replaygain_db, extra_json
        ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, 0, NULL, ?10)
        ON CONFLICT(id) DO UPDATE SET
            title = CASE
                WHEN tracks.is_local = 1 THEN tracks.title
                WHEN TRIM(excluded.title) != '' THEN excluded.title
                ELSE tracks.title
            END,
            artist = CASE
                WHEN tracks.is_local = 1 THEN tracks.artist
                WHEN TRIM(excluded.artist) != '' THEN excluded.artist
                ELSE tracks.artist
            END,
            album = CASE
                WHEN tracks.is_local = 1 THEN tracks.album
                WHEN TRIM(excluded.album) != '' THEN excluded.album
                ELSE tracks.album
            END,
            cover_url = CASE
                WHEN tracks.is_local = 1 THEN tracks.cover_url
                WHEN TRIM(excluded.cover_url) != '' THEN excluded.cover_url
                ELSE tracks.cover_url
            END,
            duration_seconds = CASE
                WHEN tracks.is_local = 1 THEN tracks.duration_seconds
                WHEN excluded.duration_seconds > 0 THEN excluded.duration_seconds
                ELSE tracks.duration_seconds
            END,
            album_id = CASE
                WHEN tracks.is_local = 1 THEN tracks.album_id
                WHEN excluded.album_id IS NOT NULL AND TRIM(excluded.album_id) != '' THEN excluded.album_id
                ELSE tracks.album_id
            END,
            artist_id = CASE
                WHEN tracks.is_local = 1 THEN tracks.artist_id
                WHEN excluded.artist_id IS NOT NULL AND TRIM(excluded.artist_id) != '' THEN excluded.artist_id
                ELSE tracks.artist_id
            END,
            added_at = CASE WHEN tracks.added_at > 0 THEN tracks.added_at ELSE excluded.added_at END",
        params![
            track_id,
            track.title,
            track.artist,
            track.album,
            track.cover_url,
            track.duration_seconds,
            track.album_id,
            track.artist_id,
            added_at,
            incoming_extra_json,
        ],
    )
    .map_err(db_err)?;

    if !track.extra_fields.is_empty() {
        let existing_raw: Option<Option<String>> = conn
            .query_row(
                "SELECT extra_json FROM tracks WHERE id = ?1",
                [track_id],
                |r| r.get(0),
            )
            .optional()
            .map_err(db_err)?;
        let mut merged: BTreeMap<String, Value> = existing_raw
            .flatten()
            .and_then(|s| serde_json::from_str(&s).ok())
            .unwrap_or_default();
        for (k, v) in &track.extra_fields {
            if !v.is_null() || !merged.contains_key(k) {
                merged.insert(k.clone(), v.clone());
            }
        }
        let merged_json = serde_json::to_string(&merged).map_err(|e| {
            StaveError::InvalidInput(format!("failed to serialize merged track extras: {e}"))
        })?;
        conn.execute(
            "UPDATE tracks SET extra_json = ?1 WHERE id = ?2 AND is_local = 0",
            params![merged_json, track_id],
        )
        .map_err(db_err)?;
    }

    Ok(())
}

fn exported_at_timestamp(extra: &BTreeMap<String, Value>) -> Option<i64> {
    extra.get("exportedAt").and_then(|v| {
        v.as_i64()
            .or_else(|| v.as_u64().and_then(|u| i64::try_from(u).ok()))
    })
}

fn is_non_empty_string_value(val: &str) -> bool {
    !val.trim().is_empty()
}

fn merge_profile(
    existing: &BackupUserProfile,
    incoming: &BackupUserProfile,
    incoming_is_newer: bool,
) -> BackupUserProfile {
    let pick_str = |old: &str, new: &str| -> String {
        if is_non_empty_string_value(new) && (!is_non_empty_string_value(old) || incoming_is_newer)
        {
            new.to_string()
        } else {
            old.to_string()
        }
    };

    let mut extra_fields = existing.extra_fields.clone();
    for (k, v) in &incoming.extra_fields {
        let should_take = match extra_fields.get(k) {
            None => !v.is_null(),
            Some(old_v) => !v.is_null() && (old_v.is_null() || incoming_is_newer),
        };
        if should_take {
            extra_fields.insert(k.clone(), v.clone());
        }
    }

    BackupUserProfile {
        id: pick_str(&existing.id, &incoming.id),
        name: pick_str(&existing.name, &incoming.name),
        avatar_url: pick_str(&existing.avatar_url, &incoming.avatar_url),
        plan: pick_str(&existing.plan, &incoming.plan),
        bio: pick_str(&existing.bio, &incoming.bio),
        extra_fields,
    }
}

fn union_strings(existing: &[String], incoming: &[String]) -> Vec<String> {
    let mut seen = HashSet::new();
    let mut out = Vec::with_capacity(existing.len() + incoming.len());
    for item in existing.iter().chain(incoming.iter()) {
        if seen.insert(item.clone()) {
            out.push(item.clone());
        }
    }
    out
}

fn json_item_identity(value: &Value) -> String {
    if let Some(id) = value
        .as_object()
        .and_then(|o| o.get("id"))
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        format!("id:{id}")
    } else {
        format!("json:{value}")
    }
}

fn union_option_json_vec(
    existing: &Option<Vec<Value>>,
    incoming: &Option<Vec<Value>>,
) -> Option<Vec<Value>> {
    match (existing, incoming) {
        (None, None) => None,
        (Some(a), None) => Some(a.clone()),
        (None, Some(b)) => Some(b.clone()),
        (Some(a), Some(b)) => {
            if a.is_empty() && !b.is_empty() {
                return Some(b.clone());
            }
            let mut seen = HashSet::new();
            let mut out = Vec::with_capacity(a.len() + b.len());
            for item in a.iter().chain(b.iter()) {
                let key = json_item_identity(item);
                if seen.insert(key) {
                    out.push(item.clone());
                }
            }
            Some(out)
        }
    }
}

fn merge_stored_extra(
    existing: &StoredBackupExtra,
    incoming: &StoredBackupExtra,
) -> StoredBackupExtra {
    let existing_ts = exported_at_timestamp(&existing.extra_fields);
    let incoming_ts = exported_at_timestamp(&incoming.extra_fields);
    let incoming_is_newer = match (existing_ts, incoming_ts) {
        (Some(old), Some(new)) => new > old,
        (None, Some(_)) => true,
        _ => false,
    };

    let audio_quality = if is_non_empty_string_value(&incoming.audio_quality)
        && (!is_non_empty_string_value(&existing.audio_quality) || incoming_is_newer)
    {
        incoming.audio_quality.clone()
    } else {
        existing.audio_quality.clone()
    };

    let listening_stats = match (&existing.listening_stats, &incoming.listening_stats) {
        (None, Some(new)) => Some(new.clone()),
        (Some(old), Some(new)) if !new.is_null() && (old.is_null() || incoming_is_newer) => {
            Some(new.clone())
        }
        (Some(old), _) => Some(old.clone()),
        (None, None) => None,
    };

    let mut extra_fields = existing.extra_fields.clone();
    for (k, v) in &incoming.extra_fields {
        let should_take = match extra_fields.get(k) {
            None => !v.is_null(),
            Some(old_v) => !v.is_null() && (old_v.is_null() || incoming_is_newer),
        };
        if should_take {
            extra_fields.insert(k.clone(), v.clone());
        }
    }

    let (crossfade_enabled, volume_normalization, wifi_only_download, data_saver) =
        if incoming_is_newer {
            (
                incoming.crossfade_enabled,
                incoming.volume_normalization,
                incoming.wifi_only_download,
                incoming.data_saver,
            )
        } else {
            (
                existing.crossfade_enabled,
                existing.volume_normalization,
                existing.wifi_only_download,
                existing.data_saver,
            )
        };

    StoredBackupExtra {
        profile: merge_profile(&existing.profile, &incoming.profile, incoming_is_newer),
        recent_searches: union_strings(&existing.recent_searches, &incoming.recent_searches),
        audio_quality,
        crossfade_enabled,
        volume_normalization,
        wifi_only_download,
        data_saver,
        saved_albums: union_option_json_vec(&existing.saved_albums, &incoming.saved_albums),
        followed_artists: union_option_json_vec(
            &existing.followed_artists,
            &incoming.followed_artists,
        ),
        listening_stats,
        extra_fields,
    }
}

fn serialize_saved_album_row(album: Album, extra_json: Option<String>) -> Value {
    let mut map = serde_json::to_value(album)
        .ok()
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default();
    if let Some(raw_extra) = extra_json {
        if let Ok(Value::Object(extra_map)) = serde_json::from_str::<Value>(&raw_extra) {
            for (k, v) in extra_map {
                map.entry(k).or_insert(v);
            }
        }
    }
    Value::Object(map)
}

fn load_saved_albums_for_export(conn: &Connection) -> StaveResult<Vec<Value>> {
    let mut stmt = conn
        .prepare(
            "SELECT id, title, artist, cover_url, release_year, record_type, tracks_json, extra_json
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
            let extra_json: Option<String> = r.get(7)?;
            let album = Album {
                id: r.get(0)?,
                title: r.get(1)?,
                artist: r.get(2)?,
                cover_url: r.get(3)?,
                release_year: r.get(4)?,
                record_type: r.get(5)?,
                tracks,
            };
            Ok(serialize_saved_album_row(album, extra_json))
        })
        .map_err(db_err)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(db_err)?;
    Ok(rows)
}

fn extract_saved_album_entry(value: &Value) -> Option<(Album, Option<String>)> {
    let obj = value.as_object()?;
    let id = obj
        .get("id")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())?
        .to_string();
    let title = obj
        .get("title")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let artist = obj
        .get("artist")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let cover_url = obj
        .get("coverUrl")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let release_year = obj
        .get("releaseYear")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let record_type = obj
        .get("recordType")
        .and_then(Value::as_str)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or("album")
        .to_string();
    let mut tracks: Vec<Track> = obj
        .get("tracks")
        .cloned()
        .and_then(|v| serde_json::from_value(v).ok())
        .unwrap_or_default();
    for t in &mut tracks {
        t.stream_url = None;
    }

    let mut extra_map = serde_json::Map::new();
    for (k, v) in obj {
        if !matches!(
            k.as_str(),
            "id" | "title" | "artist" | "coverUrl" | "releaseYear" | "recordType" | "tracks"
        ) {
            extra_map.insert(k.clone(), v.clone());
        }
    }
    let extra_json = if extra_map.is_empty() {
        None
    } else {
        serde_json::to_string(&Value::Object(extra_map)).ok()
    };

    Some((
        Album {
            id,
            title,
            artist,
            cover_url,
            release_year,
            record_type,
            tracks,
        },
        extra_json,
    ))
}

fn upsert_saved_albums_conn(
    tx: &Connection,
    raw_albums: &[Value],
    now: i64,
    replace_extras: bool,
) -> StaveResult<Vec<Value>> {
    let mut unparseable = Vec::new();
    for (idx, item) in raw_albums.iter().enumerate() {
        let Some((album, incoming_extra_json)) = extract_saved_album_entry(item) else {
            unparseable.push(item.clone());
            continue;
        };
        let tracks_json = serde_json::to_string(&album.tracks).map_err(|e| {
            StaveError::InvalidInput(format!("failed to serialize saved album tracks: {e}"))
        })?;
        let existing: Option<(String, Option<String>)> = tx
            .query_row(
                "SELECT tracks_json, extra_json FROM saved_albums WHERE id = ?1",
                [&album.id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()
            .map_err(db_err)?;
        let saved_at = now.saturating_sub(i64::try_from(idx).unwrap_or(0));

        if let Some((old_tracks_json, old_extra_json)) = existing {
            let next_tracks_json = if album.tracks.is_empty() {
                old_tracks_json
            } else {
                tracks_json
            };
            let next_extra_json = if replace_extras {
                incoming_extra_json
            } else {
                match (old_extra_json, incoming_extra_json) {
                    (None, None) => None,
                    (Some(old), None) => Some(old),
                    (None, Some(new)) => Some(new),
                    (Some(old), Some(new)) => {
                        let mut merged = serde_json::from_str::<Value>(&old)
                            .ok()
                            .and_then(|v| v.as_object().cloned())
                            .unwrap_or_default();
                        if let Ok(Value::Object(new_map)) = serde_json::from_str::<Value>(&new) {
                            for (k, v) in new_map {
                                if !v.is_null() {
                                    merged.entry(k).or_insert(v);
                                }
                            }
                        }
                        serde_json::to_string(&Value::Object(merged)).ok()
                    }
                }
            };
            tx.execute(
                "UPDATE saved_albums
                 SET title = CASE WHEN ?2 != '' THEN ?2 ELSE title END,
                     artist = CASE WHEN ?3 != '' THEN ?3 ELSE artist END,
                     cover_url = CASE WHEN ?4 != '' THEN ?4 ELSE cover_url END,
                     release_year = CASE WHEN ?5 != '' THEN ?5 ELSE release_year END,
                     record_type = CASE WHEN ?6 != '' THEN ?6 ELSE record_type END,
                     tracks_json = ?7,
                     extra_json = ?8
                 WHERE id = ?1",
                params![
                    album.id,
                    album.title,
                    album.artist,
                    album.cover_url,
                    album.release_year,
                    album.record_type,
                    next_tracks_json,
                    next_extra_json,
                ],
            )
            .map_err(db_err)?;
        } else {
            tx.execute(
                "INSERT INTO saved_albums (
                    id, title, artist, cover_url, release_year, record_type, tracks_json, extra_json, saved_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
                params![
                    album.id,
                    album.title,
                    album.artist,
                    album.cover_url,
                    album.release_year,
                    album.record_type,
                    tracks_json,
                    incoming_extra_json,
                    saved_at,
                ],
            )
            .map_err(db_err)?;
        }
    }
    Ok(unparseable)
}

pub fn export_backup_to_zip(
    library: &LibraryStore,
    output_path: &Path,
    backup_media_dir: &Path,
) -> StaveResult<()> {
    let (
        liked_tracks,
        playlists,
        recently_played,
        has_explicit_desktop_settings,
        desktop_settings,
        stored_extra,
        playlist_extras_map,
        track_extras_map,
        saved_albums_rows,
    ) = library.with_immediate_tx(|conn| {
        let liked = LibraryStore::get_liked_tracks_conn(conn)?;
        let pls = LibraryStore::list_playlists_conn(conn)?;
        let recent = LibraryStore::get_recently_played_conn(conn, RECENTLY_PLAYED_LIMIT as i64)?;
        let has_ds = LibraryStore::has_desktop_settings_conn(conn)?;
        let ds = LibraryStore::get_desktop_settings_conn(conn)?;
        let extra = load_kv_conn(conn, ANDROID_BACKUP_EXTRA_KEY)?
            .and_then(|s| serde_json::from_str::<StoredBackupExtra>(&s).ok())
            .unwrap_or_else(|| StoredBackupExtra {
                audio_quality: ds.audio_quality.clone(),
                volume_normalization: ds.loudness_enabled,
                ..StoredBackupExtra::default()
            });
        let pl_extras: BTreeMap<String, BTreeMap<String, Value>> =
            load_kv_conn(conn, ANDROID_PLAYLIST_EXTRAS_KEY)?
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or_default();
        let trk_extras = load_all_track_extras_conn(conn)?;
        let db_albums = load_saved_albums_for_export(conn)?;
        Ok((
            liked, pls, recent, has_ds, ds, extra, pl_extras, trk_extras, db_albums,
        ))
    })?;

    let mut media_entries: BTreeMap<String, PathBuf> = BTreeMap::new();

    // Collect candidate avatar entry strictly from files contained inside backup_media_dir.
    let mut profile = stored_extra.profile;
    let avatar_entry_candidate =
        resolve_contained_local_file(&profile.avatar_url, backup_media_dir).map(|avatar_file| {
            let raw_name = avatar_file
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("avatar.jpg");
            let safe_name = sanitize_file_name(raw_name, "avatar.jpg");
            let entry_path = format!("{AVATAR_DIR_PREFIX}{safe_name}");
            media_entries.insert(entry_path.clone(), avatar_file);
            entry_path
        });
    if avatar_entry_candidate.is_none() && !is_http_or_https_url(&profile.avatar_url) {
        profile.avatar_url.clear();
    }

    let make_backup_track = |track: &Track| -> BackupTrack {
        let extras = track_extras_map.get(&track.id).cloned().unwrap_or_default();
        BackupTrack::from_track(track, extras)
    };

    let portable_liked: Vec<BackupTrack> = liked_tracks.iter().map(make_backup_track).collect();
    let portable_recent: Vec<BackupTrack> = recently_played.iter().map(make_backup_track).collect();

    // Collect candidate playlist cover entries without rewriting URLs until written into ZIP.
    let mut playlist_cover_candidates: Vec<(Option<String>, Option<String>)> =
        Vec::with_capacity(playlists.len());
    for (idx, playlist) in playlists.iter().enumerate() {
        let fallback_id = format!("pl_{idx}");
        let (orig_cover, entry_opt) = match playlist.custom_cover_url.as_deref() {
            Some(raw) => {
                let trimmed = raw.trim();
                if trimmed.is_empty() {
                    (None, None)
                } else if let Some(local_cover) =
                    resolve_contained_local_file(trimmed, backup_media_dir)
                {
                    let raw_id = if playlist.id.trim().is_empty() {
                        fallback_id.as_str()
                    } else {
                        playlist.id.as_str()
                    };
                    let safe_id = sanitize_file_name(raw_id, &fallback_id);
                    let ext = sanitize_extension(&local_cover, "jpg");
                    let entry_path = format!("{COVERS_DIR_PREFIX}cover_{safe_id}.{ext}");
                    media_entries.insert(entry_path.clone(), local_cover);
                    (Some(trimmed.to_string()), Some(entry_path))
                } else if is_http_or_https_url(trimmed) {
                    (Some(trimmed.to_string()), None)
                } else {
                    (None, None)
                }
            }
            None => (None, None),
        };
        playlist_cover_candidates.push((orig_cover, entry_opt));
    }

    let parent = output_path
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    fs::create_dir_all(parent)
        .map_err(|e| StaveError::Io(format!("failed to create backup output directory: {e}")))?;

    let tmp_name = format!(
        ".{}.{}.tmp",
        output_path
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("backup.zip"),
        next_temp_suffix()
    );
    let tmp_path = parent.join(tmp_name);

    let write_result = (|| -> StaveResult<()> {
        let file = File::create(&tmp_path)
            .map_err(|e| StaveError::Io(format!("failed to create temp backup file: {e}")))?;
        let mut zip_writer = ZipWriter::new(file);
        let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);

        // Write validated media entries first (reserving 1 entry slot for backup.json)
        // so backup.json ONLY emits zip:// markers for entries actually present in the archive.
        let max_media_entries = MAX_ENTRIES.saturating_sub(1);
        let mut written_entries: HashSet<String> = HashSet::new();
        for (entry_name, src_path) in &media_entries {
            if written_entries.len() >= max_media_entries {
                break;
            }
            let Ok(mut src_file) = File::open(src_path) else {
                continue;
            };
            let Ok(data) = read_bytes_capped(&mut src_file, MAX_ENTRY_BYTES) else {
                continue;
            };
            if data.is_empty() {
                continue;
            }
            zip_writer
                .start_file(entry_name, options)
                .map_err(|e| StaveError::Io(format!("failed to start media entry: {e}")))?;
            zip_writer
                .write_all(&data)
                .map_err(|e| StaveError::Io(format!("failed to write media entry: {e}")))?;
            written_entries.insert(entry_name.clone());
        }

        if let Some(entry_path) = avatar_entry_candidate {
            if written_entries.contains(&entry_path) {
                profile.avatar_url = format!("{ZIP_MARKER_PREFIX}{entry_path}");
            } else {
                profile.avatar_url.clear();
            }
        }

        let mut portable_playlists = Vec::with_capacity(playlists.len());
        for (playlist, (orig_cover, entry_opt)) in playlists.iter().zip(playlist_cover_candidates) {
            let custom_cover_url = match entry_opt {
                Some(entry_path) if written_entries.contains(&entry_path) => {
                    Some(format!("{ZIP_MARKER_PREFIX}{entry_path}"))
                }
                Some(_) => None,
                None => orig_cover,
            };
            let tracks: Vec<BackupTrack> = playlist.tracks.iter().map(make_backup_track).collect();
            let extra_fields = playlist_extras_map
                .get(&playlist.id)
                .cloned()
                .unwrap_or_default();

            portable_playlists.push(BackupPlaylist {
                id: playlist.id.clone(),
                title: playlist.title.clone(),
                description: playlist.description.clone(),
                cover_url: playlist.cover_url.clone(),
                track_count: i32::try_from(tracks.len()).unwrap_or(i32::MAX),
                tracks,
                custom_cover_url,
                is_public: playlist.is_public,
                featured_artists: playlist.featured_artists.clone(),
                updated_at: playlist.updated_at,
                extra_fields,
            });
        }

        let exported_saved_albums = if !saved_albums_rows.is_empty() {
            let mut combined = saved_albums_rows;
            if let Some(extra_albums) = stored_extra.saved_albums {
                let mut seen: HashSet<String> = combined.iter().map(json_item_identity).collect();
                for item in extra_albums {
                    if seen.insert(json_item_identity(&item)) {
                        combined.push(item);
                    }
                }
            }
            Some(combined)
        } else {
            stored_extra.saved_albums
        };

        let (exported_audio_quality, exported_volume_norm) = if has_explicit_desktop_settings {
            (
                desktop_settings.audio_quality.clone(),
                desktop_settings.loudness_enabled,
            )
        } else {
            (
                stored_extra.audio_quality,
                stored_extra.volume_normalization,
            )
        };

        let backup = FullUserDataBackup {
            schema_version: BACKUP_SCHEMA_VERSION,
            profile,
            liked_tracks: portable_liked,
            playlists: portable_playlists,
            recent_searches: stored_extra.recent_searches,
            audio_quality: exported_audio_quality,
            crossfade_enabled: stored_extra.crossfade_enabled,
            volume_normalization: exported_volume_norm,
            wifi_only_download: stored_extra.wifi_only_download,
            data_saver: stored_extra.data_saver,
            desktop_settings: Some(desktop_settings),
            saved_albums: exported_saved_albums,
            followed_artists: stored_extra.followed_artists,
            recently_played_tracks: Some(portable_recent),
            listening_stats: stored_extra.listening_stats,
            extra_fields: stored_extra.extra_fields,
        };

        let json_bytes = serde_json::to_vec(&backup).map_err(|e| {
            StaveError::InvalidInput(format!("failed to serialize backup.json: {e}"))
        })?;
        if (json_bytes.len() as u64) > MAX_ENTRY_BYTES {
            return Err(StaveError::InvalidInput(
                "serialized backup.json exceeds maximum allowed size of 25 MiB".to_string(),
            ));
        }

        zip_writer
            .start_file(BACKUP_JSON_ENTRY, options)
            .map_err(|e| StaveError::Io(format!("failed to write backup.json entry: {e}")))?;
        zip_writer
            .write_all(&json_bytes)
            .map_err(|e| StaveError::Io(format!("failed to write backup.json payload: {e}")))?;

        let mut finished_file = zip_writer
            .finish()
            .map_err(|e| StaveError::Io(format!("failed to finalize backup ZIP: {e}")))?;
        finished_file
            .flush()
            .map_err(|e| StaveError::Io(format!("failed to flush backup ZIP: {e}")))?;
        let _ = finished_file.sync_all();
        Ok(())
    })();

    if let Err(err) = write_result {
        let _ = fs::remove_file(&tmp_path);
        return Err(err);
    }

    fs::rename(&tmp_path, output_path).map_err(|e| {
        let _ = fs::remove_file(&tmp_path);
        StaveError::Io(format!("failed to finalize backup output file: {e}"))
    })?;

    Ok(())
}

pub fn import_backup_from_path(
    library: &LibraryStore,
    input_path: &Path,
    backup_media_dir: &Path,
    mode: BackupImportMode,
) -> StaveResult<BackupImportSummary> {
    let file = File::open(input_path)
        .map_err(|e| StaveError::Io(format!("failed to open backup file: {e}")))?;
    import_backup_from_reader(library, file, backup_media_dir, mode)
}

pub fn import_backup_from_reader<R: Read + Seek>(
    library: &LibraryStore,
    mut reader: R,
    backup_media_dir: &Path,
    mode: BackupImportMode,
) -> StaveResult<BackupImportSummary> {
    let start_pos = reader
        .stream_position()
        .map_err(|e| StaveError::Io(format!("failed to read backup stream position: {e}")))?;

    let mut header = [0u8; 4];
    let mut header_read = 0usize;
    while header_read < header.len() {
        let n = reader
            .read(&mut header[header_read..])
            .map_err(|e| StaveError::Io(format!("failed to read backup magic bytes: {e}")))?;
        if n == 0 {
            break;
        }
        header_read += n;
    }

    reader
        .seek(SeekFrom::Start(start_pos))
        .map_err(|e| StaveError::Io(format!("failed to rewind backup stream: {e}")))?;

    let is_zip = header_read == 4 && header == ZIP_MAGIC;

    let (mut backup, restored_paths, restored_guard) = if is_zip {
        read_zip_backup(reader, backup_media_dir)?
    } else {
        let raw_json = read_bytes_capped(&mut reader, MAX_ENTRY_BYTES)?;
        let parsed: FullUserDataBackup = serde_json::from_slice(&raw_json)
            .map_err(|e| StaveError::InvalidInput(format!("invalid legacy backup JSON: {e}")))?;
        validate_backup_schema_version(&parsed)?;
        (parsed, HashMap::new(), RestoredMediaGuard::new())
    };

    // Keep ONLY http(s) URLs or paths freshly restored from zip://media/{avatar,playlist_covers}/...
    let raw_avatar = backup.profile.avatar_url.trim();
    backup.profile.avatar_url =
        if let Some(entry_key) = strip_prefix_ci(raw_avatar, ZIP_MARKER_PREFIX) {
            let norm_key = entry_key.replace('\\', "/");
            if norm_key.starts_with(AVATAR_DIR_PREFIX) {
                restored_paths.get(&norm_key).cloned().unwrap_or_default()
            } else {
                String::new()
            }
        } else if is_http_or_https_url(raw_avatar) {
            raw_avatar.to_string()
        } else {
            String::new()
        };

    for playlist in &mut backup.playlists {
        playlist.custom_cover_url = match playlist.custom_cover_url.as_deref().map(str::trim) {
            Some(raw_cover) if !raw_cover.is_empty() => {
                if let Some(entry_key) = strip_prefix_ci(raw_cover, ZIP_MARKER_PREFIX) {
                    let norm_key = entry_key.replace('\\', "/");
                    if norm_key.starts_with(COVERS_DIR_PREFIX) {
                        restored_paths.get(&norm_key).cloned()
                    } else {
                        None
                    }
                } else if is_http_or_https_url(raw_cover) {
                    Some(raw_cover.to_string())
                } else {
                    None
                }
            }
            _ => None,
        };
    }

    let summary_counts = apply_backup_to_library(library, &backup, mode)?;
    let media_restored_count = restored_guard.commit();

    Ok(BackupImportSummary {
        mode,
        liked_count: summary_counts.0,
        playlists_count: summary_counts.1,
        recently_played_count: summary_counts.2,
        media_restored_count,
    })
}

fn sha256_prefix_16(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut hex = String::with_capacity(16);
    for byte in &digest[..8] {
        let _ = write!(&mut hex, "{byte:02x}");
    }
    hex
}

fn stage_media_entry<R: Read>(
    reader: &mut R,
    root_dir: &Path,
    dest_dir: &Path,
    raw_tail: &str,
    fallback_name: &str,
    remaining_total_bytes: &mut u64,
    guard: &mut RestoredMediaGuard,
) -> StaveResult<String> {
    reject_if_symlink(root_dir, "backup media root")?;
    if !root_dir.exists() {
        fs::create_dir_all(root_dir)
            .map_err(|e| StaveError::Io(format!("failed to create backup media root dir: {e}")))?;
    }
    reject_if_symlink(dest_dir, "backup media directory")?;
    if !dest_dir.exists() {
        fs::create_dir_all(dest_dir)
            .map_err(|e| StaveError::Io(format!("failed to create backup media directory: {e}")))?;
    }
    let _ = ensure_inside_directory(root_dir, dest_dir)?;

    let file_name = sanitize_file_name(raw_tail, fallback_name);
    if is_windows_reserved_name(&file_name) {
        return Err(StaveError::InvalidInput(format!(
            "reserved Windows device filename in backup entry: {raw_tail}"
        )));
    }
    let bytes = read_bytes_with_budget(reader, MAX_ENTRY_BYTES, remaining_total_bytes)?;
    let hash_hex = sha256_prefix_16(&bytes);

    let mut bucket_name = hash_hex.clone();
    let (bucket_dir, canonical_final, reused) = loop {
        let candidate_dir = dest_dir.join(&bucket_name);
        reject_if_symlink(&candidate_dir, "backup media bucket dir")?;
        let dir_existed = candidate_dir.exists();
        if !dir_existed {
            fs::create_dir(&candidate_dir).map_err(|e| {
                StaveError::Io(format!("failed to create backup media bucket dir: {e}"))
            })?;
            guard.record_created_dir(candidate_dir.clone());
        }
        let final_target = candidate_dir.join(&file_name);
        let canonical = ensure_inside_directory(root_dir, &final_target)?;
        if canonical.exists() {
            if let Ok(meta) = fs::symlink_metadata(&canonical) {
                if meta.file_type().is_file() {
                    if let Ok(existing) = fs::read(&canonical) {
                        if existing == bytes {
                            break (candidate_dir, canonical, true);
                        }
                    }
                }
            }
            bucket_name = format!("{hash_hex}_{}", next_temp_suffix());
            continue;
        }
        break (candidate_dir, canonical, false);
    };

    if reused {
        guard.record_reused();
        let normalized_final =
            strip_verbatim_drive_prefix(&canonical_final.to_string_lossy()).to_string();
        return Ok(normalized_final);
    }

    let tmp_path = bucket_dir.join(format!(".{file_name}.{}.tmp", next_temp_suffix()));
    let _ = ensure_inside_directory(root_dir, &tmp_path)?;

    let mut file = File::create(&tmp_path)
        .map_err(|e| StaveError::Io(format!("failed to create staged media file: {e}")))?;
    if let Err(e) = file.write_all(&bytes) {
        drop(file);
        let _ = fs::remove_file(&tmp_path);
        return Err(StaveError::Io(format!(
            "failed to write staged media file: {e}"
        )));
    }
    if let Err(e) = file.flush() {
        drop(file);
        let _ = fs::remove_file(&tmp_path);
        return Err(StaveError::Io(format!(
            "failed to flush staged media file: {e}"
        )));
    }
    drop(file);

    fs::rename(&tmp_path, &canonical_final).map_err(|e| {
        let _ = fs::remove_file(&tmp_path);
        StaveError::Io(format!("failed to finalize restored media file: {e}"))
    })?;

    let normalized_final =
        strip_verbatim_drive_prefix(&canonical_final.to_string_lossy()).to_string();
    guard.record_created_file(canonical_final);
    Ok(normalized_final)
}

enum MediaBucket {
    Avatar,
    PlaylistCover,
}

struct ZipMediaEntrySpec {
    index: usize,
    normalized_name: String,
    tail: String,
    bucket: MediaBucket,
}

fn collect_referenced_media_keys(backup: &FullUserDataBackup) -> HashSet<String> {
    let mut keys = HashSet::new();
    let raw_avatar = backup.profile.avatar_url.trim();
    if let Some(entry_key) = strip_prefix_ci(raw_avatar, ZIP_MARKER_PREFIX) {
        let norm_key = entry_key.replace('\\', "/");
        if norm_key.starts_with(AVATAR_DIR_PREFIX) {
            keys.insert(norm_key);
        }
    }
    for playlist in &backup.playlists {
        if let Some(raw_cover) = playlist.custom_cover_url.as_deref().map(str::trim) {
            if let Some(entry_key) = strip_prefix_ci(raw_cover, ZIP_MARKER_PREFIX) {
                let norm_key = entry_key.replace('\\', "/");
                if norm_key.starts_with(COVERS_DIR_PREFIX) {
                    keys.insert(norm_key);
                }
            }
        }
    }
    keys
}

fn reject_duplicate_central_dir_entries<R: Read + Seek>(reader: &mut R) -> StaveResult<()> {
    const EOCD_SIG: [u8; 4] = [0x50, 0x4B, 0x05, 0x06];
    const CD_HEADER_SIG: [u8; 4] = [0x50, 0x4B, 0x01, 0x02];
    const MAX_EOCD_SCAN: u64 = 65_535 + 22;
    const MAX_CD_BYTES: usize = 2 * 1024 * 1024;

    let start_pos = reader
        .stream_position()
        .map_err(|e| StaveError::Io(format!("failed to read zip position: {e}")))?;
    let end_pos = reader
        .seek(SeekFrom::End(0))
        .map_err(|e| StaveError::Io(format!("failed to seek zip end: {e}")))?;
    let total_len = end_pos.saturating_sub(start_pos);
    let scan_len = total_len.min(MAX_EOCD_SCAN);
    let scan_start = end_pos.saturating_sub(scan_len);

    reader
        .seek(SeekFrom::Start(scan_start))
        .map_err(|e| StaveError::Io(format!("failed to seek zip EOCD window: {e}")))?;
    let mut tail = vec![0u8; scan_len as usize];
    reader
        .read_exact(&mut tail)
        .map_err(|e| StaveError::Io(format!("failed to read zip EOCD window: {e}")))?;

    let eocd_rel = tail
        .windows(4)
        .rposition(|w| w == EOCD_SIG)
        .filter(|&pos| pos + 22 <= tail.len());

    let result = (|| -> StaveResult<()> {
        let Some(pos) = eocd_rel else {
            return Ok(());
        };
        let entry_count = u16::from_le_bytes([tail[pos + 10], tail[pos + 11]]);
        let cd_size = u32::from_le_bytes([
            tail[pos + 12],
            tail[pos + 13],
            tail[pos + 14],
            tail[pos + 15],
        ]);
        let cd_offset = u32::from_le_bytes([
            tail[pos + 16],
            tail[pos + 17],
            tail[pos + 18],
            tail[pos + 19],
        ]);
        // Skip raw scan for ZIP64 archives; ZipArchive validates them below.
        if entry_count == u16::MAX || cd_size == u32::MAX || cd_offset == u32::MAX {
            return Ok(());
        }
        if usize::from(entry_count) > MAX_ENTRIES {
            return Err(StaveError::InvalidInput(format!(
                "backup archive rejected: too many entries (max {MAX_ENTRIES})"
            )));
        }
        let cd_size_usize = cd_size as usize;
        if cd_size_usize > MAX_CD_BYTES {
            return Ok(());
        }
        let cd_abs = start_pos.saturating_add(u64::from(cd_offset));
        if cd_abs.saturating_add(u64::from(cd_size)) > end_pos {
            return Ok(());
        }

        reader
            .seek(SeekFrom::Start(cd_abs))
            .map_err(|e| StaveError::Io(format!("failed to seek zip central directory: {e}")))?;
        let mut cd = vec![0u8; cd_size_usize];
        reader
            .read_exact(&mut cd)
            .map_err(|e| StaveError::Io(format!("failed to read zip central directory: {e}")))?;

        let mut cursor = 0usize;
        let mut seen = HashSet::new();
        for _ in 0..entry_count {
            if cursor + 46 > cd.len() || cd[cursor..cursor + 4] != CD_HEADER_SIG {
                break;
            }
            let name_len = u16::from_le_bytes([cd[cursor + 28], cd[cursor + 29]]) as usize;
            let extra_len = u16::from_le_bytes([cd[cursor + 30], cd[cursor + 31]]) as usize;
            let comment_len = u16::from_le_bytes([cd[cursor + 32], cd[cursor + 33]]) as usize;
            let name_start = cursor + 46;
            let name_end = name_start.saturating_add(name_len);
            if name_end > cd.len() {
                break;
            }
            let name = String::from_utf8_lossy(&cd[name_start..name_end]);
            let normalized = name.replace('\\', "/");
            let key = if normalized.eq_ignore_ascii_case(BACKUP_JSON_ENTRY) {
                BACKUP_JSON_ENTRY.to_string()
            } else {
                normalized.clone()
            };
            if !seen.insert(key) {
                return Err(StaveError::InvalidInput(format!(
                    "duplicate backup entry: {normalized}"
                )));
            }
            cursor = name_end
                .saturating_add(extra_len)
                .saturating_add(comment_len);
        }
        Ok(())
    })();

    reader
        .seek(SeekFrom::Start(start_pos))
        .map_err(|e| StaveError::Io(format!("failed to rewind zip stream: {e}")))?;
    result
}

fn read_zip_backup<R: Read + Seek>(
    mut reader: R,
    backup_media_dir: &Path,
) -> StaveResult<(
    FullUserDataBackup,
    HashMap<String, String>,
    RestoredMediaGuard,
)> {
    reject_duplicate_central_dir_entries(&mut reader)?;
    let mut archive = ZipArchive::new(reader)
        .map_err(|e| StaveError::InvalidInput(format!("invalid backup ZIP archive: {e}")))?;

    if archive.len() > MAX_ENTRIES {
        return Err(StaveError::InvalidInput(format!(
            "backup archive rejected: too many entries (max {MAX_ENTRIES})"
        )));
    }

    let mut backup_json_idx: Option<usize> = None;
    let mut seen_entry_names: HashSet<String> = HashSet::new();
    let mut seen_avatar_names: HashSet<String> = HashSet::new();
    let mut seen_cover_names: HashSet<String> = HashSet::new();
    let mut media_entries: Vec<ZipMediaEntrySpec> = Vec::new();
    let mut other_file_indices: Vec<usize> = Vec::new();

    for idx in 0..archive.len() {
        if idx >= MAX_ENTRIES {
            return Err(StaveError::InvalidInput(format!(
                "backup archive rejected: too many entries (max {MAX_ENTRIES})"
            )));
        }

        let entry = archive
            .by_index(idx)
            .map_err(|e| StaveError::InvalidInput(format!("failed to read ZIP entry: {e}")))?;
        let raw_name = entry.name().to_string();
        let is_dir = entry.is_dir();
        drop(entry);

        validate_safe_entry_name(&raw_name)?;
        if is_dir {
            continue;
        }

        let normalized = raw_name.replace('\\', "/");
        if !seen_entry_names.insert(normalized.clone()) {
            return Err(StaveError::InvalidInput(format!(
                "duplicate backup entry: {normalized}"
            )));
        }

        if normalized == BACKUP_JSON_ENTRY {
            backup_json_idx = Some(idx);
        } else if let Some(tail) = normalized.strip_prefix(AVATAR_DIR_PREFIX) {
            let tail = tail.to_string();
            let safe_name = sanitize_file_name(&tail, "avatar.jpg");
            if is_windows_reserved_name(&safe_name) {
                return Err(StaveError::InvalidInput(format!(
                    "reserved Windows device filename in backup entry: {normalized}"
                )));
            }
            if !seen_avatar_names.insert(safe_name.to_ascii_lowercase()) {
                return Err(StaveError::InvalidInput(format!(
                    "colliding sanitized avatar filename in backup entry: {normalized}"
                )));
            }
            media_entries.push(ZipMediaEntrySpec {
                index: idx,
                normalized_name: normalized,
                tail,
                bucket: MediaBucket::Avatar,
            });
        } else if let Some(tail) = normalized.strip_prefix(COVERS_DIR_PREFIX) {
            let tail = tail.to_string();
            let safe_name = sanitize_file_name(&tail, "cover.jpg");
            if is_windows_reserved_name(&safe_name) {
                return Err(StaveError::InvalidInput(format!(
                    "reserved Windows device filename in backup entry: {normalized}"
                )));
            }
            if !seen_cover_names.insert(safe_name.to_ascii_lowercase()) {
                return Err(StaveError::InvalidInput(format!(
                    "colliding sanitized cover filename in backup entry: {normalized}"
                )));
            }
            media_entries.push(ZipMediaEntrySpec {
                index: idx,
                normalized_name: normalized,
                tail,
                bucket: MediaBucket::PlaylistCover,
            });
        } else {
            other_file_indices.push(idx);
        }
    }

    let json_idx = backup_json_idx.ok_or_else(|| {
        StaveError::InvalidInput(format!("invalid backup ZIP: missing {BACKUP_JSON_ENTRY}"))
    })?;

    let mut remaining_total_bytes = MAX_TOTAL_ARCHIVE_BYTES;
    let raw_json = {
        let mut entry = archive
            .by_index(json_idx)
            .map_err(|e| StaveError::InvalidInput(format!("failed to read ZIP entry: {e}")))?;
        read_bytes_with_budget(&mut entry, MAX_ENTRY_BYTES, &mut remaining_total_bytes)?
    };
    let backup: FullUserDataBackup = serde_json::from_slice(&raw_json)
        .map_err(|e| StaveError::InvalidInput(format!("invalid {BACKUP_JSON_ENTRY}: {e}")))?;
    validate_backup_schema_version(&backup)?;

    let referenced_keys = collect_referenced_media_keys(&backup);
    let avatars_dir = backup_media_dir.join("avatars");
    let covers_dir = backup_media_dir.join("playlist_covers");
    let mut restored_paths: HashMap<String, String> = HashMap::new();
    let mut guard = RestoredMediaGuard::new();

    for spec in media_entries {
        let mut entry = archive
            .by_index(spec.index)
            .map_err(|e| StaveError::InvalidInput(format!("failed to read ZIP entry: {e}")))?;
        if referenced_keys.contains(&spec.normalized_name) {
            let (dest_dir, fallback_name) = match spec.bucket {
                MediaBucket::Avatar => (&avatars_dir, "avatar.jpg"),
                MediaBucket::PlaylistCover => (&covers_dir, "cover.jpg"),
            };
            let path_str = stage_media_entry(
                &mut entry,
                backup_media_dir,
                dest_dir,
                &spec.tail,
                fallback_name,
                &mut remaining_total_bytes,
                &mut guard,
            )?;
            restored_paths.insert(spec.normalized_name, path_str);
        } else {
            verify_unreferenced_entry_within_budget(
                &mut entry,
                MAX_ENTRY_BYTES,
                &mut remaining_total_bytes,
            )?;
        }
    }

    for idx in other_file_indices {
        let mut entry = archive
            .by_index(idx)
            .map_err(|e| StaveError::InvalidInput(format!("failed to read ZIP entry: {e}")))?;
        verify_unreferenced_entry_within_budget(
            &mut entry,
            MAX_ENTRY_BYTES,
            &mut remaining_total_bytes,
        )?;
    }

    Ok((backup, restored_paths, guard))
}

struct ExistingPlaylistMeta {
    title: String,
    description: String,
    cover_url: String,
    custom_cover_url: Option<String>,
    is_public: bool,
    featured_artists: String,
    updated_at: i64,
}

fn apply_backup_to_library(
    library: &LibraryStore,
    backup: &FullUserDataBackup,
    mode: BackupImportMode,
) -> StaveResult<(usize, usize, usize)> {
    let now = library.next_timestamp_ms();
    let incoming_extra = StoredBackupExtra::from_backup(backup);

    library.with_immediate_tx(|tx| {
        let replace_extras = mode == BackupImportMode::ReplaceAll;

        if mode == BackupImportMode::ReplaceAll {
            // Atomically clear non-local library inside the same transaction while
            // strictly preserving local_folders, local_files_index, and tracks WHERE is_local = 1.
            tx.execute_batch(
                "DELETE FROM liked_tracks;
                 DELETE FROM playlist_tracks;
                 DELETE FROM playlists;
                 DELETE FROM saved_albums;
                 DELETE FROM recently_played;
                 DELETE FROM tracks WHERE is_local = 0;",
            )
            .map_err(db_err)?;
        }

        // 0. Saved albums -> normalized table (preserving unparseable fallback values in extra)
        let mut incoming_extra = incoming_extra;
        if let Some(raw_albums) = &backup.saved_albums {
            let unparseable = upsert_saved_albums_conn(tx, raw_albums, now, replace_extras)?;
            if unparseable.is_empty() {
                incoming_extra.saved_albums = if raw_albums.is_empty() {
                    Some(Vec::new())
                } else {
                    None
                };
            } else {
                incoming_extra.saved_albums = Some(unparseable);
            }
        }

        // 1. Liked tracks
        let mut seen_liked = HashSet::new();
        let unique_liked: Vec<&BackupTrack> = backup
            .liked_tracks
            .iter()
            .filter(|t| {
                let tid = t.id.trim();
                !tid.is_empty() && seen_liked.insert(tid)
            })
            .collect();
        let liked_len = unique_liked.len();
        for (idx, track) in unique_liked.iter().enumerate() {
            upsert_backup_track_conn(tx, track, now, replace_extras)?;
            let ts = now.saturating_sub(i64::try_from(idx).unwrap_or(0));
            tx.execute(
                "INSERT OR IGNORE INTO liked_tracks (track_id, liked_at) VALUES (?1, ?2)",
                params![track.id.trim(), ts],
            )
            .map_err(db_err)?;
        }

        // 2. Playlists + playlist extra metadata
        let mut playlist_extras_map: BTreeMap<String, BTreeMap<String, Value>> = if replace_extras {
            BTreeMap::new()
        } else {
            load_kv_conn(tx, ANDROID_PLAYLIST_EXTRAS_KEY)?
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or_default()
        };

        let mut imported_playlist_ids = HashSet::new();
        for playlist in &backup.playlists {
            let playlist_id = playlist.id.trim();
            if playlist_id.is_empty() {
                continue;
            }
            imported_playlist_ids.insert(playlist_id.to_string());

            let existing_meta: Option<ExistingPlaylistMeta> = tx
                .query_row(
                    "SELECT title, description, cover_url, custom_cover_url, is_public, featured_artists, updated_at
                     FROM playlists
                     WHERE id = ?1",
                    [playlist_id],
                    |row| {
                        let is_pub: i64 = row.get(4)?;
                        Ok(ExistingPlaylistMeta {
                            title: row.get(0)?,
                            description: row.get(1)?,
                            cover_url: row.get(2)?,
                            custom_cover_url: row.get(3)?,
                            is_public: is_pub != 0,
                            featured_artists: row.get(5)?,
                            updated_at: row.get(6)?,
                        })
                    },
                )
                .optional()
                .map_err(db_err)?;

            let mut existing_track_ids = HashSet::new();
            let mut next_pos: i64 = 0;
            let playlist_incoming_newer = existing_meta
                .as_ref()
                .is_none_or(|old| playlist.updated_at > old.updated_at);

            if let Some(old) = existing_meta {
                let incoming_newer = playlist_incoming_newer;
                let title = if !playlist.title.trim().is_empty()
                    && (old.title.trim().is_empty() || incoming_newer)
                {
                    playlist.title.as_str()
                } else {
                    old.title.as_str()
                };
                let desc = if !playlist.description.trim().is_empty()
                    && (old.description.trim().is_empty() || incoming_newer)
                {
                    playlist.description.as_str()
                } else {
                    old.description.as_str()
                };
                let cover = if !playlist.cover_url.trim().is_empty()
                    && (old.cover_url.trim().is_empty() || incoming_newer)
                {
                    playlist.cover_url.as_str()
                } else {
                    old.cover_url.as_str()
                };
                let incoming_custom = playlist
                    .custom_cover_url
                    .as_deref()
                    .filter(|s| !s.trim().is_empty());
                let old_custom_ref = old
                    .custom_cover_url
                    .as_deref()
                    .filter(|s| !s.trim().is_empty());
                let custom_cover = match (old_custom_ref, incoming_custom) {
                    (None, Some(new_c)) => Some(new_c),
                    (Some(_), Some(new_c)) if incoming_newer => Some(new_c),
                    (Some(old_c), _) => Some(old_c),
                    (None, None) => None,
                };
                let is_public = if incoming_newer {
                    playlist.is_public
                } else {
                    old.is_public
                };
                let feat = if !playlist.featured_artists.trim().is_empty()
                    && (old.featured_artists.trim().is_empty() || incoming_newer)
                {
                    playlist.featured_artists.as_str()
                } else {
                    old.featured_artists.as_str()
                };
                let updated_at = old.updated_at.max(playlist.updated_at);

                tx.execute(
                    "UPDATE playlists
                     SET title = ?1, description = ?2, cover_url = ?3, custom_cover_url = ?4,
                         is_public = ?5, featured_artists = ?6, updated_at = ?7
                     WHERE id = ?8",
                    params![
                        title,
                        desc,
                        cover,
                        custom_cover,
                        i64::from(is_public),
                        feat,
                        updated_at,
                        playlist_id,
                    ],
                )
                .map_err(db_err)?;

                let mut stmt = tx
                    .prepare(
                        "SELECT track_id, position FROM playlist_tracks WHERE playlist_id = ?1",
                    )
                    .map_err(db_err)?;
                let rows = stmt
                    .query_map([playlist_id], |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)))
                    .map_err(db_err)?;
                for row in rows {
                    let (tid, pos) = row.map_err(db_err)?;
                    existing_track_ids.insert(tid);
                    next_pos = next_pos.max(pos.saturating_add(1));
                }
            } else {
                let updated_at = if playlist.updated_at > 0 {
                    playlist.updated_at
                } else {
                    now
                };
                tx.execute(
                    "INSERT INTO playlists (
                        id, title, description, cover_url, custom_cover_url,
                        is_public, featured_artists, updated_at
                    ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                    params![
                        playlist_id,
                        playlist.title,
                        playlist.description,
                        playlist.cover_url,
                        playlist.custom_cover_url,
                        i64::from(playlist.is_public),
                        playlist.featured_artists,
                        updated_at,
                    ],
                )
                .map_err(db_err)?;
            }

            for track in &playlist.tracks {
                let track_id = track.id.trim();
                if track_id.is_empty() {
                    continue;
                }
                upsert_backup_track_conn(tx, track, now, replace_extras)?;
                if existing_track_ids.insert(track_id.to_string()) {
                    tx.execute(
                        "INSERT INTO playlist_tracks (playlist_id, track_id, position, added_at)
                         VALUES (?1, ?2, ?3, ?4)",
                        params![playlist_id, track_id, next_pos, now],
                    )
                    .map_err(db_err)?;
                    next_pos = next_pos.saturating_add(1);
                }
            }

            if !playlist.extra_fields.is_empty() {
                let entry = playlist_extras_map
                    .entry(playlist_id.to_string())
                    .or_default();
                for (k, v) in &playlist.extra_fields {
                    let should_take = match entry.get(k) {
                        None => !v.is_null(),
                        Some(old_v) => {
                            !v.is_null() && (old_v.is_null() || playlist_incoming_newer)
                        }
                    };
                    if should_take {
                        entry.insert(k.clone(), v.clone());
                    }
                }
            }
        }

        // 3. Recently played tracks (union deduped preserving newest-first order, capped at 200)
        let incoming_recent: &[BackupTrack] = backup
            .recently_played_tracks
            .as_deref()
            .unwrap_or(&[]);
        let mut seen_incoming_recent = HashSet::new();
        let unique_incoming_recent: Vec<&BackupTrack> = incoming_recent
            .iter()
            .filter(|t| {
                let tid = t.id.trim();
                !tid.is_empty() && seen_incoming_recent.insert(tid)
            })
            .collect();
        let recent_count = unique_incoming_recent.len().min(RECENTLY_PLAYED_LIMIT);

        for track in &unique_incoming_recent {
            upsert_backup_track_conn(tx, track, now, replace_extras)?;
        }

        if mode == BackupImportMode::ReplaceAll {
            let capped: Vec<&BackupTrack> = unique_incoming_recent
                .into_iter()
                .take(RECENTLY_PLAYED_LIMIT)
                .collect();
            for (idx, track) in capped.iter().enumerate() {
                let played_at = now.saturating_sub(i64::try_from(idx).unwrap_or(0));
                tx.execute(
                    "INSERT INTO recently_played (track_id, played_at) VALUES (?1, ?2)",
                    params![track.id.trim(), played_at],
                )
                .map_err(db_err)?;
            }
        } else if !unique_incoming_recent.is_empty() {
            let mut stmt = tx
                .prepare(
                    "SELECT track_id FROM recently_played ORDER BY played_at DESC, track_id ASC",
                )
                .map_err(db_err)?;
            let existing_recent: Vec<String> = stmt
                .query_map([], |r| r.get(0))
                .map_err(db_err)?
                .collect::<Result<Vec<_>, _>>()
                .map_err(db_err)?;
            drop(stmt);

            let mut seen = HashSet::new();
            let mut merged_ids = Vec::with_capacity(RECENTLY_PLAYED_LIMIT);
            for tid in existing_recent
                .into_iter()
                .chain(
                    unique_incoming_recent
                        .into_iter()
                        .map(|t| t.id.trim().to_string()),
                )
            {
                if seen.insert(tid.clone()) {
                    merged_ids.push(tid);
                    if merged_ids.len() >= RECENTLY_PLAYED_LIMIT {
                        break;
                    }
                }
            }

            tx.execute("DELETE FROM recently_played", [])
                .map_err(db_err)?;
            for (idx, tid) in merged_ids.iter().enumerate() {
                let played_at = now.saturating_sub(i64::try_from(idx).unwrap_or(0));
                tx.execute(
                    "INSERT INTO recently_played (track_id, played_at) VALUES (?1, ?2)",
                    params![tid, played_at],
                )
                .map_err(db_err)?;
            }
        }

        // 4. Preserve / merge Android backup metadata in kv_meta
        let final_extra = match mode {
            BackupImportMode::ReplaceAll => incoming_extra,
            BackupImportMode::Merge => {
                if let Some(existing_raw) = load_kv_conn(tx, ANDROID_BACKUP_EXTRA_KEY)? {
                    if let Ok(existing_extra) = serde_json::from_str::<StoredBackupExtra>(&existing_raw) {
                        merge_stored_extra(&existing_extra, &incoming_extra)
                    } else {
                        incoming_extra
                    }
                } else {
                    incoming_extra
                }
            }
        };

        let extra_json = serde_json::to_string(&final_extra).map_err(|e| {
            StaveError::InvalidInput(format!("failed to serialize backup metadata: {e}"))
        })?;
        save_kv_conn(tx, ANDROID_BACKUP_EXTRA_KEY, &extra_json, now)?;

        let pl_extras_json = serde_json::to_string(&playlist_extras_map).map_err(|e| {
            StaveError::InvalidInput(format!("failed to serialize playlist extras: {e}"))
        })?;
        save_kv_conn(tx, ANDROID_PLAYLIST_EXTRAS_KEY, &pl_extras_json, now)?;

        if let Some(ref incoming_ds) = backup.desktop_settings {
            LibraryStore::save_desktop_settings_conn(tx, incoming_ds, now)?;
        }

        Ok((liked_len, imported_playlist_ids.len(), recent_count))
    })
}

// --- CSV / TSV / Semicolon / TXT / M3U / M3U8 Importer ---

pub fn parse_playlist_import_text(text: &str, max_items: usize) -> Vec<PlaylistFileTrack> {
    if text.trim().is_empty() || max_items == 0 {
        return Vec::new();
    }

    let cleaned = text.strip_prefix('\u{FEFF}').unwrap_or(text);
    let lines: Vec<&str> = cleaned
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty())
        .collect();
    if lines.is_empty() {
        return Vec::new();
    }

    if is_m3u_playlist(&lines) {
        return parse_m3u_lines(&lines, max_items);
    }

    let first_line = lines[0];
    let Some(delimiter) = detect_delimiter(first_line) else {
        return lines
            .into_iter()
            .take(max_items)
            .filter_map(parse_plain_track)
            .collect();
    };

    let first_row = parse_delimited_line(first_line, delimiter);
    let normalized_headers: Vec<String> = first_row.iter().map(|s| normalize_header(s)).collect();

    let title_idx = normalized_headers
        .iter()
        .position(|h| matches_any(h, TITLE_HEADERS));
    let artist_idx = normalized_headers
        .iter()
        .position(|h| matches_any(h, ARTIST_HEADERS));
    let album_idx = normalized_headers
        .iter()
        .position(|h| matches_any(h, ALBUM_HEADERS));
    let isrc_idx = normalized_headers
        .iter()
        .position(|h| matches_any(h, ISRC_HEADERS));
    let tidal_idx = normalized_headers
        .iter()
        .position(|h| matches_any(h, TIDAL_ID_HEADERS));
    let duration_idx = normalized_headers
        .iter()
        .position(|h| matches_any(h, DURATION_HEADERS));

    let has_header = title_idx.is_some()
        || artist_idx.is_some()
        || album_idx.is_some()
        || isrc_idx.is_some()
        || tidal_idx.is_some()
        || duration_idx.is_some();

    let data_lines = if has_header { &lines[1..] } else { &lines[..] };
    let mut out = Vec::new();

    for line in data_lines {
        if out.len() >= max_items {
            break;
        }
        let cells = parse_delimited_line(line, delimiter);
        if !has_header {
            if cells.len() >= 2 {
                let title = cells[0].trim();
                if !title.is_empty() {
                    out.push(PlaylistFileTrack {
                        title: title.to_string(),
                        artist: cells[1].trim().to_string(),
                        album: cells
                            .get(2)
                            .map(|s| s.trim().to_string())
                            .unwrap_or_default(),
                        isrc: String::new(),
                        tidal_id: String::new(),
                        duration_seconds: 0,
                    });
                }
            } else if let Some(track) = parse_plain_track(line) {
                out.push(track);
            }
        } else {
            let get_cell = |idx: Option<usize>| -> String {
                idx.and_then(|i| cells.get(i))
                    .map(|s| s.trim().to_string())
                    .unwrap_or_default()
            };
            let title = get_cell(title_idx);
            if title.is_empty() {
                continue;
            }
            let duration_raw = get_cell(duration_idx);
            let is_ms_column = duration_idx
                .and_then(|i| normalized_headers.get(i))
                .is_some_and(|h| matches!(h.as_str(), "durationms" | "trackdurationms"));
            out.push(PlaylistFileTrack {
                title,
                artist: get_cell(artist_idx),
                album: get_cell(album_idx),
                isrc: get_cell(isrc_idx),
                tidal_id: get_cell(tidal_idx),
                duration_seconds: parse_duration_seconds_with_hint(&duration_raw, is_ms_column),
            });
        }
    }

    out
}

fn is_m3u_playlist(lines: &[&str]) -> bool {
    lines
        .iter()
        .any(|l| starts_with_prefix_ci(l, "#EXTM3U") || starts_with_prefix_ci(l, "#EXTINF:"))
}

fn parse_m3u_lines(lines: &[&str], max_items: usize) -> Vec<PlaylistFileTrack> {
    let mut out = Vec::new();
    let mut extinf_consumed_next_uri = false;
    let mut pending_duration: Option<i32> = None;

    for line in lines {
        if out.len() >= max_items {
            break;
        }
        if let Some(rest) = strip_prefix_ci(line, "#EXTINF:") {
            let (duration_raw, display) = match rest.split_once(',') {
                Some((d, t)) => (d.trim(), t.trim()),
                None => (rest.trim(), ""),
            };
            let duration_seconds = parse_duration_seconds(duration_raw);
            if let Some(mut track) = parse_plain_track(display) {
                track.duration_seconds = duration_seconds;
                out.push(track);
                extinf_consumed_next_uri = true;
                pending_duration = None;
            } else {
                extinf_consumed_next_uri = false;
                pending_duration = Some(duration_seconds);
            }
        } else if line.starts_with('#') {
            continue;
        } else if extinf_consumed_next_uri {
            extinf_consumed_next_uri = false;
            pending_duration = None;
        } else {
            let stem = extract_media_stem(line);
            if let Some(mut track) = parse_plain_track(&stem) {
                if let Some(dur) = pending_duration.take() {
                    track.duration_seconds = dur;
                }
                out.push(track);
            } else {
                pending_duration = None;
            }
        }
    }

    out
}

fn extract_media_stem(line: &str) -> String {
    let no_query = line.split('?').next().unwrap_or(line);
    let no_frag = no_query.split('#').next().unwrap_or(no_query);
    let filename = no_frag.rsplit(['/', '\\']).next().unwrap_or(no_frag).trim();
    if let Some((stem, ext)) = filename.rsplit_once('.') {
        if !stem.trim().is_empty() && AUDIO_EXTENSIONS.contains(&ext.to_ascii_lowercase().as_str())
        {
            return stem.trim().to_string();
        }
    }
    filename.to_string()
}

fn parse_plain_track(line: &str) -> Option<PlaylistFileTrack> {
    let trimmed = line.trim();
    if trimmed.is_empty() {
        return None;
    }
    let separators = [" - ", " – ", " — ", " | ", "\t"];
    for sep in separators {
        if let Some((artist, title)) = trimmed.split_once(sep) {
            let title = title.trim();
            if !title.is_empty() {
                return Some(PlaylistFileTrack {
                    title: title.to_string(),
                    artist: artist.trim().to_string(),
                    album: String::new(),
                    isrc: String::new(),
                    tidal_id: String::new(),
                    duration_seconds: 0,
                });
            }
            return None;
        }
    }
    Some(PlaylistFileTrack {
        title: trimmed.to_string(),
        artist: String::new(),
        album: String::new(),
        isrc: String::new(),
        tidal_id: String::new(),
        duration_seconds: 0,
    })
}

fn detect_delimiter(line: &str) -> Option<char> {
    let mut best_delim: Option<char> = None;
    let mut best_count = 0usize;
    for delim in [';', '\t', ','] {
        let count = count_outside_quotes(line, delim);
        if count > best_count {
            best_count = count;
            best_delim = Some(delim);
        }
    }
    best_delim
}

fn count_outside_quotes(line: &str, delimiter: char) -> usize {
    let mut quoted = false;
    let mut count = 0usize;
    for ch in line.chars() {
        if ch == '"' {
            quoted = !quoted;
        } else if ch == delimiter && !quoted {
            count += 1;
        }
    }
    count
}

fn parse_delimited_line(line: &str, delimiter: char) -> Vec<String> {
    let mut cells = Vec::new();
    let mut current = String::new();
    let mut quoted = false;
    let mut chars = line.chars().peekable();

    while let Some(ch) = chars.next() {
        if ch == '"' && quoted && chars.peek() == Some(&'"') {
            current.push('"');
            let _ = chars.next();
        } else if ch == '"' {
            quoted = !quoted;
        } else if ch == delimiter && !quoted {
            cells.push(std::mem::take(&mut current));
        } else {
            current.push(ch);
        }
    }
    cells.push(current);
    cells
}

fn normalize_header(value: &str) -> String {
    value
        .chars()
        .filter(|c| c.is_alphanumeric())
        .flat_map(char::to_lowercase)
        .collect()
}

fn matches_any(header: &str, candidates: &[&str]) -> bool {
    candidates.contains(&header)
}

const TITLE_HEADERS: &[&str] = &[
    "title",
    "track",
    "tracktitle",
    "trackname",
    "song",
    "songtitle",
    "name",
    "titolo",
    "brano",
];
const ARTIST_HEADERS: &[&str] = &[
    "artist",
    "artists",
    "artistname",
    "performer",
    "interprete",
    "artista",
];
const ALBUM_HEADERS: &[&str] = &["album", "albumtitle", "albumname", "release", "disco"];
const ISRC_HEADERS: &[&str] = &["isrc"];
const TIDAL_ID_HEADERS: &[&str] = &["tidalid", "tidaltrackid"];
const DURATION_HEADERS: &[&str] = &[
    "duration",
    "durationms",
    "trackdurationms",
    "durationsec",
    "durationseconds",
    "length",
    "tracklength",
    "time",
    "durata",
    "tempo",
];

fn parse_duration_seconds(raw: &str) -> i32 {
    parse_duration_seconds_with_hint(raw, false)
}

fn parse_duration_seconds_with_hint(raw: &str, is_ms_column: bool) -> i32 {
    let clean = raw.trim();
    if clean.is_empty() {
        return 0;
    }
    if clean.contains(':') {
        let parts: Option<Vec<i64>> = clean
            .split(':')
            .map(|p| p.trim().parse::<i64>().ok())
            .collect();
        let secs = match parts.as_deref() {
            Some([mm, ss]) if *mm >= 0 && (0..60).contains(ss) => {
                mm.saturating_mul(60).saturating_add(*ss)
            }
            Some([hh, mm, ss]) if *hh >= 0 && (0..60).contains(mm) && (0..60).contains(ss) => hh
                .saturating_mul(3600)
                .saturating_add(mm.saturating_mul(60))
                .saturating_add(*ss),
            _ => 0,
        };
        return secs.clamp(0, i64::from(i32::MAX)) as i32;
    }
    let Ok(num_f) = clean.parse::<f64>() else {
        return 0;
    };
    if !num_f.is_finite() || num_f <= 0.0 {
        return 0;
    }
    let capped = num_f.min(i64::MAX as f64);
    let secs = if is_ms_column || capped > 86_400.0 {
        (capped / 1000.0).round()
    } else {
        capped.round()
    };
    (secs.clamp(0.0, i32::MAX as f64)) as i32
}

// --- Catalog Enrichment ---

fn normalize_match_text(raw: &str) -> String {
    crate::stream::fold_unicode_for_matching(raw)
}

pub(crate) fn compute_fallback_track_id(title: &str, artist: &str) -> String {
    let key = format!(
        "{}|{}",
        normalize_match_text(title),
        normalize_match_text(artist)
    );
    let digest = Sha256::digest(key.as_bytes());
    let mut id = String::with_capacity("imported_".len() + 16);
    id.push_str("imported_");
    for byte in &digest[..8] {
        let _ = write!(&mut id, "{byte:02x}");
    }
    id
}

pub(crate) fn pick_best_catalog_match(file_track: &PlaylistFileTrack, candidates: &[Track]) -> Option<Track> {
    if candidates.is_empty() {
        return None;
    }
    let target_title = normalize_match_text(&file_track.title);
    let target_artist = normalize_match_text(&file_track.artist);
    if target_title.is_empty() {
        return None;
    }

    let artist_compatible = |cand_artist: &str| -> bool {
        target_artist.is_empty()
            || (!cand_artist.is_empty()
                && (cand_artist == target_artist
                    || cand_artist.contains(&target_artist)
                    || target_artist.contains(cand_artist)))
    };

    // 1. Exact folded title & compatible artist match.
    if let Some(best) = candidates.iter().find(|cand| {
        let cand_title = normalize_match_text(&cand.title);
        let cand_artist = normalize_match_text(&cand.artist);
        cand_title == target_title && artist_compatible(&cand_artist)
    }) {
        return Some(best.clone());
    }

    // 2. Fallback: candidate within ±10s that also matches the title and artist.
    if file_track.duration_seconds > 0 {
        if let Some(best) = candidates.iter().find(|cand| {
            let cand_artist = normalize_match_text(&cand.artist);
            !cand.title.trim().is_empty()
                && cand.duration_seconds > 0
                && (cand.duration_seconds - file_track.duration_seconds).abs()
                    <= DURATION_MATCH_TOLERANCE_SECS
                && crate::stream::is_candidate_title_match(&file_track.title, Some(&cand.title))
                && artist_compatible(&cand_artist)
        }) {
            return Some(best.clone());
        }
    }

    None
}

fn build_fallback_track(file_track: &PlaylistFileTrack) -> Track {
    Track {
        id: compute_fallback_track_id(&file_track.title, &file_track.artist),
        title: file_track.title.clone(),
        artist: file_track.artist.clone(),
        album: file_track.album.clone(),
        cover_url: String::new(),
        duration_seconds: file_track.duration_seconds,
        is_liked: false,
        stream_url: None,
        album_id: None,
        artist_id: None,
        added_at: now_unix_ms(),
    }
}

pub async fn enrich_and_import_playlist(
    library: &LibraryStore,
    catalog: &CatalogClient,
    playlist_title: &str,
    text: &str,
) -> StaveResult<PlaylistImportSummary> {
    let trimmed_title = playlist_title.trim();
    if trimmed_title.is_empty() {
        return Err(StaveError::InvalidInput(
            "playlist title cannot be blank".to_string(),
        ));
    }

    let parsed = parse_playlist_import_text(text, MAX_IMPORT_TRACKS);
    let total_parsed = parsed.len();

    let semaphore = Arc::new(Semaphore::new(ENRICH_CONCURRENCY));
    let mut join_set = JoinSet::new();

    for (idx, file_track) in parsed.into_iter().enumerate() {
        let sem = Arc::clone(&semaphore);
        let client = catalog.clone();
        join_set.spawn(async move {
            let _permit = sem.acquire_owned().await;
            let query = if file_track.artist.trim().is_empty() {
                file_track.title.clone()
            } else {
                format!("{} {}", file_track.artist, file_track.title)
            };
            let matched = match client.search_tracks(&query, ENRICH_SEARCH_LIMIT).await {
                Ok(results) => pick_best_catalog_match(&file_track, &results),
                Err(_) => None,
            };
            match matched {
                Some(track) => (idx, track, true),
                None => (idx, build_fallback_track(&file_track), false),
            }
        });
    }

    let mut resolved = Vec::with_capacity(total_parsed);
    while let Some(res) = join_set.join_next().await {
        if let Ok(item) = res {
            resolved.push(item);
        }
    }
    resolved.sort_by_key(|(idx, _, _)| *idx);

    let ordered: Vec<(Track, bool)> = resolved
        .into_iter()
        .map(|(_, track, is_matched)| (track, is_matched))
        .collect();
    let (playlist, matched_catalog, fallback_imported) =
        library.create_playlist_with_tracks_atomic(trimmed_title, "", &ordered)?;

    Ok(PlaylistImportSummary {
        playlist_id: playlist.id,
        title: trimmed_title.to_string(),
        total_parsed,
        matched_catalog,
        fallback_imported,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    use serde_json::json;

    use crate::catalog::CatalogConfig;
    use crate::diagnostics::DiagnosticsBuffer;
    use crate::library::LocalFileRecord;
    use crate::test_support::{MockResponse, TestHttpServer};

    struct TempDirGuard {
        path: PathBuf,
    }

    impl TempDirGuard {
        fn new(prefix: &str) -> Self {
            let path = std::env::temp_dir()
                .join(format!("stave_backup_test_{prefix}_{}", next_temp_suffix()));
            let _ = fs::remove_dir_all(&path);
            fs::create_dir_all(&path).expect("create temp dir");
            Self { path }
        }
    }

    impl Drop for TempDirGuard {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    fn build_zip_bytes(entries: Vec<(&str, Vec<u8>)>) -> Vec<u8> {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = ZipWriter::new(&mut cursor);
            let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
            for (name, data) in entries {
                writer.start_file(name, opts).expect("start zip entry");
                writer.write_all(&data).expect("write zip entry");
            }
            writer.finish().expect("finish zip");
        }
        cursor.into_inner()
    }

    fn read_zip_entries(path: &Path) -> HashMap<String, Vec<u8>> {
        let file = File::open(path).expect("open zip file");
        let mut archive = ZipArchive::new(file).expect("open zip archive");
        let mut out = HashMap::new();
        for i in 0..archive.len() {
            let mut entry = archive.by_index(i).expect("read entry");
            let mut buf = Vec::new();
            entry.read_to_end(&mut buf).expect("read entry bytes");
            out.insert(entry.name().to_string(), buf);
        }
        out
    }

    fn make_track(id: &str, title: &str, artist: &str) -> Track {
        Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            album: format!("Album {id}"),
            cover_url: format!("https://example.com/{id}.jpg"),
            duration_seconds: 180,
            is_liked: false,
            stream_url: None,
            album_id: Some(format!("alb_{id}")),
            artist_id: Some(format!("art_{id}")),
            added_at: 1_700_000_000_000,
        }
    }

    #[test]
    fn test_backup_zip_lossless_android_roundtrip() {
        let dir = TempDirGuard::new("roundtrip");
        let media_in = dir.path.join("media_in");
        let export_zip = dir.path.join("exported.zip");
        let lib = LibraryStore::open_in_memory().expect("open db");

        let avatar_bytes = b"\x89PNG\r\n\x1a\nFAKE_AVATAR_BYTES_0123456789".to_vec();
        let cover_bytes = b"\xff\xd8\xff\xe0FAKE_PLAYLIST_COVER_BYTES_98765".to_vec();

        let android_backup = json!({
            "profile": {
                "id": "u1",
                "name": "Luca",
                "avatarUrl": "zip://media/avatar/u1.png",
                "plan": "Stave Pro",
                "bio": "Audio enthusiast",
                "profileFutureFlag": true
            },
            "likedTracks": [
                {
                    "id": "dz_101",
                    "title": "Notte Bianca",
                    "artist": "Stave Band",
                    "album": "Obsidian",
                    "coverUrl": "https://cdn.example/101.jpg",
                    "durationSeconds": 212,
                    "isLiked": true,
                    "streamUrl": null,
                    "albumId": "alb_101",
                    "artistId": "art_101",
                    "addedAt": 1700000100000i64,
                    "lyrics": [
                        { "timestampSeconds": 10, "timestampMs": 10500, "text": "Ciao mondo" }
                    ]
                }
            ],
            "playlists": [
                {
                    "id": "pl1",
                    "title": "Serata",
                    "description": "Chill vibes",
                    "coverUrl": "https://cdn.example/pl1.jpg",
                    "trackCount": 1,
                    "tracks": [
                        {
                            "id": "dz_101",
                            "title": "Notte Bianca",
                            "artist": "Stave Band",
                            "album": "Obsidian",
                            "coverUrl": "https://cdn.example/101.jpg",
                            "durationSeconds": 212,
                            "isLiked": true,
                            "streamUrl": null,
                            "lyrics": [
                                { "timestampSeconds": 10, "timestampMs": 10500, "text": "Ciao mondo" }
                            ]
                        }
                    ],
                    "customCoverUrl": "zip://media/playlist_covers/cover_pl1.jpg",
                    "isPublic": false,
                    "featuredArtists": "Stave Band",
                    "updatedAt": 1700000200000i64,
                    "playlistFutureNote": "keep-me"
                }
            ],
            "recentSearches": ["daft punk", "notte bianca"],
            "audioQuality": "LOSSLESS",
            "crossfadeEnabled": true,
            "volumeNormalization": true,
            "wifiOnlyDownload": false,
            "dataSaver": true,
            "savedAlbums": [
                {
                    "id": "alb_9",
                    "title": "Random Access",
                    "artist": "Daft Punk",
                    "coverUrl": "https://cdn.example/alb9.jpg",
                    "releaseYear": "2013",
                    "recordType": "album",
                    "tracks": []
                }
            ],
            "followedArtists": [
                {
                    "id": "art_9",
                    "name": "Daft Punk",
                    "imageUrl": "https://cdn.example/art9.jpg",
                    "monthlyListeners": "25M",
                    "fanCount": 9000000
                }
            ],
            "recentlyPlayedTracks": [
                {
                    "id": "dz_101",
                    "title": "Notte Bianca",
                    "artist": "Stave Band",
                    "album": "Obsidian",
                    "coverUrl": "https://cdn.example/101.jpg",
                    "durationSeconds": 212,
                    "streamUrl": null,
                    "lyrics": [
                        { "timestampSeconds": 10, "timestampMs": 10500, "text": "Ciao mondo" }
                    ]
                }
            ],
            "listeningStats": {
                "totalMinutes": 1337,
                "topGenre": "Electronic"
            },
            "futureAndroidField": { "v": 42 }
        });

        let zip_bytes = build_zip_bytes(vec![
            (
                BACKUP_JSON_ENTRY,
                serde_json::to_vec(&android_backup).expect("serialize backup"),
            ),
            ("media/avatar/u1.png", avatar_bytes.clone()),
            ("media/playlist_covers/cover_pl1.jpg", cover_bytes.clone()),
        ]);

        let summary = import_backup_from_reader(
            &lib,
            Cursor::new(zip_bytes),
            &media_in,
            BackupImportMode::Merge,
        )
        .expect("import android zip");
        assert_eq!(summary.mode, BackupImportMode::Merge);
        assert_eq!(summary.liked_count, 1);
        assert_eq!(summary.playlists_count, 1);
        assert_eq!(summary.recently_played_count, 1);
        assert_eq!(summary.media_restored_count, 2);

        let cover_path = lib
            .resolve_playlist_cover_path("pl1")
            .expect("resolve cover")
            .expect("cover path present");
        assert_eq!(
            fs::read(&cover_path).expect("read restored cover"),
            cover_bytes
        );

        export_backup_to_zip(&lib, &export_zip, &media_in).expect("export zip");
        let exported_entries = read_zip_entries(&export_zip);
        let exported_json: Value = serde_json::from_slice(
            exported_entries
                .get(BACKUP_JSON_ENTRY)
                .expect("exported backup.json"),
        )
        .expect("parse exported backup.json");

        assert_eq!(exported_json["profile"]["id"], "u1");
        assert_eq!(exported_json["profile"]["name"], "Luca");
        assert_eq!(exported_json["profile"]["plan"], "Stave Pro");
        assert_eq!(exported_json["profile"]["bio"], "Audio enthusiast");
        assert_eq!(exported_json["profile"]["profileFutureFlag"], true);
        assert_eq!(
            exported_json["profile"]["avatarUrl"],
            "zip://media/avatar/u1.png"
        );
        assert_eq!(
            exported_entries.get("media/avatar/u1.png"),
            Some(&avatar_bytes)
        );

        assert_eq!(
            exported_json["playlists"][0]["customCoverUrl"],
            "zip://media/playlist_covers/cover_pl1.jpg"
        );
        assert_eq!(exported_json["playlists"][0]["isPublic"], false);
        assert_eq!(
            exported_json["playlists"][0]["playlistFutureNote"],
            "keep-me"
        );
        assert_eq!(
            exported_json["playlists"][0]["tracks"][0]["lyrics"],
            android_backup["playlists"][0]["tracks"][0]["lyrics"]
        );
        assert_eq!(
            exported_entries.get("media/playlist_covers/cover_pl1.jpg"),
            Some(&cover_bytes)
        );

        assert_eq!(
            exported_json["likedTracks"][0]["lyrics"],
            android_backup["likedTracks"][0]["lyrics"]
        );
        assert_eq!(
            exported_json["recentlyPlayedTracks"][0]["lyrics"],
            android_backup["recentlyPlayedTracks"][0]["lyrics"]
        );
        assert_eq!(exported_json["savedAlbums"], android_backup["savedAlbums"]);
        assert_eq!(
            exported_json["followedArtists"],
            android_backup["followedArtists"]
        );
        assert_eq!(
            exported_json["recentSearches"],
            android_backup["recentSearches"]
        );
        assert_eq!(exported_json["audioQuality"], "LOSSLESS");
        assert_eq!(exported_json["crossfadeEnabled"], true);
        assert_eq!(exported_json["volumeNormalization"], true);
        assert_eq!(exported_json["wifiOnlyDownload"], false);
        assert_eq!(exported_json["dataSaver"], true);
        assert_eq!(
            exported_json["listeningStats"],
            android_backup["listeningStats"]
        );
        assert_eq!(exported_json["futureAndroidField"], json!({ "v": 42 }));
    }

    #[test]
    fn test_backup_legacy_plain_json_import() {
        let dir = TempDirGuard::new("legacy_json");
        let lib = LibraryStore::open_in_memory().expect("open db");
        let legacy_json = json!({
            "profile": { "id": "legacy_u", "name": "Legacy", "avatarUrl": "" },
            "likedTracks": [
                {
                    "id": "dz_500",
                    "title": "Old Gold",
                    "artist": "Classic",
                    "album": "Hits",
                    "coverUrl": "",
                    "durationSeconds": 200
                }
            ],
            "playlists": [],
            "recentSearches": ["old"],
            "audioQuality": "HIGH",
            "crossfadeEnabled": false,
            "volumeNormalization": true,
            "wifiOnlyDownload": true,
            "dataSaver": false,
            "savedAlbums": null,
            "followedArtists": null,
            "recentlyPlayedTracks": null
        });
        let raw_path = dir.path.join("legacy.json");
        fs::write(
            &raw_path,
            serde_json::to_vec(&legacy_json).expect("serialize legacy"),
        )
        .expect("write legacy");

        let summary = import_backup_from_path(&lib, &raw_path, &dir.path, BackupImportMode::Merge)
            .expect("import legacy plain json");
        assert_eq!(summary.liked_count, 1);
        assert_eq!(summary.playlists_count, 0);
        assert_eq!(summary.recently_played_count, 0);
        assert_eq!(summary.media_restored_count, 0);
        assert_eq!(lib.get_liked_track_ids().expect("likes"), vec!["dz_500"]);
    }

    #[test]
    fn test_backup_merge_vs_replace_all_preserves_local_folders() {
        let dir = TempDirGuard::new("merge_replace");
        let lib = LibraryStore::open_in_memory().expect("open db");

        // Seed local folder + local track
        let folder = lib
            .add_local_folder(r"C:\Music", r"C:\Music")
            .expect("add local folder");
        let local_track = Track {
            id: "local_abc123".to_string(),
            title: "My Vinyl".to_string(),
            artist: "Local Artist".to_string(),
            album: "Local Album".to_string(),
            cover_url: String::new(),
            duration_seconds: 240,
            is_liked: false,
            stream_url: None,
            album_id: None,
            artist_id: None,
            added_at: 100,
        };
        lib.upsert_local_track(
            &local_track,
            &LocalFileRecord {
                track_id: local_track.id.clone(),
                folder_id: folder.id,
                canonical_path: r"C:\Music\vinyl.flac".to_string(),
                modified_unix_ms: 1000,
                file_size_bytes: 5_000_000,
                duration_ms: 240_000,
                title_norm: "my vinyl".to_string(),
                artist_norm: "local artist".to_string(),
                cover_path: None,
                replaygain_db: Some(-3.0),
                missing_since: None,
            },
        )
        .expect("upsert local track");

        // Seed existing remote like + playlist pl_same with [t1, t2]
        let t1 = make_track("t1", "One", "A");
        let t2 = make_track("t2", "Two", "A");
        lib.set_like(&t1, true).expect("like t1");
        let seed_json = json!({
            "profile": { "id": "u1", "name": "Local User" },
            "likedTracks": [t1],
            "playlists": [
                {
                    "id": "pl_same",
                    "title": "Roadtrip",
                    "tracks": [t1, t2],
                    "updatedAt": 200
                }
            ],
            "recentSearches": ["local"],
            "audioQuality": "HIGH",
            "crossfadeEnabled": false,
            "volumeNormalization": true,
            "wifiOnlyDownload": false,
            "dataSaver": false
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&seed_json).unwrap()),
            &dir.path,
            BackupImportMode::Merge,
        )
        .expect("seed initial playlist");

        // Incoming merge backup: likes [t3], same-ID pl_same with [t2, t3], new-ID pl_other with SAME title "Roadtrip"
        let t3 = make_track("t3", "Three", "B");
        let t4 = make_track("t4", "Four", "C");
        let merge_json = json!({
            "profile": { "id": "u1", "name": "" },
            "likedTracks": [t3],
            "playlists": [
                {
                    "id": "pl_same",
                    "title": "Roadtrip Updated",
                    "tracks": [t2, t3],
                    "updatedAt": 300
                },
                {
                    "id": "pl_other",
                    "title": "Roadtrip",
                    "tracks": [t4],
                    "updatedAt": 250
                }
            ],
            "recentSearches": ["incoming"],
            "audioQuality": "LOSSLESS",
            "crossfadeEnabled": true,
            "volumeNormalization": true,
            "wifiOnlyDownload": false,
            "dataSaver": false,
            "exportedAt": 500
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&merge_json).unwrap()),
            &dir.path,
            BackupImportMode::Merge,
        )
        .expect("merge import");

        // Likes are unioned (t1 not deleted!)
        let liked_ids = lib.get_liked_track_ids().expect("liked ids");
        assert!(liked_ids.contains(&"t1".to_string()));
        assert!(liked_ids.contains(&"t3".to_string()));

        // Same-ID playlist deep-merged preserving relative order [t1, t2, t3]
        let pl_same = lib
            .get_playlist("pl_same")
            .expect("get pl_same")
            .expect("pl_same exists");
        let same_ids: Vec<&str> = pl_same.tracks.iter().map(|t| t.id.as_str()).collect();
        assert_eq!(same_ids, vec!["t1", "t2", "t3"]);
        assert_eq!(pl_same.title, "Roadtrip Updated");

        // Same-title / different-ID playlist added separately
        let pl_other = lib
            .get_playlist("pl_other")
            .expect("get pl_other")
            .expect("pl_other exists");
        assert_eq!(pl_other.title, "Roadtrip");
        assert_eq!(pl_other.tracks.len(), 1);
        assert_eq!(pl_other.tracks[0].id, "t4");

        // Now ReplaceAll with only [t4] and playlist [pl_fresh]
        let replace_json = json!({
            "profile": { "id": "u2", "name": "Replaced" },
            "likedTracks": [t4],
            "playlists": [
                {
                    "id": "pl_fresh",
                    "title": "Fresh",
                    "tracks": [t4],
                    "updatedAt": 900
                }
            ],
            "recentSearches": ["fresh"],
            "audioQuality": "AUTO",
            "crossfadeEnabled": false,
            "volumeNormalization": false,
            "wifiOnlyDownload": false,
            "dataSaver": false
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&replace_json).unwrap()),
            &dir.path,
            BackupImportMode::ReplaceAll,
        )
        .expect("replace all import");

        assert_eq!(
            lib.get_liked_track_ids().expect("likes after replace"),
            vec!["t4"]
        );
        assert!(lib
            .get_playlist("pl_same")
            .expect("query pl_same")
            .is_none());
        assert!(lib
            .get_playlist("pl_other")
            .expect("query pl_other")
            .is_none());
        assert!(lib
            .get_playlist("pl_fresh")
            .expect("query pl_fresh")
            .is_some());

        // Local folders, index, and local track MUST survive ReplaceAll untouched!
        let folders = lib.list_local_folders().expect("list local folders");
        assert_eq!(folders.len(), 1);
        assert_eq!(folders[0].canonical_path, r"C:\Music");
        let local_tracks = lib.list_local_tracks().expect("list local tracks");
        assert_eq!(local_tracks.len(), 1);
        assert_eq!(local_tracks[0].track.id, "local_abc123");
        assert_eq!(
            lib.resolve_local_file_path("local_abc123")
                .expect("resolve local path"),
            Some(r"C:\Music\vinyl.flac".to_string())
        );
    }

    #[test]
    fn test_backup_rejects_zip_slip_entry_count_and_oversized_entry() {
        let dir = TempDirGuard::new("security");
        let lib = LibraryStore::open_in_memory().expect("open db");
        let valid_json = br#"{"profile":{"id":"u"},"likedTracks":[],"playlists":[],"recentSearches":[],"audioQuality":"HIGH","crossfadeEnabled":false,"volumeNormalization":true,"wifiOnlyDownload":false,"dataSaver":false}"#.to_vec();

        // Bad entry names: zip-slip, absolute POSIX, Windows drive letter, null byte
        for bad_name in [
            "../evil.txt",
            "media/avatar/../../evil.png",
            "/abs/x.png",
            r"C:\evil.png",
            "media/avatar/bad\0name.png",
        ] {
            let zip_bytes = build_zip_bytes(vec![
                (BACKUP_JSON_ENTRY, valid_json.clone()),
                (bad_name, b"boom".to_vec()),
            ]);
            let err = import_backup_from_reader(
                &lib,
                Cursor::new(zip_bytes),
                &dir.path,
                BackupImportMode::Merge,
            )
            .expect_err(&format!("expected rejection for entry name: {bad_name:?}"));
            assert!(
                matches!(&err, StaveError::InvalidInput(msg) if msg.contains("unsafe")),
                "unexpected error for {bad_name:?}: {err:?}"
            );
        }

        // > 200 entries
        let names: Vec<String> = (0..=MAX_ENTRIES)
            .map(|i| format!("media/playlist_covers/cover_{i}.jpg"))
            .collect();
        let mut many_entries: Vec<(&str, Vec<u8>)> = vec![(BACKUP_JSON_ENTRY, valid_json.clone())];
        for n in &names {
            many_entries.push((n.as_str(), vec![1u8]));
        }
        let many_zip = build_zip_bytes(many_entries);
        let err = import_backup_from_reader(
            &lib,
            Cursor::new(many_zip),
            &dir.path,
            BackupImportMode::Merge,
        )
        .expect_err("expected rejection for >200 entries");
        assert!(
            matches!(&err, StaveError::InvalidInput(msg) if msg.contains("too many entries")),
            "unexpected error for >200 entries: {err:?}"
        );

        // > 25 MiB highly compressible entry (zip bomb guard)
        let huge = vec![b'A'; (MAX_ENTRY_BYTES as usize) + 1024];
        let bomb_zip = build_zip_bytes(vec![
            (BACKUP_JSON_ENTRY, valid_json),
            ("media/avatar/bomb.bin", huge),
        ]);
        let err = import_backup_from_reader(
            &lib,
            Cursor::new(bomb_zip),
            &dir.path,
            BackupImportMode::Merge,
        )
        .expect_err("expected rejection for oversized entry");
        assert!(
            matches!(&err, StaveError::InvalidInput(msg) if msg.contains("maximum allowed size")),
            "unexpected error for oversized entry: {err:?}"
        );
    }

    #[test]
    fn test_parse_playlist_import_csv_tsv_semicolon_txt_m3u8() {
        // 1. CSV with UTF-8 BOM, quoted commas, IT/EN headers, mixed duration formats
        let csv = "\u{FEFF}Titolo,Artista,Disco,ISRC,TidalId,Durata\n\
\"Hello, World\",\"Artist, One\",\"Album \"\"A\"\"\",IT1234567890,9988,03:45\n\
Song Two,Artist Two,Album B,,77,01:02:03\n\
Song Three,Artist Three,Album C,,,245000\n\
,No Title Artist,Album D,,,120\n";
        let csv_tracks = parse_playlist_import_text(csv, MAX_IMPORT_TRACKS);
        assert_eq!(csv_tracks.len(), 3);
        assert_eq!(csv_tracks[0].title, "Hello, World");
        assert_eq!(csv_tracks[0].artist, "Artist, One");
        assert_eq!(csv_tracks[0].album, "Album \"A\"");
        assert_eq!(csv_tracks[0].isrc, "IT1234567890");
        assert_eq!(csv_tracks[0].tidal_id, "9988");
        assert_eq!(csv_tracks[0].duration_seconds, 225);
        assert_eq!(csv_tracks[1].duration_seconds, 3723);
        assert_eq!(csv_tracks[2].duration_seconds, 245);

        // 2. Semicolon headerless CSV (avoid "Artist A" which normalizes to Italian header "artista")
        let semi = "Track One;Singer One;LP One\nTrack Two;Singer Two\n";
        let semi_tracks = parse_playlist_import_text(semi, MAX_IMPORT_TRACKS);
        assert_eq!(semi_tracks.len(), 2);
        assert_eq!(semi_tracks[0].title, "Track One");
        assert_eq!(semi_tracks[0].artist, "Singer One");
        assert_eq!(semi_tracks[0].album, "LP One");
        assert_eq!(semi_tracks[1].title, "Track Two");
        assert_eq!(semi_tracks[1].album, "");

        // 3. TSV with headers
        let tsv = "track name\tperformer\tlength\nEcho\tPulse\t190\n";
        let tsv_tracks = parse_playlist_import_text(tsv, MAX_IMPORT_TRACKS);
        assert_eq!(tsv_tracks.len(), 1);
        assert_eq!(tsv_tracks[0].title, "Echo");
        assert_eq!(tsv_tracks[0].artist, "Pulse");
        assert_eq!(tsv_tracks[0].duration_seconds, 190);

        // 4. Plain TXT with en-dash, em-dash, pipe
        let txt = "Artist 1 – Title 1\nArtist 2 — Title 2\nArtist 3 | Title 3\nSolo Title\n";
        let txt_tracks = parse_playlist_import_text(txt, MAX_IMPORT_TRACKS);
        assert_eq!(txt_tracks.len(), 4);
        assert_eq!(txt_tracks[0].artist, "Artist 1");
        assert_eq!(txt_tracks[0].title, "Title 1");
        assert_eq!(txt_tracks[1].artist, "Artist 2");
        assert_eq!(txt_tracks[1].title, "Title 2");
        assert_eq!(txt_tracks[2].artist, "Artist 3");
        assert_eq!(txt_tracks[2].title, "Title 3");
        assert_eq!(txt_tracks[3].title, "Solo Title");
        assert_eq!(txt_tracks[3].artist, "");

        // 5. M3U8 with #EXTINF and standalone path line
        let m3u8 = "\u{FEFF}#EXTM3U\n\
#PLAYLIST:My Mix\n\
#EXTINF:215,Daft Punk - One More Time\n\
/music/ignored_path_after_extinf.mp3\n\
#EXTINF:180.4,No Separator Title\n\
https://example.com/stream.m3u8\n\
# random comment\n\
C:\\Users\\Luca\\Music\\Justice - Genesis.flac\n";
        let m3u_tracks = parse_playlist_import_text(m3u8, MAX_IMPORT_TRACKS);
        assert_eq!(m3u_tracks.len(), 3);
        assert_eq!(m3u_tracks[0].artist, "Daft Punk");
        assert_eq!(m3u_tracks[0].title, "One More Time");
        assert_eq!(m3u_tracks[0].duration_seconds, 215);
        assert_eq!(m3u_tracks[1].title, "No Separator Title");
        assert_eq!(m3u_tracks[1].artist, "");
        assert_eq!(m3u_tracks[1].duration_seconds, 180);
        assert_eq!(m3u_tracks[2].artist, "Justice");
        assert_eq!(m3u_tracks[2].title, "Genesis");

        // 6. Cap enforcement
        let capped = parse_playlist_import_text(txt, 2);
        assert_eq!(capped.len(), 2);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn test_enrich_and_import_playlist_with_mock_catalog() {
        let server = TestHttpServer::start(|req| {
            if req.target.contains("One") || req.target.contains("Daft") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            {
                                "id": 123456,
                                "title": "One More Time",
                                "duration": 320,
                                "preview": "https://cdns.example/preview.mp3",
                                "artist": { "id": 27, "name": "Daft Punk" },
                                "album": { "id": 302127, "title": "Discovery", "cover_big": "https://cdn.example/discovery.jpg" }
                            }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(200, json!({ "data": [] }).to_string())
            }
        })
        .await;

        let diagnostics = Arc::new(DiagnosticsBuffer::new(32));
        let catalog = CatalogClient::new(
            CatalogConfig {
                deezer_base_url: server.base_url(),
                itunes_base_url: server.base_url(),
                request_timeout: std::time::Duration::from_secs(5),
                allow_insecure_endpoints_for_tests: true,
                ..CatalogConfig::default()
            },
            diagnostics,
        )
        .expect("create mock catalog");
        let lib = LibraryStore::open_in_memory().expect("open db");

        let input = "Daft Punk - One More Time\nUnknown Artist - Lost Track\n";
        let summary = enrich_and_import_playlist(&lib, &catalog, "Imported Mix", input)
            .await
            .expect("enrich and import");

        assert_eq!(summary.title, "Imported Mix");
        assert_eq!(summary.total_parsed, 2);
        assert_eq!(summary.matched_catalog, 1);
        assert_eq!(summary.fallback_imported, 1);

        let playlist = lib
            .get_playlist(&summary.playlist_id)
            .expect("get playlist")
            .expect("playlist exists");
        assert_eq!(playlist.tracks.len(), 2);
        assert_eq!(playlist.tracks[0].id, "dz_123456");
        assert_eq!(playlist.tracks[0].title, "One More Time");
        assert!(playlist.tracks[1].id.starts_with("imported_"));
        assert_eq!(playlist.tracks[1].id.len(), "imported_".len() + 16);
        assert_eq!(playlist.tracks[1].title, "Lost Track");
        assert_eq!(playlist.tracks[1].artist, "Unknown Artist");
    }

    #[test]
    fn test_backup_merge_newer_null_listening_stats_and_guards() {
        let dir = TempDirGuard::new("null_stats_guard");
        let export_zip = dir.path.join("out.zip");
        let lib = LibraryStore::open_in_memory().expect("open db");

        // 1. Seed populated listeningStats (exportedAt: 100) and playlist extra note (updatedAt: 500)
        let seed = json!({
            "profile": { "id": "u1", "name": "Luca" },
            "likedTracks": [],
            "playlists": [
                {
                    "id": "pl_guard",
                    "title": "Guard",
                    "tracks": [],
                    "updatedAt": 500,
                    "playlistFutureNote": "keep-newer-local"
                }
            ],
            "recentSearches": [],
            "audioQuality": "LOSSLESS",
            "listeningStats": { "totalMinutes": 999, "topGenre": "Rock" },
            "exportedAt": 100
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&seed).expect("serialize seed")),
            &dir.path,
            BackupImportMode::Merge,
        )
        .expect("import seed");

        // 2. Merge newer backup (exportedAt: 200) with listeningStats: null AND older playlist (updatedAt: 200)
        let incoming = json!({
            "profile": { "id": "u1", "name": "Luca" },
            "likedTracks": [],
            "playlists": [
                {
                    "id": "pl_guard",
                    "title": "Guard Old",
                    "tracks": [],
                    "updatedAt": 200,
                    "playlistFutureNote": "stale-overwrite"
                }
            ],
            "recentSearches": [],
            "audioQuality": "HIGH",
            "listeningStats": null,
            "exportedAt": 200
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&incoming).expect("serialize incoming")),
            &dir.path,
            BackupImportMode::Merge,
        )
        .expect("import newer null stats");

        export_backup_to_zip(&lib, &export_zip, &dir.path).expect("export zip");
        let entries = read_zip_entries(&export_zip);
        let exported: Value =
            serde_json::from_slice(entries.get(BACKUP_JSON_ENTRY).expect("backup.json"))
                .expect("parse backup.json");

        assert_eq!(
            exported["listeningStats"],
            json!({ "totalMinutes": 999, "topGenre": "Rock" })
        );
        assert_eq!(
            exported["playlists"][0]["playlistFutureNote"],
            "keep-newer-local"
        );

        // 3. Empty candidate artist must NOT match arbitrary target artist
        let ft = PlaylistFileTrack {
            title: "Same Title".to_string(),
            artist: "Specific Artist".to_string(),
            ..PlaylistFileTrack::default()
        };
        let empty_artist_cand = Track {
            id: "dz_empty".to_string(),
            title: "Same Title".to_string(),
            artist: String::new(),
            duration_seconds: 0,
            ..Track::default()
        };
        assert!(pick_best_catalog_match(&ft, &[empty_artist_cand]).is_none());

        // 4. Local track extra_json must not be overwritten on ID collision
        let folder = lib
            .add_local_folder(r"C:\LocalOnly", r"C:\LocalOnly")
            .expect("add folder");
        let local_track = Track {
            id: "local_col1".to_string(),
            title: "Local Track".to_string(),
            artist: "Local Artist".to_string(),
            ..Track::default()
        };
        lib.upsert_local_track(
            &local_track,
            &LocalFileRecord {
                track_id: "local_col1".to_string(),
                folder_id: folder.id,
                canonical_path: r"C:\LocalOnly\song.flac".to_string(),
                modified_unix_ms: 1,
                file_size_bytes: 1000,
                duration_ms: 1000,
                title_norm: "local track".to_string(),
                artist_norm: "local artist".to_string(),
                cover_path: None,
                replaygain_db: None,
                missing_since: None,
            },
        )
        .expect("upsert local track");
        let collide = json!({
            "profile": { "id": "u1", "name": "Luca" },
            "likedTracks": [
                {
                    "id": "local_col1",
                    "title": "Remote Override",
                    "artist": "Remote Artist",
                    "lyrics": [{ "timestampSeconds": 1, "text": "Should not attach" }]
                }
            ],
            "playlists": [],
            "recentSearches": [],
            "audioQuality": "HIGH"
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&collide).expect("serialize collide")),
            &dir.path,
            BackupImportMode::Merge,
        )
        .expect("merge collide");
        let stored_extra: Option<String> = lib
            .with_immediate_tx(|conn| {
                conn.query_row(
                    "SELECT extra_json FROM tracks WHERE id = 'local_col1'",
                    [],
                    |r| r.get(0),
                )
                .map_err(db_err)
            })
            .expect("read local extra_json");
        assert_eq!(stored_extra, None);
    }

    #[test]
    fn test_backup_export_no_dangling_zip_markers_when_media_exceeds_limit() {
        let dir = TempDirGuard::new("no_dangling_zip");
        let covers_dir = dir.path.join("covers");
        fs::create_dir_all(&covers_dir).expect("create covers dir");
        let export_zip = dir.path.join("capped.zip");
        let lib = LibraryStore::open_in_memory().expect("open db");

        // Create MAX_ENTRIES playlists (200) each with a real local cover file so at least 1
        // cannot fit into the ZIP after reserving 1 slot for backup.json.
        for i in 0..MAX_ENTRIES {
            let cover_file = covers_dir.join(format!("c_{i}.jpg"));
            fs::write(&cover_file, format!("cover-bytes-{i}").as_bytes()).expect("write cover");
            let pl = lib
                .create_playlist(&format!("PL {i}"), "")
                .expect("create playlist");
            lib.set_playlist_custom_cover(&pl.id, Some(&cover_file.to_string_lossy()))
                .expect("set cover");
        }

        export_backup_to_zip(&lib, &export_zip, &dir.path).expect("export zip");
        let entries = read_zip_entries(&export_zip);
        assert_eq!(entries.len(), MAX_ENTRIES);

        let exported: Value =
            serde_json::from_slice(entries.get(BACKUP_JSON_ENTRY).expect("backup.json present"))
                .expect("parse backup.json");
        let pls = exported["playlists"].as_array().expect("playlists array");
        assert_eq!(pls.len(), MAX_ENTRIES);

        let mut zip_marker_count = 0usize;
        let mut null_cover_count = 0usize;
        for pl in pls {
            match pl.get("customCoverUrl") {
                Some(Value::String(raw)) => {
                    let entry_key = raw
                        .strip_prefix(ZIP_MARKER_PREFIX)
                        .expect("customCoverUrl must never leak raw local path");
                    assert!(
                        entries.contains_key(entry_key),
                        "dangling zip:// marker found: {raw}"
                    );
                    zip_marker_count += 1;
                }
                None | Some(Value::Null) => {
                    null_cover_count += 1;
                }
                Some(other) => panic!("unexpected customCoverUrl value: {other:?}"),
            }
        }
        assert_eq!(zip_marker_count, MAX_ENTRIES - 1);
        assert_eq!(null_cover_count, 1);
    }

    #[test]
    fn test_backup_import_and_export_reject_arbitrary_local_paths() {
        let dir = TempDirGuard::new("reject_local_paths");
        let media_dir = dir.path.join("backup_media");
        fs::create_dir_all(&media_dir).expect("create media_dir");
        let outside_file = dir.path.join("secret_outside.txt");
        let secret_bytes = b"TOP_SECRET_LOCAL_FILE_CONTENT";
        fs::write(&outside_file, secret_bytes).expect("write outside file");
        let outside_raw = outside_file.to_string_lossy().to_string();
        let outside_uri = Url::from_file_path(&outside_file)
            .expect("file uri")
            .to_string();

        // 1. Legacy plain JSON import referencing outside file via raw path and file:// URI
        let lib = LibraryStore::open_in_memory().expect("open db");
        let bad_json_raw = json!({
            "profile": {
                "id": "u_raw",
                "name": "Raw",
                "avatarUrl": outside_raw
            },
            "likedTracks": [],
            "playlists": [
                {
                    "id": "pl_raw",
                    "title": "Raw PL",
                    "customCoverUrl": outside_uri,
                    "tracks": []
                }
            ],
            "recentSearches": [],
            "audioQuality": "HIGH"
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&bad_json_raw).expect("serialize bad json")),
            &media_dir,
            BackupImportMode::ReplaceAll,
        )
        .expect("import bad json");

        let pl_raw = lib
            .get_playlist("pl_raw")
            .expect("get pl_raw")
            .expect("pl_raw exists");
        assert_eq!(pl_raw.custom_cover_url, None);

        let stored_profile_raw: String = lib
            .with_immediate_tx(|conn| {
                conn.query_row(
                    "SELECT value_json FROM kv_meta WHERE key = ?1",
                    [ANDROID_BACKUP_EXTRA_KEY],
                    |r| r.get(0),
                )
                .map_err(db_err)
            })
            .expect("read extra kv");
        let stored_extra: Value =
            serde_json::from_str(&stored_profile_raw).expect("parse extra kv");
        assert_eq!(stored_extra["profile"]["avatarUrl"], "");

        // 2. ZIP import referencing outside file via file:// URI, raw path, data: URI, and dangling zip://
        let bad_zip_json = json!({
            "profile": {
                "id": "u_zip",
                "name": "Zip",
                "avatarUrl": "ZIP://media/avatar/missing.png"
            },
            "likedTracks": [],
            "playlists": [
                {
                    "id": "pl_zip_raw",
                    "title": "Zip Raw",
                    "customCoverUrl": outside_raw,
                    "tracks": []
                },
                {
                    "id": "pl_zip_file",
                    "title": "Zip File",
                    "customCoverUrl": outside_uri,
                    "tracks": []
                },
                {
                    "id": "pl_zip_data",
                    "title": "Zip Data",
                    "customCoverUrl": "data:image/png;base64,AAAA",
                    "tracks": []
                },
                {
                    "id": "pl_zip_dangling",
                    "title": "Zip Dangling",
                    "customCoverUrl": "zip://media/playlist_covers/missing.jpg",
                    "tracks": []
                },
                {
                    "id": "pl_zip_https",
                    "title": "Zip HTTPS",
                    "customCoverUrl": "HTTPS://cdn.example/cover.jpg",
                    "tracks": []
                }
            ],
            "recentSearches": [],
            "audioQuality": "HIGH"
        });
        let zip_bytes = build_zip_bytes(vec![(
            BACKUP_JSON_ENTRY,
            serde_json::to_vec(&bad_zip_json).expect("serialize bad zip json"),
        )]);
        import_backup_from_reader(
            &lib,
            Cursor::new(zip_bytes),
            &media_dir,
            BackupImportMode::ReplaceAll,
        )
        .expect("import bad zip");

        for pid in [
            "pl_zip_raw",
            "pl_zip_file",
            "pl_zip_data",
            "pl_zip_dangling",
        ] {
            let pl = lib.get_playlist(pid).expect("get pl").expect("pl exists");
            assert_eq!(
                pl.custom_cover_url, None,
                "expected cleared custom_cover_url for {pid}"
            );
        }
        let pl_https = lib
            .get_playlist("pl_zip_https")
            .expect("get pl_zip_https")
            .expect("pl_zip_https exists");
        assert_eq!(
            pl_https.custom_cover_url.as_deref(),
            Some("HTTPS://cdn.example/cover.jpg")
        );

        let stored_profile_zip: String = lib
            .with_immediate_tx(|conn| {
                conn.query_row(
                    "SELECT value_json FROM kv_meta WHERE key = ?1",
                    [ANDROID_BACKUP_EXTRA_KEY],
                    |r| r.get(0),
                )
                .map_err(db_err)
            })
            .expect("read zip extra kv");
        let stored_zip_extra: Value =
            serde_json::from_str(&stored_profile_zip).expect("parse zip extra kv");
        assert_eq!(stored_zip_extra["profile"]["avatarUrl"], "");

        // 3. Export when SQLite directly contains an outside path for playlist custom_cover_url and avatar_url
        let pl_outside = lib
            .create_playlist("Outside Direct", "")
            .expect("create outside playlist");
        lib.set_playlist_custom_cover(&pl_outside.id, Some(&outside_raw))
            .expect("seed outside playlist cover");
        lib.with_immediate_tx(|conn| {
            let mut extra: Value = conn
                .query_row(
                    "SELECT value_json FROM kv_meta WHERE key = ?1",
                    [ANDROID_BACKUP_EXTRA_KEY],
                    |r| r.get::<_, String>(0),
                )
                .ok()
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or_else(|| json!({}));
            extra["profile"]["avatarUrl"] = json!(outside_uri);
            save_kv_conn(
                conn,
                ANDROID_BACKUP_EXTRA_KEY,
                &serde_json::to_string(&extra).expect("ser extra"),
                now_unix_ms(),
            )
        })
        .expect("seed outside avatar");

        let export_zip = dir.path.join("exported_safe.zip");
        export_backup_to_zip(&lib, &export_zip, &media_dir).expect("export safe zip");

        let entries = read_zip_entries(&export_zip);
        for (name, bytes) in &entries {
            assert_ne!(
                bytes.as_slice(),
                secret_bytes,
                "outside secret file leaked into ZIP entry {name}"
            );
            assert!(
                !name.contains("secret_outside"),
                "outside secret filename leaked into ZIP entry {name}"
            );
        }
        let exported: Value =
            serde_json::from_slice(entries.get(BACKUP_JSON_ENTRY).expect("backup.json present"))
                .expect("parse backup.json");
        assert_eq!(exported["profile"]["avatarUrl"], "");
        let exported_outside = exported["playlists"]
            .as_array()
            .expect("playlists array")
            .iter()
            .find(|p| p["id"] == pl_outside.id)
            .expect("outside playlist in export");
        assert!(
            exported_outside["customCoverUrl"].is_null(),
            "expected null customCoverUrl for outside path, got {:?}",
            exported_outside["customCoverUrl"]
        );
    }

    #[test]
    fn test_backup_import_populates_saved_albums_and_exports_desktop_edits() {
        let dir = TempDirGuard::new("saved_albums_roundtrip");
        let media_dir = dir.path.join("media");
        let export_zip = dir.path.join("exported.zip");
        let lib = LibraryStore::open_in_memory().expect("open db");

        let backup_json = json!({
            "savedAlbums": [
                {
                    "id": "alb_import_1",
                    "title": "Discovery",
                    "artist": "Daft Punk",
                    "coverUrl": "https://cdn.example/discovery.jpg",
                    "releaseYear": "2001",
                    "recordType": "album",
                    "tracks": [],
                    "androidAlbumNote": "keep"
                }
            ]
        });
        let zip_bytes = build_zip_bytes(vec![(
            BACKUP_JSON_ENTRY,
            serde_json::to_vec(&backup_json).expect("serialize"),
        )]);
        import_backup_from_reader(
            &lib,
            Cursor::new(zip_bytes),
            &media_dir,
            BackupImportMode::Merge,
        )
        .expect("import");

        let albums = lib.get_saved_albums().expect("get saved albums");
        assert_eq!(albums.len(), 1);
        assert_eq!(albums[0].id, "alb_import_1");
        assert_eq!(albums[0].title, "Discovery");

        let desktop_album = Album {
            id: "alb_desktop_2".to_string(),
            title: "Homework".to_string(),
            artist: "Daft Punk".to_string(),
            cover_url: "https://cdn.example/homework.jpg".to_string(),
            release_year: "1997".to_string(),
            record_type: "album".to_string(),
            tracks: vec![make_track("dz_77", "Around the World", "Daft Punk")],
        };
        assert!(lib
            .toggle_saved_album(&desktop_album)
            .expect("save desktop album"));

        export_backup_to_zip(&lib, &export_zip, &media_dir).expect("export");
        let entries = read_zip_entries(&export_zip);
        let exported: Value =
            serde_json::from_slice(entries.get(BACKUP_JSON_ENTRY).expect("backup.json"))
                .expect("parse json");
        let exported_albums = exported["savedAlbums"]
            .as_array()
            .expect("savedAlbums array");
        assert_eq!(exported_albums.len(), 2);
        let imported_back = exported_albums
            .iter()
            .find(|a| a["id"] == "alb_import_1")
            .expect("imported album present");
        assert_eq!(imported_back["androidAlbumNote"], "keep");
        let desktop_back = exported_albums
            .iter()
            .find(|a| a["id"] == "alb_desktop_2")
            .expect("desktop album present");
        assert_eq!(desktop_back["title"], "Homework");
        assert_eq!(desktop_back["tracks"].as_array().expect("tracks").len(), 1);
    }

    fn collect_files_recursive(root: &Path, out: &mut Vec<PathBuf>) {
        if let Ok(entries) = fs::read_dir(root) {
            for entry in entries.flatten() {
                let p = entry.path();
                if p.is_dir() {
                    collect_files_recursive(&p, out);
                } else {
                    out.push(p);
                }
            }
        }
    }

    #[test]
    fn test_backup_import_atomic_rollback_preserves_db_media_and_leaves_no_tmp() {
        let dir = TempDirGuard::new("atomic_rollback");
        let media_dir = dir.path.join("media");
        let avatars_dir = media_dir.join("avatars");
        let covers_dir = media_dir.join("playlist_covers");
        fs::create_dir_all(&avatars_dir).expect("create avatars dir");
        fs::create_dir_all(&covers_dir).expect("create covers dir");

        let lib = LibraryStore::open_in_memory().expect("open db");
        let orig_track = make_track("t_orig", "Original Song", "Orig Artist");
        lib.set_like(&orig_track, true).expect("like orig");
        let orig_pl = lib
            .create_playlist("Orig PL", "Keep me")
            .expect("create orig pl");
        let orig_cover = covers_dir.join("orig.jpg");
        let orig_cover_bytes = b"ORIG_COVER_BYTES";
        fs::write(&orig_cover, orig_cover_bytes).expect("write orig cover");

        let t_new = make_track("t_new", "New Song", "New Artist");
        let replace_json = json!({
            "profile": {
                "id": "u1",
                "name": "New User",
                "avatarUrl": "zip://media/avatar/u1.png"
            },
            "likedTracks": [t_new],
            "playlists": [
                {
                    "id": "pl_new",
                    "title": "New PL",
                    "customCoverUrl": "zip://media/playlist_covers/cover_new.jpg",
                    "tracks": []
                }
            ],
            "recentSearches": [],
            "audioQuality": "HIGH"
        });

        // Subcase 1: blocking directory at legacy avatars/u1.png path.
        // Old code commits DB replacement before rename fails and leaks .tmp files.
        let blocking_dir = avatars_dir.join("u1.png");
        fs::create_dir_all(&blocking_dir).expect("create blocking dir");
        let zip_1 = build_zip_bytes(vec![
            (
                BACKUP_JSON_ENTRY,
                serde_json::to_vec(&replace_json).expect("ser json"),
            ),
            ("media/avatar/u1.png", b"NEW_AVATAR_BYTES_1".to_vec()),
            (
                "media/playlist_covers/cover_new.jpg",
                b"NEW_COVER_BYTES_1".to_vec(),
            ),
        ]);
        let res_1 = import_backup_from_reader(
            &lib,
            Cursor::new(zip_1),
            &media_dir,
            BackupImportMode::ReplaceAll,
        );
        if res_1.is_err() {
            assert_eq!(lib.get_liked_track_ids().unwrap(), vec!["t_orig"]);
            assert!(lib.get_playlist(&orig_pl.id).unwrap().is_some());
            assert!(lib.get_playlist("pl_new").unwrap().is_none());
            let mut files = Vec::new();
            collect_files_recursive(&media_dir, &mut files);
            assert!(
                files
                    .iter()
                    .all(|p| p.extension().and_then(|s| s.to_str()) != Some("tmp")),
                "found leaked .tmp files: {files:?}"
            );
        }
        fs::remove_dir_all(&blocking_dir).expect("remove blocking dir");

        // Re-seed clean state for Subcases 2 and 3.
        let lib2 = LibraryStore::open_in_memory().expect("open db 2");
        lib2.set_like(&orig_track, true).expect("like orig 2");
        let orig_pl2 = lib2
            .create_playlist("Orig PL", "Keep me")
            .expect("create orig pl 2");
        let orig_avatar = avatars_dir.join("u1.png");
        let orig_avatar_bytes = b"ORIG_AVATAR_BYTES";
        fs::write(&orig_avatar, orig_avatar_bytes).expect("write orig avatar");

        // Subcase 2: DB failure AFTER media extraction rolls back newly created files/dirs.
        let media_dir_2 = dir.path.join("media_2");
        let avatars_dir_2 = media_dir_2.join("avatars");
        let covers_dir_2 = media_dir_2.join("playlist_covers");
        fs::create_dir_all(&avatars_dir_2).expect("create avatars_2");
        fs::create_dir_all(&covers_dir_2).expect("create covers_2");
        let orig_avatar_2 = avatars_dir_2.join("u1.png");
        let orig_cover_2 = covers_dir_2.join("orig.jpg");
        fs::write(&orig_avatar_2, orig_avatar_bytes).expect("write orig avatar 2");
        fs::write(&orig_cover_2, orig_cover_bytes).expect("write orig cover 2");
        let mut baseline_files = Vec::new();
        collect_files_recursive(&media_dir_2, &mut baseline_files);
        baseline_files.sort();

        lib2.with_immediate_tx(|conn| {
            conn.execute_batch(
                "CREATE TEMP TRIGGER fail_pl_insert BEFORE INSERT ON playlists
                 BEGIN SELECT RAISE(ABORT, 'simulated db failure'); END;",
            )
            .map_err(db_err)
        })
        .expect("install trigger");

        let zip_2 = build_zip_bytes(vec![
            (
                BACKUP_JSON_ENTRY,
                serde_json::to_vec(&replace_json).expect("ser json 2"),
            ),
            ("media/avatar/u1.png", b"NEW_AVATAR_BYTES_2".to_vec()),
            (
                "media/playlist_covers/cover_new.jpg",
                b"NEW_COVER_BYTES_2".to_vec(),
            ),
        ]);
        let res_2 = import_backup_from_reader(
            &lib2,
            Cursor::new(zip_2),
            &media_dir_2,
            BackupImportMode::ReplaceAll,
        );
        assert!(res_2.is_err(), "expected DB trigger failure");
        assert_eq!(lib2.get_liked_track_ids().unwrap(), vec!["t_orig"]);
        assert!(lib2.get_playlist(&orig_pl2.id).unwrap().is_some());
        assert!(lib2.get_playlist("pl_new").unwrap().is_none());
        assert_eq!(fs::read(&orig_avatar_2).unwrap(), orig_avatar_bytes);
        assert_eq!(fs::read(&orig_cover_2).unwrap(), orig_cover_bytes);
        let mut after_files_2 = Vec::new();
        collect_files_recursive(&media_dir_2, &mut after_files_2);
        after_files_2.sort();
        assert_eq!(
            after_files_2, baseline_files,
            "unexpected leftover files after DB rollback"
        );

        // Subcase 3: entry #2 exceeds MAX_ENTRY_BYTES after entry #1 was materialized.
        let huge = vec![b'X'; (MAX_ENTRY_BYTES as usize) + 1024];
        let zip_3 = build_zip_bytes(vec![
            (
                BACKUP_JSON_ENTRY,
                serde_json::to_vec(&replace_json).expect("ser json 3"),
            ),
            ("media/avatar/u1.png", b"NEW_AVATAR_BYTES_3".to_vec()),
            ("media/playlist_covers/too_big.jpg", huge),
        ]);
        let res_3 = import_backup_from_reader(
            &lib2,
            Cursor::new(zip_3),
            &media_dir_2,
            BackupImportMode::ReplaceAll,
        );
        assert!(res_3.is_err(), "expected oversized entry rejection");
        assert_eq!(lib2.get_liked_track_ids().unwrap(), vec!["t_orig"]);
        let mut after_files_3 = Vec::new();
        collect_files_recursive(&media_dir_2, &mut after_files_3);
        after_files_3.sort();
        assert_eq!(
            after_files_3, baseline_files,
            "unexpected leftover files after oversized entry failure"
        );
    }

    #[test]
    fn test_backup_zip_hardening_total_budget_duplicates_collisions_unreferenced_and_reserved_names(
    ) {
        let dir = TempDirGuard::new("zip_hardening");
        let media_dir = dir.path.join("media");
        let outside_dir = dir.path.join("outside");
        fs::create_dir_all(&media_dir).expect("create media dir");
        fs::create_dir_all(&outside_dir).expect("create outside dir");
        let lib = LibraryStore::open_in_memory().expect("open db");

        let minimal_json = br#"{"profile":{"id":"u1","name":"U"},"likedTracks":[],"playlists":[],"recentSearches":[],"audioQuality":"HIGH"}"#.to_vec();

        // 1. Cumulative uncompressed budget (> 100 MiB) with each entry <= 25 MiB.
        let chunk_22mb = vec![0u8; 22 * 1024 * 1024];
        let mut budget_entries = vec![(BACKUP_JSON_ENTRY, minimal_json.clone())];
        let names: Vec<String> = (0..5)
            .map(|i| format!("media/playlist_covers/b_{i}.bin"))
            .collect();
        for name in &names {
            budget_entries.push((name.as_str(), chunk_22mb.clone()));
        }
        let budget_zip = build_zip_bytes(budget_entries);
        let budget_err = import_backup_from_reader(
            &lib,
            Cursor::new(budget_zip),
            &media_dir,
            BackupImportMode::Merge,
        )
        .expect_err("expected cumulative budget rejection");
        assert!(
            matches!(&budget_err, StaveError::InvalidInput(msg) if msg.contains("total") || msg.contains("archive")),
            "unexpected budget error: {budget_err:?}"
        );
        let mut after_budget = Vec::new();
        collect_files_recursive(&media_dir, &mut after_budget);
        assert!(after_budget.is_empty(), "leftover files after budget error");

        // 2. Duplicate backup.json rejected (craft raw duplicate entry bypassing ZipWriter check).
        let mut dup_json_zip = build_zip_bytes(vec![
            (BACKUP_JSON_ENTRY, minimal_json.clone()),
            ("backup.jso2", minimal_json.clone()),
        ]);
        for i in 0..dup_json_zip.len().saturating_sub(b"backup.jso2".len()) {
            if &dup_json_zip[i..i + b"backup.jso2".len()] == b"backup.jso2" {
                dup_json_zip[i..i + b"backup.json".len()].copy_from_slice(b"backup.json");
            }
        }
        let dup_err = import_backup_from_reader(
            &lib,
            Cursor::new(dup_json_zip),
            &media_dir,
            BackupImportMode::Merge,
        )
        .expect_err("expected duplicate backup.json rejection");
        assert!(
            matches!(&dup_err, StaveError::InvalidInput(msg) if msg.to_ascii_lowercase().contains("duplicate")),
            "unexpected duplicate error: {dup_err:?}"
        );

        // 3. Sanitized filename collisions rejected (special chars and subdirs).
        for (e1, e2) in [
            (
                "media/playlist_covers/a!b.jpg",
                "media/playlist_covers/a?b.jpg",
            ),
            (
                "media/playlist_covers/sub1/c.jpg",
                "media/playlist_covers/sub2/c.jpg",
            ),
        ] {
            let col_zip = build_zip_bytes(vec![
                (BACKUP_JSON_ENTRY, minimal_json.clone()),
                (e1, b"ONE".to_vec()),
                (e2, b"TWO".to_vec()),
            ]);
            let col_err = import_backup_from_reader(
                &lib,
                Cursor::new(col_zip),
                &media_dir,
                BackupImportMode::Merge,
            )
            .expect_err(&format!("expected collision error for {e1} / {e2}"));
            assert!(
                matches!(&col_err, StaveError::InvalidInput(msg) if {
                    let l = msg.to_ascii_lowercase();
                    l.contains("collid") || l.contains("duplicate")
                }),
                "unexpected collision error for {e1} / {e2}: {col_err:?}"
            );
        }

        // 4. Unreferenced media must NOT be staged to disk or counted.
        let ref_json = json!({
            "profile": {
                "id": "u1",
                "name": "Ref",
                "avatarUrl": "zip://media/avatar/u1.png"
            },
            "likedTracks": [],
            "playlists": [],
            "recentSearches": [],
            "audioQuality": "HIGH"
        });
        let unref_zip = build_zip_bytes(vec![
            (
                BACKUP_JSON_ENTRY,
                serde_json::to_vec(&ref_json).expect("ser ref"),
            ),
            ("media/avatar/u1.png", b"REAL_AVATAR".to_vec()),
            ("media/playlist_covers/junk.jpg", b"UNREF_JUNK".to_vec()),
        ]);
        let summary = import_backup_from_reader(
            &lib,
            Cursor::new(unref_zip),
            &media_dir,
            BackupImportMode::Merge,
        )
        .expect("import with unreferenced entry ok");
        assert_eq!(summary.media_restored_count, 1);
        let mut restored_files = Vec::new();
        collect_files_recursive(&media_dir, &mut restored_files);
        assert_eq!(restored_files.len(), 1);
        assert!(
            restored_files
                .iter()
                .all(|p| p.file_name().and_then(|s| s.to_str()) != Some("junk.jpg")),
            "unreferenced junk.jpg must not be extracted: {restored_files:?}"
        );

        // 5. Windows reserved device names rejected.
        for bad_entry in [
            "media/avatar/CON.png",
            "media/playlist_covers/nul.jpg",
            "media/playlist_covers/_AUX_.png",
            "media/avatar/COM1.jpg",
            "media/avatar/lpt9.png",
        ] {
            let reserved_zip = build_zip_bytes(vec![
                (BACKUP_JSON_ENTRY, minimal_json.clone()),
                (bad_entry, b"RES".to_vec()),
            ]);
            let err = import_backup_from_reader(
                &lib,
                Cursor::new(reserved_zip),
                &media_dir,
                BackupImportMode::Merge,
            )
            .expect_err(&format!("expected reserved name rejection for {bad_entry}"));
            assert!(
                matches!(&err, StaveError::InvalidInput(_)),
                "unexpected error for {bad_entry}: {err:?}"
            );
        }

        // 6. Root backup_media_dir containment (direct + best-effort symlinked subdir).
        let outside_target = outside_dir.join("escape.png");
        assert!(matches!(
            ensure_inside_directory(&media_dir, &outside_target),
            Err(StaveError::InvalidInput(_))
        ));

        let sym_media = dir.path.join("sym_media");
        fs::create_dir_all(&sym_media).expect("create sym_media");
        let sym_avatars = sym_media.join("avatars");
        #[cfg(windows)]
        let sym_ok = std::os::windows::fs::symlink_dir(&outside_dir, &sym_avatars).is_ok();
        #[cfg(unix)]
        let sym_ok = std::os::unix::fs::symlink(&outside_dir, &sym_avatars).is_ok();
        #[cfg(not(any(windows, unix)))]
        let sym_ok = false;
        if sym_ok {
            let sym_zip = build_zip_bytes(vec![
                (
                    BACKUP_JSON_ENTRY,
                    serde_json::to_vec(&ref_json).expect("ser sym"),
                ),
                ("media/avatar/u1.png", b"ESCAPE".to_vec()),
            ]);
            let sym_err = import_backup_from_reader(
                &lib,
                Cursor::new(sym_zip),
                &sym_media,
                BackupImportMode::Merge,
            )
            .expect_err("expected symlinked avatars dir rejection");
            assert!(matches!(sym_err, StaveError::InvalidInput(_)));
            let mut outside_files = Vec::new();
            collect_files_recursive(&outside_dir, &mut outside_files);
            assert!(
                outside_files.is_empty(),
                "must not write into symlink target"
            );
        }
    }

    #[test]
    fn import_trims_and_deduplicates_padded_track_and_playlist_ids() {
        let dir = TempDirGuard::new("trim_ids");
        let lib = LibraryStore::open_in_memory().expect("open library");
        let payload = serde_json::json!({
            "version": 1,
            "likedTracks": [
                { "id": " dz_1 ", "title": "Song", "artist": "Artist" },
                { "id": "dz_1", "title": "Song", "artist": "Artist" }
            ],
            "playlists": [
                {
                    "id": " pl_1 ",
                    "title": "Trimmed Playlist",
                    "tracks": [
                        { "id": " dz_1 ", "title": "Song", "artist": "Artist" },
                        { "id": "dz_1", "title": "Song", "artist": "Artist" }
                    ]
                }
            ],
            "recentlyPlayedTracks": [
                { "id": " dz_1 ", "title": "Song", "artist": "Artist" },
                { "id": "dz_1", "title": "Song", "artist": "Artist" }
            ]
        });
        let raw = serde_json::to_vec(&payload).expect("serialize backup");
        let summary = import_backup_from_reader(
            &lib,
            Cursor::new(raw),
            &dir.path,
            BackupImportMode::ReplaceAll,
        )
        .expect("import backup");

        assert_eq!(summary.liked_count, 1);
        assert_eq!(summary.playlists_count, 1);
        assert_eq!(summary.recently_played_count, 1);
        assert_eq!(lib.get_liked_track_ids().unwrap(), vec!["dz_1"]);
        let playlists = lib.list_playlists().unwrap();
        assert_eq!(playlists.len(), 1);
        assert_eq!(playlists[0].id, "pl_1");
        assert_eq!(playlists[0].tracks.len(), 1);
        assert_eq!(playlists[0].tracks[0].id, "dz_1");
        let recent = lib.get_recently_played(10).unwrap();
        assert_eq!(recent.len(), 1);
        assert_eq!(recent[0].id, "dz_1");
    }

    #[test]
    fn test_backup_import_never_writes_future_timestamps_and_new_like_play_ranks_first() {
        let dir = TempDirGuard::new("no_future_ts");
        let lib = LibraryStore::open_in_memory().expect("open library");

        let liked: Vec<Value> = (0..50)
            .map(
                |i| json!({ "id": format!("lk_{i}"), "title": format!("Like {i}"), "artist": "A" }),
            )
            .collect();
        let recent: Vec<Value> = (0..50)
            .map(|i| json!({ "id": format!("rc_{i}"), "title": format!("Recent {i}"), "artist": "A" }))
            .collect();
        let albums: Vec<Value> = (0..10)
            .map(|i| json!({ "id": format!("al_{i}"), "title": format!("Album {i}"), "artist": "A" }))
            .collect();
        let payload = json!({
            "likedTracks": liked,
            "recentlyPlayedTracks": recent,
            "savedAlbums": albums,
            "playlists": []
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&payload).expect("ser")),
            &dir.path,
            BackupImportMode::ReplaceAll,
        )
        .expect("import");

        let after_import = now_unix_ms();
        let (max_liked, max_played, max_saved): (i64, i64, i64) = lib
            .with_immediate_tx(|conn| {
                let l = conn
                    .query_row("SELECT MAX(liked_at) FROM liked_tracks", [], |r| r.get(0))
                    .map_err(db_err)?;
                let p = conn
                    .query_row("SELECT MAX(played_at) FROM recently_played", [], |r| {
                        r.get(0)
                    })
                    .map_err(db_err)?;
                let s = conn
                    .query_row("SELECT MAX(saved_at) FROM saved_albums", [], |r| r.get(0))
                    .map_err(db_err)?;
                Ok((l, p, s))
            })
            .expect("query max ts");
        assert!(
            max_liked <= after_import,
            "liked_at {max_liked} > after_import {after_import}"
        );
        assert!(
            max_played <= after_import,
            "played_at {max_played} > after_import {after_import}"
        );
        assert!(
            max_saved <= after_import,
            "saved_at {max_saved} > after_import {after_import}"
        );

        let fresh_track = make_track("fresh_now", "Fresh Song", "Fresh Artist");
        lib.set_like(&fresh_track, true).expect("like fresh");
        lib.record_play(&fresh_track).expect("play fresh");
        let fresh_album = Album {
            id: "fresh_alb".to_string(),
            title: "Fresh Album".to_string(),
            artist: "Fresh Artist".to_string(),
            ..Album::default()
        };
        lib.toggle_saved_album(&fresh_album)
            .expect("save fresh album");

        let liked_after = lib.get_liked_tracks().expect("liked");
        assert_eq!(liked_after[0].id, "fresh_now");
        assert_eq!(liked_after[1].id, "lk_0");
        let recent_after = lib.get_recently_played(10).expect("recent");
        assert_eq!(recent_after[0].id, "fresh_now");
        assert_eq!(recent_after[1].id, "rc_0");
        let albums_after = lib.get_saved_albums().expect("albums");
        assert_eq!(albums_after[0].id, "fresh_alb");
        assert_eq!(albums_after[1].id, "al_0");
    }

    #[test]
    fn test_backup_schema_version_rich_metadata_merge_and_desktop_settings_roundtrip() {
        let dir = TempDirGuard::new("schema_merge_ds");
        let media_dir = dir.path.join("media");
        let export_zip = dir.path.join("exported.zip");
        let lib = LibraryStore::open_in_memory().expect("open library");

        // 1. schemaVersion validation: reject 0 and > supported (also inside ZIP before staging media)
        for bad_ver in [0, 99] {
            let bad_json = json!({ "schemaVersion": bad_ver, "likedTracks": [], "playlists": [] });
            let err_plain = import_backup_from_reader(
                &lib,
                Cursor::new(serde_json::to_vec(&bad_json).unwrap()),
                &media_dir,
                BackupImportMode::Merge,
            )
            .expect_err("expected schemaVersion rejection for plain JSON");
            assert!(matches!(err_plain, StaveError::InvalidInput(_)));

            let bad_zip = build_zip_bytes(vec![
                (BACKUP_JSON_ENTRY, serde_json::to_vec(&bad_json).unwrap()),
                ("media/avatar/u1.png", b"SHOULD_NOT_STAGE".to_vec()),
            ]);
            let err_zip = import_backup_from_reader(
                &lib,
                Cursor::new(bad_zip),
                &media_dir,
                BackupImportMode::Merge,
            )
            .expect_err("expected schemaVersion rejection for ZIP");
            assert!(matches!(err_zip, StaveError::InvalidInput(_)));
        }
        assert!(
            !media_dir.exists(),
            "must not stage media on bad schemaVersion"
        );

        // 2. Non-destructive track metadata + extra_fields merge within same ReplaceAll backup
        let merge_payload = json!({
            "likedTracks": [{
                "id": "dz_rich",
                "title": "Rich Title",
                "artist": "Rich Artist",
                "album": "Obsidian",
                "coverUrl": "https://cdn.example/1.jpg",
                "durationSeconds": 212,
                "albumId": "alb_1",
                "artistId": "art_1",
                "lyrics": [{ "timestampSeconds": 5, "text": "Hi" }],
                "extraA": "keepA"
            }],
            "playlists": [{
                "id": "pl_sparse",
                "title": "Sparse PL",
                "tracks": [{
                    "id": "dz_rich",
                    "title": "",
                    "artist": "",
                    "album": "",
                    "coverUrl": "",
                    "durationSeconds": 0,
                    "albumId": null,
                    "artistId": null,
                    "extraB": "keepB"
                }]
            }]
        });
        import_backup_from_reader(
            &lib,
            Cursor::new(serde_json::to_vec(&merge_payload).unwrap()),
            &media_dir,
            BackupImportMode::ReplaceAll,
        )
        .expect("import rich+sparse");

        // 3. Decision A1: desktopSettings round-trip + coherence with audioQuality/volumeNormalization
        let custom_ds = DesktopSettings {
            theme: "light".to_string(),
            loudness_enabled: false,
            eq_enabled: true,
            eq_gains: [2.0, 1.0, 0.0, -1.0, 3.0],
            bass_boost_db: 4.5,
            volume: 0.7,
            audio_quality: "high".to_string(),
            shuffle_enabled: true,
            repeat_mode: "one".to_string(),
            autoplay_enabled: false,
            close_to_tray: false,
            ..DesktopSettings::default()
        };
        lib.save_desktop_settings(&custom_ds).expect("save ds");

        export_backup_to_zip(&lib, &export_zip, &media_dir).expect("export");
        let entries = read_zip_entries(&export_zip);
        let exported: Value =
            serde_json::from_slice(entries.get(BACKUP_JSON_ENTRY).expect("backup.json")).unwrap();
        assert_eq!(exported["schemaVersion"], 1);
        assert_eq!(exported["audioQuality"], "high");
        assert_eq!(exported["volumeNormalization"], false);
        assert_eq!(
            serde_json::from_value::<DesktopSettings>(exported["desktopSettings"].clone()).unwrap(),
            custom_ds
        );

        let liked_rich = &exported["likedTracks"][0];
        assert_eq!(liked_rich["title"], "Rich Title");
        assert_eq!(liked_rich["artist"], "Rich Artist");
        assert_eq!(liked_rich["album"], "Obsidian");
        assert_eq!(liked_rich["coverUrl"], "https://cdn.example/1.jpg");
        assert_eq!(liked_rich["durationSeconds"], 212);
        assert_eq!(liked_rich["albumId"], "alb_1");
        assert_eq!(liked_rich["artistId"], "art_1");
        assert_eq!(liked_rich["extraA"], "keepA");
        assert_eq!(liked_rich["extraB"], "keepB");
        assert_eq!(
            liked_rich["lyrics"],
            json!([{ "timestampSeconds": 5, "text": "Hi" }])
        );

        // Import into fresh DB restores desktopSettings
        let fresh = LibraryStore::open_in_memory().expect("open fresh");
        import_backup_from_path(
            &fresh,
            &export_zip,
            &media_dir,
            BackupImportMode::ReplaceAll,
        )
        .expect("import into fresh");
        assert_eq!(fresh.get_desktop_settings().unwrap(), custom_ds);

        // Legacy backup without desktopSettings keeps existing desktopSettings intact
        let legacy = json!({ "likedTracks": [], "playlists": [] });
        import_backup_from_reader(
            &fresh,
            Cursor::new(serde_json::to_vec(&legacy).unwrap()),
            &media_dir,
            BackupImportMode::Merge,
        )
        .expect("import legacy without desktopSettings");
        assert_eq!(fresh.get_desktop_settings().unwrap(), custom_ds);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn test_playlist_import_empty_extinf_duration_guards_folded_match_and_atomic_counts() {
        // 1. Empty #EXTINF must NOT discard the following media line, and inherits duration
        let m3u = "#EXTM3U\n\
#EXTINF:215,\n\
/music/Daft Punk - Instant Crush.mp3\n\
#EXTINF:180\n\
/music/Justice - D.A.N.C.E..flac\n";
        let m3u_tracks = parse_playlist_import_text(m3u, MAX_IMPORT_TRACKS);
        assert_eq!(m3u_tracks.len(), 2, "empty #EXTINF must keep next URI line");
        assert_eq!(m3u_tracks[0].artist, "Daft Punk");
        assert_eq!(m3u_tracks[0].title, "Instant Crush");
        assert_eq!(m3u_tracks[0].duration_seconds, 215);
        assert_eq!(m3u_tracks[1].artist, "Justice");
        assert_eq!(m3u_tracks[1].title, "D.A.N.C.E.");
        assert_eq!(m3u_tracks[1].duration_seconds, 180);

        // 2. parse_duration_seconds guards negatives, invalid seconds, and 3h DJ sets (>10_000s)
        assert_eq!(parse_duration_seconds("-3:20"), 0);
        assert_eq!(parse_duration_seconds("3:-20"), 0);
        assert_eq!(parse_duration_seconds("1:75"), 0);
        assert_eq!(parse_duration_seconds("-1"), 0);
        assert_eq!(parse_duration_seconds("10800"), 10800);
        assert_eq!(parse_duration_seconds("245000"), 245);
        let csv_ms = "title,artist,durationMs\nShort,Artist,5000\n";
        let csv_ms_tracks = parse_playlist_import_text(csv_ms, MAX_IMPORT_TRACKS);
        assert_eq!(csv_ms_tracks[0].duration_seconds, 5);

        // 3. pick_best_catalog_match folds Unicode diacritics and requires title match on duration fallback
        let accented = PlaylistFileTrack {
            title: "Però".to_string(),
            artist: "Guè".to_string(),
            ..PlaylistFileTrack::default()
        };
        let ascii_cand = Track {
            id: "dz_accent".to_string(),
            title: "Pero".to_string(),
            artist: "Gue".to_string(),
            duration_seconds: 190,
            ..Track::default()
        };
        assert_eq!(
            pick_best_catalog_match(&accented, &[ascii_cand]).map(|t| t.id),
            Some("dz_accent".to_string())
        );
        let target = PlaylistFileTrack {
            title: "Lost Track".to_string(),
            artist: "Real Artist".to_string(),
            duration_seconds: 180,
            ..PlaylistFileTrack::default()
        };
        let unrelated_same_dur = Track {
            id: "dz_wrong".to_string(),
            title: "Totally Different Song".to_string(),
            artist: "Someone Else".to_string(),
            duration_seconds: 182,
            ..Track::default()
        };
        assert!(pick_best_catalog_match(&target, &[unrelated_same_dur]).is_none());

        // 4. enrich_and_import_playlist deduplicates atomically and reports true inserted counts
        let server = TestHttpServer::start(|req| {
            if req.target.contains("One") || req.target.contains("Daft") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [{
                            "id": 123456,
                            "title": "One More Time",
                            "duration": 320,
                            "artist": { "id": 27, "name": "Daft Punk" },
                            "album": { "id": 302127, "title": "Discovery" }
                        }]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(200, json!({ "data": [] }).to_string())
            }
        })
        .await;
        let catalog = CatalogClient::new(
            CatalogConfig {
                deezer_base_url: server.base_url(),
                itunes_base_url: server.base_url(),
                allow_insecure_endpoints_for_tests: true,
                ..CatalogConfig::default()
            },
            Arc::new(DiagnosticsBuffer::new(16)),
        )
        .expect("catalog");
        let lib = LibraryStore::open_in_memory().expect("db");
        let dup_input =
            "Daft Punk - One More Time\nDaft Punk - One More Time\nUnknown - Dup\nUnknown - Dup\n";
        let summary = enrich_and_import_playlist(&lib, &catalog, "Dup Mix", dup_input)
            .await
            .expect("import dup");
        assert_eq!(summary.total_parsed, 4);
        assert_eq!(summary.matched_catalog, 1);
        assert_eq!(summary.fallback_imported, 1);
        let pl = lib.get_playlist(&summary.playlist_id).unwrap().unwrap();
        assert_eq!(pl.tracks.len(), 2);

        // 5. DB failure during track insert rolls back playlist creation (zero orphan playlist)
        let lib_fail = LibraryStore::open_in_memory().expect("db fail");
        lib_fail
            .with_immediate_tx(|conn| {
                conn.execute_batch(
                    "CREATE TEMP TRIGGER fail_pt_insert BEFORE INSERT ON playlist_tracks
                     BEGIN SELECT RAISE(ABORT, 'simulated pt failure'); END;",
                )
                .map_err(db_err)
            })
            .expect("install trigger");
        assert!(
            enrich_and_import_playlist(&lib_fail, &catalog, "Orphan", "Unknown - Song\n")
                .await
                .is_err()
        );
        assert!(
            lib_fail.list_playlists().unwrap().is_empty(),
            "failed playlist import must not leave orphan playlist"
        );
    }
}
