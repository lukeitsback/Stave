<script lang="ts">
  import { formatDuration } from '../lib/audioMath';
  import { localizeDailyMix } from '../lib/i18n/catalogLabels';
  import { t } from '../lib/i18n/index.svelte';
  import type { DailyMix, HomeFeed, Track } from '../lib/types';
  import PlayingBars from './PlayingBars.svelte';
  import TrackActionMenu from './TrackActionMenu.svelte';

  interface Props {
    feed: HomeFeed | null;
    dailyMixes?: DailyMix[];
    loading: boolean;
    error: string | null;
    likedIds: ReadonlySet<string>;
    downloadedIds?: ReadonlySet<string>;
    downloadingIds?: ReadonlySet<string>;
    activeTrackId: string | null;
    isPlaying: boolean;
    onRefresh: () => void;
    onPlayTrack: (track: Track, queue: Track[]) => void;
    onOpenDailyMix?: (mix: DailyMix) => void;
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
    onClearRecentlyPlayed: () => void;
    onOpenLocalLibrary: () => void;
  }

  let {
    feed,
    dailyMixes = [],
    loading,
    error,
    likedIds,
    downloadedIds = new Set(),
    downloadingIds = new Set(),
    activeTrackId,
    isPlaying,
    onRefresh,
    onPlayTrack,
    onOpenDailyMix,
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
    onClearRecentlyPlayed,
    onOpenLocalLibrary,
  }: Props = $props();

  let brokenImages: Record<string, boolean> = $state({});
  let expandedCharts = $state<{ it: boolean; global: boolean }>({ it: false, global: false });
  let recentTrackEl: HTMLDivElement | undefined = $state();

  const recentTracks = $derived.by(() => {
    const source = feed?.recentlyPlayed ?? [];
    const seen = new Set<string>();
    const out: Track[] = [];
    for (const track of source) {
      if (seen.has(track.id)) continue;
      seen.add(track.id);
      out.push(track);
      if (out.length >= 12) break;
    }
    return out;
  });

  function imgKey(section: string, track: Track): string {
    return `${section}::${track.id}::${track.coverUrl}`;
  }

  function mixCovers(mix: DailyMix): string[] {
    const out: string[] = [];
    const seen = new Set<string>();
    for (const track of mix.tracks) {
      const url = track.coverUrl?.trim();
      if (!url || seen.has(url) || brokenImages[`mix::${mix.id}::${url}`]) continue;
      seen.add(url);
      out.push(url);
      if (out.length === 4) break;
    }
    return out;
  }

  function mixArtistsSummary(mix: DailyMix): string {
    const localized = localizeDailyMix(mix);
    const seen = new Set<string>();
    const names: string[] = [];
    for (const track of mix.tracks) {
      const artist = track.artist?.trim();
      if (!artist) continue;
      const key = artist.toLowerCase();
      if (seen.has(key)) continue;
      seen.add(key);
      names.push(artist);
      if (names.length === 3) break;
    }
    return names.length > 0 ? names.join(', ') : localized.subtitle;
  }

  function mixHasActiveTrack(mix: DailyMix): boolean {
    if (!activeTrackId) return false;
    return mix.tracks.some((t) => t.id === activeTrackId);
  }

  const dailyMixCards = $derived(
    dailyMixes.map((mix, index) => {
      const localized = localizeDailyMix(mix);
      return {
        mix,
        title: localized.title,
        subtitle: localized.subtitle,
        accentLabel: localized.accentLabel,
        index,
        covers: mixCovers(mix),
        artistsSummary: mixArtistsSummary(mix),
        isActive: mixHasActiveTrack(mix),
      };
    }),
  );

  function scrollRecent(direction: -1 | 1): void {
    const el = recentTrackEl;
    if (!el) return;
    const reduced =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    el.scrollBy({
      left: direction * 360,
      behavior: reduced ? 'auto' : 'smooth',
    });
  }
</script>

<section class="home-view" aria-label={t('sidebar.home')}>
  <header class="view-header">
    <h1 class="view-title">{t('sidebar.home')}</h1>
    <button
      type="button"
      class="refresh-btn"
      onclick={onRefresh}
      disabled={loading}
      aria-label={t('home.refreshAria')}
    >
      <svg
        width="14"
        height="14"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
        aria-hidden="true"
        class={loading ? 'spin' : undefined}
      >
        <path d="M21 12a9 9 0 1 1-2.64-6.36" />
        <path d="M21 3v6h-6" />
      </svg>
      <span>{loading ? t('common.refreshing') : t('common.refresh')}</span>
    </button>
  </header>

  <div class="home-content">
    {#if feed && feed.localTrackCount > 0}
      <button type="button" class="local-banner" onclick={onOpenLocalLibrary}>
        <span class="banner-icon" aria-hidden="true">
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z" />
          </svg>
        </span>
        <span class="banner-text">
          <span class="banner-title">{t('sidebar.onThisDevice')}</span>
          <span class="banner-sub">{t('home.localBannerSub', { count: feed.localTrackCount })}</span>
        </span>
        <span class="banner-cta">{t('home.openLibrary')}</span>
      </button>
    {/if}

    {#if error}
      <div class="alert-box" role="alert">
        <p class="alert-title">{t('home.loadErrorTitle')}</p>
        <p class="alert-sub">{error}</p>
        <button type="button" class="primary-btn" onclick={onRefresh}>{t('common.retry')}</button>
      </div>
    {/if}

    {#if feed?.chartsError}
      <div class="alert-box" role="status" aria-live="polite">
        <p class="alert-title">{t('home.chartsErrorTitle')}</p>
        <p class="alert-sub">{t('home.chartsErrorSub')}</p>
        <button type="button" class="refresh-btn" onclick={onRefresh} disabled={loading}>
          {t('common.retry')}
        </button>
      </div>
    {/if}

    {#if dailyMixes.length > 0}
      <section class="home-section" aria-label={t('home.dailyMixesAria')}>
        <div class="section-header">
          <h2 class="section-title">{t('home.dailyMixesTitle')}</h2>
        </div>
        <div class="daily-mix-grid">
          {#each dailyMixCards as card (card.mix.id)}
            <article class={['daily-mix-card', card.isActive && 'active']}>
              <div class="daily-mix-art-wrap">
                <button
                  type="button"
                  class="daily-mix-art-btn"
                  onclick={() => {
                    if (onOpenDailyMix) {
                      onOpenDailyMix(card.mix);
                    } else if (card.mix.tracks.length > 0) {
                      onPlayTrack(card.mix.tracks[0], card.mix.tracks);
                    }
                  }}
                  aria-label={t('home.openMixAria', { title: card.title, summary: card.artistsSummary })}
                >
                  <div class={['daily-mix-art', card.covers.length === 4 && 'mosaic']}>
                    {#if card.covers.length === 4}
                      {#each card.covers as url (url)}
                        <img
                          src={url}
                          alt=""
                          loading="lazy"
                          decoding="async"
                          onerror={() => (brokenImages[`mix::${card.mix.id}::${url}`] = true)}
                        />
                      {/each}
                    {:else if card.covers.length >= 1}
                      <img
                        src={card.covers[0]}
                        alt=""
                        loading="lazy"
                        decoding="async"
                        onerror={() => (brokenImages[`mix::${card.mix.id}::${card.covers[0]}`] = true)}
                      />
                    {:else}
                      <span class="daily-mix-fallback" aria-hidden="true">
                        <svg width="34" height="34" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.4">
                          <path d="M9 18V5l12-2v13" />
                          <circle cx="6" cy="18" r="3" />
                          <circle cx="18" cy="16" r="3" />
                        </svg>
                      </span>
                    {/if}
                  </div>
                  <div class="daily-mix-scrim" aria-hidden="true">
                    <div class="daily-mix-overlay-meta">
                      <span class="daily-mix-pill">{card.accentLabel}</span>
                      <span class="daily-mix-index">{String(card.index + 1).padStart(2, '0')}</span>
                    </div>
                  </div>
                </button>
                <button
                  type="button"
                  class={['daily-mix-play-btn', card.isActive && isPlaying && 'visible']}
                  aria-label={t('home.playMixAria', { title: card.title })}
                  title={t('home.playMixAria', { title: card.title })}
                  onclick={(e) => {
                    e.stopPropagation();
                    if (card.mix.tracks.length > 0) onPlayTrack(card.mix.tracks[0], card.mix.tracks);
                  }}
                >
                  {#if card.isActive && isPlaying}
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                      <rect x="6" y="5" width="4" height="14" rx="1" />
                      <rect x="14" y="5" width="4" height="14" rx="1" />
                    </svg>
                  {:else}
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                      <path d="M7 5.2v13.6L19 12 7 5.2z" />
                    </svg>
                  {/if}
                </button>
              </div>
              <div class="daily-mix-meta">
                <button
                  type="button"
                  class="daily-mix-title-btn"
                  onclick={() => {
                    if (onOpenDailyMix) {
                      onOpenDailyMix(card.mix);
                    } else if (card.mix.tracks.length > 0) {
                      onPlayTrack(card.mix.tracks[0], card.mix.tracks);
                    }
                  }}
                >
                  {card.title}
                </button>
                <p class="daily-mix-artists">{card.artistsSummary}</p>
                <span class="daily-mix-count num">{t('common.tracks', { count: card.mix.tracks.length })}</span>
              </div>
            </article>
          {/each}
        </div>
      </section>
    {/if}

    {#if feed && recentTracks.length > 0}
      <section class="home-section" aria-roledescription="carousel" aria-label={t('home.recentlyPlayed')}>
        <div class="section-header">
          <h2 class="section-title">{t('home.recentlyPlayed')}</h2>
          <div class="section-actions">
            <button
              type="button"
              class="text-btn"
              onclick={onClearRecentlyPlayed}
            >
              {t('home.clearHistory')}
            </button>
            <div class="carousel-nav" role="group" aria-label={t('home.scrollRecentAria')}>
              <button
                type="button"
                class="carousel-btn"
                onclick={() => scrollRecent(-1)}
                aria-label={t('home.scrollBackAria')}
              >
                <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="m15 18-6-6 6-6" />
                </svg>
              </button>
              <button
                type="button"
                class="carousel-btn"
                onclick={() => scrollRecent(1)}
                aria-label={t('home.scrollForwardAria')}
              >
                <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="m9 18 6-6-6-6" />
                </svg>
              </button>
            </div>
          </div>
        </div>

        <div
          class="recent-carousel"
          bind:this={recentTrackEl}
          role="group"
          aria-label={t('home.recentTracksAria')}
        >
          {#each recentTracks as track, index (track.id)}
            <article
              class={['media-card', track.id === activeTrackId && 'active']}
              aria-roledescription="slide"
              aria-label={t('home.slideAria', { index: index + 1, total: recentTracks.length, title: track.title })}
            >
              <div class="media-art-wrap">
                <button
                  type="button"
                  class="media-art-btn"
                  onclick={() => onPlayTrack(track, feed.recentlyPlayed)}
                  aria-label={t('queue.playTrackAria', { title: track.title, artist: track.artist })}
                >
                  {#if track.coverUrl && !brokenImages[imgKey('recent', track)]}
                    <img
                      src={track.coverUrl}
                      alt=""
                      loading="lazy"
                      decoding="async"
                      onerror={() => (brokenImages[imgKey('recent', track)] = true)}
                    />
                  {:else}
                    <span class="card-fallback" aria-hidden="true">
                      <svg width="28" height="28" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
                        <path d="M9 18V5l12-2v13" />
                        <circle cx="6" cy="18" r="3" />
                        <circle cx="18" cy="16" r="3" />
                      </svg>
                    </span>
                  {/if}
                  <span class="card-scrim" aria-hidden="true">
                    <span class="card-play-circle">
                      {#if track.id === activeTrackId && isPlaying}
                        <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                          <rect x="6" y="5" width="4" height="14" rx="1" />
                          <rect x="14" y="5" width="4" height="14" rx="1" />
                        </svg>
                      {:else}
                        <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                          <path d="M7 5.2v13.6L19 12 7 5.2z" />
                        </svg>
                      {/if}
                    </span>
                  </span>
                </button>
                {#if track.id === activeTrackId && isPlaying}
                  <span class="card-playing-pill" aria-hidden="true">
                    <span class="eq-dot"></span>
                    {t('home.playingPill')}
                  </span>
                {/if}
                <div class="card-menu-overlay">
                  <TrackActionMenu
                    {track}
                    liked={likedIds.has(track.id)}
                    isDownloaded={downloadedIds.has(track.id)}
                    isDownloading={downloadingIds.has(track.id)}
                    compact={true}
                    showInlineLike={false}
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
                </div>
              </div>

              <div class="media-meta">
                <button
                  type="button"
                  class="media-title"
                  onclick={() => onPlayTrack(track, feed.recentlyPlayed)}
                  title={track.title}
                >
                  {track.title}
                </button>
                <button
                  type="button"
                  class="media-artist"
                  onclick={() => onOpenArtist(track.artistId, track.artist)}
                  title={track.artist}
                >
                  {track.artist}
                </button>
              </div>
            </article>
          {/each}
        </div>
      </section>
    {/if}

    {#if loading && !feed}
      <div class="skeleton-home" role="status" aria-live="polite" aria-label={t('home.loadingChartsAria')}>
        <div class="skeleton-row-cards">
          {#each [1, 2, 3, 4] as s (s)}
            <div class="skeleton-card"></div>
          {/each}
        </div>
        <div class="skeleton-track-grid">
          {#each [1, 2, 3, 4, 5, 6] as t (t)}
            <div class="skeleton-track"></div>
          {/each}
        </div>
      </div>
    {:else if feed}
      {#snippet chartSection(key: 'it' | 'global', title: string, tracks: Track[])}
        <section class="home-section" aria-label={title}>
          <div class="section-header">
            <button
              type="button"
              class="section-title-btn"
              onclick={() => (expandedCharts[key] = !expandedCharts[key])}
              aria-expanded={expandedCharts[key]}
            >
              <span>{title}</span>
              <svg
                width="18"
                height="18"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
                stroke-linecap="round"
                stroke-linejoin="round"
                aria-hidden="true"
                class={['section-chevron', expandedCharts[key] && 'expanded']}
              >
                <path d="m9 18 6-6-6-6" />
              </svg>
            </button>

            {#if tracks.length > 0}
              <div class="section-actions">
                {#if tracks.length > 8}
                  <button
                    type="button"
                    class="text-btn"
                    onclick={() => (expandedCharts[key] = !expandedCharts[key])}
                  >
                    {expandedCharts[key] ? t('home.collapse') : t('home.showAll', { count: tracks.length })}
                  </button>
                {/if}
                <button
                  type="button"
                  class="play-all-btn"
                  onclick={() => onPlayTrack(tracks[0], tracks)}
                >
                  <svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                    <path d="M7 5.2v13.6L19 12 7 5.2z" />
                  </svg>
                  <span>{t('common.play')}</span>
                </button>
              </div>
            {/if}
          </div>

          {#if tracks.length === 0}
            <p class="empty-note">{t('home.emptyChart')}</p>
          {:else}
            <ul class={expandedCharts[key] ? 'chart-list' : 'chart-grid'}>
              {#each (expandedCharts[key] ? tracks : tracks.slice(0, 8)) as track, index (track.id)}
                <li class={['track-row-wrap', track.id === activeTrackId && 'active', track.id === activeTrackId && isPlaying && 'playing']}>
                  <button
                    type="button"
                    class="chart-play-trigger"
                    tabindex="-1"
                    aria-hidden="true"
                    onclick={() => onPlayTrack(track, tracks)}
                  >
                    <span class="track-thumb">
                      {#if track.coverUrl && !brokenImages[imgKey(key, track)]}
                        <img
                          src={track.coverUrl}
                          alt=""
                          loading="lazy"
                          decoding="async"
                          onerror={() => (brokenImages[imgKey(key, track)] = true)}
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
                    <span class="track-index" aria-hidden="true">{index + 1}</span>
                  </button>

                  <div class="track-info">
                    <button
                      type="button"
                      class="track-title-btn"
                      aria-label={t('queue.playTrackAria', { title: track.title, artist: track.artist })}
                      onclick={() => onPlayTrack(track, tracks)}
                      title={track.title}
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
                      {#if expandedCharts[key] && track.album}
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
        </section>
      {/snippet}

      {@render chartSection('it', t('home.chartItaly'), feed.italianChart)}
      {@render chartSection('global', t('home.chartGlobal'), feed.globalChart)}
    {/if}
  </div>
</section>

<style>
  .home-view {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    min-block-size: 0;
    background-color: var(--stave-bg);
  }

  .view-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: var(--stave-space-5) var(--stave-space-6) var(--stave-space-3);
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

  .home-content {
    flex: 1;
    min-block-size: 0;
    overflow-y: auto;
    padding: var(--stave-space-2) var(--stave-space-6) var(--stave-space-6);
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-6);
  }

  .home-content > :global(*) {
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
  }

  .local-banner {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    padding: var(--stave-space-3) var(--stave-space-4);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    font-family: var(--stave-font-sans);
    text-align: start;
    cursor: pointer;
    transition: background-color var(--stave-dur-fast) ease-out;
  }

  .local-banner:hover {
    background-color: var(--stave-surface-elevated);
  }

  .banner-icon {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 36px;
    block-size: 36px;
    border-radius: var(--stave-radius-thumb);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    flex-shrink: 0;
  }

  .banner-text {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
    flex: 1;
    min-inline-size: 0;
  }

  .banner-title {
    font-size: var(--stave-text-md);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .banner-sub {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .banner-cta {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-primary);
    padding: 5px var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    white-space: nowrap;
  }

  .alert-box {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: var(--stave-space-2);
    padding: var(--stave-space-3) var(--stave-space-4);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface);
  }

  .alert-title {
    margin: 0;
    font-size: var(--stave-text-base);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .alert-sub {
    margin: 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .home-section {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
  }

  .section-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
  }

  .section-title {
    margin: 0;
    font-size: 19px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: var(--stave-text-hero);
  }

  .section-title-btn {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-hero);
    font-size: 19px;
    font-weight: 700;
    letter-spacing: -0.015em;
    cursor: pointer;
  }

  .section-title-btn:hover .section-chevron {
    color: var(--stave-text-hero);
    translate: 2px 0;
  }

  .section-chevron {
    color: var(--stave-text-tertiary);
    transition: transform var(--stave-dur-fast) var(--stave-ease-out), color var(--stave-dur-micro) var(--stave-ease-out), translate var(--stave-dur-micro) var(--stave-ease-out);
  }

  .section-chevron.expanded {
    transform: rotate(90deg);
  }

  .section-actions {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    flex-shrink: 0;
  }

  .refresh-btn,
  .primary-btn,
  .play-all-btn {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    padding: 6px var(--stave-space-3);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
    transition: background-color var(--stave-dur-fast) ease-out, scale var(--stave-dur-fast) ease-out;
  }

  .refresh-btn {
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: transparent;
    color: var(--stave-text-secondary);
  }

  .refresh-btn:hover:not(:disabled) {
    background-color: var(--stave-surface);
    color: var(--stave-text-hero);
  }

  .refresh-btn:disabled {
    background-color: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    border-color: transparent;
    cursor: not-allowed;
  }

  @media (prefers-reduced-motion: no-preference) {
    .refresh-btn:active:not(:disabled),
    .play-all-btn:active,
    .carousel-btn:active {
      scale: 0.96;
    }
  }

  .primary-btn,
  .play-all-btn {
    border: 0;
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .play-all-btn:hover {
    opacity: 0.9;
  }

  .text-btn {
    padding: 5px var(--stave-space-2);
    border: 0;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
    transition: background-color var(--stave-dur-fast) ease-out, color var(--stave-dur-fast) ease-out;
  }

  .text-btn:hover {
    background-color: var(--stave-surface);
    color: var(--stave-text-hero);
  }

  .spin {
    animation: spin-icon 900ms linear infinite;
  }

  @keyframes spin-icon {
    to {
      rotate: 360deg;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .spin,
    .section-chevron,
    .refresh-btn,
    .play-all-btn,
    .carousel-btn,
    .media-art-btn img,
    .card-play-circle,
    .daily-mix-art img,
    .daily-mix-play-btn {
      animation: none;
      transition: none;
    }
  }

  /* ===== Recent Frameless Square Card Carousel ===== */
  .carousel-nav {
    display: inline-flex;
    align-items: center;
    gap: 4px;
  }

  .carousel-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 32px;
    block-size: 32px;
    padding: 0;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface);
    color: var(--stave-text-secondary);
    cursor: pointer;
    transition: background-color var(--stave-dur-fast) ease-out, color var(--stave-dur-fast) ease-out, scale var(--stave-dur-fast) ease-out;
  }

  .carousel-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .recent-carousel {
    display: flex;
    gap: var(--stave-space-4);
    overflow-x: auto;
    scroll-snap-type: x proximity;
    overscroll-behavior-x: contain;
    padding-block-end: var(--stave-space-1);
    scrollbar-width: none;
    touch-action: manipulation;
  }

  .recent-carousel::-webkit-scrollbar {
    display: none;
  }

  @media (prefers-reduced-motion: no-preference) {
    .recent-carousel {
      scroll-behavior: smooth;
    }
  }

  .media-card {
    flex: 0 0 164px;
    scroll-snap-align: start;
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    content-visibility: auto;
    contain-intrinsic-size: auto 220px;
  }

  .media-art-wrap {
    position: relative;
    inline-size: 164px;
    block-size: 164px;
    border-radius: var(--stave-radius-card);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline);
    box-shadow: var(--stave-shadow-card);
  }

  .media-art-btn {
    position: relative;
    display: block;
    inline-size: 100%;
    block-size: 100%;
    padding: 0;
    border: 0;
    background: transparent;
    cursor: pointer;
  }

  .media-art-btn img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
    transition: transform var(--stave-dur-slow) ease-out;
  }

  @media (prefers-reduced-motion: no-preference) {
    .media-card:hover .media-art-btn img {
      transform: scale(1.03);
    }
  }

  .card-fallback {
    display: flex;
    align-items: center;
    justify-content: center;
    inline-size: 100%;
    block-size: 100%;
    color: var(--stave-text-tertiary);
  }

  .card-scrim {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    background: rgb(0 0 0 / 0.36);
    opacity: 0;
    transition: opacity var(--stave-dur-fast) ease-out;
  }

  .media-card:hover .card-scrim,
  .media-card:focus-within .card-scrim {
    opacity: 1;
  }

  @media (hover: none) {
    .card-scrim {
      opacity: 1;
      background: rgb(0 0 0 / 0.18);
    }
  }

  .card-play-circle {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 42px;
    block-size: 42px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    box-shadow: var(--stave-shadow-card);
    transition: transform var(--stave-dur-fast) ease-out;
  }

  .card-menu-overlay {
    position: absolute;
    inset-block-start: 8px;
    inset-inline-end: 8px;
    opacity: 0;
    transition: opacity var(--stave-dur-fast) ease-out;
  }

  .media-card:hover .card-menu-overlay,
  .media-card:focus-within .card-menu-overlay {
    opacity: 1;
  }

  @media (hover: none) {
    .card-menu-overlay {
      opacity: 1;
    }
  }

  .card-playing-pill {
    position: absolute;
    inset-block-end: 8px;
    inset-inline-start: 8px;
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 3px 8px;
    border-radius: var(--stave-radius-pill);
    background-color: color-mix(in srgb, #121414 90%, transparent);
    color: var(--stave-on-artwork);
    font-size: var(--stave-text-xs);
    font-weight: 600;
    pointer-events: none;
  }

  .eq-dot {
    inline-size: 6px;
    block-size: 6px;
    border-radius: var(--stave-radius-pill);
    background-color: #ffffff;
  }

  .media-meta {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
    margin-block-start: var(--stave-space-2);
    min-inline-size: 0;
  }

  .media-title {
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-primary);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-md);
    font-weight: 600;
    text-align: start;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    cursor: pointer;
  }

  .media-card.active .media-title,
  .media-title:hover {
    color: var(--stave-text-hero);
  }

  .media-artist {
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-secondary);
    font-family: var(--stave-font-sans);
    font-size: 12.5px;
    font-weight: 400;
    text-align: start;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    cursor: pointer;
  }

  .media-artist:hover {
    color: var(--stave-text-primary);
    text-decoration: underline;
  }

  /* ===== Charts: 2-Column Compact Grid & Full Table ===== */
  .chart-grid {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    column-gap: var(--stave-space-6);
    row-gap: 0;
  }

  @container view (max-width: 680px) {
    .chart-grid {
      grid-template-columns: minmax(0, 1fr);
    }
  }

  .chart-list {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
    gap: 0;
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

  .chart-list .track-row-wrap:last-child {
    border-block-end-color: transparent;
  }

  .chart-play-trigger {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-primary);
    cursor: pointer;
    flex-shrink: 0;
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

  .track-index {
    inline-size: 20px;
    text-align: center;
    font-size: var(--stave-text-base);
    font-weight: 700;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
  }

  .track-row-wrap.active .track-index {
    color: var(--stave-text-hero);
  }

  .skeleton-home {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-6);
  }

  .skeleton-row-cards {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(168px, 196px));
    gap: var(--stave-space-4);
  }

  .skeleton-card {
    aspect-ratio: 1;
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface-elevated);
  }

  .skeleton-track-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--stave-space-3) var(--stave-space-6);
  }

  @container view (max-width: 680px) {
    .skeleton-track-grid {
      grid-template-columns: minmax(0, 1fr);
    }
  }

  .skeleton-track {
    block-size: 56px;
    border-radius: var(--stave-radius-mini-thumb);
    background-color: var(--stave-surface);
  }

  @media (prefers-reduced-motion: no-preference) {
    .skeleton-card,
    .skeleton-track {
      animation: home-pulse 1.3s ease-in-out infinite alternate;
    }
  }

  @keyframes home-pulse {
    from {
      opacity: 0.45;
    }
    to {
      opacity: 0.9;
    }
  }

  .track-info {
    flex: 1;
    min-inline-size: 0;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: var(--stave-space-0-5);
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

  .track-row-wrap.active .track-title-btn {
    color: var(--stave-text-hero);
    font-weight: 700;
  }

  .track-meta-links {
    display: flex;
    align-items: center;
    gap: 5px;
    max-inline-size: 100%;
    min-inline-size: 0;
    font-size: 12.5px;
    color: var(--stave-text-secondary);
  }

  .meta-link {
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: 12.5px;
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

  .track-duration {
    font-size: var(--stave-text-sm);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
    margin-inline-start: auto;
    flex-shrink: 0;
  }

  .state-box {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    text-align: center;
    gap: var(--stave-space-2);
    min-block-size: 200px;
  }

  .state-title {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .state-sub,
  .empty-note {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .num {
    font-variant-numeric: tabular-nums;
  }

  .daily-mix-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(168px, 196px));
    gap: var(--stave-space-4);
  }

  .daily-mix-card {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
    min-inline-size: 0;
    content-visibility: auto;
    contain-intrinsic-size: auto 230px;
  }

  .daily-mix-art-wrap {
    position: relative;
    inline-size: 100%;
    aspect-ratio: 1;
  }

  .daily-mix-art-btn {
    position: relative;
    display: block;
    inline-size: 100%;
    block-size: 100%;
    padding: 0;
    border: 0.5px solid var(--stave-hairline);
    border-radius: var(--stave-radius-card);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
    box-shadow: var(--stave-shadow-card);
    cursor: pointer;
    text-align: start;
  }

  .daily-mix-card.active .daily-mix-art-btn {
    border-color: var(--stave-hairline-strong);
  }

  .daily-mix-art-btn:focus-visible {
    outline: 2px solid var(--stave-text-hero);
    outline-offset: 2px;
  }

  .daily-mix-art {
    inline-size: 100%;
    block-size: 100%;
    display: block;
  }

  .daily-mix-art.mosaic {
    display: grid;
    grid-template-columns: 1fr 1fr;
    grid-template-rows: 1fr 1fr;
  }

  .daily-mix-art img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
    transition: transform var(--stave-dur-slow) ease-out;
  }

  @media (prefers-reduced-motion: no-preference) {
    .daily-mix-art-btn:hover .daily-mix-art img {
      transform: scale(1.03);
    }
  }

  .daily-mix-fallback {
    display: flex;
    align-items: center;
    justify-content: center;
    inline-size: 100%;
    block-size: 100%;
    background: linear-gradient(145deg, var(--stave-surface-elevated), var(--stave-bg));
    color: var(--stave-text-tertiary);
  }

  .daily-mix-scrim {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: flex-end;
    justify-content: space-between;
    gap: var(--stave-space-2);
    padding: 12px;
    background: linear-gradient(
      to top,
      rgb(0 0 0 / 0.84) 0%,
      rgb(0 0 0 / 0.24) 48%,
      transparent 100%
    );
  }

  .daily-mix-overlay-meta {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: var(--stave-space-0-5);
    min-inline-size: 0;
  }

  .daily-mix-pill {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.08em;
    color: rgb(255 255 255 / 0.82);
    text-transform: uppercase;
  }

  .daily-mix-index {
    font-size: 24px;
    font-weight: 700;
    line-height: 1;
    letter-spacing: -0.03em;
    font-variant-numeric: tabular-nums;
    color: #fff;
  }

  .daily-mix-play-btn {
    position: absolute;
    inset-block-end: 10px;
    inset-inline-end: 10px;
    z-index: 2;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 34px;
    block-size: 34px;
    padding: 0;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background-color: #fff;
    color: #121414;
    box-shadow: var(--stave-shadow-card);
    cursor: pointer;
    opacity: 0;
    translate: 0 4px;
    transition: opacity var(--stave-dur-fast) var(--stave-ease-out), translate var(--stave-dur-fast) var(--stave-ease-out), transform var(--stave-dur-micro) var(--stave-ease-out);
  }

  .daily-mix-play-btn.visible,
  .daily-mix-art-wrap:hover .daily-mix-play-btn,
  .daily-mix-art-wrap:focus-within .daily-mix-play-btn {
    opacity: 1;
    translate: 0 0;
  }

  @media (prefers-reduced-motion: no-preference) {
    .daily-mix-play-btn:hover {
      transform: scale(1.06);
    }

    .media-art-btn:active .card-play-circle {
      transform: scale(0.92);
    }
  }

  .daily-mix-meta {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: var(--stave-space-0-5);
    min-inline-size: 0;
    padding-inline: 2px;
  }

  .daily-mix-title-btn {
    padding: 0;
    border: 0;
    background: transparent;
    font-size: var(--stave-text-md);
    font-weight: 700;
    line-height: 1.25;
    color: var(--stave-text-hero);
    text-align: start;
    cursor: pointer;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    max-inline-size: 100%;
  }

  .daily-mix-title-btn:hover {
    text-decoration: underline;
  }

  .daily-mix-artists {
    margin: 0;
    font-size: var(--stave-text-sm);
    line-height: 1.35;
    color: var(--stave-text-secondary);
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }

  .daily-mix-count {
    font-size: var(--stave-text-xs);
    color: var(--stave-text-tertiary);
  }
</style>
