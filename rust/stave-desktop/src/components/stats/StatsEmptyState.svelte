<script lang="ts">
  import { getLocale, t } from '../../lib/i18n/index.svelte';
  import { formatPeriodLabel } from '../../lib/statsFormat';

  interface Props {
    rangeDays: number;
    hasAnyHistoricalPlays: boolean;
    onShowAllHistory: () => void;
    onExploreHome?: () => void;
    onPlayShuffleLibrary?: () => void;
  }

  let {
    rangeDays,
    hasAnyHistoricalPlays,
    onShowAllHistory,
    onExploreHome,
    onPlayShuffleLibrary,
  }: Props = $props();

  const periodText = $derived(formatPeriodLabel(rangeDays, getLocale()).toLowerCase());
</script>

<div class="empty-wrap">
  <div class="empty-card">
    <div class="empty-icon" aria-hidden="true">
      <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
        <path d="M9 18V5l12-2v13" />
        <circle cx="6" cy="18" r="3" />
        <circle cx="18" cy="16" r="3" />
      </svg>
    </div>

    <div class="empty-copy">
      <p class="eyebrow">{t('stats.eyebrow')}</p>
      <h2>{t('stats.empty.title')}</h2>
      <p class="body">
        {#if hasAnyHistoricalPlays && rangeDays > 0}
          {t('stats.empty.hasHistoryBody', { period: periodText })}
        {:else}
          {t('stats.empty.noHistoryBody', { period: periodText })}
        {/if}
      </p>
    </div>

    <div class="empty-actions">
      {#if hasAnyHistoricalPlays && rangeDays > 0}
        <button type="button" class="cta-primary" onclick={onShowAllHistory}>
          {t('stats.empty.showAllHistory')}
        </button>
      {:else if onExploreHome}
        <button type="button" class="cta-primary" onclick={onExploreHome}>
          {t('stats.empty.exploreHome')}
        </button>
      {/if}

      {#if onPlayShuffleLibrary}
        <button type="button" class="cta-secondary" onclick={onPlayShuffleLibrary}>
          {t('stats.empty.playShuffle')}
        </button>
      {/if}
    </div>
  </div>
</div>

<style>
  .empty-wrap {
    display: flex;
    justify-content: center;
    padding-block: var(--stave-space-6);
  }

  .empty-card {
    inline-size: 100%;
    max-inline-size: 540px;
    padding: 36px 32px;
    border-radius: var(--stave-radius-floating);
    border: 0.5px solid var(--stave-hairline);
    background-color: var(--stave-surface);
    display: flex;
    flex-direction: column;
    align-items: center;
    text-align: center;
    gap: var(--stave-space-4);
  }

  .empty-icon {
    display: flex;
    align-items: center;
    justify-content: center;
    inline-size: 56px;
    block-size: 56px;
    border-radius: var(--stave-radius-floating);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
  }

  .empty-copy {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .eyebrow {
    margin: 0;
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--stave-text-tertiary);
  }

  h2 {
    margin: 0;
    font-size: 24px;
    font-weight: 700;
    letter-spacing: -0.02em;
    color: var(--stave-text-hero);
  }

  .body {
    margin: 0;
    font-size: var(--stave-text-md);
    line-height: 1.5;
    color: var(--stave-text-secondary);
  }

  .empty-actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: var(--stave-space-2);
    padding-block-start: var(--stave-space-1);
  }

  .cta-primary,
  .cta-secondary {
    padding: 9px 18px;
    border-radius: var(--stave-radius-card);
    font-size: var(--stave-text-base);
    font-weight: 700;
    cursor: pointer;
    transition: opacity var(--stave-dur-micro) var(--stave-ease-out);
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

  @media (prefers-reduced-motion: reduce) {
    .cta-primary,
    .cta-secondary {
      transition: none;
    }
  }

  @media (forced-colors: active) {
    .empty-card,
    .empty-icon,
    .cta-secondary {
      border: 1px solid CanvasText;
    }
  }
</style>
