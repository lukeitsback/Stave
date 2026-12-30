<script lang="ts">
  import { formatDuration } from '../lib/audioMath';
  import { fmtNumber, t } from '../lib/i18n/index.svelte';
  import type { Album, Artist, CatalogSearchResult, GenreId, Track } from '../lib/types';
  import PlayingBars from './PlayingBars.svelte';
  import TrackActionMenu from './TrackActionMenu.svelte';

  type SearchTab = 'tracks' | 'albums' | 'artists';

  interface Props {
    query: string;
    results: CatalogSearchResult;
    loading: boolean;
    error: string | null;
    hasSearched: boolean;
    activeTrackId: string | null;
    isPlaying: boolean;
    likedIds: ReadonlySet<string>;
    downloadedIds?: ReadonlySet<string>;
    downloadingIds?: ReadonlySet<string>;
    drilldownAlbum: Album | null;
    drilldownArtist: Artist | null;
    drilldownTracks: Track[];
    drilldownLoading: boolean;
    drilldownError: string | null;
    recentSearches?: string[];
    onRemoveRecentSearch?: (query: string) => void;
    onClearRecentSearches?: () => void;
    onQueryChange: (value: string) => void;
    onSearchImmediate: (value: string) => void;
    onPlayTrack: (track: Track, queue: Track[]) => void;
    onPlayNext: (track: Track) => void;
    onAddToQueue: (track: Track) => void;
    onStartRadio: (track: Track) => void;
    onOpenArtist: (artistId: string | null, artistName: string) => void;
    onOpenAlbum: (albumId: string | null, albumTitle: string, artistName: string) => void;
    onToggleLike: (track: Track) => void;
    onOpenAddToPlaylist: (track: Track) => void;
    onDownloadTrack?: (track: Track) => void;
    onRemoveDownload?: (track: Track) => void;
    onAddToParty?: (track: Track) => void;
    onSelectAlbum: (album: Album) => void;
    onSelectArtist: (artist: Artist) => void;
    onSelectGenre: (genreId: GenreId) => void;
    onBackFromDrilldown: () => void;
  }

  let {
    query,
    results,
    loading,
    error,
    hasSearched,
    activeTrackId,
    isPlaying,
    likedIds,
    downloadedIds = new Set(),
    downloadingIds = new Set(),
    drilldownAlbum,
    drilldownArtist,
    drilldownTracks,
    drilldownLoading,
    drilldownError,
    recentSearches = [],
    onRemoveRecentSearch,
    onClearRecentSearches,
    onQueryChange,
    onSearchImmediate,
    onPlayTrack,
    onPlayNext,
    onAddToQueue,
    onStartRadio,
    onOpenArtist,
    onOpenAlbum,
    onToggleLike,
    onOpenAddToPlaylist,
    onDownloadTrack,
    onRemoveDownload,
    onAddToParty,
    onSelectAlbum,
    onSelectArtist,
    onSelectGenre,
    onBackFromDrilldown,
  }: Props = $props();

  const SEARCH_TABS: readonly SearchTab[] = ['tracks', 'albums', 'artists'];
  const GENRE_IDS: readonly GenreId[] = [
    'pop',
    'hip_hop',
    'italian',
    'electronic',
    'rock',
    'rnb',
    'indie',
    'jazz',
    'classical',
    'metal',
    'latin',
    'soul_funk',
  ];
  const BROWSE_GENRES = $derived(
    GENRE_IDS.map((id) => ({
      id,
      label: t(`genre.${id}.label`),
      subtitle: t(`genre.${id}.subtitle`),
    })),
  );

  let activeTab: SearchTab = $state('tracks');
  let searchInputEl: HTMLInputElement | undefined = $state();
  let tabRefs: Partial<Record<SearchTab, HTMLButtonElement>> = $state({});
  let debounceTimer: ReturnType<typeof setTimeout> | undefined;
  let brokenImages: Record<string, boolean> = $state({});

  export function focusSearchInput(): void {
    searchInputEl?.focus();
    searchInputEl?.select();
  }

  function handleTabKeyDown(event: KeyboardEvent, current: SearchTab): void {
    const idx = SEARCH_TABS.indexOf(current);
    let targetIdx = -1;
    if (event.key === 'ArrowRight') {
      targetIdx = (idx + 1) % SEARCH_TABS.length;
    } else if (event.key === 'ArrowLeft') {
      targetIdx = (idx - 1 + SEARCH_TABS.length) % SEARCH_TABS.length;
    } else if (event.key === 'Home') {
      targetIdx = 0;
    } else if (event.key === 'End') {
      targetIdx = SEARCH_TABS.length - 1;
    }
    if (targetIdx < 0) return;
    event.preventDefault();
    const nextTab = SEARCH_TABS[targetIdx];
    activeTab = nextTab;
    tabRefs[nextTab]?.focus();
  }

  function handleInput(event: Event): void {
    const value = (event.currentTarget as HTMLInputElement).value;
    onQueryChange(value);
    if (debounceTimer) clearTimeout(debounceTimer);
    debounceTimer = setTimeout(() => {
      onSearchImmediate(value);
    }, 350);
  }

  function handleSubmit(event: Event): void {
    event.preventDefault();
    if (debounceTimer) clearTimeout(debounceTimer);
    onSearchImmediate(query);
  }

  function clearSearch(): void {
    if (debounceTimer) clearTimeout(debounceTimer);
    onQueryChange('');
    onSearchImmediate('');
  }

  function markImageBroken(key: string): void {
    brokenImages[key] = true;
  }

  function trackImageKey(id: string, url: string): string {
    return `${id}::${url}`;
  }

  $effect(() => {
    return () => {
      if (debounceTimer) clearTimeout(debounceTimer);
    };
  });
</script>

<section class="search-view" aria-label={t('search.viewAria')}>
  <div class="search-header">
    <h1 class="view-title">{t('search.title')}</h1>
    <form class="search-form" role="search" onsubmit={handleSubmit}>
      <label class="visually-hidden" for="stave-search-input">{t('search.inputLabel')}</label>
      <span class="search-icon" aria-hidden="true">
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="11" cy="11" r="7" />
          <path d="m20 20-3.5-3.5" />
        </svg>
      </span>
      <input
        bind:this={searchInputEl}
        id="stave-search-input"
        type="search"
        class="search-input"
        placeholder={t('search.placeholder')}
        value={query}
        oninput={handleInput}
        autocomplete="off"
        spellcheck="false"
      />
      {#if query.length > 0}
        <button
          type="button"
          class="clear-btn"
          onclick={clearSearch}
          aria-label={t('search.clearAria')}
        >
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">
            <path d="M18 6 6 18M6 6l12 12" />
          </svg>
        </button>
      {/if}
    </form>

    {#if drilldownAlbum || drilldownArtist}
      <div class="drilldown-bar">
        <button type="button" class="back-btn" onclick={onBackFromDrilldown}>
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M15 18 9 12l6-6" />
          </svg>
          <span>{t('common.back')}</span>
        </button>
        <div class="drilldown-meta">
          <h2 class="drilldown-title">
            {drilldownAlbum ? drilldownAlbum.title : drilldownArtist?.name}
          </h2>
          {#if drilldownAlbum}
            <p class="drilldown-sub">
              {drilldownAlbum.artist}
              {#if drilldownAlbum.releaseYear}
                · {drilldownAlbum.releaseYear}
              {/if}
            </p>
          {:else if drilldownArtist?.monthlyListeners}
            <p class="drilldown-sub">{drilldownArtist.monthlyListeners}</p>
          {/if}
        </div>
      </div>
    {:else}
      <div class="tabs" role="tablist" aria-label={t('search.categoriesAria')}>
        <button
          bind:this={tabRefs.tracks}
          id="search-tab-tracks"
          type="button"
          role="tab"
          tabindex={activeTab === 'tracks' ? 0 : -1}
          class={['tab-btn', activeTab === 'tracks' && 'active']}
          aria-selected={activeTab === 'tracks'}
          onclick={() => (activeTab = 'tracks')}
          onkeydown={(e) => handleTabKeyDown(e, 'tracks')}
        >
          {t('search.tabTracks')}
          {#if hasSearched}
            <span class="tab-count">{results.tracks.length}</span>
          {/if}
        </button>
        <button
          bind:this={tabRefs.albums}
          id="search-tab-albums"
          type="button"
          role="tab"
          tabindex={activeTab === 'albums' ? 0 : -1}
          class={['tab-btn', activeTab === 'albums' && 'active']}
          aria-selected={activeTab === 'albums'}
          onclick={() => (activeTab = 'albums')}
          onkeydown={(e) => handleTabKeyDown(e, 'albums')}
        >
          {t('search.tabAlbums')}
          {#if hasSearched}
            <span class="tab-count">{results.albums.length}</span>
          {/if}
        </button>
        <button
          bind:this={tabRefs.artists}
          id="search-tab-artists"
          type="button"
          role="tab"
          tabindex={activeTab === 'artists' ? 0 : -1}
          class={['tab-btn', activeTab === 'artists' && 'active']}
          aria-selected={activeTab === 'artists'}
          onclick={() => (activeTab = 'artists')}
          onkeydown={(e) => handleTabKeyDown(e, 'artists')}
        >
          {t('search.tabArtists')}
          {#if hasSearched}
            <span class="tab-count">{results.artists.length}</span>
          {/if}
        </button>
      </div>
    {/if}
  </div>

  <div class="search-content">
    {#if drilldownAlbum || drilldownArtist}
      {#if drilldownLoading}
        <div class="skeleton-list" role="status" aria-live="polite" aria-label={t('search.loadingTracksAria')}>
          {#each [0, 1, 2, 3, 4, 5] as n (n)}
            <div class="skeleton-row"></div>
          {/each}
        </div>
      {:else if drilldownError}
        <div class="state-box" role="alert">
          <p class="state-title state-error">{t('search.loadingErrorTitle')}</p>
          <p class="state-sub">{drilldownError}</p>
        </div>
      {:else if drilldownTracks.length === 0}
        <div class="state-box">
          <p class="state-title">{t('search.noTracksFound')}</p>
        </div>
      {:else}
        <ul class="track-list" aria-label={t('search.tabTracks')}>
          {#each drilldownTracks as track, index (track.id)}
            <li class={['track-row-wrap', track.id === activeTrackId && 'active', track.id === activeTrackId && isPlaying && 'playing']}>
              <button
                type="button"
                class="track-play-trigger"
                tabindex="-1"
                aria-hidden="true"
                onclick={() => onPlayTrack(track, drilldownTracks)}
              >
                <span class="track-index" aria-hidden="true">
                  {index + 1}
                </span>
                <span class="track-thumb">
                  {#if track.coverUrl && !brokenImages[trackImageKey(track.id, track.coverUrl)]}
                    <img
                      src={track.coverUrl}
                      alt=""
                      loading="lazy"
                      decoding="async"
                      onerror={() => markImageBroken(trackImageKey(track.id, track.coverUrl))}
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
                  onclick={() => onPlayTrack(track, drilldownTracks)}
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
                liked={likedIds.has(track.id)}
                isDownloaded={downloadedIds.has(track.id)}
                isDownloading={downloadingIds.has(track.id)}
                {onPlayNext}
                {onAddToQueue}
                {onStartRadio}
                {onToggleLike}
                {onOpenAddToPlaylist}
                {onAddToParty}
                {onDownloadTrack}
                {onRemoveDownload}
                {onOpenArtist}
                {onOpenAlbum}
              />
            </li>
          {/each}
        </ul>
      {/if}
    {:else if loading}
      <div class="skeleton-list" role="status" aria-live="polite" aria-label={t('search.searchingAria')}>
        {#each [0, 1, 2, 3, 4, 5] as n (n)}
          <div class="skeleton-row"></div>
        {/each}
      </div>
    {:else if error}
      <div class="state-box" role="alert">
        <p class="state-title state-error">{t('search.searchFailedTitle')}</p>
        <p class="state-sub">{error}</p>
        <button type="button" class="retry-btn" onclick={() => onSearchImmediate(query)}>
          {t('common.retry')}
        </button>
      </div>
    {:else if !hasSearched}
      {#if recentSearches.length > 0}
        <div class="recent-searches-box">
          <div class="recent-head">
            <span class="recent-label">{t('search.recentSearches')}</span>
            {#if onClearRecentSearches}
              <button type="button" class="recent-clear" onclick={onClearRecentSearches}>
                {t('common.clear')}
              </button>
            {/if}
          </div>
          <div class="recent-chips">
            {#each recentSearches as term (term)}
              <span class="recent-chip">
                <button
                  type="button"
                  class="recent-chip-text"
                  onclick={() => {
                    onQueryChange(term);
                    onSearchImmediate(term);
                  }}
                >
                  {term}
                </button>
                {#if onRemoveRecentSearch}
                  <button
                    type="button"
                    class="recent-chip-x"
                    aria-label={t('search.removeTermAria', { term })}
                    onclick={() => onRemoveRecentSearch(term)}
                  >
                    ×
                  </button>
                {/if}
              </span>
            {/each}
          </div>
        </div>
      {/if}
      <div class="browse-section">
        <div class="browse-header">
          <h2 class="browse-title">{t('search.browseGenresTitle')}</h2>
          <p class="browse-sub">{t('search.browseGenresSub')}</p>
        </div>
        <div class="genre-grid" role="group" aria-label={t('search.browseGenresAria')}>
          {#each BROWSE_GENRES as genre (genre.id)}
            <button
              type="button"
              class="genre-card"
              onclick={() => onSelectGenre(genre.id)}
            >
              <span class="genre-icon" aria-hidden="true">
                <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M9 18V5l12-2v13" />
                  <circle cx="6" cy="18" r="3" />
                  <circle cx="18" cy="16" r="3" />
                </svg>
              </span>
              <span class="genre-label">{genre.label}</span>
              <span class="genre-sub">{genre.subtitle}</span>
            </button>
          {/each}
        </div>
      </div>
    {:else if activeTab === 'tracks'}
      <div class="tab-panel" role="tabpanel" aria-labelledby="search-tab-tracks">
      {#if results.tracks.length === 0}
        <div class="state-box">
          <p class="state-title">{t('search.noSongsFound')}</p>
          <p class="state-sub">{t('search.emptyTryDifferent')}</p>
        </div>
      {:else}
        <ul class="track-list" aria-label={t('search.resultsTracksAria')}>
          {#each results.tracks as track, index (track.id)}
            <li class={['track-row-wrap', track.id === activeTrackId && 'active', track.id === activeTrackId && isPlaying && 'playing']}>
              <button
                type="button"
                class="track-play-trigger"
                tabindex="-1"
                aria-hidden="true"
                onclick={() => onPlayTrack(track, results.tracks)}
              >
                <span class="track-index" aria-hidden="true">
                  {index + 1}
                </span>
                <span class="track-thumb">
                  {#if track.coverUrl && !brokenImages[trackImageKey(track.id, track.coverUrl)]}
                    <img
                      src={track.coverUrl}
                      alt=""
                      loading="lazy"
                      decoding="async"
                      onerror={() => markImageBroken(trackImageKey(track.id, track.coverUrl))}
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
                  onclick={() => onPlayTrack(track, results.tracks)}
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
                liked={likedIds.has(track.id)}
                isDownloaded={downloadedIds.has(track.id)}
                isDownloading={downloadingIds.has(track.id)}
                {onPlayNext}
                {onAddToQueue}
                {onStartRadio}
                {onToggleLike}
                {onOpenAddToPlaylist}
                {onAddToParty}
                {onDownloadTrack}
                {onRemoveDownload}
                {onOpenArtist}
                {onOpenAlbum}
              />
            </li>
          {/each}
        </ul>
      {/if}
      </div>
    {:else if activeTab === 'albums'}
      <div class="tab-panel" role="tabpanel" aria-labelledby="search-tab-albums">
      {#if results.albums.length === 0}
        <div class="state-box">
          <p class="state-title">{t('search.noAlbumsFound')}</p>
          <p class="state-sub">{t('search.emptyTryDifferent')}</p>
        </div>
      {:else}
        <div class="card-grid" aria-label={t('search.resultsAlbumsAria')}>
          {#each results.albums as album (album.id)}
            <button type="button" class="media-card" onclick={() => onSelectAlbum(album)}>
              <span class="card-art">
                {#if album.coverUrl && !brokenImages[trackImageKey(album.id, album.coverUrl)]}
                  <img
                    src={album.coverUrl}
                    alt=""
                    loading="lazy"
                    decoding="async"
                    onerror={() => markImageBroken(trackImageKey(album.id, album.coverUrl))}
                  />
                {:else}
                  <span class="card-fallback" aria-hidden="true">
                    <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
                      <circle cx="12" cy="12" r="9" />
                      <circle cx="12" cy="12" r="2.5" />
                    </svg>
                  </span>
                {/if}
              </span>
              <span class="card-title">{album.title}</span>
              <span class="card-sub">
                {album.artist}{#if album.releaseYear} · {album.releaseYear}{/if}
              </span>
            </button>
          {/each}
        </div>
      {/if}
      </div>
    {:else if results.artists.length === 0}
      <div class="tab-panel" role="tabpanel" aria-labelledby="search-tab-artists">
        <div class="state-box">
          <p class="state-title">{t('search.noArtistsFound')}</p>
          <p class="state-sub">{t('search.emptyTryDifferent')}</p>
        </div>
      </div>
    {:else}
      <div class="tab-panel" role="tabpanel" aria-labelledby="search-tab-artists">
      <div class="card-grid" aria-label={t('search.resultsArtistsAria')}>
        {#each results.artists as artist (artist.id)}
          <button type="button" class="media-card media-card-center" onclick={() => onSelectArtist(artist)}>
            <span class="card-art card-art-round">
              {#if artist.imageUrl && !brokenImages[trackImageKey(artist.id, artist.imageUrl)]}
                <img
                  src={artist.imageUrl}
                  alt=""
                  loading="lazy"
                  decoding="async"
                  onerror={() => markImageBroken(trackImageKey(artist.id, artist.imageUrl))}
                />
              {:else}
                <span class="card-fallback" aria-hidden="true">
                  <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
                    <circle cx="12" cy="8" r="4" />
                    <path d="M4 20c1.5-4 14.5-4 16 0" />
                  </svg>
                </span>
              {/if}
            </span>
            <span class="card-title">{artist.name}</span>
            {#if artist.monthlyListeners}
              <span class="card-sub">{artist.monthlyListeners}</span>
            {:else if artist.fanCount > 0}
              <span class="card-sub card-num">{t('search.fans', { count: artist.fanCount, formatted: fmtNumber(artist.fanCount) })}</span>
            {/if}
          </button>
        {/each}
      </div>
      </div>
    {/if}
  </div>
</section>

<style>
  .search-view {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    min-block-size: 0;
    background-color: var(--stave-bg);
  }

  .search-header {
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

  .search-form {
    position: relative;
    display: flex;
    align-items: center;
    max-inline-size: 560px;
  }

  .search-icon {
    position: absolute;
    inset-inline-start: var(--stave-space-3);
    display: inline-flex;
    color: var(--stave-text-tertiary);
    pointer-events: none;
  }

  .search-input {
    inline-size: 100%;
    block-size: 42px;
    padding-block: 0;
    padding-inline: 40px 38px;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface);
    color: var(--stave-text-hero);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-md);
    font-weight: 500;
    transition: border-color var(--stave-dur-fast) ease-out, background-color var(--stave-dur-fast) ease-out;
  }

  .search-input:hover {
    border-color: var(--stave-control-border);
  }

  .search-input:focus-visible {
    border-color: var(--stave-focus-ring);
    outline: 2px solid var(--stave-focus-ring);
    outline-offset: 2px;
  }

  .search-input::placeholder {
    color: var(--stave-text-tertiary);
  }

  .search-input::-webkit-search-cancel-button {
    display: none;
  }

  .clear-btn {
    position: absolute;
    inset-inline-end: var(--stave-space-2);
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

  .clear-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .tabs {
    display: flex;
    align-items: center;
    gap: var(--stave-space-4);
    border-block-end: 0.5px solid var(--stave-hairline);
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
  }

  .tab-btn:hover {
    color: var(--stave-text-primary);
  }

  .tab-btn.active {
    color: var(--stave-text-hero);
  }

  .tab-btn.active::after {
    content: '';
    position: absolute;
    inset-inline: 0;
    inset-block-end: 0;
    border-block-end: 2px solid var(--stave-accent);
  }

  .tab-panel {
    min-inline-size: 0;
  }

  .tab-count {
    font-size: var(--stave-text-xs);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  .drilldown-bar {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    min-inline-size: 0;
  }

  .back-btn {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1);
    padding: 6px var(--stave-space-3);
    border: 1px solid var(--stave-control-border);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    font-size: var(--stave-text-base);
    font-weight: 600;
    cursor: pointer;
    flex-shrink: 0;
  }

  .back-btn:hover {
    background-color: var(--stave-surface-elevated);
  }

  .drilldown-meta {
    min-inline-size: 0;
  }

  .drilldown-title {
    margin: 0;
    font-size: 17px;
    font-weight: 700;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .drilldown-sub {
    margin: 2px 0 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .search-content {
    flex: 1;
    min-block-size: 0;
    overflow-y: auto;
    padding: var(--stave-space-4) var(--stave-space-6) var(--stave-space-6);
  }

  .search-content > :global(*) {
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
  }

  .browse-section {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
  }

  .browse-header {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .browse-title {
    margin: 0;
    font-size: 19px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: var(--stave-text-hero);
  }

  .browse-sub {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .genre-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(190px, 1fr));
    gap: 12px;
  }

  .genre-card {
    position: relative;
    display: flex;
    flex-direction: column;
    justify-content: flex-end;
    align-items: flex-start;
    gap: var(--stave-space-0-5);
    min-block-size: 104px;
    padding: var(--stave-space-4);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: 12px;
    background-color: var(--stave-surface);
    color: var(--stave-text-hero);
    text-align: start;
    cursor: pointer;
    content-visibility: auto;
    contain-intrinsic-size: auto 108px;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), border-color var(--stave-dur-micro) var(--stave-ease-out), scale var(--stave-dur-micro) var(--stave-ease-out);
  }

  .genre-sub {
    font-size: var(--stave-text-sm);
    font-weight: 500;
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    max-inline-size: 100%;
  }

  .genre-card:hover {
    background-color: var(--stave-surface-elevated);
    border-color: var(--stave-control-border);
  }

  @media (prefers-reduced-motion: no-preference) {
    .genre-card:active {
      scale: 0.98;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .genre-card,
    .genre-icon,
    .card-art img {
      transition: none;
    }
  }

  .genre-icon {
    position: absolute;
    inset-block-start: var(--stave-space-3);
    inset-inline-end: var(--stave-space-3);
    display: inline-flex;
    color: var(--stave-text-tertiary);
    transition: color var(--stave-dur-fast) ease-out;
  }

  .genre-card:hover .genre-icon {
    color: var(--stave-text-primary);
  }

  .genre-label {
    font-size: 15px;
    font-weight: 700;
    letter-spacing: -0.01em;
    color: var(--stave-text-hero);
  }

  .state-box {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    text-align: center;
    gap: var(--stave-space-2);
    min-block-size: 240px;
    padding: var(--stave-space-6);
  }

  .state-title {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .state-error {
    color: var(--stave-destructive);
  }

  .state-sub {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .retry-btn {
    margin-block-start: var(--stave-space-2);
    padding: var(--stave-space-2) var(--stave-space-4);
    border: 1px solid var(--stave-accent);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    font-size: var(--stave-text-base);
    font-weight: 600;
    cursor: pointer;
  }

  .skeleton-list {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .skeleton-row {
    block-size: 56px;
    border-radius: var(--stave-radius-mini-thumb);
    background-color: var(--stave-surface);
  }

  .track-list {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
    animation: list-fade-in var(--stave-dur-fast) var(--stave-ease-out) both;
  }

  @keyframes list-fade-in {
    from {
      opacity: 0;
    }
    to {
      opacity: 1;
    }
  }

  @media (prefers-reduced-motion: no-preference) {
    .skeleton-row {
      animation: stave-pulse 1.3s ease-in-out infinite alternate;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .track-list,
    .skeleton-row {
      animation: none;
    }
  }

  .track-row-wrap {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    padding: 7px 10px;
    border-radius: var(--stave-radius-mini-thumb);
    border-block-end: 0.5px solid var(--stave-hairline);
    min-inline-size: 0;
    transition: background-color var(--stave-dur-micro) ease-out;
    content-visibility: auto;
    contain-intrinsic-size: auto 56px;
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

  .sep {
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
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
    inline-size: 44px;
    block-size: 44px;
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

  .track-row-wrap.active .track-title-btn {
    color: var(--stave-text-hero);
    font-weight: 700;
  }

  .track-duration {
    font-size: var(--stave-text-sm);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
    margin-inline-start: auto;
    flex-shrink: 0;
  }

  .card-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(160px, 1fr));
    gap: var(--stave-space-5) var(--stave-space-4);
  }

  .media-card {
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

  .media-card-center {
    align-items: center;
    text-align: center;
  }

  .card-art {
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

  .card-art-round {
    border-radius: var(--stave-radius-pill);
  }

  .card-art img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
    transition: transform var(--stave-dur-normal) var(--stave-ease-out);
  }

  @media (prefers-reduced-motion: no-preference) {
    .media-card:hover .card-art img {
      transform: scale(1.03);
    }
  }

  .card-fallback {
    display: inline-flex;
    color: var(--stave-text-tertiary);
  }

  .card-title {
    inline-size: 100%;
    font-size: var(--stave-text-base);
    font-weight: 700;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .card-sub {
    inline-size: 100%;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .card-num {
    font-variant-numeric: tabular-nums;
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

  .recent-searches-box {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
    margin-block-end: var(--stave-space-4);
  }

  .recent-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
  }

  .recent-label {
    font-size: var(--stave-text-sm);
    font-weight: 700;
    letter-spacing: 0.04em;
    text-transform: uppercase;
    color: var(--stave-text-tertiary);
  }

  .recent-clear {
    border: 0;
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    cursor: pointer;
  }

  .recent-chips {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }

  .recent-chip {
    display: inline-flex;
    align-items: center;
    border-radius: var(--stave-radius-pill);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface);
  }

  .recent-chip-text,
  .recent-chip-x {
    border: 0;
    background: transparent;
    color: var(--stave-text-primary);
    font-size: var(--stave-text-sm);
    cursor: pointer;
  }

  .recent-chip-text {
    padding: 5px 8px 5px 12px;
  }

  .recent-chip-x {
    padding: 5px 10px 5px 2px;
    color: var(--stave-text-tertiary);
  }
</style>
