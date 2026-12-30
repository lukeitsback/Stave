<script lang="ts">
  import { tick } from 'svelte';
  import { t } from '../lib/i18n/index.svelte';
  import {
    animateDialogClose,
    animateDialogOpen,
    cancelDialogAnimation,
  } from '../lib/motion';
  import type { Playlist, Track } from '../lib/types';

  interface Props {
    open: boolean;
    track: Track | null;
    playlists: Playlist[];
    onClose: () => void;
    onAddTrack: (playlistId: string, track: Track) => Promise<void>;
    onCreateAndAdd: (title: string, description: string, track: Track) => Promise<void>;
  }

  let {
    open,
    track,
    playlists,
    onClose,
    onAddTrack,
    onCreateAndAdd,
  }: Props = $props();

  let dialogEl: HTMLDialogElement | undefined = $state();
  let newTitleInputEl: HTMLInputElement | undefined = $state();
  let previouslyFocusedEl: HTMLElement | null = null;
  let pointerDownOutside = false;
  let newTitle = $state('');
  let newDescription = $state('');
  let busy = $state(false);
  let feedback: string | null = $state(null);
  let errorMsg: string | null = $state(null);

  function requestClose(): void {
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
    if (open && track) {
      if (!el.open) {
        previouslyFocusedEl = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        feedback = null;
        errorMsg = null;
        newTitle = '';
        newDescription = '';
        el.showModal();
        void tick().then(() => {
          const firstEnabled = el.querySelector<HTMLButtonElement>('.playlist-item:not(:disabled)');
          if (firstEnabled) firstEnabled.focus();
          else newTitleInputEl?.focus();
        });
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

  function handleCancel(event: Event): void {
    event.preventDefault();
    requestClose();
  }

  function handleDialogClose(): void {
    if (dialogEl) cancelDialogAnimation(dialogEl);
    if (open) {
      onClose();
    }
    if (
      (document.activeElement === document.body || !document.activeElement) &&
      previouslyFocusedEl?.isConnected
    ) {
      previouslyFocusedEl.focus();
    }
    previouslyFocusedEl = null;
  }

  function hasTrack(playlist: Playlist, trackId: string): boolean {
    return playlist.tracks.some((item) => item.id === trackId);
  }

  async function handleSelectPlaylist(playlist: Playlist): Promise<void> {
    if (!track || busy || hasTrack(playlist, track.id)) return;
    busy = true;
    errorMsg = null;
    feedback = null;
    try {
      await onAddTrack(playlist.id, track);
      feedback = t('playlistPicker.addedFeedback', { title: playlist.title });
    } catch (err) {
      errorMsg = err instanceof Error ? err.message : t('playlistPicker.addError');
    } finally {
      busy = false;
    }
  }

  async function handleCreateSubmit(event: Event): Promise<void> {
    event.preventDefault();
    const trimmedTitle = newTitle.trim();
    if (!track || !trimmedTitle || busy) return;
    busy = true;
    errorMsg = null;
    feedback = null;
    try {
      await onCreateAndAdd(trimmedTitle, newDescription.trim(), track);
      feedback = t('playlistPicker.createdFeedback', { title: trimmedTitle });
      newTitle = '';
      newDescription = '';
    } catch (err) {
      errorMsg = err instanceof Error ? err.message : t('playlistPicker.createError');
    } finally {
      busy = false;
    }
  }
</script>

<dialog
  bind:this={dialogEl}
  class="stave-dialog"
  aria-labelledby="playlist-picker-title"
  oncancel={handleCancel}
  onclose={handleDialogClose}
  onpointerdown={handlePointerDown}
  onpointerup={handlePointerUp}
>
  <div class="dialog-inner">
    <header class="dialog-header">
      <div>
        <h2 id="playlist-picker-title" class="dialog-title">{t('playlistPicker.title')}</h2>
        {#if track}
          <p class="dialog-sub">{track.title} · {track.artist}</p>
        {/if}
      </div>
      <button
        type="button"
        class="icon-btn"
        onclick={requestClose}
        aria-label={t('playlistPicker.closeAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>

    {#if feedback}
      <p class="status-note" role="status" aria-live="polite">{feedback}</p>
    {/if}
    {#if errorMsg}
      <p class="error-note" role="alert">{errorMsg}</p>
    {/if}

    <div class="playlist-list-wrap">
      {#if playlists.length === 0}
        <p class="empty-note">{t('playlistPicker.empty')}</p>
      {:else}
        <ul class="playlist-list" aria-label={t('playlistPicker.listAria')}>
          {#each playlists as playlist (playlist.id)}
            <li>
              <button
                type="button"
                class={['playlist-item', (track ? hasTrack(playlist, track.id) : false) && 'already-in']}
                disabled={busy || (track ? hasTrack(playlist, track.id) : false)}
                onclick={() => void handleSelectPlaylist(playlist)}
              >
                <span class="pl-meta">
                  <span class="pl-title">{playlist.title}</span>
                  <span class="pl-count">{t('common.tracks', { count: playlist.trackCount })}</span>
                </span>
                <span class="pl-action">
                  {#if track && hasTrack(playlist, track.id)}
                    {t('playlistPicker.alreadyAdded')}
                  {:else}
                    {t('playlistPicker.add')}
                  {/if}
                </span>
              </button>
            </li>
          {/each}
        </ul>
      {/if}
    </div>

    <form class="create-form" onsubmit={handleCreateSubmit}>
      <h3 class="form-title">{t('playlistPicker.newHeading')}</h3>
      <label class="field">
        <span class="field-label">{t('playlistPicker.fieldTitle')}</span>
        <input
          bind:this={newTitleInputEl}
          type="text"
          class="text-input"
          placeholder={t('playlistPicker.titlePlaceholder')}
          bind:value={newTitle}
          required
          maxlength="100"
        />
      </label>
      <label class="field">
        <span class="field-label">{t('playlistPicker.fieldDescription')}</span>
        <input
          type="text"
          class="text-input"
          placeholder={t('playlistPicker.descPlaceholder')}
          bind:value={newDescription}
          maxlength="240"
        />
      </label>
      <div class="form-actions">
        <button type="button" class="secondary-btn" onclick={requestClose}>
          {t('common.close')}
        </button>
        <button type="submit" class="primary-btn" disabled={busy || !newTitle.trim() || !track}>
          {t('playlistPicker.createAndAdd')}
        </button>
      </div>
    </form>
  </div>
</dialog>

<style>
  .stave-dialog {
    inline-size: min(460px, calc(100vw - 32px));
    max-block-size: calc(100dvh - 48px);
    padding: 0;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-dialog);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    overflow-y: auto;
  }

  .stave-dialog::backdrop {
    background-color: color-mix(in srgb, var(--stave-bg) 82%, transparent);
  }

  .dialog-inner {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
    padding: var(--stave-space-5);
  }

  .dialog-header {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: var(--stave-space-3);
  }

  .dialog-title {
    margin: 0;
    font-size: 18px;
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .dialog-sub {
    margin: 4px 0 0;
    font-size: var(--stave-text-sm);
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

  .icon-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .status-note {
    margin: 0;
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-primary);
  }

  .error-note {
    margin: 0;
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-destructive);
  }

  .playlist-list-wrap {
    max-block-size: 220px;
    overflow-y: auto;
    border: 0.5px solid var(--stave-hairline);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface-low);
  }

  .empty-note {
    margin: 0;
    padding: var(--stave-space-4);
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
    text-align: center;
  }

  .playlist-list {
    list-style: none;
    margin: 0;
    padding: var(--stave-space-1);
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
  }

  .playlist-list > li {
    content-visibility: auto;
    contain-intrinsic-size: auto 52px;
  }

  .playlist-item {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    inline-size: 100%;
    padding: var(--stave-space-2) var(--stave-space-3);
    border: 1px solid transparent;
    border-radius: var(--stave-radius-thumb);
    background: transparent;
    color: var(--stave-text-primary);
    text-align: start;
    cursor: pointer;
  }

  .playlist-item:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
    border-color: var(--stave-hairline);
  }

  .playlist-item:disabled {
    cursor: default;
  }

  .playlist-item.already-in {
    color: var(--stave-disabled-fg);
  }

  .pl-meta {
    display: flex;
    flex-direction: column;
    min-inline-size: 0;
    gap: var(--stave-space-0-5);
  }

  .pl-title {
    font-size: var(--stave-text-base);
    font-weight: 700;
    color: inherit;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .pl-count {
    font-size: var(--stave-text-xs);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
  }

  .pl-action {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-secondary);
    flex-shrink: 0;
  }

  .create-form {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
    padding-block-start: var(--stave-space-3);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .form-title {
    margin: 0;
    font-size: var(--stave-text-md);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .field {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .field-label {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-secondary);
  }

  .text-input {
    inline-size: 100%;
    block-size: 38px;
    padding-inline: var(--stave-space-3);
    border: 1px solid var(--stave-control-border);
    border-radius: var(--stave-radius-thumb);
    background-color: var(--stave-surface-low);
    color: var(--stave-text-hero);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-base);
  }

  .text-input::placeholder {
    color: var(--stave-text-tertiary);
  }

  .form-actions {
    display: flex;
    justify-content: flex-end;
    gap: var(--stave-space-2);
    padding-block-start: var(--stave-space-1);
  }

  .secondary-btn,
  .primary-btn {
    padding: var(--stave-space-2) var(--stave-space-4);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-base);
    font-weight: 600;
    cursor: pointer;
  }

  .secondary-btn {
    border: 1px solid var(--stave-control-border);
    background: transparent;
    color: var(--stave-text-primary);
  }

  .secondary-btn:hover {
    background-color: var(--stave-surface-elevated);
  }

  .primary-btn {
    border: 1px solid var(--stave-accent);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .primary-btn:disabled {
    border-color: var(--stave-disabled-bg);
    background-color: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }
</style>
