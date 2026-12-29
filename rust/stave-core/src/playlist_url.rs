use std::collections::HashSet;
use std::sync::{Arc, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use regex::Regex;
use reqwest::header::{ACCEPT, ACCEPT_LANGUAGE, AUTHORIZATION, CONTENT_TYPE, ORIGIN, USER_AGENT};
use reqwest::redirect::Policy as RedirectPolicy;
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::sync::Semaphore;
use tokio::task::JoinSet;
use url::Url;

use crate::backup::{
    compute_fallback_track_id, pick_best_catalog_match, PlaylistFileTrack, PlaylistImportSummary,
};
use crate::catalog::CatalogClient;
use crate::diagnostics::DiagnosticsBuffer;
use crate::error::{StaveError, StaveResult};
use crate::library::LibraryStore;
use crate::models::Track;
use crate::stream::{
    check_redirect_target, read_bounded_text, validate_base_url_keeping_path, PublicIpDnsResolver,
};

pub const MAX_URL_IMPORT_TRACKS: usize = 500;
pub const URL_ENRICH_CONCURRENCY: usize = 5;

const MAX_HTML_BODY_BYTES: usize = 4 * 1024 * 1024;
const SPOTIFY_EMBED_PREVIEW_CAP: usize = 100;
const SPOTIFY_PATHFINDER_PAGE_SIZE: usize = 100;
const SPOTIFY_PATHFINDER_SHA256: &str =
    "a65e12194ed5fc443a1cdebed5fabe33ca5b07b987185d63c72483867ad13cb4";
const DEEZER_PAGE_SIZE: usize = 100;
const YOUTUBE_MAX_PAGES: usize = 6;
const ENRICH_SEARCH_LIMIT: usize = 8;

const BROWSER_USER_AGENT: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

const ALLOWED_PLAYLIST_HOSTS: &[&str] = &[
    "open.spotify.com",
    "spotify.com",
    "spotify.link",
    "spoti.fi",
    "api-partner.spotify.com",
    "music.apple.com",
    "embed.music.apple.com",
    "itunes.apple.com",
    "deezer.com",
    "www.deezer.com",
    "api.deezer.com",
    "dzr.page.link",
    "deezer.page.link",
    "youtube.com",
    "www.youtube.com",
    "m.youtube.com",
    "music.youtube.com",
    "youtu.be",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum PlaylistUrlPlatform {
    Spotify,
    AppleMusic,
    Deezer,
    Youtube,
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct PlaylistUrlTrack {
    pub source_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration_seconds: i32,
    pub cover_url: String,
    pub youtube_video_id: Option<String>,
    pub deezer_track_id: Option<String>,
    pub deezer_album_id: Option<String>,
    pub deezer_artist_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct PlaylistUrlPreview {
    pub platform: Option<PlaylistUrlPlatform>,
    pub source_url: String,
    pub title: String,
    pub cover_url: String,
    pub track_count: usize,
    pub total_available: Option<usize>,
    pub truncated: bool,
    pub truncation_reason: Option<String>,
    pub tracks: Vec<PlaylistUrlTrack>,
}

#[derive(Debug, Clone)]
pub struct PlaylistUrlConfig {
    pub spotify_embed_base_url: String,
    pub spotify_pathfinder_url: String,
    pub deezer_api_base_url: String,
    pub youtube_browse_url: String,
    pub request_timeout: Duration,
    pub allow_insecure_endpoints_for_tests: bool,
}

impl Default for PlaylistUrlConfig {
    fn default() -> Self {
        Self {
            spotify_embed_base_url: "https://open.spotify.com".to_string(),
            spotify_pathfinder_url: "https://api-partner.spotify.com/pathfinder/v1/query"
                .to_string(),
            deezer_api_base_url: "https://api.deezer.com".to_string(),
            youtube_browse_url: "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
                .to_string(),
            request_timeout: Duration::from_secs(15),
            allow_insecure_endpoints_for_tests: false,
        }
    }
}

pub fn is_allowed_playlist_host(host: &str) -> bool {
    let norm = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if norm.is_empty() {
        return false;
    }
    ALLOWED_PLAYLIST_HOSTS
        .iter()
        .any(|allowed| norm == *allowed || norm.ends_with(&format!(".{allowed}")))
}

fn is_shortener_host(host: &str) -> bool {
    let norm = host.trim().trim_end_matches('.').to_ascii_lowercase();
    matches!(
        norm.as_str(),
        "spotify.link" | "spoti.fi" | "dzr.page.link" | "deezer.page.link" | "youtu.be"
    )
}

fn is_valid_host_for_client(host: &str, allow_insecure_for_tests: bool) -> bool {
    if is_allowed_playlist_host(host) {
        return true;
    }
    allow_insecure_for_tests
        && matches!(
            host.trim().to_ascii_lowercase().as_str(),
            "127.0.0.1" | "localhost" | "[::1]" | "::1"
        )
}

fn now_unix_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis().min(i64::MAX as u128) as i64)
        .unwrap_or(0)
}

fn decode_html_entities(input: &str) -> String {
    input
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&nbsp;", " ")
        .replace('\u{00A0}', " ")
}

fn spotify_id_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)playlist[/:]+([A-Za-z0-9]+)").expect("spotify regex"))
}

fn deezer_id_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)playlist/(\d+)").expect("deezer regex"))
}

fn next_data_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?s)<script\s+id="__NEXT_DATA__"\s+type="application/json">(.*?)</script>"#)
            .expect("next data regex")
    })
}

fn apple_server_data_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?s)<script[^>]*id=["']serialized-server-data["'][^>]*>(.*?)</script>"#)
            .expect("apple server data regex")
    })
}

fn ld_json_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?s)<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>"#)
            .expect("ld json regex")
    })
}

fn iso_duration_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$").expect("iso duration regex")
    })
}

fn yt_title_noise_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)\s*[\(\[](?:official\s*(?:music\s*)?(?:video|audio|lyric\s*video|visualizer)|lyrics?|4k|hd|remastered|video|audio)[\)\]]\s*",
        )
        .expect("yt noise regex")
    })
}

fn yt_list_id_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[A-Za-z0-9_-]{2,}$").expect("yt list id regex"))
}

fn parse_iso_duration(iso: Option<&str>) -> i32 {
    let Some(raw) = iso.map(str::trim).filter(|s| !s.is_empty()) else {
        return 0;
    };
    let Some(caps) = iso_duration_regex().captures(raw) else {
        return 0;
    };
    let h = caps.get(1).and_then(|m| m.as_str().parse::<i64>().ok()).unwrap_or(0);
    let m = caps.get(2).and_then(|m| m.as_str().parse::<i64>().ok()).unwrap_or(0);
    let s = caps.get(3).and_then(|m| m.as_str().parse::<i64>().ok()).unwrap_or(0);
    (h * 3600 + m * 60 + s).clamp(0, i64::from(i32::MAX)) as i32
}

fn parse_clock_duration(raw: &str) -> i32 {
    let parts: Vec<i64> = raw
        .trim()
        .split(':')
        .filter_map(|p| p.trim().parse::<i64>().ok())
        .collect();
    let secs = match parts.as_slice() {
        [m, s] => m * 60 + s,
        [h, m, s] => h * 3600 + m * 60 + s,
        _ => return 0,
    };
    secs.clamp(0, i64::from(i32::MAX)) as i32
}

fn extract_runs_text(val: Option<&Value>) -> String {
    let Some(obj) = val.and_then(Value::as_object) else {
        return String::new();
    };
    if let Some(simple) = obj.get("simpleText").and_then(Value::as_str) {
        return simple.to_string();
    }
    let Some(runs) = obj.get("runs").and_then(Value::as_array) else {
        return String::new();
    };
    let mut out = String::new();
    for run in runs {
        if let Some(t) = run.get("text").and_then(Value::as_str) {
            out.push_str(t);
        }
    }
    out
}

fn upgrade_apple_artwork(raw: &str) -> String {
    raw.replace("{w}", "600")
        .replace("{h}", "600")
        .replace("{f}", "jpg")
}

fn parse_deezer_playlist_track(
    item: &serde_json::Map<String, Value>,
    fallback_album: &str,
    fallback_cover: &str,
) -> Option<PlaylistUrlTrack> {
    let id = item.get("id").and_then(Value::as_u64).unwrap_or(0);
    if id == 0 {
        return None;
    }
    let title = item
        .get("title")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Unknown Track")
        .to_string();
    let artist_obj = item.get("artist").and_then(Value::as_object);
    let artist = artist_obj
        .and_then(|a| a.get("name"))
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Unknown Artist")
        .to_string();
    let artist_id = artist_obj
        .and_then(|a| a.get("id"))
        .and_then(Value::as_u64)
        .filter(|&v| v > 0)
        .map(|v| v.to_string());
    let album_obj = item.get("album").and_then(Value::as_object);
    let album = album_obj
        .and_then(|a| a.get("title"))
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(fallback_album)
        .to_string();
    let album_id = album_obj
        .and_then(|a| a.get("id"))
        .and_then(Value::as_u64)
        .filter(|&v| v > 0)
        .map(|v| v.to_string());
    let cover_url = album_obj
        .and_then(|a| {
            ["cover_xl", "cover_big", "cover_medium"]
                .iter()
                .find_map(|k| a.get(*k).and_then(Value::as_str).filter(|s| !s.trim().is_empty()))
        })
        .unwrap_or(fallback_cover)
        .to_string();
    let duration_seconds = item
        .get("duration")
        .and_then(Value::as_u64)
        .map(|d| d.min(i32::MAX as u64) as i32)
        .unwrap_or(0);

    Some(PlaylistUrlTrack {
        source_id: format!("dz_{id}"),
        title,
        artist,
        album,
        duration_seconds,
        cover_url,
        youtube_video_id: None,
        deezer_track_id: Some(format!("dz_{id}")),
        deezer_album_id: album_id,
        deezer_artist_id: artist_id,
    })
}

struct SpotifyEmbedParsed {
    title: String,
    cover_url: String,
    access_token: Option<String>,
    fallback_tracks: Vec<PlaylistUrlTrack>,
}

fn parse_spotify_embed_html(html: &str) -> Option<SpotifyEmbedParsed> {
    let caps = next_data_regex().captures(html)?;
    let root: Value = serde_json::from_str(caps.get(1)?.as_str()).ok()?;
    let state = root.get("props")?.get("pageProps")?.get("state")?;
    let entity = state.get("data")?.get("entity")?;

    let title = entity
        .get("name")
        .or_else(|| entity.get("title"))
        .and_then(Value::as_str)
        .map(|s| decode_html_entities(s.trim()))
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Spotify Playlist".to_string());

    let cover_url = entity
        .get("coverArt")
        .and_then(|c| c.get("sources"))
        .and_then(Value::as_array)
        .and_then(|arr| arr.first())
        .and_then(|s| s.get("url"))
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();

    let access_token = state
        .get("settings")
        .and_then(|s| s.get("session"))
        .and_then(|s| s.get("accessToken"))
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);

    let mut fallback_tracks = Vec::new();
    if let Some(items) = entity.get("trackList").and_then(Value::as_array) {
        for (idx, item) in items.iter().take(MAX_URL_IMPORT_TRACKS).enumerate() {
            let Some(obj) = item.as_object() else {
                continue;
            };
            let uri = obj.get("uri").and_then(Value::as_str).unwrap_or("");
            let sp_id = uri.rsplit(':').next().filter(|s| !s.is_empty()).unwrap_or("");
            let source_id = if sp_id.is_empty() {
                format!("sp_{idx}")
            } else {
                format!("sp_{sp_id}")
            };
            let t_title = obj
                .get("title")
                .and_then(Value::as_str)
                .map(|s| decode_html_entities(s.trim()))
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "Unknown Track".to_string());
            let t_artist = obj
                .get("subtitle")
                .and_then(Value::as_str)
                .map(|s| decode_html_entities(s.trim()))
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "Unknown Artist".to_string());
            let dur_ms = obj.get("duration").and_then(Value::as_u64).unwrap_or(0);
            fallback_tracks.push(PlaylistUrlTrack {
                source_id,
                title: t_title,
                artist: t_artist,
                album: title.clone(),
                duration_seconds: (dur_ms / 1000).min(i32::MAX as u64) as i32,
                cover_url: cover_url.clone(),
                youtube_video_id: None,
                deezer_track_id: None,
                deezer_album_id: None,
                deezer_artist_id: None,
            });
        }
    }

    Some(SpotifyEmbedParsed {
        title,
        cover_url,
        access_token,
        fallback_tracks,
    })
}

fn parse_apple_music_html(html: &str, source_url: &str) -> Option<PlaylistUrlPreview> {
    let mut title = "Apple Music Playlist".to_string();
    let mut cover_url = String::new();
    let mut tracks = Vec::new();
    let mut truncated = false;
    let mut truncation_reason: Option<String> = None;

    // Strategy A: serialized-server-data (supports root.data[0].data.sections AND root[0].data.sections)
    if let Some(caps) = apple_server_data_regex().captures(html) {
        if let Ok(root) = serde_json::from_str::<Value>(caps.get(1)?.as_str()) {
            let sections = root
                .get("data")
                .and_then(Value::as_array)
                .and_then(|arr| arr.first())
                .and_then(|el| el.get("data"))
                .and_then(|d| d.get("sections"))
                .and_then(Value::as_array)
                .or_else(|| {
                    root.as_array()
                        .and_then(|arr| arr.first())
                        .and_then(|el| el.get("data"))
                        .and_then(|d| d.get("sections"))
                        .and_then(Value::as_array)
                });

            if let Some(sections) = sections {
                let mut header_item: Option<&serde_json::Map<String, Value>> = None;
                let mut track_section: Option<&serde_json::Map<String, Value>> = None;

                for sec in sections.iter().filter_map(Value::as_object) {
                    let kind = sec.get("itemKind").and_then(Value::as_str).unwrap_or("");
                    let Some(items) = sec.get("items").and_then(Value::as_array) else {
                        continue;
                    };
                    if kind == "containerDetailHeaderLockup" && header_item.is_none() {
                        header_item = items.first().and_then(Value::as_object);
                    }
                    if track_section.is_none()
                        && (kind == "trackLockup"
                            || items
                                .iter()
                                .any(|it| it.as_object().is_some_and(|o| o.contains_key("artistName"))))
                    {
                        track_section = Some(sec);
                    }
                }

                if let Some(h) = header_item {
                    if let Some(t) = h
                        .get("title")
                        .and_then(Value::as_str)
                        .map(|s| decode_html_entities(s.trim()))
                        .filter(|s| !s.is_empty())
                    {
                        title = t;
                    }
                    if let Some(raw_art) = h
                        .get("artwork")
                        .and_then(|a| a.get("dictionary"))
                        .and_then(|d| d.get("url"))
                        .and_then(Value::as_str)
                        .filter(|s| !s.trim().is_empty())
                    {
                        cover_url = upgrade_apple_artwork(raw_art);
                    }
                }

                if let Some(sec) = track_section {
                    let has_next_page = sec
                        .get("nextPage")
                        .is_some_and(|v| !v.is_null() && v != &Value::Bool(false));
                    if let Some(items) = sec.get("items").and_then(Value::as_array) {
                        if items.len() > MAX_URL_IMPORT_TRACKS {
                            truncated = true;
                            truncation_reason = Some("cap_reached".to_string());
                        } else if has_next_page {
                            truncated = true;
                            truncation_reason = Some("apple_ssr_limit".to_string());
                        }

                        for (idx, item) in items.iter().take(MAX_URL_IMPORT_TRACKS).enumerate() {
                            let Some(obj) = item.as_object() else {
                                continue;
                            };
                            let t_id = obj
                                .get("id")
                                .and_then(Value::as_str)
                                .map(str::to_string)
                                .unwrap_or_else(|| idx.to_string());
                            let t_title = obj
                                .get("title")
                                .and_then(Value::as_str)
                                .map(|s| decode_html_entities(s.trim()))
                                .filter(|s| !s.is_empty())
                                .unwrap_or_else(|| "Unknown Track".to_string());
                            let t_artist = obj
                                .get("artistName")
                                .or_else(|| obj.get("subtitle"))
                                .and_then(Value::as_str)
                                .map(|s| decode_html_entities(s.trim()))
                                .filter(|s| !s.is_empty())
                                .unwrap_or_else(|| "Unknown Artist".to_string());
                            let t_album = obj
                                .get("tertiaryLinks")
                                .and_then(Value::as_array)
                                .and_then(|arr| arr.first())
                                .and_then(|l| l.get("title"))
                                .and_then(Value::as_str)
                                .map(|s| decode_html_entities(s.trim()))
                                .filter(|s| !s.is_empty())
                                .unwrap_or_else(|| title.clone());
                            let dur_ms = obj.get("duration").and_then(Value::as_u64).unwrap_or(0);
                            let t_cover = obj
                                .get("artwork")
                                .and_then(|a| a.get("dictionary"))
                                .and_then(|d| d.get("url"))
                                .and_then(Value::as_str)
                                .filter(|s| !s.trim().is_empty())
                                .map(upgrade_apple_artwork)
                                .unwrap_or_else(|| cover_url.clone());

                            tracks.push(PlaylistUrlTrack {
                                source_id: format!("am_{t_id}"),
                                title: t_title,
                                artist: t_artist,
                                album: t_album,
                                duration_seconds: (dur_ms / 1000).min(i32::MAX as u64) as i32,
                                cover_url: t_cover,
                                youtube_video_id: None,
                                deezer_track_id: None,
                                deezer_album_id: None,
                                deezer_artist_id: None,
                            });
                        }
                    }
                }
            }
        }
    }

    // Strategy B: application/ld+json MusicPlaylist fallback
    if tracks.is_empty() {
        for caps in ld_json_regex().captures_iter(html) {
            let Ok(ld) = serde_json::from_str::<Value>(caps.get(1)?.as_str()) else {
                continue;
            };
            let is_playlist = ld
                .get("@type")
                .and_then(Value::as_str)
                .is_some_and(|t| t.eq_ignore_ascii_case("MusicPlaylist"));
            if !is_playlist {
                continue;
            }
            if let Some(name) = ld
                .get("name")
                .and_then(Value::as_str)
                .map(|s| decode_html_entities(s.trim()))
                .filter(|s| !s.is_empty())
            {
                title = name;
            }
            if let Some(raw_tracks) = ld.get("track").and_then(Value::as_array) {
                if raw_tracks.len() > MAX_URL_IMPORT_TRACKS {
                    truncated = true;
                    truncation_reason = Some("cap_reached".to_string());
                }
                for (idx, item) in raw_tracks.iter().take(MAX_URL_IMPORT_TRACKS).enumerate() {
                    let Some(obj) = item.as_object() else {
                        continue;
                    };
                    let t_title = obj
                        .get("name")
                        .and_then(Value::as_str)
                        .map(|s| decode_html_entities(s.trim()))
                        .filter(|s| !s.is_empty())
                        .unwrap_or_else(|| "Unknown Track".to_string());
                    let t_artist = obj
                        .get("byArtist")
                        .or_else(|| obj.get("author"))
                        .and_then(|v| {
                            v.as_str()
                                .or_else(|| v.get("name").and_then(Value::as_str))
                                .or_else(|| {
                                    v.as_array()
                                        .and_then(|a| a.first())
                                        .and_then(|el| el.get("name").and_then(Value::as_str))
                                })
                        })
                        .map(|s| decode_html_entities(s.trim()))
                        .filter(|s| !s.is_empty())
                        .unwrap_or_else(|| "Unknown Artist".to_string());
                    let dur_sec = parse_iso_duration(obj.get("duration").and_then(Value::as_str));
                    let t_cover = obj
                        .get("audio")
                        .and_then(|a| a.get("thumbnailUrl"))
                        .and_then(Value::as_str)
                        .unwrap_or(&cover_url)
                        .to_string();
                    tracks.push(PlaylistUrlTrack {
                        source_id: format!("am_ld_{idx}"),
                        title: t_title,
                        artist: t_artist,
                        album: title.clone(),
                        duration_seconds: dur_sec,
                        cover_url: t_cover,
                        youtube_video_id: None,
                        deezer_track_id: None,
                        deezer_album_id: None,
                        deezer_artist_id: None,
                    });
                }
            }
            if !tracks.is_empty() {
                break;
            }
        }
    }

    if tracks.is_empty() {
        return None;
    }

    let final_cover = if cover_url.trim().is_empty() {
        tracks
            .iter()
            .find(|t| !t.cover_url.trim().is_empty())
            .map(|t| t.cover_url.clone())
            .unwrap_or_default()
    } else {
        cover_url
    };

    Some(PlaylistUrlPreview {
        platform: Some(PlaylistUrlPlatform::AppleMusic),
        source_url: source_url.to_string(),
        title,
        cover_url: final_cover,
        track_count: tracks.len(),
        total_available: None,
        truncated,
        truncation_reason,
        tracks,
    })
}

struct YouTubeBrowsePage {
    title: Option<String>,
    cover_url: Option<String>,
    tracks: Vec<PlaylistUrlTrack>,
    continuation: Option<String>,
}

fn clean_youtube_artist(raw: &str) -> String {
    let before_bullet = raw.split('•').next().unwrap_or(raw).trim();
    decode_html_entities(before_bullet)
}

fn clean_youtube_title(raw: &str) -> String {
    let decoded = decode_html_entities(raw.trim());
    let cleaned = yt_title_noise_regex().replace_all(&decoded, " ");
    let collapsed = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
    if collapsed.is_empty() {
        decoded
    } else {
        collapsed
    }
}

fn parse_youtube_web_remix_browse(json: &Value, fallback_title: &str) -> YouTubeBrowsePage {
    let mut title: Option<String> = None;
    let mut header_cover_url: Option<String> = None;
    let mut track_cover_url: Option<String> = None;
    let mut tracks = Vec::new();
    let mut seen_ids = HashSet::new();
    let mut continuation: Option<String> = None;

    fn walk(
        node: &Value,
        fallback_title: &str,
        title: &mut Option<String>,
        header_cover_url: &mut Option<String>,
        track_cover_url: &mut Option<String>,
        tracks: &mut Vec<PlaylistUrlTrack>,
        seen_ids: &mut HashSet<String>,
        continuation: &mut Option<String>,
    ) {
        match node {
            Value::Object(obj) => {
                if title.is_none() || header_cover_url.is_none() {
                    for hdr_key in ["musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer"] {
                        if let Some(hdr) = obj.get(hdr_key).and_then(Value::as_object) {
                            if title.is_none() {
                                let t = extract_runs_text(hdr.get("title")).trim().to_string();
                                if !t.is_empty() {
                                    *title = Some(decode_html_entities(&t));
                                }
                            }
                            if header_cover_url.is_none() {
                                *header_cover_url = hdr
                                    .get("thumbnail")
                                    .and_then(|th| th.get("musicThumbnailRenderer"))
                                    .and_then(|r| r.get("thumbnail"))
                                    .and_then(|t| t.get("thumbnails"))
                                    .and_then(Value::as_array)
                                    .and_then(|arr| arr.last())
                                    .and_then(|el| el.get("url"))
                                    .and_then(Value::as_str)
                                    .map(str::to_string);
                            }
                        }
                    }
                }

                if let Some(renderer) = obj
                    .get("musicResponsiveListItemRenderer")
                    .and_then(Value::as_object)
                {
                    let vid = renderer
                        .get("playlistItemData")
                        .and_then(|p| p.get("videoId"))
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .unwrap_or("");
                    if !vid.is_empty() && seen_ids.insert(vid.to_string()) {
                        let cols = renderer.get("flexColumns").and_then(Value::as_array);
                        let raw_title = cols
                            .and_then(|a| a.first())
                            .and_then(|c| c.get("musicResponsiveListItemFlexColumnRenderer"))
                            .and_then(|c| c.get("text"))
                            .map(|v| extract_runs_text(Some(v)))
                            .unwrap_or_default();
                        let raw_artist = cols
                            .and_then(|a| a.get(1))
                            .and_then(|c| c.get("musicResponsiveListItemFlexColumnRenderer"))
                            .and_then(|c| c.get("text"))
                            .map(|v| extract_runs_text(Some(v)))
                            .unwrap_or_default();
                        let dur_text = renderer
                            .get("fixedColumns")
                            .and_then(Value::as_array)
                            .and_then(|a| a.first())
                            .and_then(|c| c.get("musicResponsiveListItemFixedColumnRenderer"))
                            .and_then(|c| c.get("text"))
                            .map(|v| extract_runs_text(Some(v)))
                            .unwrap_or_default();

                        let t_title = clean_youtube_title(&raw_title);
                        if !t_title.is_empty()
                            && t_title != "[Deleted video]"
                            && t_title != "[Private video]"
                        {
                            let t_artist = clean_youtube_artist(&raw_artist);
                            let t_artist = if t_artist.is_empty() {
                                "YouTube".to_string()
                            } else {
                                t_artist
                            };
                            let thumb = format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg");
                            if track_cover_url.is_none() {
                                *track_cover_url = Some(thumb.clone());
                            }
                            let album_label = title
                                .clone()
                                .unwrap_or_else(|| fallback_title.to_string());
                            tracks.push(PlaylistUrlTrack {
                                source_id: format!("yt_{vid}"),
                                title: t_title,
                                artist: t_artist,
                                album: album_label,
                                duration_seconds: parse_clock_duration(&dur_text),
                                cover_url: thumb,
                                youtube_video_id: Some(vid.to_string()),
                                deezer_track_id: None,
                                deezer_album_id: None,
                                deezer_artist_id: None,
                            });
                        }
                    }
                    return;
                }

                if continuation.is_none() {
                    if let Some(tok) = obj
                        .get("continuationItemRenderer")
                        .and_then(|c| c.get("continuationEndpoint"))
                        .and_then(|e| e.get("continuationCommand"))
                        .and_then(|c| c.get("token"))
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                    {
                        *continuation = Some(tok.to_string());
                    }
                }

                for val in obj.values() {
                    walk(
                        val,
                        fallback_title,
                        title,
                        header_cover_url,
                        track_cover_url,
                        tracks,
                        seen_ids,
                        continuation,
                    );
                }
            }
            Value::Array(arr) => {
                for val in arr {
                    walk(
                        val,
                        fallback_title,
                        title,
                        header_cover_url,
                        track_cover_url,
                        tracks,
                        seen_ids,
                        continuation,
                    );
                }
            }
            _ => {}
        }
    }

    walk(
        json,
        fallback_title,
        &mut title,
        &mut header_cover_url,
        &mut track_cover_url,
        &mut tracks,
        &mut seen_ids,
        &mut continuation,
    );

    YouTubeBrowsePage {
        title,
        cover_url: header_cover_url.or(track_cover_url),
        tracks,
        continuation,
    }
}

#[derive(Clone)]
pub struct PlaylistUrlClient {
    config: PlaylistUrlConfig,
    spotify_embed_base_url: String,
    spotify_pathfinder_url: String,
    deezer_api_base_url: String,
    youtube_browse_url: String,
    client: Client,
    diagnostics: Arc<DiagnosticsBuffer>,
}

impl PlaylistUrlClient {
    pub fn new(
        config: PlaylistUrlConfig,
        diagnostics: Arc<DiagnosticsBuffer>,
    ) -> StaveResult<Self> {
        let allow_insecure = config.allow_insecure_endpoints_for_tests;
        let spotify_embed_base_url =
            validate_base_url_keeping_path(&config.spotify_embed_base_url, allow_insecure)
                .ok_or_else(|| {
                    StaveError::InvalidInput("invalid spotify_embed_base_url".to_string())
                })?;
        let deezer_api_base_url =
            validate_base_url_keeping_path(&config.deezer_api_base_url, allow_insecure)
                .ok_or_else(|| {
                    StaveError::InvalidInput("invalid deezer_api_base_url".to_string())
                })?;
        let spotify_pathfinder_url = config.spotify_pathfinder_url.trim().to_string();
        let youtube_browse_url = config.youtube_browse_url.trim().to_string();
        for (label, raw) in [
            ("spotify_pathfinder_url", spotify_pathfinder_url.as_str()),
            ("youtube_browse_url", youtube_browse_url.as_str()),
        ] {
            let parsed = Url::parse(raw)
                .map_err(|_| StaveError::InvalidInput(format!("invalid {label}")))?;
            let host = parsed.host_str().unwrap_or("");
            if !is_valid_host_for_client(host, allow_insecure) {
                return Err(StaveError::InvalidInput(format!("disallowed host for {label}")));
            }
            if !allow_insecure && parsed.scheme() != "https" {
                return Err(StaveError::InvalidInput(format!("HTTPS required for {label}")));
            }
        }

        let redirect_policy = RedirectPolicy::custom(move |attempt| {
            let target = attempt.url();
            let host = target.host_str().unwrap_or("");
            if !is_valid_host_for_client(host, allow_insecure) {
                return attempt.error(std::io::Error::new(
                    std::io::ErrorKind::PermissionDenied,
                    "redirect host not in playlist whitelist",
                ));
            }
            match check_redirect_target(target.as_str(), attempt.previous().len(), allow_insecure) {
                Ok(()) => attempt.follow(),
                Err(msg) => attempt.error(std::io::Error::new(
                    std::io::ErrorKind::PermissionDenied,
                    msg,
                )),
            }
        });

        let client = Client::builder()
            .timeout(config.request_timeout)
            .dns_resolver(Arc::new(PublicIpDnsResolver::new(allow_insecure)))
            .redirect(redirect_policy)
            .build()
            .map_err(|e| StaveError::Network(format!("failed to build playlist url client: {e}")))?;

        Ok(Self {
            config,
            spotify_embed_base_url,
            spotify_pathfinder_url,
            deezer_api_base_url,
            youtube_browse_url,
            client,
            diagnostics,
        })
    }

    pub fn with_defaults(diagnostics: Arc<DiagnosticsBuffer>) -> StaveResult<Self> {
        Self::new(PlaylistUrlConfig::default(), diagnostics)
    }

    fn normalize_and_validate_url(&self, raw_url: &str) -> StaveResult<String> {
        let trimmed = raw_url.trim();
        if trimmed.is_empty() {
            return Err(StaveError::InvalidInput("missing playlist URL".to_string()));
        }
        if trimmed.to_ascii_lowercase().starts_with("spotify:playlist:") {
            return Ok(trimmed.to_string());
        }
        let with_scheme = if trimmed.starts_with("https://") || trimmed.starts_with("http://") {
            trimmed.to_string()
        } else {
            format!("https://{trimmed}")
        };
        let parsed = Url::parse(&with_scheme)
            .map_err(|_| StaveError::InvalidInput("invalid playlist URL".to_string()))?;
        if !parsed.username().is_empty() || parsed.password().is_some() {
            return Err(StaveError::InvalidInput(
                "credentials in playlist URL are not allowed".to_string(),
            ));
        }
        if !self.config.allow_insecure_endpoints_for_tests && parsed.scheme() != "https" {
            return Err(StaveError::InvalidInput(
                "playlist URL must use HTTPS".to_string(),
            ));
        }
        let host = parsed.host_str().unwrap_or("");
        if !is_valid_host_for_client(host, self.config.allow_insecure_endpoints_for_tests) {
            return Err(StaveError::InvalidInput(
                "unsupported platform host".to_string(),
            ));
        }
        Ok(parsed.to_string())
    }

    async fn resolve_shortener_if_needed(&self, normalized_url: &str) -> String {
        let Ok(parsed) = Url::parse(normalized_url) else {
            return normalized_url.to_string();
        };
        let Some(host) = parsed.host_str() else {
            return normalized_url.to_string();
        };
        if !is_shortener_host(host) {
            return normalized_url.to_string();
        }
        match self
            .client
            .get(parsed)
            .header(USER_AGENT, BROWSER_USER_AGENT)
            .send()
            .await
        {
            Ok(resp) => resp.url().to_string(),
            Err(e) => {
                self.diagnostics
                    .log("playlist_url", &format!("shortener expand failed: {e}"));
                normalized_url.to_string()
            }
        }
    }

    async fn fetch_text(&self, url: Url, extra_headers: &[(&str, &str)]) -> StaveResult<String> {
        let mut req = self.client.get(url).header(USER_AGENT, BROWSER_USER_AGENT);
        for (k, v) in extra_headers {
            req = req.header(*k, *v);
        }
        let resp = req.send().await.map_err(|e| {
            self.diagnostics
                .log("playlist_url", &format!("HTTP fetch failed: {e}"));
            StaveError::Network(format!("playlist fetch failed: {e}"))
        })?;
        let status = resp.status();
        if status == reqwest::StatusCode::NOT_FOUND {
            return Err(StaveError::NotFound(
                "playlist not found or private (HTTP 404)".to_string(),
            ));
        }
        if !status.is_success() {
            return Err(StaveError::Network(format!(
                "playlist fetch failed (HTTP {})",
                status.as_u16()
            )));
        }
        read_bounded_text(resp, MAX_HTML_BODY_BYTES)
            .await
            .map_err(|e| StaveError::Network(format!("failed to read playlist response: {e}")))
    }

    pub async fn inspect_url(&self, raw_url: &str) -> StaveResult<PlaylistUrlPreview> {
        let normalized = self.normalize_and_validate_url(raw_url)?;
        let final_url = if normalized.to_ascii_lowercase().starts_with("spotify:playlist:") {
            normalized
        } else {
            self.resolve_shortener_if_needed(&normalized).await
        };

        let lower = final_url.to_ascii_lowercase();
        let host = Url::parse(&final_url)
            .ok()
            .and_then(|u| u.host_str().map(|s| s.to_ascii_lowercase()))
            .unwrap_or_default();

        if lower.starts_with("spotify:playlist:") || host.contains("spotify") {
            return self.inspect_spotify(&final_url).await;
        }
        if host.contains("music.apple.com") || host.contains("itunes.apple.com") {
            return self.inspect_apple_music(&final_url).await;
        }
        if host.contains("deezer") {
            return self.inspect_deezer(&final_url).await;
        }
        if host.contains("youtube.com") || host == "youtu.be" {
            return self.inspect_youtube(&final_url).await;
        }

        // Allow test servers pointing to localhost to dispatch by path.
        if self.config.allow_insecure_endpoints_for_tests {
            if lower.contains("playlist/") && !lower.contains("music.apple") && !lower.contains("deezer") {
                if spotify_id_regex().is_match(&final_url) && !deezer_id_regex().is_match(&final_url) {
                    return self.inspect_spotify(&final_url).await;
                }
            }
            if lower.contains("list=") {
                return self.inspect_youtube(&final_url).await;
            }
            if deezer_id_regex().is_match(&final_url) {
                return self.inspect_deezer(&final_url).await;
            }
            if lower.contains("/pl.") || lower.contains("apple") {
                return self.inspect_apple_music(&final_url).await;
            }
        }

        Err(StaveError::InvalidInput(
            "unsupported platform URL (use Spotify, Apple Music, Deezer, or YouTube)".to_string(),
        ))
    }

    async fn inspect_spotify(&self, source_url: &str) -> StaveResult<PlaylistUrlPreview> {
        let spotify_id = spotify_id_regex()
            .captures(source_url)
            .and_then(|c| c.get(1))
            .map(|m| m.as_str().to_string())
            .ok_or_else(|| StaveError::InvalidInput("invalid Spotify playlist ID".to_string()))?;

        let embed_url = Url::parse(&format!(
            "{}/embed/playlist/{spotify_id}",
            self.spotify_embed_base_url
        ))
        .map_err(|_| StaveError::InvalidInput("invalid Spotify embed URL".to_string()))?;

        let html = self.fetch_text(embed_url, &[]).await?;
        let parsed = parse_spotify_embed_html(&html).ok_or_else(|| {
            StaveError::NotFound("Spotify playlist data not found or private".to_string())
        })?;

        let mut tracks = Vec::new();
        let mut total_available: Option<usize> = None;
        let mut truncated = false;
        let mut truncation_reason: Option<String> = None;

        if let Some(token) = parsed.access_token.as_deref() {
            let (pf_tracks, pf_total) = self
                .fetch_spotify_pathfinder(&spotify_id, token, &parsed.title, &parsed.cover_url)
                .await;
            if !pf_tracks.is_empty() {
                total_available = pf_total;
                if let Some(total) = pf_total {
                    if total > pf_tracks.len() && pf_tracks.len() >= MAX_URL_IMPORT_TRACKS {
                        truncated = true;
                        truncation_reason = Some("cap_reached".to_string());
                    }
                }
                tracks = pf_tracks;
            }
        }

        if tracks.is_empty() {
            if parsed.fallback_tracks.len() >= SPOTIFY_EMBED_PREVIEW_CAP {
                truncated = true;
                truncation_reason = Some("spotify_embed_fallback".to_string());
            }
            tracks = parsed.fallback_tracks;
        }

        if tracks.is_empty() {
            return Err(StaveError::NotFound(
                "no tracks found in Spotify playlist".to_string(),
            ));
        }

        let cover_url = if parsed.cover_url.trim().is_empty() {
            tracks
                .iter()
                .find(|t| !t.cover_url.trim().is_empty())
                .map(|t| t.cover_url.clone())
                .unwrap_or_default()
        } else {
            parsed.cover_url
        };

        Ok(PlaylistUrlPreview {
            platform: Some(PlaylistUrlPlatform::Spotify),
            source_url: source_url.to_string(),
            title: parsed.title,
            cover_url,
            track_count: tracks.len(),
            total_available,
            truncated,
            truncation_reason,
            tracks,
        })
    }

    async fn fetch_spotify_pathfinder(
        &self,
        spotify_id: &str,
        token: &str,
        playlist_title: &str,
        fallback_cover: &str,
    ) -> (Vec<PlaylistUrlTrack>, Option<usize>) {
        let mut tracks = Vec::new();
        let mut total_count: Option<usize> = None;
        let mut offset = 0usize;

        while offset < MAX_URL_IMPORT_TRACKS {
            if total_count.is_some_and(|total| offset >= total) {
                break;
            }
            let remaining = MAX_URL_IMPORT_TRACKS - offset;
            let page_limit = SPOTIFY_PATHFINDER_PAGE_SIZE.min(remaining);
            let variables = json!({
                "uri": format!("spotify:playlist:{spotify_id}"),
                "offset": offset,
                "limit": page_limit,
                "enableWatchFeedEntrypoint": false,
            })
            .to_string();
            let extensions = json!({
                "persistedQuery": {
                    "version": 1,
                    "sha256Hash": SPOTIFY_PATHFINDER_SHA256,
                }
            })
            .to_string();

            let Ok(mut url) = Url::parse(&self.spotify_pathfinder_url) else {
                break;
            };
            url.query_pairs_mut()
                .append_pair("operationName", "fetchPlaylist")
                .append_pair("variables", &variables)
                .append_pair("extensions", &extensions);

            let auth_header = format!("Bearer {token}");
            let body = match self
                .fetch_text(
                    url,
                    &[
                        (AUTHORIZATION.as_str(), &auth_header),
                        (ACCEPT.as_str(), "application/json"),
                        ("app-platform", "WebPlayer"),
                    ],
                )
                .await
            {
                Ok(b) => b,
                Err(_) => break,
            };

            let Ok(json) = serde_json::from_str::<Value>(&body) else {
                break;
            };
            let Some(content) = json
                .get("data")
                .and_then(|d| d.get("playlistV2"))
                .and_then(|p| p.get("content"))
                .and_then(Value::as_object)
            else {
                break;
            };
            if total_count.is_none() {
                total_count = content
                    .get("totalCount")
                    .and_then(Value::as_u64)
                    .map(|n| n as usize);
            }
            let Some(items) = content.get("items").and_then(Value::as_array) else {
                break;
            };
            if items.is_empty() {
                break;
            }

            for item in items {
                if tracks.len() >= MAX_URL_IMPORT_TRACKS {
                    break;
                }
                let t_data = item
                    .get("itemV2")
                    .and_then(|v| v.get("data").or(Some(v)))
                    .unwrap_or(item);
                let Some(obj) = t_data.as_object() else {
                    continue;
                };
                let Some(raw_name) = obj
                    .get("name")
                    .or_else(|| obj.get("title"))
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                else {
                    continue;
                };
                let t_title = decode_html_entities(raw_name);
                let mut artist_names = Vec::new();
                if let Some(artists) = obj
                    .get("artists")
                    .and_then(|a| a.get("items"))
                    .and_then(Value::as_array)
                {
                    for a in artists {
                        let name = a
                            .get("profile")
                            .and_then(|p| p.get("name"))
                            .or_else(|| a.get("name"))
                            .and_then(Value::as_str)
                            .map(str::trim)
                            .filter(|s| !s.is_empty());
                        if let Some(n) = name {
                            artist_names.push(decode_html_entities(n));
                        }
                    }
                }
                let t_artist = if artist_names.is_empty() {
                    obj.get("subtitle")
                        .and_then(Value::as_str)
                        .map(|s| decode_html_entities(s.trim()))
                        .filter(|s| !s.is_empty())
                        .unwrap_or_else(|| "Unknown Artist".to_string())
                } else {
                    artist_names.join(", ")
                };

                let alb = obj.get("albumOfTrack").and_then(Value::as_object);
                let t_album = alb
                    .and_then(|a| a.get("name"))
                    .and_then(Value::as_str)
                    .map(|s| decode_html_entities(s.trim()))
                    .filter(|s| !s.is_empty())
                    .unwrap_or_else(|| playlist_title.to_string());
                let t_cover = alb
                    .and_then(|a| a.get("coverArt"))
                    .and_then(|c| c.get("sources"))
                    .and_then(Value::as_array)
                    .and_then(|arr| arr.first())
                    .and_then(|s| s.get("url"))
                    .and_then(Value::as_str)
                    .unwrap_or(fallback_cover)
                    .to_string();
                let dur_ms = obj
                    .get("trackDuration")
                    .and_then(|d| d.get("totalMilliseconds"))
                    .and_then(Value::as_u64)
                    .unwrap_or(0);
                let uri = obj.get("uri").and_then(Value::as_str).unwrap_or("");
                let sp_id = uri.rsplit(':').next().filter(|s| !s.is_empty()).unwrap_or("");
                let source_id = if sp_id.is_empty() {
                    format!("sp_{}", tracks.len())
                } else {
                    format!("sp_{sp_id}")
                };

                tracks.push(PlaylistUrlTrack {
                    source_id,
                    title: t_title,
                    artist: t_artist,
                    album: t_album,
                    duration_seconds: (dur_ms / 1000).min(i32::MAX as u64) as i32,
                    cover_url: t_cover,
                    youtube_video_id: None,
                    deezer_track_id: None,
                    deezer_album_id: None,
                    deezer_artist_id: None,
                });
            }

            offset += items.len();
        }

        (tracks, total_count)
    }

    async fn inspect_apple_music(&self, source_url: &str) -> StaveResult<PlaylistUrlPreview> {
        let canonical = source_url.replace("embed.music.apple.com", "music.apple.com");
        let parsed_url = Url::parse(&canonical)
            .map_err(|_| StaveError::InvalidInput("invalid Apple Music URL".to_string()))?;
        let html = self
            .fetch_text(
                parsed_url,
                &[(ACCEPT_LANGUAGE.as_str(), "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7")],
            )
            .await?;

        parse_apple_music_html(&html, &canonical).ok_or_else(|| {
            StaveError::NotFound("no tracks found in Apple Music playlist".to_string())
        })
    }

    async fn inspect_deezer(&self, source_url: &str) -> StaveResult<PlaylistUrlPreview> {
        let dz_id = deezer_id_regex()
            .captures(source_url)
            .and_then(|c| c.get(1))
            .map(|m| m.as_str().to_string())
            .ok_or_else(|| StaveError::InvalidInput("invalid Deezer playlist ID".to_string()))?;

        let root_url = Url::parse(&format!("{}/playlist/{dz_id}", self.deezer_api_base_url))
            .map_err(|_| StaveError::InvalidInput("invalid Deezer API URL".to_string()))?;
        let body = self
            .fetch_text(root_url, &[(ACCEPT.as_str(), "application/json")])
            .await?;
        let json: Value = serde_json::from_str(&body)
            .map_err(|e| StaveError::Network(format!("invalid Deezer playlist JSON: {e}")))?;
        if let Some(err) = json.get("error").filter(|v| !v.is_null()) {
            let msg = err
                .get("message")
                .and_then(Value::as_str)
                .unwrap_or("Deezer playlist error");
            return Err(StaveError::NotFound(msg.to_string()));
        }

        let title = json
            .get("title")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("Deezer Playlist")
            .to_string();
        let cover_url = ["picture_xl", "picture_big", "picture_medium"]
            .iter()
            .find_map(|k| json.get(*k).and_then(Value::as_str).filter(|s| !s.trim().is_empty()))
            .unwrap_or("")
            .to_string();
        let nb_tracks = json.get("nb_tracks").and_then(Value::as_u64).map(|n| n as usize);

        let mut tracks = Vec::new();
        let mut seen_ids = HashSet::new();
        if let Some(data) = json
            .get("tracks")
            .and_then(|t| t.get("data"))
            .and_then(Value::as_array)
        {
            for item in data.iter().filter_map(Value::as_object) {
                if tracks.len() >= MAX_URL_IMPORT_TRACKS {
                    break;
                }
                if let Some(t) = parse_deezer_playlist_track(item, &title, &cover_url) {
                    if seen_ids.insert(t.source_id.clone()) {
                        tracks.push(t);
                    }
                }
            }
        }

        if let Some(total) = nb_tracks {
            let mut index = tracks.len();
            while index < total && tracks.len() < MAX_URL_IMPORT_TRACKS {
                let page_url = Url::parse(&format!(
                    "{}/playlist/{dz_id}/tracks?limit={DEEZER_PAGE_SIZE}&index={index}",
                    self.deezer_api_base_url
                ))
                .map_err(|_| StaveError::InvalidInput("invalid Deezer tracks URL".to_string()))?;
                let Ok(page_body) = self
                    .fetch_text(page_url, &[(ACCEPT.as_str(), "application/json")])
                    .await
                else {
                    break;
                };
                let Ok(page_json) = serde_json::from_str::<Value>(&page_body) else {
                    break;
                };
                let Some(items) = page_json.get("data").and_then(Value::as_array) else {
                    break;
                };
                if items.is_empty() {
                    break;
                }
                let batch_len = items.len();
                for item in items.iter().filter_map(Value::as_object) {
                    if tracks.len() >= MAX_URL_IMPORT_TRACKS {
                        break;
                    }
                    if let Some(t) = parse_deezer_playlist_track(item, &title, &cover_url) {
                        if seen_ids.insert(t.source_id.clone()) {
                            tracks.push(t);
                        }
                    }
                }
                index += batch_len;
            }
        }

        if tracks.is_empty() {
            return Err(StaveError::NotFound(
                "no tracks found in Deezer playlist".to_string(),
            ));
        }

        let truncated = nb_tracks.is_some_and(|t| t > tracks.len() && tracks.len() >= MAX_URL_IMPORT_TRACKS);
        let truncation_reason = if truncated {
            Some("cap_reached".to_string())
        } else {
            None
        };

        Ok(PlaylistUrlPreview {
            platform: Some(PlaylistUrlPlatform::Deezer),
            source_url: source_url.to_string(),
            title,
            cover_url,
            track_count: tracks.len(),
            total_available: nb_tracks,
            truncated,
            truncation_reason,
            tracks,
        })
    }

    async fn inspect_youtube(&self, source_url: &str) -> StaveResult<PlaylistUrlPreview> {
        let parsed_url = Url::parse(source_url)
            .map_err(|_| StaveError::InvalidInput("invalid YouTube URL".to_string()))?;
        let list_id = parsed_url
            .query_pairs()
            .find(|(k, _)| k == "list")
            .map(|(_, v)| v.trim().to_string())
            .filter(|id| yt_list_id_regex().is_match(id))
            .ok_or_else(|| {
                StaveError::InvalidInput("missing or invalid YouTube list= parameter".to_string())
            })?;

        let browse_url = Url::parse(&self.youtube_browse_url)
            .map_err(|_| StaveError::InvalidInput("invalid YouTube browse URL".to_string()))?;

        let mut playlist_title = "YouTube Playlist".to_string();
        let mut playlist_cover = String::new();
        let mut tracks = Vec::new();
        let mut seen_ids = HashSet::new();
        let mut continuation: Option<String> = None;
        let mut has_more_at_cap = false;

        for page_idx in 0..YOUTUBE_MAX_PAGES {
            let mut payload = json!({
                "context": {
                    "client": {
                        "clientName": "WEB_REMIX",
                        "clientVersion": "1.20251201.03.00",
                        "hl": "it",
                        "gl": "IT",
                    }
                }
            });
            if let Some(tok) = continuation.as_deref() {
                payload["continuation"] = Value::String(tok.to_string());
            } else {
                payload["browseId"] = Value::String(format!("VL{list_id}"));
            }

            let resp = self
                .client
                .post(browse_url.clone())
                .header(USER_AGENT, BROWSER_USER_AGENT)
                .header(ORIGIN, "https://music.youtube.com")
                .header(CONTENT_TYPE, "application/json")
                .body(payload.to_string())
                .send()
                .await
                .map_err(|e| {
                    self.diagnostics
                        .log("playlist_url", &format!("YouTube browse failed: {e}"));
                    StaveError::Network(format!("YouTube playlist fetch failed: {e}"))
                })?;

            if !resp.status().is_success() {
                if page_idx == 0 {
                    return Err(StaveError::Network(format!(
                        "YouTube playlist fetch failed (HTTP {})",
                        resp.status().as_u16()
                    )));
                }
                break;
            }

            let body = read_bounded_text(resp, MAX_HTML_BODY_BYTES)
                .await
                .map_err(|e| StaveError::Network(format!("failed to read YouTube response: {e}")))?;
            let Ok(json) = serde_json::from_str::<Value>(&body) else {
                break;
            };
            let parsed = parse_youtube_web_remix_browse(&json, &playlist_title);
            if let Some(t) = parsed.title.filter(|s| !s.trim().is_empty()) {
                playlist_title = t;
            }
            if playlist_cover.is_empty() {
                if let Some(c) = parsed.cover_url.filter(|s| !s.trim().is_empty()) {
                    playlist_cover = c;
                }
            }

            for mut track in parsed.tracks {
                if tracks.len() >= MAX_URL_IMPORT_TRACKS {
                    break;
                }
                if seen_ids.insert(track.source_id.clone()) {
                    track.album = playlist_title.clone();
                    tracks.push(track);
                }
            }

            if tracks.len() >= MAX_URL_IMPORT_TRACKS {
                has_more_at_cap = parsed.continuation.is_some();
                break;
            }
            if let Some(next_tok) = parsed.continuation {
                continuation = Some(next_tok);
            } else {
                break;
            }
        }

        if tracks.is_empty() {
            return Err(StaveError::NotFound(
                "no tracks found in YouTube playlist (verify it is public)".to_string(),
            ));
        }

        Ok(PlaylistUrlPreview {
            platform: Some(PlaylistUrlPlatform::Youtube),
            source_url: source_url.to_string(),
            title: playlist_title,
            cover_url: playlist_cover,
            track_count: tracks.len(),
            total_available: None,
            truncated: has_more_at_cap,
            truncation_reason: if has_more_at_cap {
                Some("cap_reached".to_string())
            } else {
                None
            },
            tracks,
        })
    }
}

pub async fn import_playlist_from_url_preview(
    library: &LibraryStore,
    catalog: &CatalogClient,
    preview: &PlaylistUrlPreview,
    custom_title: Option<&str>,
) -> StaveResult<PlaylistImportSummary> {
    let effective_title = custom_title
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| preview.title.trim());
    if effective_title.is_empty() {
        return Err(StaveError::InvalidInput(
            "playlist title cannot be blank".to_string(),
        ));
    }
    if preview.tracks.is_empty() {
        return Err(StaveError::InvalidInput(
            "playlist preview has no tracks".to_string(),
        ));
    }

    let limited: Vec<PlaylistUrlTrack> = preview
        .tracks
        .iter()
        .take(MAX_URL_IMPORT_TRACKS)
        .cloned()
        .collect();
    let total_parsed = limited.len();

    let semaphore = Arc::new(Semaphore::new(URL_ENRICH_CONCURRENCY));
    let mut join_set = JoinSet::new();

    for (idx, item) in limited.into_iter().enumerate() {
        if let Some(dz_id) = item
            .deezer_track_id
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            let direct = Track {
                id: dz_id.to_string(),
                title: item.title,
                artist: item.artist,
                album: item.album,
                cover_url: item.cover_url,
                duration_seconds: item.duration_seconds,
                is_liked: false,
                stream_url: None,
                album_id: item.deezer_album_id,
                artist_id: item.deezer_artist_id,
                added_at: now_unix_ms(),
            };
            join_set.spawn(async move { (idx, direct, true) });
            continue;
        }

        let sem = Arc::clone(&semaphore);
        let client = catalog.clone();
        join_set.spawn(async move {
            let _permit = sem.acquire_owned().await;
            let file_track = PlaylistFileTrack {
                title: item.title.clone(),
                artist: item.artist.clone(),
                album: item.album.clone(),
                isrc: String::new(),
                tidal_id: String::new(),
                duration_seconds: item.duration_seconds,
            };
            let query = if item.artist.trim().is_empty() {
                item.title.clone()
            } else {
                format!("{} {}", item.artist, item.title)
            };
            let matched = match client.search_tracks(&query, ENRICH_SEARCH_LIMIT).await {
                Ok(results) => pick_best_catalog_match(&file_track, &results),
                Err(_) => None,
            };
            match matched {
                Some(track) => (idx, track, true),
                None => {
                    let fallback_id = item
                        .youtube_video_id
                        .as_deref()
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .map(str::to_string)
                        .unwrap_or_else(|| compute_fallback_track_id(&item.title, &item.artist));
                    let fallback = Track {
                        id: fallback_id,
                        title: item.title,
                        artist: item.artist,
                        album: item.album,
                        cover_url: item.cover_url,
                        duration_seconds: item.duration_seconds,
                        is_liked: false,
                        stream_url: None,
                        album_id: None,
                        artist_id: None,
                        added_at: now_unix_ms(),
                    };
                    (idx, fallback, false)
                }
            }
        });
    }

    let mut resolved = Vec::with_capacity(total_parsed);
    while let Some(res) = join_set.join_next().await {
        if let Ok(entry) = res {
            resolved.push(entry);
        }
    }
    resolved.sort_by_key(|(idx, _, _)| *idx);

    let ordered: Vec<(Track, bool)> = resolved
        .into_iter()
        .map(|(_, track, is_matched)| (track, is_matched))
        .collect();

    let (playlist, matched_catalog, fallback_imported) = library
        .create_playlist_with_tracks_and_cover_atomic(
            effective_title,
            "",
            &preview.cover_url,
            &ordered,
        )?;

    Ok(PlaylistImportSummary {
        playlist_id: playlist.id,
        title: effective_title.to_string(),
        total_parsed,
        matched_catalog,
        fallback_imported,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::catalog::CatalogConfig;
    use crate::test_support::{MockResponse, TestHttpServer};

    fn test_url_client(base_url: &str) -> PlaylistUrlClient {
        PlaylistUrlClient::new(
            PlaylistUrlConfig {
                spotify_embed_base_url: base_url.to_string(),
                spotify_pathfinder_url: format!("{base_url}/pathfinder"),
                deezer_api_base_url: base_url.to_string(),
                youtube_browse_url: format!("{base_url}/ytbrowse"),
                request_timeout: Duration::from_secs(5),
                allow_insecure_endpoints_for_tests: true,
            },
            Arc::new(DiagnosticsBuffer::new(32)),
        )
        .expect("build test url client")
    }

    #[tokio::test]
    async fn test_host_whitelist_rejects_arbitrary_and_private_urls() {
        let client = PlaylistUrlClient::with_defaults(Arc::new(DiagnosticsBuffer::new(16)))
            .expect("default url client");
        for bad in [
            "",
            "https://evil.example/playlist/123",
            "http://127.0.0.1:8080/playlist/123",
            "https://169.254.169.254/latest/meta-data/",
            "http://open.spotify.com/playlist/123",
            "https://user:pass@open.spotify.com/playlist/123",
            "https://notspotify.com/playlist/123",
        ] {
            let err = client.inspect_url(bad).await;
            assert!(
                matches!(err, Err(StaveError::InvalidInput(_))),
                "expected InvalidInput for {bad:?}, got {err:?}"
            );
        }
        assert!(is_allowed_playlist_host("open.spotify.com"));
        assert!(is_allowed_playlist_host("music.apple.com"));
        assert!(is_allowed_playlist_host("www.deezer.com"));
        assert!(is_allowed_playlist_host("music.youtube.com"));
        assert!(!is_allowed_playlist_host("spotify.com.evil.example"));
    }

    #[tokio::test]
    async fn test_spotify_embed_and_pathfinder_pagination_and_cap_truncation() {
        let server = TestHttpServer::start(|req| {
            let t = req.target.as_str();
            if t.starts_with("/embed/playlist/ABC123") {
                let next_data = json!({
                    "props": {
                        "pageProps": {
                            "state": {
                                "data": {
                                    "entity": {
                                        "name": "Mega Rock",
                                        "coverArt": { "sources": [{ "url": "https://cdn.example/sp.jpg" }] },
                                        "trackList": []
                                    }
                                },
                                "settings": { "session": { "accessToken": "tok_123" } }
                            }
                        }
                    }
                });
                MockResponse::text(
                    200,
                    format!(r#"<html><script id="__NEXT_DATA__" type="application/json">{next_data}</script></html>"#),
                )
            } else if t.starts_with("/pathfinder") {
                let parsed = Url::parse(&format!("http://local{t}")).unwrap();
                let vars_raw = parsed
                    .query_pairs()
                    .find(|(k, _)| k == "variables")
                    .map(|(_, v)| v.to_string())
                    .unwrap_or_default();
                let vars: Value = serde_json::from_str(&vars_raw).unwrap();
                let offset = vars["offset"].as_u64().unwrap_or(0) as usize;
                let limit = vars["limit"].as_u64().unwrap_or(100) as usize;
                let items: Vec<Value> = (offset..offset + limit)
                    .map(|i| {
                        json!({
                            "itemV2": {
                                "data": {
                                    "uri": format!("spotify:track:tr{i}"),
                                    "name": format!("Song {i}"),
                                    "artists": { "items": [{ "profile": { "name": "Band" } }] },
                                    "albumOfTrack": { "name": "LP", "coverArt": { "sources": [{ "url": "https://cdn.example/a.jpg" }] } },
                                    "trackDuration": { "totalMilliseconds": 200000 }
                                }
                            }
                        })
                    })
                    .collect();
                MockResponse::json(
                    200,
                    json!({
                        "data": {
                            "playlistV2": {
                                "content": {
                                    "totalCount": 620,
                                    "items": items
                                }
                            }
                        }
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(404, "not found")
            }
        })
        .await;

        let client = test_url_client(&server.base_url());
        let preview = client
            .inspect_url("https://open.spotify.com/playlist/ABC123")
            .await
            .expect("spotify preview ok");
        assert_eq!(preview.platform, Some(PlaylistUrlPlatform::Spotify));
        assert_eq!(preview.title, "Mega Rock");
        assert_eq!(preview.track_count, MAX_URL_IMPORT_TRACKS);
        assert_eq!(preview.total_available, Some(620));
        assert!(preview.truncated);
        assert_eq!(preview.truncation_reason.as_deref(), Some("cap_reached"));
    }

    #[tokio::test]
    async fn test_spotify_embed_fallback_when_pathfinder_fails() {
        let server = TestHttpServer::start(|req| {
            if req.target.starts_with("/embed/playlist/FB1") {
                let track_list: Vec<Value> = (0..100)
                    .map(|i| {
                        json!({
                            "uri": format!("spotify:track:fb{i}"),
                            "title": format!("Embed {i}"),
                            "subtitle": "Artist &amp; Co",
                            "duration": 180000
                        })
                    })
                    .collect();
                let next_data = json!({
                    "props": {
                        "pageProps": {
                            "state": {
                                "data": {
                                    "entity": {
                                        "name": "Fallback &amp; Hits",
                                        "coverArt": { "sources": [{ "url": "https://cdn.example/fb.jpg" }] },
                                        "trackList": track_list
                                    }
                                },
                                "settings": { "session": { "accessToken": "tok" } }
                            }
                        }
                    }
                });
                MockResponse::text(
                    200,
                    format!(r#"<html><script id="__NEXT_DATA__" type="application/json">{next_data}</script></html>"#),
                )
            } else {
                MockResponse::text(500, "pathfinder down")
            }
        })
        .await;

        let client = test_url_client(&server.base_url());
        let preview = client
            .inspect_url("spotify:playlist:FB1")
            .await
            .expect("spotify embed fallback ok");
        assert_eq!(preview.title, "Fallback & Hits");
        assert_eq!(preview.track_count, 100);
        assert_eq!(preview.tracks[0].artist, "Artist & Co");
        assert!(preview.truncated);
        assert_eq!(
            preview.truncation_reason.as_deref(),
            Some("spotify_embed_fallback")
        );
    }

    #[test]
    fn test_apple_music_serialized_server_data_and_ld_json_fallback() {
        let ssd = json!({
            "data": [{
                "data": {
                    "sections": [
                        {
                            "itemKind": "containerDetailHeaderLockup",
                            "items": [{
                                "title": "Successi IT",
                                "artwork": { "dictionary": { "url": "https://is1.mzstatic.com/{w}x{h}bb.{f}" } }
                            }]
                        },
                        {
                            "itemKind": "trackLockup",
                            "nextPage": "cursor_2",
                            "items": [{
                                "id": "42",
                                "title": "Fammi sapere",
                                "artistName": "Marco Mengoni",
                                "tertiaryLinks": [{ "title": "Album Test" }],
                                "duration": 229500,
                                "artwork": { "dictionary": { "url": "https://is1.mzstatic.com/t/{w}x{h}.{f}" } }
                            }]
                        }
                    ]
                }
            }]
        });
        let html_ssd = format!(r#"<html><script id="serialized-server-data" type="application/json">{ssd}</script></html>"#);
        let parsed = parse_apple_music_html(&html_ssd, "https://music.apple.com/it/playlist/x/pl.1")
            .expect("apple ssd parse ok");
        assert_eq!(parsed.title, "Successi IT");
        assert_eq!(parsed.cover_url, "https://is1.mzstatic.com/600x600bb.jpg");
        assert_eq!(parsed.tracks[0].artist, "Marco Mengoni");
        assert_eq!(parsed.tracks[0].album, "Album Test");
        assert_eq!(parsed.tracks[0].duration_seconds, 229);
        assert!(parsed.truncated);
        assert_eq!(parsed.truncation_reason.as_deref(), Some("apple_ssr_limit"));

        let ld = json!({
            "@type": "MusicPlaylist",
            "name": "LD Playlist",
            "track": [{
                "name": "Aria",
                "byArtist": { "name": "Singer" },
                "duration": "PT3M15S"
            }]
        });
        let html_ld = format!(r#"<html><script type="application/ld+json">{ld}</script></html>"#);
        let parsed_ld = parse_apple_music_html(&html_ld, "https://music.apple.com/it/playlist/y/pl.2")
            .expect("apple ld json fallback ok");
        assert_eq!(parsed_ld.title, "LD Playlist");
        assert_eq!(parsed_ld.tracks[0].artist, "Singer");
        assert_eq!(parsed_ld.tracks[0].duration_seconds, 195);
    }

    #[tokio::test]
    async fn test_deezer_playlist_and_direct_import_without_search() {
        let search_hits = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let hits_srv = Arc::clone(&search_hits);
        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/search") {
                hits_srv.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                MockResponse::json(200, json!({ "data": [] }).to_string())
            } else if req.target.starts_with("/playlist/999/tracks") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [{
                            "id": 2,
                            "title": "Second",
                            "duration": 200,
                            "artist": { "id": 20, "name": "Art 2" },
                            "album": { "id": 200, "title": "Alb 2", "cover_xl": "https://cdn/2.jpg" }
                        }]
                    })
                    .to_string(),
                )
            } else if req.target.starts_with("/playlist/999") {
                MockResponse::json(
                    200,
                    json!({
                        "id": 999,
                        "title": "DZ Mix",
                        "picture_xl": "https://cdn/pl.jpg",
                        "nb_tracks": 2,
                        "tracks": {
                            "data": [{
                                "id": 1,
                                "title": "First",
                                "duration": 180,
                                "artist": { "id": 10, "name": "Art 1" },
                                "album": { "id": 100, "title": "Alb 1", "cover_xl": "https://cdn/1.jpg" }
                            }]
                        }
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(404, "not found")
            }
        })
        .await;

        let url_client = test_url_client(&server.base_url());
        let preview = url_client
            .inspect_url("https://www.deezer.com/playlist/999")
            .await
            .expect("deezer preview ok");
        assert_eq!(preview.platform, Some(PlaylistUrlPlatform::Deezer));
        assert_eq!(preview.track_count, 2);

        let dir = std::env::temp_dir().join(format!(
            "stave_url_imp_dz_{}_{}",
            std::process::id(),
            now_unix_ms()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let library = LibraryStore::open(&dir.join("lib.sqlite3")).unwrap();
        let catalog = CatalogClient::new(
            CatalogConfig {
                deezer_base_url: server.base_url(),
                itunes_base_url: server.base_url(),
                allow_insecure_endpoints_for_tests: true,
                ..CatalogConfig::default()
            },
            Arc::new(DiagnosticsBuffer::new(16)),
        )
        .unwrap();

        let summary = import_playlist_from_url_preview(&library, &catalog, &preview, Some("Custom DZ"))
            .await
            .expect("direct deezer import ok");
        assert_eq!(summary.title, "Custom DZ");
        assert_eq!(summary.matched_catalog, 2);
        assert_eq!(summary.fallback_imported, 0);
        assert_eq!(search_hits.load(std::sync::atomic::Ordering::SeqCst), 0);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_youtube_web_remix_browse_pagination_and_video_id_fallback() {
        let json = json!({
            "header": {
                "musicResponsiveHeaderRenderer": {
                    "title": { "runs": [{ "text": "YT Hits" }] },
                    "thumbnail": { "musicThumbnailRenderer": { "thumbnail": { "thumbnails": [{ "url": "https://img/yt.jpg" }] } } }
                }
            },
            "contents": [
                {
                    "musicResponsiveListItemRenderer": {
                        "playlistItemData": { "videoId": "kPa7bsKwL-c" },
                        "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Die With A Smile (Official Video)" }] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Lady Gaga e Bruno Mars • 100M" }] } } }
                        ],
                        "fixedColumns": [
                            { "musicResponsiveListItemFixedColumnRenderer": { "text": { "runs": [{ "text": "4:13" }] } } }
                        ]
                    }
                },
                {
                    "continuationItemRenderer": {
                        "continuationEndpoint": {
                            "continuationCommand": { "token": "next_tok" }
                        }
                    }
                }
            ]
        });
        let page = parse_youtube_web_remix_browse(&json, "Fallback");
        assert_eq!(page.title.as_deref(), Some("YT Hits"));
        assert_eq!(page.cover_url.as_deref(), Some("https://img/yt.jpg"));
        assert_eq!(page.tracks.len(), 1);
        assert_eq!(page.tracks[0].title, "Die With A Smile");
        assert_eq!(page.tracks[0].artist, "Lady Gaga e Bruno Mars");
        assert_eq!(page.tracks[0].duration_seconds, 253);
        assert_eq!(page.tracks[0].youtube_video_id.as_deref(), Some("kPa7bsKwL-c"));
        assert_eq!(page.continuation.as_deref(), Some("next_tok"));
    }

    #[tokio::test]
    async fn test_import_preview_enrichment_matched_and_fallback_summary() {
        let server = TestHttpServer::start(|req| {
            if req.target.contains("Hit") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [{
                            "id": 555,
                            "title": "Big Hit",
                            "duration": 200,
                            "artist": { "id": 5, "name": "Star" },
                            "album": { "id": 50, "title": "LP", "cover_xl": "https://cdn/50.jpg" }
                        }]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(200, json!({ "data": [] }).to_string())
            }
        })
        .await;

        let dir = std::env::temp_dir().join(format!(
            "stave_url_imp_enr_{}_{}",
            std::process::id(),
            now_unix_ms()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let library = LibraryStore::open(&dir.join("lib.sqlite3")).unwrap();
        let catalog = CatalogClient::new(
            CatalogConfig {
                deezer_base_url: server.base_url(),
                itunes_base_url: server.base_url(),
                allow_insecure_endpoints_for_tests: true,
                ..CatalogConfig::default()
            },
            Arc::new(DiagnosticsBuffer::new(16)),
        )
        .unwrap();

        let preview = PlaylistUrlPreview {
            platform: Some(PlaylistUrlPlatform::Youtube),
            source_url: "https://www.youtube.com/playlist?list=PL123".to_string(),
            title: "Mixed".to_string(),
            cover_url: "https://cdn/pl.jpg".to_string(),
            track_count: 2,
            tracks: vec![
                PlaylistUrlTrack {
                    source_id: "yt_1".to_string(),
                    title: "Big Hit".to_string(),
                    artist: "Star".to_string(),
                    album: "Mixed".to_string(),
                    duration_seconds: 200,
                    youtube_video_id: Some("vidMatch111".to_string()),
                    ..PlaylistUrlTrack::default()
                },
                PlaylistUrlTrack {
                    source_id: "yt_2".to_string(),
                    title: "Obscure Track".to_string(),
                    artist: "Unknown".to_string(),
                    album: "Mixed".to_string(),
                    duration_seconds: 150,
                    youtube_video_id: Some("vidFallb222".to_string()),
                    ..PlaylistUrlTrack::default()
                },
            ],
            ..PlaylistUrlPreview::default()
        };

        let summary = import_playlist_from_url_preview(&library, &catalog, &preview, None)
            .await
            .expect("enrichment import ok");
        assert_eq!(summary.total_parsed, 2);
        assert_eq!(summary.matched_catalog, 1);
        assert_eq!(summary.fallback_imported, 1);

        let snap = library.snapshot().unwrap();
        assert_eq!(snap.playlists.len(), 1);
        assert_eq!(snap.playlists[0].cover_url, "https://cdn/pl.jpg");
        assert_eq!(snap.playlists[0].tracks[0].id, "dz_555");
        assert_eq!(snap.playlists[0].tracks[1].id, "vidFallb222");
        let _ = std::fs::remove_dir_all(&dir);
    }
}
