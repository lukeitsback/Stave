<script lang="ts">
  import { onMount, tick } from 'svelte';
  import { flip } from 'svelte/animate';
  import { fade } from 'svelte/transition';
  import { formatDuration } from '../lib/audioMath';
  import { t } from '../lib/i18n/index.svelte';
  import { prefersReducedMotion } from '../lib/motion';
  import type { Track } from '../lib/types';

  const FLIP_MAX_ROWS = 80;

  interface Props {
    queue: Track[];
    currentIndex: number;
    upcomingIndices: number[];
    shuffleEnabled: boolean;
    autoplayEnabled: boolean;
    autoplayLoading: boolean;
    onJumpTo: (queueIndex: number) => void;
    onMove: (fromIndex: number, toIndex: number) => void;
    onRemove: (queueIndex: number) => void;
    onClearUpcoming: () => void;
    onToggleAutoplay: () => void;
    onOpenArtist: (artistId: string | null, artistName: string) => void;
    onClose: () => void;
  }

  let {
    queue,
    currentIndex,
    upcomingIndices,
    shuffleEnabled,
    autoplayEnabled,
    autoplayLoading,
    onJumpTo,
    onMove,
    onRemove,
    onClearUpcoming,
    onToggleAutoplay,
    onOpenArtist,
    onClose,
  }: Props = $props();

  let brokenCovers: Record<string, boolean> = $state({});
  let headingEl: HTMLHeadingElement | undefined = $state();
  let listEl: HTMLOListElement | undefined = $state();
  let queueAnnouncement = $state('');
  let draggedQueueIndex: number | null = $state(null);
  let dragOverQueueIndex: number | null = $state(null);
  let dragOverEdge: 'top' | 'bottom' = $state('top');

  function announceQueue(message: string): void {
    queueAnnouncement = '';
    requestAnimationFrame(() => {
      queueAnnouncement = message;
    });
  }

  onMount(() => {
    void tick().then(() => headingEl?.focus());
  });

  let pendingMoveFocus: { stableKey: string; delta: -1 | 1 } | null = null;

  $effect(() => {
    const items = upcomingItems;
    const pending = pendingMoveFocus;
    if (!pending) return;
    const newPos = items.findIndex((it) => it.stableKey === pending.stableKey);
    if (newPos < 0) {
      pendingMoveFocus = null;
      return;
    }
    void tick().then(() => {
      if (pendingMoveFocus !== pending) return;
      const rows = listEl?.querySelectorAll<HTMLLIElement>('.queue-row-wrap');
      const row = rows?.[newPos];
      if (!row) return;
      const preferred = row.querySelector<HTMLButtonElement>(
        pending.delta < 0 ? '[data-move-up]:not(:disabled)' : '[data-move-down]:not(:disabled)',
      );
      const fallback = row.querySelector<HTMLButtonElement>(
        '[data-move-up]:not(:disabled), [data-move-down]:not(:disabled), .queue-play-btn',
      );
      (preferred ?? fallback)?.focus();
      pendingMoveFocus = null;
    });
  });

  function handleMoveButton(pos: number, delta: -1 | 1): void {
    const item = upcomingItems[pos];
    const targetItem = upcomingItems[pos + delta];
    if (!item || !targetItem) return;
    pendingMoveFocus = { stableKey: item.stableKey, delta };
    onMove(item.queueIndex, targetItem.queueIndex);
    announceQueue(
      delta < 0
        ? t('queue.movedUpAnnouncement', { title: item.track.title })
        : t('queue.movedDownAnnouncement', { title: item.track.title }),
    );
  }

  function handleRemoveButton(pos: number, item: { queueIndex: number; track: Track }): void {
    // Move focus to a surviving neighbor BEFORE async removal unmounts the clicked button.
    const rows = listEl?.querySelectorAll<HTMLLIElement>('.queue-row-wrap');
    const neighborRow = rows?.[pos + 1] ?? rows?.[pos - 1];
    const nextBtn = neighborRow?.querySelector<HTMLButtonElement>('.remove-btn, .queue-play-btn');
    (nextBtn ?? headingEl)?.focus();
    onRemove(item.queueIndex);
    announceQueue(t('queue.removedAnnouncement', { title: item.track.title }));
  }

  function handleClearButton(): void {
    headingEl?.focus();
    onClearUpcoming();
    announceQueue(t('queue.clearedAnnouncement'));
  }

  const currentTrack = $derived(
    currentIndex >= 0 && currentIndex < queue.length ? queue[currentIndex] : null,
  );
  const upcomingItems = $derived.by(() => {
    const occCounts = new Map<string, number>();
    const items: Array<{ queueIndex: number; track: Track; stableKey: string }> = [];
    for (const queueIndex of upcomingIndices) {
      const track = queue[queueIndex];
      if (!track) continue;
      const occ = occCounts.get(track.id) ?? 0;
      occCounts.set(track.id, occ + 1);
      items.push({ queueIndex, track, stableKey: `${track.id}::${occ}` });
    }
    return items;
  });
  const flipEnabled = $derived(upcomingItems.length <= FLIP_MAX_ROWS);

  function computeDropTarget(fromIdx: number, targetIdx: number, edge: 'top' | 'bottom'): number {
    if (edge === 'top') return targetIdx;
    return fromIdx < targetIdx ? targetIdx : targetIdx + 1;
  }

  function coverKey(track: Track): string {
    return `${track.id}::${track.coverUrl}`;
  }
</script>

<aside class="queue-panel" aria-label={t('queue.panelAria')}>
  <p class="visually-hidden" role="status" aria-live="polite" aria-atomic="true">{queueAnnouncement}</p>
  <header class="queue-header">
    <div class="queue-title-group">
      <h2 bind:this={headingEl} class="queue-heading" tabindex="-1">{t('queue.title')}</h2>
      <span class="queue-badge">{upcomingIndices.length}</span>
    </div>
    <div class="queue-header-actions">
      {#if upcomingIndices.length > 0}
        <button
          type="button"
          class="clear-btn"
          onclick={handleClearButton}
          aria-label={t('queue.clearQueue')}
        >
          {t('queue.clearQueue')}
        </button>
      {/if}
      <button
        type="button"
        class="icon-btn"
        onclick={onClose}
        aria-label={t('queue.closeQueueAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </div>
  </header>

  <div class="queue-body">
    {#if queue.length === 0}
      <div class="queue-state">
        <p class="state-title">{t('queue.emptyTitle')}</p>
        <p class="state-sub">{t('queue.emptySub')}</p>
      </div>
    {:else}
      {#if currentTrack}
        <section class="queue-section" aria-label={t('queue.nowPlaying')}>
          <h3 class="section-label">{t('queue.nowPlaying')}</h3>
          <div class="now-row">
            <span class="track-thumb">
              {#if currentTrack.coverUrl && !brokenCovers[coverKey(currentTrack)]}
                <img
                  src={currentTrack.coverUrl}
                  alt=""
                  loading="lazy"
                  decoding="async"
                  onerror={() => (brokenCovers[coverKey(currentTrack)] = true)}
                />
              {:else}
                <span class="thumb-fallback" aria-hidden="true">
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
                    <path d="M9 18V5l12-2v13" />
                    <circle cx="6" cy="18" r="3" />
                    <circle cx="18" cy="16" r="3" />
                  </svg>
                </span>
              {/if}
            </span>
            <span class="track-info">
              <span class="track-title active-title">{currentTrack.title}</span>
              <button
                type="button"
                class="meta-link"
                onclick={() => onOpenArtist(currentTrack.artistId, currentTrack.artist)}
              >
                {currentTrack.artist}
              </button>
            </span>
            <span class="track-duration">{formatDuration(currentTrack.durationSeconds)}</span>
          </div>
        </section>
      {/if}

      <section class="queue-section" aria-label={t('queue.upNext')}>
        <div class="section-header-row">
          <h3 class="section-label">{t('queue.upNext')}</h3>
          <button
            type="button"
            class={['autoplay-pill', autoplayEnabled && 'active']}
            aria-pressed={autoplayEnabled}
            onclick={onToggleAutoplay}
            title={t('queue.autoplayTooltip')}
          >
            {autoplayEnabled ? t('queue.autoplayOn') : t('queue.autoplayOff')}
          </button>
        </div>
        {#if shuffleEnabled}
          <span class="shuffle-hint">{t('queue.shuffleOnHint')}</span>
        {/if}
        {#if autoplayLoading}
          <p class="autoplay-loading" role="status" aria-live="polite">{t('queue.autoplayLoading')}</p>
        {/if}

        {#if upcomingIndices.length === 0}
          <p class="empty-upcoming">{t('queue.emptyUpcoming')}</p>
        {:else}
          <ol bind:this={listEl} class="upcoming-list">
            {#each upcomingItems as item, pos (item.stableKey)}
              <li
                animate:flip={{ duration: flipEnabled && !prefersReducedMotion() ? 180 : 0 }}
                out:fade={{ duration: flipEnabled && !prefersReducedMotion() ? 120 : 0 }}
                class={[
                  'queue-row-wrap',
                  flipEnabled && 'flip-active',
                  draggedQueueIndex === item.queueIndex && 'dragging',
                  dragOverQueueIndex === item.queueIndex && draggedQueueIndex !== item.queueIndex && (dragOverEdge === 'top' ? 'drag-over-top' : 'drag-over-bottom'),
                ]}
                draggable={!shuffleEnabled}
                ondragstart={(e) => {
                  if (shuffleEnabled) return;
                  draggedQueueIndex = item.queueIndex;
                  e.dataTransfer?.setData('text/plain', String(item.queueIndex));
                  if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
                }}
                ondragover={(e) => {
                  if (shuffleEnabled || draggedQueueIndex === null) return;
                  e.preventDefault();
                  const rect = (e.currentTarget as HTMLElement).getBoundingClientRect();
                  dragOverEdge = e.clientY >= rect.top + rect.height / 2 ? 'bottom' : 'top';
                  dragOverQueueIndex = item.queueIndex;
                  if (e.dataTransfer) e.dataTransfer.dropEffect = 'move';
                }}
                ondragleave={() => {
                  if (dragOverQueueIndex === item.queueIndex) dragOverQueueIndex = null;
                }}
                ondrop={(e) => {
                  e.preventDefault();
                  const from = draggedQueueIndex;
                  const edge = dragOverEdge;
                  draggedQueueIndex = null;
                  dragOverQueueIndex = null;
                  if (!shuffleEnabled && from !== null && from !== item.queueIndex) {
                    const dest = Math.min(queue.length - 1, Math.max(0, computeDropTarget(from, item.queueIndex, edge)));
                    if (dest !== from) onMove(from, dest);
                  }
                }}
                ondragend={() => {
                  draggedQueueIndex = null;
                  dragOverQueueIndex = null;
                }}
              >
                <button
                  type="button"
                  class="queue-play-btn"
                  onclick={() => onJumpTo(item.queueIndex)}
                  aria-label={t('queue.playTrackAria', { title: item.track.title, artist: item.track.artist })}
                >
                  <span class="track-thumb">
                    {#if item.track.coverUrl && !brokenCovers[coverKey(item.track)]}
                      <img
                        src={item.track.coverUrl}
                        alt=""
                        loading="lazy"
                        decoding="async"
                        onerror={() => (brokenCovers[coverKey(item.track)] = true)}
                      />
                    {:else}
                      <span class="thumb-fallback" aria-hidden="true">
                        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
                          <path d="M9 18V5l12-2v13" />
                          <circle cx="6" cy="18" r="3" />
                          <circle cx="18" cy="16" r="3" />
                        </svg>
                      </span>
                    {/if}
                    <span class="thumb-play-overlay" aria-hidden="true">
                      <svg width="12" height="12" viewBox="0 0 24 24" fill="currentColor">
                        <path d="M7 5.2v13.6L19 12 7 5.2z" />
                      </svg>
                    </span>
                  </span>
                  <span class="track-info">
                    <span class="track-title">{item.track.title}</span>
                    <span class="track-meta">{item.track.artist}</span>
                  </span>
                  <span class="track-duration">{formatDuration(item.track.durationSeconds)}</span>
                </button>
                <div class="row-actions">
                  {#if !shuffleEnabled}
                    <button
                      type="button"
                      data-move-up
                      class="row-icon-btn"
                      disabled={pos === 0}
                      aria-label={t('queue.moveTrackUpAria', { title: item.track.title })}
                      title={t('queue.moveUp')}
                      onclick={() => handleMoveButton(pos, -1)}
                    >
                      <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                        <path d="m18 15-6-6-6 6" />
                      </svg>
                    </button>
                    <button
                      type="button"
                      data-move-down
                      class="row-icon-btn"
                      disabled={pos === upcomingItems.length - 1}
                      aria-label={t('queue.moveTrackDownAria', { title: item.track.title })}
                      title={t('queue.moveDown')}
                      onclick={() => handleMoveButton(pos, 1)}
                    >
                      <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                        <path d="m6 9 6 6 6-6" />
                      </svg>
                    </button>
                  {/if}
                  <button
                    type="button"
                    class="row-icon-btn remove-btn"
                    aria-label={t('queue.removeTrackAria', { title: item.track.title })}
                    title={t('queue.removeFromQueue')}
                    onclick={() => handleRemoveButton(pos, item)}
                  >
                    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">
                      <path d="M18 6 6 18M6 6l12 12" />
                    </svg>
                  </button>
                </div>
              </li>
            {/each}
          </ol>
        {/if}
      </section>
    {/if}
  </div>
</aside>

<style>
  .queue-panel {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    min-block-size: 0;
    background-color: var(--stave-surface-low);
    border-inline-start: 0.5px solid var(--stave-hairline);
    animation: rail-enter var(--stave-dur-normal) var(--stave-ease-out) both;
  }

  @keyframes rail-enter {
    from {
      opacity: 0;
      transform: translateX(14px);
    }
    to {
      opacity: 1;
      transform: translateX(0);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .queue-panel,
    .clear-btn,
    .queue-row-wrap,
    .thumb-play-overlay,
    .row-actions,
    .row-icon-btn {
      animation: none;
      transition: none;
    }
  }

  .queue-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-2);
    padding: var(--stave-space-3) var(--stave-space-4);
    border-block-end: 0.5px solid var(--stave-hairline);
    flex-shrink: 0;
  }

  .queue-title-group {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    min-inline-size: 0;
  }

  .queue-heading {
    margin: 0;
    font-size: 15px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: var(--stave-text-hero);
  }

  .queue-badge {
    font-size: var(--stave-text-sm);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
  }

  .queue-header-actions {
    display: flex;
    align-items: center;
    gap: var(--stave-space-1);
    flex-shrink: 0;
  }

  .clear-btn {
    padding: 4px var(--stave-space-2);
    border: 0;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
    white-space: nowrap;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .clear-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .icon-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 32px;
    block-size: 32px;
    padding: 0;
    border: 1px solid transparent;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    cursor: pointer;
  }

  .icon-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .queue-body {
    flex: 1;
    min-block-size: 0;
    overflow-y: auto;
    padding: var(--stave-space-4);
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-5);
  }

  .queue-state {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    text-align: center;
    gap: var(--stave-space-2);
    min-block-size: 200px;
    padding: var(--stave-space-4);
  }

  .state-title {
    margin: 0;
    font-size: 15px;
    font-weight: 600;
    color: var(--stave-text-primary);
  }

  .state-sub {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .queue-section {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .section-header-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-2);
  }

  .section-label {
    margin: 0;
    font-size: var(--stave-text-xs);
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: var(--stave-text-tertiary);
  }

  .shuffle-hint {
    font-size: var(--stave-text-xs);
    font-weight: 500;
    color: var(--stave-text-secondary);
  }

  .autoplay-pill {
    padding: 2px var(--stave-space-2);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-xs);
    font-weight: 700;
    cursor: pointer;
    white-space: nowrap;
  }

  .autoplay-pill:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .autoplay-pill.active {
    background-color: var(--stave-accent);
    border-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .autoplay-loading {
    margin: 0;
    font-size: var(--stave-text-xs);
    color: var(--stave-text-secondary);
  }

  .meta-link {
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-xs);
    text-align: start;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    max-inline-size: 100%;
    cursor: pointer;
  }

  .meta-link:hover {
    color: var(--stave-text-hero);
    text-decoration: underline;
  }

  .now-row {
    display: grid;
    grid-template-columns: 42px minmax(0, 1fr) auto;
    align-items: center;
    gap: var(--stave-space-3);
    padding: var(--stave-space-2);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: 10px;
    background-color: var(--stave-surface);
  }

  .empty-upcoming {
    margin: 0;
    padding: var(--stave-space-3);
    border: 1px dashed var(--stave-hairline-strong);
    border-radius: var(--stave-radius-card);
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    text-align: center;
  }

  .upcoming-list {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
    gap: 0;
  }

  .queue-row-wrap {
    position: relative;
    display: flex;
    align-items: center;
    gap: var(--stave-space-0-5);
    padding-inline-end: 4px;
    border-radius: var(--stave-radius-mini-thumb);
    border-block-end: 0.5px solid var(--stave-hairline);
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), opacity var(--stave-dur-micro) var(--stave-ease-out);
    content-visibility: auto;
    contain-intrinsic-size: auto 56px;
  }

  .queue-row-wrap.flip-active {
    content-visibility: visible;
  }

  .queue-row-wrap[draggable='true'] {
    cursor: grab;
  }

  .queue-row-wrap.dragging {
    opacity: 0.45;
  }

  .queue-row-wrap.drag-over-top::before,
  .queue-row-wrap.drag-over-bottom::after {
    content: '';
    position: absolute;
    inset-inline: 6px;
    block-size: 2px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    pointer-events: none;
    z-index: 2;
  }

  .queue-row-wrap.drag-over-top::before {
    inset-block-start: -1px;
  }

  .queue-row-wrap.drag-over-bottom::after {
    inset-block-end: -1px;
  }

  .queue-row-wrap:hover,
  .queue-row-wrap:focus-within {
    background-color: var(--stave-surface);
    border-block-end-color: transparent;
  }

  .queue-row-wrap:last-child {
    border-block-end-color: transparent;
  }

  .queue-play-btn {
    flex: 1;
    min-inline-size: 0;
    display: grid;
    grid-template-columns: 36px minmax(0, 1fr) auto;
    align-items: center;
    gap: var(--stave-space-2);
    padding: 7px var(--stave-space-2);
    border: 0;
    border-radius: var(--stave-radius-mini-thumb);
    background: transparent;
    color: var(--stave-text-primary);
    text-align: start;
    cursor: pointer;
  }

  .track-thumb {
    position: relative;
    inline-size: 36px;
    block-size: 36px;
    border-radius: var(--stave-radius-thumb);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }

  .now-row .track-thumb {
    inline-size: 42px;
    block-size: 42px;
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

  .queue-row-wrap:hover .thumb-play-overlay,
  .queue-row-wrap:focus-within .thumb-play-overlay {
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
    display: flex;
    flex-direction: column;
    gap: 1px;
    min-inline-size: 0;
  }

  .track-title {
    font-size: var(--stave-text-md);
    font-weight: 600;
    color: var(--stave-text-primary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .active-title {
    color: var(--stave-text-hero);
    font-weight: 700;
  }

  .track-meta {
    font-size: var(--stave-text-xs);
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .track-duration {
    font-size: var(--stave-text-xs);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
  }

  .row-actions {
    display: flex;
    align-items: center;
    gap: 1px;
    flex-shrink: 0;
    opacity: 0;
    transition: opacity var(--stave-dur-micro) ease-out;
  }

  .queue-row-wrap:hover .row-actions,
  .queue-row-wrap:focus-within .row-actions {
    opacity: 1;
  }

  @media (hover: none) {
    .row-actions {
      opacity: 1;
    }
  }

  .row-icon-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 32px;
    block-size: 32px;
    padding: 0;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    cursor: pointer;
    transition: background-color var(--stave-dur-micro) ease-out, color var(--stave-dur-micro) ease-out;
  }

  .row-icon-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .row-icon-btn:disabled {
    color: var(--stave-disabled-fg);
    opacity: 0.45;
    cursor: not-allowed;
  }

  .remove-btn:hover:not(:disabled) {
    color: var(--stave-destructive);
  }

  .visually-hidden:where(:not(:focus-within, :active)) {
    position: absolute !important;
    clip-path: inset(50%) !important;
    overflow: hidden !important;
    inline-size: 1px !important;
    block-size: 1px !important;
    margin: -1px !important;
    padding: 0 !important;
    border: 0 !important;
    white-space: nowrap !important;
  }
</style>
