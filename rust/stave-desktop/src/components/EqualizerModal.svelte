<script lang="ts">
  import { tick } from 'svelte';
  import {
    EQ_LABELS,
    EQ_MAX_GAIN_DB,
    EQ_MIN_GAIN_DB,
    EQ_PRESETS,
    type EqPresetName,
  } from '../lib/audioMath';
  import { fmtDecimal, t } from '../lib/i18n/index.svelte';
  import {
    animateDialogClose,
    animateDialogOpen,
    cancelDialogAnimation,
  } from '../lib/motion';

  interface Props {
    open: boolean;
    eqEnabled: boolean;
    eqGains: [number, number, number, number, number];
    bassBoostDb: number;
    onClose: () => void;
    onToggleEnabled: (enabled: boolean) => void;
    onBandChange: (index: number, gainDb: number) => void;
    onApplyPreset: (gains: readonly number[]) => void;
    onBassBoostChange: (gainDb: number) => void;
    onReset: () => void;
  }

  let {
    open,
    eqEnabled,
    eqGains,
    bassBoostDb,
    onClose,
    onToggleEnabled,
    onBandChange,
    onApplyPreset,
    onBassBoostChange,
    onReset,
  }: Props = $props();

  const presetNames = Object.keys(EQ_PRESETS) as EqPresetName[];
  let dialogEl: HTMLDialogElement | undefined = $state();
  let headingEl: HTMLHeadingElement | undefined = $state();
  let firstPresetBtn: HTMLButtonElement | undefined = $state();
  let previouslyFocusedEl: HTMLElement | null = null;
  let pointerDownOutside = false;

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
        void tick().then(() => {
          if (eqEnabled && firstPresetBtn && !firstPresetBtn.disabled) {
            firstPresetBtn.focus();
          } else {
            headingEl?.focus();
          }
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

  function isPresetActive(name: EqPresetName): boolean {
    const target = EQ_PRESETS[name];
    return eqGains.every((gain, idx) => Math.abs(gain - target[idx]) < 0.05);
  }

  function formatDb(value: number): string {
    const sign = value > 0 ? '+' : '';
    return `${sign}${fmtDecimal(value, 1)} dB`;
  }

  function pctForRange(value: number, min: number, max: number): number {
    if (max <= min) return 0;
    return Math.min(100, Math.max(0, ((value - min) / (max - min)) * 100));
  }

  const bassBoostPct = $derived(Math.round((bassBoostDb / 9) * 100));
</script>

<dialog
  bind:this={dialogEl}
  class="stave-dialog"
  aria-labelledby="eq-dialog-title"
  oncancel={handleCancel}
  onclose={handleDialogClose}
  onpointerdown={handlePointerDown}
  onpointerup={handlePointerUp}
>
  <div class="dialog-inner">
    <header class="dialog-header">
      <div class="header-left">
        <h2 bind:this={headingEl} id="eq-dialog-title" class="dialog-title" tabindex="-1">{t('equalizer.title')}</h2>
        <label class="toggle-label">
          <input
            type="checkbox"
            checked={eqEnabled}
            aria-label={t('equalizer.enableAria')}
            onchange={(e) =>
              onToggleEnabled((e.currentTarget as HTMLInputElement).checked)}
          />
          <span aria-hidden="true">{eqEnabled ? t('equalizer.on') : t('equalizer.bypass')}</span>
        </label>
      </div>
      <button
        type="button"
        class="icon-btn"
        onclick={requestClose}
        aria-label={t('equalizer.closeAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>

    <div class="presets-row" role="group" aria-label={t('equalizer.presetsAria')}>
      {#each presetNames as name, pIdx (name)}
        {#if pIdx === 0}
          <button
            bind:this={firstPresetBtn}
            type="button"
            class={['preset-chip', isPresetActive(name) && 'active']}
            disabled={!eqEnabled}
            aria-pressed={isPresetActive(name)}
            onclick={() => onApplyPreset(EQ_PRESETS[name])}
          >
            {name}
          </button>
        {:else}
          <button
            type="button"
            class={['preset-chip', isPresetActive(name) && 'active']}
            disabled={!eqEnabled}
            aria-pressed={isPresetActive(name)}
            onclick={() => onApplyPreset(EQ_PRESETS[name])}
          >
            {name}
          </button>
        {/if}
      {/each}
    </div>

    <div class="bands-section">
      {#each EQ_LABELS as label, index (label)}
        <div class="band-row">
          <label class="band-label" for="eq-band-{index}">{label}</label>
          <input
            id="eq-band-{index}"
            type="range"
            min={EQ_MIN_GAIN_DB}
            max={EQ_MAX_GAIN_DB}
            step="0.5"
            value={eqGains[index]}
            disabled={!eqEnabled}
            oninput={(e) =>
              onBandChange(index, Number((e.currentTarget as HTMLInputElement).value))}
            aria-valuetext={formatDb(eqGains[index])}
            style:--attr-min={EQ_MIN_GAIN_DB}
            style:--attr-max={EQ_MAX_GAIN_DB}
            style:--control-value={eqGains[index]}
            style:--slider-progress="{pctForRange(eqGains[index], EQ_MIN_GAIN_DB, EQ_MAX_GAIN_DB)}%"
          />
          <span class="band-value">{formatDb(eqGains[index])}</span>
        </div>
      {/each}
    </div>

    <div class="bass-section">
      <div class="band-row">
        <label class="band-label" for="eq-bass-boost">{t('equalizer.bassBoost')}</label>
        <input
          id="eq-bass-boost"
          type="range"
          min="0"
          max="9"
          step="0.5"
          value={bassBoostDb}
          disabled={!eqEnabled}
          oninput={(e) =>
            onBassBoostChange(Number((e.currentTarget as HTMLInputElement).value))}
          aria-valuetext="{formatDb(bassBoostDb)} ({bassBoostPct}%)"
          style:--attr-min="0"
          style:--attr-max="9"
          style:--control-value={bassBoostDb}
          style:--slider-progress="{pctForRange(bassBoostDb, 0, 9)}%"
        />
        <span class="band-value bass-value">{formatDb(bassBoostDb)} · {bassBoostPct}%</span>
      </div>
    </div>

    <footer class="dialog-footer">
      <button type="button" class="secondary-btn" onclick={onReset}>{t('equalizer.reset')}</button>
      <button type="button" class="primary-btn" onclick={requestClose}>{t('common.close')}</button>
    </footer>
  </div>
</dialog>

<style>
  .stave-dialog {
    inline-size: min(520px, calc(100vw - 32px));
    padding: 0;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-dialog);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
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
    gap: var(--stave-space-3);
  }

  .header-left {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
  }

  .dialog-title {
    margin: 0;
    font-size: 18px;
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .toggle-label {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    padding: 4px var(--stave-space-2);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-primary);
    cursor: pointer;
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

  .presets-row {
    display: flex;
    flex-wrap: wrap;
    gap: var(--stave-space-2);
  }

  .preset-chip {
    padding: 5px var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
  }

  .preset-chip:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .preset-chip.active {
    background-color: var(--stave-accent);
    border-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .preset-chip:disabled {
    opacity: 0.45;
    cursor: not-allowed;
  }

  .bands-section {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .bass-section {
    padding-block-start: var(--stave-space-3);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .band-row {
    display: grid;
    grid-template-columns: 76px minmax(0, 1fr) 96px;
    align-items: center;
    gap: var(--stave-space-3);
  }

  .band-label {
    font-size: var(--stave-text-base);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-primary);
  }

  .band-value {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
    text-align: end;
  }

  .bass-value {
    white-space: nowrap;
  }

  .dialog-footer {
    display: flex;
    justify-content: flex-end;
    gap: var(--stave-space-2);
    padding-block-start: var(--stave-space-2);
    border-block-start: 0.5px solid var(--stave-hairline);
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
</style>
