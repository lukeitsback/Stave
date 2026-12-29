use std::sync::{Arc, OnceLock};
use std::time::Duration;

use regex::Regex;
use reqwest::header::{ACCEPT, USER_AGENT};
use reqwest::redirect::Policy as RedirectPolicy;
use reqwest::Client;
use serde_json::Value;
use url::Url;

use crate::diagnostics::DiagnosticsBuffer;
use crate::error::{StaveError, StaveResult};
use crate::models::{LyricLine, LyricsResult};
use crate::stream::{
    check_redirect_target, read_bounded_text, validate_base_url_keeping_path, PublicIpDnsResolver,
    MAX_JSON_BODY_BYTES,
};

#[derive(Debug, Clone)]
pub struct LyricsConfig {
    pub base_url: String,
    pub user_agent: String,
    pub request_timeout: Duration,
    pub allow_insecure_endpoints_for_tests: bool,
}

impl Default for LyricsConfig {
    fn default() -> Self {
        Self {
            base_url: "https://lrclib.net/api".to_string(),
            user_agent: "Stave/2.0.0 (Rust; standalone)".to_string(),
            request_timeout: Duration::from_secs(10),
            allow_insecure_endpoints_for_tests: false,
        }
    }
}

fn timestamp_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]").expect("valid timestamp regex")
    })
}

fn offset_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\[\s*offset\s*:\s*([+-]?\d+)\s*\]").expect("valid offset regex")
    })
}

fn metadata_tag_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^\[[A-Za-z][A-Za-z0-9_-]*:[^\]]*\]$").expect("valid metadata tag regex")
    })
}

fn title_bracket_clean_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)\s*[\(\[\{]\s*(?:official\s*(?:audio|video|music\s*video|lyric\s*video|visualizer|clip)|audio\s*ufficiale|video\s*ufficiale|testo|lyrics?|visualizer|hd|4k|hq|remastered|feat\.?|ft\.?|featuring)\b[^)\]\}]*[\)\]\}]",
        )
        .expect("valid title bracket clean regex")
    })
}

fn title_trailing_feat_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\s+(?:feat\.?|featuring)\s+.*$").expect("valid title trailing feat regex")
    })
}

fn title_inline_clean_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)\b(?:official\s*(?:audio|video|music\s*video|lyric\s*video|visualizer|clip)|audio\s*ufficiale|video\s*ufficiale|testo|lyrics?|visualizer|hd|4k|hq|remastered)\b",
        )
        .expect("valid title inline clean regex")
    })
}

fn artist_topic_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\s*-\s*topic").expect("valid artist topic regex"))
}

fn multi_space_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s+").expect("valid multi-space regex"))
}

fn normalize_match(value: &str) -> String {
    crate::stream::fold_unicode_for_matching(value)
}

pub fn clean_track_title(title: &str) -> String {
    let step1 = title_bracket_clean_regex().replace_all(title, "");
    let step2 = title_trailing_feat_regex().replace_all(&step1, "");
    let step3 = title_inline_clean_regex().replace_all(&step2, "");
    let cleaned = multi_space_regex().replace_all(&step3, " ");
    let trimmed = cleaned.trim();
    if trimmed.is_empty() {
        title.trim().to_string()
    } else {
        trimmed.to_string()
    }
}

pub fn clean_artist(artist: &str) -> String {
    let cleaned = artist_topic_regex().replace_all(artist, "");
    let trimmed = cleaned.trim();
    if trimmed.is_empty() {
        artist.trim().to_string()
    } else {
        trimmed.to_string()
    }
}

fn parse_frac_ms(frac: &str) -> i64 {
    let mut buf = [b'0'; 3];
    for (dst, src) in buf.iter_mut().zip(frac.bytes()) {
        *dst = src;
    }
    std::str::from_utf8(&buf)
        .ok()
        .and_then(|s| s.parse::<i64>().ok())
        .unwrap_or(0)
}

pub fn parse_lrc(raw_synced: &str) -> Vec<LyricLine> {
    let raw_synced = raw_synced.trim_start_matches('\u{FEFF}');
    if raw_synced.trim().is_empty() {
        return Vec::new();
    }

    let mut offset_ms = 0i64;
    for raw_line in raw_synced.lines() {
        if let Some(caps) = offset_regex().captures(raw_line) {
            if let Some(parsed) = caps.get(1).and_then(|m| m.as_str().parse::<i64>().ok()) {
                offset_ms = parsed;
            }
        }
    }

    let ts_re = timestamp_regex();
    let meta_re = metadata_tag_regex();
    let mut lines = Vec::new();

    for raw_line in raw_synced.lines() {
        let stripped = ts_re.replace_all(raw_line, "");
        let text = stripped.trim();
        if text.is_empty() || meta_re.is_match(text) {
            continue;
        }
        for caps in ts_re.captures_iter(raw_line) {
            let minutes = caps
                .get(1)
                .and_then(|m| m.as_str().parse::<i64>().ok())
                .unwrap_or(0);
            let seconds = caps
                .get(2)
                .and_then(|m| m.as_str().parse::<i64>().ok())
                .unwrap_or(0);
            let frac_ms = caps.get(3).map_or(0, |m| parse_frac_ms(m.as_str()));
            let raw_ms = minutes
                .saturating_mul(60)
                .saturating_add(seconds)
                .saturating_mul(1000)
                .saturating_add(frac_ms);
            let adjusted_ms = raw_ms.saturating_sub(offset_ms).max(0);
            let timestamp_seconds = i32::try_from(adjusted_ms / 1000).unwrap_or(i32::MAX);
            lines.push(LyricLine {
                timestamp_seconds,
                timestamp_ms: adjusted_ms,
                text: text.to_string(),
            });
        }
    }

    lines.sort_by_key(|l| l.timestamp_ms);
    lines
}

pub fn parse_plain_lyrics(raw_plain: &str) -> Vec<LyricLine> {
    let raw_plain = raw_plain.trim_start_matches('\u{FEFF}');
    if raw_plain.trim().is_empty() {
        return Vec::new();
    }
    raw_plain
        .lines()
        .map(str::trim)
        .filter(|line| !line.is_empty())
        .map(|line| LyricLine {
            timestamp_seconds: 0,
            timestamp_ms: 0,
            text: line.to_string(),
        })
        .collect()
}

#[derive(Debug, Clone)]
struct LrcCandidate {
    track_name: String,
    artist_name: String,
    album_name: String,
    duration_seconds: i32,
    synced_lyrics: Option<String>,
    plain_lyrics: Option<String>,
    instrumental: bool,
}

fn score_candidate(
    candidate: &LrcCandidate,
    normalized_title: &str,
    normalized_artist: &str,
    normalized_album: &str,
    duration_seconds: i32,
) -> i32 {
    let mut points = 0;

    let cand_title = normalize_match(&candidate.track_name);
    if !normalized_title.is_empty() {
        if cand_title == normalized_title {
            points += 100;
        } else if !cand_title.is_empty()
            && (cand_title.contains(normalized_title) || normalized_title.contains(&cand_title))
        {
            points += 60;
        }
    }

    let cand_artist = normalize_match(&candidate.artist_name);
    if !normalized_artist.is_empty() {
        if cand_artist == normalized_artist {
            points += 50;
        } else if !cand_artist.is_empty()
            && (cand_artist.contains(normalized_artist) || normalized_artist.contains(&cand_artist))
        {
            points += 30;
        }
    }

    if !normalized_album.is_empty() && normalize_match(&candidate.album_name) == normalized_album {
        points += 20;
    }

    if duration_seconds > 0 && candidate.duration_seconds > 0 {
        let diff = (candidate.duration_seconds - duration_seconds).abs();
        if diff <= 2 {
            points += 40;
        } else if diff <= 5 {
            points += 25;
        } else if diff <= 10 {
            points += 10;
        }
    }

    if has_playable_synced_lyrics(candidate) {
        points += 50;
    }

    points
}

fn select_best_candidate<'a>(
    candidates: &'a [LrcCandidate],
    query_title: &str,
    query_artist: &str,
    album: &str,
    duration_seconds: i32,
) -> Option<&'a LrcCandidate> {
    if candidates.is_empty() {
        return None;
    }
    let norm_title = normalize_match(query_title);
    let norm_artist = normalize_match(query_artist);
    let norm_album = normalize_match(album);

    let mut best: Option<(&LrcCandidate, i32)> = None;
    for candidate in candidates {
        if !is_usable_candidate(candidate) {
            continue;
        }
        let cand_title = normalize_match(&candidate.track_name);
        let cand_artist = normalize_match(&candidate.artist_name);
        let title_matches = !norm_title.is_empty()
            && !cand_title.is_empty()
            && (cand_title == norm_title
                || cand_title.contains(&norm_title)
                || norm_title.contains(&cand_title));
        let artist_matches = norm_artist.is_empty()
            || (!cand_artist.is_empty()
                && (cand_artist == norm_artist
                    || cand_artist.contains(&norm_artist)
                    || norm_artist.contains(&cand_artist)));
        if !title_matches || !artist_matches {
            continue;
        }

        let score = score_candidate(
            candidate,
            &norm_title,
            &norm_artist,
            &norm_album,
            duration_seconds,
        );
        if best.is_none_or(|(_, best_score)| score > best_score) {
            best = Some((candidate, score));
        }
    }

    best.map(|(candidate, _)| candidate)
}

fn has_playable_synced_lyrics(candidate: &LrcCandidate) -> bool {
    candidate
        .synced_lyrics
        .as_deref()
        .is_some_and(|raw| !parse_lrc(raw).is_empty())
}

fn is_usable_candidate(candidate: &LrcCandidate) -> bool {
    has_playable_synced_lyrics(candidate)
        || candidate
            .plain_lyrics
            .as_deref()
            .is_some_and(|raw| !parse_plain_lyrics(raw).is_empty())
        || candidate.instrumental
}

fn parse_candidate(obj: &serde_json::Map<String, Value>) -> LrcCandidate {
    let track_name = obj
        .get("trackName")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string();
    let artist_name = obj
        .get("artistName")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string();
    let album_name = obj
        .get("albumName")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string();
    let duration_seconds = obj
        .get("duration")
        .and_then(Value::as_f64)
        .filter(|d| d.is_finite() && *d >= 0.0)
        .map(|d| d.round().min(i32::MAX as f64) as i32)
        .unwrap_or(0);
    let synced_lyrics = obj
        .get("syncedLyrics")
        .and_then(Value::as_str)
        .map(str::to_string);
    let plain_lyrics = obj
        .get("plainLyrics")
        .and_then(Value::as_str)
        .map(str::to_string);
    let instrumental = obj
        .get("instrumental")
        .and_then(Value::as_bool)
        .unwrap_or(false);

    LrcCandidate {
        track_name,
        artist_name,
        album_name,
        duration_seconds,
        synced_lyrics,
        plain_lyrics,
        instrumental,
    }
}

fn to_lyrics_result(candidate: &LrcCandidate) -> LyricsResult {
    let synced = candidate
        .synced_lyrics
        .as_deref()
        .map(parse_lrc)
        .unwrap_or_default();
    let plain = candidate
        .plain_lyrics
        .as_deref()
        .map(parse_plain_lyrics)
        .unwrap_or_default();

    if synced.is_empty() && plain.is_empty() && candidate.instrumental {
        LyricsResult {
            lines: Vec::new(),
            synced: false,
            instrumental: true,
        }
    } else if !synced.is_empty() {
        LyricsResult {
            lines: synced,
            synced: true,
            instrumental: candidate.instrumental,
        }
    } else {
        LyricsResult {
            lines: plain,
            synced: false,
            instrumental: candidate.instrumental,
        }
    }
}

pub struct LrcLibClient {
    config: LyricsConfig,
    base_url: String,
    client: Client,
    diagnostics: Arc<DiagnosticsBuffer>,
}

impl LrcLibClient {
    pub fn new(config: LyricsConfig, diagnostics: Arc<DiagnosticsBuffer>) -> StaveResult<Self> {
        let allow_insecure = config.allow_insecure_endpoints_for_tests;
        let base_url = validate_base_url_keeping_path(&config.base_url, allow_insecure)
            .ok_or_else(|| StaveError::InvalidInput("invalid lrclib base_url".to_string()))?;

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
            base_url,
            client,
            diagnostics,
        })
    }

    pub fn with_defaults(diagnostics: Arc<DiagnosticsBuffer>) -> StaveResult<Self> {
        Self::new(LyricsConfig::default(), diagnostics)
    }

    async fn execute_get(
        &self,
        path: &str,
        params: &[(&str, &str)],
    ) -> StaveResult<Option<String>> {
        let mut url = Url::parse(&format!("{}{}", self.base_url, path))
            .map_err(|e| StaveError::InvalidInput(format!("invalid lrclib request url: {e}")))?;
        {
            let mut pairs = url.query_pairs_mut();
            for (k, v) in params {
                if !v.trim().is_empty() {
                    pairs.append_pair(k, v);
                }
            }
        }

        let response = self
            .client
            .get(url)
            .header(USER_AGENT, &self.config.user_agent)
            .header(ACCEPT, "application/json")
            .send()
            .await
            .map_err(|e| {
                self.diagnostics
                    .log("lyrics", &format!("GET {path} transport error: {e}"));
                StaveError::Network(format!("lrclib request failed: {e}"))
            })?;

        let status = response.status();
        if status == reqwest::StatusCode::NOT_FOUND {
            return Ok(None);
        }
        if !status.is_success() {
            let msg = format!("lrclib GET {path} returned HTTP {}", status.as_u16());
            self.diagnostics.log("lyrics", &msg);
            return Err(StaveError::Network(msg));
        }

        let body = read_bounded_text(response, MAX_JSON_BODY_BYTES)
            .await
            .map_err(|e| {
                self.diagnostics
                    .log("lyrics", &format!("GET {path} body read error: {e}"));
                StaveError::Network(format!("lrclib body read failed: {e}"))
            })?;
        Ok(Some(body))
    }

    async fn fetch_exact_get(
        &self,
        track_name: &str,
        artist_name: &str,
        album_name: Option<&str>,
        duration_seconds: i32,
    ) -> StaveResult<Option<LrcCandidate>> {
        let duration_str = duration_seconds.to_string();
        let mut params = vec![
            ("track_name", track_name),
            ("artist_name", artist_name),
            ("duration", duration_str.as_str()),
        ];
        if let Some(album) = album_name {
            params.push(("album_name", album));
        }
        let Some(raw) = self.execute_get("/get", &params).await? else {
            return Ok(None);
        };
        let value = serde_json::from_str::<Value>(&raw).map_err(|e| {
            self.diagnostics
                .log("lyrics", "GET /get returned invalid JSON");
            StaveError::Network(format!("lrclib invalid JSON: {e}"))
        })?;
        Ok(value.as_object().map(parse_candidate))
    }

    async fn fetch_search_candidates(
        &self,
        track_name: &str,
        artist_name: &str,
    ) -> StaveResult<Vec<LrcCandidate>> {
        let params = [("track_name", track_name), ("artist_name", artist_name)];
        let Some(raw) = self.execute_get("/search", &params).await? else {
            return Ok(Vec::new());
        };
        let value = serde_json::from_str::<Value>(&raw).map_err(|e| {
            self.diagnostics
                .log("lyrics", "GET /search returned invalid JSON");
            StaveError::Network(format!("lrclib invalid JSON: {e}"))
        })?;
        let Some(arr) = value.as_array() else {
            return Ok(Vec::new());
        };
        Ok(arr
            .iter()
            .filter_map(Value::as_object)
            .map(parse_candidate)
            .collect())
    }

    pub async fn fetch_lyrics(
        &self,
        title: &str,
        artist: &str,
        album: &str,
        duration_seconds: i32,
    ) -> StaveResult<LyricsResult> {
        let clean_title = clean_track_title(title);
        let clean_artist_name = clean_artist(artist);
        let album_trimmed = album.trim();

        if clean_title.trim().is_empty() {
            return Err(StaveError::InvalidInput(
                "track title cannot be empty".to_string(),
            ));
        }

        // 1. Exact lookup when artist and duration are known
        let mut exact_fallback: Option<LyricsResult> = None;
        if !clean_artist_name.is_empty() && duration_seconds > 0 {
            if !album_trimmed.is_empty() {
                if let Ok(Some(exact)) = self
                    .fetch_exact_get(
                        &clean_title,
                        &clean_artist_name,
                        Some(album_trimmed),
                        duration_seconds,
                    )
                    .await
                {
                    let res = to_lyrics_result(&exact);
                    if res.synced {
                        return Ok(res);
                    }
                    if exact_fallback.is_none() && (!res.lines.is_empty() || res.instrumental) {
                        exact_fallback = Some(res);
                    }
                }
            }

            if let Ok(Some(exact)) = self
                .fetch_exact_get(&clean_title, &clean_artist_name, None, duration_seconds)
                .await
            {
                let res = to_lyrics_result(&exact);
                if res.synced {
                    return Ok(res);
                }
                if exact_fallback.is_none() && (!res.lines.is_empty() || res.instrumental) {
                    exact_fallback = Some(res);
                }
            }
        }

        // 2. Fallback search and local candidate scoring
        let mut search_network_err: Option<StaveError> = None;
        let mut search_candidates = match self
            .fetch_search_candidates(&clean_title, &clean_artist_name)
            .await
        {
            Ok(candidates) => candidates,
            Err(err) => {
                search_network_err = Some(err);
                Vec::new()
            }
        };

        let raw_title_trimmed = title.trim();
        if search_candidates.is_empty()
            && search_network_err.is_none()
            && raw_title_trimmed != clean_title
        {
            match self
                .fetch_search_candidates(raw_title_trimmed, &clean_artist_name)
                .await
            {
                Ok(candidates) => search_candidates = candidates,
                Err(err) => search_network_err = Some(err),
            }
        }

        if let Some(best) = select_best_candidate(
            &search_candidates,
            &clean_title,
            &clean_artist_name,
            album_trimmed,
            duration_seconds,
        ) {
            let search_res = to_lyrics_result(best);
            if search_res.synced {
                return Ok(search_res);
            }
            return Ok(exact_fallback.unwrap_or(search_res));
        }

        if let Some(fallback) = exact_fallback {
            return Ok(fallback);
        }

        if let Some(err) = search_network_err {
            Err(err)
        } else {
            Err(StaveError::NotFound(format!(
                "no matching lyrics found for '{clean_title}'"
            )))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{MockResponse, TestHttpServer};

    fn test_client(base_url: String) -> LrcLibClient {
        let config = LyricsConfig {
            base_url,
            allow_insecure_endpoints_for_tests: true,
            ..LyricsConfig::default()
        };
        LrcLibClient::new(config, Arc::new(DiagnosticsBuffer::new(32)))
            .expect("build test lyrics client")
    }

    #[test]
    fn test_clean_track_title_and_artist() {
        assert_eq!(
            clean_track_title("Midnight City (Official Music Video)"),
            "Midnight City"
        );
        assert_eq!(clean_track_title("Echoes [Remastered]"), "Echoes");
        assert_eq!(clean_track_title("Echoes [Remastered 2009]"), "Echoes");
        assert_eq!(clean_track_title("Halo (feat. X)"), "Halo");
        assert_eq!(
            clean_track_title("Starlight (Official Video) [HD] (feat. Guest)"),
            "Starlight"
        );
        assert_eq!(clean_track_title("Track feat. Guest Artist"), "Track");
        assert_eq!(
            clean_track_title("  (Official Music Video)  "),
            "(Official Music Video)"
        );
        assert_eq!(clean_track_title("   "), "");
        assert_eq!(clean_track_title("Birthday"), "Birthday");
        assert_eq!(clean_track_title("Protesto"), "Protesto");

        assert_eq!(clean_artist("The Weeknd - Topic"), "The Weeknd");
        assert_eq!(clean_artist("  Daft Punk - topic  "), "Daft Punk");
        assert_eq!(clean_artist("  - Topic  "), "- Topic");
        assert_eq!(clean_artist("Muse"), "Muse");
    }

    #[test]
    fn test_parse_lrc_multitimestamp_fractional_and_metadata_tags() {
        let raw = concat!(
            "[ar:Artist]\r\n",
            "[ti:Song]\r\n",
            "[00:05.00]\r\n",
            "[00:12.5]Half sec\r\n",
            "[00:12.05]Fifty ms\r\n",
            "[00:12.005]Five ms\r\n",
            "[00:15.00][01:30.50]Chorus line\r\n"
        );
        let lines = parse_lrc(raw);
        let got: Vec<(i64, i32, &str)> = lines
            .iter()
            .map(|l| (l.timestamp_ms, l.timestamp_seconds, l.text.as_str()))
            .collect();
        assert_eq!(
            got,
            vec![
                (12_005, 12, "Five ms"),
                (12_050, 12, "Fifty ms"),
                (12_500, 12, "Half sec"),
                (15_000, 15, "Chorus line"),
                (90_500, 90, "Chorus line"),
            ]
        );

        let pos_offset = parse_lrc("[offset:+500]\n[00:00.20]Early\n[00:01.00]Shifted\n");
        let pos_got: Vec<(i64, &str)> = pos_offset
            .iter()
            .map(|l| (l.timestamp_ms, l.text.as_str()))
            .collect();
        assert_eq!(pos_got, vec![(0, "Early"), (500, "Shifted")]);

        let neg_offset = parse_lrc("[OFFSET: -500 ]\n[00:01.00]Delayed\r\n");
        let neg_got: Vec<(i64, &str)> = neg_offset
            .iter()
            .map(|l| (l.timestamp_ms, l.text.as_str()))
            .collect();
        assert_eq!(neg_got, vec![(1_500, "Delayed")]);
    }

    #[test]
    fn test_score_candidate_weights() {
        let full_match = LrcCandidate {
            track_name: "Midnight".to_string(),
            artist_name: "Stave".to_string(),
            album_name: "Obsidian".to_string(),
            duration_seconds: 201,
            synced_lyrics: Some("[00:01.00]Hi".to_string()),
            plain_lyrics: None,
            instrumental: false,
        };
        assert_eq!(
            score_candidate(&full_match, "midnight", "stave", "obsidian", 200),
            100 + 50 + 20 + 40 + 50
        );

        let partial = LrcCandidate {
            track_name: "Midnight Extended".to_string(),
            artist_name: "Stave Band".to_string(),
            album_name: "Other".to_string(),
            duration_seconds: 205,
            synced_lyrics: None,
            plain_lyrics: Some("Hi".to_string()),
            instrumental: false,
        };
        assert_eq!(
            score_candidate(&partial, "midnight", "stave", "obsidian", 200),
            60 + 30 + 25
        );

        let diff_10 = LrcCandidate {
            duration_seconds: 210,
            ..partial
        };
        assert_eq!(
            score_candidate(&diff_10, "midnight", "stave", "obsidian", 200),
            60 + 30 + 10
        );
    }

    #[tokio::test]
    async fn test_fetch_lyrics_exact_get_then_search_scoring_and_plain_fallback() {
        // Case A: GET /get with album returns 200 synced LRC -> synced == true, /search NOT called.
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::json(
                        200,
                        r#"{
                            "trackName": "Midnight",
                            "artistName": "Stave",
                            "albumName": "Obsidian",
                            "duration": 200,
                            "syncedLyrics": "[00:01.00]First line\n[00:05.50]Second line",
                            "plainLyrics": "First line\nSecond line",
                            "instrumental": false
                        }"#,
                    )
                } else {
                    MockResponse::text(500, "search should not be called")
                }
            })
            .await;

            let client = test_client(server.base_url());
            let res = client
                .fetch_lyrics(
                    "Midnight (Official Video)",
                    "Stave - Topic",
                    "Obsidian",
                    200,
                )
                .await
                .expect("case A exact get");
            assert!(res.synced);
            assert!(!res.instrumental);
            assert_eq!(res.lines.len(), 2);
            assert_eq!(res.lines[0].timestamp_ms, 1_000);
            assert_eq!(res.lines[0].text, "First line");
            assert_eq!(res.lines[1].timestamp_ms, 5_500);
            let reqs = server.requests();
            assert_eq!(reqs.len(), 1);
            assert!(reqs[0].target.starts_with("/get?"));
            assert!(reqs[0].target.contains("album_name=Obsidian"));
            assert!(!reqs.iter().any(|r| r.target.starts_with("/search")));
            assert_eq!(
                reqs[0].headers.get("user-agent").map(String::as_str),
                Some("Stave/2.0.0 (Rust; standalone)")
            );
            assert_eq!(
                reqs[0].headers.get("accept").map(String::as_str),
                Some("application/json")
            );
        }

        // Case B: GET /get returns 404 -> falls back to GET /search, picks synced matching candidate
        // over unsynced or wrong-artist candidate.
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::text(404, "not found")
                } else if req.target.starts_with("/search?") {
                    MockResponse::json(
                        200,
                        r#"[
                            {
                                "trackName": "Midnight",
                                "artistName": "Wrong Artist",
                                "albumName": "Obsidian",
                                "duration": 200,
                                "syncedLyrics": "[00:01.00]Wrong",
                                "plainLyrics": "Wrong",
                                "instrumental": false
                            },
                            {
                                "trackName": "Midnight",
                                "artistName": "Stave",
                                "albumName": "Other",
                                "duration": 201,
                                "syncedLyrics": null,
                                "plainLyrics": "Unsynced text",
                                "instrumental": false
                            },
                            {
                                "trackName": "Midnight",
                                "artistName": "Stave",
                                "albumName": "Obsidian",
                                "duration": 202,
                                "syncedLyrics": "[00:02.00]Matched synced",
                                "plainLyrics": "Matched synced",
                                "instrumental": false
                            }
                        ]"#,
                    )
                } else {
                    MockResponse::text(404, "unexpected")
                }
            })
            .await;

            let client = test_client(server.base_url());
            let res = client
                .fetch_lyrics("Midnight", "Stave", "Obsidian", 200)
                .await
                .expect("case B search fallback");
            assert!(res.synced);
            assert_eq!(res.lines.len(), 1);
            assert_eq!(res.lines[0].timestamp_ms, 2_000);
            assert_eq!(res.lines[0].text, "Matched synced");
            let reqs = server.requests();
            assert!(reqs.iter().any(|r| r.target.starts_with("/get?")));
            assert!(reqs.iter().any(|r| r.target.starts_with("/search?")));
        }

        // Case C: Only plainLyrics available -> synced == false, lines with timestamp_ms == 0.
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::text(404, "not found")
                } else {
                    MockResponse::json(
                        200,
                        r#"[
                            {
                                "trackName": "Midnight",
                                "artistName": "Stave",
                                "albumName": "Obsidian",
                                "duration": 200,
                                "syncedLyrics": null,
                                "plainLyrics": "Line one\r\n\r\n  Line two  \n",
                                "instrumental": false
                            }
                        ]"#,
                    )
                }
            })
            .await;

            let client = test_client(server.base_url());
            let res = client
                .fetch_lyrics("Midnight", "Stave", "Obsidian", 200)
                .await
                .expect("case C plain fallback");
            assert!(!res.synced);
            assert!(!res.instrumental);
            assert_eq!(
                res.lines,
                vec![
                    LyricLine {
                        timestamp_seconds: 0,
                        timestamp_ms: 0,
                        text: "Line one".to_string(),
                    },
                    LyricLine {
                        timestamp_seconds: 0,
                        timestamp_ms: 0,
                        text: "Line two".to_string(),
                    },
                ]
            );
        }

        // Case D: instrumental: true with no lyrics -> Ok(LyricsResult { lines: [], synced: false, instrumental: true }).
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::text(404, "not found")
                } else {
                    MockResponse::json(
                        200,
                        r#"[
                            {
                                "trackName": "Ambient Intro",
                                "artistName": "Stave",
                                "albumName": "Obsidian",
                                "duration": 90,
                                "syncedLyrics": null,
                                "plainLyrics": null,
                                "instrumental": true
                            }
                        ]"#,
                    )
                }
            })
            .await;

            let client = test_client(server.base_url());
            let res = client
                .fetch_lyrics("Ambient Intro", "Stave", "Obsidian", 90)
                .await
                .expect("case D instrumental");
            assert_eq!(
                res,
                LyricsResult {
                    lines: vec![],
                    synced: false,
                    instrumental: true,
                }
            );
        }

        // Case E: Blank title -> InvalidInput; no relevant candidate -> NotFound.
        {
            let server = TestHttpServer::start(|_| {
                MockResponse::json(
                    200,
                    r#"[
                        {
                            "trackName": "Completely Different",
                            "artistName": "Someone Else",
                            "albumName": "None",
                            "duration": 100,
                            "syncedLyrics": "[00:01.00]No",
                            "plainLyrics": "No",
                            "instrumental": false
                        }
                    ]"#,
                )
            })
            .await;

            let client = test_client(server.base_url());
            let blank_err = client
                .fetch_lyrics("   ", "Stave", "Obsidian", 200)
                .await
                .expect_err("blank title should fail");
            assert!(matches!(blank_err, StaveError::InvalidInput(_)));

            let not_found_err = client
                .fetch_lyrics("Midnight", "Stave", "", 0)
                .await
                .expect_err("unrelated candidate should be NotFound");
            assert!(matches!(not_found_err, StaveError::NotFound(_)));
        }
    }

    #[test]
    fn test_redirect_and_insecure_base_url_blocked_in_production_config() {
        let err = LrcLibClient::new(
            LyricsConfig {
                base_url: "http://127.0.0.1:8080/api".to_string(),
                allow_insecure_endpoints_for_tests: false,
                ..LyricsConfig::default()
            },
            Arc::new(DiagnosticsBuffer::new(8)),
        );
        assert!(matches!(err, Err(StaveError::InvalidInput(_))));
    }

    #[tokio::test]
    async fn test_get_transport_error_then_empty_search_retries_raw_title_and_returns_not_found() {
        let server = TestHttpServer::start(|req| {
            if req.target.starts_with("/get") {
                // Exceeds MAX_REDIRECT_HOPS (5), producing a real reqwest transport error.
                MockResponse::redirect("/get?loop=1")
            } else if req.target.starts_with("/search?") {
                MockResponse::json(200, "[]")
            } else {
                MockResponse::text(404, "unexpected")
            }
        })
        .await;

        let client = test_client(server.base_url());
        let err = client
            .fetch_lyrics("Midnight (Official Video)", "Stave", "Obsidian", 200)
            .await
            .expect_err("empty search after /get transport error should fail with NotFound");

        assert!(
            matches!(err, StaveError::NotFound(_)),
            "expected NotFound after successful /search, got: {err:?}"
        );

        let search_targets: Vec<String> = server
            .requests()
            .into_iter()
            .filter(|r| r.target.starts_with("/search?"))
            .map(|r| r.target)
            .collect();
        assert_eq!(
            search_targets.len(),
            2,
            "expected cleaned and raw-title /search attempts, got: {search_targets:?}"
        );
        assert!(
            search_targets[0].contains("track_name=Midnight&"),
            "unexpected cleaned search target: {}",
            search_targets[0]
        );
        assert!(
            search_targets[1].contains("Official+Video")
                || search_targets[1].contains("Official%20Video"),
            "unexpected raw-title search target: {}",
            search_targets[1]
        );
    }

    #[tokio::test]
    async fn test_fetch_lyrics_returns_network_error_on_http_5xx_and_429_while_preserving_search_fallback(
    ) {
        // Case A: 503 on both /get and /search -> Network
        {
            let server = TestHttpServer::start(|_| MockResponse::text(503, "unavailable")).await;
            let client = test_client(server.base_url());
            let err = client
                .fetch_lyrics("Midnight", "Stave", "Obsidian", 200)
                .await
                .expect_err("503 on /get and /search should return Network");
            assert!(
                matches!(err, StaveError::Network(_)),
                "expected Network for 503, got {err:?}"
            );
        }

        // Case B: 429 on both /get and /search -> Network
        {
            let server = TestHttpServer::start(|_| MockResponse::text(429, "rate limited")).await;
            let client = test_client(server.base_url());
            let err = client
                .fetch_lyrics("Midnight", "Stave", "Obsidian", 200)
                .await
                .expect_err("429 on /get and /search should return Network");
            assert!(
                matches!(err, StaveError::Network(_)),
                "expected Network for 429, got {err:?}"
            );
        }

        // Case C: 503 on /get, clean 200 [] on /search -> NotFound (fallback clears /get error)
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::text(503, "unavailable")
                } else {
                    MockResponse::json(200, "[]")
                }
            })
            .await;
            let client = test_client(server.base_url());
            let err = client
                .fetch_lyrics("Midnight", "Stave", "Obsidian", 200)
                .await
                .expect_err("empty 200 /search after 503 /get should return NotFound");
            assert!(
                matches!(err, StaveError::NotFound(_)),
                "expected NotFound after clean /search, got {err:?}"
            );
        }

        // Case D: 404 on /get, malformed JSON on /search -> Network
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::text(404, "not found")
                } else {
                    MockResponse::json(200, "not-json")
                }
            })
            .await;
            let client = test_client(server.base_url());
            let err = client
                .fetch_lyrics("Midnight", "Stave", "Obsidian", 200)
                .await
                .expect_err("malformed JSON on /search should return Network");
            assert!(
                matches!(err, StaveError::Network(_)),
                "expected Network for malformed JSON, got {err:?}"
            );
        }
    }

    #[tokio::test]
    async fn test_lyrics_rejects_empty_or_metadata_only_candidates_and_retains_exact_get_fallback()
    {
        // Case A: Metadata-only syncedLyrics skipped in favor of valid plainLyrics
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::text(404, "not found")
                } else {
                    MockResponse::json(
                        200,
                        r#"[
                            {
                                "trackName": "Midnight",
                                "artistName": "Stave",
                                "albumName": "Obsidian",
                                "duration": 200,
                                "syncedLyrics": "[ar:Stave]\n[ti:Midnight]",
                                "plainLyrics": null,
                                "instrumental": false
                            },
                            {
                                "trackName": "Midnight",
                                "artistName": "Stave",
                                "albumName": "Obsidian",
                                "duration": 200,
                                "syncedLyrics": null,
                                "plainLyrics": "Real line 1\nReal line 2",
                                "instrumental": false
                            }
                        ]"#,
                    )
                }
            })
            .await;

            let client = test_client(server.base_url());
            let res = client
                .fetch_lyrics("Midnight", "Stave", "Obsidian", 200)
                .await
                .expect("should pick valid plainLyrics over metadata-only syncedLyrics");
            assert!(!res.synced);
            assert_eq!(res.lines.len(), 2);
            assert_eq!(res.lines[0].text, "Real line 1");
        }

        // Case B: Metadata-only / empty stub alone returns NotFound
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::text(404, "not found")
                } else {
                    MockResponse::json(
                        200,
                        r#"[
                            {
                                "trackName": "Midnight",
                                "artistName": "Stave",
                                "duration": 200,
                                "syncedLyrics": "[ar:Stave]\n[ti:Midnight]",
                                "plainLyrics": null,
                                "instrumental": false
                            },
                            {
                                "trackName": "Midnight",
                                "artistName": "Stave",
                                "duration": 200,
                                "syncedLyrics": null,
                                "plainLyrics": "   ",
                                "instrumental": false
                            }
                        ]"#,
                    )
                }
            })
            .await;

            let client = test_client(server.base_url());
            let err = client
                .fetch_lyrics("Midnight", "Stave", "", 200)
                .await
                .expect_err("metadata-only and empty stubs must return NotFound");
            assert!(matches!(err, StaveError::NotFound(_)), "got {err:?}");
        }

        // Case C: /get plain + /search [] (and /search 503) returns /get plain
        for search_status in [200u16, 503u16] {
            let server = TestHttpServer::start(move |req| {
                if req.target.starts_with("/get?") {
                    MockResponse::json(
                        200,
                        r#"{
                            "trackName": "Midnight",
                            "artistName": "Stave",
                            "duration": 200,
                            "syncedLyrics": null,
                            "plainLyrics": "Exact plain line",
                            "instrumental": false
                        }"#,
                    )
                } else if search_status == 200 {
                    MockResponse::json(200, "[]")
                } else {
                    MockResponse::text(503, "down")
                }
            })
            .await;

            let client = test_client(server.base_url());
            let res = client
                .fetch_lyrics("Midnight", "Stave", "", 200)
                .await
                .expect("should preserve exact /get plain fallback");
            assert!(!res.synced);
            assert!(!res.instrumental);
            assert_eq!(res.lines.len(), 1);
            assert_eq!(res.lines[0].text, "Exact plain line");
        }

        // Case D: /get instrumental: true + /search [] returns instrumental
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::json(
                        200,
                        r#"{
                            "trackName": "Intro",
                            "artistName": "Stave",
                            "duration": 90,
                            "syncedLyrics": null,
                            "plainLyrics": null,
                            "instrumental": true
                        }"#,
                    )
                } else {
                    MockResponse::json(200, "[]")
                }
            })
            .await;

            let client = test_client(server.base_url());
            let res = client
                .fetch_lyrics("Intro", "Stave", "", 90)
                .await
                .expect("should preserve exact /get instrumental fallback");
            assert_eq!(
                res,
                LyricsResult {
                    lines: vec![],
                    synced: false,
                    instrumental: true,
                }
            );
        }

        // Case E: /get plain + /search valid synced prefers synced
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/get?") {
                    MockResponse::json(
                        200,
                        r#"{
                            "trackName": "Midnight",
                            "artistName": "Stave",
                            "duration": 200,
                            "syncedLyrics": null,
                            "plainLyrics": "Exact plain",
                            "instrumental": false
                        }"#,
                    )
                } else {
                    MockResponse::json(
                        200,
                        r#"[
                            {
                                "trackName": "Midnight",
                                "artistName": "Stave",
                                "duration": 200,
                                "syncedLyrics": "[00:01.00]Synced line",
                                "plainLyrics": "Synced line",
                                "instrumental": false
                            }
                        ]"#,
                    )
                }
            })
            .await;

            let client = test_client(server.base_url());
            let res = client
                .fetch_lyrics("Midnight", "Stave", "", 200)
                .await
                .expect("should prefer synced from /search over plain from /get");
            assert!(res.synced);
            assert_eq!(res.lines.len(), 1);
            assert_eq!(res.lines[0].text, "Synced line");
        }
    }

    #[tokio::test]
    async fn test_lyrics_search_matches_non_latin_and_accented_latin_titles() {
        assert_eq!(normalize_match("Però"), "pero");
        assert_eq!(normalize_match("È"), "e");
        assert_eq!(normalize_match("방탄소년단"), "방탄소년단");

        let server = TestHttpServer::start(|req| {
            if req.target.starts_with("/get?") {
                MockResponse::text(404, "not found")
            } else {
                MockResponse::json(
                    200,
                    r#"[
                        {
                            "trackName": "夜に駆ける",
                            "artistName": "YOASOBI",
                            "duration": 260,
                            "syncedLyrics": "[00:01.00]沈むように",
                            "plainLyrics": "沈むように",
                            "instrumental": false
                        }
                    ]"#,
                )
            }
        })
        .await;

        let client = test_client(server.base_url());
        let res = client
            .fetch_lyrics("夜に駆ける", "YOASOBI", "", 260)
            .await
            .expect("non-Latin lyrics search should match");
        assert!(res.synced);
        assert_eq!(res.lines.len(), 1);
        assert_eq!(res.lines[0].text, "沈むように");
    }

    #[test]
    fn test_parse_lrc_and_plain_lyrics_strip_utf8_bom() {
        let synced = parse_lrc("\u{FEFF}[00:01.00]Hello\n[00:02.50]World");
        assert_eq!(synced.len(), 2);
        assert_eq!(synced[0].text, "Hello");
        assert_eq!(synced[0].timestamp_ms, 1000);
        assert_eq!(synced[1].text, "World");

        let with_meta = parse_lrc("\u{FEFF}[00:01.00][ar:Artist]\n[00:02.00]Real line");
        assert_eq!(with_meta.len(), 1);
        assert_eq!(with_meta[0].text, "Real line");

        let with_offset = parse_lrc("\u{FEFF}[offset:500]\n[00:02.00]Offset line");
        assert_eq!(with_offset.len(), 1);
        assert_eq!(with_offset[0].text, "Offset line");
        assert_eq!(with_offset[0].timestamp_ms, 1500);

        let plain = parse_plain_lyrics("\u{FEFF}First line\nSecond line");
        assert_eq!(plain.len(), 2);
        assert_eq!(plain[0].text, "First line");
        assert_eq!(plain[1].text, "Second line");

        assert!(parse_plain_lyrics("\u{FEFF}   ").is_empty());
        assert!(parse_lrc("\u{FEFF}   ").is_empty());
    }

    #[test]
    fn test_parse_candidate_rounds_float_duration_and_handles_edge_values() {
        let make = |dur: Value| {
            let obj = serde_json::json!({
                "trackName": "Song",
                "artistName": "Artist",
                "duration": dur
            });
            parse_candidate(obj.as_object().unwrap()).duration_seconds
        };
        assert_eq!(make(serde_json::json!(199.6)), 200);
        assert_eq!(make(serde_json::json!(199.4)), 199);
        assert_eq!(make(serde_json::json!(199.5)), 200);
        assert_eq!(make(serde_json::json!(1e20)), i32::MAX);
        assert_eq!(make(serde_json::json!(-5.0)), 0);
    }
}
