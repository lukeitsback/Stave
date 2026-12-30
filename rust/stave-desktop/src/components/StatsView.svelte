<script lang="ts">
  import { t } from '../lib/i18n/index.svelte';
  import type { ListeningStats, Track } from '../lib/types';
  import StatsActivityChart from './stats/StatsActivityChart.svelte';
  import StatsDiscovery from './stats/StatsDiscovery.svelte';
  import StatsEmptyState from './stats/StatsEmptyState.svelte';
  import StatsHero from './stats/StatsHero.svelte';
  import StatsHeatmap from './stats/StatsHeatmap.svelte';
  import StatsKpiRow from './stats/StatsKpiRow.svelte';
  import StatsRankingList from './stats/StatsRankingList.svelte';

  interface Props {
    stats: ListeningStats | null;
    loading: boolean;
    error: string | null;
    rangeDays: number;
    activeTrackId?: string | null;
    onRangeChange: (days: number) => void;
    onRefresh: () => void;
    onPlayTrack: (track: Track, list: Track[]) => void;
    onOpenArtist?: (artistId: string | null, artistName: string) => void;
    onOpenAlbum?: (albumId: string | null, albumTitle: string, artistName: string) => void;
    onExploreHome?: () => void;
    onPlayShuffleLibrary?: () => void;
  }

  let {
    stats,
    loading,
    error,
    rangeDays,
    activeTrackId = null,
    onRangeChange,
    onRefresh,
    onPlayTrack,
    onOpenArtist,
    onOpenAlbum,
    onExploreHome,
    onPlayShuffleLibrary,
  }: Props = $props();

  const RANGES = $derived([
    { days: 7, label: t('stats.range7') },
    { days: 30, label: t('stats.range30') },
    { days: 90, label: t('stats.range90') },
    { days: 0, label: t('stats.rangeAll') },
  ] as const);

  const isScarce = $derived(stats !== null && stats.activeDays < 5);

  function handlePlayTop(): void {
    if (!stats || stats.topTracks.length === 0) return;
    const queue = stats.topTracks.map((t) => t.track);
    onPlayTrack(queue[0], queue);
  }
</script>

<section class="stats-view" aria-label={t('stats.aria')}>
  <div class={['stats-inner', loading && stats !== null && 'is-refreshing']}>
    <header class="stats-header">
      <div>
        <p class="eyebrow">{t('stats.eyebrow')}</p>
        <h1>{t('stats.title')}</h1>
      </div>

      <div class="header-actions">
        <div class="range-pills" role="group" aria-label={t('stats.periodAria')}>
          {#each RANGES as r (r.days)}
            <button
              type="button"
              class={['range-pill', rangeDays === r.days && 'active']}
              aria-pressed={rangeDays === r.days}
              onclick={() => onRangeChange(r.days)}
            >
              {r.label}
            </button>
          {/each}
        </div>
        <button type="button" class="refresh-btn" onclick={onRefresh} disabled={loading}>
          {loading && stats ? t('common.refreshing') : t('common.refresh')}
        </button>
      </div>
    </header>

    {#if error}
      <div class="stats-error" role="alert">
        <span>{error}</span>
        <button type="button" class="refresh-btn" onclick={onRefresh} disabled={loading}>
          {t('common.retry')}
        </button>
      </div>
    {/if}

    {#if loading && !stats}
      <div class="skeleton-stack" aria-busy="true" aria-label={t('stats.loadingAria')}>
        <div class="skeleton-hero skeleton-block"></div>
        <div class="skeleton-kpis">
          {#each [1, 2, 3, 4] as slot (slot)}
            <div class="skeleton-kpi skeleton-block"></div>
          {/each}
        </div>
        <div class="skeleton-grid">
          <div class="skeleton-panel skeleton-block"></div>
          <div class="skeleton-panel skeleton-block"></div>
        </div>
        <div class="skeleton-lists">
          <div class="skeleton-list skeleton-block"></div>
          <div class="skeleton-list skeleton-block"></div>
        </div>
      </div>
    {:else if stats && stats.totalPlays === 0}
      <StatsEmptyState
        {rangeDays}
        hasAnyHistoricalPlays={stats.hasAnyHistoricalPlays}
        onShowAllHistory={() => onRangeChange(0)}
        {onExploreHome}
        {onPlayShuffleLibrary}
      />
    {:else if stats}
      <StatsHero
        {stats}
        {rangeDays}
        onPlayTop={handlePlayTop}
        {onOpenArtist}
        {onPlayTrack}
      />

      <StatsKpiRow {stats} />

      <div class="analytics-grid">
        <div class="analytics-main">
          <StatsActivityChart
            buckets={stats.dailyMinutes}
            granularity={stats.activityGranularity}
            avgSeconds={stats.activityAvgSeconds}
            activeDays={stats.activeDays}
            periodDays={stats.periodDays}
          />
        </div>
        <div class="analytics-side">
          {#if isScarce}
            <StatsDiscovery
              discovery={stats.discovery}
              compact={true}
              peakDayOfWeek={stats.peakDayOfWeek}
              peakSlot={stats.peakSlot}
              {onPlayTrack}
            />
          {:else}
            <StatsHeatmap
              cells={stats.heatmap}
              peakDayOfWeek={stats.peakDayOfWeek}
              peakSlot={stats.peakSlot}
            />
          {/if}
        </div>
      </div>

      {#if !isScarce}
        <StatsDiscovery discovery={stats.discovery} {onPlayTrack} />
      {/if}

      <div class="rankings-grid">
        {#if stats.topArtists.length > 0}
          <StatsRankingList
            title={t('stats.topArtists')}
            kind="artist"
            artists={stats.topArtists}
            {onOpenArtist}
          />
        {/if}
        {#if stats.topTracks.length > 0}
          <StatsRankingList
            title={t('stats.topTracks')}
            kind="track"
            tracks={stats.topTracks}
            {activeTrackId}
            {onPlayTrack}
          />
        {/if}
      </div>

      {#if stats.topAlbums.length > 0}
        <div class="albums-section">
          <StatsRankingList
            title={t('stats.topAlbums')}
            kind="album"
            albums={stats.topAlbums}
            columns={stats.topAlbums.length >= 2 ? 2 : 1}
            {onOpenAlbum}
          />
        </div>
      {/if}
    {/if}
  </div>
</section>

<style>
  .stats-view {
    inline-size: 100%;
    block-size: 100%;
    min-block-size: 0;
    overflow-y: auto;
    padding: var(--stave-space-6);
  }

  .stats-inner {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-5);
    inline-size: 100%;
    max-inline-size: 1160px;
    margin-inline: auto;
    padding-block-end: var(--stave-space-6);
    transition: opacity var(--stave-dur-fast) var(--stave-ease-out);
  }

  .stats-inner.is-refreshing {
    opacity: 0.72;
  }

  .stats-header {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    justify-content: space-between;
    gap: var(--stave-space-4);
  }

  .stats-header h1 {
    margin: 4px 0 0;
    font-size: var(--stave-text-2xl);
    font-weight: 700;
    letter-spacing: -0.025em;
    color: var(--stave-text-hero);
  }

  .eyebrow {
    margin: 0;
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--stave-text-tertiary);
  }

  .header-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: var(--stave-space-2);
  }

  .range-pills {
    display: inline-flex;
    padding: 2px;
    border-radius: var(--stave-radius-pill);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface);
  }

  .range-pill {
    padding: 5px 12px;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out),
      color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .range-pill.active {
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .refresh-btn {
    padding: 7px 14px;
    border-radius: var(--stave-radius-pill);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
    transition: border-color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .refresh-btn:hover:not(:disabled) {
    border-color: var(--stave-control-border);
  }

  .refresh-btn:disabled {
    cursor: wait;
    opacity: 0.65;
  }

  .stats-error {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: var(--stave-space-3) var(--stave-space-4);
    border-radius: var(--stave-radius-hero);
    border: 1px solid var(--stave-destructive);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
    font-size: var(--stave-text-base);
  }

  .analytics-grid {
    display: grid;
    grid-template-columns: minmax(0, 7fr) minmax(0, 5fr);
    gap: var(--stave-space-4);
    align-items: stretch;
  }

  .analytics-main,
  .analytics-side {
    display: flex;
    min-inline-size: 0;
  }

  .analytics-main > :global(*),
  .analytics-side > :global(*) {
    inline-size: 100%;
  }

  .rankings-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--stave-space-4);
    align-items: start;
    content-visibility: auto;
    contain-intrinsic-size: auto 360px;
  }

  .albums-section {
    content-visibility: auto;
    contain-intrinsic-size: auto 220px;
  }

  .skeleton-stack {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
  }

  .skeleton-block {
    border-radius: var(--stave-radius-floating);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
  }

  .skeleton-hero {
    block-size: 196px;
  }

  .skeleton-kpis {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: var(--stave-space-3);
  }

  .skeleton-kpi {
    block-size: 98px;
  }

  .skeleton-grid {
    display: grid;
    grid-template-columns: minmax(0, 7fr) minmax(0, 5fr);
    gap: var(--stave-space-4);
  }

  .skeleton-panel {
    block-size: 244px;
  }

  .skeleton-lists {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--stave-space-4);
  }

  .skeleton-list {
    block-size: 280px;
  }

  @media (prefers-reduced-motion: no-preference) {
    .skeleton-block {
      animation: stave-pulse 1.3s ease-in-out infinite alternate;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .stats-inner,
    .range-pill,
    .refresh-btn {
      transition: none;
    }
  }

  @container view (max-width: 720px) {
    .analytics-grid,
    .rankings-grid,
    .skeleton-grid,
    .skeleton-lists {
      grid-template-columns: 1fr;
    }

    .skeleton-kpis {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }
  }

  @media (forced-colors: active) {
    .range-pills,
    .refresh-btn,
    .stats-error {
      border: 1px solid CanvasText;
    }
  }
</style>
