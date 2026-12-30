<script lang="ts">
  import {
    animateDialogClose,
    animateDialogOpen,
    cancelDialogAnimation,
  } from '../lib/motion';
  import { tick } from 'svelte';
  import { buildAndFilterPaletteItems, type PaletteItem } from '../lib/commandPalette';
  import { getLocale, t } from '../lib/i18n/index.svelte';
  import type { Album, Playlist, Track } from '../lib/types';

  interface Props {
    open: boolean;
    commands: PaletteItem[];
    playlists: Playlist[];
    savedAlbums: Album[];
    tracks: Track[];
    onClose: () => void;
    onSelect: (item: PaletteItem) => void;
  }

  let {
    open,
    commands,
    playlists,
    savedAlbums,
    tracks,
    onClose,
    onSelect,
  }: Props = $props();

  let dialogEl: HTMLDialogElement | undefined = $state();
  let inputEl: HTMLInputElement | undefined = $state();
  let listEl: HTMLDivElement | undefined = $state();
  let previouslyFocusedEl: HTMLElement | null = null;
  let pointerDownOutside = false;
  let query = $state('');
  let selectedIndex = $state(0);
  let suppressHover = false;

  function isPointInsideRect(rect: DOMRect, x: number, y: number): boolean {
    return (
      rect.top <= y &&
      y <= rect.top + rect.height &&
      rect.left <= x &&
      x <= rect.left + rect.width
    );
  }

  function handlePointerDown(event: PointerEvent): void {
    const el = dialogEl;
    if (!el) return;
    if (event.target !== el) {
      pointerDownOutside = false;
      return;
    }
    pointerDownOutside = !isPointInsideRect(
      el.getBoundingClientRect(),
      event.clientX,
      event.clientY,
    );
  }

  function handlePointerUp(event: PointerEvent): void {
    const el = dialogEl;
    if (!el) return;
    if (
      pointerDownOutside &&
      event.target === el &&
      !isPointInsideRect(el.getBoundingClientRect(), event.clientX, event.clientY)
    ) {
      requestClose();
    }
    pointerDownOutside = false;
  }

  const items = $derived(
    buildAndFilterPaletteItems(query, commands, playlists, savedAlbums, tracks, 16, {
      locale: getLocale(),
      playlistSubtitle: (count) =>
        t('palette.playlistSubtitle', { tracks: t('common.tracks', { count }) }),
      albumSubtitle: (artist) => t('palette.albumSubtitle', { artist }),
      searchTitle: (q) => t('palette.searchCatalogTitle', { query: q }),
      searchSubtitle: t('palette.searchCatalogSub'),
    }),
  );

  function requestClose(): void {
    const el = dialogEl;
    if (!el || !el.open) {
      if (open) onClose();
      return;
    }
    animateDialogClose(el, 'palette', () => {
      if (el.open) el.close();
      else if (open) onClose();
    });
  }

  function closeAndSelect(item: PaletteItem): void {
    const el = dialogEl;
    if (el && el.open) {
      cancelDialogAnimation(el);
      el.close();
    }
    if (open) onClose();
    void tick().then(() => onSelect(item));
  }

  $effect(() => {
    const el = dialogEl;
    if (!el) return;
    if (open) {
      query = '';
      selectedIndex = 0;
      if (!el.open) {
        previouslyFocusedEl = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        el.showModal();
      }
      animateDialogOpen(el, 'palette');
      void tick().then(() => inputEl?.focus());
    } else if (el.open) {
      cancelDialogAnimation(el);
      el.close();
    }
  });

  $effect(() => {
    void query;
    selectedIndex = 0;
    suppressHover = true;
    if (listEl) listEl.scrollTop = 0;
  });

  $effect(() => {
    if (selectedIndex >= items.length) {
      selectedIndex = Math.max(0, items.length - 1);
    }
  });

  function scrollActiveIntoView(): void {
    void tick().then(() => {
      const activeEl = listEl?.querySelector<HTMLElement>('[aria-selected="true"]');
      activeEl?.scrollIntoView({ block: 'nearest' });
    });
  }

  function handleKeyDown(event: KeyboardEvent): void {
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      if (items.length > 0) {
        suppressHover = true;
        selectedIndex = (selectedIndex + 1) % items.length;
        scrollActiveIntoView();
      }
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      if (items.length > 0) {
        suppressHover = true;
        selectedIndex = (selectedIndex - 1 + items.length) % items.length;
        scrollActiveIntoView();
      }
    } else if (event.key === 'Home') {
      event.preventDefault();
      if (items.length > 0) {
        suppressHover = true;
        selectedIndex = 0;
        scrollActiveIntoView();
      }
    } else if (event.key === 'End') {
      event.preventDefault();
      if (items.length > 0) {
        suppressHover = true;
        selectedIndex = items.length - 1;
        scrollActiveIntoView();
      }
    } else if (event.key === 'Enter') {
      event.preventDefault();
      const target = items[selectedIndex];
      if (target) {
        closeAndSelect(target);
      }
    }
  }

  function kindLabel(kind: PaletteItem['kind']): string {
    switch (kind) {
      case 'command':
        return t('palette.kind.command');
      case 'playlist':
        return t('palette.kind.playlist');
      case 'album':
        return t('palette.kind.album');
      case 'track':
        return t('palette.kind.track');
      case 'search':
        return t('palette.kind.search');
    }
  }
</script>

<dialog
  bind:this={dialogEl}
  class="palette-dialog"
  aria-label={t('palette.aria')}
  oncancel={(e) => {
    e.preventDefault();
    requestClose();
  }}
  onclose={() => {
    if (dialogEl) cancelDialogAnimation(dialogEl);
    if (open) onClose();
    if (
      (document.activeElement === document.body || !document.activeElement) &&
      previouslyFocusedEl?.isConnected
    ) {
      previouslyFocusedEl.focus();
    }
    previouslyFocusedEl = null;
  }}
  onpointerdown={handlePointerDown}
  onpointerup={handlePointerUp}
>
  <div class="palette-card">
    <div class="palette-input-row">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <circle cx="11" cy="11" r="7" />
        <path d="m20 20-3.5-3.5" />
      </svg>
      <input
        bind:this={inputEl}
        bind:value={query}
        type="text"
        role="combobox"
        aria-autocomplete="list"
        aria-expanded={open}
        aria-controls="command-palette-listbox"
        aria-activedescendant={items.length > 0 && selectedIndex >= 0 && selectedIndex < items.length
          ? `command-palette-opt-${selectedIndex}`
          : undefined}
        aria-label={t('palette.placeholder')}
        class="palette-input"
        placeholder={t('palette.placeholder')}
        onkeydown={handleKeyDown}
      />
      <kbd class="kbd-hint">ESC</kbd>
    </div>

    <div
      id="command-palette-listbox"
      bind:this={listEl}
      class="palette-list"
      role="listbox"
      aria-label={t('palette.resultsAria')}
    >
      {#if items.length === 0}
        <p class="palette-empty">{t('palette.empty')}</p>
      {:else}
        {#each items as item, idx (item.id)}
          <button
            id={`command-palette-opt-${idx}`}
            type="button"
            role="option"
            tabindex="-1"
            aria-selected={idx === selectedIndex}
            class={['palette-item', idx === selectedIndex && 'selected']}
            onmousedown={(e) => e.preventDefault()}
            onpointermove={() => {
              if (suppressHover) {
                suppressHover = false;
                selectedIndex = idx;
              }
            }}
            onmouseenter={() => {
              if (!suppressHover) selectedIndex = idx;
            }}
            onclick={() => {
              closeAndSelect(item);
            }}
          >
            <div class="palette-item-text">
              <span class="palette-item-title">{item.title}</span>
              <span class="palette-item-sub">{item.subtitle}</span>
            </div>
            <span class="palette-kind">{kindLabel(item.kind)}</span>
          </button>
        {/each}
      {/if}
    </div>
  </div>
</dialog>

<style>
  .palette-dialog {
    margin: 12vh auto auto;
    padding: 0;
    border: 0;
    background: transparent;
    inline-size: min(560px, 92vw);
  }

  .palette-dialog::backdrop {
    background: var(--stave-scrim-strong);
  }

  .palette-card {
    background: var(--stave-surface);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: 16px;
    overflow: hidden;
    box-shadow: var(--stave-shadow-modal);
  }

  .palette-input-row {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 14px 16px;
    border-block-end: 0.5px solid var(--stave-hairline);
    color: var(--stave-text-secondary);
  }

  .palette-input-row:focus-within {
    box-shadow: inset 0 -2px 0 var(--stave-focus-ring);
  }

  .palette-input {
    flex: 1;
    border: 0;
    background: transparent;
    color: var(--stave-text-hero);
    font-size: 15px;
    font-family: var(--stave-font-sans);
    outline: none;
  }

  .kbd-hint {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    padding: 2px 6px;
    border-radius: 6px;
    border: 0.5px solid var(--stave-hairline-strong);
    color: var(--stave-text-tertiary);
  }

  .palette-list {
    max-block-size: 340px;
    overflow-y: auto;
    padding: 6px;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
  }

  .palette-empty {
    margin: 0;
    padding: 20px;
    text-align: center;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-base);
  }

  .palette-item {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    inline-size: 100%;
    padding: 10px 12px;
    border: 0;
    border-radius: 10px;
    background: transparent;
    color: var(--stave-text-primary);
    text-align: start;
    cursor: pointer;
  }

  .palette-item.selected {
    background: var(--stave-surface-elevated);
  }

  .palette-item-text {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
  }

  .palette-item-title {
    font-size: var(--stave-text-md);
    font-weight: 600;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .palette-item-sub {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .palette-kind {
    font-size: var(--stave-text-xs);
    font-weight: 600;
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
  }
</style>
