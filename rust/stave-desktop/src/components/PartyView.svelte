<script lang="ts">
  import { formatDuration } from '../lib/audioMath';
  import { decodeRustMessage } from '../lib/i18n/decodeRustMessage';
  import { t } from '../lib/i18n/index.svelte';
  import type { PartyUiState, Track } from '../lib/types';

  interface Props {
    partyState: PartyUiState;
    currentTrack: Track | null;
    onCreateRoom: (displayName: string) => void;
    onJoinRoom: (roomCode: string, displayName: string) => void;
    onLeaveRoom: () => void;
    onSetPermissions: (allowGuestControls: boolean) => void;
    onSetListenAlong: (enabled: boolean) => void;
    onPlayQueueItem: (queueItemId: string) => void;
    onRemoveQueueItem: (queueItemId: string) => void;
    onMoveQueueItem: (queueItemId: string, toIndex: number) => void;
    onTogglePlayPause: () => void;
    onPrev: () => void;
    onNext: () => void;
    onStop: () => void;
    onAddCurrentTrack: () => void;
  }

  let {
    partyState,
    currentTrack,
    onCreateRoom,
    onJoinRoom,
    onLeaveRoom,
    onSetPermissions,
    onSetListenAlong,
    onPlayQueueItem,
    onRemoveQueueItem,
    onMoveQueueItem,
    onTogglePlayPause,
    onPrev,
    onNext,
    onStop,
    onAddCurrentTrack,
  }: Props = $props();

  let displayName = $state('Desktop');
  let joinCode = $state('');
  let copied = $state(false);

  const canControl = $derived(
    (partyState.isHost || partyState.allowGuestControls) && !partyState.isReconnecting,
  );
  const currentItem = $derived(
    partyState.queue.find((item) => item.queueItemId === partyState.currentQueueItemId) ?? null,
  );

  function sanitizeCodeInput(raw: string): string {
    return raw.toUpperCase().replace(/[^ABCDEFGHJKLMNPQRSTUVWXYZ23456789]/g, '').slice(0, 6);
  }

  async function copyRoomCode(): Promise<void> {
    if (!partyState.roomCode) return;
    try {
      await navigator.clipboard.writeText(partyState.roomCode);
      copied = true;
      setTimeout(() => (copied = false), 1800);
    } catch {
      copied = false;
    }
  }
</script>

<section class="party-view" aria-label={t('party.aria')}>
  <header class="party-header">
    <div>
      <p class="eyebrow">{t('party.eyebrow')}</p>
      <h1>Stave Party</h1>
    </div>
    {#if partyState.isConnected || partyState.isConnecting || partyState.isReconnecting}
      <button type="button" class="btn-outline" onclick={onLeaveRoom}>
        {t('party.leaveRoom')}
      </button>
    {/if}
  </header>

  {#if partyState.error}
    <div class="party-error" role="alert">{decodeRustMessage(partyState.error)}</div>
  {/if}

  {#if !partyState.isConnected && !partyState.isConnecting && !partyState.isReconnecting}
    <div class="lobby-grid">
      <div class="party-card">
        <h2>{t('party.createTitle')}</h2>
        <p class="muted">{t('party.createDesc')}</p>
        <label class="field-label" for="party-host-name">{t('party.displayNameLabel')}</label>
        <input
          id="party-host-name"
          type="text"
          class="party-input"
          maxlength="32"
          bind:value={displayName}
          placeholder={t('party.hostNamePlaceholder')}
        />
        <button
          type="button"
          class="btn-primary"
          onclick={() => onCreateRoom(displayName.trim() || 'Desktop')}
        >
          {t('party.createBtn')}
        </button>
      </div>

      <div class="party-card">
        <h2>{t('party.joinTitle')}</h2>
        <p class="muted">{t('party.joinDesc')}</p>
        <label class="field-label" for="party-join-code">{t('party.roomCodeInputLabel')}</label>
        <input
          id="party-join-code"
          type="text"
          class="party-input code-input"
          maxlength="6"
          value={joinCode}
          oninput={(e) => (joinCode = sanitizeCodeInput((e.currentTarget as HTMLInputElement).value))}
          placeholder="AB23CD"
        />
        <label class="field-label" for="party-guest-name">{t('party.guestNameLabel')}</label>
        <input
          id="party-guest-name"
          type="text"
          class="party-input"
          maxlength="32"
          bind:value={displayName}
          placeholder={t('party.guestPlaceholder')}
        />
        <button
          type="button"
          class="btn-primary"
          disabled={joinCode.length !== 6}
          onclick={() => onJoinRoom(joinCode, displayName.trim() || 'Desktop')}
        >
          {t('party.joinBtn')}
        </button>
      </div>
    </div>
  {:else}
    <div class="room-banner">
      <div class="room-code-block">
        <span class="eyebrow">{t('party.roomCodeEyebrow')}</span>
        <div class="room-code-row">
          <strong class="room-code">{partyState.roomCode || '------'}</strong>
          <button type="button" class="btn-chip" onclick={() => void copyRoomCode()}>
            {copied ? t('common.copied') : t('common.copy')}
          </button>
        </div>
      </div>

      <div class="room-badges">
        <span class="status-pill">{partyState.isHost ? t('party.roleHost') : t('party.roleGuest')}</span>
        {#if partyState.isConnecting || partyState.isReconnecting}
          <span class="status-pill subtle">
            {partyState.isReconnecting ? t('party.reconnecting') : t('party.connecting')}
          </span>
        {:else if !partyState.isHost && partyState.isClockSynced}
          <span class="status-pill subtle">
            NTP {partyState.ntpRttMs}ms · {partyState.ntpOffsetMs >= 0 ? '+' : ''}{partyState.ntpOffsetMs}ms
          </span>
        {:else}
          <span class="status-pill subtle">{t('party.connected')}</span>
        {/if}
      </div>

      <div class="room-toggles">
        {#if partyState.isHost}
          <label class="toggle-row">
            <input
              type="checkbox"
              checked={partyState.allowGuestControls}
              onchange={(e) => onSetPermissions((e.currentTarget as HTMLInputElement).checked)}
            />
            <span>{t('party.guestControls')}</span>
          </label>
        {:else}
          <label class="toggle-row">
            <input
              type="checkbox"
              checked={partyState.listenAlongEnabled}
              onchange={(e) => onSetListenAlong((e.currentTarget as HTMLInputElement).checked)}
            />
            <span>{t('party.listenAlong')}</span>
          </label>
        {/if}
      </div>
    </div>

    <div class="room-grid">
      <div class="party-card queue-card">
        <div class="card-head">
          <h2>{t('party.sharedQueueTitle', { count: partyState.queue.length })}</h2>
          {#if currentTrack && canControl}
            <button type="button" class="btn-chip" onclick={onAddCurrentTrack}>
              {t('party.addCurrentTrack')}
            </button>
          {/if}
        </div>

        {#if currentItem}
          <div class="now-bar">
            <div class="now-meta">
              <span class="eyebrow">{t('party.nowPlayingEyebrow')}</span>
              <strong>{currentItem.track.title}</strong>
              <span class="muted">{currentItem.track.artist} · {formatDuration(partyState.positionSeconds)}</span>
            </div>
            {#if canControl}
              <div class="transport-row">
                <button type="button" class="icon-btn" aria-label={t('nowPlaying.prevAria')} onclick={onPrev}>
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                    <path d="M6 5h2.2v14H6V5zm3.5 7 9.5 6V6l-9.5 6z" />
                  </svg>
                </button>
                <button type="button" class="btn-primary compact" onclick={onTogglePlayPause}>
                  {partyState.remoteIsPlaying ? t('common.pause') : t('common.play')}
                </button>
                <button type="button" class="icon-btn" aria-label={t('nowPlaying.nextAria')} onclick={onNext}>
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                    <path d="M15.8 5H18v14h-2.2V5zM5 6v12l9.5-6L5 6z" />
                  </svg>
                </button>
                <button type="button" class="icon-btn" aria-label={t('party.stopAria')} onclick={onStop}>
                  <svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                    <rect x="6" y="6" width="12" height="12" rx="1.5" />
                  </svg>
                </button>
              </div>
            {/if}
          </div>
        {/if}

        {#if partyState.queue.length === 0}
          <p class="muted empty-copy">{t('party.emptyQueue')}</p>
        {:else}
          <ul class="queue-list">
            {#each partyState.queue as item, idx (item.queueItemId)}
              <li class={['queue-row', item.queueItemId === partyState.currentQueueItemId && 'active']}>
                <button
                  type="button"
                  class="queue-main"
                  disabled={!canControl}
                  onclick={() => onPlayQueueItem(item.queueItemId)}
                >
                  <span class="queue-idx">{idx + 1}</span>
                  <span class="queue-text">
                    <strong>{item.track.title}</strong>
                    <span class="muted">{item.track.artist} · {t('party.addedBy', { name: item.addedByName })}</span>
                  </span>
                  <span class="queue-dur">{formatDuration(item.track.durationSeconds)}</span>
                </button>
                {#if canControl}
                  <div class="queue-actions">
                    <button
                      type="button"
                      class="icon-btn"
                      aria-label={t('queue.moveUp')}
                      disabled={idx === 0}
                      onclick={() => onMoveQueueItem(item.queueItemId, idx - 1)}
                    >
                      <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                        <path d="m18 15-6-6-6 6" />
                      </svg>
                    </button>
                    <button
                      type="button"
                      class="icon-btn"
                      aria-label={t('queue.moveDown')}
                      disabled={idx === partyState.queue.length - 1}
                      onclick={() => onMoveQueueItem(item.queueItemId, idx + 1)}
                    >
                      <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                        <path d="m6 9 6 6 6-6" />
                      </svg>
                    </button>
                    <button
                      type="button"
                      class="icon-btn danger"
                      aria-label={t('queue.removeFromQueue')}
                      onclick={() => onRemoveQueueItem(item.queueItemId)}
                    >
                      <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">
                        <path d="M18 6 6 18M6 6l12 12" />
                      </svg>
                    </button>
                  </div>
                {/if}
              </li>
            {/each}
          </ul>
        {/if}
      </div>

      <aside class="party-card participants-card" aria-label={t('party.participantsAria')}>
        <h2>{t('party.participantsTitle', { count: partyState.participants.length })}</h2>
        <ul class="participant-list">
          {#each partyState.participants as person (person.id)}
            <li class="participant-row">
              <span class="avatar-dot" aria-hidden="true">{person.name.slice(0, 1).toUpperCase()}</span>
              <span class="participant-name">{person.name}</span>
              {#if person.isHost}
                <span class="status-pill">{t('party.roleHost')}</span>
              {/if}
            </li>
          {/each}
        </ul>
        {#if !partyState.isHost && !partyState.allowGuestControls}
          <p class="muted hint-copy">{t('party.hostOnlyHint')}</p>
        {/if}
      </aside>
    </div>
  {/if}
</section>

<style>
  .party-view {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-5);
    padding: var(--stave-space-6);
    overflow-y: auto;
    min-block-size: 0;
    min-inline-size: 0;
  }

  .party-view > :global(*) {
    max-inline-size: 1440px;
    inline-size: 100%;
    margin-inline: auto;
  }

  .party-header {
    display: flex;
    align-items: flex-end;
    justify-content: space-between;
    gap: var(--stave-space-4);
  }

  .party-header h1 {
    margin: 4px 0 0;
    font-size: var(--stave-text-2xl);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .eyebrow {
    margin: 0;
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--stave-text-tertiary);
  }

  .party-error {
    padding: var(--stave-space-3) var(--stave-space-4);
    border-radius: 10px;
    border: 1px solid var(--stave-destructive);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-primary);
    font-size: var(--stave-text-base);
  }

  .lobby-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(280px, 100%), 1fr));
    gap: var(--stave-space-4);
  }

  .party-card {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
    padding: var(--stave-space-5);
    border-radius: 14px;
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface);
  }

  .party-card h2 {
    margin: 0;
    font-size: var(--stave-text-lg);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .muted {
    margin: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-secondary);
    line-height: 1.45;
  }

  .field-label {
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-secondary);
  }

  .party-input {
    inline-size: 100%;
    padding: 10px 12px;
    border-radius: var(--stave-radius-mini-thumb);
    border: 0.5px solid var(--stave-control-border);
    background-color: var(--stave-bg);
    color: var(--stave-text-hero);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-md);
  }

  .code-input {
    font-family: ui-monospace, 'Cascadia Mono', 'SFMono-Regular', Menlo, monospace;
    font-size: var(--stave-text-xl);
    letter-spacing: 0.25em;
    text-transform: uppercase;
  }

  .btn-primary {
    padding: 10px 16px;
    border: 0;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    font-size: var(--stave-text-base);
    font-weight: 700;
    cursor: pointer;
    transition: opacity var(--stave-dur-fast) ease-out, transform var(--stave-dur-fast) ease-out;
  }

  .btn-primary:hover:not(:disabled) {
    opacity: 0.9;
  }

  .btn-primary:disabled {
    background-color: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .btn-primary.compact {
    padding: 6px 14px;
  }

  .btn-outline,
  .btn-chip {
    padding: 8px 14px;
    border-radius: var(--stave-radius-pill);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-elevated);
    color: var(--stave-text-hero);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
    transition: background-color var(--stave-dur-fast) ease-out, color var(--stave-dur-fast) ease-out;
  }

  .btn-outline:hover,
  .btn-chip:hover {
    background-color: var(--stave-surface);
  }

  .btn-chip {
    padding: 4px 10px;
  }

  .room-banner {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-4);
    padding: var(--stave-space-4) var(--stave-space-5);
    border-radius: 14px;
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: var(--stave-surface-elevated);
  }

  .room-code-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    margin-block-start: 4px;
  }

  .room-code {
    font-family: ui-monospace, 'Cascadia Mono', 'SFMono-Regular', Menlo, monospace;
    font-size: var(--stave-text-2xl);
    letter-spacing: 0.2em;
    color: var(--stave-text-hero);
  }

  .room-badges {
    display: flex;
    flex-wrap: wrap;
    gap: var(--stave-space-2);
  }

  .status-pill {
    padding: 3px 9px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    font-size: var(--stave-text-xs);
    font-weight: 700;
    letter-spacing: 0.04em;
  }

  .status-pill.subtle {
    background-color: var(--stave-surface);
    color: var(--stave-text-secondary);
    border: 0.5px solid var(--stave-hairline-strong);
  }

  .toggle-row {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-2);
    font-size: var(--stave-text-base);
    font-weight: 600;
    color: var(--stave-text-primary);
    cursor: pointer;
  }

  .room-grid {
    display: grid;
    grid-template-columns: minmax(0, 1fr) 260px;
    gap: var(--stave-space-4);
  }

  @container view (max-width: 660px) {
    .room-grid {
      grid-template-columns: minmax(0, 1fr);
    }
  }

  .card-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-2);
  }

  .now-bar {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    padding: var(--stave-space-3) var(--stave-space-4);
    border-radius: 10px;
    background-color: var(--stave-bg);
    border: 0.5px solid var(--stave-hairline);
  }

  .now-meta {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
    min-inline-size: 0;
  }

  .now-meta strong {
    font-size: var(--stave-text-md);
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .transport-row,
  .queue-actions {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
  }

  .queue-list,
  .participant-list {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .queue-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    padding: 4px 6px;
    border-radius: var(--stave-radius-mini-thumb);
    border: 0.5px solid transparent;
    content-visibility: auto;
    contain-intrinsic-size: auto 56px;
  }

  .queue-row.active {
    background-color: var(--stave-surface-elevated);
    border-color: var(--stave-hairline-strong);
  }

  .queue-main {
    display: flex;
    align-items: center;
    gap: var(--stave-space-3);
    flex: 1;
    min-inline-size: 0;
    padding: 6px;
    border: 0;
    background: transparent;
    color: var(--stave-text-primary);
    text-align: start;
    cursor: pointer;
    font-family: var(--stave-font-sans);
  }

  .queue-idx,
  .queue-dur {
    font-size: var(--stave-text-sm);
    font-variant-numeric: tabular-nums;
    color: var(--stave-text-tertiary);
    flex-shrink: 0;
  }

  .queue-text {
    display: flex;
    flex-direction: column;
    flex: 1;
    min-inline-size: 0;
  }

  .queue-text strong {
    font-size: var(--stave-text-base);
    color: var(--stave-text-hero);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .icon-btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    inline-size: 32px;
    block-size: 32px;
    padding: 0;
    border-radius: var(--stave-radius-mini-thumb);
    border: 0.5px solid var(--stave-hairline-strong);
    background-color: transparent;
    color: var(--stave-text-primary);
    cursor: pointer;
    transition: background-color var(--stave-dur-fast) ease-out, color var(--stave-dur-fast) ease-out, border-color var(--stave-dur-fast) ease-out;
  }

  .icon-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
  }

  .icon-btn:disabled {
    color: var(--stave-disabled-fg);
    border-color: var(--stave-hairline);
    cursor: not-allowed;
  }

  .icon-btn.danger:hover:not(:disabled) {
    border-color: var(--stave-destructive);
    color: var(--stave-destructive);
  }

  @media (prefers-reduced-motion: reduce) {
    .btn-primary,
    .btn-outline,
    .btn-chip,
    .icon-btn {
      transition: none;
    }
  }

  .participant-row {
    display: flex;
    align-items: center;
    gap: var(--stave-space-2);
    padding: 6px 0;
  }

  .avatar-dot {
    inline-size: 28px;
    block-size: 28px;
    border-radius: var(--stave-radius-pill);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    background-color: var(--stave-surface-elevated);
    border: 0.5px solid var(--stave-hairline-strong);
    color: var(--stave-text-hero);
    font-size: var(--stave-text-sm);
    font-weight: 700;
  }

  .participant-name {
    flex: 1;
    min-inline-size: 0;
    font-size: var(--stave-text-base);
    color: var(--stave-text-primary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .empty-copy,
  .hint-copy {
    padding-block: var(--stave-space-2);
  }
</style>
