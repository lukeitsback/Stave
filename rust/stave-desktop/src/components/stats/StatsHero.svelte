<script lang="ts">
  import { getLocale, t } from '../../lib/i18n/index.svelte';
  import {
    artistInitials,
    buildHeroSummary,
    formatListeningTime,
    formatPlayCount,
    formatTrackCount,
  } from '../../lib/statsFormat';
  import type { ListeningStats, Track } from '../../lib/types';

  interface Props {
    stats: ListeningStats;
    rangeDays: number;
    onPlayTop: () => void;
    onOpenArtist?: (artistId: string | null, artistName: string) => void;
    onPlayTrack?: (track: Track, list: Track[]) => void;
  }

  let { stats, rangeDays, onPlayTop, onOpenArtist, onPlayTrack }: Props = $props();

  let imageFailed = $state(false);

  const locale = $derived(getLocale());
  const summary = $derived(buildHeroSummary(stats, rangeDays, locale));
  const topArtist = $derived(stats.topArtists[0] ?? null);
  const topTrack = $derived(stats.topTracks[0] ?? null);

  const artworkUrl = $derived.by(() => {
    if (topArtist?.imageUrl?.trim()) return topArtist.imageUrl.trim();
    if (topTrack?.track.coverUrl?.trim()) return topTrack.track.coverUrl.trim();
    return '';
  });

  $effect(() => {
    void artworkUrl;
    imageFailed = false;
  });

  const dominantLabel = $derived(
    topArtist
      ? t('stats.hero.artistNo1')
      : topTrack
        ? t('stats.hero.trackNo1')
        : t('stats.hero.period'),
  );
  const dominantTitle = $derived(
    topArtist ? topArtist.artist : topTrack ? topTrack.track.title : '',
  );
  const dominantMeta = $derived.by(() => {
    if (topArtist) {
      return `${formatListeningTime(topArtist.totalSeconds)} · ${formatPlayCount(topArtist.playCount, locale)} · ${formatTrackCount(topArtist.uniqueTracks, locale)}`;
    }
    if (topTrack) {
      return `${formatListeningTime(topTrack.totalSeconds)} · ${formatPlayCount(topTrack.playCount, locale)}`;
    }
    return '';
  });

  function handleSecondaryAction(): void {
    if (topArtist && onOpenArtist) {
      onOpenArtist(topArtist.artistId, topArtist.artist);
    } else if (topTrack && onPlayTrack) {
      onPlayTrack(
        topTrack.track,
        stats.topTracks.map((t) => t.track),
      );
    }
  }
</script>

<section class="stats-hero" aria-label={t('stats.hero.aria')}>
  <div class="hero-copy">
    <p class="hero-eyebrow">{summary.eyebrow}</p>
    <h2 class="hero-headline">{summary.headline}</h2>
    <p class="hero-subline">{summary.subline}</p>
    <div class="hero-actions">
      {#if stats.topTracks.length > 0}
        <button type="button" class="cta-primary" onclick={onPlayTop}>
          <svg width="15" height="15" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
            <path d="M7 5.2v13.6L19 12 7 5.2z" />
          </svg>
          <span>{t('stats.hero.playTop')}</span>
        </button>
      {/if}
      {#if topArtist && onOpenArtist}
        <button type="button" class="cta-secondary" onclick={handleSecondaryAction}>
          {t('stats.hero.openArtist', { name: topArtist.artist })}
        </button>
      {:else if topTrack && onPlayTrack}
        <button type="button" class="cta-secondary" onclick={handleSecondaryAction}>
          {t('stats.hero.listenTrack', { title: topTrack.track.title })}
        </button>
      {/if}
    </div>
  </div>

  {#if dominantTitle}
    <div class="hero-dominant">
      {#if artworkUrl && !imageFailed}
        <img
          src={artworkUrl}
          alt={dominantTitle}
          class={['dominant-art', topArtist ? 'is-artist' : 'is-track']}
          decoding="async"
          onerror={() => (imageFailed = true)}
        />
      {:else}
        <div
          class={['dominant-fallback', topArtist ? 'is-artist' : 'is-track']}
          aria-hidden="true"
        >
          {artistInitials(dominantTitle)}
        </div>
      {/if}
      <div class="dominant-meta">
        <span class="dominant-tag">{dominantLabel}</span>
        <strong class="dominant-title">{dominantTitle}</strong>
        <span class="dominant-sub">{dominantMeta}</span>
      </div>
    </div>
  {/if}
</section>

<style>
  .stats-hero {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-6);
    padding: var(--stave-space-6);
    border-radius: var(--stave-radius-floating);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
  }

  .hero-copy {
    flex: 1;
    min-inline-size: 0;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
  }

  .hero-eyebrow {
    margin: 0;
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--stave-text-tertiary);
  }

  .hero-headline {
    margin: 0;
    font-size: clamp(22px, 2.3vw, 28px);
    font-weight: 700;
    line-height: 1.2;
    letter-spacing: -0.025em;
    color: var(--stave-text-hero);
  }

  .hero-subline {
    margin: 0;
    font-size: var(--stave-text-md);
    line-height: 1.45;
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
  }

  .hero-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: var(--stave-space-2);
    padding-block-start: var(--stave-space-1);
  }

  .cta-primary,
  .cta-secondary {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    padding: 9px 16px;
    border-radius: var(--stave-radius-card);
    font-size: var(--stave-text-base);
    font-weight: 700;
    cursor: pointer;
    transition: opacity var(--stave-dur-micro) var(--stave-ease-out),
      background-color var(--stave-dur-micro) var(--stave-ease-out);
  }

  .cta-primary {
    border: 0;
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .cta-primary:hover {
    opacity: 0.9;
  }

  .cta-secondary {
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
    font-weight: 600;
  }

  .cta-secondary:hover {
    border-color: var(--stave-control-border);
  }

  .hero-dominant {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: var(--stave-space-2);
    inline-size: 176px;
    flex-shrink: 0;
    text-align: center;
  }

  .dominant-art,
  .dominant-fallback {
    inline-size: 132px;
    block-size: 132px;
    border: 0.5px solid var(--stave-hairline-strong);
    object-fit: cover;
  }

  .dominant-art.is-artist,
  .dominant-fallback.is-artist {
    border-radius: 50%;
  }

  .dominant-art.is-track,
  .dominant-fallback.is-track {
    border-radius: var(--stave-radius-hero);
  }

  .dominant-fallback {
    display: flex;
    align-items: center;
    justify-content: center;
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    font-size: 32px;
    font-weight: 700;
    letter-spacing: -0.03em;
  }

  .dominant-meta {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
    max-inline-size: 100%;
  }

  .dominant-tag {
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--stave-text-tertiary);
  }

  .dominant-title {
    font-size: var(--stave-text-md);
    font-weight: 700;
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .dominant-sub {
    font-size: var(--stave-text-xs);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-secondary);
  }

  @container view (max-width: 540px) {
    .stats-hero {
      flex-direction: column;
      align-items: flex-start;
      padding: var(--stave-space-5);
    }

    .hero-dominant {
      flex-direction: row;
      inline-size: 100%;
      text-align: start;
    }

    .dominant-art,
    .dominant-fallback {
      inline-size: 72px;
      block-size: 72px;
      font-size: var(--stave-text-xl);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .cta-primary,
    .cta-secondary {
      transition: none;
    }
  }

  @media (forced-colors: active) {
    .stats-hero,
    .cta-secondary,
    .dominant-art,
    .dominant-fallback {
      border: 1px solid CanvasText;
    }
  }
</style>
