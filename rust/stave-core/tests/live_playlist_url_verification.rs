use std::sync::Arc;

use stave_core::{DiagnosticsBuffer, PlaylistUrlClient, PlaylistUrlPlatform};

#[tokio::test]
#[ignore = "live network test against Spotify, Apple Music, Deezer, and YouTube"]
async fn verify_all_4_playlist_url_platforms_live() {
    let client = PlaylistUrlClient::with_defaults(Arc::new(DiagnosticsBuffer::new(64)))
        .expect("playlist url client init");

    let cases = [
        (
            PlaylistUrlPlatform::Spotify,
            "https://open.spotify.com/playlist/37i9dQZF1DWXRqgorJj26U",
        ),
        (
            PlaylistUrlPlatform::AppleMusic,
            "https://music.apple.com/it/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb",
        ),
        (
            PlaylistUrlPlatform::Deezer,
            "https://www.deezer.com/playlist/1116187241",
        ),
        (
            PlaylistUrlPlatform::Youtube,
            "https://www.youtube.com/playlist?list=PLMC9KNkIncKtPzgY-5rmhvj7fax8fdxoj",
        ),
    ];

    println!("\n=== LIVE 4-PLATFORM PLAYLIST URL VERIFICATION ===");
    for (expected_platform, url) in cases {
        let preview = client
            .inspect_url(url)
            .await
            .unwrap_or_else(|e| panic!("failed {expected_platform:?} ({url}): {e}"));

        println!(
            "\n[{:?}] title={:?} tracks={} total_available={:?} truncated={} reason={:?}",
            preview.platform,
            preview.title,
            preview.track_count,
            preview.total_available,
            preview.truncated,
            preview.truncation_reason
        );
        for (i, t) in preview.tracks.iter().take(3).enumerate() {
            println!("  {}. {} — {} ({}s)", i + 1, t.title, t.artist, t.duration_seconds);
        }

        assert_eq!(preview.platform, Some(expected_platform));
        assert!(
            preview.track_count >= 20,
            "{expected_platform:?} returned too few tracks: {}",
            preview.track_count
        );
    }
    println!("\n=== ALL 4 PLATFORMS PASSED LIVE VERIFICATION ===");
}
