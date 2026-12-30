<script lang="ts">
  import { onDestroy, onMount, tick } from 'svelte';
  import { formatDuration } from '../lib/audioMath';
  import { t } from '../lib/i18n/index.svelte';
  import { prefersReducedMotion } from '../lib/motion';
  import type { LyricsResult, Track } from '../lib/types';

  interface Props {
    track: Track | null;
    lyrics: LyricsResult | null;
    loading: boolean;
    error: string | null;
    activeLyricIndex: number;
    onSeek: (seconds: number) => void;
    onClose: () => void;
  }

  let {
    track,
    lyrics,
    loading,
    error,
    activeLyricIndex,
    onSeek,
    onClose,
  }: Props = $props();

  let headingEl: HTMLHeadingElement | undefined = $state();
  let scrollContainer: HTMLDivElement | undefined = $state();
  let lineButtons: Array<HTMLButtonElement | undefined> = $state([]);
  let userScrollPaused = $state(false);
  let keyboardFocusInside = $state(false);
  let focusedLineIdx = $state(0);
  let resumeTimer: ReturnType<typeof setTimeout> | undefined;
  let lastTrackId: string | null = null;

  const rovingLineIdx = $derived.by(() => {
    const len = lyrics?.lines.length ?? 0;
    if (len === 0) return -1;
    if (keyboardFocusInside) {
      return Math.min(len - 1, Math.max(0, focusedLineIdx));
    }
    if (activeLyricIndex >= 0 && activeLyricIndex < len) {
      return activeLyricIndex;
    }
    return 0;
  });

  onMount(() => {
    void tick().then(() => headingEl?.focus());
  });

  function clearResumeTimer(): void {
    if (resumeTimer) {
      clearTimeout(resumeTimer);
      resumeTimer = undefined;
    }
  }

  function pauseAutoScroll(): void {
    if (!lyrics?.synced) return;
    userScrollPaused = true;
    clearResumeTimer();
    resumeTimer = setTimeout(() => {
      userScrollPaused = false;
      resumeTimer = undefined;
    }, 4000);
  }

  function resumeAutoScroll(): void {
    clearResumeTimer();
    userScrollPaused = false;
    keyboardFocusInside = false;
    const idx = activeLyricIndex;
    const el = idx >= 0 ? lineButtons[idx] : undefined;
    if (el) {
      focusedLineIdx = idx;
      el.focus({ preventScroll: true });
      el.scrollIntoView({ behavior: prefersReducedMotion() ? 'auto' : 'smooth', block: 'center' });
    } else {
      headingEl?.focus();
    }
  }

  function handleLineKeyDown(event: KeyboardEvent, idx: number): void {
    const len = lyrics?.lines.length ?? 0;
    if (len === 0) return;
    let next = -1;
    if (event.key === 'ArrowDown') {
      next = Math.min(len - 1, idx + 1);
    } else if (event.key === 'ArrowUp') {
      next = Math.max(0, idx - 1);
    } else if (event.key === 'Home') {
      next = 0;
    } else if (event.key === 'End') {
      next = len - 1;
    }
    if (next < 0) return;
    event.preventDefault();
    focusedLineIdx = next;
    lineButtons[next]?.focus();
  }

  $effect(() => {
    const id = track?.id ?? null;
    if (id !== lastTrackId) {
      lastTrackId = id;
      clearResumeTimer();
      userScrollPaused = false;
    }
  });

  onDestroy(() => clearResumeTimer());

  $effect(() => {
    const idx = activeLyricIndex;
    if (idx < 0 || !lyrics?.synced || userScrollPaused) return;
    const el = lineButtons[idx];
    if (el && scrollContainer) {
      el.scrollIntoView({ behavior: prefersReducedMotion() ? 'auto' : 'smooth', block: 'center' });
    }
  });
</script>

<aside class="lyrics-panel" aria-label={t('lyrics.panelAria')}>
  <header class="lyrics-header">
    <div class="lyrics-title-group">
      <h2 bind:this={headingEl} class="lyrics-heading" tabindex="-1">{t('lyrics.title')}</h2>
      {#if lyrics && !lyrics.instrumental && lyrics.lines.length > 0}
        <span class="lyrics-badge">
          {lyrics.synced ? t('lyrics.syncedBadge') : t('lyrics.plainBadge')}
        </span>
      {/if}
    </div>
    <button
      type="button"
      class="icon-btn"
      onclick={onClose}
      aria-label={t('lyrics.closeAria')}
    >
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
        <path d="M18 6 6 18M6 6l12 12" />
      </svg>
    </button>
  </header>

  <!-- svelte-ignore a11y_no_noninteractive_tabindex -->
  <div
    class="lyrics-body"
    role="region"
    aria-label={t('lyrics.scrollableAria')}
    tabindex={!lyrics?.synced ? 0 : undefined}
    bind:this={scrollContainer}
    onwheel={pauseAutoScroll}
    onpointerdown={pauseAutoScroll}
    ontouchstart={pauseAutoScroll}
    onfocusin={() => {
      if (lyrics?.synced) {
        keyboardFocusInside = true;
        userScrollPaused = true;
        clearResumeTimer();
      }
    }}
    onfocusout={(e) => {
      const next = e.relatedTarget as Node | null;
      if (!next || !scrollContainer?.contains(next)) {
        keyboardFocusInside = false;
        pauseAutoScroll();
      }
    }}
  >
    {#if userScrollPaused && lyrics?.synced && activeLyricIndex >= 0}
      <div class="resume-wrap">
        <button type="button" class="resume-btn" onclick={resumeAutoScroll}>
          {t('lyrics.resumeSync')}
        </button>
      </div>
    {/if}
    {#if !track}
      <div class="lyrics-state">
        <p class="state-title">{t('lyrics.noTrackTitle')}</p>
        <p class="state-sub">{t('lyrics.noTrackSub')}</p>
      </div>
    {:else if loading}
      <div class="lyrics-state" role="status" aria-live="polite">
        <p class="state-title">{t('lyrics.searchingTitle')}</p>
        <p class="state-sub">{track.title} — {track.artist}</p>
      </div>
    {:else if error}
      <div class="lyrics-state" role="alert">
        <p class="state-title">{t('lyrics.errorTitle')}</p>
        <p class="state-sub">{error}</p>
      </div>
    {:else if !lyrics || lyrics.lines.length === 0}
      {#if lyrics?.instrumental}
        <div class="lyrics-state">
          <span class="lyrics-badge lyrics-badge-lg">{t('lyrics.instrumental')}</span>
          <p class="state-sub">{t('lyrics.instrumentalSub')}</p>
        </div>
      {:else}
        <div class="lyrics-state">
          <p class="state-title">{t('lyrics.unavailableTitle')}</p>
          <p class="state-sub">{t('lyrics.unavailableSub')}</p>
        </div>
      {/if}
    {:else if lyrics.instrumental}
      <div class="lyrics-state">
        <span class="lyrics-badge lyrics-badge-lg">{t('lyrics.instrumental')}</span>
        <p class="state-sub">{t('lyrics.instrumentalSub')}</p>
      </div>
    {:else}
      <ul class="lyrics-list">
        {#each lyrics.lines as line, index (`${index}-${line.timestampMs}`)}
          <li>
            {#if lyrics.synced}
              <button
                type="button"
                bind:this={lineButtons[index]}
                tabindex={index === rovingLineIdx ? 0 : -1}
                class={[
                  'lyric-line',
                  index === activeLyricIndex && 'active',
                  activeLyricIndex >= 0 && index < activeLyricIndex && 'passed',
                ]}
                aria-current={index === activeLyricIndex ? 'true' : undefined}
                onfocus={() => {
                  focusedLineIdx = index;
                }}
                onkeydown={(e) => handleLineKeyDown(e, index)}
                onclick={() => onSeek(line.timestampSeconds)}
              >
                <span class="lyric-text">{line.text || '...'}</span>
                <span class="lyric-ts">{formatDuration(line.timestampSeconds)}</span>
              </button>
            {:else}
              <p class="lyric-plain">{line.text || ' '}</p>
            {/if}
          </li>
        {/each}
      </ul>
    {/if}
  </div>
</aside>

<style>
  .lyrics-panel {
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

  .lyrics-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-2);
    padding: var(--stave-space-3) var(--stave-space-4);
    border-block-end: 0.5px solid var(--stave-hairline);
    flex-shrink: 0;
  }

  .lyrics-title-group {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    min-inline-size: 0;
  }

  .lyrics-heading {
    margin: 0;
    font-size: 15px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: var(--stave-text-hero);
  }

  .lyrics-badge {
    display: inline-flex;
    align-items: center;
    padding: 2px var(--stave-space-2);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-xs);
    font-weight: 500;
    color: var(--stave-text-secondary);
    white-space: nowrap;
  }

  .lyrics-badge-lg {
    padding: var(--stave-space-1) var(--stave-space-3);
    font-size: var(--stave-text-sm);
    color: var(--stave-text-primary);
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

  .lyrics-body {
    flex: 1;
    min-block-size: 0;
    overflow-y: auto;
    padding: var(--stave-space-5) var(--stave-space-4);
  }

  .lyrics-state {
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

  .lyrics-list {
    list-style: none;
    margin: 0;
    padding: 0 0 var(--stave-space-6) 0;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-1);
  }

  .resume-wrap {
    position: sticky;
    inset-block-start: 0;
    z-index: 2;
    display: flex;
    justify-content: center;
    padding-block-end: var(--stave-space-2);
    pointer-events: none;
  }

  .resume-btn {
    pointer-events: auto;
    padding: 5px var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    font-size: var(--stave-text-xs);
    font-weight: 600;
    cursor: pointer;
  }

  .resume-btn:hover {
    border-color: var(--stave-accent);
  }

  .lyric-line {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
    gap: var(--stave-space-3);
    inline-size: 100%;
    padding: 9px var(--stave-space-3);
    border: 0;
    border-radius: 10px;
    background: transparent;
    color: var(--stave-text-secondary);
    opacity: 0.72;
    font-family: var(--stave-font-sans);
    font-size: 17px;
    font-weight: 600;
    line-height: 1.4;
    letter-spacing: -0.01em;
    text-align: start;
    cursor: pointer;
    content-visibility: auto;
    contain-intrinsic-size: auto 38px;
    transition: opacity var(--stave-dur-fast) var(--stave-ease-out), color var(--stave-dur-fast) var(--stave-ease-out), background-color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .lyric-line:hover {
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    opacity: 0.95;
  }

  .lyric-line.passed {
    color: var(--stave-text-tertiary);
    opacity: 0.65;
  }

  .lyric-line.passed:hover {
    color: var(--stave-text-primary);
    opacity: 0.95;
  }

  .lyric-line.active {
    background-color: var(--stave-surface);
    color: var(--stave-text-hero);
    opacity: 1;
  }

  .lyric-text {
    display: inline-block;
    min-inline-size: 0;
    overflow-wrap: anywhere;
    transform: scale(1);
    transform-origin: left center;
    transition: transform var(--stave-dur-fast) var(--stave-ease-out);
  }

  @media (prefers-reduced-motion: no-preference) {
    .lyric-line.active .lyric-text {
      transform: scale(1.04);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .lyrics-panel,
    .lyric-line,
    .lyric-text,
    .lyric-ts {
      animation: none;
      transition: none;
    }

    .lyric-line.active .lyric-text {
      transform: none;
    }
  }

  .lyric-ts {
    flex-shrink: 0;
    font-size: var(--stave-text-xs);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
    opacity: 0;
    transition: opacity var(--stave-dur-micro) ease-out;
  }

  .lyric-line:hover .lyric-ts,
  .lyric-line:focus-visible .lyric-ts,
  .lyric-line.active .lyric-ts {
    opacity: 1;
  }

  @media (hover: none) {
    .lyric-ts {
      opacity: 1;
    }
  }

  .lyric-line.active .lyric-ts {
    color: var(--stave-text-secondary);
  }

  .lyric-plain {
    margin: 0;
    padding: 3px var(--stave-space-3);
    font-size: var(--stave-text-md);
    line-height: 1.55;
    color: var(--stave-text-primary);
    white-space: pre-wrap;
    content-visibility: auto;
    contain-intrinsic-size: auto 24px;
  }
</style>
