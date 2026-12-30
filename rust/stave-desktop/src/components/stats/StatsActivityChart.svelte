<script lang="ts">
  import { getLocale, t } from '../../lib/i18n/index.svelte';
  import {
    formatAvgMinutes,
    formatBucketDateLabel,
    formatDayCount,
    formatListeningTime,
    formatPlayCount,
  } from '../../lib/statsFormat';
  import type { DailyListeningBucket } from '../../lib/types';

  interface Props {
    buckets: DailyListeningBucket[];
    granularity: string;
    avgSeconds: number;
    activeDays: number;
    periodDays: number;
  }

  let { buckets, granularity, avgSeconds, activeDays, periodDays }: Props = $props();

  let viewMode = $state<'chart' | 'table'>('chart');
  let selectedIdx = $state<number | null>(null);
  let barRefs: Array<HTMLButtonElement | undefined> = [];

  const maxBucketSec = $derived.by(() => {
    let max = 60;
    for (const b of buckets) {
      if (b.seconds > max) max = b.seconds;
    }
    return max;
  });

  const avgLinePct = $derived.by(() => {
    if (avgSeconds <= 0 || maxBucketSec <= 0) return 0;
    return Math.min(92, Math.max(4, Math.round((avgSeconds / maxBucketSec) * 100)));
  });

  const effectiveIdx = $derived.by(() => {
    if (buckets.length === 0) return -1;
    if (selectedIdx !== null && selectedIdx >= 0 && selectedIdx < buckets.length) {
      return selectedIdx;
    }
    let best = 0;
    for (let i = 1; i < buckets.length; i += 1) {
      if (buckets[i].seconds > buckets[best].seconds) best = i;
    }
    return best;
  });

  const selectedBucket = $derived(effectiveIdx >= 0 ? buckets[effectiveIdx] : null);

  const locale = $derived(getLocale());

  const axisLabels = $derived.by(() => {
    if (buckets.length === 0) return [];
    if (buckets.length <= 7) {
      return buckets.map((b) => formatBucketDateLabel(b, locale, false));
    }
    const indices = [
      0,
      Math.floor((buckets.length - 1) * 0.25),
      Math.floor((buckets.length - 1) * 0.5),
      Math.floor((buckets.length - 1) * 0.75),
      buckets.length - 1,
    ];
    return [...new Set(indices)].map((i) => formatBucketDateLabel(buckets[i], locale, false));
  });

  const subtitleText = $derived.by(() => {
    const unit =
      granularity === 'week'
        ? t('stats.activity.unitWeek')
        : granularity === 'month'
          ? t('stats.activity.unitMonth')
          : t('stats.activity.unitDay');
    if (periodDays > 0) {
      return t('stats.activity.subWithPeriod', {
        days: formatDayCount(activeDays, locale),
        total: periodDays,
        avg: formatAvgMinutes(avgSeconds, locale),
        unit,
      });
    }
    return t('stats.activity.subNoPeriod', {
      days: formatDayCount(activeDays, locale),
      avg: formatAvgMinutes(avgSeconds, locale),
      unit,
    });
  });

  const chartTitle = $derived(
    granularity === 'week'
      ? t('stats.activity.weekly')
      : granularity === 'month'
        ? t('stats.activity.monthly')
        : t('stats.activity.daily'),
  );

  function bucketLabel(b: DailyListeningBucket): string {
    return formatBucketDateLabel(b, locale, Boolean(b.rangeLabel));
  }

  const barEntries = $derived(
    buckets.map((b, idx) => ({
      bucket: b,
      idx,
      heightPct: b.seconds > 0 ? Math.max(6, Math.round((b.seconds / maxBucketSec) * 100)) : 0,
      isSelected: idx === effectiveIdx,
      label: bucketLabel(b),
    })),
  );

  function handleBarKeydown(ev: KeyboardEvent, idx: number): void {
    let next = -1;
    if (ev.key === 'ArrowRight') {
      next = Math.min(buckets.length - 1, idx + 1);
    } else if (ev.key === 'ArrowLeft') {
      next = Math.max(0, idx - 1);
    } else if (ev.key === 'Home') {
      next = 0;
    } else if (ev.key === 'End') {
      next = buckets.length - 1;
    }
    if (next < 0) return;
    ev.preventDefault();
    selectedIdx = next;
    barRefs[next]?.focus();
  }
</script>

<section class="activity-card" aria-label={chartTitle}>
  <div class="activity-header">
    <div>
      <h2>{chartTitle}</h2>
      <p class="activity-sub">{subtitleText}</p>
    </div>

    <div class="activity-controls">
      {#if selectedBucket}
        <span class="readout-pill" aria-live="polite">
          {bucketLabel(selectedBucket)}: {formatListeningTime(selectedBucket.seconds)} ({formatPlayCount(selectedBucket.playCount, locale)})
        </span>
      {/if}
      <div class="mode-pills" role="group" aria-label={t('stats.activity.viewFormatAria')}>
        <button
          type="button"
          class={['mode-pill', viewMode === 'chart' && 'active']}
          aria-pressed={viewMode === 'chart'}
          onclick={() => (viewMode = 'chart')}
        >
          {t('stats.activity.chart')}
        </button>
        <button
          type="button"
          class={['mode-pill', viewMode === 'table' && 'active']}
          aria-pressed={viewMode === 'table'}
          onclick={() => (viewMode = 'table')}
        >
          {t('stats.activity.table')}
        </button>
      </div>
    </div>
  </div>

  {#if buckets.length === 0}
    <p class="muted">{t('stats.activity.empty')}</p>
  {:else if viewMode === 'table'}
    <div class="table-wrap">
      <table class="activity-table">
        <thead>
          <tr>
            <th scope="col">{t('stats.activity.colPeriod')}</th>
            <th scope="col">{t('stats.activity.colTime')}</th>
            <th scope="col">{t('stats.activity.colPlays')}</th>
          </tr>
        </thead>
        <tbody>
          {#each buckets as b (b.isoDate)}
            <tr>
              <td>{bucketLabel(b)}</td>
              <td class="tnum">{formatListeningTime(b.seconds)}</td>
              <td class="tnum">{formatPlayCount(b.playCount, locale)}</td>
            </tr>
          {/each}
        </tbody>
      </table>
    </div>
  {:else}
    <div class="chart-wrap">
      <div class="bars-grid">
        <div class="bars-stage" role="list" aria-label={chartTitle}>
          {#if avgLinePct > 0}
            <div class="avg-line" style="inset-block-end: {avgLinePct}%;" aria-hidden="true"></div>
          {/if}
          {#each barEntries as entry (entry.bucket.isoDate)}
            <div role="listitem" class="bar-item">
              <button
                bind:this={barRefs[entry.idx]}
                type="button"
                tabindex={entry.idx === effectiveIdx ? 0 : -1}
                class={['bar-btn', entry.isSelected && 'selected']}
                aria-label="{entry.label}: {formatListeningTime(entry.bucket.seconds)}, {formatPlayCount(entry.bucket.playCount, locale)}"
                aria-pressed={entry.isSelected}
                onclick={() => (selectedIdx = entry.idx)}
                onmouseenter={() => (selectedIdx = entry.idx)}
                onfocus={() => (selectedIdx = entry.idx)}
                onkeydown={(ev) => handleBarKeydown(ev, entry.idx)}
              >
                <span
                  class={['bar-stem', entry.bucket.seconds === 0 && 'is-zero']}
                  style="block-size: {entry.bucket.seconds === 0 ? 2 : entry.heightPct}%;"
                ></span>
              </button>
            </div>
          {/each}
        </div>
        {#if avgLinePct > 0}
          <div class="avg-gutter" aria-hidden="true">
            <span class="avg-badge" style="inset-block-end: {avgLinePct}%;">
              {t('stats.activity.avgBadge', { avg: formatAvgMinutes(avgSeconds, locale) })}
            </span>
          </div>
        {/if}
      </div>

      <div class={['axis-row', avgLinePct > 0 && 'with-gutter']} aria-hidden="true">
        {#each axisLabels as lbl (lbl)}
          <span>{lbl}</span>
        {/each}
      </div>
    </div>
  {/if}
</section>

<style>
  .activity-card {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
    padding: var(--stave-space-5);
    border-radius: var(--stave-radius-floating);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
    min-inline-size: 0;
  }

  .activity-header {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-start;
    justify-content: space-between;
    gap: var(--stave-space-3);
  }

  .activity-header h2 {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .activity-sub {
    margin: 2px 0 0;
    font-size: var(--stave-text-sm);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
  }

  .activity-controls {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: var(--stave-space-2);
  }

  .readout-pill {
    padding: 4px 10px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  .mode-pills {
    display: inline-flex;
    padding: 2px;
    border-radius: var(--stave-radius-pill);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-low);
  }

  .mode-pill {
    padding: 4px 10px;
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

  .mode-pill.active {
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .chart-wrap {
    flex: 1;
    display: flex;
    flex-direction: column;
    justify-content: flex-end;
    gap: var(--stave-space-2);
    padding-block-start: var(--stave-space-2);
  }

  .bars-grid {
    display: flex;
    align-items: stretch;
    gap: var(--stave-space-2);
  }

  .bars-stage {
    position: relative;
    flex: 1;
    min-inline-size: 0;
    display: flex;
    align-items: flex-end;
    gap: 3px;
    block-size: 168px;
    padding-block-start: var(--stave-space-4);
    border-block-end: 0.5px solid var(--stave-hairline);
  }

  .avg-line {
    position: absolute;
    inset-inline: 0;
    border-block-start: 1px dashed var(--stave-control-border);
    pointer-events: none;
    z-index: 1;
  }

  .avg-gutter {
    position: relative;
    inline-size: 80px;
    flex-shrink: 0;
    block-size: 168px;
  }

  .avg-badge {
    position: absolute;
    inset-inline-start: 0;
    transform: translateY(50%);
    padding: 2px 6px;
    border-radius: 4px;
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface-low);
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-xs);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
  }

  .bar-item {
    flex: 1;
    block-size: 100%;
    min-inline-size: 0;
  }

  .bar-btn {
    position: relative;
    z-index: 2;
    display: flex;
    flex-direction: column;
    justify-content: flex-end;
    align-items: center;
    inline-size: 100%;
    block-size: 100%;
    padding: 0 1px;
    border: 0;
    border-radius: 4px;
    background: transparent;
    cursor: pointer;
  }

  .bar-stem {
    inline-size: 100%;
    max-inline-size: 20px;
    border-radius: 4px 4px 1px 1px;
    background-color: var(--stave-accent);
    opacity: 0.68;
    transition: opacity var(--stave-dur-micro) var(--stave-ease-out);
  }

  .bar-stem.is-zero {
    block-size: 2px;
    border-radius: 1px;
    background-color: var(--stave-hairline-strong);
    opacity: 1;
  }

  .bar-btn:hover .bar-stem:not(.is-zero),
  .bar-btn.selected .bar-stem:not(.is-zero),
  .bar-btn:focus-visible .bar-stem:not(.is-zero) {
    opacity: 1;
  }

  .axis-row {
    display: flex;
    justify-content: space-between;
    font-size: var(--stave-text-xs);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
  }

  .axis-row.with-gutter {
    padding-inline-end: 88px;
  }

  .table-wrap {
    max-block-size: 186px;
    overflow-y: auto;
    border-radius: var(--stave-radius-card);
    border: 0.5px solid var(--stave-hairline);
  }

  .activity-table {
    inline-size: 100%;
    border-collapse: collapse;
    font-size: var(--stave-text-sm);
  }

  .activity-table th {
    position: sticky;
    inset-block-start: 0;
    padding: 8px 12px;
    text-align: start;
    font-weight: 700;
    color: var(--stave-text-secondary);
    background-color: var(--stave-surface-low);
    border-block-end: 0.5px solid var(--stave-hairline);
  }

  .activity-table td {
    padding: 6px 12px;
    color: var(--stave-text-primary);
    border-block-end: 0.5px solid var(--stave-hairline);
  }

  .activity-table tbody tr:last-child td {
    border-block-end: 0;
  }

  .tnum {
    font-variant-numeric: tabular-nums;
  }

  .muted {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  @media (prefers-reduced-motion: reduce) {
    .mode-pill,
    .bar-stem {
      transition: none;
    }
  }

  @media (forced-colors: active) {
    .activity-card,
    .mode-pills,
    .table-wrap {
      border: 1px solid CanvasText;
    }

    .bar-stem:not(.is-zero) {
      background-color: Highlight;
    }
  }
</style>
