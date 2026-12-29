#[cfg(feature = "full")]
pub mod backup;
#[cfg(feature = "full")]
pub mod catalog;
pub mod diagnostics;
pub mod error;
#[cfg(feature = "full")]
pub mod library;
#[cfg(feature = "full")]
pub mod local_media;
#[cfg(any(feature = "lyrics", feature = "full"))]
pub mod lyrics;
pub mod models;
#[cfg(feature = "full")]
pub mod playlist_url;
pub mod stream;

#[cfg(test)]
pub(crate) mod test_support;

#[cfg(feature = "full")]
pub use backup::{
    enrich_and_import_playlist, export_backup_to_zip, import_backup_from_path,
    import_backup_from_reader, parse_playlist_import_text, BackupImportMode, BackupImportSummary,
    PlaylistFileTrack, PlaylistImportSummary,
};
#[cfg(feature = "full")]
pub use catalog::{CatalogClient, CatalogConfig};
pub use diagnostics::{redact_sensitive_data, DiagnosticEntry, DiagnosticsBuffer};
pub use error::{StaveError, StaveResult};
#[cfg(feature = "full")]
pub use library::{
    AlbumListeningStat, ArtistListeningStat, DailyListeningBucket, DailyMix, DesktopSettings,
    DiscoveryStats, DownloadedTrackEntry, HeatmapCell, LibrarySnapshot, LibraryStore,
    ListeningEventKind, ListeningEventMeta, ListeningPeriodComparison, ListeningStats,
    LocalFileRecord, LocalFolder, LocalTrackEntry, MostRepeatedDayStat, PlaybackSession,
    TrackListeningStat,
};
#[cfg(feature = "full")]
pub use local_media::{
    compute_local_track_id, parse_replaygain_db, scan_all_local_folders, scan_local_folder,
    LocalScanSummary,
};
#[cfg(any(feature = "lyrics", feature = "full"))]
pub use lyrics::{LrcLibClient, LyricsConfig};
pub use models::*;
#[cfg(feature = "full")]
pub use playlist_url::{
    import_playlist_from_url_preview, PlaylistUrlClient, PlaylistUrlConfig, PlaylistUrlPlatform,
    PlaylistUrlPreview, PlaylistUrlTrack, MAX_URL_IMPORT_TRACKS, URL_ENRICH_CONCURRENCY,
};
pub use stream::{is_public_ip, PublicIpDnsResolver, StreamConfig, StreamResolver};
