<script lang="ts">
  import { formatDuration } from '../lib/audioMath';
  import { decodeRustMessage } from '../lib/i18n/decodeRustMessage';
  import { fmtDateTime, t } from '../lib/i18n/index.svelte';
  import type {
    Album,
    CatalogPlaylistSummary,
    GenreId,
    GenreOverview,
    Track,
  } from '../lib/types';
  import PlayingBars from './PlayingBars.svelte';
  import TrackActionMenu from './TrackActionMenu.svelte';

  interface Props {
    genreId: GenreId;
    overview: GenreOverview | null;
    loading: boolean;
    error: string | null;
    likedIds: ReadonlySet<string>;
    downloadedIds?: ReadonlySet<string>;
    downloadingIds?: ReadonlySet<string>;
    activeTrackId: string | null;
    isPlaying: boolean;
    onBack: () => void;
    onRefresh: () => void;
    onPlayTrack: (track: Track, queue: Track[]) => void;
    onPlayNext: (track: Track) => void;
    onAddToQueue: (track: Track) => void;
    onStartRadio: (track: Track) => void;
    onToggleLike: (track: Track) => void;
    onOpenAddToPlaylist: (track: Track) => void;
    onDownloadTrack?: (track: Track) => void;
    onRemoveDownload?: (track: Track) => void;
    onAddToParty?: (track: Track) => void;
    onOpenPlaylist: (playlist: CatalogPlaylistSummary) => void;
    onPlayPlaylist: (playlist: CatalogPlaylistSummary) => void;
    onOpenAlbum: (album: Album) => void;
    onOpenArtist: (artistId: string | null, artistName: string) => void;
  }

  let {
    genreId,
    overview,
    loading,
    error,
    likedIds,
    downloadedIds = new Set(),
    downloadingIds = new Set(),
    activeTrackId,
    isPlaying,
    onBack,
    onRefresh,
    onPlayTrack,
    onPlayNext,
    onAddToQueue,
    onStartRadio,
    onToggleLike,
    onOpenAddToPlaylist,
    onDownloadTrack,
    onRemoveDownload,
    onAddToParty,
    onOpenPlaylist,
    onPlayPlaylist,
    onOpenAlbum,
    onOpenArtist,
  }: Props = $props();

  let brokenImages: Record<string, boolean> = $state({});

  const genreLabel = $derived(t(`genre.${genreId}.label`));
  const genreSubtitle = $derived(t(`genre.${genreId}.subtitle`));
  const tracks = $derived(overview?.tracks ?? []);
  const playlists = $derived(overview?.playlists ?? []);
  const albums = $derived(overview?.albums ?? []);

  const cachedAtLabel = $derived(
    overview && overview.fetchedAtMs > 0 ? fmtDateTime(overview.fetchedAtMs) : '',
  );

  const heroCovers = $derived.by(() => {
    const out: string[] = [];
    const seen = new Set<string>();
    const collect = (items: ReadonlyArray<{ coverUrl?: string }>) => {
      for (const item of items) {
        const url = item.coverUrl?.trim();
        if (!url || seen.has(url) || brokenImages[`hero::${genreId}::${url}`]) continue;
        seen.add(url);
        out.push(url);
        if (out.length === 4) return;
      }
    };
    collect(tracks);
    if (out.length < 4) collect(playlists);
    if (out.length < 4) collect(albums);
    return out;
  });

  function imgKey(scope: string, id: string, url: string): string {
    return `${scope}::${id}::${url}`;
  }

  function shuffleAndPlay(): void {
    if (tracks.length === 0) return;
    const shuffled = [...tracks];
    for (let i = shuffled.length - 1; i > 0; i -= 1) {
      const j = Math.floor(Math.random() * (i + 1));
      [shuffled[i], shuffled[j]] = [shuffled[j], shuffled[i]];
    }
    onPlayTrack(shuffled[0], shuffled);
  }
</script>

<section
  class="genre-view"
  aria-label={t('genre.viewAria', { name: genreLabel })}
>
  <header class="genre-topbar">
    <button type="button" class="topbar-btn" onclick={onBack}>
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M15 18 9 12l6-6" />
      </svg>
      <span>{t('common.back')}</span>
    </button>
    <button
      type="button"
      class="topbar-btn"
      onclick={() => {
        if (!loading) onRefresh();
      }}
      aria-disabled={loading}
      aria-busy={loading}
      aria-label={t('genre.refreshAria')}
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

  <div class="genre-content">
    {#if error && overview}
      <div class="status-banner status-banner-error" role="alert">
        <div class="status-banner-copy">
          <p class="status-banner-title">{t('genre.refreshErrorTitle')}</p>
          <p class="status-banner-sub">{error}</p>
        </div>
        <button type="button" class="topbar-btn" onclick={onRefresh} disabled={loading}>
          {t('common.retry')}
        </button>
      </div>
    {/if}

    {#if overview?.isStaleOffline}
      <div class="status-banner" role="status" aria-live="polite">
        <div class="status-banner-copy">
          <p class="status-banner-title">{t('genre.offlineCachedTitle')}</p>
          <p class="status-banner-sub">
            {t('genre.offlineCachedSub')}
            {#if cachedAtLabel}
              <span class="sep">·</span>
              <span class="num">{t('genre.cachedAt', { time: cachedAtLabel })}</span>
            {/if}
          </p>
        </div>
        <button type="button" class="topbar-btn" onclick={onRefresh} disabled={loading}>
          {t('common.retry')}
        </button>
      </div>
    {:else if overview?.partialError}
      <div class="status-banner" role="status" aria-live="polite">
        <div class="status-banner-copy">
          <p class="status-banner-sub">
            {t('genre.partialNotice')}
            {#if overview.partialError.trim().length > 0}
              <span class="sep">·</span>
              <span>{decodeRustMessage(overview.partialError)}</span>
            {/if}
          </p>
        </div>
        <button type="button" class="topbar-btn" onclick={onRefresh} disabled={loading}>
          {t('common.retry')}
        </button>
      </div>
    {/if}

    {#if loading && !overview}
      <div class="skeleton-list" role="status" aria-live="polite" aria-label={t('genre.loadingAria')}>
        <div class="skeleton-hero"></div>
        <div class="skeleton-grid">
          {#each [0, 1, 2, 3] as n (n)}
            <div class="skeleton-card"></div>
          {/each}
        </div>
        {#each [0, 1, 2, 3, 4] as n (n)}
          <div class="skeleton-row"></div>
        {/each}
      </div>
    {:else if error && !overview}
      <div class="state-box" role="alert">
        <p class="state-title state-error">{t('genre.loadErrorTitle')}</p>
        <p class="state-sub">{error}</p>
        <button type="button" class="primary-btn" onclick={onRefresh}>
          {t('common.retry')}
        </button>
      </div>
    {:else if tracks.length === 0 && playlists.length === 0 && albums.length === 0}
      <div class="state-box">
        <p class="state-title">{t('genre.emptyTitle')}</p>
        <p class="state-sub">{t('genre.emptySub')}</p>
        <button type="button" class="primary-btn" onclick={onRefresh}>
          {t('common.retry')}
        </button>
      </div>
    {:else}
      <div class="hero-row">
        <span class={['hero-art', heroCovers.length === 4 && 'hero-art-mosaic']}>
          {#if heroCovers.length === 4}
            {#each heroCovers as url (url)}
              <img
                src={url}
                alt=""
                loading="lazy"
                decoding="async"
                onerror={() => (brokenImages[`hero::${genreId}::${url}`] = true)}
              />
            {/each}
          {:else if heroCovers.length >= 1}
            <img
              src={heroCovers[0]}
              alt=""
              loading="lazy"
              decoding="async"
              onerror={() => (brokenImages[`hero::${genreId}::${heroCovers[0]}`] = true)}
            />
          {:else}
            <span class="art-fallback" aria-hidden="true">
              <svg width="36" height="36" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.4">
                <path d="M9 18V5l12-2v13" />
                <circle cx="6" cy="18" r="3" />
                <circle cx="18" cy="16" r="3" />
              </svg>
            </span>
          {/if}
        </span>

        <div class="hero-meta">
          <span class="hero-kind">{t('genre.eyebrow')}</span>
          <h1 class="hero-title">{genreLabel}</h1>
          <p class="hero-sub">
            {genreSubtitle}
            {#if tracks.length > 0}
              <span class="sep">·</span>
              <span class="num">{t('common.tracks', { count: tracks.length })}</span>
            {/if}
            {#if playlists.length > 0}
              <span class="sep">·</span>
              <span class="num">{t('common.playlists', { count: playlists.length })}</span>
            {/if}
          </p>
          {#if tracks.length > 0}
            <div class="hero-actions">
              <button
                type="button"
                class="primary-btn"
                onclick={() => onPlayTrack(tracks[0], tracks)}
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <path d="M7 5.2v13.6L19 12 7 5.2z" />
                </svg>
                <span>{t('common.play')}</span>
              </button>
              <button
                type="button"
                class="secondary-btn"
                onclick={shuffleAndPlay}
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="m18 14 4 4-4 4" />
                  <path d="m18 2 4 4-4 4" />
                  <path d="M2 18h1.973a4 4 0 0 0 3.3-1.7l5.454-8.6a4 4 0 0 1 3.3-1.7H22" />
                  <path d="M2 6h1.972a4 4 0 0 1 3.6 2.2" />
                  <path d="M22 18h-6.041a4 4 0 0 1-3.3-1.8l-.359-.45" />
                </svg>
                <span>{t('detail.shuffle')}</span>
              </button>
            </div>
          {/if}
        </div>
      </div>

      {#if playlists.length > 0}
        <section class="genre-section" aria-label={t('genre.playlistsSection')}>
          <h2 class="section-heading">{t('genre.playlistsSection')}</h2>
          <div class="card-grid">
            {#each playlists as pl (pl.id)}
              <article class="media-card-wrap">
                <div class="card-art-wrap">
                  <button
                    type="button"
                    class="card-art-btn"
                    onclick={() => onOpenPlaylist(pl)}
                    aria-label={t('genre.openPlaylistAria', { title: pl.title })}
                  >
                    <span class="card-art">
                      {#if pl.coverUrl && !brokenImages[imgKey('pl', pl.id, pl.coverUrl)]}
                        <img
                          src={pl.coverUrl}
                          alt=""
                          loading="lazy"
                          decoding="async"
                          onerror={() =>
                            (brokenImages[imgKey('pl', pl.id, pl.coverUrl)] = true)}
                        />
                      {:else}
                        <span class="art-fallback" aria-hidden="true">
                          <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
                            <path d="M9 18V5l12-2v13" />
                            <circle cx="6" cy="18" r="3" />
                            <circle cx="18" cy="16" r="3" />
                          </svg>
                        </span>
                      {/if}
                    </span>
                  </button>
                  <button
                    type="button"
                    class="quick-play-btn"
                    aria-label={t('genre.playPlaylistAria', { title: pl.title })}
                    title={t('genre.playPlaylistAria', { title: pl.title })}
                    onclick={(e) => {
                      e.stopPropagation();
                      onPlayPlaylist(pl);
                    }}
                  >
                    <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                      <path d="M7 5.2v13.6L19 12 7 5.2z" />
                    </svg>
                  </button>
                </div>
                <button
                  type="button"
                  class="card-title-btn"
                  onclick={() => onOpenPlaylist(pl)}
                >
                  {pl.title}
                </button>
                <span class="card-sub num">
                  {#if pl.trackCount > 0}
                    {t('common.tracks', { count: pl.trackCount })}
                  {:else if pl.creator}
                    {pl.creator}
                  {/if}
                </span>
              </article>
            {/each}
          </div>
        </section>
      {/if}

      {#if tracks.length > 0}
        <section class="genre-section" aria-label={t('genre.tracksSection')}>
          <h2 class="section-heading">{t('genre.tracksSection')}</h2>
          <ul class="track-list">
            {#each tracks as track, index (track.id)}
              <li class={['track-row-wrap', track.id === activeTrackId && 'active', track.id === activeTrackId && isPlaying && 'playing']}>
                <button
                  type="button"
                  class="track-play-trigger"
                  tabindex="-1"
                  aria-hidden="true"
                  onclick={() => onPlayTrack(track, tracks)}
                >
                  <span class="track-index" aria-hidden="true">
                    {#if track.id === activeTrackId && isPlaying}
                      <PlayingBars playing={true} color="var(--stave-accent)" size={12} />
                    {:else}
                      <span class="index-num">{index + 1}</span>
                      <span class="index-play">
                        <svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor">
                          <path d="M7 5.2v13.6L19 12 7 5.2z" />
                        </svg>
                      </span>
                    {/if}
                  </span>
                  <span class="track-thumb">
                    {#if track.coverUrl && !brokenImages[imgKey('trk', track.id, track.coverUrl)]}
                      <img
                        src={track.coverUrl}
                        alt=""
                        loading="lazy"
                        decoding="async"
                        onerror={() =>
                          (brokenImages[imgKey('trk', track.id, track.coverUrl)] = true)}
                      />
                    {:else}
                      <span class="thumb-fallback" aria-hidden="true">
                        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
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
                    onclick={() => onPlayTrack(track, tracks)}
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
                        onclick={() =>
                          onOpenAlbum({
                            id: track.albumId ?? '',
                            title: track.album,
                            artist: track.artist,
                            coverUrl: track.coverUrl,
                            releaseYear: '',
                            recordType: 'album',
                            tracks: [],
                          })}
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
                  onOpenAlbum={(albumId, albumTitle, artistName) =>
                    onOpenAlbum({
                      id: albumId ?? '',
                      title: albumTitle,
                      artist: artistName,
                      coverUrl: track.coverUrl,
                      releaseYear: '',
                      recordType: 'album',
                      tracks: [],
                    })}
                />
              </li>
            {/each}
          </ul>
        </section>
      {/if}

      {#if albums.length > 0}
        <section class="genre-section" aria-label={t('genre.albumsSection')}>
          <h2 class="section-heading">{t('genre.albumsSection')}</h2>
          <div class="card-grid">
            {#each albums as album (album.id)}
              <button
                type="button"
                class="album-card"
                onclick={() => onOpenAlbum(album)}
              >
                <span class="card-art">
                  {#if album.coverUrl && !brokenImages[imgKey('alb', album.id, album.coverUrl)]}
                    <img
                      src={album.coverUrl}
                      alt=""
                      loading="lazy"
                      decoding="async"
                      onerror={() =>
                        (brokenImages[imgKey('alb', album.id, album.coverUrl)] = true)}
                    />
                  {:else}
                    <span class="art-fallback" aria-hidden="true">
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
        </section>
      {/if}
    {/if}
  </div>
</section>

<style>
  .genre-view {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    min-block-size: 0;
    background-color: var(--stave-bg);
  }

  .genre-topbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    min-inline-size: 0;
    gap: var(--stave-space-3);
    padding: var(--stave-space-4) var(--stave-space-6) var(--stave-space-2);
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
    flex-shrink: 0;
  }

  .topbar-btn {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1);
    padding: 6px var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    font-size: var(--stave-text-base);
    font-weight: 600;
    cursor: pointer;
    flex-shrink: 0;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .topbar-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
  }

  .topbar-btn:disabled,
  .topbar-btn[aria-disabled='true'] {
    opacity: 0.6;
    cursor: not-allowed;
  }

  .spin {
    animation: stave-spin 0.9s linear infinite;
  }

  @keyframes stave-spin {
    to {
      transform: rotate(360deg);
    }
  }

  .genre-content {
    flex: 1;
    min-block-size: 0;
    overflow-y: auto;
    padding: var(--stave-space-3) var(--stave-space-6) var(--stave-space-6);
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-6);
  }

  .genre-content > :global(*) {
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
  }

  .status-banner {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: var(--stave-space-3) var(--stave-space-4);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-hero);
    background-color: var(--stave-surface);
  }

  .status-banner-copy {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
    min-inline-size: 0;
  }

  .status-banner-title {
    margin: 0;
    font-size: var(--stave-text-base);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .status-banner-error {
    border-color: var(--stave-destructive);
  }

  .status-banner-error .status-banner-title {
    color: var(--stave-destructive);
  }

  .status-banner-sub {
    margin: 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    overflow-wrap: anywhere;
  }

  .hero-row {
    display: flex;
    align-items: flex-end;
    gap: var(--stave-space-6);
    flex-wrap: wrap;
  }

  .hero-art {
    inline-size: min(192px, 100%);
    aspect-ratio: 1;
    block-size: auto;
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

  .hero-art-mosaic {
    display: grid;
    grid-template-columns: 1fr 1fr;
    grid-template-rows: 1fr 1fr;
  }

  .hero-art img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
  }

  .art-fallback {
    display: inline-flex;
    color: var(--stave-text-tertiary);
  }

  .hero-meta {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
    min-inline-size: 0;
    flex: 1 1 220px;
  }

  .hero-kind {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.08em;
    color: var(--stave-text-tertiary);
  }

  .hero-title {
    margin: 0;
    font-size: var(--stave-text-2xl);
    font-weight: 700;
    letter-spacing: -0.025em;
    color: var(--stave-text-hero);
  }

  .hero-sub {
    margin: 0;
    display: flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    flex-wrap: wrap;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .hero-actions {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    margin-block-start: var(--stave-space-1);
    flex-wrap: wrap;
  }

  .primary-btn,
  .secondary-btn {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    padding: 8px var(--stave-space-4);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-base);
    font-weight: 600;
    cursor: pointer;
    transition: opacity var(--stave-dur-micro) var(--stave-ease-out), background-color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .primary-btn {
    border: 0;
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .primary-btn:hover {
    opacity: 0.9;
  }

  .secondary-btn {
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
  }

  .secondary-btn:hover {
    background-color: var(--stave-surface-elevated);
  }

  .genre-section {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
    min-inline-size: 0;
  }

  .section-heading {
    margin: 0;
    font-size: 17px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: var(--stave-text-hero);
  }

  .card-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(164px, 1fr));
    gap: var(--stave-space-4);
  }

  .media-card-wrap {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: var(--stave-space-1-5);
    min-inline-size: 0;
    content-visibility: auto;
    contain-intrinsic-size: auto 220px;
  }

  .card-art-wrap {
    position: relative;
    inline-size: 100%;
  }

  .card-art-btn {
    display: block;
    inline-size: 100%;
    padding: 0;
    border: 0;
    background: transparent;
    cursor: pointer;
  }

  .quick-play-btn {
    position: absolute;
    inset-block-end: 10px;
    inset-inline-end: 10px;
    inline-size: 34px;
    block-size: 34px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    padding: 0;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    box-shadow: var(--stave-shadow-card);
    opacity: 0;
    transform: translateY(4px);
    cursor: pointer;
    transition: opacity var(--stave-dur-fast) var(--stave-ease-out), transform var(--stave-dur-fast) var(--stave-ease-out);
  }

  .card-art-wrap:hover .quick-play-btn,
  .card-art-wrap:focus-within .quick-play-btn {
    opacity: 1;
    transform: none;
  }

  .album-card {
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

  .card-art img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
    transition: transform var(--stave-dur-normal) var(--stave-ease-out);
  }

  @media (prefers-reduced-motion: no-preference) {
    .media-card-wrap:hover .card-art img,
    .album-card:hover .card-art img {
      transform: scale(1.03);
    }
  }

  .card-title-btn,
  .card-title {
    inline-size: 100%;
    padding: 0;
    border: 0;
    background: transparent;
    font-size: var(--stave-text-base);
    font-weight: 700;
    color: var(--stave-text-hero);
    text-align: start;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .card-title-btn {
    cursor: pointer;
  }

  .card-title-btn:hover {
    text-decoration: underline;
  }

  .card-sub {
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
    gap: var(--stave-space-0-5);
  }

  .track-row-wrap {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    padding: 7px 10px;
    border-radius: var(--stave-radius-mini-thumb);
    border-block-end: 0.5px solid var(--stave-hairline);
    min-inline-size: 0;
    transition: background-color var(--stave-dur-micro) ease-out;
    content-visibility: auto;
    contain-intrinsic-size: auto 56px;
  }

  .track-row-wrap:hover,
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
    padding: 2px;
    border: 0;
    background: transparent;
    color: var(--stave-text-primary);
    cursor: pointer;
    flex-shrink: 0;
  }

  .track-index {
    inline-size: 24px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-size: var(--stave-text-sm);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
  }

  .index-play {
    display: none;
    color: var(--stave-text-hero);
  }

  .track-row-wrap:hover .index-num,
  .track-row-wrap:focus-within .index-num {
    display: none;
  }

  .track-row-wrap:hover .index-play,
  .track-row-wrap:focus-within .index-play {
    display: inline-flex;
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
    min-inline-size: 0;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 1px;
  }

  .track-title-btn {
    max-inline-size: 100%;
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-hero);
    font-size: var(--stave-text-md);
    font-weight: 600;
    text-align: start;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    cursor: pointer;
  }

  .track-title-btn:hover {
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
    font-size: inherit;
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
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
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
    min-block-size: 240px;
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

  .skeleton-list {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
  }

  .skeleton-hero {
    block-size: 192px;
    border-radius: var(--stave-radius-hero);
    background-color: var(--stave-surface);
  }

  .skeleton-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(164px, 1fr));
    gap: var(--stave-space-4);
  }

  .skeleton-card {
    aspect-ratio: 1;
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface);
  }

  .skeleton-row {
    block-size: 56px;
    border-radius: var(--stave-radius-mini-thumb);
    background-color: var(--stave-surface);
  }

  .num {
    font-variant-numeric: tabular-nums;
  }

  @media (prefers-reduced-motion: no-preference) {
    .skeleton-hero,
    .skeleton-card,
    .skeleton-row {
      animation: stave-pulse 1.3s ease-in-out infinite alternate;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .spin,
    .skeleton-hero,
    .skeleton-card,
    .skeleton-row {
      animation: none;
    }

    .topbar-btn,
    .primary-btn,
    .secondary-btn,
    .quick-play-btn,
    .card-art img,
    .thumb-play-overlay {
      transition: none;
    }
  }
</style>
