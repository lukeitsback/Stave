use std::collections::{HashSet, VecDeque};
use std::sync::{Arc, OnceLock};
use std::time::Duration;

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
use crate::models::{Album, Artist, Playlist, Track};
use crate::stream::{
    check_redirect_target, read_bounded_text, validate_base_url_keeping_path, PublicIpDnsResolver,
    MAX_JSON_BODY_BYTES,
};

const DEEZER_PLACEHOLDER_HASH: &str = "d41d8cd98f00b204e9800998ecf8427e";
const ITALIAN_TOP_PLAYLIST_ID: &str = "1116187241";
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
                if code == 800 {
                    return Err(StaveError::NotFound(message));
                }
                return Err(StaveError::Network(message));
            }
        }

        Ok(json)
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
            let album_id = json_u64(item, "id").unwrap_or(0);
            if album_id == 0 || !seen_ids.insert(album_id) {
                continue;
            }
            let title = non_blank_str(item, "title").unwrap_or_else(|| "Album".to_string());
            let cover_url = extract_album_cover(item);
            let record_type = non_blank_str(item, "record_type")
                .map(|s| s.to_lowercase())
                .unwrap_or_else(|| "album".to_string());
            let artist = item
                .get("artist")
                .and_then(Value::as_object)
                .and_then(|a| non_blank_str(a, "name"))
                .unwrap_or_default();
            let release_year = non_blank_str(item, "release_date")
                .map(|d| d.chars().take(4).collect())
                .unwrap_or_default();

            albums.push(Album {
                id: album_id.to_string(),
                title,
                artist,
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
        let cover_url = ["picture_xl", "picture_big", "picture_medium"]
            .iter()
            .find_map(|key| non_blank_str(obj, key))
            .unwrap_or_default();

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
}
