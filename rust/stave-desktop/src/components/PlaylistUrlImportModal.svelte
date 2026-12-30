<script lang="ts">
  import { tick } from 'svelte';
  import { formatDuration } from '../lib/audioMath';
  import { t } from '../lib/i18n/index.svelte';
  import {
    animateDialogClose,
    animateDialogOpen,
    cancelDialogAnimation,
  } from '../lib/motion';
  import type {
    PlaylistImportSummary,
    PlaylistUrlPlatform,
    PlaylistUrlPreview,
  } from '../lib/types';

  interface Props {
    open: boolean;
    onClose: () => void;
    onInspectUrl: (url: string) => Promise<PlaylistUrlPreview>;
    onImportPreview: (
      preview: PlaylistUrlPreview,
      customTitle: string | null,
    ) => Promise<PlaylistImportSummary>;
    onOpenPlaylists: () => void;
  }

  let {
    open,
    onClose,
    onInspectUrl,
    onImportPreview,
    onOpenPlaylists,
  }: Props = $props();

  const PLATFORMS: readonly PlaylistUrlPlatform[] = [
    'spotify',
    'appleMusic',
    'deezer',
    'youtube',
  ];
  const PREVIEW_SAMPLE_LIMIT = 8;

  let dialogEl: HTMLDialogElement | undefined = $state();
  let urlInputEl: HTMLInputElement | undefined = $state();
  let customTitleInputEl: HTMLInputElement | undefined = $state();
  let openLibraryBtnEl: HTMLButtonElement | undefined = $state();
  let previouslyFocusedEl: HTMLElement | null = null;
  let pointerDownOutside = false;

  let step = $state<'input' | 'preview' | 'done'>('input');
  let urlInput = $state('');
  let customTitle = $state('');
  let preview = $state<PlaylistUrlPreview | null>(null);
  let summary = $state<PlaylistImportSummary | null>(null);
  let busy = $state(false);
  let errorMsg = $state<string | null>(null);
  let brokenCover = $state(false);

  const previewTotalTracks = $derived(preview ? preview.tracks.length : 0);
  const previewTracks = $derived.by(() =>
    preview ? preview.tracks.slice(0, PREVIEW_SAMPLE_LIMIT) : [],
  );
  const hiddenTrackCount = $derived(
    Math.max(0, previewTotalTracks - previewTracks.length),
  );
  const notImportedCount = $derived.by(() => {
    const s = summary;
    if (!s) return 0;
    return Math.max(0, s.totalParsed - (s.matchedCatalog + s.fallbackImported));
  });

  function platformLabel(platform: PlaylistUrlPlatform | null): string {
    if (!platform) return '';
    switch (platform) {
      case 'spotify':
        return t('urlImport.platform.spotify');
      case 'appleMusic':
        return t('urlImport.platform.appleMusic');
      case 'deezer':
        return t('urlImport.platform.deezer');
      case 'youtube':
        return t('urlImport.platform.youtube');
    }
  }

  function truncationMessage(p: PlaylistUrlPreview): string {
    const shown = p.tracks.length;
    if (p.truncationReason === 'spotify_embed_fallback') {
      return t('urlImport.truncatedSpotifyEmbed', { shown });
    }
    if (p.truncationReason === 'apple_ssr_limit') {
      return t('urlImport.truncatedAppleSsr', { shown });
    }
    if (p.totalAvailable && p.totalAvailable > shown) {
      return t('urlImport.truncatedCap', {
        shown,
        total: p.totalAvailable,
      });
    }
    return t('urlImport.truncatedCapUnknown', { shown });
  }

  function resetState(): void {
    step = 'input';
    urlInput = '';
    customTitle = '';
    preview = null;
    summary = null;
    busy = false;
    errorMsg = null;
    brokenCover = false;
  }

  function requestClose(): void {
    if (busy) return;
    const el = dialogEl;
    if (!el || !el.open) {
      if (open) onClose();
      return;
    }
    animateDialogClose(el, 'modal', () => {
      if (el.open) el.close();
      else if (open) onClose();
    });
  }

  $effect(() => {
    const el = dialogEl;
    if (!el) return;
    if (open) {
      if (!el.open) {
        previouslyFocusedEl = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        resetState();
        el.showModal();
        void tick().then(() => urlInputEl?.focus());
      }
      animateDialogOpen(el, 'modal');
    } else if (el.open) {
      cancelDialogAnimation(el);
      el.close();
    }
  });

  function isPointInsideRect(rect: DOMRect, x: number, y: number): boolean {
    return (
      rect.top <= y &&
      y <= rect.top + rect.height &&
      rect.left <= x &&
      x <= rect.left + rect.width
    );
  }

  function handlePointerDown(event: PointerEvent): void {
    if (busy) {
      pointerDownOutside = false;
      return;
    }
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
    if (busy) {
      pointerDownOutside = false;
      return;
    }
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

  function handleCancel(event: Event): void {
    event.preventDefault();
    if (!busy) requestClose();
  }

  function handleDialogClose(): void {
    if (dialogEl) cancelDialogAnimation(dialogEl);
    if (!busy && open) onClose();
    if (
      (document.activeElement === document.body || !document.activeElement) &&
      previouslyFocusedEl?.isConnected
    ) {
      previouslyFocusedEl.focus();
    }
    previouslyFocusedEl = null;
  }

  async function handlePaste(): Promise<void> {
    errorMsg = null;
    try {
      const text = await navigator.clipboard.readText();
      if (text && text.trim().length > 0) {
        urlInput = text.trim();
      } else {
        errorMsg = t('urlImport.errorClipboardEmpty');
      }
      urlInputEl?.focus();
    } catch {
      errorMsg = t('urlImport.errorClipboard');
    }
  }

  async function handleAnalyze(event: Event): Promise<void> {
    event.preventDefault();
    const trimmed = urlInput.trim();
    if (!trimmed || busy) return;
    busy = true;
    errorMsg = null;
    brokenCover = false;
    try {
      const res = await onInspectUrl(trimmed);
      preview = res;
      customTitle = res.title;
      step = 'preview';
      void tick().then(() => customTitleInputEl?.focus());
    } catch (err) {
      errorMsg = err instanceof Error ? err.message : t('urlImport.errorAnalyze');
    } finally {
      busy = false;
    }
  }

  async function handleConfirmImport(): Promise<void> {
    if (!preview || preview.tracks.length === 0 || busy) return;
    busy = true;
    errorMsg = null;
    try {
      const finalTitle = customTitle.trim() || preview.title;
      const res = await onImportPreview(preview, finalTitle);
      summary = res;
      step = 'done';
      void tick().then(() => openLibraryBtnEl?.focus());
    } catch (err) {
      errorMsg = err instanceof Error ? err.message : t('urlImport.errorImport');
    } finally {
      busy = false;
    }
  }

  function handleChangeLink(): void {
    if (busy) return;
    errorMsg = null;
    step = 'input';
    void tick().then(() => urlInputEl?.focus());
  }

  function handleOpenLibrary(): void {
    onOpenPlaylists();
    requestClose();
  }
</script>

<dialog
  bind:this={dialogEl}
  class="stave-dialog"
  aria-labelledby="url-import-title"
  oncancel={handleCancel}
  onclose={handleDialogClose}
  onpointerdown={handlePointerDown}
  onpointerup={handlePointerUp}
>
  <div class="dialog-inner">
    <header class="dialog-header">
      <div class="header-copy">
        <h2 id="url-import-title" class="dialog-title">{t('urlImport.title')}</h2>
        <p class="dialog-sub">{t('urlImport.subtitle')}</p>
      </div>
      <button
        type="button"
        class="icon-btn"
        onclick={requestClose}
        disabled={busy}
        aria-label={t('urlImport.closeAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>

    <div class="dialog-body">
    {#if errorMsg}
      <p class="error-note" role="alert">{errorMsg}</p>
    {/if}

    {#if step === 'input'}
      <div class="platform-row" aria-label={t('urlImport.title')}>
        {#each PLATFORMS as p (p)}
          <span class="platform-pill">{platformLabel(p)}</span>
        {/each}
      </div>

      <form id="url-import-analyze-form" class="import-form" onsubmit={(e) => void handleAnalyze(e)}>
        <label class="field-label" for="url-import-input">{t('urlImport.urlLabel')}</label>
        <div class="url-row">
          <input
            bind:this={urlInputEl}
            id="url-import-input"
            type="text"
            inputmode="url"
            aria-describedby="url-import-hint"
            class="text-input"
            placeholder={t('urlImport.urlPlaceholder')}
            bind:value={urlInput}
            disabled={busy}
            autocomplete="off"
            spellcheck="false"
          />
          <button
            type="button"
            class="secondary-btn"
            onclick={() => void handlePaste()}
            disabled={busy}
          >
            {t('urlImport.paste')}
          </button>
        </div>
        <p id="url-import-hint" class="hint-note">{t('urlImport.publicOnlyNote')}</p>
      </form>
    {:else if step === 'preview' && preview}
      <div class="preview-header">
        <span class="preview-cover">
          {#if preview.coverUrl && !brokenCover}
            <img
              src={preview.coverUrl}
              alt=""
              loading="lazy"
              decoding="async"
              onerror={() => (brokenCover = true)}
            />
          {:else}
            <span class="cover-fallback" aria-hidden="true">
              <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
                <path d="M9 18V5l12-2v13" />
                <circle cx="6" cy="18" r="3" />
                <circle cx="18" cy="16" r="3" />
              </svg>
            </span>
          {/if}
        </span>
        <div class="preview-meta">
          <div class="preview-badges">
            {#if preview.platform}
              <span class="platform-pill">{platformLabel(preview.platform)}</span>
            {/if}
            <span class="count-badge num">{t('common.tracks', { count: previewTotalTracks })}</span>
          </div>
          <label class="field-label" for="url-import-custom-title">{t('urlImport.customTitleLabel')}</label>
          <input
            bind:this={customTitleInputEl}
            id="url-import-custom-title"
            type="text"
            class="text-input"
            placeholder={t('urlImport.customTitlePlaceholder')}
            bind:value={customTitle}
            disabled={busy}
          />
        </div>
      </div>

      {#if preview.truncated}
        <p class="trunc-banner" role="status" aria-live="polite">
          {truncationMessage(preview)}
        </p>
      {/if}

      <div class="preview-list-wrap">
        <p class="section-label">{t('urlImport.previewHeading')}</p>
        {#if previewTotalTracks === 0}
          <p class="empty-preview-note" role="status">{t('urlImport.emptyPreview')}</p>
        {:else}
          <ul class="preview-list" aria-label={t('urlImport.previewHeading')}>
            {#each previewTracks as track, index (track.sourceId || index)}
              <li class="preview-row">
                <span class="row-idx num">{index + 1}</span>
                <span class="row-copy">
                  <span class="row-title" title={track.title}>{track.title}</span>
                  <span class="row-artist" title={track.artist}>{track.artist}</span>
                </span>
                <span class="row-dur num">{formatDuration(track.durationSeconds)}</span>
              </li>
            {/each}
          </ul>
          {#if hiddenTrackCount > 0}
            <p class="more-note num">{t('urlImport.previewMoreTracks', { count: hiddenTrackCount })}</p>
          {/if}
        {/if}
      </div>
    {:else if step === 'done' && summary}
      <div class="done-box" role="status" aria-live="polite">
        <p class="done-title">{t('urlImport.successTitle', { title: summary.title })}</p>
        <p class="done-sub num">
          {#if notImportedCount > 0}
            {t('urlImport.successSummaryWithSkipped', {
              total: summary.totalParsed,
              matched: summary.matchedCatalog,
              fallback: summary.fallbackImported,
              skipped: notImportedCount,
            })}
          {:else}
            {t('urlImport.successSummary', {
              total: summary.totalParsed,
              matched: summary.matchedCatalog,
              fallback: summary.fallbackImported,
            })}
          {/if}
        </p>
      </div>
    {/if}
    </div>

    <footer class="dialog-footer">
      {#if step === 'input'}
        <div class="dialog-actions">
          <button type="button" class="secondary-btn" onclick={requestClose} disabled={busy}>
            {t('common.cancel')}
          </button>
          <button
            type="submit"
            form="url-import-analyze-form"
            class="primary-btn"
            disabled={busy || urlInput.trim().length === 0}
          >
            {busy ? t('urlImport.analyzing') : t('urlImport.analyze')}
          </button>
        </div>
      {:else if step === 'preview' && preview}
        <div class="dialog-actions">
          <button type="button" class="secondary-btn" onclick={handleChangeLink} disabled={busy}>
            {t('urlImport.changeLink')}
          </button>
          <button
            type="button"
            class="primary-btn"
            onclick={() => void handleConfirmImport()}
            disabled={busy ||
              previewTotalTracks === 0 ||
              (customTitle.trim().length === 0 && preview.title.trim().length === 0)}
          >
            {busy ? t('urlImport.importing') : t('urlImport.importBtn')}
          </button>
        </div>
      {:else if step === 'done' && summary}
        <div class="dialog-actions">
          <button type="button" class="secondary-btn" onclick={requestClose}>
            {t('common.close')}
          </button>
          <button bind:this={openLibraryBtnEl} type="button" class="primary-btn" onclick={handleOpenLibrary}>
            {t('urlImport.openPlaylist')}
          </button>
        </div>
      {/if}
    </footer>
  </div>
</dialog>

<style>
  .stave-dialog {
    inline-size: min(560px, calc(100vw - 32px));
    max-block-size: calc(100dvh - 48px);
    padding: 0;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-dialog);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    box-shadow: var(--stave-shadow-modal);
    overflow: hidden;
  }

  .stave-dialog::backdrop {
    background-color: var(--stave-scrim-strong);
  }

  .dialog-inner {
    display: flex;
    flex-direction: column;
    max-block-size: calc(100dvh - 48px);
    overflow: hidden;
  }

  .dialog-header {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: var(--stave-space-5) var(--stave-space-5) var(--stave-space-3);
    border-block-end: 0.5px solid var(--stave-hairline);
    flex-shrink: 0;
  }

  .dialog-body {
    flex: 1 1 auto;
    min-block-size: 0;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
    padding: var(--stave-space-4) var(--stave-space-5);
  }

  .dialog-footer {
    flex-shrink: 0;
    padding: var(--stave-space-3) var(--stave-space-5) var(--stave-space-4);
    border-block-start: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
  }

  .header-copy {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-inline-size: 0;
  }

  .dialog-title {
    margin: 0;
    font-size: 19px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: var(--stave-text-hero);
  }

  .dialog-sub {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .icon-btn {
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
    flex-shrink: 0;
  }

  .icon-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .platform-row {
    display: flex;
    flex-wrap: wrap;
    gap: var(--stave-space-1-5);
  }

  .platform-pill {
    display: inline-flex;
    align-items: center;
    padding: 3px 9px;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
    font-size: var(--stave-text-xs);
    font-weight: 600;
  }

  .count-badge {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-secondary);
  }

  .import-form {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .field-label {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-secondary);
  }

  .url-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
  }

  .url-row .text-input {
    flex: 1;
    inline-size: auto;
  }

  .text-input {
    inline-size: 100%;
    box-sizing: border-box;
    min-inline-size: 0;
    block-size: 38px;
    padding: 0 var(--stave-space-3);
    border: 0.5px solid var(--stave-control-border);
    border-radius: var(--stave-radius-hero);
    background-color: var(--stave-surface-low);
    color: var(--stave-text-hero);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-base);
    font-weight: 500;
  }

  .text-input:focus-visible {
    outline: 2px solid var(--stave-focus-ring);
    outline-offset: 2px;
  }

  .text-input::placeholder {
    color: var(--stave-text-tertiary);
  }

  .hint-note,
  .more-note {
    margin: 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .error-note {
    margin: 0;
    padding: var(--stave-space-2) var(--stave-space-3);
    border-radius: var(--stave-radius-card);
    border: 0.5px solid var(--stave-destructive);
    color: var(--stave-destructive);
    font-size: var(--stave-text-base);
    font-weight: 500;
    overflow-wrap: anywhere;
  }

  .empty-preview-note {
    margin: 0;
    padding: var(--stave-space-4);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-hero);
    background-color: var(--stave-surface-low);
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-base);
  }

  .trunc-banner {
    margin: 0;
    padding: var(--stave-space-2) var(--stave-space-3);
    border-radius: var(--stave-radius-card);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
    font-size: var(--stave-text-sm);
    font-weight: 500;
  }

  .preview-header {
    display: flex;
    align-items: center;
    gap: var(--stave-space-4);
  }

  .preview-cover {
    inline-size: 80px;
    block-size: 80px;
    border-radius: var(--stave-radius-card);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline-strong);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }

  .preview-cover img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
  }

  .cover-fallback {
    display: inline-flex;
    color: var(--stave-text-tertiary);
  }

  .preview-meta {
    flex: 1;
    min-inline-size: 0;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-1-5);
  }

  .preview-badges {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    flex-wrap: wrap;
  }

  .preview-list-wrap {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .section-label {
    margin: 0;
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.06em;
    text-transform: uppercase;
    color: var(--stave-text-tertiary);
  }

  .preview-list {
    list-style: none;
    margin: 0;
    padding: 0;
    border: 0.5px solid var(--stave-hairline);
    border-radius: var(--stave-radius-hero);
    background-color: var(--stave-surface-low);
  }

  .preview-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    padding: 8px var(--stave-space-3);
    border-block-end: 0.5px solid var(--stave-hairline);
  }

  .preview-row:last-child {
    border-block-end: 0;
  }

  .row-idx {
    inline-size: 20px;
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-tertiary);
    text-align: end;
    flex-shrink: 0;
  }

  .row-copy {
    flex: 1;
    min-inline-size: 0;
    display: flex;
    flex-direction: column;
    gap: 1px;
  }

  .row-title {
    font-size: var(--stave-text-md);
    font-weight: 600;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .row-artist {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .row-dur {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
  }

  .done-box {
    display: flex;
    flex-direction: column;
    gap: 4px;
    padding: var(--stave-space-4);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-hero);
    background-color: var(--stave-surface-low);
  }

  .done-title {
    margin: 0;
    font-size: 15px;
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .done-sub {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
  }

  .dialog-actions {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: var(--stave-space-2);
    margin-block-start: var(--stave-space-1);
  }

  .primary-btn,
  .secondary-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    padding: 8px var(--stave-space-4);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-base);
    font-weight: 600;
    cursor: pointer;
    flex-shrink: 0;
  }

  .primary-btn {
    border: 0;
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .primary-btn:hover:not(:disabled) {
    opacity: 0.9;
  }

  .secondary-btn {
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
  }

  .secondary-btn:hover:not(:disabled) {
    border-color: var(--stave-control-border);
  }

  .primary-btn:disabled,
  .secondary-btn:disabled,
  .icon-btn:disabled {
    opacity: 0.5;
    cursor: not-allowed;
  }

  .num {
    font-variant-numeric: tabular-nums;
  }
</style>
