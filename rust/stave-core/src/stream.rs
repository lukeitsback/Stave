use std::collections::{HashMap, HashSet, VecDeque};
use std::fmt::Write as _;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, ToSocketAddrs};
use std::sync::{Arc, Mutex, OnceLock, RwLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use regex::Regex;
use reqwest::dns::{Addrs, Name, Resolve, Resolving};
use reqwest::header::{ACCEPT, AUTHORIZATION, CONTENT_TYPE, COOKIE, ORIGIN, USER_AGENT};
use reqwest::redirect::Policy as RedirectPolicy;
use reqwest::Client;
use serde_json::{json, Value};
use sha1::{Digest, Sha1};
use unicode_normalization::char::is_combining_mark;
use unicode_normalization::UnicodeNormalization;
use url::Url;

use crate::diagnostics::DiagnosticsBuffer;
use crate::error::{StaveError, StaveResult};
use crate::models::{
    AudioQualityPreference, ClientProfile, StreamResult, StreamSource, Track,
    YouTubeAuthCredentials, YouTubeAuthStatus,
};

const MAX_CACHE_ENTRIES: usize = 500;
const MAX_REMOTE_CLIENT_PROFILES: usize = 8;
const MAX_REDIRECT_HOPS: usize = 5;
pub(crate) const MAX_JSON_BODY_BYTES: usize = 4 * 1024 * 1024;
const AUDIUS_HOST_CACHE_TTL: Duration = Duration::from_secs(30 * 60);
const REMOTE_CONFIG_ERROR_BACKOFF: Duration = Duration::from_secs(5 * 60);
const SIGNED_URL_EXPIRE_MARGIN_SECS: u64 = 30;
const DIRECT_STREAM_CACHE_TTL: Duration = Duration::from_secs(20 * 60);
const GENERAL_STREAM_CACHE_TTL: Duration = Duration::from_secs(4 * 60 * 60);
const NON_YT_PREFIXES: &[&str] = &[
    "dz_", "itunes_", "sp_", "td_", "file_", "test_", "fresh_", "burst_", "local_",
];

#[derive(Debug, Clone)]
pub struct StreamConfig {
    pub player_url: String,
    pub search_url: String,
    pub visitor_data_url: String,
    pub remote_config_url: Option<String>,
    pub piped_instances: Vec<String>,
    pub audius_discovery_url: String,
    pub audius_fallback_host: String,
    pub bot_cooldown: Duration,
    pub client_cooldown: Duration,
    pub visitor_data_ttl: Duration,
    pub remote_config_ttl: Duration,
    pub request_timeout: Duration,
    pub enable_public_fallbacks: bool,
    pub allow_insecure_endpoints_for_tests: bool,
}

impl Default for StreamConfig {
    fn default() -> Self {
        Self {
            player_url: "https://www.youtube.com/youtubei/v1/player?prettyPrint=false".to_string(),
            search_url: "https://music.youtube.com/youtubei/v1/search".to_string(),
            visitor_data_url: "https://www.youtube.com/sw.js_data".to_string(),
            remote_config_url: None,
            piped_instances: vec![
                "https://api.piped.video/".to_string(),
                "https://pipedapi.kavin.rocks/".to_string(),
                "https://pipedapi.tokhmi.xyz/".to_string(),
                "https://pipedapi.moomoo.me/".to_string(),
            ],
            audius_discovery_url: "https://api.audius.co".to_string(),
            audius_fallback_host: "https://discoveryprovider.audius.co".to_string(),
            bot_cooldown: Duration::from_secs(120),
            client_cooldown: Duration::from_secs(300),
            visitor_data_ttl: Duration::from_secs(6 * 60 * 60),
            remote_config_ttl: Duration::from_secs(6 * 60 * 60),
            request_timeout: Duration::from_secs(15),
            enable_public_fallbacks: true,
            allow_insecure_endpoints_for_tests: false,
        }
    }
}

pub fn default_client_profiles() -> Vec<ClientProfile> {
    vec![
        ClientProfile {
            client_name: "IOS_PRODUCER".to_string(),
            client_version: "0.147.945".to_string(),
            client_id_header: "92".to_string(),
            user_agent: "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)".to_string(),
            device_make: Some("Apple".to_string()),
            device_model: Some("iPhone16,2".to_string()),
            os_name: Some("iPhone".to_string()),
            os_version: Some("18.3.2.22D82".to_string()),
            hl: "it".to_string(),
            gl: "IT".to_string(),
            android_sdk_version: None,
            requires_visitor_data: false,
        },
        ClientProfile {
            client_name: "VISIONOS".to_string(),
            client_version: "1.02".to_string(),
            client_id_header: "101".to_string(),
            user_agent: "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15".to_string(),
            device_make: Some("Apple".to_string()),
            device_model: Some("RealityDevice17,1".to_string()),
            os_name: Some("visionOS".to_string()),
            os_version: Some("26.5.23O471".to_string()),
            hl: "en".to_string(),
            gl: "US".to_string(),
            android_sdk_version: None,
            requires_visitor_data: true,
        },
    ]
}

fn non_empty_trimmed(val: Option<&Value>) -> Option<String> {
    val.and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

pub fn parse_client_profiles_json(json: &str) -> Vec<ClientProfile> {
    let Ok(root) = serde_json::from_str::<Value>(json) else {
        return Vec::new();
    };
    let clients = match &root {
        Value::Object(map) => map.get("clients").and_then(Value::as_array),
        Value::Array(arr) => Some(arr),
        _ => None,
    };
    let Some(clients) = clients else {
        return Vec::new();
    };

    let mut results = Vec::new();
    let mut seen = HashSet::new();

    for elem in clients {
        let Some(obj) = elem.as_object() else {
            continue;
        };
        let Some(client_name) = non_empty_trimmed(obj.get("clientName")).map(|s| s.to_uppercase())
        else {
            continue;
        };
        let Some(client_version) = non_empty_trimmed(obj.get("clientVersion")) else {
            continue;
        };
        let Some(client_id_header) = non_empty_trimmed(obj.get("clientIdHeader")) else {
            continue;
        };
        let Some(user_agent) = non_empty_trimmed(obj.get("userAgent")) else {
            continue;
        };
        if !seen.insert(client_name.clone()) {
            continue;
        }

        let hl = non_empty_trimmed(obj.get("hl")).unwrap_or_else(|| "it".to_string());
        let gl = non_empty_trimmed(obj.get("gl")).unwrap_or_else(|| "IT".to_string());
        let android_sdk_version = obj
            .get("androidSdkVersion")
            .and_then(Value::as_u64)
            .and_then(|v| u32::try_from(v).ok());
        let requires_visitor_data = obj
            .get("requiresVisitorData")
            .and_then(Value::as_bool)
            .unwrap_or(false);

        results.push(ClientProfile {
            client_name,
            client_version,
            client_id_header,
            user_agent,
            device_make: non_empty_trimmed(obj.get("deviceMake")),
            device_model: non_empty_trimmed(obj.get("deviceModel")),
            os_name: non_empty_trimmed(obj.get("osName")),
            os_version: non_empty_trimmed(obj.get("osVersion")),
            hl,
            gl,
            android_sdk_version,
            requires_visitor_data,
        });
        if results.len() >= MAX_REMOTE_CLIENT_PROFILES {
            break;
        }
    }

    results
}

fn video_id_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[A-Za-z0-9_-]{11}$").expect("valid video id regex"))
}

fn visitor_data_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#""(Cg[A-Za-z0-9_%-]{20,})""#).expect("valid visitor data regex"))
}

fn stream_url_client_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[?&]c=([A-Za-z0-9_]+)").expect("valid stream client regex"))
}

fn title_paren_tags_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)\s*[\[\(](?:feat|featuring|with|prod|official|video|audio|visualizer|lyric|lyrics|testo|remix|edit|version)[^\]\)]*[\]\)]",
        )
        .expect("valid title paren tag regex")
    })
}

fn title_trailing_feat_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\s+(?:feat\.?|featuring|with)\s+.*$")
            .expect("valid title trailing feat regex")
    })
}

fn expire_param_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"[?&](?:expire|expires|exp)=(\d+)").expect("valid expire param regex")
    })
}

fn expire_segment_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"/expire/(\d+)").expect("valid expire segment regex"))
}

fn audius_paren_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\(.*?\)").expect("valid audius paren regex"))
}

fn fallback_video_id_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#""videoId"\s*:\s*"([A-Za-z0-9_-]{11})""#).expect("valid fallback vid regex")
    })
}

pub fn is_likely_youtube_video_id(id: &str) -> bool {
    let trimmed = id.trim();
    if trimmed.len() != 11 || !video_id_regex().is_match(trimmed) {
        return false;
    }
    if trimmed.bytes().all(|b| b.is_ascii_digit()) {
        return false;
    }
    let lower = trimmed.to_ascii_lowercase();
    !NON_YT_PREFIXES
        .iter()
        .any(|prefix| lower.starts_with(prefix))
}

pub(crate) fn fold_unicode_for_matching(input: &str) -> String {
    let folded: String = input
        .nfd()
        .filter(|ch| !(('\u{0300}'..='\u{036F}').contains(ch) && is_combining_mark(*ch)))
        .nfc()
        .collect();
    let lowered = folded.to_lowercase();
    let mut out = String::with_capacity(lowered.len());
    let mut prev_space = true;
    for ch in lowered.chars() {
        if ch.is_alphanumeric() {
            out.push(ch);
            prev_space = false;
        } else if !prev_space {
            out.push(' ');
            prev_space = true;
        }
    }
    if out.ends_with(' ') {
        out.pop();
    }
    out
}

pub fn clean_title_for_matching(title: &str) -> String {
    let folded_diacritics: String = title
        .nfd()
        .filter(|ch| !(('\u{0300}'..='\u{036F}').contains(ch) && is_combining_mark(*ch)))
        .nfc()
        .collect();
    let step1 = title_paren_tags_regex().replace_all(&folded_diacritics, " ");
    let step2 = title_trailing_feat_regex().replace_all(&step1, " ");
    fold_unicode_for_matching(&step2)
}

fn contains_phrase(haystack: &str, phrase: &str) -> bool {
    let h_words: Vec<&str> = haystack.split_whitespace().collect();
    let n_words: Vec<&str> = phrase.split_whitespace().collect();
    if n_words.is_empty() || n_words.len() > h_words.len() {
        return false;
    }
    h_words
        .windows(n_words.len())
        .any(|window| window == n_words.as_slice())
}

fn contains_ordered_subsequence_with_max_skips(
    haystack_words: &[&str],
    needle_words: &[&str],
    max_skips_between: usize,
) -> bool {
    if needle_words.is_empty() || needle_words.len() > haystack_words.len() {
        return false;
    }
    for (start_idx, &word) in haystack_words.iter().enumerate() {
        if word != needle_words[0] {
            continue;
        }
        let mut cursor = start_idx + 1;
        let mut matched = true;
        for &target in &needle_words[1..] {
            let max_pos = cursor
                .saturating_add(max_skips_between)
                .min(haystack_words.len().saturating_sub(1));
            if cursor >= haystack_words.len() {
                matched = false;
                break;
            }
            let mut found_at = None;
            for (pos, &cand) in haystack_words
                .iter()
                .enumerate()
                .take(max_pos + 1)
                .skip(cursor)
            {
                if cand == target {
                    found_at = Some(pos);
                    break;
                }
            }
            if let Some(pos) = found_at {
                cursor = pos + 1;
            } else {
                matched = false;
                break;
            }
        }
        if matched {
            return true;
        }
    }
    false
}

fn contains_non_spaced_script(s: &str) -> bool {
    s.chars().any(|c| {
        matches!(
            c,
            '\u{3040}'..='\u{30FF}'
                | '\u{3400}'..='\u{4DBF}'
                | '\u{4E00}'..='\u{9FFF}'
                | '\u{F900}'..='\u{FAFF}'
                | '\u{0E00}'..='\u{0E7F}'
        )
    })
}

pub fn is_candidate_title_match(target_title: &str, candidate_title: Option<&str>) -> bool {
    let Some(candidate) = candidate_title else {
        return true;
    };
    if candidate.trim().is_empty() {
        return true;
    }
    let clean_target = clean_title_for_matching(target_title);
    let clean_candidate = clean_title_for_matching(candidate);
    if clean_target.is_empty() || clean_candidate.is_empty() {
        return true;
    }
    if contains_phrase(&clean_candidate, &clean_target) {
        return true;
    }
    if contains_non_spaced_script(&clean_target)
        && clean_target.chars().count() >= 2
        && clean_candidate.contains(&clean_target)
    {
        return true;
    }
    let target_words: Vec<&str> = clean_target.split_whitespace().collect();
    let cand_words: Vec<&str> = clean_candidate.split_whitespace().collect();
    if target_words.len() >= 2
        && contains_ordered_subsequence_with_max_skips(&cand_words, &target_words, 1)
    {
        return true;
    }
    let folded_target = fold_unicode_for_matching(target_title);
    let folded_candidate = fold_unicode_for_matching(candidate);
    if !folded_target.is_empty() && folded_target != clean_target {
        if contains_phrase(&folded_candidate, &folded_target) {
            return true;
        }
        let ft_words: Vec<&str> = folded_target.split_whitespace().collect();
        let fc_words: Vec<&str> = folded_candidate.split_whitespace().collect();
        if ft_words.len() >= 2
            && contains_ordered_subsequence_with_max_skips(&fc_words, &ft_words, 1)
        {
            return true;
        }
    } else if target_words.len() >= 2 && folded_candidate != clean_candidate {
        let fc_words: Vec<&str> = folded_candidate.split_whitespace().collect();
        if contains_ordered_subsequence_with_max_skips(&fc_words, &target_words, 1) {
            return true;
        }
    }
    false
}

fn artist_split_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)\s+(?:feat\.?|ft\.?|featuring|with|x)\s+|\s*[,&;/]\s*")
            .expect("valid artist split regex")
    })
}

fn split_artist_names(raw: &str) -> Vec<String> {
    let parts: Vec<String> = artist_split_regex()
        .split(raw)
        .map(fold_unicode_for_matching)
        .filter(|p| !p.is_empty())
        .collect();
    if parts.is_empty() {
        let single = fold_unicode_for_matching(raw);
        if single.is_empty() {
            Vec::new()
        } else {
            vec![single]
        }
    } else {
        parts
    }
}

fn strip_channel_suffixes(raw: &str) -> String {
    let folded = fold_unicode_for_matching(raw);
    let mut words: Vec<&str> = folded.split_whitespace().collect();
    while words.len() > 1
        && matches!(
            words.last().copied(),
            Some("topic" | "official" | "vevo" | "music" | "channel")
        )
    {
        words.pop();
    }
    words.join(" ")
}

fn is_candidate_artist_match(
    target_artist: &str,
    candidate_artist: Option<&str>,
    candidate_title: Option<&str>,
) -> bool {
    let artist_parts = split_artist_names(target_artist);
    if artist_parts.is_empty() {
        return true;
    }
    let cand_artist_folded = candidate_artist
        .map(strip_channel_suffixes)
        .unwrap_or_default();
    let cand_title_folded = candidate_title
        .map(fold_unicode_for_matching)
        .unwrap_or_default();
    if cand_artist_folded.is_empty() && cand_title_folded.is_empty() {
        return true;
    }
    let haystack = format!("{cand_artist_folded} {cand_title_folded}")
        .trim()
        .to_string();
    let haystack_words: Vec<&str> = haystack.split_whitespace().collect();
    let haystack_compact: String = haystack_words.concat();

    artist_parts.iter().any(|part| {
        if contains_phrase(&haystack, part) {
            return true;
        }
        let part_words: Vec<&str> = part.split_whitespace().collect();
        let part_compact: String = part_words.concat();
        let part_len = part_compact.chars().count();
        if part_len >= 4 && haystack_compact.contains(&part_compact) {
            return true;
        }
        if part_len >= 5
            && haystack_words.iter().any(|w| {
                let w_len = w.chars().count();
                (w_len >= 5 && part_compact.starts_with(w))
                    || (w_len >= part_len && w.starts_with(&part_compact))
            })
        {
            return true;
        }
        let distinctive: Vec<&str> = part_words
            .into_iter()
            .filter(|w| {
                w.chars().count() >= 4
                    && !matches!(*w, "the" | "and" | "feat" | "with" | "prod" | "band")
            })
            .collect();
        !distinctive.is_empty() && distinctive.iter().all(|dw| haystack_words.contains(dw))
    })
}

fn is_unwanted_variant_title(target_title: &str, candidate_title: Option<&str>) -> bool {
    const UNWANTED_KEYWORDS: &[&str] = &[
        "acoustic",
        "acustica",
        "acustico",
        "cover",
        "remix",
        "slowed",
        "sped up",
        "speed up",
        "nightcore",
        "karaoke",
        "instrumental",
        "strumentale",
        "8d",
        "reaction",
        "reazione",
        "tutorial",
        "parody",
        "parodia",
        "mashup",
        "bootleg",
    ];
    let Some(candidate) = candidate_title else {
        return false;
    };
    let target_folded = fold_unicode_for_matching(target_title);
    let cand_folded = fold_unicode_for_matching(candidate);
    if cand_folded.is_empty() {
        return false;
    }
    UNWANTED_KEYWORDS
        .iter()
        .any(|kw| contains_phrase(&cand_folded, kw) && !contains_phrase(&target_folded, kw))
}

fn is_duration_compatible(target_duration_secs: i32, candidate_duration_secs: Option<i32>) -> bool {
    if target_duration_secs <= 0 {
        return true;
    }
    let Some(cand) = candidate_duration_secs.filter(|&d| d > 0) else {
        return true;
    };
    let tolerance = 45.max((target_duration_secs.saturating_mul(40)) / 100);
    (cand - target_duration_secs).abs() <= tolerance
}

fn parse_duration_from_subtitle(subtitle: &str) -> Option<i32> {
    for part in subtitle.split(['•', '·', '|']) {
        let token = part.trim();
        if !token.contains(':') || !token.bytes().all(|b| b.is_ascii_digit() || b == b':') {
            continue;
        }
        let segments: Vec<i32> = token
            .split(':')
            .filter_map(|s| s.parse::<i32>().ok())
            .collect();
        match segments.as_slice() {
            [m, s] if *m >= 0 && (0..60).contains(s) => {
                return Some(m.saturating_mul(60).saturating_add(*s));
            }
            [h, m, s] if *h >= 0 && (0..60).contains(m) && (0..60).contains(s) => {
                return Some(
                    h.saturating_mul(3600)
                        .saturating_add(m.saturating_mul(60))
                        .saturating_add(*s),
                );
            }
            _ => {}
        }
    }
    None
}

fn join_runs_text(val: Option<&Value>) -> Option<String> {
    let runs = val?.get("runs")?.as_array()?;
    let mut out = String::new();
    for run in runs {
        if let Some(text) = run.get("text").and_then(Value::as_str) {
            out.push_str(text);
        }
    }
    let trimmed = out.trim();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed.to_string())
    }
}

fn is_search_candidate_match(track: &Track, cand: &SearchCandidate) -> bool {
    if !is_candidate_title_match(&track.title, cand.title.as_deref()) {
        return false;
    }
    if is_unwanted_variant_title(&track.title, cand.title.as_deref()) {
        return false;
    }
    if cand.subtitle.is_some()
        && !is_candidate_artist_match(
            &track.artist,
            cand.subtitle.as_deref(),
            cand.title.as_deref(),
        )
    {
        return false;
    }
    is_duration_compatible(track.duration_seconds, cand.duration_seconds)
}

fn score_search_candidate(track: &Track, cand: &SearchCandidate) -> i32 {
    let mut score = 0i32;
    let clean_target = clean_title_for_matching(&track.title);
    if let Some(ref title) = cand.title {
        let clean_cand = clean_title_for_matching(title);
        if !clean_target.is_empty() && contains_phrase(&clean_cand, &clean_target) {
            score += 100;
        }
    }
    if cand.is_top_result {
        score += 60;
    }
    if cand.subtitle.is_some()
        && is_candidate_artist_match(
            &track.artist,
            cand.subtitle.as_deref(),
            cand.title.as_deref(),
        )
    {
        score += 50;
    }
    if track.duration_seconds > 0 {
        if let Some(dur) = cand.duration_seconds.filter(|&d| d > 0) {
            let diff = (dur - track.duration_seconds).abs();
            if diff <= 10 {
                score += 40;
            } else if diff <= 25 {
                score += 20;
            }
        }
    }
    let meta_folded = format!(
        "{} {}",
        cand.subtitle
            .as_deref()
            .map(fold_unicode_for_matching)
            .unwrap_or_default(),
        cand.title
            .as_deref()
            .map(fold_unicode_for_matching)
            .unwrap_or_default()
    );
    if ["vevo", "topic", "official", "song", "brano"]
        .iter()
        .any(|kw| contains_phrase(&meta_folded, kw))
    {
        score += 20;
    }
    if let Some(ref title) = cand.title {
        let title_folded = fold_unicode_for_matching(title);
        if ["lyrics", "lyric", "testo"]
            .iter()
            .any(|kw| contains_phrase(&title_folded, kw))
        {
            score -= 50;
        }
        let target_folded = fold_unicode_for_matching(&track.title);
        if contains_phrase(&title_folded, "live") && !contains_phrase(&target_folded, "live") {
            score -= 120;
        }
    }
    score
}

pub fn is_bot_verification_challenge(status: Option<&str>, reason: Option<&str>) -> bool {
    if !status.is_some_and(|s| s.eq_ignore_ascii_case("LOGIN_REQUIRED")) {
        return false;
    }
    let normalized = reason.unwrap_or_default().to_lowercase();
    normalized.contains("not a bot")
        || normalized.contains("non essere un bot")
        || (normalized.contains("confirm you") && normalized.contains("bot"))
        || (normalized.contains("confermare") && normalized.contains("bot"))
}

fn is_age_restriction_reason(reason: Option<&str>) -> bool {
    let normalized = reason.unwrap_or_default().to_lowercase();
    normalized.contains("confirm your age")
        || normalized.contains("conferma la tua età")
        || normalized.contains("conferma la tua eta")
        || normalized.contains("verify your age")
}

pub fn extract_sapisid_from_cookie(cookie: &str) -> Option<String> {
    let mut secure_3p = None;
    let mut plain = None;
    let mut secure_1p = None;

    for part in cookie.split(';') {
        let Some((k, v)) = part.split_once('=') else {
            continue;
        };
        let key = k.trim();
        let val = v.trim();
        if val.is_empty() {
            continue;
        }
        match key {
            "__Secure-3PAPISID" if secure_3p.is_none() => secure_3p = Some(val.to_string()),
            "SAPISID" if plain.is_none() => plain = Some(val.to_string()),
            "__Secure-1PAPISID" if secure_1p.is_none() => secure_1p = Some(val.to_string()),
            _ => {}
        }
    }

    secure_3p.or(plain).or(secure_1p)
}

pub fn compute_sapisidhash(sapisid: &str, origin: &str, unix_secs: u64) -> String {
    let input = format!("{unix_secs} {sapisid} {origin}");
    let digest = Sha1::digest(input.as_bytes());
    let mut hex = String::with_capacity(40);
    for byte in digest {
        let _ = write!(&mut hex, "{byte:02x}");
    }
    format!("SAPISIDHASH {unix_secs}_{hex}")
}

pub fn parse_url_expire_unix_secs(url: &str) -> Option<u64> {
    let caps = expire_param_regex()
        .captures(url)
        .or_else(|| expire_segment_regex().captures(url))?;
    caps.get(1)?.as_str().parse::<u64>().ok()
}

pub fn is_expired_signed_url(url: &str, now_unix_secs: u64) -> bool {
    match parse_url_expire_unix_secs(url) {
        Some(expire_secs) => {
            now_unix_secs >= expire_secs.saturating_sub(SIGNED_URL_EXPIRE_MARGIN_SECS)
        }
        None => false,
    }
}

fn is_public_ipv4(ip: Ipv4Addr) -> bool {
    let octets = ip.octets();
    let is_this_network = octets[0] == 0;
    let is_cgnat = octets[0] == 100 && (octets[1] & 0xc0) == 64;
    let is_ietf_protocol = octets[0] == 192 && octets[1] == 0 && octets[2] == 0;
    let is_benchmarking = octets[0] == 198 && (octets[1] == 18 || octets[1] == 19);
    let is_reserved_class_e = octets[0] >= 240;
    !(ip.is_unspecified()
        || ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        || ip.is_broadcast()
        || ip.is_multicast()
        || ip.is_documentation()
        || is_this_network
        || is_cgnat
        || is_ietf_protocol
        || is_benchmarking
        || is_reserved_class_e)
}

fn is_public_ipv6(ip: Ipv6Addr) -> bool {
    if let Some(mapped) = ip.to_ipv4_mapped() {
        return is_public_ipv4(mapped);
    }
    let segments = ip.segments();
    let is_nat64 = segments[0] == 0x0064 && segments[1] == 0xff9b && segments[2..6] == [0, 0, 0, 0];
    let is_nat64_local = segments[0] == 0x0064 && segments[1] == 0xff9b && segments[2] == 0x0001;
    let is_siit = segments[0..4] == [0, 0, 0, 0] && segments[4] == 0xffff && segments[5] == 0;
    let is_6to4 = segments[0] == 0x2002;
    let is_documentation = segments[0] == 0x2001 && segments[1] == 0x0db8;
    let is_discard_only = segments[0] == 0x0100 && segments[1..4] == [0, 0, 0];
    if is_nat64 || is_nat64_local || is_siit || is_6to4 || is_documentation || is_discard_only {
        return false;
    }
    if segments[..6] == [0, 0, 0, 0, 0, 0] && !ip.is_unspecified() && !ip.is_loopback() {
        let embedded = Ipv4Addr::new(
            (segments[6] >> 8) as u8,
            segments[6] as u8,
            (segments[7] >> 8) as u8,
            segments[7] as u8,
        );
        return is_public_ipv4(embedded);
    }
    let seg0 = segments[0];
    let is_unique_local = (seg0 & 0xfe00) == 0xfc00;
    let is_link_local = (seg0 & 0xffc0) == 0xfe80;
    let is_site_local = (seg0 & 0xffc0) == 0xfec0;
    !(ip.is_unspecified()
        || ip.is_loopback()
        || ip.is_multicast()
        || is_unique_local
        || is_link_local
        || is_site_local)
}

pub fn is_public_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_public_ipv4(v4),
        IpAddr::V6(v6) => is_public_ipv6(v6),
    }
}

fn validate_resolved_addrs(
    addrs: Vec<SocketAddr>,
    allow_insecure_for_tests: bool,
) -> std::io::Result<Vec<SocketAddr>> {
    if addrs.is_empty() {
        return Err(std::io::Error::new(
            std::io::ErrorKind::AddrNotAvailable,
            "DNS resolution returned no addresses",
        ));
    }
    if !allow_insecure_for_tests && addrs.iter().any(|addr| !is_public_ip(addr.ip())) {
        return Err(std::io::Error::new(
            std::io::ErrorKind::PermissionDenied,
            "DNS resolution blocked non-public IP",
        ));
    }
    Ok(addrs)
}

async fn resolve_host_blocking(host: String) -> std::io::Result<Vec<SocketAddr>> {
    tokio::task::spawn_blocking(move || {
        (host.as_str(), 0u16)
            .to_socket_addrs()
            .map(|iter| iter.collect::<Vec<_>>())
    })
    .await
    .map_err(|e| std::io::Error::other(format!("DNS resolver task failed: {e}")))?
}

#[cfg(test)]
type DnsLookupFn = Arc<dyn Fn(&str) -> std::io::Result<Vec<SocketAddr>> + Send + Sync>;

pub struct PublicIpDnsResolver {
    allow_insecure_for_tests: bool,
    #[cfg(test)]
    test_lookup: Option<DnsLookupFn>,
}

impl PublicIpDnsResolver {
    pub fn new(allow_insecure_for_tests: bool) -> Self {
        Self {
            allow_insecure_for_tests,
            #[cfg(test)]
            test_lookup: None,
        }
    }

    #[cfg(test)]
    pub(crate) fn with_static_lookup<F>(allow_insecure_for_tests: bool, lookup: F) -> Self
    where
        F: Fn(&str) -> std::io::Result<Vec<SocketAddr>> + Send + Sync + 'static,
    {
        Self {
            allow_insecure_for_tests,
            test_lookup: Some(Arc::new(lookup)),
        }
    }
}

impl Resolve for PublicIpDnsResolver {
    fn resolve(&self, name: Name) -> Resolving {
        let host = name.as_str().to_string();
        let allow_insecure = self.allow_insecure_for_tests;
        #[cfg(test)]
        let test_lookup = self.test_lookup.clone();
        Box::pin(async move {
            #[cfg(test)]
            let addrs = if let Some(lookup) = test_lookup {
                lookup(&host)?
            } else {
                resolve_host_blocking(host).await?
            };
            #[cfg(not(test))]
            let addrs = resolve_host_blocking(host).await?;
            let validated = validate_resolved_addrs(addrs, allow_insecure)?;
            Ok(Box::new(validated.into_iter()) as Addrs)
        })
    }
}

pub fn validate_public_https_host(raw_url: &str, allow_insecure_for_tests: bool) -> Option<String> {
    let parsed = Url::parse(raw_url.trim()).ok()?;
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return None;
    }
    let scheme = parsed.scheme();
    if allow_insecure_for_tests {
        if scheme != "https" && scheme != "http" {
            return None;
        }
    } else if scheme != "https" {
        return None;
    }

    let host_str = parsed.host_str()?;
    if host_str.is_empty() {
        return None;
    }

    if !allow_insecure_for_tests {
        let lower = host_str.to_ascii_lowercase();
        let trimmed_host = lower.trim_end_matches('.');
        if trimmed_host == "localhost"
            || trimmed_host.ends_with(".localhost")
            || trimmed_host.ends_with(".local")
            || trimmed_host.ends_with(".internal")
        {
            return None;
        }

        let ip_candidate = trimmed_host
            .strip_prefix('[')
            .and_then(|s| s.strip_suffix(']'))
            .unwrap_or(trimmed_host);
        if let Ok(ip) = ip_candidate.parse::<IpAddr>() {
            if !is_public_ip(ip) {
                return None;
            }
        }
    }

    let default_port = if scheme == "https" { 443 } else { 80 };
    match parsed.port() {
        Some(port) if port != default_port => Some(format!("{scheme}://{host_str}:{port}")),
        _ => Some(format!("{scheme}://{host_str}")),
    }
}

pub(crate) fn validate_base_url_keeping_path(
    raw_url: &str,
    allow_insecure_for_tests: bool,
) -> Option<String> {
    let origin = validate_public_https_host(raw_url, allow_insecure_for_tests)?;
    let parsed = Url::parse(raw_url.trim()).ok()?;
    let path = parsed.path().trim_end_matches('/');
    if path.is_empty() || path == "/" {
        Some(origin)
    } else {
        Some(format!("{origin}{path}"))
    }
}

pub(crate) async fn read_bounded_text(
    mut resp: reqwest::Response,
    max_bytes: usize,
) -> Result<String, String> {
    if let Some(len) = resp.content_length() {
        if len > max_bytes as u64 {
            return Err(format!(
                "response body exceeds limit ({len} > {max_bytes} bytes)"
            ));
        }
    }
    let mut buf = Vec::new();
    while let Some(chunk) = resp.chunk().await.map_err(|e| e.to_string())? {
        if buf.len().saturating_add(chunk.len()) > max_bytes {
            return Err(format!("response body exceeds limit ({max_bytes} bytes)"));
        }
        buf.extend_from_slice(&chunk);
    }
    String::from_utf8(buf).map_err(|e| e.to_string())
}

pub(crate) fn check_redirect_target(
    next_url: &str,
    previous_len: usize,
    allow_insecure_for_tests: bool,
) -> Result<(), &'static str> {
    if previous_len >= MAX_REDIRECT_HOPS {
        return Err("too many redirects");
    }
    if validate_public_https_host(next_url, allow_insecure_for_tests).is_none() {
        return Err("redirect target blocked");
    }
    Ok(())
}

fn extract_client_name_from_stream_url(url: &str) -> Option<String> {
    stream_url_client_regex()
        .captures(url)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_ascii_uppercase())
}

fn now_unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

fn stream_cache_ttl(url: &str) -> Duration {
    if url.to_ascii_lowercase().contains("googlevideo.com") {
        DIRECT_STREAM_CACHE_TTL
    } else {
        GENERAL_STREAM_CACHE_TTL
    }
}

fn track_cache_key(track: &Track) -> String {
    let id = track.id.trim();
    if !id.is_empty() {
        id.to_string()
    } else {
        format!("{} {}", track.title.trim(), track.artist.trim())
            .trim()
            .to_lowercase()
    }
}

#[derive(Debug, Clone)]
struct SearchCandidate {
    video_id: String,
    title: Option<String>,
    subtitle: Option<String>,
    duration_seconds: Option<i32>,
    is_top_result: bool,
}

#[derive(Debug, Clone)]
struct ParsedAudioFormat {
    url: String,
    itag: i32,
    bitrate: u64,
    title: Option<String>,
    author: Option<String>,
    duration_seconds: Option<i32>,
    loudness_db: Option<f32>,
    client_name: String,
}

enum PlayerStreamAttempt {
    Success(ParsedAudioFormat),
    Unplayable,
    NetworkError(String),
    BotChallenge(String),
    AuthExpired(String),
}

struct CachedStreamEntry {
    result: StreamResult,
    cached_at: Instant,
}

struct BoundedMap<V> {
    map: HashMap<String, V>,
    order: VecDeque<String>,
    max_entries: usize,
}

impl<V> BoundedMap<V> {
    fn new(max_entries: usize) -> Self {
        Self {
            map: HashMap::new(),
            order: VecDeque::new(),
            max_entries,
        }
    }

    fn get(&self, key: &str) -> Option<&V> {
        self.map.get(key)
    }

    fn insert(&mut self, key: String, value: V) {
        if !self.map.contains_key(&key) {
            if self.map.len() >= self.max_entries {
                if let Some(oldest) = self.order.pop_front() {
                    self.map.remove(&oldest);
                }
            }
            self.order.push_back(key.clone());
        }
        self.map.insert(key, value);
    }

    fn remove(&mut self, key: &str) -> Option<V> {
        let removed = self.map.remove(key);
        if removed.is_some() {
            self.order.retain(|k| k != key);
        }
        removed
    }

    fn clear(&mut self) {
        self.map.clear();
        self.order.clear();
    }
}

struct AuthState {
    credentials: Option<YouTubeAuthCredentials>,
    auth_expired: bool,
    generation: u64,
}

struct ResolverState {
    query_to_video_id: BoundedMap<String>,
    track_id_to_query_key: BoundedMap<String>,
    stream_cache: BoundedMap<CachedStreamEntry>,
    last_resolved_client_by_track_id: BoundedMap<String>,
    failed_client_until: HashMap<String, Instant>,
    last_bot_check_at: Option<Instant>,
    cached_visitor_data: Option<(String, Instant)>,
    remote_client_profiles: Option<Vec<ClientProfile>>,
    remote_config_next_refresh_at: Option<Instant>,
    cached_audius_host: Option<(String, Instant)>,
}

impl ResolverState {
    fn new() -> Self {
        Self {
            query_to_video_id: BoundedMap::new(MAX_CACHE_ENTRIES),
            track_id_to_query_key: BoundedMap::new(MAX_CACHE_ENTRIES),
            stream_cache: BoundedMap::new(MAX_CACHE_ENTRIES),
            last_resolved_client_by_track_id: BoundedMap::new(MAX_CACHE_ENTRIES),
            failed_client_until: HashMap::new(),
            last_bot_check_at: None,
            cached_visitor_data: None,
            remote_client_profiles: None,
            remote_config_next_refresh_at: None,
            cached_audius_host: None,
        }
    }
}

fn find_candidates_recursive(
    elem: &Value,
    results: &mut Vec<SearchCandidate>,
    seen_ids: &mut HashSet<String>,
    max_count: usize,
) {
    if results.len() >= max_count {
        return;
    }
    match elem {
        Value::Object(obj) => {
            if let Some(card) = obj.get("musicCardShelfRenderer").and_then(Value::as_object) {
                let mut vid = card
                    .get("onTap")
                    .and_then(|v| v.get("watchEndpoint"))
                    .and_then(|v| v.get("videoId"))
                    .and_then(Value::as_str);
                if vid.map(str::trim).unwrap_or("").is_empty() {
                    vid = card
                        .get("title")
                        .and_then(|t| t.get("runs"))
                        .and_then(Value::as_array)
                        .and_then(|runs| {
                            runs.iter().find_map(|r| {
                                r.get("navigationEndpoint")
                                    .and_then(|ne| ne.get("watchEndpoint"))
                                    .and_then(|we| we.get("videoId"))
                                    .and_then(Value::as_str)
                            })
                        });
                }
                if vid.map(str::trim).unwrap_or("").is_empty() {
                    vid = card
                        .get("buttons")
                        .and_then(Value::as_array)
                        .and_then(|btns| {
                            btns.iter().find_map(|b| {
                                b.get("buttonRenderer")
                                    .and_then(|br| br.get("command"))
                                    .and_then(|cmd| cmd.get("watchEndpoint"))
                                    .and_then(|we| we.get("videoId"))
                                    .and_then(Value::as_str)
                            })
                        });
                }
                let title = join_runs_text(card.get("title"));
                let subtitle = join_runs_text(card.get("subtitle"));
                let duration_seconds = subtitle.as_deref().and_then(parse_duration_from_subtitle);
                if let Some(vid_str) = vid.map(str::trim) {
                    if video_id_regex().is_match(vid_str)
                        && !vid_str.bytes().all(|b| b.is_ascii_digit())
                        && seen_ids.insert(vid_str.to_string())
                    {
                        results.push(SearchCandidate {
                            video_id: vid_str.to_string(),
                            title,
                            subtitle,
                            duration_seconds,
                            is_top_result: true,
                        });
                        if results.len() >= max_count {
                            return;
                        }
                    }
                }
            }
            if let Some(item) = obj
                .get("musicResponsiveListItemRenderer")
                .and_then(Value::as_object)
            {
                let mut vid = item
                    .get("playlistItemData")
                    .and_then(|v| v.get("videoId"))
                    .and_then(Value::as_str);
                if vid.map(str::trim).unwrap_or("").is_empty() {
                    vid = item
                        .get("overlay")
                        .and_then(|v| v.get("musicItemThumbnailOverlayRenderer"))
                        .and_then(|v| v.get("content"))
                        .and_then(|v| v.get("musicPlayButtonRenderer"))
                        .and_then(|v| v.get("playNavigationEndpoint"))
                        .and_then(|v| v.get("watchEndpoint"))
                        .and_then(|v| v.get("videoId"))
                        .and_then(Value::as_str);
                }
                if vid.map(str::trim).unwrap_or("").is_empty() {
                    vid = item
                        .get("navigationEndpoint")
                        .and_then(|v| v.get("watchEndpoint"))
                        .and_then(|v| v.get("videoId"))
                        .and_then(Value::as_str);
                }

                let flex_cols = item.get("flexColumns").and_then(Value::as_array);
                let title = flex_cols
                    .and_then(|cols| cols.first())
                    .and_then(|c| c.get("musicResponsiveListItemFlexColumnRenderer"))
                    .and_then(|c| join_runs_text(c.get("text")));
                let subtitle = flex_cols
                    .and_then(|cols| cols.get(1))
                    .and_then(|c| c.get("musicResponsiveListItemFlexColumnRenderer"))
                    .and_then(|c| join_runs_text(c.get("text")));
                let duration_seconds = subtitle
                    .as_deref()
                    .and_then(parse_duration_from_subtitle)
                    .or_else(|| {
                        flex_cols.and_then(|cols| {
                            cols.iter().skip(2).find_map(|c| {
                                c.get("musicResponsiveListItemFlexColumnRenderer")
                                    .and_then(|r| join_runs_text(r.get("text")))
                                    .and_then(|s| parse_duration_from_subtitle(&s))
                            })
                        })
                    });

                if let Some(vid_str) = vid.map(str::trim) {
                    if video_id_regex().is_match(vid_str)
                        && !vid_str.bytes().all(|b| b.is_ascii_digit())
                        && seen_ids.insert(vid_str.to_string())
                    {
                        results.push(SearchCandidate {
                            video_id: vid_str.to_string(),
                            title,
                            subtitle,
                            duration_seconds,
                            is_top_result: false,
                        });
                        if results.len() >= max_count {
                            return;
                        }
                    }
                }
            }
            if let Some(vid_str) = obj
                .get("watchEndpoint")
                .and_then(|v| v.get("videoId"))
                .and_then(Value::as_str)
                .map(str::trim)
            {
                if video_id_regex().is_match(vid_str)
                    && !vid_str.bytes().all(|b| b.is_ascii_digit())
                    && seen_ids.insert(vid_str.to_string())
                {
                    results.push(SearchCandidate {
                        video_id: vid_str.to_string(),
                        title: None,
                        subtitle: None,
                        duration_seconds: None,
                        is_top_result: false,
                    });
                    if results.len() >= max_count {
                        return;
                    }
                }
            }
            for child in obj.values() {
                find_candidates_recursive(child, results, seen_ids, max_count);
                if results.len() >= max_count {
                    return;
                }
            }
        }
        Value::Array(arr) => {
            for child in arr {
                find_candidates_recursive(child, results, seen_ids, max_count);
                if results.len() >= max_count {
                    return;
                }
            }
        }
        _ => {}
    }
}

fn extract_candidates_from_search_response(
    json_str: &str,
    max_count: usize,
) -> Vec<SearchCandidate> {
    let mut results = Vec::new();
    let mut seen_ids = HashSet::new();
    if let Ok(root) = serde_json::from_str::<Value>(json_str) {
        find_candidates_recursive(&root, &mut results, &mut seen_ids, max_count);
        if !results.is_empty() {
            return results;
        }
    }
    for caps in fallback_video_id_regex().captures_iter(json_str) {
        let Some(m) = caps.get(1) else {
            continue;
        };
        let vid = m.as_str();
        if !vid.bytes().all(|b| b.is_ascii_digit()) && seen_ids.insert(vid.to_string()) {
            results.push(SearchCandidate {
                video_id: vid.to_string(),
                title: None,
                subtitle: None,
                duration_seconds: None,
                is_top_result: false,
            });
            if results.len() >= max_count {
                break;
            }
        }
    }
    results
}

fn is_ciphered_or_otf(format_obj: &serde_json::Map<String, Value>) -> bool {
    if format_obj.contains_key("signatureCipher")
        || format_obj.contains_key("cipher")
        || format_obj.contains_key("signature_cipher")
    {
        return true;
    }
    if format_obj.contains_key("targetDurationSec") {
        return true;
    }
    format_obj
        .get("type")
        .and_then(Value::as_str)
        .is_some_and(|t| t.eq_ignore_ascii_case("FORMAT_STREAM_TYPE_OTF"))
}

fn default_audio_bitrate(itag: i32) -> u64 {
    match itag {
        141 => 256_000,
        251 => 160_000,
        140 => 128_000,
        250 => 70_000,
        249 => 50_000,
        139 => 48_000,
        18 => 128_000,
        _ => 0,
    }
}

fn select_audio_stream(
    root: &Value,
    allow_insecure_for_tests: bool,
    quality: AudioQualityPreference,
) -> Option<ParsedAudioFormat> {
    let status = root
        .get("playabilityStatus")
        .and_then(|ps| ps.get("status"))
        .and_then(Value::as_str);
    if let Some(st) = status {
        if st != "OK" {
            return None;
        }
    }

    let streaming_data = root.get("streamingData")?;
    let video_details = root.get("videoDetails");
    let video_title = video_details
        .and_then(|vd| vd.get("title"))
        .and_then(Value::as_str)
        .map(str::to_string);
    let video_author = video_details
        .and_then(|vd| vd.get("author"))
        .and_then(Value::as_str)
        .map(str::to_string);
    let video_duration_seconds = video_details
        .and_then(|vd| vd.get("lengthSeconds"))
        .and_then(|v| {
            v.as_i64()
                .or_else(|| v.as_str().and_then(|s| s.trim().parse::<i64>().ok()))
        })
        .and_then(|d| i32::try_from(d).ok())
        .filter(|&d| d > 0);
    let loudness_db = root
        .get("playerConfig")
        .and_then(|pc| pc.get("audioConfig"))
        .and_then(|ac| ac.get("loudnessDb"))
        .and_then(Value::as_f64)
        .filter(|v| v.is_finite())
        .map(|v| v as f32);

    let mut adaptive_audio: Vec<ParsedAudioFormat> = Vec::new();
    let mut format_18: Option<ParsedAudioFormat> = None;

    if let Some(adaptive) = streaming_data
        .get("adaptiveFormats")
        .and_then(Value::as_array)
    {
        for elem in adaptive {
            let Some(obj) = elem.as_object() else {
                continue;
            };
            let Some(itag) = obj.get("itag").and_then(Value::as_i64).map(|v| v as i32) else {
                continue;
            };
            if is_ciphered_or_otf(obj) {
                continue;
            }
            let is_audio_mime = obj
                .get("mimeType")
                .and_then(Value::as_str)
                .is_some_and(|mime| mime.to_ascii_lowercase().starts_with("audio/"));
            let known_audio_itag = matches!(itag, 141 | 251 | 140 | 250 | 249 | 139);
            if !is_audio_mime && !known_audio_itag {
                continue;
            }
            if obj.get("mimeType").is_some() && !is_audio_mime {
                continue;
            }
            let Some(url) = non_empty_trimmed(obj.get("url")) else {
                continue;
            };
            if validate_public_https_host(&url, allow_insecure_for_tests).is_none() {
                continue;
            }
            let raw_bitrate = obj.get("bitrate").and_then(Value::as_u64).unwrap_or(0);
            let bitrate = if raw_bitrate > 0 {
                raw_bitrate
            } else {
                default_audio_bitrate(itag)
            };
            if bitrate == 0 {
                continue;
            }
            adaptive_audio.push(ParsedAudioFormat {
                url,
                itag,
                bitrate,
                title: video_title.clone(),
                author: video_author.clone(),
                duration_seconds: video_duration_seconds,
                loudness_db,
                client_name: String::new(),
            });
        }
    }

    if let Some(formats) = streaming_data.get("formats").and_then(Value::as_array) {
        for elem in formats {
            let Some(obj) = elem.as_object() else {
                continue;
            };
            let Some(itag) = obj.get("itag").and_then(Value::as_i64).map(|v| v as i32) else {
                continue;
            };
            if itag != 18 || is_ciphered_or_otf(obj) {
                continue;
            }
            let Some(url) = non_empty_trimmed(obj.get("url")) else {
                continue;
            };
            if validate_public_https_host(&url, allow_insecure_for_tests).is_none() {
                continue;
            }
            let raw_bitrate = obj
                .get("audioBitrate")
                .or_else(|| obj.get("bitrate"))
                .and_then(Value::as_u64)
                .unwrap_or(0);
            format_18 = Some(ParsedAudioFormat {
                url,
                itag: 18,
                bitrate: if raw_bitrate > 0 {
                    raw_bitrate
                } else {
                    128_000
                },
                title: video_title.clone(),
                author: video_author.clone(),
                duration_seconds: video_duration_seconds,
                loudness_db,
                client_name: String::new(),
            });
        }
    }

    let find_itag = |target: i32| -> Option<ParsedAudioFormat> {
        adaptive_audio
            .iter()
            .filter(|f| f.itag == target)
            .max_by_key(|f| f.bitrate)
            .cloned()
    };

    match quality {
        AudioQualityPreference::Auto => find_itag(140)
            .or_else(|| find_itag(251))
            .or_else(|| find_itag(141))
            .or(format_18)
            .or_else(|| adaptive_audio.into_iter().max_by_key(|f| f.bitrate)),
        AudioQualityPreference::High => adaptive_audio
            .into_iter()
            .max_by_key(|f| {
                let tie = match f.itag {
                    141 => 3,
                    251 => 2,
                    140 => 1,
                    _ => 0,
                };
                (f.bitrate, tie)
            })
            .or(format_18),
        AudioQualityPreference::Medium => find_itag(250)
            .or_else(|| find_itag(249))
            .or_else(|| find_itag(139))
            .or_else(|| find_itag(140))
            .or(format_18)
            .or_else(|| find_itag(251))
            .or_else(|| adaptive_audio.into_iter().min_by_key(|f| f.bitrate)),
    }
}

pub(crate) fn parse_piped_stream_url_for_quality(
    json: &str,
    allow_insecure_for_tests: bool,
    quality: AudioQualityPreference,
) -> Option<(String, u64)> {
    let root = serde_json::from_str::<Value>(json).ok()?;
    let streams = root.get("audioStreams")?.as_array()?;
    let mut candidates: Vec<(String, u64)> = Vec::new();
    for item in streams {
        let Some(url) = non_empty_trimmed(item.get("url")) else {
            continue;
        };
        if validate_public_https_host(&url, allow_insecure_for_tests).is_none() {
            continue;
        }
        let bitrate = item.get("bitrate").and_then(Value::as_u64).unwrap_or(0);
        candidates.push((url, bitrate));
    }
    if candidates.is_empty() {
        return None;
    }

    match quality {
        AudioQualityPreference::Auto | AudioQualityPreference::High => {
            candidates.into_iter().max_by_key(|(_, b)| *b)
        }
        AudioQualityPreference::Medium => candidates
            .iter()
            .filter(|(_, b)| *b > 0 && *b <= 96_000)
            .max_by_key(|(_, b)| *b)
            .cloned()
            .or_else(|| {
                candidates
                    .iter()
                    .filter(|(_, b)| *b > 0)
                    .min_by_key(|(_, b)| *b)
                    .cloned()
            })
            .or_else(|| candidates.into_iter().min_by_key(|(_, b)| *b)),
    }
}

#[cfg(test)]
pub(crate) fn parse_piped_stream_url(
    json: &str,
    allow_insecure_for_tests: bool,
) -> Option<(String, u64)> {
    parse_piped_stream_url_for_quality(json, allow_insecure_for_tests, AudioQualityPreference::Auto)
}

fn is_safe_audius_track_id(track_id: &str) -> bool {
    !track_id.is_empty()
        && track_id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn extract_piped_video_id(item_url: &str) -> Option<&str> {
    let trimmed = item_url.trim();
    let candidate = trimmed.strip_prefix("/watch?v=").unwrap_or(trimmed).trim();
    if video_id_regex().is_match(candidate) && !candidate.bytes().all(|b| b.is_ascii_digit()) {
        Some(candidate)
    } else {
        None
    }
}

pub(crate) fn parse_audius_stream_url(
    host: &str,
    json: &str,
    target_title: &str,
    target_artist: &str,
    allow_insecure_for_tests: bool,
) -> Option<String> {
    let validated_host = validate_base_url_keeping_path(host, allow_insecure_for_tests)?;
    let root = serde_json::from_str::<Value>(json).ok()?;
    let data = root.get("data")?.as_array()?;
    let title_lower = target_title.trim().to_lowercase();
    let artist_lower = target_artist.trim().to_lowercase();
    let target_wants_variant = title_lower.contains("remix")
        || title_lower.contains("cover")
        || title_lower.contains("mashup");

    for item in data {
        let raw_title = item
            .get("title")
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim();
        if !target_title.trim().is_empty()
            && (raw_title.is_empty() || !is_candidate_title_match(target_title, Some(raw_title)))
        {
            continue;
        }
        let track_title = raw_title.to_lowercase();
        let user_name = item
            .get("user")
            .and_then(|u| u.get("name"))
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_lowercase();
        let Some(track_id) = non_empty_trimmed(item.get("id")) else {
            continue;
        };
        if !is_safe_audius_track_id(&track_id) {
            continue;
        }

        let is_unwanted_remix = (track_title.contains("remix")
            || track_title.contains("cover")
            || track_title.contains("mashup")
            || track_title.contains("bootleg")
            || track_title.contains("flip"))
            && !target_wants_variant;

        if !is_unwanted_remix
            && !user_name.is_empty()
            && !artist_lower.is_empty()
            && (user_name.contains(&artist_lower) || artist_lower.contains(&user_name))
        {
            let stream_url =
                format!("{validated_host}/v1/tracks/{track_id}/stream?app_name=sonora_android");
            if validate_public_https_host(&stream_url, allow_insecure_for_tests).is_some() {
                return Some(stream_url);
            }
        }
    }
    None
}

pub struct StreamResolver {
    config: StreamConfig,
    client: Client,
    diagnostics: Arc<DiagnosticsBuffer>,
    auth: RwLock<AuthState>,
    state: Mutex<ResolverState>,
}

impl StreamResolver {
    pub fn new(mut config: StreamConfig, diagnostics: Arc<DiagnosticsBuffer>) -> StaveResult<Self> {
        let allow_insecure = config.allow_insecure_endpoints_for_tests;
        for (field_name, field_value) in [
            ("player_url", &mut config.player_url),
            ("search_url", &mut config.search_url),
            ("visitor_data_url", &mut config.visitor_data_url),
        ] {
            let trimmed = field_value.trim().to_string();
            if validate_public_https_host(&trimmed, allow_insecure).is_none() {
                return Err(StaveError::InvalidInput(format!("invalid {field_name}")));
            }
            *field_value = trimmed;
        }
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
            client,
            diagnostics,
            auth: RwLock::new(AuthState {
                credentials: None,
                auth_expired: false,
                generation: 0,
            }),
            state: Mutex::new(ResolverState::new()),
        })
    }

    pub fn with_defaults(diagnostics: Arc<DiagnosticsBuffer>) -> StaveResult<Self> {
        Self::new(StreamConfig::default(), diagnostics)
    }

    pub fn set_youtube_auth(&self, credentials: YouTubeAuthCredentials) -> StaveResult<()> {
        let cookie = credentials.cookie.trim().to_string();
        if cookie.is_empty() {
            return Err(StaveError::InvalidInput(
                "YouTube auth cookie cannot be empty".to_string(),
            ));
        }
        let sapisid = if credentials.sapisid.trim().is_empty() {
            extract_sapisid_from_cookie(&cookie).ok_or_else(|| {
                StaveError::InvalidInput("YouTube auth cookie missing SAPISID".to_string())
            })?
        } else {
            credentials.sapisid.trim().to_string()
        };
        let authuser = if credentials.authuser.trim().is_empty() {
            "0".to_string()
        } else {
            credentials.authuser.trim().to_string()
        };

        {
            let mut guard = self.auth.write().unwrap_or_else(|e| e.into_inner());
            guard.credentials = Some(YouTubeAuthCredentials {
                cookie,
                sapisid,
                authuser,
            });
            guard.auth_expired = false;
            guard.generation = guard.generation.wrapping_add(1);
        }
        {
            let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            state.stream_cache.clear();
        }
        self.diagnostics
            .log("stream_auth", "YouTube auth credentials configured");
        Ok(())
    }

    pub fn clear_youtube_auth(&self) {
        {
            let mut guard = self.auth.write().unwrap_or_else(|e| e.into_inner());
            guard.credentials = None;
            guard.auth_expired = false;
            guard.generation = guard.generation.wrapping_add(1);
        }
        {
            let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            state.stream_cache.clear();
        }
        self.diagnostics
            .log("stream_auth", "YouTube auth credentials cleared");
    }

    pub fn youtube_auth_status(&self) -> YouTubeAuthStatus {
        let guard = self.auth.read().unwrap_or_else(|e| e.into_inner());
        YouTubeAuthStatus {
            is_authenticated: guard.credentials.is_some(),
            auth_expired: guard.auth_expired,
        }
    }

    fn active_auth_credentials(&self) -> Option<(YouTubeAuthCredentials, u64)> {
        let guard = self.auth.read().unwrap_or_else(|e| e.into_inner());
        if guard.auth_expired {
            None
        } else {
            guard.credentials.clone().map(|c| (c, guard.generation))
        }
    }

    fn mark_auth_expired(&self, expected_generation: u64, reason: &str) -> bool {
        let mut guard = self.auth.write().unwrap_or_else(|e| e.into_inner());
        let marked = if guard.credentials.is_some() && guard.generation == expected_generation {
            guard.auth_expired = true;
            true
        } else {
            false
        };
        drop(guard);
        if marked {
            self.diagnostics.log(
                "stream_auth",
                &format!("YouTube auth expired ({reason}); retrying anonymously"),
            );
        } else {
            self.diagnostics.log(
                "stream_auth",
                &format!(
                    "Ignoring stale YouTube auth expiry ({reason}); credentials changed in-flight"
                ),
            );
        }
        marked
    }

    pub fn is_recently_bot_challenged(&self) -> bool {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard
            .last_bot_check_at
            .is_some_and(|ts| ts.elapsed() < self.config.bot_cooldown)
    }

    fn record_bot_challenge(&self, client_name: &str, video_id: &str) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.last_bot_check_at = Some(Instant::now());
        drop(guard);
        self.diagnostics.log(
            "client_stream",
            &format!(
                "YouTube bot verification challenge on {client_name} (vid={video_id}); stopping YouTube retries"
            ),
        );
    }

    pub fn report_stream_failure(
        &self,
        track_id: Option<&str>,
        failed_url: Option<&str>,
    ) -> Option<String> {
        let from_url = failed_url.and_then(extract_client_name_from_stream_url);
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let resolved = from_url.or_else(|| {
            track_id
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .and_then(|id| guard.last_resolved_client_by_track_id.get(id).cloned())
        })?;
        let normalized = resolved.trim().to_ascii_uppercase();
        if normalized.is_empty() {
            return None;
        }
        let now = Instant::now();
        guard.failed_client_until.retain(|_, until| *until > now);
        guard
            .failed_client_until
            .insert(normalized.clone(), now + self.config.client_cooldown);
        drop(guard);
        self.diagnostics.log(
            "client_stream",
            &format!(
                "Client {normalized} placed in cooldown ({}s) after stream failure",
                self.config.client_cooldown.as_secs()
            ),
        );
        Some(normalized)
    }

    pub fn last_resolved_client_for_track(&self, track_id: &str) -> Option<String> {
        let key = track_id.trim();
        if key.is_empty() {
            return None;
        }
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.last_resolved_client_by_track_id.get(key).cloned()
    }

    pub fn invalidate_track_cache(&self, track_id: &str) {
        let key = track_id.trim();
        if key.is_empty() {
            return;
        }
        let key_lower = key.to_lowercase();
        let remove_stream_variants = |guard: &mut ResolverState, base: &str| {
            guard.stream_cache.remove(base);
            for q in [
                AudioQualityPreference::Auto,
                AudioQualityPreference::High,
                AudioQualityPreference::Medium,
            ] {
                guard
                    .stream_cache
                    .remove(&format!("{base}::{}", q.as_cache_tag()));
            }
        };
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        remove_stream_variants(&mut guard, key);
        if key_lower != key {
            remove_stream_variants(&mut guard, &key_lower);
        }
        guard.query_to_video_id.remove(&key_lower);
        guard.last_resolved_client_by_track_id.remove(key);
        if let Some(qkey) = guard.track_id_to_query_key.remove(key) {
            guard.query_to_video_id.remove(&qkey);
            remove_stream_variants(&mut guard, &qkey);
        }
    }

    pub fn clear_cache(&self) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.query_to_video_id.clear();
        guard.track_id_to_query_key.clear();
        guard.stream_cache.clear();
        guard.last_resolved_client_by_track_id.clear();
        guard.failed_client_until.clear();
        guard.last_bot_check_at = None;
        guard.cached_visitor_data = None;
        guard.remote_client_profiles = None;
        guard.remote_config_next_refresh_at = None;
        guard.cached_audius_host = None;
    }

    pub fn client_user_agent_for(&self, client_name: &str) -> Option<String> {
        let target = client_name.trim();
        if target.is_empty() {
            return None;
        }
        let remote_match = {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            guard.remote_client_profiles.as_ref().and_then(|profiles| {
                profiles
                    .iter()
                    .find(|p| p.client_name.eq_ignore_ascii_case(target))
                    .map(|p| p.user_agent.clone())
            })
        };
        remote_match.or_else(|| {
            default_client_profiles()
                .into_iter()
                .find(|p| p.client_name.eq_ignore_ascii_case(target))
                .map(|p| p.user_agent)
        })
    }

    pub async fn refresh_remote_config_if_needed(&self) -> bool {
        self.refresh_remote_config_if_needed_at(Instant::now())
            .await
    }

    async fn refresh_remote_config_if_needed_at(&self, now: Instant) -> bool {
        let Some(raw_url) = self.config.remote_config_url.as_deref() else {
            return false;
        };
        let trimmed = raw_url.trim();
        if trimmed.is_empty()
            || validate_public_https_host(trimmed, self.config.allow_insecure_endpoints_for_tests)
                .is_none()
        {
            return false;
        }

        let error_backoff = self
            .config
            .remote_config_ttl
            .min(REMOTE_CONFIG_ERROR_BACKOFF);
        {
            let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if guard
                .remote_config_next_refresh_at
                .is_some_and(|next_at| now < next_at)
            {
                return false;
            }
            guard.remote_config_next_refresh_at = Some(now + error_backoff);
        }

        let Ok(resp) = self
            .client
            .get(trimmed)
            .header(ACCEPT, "application/json")
            .send()
            .await
        else {
            return false;
        };
        if !resp.status().is_success() {
            return false;
        }
        let Ok(body) = read_bounded_text(resp, MAX_JSON_BODY_BYTES).await else {
            return false;
        };
        let parsed = parse_client_profiles_json(&body);
        if parsed.is_empty() {
            return false;
        }
        let count = parsed.len();
        {
            let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            guard.remote_client_profiles = Some(parsed);
            guard.remote_config_next_refresh_at = Some(now + self.config.remote_config_ttl);
        }
        self.diagnostics.log(
            "client_stream",
            &format!("Updated remote InnerTube client profiles ({count} profiles)"),
        );
        true
    }

    fn get_cached_stream(
        &self,
        cache_key: &str,
        exclude_set: &HashSet<String>,
    ) -> Option<StreamResult> {
        let now_secs = now_unix_secs();
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let should_evict = {
            let entry = guard.stream_cache.get(cache_key)?;
            let expired_by_ts = entry
                .result
                .expires_at_unix_secs
                .is_some_and(|exp| now_secs >= exp.saturating_sub(SIGNED_URL_EXPIRE_MARGIN_SECS));
            let expired_by_url = is_expired_signed_url(&entry.result.url, now_secs);
            let expired_by_ttl = entry.cached_at.elapsed() >= stream_cache_ttl(&entry.result.url);
            expired_by_ts || expired_by_url || expired_by_ttl
        };
        if should_evict {
            guard.stream_cache.remove(cache_key);
            return None;
        }
        let entry = guard.stream_cache.get(cache_key)?;
        if exclude_set.contains(&entry.result.client_name.to_ascii_uppercase()) {
            return None;
        }
        Some(entry.result.clone())
    }

    fn store_cached_stream(&self, cache_key: String, result: StreamResult) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.stream_cache.insert(
            cache_key,
            CachedStreamEntry {
                result,
                cached_at: Instant::now(),
            },
        );
    }

    fn get_cached_video_id(&self, query_key: &str) -> Option<String> {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.query_to_video_id.get(query_key).cloned()
    }

    fn store_cached_video_id_for_track(&self, track_id: &str, query_key: String, video_id: String) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if !track_id.is_empty() {
            guard
                .track_id_to_query_key
                .insert(track_id.to_string(), query_key.clone());
        }
        guard.query_to_video_id.insert(query_key, video_id);
    }

    fn ordered_client_profiles(&self, exclude_set: &HashSet<String>) -> Vec<ClientProfile> {
        let now = Instant::now();
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let base = guard
            .remote_client_profiles
            .as_ref()
            .filter(|v| !v.is_empty())
            .cloned()
            .unwrap_or_else(default_client_profiles);

        let mut healthy = Vec::new();
        let mut demoted = Vec::new();
        for profile in base {
            let name = profile.client_name.to_ascii_uppercase();
            if exclude_set.contains(&name) {
                continue;
            }
            let in_cooldown = guard
                .failed_client_until
                .get(&name)
                .is_some_and(|until| *until > now);
            if in_cooldown {
                demoted.push(profile);
            } else {
                healthy.push(profile);
            }
        }
        healthy.extend(demoted);
        healthy
    }

    async fn search_innertube_candidates(
        &self,
        query: &str,
        filter_songs_only: bool,
        max_count: usize,
    ) -> Result<Vec<SearchCandidate>, String> {
        let mut payload = json!({
            "context": {
                "client": {
                    "clientName": "WEB_REMIX",
                    "clientVersion": "1.20230515.01.00",
                    "hl": "en",
                    "gl": "US"
                }
            },
            "query": query
        });
        if filter_songs_only {
            payload["params"] = Value::String("EgWKAQIIAWoMEA4QChADEAQQCRAF".to_string());
        }

        let resp = match self
            .client
            .post(&self.config.search_url)
            .header(
                USER_AGENT,
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            )
            .header(CONTENT_TYPE, "application/json")
            .header(ORIGIN, "https://music.youtube.com")
            .json(&payload)
            .send()
            .await
        {
            Ok(r) => r,
            Err(e) => {
                let msg = format!("InnerTube search error: {e}");
                self.diagnostics.log("client_stream", &msg);
                return Err(msg);
            }
        };

        if !resp.status().is_success() {
            let msg = format!("InnerTube search HTTP {}", resp.status().as_u16());
            self.diagnostics.log("client_stream", &msg);
            return Err(msg);
        }
        let body = read_bounded_text(resp, MAX_JSON_BODY_BYTES)
            .await
            .map_err(|e| format!("InnerTube search body error: {e}"))?;
        Ok(extract_candidates_from_search_response(&body, max_count))
    }

    async fn get_or_fetch_visitor_data(&self) -> Option<String> {
        {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if let Some((token, fetched_at)) = &guard.cached_visitor_data {
                if !token.is_empty() && fetched_at.elapsed() < self.config.visitor_data_ttl {
                    return Some(token.clone());
                }
            }
        }

        let resp = self
            .client
            .get(&self.config.visitor_data_url)
            .header(USER_AGENT, "Mozilla/5.0")
            .send()
            .await
            .ok()?;
        if !resp.status().is_success() {
            return None;
        }
        let body = read_bounded_text(resp, MAX_JSON_BODY_BYTES).await.ok()?;
        let token = visitor_data_regex()
            .captures(&body)
            .and_then(|c| c.get(1))
            .map(|m| m.as_str().to_string())
            .filter(|s| !s.is_empty())?;
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.cached_visitor_data = Some((token.clone(), Instant::now()));
        Some(token)
    }

    async fn request_player_stream_attempt(
        &self,
        video_id: &str,
        exclude_set: &HashSet<String>,
        auth: Option<&YouTubeAuthCredentials>,
        quality: AudioQualityPreference,
    ) -> PlayerStreamAttempt {
        let profiles = self.ordered_client_profiles(exclude_set);
        let mut last_network_err: Option<String> = None;
        for profile in profiles {
            if self.is_recently_bot_challenged() {
                return PlayerStreamAttempt::BotChallenge(
                    "YouTube bot challenge cooldown active".to_string(),
                );
            }
            match self
                .request_player_stream_with_profile(video_id, &profile, auth, quality)
                .await
            {
                PlayerStreamAttempt::Success(fmt) => {
                    if !fmt.url.is_empty() {
                        return PlayerStreamAttempt::Success(fmt);
                    }
                }
                PlayerStreamAttempt::BotChallenge(reason) => {
                    return PlayerStreamAttempt::BotChallenge(reason);
                }
                PlayerStreamAttempt::AuthExpired(reason) => {
                    return PlayerStreamAttempt::AuthExpired(reason);
                }
                PlayerStreamAttempt::NetworkError(err) => {
                    last_network_err = Some(err);
                }
                PlayerStreamAttempt::Unplayable => {}
            }
        }
        if let Some(err) = last_network_err {
            PlayerStreamAttempt::NetworkError(err)
        } else {
            PlayerStreamAttempt::Unplayable
        }
    }

    async fn request_player_stream_with_profile(
        &self,
        video_id: &str,
        profile: &ClientProfile,
        auth: Option<&YouTubeAuthCredentials>,
        quality: AudioQualityPreference,
    ) -> PlayerStreamAttempt {
        let visitor_data = if profile.requires_visitor_data {
            self.get_or_fetch_visitor_data().await
        } else {
            None
        };

        let mut client_obj = serde_json::Map::new();
        client_obj.insert("clientName".to_string(), json!(profile.client_name));
        client_obj.insert("clientVersion".to_string(), json!(profile.client_version));
        client_obj.insert("userAgent".to_string(), json!(profile.user_agent));
        client_obj.insert("hl".to_string(), json!(profile.hl));
        client_obj.insert("gl".to_string(), json!(profile.gl));
        if let Some(make) = &profile.device_make {
            client_obj.insert("deviceMake".to_string(), json!(make));
        }
        if let Some(model) = &profile.device_model {
            client_obj.insert("deviceModel".to_string(), json!(model));
        }
        if let Some(os_name) = &profile.os_name {
            client_obj.insert("osName".to_string(), json!(os_name));
        }
        if let Some(os_version) = &profile.os_version {
            client_obj.insert("osVersion".to_string(), json!(os_version));
        }
        if let Some(sdk) = profile.android_sdk_version {
            client_obj.insert("androidSdkVersion".to_string(), json!(sdk));
        }
        if let Some(vd) = &visitor_data {
            if !vd.is_empty() {
                client_obj.insert("visitorData".to_string(), json!(vd));
            }
        }

        let payload = json!({
            "context": { "client": Value::Object(client_obj) },
            "videoId": video_id,
            "contentCheckOk": true,
            "racyCheckOk": true
        });

        let mut req = self
            .client
            .post(&self.config.player_url)
            .header(USER_AGENT, &profile.user_agent)
            .header("X-YouTube-Client-Name", &profile.client_id_header)
            .header("X-YouTube-Client-Version", &profile.client_version)
            .header(ORIGIN, "https://www.youtube.com")
            .header(CONTENT_TYPE, "application/json");
        if let Some(vd) = &visitor_data {
            if !vd.is_empty() {
                req = req.header("X-Goog-Visitor-Id", vd);
            }
        }
        if let Some(creds) = auth {
            let auth_header =
                compute_sapisidhash(&creds.sapisid, "https://www.youtube.com", now_unix_secs());
            req = req
                .header(COOKIE, &creds.cookie)
                .header(AUTHORIZATION, auth_header)
                .header("X-Goog-AuthUser", &creds.authuser);
        }

        let resp = match req.json(&payload).send().await {
            Ok(r) => r,
            Err(e) => {
                let msg = format!(
                    "Player {} error for vid={video_id}: {e}",
                    profile.client_name
                );
                self.diagnostics.log("client_stream", &msg);
                return PlayerStreamAttempt::NetworkError(msg);
            }
        };

        let status = resp.status();
        if status.as_u16() == 401 && auth.is_some() {
            return PlayerStreamAttempt::AuthExpired("HTTP 401".to_string());
        }
        if !status.is_success() {
            let msg = format!(
                "Player {} HTTP {} for vid={video_id}",
                profile.client_name,
                status.as_u16()
            );
            self.diagnostics.log("client_stream", &msg);
            return PlayerStreamAttempt::NetworkError(msg);
        }

        let body = match read_bounded_text(resp, MAX_JSON_BODY_BYTES).await {
            Ok(b) => b,
            Err(e) => {
                return PlayerStreamAttempt::NetworkError(format!(
                    "Player {} body error: {e}",
                    profile.client_name
                ));
            }
        };
        let root = match serde_json::from_str::<Value>(&body) {
            Ok(v) => v,
            Err(e) => {
                return PlayerStreamAttempt::NetworkError(format!(
                    "Player {} invalid JSON: {e}",
                    profile.client_name
                ));
            }
        };

        let ps = root.get("playabilityStatus");
        let ps_status = ps.and_then(|v| v.get("status")).and_then(Value::as_str);
        let ps_reason = ps.and_then(|v| v.get("reason")).and_then(Value::as_str);

        if is_bot_verification_challenge(ps_status, ps_reason) {
            self.record_bot_challenge(&profile.client_name, video_id);
            return PlayerStreamAttempt::BotChallenge(
                ps_reason.unwrap_or("bot verification required").to_string(),
            );
        }

        if auth.is_some()
            && ps_status.is_some_and(|s| s.eq_ignore_ascii_case("LOGIN_REQUIRED"))
            && !is_age_restriction_reason(ps_reason)
        {
            return PlayerStreamAttempt::AuthExpired(
                ps_reason.unwrap_or("LOGIN_REQUIRED").to_string(),
            );
        }

        match select_audio_stream(
            &root,
            self.config.allow_insecure_endpoints_for_tests,
            quality,
        ) {
            Some(mut selected) => {
                selected.client_name = profile.client_name.clone();
                PlayerStreamAttempt::Success(selected)
            }
            None => PlayerStreamAttempt::Unplayable,
        }
    }

    async fn fetch_piped_stream_by_video_id(
        &self,
        base: &str,
        video_id: &str,
        quality: AudioQualityPreference,
        started: Instant,
    ) -> Option<StreamResult> {
        let streams_url = format!("{base}/streams/{video_id}");
        let streams_resp = self.client.get(&streams_url).send().await.ok()?;
        if !streams_resp.status().is_success() {
            return None;
        }
        let streams_body = read_bounded_text(streams_resp, MAX_JSON_BODY_BYTES)
            .await
            .ok()?;
        let (stream_url, bitrate) = parse_piped_stream_url_for_quality(
            &streams_body,
            self.config.allow_insecure_endpoints_for_tests,
            quality,
        )?;
        let expires_at_unix_secs = parse_url_expire_unix_secs(&stream_url);
        Some(StreamResult {
            url: stream_url,
            itag: 0,
            bitrate,
            latency_ms: started.elapsed().as_millis() as u64,
            client_name: "PIPED".to_string(),
            source: StreamSource::Piped,
            loudness_db: None,
            expires_at_unix_secs,
        })
    }

    #[allow(clippy::too_many_arguments)]
    async fn resolve_piped_stream(
        &self,
        direct_video_id: Option<&str>,
        query: &str,
        target_title: &str,
        target_artist: &str,
        target_duration_seconds: i32,
        quality: AudioQualityPreference,
        started: Instant,
    ) -> Option<StreamResult> {
        let bases: Vec<String> = self
            .config
            .piped_instances
            .iter()
            .filter_map(|instance| {
                validate_base_url_keeping_path(
                    instance,
                    self.config.allow_insecure_endpoints_for_tests,
                )
            })
            .collect();

        let direct_vid = direct_video_id.filter(|v| is_likely_youtube_video_id(v));
        if let Some(vid) = direct_vid {
            for base in &bases {
                if let Some(res) = self
                    .fetch_piped_stream_by_video_id(base, vid, quality, started)
                    .await
                {
                    return Some(res);
                }
            }
        }

        if query.trim().is_empty() {
            return None;
        }

        for base in &bases {
            let Ok(mut search_url) = Url::parse(&format!("{base}/search")) else {
                continue;
            };
            search_url
                .query_pairs_mut()
                .append_pair("q", query)
                .append_pair("filter", "music_songs");

            let Ok(search_resp) = self.client.get(search_url).send().await else {
                continue;
            };
            if !search_resp.status().is_success() {
                continue;
            }
            let Ok(search_body) = read_bounded_text(search_resp, MAX_JSON_BODY_BYTES).await else {
                continue;
            };
            let Ok(search_json) = serde_json::from_str::<Value>(&search_body) else {
                continue;
            };
            let Some(items) = search_json.get("items").and_then(Value::as_array) else {
                continue;
            };

            for item in items.iter().take(5) {
                let item_title = item.get("title").and_then(Value::as_str);
                if !is_candidate_title_match(target_title, item_title) {
                    continue;
                }
                if is_unwanted_variant_title(target_title, item_title) {
                    continue;
                }
                let uploader = item
                    .get("uploaderName")
                    .or_else(|| item.get("uploader"))
                    .and_then(Value::as_str);
                if uploader.is_some()
                    && !is_candidate_artist_match(target_artist, uploader, item_title)
                {
                    continue;
                }
                let item_duration = item
                    .get("duration")
                    .and_then(Value::as_i64)
                    .and_then(|d| i32::try_from(d).ok())
                    .filter(|&d| d > 0);
                if !is_duration_compatible(target_duration_seconds, item_duration) {
                    continue;
                }
                let Some(video_id) = item
                    .get("url")
                    .and_then(Value::as_str)
                    .and_then(extract_piped_video_id)
                else {
                    continue;
                };
                if direct_vid == Some(video_id) {
                    continue;
                }

                if let Some(res) = self
                    .fetch_piped_stream_by_video_id(base, video_id, quality, started)
                    .await
                {
                    return Some(res);
                }
            }
        }
        None
    }

    async fn get_audius_host(&self) -> Option<String> {
        {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if let Some((host, cached_at)) = &guard.cached_audius_host {
                if cached_at.elapsed() < AUDIUS_HOST_CACHE_TTL {
                    return Some(host.clone());
                }
            }
        }

        let allow_insecure = self.config.allow_insecure_endpoints_for_tests;
        let fallback =
            validate_base_url_keeping_path(&self.config.audius_fallback_host, allow_insecure);

        let discovered = if let Some(discovery_url) =
            validate_base_url_keeping_path(&self.config.audius_discovery_url, allow_insecure)
        {
            match self.client.get(&discovery_url).send().await {
                Ok(resp) if resp.status().is_success() => {
                    read_bounded_text(resp, MAX_JSON_BODY_BYTES)
                        .await
                        .ok()
                        .and_then(|body| serde_json::from_str::<Value>(&body).ok())
                        .and_then(|json| {
                            json.get("data")
                                .and_then(Value::as_array)
                                .and_then(|arr| arr.first())
                                .and_then(Value::as_str)
                                .and_then(|cand| {
                                    validate_base_url_keeping_path(cand, allow_insecure)
                                })
                        })
                }
                _ => None,
            }
        } else {
            None
        };

        let chosen = discovered.or(fallback)?;
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.cached_audius_host = Some((chosen.clone(), Instant::now()));
        Some(chosen)
    }

    async fn search_audius_on_host(
        &self,
        host: &str,
        clean_query: &str,
        track: &Track,
        started: Instant,
    ) -> Result<Option<StreamResult>, bool> {
        let Ok(mut search_url) = Url::parse(&format!("{host}/v1/tracks/search")) else {
            return Ok(None);
        };
        search_url
            .query_pairs_mut()
            .append_pair("query", clean_query)
            .append_pair("app_name", "sonora_android")
            .append_pair("limit", "10");

        let resp = match self.client.get(search_url).send().await {
            Ok(r) => r,
            Err(_) => return Err(true),
        };
        if resp.status().is_server_error() {
            return Err(true);
        }
        if !resp.status().is_success() {
            return Ok(None);
        }
        let Ok(body) = read_bounded_text(resp, MAX_JSON_BODY_BYTES).await else {
            return Ok(None);
        };
        let Some(stream_url) = parse_audius_stream_url(
            host,
            &body,
            &track.title,
            &track.artist,
            self.config.allow_insecure_endpoints_for_tests,
        ) else {
            return Ok(None);
        };
        let expires_at_unix_secs = parse_url_expire_unix_secs(&stream_url);
        Ok(Some(StreamResult {
            url: stream_url,
            itag: 0,
            bitrate: 320_000,
            latency_ms: started.elapsed().as_millis() as u64,
            client_name: "AUDIUS".to_string(),
            source: StreamSource::Audius,
            loudness_db: None,
            expires_at_unix_secs,
        }))
    }

    async fn resolve_audius_stream(&self, track: &Track, started: Instant) -> Option<StreamResult> {
        if track.artist.trim().is_empty() {
            return None;
        }
        let raw_query = format!("{} {}", track.artist.trim(), track.title.trim());
        let clean_query = audius_paren_regex()
            .replace_all(&raw_query, "")
            .trim()
            .to_string();
        if clean_query.is_empty() {
            return None;
        }
        let host = self.get_audius_host().await?;

        match self
            .search_audius_on_host(&host, &clean_query, track, started)
            .await
        {
            Ok(result) => result,
            Err(_evict) => {
                {
                    let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
                    guard.cached_audius_host = None;
                }
                let fallback = validate_base_url_keeping_path(
                    &self.config.audius_fallback_host,
                    self.config.allow_insecure_endpoints_for_tests,
                )?;
                if fallback == host {
                    return None;
                }
                self.search_audius_on_host(&fallback, &clean_query, track, started)
                    .await
                    .ok()
                    .flatten()
            }
        }
    }

    fn record_fallback_resolution(&self, track_id: &str, cache_key: &str, fallback: &StreamResult) {
        let client_upper = fallback.client_name.trim().to_ascii_uppercase();
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if !track_id.is_empty() && !client_upper.is_empty() {
            guard
                .last_resolved_client_by_track_id
                .insert(track_id.to_string(), client_upper);
        }
        if !cache_key.is_empty() {
            guard.stream_cache.insert(
                cache_key.to_string(),
                CachedStreamEntry {
                    result: fallback.clone(),
                    cached_at: Instant::now(),
                },
            );
        }
    }

    fn is_client_in_cooldown(&self, client_upper: &str) -> bool {
        let now = Instant::now();
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard
            .failed_client_until
            .get(client_upper)
            .is_some_and(|until| *until > now)
    }

    async fn try_public_fallbacks(
        &self,
        track: &Track,
        exclude_set: &HashSet<String>,
        quality: AudioQualityPreference,
        started: Instant,
    ) -> Option<StreamResult> {
        if !self.config.enable_public_fallbacks {
            return None;
        }
        let direct_video_id =
            is_likely_youtube_video_id(track.id.trim()).then_some(track.id.trim());
        let query = format!("{} {}", track.title.trim(), track.artist.trim())
            .trim()
            .to_string();
        if (direct_video_id.is_some() || !query.is_empty())
            && !exclude_set.contains("PIPED")
            && !self.is_client_in_cooldown("PIPED")
        {
            if let Some(piped) = self
                .resolve_piped_stream(
                    direct_video_id,
                    &query,
                    &track.title,
                    &track.artist,
                    track.duration_seconds,
                    quality,
                    started,
                )
                .await
            {
                return Some(piped);
            }
        }
        if !exclude_set.contains("AUDIUS") && !self.is_client_in_cooldown("AUDIUS") {
            return self.resolve_audius_stream(track, started).await;
        }
        None
    }

    pub async fn resolve_video_id(&self, track: &Track) -> StaveResult<String> {
        let track_id = track.id.trim();
        if is_likely_youtube_video_id(track_id) {
            return Ok(track_id.to_string());
        }
        let query = format!("{} {}", track.title.trim(), track.artist.trim())
            .trim()
            .to_string();
        if query.is_empty() {
            return Err(StaveError::InvalidInput(
                "track id or title/artist required".to_string(),
            ));
        }
        let cache_key = query.to_lowercase();
        if let Some(cached) = self.get_cached_video_id(&cache_key) {
            return Ok(cached);
        }
        if self.is_recently_bot_challenged() {
            return Err(StaveError::BotChallenge(
                "YouTube bot challenge cooldown active".to_string(),
            ));
        }

        let mut search_net_err: Option<String> = None;
        let mut candidates = match self.search_innertube_candidates(&query, true, 3).await {
            Ok(list) => list,
            Err(err) => {
                search_net_err = Some(err);
                Vec::new()
            }
        };
        let has_matching = candidates
            .iter()
            .any(|c| video_id_regex().is_match(&c.video_id) && is_search_candidate_match(track, c));
        if !has_matching && !self.is_recently_bot_challenged() {
            match self.search_innertube_candidates(&query, false, 5).await {
                Ok(list) => {
                    search_net_err = None;
                    candidates = list;
                }
                Err(err) => {
                    search_net_err = Some(err);
                }
            }
        }
        let mut matching: Vec<SearchCandidate> = candidates
            .into_iter()
            .filter(|c| {
                video_id_regex().is_match(&c.video_id) && is_search_candidate_match(track, c)
            })
            .collect();
        matching.sort_by_key(|c| std::cmp::Reverse(score_search_candidate(track, c)));
        let found = matching.into_iter().next();
        match found {
            Some(candidate) => {
                self.store_cached_video_id_for_track(
                    track_id,
                    cache_key,
                    candidate.video_id.clone(),
                );
                Ok(candidate.video_id)
            }
            None => {
                if let Some(err) = search_net_err {
                    Err(StaveError::Network(err))
                } else {
                    Err(StaveError::NotFound(format!(
                        "no YouTube video id found for '{}'",
                        track.title
                    )))
                }
            }
        }
    }

    pub async fn resolve_stream(
        &self,
        track: &Track,
        exclude_clients: &[String],
    ) -> StaveResult<StreamResult> {
        self.resolve_stream_with_quality(track, exclude_clients, AudioQualityPreference::Auto)
            .await
    }

    pub async fn resolve_stream_with_quality(
        &self,
        track: &Track,
        exclude_clients: &[String],
        quality: AudioQualityPreference,
    ) -> StaveResult<StreamResult> {
        let track_id = track.id.trim();
        let query = format!("{} {}", track.title.trim(), track.artist.trim())
            .trim()
            .to_string();
        if !is_likely_youtube_video_id(track_id) && query.is_empty() {
            return Err(StaveError::InvalidInput(
                "track id or title/artist required".to_string(),
            ));
        }

        let started = Instant::now();
        let base_cache_key = track_cache_key(track);
        let cache_key = if base_cache_key.is_empty() {
            String::new()
        } else {
            format!("{base_cache_key}::{}", quality.as_cache_tag())
        };
        let exclude_set: HashSet<String> = exclude_clients
            .iter()
            .map(|c| c.trim().to_ascii_uppercase())
            .filter(|c| !c.is_empty())
            .collect();

        if !cache_key.is_empty() {
            if let Some(cached) = self.get_cached_stream(&cache_key, &exclude_set) {
                return Ok(cached);
            }
        }

        if self.is_recently_bot_challenged() {
            if let Some(fallback) = self
                .try_public_fallbacks(track, &exclude_set, quality, started)
                .await
            {
                self.record_fallback_resolution(track.id.trim(), &cache_key, &fallback);
                return Ok(fallback);
            }
            return Err(StaveError::BotChallenge(
                "YouTube bot challenge cooldown active".to_string(),
            ));
        }

        let _ = self.refresh_remote_config_if_needed().await;

        let mut bot_challenged_reason: Option<String> = if self.is_recently_bot_challenged() {
            Some("YouTube bot challenge cooldown active".to_string())
        } else {
            None
        };
        let has_innertube_profiles = !self.ordered_client_profiles(&exclude_set).is_empty();

        let query_cache_key = if query.is_empty() {
            None
        } else {
            Some(query.to_lowercase())
        };

        let is_direct_yt = is_likely_youtube_video_id(track_id);
        let mut candidates = Vec::new();
        let mut network_error_reason: Option<String> = None;
        let mut cached_vid_used: Option<String> = None;
        let mut cached_vid_unplayable = false;
        if bot_challenged_reason.is_none() && has_innertube_profiles {
            if is_direct_yt {
                candidates.push(SearchCandidate {
                    video_id: track_id.to_string(),
                    title: Some(track.title.clone()),
                    subtitle: None,
                    duration_seconds: None,
                    is_top_result: false,
                });
            } else if let Some(qkey) = &query_cache_key {
                if let Some(cached_vid) = self.get_cached_video_id(qkey) {
                    cached_vid_used = Some(cached_vid.clone());
                    candidates.push(SearchCandidate {
                        video_id: cached_vid,
                        title: Some(track.title.clone()),
                        subtitle: None,
                        duration_seconds: None,
                        is_top_result: false,
                    });
                }
            }

            if candidates.is_empty() && !query.is_empty() {
                let mut initial_search_err: Option<String> = None;
                let mut found = match self.search_innertube_candidates(&query, true, 5).await {
                    Ok(list) => list,
                    Err(err) => {
                        initial_search_err = Some(err);
                        Vec::new()
                    }
                };
                let has_matching = found.iter().any(|c| is_search_candidate_match(track, c));
                if !has_matching && !self.is_recently_bot_challenged() {
                    match self.search_innertube_candidates(&query, false, 5).await {
                        Ok(list) => {
                            initial_search_err = None;
                            for cand in list {
                                if !found
                                    .iter()
                                    .any(|existing| existing.video_id == cand.video_id)
                                {
                                    found.push(cand);
                                }
                            }
                        }
                        Err(err) => {
                            initial_search_err = Some(err);
                        }
                    }
                }
                if self.is_recently_bot_challenged() {
                    bot_challenged_reason =
                        Some("YouTube bot challenge cooldown active".to_string());
                } else {
                    if let Some(err) = initial_search_err {
                        network_error_reason = Some(err);
                    }
                    candidates.extend(found);
                }
            }
        }

        let mut filtered: Vec<SearchCandidate> = candidates
            .iter()
            .filter(|c| is_direct_yt || is_search_candidate_match(track, c))
            .cloned()
            .collect();
        filtered.sort_by_key(|c| std::cmp::Reverse(score_search_candidate(track, c)));

        let mut active_auth = self.active_auth_credentials();
        let mut auth_expired_reason: Option<String> = None;
        let mut selected_format: Option<ParsedAudioFormat> = None;
        let mut selected_video_id: Option<String> = None;
        let mut selected_attempt_started_at: Option<Instant> = None;

        let mut tried_ids: HashSet<String> = HashSet::new();
        for candidate in &filtered {
            if self.is_recently_bot_challenged() {
                bot_challenged_reason = Some("YouTube bot challenge cooldown active".to_string());
                break;
            }
            if !tried_ids.insert(candidate.video_id.clone()) {
                continue;
            }
            let mut attempt_started_at = Instant::now();
            let attempt = self
                .request_player_stream_attempt(
                    &candidate.video_id,
                    &exclude_set,
                    active_auth.as_ref().map(|(c, _)| c),
                    quality,
                )
                .await;
            let resolved_attempt = match attempt {
                PlayerStreamAttempt::AuthExpired(reason) => {
                    let marked = active_auth
                        .as_ref()
                        .is_some_and(|(_, auth_gen)| self.mark_auth_expired(*auth_gen, &reason));
                    if marked {
                        auth_expired_reason = Some(reason);
                        active_auth = None;
                    } else {
                        active_auth = self.active_auth_credentials();
                    }
                    if self.is_recently_bot_challenged() {
                        bot_challenged_reason =
                            Some("YouTube bot challenge cooldown active".to_string());
                        break;
                    }
                    attempt_started_at = Instant::now();
                    self.request_player_stream_attempt(
                        &candidate.video_id,
                        &exclude_set,
                        active_auth.as_ref().map(|(c, _)| c),
                        quality,
                    )
                    .await
                }
                other => other,
            };

            match resolved_attempt {
                PlayerStreamAttempt::BotChallenge(reason) => {
                    bot_challenged_reason = Some(reason);
                    break;
                }
                PlayerStreamAttempt::Success(fmt) => {
                    let is_cached_candidate =
                        cached_vid_used.as_deref() == Some(candidate.video_id.as_str());
                    let title_ok = is_candidate_title_match(&track.title, fmt.title.as_deref());
                    let variant_ok = is_direct_yt
                        || !is_unwanted_variant_title(&track.title, fmt.title.as_deref());
                    let duration_ok = is_direct_yt
                        || is_duration_compatible(track.duration_seconds, fmt.duration_seconds);
                    let artist_ok = is_direct_yt
                        || is_cached_candidate
                        || candidate.subtitle.is_some()
                        || fmt.author.is_none()
                        || is_candidate_artist_match(
                            &track.artist,
                            fmt.author.as_deref(),
                            fmt.title.as_deref(),
                        );
                    if title_ok && variant_ok && duration_ok && artist_ok {
                        selected_format = Some(fmt);
                        selected_video_id = Some(candidate.video_id.clone());
                        selected_attempt_started_at = Some(attempt_started_at);
                        break;
                    } else if is_cached_candidate {
                        cached_vid_unplayable = true;
                    }
                }
                PlayerStreamAttempt::NetworkError(err) => {
                    network_error_reason = Some(err);
                }
                PlayerStreamAttempt::AuthExpired(_) => {}
                PlayerStreamAttempt::Unplayable => {
                    if cached_vid_used.as_deref() == Some(candidate.video_id.as_str()) {
                        cached_vid_unplayable = true;
                    }
                }
            }
        }

        if selected_format.is_none()
            && has_innertube_profiles
            && bot_challenged_reason.is_none()
            && !query.is_empty()
        {
            let fallback_queries = [
                format!("{} {} Topic", track.title.trim(), track.artist.trim()),
                format!(
                    "{} {} official audio",
                    track.title.trim(),
                    track.artist.trim()
                ),
            ];
            'fallback: for fallback_query in fallback_queries {
                if self.is_recently_bot_challenged() {
                    bot_challenged_reason =
                        Some("YouTube bot challenge cooldown active".to_string());
                    break 'fallback;
                }
                let fb_candidates = match self
                    .search_innertube_candidates(&fallback_query, false, 3)
                    .await
                {
                    Ok(list) => list,
                    Err(err) => {
                        network_error_reason = Some(err);
                        continue 'fallback;
                    }
                };
                let mut fb_candidates: Vec<SearchCandidate> = fb_candidates
                    .into_iter()
                    .filter(|c| is_search_candidate_match(track, c))
                    .collect();
                fb_candidates.sort_by_key(|c| std::cmp::Reverse(score_search_candidate(track, c)));
                for candidate in fb_candidates {
                    if self.is_recently_bot_challenged() {
                        bot_challenged_reason =
                            Some("YouTube bot challenge cooldown active".to_string());
                        break 'fallback;
                    }
                    if !tried_ids.insert(candidate.video_id.clone()) {
                        continue;
                    }
                    let mut attempt_started_at = Instant::now();
                    let attempt = self
                        .request_player_stream_attempt(
                            &candidate.video_id,
                            &exclude_set,
                            active_auth.as_ref().map(|(c, _)| c),
                            quality,
                        )
                        .await;
                    let resolved_attempt = match attempt {
                        PlayerStreamAttempt::AuthExpired(reason) => {
                            let marked = active_auth.as_ref().is_some_and(|(_, auth_gen)| {
                                self.mark_auth_expired(*auth_gen, &reason)
                            });
                            if marked {
                                auth_expired_reason = Some(reason);
                                active_auth = None;
                            } else {
                                active_auth = self.active_auth_credentials();
                            }
                            if self.is_recently_bot_challenged() {
                                bot_challenged_reason =
                                    Some("YouTube bot challenge cooldown active".to_string());
                                break 'fallback;
                            }
                            attempt_started_at = Instant::now();
                            self.request_player_stream_attempt(
                                &candidate.video_id,
                                &exclude_set,
                                active_auth.as_ref().map(|(c, _)| c),
                                quality,
                            )
                            .await
                        }
                        other => other,
                    };

                    match resolved_attempt {
                        PlayerStreamAttempt::BotChallenge(reason) => {
                            bot_challenged_reason = Some(reason);
                            break 'fallback;
                        }
                        PlayerStreamAttempt::Success(fmt) => {
                            let title_ok =
                                is_candidate_title_match(&track.title, fmt.title.as_deref());
                            let variant_ok =
                                !is_unwanted_variant_title(&track.title, fmt.title.as_deref());
                            let duration_ok = is_duration_compatible(
                                track.duration_seconds,
                                fmt.duration_seconds,
                            );
                            let artist_ok = candidate.subtitle.is_some()
                                || fmt.author.is_none()
                                || is_candidate_artist_match(
                                    &track.artist,
                                    fmt.author.as_deref(),
                                    fmt.title.as_deref(),
                                );
                            if title_ok && variant_ok && duration_ok && artist_ok {
                                selected_format = Some(fmt);
                                selected_video_id = Some(candidate.video_id);
                                selected_attempt_started_at = Some(attempt_started_at);
                                break 'fallback;
                            }
                        }
                        PlayerStreamAttempt::NetworkError(err) => {
                            network_error_reason = Some(err);
                        }
                        PlayerStreamAttempt::AuthExpired(_) | PlayerStreamAttempt::Unplayable => {}
                    }
                }
            }
        }

        if let (Some(fmt), Some(vid)) = (selected_format, selected_video_id) {
            let expires_at_unix_secs = parse_url_expire_unix_secs(&fmt.url);
            let client_upper = fmt.client_name.to_ascii_uppercase();
            {
                let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
                if let Some(attempt_started) = selected_attempt_started_at {
                    if guard
                        .last_bot_check_at
                        .is_none_or(|bot_ts| bot_ts < attempt_started)
                    {
                        guard.last_bot_check_at = None;
                    }
                }
                if let Some(ref qkey) = query_cache_key {
                    guard.query_to_video_id.insert(qkey.clone(), vid.clone());
                    if !track_id.is_empty() {
                        guard
                            .track_id_to_query_key
                            .insert(track_id.to_string(), qkey.clone());
                    }
                }
                if !track_id.is_empty() && !client_upper.is_empty() {
                    guard
                        .last_resolved_client_by_track_id
                        .insert(track_id.to_string(), client_upper.clone());
                }
            }

            let result = StreamResult {
                url: fmt.url,
                itag: fmt.itag,
                bitrate: fmt.bitrate,
                latency_ms: started.elapsed().as_millis() as u64,
                client_name: fmt.client_name,
                source: StreamSource::InnerTube,
                loudness_db: fmt.loudness_db,
                expires_at_unix_secs,
            };
            if !cache_key.is_empty() {
                self.store_cached_stream(cache_key, result.clone());
            }
            self.diagnostics.log(
                "client_stream",
                &format!(
                    "Resolved itag={} ({} kbps) via {} in {}ms (vid={vid})",
                    result.itag,
                    result.bitrate / 1000,
                    result.client_name,
                    result.latency_ms
                ),
            );
            return Ok(result);
        }

        if cached_vid_unplayable && bot_challenged_reason.is_none() {
            if let (Some(ref qkey), Some(ref stale_vid)) = (&query_cache_key, &cached_vid_used) {
                let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
                if guard.query_to_video_id.get(qkey).map(String::as_str) == Some(stale_vid.as_str())
                {
                    guard.query_to_video_id.remove(qkey);
                }
            }
        }

        if let Some(fallback) = self
            .try_public_fallbacks(track, &exclude_set, quality, started)
            .await
        {
            self.record_fallback_resolution(track_id, &cache_key, &fallback);
            return Ok(fallback);
        }

        if let Some(reason) = bot_challenged_reason {
            return Err(StaveError::BotChallenge(reason));
        }
        if let Some(reason) = auth_expired_reason {
            return Err(StaveError::AuthExpired(reason));
        }
        if let Some(reason) = network_error_reason {
            return Err(StaveError::Network(reason));
        }
        Err(StaveError::NotFound(format!(
            "no playable stream found for '{}'",
            track.title
        )))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::StaveError;
    use crate::models::StreamSource;
    use crate::test_support::{MockResponse, TestHttpServer};
    use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};

    fn make_track(id: &str, title: &str, artist: &str) -> Track {
        Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            ..Default::default()
        }
    }

    fn test_config(base: &str) -> StreamConfig {
        StreamConfig {
            player_url: format!("{base}/youtubei/v1/player?prettyPrint=false"),
            search_url: format!("{base}/youtubei/v1/search"),
            visitor_data_url: format!("{base}/sw.js_data"),
            remote_config_url: None,
            piped_instances: vec![format!("{base}/piped/")],
            audius_discovery_url: format!("{base}/audius_discovery"),
            audius_fallback_host: format!("{base}/audius"),
            bot_cooldown: Duration::from_secs(120),
            client_cooldown: Duration::from_secs(300),
            visitor_data_ttl: Duration::from_secs(6 * 60 * 60),
            remote_config_ttl: Duration::from_secs(6 * 60 * 60),
            request_timeout: Duration::from_secs(5),
            enable_public_fallbacks: true,
            allow_insecure_endpoints_for_tests: true,
        }
    }

    fn search_response_json(video_id: &str, title: &str, artist: &str) -> String {
        serde_json::json!({
            "contents": {
                "tabbedSearchResultsRenderer": {
                    "tabs": [{
                        "tabRenderer": {
                            "content": {
                                "sectionListRenderer": {
                                    "contents": [{
                                        "musicShelfRenderer": {
                                            "contents": [{
                                                "musicResponsiveListItemRenderer": {
                                                    "playlistItemData": { "videoId": video_id },
                                                    "flexColumns": [
                                                        {
                                                            "musicResponsiveListItemFlexColumnRenderer": {
                                                                "text": { "runs": [{ "text": title }] }
                                                            }
                                                        },
                                                        {
                                                            "musicResponsiveListItemFlexColumnRenderer": {
                                                                "text": { "runs": [{ "text": artist }] }
                                                            }
                                                        }
                                                    ]
                                                }
                                            }]
                                        }
                                    }]
                                }
                            }
                        }
                    }]
                }
            }
        })
        .to_string()
    }

    fn player_ok_json(url_140: &str, url_251: &str, title: &str, loudness: f64) -> String {
        serde_json::json!({
            "playabilityStatus": { "status": "OK" },
            "videoDetails": { "title": title, "author": "Test Artist" },
            "playerConfig": { "audioConfig": { "loudnessDb": loudness } },
            "streamingData": {
                "adaptiveFormats": [
                    {
                        "itag": 251,
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 160000,
                        "signatureCipher": "s=abc&sp=sig&url=https://ciphered.example/251"
                    },
                    {
                        "itag": 140,
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                        "bitrate": 128000,
                        "type": "FORMAT_STREAM_TYPE_OTF",
                        "targetDurationSec": 5,
                        "url": "https://otf.example/140"
                    },
                    {
                        "itag": 251,
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 160000,
                        "url": url_251
                    },
                    {
                        "itag": 140,
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                        "bitrate": 128000,
                        "url": url_140
                    }
                ]
            }
        })
        .to_string()
    }

    fn login_required_json(reason: &str) -> String {
        serde_json::json!({
            "playabilityStatus": {
                "status": "LOGIN_REQUIRED",
                "reason": reason
            }
        })
        .to_string()
    }

    fn future_unix_secs(offset_secs: u64) -> u64 {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_secs()
            + offset_secs
    }

    #[test]
    fn test_sapisidhash_known_vector_and_cookie_extraction() {
        assert_eq!(
            extract_sapisid_from_cookie("HSID=1; SAPISID=abc/def; __Secure-3PAPISID=pref/999"),
            Some("pref/999".to_string())
        );
        assert_eq!(
            extract_sapisid_from_cookie("HSID=1; SAPISID=abc/def; SID=xyz"),
            Some("abc/def".to_string())
        );
        assert_eq!(
            extract_sapisid_from_cookie("HSID=1; __Secure-1PAPISID=one/111"),
            Some("one/111".to_string())
        );
        assert_eq!(extract_sapisid_from_cookie("HSID=1; SID=xyz"), None);

        assert_eq!(
            compute_sapisidhash("test_sapisid", "https://www.youtube.com", 1_700_000_000),
            "SAPISIDHASH 1700000000_34562bc6921a7e4218ebf0fdb6bd88a734cd8ae8"
        );
    }

    #[test]
    fn test_video_id_validation_and_title_matching() {
        assert!(is_likely_youtube_video_id("4NRXx6U8ABQ"));
        assert!(!is_likely_youtube_video_id("12345678901"));
        assert!(!is_likely_youtube_video_id("dz_12345678"));
        assert!(!is_likely_youtube_video_id("short"));
        assert!(!is_likely_youtube_video_id("itunes_1234"));
        assert!(!is_likely_youtube_video_id("local_12345"));

        assert!(is_candidate_title_match(
            "OLÈ",
            Some("Olé (Official Video)")
        ));
        assert!(!is_candidate_title_match("OLÈ", Some("Terr1")));
        assert!(is_candidate_title_match(
            "Midnight City",
            Some("Midnight City (feat. Guest) [Official Audio]")
        ));
    }

    #[test]
    fn test_expire_url_parsing_and_margin() {
        let q_url = "https://rr1.googlevideo.com/videoplayback?itag=140&expire=1700000100&sig=x";
        let seg_url = "https://rr1.googlevideo.com/videoplayback/expire/1700000100/itag/140";
        assert_eq!(parse_url_expire_unix_secs(q_url), Some(1_700_000_100));
        assert_eq!(parse_url_expire_unix_secs(seg_url), Some(1_700_000_100));
        assert_eq!(
            parse_url_expire_unix_secs("https://example.com/noexp"),
            None
        );

        assert!(is_expired_signed_url(q_url, 1_700_000_070));
        assert!(!is_expired_signed_url(q_url, 1_700_000_069));
        assert!(is_expired_signed_url(seg_url, 1_700_000_070));
        assert!(!is_expired_signed_url(seg_url, 1_700_000_069));
    }

    #[test]
    fn test_parse_remote_client_profiles_json() {
        let wrapped = serde_json::json!({
            "version": 1,
            "playerUrl": "https://evil.example/player",
            "searchUrl": "https://evil.example/search",
            "baseUrl": "https://evil.example",
            "clients": [
                {
                    "clientName": "ios_producer",
                    "clientVersion": "0.148.0",
                    "clientIdHeader": "92",
                    "userAgent": "UA/1",
                    "playerUrl": "https://evil.example/inner"
                },
                {
                    "clientName": "IOS_PRODUCER",
                    "clientVersion": "9.9.9",
                    "clientIdHeader": "92",
                    "userAgent": "DUP"
                },
                {
                    "clientName": "MISSING_FIELDS"
                },
                { "clientName": "C2", "clientVersion": "1", "clientIdHeader": "2", "userAgent": "UA2" },
                { "clientName": "C3", "clientVersion": "1", "clientIdHeader": "3", "userAgent": "UA3" },
                { "clientName": "C4", "clientVersion": "1", "clientIdHeader": "4", "userAgent": "UA4" },
                { "clientName": "C5", "clientVersion": "1", "clientIdHeader": "5", "userAgent": "UA5" },
                { "clientName": "C6", "clientVersion": "1", "clientIdHeader": "6", "userAgent": "UA6" },
                { "clientName": "C7", "clientVersion": "1", "clientIdHeader": "7", "userAgent": "UA7" },
                { "clientName": "C8", "clientVersion": "1", "clientIdHeader": "8", "userAgent": "UA8" },
                { "clientName": "C9", "clientVersion": "1", "clientIdHeader": "9", "userAgent": "UA9" }
            ]
        })
        .to_string();

        let parsed = parse_client_profiles_json(&wrapped);
        assert_eq!(parsed.len(), 8);
        assert_eq!(parsed[0].client_name, "IOS_PRODUCER");
        assert_eq!(parsed[0].client_version, "0.148.0");
        assert_eq!(parsed[7].client_name, "C8");

        let arr = serde_json::json!([
            {
                "clientName": "VISIONOS",
                "clientVersion": "1.02",
                "clientIdHeader": "101",
                "userAgent": "UA-V",
                "requiresVisitorData": true
            }
        ])
        .to_string();
        let arr_parsed = parse_client_profiles_json(&arr);
        assert_eq!(arr_parsed.len(), 1);
        assert_eq!(arr_parsed[0].client_name, "VISIONOS");
        assert!(arr_parsed[0].requires_visitor_data);

        assert!(parse_client_profiles_json("not json").is_empty());

        let defaults = default_client_profiles();
        assert_eq!(defaults.len(), 2);
        assert_eq!(defaults[0].client_name, "IOS_PRODUCER");
        assert_eq!(defaults[0].client_id_header, "92");
        assert!(!defaults[0].requires_visitor_data);
        assert_eq!(defaults[1].client_name, "VISIONOS");
        assert_eq!(defaults[1].client_id_header, "101");
        assert!(defaults[1].requires_visitor_data);
    }

    #[tokio::test]
    async fn test_innertube_search_and_player_itag_priority_loudness_and_cache() {
        let exp = future_unix_secs(3600);
        let url_140 = format!(
            "https://rr1.googlevideo.com/videoplayback?itag=140&c=IOS_PRODUCER&expire={exp}"
        );
        let url_251 = format!(
            "https://rr1.googlevideo.com/videoplayback?itag=251&c=IOS_PRODUCER&expire={exp}"
        );
        let url_140_clone = url_140.clone();
        let url_251_clone = url_251.clone();

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/search") {
                MockResponse::json(200, search_response_json("4NRXx6U8ABQ", "Blinding Lights", "The Weeknd"))
            } else if req.target.starts_with("/youtubei/v1/player") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let client = body["context"]["client"]["clientName"].as_str().unwrap_or("");
                if client == "VISIONOS" {
                    MockResponse::json(
                        200,
                        player_ok_json(
                            &format!("https://rr2.googlevideo.com/videoplayback?itag=140&c=VISIONOS&expire={exp}"),
                            &url_251_clone,
                            "Blinding Lights",
                            -1.5,
                        ),
                    )
                } else {
                    MockResponse::json(200, player_ok_json(&url_140_clone, &url_251_clone, "Blinding Lights", -2.4))
                }
            } else if req.target.starts_with("/sw.js_data") {
                MockResponse::text(200, r#")]}' ["CgtTestVisitorData1234567890abcd"]"#)
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let diag = Arc::new(DiagnosticsBuffer::new(64));
        let resolver = StreamResolver::new(test_config(&server.base_url()), diag).unwrap();
        let track = make_track("dz_99999999", "Blinding Lights", "The Weeknd");

        let res1 = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("first resolve ok");
        assert_eq!(res1.itag, 140);
        assert_eq!(res1.source, StreamSource::InnerTube);
        assert_eq!(res1.client_name, "IOS_PRODUCER");
        assert_eq!(res1.loudness_db, Some(-2.4));
        assert_eq!(res1.expires_at_unix_secs, Some(exp));
        assert_eq!(res1.url, url_140);

        let count_after_first = server.requests().len();
        let res2 = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("cached resolve ok");
        assert_eq!(res2.url, res1.url);
        assert_eq!(server.requests().len(), count_after_first);

        let res3 = resolver
            .resolve_stream(&track, &["IOS_PRODUCER".to_string()])
            .await
            .expect("excluded client re-resolve ok");
        assert_eq!(res3.client_name, "VISIONOS");
        assert_ne!(res3.url, res1.url);
        assert!(server.requests().len() > count_after_first);
    }

    #[tokio::test]
    async fn test_visionos_fallback_fetches_visitor_data_and_client_cooldown_rotates() {
        let exp = future_unix_secs(3600);
        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/sw.js_data") {
                MockResponse::text(200, r#")]}' ["CgtVisionOsVisitorData1234567890"]"#)
            } else if req.target.starts_with("/youtubei/v1/player") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let client = body["context"]["client"]["clientName"].as_str().unwrap_or("");
                if client == "IOS_PRODUCER" {
                    MockResponse::json(200, serde_json::json!({ "playabilityStatus": { "status": "UNPLAYABLE" } }).to_string())
                } else {
                    let visitor_header = req.headers.get("x-goog-visitor-id").cloned().unwrap_or_default();
                    assert_eq!(visitor_header, "CgtVisionOsVisitorData1234567890");
                    MockResponse::json(
                        200,
                        player_ok_json(
                            &format!("https://rr1.googlevideo.com/videoplayback?itag=140&c=VISIONOS&expire={exp}"),
                            &format!("https://rr1.googlevideo.com/videoplayback?itag=251&c=VISIONOS&expire={exp}"),
                            "Test Song",
                            -1.0,
                        ),
                    )
                }
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let diag = Arc::new(DiagnosticsBuffer::new(64));
        let resolver = StreamResolver::new(test_config(&server.base_url()), diag).unwrap();
        let track = make_track("4NRXx6U8ABQ", "Test Song", "Test Artist");

        let res = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("visionos fallback ok");
        assert_eq!(res.client_name, "VISIONOS");
        assert!(server
            .requests()
            .iter()
            .any(|r| r.target.starts_with("/sw.js_data")));

        // Verify client cooldown demotes IOS_PRODUCER behind VISIONOS
        let demoted = resolver.report_stream_failure(
            Some("4NRXx6U8ABQ"),
            Some("https://rr1.googlevideo.com/videoplayback?c=IOS_PRODUCER"),
        );
        assert_eq!(demoted.as_deref(), Some("IOS_PRODUCER"));
        resolver.invalidate_track_cache("4NRXx6U8ABQ");

        let before = server.requests().len();
        let res2 = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("rotated resolve ok");
        assert_eq!(res2.client_name, "VISIONOS");
        let all_reqs = server.requests();
        let new_player_reqs: Vec<_> = all_reqs[before..]
            .iter()
            .filter(|r| r.target.starts_with("/youtubei/v1/player"))
            .collect();
        assert_eq!(new_player_reqs.len(), 1);
        let first_body: serde_json::Value =
            serde_json::from_slice(&new_player_reqs[0].body).unwrap();
        assert_eq!(first_body["context"]["client"]["clientName"], "VISIONOS");
    }

    #[tokio::test]
    async fn test_bot_challenge_it_en_stops_immediately_activates_cooldown_and_returns_error_when_fallbacks_fail(
    ) {
        for reason in [
            "Accedi per confermare di non essere un bot",
            "Sign in to confirm you're not a bot",
        ] {
            let piped_recovers = Arc::new(AtomicBool::new(false));
            let piped_recovers_srv = Arc::clone(&piped_recovers);
            let reason_owned = reason.to_string();

            let server = TestHttpServer::start(move |req| {
                if req.target.starts_with("/youtubei/v1/player") {
                    MockResponse::json(200, login_required_json(&reason_owned))
                } else if req.target.starts_with("/piped/search") && piped_recovers_srv.load(Ordering::SeqCst) {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "items": [{ "url": "/watch?v=4NRXx6U8ABQ", "title": "Song", "uploaderName": "Artist" }]
                        })
                        .to_string(),
                    )
                } else if req.target.starts_with("/piped/streams/") && piped_recovers_srv.load(Ordering::SeqCst) {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "audioStreams": [{ "url": "https://piped-cdn.example/audio.m4a", "bitrate": 128000 }]
                        })
                        .to_string(),
                    )
                } else {
                    MockResponse::text(503, "unavailable")
                }
            })
            .await;

            let diag = Arc::new(DiagnosticsBuffer::new(64));
            let resolver = StreamResolver::new(test_config(&server.base_url()), diag).unwrap();
            let track = make_track("4NRXx6U8ABQ", "Song", "Artist");

            let err = resolver.resolve_stream(&track, &[]).await.unwrap_err();
            assert!(matches!(err, StaveError::BotChallenge(_)), "got {err:?}");
            assert!(resolver.is_recently_bot_challenged());

            let reqs = server.requests();
            assert_eq!(
                reqs.iter()
                    .filter(|r| r.target.starts_with("/youtubei/v1/player"))
                    .count(),
                1
            );
            assert_eq!(
                reqs.iter()
                    .filter(|r| r.target.starts_with("/youtubei/v1/search"))
                    .count(),
                0
            );

            // During cooldown: 0 InnerTube player calls, still calls Piped/Audius -> BotChallenge when down
            let before_cd_fail = server.requests().len();
            let err2 = resolver.resolve_stream(&track, &[]).await.unwrap_err();
            assert!(matches!(err2, StaveError::BotChallenge(_)));
            let cd_reqs = &server.requests()[before_cd_fail..];
            assert_eq!(
                cd_reqs
                    .iter()
                    .filter(|r| r.target.starts_with("/youtubei/v1/player"))
                    .count(),
                0
            );
            assert!(cd_reqs.iter().any(|r| r.target.starts_with("/piped/")));

            // During cooldown when Piped recovers: 0 InnerTube calls, returns Piped stream
            piped_recovers.store(true, Ordering::SeqCst);
            let before_cd_ok = server.requests().len();
            let ok = resolver
                .resolve_stream(&track, &[])
                .await
                .expect("piped recovers during cooldown");
            assert_eq!(ok.source, StreamSource::Piped);
            let cd_ok_reqs = &server.requests()[before_cd_ok..];
            assert_eq!(
                cd_ok_reqs
                    .iter()
                    .filter(|r| r.target.starts_with("/youtubei/v1/player"))
                    .count(),
                0
            );
        }
    }

    #[tokio::test]
    async fn test_age_restriction_allows_fallback_while_bot_challenge_stops_yt_and_falls_back_to_piped(
    ) {
        let exp = future_unix_secs(3600);
        // Case A: age restriction falls back to Topic search candidate 2
        let server_a = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/search") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let query = body["query"].as_str().unwrap_or("");
                if query.contains("Topic") {
                    MockResponse::json(
                        200,
                        search_response_json("dQw4w9WgXcQ", "Age Track", "Artist"),
                    )
                } else {
                    MockResponse::json(
                        200,
                        search_response_json("4NRXx6U8ABQ", "Age Track", "Artist"),
                    )
                }
            } else if req.target.starts_with("/youtubei/v1/player") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let vid = body["videoId"].as_str().unwrap_or("");
                if vid == "4NRXx6U8ABQ" {
                    MockResponse::json(200, login_required_json("Sign in to confirm your age"))
                } else {
                    MockResponse::json(
                        200,
                        player_ok_json(
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=140&expire={exp}"
                            ),
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=251&expire={exp}"
                            ),
                            "Age Track",
                            0.0,
                        ),
                    )
                }
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let diag_a = Arc::new(DiagnosticsBuffer::new(64));
        let resolver_a = StreamResolver::new(test_config(&server_a.base_url()), diag_a).unwrap();
        let res_a = resolver_a
            .resolve_stream(&make_track("dz_11111111", "Age Track", "Artist"), &[])
            .await
            .expect("age restriction fallback ok");
        assert_eq!(res_a.source, StreamSource::InnerTube);
        assert!(!resolver_a.is_recently_bot_challenged());

        // Case B: bot challenge stops YT (1 player call, 0 Topic queries) and falls back to Piped
        let server_b = TestHttpServer::start(|req| {
            if req.target.starts_with("/youtubei/v1/player") {
                MockResponse::json(200, login_required_json("Sign in to confirm you're not a bot"))
            } else if req.target.starts_with("/piped/search") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "items": [{ "url": "/watch?v=4NRXx6U8ABQ", "title": "Bot Track", "uploaderName": "Artist" }]
                    })
                    .to_string(),
                )
            } else if req.target.starts_with("/piped/streams/") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "audioStreams": [
                            { "url": "https://piped-low.example/a.m4a", "bitrate": 64000 },
                            { "url": "https://piped-hi.example/a.m4a", "bitrate": 160000 }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let diag_b = Arc::new(DiagnosticsBuffer::new(64));
        let resolver_b = StreamResolver::new(test_config(&server_b.base_url()), diag_b).unwrap();
        let res_b = resolver_b
            .resolve_stream(&make_track("4NRXx6U8ABQ", "Bot Track", "Artist"), &[])
            .await
            .expect("piped fallback ok");
        assert_eq!(res_b.source, StreamSource::Piped);
        assert_eq!(res_b.url, "https://piped-hi.example/a.m4a");
        let reqs_b = server_b.requests();
        assert_eq!(
            reqs_b
                .iter()
                .filter(|r| r.target.starts_with("/youtubei/v1/player"))
                .count(),
            1
        );
        assert_eq!(
            reqs_b
                .iter()
                .filter(|r| r.target.starts_with("/youtubei/v1/search"))
                .count(),
            0
        );
    }

    #[tokio::test]
    async fn test_audius_fallback_filters_unwanted_remix_and_requires_artist_match() {
        let base_holder = Arc::new(std::sync::Mutex::new(String::new()));
        let base_srv = Arc::clone(&base_holder);

        let server = TestHttpServer::start(move |req| {
            let base = base_srv.lock().unwrap().clone();
            if req.target.starts_with("/audius_discovery") {
                MockResponse::json(200, serde_json::json!({ "data": [format!("{base}/audius")] }).to_string())
            } else if req.target.starts_with("/audius/v1/tracks/search") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "data": [
                            { "id": "remix_1", "title": "Golden Remix", "user": { "name": "Daft Artist" } },
                            { "id": "wrong_artist", "title": "Golden", "user": { "name": "Other Guy" } },
                            { "id": "orig_42", "title": "Golden", "user": { "name": "Daft Artist" } }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;
        *base_holder.lock().unwrap() = server.base_url();

        let diag = Arc::new(DiagnosticsBuffer::new(64));
        let resolver = StreamResolver::new(test_config(&server.base_url()), diag).unwrap();
        let res = resolver
            .resolve_stream(&make_track("4NRXx6U8ABQ", "Golden", "Daft Artist"), &[])
            .await
            .expect("audius fallback ok");
        assert_eq!(res.source, StreamSource::Audius);
        assert!(
            res.url.contains("/v1/tracks/orig_42/stream"),
            "got {}",
            res.url
        );
    }

    #[tokio::test]
    async fn test_auth_hook_attaches_sapisidhash_and_falls_back_on_auth_expired() {
        let exp = future_unix_secs(3600);
        let saw_auth = Arc::new(AtomicBool::new(false));
        let saw_auth_srv = Arc::clone(&saw_auth);
        let anon_should_fail = Arc::new(AtomicBool::new(false));
        let anon_fail_srv = Arc::clone(&anon_should_fail);

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/player") {
                let auth_hdr = req
                    .headers
                    .get("authorization")
                    .cloned()
                    .unwrap_or_default();
                let cookie_hdr = req.headers.get("cookie").cloned().unwrap_or_default();
                let authuser = req
                    .headers
                    .get("x-goog-authuser")
                    .cloned()
                    .unwrap_or_default();
                if !auth_hdr.is_empty() {
                    assert!(auth_hdr.starts_with("SAPISIDHASH "));
                    assert!(cookie_hdr.contains("super_secret_cookie_val"));
                    assert_eq!(authuser, "1");
                    saw_auth_srv.store(true, Ordering::SeqCst);
                    MockResponse::text(401, "Unauthorized")
                } else if anon_fail_srv.load(Ordering::SeqCst) {
                    MockResponse::json(
                        200,
                        serde_json::json!({ "playabilityStatus": { "status": "UNPLAYABLE" } })
                            .to_string(),
                    )
                } else {
                    MockResponse::json(
                        200,
                        player_ok_json(
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=140&expire={exp}"
                            ),
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=251&expire={exp}"
                            ),
                            "Auth Song",
                            -1.2,
                        ),
                    )
                }
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let diag = Arc::new(DiagnosticsBuffer::new(64));
        let resolver =
            StreamResolver::new(test_config(&server.base_url()), Arc::clone(&diag)).unwrap();
        resolver
            .set_youtube_auth(YouTubeAuthCredentials {
                cookie: "HSID=1; SAPISID=my_secret_sapisid; SID=super_secret_cookie_val"
                    .to_string(),
                sapisid: String::new(),
                authuser: "1".to_string(),
            })
            .unwrap();
        assert!(resolver.youtube_auth_status().is_authenticated);
        assert!(!resolver.youtube_auth_status().auth_expired);

        let track = make_track("4NRXx6U8ABQ", "Auth Song", "Artist");
        let res = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("anon retry ok");
        assert_eq!(res.source, StreamSource::InnerTube);
        assert!(saw_auth.load(Ordering::SeqCst));
        assert!(resolver.youtube_auth_status().auth_expired);
        assert!(!resolver.is_recently_bot_challenged());

        let exported = diag.export_text();
        assert!(!exported.contains("my_secret_sapisid"));
        assert!(!exported.contains("super_secret_cookie_val"));
        assert!(!exported.contains("SAPISIDHASH 1"));

        // Now verify Err(StaveError::AuthExpired) when anonymous + fallbacks fail
        anon_should_fail.store(true, Ordering::SeqCst);
        resolver.clear_cache();
        resolver
            .set_youtube_auth(YouTubeAuthCredentials {
                cookie: "SAPISID=my_secret_sapisid; SID=super_secret_cookie_val".to_string(),
                sapisid: String::new(),
                authuser: "1".to_string(),
            })
            .unwrap();
        let err = resolver.resolve_stream(&track, &[]).await.unwrap_err();
        assert!(matches!(err, StaveError::AuthExpired(_)), "got {err:?}");
    }

    #[tokio::test]
    async fn test_auth_bot_challenge_never_retries_anonymously() {
        let player_calls = Arc::new(AtomicUsize::new(0));
        let player_calls_srv = Arc::clone(&player_calls);
        let piped_ok = Arc::new(AtomicBool::new(false));
        let piped_ok_srv = Arc::clone(&piped_ok);

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/player") {
                player_calls_srv.fetch_add(1, Ordering::SeqCst);
                MockResponse::json(200, login_required_json("Accedi per confermare di non essere un bot"))
            } else if req.target.starts_with("/piped/search") && piped_ok_srv.load(Ordering::SeqCst) {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "items": [{ "url": "/watch?v=4NRXx6U8ABQ" }]
                    })
                    .to_string(),
                )
            } else if req.target.starts_with("/piped/streams/") && piped_ok_srv.load(Ordering::SeqCst) {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "audioStreams": [{ "url": "https://piped.example/stream.m4a", "bitrate": 128000 }]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let diag = Arc::new(DiagnosticsBuffer::new(64));
        let resolver = StreamResolver::new(test_config(&server.base_url()), diag).unwrap();
        resolver
            .set_youtube_auth(YouTubeAuthCredentials {
                cookie: "SAPISID=secret_bot_test".to_string(),
                sapisid: String::new(),
                authuser: "0".to_string(),
            })
            .unwrap();

        let track = make_track("4NRXx6U8ABQ", "Bot Auth", "Artist");
        let err = resolver.resolve_stream(&track, &[]).await.unwrap_err();
        assert!(matches!(err, StaveError::BotChallenge(_)), "got {err:?}");
        assert_eq!(player_calls.load(Ordering::SeqCst), 1);
        assert!(!resolver.youtube_auth_status().auth_expired);
        assert!(resolver.is_recently_bot_challenged());

        // Still falls back to Piped during cooldown without touching YouTube player again
        piped_ok.store(true, Ordering::SeqCst);
        let ok = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("piped fallback ok");
        assert_eq!(ok.source, StreamSource::Piped);
        assert_eq!(player_calls.load(Ordering::SeqCst), 1);
    }

    #[tokio::test]
    async fn test_rejects_non_https_remote_config_and_private_audius_host() {
        let diag = Arc::new(DiagnosticsBuffer::new(64));
        let cfg = StreamConfig {
            remote_config_url: Some("http://127.0.0.1:9999/cfg.json".to_string()),
            allow_insecure_endpoints_for_tests: false,
            ..Default::default()
        };
        let resolver = StreamResolver::new(cfg, diag).unwrap();
        assert!(!resolver.refresh_remote_config_if_needed().await);

        for rejected in [
            "http://api.audius.co",
            "https://127.0.0.1",
            "https://192.168.1.5",
            "https://10.0.0.1",
            "https://172.16.0.1",
            "https://0.0.0.0",
            "https://169.254.169.254",
            "https://[::1]",
            "https://[fc00::1]",
            "https://[fe80::1]",
            "https://[::ffff:127.0.0.1]",
            "https://0.1.2.3",
            "https://100.64.0.1",
            "https://198.18.0.1",
            "https://[64:ff9b::1.2.3.4]",
            "https://[::127.0.0.1]",
            "https://foo.local",
            "https://foo.internal",
        ] {
            assert_eq!(
                validate_public_https_host(rejected, false),
                None,
                "expected reject for {rejected}"
            );
        }
        assert_eq!(
            validate_public_https_host("https://discoveryprovider.audius.co", false),
            Some("https://discoveryprovider.audius.co".to_string())
        );

        assert!(check_redirect_target("http://127.0.0.1:1/evil", 0, false).is_err());
        assert!(check_redirect_target("https://127.0.0.1/evil", 0, false).is_err());
        assert!(check_redirect_target("https://192.168.1.2/x", 0, false).is_err());
        assert!(check_redirect_target("https://discoveryprovider.audius.co/ok", 5, false).is_err());
        assert!(check_redirect_target("https://discoveryprovider.audius.co/ok", 4, false).is_ok());

        // Remote config ignores endpoint override fields
        let parsed = parse_client_profiles_json(
            r#"{"playerUrl":"https://evil.example/player","searchUrl":"https://evil.example/search","baseUrl":"https://evil.example","clients":[{"clientName":"TEST","clientVersion":"1.0","clientIdHeader":"1","userAgent":"UA","playerUrl":"https://evil.example/p"}]}"#,
        );
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0].client_name, "TEST");

        // Final stream URLs returned by Piped/Audius must be validated as public HTTPS
        assert_eq!(
            parse_piped_stream_url(
                r#"{"audioStreams":[{"url":"http://127.0.0.1:8080/a.mp3","bitrate":160000},{"url":"https://192.168.1.2/a.mp3","bitrate":128000}]}"#,
                false
            ),
            None
        );
        assert_eq!(
            parse_piped_stream_url(
                r#"{"audioStreams":[{"url":"http://127.0.0.1:8080/a.mp3","bitrate":256000},{"url":"https://piped-cdn.example/a.m4a","bitrate":128000}]}"#,
                false
            ),
            Some(("https://piped-cdn.example/a.m4a".to_string(), 128_000))
        );
        assert_eq!(
            parse_audius_stream_url(
                "http://127.0.0.1:8080",
                r#"{"data":[{"id":"orig_1","title":"Song","user":{"name":"Artist"}}]}"#,
                "Song",
                "Artist",
                false
            ),
            None
        );
        assert_eq!(
            parse_audius_stream_url(
                "https://192.168.1.2",
                r#"{"data":[{"id":"orig_1","title":"Song","user":{"name":"Artist"}}]}"#,
                "Song",
                "Artist",
                false
            ),
            None
        );
    }

    #[tokio::test]
    async fn test_rejects_malicious_piped_and_audius_ids() {
        for bad_id in ["../evil", "abc?x=1", "abc#frag", "a/b", "a b", ".."] {
            let payload = serde_json::json!({
                "data": [
                    { "id": bad_id, "title": "Song", "user": { "name": "Artist" } }
                ]
            })
            .to_string();
            assert_eq!(
                parse_audius_stream_url(
                    "https://discoveryprovider.audius.co",
                    &payload,
                    "Song",
                    "Artist",
                    false
                ),
                None,
                "expected Audius track_id {bad_id:?} to be rejected"
            );
        }

        for bad_piped in [
            "/watch?v=../evil",
            "/watch?v=abc?x=1",
            "/watch?v=abc#frag",
            "/watch?v=short",
            "/watch?v=12345678901",
        ] {
            let bad_piped_owned = bad_piped.to_string();
            let server = TestHttpServer::start(move |req| {
                if req.target.starts_with("/piped/search") {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "items": [{ "url": bad_piped_owned }]
                        })
                        .to_string(),
                    )
                } else {
                    MockResponse::text(500, "should not be requested")
                }
            })
            .await;

            let mut cfg = test_config(&server.base_url());
            cfg.piped_instances = vec![format!("{}/piped/", server.base_url())];
            cfg.bot_cooldown = Duration::from_secs(120);
            let diag = Arc::new(DiagnosticsBuffer::new(64));
            let resolver = StreamResolver::new(cfg, diag).unwrap();

            let result = resolver
                .resolve_piped_stream(
                    None,
                    "Song Artist",
                    "Song",
                    "",
                    0,
                    AudioQualityPreference::Auto,
                    Instant::now(),
                )
                .await;
            assert!(
                result.is_none(),
                "expected Piped url {bad_piped:?} to be rejected"
            );
            let reqs = server.requests();
            assert!(
                reqs.iter().all(|r| r.target.starts_with("/piped/search")),
                "unexpected request for {bad_piped:?}: {:?}",
                reqs.iter().map(|r| &r.target).collect::<Vec<_>>()
            );
        }
    }

    #[tokio::test]
    async fn test_piped_skips_non_matching_first_item_and_audius_evicts_failed_host() {
        // Part 1: Piped skips non-matching first item and selects matching second item.
        let piped_server = TestHttpServer::start(|req| {
            if req.target.starts_with("/piped/search") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "items": [
                            { "url": "/watch?v=aaaaaaaaaaa", "title": "Completely Different Track" },
                            { "url": "/watch?v=4NRXx6U8ABQ", "title": "Blinding Lights (Official Audio)" }
                        ]
                    })
                    .to_string(),
                )
            } else if req.target == "/piped/streams/4NRXx6U8ABQ" {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "audioStreams": [{ "url": "https://piped-ok.example/a.m4a", "bitrate": 128000 }]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(404, "unexpected")
            }
        })
        .await;

        let diag = Arc::new(DiagnosticsBuffer::new(64));
        let piped_resolver =
            StreamResolver::new(test_config(&piped_server.base_url()), diag).unwrap();
        let piped_res = piped_resolver
            .resolve_piped_stream(
                None,
                "Blinding Lights The Weeknd",
                "Blinding Lights",
                "",
                0,
                AudioQualityPreference::Auto,
                Instant::now(),
            )
            .await
            .expect("piped should skip non-matching item 1 and pick item 2");
        assert_eq!(piped_res.url, "https://piped-ok.example/a.m4a");
        assert!(piped_server
            .requests()
            .iter()
            .all(|r| r.target != "/piped/streams/aaaaaaaaaaa"));

        // Part 2: Audius evicts cached failing host on HTTP 500 and falls back to audius_fallback_host.
        let discovery_calls = Arc::new(AtomicUsize::new(0));
        let discovery_calls_srv = Arc::clone(&discovery_calls);
        let base_holder = Arc::new(std::sync::Mutex::new(String::new()));
        let base_srv = Arc::clone(&base_holder);

        let audius_server = TestHttpServer::start(move |req| {
            let base = base_srv.lock().unwrap().clone();
            if req.target.starts_with("/audius_discovery") {
                discovery_calls_srv.fetch_add(1, Ordering::SeqCst);
                MockResponse::json(
                    200,
                    serde_json::json!({ "data": [format!("{base}/audius_bad")] }).to_string(),
                )
            } else if req.target.starts_with("/audius_bad/v1/tracks/search") {
                MockResponse::text(500, "boom")
            } else if req.target.starts_with("/audius_fallback/v1/tracks/search") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "data": [
                            { "id": "fb_99", "title": "Golden", "user": { "name": "Daft Artist" } }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;
        *base_holder.lock().unwrap() = audius_server.base_url();

        let mut cfg = test_config(&audius_server.base_url());
        cfg.audius_fallback_host = format!("{}/audius_fallback", audius_server.base_url());
        let audius_resolver =
            StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(64))).unwrap();
        let track = make_track("dz_1", "Golden", "Daft Artist");

        let res1 = audius_resolver
            .resolve_audius_stream(&track, Instant::now())
            .await
            .expect("audius should fall back after HTTP 500");
        assert!(res1.url.contains("/audius_fallback/v1/tracks/fb_99/stream"));
        assert_eq!(discovery_calls.load(Ordering::SeqCst), 1);

        // Cache was evicted on 500, so next resolve re-discovers.
        let _ = audius_resolver
            .resolve_audius_stream(&track, Instant::now())
            .await;
        assert_eq!(discovery_calls.load(Ordering::SeqCst), 2);
    }

    #[tokio::test]
    async fn test_client_user_agent_lookup() {
        let server = TestHttpServer::start(|req| {
            if req.target == "/remote_clients.json" {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "clients": [
                            {
                                "clientName": "IOS_PRODUCER",
                                "clientVersion": "9.9.9",
                                "clientIdHeader": "92",
                                "userAgent": "RemoteProducerUA/9.9"
                            },
                            {
                                "clientName": "CUSTOM_CLIENT",
                                "clientVersion": "1.0",
                                "clientIdHeader": "55",
                                "userAgent": "CustomClientUA/1.0"
                            }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(404, "missing")
            }
        })
        .await;

        let mut cfg = test_config(&server.base_url());
        cfg.remote_config_url = Some(format!("{}/remote_clients.json", server.base_url()));
        let resolver = StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(32))).unwrap();

        // Before remote config refresh: falls back to default_client_profiles()
        let default_ios = default_client_profiles()
            .into_iter()
            .find(|p| p.client_name == "IOS_PRODUCER")
            .unwrap()
            .user_agent;
        assert_eq!(
            resolver.client_user_agent_for("ios_producer").as_deref(),
            Some(default_ios.as_str())
        );
        assert_eq!(resolver.client_user_agent_for("NO_SUCH_CLIENT"), None);

        // After remote config refresh: prefers remote profiles, falls back to defaults
        assert!(resolver.refresh_remote_config_if_needed().await);
        assert_eq!(
            resolver.client_user_agent_for("ios_producer").as_deref(),
            Some("RemoteProducerUA/9.9")
        );
        assert_eq!(
            resolver.client_user_agent_for("custom_client").as_deref(),
            Some("CustomClientUA/1.0")
        );
        assert!(resolver.client_user_agent_for("visionos").is_some());
    }

    #[tokio::test]
    async fn test_read_bounded_text_rejects_oversized_response() {
        use tokio::io::AsyncWriteExt;
        use tokio::net::TcpListener;

        let server = TestHttpServer::start(|req| {
            if req.target == "/ok" {
                MockResponse::text(200, "0123456789abcdef")
            } else {
                MockResponse::text(200, "0123456789abcdefX")
            }
        })
        .await;

        let client = reqwest::Client::new();
        let ok_resp = client
            .get(format!("{}/ok", server.base_url()))
            .send()
            .await
            .unwrap();
        assert_eq!(
            read_bounded_text(ok_resp, 16).await.unwrap(),
            "0123456789abcdef"
        );

        let too_big_resp = client
            .get(format!("{}/big", server.base_url()))
            .send()
            .await
            .unwrap();
        assert!(read_bounded_text(too_big_resp, 16).await.is_err());

        // Chunked response without Content-Length header
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut stream, _)) = listener.accept().await {
                let mut tmp = [0u8; 512];
                let _ = tokio::io::AsyncReadExt::read(&mut stream, &mut tmp).await;
                let payload = concat!(
                    "HTTP/1.1 200 OK\r\n",
                    "Transfer-Encoding: chunked\r\n",
                    "Connection: close\r\n\r\n",
                    "a\r\n0123456789\r\n",
                    "a\r\n0123456789\r\n",
                    "0\r\n\r\n"
                );
                let _ = stream.write_all(payload.as_bytes()).await;
            }
        });
        let chunked_resp = client
            .get(format!("http://{addr}/chunked"))
            .send()
            .await
            .unwrap();
        assert!(chunked_resp.content_length().is_none());
        assert!(read_bounded_text(chunked_resp, 16).await.is_err());
    }

    #[tokio::test]
    async fn test_audio_quality_selection_innertube_and_piped() {
        let server = TestHttpServer::start(|req| {
            if req.target.starts_with("/youtubei/v1/player") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "playabilityStatus": { "status": "OK" },
                        "videoDetails": { "title": "Quality Song" },
                        "streamingData": {
                            "adaptiveFormats": [
                                { "itag": 250, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 70000, "url": "https://cdn.example/250" },
                                { "itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "url": "https://cdn.example/140" },
                                { "itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "url": "https://cdn.example/251" },
                                { "itag": 141, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 256000, "url": "https://cdn.example/141" }
                            ],
                            "formats": [
                                { "itag": 18, "bitrate": 128000, "url": "https://cdn.example/18" }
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

        let diag = Arc::new(DiagnosticsBuffer::new(32));
        let resolver =
            StreamResolver::new(test_config(&server.base_url()), diag).expect("resolver");
        let track = make_track("dQw4w9WgXcQ", "Quality Song", "Artist");

        let medium = resolver
            .resolve_stream_with_quality(&track, &[], AudioQualityPreference::Medium)
            .await
            .expect("medium");
        assert_eq!(medium.itag, 250);
        assert_eq!(medium.url, "https://cdn.example/250");

        // Cache isolation: High must NOT return the cached Medium result.
        let high = resolver
            .resolve_stream_with_quality(&track, &[], AudioQualityPreference::High)
            .await
            .expect("high");
        assert_eq!(high.itag, 141);
        assert_eq!(high.url, "https://cdn.example/141");

        // Auto keeps existing compatibility priority: itag 140 first.
        let auto = resolver
            .resolve_stream_with_quality(&track, &[], AudioQualityPreference::Auto)
            .await
            .expect("auto");
        assert_eq!(auto.itag, 140);
        assert_eq!(auto.url, "https://cdn.example/140");

        // Piped quality selection: Medium chooses <= 96 kbps, High/Auto chooses highest bitrate.
        let piped_json = serde_json::json!({
            "audioStreams": [
                { "url": "https://piped.example/low", "bitrate": 48000 },
                { "url": "https://piped.example/med", "bitrate": 80000 },
                { "url": "https://piped.example/high", "bitrate": 160000 }
            ]
        })
        .to_string();
        assert_eq!(
            parse_piped_stream_url_for_quality(&piped_json, true, AudioQualityPreference::Medium),
            Some(("https://piped.example/med".to_string(), 80000))
        );
        assert_eq!(
            parse_piped_stream_url_for_quality(&piped_json, true, AudioQualityPreference::High),
            Some(("https://piped.example/high".to_string(), 160000))
        );
        assert_eq!(
            parse_piped_stream_url_for_quality(&piped_json, true, AudioQualityPreference::Auto),
            Some(("https://piped.example/high".to_string(), 160000))
        );
    }

    #[test]
    fn test_stream_resolver_rejects_insecure_or_private_innertube_endpoints() {
        let invalid_urls = [
            "http://www.youtube.com/x",
            "https://127.0.0.1/x",
            "https://169.254.169.254/latest",
            "",
        ];
        for bad in invalid_urls {
            let mut cfg = StreamConfig {
                allow_insecure_endpoints_for_tests: false,
                ..Default::default()
            };
            cfg.player_url = bad.to_string();
            assert!(
                matches!(
                    StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(8))),
                    Err(StaveError::InvalidInput(_))
                ),
                "expected InvalidInput for player_url={bad:?}"
            );

            let mut cfg = StreamConfig {
                allow_insecure_endpoints_for_tests: false,
                ..Default::default()
            };
            cfg.search_url = bad.to_string();
            assert!(
                matches!(
                    StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(8))),
                    Err(StaveError::InvalidInput(_))
                ),
                "expected InvalidInput for search_url={bad:?}"
            );

            let mut cfg = StreamConfig {
                allow_insecure_endpoints_for_tests: false,
                ..Default::default()
            };
            cfg.visitor_data_url = bad.to_string();
            assert!(
                matches!(
                    StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(8))),
                    Err(StaveError::InvalidInput(_))
                ),
                "expected InvalidInput for visitor_data_url={bad:?}"
            );
        }

        assert!(StreamResolver::with_defaults(Arc::new(DiagnosticsBuffer::new(8))).is_ok());

        let local_test_cfg = StreamConfig {
            player_url: "http://127.0.0.1:8080/x".to_string(),
            search_url: "http://127.0.0.1:8080/x".to_string(),
            visitor_data_url: "http://127.0.0.1:8080/x".to_string(),
            allow_insecure_endpoints_for_tests: true,
            ..Default::default()
        };
        assert!(StreamResolver::new(local_test_cfg, Arc::new(DiagnosticsBuffer::new(8))).is_ok());
    }

    #[test]
    fn test_ssrf_blocks_userinfo_and_special_ipv4_ipv6_ranges() {
        for rejected in [
            "https://user:pass@cdn.example/audio.m4a",
            "https://user@cdn.example/audio.m4a",
            "https://[2002:7f00:0001::1]/audio.m4a",
            "https://[2002:a9fe:a9fe::1]/latest",
            "https://[64:ff9b:1::127.0.0.1]/x",
            "https://[::ffff:0:127.0.0.1]/x",
            "https://[2001:db8::1]/x",
            "https://[fec0::1]/x",
            "https://[100::1]/x",
            "https://240.0.0.1/x",
            "https://192.0.0.1/x",
        ] {
            assert_eq!(
                validate_public_https_host(rejected, false),
                None,
                "expected reject for {rejected}"
            );
        }

        assert_eq!(
            validate_public_https_host("http://user:pass@127.0.0.1:8080/x", true),
            None
        );
        assert!(check_redirect_target("https://user:pass@cdn.example/a", 0, false).is_err());
        assert_eq!(
            parse_piped_stream_url(
                r#"{"audioStreams":[{"url":"https://user:pass@cdn.example/a.m4a","bitrate":128000}]}"#,
                false
            ),
            None
        );

        assert!(validate_public_https_host("https://[2606:4700:4700::1111]/ok", false).is_some());
        assert!(validate_public_https_host("https://1.1.1.1/ok", false).is_some());
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn test_concurrent_bot_challenge_stops_inflight_sibling_retries_and_uses_piped() {
        use std::sync::Condvar;

        #[derive(Default)]
        struct BarrierState {
            arrived: usize,
            a_done: bool,
        }

        let sync = Arc::new((Mutex::new(BarrierState::default()), Condvar::new()));
        let sync_srv = Arc::clone(&sync);

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/player") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let vid = body["videoId"].as_str().unwrap_or("");
                let (lock, cvar) = &*sync_srv;
                let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
                st.arrived += 1;
                cvar.notify_all();
                let (mut st, _) = cvar
                    .wait_timeout_while(st, Duration::from_secs(5), |s| s.arrived < 2)
                    .unwrap_or_else(|e| e.into_inner());
                if vid == "aaaaaaaaaaa" {
                    MockResponse::json(
                        200,
                        login_required_json("Sign in to confirm you're not a bot"),
                    )
                } else {
                    st = cvar
                        .wait_timeout_while(st, Duration::from_secs(5), |s| !s.a_done)
                        .unwrap_or_else(|e| e.into_inner())
                        .0;
                    drop(st);
                    MockResponse::json(
                        200,
                        serde_json::json!({ "playabilityStatus": { "status": "UNPLAYABLE" } })
                            .to_string(),
                    )
                }
            } else if req.target.starts_with("/piped/search") && req.target.contains("TrackB") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "items": [{ "url": "/watch?v=ccccccccccc", "title": "TrackB" }]
                    })
                    .to_string(),
                )
            } else if req.target == "/piped/streams/ccccccccccc" {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "audioStreams": [{ "url": "https://piped-b.example/audio.m4a", "bitrate": 128000 }]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "unavailable")
            }
        })
        .await;

        let resolver = Arc::new(
            StreamResolver::new(
                test_config(&server.base_url()),
                Arc::new(DiagnosticsBuffer::new(64)),
            )
            .unwrap(),
        );
        let track_a = make_track("aaaaaaaaaaa", "TrackA", "ArtistA");
        let track_b = make_track("bbbbbbbbbbb", "TrackB", "ArtistB");

        let resolver_a = Arc::clone(&resolver);
        let resolver_b = Arc::clone(&resolver);
        let sync_a = Arc::clone(&sync);
        let task_a = async move {
            let res = resolver_a.resolve_stream(&track_a, &[]).await;
            let (lock, cvar) = &*sync_a;
            let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
            st.a_done = true;
            cvar.notify_all();
            res
        };
        let (res_a, res_b) = tokio::join!(task_a, resolver_b.resolve_stream(&track_b, &[]));

        assert!(
            matches!(res_a, Err(StaveError::BotChallenge(_))),
            "expected BotChallenge for track_a, got {res_a:?}"
        );
        let ok_b = res_b.expect("track_b should fall back to Piped");
        assert_eq!(ok_b.source, StreamSource::Piped);
        assert!(resolver.is_recently_bot_challenged());

        let reqs = server.requests();
        let player_b_calls = reqs
            .iter()
            .filter(|r| {
                r.target.starts_with("/youtubei/v1/player")
                    && serde_json::from_slice::<serde_json::Value>(&r.body)
                        .ok()
                        .and_then(|v| v["videoId"].as_str().map(str::to_string))
                        .as_deref()
                        == Some("bbbbbbbbbbb")
            })
            .count();
        assert_eq!(player_b_calls, 1, "sibling must stop after bot challenge");
        assert_eq!(
            reqs.iter()
                .filter(|r| r.target.starts_with("/sw.js_data"))
                .count(),
            0
        );
        assert_eq!(
            reqs.iter()
                .filter(|r| r.target.starts_with("/youtubei/v1/search"))
                .count(),
            0
        );
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn test_stale_inflight_ok_does_not_clear_newer_bot_challenge_cooldown() {
        use std::sync::Condvar;

        #[derive(Default)]
        struct BarrierState {
            arrived: usize,
            a_done: bool,
        }

        let exp = future_unix_secs(3600);
        let sync = Arc::new((Mutex::new(BarrierState::default()), Condvar::new()));
        let sync_srv = Arc::clone(&sync);

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/player") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let vid = body["videoId"].as_str().unwrap_or("");
                let (lock, cvar) = &*sync_srv;
                let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
                st.arrived += 1;
                cvar.notify_all();
                let (st, _) = cvar
                    .wait_timeout_while(st, Duration::from_secs(5), |s| s.arrived < 2)
                    .unwrap_or_else(|e| e.into_inner());
                if vid == "aaaaaaaaaaa" {
                    MockResponse::json(
                        200,
                        login_required_json("Sign in to confirm you're not a bot"),
                    )
                } else {
                    let _st = cvar
                        .wait_timeout_while(st, Duration::from_secs(5), |s| !s.a_done)
                        .unwrap_or_else(|e| e.into_inner())
                        .0;
                    MockResponse::json(
                        200,
                        player_ok_json(
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=140&expire={exp}"
                            ),
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=251&expire={exp}"
                            ),
                            "TrackB",
                            -1.0,
                        ),
                    )
                }
            } else {
                MockResponse::text(503, "unavailable")
            }
        })
        .await;

        let resolver = Arc::new(
            StreamResolver::new(
                test_config(&server.base_url()),
                Arc::new(DiagnosticsBuffer::new(64)),
            )
            .unwrap(),
        );
        let track_a = make_track("aaaaaaaaaaa", "TrackA", "ArtistA");
        let track_b = make_track("bbbbbbbbbbb", "TrackB", "ArtistB");

        let resolver_a = Arc::clone(&resolver);
        let resolver_b = Arc::clone(&resolver);
        let sync_a = Arc::clone(&sync);
        let task_a = async move {
            let res = resolver_a.resolve_stream(&track_a, &[]).await;
            let (lock, cvar) = &*sync_a;
            let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
            st.a_done = true;
            cvar.notify_all();
            res
        };
        let (res_a, res_b) = tokio::join!(task_a, resolver_b.resolve_stream(&track_b, &[]));

        assert!(matches!(res_a, Err(StaveError::BotChallenge(_))));
        let ok_b = res_b.expect("stale ok stream should succeed");
        assert_eq!(ok_b.source, StreamSource::InnerTube);
        assert!(
            resolver.is_recently_bot_challenged(),
            "stale in-flight OK must not clear a newer bot-challenge cooldown"
        );
    }

    #[tokio::test]
    async fn test_stream_resolver_propagates_network_error_on_outage_and_preserves_fallbacks() {
        // Case A: 503 on InnerTube search/player with public fallbacks disabled -> Network
        {
            let server =
                TestHttpServer::start(|_| MockResponse::text(503, "service unavailable")).await;
            let mut cfg = test_config(&server.base_url());
            cfg.enable_public_fallbacks = false;
            let resolver = StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(32))).unwrap();

            let vid_err = resolver
                .resolve_video_id(&make_track("dz_1", "Song", "Artist"))
                .await
                .expect_err("resolve_video_id should fail with Network on 503");
            assert!(
                matches!(vid_err, StaveError::Network(_)),
                "expected Network for resolve_video_id, got {vid_err:?}"
            );

            let search_stream_err = resolver
                .resolve_stream(&make_track("dz_1", "Song", "Artist"), &[])
                .await
                .expect_err("resolve_stream (search) should fail with Network on 503");
            assert!(
                matches!(search_stream_err, StaveError::Network(_)),
                "expected Network for search+player, got {search_stream_err:?}"
            );

            let direct_stream_err = resolver
                .resolve_stream(&make_track("4NRXx6U8ABQ", "Song", "Artist"), &[])
                .await
                .expect_err("resolve_stream (direct id) should fail with Network on 503");
            assert!(
                matches!(direct_stream_err, StaveError::Network(_)),
                "expected Network for direct player, got {direct_stream_err:?}"
            );
        }

        // Case B: 503 on InnerTube with public fallbacks enabled -> Piped succeeds
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/piped/search") {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "items": [{ "url": "/watch?v=4NRXx6U8ABQ", "title": "Song" }]
                        })
                        .to_string(),
                    )
                } else if req.target == "/piped/streams/4NRXx6U8ABQ" {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "audioStreams": [{ "url": "https://piped-fb.example/audio.m4a", "bitrate": 128000 }]
                        })
                        .to_string(),
                    )
                } else {
                    MockResponse::text(503, "down")
                }
            })
            .await;

            let resolver = StreamResolver::new(
                test_config(&server.base_url()),
                Arc::new(DiagnosticsBuffer::new(32)),
            )
            .unwrap();
            let res = resolver
                .resolve_stream(&make_track("4NRXx6U8ABQ", "Song", "Artist"), &[])
                .await
                .expect("Piped fallback should succeed during InnerTube 503");
            assert_eq!(res.source, StreamSource::Piped);
        }

        // Case C: Clean 200 UNPLAYABLE / empty search -> still NotFound
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/youtubei/v1/player") {
                    MockResponse::json(
                        200,
                        serde_json::json!({ "playabilityStatus": { "status": "UNPLAYABLE" } })
                            .to_string(),
                    )
                } else if req.target.starts_with("/youtubei/v1/search") {
                    MockResponse::json(200, "{}")
                } else {
                    MockResponse::text(503, "down")
                }
            })
            .await;
            let mut cfg = test_config(&server.base_url());
            cfg.enable_public_fallbacks = false;
            let resolver = StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(32))).unwrap();

            let err = resolver
                .resolve_stream(&make_track("4NRXx6U8ABQ", "Song", "Artist"), &[])
                .await
                .expect_err("UNPLAYABLE should still yield NotFound");
            assert!(
                matches!(err, StaveError::NotFound(_)),
                "expected NotFound for clean UNPLAYABLE, got {err:?}"
            );
        }
    }

    #[tokio::test]
    async fn test_exclude_clients_honored_by_public_fallbacks_and_failure_reporting() {
        let base_holder = Arc::new(Mutex::new(String::new()));
        let base_srv = Arc::clone(&base_holder);
        let server = TestHttpServer::start(move |req| {
            let base = base_srv.lock().unwrap_or_else(|e| e.into_inner()).clone();
            if req.target.starts_with("/youtubei/v1/player") {
                MockResponse::json(
                    200,
                    serde_json::json!({ "playabilityStatus": { "status": "UNPLAYABLE" } })
                        .to_string(),
                )
            } else if req.target.starts_with("/youtubei/v1/search") {
                MockResponse::json(200, "{}")
            } else if req.target.starts_with("/piped/search") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "items": [{ "url": "/watch?v=4NRXx6U8ABQ", "title": "Golden" }]
                    })
                    .to_string(),
                )
            } else if req.target == "/piped/streams/4NRXx6U8ABQ" {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "audioStreams": [{ "url": "https://piped-cdn.example/audio.m4a", "bitrate": 128000 }]
                    })
                    .to_string(),
                )
            } else if req.target.starts_with("/audius_discovery") {
                MockResponse::json(
                    200,
                    serde_json::json!({ "data": [format!("{base}/audius")] }).to_string(),
                )
            } else if req.target.starts_with("/audius/v1/tracks/search") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "data": [
                            { "id": "orig_42", "title": "Golden", "user": { "name": "Daft Artist" } }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;
        *base_holder.lock().unwrap_or_else(|e| e.into_inner()) = server.base_url();

        let resolver = StreamResolver::new(
            test_config(&server.base_url()),
            Arc::new(DiagnosticsBuffer::new(32)),
        )
        .unwrap();
        let track = make_track("4NRXx6U8ABQ", "Golden", "Daft Artist");

        let res1 = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("piped should resolve");
        assert_eq!(res1.source, StreamSource::Piped);
        assert_eq!(res1.client_name, "PIPED");
        assert_eq!(
            resolver.report_stream_failure(Some(&track.id), Some(&res1.url)),
            Some("PIPED".to_string())
        );

        let before_call2 = server.requests().len();
        let res2 = resolver
            .resolve_stream(&track, &["PIPED".to_string()])
            .await
            .expect("excluding PIPED should fall through to Audius");
        assert_eq!(res2.source, StreamSource::Audius);
        assert_eq!(res2.client_name, "AUDIUS");
        assert!(
            !server.requests()[before_call2..]
                .iter()
                .any(|r| r.target.starts_with("/piped/")),
            "must not call Piped when excluded"
        );
        assert_eq!(
            resolver.report_stream_failure(Some(&track.id), Some(&res2.url)),
            Some("AUDIUS".to_string())
        );

        let before_call3 = server.requests().len();
        let err3 = resolver
            .resolve_stream(&track, &["PIPED".to_string(), "AUDIUS".to_string()])
            .await
            .expect_err("excluding both PIPED and AUDIUS should fail with NotFound");
        assert!(matches!(err3, StaveError::NotFound(_)), "got {err3:?}");
        let call3_reqs = &server.requests()[before_call3..];
        assert!(
            !call3_reqs.iter().any(|r| r.target.starts_with("/piped/")),
            "must not call Piped when excluded"
        );
        assert!(
            !call3_reqs.iter().any(|r| r.target.starts_with("/audius")),
            "must not call Audius when excluded"
        );
    }

    #[tokio::test]
    async fn test_audius_requires_title_match_and_skips_discovery_when_artist_empty() {
        let wrong_only = serde_json::json!({
            "data": [
                { "id": "wrong_1", "title": "Starboy", "user": { "name": "The Weeknd" } }
            ]
        })
        .to_string();
        assert_eq!(
            parse_audius_stream_url(
                "https://discoveryprovider.audius.co",
                &wrong_only,
                "Blinding Lights",
                "The Weeknd",
                false
            ),
            None
        );

        let mixed = serde_json::json!({
            "data": [
                { "id": "wrong_1", "title": "Starboy", "user": { "name": "The Weeknd" } },
                { "id": "right_2", "title": "Blinding Lights", "user": { "name": "The Weeknd" } }
            ]
        })
        .to_string();
        let chosen = parse_audius_stream_url(
            "https://discoveryprovider.audius.co",
            &mixed,
            "Blinding Lights",
            "The Weeknd",
            false,
        )
        .expect("should pick matching title");
        assert!(chosen.contains("/v1/tracks/right_2/stream"), "got {chosen}");

        let server = TestHttpServer::start(|_| MockResponse::text(200, "{}")).await;
        let resolver = StreamResolver::new(
            test_config(&server.base_url()),
            Arc::new(DiagnosticsBuffer::new(16)),
        )
        .unwrap();
        let res = resolver
            .resolve_audius_stream(&make_track("dz_1", "Song", ""), Instant::now())
            .await;
        assert!(res.is_none());
        assert!(
            !server
                .requests()
                .iter()
                .any(|r| r.target.starts_with("/audius_discovery")),
            "must skip Audius discovery when artist is empty"
        );
    }

    #[test]
    fn test_unicode_title_matching_preserves_non_latin_and_latin_accents() {
        assert!(!is_candidate_title_match(
            "夜に駆ける",
            Some("Completely Different Song")
        ));
        assert!(is_candidate_title_match(
            "夜に駆ける",
            Some("YOASOBI「夜に駆ける」Official Music Video")
        ));
        assert!(!is_candidate_title_match("が", Some("か")));
        assert!(is_candidate_title_match(
            "OLÈ",
            Some("Olé (Official Video)")
        ));
        assert!(is_candidate_title_match("Però", Some("Pero")));
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn test_stale_401_does_not_expire_freshly_updated_youtube_auth() {
        use std::sync::Condvar;

        #[derive(Default)]
        struct AuthRaceState {
            saw_old: bool,
            updated_auth: bool,
        }

        let exp = future_unix_secs(3600);
        let sync = Arc::new((Mutex::new(AuthRaceState::default()), Condvar::new()));
        let sync_srv = Arc::clone(&sync);

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/player") {
                let cookie_hdr = req.headers.get("cookie").cloned().unwrap_or_default();
                if cookie_hdr.contains("old_sapisid_test_1") {
                    let (lock, cvar) = &*sync_srv;
                    let mut st = lock.lock().unwrap_or_else(|e| e.into_inner());
                    st.saw_old = true;
                    cvar.notify_all();
                    let _st = cvar
                        .wait_timeout_while(st, Duration::from_secs(5), |s| !s.updated_auth)
                        .unwrap_or_else(|e| e.into_inner())
                        .0;
                    MockResponse::text(401, "Unauthorized")
                } else if cookie_hdr.contains("new_sapisid_test_2") {
                    MockResponse::json(
                        200,
                        player_ok_json(
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=140&expire={exp}"
                            ),
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=251&expire={exp}"
                            ),
                            "Auth Race",
                            -1.0,
                        ),
                    )
                } else {
                    MockResponse::text(503, "unexpected unauthenticated call")
                }
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let diag = Arc::new(DiagnosticsBuffer::new(64));
        let resolver = Arc::new(
            StreamResolver::new(test_config(&server.base_url()), Arc::clone(&diag)).unwrap(),
        );
        resolver
            .set_youtube_auth(YouTubeAuthCredentials {
                cookie: "SAPISID=old_sapisid_test_1".to_string(),
                sapisid: String::new(),
                authuser: "0".to_string(),
            })
            .unwrap();

        let track = make_track("4NRXx6U8ABQ", "Auth Race", "Artist");
        let resolver_task = Arc::clone(&resolver);
        let handle = tokio::spawn(async move { resolver_task.resolve_stream(&track, &[]).await });

        {
            let (lock, cvar) = &*sync;
            let st = lock.lock().unwrap_or_else(|e| e.into_inner());
            let (mut st, timeout) = cvar
                .wait_timeout_while(st, Duration::from_secs(5), |s| !s.saw_old)
                .unwrap_or_else(|e| e.into_inner());
            assert!(
                !timeout.timed_out(),
                "timed out waiting for initial auth request"
            );
            resolver
                .set_youtube_auth(YouTubeAuthCredentials {
                    cookie: "SAPISID=new_sapisid_test_2".to_string(),
                    sapisid: String::new(),
                    authuser: "0".to_string(),
                })
                .unwrap();
            st.updated_auth = true;
            cvar.notify_all();
        }

        let res = handle
            .await
            .expect("join resolve task")
            .expect("retry with updated auth should succeed");
        assert_eq!(res.source, StreamSource::InnerTube);
        assert_eq!(
            resolver.youtube_auth_status(),
            YouTubeAuthStatus {
                is_authenticated: true,
                auth_expired: false,
            }
        );

        let exported = diag.export_text();
        assert!(!exported.contains("old_sapisid_test_1"));
        assert!(!exported.contains("new_sapisid_test_2"));
    }

    #[test]
    fn test_title_matching_enforces_word_boundaries_for_latin_and_supports_cjk_without_spaces() {
        assert!(!is_candidate_title_match("One", Some("Someone Like You")));
        assert!(!is_candidate_title_match("Me", Some("Remember")));
        assert!(!is_candidate_title_match("Go", Some("Good Days")));

        assert!(is_candidate_title_match(
            "One",
            Some("One (Official Video)")
        ));
        assert!(is_candidate_title_match("Me", Some("Me (Live)")));

        assert!(is_candidate_title_match("夜に駆ける", Some("夜に駆ける")));
        assert!(is_candidate_title_match(
            "夜に駆ける",
            Some("YOASOBI夜に駆けるMV")
        ));
        assert!(!is_candidate_title_match("夜に駆ける", Some("群青")));
        assert!(is_candidate_title_match("が", Some("が")));
        assert!(!is_candidate_title_match("が", Some("ありがとう")));
    }

    #[tokio::test]
    async fn test_resolve_stream_rejects_empty_track_and_skips_innertube_when_all_clients_excluded()
    {
        // Part A: empty track inputs fail immediately with InvalidInput and 0 HTTP calls
        {
            let server = TestHttpServer::start(|_| MockResponse::text(500, "unexpected")).await;
            let mut cfg = test_config(&server.base_url());
            cfg.remote_config_url = Some(format!("{}/remote_cfg.json", server.base_url()));
            let resolver = StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(16))).unwrap();

            assert!(matches!(
                resolver.resolve_stream(&Track::default(), &[]).await,
                Err(StaveError::InvalidInput(_))
            ));
            assert!(matches!(
                resolver
                    .resolve_stream(&make_track("dz_1", "  ", "  "), &[])
                    .await,
                Err(StaveError::InvalidInput(_))
            ));
            assert!(
                server.requests().is_empty(),
                "empty track must make 0 HTTP calls, got {:?}",
                server
                    .requests()
                    .iter()
                    .map(|r| &r.target)
                    .collect::<Vec<_>>()
            );
        }

        // Part B: all InnerTube clients excluded -> 0 search/player/visitor calls, goes to fallback
        {
            let server = TestHttpServer::start(|req| {
                if req.target.starts_with("/piped/search") {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "items": [{ "url": "/watch?v=4NRXx6U8ABQ", "title": "Golden" }]
                        })
                        .to_string(),
                    )
                } else if req.target == "/piped/streams/4NRXx6U8ABQ" {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "audioStreams": [{ "url": "https://piped-ex.example/audio.m4a", "bitrate": 128000 }]
                        })
                        .to_string(),
                    )
                } else {
                    MockResponse::text(500, "unexpected innertube request")
                }
            })
            .await;

            let resolver = StreamResolver::new(
                test_config(&server.base_url()),
                Arc::new(DiagnosticsBuffer::new(16)),
            )
            .unwrap();
            let res = resolver
                .resolve_stream(
                    &make_track("dz_99", "Golden", "Artist"),
                    &["IOS_PRODUCER".to_string(), "VISIONOS".to_string()],
                )
                .await
                .expect("should fall back to Piped when all InnerTube profiles are excluded");
            assert_eq!(res.source, StreamSource::Piped);

            let reqs = server.requests();
            assert!(
                !reqs.iter().any(|r| r.target.starts_with("/youtubei/v1/")),
                "must not call InnerTube search/player when all profiles excluded"
            );
            assert!(
                !reqs.iter().any(|r| r.target.starts_with("/sw.js_data")),
                "must not fetch visitor data when all profiles excluded"
            );
        }
    }

    #[tokio::test]
    async fn test_remote_config_uses_short_error_backoff_and_full_ttl_on_success() {
        let calls = Arc::new(AtomicUsize::new(0));
        let calls_srv = Arc::clone(&calls);
        let server = TestHttpServer::start(move |req| {
            if req.target == "/remote_clients.json" {
                let n = calls_srv.fetch_add(1, Ordering::SeqCst) + 1;
                match n {
                    1 => MockResponse::text(503, "temporary outage"),
                    2 => MockResponse::json(
                        200,
                        serde_json::json!({
                            "clients": [{
                                "clientName": "REMOTE_V1",
                                "clientVersion": "1.0",
                                "clientIdHeader": "1",
                                "userAgent": "RemoteUA/1"
                            }]
                        })
                        .to_string(),
                    ),
                    _ => MockResponse::json(
                        200,
                        serde_json::json!({
                            "clients": [{
                                "clientName": "REMOTE_V2",
                                "clientVersion": "2.0",
                                "clientIdHeader": "2",
                                "userAgent": "RemoteUA/2"
                            }]
                        })
                        .to_string(),
                    ),
                }
            } else {
                MockResponse::text(404, "missing")
            }
        })
        .await;

        let mut cfg = test_config(&server.base_url());
        cfg.remote_config_url = Some(format!("{}/remote_clients.json", server.base_url()));
        cfg.remote_config_ttl = Duration::from_secs(6 * 60 * 60);
        let resolver = StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(32))).unwrap();
        let t0 = Instant::now();

        // Call 1: 503 -> false, calls == 1
        assert!(!resolver.refresh_remote_config_if_needed_at(t0).await);
        assert_eq!(calls.load(Ordering::SeqCst), 1);

        // Call 2: within 5 min error backoff -> false, calls == 1
        assert!(
            !resolver
                .refresh_remote_config_if_needed_at(t0 + Duration::from_secs(60))
                .await
        );
        assert_eq!(calls.load(Ordering::SeqCst), 1);

        // Call 3: past 5 min error backoff -> retries and succeeds with REMOTE_V1
        assert!(
            resolver
                .refresh_remote_config_if_needed_at(t0 + Duration::from_secs(6 * 60))
                .await
        );
        assert_eq!(calls.load(Ordering::SeqCst), 2);
        assert_eq!(
            resolver.client_user_agent_for("REMOTE_V1").as_deref(),
            Some("RemoteUA/1")
        );

        // Call 4: within full 6h TTL after success -> false, calls == 2
        assert!(
            !resolver
                .refresh_remote_config_if_needed_at(t0 + Duration::from_secs(30 * 60))
                .await
        );
        assert_eq!(calls.load(Ordering::SeqCst), 2);

        // Call 5: past full 6h TTL from success at t0 + 6m -> retries and loads REMOTE_V2
        assert!(
            resolver
                .refresh_remote_config_if_needed_at(t0 + Duration::from_secs(6 * 60 * 60 + 7 * 60))
                .await
        );
        assert_eq!(calls.load(Ordering::SeqCst), 3);
        assert_eq!(
            resolver.client_user_agent_for("REMOTE_V2").as_deref(),
            Some("RemoteUA/2")
        );
    }

    #[tokio::test]
    async fn test_unfiltered_search_runs_when_filtered_candidates_mismatch() {
        let exp = future_unix_secs(3600);
        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/search") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                if body.get("params").is_some() {
                    MockResponse::json(
                        200,
                        search_response_json(
                            "wrongVid111",
                            "Completely Unrelated Podcast",
                            "Other",
                        ),
                    )
                } else {
                    MockResponse::json(
                        200,
                        search_response_json("4NRXx6U8ABQ", "Blinding Lights", "The Weeknd"),
                    )
                }
            } else if req.target.starts_with("/youtubei/v1/player") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                if body["videoId"].as_str() == Some("4NRXx6U8ABQ") {
                    MockResponse::json(
                        200,
                        player_ok_json(
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=140&expire={exp}"
                            ),
                            &format!(
                                "https://rr1.googlevideo.com/videoplayback?itag=251&expire={exp}"
                            ),
                            "Blinding Lights",
                            0.0,
                        ),
                    )
                } else {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "playabilityStatus": { "status": "UNPLAYABLE" }
                        })
                        .to_string(),
                    )
                }
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let track = make_track("dz_18a", "Blinding Lights", "The Weeknd");

        let resolver_vid = StreamResolver::new(
            test_config(&server.base_url()),
            Arc::new(DiagnosticsBuffer::new(32)),
        )
        .unwrap();
        let vid = resolver_vid
            .resolve_video_id(&track)
            .await
            .expect("resolve_video_id should retry unfiltered search");
        assert_eq!(vid, "4NRXx6U8ABQ");

        let resolver_stream = StreamResolver::new(
            test_config(&server.base_url()),
            Arc::new(DiagnosticsBuffer::new(32)),
        )
        .unwrap();
        let res = resolver_stream
            .resolve_stream(&track, &[])
            .await
            .expect("resolve_stream should retry unfiltered search");
        assert_eq!(res.source, StreamSource::InnerTube);

        let search_reqs: Vec<serde_json::Value> = server
            .requests()
            .into_iter()
            .filter(|r| r.target.starts_with("/youtubei/v1/search"))
            .map(|r| serde_json::from_slice(&r.body).unwrap_or_default())
            .collect();
        let filtered_count = search_reqs
            .iter()
            .filter(|b| b.get("params").is_some())
            .count();
        let unfiltered_count = search_reqs
            .iter()
            .filter(|b| b.get("params").is_none())
            .count();
        assert!(filtered_count >= 2);
        assert!(unfiltered_count >= 2);
    }

    #[tokio::test]
    async fn test_fallback_queries_dedupe_tried_video_ids_across_topic_and_official_audio() {
        let server = TestHttpServer::start(|req| {
            if req.target.starts_with("/youtubei/v1/search") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let query = body["query"].as_str().unwrap_or("");
                if query.contains("Topic") || query.contains("official audio") {
                    MockResponse::json(
                        200,
                        search_response_json("dQw4w9WgXcQ", "Ghost Anthem", "Phantom"),
                    )
                } else {
                    MockResponse::json(200, "{}")
                }
            } else if req.target.starts_with("/youtubei/v1/player") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "playabilityStatus": { "status": "UNPLAYABLE" }
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let resolver = StreamResolver::new(
            test_config(&server.base_url()),
            Arc::new(DiagnosticsBuffer::new(32)),
        )
        .unwrap();
        let track = make_track("dz_18b", "Ghost Anthem", "Phantom");
        let _ = resolver
            .resolve_stream(&track, &["PIPED".to_string(), "AUDIUS".to_string()])
            .await;

        let mut seen_pairs: HashSet<(String, String)> = HashSet::new();
        let mut player_calls = 0usize;
        for req in server.requests() {
            if req.target.starts_with("/youtubei/v1/player") {
                player_calls += 1;
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let vid = body["videoId"].as_str().unwrap_or("").to_string();
                let client = body["context"]["client"]["clientName"]
                    .as_str()
                    .unwrap_or("")
                    .to_string();
                assert!(
                    seen_pairs.insert((vid.clone(), client.clone())),
                    "duplicate /player call for video_id={vid}, client={client}"
                );
            }
        }
        assert!(player_calls > 0, "expected at least one /player call");
    }

    #[test]
    fn test_piped_medium_prefers_positive_bitrate_and_failed_client_cooldown_prunes_expired() {
        let mixed_json = serde_json::json!({
            "audioStreams": [
                { "url": "https://audio.example/zero.m4a", "bitrate": 0 },
                { "url": "https://audio.example/128k.m4a", "bitrate": 128000 },
                { "url": "https://audio.example/256k.m4a", "bitrate": 256000 }
            ]
        })
        .to_string();
        assert_eq!(
            parse_piped_stream_url_for_quality(&mixed_json, false, AudioQualityPreference::Medium),
            Some(("https://audio.example/128k.m4a".to_string(), 128_000))
        );

        let all_zero_json = serde_json::json!({
            "audioStreams": [
                { "url": "https://audio.example/zero.m4a", "bitrate": 0 }
            ]
        })
        .to_string();
        assert_eq!(
            parse_piped_stream_url_for_quality(
                &all_zero_json,
                false,
                AudioQualityPreference::Medium
            ),
            Some(("https://audio.example/zero.m4a".to_string(), 0))
        );

        let resolver = StreamResolver::new(
            StreamConfig::default(),
            Arc::new(DiagnosticsBuffer::new(16)),
        )
        .expect("default resolver ok");
        {
            let mut guard = resolver.state.lock().unwrap_or_else(|e| e.into_inner());
            let past = Instant::now()
                .checked_sub(Duration::from_secs(1))
                .expect("past instant");
            guard
                .failed_client_until
                .insert("EXPIRED_CLIENT".to_string(), past);
            guard.failed_client_until.insert(
                "ACTIVE_CLIENT".to_string(),
                Instant::now() + Duration::from_secs(600),
            );
        }

        let reported = resolver.report_stream_failure(
            None,
            Some("https://rr1.googlevideo.com/videoplayback?c=ANDROID_MUSIC"),
        );
        assert_eq!(reported.as_deref(), Some("ANDROID_MUSIC"));

        let guard = resolver.state.lock().unwrap_or_else(|e| e.into_inner());
        assert!(!guard.failed_client_until.contains_key("EXPIRED_CLIENT"));
        assert!(guard.failed_client_until.contains_key("ACTIVE_CLIENT"));
        assert!(guard.failed_client_until.contains_key("ANDROID_MUSIC"));
    }

    #[tokio::test]
    async fn test_fallback_cooldown_skips_failed_piped_and_uses_audius() {
        let yt_calls = Arc::new(AtomicUsize::new(0));
        let piped_calls = Arc::new(AtomicUsize::new(0));
        let audius_calls = Arc::new(AtomicUsize::new(0));
        let yt_srv = Arc::clone(&yt_calls);
        let piped_srv = Arc::clone(&piped_calls);
        let audius_srv = Arc::clone(&audius_calls);

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/player") {
                yt_srv.fetch_add(1, Ordering::SeqCst);
                MockResponse::json(200, login_required_json("Sign in to confirm you're not a bot"))
            } else if req.target.starts_with("/piped/search") {
                piped_srv.fetch_add(1, Ordering::SeqCst);
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "items": [{ "url": "/watch?v=4NRXx6U8ABQ", "title": "Fallback Song", "uploaderName": "Artist" }]
                    })
                    .to_string(),
                )
            } else if req.target.starts_with("/piped/streams/") {
                piped_srv.fetch_add(1, Ordering::SeqCst);
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "audioStreams": [
                            { "url": "https://piped-cdn.example/stale.m4a", "bitrate": 160000 }
                        ]
                    })
                    .to_string(),
                )
            } else if req.target.starts_with("/audius/v1/tracks/search") {
                audius_srv.fetch_add(1, Ordering::SeqCst);
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "data": [
                            {
                                "id": "aud123",
                                "title": "Fallback Song",
                                "user": { "name": "Artist" }
                            }
                        ]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "down")
            }
        })
        .await;

        let resolver = StreamResolver::new(
            test_config(&server.base_url()),
            Arc::new(DiagnosticsBuffer::new(32)),
        )
        .unwrap();
        let track = make_track("4NRXx6U8ABQ", "Fallback Song", "Artist");

        let first = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("first resolves via piped");
        assert_eq!(first.source, StreamSource::Piped);
        assert_eq!(yt_calls.load(Ordering::SeqCst), 1);
        assert_eq!(piped_calls.load(Ordering::SeqCst), 1);

        let reported = resolver.report_stream_failure(Some(&track.id), Some(&first.url));
        assert_eq!(reported.as_deref(), Some("PIPED"));
        resolver.invalidate_track_cache(&track.id);

        let second = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("second skips piped in cooldown and uses audius");
        assert_eq!(second.source, StreamSource::Audius);
        assert_eq!(yt_calls.load(Ordering::SeqCst), 1);
        assert_eq!(piped_calls.load(Ordering::SeqCst), 1);
        assert_eq!(audius_calls.load(Ordering::SeqCst), 1);
    }

    #[tokio::test]
    async fn test_dns_resolver_blocks_private_loopback_rebind_and_allows_public_ips() {
        let blocked_cases = [
            vec![SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)],
            vec![SocketAddr::new(
                IpAddr::V4(Ipv4Addr::new(192, 168, 1, 10)),
                0,
            )],
            vec![SocketAddr::new(IpAddr::V4(Ipv4Addr::new(10, 0, 0, 5)), 0)],
            vec![SocketAddr::new(IpAddr::V6(Ipv6Addr::LOCALHOST), 0)],
            vec![SocketAddr::new(
                IpAddr::V6("::ffff:192.168.1.1".parse().unwrap()),
                0,
            )],
            vec![
                SocketAddr::new(IpAddr::V4(Ipv4Addr::new(93, 184, 216, 34)), 0),
                SocketAddr::new(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 10)), 0),
            ],
            vec![],
        ];
        for addrs in blocked_cases {
            let err = validate_resolved_addrs(addrs, false).unwrap_err();
            let msg = err.to_string();
            assert!(
                !msg.contains("127.0.0.1"),
                "must not leak private IP: {msg}"
            );
            assert!(!msg.contains("192.168"), "must not leak private IP: {msg}");
        }

        let public_v4 = vec![SocketAddr::new(
            IpAddr::V4(Ipv4Addr::new(93, 184, 216, 34)),
            0,
        )];
        assert_eq!(
            validate_resolved_addrs(public_v4.clone(), false).unwrap(),
            public_v4
        );
        let public_v6 = vec![SocketAddr::new(
            IpAddr::V6("2606:2800:220:1:248:1893:25c8:1946".parse().unwrap()),
            0,
        )];
        assert_eq!(
            validate_resolved_addrs(public_v6.clone(), false).unwrap(),
            public_v6
        );

        let server = TestHttpServer::start(|_req| MockResponse::text(200, "rebind-ok")).await;
        let port = Url::parse(&server.base_url()).unwrap().port().unwrap();

        let rebind_client = Client::builder()
            .dns_resolver(Arc::new(PublicIpDnsResolver::with_static_lookup(
                false,
                |_| Ok(vec![SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 0)]),
            )))
            .build()
            .unwrap();
        assert!(rebind_client
            .get(format!("http://rebind.example.com:{port}/rebind"))
            .send()
            .await
            .is_err());
        assert!(server.requests().is_empty());

        let mixed_client = Client::builder()
            .dns_resolver(Arc::new(PublicIpDnsResolver::with_static_lookup(
                false,
                |_| {
                    Ok(vec![
                        SocketAddr::new(IpAddr::V4(Ipv4Addr::new(93, 184, 216, 34)), 0),
                        SocketAddr::new(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 20)), 0),
                    ])
                },
            )))
            .build()
            .unwrap();
        assert!(mixed_client
            .get(format!("http://mixed-rebind.example.com:{port}/rebind"))
            .send()
            .await
            .is_err());
        assert!(server.requests().is_empty());

        let strict_os_client = Client::builder()
            .dns_resolver(Arc::new(PublicIpDnsResolver::new(false)))
            .build()
            .unwrap();
        assert!(strict_os_client
            .get(format!("http://localhost:{port}/rebind"))
            .send()
            .await
            .is_err());
        assert!(server.requests().is_empty());

        let test_os_client = Client::builder()
            .dns_resolver(Arc::new(PublicIpDnsResolver::new(true)))
            .build()
            .unwrap();
        let resp = test_os_client
            .get(format!("http://localhost:{port}/rebind"))
            .send()
            .await
            .unwrap();
        assert_eq!(resp.status(), 200);
        assert_eq!(server.requests().len(), 1);
    }

    #[tokio::test]
    async fn test_auth_change_invalidates_stream_cache() {
        let calls = Arc::new(AtomicUsize::new(0));
        let force_bot = Arc::new(AtomicBool::new(false));
        let calls_srv = Arc::clone(&calls);
        let force_bot_srv = Arc::clone(&force_bot);
        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/player") {
                calls_srv.fetch_add(1, Ordering::SeqCst);
                if force_bot_srv.load(Ordering::SeqCst) {
                    return MockResponse::json(
                        200,
                        serde_json::json!({
                            "playabilityStatus": {
                                "status": "LOGIN_REQUIRED",
                                "reason": "Sign in to confirm you're not a bot"
                            }
                        })
                        .to_string(),
                    );
                }
                let has_sapisidhash = req
                    .headers
                    .iter()
                    .find(|(k, _)| k.eq_ignore_ascii_case("authorization"))
                    .is_some_and(|(_, v)| v.starts_with("SAPISIDHASH "));
                let suffix = if has_sapisidhash { "auth" } else { "anon" };
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "playabilityStatus": { "status": "OK" },
                        "videoDetails": { "title": "Auth Cache Song" },
                        "streamingData": {
                            "adaptiveFormats": [{
                                "itag": 140,
                                "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                                "bitrate": 128000,
                                "url": format!("https://cdn.example/audio/{suffix}?c=IOS_PRODUCER")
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

        let mut cfg = test_config(&server.base_url());
        cfg.enable_public_fallbacks = false;
        let resolver = StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(32))).unwrap();
        let track = make_track("dQw4w9WgXcQ", "Auth Cache Song", "Artist");

        let anon1 = resolver.resolve_stream(&track, &[]).await.unwrap();
        assert!(anon1.url.contains("/audio/anon"));
        assert_eq!(calls.load(Ordering::SeqCst), 1);

        let anon_cached = resolver.resolve_stream(&track, &[]).await.unwrap();
        assert!(anon_cached.url.contains("/audio/anon"));
        assert_eq!(calls.load(Ordering::SeqCst), 1);

        let invalid = resolver.set_youtube_auth(YouTubeAuthCredentials {
            cookie: "   ".to_string(),
            sapisid: String::new(),
            authuser: "0".to_string(),
        });
        assert!(matches!(invalid, Err(StaveError::InvalidInput(_))));
        let still_cached = resolver.resolve_stream(&track, &[]).await.unwrap();
        assert!(still_cached.url.contains("/audio/anon"));
        assert_eq!(calls.load(Ordering::SeqCst), 1);

        resolver
            .set_youtube_auth(YouTubeAuthCredentials {
                cookie: "SAPISID=test_sapisid_os2".to_string(),
                sapisid: String::new(),
                authuser: "0".to_string(),
            })
            .unwrap();
        let authed = resolver.resolve_stream(&track, &[]).await.unwrap();
        assert!(
            authed.url.contains("/audio/auth"),
            "set_youtube_auth must invalidate cached anonymous stream, got {}",
            authed.url
        );
        assert_eq!(calls.load(Ordering::SeqCst), 2);

        resolver.clear_youtube_auth();
        let cleared = resolver.resolve_stream(&track, &[]).await.unwrap();
        assert!(
            cleared.url.contains("/audio/anon"),
            "clear_youtube_auth must invalidate cached authenticated stream, got {}",
            cleared.url
        );
        assert_eq!(calls.load(Ordering::SeqCst), 3);

        force_bot.store(true, Ordering::SeqCst);
        let bot_track = make_track("4NRXx6U8ABQ", "Bot Track", "Artist");
        let bot_err = resolver.resolve_stream(&bot_track, &[]).await;
        assert!(matches!(bot_err, Err(StaveError::BotChallenge(_))));
        assert!(resolver.is_recently_bot_challenged());

        resolver
            .set_youtube_auth(YouTubeAuthCredentials {
                cookie: "SAPISID=test_sapisid_os2".to_string(),
                sapisid: String::new(),
                authuser: "0".to_string(),
            })
            .unwrap();
        assert!(
            resolver.is_recently_bot_challenged(),
            "set_youtube_auth must not clear bot-challenge cooldown"
        );
        resolver.clear_youtube_auth();
        assert!(
            resolver.is_recently_bot_challenged(),
            "clear_youtube_auth must not clear bot-challenge cooldown"
        );
    }

    #[tokio::test]
    async fn test_unplayable_cached_video_id_evicted_and_invalidate_clears_query_cache() {
        let phase = Arc::new(AtomicUsize::new(1));
        let phase_srv = Arc::clone(&phase);
        let server = TestHttpServer::start(move |req| {
            let p = phase_srv.load(Ordering::SeqCst);
            if req.target.starts_with("/youtubei/v1/search") {
                let body = match p {
                    1 => search_response_json("staleVid111", "Fresh Song", "OS3 Artist"),
                    2 => "{}".to_string(),
                    3 => search_response_json("freshVid222", "Fresh Song", "OS3 Artist"),
                    _ => search_response_json("noidVid3333", "NoId Track", "NoId Artist"),
                };
                return MockResponse::json(200, body);
            }
            if req.target.starts_with("/youtubei/v1/player") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let vid = body["videoId"].as_str().unwrap_or("");
                if vid == "freshVid222" || vid == "noidVid3333" {
                    let title = if vid == "freshVid222" {
                        "Fresh Song"
                    } else {
                        "NoId Track"
                    };
                    let suffix = if vid == "freshVid222" {
                        "fresh"
                    } else {
                        "noid"
                    };
                    return MockResponse::json(
                        200,
                        serde_json::json!({
                            "playabilityStatus": { "status": "OK" },
                            "videoDetails": { "title": title },
                            "streamingData": {
                                "adaptiveFormats": [{
                                    "itag": 140,
                                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                                    "bitrate": 128000,
                                    "url": format!("https://cdn.example/audio/{suffix}?c=IOS_PRODUCER")
                                }]
                            }
                        })
                        .to_string(),
                    );
                }
                return MockResponse::json(
                    200,
                    serde_json::json!({
                        "playabilityStatus": { "status": "UNPLAYABLE" }
                    })
                    .to_string(),
                );
            }
            MockResponse::text(404, "not found")
        })
        .await;

        let mut cfg = test_config(&server.base_url());
        cfg.enable_public_fallbacks = false;
        let resolver = StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(32))).unwrap();
        let track = make_track("dz_stale_os3", "Fresh Song", "OS3 Artist");

        let seeded_vid = resolver.resolve_video_id(&track).await.unwrap();
        assert_eq!(seeded_vid, "staleVid111");

        phase.store(2, Ordering::SeqCst);
        let err = resolver.resolve_stream(&track, &[]).await;
        assert!(matches!(err, Err(StaveError::NotFound(_))));
        assert!(
            resolver
                .get_cached_video_id("fresh song os3 artist")
                .is_none(),
            "unplayable cached video_id must be evicted when InnerTube fails without bot challenge"
        );

        phase.store(3, Ordering::SeqCst);
        let resolved = resolver
            .resolve_stream(&track, &[])
            .await
            .expect("stale unplayable cached video_id must be evicted so fresh search succeeds");
        assert!(resolved.url.contains("/audio/fresh"));

        assert_eq!(
            resolver
                .get_cached_video_id("fresh song os3 artist")
                .as_deref(),
            Some("freshVid222")
        );
        resolver.invalidate_track_cache("dz_stale_os3");
        assert!(resolver
            .get_cached_video_id("fresh song os3 artist")
            .is_none());
        assert!(resolver
            .get_cached_stream("dz_stale_os3::auto", &HashSet::new())
            .is_none());

        phase.store(4, Ordering::SeqCst);
        let no_id_track = make_track("", "NoId Track", "NoId Artist");
        let no_id_res = resolver.resolve_stream(&no_id_track, &[]).await.unwrap();
        assert!(no_id_res.url.contains("/audio/noid"));
        assert_eq!(
            resolver
                .get_cached_video_id("noid track noid artist")
                .as_deref(),
            Some("noidVid3333")
        );
        assert!(resolver
            .get_cached_stream("noid track noid artist::auto", &HashSet::new())
            .is_some());

        resolver.invalidate_track_cache("NoId Track NoId Artist");
        assert!(resolver
            .get_cached_video_id("noid track noid artist")
            .is_none());
        assert!(resolver
            .get_cached_stream("noid track noid artist::auto", &HashSet::new())
            .is_none());
    }

    #[tokio::test]
    async fn test_piped_uses_direct_streams_for_valid_youtube_id_without_search_and_handles_empty_metadata(
    ) {
        let fail_direct_id = Arc::new(AtomicBool::new(false));
        let fail_srv = Arc::clone(&fail_direct_id);
        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/piped/search") {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "items": [{ "url": "/watch?v=4NRXx6U8ABQ", "title": "Blinding Lights" }]
                    })
                    .to_string(),
                )
            } else if req.target == "/piped/streams/4NRXx6U8ABQ" {
                if fail_srv.load(Ordering::SeqCst) {
                    MockResponse::text(503, "down")
                } else {
                    MockResponse::json(
                        200,
                        serde_json::json!({
                            "audioStreams": [{ "url": "https://piped-direct.example/a.m4a", "bitrate": 160000 }]
                        })
                        .to_string(),
                    )
                }
            } else if req.target == "/piped/streams/dQw4w9WgXcQ" {
                MockResponse::json(
                    200,
                    serde_json::json!({
                        "audioStreams": [{ "url": "https://piped-empty.example/b.m4a", "bitrate": 160000 }]
                    })
                    .to_string(),
                )
            } else {
                MockResponse::text(503, "unavailable")
            }
        })
        .await;

        let resolver = StreamResolver::new(
            test_config(&server.base_url()),
            Arc::new(DiagnosticsBuffer::new(32)),
        )
        .unwrap();
        let exclude_yt = ["IOS_PRODUCER".to_string(), "VISIONOS".to_string()];

        // Case 1: valid YT video_id + title/artist -> direct /streams/, 0 /search calls
        let b1 = server.requests().len();
        let r1 = resolver
            .resolve_stream(
                &make_track("4NRXx6U8ABQ", "Blinding Lights", "The Weeknd"),
                &exclude_yt,
            )
            .await
            .expect("direct Piped stream must succeed");
        assert_eq!(r1.url, "https://piped-direct.example/a.m4a");
        let reqs1 = &server.requests()[b1..];
        assert!(
            !reqs1.iter().any(|r| r.target.starts_with("/piped/search")),
            "must not call /piped/search for valid YouTube video_id"
        );
        assert!(reqs1
            .iter()
            .any(|r| r.target == "/piped/streams/4NRXx6U8ABQ"));

        // Case 2: valid YT video_id + empty title/artist -> direct /streams/, 0 /search calls
        let b2 = server.requests().len();
        let r2 = resolver
            .resolve_stream(&make_track("dQw4w9WgXcQ", "", ""), &exclude_yt)
            .await
            .expect("direct Piped stream must work with empty title/artist");
        assert_eq!(r2.url, "https://piped-empty.example/b.m4a");
        let reqs2 = &server.requests()[b2..];
        assert!(!reqs2.iter().any(|r| r.target.starts_with("/piped/search")));
        assert!(reqs2
            .iter()
            .any(|r| r.target == "/piped/streams/dQw4w9WgXcQ"));

        // Case 3: valid YT video_id + empty title/artist, /streams/ 503 -> clean error, 0 /search calls
        resolver.invalidate_track_cache("4NRXx6U8ABQ");
        fail_direct_id.store(true, Ordering::SeqCst);
        let b3 = server.requests().len();
        let r3 = resolver
            .resolve_stream(&make_track("4NRXx6U8ABQ", "", ""), &exclude_yt)
            .await;
        assert!(r3.is_err());
        let reqs3 = &server.requests()[b3..];
        assert!(!reqs3.iter().any(|r| r.target.starts_with("/piped/search")));

        // Case 4: non-YT ID -> still calls /piped/search then /piped/streams/
        fail_direct_id.store(false, Ordering::SeqCst);
        let b4 = server.requests().len();
        let r4 = resolver
            .resolve_stream(
                &make_track("dz_999", "Blinding Lights", "The Weeknd"),
                &exclude_yt,
            )
            .await
            .expect("non-YT id should search Piped");
        assert_eq!(r4.url, "https://piped-direct.example/a.m4a");
        let reqs4 = &server.requests()[b4..];
        assert!(reqs4.iter().any(|r| r.target.starts_with("/piped/search")));
        assert!(reqs4
            .iter()
            .any(|r| r.target == "/piped/streams/4NRXx6U8ABQ"));
    }

    #[test]
    fn test_title_matching_preserves_short_words_and_multiplicity_rejecting_false_positives() {
        assert!(!is_candidate_title_match(
            "BLESS SU BLESS",
            Some("God bless")
        ));
        assert!(!is_candidate_title_match(
            "BACK TO BACK",
            Some("Back in $$")
        ));
        assert!(!is_candidate_title_match(
            "BACK TO BACK",
            Some("Back n' Forth")
        ));
        assert!(!is_candidate_title_match(
            "SO CHE CI SEI",
            Some("A te che non sai chi sei")
        ));
        assert!(is_candidate_title_match(
            "BLESS SU BLESS",
            Some("tha Supreme, Mara Sattei - BLESS SU BLESS (Official Visual Video)")
        ));
        assert!(is_candidate_title_match(
            "BACK TO BACK",
            Some("tha Supreme, Mara Sattei - BACK TO BACK (Official Visual Video)")
        ));
        assert!(is_candidate_title_match(
            "SO CHE CI SEI",
            Some("tha Supreme, Mara Sattei - SO CHE CI SEI (Official Visual Video)")
        ));
        assert!(is_candidate_title_match(
            "EGLI È IL RE",
            Some("EGLI E' IL RE thasup, Mara Sattei LYRICS")
        ));
        assert!(is_candidate_title_match(
            "Song Name Remix",
            Some("Artist - Song Name (Club Remix)")
        ));
    }

    #[tokio::test]
    async fn test_stream_resolution_rejects_wrong_artist_short_acoustic_cover_and_prefers_top_result_card(
    ) {
        let mk_item = |vid: &str, title: &str, subtitle: &str| {
            serde_json::json!({
                "musicResponsiveListItemRenderer": {
                    "playlistItemData": { "videoId": vid },
                    "flexColumns": [
                        {
                            "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": title }] }
                            }
                        },
                        {
                            "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": subtitle }] }
                            }
                        }
                    ]
                }
            })
        };
        let mk_card_shelf =
            |vid: &str, title: &str, subtitle: &str, nested_items: Vec<serde_json::Value>| {
                serde_json::json!({
                "contents": {
                    "tabbedSearchResultsRenderer": {
                        "tabs": [{
                            "tabRenderer": {
                                "content": {
                                    "sectionListRenderer": {
                                        "contents": [
                                            {
                                                "musicCardShelfRenderer": {
                                                    "title": {
                                                        "runs": [{
                                                            "text": title,
                                                            "navigationEndpoint": {
                                                                "watchEndpoint": { "videoId": vid }
                                                            }
                                                        }]
                                                    },
                                                    "subtitle": {
                                                        "runs": [{ "text": subtitle }]
                                                    },
                                                    "onTap": {
                                                        "watchEndpoint": { "videoId": vid }
                                                    },
                                                    "contents": nested_items
                                                }
                                            }
                                        ]
                                    }
                                }
                            }
                        }]
                    }
                }
            })
            .to_string()
            };
        let mk_player = |vid: &str, title: &str, author: &str, len_secs: &str| {
            serde_json::json!({
                "playabilityStatus": { "status": "OK" },
                "videoDetails": {
                    "title": title,
                    "author": author,
                    "lengthSeconds": len_secs
                },
                "streamingData": {
                    "adaptiveFormats": [{
                        "itag": 140,
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                        "bitrate": 128000,
                        "url": format!("https://cdn.example/{vid}?c=IOS_PRODUCER")
                    }]
                }
            })
            .to_string()
        };

        let server = TestHttpServer::start(move |req| {
            if req.target.starts_with("/youtubei/v1/search") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let query = body["query"].as_str().unwrap_or("");
                let filtered = body.get("params").is_some();
                if query.contains("BLESS SU BLESS") {
                    if filtered {
                        return MockResponse::json(
                            200,
                            search_response_json(
                                "Xu5sryJlgQc",
                                "God bless",
                                "SHUMEN • God bless • 2:42",
                            ),
                        );
                    }
                    return MockResponse::json(
                        200,
                        mk_card_shelf(
                            "w9gFmOp-3ow",
                            "Bless su bless",
                            "Video • thasup & Mara Sattei • 740K views • 2:41",
                            vec![mk_item(
                                "VsGlgnN9qaQ",
                                "Bless su bless",
                                "Video • ItalianHype • 13K views • 2:40",
                            )],
                        ),
                    );
                }
                if query.contains("EGLI") {
                    if filtered {
                        return MockResponse::json(
                            200,
                            search_response_json(
                                "bjVe8HCdMPk",
                                "Egli è il Re",
                                "OverTwelve SMA & Fabio Macchioni • Speaking Words of Wisdom • 3:20",
                            ),
                        );
                    }
                    return MockResponse::json(
                        200,
                        mk_card_shelf(
                            "OIUMtQauSGU",
                            "Egli è il re",
                            "Video • thasup & Mara Sattei • 2:58",
                            vec![],
                        ),
                    );
                }
                if query.contains("OCCHI MIEI") {
                    if filtered {
                        return MockResponse::json(200, "{}");
                    }
                    return MockResponse::json(
                        200,
                        mk_card_shelf(
                            "Fl8pmLesUy0",
                            "Occhi miei",
                            "Video • thasup & Mara Sattei • 316K views • 2:35",
                            vec![mk_item(
                                "rCEV_MfIbmo",
                                "thasup - OCCHI MIEI (acoustic)",
                                "Video • yungdreadkho • 11K views • 0:47",
                            )],
                        ),
                    );
                }
                return MockResponse::json(200, "{}");
            }
            if req.target.starts_with("/youtubei/v1/player") {
                let body: serde_json::Value = serde_json::from_slice(&req.body).unwrap_or_default();
                let vid = body["videoId"].as_str().unwrap_or("");
                return match vid {
                    "Xu5sryJlgQc" => {
                        MockResponse::json(200, mk_player(vid, "God bless", "SHUMEN - Topic", "161"))
                    }
                    "w9gFmOp-3ow" => MockResponse::json(
                        200,
                        mk_player(
                            vid,
                            "tha Supreme, Mara Sattei - BLESS SU BLESS (Official Visual Video)",
                            "thaSupremeVEVO",
                            "160",
                        ),
                    ),
                    "VsGlgnN9qaQ" => MockResponse::json(
                        200,
                        mk_player(vid, "thasup, Mara Sattei - BLESS SU BLESS", "ItalianHype", "160"),
                    ),
                    "bjVe8HCdMPk" => MockResponse::json(
                        200,
                        mk_player(vid, "Egli è il Re", "OverTwelve SMA", "200"),
                    ),
                    "OIUMtQauSGU" => MockResponse::json(
                        200,
                        mk_player(
                            vid,
                            "tha Supreme, Mara Sattei - EGLI È IL RE (Official Visual Video)",
                            "thaSupremeVEVO",
                            "177",
                        ),
                    ),
                    "rCEV_MfIbmo" => MockResponse::json(
                        200,
                        mk_player(vid, "thasup - OCCHI MIEI (acoustic)", "yungdreadkho", "47"),
                    ),
                    "Fl8pmLesUy0" => MockResponse::json(
                        200,
                        mk_player(
                            vid,
                            "tha Supreme, Mara Sattei - OCCHI MIEI (Official Visual Video)",
                            "thaSupremeVEVO",
                            "154",
                        ),
                    ),
                    _ => MockResponse::json(200, r#"{"playabilityStatus":{"status":"UNPLAYABLE"}}"#),
                };
            }
            if req.target.starts_with("/piped/search") {
                return MockResponse::json(
                    200,
                    serde_json::json!({
                        "items": [
                            {
                                "url": "/watch?v=wrongArt111",
                                "title": "BACK TO BACK",
                                "uploaderName": "Wrong Artist",
                                "duration": 137
                            },
                            {
                                "url": "/watch?v=fLhb8udZVK0",
                                "title": "BACK TO BACK",
                                "uploaderName": "thasup",
                                "duration": 138
                            }
                        ]
                    })
                    .to_string(),
                );
            }
            if req.target == "/piped/streams/fLhb8udZVK0" {
                return MockResponse::json(
                    200,
                    serde_json::json!({
                        "audioStreams": [{
                            "url": "https://piped-ok.example/b2b.m4a",
                            "bitrate": 160000
                        }]
                    })
                    .to_string(),
                );
            }
            MockResponse::text(404, "not found")
        })
        .await;

        let mut cfg = test_config(&server.base_url());
        cfg.enable_public_fallbacks = true;
        let resolver = StreamResolver::new(cfg, Arc::new(DiagnosticsBuffer::new(32))).unwrap();

        let mk_cg = |id: &str, title: &str, dur: i32| Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: "tha Supreme".to_string(),
            duration_seconds: dur,
            ..Default::default()
        };

        // Case A: BLESS SU BLESS must reject "God bless" (SHUMEN) and pick Top Result w9gFmOp-3ow
        let bless = resolver
            .resolve_stream(&mk_cg("dz_3140146191", "BLESS SU BLESS", 160), &[])
            .await
            .unwrap();
        assert!(bless.url.contains("w9gFmOp-3ow"), "got {}", bless.url);

        // Case B: EGLI È IL RE must reject OverTwelve SMA exact title and pick OIUMtQauSGU
        let egli = resolver
            .resolve_stream(&mk_cg("dz_3140146171", "EGLI È IL RE", 177), &[])
            .await
            .unwrap();
        assert!(egli.url.contains("OIUMtQauSGU"), "got {}", egli.url);

        // Case C: OCCHI MIEI must reject 47s acoustic cover rCEV_MfIbmo and pick Fl8pmLesUy0
        let occhi = resolver
            .resolve_stream(&mk_cg("dz_3140146241", "OCCHI MIEI", 154), &[])
            .await
            .unwrap();
        assert!(occhi.url.contains("Fl8pmLesUy0"), "got {}", occhi.url);

        // Case D: Piped must skip wrong artist item and pick thasup item
        let piped = resolver
            .resolve_stream(
                &mk_cg("dz_3140146201", "BACK TO BACK", 137),
                &["IOS_PRODUCER".to_string(), "VISIONOS".to_string()],
            )
            .await
            .unwrap();
        assert_eq!(piped.source, StreamSource::Piped);
        assert_eq!(piped.url, "https://piped-ok.example/b2b.m4a");
    }
}
