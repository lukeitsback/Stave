<script lang="ts">
  import { tick } from 'svelte';
  import { decodeRustMessage } from '../lib/i18n/decodeRustMessage';
  import { fmtDecimal, t, type LocalePreference } from '../lib/i18n/index.svelte';
  import {
    animateDialogClose,
    animateDialogOpen,
    cancelDialogAnimation,
    prefersReducedMotion,
  } from '../lib/motion';
  import type { ThemePreference } from '../lib/theme';
  import type {
    AudioQuality,
    BackupImportMode,
    BackupImportSummary,
    DesktopUpdateInfo,
    DesktopUpdateProgress,
    DesktopYouTubeAuthStatus,
    GpuCompositingSettingStatus,
    PlaylistImportSummary,
    ProxyDiagnosticsSnapshot,
  } from '../lib/types';

  interface Props {
    open: boolean;
    initialSection?: 'updates' | null;
    theme: ThemePreference;
    language: LocalePreference;
    loudnessEnabled: boolean;
    loudnessDb: number | null;
    recommendedGainDb: number;
    audioQuality: string;
    autoplayEnabled: boolean;
    closeToTray: boolean;
    discordRpcEnabled?: boolean;
    gpuCompositingStatus?: GpuCompositingSettingStatus | null;
    youtubeAuthStatus?: DesktopYouTubeAuthStatus | null;
    updateInfo?: DesktopUpdateInfo | null;
    updateChecking?: boolean;
    updateInstalling?: boolean;
    updateProgress?: DesktopUpdateProgress | null;
    updateCheckError?: string | null;
    updateInstallError?: string | null;
    updateInstallStatus?: string | null;
    localFolderCount: number;
    localTrackCount: number;
    localScanning: boolean;
    downloadedCount?: number;
    downloadedBytes?: number;
    onClearAllDownloads?: () => void;
    backupBusy: boolean;
    backupStatus: string | null;
    backupError: string | null;
    lastBackupSummary: BackupImportSummary | null;
    importingPlaylist: boolean;
    playlistImportSummary: PlaylistImportSummary | null;
    playlistImportError: string | null;
    diagnostics: ProxyDiagnosticsSnapshot | null;
    diagnosticsLoading: boolean;
    diagnosticsError: string | null;
    recoveryStatus: string | null;
    recoveryTesting: boolean;
    canTestRecovery: boolean;
    e2eEnabled: boolean;
    onClose: () => void;
    onThemeChange: (pref: ThemePreference) => void;
    onLanguageChange: (pref: LocalePreference) => void;
    onLoudnessChange: (enabled: boolean) => void;
    onAudioQualityChange: (quality: AudioQuality) => void;
    onAutoplayChange: (enabled: boolean) => void;
    onCloseToTrayChange: (enabled: boolean) => void;
    onDiscordRpcChange?: (enabled: boolean) => void;
    onGpuCompositingChange?: (disable: boolean) => void;
    onSaveYouTubeAuth?: (cookie: string, sapisid: string, authUser: string) => Promise<void>;
    onClearYouTubeAuth?: () => Promise<void>;
    onCheckUpdate?: () => void;
    onInstallUpdate?: () => void;
    onManageLocalFolders: () => void;
    onRescanLocalFolders: () => void;
    onExportBackup: () => void;
    onImportBackup: (mode: BackupImportMode) => void;
    onImportPlaylistFile: () => void;
    onOpenUrlImport?: () => void;
    onRefreshDiagnostics: () => void;
    onTrigger403Test: () => void;
  }

  let {
    open,
    initialSection = null,
    theme,
    language,
    loudnessEnabled,
    loudnessDb,
    recommendedGainDb,
    audioQuality,
    autoplayEnabled,
    closeToTray,
    discordRpcEnabled = false,
    gpuCompositingStatus = null,
    youtubeAuthStatus = null,
    updateInfo = null,
    updateChecking = false,
    updateInstalling = false,
    updateProgress = null,
    updateCheckError = null,
    updateInstallError = null,
    updateInstallStatus = null,
    localFolderCount,
    localTrackCount,
    localScanning,
    downloadedCount = 0,
    downloadedBytes = 0,
    onClearAllDownloads,
    backupBusy,
    backupStatus,
    backupError,
    lastBackupSummary,
    importingPlaylist,
    playlistImportSummary,
    playlistImportError,
    diagnostics,
    diagnosticsLoading,
    diagnosticsError,
    recoveryStatus,
    recoveryTesting,
    canTestRecovery,
    e2eEnabled,
    onClose,
    onThemeChange,
    onLanguageChange,
    onLoudnessChange,
    onAudioQualityChange,
    onAutoplayChange,
    onCloseToTrayChange,
    onDiscordRpcChange,
    onGpuCompositingChange,
    onSaveYouTubeAuth,
    onClearYouTubeAuth,
    onCheckUpdate,
    onInstallUpdate,
    onManageLocalFolders,
    onRescanLocalFolders,
    onExportBackup,
    onImportBackup,
    onImportPlaylistFile,
    onOpenUrlImport,
    onRefreshDiagnostics,
    onTrigger403Test,
  }: Props = $props();

  const E2E_ENABLED =
    import.meta.env.DEV || import.meta.env.VITE_STAVE_E2E === '1';

  let dialogEl: HTMLDialogElement | undefined = $state();
  let headingEl: HTMLHeadingElement | undefined = $state();
  let confirmDialogEl: HTMLDialogElement | undefined = $state();
  let confirmCancelBtnEl: HTMLButtonElement | undefined = $state();
  let clearDownloadsDialogEl: HTMLDialogElement | undefined = $state();
  let clearDownloadsCancelBtnEl: HTMLButtonElement | undefined = $state();
  let updatesSectionEl: HTMLElement | undefined = $state();
  let previouslyFocusedEl: HTMLElement | null = null;
  let pointerDownOutside = false;
  let confirmPointerOutside = false;
  let clearDownloadsPointerOutside = false;
  let confirmReplaceOpen = $state(false);
  let confirmClearDownloadsOpen = $state(false);
  let ytCookieInput = $state('');
  let ytSapisidInput = $state('');
  let ytAuthUserInput = $state('0');
  let ytAuthBusy = $state(false);
  let ytAuthError: string | null = $state(null);
  let backupMode: BackupImportMode = $state('merge');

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

  const themeOptions = $derived<ReadonlyArray<{ value: ThemePreference; label: string }>>([
    { value: 'system', label: t('settings.theme.system') },
    { value: 'dark', label: t('settings.theme.dark') },
    { value: 'light', label: t('settings.theme.light') },
  ]);

  const languageOptions = $derived<ReadonlyArray<{ value: LocalePreference; label: string }>>([
    { value: 'system', label: t('settings.language.system') },
    { value: 'it', label: 'Italiano' },
    { value: 'en', label: 'English' },
  ]);

  const qualityOptions = $derived<ReadonlyArray<{ value: AudioQuality; label: string }>>([
    { value: 'auto', label: t('settings.quality.auto') },
    { value: 'high', label: t('settings.quality.high') },
    { value: 'medium', label: t('settings.quality.medium') },
  ]);

  const canInstallInApp = $derived(
    Boolean(
      updateInfo?.updateAvailable &&
        updateInfo.downloadUrl &&
        updateInfo.expectedSha256 &&
        onInstallUpdate,
    ),
  );

  const releaseLinkUrl = $derived.by(() => {
    const raw =
      updateInfo?.releaseUrl?.trim() || updateInfo?.downloadUrl?.trim() || '';
    return /^https?:\/\//i.test(raw) ? raw : null;
  });

  const updateProgressPercent = $derived.by(() => {
    if (!updateInstalling) return null;
    if (
      updateProgress?.phase === 'verifying' ||
      updateProgress?.phase === 'launching'
    ) {
      return 100;
    }
    const pct = updateProgress?.percent;
    return pct != null && Number.isFinite(pct)
      ? Math.max(0, Math.min(100, Math.round(pct)))
      : null;
  });

  const updateProgressText = $derived.by(() => {
    if (!updateInstalling) return '';
    if (updateProgress?.phase === 'verifying') {
      return t('settings.updates.verifying');
    }
    if (updateProgress?.phase === 'launching') {
      return t('settings.updates.launching');
    }
    if (updateProgressPercent != null) {
      return t('settings.updates.downloadingPct', { pct: updateProgressPercent });
    }
    return t('settings.updates.downloading');
  });

  const updatePhaseAnnouncement = $derived.by(() => {
    if (!updateInstalling) return '';
    if (updateProgress?.phase === 'verifying') {
      return t('settings.updates.verifying');
    }
    if (updateProgress?.phase === 'launching') {
      return t('settings.updates.launching');
    }
    return t('settings.updates.downloading');
  });

  $effect(() => {
    const el = dialogEl;
    if (!el) return;
    if (open) {
      if (!el.open) {
        previouslyFocusedEl = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        el.showModal();
      }
      animateDialogOpen(el, 'modal');
      if (initialSection === 'updates') {
        void tick().then(() => {
          updatesSectionEl?.scrollIntoView({
            behavior: prefersReducedMotion() ? 'auto' : 'smooth',
            block: 'start',
          });
          updatesSectionEl?.focus({ preventScroll: true });
        });
      } else {
        void tick().then(() => {
          const checkedTheme = el.querySelector<HTMLButtonElement>(
            '[data-theme-radiogroup] [role="radio"][aria-checked="true"]',
          );
          if (checkedTheme) checkedTheme.focus();
          else headingEl?.focus();
        });
      }
    } else if (el.open) {
      cancelDialogAnimation(el);
      el.close();
    }
  });

  $effect(() => {
    const el = confirmDialogEl;
    if (!el) return;
    if (confirmReplaceOpen) {
      if (!el.open) {
        el.showModal();
        void tick().then(() => confirmCancelBtnEl?.focus());
      }
      animateDialogOpen(el, 'modal');
    } else if (el.open) {
      cancelDialogAnimation(el);
      el.close();
    }
  });

  $effect(() => {
    const el = clearDownloadsDialogEl;
    if (!el) return;
    if (confirmClearDownloadsOpen) {
      if (!el.open) {
        el.showModal();
        void tick().then(() => clearDownloadsCancelBtnEl?.focus());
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

  function requestConfirmClose(): void {
    const el = confirmDialogEl;
    if (!el || !el.open) {
      if (confirmReplaceOpen) confirmReplaceOpen = false;
      return;
    }
    animateDialogClose(el, 'modal', () => {
      if (el.open) el.close();
      else if (confirmReplaceOpen) confirmReplaceOpen = false;
    });
  }

  function handleConfirmPointerDown(event: PointerEvent): void {
    const el = confirmDialogEl;
    if (!el) return;
    if (event.target !== el) {
      confirmPointerOutside = false;
      return;
    }
    confirmPointerOutside = !isPointInsideRect(
      el.getBoundingClientRect(),
      event.clientX,
      event.clientY,
    );
  }

  function handleConfirmPointerUp(event: PointerEvent): void {
    const el = confirmDialogEl;
    if (!el) return;
    if (
      confirmPointerOutside &&
      event.target === el &&
      !isPointInsideRect(el.getBoundingClientRect(), event.clientX, event.clientY)
    ) {
      requestConfirmClose();
    }
    confirmPointerOutside = false;
  }

  function handleConfirmCancel(event: Event): void {
    event.preventDefault();
    requestConfirmClose();
  }

  function handleDialogClose(): void {
    if (dialogEl) cancelDialogAnimation(dialogEl);
    if (confirmReplaceOpen) {
      confirmReplaceOpen = false;
    }
    if (confirmClearDownloadsOpen) {
      confirmClearDownloadsOpen = false;
    }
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

  function requestClearDownloadsClose(): void {
    const el = clearDownloadsDialogEl;
    if (!el || !el.open) {
      if (confirmClearDownloadsOpen) confirmClearDownloadsOpen = false;
      return;
    }
    animateDialogClose(el, 'modal', () => {
      if (el.open) el.close();
      else if (confirmClearDownloadsOpen) confirmClearDownloadsOpen = false;
    });
  }

  function handleClearDownloadsPointerDown(event: PointerEvent): void {
    const el = clearDownloadsDialogEl;
    if (!el) return;
    if (event.target !== el) {
      clearDownloadsPointerOutside = false;
      return;
    }
    clearDownloadsPointerOutside = !isPointInsideRect(
      el.getBoundingClientRect(),
      event.clientX,
      event.clientY,
    );
  }

  function handleClearDownloadsPointerUp(event: PointerEvent): void {
    const el = clearDownloadsDialogEl;
    if (!el) return;
    if (
      clearDownloadsPointerOutside &&
      event.target === el &&
      !isPointInsideRect(el.getBoundingClientRect(), event.clientX, event.clientY)
    ) {
      requestClearDownloadsClose();
    }
    clearDownloadsPointerOutside = false;
  }

  function handleClearDownloadsCancel(event: Event): void {
    event.preventDefault();
    requestClearDownloadsClose();
  }

  function confirmClearAllDownloads(): void {
    requestClearDownloadsClose();
    onClearAllDownloads?.();
  }

  function handleRadioGroupKeyDown<T extends string>(
    event: KeyboardEvent,
    options: ReadonlyArray<{ value: T }>,
    current: T,
    onSelect: (next: T) => void,
  ): void {
    const idx = options.findIndex((o) => o.value === current);
    let target = -1;
    if (event.key === 'ArrowRight' || event.key === 'ArrowDown') {
      target = (idx + 1) % options.length;
    } else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') {
      target = (idx - 1 + options.length) % options.length;
    } else if (event.key === 'Home') {
      target = 0;
    } else if (event.key === 'End') {
      target = options.length - 1;
    }
    if (target < 0) return;
    event.preventDefault();
    onSelect(options[target].value);
    const group = (event.currentTarget as HTMLElement).closest('[role="radiogroup"]');
    const radios = group?.querySelectorAll<HTMLButtonElement>('[role="radio"]');
    radios?.[target]?.focus();
  }

  function closeAndRun(action: () => void): void {
    const el = dialogEl;
    if (el && el.open) {
      cancelDialogAnimation(el);
      el.close();
    }
    if (open) onClose();
    void tick().then(action);
  }

  function handleImportClick(): void {
    if (backupMode === 'replaceAll') {
      confirmReplaceOpen = true;
    } else {
      onImportBackup('merge');
    }
  }

  function confirmReplaceBackup(): void {
    confirmReplaceOpen = false;
    onImportBackup('replaceAll');
  }

  function formatGain(val: number): string {
    const safe = Number.isFinite(val) ? val : 0;
    return `${safe > 0 ? '+' : ''}${fmtDecimal(safe, 1)} dB`;
  }
</script>

<dialog
  bind:this={dialogEl}
  class="stave-dialog"
  aria-labelledby="settings-dialog-title"
  oncancel={handleCancel}
  onclose={handleDialogClose}
  onpointerdown={handlePointerDown}
  onpointerup={handlePointerUp}
>
  <div class="dialog-inner">
    <header class="dialog-header">
      <h2 bind:this={headingEl} id="settings-dialog-title" class="dialog-title" tabindex="-1">{t('settings.title')}</h2>
      <button
        type="button"
        class="icon-btn"
        onclick={requestClose}
        aria-label={t('settings.closeAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>

    <section class="settings-section">
      <h3 class="section-title">{t('settings.appearance.title')}</h3>
      <div class="row-between">
        <p id="settings-theme-label" class="row-label">{t('settings.theme.label')}</p>
        <div
          class="segmented"
          role="radiogroup"
          data-theme-radiogroup
          aria-labelledby="settings-theme-label"
        >
          {#each themeOptions as opt (opt.value)}
            <button
              type="button"
              role="radio"
              tabindex={theme === opt.value ? 0 : -1}
              class={['seg-btn', theme === opt.value && 'active']}
              aria-checked={theme === opt.value}
              onclick={() => onThemeChange(opt.value)}
              onkeydown={(e) => handleRadioGroupKeyDown(e, themeOptions, theme, onThemeChange)}
            >
              {opt.label}
            </button>
          {/each}
        </div>
      </div>

      <div class="row-between">
        <div>
          <p id="settings-language-label" class="row-label">{t('settings.language.label')}</p>
          <p class="section-sub">{t('settings.language.hint')}</p>
        </div>
        <div class="segmented" role="radiogroup" aria-labelledby="settings-language-label">
          {#each languageOptions as opt (opt.value)}
            <button
              type="button"
              role="radio"
              tabindex={language === opt.value ? 0 : -1}
              class={['seg-btn', language === opt.value && 'active']}
              aria-checked={language === opt.value}
              onclick={() => onLanguageChange(opt.value)}
              onkeydown={(e) => handleRadioGroupKeyDown(e, languageOptions, language, onLanguageChange)}
            >
              {opt.label}
            </button>
          {/each}
        </div>
      </div>
    </section>

    <section class="settings-section">
      <h3 class="section-title">{t('settings.audio.title')}</h3>
      <div class="row-between">
        <div>
          <label for="settings-loudness-toggle" id="settings-loudness-label" class="row-label">{t('settings.loudness.label')}</label>
          <p id="settings-loudness-desc" class="section-sub">
            {#if loudnessDb !== null && Number.isFinite(loudnessDb)}
              {t('settings.loudness.activeLabel')} <span class="num">{fmtDecimal(loudnessDb, 1)} dB</span> · {t('settings.loudness.appliedGainLabel')}
              <span class="num">{loudnessEnabled ? formatGain(recommendedGainDb) : `${fmtDecimal(0, 1)} dB`}</span>
            {:else}
              {t('settings.loudness.noData')}
            {/if}
          </p>
        </div>
        <label class="toggle-label">
          <input
            id="settings-loudness-toggle"
            type="checkbox"
            checked={loudnessEnabled}
            aria-labelledby="settings-loudness-label"
            aria-describedby="settings-loudness-desc"
            onchange={(e) =>
              onLoudnessChange((e.currentTarget as HTMLInputElement).checked)}
          />
          <span aria-hidden="true">{loudnessEnabled ? t('settings.loudness.on') : t('settings.loudness.off')}</span>
        </label>
      </div>

      <div class="row-between">
        <div>
          <p id="settings-quality-label" class="row-label">{t('settings.quality.label')}</p>
          <p class="section-sub">{t('settings.quality.sub')}</p>
        </div>
        <div class="segmented" role="radiogroup" aria-labelledby="settings-quality-label">
          {#each qualityOptions as opt (opt.value)}
            <button
              type="button"
              role="radio"
              tabindex={audioQuality === opt.value ? 0 : -1}
              class={['seg-btn', audioQuality === opt.value && 'active']}
              aria-checked={audioQuality === opt.value}
              onclick={() => onAudioQualityChange(opt.value)}
              onkeydown={(e) => handleRadioGroupKeyDown(e, qualityOptions, audioQuality as AudioQuality, onAudioQualityChange)}
            >
              {opt.label}
            </button>
          {/each}
        </div>
      </div>

      <div class="row-between">
        <div>
          <label for="settings-autoplay-toggle" id="settings-autoplay-label" class="row-label">{t('settings.autoplay.label')}</label>
          <p id="settings-autoplay-desc" class="section-sub">{t('settings.autoplay.sub')}</p>
        </div>
        <label class="toggle-label">
          <input
            id="settings-autoplay-toggle"
            type="checkbox"
            checked={autoplayEnabled}
            aria-labelledby="settings-autoplay-label"
            aria-describedby="settings-autoplay-desc"
            onchange={(e) =>
              onAutoplayChange((e.currentTarget as HTMLInputElement).checked)}
          />
          <span aria-hidden="true">{autoplayEnabled ? t('settings.toggle.on') : t('settings.toggle.off')}</span>
        </label>
      </div>
    </section>

    <section class="settings-section">
      <h3 class="section-title">{t('settings.window.title')}</h3>
      <div class="row-between">
        <div>
          <label for="settings-tray-toggle" id="settings-tray-label" class="row-label">{t('settings.closeToTray.label')}</label>
          <p id="settings-tray-desc" class="section-sub">{t('settings.closeToTray.sub')}</p>
        </div>
        <label class="toggle-label">
          <input
            id="settings-tray-toggle"
            type="checkbox"
            checked={closeToTray}
            aria-labelledby="settings-tray-label"
            aria-describedby="settings-tray-desc"
            onchange={(e) =>
              onCloseToTrayChange((e.currentTarget as HTMLInputElement).checked)}
          />
          <span aria-hidden="true">{closeToTray ? t('settings.toggle.on') : t('settings.toggle.off')}</span>
        </label>
      </div>
      {#if onDiscordRpcChange}
        <div class="row-between" style="margin-block-start: 12px;">
          <div>
            <label for="settings-discord-toggle" id="settings-discord-label" class="row-label">{t('settings.discord.label')}</label>
            <p id="settings-discord-desc" class="section-sub">{t('settings.discord.sub')}</p>
          </div>
          <label class="toggle-label">
            <input
              id="settings-discord-toggle"
              type="checkbox"
              checked={discordRpcEnabled}
              aria-labelledby="settings-discord-label"
              aria-describedby="settings-discord-desc"
              onchange={(e) =>
                onDiscordRpcChange((e.currentTarget as HTMLInputElement).checked)}
            />
            <span aria-hidden="true">{discordRpcEnabled ? t('settings.toggle.on') : t('settings.toggle.off')}</span>
          </label>
        </div>
      {/if}
      {#if onGpuCompositingChange && gpuCompositingStatus}
        <div class="row-between" style="margin-block-start: 12px;">
          <div>
            <label for="settings-gpu-toggle" id="settings-gpu-label" class="row-label">{t('settings.gpu.label')}</label>
            <p id="settings-gpu-desc" class="section-sub">
              {#if gpuCompositingStatus.restartRequired}
                {t('settings.gpu.restartSub', { state: gpuCompositingStatus.activeThisSession ? t('settings.gpu.stateDisabled') : t('settings.gpu.stateEnabled') })}
              {:else}
                {t('settings.gpu.defaultSub', { state: gpuCompositingStatus.activeThisSession ? t('settings.gpu.stateDisabled') : t('settings.gpu.stateEnabled') })}
              {/if}
            </p>
          </div>
          <label class="toggle-label">
            <input
              id="settings-gpu-toggle"
              type="checkbox"
              checked={gpuCompositingStatus.disableGpuCompositing}
              aria-labelledby="settings-gpu-label"
              aria-describedby="settings-gpu-desc"
              onchange={(e) =>
                onGpuCompositingChange((e.currentTarget as HTMLInputElement).checked)}
            />
            <span aria-hidden="true">{gpuCompositingStatus.disableGpuCompositing ? t('settings.toggle.on') : t('settings.toggle.off')}</span>
          </label>
        </div>
      {/if}
    </section>

    {#if onSaveYouTubeAuth && onClearYouTubeAuth}
      <section class="settings-section">
        <div class="row-between">
          <div>
            <h3 class="section-title">{t('settings.youtube.title')}</h3>
            <p class="section-sub">
              {#if youtubeAuthStatus?.isAuthenticated}
                {t('settings.youtube.connectedSub', { authUser: youtubeAuthStatus.authUser, backend: youtubeAuthStatus.storageBackend })}
              {:else}
                {t('settings.youtube.disconnectedSub')}
              {/if}
            </p>
          </div>
          {#if youtubeAuthStatus?.isAuthenticated}
            <button
              type="button"
              class="secondary-btn"
              disabled={ytAuthBusy}
              onclick={() => {
                ytAuthBusy = true;
                ytAuthError = null;
                void onClearYouTubeAuth()
                  .catch((err) => (ytAuthError = err instanceof Error ? err.message : String(err)))
                  .finally(() => (ytAuthBusy = false));
              }}
            >
              {t('settings.youtube.disconnect')}
            </button>
          {/if}
        </div>
        <div style="display: flex; flex-direction: column; gap: 8px; margin-block-start: 10px;">
          <label class="visually-hidden" for="settings-yt-cookie">{t('settings.youtube.cookieLabel')}</label>
          <input
            id="settings-yt-cookie"
            type="password"
            autocomplete="off"
            class="filter-input"
            placeholder={t('settings.youtube.cookiePlaceholder')}
            bind:value={ytCookieInput}
          />
          <div style="display: flex; gap: 8px;">
            <label class="visually-hidden" for="settings-yt-sapisid">{t('settings.youtube.sapisidLabel')}</label>
            <input
              id="settings-yt-sapisid"
              type="password"
              autocomplete="off"
              class="filter-input"
              placeholder={t('settings.youtube.sapisidPlaceholder')}
              bind:value={ytSapisidInput}
            />
            <label class="visually-hidden" for="settings-yt-authuser">{t('settings.youtube.authUserAria')}</label>
            <input
              id="settings-yt-authuser"
              type="text"
              class="filter-input"
              style="max-inline-size: 90px;"
              placeholder="0"
              bind:value={ytAuthUserInput}
            />
          </div>
          {#if ytAuthError}
            <p class="error-note" role="alert">{ytAuthError}</p>
          {/if}
          <div>
            <button
              type="button"
              class="secondary-btn"
              disabled={ytAuthBusy || !ytCookieInput.trim()}
              onclick={() => {
                ytAuthBusy = true;
                ytAuthError = null;
                const c = ytCookieInput;
                const s = ytSapisidInput;
                const u = ytAuthUserInput;
                void onSaveYouTubeAuth(c, s, u)
                  .then(() => {
                    ytCookieInput = '';
                    ytSapisidInput = '';
                  })
                  .catch((err) => (ytAuthError = err instanceof Error ? err.message : String(err)))
                  .finally(() => (ytAuthBusy = false));
              }}
            >
              {ytAuthBusy ? t('settings.youtube.saving') : t('settings.youtube.saveBtn')}
            </button>
          </div>
        </div>
      </section>
    {/if}

    {#if onCheckUpdate}
      <section
        id="settings-updates-section"
        bind:this={updatesSectionEl}
        class="settings-section"
        tabindex="-1"
      >
        <div class="row-between">
          <div>
            <h3 class="section-title">{t('settings.updates.title')}</h3>
            <p class="section-sub">
              {#if !updateInfo}
                {t('settings.updates.defaultSub')}
              {:else if !updateInfo.configured}
                {t('settings.updates.unconfiguredSub', { version: updateInfo.currentVersion })}
              {:else if updateInfo.error}
                {decodeRustMessage(updateInfo.error)}
              {:else if updateInfo.updateAvailable}
                {t('settings.updates.availableSub', { latest: updateInfo.latestVersion ?? '', current: updateInfo.currentVersion })}
              {:else}
                {t('settings.updates.upToDateSub', { version: updateInfo.currentVersion })}
              {/if}
            </p>
          </div>
          <div class="diag-actions">
            <button
              type="button"
              class="secondary-btn"
              aria-disabled={updateChecking || updateInstalling}
              aria-busy={updateChecking}
              onclick={() => {
                if (updateChecking || updateInstalling) return;
                onCheckUpdate();
              }}
            >
              {updateChecking ? t('settings.updates.checking') : t('settings.updates.checkBtn')}
            </button>
            {#if canInstallInApp && onInstallUpdate}
              <button
                type="button"
                class="primary-btn"
                disabled={updateInstalling || updateChecking}
                onclick={onInstallUpdate}
              >
                {updateInstalling ? t('settings.updates.installingShort') : t('settings.updates.installBtn')}
              </button>
            {:else if updateInfo?.updateAvailable && releaseLinkUrl}
              <a
                href={releaseLinkUrl}
                target="_blank"
                rel="noopener noreferrer"
                class="primary-btn release-link"
              >
                {t('settings.updates.openReleaseBtn')}
              </a>
            {/if}
          </div>
        </div>
        {#if updateInfo?.updateAvailable && !canInstallInApp && releaseLinkUrl && !updateInstalling}
          <p class="section-sub">{t('settings.updates.manualDownloadHint')}</p>
        {/if}
        {#if updateInstalling}
          <div class="update-progress-wrap">
            <div
              class="update-progress-track"
              role="progressbar"
              aria-label={t('settings.updates.progressAria')}
              aria-valuemin={0}
              aria-valuemax={100}
              aria-valuenow={updateProgressPercent ?? undefined}
              aria-valuetext={updateProgressText}
            >
              <div
                class="update-progress-fill"
                style:transform="scaleX({Math.max(0, Math.min(100, updateProgressPercent ?? 0)) / 100})"
              ></div>
            </div>
            <p class="status-note num">{updateProgressText}</p>
            <p class="visually-hidden" role="status" aria-live="polite">{updatePhaseAnnouncement}</p>
          </div>
        {/if}
        {#if updateInstallStatus}
          <p class="status-note" role="status" aria-live="polite">{updateInstallStatus}</p>
        {/if}
        {#if updateCheckError}
          <p class="error-note" role="alert">{decodeRustMessage(updateCheckError)}</p>
        {/if}
        {#if updateInstallError}
          <div class="update-error-row">
            <p class="error-note" role="alert">{decodeRustMessage(updateInstallError)}</p>
            {#if releaseLinkUrl}
              <a
                href={releaseLinkUrl}
                target="_blank"
                rel="noopener noreferrer"
                class="secondary-btn release-link"
              >
                {t('settings.updates.openReleaseBtn')}
              </a>
            {/if}
          </div>
        {/if}
        {#if updateInfo?.updateAvailable && updateInfo.expectedSha256 && !updateInstalling}
          <p class="section-sub num">
            {#if updateInfo.assetSize}
              {t('settings.updates.verifiedHintSize', {
                size: fmtDecimal(updateInfo.assetSize / (1024 * 1024), 2),
              })}
            {:else}
              {t('settings.updates.verifiedHint')}
            {/if}
          </p>
        {/if}
        {#if updateInfo?.releaseNotes}
          <p class="update-notes">{updateInfo.releaseNotes}</p>
        {/if}
      </section>
    {/if}

    <section class="settings-section">
      <div class="row-between">
        <div>
          <h3 class="section-title">{t('settings.local.title')}</h3>
          <p class="section-sub">
            <span class="num">{t('common.folders', { count: localFolderCount })}</span> · <span class="num">{t('common.tracks', { count: localTrackCount })}</span> {t('settings.local.onDevice')}
          </p>
        </div>
        <div class="diag-actions">
          <button
            type="button"
            class="secondary-btn"
            aria-disabled={localScanning || localFolderCount === 0}
            aria-busy={localScanning}
            onclick={() => {
              if (localScanning || localFolderCount === 0) return;
              onRescanLocalFolders();
            }}
          >
            {localScanning ? t('settings.local.scanning') : t('settings.local.rescan')}
          </button>
          <button
            type="button"
            class="secondary-btn"
            onclick={() => closeAndRun(onManageLocalFolders)}
          >
            {t('settings.local.manageFolders')}
          </button>
        </div>
      </div>

      {#if onClearAllDownloads}
        <div class="local-summary-row">
          <div class="setting-copy">
            <span class="setting-label">{t('settings.downloads.label')}</span>
            <span class="setting-desc">
              {t('settings.downloads.summary', { tracks: t('common.tracks', { count: downloadedCount }), size: fmtDecimal(downloadedBytes / (1024 * 1024), 1) })}
            </span>
          </div>
          <button
            type="button"
            class="secondary-btn"
            disabled={downloadedCount === 0}
            onclick={() => (confirmClearDownloadsOpen = true)}
          >
            {t('settings.downloads.clearBtn')}
          </button>
        </div>
      {/if}
    </section>

    <section class="settings-section">
      <h3 class="section-title">{t('settings.backup.title')}</h3>
      <div class="diag-actions">
        <button
          type="button"
          class="secondary-btn"
          onclick={onExportBackup}
          disabled={backupBusy}
        >
          {t('settings.backup.exportZip')}
        </button>
        <button
          type="button"
          class="secondary-btn"
          onclick={onImportPlaylistFile}
          disabled={importingPlaylist}
        >
          {importingPlaylist ? t('settings.backup.importing') : t('settings.backup.importPlaylist')}
        </button>
        {#if onOpenUrlImport}
          <button
            type="button"
            class="secondary-btn"
            onclick={() => closeAndRun(onOpenUrlImport)}
          >
            {t('settings.backup.importFromUrl')}
          </button>
        {/if}
      </div>

      <div class="backup-restore-box">
        <fieldset class="mode-fieldset">
          <legend class="mode-legend">{t('settings.backup.restoreModeLegend')}</legend>
          <label class={['mode-option', backupMode === 'merge' && 'selected']}>
            <input
              type="radio"
              name="backup-import-mode"
              value="merge"
              bind:group={backupMode}
            />
            <span class="mode-copy">
              <span class="mode-name">{t('settings.backup.mergeName')}</span>
              <span class="mode-note">{t('settings.backup.mergeNote')}</span>
            </span>
          </label>
          <label class={['mode-option', backupMode === 'replaceAll' && 'selected']}>
            <input
              type="radio"
              name="backup-import-mode"
              value="replaceAll"
              bind:group={backupMode}
            />
            <span class="mode-copy">
              <span class="mode-name destructive-text">{t('settings.backup.replaceName')}</span>
              <span class="mode-note">{t('settings.backup.replaceNote')}</span>
            </span>
          </label>
        </fieldset>

        <div class="restore-action-row">
          <button
            type="button"
            class={backupMode === 'replaceAll' ? 'destructive-btn' : 'secondary-btn'}
            onclick={handleImportClick}
            disabled={backupBusy}
          >
            {backupBusy ? t('settings.backup.processing') : t('settings.backup.importBtn')}
          </button>
        </div>
      </div>

      {#if backupStatus}
        <p class="status-note" role="status" aria-live="polite">{backupStatus}</p>
      {/if}
      {#if backupError}
        <p class="error-note" role="alert">{backupError}</p>
      {/if}
      {#if lastBackupSummary}
        <p class="section-sub" role="status" aria-live="polite">
          {t('settings.backup.restorePrefix', { mode: lastBackupSummary.mode === 'replaceAll' ? t('settings.backup.replaceName') : t('settings.backup.mergeName') })}
          <span class="num">{t('common.likedItems', { count: lastBackupSummary.likedCount })}</span> ·
          <span class="num">{t('common.playlists', { count: lastBackupSummary.playlistsCount })}</span> ·
          <span class="num">{t('common.recentItems', { count: lastBackupSummary.recentlyPlayedCount })}</span> ·
          <span class="num">{t('common.mediaItems', { count: lastBackupSummary.mediaRestoredCount })}</span>
        </p>
      {/if}
      {#if playlistImportError}
        <p class="error-note" role="alert">{playlistImportError}</p>
      {/if}
      {#if playlistImportSummary}
        <p class="status-note" role="status" aria-live="polite">
          {t('settings.backup.playlistImportedPrefix', { title: playlistImportSummary.title })}
          <span class="num">{t('common.parsedItems', { count: playlistImportSummary.totalParsed })}</span> ·
          <span class="num">{t('common.catalogMatched', { count: playlistImportSummary.matchedCatalog })}</span> ·
          <span class="num">{t('common.fallbackItems', { count: playlistImportSummary.fallbackImported })}</span>
          {#if playlistImportSummary.totalParsed - (playlistImportSummary.matchedCatalog + playlistImportSummary.fallbackImported) > 0}
            · <span class="num">{t('common.notImportedItems', { count: Math.max(0, playlistImportSummary.totalParsed - playlistImportSummary.matchedCatalog - playlistImportSummary.fallbackImported) })}</span>
          {/if}
        </p>
      {/if}
    </section>

    <section class="settings-section">
      <div class="row-between">
        <h3 class="section-title">{t('settings.diag.title')}</h3>
        <div class="diag-actions">
          <button
            type="button"
            class="secondary-btn"
            aria-disabled={diagnosticsLoading}
            aria-busy={diagnosticsLoading}
            onclick={() => {
              if (diagnosticsLoading) return;
              onRefreshDiagnostics();
            }}
          >
            {diagnosticsLoading ? t('common.refreshing') : t('common.refresh')}
          </button>
          {#if E2E_ENABLED && e2eEnabled}
            <button
              type="button"
              class="secondary-btn"
              onclick={onTrigger403Test}
              disabled={!canTestRecovery || recoveryTesting}
            >
              {recoveryTesting ? t('settings.diag.testing403') : t('settings.diag.test403')}
            </button>
          {/if}
        </div>
      </div>

      {#if E2E_ENABLED && e2eEnabled && recoveryStatus}
        <p class="status-note" role="status" aria-live="polite">{recoveryStatus}</p>
      {/if}

      {#if diagnosticsError}
        <p class="error-note" role="alert">{diagnosticsError}</p>
      {:else if diagnostics}
        <dl class="diag-stats">
          <div class="stat-card">
            <dt>{t('settings.diag.proxyPort')}</dt>
            <dd class="num">{diagnostics.proxyPort || '—'}</dd>
          </div>
          <div class="stat-card">
            <dt>{t('settings.diag.smtc')}</dt>
            <dd>{diagnostics.smtcStatus || '—'}</dd>
          </div>
          <div class="stat-card">
            <dt>{t('settings.diag.smtcEvents')}</dt>
            <dd class="num">{diagnostics.smtcEvents.length}</dd>
          </div>
        </dl>
      {:else}
        <p class="section-sub">{t('settings.diag.noData')}</p>
      {/if}
    </section>

    <footer class="dialog-footer">
      <button type="button" class="primary-btn" onclick={requestClose}>{t('common.close')}</button>
    </footer>
  </div>
</dialog>

<dialog
  bind:this={confirmDialogEl}
  class="stave-confirm-dialog"
  role="alertdialog"
  aria-labelledby="replace-backup-title"
  aria-describedby="replace-backup-copy"
  oncancel={handleConfirmCancel}
  onclose={() => {
    if (confirmDialogEl) cancelDialogAnimation(confirmDialogEl);
    if (confirmReplaceOpen) confirmReplaceOpen = false;
  }}
  onpointerdown={handleConfirmPointerDown}
  onpointerup={handleConfirmPointerUp}
>
  <div class="dialog-inner">
    <header class="dialog-header">
      <h2 id="replace-backup-title" class="dialog-title">{t('settings.backup.confirmTitle')}</h2>
      <button
        type="button"
        class="icon-btn"
        onclick={requestConfirmClose}
        aria-label={t('settings.backup.confirmCancelAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>
    <p id="replace-backup-copy" class="confirm-copy">
      {t('settings.backup.confirmCopy')}
    </p>
    <footer class="dialog-footer">
      <button bind:this={confirmCancelBtnEl} type="button" class="secondary-btn" onclick={requestConfirmClose}>
        {t('common.cancel')}
      </button>
      <button type="button" class="destructive-solid-btn" onclick={confirmReplaceBackup}>
        {t('settings.backup.replaceName')}
      </button>
    </footer>
  </div>
</dialog>

<dialog
  bind:this={clearDownloadsDialogEl}
  class="stave-confirm-dialog"
  role="alertdialog"
  aria-labelledby="clear-downloads-title"
  aria-describedby="clear-downloads-copy"
  oncancel={handleClearDownloadsCancel}
  onclose={() => {
    if (clearDownloadsDialogEl) cancelDialogAnimation(clearDownloadsDialogEl);
    if (confirmClearDownloadsOpen) confirmClearDownloadsOpen = false;
  }}
  onpointerdown={handleClearDownloadsPointerDown}
  onpointerup={handleClearDownloadsPointerUp}
>
  <div class="dialog-inner">
    <header class="dialog-header">
      <h2 id="clear-downloads-title" class="dialog-title">{t('settings.downloads.confirmTitle')}</h2>
      <button
        type="button"
        class="icon-btn"
        onclick={requestClearDownloadsClose}
        aria-label={t('settings.downloads.confirmCancelAria')}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <path d="M18 6 6 18M6 6l12 12" />
        </svg>
      </button>
    </header>
    <p id="clear-downloads-copy" class="confirm-copy">
      {t('settings.downloads.confirmCopy', {
        tracks: t('common.tracks', { count: downloadedCount }),
        size: fmtDecimal(downloadedBytes / (1024 * 1024), 1),
      })}
    </p>
    <footer class="dialog-footer">
      <button bind:this={clearDownloadsCancelBtnEl} type="button" class="secondary-btn" onclick={requestClearDownloadsClose}>
        {t('common.cancel')}
      </button>
      <button type="button" class="destructive-solid-btn" onclick={confirmClearAllDownloads}>
        {t('settings.downloads.confirmBtn')}
      </button>
    </footer>
  </div>
</dialog>

<style>
  .stave-dialog {
    inline-size: min(660px, calc(100vw - 32px));
    max-block-size: calc(100dvh - 48px);
    padding: 0;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-dialog);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
    overflow-y: auto;
  }

  .stave-confirm-dialog {
    inline-size: min(440px, calc(100vw - 32px));
    padding: 0;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-dialog);
    background-color: var(--stave-surface);
    color: var(--stave-text-primary);
  }

  .stave-dialog::backdrop,
  .stave-confirm-dialog::backdrop {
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

  .settings-section {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
    padding-block-start: var(--stave-space-3);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .row-between {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    flex-wrap: wrap;
  }

  .section-title {
    margin: 0;
    font-size: var(--stave-text-md);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .row-label {
    margin: 0;
    font-size: var(--stave-text-base);
    font-weight: 600;
    color: var(--stave-text-primary);
  }

  .section-sub {
    margin: 4px 0 0;
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .segmented {
    display: inline-grid;
    grid-template-columns: repeat(3, 1fr);
    gap: var(--stave-space-0-5);
    padding: 3px;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface-low);
    align-self: flex-start;
  }

  .seg-btn {
    padding: 6px var(--stave-space-4);
    border: 0;
    border-radius: var(--stave-radius-pill);
    background: transparent;
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
  }

  .seg-btn.active {
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
  }

  .toggle-label {
    display: inline-flex;
    align-items: center;
    gap: var(--stave-space-1-5);
    padding: 4px var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-primary);
    cursor: pointer;
  }

  .diag-actions {
    display: flex;
    flex-wrap: wrap;
    gap: var(--stave-space-2);
  }

  .backup-restore-box {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-3);
    padding: var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface-low);
  }

  .mode-fieldset {
    border: 0;
    padding: 0;
    margin: 0;
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-2);
  }

  .mode-legend {
    padding: 0;
    margin-block-end: var(--stave-space-2);
    font-size: var(--stave-text-sm);
    font-weight: 700;
    color: var(--stave-text-primary);
  }

  .mode-option {
    display: flex;
    align-items: flex-start;
    gap: var(--stave-space-2);
    padding: var(--stave-space-2) var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-thumb);
    background-color: var(--stave-surface);
    cursor: pointer;
  }

  .mode-option.selected {
    border-color: var(--stave-accent);
  }

  .mode-copy {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
  }

  .mode-name {
    font-size: var(--stave-text-base);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .mode-note {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  .destructive-text {
    color: var(--stave-destructive);
  }

  .restore-action-row {
    display: flex;
    justify-content: flex-start;
  }

  .secondary-btn,
  .primary-btn,
  .destructive-btn,
  .destructive-solid-btn {
    padding: 6px var(--stave-space-3);
    border-radius: var(--stave-radius-pill);
    font-size: var(--stave-text-sm);
    font-weight: 600;
    cursor: pointer;
  }

  .secondary-btn {
    border: 1px solid var(--stave-control-border);
    background: transparent;
    color: var(--stave-text-primary);
  }

  .secondary-btn:hover:not(:disabled) {
    background-color: var(--stave-surface-elevated);
  }

  .secondary-btn:disabled,
  .secondary-btn[aria-disabled='true'],
  .destructive-btn:disabled {
    border-color: var(--stave-disabled-bg);
    background-color: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .destructive-btn {
    border: 1px solid var(--stave-destructive);
    background: transparent;
    color: var(--stave-destructive);
  }

  .destructive-btn:hover:not(:disabled) {
    background-color: var(--stave-destructive);
    color: var(--stave-on-destructive);
  }

  .destructive-solid-btn {
    border: 1px solid var(--stave-destructive);
    background-color: var(--stave-destructive);
    color: var(--stave-on-destructive);
  }

  .primary-btn {
    padding: var(--stave-space-2) var(--stave-space-4);
    border: 1px solid var(--stave-accent);
    background-color: var(--stave-accent);
    color: var(--stave-on-accent);
    font-size: var(--stave-text-base);
  }

  .primary-btn:disabled {
    border-color: var(--stave-disabled-bg);
    background-color: var(--stave-disabled-bg);
    color: var(--stave-disabled-fg);
    cursor: not-allowed;
  }

  .status-note {
    margin: 0;
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-text-primary);
  }

  .update-progress-wrap {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-1-5);
  }

  .update-progress-track {
    inline-size: 100%;
    block-size: 6px;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-surface-elevated);
    overflow: hidden;
  }

  .update-progress-fill {
    inline-size: 100%;
    block-size: 100%;
    border-radius: var(--stave-radius-pill);
    background-color: var(--stave-accent);
    transform-origin: left center;
    transition: transform var(--stave-dur-fast) var(--stave-ease-out);
  }

  .update-progress-fill:dir(rtl) {
    transform-origin: right center;
  }

  .update-notes {
    margin: 0;
    padding: var(--stave-space-2) var(--stave-space-3);
    max-block-size: 140px;
    overflow-y: auto;
    border: 0.5px solid var(--stave-hairline-strong);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface-low);
    color: var(--stave-text-secondary);
    font-size: var(--stave-text-sm);
    line-height: 1.5;
    white-space: pre-line;
  }

  .error-note {
    margin: 0;
    font-size: var(--stave-text-sm);
    font-weight: 600;
    color: var(--stave-destructive);
    overflow-wrap: anywhere;
  }

  .update-error-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-2);
    flex-wrap: wrap;
  }

  .release-link {
    display: inline-flex;
    align-items: center;
    text-decoration: none;
  }

  .visually-hidden:where(:not(:focus-within, :active)) {
    position: absolute !important;
    clip-path: inset(50%) !important;
    overflow: hidden !important;
    inline-size: 1px !important;
    block-size: 1px !important;
    margin: -1px !important;
    padding: 0 !important;
    border: 0 !important;
    white-space: nowrap !important;
  }

  .confirm-copy {
    margin: 0;
    font-size: var(--stave-text-base);
    line-height: 1.5;
    color: var(--stave-text-secondary);
  }

  .diag-stats {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: var(--stave-space-2);
    margin: 0;
  }

  .stat-card {
    padding: var(--stave-space-2) var(--stave-space-3);
    border: 0.5px solid var(--stave-hairline);
    border-radius: var(--stave-radius-card);
    background-color: var(--stave-surface-low);
  }

  .stat-card dt {
    font-size: var(--stave-text-xs);
    color: var(--stave-text-tertiary);
  }

  .stat-card dd {
    margin: 2px 0 0;
    font-size: var(--stave-text-base);
    font-weight: 700;
    color: var(--stave-text-hero);
  }

  .num {
    font-variant-numeric: tabular-nums;
  }

  .dialog-footer {
    display: flex;
    justify-content: flex-end;
    gap: var(--stave-space-2);
    padding-block-start: var(--stave-space-2);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .filter-input {
    inline-size: 100%;
    block-size: 36px;
    padding-inline: var(--stave-space-3);
    border: 1px solid var(--stave-control-border);
    border-radius: var(--stave-radius-thumb);
    background-color: var(--stave-surface-low);
    color: var(--stave-text-hero);
    font-family: var(--stave-font-sans);
    font-size: var(--stave-text-base);
  }

  .filter-input::placeholder {
    color: var(--stave-text-tertiary);
  }

  .local-summary-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: var(--stave-space-3);
    flex-wrap: wrap;
    padding-block-start: var(--stave-space-2);
    border-block-start: 0.5px solid var(--stave-hairline);
  }

  .setting-copy {
    display: flex;
    flex-direction: column;
    gap: var(--stave-space-0-5);
    min-inline-size: 0;
  }

  .setting-label {
    font-size: var(--stave-text-base);
    font-weight: 600;
    color: var(--stave-text-primary);
  }

  .setting-desc {
    font-size: var(--stave-text-sm);
    color: var(--stave-text-secondary);
  }

  @media (prefers-reduced-motion: reduce) {
    .update-progress-fill,
    .primary-btn,
    .secondary-btn,
    .icon-btn,
    .seg-btn {
      transition: none;
      animation: none;
    }
  }
</style>
