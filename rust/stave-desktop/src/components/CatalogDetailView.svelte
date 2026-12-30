<script lang="ts">
  import { formatDuration } from '../lib/audioMath';
  import { localizeDailyMix } from '../lib/i18n/catalogLabels';
  import { fmtNumber, t } from '../lib/i18n/index.svelte';
  import type { Album, Artist, ArtistDetails, DailyMix, Playlist, Track } from '../lib/types';
  import PlayingBars from './PlayingBars.svelte';
  import TrackActionMenu from './TrackActionMenu.svelte';

  interface Props {
    kind: 'album' | 'artist' | 'mix' | 'playlist';
    album: Album | null;
    artistDetails: ArtistDetails | null;
    mix?: DailyMix | null;
    catalogPlaylist?: Playlist | null;
    loading: boolean;
    error: string | null;
    isAlbumSaved: boolean;
    isArtistFollowed?: boolean;
    likedIds: ReadonlySet<string>;
    downloadedIds?: ReadonlySet<string>;
    downloadingIds?: ReadonlySet<string>;
    activeTrackId: string | null;
    isPlaying: boolean;
    onBack: () => void;
    onPlayTrack: (track: Track, queue: Track[]) => void;
    onPlayNext: (track: Track) => void;
    onAddToQueue: (track: Track) => void;
    onStartRadio: (track: Track) => void;
    onToggleLike: (track: Track) => void;
    onOpenAddToPlaylist: (track: Track) => void;
    onToggleSaveAlbum: (album: Album) => void;
    onToggleFollowArtist?: (artist: Artist) => void;
    onDownloadAlbum?: (album: Album) => void;
    onDownloadMix?: (mix: DailyMix) => void;
    onDownloadPlaylist?: (playlist: Playlist) => void;
    onDownloadTrack?: (track: Track) => void;
    onRemoveDownload?: (track: Track) => void;
    onAddToParty?: (track: Track) => void;
    onOpenAlbum: (album: Album) => void;
    onOpenArtist: (artistId: string | null, artistName: string) => void;
  }

  let {
    kind,
    album,
    artistDetails,
    mix = null,
    catalogPlaylist = null,
    loading,
    error,
    isAlbumSaved,
    isArtistFollowed = false,
    likedIds,
    downloadedIds = new Set(),
    downloadingIds = new Set(),
    activeTrackId,
    isPlaying,
    onBack,
    onPlayTrack,
    onPlayNext,
    onAddToQueue,
    onStartRadio,
    onToggleLike,
    onOpenAddToPlaylist,
    onToggleSaveAlbum,
    onToggleFollowArtist,
    onDownloadAlbum,
    onDownloadMix,
    onDownloadPlaylist,
    onDownloadTrack,
    onRemoveDownload,
    onAddToParty,
    onOpenAlbum,
    onOpenArtist,
  }: Props = $props();

  let brokenImages: Record<string, boolean> = $state({});

  const tracks = $derived(
    kind === 'album'
      ? (album?.tracks ?? [])
      : kind === 'mix'
        ? (mix?.tracks ?? [])
        : kind === 'playlist'
          ? (catalogPlaylist?.tracks ?? [])
          : (artistDetails?.topTracks ?? []),
  );
  const artistAlbums = $derived(
    kind === 'artist' ? (artistDetails?.albums ?? []) : [],
  );
  const mixHeroCovers = $derived.by(() => {
    if (kind !== 'mix' || !mix) return [] as string[];
    const out: string[] = [];
    const seen = new Set<string>();
    for (const t of mix.tracks) {
      const url = t.coverUrl?.trim();
      if (!url || seen.has(url) || brokenImages[`mix-hero::${mix.id}::${url}`]) continue;
      seen.add(url);
      out.push(url);
      if (out.length === 4) break;
    }
    return out;
  });

  const localizedMix = $derived(mix ? localizeDailyMix(mix) : null);

  function imgKey(scope: string, id: string, url: string): string {
    return `${scope}::${id}::${url}`;
  }

  function shuffleAndPlayTracks(): void {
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
  class="detail-view"
  aria-label={kind === 'album' ? (album?.title || t('detail.albumFallbackAria')) : kind === 'mix' ? (localizedMix?.title || t('detail.mixFallbackAria')) : kind === 'playlist' ? (catalogPlaylist?.title || t('detail.playlistFallbackAria')) : (artistDetails?.artist.name || t('detail.artistFallbackAria'))}
>
  <header class="detail-topbar">
    <button type="button" class="back-btn" onclick={onBack}>
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M15 18 9 12l6-6" />
      </svg>
      <span>{t('common.back')}</span>
    </button>
  </header>

  <div class="detail-content">
    {#if loading && tracks.length === 0 && !album && !artistDetails && !mix && !catalogPlaylist}
      <div class="skeleton-list" role="status" aria-live="polite" aria-label={t('detail.loadingAria')}>
        <div class="skeleton-hero"></div>
        {#each [0, 1, 2, 3, 4] as n (n)}
          <div class="skeleton-row"></div>
        {/each}
      </div>
    {:else if error && tracks.length === 0}
      <div class="state-box" role="alert">
        <p class="state-title state-error">{t('detail.loadErrorTitle')}</p>
        <p class="state-sub">{error}</p>
      </div>
    {:else}
      {#if kind === 'album' && album}
        <div class="hero-row">
          <span class="hero-art">
            {#if album.coverUrl && !brokenImages[imgKey('alb-hero', album.id, album.coverUrl)]}
              <img
                src={album.coverUrl}
                alt=""
                loading="lazy"
                decoding="async"
                onerror={() =>
                  (brokenImages[imgKey('alb-hero', album.id, album.coverUrl)] = true)}
              />
            {:else}
              <span class="art-fallback" aria-hidden="true">
                <svg width="36" height="36" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.4">
                  <circle cx="12" cy="12" r="9" />
                  <circle cx="12" cy="12" r="2.5" />
                </svg>
              </span>
            {/if}
          </span>
          <div class="hero-meta">
            <span class="hero-kind">{album.recordType || t('detail.albumKind')}</span>
            <h1 class="hero-title">{album.title}</h1>
            <div class="hero-sub-row">
              {#if album.artist}
                <button
                  type="button"
                  class="meta-link hero-artist"
                  onclick={() => onOpenArtist(null, album.artist)}
                >
                  {album.artist}
                </button>
              {/if}
              {#if album.releaseYear}
                <span class="sep">·</span>
                <span class="num">{album.releaseYear}</span>
              {/if}
              {#if tracks.length > 0}
                <span class="sep">·</span>
                <span class="num">{t('common.tracks', { count: tracks.length })}</span>
              {/if}
            </div>
            <div class="hero-actions">
              <button
                type="button"
                class="primary-btn"
                disabled={tracks.length === 0}
                onclick={() => {
                  if (tracks.length > 0) onPlayTrack(tracks[0], tracks);
                }}
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <path d="M7 5.2v13.6L19 12 7 5.2z" />
                </svg>
                <span>{t('library.playAll')}</span>
              </button>
              <button
                type="button"
                class={['secondary-btn', isAlbumSaved && 'saved']}
                aria-pressed={isAlbumSaved}
                onclick={() => onToggleSaveAlbum(album)}
              >
                {#if isAlbumSaved}
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                    <path d="M20 6 9 17l-5-5" />
                  </svg>
                  <span>{t('detail.saved')}</span>
                {:else}
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                    <path d="M12 5v14M5 12h14" />
                  </svg>
                  <span>{t('detail.saveAlbum')}</span>
                {/if}
              </button>
              {#if onDownloadAlbum && album.tracks.length > 0}
                <button
                  type="button"
                  class="secondary-btn"
                  onclick={() => onDownloadAlbum(album)}
                >
                  <span>{t('detail.downloadAlbum')}</span>
                </button>
              {/if}
            </div>
          </div>
        </div>
      {:else if kind === 'artist' && artistDetails}
        <div class="hero-row">
          <span class="hero-art hero-art-round">
            {#if artistDetails.artist.imageUrl && !brokenImages[imgKey('art-hero', artistDetails.artist.id, artistDetails.artist.imageUrl)]}
              <img
                src={artistDetails.artist.imageUrl}
                alt=""
                loading="lazy"
                decoding="async"
                onerror={() =>
                  (brokenImages[imgKey('art-hero', artistDetails.artist.id, artistDetails.artist.imageUrl)] = true)}
              />
            {:else}
              <span class="art-fallback" aria-hidden="true">
                <svg width="36" height="36" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.4">
                  <circle cx="12" cy="8" r="4" />
                  <path d="M4 20c1.5-4 14.5-4 16 0" />
                </svg>
              </span>
            {/if}
          </span>
          <div class="hero-meta">
            <span class="hero-kind">{t('detail.artistKind')}</span>
            <h1 class="hero-title">{artistDetails.artist.name}</h1>
            <p class="hero-sub-text">
              {#if artistDetails.artist.monthlyListeners}
                {artistDetails.artist.monthlyListeners}
              {:else if artistDetails.artist.fanCount > 0}
                <span class="num">{t('search.fans', { count: artistDetails.artist.fanCount, formatted: fmtNumber(artistDetails.artist.fanCount) })}</span>
              {/if}
            </p>
            <div class="hero-actions">
              <button
                type="button"
                class="primary-btn"
                disabled={tracks.length === 0}
                onclick={() => {
                  if (tracks.length > 0) onPlayTrack(tracks[0], tracks);
                }}
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <path d="M7 5.2v13.6L19 12 7 5.2z" />
                </svg>
                <span>{t('detail.playTopTracks')}</span>
              </button>
              {#if onToggleFollowArtist}
                <button
                  type="button"
                  class={['secondary-btn', isArtistFollowed && 'saved']}
                  aria-pressed={isArtistFollowed}
                  onclick={() => onToggleFollowArtist(artistDetails.artist)}
                >
                  {#if isArtistFollowed}
                    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <path d="M20 6 9 17l-5-5" />
                    </svg>
                    <span>{t('detail.following')}</span>
                  {:else}
                    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                      <path d="M12 5v14M5 12h14" />
                    </svg>
                    <span>{t('detail.follow')}</span>
                  {/if}
                </button>
              {/if}
              <button
                type="button"
                class="secondary-btn"
                disabled={tracks.length === 0}
                onclick={() => {
                  if (tracks.length > 0) onStartRadio(tracks[0]);
                }}
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <circle cx="12" cy="12" r="2" />
                  <path d="M16.24 7.76a6 6 0 0 1 0 8.49M7.76 16.24a6 6 0 0 1 0-8.49" />
                  <path d="M19.07 4.93a10 10 0 0 1 0 14.14M4.93 19.07a10 10 0 0 1 0-14.14" />
                </svg>
                <span>{t('trackMenu.startRadio')}</span>
              </button>
            </div>
          </div>
        </div>
      {:else if kind === 'mix' && mix}
        <div class="hero-row">
          <span class={['hero-art', mixHeroCovers.length === 4 && 'hero-art-mosaic']}>
            {#if mixHeroCovers.length === 4}
              {#each mixHeroCovers as url (url)}
                <img
                  src={url}
                  alt=""
                  loading="lazy"
                  decoding="async"
                  onerror={() => (brokenImages[`mix-hero::${mix.id}::${url}`] = true)}
                />
              {/each}
            {:else if mixHeroCovers.length >= 1}
              <img
                src={mixHeroCovers[0]}
                alt=""
                loading="lazy"
                decoding="async"
                onerror={() => (brokenImages[`mix-hero::${mix.id}::${mixHeroCovers[0]}`] = true)}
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
            <span class="hero-kind">{localizedMix?.accentLabel ?? mix.accentLabel}</span>
            <h1 class="hero-title">{localizedMix?.title ?? mix.title}</h1>
            <p class="hero-sub-text">
              {localizedMix?.subtitle ?? mix.subtitle} · <span class="num">{t('common.tracks', { count: tracks.length })}</span>
            </p>
            <div class="hero-actions">
              <button
                type="button"
                class="primary-btn"
                disabled={tracks.length === 0}
                onclick={() => {
                  if (tracks.length > 0) onPlayTrack(tracks[0], tracks);
                }}
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <path d="M7 5.2v13.6L19 12 7 5.2z" />
                </svg>
                <span>{t('library.playAll')}</span>
              </button>
              {#if onDownloadMix && tracks.length > 0}
                <button
                  type="button"
                  class="secondary-btn"
                  onclick={() => onDownloadMix(mix)}
                >
                  <span>{t('detail.downloadMix')}</span>
                </button>
              {/if}
            </div>
          </div>
        </div>
      {:else if kind === 'playlist' && catalogPlaylist}
        <div class="hero-row">
          <span class="hero-art">
            {#if catalogPlaylist.coverUrl && !brokenImages[imgKey('pl-hero', catalogPlaylist.id, catalogPlaylist.coverUrl)]}
              <img
                src={catalogPlaylist.coverUrl}
                alt=""
                loading="lazy"
                decoding="async"
                onerror={() =>
                  (brokenImages[imgKey('pl-hero', catalogPlaylist.id, catalogPlaylist.coverUrl)] = true)}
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
            <span class="hero-kind">{t('detail.playlistKind')}</span>
            <h1 class="hero-title">{catalogPlaylist.title}</h1>
            <p class="hero-sub-text">
              {#if catalogPlaylist.description}
                {catalogPlaylist.description}
                <span class="sep">·</span>
              {/if}
              <span class="num">{t('common.tracks', { count: tracks.length > 0 ? tracks.length : catalogPlaylist.trackCount })}</span>
            </p>
            <div class="hero-actions">
              <button
                type="button"
                class="primary-btn"
                disabled={tracks.length === 0}
                onclick={() => {
                  if (tracks.length > 0) onPlayTrack(tracks[0], tracks);
                }}
              >
                <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                  <path d="M7 5.2v13.6L19 12 7 5.2z" />
                </svg>
                <span>{t('library.playAll')}</span>
              </button>
              <button
                type="button"
                class="secondary-btn"
                disabled={tracks.length === 0}
                onclick={shuffleAndPlayTracks}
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
              {#if onDownloadPlaylist && tracks.length > 0}
                <button
                  type="button"
                  class="secondary-btn"
                  onclick={() => onDownloadPlaylist(catalogPlaylist)}
                >
                  <span>{t('detail.downloadPlaylist')}</span>
                </button>
              {/if}
            </div>
          </div>
        </div>
      {/if}

      {#if error}
        <p class="inline-error" role="alert">{error}</p>
      {/if}

      <section class="detail-section" aria-label={kind === 'album' ? t('detail.albumTracksAria') : kind === 'mix' ? t('detail.mixTracksSection') : kind === 'playlist' ? t('detail.tracksSection') : t('detail.popularTracksSection')}>
        <h2 class="section-heading">{kind === 'album' || kind === 'playlist' ? t('detail.tracksSection') : kind === 'mix' ? t('detail.mixTracksSection') : t('detail.popularTracksSection')}</h2>
        {#if loading && tracks.length === 0}
          <div class="skeleton-list" role="status" aria-live="polite" aria-label={t('detail.loadingTracksAria')}>
            {#each [0, 1, 2, 3, 4] as n (n)}
              <div class="skeleton-row"></div>
            {/each}
          </div>
        {:else if tracks.length === 0}
          <p class="empty-note">{t('detail.noTracks')}</p>
        {:else}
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
                  {#if kind === 'artist' || kind === 'mix' || kind === 'playlist'}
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
                  {/if}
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
                    {#if track.album && (kind === 'artist' || kind === 'playlist')}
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
        {/if}
      </section>

      {#if kind === 'artist' && artistAlbums.length > 0}
        <section class="detail-section" aria-label={t('detail.discographyAria')}>
          <h2 class="section-heading">{t('detail.albumsAndSingles')}</h2>
          <div class="album-grid">
            {#each artistAlbums as item (item.id)}
              <button
                type="button"
                class="album-card"
                onclick={() => onOpenAlbum(item)}
              >
                <span class="album-card-art">
                  {#if item.coverUrl && !brokenImages[imgKey('disc', item.id, item.coverUrl)]}
                    <img
                      src={item.coverUrl}
                      alt=""
                      loading="lazy"
                      decoding="async"
                      onerror={() =>
                        (brokenImages[imgKey('disc', item.id, item.coverUrl)] = true)}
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
                <span class="album-card-title">{item.title}</span>
                <span class="album-card-sub">
                  {item.releaseYear || item.recordType}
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
  .detail-view {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    min-block-size: 0;
    background-color: var(--stave-bg);
  }

  .detail-topbar {
    display: flex;
    align-items: center;
    padding: var(--stave-space-4) var(--stave-space-6) var(--stave-space-2);
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
    flex-shrink: 0;
  }

  .back-btn {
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
    transition: background-color var(--stave-dur-fast) ease-out;
  }

  .back-btn:hover {
    background-color: var(--stave-surface-elevated);
  }

  .detail-content {
    flex: 1;
    min-block-size: 0;
    overflow-y: auto;
    padding: var(--stave-space-3) var(--stave-space-6) var(--stave-space-6);
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-6);
  }

  .detail-content > :global(*) {
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
  }

  .hero-row {
    display: flex;
    align-items: flex-end;
    gap: var(--stave-space-6);
    flex-wrap: wrap;
  }

  .hero-art {
    inline-size: min(200px, 100%);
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

  .hero-art-round {
    border-radius: var(--stave-radius-pill);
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
    letter-spacing: -0.02em;
    color: var(--stave-text-hero);
  }

  .hero-sub-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    flex-wrap: wrap;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .hero-sub-text {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .hero-artist {
    font-size: var(--stave-text-md);
    font-weight: 600;
    color: var(--stave-text-primary);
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
  }

  .primary-btn {
    border: 0;
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    transition: opacity var(--stave-dur-micro) var(--stave-ease-out), scale var(--stave-dur-micro) var(--stave-ease-out);
  }

  .primary-btn:hover:not(:disabled) {
    opacity: 0.9;
  }

  .secondary-btn {
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), scale var(--stave-dur-micro) var(--stave-ease-out);
  }

  .secondary-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
  }

  @media (prefers-reduced-motion: no-preference) {
    .primary-btn:active:not(:disabled),
    .secondary-btn:active:not(:disabled) {
      scale: 0.96;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .primary-btn,
    .secondary-btn,
    .album-card-art img {
      transition: none;
    }
  }

  .secondary-btn.saved {
    background-color: var(--stave-surface-elevated);
    border-color: var(--stave-accent);
    color: var(--stave-text-hero);
  }

  .primary-btn:disabled,
  .secondary-btn:disabled {
    opacity: 0.5;
    cursor: not-allowed;
  }

  .detail-section {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
  }

  .section-heading {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .skeleton-list {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .skeleton-hero {
    block-size: 148px;
    border-radius: var(--stave-radius-hero);
    background-color: var(--stave-surface);
    margin-block-end: var(--stave-space-3);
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
    .skeleton-hero,
    .skeleton-row {
      animation: stave-pulse 1.3s ease-in-out infinite alternate;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .track-list,
    .skeleton-hero,
    .skeleton-row {
      animation: none;
    }
  }

  .track-row-wrap {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    padding: 7px 10px;
    border-radius: var(--stave-radius-mini-thumb);
    border-block-end: 0.5px solid var(--stave-hairline);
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

  .album-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(160px, 1fr));
    gap: var(--stave-space-5) var(--stave-space-4);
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

  .album-card-art {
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

  .album-card-art img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
    transition: transform var(--stave-dur-normal) var(--stave-ease-out);
  }

  @media (prefers-reduced-motion: no-preference) {
    .album-card:hover .album-card-art img {
      transform: scale(1.03);
    }
  }

  .album-card-title {
    inline-size: 100%;
    font-size: var(--stave-text-base);
    font-weight: 700;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .album-card-sub {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .state-box {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    text-align: center;
    gap: var(--stave-space-2);
    min-block-size: 220px;
  }

  .state-title {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .state-error,
  .inline-error {
    color: var(--stave-destructive);
  }

  .inline-error {
    margin: 0;
    font-size: var(--stave-text-base);
    font-weight: 500;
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

  .hero-art-mosaic {
    display: grid;
    grid-template-columns: 1fr 1fr;
    grid-template-rows: 1fr 1fr;
  }

  .hero-art-mosaic img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
  }
</style>
