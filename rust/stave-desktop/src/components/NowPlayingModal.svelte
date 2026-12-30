<script lang="ts">
  import { onDestroy, tick } from 'svelte';
  import {
    animateDialogClose,
    animateDialogOpen,
    cancelDialogAnimation,
    prefersReducedMotion,
  } from '../lib/motion';
  import { formatDuration } from '../lib/audioMath';
  import { t } from '../lib/i18n/index.svelte';
  import {
    SLEEP_TIMER_PRESETS_MINUTES,
    formatSleepTimerRemaining,
    type SleepTimerState,
  } from '../lib/sleepTimer';
  import type { LyricsResult, RepeatMode, Track } from '../lib/types';
  import VisualizerCanvas from './VisualizerCanvas.svelte';

  const SPEED_PRESETS = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0] as const;

  interface Props {
    open: boolean;
    currentTrack: Track | null;
    isCurrentLiked: boolean;
    isCurrentDownloaded?: boolean;
    isCurrentDownloading?: boolean;
    isPlaying: boolean;
    loadingTrack: boolean;
    currentTime: number;
    duration: number;
    playbackRate: number;
    sleepTimer: SleepTimerState;
    canPrev: boolean;
    canNext: boolean;
    shuffleEnabled: boolean;
    repeatMode: RepeatMode;
    lyrics: LyricsResult | null;
    lyricsLoading: boolean;
    activeLyricIndex: number;
    eqEnabled: boolean;
    onClose: () => void;
    onTogglePlay: () => void;
    onPrev: () => void;
    onNext: () => void;
    onSeek: (seconds: number) => void;
    onToggleShuffle: () => void;
    onCycleRepeat: () => void;
    onPlaybackRateChange: (rate: number) => void;
    onSetSleepTimerMinutes: (minutes: number) => void;
    onSetSleepTimerEndOfTrack: () => void;
    onCancelSleepTimer: () => void;
    onToggleLikeCurrent: () => void;
    onDownloadCurrent?: () => void;
    onRemoveDownloadCurrent?: () => void;
    onOpenAddCurrentToPlaylist: () => void;
    onOpenEq: () => void;
    onOpenArtist: (artistId: string | null, artistName: string) => void;
    onOpenAlbum: (albumId: string | null, albumTitle: string, artistName: string) => void;
    nativeBars?: readonly number[] | null;
  }

  let {
    open,
    currentTrack,
    isCurrentLiked,
    isCurrentDownloaded = false,
    isCurrentDownloading = false,
    isPlaying,
    loadingTrack,
    currentTime,
    duration,
    playbackRate,
    sleepTimer,
    canPrev,
    canNext,
    shuffleEnabled,
    repeatMode,
    lyrics,
    lyricsLoading,
    activeLyricIndex,
    eqEnabled,
    onClose,
    onTogglePlay,
    onPrev,
    onNext,
    onSeek,
    onToggleShuffle,
    onCycleRepeat,
    onPlaybackRateChange,
    onSetSleepTimerMinutes,
    onSetSleepTimerEndOfTrack,
    onCancelSleepTimer,
    onToggleLikeCurrent,
    onDownloadCurrent,
    onRemoveDownloadCurrent,
    onOpenAddCurrentToPlaylist,
    onOpenEq,
    onOpenArtist,
    onOpenAlbum,
    nativeBars = null,
  }: Props = $props();

  let dialogEl: HTMLDialogElement | undefined = $state();
  let playBtnEl: HTMLButtonElement | undefined = $state();
  let trackHeadingEl: HTMLHeadingElement | undefined = $state();
  let lyricsBoxEl: HTMLDivElement | undefined = $state();
  let lineButtons: Array<HTMLButtonElement | undefined> = $state([]);
  let previouslyFocusedEl: HTMLElement | null = null;
  let pointerDownOutside = false;
  let sheetSettled = $state(false);
  let settleTimer: ReturnType<typeof setTimeout> | undefined;
  let userScrollPaused = $state(false);
  let keyboardFocusInside = $state(false);
  let focusedLineIdx = $state(0);
  let resumeTimer: ReturnType<typeof setTimeout> | undefined;
  let lastLyricsTrackId: string | null = null;

  const activeLineEl = $derived(
    activeLyricIndex >= 0 ? lineButtons[activeLyricIndex] : undefined,
  );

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

  function clearSettleTimer(): void {
    if (settleTimer) {
      clearTimeout(settleTimer);
      settleTimer = undefined;
    }
  }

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
    const el = activeLineEl;
    if (el) {
      focusedLineIdx = activeLyricIndex;
      el.focus({ preventScroll: true });
      el.scrollIntoView({
        block: 'center',
        behavior: prefersReducedMotion() ? 'auto' : 'smooth',
      });
    } else {
      lyricsBoxEl?.focus();
    }
  }

  function handleLyricKeyDown(event: KeyboardEvent, idx: number): void {
    const len = lyrics?.lines.length ?? 0;
    if (len === 0) return;
    let next = -1;
    if (event.key === 'ArrowDown') next = Math.min(len - 1, idx + 1);
    else if (event.key === 'ArrowUp') next = Math.max(0, idx - 1);
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = len - 1;
    if (next < 0) return;
    event.preventDefault();
    focusedLineIdx = next;
    lineButtons[next]?.focus();
  }

  function closeAndRun(action: () => void): void {
    clearSettleTimer();
    sheetSettled = false;
    const el = dialogEl;
    if (el && el.open) {
      cancelDialogAnimation(el);
      el.close();
    }
    if (open) onClose();
    void tick().then(action);
  }

  $effect(() => {
    const id = currentTrack?.id ?? null;
    if (id !== lastLyricsTrackId) {
      lastLyricsTrackId = id;
      clearResumeTimer();
      userScrollPaused = false;
    }
  });

  onDestroy(() => {
    clearResumeTimer();
    clearSettleTimer();
  });

  // Double-layer artwork/backdrop crossfade on track change
  let prevCoverUrl: string | null = $state(null);
  let lastCoverUrl: string | null = $state(null);
  let coverFadeTimer: ReturnType<typeof setTimeout> | undefined;

  $effect(() => {
    const next = currentTrack?.coverUrl || null;
    if (next !== lastCoverUrl) {
      const old = lastCoverUrl;
      lastCoverUrl = next;
      if (old && old !== next) {
        prevCoverUrl = old;
        if (coverFadeTimer) clearTimeout(coverFadeTimer);
        coverFadeTimer = setTimeout(() => {
          prevCoverUrl = null;
          coverFadeTimer = undefined;
        }, 260);
      } else {
        prevCoverUrl = null;
      }
    }
    return () => {
      if (coverFadeTimer) {
        clearTimeout(coverFadeTimer);
        coverFadeTimer = undefined;
      }
    };
  });

  function requestClose(): void {
    clearSettleTimer();
    sheetSettled = false;
    const el = dialogEl;
    if (!el || !el.open) {
      if (open) onClose();
      return;
    }
    animateDialogClose(el, 'sheet', () => {
      if (el.open) el.close();
      else if (open) onClose();
    });
  }

  const safeDuration = $derived(duration > 0 ? duration : 0);
  const clampedTime = $derived(
    safeDuration > 0 ? Math.min(safeDuration, Math.max(0, currentTime)) : 0,
  );
  const seekMax = $derived(safeDuration > 0 ? safeDuration : 100);
  const seekPct = $derived(safeDuration > 0 ? (clampedTime / seekMax) * 100 : 0);
  const timerLabel = $derived(formatSleepTimerRemaining(sleepTimer, t('sleepTimer.endOfTrack')));

  $effect(() => {
    const el = dialogEl;
    if (!el) return;
    if (open) {
      if (!el.open) {
        previouslyFocusedEl = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        el.showModal();
        void tick().then(() => {
          if (playBtnEl && !playBtnEl.disabled) playBtnEl.focus();
          else trackHeadingEl?.focus();
        });
      }
      clearSettleTimer();
      if (prefersReducedMotion()) {
        sheetSettled = true;
      } else {
        sheetSettled = false;
        settleTimer = setTimeout(() => {
          sheetSettled = true;
          settleTimer = undefined;
        }, 260);
      }
      animateDialogOpen(el, 'sheet');
    } else if (el.open) {
      clearSettleTimer();
      sheetSettled = false;
      cancelDialogAnimation(el);
      el.close();
    }
    return () => clearSettleTimer();
  });

  $effect(() => {
    if (!open || activeLyricIndex < 0 || !activeLineEl || !lyricsBoxEl || userScrollPaused) return;
    activeLineEl.scrollIntoView({
      block: 'center',
      behavior: prefersReducedMotion() ? 'auto' : 'smooth',
    });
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

  function handleClose(): void {
    clearSettleTimer();
    sheetSettled = false;
    if (dialogEl) cancelDialogAnimation(dialogEl);
    if (open) onClose();
    if (
      (document.activeElement === document.body || !document.activeElement) &&
      previouslyFocusedEl?.isConnected
    ) {
      previouslyFocusedEl.focus();
    }
    previouslyFocusedEl = null;
  }

  function handleSeekInput(event: Event): void {
    const val = Number((event.currentTarget as HTMLInputElement).value);
    if (Number.isFinite(val)) onSeek(val);
  }

  function handleSeekKeyDown(event: KeyboardEvent): void {
    if (!currentTrack || safeDuration <= 0) return;
    let target: number | null = null;
    if (event.key === 'ArrowLeft' || event.key === 'ArrowDown') {
      target = clampedTime - 5;
    } else if (event.key === 'ArrowRight' || event.key === 'ArrowUp') {
      target = clampedTime + 5;
    } else if (event.key === 'PageDown') {
      target = clampedTime - 15;
    } else if (event.key === 'PageUp') {
      target = clampedTime + 15;
    } else if (event.key === 'Home') {
      target = 0;
    } else if (event.key === 'End') {
      target = safeDuration;
    }
    if (target === null) return;
    event.preventDefault();
    event.stopPropagation();
    onSeek(Math.min(safeDuration, Math.max(0, target)));
  }
</script>

<dialog
  bind:this={dialogEl}
  class="cinema-dialog"
  aria-label={t('nowPlaying.aria')}
  oncancel={handleCancel}
  onclose={handleClose}
  onpointerdown={handlePointerDown}
  onpointerup={handlePointerUp}
>
  <div class="cinema-shell">
    {#if sheetSettled && prevCoverUrl}
      <div
        class="cinema-backdrop"
        style:background-image="url('{prevCoverUrl.replace(/'/g, '%27')}')"
        aria-hidden="true"
      ></div>
    {/if}
    {#if sheetSettled && currentTrack?.coverUrl}
      {#key currentTrack.coverUrl}
        <div
          class="cinema-backdrop cinema-fade-in"
          style:background-image="url('{currentTrack.coverUrl.replace(/'/g, '%27')}')"
          aria-hidden="true"
        ></div>
      {/key}
    {/if}
    <div class="cinema-scrim" aria-hidden="true"></div>

    <header class="cinema-header">
      <div class="cinema-badge">{t('nowPlaying.badge')}</div>
      <div class="cinema-header-actions">
        {#if timerLabel}
          <button
            type="button"
            class="pill-btn active"
            onclick={onCancelSleepTimer}
            title={t('nowPlaying.cancelTimerTitle')}
          >
            <span>{t('nowPlaying.timerPill', { label: timerLabel })}</span>
            <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" aria-hidden="true">
              <path d="M18 6 6 18M6 6l12 12" />
            </svg>
          </button>
        {/if}
        <button
          type="button"
          class="icon-btn"
          onclick={onOpenEq}
          aria-label={t('player.equalizerAria')}
          title={t('player.equalizerTitle')}
        >
          <span class={[eqEnabled && 'eq-on']}>EQ</span>
        </button>
        <button
          type="button"
          class="icon-btn"
          onclick={requestClose}
          aria-label={t('nowPlaying.closeExpandedAria')}
          title={t('nowPlaying.closeEscTitle')}
        >
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round">
            <path d="m6 9 6 6 6-6" />
          </svg>
        </button>
      </div>
    </header>

    <div class="cinema-grid">
      <div class="artwork-col">
        <div class={['artwork-frame', !isPlaying && 'is-paused']}>
          {#if prevCoverUrl}
            <img class="artwork-layer" src={prevCoverUrl} alt="" aria-hidden="true" decoding="async" />
          {/if}
          {#if currentTrack?.coverUrl}
            {#key currentTrack.coverUrl}
              <img class="artwork-layer artwork-fade-in" src={currentTrack.coverUrl} alt={currentTrack.title} decoding="async" />
            {/key}
          {:else}
            <div class="artwork-placeholder" aria-hidden="true">
              <svg width="64" height="64" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.3" stroke-linecap="round" stroke-linejoin="round">
                <path d="M9 18V5l12-2v13" />
                <circle cx="6" cy="18" r="3" />
                <circle cx="18" cy="16" r="3" />
              </svg>
            </div>
          {/if}
        </div>

        <div class="track-info">
          <h2 bind:this={trackHeadingEl} tabindex="-1">{currentTrack ? currentTrack.title : t('player.noTrack')}</h2>
          {#if currentTrack}
            <div class="track-links">
              <button
                type="button"
                class="meta-link"
                onclick={() =>
                  closeAndRun(() => onOpenArtist(currentTrack.artistId, currentTrack.artist))}
              >
                {currentTrack.artist}
              </button>
              {#if currentTrack.album}
                <span aria-hidden="true">·</span>
                <button
                  type="button"
                  class="meta-link"
                  onclick={() =>
                    closeAndRun(() =>
                      onOpenAlbum(currentTrack.albumId, currentTrack.album, currentTrack.artist),
                    )}
                >
                  {currentTrack.album}
                </button>
              {/if}
            </div>
          {/if}
        </div>

        <div class="visualizer-wrap">
          <VisualizerCanvas
            {isPlaying}
            active={open}
            {nativeBars}
          />
        </div>

        <div class="seek-area">
          <input
            type="range"
            class="seek-slider"
            min="0"
            max={seekMax}
            step="1"
            value={clampedTime}
            disabled={!currentTrack || safeDuration <= 0}
            oninput={handleSeekInput}
            onkeydown={handleSeekKeyDown}
            aria-label={t('player.seekPositionAria')}
            aria-valuetext={t('player.seekValueText', { current: formatDuration(clampedTime), total: formatDuration(safeDuration) })}
            style:--slider-progress="{seekPct}%"
          />
          <div class="time-row">
            <span>{formatDuration(clampedTime)}</span>
            <span>{formatDuration(safeDuration)}</span>
          </div>
        </div>

        <div class="transport-row">
          <button
            type="button"
            class={['ctrl-btn', shuffleEnabled && 'active']}
            aria-pressed={shuffleEnabled}
            onclick={onToggleShuffle}
            aria-label={t('nowPlaying.shuffleAria')}
          >
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="m18 14 4 4-4 4M18 2l4 4-4 4M2 18h1.973a4 4 0 0 0 3.3-1.7l5.454-8.6a4 4 0 0 1 3.3-1.7H22M2 6h1.972a4 4 0 0 1 3.6 2.2M22 18h-6.041a4 4 0 0 1-3.3-1.8l-.359-.45" />
            </svg>
          </button>
          <button type="button" class="ctrl-btn" disabled={!canPrev} onclick={onPrev} aria-label={t('nowPlaying.prevAria')}>
            <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor">
              <path d="M6 5h2.2v14H6V5zm3.5 7 9.5 6V6l-9.5 6z" />
            </svg>
          </button>
          <button
            bind:this={playBtnEl}
            type="button"
            class="play-btn"
            disabled={!currentTrack}
            aria-disabled={!currentTrack || loadingTrack}
            aria-busy={loadingTrack}
            onclick={() => {
              if (!currentTrack || loadingTrack) return;
              onTogglePlay();
            }}
            aria-label={isPlaying ? t('common.pause') : t('common.play')}
          >
            {#if isPlaying}
              <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor">
                <rect x="6" y="5" width="4.5" height="14" rx="1" />
                <rect x="13.5" y="5" width="4.5" height="14" rx="1" />
              </svg>
            {:else}
              <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor">
                <path d="M7 5.2v13.6L19 12 7 5.2z" />
              </svg>
            {/if}
          </button>
          <button type="button" class="ctrl-btn" disabled={!canNext} onclick={onNext} aria-label={t('nowPlaying.nextAria')}>
            <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor">
              <path d="M15.8 5H18v14h-2.2V5zM5 6v12l9.5-6L5 6z" />
            </svg>
          </button>
          <button
            type="button"
            class={['ctrl-btn', repeatMode !== 'off' && 'active']}
            onclick={onCycleRepeat}
            aria-label={repeatMode === 'one' ? t('nowPlaying.repeatOne') : repeatMode === 'all' ? t('nowPlaying.repeatAll') : t('nowPlaying.repeatOff')}
            aria-pressed={repeatMode !== 'off'}
          >
            <span class="repeat-icon-wrap" aria-hidden="true">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <path d="m17 2 4 4-4 4" />
                <path d="M3 11v-1a4 4 0 0 1 4-4h14" />
                <path d="m7 22-4-4 4-4" />
                <path d="M21 13v1a4 4 0 0 1-4 4H3" />
              </svg>
              {#if repeatMode === 'one'}
                <span class="repeat-one-badge">1</span>
              {/if}
            </span>
          </button>
        </div>

        <div class="extras-row">
          <button
            type="button"
            class={['pill-btn', isCurrentLiked && 'active']}
            aria-pressed={isCurrentLiked}
            onclick={onToggleLikeCurrent}
            disabled={!currentTrack}
          >
            <svg width="14" height="14" viewBox="0 0 24 24" fill={isCurrentLiked ? 'currentColor' : 'none'} stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z" />
            </svg>
            <span>{isCurrentLiked ? t('nowPlaying.liked') : t('nowPlaying.like')}</span>
          </button>
          {#if currentTrack && !currentTrack.id.startsWith('local_') && (onDownloadCurrent || onRemoveDownloadCurrent)}
            <button
              type="button"
              class={['pill-btn', isCurrentDownloaded && 'active']}
              aria-pressed={isCurrentDownloaded}
              disabled={isCurrentDownloading}
              onclick={() => {
                if (isCurrentDownloaded && onRemoveDownloadCurrent) {
                  onRemoveDownloadCurrent();
                } else if (!isCurrentDownloaded && onDownloadCurrent) {
                  onDownloadCurrent();
                }
              }}
            >
              {#if isCurrentDownloaded}
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <circle cx="12" cy="12" r="9" />
                  <path d="m8.5 12.2 2.3 2.3 4.7-4.8" />
                </svg>
              {:else}
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M12 3v12" />
                  <path d="m7 10 5 5 5-5" />
                  <path d="M5 20h14" />
                </svg>
              {/if}
              <span>{isCurrentDownloading ? t('nowPlaying.downloading') : isCurrentDownloaded ? t('nowPlaying.downloaded') : t('nowPlaying.download')}</span>
            </button>
          {/if}
          <button
            type="button"
            class="pill-btn"
            onclick={onOpenAddCurrentToPlaylist}
            disabled={!currentTrack}
          >
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" aria-hidden="true">
              <path d="M12 5v14M5 12h14" />
            </svg>
            <span>{t('nowPlaying.playlist')}</span>
          </button>
        </div>

        <div class="tuning-strip">
          <div class="tuning-group">
            <span class="tuning-label">{t('nowPlaying.speed')}</span>
            <div class="chip-row" role="group" aria-label={t('nowPlaying.speedAria')}>
              {#each SPEED_PRESETS as speed (speed)}
                <button
                  type="button"
                  class={['chip-btn', Math.abs(playbackRate - speed) < 0.01 && 'active']}
                  aria-pressed={Math.abs(playbackRate - speed) < 0.01}
                  onclick={() => onPlaybackRateChange(speed)}
                >
                  {speed}x
                </button>
              {/each}
            </div>
          </div>

          <div class="tuning-group">
            <span class="tuning-label">{t('nowPlaying.sleepTimer')}</span>
            <div class="chip-row" role="group" aria-label={t('nowPlaying.sleepTimerAria')}>
              {#each SLEEP_TIMER_PRESETS_MINUTES as mins (mins)}
                <button
                  type="button"
                  class={[
                    'chip-btn',
                    sleepTimer.mode === 'duration' && sleepTimer.selectedMinutes === mins && 'active',
                  ]}
                  aria-pressed={sleepTimer.mode === 'duration' && sleepTimer.selectedMinutes === mins}
                  onclick={() => onSetSleepTimerMinutes(mins)}
                >
                  {mins}m
                </button>
              {/each}
              <button
                type="button"
                class={['chip-btn', sleepTimer.mode === 'endOfTrack' && 'active']}
                aria-pressed={sleepTimer.mode === 'endOfTrack'}
                onclick={onSetSleepTimerEndOfTrack}
              >
                {t('nowPlaying.sleepEndShort')}
              </button>
              {#if sleepTimer.mode !== 'off'}
                <button type="button" class="chip-btn" onclick={onCancelSleepTimer}>{t('common.off')}</button>
              {/if}
            </div>
          </div>
        </div>
      </div>

      <!-- svelte-ignore a11y_no_noninteractive_tabindex -->
      <div
        class="lyrics-col"
        role="region"
        aria-label={t('nowPlaying.lyricsSyncedAria')}
        tabindex={!lyrics?.synced ? 0 : undefined}
        bind:this={lyricsBoxEl}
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
          if (!next || !lyricsBoxEl?.contains(next)) {
            keyboardFocusInside = false;
            pauseAutoScroll();
          }
        }}
      >
        {#if userScrollPaused && lyrics?.synced && activeLyricIndex >= 0}
          <div class="resume-wrap">
            <button type="button" class="pill-btn" onclick={resumeAutoScroll}>
              {t('lyrics.resumeSync')}
            </button>
          </div>
        {/if}
        {#if lyricsLoading}
          <p class="lyrics-status">{t('nowPlaying.loadingLyrics')}</p>
        {:else if !lyrics || lyrics.lines.length === 0}
          <p class="lyrics-status">
            {lyrics?.instrumental ? t('nowPlaying.instrumentalTrack') : t('nowPlaying.noLyricsForTrack')}
          </p>
        {:else}
          <div class="lyrics-list">
            {#each lyrics.lines as line, idx (`${idx}_${line.timestampMs}`)}
              <button
                bind:this={lineButtons[idx]}
                type="button"
                tabindex={idx === rovingLineIdx ? 0 : -1}
                class={['lyric-line', idx === activeLyricIndex && 'active', idx < activeLyricIndex && 'past']}
                aria-current={idx === activeLyricIndex ? 'true' : undefined}
                onfocus={() => {
                  focusedLineIdx = idx;
                }}
                onkeydown={(e) => handleLyricKeyDown(e, idx)}
                onclick={() => {
                  if (lyrics.synced) onSeek(line.timestampSeconds);
                }}
              >
                <span class="lyric-text">{line.text || '• • •'}</span>
              </button>
            {/each}
          </div>
        {/if}
      </div>
    </div>
  </div>
</dialog>

<style>
  /* Cinema mode is intentionally always dark (parity with Android Player/Lyrics, DESIGN.md v2.1.0) */
  .cinema-dialog {
    color-scheme: dark;
    --stave-bg: #121414;
    --stave-surface-low: #181919;
    --stave-surface: #1F201F;
    --stave-surface-elevated: #2A2A29;
    --stave-accent: #FFFFFF;
    --stave-on-accent: #121414;
    --stave-text-hero: #FFFFFF;
    --stave-text-primary: #E4E2E0;
    --stave-text-secondary: #A3A2A0;
    --stave-text-tertiary: #939290;
    --stave-disabled-bg: #2A2A29;
    --stave-disabled-fg: #A3A2A0;
    --stave-control-border: #737371;
    --stave-slider-track: #737371;
    --stave-slider-track-elevated: #7C7C7A;
    --stave-destructive: #FF6961;
    --stave-on-destructive: #121414;
    --stave-hairline: rgba(255, 255, 255, 0.08);
    --stave-hairline-strong: rgba(255, 255, 255, 0.14);
    --stave-focus-ring: #FFFFFF;

    inset: 0;
    inline-size: 100vw;
    block-size: 100vh;
    max-inline-size: none;
    max-block-size: none;
    margin: 0;
    padding: 0;
    border: 0;
    background: var(--stave-bg);
    color: var(--stave-text-hero);
  }

  .cinema-dialog::backdrop {
    background: transparent;
    transition: none;
  }

  .cinema-shell {
    position: relative;
    display: flex;
    flex-direction: column;
    inline-size: 100%;
    block-size: 100%;
    overflow: hidden;
    padding: 20px 32px 28px;
  }

  .cinema-backdrop {
    position: absolute;
    inset: 0;
    background-size: cover;
    background-position: center;
    opacity: 0.18;
    pointer-events: none;
  }

  .cinema-fade-in {
    animation: cinema-backdrop-in var(--stave-dur-normal) var(--stave-ease-out) both;
  }

  @keyframes cinema-backdrop-in {
    from {
      opacity: 0;
    }
    to {
      opacity: 0.18;
    }
  }

  .cinema-scrim {
    position: absolute;
    inset: 0;
    background: radial-gradient(circle at 30% 25%, rgb(12 13 13 / 0.35) 0%, rgb(12 13 13 / 0.92) 70%);
    pointer-events: none;
  }

  .cinema-header,
  .cinema-grid {
    position: relative;
    z-index: 1;
  }

  .cinema-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-block-end: 20px;
  }

  .cinema-badge {
    font-size: var(--stave-text-sm);
    font-weight: 700;
    letter-spacing: 0.08em;
    text-transform: uppercase;
    color: var(--stave-text-secondary);
  }

  .cinema-header-actions {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .cinema-grid {
    display: grid;
    grid-template-columns: minmax(320px, 440px) minmax(0, 1fr);
    gap: 48px;
    flex: 1;
    min-block-size: 0;
    align-items: center;
  }

  .artwork-col {
    display: flex;
    flex-direction: column;
    gap: 14px;
    align-items: center;
    min-block-size: 0;
    max-block-size: 100%;
    overflow-y: auto;
  }

  .artwork-frame {
    position: relative;
    inline-size: min(320px, 38vh);
    aspect-ratio: 1;
    border-radius: 16px;
    overflow: hidden;
    background: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline-strong);
    box-shadow: var(--stave-shadow-modal);
    transform: scale(1);
    transition: transform var(--stave-dur-slow) var(--stave-ease-out);
  }

  .artwork-frame.is-paused {
    transform: scale(0.93);
  }

  .artwork-frame .artwork-layer {
    position: absolute;
    inset: 0;
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
  }

  .artwork-fade-in {
    animation: artwork-crossfade var(--stave-dur-normal) var(--stave-ease-out) both;
  }

  @keyframes artwork-crossfade {
    from {
      opacity: 0;
    }
    to {
      opacity: 1;
    }
  }

  .artwork-placeholder {
    display: flex;
    align-items: center;
    justify-content: center;
    inline-size: 100%;
    block-size: 100%;
    font-size: 64px;
    color: var(--stave-text-tertiary);
  }

  .track-info {
    text-align: center;
    max-inline-size: 100%;
  }

  .track-info h2 {
    margin: 0;
    font-size: 24px;
    font-weight: 800;
    color: var(--stave-text-hero);
  }

  .track-links {
    display: flex;
    justify-content: center;
    gap: var(--stave-space-1-5);
    margin-block-start: 4px;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-md);
  }

  .meta-link {
    border: 0;
    padding: 0;
    background: transparent;
    color: inherit;
    font: inherit;
    cursor: pointer;
  }

  .meta-link:hover {
    color: var(--stave-text-hero);
    text-decoration: underline;
  }

  .visualizer-wrap {
    display: flex;
    justify-content: center;
  }

  .seek-area {
    inline-size: 100%;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .seek-slider {
    inline-size: 100%;
    accent-color: var(--stave-accent);
  }

  .time-row {
    display: flex;
    justify-content: space-between;
    font-size: var(--stave-text-sm);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
  }

  .transport-row {
    display: flex;
    align-items: center;
    gap: 16px;
  }

  .ctrl-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 40px;
    block-size: 40px;
    border-radius: var(--stave-radius-pill);
    border: 0;
    background: transparent;
    color: var(--stave-text-secondary);
    cursor: pointer;
  }

  .ctrl-btn:hover:not(:disabled),
  .ctrl-btn.active {
    color: var(--stave-text-hero);
    background: rgb(255 255 255 / 0.08);
  }

  .ctrl-btn:disabled {
    opacity: 0.4;
    cursor: default;
  }

  .play-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 56px;
    block-size: 56px;
    border-radius: var(--stave-radius-pill);
    border: 0;
    background: var(--stave-accent);
    color: var(--stave-on-accent);
    cursor: pointer;
  }

  .repeat-icon-wrap {
    position: relative;
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }

  .repeat-one-badge {
    position: absolute;
    inset-block-start: -4px;
    inset-inline-end: -6px;
    min-inline-size: 15px;
    block-size: 15px;
    border-radius: var(--stave-radius-pill);
    background: var(--stave-accent);
    color: var(--stave-on-accent);
    font-size: var(--stave-text-xs);
    font-weight: 800;
    line-height: 15px;
    text-align: center;
  }

  .extras-row {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 8px;
  }

  .pill-btn,
  .icon-btn {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
    padding: 6px 14px;
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
    transition: background-color var(--stave-dur-fast) ease-out, color var(--stave-dur-fast) ease-out, opacity var(--stave-dur-fast) ease-out, transform var(--stave-dur-fast) ease-out;
  }

  .pill-btn:hover:not(:disabled),
  .icon-btn:hover:not(:disabled) {
    color: var(--stave-text-hero);
  }

  .pill-btn:disabled {
    background: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .icon-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    min-inline-size: 36px;
    min-block-size: 36px;
    padding: 0 10px;
  }

  .eq-on {
    color: var(--stave-accent);
  }

  .pill-btn.active,
  .chip-btn.active {
    background: var(--stave-accent);
    color: var(--stave-on-accent);
    border-color: transparent;
  }

  .tuning-strip {
    display: flex;
    flex-direction: column;
    gap: 8px;
    inline-size: 100%;
    padding: 12px;
    border-radius: 12px;
    background: color-mix(in srgb, var(--stave-surface) 78%, transparent);
    border: 0.5px solid var(--stave-hairline);
  }

  .tuning-group {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    flex-wrap: wrap;
  }

  .tuning-label {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.04em;
    color: var(--stave-text-tertiary);
  }

  .chip-row {
    display: flex;
    gap: 4px;
    flex-wrap: wrap;
  }

  .chip-btn {
    min-block-size: 32px;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-mini-thumb);
    background: transparent;
    color: var(--stave-text-secondary);
    padding: 4px 10px;
    font-size: var(--stave-text-xs);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    cursor: pointer;
  }

  .lyrics-col {
    block-size: 100%;
    overflow-y: auto;
    padding: 40px 16px;
  }

  .lyrics-status {
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-lg);
  }

  .lyrics-list {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  .resume-wrap {
    position: sticky;
    inset-block-start: 0;
    z-index: 2;
    display: flex;
    justify-content: center;
    padding-block-end: 12px;
    pointer-events: none;
  }

  .resume-wrap .pill-btn {
    pointer-events: auto;
  }

  .lyric-line {
    border: 0;
    background: transparent;
    text-align: start;
    padding: 6px 8px;
    border-radius: var(--stave-radius-mini-thumb);
    font-size: 26px;
    font-weight: 700;
    line-height: 1.3;
    color: rgb(255 255 255 / 0.55);
    opacity: 0.72;
    cursor: pointer;
    content-visibility: auto;
    contain-intrinsic-size: auto 44px;
    transition: color var(--stave-dur-fast) var(--stave-ease-out), opacity var(--stave-dur-fast) var(--stave-ease-out), background-color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .lyric-text {
    display: inline-block;
    transform: scale(1);
    transform-origin: left center;
    transition: transform var(--stave-dur-fast) var(--stave-ease-out);
  }

  .lyric-line.past {
    color: rgb(255 255 255 / 0.62);
    opacity: 0.78;
  }

  .lyric-line.active {
    color: #fff;
    opacity: 1;
  }

  @media (prefers-reduced-motion: no-preference) {
    .lyric-line.active .lyric-text {
      transform: scale(1.03);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .lyric-line,
    .lyric-text,
    .pill-btn,
    .icon-btn,
    .artwork-frame {
      transition: none;
    }

    .cinema-fade-in,
    .artwork-fade-in {
      animation: none;
    }

    .lyric-line.active .lyric-text,
    .artwork-frame.is-paused {
      transform: none;
    }
  }

  .lyric-line:hover {
    background: rgb(255 255 255 / 0.06);
  }

  @media (forced-colors: active) {
    .cinema-dialog {
      --stave-bg: Canvas;
      --stave-surface-low: Canvas;
      --stave-surface: Canvas;
      --stave-surface-elevated: Canvas;
      --stave-accent: Highlight;
      --stave-on-accent: HighlightText;
      --stave-text-hero: CanvasText;
      --stave-text-primary: CanvasText;
      --stave-text-secondary: CanvasText;
      --stave-text-tertiary: GrayText;
      --stave-disabled-bg: Canvas;
      --stave-disabled-fg: GrayText;
      --stave-control-border: ButtonText;
      --stave-slider-track: ButtonText;
      --stave-slider-track-elevated: ButtonText;
      --stave-hairline: CanvasText;
      --stave-hairline-strong: CanvasText;
      --stave-focus-ring: Highlight;
      --stave-destructive: LinkText;
      --stave-on-destructive: Canvas;
      border: 1px solid CanvasText;
    }

    .cinema-backdrop,
    .cinema-scrim {
      display: none;
    }

    .pill-btn,
    .icon-btn,
    .chip-btn,
    .ctrl-btn,
    .play-btn,
    .tuning-strip,
    .artwork-frame {
      border: 1px solid ButtonText;
    }

    .pill-btn.active,
    .chip-btn.active,
    .play-btn,
    .repeat-one-badge {
      forced-color-adjust: none;
      background-color: Highlight;
      color: HighlightText;
      border-color: Highlight;
    }

    .tuning-label {
      color: CanvasText;
    }

    .lyric-line,
    .lyric-line.past,
    .lyric-line.active {
      color: CanvasText;
      opacity: 1;
    }

    .lyric-line.active {
      outline: 2px solid Highlight;
      outline-offset: 2px;
    }
  }
</style>
