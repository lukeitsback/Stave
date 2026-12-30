<script lang="ts">
  import { getLocale, t } from '../../lib/i18n/index.svelte';
  import {
    formatArtistCount,
    formatPeakSlot,
    formatPercent,
    formatPlayCount,
    formatTrackCount,
  } from '../../lib/statsFormat';
  import type { DiscoveryStats, Track } from '../../lib/types';

  interface Props {
    discovery: DiscoveryStats;
    compact?: boolean;
    peakDayOfWeek?: number | null;
    peakSlot?: number | null;
    onPlayTrack?: (track: Track, list: Track[]) => void;
  }

  let {
    discovery,
    compact = false,
    peakDayOfWeek = null,
    peakSlot = null,
    onPlayTrack,
  }: Props = $props();

  const locale = $derived(getLocale());
  const replayPct = $derived(
    Math.min(100, Math.max(0, Math.round(discovery.replaySharePct))),
  );
  const newPct = $derived(100 - replayPct);
  const repeated = $derived(discovery.mostRepeatedInDay);
</script>

<section
  class={['discovery-card', compact && 'is-compact']}
  aria-label={t('stats.discovery.aria')}
>
  <div class="disc-header">
    <h2>{compact ? t('stats.discovery.titleCompact') : t('stats.discovery.titleFull')}</h2>
    <span class="disc-summary">{t('stats.discovery.summary', { newPct, replayPct })}</span>
  </div>

  <div
    class="split-bar"
    role="img"
    aria-label={t('stats.discovery.barAria', { newPct, replayPct })}
  >
    <div class="split-new" style="inline-size: {newPct}%;"></div>
    <div class="split-replay" style="inline-size: {replayPct}%;"></div>
  </div>

  <div class={['disc-grid', compact && 'is-compact']}>
    {#if compact && peakSlot !== null}
      <div class="disc-tile">
        <span class="tile-label">{t('stats.discovery.favoriteSlot')}</span>
        <strong class="tile-value">{formatPeakSlot(peakDayOfWeek, peakSlot, locale)}</strong>
      </div>
    {/if}

    <div class="disc-tile">
      <span class="tile-label">{t('stats.discovery.newDiscoveries')}</span>
      <strong class="tile-value">
        {formatArtistCount(discovery.newArtistsCount, locale)} · {formatTrackCount(discovery.newTracksCount, locale)}
      </strong>
    </div>

    <div class="disc-tile">
      <span class="tile-label">{t('stats.discovery.replayShare')}</span>
      <strong class="tile-value">
        {formatPercent(discovery.replaySharePct, locale)} ({formatPlayCount(discovery.replayPlays, locale)})
      </strong>
    </div>

    {#if repeated}
      {#if onPlayTrack}
        <button
          type="button"
          class="disc-tile disc-tile-btn"
          onclick={() => onPlayTrack(repeated.track, [repeated.track])}
          aria-label={t('stats.discovery.playRepeatedAria', { title: repeated.track.title, plays: formatPlayCount(repeated.playCount, locale), date: repeated.dayKey })}
        >
          <span class="tile-label">{t('stats.discovery.mostRepeated')}</span>
          <strong class="tile-value truncate">{repeated.track.title}</strong>
          <span class="tile-sub">
            {t('stats.discovery.playsOnDate', { plays: formatPlayCount(repeated.playCount, locale), date: repeated.dayKey })}
          </span>
        </button>
      {:else}
        <div class="disc-tile">
          <span class="tile-label">{t('stats.discovery.mostRepeated')}</span>
          <strong class="tile-value truncate">{repeated.track.title}</strong>
          <span class="tile-sub">
            {t('stats.discovery.playsOnDate', { plays: formatPlayCount(repeated.playCount, locale), date: repeated.dayKey })}
          </span>
        </div>
      {/if}
    {:else if !compact}
      <div class="disc-tile">
        <span class="tile-label">{t('stats.discovery.mostRepeated')}</span>
        <strong class="tile-value">{t('stats.discovery.noneRepeated')}</strong>
        <span class="tile-sub">{t('stats.discovery.noneRepeatedSub')}</span>
      </div>
    {/if}
  </div>
</section>

<style>
  .discovery-card {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
    padding: var(--stave-space-5);
    border-radius: var(--stave-radius-floating);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
    min-inline-size: 0;
  }

  .discovery-card.is-compact {
    justify-content: space-between;
  }

  .disc-header {
    display: flex;
    flex-wrap: wrap;
    align-items: baseline;
    justify-content: space-between;
    gap: var(--stave-space-2);
  }

  .disc-header h2 {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .disc-summary {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
  }

  .split-bar {
    display: flex;
    inline-size: 100%;
    block-size: 8px;
    border-radius: var(--stave-radius-pill);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
  }

  .split-new {
    block-size: 100%;
    background-color: var(--stave-accent);
  }

  .split-replay {
    block-size: 100%;
    background-color: var(--stave-control-border);
  }

  .disc-grid {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: var(--stave-space-3);
  }

  .disc-grid.is-compact {
    grid-template-columns: 1fr;
    gap: var(--stave-space-2);
  }

  .disc-tile {
    display: flex;
    flex-direction: column;
    gap: 3px;
    padding: var(--stave-space-3);
    border-radius: var(--stave-radius-hero);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface-low);
    min-inline-size: 0;
    text-align: start;
    font-family: var(--stave-font-sans);
  }

  .disc-tile-btn {
    cursor: pointer;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .disc-tile-btn:hover {
    background-color: var(--stave-surface-elevated);
  }

  .tile-label {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.06em;
    color: var(--stave-text-tertiary);
  }

  .tile-value {
    font-size: var(--stave-text-base);
    font-weight: 700;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-hero);
  }

  .tile-sub {
    font-size: var(--stave-text-xs);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
  }

  .truncate {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  @container view (max-width: 560px) {
    .disc-grid {
      grid-template-columns: 1fr;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .disc-tile-btn {
      transition: none;
    }
  }

  @media (forced-colors: active) {
    .discovery-card,
    .disc-tile {
      border: 1px solid CanvasText;
    }
  }
</style>
