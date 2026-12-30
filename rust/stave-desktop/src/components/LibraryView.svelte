<script lang="ts">
  import { tick } from 'svelte';
  import { flip } from 'svelte/animate';
  import { fade } from 'svelte/transition';
  import { formatDuration } from '../lib/audioMath';
  import { fmtDecimal, fmtNumber, getLocale, t } from '../lib/i18n/index.svelte';
  import { prefersReducedMotion } from '../lib/motion';
  import { sortTracks, type TrackSortKey } from '../lib/trackSort';

  const FLIP_MAX_ROWS = 80;
  import type {
    Album,
    Artist,
    DownloadedTrackEntry,
    LibraryTab,
    LocalFolder,
    LocalScanSummary,
    LocalTrackEntry,
    Playlist,
    PlaylistImportSummary,
    Track,
  } from '../lib/types';
  import LocalMusicView from './LocalMusicView.svelte';
  import PlayingBars from './PlayingBars.svelte';
  import TrackActionMenu from './TrackActionMenu.svelte';

  interface Props {
    activeTab: LibraryTab;
    likedTracks: Track[];
    likedIds: ReadonlySet<string>;
    playlists: Playlist[];
    savedAlbums: Album[];
    followedArtists?: Artist[];
    localFolders: LocalFolder[];
    localTracks: LocalTrackEntry[];
    downloadedTracks?: DownloadedTrackEntry[];
    downloadedIds?: ReadonlySet<string>;
    downloadingIds?: ReadonlySet<string>;
    activeTrackId: string | null;
    isPlaying: boolean;
    localScanning: boolean;
    localScanSummary: LocalScanSummary | null;
    localScanError: string | null;
    playlistImportSummary: PlaylistImportSummary | null;
    playlistImportError: string | null;
    importingPlaylist: boolean;
    onTabChange: (tab: LibraryTab) => void;
    onPlayTrack: (track: Track, queue: Track[]) => void;
    onPlayNext: (track: Track) => void;
    onAddToQueue: (track: Track) => void;
    onStartRadio: (track: Track) => void;
    onOpenArtist: (artistId: string | null, artistName: string) => void;
    onOpenAlbum: (albumId: string | null, albumTitle: string, artistName: string) => void;
    onOpenSavedAlbum: (album: Album) => void;
    onOpenFollowedArtist?: (artist: Artist) => void;
    onToggleLike: (track: Track) => void;
    onOpenAddToPlaylist: (track: Track) => void;
    onCreatePlaylist: (title: string, description: string) => Promise<Playlist>;
    onRenamePlaylist: (playlistId: string, title: string, description: string | null) => Promise<void>;
    onDeletePlaylist: (playlistId: string) => Promise<void>;
    onRemoveFromPlaylist: (playlistId: string, trackId: string) => Promise<void>;
    onReorderPlaylistTrack: (playlistId: string, trackId: string, toIndex: number) => Promise<void>;
    onImportPlaylistFile: () => void;
    onOpenUrlImport?: () => void;
    onAddLocalFolder: () => void;
    onRescanLocalFolders: () => void;
    onRemoveLocalFolder: (folderId: number) => void;
    onSetPlaylistCover?: (playlistId: string) => void;
    onClearPlaylistCover?: (playlistId: string) => void;
    onExportPlaylistM3u?: (playlistId: string, title: string) => void;
    onDownloadPlaylist?: (playlist: Playlist) => void;
    onDownloadTrack?: (track: Track) => void;
    onRemoveDownload?: (trackId: string) => void;
    onAddToParty?: (track: Track) => void;
  }

  let {
    activeTab,
    likedTracks,
    likedIds,
    playlists,
    savedAlbums,
    followedArtists = [],
    localFolders,
    localTracks,
    downloadedTracks = [],
    downloadedIds = new Set(),
    downloadingIds = new Set(),
    activeTrackId,
    isPlaying,
    localScanning,
    localScanSummary,
    localScanError,
    playlistImportSummary,
    playlistImportError,
    importingPlaylist,
    onTabChange,
    onPlayTrack,
    onPlayNext,
    onAddToQueue,
    onStartRadio,
    onOpenArtist,
    onOpenAlbum,
    onOpenSavedAlbum,
    onOpenFollowedArtist,
    onToggleLike,
    onOpenAddToPlaylist,
    onCreatePlaylist,
    onRenamePlaylist,
    onDeletePlaylist,
    onRemoveFromPlaylist,
    onReorderPlaylistTrack,
    onImportPlaylistFile,
    onOpenUrlImport,
    onAddLocalFolder,
    onRescanLocalFolders,
    onRemoveLocalFolder,
    onSetPlaylistCover,
    onClearPlaylistCover,
    onExportPlaylistM3u,
    onDownloadPlaylist,
    onDownloadTrack,
    onRemoveDownload,
    onAddToParty,
  }: Props = $props();

  const LIBRARY_TABS: readonly LibraryTab[] = ['likes', 'playlists', 'albums', 'artists', 'downloads', 'local'];

  const sortOptions = $derived<ReadonlyArray<{ value: TrackSortKey; label: string }>>([
    { value: 'default', label: t('sort.default') },
    { value: 'title', label: t('sort.title') },
    { value: 'artist', label: t('sort.artist') },
    { value: 'durationAsc', label: t('sort.durationAsc') },
    { value: 'durationDesc', label: t('sort.durationDesc') },
    { value: 'recent', label: t('sort.recent') },
  ]);

  let likesFilter = $state('');
  let likesSort: TrackSortKey = $state('default');
  let playlistFilter = $state('');
  let playlistSort: TrackSortKey = $state('default');
  let downloadsFilter = $state('');
  let downloadsSort: TrackSortKey = $state('default');
  let draggedPlaylistTrackId: string | null = $state(null);
  let dragOverPlaylistTrackId: string | null = $state(null);
  let dragOverEdge: 'top' | 'bottom' = $state('top');
  let selectedPlaylistId: string | null = $state(null);
  let brokenImages: Record<string, boolean> = $state({});
  let actionError: string | null = $state(null);
  let dialogError: string | null = $state(null);
  let busy = $state(false);
  let tabRefs: Partial<Record<LibraryTab, HTMLButtonElement>> = $state({});
  let tabsEl: HTMLDivElement | undefined = $state();
  let tabIndicatorReady = $state(false);
  let tabIndicatorVisible = $state(false);
  let tabIndicatorX = $state(0);
  let tabIndicatorY = $state(0);
  let tabIndicatorW = $state(64);

  function measureTabIndicator(): void {
    const host = tabsEl;
    const target = tabRefs[activeTab];
    if (!host || !target) {
      tabIndicatorVisible = false;
      return;
    }
    const hostRect = host.getBoundingClientRect();
    const targetRect = target.getBoundingClientRect();
    tabIndicatorX = Math.round(targetRect.left - hostRect.left);
    tabIndicatorY = Math.round(targetRect.bottom - hostRect.top - 2);
    tabIndicatorW = Math.max(16, Math.round(targetRect.width));
    tabIndicatorVisible = true;
    if (!tabIndicatorReady) {
      requestAnimationFrame(() => {
        tabIndicatorReady = true;
      });
    }
  }

  $effect(() => {
    void activeTab;
    measureTabIndicator();
  });

  $effect(() => {
    const host = tabsEl;
    if (!host || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(() => measureTabIndicator());
    ro.observe(host);
    return () => ro.disconnect();
  });

  function handleTabKeyDown(event: KeyboardEvent, current: LibraryTab): void {
    const idx = LIBRARY_TABS.indexOf(current);
    let targetIdx = -1;
    if (event.key === 'ArrowRight') {
      targetIdx = (idx + 1) % LIBRARY_TABS.length;
    } else if (event.key === 'ArrowLeft') {
      targetIdx = (idx - 1 + LIBRARY_TABS.length) % LIBRARY_TABS.length;
    } else if (event.key === 'Home') {
      targetIdx = 0;
    } else if (event.key === 'End') {
      targetIdx = LIBRARY_TABS.length - 1;
    }
    if (targetIdx < 0) return;
    event.preventDefault();
    const nextTab = LIBRARY_TABS[targetIdx];
    onTabChange(nextTab);
    tabRefs[nextTab]?.focus();
  }

  function playlistCoverSrc(pl: Playlist): string {
    if (pl.customCoverUrl && pl.customCoverUrl.trim().length > 0) {
      return pl.customCoverUrl;
    }
    if (pl.coverUrl && pl.coverUrl.trim().length > 0) {
      return pl.coverUrl;
    }
    const firstWithCover = pl.tracks.find((t) => Boolean(t.coverUrl));
    return firstWithCover?.coverUrl ?? '';
  }

  function playlistCoverKey(pl: Playlist, src: string): string {
    return `pl::${pl.id}::${src}`;
  }

  // Create playlist dialog
  let createDialogEl: HTMLDialogElement | undefined = $state();
  let createTitleInputEl: HTMLInputElement | undefined = $state();
  let createOpen = $state(false);
  let createTitle = $state('');
  let createDesc = $state('');
  let createPointerOutside = false;

  // Rename playlist dialog
  let renameDialogEl: HTMLDialogElement | undefined = $state();
  let renameTitleInputEl: HTMLInputElement | undefined = $state();
  let renameOpen = $state(false);
  let renameTitle = $state('');
  let renameDesc = $state('');
  let renamePointerOutside = false;

  // Delete confirm dialog
  let deleteDialogEl: HTMLDialogElement | undefined = $state();
  let deleteCancelBtnEl: HTMLButtonElement | undefined = $state();
  let deleteOpen = $state(false);
  let deletePointerOutside = false;

  const dialogAttrs = $derived({
    closedby: busy ? 'none' : 'any',
  } as Record<string, unknown>);

  const filteredLikes = $derived.by(() => {
    const q = likesFilter.trim().toLowerCase();
    const base = !q
      ? likedTracks
      : likedTracks.filter(
          (t) =>
            t.title.toLowerCase().includes(q) ||
            t.artist.toLowerCase().includes(q) ||
            t.album.toLowerCase().includes(q),
        );
    return sortTracks(base, likesSort, getLocale());
  });

  const INITIAL_LIKES_CHUNK = 32;
  const LIKES_CHUNK_STEP = 40;
  let likesRenderLimit = $state(INITIAL_LIKES_CHUNK);
  const renderedLikes = $derived(filteredLikes.slice(0, likesRenderLimit));

  $effect(() => {
    if (activeTab !== 'likes') {
      likesRenderLimit = INITIAL_LIKES_CHUNK;
      return;
    }
    const total = filteredLikes.length;
    likesRenderLimit = INITIAL_LIKES_CHUNK;
    if (total <= INITIAL_LIKES_CHUNK) return;
    let rafId = 0;
    const step = () => {
      if (likesRenderLimit < total) {
        likesRenderLimit = Math.min(total, likesRenderLimit + LIKES_CHUNK_STEP);
        if (likesRenderLimit < total) {
          rafId = requestAnimationFrame(step);
        }
      }
    };
    rafId = requestAnimationFrame(step);
    return () => cancelAnimationFrame(rafId);
  });

  const filteredDownloads = $derived.by(() => {
    const q = downloadsFilter.trim().toLowerCase();
    const base = !q
      ? downloadedTracks
      : downloadedTracks.filter(
          (d) =>
            d.track.title.toLowerCase().includes(q) ||
            d.track.artist.toLowerCase().includes(q) ||
            d.track.album.toLowerCase().includes(q),
        );
    if (downloadsSort === 'default') return base;
    const order = sortTracks(base.map((d) => d.track), downloadsSort, getLocale());
    const byId = new Map(base.map((d) => [d.trackId, d]));
    return order.map((t) => byId.get(t.id)!).filter(Boolean);
  });

  const playlistFilterActive = $derived(playlistFilter.trim().length > 0);
  const playlistReorderDisabled = $derived(playlistFilterActive || playlistSort !== 'default');
  const filteredPlaylistTracks = $derived.by(() => {
    const pl = selectedPlaylist;
    if (!pl) return [] as Track[];
    const q = playlistFilter.trim().toLowerCase();
    const base = !q
      ? pl.tracks
      : pl.tracks.filter(
          (t) =>
            t.title.toLowerCase().includes(q) ||
            t.artist.toLowerCase().includes(q) ||
            t.album.toLowerCase().includes(q),
        );
    return sortTracks(base, playlistSort, getLocale());
  });
  const playlistFlipEnabled = $derived(filteredPlaylistTracks.length <= FLIP_MAX_ROWS);

  const selectedPlaylist = $derived.by(() => {
    if (!selectedPlaylistId) return null;
    return playlists.find((p) => p.id === selectedPlaylistId) ?? null;
  });
  const selectedPlaylistCover = $derived(
    selectedPlaylist ? playlistCoverSrc(selectedPlaylist) : '',
  );
  const playlistCards = $derived(
    playlists.map((playlist) => ({
      playlist,
      cover: playlistCoverSrc(playlist),
    })),
  );

  $effect(() => {
    if (selectedPlaylistId && !selectedPlaylist) {
      selectedPlaylistId = null;
    }
  });

  $effect(() => {
    const el = createDialogEl;
    if (!el) return;
    if (createOpen && !el.open) {
      el.showModal();
      void tick().then(() => createTitleInputEl?.focus());
    }
    if (!createOpen && el.open) el.close();
  });

  $effect(() => {
    const el = renameDialogEl;
    if (!el) return;
    if (renameOpen && !el.open) {
      el.showModal();
      void tick().then(() => {
        renameTitleInputEl?.focus();
        renameTitleInputEl?.select();
      });
    }
    if (!renameOpen && el.open) el.close();
  });

  $effect(() => {
    const el = deleteDialogEl;
    if (!el) return;
    if (deleteOpen && !el.open) {
      el.showModal();
      void tick().then(() => deleteCancelBtnEl?.focus());
    }
    if (!deleteOpen && el.open) el.close();
  });

  function isPointInsideRect(rect: DOMRect, x: number, y: number): boolean {
    return (
      rect.top <= y &&
      y <= rect.top + rect.height &&
      rect.left <= x &&
      x <= rect.left + rect.width
    );
  }

  function onDialogPointerDown(
    event: PointerEvent,
    el: HTMLDialogElement | undefined,
    setFlag: (val: boolean) => void,
  ): void {
    if (busy) {
      setFlag(false);
      return;
    }
    if (!el || 'closedBy' in HTMLDialogElement.prototype) return;
    if (event.target !== el) {
      setFlag(false);
      return;
    }
    setFlag(!isPointInsideRect(el.getBoundingClientRect(), event.clientX, event.clientY));
  }

  function onDialogPointerUp(
    event: PointerEvent,
    el: HTMLDialogElement | undefined,
    flag: boolean,
    setFlag: (val: boolean) => void,
  ): void {
    if (busy) {
      setFlag(false);
      return;
    }
    if (!el || 'closedBy' in HTMLDialogElement.prototype) return;
    if (
      flag &&
      event.target === el &&
      !isPointInsideRect(el.getBoundingClientRect(), event.clientX, event.clientY)
    ) {
      el.close();
    }
    setFlag(false);
  }

  function openCreateDialog(): void {
    createTitle = '';
    createDesc = '';
    dialogError = null;
    createOpen = true;
  }

  function openRenameDialog(): void {
    if (!selectedPlaylist) return;
    renameTitle = selectedPlaylist.title;
    renameDesc = selectedPlaylist.description;
    dialogError = null;
    renameOpen = true;
  }

  function openDeleteDialog(): void {
    if (!selectedPlaylist) return;
    dialogError = null;
    deleteOpen = true;
  }

  async function submitCreatePlaylist(event: Event): Promise<void> {
    event.preventDefault();
    const title = createTitle.trim();
    if (!title || busy) return;
    busy = true;
    dialogError = null;
    try {
      const created = await onCreatePlaylist(title, createDesc.trim());
      createOpen = false;
      selectedPlaylistId = created.id;
    } catch (err) {
      dialogError = err instanceof Error ? err.message : t('library.errorCreatePlaylist');
    } finally {
      busy = false;
    }
  }

  async function submitRenamePlaylist(event: Event): Promise<void> {
    event.preventDefault();
    const pl = selectedPlaylist;
    const title = renameTitle.trim();
    if (!pl || !title || busy) return;
    busy = true;
    dialogError = null;
    try {
      await onRenamePlaylist(pl.id, title, renameDesc.trim());
      renameOpen = false;
    } catch (err) {
      dialogError = err instanceof Error ? err.message : t('library.errorRenamePlaylist');
    } finally {
      busy = false;
    }
  }

  async function confirmDeletePlaylist(): Promise<void> {
    const pl = selectedPlaylist;
    if (!pl || busy) return;
    busy = true;
    dialogError = null;
    try {
      await onDeletePlaylist(pl.id);
      deleteOpen = false;
      selectedPlaylistId = null;
    } catch (err) {
      dialogError = err instanceof Error ? err.message : t('library.errorDeletePlaylist');
    } finally {
      busy = false;
    }
  }

  async function handleMoveTrackById(playlist: Playlist, trackId: string, delta: number): Promise<void> {
    if (busy || playlistReorderDisabled) return;
    const index = playlist.tracks.findIndex((t) => t.id === trackId);
    if (index < 0) return;
    const targetIndex = index + delta;
    if (targetIndex < 0 || targetIndex >= playlist.tracks.length) return;
    busy = true;
    actionError = null;
    try {
      await onReorderPlaylistTrack(playlist.id, trackId, targetIndex);
    } catch (err) {
      actionError = err instanceof Error ? err.message : t('library.errorReorderTrack');
    } finally {
      busy = false;
    }
  }

  async function handleDropPlaylistTrack(
    playlist: Playlist,
    fromId: string,
    toId: string,
    edge: 'top' | 'bottom' = 'top',
  ): Promise<void> {
    if (busy || playlistReorderDisabled || fromId === toId) return;
    const fromIndex = playlist.tracks.findIndex((t) => t.id === fromId);
    const rawTarget = playlist.tracks.findIndex((t) => t.id === toId);
    if (fromIndex < 0 || rawTarget < 0) return;
    const targetIndex =
      edge === 'top'
        ? rawTarget
        : Math.min(playlist.tracks.length - 1, fromIndex < rawTarget ? rawTarget : rawTarget + 1);
    if (targetIndex === fromIndex) return;
    busy = true;
    actionError = null;
    try {
      await onReorderPlaylistTrack(playlist.id, fromId, targetIndex);
    } catch (err) {
      actionError = err instanceof Error ? err.message : t('library.errorReorderTrack');
    } finally {
      busy = false;
    }
  }

  async function handleRemoveTrack(playlist: Playlist, trackId: string): Promise<void> {
    if (busy) return;
    busy = true;
    actionError = null;
    try {
      await onRemoveFromPlaylist(playlist.id, trackId);
    } catch (err) {
      actionError = err instanceof Error ? err.message : t('library.errorRemoveTrack');
    } finally {
      busy = false;
    }
  }

  function imgKey(scope: string, track: Track): string {
    return `${scope}::${track.id}::${track.coverUrl}`;
  }

  function monogram(title: string): string {
    const trimmed = title.trim();
    return trimmed.length > 0 ? trimmed.charAt(0).toUpperCase() : 'P';
  }
</script>

<section class="library-view" aria-label={t('sidebar.library')}>
  <header class="view-header">
    <h1 class="view-title">{t('sidebar.library')}</h1>
    <div bind:this={tabsEl} class="tabs" role="tablist" aria-label={t('sidebar.librarySectionsAria')}>
      <span
        class={['tab-active-indicator', tabIndicatorVisible && 'visible', tabIndicatorReady && 'animate']}
        style:transform="translate({tabIndicatorX}px, {tabIndicatorY}px) scaleX({tabIndicatorW / 100})"
        aria-hidden="true"
      ></span>
      <button
        bind:this={tabRefs.likes}
        id="library-tab-likes"
        type="button"
        role="tab"
        tabindex={activeTab === 'likes' ? 0 : -1}
        class={['tab-btn', activeTab === 'likes' && 'active']}
        aria-selected={activeTab === 'likes'}
        onclick={() => onTabChange('likes')}
        onkeydown={(e) => handleTabKeyDown(e, 'likes')}
      >
        {t('sidebar.liked')}
        <span class="tab-count">{likedTracks.length}</span>
      </button>
      <button
        bind:this={tabRefs.playlists}
        id="library-tab-playlists"
        type="button"
        role="tab"
        tabindex={activeTab === 'playlists' ? 0 : -1}
        class={['tab-btn', activeTab === 'playlists' && 'active']}
        aria-selected={activeTab === 'playlists'}
        onclick={() => onTabChange('playlists')}
        onkeydown={(e) => handleTabKeyDown(e, 'playlists')}
      >
        {t('sidebar.playlists')}
        <span class="tab-count">{playlists.length}</span>
      </button>
      <button
        bind:this={tabRefs.albums}
        id="library-tab-albums"
        type="button"
        role="tab"
        tabindex={activeTab === 'albums' ? 0 : -1}
        class={['tab-btn', activeTab === 'albums' && 'active']}
        aria-selected={activeTab === 'albums'}
        onclick={() => onTabChange('albums')}
        onkeydown={(e) => handleTabKeyDown(e, 'albums')}
      >
        {t('sidebar.albums')}
        <span class="tab-count">{savedAlbums.length}</span>
      </button>

      <button
        bind:this={tabRefs.artists}
        id="library-tab-artists"
        type="button"
        role="tab"
        tabindex={activeTab === 'artists' ? 0 : -1}
        class={['tab-btn', activeTab === 'artists' && 'active']}
        aria-selected={activeTab === 'artists'}
        onclick={() => onTabChange('artists')}
        onkeydown={(e) => handleTabKeyDown(e, 'artists')}
      >
        {t('sidebar.artists')}
        <span class="tab-count">{followedArtists.length}</span>
      </button>
      <button
        bind:this={tabRefs.downloads}
        id="library-tab-downloads"
        type="button"
        role="tab"
        tabindex={activeTab === 'downloads' ? 0 : -1}
        class={['tab-btn', activeTab === 'downloads' && 'active']}
        aria-selected={activeTab === 'downloads'}
        onclick={() => onTabChange('downloads')}
        onkeydown={(e) => handleTabKeyDown(e, 'downloads')}
      >
        {t('sidebar.downloads')}
        <span class="tab-count">{downloadedTracks.length}</span>
      </button>

      <button
        bind:this={tabRefs.local}
        id="library-tab-local"
        type="button"
        role="tab"
        tabindex={activeTab === 'local' ? 0 : -1}
        class={['tab-btn', activeTab === 'local' && 'active']}
        aria-selected={activeTab === 'local'}
        onclick={() => onTabChange('local')}
        onkeydown={(e) => handleTabKeyDown(e, 'local')}
      >
        {t('sidebar.onThisDevice')}
        <span class="tab-count">{localTracks.length}</span>
      </button>
    </div>
  </header>

  <div class="library-content">
    {#if actionError}
      <p class="error-banner" role="alert">{actionError}</p>
    {/if}

    {#key activeTab}
    <div class="tab-panel" role="tabpanel" aria-labelledby={"library-tab-" + activeTab}>
    {#if activeTab === 'likes'}
      <div class="section-toolbar">
        <label class="filter-wrap">
          <span class="visually-hidden">{t('library.filterLikesLabel')}</span>
          <input
            type="search"
            class="filter-input"
            placeholder={t('library.filterLikesPlaceholder')}
            bind:value={likesFilter}
            autocomplete="off"
          />
        </label>
        <div class="toolbar-actions">
          <select class="sort-select" bind:value={likesSort} aria-label={t('library.sortLikesAria')}>
            {#each sortOptions as opt (opt.value)}
              <option value={opt.value}>{opt.label}</option>
            {/each}
          </select>
          {#if filteredLikes.length > 0}
            <button
              type="button"
              class="primary-btn"
              onclick={() => onPlayTrack(filteredLikes[0], filteredLikes)}
            >
              {t('library.playAll')}
            </button>
          {/if}
        </div>
      </div>

      {#if likedTracks.length === 0}
        <div class="empty-box">
          <p class="empty-title">{t('library.likedEmptyTitle')}</p>
          <p class="empty-sub">{t('library.likedEmptySub')}</p>
        </div>
      {:else if filteredLikes.length === 0}
        <div class="empty-box">
          <p class="empty-title">{t('library.noFilterResults', { query: likesFilter })}</p>
          <button type="button" class="secondary-btn" onclick={() => (likesFilter = '')}>
            {t('library.clearFilter')}
          </button>
        </div>
      {:else}
        <ul class="track-list" aria-label={t('library.likedTracksAria')}>
          {#each renderedLikes as track, index (track.id)}
            <li class={['track-row-wrap', track.id === activeTrackId && 'active', track.id === activeTrackId && isPlaying && 'playing']}>
              <button
                type="button"
                class="track-play-trigger"
                tabindex="-1"
                aria-hidden="true"
                onclick={() => onPlayTrack(track, filteredLikes)}
              >
                <span class="track-index" aria-hidden="true">
                  {index + 1}
                </span>
                <span class="track-thumb">
                  {#if track.coverUrl && !brokenImages[imgKey('likes', track)]}
                    <img
                      src={track.coverUrl}
                      alt=""
                      loading="lazy"
                      decoding="async"
                      onerror={() => (brokenImages[imgKey('likes', track)] = true)}
                    />
                  {:else}
                    <span class="thumb-fallback" aria-hidden="true">
                      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
                        <path d="M9 18V5l12-2v13" />
                        <circle cx="6" cy="18" r="3" />
                        <circle cx="18" cy="16" r="3" />
                      </svg>
                    </span>
                  {/if}
                  <span class="thumb-play-overlay" aria-hidden="true">
                    {#if track.id === activeTrackId && isPlaying}
                      <PlayingBars playing={true} color="#ffffff" size={12} />
                    {:else}
                      <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor">
                        <path d="M7 5.2v13.6L19 12 7 5.2z" />
                      </svg>
                    {/if}
                  </span>
                </span>
              </button>
              <div class="track-info">
                <button
                  type="button"
                  class="track-title-btn"
                  aria-label={t('queue.playTrackAria', { title: track.title, artist: track.artist })}
                  onclick={() => onPlayTrack(track, filteredLikes)}
                >
                  {track.title}
                </button>
                <div class="track-meta-links">
                  <button
                    type="button"
                    class="meta-link"
                    onclick={() => onOpenArtist(track.artistId, track.artist)}
                  >
                    {track.artist}
                  </button>
                  {#if track.album}
                    <span class="sep" aria-hidden="true">·</span>
                    <button
                      type="button"
                      class="meta-link"
                      onclick={() => onOpenAlbum(track.albumId, track.album, track.artist)}
                    >
                      {track.album}
                    </button>
                  {/if}
                </div>
              </div>
              <span class="track-duration">{formatDuration(track.durationSeconds)}</span>
              <TrackActionMenu
                {track}
                liked={true}
                isDownloaded={downloadedIds.has(track.id)}
                isDownloading={downloadingIds.has(track.id)}
                {onPlayNext}
                {onAddToQueue}
                {onStartRadio}
                {onToggleLike}
                {onOpenAddToPlaylist}
                {onAddToParty}
                {onDownloadTrack}
                onRemoveDownload={onRemoveDownload ? (t) => onRemoveDownload(t.id) : undefined}
                {onOpenArtist}
                {onOpenAlbum}
              />
            </li>
          {/each}
        </ul>
      {/if}
    {:else if activeTab === 'playlists'}
      {#if playlistImportError}
        <p class="error-banner" role="alert">{playlistImportError}</p>
      {/if}
      {#if playlistImportSummary}
        <div class="summary-banner" role="status" aria-live="polite">
          <span class="summary-title">{t('settings.backup.playlistImportedPrefix', { title: playlistImportSummary.title })}</span>
          <span class="num">{t('common.parsedItems', { count: playlistImportSummary.totalParsed })}</span>
          <span class="sep">·</span>
          <span class="num">{t('common.catalogMatched', { count: playlistImportSummary.matchedCatalog })}</span>
          <span class="sep">·</span>
          <span class="num">{t('common.fallbackItems', { count: playlistImportSummary.fallbackImported })}</span>
          {#if playlistImportSummary.totalParsed - (playlistImportSummary.matchedCatalog + playlistImportSummary.fallbackImported) > 0}
            <span class="sep">·</span>
            <span class="num">{t('common.notImportedItems', { count: Math.max(0, playlistImportSummary.totalParsed - playlistImportSummary.matchedCatalog - playlistImportSummary.fallbackImported) })}</span>
          {/if}
        </div>
      {/if}

      {#if selectedPlaylist}
        <div class="detail-header">
          <button
            type="button"
            class="secondary-btn"
            onclick={() => (selectedPlaylistId = null)}
          >
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M15 18 9 12l6-6" />
            </svg>
            <span>{t('library.allPlaylists')}</span>
          </button>

          <div class="detail-actions">
            {#if selectedPlaylist.tracks.length > 0}
              <button
                type="button"
                class="primary-btn"
                onclick={() => onPlayTrack(selectedPlaylist.tracks[0], selectedPlaylist.tracks)}
              >
                <svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <path d="M7 5.2v13.6L19 12 7 5.2z" />
                </svg>
                <span>{t('library.playAll')}</span>
              </button>
            {/if}
            <button type="button" class="secondary-btn" onclick={openRenameDialog}>
              {t('common.rename')}
            </button>
            {#if onSetPlaylistCover}
              <button
                type="button"
                class="secondary-btn"
                onclick={() => onSetPlaylistCover(selectedPlaylist.id)}
              >
                {t('library.cover')}
              </button>
            {/if}
            {#if onClearPlaylistCover && selectedPlaylist.customCoverUrl}
              <button
                type="button"
                class="secondary-btn"
                onclick={() => onClearPlaylistCover(selectedPlaylist.id)}
              >
                {t('library.removeCover')}
              </button>
            {/if}
            {#if onExportPlaylistM3u}
              <button
                type="button"
                class="secondary-btn"
                onclick={() => onExportPlaylistM3u(selectedPlaylist.id, selectedPlaylist.title)}
              >
                {t('library.exportM3u')}
              </button>
            {/if}
            {#if onDownloadPlaylist && selectedPlaylist.tracks.length > 0}
              <button
                type="button"
                class="secondary-btn"
                onclick={() => onDownloadPlaylist(selectedPlaylist)}
              >
                {t('library.downloadAll')}
              </button>
            {/if}
            <button type="button" class="destructive-btn" onclick={openDeleteDialog}>
              {t('common.delete')}
            </button>
          </div>
        </div>

        <div class="detail-meta-row">
          <span class="detail-cover">
            {#if selectedPlaylistCover && !brokenImages[playlistCoverKey(selectedPlaylist, selectedPlaylistCover)]}
              <img
                src={selectedPlaylistCover}
                alt=""
                loading="lazy"
                decoding="async"
                onerror={() =>
                  (brokenImages[playlistCoverKey(selectedPlaylist, selectedPlaylistCover)] = true)}
              />
            {:else}
              <span class="pl-monogram pl-monogram-sm" aria-hidden="true">
                {monogram(selectedPlaylist.title)}
              </span>
            {/if}
          </span>
          <div class="detail-meta">
            <h2 class="detail-title">{selectedPlaylist.title}</h2>
            {#if selectedPlaylist.description}
              <p class="detail-desc">{selectedPlaylist.description}</p>
            {/if}
            <p class="detail-count">
              <span class="num">{t('common.tracks', { count: selectedPlaylist.tracks.length })}</span>
            </p>
          </div>
        </div>

        {#if selectedPlaylist.tracks.length === 0}
          <div class="empty-box">
            <p class="empty-title">{t('library.playlistEmptyTitle')}</p>
            <p class="empty-sub">{t('library.playlistEmptySub')}</p>
          </div>
        {:else}
          <div class="section-toolbar">
            <label class="filter-wrap">
              <span class="visually-hidden">{t('library.filterPlaylistLabel')}</span>
              <input
                type="search"
                class="filter-input"
                placeholder={t('library.filterPlaylistPlaceholder')}
                bind:value={playlistFilter}
              />
            </label>
            <select class="sort-select" bind:value={playlistSort} aria-label={t('library.sortPlaylistAria')}>
              {#each sortOptions as opt (opt.value)}
                <option value={opt.value}>{opt.label}</option>
              {/each}
            </select>
          </div>
          {#if playlistReorderDisabled}
            <p class="reorder-hint" id="playlist-reorder-hint">{t('library.reorderDisabledTitle')}</p>
          {/if}
          <ul class="track-list" aria-label={t('library.playlistTracksAria', { title: selectedPlaylist.title })}>
            {#each filteredPlaylistTracks as track, index (track.id)}
              <li
                animate:flip={{ duration: playlistFlipEnabled && !prefersReducedMotion() ? 180 : 0 }}
                out:fade={{ duration: playlistFlipEnabled && !prefersReducedMotion() ? 120 : 0 }}
                class={[
                  'track-row-wrap',
                  playlistFlipEnabled && 'flip-active',
                  track.id === activeTrackId && 'active',
                  track.id === activeTrackId && isPlaying && 'playing',
                  draggedPlaylistTrackId === track.id && 'dragging',
                  dragOverPlaylistTrackId === track.id && draggedPlaylistTrackId !== track.id && (dragOverEdge === 'top' ? 'drag-over-top' : 'drag-over-bottom'),
                ]}
                draggable={!playlistReorderDisabled}
                ondragstart={(e) => {
                  if (playlistReorderDisabled) return;
                  draggedPlaylistTrackId = track.id;
                  e.dataTransfer?.setData('text/plain', track.id);
                  if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
                }}
                ondragover={(e) => {
                  if (playlistReorderDisabled || !draggedPlaylistTrackId) return;
                  e.preventDefault();
                  const rect = (e.currentTarget as HTMLElement).getBoundingClientRect();
                  dragOverEdge = e.clientY >= rect.top + rect.height / 2 ? 'bottom' : 'top';
                  dragOverPlaylistTrackId = track.id;
                  if (e.dataTransfer) e.dataTransfer.dropEffect = 'move';
                }}
                ondragleave={() => {
                  if (dragOverPlaylistTrackId === track.id) dragOverPlaylistTrackId = null;
                }}
                ondrop={(e) => {
                  e.preventDefault();
                  const fromId = draggedPlaylistTrackId;
                  const edge = dragOverEdge;
                  draggedPlaylistTrackId = null;
                  dragOverPlaylistTrackId = null;
                  if (fromId && selectedPlaylist) {
                    void handleDropPlaylistTrack(selectedPlaylist, fromId, track.id, edge);
                  }
                }}
                ondragend={() => {
                  draggedPlaylistTrackId = null;
                  dragOverPlaylistTrackId = null;
                }}
              >
                <button
                  type="button"
                  class="track-play-trigger"
                  tabindex="-1"
                  aria-hidden="true"
                  onclick={() => onPlayTrack(track, selectedPlaylist.tracks)}
                >
                  <span class="track-index" aria-hidden="true">
                    {index + 1}
                  </span>
                  <span class="track-thumb">
                    {#if track.coverUrl && !brokenImages[imgKey(selectedPlaylist.id, track)]}
                      <img
                        src={track.coverUrl}
                        alt=""
                        loading="lazy"
                        decoding="async"
                        onerror={() => (brokenImages[imgKey(selectedPlaylist.id, track)] = true)}
                      />
                    {:else}
                      <span class="thumb-fallback" aria-hidden="true">
                        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
                          <path d="M9 18V5l12-2v13" />
                          <circle cx="6" cy="18" r="3" />
                          <circle cx="18" cy="16" r="3" />
                        </svg>
                      </span>
                    {/if}
                    <span class="thumb-play-overlay" aria-hidden="true">
                      {#if track.id === activeTrackId && isPlaying}
                        <PlayingBars playing={true} color="#ffffff" size={12} />
                      {:else}
                        <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor">
                          <path d="M7 5.2v13.6L19 12 7 5.2z" />
                        </svg>
                      {/if}
                    </span>
                  </span>
                </button>
                <div class="track-info">
                  <button
                    type="button"
                    class="track-title-btn"
                    aria-label={t('queue.playTrackAria', { title: track.title, artist: track.artist })}
                    onclick={() => onPlayTrack(track, selectedPlaylist.tracks)}
                  >
                    {track.title}
                  </button>
                  <div class="track-meta-links">
                    <button
                      type="button"
                      class="meta-link"
                      onclick={() => onOpenArtist(track.artistId, track.artist)}
                    >
                      {track.artist}
                    </button>
                    {#if track.album}
                      <span class="sep" aria-hidden="true">·</span>
                      <button
                        type="button"
                        class="meta-link"
                        onclick={() => onOpenAlbum(track.albumId, track.album, track.artist)}
                      >
                        {track.album}
                      </button>
                    {/if}
                  </div>
                </div>
                <span class="track-duration">{formatDuration(track.durationSeconds)}</span>
                <div class="track-actions">
                  <button
                    type="button"
                    class="icon-action"
                    aria-label={t('trackMenu.playNextTrackAria', { title: track.title })}
                    title={t('trackMenu.playNext')}
                    onclick={() => onPlayNext(track)}
                  >
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <path d="M3 6h12M3 12h8M3 18h12" />
                      <path d="m16 9 4 3-4 3V9Z" />
                    </svg>
                  </button>
                  <button
                    type="button"
                    class="icon-action"
                    aria-label={t('trackMenu.addToQueueTrackAria', { title: track.title })}
                    title={t('trackMenu.addToQueue')}
                    onclick={() => onAddToQueue(track)}
                  >
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <path d="M3 6h14M3 12h14M3 18h8" />
                      <path d="M18 15v6M15 18h6" />
                    </svg>
                  </button>
                  <button
                    type="button"
                    class="icon-action"
                    disabled={busy || playlistReorderDisabled || index === 0}
                    aria-label={t('queue.moveTrackUpAria', { title: track.title })}
                    aria-describedby={playlistReorderDisabled ? 'playlist-reorder-hint' : undefined}
                    title={playlistReorderDisabled ? undefined : t('queue.moveUp')}
                    onclick={() => void handleMoveTrackById(selectedPlaylist, track.id, -1)}
                  >
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <path d="m18 15-6-6-6 6" />
                    </svg>
                  </button>
                  <button
                    type="button"
                    class="icon-action"
                    disabled={busy || playlistReorderDisabled || index === selectedPlaylist.tracks.length - 1}
                    aria-label={t('queue.moveTrackDownAria', { title: track.title })}
                    aria-describedby={playlistReorderDisabled ? 'playlist-reorder-hint' : undefined}
                    title={playlistReorderDisabled ? undefined : t('queue.moveDown')}
                    onclick={() => void handleMoveTrackById(selectedPlaylist, track.id, 1)}
                  >
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <path d="m6 9 6 6 6-6" />
                    </svg>
                  </button>
                  <button
                    type="button"
                    class={['icon-action', 'like-action', likedIds.has(track.id) && 'liked']}
                    aria-pressed={likedIds.has(track.id)}
                    aria-label={likedIds.has(track.id) ? t('trackMenu.unlikeTrackAria', { title: track.title }) : t('trackMenu.likeTrackAria', { title: track.title })}
                    title={likedIds.has(track.id) ? t('player.removeFromLiked') : t('player.addToLiked')}
                    onclick={() => onToggleLike(track)}
                  >
                    <svg width="15" height="15" viewBox="0 0 24 24" fill={likedIds.has(track.id) ? 'currentColor' : 'none'} stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <path d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z" />
                    </svg>
                  </button>
                  {#if !track.id.startsWith('local_') && (onDownloadTrack || onRemoveDownload)}
                    <button
                      type="button"
                      class={['icon-action', 'download-action', downloadedIds.has(track.id) && 'liked']}
                      disabled={downloadingIds.has(track.id)}
                      aria-label={downloadedIds.has(track.id) ? t('library.removeTrackDownloadAria', { title: track.title }) : t('trackMenu.downloadTrackAria', { title: track.title })}
                      title={downloadingIds.has(track.id) ? t('player.downloadingEllipsis') : downloadedIds.has(track.id) ? t('player.downloadedRemoveTitle') : t('trackMenu.downloadOffline')}
                      onclick={() => {
                        if (downloadedIds.has(track.id) && onRemoveDownload) {
                          onRemoveDownload(track.id);
                        } else if (!downloadedIds.has(track.id) && onDownloadTrack) {
                          onDownloadTrack(track);
                        }
                      }}
                    >
                      {#if downloadedIds.has(track.id)}
                        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                          <circle cx="12" cy="12" r="9" />
                          <path d="m8.5 12.2 2.3 2.3 4.7-4.8" />
                        </svg>
                      {:else}
                        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                          <path d="M12 3v12" />
                          <path d="m7 10 5 5 5-5" />
                          <path d="M5 20h14" />
                        </svg>
                      {/if}
                    </button>
                  {/if}
                  <button
                    type="button"
                    class="icon-action remove-icon"
                    disabled={busy}
                    aria-label={t('library.removeTrackFromPlaylistAria', { title: track.title })}
                    title={t('library.removeTrackFromPlaylistTitle')}
                    onclick={() => void handleRemoveTrack(selectedPlaylist, track.id)}
                  >
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" aria-hidden="true">
                      <path d="M18 6 6 18M6 6l12 12" />
                    </svg>
                  </button>
                </div>
              </li>
            {/each}
          </ul>
        {/if}
      {:else}
        <div class="section-toolbar">
          <h2 class="sub-heading">{t('library.yourPlaylists')}</h2>
          <div class="toolbar-actions">
            {#if onOpenUrlImport}
              <button
                type="button"
                class="secondary-btn"
                onclick={onOpenUrlImport}
              >
                {t('library.importFromUrl')}
              </button>
            {/if}
            <button
              type="button"
              class="secondary-btn"
              onclick={onImportPlaylistFile}
              disabled={importingPlaylist}
            >
              {importingPlaylist ? t('settings.backup.importing') : t('library.importFile')}
            </button>
            <button type="button" class="primary-btn" onclick={openCreateDialog}>
              {t('library.newPlaylist')}
            </button>
          </div>
        </div>

        {#if playlists.length === 0}
          <div class="empty-box">
            <p class="empty-title">{t('library.noPlaylistsTitle')}</p>
            <p class="empty-sub">{t('library.noPlaylistsSub')}</p>
            <div class="toolbar-actions">
              {#if onOpenUrlImport}
                <button type="button" class="secondary-btn" onclick={onOpenUrlImport}>
                  {t('library.importFromUrl')}
                </button>
              {/if}
              <button type="button" class="primary-btn" onclick={openCreateDialog}>
                {t('library.newPlaylist')}
              </button>
            </div>
          </div>
        {:else}
          <div class="playlist-grid">
            {#each playlistCards as card (card.playlist.id)}
              <button
                type="button"
                class="playlist-card"
                onclick={() => (selectedPlaylistId = card.playlist.id)}
              >
                <span class="pl-cover">
                  {#if card.cover && !brokenImages[playlistCoverKey(card.playlist, card.cover)]}
                    <img
                      src={card.cover}
                      alt=""
                      loading="lazy"
                      decoding="async"
                      onerror={() => (brokenImages[playlistCoverKey(card.playlist, card.cover)] = true)}
                    />
                  {:else}
                    <span class="pl-monogram" aria-hidden="true">{monogram(card.playlist.title)}</span>
                  {/if}
                </span>
                <span class="pl-card-title">{card.playlist.title}</span>
                <span class="pl-card-meta">
                  <span class="num">{t('common.tracks', { count: card.playlist.trackCount })}</span>
                  {#if card.playlist.description}
                    · {card.playlist.description}
                  {/if}
                </span>
              </button>
            {/each}
          </div>
        {/if}
      {/if}
    {:else if activeTab === 'albums'}
      <div class="section-toolbar">
        <h2 class="sub-heading">{t('library.savedAlbums')}</h2>
      </div>
      {#if savedAlbums.length === 0}
        <div class="empty-box">
          <p class="empty-title">{t('library.noAlbumsTitle')}</p>
          <p class="empty-sub">{t('library.noAlbumsSub')}</p>
        </div>
      {:else}
        <div class="playlist-grid" aria-label={t('library.savedAlbums')}>
          {#each savedAlbums as album (album.id)}
            <button
              type="button"
              class="playlist-card"
              onclick={() => onOpenSavedAlbum(album)}
            >
              <span class="pl-cover">
                {#if album.coverUrl && !brokenImages[`alb::${album.id}::${album.coverUrl}`]}
                  <img
                    src={album.coverUrl}
                    alt=""
                    loading="lazy"
                    decoding="async"
                    onerror={() => (brokenImages[`alb::${album.id}::${album.coverUrl}`] = true)}
                  />
                {:else}
                  <span class="pl-monogram" aria-hidden="true">
                    <svg width="28" height="28" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
                      <circle cx="12" cy="12" r="9" />
                      <circle cx="12" cy="12" r="2.5" />
                    </svg>
                  </span>
                {/if}
              </span>
              <span class="pl-card-title">{album.title}</span>
              <span class="pl-card-meta">
                {album.artist}{#if album.releaseYear} · {album.releaseYear}{/if}
              </span>
            </button>
          {/each}
        </div>
      {/if}
    {:else if activeTab === 'artists'}
      {#if followedArtists.length === 0}
        <div class="empty-box">
          <p class="empty-title">{t('library.noArtistsTitle')}</p>
          <p class="empty-sub">{t('library.noArtistsSub')}</p>
        </div>
      {:else}
        <div class="playlist-grid">
          {#each followedArtists as artist (artist.id)}
            <button
              type="button"
              class="playlist-card"
              onclick={() => onOpenFollowedArtist?.(artist)}
            >
              <span class="pl-cover artist-round-cover">
                {#if artist.imageUrl && !brokenImages[`f_art::${artist.id}::${artist.imageUrl}`]}
                  <img
                    src={artist.imageUrl}
                    alt=""
                    loading="lazy"
                    decoding="async"
                    onerror={() => (brokenImages[`f_art::${artist.id}::${artist.imageUrl}`] = true)}
                  />
                {:else}
                  <span class="pl-monogram" aria-hidden="true">{monogram(artist.name)}</span>
                {/if}
              </span>
              <span class="pl-card-title">{artist.name}</span>
              <span class="pl-card-meta">
                {#if artist.monthlyListeners}
                  {artist.monthlyListeners}
                {:else if artist.fanCount > 0}
                  <span class="num">{t('search.fans', { count: artist.fanCount, formatted: fmtNumber(artist.fanCount) })}</span>
                {:else}
                  {t('library.followedArtist')}
                {/if}
              </span>
            </button>
          {/each}
        </div>
      {/if}
    {:else if activeTab === 'downloads'}
      <div class="section-toolbar">
        <label class="filter-wrap">
          <span class="visually-hidden">{t('library.filterDownloadsLabel')}</span>
          <input
            type="search"
            class="filter-input"
            placeholder={t('library.filterDownloadsPlaceholder')}
            bind:value={downloadsFilter}
            autocomplete="off"
          />
        </label>
        <div class="toolbar-actions">
          <select class="sort-select" bind:value={downloadsSort} aria-label={t('library.sortDownloadsAria')}>
            {#each sortOptions as opt (opt.value)}
              <option value={opt.value}>{opt.label}</option>
            {/each}
          </select>
          {#if filteredDownloads.length > 0}
            <button
              type="button"
              class="primary-btn"
              onclick={() =>
                onPlayTrack(
                  filteredDownloads[0].track,
                  filteredDownloads.map((d) => d.track),
                )}
            >
              {t('library.playAll')}
            </button>
          {/if}
        </div>
      </div>

      {#if downloadedTracks.length === 0}
        <div class="empty-box">
          <p class="empty-title">{t('library.noDownloadsTitle')}</p>
          <p class="empty-sub">{t('library.noDownloadsSub')}</p>
        </div>
      {:else if filteredDownloads.length === 0}
        <div class="empty-box">
          <p class="empty-title">{t('library.noFilterResults', { query: downloadsFilter })}</p>
          <button type="button" class="secondary-btn" onclick={() => (downloadsFilter = '')}>
            {t('library.clearFilter')}
          </button>
        </div>
      {:else}
        <ul class="track-list" aria-label={t('library.downloadedTracksAria')}>
          {#each filteredDownloads as entry, index (entry.trackId)}
            <li class={['track-row-wrap', entry.track.id === activeTrackId && 'active', entry.track.id === activeTrackId && isPlaying && 'playing']}>
              <button
                type="button"
                class="track-play-trigger"
                tabindex="-1"
                aria-hidden="true"
                onclick={() =>
                  onPlayTrack(
                    entry.track,
                    filteredDownloads.map((d) => d.track),
                  )}
              >
                <span class="track-index" aria-hidden="true">{index + 1}</span>
                <span class="track-thumb">
                  {#if entry.track.coverUrl && !brokenImages[imgKey('downloads', entry.track)]}
                    <img
                      src={entry.track.coverUrl}
                      alt=""
                      loading="lazy"
                      decoding="async"
                      onerror={() => (brokenImages[imgKey('downloads', entry.track)] = true)}
                    />
                  {:else}
                    <span class="thumb-fallback" aria-hidden="true">
                      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
                        <path d="M9 18V5l12-2v13" />
                        <circle cx="6" cy="18" r="3" />
                        <circle cx="18" cy="16" r="3" />
                      </svg>
                    </span>
                  {/if}
                  <span class="thumb-play-overlay" aria-hidden="true">
                    {#if entry.track.id === activeTrackId && isPlaying}
                      <PlayingBars playing={true} color="#ffffff" size={12} />
                    {:else}
                      <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor">
                        <path d="M7 5.2v13.6L19 12 7 5.2z" />
                      </svg>
                    {/if}
                  </span>
                </span>
              </button>
              <div class="track-info">
                <button
                  type="button"
                  class="track-title-btn"
                  aria-label={t('queue.playTrackAria', { title: entry.track.title, artist: entry.track.artist })}
                  onclick={() =>
                    onPlayTrack(
                      entry.track,
                      filteredDownloads.map((d) => d.track),
                    )}
                >
                  {entry.track.title}
                </button>
                <div class="track-meta-links">
                  <button
                    type="button"
                    class="meta-link"
                    onclick={() => onOpenArtist(entry.track.artistId, entry.track.artist)}
                  >
                    {entry.track.artist}
                  </button>
                  <span class="sep" aria-hidden="true">·</span>
                  <span class="num">{fmtDecimal(entry.bytes / (1024 * 1024), 1)} MiB</span>
                </div>
              </div>
              <span class="track-duration">{formatDuration(entry.track.durationSeconds)}</span>
              <TrackActionMenu
                track={entry.track}
                liked={likedIds.has(entry.track.id)}
                isDownloaded={true}
                isDownloading={downloadingIds.has(entry.track.id)}
                {onPlayNext}
                {onAddToQueue}
                {onStartRadio}
                {onToggleLike}
                {onOpenAddToPlaylist}
                {onAddToParty}
                onRemoveDownload={onRemoveDownload ? (t) => onRemoveDownload(t.id) : undefined}
                {onOpenArtist}
                {onOpenAlbum}
              />
            </li>
          {/each}
        </ul>
      {/if}
    {:else}
      <LocalMusicView
        folders={localFolders}
        entries={localTracks}
        {likedIds}
        {activeTrackId}
        {isPlaying}
        scanning={localScanning}
        lastScanSummary={localScanSummary}
        scanError={localScanError}
        onAddFolder={onAddLocalFolder}
        onRescan={onRescanLocalFolders}
        onRemoveFolder={onRemoveLocalFolder}
        {onPlayTrack}
        {onPlayNext}
        {onAddToQueue}
        {onStartRadio}
        {onOpenArtist}
        {onOpenAlbum}
        {onToggleLike}
        {onOpenAddToPlaylist}
        {onAddToParty}
      />
    {/if}
    </div>
    {/key}
  </div>
</section>

<!-- Create Playlist Dialog -->
<dialog
  bind:this={createDialogEl}
  class="stave-dialog"
  aria-labelledby="create-pl-title"
  oncancel={(e) => {
    if (busy) e.preventDefault();
  }}
  onclose={() => {
    if (createOpen) createOpen = false;
    dialogError = null;
  }}
  onpointerdown={(e) => onDialogPointerDown(e, createDialogEl, (v) => (createPointerOutside = v))}
  onpointerup={(e) =>
    onDialogPointerUp(e, createDialogEl, createPointerOutside, (v) => (createPointerOutside = v))}
  {...dialogAttrs}
>
  <form class="dialog-inner" onsubmit={submitCreatePlaylist}>
    <header class="dialog-header">
      <h2 id="create-pl-title" class="dialog-title">{t('library.createDialogTitle')}</h2>
      <button
        type="button"
        class="icon-btn"
        disabled={busy}
        onclick={() => {
          if (!busy) createDialogEl?.close();
        }}
        aria-label={t('library.createDialogCloseAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>
    {#if dialogError}
      <p class="error-banner" role="alert">{dialogError}</p>
    {/if}
    <label class="field">
      <span class="field-label">{t('playlistPicker.fieldTitle')}</span>
      <input
        bind:this={createTitleInputEl}
        type="text"
        class="text-input"
        placeholder={t('library.createTitlePlaceholder')}
        bind:value={createTitle}
        disabled={busy}
        required
        maxlength="100"
      />
    </label>
    <label class="field">
      <span class="field-label">{t('playlistPicker.fieldDescription')}</span>
      <input
        type="text"
        class="text-input"
        placeholder={t('playlistPicker.descPlaceholder')}
        bind:value={createDesc}
        disabled={busy}
        maxlength="240"
      />
    </label>
    <footer class="dialog-footer">
      <button
        type="button"
        class="secondary-btn"
        disabled={busy}
        onclick={() => {
          if (!busy) createDialogEl?.close();
        }}
      >
        {t('common.cancel')}
      </button>
      <button type="submit" class="primary-btn" disabled={busy || !createTitle.trim()}>
        {t('library.createPlaylistBtn')}
      </button>
    </footer>
  </form>
</dialog>

<!-- Rename Playlist Dialog -->
<dialog
  bind:this={renameDialogEl}
  class="stave-dialog"
  aria-labelledby="rename-pl-title"
  oncancel={(e) => {
    if (busy) e.preventDefault();
  }}
  onclose={() => {
    if (renameOpen) renameOpen = false;
    dialogError = null;
  }}
  onpointerdown={(e) => onDialogPointerDown(e, renameDialogEl, (v) => (renamePointerOutside = v))}
  onpointerup={(e) =>
    onDialogPointerUp(e, renameDialogEl, renamePointerOutside, (v) => (renamePointerOutside = v))}
  {...dialogAttrs}
>
  <form class="dialog-inner" onsubmit={submitRenamePlaylist}>
    <header class="dialog-header">
      <h2 id="rename-pl-title" class="dialog-title">{t('library.renameDialogTitle')}</h2>
      <button
        type="button"
        class="icon-btn"
        disabled={busy}
        onclick={() => {
          if (!busy) renameDialogEl?.close();
        }}
        aria-label={t('library.renameDialogCloseAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>
    {#if dialogError}
      <p class="error-banner" role="alert">{dialogError}</p>
    {/if}
    <label class="field">
      <span class="field-label">{t('playlistPicker.fieldTitle')}</span>
      <input
        bind:this={renameTitleInputEl}
        type="text"
        class="text-input"
        bind:value={renameTitle}
        disabled={busy}
        required
        maxlength="100"
      />
    </label>
    <label class="field">
      <span class="field-label">{t('library.fieldDescription')}</span>
      <input
        type="text"
        class="text-input"
        bind:value={renameDesc}
        disabled={busy}
        maxlength="240"
      />
    </label>
    <footer class="dialog-footer">
      <button
        type="button"
        class="secondary-btn"
        disabled={busy}
        onclick={() => {
          if (!busy) renameDialogEl?.close();
        }}
      >
        {t('common.cancel')}
      </button>
      <button type="submit" class="primary-btn" disabled={busy || !renameTitle.trim()}>
        {t('common.save')}
      </button>
    </footer>
  </form>
</dialog>

<!-- Delete Confirm Dialog -->
<dialog
  bind:this={deleteDialogEl}
  class="stave-dialog"
  role="alertdialog"
  aria-labelledby="delete-pl-title"
  aria-describedby="delete-pl-copy"
  oncancel={(e) => {
    if (busy) e.preventDefault();
  }}
  onclose={() => {
    if (deleteOpen) deleteOpen = false;
    dialogError = null;
  }}
  onpointerdown={(e) => onDialogPointerDown(e, deleteDialogEl, (v) => (deletePointerOutside = v))}
  onpointerup={(e) =>
    onDialogPointerUp(e, deleteDialogEl, deletePointerOutside, (v) => (deletePointerOutside = v))}
  {...dialogAttrs}
>
  <div class="dialog-inner">
    <header class="dialog-header">
      <h2 id="delete-pl-title" class="dialog-title">{t('library.deleteDialogTitle')}</h2>
      <button
        type="button"
        class="icon-btn"
        disabled={busy}
        onclick={() => {
          if (!busy) deleteDialogEl?.close();
        }}
        aria-label={t('library.deleteDialogCloseAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>
    {#if dialogError}
      <p class="error-banner" role="alert">{dialogError}</p>
    {/if}
    <p id="delete-pl-copy" class="confirm-copy">
      {t('library.deleteDialogCopy', { title: selectedPlaylist?.title ?? '' })}
    </p>
    <footer class="dialog-footer">
      <button
        bind:this={deleteCancelBtnEl}
        type="button"
        class="secondary-btn"
        disabled={busy}
        onclick={() => {
          if (!busy) deleteDialogEl?.close();
        }}
      >
        {t('common.cancel')}
      </button>
      <button
        type="button"
        class="destructive-solid-btn"
        disabled={busy}
        onclick={() => void confirmDeletePlaylist()}
      >
        {t('library.deletePlaylistBtn')}
      </button>
    </footer>
  </div>
</dialog>

<style>
  .library-view {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    min-block-size: 0;
    background-color: var(--stave-bg);
  }

  .view-header {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
    padding: var(--stave-space-5) var(--stave-space-6) 0;
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
    flex-shrink: 0;
  }

  .view-title {
    margin: 0;
    font-size: var(--stave-text-2xl);
    font-weight: 700;
    letter-spacing: -0.025em;
    color: var(--stave-text-hero);
  }

  .tabs {
    position: relative;
    display: flex;
    align-items: center;
    gap: var(--stave-space-4);
    border-block-end: 0.5px solid var(--stave-hairline);
    flex-wrap: wrap;
  }

  .tab-active-indicator {
    position: absolute;
    inset-block-start: 0;
    inset-inline-start: 0;
    inline-size: 100px;
    block-size: 2px;
    background-color: var(--stave-accent);
    transform-origin: left center;
    pointer-events: none;
    opacity: 0;
  }

  .tab-active-indicator.visible {
    opacity: 1;
  }

  .tab-active-indicator.animate {
    transition: transform var(--stave-dur-normal) var(--stave-ease-standard), opacity var(--stave-dur-fast) var(--stave-ease-out);
  }

  .tab-btn {
    position: relative;
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    padding: 8px 2px 10px;
    border: 0;
    background-color: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-base);
    font-weight: 600;
    cursor: pointer;
    transition: color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .tab-btn:hover {
    color: var(--stave-text-primary);
  }

  .tab-btn.active {
    color: var(--stave-text-hero);
  }

  .tab-panel {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
    min-inline-size: 0;
    animation: tab-panel-enter var(--stave-dur-fast) var(--stave-ease-out) both;
  }

  @keyframes tab-panel-enter {
    from {
      opacity: 0;
      transform: translateY(4px);
    }
    to {
      opacity: 1;
      transform: translateY(0);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .tab-active-indicator.animate,
    .tab-btn {
      transition: none;
    }

    .tab-panel {
      animation: none;
    }
  }

  @media (forced-colors: active) {
    .tab-active-indicator {
      display: none;
    }

    .tab-btn.active::after {
      content: '';
      position: absolute;
      inset-inline: 0;
      inset-block-end: 0;
      border-block-end: 2px solid Highlight;
    }
  }

  .tab-count {
    font-size: var(--stave-text-xs);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  .library-content {
    flex: 1;
    min-block-size: 0;
    overflow-y: auto;
    padding: var(--stave-space-4) var(--stave-space-6) var(--stave-space-6);
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
  }

  .library-content > :global(*) {
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
  }

  .section-toolbar,
  .detail-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    flex-wrap: wrap;
  }

  .toolbar-actions,
  .detail-actions {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    flex-wrap: wrap;
  }

  .sub-heading {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .filter-wrap {
    flex: 1;
    max-inline-size: 320px;
  }

  .filter-input {
    inline-size: 100%;
    block-size: 38px;
    padding-inline: var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface);
    color: var(--stave-text-hero);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-base);
    transition: border-color var(--stave-dur-fast) ease-out;
  }

  .filter-input:hover {
    border-color: var(--stave-control-border);
  }

  .filter-input::placeholder {
    color: var(--stave-text-tertiary);
  }

  .primary-btn,
  .secondary-btn,
  .destructive-btn,
  .destructive-solid-btn {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    padding: 7px var(--stave-space-4);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
  }

  .primary-btn {
    border: 1px solid var(--stave-accent);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .primary-btn:disabled,
  .secondary-btn:disabled,
  .destructive-solid-btn:disabled {
    border-color: var(--stave-disabled-bg);
    background-color: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .secondary-btn {
    border: 0.5px solid var(--stave-hairline-strong);
    background: transparent;
    color: var(--stave-text-primary);
    transition: background-color var(--stave-dur-fast) ease-out, border-color var(--stave-dur-fast) ease-out;
  }

  .secondary-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
  }

  .destructive-btn {
    border: 1px solid var(--stave-destructive);
    background: transparent;
    color: var(--stave-destructive);
  }

  .destructive-btn:hover {
    background-color: var(--stave-destructive);
    color: var(--stave-on-destructive);
  }

  .destructive-solid-btn {
    border: 1px solid var(--stave-destructive);
    background-color: var(--stave-destructive);
    color: var(--stave-on-destructive);
  }

  .error-banner {
    margin: 0;
    padding: var(--stave-space-2) var(--stave-space-3);
    border: 1px solid var(--stave-destructive);
    border-radius: var(--stave-radius-card);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-destructive);
    background-color: var(--stave-surface);
    overflow-wrap: anywhere;
  }

  .summary-banner {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: var(--stave-space-1-5);
    padding: var(--stave-space-2) var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface);
    font-size: var(--stave-text-sm);
    color: var(--stave-text-primary);
  }

  .summary-title {
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .sep {
    color: var(--stave-text-tertiary);
  }

  .detail-meta-row {
    display: flex;
    align-items: flex-end;
    gap: var(--stave-space-5);
    padding-block-end: var(--stave-space-4);
    border-block-end: 0.5px solid var(--stave-hairline);
  }

  .detail-cover {
    inline-size: 132px;
    block-size: 132px;
    border-radius: var(--stave-radius-hero);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline-strong);
    box-shadow: var(--stave-shadow-raised);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }

  .detail-cover img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
  }

  .detail-meta {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-inline-size: 0;
  }

  .detail-title {
    margin: 0;
    font-size: 24px;
    font-weight: 700;
    letter-spacing: -0.02em;
    color: var(--stave-text-hero);
  }

  .detail-desc {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .detail-count {
    margin: 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-tertiary);
  }

  .playlist-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(168px, 1fr));
    gap: var(--stave-space-5) var(--stave-space-4);
  }

  .playlist-card {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: var(--stave-space-1-5);
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-primary);
    text-align: start;
    cursor: pointer;
    min-inline-size: 0;
    content-visibility: auto;
    contain-intrinsic-size: auto 220px;
  }

  .pl-cover {
    inline-size: 100%;
    aspect-ratio: 1;
    border-radius: var(--stave-radius-card);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline);
    box-shadow: var(--stave-shadow-card);
    display: flex;
    align-items: center;
    justify-content: center;
  }

  .pl-cover img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
    transition: transform var(--stave-dur-slow) ease-out;
  }

  @media (prefers-reduced-motion: no-preference) {
    .playlist-card:hover .pl-cover img {
      transform: scale(1.03);
    }
  }

  .pl-monogram {
    font-size: 32px;
    font-weight: 700;
    color: var(--stave-text-secondary);
  }

  .pl-monogram-sm {
    font-size: 24px;
  }

  .pl-card-title {
    inline-size: 100%;
    font-size: var(--stave-text-md);
    font-weight: 700;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .pl-card-meta {
    inline-size: 100%;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .track-list {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
    gap: 0;
  }

  .track-row-wrap {
    position: relative;
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    padding: 7px 10px;
    border-radius: var(--stave-radius-mini-thumb);
    border-block-end: 0.5px solid var(--stave-hairline);
    min-inline-size: 0;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out);
    content-visibility: auto;
    contain-intrinsic-size: auto 56px;
  }

  .track-row-wrap.flip-active {
    content-visibility: visible;
  }

  .track-row-wrap:hover {
    background-color: var(--stave-surface);
    border-block-end-color: transparent;
  }

  .track-row-wrap.active {
    background-color: var(--stave-surface);
    border-block-end-color: transparent;
  }

  .track-row-wrap:last-child {
    border-block-end-color: transparent;
  }

  .track-play-trigger {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-primary);
    cursor: pointer;
    flex-shrink: 0;
  }

  .track-title-btn {
    max-inline-size: 100%;
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-primary);
    font-size: var(--stave-text-md);
    font-weight: 600;
    text-align: start;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    cursor: pointer;
  }

  .track-title-btn:hover {
    color: var(--stave-text-hero);
    text-decoration: underline;
  }

  .track-meta-links {
    display: flex;
    align-items: center;
    gap: 5px;
    max-inline-size: 100%;
    min-inline-size: 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .meta-link {
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    text-align: start;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    cursor: pointer;
  }

  .meta-link:hover {
    color: var(--stave-text-hero);
    text-decoration: underline;
  }

  .track-index {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-size: var(--stave-text-sm);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
  }

  .track-row-wrap.active .track-index {
    color: var(--stave-accent);
  }



  .track-thumb {
    position: relative;
    inline-size: 42px;
    block-size: 42px;
    border-radius: var(--stave-radius-thumb);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }

  .thumb-play-overlay {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    background-color: var(--stave-scrim);
    color: var(--stave-on-artwork);
    opacity: 0;
    transition: opacity var(--stave-dur-micro) ease-out;
  }

  .track-row-wrap:hover .thumb-play-overlay,
  .track-row-wrap:focus-within .thumb-play-overlay,
  .track-row-wrap.playing .thumb-play-overlay {
    opacity: 1;
  }

  .track-thumb img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
  }

  .thumb-fallback {
    display: inline-flex;
    color: var(--stave-text-tertiary);
  }

  .track-info {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    min-inline-size: 0;
    gap: var(--stave-space-0-5);
  }

  .track-title {
    font-size: var(--stave-text-md);
    font-weight: 600;
    color: var(--stave-text-primary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .track-row-wrap.active .track-title-btn {
    color: var(--stave-text-hero);
    font-weight: 700;
  }

  .track-meta {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .track-duration {
    font-size: var(--stave-text-sm);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
    margin-inline-start: auto;
    flex-shrink: 0;
  }

  .reorder-hint {
    margin: 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .track-actions {
    display: flex;
    align-items: center;
    gap: var(--stave-space-0-5);
    flex-shrink: 0;
    opacity: 1;
  }

  .icon-action {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 32px;
    block-size: 32px;
    padding: 0;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    cursor: pointer;
    transition: opacity var(--stave-dur-micro) var(--stave-ease-out), background-color var(--stave-dur-micro) var(--stave-ease-out), color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .icon-action:not(.like-action):not(.download-action) {
    opacity: 0;
  }

  .icon-action.like-action,
  .icon-action.download-action {
    opacity: 0.45;
  }

  .icon-action.like-action.liked,
  .icon-action.download-action.liked,
  .track-row-wrap:hover .icon-action,
  .track-row-wrap:focus-within .icon-action {
    opacity: 1;
  }

  @media (hover: none) {
    .icon-action {
      opacity: 1;
    }
  }

  .icon-action:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .icon-action:disabled {
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .icon-action.liked {
    color: var(--stave-accent);
  }

  .icon-action.remove-icon:hover:not(:disabled) {
    color: var(--stave-destructive);
  }

  .empty-box {
    display: flex;
    flex-direction: column;
    align-items: center;
    text-align: center;
    gap: var(--stave-space-2);
    padding: var(--stave-space-6);
    border: 0.5px solid var(--stave-hairline);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface-low);
  }

  .empty-title {
    margin: 0;
    font-size: 15px;
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .empty-sub {
    margin: 0;
    max-inline-size: 420px;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  /* Dialogs */
  .stave-dialog {
    inline-size: min(440px, calc(100vw - 32px));
    padding: 0;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-dialog);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
  }

  .stave-dialog::backdrop {
    background-color: color-mix(in srgb, var(--stave-bg) 82%, transparent);
  }

  .dialog-inner {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
    padding: var(--stave-space-5);
  }

  .dialog-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
  }

  .dialog-title {
    margin: 0;
    font-size: 18px;
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .icon-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 32px;
    block-size: 32px;
    padding: 0;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    cursor: pointer;
  }

  .icon-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .field {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .field-label {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-secondary);
  }

  .text-input {
    inline-size: 100%;
    block-size: 38px;
    padding-inline: var(--stave-space-3);
    border: 1px solid var(--stave-control-border);
    border-radius: var(--stave-radius-thumb);
    background-color: var(--stave-surface-low);
    color: var(--stave-text-hero);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-base);
  }

  .confirm-copy {
    margin: 0;
    font-size: var(--stave-text-base);
    line-height: 1.5;
    color: var(--stave-text-secondary);
  }

  .dialog-footer {
    display: flex;
    justify-content: flex-end;
    gap: var(--stave-space-2);
    padding-block-start: var(--stave-space-2);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .num {
    font-variant-numeric: tabular-nums;
  }

  .artist-round-cover {
    border-radius: var(--stave-radius-pill);
  }

  .sort-select {
    block-size: 36px;
    padding-inline: var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
  }

  .track-row-wrap[draggable='true'] {
    cursor: grab;
  }

  .track-row-wrap.dragging {
    opacity: 0.45;
  }

  .track-row-wrap.drag-over-top::before,
  .track-row-wrap.drag-over-bottom::after {
    content: '';
    position: absolute;
    inset-inline: 8px;
    block-size: 2px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    pointer-events: none;
    z-index: 2;
  }

  .track-row-wrap.drag-over-top::before {
    inset-block-start: -1px;
  }

  .track-row-wrap.drag-over-bottom::after {
    inset-block-end: -1px;
  }

  .visually-hidden {
    position: absolute;
    inline-size: 1px;
    block-size: 1px;
    padding: 0;
    margin: -1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
    border: 0;
  }
</style>
