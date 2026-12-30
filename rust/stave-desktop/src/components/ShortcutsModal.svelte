<script lang="ts">
  import { tick } from 'svelte';
  import { t } from '../lib/i18n/index.svelte';
  import {
    animateDialogClose,
    animateDialogOpen,
    cancelDialogAnimation,
  } from '../lib/motion';

  interface Props {
    open: boolean;
    onClose: () => void;
  }

  let { open, onClose }: Props = $props();
  let dialogEl: HTMLDialogElement | undefined = $state();
  let headingEl: HTMLHeadingElement | undefined = $state();
  let previouslyFocusedEl: HTMLElement | null = null;
  let pointerDownOutside = false;

  const GROUPS = $derived<ReadonlyArray<{ title: string; items: ReadonlyArray<{ keys: string; desc: string }> }>>([
    {
      title: t('shortcuts.group.playback'),
      items: [
        { keys: t('shortcuts.key.space'), desc: t('shortcuts.desc.playPause') },
        { keys: '← / →', desc: t('shortcuts.desc.seek') },
        { keys: 'Ctrl + ← / →', desc: t('shortcuts.desc.prevNext') },
        { keys: 'Ctrl + ↑ / ↓', desc: t('shortcuts.desc.volume') },
        { keys: 'M', desc: t('shortcuts.desc.mute') },
        { keys: 'S', desc: t('shortcuts.desc.shuffle') },
        { keys: 'R', desc: t('shortcuts.desc.repeat') },
      ],
    },
    {
      title: t('shortcuts.group.navigation'),
      items: [
        { keys: 'Ctrl + K', desc: t('shortcuts.desc.palette') },
        { keys: 'Ctrl + F', desc: t('shortcuts.desc.search') },
        { keys: 'F', desc: t('shortcuts.desc.nowPlaying') },
        { keys: 'L', desc: t('shortcuts.desc.lyrics') },
        { keys: 'Q', desc: t('shortcuts.desc.queue') },
        { keys: '?', desc: t('shortcuts.desc.help') },
        { keys: 'Esc', desc: t('shortcuts.desc.close') },
      ],
    },
  ]);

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
    if (open) {
      if (!el.open) {
        previouslyFocusedEl = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        el.showModal();
        void tick().then(() => headingEl?.focus());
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
    pointerDownOutside = !isPointInsideRect(el.getBoundingClientRect(), event.clientX, event.clientY);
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
</script>

<dialog
  bind:this={dialogEl}
  class="stave-dialog"
  aria-labelledby="shortcuts-dialog-title"
  oncancel={handleCancel}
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
  <div class="dialog-inner">
    <header class="dialog-header">
      <h2 bind:this={headingEl} id="shortcuts-dialog-title" class="dialog-title" tabindex="-1">{t('shortcuts.title')}</h2>
      <button
        type="button"
        class="icon-btn"
        onclick={requestClose}
        aria-label={t('shortcuts.closeAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>

    <div class="groups-wrap">
      {#each GROUPS as group (group.title)}
        <section class="shortcut-group" aria-label={group.title}>
          <h3 class="group-title">{group.title}</h3>
          <dl class="shortcut-list">
            {#each group.items as item (item.keys)}
              <div class="shortcut-row">
                <dt><kbd>{item.keys}</kbd></dt>
                <dd>{item.desc}</dd>
              </div>
            {/each}
          </dl>
        </section>
      {/each}
    </div>

    <footer class="dialog-footer">
      <button type="button" class="primary-btn" onclick={requestClose}>{t('common.close')}</button>
    </footer>
  </div>
</dialog>

<style>
  .stave-dialog {
    inline-size: min(520px, calc(100vw - 32px));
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
    align-items: center;
    justify-content: space-between;
  }

  .dialog-title {
    margin: 0;
    font-size: 18px;
    font-weight: 700;
    color: var(--stave-text-hero);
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
  }

  .icon-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .groups-wrap {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-4);
  }

  .shortcut-group {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .group-title {
    margin: 0;
    font-size: var(--stave-text-xs);
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: var(--stave-text-tertiary);
  }

  .shortcut-list {
    margin: 0;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-1-5);
  }

  .shortcut-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: 6px 10px;
    border-radius: var(--stave-radius-mini-thumb);
    background-color: var(--stave-surface-low);
    border: 0.5px solid var(--stave-hairline);
  }

  .shortcut-row dt {
    flex-shrink: 0;
  }

  .shortcut-row kbd {
    display: inline-block;
    padding: 2px 8px;
    border-radius: 6px;
    border: 0.5px solid var(--stave-control-border);
    background-color: var(--stave-surface);
    color: var(--stave-text-hero);
    font-family: ui-monospace, 'Cascadia Mono', 'SFMono-Regular', Menlo, monospace;
    font-size: var(--stave-text-xs);
    font-weight: 600;
  }

  .shortcut-row dd {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
    text-align: end;
  }

  .dialog-footer {
    display: flex;
    justify-content: flex-end;
    padding-block-start: var(--stave-space-2);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .primary-btn {
    padding: var(--stave-space-2) var(--stave-space-4);
    border: 0;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    font-size: var(--stave-text-base);
    font-weight: 600;
    cursor: pointer;
  }
</style>
