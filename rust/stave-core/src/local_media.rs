use std::collections::{HashMap, HashSet};
use std::ffi::OsStr;
use std::fmt::Write as _;
use std::fs::{self, OpenOptions};
use std::io::Write as _;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

use lofty::file::{AudioFile, TaggedFile, TaggedFileExt};
use lofty::picture::{MimeType, Picture};
use lofty::probe::Probe;
use lofty::tag::{Accessor, ItemKey};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use walkdir::WalkDir;

use crate::catalog::normalize_artist_name;
use crate::error::StaveResult;
use crate::library::{LibraryStore, LocalFileRecord, LocalFolder};
use crate::models::Track;

const SUPPORTED_EXTENSIONS: &[&str] = &["mp3", "flac", "m4a", "mp4", "wav", "ogg", "opus"];
const UNKNOWN_ARTIST: &str = "Artista sconosciuto";
const UNKNOWN_ARTIST_NORM: &str = "artista sconosciuto";
const MAX_COVER_BYTES: usize = 10 * 1024 * 1024;
const MAX_METADATA_CHARS: usize = 512;
const DURATION_REMATCH_TOLERANCE_MS: u64 = 1000;
const REPLAYGAIN_MIN_DB: f32 = -40.0;
const REPLAYGAIN_MAX_DB: f32 = 40.0;

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalScanSummary {
    pub folders_scanned: usize,
    pub files_total: usize,
    pub added: usize,
    pub updated: usize,
    pub unchanged: usize,
    pub rematched: usize,
    pub removed: usize,
    pub errors: usize,
}

impl LocalScanSummary {
    fn accumulate(&mut self, other: &Self) {
        self.folders_scanned += other.folders_scanned;
        self.files_total += other.files_total;
        self.added += other.added;
        self.updated += other.updated;
        self.unchanged += other.unchanged;
        self.rematched += other.rematched;
        self.removed += other.removed;
        self.errors += other.errors;
    }
}

struct ParsedLocalFile {
    track: Track,
    record: LocalFileRecord,
}

enum ParseOutcome {
    Parsed(Box<ParsedLocalFile>),
    SkipNonAudio,
    ReadError,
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

fn normalize_canonical_path(path: &Path) -> String {
    let resolved = fs::canonicalize(path).unwrap_or_else(|_| path.to_path_buf());
    let raw = resolved.to_string_lossy();
    strip_verbatim_drive_prefix(&raw).to_string()
}

pub fn compute_local_track_id(canonical_path: &str) -> String {
    let normalized = strip_verbatim_drive_prefix(canonical_path);
    let digest = Sha256::digest(normalized.as_bytes());
    let mut id = String::with_capacity(22);
    id.push_str("local_");
    for byte in &digest[..8] {
        let _ = write!(&mut id, "{byte:02x}");
    }
    id
}

pub fn parse_replaygain_db(raw: &str) -> Option<f32> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let numeric = match trimmed.len().checked_sub(2) {
        Some(idx)
            if trimmed
                .get(idx..)
                .is_some_and(|s| s.eq_ignore_ascii_case("db")) =>
        {
            trimmed.get(..idx)?.trim()
        }
        _ => trimmed,
    };
    if numeric.is_empty() {
        return None;
    }
    let value: f32 = numeric.parse().ok()?;
    if !value.is_finite() || !(REPLAYGAIN_MIN_DB..=REPLAYGAIN_MAX_DB).contains(&value) {
        return None;
    }
    Some(if value == 0.0 { 0.0 } else { value })
}

fn is_supported_extension(path: &Path) -> Option<String> {
    let ext = path.extension()?.to_str()?.to_ascii_lowercase();
    if SUPPORTED_EXTENSIONS.contains(&ext.as_str()) {
        Some(ext)
    } else {
        None
    }
}

fn system_time_to_unix_ms(time: SystemTime) -> i64 {
    let millis = time
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis();
    i64::try_from(millis).unwrap_or(i64::MAX)
}

fn now_unix_ms() -> i64 {
    system_time_to_unix_ms(SystemTime::now())
}

fn sanitize_metadata_text(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .filter_map(|ch| {
            if matches!(ch, '\t' | '\r' | '\n') {
                Some(' ')
            } else if ch.is_control() {
                None
            } else {
                Some(ch)
            }
        })
        .collect();
    let trimmed = cleaned.trim();
    let truncated: String = trimmed.chars().take(MAX_METADATA_CHARS).collect();
    truncated.trim().to_string()
}

fn non_blank_owned(raw: Option<std::borrow::Cow<'_, str>>) -> Option<String> {
    raw.map(|s| sanitize_metadata_text(&s))
        .filter(|s| !s.is_empty())
}

fn normalize_match_text(input: &str) -> String {
    normalize_artist_name(input)
}

fn extract_replaygain(tagged_file: &TaggedFile) -> Option<f32> {
    let tags = tagged_file
        .primary_tag()
        .into_iter()
        .chain(tagged_file.tags().iter());
    for tag in tags {
        if let Some(raw) = tag.get_string(&ItemKey::ReplayGainTrackGain) {
            if let Some(parsed) = parse_replaygain_db(raw) {
                return Some(parsed);
            }
        }
        for item in tag.items() {
            if matches!(
                item.key(),
                ItemKey::Unknown(key) if key.eq_ignore_ascii_case("REPLAYGAIN_TRACK_GAIN")
            ) {
                if let Some(raw) = item.value().text() {
                    if let Some(parsed) = parse_replaygain_db(raw) {
                        return Some(parsed);
                    }
                }
            }
        }
    }
    None
}

fn is_valid_cover_picture(picture: &Picture) -> bool {
    (1..=MAX_COVER_BYTES).contains(&picture.data().len())
}

fn extract_first_picture(tagged_file: &TaggedFile) -> Option<&Picture> {
    tagged_file
        .primary_tag()
        .into_iter()
        .chain(tagged_file.tags().iter())
        .flat_map(|tag| tag.pictures().iter())
        .find(|picture| is_valid_cover_picture(picture))
}

fn detect_cover_extension(picture: &Picture) -> &'static str {
    let data = picture.data();
    if data.starts_with(b"\x89PNG\r\n\x1a\n") {
        return "png";
    }
    if data.len() >= 12 && data.get(..4) == Some(b"RIFF") && data.get(8..12) == Some(b"WEBP") {
        return "webp";
    }
    match picture.mime_type() {
        Some(MimeType::Png) => "png",
        Some(MimeType::Unknown(mime)) if mime.eq_ignore_ascii_case("image/png") => "png",
        Some(MimeType::Unknown(mime)) if mime.eq_ignore_ascii_case("image/webp") => "webp",
        _ => "jpg",
    }
}

fn is_safe_track_id(track_id: &str) -> bool {
    !track_id.is_empty()
        && track_id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn save_embedded_cover(covers_dir: &Path, track_id: &str, picture: &Picture) -> Option<String> {
    static COVER_TMP_SEQ: AtomicU64 = AtomicU64::new(0);

    let data = picture.data();
    if data.is_empty() || data.len() > MAX_COVER_BYTES || !is_safe_track_id(track_id) {
        return None;
    }
    if let Ok(meta) = fs::symlink_metadata(covers_dir) {
        if meta.file_type().is_symlink() || !meta.file_type().is_dir() {
            return None;
        }
    }
    fs::create_dir_all(covers_dir).ok()?;
    let dir_meta = fs::symlink_metadata(covers_dir).ok()?;
    if dir_meta.file_type().is_symlink() || !dir_meta.file_type().is_dir() {
        return None;
    }
    let canonical_dir = fs::canonicalize(covers_dir).ok()?;
    let ext = detect_cover_extension(picture);
    let file_name = format!("{track_id}.{ext}");
    let dest = canonical_dir.join(&file_name);
    if dest.parent() != Some(canonical_dir.as_path())
        || dest.file_name() != Some(OsStr::new(&file_name))
    {
        return None;
    }
    if let Ok(meta) = fs::symlink_metadata(&dest) {
        if meta.file_type().is_symlink() || !meta.file_type().is_file() {
            return None;
        }
    }

    let seq = COVER_TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_name = format!(".{track_id}.{}_{}.tmp", std::process::id(), seq);
    let tmp_path = canonical_dir.join(&tmp_name);
    let mut file = OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&tmp_path)
        .ok()?;
    if file.write_all(data).is_err() || file.flush().is_err() {
        drop(file);
        let _ = fs::remove_file(&tmp_path);
        return None;
    }
    drop(file);

    if let Ok(meta) = fs::symlink_metadata(&dest) {
        if meta.file_type().is_symlink() || !meta.file_type().is_file() {
            let _ = fs::remove_file(&tmp_path);
            return None;
        }
    }
    if fs::rename(&tmp_path, &dest).is_err() {
        let _ = fs::remove_file(&tmp_path);
        return None;
    }
    Some(strip_verbatim_drive_prefix(&dest.to_string_lossy()).to_string())
}

fn remove_cover_if_inside(covers_dir: &Path, cover_path: &str) {
    let trimmed = cover_path.trim();
    if trimmed.is_empty() {
        return;
    }
    let Ok(dir_meta) = fs::symlink_metadata(covers_dir) else {
        return;
    };
    if dir_meta.file_type().is_symlink() || !dir_meta.file_type().is_dir() {
        return;
    }
    let Ok(canonical_dir) = fs::canonicalize(covers_dir) else {
        return;
    };
    let path = Path::new(trimmed);
    let Ok(target_meta) = fs::symlink_metadata(path) else {
        return;
    };
    if target_meta.file_type().is_symlink() || !target_meta.file_type().is_file() {
        return;
    }
    let Some(parent) = path.parent() else {
        return;
    };
    let Ok(canonical_parent) = fs::canonicalize(parent) else {
        return;
    };
    let Ok(canonical_target) = fs::canonicalize(path) else {
        return;
    };
    if canonical_parent == canonical_dir
        && canonical_target.parent() == Some(canonical_dir.as_path())
    {
        let _ = fs::remove_file(&canonical_target);
    }
}

fn fallback_title_from_path(path: &Path) -> String {
    path.file_stem()
        .and_then(|s| s.to_str())
        .map(sanitize_metadata_text)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Brano sconosciuto".to_string())
}

fn fallback_album_from_path(path: &Path) -> String {
    path.parent()
        .and_then(Path::file_name)
        .and_then(|s| s.to_str())
        .map(sanitize_metadata_text)
        .filter(|s| !s.is_empty())
        .unwrap_or_default()
}

fn duration_secs_from_ms(duration_ms: i64) -> i32 {
    if duration_ms > 0 {
        i32::try_from(duration_ms.saturating_add(500) / 1000).unwrap_or(i32::MAX)
    } else {
        0
    }
}

#[allow(clippy::too_many_arguments)]
fn parse_local_audio_file(
    path: &Path,
    folder_id: i64,
    canonical_path: String,
    ext: &str,
    modified_unix_ms: i64,
    file_size_bytes: u64,
    covers_dir: &Path,
) -> ParseOutcome {
    if file_size_bytes == 0 {
        return ParseOutcome::SkipNonAudio;
    }
    let is_mp4 = ext == "mp4";
    let tagged_opt = if is_mp4 {
        let tagged = match Probe::open(path).and_then(|probe| probe.read()) {
            Ok(file) => file,
            Err(_) => return ParseOutcome::SkipNonAudio,
        };
        let props = tagged.properties();
        let dur_ms = props.duration().as_millis();
        let has_audio =
            dur_ms > 0 || props.channels().unwrap_or(0) > 0 || props.sample_rate().unwrap_or(0) > 0;
        if !has_audio {
            return ParseOutcome::SkipNonAudio;
        }
        Some(tagged)
    } else {
        if fs::File::open(path).is_err() {
            return ParseOutcome::ReadError;
        }
        Probe::open(path).and_then(|probe| probe.read()).ok()
    };

    let track_id = compute_local_track_id(&canonical_path);
    let mut raw_title = None;
    let mut raw_artist = None;
    let mut raw_album = None;
    let mut duration_ms = 0_i64;
    let mut replaygain_db = None;
    let mut cover_path = None;

    if let Some(ref tagged_file) = tagged_opt {
        let props = tagged_file.properties();
        duration_ms = i64::try_from(props.duration().as_millis()).unwrap_or(i64::MAX);

        if let Some(tag) = tagged_file
            .primary_tag()
            .or_else(|| tagged_file.first_tag())
        {
            raw_title = non_blank_owned(tag.title());
            raw_artist = non_blank_owned(tag.artist());
            raw_album = non_blank_owned(tag.album());
        }

        replaygain_db = extract_replaygain(tagged_file);
        if let Some(picture) = extract_first_picture(tagged_file) {
            cover_path = save_embedded_cover(covers_dir, &track_id, picture);
        }
    }

    let title_norm = raw_title
        .as_deref()
        .map(normalize_match_text)
        .unwrap_or_default();
    let artist_norm = raw_artist
        .as_deref()
        .map(normalize_match_text)
        .filter(|norm| norm != UNKNOWN_ARTIST_NORM)
        .unwrap_or_default();

    let title = raw_title.unwrap_or_else(|| fallback_title_from_path(path));
    let artist = raw_artist.unwrap_or_else(|| UNKNOWN_ARTIST.to_string());
    let album = raw_album.unwrap_or_else(|| fallback_album_from_path(path));
    let duration_seconds = duration_secs_from_ms(duration_ms);

    let track = Track {
        id: track_id.clone(),
        title,
        artist,
        album,
        cover_url: String::new(),
        duration_seconds,
        is_liked: false,
        stream_url: None,
        album_id: None,
        artist_id: None,
        added_at: 0,
    };
    let record = LocalFileRecord {
        track_id,
        folder_id,
        canonical_path,
        modified_unix_ms,
        file_size_bytes,
        duration_ms,
        title_norm,
        artist_norm,
        cover_path,
        replaygain_db,
        missing_since: None,
    };
    ParseOutcome::Parsed(Box::new(ParsedLocalFile { track, record }))
}

fn is_rematch_candidate(new_rec: &LocalFileRecord, old_rec: &LocalFileRecord) -> bool {
    new_rec.file_size_bytes == old_rec.file_size_bytes
        && new_rec.duration_ms.abs_diff(old_rec.duration_ms) <= DURATION_REMATCH_TOLERANCE_MS
        && !new_rec.title_norm.is_empty()
        && new_rec.title_norm == old_rec.title_norm
        && !new_rec.artist_norm.is_empty()
        && new_rec.artist_norm == old_rec.artist_norm
}

enum WalkItem {
    File(PathBuf),
    Error(Option<PathBuf>),
}

fn path_is_same_or_under(candidate: &Path, dir: &Path) -> bool {
    if candidate.starts_with(dir) {
        return true;
    }
    #[cfg(windows)]
    {
        let cand_comps: Vec<String> = candidate
            .components()
            .map(|c| c.as_os_str().to_string_lossy().to_ascii_lowercase())
            .collect();
        let dir_comps: Vec<String> = dir
            .components()
            .map(|c| c.as_os_str().to_string_lossy().to_ascii_lowercase())
            .collect();
        !dir_comps.is_empty()
            && cand_comps.len() >= dir_comps.len()
            && cand_comps[..dir_comps.len()] == dir_comps[..]
    }
    #[cfg(not(windows))]
    {
        false
    }
}

fn path_matches_set(candidate: &str, set: &HashSet<String>) -> bool {
    if set.contains(candidate) {
        return true;
    }
    #[cfg(windows)]
    {
        let lower = candidate.to_ascii_lowercase();
        set.iter().any(|entry| entry.to_ascii_lowercase() == lower)
    }
    #[cfg(not(windows))]
    {
        false
    }
}

pub fn scan_local_folder(
    library: &LibraryStore,
    folder: &LocalFolder,
    covers_dir: &Path,
) -> StaveResult<LocalScanSummary> {
    let root_path = Path::new(&folder.canonical_path);
    let walk_items = WalkDir::new(root_path)
        .follow_links(false)
        .into_iter()
        .filter_map(|entry_res| match entry_res {
            Ok(entry) if entry.file_type().is_file() => {
                Some(WalkItem::File(entry.path().to_path_buf()))
            }
            Ok(_) => None,
            Err(err) => Some(WalkItem::Error(err.path().map(Path::to_path_buf))),
        });
    scan_local_folder_with_ops(library, folder, covers_dir, walk_items, |p| fs::metadata(p))
}

struct FolderWalkResult {
    folder_id: i64,
    readable: bool,
    new_files: Vec<ParsedLocalFile>,
    missing_records: Vec<LocalFileRecord>,
    summary: LocalScanSummary,
}

fn scan_local_folder_with_ops<I, M>(
    library: &LibraryStore,
    folder: &LocalFolder,
    covers_dir: &Path,
    walk_items: I,
    metadata_fn: M,
) -> StaveResult<LocalScanSummary>
where
    I: IntoIterator<Item = WalkItem>,
    M: Fn(&Path) -> std::io::Result<fs::Metadata>,
{
    let walked = walk_single_folder_with_ops(library, folder, covers_dir, walk_items, metadata_fn)?;
    reconcile_and_finalize_folders(library, covers_dir, vec![walked])
}

fn walk_single_folder_with_ops<I, M>(
    library: &LibraryStore,
    folder: &LocalFolder,
    covers_dir: &Path,
    walk_items: I,
    metadata_fn: M,
) -> StaveResult<FolderWalkResult>
where
    I: IntoIterator<Item = WalkItem>,
    M: Fn(&Path) -> std::io::Result<fs::Metadata>,
{
    let mut summary = LocalScanSummary::default();
    let root_path = Path::new(&folder.canonical_path);

    // Crucial safety guard: if the root folder does not exist or cannot be read
    // (e.g. disconnected external drive), record an error and SKIP pruning.
    let root_ok = fs::metadata(root_path)
        .map(|meta| meta.is_dir())
        .unwrap_or(false)
        && fs::read_dir(root_path).is_ok();
    if !root_ok {
        summary.errors += 1;
        return Ok(FolderWalkResult {
            folder_id: folder.id,
            readable: false,
            new_files: Vec::new(),
            missing_records: Vec::new(),
            summary,
        });
    }

    let existing_records = library.list_local_index_for_folder(folder.id)?;
    let existing_by_path: HashMap<String, LocalFileRecord> = existing_records
        .into_iter()
        .map(|rec| (rec.canonical_path.clone(), rec))
        .collect();

    let mut seen_paths = HashSet::new();
    let mut new_files: Vec<ParsedLocalFile> = Vec::new();
    let mut skip_all_pruning = false;
    let mut failed_dir_prefixes: Vec<PathBuf> = Vec::new();
    let mut failed_file_paths: HashSet<String> = HashSet::new();

    for item in walk_items {
        let path_buf = match item {
            WalkItem::File(p) => p,
            WalkItem::Error(path_opt) => {
                summary.errors += 1;
                if let Some(err_path) = path_opt {
                    let norm = normalize_canonical_path(&err_path);
                    let raw = strip_verbatim_drive_prefix(&err_path.to_string_lossy()).to_string();
                    failed_dir_prefixes.push(PathBuf::from(&norm));
                    failed_file_paths.insert(norm);
                    if !raw.is_empty() {
                        failed_dir_prefixes.push(PathBuf::from(&raw));
                        failed_file_paths.insert(raw);
                    }
                } else {
                    skip_all_pruning = true;
                }
                continue;
            }
        };
        let path = path_buf.as_path();
        let Some(ext) = is_supported_extension(path) else {
            continue;
        };

        let metadata = match metadata_fn(path) {
            Ok(m) => m,
            Err(_) => {
                summary.errors += 1;
                let norm = normalize_canonical_path(path);
                let raw = strip_verbatim_drive_prefix(&path.to_string_lossy()).to_string();
                failed_file_paths.insert(norm);
                if !raw.is_empty() {
                    failed_file_paths.insert(raw);
                }
                continue;
            }
        };
        let canonical_path = normalize_canonical_path(path);
        let modified_unix_ms = metadata.modified().map(system_time_to_unix_ms).unwrap_or(0);
        let file_size_bytes = metadata.len();

        if let Some(existing) = existing_by_path.get(&canonical_path) {
            let cover_ok = match &existing.cover_path {
                None => true,
                Some(p) => !p.trim().is_empty() && Path::new(p).is_file(),
            };
            if existing.modified_unix_ms == modified_unix_ms
                && existing.file_size_bytes == file_size_bytes
                && existing.missing_since.is_none()
                && cover_ok
            {
                seen_paths.insert(canonical_path);
                summary.files_total += 1;
                summary.unchanged += 1;
                continue;
            }

            match parse_local_audio_file(
                path,
                folder.id,
                canonical_path.clone(),
                &ext,
                modified_unix_ms,
                file_size_bytes,
                covers_dir,
            ) {
                ParseOutcome::Parsed(parsed) => {
                    seen_paths.insert(canonical_path);
                    summary.files_total += 1;
                    library.upsert_local_track(&parsed.track, &parsed.record)?;
                    if let Some(ref old_cov) = existing.cover_path {
                        if Some(old_cov) != parsed.record.cover_path.as_ref() {
                            remove_cover_if_inside(covers_dir, old_cov);
                        }
                    }
                    summary.updated += 1;
                }
                ParseOutcome::SkipNonAudio => {
                    // Not an audio file anymore (e.g. replaced with pure video mp4);
                    // leave it out of seen_paths so it gets pruned.
                }
                ParseOutcome::ReadError => {
                    // Preserve the indexed entry on transient read errors.
                    seen_paths.insert(canonical_path);
                    summary.files_total += 1;
                    summary.errors += 1;
                }
            }
        } else {
            match parse_local_audio_file(
                path,
                folder.id,
                canonical_path,
                &ext,
                modified_unix_ms,
                file_size_bytes,
                covers_dir,
            ) {
                ParseOutcome::Parsed(parsed) => {
                    summary.files_total += 1;
                    new_files.push(*parsed);
                }
                ParseOutcome::SkipNonAudio => {}
                ParseOutcome::ReadError => {
                    summary.errors += 1;
                }
            }
        }
    }

    let missing_records: Vec<LocalFileRecord> = if skip_all_pruning {
        Vec::new()
    } else {
        existing_by_path
            .into_values()
            .filter(|rec| {
                if seen_paths.contains(&rec.canonical_path) {
                    return false;
                }
                if path_matches_set(&rec.canonical_path, &failed_file_paths) {
                    return false;
                }
                let rec_path = Path::new(&rec.canonical_path);
                !failed_dir_prefixes
                    .iter()
                    .any(|dir| path_is_same_or_under(rec_path, dir))
            })
            .collect()
    };

    Ok(FolderWalkResult {
        folder_id: folder.id,
        readable: true,
        new_files,
        missing_records,
        summary,
    })
}

fn reconcile_and_finalize_folders(
    library: &LibraryStore,
    covers_dir: &Path,
    folder_results: Vec<FolderWalkResult>,
) -> StaveResult<LocalScanSummary> {
    let mut total = LocalScanSummary::default();
    let mut all_new_files: Vec<ParsedLocalFile> = Vec::new();
    let mut all_missing_records: Vec<LocalFileRecord> = Vec::new();
    let mut scanned_folder_ids: Vec<i64> = Vec::new();

    for res in folder_results {
        total.accumulate(&res.summary);
        if res.readable {
            scanned_folder_ids.push(res.folder_id);
            all_new_files.extend(res.new_files);
            all_missing_records.extend(res.missing_records);
        }
    }

    // Build bijective (strictly 1-to-1) conservative rematch candidates across all scanned folders.
    let mut forward: Vec<Vec<usize>> = Vec::with_capacity(all_new_files.len());
    let mut reverse_count: Vec<usize> = vec![0; all_missing_records.len()];
    for new_file in &all_new_files {
        let mut matches = Vec::new();
        for (old_idx, old_rec) in all_missing_records.iter().enumerate() {
            if is_rematch_candidate(&new_file.record, old_rec) {
                matches.push(old_idx);
                reverse_count[old_idx] += 1;
            }
        }
        forward.push(matches);
    }

    let mut consumed_missing: HashSet<usize> = HashSet::new();
    for (new_idx, new_file) in all_new_files.iter().enumerate() {
        let matched_old_idx = if forward[new_idx].len() == 1 {
            let candidate = forward[new_idx][0];
            if reverse_count[candidate] == 1 {
                Some(candidate)
            } else {
                None
            }
        } else {
            None
        };

        if let Some(old_idx) = matched_old_idx {
            let old_rec = &all_missing_records[old_idx];
            library.rematch_local_track(&old_rec.track_id, &new_file.track, &new_file.record)?;
            consumed_missing.insert(old_idx);
            if let Some(ref old_cov) = old_rec.cover_path {
                if Some(old_cov) != new_file.record.cover_path.as_ref() {
                    remove_cover_if_inside(covers_dir, old_cov);
                }
            }
            total.rematched += 1;
        } else {
            library.upsert_local_track(&new_file.track, &new_file.record)?;
            total.added += 1;
        }
    }

    let mut removed_ids = Vec::new();
    let mut removed_covers = Vec::new();
    for (old_idx, old_rec) in all_missing_records.iter().enumerate() {
        if !consumed_missing.contains(&old_idx) {
            removed_ids.push(old_rec.track_id.clone());
            if let Some(ref cov) = old_rec.cover_path {
                removed_covers.push(cov.clone());
            }
        }
    }

    if !removed_ids.is_empty() {
        library.remove_local_tracks_by_ids(&removed_ids)?;
        for cov in removed_covers {
            remove_cover_if_inside(covers_dir, &cov);
        }
        total.removed += removed_ids.len();
    }

    let scanned_at = now_unix_ms();
    for folder_id in scanned_folder_ids {
        library.mark_folder_scanned(folder_id, scanned_at)?;
        total.folders_scanned += 1;
    }
    Ok(total)
}

pub fn scan_all_local_folders(
    library: &LibraryStore,
    covers_dir: &Path,
) -> StaveResult<LocalScanSummary> {
    let folders = library.list_local_folders()?;
    let mut results = Vec::with_capacity(folders.len());
    for folder in &folders {
        let root_path = Path::new(&folder.canonical_path);
        let walk_items = WalkDir::new(root_path)
            .follow_links(false)
            .into_iter()
            .filter_map(|entry_res| match entry_res {
                Ok(entry) if entry.file_type().is_file() => {
                    Some(WalkItem::File(entry.path().to_path_buf()))
                }
                Ok(_) => None,
                Err(err) => Some(WalkItem::Error(err.path().map(Path::to_path_buf))),
            });
        results.push(walk_single_folder_with_ops(
            library,
            folder,
            covers_dir,
            walk_items,
            |p| fs::metadata(p),
        )?);
    }
    reconcile_and_finalize_folders(library, covers_dir, results)
}

#[cfg(test)]
mod tests {
    use super::*;

    use lofty::config::WriteOptions;
    use lofty::picture::PictureType;
    use lofty::tag::{ItemValue, Tag, TagExt, TagItem, TagType};

    struct TempDirGuard {
        path: PathBuf,
    }

    impl TempDirGuard {
        fn new(prefix: &str) -> Self {
            static COUNTER: AtomicU64 = AtomicU64::new(0);
            let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "stave_local_media_test_{prefix}_{}_{}",
                std::process::id(),
                seq
            ));
            let _ = fs::remove_dir_all(&path);
            fs::create_dir_all(&path).expect("create temp dir");
            Self { path }
        }

        fn path(&self) -> &Path {
            &self.path
        }
    }

    impl Drop for TempDirGuard {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    fn minimal_png_bytes() -> Vec<u8> {
        vec![
            0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, // PNG signature
            0x00, 0x00, 0x00, 0x0D, b'I', b'H', b'D', b'R', 0x00, 0x00, 0x00, 0x01, 0x00, 0x00,
            0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4, 0x89, 0x00, 0x00, 0x00,
            0x0A, b'I', b'D', b'A', b'T', 0x78, 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00, 0x05, 0x00,
            0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, b'I', b'E', b'N', b'D', 0xAE,
            0x42, 0x60, 0x82,
        ]
    }

    fn write_wav_pcm(path: &Path, duration_secs: u32) {
        let sample_rate: u32 = 8_000;
        let channels: u16 = 1;
        let bits_per_sample: u16 = 16;
        let byte_rate = sample_rate * u32::from(channels) * u32::from(bits_per_sample / 8);
        let block_align = channels * (bits_per_sample / 8);
        let data_bytes = byte_rate * duration_secs;
        let riff_chunk_size = 36 + data_bytes;

        let mut buf = Vec::with_capacity((44 + data_bytes) as usize);
        buf.extend_from_slice(b"RIFF");
        buf.extend_from_slice(&riff_chunk_size.to_le_bytes());
        buf.extend_from_slice(b"WAVE");
        buf.extend_from_slice(b"fmt ");
        buf.extend_from_slice(&16u32.to_le_bytes());
        buf.extend_from_slice(&1u16.to_le_bytes()); // PCM
        buf.extend_from_slice(&channels.to_le_bytes());
        buf.extend_from_slice(&sample_rate.to_le_bytes());
        buf.extend_from_slice(&byte_rate.to_le_bytes());
        buf.extend_from_slice(&block_align.to_le_bytes());
        buf.extend_from_slice(&bits_per_sample.to_le_bytes());
        buf.extend_from_slice(b"data");
        buf.extend_from_slice(&data_bytes.to_le_bytes());
        buf.resize((44 + data_bytes) as usize, 0);

        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).expect("create audio parent dir");
        }
        fs::write(path, buf).expect("write wav file");
    }

    #[allow(clippy::too_many_arguments)]
    fn write_tagged_wav(
        path: &Path,
        duration_secs: u32,
        title: Option<&str>,
        artist: Option<&str>,
        album: Option<&str>,
        replaygain: Option<&str>,
        cover_png: Option<&[u8]>,
    ) {
        write_wav_pcm(path, duration_secs);
        let mut tag = Tag::new(TagType::Id3v2);
        if let Some(t) = title {
            tag.set_title(t.to_string());
        }
        if let Some(a) = artist {
            tag.set_artist(a.to_string());
        }
        if let Some(al) = album {
            tag.set_album(al.to_string());
        }
        if let Some(rg) = replaygain {
            tag.push(TagItem::new(
                ItemKey::ReplayGainTrackGain,
                ItemValue::Text(rg.to_string()),
            ));
        }
        if let Some(bytes) = cover_png {
            let pic = Picture::new_unchecked(
                PictureType::CoverFront,
                Some(MimeType::Png),
                None,
                bytes.to_vec(),
            );
            tag.push_picture(pic);
        }
        tag.save_to_path(path, WriteOptions::default())
            .expect("save id3v2 tag to wav");
    }

    fn canonical_str_for_test(path: &Path) -> String {
        normalize_canonical_path(path)
    }

    #[test]
    fn test_parse_replaygain_db() {
        assert_eq!(parse_replaygain_db("-6.4 dB"), Some(-6.4));
        assert_eq!(parse_replaygain_db("+1.25DB"), Some(1.25));
        assert_eq!(parse_replaygain_db(" -3.0 "), Some(-3.0));
        assert_eq!(parse_replaygain_db("-0.0 dB"), Some(0.0));
        assert_eq!(parse_replaygain_db("0"), Some(0.0));
        assert_eq!(parse_replaygain_db("40 dB"), Some(40.0));
        assert_eq!(parse_replaygain_db("-40 dB"), Some(-40.0));
        assert_eq!(parse_replaygain_db(""), None);
        assert_eq!(parse_replaygain_db("   "), None);
        assert_eq!(parse_replaygain_db("NaN"), None);
        assert_eq!(parse_replaygain_db("inf"), None);
        assert_eq!(parse_replaygain_db("-99 dB"), None);
        assert_eq!(parse_replaygain_db("41 dB"), None);
        assert_eq!(parse_replaygain_db("not-a-number dB"), None);
        assert_eq!(parse_replaygain_db("é"), None);
    }

    #[test]
    fn test_compute_local_track_id_deterministic_and_prefix() {
        let id1 = compute_local_track_id(r"C:\Music\artist\song.wav");
        let id2 = compute_local_track_id(r"C:\Music\artist\song.wav");
        let id3 = compute_local_track_id(r"\\?\C:\Music\artist\song.wav");
        let id_other = compute_local_track_id(r"C:\Music\artist\other.wav");

        assert_eq!(id1, id2);
        assert_eq!(
            id1, id3,
            "verbatim drive prefix should normalize identically"
        );
        assert_ne!(id1, id_other);
        assert!(id1.starts_with("local_"));
        assert_eq!(id1.len(), "local_".len() + 16);
        assert!(id1["local_".len()..]
            .chars()
            .all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()));

        let unc = compute_local_track_id(r"\\?\UNC\server\share\song.wav");
        let unc_stripped = compute_local_track_id(r"\\server\share\song.wav");
        assert_ne!(unc, unc_stripped, "UNC verbatim prefix must be preserved");
    }

    #[test]
    fn test_cover_extension_and_safety_guards() {
        let dir = TempDirGuard::new("cover_safety");
        let webp_data = b"RIFF\x24\x00\x00\x00WEBPVP8 ".to_vec();
        let webp_pic = Picture::new_unchecked(PictureType::CoverFront, None, None, webp_data);
        assert_eq!(detect_cover_extension(&webp_pic), "webp");

        let png_pic =
            Picture::new_unchecked(PictureType::CoverFront, None, None, minimal_png_bytes());
        assert_eq!(detect_cover_extension(&png_pic), "png");

        let jpg_pic =
            Picture::new_unchecked(PictureType::CoverFront, None, None, vec![0xFF, 0xD8, 0xFF]);
        assert_eq!(detect_cover_extension(&jpg_pic), "jpg");

        // Traversal track IDs must be rejected.
        assert!(save_embedded_cover(dir.path(), "../escape", &png_pic).is_none());
        assert!(save_embedded_cover(dir.path(), "a/b", &png_pic).is_none());

        // Covers exceeding 10 MiB must be rejected.
        let oversized = Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Jpeg),
            None,
            vec![0xFF; MAX_COVER_BYTES + 1],
        );
        assert!(save_embedded_cover(dir.path(), "local_0123456789abcdef", &oversized).is_none());
    }

    #[test]
    fn test_scan_metadata_replaygain_cover_and_incremental_skip() {
        let dir = TempDirGuard::new("metadata");
        let music_dir = dir.path().join("music");
        let covers_dir = dir.path().join("covers");
        fs::create_dir_all(&music_dir).expect("create music dir");

        let audio_path = music_dir.join("track_one.wav");
        let png = minimal_png_bytes();
        write_tagged_wav(
            &audio_path,
            2,
            Some("Midnight Echo"),
            Some("Sora Nova"),
            Some("Obsidian Sessions"),
            Some("-6.4 dB"),
            Some(&png),
        );

        let store = LibraryStore::open_in_memory().expect("open library");
        let canon = canonical_str_for_test(&music_dir);
        let folder = store
            .add_local_folder(&canon, &canon)
            .expect("add local folder");

        let s1 = scan_local_folder(&store, &folder, &covers_dir).expect("first scan");
        assert_eq!(s1.folders_scanned, 1);
        assert_eq!(s1.files_total, 1);
        assert_eq!(s1.added, 1);
        assert_eq!(s1.updated, 0);
        assert_eq!(s1.unchanged, 0);
        assert_eq!(s1.rematched, 0);
        assert_eq!(s1.removed, 0);
        assert_eq!(s1.errors, 0);

        let tracks = store.list_local_tracks().expect("list local tracks");
        assert_eq!(tracks.len(), 1);
        let entry = &tracks[0];
        assert_eq!(entry.track.title, "Midnight Echo");
        assert_eq!(entry.track.artist, "Sora Nova");
        assert_eq!(entry.track.album, "Obsidian Sessions");
        assert_eq!(entry.track.duration_seconds, 2);
        assert_eq!(entry.track.cover_url, "");
        assert_eq!(entry.replaygain_db, Some(-6.4));
        assert!(entry.has_cover);

        let cover_path = store
            .resolve_local_cover_path(&entry.track.id)
            .expect("resolve cover")
            .expect("cover path exists");
        assert!(
            cover_path.ends_with(".png"),
            "expected png extension, got {cover_path}"
        );
        assert!(Path::new(&cover_path).is_file());
        assert_eq!(fs::read(&cover_path).expect("read cover"), png);

        // Second scan must skip lofty parsing and report unchanged.
        let s2 = scan_local_folder(&store, &folder, &covers_dir).expect("second scan");
        assert_eq!(s2.files_total, 1);
        assert_eq!(s2.unchanged, 1);
        assert_eq!(s2.added, 0);
        assert_eq!(s2.updated, 0);
        assert_eq!(s2.rematched, 0);
        assert_eq!(s2.removed, 0);

        // Deleting cover file forces re-parse & recreates cover.
        fs::remove_file(&cover_path).expect("delete extracted cover");
        let s3 = scan_local_folder(&store, &folder, &covers_dir).expect("third scan");
        assert_eq!(s3.updated, 1);
        assert_eq!(s3.unchanged, 0);
        assert!(Path::new(&cover_path).is_file());

        // last_scanned_at must be populated.
        let folders = store.list_local_folders().expect("list folders");
        assert!(folders[0].last_scanned_at.is_some());
    }

    #[test]
    fn test_scan_unique_rename_rematches_likes_and_playlist() {
        let dir = TempDirGuard::new("rematch");
        let music_dir = dir.path().join("music");
        let covers_dir = dir.path().join("covers");
        fs::create_dir_all(&music_dir).expect("create music dir");

        let anchor_path = music_dir.join("01_anchor.wav");
        let orig_path = music_dir.join("02_old_name.wav");
        let png = minimal_png_bytes();
        write_tagged_wav(
            &anchor_path,
            2,
            Some("Anchor Track"),
            Some("Artist A"),
            Some("Album A"),
            None,
            None,
        );
        write_tagged_wav(
            &orig_path,
            2,
            Some("Café Lumière"),
            Some("Élodie"),
            Some("Album B"),
            Some("-3.2 dB"),
            Some(&png),
        );

        let store = LibraryStore::open_in_memory().expect("open library");
        let canon = canonical_str_for_test(&music_dir);
        let folder = store.add_local_folder(&canon, &canon).expect("add folder");

        let s1 = scan_local_folder(&store, &folder, &covers_dir).expect("initial scan");
        assert_eq!(s1.added, 2);

        let tracks = store.list_local_tracks().expect("list local tracks");
        let anchor = tracks
            .iter()
            .find(|t| t.track.title == "Anchor Track")
            .expect("anchor track")
            .track
            .clone();
        let target = tracks
            .iter()
            .find(|t| t.track.title == "Café Lumière")
            .expect("target track")
            .track
            .clone();
        let old_id = target.id.clone();
        let old_cover = store
            .resolve_local_cover_path(&old_id)
            .expect("resolve old cover")
            .expect("old cover present");

        store.set_like(&target, true).expect("like target");
        let pl = store
            .create_playlist("Favorites", "")
            .expect("create playlist");
        store
            .add_track_to_playlist(&pl.id, &anchor)
            .expect("add anchor pos 0");
        store
            .add_track_to_playlist(&pl.id, &target)
            .expect("add target pos 1");

        // Move/rename file on disk.
        let moved_dir = music_dir.join("renamed");
        fs::create_dir_all(&moved_dir).expect("create moved dir");
        let new_path = moved_dir.join("02_new_name.wav");
        fs::rename(&orig_path, &new_path).expect("rename audio file");

        let s2 = scan_local_folder(&store, &folder, &covers_dir).expect("rescan after rename");
        assert_eq!(s2.rematched, 1);
        assert_eq!(s2.added, 0);
        assert_eq!(s2.removed, 0);
        assert_eq!(s2.unchanged, 1);

        let new_id = compute_local_track_id(&canonical_str_for_test(&new_path));
        assert_ne!(old_id, new_id);

        let liked_ids = store.get_liked_track_ids().expect("liked ids");
        assert_eq!(liked_ids, vec![new_id.clone()]);

        let pl_after = store
            .get_playlist(&pl.id)
            .expect("get playlist")
            .expect("playlist exists");
        assert_eq!(pl_after.tracks.len(), 2);
        assert_eq!(pl_after.tracks[0].id, anchor.id);
        assert_eq!(pl_after.tracks[1].id, new_id);

        let new_cover = store
            .resolve_local_cover_path(&new_id)
            .expect("resolve new cover")
            .expect("new cover present");
        assert!(Path::new(&new_cover).is_file());
        assert!(
            !Path::new(&old_cover).exists(),
            "old orphan cover should be deleted"
        );
    }

    #[test]
    fn test_scan_ambiguous_duplicates_do_not_rematch() {
        let dir = TempDirGuard::new("ambiguous");
        let music_dir = dir.path().join("music");
        let covers_dir = dir.path().join("covers");
        fs::create_dir_all(&music_dir).expect("create music dir");

        // Case 1: two identical-tag/size/duration files, both renamed -> must NOT rematch.
        let a1 = music_dir.join("dup1.wav");
        let a2 = music_dir.join("dup2.wav");
        write_tagged_wav(
            &a1,
            2,
            Some("Same Title"),
            Some("Same Artist"),
            Some("Same Album"),
            None,
            None,
        );
        fs::copy(&a1, &a2).expect("copy identical wav");

        // Case 2: untagged files ("Artista sconosciuto" fallback) must NOT rematch either.
        let u1 = music_dir.join("untagged_old.wav");
        write_wav_pcm(&u1, 2);

        let store = LibraryStore::open_in_memory().expect("open library");
        let canon = canonical_str_for_test(&music_dir);
        let folder = store.add_local_folder(&canon, &canon).expect("add folder");

        let s1 = scan_local_folder(&store, &folder, &covers_dir).expect("initial scan");
        assert_eq!(s1.added, 3);

        // Like one of the duplicates to confirm it is NOT transferred falsely.
        let initial_tracks = store.list_local_tracks().expect("list local tracks");
        let dup1_id = compute_local_track_id(&canonical_str_for_test(&a1));
        let dup1 = initial_tracks
            .iter()
            .find(|t| t.track.id == dup1_id)
            .expect("dup1")
            .track
            .clone();
        store.set_like(&dup1, true).expect("like dup1");

        // Check untagged artist_norm is empty in DB.
        let untagged_id = compute_local_track_id(&canonical_str_for_test(&u1));
        let records = store
            .list_local_index_for_folder(folder.id)
            .expect("list records");
        let untagged_rec = records
            .iter()
            .find(|r| r.track_id == untagged_id)
            .expect("untagged record");
        assert_eq!(untagged_rec.artist_norm, "");

        // Rename both duplicates and the untagged file.
        let b1 = music_dir.join("dup1_renamed.wav");
        let b2 = music_dir.join("dup2_renamed.wav");
        let u2 = music_dir.join("untagged_new.wav");
        fs::rename(&a1, &b1).expect("rename dup1");
        fs::rename(&a2, &b2).expect("rename dup2");
        fs::rename(&u1, &u2).expect("rename untagged");

        let s2 = scan_local_folder(&store, &folder, &covers_dir).expect("rescan ambiguous");
        assert_eq!(s2.rematched, 0, "ambiguous/untagged files must not rematch");
        assert_eq!(s2.added, 3);
        assert_eq!(s2.removed, 3);
        assert!(store.get_liked_track_ids().expect("liked ids").is_empty());
    }

    #[test]
    fn test_scan_prunes_deleted_file_and_cover_but_preserves_missing_root_folder() {
        let dir = TempDirGuard::new("prune");
        let music_dir = dir.path().join("music");
        let covers_dir = dir.path().join("covers");
        fs::create_dir_all(&music_dir).expect("create music dir");

        let keep_path = music_dir.join("keep.wav");
        let drop_path = music_dir.join("drop.wav");
        let png = minimal_png_bytes();
        write_tagged_wav(
            &keep_path,
            2,
            Some("Keep Me"),
            Some("Artist Keep"),
            Some("Album"),
            None,
            None,
        );
        write_tagged_wav(
            &drop_path,
            2,
            Some("Drop Me"),
            Some("Artist Drop"),
            Some("Album"),
            None,
            Some(&png),
        );

        let store = LibraryStore::open_in_memory().expect("open library");
        let canon = canonical_str_for_test(&music_dir);
        let folder = store.add_local_folder(&canon, &canon).expect("add folder");

        let s1 = scan_local_folder(&store, &folder, &covers_dir).expect("first scan");
        assert_eq!(s1.added, 2);

        let drop_id = compute_local_track_id(&canonical_str_for_test(&drop_path));
        let drop_cover = store
            .resolve_local_cover_path(&drop_id)
            .expect("resolve drop cover")
            .expect("drop cover exists");
        assert!(Path::new(&drop_cover).is_file());

        // Delete one file -> pruned from DB and cover removed.
        fs::remove_file(&drop_path).expect("delete drop.wav");
        let s2 = scan_local_folder(&store, &folder, &covers_dir).expect("second scan");
        assert_eq!(s2.removed, 1);
        assert_eq!(s2.unchanged, 1);
        assert!(!Path::new(&drop_cover).exists());
        assert_eq!(store.list_local_tracks().expect("list").len(), 1);

        // Remove the entire root folder -> MUST NOT prune indexed tracks, increments errors.
        fs::remove_dir_all(&music_dir).expect("remove root music dir");
        let s3 = scan_all_local_folders(&store, &covers_dir).expect("scan missing root");
        assert_eq!(s3.errors, 1);
        assert_eq!(s3.removed, 0);
        assert_eq!(s3.folders_scanned, 0);
        assert_eq!(
            store
                .list_local_tracks()
                .expect("list after missing root")
                .len(),
            1,
            "missing root folder must preserve indexed tracks"
        );
    }

    #[test]
    fn test_scan_skips_non_audio_mp4_and_falls_back_on_untagged_corrupt_audio() {
        let dir = TempDirGuard::new("mp4_fallback");
        let music_dir = dir.path().join("music");
        let album_dir = music_dir.join("My Fallback Album");
        let covers_dir = dir.path().join("covers");
        fs::create_dir_all(&album_dir).expect("create album dir");

        // Non-audio mp4 should be skipped cleanly.
        let video_mp4 = music_dir.join("video_only.mp4");
        fs::write(&video_mp4, b"not a valid audio mp4").expect("write dummy mp4");

        // Corrupt .ogg should fall back gracefully to filename stem, unknown artist, parent album.
        let corrupt_ogg = album_dir.join("Mystery Song.ogg");
        fs::write(&corrupt_ogg, b"not real ogg bytes").expect("write dummy ogg");

        let store = LibraryStore::open_in_memory().expect("open library");
        let canon = canonical_str_for_test(&music_dir);
        let folder = store.add_local_folder(&canon, &canon).expect("add folder");

        let s = scan_local_folder(&store, &folder, &covers_dir).expect("scan");
        assert_eq!(s.added, 1);
        assert_eq!(s.files_total, 1);
        assert_eq!(s.errors, 0);

        let tracks = store.list_local_tracks().expect("list local tracks");
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].track.title, "Mystery Song");
        assert_eq!(tracks[0].track.artist, UNKNOWN_ARTIST);
        assert_eq!(tracks[0].track.album, "My Fallback Album");
        assert_eq!(tracks[0].track.duration_seconds, 0);
    }

    #[test]
    fn test_scan_preserves_tracks_and_user_data_on_walk_and_metadata_errors() {
        let dir = TempDirGuard::new("walk_meta_errors");
        let music_dir = dir.path().join("music");
        let ok_dir = music_dir.join("ok");
        let locked_dir = music_dir.join("locked");
        let covers_dir = dir.path().join("covers");
        fs::create_dir_all(&ok_dir).expect("create ok dir");
        fs::create_dir_all(&locked_dir).expect("create locked dir");

        let keep_path = ok_dir.join("keep.wav");
        let delete_path = ok_dir.join("delete_me.wav");
        let jazz_path = locked_dir.join("jazz.wav");
        let png = minimal_png_bytes();
        write_tagged_wav(
            &keep_path,
            2,
            Some("Keep Track"),
            Some("Artist Ok"),
            Some("Album Ok"),
            None,
            None,
        );
        write_tagged_wav(
            &delete_path,
            2,
            Some("Delete Track"),
            Some("Artist Del"),
            Some("Album Del"),
            None,
            None,
        );
        write_tagged_wav(
            &jazz_path,
            2,
            Some("Jazz Track"),
            Some("Miles"),
            Some("Kind"),
            None,
            Some(&png),
        );

        let store = LibraryStore::open_in_memory().expect("open library");
        let canon = canonical_str_for_test(&music_dir);
        let folder = store.add_local_folder(&canon, &canon).expect("add folder");

        let initial = scan_local_folder(&store, &folder, &covers_dir).expect("initial scan");
        assert_eq!(initial.added, 3);

        let keep_id = compute_local_track_id(&canonical_str_for_test(&keep_path));
        let jazz_id = compute_local_track_id(&canonical_str_for_test(&jazz_path));
        let tracks = store.list_local_tracks().expect("list tracks");
        let keep_track = tracks
            .iter()
            .find(|t| t.track.id == keep_id)
            .expect("keep track")
            .track
            .clone();
        let jazz_track = tracks
            .iter()
            .find(|t| t.track.id == jazz_id)
            .expect("jazz track")
            .track
            .clone();
        let jazz_cover = store
            .resolve_local_cover_path(&jazz_id)
            .expect("resolve jazz cover")
            .expect("jazz cover exists");

        store.set_like(&keep_track, true).expect("like keep");
        store.set_like(&jazz_track, true).expect("like jazz");
        let pl = store.create_playlist("My Mix", "").expect("create pl");
        store
            .add_track_to_playlist(&pl.id, &keep_track)
            .expect("add keep");
        store
            .add_track_to_playlist(&pl.id, &jazz_track)
            .expect("add jazz");
        store.record_play(&keep_track).expect("play keep");
        store.record_play(&jazz_track).expect("play jazz");

        // Case 1: Subdirectory WalkDir error on music/locked; ok/delete_me.wav really deleted.
        fs::remove_file(&delete_path).expect("remove delete_me");
        let s1 = scan_local_folder_with_ops(
            &store,
            &folder,
            &covers_dir,
            vec![
                WalkItem::File(keep_path.clone()),
                WalkItem::Error(Some(locked_dir.clone())),
            ],
            |p| fs::metadata(p),
        )
        .expect("scan case 1");
        assert_eq!(s1.errors, 1);
        assert_eq!(s1.removed, 1);
        assert!(store.resolve_local_file_path(&jazz_id).unwrap().is_some());
        assert!(Path::new(&jazz_cover).is_file());
        assert!(store.get_liked_track_ids().unwrap().contains(&jazz_id));
        assert!(store
            .get_playlist(&pl.id)
            .unwrap()
            .unwrap()
            .tracks
            .iter()
            .any(|t| t.id == jazz_id));
        assert!(store
            .get_recently_played(10)
            .unwrap()
            .iter()
            .any(|t| t.id == jazz_id));

        // Case 2: fs::metadata error on indexed file keep.wav.
        let keep_clone = keep_path.clone();
        let s2 = scan_local_folder_with_ops(
            &store,
            &folder,
            &covers_dir,
            vec![
                WalkItem::File(keep_path.clone()),
                WalkItem::File(jazz_path.clone()),
            ],
            move |p| {
                if p == keep_clone.as_path() {
                    Err(std::io::Error::new(
                        std::io::ErrorKind::PermissionDenied,
                        "locked",
                    ))
                } else {
                    fs::metadata(p)
                }
            },
        )
        .expect("scan case 2");
        assert_eq!(s2.errors, 1);
        assert_eq!(s2.removed, 0);
        assert!(store.resolve_local_file_path(&keep_id).unwrap().is_some());
        assert!(store.get_liked_track_ids().unwrap().contains(&keep_id));
        assert!(store
            .get_playlist(&pl.id)
            .unwrap()
            .unwrap()
            .tracks
            .iter()
            .any(|t| t.id == keep_id));
        assert!(store
            .get_recently_played(10)
            .unwrap()
            .iter()
            .any(|t| t.id == keep_id));

        // Case 3: Pathless WalkDir error skips ALL pruning even if keep.wav is absent.
        let s3 = scan_local_folder_with_ops(
            &store,
            &folder,
            &covers_dir,
            vec![WalkItem::File(jazz_path), WalkItem::Error(None)],
            |p| fs::metadata(p),
        )
        .expect("scan case 3");
        assert_eq!(s3.errors, 1);
        assert_eq!(s3.removed, 0);
        assert!(store.resolve_local_file_path(&keep_id).unwrap().is_some());
        assert!(store.get_liked_track_ids().unwrap().contains(&keep_id));
        assert!(store
            .get_playlist(&pl.id)
            .unwrap()
            .unwrap()
            .tracks
            .iter()
            .any(|t| t.id == keep_id));
        assert!(store
            .get_recently_played(10)
            .unwrap()
            .iter()
            .any(|t| t.id == keep_id));
    }

    #[test]
    fn remove_cover_if_inside_rejects_noncanonical_raw_fallback_and_symlinks() {
        let dir = TempDirGuard::new("cov_remove_guard");
        let outside = dir.path.join("outside.png");
        fs::write(&outside, b"OUTSIDE_DATA").expect("write outside");

        // Missing covers_dir must never fall back to raw path comparison or delete outside files.
        let missing_dir = dir.path.join("missing_covers");
        let traversal_from_missing = missing_dir.join("..").join("outside.png");
        remove_cover_if_inside(&missing_dir, &traversal_from_missing.to_string_lossy());
        assert!(
            outside.exists(),
            "outside file must never be deleted when covers_dir does not exist"
        );

        // Existing covers_dir with .. traversal (direct and via nonexistent subdir) must not escape.
        let covers_dir = dir.path.join("covers");
        fs::create_dir_all(&covers_dir).expect("create covers");
        let direct_escape = covers_dir.join("..").join("outside.png");
        remove_cover_if_inside(&covers_dir, &direct_escape.to_string_lossy());
        assert!(
            outside.exists(),
            "outside file must never be deleted via .."
        );
        let nested_escape = covers_dir
            .join("missing_sub")
            .join("..")
            .join("..")
            .join("outside.png");
        remove_cover_if_inside(&covers_dir, &nested_escape.to_string_lossy());
        assert!(
            outside.exists(),
            "outside file must never be deleted via nested .."
        );

        // Valid cover inside an existing covers_dir IS deleted, sibling outside is kept.
        let inside = covers_dir.join("local_valid.png");
        fs::write(&inside, b"INSIDE_DATA").expect("write inside");
        remove_cover_if_inside(&covers_dir, &inside.to_string_lossy());
        assert!(
            !inside.exists(),
            "valid cover inside covers_dir should be removed"
        );
        remove_cover_if_inside(&covers_dir, &outside.to_string_lossy());
        assert!(outside.exists(), "outside file must never be removed");

        // Best-effort symlink checks when the OS allows creating symlinks.
        let sym_cover = covers_dir.join("local_sym.png");
        #[cfg(windows)]
        let sym_file_ok = std::os::windows::fs::symlink_file(&outside, &sym_cover).is_ok();
        #[cfg(unix)]
        let sym_file_ok = std::os::unix::fs::symlink(&outside, &sym_cover).is_ok();
        #[cfg(not(any(windows, unix)))]
        let sym_file_ok = false;

        if sym_file_ok {
            let png_bytes = b"\x89PNG\r\n\x1a\nPAYLOAD";
            let pic = Picture::from_reader(&mut &png_bytes[..]).expect("picture");
            assert!(
                save_embedded_cover(&covers_dir, "local_sym", &pic).is_none(),
                "save_embedded_cover must refuse to overwrite symlink target"
            );
            assert_eq!(fs::read(&outside).unwrap(), b"OUTSIDE_DATA");

            remove_cover_if_inside(&covers_dir, &sym_cover.to_string_lossy());
            assert!(
                sym_cover.symlink_metadata().is_ok(),
                "remove_cover_if_inside must refuse to remove symlinks"
            );
            assert!(outside.exists());
        }

        let sym_dir = dir.path.join("sym_covers");
        let outside_dir = dir.path.join("outside_dir");
        fs::create_dir_all(&outside_dir).expect("create outside_dir");
        #[cfg(windows)]
        let sym_dir_ok = std::os::windows::fs::symlink_dir(&outside_dir, &sym_dir).is_ok();
        #[cfg(unix)]
        let sym_dir_ok = std::os::unix::fs::symlink(&outside_dir, &sym_dir).is_ok();
        #[cfg(not(any(windows, unix)))]
        let sym_dir_ok = false;

        if sym_dir_ok {
            let png_bytes = b"\x89PNG\r\n\x1a\nDIRSYM";
            let pic = Picture::from_reader(&mut &png_bytes[..]).expect("picture");
            assert!(
                save_embedded_cover(&sym_dir, "local_dirsym", &pic).is_none(),
                "save_embedded_cover must refuse symlink covers_dir"
            );
            assert!(fs::read_dir(&outside_dir).unwrap().next().is_none());
        }
    }

    #[test]
    fn save_embedded_cover_writes_atomically_and_leaves_no_tmp_files() {
        let dir = TempDirGuard::new("cov_atomic");
        let covers_dir = dir.path.join("covers");
        let png_v1 = b"\x89PNG\r\n\x1a\nVERSION1";
        let png_v2 = b"\x89PNG\r\n\x1a\nVERSION2_LONGER";
        let pic_v1 = Picture::from_reader(&mut &png_v1[..]).expect("pic v1");
        let pic_v2 = Picture::from_reader(&mut &png_v2[..]).expect("pic v2");

        let p1 = save_embedded_cover(&covers_dir, "local_atomic", &pic_v1).expect("save v1");
        assert_eq!(fs::read(&p1).unwrap(), png_v1);
        let p2 = save_embedded_cover(&covers_dir, "local_atomic", &pic_v2).expect("save v2");
        assert_eq!(p1, p2);
        assert_eq!(fs::read(&p2).unwrap(), png_v2);

        let entries: Vec<String> = fs::read_dir(&covers_dir)
            .unwrap()
            .filter_map(|e| e.ok())
            .map(|e| e.file_name().to_string_lossy().to_string())
            .collect();
        assert_eq!(entries, vec!["local_atomic.png"]);
    }

    #[test]
    fn scan_all_local_folders_rematches_moved_track_across_folders_preserving_metadata() {
        let dir = TempDirGuard::new("cross_folder_rematch");
        let inbox_dir = dir.path.join("inbox");
        let archive_dir = dir.path.join("archive");
        let covers_dir = dir.path.join("covers");
        fs::create_dir_all(&inbox_dir).expect("create inbox");
        fs::create_dir_all(&archive_dir).expect("create archive");

        let song_in_inbox = inbox_dir.join("moved_song.wav");
        let song_in_archive = archive_dir.join("moved_song.wav");
        let png = minimal_png_bytes();
        write_tagged_wav(
            &song_in_inbox,
            2,
            Some("Cross Folder Hit"),
            Some("Mover Artist"),
            Some("Transit Album"),
            Some("-3.5 dB"),
            Some(&png),
        );

        let store = LibraryStore::open_in_memory().expect("open library");
        let inbox_canon = canonical_str_for_test(&inbox_dir);
        let archive_canon = canonical_str_for_test(&archive_dir);
        let inbox = store
            .add_local_folder(&inbox_canon, &inbox_canon)
            .expect("add inbox");
        let archive = store
            .add_local_folder(&archive_canon, &archive_canon)
            .expect("add archive");

        let s1 = scan_all_local_folders(&store, &covers_dir).expect("initial scan");
        assert_eq!(s1.folders_scanned, 2);
        assert_eq!(s1.added, 1);

        let initial_tracks = store.list_local_tracks().expect("initial locals");
        assert_eq!(initial_tracks.len(), 1);
        assert_eq!(initial_tracks[0].folder_id, inbox.id);
        let orig_track = initial_tracks[0].track.clone();
        store.set_like(&orig_track, true).expect("like");
        let pl = store.create_playlist("Moved", "").expect("pl");
        store
            .add_track_to_playlist(&pl.id, &orig_track)
            .expect("add");
        store.record_play(&orig_track).expect("play");

        // Move file from Inbox -> Archive.
        fs::rename(&song_in_inbox, &song_in_archive).expect("move across folders");

        let s2 = scan_all_local_folders(&store, &covers_dir).expect("rescan after move");
        assert_eq!(s2.folders_scanned, 2);
        assert_eq!(s2.rematched, 1, "expected cross-folder rematch");
        assert_eq!(s2.removed, 0, "must not remove moved track");
        assert_eq!(s2.added, 0, "must not re-add moved track as new");

        let moved_tracks = store.list_local_tracks().expect("moved locals");
        assert_eq!(moved_tracks.len(), 1);
        assert_eq!(moved_tracks[0].folder_id, archive.id);
        let new_id = moved_tracks[0].track.id.clone();
        assert_ne!(new_id, orig_track.id);
        assert!(store.get_liked_track_ids().unwrap().contains(&new_id));
        assert!(store
            .get_playlist(&pl.id)
            .unwrap()
            .unwrap()
            .tracks
            .iter()
            .any(|t| t.id == new_id));
        assert!(store
            .get_recently_played(10)
            .unwrap()
            .iter()
            .any(|t| t.id == new_id));
    }

    #[test]
    fn test_scan_sanitizes_truncates_metadata_and_skips_zero_byte_files() {
        let dir = TempDirGuard::new("sanitize_zero_byte");
        let music_dir = dir.path.join("music");
        let covers_dir = dir.path.join("covers");
        fs::create_dir_all(&music_dir).expect("create music dir");

        // 0-byte files must be skipped
        fs::write(music_dir.join("empty.mp3"), b"").expect("write empty mp3");
        fs::write(music_dir.join("empty.ogg"), b"").expect("write empty ogg");

        // Non-empty corrupt .ogg must still fall back to filename stem (Decision C1)
        fs::write(music_dir.join("CorruptFallback.ogg"), b"not real ogg").expect("write corrupt");

        // Tagged WAV with oversized title/artist containing control characters
        let long_title = format!("Start\0\x07\x1b\r\n{}", "T".repeat(1200));
        let long_artist = format!("Artist\0\x08\n{}", "A".repeat(900));
        write_tagged_wav(
            &music_dir.join("long_tags.wav"),
            2,
            Some(&long_title),
            Some(&long_artist),
            Some("Clean\x07Album"),
            None,
            None,
        );

        let store = LibraryStore::open_in_memory().expect("open library");
        let canon = canonical_str_for_test(&music_dir);
        let folder = store.add_local_folder(&canon, &canon).expect("add folder");
        let summary = scan_local_folder(&store, &folder, &covers_dir).expect("scan");
        assert_eq!(summary.added, 2, "0-byte files must be skipped");

        let tracks = store.list_local_tracks().expect("list local");
        assert!(
            tracks.iter().any(|t| t.track.title == "CorruptFallback"),
            "Decision C1 corrupt non-MP4 fallback preserved"
        );
        let long_track = tracks
            .iter()
            .find(|t| t.track.title.starts_with("Start"))
            .expect("long_tags track present");
        assert!(long_track.track.title.chars().count() <= 512);
        assert!(long_track.track.artist.chars().count() <= 512);
        assert!(!long_track.track.title.chars().any(char::is_control));
        assert!(!long_track.track.artist.chars().any(char::is_control));
        assert!(!long_track.track.album.chars().any(char::is_control));
    }

    #[test]
    fn test_extract_first_picture_skips_empty_and_oversized_and_picks_first_valid() {
        let png = minimal_png_bytes();
        let jpg = vec![0xFF, 0xD8, 0xFF, 0xE0];

        let mut primary = Tag::new(TagType::Id3v2);
        primary.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Jpeg),
            None,
            Vec::new(),
        ));
        primary.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Jpeg),
            None,
            vec![0xFF; MAX_COVER_BYTES + 1],
        ));
        primary.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Png),
            None,
            png.clone(),
        ));
        primary.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Jpeg),
            None,
            jpg.clone(),
        ));
        let tf_same_tag = TaggedFile::new(
            lofty::file::FileType::Mpeg,
            lofty::properties::FileProperties::default(),
            vec![primary],
        );
        assert_eq!(
            extract_first_picture(&tf_same_tag).map(Picture::data),
            Some(png.as_slice())
        );

        let mut bad_primary = Tag::new(TagType::Id3v2);
        bad_primary.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Jpeg),
            None,
            vec![0xFF; MAX_COVER_BYTES + 1],
        ));
        let mut good_secondary = Tag::new(TagType::Id3v1);
        good_secondary.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Jpeg),
            None,
            jpg.clone(),
        ));
        let tf_second_tag = TaggedFile::new(
            lofty::file::FileType::Mpeg,
            lofty::properties::FileProperties::default(),
            vec![bad_primary, good_secondary],
        );
        assert_eq!(
            extract_first_picture(&tf_second_tag).map(Picture::data),
            Some(jpg.as_slice())
        );

        let mut only_invalid = Tag::new(TagType::Id3v2);
        only_invalid.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Jpeg),
            None,
            Vec::new(),
        ));
        only_invalid.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Jpeg),
            None,
            vec![0xFF; MAX_COVER_BYTES + 1],
        ));
        let tf_none = TaggedFile::new(
            lofty::file::FileType::Mpeg,
            lofty::properties::FileProperties::default(),
            vec![only_invalid],
        );
        assert!(extract_first_picture(&tf_none).is_none());
    }
}
