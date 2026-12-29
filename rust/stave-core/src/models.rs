use regex::Regex;
use serde::{Deserialize, Serialize};
use std::fmt;
use std::sync::OnceLock;

pub const LOUDNESS_MIN_GAIN_DB: f32 = -15.0;
pub const LOUDNESS_MAX_GAIN_DB: f32 = 3.0;

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Track {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub cover_url: String,
    pub duration_seconds: i32,
    pub is_liked: bool,
    pub stream_url: Option<String>,
    pub album_id: Option<String>,
    pub artist_id: Option<String>,
    pub added_at: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LyricLine {
    pub timestamp_seconds: i32,
    pub timestamp_ms: i64,
    pub text: String,
}

impl LyricLine {
    pub fn actual_timestamp_ms(&self) -> i64 {
        if self.timestamp_ms > 0 {
            self.timestamp_ms
        } else if self.timestamp_ms < 0 {
            0
        } else {
            i64::from(self.timestamp_seconds.max(0)).saturating_mul(1000)
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LyricsResult {
    pub lines: Vec<LyricLine>,
    pub synced: bool,
    pub instrumental: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Album {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub cover_url: String,
    pub release_year: String,
    pub record_type: String,
    pub tracks: Vec<Track>,
}

impl Default for Album {
    fn default() -> Self {
        Self {
            id: String::new(),
            title: String::new(),
            artist: String::new(),
            cover_url: String::new(),
            release_year: String::new(),
            record_type: "album".to_string(),
            tracks: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Artist {
    pub id: String,
    pub name: String,
    pub image_url: String,
    pub monthly_listeners: String,
    pub fan_count: i32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Playlist {
    pub id: String,
    pub title: String,
    pub description: String,
    pub cover_url: String,
    pub track_count: i32,
    pub tracks: Vec<Track>,
    pub custom_cover_url: Option<String>,
    pub is_public: bool,
    pub featured_artists: String,
    pub updated_at: i64,
}

impl Default for Playlist {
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
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum GenreId {
    Pop,
    HipHop,
    Italian,
    Electronic,
    Rock,
    Rnb,
    Indie,
    Jazz,
    Classical,
    Metal,
    Latin,
    SoulFunk,
}

impl GenreId {
    pub const ALL: [GenreId; 12] = [
        GenreId::Pop,
        GenreId::HipHop,
        GenreId::Italian,
        GenreId::Electronic,
        GenreId::Rock,
        GenreId::Rnb,
        GenreId::Indie,
        GenreId::Jazz,
        GenreId::Classical,
        GenreId::Metal,
        GenreId::Latin,
        GenreId::SoulFunk,
    ];

    pub fn as_slug(self) -> &'static str {
        match self {
            GenreId::Pop => "pop",
            GenreId::HipHop => "hip_hop",
            GenreId::Italian => "italian",
            GenreId::Electronic => "electronic",
            GenreId::Rock => "rock",
            GenreId::Rnb => "rnb",
            GenreId::Indie => "indie",
            GenreId::Jazz => "jazz",
            GenreId::Classical => "classical",
            GenreId::Metal => "metal",
            GenreId::Latin => "latin",
            GenreId::SoulFunk => "soul_funk",
        }
    }

    pub fn from_slug(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "pop" => Some(GenreId::Pop),
            "hip_hop" => Some(GenreId::HipHop),
            "italian" => Some(GenreId::Italian),
            "electronic" => Some(GenreId::Electronic),
            "rock" => Some(GenreId::Rock),
            "rnb" => Some(GenreId::Rnb),
            "indie" => Some(GenreId::Indie),
            "jazz" => Some(GenreId::Jazz),
            "classical" => Some(GenreId::Classical),
            "metal" => Some(GenreId::Metal),
            "latin" => Some(GenreId::Latin),
            "soul_funk" => Some(GenreId::SoulFunk),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct CatalogPlaylistSummary {
    pub id: String,
    pub title: String,
    pub description: String,
    pub cover_url: String,
    pub creator: String,
    pub track_count: i32,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct GenreOverview {
    pub genre_id: String,
    pub tracks: Vec<Track>,
    pub playlists: Vec<CatalogPlaylistSummary>,
    pub albums: Vec<Album>,
    pub fetched_at_ms: i64,
    pub from_cache: bool,
    pub is_stale_offline: bool,
    pub partial_error: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct CuratedPlaylist {
    pub id: String,
    pub title: String,
    pub description: String,
    pub cover_url: String,
    pub category: String,
    pub track_count: i32,
    pub source: String,
    pub featured_artists: String,
}

impl Default for CuratedPlaylist {
    fn default() -> Self {
        Self {
            id: String::new(),
            title: String::new(),
            description: String::new(),
            cover_url: String::new(),
            category: String::new(),
            track_count: 0,
            source: "deezer".to_string(),
            featured_artists: String::new(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum StreamSource {
    #[default]
    InnerTube,
    Piped,
    Audius,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum AudioQualityPreference {
    #[default]
    Auto,
    High,
    Medium,
}

impl AudioQualityPreference {
    pub fn from_setting_str(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "high" => Self::High,
            "medium" => Self::Medium,
            _ => Self::Auto,
        }
    }

    pub fn as_cache_tag(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::High => "high",
            Self::Medium => "medium",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct StreamResult {
    pub url: String,
    pub itag: i32,
    pub bitrate: u64,
    pub latency_ms: u64,
    pub client_name: String,
    pub source: StreamSource,
    pub loudness_db: Option<f32>,
    pub expires_at_unix_secs: Option<u64>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum StreamErrorKind {
    Network,
    BotChallenge,
    AuthExpired,
    NotFound,
    InvalidInput,
    Unknown,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct YouTubeAuthStatus {
    pub is_authenticated: bool,
    pub auth_expired: bool,
}

#[derive(Clone, PartialEq, Eq)]
pub struct YouTubeAuthCredentials {
    pub cookie: String,
    pub sapisid: String,
    pub authuser: String,
}

impl fmt::Debug for YouTubeAuthCredentials {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("YouTubeAuthCredentials")
            .field("cookie", &"[REDACTED]")
            .field("sapisid", &"[REDACTED]")
            .field("authuser", &self.authuser)
            .finish()
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ClientProfile {
    pub client_name: String,
    pub client_version: String,
    pub client_id_header: String,
    pub user_agent: String,
    pub device_make: Option<String>,
    pub device_model: Option<String>,
    pub os_name: Option<String>,
    pub os_version: Option<String>,
    pub hl: String,
    pub gl: String,
    pub android_sdk_version: Option<u32>,
    pub requires_visitor_data: bool,
}

pub fn compute_loudness_gain_db(loudness_db: Option<f32>) -> f32 {
    match loudness_db {
        Some(db) if db.is_finite() => {
            let gain = (-db).clamp(LOUDNESS_MIN_GAIN_DB, LOUDNESS_MAX_GAIN_DB);
            if gain == 0.0 {
                0.0
            } else {
                gain
            }
        }
        _ => 0.0,
    }
}

pub fn compute_replaygain_db(gain_db: Option<f32>) -> f32 {
    match gain_db {
        Some(db) if db.is_finite() => {
            let gain = db.clamp(LOUDNESS_MIN_GAIN_DB, LOUDNESS_MAX_GAIN_DB);
            if gain == 0.0 {
                0.0
            } else {
                gain
            }
        }
        _ => 0.0,
    }
}

pub fn db_to_linear_gain(gain_db: f32) -> f32 {
    if !gain_db.is_finite() {
        return 1.0;
    }
    let linear = 10.0_f32.powf(gain_db / 20.0);
    if linear.is_finite() {
        linear
    } else {
        1.0
    }
}

fn default_jpg_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"/default\.jpg$").expect("valid default jpg regex"))
}

fn w_h_dimensions_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"=w\d+-h\d+").expect("valid w-h dimensions regex"))
}

fn s_dimension_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"=s\d+").expect("valid s dimension regex"))
}

pub fn clean_thumbnail_url(url: &str) -> String {
    let trimmed = url.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    if trimmed.contains("ytimg.com") || trimmed.contains("googleusercontent.com") {
        let base = trimmed.split('?').next().unwrap_or(trimmed);
        let replaced = base
            .replace("hqmaxresdefault.jpg", "hqdefault.jpg")
            .replace("maxresdefault.jpg", "hqdefault.jpg")
            .replace("mqdefault.jpg", "hqdefault.jpg")
            .replace("sddefault.jpg", "hqdefault.jpg");
        default_jpg_regex()
            .replace(&replaced, "/hqdefault.jpg")
            .into_owned()
    } else {
        trimmed.to_string()
    }
}

pub fn to_high_res_image(url: &str) -> String {
    if url.trim().is_empty() {
        return String::new();
    }
    let cleaned = clean_thumbnail_url(url);
    if cleaned.contains("ytimg.com") {
        return cleaned;
    }
    let step = cleaned
        .replace("100x100bb", "1200x1200bb")
        .replace("600x600bb", "1200x1200bb")
        .replace("w=600&q=80", "w=1200&q=95")
        .replace("w=600", "w=1200")
        .replace("q=80", "q=95");
    let step = w_h_dimensions_regex().replace_all(&step, "=w800-h800");
    s_dimension_regex().replace_all(&step, "=s800").into_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_models_camel_case_json_roundtrip() {
        let track = Track {
            id: "trk_1".to_string(),
            title: "Midnight".to_string(),
            artist: "Stave Artist".to_string(),
            album: "Obsidian".to_string(),
            cover_url: "https://example.com/cover.jpg".to_string(),
            duration_seconds: 215,
            is_liked: true,
            stream_url: Some("https://example.com/audio.m4a".to_string()),
            album_id: Some("alb_1".to_string()),
            artist_id: Some("art_1".to_string()),
            added_at: 1_700_000_000,
        };
        let json = serde_json::to_value(&track).expect("serialize track");
        assert_eq!(json["coverUrl"], "https://example.com/cover.jpg");
        assert_eq!(json["durationSeconds"], 215);
        assert_eq!(json["isLiked"], true);
        assert_eq!(json["streamUrl"], "https://example.com/audio.m4a");
        assert_eq!(json["albumId"], "alb_1");
        assert_eq!(json["artistId"], "art_1");
        assert_eq!(json["addedAt"], 1_700_000_000);
        let decoded: Track = serde_json::from_value(json).expect("deserialize track");
        assert_eq!(decoded, track);

        let partial_playlist: Playlist =
            serde_json::from_str(r#"{"id":"pl_1","title":"Favorites"}"#).expect("partial playlist");
        assert!(partial_playlist.is_public);
        assert_eq!(partial_playlist.track_count, 0);

        let partial_album: Album =
            serde_json::from_str(r#"{"id":"alb_2","title":"Echo"}"#).expect("partial album");
        assert_eq!(partial_album.record_type, "album");

        let partial_curated: CuratedPlaylist =
            serde_json::from_str(r#"{"id":"cur_1","title":"Top IT"}"#).expect("partial curated");
        assert_eq!(partial_curated.source, "deezer");

        let line_ms = LyricLine {
            timestamp_seconds: 12,
            timestamp_ms: 12_345,
            text: "Hello".to_string(),
        };
        assert_eq!(line_ms.actual_timestamp_ms(), 12_345);
        let line_sec = LyricLine {
            timestamp_seconds: 12,
            timestamp_ms: 0,
            text: "World".to_string(),
        };
        assert_eq!(line_sec.actual_timestamp_ms(), 12_000);
        let lyric_res = LyricsResult {
            lines: vec![line_ms, line_sec],
            synced: true,
            instrumental: false,
        };
        let lyric_json = serde_json::to_string(&lyric_res).expect("serialize lyrics");
        let lyric_decoded: LyricsResult =
            serde_json::from_str(&lyric_json).expect("deserialize lyrics");
        assert_eq!(lyric_decoded, lyric_res);

        let artist = Artist {
            id: "art_1".to_string(),
            name: "Artist".to_string(),
            image_url: "https://example.com/a.jpg".to_string(),
            monthly_listeners: "1M".to_string(),
            fan_count: 42_000,
        };
        let artist_json = serde_json::to_value(&artist).expect("serialize artist");
        assert_eq!(artist_json["imageUrl"], "https://example.com/a.jpg");
        assert_eq!(artist_json["monthlyListeners"], "1M");
        assert_eq!(artist_json["fanCount"], 42_000);

        let stream = StreamResult {
            url: "https://audio.example/1".to_string(),
            itag: 140,
            bitrate: 128_000,
            latency_ms: 45,
            client_name: "ANDROID_MUSIC".to_string(),
            source: StreamSource::InnerTube,
            loudness_db: Some(-3.5),
            expires_at_unix_secs: Some(1_700_003_600),
        };
        let stream_json = serde_json::to_value(&stream).expect("serialize stream");
        assert_eq!(stream_json["latencyMs"], 45);
        assert_eq!(stream_json["clientName"], "ANDROID_MUSIC");
        assert_eq!(stream_json["loudnessDb"], -3.5);
        assert_eq!(stream_json["expiresAtUnixSecs"], 1_700_003_600);
        assert_eq!(stream_json["source"], "innerTube");
        let stream_decoded: StreamResult =
            serde_json::from_value(stream_json).expect("deserialize stream");
        assert_eq!(stream_decoded, stream);

        let auth_status = YouTubeAuthStatus {
            is_authenticated: true,
            auth_expired: false,
        };
        let auth_json = serde_json::to_value(auth_status).expect("serialize auth status");
        assert_eq!(auth_json["isAuthenticated"], true);
        assert_eq!(auth_json["authExpired"], false);

        assert_eq!(
            clean_thumbnail_url("https://i.ytimg.com/vi/abc/maxresdefault.jpg?sqp=123"),
            "https://i.ytimg.com/vi/abc/hqdefault.jpg"
        );
        assert_eq!(
            clean_thumbnail_url("https://i.ytimg.com/vi/abc/default.jpg"),
            "https://i.ytimg.com/vi/abc/hqdefault.jpg"
        );
        assert_eq!(clean_thumbnail_url("   "), "");
        assert_eq!(
            to_high_res_image("https://is1-ssl.mzstatic.com/image/thumb/100x100bb.jpg"),
            "https://is1-ssl.mzstatic.com/image/thumb/1200x1200bb.jpg"
        );
        assert_eq!(
            to_high_res_image("https://lh3.googleusercontent.com/abc=w120-h120?foo=bar"),
            "https://lh3.googleusercontent.com/abc=w800-h800"
        );
    }

    #[test]
    fn test_loudness_gain_sign_and_clipping_clamp() {
        assert_eq!(compute_loudness_gain_db(None), 0.0);
        assert_eq!(compute_loudness_gain_db(Some(f32::NAN)), 0.0);
        assert_eq!(compute_loudness_gain_db(Some(4.5)), -4.5);
        assert_eq!(compute_loudness_gain_db(Some(-8.0)), 3.0);
        assert_eq!(compute_loudness_gain_db(Some(25.0)), -15.0);
        assert_eq!(compute_replaygain_db(Some(-6.4)), -6.4);
        assert_eq!(compute_replaygain_db(Some(7.0)), 3.0);
        assert!((db_to_linear_gain(0.0) - 1.0).abs() < 1e-6);
        assert!((db_to_linear_gain(-6.0206) - 0.5).abs() < 1e-3);
    }

    #[test]
    fn test_redact_bare_sapisid_and_credentials_debug() {
        let creds = YouTubeAuthCredentials {
            cookie: "SID=xyz; SAPISID=secret123".to_string(),
            sapisid: "secret123".to_string(),
            authuser: "0".to_string(),
        };
        let debug_out = format!("{creds:?}");
        assert!(debug_out.contains("[REDACTED]"));
        assert!(!debug_out.contains("secret123"));
        assert!(!debug_out.contains("SID=xyz"));
        assert!(debug_out.contains("authuser"));
    }

    #[test]
    fn test_db_to_linear_gain_overflow_and_to_high_res_image_whitespace() {
        let g = db_to_linear_gain(800.0);
        assert!(g.is_finite());
        assert_eq!(g, 1.0);
        assert!(db_to_linear_gain(f32::NAN).is_finite());
        assert_eq!(db_to_linear_gain(f32::NAN), 1.0);
        assert!(db_to_linear_gain(f32::INFINITY).is_finite());
        assert_eq!(db_to_linear_gain(f32::INFINITY), 1.0);
        let sub = db_to_linear_gain(-800.0);
        assert!(sub.is_finite() && (0.0..1e-30).contains(&sub));
        let under = db_to_linear_gain(-2000.0);
        assert!(under.is_finite());
        assert_eq!(under, 0.0);

        assert_eq!(to_high_res_image("   "), "");
        assert_eq!(to_high_res_image("\t\n"), "");
    }

    #[test]
    fn test_lyric_line_actual_timestamp_ms_clamps_negative_values_to_zero() {
        let mk = |secs: i32, ms: i64| LyricLine {
            timestamp_seconds: secs,
            timestamp_ms: ms,
            text: "line".to_string(),
        };
        assert_eq!(mk(-12, 0).actual_timestamp_ms(), 0);
        assert_eq!(mk(-12, -500).actual_timestamp_ms(), 0);
        assert_eq!(mk(12, -500).actual_timestamp_ms(), 0);
        assert_eq!(mk(i32::MIN, 0).actual_timestamp_ms(), 0);
        assert_eq!(mk(12, 0).actual_timestamp_ms(), 12_000);
        assert_eq!(mk(12, 12_345).actual_timestamp_ms(), 12_345);
    }
}
