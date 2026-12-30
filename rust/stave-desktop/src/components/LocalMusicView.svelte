<script lang="ts">
  import { formatDuration } from '../lib/audioMath';
  import { fmtDateTime, fmtDecimal, t } from '../lib/i18n/index.svelte';
  import type { LocalFolder, LocalScanSummary, LocalTrackEntry, Track } from '../lib/types';
  import PlayingBars from './PlayingBars.svelte';
  import TrackActionMenu from './TrackActionMenu.svelte';

  interface Props {
    folders: LocalFolder[];
    entries: LocalTrackEntry[];
    likedIds: ReadonlySet<string>;
    activeTrackId: string | null;
    isPlaying: boolean;
    scanning: boolean;
    lastScanSummary: LocalScanSummary | null;
    scanError: string | null;
    onAddFolder: () => void;
    onRescan: () => void;
    onRemoveFolder: (folderId: number) => void;
    onPlayTrack: (track: Track, queue: Track[]) => void;
    onPlayNext: (track: Track) => void;
    onAddToQueue: (track: Track) => void;
    onStartRadio: (track: Track) => void;
    onOpenArtist: (artistId: string | null, artistName: string) => void;
    onOpenAlbum: (albumId: string | null, albumTitle: string, artistName: string) => void;
    onToggleLike: (track: Track) => void;
    onOpenAddToPlaylist: (track: Track) => void;
    onAddToParty?: (track: Track) => void;
  }

  let {
    folders,
    entries,
    likedIds,
    activeTrackId,
    isPlaying,
    scanning,
    lastScanSummary,
    scanError,
    onAddFolder,
    onRescan,
    onRemoveFolder,
    onPlayTrack,
    onPlayNext,
    onAddToQueue,
    onStartRadio,
    onOpenArtist,
    onOpenAlbum,
    onToggleLike,
    onOpenAddToPlaylist,
    onAddToParty,
  }: Props = $props();

  let brokenCovers: Record<string, boolean> = $state({});

  const localQueue = $derived(entries.map((entry) => entry.track));

  function formatReplayGain(db: number | null): string {
    if (db === null || !Number.isFinite(db)) return '';
    return `RG ${db > 0 ? '+' : ''}${fmtDecimal(db, 1)} dB`;
  }

  function coverKey(track: Track): string {
    return `${track.id}::${track.coverUrl}`;
  }

  function monogram(title: string): string {
    const trimmed = title.trim();
    return trimmed.length > 0 ? trimmed.charAt(0).toUpperCase() : 'S';
  }
</script>

<div class="local-view">
  <div class="local-toolbar">
    <div class="toolbar-info">
      <h3 class="sub-heading">{t('local.foldersTitle')}</h3>
      <p class="sub-meta">
        <span class="num">{t('common.folders', { count: folders.length })}</span> · <span class="num">{t('common.tracks', { count: entries.length })}</span> {t('local.indexedSuffix')}
      </p>
    </div>
    <div class="toolbar-actions">
      <button
        type="button"
        class="secondary-btn"
        onclick={onRescan}
        disabled={scanning || folders.length === 0}
      >
        {scanning ? t('settings.local.scanning') : t('settings.local.rescan')}
      </button>
      <button
        type="button"
        class="primary-btn"
        onclick={onAddFolder}
        disabled={scanning}
      >
        {t('local.addFolder')}
      </button>
    </div>
  </div>

  {#if scanError}
    <p class="error-banner" role="alert">{scanError}</p>
  {/if}

  {#if lastScanSummary}
    <div class="summary-banner" role="status" aria-live="polite">
      <span class="summary-title">{t('local.lastScanPrefix')}</span>
      <span class="num">{t('local.scanAdded', { count: lastScanSummary.added })}</span>
      <span class="sep">·</span>
      <span class="num">{t('local.scanUpdated', { count: lastScanSummary.updated })}</span>
      <span class="sep">·</span>
      <span class="num">{t('local.scanUnchanged', { count: lastScanSummary.unchanged })}</span>
      <span class="sep">·</span>
      <span class="num">{t('local.scanRematched', { count: lastScanSummary.rematched })}</span>
      <span class="sep">·</span>
      <span class="num">{t('local.scanRemoved', { count: lastScanSummary.removed })}</span>
      {#if lastScanSummary.errors > 0}
        <span class="sep">·</span>
        <span class="num error-text">{t('local.scanErrors', { count: lastScanSummary.errors })}</span>
      {/if}
    </div>
  {/if}

  {#if folders.length === 0}
    <div class="empty-box">
      <p class="empty-title">{t('local.noFoldersTitle')}</p>
      <p class="empty-sub">{t('local.noFoldersSub')}</p>
      <button type="button" class="primary-btn" onclick={onAddFolder} disabled={scanning}>
        {t('local.addFolder')}
      </button>
    </div>
  {:else}
    <ul class="folder-list" aria-label={t('local.monitoredFoldersAria')}>
      {#each folders as folder (folder.id)}
        <li class="folder-row">
          <div class="folder-icon" aria-hidden="true">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z" />
            </svg>
          </div>
          <div class="folder-meta">
            <span class="folder-path">{folder.path}</span>
            <span class="folder-sub">
              {#if folder.lastScannedAt}
                {t('local.lastScannedAt', { dateTime: fmtDateTime(folder.lastScannedAt) })}
              {:else}
                {t('local.pendingScan')}
              {/if}
            </span>
          </div>
          <button
            type="button"
            class="remove-btn"
            onclick={() => onRemoveFolder(folder.id)}
            disabled={scanning}
            aria-label={t('local.removeFolderAria', { path: folder.path })}
          >
            {t('common.remove')}
          </button>
        </li>
      {/each}
    </ul>
  {/if}

  {#if entries.length > 0}
    <div class="tracks-header">
      <h3 class="sub-heading">{t('local.tracksHeading')}</h3>
      <button
        type="button"
        class="secondary-btn"
        onclick={() => onPlayTrack(localQueue[0], localQueue)}
      >
        {t('library.playAll')}
      </button>
    </div>

    <ul class="track-list" aria-label={t('local.tracksAria')}>
      {#each entries as entry, index (entry.track.id)}
        <li class={['track-row-wrap', entry.track.id === activeTrackId && 'active', entry.track.id === activeTrackId && isPlaying && 'playing']}>
          <button
            type="button"
            class="track-play-trigger"
            tabindex="-1"
            aria-hidden="true"
            onclick={() => onPlayTrack(entry.track, localQueue)}
          >
            <span class="track-index" aria-hidden="true">
              {index + 1}
            </span>
            <span class="track-thumb">
              {#if entry.track.coverUrl && !brokenCovers[coverKey(entry.track)]}
                <img
                  src={entry.track.coverUrl}
                  alt=""
                  loading="lazy"
                  decoding="async"
                  onerror={() => (brokenCovers[coverKey(entry.track)] = true)}
                />
              {:else}
                <span class="thumb-monogram" aria-hidden="true">{monogram(entry.track.title)}</span>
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
              onclick={() => onPlayTrack(entry.track, localQueue)}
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
              {#if entry.track.album}
                <span class="sep" aria-hidden="true">·</span>
                <button
                  type="button"
                  class="meta-link"
                  onclick={() =>
                    onOpenAlbum(entry.track.albumId, entry.track.album, entry.track.artist)}
                >
                  {entry.track.album}
                </button>
              {/if}
            </div>
          </div>
          {#if entry.replaygainDb !== null && Number.isFinite(entry.replaygainDb)}
            <span class="rg-badge">{formatReplayGain(entry.replaygainDb)}</span>
          {/if}
          <span class="track-duration">{formatDuration(entry.track.durationSeconds)}</span>
          <TrackActionMenu
            track={entry.track}
            liked={likedIds.has(entry.track.id)}
            {onPlayNext}
            {onAddToQueue}
            {onStartRadio}
            {onToggleLike}
            {onOpenAddToPlaylist}
            {onAddToParty}
            {onOpenArtist}
            {onOpenAlbum}
          />
        </li>
      {/each}
    </ul>
  {:else if folders.length > 0}
    <div class="empty-box">
      <p class="empty-title">{t('local.noAudioTitle')}</p>
      <p class="empty-sub">{t('local.noAudioSub')}</p>
    </div>
  {/if}
</div>

<style>
  .local-view {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
  }

  .local-toolbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    flex-wrap: wrap;
  }

  .toolbar-info {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
  }

  .sub-heading {
    margin: 0;
    font-size: 15px;
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .sub-meta {
    margin: 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .toolbar-actions {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
  }

  .primary-btn,
  .secondary-btn,
  .remove-btn {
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
  .remove-btn:disabled {
    border-color: var(--stave-disabled-bg);
    background-color: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .secondary-btn,
  .remove-btn {
    border: 0.5px solid var(--stave-hairline-strong);
    background: transparent;
    color: var(--stave-text-primary);
    transition: background-color var(--stave-dur-fast) ease-out, border-color var(--stave-dur-fast) ease-out, color var(--stave-dur-fast) ease-out;
  }

  .secondary-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
  }

  .remove-btn:hover:not(:disabled) {
    border-color: var(--stave-destructive);
    color: var(--stave-destructive);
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

  .error-text {
    color: var(--stave-destructive);
    font-weight: 700;
  }

  .folder-list {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .folder-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    padding: var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface);
  }

  .folder-icon {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 32px;
    block-size: 32px;
    border-radius: var(--stave-radius-thumb);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-secondary);
    flex-shrink: 0;
  }

  .folder-meta {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    flex: 1;
    gap: var(--stave-space-0-5);
  }

  .folder-path {
    font-size: var(--stave-text-base);
    font-weight: 600;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .folder-sub {
    font-size: var(--stave-text-xs);
    color: var(--stave-text-secondary);
    font-variant-numeric: tabular-nums;
  }

  .tracks-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding-block-start: var(--stave-space-3);
    border-block-start: 0.5px solid var(--stave-hairline);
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

  .thumb-monogram {
    font-size: 15px;
    font-weight: 700;
    color: var(--stave-text-secondary);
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

  .rg-badge {
    padding: 2px var(--stave-space-2);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-xs);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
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

  .num {
    font-variant-numeric: tabular-nums;
  }

  @media (prefers-reduced-motion: reduce) {
    .track-row-wrap,
    .thumb-play-overlay,
    button {
      transition: none;
      animation: none;
    }
  }
</style>
