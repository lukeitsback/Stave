<script lang="ts">
  import { getLocale, t } from '../../lib/i18n/index.svelte';
  import {
    TIME_SLOT_LABELS,
    formatListeningTime,
    formatPeakSlot,
    formatPlayCount,
    getDayNamesLong,
    getDayNamesShort,
    getTimeSlotNames,
  } from '../../lib/statsFormat';
  import type { HeatmapCell } from '../../lib/types';

  interface Props {
    cells: HeatmapCell[];
    peakDayOfWeek: number | null;
    peakSlot: number | null;
  }

  let { cells, peakDayOfWeek, peakSlot }: Props = $props();

  let selectedKey = $state<string | null>(null);
  let focusedPos = $state<{ day: number; slot: number } | null>(null);
  let cellRefs: Record<string, HTMLButtonElement | undefined> = {};

  const rovingPos = $derived.by(() => {
    if (focusedPos) return focusedPos;
    if (peakDayOfWeek !== null && peakSlot !== null) {
      return { day: peakDayOfWeek, slot: peakSlot };
    }
    return { day: 0, slot: 0 };
  });

  function focusCell(day: number, slot: number): void {
    const clampedDay = Math.max(0, Math.min(6, day));
    const clampedSlot = Math.max(0, Math.min(3, slot));
    focusedPos = { day: clampedDay, slot: clampedSlot };
    const key = `${clampedDay}-${clampedSlot}`;
    selectedKey = key;
    cellRefs[key]?.focus();
  }

  function handleCellKeyDown(event: KeyboardEvent, day: number, slot: number): void {
    switch (event.key) {
      case 'ArrowRight':
        event.preventDefault();
        focusCell(day, slot + 1);
        break;
      case 'ArrowLeft':
        event.preventDefault();
        focusCell(day, slot - 1);
        break;
      case 'ArrowDown':
        event.preventDefault();
        focusCell(day + 1, slot);
        break;
      case 'ArrowUp':
        event.preventDefault();
        focusCell(day - 1, slot);
        break;
      case 'Home':
        event.preventDefault();
        focusCell(event.ctrlKey ? 0 : day, 0);
        break;
      case 'End':
        event.preventDefault();
        focusCell(event.ctrlKey ? 6 : day, 3);
        break;
    }
  }

  const cellMap = $derived.by(() => {
    const map = new Map<string, HeatmapCell>();
    for (const c of cells) {
      map.set(`${c.dayOfWeek}-${c.slot}`, c);
    }
    return map;
  });

  const activeCell = $derived.by(() => {
    if (selectedKey) return cellMap.get(selectedKey) ?? null;
    if (peakDayOfWeek !== null && peakSlot !== null) {
      return cellMap.get(`${peakDayOfWeek}-${peakSlot}`) ?? null;
    }
    return null;
  });

  function getCell(day: number, slot: number): HeatmapCell {
    return (
      cellMap.get(`${day}-${slot}`) ?? {
        dayOfWeek: day,
        slot,
        seconds: 0,
        playCount: 0,
        level: 0,
      }
    );
  }
  const locale = $derived(getLocale());
  const dayNamesShort = $derived(getDayNamesShort(locale));
  const dayNamesLong = $derived(getDayNamesLong(locale));
  const timeSlotNames = $derived(getTimeSlotNames(locale));

  const gridRows = $derived(
    dayNamesShort.map((dayLabel, dIdx) => ({
      dayLabel,
      dayLong: dayNamesLong[dIdx],
      dIdx,
      cells: TIME_SLOT_LABELS.map((_, sIdx) => ({
        cell: getCell(dIdx, sIdx),
        key: `${dIdx}-${sIdx}`,
        slotName: timeSlotNames[sIdx],
      })),
    })),
  );
</script>

<section class="heatmap-card" aria-label={t('stats.heatmap.aria')}>
  <div class="hm-header">
    <div>
      <h2>{t('stats.heatmap.title')}</h2>
      <p class="hm-sub">
        {t('stats.heatmap.peak')} <strong>{formatPeakSlot(peakDayOfWeek, peakSlot, locale)}</strong>
      </p>
    </div>
    {#if activeCell && activeCell.playCount > 0}
      <span class="hm-readout" aria-live="polite">
        {dayNamesShort[activeCell.dayOfWeek]} {TIME_SLOT_LABELS[activeCell.slot]} · {formatListeningTime(activeCell.seconds)}
      </span>
    {/if}
  </div>

  <div class="hm-grid" role="grid" aria-label={t('stats.heatmap.gridAria')}>
    <div role="row" class="hm-row">
      <div role="columnheader" class="hm-corner"></div>
      {#each TIME_SLOT_LABELS as label (label)}
        <div role="columnheader" class="hm-col-head">{label}</div>
      {/each}
    </div>

    {#each gridRows as row (row.dIdx)}
      <div role="row" class="hm-row">
        <div role="rowheader" class="hm-row-head">{row.dayLabel}</div>
        {#each row.cells as entry (entry.key)}
          <div role="gridcell" class="hm-cell-wrap">
            <button
              bind:this={cellRefs[entry.key]}
              type="button"
              tabindex={row.dIdx === rovingPos.day && entry.cell.slot === rovingPos.slot ? 0 : -1}
              class={['hm-cell', `level-${entry.cell.level}`, selectedKey === entry.key && 'is-selected']}
              aria-label="{row.dayLong}, {entry.slotName}: {formatListeningTime(entry.cell.seconds)}, {formatPlayCount(entry.cell.playCount, locale)}"
              onclick={() => {
                focusedPos = { day: row.dIdx, slot: entry.cell.slot };
                selectedKey = entry.key;
              }}
              onmouseenter={() => (selectedKey = entry.key)}
              onfocus={() => {
                focusedPos = { day: row.dIdx, slot: entry.cell.slot };
                selectedKey = entry.key;
              }}
              onkeydown={(e) => handleCellKeyDown(e, row.dIdx, entry.cell.slot)}
            ></button>
          </div>
        {/each}
      </div>
    {/each}
  </div>

  <div class="hm-legend" aria-hidden="true">
    <span>{t('stats.heatmap.less')}</span>
    <div class="legend-swatches">
      {#each [0, 1, 2, 3, 4] as lvl (lvl)}
        <span class={['hm-swatch', `level-${lvl}`]}></span>
      {/each}
    </div>
    <span>{t('stats.heatmap.more')}</span>
  </div>
</section>

<style>
  .heatmap-card {
    display: flex;
    flex-direction: column;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: var(--stave-space-5);
    border-radius: var(--stave-radius-floating);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
    min-inline-size: 0;
  }

  .hm-header {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-start;
    justify-content: space-between;
    gap: var(--stave-space-2);
  }

  .hm-header h2 {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .hm-sub {
    margin: 2px 0 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .hm-sub strong {
    color: var(--stave-text-primary);
    font-weight: 600;
  }

  .hm-readout {
    padding: 3px 9px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    font-size: var(--stave-text-xs);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  .hm-grid {
    display: flex;
    flex-direction: column;
    gap: 5px;
  }

  .hm-row {
    display: grid;
    grid-template-columns: 32px repeat(4, minmax(0, 1fr));
    gap: 5px;
    align-items: center;
  }

  .hm-col-head {
    text-align: center;
    font-size: var(--stave-text-xs);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
  }

  .hm-row-head {
    font-size: var(--stave-text-xs);
    font-weight: 600;
    color: var(--stave-text-tertiary);
  }

  .hm-cell-wrap {
    display: flex;
  }

  .hm-cell {
    inline-size: 100%;
    block-size: 20px;
    padding: 0;
    border-radius: 4px;
    border: 0.5px solid var(--stave-hairline);
    cursor: pointer;
    transition: opacity var(--stave-dur-micro) var(--stave-ease-out);
  }

  .hm-cell.is-selected {
    border-color: var(--stave-accent);
  }

  .level-0 {
    background-color: var(--stave-surface-low);
  }

  .level-1 {
    background-color: color-mix(in srgb, var(--stave-accent) 22%, var(--stave-surface-low));
  }

  .level-2 {
    background-color: color-mix(in srgb, var(--stave-accent) 46%, var(--stave-surface-low));
  }

  .level-3 {
    background-color: color-mix(in srgb, var(--stave-accent) 72%, var(--stave-surface-low));
  }

  .level-4 {
    background-color: var(--stave-accent);
  }

  .hm-legend {
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: var(--stave-text-xs);
    color: var(--stave-text-tertiary);
  }

  .legend-swatches {
    display: inline-flex;
    align-items: center;
    gap: 4px;
  }

  .hm-swatch {
    inline-size: 12px;
    block-size: 12px;
    border-radius: 3px;
    border: 0.5px solid var(--stave-hairline);
  }

  @media (prefers-reduced-motion: reduce) {
    .hm-cell {
      transition: none;
    }
  }

  @media (forced-colors: active) {
    .heatmap-card,
    .hm-cell,
    .hm-swatch {
      border: 1px solid CanvasText;
    }
  }
</style>
