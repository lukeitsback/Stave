import type { LocalePreference } from './i18n/types';
import type { ThemePreference } from './theme';

export interface Track {
  id: string;
  title: string;
  artist: string;
  album: string;
  coverUrl: string;
  durationSeconds: number;
  isLiked: boolean;
  streamUrl: string | null;
  albumId: string | null;
  artistId: string | null;
  addedAt: number;
}

export interface Album {
  id: string;
  title: string;
  artist: string;
  coverUrl: string;
  releaseYear: string;
  recordType: string;
  tracks: Track[];
}

export interface Artist {
  id: string;
  name: string;
  imageUrl: string;
  monthlyListeners: string;
  fanCount: number;
}

export interface ArtistDetails {
  artist: Artist;
  topTracks: Track[];
  albums: Album[];
}

export interface Playlist {
  id: string;
  title: string;
  description: string;
  coverUrl: string;
  trackCount: number;
  tracks: Track[];
  customCoverUrl: string | null;
  isPublic: boolean;
  featuredArtists: string;
  updatedAt: number;
}

export interface LyricLine {
  timestampSeconds: number;
  timestampMs: number;
  text: string;
}

export interface LyricsResult {
  lines: LyricLine[];
  synced: boolean;
  instrumental: boolean;
}

export interface CatalogSearchResult {
  tracks: Track[];
  albums: Album[];
  artists: Artist[];
}

export type GenreId =
  | 'pop'
  | 'hip_hop'
  | 'italian'
  | 'electronic'
  | 'rock'
  | 'rnb'
  | 'indie'
  | 'jazz'
  | 'classical'
  | 'metal'
  | 'latin'
  | 'soul_funk';

export interface CatalogPlaylistSummary {
  id: string;
  title: string;
  description: string;
  coverUrl: string;
  creator: string;
  trackCount: number;
}

export interface GenreOverview {
  genreId: GenreId;
  tracks: Track[];
  playlists: CatalogPlaylistSummary[];
  albums: Album[];
  fetchedAtMs: number;
  fromCache: boolean;
  isStaleOffline: boolean;
  partialError: string | null;
}

export type StreamSource = 'innerTube' | 'piped' | 'audius' | 'local';

export interface ProxyDiagnosticsSnapshot {
  proxyPort: number;
  smtcStatus: string;
  smtcEvents: string[];
  coreLogs: string;
}

export type SmtcEvent = 'play' | 'pause' | 'toggle' | 'next' | 'previous' | 'stop';

export interface PlaybackStatePayload {
  title: string;
  artist: string;
  album: string;
  durationSeconds: number;
  playing: boolean;
  positionSeconds: number;
}

export type AppView = 'home' | 'search' | 'library' | 'party' | 'stats';
export type LibraryTab = 'likes' | 'playlists' | 'albums' | 'artists' | 'downloads' | 'local';
export type AudioQuality = 'auto' | 'high' | 'medium';
export type RepeatMode = 'off' | 'all' | 'one';
export type RightPanel = 'none' | 'lyrics' | 'queue';

export interface PlaybackSession {
  queue: Track[];
  currentIndex: number;
  positionSeconds: number;
}

export interface HomeFeed {
  italianChart: Track[];
  globalChart: Track[];
  recentlyPlayed: Track[];
  localTrackCount: number;
  chartsError: string | null;
}

export interface LocalFolder {
  id: number;
  path: string;
  canonicalPath: string;
  addedAt: number;
  lastScannedAt: number | null;
}

export interface LocalTrackEntry {
  track: Track;
  folderId: number;
  replaygainDb: number | null;
  hasCover: boolean;
}

export interface DesktopSettings {
  theme: ThemePreference;
  language: LocalePreference;
  loudnessEnabled: boolean;
  eqEnabled: boolean;
  eqGains: [number, number, number, number, number];
  bassBoostDb: number;
  volume: number;
  audioQuality: string;
  shuffleEnabled: boolean;
  repeatMode: RepeatMode;
  autoplayEnabled: boolean;
  closeToTray: boolean;
  playbackRate: number;
  discordRpcEnabled: boolean;
}

export interface LibrarySnapshot {
  likedTracks: Track[];
  likedTrackIds: string[];
  playlists: Playlist[];
  savedAlbums: Album[];
  savedAlbumIds: string[];
  followedArtists: Artist[];
  followedArtistIds: string[];
  recentlyPlayed: Track[];
  localFolders: LocalFolder[];
  localTracks: LocalTrackEntry[];
  settings: DesktopSettings;
}

export interface LocalScanSummary {
  foldersScanned: number;
  filesTotal: number;
  added: number;
  updated: number;
  unchanged: number;
  rematched: number;
  removed: number;
  errors: number;
}

export type BackupImportMode = 'merge' | 'replaceAll';

export interface BackupImportSummary {
  mode: BackupImportMode;
  likedCount: number;
  playlistsCount: number;
  recentlyPlayedCount: number;
  mediaRestoredCount: number;
}

export interface PlaylistImportSummary {
  playlistId: string;
  title: string;
  totalParsed: number;
  matchedCatalog: number;
  fallbackImported: number;
}

export type PlaylistUrlPlatform = 'spotify' | 'appleMusic' | 'deezer' | 'youtube';

export interface PlaylistUrlTrack {
  sourceId: string;
  title: string;
  artist: string;
  album: string;
  durationSeconds: number;
  coverUrl: string;
  youtubeVideoId: string | null;
  deezerTrackId: string | null;
  deezerAlbumId: string | null;
  deezerArtistId: string | null;
}

export interface PlaylistUrlPreview {
  platform: PlaylistUrlPlatform | null;
  sourceUrl: string;
  title: string;
  coverUrl: string;
  trackCount: number;
  totalAvailable: number | null;
  truncated: boolean;
  truncationReason: string | null;
  tracks: PlaylistUrlTrack[];
}

export interface PartyTrack {
  id: string;
  title: string;
  artist: string;
  album: string;
  coverUrl: string;
  durationSeconds: number;
}

export interface PartyParticipant {
  id: string;
  name: string;
  isHost: boolean;
  joinedAt: number;
}

export interface PartyQueueItem {
  queueItemId: string;
  track: PartyTrack;
  addedById: string;
  addedByName: string;
}

export interface PartyUiState {
  isConnecting: boolean;
  isConnected: boolean;
  isReconnecting: boolean;
  roomCode: string;
  isHost: boolean;
  participants: PartyParticipant[];
  queue: PartyQueueItem[];
  currentQueueItemId: string | null;
  remoteIsPlaying: boolean;
  positionSeconds: number;
  positionMs: number;
  playbackUpdatedAtMs: number;
  listenAlongEnabled: boolean;
  allowGuestControls: boolean;
  error: string | null;
  ntpOffsetMs: number;
  ntpRttMs: number;
  isClockSynced: boolean;
  hostId: string;
  revision: number;
  serverSentAtMs: number;
}

export type ListeningEventKind = 'complete' | 'partial' | 'skip' | 'replay';

export interface ListeningPeriodComparison {
  totalSeconds: number;
  totalPlays: number;
  uniqueTracks: number;
  uniqueArtists: number;
  completionRatePct: number;
  skipRatePct: number;
  sessionCount: number;
}

export interface HeatmapCell {
  dayOfWeek: number; // 0=Mon..6=Sun
  slot: number; // 0=00-06, 1=06-12, 2=12-18, 3=18-24
  seconds: number;
  playCount: number;
  level: number; // 0..4
}

export interface ArtistListeningStat {
  artist: string;
  artistId: string | null;
  imageUrl: string;
  playCount: number;
  totalSeconds: number;
  sharePct: number;
  rankDelta: number | null;
  isNew: boolean;
  uniqueTracks: number;
}

export interface TrackListeningStat {
  track: Track;
  playCount: number;
  totalSeconds: number;
  sharePct: number;
  rankDelta: number | null;
  isNew: boolean;
}

export interface AlbumListeningStat {
  album: string;
  albumId: string | null;
  artist: string;
  artistId: string | null;
  coverUrl: string;
  playCount: number;
  totalSeconds: number;
  sharePct: number;
  rankDelta: number | null;
  isNew: boolean;
}

export interface MostRepeatedDayStat {
  track: Track;
  playCount: number;
  dayKey: string;
}

export interface DiscoveryStats {
  newArtistsCount: number;
  newTracksCount: number;
  replayPlays: number;
  replaySharePct: number;
  mostRepeatedInDay: MostRepeatedDayStat | null;
}

export interface DailyListeningBucket {
  dayKey: string;
  isoDate: string;
  rangeLabel: string | null;
  seconds: number;
  playCount: number;
}

export interface ListeningStats {
  totalSeconds: number;
  totalPlays: number;
  uniqueTracks: number;
  uniqueArtists: number;
  completedPlays: number;
  skippedPlays: number;
  completionRatePct: number;
  skipRatePct: number;
  sessionCount: number;
  avgSessionSeconds: number;
  currentStreakDays: number;
  longestStreakDays: number;
  activeDays: number;
  periodDays: number;
  hasAnyHistoricalPlays: boolean;
  previousPeriod: ListeningPeriodComparison | null;
  activityGranularity: 'day' | 'week' | 'month' | string;
  activityAvgSeconds: number;
  heatmap: HeatmapCell[];
  peakDayOfWeek: number | null;
  peakSlot: number | null;
  topArtists: ArtistListeningStat[];
  topTracks: TrackListeningStat[];
  topAlbums: AlbumListeningStat[];
  dailyMinutes: DailyListeningBucket[];
  discovery: DiscoveryStats;
}

export interface DailyMix {
  id: string;
  title: string;
  subtitle: string;
  accentLabel: string;
  tracks: Track[];
}

export interface DownloadedTrackEntry {
  trackId: string;
  filePath: string;
  contentType: string;
  bytes: number;
  downloadedAt: number;
  track: Track;
}

export interface DownloadProgressEvent {
  trackId: string;
  status: string;
  downloadedBytes: number;
  totalBytes: number | null;
  error: string | null;
}

export interface DesktopYouTubeAuthStatus {
  isAuthenticated: boolean;
  authExpired: boolean;
  authUser: string;
  storageBackend: string;
}

export interface DesktopUpdateInfo {
  configured: boolean;
  currentVersion: string;
  latestVersion: string | null;
  updateAvailable: boolean;
  releaseNotes: string | null;
  downloadUrl: string | null;
  publishedAt: string | null;
  error: string | null;
  assetName?: string | null;
  assetSize?: number | null;
  expectedSha256?: string | null;
  releaseUrl?: string | null;
}

export interface DesktopUpdateProgress {
  phase: 'downloading' | 'verifying' | 'launching';
  downloadedBytes: number;
  totalBytes: number | null;
  percent: number | null;
}

export type SleepTimerMode = 'off' | 'duration' | 'endOfTrack';

export interface SleepTimerState {
  mode: SleepTimerMode;
  remainingSeconds: number;
  selectedMinutes: number | null;
}

export interface PlaybackSnapshot {
  queue: Track[];
  currentIndex: number;
  currentTrack: Track | null;
  shuffleEnabled: boolean;
  repeatMode: RepeatMode;
  upcomingIndices: number[];
  activeTrackKey: string | null;
  activeStreamSource: StreamSource | 'downloaded' | null;
  isPlaying: boolean;
  loadingTrack: boolean;
  currentTime: number;
  duration: number;
  volume: number;
  eqEnabled: boolean;
  eqGains: [number, number, number, number, number];
  bassBoostDb: number;
  loudnessEnabled: boolean;
  loudnessDb: number | null;
  recommendedGainDb: number;
  playbackRate: number;
  effectivePlaybackRate: number;
  audioQuality: string;
  autoplayEnabled: boolean;
  autoplayLoading: boolean;
  sleepTimer: SleepTimerState;
  canPrev: boolean;
  canNext: boolean;
  streamError: string | null;
  lastError: string | null;
  circuitBreakerTripped: boolean;
  consecutiveFailures: number;
  libraryRevision: number;
  toast: string | null;
  toastSeq: number;
}

export interface PlaybackTick {
  positionSeconds: number;
  durationSeconds: number;
  isPlaying: boolean;
  sleepRemainingSeconds: number;
}

export interface GpuCompositingSettingStatus {
  disableGpuCompositing: boolean;
  activeThisSession: boolean;
  restartRequired: boolean;
}

export interface UiResumeState {
  activeView: AppView;
  activeLibraryTab: LibraryTab;
}
