import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import type { NativeLocaleStrings } from './i18n/decodeRustMessage';
import type { Locale } from './i18n/types';
import type {
  Album,
  Artist,
  ArtistDetails,
  BackupImportMode,
  BackupImportSummary,
  CatalogSearchResult,
  DailyMix,
  DesktopSettings,
  DesktopUpdateInfo,
  DesktopUpdateProgress,
  DesktopYouTubeAuthStatus,
  DownloadProgressEvent,
  DownloadedTrackEntry,
  GenreId,
  GenreOverview,
  GpuCompositingSettingStatus,
  HomeFeed,
  LibrarySnapshot,
  ListeningEventKind,
  ListeningStats,
  LocalScanSummary,
  LyricsResult,
  PartyUiState,
  PlaybackSession,
  PlaybackSnapshot,
  PlaybackStatePayload,
  PlaybackTick,
  Playlist,
  PlaylistImportSummary,
  PlaylistUrlPreview,
  ProxyDiagnosticsSnapshot,
  SleepTimerMode,
  SmtcEvent,
  Track,
  UiResumeState,
} from './types';

const VALID_SMTC_EVENTS: ReadonlySet<string> = new Set<SmtcEvent>([
  'play',
  'pause',
  'toggle',
  'next',
  'previous',
  'stop',
]);

export function searchCatalog(
  query: string,
  limit?: number,
): Promise<CatalogSearchResult> {
  return invoke<CatalogSearchResult>('search_catalog', { query, limit });
}

export function getGenreOverview(
  genreId: GenreId,
  forceRefresh = false,
): Promise<GenreOverview> {
  return invoke<GenreOverview>('get_genre_overview', {
    genreId,
    forceRefresh,
  });
}

export function getCatalogPlaylist(
  playlistId: string,
  forceRefresh = false,
): Promise<Playlist> {
  return invoke<Playlist>('get_catalog_playlist', {
    playlistId,
    forceRefresh,
  });
}

export function getAlbumTracks(albumId: string): Promise<Album> {
  return invoke<Album>('get_album_tracks', { albumId });
}

export function resolveAlbumTracks(
  albumId: string | null,
  albumTitle: string,
  artistName: string,
): Promise<Album> {
  return invoke<Album>('resolve_album_tracks', {
    albumId,
    albumTitle,
    artistName,
  });
}

export function getArtistTopTracks(
  artistId: string,
  limit?: number,
): Promise<Track[]> {
  return invoke<Track[]>('get_artist_top_tracks', { artistId, limit });
}

export function getArtistDetails(
  artistId: string | null,
  artistName: string,
): Promise<ArtistDetails> {
  return invoke<ArtistDetails>('get_artist_details', {
    artistId,
    artistName,
  });
}

export function getTrackRadio(
  track: Track,
  excludeIds: string[] = [],
  limit = 15,
): Promise<Track[]> {
  return invoke<Track[]>('get_track_radio', { track, excludeIds, limit });
}

export function toggleSaveAlbum(album: Album): Promise<boolean> {
  return invoke<boolean>('toggle_save_album', { album });
}

export function toggleFollowArtist(artist: Artist): Promise<boolean> {
  return invoke<boolean>('toggle_follow_artist', { artist });
}

export function recordTrackPlay(track: Track): Promise<void> {
  return invoke<void>('record_track_play', { track });
}

export function getPlaybackSession(): Promise<PlaybackSession> {
  return invoke<PlaybackSession>('get_playback_session');
}

export function savePlaybackSession(
  session: PlaybackSession,
): Promise<PlaybackSession> {
  return invoke<PlaybackSession>('save_playback_session', { session });
}

function sanitizeDurationSeconds(value: number): number {
  return Number.isFinite(value) ? Math.max(0, Math.round(value)) : 0;
}

export function fetchTrackLyrics(
  title: string,
  artist: string,
  album: string,
  durationSeconds: number,
): Promise<LyricsResult> {
  return invoke<LyricsResult>('fetch_track_lyrics', {
    title,
    artist,
    album,
    durationSeconds: sanitizeDurationSeconds(durationSeconds),
  });
}

export function updatePlaybackState(
  payload: PlaybackStatePayload,
): Promise<void> {
  return invoke<void>('update_playback_state', {
    title: payload.title,
    artist: payload.artist,
    album: payload.album,
    durationSeconds: sanitizeDurationSeconds(payload.durationSeconds),
    playing: payload.playing,
    positionSeconds: payload.positionSeconds,
  });
}

export function getProxyDiagnostics(): Promise<ProxyDiagnosticsSnapshot> {
  return invoke<ProxyDiagnosticsSnapshot>('get_proxy_diagnostics');
}

export function getHomeFeed(): Promise<HomeFeed> {
  return invoke<HomeFeed>('get_home_feed');
}

export function getLibrarySnapshot(): Promise<LibrarySnapshot> {
  return invoke<LibrarySnapshot>('get_library_snapshot');
}

export function toggleLikeTrack(track: Track): Promise<boolean> {
  return invoke<boolean>('toggle_like_track', { track });
}

export function createPlaylist(
  title: string,
  description: string,
): Promise<Playlist> {
  return invoke<Playlist>('create_playlist', { title, description });
}

export function renamePlaylist(
  playlistId: string,
  title: string,
  description: string | null = null,
): Promise<boolean> {
  return invoke<boolean>('rename_playlist', { playlistId, title, description });
}

export function deletePlaylist(playlistId: string): Promise<boolean> {
  return invoke<boolean>('delete_playlist', { playlistId });
}

export function addTrackToPlaylist(
  playlistId: string,
  track: Track,
): Promise<boolean> {
  return invoke<boolean>('add_track_to_playlist', { playlistId, track });
}

export function removeTrackFromPlaylist(
  playlistId: string,
  trackId: string,
): Promise<boolean> {
  return invoke<boolean>('remove_track_from_playlist', { playlistId, trackId });
}

export function reorderPlaylistTrack(
  playlistId: string,
  trackId: string,
  toIndex: number,
): Promise<Track[]> {
  return invoke<Track[]>('reorder_playlist_track', {
    playlistId,
    trackId,
    toIndex,
  });
}

export function clearRecentlyPlayed(): Promise<void> {
  return invoke<void>('clear_recently_played');
}

export function pickAndAddLocalFolder(): Promise<LocalScanSummary | null> {
  return invoke<LocalScanSummary | null>('pick_and_add_local_folder');
}

export function removeLocalFolder(folderId: number): Promise<void> {
  return invoke<void>('remove_local_folder', { folderId });
}

export function rescanLocalFolders(): Promise<LocalScanSummary> {
  return invoke<LocalScanSummary>('rescan_local_folders');
}

export function pickAndExportBackup(): Promise<string | null> {
  return invoke<string | null>('pick_and_export_backup');
}

export function pickAndImportBackup(
  mode: BackupImportMode,
): Promise<BackupImportSummary | null> {
  return invoke<BackupImportSummary | null>('pick_and_import_backup', { mode });
}

export function pickAndImportPlaylistFile(
  playlistTitle: string | null = null,
): Promise<PlaylistImportSummary | null> {
  return invoke<PlaylistImportSummary | null>('pick_and_import_playlist_file', {
    playlistTitle,
  });
}

export function inspectPlaylistUrl(url: string): Promise<PlaylistUrlPreview> {
  return invoke<PlaylistUrlPreview>('inspect_playlist_url', { url });
}

export function importPlaylistFromPreview(
  preview: PlaylistUrlPreview,
  customTitle: string | null = null,
): Promise<PlaylistImportSummary> {
  return invoke<PlaylistImportSummary>('import_playlist_from_preview', {
    preview,
    customTitle,
  });
}

export function saveDesktopSettings(
  settings: DesktopSettings,
): Promise<DesktopSettings> {
  return invoke<DesktopSettings>('save_desktop_settings', { settings });
}

export function trigger403RecoveryTest(trackKey = ''): Promise<boolean> {
  return invoke<boolean>('trigger_403_recovery_test', { trackKey });
}

export function onSmtcEvent(
  handler: (event: SmtcEvent) => void,
): Promise<UnlistenFn> {
  return listen<string>('smtc-event', (event) => {
    if (VALID_SMTC_EVENTS.has(event.payload)) {
      handler(event.payload as SmtcEvent);
    }
  });
}

export function partyGetState(): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_get_state');
}

export function partyCreateRoom(
  displayName: string,
  initialTrack: Track | null,
  initialPosMs: number,
  initialPlaying: boolean,
): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_create_room', {
    displayName,
    initialTrack,
    initialPosMs: Math.max(0, Math.round(initialPosMs)),
    initialPlaying,
  });
}

export function partyJoinRoom(
  roomCode: string,
  displayName: string,
): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_join_room', { roomCode, displayName });
}

export function partyLeaveRoom(): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_leave_room');
}

export function partyAddTrack(track: Track): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_add_track', { track });
}

export function partyPlayTrackNow(track: Track): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_play_track_now', { track });
}

export function partyPlayQueueItem(queueItemId: string): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_play_queue_item', { queueItemId });
}

export function partyRemoveTrack(queueItemId: string): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_remove_track', { queueItemId });
}

export function partyMoveTrack(
  queueItemId: string,
  toIndex: number,
): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_move_track', { queueItemId, toIndex });
}

export function partyTogglePlayPause(
  isPlaying?: boolean,
  positionMs?: number,
): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_toggle_play_pause', {
    isPlaying: isPlaying ?? null,
    positionMs: positionMs !== undefined ? Math.max(0, Math.round(positionMs)) : null,
  });
}

export function partyStop(): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_stop');
}

export function partyNext(): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_next');
}

export function partyPrevious(): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_previous');
}

export function partySetPermissions(
  allowGuestControls: boolean,
): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_set_permissions', { allowGuestControls });
}

export function partySetListenAlong(enabled: boolean): Promise<PartyUiState> {
  return invoke<PartyUiState>('party_set_listen_along', { enabled });
}

export function partySyncHostPlayback(
  queueItemId: string | null,
  isPlaying: boolean,
  positionMs: number,
  durationSeconds?: number,
): Promise<void> {
  return invoke<void>('party_sync_host_playback', {
    queueItemId,
    isPlaying,
    positionMs: Math.max(0, Math.round(positionMs)),
    durationSeconds:
      durationSeconds && Number.isFinite(durationSeconds) && durationSeconds > 0
        ? Math.round(durationSeconds)
        : null,
  });
}

export function onPartyState(
  handler: (state: PartyUiState) => void,
): Promise<UnlistenFn> {
  return listen<PartyUiState>('party-state', (event) => {
    if (event.payload) {
      handler(event.payload);
    }
  });
}

export function recordListeningEvent(
  track: Track,
  listenedSeconds: number,
  eventType: ListeningEventKind,
): Promise<void> {
  return invoke<void>('record_listening_event', {
    track,
    listenedSeconds: Math.max(0, Math.round(listenedSeconds)),
    eventType,
  });
}

export function getListeningStats(rangeDays: number): Promise<ListeningStats> {
  const tzOffsetMinutes = -new Date().getTimezoneOffset();
  return invoke<ListeningStats>('get_listening_stats', {
    rangeDays,
    tzOffsetMinutes,
  });
}

export function getDailyMixes(utcDaySeed?: number): Promise<DailyMix[]> {
  return invoke<DailyMix[]>('get_daily_mixes', {
    utcDaySeed: utcDaySeed ?? null,
  });
}

export function downloadTrack(track: Track): Promise<DownloadedTrackEntry> {
  return invoke<DownloadedTrackEntry>('download_track', { track });
}

export function removeDownloadedTrack(trackId: string): Promise<boolean> {
  return invoke<boolean>('remove_downloaded_track', { trackId });
}

export function clearAllDownloads(): Promise<number> {
  return invoke<number>('clear_all_downloads');
}

export function listDownloadedTracks(): Promise<DownloadedTrackEntry[]> {
  return invoke<DownloadedTrackEntry[]>('list_downloaded_tracks');
}

export function onDownloadProgress(
  handler: (event: DownloadProgressEvent) => void,
): Promise<UnlistenFn> {
  return listen<DownloadProgressEvent>('download-progress', (event) => {
    if (event.payload) handler(event.payload);
  });
}

export function pickAndSetPlaylistCover(
  playlistId: string,
): Promise<string | null> {
  return invoke<string | null>('pick_and_set_playlist_cover', { playlistId });
}

export function clearPlaylistCover(playlistId: string): Promise<boolean> {
  return invoke<boolean>('clear_playlist_cover', { playlistId });
}

export function pickAndExportPlaylistM3u(
  playlistId: string,
  suggestedName: string,
): Promise<string | null> {
  return invoke<string | null>('pick_and_export_playlist_m3u', {
    playlistId,
    suggestedName,
  });
}

export function getRecentSearches(): Promise<string[]> {
  return invoke<string[]>('get_recent_searches');
}

export function saveRecentSearch(query: string): Promise<string[]> {
  return invoke<string[]>('save_recent_search', { query });
}

export function removeRecentSearch(query: string): Promise<string[]> {
  return invoke<string[]>('remove_recent_search', { query });
}

export function clearRecentSearches(): Promise<void> {
  return invoke<void>('clear_recent_searches');
}

export function getYouTubeAuthStatus(): Promise<DesktopYouTubeAuthStatus> {
  return invoke<DesktopYouTubeAuthStatus>('get_youtube_auth_status');
}

export function saveYouTubeAuth(
  cookie: string,
  sapisid: string | null,
  authUser: string | null,
): Promise<DesktopYouTubeAuthStatus> {
  return invoke<DesktopYouTubeAuthStatus>('save_youtube_auth', {
    cookie,
    sapisid,
    authUser,
  });
}

export function clearYouTubeAuth(): Promise<DesktopYouTubeAuthStatus> {
  return invoke<DesktopYouTubeAuthStatus>('clear_youtube_auth');
}

export function checkDesktopUpdate(): Promise<DesktopUpdateInfo> {
  return invoke<DesktopUpdateInfo>('check_desktop_update');
}

export function downloadAndInstallDesktopUpdate(): Promise<string> {
  return invoke<string>('download_and_install_desktop_update');
}

export function onDesktopUpdateProgress(
  handler: (progress: DesktopUpdateProgress) => void,
): Promise<UnlistenFn> {
  return listen<DesktopUpdateProgress>('desktop-update-progress', (event) => {
    handler(event.payload);
  });
}

// Phase 2a: Authoritative Rust PlaybackController commands & events
export function playbackGetSnapshot(): Promise<PlaybackSnapshot> {
  return invoke<PlaybackSnapshot>('playback_get_snapshot');
}

export function playbackPlayTrack(
  track: Track,
  sourceQueue: Track[],
): Promise<void> {
  return invoke<void>('playback_play_track', { track, sourceQueue });
}

export function playbackPlayAt(index: number): Promise<void> {
  return invoke<void>('playback_play_at', { index });
}

export function playbackTogglePlay(): Promise<void> {
  return invoke<void>('playback_toggle_play');
}

export function playbackPlay(): Promise<void> {
  return invoke<void>('playback_play');
}

export function playbackPause(): Promise<void> {
  return invoke<void>('playback_pause');
}

export function playbackStop(): Promise<void> {
  return invoke<void>('playback_stop');
}

export function playbackNext(): Promise<void> {
  return invoke<void>('playback_next');
}

export function playbackPrevious(): Promise<void> {
  return invoke<void>('playback_previous');
}

export function playbackSeek(seconds: number): Promise<void> {
  return invoke<void>('playback_seek', { seconds });
}

export function playbackSetVolume(volume: number): Promise<void> {
  return invoke<void>('playback_set_volume', { volume });
}

export function playbackToggleMute(): Promise<void> {
  return invoke<void>('playback_toggle_mute');
}

export function playbackToggleShuffle(): Promise<void> {
  return invoke<void>('playback_toggle_shuffle');
}

export function playbackCycleRepeat(): Promise<void> {
  return invoke<void>('playback_cycle_repeat');
}

export function playbackPlayNext(track: Track): Promise<void> {
  return invoke<void>('playback_play_next', { track });
}

export function playbackAddToQueue(track: Track): Promise<void> {
  return invoke<void>('playback_add_to_queue', { track });
}

export function playbackMoveQueueItem(
  fromIndex: number,
  toIndex: number,
): Promise<void> {
  return invoke<void>('playback_move_queue_item', { fromIndex, toIndex });
}

export function playbackRemoveQueueItem(index: number): Promise<void> {
  return invoke<void>('playback_remove_queue_item', { index });
}

export function playbackClearUpcoming(): Promise<void> {
  return invoke<void>('playback_clear_upcoming');
}

export function playbackSeedQueueIfEmpty(tracks: Track[]): Promise<void> {
  return invoke<void>('playback_seed_queue_if_empty', { tracks });
}

export function playbackStartRadio(seedTrack: Track): Promise<void> {
  return invoke<void>('playback_start_radio', { seedTrack });
}

export function playbackRetryStream(): Promise<void> {
  return invoke<void>('playback_retry_stream');
}

export function playbackSetPlaybackRate(rate: number): Promise<void> {
  return invoke<void>('playback_set_playback_rate', { rate });
}

export function playbackCycleSpeed(): Promise<void> {
  return invoke<void>('playback_cycle_speed');
}

export function playbackSetEq(
  enabled: boolean,
  gains: readonly number[],
  bassBoostDb: number,
): Promise<void> {
  return invoke<void>('playback_set_eq', {
    enabled,
    gains: [
      gains[0] ?? 0,
      gains[1] ?? 0,
      gains[2] ?? 0,
      gains[3] ?? 0,
      gains[4] ?? 0,
    ],
    bassBoostDb,
  });
}

export function playbackSetLoudness(enabled: boolean): Promise<void> {
  return invoke<void>('playback_set_loudness', { enabled });
}

export function playbackSetAutoplay(enabled: boolean): Promise<void> {
  return invoke<void>('playback_set_autoplay', { enabled });
}

export function playbackSetAudioQuality(quality: string): Promise<void> {
  return invoke<void>('playback_set_audio_quality', { quality });
}

export function playbackSetSleepTimer(
  mode: SleepTimerMode,
  minutes?: number,
): Promise<void> {
  return invoke<void>('playback_set_sleep_timer', {
    mode,
    minutes: minutes ?? null,
  });
}

export function onPlaybackState(
  handler: (snapshot: PlaybackSnapshot) => void,
): Promise<UnlistenFn> {
  return listen<PlaybackSnapshot>('playback-state', (event) => {
    if (event.payload) handler(event.payload);
  });
}

export function onPlaybackTick(
  handler: (tick: PlaybackTick) => void,
): Promise<UnlistenFn> {
  return listen<PlaybackTick>('playback-tick', (event) => {
    if (event.payload) handler(event.payload);
  });
}

export function getGpuCompositingSetting(): Promise<GpuCompositingSettingStatus> {
  return invoke<GpuCompositingSettingStatus>('get_gpu_compositing_setting');
}

export function setGpuCompositingSetting(
  disable: boolean,
): Promise<GpuCompositingSettingStatus> {
  return invoke<GpuCompositingSettingStatus>('set_gpu_compositing_setting', {
    disable,
  });
}

export function playbackSetFftSubscription(subscribed: boolean): Promise<void> {
  return invoke<void>('playback_set_fft_subscription', { subscribed });
}

export function onPlaybackFft(
  handler: (bars: number[]) => void,
): Promise<UnlistenFn> {
  return listen<number[]>('playback-fft', (event) => {
    if (Array.isArray(event.payload)) handler(event.payload);
  });
}

export function getUiResumeState(): Promise<UiResumeState> {
  return invoke<UiResumeState>('get_ui_resume_state');
}

export function setUiResumeState(
  activeView: string,
  activeLibraryTab: string,
): Promise<UiResumeState> {
  return invoke<UiResumeState>('set_ui_resume_state', {
    activeView,
    activeLibraryTab,
  });
}

export function listActiveDownloads(): Promise<DownloadProgressEvent[]> {
  return invoke<DownloadProgressEvent[]>('list_active_downloads');
}

export function reportUiReopenPhase(phase: 'hydrated' | 'interactive'): Promise<void> {
  return invoke<void>('report_ui_reopen_phase', { phase });
}

export function syncNativeLocale(
  locale: Locale,
  labels: NativeLocaleStrings,
): Promise<void> {
  return invoke<void>('sync_native_locale', { locale, labels });
}
