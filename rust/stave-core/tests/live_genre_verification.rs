use std::sync::Arc;
use std::time::Duration;

use stave_core::{CatalogClient, DiagnosticsBuffer, GenreId};

const LITERAL_GENRE_KEYWORDS: &[&str] = &[
    "pop",
    "hip-hop",
    "hip hop",
    "italiana",
    "italian",
    "electronic",
    "rock",
    "r&b",
    "indie",
    "jazz",
    "classica",
    "classical",
    "metal",
    "latin",
    "latina",
    "reggaeton",
    "soul",
    "funk",
    "soul & funk",
];

fn is_literal_genre_keyword(value: &str) -> bool {
    let norm = value.trim().to_lowercase();
    LITERAL_GENRE_KEYWORDS.contains(&norm.as_str())
}

#[tokio::test]
#[ignore = "live network test against api.deezer.com"]
async fn verify_all_12_genres_live() {
    let diagnostics = Arc::new(DiagnosticsBuffer::new(64));
    let client = CatalogClient::with_defaults(diagnostics).expect("catalog client init");

    println!("\n=== LIVE DEEZER 12-GENRE VERIFICATION ===");
    for genre in GenreId::ALL {
        let overview = client
            .get_genre_overview(genre)
            .await
            .unwrap_or_else(|e| panic!("genre {} failed: {e}", genre.as_slug()));

        println!(
            "\n[{}] tracks={} playlists={} albums={} partial_error={:?}",
            genre.as_slug(),
            overview.tracks.len(),
            overview.playlists.len(),
            overview.albums.len(),
            overview.partial_error
        );
        for (idx, track) in overview.tracks.iter().take(5).enumerate() {
            println!("  {}. {} — {}", idx + 1, track.title, track.artist);
        }
        println!(
            "  playlists: {}",
            overview
                .playlists
                .iter()
                .take(3)
                .map(|p| format!("{} ({})", p.title, p.id))
                .collect::<Vec<_>>()
                .join(" | ")
        );

        assert!(
            overview.tracks.len() >= 10,
            "genre {} returned too few tracks: {}",
            genre.as_slug(),
            overview.tracks.len()
        );
        assert!(
            overview.playlists.len() >= 2,
            "genre {} returned too few playlists: {}",
            genre.as_slug(),
            overview.playlists.len()
        );

        for (idx, track) in overview.tracks.iter().take(5).enumerate() {
            assert!(
                !is_literal_genre_keyword(&track.title),
                "genre {} track #{} has literal genre title: {:?}",
                genre.as_slug(),
                idx + 1,
                track.title
            );
            assert!(
                !is_literal_genre_keyword(&track.artist),
                "genre {} track #{} has literal genre artist: {:?}",
                genre.as_slug(),
                idx + 1,
                track.artist
            );
        }

        tokio::time::sleep(Duration::from_millis(250)).await;
    }
    println!("\n=== ALL 12 GENRES PASSED LIVE VERIFICATION ===");
}
