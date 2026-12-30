<script lang="ts">
  import { getLocale, t } from '../../lib/i18n/index.svelte';
  import {
    artistInitials,
    formatListeningTime,
    formatPercent,
    formatPlayCount,
    formatRankDelta,
  } from '../../lib/statsFormat';
  import type {
    AlbumListeningStat,
    ArtistListeningStat,
    Track,
    TrackListeningStat,
  } from '../../lib/types';

  interface Props {
    title: string;
    kind: 'artist' | 'track' | 'album';
    artists?: ArtistListeningStat[];
    tracks?: TrackListeningStat[];
    albums?: AlbumListeningStat[];
    activeTrackId?: string | null;
    columns?: 1 | 2;
    onOpenArtist?: (artistId: string | null, artistName: string) => void;
    onOpenAlbum?: (albumId: string | null, albumTitle: string, artistName: string) => void;
    onPlayTrack?: (track: Track, list: Track[]) => void;
  }

  let {
    title,
    kind,
    artists = [],
    tracks = [],
    albums = [],
    activeTrackId = null,
    columns = 1,
    onOpenArtist,
    onOpenAlbum,
    onPlayTrack,
  }: Props = $props();

  let broken: Record<string, boolean> = $state({});

  const locale = $derived(getLocale());
  const trackList = $derived(tracks.map((t) => t.track));
  const artistRows = $derived(
    artists.map((item, idx) => ({
      item,
      idx,
      deltaText: formatRankDelta(item.rankDelta, item.isNew, locale),
      imgKey: `a::${item.artist}::${item.imageUrl}`,
    })),
  );
  const trackRows = $derived(
    tracks.map((item, idx) => ({
      item,
      idx,
      deltaText: formatRankDelta(item.rankDelta, item.isNew, locale),
      imgKey: `t::${item.track.id}::${item.track.coverUrl}`,
      isActive: activeTrackId === item.track.id,
    })),
  );
  const albumRows = $derived(
    albums.map((item, idx) => ({
      item,
      idx,
      deltaText: formatRankDelta(item.rankDelta, item.isNew, locale),
      imgKey: `al::${item.albumId ?? item.album}::${item.coverUrl}`,
      rowKey: `${item.albumId ?? item.album}::${item.artist}`,
    })),
  );
</script>

<section class="ranking-card" aria-label={title}>
  <div class="ranking-header">
    <h2>{title}</h2>
    <span class="ranking-caption">{t('stats.ranking.caption')}</span>
  </div>

  {#if kind === 'artist'}
    <ol class={['ranking-list', columns === 2 && 'is-two-col']}>
      {#each artistRows as row (row.item.artist)}
        <li class="ranking-item">
          <button
            type="button"
            class="ranking-row"
            onclick={() => onOpenArtist?.(row.item.artistId, row.item.artist)}
            disabled={!onOpenArtist}
            aria-label={t('stats.ranking.artistItemAria', {
              rank: row.idx + 1,
              name: row.item.artist,
              plays: formatPlayCount(row.item.playCount, locale),
              time: formatListeningTime(row.item.totalSeconds),
              pct: formatPercent(row.item.sharePct, locale),
            })}
          >
            <span class="rank">{row.idx + 1}</span>
            {#if row.item.imageUrl && !broken[row.imgKey]}
              <img
                src={row.item.imageUrl}
                alt=""
                class="thumb is-circle"
                loading="lazy"
                decoding="async"
                onerror={() => (broken[row.imgKey] = true)}
              />
            {:else}
              <span class="thumb-fallback is-circle" aria-hidden="true">
                {artistInitials(row.item.artist)}
              </span>
            {/if}
            <span class="row-body">
              <span class="row-line">
                <strong class="row-title">{row.item.artist}</strong>
                <span class="row-time">{formatListeningTime(row.item.totalSeconds)}</span>
              </span>
              <span class="row-line row-meta">
                <span class="row-sub">{formatPlayCount(row.item.playCount, locale)}</span>
                <span class="row-right">
                  {#if row.deltaText}
                    <span class="rank-badge">{row.deltaText}</span>
                  {/if}
                  <span>{formatPercent(row.item.sharePct, locale)}</span>
                </span>
              </span>
              <span class="share-track" aria-hidden="true">
                <span
                  class="share-fill"
                  style="inline-size: {Math.min(100, Math.max(2, row.item.sharePct))}%;"
                ></span>
              </span>
            </span>
          </button>
        </li>
      {/each}
    </ol>
  {:else if kind === 'track'}
    <ol class={['ranking-list', columns === 2 && 'is-two-col']}>
      {#each trackRows as row (row.item.track.id)}
        <li class="ranking-item">
          <button
            type="button"
            class={['ranking-row', row.isActive && 'is-active']}
            onclick={() => onPlayTrack?.(row.item.track, trackList)}
            disabled={!onPlayTrack}
            aria-label={t('stats.ranking.itemByArtistAria', {
              rank: row.idx + 1,
              title: row.item.track.title,
              artist: row.item.track.artist,
              plays: formatPlayCount(row.item.playCount, locale),
              time: formatListeningTime(row.item.totalSeconds),
              pct: formatPercent(row.item.sharePct, locale),
            })}
          >
            <span class="rank">{row.idx + 1}</span>
            {#if row.item.track.coverUrl && !broken[row.imgKey]}
              <img
                src={row.item.track.coverUrl}
                alt=""
                class="thumb is-square"
                loading="lazy"
                decoding="async"
                onerror={() => (broken[row.imgKey] = true)}
              />
            {:else}
              <span class="thumb-fallback is-square" aria-hidden="true">
                {artistInitials(row.item.track.title)}
              </span>
            {/if}
            <span class="row-body">
              <span class="row-line">
                <strong class="row-title">{row.item.track.title}</strong>
                <span class="row-time">{formatListeningTime(row.item.totalSeconds)}</span>
              </span>
              <span class="row-line row-meta">
                <span class="row-sub">
                  {row.item.track.artist} · {formatPlayCount(row.item.playCount, locale)}
                </span>
                <span class="row-right">
                  {#if row.deltaText}
                    <span class="rank-badge">{row.deltaText}</span>
                  {/if}
                  <span>{formatPercent(row.item.sharePct, locale)}</span>
                </span>
              </span>
              <span class="share-track" aria-hidden="true">
                <span
                  class="share-fill"
                  style="inline-size: {Math.min(100, Math.max(2, row.item.sharePct))}%;"
                ></span>
              </span>
            </span>
          </button>
        </li>
      {/each}
    </ol>
  {:else}
    <ol class={['ranking-list', columns === 2 && 'is-two-col']}>
      {#each albumRows as row (row.rowKey)}
        <li class="ranking-item">
          <button
            type="button"
            class="ranking-row"
            onclick={() => onOpenAlbum?.(row.item.albumId, row.item.album, row.item.artist)}
            disabled={!onOpenAlbum}
            aria-label={t('stats.ranking.itemByArtistAria', {
              rank: row.idx + 1,
              title: row.item.album,
              artist: row.item.artist,
              plays: formatPlayCount(row.item.playCount, locale),
              time: formatListeningTime(row.item.totalSeconds),
              pct: formatPercent(row.item.sharePct, locale),
            })}
          >
            <span class="rank">{row.idx + 1}</span>
            {#if row.item.coverUrl && !broken[row.imgKey]}
              <img
                src={row.item.coverUrl}
                alt=""
                class="thumb is-square"
                loading="lazy"
                decoding="async"
                onerror={() => (broken[row.imgKey] = true)}
              />
            {:else}
              <span class="thumb-fallback is-square" aria-hidden="true">
                {artistInitials(row.item.album)}
              </span>
            {/if}
            <span class="row-body">
              <span class="row-line">
                <strong class="row-title">{row.item.album}</strong>
                <span class="row-time">{formatListeningTime(row.item.totalSeconds)}</span>
              </span>
              <span class="row-line row-meta">
                <span class="row-sub">
                  {row.item.artist} · {formatPlayCount(row.item.playCount, locale)}
                </span>
                <span class="row-right">
                  {#if row.deltaText}
                    <span class="rank-badge">{row.deltaText}</span>
                  {/if}
                  <span>{formatPercent(row.item.sharePct, locale)}</span>
                </span>
              </span>
              <span class="share-track" aria-hidden="true">
                <span
                  class="share-fill"
                  style="inline-size: {Math.min(100, Math.max(2, row.item.sharePct))}%;"
                ></span>
              </span>
            </span>
          </button>
        </li>
      {/each}
    </ol>
  {/if}
</section>

<style>
  .ranking-card {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
    padding: var(--stave-space-5);
    border-radius: var(--stave-radius-floating);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
    min-inline-size: 0;
  }

  .ranking-header {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
    gap: var(--stave-space-2);
    padding-block-end: var(--stave-space-1);
  }

  .ranking-header h2 {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .ranking-caption {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--stave-text-tertiary);
  }

  .ranking-list {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
  }

  .ranking-list.is-two-col {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    column-gap: var(--stave-space-5);
  }

  .ranking-item {
    border-block-end: 0.5px solid var(--stave-hairline);
    content-visibility: auto;
    contain-intrinsic-size: auto 60px;
  }

  .ranking-list:not(.is-two-col) .ranking-item:last-child {
    border-block-end: 0;
  }

  .ranking-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    inline-size: 100%;
    padding: 10px 6px;
    border: 0;
    border-radius: var(--stave-radius-mini-thumb);
    background: transparent;
    color: inherit;
    font-family: var(--stave-font-sans);
    text-align: start;
    cursor: pointer;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .ranking-row:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
  }

  .ranking-row:disabled {
    cursor: default;
  }

  .ranking-row.is-active .row-title {
    color: var(--stave-accent);
  }

  .rank {
    inline-size: 18px;
    text-align: center;
    font-size: var(--stave-text-sm);
    font-weight: 700;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
  }

  .thumb,
  .thumb-fallback {
    inline-size: 40px;
    block-size: 40px;
    flex-shrink: 0;
    border: 0.5px solid var(--stave-hairline-strong);
    object-fit: cover;
  }

  .is-circle {
    border-radius: 50%;
  }

  .is-square {
    border-radius: var(--stave-radius-thumb);
  }

  .thumb-fallback {
    display: flex;
    align-items: center;
    justify-content: center;
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    font-size: var(--stave-text-sm);
    font-weight: 700;
  }

  .row-body {
    flex: 1;
    min-inline-size: 0;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }

  .row-line {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-2);
    min-inline-size: 0;
  }

  .row-title {
    font-size: var(--stave-text-md);
    font-weight: 600;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .row-time {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-primary);
    flex-shrink: 0;
  }

  .row-meta {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .row-sub {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .row-right {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    font-size: var(--stave-text-xs);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
  }

  .rank-badge {
    font-weight: 700;
    color: var(--stave-text-secondary);
  }

  .share-track {
    display: block;
    inline-size: 100%;
    block-size: 3px;
    margin-block-start: 2px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface-elevated);
    overflow: hidden;
  }

  .share-fill {
    display: block;
    block-size: 100%;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
  }

  @container view (max-width: 620px) {
    .ranking-list.is-two-col {
      grid-template-columns: 1fr;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .ranking-row {
      transition: none;
    }
  }

  @media (forced-colors: active) {
    .ranking-card,
    .thumb,
    .thumb-fallback {
      border: 1px solid CanvasText;
    }

    .share-fill {
      background-color: Highlight;
    }
  }
</style>
