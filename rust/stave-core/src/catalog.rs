use std::collections::{HashSet, VecDeque};
use std::sync::{Arc, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use regex::Regex;
use reqwest::header::{ACCEPT, USER_AGENT};
use reqwest::redirect::Policy as RedirectPolicy;
use reqwest::Client;
use serde_json::Value;
use tokio::sync::Semaphore;
use tokio::task::JoinSet;
use url::Url;

use crate::diagnostics::DiagnosticsBuffer;
use crate::error::{StaveError, StaveResult};
use crate::models::{
    Album, Artist, CatalogPlaylistSummary, GenreId, GenreOverview, Playlist, Track,
};
use crate::stream::{
    check_redirect_target, read_bounded_text, validate_base_url_keeping_path, PublicIpDnsResolver,
    MAX_JSON_BODY_BYTES,
};

const DEEZER_PLACEHOLDER_HASH: &str = "d41d8cd98f00b204e9800998ecf8427e";
const ITALIAN_TOP_PLAYLIST_ID: &str = "1116187241";
const DEEZER_QUOTA_ERROR_CODE: u64 = 4;
const DEEZER_QUOTA_RETRY_DELAY: Duration = Duration::from_millis(600);
const GENRE_TRACKS_LIMIT: usize = 30;
const GENRE_RADIO_TOP_UP_THRESHOLD: usize = 20;
const GENRE_PLAYLISTS_LIMIT: usize = 8;
const GENRE_PLAYLISTS_MIN_TRACKS: i32 = 15;
const GENRE_PLAYLISTS_MIN_NON_SEASONAL: usize = 4;
const GENRE_ALBUMS_LIMIT: usize = 8;
const ARTIST_SEARCH_FETCH_LIMIT: usize = 30;
const ITUNES_ARTWORK_FALLBACK_LIMIT: usize = 5;
const ITUNES_ARTWORK_MAX_CONCURRENCY: usize = 4;
const ITUNES_EMPTY_FALLBACK_LIMIT: usize = 8;
const MAX_RADIO_RELATED_ARTISTS: usize = 6;
const MAX_RADIO_CANDIDATE_ARTISTS: usize = 7;
const RADIO_TOP_TRACKS_PER_ARTIST: usize = 6;
const RADIO_ENRICH_THRESHOLD: usize = 15;
const RADIO_ENRICH_SEARCH_LIMIT: usize = 25;
const SHORT_ARTIST_MAX_CHARS: usize = 5;
const MAX_FUZZY_DISTANCE_RATIO: f64 = 0.12;

#[derive(Debug, Clone)]
pub struct CatalogConfig {
    pub deezer_base_url: String,
    pub itunes_base_url: String,
    pub user_agent: String,
    pub request_timeout: Duration,
    pub allow_insecure_endpoints_for_tests: bool,
}

impl Default for CatalogConfig {
    fn default() -> Self {
        Self {
            deezer_base_url: "https://api.deezer.com".to_string(),
            itunes_base_url: "https://itunes.apple.com".to_string(),
            user_agent: "Stave/2.0.0".to_string(),
            request_timeout: Duration::from_secs(10),
            allow_insecure_endpoints_for_tests: false,
        }
    }
}

fn paren_collab_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\s*\((?:feat\.?|ft\.?|featuring|with|prod\.?)[^)]*\)")
            .expect("valid paren collab regex")
    })
}

fn bracket_collab_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\s*\[(?:feat\.?|ft\.?|featuring|with|prod\.?)[^\]]*\]")
            .expect("valid bracket collab regex")
    })
}

fn collab_split_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\s+(?:feat\.?|ft\.?|featuring|with|prod\.?|x|[/&e])\s+|\s*,\s*")
            .expect("valid collab split regex")
    })
}

fn trailing_paren_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s*\([^)]*\)$").expect("valid trailing paren regex"))
}

fn trailing_release_tag_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\s*-\s*(?:single|ep)$").expect("valid trailing release tag regex")
    })
}

pub fn is_valid_deezer_picture(url: Option<&str>) -> bool {
    let Some(raw) = url else {
        return false;
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return false;
    }
    if trimmed
        .to_ascii_lowercase()
        .contains(DEEZER_PLACEHOLDER_HASH)
    {
        return false;
    }
    if trimmed.contains("/artist//") {
        return false;
    }
    true
}

pub fn clean_artist_name(raw: &str) -> String {
    if raw.trim().is_empty() {
        return raw.to_string();
    }

    let without_paren = paren_collab_regex().replace_all(raw, "");
    let without_bracket = bracket_collab_regex().replace_all(&without_paren, "");

    let first_part = collab_split_regex()
        .split(&without_bracket)
        .find(|part| !part.trim().is_empty())
        .unwrap_or(&without_bracket);

    let without_trailing_paren = trailing_paren_regex().replace(first_part, "");
    let without_release_tag = trailing_release_tag_regex().replace(&without_trailing_paren, "");
    let trimmed = without_release_tag.trim();
    if trimmed.is_empty() {
        raw.trim().to_string()
    } else {
        trimmed.to_string()
    }
}

pub fn normalize_artist_name(input: &str) -> String {
    crate::stream::fold_unicode_for_matching(input)
}

fn levenshtein(a: &str, b: &str) -> usize {
    let b_chars: Vec<char> = b.chars().collect();
    let mut dp: Vec<usize> = (0..=b_chars.len()).collect();
    for (i, a_ch) in a.chars().enumerate() {
        let mut prev = dp[0];
        dp[0] = i + 1;
        for (j, &b_ch) in b_chars.iter().enumerate() {
            let temp = dp[j + 1];
            dp[j + 1] = if a_ch == b_ch {
                prev
            } else {
                1 + prev.min(dp[j + 1]).min(dp[j])
            };
            prev = temp;
        }
    }
    dp[b_chars.len()]
}

fn non_blank_str(obj: &serde_json::Map<String, Value>, key: &str) -> Option<String> {
    obj.get(key)
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn json_u64(obj: &serde_json::Map<String, Value>, key: &str) -> Option<u64> {
    obj.get(key).and_then(|v| {
        v.as_u64()
            .or_else(|| v.as_i64().and_then(|n| u64::try_from(n).ok()))
    })
}

fn extract_deezer_artist_picture(obj: &serde_json::Map<String, Value>) -> Option<String> {
    for key in ["picture_xl", "picture_big", "picture_medium", "picture"] {
        if let Some(url) = non_blank_str(obj, key) {
            if is_valid_deezer_picture(Some(&url)) {
                return Some(url);
            }
        }
    }
    None
}

fn extract_album_cover(obj: &serde_json::Map<String, Value>) -> String {
    for key in ["cover_xl", "cover_big", "cover_medium"] {
        if let Some(url) = non_blank_str(obj, key) {
            return url;
        }
    }
    String::new()
}

fn parse_deezer_artist(obj: &serde_json::Map<String, Value>) -> Option<Artist> {
    let id = json_u64(obj, "id").unwrap_or(0);
    if id == 0 {
        return None;
    }
    let name = non_blank_str(obj, "name").unwrap_or_else(|| "Artista".to_string());
    let image_url = extract_deezer_artist_picture(obj).unwrap_or_default();
    let fan_u64 = json_u64(obj, "nb_fan");
    let fan_count = fan_u64.map(|n| n.min(i32::MAX as u64) as i32).unwrap_or(0);
    let monthly_listeners = fan_u64.map(|n| format!("{n} fan")).unwrap_or_default();

    Some(Artist {
        id: id.to_string(),
        name,
        image_url,
        monthly_listeners,
        fan_count,
    })
}

fn parse_track_from_item(
    item: &serde_json::Map<String, Value>,
    use_title_short: bool,
    fallback_cover: Option<&str>,
    fallback_album_title: Option<&str>,
    fallback_album_id: Option<&str>,
    fallback_artist_name: Option<&str>,
) -> Option<Track> {
    let track_id = json_u64(item, "id").unwrap_or(0);
    if track_id == 0 {
        return None;
    }

    let stream_url = non_blank_str(item, "preview");

    let title = if use_title_short {
        non_blank_str(item, "title_short")
            .or_else(|| non_blank_str(item, "title"))
            .unwrap_or_else(|| "Brano sconosciuto".to_string())
    } else {
        non_blank_str(item, "title").unwrap_or_else(|| "Brano sconosciuto".to_string())
    };

    let duration_seconds = json_u64(item, "duration")
        .map(|n| n.min(i32::MAX as u64) as i32)
        .unwrap_or(0);

    let artist_obj = item.get("artist").and_then(Value::as_object);
    let artist_name = artist_obj
        .and_then(|a| non_blank_str(a, "name"))
        .or_else(|| fallback_artist_name.map(str::to_string))
        .unwrap_or_else(|| "Artista sconosciuto".to_string());
    let artist_id = artist_obj
        .and_then(|a| json_u64(a, "id"))
        .filter(|&id| id > 0)
        .map(|id| id.to_string());
    let artist_picture = artist_obj
        .and_then(extract_deezer_artist_picture)
        .unwrap_or_default();

    let album_obj = item.get("album").and_then(Value::as_object);
    let album_title = album_obj
        .and_then(|a| non_blank_str(a, "title"))
        .or_else(|| fallback_album_title.map(str::to_string))
        .unwrap_or_else(|| "Album".to_string());
    let album_id = album_obj
        .and_then(|a| json_u64(a, "id"))
        .filter(|&id| id > 0)
        .map(|id| id.to_string())
        .or_else(|| fallback_album_id.map(str::to_string));

    let album_cover = album_obj.map(extract_album_cover).unwrap_or_default();
    let cover_url = if !album_cover.is_empty() {
        album_cover
    } else if let Some(fc) = fallback_cover.filter(|s| !s.is_empty()) {
        fc.to_string()
    } else {
        artist_picture
    };

    Some(Track {
        id: format!("dz_{track_id}"),
        title,
        artist: artist_name,
        album: album_title,
        cover_url,
        duration_seconds,
        is_liked: false,
        stream_url,
        album_id,
        artist_id,
        added_at: 0,
    })
}

fn track_dedupe_key(track: &Track) -> String {
    format!(
        "{}|{}",
        track.title.trim().to_lowercase(),
        track.artist.trim().to_lowercase()
    )
}

struct GenreSpec {
    genre_id: Option<u32>,
    radios: &'static [u64],
    editors: &'static [u64],
    editorial_playlists: &'static [&'static str],
    extra_charts: &'static [u32],
}

fn genre_spec(genre: GenreId) -> GenreSpec {
    match genre {
        GenreId::Pop => GenreSpec {
            genre_id: Some(132),
            radios: &[31061, 37151],
            editors: &[753546365],
            editorial_playlists: &["1036183001", "248297032", "867825522"],
            extra_charts: &[],
        },
        GenreId::HipHop => GenreSpec {
            genre_id: Some(116),
            radios: &[30991, 42302],
            editors: &[917475151],
            editorial_playlists: &["1724212365", "12547421383", "7662551722"],
            extra_charts: &[],
        },
        GenreId::Italian => GenreSpec {
            genre_id: None,
            radios: &[31531],
            editors: &[],
            editorial_playlists: &[
                "6911975164",
                "1931998962",
                "3428621262",
                "579513551",
                ITALIAN_TOP_PLAYLIST_ID,
            ],
            extra_charts: &[],
        },
        GenreId::Electronic => GenreSpec {
            genre_id: Some(106),
            radios: &[30621, 30951, 648],
            editors: &[752926945],
            editorial_playlists: &["1902101402", "706093725", "1265545381", "1950581322"],
            extra_charts: &[113],
        },
        GenreId::Rock => GenreSpec {
            genre_id: Some(152),
            radios: &[37765, 42182],
            editors: &[753566875],
            editorial_playlists: &["1306931615", "3126664682", "1405240385", "8621268482"],
            extra_charts: &[],
        },
        GenreId::Rnb => GenreSpec {
            genre_id: Some(165),
            radios: &[30881, 30811],
            editors: &[],
            editorial_playlists: &["1999466402", "2021626162", "1257789321"],
            extra_charts: &[],
        },
        GenreId::Indie => GenreSpec {
            genre_id: Some(85),
            radios: &[30771, 30781],
            editors: &[753543485],
            editorial_playlists: &["1402845615", "1750314842", "8929584182", "9341070582"],
            extra_charts: &[],
        },
        GenreId::Jazz => GenreSpec {
            genre_id: Some(129),
            radios: &[31031, 31051],
            editors: &[902801015],
            editorial_playlists: &["1615514485", "1914526462", "3530284002", "13671548381"],
            extra_charts: &[],
        },
        GenreId::Classical => GenreSpec {
            genre_id: Some(98),
            radios: &[30661, 42502],
            editors: &[353978015],
            editorial_playlists: &["747148961", "1618355015", "4590807924", "1699167521"],
            extra_charts: &[],
        },
        GenreId::Metal => GenreSpec {
            genre_id: Some(464),
            radios: &[30901, 42222],
            editors: &[577457871],
            editorial_playlists: &["2655390504", "1050179021", "1367442165", "1159266401"],
            extra_charts: &[],
        },
        GenreId::Latin => GenreSpec {
            genre_id: Some(197),
            radios: &[30941, 36791],
            editors: &[3115986664],
            editorial_playlists: &["178699142", "1273315391", "789123393", "3482267886"],
            extra_charts: &[122],
        },
        GenreId::SoulFunk => GenreSpec {
            genre_id: Some(169),
            radios: &[42402, 30831, 30861],
            editors: &[2862678264],
            editorial_playlists: &["4485213484", "5505174422", "1950386602", "1257789321"],
            extra_charts: &[],
        },
    }
}

fn is_seasonal_playlist_title(title: &str) -> bool {
    let lower = title.to_lowercase();
    [
        "christmas",
        "xmas",
        "natale",
        "noel",
        "noël",
        "holiday",
        "halloween",
    ]
    .iter()
    .any(|kw| lower.contains(kw))
}

fn now_epoch_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis().min(i64::MAX as u128) as i64)
        .unwrap_or(0)
}

fn extract_playlist_cover(obj: &serde_json::Map<String, Value>) -> String {
    ["picture_xl", "picture_big", "picture_medium"]
        .iter()
        .find_map(|key| non_blank_str(obj, key))
        .unwrap_or_default()
}

fn parse_playlist_summary(obj: &serde_json::Map<String, Value>) -> Option<CatalogPlaylistSummary> {
    let id = json_u64(obj, "id").unwrap_or(0);
    if id == 0 {
        return None;
    }
    let title = non_blank_str(obj, "title").unwrap_or_else(|| "Playlist".to_string());
    let description = non_blank_str(obj, "description").unwrap_or_default();
    let cover_url = extract_playlist_cover(obj);
    let creator = obj
        .get("creator")
        .and_then(Value::as_object)
        .and_then(|c| non_blank_str(c, "name"))
        .or_else(|| {
            obj.get("user")
                .and_then(Value::as_object)
                .and_then(|u| non_blank_str(u, "name"))
        })
        .unwrap_or_default();
    let track_count = json_u64(obj, "nb_tracks")
        .or_else(|| {
            obj.get("tracks")
                .and_then(Value::as_object)
                .and_then(|t| t.get("data"))
                .and_then(Value::as_array)
                .map(|a| a.len() as u64)
        })
        .map(|n| n.min(i32::MAX as u64) as i32)
        .unwrap_or(0);

    Some(CatalogPlaylistSummary {
        id: id.to_string(),
        title,
        description,
        cover_url,
        creator,
        track_count,
    })
}

fn parse_album_summary(item: &serde_json::Map<String, Value>) -> Option<Album> {
    let album_id = json_u64(item, "id").unwrap_or(0);
    if album_id == 0 {
        return None;
    }
    let record_type = non_blank_str(item, "record_type")
        .map(|s| s.to_lowercase())
        .unwrap_or_else(|| "album".to_string());
    let title = non_blank_str(item, "title").unwrap_or_else(|| "Album".to_string());
    let cover_url = extract_album_cover(item);
    let artist = item
        .get("artist")
        .and_then(Value::as_object)
        .and_then(|a| non_blank_str(a, "name"))
        .unwrap_or_default();
    let release_year = non_blank_str(item, "release_date")
        .map(|d| d.chars().take(4).collect())
        .unwrap_or_default();

    Some(Album {
        id: album_id.to_string(),
        title,
        artist,
        cover_url,
        release_year,
        record_type,
        tracks: Vec::new(),
    })
}

fn append_unique_tracks(
    out: &mut Vec<Track>,
    seen_ids: &mut HashSet<String>,
    seen_keys: &mut HashSet<String>,
    candidates: Vec<Track>,
    limit: usize,
) {
    for track in candidates {
        if out.len() >= limit {
            break;
        }
        let key = track_dedupe_key(&track);
        if seen_ids.contains(&track.id) || seen_keys.contains(&key) {
            continue;
        }
        seen_ids.insert(track.id.clone());
        seen_keys.insert(key);
        out.push(track);
    }
}

fn join_partial_errors(errors: Vec<String>) -> Option<String> {
    if errors.is_empty() {
        None
    } else {
        Some(errors.join(" | "))
    }
}

fn extract_numeric_id(raw_id: &str) -> Option<String> {
    let trimmed = raw_id.trim();
    let stripped = trimmed
        .strip_prefix("dz_")
        .or_else(|| trimmed.strip_prefix("DZ_"))
        .unwrap_or(trimmed);
    if stripped.is_empty() || !stripped.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let parsed = stripped.parse::<u64>().ok()?;
    if parsed == 0 {
        return None;
    }
    Some(parsed.to_string())
}

fn upgrade_itunes_artwork(raw: &str) -> String {
    raw.replace("100x100bb", "600x600bb")
}

#[derive(Clone)]
pub struct CatalogClient {
    config: CatalogConfig,
    deezer_base_url: String,
    itunes_base_url: String,
    client: Client,
    diagnostics: Arc<DiagnosticsBuffer>,
}

impl CatalogClient {
    pub fn new(config: CatalogConfig, diagnostics: Arc<DiagnosticsBuffer>) -> StaveResult<Self> {
        let allow_insecure = config.allow_insecure_endpoints_for_tests;
        let deezer_base_url =
            validate_base_url_keeping_path(&config.deezer_base_url, allow_insecure)
                .ok_or_else(|| StaveError::InvalidInput("invalid deezer_base_url".to_string()))?;
        let itunes_base_url =
            validate_base_url_keeping_path(&config.itunes_base_url, allow_insecure)
                .ok_or_else(|| StaveError::InvalidInput("invalid itunes_base_url".to_string()))?;

        let redirect_policy = RedirectPolicy::custom(move |attempt| {
            match check_redirect_target(
                attempt.url().as_str(),
                attempt.previous().len(),
                allow_insecure,
            ) {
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
            .map_err(|e| StaveError::Network(format!("failed to build http client: {e}")))?;

        Ok(Self {
            config,
            deezer_base_url,
            itunes_base_url,
            client,
            diagnostics,
        })
    }

    pub fn with_defaults(diagnostics: Arc<DiagnosticsBuffer>) -> StaveResult<Self> {
        Self::new(CatalogConfig::default(), diagnostics)
    }

    fn build_deezer_url(&self, path: &str, params: &[(&str, String)]) -> StaveResult<Url> {
        let mut url = Url::parse(&format!("{}{}", self.deezer_base_url, path))
            .map_err(|e| StaveError::InvalidInput(format!("invalid deezer url: {e}")))?;
        if !params.is_empty() {
            let mut pairs = url.query_pairs_mut();
            for (k, v) in params {
                pairs.append_pair(k, v);
            }
        }
        Ok(url)
    }

    fn build_itunes_url(&self, path: &str, params: &[(&str, String)]) -> StaveResult<Url> {
        let mut url = Url::parse(&format!("{}{}", self.itunes_base_url, path))
            .map_err(|e| StaveError::InvalidInput(format!("invalid itunes url: {e}")))?;
        if !params.is_empty() {
            let mut pairs = url.query_pairs_mut();
            for (k, v) in params {
                pairs.append_pair(k, v);
            }
        }
        Ok(url)
    }

    async fn fetch_json(&self, url: Url, check_deezer_error: bool) -> StaveResult<Value> {
        for attempt in 0..2 {
            let response = self
                .client
                .get(url.clone())
                .header(USER_AGENT, &self.config.user_agent)
                .header(ACCEPT, "application/json")
                .send()
                .await
                .map_err(|e| {
                    self.diagnostics
                        .log("catalog", &format!("HTTP request failed: {e}"));
                    StaveError::Network(format!("catalog request failed: {e}"))
                })?;

            let status = response.status();
            if status == reqwest::StatusCode::NOT_FOUND {
                return Err(StaveError::NotFound(format!(
                    "resource not found (HTTP {})",
                    status.as_u16()
                )));
            }
            if !status.is_success() {
                return Err(StaveError::Network(format!(
                    "catalog API error HTTP {}",
                    status.as_u16()
                )));
            }

            let body = read_bounded_text(response, MAX_JSON_BODY_BYTES)
                .await
                .map_err(|e| StaveError::Network(format!("failed to read catalog body: {e}")))?;
            let json: Value = serde_json::from_str(&body)
                .map_err(|e| StaveError::Network(format!("invalid catalog JSON: {e}")))?;

            if check_deezer_error {
                if let Some(err_obj) = json.get("error").filter(|v| !v.is_null()) {
                    let code = err_obj
                        .as_object()
                        .and_then(|o| json_u64(o, "code"))
                        .unwrap_or(0);
                    let message = err_obj
                        .as_object()
                        .and_then(|o| non_blank_str(o, "message"))
                        .unwrap_or_else(|| "Deezer error".to_string());
                    if code == DEEZER_QUOTA_ERROR_CODE && attempt == 0 {
                        self.diagnostics
                            .log("catalog", "Deezer quota hit (code 4), retrying once");
                        tokio::time::sleep(DEEZER_QUOTA_RETRY_DELAY).await;
                        continue;
                    }
                    if code == 800 {
                        return Err(StaveError::NotFound(message));
                    }
                    return Err(StaveError::Network(message));
                }
            }

            return Ok(json);
        }

        Err(StaveError::Network(
            "catalog request exhausted retries".to_string(),
        ))
    }

    async fn fetch_tracks_from_url(&self, url: Url, limit: usize) -> StaveResult<Vec<Track>> {
        if limit == 0 {
            return Ok(Vec::new());
        }
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };
        let mut seen_ids = HashSet::new();
        let mut tracks = Vec::new();
        for item in data.iter().filter_map(Value::as_object) {
            if let Some(track) = parse_track_from_item(item, false, None, None, None, None) {
                if seen_ids.insert(track.id.clone()) {
                    tracks.push(track);
                    if tracks.len() >= limit {
                        break;
                    }
                }
            }
        }
        Ok(tracks)
    }

    async fn fetch_itunes_artwork(&self, artist_name: &str) -> Option<String> {
        let trimmed = artist_name.trim();
        if trimmed.is_empty() {
            return None;
        }
        let url = self
            .build_itunes_url(
                "/search",
                &[
                    ("term", trimmed.to_string()),
                    ("entity", "album".to_string()),
                    ("limit", ITUNES_ARTWORK_FALLBACK_LIMIT.to_string()),
                ],
            )
            .ok()?;

        let json = match self.fetch_json(url, false).await {
            Ok(v) => v,
            Err(e) => {
                self.diagnostics
                    .log("catalog", &format!("iTunes artwork fallback failed: {e}"));
                return None;
            }
        };

        let results = json.get("results").and_then(Value::as_array)?;
        let norm_target = normalize_artist_name(trimmed);
        if norm_target.is_empty() {
            return None;
        }

        for item in results.iter().filter_map(Value::as_object) {
            let Some(art) = non_blank_str(item, "artworkUrl100") else {
                continue;
            };
            if let Some(cand_name) = non_blank_str(item, "artistName") {
                if normalize_artist_name(&cand_name) == norm_target {
                    return Some(upgrade_itunes_artwork(&art));
                }
            }
        }

        None
    }

    async fn fetch_itunes_artists_fallback(&self, query: &str, limit: usize) -> Vec<Artist> {
        let fetch_limit = limit.clamp(1, ITUNES_EMPTY_FALLBACK_LIMIT);
        let Ok(url) = self.build_itunes_url(
            "/search",
            &[
                ("term", query.to_string()),
                ("entity", "album".to_string()),
                ("limit", fetch_limit.to_string()),
            ],
        ) else {
            return Vec::new();
        };

        let json = match self.fetch_json(url, false).await {
            Ok(v) => v,
            Err(e) => {
                self.diagnostics
                    .log("catalog", &format!("iTunes artist fallback failed: {e}"));
                return Vec::new();
            }
        };

        let Some(results) = json.get("results").and_then(Value::as_array) else {
            return Vec::new();
        };

        let mut seen_names = HashSet::new();
        let mut artists = Vec::new();
        for item in results.iter().filter_map(Value::as_object) {
            let Some(artist_name) = non_blank_str(item, "artistName") else {
                continue;
            };
            let norm = normalize_artist_name(&artist_name);
            let dedupe_key = if norm.is_empty() {
                artist_name.to_lowercase()
            } else {
                norm
            };
            if !seen_names.insert(dedupe_key) {
                continue;
            }
            let collection_id = json_u64(item, "collectionId").unwrap_or(0);
            let slug = artist_name.to_lowercase().replace(' ', "_");
            let image_url = non_blank_str(item, "artworkUrl100")
                .map(|u| upgrade_itunes_artwork(&u))
                .unwrap_or_default();
            artists.push(Artist {
                id: format!("itunes_{collection_id}_{slug}"),
                name: artist_name,
                image_url,
                monthly_listeners: String::new(),
                fan_count: 0,
            });
            if artists.len() >= limit {
                break;
            }
        }
        artists
    }

    pub async fn search_tracks(&self, query: &str, limit: usize) -> StaveResult<Vec<Track>> {
        let trimmed = query.trim();
        if trimmed.is_empty() || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            "/search",
            &[("q", trimmed.to_string()), ("limit", limit.to_string())],
        )?;
        self.fetch_tracks_from_url(url, limit).await
    }

    pub async fn search_albums(&self, query: &str, limit: usize) -> StaveResult<Vec<Album>> {
        let trimmed = query.trim();
        if trimmed.is_empty() || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            "/search/album",
            &[("q", trimmed.to_string()), ("limit", limit.to_string())],
        )?;
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };

        let mut seen_ids = HashSet::new();
        let mut albums = Vec::new();
        for item in data.iter().filter_map(Value::as_object) {
            let Some(album) = parse_album_summary(item) else {
                continue;
            };
            if !seen_ids.insert(album.id.clone()) {
                continue;
            }
            albums.push(album);
            if albums.len() >= limit {
                break;
            }
        }
        Ok(albums)
    }

    pub async fn search_artists(&self, query: &str, limit: usize) -> StaveResult<Vec<Artist>> {
        let trimmed = query.trim();
        if trimmed.is_empty() || limit == 0 {
            return Ok(Vec::new());
        }

        let fetch_limit = limit.max(ARTIST_SEARCH_FETCH_LIMIT);
        let url = self.build_deezer_url(
            "/search/artist",
            &[
                ("q", trimmed.to_string()),
                ("limit", fetch_limit.to_string()),
            ],
        )?;
        let json = self.fetch_json(url, true).await?;

        let mut candidates = Vec::new();
        if let Some(data) = json.get("data").and_then(Value::as_array) {
            for item in data.iter().filter_map(Value::as_object) {
                if let Some(artist) = parse_deezer_artist(item) {
                    candidates.push(artist);
                }
            }
        }

        candidates.sort_by_key(|a| std::cmp::Reverse(a.fan_count));

        let mut seen_ids = HashSet::new();
        let mut seen_names = HashSet::new();
        let mut artists = Vec::new();
        for artist in candidates {
            let norm = normalize_artist_name(&artist.name);
            let dedupe_key = if norm.is_empty() {
                artist.name.trim().to_lowercase()
            } else {
                norm
            };
            if seen_ids.contains(&artist.id) || seen_names.contains(&dedupe_key) {
                continue;
            }
            seen_ids.insert(artist.id.clone());
            seen_names.insert(dedupe_key);
            artists.push(artist);
            if artists.len() >= limit {
                break;
            }
        }

        if artists.is_empty() {
            return Ok(self.fetch_itunes_artists_fallback(trimmed, limit).await);
        }

        let missing_artwork: Vec<(usize, String)> = artists
            .iter()
            .enumerate()
            .filter(|(_, a)| a.image_url.is_empty())
            .map(|(idx, a)| (idx, a.name.clone()))
            .collect();

        if !missing_artwork.is_empty() {
            let semaphore = Arc::new(Semaphore::new(ITUNES_ARTWORK_MAX_CONCURRENCY));
            let mut join_set = JoinSet::new();
            for (idx, name) in missing_artwork {
                let client = self.clone();
                let sem = Arc::clone(&semaphore);
                join_set.spawn(async move {
                    let Ok(_permit) = sem.acquire_owned().await else {
                        return (idx, None);
                    };
                    let art = client.fetch_itunes_artwork(&name).await;
                    (idx, art)
                });
            }
            while let Some(res) = join_set.join_next().await {
                if let Ok((idx, Some(itunes_art))) = res {
                    if let Some(artist) = artists.get_mut(idx) {
                        artist.image_url = itunes_art;
                    }
                }
            }
        }

        Ok(artists)
    }

    pub async fn search_artist_id(&self, name: &str) -> StaveResult<Option<u64>> {
        let cleaned = clean_artist_name(name);
        if cleaned.trim().is_empty() {
            return Ok(None);
        }

        let url = self.build_deezer_url(
            "/search/artist",
            &[
                ("q", cleaned.clone()),
                ("limit", ARTIST_SEARCH_FETCH_LIMIT.to_string()),
            ],
        )?;
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(None);
        };
        if data.is_empty() {
            return Ok(None);
        }

        let norm_query = normalize_artist_name(&cleaned);
        if norm_query.is_empty() {
            return Ok(None);
        }

        let mut best_exact: Option<(u64, u64)> = None;
        for item in data.iter().filter_map(Value::as_object) {
            let candidate_id = json_u64(item, "id").unwrap_or(0);
            if candidate_id == 0 {
                continue;
            }
            let candidate_name = non_blank_str(item, "name").unwrap_or_default();
            let candidate_fans = json_u64(item, "nb_fan").unwrap_or(0);
            if normalize_artist_name(&candidate_name) == norm_query
                && best_exact.is_none_or(|(_, max_fans)| candidate_fans > max_fans)
            {
                best_exact = Some((candidate_id, candidate_fans));
            }
        }
        if let Some((id, _)) = best_exact {
            return Ok(Some(id));
        }

        let query_len = norm_query.chars().count();
        if query_len <= SHORT_ARTIST_MAX_CHARS {
            return Ok(None);
        }

        let mut best_fuzzy: Option<(u64, f64, u64)> = None;
        for item in data.iter().filter_map(Value::as_object) {
            let candidate_id = json_u64(item, "id").unwrap_or(0);
            if candidate_id == 0 {
                continue;
            }
            let candidate_name = non_blank_str(item, "name").unwrap_or_default();
            let norm_candidate = normalize_artist_name(&candidate_name);
            let candidate_fans = json_u64(item, "nb_fan").unwrap_or(0);
            let dist = levenshtein(&norm_query, &norm_candidate) as f64;
            let denom = query_len.max(norm_candidate.chars().count()).max(1) as f64;
            let ratio = dist / denom;
            if ratio <= MAX_FUZZY_DISTANCE_RATIO {
                let is_better = match best_fuzzy {
                    None => true,
                    Some((_, best_ratio, best_fans)) => {
                        ratio < best_ratio || (ratio == best_ratio && candidate_fans > best_fans)
                    }
                };
                if is_better {
                    best_fuzzy = Some((candidate_id, ratio, candidate_fans));
                }
            }
        }

        Ok(best_fuzzy.map(|(id, _, _)| id))
    }

    pub async fn get_top_chart_tracks(
        &self,
        chart_id: u32,
        limit: usize,
    ) -> StaveResult<Vec<Track>> {
        if limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/chart/{chart_id}/tracks"),
            &[("limit", limit.to_string())],
        )?;
        let tracks = self.fetch_tracks_from_url(url, limit).await?;
        if tracks.is_empty() && chart_id != 0 {
            let fallback_url =
                self.build_deezer_url("/chart/0/tracks", &[("limit", limit.to_string())])?;
            return self.fetch_tracks_from_url(fallback_url, limit).await;
        }
        Ok(tracks)
    }

    pub async fn get_italian_top_chart(&self, limit: usize) -> StaveResult<Vec<Track>> {
        if limit == 0 {
            return Ok(Vec::new());
        }
        if let Ok(playlist) = self.get_playlist_details(ITALIAN_TOP_PLAYLIST_ID).await {
            if !playlist.tracks.is_empty() {
                return Ok(playlist.tracks.into_iter().take(limit).collect());
            }
        }
        self.get_top_chart_tracks(0, limit).await
    }

    pub async fn get_artist_details(&self, artist_id: u64) -> StaveResult<Artist> {
        if artist_id == 0 {
            return Err(StaveError::InvalidInput("invalid artist_id".to_string()));
        }
        let url = self.build_deezer_url(&format!("/artist/{artist_id}"), &[])?;
        let json = self.fetch_json(url, true).await?;
        let obj = json
            .as_object()
            .ok_or_else(|| StaveError::Network("invalid artist payload".to_string()))?;
        parse_deezer_artist(obj)
            .ok_or_else(|| StaveError::NotFound(format!("artist {artist_id} not found")))
    }

    pub async fn get_artist_top_tracks(
        &self,
        artist_id: u64,
        limit: usize,
    ) -> StaveResult<Vec<Track>> {
        if artist_id == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/artist/{artist_id}/top"),
            &[("limit", limit.to_string())],
        )?;
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };
        let mut seen_ids = HashSet::new();
        let mut tracks = Vec::new();
        for item in data.iter().filter_map(Value::as_object) {
            if let Some(track) = parse_track_from_item(item, true, None, None, None, None) {
                if seen_ids.insert(track.id.clone()) {
                    tracks.push(track);
                    if tracks.len() >= limit {
                        break;
                    }
                }
            }
        }
        Ok(tracks)
    }

    pub async fn get_artist_albums(&self, artist_id: u64, limit: usize) -> StaveResult<Vec<Album>> {
        if artist_id == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/artist/{artist_id}/albums"),
            &[("limit", limit.to_string())],
        )?;
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };

        let mut seen_ids = HashSet::new();
        let mut albums = Vec::new();
        for item in data.iter().filter_map(Value::as_object) {
            let album_id = json_u64(item, "id").unwrap_or(0);
            if album_id == 0 || !seen_ids.insert(album_id) {
                continue;
            }
            let record_type = non_blank_str(item, "record_type")
                .map(|s| s.to_lowercase())
                .unwrap_or_else(|| "album".to_string());
            if record_type == "compile" || record_type == "compilation" {
                continue;
            }

            let artist_obj = item.get("artist").and_then(Value::as_object);
            let album_artist_id = artist_obj.and_then(|a| json_u64(a, "id")).unwrap_or(0);
            if album_artist_id > 0 && album_artist_id != artist_id {
                continue;
            }

            let title = non_blank_str(item, "title").unwrap_or_else(|| "Album".to_string());
            let cover_url = extract_album_cover(item);
            let artist_name = artist_obj
                .and_then(|a| non_blank_str(a, "name"))
                .unwrap_or_default();
            let release_year = non_blank_str(item, "release_date")
                .map(|d| d.chars().take(4).collect())
                .unwrap_or_default();

            albums.push(Album {
                id: album_id.to_string(),
                title,
                artist: artist_name,
                cover_url,
                release_year,
                record_type,
                tracks: Vec::new(),
            });
            if albums.len() >= limit {
                break;
            }
        }
        Ok(albums)
    }

    pub async fn get_related_artists(
        &self,
        artist_id: u64,
        limit: usize,
    ) -> StaveResult<Vec<Artist>> {
        if artist_id == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/artist/{artist_id}/related"),
            &[("limit", limit.to_string())],
        )?;
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };
        let mut seen_ids = HashSet::new();
        let mut artists = Vec::new();
        for item in data.iter().filter_map(Value::as_object) {
            if let Some(artist) = parse_deezer_artist(item) {
                if seen_ids.insert(artist.id.clone()) {
                    artists.push(artist);
                    if artists.len() >= limit {
                        break;
                    }
                }
            }
        }
        Ok(artists)
    }

    pub async fn get_album_details(&self, album_id: &str) -> StaveResult<Album> {
        let numeric_id = extract_numeric_id(album_id)
            .ok_or_else(|| StaveError::InvalidInput("invalid album_id".to_string()))?;
        let url = self.build_deezer_url(&format!("/album/{numeric_id}"), &[])?;
        let json = self.fetch_json(url, true).await?;
        let obj = json
            .as_object()
            .ok_or_else(|| StaveError::Network("invalid album payload".to_string()))?;

        let title = non_blank_str(obj, "title").unwrap_or_else(|| "Album".to_string());
        let artist = obj
            .get("artist")
            .and_then(Value::as_object)
            .and_then(|a| non_blank_str(a, "name"))
            .unwrap_or_else(|| "Artista sconosciuto".to_string());
        let cover_url = extract_album_cover(obj);
        let release_year = non_blank_str(obj, "release_date")
            .map(|d| d.chars().take(4).collect())
            .unwrap_or_default();
        let record_type = non_blank_str(obj, "record_type")
            .map(|s| s.to_lowercase())
            .unwrap_or_else(|| "album".to_string());

        let data_array = obj
            .get("tracks")
            .and_then(Value::as_object)
            .and_then(|t| t.get("data"))
            .and_then(Value::as_array)
            .or_else(|| obj.get("data").and_then(Value::as_array));

        let mut tracks = Vec::new();
        if let Some(items) = data_array {
            for item in items.iter().filter_map(Value::as_object) {
                if let Some(track) = parse_track_from_item(
                    item,
                    false,
                    Some(&cover_url),
                    Some(&title),
                    Some(&numeric_id),
                    Some(&artist),
                ) {
                    tracks.push(track);
                }
            }
        }

        Ok(Album {
            id: album_id.to_string(),
            title,
            artist,
            cover_url,
            release_year,
            record_type,
            tracks,
        })
    }

    pub async fn get_playlist_details(&self, playlist_id: &str) -> StaveResult<Playlist> {
        let numeric_id = extract_numeric_id(playlist_id)
            .ok_or_else(|| StaveError::InvalidInput("invalid playlist_id".to_string()))?;
        let url = self.build_deezer_url(&format!("/playlist/{numeric_id}"), &[])?;
        let json = self.fetch_json(url, true).await?;
        let obj = json
            .as_object()
            .ok_or_else(|| StaveError::Network("invalid playlist payload".to_string()))?;

        let title = non_blank_str(obj, "title").unwrap_or_else(|| "Playlist".to_string());
        let description =
            non_blank_str(obj, "description").unwrap_or_else(|| "Curata da Stave".to_string());
        let cover_url = extract_playlist_cover(obj);

        let data_array = obj
            .get("tracks")
            .and_then(Value::as_object)
            .and_then(|t| t.get("data"))
            .and_then(Value::as_array)
            .or_else(|| obj.get("data").and_then(Value::as_array))
            .ok_or_else(|| StaveError::NotFound("playlist tracks missing".to_string()))?;

        let mut tracks = Vec::new();
        for item in data_array.iter().filter_map(Value::as_object) {
            if let Some(track) =
                parse_track_from_item(item, false, Some(&cover_url), None, None, None)
            {
                tracks.push(track);
            }
        }

        let track_count = tracks.len().min(i32::MAX as usize) as i32;
        Ok(Playlist {
            id: playlist_id.to_string(),
            title,
            description,
            cover_url,
            track_count,
            tracks,
            ..Playlist::default()
        })
    }

    pub async fn fetch_track_radio(&self, seed: &Track, limit: usize) -> StaveResult<Vec<Track>> {
        let safe_limit = limit.clamp(1, 50);
        let artist_query = seed.artist.trim();
        let title_query = seed.title.trim();

        if artist_query.is_empty() && title_query.is_empty() {
            let mut chart = self.get_italian_top_chart(safe_limit).await?;
            chart.truncate(safe_limit);
            return Ok(chart);
        }

        let seed_key = track_dedupe_key(seed);
        let mut seen_keys = HashSet::new();
        if !title_query.is_empty() {
            seen_keys.insert(seed_key.clone());
        }

        let mut had_track_fetch_success = false;
        let mut last_network_err: Option<StaveError> = None;

        let primary_artist_id = if !artist_query.is_empty() {
            match self.search_artist_id(artist_query).await {
                Ok(id) => id,
                Err(e) => {
                    self.diagnostics
                        .log("radio", &format!("primary artist lookup failed: {e}"));
                    if matches!(e, StaveError::Network(_)) {
                        last_network_err = Some(e);
                    }
                    None
                }
            }
        } else {
            None
        };

        let related_artist_ids = match primary_artist_id {
            Some(id) if id > 0 => match self
                .get_related_artists(id, MAX_RADIO_RELATED_ARTISTS)
                .await
            {
                Ok(artists) => artists
                    .into_iter()
                    .filter_map(|a| a.id.parse::<u64>().ok().filter(|&rid| rid > 0))
                    .collect::<Vec<_>>(),
                Err(e) => {
                    self.diagnostics
                        .log("radio", &format!("related artists lookup failed: {e}"));
                    if matches!(e, StaveError::Network(_)) {
                        last_network_err = Some(e);
                    }
                    Vec::new()
                }
            },
            _ => Vec::new(),
        };

        let mut candidate_artist_ids = Vec::new();
        if let Some(id) = primary_artist_id.filter(|&id| id > 0) {
            candidate_artist_ids.push(id);
        }
        for rid in related_artist_ids {
            if !candidate_artist_ids.contains(&rid) {
                candidate_artist_ids.push(rid);
                if candidate_artist_ids.len() >= MAX_RADIO_CANDIDATE_ARTISTS {
                    break;
                }
            }
        }

        let mut join_set = JoinSet::new();
        for (idx, artist_id) in candidate_artist_ids.into_iter().enumerate() {
            let client = self.clone();
            join_set.spawn(async move {
                let res = client
                    .get_artist_top_tracks(artist_id, RADIO_TOP_TRACKS_PER_ARTIST)
                    .await;
                if let Err(ref e) = res {
                    client.diagnostics.log(
                        "radio",
                        &format!("top tracks lookup failed for artist {artist_id}: {e}"),
                    );
                }
                (idx, res)
            });
        }

        let mut indexed_lists = Vec::new();
        while let Some(res) = join_set.join_next().await {
            if let Ok((idx, fetch_res)) = res {
                match fetch_res {
                    Ok(list) => {
                        had_track_fetch_success = true;
                        indexed_lists.push((idx, list));
                    }
                    Err(e) => {
                        if matches!(e, StaveError::Network(_)) {
                            last_network_err = Some(e);
                        }
                    }
                }
            }
        }
        indexed_lists.sort_by_key(|(idx, _)| *idx);

        let mut queues: Vec<VecDeque<Track>> = indexed_lists
            .into_iter()
            .map(|(_, list)| {
                list.into_iter()
                    .filter(|t| track_dedupe_key(t) != seed_key)
                    .collect()
            })
            .collect();

        let mut tracks = Vec::new();
        let mut progressed = true;
        while progressed && tracks.len() < safe_limit {
            progressed = false;
            for queue in &mut queues {
                while let Some(candidate) = queue.pop_front() {
                    let key = track_dedupe_key(&candidate);
                    if seen_keys.insert(key) {
                        tracks.push(candidate);
                        progressed = true;
                        if tracks.len() >= safe_limit {
                            return Ok(tracks);
                        }
                        break;
                    }
                }
            }
        }

        if tracks.len() < RADIO_ENRICH_THRESHOLD {
            let query = format!("{artist_query} {title_query}").trim().to_string();
            let search_results = match self.search_tracks(&query, RADIO_ENRICH_SEARCH_LIMIT).await {
                Ok(list) => {
                    had_track_fetch_success = true;
                    list
                }
                Err(e) => {
                    self.diagnostics
                        .log("radio", &format!("radio search enrichment failed: {e}"));
                    if matches!(e, StaveError::Network(_)) {
                        last_network_err = Some(e);
                    }
                    Vec::new()
                }
            };
            for candidate in search_results {
                let key = track_dedupe_key(&candidate);
                if seen_keys.insert(key) {
                    tracks.push(candidate);
                    if tracks.len() >= safe_limit {
                        return Ok(tracks);
                    }
                }
            }
        }

        if tracks.is_empty() && !had_track_fetch_success {
            if let Some(err) = last_network_err {
                return Err(err);
            }
        }

        tracks.truncate(safe_limit);
        Ok(tracks)
    }

    pub async fn get_radio_tracks(&self, radio_id: u64, limit: usize) -> StaveResult<Vec<Track>> {
        if radio_id == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/radio/{radio_id}/tracks"),
            &[("limit", limit.to_string())],
        )?;
        self.fetch_tracks_from_url(url, limit).await
    }

    pub async fn get_genre_radio_ids(&self, genre_id: u32) -> StaveResult<Vec<u64>> {
        if genre_id == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(&format!("/genre/{genre_id}/radios"), &[])?;
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };
        let mut seen = HashSet::new();
        let mut ids = Vec::new();
        for item in data.iter().filter_map(Value::as_object) {
            let id = json_u64(item, "id").unwrap_or(0);
            if id > 0 && seen.insert(id) {
                ids.push(id);
            }
        }
        Ok(ids)
    }

    async fn fetch_playlist_summaries_from_url(
        &self,
        url: Url,
        limit: usize,
    ) -> StaveResult<Vec<CatalogPlaylistSummary>> {
        if limit == 0 {
            return Ok(Vec::new());
        }
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };
        let mut seen_ids = HashSet::new();
        let mut playlists = Vec::new();
        for item in data.iter().filter_map(Value::as_object) {
            let Some(summary) = parse_playlist_summary(item) else {
                continue;
            };
            if seen_ids.insert(summary.id.clone()) {
                playlists.push(summary);
                if playlists.len() >= limit {
                    break;
                }
            }
        }
        Ok(playlists)
    }

    pub async fn get_genre_chart_playlists(
        &self,
        genre_id: u32,
        limit: usize,
    ) -> StaveResult<Vec<CatalogPlaylistSummary>> {
        if genre_id == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/chart/{genre_id}/playlists"),
            &[("limit", limit.to_string())],
        )?;
        self.fetch_playlist_summaries_from_url(url, limit).await
    }

    pub async fn get_user_playlists(
        &self,
        user_id: u64,
        limit: usize,
    ) -> StaveResult<Vec<CatalogPlaylistSummary>> {
        if user_id == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/user/{user_id}/playlists"),
            &[("limit", limit.to_string())],
        )?;
        self.fetch_playlist_summaries_from_url(url, limit).await
    }

    pub async fn get_playlist_summary(
        &self,
        playlist_id: &str,
    ) -> StaveResult<CatalogPlaylistSummary> {
        let numeric_id = extract_numeric_id(playlist_id)
            .ok_or_else(|| StaveError::InvalidInput("invalid playlist_id".to_string()))?;
        let url = self.build_deezer_url(&format!("/playlist/{numeric_id}"), &[])?;
        let json = self.fetch_json(url, true).await?;
        let obj = json
            .as_object()
            .ok_or_else(|| StaveError::Network("invalid playlist payload".to_string()))?;
        parse_playlist_summary(obj)
            .ok_or_else(|| StaveError::NotFound(format!("playlist {numeric_id} not found")))
    }

    async fn fetch_filtered_albums_from_url(
        &self,
        url: Url,
        limit: usize,
    ) -> StaveResult<Vec<Album>> {
        if limit == 0 {
            return Ok(Vec::new());
        }
        let json = self.fetch_json(url, true).await?;
        let Some(data) = json.get("data").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };
        let mut seen_ids = HashSet::new();
        let mut albums = Vec::new();
        for item in data.iter().filter_map(Value::as_object) {
            let Some(album) = parse_album_summary(item) else {
                continue;
            };
            if album.record_type == "compile" || album.record_type == "compilation" {
                continue;
            }
            if seen_ids.insert(album.id.clone()) {
                albums.push(album);
                if albums.len() >= limit {
                    break;
                }
            }
        }
        Ok(albums)
    }

    pub async fn get_editorial_selection_albums(
        &self,
        genre_id: u32,
        limit: usize,
    ) -> StaveResult<Vec<Album>> {
        if genre_id == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/editorial/{genre_id}/selection"),
            &[("limit", limit.to_string())],
        )?;
        self.fetch_filtered_albums_from_url(url, limit).await
    }

    pub async fn get_chart_albums(&self, genre_id: u32, limit: usize) -> StaveResult<Vec<Album>> {
        if genre_id == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let url = self.build_deezer_url(
            &format!("/chart/{genre_id}/albums"),
            &[("limit", limit.to_string())],
        )?;
        self.fetch_filtered_albums_from_url(url, limit).await
    }

    async fn fetch_italian_genre_overview(&self, spec: GenreSpec) -> StaveResult<GenreOverview> {
        const ITALIAN_BUNDLE_IDS: [&str; 4] = [
            "6911975164", // Ti Amo Italia (Deezer Moods Editor)
            "1931998962", // Cantautori Italiani (Digster Italy)
            "3428621262", // Rap Italiano (Filtr Italy)
            "579513551",  // Top Hits Italy (Filtr Italy)
        ];

        let mut errors = Vec::new();
        let mut last_err: Option<StaveError> = None;

        let mut join_set = JoinSet::new();
        for (idx, pid) in ITALIAN_BUNDLE_IDS.iter().enumerate() {
            let client = self.clone();
            let pid_str = (*pid).to_string();
            join_set.spawn(async move {
                let res = client.get_playlist_details(&pid_str).await;
                (idx, pid_str, res)
            });
        }

        let mut loaded_playlists: Vec<(usize, Playlist)> = Vec::new();
        while let Some(res) = join_set.join_next().await {
            if let Ok((idx, pid, fetch_res)) = res {
                match fetch_res {
                    Ok(pl) if !pl.tracks.is_empty() => loaded_playlists.push((idx, pl)),
                    Ok(_) => errors.push(format!("playlist {pid} empty")),
                    Err(e) => {
                        errors.push(format!("playlist {pid}: {e}"));
                        last_err = Some(e);
                    }
                }
            }
        }
        loaded_playlists.sort_by_key(|(idx, _)| *idx);

        let mut queues: Vec<VecDeque<Track>> = loaded_playlists
            .iter()
            .map(|(_, pl)| pl.tracks.iter().cloned().collect())
            .collect();

        let mut tracks = Vec::new();
        let mut seen_ids = HashSet::new();
        let mut seen_keys = HashSet::new();
        let mut progressed = true;
        while progressed && tracks.len() < GENRE_TRACKS_LIMIT {
            progressed = false;
            for queue in &mut queues {
                while let Some(candidate) = queue.pop_front() {
                    let key = track_dedupe_key(&candidate);
                    if seen_ids.contains(&candidate.id) || seen_keys.contains(&key) {
                        continue;
                    }
                    seen_ids.insert(candidate.id.clone());
                    seen_keys.insert(key);
                    tracks.push(candidate);
                    progressed = true;
                    if tracks.len() >= GENRE_TRACKS_LIMIT {
                        break;
                    }
                    break;
                }
                if tracks.len() >= GENRE_TRACKS_LIMIT {
                    break;
                }
            }
        }

        if tracks.is_empty() {
            if let Some(&radio_id) = spec.radios.first() {
                match self.get_radio_tracks(radio_id, GENRE_TRACKS_LIMIT).await {
                    Ok(radio_tracks) if !radio_tracks.is_empty() => {
                        append_unique_tracks(
                            &mut tracks,
                            &mut seen_ids,
                            &mut seen_keys,
                            radio_tracks,
                            GENRE_TRACKS_LIMIT,
                        );
                    }
                    Ok(_) => errors.push(format!("radio {radio_id} empty")),
                    Err(e) => {
                        errors.push(format!("radio {radio_id}: {e}"));
                        last_err = Some(e);
                    }
                }
            }
        }

        if tracks.is_empty() {
            match self.get_italian_top_chart(GENRE_TRACKS_LIMIT).await {
                Ok(chart_tracks) if !chart_tracks.is_empty() => {
                    append_unique_tracks(
                        &mut tracks,
                        &mut seen_ids,
                        &mut seen_keys,
                        chart_tracks,
                        GENRE_TRACKS_LIMIT,
                    );
                }
                Ok(_) => errors.push("top italy chart empty".to_string()),
                Err(e) => {
                    errors.push(format!("top italy chart: {e}"));
                    last_err = Some(e);
                }
            }
        }

        let mut playlists = Vec::new();
        let mut seen_pl_ids = HashSet::new();
        for (_, pl) in &loaded_playlists {
            if seen_pl_ids.insert(pl.id.clone()) {
                playlists.push(CatalogPlaylistSummary {
                    id: pl.id.clone(),
                    title: pl.title.clone(),
                    description: pl.description.clone(),
                    cover_url: pl.cover_url.clone(),
                    creator: String::new(),
                    track_count: pl.track_count,
                });
            }
        }

        if playlists.len() < GENRE_PLAYLISTS_LIMIT && !seen_pl_ids.contains(ITALIAN_TOP_PLAYLIST_ID)
        {
            if let Ok(top_it) = self.get_playlist_summary(ITALIAN_TOP_PLAYLIST_ID).await {
                if seen_pl_ids.insert(top_it.id.clone()) {
                    playlists.push(top_it);
                }
            }
        }
        playlists.truncate(GENRE_PLAYLISTS_LIMIT);

        let mut albums = Vec::new();
        let mut seen_album_ids = HashSet::new();
        for track in &tracks {
            if albums.len() >= GENRE_ALBUMS_LIMIT {
                break;
            }
            let Some(album_id) = track.album_id.as_deref().map(str::trim) else {
                continue;
            };
            if album_id.is_empty() || track.cover_url.trim().is_empty() {
                continue;
            }
            if !seen_album_ids.insert(album_id.to_string()) {
                continue;
            }
            albums.push(Album {
                id: album_id.to_string(),
                title: track.album.clone(),
                artist: track.artist.clone(),
                cover_url: track.cover_url.clone(),
                release_year: String::new(),
                record_type: "album".to_string(),
                tracks: Vec::new(),
            });
        }

        if tracks.is_empty() && playlists.is_empty() && albums.is_empty() {
            return Err(last_err.unwrap_or_else(|| {
                StaveError::NotFound("no Italian genre content available".to_string())
            }));
        }

        Ok(GenreOverview {
            genre_id: GenreId::Italian.as_slug().to_string(),
            tracks,
            playlists,
            albums,
            fetched_at_ms: now_epoch_ms(),
            from_cache: false,
            is_stale_offline: false,
            partial_error: join_partial_errors(errors),
        })
    }

    async fn fetch_genre_tracks(
        &self,
        genre_id: u32,
        spec: &GenreSpec,
    ) -> (Vec<Track>, Vec<String>, Option<StaveError>) {
        let mut tracks = Vec::new();
        let mut seen_ids = HashSet::new();
        let mut seen_keys = HashSet::new();
        let mut errors = Vec::new();
        let mut last_err: Option<StaveError> = None;

        for &radio_id in spec.radios {
            if tracks.len() >= GENRE_RADIO_TOP_UP_THRESHOLD {
                break;
            }
            match self.get_radio_tracks(radio_id, GENRE_TRACKS_LIMIT).await {
                Ok(batch) if !batch.is_empty() => {
                    append_unique_tracks(
                        &mut tracks,
                        &mut seen_ids,
                        &mut seen_keys,
                        batch,
                        GENRE_TRACKS_LIMIT,
                    );
                }
                Ok(_) => errors.push(format!("radio {radio_id} empty")),
                Err(e) => {
                    errors.push(format!("radio {radio_id}: {e}"));
                    last_err = Some(e);
                }
            }
        }

        if tracks.is_empty() {
            match self.get_genre_radio_ids(genre_id).await {
                Ok(discovered_ids) => {
                    let tried: HashSet<u64> = spec.radios.iter().copied().collect();
                    let mut attempts = 0usize;
                    for radio_id in discovered_ids {
                        if tried.contains(&radio_id) {
                            continue;
                        }
                        if attempts >= 2 || tracks.len() >= GENRE_RADIO_TOP_UP_THRESHOLD {
                            break;
                        }
                        attempts += 1;
                        match self.get_radio_tracks(radio_id, GENRE_TRACKS_LIMIT).await {
                            Ok(batch) if !batch.is_empty() => {
                                append_unique_tracks(
                                    &mut tracks,
                                    &mut seen_ids,
                                    &mut seen_keys,
                                    batch,
                                    GENRE_TRACKS_LIMIT,
                                );
                            }
                            Ok(_) => {}
                            Err(e) => {
                                errors.push(format!("fallback radio {radio_id}: {e}"));
                                last_err = Some(e);
                            }
                        }
                    }
                }
                Err(e) => {
                    errors.push(format!("genre {genre_id} radios: {e}"));
                    last_err = Some(e);
                }
            }
        }

        if tracks.is_empty() {
            for &pid in spec.editorial_playlists {
                match self.get_playlist_details(pid).await {
                    Ok(pl) if !pl.tracks.is_empty() => {
                        append_unique_tracks(
                            &mut tracks,
                            &mut seen_ids,
                            &mut seen_keys,
                            pl.tracks,
                            GENRE_TRACKS_LIMIT,
                        );
                        break;
                    }
                    Ok(_) => {}
                    Err(e) => {
                        errors.push(format!("fallback playlist {pid}: {e}"));
                        last_err = Some(e);
                    }
                }
            }
        }

        if !tracks.is_empty() {
            errors.clear();
        }
        (tracks, errors, last_err)
    }

    async fn fetch_genre_playlists(
        &self,
        genre_id: u32,
        spec: &GenreSpec,
    ) -> (Vec<CatalogPlaylistSummary>, Vec<String>, Option<StaveError>) {
        let mut errors = Vec::new();
        let mut last_err: Option<StaveError> = None;
        let seed_set: HashSet<&str> = spec.editorial_playlists.iter().copied().collect();

        let mut chart_ids = vec![genre_id];
        for &cid in spec.extra_charts {
            if !chart_ids.contains(&cid) {
                chart_ids.push(cid);
            }
        }

        let mut candidates = Vec::new();
        let mut seen_ids = HashSet::new();

        for cid in chart_ids {
            match self.get_genre_chart_playlists(cid, 16).await {
                Ok(list) => {
                    for pl in list {
                        if seen_ids.insert(pl.id.clone()) {
                            candidates.push(pl);
                        }
                    }
                }
                Err(e) => {
                    errors.push(format!("chart/{cid}/playlists: {e}"));
                    last_err = Some(e);
                }
            }
        }

        for &editor_id in spec.editors {
            match self.get_user_playlists(editor_id, 12).await {
                Ok(list) => {
                    for pl in list {
                        if seen_ids.insert(pl.id.clone()) {
                            candidates.push(pl);
                        }
                    }
                }
                Err(e) => {
                    errors.push(format!("user/{editor_id}/playlists: {e}"));
                    last_err = Some(e);
                }
            }
        }

        let editorial: Vec<CatalogPlaylistSummary> = candidates
            .into_iter()
            .filter(|pl| {
                let is_seed = seed_set.contains(pl.id.as_str());
                let is_deezer = pl.creator.to_lowercase().contains("deezer");
                (is_seed || is_deezer) && (is_seed || pl.track_count >= GENRE_PLAYLISTS_MIN_TRACKS)
            })
            .collect();

        let mut non_seasonal = Vec::new();
        let mut seasonal = Vec::new();
        for pl in editorial {
            if is_seasonal_playlist_title(&pl.title) {
                seasonal.push(pl);
            } else {
                non_seasonal.push(pl);
            }
        }

        let mut selected: Vec<CatalogPlaylistSummary> = Vec::new();
        let mut selected_ids = HashSet::new();

        // Seeded editorial playlists first in declared order when already present.
        for &seed_id in spec.editorial_playlists {
            if let Some(pl) = non_seasonal.iter().find(|p| p.id == seed_id) {
                if selected_ids.insert(pl.id.clone()) {
                    selected.push(pl.clone());
                }
            }
        }

        // If fewer than 4 non-seasonal playlists remain, fetch up to 3 missing seed summaries.
        if selected.len() + non_seasonal.iter().filter(|p| !selected_ids.contains(&p.id)).count()
            < GENRE_PLAYLISTS_MIN_NON_SEASONAL
        {
            let mut seed_fetches = 0usize;
            for &seed_id in spec.editorial_playlists {
                if selected_ids.contains(seed_id) || seed_fetches >= 3 {
                    continue;
                }
                seed_fetches += 1;
                match self.get_playlist_summary(seed_id).await {
                    Ok(summary) => {
                        if selected_ids.insert(summary.id.clone()) {
                            selected.push(summary);
                        }
                    }
                    Err(e) => {
                        errors.push(format!("seed playlist {seed_id}: {e}"));
                        last_err = Some(e);
                    }
                }
            }
        }

        for pl in non_seasonal {
            if selected.len() >= GENRE_PLAYLISTS_LIMIT {
                break;
            }
            if selected_ids.insert(pl.id.clone()) {
                selected.push(pl);
            }
        }

        if selected.len() < GENRE_PLAYLISTS_MIN_NON_SEASONAL {
            for pl in seasonal {
                if selected.len() >= GENRE_PLAYLISTS_MIN_NON_SEASONAL {
                    break;
                }
                if selected_ids.insert(pl.id.clone()) {
                    selected.push(pl);
                }
            }
        }

        selected.truncate(GENRE_PLAYLISTS_LIMIT);
        if !selected.is_empty() {
            errors.clear();
        }
        (selected, errors, last_err)
    }

    async fn fetch_genre_albums(
        &self,
        genre_id: u32,
    ) -> (Vec<Album>, Vec<String>, Option<StaveError>) {
        let (sel_res, chart_res) = tokio::join!(
            self.get_editorial_selection_albums(genre_id, 12),
            self.get_chart_albums(genre_id, 12),
        );

        let mut errors = Vec::new();
        let mut last_err: Option<StaveError> = None;
        let mut with_cover = Vec::new();
        let mut without_cover = Vec::new();
        let mut seen_ids = HashSet::new();

        for (label, res) in [("editorial selection", sel_res), ("chart albums", chart_res)] {
            match res {
                Ok(list) => {
                    for album in list {
                        if !seen_ids.insert(album.id.clone()) {
                            continue;
                        }
                        if album.cover_url.trim().is_empty() {
                            without_cover.push(album);
                        } else {
                            with_cover.push(album);
                        }
                    }
                }
                Err(e) => {
                    errors.push(format!("{label}: {e}"));
                    last_err = Some(e);
                }
            }
        }

        with_cover.extend(without_cover);
        with_cover.truncate(GENRE_ALBUMS_LIMIT);
        (with_cover, errors, last_err)
    }

    pub async fn get_genre_overview(&self, genre: GenreId) -> StaveResult<GenreOverview> {
        let spec = genre_spec(genre);
        let Some(genre_id) = spec.genre_id else {
            return self.fetch_italian_genre_overview(spec).await;
        };

        let (
            (tracks, track_errs, track_last_err),
            (playlists, playlist_errs, playlist_last_err),
            (albums, album_errs, album_last_err),
        ) = tokio::join!(
            self.fetch_genre_tracks(genre_id, &spec),
            self.fetch_genre_playlists(genre_id, &spec),
            self.fetch_genre_albums(genre_id),
        );

        let mut errors = Vec::new();
        errors.extend(track_errs);
        errors.extend(playlist_errs);
        errors.extend(album_errs);

        if tracks.is_empty() && playlists.is_empty() && albums.is_empty() {
            return Err(track_last_err
                .or(playlist_last_err)
                .or(album_last_err)
                .unwrap_or_else(|| {
                    StaveError::NotFound(format!("no content found for genre {}", genre.as_slug()))
                }));
        }

        Ok(GenreOverview {
            genre_id: genre.as_slug().to_string(),
            tracks,
            playlists,
            albums,
            fetched_at_ms: now_epoch_ms(),
            from_cache: false,
            is_stale_offline: false,
            partial_error: join_partial_errors(errors),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{MockResponse, TestHttpServer};
    use serde_json::json;

    fn test_client(deezer_base_url: String, itunes_base_url: String) -> CatalogClient {
        let diag = Arc::new(DiagnosticsBuffer::new(32));
        CatalogClient::new(
            CatalogConfig {
                deezer_base_url,
                itunes_base_url,
                allow_insecure_endpoints_for_tests: true,
                ..CatalogConfig::default()
            },
            diag,
        )
        .expect("build test catalog client")
    }

    #[tokio::test]
    async fn test_search_artists_sorts_by_nb_fan_desc_and_dedupes() {
        let server = TestHttpServer::start(|req| {
            if req.target.starts_with("/search/artist") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            {
                                "id": 10,
                                "name": "Sfera Ebbasta",
                                "nb_fan": 12,
                                "picture_xl": "https://cdn.example/low.jpg"
                            },
                            {
                                "id": 20,
                                "name": "sfera  ebbasta!",
                                "nb_fan": 2500000,
                                "picture_xl": "https://cdn.example/main.jpg"
                            },
                            {
                                "id": 30,
                                "name": "Geolier",
                                "nb_fan": 900000,
                                "picture_xl": "https://cdn.example/geolier.jpg"
                            }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());
        let artists = client
            .search_artists("Sfera", 10)
            .await
            .expect("search_artists ok");

        assert_eq!(
            artists.len(),
            2,
            "expected duplicate normalized name removed"
        );
        assert_eq!(artists[0].id, "20");
        assert_eq!(artists[0].fan_count, 2_500_000);
        assert_eq!(artists[0].image_url, "https://cdn.example/main.jpg");
        assert_eq!(artists[1].id, "30");
        assert_eq!(artists[1].fan_count, 900_000);
    }

    #[tokio::test]
    async fn test_short_artist_no_fuzzy_collision_and_placeholder_triggers_itunes_fallback() {
        let deezer = TestHttpServer::start(|req| {
            if req.target.starts_with("/search/artist") && req.target.contains("Shiva") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            {
                                "id": 99,
                                "name": "Shivaa",
                                "nb_fan": 500000,
                                "picture_xl": "https://cdn.example/shivaa.jpg"
                            }
                        ]
                    })
                    .to_string(),
                )
            } else if req.target.starts_with("/search/artist") && req.target.contains("Kid") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            {
                                "id": 101,
                                "name": "Kid Yugi",
                                "nb_fan": 50,
                                "picture_xl": "https://e-cdns-images.dzcdn.net/images/artist/D41D8CD98F00B204E9800998ECF8427E/1000x1000-000000-80-0-0.jpg"
                            },
                            {
                                "id": 202,
                                "name": "kid yugi",
                                "nb_fan": 350000,
                                "picture_xl": "https://e-cdns-images.dzcdn.net/images/artist//1000x1000-000000-80-0-0.jpg"
                            }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let itunes = TestHttpServer::start(|req| {
            if req.target.starts_with("/search")
                && req.target.contains("entity=album")
                && req.target.contains("term=")
            {
                MockResponse::json(
                    200,
                    json!({
                        "results": [
                            {
                                "collectionId": 777,
                                "artistName": "Kid Yugi",
                                "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/Music/100x100bb.jpg"
                            }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        assert!(!is_valid_deezer_picture(None));
        assert!(!is_valid_deezer_picture(Some("   ")));
        assert!(!is_valid_deezer_picture(Some(
            "https://e-cdns-images.dzcdn.net/images/artist/D41D8CD98F00B204E9800998ECF8427E/1000x1000.jpg"
        )));
        assert!(!is_valid_deezer_picture(Some(
            "https://e-cdns-images.dzcdn.net/images/artist//1000x1000.jpg"
        )));
        assert!(is_valid_deezer_picture(Some(
            "https://e-cdns-images.dzcdn.net/images/artist/abcdef/1000x1000.jpg"
        )));
        assert_eq!(clean_artist_name("Kid Yugi feat. Tedua"), "Kid Yugi");
        assert_eq!(normalize_artist_name("  Guè  Pequeno! "), "gue pequeno");

        let client = test_client(deezer.base_url(), itunes.base_url());

        let shiva_id = client
            .search_artist_id("Shiva")
            .await
            .expect("search_artist_id Shiva ok");
        assert_eq!(
            shiva_id, None,
            "<= 5 char query must not fuzzy-match Shivaa"
        );

        let kid_id = client
            .search_artist_id("Kid Yugi feat. Tedua")
            .await
            .expect("search_artist_id Kid Yugi ok");
        assert_eq!(kid_id, Some(202));

        let artists = client
            .search_artists("Kid Yugi", 5)
            .await
            .expect("search_artists Kid Yugi ok");
        assert_eq!(artists.len(), 1);
        assert_eq!(artists[0].id, "202");
        assert_eq!(
            artists[0].image_url,
            "https://is1-ssl.mzstatic.com/image/thumb/Music/600x600bb.jpg"
        );
        assert!(
            itunes
                .requests()
                .iter()
                .any(|r| r.target.starts_with("/search") && r.target.contains("entity=album")),
            "expected iTunes album search fallback request"
        );
    }

    #[tokio::test]
    async fn test_charts_album_artist_albums_filtering() {
        let server = TestHttpServer::start(|req| match req.target.as_str() {
            t if t.starts_with("/playlist/1116187241") => MockResponse::json(
                200,
                json!({
                    "id": 1116187241u64,
                    "title": "Top Italy",
                    "tracks": { "data": [] }
                })
                .to_string(),
            ),
            t if t.starts_with("/chart/0/tracks") => MockResponse::json(
                200,
                json!({
                    "data": [
                        {
                            "id": 5001,
                            "title": "Global Hit",
                            "duration": 185,
                            "preview": "https://cdn.example/5001.mp3",
                            "artist": { "id": 1, "name": "Artist One" },
                            "album": { "id": 10, "title": "Alb One", "cover_xl": "https://cdn.example/a1.jpg" }
                        }
                    ]
                })
                .to_string(),
            ),
            t if t.starts_with("/artist/42/albums") => MockResponse::json(
                200,
                json!({
                    "data": [
                        {
                            "id": 100,
                            "title": "Own Album",
                            "record_type": "album",
                            "release_date": "2024-05-10",
                            "cover_xl": "https://cdn.example/own.jpg",
                            "artist": { "id": 42, "name": "Main Artist" }
                        },
                        {
                            "id": 101,
                            "title": "Hit Mania",
                            "record_type": "compile",
                            "release_date": "2024-01-01",
                            "artist": { "id": 42, "name": "Main Artist" }
                        },
                        {
                            "id": 102,
                            "title": "Summer Mix",
                            "record_type": "compilation",
                            "release_date": "2023-06-01",
                            "artist": { "id": 42, "name": "Main Artist" }
                        },
                        {
                            "id": 103,
                            "title": "Guest Album",
                            "record_type": "album",
                            "release_date": "2024-02-01",
                            "artist": { "id": 999, "name": "Other Artist" }
                        }
                    ]
                })
                .to_string(),
            ),
            t if t.starts_with("/album/100") => MockResponse::json(
                200,
                json!({
                    "id": 100,
                    "title": "Own Album",
                    "record_type": "album",
                    "release_date": "2024-05-10",
                    "cover_xl": "https://cdn.example/own_xl.jpg",
                    "artist": { "id": 42, "name": "Main Artist" },
                    "tracks": {
                        "data": [
                            {
                                "id": 7001,
                                "title": "Intro",
                                "duration": 120,
                                "preview": "https://cdn.example/7001.mp3",
                                "artist": { "id": 42, "name": "Main Artist" }
                            },
                            {
                                "id": 7002,
                                "title": "Outro",
                                "duration": 200,
                                "preview": ""
                            }
                        ]
                    }
                })
                .to_string(),
            ),
            _ => MockResponse::json(404, "{}"),
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());

        let chart = client
            .get_italian_top_chart(10)
            .await
            .expect("get_italian_top_chart ok");
        assert_eq!(chart.len(), 1);
        assert_eq!(chart[0].id, "dz_5001");
        assert!(server
            .requests()
            .iter()
            .any(|r| r.target.starts_with("/playlist/1116187241")));
        assert!(server
            .requests()
            .iter()
            .any(|r| r.target.starts_with("/chart/0/tracks")));

        let albums = client
            .get_artist_albums(42, 20)
            .await
            .expect("get_artist_albums ok");
        assert_eq!(albums.len(), 1);
        assert_eq!(albums[0].id, "100");
        assert_eq!(albums[0].release_year, "2024");

        let album = client
            .get_album_details("100")
            .await
            .expect("get_album_details ok");
        assert_eq!(album.id, "100");
        assert_eq!(album.tracks.len(), 2);
        assert_eq!(album.tracks[0].id, "dz_7001");
        assert_eq!(album.tracks[0].cover_url, "https://cdn.example/own_xl.jpg");
        assert_eq!(album.tracks[1].id, "dz_7002");
        assert_eq!(album.tracks[1].artist, "Main Artist");
        assert_eq!(album.tracks[1].cover_url, "https://cdn.example/own_xl.jpg");
        assert_eq!(album.tracks[1].stream_url, None);
    }

    #[tokio::test]
    async fn test_fetch_track_radio_round_robin_and_seed_exclusion() {
        let server = TestHttpServer::start(|req| {
            let target = req.target.as_str();
            if target.starts_with("/search/artist") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 1, "name": "Artist A", "nb_fan": 1000 }
                        ]
                    })
                    .to_string(),
                )
            } else if target.starts_with("/artist/1/related") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 2, "name": "Artist B", "nb_fan": 900 },
                            { "id": 3, "name": "Artist C", "nb_fan": 800 }
                        ]
                    })
                    .to_string(),
                )
            } else if target.starts_with("/artist/1/top") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 10, "title": "Seed Song", "artist": { "id": 1, "name": "Artist A" }, "preview": "https://cdn/10.mp3" },
                            { "id": 11, "title": "A1", "artist": { "id": 1, "name": "Artist A" }, "preview": "https://cdn/11.mp3" },
                            { "id": 12, "title": "A2", "artist": { "id": 1, "name": "Artist A" }, "preview": "https://cdn/12.mp3" }
                        ]
                    })
                    .to_string(),
                )
            } else if target.starts_with("/artist/2/top") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 21, "title": "B1", "artist": { "id": 2, "name": "Artist B" }, "preview": "https://cdn/21.mp3" },
                            { "id": 22, "title": "A1", "artist": { "id": 1, "name": "Artist A" }, "preview": "https://cdn/22.mp3" },
                            { "id": 23, "title": "B2", "artist": { "id": 2, "name": "Artist B" }, "preview": "https://cdn/23.mp3" }
                        ]
                    })
                    .to_string(),
                )
            } else if target.starts_with("/artist/3/top") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 31, "title": "C1", "artist": { "id": 3, "name": "Artist C" }, "preview": "https://cdn/31.mp3" },
                            { "id": 32, "title": "C2", "artist": { "id": 3, "name": "Artist C" }, "preview": "https://cdn/32.mp3" }
                        ]
                    })
                    .to_string(),
                )
            } else if target.starts_with("/search?") {
                let mut enriched = Vec::new();
                for i in 1..=12 {
                    enriched.push(json!({
                        "id": 900 + i,
                        "title": format!("Extra {i}"),
                        "duration": 180,
                        "preview": format!("https://cdn/90{i}.mp3"),
                        "artist": { "id": 90, "name": "Artist X" },
                        "album": { "id": 99, "title": "Extra Album" }
                    }));
                }
                MockResponse::json(200, json!({ "data": enriched }).to_string())
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());
        let seed = Track {
            id: "dz_10".to_string(),
            title: "Seed Song".to_string(),
            artist: "Artist A".to_string(),
            ..Track::default()
        };

        let radio = client
            .fetch_track_radio(&seed, 25)
            .await
            .expect("fetch_track_radio ok");

        let titles: Vec<&str> = radio.iter().map(|t| t.title.as_str()).collect();
        assert!(!titles.contains(&"Seed Song"), "seed song must be excluded");
        assert_eq!(
            &titles[..6],
            &["A1", "B1", "C1", "A2", "B2", "C2"],
            "expected deterministic round-robin with duplicate A1 removed"
        );
        assert_eq!(
            radio.len(),
            18,
            "expected search enrichment to fill beyond 6 tracks"
        );
        assert!(server
            .requests()
            .iter()
            .any(|r| r.target.starts_with("/search?")));
    }

    #[tokio::test]
    async fn test_clean_artist_fuzzy_match_ssrf_and_blank_radio_fallback() {
        assert_eq!(clean_artist_name("Kid Yugi, Sfera Ebbasta"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi (Prod. Junior K)"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi [feat. Shiva]"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi x Tedua"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi & Tedua"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi - Single"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi - EP"), "Kid Yugi");
        assert_eq!(clean_artist_name("Sfera Ebbasta (Deluxe)"), "Sfera Ebbasta");

        let diag = Arc::new(DiagnosticsBuffer::new(16));
        assert!(CatalogClient::new(
            CatalogConfig {
                deezer_base_url: "http://127.0.0.1:9999".to_string(),
                allow_insecure_endpoints_for_tests: false,
                ..CatalogConfig::default()
            },
            Arc::clone(&diag),
        )
        .is_err());

        let server = TestHttpServer::start(|req| {
            let target = req.target.as_str();
            if target.starts_with("/search/artist") && target.contains("Radiohead") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 300, "name": "Radiohed", "nb_fan": 500 },
                            { "id": 301, "name": "Radiohed", "nb_fan": 5000 }
                        ]
                    })
                    .to_string(),
                )
            } else if target.starts_with("/search/artist") && target.contains("Completely") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 400, "name": "Other Name", "nb_fan": 5000 }
                        ]
                    })
                    .to_string(),
                )
            } else if target.starts_with("/playlist/1116187241") {
                MockResponse::json(
                    200,
                    json!({
                        "id": 1116187241u64,
                        "title": "Top Italy",
                        "tracks": {
                            "data": [
                                {
                                    "id": 801,
                                    "title": "Chart 1",
                                    "duration": 180,
                                    "preview": "https://cdn/801.mp3",
                                    "artist": { "id": 1, "name": "Art" }
                                },
                                {
                                    "id": 802,
                                    "title": "Chart 2",
                                    "duration": 190,
                                    "preview": "https://cdn/802.mp3",
                                    "artist": { "id": 2, "name": "Art2" }
                                }
                            ]
                        }
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());
        assert_eq!(
            client
                .search_artist_id("Radiohead")
                .await
                .expect("fuzzy match ok"),
            Some(301),
            "expected <= 0.12 Levenshtein match tie-broken by nb_fan"
        );
        assert_eq!(
            client
                .search_artist_id("Completely")
                .await
                .expect("non-match ok"),
            None
        );

        let blank_seed = Track::default();
        let fallback = client
            .fetch_track_radio(&blank_seed, 1)
            .await
            .expect("blank seed fallback ok");
        assert_eq!(fallback.len(), 1);
        assert_eq!(fallback[0].id, "dz_801");
    }

    #[tokio::test]
    async fn test_fetch_track_radio_propagates_network_error_on_outage_and_keeps_partial_results() {
        let seed = Track {
            id: "dz_10".to_string(),
            title: "Seed Song".to_string(),
            artist: "Artist A".to_string(),
            ..Track::default()
        };

        // Case A: Total 503 outage -> Err(Network)
        {
            let server = TestHttpServer::start(|_| MockResponse::text(503, "down")).await;
            let client = test_client(server.base_url(), server.base_url());
            let err = client
                .fetch_track_radio(&seed, 10)
                .await
                .expect_err("total outage must return Network error");
            assert!(
                matches!(err, StaveError::Network(_)),
                "expected Network on total radio outage, got {err:?}"
            );
        }

        // Case B: /search/artist 503, /search? returns 2 tracks -> Ok(tracks)
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/search?") {
                    MockResponse::json(
                        200,
                        json!({
                            "data": [
                                { "id": 101, "title": "Track 1", "artist": { "id": 1, "name": "Other" }, "preview": "https://cdn/101.mp3" },
                                { "id": 102, "title": "Track 2", "artist": { "id": 2, "name": "Other 2" }, "preview": "https://cdn/102.mp3" }
                            ]
                        })
                        .to_string(),
                    )
                } else {
                    MockResponse::text(503, "down")
                }
            })
            .await;
            let client = test_client(server.base_url(), server.base_url());
            let tracks = client
                .fetch_track_radio(&seed, 10)
                .await
                .expect("partial fallback should succeed");
            assert_eq!(tracks.len(), 2);
        }

        // Case C: Clean empty 200 responses -> Ok(vec![])
        {
            let server = TestHttpServer::start(|_| {
                MockResponse::json(200, json!({ "data": [] }).to_string())
            })
            .await;
            let client = test_client(server.base_url(), server.base_url());
            let tracks = client
                .fetch_track_radio(&seed, 10)
                .await
                .expect("clean empty radio should return Ok(vec![])");
            assert!(tracks.is_empty());
        }
    }

    #[tokio::test]
    async fn test_catalog_normalize_and_search_artist_id_supports_non_latin_scripts() {
        assert_eq!(normalize_artist_name("방탄소년단"), "방탄소년단");
        assert_eq!(normalize_artist_name("Кино"), "кино");
        assert_eq!(normalize_artist_name("Guè Pequeno!"), "gue pequeno");
        assert_ne!(normalize_artist_name("が"), normalize_artist_name("か"));

        let server = TestHttpServer::start(|req| {
            if req.target.starts_with("/search/artist") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 555, "name": "방탄소년단", "nb_fan": 100000 }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());
        let id = client
            .search_artist_id("방탄소년단")
            .await
            .expect("search_artist_id ok");
        assert_eq!(id, Some(555));
    }

    #[tokio::test]
    async fn test_itunes_artwork_returns_none_when_no_artist_matches() {
        let deezer = TestHttpServer::start(|req| {
            if req.target.starts_with("/search/artist") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            {
                                "id": 777,
                                "name": "Unique Artist",
                                "nb_fan": 5000,
                                "picture_xl": "https://e-cdns-images.dzcdn.net/images/artist/d41d8cd98f00b204e9800998ecf8427e/1000x1000.jpg"
                            }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let itunes = TestHttpServer::start(|_| {
            MockResponse::json(
                200,
                json!({
                    "results": [
                        {
                            "collectionId": 1,
                            "artistName": "Completely Different Artist",
                            "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/Other/100x100bb.jpg"
                        }
                    ]
                })
                .to_string(),
            )
        })
        .await;

        let client = test_client(deezer.base_url(), itunes.base_url());
        let artists = client
            .search_artists("Unique Artist", 5)
            .await
            .expect("search_artists ok");
        assert_eq!(artists.len(), 1);
        assert_eq!(
            artists[0].image_url, "",
            "must not fall back to unrelated artist artwork"
        );
    }

    #[tokio::test]
    async fn test_album_and_playlist_details_reject_non_deezer_and_zero_ids_without_http() {
        let server = TestHttpServer::start(|req| match req.target.as_str() {
            "/album/100" => MockResponse::json(
                200,
                json!({
                    "id": 100,
                    "title": "Valid Album",
                    "artist": { "id": 1, "name": "Art" },
                    "tracks": { "data": [] }
                })
                .to_string(),
            ),
            "/playlist/100" => MockResponse::json(
                200,
                json!({
                    "id": 100,
                    "title": "Valid Playlist",
                    "tracks": { "data": [] }
                })
                .to_string(),
            ),
            _ => MockResponse::json(404, "{}"),
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());
        for bad in [
            "local_a1b2c3d4e5f60708",
            "itunes_777_artist_2",
            "abc12def34",
            "0",
            "000",
            "dz_0",
            "",
            "   ",
            "-5",
        ] {
            assert!(
                matches!(
                    client.get_album_details(bad).await,
                    Err(StaveError::InvalidInput(_))
                ),
                "expected InvalidInput for album id {bad:?}"
            );
            assert!(
                matches!(
                    client.get_playlist_details(bad).await,
                    Err(StaveError::InvalidInput(_))
                ),
                "expected InvalidInput for playlist id {bad:?}"
            );
        }
        assert!(
            server.requests().is_empty(),
            "invalid IDs must not trigger HTTP requests: {:?}",
            server
                .requests()
                .iter()
                .map(|r| &r.target)
                .collect::<Vec<_>>()
        );

        for good in ["100", "dz_100", " 100 "] {
            assert!(
                client.get_album_details(good).await.is_ok(),
                "expected Ok for album id {good:?}"
            );
            assert!(
                client.get_playlist_details(good).await.is_ok(),
                "expected Ok for playlist id {good:?}"
            );
        }
    }

    #[test]
    fn test_clean_artist_name_preserves_internal_x_and_leading_with_while_splitting_collabs() {
        assert_eq!(clean_artist_name("Lil Nas X"), "Lil Nas X");
        assert_eq!(clean_artist_name("Static-X"), "Static-X");
        assert_eq!(clean_artist_name("X Ambassadors"), "X Ambassadors");
        assert_eq!(clean_artist_name("With Confidence"), "With Confidence");

        assert_eq!(clean_artist_name("Kid Yugi x Tedua"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi feat. Tedua"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi ft. Tedua"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi with Tedua"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi, Sfera Ebbasta"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi & Tedua"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi / Tedua"), "Kid Yugi");
        assert_eq!(clean_artist_name("Kid Yugi e Tedua"), "Kid Yugi");
    }

    #[tokio::test]
    async fn test_search_and_chart_include_tracks_without_preview_and_dedupe() {
        let server = TestHttpServer::start(|req| {
            if req.target.starts_with("/search?") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 1, "title": "No Preview 1", "preview": "", "artist": { "id": 10, "name": "Art" } },
                            { "id": 2, "title": "No Preview 2", "artist": { "id": 10, "name": "Art" } },
                            { "id": 1, "title": "No Preview 1", "preview": "", "artist": { "id": 10, "name": "Art" } }
                        ]
                    })
                    .to_string(),
                )
            } else if req.target.starts_with("/chart/0/tracks") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 10, "title": "Chart Empty", "preview": "", "artist": { "id": 1, "name": "A1" } },
                            { "id": 10, "title": "Chart Empty", "preview": "", "artist": { "id": 1, "name": "A1" } },
                            { "id": 11, "title": "Chart Preview", "preview": "https://cdn/11.mp3", "artist": { "id": 2, "name": "A2" } }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());
        let search = client
            .search_tracks("test", 10)
            .await
            .expect("search_tracks ok");
        assert_eq!(search.len(), 2);
        assert_eq!(search[0].id, "dz_1");
        assert_eq!(search[0].stream_url, None);
        assert_eq!(search[1].id, "dz_2");
        assert_eq!(search[1].stream_url, None);

        let chart = client
            .get_top_chart_tracks(0, 10)
            .await
            .expect("get_top_chart_tracks ok");
        assert_eq!(chart.len(), 2);
        assert_eq!(chart[0].id, "dz_10");
        assert_eq!(chart[0].stream_url, None);
        assert_eq!(chart[1].id, "dz_11");
        assert_eq!(chart[1].stream_url.as_deref(), Some("https://cdn/11.mp3"));
    }

    #[tokio::test]
    async fn test_catalog_list_methods_dedupe_enforce_limit_and_filter_artist_picture_placeholder()
    {
        let server = TestHttpServer::start(|req| {
            let t = req.target.as_str();
            if t.starts_with("/search/album") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 201, "title": "Alb 1", "artist": { "name": "A" } },
                            { "id": 201, "title": "Alb 1 dup", "artist": { "name": "A" } },
                            { "id": 202, "title": "Alb 2", "artist": { "name": "A" } },
                            { "id": 203, "title": "Alb 3", "artist": { "name": "A" } }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/search?") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            {
                                "id": 101,
                                "title": "T1",
                                "artist": {
                                    "id": 1,
                                    "name": "A",
                                    "picture_big": "https://e-cdns-images.dzcdn.net/images/artist/D41D8CD98F00B204E9800998ECF8427E/500x500.jpg",
                                    "picture_medium": "https://e-cdns-images.dzcdn.net/images/artist//250x250.jpg"
                                }
                            },
                            {
                                "id": 101,
                                "title": "T1 dup",
                                "artist": { "id": 1, "name": "A" }
                            },
                            {
                                "id": 102,
                                "title": "T2",
                                "artist": {
                                    "id": 2,
                                    "name": "B",
                                    "picture_big": "https://e-cdns-images.dzcdn.net/images/artist/D41D8CD98F00B204E9800998ECF8427E/500x500.jpg",
                                    "picture_medium": "https://cdn.example/valid_artist_med.jpg"
                                }
                            },
                            {
                                "id": 103,
                                "title": "T3",
                                "artist": { "id": 3, "name": "C" }
                            }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/chart/0/tracks") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 11, "title": "C1", "artist": { "id": 1, "name": "A" } },
                            { "id": 11, "title": "C1 dup", "artist": { "id": 1, "name": "A" } },
                            { "id": 12, "title": "C2", "artist": { "id": 2, "name": "B" } },
                            { "id": 13, "title": "C3", "artist": { "id": 3, "name": "C" } }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/artist/7/top") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 301, "title": "Top 1", "artist": { "id": 7, "name": "A" } },
                            { "id": 301, "title": "Top 1 dup", "artist": { "id": 7, "name": "A" } },
                            { "id": 302, "title": "Top 2", "artist": { "id": 7, "name": "A" } },
                            { "id": 303, "title": "Top 3", "artist": { "id": 7, "name": "A" } }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/artist/7/albums") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 401, "title": "AA1", "record_type": "album", "artist": { "id": 7, "name": "A" } },
                            { "id": 401, "title": "AA1 dup", "record_type": "album", "artist": { "id": 7, "name": "A" } },
                            { "id": 402, "title": "AA2", "record_type": "album", "artist": { "id": 7, "name": "A" } },
                            { "id": 403, "title": "AA3", "record_type": "album", "artist": { "id": 7, "name": "A" } }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/artist/7/related") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 501, "name": "R1" },
                            { "id": 501, "name": "R1 dup" },
                            { "id": 502, "name": "R2" },
                            { "id": 503, "name": "R3" }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());

        let tracks = client
            .search_tracks("q", 2)
            .await
            .expect("search_tracks ok");
        assert_eq!(tracks.len(), 2);
        assert_eq!(tracks[0].id, "dz_101");
        assert_eq!(tracks[0].cover_url, "");
        assert_eq!(tracks[1].id, "dz_102");
        assert_eq!(
            tracks[1].cover_url,
            "https://cdn.example/valid_artist_med.jpg"
        );

        let chart = client
            .get_top_chart_tracks(0, 2)
            .await
            .expect("get_top_chart_tracks ok");
        assert_eq!(chart.len(), 2);
        assert_eq!(chart[0].id, "dz_11");
        assert_eq!(chart[1].id, "dz_12");

        let albums = client
            .search_albums("q", 2)
            .await
            .expect("search_albums ok");
        assert_eq!(albums.len(), 2);
        assert_eq!(albums[0].id, "201");
        assert_eq!(albums[1].id, "202");

        let top = client
            .get_artist_top_tracks(7, 2)
            .await
            .expect("get_artist_top_tracks ok");
        assert_eq!(top.len(), 2);
        assert_eq!(top[0].id, "dz_301");
        assert_eq!(top[1].id, "dz_302");

        let artist_albums = client
            .get_artist_albums(7, 2)
            .await
            .expect("get_artist_albums ok");
        assert_eq!(artist_albums.len(), 2);
        assert_eq!(artist_albums[0].id, "401");
        assert_eq!(artist_albums[1].id, "402");

        let related = client
            .get_related_artists(7, 2)
            .await
            .expect("get_related_artists ok");
        assert_eq!(related.len(), 2);
        assert_eq!(related[0].id, "501");
        assert_eq!(related[1].id, "502");
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 8)]
    async fn test_search_artists_fetches_itunes_artwork_concurrently_with_bound_and_preserves_order(
    ) {
        use std::sync::{Condvar, Mutex};

        #[derive(Default)]
        struct BarrierState {
            in_flight: usize,
            max_in_flight: usize,
            arrived: usize,
        }

        let state = Arc::new((Mutex::new(BarrierState::default()), Condvar::new()));
        let state_srv = Arc::clone(&state);

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/deezer/search/artist") {
                let data: Vec<Value> = (0..6)
                    .map(|idx| {
                        serde_json::json!({
                            "id": 100 + idx,
                            "name": format!("Artist {idx}"),
                            "nb_fan": 6000 - (idx * 1000),
                            "picture_xl": ""
                        })
                    })
                    .collect();
                MockResponse::json(200, serde_json::json!({ "data": data }).to_string())
            } else if req.target.starts_with("/itunes/search") {
                let term = Url::parse(&format!("http://local{}", req.target))
                    .ok()
                    .and_then(|u| {
                        u.query_pairs()
                            .find(|(k, _)| k == "term")
                            .map(|(_, v)| v.to_string())
                    })
                    .unwrap_or_default();
                let idx: usize = term
                    .strip_prefix("Artist ")
                    .and_then(|s| s.parse().ok())
                    .unwrap_or(0);

                let (lock, cvar) = &*state_srv;
                let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
                st.in_flight += 1;
                if st.in_flight > st.max_in_flight {
                    st.max_in_flight = st.in_flight;
                }
                st.arrived += 1;
                cvar.notify_all();
                let mut st = if st.arrived == 1 {
                    cvar.wait_timeout_while(st, Duration::from_millis(300), |s| s.arrived < 2)
                        .unwrap_or_else(|e| e.into_inner())
                        .0
                } else {
                    st
                };
                st.in_flight = st.in_flight.saturating_sub(1);
                drop(st);

                MockResponse::json(
                    200,
                    serde_json::json!({
                        "results": [{
                            "artistName": format!("Artist {idx}"),
                            "artworkUrl100": format!("https://img.example/artist_{idx}_100x100bb.jpg")
                        }]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(404, "not found")
            }
        })
        .await;

        let client = CatalogClient::new(
            CatalogConfig {
                deezer_base_url: format!("{}/deezer", server.base_url()),
                itunes_base_url: format!("{}/itunes", server.base_url()),
                user_agent: "StaveTest/1.0".to_string(),
                request_timeout: Duration::from_secs(5),
                allow_insecure_endpoints_for_tests: true,
            },
            Arc::new(DiagnosticsBuffer::new(16)),
        )
        .unwrap();

        let artists = client.search_artists("Artist", 6).await.unwrap();
        let max_in_flight = state
            .0
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .max_in_flight;
        assert!(
            max_in_flight >= 2,
            "expected concurrent iTunes artwork fetches, got max_in_flight={max_in_flight}"
        );
        assert!(
            max_in_flight <= 4,
            "expected bounded concurrency <= 4, got max_in_flight={max_in_flight}"
        );
        assert_eq!(artists.len(), 6);
        for (idx, artist) in artists.iter().enumerate() {
            assert_eq!(artist.name, format!("Artist {idx}"));
            assert_eq!(
                artist.image_url,
                format!("https://img.example/artist_{idx}_600x600bb.jpg")
            );
        }
    }

    #[test]
    fn test_genre_id_slug_roundtrip_all_12_and_invalid() {
        let expected_slugs = [
            "pop",
            "hip_hop",
            "italian",
            "electronic",
            "rock",
            "rnb",
            "indie",
            "jazz",
            "classical",
            "metal",
            "latin",
            "soul_funk",
        ];
        assert_eq!(GenreId::ALL.len(), 12);
        for (genre, slug) in GenreId::ALL.iter().zip(expected_slugs.iter()) {
            assert_eq!(genre.as_slug(), *slug);
            assert_eq!(GenreId::from_slug(slug), Some(*genre));
            assert_eq!(GenreId::from_slug(&format!("  {}  ", slug.to_uppercase())), Some(*genre));
        }
        assert_eq!(GenreId::from_slug("unknown"), None);
        assert_eq!(GenreId::from_slug(""), None);
    }

    #[tokio::test]
    async fn test_get_genre_overview_native_filters_non_editorial_and_seasonal_playlists() {
        let server = TestHttpServer::start(|req| {
            let t = req.target.as_str();
            if t.starts_with("/radio/30991/tracks") {
                let tracks: Vec<Value> = (1..=22)
                    .map(|i| {
                        json!({
                            "id": 1000 + i,
                            "title": format!("Rap Track {i}"),
                            "duration": 190,
                            "artist": { "id": 10 + i, "name": format!("MC {i}") },
                            "album": { "id": 200 + i, "title": format!("Alb {i}"), "cover_xl": format!("https://cdn/c{i}.jpg") }
                        })
                    })
                    .collect();
                MockResponse::json(200, json!({ "data": tracks }).to_string())
            } else if t.starts_with("/chart/116/playlists") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 111, "title": "User Spam", "nb_tracks": 100, "user": { "name": "random_user" } },
                            { "id": 222, "title": "Christmas Hip Hop Hits", "nb_tracks": 45, "user": { "name": "Ayoub - Deezer Rap Editor" } },
                            { "id": 333, "title": "Tiny Editorial", "nb_tracks": 5, "user": { "name": "Ayoub - Deezer Rap Editor" } },
                            { "id": 1724212365, "title": "'90s Rap", "nb_tracks": 50, "user": { "name": "Ayoub - Deezer Rap Editor" } },
                            { "id": 444, "title": "Rap Workout", "nb_tracks": 80, "user": { "name": "Ayoub - Deezer Rap Editor" } },
                            { "id": 555, "title": "Boom Bap", "nb_tracks": 60, "user": { "name": "Ayoub - Deezer Rap Editor" } },
                            { "id": 666, "title": "Modern Bars", "nb_tracks": 70, "user": { "name": "Ayoub - Deezer Rap Editor" } }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/user/917475151/playlists") {
                MockResponse::json(200, json!({ "data": [] }).to_string())
            } else if t.starts_with("/editorial/116/selection") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 9001, "title": "Classic LP", "record_type": "album", "cover_xl": "https://cdn/lp1.jpg", "artist": { "name": "Rapper" } },
                            { "id": 9002, "title": "Hits Compilation", "record_type": "compilation", "cover_xl": "https://cdn/comp.jpg", "artist": { "name": "VA" } }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/chart/116/albums") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 9001, "title": "Classic LP", "record_type": "album", "cover_xl": "https://cdn/lp1.jpg", "artist": { "name": "Rapper" } },
                            { "id": 9003, "title": "Fresh EP", "record_type": "ep", "cover_xl": "https://cdn/ep.jpg", "artist": { "name": "Producer" } }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());
        let overview = client
            .get_genre_overview(GenreId::HipHop)
            .await
            .expect("hip hop overview ok");

        assert_eq!(overview.genre_id, "hip_hop");
        assert_eq!(overview.tracks.len(), 22);
        assert!(overview.partial_error.is_none());
        assert!(!overview.from_cache);
        assert!(!overview.is_stale_offline);
        assert!(overview.fetched_at_ms > 0);

        let pl_ids: Vec<&str> = overview.playlists.iter().map(|p| p.id.as_str()).collect();
        assert_eq!(pl_ids[0], "1724212365", "seed playlist should be prioritized first");
        assert!(!pl_ids.contains(&"111"), "non-editorial user playlist must be excluded");
        assert!(!pl_ids.contains(&"222"), "seasonal playlist must be excluded when >=4 remain");
        assert!(!pl_ids.contains(&"333"), "tiny playlist (<15 tracks) must be excluded");
        assert_eq!(pl_ids.len(), 4);

        let alb_ids: Vec<&str> = overview.albums.iter().map(|a| a.id.as_str()).collect();
        assert_eq!(alb_ids, vec!["9001", "9003"], "compilations and duplicates must be filtered");

        assert!(
            !server
                .requests()
                .iter()
                .any(|r| r.target.contains("/artists")),
            "must never call broken Deezer /genre/artists or /chart/artists endpoints"
        );
    }

    #[tokio::test]
    async fn test_get_genre_overview_radio_fallback_and_partial_degradation() {
        let server = TestHttpServer::start(|req| {
            let t = req.target.as_str();
            if t.starts_with("/radio/30901/tracks") || t.starts_with("/radio/42222/tracks") {
                MockResponse::text(503, "radio down")
            } else if t.starts_with("/genre/464/radios") {
                MockResponse::json(200, json!({ "data": [{ "id": 77777, "title": "Metal Alt" }] }).to_string())
            } else if t.starts_with("/radio/77777/tracks") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 501, "title": "Riff", "duration": 240, "artist": { "id": 1, "name": "Band" }, "album": { "id": 2, "title": "LP", "cover_xl": "https://cdn/m.jpg" } }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/chart/464/playlists") {
                MockResponse::json(
                    200,
                    json!({
                        "data": [
                            { "id": 2655390504u64, "title": "Metal Essentials", "nb_tracks": 100, "user": { "name": "Rod - Deezer Metal Editor" } }
                        ]
                    })
                    .to_string(),
                )
            } else if t.starts_with("/user/577457871/playlists") {
                MockResponse::json(200, json!({ "data": [] }).to_string())
            } else if t.starts_with("/playlist/1050179021") {
                MockResponse::json(
                    200,
                    json!({ "id": 1050179021, "title": "Metal Radar", "nb_tracks": 150, "creator": { "name": "Rod - Deezer Metal Editor" } }).to_string(),
                )
            } else if t.starts_with("/editorial/464/selection") || t.starts_with("/chart/464/albums") {
                MockResponse::text(503, "albums down")
            } else {
                MockResponse::json(404, "{}")
            }
        })
        .await;

        let client = test_client(server.base_url(), server.base_url());
        let overview = client
            .get_genre_overview(GenreId::Metal)
            .await
            .expect("partial degradation must still return Ok");

        assert_eq!(overview.genre_id, "metal");
        assert_eq!(overview.tracks.len(), 1);
        assert_eq!(overview.tracks[0].title, "Riff");
        assert!(!overview.playlists.is_empty());
        assert!(overview.albums.is_empty());
        assert!(overview.partial_error.is_some(), "failed album fetches should populate partial_error");
    }

    #[tokio::test]
    async fn test_get_genre_overview_italian_bundle_interleave_and_top_italy_fallback() {
        // Case A: bundle interleaves tracks across playlists
        let bundle_server = TestHttpServer::start(|req| {
            let t = req.target.as_str();
            if t.starts_with("/playlist/6911975164") {
                MockResponse::json(
                    200,
                    json!({
                        "id": 6911975164u64,
                        "title": "Ti Amo Italia",
                        "tracks": {
                            "data": [
                                { "id": 1, "title": "Via con me", "artist": { "id": 10, "name": "Paolo Conte" }, "album": { "id": 100, "title": "A1", "cover_xl": "https://cdn/1.jpg" } },
                                { "id": 2, "title": "Ti amo", "artist": { "id": 11, "name": "Umberto Tozzi" }, "album": { "id": 101, "title": "A2", "cover_xl": "https://cdn/2.jpg" } }
                            ]
                        }
                    })
                    .to_string(),
                )
            } else if t.starts_with("/playlist/1931998962") {
                MockResponse::json(
                    200,
                    json!({
                        "id": 1931998962u64,
                        "title": "Cantautori Italiani",
                        "tracks": {
                            "data": [
                                { "id": 3, "title": "E Ti Vengo A Cercare", "artist": { "id": 12, "name": "Franco Battiato" }, "album": { "id": 102, "title": "A3", "cover_xl": "https://cdn/3.jpg" } }
                            ]
                        }
                    })
                    .to_string(),
                )
            } else if t.starts_with("/playlist/1116187241") {
                MockResponse::json(
                    200,
                    json!({ "id": 1116187241u64, "title": "Top Italy", "nb_tracks": 100 }).to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let client = test_client(bundle_server.base_url(), bundle_server.base_url());
        let ov = client
            .get_genre_overview(GenreId::Italian)
            .await
            .expect("italian bundle ok");
        let titles: Vec<&str> = ov.tracks.iter().map(|t| t.title.as_str()).collect();
        assert_eq!(titles, vec!["Via con me", "E Ti Vengo A Cercare", "Ti amo"]);
        assert!(ov.partial_error.is_some());
        assert_eq!(ov.albums.len(), 3);

        // Case B: all bundle + radio fail -> falls back to Top Italy (1116187241)
        let fallback_server = TestHttpServer::start(|req| {
            if req.target.starts_with("/playlist/1116187241") {
                MockResponse::json(
                    200,
                    json!({
                        "id": 1116187241u64,
                        "title": "Top Italy",
                        "tracks": {
                            "data": [
                                { "id": 77, "title": "Fallback Hit", "artist": { "id": 7, "name": "Star" }, "album": { "id": 70, "title": "F", "cover_xl": "https://cdn/f.jpg" } }
                            ]
                        }
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let fb_client = test_client(fallback_server.base_url(), fallback_server.base_url());
        let fb = fb_client
            .get_genre_overview(GenreId::Italian)
            .await
            .expect("italian Top Italy fallback ok");
        assert_eq!(fb.tracks.len(), 1);
        assert_eq!(fb.tracks[0].title, "Fallback Hit");
    }

    #[tokio::test]
    async fn test_get_genre_overview_total_outage_returns_err() {
        let server = TestHttpServer::start(|_| MockResponse::text(503, "down")).await;
        let client = test_client(server.base_url(), server.base_url());
        let err = client
            .get_genre_overview(GenreId::Jazz)
            .await
            .expect_err("total outage must return Err");
        assert!(matches!(err, StaveError::Network(_)));
    }
}
