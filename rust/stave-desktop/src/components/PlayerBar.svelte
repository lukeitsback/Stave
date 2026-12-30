<script lang="ts">
  import { formatDuration } from '../lib/audioMath';
  import { fmtDecimal, t } from '../lib/i18n/index.svelte';
  import type { RepeatMode, StreamSource, Track } from '../lib/types';
  import VisualizerCanvas from './VisualizerCanvas.svelte';

  interface Props {
    currentTrack: Track | null;
    isCurrentLiked: boolean;
    isCurrentDownloaded?: boolean;
    isCurrentDownloading?: boolean;
    streamSource: StreamSource | null;
    isPlaying: boolean;
    loadingTrack: boolean;
    currentTime: number;
    duration: number;
    volume: number;
    canPrev: boolean;
    canNext: boolean;
    shuffleEnabled: boolean;
    repeatMode: RepeatMode;
    queueOpen: boolean;
    queueCount: number;
    loudnessEnabled: boolean;
    loudnessDb: number | null;
    recommendedGainDb: number;
    lyricsOpen: boolean;
    eqEnabled: boolean;
    playbackRate?: number;
    sleepTimerLabel?: string;
    streamError: string | null;
    onTogglePlay: () => void;
    onPrev: () => void;
    onNext: () => void;
    onToggleShuffle: () => void;
    onCycleRepeat: () => void;
    onToggleQueue: () => void;
    onSeek: (seconds: number) => void;
    onVolumeChange: (volume: number) => void;
    onToggleLikeCurrent: () => void;
    onDownloadCurrent?: () => void;
    onRemoveDownloadCurrent?: () => void;
    onOpenAddCurrentToPlaylist: () => void;
    onStartRadioCurrent: () => void;
    onOpenArtist: (artistId: string | null, artistName: string) => void;
    onOpenAlbum: (albumId: string | null, albumTitle: string, artistName: string) => void;
    onToggleLyrics: () => void;
    onOpenEq: () => void;
    onOpenNowPlaying?: () => void;
    onCycleSpeed?: () => void;
    onRetryStream: () => void;
    visualizerActive?: boolean;
    nativeBars?: readonly number[] | null;
  }

  let {
    currentTrack,
    isCurrentLiked,
    isCurrentDownloaded = false,
    isCurrentDownloading = false,
    streamSource,
    isPlaying,
    loadingTrack,
    currentTime,
    duration,
    volume,
    canPrev,
    canNext,
    shuffleEnabled,
    repeatMode,
    queueOpen,
    queueCount,
    loudnessEnabled,
    loudnessDb,
    recommendedGainDb,
    lyricsOpen,
    eqEnabled,
    playbackRate = 1.0,
    sleepTimerLabel = '',
    streamError,
    onTogglePlay,
    onPrev,
    onNext,
    onToggleShuffle,
    onCycleRepeat,
    onToggleQueue,
    onSeek,
    onVolumeChange,
    onToggleLikeCurrent,
    onDownloadCurrent,
    onRemoveDownloadCurrent,
    onOpenAddCurrentToPlaylist,
    onStartRadioCurrent,
    onOpenArtist,
    onOpenAlbum,
    onToggleLyrics,
    onOpenEq,
    onOpenNowPlaying,
    onCycleSpeed,
    onRetryStream,
    visualizerActive = true,
    nativeBars = null,
  }: Props = $props();

  let brokenCoverUrl: string | null = $state(null);
  let lastNonZeroVolume = $state(1);
  let prevCoverUrl: string | null = $state(null);
  let lastCoverUrl: string | null = $state(null);
  let coverFadeTimer: ReturnType<typeof setTimeout> | undefined;

  $effect(() => {
    const next =
      currentTrack?.coverUrl && brokenCoverUrl !== currentTrack.coverUrl
        ? currentTrack.coverUrl
        : null;
    if (next !== lastCoverUrl) {
      const old = lastCoverUrl;
      lastCoverUrl = next;
      if (old && old !== next) {
        prevCoverUrl = old;
        if (coverFadeTimer) clearTimeout(coverFadeTimer);
        coverFadeTimer = setTimeout(() => {
          prevCoverUrl = null;
          coverFadeTimer = undefined;
        }, 220);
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

  const safeDuration = $derived(duration > 0 ? duration : 0);
  const clampedTime = $derived(
    safeDuration > 0 ? Math.min(safeDuration, Math.max(0, currentTime)) : 0,
  );
  const seekMax = $derived(safeDuration > 0 ? safeDuration : 100);
  const seekValue = $derived(safeDuration > 0 ? clampedTime : 0);
  const seekPct = $derived(safeDuration > 0 ? (seekValue / seekMax) * 100 : 0);

  const volumePct = $derived(Math.round(Math.min(1, Math.max(0, volume)) * 100));

  const repeatLabel = $derived.by(() => {
    if (repeatMode === 'all') return t('player.repeatAllActive');
    if (repeatMode === 'one') return t('player.repeatOneActive');
    return t('player.repeatOff');
  });

  const loudnessLabel = $derived.by(() => {
    if (!loudnessEnabled) return t('common.off');
    if (loudnessDb === null || !Number.isFinite(loudnessDb)) return `${fmtDecimal(0, 1)} dB`;
    const gain = Number.isFinite(recommendedGainDb) ? recommendedGainDb : 0;
    const sign = gain > 0 ? '+' : '';
    return `${sign}${fmtDecimal(gain, 1)} dB`;
  });

  function handleSeekInput(event: Event): void {
    const val = Number((event.currentTarget as HTMLInputElement).value);
    if (Number.isFinite(val)) {
      onSeek(val);
    }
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

  function handleVolumeInput(event: Event): void {
    const val = Number((event.currentTarget as HTMLInputElement).value);
    if (Number.isFinite(val)) {
      const normalized = val / 100;
      if (normalized > 0) {
        lastNonZeroVolume = normalized;
      }
      onVolumeChange(normalized);
    }
  }

  function toggleMute(): void {
    if (volume > 0) {
      lastNonZeroVolume = volume;
      onVolumeChange(0);
    } else {
      onVolumeChange(lastNonZeroVolume > 0 ? lastNonZeroVolume : 1);
    }
  }
</script>

<footer class="player-bar" aria-label={t('player.controlsAria')}>
  <div class="now-playing">
    <button
      type="button"
      class="cover-box cover-btn"
      onclick={() => onOpenNowPlaying?.()}
      disabled={!currentTrack || !onOpenNowPlaying}
      aria-label={t('player.openNowPlayingAria')}
      title={t('player.nowPlayingTitle')}
    >
      {#if currentTrack?.coverUrl && brokenCoverUrl !== currentTrack.coverUrl}
        {#if prevCoverUrl && prevCoverUrl !== currentTrack.coverUrl}
          <img
            class="cover-layer cover-prev"
            src={prevCoverUrl}
            alt=""
            decoding="async"
            aria-hidden="true"
          />
        {/if}
        {#key currentTrack.coverUrl}
          <img
            class="cover-layer cover-img-fade"
            src={currentTrack.coverUrl}
            alt=""
            decoding="async"
            onerror={() => (brokenCoverUrl = currentTrack?.coverUrl ?? null)}
          />
        {/key}
      {:else}
        <span class="cover-fallback" aria-hidden="true">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
            <path d="M9 18V5l12-2v13" />
            <circle cx="6" cy="18" r="3" />
            <circle cx="18" cy="16" r="3" />
          </svg>
        </span>
      {/if}
    </button>
    <div class="track-meta">
      {#key currentTrack?.id ?? '__empty__'}
        <div class="track-meta-inner">
          <div class="track-title-row">
            <span class="track-title">{currentTrack ? currentTrack.title : t('player.noTrack')}</span>
            {#if currentTrack && streamSource === 'local'}
              <span class="source-pill">{t('player.localBadge')}</span>
            {/if}
          </div>
          <div class="track-artist">
            {#if streamError}
              <span class="stream-error" role="alert">
                {streamError}
                {#if currentTrack && !loadingTrack}
                  <button type="button" class="inline-retry" onclick={onRetryStream}>{t('common.retry')}</button>
                {/if}
              </span>
            {:else if loadingTrack}
              {t('player.preparingStream')}
            {:else if currentTrack}
              <span class="meta-links-inline">
                <button
                  type="button"
                  class="meta-link"
                  onclick={() => onOpenArtist(currentTrack.artistId, currentTrack.artist)}
                  title={t('player.openArtistTitle')}
                >
                  {currentTrack.artist}
                </button>
                {#if currentTrack.album}
                  <span class="meta-sep" aria-hidden="true">·</span>
                  <button
                    type="button"
                    class="meta-link"
                    onclick={() =>
                      onOpenAlbum(currentTrack.albumId, currentTrack.album, currentTrack.artist)}
                    title={t('player.openAlbumTitle')}
                  >
                    {currentTrack.album}
                  </button>
                {/if}
              </span>
            {:else}
              {t('player.selectTrackHint')}
            {/if}
          </div>
        </div>
      {/key}
    </div>
    {#if currentTrack}
      <div class="track-quick-actions">
        <button
          type="button"
          class="ctrl-btn ctrl-btn-sm quick-secondary"
          onclick={onStartRadioCurrent}
          aria-label={t('player.startRadioTitle')}
          title={t('player.startRadioTitle')}
        >
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <circle cx="12" cy="12" r="2" />
            <path d="M16.24 7.76a6 6 0 0 1 0 8.49M7.76 16.24a6 6 0 0 1 0-8.49" />
            <path d="M19.07 4.93a10 10 0 0 1 0 14.14M4.93 19.07a10 10 0 0 1 0-14.14" />
          </svg>
        </button>
        <button
          type="button"
          class={['ctrl-btn ctrl-btn-sm', isCurrentLiked && 'liked']}
          aria-pressed={isCurrentLiked}
          onclick={onToggleLikeCurrent}
          aria-label={isCurrentLiked ? t('player.removeFromLiked') : t('player.addToLiked')}
          title={isCurrentLiked ? t('player.removeFromLiked') : t('player.addToLiked')}
        >
          <svg width="16" height="16" viewBox="0 0 24 24" fill={isCurrentLiked ? 'currentColor' : 'none'} stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z" />
          </svg>
        </button>
        {#if !currentTrack.id.startsWith('local_') && (onDownloadCurrent || onRemoveDownloadCurrent)}
          <button
            type="button"
            class={['ctrl-btn ctrl-btn-sm quick-secondary', isCurrentDownloaded && 'liked']}
            aria-disabled={isCurrentDownloading}
            aria-busy={isCurrentDownloading}
            aria-pressed={isCurrentDownloaded}
            onclick={() => {
              if (isCurrentDownloading) return;
              if (isCurrentDownloaded && onRemoveDownloadCurrent) {
                onRemoveDownloadCurrent();
              } else if (!isCurrentDownloaded && onDownloadCurrent) {
                onDownloadCurrent();
              }
            }}
            aria-label={isCurrentDownloading ? t('player.downloading') : isCurrentDownloaded ? t('player.removeDownloadAria') : t('player.downloadOffline')}
            title={isCurrentDownloading ? t('player.downloadingEllipsis') : isCurrentDownloaded ? t('player.downloadedRemoveTitle') : t('player.downloadOffline')}
          >
            {#if isCurrentDownloaded}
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
        <button
          type="button"
          class="ctrl-btn ctrl-btn-sm quick-secondary"
          onclick={onOpenAddCurrentToPlaylist}
          aria-label={t('player.addToPlaylist')}
          title={t('player.addToPlaylist')}
        >
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
            <path d="M12 5v14M5 12h14" />
          </svg>
        </button>
      </div>
    {/if}
  </div>

  <div class="transport-column">
    <div class="transport-buttons">
      <button
        type="button"
        class={['ctrl-btn ctrl-btn-sm toggle-btn', shuffleEnabled && 'active']}
        aria-pressed={shuffleEnabled}
        onclick={onToggleShuffle}
        aria-label={t('player.shuffleAria')}
        title={t('player.shuffleTitle')}
      >
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="m18 14 4 4-4 4" />
          <path d="m18 2 4 4-4 4" />
          <path d="M2 18h1.973a4 4 0 0 0 3.3-1.7l5.454-8.6a4 4 0 0 1 3.3-1.7H22" />
          <path d="M2 6h1.972a4 4 0 0 1 3.6 2.2" />
          <path d="M22 18h-6.041a4 4 0 0 1-3.3-1.8l-.359-.45" />
        </svg>
      </button>
      <button
        type="button"
        class="ctrl-btn"
        disabled={!canPrev}
        onclick={onPrev}
        aria-label={t('player.prevAria')}
        title={t('player.prevTitle')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
          <path d="M6 5h2.2v14H6V5zm3.5 7 9.5 6V6l-9.5 6z" />
        </svg>
      </button>
      <button
        type="button"
        class={['play-btn', isPlaying && 'is-playing']}
        disabled={!currentTrack}
        aria-disabled={!currentTrack || loadingTrack}
        aria-busy={loadingTrack}
        onclick={() => {
          if (!currentTrack || loadingTrack) return;
          onTogglePlay();
        }}
        aria-label={isPlaying ? t('common.pause') : t('common.play')}
        title={t('player.playPauseTitle')}
      >
        <svg class={['morph-icon', 'morph-pause', isPlaying && 'shown']} width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
          <rect x="6" y="5" width="4.5" height="14" rx="1" />
          <rect x="13.5" y="5" width="4.5" height="14" rx="1" />
        </svg>
        <svg class={['morph-icon', 'morph-play', !isPlaying && 'shown']} width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
          <path d="M7 5.2v13.6L19 12 7 5.2z" />
        </svg>
      </button>
      <button
        type="button"
        class="ctrl-btn"
        disabled={!canNext}
        onclick={onNext}
        aria-label={t('player.nextAria')}
        title={t('player.nextTitle')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
          <path d="M15.8 5H18v14h-2.2V5zM5 6v12l9.5-6L5 6z" />
        </svg>
      </button>
      <button
        type="button"
        class={['ctrl-btn ctrl-btn-sm toggle-btn repeat-btn', repeatMode !== 'off' && 'active']}
        aria-pressed={repeatMode !== 'off'}
        onclick={onCycleRepeat}
        aria-label={repeatLabel}
        title={t('player.repeatTitle')}
      >
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="m17 2 4 4-4 4" />
          <path d="M3 11v-1a4 4 0 0 1 4-4h14" />
          <path d="m7 22-4-4 4-4" />
          <path d="M21 13v1a4 4 0 0 1-4 4H3" />
        </svg>
        {#if repeatMode === 'one'}
          <span class="repeat-one-badge" aria-hidden="true">1</span>
        {/if}
      </button>
    </div>

    <div class="seek-row">
      <span class="time-label">{formatDuration(clampedTime)}</span>
      <input
        type="range"
        class="seek-slider"
        min="0"
        max={seekMax}
        step="1"
        value={seekValue}
        disabled={!currentTrack || safeDuration <= 0}
        oninput={handleSeekInput}
        onkeydown={handleSeekKeyDown}
        aria-label={t('player.seekPositionAria')}
        aria-valuetext={t('player.seekValueText', { current: formatDuration(clampedTime), total: formatDuration(safeDuration) })}
        style:--attr-min="0"
        style:--attr-max={seekMax}
        style:--control-value={seekValue}
        style:--slider-progress="{seekPct}%"
      />
      <span class="time-label">{formatDuration(safeDuration)}</span>
    </div>
  </div>

  <div class="utilities">
    <div class="visualizer-slot">
      <VisualizerCanvas
        {isPlaying}
        active={visualizerActive}
        {nativeBars}
      />
    </div>

    {#if currentTrack !== null}
      <span
        class={['loudness-pill', !loudnessEnabled && 'off']}
        title={loudnessDb !== null ? t('player.loudnessDetectedTitle', { db: fmtDecimal(loudnessDb, 1) }) : t('player.loudnessDefaultTitle')}
      >
        {loudnessLabel}
      </span>
    {/if}

    <div class="volume-control">
      <button
        type="button"
        class="ctrl-btn ctrl-btn-sm"
        onclick={toggleMute}
        aria-label={volume === 0 ? t('player.unmuteAria') : t('player.muteAria')}
        title={t('player.muteTitle')}
      >
        {#if volume === 0}
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M11 5 6 9H2v6h4l5 4V5Z" />
            <path d="m22 9-6 6M16 9l6 6" />
          </svg>
        {:else}
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M11 5 6 9H2v6h4l5 4V5Z" />
            <path d="M15.54 8.46a5 5 0 0 1 0 7.07" />
          </svg>
        {/if}
      </button>
      <input
        type="range"
        class="volume-slider"
        min="0"
        max="100"
        step="1"
        value={volumePct}
        oninput={handleVolumeInput}
        aria-label={t('player.volumeAria')}
        aria-valuetext="{volumePct}%"
        style:--attr-min="0"
        style:--attr-max="100"
        style:--control-value={volumePct}
        style:--slider-progress="{volumePct}%"
      />
    </div>

    <button
      type="button"
      data-queue-toggle
      class={['action-btn queue-toggle-btn', queueOpen && 'active']}
      aria-pressed={queueOpen}
      onclick={onToggleQueue}
      aria-label={t('player.queueAria', { count: queueCount })}
      title={t('player.queueTitle')}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M3 6h12M3 12h12M3 18h8" />
        <path d="m17 15 4 2.5-4 2.5v-5Z" />
      </svg>
    </button>

    <button
      type="button"
      data-lyrics-toggle
      class={['action-btn', lyricsOpen && 'active']}
      aria-pressed={lyricsOpen}
      onclick={onToggleLyrics}
      aria-label={t('player.lyricsAria')}
      title={t('player.lyricsTitle')}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M4 6h16M4 12h10M4 18h13" />
      </svg>
    </button>

    {#if sleepTimerLabel}
      <button
        type="button"
        class="loudness-pill timer-pill"
        onclick={() => onOpenNowPlaying?.()}
        title={t('player.sleepTimerActiveTitle')}
      >
        <svg width="11" height="11" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <circle cx="12" cy="13" r="8" />
          <path d="M12 9v4l2 2M9 2h6" />
        </svg>
        <span>{sleepTimerLabel}</span>
      </button>
    {/if}

    {#if onCycleSpeed && currentTrack !== null}
      <button
        type="button"
        class={['loudness-pill speed-pill', Math.abs(playbackRate - 1.0) > 0.01 && 'active']}
        onclick={onCycleSpeed}
        title={t('player.cycleSpeedTitle')}
      >
        {playbackRate}x
      </button>
    {/if}

    <button
      type="button"
      class={['action-btn', eqEnabled && 'active']}
      onclick={onOpenEq}
      aria-label={t('player.equalizerAria')}
      title={t('player.equalizerTitle')}
    >
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
        <path d="M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M1 14h6M9 8h6M17 16h6" />
      </svg>
    </button>

    {#if onOpenNowPlaying}
      <button
        type="button"
        class="action-btn"
        onclick={onOpenNowPlaying}
        disabled={!currentTrack}
        aria-label={t('player.expandNowPlayingAria')}
        title={t('player.nowPlayingTitle')}
      >
        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M15 3h6v6M9 21H3v-6M21 3l-7 7M3 21l7-7" />
        </svg>
      </button>
    {/if}
  </div>
</footer>

<style>
  .player-bar {
    display: grid;
    grid-template-columns: minmax(180px, 1.05fr) minmax(260px, 1.5fr) auto;
    align-items: center;
    gap: var(--stave-space-4);
    min-inline-size: 0;
    padding: var(--stave-space-3) var(--stave-space-4);
    border-radius: var(--stave-radius-floating);
    background-color: var(--stave-surface);
    border: 0.5px solid var(--stave-hairline-strong);
    box-shadow: var(--stave-shadow-raised);
    flex-shrink: 0;
  }

  .visualizer-slot {
    display: inline-flex;
    align-items: center;
  }

  .cover-box {
    position: relative;
    inline-size: 48px;
    block-size: 48px;
    border-radius: var(--stave-radius-thumb);
    overflow: hidden;
    background-color: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }

  .cover-layer {
    position: absolute;
    inset: 0;
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
  }

  .cover-prev {
    z-index: 0;
  }

  .cover-img-fade {
    z-index: 1;
    animation: cover-fade-in var(--stave-dur-fast) var(--stave-ease-out) both;
  }

  @keyframes cover-fade-in {
    from {
      opacity: 0;
    }
    to {
      opacity: 1;
    }
  }

  .track-meta-inner {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
    min-inline-size: 0;
    animation: meta-slide-in var(--stave-dur-fast) var(--stave-ease-out) both;
  }

  @keyframes meta-slide-in {
    from {
      opacity: 0;
      transform: translateY(4px);
    }
    to {
      opacity: 1;
      transform: translateY(0);
    }
  }

  @keyframes heart-pop {
    0% {
      transform: scale(1);
    }
    45% {
      transform: scale(1.22);
    }
    100% {
      transform: scale(1);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .cover-img-fade,
    .track-meta-inner,
    .ctrl-btn.liked {
      animation: none;
    }
  }

  .now-playing {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    min-inline-size: 0;
    overflow: hidden;
  }

  .cover-btn {
    padding: 0;
    cursor: pointer;
  }

  .cover-btn:disabled {
    cursor: default;
  }

  .speed-pill,
  .timer-pill {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    cursor: pointer;
    background: var(--stave-surface-elevated);
    font-variant-numeric: tabular-nums;
  }

  .speed-pill.active,
  .timer-pill {
    color: var(--stave-accent);
  }

  .cover-box img {
    inline-size: 100%;
    block-size: 100%;
    object-fit: cover;
    display: block;
  }

  .cover-fallback {
    display: inline-flex;
    color: var(--stave-text-tertiary);
  }

  .track-meta {
    min-inline-size: 0;
    flex: 1;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
  }

  .track-title-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    min-inline-size: 0;
  }

  .track-title {
    font-size: var(--stave-text-md);
    font-weight: 700;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .source-pill {
    padding: 1px 6px;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-xs);
    font-weight: 600;
    color: var(--stave-text-secondary);
    white-space: nowrap;
    flex-shrink: 0;
  }

  .track-quick-actions {
    display: flex;
    align-items: center;
    gap: var(--stave-space-0-5);
    flex-shrink: 0;
  }

  .ctrl-btn.liked {
    color: var(--stave-accent);
  }

  .toggle-btn {
    border: 1px solid transparent;
    color: var(--stave-text-secondary);
  }

  .toggle-btn.active {
    background-color: var(--stave-surface-elevated);
    border-color: var(--stave-control-border);
    color: var(--stave-text-hero);
  }

  .repeat-btn {
    position: relative;
  }

  .repeat-one-badge {
    position: absolute;
    inset-block-start: -2px;
    inset-inline-end: -2px;
    min-inline-size: 15px;
    block-size: 15px;
    padding-inline: 2px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    font-size: var(--stave-text-xs);
    font-weight: 800;
    line-height: 15px;
    text-align: center;
  }

  .track-artist {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .meta-links-inline {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    max-inline-size: 100%;
    min-inline-size: 0;
  }

  .meta-link {
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    text-align: start;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    cursor: pointer;
  }

  .meta-link:hover {
    color: var(--stave-text-hero);
    text-decoration: underline;
  }

  .meta-sep {
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
  }

  .stream-error {
    color: var(--stave-destructive);
    font-weight: 500;
  }

  .inline-retry {
    margin-inline-start: 6px;
    padding: 0 6px;
    border: 1px solid var(--stave-destructive);
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-destructive);
    font-size: var(--stave-text-xs);
    font-weight: 600;
    cursor: pointer;
  }

  .transport-column {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: var(--stave-space-0-5);
    min-inline-size: 0;
  }

  .transport-buttons {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
  }

  .ctrl-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 32px;
    block-size: 32px;
    padding: 0;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-primary);
    cursor: pointer;
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), color var(--stave-dur-micro) var(--stave-ease-out), transform var(--stave-dur-micro) var(--stave-ease-spring);
  }

  .ctrl-btn-sm {
    inline-size: 32px;
    block-size: 32px;
  }

  .ctrl-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .ctrl-btn:disabled {
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .play-btn {
    position: relative;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 36px;
    block-size: 36px;
    padding: 0;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    cursor: pointer;
    transition: transform var(--stave-dur-fast) var(--stave-ease-spring), opacity var(--stave-dur-micro) var(--stave-ease-out);
  }

  .morph-icon {
    position: absolute;
    opacity: 0;
    transform: scale(0.65) rotate(-18deg);
    transition: opacity var(--stave-dur-fast) var(--stave-ease-out), transform var(--stave-dur-normal) var(--stave-ease-spring);
  }

  .morph-pause {
    transform: scale(0.65) rotate(18deg);
  }

  .morph-icon.shown {
    opacity: 1;
    transform: scale(1) rotate(0deg);
  }

  @media (prefers-reduced-motion: no-preference) {
    .play-btn:hover:not(:disabled) {
      transform: scale(1.06);
    }

    .play-btn:active:not(:disabled) {
      transform: scale(0.92);
    }

    .ctrl-btn:active:not(:disabled),
    .action-btn:active:not(:disabled) {
      transform: scale(0.93);
    }

    .ctrl-btn.liked {
      animation: heart-pop 240ms var(--stave-ease-spring);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .morph-icon {
      transform: none;
    }
  }

  .play-btn:disabled {
    background-color: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .seek-row {
    display: grid;
    grid-template-columns: 38px minmax(100px, 1fr) 38px;
    align-items: center;
    gap: var(--stave-space-2);
    inline-size: 100%;
    max-inline-size: 460px;
  }

  .time-label {
    font-size: var(--stave-text-xs);
    font-weight: 500;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
    text-align: center;
  }

  .seek-slider {
    block-size: 20px;
    --slider-thumb-size: 12px;
  }

  .utilities {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    justify-self: end;
    min-inline-size: 0;
  }

  .loudness-pill {
    display: inline-flex;
    align-items: center;
    padding: 2px var(--stave-space-2);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-xs);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-primary);
    white-space: nowrap;
  }

  .loudness-pill.off {
    color: var(--stave-text-tertiary);
  }

  .volume-control {
    display: flex;
    align-items: center;
    gap: var(--stave-space-0-5);
    inline-size: 104px;
  }

  .volume-slider {
    block-size: 24px;
    --slider-thumb-size: 12px;
  }

  .action-btn {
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
    transition: background-color var(--stave-dur-micro) var(--stave-ease-out), color var(--stave-dur-micro) var(--stave-ease-out), transform var(--stave-dur-micro) var(--stave-ease-spring);
  }

  .action-btn:hover {
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .action-btn.active {
    background-color: var(--stave-surface-elevated);
    border-color: var(--stave-control-border);
    color: var(--stave-text-hero);
  }

  @media (prefers-reduced-motion: reduce) {
    .morph-icon,
    .play-btn,
    .ctrl-btn,
    .action-btn {
      transition: none;
    }
  }

  @container player-slot (min-width: 1200px) {
    .player-bar {
      grid-template-columns: minmax(220px, 1fr) minmax(320px, 560px) minmax(220px, 1fr);
    }

    .seek-row {
      max-inline-size: 560px;
    }
  }

  @container player-slot (max-width: 1180px) {
    .player-bar {
      grid-template-columns: minmax(180px, 1fr) minmax(200px, 1.05fr) auto;
      gap: var(--stave-space-3);
      padding: var(--stave-space-2) var(--stave-space-3);
    }

    .now-playing {
      gap: var(--stave-space-2);
    }

    .quick-secondary,
    .visualizer-slot,
    .loudness-pill:not(.timer-pill):not(.speed-pill) {
      display: none;
    }

    .utilities {
      gap: 4px;
    }

    .volume-control {
      inline-size: 76px;
    }
  }

  @container player-slot (max-width: 860px) {
    .player-bar {
      grid-template-columns: minmax(160px, 1fr) minmax(156px, auto) auto;
      gap: var(--stave-space-2);
      padding: var(--stave-space-2) var(--stave-space-3);
    }

    .now-playing {
      overflow: hidden;
    }

    .cover-box {
      inline-size: 42px;
      block-size: 42px;
    }

    .ctrl-btn,
    .action-btn {
      position: relative;
      inline-size: 28px;
      block-size: 28px;
    }

    .ctrl-btn::after,
    .action-btn::after {
      content: '';
      position: absolute;
      inset: -2px;
    }

    .transport-buttons {
      gap: var(--stave-space-0-5);
    }

    .volume-slider {
      display: none;
    }

    .volume-control {
      inline-size: auto;
    }

    .seek-row {
      grid-template-columns: 30px minmax(88px, 132px) 30px;
      gap: 4px;
    }

    .utilities {
      gap: var(--stave-space-0-5);
    }

    .timer-pill,
    .speed-pill {
      padding: 2px 6px;
      font-size: var(--stave-text-xs);
    }

    .timer-pill {
      max-inline-size: 86px;
      overflow: hidden;
      text-overflow: ellipsis;
    }
  }
</style>
