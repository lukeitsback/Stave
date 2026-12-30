<script lang="ts">
  import { getLocale, t } from '../../lib/i18n/index.svelte';
  import {
    KPI_TOOLTIPS,
    formatDayCount,
    formatDeltaPct,
    formatDeltaPoints,
    formatListeningTime,
    formatPercent,
    getKpiTooltips,
  } from '../../lib/statsFormat';
  import type { ListeningStats } from '../../lib/types';

  interface Props {
    stats: ListeningStats;
  }

  let { stats }: Props = $props();

  type TipKey = keyof typeof KPI_TOOLTIPS;
  let openTip = $state<TipKey | null>(null);

  const locale = $derived(getLocale());
  const tooltips = $derived(getKpiTooltips(locale));
  const prev = $derived(stats.previousPeriod);

  const primaryCards = $derived([
    {
      key: 'totalTime' as TipKey,
      label: t('stats.kpi.totalTime'),
      value: formatListeningTime(stats.totalSeconds),
      delta: formatDeltaPct(stats.totalSeconds, prev?.totalSeconds ?? null, locale),
    },
    {
      key: 'totalPlays' as TipKey,
      label: t('stats.kpi.totalPlays'),
      value: String(stats.totalPlays),
      delta: formatDeltaPct(stats.totalPlays, prev?.totalPlays ?? null, locale),
    },
    {
      key: 'uniqueTracks' as TipKey,
      label: t('stats.kpi.uniqueTracks'),
      value: String(stats.uniqueTracks),
      delta: formatDeltaPct(stats.uniqueTracks, prev?.uniqueTracks ?? null, locale),
    },
    {
      key: 'uniqueArtists' as TipKey,
      label: t('stats.kpi.uniqueArtists'),
      value: String(stats.uniqueArtists),
      delta: formatDeltaPct(stats.uniqueArtists, prev?.uniqueArtists ?? null, locale),
    },
  ]);

  const secondaryItems = $derived([
    {
      key: 'completionRate' as TipKey,
      value: formatPercent(stats.completionRatePct, locale),
      label: t('stats.kpi.completed'),
      delta: formatDeltaPoints(stats.completionRatePct, prev?.completionRatePct ?? null),
    },
    {
      key: 'skipRate' as TipKey,
      value: formatPercent(stats.skipRatePct, locale),
      label: t('stats.kpi.skip'),
      delta: formatDeltaPoints(stats.skipRatePct, prev?.skipRatePct ?? null),
    },
    {
      key: 'sessions' as TipKey,
      value: String(stats.sessionCount),
      label: t('stats.kpi.sessionsLabel', {
        count: stats.sessionCount,
        avg: formatListeningTime(stats.avgSessionSeconds),
      }),
      delta: null,
    },
    {
      key: 'streak' as TipKey,
      value: formatDayCount(stats.currentStreakDays, locale),
      label:
        stats.longestStreakDays > stats.currentStreakDays
          ? t('stats.kpi.streakRecord', { days: formatDayCount(stats.longestStreakDays, locale) })
          : t('stats.kpi.streakActive'),
      delta: null,
    },
  ]);

  function toggleTip(key: TipKey): void {
    openTip = openTip === key ? null : key;
  }

  function handleKeydown(ev: KeyboardEvent): void {
    if (ev.key === 'Escape' && openTip !== null) {
      openTip = null;
    }
  }
</script>

<svelte:window onkeydown={handleKeydown} />

<div class="kpi-section">
  <div class="kpi-grid">
    {#each primaryCards as card (card.key)}
      <div class="kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">{card.label}</span>
          <button
            type="button"
            class="tip-btn"
            aria-label={t('stats.kpi.definitionAria', { label: card.label })}
            aria-expanded={openTip === card.key}
            aria-describedby={openTip === card.key ? `tip-${card.key}` : undefined}
            title={tooltips[card.key]}
            onclick={() => toggleTip(card.key)}
            onblur={() => {
              if (openTip === card.key) openTip = null;
            }}
          >
            ?
          </button>
        </div>
        <strong class="kpi-value">{card.value}</strong>
        <span class="kpi-delta">{card.delta}</span>
        {#if openTip === card.key}
          <div id="tip-{card.key}" class="tip-popover" role="tooltip">
            {tooltips[card.key]}
          </div>
        {/if}
      </div>
    {/each}
  </div>

  <div class="secondary-strip" aria-label={t('stats.kpi.secondaryAria')}>
    {#each secondaryItems as item (item.key)}
      <div class="secondary-item">
        <strong class="sec-val">{item.value}</strong>
        <span class="sec-label">{item.label}</span>
        {#if item.delta}
          <span class="sec-delta">({item.delta})</span>
        {/if}
        <button
          type="button"
          class="tip-btn tip-btn-sm"
          aria-label={t('stats.kpi.definitionAria', { label: item.label })}
          aria-expanded={openTip === item.key}
          aria-describedby={openTip === item.key ? `tip-${item.key}` : undefined}
          title={tooltips[item.key]}
          onclick={() => toggleTip(item.key)}
          onblur={() => {
            if (openTip === item.key) openTip = null;
          }}
        >
          ?
        </button>
        {#if openTip === item.key}
          <div id="tip-{item.key}" class="tip-popover tip-popover-up" role="tooltip">
            {tooltips[item.key]}
          </div>
        {/if}
      </div>
    {/each}
  </div>
</div>

<style>
  .kpi-section {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
  }

  .kpi-grid {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: var(--stave-space-3);
  }

  .kpi-card {
    position: relative;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-1-5);
    padding: var(--stave-space-4);
    border-radius: var(--stave-radius-hero);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
  }

  .kpi-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-2);
  }

  .kpi-label {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.06em;
    color: var(--stave-text-tertiary);
  }

  .kpi-value {
    font-size: 26px;
    font-weight: 700;
    letter-spacing: -0.02em;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-hero);
  }

  .kpi-delta {
    font-size: var(--stave-text-sm);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
  }

  .secondary-strip {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3) var(--stave-space-5);
    padding: 10px var(--stave-space-4);
    border-radius: var(--stave-radius-hero);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface-low);
  }

  .secondary-item {
    position: relative;
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    font-size: var(--stave-text-sm);
    font-variant-numeric: tabular-nums;
  }

  .sec-val {
    color: var(--stave-text-hero);
    font-weight: 700;
  }

  .sec-label {
    color: var(--stave-text-secondary);
  }

  .sec-delta {
    color: var(--stave-text-tertiary);
  }

  .tip-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 18px;
    block-size: 18px;
    padding: 0;
    border-radius: 50%;
    border: 0.5px solid var(--stave-control-border);
    background: transparent;
    color: var(--stave-text-tertiary);
    font-size: var(--stave-text-xs);
    font-weight: 700;
    line-height: 1;
    cursor: pointer;
    flex-shrink: 0;
  }

  .tip-btn-sm {
    inline-size: 16px;
    block-size: 16px;
    font-size: var(--stave-text-xs);
  }

  .tip-btn:hover,
  .tip-btn:focus-visible {
    color: var(--stave-text-hero);
    border-color: var(--stave-focus-ring);
  }

  .tip-popover {
    position: absolute;
    inset-block-start: calc(100% + 6px);
    inset-inline-start: 0;
    z-index: 20;
    inline-size: min(260px, 75vw);
    padding: 10px 12px;
    border-radius: var(--stave-radius-card);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
    font-size: var(--stave-text-sm);
    line-height: 1.4;
    box-shadow: var(--stave-shadow-raised);
  }

  .tip-popover-up {
    inset-block-start: auto;
    inset-block-end: calc(100% + 8px);
  }

  @container view (max-width: 660px) {
    .kpi-grid {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }
  }

  @media (forced-colors: active) {
    .kpi-card,
    .secondary-strip,
    .tip-popover {
      border: 1px solid CanvasText;
    }
  }
</style>
