<script module lang="ts">
  let nextMenuId = 0;
  let listenerRefCount = 0;

  function delegatedContextMenuHandler(e: MouseEvent): void {
    const target = e.target as Element | null;
    const row = target?.closest('.track-row-wrap, .media-card');
    if (!row) return;
    const trigger = row.querySelector<HTMLButtonElement>('[data-track-menu-trigger]');
    if (!trigger) return;
    e.preventDefault();
    e.stopPropagation();
    trigger.dispatchEvent(
      new CustomEvent('stave-context-menu', {
        detail: { x: e.clientX, y: e.clientY },
      }),
    );
  }
</script>

<script lang="ts">
  import { tick } from 'svelte';
  import { t } from '../lib/i18n/index.svelte';
  import type { Track } from '../lib/types';

  interface Props {
    track: Track;
    liked: boolean;
    compact?: boolean;
    showInlineLike?: boolean;
    onPlayNext: (track: Track) => void;
    onAddToQueue: (track: Track) => void;
    onStartRadio: (track: Track) => void;
    onToggleLike: (track: Track) => void;
    onOpenAddToPlaylist: (track: Track) => void;
    onAddToParty?: (track: Track) => void;
    isDownloaded?: boolean;
    isDownloading?: boolean;
    onDownloadTrack?: (track: Track) => void;
    onRemoveDownload?: (track: Track) => void;
    onOpenArtist?: (artistId: string | null, artistName: string) => void;
    onOpenAlbum?: (albumId: string | null, albumTitle: string, artistName: string) => void;
  }

  let {
    track,
    liked,
    compact = false,
    showInlineLike = true,
    onPlayNext,
    onAddToQueue,
    onStartRadio,
    onToggleLike,
    onOpenAddToPlaylist,
    onAddToParty,
    isDownloaded = false,
    isDownloading = false,
    onDownloadTrack,
    onRemoveDownload,
    onOpenArtist,
    onOpenAlbum,
  }: Props = $props();

  const menuId = `track-action-menu-${++nextMenuId}`;
  let triggerEl: HTMLButtonElement | undefined = $state();
  let popoverEl: HTMLDivElement | undefined = $state();
  let menuMounted = $state(false);
  let contextCoords: { x: number; y: number } | null = null;
  let originStyle = $state('top right');
  let restoringFocus = false;

  function getMenuItems(): HTMLButtonElement[] {
    if (!popoverEl) return [];
    return Array.from(
      popoverEl.querySelectorAll<HTMLButtonElement>('[role="menuitem"]:not(:disabled)'),
    );
  }

  function focusMenuItem(index: number): void {
    const items = getMenuItems();
    if (items.length === 0) return;
    const target = ((index % items.length) + items.length) % items.length;
    items.forEach((item, i) => {
      item.tabIndex = i === target ? 0 : -1;
    });
    items[target]?.focus();
  }

  function closePopover(restoreFocus = false): void {
    contextCoords = null;
    if (restoreFocus) restoringFocus = true;
    try {
      popoverEl?.hidePopover();
    } catch {
      // Popover might already be closed or unsupported
    }
    menuMounted = false;
    if (restoreFocus) {
      restoringFocus = false;
      triggerEl?.focus();
    }
  }

  function positionAt(clientX: number, clientY: number, fromContext: boolean): void {
    if (!popoverEl) return;
    const rect = popoverEl.getBoundingClientRect();
    const menuWidth = Math.ceil(rect.width || 220);
    const menuHeight = Math.ceil(rect.height || 260);
    const margin = 8;
    const maxLeft = Math.max(margin, window.innerWidth - menuWidth - margin);
    const rawLeft = fromContext ? clientX : clientX - menuWidth;
    const left = Math.min(maxLeft, Math.max(margin, rawLeft));
    const fitsRight = clientX + menuWidth <= window.innerWidth - margin;
    const fitsBelow = clientY + menuHeight <= window.innerHeight - margin;
    const maxTop = Math.max(margin, window.innerHeight - menuHeight - margin);
    const top = fitsBelow
      ? Math.min(maxTop, Math.max(margin, clientY))
      : Math.max(margin, clientY - menuHeight);
    const vert = fitsBelow ? 'top' : 'bottom';
    const horiz = fromContext ? (fitsRight ? 'left' : 'right') : 'right';
    originStyle = `${vert} ${horiz}`;
    popoverEl.style.position = 'fixed';
    popoverEl.style.inset = 'auto';
    popoverEl.style.margin = '0';
    popoverEl.style.left = `${left}px`;
    popoverEl.style.top = `${top}px`;
  }

  function positionFromTrigger(): void {
    if (!triggerEl || !popoverEl) return;
    const rect = triggerEl.getBoundingClientRect();
    positionAt(rect.right, rect.bottom + 4, false);
  }

  async function openMenu(
    coords: { x: number; y: number } | null,
    focusTarget: 'first' | 'last' = 'first',
  ): Promise<void> {
    if (menuMounted && popoverEl) {
      try {
        if (popoverEl.matches(':popover-open')) {
          closePopover(!coords);
          if (!coords) return;
        }
      } catch {
        // Ignore popover state error
      }
    }
    contextCoords = coords;
    menuMounted = true;
    await tick();
    if (!popoverEl) return;
    try {
      popoverEl.style.position = 'fixed';
      popoverEl.style.inset = 'auto';
      popoverEl.style.margin = '0';
      popoverEl.style.left = '0px';
      popoverEl.style.top = '0px';
      popoverEl.showPopover();
    } catch {
      contextCoords = null;
      menuMounted = false;
      return;
    }
    if (contextCoords) {
      positionAt(contextCoords.x, contextCoords.y, true);
    } else {
      positionFromTrigger();
    }
    const items = getMenuItems();
    focusMenuItem(focusTarget === 'last' ? items.length - 1 : 0);
  }

  function handleMenuKeyDown(event: KeyboardEvent): void {
    const items = getMenuItems();
    if (items.length === 0) return;
    const currentIdx = items.indexOf(document.activeElement as HTMLButtonElement);
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      focusMenuItem(currentIdx < 0 ? 0 : currentIdx + 1);
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      focusMenuItem(currentIdx < 0 ? items.length - 1 : currentIdx - 1);
    } else if (event.key === 'Home') {
      event.preventDefault();
      focusMenuItem(0);
    } else if (event.key === 'End') {
      event.preventDefault();
      focusMenuItem(items.length - 1);
    } else if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      closePopover(true);
    } else if (event.key === 'Tab') {
      event.preventDefault();
      closePopover(true);
    }
  }

  function handleToggleEvent(event: Event): void {
    const toggleEvent = event as ToggleEvent;
    if (toggleEvent.newState === 'closed') {
      const hadFocusInside = Boolean(
        popoverEl && popoverEl.contains(document.activeElement),
      );
      contextCoords = null;
      menuMounted = false;
      if (
        !restoringFocus &&
        (hadFocusInside ||
          document.activeElement === document.body ||
          !document.activeElement)
      ) {
        triggerEl?.focus();
      }
    }
  }

  $effect(() => {
    if (typeof document !== 'undefined') {
      if (listenerRefCount === 0) {
        document.addEventListener('contextmenu', delegatedContextMenuHandler);
      }
      listenerRefCount += 1;
    }
    const btn = triggerEl;
    const onDelegated = (e: Event) => {
      const detail = (e as CustomEvent<{ x: number; y: number }>).detail;
      if (detail) {
        void openMenu(detail);
      }
    };
    btn?.addEventListener('stave-context-menu', onDelegated);
    return () => {
      btn?.removeEventListener('stave-context-menu', onDelegated);
      if (typeof document !== 'undefined') {
        listenerRefCount = Math.max(0, listenerRefCount - 1);
        if (listenerRefCount === 0) {
          document.removeEventListener('contextmenu', delegatedContextMenuHandler);
        }
      }
    };
  });

  function runAction(action: () => void): void {
    closePopover(false);
    action();
    void tick().then(() => {
      if (document.activeElement === document.body || !document.activeElement) {
        triggerEl?.focus();
      }
    });
  }
</script>

<div class={['track-action-menu', compact && 'is-compact']}>
  {#if !compact && !track.id.startsWith('local_') && (onDownloadTrack || onRemoveDownload)}
    <button
      type="button"
      class={['action-btn', 'download-btn', isDownloaded && 'downloaded', isDownloading && 'downloading']}
      disabled={isDownloading}
      aria-pressed={isDownloaded}
      aria-label={isDownloading ? t('trackMenu.downloadingTrackAria', { title: track.title }) : isDownloaded ? t('trackMenu.removeDownloadTrackAria', { title: track.title }) : t('trackMenu.downloadTrackAria', { title: track.title })}
      title={isDownloading ? t('player.downloadingEllipsis') : isDownloaded ? t('player.downloadedRemoveTitle') : t('trackMenu.downloadOffline')}
      onclick={(e) => {
        e.stopPropagation();
        if (isDownloaded && onRemoveDownload) {
          onRemoveDownload(track);
        } else if (!isDownloaded && onDownloadTrack) {
          onDownloadTrack(track);
        }
      }}
    >
      {#if isDownloading}
        <svg class="spin-dl" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">
          <path d="M21 12a9 9 0 1 1-2.64-6.36" />
        </svg>
      {:else if isDownloaded}
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="m8.5 12.2 2.3 2.3 4.7-4.8" />
        </svg>
      {:else}
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M12 3v12" />
          <path d="m7 10 5 5 5-5" />
          <path d="M5 20h14" />
        </svg>
      {/if}
    </button>
  {/if}

  {#if showInlineLike && !compact}
    <button
      type="button"
      class={['action-btn', 'like-btn', liked && 'liked']}
      aria-pressed={liked}
      aria-label={liked ? t('trackMenu.unlikeTrackAria', { title: track.title }) : t('trackMenu.likeTrackAria', { title: track.title })}
      title={liked ? t('player.removeFromLiked') : t('player.addToLiked')}
      onclick={(e) => {
        e.stopPropagation();
        onToggleLike(track);
      }}
    >
      <svg
        width="15"
        height="15"
        viewBox="0 0 24 24"
        fill={liked ? 'currentColor' : 'none'}
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
        aria-hidden="true"
      >
        <path d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z" />
      </svg>
    </button>
  {/if}

  <button
    type="button"
    bind:this={triggerEl}
    data-track-menu-trigger
    class={['action-btn', 'more-btn', compact && 'compact']}
    aria-label={t('trackMenu.moreActionsForAria', { title: track.title })}
    aria-haspopup="menu"
    aria-expanded={menuMounted}
    aria-controls={menuMounted ? menuId : undefined}
    title={t('trackMenu.moreActionsTitle')}
    onkeydown={(e) => {
      if (e.key === 'ArrowDown') {
        e.preventDefault();
        void openMenu(null, 'first');
      } else if (e.key === 'ArrowUp') {
        e.preventDefault();
        void openMenu(null, 'last');
      }
    }}
    onclick={(e) => {
      e.stopPropagation();
      void openMenu(null, 'first');
    }}
  >
    <svg
      width="16"
      height="16"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      stroke-width="2"
      stroke-linecap="round"
      stroke-linejoin="round"
      aria-hidden="true"
    >
      <circle cx="12" cy="12" r="1" />
      <circle cx="19" cy="12" r="1" />
      <circle cx="5" cy="12" r="1" />
    </svg>
  </button>

  {#if menuMounted}
    <div
      id={menuId}
      bind:this={popoverEl}
      popover="auto"
      role="menu"
      tabindex="-1"
      aria-label={t('trackMenu.moreActionsForAria', { title: track.title })}
      data-track-action-menu-popover
      class="track-menu-popover"
      style:transform-origin={originStyle}
      ontoggle={handleToggleEvent}
      onkeydown={handleMenuKeyDown}
    >
      <button type="button" role="menuitem" tabindex="-1" class="menu-item" onclick={() => runAction(() => onPlayNext(track))}>
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M3 6h12M3 12h8M3 18h12" />
          <path d="m16 9 4 3-4 3V9Z" />
        </svg>
        <span>{t('trackMenu.playNext')}</span>
      </button>

      <button type="button" role="menuitem" tabindex="-1" class="menu-item" onclick={() => runAction(() => onAddToQueue(track))}>
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M3 6h14M3 12h14M3 18h8" />
          <path d="M18 15v6M15 18h6" />
        </svg>
        <span>{t('trackMenu.addToQueue')}</span>
      </button>

      <button type="button" role="menuitem" tabindex="-1" class="menu-item" onclick={() => runAction(() => onStartRadio(track))}>
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <circle cx="12" cy="12" r="2" />
          <path d="M16.24 7.76a6 6 0 0 1 0 8.49M7.76 16.24a6 6 0 0 1 0-8.49" />
          <path d="M19.07 4.93a10 10 0 0 1 0 14.14M4.93 19.07a10 10 0 0 1 0-14.14" />
        </svg>
        <span>{t('trackMenu.startRadio')}</span>
      </button>

      <hr class="menu-sep" />

      <button type="button" role="menuitem" tabindex="-1" class="menu-item" onclick={() => runAction(() => onOpenAddToPlaylist(track))}>
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M12 5v14M5 12h14" />
        </svg>
        <span>{t('trackMenu.addToPlaylistEllipsis')}</span>
      </button>

      {#if onAddToParty}
        <button type="button" role="menuitem" tabindex="-1" class="menu-item" onclick={() => runAction(() => onAddToParty(track))}>
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" />
            <circle cx="9" cy="7" r="4" />
          </svg>
          <span>{t('trackMenu.addToParty')}</span>
        </button>
      {/if}

      {#if isDownloaded && onRemoveDownload}
        <button type="button" role="menuitem" tabindex="-1" class="menu-item" onclick={() => runAction(() => onRemoveDownload(track))}>
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M3 6h18M8 6V4h8v2M19 6l-1 14H6L5 6" />
          </svg>
          <span>{t('trackMenu.removeDownload')}</span>
        </button>
      {:else if onDownloadTrack}
        <button type="button" role="menuitem" tabindex="-1" class="menu-item" onclick={() => runAction(() => onDownloadTrack(track))}>
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M12 3v12m-5-5 5 5 5-5M5 20h14" />
          </svg>
          <span>{t('trackMenu.downloadOffline')}</span>
        </button>
      {/if}

      <button type="button" role="menuitem" tabindex="-1" class="menu-item" onclick={() => runAction(() => onToggleLike(track))}>
        <svg width="15" height="15" viewBox="0 0 24 24" fill={liked ? 'currentColor' : 'none'} stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z" />
        </svg>
        <span>{liked ? t('player.removeFromLiked') : t('player.addToLiked')}</span>
      </button>

      {#if (onOpenArtist && track.artist) || (onOpenAlbum && track.album)}
        <hr class="menu-sep" />

        {#if onOpenArtist && track.artist}
          <button
            type="button"
            role="menuitem"
            tabindex="-1"
            class="menu-item"
            onclick={() => runAction(() => onOpenArtist(track.artistId, track.artist))}
          >
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <circle cx="12" cy="8" r="4" />
              <path d="M4 20c1.5-4 14.5-4 16 0" />
            </svg>
            <span>{t('trackMenu.goToArtist')}</span>
          </button>
        {/if}

        {#if onOpenAlbum && track.album}
          <button
            type="button"
            role="menuitem"
            tabindex="-1"
            class="menu-item"
            onclick={() => runAction(() => onOpenAlbum(track.albumId, track.album, track.artist))}
          >
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <circle cx="12" cy="12" r="9" />
              <circle cx="12" cy="12" r="2.5" />
            </svg>
            <span>{t('trackMenu.goToAlbum')}</span>
          </button>
        {/if}
      {/if}
    </div>
  {/if}
</div>

<style>
  .track-action-menu {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-0-5);
    flex-shrink: 0;
  }

  .action-btn {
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
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), color var(--stave-dur-micro) var(--stave-ease-out), opacity var(--stave-dur-micro) var(--stave-ease-out);
  }

  .action-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .action-btn:focus-visible {
    outline: 2px solid var(--stave-focus-ring);
    outline-offset: 2px;
  }

  .download-btn.downloaded {
    color: var(--stave-text-hero);
  }

  .spin-dl {
    animation: dl-spin 850ms linear infinite;
  }

  @keyframes dl-spin {
    to {
      rotate: 360deg;
    }
  }

  @media (prefers-reduced-motion: no-preference) {
    .action-btn:active {
      scale: 0.94;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .spin-dl {
      animation: none;
    }

    .action-btn {
      transition: none;
    }
  }

  .like-btn,
  .download-btn {
    opacity: 0.45;
  }

  .like-btn.liked {
    opacity: 1;
    color: var(--stave-accent);
  }

  .download-btn.downloaded,
  .download-btn.downloading {
    opacity: 1;
    color: var(--stave-text-hero);
  }

  :global(.track-row-wrap:hover) .like-btn,
  :global(.track-row-wrap:focus-within) .like-btn,
  :global(.track-row-wrap:hover) .download-btn,
  :global(.track-row-wrap:focus-within) .download-btn {
    opacity: 1;
  }

  @media (hover: none) {
    .like-btn,
    .download-btn {
      opacity: 1;
    }
  }

  .more-btn.compact {
    inline-size: 32px;
    block-size: 32px;
    background-color: color-mix(in srgb, #121414 86%, transparent);
    color: var(--stave-on-artwork);
  }

  .more-btn.compact:hover {
    background-color: color-mix(in srgb, #121414 90%, transparent);
    color: var(--stave-on-artwork);
  }

  .track-menu-popover {
    min-inline-size: 204px;
    max-inline-size: 260px;
    max-block-size: calc(100dvh - 16px);
    overflow-y: auto;
    padding: 6px;
    border-radius: 12px;
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    border: 0.5px solid var(--stave-hairline-strong);
    box-shadow: var(--stave-shadow-raised);
  }

  .track-menu-popover:is(:popover-open, :global(.\:popover-open)) {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
  }

  @media (prefers-reduced-motion: no-preference) {
    .track-menu-popover:is(:popover-open, :global(.\:popover-open)) {
      animation:
        menu-grow var(--stave-dur-fast) var(--stave-ease-spring) both,
        menu-fade-in var(--stave-dur-micro) var(--stave-ease-out) both;
    }
  }

  @keyframes menu-grow {
    from {
      transform: scale(0.92);
    }
  }

  @keyframes menu-fade-in {
    from {
      opacity: 0;
    }
  }

  .menu-item {
    display: flex;
    align-items: center;
    gap: 10px;
    inline-size: 100%;
    padding: 8px 10px;
    border: 0;
    border-radius: var(--stave-radius-mini-thumb);
    background: transparent;
    color: var(--stave-text-primary);
    font-size: var(--stave-text-base);
    font-weight: 500;
    text-align: start;
    cursor: pointer;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .menu-item:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .menu-item:focus-visible {
    outline: 2px solid var(--stave-focus-ring);
    outline-offset: -2px;
  }

  @media (prefers-reduced-motion: no-preference) {
    .menu-item:active {
      scale: 0.98;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .menu-item {
      transition: none;
    }
  }

  .menu-item svg {
    flex-shrink: 0;
    color: var(--stave-text-secondary);
  }

  .menu-item:hover svg {
    color: var(--stave-text-hero);
  }

  .menu-sep {
    margin: 4px 2px;
    border: 0;
    border-block-start: 0.5px solid var(--stave-hairline);
  }
</style>
