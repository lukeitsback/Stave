<script lang="ts">
  import { onDestroy, onMount, tick } from 'svelte';
  import { fly } from 'svelte/transition';
  import { prefersReducedMotion } from './lib/motion';
  import CatalogDetailView from './components/CatalogDetailView.svelte';
  import CommandPaletteModal from './components/CommandPaletteModal.svelte';
  import EqualizerModal from './components/EqualizerModal.svelte';
  import GenreDetailView from './components/GenreDetailView.svelte';
  import HomeView from './components/HomeView.svelte';
  import LibraryView from './components/LibraryView.svelte';
  import LyricsPanel from './components/LyricsPanel.svelte';
  import NowPlayingModal from './components/NowPlayingModal.svelte';
  import PartyView from './components/PartyView.svelte';
  import PlayerBar from './components/PlayerBar.svelte';
  import PlaylistPickerModal from './components/PlaylistPickerModal.svelte';
  import PlaylistUrlImportModal from './components/PlaylistUrlImportModal.svelte';
  import QueuePanel from './components/QueuePanel.svelte';
  import SearchView from './components/SearchView.svelte';
  import SettingsModal from './components/SettingsModal.svelte';
  import ShortcutsModal from './components/ShortcutsModal.svelte';
  import Sidebar from './components/Sidebar.svelte';
  import StatsView from './components/StatsView.svelte';
  import {
    addTrackToPlaylist,
    checkDesktopUpdate,
    downloadAndInstallDesktopUpdate,
    onDesktopUpdateProgress,
    clearAllDownloads,
    clearPlaylistCover,
    clearRecentSearches,
    clearRecentlyPlayed,
    clearYouTubeAuth,
    createPlaylist,
    deletePlaylist,
    downloadTrack,
    fetchTrackLyrics,
    getArtistDetails,
    getCatalogPlaylist,
    getDailyMixes,
    getGenreOverview,
    getGpuCompositingSetting,
    getHomeFeed,
    getLibrarySnapshot,
    getListeningStats,
    getProxyDiagnostics,
    getRecentSearches,
    getUiResumeState,
    getYouTubeAuthStatus,
    importPlaylistFromPreview,
    inspectPlaylistUrl,
    listActiveDownloads,
    listDownloadedTracks,
    onDownloadProgress,
    onPartyState,
    onPlaybackFft,
    onPlaybackState,
    onPlaybackTick,
    partyAddTrack,
    partyCreateRoom,
    partyGetState,
    partyJoinRoom,
    partyLeaveRoom,
    partyMoveTrack,
    partyNext,
    partyPlayQueueItem,
    partyPrevious,
    partyRemoveTrack,
    partySetListenAlong,
    partySetPermissions,
    partyStop,
    partyTogglePlayPause,
    pickAndAddLocalFolder,
    pickAndExportBackup,
    pickAndExportPlaylistM3u,
    pickAndImportBackup,
    pickAndImportPlaylistFile,
    pickAndSetPlaylistCover,
    playbackAddToQueue,
    playbackClearUpcoming,
    playbackCycleRepeat,
    playbackCycleSpeed,
    playbackGetSnapshot,
    playbackMoveQueueItem,
    playbackNext,
    playbackPlayAt,
    playbackPlayNext,
    playbackPlayTrack,
    playbackPrevious,
    playbackRemoveQueueItem,
    playbackRetryStream,
    playbackSeedQueueIfEmpty,
    playbackSeek,
    playbackSetAudioQuality,
    playbackSetAutoplay,
    playbackSetEq,
    playbackSetLoudness,
    playbackSetPlaybackRate,
    playbackSetSleepTimer,
    playbackSetVolume,
    playbackStartRadio,
    playbackToggleMute,
    playbackTogglePlay,
    playbackToggleShuffle,
    removeDownloadedTrack,
    removeLocalFolder,
    removeRecentSearch,
    removeTrackFromPlaylist,
    renamePlaylist,
    reorderPlaylistTrack,
    reportUiReopenPhase,
    rescanLocalFolders,
    resolveAlbumTracks,
    saveDesktopSettings,
    saveRecentSearch,
    saveYouTubeAuth,
    searchCatalog,
    setGpuCompositingSetting,
    setUiResumeState,
    syncNativeLocale,
    toggleFollowArtist,
    toggleLikeTrack,
    toggleSaveAlbum,
    trigger403RecoveryTest,
  } from './lib/api';
  import { clamp, EQ_MAX_GAIN_DB, EQ_MIN_GAIN_DB } from './lib/audioMath';
  import type { PaletteItem } from './lib/commandPalette';
  import { findActiveLyricIndex } from './lib/lyricsSync';
  import {
    SLEEP_TIMER_OFF,
    formatSleepTimerRemaining,
    type SleepTimerState,
  } from './lib/sleepTimer';
  import {
    getLocale,
    getLocalePreference,
    setLocalePreference,
    setPseudoLocale,
    t,
    type LocalePreference,
  } from './lib/i18n/index.svelte';
  import { normalizeLocalePreference } from './lib/i18n/core';
  import {
    buildNativeLocaleStrings,
    decodeRustMessage,
  } from './lib/i18n/decodeRustMessage';
  import {
    getThemePreference,
    setThemePreference,
    type ThemePreference,
  } from './lib/theme';
  import type {
    Album,
    AppView,
    Artist,
    ArtistDetails,
    AudioQuality,
    BackupImportMode,
    BackupImportSummary,
    CatalogPlaylistSummary,
    CatalogSearchResult,
    DailyMix,
    DesktopSettings,
    DesktopUpdateInfo,
    DesktopUpdateProgress,
    DesktopYouTubeAuthStatus,
    DownloadedTrackEntry,
    GenreId,
    GenreOverview,
    GpuCompositingSettingStatus,
    HomeFeed,
    LibraryTab,
    ListeningStats,
    LocalFolder,
    LocalScanSummary,
    LocalTrackEntry,
    LyricsResult,
    PartyUiState,
    PlaybackSnapshot,
    Playlist,
    PlaylistImportSummary,
    ProxyDiagnosticsSnapshot,
    RepeatMode,
    RightPanel,
    StreamSource,
    Track,
  } from './lib/types';

  const E2E_ENABLED =
    import.meta.env.DEV || import.meta.env.VITE_STAVE_E2E === '1';

  interface SanitizedTrack {
    id: string;
    title: string;
    artist: string;
    album: string;
    coverUrl: string;
    durationSeconds: number;
    albumId: string | null;
    artistId: string | null;
  }

  interface SanitizedPlaylist {
    id: string;
    title: string;
    description: string;
    trackCount: number;
    tracks: SanitizedTrack[];
  }

  interface StaveE2EState {
    currentTrack: SanitizedTrack | null;
    isPlaying: boolean;
    currentTime: number;
    duration: number;
    queueLength: number;
    activeLyricIndex: number;
    lyricsCount: number;
    lyricsSynced: boolean;
    loudnessDb: number | null;
    loudnessEnabled: boolean;
    eqEnabled: boolean;
    eqGains: [number, number, number, number, number];
    analyserNonZeroSamples: number;
    band910Energy: number;
    proxyPort: number;
    lastError: string | null;
    smtcEventsCount: number;
  }

  interface StaveE2ELibraryState {
    likedCount: number;
    likedIds: string[];
    playlists: SanitizedPlaylist[];
    recentlyPlayedCount: number;
    localFolderCount: number;
    localTrackCount: number;
    settings: DesktopSettings;
  }

  interface StaveE2EHomeState {
    italianChartCount: number;
    globalChartCount: number;
    recentlyPlayedCount: number;
    localTrackCount: number;
    chartsError: string | null;
    italianChart: SanitizedTrack[];
    globalChart: SanitizedTrack[];
    recentlyPlayed: SanitizedTrack[];
  }

  interface StaveE2EApi {
    getState: () => StaveE2EState;
    search: (query: string) => Promise<void>;
    playTrackAt: (index: number) => Promise<void>;
    seek: (seconds: number) => void;
    setEq: (enabled: boolean, gains?: readonly number[]) => void;
    setLoudness: (enabled: boolean) => void;
    setTheme: (pref: ThemePreference) => void;
    setLocale: (pref: LocalePreference) => Promise<void>;
    setPseudoLocale: (enabled: boolean) => void;
    trigger403Test: () => Promise<boolean>;
    getDiagnostics: () => Promise<ProxyDiagnosticsSnapshot>;
    navigate: (view: AppView, tab?: LibraryTab) => void;
    openGenre: (genreId: GenreId) => Promise<void>;
    openCatalogPlaylist: (playlistId: string) => Promise<void>;
    openUrlImport: () => void;
    getLibraryState: () => StaveE2ELibraryState;
    toggleLikeCurrent: () => Promise<boolean>;
    createPlaylist: (title: string, description?: string) => Promise<SanitizedPlaylist>;
    addCurrentToPlaylist: (playlistId: string) => Promise<boolean>;
    reorderPlaylist: (
      playlistId: string,
      trackId: string,
      toIndex: number,
    ) => Promise<SanitizedTrack[]>;
    rescanLocalFolders: () => Promise<LocalScanSummary>;
    getHomeState: () => StaveE2EHomeState;
  }

  // Navigation state
  let activeView: AppView = $state('home');
  let activeLibraryTab: LibraryTab = $state('likes');
  let searchViewRef: { focusSearchInput: () => void } | undefined = $state();
  let statusToast: string | null = $state(null);
  let toastAnnouncement = $state('');
  let viewAnnouncement = $state('');
  let workspaceEl: HTMLElement | undefined = $state();
  let panelReturnFocusEl: HTMLElement | null = null;
  let statusToastTimer: ReturnType<typeof setTimeout> | undefined;

  // Home state
  let homeFeed: HomeFeed | null = $state(null);
  let dailyMixes: DailyMix[] = $state([]);
  let homeLoading = $state(false);
  let homeError: string | null = $state(null);

  // Listening stats state
  let statsRangeDays = $state(30);
  let listeningStats: ListeningStats | null = $state(null);
  let statsLoading = $state(false);
  let statsError: string | null = $state(null);

  // Library state
  let likedTracks: Track[] = $state([]);
  let likedTrackIds: string[] = $state([]);
  let playlists: Playlist[] = $state([]);
  let savedAlbums = $state<Album[]>([]);
  let savedAlbumIds = $state<string[]>([]);
  let followedArtists = $state<Artist[]>([]);
  let followedArtistIds = $state<string[]>([]);
  let recentlyPlayed: Track[] = $state([]);
  let localFolders: LocalFolder[] = $state([]);
  let localTracks: LocalTrackEntry[] = $state([]);
  let downloadedTracks: DownloadedTrackEntry[] = $state([]);
  let downloadingIds = $state<Set<string>>(new Set());
  let recentSearches: string[] = $state([]);
  let unlistenDownload: (() => void) | undefined;
  let unlistenUpdateProgress: (() => void) | undefined;
  let startupUpdateCheckTimer: ReturnType<typeof setTimeout> | undefined;
  const downloadedBytes = $derived(
    downloadedTracks.reduce((sum, entry) => sum + (entry.bytes || 0), 0),
  );
  const downloadedIdSet = $derived(new Set(downloadedTracks.map((d) => d.trackId)));
  const followedArtistIdSet = $derived(new Set(followedArtistIds));
  let localScanning = $state(false);
  let localScanSummary: LocalScanSummary | null = $state(null);
  let localScanError: string | null = $state(null);

  // Unified Album / Artist / Daily Mix / Genre / Editorial Playlist detail stack
  type DetailEntry =
    | { kind: 'album'; album: Album | null; loading: boolean; error: string | null }
    | { kind: 'artist'; details: ArtistDetails | null; loading: boolean; error: string | null }
    | { kind: 'mix'; mix: DailyMix; loading: boolean; error: string | null }
    | { kind: 'genre'; genreId: GenreId; overview: GenreOverview | null; loading: boolean; error: string | null }
    | { kind: 'playlist'; playlist: Playlist | null; loading: boolean; error: string | null };
  let detailStack = $state<DetailEntry[]>([]);
  let detailSeq = 0;
  const activeDetail = $derived(
    detailStack.length > 0 ? detailStack[detailStack.length - 1] : null,
  );
  const savedAlbumIdSet = $derived(new Set(savedAlbumIds));

  // Backup & Import state
  let backupBusy = $state(false);
  let backupStatus: string | null = $state(null);
  let backupError: string | null = $state(null);
  let lastBackupSummary: BackupImportSummary | null = $state(null);
  let importingPlaylist = $state(false);
  let playlistImportSummary: PlaylistImportSummary | null = $state(null);
  let playlistImportError: string | null = $state(null);

  // Playlist picker & URL import modal state
  let pickerTrack: Track | null = $state(null);
  let pickerOpen = $state(false);
  let urlImportOpen = $state(false);
  let urlImportBusy = $state(false);

  // Search & drilldown state
  let query = $state('');
  let searchResults: CatalogSearchResult = $state({
    tracks: [],
    albums: [],
    artists: [],
  });
  let searchLoading = $state(false);
  let searchError: string | null = $state(null);
  let hasSearched = $state(false);

  let drilldownAlbum: Album | null = $state(null);
  let drilldownArtist: Artist | null = $state(null);
  let drilldownTracks: Track[] = $state([]);
  let drilldownLoading = $state(false);
  let drilldownError: string | null = $state(null);

  // Playback & queue state (mirrored from authoritative Rust PlaybackController)
  let queue: Track[] = $state([]);
  let currentIndex = $state(-1);
  let shuffleEnabled = $state(false);
  let repeatMode: RepeatMode = $state('off');
  let upcomingIndices: number[] = $state([]);
  let canPrev = $state(false);
  let canNext = $state(false);
  let currentTrack: Track | null = $state(null);
  let activeTrackKey: string | null = $state(null);
  let activeStreamSource: StreamSource | null = $state(null);
  let isPlaying = $state(false);
  let loadingTrack = $state(false);
  let currentTime = $state(0);
  let duration = $state(0);
  let volume = $state(0.85);
  let streamError: string | null = $state(null);
  let lastError: string | null = $state(null);
  let lastLibraryRevision = 0;
  let lastToastSeq = 0;
  let lastLoadedTrackId: string | null = null;
  let destroyed = false;

  // Audio DSP & settings state (mirrored from Rust PlaybackController)
  let loudnessEnabled = $state(true);
  let loudnessDb: number | null = $state(null);
  let recommendedGainDb = $state(0);
  let eqEnabled = $state(false);
  let eqGains: [number, number, number, number, number] = $state([0, 0, 0, 0, 0]);
  let bassBoostDb = $state(0);
  let audioQuality = $state('auto');
  let nativeBars: number[] = $state([]);
  let playbackRate = $state(1.0);
  let discordRpcEnabled = $state(false);
  let autoplayEnabled = $state(true);
  let closeToTray = $state(true);
  let sleepTimer = $state<SleepTimerState>({ ...SLEEP_TIMER_OFF });
  let autoplayLoading = $state(false);
  let settingsHydrated = false;
  let settingsSaveTimer: ReturnType<typeof setTimeout> | undefined;
  let settingsDirty = false;

  // Right rail state
  let rightPanel = $state<RightPanel>('none');
  const lyricsOpen = $derived(rightPanel === 'lyrics');
  const queueOpen = $derived(rightPanel === 'queue');
  let lyrics: LyricsResult | null = $state(null);
  let lyricsLoading = $state(false);
  let lyricsError: string | null = $state(null);
  let lyricsLoadedTrackId: string | null = null;

  const DEFAULT_PARTY_STATE: PartyUiState = {
    isConnecting: false,
    isConnected: false,
    isReconnecting: false,
    roomCode: '',
    isHost: false,
    participants: [],
    queue: [],
    currentQueueItemId: null,
    remoteIsPlaying: false,
    positionSeconds: 0,
    positionMs: 0,
    playbackUpdatedAtMs: 0,
    listenAlongEnabled: false,
    allowGuestControls: false,
    error: null,
    ntpOffsetMs: 0,
    ntpRttMs: 0,
    isClockSynced: false,
    hostId: '',
    revision: 0,
    serverSentAtMs: 0,
  };
  let partyState = $state<PartyUiState>({ ...DEFAULT_PARTY_STATE });
  let unlistenParty: (() => void) | undefined;
  let unlistenPlaybackState: (() => void) | undefined;
  let unlistenPlaybackTick: (() => void) | undefined;
  let unlistenPlaybackFft: (() => void) | undefined;

  // Modals & diagnostics state
  let eqOpen = $state(false);
  let settingsOpen = $state(false);
  let settingsInitialSection = $state<'updates' | null>(null);
  let nowPlayingOpen = $state(false);
  let paletteOpen = $state(false);
  let shortcutsOpen = $state(false);
  let theme: ThemePreference = $state('system');
  let language: LocalePreference = $state(getLocalePreference());
  let diagnostics: ProxyDiagnosticsSnapshot | null = $state(null);
  let diagnosticsLoading = $state(false);
  let diagnosticsError: string | null = $state(null);
  let youtubeAuthStatus: DesktopYouTubeAuthStatus | null = $state(null);
  let gpuCompositingStatus: GpuCompositingSettingStatus | null = $state(null);
  let updateInfo = $state<DesktopUpdateInfo | null>(null);
  let updateChecking = $state(false);
  let updateInstalling = $state(false);
  let updateProgress = $state<DesktopUpdateProgress | null>(null);
  let updateCheckError = $state<string | null>(null);
  let updateInstallError = $state<string | null>(null);
  let updateInstallStatus = $state<string | null>(null);
  let updateBannerDismissed = $state(false);

  const canInstallUpdateInApp = $derived(
    Boolean(
      updateInfo?.updateAvailable &&
        updateInfo.downloadUrl &&
        updateInfo.expectedSha256,
    ),
  );

  const updateReleaseLinkUrl = $derived.by(() => {
    const raw =
      updateInfo?.releaseUrl?.trim() || updateInfo?.downloadUrl?.trim() || '';
    return /^https?:\/\//i.test(raw) ? raw : null;
  });

  const updatePhaseAnnouncement = $derived.by(() => {
    if (!updateInstalling) return '';
    if (updateProgress?.phase === 'verifying') {
      return t('settings.updates.verifying');
    }
    if (updateProgress?.phase === 'launching') {
      return t('settings.updates.launching');
    }
    return t('settings.updates.downloading');
  });

  const showUpdateBanner = $derived.by(() => {
    if (updateInstallError !== null) return true;
    if (updateInstallStatus !== null && !updateBannerDismissed) return true;
    const info = updateInfo;
    return Boolean(
      info?.updateAvailable &&
        (canInstallUpdateInApp || updateReleaseLinkUrl !== null) &&
        !updateBannerDismissed,
    );
  });

  function updateProgressLabel(progress: DesktopUpdateProgress | null): string {
    if (progress?.phase === 'verifying') return t('settings.updates.verifying');
    if (progress?.phase === 'launching') return t('settings.updates.launching');
    if (progress?.percent != null) {
      return t('settings.updates.downloadingPct', { pct: progress.percent });
    }
    return t('settings.updates.downloading');
  }

  function handleInstallUpdate(): void {
    if (updateInstalling || !canInstallUpdateInApp) return;
    updateInstalling = true;
    updateInstallError = null;
    updateInstallStatus = null;
    updateBannerDismissed = false;
    updateProgress = {
      phase: 'downloading',
      downloadedBytes: 0,
      totalBytes: updateInfo?.assetSize ?? null,
      percent: null,
    };
    void downloadAndInstallDesktopUpdate()
      .then((result) => {
        updateInstalling = false;
        updateProgress = null;
        updateInstallStatus =
          result && result.trim().length > 0
            ? decodeRustMessage(result)
            : t('settings.updates.installerLaunched');
      })
      .catch((err) => {
        updateInstallError = formatErrorMessage(
          err,
          t('settings.updates.installError'),
        );
        updateInstalling = false;
        updateProgress = null;
        updateBannerDismissed = false;
      });
  }
  let recoveryStatus: string | null = $state(null);
  let recoveryTesting = $state(false);
  let proxyPort = $state(0);
  let smtcEventsCount = $state(0);

  // Request sequence guards
  let searchSeq = 0;
  let drilldownSeq = 0;
  let lyricsSeq = 0;
  let homeSeq = 0;
  let librarySeq = 0;

  const sleepTimerLabel = $derived(
    formatSleepTimerRemaining(sleepTimer, t('sleepTimer.endOfTrack')),
  );
  const paletteTracks = $derived.by(() => {
    const out: Track[] = [];
    if (currentTrack) out.push(currentTrack);
    for (const t of likedTracks) out.push(t);
    for (const t of recentlyPlayed) out.push(t);
    for (const lt of localTracks) out.push(lt.track);
    return out;
  });
  const paletteCommands = $derived<PaletteItem[]>([
    { id: 'cmd:home', kind: 'command', title: t('cmd.home.title'), subtitle: t('cmd.home.sub'), actionId: 'nav:home' },
    { id: 'cmd:search', kind: 'command', title: t('cmd.search.title'), subtitle: t('cmd.search.sub'), actionId: 'nav:search' },
    { id: 'cmd:likes', kind: 'command', title: t('cmd.likes.title'), subtitle: t('cmd.librarySub'), actionId: 'nav:likes' },
    { id: 'cmd:playlists', kind: 'command', title: t('cmd.playlists.title'), subtitle: t('cmd.librarySub'), actionId: 'nav:playlists' },
    { id: 'cmd:local', kind: 'command', title: t('cmd.local.title'), subtitle: t('cmd.librarySub'), actionId: 'nav:local' },
    { id: 'cmd:party', kind: 'command', title: t('cmd.party.title'), subtitle: t('cmd.party.sub'), actionId: 'nav:party' },
    { id: 'cmd:stats', kind: 'command', title: t('cmd.stats.title'), subtitle: t('cmd.stats.sub'), actionId: 'nav:stats' },
    { id: 'cmd:nowplaying', kind: 'command', title: t('cmd.nowPlaying.title'), subtitle: t('cmd.nowPlaying.sub'), actionId: 'ui:nowplaying' },
    { id: 'cmd:lyrics', kind: 'command', title: t('cmd.lyrics.title'), subtitle: t('cmd.lyrics.sub'), actionId: 'ui:lyrics' },
    { id: 'cmd:queue', kind: 'command', title: t('cmd.queue.title'), subtitle: t('cmd.queue.sub'), actionId: 'ui:queue' },
    { id: 'cmd:eq', kind: 'command', title: t('cmd.eq.title'), subtitle: t('cmd.eq.sub'), actionId: 'ui:eq' },
    { id: 'cmd:shortcuts', kind: 'command', title: t('cmd.shortcuts.title'), subtitle: t('cmd.shortcuts.sub'), actionId: 'ui:shortcuts' },
    { id: 'cmd:settings', kind: 'command', title: t('cmd.settings.title'), subtitle: t('cmd.settings.sub'), actionId: 'ui:settings' },
    { id: 'cmd:playpause', kind: 'command', title: isPlaying ? t('cmd.playPause.pause') : t('cmd.playPause.play'), subtitle: t('cmd.playPause.sub'), actionId: 'play:toggle' },
    { id: 'cmd:next', kind: 'command', title: t('cmd.next.title'), subtitle: t('cmd.playbackSub'), actionId: 'play:next' },
    { id: 'cmd:prev', kind: 'command', title: t('cmd.prev.title'), subtitle: t('cmd.playbackSub'), actionId: 'play:prev' },
    { id: 'cmd:sleep15', kind: 'command', title: t('cmd.sleep15.title'), subtitle: t('cmd.sleepSub'), actionId: 'sleep:15' },
    { id: 'cmd:sleep30', kind: 'command', title: t('cmd.sleep30.title'), subtitle: t('cmd.sleepSub'), actionId: 'sleep:30' },
    { id: 'cmd:sleepEnd', kind: 'command', title: t('cmd.sleepEnd.title'), subtitle: t('cmd.sleepSub'), actionId: 'sleep:end' },
    ...(sleepTimer.mode !== 'off'
      ? [{ id: 'cmd:sleepOff', kind: 'command' as const, title: t('cmd.sleepOff.title'), subtitle: t('cmd.sleepOff.sub', { label: sleepTimerLabel }), actionId: 'sleep:off' }]
      : []),
    { id: 'cmd:speed', kind: 'command', title: t('cmd.speed.title', { rate: playbackRate }), subtitle: t('cmd.speed.sub'), actionId: 'play:speed' },
  ]);

  const likedIdSet = $derived(new Set(likedTrackIds));
  const isCurrentLiked = $derived.by(() => {
    const track = currentTrack;
    return track ? likedIdSet.has(track.id) : false;
  });
  const activeLyricIndex = $derived.by(() => {
    const current = lyrics;
    if (!current) return -1;
    return findActiveLyricIndex(
      current.lines,
      Math.round(currentTime * 1000),
      current.synced,
    );
  });

  function sanitizeTrack(track: Track | null): SanitizedTrack | null {
    if (!track) return null;
    return {
      id: track.id,
      title: track.title,
      artist: track.artist,
      album: track.album,
      coverUrl: track.coverUrl,
      durationSeconds: track.durationSeconds,
      albumId: track.albumId,
      artistId: track.artistId,
    };
  }

  function sanitizePlaylist(playlist: Playlist): SanitizedPlaylist {
    return {
      id: playlist.id,
      title: playlist.title,
      description: playlist.description,
      trackCount: playlist.trackCount,
      tracks: playlist.tracks
        .map((t) => sanitizeTrack(t))
        .filter((t): t is SanitizedTrack => t !== null),
    };
  }

  function showStatusToast(message: string): void {
    statusToast = message;
    toastAnnouncement = '';
    requestAnimationFrame(() => {
      toastAnnouncement = decodeRustMessage(message);
    });
    if (statusToastTimer) {
      clearTimeout(statusToastTimer);
    }
    statusToastTimer = setTimeout(() => {
      statusToastTimer = undefined;
      statusToast = null;
    }, 2500);
  }

  function showActionError(message: string): void {
    lastError = message;
  }

  function applyPlaybackSnapshot(snap: PlaybackSnapshot): void {
    const nextTrackId = snap.currentTrack?.id ?? null;
    if (nextTrackId !== lastLoadedTrackId) {
      lastLoadedTrackId = nextTrackId;
      lyricsSeq += 1;
      lyrics = null;
      lyricsError = null;
      lyricsLoading = false;
      lyricsLoadedTrackId = null;
    }

    queue = snap.queue;
    currentIndex = snap.currentIndex;
    currentTrack = snap.currentTrack;
    shuffleEnabled = snap.shuffleEnabled;
    repeatMode = snap.repeatMode;
    upcomingIndices = snap.upcomingIndices;
    canPrev = snap.canPrev;
    canNext = snap.canNext;
    activeTrackKey = snap.activeTrackKey;
    activeStreamSource =
      snap.activeStreamSource === 'downloaded' ? 'local' : snap.activeStreamSource;
    isPlaying = snap.isPlaying;
    loadingTrack = snap.loadingTrack;
    if (Math.abs(currentTime - snap.currentTime) > 0.35 || !snap.isPlaying) {
      currentTime = snap.currentTime;
    }
    if (snap.duration > 0) {
      duration = snap.duration;
    } else if (!snap.currentTrack) {
      duration = 0;
    }
    volume = snap.volume;
    eqEnabled = snap.eqEnabled;
    eqGains = [...snap.eqGains] as [number, number, number, number, number];
    bassBoostDb = snap.bassBoostDb;
    loudnessEnabled = snap.loudnessEnabled;
    loudnessDb = snap.loudnessDb;
    recommendedGainDb = snap.recommendedGainDb;
    playbackRate = snap.playbackRate;
    audioQuality = snap.audioQuality;
    autoplayEnabled = snap.autoplayEnabled;
    autoplayLoading = snap.autoplayLoading;
    sleepTimer = snap.sleepTimer;
    streamError = snap.streamError;
    if (snap.lastError !== null) {
      lastError = snap.lastError;
    }

    if (snap.toastSeq > lastToastSeq) {
      lastToastSeq = snap.toastSeq;
      if (snap.toast) {
        showStatusToast(snap.toast);
      }
    }
    if (snap.libraryRevision > lastLibraryRevision) {
      lastLibraryRevision = snap.libraryRevision;
      void refreshLibrary().catch(() => {});
    }
  }

  function currentDesktopSettings(): DesktopSettings {
    return {
      theme,
      language,
      loudnessEnabled,
      eqEnabled,
      eqGains: [...eqGains] as [number, number, number, number, number],
      bassBoostDb,
      volume,
      audioQuality,
      playbackRate,
      shuffleEnabled,
      repeatMode,
      autoplayEnabled,
      closeToTray,
      discordRpcEnabled,
    };
  }

  function persistSettingsNow(): void {
    if (!settingsHydrated) return;
    settingsDirty = false;
    void saveDesktopSettings(currentDesktopSettings()).catch((err) => {
      lastError = formatErrorMessage(err, t('settings.saveError'));
    });
  }

  function scheduleSaveSettings(immediate = false): void {
    settingsDirty = true;
    if (!settingsHydrated) return;
    if (settingsSaveTimer) {
      clearTimeout(settingsSaveTimer);
      settingsSaveTimer = undefined;
    }
    if (immediate) {
      persistSettingsNow();
    } else {
      settingsSaveTimer = setTimeout(() => {
        settingsSaveTimer = undefined;
        persistSettingsNow();
      }, 250);
    }
  }

  function syncNativeLocaleNow(): void {
    void syncNativeLocale(getLocale(), buildNativeLocaleStrings()).catch(() => {});
  }

  function applySettingsToState(settings: DesktopSettings): void {
    const nextTheme: ThemePreference =
      settings.theme === 'light' || settings.theme === 'dark'
        ? settings.theme
        : 'system';
    theme = nextTheme;
    setThemePreference(nextTheme);
    const nextLang = normalizeLocalePreference(settings.language);
    language = nextLang;
    void setLocalePreference(nextLang).then(() => syncNativeLocaleNow());
    discordRpcEnabled = Boolean(settings.discordRpcEnabled);
    closeToTray = settings.closeToTray ?? true;
  }

  function formatErrorMessage(err: unknown, fallback: string): string {
    if (err instanceof Error && err.message) {
      const cleaned = err.message.replace(/https?:\/\/\S+/g, '[url]');
      return decodeRustMessage(cleaned);
    }
    if (typeof err === 'string' && err.trim().length > 0) {
      const cleaned = err.replace(/https?:\/\/\S+/g, '[url]');
      return decodeRustMessage(cleaned);
    }
    return fallback;
  }

  function handleNavigate(view: AppView, tab?: LibraryTab): void {
    detailSeq += 1;
    detailStack = [];
    activeView = view;
    if (tab) {
      activeLibraryTab = tab;
    }
    const labelMap: Record<AppView, string> = {
      home: t('sidebar.home'),
      search: t('sidebar.search'),
      library: t('sidebar.library'),
      party: t('sidebar.party'),
      stats: t('sidebar.stats'),
    };
    viewAnnouncement = '';
    requestAnimationFrame(() => {
      viewAnnouncement = t('app.viewChanged', { view: labelMap[view] });
    });
    void setUiResumeState(activeView, activeLibraryTab).catch(() => {});
    if (view === 'stats') {
      void refreshStats();
    }
  }

  async function refreshStats(rangeOverride?: number): Promise<void> {
    if (rangeOverride !== undefined) {
      statsRangeDays = rangeOverride;
    }
    statsLoading = true;
    statsError = null;
    try {
      listeningStats = await getListeningStats(statsRangeDays);
    } catch (err) {
      statsError = formatErrorMessage(err, t('error.loadStats'));
    } finally {
      statsLoading = false;
    }
  }

  function handleDetailBack(): void {
    detailSeq += 1;
    detailStack = detailStack.slice(0, -1);
  }

  function openDailyMixDetail(mix: DailyMix): void {
    detailSeq += 1;
    detailStack = [...detailStack, { kind: 'mix', mix, loading: false, error: null }];
  }

  async function openGenreDetail(
    genreId: GenreId,
    forceRefresh = false,
  ): Promise<void> {
    const seq = ++detailSeq;
    const top = detailStack.length > 0 ? detailStack[detailStack.length - 1] : null;
    const reuseTop = top?.kind === 'genre' && top.genreId === genreId;
    const stackIdx = reuseTop ? detailStack.length - 1 : detailStack.length;

    if (reuseTop && top.kind === 'genre') {
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? { kind: 'genre', genreId, overview: top.overview, loading: true, error: null }
          : entry,
      );
    } else {
      detailStack = [
        ...detailStack,
        { kind: 'genre', genreId, overview: null, loading: true, error: null },
      ];
    }

    try {
      const overview = await getGenreOverview(genreId, forceRefresh);
      if (seq !== detailSeq || stackIdx >= detailStack.length) return;
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? { kind: 'genre', genreId, overview, loading: false, error: null }
          : entry,
      );
    } catch (err) {
      if (seq !== detailSeq || stackIdx >= detailStack.length) return;
      const msg = formatErrorMessage(err, t('error.loadGenre'));
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? {
              kind: 'genre',
              genreId,
              overview: entry.kind === 'genre' ? entry.overview : null,
              loading: false,
              error: msg,
            }
          : entry,
      );
    }
  }

  async function openCatalogPlaylistDetail(
    summary: CatalogPlaylistSummary,
  ): Promise<void> {
    const cleanId = summary.id.trim();
    if (!cleanId) return;

    const initialPlaylist: Playlist = {
      id: cleanId,
      title: summary.title,
      description: summary.description,
      coverUrl: summary.coverUrl,
      trackCount: summary.trackCount,
      tracks: [],
      customCoverUrl: null,
      isPublic: true,
      featuredArtists: '',
      updatedAt: 0,
    };

    const seq = ++detailSeq;
    const stackIdx = detailStack.length;
    detailStack = [
      ...detailStack,
      { kind: 'playlist', playlist: initialPlaylist, loading: true, error: null },
    ];

    try {
      const resolved = await getCatalogPlaylist(cleanId);
      if (seq !== detailSeq || stackIdx >= detailStack.length) return;
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? { kind: 'playlist', playlist: resolved, loading: false, error: null }
          : entry,
      );
    } catch (err) {
      if (seq !== detailSeq || stackIdx >= detailStack.length) return;
      const msg = formatErrorMessage(err, t('error.loadCatalogPlaylist'));
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? { kind: 'playlist', playlist: initialPlaylist, loading: false, error: msg }
          : entry,
      );
      showStatusToast(t('toast.playlistNotFound'));
    }
  }

  async function playCatalogPlaylist(
    summary: CatalogPlaylistSummary,
  ): Promise<void> {
    const cleanId = summary.id.trim();
    if (!cleanId) return;
    try {
      const resolved = await getCatalogPlaylist(cleanId);
      if (resolved.tracks.length > 0) {
        await handlePlayTrack(resolved.tracks[0], resolved.tracks);
      } else {
        showStatusToast(t('toast.playlistNotFound'));
      }
    } catch (err) {
      showActionError(formatErrorMessage(err, t('error.loadCatalogPlaylist')));
    }
  }

  async function openAlbumDetail(
    albumId: string | null,
    albumTitle: string,
    artistName: string,
    fallbackAlbum?: Album,
  ): Promise<void> {
    const cleanId = albumId?.trim() || null;
    const cleanTitle = albumTitle.trim();
    const cleanArtist = artistName.trim();
    if (!cleanId && !cleanTitle) return;

    const initialAlbum: Album | null = fallbackAlbum
      ? fallbackAlbum
      : {
          id: cleanId ?? '',
          title: cleanTitle || 'Album',
          artist: cleanArtist,
          coverUrl: '',
          releaseYear: '',
          recordType: 'album',
          tracks: [],
        };

    const seq = ++detailSeq;
    const stackIdx = detailStack.length;
    detailStack = [
      ...detailStack,
      { kind: 'album', album: initialAlbum, loading: true, error: null },
    ];

    try {
      const resolved = await resolveAlbumTracks(cleanId, cleanTitle, cleanArtist);
      if (seq !== detailSeq || stackIdx >= detailStack.length) return;
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? { kind: 'album', album: resolved, loading: false, error: null }
          : entry,
      );
      if (savedAlbumIdSet.has(resolved.id)) {
        void refreshLibrary().catch(() => {});
      }
    } catch (err) {
      if (seq !== detailSeq || stackIdx >= detailStack.length) return;
      const msg = formatErrorMessage(err, t('error.loadAlbum'));
      const keepFallback = fallbackAlbum && fallbackAlbum.tracks.length > 0;
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? {
              kind: 'album',
              album: initialAlbum,
              loading: false,
              error: keepFallback ? null : msg,
            }
          : entry,
      );
      if (!keepFallback) {
        showStatusToast(t('toast.albumNotFound'));
      }
    }
  }

  async function openArtistDetail(
    artistId: string | null,
    artistName: string,
  ): Promise<void> {
    const cleanId = artistId?.trim() || null;
    const cleanName = artistName.trim();
    if (!cleanId && !cleanName) return;

    const initialDetails: ArtistDetails = {
      artist: {
        id: cleanId ?? '',
        name: cleanName || 'Artista',
        imageUrl: '',
        monthlyListeners: '',
        fanCount: 0,
      },
      topTracks: [],
      albums: [],
    };

    const seq = ++detailSeq;
    const stackIdx = detailStack.length;
    detailStack = [
      ...detailStack,
      { kind: 'artist', details: initialDetails, loading: true, error: null },
    ];

    try {
      const resolved = await getArtistDetails(cleanId, cleanName);
      if (seq !== detailSeq || stackIdx >= detailStack.length) return;
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? { kind: 'artist', details: resolved, loading: false, error: null }
          : entry,
      );
    } catch (err) {
      if (seq !== detailSeq || stackIdx >= detailStack.length) return;
      const msg = formatErrorMessage(err, t('error.loadArtist'));
      detailStack = detailStack.map((entry, idx) =>
        idx === stackIdx
          ? { kind: 'artist', details: initialDetails, loading: false, error: msg }
          : entry,
      );
      showStatusToast(t('toast.artistNotFound'));
    }
  }

  async function handleToggleSaveAlbum(album: Album): Promise<void> {
    if (!album.id.trim()) return;
    try {
      const saved = await toggleSaveAlbum(album);
      await refreshLibrary();
      showStatusToast(saved ? t('toast.albumSaved') : t('toast.albumRemoved'));
    } catch (err) {
      lastError = formatErrorMessage(err, t('error.saveAlbum'));
    }
  }

  async function handleToggleFollowArtist(artist: Artist): Promise<void> {
    if (!artist.id.trim() || !artist.name.trim()) return;
    try {
      const followed = await toggleFollowArtist(artist);
      await refreshLibrary();
      showStatusToast(
        followed
          ? t('toast.artistFollowed', { name: artist.name })
          : t('toast.artistUnfollowed', { name: artist.name }),
      );
    } catch (err) {
      lastError = formatErrorMessage(err, t('error.updateArtists'));
    }
  }

  async function handleDownloadTrack(track: Track): Promise<boolean> {
    const tid = track.id.trim();
    if (!tid || tid.startsWith('local_') || downloadingIds.has(tid)) return false;
    downloadingIds = new Set([...downloadingIds, tid]);
    showStatusToast(t('toast.downloadingTrack', { title: track.title }));
    try {
      await downloadTrack(track);
      downloadedTracks = await listDownloadedTracks();
      return true;
    } catch (err) {
      showActionError(formatErrorMessage(err, t('error.downloadOffline')));
      return false;
    } finally {
      const next = new Set(downloadingIds);
      next.delete(tid);
      downloadingIds = next;
    }
  }

  async function downloadBatchTracks(label: string, tracks: Track[]): Promise<void> {
    const eligible = tracks.filter((t) => {
      const tid = t.id.trim();
      return tid.length > 0 && !tid.startsWith('local_') && !downloadedIdSet.has(tid);
    });
    if (eligible.length === 0) {
      showStatusToast(t('toast.allTracksOffline', { label }));
      return;
    }
    showStatusToast(
      t('toast.batchDownloadStarted', {
        label,
        tracks: t('common.tracks', { count: eligible.length }),
      }),
    );
    let okCount = 0;
    let failCount = 0;
    for (const t of eligible) {
      const ok = await handleDownloadTrack(t);
      if (ok) okCount += 1;
      else failCount += 1;
    }
    downloadedTracks = await listDownloadedTracks().catch(() => downloadedTracks);
    if (failCount === 0) {
      showStatusToast(
        t('toast.batchDownloadDone', {
          label,
          tracks: t('common.tracks', { count: okCount }),
        }),
      );
    } else {
      showStatusToast(
        t('toast.batchDownloadPartial', { label, ok: okCount, fail: failCount }),
      );
    }
  }

  const partyAddTrackHandler = $derived(
    partyState.isConnected || partyState.isReconnecting
      ? (track: Track) => {
          void partyAddTrack(track)
            .then(() => showStatusToast(t('toast.trackAddedToPartyNamed', { title: track.title })))
            .catch((err) =>
              showActionError(formatErrorMessage(err, t('error.addTrackToParty'))),
            );
        }
      : undefined,
  );

  async function handleRemoveDownloadTrack(trackId: string): Promise<void> {
    try {
      await removeDownloadedTrack(trackId);
      downloadedTracks = await listDownloadedTracks();
      showStatusToast(t('toast.downloadRemoved'));
    } catch (err) {
      showActionError(formatErrorMessage(err, t('error.removeDownload')));
    }
  }

  async function handleStartRadio(seedTrack: Track): Promise<void> {
    await playbackStartRadio(seedTrack);
  }

  async function refreshLibrary(applySettings = false): Promise<void> {
    const seq = ++librarySeq;
    const snap = await getLibrarySnapshot();
    if (destroyed) return;
    if (applySettings && !settingsHydrated) {
      if (!settingsDirty) {
        applySettingsToState(snap.settings);
      }
      settingsHydrated = true;
      if (settingsDirty) {
        scheduleSaveSettings(false);
      }
    }
    if (seq !== librarySeq) return;
    likedTracks = snap.likedTracks;
    likedTrackIds = snap.likedTrackIds;
    playlists = snap.playlists;
    savedAlbums = snap.savedAlbums;
    savedAlbumIds = snap.savedAlbumIds;
    followedArtists = snap.followedArtists ?? [];
    followedArtistIds = snap.followedArtistIds ?? [];
    recentlyPlayed = snap.recentlyPlayed;
    localFolders = snap.localFolders;
    localTracks = snap.localTracks;

    if (homeFeed) {
      homeFeed = {
        ...homeFeed,
        recentlyPlayed: snap.recentlyPlayed.slice(0, 20),
        localTrackCount: snap.localTracks.length,
      };
    }
  }

  async function refreshHome(): Promise<void> {
    const seq = ++homeSeq;
    homeLoading = true;
    homeError = null;
    try {
      const feed = await getHomeFeed();
      if (seq !== homeSeq || destroyed) return;
      homeFeed = feed;
      void getDailyMixes()
        .then((mixes) => {
          if (seq === homeSeq && !destroyed) dailyMixes = mixes;
        })
        .catch(() => {});
    } catch (err) {
      if (seq !== homeSeq || destroyed) return;
      const message = formatErrorMessage(err, t('error.loadHome'));
      homeError = message;
      lastError = message;
    } finally {
      if (seq === homeSeq) {
        homeLoading = false;
      }
    }
  }

  async function handleToggleLike(track: Track): Promise<boolean> {
    try {
      const liked = await toggleLikeTrack(track);
      await refreshLibrary();
      return liked;
    } catch (err) {
      lastError = formatErrorMessage(err, t('error.updateLikes'));
      return likedIdSet.has(track.id);
    }
  }

  function handleOpenAddToPlaylist(track: Track): void {
    pickerTrack = track;
    pickerOpen = true;
  }

  async function handleCreatePlaylist(
    title: string,
    description: string,
  ): Promise<Playlist> {
    const created = await createPlaylist(title, description);
    await refreshLibrary();
    return created;
  }

  async function handleRenamePlaylist(
    playlistId: string,
    title: string,
    description: string | null,
  ): Promise<void> {
    await renamePlaylist(playlistId, title, description);
    await refreshLibrary();
  }

  async function handleDeletePlaylist(playlistId: string): Promise<void> {
    await deletePlaylist(playlistId);
    await refreshLibrary();
  }

  async function handleAddTrackToPlaylist(
    playlistId: string,
    track: Track,
  ): Promise<void> {
    await addTrackToPlaylist(playlistId, track);
    await refreshLibrary();
  }

  async function handleCreateAndAddTrack(
    title: string,
    description: string,
    track: Track,
  ): Promise<void> {
    const created = await createPlaylist(title, description);
    await addTrackToPlaylist(created.id, track);
    await refreshLibrary();
  }

  async function handleRemoveTrackFromPlaylist(
    playlistId: string,
    trackId: string,
  ): Promise<void> {
    await removeTrackFromPlaylist(playlistId, trackId);
    await refreshLibrary();
  }

  async function handleReorderPlaylistTrack(
    playlistId: string,
    trackId: string,
    toIndex: number,
  ): Promise<Track[]> {
    const reordered = await reorderPlaylistTrack(playlistId, trackId, toIndex);
    playlists = playlists.map((p) =>
      p.id === playlistId ? { ...p, tracks: reordered, trackCount: reordered.length } : p,
    );
    await refreshLibrary();
    return reordered;
  }

  async function handleClearRecentlyPlayed(): Promise<void> {
    try {
      await clearRecentlyPlayed();
      await refreshLibrary();
    } catch (err) {
      lastError = formatErrorMessage(err, t('error.clearHistory'));
    }
  }

  async function handleAddLocalFolder(): Promise<void> {
    localScanning = true;
    localScanError = null;
    try {
      const summary = await pickAndAddLocalFolder();
      if (summary) {
        localScanSummary = summary;
        await refreshLibrary();
      }
    } catch (err) {
      const message = formatErrorMessage(err, t('error.addLocalFolder'));
      localScanError = message;
      lastError = message;
    } finally {
      localScanning = false;
    }
  }

  async function handleRescanLocalFolders(): Promise<LocalScanSummary> {
    localScanning = true;
    localScanError = null;
    try {
      const summary = await rescanLocalFolders();
      localScanSummary = summary;
      await refreshLibrary();
      return summary;
    } catch (err) {
      const message = formatErrorMessage(err, t('error.scanLocalFolders'));
      localScanError = message;
      lastError = message;
      throw err;
    } finally {
      localScanning = false;
    }
  }

  async function handleRemoveLocalFolder(folderId: number): Promise<void> {
    localScanning = true;
    localScanError = null;
    try {
      await removeLocalFolder(folderId);
      await refreshLibrary();
    } catch (err) {
      const message = formatErrorMessage(err, t('error.removeLocalFolder'));
      localScanError = message;
      lastError = message;
    } finally {
      localScanning = false;
    }
  }

  async function handleExportBackup(): Promise<void> {
    backupBusy = true;
    backupError = null;
    backupStatus = null;
    try {
      const fileName = await pickAndExportBackup();
      if (fileName) {
        backupStatus = t('toast.backupExported', { fileName });
      }
    } catch (err) {
      const message = formatErrorMessage(err, t('error.exportBackup'));
      backupError = message;
      lastError = message;
    } finally {
      backupBusy = false;
    }
  }

  async function handleImportBackup(mode: BackupImportMode): Promise<void> {
    backupBusy = true;
    backupError = null;
    backupStatus = null;
    lastBackupSummary = null;
    try {
      const summary = await pickAndImportBackup(mode);
      if (summary) {
        lastBackupSummary = summary;
        backupStatus =
          mode === 'replaceAll'
            ? t('toast.backupRestoredReplace')
            : t('toast.backupRestoredMerge');
        await Promise.all([refreshLibrary(), refreshHome()]);
      }
    } catch (err) {
      const message = formatErrorMessage(err, t('error.importBackup'));
      backupError = message;
      lastError = message;
    } finally {
      backupBusy = false;
    }
  }

  async function handleImportPlaylistFile(): Promise<void> {
    importingPlaylist = true;
    playlistImportError = null;
    playlistImportSummary = null;
    try {
      const summary = await pickAndImportPlaylistFile(null);
      if (summary) {
        playlistImportSummary = summary;
        await refreshLibrary();
      }
    } catch (err) {
      const message = formatErrorMessage(err, t('error.importPlaylist'));
      playlistImportError = message;
      lastError = message;
    } finally {
      importingPlaylist = false;
    }
  }

  async function runSearch(rawQuery: string): Promise<void> {
    const trimmed = rawQuery.trim();
    const seq = ++searchSeq;
    drilldownSeq += 1;
    drilldownAlbum = null;
    drilldownArtist = null;
    drilldownTracks = [];
    drilldownError = null;
    drilldownLoading = false;

    if (trimmed.length === 0) {
      searchResults = { tracks: [], albums: [], artists: [] };
      searchError = null;
      searchLoading = false;
      hasSearched = false;
      return;
    }

    searchLoading = true;
    searchError = null;
    hasSearched = true;

    try {
      const res = await searchCatalog(trimmed);
      if (seq !== searchSeq) return;
      searchResults = res;
      if (trimmed.length >= 2) {
        void saveRecentSearch(trimmed)
          .then((list) => {
            if (!destroyed) recentSearches = list;
          })
          .catch(() => {});
      }
      if (currentTrack === null && res.tracks.length > 0) {
        void playbackSeedQueueIfEmpty(res.tracks);
      }
    } catch (err) {
      if (seq !== searchSeq) return;
      const message = formatErrorMessage(err, t('error.search'));
      searchError = message;
      lastError = message;
    } finally {
      if (seq === searchSeq) {
        searchLoading = false;
      }
    }
  }

  function handleBackFromDrilldown(): void {
    drilldownSeq += 1;
    drilldownAlbum = null;
    drilldownArtist = null;
    drilldownTracks = [];
    drilldownError = null;
    drilldownLoading = false;
  }

  async function loadLyricsForTrack(track: Track): Promise<void> {
    const seq = ++lyricsSeq;
    lyrics = null;
    lyricsError = null;
    lyricsLoading = true;

    try {
      const res = await fetchTrackLyrics(
        track.title,
        track.artist,
        track.album,
        track.durationSeconds,
      );
      if (seq !== lyricsSeq) return;
      lyrics = res;
    } catch (err) {
      if (seq !== lyricsSeq) return;
      lyricsError = formatErrorMessage(err, t('error.lyricsUnavailable'));
    } finally {
      if (seq === lyricsSeq) {
        lyricsLoading = false;
      }
    }
  }

  $effect(() => {
    const track = currentTrack;
    const panelVisible = lyricsOpen || nowPlayingOpen;
    if (panelVisible && track && lyricsLoadedTrackId !== track.id) {
      lyricsLoadedTrackId = track.id;
      void loadLyricsForTrack(track);
    }
  });

  async function handlePlayTrack(track: Track, sourceQueue: Track[]): Promise<void> {
    await playbackPlayTrack(track, sourceQueue);
  }

  async function playTrackAt(index: number): Promise<void> {
    await playbackPlayAt(index);
  }

  function handleToggleShuffle(): void {
    void playbackToggleShuffle();
  }

  function handleCycleRepeat(): void {
    void playbackCycleRepeat();
  }

  function openRightPanel(panel: 'queue' | 'lyrics'): void {
    if (rightPanel === 'none') {
      panelReturnFocusEl =
        document.activeElement instanceof HTMLElement ? document.activeElement : null;
    }
    rightPanel = panel;
  }

  function closeRightPanel(restoreFocus = true): void {
    if (rightPanel === 'none') return;
    const prevKind = rightPanel;
    const hadFocusInPanel = Boolean(
      document.activeElement?.closest('.queue-panel, .lyrics-panel'),
    );
    rightPanel = 'none';
    if (restoreFocus || hadFocusInPanel) {
      void tick().then(() => {
        if (
          panelReturnFocusEl?.isConnected &&
          panelReturnFocusEl !== document.body &&
          !panelReturnFocusEl.closest('.queue-panel, .lyrics-panel')
        ) {
          panelReturnFocusEl.focus();
        } else {
          const sel = prevKind === 'queue' ? '[data-queue-toggle]' : '[data-lyrics-toggle]';
          const fallback = document.querySelector<HTMLElement>(sel);
          (fallback ?? workspaceEl)?.focus();
        }
        panelReturnFocusEl = null;
      });
    }
  }

  function handleToggleQueue(): void {
    if (rightPanel === 'queue') closeRightPanel(true);
    else openRightPanel('queue');
  }

  function handleToggleLyrics(): void {
    if (rightPanel === 'lyrics') closeRightPanel(true);
    else openRightPanel('lyrics');
  }

  function handlePlayNext(track: Track): void {
    void playbackPlayNext(track);
  }

  function handleAddToQueue(track: Track): void {
    void playbackAddToQueue(track);
  }

  function handleMoveQueueItem(fromIndex: number, toIndex: number): void {
    void playbackMoveQueueItem(fromIndex, toIndex);
  }

  function handleRemoveQueueItem(index: number): void {
    void playbackRemoveQueueItem(index);
  }

  function handleClearUpcoming(): void {
    void playbackClearUpcoming();
  }

  function handleTogglePlay(): void {
    void playbackTogglePlay();
  }

  function handleToggleMute(): void {
    void playbackToggleMute();
  }

  function handlePrev(): void {
    void playbackPrevious();
  }

  function handleNext(): void {
    void playbackNext();
  }

  function handleSeek(seconds: number): void {
    if (!Number.isFinite(seconds)) return;
    currentTime = seconds;
    void playbackSeek(seconds);
  }

  function handleVolumeChange(nextVolume: number): void {
    const clamped = clamp(nextVolume, 0, 1);
    volume = clamped;
    void playbackSetVolume(clamped);
  }

  function handleEqEnabled(enabled: boolean): void {
    eqEnabled = enabled;
    void playbackSetEq(enabled, eqGains, bassBoostDb);
  }

  function handleEqBandChange(index: number, gainDb: number): void {
    const clamped = clamp(gainDb, EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB);
    eqGains[index] = clamped;
    void playbackSetEq(eqEnabled, eqGains, bassBoostDb);
  }

  function handleEqPreset(gains: readonly number[]): void {
    const next: [number, number, number, number, number] = [
      clamp(gains[0] ?? 0, EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB),
      clamp(gains[1] ?? 0, EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB),
      clamp(gains[2] ?? 0, EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB),
      clamp(gains[3] ?? 0, EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB),
      clamp(gains[4] ?? 0, EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB),
    ];
    eqGains = next;
    void playbackSetEq(eqEnabled, next, bassBoostDb);
  }

  function handleBassBoostChange(gainDb: number): void {
    const clamped = clamp(gainDb, 0, 9);
    bassBoostDb = clamped;
    void playbackSetEq(eqEnabled, eqGains, clamped);
  }

  function handleEqReset(): void {
    eqGains = [0, 0, 0, 0, 0];
    bassBoostDb = 0;
    void playbackSetEq(eqEnabled, eqGains, 0);
  }

  function handleLoudnessChange(enabled: boolean): void {
    loudnessEnabled = enabled;
    void playbackSetLoudness(enabled);
  }

  function handleAudioQualityChange(quality: AudioQuality): void {
    audioQuality = quality;
    void playbackSetAudioQuality(quality);
  }

  function handleAutoplayChange(enabled: boolean): void {
    autoplayEnabled = enabled;
    void playbackSetAutoplay(enabled);
  }

  function handleCloseToTrayChange(enabled: boolean): void {
    closeToTray = enabled;
    scheduleSaveSettings(true);
  }

  function handleThemeChange(pref: ThemePreference): void {
    theme = pref;
    setThemePreference(pref);
    scheduleSaveSettings(true);
  }

  function handleLanguageChange(pref: LocalePreference): void {
    language = pref;
    void setLocalePreference(pref).then(() => syncNativeLocaleNow());
    scheduleSaveSettings(true);
  }

  async function refreshDiagnostics(): Promise<ProxyDiagnosticsSnapshot> {
    diagnosticsLoading = true;
    diagnosticsError = null;
    try {
      const snap = await getProxyDiagnostics();
      diagnostics = snap;
      proxyPort = snap.proxyPort;
      return snap;
    } catch (err) {
      const message = formatErrorMessage(err, t('error.loadDiagnostics'));
      diagnosticsError = message;
      throw err;
    } finally {
      diagnosticsLoading = false;
    }
  }

  async function handleTrigger403Test(): Promise<boolean> {
    if (!E2E_ENABLED) return false;
    if (!activeTrackKey) {
      recoveryStatus = t('toast.recovery403NeedTrack');
      return false;
    }
    recoveryTesting = true;
    recoveryStatus = null;
    try {
      const ok = await trigger403RecoveryTest(activeTrackKey);
      recoveryStatus = ok
        ? t('toast.recovery403Armed')
        : t('toast.recovery403Failed');
      void refreshDiagnostics().catch(() => {});
      return ok;
    } catch (err) {
      recoveryStatus = formatErrorMessage(err, t('error.recovery403'));
      return false;
    } finally {
      recoveryTesting = false;
    }
  }

  function handleRetryStream(): void {
    void playbackRetryStream();
  }

  function handleOpenSettings(): void {
    settingsInitialSection = null;
    settingsOpen = true;
    void refreshDiagnostics().catch(() => {});
    void getYouTubeAuthStatus()
      .then((st) => (youtubeAuthStatus = st))
      .catch(() => {});
    void getGpuCompositingSetting()
      .then((st) => (gpuCompositingStatus = st))
      .catch(() => {});
  }

  function handlePlaybackRateChange(rate: number): void {
    void playbackSetPlaybackRate(rate);
  }

  function handleCycleSpeed(): void {
    void playbackCycleSpeed();
  }

  function handleSetSleepTimerMinutes(minutes: number): void {
    void playbackSetSleepTimer('duration', minutes);
  }

  function handleSetSleepTimerEndOfTrack(): void {
    void playbackSetSleepTimer('endOfTrack');
  }

  function handleCancelSleepTimer(): void {
    void playbackSetSleepTimer('off');
  }

  function handlePaletteSelect(item: PaletteItem): void {
    if (item.kind === 'search' && item.query) {
      detailSeq += 1;
      detailStack = [];
      activeView = 'search';
      query = item.query;
      void runSearch(item.query);
      return;
    }
    if (item.kind === 'track' && item.track) {
      void handlePlayTrack(item.track, [item.track]);
      return;
    }
    if (item.kind === 'album' && item.album) {
      void openAlbumDetail(item.album.id, item.album.title, item.album.artist, item.album);
      return;
    }
    if (item.kind === 'playlist') {
      handleNavigate('library', 'playlists');
      return;
    }
    switch (item.actionId) {
      case 'nav:home':
        handleNavigate('home');
        break;
      case 'nav:search':
        handleNavigate('search');
        void tick().then(() => searchViewRef?.focusSearchInput());
        break;
      case 'nav:likes':
        handleNavigate('library', 'likes');
        break;
      case 'nav:playlists':
        handleNavigate('library', 'playlists');
        break;
      case 'nav:local':
        handleNavigate('library', 'local');
        break;
      case 'nav:party':
        handleNavigate('party');
        break;
      case 'nav:stats':
        handleNavigate('stats');
        break;
      case 'ui:nowplaying':
        nowPlayingOpen = true;
        break;
      case 'ui:lyrics':
        handleToggleLyrics();
        break;
      case 'ui:queue':
        handleToggleQueue();
        break;
      case 'ui:eq':
        eqOpen = true;
        break;
      case 'ui:shortcuts':
        shortcutsOpen = true;
        break;
      case 'ui:settings':
        handleOpenSettings();
        break;
      case 'play:toggle':
        handleTogglePlay();
        break;
      case 'play:next':
        handleNext();
        break;
      case 'play:prev':
        handlePrev();
        break;
      case 'play:speed':
        handleCycleSpeed();
        break;
      case 'sleep:15':
        handleSetSleepTimerMinutes(15);
        break;
      case 'sleep:30':
        handleSetSleepTimerMinutes(30);
        break;
      case 'sleep:end':
        handleSetSleepTimerEndOfTrack();
        break;
      case 'sleep:off':
        handleCancelSleepTimer();
        break;
    }
  }

  function handleKeyDown(event: KeyboardEvent): void {
    let popoverOpen = false;
    try {
      popoverOpen = Boolean(document.querySelector(':popover-open'));
    } catch {
      popoverOpen = false;
    }
    if (!popoverOpen) {
      popoverOpen = Boolean(document.querySelector('[data-track-action-menu-popover]'));
    }
    if (popoverOpen) {
      return;
    }

    const keyLower = event.key.toLowerCase();
    const isPlainLowerLetter =
      !event.shiftKey &&
      !event.ctrlKey &&
      !event.metaKey &&
      !event.altKey &&
      !event.getModifierState?.('CapsLock') &&
      event.key === keyLower;

    const target = event.target as HTMLElement | null;
    const isEditable = Boolean(
      target &&
        (target.tagName === 'INPUT' ||
          target.tagName === 'TEXTAREA' ||
          target.tagName === 'SELECT' ||
          target.isContentEditable),
    );

    const openDialogs = Array.from(document.querySelectorAll('dialog[open]'));
    if (openDialogs.length > 0) {
      const onlyNowPlaying = nowPlayingOpen && openDialogs.length === 1;
      const onlyShortcuts = shortcutsOpen && openDialogs.length === 1;
      if ((event.ctrlKey || event.metaKey) && !event.altKey && keyLower === 'k') {
        if (onlyNowPlaying || onlyShortcuts) {
          event.preventDefault();
          if (onlyNowPlaying) nowPlayingOpen = false;
          if (onlyShortcuts) shortcutsOpen = false;
          void tick().then(() => {
            paletteOpen = true;
          });
        }
        return;
      }
      if (isEditable) return;
      if (
        event.key === '?' &&
        !event.ctrlKey &&
        !event.metaKey &&
        !event.altKey &&
        !event.repeat
      ) {
        if (shortcutsOpen) {
          event.preventDefault();
          shortcutsOpen = false;
        } else if (onlyNowPlaying) {
          event.preventDefault();
          shortcutsOpen = true;
        }
        return;
      }
      if (onlyNowPlaying && !event.repeat && isPlainLowerLetter && keyLower === 'f') {
        event.preventDefault();
        nowPlayingOpen = false;
        return;
      }
      if (onlyNowPlaying) {
        if (event.ctrlKey || event.metaKey) {
          if (event.altKey) return;
          if (event.code === 'ArrowLeft') {
            event.preventDefault();
            handlePrev();
          } else if (event.code === 'ArrowRight') {
            event.preventDefault();
            handleNext();
          } else if (event.code === 'ArrowUp') {
            event.preventDefault();
            handleVolumeChange(volume + 0.05);
          } else if (event.code === 'ArrowDown') {
            event.preventDefault();
            handleVolumeChange(volume - 0.05);
          }
          return;
        }
        if (event.altKey) return;
        if (event.code === 'Space' && !event.repeat) {
          if (target?.closest('button, a, [role="button"], [role="tab"], input, select, textarea')) {
            return;
          }
          event.preventDefault();
          handleTogglePlay();
          return;
        }
        if (event.code === 'ArrowLeft' || event.code === 'ArrowRight') {
          if (target?.closest('button, a, [role="button"], [role="tab"], [role="radio"], [role="radiogroup"], [role="grid"], [role="gridcell"], [role="listbox"], [role="menu"], input[type="range"]')) {
            return;
          }
          if (!currentTrack || duration <= 0) return;
          event.preventDefault();
          handleSeek(currentTime + (event.code === 'ArrowLeft' ? -5 : 5));
          return;
        }
        if (!event.repeat && isPlainLowerLetter) {
          if (keyLower === 'm') handleToggleMute();
          else if (keyLower === 's') handleToggleShuffle();
          else if (keyLower === 'r') handleCycleRepeat();
        }
      }
      return;
    }

    if ((event.ctrlKey || event.metaKey) && !event.altKey && keyLower === 'k') {
      event.preventDefault();
      paletteOpen = true;
      return;
    }
    if ((event.ctrlKey || event.metaKey) && !event.altKey && keyLower === 'f') {
      event.preventDefault();
      detailSeq += 1;
      detailStack = [];
      activeView = 'search';
      void tick().then(() => searchViewRef?.focusSearchInput());
      return;
    }

    if (isEditable) {
      return;
    }

    if (event.key === 'Escape' && !event.ctrlKey && !event.metaKey && !event.altKey) {
      if (rightPanel !== 'none') {
        event.preventDefault();
        closeRightPanel(true);
        return;
      }
    }

    if (event.ctrlKey || event.metaKey) {
      if (event.altKey) return;
      if (event.code === 'ArrowLeft') {
        event.preventDefault();
        handlePrev();
      } else if (event.code === 'ArrowRight') {
        event.preventDefault();
        handleNext();
      } else if (event.code === 'ArrowUp') {
        event.preventDefault();
        handleVolumeChange(volume + 0.05);
      } else if (event.code === 'ArrowDown') {
        event.preventDefault();
        handleVolumeChange(volume - 0.05);
      }
      return;
    }

    if (event.altKey) return;

    if (event.code === 'Space' && !event.repeat) {
      if (
        target?.closest('button, a, [role="button"], [role="tab"], input, select, textarea')
      ) {
        return;
      }
      event.preventDefault();
      handleTogglePlay();
      return;
    }

    if (event.code === 'ArrowLeft' || event.code === 'ArrowRight') {
      if (
        target?.closest(
          'button, a, [role="button"], [role="tab"], [role="radio"], [role="radiogroup"], [role="grid"], [role="gridcell"], [role="listbox"], [role="menu"], input[type="range"]',
        )
      ) {
        return;
      }
      if (!currentTrack || duration <= 0) return;
      event.preventDefault();
      const delta = event.code === 'ArrowLeft' ? -5 : 5;
      handleSeek(currentTime + delta);
      return;
    }

    if (event.repeat) return;

    if (event.key === '?') {
      event.preventDefault();
      shortcutsOpen = !shortcutsOpen;
      return;
    }

    if (!isPlainLowerLetter) return;

    switch (keyLower) {
      case 'f':
        nowPlayingOpen = !nowPlayingOpen;
        break;
      case 'm':
        handleToggleMute();
        break;
      case 'l':
        handleToggleLyrics();
        break;
      case 'q':
        handleToggleQueue();
        break;
      case 's':
        handleToggleShuffle();
        break;
      case 'r':
        handleCycleRepeat();
        break;
    }
  }

  function handleWindowHide(): void {
    if (settingsSaveTimer) {
      clearTimeout(settingsSaveTimer);
      settingsSaveTimer = undefined;
    }
    if (settingsDirty && settingsHydrated) {
      settingsDirty = false;
      void saveDesktopSettings(currentDesktopSettings()).catch(() => {});
    }
  }

  onMount(() => {
    theme = getThemePreference();
    setThemePreference(theme);
    language = getLocalePreference();
    syncNativeLocaleNow();

    window.addEventListener('pagehide', handleWindowHide);
    window.addEventListener('beforeunload', handleWindowHide);

    Promise.all([
      playbackGetSnapshot().catch(() => null),
      getUiResumeState().catch(() => null),
      listActiveDownloads().catch(() => []),
    ]).then(([snap, resume, activeDl]) => {
      if (destroyed) return;
      if (resume) {
        activeView = resume.activeView;
        activeLibraryTab = resume.activeLibraryTab;
        if (activeView === 'stats') {
          void refreshStats();
        }
      }
      if (Array.isArray(activeDl) && activeDl.length > 0) {
        const next = new Set(downloadingIds);
        for (const item of activeDl) next.add(item.trackId);
        downloadingIds = next;
      }
      if (snap) {
        lastToastSeq = snap.toastSeq;
        lastLibraryRevision = snap.libraryRevision;
        applyPlaybackSnapshot(snap);
      }
      void reportUiReopenPhase('hydrated').catch(() => {});
      requestAnimationFrame(() => {
        requestAnimationFrame(() => {
          if (!destroyed) {
            void reportUiReopenPhase('interactive').catch(() => {});
          }
        });
      });
    });

    void onPlaybackState((snap) => {
      if (!destroyed) applyPlaybackSnapshot(snap);
    })
      .then((unlisten) => {
        if (destroyed) {
          unlisten();
          return;
        }
        unlistenPlaybackState = unlisten;
      })
      .catch(() => {});

    void onPlaybackTick((tick) => {
      if (destroyed) return;
      currentTime = tick.positionSeconds;
      if (tick.durationSeconds > 0) {
        duration = tick.durationSeconds;
      }
      isPlaying = tick.isPlaying;
      if (sleepTimer.mode === 'duration') {
        sleepTimer = { ...sleepTimer, remainingSeconds: tick.sleepRemainingSeconds };
      }
    })
      .then((unlisten) => {
        if (destroyed) {
          unlisten();
          return;
        }
        unlistenPlaybackTick = unlisten;
      })
      .catch(() => {});

    void onPlaybackFft((bars) => {
      if (!destroyed) {
        nativeBars = bars;
      }
    })
      .then((unlisten) => {
        if (destroyed) {
          unlisten();
          return;
        }
        unlistenPlaybackFft = unlisten;
      })
      .catch(() => {});

    void refreshLibrary(true).catch((err) => {
      settingsHydrated = true;
      lastError = formatErrorMessage(err, t('error.loadLibrary'));
    });
    void refreshHome();
    void refreshDiagnostics().catch(() => {});
    void listDownloadedTracks()
      .then((list) => {
        if (!destroyed) downloadedTracks = list;
      })
      .catch(() => {});
    void getRecentSearches()
      .then((list) => {
        if (!destroyed) recentSearches = list;
      })
      .catch(() => {});
    void onDownloadProgress((ev) => {
      if (destroyed) return;
      if (ev.status === 'completed' || ev.status === 'error') {
        const next = new Set(downloadingIds);
        next.delete(ev.trackId);
        downloadingIds = next;
      }
      if (ev.status === 'completed') {
        void listDownloadedTracks()
          .then((list) => {
            if (!destroyed) downloadedTracks = list;
          })
          .catch(() => {});
        showStatusToast(t('toast.trackDownloaded'));
      } else if (ev.status === 'error' && ev.error) {
        showStatusToast(t('toast.downloadFailed', { error: ev.error }));
      }
    })
      .then((unlisten) => {
        if (destroyed) {
          unlisten();
          return;
        }
        unlistenDownload = unlisten;
      })
      .catch(() => {});

    void partyGetState()
      .then((initial) => {
        if (!destroyed) partyState = initial;
      })
      .catch(() => {});

    void onPartyState((next) => {
      if (!destroyed) partyState = next;
    })
      .then((unlisten) => {
        if (destroyed) {
          unlisten();
          return;
        }
        unlistenParty = unlisten;
      })
      .catch(() => {});

    void onDesktopUpdateProgress((progress) => {
      if (!destroyed) {
        updateProgress = progress;
      }
    })
      .then((unlisten) => {
        if (destroyed) {
          unlisten();
          return;
        }
        unlistenUpdateProgress = unlisten;
      })
      .catch(() => {});

    startupUpdateCheckTimer = setTimeout(() => {
      startupUpdateCheckTimer = undefined;
      if (destroyed) return;
      void checkDesktopUpdate()
        .then((info) => {
          if (!destroyed && info.updateAvailable) {
            updateInfo = info;
            updateBannerDismissed = false;
          }
        })
        .catch(() => {});
    }, 4000);

    if (E2E_ENABLED) {
      const win = window as Window & { __STAVE_E2E__?: StaveE2EApi };
      win.__STAVE_E2E__ = {
        getState(): StaveE2EState {
          let nonZero = 0;
          for (let i = 0; i < nativeBars.length; i++) {
            if ((nativeBars[i] ?? 0) > 0) nonZero += 1;
          }
          const band910 = (nativeBars[1] ?? 0) / 255;
          return {
            currentTrack: sanitizeTrack(currentTrack),
            isPlaying,
            currentTime,
            duration,
            queueLength: queue.length,
            activeLyricIndex,
            lyricsCount: lyrics?.lines.length ?? 0,
            lyricsSynced: lyrics?.synced ?? false,
            loudnessDb,
            loudnessEnabled,
            eqEnabled,
            eqGains: [...eqGains] as [number, number, number, number, number],
            analyserNonZeroSamples: nonZero,
            band910Energy: band910,
            proxyPort,
            lastError,
            smtcEventsCount,
          };
        },
        async search(nextQuery: string): Promise<void> {
          activeView = 'search';
          query = nextQuery;
          await runSearch(nextQuery);
        },
        async playTrackAt(index: number): Promise<void> {
          await playTrackAt(index);
        },
        seek(seconds: number): void {
          handleSeek(seconds);
        },
        setEq(enabled: boolean, gains?: readonly number[]): void {
          handleEqEnabled(enabled);
          if (gains) {
            handleEqPreset(gains);
          }
        },
        setLoudness(enabled: boolean): void {
          handleLoudnessChange(enabled);
        },
        setTheme(pref: ThemePreference): void {
          handleThemeChange(pref);
        },
        async setLocale(pref: LocalePreference): Promise<void> {
          language = pref;
          await setLocalePreference(pref);
          syncNativeLocaleNow();
          scheduleSaveSettings(true);
        },
        setPseudoLocale(enabled: boolean): void {
          setPseudoLocale(enabled);
        },
        async trigger403Test(): Promise<boolean> {
          return handleTrigger403Test();
        },
        async getDiagnostics(): Promise<ProxyDiagnosticsSnapshot> {
          return refreshDiagnostics();
        },
        navigate(view: AppView, tab?: LibraryTab): void {
          handleNavigate(view, tab);
        },
        async openGenre(genreId: GenreId): Promise<void> {
          await openGenreDetail(genreId, false);
        },
        async openCatalogPlaylist(playlistId: string): Promise<void> {
          await openCatalogPlaylistDetail({
            id: playlistId,
            title: '',
            description: '',
            coverUrl: '',
            creator: '',
            trackCount: 0,
          });
        },
        openUrlImport(): void {
          urlImportOpen = true;
        },
        getLibraryState(): StaveE2ELibraryState {
          return {
            likedCount: likedTracks.length,
            likedIds: [...likedTrackIds],
            playlists: playlists.map((p) => sanitizePlaylist(p)),
            recentlyPlayedCount: recentlyPlayed.length,
            localFolderCount: localFolders.length,
            localTrackCount: localTracks.length,
            settings: currentDesktopSettings(),
          };
        },
        async toggleLikeCurrent(): Promise<boolean> {
          if (!currentTrack) return false;
          return handleToggleLike(currentTrack);
        },
        async createPlaylist(
          title: string,
          description = '',
        ): Promise<SanitizedPlaylist> {
          const created = await handleCreatePlaylist(title, description);
          return sanitizePlaylist(created);
        },
        async addCurrentToPlaylist(playlistId: string): Promise<boolean> {
          if (!currentTrack) return false;
          await handleAddTrackToPlaylist(playlistId, currentTrack);
          return true;
        },
        async reorderPlaylist(
          playlistId: string,
          trackId: string,
          toIndex: number,
        ): Promise<SanitizedTrack[]> {
          const updated = await handleReorderPlaylistTrack(
            playlistId,
            trackId,
            toIndex,
          );
          return updated
            .map((t) => sanitizeTrack(t))
            .filter((t): t is SanitizedTrack => t !== null);
        },
        async rescanLocalFolders(): Promise<LocalScanSummary> {
          return handleRescanLocalFolders();
        },
        getHomeState(): StaveE2EHomeState {
          const feed = homeFeed;
          return {
            italianChartCount: feed?.italianChart.length ?? 0,
            globalChartCount: feed?.globalChart.length ?? 0,
            recentlyPlayedCount: feed?.recentlyPlayed.length ?? 0,
            localTrackCount: feed?.localTrackCount ?? localTracks.length,
            chartsError: feed?.chartsError ?? null,
            italianChart: (feed?.italianChart ?? [])
              .map((t) => sanitizeTrack(t))
              .filter((t): t is SanitizedTrack => t !== null),
            globalChart: (feed?.globalChart ?? [])
              .map((t) => sanitizeTrack(t))
              .filter((t): t is SanitizedTrack => t !== null),
            recentlyPlayed: (feed?.recentlyPlayed ?? [])
              .map((t) => sanitizeTrack(t))
              .filter((t): t is SanitizedTrack => t !== null),
          };
        },
      };
    }
  });

  onDestroy(() => {
    destroyed = true;
    window.removeEventListener('pagehide', handleWindowHide);
    window.removeEventListener('beforeunload', handleWindowHide);
    if (statusToastTimer) {
      clearTimeout(statusToastTimer);
    }
    handleWindowHide();
    unlistenPlaybackState?.();
    unlistenPlaybackTick?.();
    unlistenPlaybackFft?.();
    unlistenParty?.();
    unlistenDownload?.();
    unlistenUpdateProgress?.();
    if (startupUpdateCheckTimer) {
      clearTimeout(startupUpdateCheckTimer);
      startupUpdateCheckTimer = undefined;
    }
    if (E2E_ENABLED) {
      const win = window as Window & { __STAVE_E2E__?: StaveE2EApi };
      delete win.__STAVE_E2E__;
    }
  });
</script>

<svelte:window onkeydown={handleKeyDown} />

<div class="app-shell">
  <Sidebar
    {activeView}
    {activeLibraryTab}
    likedCount={likedTracks.length}
    playlistsCount={playlists.length}
    savedAlbumsCount={savedAlbums.length}
    followedArtistsCount={followedArtists.length}
    downloadedCount={downloadedTracks.length}
    localTrackCount={localTracks.length}
    partyRoomCode={partyState.isConnected || partyState.isReconnecting ? partyState.roomCode : ''}
    onNavigate={handleNavigate}
    onOpenSettings={handleOpenSettings}
    onOpenPalette={() => (paletteOpen = true)}
    onOpenShortcuts={() => (shortcutsOpen = true)}
  />

  <main
    bind:this={workspaceEl}
    tabindex="-1"
    class={['workspace', rightPanel !== 'none' && 'with-rail', (lastError !== null || showUpdateBanner) && 'has-error']}
  >
    <div class="visually-hidden" role="status" aria-live="polite" aria-atomic="true">{viewAnnouncement}</div>
    {#if lastError !== null || showUpdateBanner}
      <div class="top-banners">
        {#if lastError !== null}
          <div
            class="error-banner"
            role="alert"
            aria-live="assertive"
            transition:fly={{ y: -8, duration: prefersReducedMotion() ? 0 : 160 }}
          >
            <span class="error-banner-text">{decodeRustMessage(lastError)}</span>
            <button
              type="button"
              class="error-banner-close"
              aria-label={t('app.dismissErrorAria')}
              onclick={() => {
                const hadFocus = document.activeElement?.closest('.error-banner') != null;
                lastError = null;
                if (hadFocus) void tick().then(() => workspaceEl?.focus());
              }}
            >
              <svg
                width="16"
                height="16"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
                stroke-linecap="round"
                stroke-linejoin="round"
                aria-hidden="true"
              >
                <path d="M18 6 6 18" />
                <path d="m6 6 12 12" />
              </svg>
            </button>
          </div>
        {/if}
        {#if showUpdateBanner && (updateInfo || updateInstallError)}
          <div
            class={['update-banner', updateInstallError !== null && 'update-banner-error']}
            transition:fly={{ y: -8, duration: prefersReducedMotion() ? 0 : 160 }}
          >
            {#if updateInstallError}
              <span class="update-banner-text" role="alert">
                {t('settings.updates.bannerErrorText', { error: decodeRustMessage(updateInstallError) })}
              </span>
              <div class="update-banner-actions">
                <button
                  type="button"
                  class="update-banner-link"
                  onclick={() => {
                    settingsInitialSection = 'updates';
                    settingsOpen = true;
                  }}
                >
                  {t('settings.updates.bannerOpenSettings')}
                </button>
                {#if canInstallUpdateInApp}
                  <button
                    type="button"
                    class="update-banner-cta"
                    onclick={handleInstallUpdate}
                  >
                    {t('common.retry')}
                  </button>
                {:else if updateReleaseLinkUrl}
                  <a
                    href={updateReleaseLinkUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    class="update-banner-cta update-banner-cta-link"
                  >
                    {t('settings.updates.openReleaseBtn')}
                  </a>
                {/if}
                <button
                  type="button"
                  class="error-banner-close"
                  aria-label={t('settings.updates.dismissBannerAria')}
                  onclick={() => {
                    const hadFocus = document.activeElement?.closest('.update-banner') != null;
                    updateInstallError = null;
                    updateBannerDismissed = true;
                    if (hadFocus) void tick().then(() => workspaceEl?.focus());
                  }}
                >
                  <svg
                    width="16"
                    height="16"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    aria-hidden="true"
                  >
                    <path d="M18 6 6 18" />
                    <path d="m6 6 12 12" />
                  </svg>
                </button>
              </div>
            {:else if updateInstallStatus}
              <span class="update-banner-text" role="status" aria-live="polite">
                {updateInstallStatus}
              </span>
              <div class="update-banner-actions">
                <button
                  type="button"
                  class="update-banner-link"
                  onclick={() => {
                    settingsInitialSection = 'updates';
                    settingsOpen = true;
                  }}
                >
                  {t('settings.updates.bannerOpenSettings')}
                </button>
                <button
                  type="button"
                  class="error-banner-close"
                  aria-label={t('settings.updates.dismissBannerAria')}
                  onclick={() => {
                    const hadFocus = document.activeElement?.closest('.update-banner') != null;
                    updateInstallStatus = null;
                    updateBannerDismissed = true;
                    if (hadFocus) void tick().then(() => workspaceEl?.focus());
                  }}
                >
                  <svg
                    width="16"
                    height="16"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    aria-hidden="true"
                  >
                    <path d="M18 6 6 18" />
                    <path d="m6 6 12 12" />
                  </svg>
                </button>
              </div>
            {:else}
              <span class="update-banner-text">
                {#if updateInstalling}
                  {updateProgressLabel(updateProgress)}
                {:else}
                  {t('settings.updates.bannerText', { latest: updateInfo?.latestVersion ?? '' })}
                {/if}
              </span>
              {#if updateInstalling}
                <span class="visually-hidden" role="status" aria-live="polite">{updatePhaseAnnouncement}</span>
              {/if}
              <div class="update-banner-actions">
                <button
                  type="button"
                  class="update-banner-link"
                  onclick={() => {
                    settingsInitialSection = 'updates';
                    settingsOpen = true;
                  }}
                >
                  {t('settings.updates.bannerOpenSettings')}
                </button>
                {#if canInstallUpdateInApp}
                  <button
                    type="button"
                    class="update-banner-cta"
                    disabled={updateInstalling}
                    onclick={handleInstallUpdate}
                  >
                    {updateInstalling ? t('settings.updates.installingShort') : t('settings.updates.installBtn')}
                  </button>
                {:else if updateReleaseLinkUrl}
                  <a
                    href={updateReleaseLinkUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    class="update-banner-cta update-banner-cta-link"
                  >
                    {t('settings.updates.openReleaseBtn')}
                  </a>
                {/if}
                <button
                  type="button"
                  class="error-banner-close"
                  aria-label={t('settings.updates.dismissBannerAria')}
                  disabled={updateInstalling}
                  onclick={() => {
                    const hadFocus = document.activeElement?.closest('.update-banner') != null;
                    updateBannerDismissed = true;
                    if (hadFocus) void tick().then(() => workspaceEl?.focus());
                  }}
                >
                  <svg
                    width="16"
                    height="16"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    aria-hidden="true"
                  >
                    <path d="M18 6 6 18" />
                    <path d="m6 6 12 12" />
                  </svg>
                </button>
              </div>
            {/if}
          </div>
        {/if}
      </div>
    {/if}
    <div class="view-pane">
    {#if activeDetail?.kind === 'genre'}
      <GenreDetailView
        genreId={activeDetail.genreId}
        overview={activeDetail.overview}
        loading={activeDetail.loading}
        error={activeDetail.error}
        likedIds={likedIdSet}
        downloadedIds={downloadedIdSet}
        {downloadingIds}
        activeTrackId={currentTrack?.id ?? null}
        {isPlaying}
        onBack={handleDetailBack}
        onRefresh={() => {
          if (activeDetail?.kind === 'genre') {
            void openGenreDetail(activeDetail.genreId, true);
          }
        }}
        onPlayTrack={(track, list) => void handlePlayTrack(track, list)}
        onPlayNext={handlePlayNext}
        onAddToQueue={handleAddToQueue}
        onStartRadio={(track) => void handleStartRadio(track)}
        onToggleLike={(track) => void handleToggleLike(track)}
        onOpenAddToPlaylist={handleOpenAddToPlaylist}
        onDownloadTrack={(track) => void handleDownloadTrack(track)}
        onRemoveDownload={(track) => void handleRemoveDownloadTrack(track.id)}
        onAddToParty={partyAddTrackHandler}
        onOpenPlaylist={(pl) => void openCatalogPlaylistDetail(pl)}
        onPlayPlaylist={(pl) => void playCatalogPlaylist(pl)}
        onOpenAlbum={(album) =>
          void openAlbumDetail(album.id, album.title, album.artist, album)}
        onOpenArtist={(artistId, artistName) =>
          void openArtistDetail(artistId, artistName)}
      />
    {:else if activeDetail}
      <CatalogDetailView
        kind={activeDetail.kind}
        album={activeDetail.kind === 'album' ? activeDetail.album : null}
        artistDetails={activeDetail.kind === 'artist' ? activeDetail.details : null}
        mix={activeDetail.kind === 'mix' ? activeDetail.mix : null}
        catalogPlaylist={activeDetail.kind === 'playlist' ? activeDetail.playlist : null}
        loading={activeDetail.loading}
        error={activeDetail.error}
        isAlbumSaved={
          activeDetail.kind === 'album' && activeDetail.album
            ? savedAlbumIdSet.has(activeDetail.album.id)
            : false
        }
        isArtistFollowed={
          activeDetail.kind === 'artist' && activeDetail.details
            ? followedArtistIdSet.has(activeDetail.details.artist.id)
            : false
        }
        likedIds={likedIdSet}
        downloadedIds={downloadedIdSet}
        {downloadingIds}
        activeTrackId={currentTrack?.id ?? null}
        {isPlaying}
        onBack={handleDetailBack}
        onPlayTrack={(track, list) => void handlePlayTrack(track, list)}
        onPlayNext={handlePlayNext}
        onAddToQueue={handleAddToQueue}
        onStartRadio={(track) => void handleStartRadio(track)}
        onToggleLike={(track) => void handleToggleLike(track)}
        onOpenAddToPlaylist={handleOpenAddToPlaylist}
        onToggleSaveAlbum={(album) => void handleToggleSaveAlbum(album)}
        onToggleFollowArtist={(artist) => void handleToggleFollowArtist(artist)}
        onDownloadTrack={(track) => void handleDownloadTrack(track)}
        onRemoveDownload={(track) => void handleRemoveDownloadTrack(track.id)}
        onAddToParty={partyAddTrackHandler}
        onDownloadAlbum={(album) => void downloadBatchTracks(album.title, album.tracks)}
        onDownloadMix={(mix) => void downloadBatchTracks(mix.title, mix.tracks)}
        onDownloadPlaylist={(pl) => void downloadBatchTracks(pl.title, pl.tracks)}
        onOpenAlbum={(album) =>
          void openAlbumDetail(album.id, album.title, album.artist, album)}
        onOpenArtist={(artistId, artistName) =>
          void openArtistDetail(artistId, artistName)}
      />
    {:else if activeView === 'stats'}
      <StatsView
        stats={listeningStats}
        loading={statsLoading}
        error={statsError}
        rangeDays={statsRangeDays}
        activeTrackId={currentTrack?.id ?? null}
        onRangeChange={(days) => void refreshStats(days)}
        onRefresh={() => void refreshStats()}
        onPlayTrack={(track, list) => void handlePlayTrack(track, list)}
        onOpenArtist={(artistId, artistName) => void openArtistDetail(artistId, artistName)}
        onOpenAlbum={(albumId, albumTitle, artistName) =>
          void openAlbumDetail(albumId, albumTitle, artistName)}
        onExploreHome={() => handleNavigate('home')}
        onPlayShuffleLibrary={() => {
          const pool = likedTracks.length > 0 ? likedTracks : recentlyPlayed;
          if (pool.length === 0) {
            handleNavigate('home');
            return;
          }
          const idx = Math.floor(Math.random() * pool.length);
          void handlePlayTrack(pool[idx], pool);
        }}
      />
    {:else if activeView === 'home'}
      <HomeView
        feed={homeFeed}
        {dailyMixes}
        loading={homeLoading}
        error={homeError}
        likedIds={likedIdSet}
        downloadedIds={downloadedIdSet}
        {downloadingIds}
        activeTrackId={currentTrack?.id ?? null}
        {isPlaying}
        onRefresh={() => void refreshHome()}
        onPlayTrack={(track, list) => void handlePlayTrack(track, list)}
        onOpenDailyMix={openDailyMixDetail}
        onPlayNext={handlePlayNext}
        onAddToQueue={handleAddToQueue}
        onStartRadio={(track) => void handleStartRadio(track)}
        onOpenArtist={(artistId, artistName) =>
          void openArtistDetail(artistId, artistName)}
        onOpenAlbum={(albumId, albumTitle, artistName) =>
          void openAlbumDetail(albumId, albumTitle, artistName)}
        onToggleLike={(track) => void handleToggleLike(track)}
        onOpenAddToPlaylist={handleOpenAddToPlaylist}
        onDownloadTrack={(track) => void handleDownloadTrack(track)}
        onRemoveDownload={(track) => void handleRemoveDownloadTrack(track.id)}
        onAddToParty={partyAddTrackHandler}
        onClearRecentlyPlayed={() => void handleClearRecentlyPlayed()}
        onOpenLocalLibrary={() => handleNavigate('library', 'local')}
      />
    {:else if activeView === 'party'}
      <PartyView
        {partyState}
        {currentTrack}
        onCreateRoom={(name) =>
          void partyCreateRoom(
            name,
            currentTrack,
            Math.round(currentTime * 1000),
            isPlaying,
          ).catch((err) => showActionError(formatErrorMessage(err, t('error.createParty'))))
        }
        onJoinRoom={(code, name) =>
          void partyJoinRoom(code, name).catch((err) =>
            showActionError(formatErrorMessage(err, t('error.joinParty'))),
          )
        }
        onLeaveRoom={() => void partyLeaveRoom().catch(() => {})}
        onSetPermissions={(allow) =>
          void partySetPermissions(allow).catch((err) =>
            showActionError(formatErrorMessage(err, t('error.partyPermissions'))),
          )
        }
        onSetListenAlong={(enabled) =>
          void partySetListenAlong(enabled).catch(() => {})
        }
        onPlayQueueItem={(qid) =>
          void partyPlayQueueItem(qid).catch((err) =>
            showActionError(formatErrorMessage(err, t('error.partyChangeTrack'))),
          )
        }
        onRemoveQueueItem={(qid) =>
          void partyRemoveTrack(qid).catch(() => {})
        }
        onMoveQueueItem={(qid, toIndex) =>
          void partyMoveTrack(qid, toIndex).catch(() => {})
        }
        onTogglePlayPause={() =>
          void partyTogglePlayPause().catch(() => {})
        }
        onPrev={() => void partyPrevious().catch(() => {})}
        onNext={() => void partyNext().catch(() => {})}
        onStop={() => void partyStop().catch(() => {})}
        onAddCurrentTrack={() => {
          if (currentTrack) {
            void partyAddTrack(currentTrack)
              .then(() => showStatusToast(t('toast.trackAddedToParty')))
              .catch((err) =>
                showActionError(formatErrorMessage(err, t('error.addTrackToParty'))),
              );
          }
        }}
      />
    {:else if activeView === 'search'}
      <SearchView
        bind:this={searchViewRef}
        {query}
        results={searchResults}
        loading={searchLoading}
        error={searchError}
        {hasSearched}
        activeTrackId={currentTrack?.id ?? null}
        {isPlaying}
        likedIds={likedIdSet}
        downloadedIds={downloadedIdSet}
        {downloadingIds}
        {drilldownAlbum}
        {drilldownArtist}
        {drilldownTracks}
        {drilldownLoading}
        {drilldownError}
        {recentSearches}
        onRemoveRecentSearch={(term) =>
          void removeRecentSearch(term)
            .then((list) => (recentSearches = list))
            .catch(() => {})
        }
        onClearRecentSearches={() =>
          void clearRecentSearches()
            .then(() => (recentSearches = []))
            .catch(() => {})
        }
        onQueryChange={(value) => (query = value)}
        onSearchImmediate={(value) => void runSearch(value)}
        onPlayTrack={(track, list) => void handlePlayTrack(track, list)}
        onPlayNext={handlePlayNext}
        onAddToQueue={handleAddToQueue}
        onStartRadio={(track) => void handleStartRadio(track)}
        onOpenArtist={(artistId, artistName) =>
          void openArtistDetail(artistId, artistName)}
        onOpenAlbum={(albumId, albumTitle, artistName) =>
          void openAlbumDetail(albumId, albumTitle, artistName)}
        onToggleLike={(track) => void handleToggleLike(track)}
        onOpenAddToPlaylist={handleOpenAddToPlaylist}
        onDownloadTrack={(track) => void handleDownloadTrack(track)}
        onRemoveDownload={(track) => void handleRemoveDownloadTrack(track.id)}
        onAddToParty={partyAddTrackHandler}
        onSelectAlbum={(album) =>
          void openAlbumDetail(album.id, album.title, album.artist, album)}
        onSelectArtist={(artist) =>
          void openArtistDetail(artist.id, artist.name)}
        onSelectGenre={(genreId) => void openGenreDetail(genreId)}
        onBackFromDrilldown={handleBackFromDrilldown}
      />
    {:else}
      <LibraryView
        activeTab={activeLibraryTab}
        {likedTracks}
        likedIds={likedIdSet}
        {playlists}
        {savedAlbums}
        {followedArtists}
        {localFolders}
        {localTracks}
        {downloadedTracks}
        downloadedIds={downloadedIdSet}
        {downloadingIds}
        activeTrackId={currentTrack?.id ?? null}
        {isPlaying}
        {localScanning}
        {localScanSummary}
        {localScanError}
        {playlistImportSummary}
        {playlistImportError}
        {importingPlaylist}
        onTabChange={(tab) => {
          activeLibraryTab = tab;
          void setUiResumeState(activeView, activeLibraryTab).catch(() => {});
        }}
        onPlayTrack={(track, list) => void handlePlayTrack(track, list)}
        onPlayNext={handlePlayNext}
        onAddToQueue={handleAddToQueue}
        onStartRadio={(track) => void handleStartRadio(track)}
        onOpenArtist={(artistId, artistName) =>
          void openArtistDetail(artistId, artistName)}
        onOpenAlbum={(albumId, albumTitle, artistName) =>
          void openAlbumDetail(albumId, albumTitle, artistName)}
        onOpenSavedAlbum={(album) =>
          void openAlbumDetail(album.id, album.title, album.artist, album)}
        onOpenFollowedArtist={(artist) =>
          void openArtistDetail(artist.id, artist.name)}
        onToggleLike={(track) => void handleToggleLike(track)}
        onOpenAddToPlaylist={handleOpenAddToPlaylist}
        onCreatePlaylist={handleCreatePlaylist}
        onRenamePlaylist={handleRenamePlaylist}
        onDeletePlaylist={handleDeletePlaylist}
        onRemoveFromPlaylist={handleRemoveTrackFromPlaylist}
        onReorderPlaylistTrack={async (playlistId, trackId, toIndex) => {
          await handleReorderPlaylistTrack(playlistId, trackId, toIndex);
        }}
        onImportPlaylistFile={() => void handleImportPlaylistFile()}
        onOpenUrlImport={() => (urlImportOpen = true)}
        onAddLocalFolder={() => void handleAddLocalFolder()}
        onRescanLocalFolders={() => void handleRescanLocalFolders().catch(() => {})}
        onRemoveLocalFolder={(folderId) => void handleRemoveLocalFolder(folderId)}
        onSetPlaylistCover={(playlistId) =>
          void pickAndSetPlaylistCover(playlistId)
            .then(async (saved) => {
              if (saved) {
                await refreshLibrary();
                showStatusToast(t('toast.playlistCoverUpdated'));
              }
            })
            .catch((err) => showActionError(formatErrorMessage(err, t('error.playlistCover'))))
        }
        onClearPlaylistCover={(playlistId) =>
          void clearPlaylistCover(playlistId)
            .then(async () => {
              await refreshLibrary();
              showStatusToast(t('toast.playlistCoverRemoved'));
            })
            .catch(() => {})
        }
        onExportPlaylistM3u={(playlistId, title) =>
          void pickAndExportPlaylistM3u(playlistId, title)
            .then((dest) => {
              if (dest) showStatusToast(t('toast.playlistExportedM3u'));
            })
            .catch((err) => showActionError(formatErrorMessage(err, t('error.exportM3u'))))
        }
        onDownloadPlaylist={(pl) => void downloadBatchTracks(pl.title, pl.tracks)}
        onDownloadTrack={(track) => void handleDownloadTrack(track)}
        onRemoveDownload={(trackId) => void handleRemoveDownloadTrack(trackId)}
        onAddToParty={partyAddTrackHandler}
      />
    {/if}
    </div>

    {#if lyricsOpen || queueOpen}
      <div
        class="rail-overlay-backdrop"
        aria-hidden="true"
        onclick={() => closeRightPanel(true)}
      ></div>
    {/if}

    {#if lyricsOpen}
      <LyricsPanel
        track={currentTrack}
        {lyrics}
        loading={lyricsLoading}
        error={lyricsError}
        {activeLyricIndex}
        onSeek={handleSeek}
        onClose={() => closeRightPanel(true)}
      />
    {:else if queueOpen}
      <QueuePanel
        {queue}
        {currentIndex}
        {upcomingIndices}
        {shuffleEnabled}
        {autoplayEnabled}
        {autoplayLoading}
        onJumpTo={(idx) => void playTrackAt(idx)}
        onMove={handleMoveQueueItem}
        onRemove={handleRemoveQueueItem}
        onClearUpcoming={handleClearUpcoming}
        onToggleAutoplay={() => handleAutoplayChange(!autoplayEnabled)}
        onOpenArtist={(artistId, artistName) =>
          void openArtistDetail(artistId, artistName)}
        onClose={() => closeRightPanel(true)}
      />
    {/if}
  </main>

  <div class="player-slot">
    <PlayerBar
      {currentTrack}
      {isCurrentLiked}
      isCurrentDownloaded={currentTrack ? downloadedIdSet.has(currentTrack.id) : false}
      isCurrentDownloading={currentTrack ? downloadingIds.has(currentTrack.id) : false}
      streamSource={activeStreamSource}
      {isPlaying}
      {loadingTrack}
      {currentTime}
      {duration}
      {volume}
      {canPrev}
      {canNext}
      {shuffleEnabled}
      {repeatMode}
      {queueOpen}
      queueCount={upcomingIndices.length}
      {loudnessEnabled}
      {loudnessDb}
      {recommendedGainDb}
      {lyricsOpen}
      {eqEnabled}
      {playbackRate}
      {sleepTimerLabel}
      streamError={streamError ? decodeRustMessage(streamError) : null}
      onTogglePlay={handleTogglePlay}
      onPrev={handlePrev}
      onNext={handleNext}
      onToggleShuffle={handleToggleShuffle}
      onCycleRepeat={handleCycleRepeat}
      onToggleQueue={handleToggleQueue}
      onSeek={handleSeek}
      onVolumeChange={handleVolumeChange}
      onToggleLikeCurrent={() => {
        if (currentTrack) void handleToggleLike(currentTrack);
      }}
      onDownloadCurrent={() => {
        if (currentTrack) void handleDownloadTrack(currentTrack);
      }}
      onRemoveDownloadCurrent={() => {
        if (currentTrack) void handleRemoveDownloadTrack(currentTrack.id);
      }}
      onOpenAddCurrentToPlaylist={() => {
        if (currentTrack) handleOpenAddToPlaylist(currentTrack);
      }}
      onStartRadioCurrent={() => {
        if (currentTrack) void handleStartRadio(currentTrack);
      }}
      onOpenArtist={(artistId, artistName) =>
        void openArtistDetail(artistId, artistName)}
      onOpenAlbum={(albumId, albumTitle, artistName) =>
        void openAlbumDetail(albumId, albumTitle, artistName)}
      onToggleLyrics={handleToggleLyrics}
      onOpenEq={() => (eqOpen = true)}
      onOpenNowPlaying={() => (nowPlayingOpen = true)}
      onCycleSpeed={handleCycleSpeed}
      onRetryStream={handleRetryStream}
      visualizerActive={!nowPlayingOpen}
      {nativeBars}
    />
  </div>
</div>

<div class="status-toast-slot">
  <div class="visually-hidden" role="status" aria-live="polite" aria-atomic="true">{toastAnnouncement}</div>
  {#if statusToast}
    <div
      class="status-toast"
      aria-hidden="true"
      transition:fly={{ y: 10, duration: prefersReducedMotion() ? 0 : 180 }}
    >
      {decodeRustMessage(statusToast)}
    </div>
  {/if}
</div>

<EqualizerModal
  open={eqOpen}
  {eqEnabled}
  {eqGains}
  {bassBoostDb}
  onClose={() => (eqOpen = false)}
  onToggleEnabled={handleEqEnabled}
  onBandChange={handleEqBandChange}
  onApplyPreset={handleEqPreset}
  onBassBoostChange={handleBassBoostChange}
  onReset={handleEqReset}
/>

<SettingsModal
  open={settingsOpen}
  initialSection={settingsInitialSection}
  {theme}
  {language}
  {loudnessEnabled}
  {loudnessDb}
  {recommendedGainDb}
  {audioQuality}
  {autoplayEnabled}
  {closeToTray}
  {discordRpcEnabled}
  {gpuCompositingStatus}
  {youtubeAuthStatus}
  {updateInfo}
  {updateChecking}
  {updateInstalling}
  {updateProgress}
  {updateCheckError}
  {updateInstallError}
  {updateInstallStatus}
  localFolderCount={localFolders.length}
  localTrackCount={localTracks.length}
  {localScanning}
  downloadedCount={downloadedTracks.length}
  {downloadedBytes}
  onClearAllDownloads={() =>
    void clearAllDownloads()
      .then(() => {
        downloadedTracks = [];
        showStatusToast(t('toast.downloadsCleared'));
      })
      .catch((err) => showActionError(formatErrorMessage(err, t('error.removeDownload'))))
  }
  {backupBusy}
  {backupStatus}
  {backupError}
  {lastBackupSummary}
  {importingPlaylist}
  {playlistImportSummary}
  {playlistImportError}
  {diagnostics}
  {diagnosticsLoading}
  {diagnosticsError}
  {recoveryStatus}
  {recoveryTesting}
  canTestRecovery={activeTrackKey !== null}
  e2eEnabled={E2E_ENABLED}
  onClose={() => {
    settingsOpen = false;
    settingsInitialSection = null;
  }}
  onThemeChange={handleThemeChange}
  onLanguageChange={handleLanguageChange}
  onLoudnessChange={handleLoudnessChange}
  onAudioQualityChange={handleAudioQualityChange}
  onAutoplayChange={handleAutoplayChange}
  onCloseToTrayChange={handleCloseToTrayChange}
  onDiscordRpcChange={(enabled) => {
    discordRpcEnabled = enabled;
    scheduleSaveSettings(true);
  }}
  onGpuCompositingChange={async (disable) => {
    try {
      gpuCompositingStatus = await setGpuCompositingSetting(disable);
      showStatusToast(
        gpuCompositingStatus.restartRequired
          ? t('toast.gpuRestartRequired')
          : t('toast.gpuUpdated'),
      );
    } catch (err) {
      showActionError(formatErrorMessage(err, t('error.saveGpu')));
    }
  }}
  onSaveYouTubeAuth={async (cookie, sapisid, authUser) => {
    youtubeAuthStatus = await saveYouTubeAuth(
      cookie,
      sapisid.trim() || null,
      authUser.trim() || null,
    );
    showStatusToast(t('toast.youtubeSaved'));
  }}
  onClearYouTubeAuth={async () => {
    youtubeAuthStatus = await clearYouTubeAuth();
    showStatusToast(t('toast.youtubeDisconnected'));
  }}
  onCheckUpdate={() => {
    updateChecking = true;
    updateCheckError = null;
    updateInstallError = null;
    updateInstallStatus = null;
    void checkDesktopUpdate()
      .then((info) => {
        updateInfo = info;
        if (info.updateAvailable) updateBannerDismissed = false;
      })
      .catch((err) => {
        updateCheckError = formatErrorMessage(
          err,
          t('settings.updates.checkError'),
        );
      })
      .finally(() => {
        updateChecking = false;
      });
  }}
  onInstallUpdate={handleInstallUpdate}
  onManageLocalFolders={() => handleNavigate('library', 'local')}
  onRescanLocalFolders={() => void handleRescanLocalFolders().catch(() => {})}
  onExportBackup={() => void handleExportBackup()}
  onImportBackup={(mode) => void handleImportBackup(mode)}
  onImportPlaylistFile={() => void handleImportPlaylistFile()}
  onOpenUrlImport={() => (urlImportOpen = true)}
  onRefreshDiagnostics={() => void refreshDiagnostics().catch(() => {})}
  onTrigger403Test={() => void handleTrigger403Test()}
/>

<PlaylistPickerModal
  open={pickerOpen && pickerTrack !== null}
  track={pickerTrack}
  {playlists}
  onClose={() => {
    pickerOpen = false;
    pickerTrack = null;
  }}
  onAddTrack={handleAddTrackToPlaylist}
  onCreateAndAdd={handleCreateAndAddTrack}
/>

<PlaylistUrlImportModal
  open={urlImportOpen}
  onClose={() => {
    if (!urlImportBusy) urlImportOpen = false;
  }}
  onInspectUrl={async (url) => {
    if (urlImportBusy) throw new Error(t('urlImport.errorAnalyze'));
    urlImportBusy = true;
    try {
      return await inspectPlaylistUrl(url);
    } finally {
      urlImportBusy = false;
    }
  }}
  onImportPreview={async (preview, customTitle) => {
    if (urlImportBusy) throw new Error(t('urlImport.errorImport'));
    urlImportBusy = true;
    try {
      const res = await importPlaylistFromPreview(preview, customTitle);
      await refreshLibrary();
      showStatusToast(
        t('toast.urlPlaylistImported', {
          title: res.title,
          matched: res.matchedCatalog,
          fallback: res.fallbackImported,
        }),
      );
      return res;
    } finally {
      urlImportBusy = false;
    }
  }}
  onOpenPlaylists={() => handleNavigate('library', 'playlists')}
/>

<NowPlayingModal
  open={nowPlayingOpen}
  {currentTrack}
  {isCurrentLiked}
  isCurrentDownloaded={currentTrack ? downloadedIdSet.has(currentTrack.id) : false}
  isCurrentDownloading={currentTrack ? downloadingIds.has(currentTrack.id) : false}
  {isPlaying}
  {loadingTrack}
  {currentTime}
  {duration}
  {playbackRate}
  {sleepTimer}
  {canPrev}
  {canNext}
  {shuffleEnabled}
  {repeatMode}
  {lyrics}
  {lyricsLoading}
  {activeLyricIndex}
  {eqEnabled}
  onClose={() => (nowPlayingOpen = false)}
  onTogglePlay={handleTogglePlay}
  onPrev={handlePrev}
  onNext={handleNext}
  onSeek={handleSeek}
  onToggleShuffle={handleToggleShuffle}
  onCycleRepeat={handleCycleRepeat}
  onPlaybackRateChange={handlePlaybackRateChange}
  onSetSleepTimerMinutes={handleSetSleepTimerMinutes}
  onSetSleepTimerEndOfTrack={handleSetSleepTimerEndOfTrack}
  onCancelSleepTimer={handleCancelSleepTimer}
  onToggleLikeCurrent={() => {
    if (currentTrack) void handleToggleLike(currentTrack);
  }}
  onDownloadCurrent={() => {
    if (currentTrack) void handleDownloadTrack(currentTrack);
  }}
  onRemoveDownloadCurrent={() => {
    if (currentTrack) void handleRemoveDownloadTrack(currentTrack.id);
  }}
  onOpenAddCurrentToPlaylist={() => {
    if (currentTrack) handleOpenAddToPlaylist(currentTrack);
  }}
  onOpenEq={() => (eqOpen = true)}
  onOpenArtist={(artistId, artistName) => {
    nowPlayingOpen = false;
    void openArtistDetail(artistId, artistName);
  }}
  onOpenAlbum={(albumId, albumTitle, artistName) => {
    nowPlayingOpen = false;
    void openAlbumDetail(albumId, albumTitle, artistName);
  }}
  {nativeBars}
/>

<CommandPaletteModal
  open={paletteOpen}
  commands={paletteCommands}
  {playlists}
  {savedAlbums}
  tracks={paletteTracks}
  onClose={() => (paletteOpen = false)}
  onSelect={handlePaletteSelect}
/>

<ShortcutsModal
  open={shortcutsOpen}
  onClose={() => (shortcutsOpen = false)}
/>

<style>
  .app-shell {
    display: grid;
    grid-template-columns: 236px minmax(0, 1fr);
    grid-template-rows: minmax(0, 1fr) auto;
    inline-size: 100%;
    block-size: 100dvh;
    overflow: hidden;
    background-color: var(--stave-bg);
    color: var(--stave-text-primary);
  }

  .workspace {
    position: relative;
    container-type: inline-size;
    container-name: workspace;
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: minmax(0, 1fr);
    min-block-size: 0;
    min-inline-size: 0;
    overflow: hidden;
  }

  .workspace.has-error {
    grid-template-rows: auto minmax(0, 1fr);
  }

  .workspace.with-rail {
    grid-template-columns: minmax(0, 1.35fr) minmax(280px, 340px);
  }

  .view-pane {
    container-type: inline-size;
    container-name: view;
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: minmax(0, 1fr);
    min-inline-size: 0;
    min-block-size: 0;
    overflow: hidden;
  }

  .rail-overlay-backdrop {
    display: none;
  }

  @media (max-width: 1000px) {
    .workspace.with-rail {
      grid-template-columns: minmax(0, 1fr);
    }

    .rail-overlay-backdrop {
      display: block;
      position: absolute;
      inset: 0;
      z-index: 15;
      background-color: rgb(0 0 0 / 0.45);
    }

    .workspace > :global(.queue-panel),
    .workspace > :global(.lyrics-panel) {
      position: absolute;
      inset-block: 0;
      inset-inline-end: 0;
      z-index: 20;
      inline-size: min(320px, calc(100% - 24px));
      box-shadow: -8px 0 28px rgb(0 0 0 / 0.35);
    }
  }

  .view-pane > :global(*) {
    animation: view-enter var(--stave-dur-fast) var(--stave-ease-out) backwards;
  }

  @keyframes view-enter {
    from {
      opacity: 0;
      transform: translateY(4px);
    }
    to {
      opacity: 1;
      transform: none;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .view-pane > :global(*) {
      animation: none;
    }
  }

  .top-banners {
    grid-column: 1 / -1;
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
  }

  .update-banner {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: var(--stave-space-2) var(--stave-space-4);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    border-block-end: 0.5px solid var(--stave-hairline-strong);
    border-inline-start: 3px solid var(--stave-accent);
    font-size: 13px;
    font-weight: 500;
  }

  .update-banner-error {
    border-block-end-color: var(--stave-destructive);
    border-inline-start-color: var(--stave-destructive);
  }

  .update-banner-text {
    min-inline-size: 0;
    font-weight: 600;
    overflow-wrap: anywhere;
  }

  .update-banner-actions {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    flex-shrink: 0;
  }

  .update-banner-link {
    block-size: 28px;
    padding: 0 var(--stave-space-3);
    border: 0.5px solid var(--stave-control-border);
    border-radius: var(--stave-radius-pill);
    background-color: transparent;
    color: var(--stave-text-primary);
    font-family: var(--stave-font-sans);
    font-size: 12px;
    font-weight: 600;
    cursor: pointer;
  }

  .update-banner-link:hover {
    background-color: var(--stave-surface);
  }

  .update-banner-cta {
    block-size: 28px;
    padding: 0 var(--stave-space-3);
    border: 0;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    font-family: var(--stave-font-sans);
    font-size: 12px;
    font-weight: 600;
    cursor: pointer;
  }

  .update-banner-cta:disabled {
    opacity: 0.6;
    cursor: default;
  }

  .update-banner-cta-link {
    display: inline-flex;
    align-items: center;
    text-decoration: none;
  }

  .visually-hidden:where(:not(:focus-within, :active)) {
    position: absolute !important;
    clip-path: inset(50%) !important;
    overflow: hidden !important;
    inline-size: 1px !important;
    block-size: 1px !important;
    margin: -1px !important;
    padding: 0 !important;
    border: 0 !important;
    white-space: nowrap !important;
  }

  .status-toast-slot {
    position: fixed;
    inset-block-end: 96px;
    inset-inline-start: 50%;
    transform: translateX(-50%);
    z-index: 40;
    pointer-events: none;
  }

  .status-toast {
    padding: var(--stave-space-2) var(--stave-space-4);
    border: 1px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    font-size: 13px;
    font-weight: 600;
    pointer-events: none;
  }

  .error-banner {
    grid-column: 1 / -1;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: var(--stave-space-2) var(--stave-space-4);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
    border-block-end: 1px solid var(--stave-destructive);
    border-inline-start: 3px solid var(--stave-destructive);
    font-size: 0.875rem;
    line-height: 1.4;
  }

  .error-banner-text {
    min-inline-size: 0;
    overflow-wrap: anywhere;
  }

  .error-banner-close {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
    inline-size: 28px;
    block-size: 28px;
    padding: 0;
    border: 1px solid var(--stave-control-border);
    border-radius: var(--stave-radius-thumb);
    background-color: transparent;
    color: var(--stave-text-primary);
    cursor: pointer;
  }

  .error-banner-close:hover {
    background-color: var(--stave-surface);
  }

  .player-slot {
    container-type: inline-size;
    container-name: player-slot;
    grid-column: 1 / -1;
    min-inline-size: 0;
    padding: 0 12px 12px 12px;
    background-color: var(--stave-bg);
  }
</style>
