<script lang="ts">
  import { t } from '../lib/i18n/index.svelte';
  import type { AppView, LibraryTab } from '../lib/types';
  import StaveLogo from './StaveLogo.svelte';

  interface Props {
    activeView: AppView;
    activeLibraryTab: LibraryTab;
    likedCount: number;
    playlistsCount: number;
    savedAlbumsCount: number;
    followedArtistsCount?: number;
    downloadedCount?: number;
    localTrackCount: number;
    partyRoomCode?: string;
    onNavigate: (view: AppView, tab?: LibraryTab) => void;
    onOpenSettings: () => void;
    onOpenPalette?: () => void;
    onOpenShortcuts?: () => void;
  }

  let {
    activeView,
    activeLibraryTab,
    likedCount,
    playlistsCount,
    savedAlbumsCount,
    followedArtistsCount = 0,
    downloadedCount = 0,
    localTrackCount,
    partyRoomCode = '',
    onNavigate,
    onOpenSettings,
    onOpenPalette,
    onOpenShortcuts,
  }: Props = $props();

  let sidebarEl: HTMLElement | undefined = $state();
  let indicatorReady = $state(false);
  let indicatorVisible = $state(false);
  let indicatorY = $state(0);
  let indicatorH = $state(34);
  const activeKey = $derived(
    activeView === 'library' ? `library:${activeLibraryTab}` : activeView,
  );
  const btnRefs: Record<string, HTMLButtonElement | undefined> = $state({});

  function measureIndicator(): void {
    const host = sidebarEl;
    const target =
      activeView === 'library'
        ? btnRefs[`library:${activeLibraryTab}`] ?? btnRefs['library']
        : btnRefs[activeView];
    if (!host || !target) {
      indicatorVisible = false;
      return;
    }
    const hostRect = host.getBoundingClientRect();
    const targetRect = target.getBoundingClientRect();
    indicatorY = Math.round(targetRect.top - hostRect.top + host.scrollTop);
    indicatorH = Math.max(24, Math.round(targetRect.height));
    indicatorVisible = true;
    if (!indicatorReady) {
      requestAnimationFrame(() => {
        indicatorReady = true;
      });
    }
  }

  $effect(() => {
    void activeKey;
    measureIndicator();
  });

  $effect(() => {
    const host = sidebarEl;
    if (!host || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(() => measureIndicator());
    ro.observe(host);
    return () => ro.disconnect();
  });
</script>

<aside bind:this={sidebarEl} class="sidebar" aria-label={t('sidebar.mainNavAria')}>
  <span
    class={['sidebar-active-indicator', indicatorVisible && 'visible', indicatorReady && 'animate']}
    style:transform="translateY({indicatorY}px) scaleY({indicatorH / 36})"
    aria-hidden="true"
  ></span>
  <div class="sidebar-brand">
    <StaveLogo size={24} showWordmark={true} />
  </div>

  {#if onOpenPalette}
    <button
      type="button"
      class="palette-trigger"
      onclick={onOpenPalette}
      aria-label={t('sidebar.quickSearchAria')}
    >
      <span>{t('sidebar.quickSearch')}</span>
      <kbd>Ctrl+K</kbd>
    </button>
  {/if}

  <nav class="nav-group" aria-label={t('sidebar.viewsAria')}>
    <button
      bind:this={btnRefs['home']}
      type="button"
      class={['nav-item', activeView === 'home' && 'active']}
      aria-current={activeView === 'home' ? 'page' : undefined}
      onclick={() => onNavigate('home')}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M3 10.5 12 3l9 7.5" />
        <path d="M5 9.5V20a1 1 0 0 0 1 1h4.5v-6h3v6H18a1 1 0 0 0 1-1V9.5" />
      </svg>
      <span class="nav-label">{t('sidebar.home')}</span>
    </button>

    <button
      bind:this={btnRefs['search']}
      type="button"
      class={['nav-item', activeView === 'search' && 'active']}
      aria-current={activeView === 'search' ? 'page' : undefined}
      onclick={() => onNavigate('search')}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <circle cx="11" cy="11" r="7" />
        <path d="m20 20-3.5-3.5" />
      </svg>
      <span class="nav-label">{t('sidebar.search')}</span>
    </button>

    <button
      bind:this={btnRefs['library']}
      type="button"
      class={['nav-item', activeView === 'library' && 'active']}
      aria-current={activeView === 'library' ? 'page' : undefined}
      onclick={() => onNavigate('library', activeLibraryTab)}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M4 19.5V4.5" />
        <path d="M9 19.5V4.5" />
        <path d="m14 5 5.5 14" />
      </svg>
      <span class="nav-label">{t('sidebar.library')}</span>
    </button>

    <button
      bind:this={btnRefs['party']}
      type="button"
      class={['nav-item', activeView === 'party' && 'active']}
      aria-current={activeView === 'party' ? 'page' : undefined}
      onclick={() => onNavigate('party')}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" />
        <circle cx="9" cy="7" r="4" />
        <path d="M22 21v-2a4 4 0 0 0-3-3.87" />
        <path d="M16 3.13a4 4 0 0 1 0 7.75" />
      </svg>
      <span class="nav-label">{t('sidebar.party')}</span>
      {#if partyRoomCode}
        <span class="party-pill">{partyRoomCode}</span>
      {/if}
    </button>

    <button
      bind:this={btnRefs['stats']}
      type="button"
      class={['nav-item', activeView === 'stats' && 'active']}
      aria-current={activeView === 'stats' ? 'page' : undefined}
      onclick={() => onNavigate('stats')}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M3 3v18h18" />
        <path d="M7 16v-5" />
        <path d="M12 16V8" />
        <path d="M17 16v-3" />
      </svg>
      <span class="nav-label">{t('sidebar.stats')}</span>
    </button>
  </nav>

  <div class="library-shortcuts" role="group" aria-label={t('sidebar.librarySectionsAria')}>
    <p class="section-label">{t('sidebar.yourMusic')}</p>

    <button
      bind:this={btnRefs['library:likes']}
      type="button"
      class={['sub-item', activeView === 'library' && activeLibraryTab === 'likes' && 'active']}
      aria-current={activeView === 'library' && activeLibraryTab === 'likes' ? 'page' : undefined}
      onclick={() => onNavigate('library', 'likes')}
    >
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z" />
      </svg>
      <span class="nav-label">{t('sidebar.liked')}</span>
      <span class="count-badge">{likedCount}</span>
    </button>

    <button
      bind:this={btnRefs['library:playlists']}
      type="button"
      class={['sub-item', activeView === 'library' && activeLibraryTab === 'playlists' && 'active']}
      aria-current={activeView === 'library' && activeLibraryTab === 'playlists' ? 'page' : undefined}
      onclick={() => onNavigate('library', 'playlists')}
    >
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M3 6h13M3 12h13M3 18h9" />
        <path d="M19 13v8M15 17h8" />
      </svg>
      <span class="nav-label">{t('sidebar.playlists')}</span>
      <span class="count-badge">{playlistsCount}</span>
    </button>

    <button
      bind:this={btnRefs['library:albums']}
      type="button"
      class={['sub-item', activeView === 'library' && activeLibraryTab === 'albums' && 'active']}
      aria-current={activeView === 'library' && activeLibraryTab === 'albums' ? 'page' : undefined}
      onclick={() => onNavigate('library', 'albums')}
    >
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <circle cx="12" cy="12" r="9" />
        <circle cx="12" cy="12" r="2.5" />
      </svg>
      <span class="nav-label">{t('sidebar.albums')}</span>
      <span class="count-badge">{savedAlbumsCount}</span>
    </button>

    <button
      bind:this={btnRefs['library:artists']}
      type="button"
      class={['sub-item', activeView === 'library' && activeLibraryTab === 'artists' && 'active']}
      aria-current={activeView === 'library' && activeLibraryTab === 'artists' ? 'page' : undefined}
      onclick={() => onNavigate('library', 'artists')}
    >
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <circle cx="12" cy="8" r="4" />
        <path d="M4 20c1.5-4 14.5-4 16 0" />
      </svg>
      <span class="nav-label">{t('sidebar.artists')}</span>
      <span class="count-badge">{followedArtistsCount}</span>
    </button>

    <button
      bind:this={btnRefs['library:downloads']}
      type="button"
      class={['sub-item', activeView === 'library' && activeLibraryTab === 'downloads' && 'active']}
      aria-current={activeView === 'library' && activeLibraryTab === 'downloads' ? 'page' : undefined}
      onclick={() => onNavigate('library', 'downloads')}
    >
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M12 3v12" />
        <path d="m7 10 5 5 5-5" />
        <path d="M5 20h14" />
      </svg>
      <span class="nav-label">{t('sidebar.downloads')}</span>
      <span class="count-badge">{downloadedCount}</span>
    </button>

    <button
      bind:this={btnRefs['library:local']}
      type="button"
      class={['sub-item', activeView === 'library' && activeLibraryTab === 'local' && 'active']}
      aria-current={activeView === 'library' && activeLibraryTab === 'local' ? 'page' : undefined}
      onclick={() => onNavigate('library', 'local')}
    >
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z" />
      </svg>
      <span class="nav-label">{t('sidebar.onThisDevice')}</span>
      <span class="count-badge">{localTrackCount}</span>
    </button>
  </div>

  <div class="sidebar-footer">
    {#if onOpenShortcuts}
      <button
        type="button"
        class="nav-item shortcuts-btn"
        onclick={onOpenShortcuts}
        aria-label={t('sidebar.shortcutsAria')}
      >
        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <rect x="2" y="5" width="20" height="14" rx="2" />
          <path d="M6 9h.01M10 9h.01M14 9h.01M18 9h.01M8 13h8" />
        </svg>
        <span class="nav-label">{t('sidebar.shortcuts')}</span>
        <kbd class="shortcut-kbd">?</kbd>
      </button>
    {/if}
    <button
      type="button"
      class="nav-item settings-btn"
      onclick={onOpenSettings}
      aria-label={t('sidebar.settings')}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <circle cx="12" cy="12" r="3" />
        <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.01a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51h.01a1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.01a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z" />
      </svg>
      <span class="nav-label">{t('sidebar.settings')}</span>
    </button>
  </div>
</aside>

<style>
  .sidebar {
    position: relative;
    display: flex;
    flex-direction: column;
    inline-size: 100%;
    min-block-size: 0;
    padding: var(--stave-space-4) var(--stave-space-3);
    background-color: var(--stave-surface-low);
    border-inline-end: 0.5px solid var(--stave-hairline);
    gap: var(--stave-space-4);
    overflow-y: auto;
  }

  .sidebar-active-indicator {
    position: absolute;
    inset-block-start: 0;
    inset-inline: var(--stave-space-3);
    block-size: 36px;
    border-radius: var(--stave-radius-mini-thumb);
    background-color: var(--stave-surface-elevated);
    transform-origin: top center;
    pointer-events: none;
    opacity: 0;
    z-index: 0;
  }

  .sidebar-active-indicator::before {
    content: '';
    position: absolute;
    inset-inline-start: 0;
    inset-block: 6px;
    inline-size: 3px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
  }

  .sidebar-active-indicator.visible {
    opacity: 1;
  }

  .sidebar-active-indicator.animate {
    transition: transform var(--stave-dur-normal) var(--stave-ease-standard), opacity var(--stave-dur-fast) var(--stave-ease-out);
  }

  .sidebar-brand {
    padding-inline: var(--stave-space-2);
    padding-block: var(--stave-space-1) var(--stave-space-2);
  }

  .nav-group {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-1);
  }

  .library-shortcuts {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-1);
    padding-block-start: var(--stave-space-3);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .section-label {
    margin: 0 0 var(--stave-space-1);
    padding-inline: var(--stave-space-2);
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.04em;
    text-transform: uppercase;
    color: var(--stave-text-tertiary);
  }

  .nav-item,
  .sub-item {
    position: relative;
    z-index: 1;
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    inline-size: 100%;
    padding: var(--stave-space-2) var(--stave-space-3);
    border: 0;
    border-radius: var(--stave-radius-mini-thumb);
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-md);
    font-weight: 600;
    text-align: start;
    cursor: pointer;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .sub-item {
    gap: var(--stave-space-2);
    padding: 7px var(--stave-space-2);
    font-size: var(--stave-text-base);
  }

  .nav-item:hover:not(.active),
  .sub-item:hover:not(.active) {
    background-color: var(--stave-surface);
    color: var(--stave-text-hero);
  }

  @media (prefers-reduced-motion: no-preference) {
    .nav-item:active,
    .sub-item:active {
      scale: 0.99;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .sidebar-active-indicator.animate,
    .nav-item,
    .sub-item {
      transition: none;
    }
  }

  .nav-item.active,
  .sub-item.active {
    background-color: transparent;
    color: var(--stave-text-hero);
  }

  @media (forced-colors: active) {
    .sidebar-active-indicator {
      display: none;
    }

    .nav-item.active,
    .sub-item.active {
      outline: 2px solid Highlight;
    }
  }

  .nav-label {
    flex: 1;
    min-inline-size: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .count-badge {
    font-size: var(--stave-text-sm);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
  }

  .sub-item.active .count-badge {
    color: var(--stave-text-secondary);
  }

  .sidebar-footer {
    margin-block-start: auto;
    padding-block-start: var(--stave-space-3);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .settings-btn {
    color: var(--stave-text-primary);
  }

  .shortcut-kbd {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    padding: 1px 5px;
    border-radius: 4px;
    border: 0.5px solid var(--stave-hairline-strong);
    color: var(--stave-text-tertiary);
  }

  .palette-trigger {
    display: flex;
    align-items: center;
    justify-content: space-between;
    inline-size: 100%;
    padding: 7px 10px;
    border-radius: var(--stave-radius-mini-thumb);
    border: 0.5px solid var(--stave-hairline-strong);
    background: var(--stave-surface);
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    cursor: pointer;
  }

  .palette-trigger:hover {
    color: var(--stave-text-hero);
    background: var(--stave-surface-elevated);
  }

  .palette-trigger kbd {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    color: var(--stave-text-tertiary);
  }

  .party-pill {
    padding: 1px 6px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-text-hero);
    color: var(--stave-bg);
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.04em;
  }
</style>
