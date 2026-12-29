use std::collections::HashMap;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use serde::Serialize;
use stave_core::catalog::{clean_artist_name, normalize_artist_name};
use stave_core::{
    enrich_and_import_playlist, export_backup_to_zip, import_backup_from_path,
    import_playlist_from_url_preview, scan_all_local_folders, scan_local_folder, Album, Artist,
    BackupImportMode, BackupImportSummary, CatalogClient, DailyMix, DesktopSettings,
    DiagnosticsBuffer, DownloadedTrackEntry, GenreId, GenreOverview, LibrarySnapshot, LibraryStore,
    ListeningEventKind, ListeningStats, LocalScanSummary, LrcLibClient, LyricsResult,
    PlaybackSession, Playlist, PlaylistImportSummary, PlaylistUrlClient, PlaylistUrlPreview,
    StreamResolver, Track,
};
use tauri::{Emitter, Manager, State, WebviewWindow};

use crate::discord_rpc::{DiscordActivity, DiscordRpcController};
use crate::downloads::DownloadManager;
use crate::i18n::{encode_i18n_msg, NativeLocaleState, NativeLocaleStrings};
use crate::party::{track_to_party_json, PartyManager, PartyTrack, PartyUiState};
use crate::playback::controller::{PlaybackController, PlaybackSnapshot};
use crate::playback::queue::SleepTimerMode;
use crate::proxy::{sanitize_track_for_persistence, ProxyState};
use crate::smtc::SmtcController;
use crate::tray::TrayController;
use crate::updater::{
    check_for_updates, download_and_verify_installer, DesktopUpdateInfo, DesktopUpdateProgress,
};
use crate::youtube_auth::{
    clear_from_keyring, save_to_keyring, status_from_resolver, validate_credentials,
    DesktopYouTubeAuthStatus,
};

const MAX_PLAYLIST_IMPORT_BYTES: u64 = 10 * 1024 * 1024;
const HOME_CHART_LIMIT: usize = 15;
const HOME_RECENTLY_PLAYED_LIMIT: usize = 20;
const GENRE_CACHE_TTL: Duration = Duration::from_secs(20 * 60);
const CATALOG_PLAYLIST_CACHE_TTL: Duration = Duration::from_secs(20 * 60);
const GENRE_KV_PREFIX: &str = "genre_cache_v1:";
const CATALOG_PLAYLIST_KV_PREFIX: &str = "catalog_playlist_v1:";

pub struct AppState {
    pub catalog: Arc<CatalogClient>,
    pub playlist_url: Arc<PlaylistUrlClient>,
    pub resolver: Arc<StreamResolver>,
    pub lyrics: Arc<LrcLibClient>,
    pub library: Arc<LibraryStore>,
    pub diagnostics: Arc<DiagnosticsBuffer>,
    pub proxy: Arc<ProxyState>,
    pub smtc: Arc<SmtcController>,
    pub tray: Arc<TrayController>,
    pub party: Arc<PartyManager>,
    pub downloads: Arc<DownloadManager>,
    pub discord_rpc: Arc<DiscordRpcController>,
    pub playback: Arc<PlaybackController>,
    pub native_locale: Arc<NativeLocaleState>,
    pub data_dir: PathBuf,
    pub gpu_compositing_disabled_this_session: bool,
    pub ui_resume_state: std::sync::Mutex<crate::window_state::UiResumeState>,
    pub local_covers_dir: PathBuf,
    pub backup_media_dir: PathBuf,
    pub genre_cache: Mutex<HashMap<String, (Instant, GenreOverview)>>,
    pub playlist_cache: Mutex<HashMap<String, (Instant, Playlist)>>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ArtistDetails {
    pub artist: Artist,
    pub top_tracks: Vec<Track>,
    pub albums: Vec<Album>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct HomeFeed {
    pub italian_chart: Vec<Track>,
    pub global_chart: Vec<Track>,
    pub recently_played: Vec<Track>,
    pub local_track_count: usize,
    pub charts_error: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CatalogSearchResult {
    pub tracks: Vec<Track>,
    pub albums: Vec<Album>,
    pub artists: Vec<Artist>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProxyDiagnosticsSnapshot {
    pub proxy_port: u16,
    pub smtc_status: String,
    pub smtc_events: Vec<String>,
    pub core_logs: String,
}

fn redacted_err(err: impl std::fmt::Display) -> String {
    stave_core::redact_sensitive_data(&err.to_string())
}

#[tauri::command]
pub async fn search_catalog(
    state: State<'_, AppState>,
    query: String,
    limit: Option<usize>,
) -> Result<CatalogSearchResult, String> {
    let trimmed = query.trim();
    if trimmed.is_empty() {
        return Ok(CatalogSearchResult {
            tracks: Vec::new(),
            albums: Vec::new(),
            artists: Vec::new(),
        });
    }
    let effective_limit = limit.unwrap_or(15).clamp(1, 50);
    let (tracks_res, albums_res, artists_res) = tokio::join!(
        state.catalog.search_tracks(trimmed, effective_limit),
        state.catalog.search_albums(trimmed, effective_limit),
        state.catalog.search_artists(trimmed, effective_limit),
    );
    Ok(CatalogSearchResult {
        tracks: tracks_res.map_err(redacted_err)?,
        albums: albums_res.map_err(redacted_err)?,
        artists: artists_res.map_err(redacted_err)?,
    })
}

async fn fetch_genre_overview_inner(
    state: &AppState,
    genre_id: &str,
    force_refresh: bool,
) -> Result<GenreOverview, String> {
    let parsed = GenreId::from_slug(genre_id)
        .ok_or_else(|| "invalid genre_id".to_string())?;
    let slug = parsed.as_slug();

    if !force_refresh {
        if let Ok(cache) = state.genre_cache.lock() {
            if let Some((stored_at, cached)) = cache.get(slug) {
                if stored_at.elapsed() < GENRE_CACHE_TTL {
                    let mut hit = cached.clone();
                    hit.from_cache = true;
                    hit.is_stale_offline = false;
                    return Ok(hit);
                }
            }
        }
    }

    match state.catalog.get_genre_overview(parsed).await {
        Ok(overview) => {
            if let Ok(mut cache) = state.genre_cache.lock() {
                cache.insert(slug.to_string(), (Instant::now(), overview.clone()));
            }
            if let Ok(json) = serde_json::to_string(&overview) {
                let library = Arc::clone(&state.library);
                let kv_key = format!("{GENRE_KV_PREFIX}{slug}");
                let _ = tokio::task::spawn_blocking(move || {
                    let _ = library.set_kv(&kv_key, &json);
                })
                .await;
            }
            Ok(overview)
        }
        Err(err) => {
            let err_msg = redacted_err(&err);
            let library = Arc::clone(&state.library);
            let kv_key = format!("{GENRE_KV_PREFIX}{slug}");
            let cached_json = tokio::task::spawn_blocking(move || library.get_kv(&kv_key))
                .await
                .ok()
                .and_then(Result::ok)
                .flatten();
            if let Some(raw) = cached_json {
                if let Ok(mut snapshot) = serde_json::from_str::<GenreOverview>(&raw) {
                    snapshot.from_cache = true;
                    snapshot.is_stale_offline = true;
                    snapshot.partial_error = Some(err_msg);
                    return Ok(snapshot);
                }
            }
            Err(err_msg)
        }
    }
}

#[tauri::command]
pub async fn get_genre_overview(
    state: State<'_, AppState>,
    genre_id: String,
    force_refresh: Option<bool>,
) -> Result<GenreOverview, String> {
    fetch_genre_overview_inner(&state, &genre_id, force_refresh.unwrap_or(false)).await
}

async fn fetch_catalog_playlist_inner(
    state: &AppState,
    playlist_id: &str,
    force_refresh: bool,
) -> Result<Playlist, String> {
    let clean_id = playlist_id.trim();
    if clean_id.is_empty() {
        return Err("invalid playlist_id".to_string());
    }

    if !force_refresh {
        if let Ok(cache) = state.playlist_cache.lock() {
            if let Some((stored_at, cached)) = cache.get(clean_id) {
                if stored_at.elapsed() < CATALOG_PLAYLIST_CACHE_TTL {
                    return Ok(cached.clone());
                }
            }
        }
    }

    match state.catalog.get_playlist_details(clean_id).await {
        Ok(playlist) => {
            if let Ok(mut cache) = state.playlist_cache.lock() {
                cache.insert(clean_id.to_string(), (Instant::now(), playlist.clone()));
            }
            if let Ok(json) = serde_json::to_string(&playlist) {
                let library = Arc::clone(&state.library);
                let kv_key = format!("{CATALOG_PLAYLIST_KV_PREFIX}{clean_id}");
                let _ = tokio::task::spawn_blocking(move || {
                    let _ = library.set_kv(&kv_key, &json);
                })
                .await;
            }
            Ok(playlist)
        }
        Err(err) => {
            let err_msg = redacted_err(&err);
            let library = Arc::clone(&state.library);
            let kv_key = format!("{CATALOG_PLAYLIST_KV_PREFIX}{clean_id}");
            let cached_json = tokio::task::spawn_blocking(move || library.get_kv(&kv_key))
                .await
                .ok()
                .and_then(Result::ok)
                .flatten();
            if let Some(raw) = cached_json {
                if let Ok(snapshot) = serde_json::from_str::<Playlist>(&raw) {
                    return Ok(snapshot);
                }
            }
            Err(err_msg)
        }
    }
}

#[tauri::command]
pub async fn get_catalog_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
    force_refresh: Option<bool>,
) -> Result<Playlist, String> {
    fetch_catalog_playlist_inner(&state, &playlist_id, force_refresh.unwrap_or(false)).await
}

async fn inspect_playlist_url_inner(
    state: &AppState,
    url: &str,
) -> Result<PlaylistUrlPreview, String> {
    state
        .playlist_url
        .inspect_url(url)
        .await
        .map_err(redacted_err)
}

#[tauri::command]
pub async fn inspect_playlist_url(
    state: State<'_, AppState>,
    url: String,
) -> Result<PlaylistUrlPreview, String> {
    inspect_playlist_url_inner(&state, &url).await
}

async fn import_playlist_from_preview_inner(
    state: &AppState,
    preview: &PlaylistUrlPreview,
    custom_title: Option<&str>,
) -> Result<PlaylistImportSummary, String> {
    if preview.tracks.is_empty() {
        return Err("playlist preview has no tracks".to_string());
    }
    import_playlist_from_url_preview(&state.library, &state.catalog, preview, custom_title)
        .await
        .map_err(redacted_err)
}

#[tauri::command]
pub async fn import_playlist_from_preview(
    state: State<'_, AppState>,
    preview: PlaylistUrlPreview,
    custom_title: Option<String>,
) -> Result<PlaylistImportSummary, String> {
    import_playlist_from_preview_inner(&state, &preview, custom_title.as_deref()).await
}

#[tauri::command]
pub async fn get_album_tracks(
    state: State<'_, AppState>,
    album_id: String,
) -> Result<Album, String> {
    let album = state
        .catalog
        .get_album_details(album_id.trim())
        .await
        .map_err(redacted_err)?;
    let library = Arc::clone(&state.library);
    let album_for_db = album.clone();
    let _ = tokio::task::spawn_blocking(move || {
        let _ = library.update_saved_album_if_present(&album_for_db);
    })
    .await;
    Ok(album)
}

#[tauri::command]
pub async fn get_track_radio(
    state: State<'_, AppState>,
    track: Track,
    exclude_ids: Vec<String>,
    limit: Option<usize>,
) -> Result<Vec<Track>, String> {
    let effective_limit = limit.unwrap_or(15).clamp(1, 30);
    let exclude: std::collections::HashSet<String> = exclude_ids
        .into_iter()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect();
    let seed_id = track.id.trim().to_string();
    let fetch_limit = effective_limit.saturating_add(exclude.len()).clamp(1, 50);
    let tracks = state
        .catalog
        .fetch_track_radio(&track, fetch_limit)
        .await
        .map_err(redacted_err)?;
    Ok(tracks
        .into_iter()
        .filter(|t| t.id != seed_id && !exclude.contains(&t.id))
        .take(effective_limit)
        .collect())
}

#[tauri::command]
pub async fn resolve_album_tracks(
    state: State<'_, AppState>,
    album_id: Option<String>,
    album_title: String,
    artist_name: String,
) -> Result<Album, String> {
    let trimmed_id = album_id.as_deref().map(str::trim).unwrap_or("");
    let album = if !trimmed_id.is_empty() {
        state
            .catalog
            .get_album_details(trimmed_id)
            .await
            .map_err(redacted_err)?
    } else {
        let title_trimmed = album_title.trim();
        let artist_trimmed = clean_artist_name(artist_name.trim());
        let query = if artist_trimmed.is_empty() {
            title_trimmed.to_string()
        } else {
            format!("{title_trimmed} {artist_trimmed}")
        };
        if query.trim().is_empty() {
            return Err("album title is required".to_string());
        }
        let mut candidates = state
            .catalog
            .search_albums(&query, 5)
            .await
            .map_err(redacted_err)?;
        if candidates.is_empty() && !title_trimmed.is_empty() && query != title_trimmed {
            candidates = state
                .catalog
                .search_albums(title_trimmed, 5)
                .await
                .map_err(redacted_err)?;
        }
        let target_norm = normalize_artist_name(title_trimmed);
        let chosen = candidates
            .iter()
            .find(|a| !target_norm.is_empty() && normalize_artist_name(&a.title) == target_norm)
            .or_else(|| candidates.first())
            .ok_or_else(|| format!("album not found: {title_trimmed}"))?;
        state
            .catalog
            .get_album_details(&chosen.id)
            .await
            .map_err(redacted_err)?
    };

    let library = Arc::clone(&state.library);
    let album_for_db = album.clone();
    let _ = tokio::task::spawn_blocking(move || {
        let _ = library.update_saved_album_if_present(&album_for_db);
    })
    .await;
    Ok(album)
}

#[tauri::command]
pub async fn get_artist_details(
    state: State<'_, AppState>,
    artist_id: Option<String>,
    artist_name: String,
) -> Result<ArtistDetails, String> {
    fetch_artist_details_inner(&state, artist_id, artist_name).await
}

async fn fetch_artist_details_inner(
    state: &AppState,
    artist_id: Option<String>,
    artist_name: String,
) -> Result<ArtistDetails, String> {
    let cleaned_name = clean_artist_name(artist_name.trim());
    let explicit_id = artist_id
        .as_deref()
        .map(str::trim)
        .map(|s| s.strip_prefix("dz_").unwrap_or(s))
        .and_then(|s| s.parse::<u64>().ok())
        .filter(|&id| id > 0);

    let search_query = if !cleaned_name.is_empty() {
        cleaned_name.clone()
    } else {
        artist_name.trim().to_string()
    };

    let (numeric_id, resolved_artist) = if let Some(id) = explicit_id {
        let artist = state
            .catalog
            .get_artist_details(id)
            .await
            .map_err(redacted_err)?;
        (id, artist)
    } else {
        if search_query.is_empty() {
            return Err("artist name is required".to_string());
        }
        let candidates = state
            .catalog
            .search_artists(&search_query, 5)
            .await
            .map_err(redacted_err)?;
        let target_norm = normalize_artist_name(&search_query);
        let chosen = candidates
            .iter()
            .find(|a| normalize_artist_name(&a.name) == target_norm)
            .or_else(|| candidates.first())
            .cloned()
            .ok_or_else(|| format!("artist not found: {search_query}"))?;
        let parsed_id = chosen
            .id
            .trim()
            .strip_prefix("dz_")
            .unwrap_or(chosen.id.trim())
            .parse::<u64>()
            .ok()
            .filter(|&id| id > 0);
        let Some(id) = parsed_id else {
            let top_tracks = match state.catalog.search_tracks(&chosen.name, 20).await {
                Ok(tracks) => tracks,
                Err(err) => {
                    state.diagnostics.log(
                        "catalog",
                        &format!(
                            "Fallback artist track search failed: {}",
                            redacted_err(&err)
                        ),
                    );
                    Vec::new()
                }
            };
            return Ok(ArtistDetails {
                artist: chosen,
                top_tracks,
                albums: Vec::new(),
            });
        };
        (id, chosen)
    };

    let (top_tracks_res, albums_res) = tokio::join!(
        state.catalog.get_artist_top_tracks(numeric_id, 20),
        state.catalog.get_artist_albums(numeric_id, 20),
    );
    let albums = match albums_res {
        Ok(list) => list,
        Err(err) => {
            state.diagnostics.log(
                "catalog",
                &format!(
                    "Failed to fetch artist albums for id={numeric_id}: {}",
                    redacted_err(&err)
                ),
            );
            Vec::new()
        }
    };
    Ok(ArtistDetails {
        artist: resolved_artist,
        top_tracks: top_tracks_res.map_err(redacted_err)?,
        albums,
    })
}

#[tauri::command]
pub async fn toggle_save_album(
    state: State<'_, AppState>,
    mut album: Album,
) -> Result<bool, String> {
    if crate::proxy::is_loopback_url(&album.cover_url) {
        album.cover_url.clear();
    }
    album.tracks = album
        .tracks
        .into_iter()
        .map(sanitize_track_for_persistence)
        .collect();
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || library.toggle_saved_album(&album).map_err(redacted_err))
        .await
        .map_err(|e| redacted_err(format!("toggle_save_album task failed: {e}")))?
}

#[tauri::command]
pub async fn get_artist_top_tracks(
    state: State<'_, AppState>,
    artist_id: String,
    limit: Option<usize>,
) -> Result<Vec<Track>, String> {
    let numeric_id = artist_id
        .trim()
        .parse::<u64>()
        .map_err(|_| redacted_err(format!("invalid artist id: {artist_id}")))?;
    let effective_limit = limit.unwrap_or(20).clamp(1, 50);
    state
        .catalog
        .get_artist_top_tracks(numeric_id, effective_limit)
        .await
        .map_err(redacted_err)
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

fn normalize_folder_path(path: &Path) -> String {
    let resolved = std::fs::canonicalize(path).unwrap_or_else(|_| path.to_path_buf());
    let raw = resolved.to_string_lossy();
    strip_verbatim_drive_prefix(&raw).to_string()
}

fn remove_orphan_covers_safely(covers: Vec<String>, covers_dir: &Path) {
    let Ok(canonical_root) = std::fs::canonicalize(covers_dir) else {
        return;
    };
    for cover in covers {
        let candidate = PathBuf::from(&cover);
        let Ok(canonical_target) = std::fs::canonicalize(&candidate) else {
            continue;
        };
        if canonical_target.starts_with(&canonical_root) && canonical_target.is_file() {
            let _ = std::fs::remove_file(&canonical_target);
        }
    }
}

#[tauri::command]
pub async fn record_track_play(state: State<'_, AppState>, track: Track) -> Result<(), String> {
    let clean = sanitize_track_for_persistence(track);
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || library.record_play(&clean).map_err(redacted_err))
        .await
        .map_err(|e| redacted_err(format!("record_track_play task failed: {e}")))?
}

#[tauri::command]
pub async fn fetch_track_lyrics(
    state: State<'_, AppState>,
    title: String,
    artist: String,
    album: String,
    duration_seconds: i32,
) -> Result<LyricsResult, String> {
    state
        .lyrics
        .fetch_lyrics(&title, &artist, &album, duration_seconds)
        .await
        .map_err(redacted_err)
}

const MAX_SMTC_POSITION_SECS: u64 = i32::MAX as u64;

fn sanitize_smtc_playback_timing(
    duration_seconds: i32,
    position_seconds: f64,
) -> (Option<u64>, Option<u64>) {
    let duration_opt = if duration_seconds > 0 {
        Some(duration_seconds as u64)
    } else {
        None
    };
    let position_opt = if !position_seconds.is_finite() {
        None
    } else {
        let max_secs = duration_opt
            .unwrap_or(MAX_SMTC_POSITION_SECS)
            .min(MAX_SMTC_POSITION_SECS);
        let clamped = position_seconds.clamp(0.0, max_secs as f64).floor() as u64;
        Some(clamped.min(max_secs))
    };
    (duration_opt, position_opt)
}

#[allow(clippy::too_many_arguments)]
#[tauri::command]
pub fn update_playback_state(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    title: String,
    artist: String,
    album: String,
    duration_seconds: i32,
    playing: bool,
    position_seconds: f64,
) -> Result<(), String> {
    let (duration_opt, position_opt) =
        sanitize_smtc_playback_timing(duration_seconds, position_seconds);
    state
        .smtc
        .set_metadata(&title, &artist, &album, duration_opt);
    state.smtc.set_playback(playing, position_opt);
    state.tray.update_playback(&app, &title, &artist, playing);
    state
        .discord_rpc
        .update(if playing && !title.trim().is_empty() {
            Some(DiscordActivity {
                title,
                artist,
                album,
                playing,
                duration_seconds: duration_opt.unwrap_or(0),
                position_seconds: position_opt.unwrap_or(0),
            })
        } else {
            None
        });
    Ok(())
}

#[tauri::command]
pub fn get_proxy_diagnostics(
    state: State<'_, AppState>,
) -> Result<ProxyDiagnosticsSnapshot, String> {
    Ok(ProxyDiagnosticsSnapshot {
        proxy_port: state.proxy.port(),
        smtc_status: state.smtc.status(),
        smtc_events: state.smtc.events(),
        core_logs: state.diagnostics.export_text(),
    })
}

#[tauri::command]
pub async fn get_home_feed(state: State<'_, AppState>) -> Result<HomeFeed, String> {
    build_home_feed(&state).await
}

async fn build_home_feed(state: &AppState) -> Result<HomeFeed, String> {
    let (it_res, global_res) = tokio::join!(
        state.catalog.get_italian_top_chart(HOME_CHART_LIMIT),
        state.catalog.get_top_chart_tracks(0, HOME_CHART_LIMIT),
    );
    let mut errors = Vec::new();
    let italian_chart = match it_res {
        Ok(tracks) => tracks,
        Err(err) => {
            errors.push(format!("IT: {}", redacted_err(err)));
            Vec::new()
        }
    };
    let global_chart = match global_res {
        Ok(tracks) => tracks,
        Err(err) => {
            errors.push(format!("Global: {}", redacted_err(err)));
            Vec::new()
        }
    };
    let library = Arc::clone(&state.library);
    let proxy = Arc::clone(&state.proxy);
    let (recently_played, local_track_count) = tokio::task::spawn_blocking(move || {
        let local_covers = library.list_local_cover_track_ids().unwrap_or_default();
        let recently_played = library
            .get_recently_played(HOME_RECENTLY_PLAYED_LIMIT)
            .map_err(redacted_err)?
            .into_iter()
            .map(|t| proxy.rewrite_track_cover_with_set(t, &local_covers))
            .collect::<Vec<_>>();
        let local_track_count = library.list_local_tracks().map(|v| v.len()).unwrap_or(0);
        Ok::<_, String>((recently_played, local_track_count))
    })
    .await
    .map_err(|e| redacted_err(format!("home feed local lookup failed: {e}")))??;
    let charts_error = if errors.is_empty() {
        None
    } else {
        Some(errors.join(" | "))
    };
    Ok(HomeFeed {
        italian_chart,
        global_chart,
        recently_played,
        local_track_count,
        charts_error,
    })
}

#[tauri::command]
pub async fn get_library_snapshot(state: State<'_, AppState>) -> Result<LibrarySnapshot, String> {
    let library = Arc::clone(&state.library);
    let proxy = Arc::clone(&state.proxy);
    tokio::task::spawn_blocking(move || {
        let mut snapshot = library.snapshot().map_err(redacted_err)?;
        let local_covers = library.list_local_cover_track_ids().map_err(redacted_err)?;
        snapshot.liked_tracks = snapshot
            .liked_tracks
            .into_iter()
            .map(|t| proxy.rewrite_track_cover_with_set(t, &local_covers))
            .collect();
        snapshot.recently_played = snapshot
            .recently_played
            .into_iter()
            .map(|t| proxy.rewrite_track_cover_with_set(t, &local_covers))
            .collect();
        snapshot.playlists = snapshot
            .playlists
            .into_iter()
            .map(|p| proxy.rewrite_playlist_with_set(p, &local_covers))
            .collect();
        snapshot.local_tracks = snapshot
            .local_tracks
            .into_iter()
            .map(|mut entry| {
                entry.track = proxy.rewrite_track_cover_with_set(entry.track, &local_covers);
                entry
            })
            .collect();
        Ok(snapshot)
    })
    .await
    .map_err(|e| redacted_err(format!("library snapshot task failed: {e}")))?
}

#[tauri::command]
pub async fn get_playback_session(state: State<'_, AppState>) -> Result<PlaybackSession, String> {
    let library = Arc::clone(&state.library);
    let proxy = Arc::clone(&state.proxy);
    tokio::task::spawn_blocking(move || {
        let session = library.get_playback_session().map_err(redacted_err)?;
        let local_covers = library.list_local_cover_track_ids().map_err(redacted_err)?;
        let selected_id = usize::try_from(session.current_index)
            .ok()
            .and_then(|idx| session.queue.get(idx))
            .map(|t| t.id.clone());

        let mut filtered_queue = Vec::with_capacity(session.queue.len());
        for track in session.queue {
            if track.id.starts_with("local_") {
                let exists = library
                    .resolve_local_file_path(&track.id)
                    .ok()
                    .flatten()
                    .is_some_and(|p| Path::new(&p).is_file());
                if !exists {
                    continue;
                }
            }
            filtered_queue.push(proxy.rewrite_track_cover_with_set(track, &local_covers));
        }

        let current_index = selected_id
            .as_deref()
            .and_then(|target| filtered_queue.iter().position(|t| t.id == target))
            .and_then(|idx| i32::try_from(idx).ok())
            .unwrap_or(-1);
        let position_seconds = if current_index >= 0 {
            session.position_seconds
        } else {
            0.0
        };

        Ok(PlaybackSession {
            queue: filtered_queue,
            current_index,
            position_seconds,
        })
    })
    .await
    .map_err(|e| redacted_err(format!("get_playback_session task failed: {e}")))?
}

#[tauri::command]
pub async fn save_playback_session(
    state: State<'_, AppState>,
    mut session: PlaybackSession,
) -> Result<PlaybackSession, String> {
    session.queue = session
        .queue
        .into_iter()
        .map(sanitize_track_for_persistence)
        .collect();
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || {
        library
            .save_playback_session(&session)
            .map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("save_playback_session task failed: {e}")))?
}

async fn toggle_like_track_async(library: Arc<LibraryStore>, track: Track) -> Result<bool, String> {
    let clean = sanitize_track_for_persistence(track);
    tokio::task::spawn_blocking(move || library.toggle_like(&clean).map_err(redacted_err))
        .await
        .map_err(|e| redacted_err(format!("toggle_like_track task failed: {e}")))?
}

async fn create_playlist_async(
    library: Arc<LibraryStore>,
    proxy: Arc<ProxyState>,
    title: String,
    description: String,
) -> Result<Playlist, String> {
    tokio::task::spawn_blocking(move || {
        let pl = library
            .create_playlist(&title, &description)
            .map_err(redacted_err)?;
        Ok(proxy.rewrite_playlist_for_ui(pl))
    })
    .await
    .map_err(|e| redacted_err(format!("create_playlist task failed: {e}")))?
}

async fn rename_playlist_async(
    library: Arc<LibraryStore>,
    playlist_id: String,
    title: String,
    description: Option<String>,
) -> Result<bool, String> {
    tokio::task::spawn_blocking(move || {
        library
            .rename_playlist(playlist_id.trim(), &title, description.as_deref())
            .map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("rename_playlist task failed: {e}")))?
}

async fn delete_playlist_async(
    library: Arc<LibraryStore>,
    playlist_id: String,
) -> Result<bool, String> {
    tokio::task::spawn_blocking(move || {
        library
            .delete_playlist(playlist_id.trim())
            .map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("delete_playlist task failed: {e}")))?
}

async fn add_track_to_playlist_async(
    library: Arc<LibraryStore>,
    playlist_id: String,
    track: Track,
) -> Result<bool, String> {
    let clean = sanitize_track_for_persistence(track);
    tokio::task::spawn_blocking(move || {
        library
            .add_track_to_playlist(playlist_id.trim(), &clean)
            .map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("add_track_to_playlist task failed: {e}")))?
}

async fn remove_track_from_playlist_async(
    library: Arc<LibraryStore>,
    playlist_id: String,
    track_id: String,
) -> Result<bool, String> {
    tokio::task::spawn_blocking(move || {
        library
            .remove_track_from_playlist(playlist_id.trim(), track_id.trim())
            .map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("remove_track_from_playlist task failed: {e}")))?
}

async fn reorder_playlist_track_async(
    library: Arc<LibraryStore>,
    proxy: Arc<ProxyState>,
    playlist_id: String,
    track_id: String,
    to_index: usize,
) -> Result<Vec<Track>, String> {
    tokio::task::spawn_blocking(move || {
        let tracks = library
            .reorder_playlist_track(playlist_id.trim(), track_id.trim(), to_index)
            .map_err(redacted_err)?;
        Ok(tracks
            .into_iter()
            .map(|t| proxy.rewrite_track_cover_for_ui(t))
            .collect())
    })
    .await
    .map_err(|e| redacted_err(format!("reorder_playlist_track task failed: {e}")))?
}

async fn clear_recently_played_async(library: Arc<LibraryStore>) -> Result<(), String> {
    tokio::task::spawn_blocking(move || library.clear_recently_played().map_err(redacted_err))
        .await
        .map_err(|e| redacted_err(format!("clear_recently_played task failed: {e}")))?
}

async fn save_desktop_settings_db_async(
    library: Arc<LibraryStore>,
    settings: DesktopSettings,
) -> Result<DesktopSettings, String> {
    tokio::task::spawn_blocking(move || {
        library
            .save_desktop_settings(&settings)
            .map_err(redacted_err)?;
        library.get_desktop_settings().map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("save_desktop_settings task failed: {e}")))?
}

#[tauri::command]
pub async fn toggle_like_track(state: State<'_, AppState>, track: Track) -> Result<bool, String> {
    toggle_like_track_async(Arc::clone(&state.library), track).await
}

#[tauri::command]
pub async fn create_playlist(
    state: State<'_, AppState>,
    title: String,
    description: String,
) -> Result<Playlist, String> {
    create_playlist_async(
        Arc::clone(&state.library),
        Arc::clone(&state.proxy),
        title,
        description,
    )
    .await
}

#[tauri::command]
pub async fn rename_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
    title: String,
    description: Option<String>,
) -> Result<bool, String> {
    rename_playlist_async(Arc::clone(&state.library), playlist_id, title, description).await
}

#[tauri::command]
pub async fn delete_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
) -> Result<bool, String> {
    delete_playlist_async(Arc::clone(&state.library), playlist_id).await
}

#[tauri::command]
pub async fn add_track_to_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
    track: Track,
) -> Result<bool, String> {
    add_track_to_playlist_async(Arc::clone(&state.library), playlist_id, track).await
}

#[tauri::command]
pub async fn remove_track_from_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
    track_id: String,
) -> Result<bool, String> {
    remove_track_from_playlist_async(Arc::clone(&state.library), playlist_id, track_id).await
}

#[tauri::command]
pub async fn reorder_playlist_track(
    state: State<'_, AppState>,
    playlist_id: String,
    track_id: String,
    to_index: usize,
) -> Result<Vec<Track>, String> {
    reorder_playlist_track_async(
        Arc::clone(&state.library),
        Arc::clone(&state.proxy),
        playlist_id,
        track_id,
        to_index,
    )
    .await
}

#[tauri::command]
pub async fn clear_recently_played(state: State<'_, AppState>) -> Result<(), String> {
    clear_recently_played_async(Arc::clone(&state.library)).await
}

#[tauri::command]
pub async fn pick_and_add_local_folder(
    state: State<'_, AppState>,
    window: WebviewWindow,
) -> Result<Option<LocalScanSummary>, String> {
    let Some(picked) = rfd::AsyncFileDialog::new()
        .set_parent(&window)
        .pick_folder()
        .await
    else {
        return Ok(None);
    };
    let folder_path = picked.path().to_path_buf();
    let library = Arc::clone(&state.library);
    let covers_dir = state.local_covers_dir.clone();

    let summary = tokio::task::spawn_blocking(move || -> Result<LocalScanSummary, String> {
        let canonical_path = normalize_folder_path(&folder_path);
        let display_path = strip_verbatim_drive_prefix(&folder_path.to_string_lossy()).to_string();
        let folder = library
            .add_local_folder(&display_path, &canonical_path)
            .map_err(redacted_err)?;
        scan_local_folder(&library, &folder, &covers_dir).map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("local folder scan task failed: {e}")))??;

    Ok(Some(summary))
}

#[tauri::command]
pub async fn remove_local_folder(state: State<'_, AppState>, folder_id: i64) -> Result<(), String> {
    let library = Arc::clone(&state.library);
    let covers_dir = state.local_covers_dir.clone();
    tokio::task::spawn_blocking(move || -> Result<(), String> {
        let covers = library
            .remove_local_folder(folder_id)
            .map_err(redacted_err)?;
        remove_orphan_covers_safely(covers, &covers_dir);
        Ok(())
    })
    .await
    .map_err(|e| redacted_err(format!("remove local folder task failed: {e}")))??;
    Ok(())
}

#[tauri::command]
pub async fn rescan_local_folders(state: State<'_, AppState>) -> Result<LocalScanSummary, String> {
    let library = Arc::clone(&state.library);
    let covers_dir = state.local_covers_dir.clone();
    tokio::task::spawn_blocking(move || {
        scan_all_local_folders(&library, &covers_dir).map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("rescan local folders task failed: {e}")))?
}

#[tauri::command]
pub async fn pick_and_export_backup(
    state: State<'_, AppState>,
    window: WebviewWindow,
) -> Result<Option<String>, String> {
    let Some(picked) = rfd::AsyncFileDialog::new()
        .set_parent(&window)
        .add_filter("Stave Backup ZIP", &["zip"])
        .set_file_name("stave_backup.zip")
        .save_file()
        .await
    else {
        return Ok(None);
    };
    let mut output_path = picked.path().to_path_buf();
    if output_path.extension().is_none() {
        output_path.set_extension("zip");
    }
    let file_name = output_path
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("stave_backup.zip")
        .to_string();

    let library = Arc::clone(&state.library);
    let backup_media_dir = state.backup_media_dir.clone();
    tokio::task::spawn_blocking(move || {
        export_backup_to_zip(&library, &output_path, &backup_media_dir).map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("backup export task failed: {e}")))??;

    Ok(Some(file_name))
}

#[tauri::command]
pub async fn pick_and_import_backup(
    state: State<'_, AppState>,
    window: WebviewWindow,
    mode: BackupImportMode,
) -> Result<Option<BackupImportSummary>, String> {
    let Some(picked) = rfd::AsyncFileDialog::new()
        .set_parent(&window)
        .add_filter("Stave Backup", &["zip", "json"])
        .pick_file()
        .await
    else {
        return Ok(None);
    };
    let input_path = picked.path().to_path_buf();
    let library = Arc::clone(&state.library);
    let backup_media_dir = state.backup_media_dir.clone();

    let summary = tokio::task::spawn_blocking(move || {
        import_backup_from_path(&library, &input_path, &backup_media_dir, mode)
            .map_err(redacted_err)
    })
    .await
    .map_err(|e| redacted_err(format!("backup import task failed: {e}")))??;

    Ok(Some(summary))
}

#[tauri::command]
pub async fn pick_and_import_playlist_file(
    state: State<'_, AppState>,
    window: WebviewWindow,
    playlist_title: Option<String>,
) -> Result<Option<PlaylistImportSummary>, String> {
    let locale_strings = state.native_locale.get();
    let Some(picked) = rfd::AsyncFileDialog::new()
        .set_parent(&window)
        .add_filter(
            &locale_strings.dialog_playlist_filter,
            &["csv", "txt", "m3u", "m3u8"],
        )
        .pick_file()
        .await
    else {
        return Ok(None);
    };
    let file_path = picked.path().to_path_buf();
    let default_title = locale_strings.imported_playlist_title;
    let title = playlist_title
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| {
            file_path
                .file_stem()
                .and_then(|s| s.to_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string)
        })
        .unwrap_or(default_title);

    let text = tokio::task::spawn_blocking(move || -> Result<String, String> {
        let file = std::fs::File::open(&file_path)
            .map_err(|e| redacted_err(format!("failed to open playlist: {e}")))?;
        let mut bytes = Vec::new();
        file.take(MAX_PLAYLIST_IMPORT_BYTES + 1)
            .read_to_end(&mut bytes)
            .map_err(|e| redacted_err(format!("failed to read playlist: {e}")))?;
        if bytes.len() as u64 > MAX_PLAYLIST_IMPORT_BYTES {
            return Err("playlist file exceeds 10 MiB limit".to_string());
        }
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    })
    .await
    .map_err(|e| redacted_err(format!("playlist read task failed: {e}")))??;

    let summary = enrich_and_import_playlist(&state.library, &state.catalog, &title, &text)
        .await
        .map_err(redacted_err)?;
    Ok(Some(summary))
}

#[tauri::command]
pub fn sync_native_locale(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    locale: String,
    labels: NativeLocaleStrings,
) -> Result<(), String> {
    state.native_locale.update(&locale, labels);
    state.tray.apply_locale_strings(&app);
    Ok(())
}

#[tauri::command]
pub async fn save_desktop_settings(
    state: State<'_, AppState>,
    settings: DesktopSettings,
) -> Result<DesktopSettings, String> {
    let saved = save_desktop_settings_db_async(Arc::clone(&state.library), settings).await?;
    state.tray.set_close_to_tray(saved.close_to_tray);
    state.discord_rpc.set_enabled(saved.discord_rpc_enabled);
    state.playback.sync_external_settings(&saved);
    Ok(saved)
}

#[tauri::command]
pub fn playback_get_snapshot(state: State<'_, AppState>) -> PlaybackSnapshot {
    state.playback.snapshot()
}

#[tauri::command]
pub fn playback_play_track(state: State<'_, AppState>, track: Track, source_queue: Vec<Track>) {
    state.playback.play_track(track, source_queue);
}

#[tauri::command]
pub fn playback_play_at(state: State<'_, AppState>, index: i32) {
    state.playback.play_at(index);
}

#[tauri::command]
pub fn playback_toggle_play(state: State<'_, AppState>) {
    state.playback.toggle_play();
}

#[tauri::command]
pub fn playback_play(state: State<'_, AppState>) {
    state.playback.play();
}

#[tauri::command]
pub fn playback_pause(state: State<'_, AppState>) {
    state.playback.pause();
}

#[tauri::command]
pub fn playback_stop(state: State<'_, AppState>) {
    state.playback.stop();
}

#[tauri::command]
pub fn playback_next(state: State<'_, AppState>) {
    state.playback.next();
}

#[tauri::command]
pub fn playback_previous(state: State<'_, AppState>) {
    state.playback.prev();
}

#[tauri::command]
pub fn playback_seek(state: State<'_, AppState>, seconds: f64) {
    state.playback.seek(seconds);
}

#[tauri::command]
pub fn playback_set_volume(state: State<'_, AppState>, volume: f64) {
    state.playback.set_volume(volume);
}

#[tauri::command]
pub fn playback_toggle_mute(state: State<'_, AppState>) {
    state.playback.toggle_mute();
}

#[tauri::command]
pub fn playback_toggle_shuffle(state: State<'_, AppState>) {
    state.playback.toggle_shuffle();
}

#[tauri::command]
pub fn playback_cycle_repeat(state: State<'_, AppState>) {
    state.playback.cycle_repeat();
}

#[tauri::command]
pub fn playback_play_next(state: State<'_, AppState>, track: Track) {
    state.playback.play_next(track);
}

#[tauri::command]
pub fn playback_add_to_queue(state: State<'_, AppState>, track: Track) {
    state.playback.add_to_queue(track);
}

#[tauri::command]
pub fn playback_move_queue_item(state: State<'_, AppState>, from_index: i32, to_index: i32) {
    state.playback.move_queue_item(from_index, to_index);
}

#[tauri::command]
pub fn playback_remove_queue_item(state: State<'_, AppState>, index: i32) {
    state.playback.remove_queue_item(index);
}

#[tauri::command]
pub fn playback_clear_upcoming(state: State<'_, AppState>) {
    state.playback.clear_upcoming();
}

#[tauri::command]
pub fn playback_seed_queue_if_empty(state: State<'_, AppState>, tracks: Vec<Track>) {
    state.playback.seed_queue_if_empty(tracks);
}

#[tauri::command]
pub fn playback_start_radio(state: State<'_, AppState>, seed_track: Track) {
    state.playback.start_radio(seed_track);
}

#[tauri::command]
pub fn playback_retry_stream(state: State<'_, AppState>) {
    state.playback.retry_stream();
}

#[tauri::command]
pub fn playback_set_playback_rate(state: State<'_, AppState>, rate: f64) {
    state.playback.set_playback_rate(rate);
}

#[tauri::command]
pub fn playback_cycle_speed(state: State<'_, AppState>) {
    state.playback.cycle_speed();
}

#[tauri::command]
pub fn playback_set_eq(
    state: State<'_, AppState>,
    enabled: bool,
    gains: [f32; 5],
    bass_boost_db: f32,
) {
    state.playback.set_eq(enabled, gains, bass_boost_db);
}

#[tauri::command]
pub fn playback_set_loudness(state: State<'_, AppState>, enabled: bool) {
    state.playback.set_loudness(enabled);
}

#[tauri::command]
pub fn playback_set_autoplay(state: State<'_, AppState>, enabled: bool) {
    state.playback.set_autoplay(enabled);
}

#[tauri::command]
pub fn playback_set_audio_quality(state: State<'_, AppState>, quality: String) {
    state.playback.set_audio_quality(quality);
}

#[tauri::command]
pub fn playback_set_sleep_timer(
    state: State<'_, AppState>,
    mode: SleepTimerMode,
    minutes: Option<u32>,
) {
    state.playback.set_sleep_timer(mode, minutes);
}

#[cfg(any(debug_assertions, feature = "e2e"))]
#[tauri::command]
pub fn trigger_403_recovery_test(
    state: State<'_, AppState>,
    #[allow(unused_variables)] track_key: String,
) -> Result<bool, String> {
    Ok(state.playback.arm_native_force_403_once())
}

#[tauri::command]
pub fn playback_set_fft_subscription(state: State<'_, AppState>, subscribed: bool) {
    state.playback.set_fft_subscribed(subscribed);
}

fn to_party_track(track: &Track) -> PartyTrack {
    PartyTrack {
        id: track.id.clone(),
        title: track.title.clone(),
        artist: track.artist.clone(),
        album: track.album.clone(),
        cover_url: track.cover_url.clone(),
        duration_seconds: track.duration_seconds.clamp(0, 24 * 60 * 60),
    }
}

#[tauri::command]
pub fn party_get_state(state: State<'_, AppState>) -> PartyUiState {
    state.party.get_state()
}

#[tauri::command]
pub fn party_create_room(
    state: State<'_, AppState>,
    display_name: String,
    initial_track: Option<Track>,
    initial_pos_ms: Option<i64>,
    initial_playing: Option<bool>,
) -> Result<PartyUiState, String> {
    let initial = initial_track.as_ref().map(to_party_track);
    state
        .party
        .create_room(
            display_name,
            initial,
            initial_pos_ms.unwrap_or(0),
            initial_playing.unwrap_or(false),
        )
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_join_room(
    state: State<'_, AppState>,
    room_code: String,
    display_name: String,
) -> Result<PartyUiState, String> {
    state
        .party
        .join_room(room_code, display_name)
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_leave_room(state: State<'_, AppState>) -> PartyUiState {
    state.party.leave_room()
}

#[tauri::command]
pub fn party_add_track(state: State<'_, AppState>, track: Track) -> Result<PartyUiState, String> {
    let p_track = to_party_track(&track);
    state
        .party
        .dispatch_action(
            "add_track",
            serde_json::json!({ "track": track_to_party_json(&p_track) }),
        )
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_play_track_now(
    state: State<'_, AppState>,
    track: Track,
) -> Result<PartyUiState, String> {
    let p_track = to_party_track(&track);
    state
        .party
        .dispatch_action(
            "host_play_track",
            serde_json::json!({ "track": track_to_party_json(&p_track) }),
        )
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_play_queue_item(
    state: State<'_, AppState>,
    queue_item_id: String,
) -> Result<PartyUiState, String> {
    state
        .party
        .dispatch_action(
            "play_track",
            serde_json::json!({ "queueItemId": queue_item_id }),
        )
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_remove_track(
    state: State<'_, AppState>,
    queue_item_id: String,
) -> Result<PartyUiState, String> {
    state
        .party
        .dispatch_action(
            "remove_track",
            serde_json::json!({ "queueItemId": queue_item_id }),
        )
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_move_track(
    state: State<'_, AppState>,
    queue_item_id: String,
    to_index: usize,
) -> Result<PartyUiState, String> {
    state
        .party
        .dispatch_action(
            "move_track",
            serde_json::json!({ "queueItemId": queue_item_id, "toIndex": to_index }),
        )
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_toggle_play_pause(
    state: State<'_, AppState>,
    is_playing: Option<bool>,
    position_ms: Option<i64>,
) -> Result<PartyUiState, String> {
    let mut payload = serde_json::Map::new();
    if let Some(p) = is_playing {
        payload.insert("isPlaying".to_string(), serde_json::Value::Bool(p));
    }
    if let Some(ms) = position_ms {
        payload.insert("positionMs".to_string(), serde_json::Value::from(ms.max(0)));
    }
    state
        .party
        .dispatch_action("play_pause", serde_json::Value::Object(payload))
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_stop(state: State<'_, AppState>) -> Result<PartyUiState, String> {
    state
        .party
        .dispatch_action("stop", serde_json::json!({}))
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_next(state: State<'_, AppState>) -> Result<PartyUiState, String> {
    state
        .party
        .dispatch_action("next", serde_json::json!({}))
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_previous(state: State<'_, AppState>) -> Result<PartyUiState, String> {
    state
        .party
        .dispatch_action("previous", serde_json::json!({}))
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_set_permissions(
    state: State<'_, AppState>,
    allow_guest_controls: bool,
) -> Result<PartyUiState, String> {
    state
        .party
        .dispatch_action(
            "set_permissions",
            serde_json::json!({ "allowGuestControls": allow_guest_controls }),
        )
        .map_err(redacted_err)
}

#[tauri::command]
pub fn party_set_listen_along(state: State<'_, AppState>, enabled: bool) -> PartyUiState {
    state.party.set_listen_along(enabled)
}

#[tauri::command]
pub fn party_sync_host_playback(
    state: State<'_, AppState>,
    queue_item_id: Option<String>,
    is_playing: bool,
    position_ms: i64,
    duration_seconds: Option<i32>,
) {
    state
        .party
        .sync_host_playback(queue_item_id, is_playing, position_ms, duration_seconds);
}

#[tauri::command]
pub async fn record_listening_event(
    state: State<'_, AppState>,
    track: Track,
    listened_seconds: i32,
    event_type: ListeningEventKind,
) -> Result<(), String> {
    let library = Arc::clone(&state.library);
    let sanitized = sanitize_track_for_persistence(track);
    tokio::task::spawn_blocking(move || {
        library
            .record_listening_event(&sanitized, listened_seconds, event_type)
            .map_err(redacted_err)
    })
    .await
    .map_err(redacted_err)?
}

#[tauri::command]
pub async fn get_listening_stats(
    state: State<'_, AppState>,
    range_days: u32,
    tz_offset_minutes: Option<i32>,
) -> Result<ListeningStats, String> {
    let library = Arc::clone(&state.library);
    let tz = tz_offset_minutes.unwrap_or(0);
    tokio::task::spawn_blocking(move || {
        library
            .get_listening_stats_with_tz(range_days, tz)
            .map_err(redacted_err)
    })
    .await
    .map_err(redacted_err)?
}

#[tauri::command]
pub async fn get_daily_mixes(
    state: State<'_, AppState>,
    utc_day_seed: Option<i64>,
) -> Result<Vec<DailyMix>, String> {
    let library = Arc::clone(&state.library);
    let day_seed = utc_day_seed.unwrap_or_else(|| {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| (d.as_secs() / 86_400) as i64)
            .unwrap_or(0)
    });
    tokio::task::spawn_blocking(move || library.get_daily_mixes(day_seed).map_err(redacted_err))
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub async fn download_track(
    state: State<'_, AppState>,
    track: Track,
) -> Result<DownloadedTrackEntry, String> {
    let quality = state.playback.audio_quality();
    let clean = sanitize_track_for_persistence(track);
    let mgr = Arc::clone(&state.downloads);
    // Detach download onto runtime so destroying WebView2 mid-download never aborts it.
    tauri::async_runtime::spawn(async move {
        mgr.download_track(clean, quality)
            .await
            .map_err(redacted_err)
    })
    .await
    .map_err(redacted_err)?
}

#[tauri::command]
pub fn list_active_downloads(
    state: State<'_, AppState>,
) -> Vec<crate::downloads::DownloadProgressEvent> {
    state.downloads.active_downloads()
}

#[tauri::command]
pub fn get_ui_resume_state(state: State<'_, AppState>) -> crate::window_state::UiResumeState {
    state
        .ui_resume_state
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
}

#[tauri::command]
pub fn set_ui_resume_state(
    state: State<'_, AppState>,
    active_view: String,
    active_library_tab: String,
) -> crate::window_state::UiResumeState {
    let clean = crate::window_state::UiResumeState::sanitized(&active_view, &active_library_tab);
    *state
        .ui_resume_state
        .lock()
        .unwrap_or_else(|e| e.into_inner()) = clean.clone();
    clean
}

#[tauri::command]
pub fn report_ui_reopen_phase(state: State<'_, AppState>, phase: String) {
    let snap = state.playback.snapshot();
    state.tray.report_reopen_phase(
        &state.data_dir,
        phase.trim(),
        snap.current_time,
        snap.is_playing,
    );
}

#[tauri::command]
pub async fn remove_downloaded_track(
    state: State<'_, AppState>,
    track_id: String,
) -> Result<bool, String> {
    let mgr = Arc::clone(&state.downloads);
    tokio::task::spawn_blocking(move || mgr.remove_download(&track_id))
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub async fn clear_all_downloads(state: State<'_, AppState>) -> Result<usize, String> {
    let mgr = Arc::clone(&state.downloads);
    tokio::task::spawn_blocking(move || mgr.clear_all())
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub async fn list_downloaded_tracks(
    state: State<'_, AppState>,
) -> Result<Vec<DownloadedTrackEntry>, String> {
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || library.list_downloaded_tracks().map_err(redacted_err))
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub async fn pick_and_set_playlist_cover(
    state: State<'_, AppState>,
    playlist_id: String,
) -> Result<Option<String>, String> {
    let locale_strings = state.native_locale.get();
    let dialog_title = locale_strings.dialog_choose_cover;
    let images_filter = locale_strings.dialog_images_filter;
    let picked = tokio::task::spawn_blocking(move || {
        rfd::FileDialog::new()
            .set_title(&dialog_title)
            .add_filter(&images_filter, &["png", "jpg", "jpeg", "webp"])
            .pick_file()
    })
    .await
    .map_err(redacted_err)?;
    let Some(src_path) = picked else {
        return Ok(None);
    };
    let backup_media_dir = state.backup_media_dir.clone();
    let library = Arc::clone(&state.library);
    let pid = playlist_id.trim().to_string();
    tokio::task::spawn_blocking(move || {
        let meta = std::fs::symlink_metadata(&src_path).map_err(redacted_err)?;
        if meta.file_type().is_symlink() || !meta.is_file() || meta.len() > 10 * 1024 * 1024 {
            return Err(encode_i18n_msg("rust.commands.invalidImageFile", &[]));
        }
        let ext = src_path
            .extension()
            .and_then(|e| e.to_str())
            .map(|s| s.to_ascii_lowercase())
            .filter(|s| matches!(s.as_str(), "png" | "jpg" | "jpeg" | "webp"))
            .unwrap_or_else(|| "jpg".to_string());
        std::fs::create_dir_all(&backup_media_dir).map_err(redacted_err)?;
        let stem = crate::downloads::safe_download_stem(&pid);
        let file_name = format!("pl_cover_{stem}.{ext}");
        let dest = backup_media_dir.join(&file_name);
        let tmp = backup_media_dir.join(format!("{file_name}.tmp"));
        std::fs::copy(&src_path, &tmp).map_err(redacted_err)?;
        if dest.exists() {
            let _ = std::fs::remove_file(&dest);
        }
        std::fs::rename(&tmp, &dest).map_err(redacted_err)?;
        library
            .set_playlist_custom_cover(&pid, Some(&file_name))
            .map_err(redacted_err)?;
        Ok(Some(file_name))
    })
    .await
    .map_err(redacted_err)?
}

#[tauri::command]
pub async fn clear_playlist_cover(
    state: State<'_, AppState>,
    playlist_id: String,
) -> Result<bool, String> {
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || {
        library
            .set_playlist_custom_cover(&playlist_id, None)
            .map_err(redacted_err)
    })
    .await
    .map_err(redacted_err)?
}

#[tauri::command]
pub async fn pick_and_export_playlist_m3u(
    state: State<'_, AppState>,
    playlist_id: String,
    suggested_name: String,
) -> Result<Option<String>, String> {
    let library = Arc::clone(&state.library);
    let content = tokio::task::spawn_blocking(move || {
        library
            .export_playlist_m3u_content(&playlist_id)
            .map_err(redacted_err)
    })
    .await
    .map_err(redacted_err)??;
    let Some(m3u_text) = content else {
        return Err(encode_i18n_msg("rust.commands.playlistNotFound", &[]));
    };
    let clean_name: String = suggested_name
        .chars()
        .filter(|c| c.is_alphanumeric() || matches!(c, ' ' | '-' | '_'))
        .take(60)
        .collect();
    let default_file = if clean_name.trim().is_empty() {
        "playlist.m3u8".to_string()
    } else {
        format!("{}.m3u8", clean_name.trim())
    };
    let locale_strings = state.native_locale.get();
    let dialog_title = locale_strings.dialog_export_m3u;
    let m3u_filter = locale_strings.dialog_m3u_filter;
    let picked = tokio::task::spawn_blocking(move || {
        rfd::FileDialog::new()
            .set_title(&dialog_title)
            .set_file_name(&default_file)
            .add_filter(&m3u_filter, &["m3u8", "m3u"])
            .save_file()
    })
    .await
    .map_err(redacted_err)?;
    let Some(dest_path) = picked else {
        return Ok(None);
    };
    tokio::task::spawn_blocking(move || {
        std::fs::write(&dest_path, m3u_text.as_bytes()).map_err(redacted_err)?;
        Ok(Some(dest_path.to_string_lossy().to_string()))
    })
    .await
    .map_err(redacted_err)?
}

#[tauri::command]
pub async fn get_recent_searches(state: State<'_, AppState>) -> Result<Vec<String>, String> {
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || library.get_recent_searches().map_err(redacted_err))
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub async fn save_recent_search(
    state: State<'_, AppState>,
    query: String,
) -> Result<Vec<String>, String> {
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || library.push_recent_search(&query).map_err(redacted_err))
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub async fn remove_recent_search(
    state: State<'_, AppState>,
    query: String,
) -> Result<Vec<String>, String> {
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || library.remove_recent_search(&query).map_err(redacted_err))
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub async fn clear_recent_searches(state: State<'_, AppState>) -> Result<(), String> {
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || library.clear_recent_searches().map_err(redacted_err))
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub async fn get_youtube_auth_status(
    state: State<'_, AppState>,
) -> Result<DesktopYouTubeAuthStatus, String> {
    let resolver = Arc::clone(&state.resolver);
    let auth_user = tokio::task::spawn_blocking(|| {
        crate::youtube_auth::load_from_keyring()
            .ok()
            .flatten()
            .map(|c| c.authuser)
            .unwrap_or_else(|| "0".to_string())
    })
    .await
    .unwrap_or_else(|_| "0".to_string());
    Ok(status_from_resolver(&resolver, auth_user))
}

#[tauri::command]
pub async fn save_youtube_auth(
    state: State<'_, AppState>,
    cookie: String,
    sapisid: Option<String>,
    auth_user: Option<String>,
) -> Result<DesktopYouTubeAuthStatus, String> {
    let creds = validate_credentials(&cookie, sapisid.as_deref(), auth_user.as_deref())?;
    let auth_user_out = creds.authuser.clone();
    let creds_for_keyring = creds.clone();
    tokio::task::spawn_blocking(move || save_to_keyring(&creds_for_keyring))
        .await
        .map_err(redacted_err)??;
    state
        .resolver
        .set_youtube_auth(creds)
        .map_err(redacted_err)?;
    Ok(status_from_resolver(&state.resolver, auth_user_out))
}

#[tauri::command]
pub async fn clear_youtube_auth(
    state: State<'_, AppState>,
) -> Result<DesktopYouTubeAuthStatus, String> {
    tokio::task::spawn_blocking(clear_from_keyring)
        .await
        .map_err(redacted_err)??;
    state.resolver.clear_youtube_auth();
    Ok(status_from_resolver(&state.resolver, "0".to_string()))
}

static UPDATE_INSTALL_IN_FLIGHT: AtomicBool = AtomicBool::new(false);

struct UpdateInstallGuard;

impl Drop for UpdateInstallGuard {
    fn drop(&mut self) {
        UPDATE_INSTALL_IN_FLIGHT.store(false, Ordering::SeqCst);
    }
}

#[tauri::command]
pub async fn check_desktop_update() -> DesktopUpdateInfo {
    check_for_updates(None).await
}

#[tauri::command]
pub async fn download_and_install_desktop_update(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
) -> Result<String, String> {
    if UPDATE_INSTALL_IN_FLIGHT
        .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
        .is_err()
    {
        return Err(encode_i18n_msg("rust.updater.alreadyInProgress", &[]));
    }
    let _guard = UpdateInstallGuard;

    let info = check_for_updates(None).await;
    if let Some(err) = info.error {
        return Err(err);
    }
    if !info.update_available {
        return Err(encode_i18n_msg("rust.updater.noUpdateAvailable", &[]));
    }
    let download_url = info
        .download_url
        .ok_or_else(|| encode_i18n_msg("rust.updater.noUpdateAvailable", &[]))?;
    let asset_name = info
        .asset_name
        .ok_or_else(|| encode_i18n_msg("rust.updater.invalidManifest", &[]))?;
    let expected_sha256 = info
        .expected_sha256
        .ok_or_else(|| encode_i18n_msg("rust.updater.missingChecksum", &[]))?;

    let updates_dir = state.data_dir.join("updates");
    let app_for_progress = app.clone();
    let installer_path = download_and_verify_installer(
        &download_url,
        &asset_name,
        &expected_sha256,
        None,
        &updates_dir,
        move |progress| {
            let _ = app_for_progress.emit("desktop-update-progress", &progress);
        },
    )
    .await?;

    let size = info.asset_size.unwrap_or(0);
    let _ = app.emit(
        "desktop-update-progress",
        &DesktopUpdateProgress {
            phase: "launching".to_string(),
            downloaded_bytes: size,
            total_bytes: info.asset_size,
            percent: Some(100),
        },
    );

    #[cfg(target_os = "windows")]
    {
        std::process::Command::new(&installer_path)
            .spawn()
            .map_err(|e| {
                encode_i18n_msg(
                    "rust.updater.launchFailed",
                    &[("detail", e.to_string())],
                )
            })?;
    }
    #[cfg(not(target_os = "windows"))]
    {
        return Err(encode_i18n_msg(
            "rust.updater.launchFailed",
            &[("detail", "unsupported platform".to_string())],
        ));
    }

    let app_for_exit = app.clone();
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_millis(250)).await;
        if let Some(st) = app_for_exit.try_state::<AppState>() {
            st.tray.mark_quitting();
            st.playback.flush_on_shutdown();
            st.smtc.shutdown();
        }
        app_for_exit.exit(0);
    });

    Ok(installer_path.to_string_lossy().to_string())
}

#[tauri::command]
pub async fn toggle_follow_artist(
    state: State<'_, AppState>,
    artist: Artist,
) -> Result<bool, String> {
    let library = Arc::clone(&state.library);
    tokio::task::spawn_blocking(move || library.toggle_follow_artist(&artist).map_err(redacted_err))
        .await
        .map_err(redacted_err)?
}

#[tauri::command]
pub fn get_gpu_compositing_setting(
    state: State<'_, AppState>,
) -> crate::gpu_compositing::GpuCompositingSettingStatus {
    crate::gpu_compositing::build_status(
        &state.data_dir,
        state.gpu_compositing_disabled_this_session,
    )
}

#[tauri::command]
pub fn set_gpu_compositing_setting(
    state: State<'_, AppState>,
    disable: bool,
) -> Result<crate::gpu_compositing::GpuCompositingSettingStatus, String> {
    crate::gpu_compositing::save_pref(&state.data_dir, disable)?;
    Ok(crate::gpu_compositing::build_status(
        &state.data_dir,
        state.gpu_compositing_disabled_this_session,
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::{header, StatusCode};
    use axum::response::{IntoResponse, Response};
    use axum::routing::{get, post};
    use axum::Router;
    use stave_core::{CatalogConfig, StreamConfig};

    async fn mock_deezer_error() -> Response {
        let body = serde_json::json!({
            "error": {
                "code": 500,
                "message": "upstream sig=TOPSEC_SIG&lsig=TOPSEC_LSIG SAPISID=TOPSEC_SAP Bearer TOPSEC_BEARER 203.0.113.99"
            }
        })
        .to_string();
        (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "application/json")],
            body,
        )
            .into_response()
    }

    async fn mock_yt_bot_challenge() -> Response {
        let body = serde_json::json!({
            "playabilityStatus": {
                "status": "LOGIN_REQUIRED",
                "reason": "Sign in to confirm you're not a bot sig=TOPSEC_SIG&lsig=TOPSEC_LSIG SAPISID=TOPSEC_SAP Authorization: Bearer TOPSEC_BEARER 203.0.113.99"
            }
        })
        .to_string();
        (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "application/json")],
            body,
        )
            .into_response()
    }

    #[tokio::test]
    async fn test_commands_redact_secrets_from_errors_and_charts_error() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let router = Router::new()
            .route("/playlist/{id}", get(mock_deezer_error))
            .route("/chart/{id}/tracks", get(mock_deezer_error))
            .route("/youtubei/v1/player", post(mock_yt_bot_challenge));
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, router).await;
        });

        let base = format!("http://127.0.0.1:{port}");
        let diagnostics = Arc::new(DiagnosticsBuffer::new(50));
        let library = Arc::new(LibraryStore::open_in_memory().unwrap());
        let catalog = Arc::new(
            CatalogClient::new(
                CatalogConfig {
                    deezer_base_url: base.clone(),
                    itunes_base_url: base.clone(),
                    allow_insecure_endpoints_for_tests: true,
                    ..CatalogConfig::default()
                },
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let resolver = Arc::new(
            StreamResolver::new(
                StreamConfig {
                    player_url: format!("{base}/youtubei/v1/player"),
                    search_url: format!("{base}/youtubei/v1/search"),
                    visitor_data_url: format!("{base}/sw.js_data"),
                    enable_public_fallbacks: false,
                    allow_insecure_endpoints_for_tests: true,
                    ..StreamConfig::default()
                },
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let lyrics = Arc::new(LrcLibClient::with_defaults(Arc::clone(&diagnostics)).unwrap());
        let tmp_dir =
            std::env::temp_dir().join(format!("stave_cmd_redact_test_{}", std::process::id()));
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let (_proxy_port, proxy, proxy_task) = crate::proxy::start_loopback_proxy(
            Arc::clone(&library),
            tmp_dir.clone(),
            tmp_dir.clone(),
        )
        .await
        .unwrap();

        let smtc = Arc::new(SmtcController::new());
        let tray = Arc::new(TrayController::new(false));
        let party = Arc::new(PartyManager::new(
            tokio::runtime::Handle::current(),
            Arc::clone(&diagnostics),
        ));
        let downloads = Arc::new(
            DownloadManager::new(
                tmp_dir.join("downloads"),
                Arc::clone(&resolver),
                Arc::clone(&library),
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let discord_rpc = DiscordRpcController::new(false);
        let playback =
            PlaybackController::new(crate::playback::controller::PlaybackControllerDeps {
                rt_handle: tokio::runtime::Handle::current(),
                library: Arc::clone(&library),
                catalog: Arc::clone(&catalog),
                resolver: Arc::clone(&resolver),
                proxy: Arc::clone(&proxy),
                downloads: Arc::clone(&downloads),
                diagnostics: Arc::clone(&diagnostics),
                smtc: Arc::clone(&smtc),
                tray: Arc::clone(&tray),
                discord_rpc: Arc::clone(&discord_rpc),
                party: Arc::clone(&party),
                data_dir: tmp_dir.clone(),
                allow_insecure_for_tests: true,
                headless_audio_for_tests: true,
            });
        let state = AppState {
            catalog,
            playlist_url: Arc::new(
                PlaylistUrlClient::with_defaults(Arc::clone(&diagnostics)).unwrap(),
            ),
            resolver: Arc::clone(&resolver),
            lyrics,
            library: Arc::clone(&library),
            diagnostics: Arc::clone(&diagnostics),
            proxy,
            smtc,
            tray,
            party,
            downloads,
            discord_rpc,
            playback,
            native_locale: Arc::new(NativeLocaleState::new("en")),
            data_dir: tmp_dir.clone(),
            gpu_compositing_disabled_this_session: false,
            ui_resume_state: std::sync::Mutex::new(crate::window_state::UiResumeState::default()),
            local_covers_dir: tmp_dir.clone(),
            backup_media_dir: tmp_dir.clone(),
            genre_cache: Mutex::new(HashMap::new()),
            playlist_cache: Mutex::new(HashMap::new()),
        };

        let forbidden = [
            "TOPSEC_SIG",
            "TOPSEC_LSIG",
            "TOPSEC_SAP",
            "TOPSEC_BEARER",
            "203.0.113.99",
        ];

        let stream_err = state
            .resolver
            .resolve_stream_with_quality(
                &Track {
                    id: "dQw4w9WgXcQ".to_string(),
                    title: "Secret Track".to_string(),
                    artist: "Artist".to_string(),
                    ..Track::default()
                },
                &[],
                state.playback.audio_quality(),
            )
            .await
            .map_err(redacted_err)
            .expect_err("expected bot challenge error");
        for secret in forbidden {
            assert!(
                !stream_err.contains(secret),
                "leaked {secret} in stream error: {stream_err}"
            );
        }

        let feed = build_home_feed(&state).await.expect("home feed ok");
        let charts_err = feed.charts_error.expect("expected charts_error");
        for secret in forbidden {
            assert!(
                !charts_err.contains(secret),
                "leaked {secret} in charts_error: {charts_err}"
            );
        }

        proxy_task.abort();
        server_task.abort();
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    async fn run_under_held_tx<F, T>(db_path: &Path, fut: F) -> T
    where
        F: std::future::Future<Output = T>,
    {
        let (locked_tx, locked_rx) = std::sync::mpsc::channel();
        let (release_tx, release_rx) = std::sync::mpsc::channel();
        let db_path = db_path.to_path_buf();
        let holder = std::thread::spawn(move || {
            let conn = rusqlite::Connection::open(&db_path).expect("open holder conn");
            conn.execute_batch("BEGIN IMMEDIATE;")
                .expect("begin immediate");
            locked_tx.send(()).unwrap();
            release_rx.recv().unwrap();
            conn.execute_batch("COMMIT;").expect("commit holder");
        });
        locked_rx.recv().unwrap();

        let (res, _) = tokio::time::timeout(std::time::Duration::from_secs(5), async {
            tokio::join!(fut, async move {
                tokio::task::yield_now().await;
                release_tx.send(()).unwrap();
            })
        })
        .await
        .expect("SQLite command blocked the current_thread Tokio runtime");
        holder.join().unwrap();
        res
    }

    #[tokio::test(flavor = "current_thread")]
    async fn test_sqlite_commands_offload_to_spawn_blocking_without_blocking_runtime() {
        let tmp_dir =
            std::env::temp_dir().join(format!("stave_cmd_async_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp_dir);
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let db_path = tmp_dir.join("lib.sqlite3");
        let library = Arc::new(LibraryStore::open(&db_path).unwrap());
        let diagnostics = Arc::new(DiagnosticsBuffer::new(32));
        let _resolver = Arc::new(
            StreamResolver::new(
                StreamConfig {
                    allow_insecure_endpoints_for_tests: true,
                    ..StreamConfig::default()
                },
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let (_port, proxy, proxy_task) = crate::proxy::start_loopback_proxy(
            Arc::clone(&library),
            tmp_dir.clone(),
            tmp_dir.clone(),
        )
        .await
        .unwrap();

        let t1 = Track {
            id: "async_t1".to_string(),
            title: "Async One".to_string(),
            artist: "Artist".to_string(),
            ..Track::default()
        };
        let t2 = Track {
            id: "async_t2".to_string(),
            title: "Async Two".to_string(),
            artist: "Artist".to_string(),
            ..Track::default()
        };

        assert!(run_under_held_tx(
            &db_path,
            toggle_like_track_async(Arc::clone(&library), t1.clone()),
        )
        .await
        .unwrap());
        let pl = run_under_held_tx(
            &db_path,
            create_playlist_async(
                Arc::clone(&library),
                Arc::clone(&proxy),
                "Async PL".to_string(),
                "Desc".to_string(),
            ),
        )
        .await
        .unwrap();
        assert!(run_under_held_tx(
            &db_path,
            rename_playlist_async(
                Arc::clone(&library),
                pl.id.clone(),
                "Async PL Renamed".to_string(),
                Some("Updated".to_string()),
            ),
        )
        .await
        .unwrap());
        assert!(run_under_held_tx(
            &db_path,
            add_track_to_playlist_async(Arc::clone(&library), pl.id.clone(), t1.clone()),
        )
        .await
        .unwrap());
        assert!(run_under_held_tx(
            &db_path,
            add_track_to_playlist_async(Arc::clone(&library), pl.id.clone(), t2.clone()),
        )
        .await
        .unwrap());
        let reordered = run_under_held_tx(
            &db_path,
            reorder_playlist_track_async(
                Arc::clone(&library),
                Arc::clone(&proxy),
                pl.id.clone(),
                t2.id.clone(),
                0,
            ),
        )
        .await
        .unwrap();
        assert_eq!(reordered[0].id, "async_t2");
        assert!(run_under_held_tx(
            &db_path,
            remove_track_from_playlist_async(Arc::clone(&library), pl.id.clone(), t1.id.clone()),
        )
        .await
        .unwrap());
        assert!(run_under_held_tx(
            &db_path,
            delete_playlist_async(Arc::clone(&library), pl.id.clone()),
        )
        .await
        .unwrap());
        run_under_held_tx(&db_path, clear_recently_played_async(Arc::clone(&library)))
            .await
            .unwrap();
        let saved = run_under_held_tx(
            &db_path,
            save_desktop_settings_db_async(
                Arc::clone(&library),
                DesktopSettings {
                    audio_quality: "high".to_string(),
                    ..DesktopSettings::default()
                },
            ),
        )
        .await
        .unwrap();
        assert_eq!(saved.audio_quality, "high");

        proxy_task.abort();
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    #[tokio::test]
    async fn test_get_artist_details_uses_explicit_id_handles_itunes_fallback_and_logs_redacted_album_error(
    ) {
        let artist_calls = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let search_artist_calls = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let artist_calls_srv = Arc::clone(&artist_calls);
        let search_calls_srv = Arc::clone(&search_artist_calls);

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let router = Router::new()
            .route(
                "/artist/{id}",
                get(move || {
                    let artist_calls_srv = Arc::clone(&artist_calls_srv);
                    async move {
                        artist_calls_srv.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                        (
                            StatusCode::OK,
                            [(header::CONTENT_TYPE, "application/json")],
                            serde_json::json!({
                                "id": 27,
                                "name": "Daft Punk",
                                "picture_xl": "https://cdn.example/dp.jpg",
                                "nb_fan": 5_000_000
                            })
                            .to_string(),
                        )
                    }
                }),
            )
            .route(
                "/artist/{id}/top",
                get(|| async {
                    (
                        StatusCode::OK,
                        [(header::CONTENT_TYPE, "application/json")],
                        serde_json::json!({
                            "data": [{
                                "id": 100,
                                "title": "One More Time",
                                "duration": 320,
                                "artist": { "id": 27, "name": "Daft Punk" },
                                "album": { "id": 10, "title": "Discovery" }
                            }]
                        })
                        .to_string(),
                    )
                }),
            )
            .route(
                "/artist/{id}/albums",
                get(|| async {
                    (
                        StatusCode::OK,
                        [(header::CONTENT_TYPE, "application/json")],
                        serde_json::json!({
                            "error": {
                                "code": 500,
                                "message": "album fail sig=ALB_SEC_SIG Bearer ALB_SEC_BEARER 203.0.113.77"
                            }
                        })
                        .to_string(),
                    )
                }),
            )
            .route(
                "/search/artist",
                get(move || {
                    let search_calls_srv = Arc::clone(&search_calls_srv);
                    async move {
                        search_calls_srv.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                        (
                            StatusCode::OK,
                            [(header::CONTENT_TYPE, "application/json")],
                            serde_json::json!({ "data": [] }).to_string(),
                        )
                    }
                }),
            )
            .route(
                "/search",
                get(|| async {
                    (
                        StatusCode::OK,
                        [(header::CONTENT_TYPE, "application/json")],
                        serde_json::json!({
                            "data": [],
                            "results": [{
                                "artistName": "Indie Only",
                                "collectionId": 999,
                                "artworkUrl100": "https://cdn.example/100x100bb.jpg"
                            }]
                        })
                        .to_string(),
                    )
                }),
            );
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, router).await;
        });

        let base = format!("http://127.0.0.1:{port}");
        let diagnostics = Arc::new(DiagnosticsBuffer::new(50));
        let library = Arc::new(LibraryStore::open_in_memory().unwrap());
        let catalog = Arc::new(
            CatalogClient::new(
                CatalogConfig {
                    deezer_base_url: base.clone(),
                    itunes_base_url: base,
                    allow_insecure_endpoints_for_tests: true,
                    ..CatalogConfig::default()
                },
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let resolver = Arc::new(
            StreamResolver::new(
                StreamConfig {
                    allow_insecure_endpoints_for_tests: true,
                    ..StreamConfig::default()
                },
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let lyrics = Arc::new(LrcLibClient::with_defaults(Arc::clone(&diagnostics)).unwrap());
        let tmp_dir =
            std::env::temp_dir().join(format!("stave_cmd_artist_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp_dir);
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let (_port, proxy, proxy_task) = crate::proxy::start_loopback_proxy(
            Arc::clone(&library),
            tmp_dir.clone(),
            tmp_dir.clone(),
        )
        .await
        .unwrap();

        let smtc = Arc::new(SmtcController::new());
        let tray = Arc::new(TrayController::new(false));
        let party = Arc::new(PartyManager::new(
            tokio::runtime::Handle::current(),
            Arc::clone(&diagnostics),
        ));
        let downloads = Arc::new(
            DownloadManager::new(
                tmp_dir.join("downloads"),
                Arc::clone(&resolver),
                Arc::clone(&library),
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let discord_rpc = DiscordRpcController::new(false);
        let playback =
            PlaybackController::new(crate::playback::controller::PlaybackControllerDeps {
                rt_handle: tokio::runtime::Handle::current(),
                library: Arc::clone(&library),
                catalog: Arc::clone(&catalog),
                resolver: Arc::clone(&resolver),
                proxy: Arc::clone(&proxy),
                downloads: Arc::clone(&downloads),
                diagnostics: Arc::clone(&diagnostics),
                smtc: Arc::clone(&smtc),
                tray: Arc::clone(&tray),
                discord_rpc: Arc::clone(&discord_rpc),
                party: Arc::clone(&party),
                data_dir: tmp_dir.clone(),
                allow_insecure_for_tests: true,
                headless_audio_for_tests: true,
            });
        let state = AppState {
            catalog,
            playlist_url: Arc::new(
                PlaylistUrlClient::with_defaults(Arc::clone(&diagnostics)).unwrap(),
            ),
            resolver: Arc::clone(&resolver),
            lyrics,
            library: Arc::clone(&library),
            diagnostics: Arc::clone(&diagnostics),
            proxy,
            smtc,
            tray,
            party,
            downloads,
            discord_rpc,
            playback,
            native_locale: Arc::new(NativeLocaleState::new("en")),
            data_dir: tmp_dir.clone(),
            gpu_compositing_disabled_this_session: false,
            ui_resume_state: std::sync::Mutex::new(crate::window_state::UiResumeState::default()),
            local_covers_dir: tmp_dir.clone(),
            backup_media_dir: tmp_dir.clone(),
            genre_cache: Mutex::new(HashMap::new()),
            playlist_cache: Mutex::new(HashMap::new()),
        };

        // Subcase 1: explicit Deezer ID uses /artist/27 directly and logs redacted album error
        let dp = fetch_artist_details_inner(&state, Some("27".to_string()), String::new())
            .await
            .expect("explicit artist details");
        assert_eq!(artist_calls.load(std::sync::atomic::Ordering::SeqCst), 1);
        assert_eq!(
            search_artist_calls.load(std::sync::atomic::Ordering::SeqCst),
            0
        );
        assert_eq!(dp.artist.name, "Daft Punk");
        assert_eq!(dp.artist.image_url, "https://cdn.example/dp.jpg");
        assert_eq!(dp.top_tracks.len(), 1);
        assert!(dp.albums.is_empty());
        let diag_text = state.diagnostics.export_text();
        assert!(
            diag_text.contains("albums") || diag_text.contains("artist"),
            "expected album fetch error to be logged in diagnostics, got: {diag_text}"
        );
        for forbidden in ["ALB_SEC_SIG", "ALB_SEC_BEARER", "203.0.113.77"] {
            assert!(
                !diag_text.contains(forbidden),
                "leaked {forbidden} in diagnostics: {diag_text}"
            );
        }

        // Subcase 2: non-numeric iTunes fallback artist succeeds instead of failing invalid id
        let indie = fetch_artist_details_inner(&state, None, "Indie Only".to_string())
            .await
            .expect("iTunes fallback artist must not fail");
        assert!(indie.artist.id.starts_with("itunes_"));
        assert_eq!(indie.artist.name, "Indie Only");

        proxy_task.abort();
        server_task.abort();
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    #[test]
    fn test_sanitize_smtc_playback_timing_clamps_nan_negative_huge_and_over_duration() {
        assert_eq!(
            sanitize_smtc_playback_timing(200, f64::NAN),
            (Some(200), None)
        );
        assert_eq!(sanitize_smtc_playback_timing(0, f64::NAN), (None, None));
        assert_eq!(
            sanitize_smtc_playback_timing(200, f64::INFINITY),
            (Some(200), None)
        );
        assert_eq!(
            sanitize_smtc_playback_timing(200, f64::NEG_INFINITY),
            (Some(200), None)
        );
        assert_eq!(
            sanitize_smtc_playback_timing(200, -1.0),
            (Some(200), Some(0))
        );
        assert_eq!(sanitize_smtc_playback_timing(0, -0.5), (None, Some(0)));
        assert_eq!(
            sanitize_smtc_playback_timing(200, 1e20),
            (Some(200), Some(200))
        );
        assert_eq!(
            sanitize_smtc_playback_timing(0, 1e20),
            (None, Some(i32::MAX as u64))
        );
        assert_eq!(
            sanitize_smtc_playback_timing(200, 250.9),
            (Some(200), Some(200))
        );
        assert_eq!(
            sanitize_smtc_playback_timing(200, 42.9),
            (Some(200), Some(42))
        );
        assert_eq!(sanitize_smtc_playback_timing(-5, 12.7), (None, Some(12)));
    }

    #[tokio::test]
    async fn test_genre_overview_and_catalog_playlist_ttl_cache_and_offline_fallback() {
        use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpListener;

        let fail_all = Arc::new(AtomicBool::new(false));
        let radio_hits = Arc::new(AtomicUsize::new(0));
        let playlist_hits = Arc::new(AtomicUsize::new(0));

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let fail_srv = Arc::clone(&fail_all);
        let radio_hits_srv = Arc::clone(&radio_hits);
        let playlist_hits_srv = Arc::clone(&playlist_hits);

        let server_task = tokio::spawn(async move {
            while let Ok((mut stream, _)) = listener.accept().await {
                let fail_conn = Arc::clone(&fail_srv);
                let radio_conn = Arc::clone(&radio_hits_srv);
                let pl_conn = Arc::clone(&playlist_hits_srv);
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let n = match stream.read(&mut buf).await {
                        Ok(n) if n > 0 => n,
                        _ => return,
                    };
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .and_then(|l| l.split_whitespace().nth(1))
                        .unwrap_or("/");

                    let (status, body) = if fail_conn.load(Ordering::SeqCst) {
                        ("503 Service Unavailable", r#"{"error":"offline"}"#.to_string())
                    } else if path.starts_with("/radio/30991/tracks") {
                        radio_conn.fetch_add(1, Ordering::SeqCst);
                        let tracks: Vec<serde_json::Value> = (1..=20)
                            .map(|i| {
                                serde_json::json!({
                                    "id": 2000 + i,
                                    "title": format!("Track {i}"),
                                    "duration": 180,
                                    "artist": { "id": 100 + i, "name": format!("Artist {i}") },
                                    "album": { "id": 300 + i, "title": format!("Album {i}"), "cover_xl": "https://cdn.example/c.jpg" }
                                })
                            })
                            .collect();
                        ("200 OK", serde_json::json!({ "data": tracks }).to_string())
                    } else if path.starts_with("/chart/116/playlists") {
                        (
                            "200 OK",
                            serde_json::json!({
                                "data": [
                                    { "id": 1724212365, "title": "'90s Rap", "nb_tracks": 50, "user": { "name": "Ayoub - Deezer Rap Editor" } }
                                ]
                            })
                            .to_string(),
                        )
                    } else if path.starts_with("/playlist/1724212365") {
                        pl_conn.fetch_add(1, Ordering::SeqCst);
                        (
                            "200 OK",
                            serde_json::json!({
                                "id": 1724212365,
                                "title": "'90s Rap",
                                "description": "Classic rap",
                                "nb_tracks": 1,
                                "tracks": {
                                    "data": [
                                        {
                                            "id": 999,
                                            "title": "Classic Track",
                                            "duration": 210,
                                            "artist": { "id": 50, "name": "Legend" },
                                            "album": { "id": 60, "title": "LP", "cover_xl": "https://cdn.example/lp.jpg" }
                                        }
                                    ]
                                }
                            })
                            .to_string(),
                        )
                    } else if path.starts_with("/user/")
                        || path.starts_with("/editorial/")
                        || path.starts_with("/chart/")
                    {
                        ("200 OK", r#"{"data":[]}"#.to_string())
                    } else {
                        ("404 Not Found", r#"{}"#.to_string())
                    };

                    let resp = format!(
                        "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                        body.len()
                    );
                    let _ = stream.write_all(resp.as_bytes()).await;
                });
            }
        });

        let tmp_dir = std::env::temp_dir().join(format!(
            "stave_genre_cmd_test_{}_{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let library = Arc::new(LibraryStore::open(&tmp_dir.join("lib.sqlite3")).unwrap());
        let diagnostics = Arc::new(DiagnosticsBuffer::new(32));
        let catalog = Arc::new(
            CatalogClient::new(
                stave_core::CatalogConfig {
                    deezer_base_url: format!("http://127.0.0.1:{port}"),
                    itunes_base_url: format!("http://127.0.0.1:{port}"),
                    allow_insecure_endpoints_for_tests: true,
                    ..stave_core::CatalogConfig::default()
                },
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let resolver = Arc::new(
            StreamResolver::new(
                stave_core::StreamConfig {
                    player_url: format!("http://127.0.0.1:{port}/player"),
                    search_url: format!("http://127.0.0.1:{port}/search"),
                    visitor_data_url: format!("http://127.0.0.1:{port}/vd"),
                    enable_public_fallbacks: false,
                    allow_insecure_endpoints_for_tests: true,
                    ..stave_core::StreamConfig::default()
                },
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let lyrics = Arc::new(
            LrcLibClient::new(
                stave_core::LyricsConfig {
                    base_url: format!("http://127.0.0.1:{port}"),
                    allow_insecure_endpoints_for_tests: true,
                    ..stave_core::LyricsConfig::default()
                },
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let (_proxy_port, proxy, proxy_task) =
            crate::proxy::start_loopback_proxy(Arc::clone(&library), tmp_dir.clone(), tmp_dir.clone())
                .await
                .unwrap();
        let smtc = Arc::new(SmtcController::with_diagnostics(Arc::clone(&diagnostics)));
        let tray = Arc::new(TrayController::new(true));
        let party = Arc::new(PartyManager::new(
            tokio::runtime::Handle::current(),
            Arc::clone(&diagnostics),
        ));
        let downloads = Arc::new(
            DownloadManager::new(
                tmp_dir.join("downloads"),
                Arc::clone(&resolver),
                Arc::clone(&library),
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let discord_rpc = DiscordRpcController::new(false);
        let playback =
            PlaybackController::new(crate::playback::controller::PlaybackControllerDeps {
                rt_handle: tokio::runtime::Handle::current(),
                library: Arc::clone(&library),
                catalog: Arc::clone(&catalog),
                resolver: Arc::clone(&resolver),
                proxy: Arc::clone(&proxy),
                downloads: Arc::clone(&downloads),
                diagnostics: Arc::clone(&diagnostics),
                smtc: Arc::clone(&smtc),
                tray: Arc::clone(&tray),
                discord_rpc: Arc::clone(&discord_rpc),
                party: Arc::clone(&party),
                data_dir: tmp_dir.clone(),
                allow_insecure_for_tests: true,
                headless_audio_for_tests: true,
            });
        let state = AppState {
            catalog,
            playlist_url: Arc::new(
                PlaylistUrlClient::with_defaults(Arc::clone(&diagnostics)).unwrap(),
            ),
            resolver,
            lyrics,
            library,
            diagnostics,
            proxy,
            smtc,
            tray,
            party,
            downloads,
            discord_rpc,
            playback,
            native_locale: Arc::new(NativeLocaleState::new("en")),
            data_dir: tmp_dir.clone(),
            gpu_compositing_disabled_this_session: false,
            ui_resume_state: Mutex::new(crate::window_state::UiResumeState::default()),
            local_covers_dir: tmp_dir.clone(),
            backup_media_dir: tmp_dir.clone(),
            genre_cache: Mutex::new(HashMap::new()),
            playlist_cache: Mutex::new(HashMap::new()),
        };

        // Invalid slug rejected cleanly
        assert_eq!(
            fetch_genre_overview_inner(&state, "invalid_slug", false)
                .await
                .unwrap_err(),
            "invalid genre_id"
        );

        // First call fetches live and populates RAM + kv_meta
        let first = fetch_genre_overview_inner(&state, "hip_hop", false)
            .await
            .expect("first genre fetch");
        assert!(!first.from_cache);
        assert!(!first.is_stale_offline);
        assert_eq!(first.tracks.len(), 20);
        assert_eq!(radio_hits.load(Ordering::SeqCst), 1);

        // Second call hits TTL RAM cache
        let second = fetch_genre_overview_inner(&state, "hip_hop", false)
            .await
            .expect("cached genre fetch");
        assert!(second.from_cache);
        assert!(!second.is_stale_offline);
        assert_eq!(radio_hits.load(Ordering::SeqCst), 1);

        // force_refresh=true refetches live
        let refreshed = fetch_genre_overview_inner(&state, "hip_hop", true)
            .await
            .expect("force refreshed genre fetch");
        assert!(!refreshed.from_cache);
        assert_eq!(radio_hits.load(Ordering::SeqCst), 2);

        // Catalog playlist fetch + cache hit
        let pl1 = fetch_catalog_playlist_inner(&state, "1724212365", false)
            .await
            .expect("first playlist fetch");
        assert_eq!(pl1.title, "'90s Rap");
        assert_eq!(pl1.tracks.len(), 1);
        let hits_after_first = playlist_hits.load(Ordering::SeqCst);
        let pl2 = fetch_catalog_playlist_inner(&state, "1724212365", false)
            .await
            .expect("cached playlist fetch");
        assert_eq!(pl2.id, pl1.id);
        assert_eq!(playlist_hits.load(Ordering::SeqCst), hits_after_first);

        // Simulate offline outage: force_refresh falls back to kv_meta snapshot
        fail_all.store(true, Ordering::SeqCst);
        let offline = fetch_genre_overview_inner(&state, "hip_hop", true)
            .await
            .expect("offline genre snapshot fallback");
        assert!(offline.from_cache);
        assert!(offline.is_stale_offline);
        assert!(offline.partial_error.is_some());
        assert_eq!(offline.tracks.len(), 20);

        let offline_pl = fetch_catalog_playlist_inner(&state, "1724212365", true)
            .await
            .expect("offline playlist snapshot fallback");
        assert_eq!(offline_pl.title, "'90s Rap");
        assert_eq!(offline_pl.tracks.len(), 1);

        // Cold genre with no kv_meta snapshot returns Err when offline
        assert!(
            fetch_genre_overview_inner(&state, "jazz", false)
                .await
                .is_err()
        );

        proxy_task.abort();
        server_task.abort();
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    #[tokio::test]
    async fn test_inspect_and_import_playlist_url_commands_reject_invalid_host_and_persist_atomically()
    {
        let tmp_dir = std::env::temp_dir().join(format!(
            "stave_url_cmd_test_{}_{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let library = Arc::new(LibraryStore::open(&tmp_dir.join("lib.sqlite3")).unwrap());
        let diagnostics = Arc::new(DiagnosticsBuffer::new(32));
        let catalog = Arc::new(CatalogClient::with_defaults(Arc::clone(&diagnostics)).unwrap());
        let playlist_url =
            Arc::new(PlaylistUrlClient::with_defaults(Arc::clone(&diagnostics)).unwrap());
        let resolver = Arc::new(StreamResolver::with_defaults(Arc::clone(&diagnostics)).unwrap());
        let lyrics = Arc::new(LrcLibClient::with_defaults(Arc::clone(&diagnostics)).unwrap());
        let (_proxy_port, proxy, proxy_task) =
            crate::proxy::start_loopback_proxy(Arc::clone(&library), tmp_dir.clone(), tmp_dir.clone())
                .await
                .unwrap();
        let smtc = Arc::new(SmtcController::with_diagnostics(Arc::clone(&diagnostics)));
        let tray = Arc::new(TrayController::new(true));
        let party = Arc::new(PartyManager::new(
            tokio::runtime::Handle::current(),
            Arc::clone(&diagnostics),
        ));
        let downloads = Arc::new(
            DownloadManager::new(
                tmp_dir.join("downloads"),
                Arc::clone(&resolver),
                Arc::clone(&library),
                Arc::clone(&diagnostics),
            )
            .unwrap(),
        );
        let discord_rpc = DiscordRpcController::new(false);
        let playback =
            PlaybackController::new(crate::playback::controller::PlaybackControllerDeps {
                rt_handle: tokio::runtime::Handle::current(),
                library: Arc::clone(&library),
                catalog: Arc::clone(&catalog),
                resolver: Arc::clone(&resolver),
                proxy: Arc::clone(&proxy),
                downloads: Arc::clone(&downloads),
                diagnostics: Arc::clone(&diagnostics),
                smtc: Arc::clone(&smtc),
                tray: Arc::clone(&tray),
                discord_rpc: Arc::clone(&discord_rpc),
                party: Arc::clone(&party),
                data_dir: tmp_dir.clone(),
                allow_insecure_for_tests: true,
                headless_audio_for_tests: true,
            });
        let state = AppState {
            catalog,
            playlist_url,
            resolver,
            lyrics,
            library,
            diagnostics,
            proxy,
            smtc,
            tray,
            party,
            downloads,
            discord_rpc,
            playback,
            native_locale: Arc::new(NativeLocaleState::new("en")),
            data_dir: tmp_dir.clone(),
            gpu_compositing_disabled_this_session: false,
            ui_resume_state: Mutex::new(crate::window_state::UiResumeState::default()),
            local_covers_dir: tmp_dir.clone(),
            backup_media_dir: tmp_dir.clone(),
            genre_cache: Mutex::new(HashMap::new()),
            playlist_cache: Mutex::new(HashMap::new()),
        };

        // Host whitelist rejection
        let err = inspect_playlist_url_inner(&state, "https://evil.example/playlist/123")
            .await
            .unwrap_err();
        assert!(err.contains("unsupported platform host"), "got: {err}");

        // Empty preview rejected
        let empty = PlaylistUrlPreview::default();
        assert!(
            import_playlist_from_preview_inner(&state, &empty, None)
                .await
                .is_err()
        );

        // Direct Deezer track preview imports atomically without external HTTP
        let preview = PlaylistUrlPreview {
            platform: Some(stave_core::PlaylistUrlPlatform::Deezer),
            source_url: "https://www.deezer.com/playlist/42".to_string(),
            title: "Original".to_string(),
            cover_url: "https://cdn.example/pl.jpg".to_string(),
            track_count: 1,
            tracks: vec![stave_core::PlaylistUrlTrack {
                source_id: "dz_777".to_string(),
                title: "Direct Track".to_string(),
                artist: "Artist".to_string(),
                album: "LP".to_string(),
                duration_seconds: 195,
                cover_url: "https://cdn.example/t.jpg".to_string(),
                deezer_track_id: Some("dz_777".to_string()),
                ..stave_core::PlaylistUrlTrack::default()
            }],
            ..PlaylistUrlPreview::default()
        };
        let summary = import_playlist_from_preview_inner(&state, &preview, Some("Renamed PL"))
            .await
            .expect("atomic import ok");
        assert_eq!(summary.title, "Renamed PL");
        assert_eq!(summary.matched_catalog, 1);
        assert_eq!(summary.fallback_imported, 0);

        let snap = state.library.snapshot().unwrap();
        assert_eq!(snap.playlists.len(), 1);
        assert_eq!(snap.playlists[0].title, "Renamed PL");
        assert_eq!(snap.playlists[0].cover_url, "https://cdn.example/pl.jpg");

        proxy_task.abort();
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }
}
