use std::sync::Arc;

use stave_core::{DiagnosticsBuffer, StaveError, StreamConfig, StreamResolver, Track};
use url::Url;

fn is_direct_googlevideo(raw_url: &str) -> bool {
    let Ok(parsed) = Url::parse(raw_url) else {
        return false;
    };
    if parsed.scheme() != "https" {
        return false;
    }
    let Some(host) = parsed.host_str() else {
        return false;
    };
    let lower = host.to_ascii_lowercase();
    lower == "googlevideo.com" || lower.ends_with(".googlevideo.com")
}

fn error_label(err: &StaveError) -> &'static str {
    match err {
        StaveError::Network(_) => "network",
        StaveError::BotChallenge(_) => "bot_challenge",
        StaveError::AuthExpired(_) => "auth_expired",
        StaveError::NotFound(_) => "not_found",
        StaveError::Io(_) => "io",
        StaveError::Database(_) => "database",
        StaveError::InvalidInput(_) => "invalid_input",
    }
}

fn sample_tracks() -> Vec<Track> {
    vec![
        Track {
            id: "dz_live_1".to_string(),
            title: "Blinding Lights".to_string(),
            artist: "The Weeknd".to_string(),
            duration_seconds: 200,
            ..Default::default()
        },
        Track {
            id: "dz_live_2".to_string(),
            title: "Instant Crush".to_string(),
            artist: "Daft Punk".to_string(),
            duration_seconds: 337,
            ..Default::default()
        },
        Track {
            id: "dz_live_3".to_string(),
            title: "Cenere".to_string(),
            artist: "Lazza".to_string(),
            duration_seconds: 208,
            ..Default::default()
        },
        Track {
            id: "dz_live_4".to_string(),
            title: "Creep".to_string(),
            artist: "Radiohead".to_string(),
            duration_seconds: 238,
            ..Default::default()
        },
        Track {
            id: "dz_live_5".to_string(),
            title: "Birds of a Feather".to_string(),
            artist: "Billie Eilish".to_string(),
            duration_seconds: 210,
            ..Default::default()
        },
    ]
}

#[tokio::test]
#[ignore = "live network test against anonymous YouTube InnerTube"]
async fn live_anonymous_innertube_sample_resolution() {
    let config = StreamConfig {
        enable_public_fallbacks: false,
        ..Default::default()
    };
    let diagnostics = Arc::new(DiagnosticsBuffer::new(128));
    let resolver = StreamResolver::new(config, diagnostics).expect("build stream resolver");

    let tracks = sample_tracks();
    let mut successes = 0usize;
    let mut bot_challenges = 0usize;
    let mut other_errors = 0usize;
    let mut direct_googlevideo_count = 0usize;

    println!(
        "title | artist | status | source | client | itag | bitrate_kbps | loudness_db | latency_ms | is_direct_googlevideo"
    );

    for track in &tracks {
        match resolver.resolve_stream(track, &[]).await {
            Ok(result) => {
                successes += 1;
                let is_direct = is_direct_googlevideo(&result.url);
                if is_direct {
                    direct_googlevideo_count += 1;
                }
                let bitrate_kbps = result.bitrate / 1000;
                let loudness = result
                    .loudness_db
                    .map(|v| format!("{v:.2}"))
                    .unwrap_or_else(|| "none".to_string());
                println!(
                    "{} | {} | ok | {:?} | {} | {} | {} | {} | {} | {}",
                    track.title,
                    track.artist,
                    result.source,
                    result.client_name,
                    result.itag,
                    bitrate_kbps,
                    loudness,
                    result.latency_ms,
                    is_direct
                );
            }
            Err(StaveError::BotChallenge(_)) => {
                bot_challenges += 1;
                println!(
                    "{} | {} | bot_challenge | none | none | - | - | - | - | false",
                    track.title, track.artist
                );
            }
            Err(err) => {
                other_errors += 1;
                println!(
                    "{} | {} | {} | none | none | - | - | - | - | false",
                    track.title,
                    track.artist,
                    error_label(&err)
                );
            }
        }
    }

    println!(
        "SUMMARY: total={} successes={} bot_challenges={} other_errors={} direct_googlevideo={}",
        tracks.len(),
        successes,
        bot_challenges,
        other_errors,
        direct_googlevideo_count
    );

    if bot_challenges == 0 {
        assert!(
            successes >= 4,
            "expected at least 4/5 anonymous InnerTube resolutions without bot challenge, got {successes}/{} (other_errors={other_errors})",
            tracks.len()
        );
        assert_eq!(
            direct_googlevideo_count, successes,
            "expected all resolved anonymous streams to be direct googlevideo URLs, got {direct_googlevideo_count}/{successes}"
        );
    } else {
        println!(
            "NOTE: transient YouTube BotChallenge observed ({bot_challenges}/{} tracks); skipping >=4/5 assertion",
            tracks.len()
        );
    }
}

#[tokio::test]
#[ignore = "live network test for Casa Gospel album matching"]
async fn live_casa_gospel_album_resolution() {
    let expected = [
        ("dz_3140146171", "EGLI È IL RE", 177, "OIUMtQauSGU"),
        ("dz_3140146181", "POSTO MIO", 200, "KsHrkXAo-R0"),
        ("dz_3140146191", "BLESS SU BLESS", 160, "w9gFmOp-3ow"),
        ("dz_3140146201", "BACK TO BACK", 137, "fLhb8udZVK0"),
        ("dz_3140146211", "COME POLVERE", 194, "IZxiQ6K-xgA"),
        ("dz_3140146221", "SO CHE CI SEI", 172, "KMIklqCuE2A"),
        ("dz_3140146231", "ONE KING", 151, "AYNmeOPNZYI"),
        ("dz_3140146241", "OCCHI MIEI", 154, "Fl8pmLesUy0"),
    ];
    let config = StreamConfig {
        enable_public_fallbacks: false,
        ..Default::default()
    };
    let resolver =
        StreamResolver::new(config, Arc::new(DiagnosticsBuffer::new(128))).expect("build resolver");

    let mut matched = 0usize;
    for (id, title, duration_seconds, expected_vid) in expected {
        let track = Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: "tha Supreme".to_string(),
            duration_seconds,
            ..Default::default()
        };
        let resolved_vid = resolver
            .resolve_video_id(&track)
            .await
            .unwrap_or_else(|e| panic!("resolve_video_id failed for {title}: {e}"));
        let stream = resolver
            .resolve_stream(&track, &[])
            .await
            .unwrap_or_else(|e| panic!("resolve_stream failed for {title}: {e}"));
        println!(
            "{title:15} | vid={resolved_vid} (expected {expected_vid}) | client={} | itag={} | direct_gv={}",
            stream.client_name,
            stream.itag,
            is_direct_googlevideo(&stream.url)
        );
        assert_eq!(
            resolved_vid, expected_vid,
            "wrong video resolved for Casa Gospel track '{title}'"
        );
        assert!(
            is_direct_googlevideo(&stream.url),
            "expected direct googlevideo URL for '{title}'"
        );
        matched += 1;
    }
    assert_eq!(matched, expected.len());
}
