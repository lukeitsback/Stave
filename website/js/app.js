/**
 * Sonora Web Player — Master Application Coordinator
 * File: website/js/app.js
 *
 * Coordinates:
 *   - ApiClient (Auth, 2FA, Streams, Charts, Sync)
 *   - SonoraDB (IndexedDB 9 stores, tombstones plrem:, wrapped stats)
 *   - AudioEngine (Web Audio API 5-band EQ, Bass Boost, Virtualizer, Limiter, Visualizer)
 *   - LyricsEngine (Millisecond LRC parser, click-to-seek, auto-scroll)
 *   - PartyClient (WebSocket multi-device room, NTP clock sync, speaker vs remote)
 *   - UIManager (View switching, Bento grids, MediaSession, PWA install)
 */

(function (global) {
  'use strict';

  class NavigationStack {
    constructor() {
      this.stack = [];
    }
    push(viewName, data = null) {
      this.stack.push({ view: viewName, data });
    }
    pop() {
      return this.stack.pop() || null;
    }
    peek() {
      return this.stack.length > 0 ? this.stack[this.stack.length - 1] : null;
    }
    canGoBack() {
      return this.stack.length > 1;
    }
    clear() {
      this.stack = [];
    }
  }

  /**
   * Cross-Tab Instant State Synchronization Manager (Blocco B2)
   * Broadcasts & receives mutations across open tabs via BroadcastChannel ('sonora_tab_sync').
   */
  class TabSyncManager {
    constructor(app, options = {}) {
      this.app = app;
      this.channelName = options.channelName || 'sonora_tab_sync';
      this.tabId = options.tabId || (Math.random().toString(36).slice(2) + Date.now().toString(36));
      this.channel = null;
      this._listeners = new Map();
      this._isPausedByRemoteTab = false; // Flag soppressione eventi ricorsivi su pause
    }

    init() {
      try {
        const BC = (typeof BroadcastChannel !== 'undefined')
          ? BroadcastChannel
          : (typeof globalThis !== 'undefined' ? globalThis.BroadcastChannel : null);
        if (BC) {
          this.channel = new BC(this.channelName);
          this.channel.onmessage = (event) => this.handleMessage(event);
        }
      } catch (err) {
        // Graceful degradation per Safari / Incognito mode (SecurityError)
        console.warn('[Sonora TabSync] BroadcastChannel non disponibile o bloccato (SecurityError):', err);
        this.channel = null;
      }
      return this;
    }

    broadcast(type, payload = {}) {
      if (!this.channel) return;
      try {
        const message = {
          type,
          payload,
          senderTabId: this.tabId,
          timestamp: Date.now()
        };
        this.channel.postMessage(message);
      } catch (err) {
        console.warn('[Sonora TabSync] Invio messaggio broadcast fallito:', err);
      }
    }

    handleMessage(event) {
      if (!event || !event.data) return;
      // Guardrail 1: Ignora tassativamente i propri messaggi (anti-echo)
      if (event.data.senderTabId === this.tabId) return;

      const { type, payload } = event.data;

      // Invoca listener personalizzati registrati
      const customListeners = this._listeners.get(type);
      if (customListeners) {
        for (const fn of customListeners) {
          try {
            fn(payload, event.data);
          } catch (e) {
            console.error(`[Sonora TabSync] Errore nel listener per ${type}:`, e);
          }
        }
      }

      if (!this.app) return;

      switch (type) {
        case 'LIKE_CHANGED': {
          const track = payload.track;
          const isLiked = Boolean(payload.isLiked);
          if (this.app.currentTrack && track && String(this.app.currentTrack.id) === String(track.id)) {
            this.app._updateHeartButtonUI(track.id, isLiked);
          }
          if (typeof this.app.updateFavoritesCount === 'function') {
            this.app.updateFavoritesCount().catch(() => {});
          }
          if (this.app.currentView === 'library' && this.app.activePlaylistId === 'favorites') {
            if (typeof this.app.openFavoritesView === 'function') {
              this.app.openFavoritesView().catch(() => {});
            }
          }
          if (typeof this.app.invalidateDailyMixesCache === 'function') {
            this.app.invalidateDailyMixesCache();
          }
          break;
        }

        case 'PLAYLIST_CHANGED': {
          if (typeof this.app.loadPlaylistsSidebar === 'function') {
            this.app.loadPlaylistsSidebar().catch(() => {});
          }
          if (typeof this.app.invalidateDailyMixesCache === 'function') {
            this.app.invalidateDailyMixesCache();
          }
          const plId = payload.playlistId || payload.playlist?.id;
          if (this.app.currentView === 'library' && this.app.activePlaylistId && plId && String(this.app.activePlaylistId) === String(plId)) {
            if (payload.action === 'deleted') {
              this.app.activePlaylistId = null;
              this.app._currentPlaylistData = null;
              if (typeof this.app.openFavoritesView === 'function') {
                this.app.openFavoritesView().catch(() => {});
              }
            } else if (typeof this.app.openPlaylistView === 'function') {
              this.app.openPlaylistView(this.app.activePlaylistId).catch(() => {});
            }
          }
          break;
        }

        case 'PLAYBACK_STARTED': {
          // Guardrail 2: Single-Active-Player Arbitration
          // Se un'altra scheda avvia l'audio, mettiamo in pausa il player locale
          if (this.app.audio && this.app.audio.isPlaying) {
            console.info('[Sonora TabSync] Riproduzione avviata in un\'altra scheda. Pausa automatica player locale.');
            this._isPausedByRemoteTab = true;
            try {
              this.app.audio.pause();
            } finally {
              setTimeout(() => {
                this._isPausedByRemoteTab = false;
              }, 50);
            }
            if (typeof this.app._updatePlayPauseButtonUI === 'function') {
              this.app._updatePlayPauseButtonUI(false);
            }
          }
          break;
        }

        case 'SYNC_COMPLETED': {
          if (payload.revision && this.app.db && typeof this.app.db.setServerRevision === 'function') {
            this.app.db.getServerRevision().then((curr) => {
              if (Number(payload.revision) > curr) {
                this.app.db.setServerRevision(Number(payload.revision)).catch(() => {});
              }
            }).catch(() => {});
          }
          if (typeof this.app.loadPlaylistsSidebar === 'function') {
            this.app.loadPlaylistsSidebar().catch(() => {});
          }
          if (typeof this.app.updateFavoritesCount === 'function') {
            this.app.updateFavoritesCount().catch(() => {});
          }
          break;
        }

        case 'AUTH_LOGOUT': {
          if (this.app && typeof this.app.logout === 'function' && !this.app._loggingOut) {
            this.app.logout({ fromBroadcast: true }).catch(() => {});
          }
          break;
        }

        default:
          break;
      }
    }

    on(type, callback) {
      if (!this._listeners.has(type)) {
        this._listeners.set(type, new Set());
      }
      this._listeners.get(type).add(callback);
      return () => this.off(type, callback);
    }

    off(type, callback) {
      const set = this._listeners.get(type);
      if (set) set.delete(callback);
    }

    close() {
      if (this.channel) {
        try {
          this.channel.close();
        } catch (_) {}
        this.channel = null;
      }
      this._listeners.clear();
    }
  }

  /**
   * Pure mathematical scoring engine for deterministic ranking of candidate artists
   * based on listening telemetry, engagement frequency, and recency decay.
   * Parity with Android DailyMixCoordinator.kt / DailyMixScoringEngine.
   */
  const DailyMixScoringEngine = {
    computeArtistScore({
      playCount = 0,
      completionCount = 0,
      skipCount = 0,
      affinityScore = 0.0,
      recentCount = 0,
      lastPlayedTimestamp = 0,
      isFollowed = false,
      likedCount = 0,
      nowTimestamp = Date.now()
    } = {}) {
      const clampedAffinity = Math.max(-10.0, Math.min(10.0, affinityScore || 0.0));
      const baseFrequency = Math.max(0.0,
        1.0 +
        (1.5 * Math.log(1.0 + Math.max(0, playCount))) +
        (2.0 * Math.max(0, completionCount)) +
        (1.2 * Math.max(0, recentCount)) +
        Math.max(0.0, clampedAffinity) -
        (0.5 * Math.max(0, skipCount))
      );
      const deltaDays = lastPlayedTimestamp > 0
        ? Math.max(0.0, (nowTimestamp - lastPlayedTimestamp) / (1000.0 * 86400.0))
        : 0;
      const recencyMultiplier = lastPlayedTimestamp > 0
        ? 1.0 / (1.0 + (deltaDays / 7.0))
        : (recentCount > 0 ? 0.8 : 0.5);
      const followBonus = isFollowed ? 3.5 : 0.0;
      const likedBonus = Math.max(0, likedCount) * 2.0;
      const skipPenalty = clampedAffinity < -2.0 ? 1.5 : 0.0;
      const total = (baseFrequency * recencyMultiplier) + followBonus + likedBonus - skipPenalty;
      return Math.max(0.1, total);
    }
  };

  class SonoraApp {
    constructor() {
      // Core Service Instances
      this.api = null;
      this.db = null;
      this.audio = null;
      this.lyrics = null;
      this.party = null;
      this.tabSync = null; // Blocco B2 TabSyncManager

      // App State & Navigation Stack
      this.currentView = 'discover';
      this.currentViewData = null;
      this.navStack = new NavigationStack();
      this.currentChartCountry = 'IT'; // 'IT' (1116187241) or 'GLOBAL' (3155776842)
      this.queue = [];
      this.queueIndex = -1;
      this.isShuffle = false;
      this.repeatMode = 'off'; // 'off' | 'all' | 'one'
      this.shuffledIndices = [];
      this.searchDebounceTimer = null;
      this.isDraggingScrubber = false;
      this.deferredPrompt = null; // PWA install prompt event
      this.visualizerMode = 'bars'; // 'bars' | 'wave'
      this.isVisualizerActive = false;
      this.activePlaylistId = null;

      // Sonora Daily Mix State
      this._cachedDailyMixes = null;
      this._dailyMixesMap = {};

      // Deezer Parity & Details State
      this.currentArtistTopTracks = [];
      this.currentAlbumTracks = [];
      this.currentArtistProfile = null;
      this.currentAlbumDetail = null;
      this.searchFilter = 'all'; // 'all' | 'tracks' | 'artists' | 'albums'
      this.libraryTab = 'all'; // 'all' | 'playlists' | 'favorites' | 'artists' | 'albums' | 'offline'
      this.librarySearchQuery = '';
      this.librarySortOrder = 'recent'; // 'recent' | 'az' | 'count'
      this.communitySearchTimer = null;
      this.currentPublicUserProfile = null;
      this.lyricsOffsetMs = 0;
      this._isLoadingAutoplay = false;
      this._isRemoteSyncing = false; // Guardia anti-loop reset 0:00 per Sonora Party (BUG-01)
      this._remoteSyncTimer = null;
    }

    /**
     * Initializes all subsystems and binds UI events.
     */
    async init() {
      console.log('[Sonora] Initializing Web Player subsystems...');

      // 1. Initialize API Client
      const ApiClass = (global.ApiClient) || (global.ContractReference && global.ContractReference.ApiClient);
      this.api = new ApiClass();

      // 2. Initialize IndexedDB with timeout protection
      const DbClass = (global.SonoraDB) || (global.ContractReference && global.ContractReference.SonoraDB);
      this.db = new DbClass();
      try {
        const dbInitPromise = this.db.init();
        const timeoutPromise = new Promise((_, reject) =>
          setTimeout(() => reject(new Error('IndexedDB initialization timeout (2500ms)')), 2500)
        );
        await Promise.race([dbInitPromise, timeoutPromise]);
        console.log('[Sonora] IndexedDB initialized successfully.');
      } catch (e) {
        console.warn('[Sonora] IndexedDB init fallback:', e);
      }

      // 3. Initialize Audio & DSP Engine
      try {
        const AudioClass = (global.AudioEngine) || (global.ContractReference && global.ContractReference.AudioEngine);
        this.audio = new AudioClass();
        this.audio.api = this.api;
        this.audio.db = this.db;
        const audioElement = document.getElementById('audio-player') || new Audio();
        this.audio.init(audioElement);
      } catch (audioErr) {
        console.warn('[Sonora] AudioEngine init fallback:', audioErr);
      }

      // 4. Initialize Synced Lyrics Engine
      try {
        const LyricsClass = (global.LyricsEngine) || (global.ContractReference && global.ContractReference.LyricsEngine);
        this.lyrics = new LyricsClass();
        const lyricsContainer = document.getElementById('lyrics-lines-container');
        if (lyricsContainer) {
          this.lyrics.attachContainer(lyricsContainer, (timeSec) => {
            if (this.audio && typeof this.audio.seek === 'function') {
              this.audio.seek(timeSec);
            }
          });
        }
      } catch (lyricsErr) {
        console.warn('[Sonora] LyricsEngine init fallback:', lyricsErr);
      }

      // 5. Initialize Sonora Party Client
      const PartyClass = (global.PartyClient) || (global.ContractReference && global.ContractReference.PartyClient);
      const user = this.api.user || {};
      this.party = new PartyClass({
        baseUrl: this.api.baseUrl,
        apiKey: this.api.apiKey,
        token: this.api.token || '',
        userId: user.id || `usr_web_${Math.random().toString(36).substring(2, 8)}`,
        displayName: user.username || 'Sonora Web User'
      });

      // 5b. Initialize Cross-Tab State Synchronization (Blocco B2)
      this.tabSync = new TabSyncManager(this).init();

      // 6. Bind Subsystem Callbacks
      this._bindAudioCallbacks();
      this._bindPartyCallbacks();
      this._bindPartyPinInputs();
      this._bindMediaSession();

      // 6b. Network Connectivity Toast Listeners (PWA Offline / Online)
      if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
        window.addEventListener('online', () => this.showConnectivityToast(true));
        window.addEventListener('offline', () => this.showConnectivityToast(false));
      }
      this._bindUIEventListeners();
      this._bindPWAInstallPrompt();

      // Initialize Ambient Mesh Canvas if available
      if (typeof AmbientMesh === 'function') {
        window.sonoraAmbient = new AmbientMesh('ambient-mesh-canvas');
      }

      // 6b. Reazione alla scadenza sessione (refresh token non valido): evita UI "loggato" fantasma.
      if (this.api && typeof this.api.on === 'function') {
        this.api.on('sessionExpired', () => {
          if (this._loggingOut) return;
          this.updateAuthUI();
          try { if (this.party && this.party.leaveRoom) this.party.leaveRoom(); } catch (_) {}
          if (typeof window !== 'undefined' && typeof window.showToast === 'function') {
            window.showToast('Sessione scaduta: effettua di nuovo l\'accesso.');
          }
        });
      }

      // 7. Initial Data Load & Render
      if (this.api && this.api.isAuthenticated()) {
        try {
          const u = await this.api.getCurrentUser();
          if (!u || !u.id) {
            this.api.clearTokens();
          }
        } catch (_) {
          this.api.clearTokens();
        }
      }
      this.updateAuthUI();

      if (this.api && this.api.isAuthenticated()) {
        this.syncLibraryCloud({ forceFullSync: true }).catch(() => {});
      }

      // Esecuzione concorrente non bloccante: classifiche pubbliche e sidebar
      await Promise.allSettled([
        this.loadCharts(this.currentChartCountry || 'IT').catch(e => console.warn('[Sonora] charts load failed:', e)),
        this.loadPlaylistsSidebar().catch(e => console.warn('[Sonora] sidebar load failed:', e)),
        (this.api && this.api.isAuthenticated())
          ? this.loadDailyMixes().catch(e => console.warn('[Sonora] daily mixes load failed:', e))
          : Promise.resolve(this.renderGuestDailyMixesBanner()),
        (async () => {
          try { this.checkUrlParameters(); } catch (e) { console.warn('[Sonora] url params failed:', e); }
          try { this._initHistory(); } catch (e) { console.warn('[Sonora] history init failed:', e); }
        })()
      ]);

      // Purge expired tombstones in background
      if (this.db && typeof this.db.purgeExpiredTombstones === 'function') {
        this.db.purgeExpiredTombstones().catch(() => {});
      }

      // Ripristino coda persistita (solo lista, senza autoplay)
      this._restorePersistedQueue();

      // Initialize Parity Subsystems: Search Home & Fullscreen Lyrics Events
      this.navStack.push('discover');
      this.initSearchHome();
      this._bindFullscreenLyricsEvents();

      console.log('[Sonora] Sonora Web Player ready.');
    }

    // =========================================================================
    // AUDIO ENGINE & PLAYBACK CONTROLS
    // =========================================================================

    _bindAudioCallbacks() {
      // Time update
      this._lastPlaybackTime = null;
      this.audio.onTimeUpdate = (currentTime, duration) => {
        if (!this.isDraggingScrubber) {
          this._updateScrubberUI(currentTime, duration);
        }
        // Update synced lyrics
        if (this.lyrics) {
          this.lyrics.updateTime(currentTime);
        }
        // Track real listening seconds for Sonora Wrapped
        if (this.currentTrack && typeof currentTime === 'number') {
          if (this._lastPlaybackTime !== null && currentTime > this._lastPlaybackTime) {
            const delta = currentTime - this._lastPlaybackTime;
            if (delta > 0 && delta <= 2) {
              this.db.trackRealListeningSeconds(this.currentTrack, duration, delta);
            }
          }
          this._lastPlaybackTime = currentTime;
        }
      };

      // Play/Pause state change
      this.audio.onPlayStateChange = (isPlaying) => {
        this._updatePlayPauseButtonUI(isPlaying);
        // Sync with party if active (guarded against incoming remote sync echo - BUG-01)
        if (this.party && this.party.roomCode && !this._isRemoteSyncing) {
          this.party.setPlaybackState(isPlaying, this.audio.currentTime || 0);
        }
        // Broadcast single-active-player notification on play (Blocco B2)
        // Strictly avoid broadcasting on pause to prevent cascading stops
        if (isPlaying && this.tabSync && !this.tabSync._isPausedByRemoteTab) {
          this.tabSync.broadcast('PLAYBACK_STARTED', {
            trackId: this.currentTrack ? this.currentTrack.id : null
          });
        }
      };

      // Buffering state change (Block 5)
      this.audio.onBuffering = (isBuffering) => {
        this._updateBufferingUI(isBuffering);
      };

      // Seek position change
      this.audio.onSeek = (position) => {
        // Sync with party if active (guarded against incoming remote sync echo)
        if (this.party && this.party.roomCode && !this._isRemoteSyncing) {
          const cur = this.audio && this.audio.currentTrack;
          const dur = cur ? (cur.durationSeconds || cur.duration) : undefined;
          this.party.seekPlayback(position, dur);
        }
      };

      // Track ended -> auto-advance queue
      this.audio.onTrackEnded = (track) => {
        if (track) {
          // Record listening event for Sonora Wrapped (>30s qualified listen)
          const duration = (this.audio && typeof this.audio.duration === 'number' && this.audio.duration > 0)
            ? this.audio.duration
            : (track.durationSeconds || track.duration || 0);
          this.db.recordListeningEvent(track, duration, true).catch(() => {});
        }

        // Se è attivo lo Sleep Timer a fine brano, arresta la riproduzione
        if (this.audio && this.audio._sleepTimerEndOfTrack) {
          this.audio.pause();
          this.audio.setSleepTimer(0);
          this._updateSleepTimerUI(null);
          console.info('[Sonora] Sleep timer completato: brano terminato');
          return;
        }

        if (this.repeatMode === 'one') {
          this.audio.seek(0);
          this.audio.resume();
        } else {
          this.nextTrack();
        }
      };

      this.audio.onError = (err) => {
        if (this.audio && this.audio.isPlaying) return;
        console.warn('[Sonora Audio Error]', err);
        const raw = (err && (err.message || err.reason)) ? String(err.message || err.reason) : 'Errore di riproduzione';
        this._showToast(`Impossibile riprodurre il brano: ${raw}`, 'error');
      };

      this.audio.onSleepTimerTick = (status) => {
        this._updateSleepTimerUI(status);
      };
    }

    _bindMediaSession() {
      this.audio.setupMediaSession({
        play: () => this.togglePlayPause(),
        pause: () => this.togglePlayPause(),
        previoustrack: () => this.prevTrack(),
        nexttrack: () => this.nextTrack(),
        seekto: (details) => {
          if (details && details.seekTime !== undefined) {
            this.audio.seek(details.seekTime);
          }
        },
        seekforward: (details) => {
          const offset = (details && details.seekOffset) || 10;
          this.audio.seek(this.audio.currentTime + offset);
        },
        seekbackward: (details) => {
          const offset = (details && details.seekOffset) || 10;
          this.audio.seek(Math.max(0, this.audio.currentTime - offset));
        },
        stop: () => {
          this.audio.stop();
          this._updatePlayPauseButtonUI(false);
        }
      });
    }

    /**
     * Plays a given track, resolves stream URL via Sonora API / Deezer fallback,
     * updates queue, bottom bar, MediaSession and lyrics.
     */
    async playTrack(track, queueContext = null, queueIndex = -1) {
      if (!track) return;

      // If a new queue context is passed, set it
      if (queueContext && Array.isArray(queueContext)) {
        this.queue = [...queueContext];
        this.queueIndex = queueIndex >= 0 ? queueIndex : this.queue.findIndex(t => t.id === track.id);
        this._rebuildShuffleQueue();
      } else if (this.queue.length === 0) {
        this.queue = [track];
        this.queueIndex = 0;
      }

      this._lastPlaybackTime = null;
      if (this.db && typeof this.db.resetListeningTracking === 'function') {
        this.db.resetListeningTracking();
      }

      // Stato traccia corrente del player (usato da Wrapped/tracking e dall'autoplay).
      this.currentTrack = track;
      this._restoredIdleTrack = false;

      this._updateBottomBarTrackInfo(track);
      if (typeof window !== 'undefined' && window.sonoraAmbient && track) {
        window.sonoraAmbient.updateFromTrack(track);
      }
      this._updatePlayPauseButtonUI(true);
      this._updateBufferingUI(true);

      try {
        // Unlock AudioContext if browser autoplay policy suspended it
        if (this.audio && typeof this.audio.unlockAudioContext === 'function') {
          await this.audio.unlockAudioContext();
        }

        // Check if videoId or stream URL is already attached
        let streamUrl = track.streamUrl;
        let videoId = track.videoId || track.yt_id;
        const isPreview = (url) => typeof url === 'string' && (url.includes('dzcdn.net') || url.includes('preview'));

        let streamData = null;
        if (!videoId || !streamUrl || isPreview(streamUrl)) {
          // Request full stream info (including resolved YouTube videoId) from Sonora API
          try {
            streamData = await this.api.getStream(track.id, track.title, track.artist, track.durationSeconds || track.duration);
            if (streamData) {
              if (streamData.videoId || streamData.yt_id) {
                videoId = streamData.videoId || streamData.yt_id;
                track.videoId = videoId;
              }
              if (streamData.streamUrl && !isPreview(streamData.streamUrl)) {
                streamUrl = streamData.streamUrl;
              }
            }
          } catch (apiErr) {
            console.warn('[Sonora] Primary stream API notice:', apiErr);
          }
        }

        // Fallback to direct Deezer 30s preview only if both YouTube videoId and full stream are unavailable
        if (!videoId && !streamUrl && track.preview) {
          streamUrl = track.preview;
          console.info('[Sonora] Playing 30s preview as fallback because videoId is not currently available');
        }

        if (!videoId && !streamUrl) {
          throw new Error('Nessun flusso audio o videoId disponibile per questo brano');
        }

        const metadata = {
          loudness_lufs: (streamData && typeof streamData.loudness_lufs === 'number') ? streamData.loudness_lufs : null,
          true_peak_dbtp: (streamData && typeof streamData.true_peak_dbtp === 'number') ? streamData.true_peak_dbtp : null,
          bitrate: (streamData && streamData.bitrate) || 256,
          videoId: videoId
        };

        await this.audio.playTrack(track, streamUrl, metadata, videoId);

        // Fetch & load lyrics in background
        this.loadLyricsForTrack(track);

        // Broadcast to Sonora Party if room is active (guarded against incoming remote sync echo - BUG-01)
        if (this.party && this.party.roomCode && !this._isRemoteSyncing) {
          this.party.playTrack(track, 0);
        }

        // Cache track metadata into IndexedDB (lo store usa keyPath 'key': la chiave è
        // obbligatoria, altrimenti put() lancia DataError e interrompe il flusso di play).
        try {
          this.db._tx('metadata_cache', 'readwrite').put({
            key: `track:${track.id}`,
            id: track.id,
            track,
            lastPlayedAt: Date.now(),
            timestamp: Date.now()
          });
        } catch (cacheErr) {
          console.warn('[Sonora] metadata cache skipped:', cacheErr);
        }

        // Aggiorna la scaletta visiva della coda nel Drawer laterale
        this.renderQueueList();

        // Prefetch radio correlata se siamo agli ultimi 2 brani in coda
        if (this.queue.length > 0 && this.queueIndex >= this.queue.length - 2 && !this._isLoadingAutoplay) {
          this.triggerAutoplay(track);
        }

      } catch (err) {
        console.error('[Sonora] Playback error:', err);
        this._updateBufferingUI(false);
        this._updatePlayPauseButtonUI(false);
      }
    }

    togglePlayPause() {
      if (this._restoredIdleTrack && this.currentTrack) {
        this._restoredIdleTrack = false;
        this.playTrack(this.currentTrack);
        return;
      }

      if (this.audio.activeEngine === 'youtube') {
        if (this.audio.isPlaying) {
          this.audio.pause();
        } else {
          this.audio.resume().catch((err) => {
            console.warn('[Sonora] Resume failed:', err);
          });
        }
        return;
      }

      if (!this.audio.audioElement) return;

      if (this.audio.audioElement.paused) {
        this.audio.resume().catch((err) => {
          console.warn('[Sonora] Resume failed:', err);
        });
      } else {
        this.audio.pause();
      }
    }

    nextTrack() {
      if (this.queue.length === 0) return;

      if (this.isShuffle && this.shuffledIndices.length === this.queue.length) {
        const currentShuffIdx = this.shuffledIndices.indexOf(this.queueIndex);
        let nextShuffIdx = currentShuffIdx + 1;
        if (nextShuffIdx >= this.queue.length) {
          if (this.repeatMode === 'all') {
            nextShuffIdx = 0;
          } else {
            // Reached end of queue: trigger continuous autoplay radio
            this.triggerAutoplay(this.currentTrack);
            return;
          }
        }
        this.queueIndex = this.shuffledIndices[nextShuffIdx];
      } else {
        let next = this.queueIndex + 1;
        if (next >= this.queue.length) {
          if (this.repeatMode === 'all') {
            next = 0;
          } else {
            // Reached end of queue: trigger continuous autoplay radio
            this.triggerAutoplay(this.currentTrack);
            return;
          }
        }
        this.queueIndex = next;
      }

      const nextTrk = this.queue[this.queueIndex];
      if (nextTrk) this.playTrack(nextTrk);
    }

    prevTrack() {
      if (this.queue.length === 0) return;

      // If past 3 seconds, restart current track
      if (this.audio.currentTime > 3) {
        this.audio.seek(0);
        return;
      }

      if (this.isShuffle && this.shuffledIndices.length === this.queue.length) {
        const currentShuffIdx = this.shuffledIndices.indexOf(this.queueIndex);
        let prevShuffIdx = currentShuffIdx - 1;
        if (prevShuffIdx < 0) {
          if (this.repeatMode === 'all') prevShuffIdx = this.queue.length - 1;
          else prevShuffIdx = 0;
        }
        this.queueIndex = this.shuffledIndices[prevShuffIdx];
      } else {
        let prev = this.queueIndex - 1;
        if (prev < 0) {
          if (this.repeatMode === 'all') prev = this.queue.length - 1;
          else prev = 0;
        }
        this.queueIndex = prev;
      }

      const prevTrk = this.queue[this.queueIndex];
      if (prevTrk) this.playTrack(prevTrk);
    }

    toggleShuffle() {
      this.isShuffle = !this.isShuffle;
      this._rebuildShuffleQueue();
      this._persistQueueState();
      const btn = document.getElementById('btn-shuffle');
      if (btn) {
        btn.classList.toggle('has-active-dot', this.isShuffle);
        btn.classList.toggle('active', this.isShuffle);
        btn.classList.toggle('text-emerald-400', this.isShuffle);
        btn.setAttribute('aria-pressed', this.isShuffle ? 'true' : 'false');
        btn.setAttribute('aria-label', this.isShuffle ? 'Riproduzione Casuale Attiva' : 'Riproduzione Casuale Disattiva');
      }
    }

    toggleRepeat() {
      const modes = ['off', 'all', 'one'];
      const nextIdx = (modes.indexOf(this.repeatMode) + 1) % modes.length;
      this.repeatMode = modes[nextIdx];
      this._persistQueueState();

      const btn = document.getElementById('btn-repeat');
      if (btn) {
        const isRepeatActive = this.repeatMode !== 'off';
        btn.classList.toggle('has-active-dot', isRepeatActive);
        btn.classList.toggle('active', isRepeatActive);
        btn.classList.toggle('text-emerald-400', isRepeatActive);
        btn.setAttribute('aria-pressed', isRepeatActive ? 'true' : 'false');
        const labelMap = { off: 'Ripeti brani: Spento', all: 'Ripeti tutti i brani', one: 'Ripeti brano corrente' };
        btn.setAttribute('aria-label', labelMap[this.repeatMode] || 'Ripeti brani');

        if (this.repeatMode === 'one') {
          btn.innerHTML = '<i data-lucide="repeat-1" class="w-4 h-4"></i>';
        } else {
          btn.innerHTML = '<i data-lucide="repeat" class="w-4 h-4"></i>';
        }
        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      }
    }

    _rebuildShuffleQueue() {
      if (!this.isShuffle || this.queue.length === 0) {
        this.shuffledIndices = [];
        return;
      }
      const indices = Array.from({ length: this.queue.length }, (_, i) => i);
      // Fisher-Yates shuffle
      for (let i = indices.length - 1; i > 0; i--) {
        const j = Math.floor(Math.random() * (i + 1));
        [indices[i], indices[j]] = [indices[j], indices[i]];
      }
      this.shuffledIndices = indices;
    }

    // =========================================================================
    // QUEUE MANAGEMENT & DRAG-AND-DROP REORDER
    // =========================================================================

    _formatDuration(sec) {
      if (this.audio && typeof this.audio.formatTime === 'function') {
        return this.audio.formatTime(sec);
      }
      const s = Math.floor(sec || 0);
      const m = Math.floor(s / 60);
      const rem = s % 60;
      return `${m}:${rem < 10 ? '0' : ''}${rem}`;
    }

    _escapeHtml(str) {
      if (!str) return '';
      return String(str)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#039;');
    }

    /** Toast transiente bottom-center (info/success/error). */
    _showToast(message, type = 'info') {
      if (typeof document === 'undefined' || !message) return;
      try {
        let host = document.getElementById('sonora-toast-host');
        if (!host) {
          host = document.createElement('div');
          host.id = 'sonora-toast-host';
          document.body.appendChild(host);
        }
        const el = document.createElement('div');
        el.className = `sonora-toast sonora-toast--${type}`;
        el.setAttribute('role', type === 'error' ? 'alert' : 'status');
        el.textContent = String(message);
        host.appendChild(el);
        setTimeout(() => {
          if (el.classList && typeof el.classList.add === 'function') {
            el.classList.add('sonora-toast--out');
          }
          setTimeout(() => {
            if (typeof el.remove === 'function') {
              el.remove();
            } else if (el.parentNode && typeof el.parentNode.removeChild === 'function') {
              el.parentNode.removeChild(el);
            }
          }, 300);
        }, 4000);
      } catch (_) { /* DOM non disponibile */ }
    }

    /**
     * Cooldown visivo su un pulsante (es. rinvio OTP dopo HTTP 429): lo disabilita e mostra
     * un countdown in secondi, ripristinando testo e stato allo scadere.
     */
    _runCooldown(button, seconds) {
      if (!button) return;
      if (!button.dataset) button.dataset = {};
      if (button.dataset.inCooldown === 'true') return;
      button.dataset.inCooldown = 'true';
      const total = Math.max(1, parseInt(seconds, 10) || 60);
      const original = button.dataset.cooldownOriginal || (button.textContent && button.textContent.includes('Attendi') ? 'Invia' : (button.textContent || 'Invia'));
      button.dataset.cooldownOriginal = original;
      button.disabled = true;
      if (button.classList) button.classList.add('opacity-50');
      let remaining = total;
      const tick = () => {
        button.textContent = `Attendi ${remaining}s`;
        if (remaining <= 0) {
          button.disabled = false;
          if (button.dataset) button.dataset.inCooldown = 'false';
          if (button.classList) button.classList.remove('opacity-50');
          button.textContent = original;
          return;
        }
        remaining -= 1;
        setTimeout(tick, 1000);
      };
      tick();
    }

    renderQueueList() {
      const countEl = document.getElementById('drawer-queue-count');
      const listEl = document.getElementById('drawer-queue-list');
      if (countEl) {
        countEl.textContent = String(this.queue.length);
      }
      this._persistQueue();
      if (!listEl) return;

      if (this.queue.length === 0) {
        listEl.innerHTML = '<div class="text-xs text-white/40 italic text-center py-4">Nessun brano in coda</div>';
        return;
      }

      listEl.innerHTML = this.queue.map((track, idx) => {
        const isCurrent = idx === this.queueIndex;
        const cover = track.coverUrl || track.cover || 'logo.png';
        const dur = this._formatDuration(track.durationSeconds || track.duration || 0);
        return `
          <div class="group relative flex items-center justify-between p-2 rounded-xl border transition-all cursor-pointer ${
            isCurrent
              ? 'bg-emerald-500/10 border-emerald-500/30 text-emerald-300'
              : 'bg-white/[0.02] hover:bg-white/[0.06] border-white/[0.04] text-white/80'
          }" 
          draggable="true"
          data-queue-index="${idx}"
          onclick="app.playQueueTrack(${idx})"
          >
            <div class="flex items-center gap-2.5 overflow-hidden flex-1 min-w-0 pointer-events-none">
              <div class="w-8 h-8 rounded-lg overflow-hidden bg-black/30 flex-shrink-0 relative">
                <img src="${cover}" alt="Cover" class="w-full h-full object-cover">
                ${isCurrent ? '<div class="absolute inset-0 bg-emerald-500/20 flex items-center justify-center"><i data-lucide="volume-2" class="w-3.5 h-3.5 text-emerald-400"></i></div>' : ''}
              </div>
              <div class="overflow-hidden flex-1 min-w-0">
                <p class="text-xs font-semibold truncate ${isCurrent ? 'text-emerald-400' : 'text-white'}">${this._escapeHtml(track.title || 'Senza titolo')}</p>
                <p class="text-[10px] text-white/50 truncate">${this._escapeHtml(track.artist || 'Sconosciuto')}</p>
              </div>
            </div>
            <div class="flex items-center gap-1.5 flex-shrink-0 ml-2">
              <span class="text-[10px] font-mono text-white/40">${dur}</span>
              <button onclick="event.stopPropagation(); app.removeFromQueue(${idx})" class="min-w-[32px] min-h-[32px] w-8 h-8 rounded-md hover:bg-red-500/20 text-white/30 hover:text-red-400 flex items-center justify-center transition-colors" title="Rimuovi dalla coda" aria-label="Rimuovi dalla coda">
                <i data-lucide="x" class="w-3.5 h-3.5"></i>
              </button>
            </div>
          </div>
        `;
      }).join('');

      if (typeof lucide !== 'undefined' && lucide.createIcons) {
        lucide.createIcons();
      }

      this._attachQueueDragAndDrop(listEl);
    }

    /** Persiste la coda/shuffle/repeat per sopravvivere al reload (nessun autoplay al ripristino). */
    _persistQueue() {
      try {
        if (typeof localStorage === 'undefined' || this._loggingOut) return;
        if (!this.queue || this.queue.length === 0) {
          localStorage.removeItem('sonora_queue_v1');
          return;
        }
        localStorage.setItem('sonora_queue_v1', JSON.stringify({
          queue: this.queue,
          queueIndex: this.queueIndex,
          isShuffle: this.isShuffle,
          repeatMode: this.repeatMode
        }));
      } catch (_) { /* quota/unavailable */ }
    }

    _restorePersistedQueue() {
      try {
        if (typeof localStorage === 'undefined') return;
        const raw = localStorage.getItem('sonora_queue_v1');
        if (!raw) return;
        const data = JSON.parse(raw);
        if (data && Array.isArray(data.queue) && data.queue.length > 0) {
          this.queue = data.queue;
          const idx = Number.isInteger(data.queueIndex) ? data.queueIndex : 0;
          this.queueIndex = Math.max(0, Math.min(this.queue.length - 1, idx));
          this.isShuffle = Boolean(data.isShuffle);
          this.repeatMode = data.repeatMode || 'off';
          if (typeof this._rebuildShuffleQueue === 'function') this._rebuildShuffleQueue();
          this.renderQueueList();

          const restoredTrack = this.queue[this.queueIndex];
          if (restoredTrack && !this.currentTrack) {
            this.currentTrack = restoredTrack;
            this._restoredIdleTrack = true;
            this._updateBottomBarTrackInfo(restoredTrack);
          }

          const shuffleBtn = document.getElementById('btn-shuffle');
          if (shuffleBtn) {
            shuffleBtn.classList.toggle('has-active-dot', this.isShuffle);
            shuffleBtn.classList.toggle('active', this.isShuffle);
            shuffleBtn.classList.toggle('text-emerald-400', this.isShuffle);
          }
          const repeatBtn = document.getElementById('btn-repeat');
          if (repeatBtn) {
            const isRepeatActive = this.repeatMode !== 'off';
            repeatBtn.classList.toggle('has-active-dot', isRepeatActive);
            repeatBtn.classList.toggle('active', isRepeatActive);
            repeatBtn.classList.toggle('text-emerald-400', isRepeatActive);
          }
        }
      } catch (_) { /* malformed */ }
    }

    _attachQueueDragAndDrop(listEl) {
      let draggedIndex = null;
      const items = listEl.querySelectorAll('[data-queue-index]');
      items.forEach((item) => {
        item.addEventListener('dragstart', (e) => {
          draggedIndex = parseInt(item.getAttribute('data-queue-index'), 10);
          item.classList.add('opacity-50');
          if (e.dataTransfer) {
            e.dataTransfer.effectAllowed = 'move';
          }
        });
        item.addEventListener('dragend', () => {
          item.classList.remove('opacity-50');
        });
        item.addEventListener('dragover', (e) => {
          e.preventDefault();
          if (e.dataTransfer) {
            e.dataTransfer.dropEffect = 'move';
          }
        });
        item.addEventListener('drop', (e) => {
          e.preventDefault();
          const targetIndex = parseInt(item.getAttribute('data-queue-index'), 10);
          if (draggedIndex !== null && !isNaN(targetIndex) && draggedIndex !== targetIndex) {
            this.moveQueueItem(draggedIndex, targetIndex);
          }
        });
      });
    }

    addToQueue(track) {
      if (!track) return;
      this.queue.push(track);
      this._rebuildShuffleQueue();
      this.renderQueueList();
      if (!this.currentTrack || (this.queue.length === 1 && !this.audio.isPlaying)) {
        this.queueIndex = 0;
        this.playTrack(track);
      }
    }

    playNext(track) {
      if (!track) return;
      if (this.queue.length === 0 || this.queueIndex < 0) {
        this.queue.push(track);
        this.queueIndex = 0;
        this._rebuildShuffleQueue();
        this.renderQueueList();
        this.playTrack(track);
        return;
      }
      const insertPos = Math.min(this.queue.length, this.queueIndex + 1);
      this.queue.splice(insertPos, 0, track);
      this._rebuildShuffleQueue();
      this.renderQueueList();
      this._showToast(`"${track.title || 'Brano'}" aggiunto come prossimo in coda`, 'info');
    }

    removeFromQueue(index) {
      if (index < 0 || index >= this.queue.length) return;
      this.queue.splice(index, 1);
      if (index < this.queueIndex) {
        this.queueIndex--;
      } else if (index === this.queueIndex) {
        if (this.queue.length > 0) {
          if (this.queueIndex >= this.queue.length) this.queueIndex = 0;
          this.playTrack(this.queue[this.queueIndex]);
        } else {
          this.queueIndex = -1;
          this.currentTrack = null;
          this.audio.pause();
        }
      }
      this._rebuildShuffleQueue();
      this.renderQueueList();
    }

    clearQueue() {
      if (this.currentTrack) {
        this.queue = [this.currentTrack];
        this.queueIndex = 0;
      } else {
        this.queue = [];
        this.queueIndex = -1;
      }
      this._rebuildShuffleQueue();
      this.renderQueueList();
    }

    moveQueueItem(fromIndex, toIndex) {
      if (fromIndex < 0 || fromIndex >= this.queue.length) return;
      if (toIndex < 0 || toIndex >= this.queue.length) return;
      const [item] = this.queue.splice(fromIndex, 1);
      this.queue.splice(toIndex, 0, item);

      // Preserve current track pointer
      if (this.queueIndex === fromIndex) {
        this.queueIndex = toIndex;
      } else if (fromIndex < this.queueIndex && toIndex >= this.queueIndex) {
        this.queueIndex--;
      } else if (fromIndex > this.queueIndex && toIndex <= this.queueIndex) {
        this.queueIndex++;
      }

      this._rebuildShuffleQueue();
      this.renderQueueList();
    }

    playQueueTrack(index) {
      if (index < 0 || index >= this.queue.length) return;
      this.queueIndex = index;
      this.playTrack(this.queue[index]);
    }

    async triggerAutoplay(seedTrack) {
      if (!seedTrack || this._isLoadingAutoplay) return;
      this._isLoadingAutoplay = true;
      try {
        const radioData = await this.api.fetchTrackRadio(seedTrack, 20);
        // Il client API restituisce un array puro; accettiamo anche { tracks: [...] } per robustezza.
        const radioTracks = Array.isArray(radioData)
          ? radioData
          : (radioData && Array.isArray(radioData.tracks) ? radioData.tracks : []);
        if (radioTracks.length > 0) {
          const existingIds = new Set(this.queue.map(t => String(t.id)));
          const newTracks = radioTracks.filter(t => !existingIds.has(String(t.id)));
          if (newTracks.length > 0) {
            const wasAtEnd = this.queueIndex >= this.queue.length - 1;
            this.queue.push(...newTracks);
            this._rebuildShuffleQueue();
            this.renderQueueList();

            // Se eravamo alla fine della coda e la riproduzione è ferma o non avviata, avanza
            const isStopped = !this.audio || (!this.audio.isPlaying && (this.audio.currentTime || 0) === 0);
            if (wasAtEnd && (isStopped || this.queueIndex === this.queue.length - newTracks.length - 1)) {
              this.nextTrack();
            }
          }
        }
      } catch (err) {
        console.warn('[Sonora] Autoplay radio fetch failed:', err);
      } finally {
        this._isLoadingAutoplay = false;
      }
    }

    // =========================================================================
    // SLEEP TIMER WITH GRADUAL VOLUME FADE-OUT
    // =========================================================================

    openSleepTimerModal() {
      const modal = document.getElementById('sleep-timer-modal');
      if (modal) modal.classList.remove('hidden');
    }

    closeSleepTimerModal() {
      const modal = document.getElementById('sleep-timer-modal');
      if (modal) modal.classList.add('hidden');
    }

    setSleepTimer(minutes, endOfTrack = false) {
      if (this.audio && typeof this.audio.setSleepTimer === 'function') {
        this.audio.setSleepTimer(minutes, endOfTrack);
      }
      this.closeSleepTimerModal();
    }

    _updateSleepTimerUI(status) {
      const statusEl = document.getElementById('sleep-timer-status');
      const badgeEl = document.getElementById('sleep-timer-badge');
      const bottomBtn = document.getElementById('btn-bottom-sleep-timer');

      if (!status || !status.active) {
        if (statusEl) statusEl.textContent = 'Disattivato';
        if (badgeEl) badgeEl.classList.add('hidden');
        if (bottomBtn) {
          bottomBtn.classList.remove('text-emerald-400');
          bottomBtn.setAttribute('data-tooltip', 'Sleep Timer');
        }
        return;
      }

      if (badgeEl) badgeEl.classList.remove('hidden');
      if (bottomBtn) bottomBtn.classList.add('text-emerald-400');

      if (status.endOfTrack) {
        const text = 'A fine brano';
        if (statusEl) statusEl.textContent = text;
        if (bottomBtn) bottomBtn.setAttribute('data-tooltip', `Sleep Timer: ${text}`);
      } else {
        const totalSec = Math.max(0, Math.ceil(status.remainingMs / 1000));
        const m = Math.floor(totalSec / 60);
        const s = totalSec % 60;
        const text = `${m}:${s < 10 ? '0' : ''}${s}`;
        if (statusEl) statusEl.textContent = `Attivo (${text})`;
        if (bottomBtn) bottomBtn.setAttribute('data-tooltip', `Sleep Timer: ${text}`);
      }
    }

    // =========================================================================
    // SYNCED LYRICS (LRC)
    // =========================================================================

    async loadLyricsForTrack(track) {
      if (!track) return;
      this.lyrics.reset();

      // Restore track-isolated lyrics offset
      const trackOffsetKey = track.id ? `sonora_lyrics_offset_${track.id}` : null;
      this.lyricsOffsetMs = trackOffsetKey ? Number(localStorage.getItem(trackOffsetKey) || 0) : 0;
      if (this.lyrics) this.lyrics.setManualOffset(this.lyricsOffsetMs);
      const disp = document.getElementById('lyrics-offset-display');
      if (disp) {
        disp.textContent = `${this.lyricsOffsetMs > 0 ? '+' : ''}${(this.lyricsOffsetMs / 1000).toFixed(2)}s`;
      }

      // Update drawer / fullview header
      const titleEl = document.getElementById('lyrics-track-title');
      const artistEl = document.getElementById('lyrics-track-artist');
      if (titleEl) titleEl.textContent = track.title;
      if (artistEl) artistEl.textContent = track.artist;

      const previewEl = document.getElementById('drawer-lyrics-preview');
      if (previewEl) previewEl.textContent = 'Caricamento testi...';

      // Update fullscreen modal header & ambient backdrop
      const fsTitle = document.getElementById('lyrics-fs-title');
      const fsArtist = document.getElementById('lyrics-fs-artist');
      const fsCover = document.getElementById('lyrics-fs-cover');
      const backdrop = document.getElementById('lyrics-ambient-backdrop');
      const coverUrl = track.coverUrl || track.cover || 'logo.png';

      if (fsTitle) fsTitle.textContent = track.title;
      if (fsArtist) fsArtist.textContent = track.artist;
      if (fsCover) fsCover.src = coverUrl;
      if (backdrop) backdrop.style.backgroundImage = `url('${coverUrl}')`;

      try {
        const q = new URLSearchParams({
          title: track.title,
          artist: track.artist,
          duration: String(track.durationSeconds || track.duration || 0)
        });
        if (track.id) q.set('id', String(track.id));
        const res = await this.api.request(`/api/lyrics?${q.toString()}`);
        if (res.ok) {
          const data = await res.json();
          if (data && (data.lrc || data.lyrics)) {
            this.lyrics.parse(data.lrc || data.lyrics);
            this.lyrics.render();
            if (previewEl) previewEl.textContent = '♪ Testo sincronizzato pronto';
            return;
          }
        }
      } catch (e) {
        console.warn('[Sonora] Failed fetching synced lyrics:', e);
      }

      // Empty state
      this.lyrics.render();
      if (previewEl) previewEl.textContent = 'Testo non disponibile';
    }

    // =========================================================================
    // SONORA PARTY REAL-TIME WEBSOCKET
    // =========================================================================

    _bindPartyCallbacks() {
      this.party.onRoomJoined = (roomData) => {
        const statusEl = document.getElementById('party-status-box');
        if (statusEl) {
          statusEl.classList.remove('hidden');
          statusEl.innerHTML = `Connesso alla stanza: <strong>${roomData.roomCode}</strong> (${roomData.isHost ? 'Host 👑' : 'Ospite'})`;
        }
        this._renderPartyView();
      };

      this.party.onPlaybackSync = async (syncData) => {
        // If listenAlongEnabled is false (silent remote control mode), don't play locally
        if (!syncData.listenAlong) {
          return;
        }

        this._isRemoteSyncing = true;
        if (this._remoteSyncTimer) {
          clearTimeout(this._remoteSyncTimer);
          this._remoteSyncTimer = null;
        }

        try {
          if (syncData.track && (!this.audio.currentTrack || this.audio.currentTrack.id !== syncData.track.id)) {
            await this.playTrack(syncData.track);
          }

          if (syncData.isPlaying && !this.audio.isPlaying) {
            await this.audio.resume();
          } else if (!syncData.isPlaying && this.audio.isPlaying) {
            this.audio.pause();
          }

          // Remote STOP first-class: l'host ha fermato la riproduzione a inizio traccia.
          // Azzera la posizione e metti in pausa SENZA dipendere dal delta > 1.2s.
          const currentPos = this.audio.currentTime || 0;
          const remotePos = Number(syncData.position || 0);
          const isRemoteStop = !syncData.isPlaying && remotePos <= 0.05;
          if (isRemoteStop) {
            this.audio.pause();
            if (currentPos !== 0) {
              this.audio.seek(0);
            }
          } else {
            // Clock-aligned seek check: if delta > 1.2s, adjust seek
            const delta = Math.abs(currentPos - remotePos);
            if (delta > 1.2) {
              this.audio.seek(remotePos);
            }
          }
        } catch (syncErr) {
          console.warn('[Sonora Party] Errore sincronizzazione locale:', syncErr);
        } finally {
          this._remoteSyncTimer = setTimeout(() => {
            this._isRemoteSyncing = false;
            this._remoteSyncTimer = null;
          }, 600);
        }
      };

      this.party.onParticipantsChanged = (participants) => {
        this._renderPartyParticipants(participants);
      };

      this.party.onQueueUpdated = (queue) => {
        this._renderPartySharedQueue(queue);
      };

      this.party.onConnectionStatus = (status) => {
        console.log('[Sonora Party Status]:', status);
      };

      this.party.onError = (err) => {
        alert(err.message || 'Errore Sonora Party');
      };
    }

    _bindPartyPinInputs() {
      const boxes = [];
      for (let i = 0; i < 6; i++) {
        const box = document.getElementById(`party-pin-${i}`);
        if (box) boxes.push(box);
      }
      if (boxes.length === 0) return;

      boxes.forEach((box, idx) => {
        box.addEventListener('input', () => {
          const val = (box.value || '').toUpperCase();
          box.value = val.slice(-1);
          this._syncPartyPinToHidden();
          if (box.value && idx < boxes.length - 1) {
            boxes[idx + 1].focus();
            if (typeof boxes[idx + 1].select === 'function') boxes[idx + 1].select();
          }
        });

        box.addEventListener('keydown', (e) => {
          if (e.key === 'Backspace' && !box.value && idx > 0) {
            boxes[idx - 1].focus();
            if (typeof boxes[idx - 1].select === 'function') boxes[idx - 1].select();
          } else if (e.key === 'ArrowLeft' && idx > 0) {
            boxes[idx - 1].focus();
          } else if (e.key === 'ArrowRight' && idx < boxes.length - 1) {
            boxes[idx + 1].focus();
          } else if (e.key === 'Enter') {
            this.joinPartyRoom();
          }
        });

        box.addEventListener('paste', (e) => {
          e.preventDefault();
          const pasteData = (e.clipboardData || (typeof window !== 'undefined' ? window.clipboardData : null))?.getData('text') || '';
          const clean = pasteData.replace(/[^a-zA-Z0-9]/g, '').toUpperCase().slice(0, 6);
          if (!clean) return;
          for (let i = 0; i < boxes.length; i++) {
            boxes[i].value = clean[i] || '';
          }
          this._syncPartyPinToHidden();
          const targetIdx = Math.min(clean.length, boxes.length - 1);
          boxes[targetIdx].focus();
        });
      });
    }

    _syncPartyPinToHidden() {
      let pin = '';
      for (let i = 0; i < 6; i++) {
        const box = document.getElementById(`party-pin-${i}`);
        if (box && box.value) pin += box.value;
      }
      const hiddenInput = document.getElementById('party-room-code-input');
      if (hiddenInput) hiddenInput.value = pin;
      return pin;
    }

    getPartyPinValue() {
      const pin = this._syncPartyPinToHidden();
      if (pin && pin.length > 0) return pin;
      return document.getElementById('party-room-code-input')?.value || '';
    }

    async createPartyRoom() {
      try {
        if (this.api) {
          this.party.token = this.api.token || '';
          if (this.api.user) {
            this.party.userId = this.api.user.id || this.party.userId;
            this.party.displayName = this.api.user.username || this.party.displayName;
          }
        }
        if (this.audio && this.audio.currentTrack) {
          this.party.isPlaying = Boolean(this.audio.isPlaying);
          this.party.playbackPosition = Number(
            (typeof this.audio.getCurrentTime === 'function' ? this.audio.getCurrentTime() : this.audio.currentTime) || 0
          );
        }
        const code = await this.party.createRoom(null, this.audio.currentTrack);
        this.switchView('party');
      } catch (e) {
        this._showToast('Errore creazione stanza: ' + e.message, 'error');
      }
    }

    async joinPartyRoom(code) {
      const input = (code || this.getPartyPinValue() || '').trim().toUpperCase();
      if (!input) {
        this._showToast('Inserisci il codice stanza a 6 caratteri', 'warning');
        return;
      }
      try {
        if (this.api) {
          this.party.token = this.api.token || '';
          if (this.api.user) {
            this.party.userId = this.api.user.id || this.party.userId;
            this.party.displayName = this.api.user.username || this.party.displayName;
          }
        }
        await this.party.joinRoom(input);
        this.closePartyModal();
        this.switchView('party');
      } catch (e) {
        this._showToast('Errore accesso stanza: ' + e.message, 'error');
      }
    }

    leaveParty() {
      this.party.leaveRoom();
      const statusEl = document.getElementById('party-status-box');
      if (statusEl) statusEl.classList.add('hidden');
      this.switchView('discover');
    }

    /**
     * Generates a shareable Sonora Party invite URL.
     */
    getPartyInviteUrl() {
      if (!this.party || !this.party.roomCode) return '';
      const origin = (typeof window !== 'undefined' && window.location && window.location.origin) ? window.location.origin : 'https://api.example.com';
      const pathname = (typeof window !== 'undefined' && window.location && window.location.pathname) ? window.location.pathname : '/player.html';
      return `${origin}${pathname}?party=${encodeURIComponent(this.party.roomCode)}`;
    }

    /**
     * Copies the party invite URL to clipboard with fallback.
     */
    async copyPartyInviteLink() {
      const url = this.getPartyInviteUrl();
      if (!url) return;
      let copied = false;
      if (typeof navigator !== 'undefined' && navigator.clipboard && navigator.clipboard.writeText) {
        try {
          await navigator.clipboard.writeText(url);
          copied = true;
        } catch (_) {}
      }
      if (!copied && typeof document !== 'undefined') {
        try {
          const input = document.createElement('input');
          input.value = url;
          document.body.appendChild(input);
          input.select();
          document.execCommand('copy');
          document.body.removeChild(input);
          copied = true;
        } catch (_) {}
      }
      if (typeof this.showToast === 'function') {
        this.showToast('Link Sonora Party copiato negli appunti!');
      } else {
        alert('Link Sonora Party copiato!');
      }
    }

    /**
     * Toggles the display of the vector SVG QR Code in Sonora Party view.
     */
    togglePartyQrCode() {
      const card = document.getElementById('party-qr-card');
      const container = document.getElementById('party-qr-container');
      const btnLabel = document.getElementById('party-qr-btn-label');
      if (!card) return;
      const isHidden = card.classList.contains('hidden');
      if (isHidden) {
        card.classList.remove('hidden');
        if (btnLabel) btnLabel.textContent = 'Nascondi QR';
        if (container && this.party && this.party.roomCode) {
          const url = this.getPartyInviteUrl();
          const svg = PartyClient.generateQrSvg(url, { size: 180, margin: 2 });
          container.innerHTML = svg;
        }
      } else {
        card.classList.add('hidden');
        if (btnLabel) btnLabel.textContent = 'Mostra QR Code';
      }
    }

    /**
     * Checks for pending party invitations for the current user and displays notification banner.
     */
    async checkPendingPartyInvitations() {
      if (!this.api || !this.api.token) return;
      try {
        const res = await this.api.getPendingPartyInvitations();
        if (res && res.invitations && res.invitations.length > 0) {
          const first = res.invitations[0];
          this._showPartyInviteBanner(first);
        }
      } catch (_) {}
    }

    _showPartyInviteBanner(invitation) {
      const banner = document.getElementById('party-invite-notification');
      if (!banner) return;
      const senderEl = document.getElementById('party-invite-sender');
      const roomEl = document.getElementById('party-invite-room');
      if (senderEl) senderEl.textContent = invitation.sender_display_name || invitation.sender_username || 'Un amico';
      if (roomEl) roomEl.textContent = invitation.room_code || '';
      banner.dataset.invitationId = invitation.id;
      banner.dataset.roomCode = invitation.room_code;
      banner.classList.remove('hidden');
    }

    /**
     * Accepts or declines a pending party invitation.
     */
    async respondToPartyInvitation(action) {
      const banner = document.getElementById('party-invite-notification');
      if (!banner) return;
      const invId = banner.dataset.invitationId;
      const roomCode = banner.dataset.roomCode;
      banner.classList.add('hidden');
      if (!invId) return;

      try {
        await this.api.respondPartyInvitation(invId, action);
        if (action === 'accept' && roomCode) {
          await this.joinPartyRoom(roomCode);
        }
      } catch (err) {
        console.warn('[Party Invites] Errore risposta invito:', err);
      }
    }

    promptAddCurrentTrackToParty() {
      if (!this.party || !this.party.roomCode) {
        alert('Devi essere in una stanza Sonora Party per aggiungere brani.');
        return;
      }
      const trackToAdd = this.currentTrack || this.audio.currentTrack;
      if (!trackToAdd) {
        alert('Nessun brano in riproduzione da aggiungere alla stanza.');
        return;
      }
      const ok = this.party.addTrackToQueue(trackToAdd);
      if (ok === false && !this.party.isHost && !this.party.allowGuestControls) {
        alert('Solo l\'host può modificare la coda condivisa.');
      }
    }

    removePartyQueueTrack(queueItemId) {
      if (!this.party) return;
      this.party.removeTrackFromQueue(queueItemId);
    }

    movePartyQueueTrack(fromIndex, toIndex) {
      if (!this.party) return;
      this.party.moveQueueItem(fromIndex, toIndex);
    }

    playPartyQueueTrack(queueItemId) {
      if (!this.party) return;
      const item = (this.party.sharedQueue || []).find(q => (q.queueItemId === queueItemId || q.id === queueItemId));
      if (item) {
        const track = item.track || item;
        this.playTrack(track);
      }
    }

    // =========================================================================
    // EXPLORE, CHARTS & SEARCH
    // =========================================================================

    async loadCharts(country = 'IT') {
      const cleanCountry = (country || 'IT').toUpperCase();
      this.currentChartCountry = cleanCountry;
      const grid = document.getElementById('italian-charts-grid');
      if (!grid) return;

      const btnIt = document.getElementById('btn-chart-it');
      const btnGlobal = document.getElementById('btn-chart-global');
      if (btnIt && btnGlobal) {
        if (cleanCountry === 'IT') {
          btnIt.className = 'px-3 py-1.5 rounded-lg bg-emerald-500 text-black font-bold flex items-center gap-1.5';
          btnGlobal.className = 'px-3 py-1.5 rounded-lg text-white/60 hover:text-white flex items-center gap-1.5';
        } else {
          btnGlobal.className = 'px-3 py-1.5 rounded-lg bg-emerald-500 text-black font-bold flex items-center gap-1.5';
          btnIt.className = 'px-3 py-1.5 rounded-lg text-white/60 hover:text-white flex items-center gap-1.5';
        }
      }

      const badgeText = document.getElementById('charts-badge-text');
      const subHeadingText = document.getElementById('charts-subheading-text');
      if (badgeText) {
        badgeText.textContent = cleanCountry === 'IT' ? 'LIVE IT' : 'LIVE GLOBAL';
      }
      if (subHeadingText) {
        subHeadingText.textContent = cleanCountry === 'IT'
          ? 'Classifica ufficiale Deezer Italia (ID 1116187241) • 50 brani completi'
          : 'Classifica ufficiale Deezer Global (ID 3155776842) • 50 brani completi';
      }

      if (global.UIEnhancements && typeof global.UIEnhancements.renderSkeletonRows === 'function') {
        global.UIEnhancements.renderSkeletonRows('italian-charts-grid', 6);
      } else {
        grid.innerHTML = '<div class="col-span-1 md:col-span-2 lg:col-span-3 text-center py-8 text-white/40"><i data-lucide="loader-2" class="w-6 h-6 animate-spin mx-auto mb-2 text-emerald-400"></i>Caricamento Top Classifiche...</div>';
      }
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();

      try {
        const tracks = await this.api.getCharts(cleanCountry);
        if (this.currentChartCountry !== cleanCountry) return;

        if (!tracks || tracks.length === 0) {
          grid.innerHTML = `
            <div class="col-span-1 md:col-span-2 lg:col-span-3 text-center py-8 text-white/50 space-y-3">
              <p class="text-sm">Nessun brano disponibile per questa classifica.</p>
              <button type="button" onclick="sonoraApp.loadCharts('${cleanCountry}')" class="px-4 py-2 rounded-xl bg-white/10 hover:bg-white/15 text-emerald-400 font-bold text-xs transition-all inline-flex items-center gap-2">
                <i data-lucide="refresh-cw" class="w-3.5 h-3.5"></i>
                Riprova
              </button>
            </div>
          `;
          if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
          return;
        }

        grid.innerHTML = '';
        tracks.slice(0, 50).forEach((track, index) => {
          const card = this._createTrackCard(track, index + 1, tracks);
          grid.appendChild(card);
        });

        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      } catch (err) {
        if (this.currentChartCountry !== cleanCountry) return;
        console.error('[Sonora] Load charts failed:', err);
        grid.innerHTML = `
          <div class="col-span-1 md:col-span-2 lg:col-span-3 text-center py-8 text-rose-400 space-y-3">
            <p class="text-sm">Impossibile caricare la classifica. Riprova più tardi.</p>
            <button type="button" onclick="sonoraApp.loadCharts('${cleanCountry}')" class="px-4 py-2 rounded-xl bg-white/10 hover:bg-white/15 text-white font-bold text-xs transition-all inline-flex items-center gap-2">
              <i data-lucide="refresh-cw" class="w-3.5 h-3.5"></i>
              Riprova
            </button>
          </div>
        `;
        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      }
    }

    renderGuestDailyMixesBanner() {
      const grid = document.getElementById('daily-mixes-grid');
      if (!grid) return;

      grid.innerHTML = `
        <div class="col-span-1 sm:col-span-2 lg:col-span-4 relative overflow-hidden rounded-3xl p-6 sm:p-8 bg-gradient-to-r from-emerald-950/40 via-white/[0.03] to-white/[0.01] border border-white/[0.08] shadow-2xl backdrop-blur-xl" style="overflow: clip; contain: paint;">
          <div class="absolute right-0 top-0 w-64 h-64 bg-emerald-500/10 rounded-full blur-3xl pointer-events-none"></div>
          <div class="relative z-10 flex flex-col md:flex-row items-start md:items-center justify-between gap-6">
            <div class="space-y-2 max-w-2xl">
              <div class="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-emerald-500/10 border border-emerald-500/20 text-emerald-400 text-[11px] font-bold tracking-wide uppercase">
                <i data-lucide="sparkles" class="w-3.5 h-3.5"></i>
                <span>Personalizzazione Sonora</span>
              </div>
              <h4 class="text-xl sm:text-2xl font-black text-white tracking-tight">I tuoi Mix Quotidiani ti aspettano</h4>
              <p class="text-xs sm:text-sm text-white/60 leading-relaxed">
                Accedi o crea un account gratuito per sbloccare 4 playlist dinamiche generate ogni giorno con intelligenza sui tuoi generi e artisti preferiti.
              </p>
            </div>
            <div class="flex items-center gap-3 w-full md:w-auto">
              <button type="button" onclick="sonoraApp.openAuthModal()" class="w-full md:w-auto px-6 py-3 rounded-2xl bg-emerald-500 hover:bg-emerald-400 text-black font-black text-xs uppercase tracking-wider transition-all shadow-lg shadow-emerald-500/25 flex items-center justify-center gap-2 btn-press">
                <i data-lucide="log-in" class="w-4 h-4 fill-black"></i>
                <span>Accedi o Registrati</span>
              </button>
            </div>
          </div>
        </div>
      `;
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    // =========================================================================
    // SONORA DAILY MIX ENGINE (Parity with DailyMixCoordinator.kt)
    // =========================================================================

    invalidateDailyMixesCache() {
      this._cachedDailyMixes = null;
      try {
        if (typeof sessionStorage !== 'undefined') {
          sessionStorage.removeItem('sonora_daily_mixes');
        }
      } catch (_) {}
    }

    _getFallbackDailyMixTracks(mIndex) {
      const fallbacks = [
        // Mix 1: Urban & Rap Italiano
        [
          { id: 'dm_fb_1_1', title: 'G63', artist: 'Sfera Ebbasta', duration: 185, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/75f3017d20017de3a022b3c02293ac75/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_1_2', title: '100 Messaggi', artist: 'Lazza', duration: 242, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/4f8c16c79e657f37d547017120e21732/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_1_3', title: 'I P\' ME, TU P\' TE', artist: 'Geolier', duration: 187, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/797851c7f80f9e118663e460d4525b36/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_1_4', title: 'Infinity Love', artist: 'Marracash', duration: 210, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/1e89869c0db662b53cbecd2160db2021/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_1_5', title: 'Malamente', artist: 'Tedua', duration: 198, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/59ddc7d648291539a72737cee984af39/250x250-000000-80-0-0.jpg' }
        ],
        // Mix 2: Pop & Cantautorato
        [
          { id: 'dm_fb_2_1', title: 'Sinceramente', artist: 'Annalisa', duration: 215, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/8f252bcb095a6c5aa956d5c2ce1bf214/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_2_2', title: 'Tuta Gold', artist: 'Mahmood', duration: 177, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/250db37d6ab4242eaa21de5fdc308ced/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_2_3', title: 'Due', artist: 'Elodie', duration: 193, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/3321bb134401072d3203b8fc66a8b69a/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_2_4', title: 'Piccola Stella', artist: 'Ultimo', duration: 232, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/dc066fee1debf372c220a3540226d8b0/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_2_5', title: 'Notti In Bianco', artist: 'Blanco', duration: 176, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/7187701aa7992fc770f66e9a5df741bf/250x250-000000-80-0-0.jpg' }
        ],
        // Mix 3: Hip-Hop & New Wave
        [
          { id: 'dm_fb_3_1', title: 'Eva', artist: 'Kid Yugi', duration: 168, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/c50aab919b3955fd6989a699fd024e04/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_3_2', title: 'Hot Boy', artist: 'Tony Boy', duration: 179, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/4c4786268f4ec65aed6739b8523141b9/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_3_3', title: 'Fame', artist: 'Capo Plaza', duration: 192, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/7e53caad5d69e73742fbbb48533d73fe/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_3_4', title: 'Auto Blu', artist: 'Shiva', duration: 165, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/bbe67da019a27d5d106c809161bfe13f/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_3_5', title: 'Click Boom!', artist: 'Rose Villain', duration: 225, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/22badaf605b38bbb9ee898046b6e386a/250x250-000000-80-0-0.jpg' }
        ],
        // Mix 4: Global Hits & Alt-Pop
        [
          { id: 'dm_fb_4_1', title: 'Birds of a Feather', artist: 'Billie Eilish', duration: 198, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/8eab1a9a644889aabaca1e193e05f984/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_4_2', title: 'Espresso', artist: 'Sabrina Carpenter', duration: 175, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/4a9cdc7737e2a0e59b4917b47884b859/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_4_3', title: 'Die With A Smile', artist: 'Lady Gaga', duration: 251, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/7565262f7661b0d762621a8d69ba6f49/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_4_4', title: 'Blinding Lights', artist: 'The Weeknd', duration: 200, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/581693b4724a7fcfa754455101e13a44/250x250-000000-80-0-0.jpg' },
          { id: 'dm_fb_4_5', title: 'Not Like Us', artist: 'Kendrick Lamar', duration: 274, coverUrl: 'https://cdn-images.dzcdn.net/images/artist/be0a7c550567f4af0ed202d7235b74d6/250x250-000000-80-0-0.jpg' }
        ]
      ];
      return fallbacks[mIndex % 4] || fallbacks[0];
    }

    async loadDailyMixes(force = false) {
      const DAILY_MIX_TTL_MS = 12 * 60 * 60 * 1000;
      const isFresh = (ts) => {
        if (!ts) return false;
        const age = Date.now() - ts;
        if (age < 0 || age > DAILY_MIX_TTL_MS) return false;
        return new Date(ts).toDateString() === new Date().toDateString();
      };

      if (!force && this._cachedDailyMixes && this._cachedDailyMixes.length === 4) {
        if (!this._dailyMixesGeneratedAt || isFresh(this._dailyMixesGeneratedAt)) {
          this.renderDailyMixes(this._cachedDailyMixes);
          return this._cachedDailyMixes;
        }
      }

      if (!force && typeof sessionStorage !== 'undefined') {
        try {
          const cachedRaw = sessionStorage.getItem('sonora_daily_mixes');
          if (cachedRaw) {
            const parsed = JSON.parse(cachedRaw);
            let mixes = null;
            let genAt = null;
            if (Array.isArray(parsed) && parsed.length === 4) {
              mixes = parsed;
            } else if (parsed && typeof parsed === 'object' && Array.isArray(parsed.mixes) && parsed.mixes.length === 4) {
              if (isFresh(parsed.generatedAt)) {
                mixes = parsed.mixes;
                genAt = parsed.generatedAt;
              }
            }
            if (mixes) {
              this._cachedDailyMixes = mixes;
              this._dailyMixesGeneratedAt = genAt || Date.now();
              this._dailyMixesMap = {};
              mixes.forEach(m => { this._dailyMixesMap[m.id] = m; });
              this.renderDailyMixes(mixes);
              return mixes;
            }
          }
        } catch (_) {}
      }

      let likedTracks = [];
      let userPlaylists = [];
      let recentlyPlayed = [];
      let followedArtists = [];
      let topArtistsStats = [];

      try {
        const promises = [
          (this.db && typeof this.db.getLikedTracks === 'function') ? this.db.getLikedTracks() : Promise.resolve([]),
          (this.db && typeof this.db.getUserPlaylists === 'function') ? this.db.getUserPlaylists() : Promise.resolve([]),
          (this.db && typeof this.db.getRecentlyPlayed === 'function') ? this.db.getRecentlyPlayed(100) : Promise.resolve([]),
          (this.db && typeof this.db.getFollowedArtists === 'function') ? this.db.getFollowedArtists() : Promise.resolve([]),
          (this.db && typeof this.db.getTopArtists === 'function') ? this.db.getTopArtists(30) : Promise.resolve([])
        ];
        const results = await Promise.allSettled(promises);
        likedTracks = results[0].status === 'fulfilled' && Array.isArray(results[0].value) ? results[0].value : [];
        userPlaylists = results[1].status === 'fulfilled' && Array.isArray(results[1].value) ? results[1].value : [];
        recentlyPlayed = results[2].status === 'fulfilled' && Array.isArray(results[2].value) ? results[2].value : [];
        followedArtists = results[3].status === 'fulfilled' && Array.isArray(results[3].value) ? results[3].value : [];
        topArtistsStats = results[4].status === 'fulfilled' && Array.isArray(results[4].value) ? results[4].value : [];
      } catch (err) {
        console.warn('[Sonora DailyMix] Error collecting library data:', err);
      }

      const allLibraryTracks = [
        ...likedTracks,
        ...userPlaylists.flatMap(p => p.tracks || []),
        ...recentlyPlayed
      ].filter(t => t && t.title && t.artist && !String(t.artist).toLowerCase().includes('sconosciuto'));

      const userTracksByArtist = new Map();
      for (const t of allLibraryTracks) {
        const normArtist = String(t.artist).toLowerCase().trim();
        if (!normArtist) continue;
        if (!userTracksByArtist.has(normArtist)) userTracksByArtist.set(normArtist, []);
        const list = userTracksByArtist.get(normArtist);
        const tid = String(t.id || t.trackId || `${t.title}_${t.artist}`);
        if (!list.some(existing => String(existing.id || existing.trackId || `${existing.title}_${existing.artist}`) === tid)) {
          list.push(t);
        }
      }

      const followedNames = followedArtists.map(a => typeof a === 'string' ? a : (a.name || '')).filter(Boolean);
      const topStatNames = topArtistsStats.map(a => typeof a === 'string' ? a : (a.name || a.artist || '')).filter(Boolean);

      const candidateNamesSet = new Set([
        ...Array.from(userTracksByArtist.keys()),
        ...followedNames.map(n => n.toLowerCase().trim()),
        ...topStatNames.map(n => n.toLowerCase().trim())
      ]);

      let chartTracks = [];
      if (candidateNamesSet.size < 4 || allLibraryTracks.length < 40) {
        try {
          if (this.api && typeof this.api.getCharts === 'function') {
            const [itCharts, globalCharts] = await Promise.allSettled([
              this.api.getCharts('IT'),
              this.api.getCharts('GLOBAL')
            ]);
            const itList = itCharts.status === 'fulfilled' && Array.isArray(itCharts.value) ? itCharts.value : [];
            const globList = globalCharts.status === 'fulfilled' && Array.isArray(globalCharts.value) ? globalCharts.value : [];
            chartTracks = [...itList, ...globList];
            for (const t of chartTracks) {
              if (!t || !t.artist) continue;
              const normArtist = String(t.artist).toLowerCase().trim();
              if (!candidateNamesSet.has(normArtist)) {
                candidateNamesSet.add(normArtist);
              }
              if (!userTracksByArtist.has(normArtist)) {
                userTracksByArtist.set(normArtist, []);
              }
              const list = userTracksByArtist.get(normArtist);
              const tid = String(t.id || t.trackId || `${t.title}_${t.artist}`);
              if (!list.some(existing => String(existing.id || existing.trackId) === tid)) {
                list.push(t);
              }
            }
          }
        } catch (_) {}
      }

      const now = Date.now();
      const scoredArtists = [];
      for (const normName of candidateNamesSet) {
        if (!normName) continue;
        const artistTracks = userTracksByArtist.get(normName) || [];
        const isFollowed = followedNames.some(f => f.toLowerCase().trim() === normName);
        const likedCount = likedTracks.filter(t => (t.artist || '').toLowerCase().trim() === normName).length;
        const recentMatches = recentlyPlayed.filter(t => (t.artist || '').toLowerCase().trim() === normName);
        const statMatch = topArtistsStats.find(s => (s.name || s.artist || '').toLowerCase().trim() === normName);

        const playCount = statMatch ? (statMatch.playCount || statMatch.count || artistTracks.length) : (recentMatches.length + artistTracks.length);
        const completionCount = statMatch ? Math.max(0, (statMatch.completionCount || (playCount - (statMatch.skipCount || 0)))) : Math.round(playCount * 0.8);
        const skipCount = statMatch ? (statMatch.skipCount || 0) : 0;
        const affinityScore = statMatch ? (statMatch.score || 0.0) : 0.0;
        const recentCount = recentMatches.length;
        const lastPlayedTimestamp = recentMatches.length > 0 ? (recentMatches[0].playedAt || recentMatches[0].timestamp || now) : 0;

        const score = DailyMixScoringEngine.computeArtistScore({
          playCount,
          completionCount,
          skipCount,
          affinityScore,
          recentCount,
          lastPlayedTimestamp,
          isFollowed,
          likedCount,
          nowTimestamp: now
        });

        const displayName = (artistTracks[0] && artistTracks[0].artist) || (normName.charAt(0).toUpperCase() + normName.slice(1));
        scoredArtists.push({
          normName,
          name: displayName,
          score,
          isFollowed,
          tracks: artistTracks
        });
      }

      scoredArtists.sort((a, b) => b.score - a.score);

      // Strict 0% track overlap tracking
      const usedTrackIds = new Set();
      const usedTrackKeys = new Set();

      function isTrackUnique(track) {
        if (!track || !track.title) return false;
        const tid = String(track.id || track.trackId || '');
        if (tid && tid !== 'undefined' && tid !== 'null' && usedTrackIds.has(tid)) return false;
        const normKey = `${String(track.title).toLowerCase().trim()}::${String(track.artist).toLowerCase().trim()}`;
        if (usedTrackKeys.has(normKey)) return false;
        return true;
      }

      function markTrackUsed(track) {
        const tid = String(track.id || track.trackId || '');
        if (tid && tid !== 'undefined' && tid !== 'null') usedTrackIds.add(tid);
        const normKey = `${String(track.title).toLowerCase().trim()}::${String(track.artist).toLowerCase().trim()}`;
        usedTrackKeys.add(normKey);
      }

      // Round-robin cluster distribution
      const clusters = [[], [], [], []];
      scoredArtists.forEach((sa, idx) => {
        clusters[idx % 4].push(sa);
      });

      const mixes = [];
      const TARGET_TRACKS = 20;

      for (let mIndex = 0; mIndex < 4; mIndex++) {
        const cluster = clusters[mIndex];
        const mixTracks = [];

        // 1. Gather tracks from assigned cluster artists
        for (const artistObj of cluster) {
          for (const track of artistObj.tracks) {
            if (isTrackUnique(track)) {
              markTrackUsed(track);
              mixTracks.push(track);
              if (mixTracks.length >= TARGET_TRACKS) break;
            }
          }
          if (mixTracks.length >= TARGET_TRACKS) break;
        }

        // 2. Fill remaining from library & chart pools
        if (mixTracks.length < TARGET_TRACKS) {
          const remainingPool = [...allLibraryTracks, ...chartTracks];
          for (const track of remainingPool) {
            if (isTrackUnique(track)) {
              markTrackUsed(track);
              mixTracks.push(track);
              if (mixTracks.length >= TARGET_TRACKS) break;
            }
          }
        }

        // 3. Complete cold-start fallback filler
        if (mixTracks.length === 0) {
          const fallbackSeed = this._getFallbackDailyMixTracks(mIndex);
          for (const track of fallbackSeed) {
            if (isTrackUnique(track)) {
              markTrackUsed(track);
              mixTracks.push(track);
            }
          }
        }

        const normalizedTracks = mixTracks.map((t, idx) => ({
          ...t,
          id: String(t.id || t.trackId || `dm_${mIndex + 1}_${idx + 1}`),
          position: idx,
          positionKey: (idx + 1) * 1000.0,
          positionUpdatedAt: now,
          addedAt: Number(t.addedAt || now)
        }));

        const distinctArtists = Array.from(new Set(normalizedTracks.map(t => t.artist).filter(Boolean)));
        let subtitle = 'I brani più ascoltati del momento';
        if (distinctArtists.length >= 3) {
          subtitle = `Con ${distinctArtists[0]}, ${distinctArtists[1]}, ${distinctArtists[2]} e altri`;
        } else if (distinctArtists.length === 2) {
          subtitle = `Con ${distinctArtists[0]} e ${distinctArtists[1]}`;
        } else if (distinctArtists.length === 1) {
          subtitle = `Con ${distinctArtists[0]}`;
        }

        const coverUrl = (normalizedTracks[0] && (normalizedTracks[0].coverUrl || normalizedTracks[0].albumCover || normalizedTracks[0].image || (normalizedTracks[0].album && normalizedTracks[0].album.cover_medium))) || 'logo.png';

        mixes.push({
          id: `daily_mix_${mIndex + 1}`,
          num: `0${mIndex + 1}`,
          title: `Mix Quotidiano ${mIndex + 1}`,
          subtitle,
          coverUrl,
          tracks: normalizedTracks,
          isDailyMix: true,
          updatedAt: now,
          createdAt: now
        });
      }

      this._cachedDailyMixes = mixes;
      this._dailyMixesGeneratedAt = now;
      this._dailyMixesMap = {};
      mixes.forEach(m => { this._dailyMixesMap[m.id] = m; });
      try {
        if (typeof sessionStorage !== 'undefined') {
          sessionStorage.setItem('sonora_daily_mixes', JSON.stringify({
            generatedAt: now,
            mixes: mixes
          }));
        }
      } catch (_) {}

      this.renderDailyMixes(mixes);
      return mixes;
    }

    renderDailyMixes(mixes) {
      const container = document.getElementById('daily-mixes-grid');
      if (!container || !Array.isArray(mixes)) return;
      container.innerHTML = mixes.map((mix, index) => {
        const cover = mix.coverUrl || 'logo.png';
        const title = this._escapeHtml(mix.title);
        const subtitle = this._escapeHtml(mix.subtitle);
        return `
          <div class="glass-card group relative p-4 rounded-2xl flex flex-col justify-between hover:bg-white/[0.06] transition-all duration-300 border border-white/[0.05] cursor-pointer" onclick="uiManager.openDailyMix(${index})">
            <div class="relative aspect-video rounded-xl overflow-hidden mb-3 bg-white/[0.02]">
              <img src="${cover}" alt="${title}" class="w-full h-full object-cover group-hover:scale-105 transition-transform duration-500" loading="lazy" onerror="this.onerror=null;this.src='logo.png'">
              <div class="absolute inset-0 bg-gradient-to-t from-black/80 via-black/20 to-transparent"></div>
              <div class="absolute top-2.5 left-2.5 px-2 py-0.5 rounded-md bg-black/60 backdrop-blur-md border border-white/10 text-[10px] font-mono font-bold text-emerald-400">
                MIX ${mix.num}
              </div>
              <button onclick="event.stopPropagation(); uiManager.playDailyMix(${index})" class="absolute bottom-2.5 right-2.5 w-10 h-10 rounded-full bg-emerald-500 text-black flex items-center justify-center shadow-lg shadow-emerald-500/30 opacity-0 group-hover:opacity-100 group-hover:translate-y-0 translate-y-2 transition-all duration-300 hover:scale-105 active:scale-95" title="Riproduci ${title}">
                <i data-lucide="play" class="w-5 h-5 fill-black ml-0.5"></i>
              </button>
            </div>
            <div class="space-y-1">
              <h4 class="text-sm font-bold text-white group-hover:text-emerald-400 transition-colors truncate">${title}</h4>
              <p class="text-xs text-white/50 line-clamp-2">${subtitle}</p>
            </div>
          </div>
        `;
      }).join('');
      if (typeof lucide !== 'undefined' && lucide.createIcons) {
        lucide.createIcons();
      }
    }

    async playDailyMix(index = 0) {
      const idx = typeof index === 'number' ? index : 0;
      let mix = (this._cachedDailyMixes && this._cachedDailyMixes[idx]) ||
                (this._dailyMixesMap && this._dailyMixesMap[`daily_mix_${idx + 1}`]);
      if (!mix || !Array.isArray(mix.tracks) || mix.tracks.length === 0) {
        const loaded = await this.loadDailyMixes(true);
        mix = loaded && loaded[idx];
      }
      if (!mix || !Array.isArray(mix.tracks) || mix.tracks.length === 0) return;
      this.playTrack(mix.tracks[0], mix.tracks, 0);
    }

    async openDailyMix(index = 0) {
      const idx = typeof index === 'number' ? index : 0;
      let mix = (this._cachedDailyMixes && this._cachedDailyMixes[idx]) ||
                (this._dailyMixesMap && this._dailyMixesMap[`daily_mix_${idx + 1}`]);
      if (!mix) {
        const loaded = await this.loadDailyMixes(true);
        mix = loaded && loaded[idx];
      }
      if (!mix) return;
      await this.openPlaylistView(mix.id);
    }

    // =========================================================================
    // SEARCH & SFOGLIA TUTTO (Parity with Android SearchScreen.kt)
    // =========================================================================

    initSearchHome() {
      this.renderSearchHome();
    }

    getRecentSearches() {
      try {
        const raw = localStorage.getItem('sonora_recent_searches');
        return raw ? JSON.parse(raw) : [];
      } catch (_) {
        return [];
      }
    }

    addRecentSearch(item) {
      if (!item) return;
      const recents = this.getRecentSearches().filter(r => {
        if (item.id && r.id === item.id) return false;
        if (item.query && r.query && r.query.toLowerCase() === item.query.toLowerCase()) return false;
        return true;
      });
      recents.unshift(item);
      try {
        localStorage.setItem('sonora_recent_searches', JSON.stringify(recents.slice(0, 12)));
      } catch (_) {}
      this.renderRecentSearches();
    }

    removeRecentSearch(itemId) {
      const recents = this.getRecentSearches().filter(r => r.id !== itemId && r.query !== itemId);
      try {
        localStorage.setItem('sonora_recent_searches', JSON.stringify(recents));
      } catch (_) {}
      this.renderRecentSearches();
    }

    clearAllRecentSearches() {
      try {
        localStorage.removeItem('sonora_recent_searches');
      } catch (_) {}
      this.renderRecentSearches();
    }

    renderRecentSearches() {
      const section = document.getElementById('search-recent-section');
      const container = document.getElementById('search-recent-chips');
      if (!section || !container) return;

      const recents = this.getRecentSearches();
      if (recents.length === 0) {
        section.classList.add('hidden');
        container.innerHTML = '';
        return;
      }

      section.classList.remove('hidden');
      container.innerHTML = '';

      recents.forEach(item => {
        const chip = document.createElement('div');
        chip.className = 'glass-card px-3.5 py-1.5 rounded-full flex items-center gap-2 text-xs font-semibold text-white/80 hover:text-white cursor-pointer group transition-all hover:bg-white/10';
        
        const isTrack = item.type === 'track';
        const label = item.title || item.query || 'Recente';
        const displayLabel = isTrack ? `${item.artist} - ${item.title}` : label;

        chip.innerHTML = `
          <i data-lucide="${isTrack ? 'music' : 'clock'}" class="w-3.5 h-3.5 text-white/40 group-hover:text-emerald-400"></i>
          <span class="truncate max-w-[180px]">${this._escapeHtml(displayLabel)}</span>
          <button class="w-4 h-4 rounded-full flex items-center justify-center text-white/30 hover:text-rose-400 hover:bg-white/10 ml-0.5" title="Rimuovi">
            <i data-lucide="x" class="w-3 h-3"></i>
          </button>
        `;

        chip.onclick = (e) => {
          if (e.target.closest('button')) {
            e.stopPropagation();
            this.removeRecentSearch(item.id || item.query);
            return;
          }
          if (isTrack) {
            this.playTrack(item);
          } else {
            const input = document.getElementById('global-search-input');
            if (input) input.value = item.query;
            this.handleSearchInput(item.query, true);
          }
        };

        container.appendChild(chip);
      });

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    renderSearchHome() {
      this.renderRecentSearches();

      const genresGrid = document.getElementById('search-genres-grid');
      const moodsGrid = document.getElementById('search-moods-grid');
      const decadesGrid = document.getElementById('search-decades-grid');

      const genres = [
        { name: "Hip Hop", grad: "from-rose-600 to-amber-700", icon: "music" },
        { name: "Pop", grad: "from-purple-600 to-indigo-800", icon: "sparkles" },
        { name: "R&B / Soul", grad: "from-amber-600 to-orange-800", icon: "disc" },
        { name: "Rock & Indie", grad: "from-red-700 to-rose-950", icon: "guitar" },
        { name: "Musica dance ed elettronica", grad: "from-cyan-600 to-blue-800", icon: "zap" },
        { name: "Latin", grad: "from-orange-500 to-rose-600", icon: "flame" },
        { name: "Country", grad: "from-yellow-700 to-amber-900", icon: "compass" },
        { name: "Jazz", grad: "from-indigo-600 to-violet-900", icon: "music-2" },
        { name: "Reggae", grad: "from-emerald-600 to-green-800", icon: "sun" },
        { name: "Classica", grad: "from-slate-700 to-zinc-900", icon: "award" },
        { name: "Metal", grad: "from-neutral-800 to-black", icon: "radio" },
        { name: "Blues", grad: "from-blue-700 to-indigo-900", icon: "headphones" },
        { name: "K-Pop", grad: "from-fuchsia-600 to-pink-700", icon: "heart" },
        { name: "Afrobeats", grad: "from-emerald-500 to-amber-600", icon: "globe" },
        { name: "Italiana", grad: "from-emerald-600 to-rose-700", icon: "flag" }
      ];

      const moods = [
        { name: "Allenamento", grad: "from-orange-600 to-red-700", icon: "activity" },
        { name: "Festa", grad: "from-pink-600 to-purple-800", icon: "party-popper" },
        { name: "Relax", grad: "from-teal-600 to-cyan-800", icon: "coffee" },
        { name: "In Viaggio", grad: "from-blue-600 to-indigo-800", icon: "car" },
        { name: "Focus & Studio", grad: "from-violet-600 to-purple-900", icon: "book-open" },
        { name: "Dormire", grad: "from-slate-800 to-blue-950", icon: "moon" },
        { name: "Benessere", grad: "from-emerald-700 to-teal-900", icon: "heart-pulse" },
        { name: "Per i DJ", grad: "from-yellow-600 to-amber-800", icon: "sliders" }
      ];

      const decades = [
        { name: "1960s", grad: "from-amber-700 to-stone-900" },
        { name: "1970s", grad: "from-orange-700 to-amber-950" },
        { name: "1980s", grad: "from-pink-600 to-purple-900" },
        { name: "1990s", grad: "from-cyan-600 to-blue-900" },
        { name: "2000s", grad: "from-emerald-600 to-teal-900" },
        { name: "2010s", grad: "from-indigo-600 to-violet-900" },
        { name: "2020s", grad: "from-fuchsia-600 to-rose-900" }
      ];

      const createCard = (item, type = 'GENERE MUSICALE') => {
        const card = document.createElement('div');
        card.className = `category-browse-card bg-gradient-to-br ${item.grad}`;
        card.innerHTML = `
          <h4>${item.name}</h4>
          ${item.icon ? `<i data-lucide="${item.icon}" class="category-icon w-12 h-12 text-white"></i>` : ''}
        `;
        card.onclick = () => this.selectCategory(item.name, { ...item, type });
        return card;
      };

      if (genresGrid && genresGrid.children.length === 0) {
        genres.forEach(g => genresGrid.appendChild(createCard(g, 'GENERE MUSICALE')));
      }
      if (moodsGrid && moodsGrid.children.length === 0) {
        moods.forEach(m => moodsGrid.appendChild(createCard(m, 'MOOD & ATTIVITÀ')));
      }
      if (decadesGrid && decadesGrid.children.length === 0) {
        decades.forEach(d => decadesGrid.appendChild(createCard(d, 'EPOCA MUSICALE')));
      }

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    selectCategory(categoryName, categoryMeta = null) {
      this.openCategoryView(categoryName, categoryMeta);
    }

    _lookupCategoryMeta(name) {
      const gMap = {
        "Hip Hop": { grad: "from-rose-600 to-amber-700", icon: "music", type: "GENERE MUSICALE" },
        "Pop": { grad: "from-purple-600 to-indigo-800", icon: "sparkles", type: "GENERE MUSICALE" },
        "R&B / Soul": { grad: "from-amber-600 to-orange-800", icon: "disc", type: "GENERE MUSICALE" },
        "Rock & Indie": { grad: "from-red-700 to-rose-950", icon: "guitar", type: "GENERE MUSICALE" },
        "Musica dance ed elettronica": { grad: "from-cyan-600 to-blue-800", icon: "zap", type: "GENERE MUSICALE" },
        "Latin": { grad: "from-orange-500 to-rose-600", icon: "flame", type: "GENERE MUSICALE" },
        "Country": { grad: "from-yellow-700 to-amber-900", icon: "compass", type: "GENERE MUSICALE" },
        "Jazz": { grad: "from-indigo-600 to-violet-900", icon: "music-2", type: "GENERE MUSICALE" },
        "Reggae": { grad: "from-emerald-600 to-green-800", icon: "sun", type: "GENERE MUSICALE" },
        "Classica": { grad: "from-slate-700 to-zinc-900", icon: "award", type: "GENERE MUSICALE" },
        "Metal": { grad: "from-neutral-800 to-black", icon: "radio", type: "GENERE MUSICALE" },
        "Blues": { grad: "from-blue-700 to-indigo-900", icon: "headphones", type: "GENERE MUSICALE" },
        "K-Pop": { grad: "from-fuchsia-600 to-pink-700", icon: "heart", type: "GENERE MUSICALE" },
        "Afrobeats": { grad: "from-emerald-500 to-amber-600", icon: "globe", type: "GENERE MUSICALE" },
        "Italiana": { grad: "from-emerald-600 to-rose-700", icon: "flag", type: "GENERE MUSICALE" },
        "Allenamento": { grad: "from-orange-600 to-red-700", icon: "activity", type: "MOOD & ATTIVITÀ" },
        "Festa": { grad: "from-pink-600 to-purple-800", icon: "party-popper", type: "MOOD & ATTIVITÀ" },
        "Relax": { grad: "from-teal-600 to-cyan-800", icon: "coffee", type: "MOOD & ATTIVITÀ" },
        "In Viaggio": { grad: "from-blue-600 to-indigo-800", icon: "car", type: "MOOD & ATTIVITÀ" },
        "Focus & Studio": { grad: "from-violet-600 to-purple-900", icon: "book-open", type: "MOOD & ATTIVITÀ" },
        "Dormire": { grad: "from-slate-800 to-blue-950", icon: "moon", type: "MOOD & ATTIVITÀ" },
        "Benessere": { grad: "from-emerald-700 to-teal-900", icon: "heart-pulse", type: "MOOD & ATTIVITÀ" },
        "Per i DJ": { grad: "from-yellow-600 to-amber-800", icon: "sliders", type: "MOOD & ATTIVITÀ" }
      };
      if (gMap[name]) return gMap[name];
      if (typeof name === 'string' && name.endsWith('s') && /\d{4}/.test(name)) {
        return { grad: "from-cyan-600 to-blue-900", icon: "calendar", type: "EPOCA MUSICALE" };
      }
      return { grad: "from-emerald-600 to-cyan-800", icon: "music", type: "CATEGORIA" };
    }

    async openCategoryView(categoryName, meta = null, pushToStack = true) {
      if (!categoryName) return;
      if (!meta) {
        meta = this._lookupCategoryMeta(categoryName);
      }

      this._currentCategoryName = categoryName;
      this._currentCategoryMeta = meta;

      this.switchView('category', { categoryName, meta }, pushToStack);

      if (typeof window !== 'undefined' && window.location) {
        try {
          history.replaceState(null, '', `#category/${encodeURIComponent(categoryName)}`);
        } catch (_) {}
      }

      const titleEl = document.getElementById('category-title');
      const badgeEl = document.getElementById('category-type-badge');
      const subtitleEl = document.getElementById('category-subtitle');
      const heroBg = document.getElementById('category-hero-bg');
      const heroIcon = document.getElementById('category-hero-icon');
      const tracksList = document.getElementById('category-tracks-list');
      const playlistsGrid = document.getElementById('category-playlists-grid');
      const tracksCount = document.getElementById('category-tracks-count');
      const playlistsCount = document.getElementById('category-playlists-count');

      if (titleEl) titleEl.textContent = categoryName;
      if (badgeEl) badgeEl.textContent = meta.type || 'GENERE MUSICALE';
      if (subtitleEl) subtitleEl.textContent = meta.subtitle || `Esplora i brani più popolari e le migliori playlist della categoria ${categoryName}`;
      if (heroBg) {
        heroBg.className = `absolute inset-0 bg-gradient-to-br ${meta.grad || 'from-purple-700 via-indigo-900 to-black'} opacity-90 transition-all duration-500`;
      }
      if (heroIcon) {
        heroIcon.setAttribute('data-lucide', meta.icon || 'music');
      }

      if (tracksList) {
        tracksList.innerHTML = Array.from({ length: 9 }).map(() => `
          <div class="glass-card p-3 rounded-2xl flex items-center gap-3 animate-pulse border border-white/5">
            <div class="w-12 h-12 rounded-xl bg-white/5 flex-shrink-0"></div>
            <div class="flex-1 space-y-2">
              <div class="h-3 w-3/4 rounded bg-white/10"></div>
              <div class="h-2 w-1/2 rounded bg-white/5"></div>
            </div>
          </div>
        `).join('');
      }

      if (playlistsGrid) {
        playlistsGrid.innerHTML = Array.from({ length: 6 }).map(() => `
          <div class="glass-card p-3.5 rounded-2xl space-y-3 animate-pulse border border-white/5">
            <div class="w-full aspect-square rounded-xl bg-white/5"></div>
            <div class="h-3 w-3/4 rounded bg-white/10"></div>
            <div class="h-2 w-1/2 rounded bg-white/5"></div>
          </div>
        `).join('');
      }

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();

      try {
        const [tracksRes, playlistsRes] = await Promise.all([
          this.api.getDeezer('search', { q: categoryName, limit: 30 }).catch(() => ({ data: [] })),
          this.api.getDeezer('search/playlist', { q: categoryName, limit: 12 }).catch(() => ({ data: [] }))
        ]);

        const rawTracks = (tracksRes && Array.isArray(tracksRes.data)) ? tracksRes.data : [];
        const rawPlaylists = (playlistsRes && Array.isArray(playlistsRes.data)) ? playlistsRes.data : [];

        const tracks = rawTracks.map((t, idx) => ({
          id: `dz_${t.id}`,
          originalId: t.id,
          title: t.title || 'Senza titolo',
          artist: (t.artist && t.artist.name) || 'Artista sconosciuto',
          artistId: t.artist?.id,
          album: (t.album && t.album.title) || '',
          albumId: t.album?.id,
          durationSeconds: t.duration || 180,
          duration: t.duration || 180,
          coverUrl: t.album?.cover_medium || t.album?.cover || t.artist?.picture_medium || 'logo.png',
          previewUrl: t.preview || '',
          rank: idx + 1
        }));

        this._currentCategoryTracks = tracks;

        if (tracksCount) tracksCount.textContent = `${tracks.length} brani`;
        if (tracksList) {
          if (tracks.length === 0) {
            tracksList.innerHTML = `<p class="col-span-full text-xs text-white/40 py-6 text-center">Nessun brano trovato per ${this._escapeHtml(categoryName)}.</p>`;
          } else {
            const likedSet = new Set((await this.db.getLikedTracks()).map(t => String(t.id)));
            tracksList.innerHTML = tracks.map((t, idx) => {
              const isLiked = likedSet.has(String(t.id));
              const safeTrackJson = JSON.stringify(t).replace(/"/g, '&quot;');
              return `
                <div class="glass-card group p-3 rounded-2xl flex items-center justify-between gap-3 hover:bg-white/[0.08] transition-all border border-white/5 cursor-pointer" onclick="sonoraApp.playCategoryTrackAt(${idx})">
                  <div class="flex items-center gap-3 min-w-0 flex-1">
                    <span class="w-5 text-center text-xs font-mono font-bold text-white/40 group-hover:text-emerald-400 flex-shrink-0">${idx + 1}</span>
                    <div class="relative w-12 h-12 rounded-xl overflow-hidden flex-shrink-0 bg-white/5 border border-white/10">
                      <img src="${t.coverUrl}" alt="${this._escapeHtml(t.title)}" class="w-full h-full object-cover">
                      <div class="absolute inset-0 bg-black/40 flex items-center justify-center opacity-0 group-hover:opacity-100 transition-opacity">
                        <i data-lucide="play" class="w-5 h-5 text-white fill-white"></i>
                      </div>
                    </div>
                    <div class="min-w-0 flex-1">
                      <p class="text-xs font-bold text-white truncate group-hover:text-emerald-300 transition-colors">${this._escapeHtml(t.title)}</p>
                      <p class="text-[11px] text-white/60 truncate mt-0.5">${this._escapeHtml(t.artist)}</p>
                    </div>
                  </div>
                  <div class="flex items-center gap-2 flex-shrink-0">
                    <button type="button" onclick="event.stopPropagation(); sonoraApp.toggleLikeTrack(${safeTrackJson})" class="w-8 h-8 rounded-full flex items-center justify-center hover:bg-white/10 text-white/40 hover:text-rose-400 transition-all ${isLiked ? 'text-rose-400' : ''}">
                      <i data-lucide="heart" class="w-4 h-4 ${isLiked ? 'fill-rose-400' : ''}"></i>
                    </button>
                    <span class="text-[11px] font-mono text-white/40 hidden sm:inline-block">${Math.floor(t.durationSeconds / 60)}:${String(t.durationSeconds % 60).padStart(2, '0')}</span>
                  </div>
                </div>
              `;
            }).join('');
          }
        }

        if (playlistsCount) playlistsCount.textContent = `${rawPlaylists.length} playlist`;
        if (playlistsGrid) {
          if (rawPlaylists.length === 0) {
            playlistsGrid.innerHTML = `<p class="col-span-full text-xs text-white/40 py-6 text-center">Nessuna playlist correlata trovata.</p>`;
          } else {
            playlistsGrid.innerHTML = rawPlaylists.map(p => `
              <div class="glass-card group p-3.5 rounded-2xl flex flex-col justify-between hover:bg-white/[0.08] transition-all border border-white/5 cursor-pointer" onclick="sonoraApp.openDeezerPlaylist('${p.id}', '${this._escapeHtml(p.title)}')">
                <div class="space-y-3">
                  <div class="relative w-full aspect-square rounded-xl overflow-hidden bg-white/5 border border-white/10 shadow-lg group-hover:scale-105 transition-transform duration-300">
                    <img src="${p.picture_medium || p.picture || 'logo.png'}" alt="${this._escapeHtml(p.title)}" class="w-full h-full object-cover">
                    <button onclick="event.stopPropagation(); sonoraApp.openDeezerPlaylist('${p.id}', '${this._escapeHtml(p.title)}', true)" class="absolute bottom-2.5 right-2.5 w-10 h-10 rounded-full bg-emerald-500 text-black flex items-center justify-center shadow-lg shadow-emerald-500/30 opacity-0 group-hover:opacity-100 group-hover:translate-y-0 translate-y-2 transition-all duration-300 hover:scale-105" title="Riproduci Playlist">
                      <i data-lucide="play" class="w-5 h-5 fill-black"></i>
                    </button>
                  </div>
                  <div>
                    <h4 class="text-xs font-bold text-white line-clamp-1 group-hover:text-emerald-300 transition-colors">${this._escapeHtml(p.title)}</h4>
                    <p class="text-[11px] text-white/50 truncate mt-0.5">${p.user?.name || 'Sonora Curated'} • ${p.nb_tracks || 0} brani</p>
                  </div>
                </div>
              </div>
            `).join('');
          }
        }

        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      } catch (err) {
        console.error('[Sonora Category View] Error loading category data:', err);
        if (tracksList) {
          tracksList.innerHTML = `<p class="col-span-full text-xs text-rose-400 py-6 text-center">Impossibile caricare i brani per questa categoria.</p>`;
        }
      }
    }

    playCategoryTracks(shuffle = false) {
      if (!this._currentCategoryTracks || this._currentCategoryTracks.length === 0) return;
      let list = [...this._currentCategoryTracks];
      if (shuffle) {
        for (let i = list.length - 1; i > 0; i--) {
          const j = Math.floor(Math.random() * (i + 1));
          [list[i], list[j]] = [list[j], list[i]];
        }
      }
      this.playTrack(list[0], list, 0);
    }

    playCategoryTrackAt(index) {
      if (!this._currentCategoryTracks || !this._currentCategoryTracks[index]) return;
      this.playTrack(this._currentCategoryTracks[index], this._currentCategoryTracks, index);
    }

    async openDeezerPlaylist(playlistId, playlistTitle, autoplay = false) {
      try {
        const data = await this.api.getDeezer(`playlist/${playlistId}`);
        const tracks = ((data && data.tracks && data.tracks.data) || []).map((t, idx) => ({
          id: `dz_${t.id}`,
          title: t.title || 'Senza titolo',
          artist: (t.artist && t.artist.name) || 'Artista sconosciuto',
          album: (t.album && t.album.title) || data.title || '',
          durationSeconds: t.duration || 180,
          duration: t.duration || 180,
          coverUrl: t.album?.cover_medium || t.album?.cover || data.picture_medium || 'logo.png',
          previewUrl: t.preview || '',
          position: idx
        }));

        const plObj = {
          id: `dz_pl_${playlistId}`,
          title: data.title || playlistTitle || 'Playlist Deezer',
          tracks: tracks,
          createdAt: Date.now(),
          isExternal: true,
          coverUrl: data.picture_medium || data.picture
        };

        await this.db.savePlaylist(plObj, { skipEnqueue: true }).catch(() => {});
        await this.openPlaylistView(plObj.id);
        if (autoplay && tracks.length > 0) {
          this.playTrack(tracks[0], tracks, 0);
        }
      } catch (err) {
        this._showToast('Errore apertura playlist: ' + (err.message || 'Network error'), 'error');
      }
    }

    setSearchFilter(filter) {
      this.searchFilter = filter;
      ['all', 'tracks', 'artists', 'albums'].forEach(f => {
        const btn = document.getElementById(`search-filter-${f}`);
        if (btn) btn.classList.toggle('active', f === filter);
      });

      const topCard = document.getElementById('search-top-result-container');
      const trkSec = document.getElementById('search-section-tracks');
      const artSec = document.getElementById('search-section-artists');
      const albSec = document.getElementById('search-section-albums');

      if (filter === 'all') {
        if (topCard && topCard.dataset.hasContent === 'true') topCard.classList.remove('hidden');
        if (trkSec) trkSec.classList.remove('hidden');
        if (artSec) artSec.classList.remove('hidden');
        if (albSec) albSec.classList.remove('hidden');
      } else if (filter === 'tracks') {
        if (topCard) topCard.classList.add('hidden');
        if (trkSec) trkSec.classList.remove('hidden');
        if (artSec) artSec.classList.add('hidden');
        if (albSec) albSec.classList.add('hidden');
      } else if (filter === 'artists') {
        if (topCard) topCard.classList.add('hidden');
        if (trkSec) trkSec.classList.add('hidden');
        if (artSec) artSec.classList.remove('hidden');
        if (albSec) albSec.classList.add('hidden');
      } else if (filter === 'albums') {
        if (topCard) topCard.classList.add('hidden');
        if (trkSec) trkSec.classList.add('hidden');
        if (artSec) artSec.classList.add('hidden');
        if (albSec) albSec.classList.remove('hidden');
      }
    }

    handleSearchInput(query, immediate = false) {
      if (this.searchDebounceTimer) clearTimeout(this.searchDebounceTimer);
      const q = (query || '').trim();

      const homeState = document.getElementById('search-home-state');
      const resultsState = document.getElementById('search-results-state');

      if (!q) {
        if (homeState) homeState.classList.remove('hidden');
        if (resultsState) resultsState.classList.add('hidden');
        this.renderRecentSearches();
        return;
      }

      const execute = async () => {
        this.switchView('search');
        if (homeState) homeState.classList.add('hidden');
        if (resultsState) resultsState.classList.remove('hidden');
        await this.performSearch(q);
      };

      if (immediate) {
        execute();
      } else {
        // Dwell-time debounce: 450ms
        this.searchDebounceTimer = setTimeout(execute, 450);
      }
    }

    normalizeDeezerTrack(t, fallbackArtist = null, fallbackCover = null, fallbackAlbum = null) {
      if (!t) return null;
      const idStr = String(t.id || '');
      const trackId = idStr.startsWith('dz_') ? idStr : `dz_${idStr}`;
      return {
        id: trackId,
        title: t.title || t.title_short || 'Brano',
        artist: (t.artist && t.artist.name) || fallbackArtist || t.artist || 'Artista',
        artistId: (t.artist && t.artist.id) ? String(t.artist.id) : null,
        album: (t.album && t.album.title) || t.album || fallbackAlbum || '',
        albumId: (t.album && t.album.id) ? String(t.album.id) : null,
        coverUrl: (t.album && (t.album.cover_big || t.album.cover_medium || t.album.cover)) ||
                  (t.artist && (t.artist.picture_big || t.artist.picture_medium)) ||
                  fallbackCover || 'logo.png',
        durationSeconds: Number(t.duration || 0),
        preview: t.preview || null,
        streamUrl: t.preview || null
      };
    }

    async performSearch(query) {
      const q = (query || '').trim();
      if (!q) return;
      this._lastSearchQuery = q;

      // Cancella la ricerca precedente ancora in volo: senza questo, una risposta lenta
      // per la query A può sovrascrivere i risultati della query B (stale out-of-order).
      if (this._searchAbortController) {
        try { this._searchAbortController.abort(); } catch (_) {}
      }
      this._searchAbortController = (typeof AbortController !== 'undefined') ? new AbortController() : null;
      const searchSignal = this._searchAbortController ? this._searchAbortController.signal : undefined;
      const isAborted = () => Boolean(searchSignal && searchSignal.aborted);

      const topResultContainer = document.getElementById('search-top-result-container');
      const topResultCard = document.getElementById('search-top-result-card');
      const tracksList = document.getElementById('search-tracks-list');
      const artistsGrid = document.getElementById('search-artists-grid');
      const albumsGrid = document.getElementById('search-albums-grid');

      const tracksCount = document.getElementById('search-tracks-count');
      const artistsCount = document.getElementById('search-artists-count');
      const albumsCount = document.getElementById('search-albums-count');

      // Loading state
      if (tracksList) tracksList.innerHTML = '<div class="col-span-3 text-center py-8 text-white/40 animate-pulse">Ricerca brani...</div>';
      if (artistsGrid) artistsGrid.innerHTML = '';
      if (albumsGrid) albumsGrid.innerHTML = '';
      if (topResultContainer) topResultContainer.classList.add('hidden');

      // Add to recent search history
      this.addRecentSearch({ type: 'query', id: 'q_' + q, query: q });

      let tracks = [];
      let artists = [];
      let albums = [];
      let hadNetworkError = false;

      try {
        const [dzTracks, dzArtists, dzAlbums] = await Promise.allSettled([
          this.api.searchDeezer(q, 'track', 25, searchSignal),
          this.api.searchDeezer(q, 'artist', 10, searchSignal),
          this.api.searchDeezer(q, 'album', 10, searchSignal)
        ]);
        if (isAborted()) return;

        if (dzTracks.status === 'fulfilled' && Array.isArray(dzTracks.value)) {
          tracks = dzTracks.value.map(t => this.normalizeDeezerTrack(t));
        }
        if (dzArtists.status === 'fulfilled' && Array.isArray(dzArtists.value)) {
          artists = dzArtists.value;
        }
        if (dzAlbums.status === 'fulfilled' && Array.isArray(dzAlbums.value)) {
          albums = dzAlbums.value;
        }
        if (dzTracks.status === 'rejected' && dzArtists.status === 'rejected' && dzAlbums.status === 'rejected') {
          hadNetworkError = true;
        }

        // Fallback to Sonora backend /api/search if Deezer returned 0 tracks
        if (tracks.length === 0) {
          try {
            const res = await this.api.request(`/api/search?q=${encodeURIComponent(q)}`, searchSignal ? { signal: searchSignal } : {});
            if (isAborted()) return;
            if (res.ok) {
              const data = await res.json();
              const fallbackTracks = data.tracks || data.results || [];
              if (fallbackTracks.length > 0) {
                tracks = fallbackTracks;
                hadNetworkError = false;
              }
            } else {
              hadNetworkError = true;
            }
          } catch (fbErr) {
            if (fbErr && fbErr.name === 'AbortError') return;
            hadNetworkError = true;
          }
        }
      } catch (err) {
        if (err && err.name === 'AbortError') return;
        console.warn('[Sonora Search] Deezer query failed, falling back:', err);
        hadNetworkError = true;
        try {
          const res = await this.api.request(`/api/search?q=${encodeURIComponent(q)}`, searchSignal ? { signal: searchSignal } : {});
          if (isAborted()) return;
          if (res.ok) {
            const data = await res.json();
            tracks = data.tracks || data.results || [];
            if (tracks.length > 0) hadNetworkError = false;
          }
        } catch (_) {}
      }

      if (isAborted()) return;

      // Update counters
      if (tracksCount) tracksCount.textContent = `${tracks.length} brani`;
      if (artistsCount) artistsCount.textContent = `${artists.length} artisti`;
      if (albumsCount) albumsCount.textContent = `${albums.length} album`;

      // 1. TOP RESULT CARD
      const normQ = q.toLowerCase();
      const topArtist = artists.length > 0 ? artists[0] : null;
      const isArtistTop = topArtist && (
        topArtist.name.toLowerCase() === normQ ||
        topArtist.name.toLowerCase().startsWith(normQ) ||
        normQ.startsWith(topArtist.name.toLowerCase())
      );

      if (topResultContainer && topResultCard) {
        if (isArtistTop && topArtist) {
          topResultContainer.classList.remove('hidden');
          topResultContainer.dataset.hasContent = 'true';
          const avatarUrl = topArtist.picture_big || topArtist.picture_medium || 'logo.png';
          topResultCard.innerHTML = `
            <img src="${this._escapeHtml(avatarUrl)}" alt="${this._escapeHtml(topArtist.name)}" class="w-28 h-28 sm:w-32 sm:h-32 rounded-full object-cover shadow-2xl border-2 border-white/10 flex-shrink-0">
            <div class="flex-1 overflow-hidden space-y-1.5">
              <span class="badge-pill badge-lossless text-[10px]">ARTISTA</span>
              <h2 class="text-2xl sm:text-3xl font-black text-white truncate">${this._escapeHtml(topArtist.name)}</h2>
              <p class="text-xs text-white/50">${(topArtist.nb_fan || 0).toLocaleString('it-IT')} fan</p>
            </div>
            <button class="top-result-play-btn w-12 h-12 rounded-full bg-emerald-500 hover:bg-emerald-400 text-black flex items-center justify-center shadow-lg shadow-emerald-500/25 transition-all flex-shrink-0" title="Riproduci Top Brani">
              <i data-lucide="play" class="w-5 h-5 fill-black"></i>
            </button>
          `;
          topResultCard.onclick = (e) => {
            if (e.target.closest('.top-result-play-btn')) {
              e.stopPropagation();
              this.openArtistView(topArtist.id).then(() => this.playArtistTopTracks());
            } else {
              this.openArtistView(topArtist.id);
            }
          };
        } else if (tracks.length > 0) {
          const topTrack = tracks[0];
          topResultContainer.classList.remove('hidden');
          topResultContainer.dataset.hasContent = 'true';
          const cover = topTrack.coverUrl || topTrack.cover || 'logo.png';
          topResultCard.innerHTML = `
            <img src="${this._escapeHtml(cover)}" alt="${this._escapeHtml(topTrack.title)}" class="w-28 h-28 sm:w-32 sm:h-32 rounded-2xl object-cover shadow-2xl border border-white/10 flex-shrink-0">
            <div class="flex-1 overflow-hidden space-y-1.5">
              <span class="badge-pill badge-pro text-[10px]">BRANO</span>
              <h2 class="text-2xl sm:text-3xl font-black text-white truncate">${this._escapeHtml(topTrack.title)}</h2>
              <p class="text-xs text-white/70 font-semibold truncate">${this._escapeHtml(topTrack.artist)}</p>
              <p class="text-xs font-mono text-white/40">${this.audio.formatTime(topTrack.durationSeconds || topTrack.duration)}</p>
            </div>
            <button class="top-result-play-btn w-12 h-12 rounded-full bg-emerald-500 hover:bg-emerald-400 text-black flex items-center justify-center shadow-lg shadow-emerald-500/25 transition-all flex-shrink-0" title="Riproduci">
              <i data-lucide="play" class="w-5 h-5 fill-black"></i>
            </button>
          `;
          topResultCard.onclick = () => {
            this.playTrack(topTrack, tracks, 0);
          };
        } else {
          topResultContainer.classList.add('hidden');
          topResultContainer.dataset.hasContent = 'false';
        }
      }

      // 2. TRACKS SECTION
      if (tracksList) {
        tracksList.innerHTML = '';
        if (tracks.length === 0) {
          tracksList.innerHTML = hadNetworkError
            ? '<div class="col-span-3 text-center py-6 text-white/50 text-xs">Connessione non disponibile. <button type="button" class="text-emerald-400 underline ml-1" onclick="sonoraApp.performSearch(sonoraApp._lastSearchQuery)">Riprova</button></div>'
            : '<div class="col-span-3 text-center py-6 text-white/40 text-xs">Nessun brano trovato</div>';
        } else {
          tracks.forEach((track, idx) => {
            const card = this._createTrackCard(track, idx + 1, tracks);
            tracksList.appendChild(card);
          });
        }
      }

      // 3. ARTISTS SECTION
      if (artistsGrid) {
        artistsGrid.innerHTML = '';
        if (artists.length === 0) {
          artistsGrid.innerHTML = '<div class="col-span-5 text-center py-6 text-white/40 text-xs">Nessun artista trovato</div>';
        } else {
          artists.forEach(art => {
            const card = document.createElement('div');
            card.className = 'glass-card p-4 rounded-2xl flex flex-col items-center text-center gap-3 cursor-pointer hover:bg-white/[0.08] transition-all group';
            const pic = art.picture_big || art.picture_medium || 'logo.png';
            card.innerHTML = `
              <img src="${this._escapeHtml(pic)}" alt="${this._escapeHtml(art.name)}" class="w-24 h-24 rounded-full object-cover shadow-lg border border-white/10 group-hover:scale-105 transition-transform">
              <div class="overflow-hidden w-full">
                <h4 class="font-bold text-sm text-white truncate">${this._escapeHtml(art.name)}</h4>
                <p class="text-[11px] text-white/50">Artista</p>
              </div>
            `;
            card.onclick = () => this.openArtistView(art.id);
            artistsGrid.appendChild(card);
          });
        }
      }

      // 4. ALBUMS SECTION
      if (albumsGrid) {
        albumsGrid.innerHTML = '';
        if (albums.length === 0) {
          albumsGrid.innerHTML = '<div class="col-span-5 text-center py-6 text-white/40 text-xs">Nessun album trovato</div>';
        } else {
          albums.forEach(alb => {
            const card = document.createElement('div');
            card.className = 'glass-card p-4 rounded-2xl flex flex-col gap-3 cursor-pointer hover:bg-white/[0.08] transition-all group';
            const cov = alb.cover_big || alb.cover_medium || 'logo.png';
            const year = alb.release_date ? alb.release_date.slice(0, 4) : '';
            card.innerHTML = `
              <img src="${this._escapeHtml(cov)}" alt="${this._escapeHtml(alb.title)}" class="w-full aspect-square rounded-xl object-cover shadow-lg border border-white/10 group-hover:scale-105 transition-transform">
              <div class="overflow-hidden w-full">
                <h4 class="font-bold text-sm text-white truncate">${this._escapeHtml(alb.title)}</h4>
                <p class="text-[11px] text-white/50 truncate">${this._escapeHtml((alb.artist && alb.artist.name) || '')}${year ? ' • ' + year : ''}</p>
              </div>
            `;
            card.onclick = () => this.openAlbumView(alb.id);
            albumsGrid.appendChild(card);
          });
        }
      }

      // Apply current active search filter chip
      this.setSearchFilter(this.searchFilter);

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    // =========================================================================
    // ARTIST PROFILE VIEW (Parity with ArtistScreen.kt)
    // =========================================================================

    async openArtistView(artistId, pushToStack = true) {
      if (!artistId) return;
      const cleanArtistId = String(artistId || '').replace(/^art_|^dz_/, '');
      this.switchView('artist', { artistId: cleanArtistId }, pushToStack);

      const avatarEl = document.getElementById('artist-profile-avatar');
      const nameEl = document.getElementById('artist-profile-name');
      const fansEl = document.getElementById('artist-profile-fans');
      const heroBg = document.getElementById('artist-hero-bg');
      const topList = document.getElementById('artist-top-tracks-list');
      const albumsGrid = document.getElementById('artist-albums-grid');

      if (nameEl) nameEl.textContent = 'Caricamento artista...';
      if (topList) topList.innerHTML = '<div class="py-8 text-center text-white/40 animate-pulse">Caricamento brani più popolari...</div>';
      if (albumsGrid) albumsGrid.innerHTML = '';

      try {
        const [artist, topTracks, albums] = await Promise.all([
          this.api.getDeezerArtist(cleanArtistId),
          this.api.getDeezerArtistTop(cleanArtistId, 10),
          this.api.getDeezerArtistAlbums(cleanArtistId, 20)
        ]);

        const pic = artist.picture_xl || artist.picture_big || artist.picture_medium || 'logo.png';
        if (avatarEl) avatarEl.src = pic;
        if (heroBg) heroBg.style.backgroundImage = `url('${pic}')`;
        if (nameEl) nameEl.textContent = artist.name || 'Artista';
        if (fansEl) fansEl.textContent = `${(artist.nb_fan || 0).toLocaleString('it-IT')} ascoltatori mensili`;

        this.currentArtistProfile = {
          id: String(artist.id || cleanArtistId),
          name: artist.name || 'Artista',
          pictureUrl: pic,
          nb_fan: artist.nb_fan || 0
        };
        this._updateFollowArtistButtonUI(this.currentArtistProfile.id);

        // Normalize and store top tracks
        this.currentArtistTopTracks = (topTracks || []).map(t => this.normalizeDeezerTrack(t, artist.name, pic));

        // Render Top Tracks
        if (topList) {
          topList.innerHTML = '';
          if (this.currentArtistTopTracks.length === 0) {
            topList.innerHTML = '<div class="py-6 text-center text-white/40 text-xs">Nessun brano disponibile</div>';
          } else {
            this.currentArtistTopTracks.forEach((track, idx) => {
              const row = document.createElement('div');
              row.className = 'glass-card p-3 rounded-2xl flex items-center justify-between gap-3 cursor-pointer group hover:bg-white/[0.08] transition-all';
              const cover = track.coverUrl || 'logo.png';
              row.innerHTML = `
                <div class="flex items-center gap-3 overflow-hidden min-w-0 flex-1">
                  <span class="w-6 text-center text-xs font-mono font-bold text-white/40 group-hover:hidden">${idx + 1}</span>
                  <div class="w-6 text-center hidden group-hover:flex items-center justify-center text-emerald-400">
                    <i data-lucide="play" class="w-4 h-4 fill-emerald-400"></i>
                  </div>
                  <img src="${this._escapeHtml(cover)}" alt="Cover" class="w-11 h-11 rounded-xl object-cover bg-black/40 flex-shrink-0 shadow-md" onerror="this.onerror=null;this.src='logo.png'">
                  <div class="overflow-hidden min-w-0">
                    <h4 class="font-bold text-sm text-white truncate">${this._escapeHtml(track.title)}</h4>
                    <p class="text-xs text-white/50 truncate">${this._escapeHtml(track.artist)}</p>
                  </div>
                </div>
                <div class="flex items-center gap-1.5 flex-shrink-0">
                  <button type="button" data-action="queue" class="opacity-0 group-hover:opacity-100 p-1.5 rounded-lg text-white/40 hover:text-emerald-400 hover:bg-white/10 transition-all" title="Aggiungi in coda">
                    <i data-lucide="list-plus" class="w-4 h-4"></i>
                  </button>
                  <button type="button" data-action="playlist" class="opacity-0 group-hover:opacity-100 p-1.5 rounded-lg text-white/40 hover:text-emerald-400 hover:bg-white/10 transition-all" title="Aggiungi a playlist">
                    <i data-lucide="folder-plus" class="w-4 h-4"></i>
                  </button>
                  <span class="text-xs font-mono text-white/40 ml-1">${this.audio.formatTime(track.durationSeconds || track.duration)}</span>
                </div>
              `;
              const queueBtn = typeof row.querySelector === 'function' ? row.querySelector('[data-action="queue"]') : null;
              if (queueBtn && typeof queueBtn.addEventListener === 'function') {
                queueBtn.addEventListener('click', (e) => {
                  e.stopPropagation();
                  this.addToQueue(track);
                });
              }
              const plBtn = typeof row.querySelector === 'function' ? row.querySelector('[data-action="playlist"]') : null;
              if (plBtn && typeof plBtn.addEventListener === 'function') {
                plBtn.addEventListener('click', (e) => {
                  e.stopPropagation();
                  this.openAddToPlaylistModal(track);
                });
              }
              row.onclick = () => this.playTrack(track, this.currentArtistTopTracks, idx);
              topList.appendChild(row);
            });
          }
        }

        // Render Discography
        if (albumsGrid) {
          albumsGrid.innerHTML = '';
          const albumList = albums || [];
          if (albumList.length === 0) {
            albumsGrid.innerHTML = '<div class="col-span-5 py-6 text-center text-white/40 text-xs">Nessun album disponibile</div>';
          } else {
            albumList.forEach(alb => {
              const card = document.createElement('div');
              card.className = 'glass-card p-3.5 rounded-2xl flex flex-col gap-2.5 cursor-pointer hover:bg-white/[0.08] transition-all group';
              const cov = alb.cover_big || alb.cover_medium || 'logo.png';
              const year = alb.release_date ? alb.release_date.slice(0, 4) : '';
              card.innerHTML = `
                <img src="${cov}" alt="${alb.title}" class="w-full aspect-square rounded-xl object-cover shadow-lg border border-white/10 group-hover:scale-105 transition-transform" onerror="this.onerror=null;this.src='logo.png'">
                <div class="overflow-hidden w-full">
                  <h4 class="font-bold text-xs text-white truncate">${alb.title}</h4>
                  <p class="text-[10px] text-white/40 font-mono">${alb.record_type ? alb.record_type.toUpperCase() : 'ALBUM'}${year ? ' • ' + year : ''}</p>
                </div>
              `;
              card.onclick = () => this.openAlbumView(alb.id);
              albumsGrid.appendChild(card);
            });
          }
        }

        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      } catch (err) {
        console.error('[Sonora] Failed to open artist profile:', err);
        if (nameEl) nameEl.textContent = 'Errore caricamento artista';
      }
    }

    async isArtistFollowed(artistId) {
      if (!artistId || !this.db || typeof this.db.getFollowedArtists !== 'function') return false;
      try {
        const cleanId = String(artistId).replace(/^art_|^dz_/, '');
        const followed = await this.db.getFollowedArtists();
        return Array.isArray(followed) && followed.some(a => String(a.id || '').replace(/^art_|^dz_/, '') === cleanId);
      } catch (_) {
        return false;
      }
    }

    async _updateFollowArtistButtonUI(artistId) {
      const btn = document.getElementById('btn-follow-artist');
      const label = document.getElementById('btn-follow-artist-label');
      if (!btn) return;
      const isFollowed = await this.isArtistFollowed(artistId);
      if (label) label.textContent = isFollowed ? 'Seguito' : 'Segui';
      btn.classList.toggle('bg-emerald-500/20', isFollowed);
      btn.classList.toggle('border-emerald-500/40', isFollowed);
      btn.classList.toggle('text-emerald-300', isFollowed);
    }

    async toggleFollowCurrentArtist() {
      if (!this.currentArtistProfile || !this.db || typeof this.db.setArtistFollowed !== 'function') return;
      try {
        const art = this.currentArtistProfile;
        const currentlyFollowed = await this.isArtistFollowed(art.id);
        const nextState = !currentlyFollowed;
        await this.db.setArtistFollowed(art, nextState);
        await this._updateFollowArtistButtonUI(art.id);
        if (typeof this.invalidateDailyMixesCache === 'function') {
          this.invalidateDailyMixesCache();
        }
        this._showToast(
          nextState ? `Ora segui ${art.name || 'l\'artista'}! ✨` : `Non segui più ${art.name || 'l\'artista'}`,
          nextState ? 'success' : 'info'
        );
        if (this.api && typeof this.api.isAuthenticated === 'function' && this.api.isAuthenticated()) {
          await this.syncLibraryCloud().catch(() => {});
        }
      } catch (err) {
        this._showToast(err.message || 'Errore aggiornamento artista seguito', 'error');
      }
    }

    playArtistTopTracks() {
      if (this.currentArtistTopTracks && this.currentArtistTopTracks.length > 0) {
        this.playTrack(this.currentArtistTopTracks[0], this.currentArtistTopTracks, 0);
      }
    }

    // =========================================================================
    // ALBUM DETAIL VIEW (Parity with AlbumDetailScreen.kt)
    // =========================================================================

    async openAlbumView(albumId, pushToStack = true) {
      if (!albumId) return;
      const cleanAlbumId = String(albumId || '').replace(/^dz_|^alb_/, '');
      this.switchView('album', { albumId: cleanAlbumId }, pushToStack);

      const coverEl = document.getElementById('album-detail-cover');
      const titleEl = document.getElementById('album-detail-title');
      const artistEl = document.getElementById('album-detail-artist');
      const yearEl = document.getElementById('album-detail-year');
      const countEl = document.getElementById('album-detail-count');
      const durEl = document.getElementById('album-detail-duration');
      const tracklist = document.getElementById('album-tracks-list') || document.getElementById('album-tracks-container');

      if (titleEl) titleEl.textContent = 'Caricamento album...';
      if (tracklist) tracklist.innerHTML = '<div class="py-8 text-center text-white/40 animate-pulse">Caricamento tracce album...</div>';

      try {
        const album = await this.api.getDeezerAlbum(cleanAlbumId);
        const cov = album.cover_xl || album.cover_big || album.cover_medium || 'logo.png';
        if (coverEl) coverEl.src = cov;
        if (titleEl) titleEl.textContent = album.title || 'Album';
        if (artistEl) {
          artistEl.textContent = album.artist ? album.artist.name : 'Artista';
          artistEl.onclick = () => {
            if (album.artist && album.artist.id) this.openArtistView(album.artist.id);
          };
        }
        if (yearEl) yearEl.textContent = album.release_date ? album.release_date.slice(0, 4) : '';

        const rawTracks = (album.tracks && album.tracks.data) ? album.tracks.data : [];
        if (countEl) countEl.textContent = `${album.nb_tracks || rawTracks.length} brani`;

        const totalSecs = album.duration || rawTracks.reduce((acc, t) => acc + (t.duration || 0), 0);
        const totalMins = Math.round(totalSecs / 60);
        if (durEl) durEl.textContent = `${totalMins} min`;

        this.currentAlbumDetail = {
          id: String(album.id || cleanAlbumId),
          title: album.title || 'Album',
          artist: album.artist ? album.artist.name : 'Artista',
          artistId: album.artist && album.artist.id ? String(album.artist.id) : '',
          coverUrl: cov,
          releaseDate: album.release_date || '',
          trackCount: album.nb_tracks || rawTracks.length
        };
        this._updateSaveAlbumButtonUI(this.currentAlbumDetail.id);

        this.currentAlbumTracks = rawTracks.map(t => this.normalizeDeezerTrack(t, album.artist?.name, cov, album.title));

        if (tracklist) {
          tracklist.innerHTML = '';
          if (this.currentAlbumTracks.length === 0) {
            tracklist.innerHTML = '<div class="py-6 text-center text-white/40 text-xs">Nessun brano disponibile</div>';
          } else {
            this.currentAlbumTracks.forEach((track, idx) => {
              const row = document.createElement('div');
              row.className = 'glass-card p-3 rounded-2xl flex items-center justify-between gap-4 cursor-pointer group hover:bg-white/[0.08] transition-all';
              row.innerHTML = `
                <div class="flex items-center gap-3 overflow-hidden min-w-0 flex-1">
                  <span class="w-8 text-center text-xs font-mono font-bold text-white/40 group-hover:hidden">${idx + 1}</span>
                  <div class="w-8 text-center hidden group-hover:flex items-center justify-center text-emerald-400">
                    <i data-lucide="play" class="w-4 h-4 fill-emerald-400"></i>
                  </div>
                  <div class="overflow-hidden min-w-0">
                    <h4 class="font-bold text-sm text-white truncate">${this._escapeHtml(track.title)}</h4>
                    <p class="text-xs text-white/50 truncate">${this._escapeHtml(track.artist)}</p>
                  </div>
                </div>
                <div class="flex items-center gap-1.5 flex-shrink-0">
                  <button type="button" data-action="queue" class="opacity-0 group-hover:opacity-100 p-1.5 rounded-lg text-white/40 hover:text-emerald-400 hover:bg-white/10 transition-all" title="Aggiungi in coda">
                    <i data-lucide="list-plus" class="w-4 h-4"></i>
                  </button>
                  <button type="button" data-action="playlist" class="opacity-0 group-hover:opacity-100 p-1.5 rounded-lg text-white/40 hover:text-emerald-400 hover:bg-white/10 transition-all" title="Aggiungi a playlist">
                    <i data-lucide="folder-plus" class="w-4 h-4"></i>
                  </button>
                  <span class="text-xs font-mono text-white/40 w-14 text-right">${this.audio.formatTime(track.durationSeconds || track.duration)}</span>
                </div>
              `;
              const queueBtn = typeof row.querySelector === 'function' ? row.querySelector('[data-action="queue"]') : null;
              if (queueBtn && typeof queueBtn.addEventListener === 'function') {
                queueBtn.addEventListener('click', (e) => {
                  e.stopPropagation();
                  this.addToQueue(track);
                });
              }
              const plBtn = typeof row.querySelector === 'function' ? row.querySelector('[data-action="playlist"]') : null;
              if (plBtn && typeof plBtn.addEventListener === 'function') {
                plBtn.addEventListener('click', (e) => {
                  e.stopPropagation();
                  this.openAddToPlaylistModal(track);
                });
              }
              row.onclick = () => this.playTrack(track, this.currentAlbumTracks, idx);
              tracklist.appendChild(row);
            });
          }
        }

        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      } catch (err) {
        console.error('[Sonora] Failed to open album detail:', err);
        if (titleEl) titleEl.textContent = 'Errore caricamento album';
        if (tracklist) tracklist.innerHTML = '<div class="py-6 text-center text-rose-400/80 text-xs">Impossibile caricare i brani dell\'album</div>';
      }
    }

    async isAlbumSaved(albumId) {
      if (!albumId || !this.db || typeof this.db.getSavedAlbums !== 'function') return false;
      try {
        const cleanId = String(albumId).replace(/^dz_|^alb_/, '');
        const saved = await this.db.getSavedAlbums();
        return Array.isArray(saved) && saved.some(a => String(a.id || '').replace(/^dz_|^alb_/, '') === cleanId);
      } catch (_) {
        return false;
      }
    }

    async _updateSaveAlbumButtonUI(albumId) {
      const btn = document.getElementById('btn-save-album');
      const label = document.getElementById('btn-save-album-label');
      if (!btn) return;
      const isSaved = await this.isAlbumSaved(albumId);
      if (label) label.textContent = isSaved ? 'Album Salvato' : 'Salva Album';
      btn.classList.toggle('bg-emerald-500/20', isSaved);
      btn.classList.toggle('border-emerald-500/40', isSaved);
      btn.classList.toggle('text-emerald-300', isSaved);
    }

    async toggleSaveCurrentAlbum() {
      if (!this.currentAlbumDetail || !this.db || typeof this.db.setAlbumSaved !== 'function') return;
      try {
        const alb = this.currentAlbumDetail;
        const currentlySaved = await this.isAlbumSaved(alb.id);
        const nextState = !currentlySaved;
        await this.db.setAlbumSaved(alb, nextState);
        await this._updateSaveAlbumButtonUI(alb.id);
        this._showToast(
          nextState ? `"${alb.title || 'Album'}" salvato nella tua libreria! 💿` : `"${alb.title || 'Album'}" rimosso dalla libreria`,
          nextState ? 'success' : 'info'
        );
        if (this.api && typeof this.api.isAuthenticated === 'function' && this.api.isAuthenticated()) {
          await this.syncLibraryCloud().catch(() => {});
        }
      } catch (err) {
        this._showToast(err.message || 'Errore salvataggio album', 'error');
      }
    }

    playCurrentAlbumAll() {
      if (this.currentAlbumTracks && this.currentAlbumTracks.length > 0) {
        this.playTrack(this.currentAlbumTracks[0], this.currentAlbumTracks, 0);
      }
    }

    navigateBack() {
      if (this.navStack && this.navStack.canGoBack()) {
        this.navStack.pop();
        const prev = this.navStack.peek();
        if (prev) {
          if (prev.view === 'artist' && prev.data && prev.data.artistId) {
            this.openArtistView(prev.data.artistId, false);
          } else if (prev.view === 'album' && prev.data && prev.data.albumId) {
            this.openAlbumView(prev.data.albumId, false);
          } else if (prev.view === 'library' && prev.data && prev.data.playlistId) {
            this.openPlaylistView(prev.data.playlistId, false);
          } else if (prev.view === 'user-profile' && prev.data && prev.data.username) {
            this.openUserProfileView(prev.data.username, false);
          } else {
            this.switchView(prev.view, prev.data, false);
          }
          return;
        }
      }
      this.switchView('discover', null, false);
    }

    // =========================================================================
    // FULLSCREEN LYRICS MODAL & KARAOKE STUDIO
    // =========================================================================

    openFullscreenLyrics() {
      const modal = document.getElementById('lyrics-fullscreen-modal');
      if (!modal) return;
      modal.classList.remove('hidden');

      const trk = this.audio && this.audio.currentTrack ? this.audio.currentTrack : this.currentTrack;
      const fsTitle = document.getElementById('lyrics-fs-title');
      const fsArtist = document.getElementById('lyrics-fs-artist');
      const fsCover = document.getElementById('lyrics-fs-cover');
      const backdrop = document.getElementById('lyrics-ambient-backdrop');
      const coverUrl = trk ? (trk.coverUrl || trk.cover || 'logo.png') : 'logo.png';

      if (fsTitle) fsTitle.textContent = trk ? trk.title : 'Nessun brano in riproduzione';
      if (fsArtist) fsArtist.textContent = trk ? trk.artist : 'Seleziona una canzone';
      if (fsCover) fsCover.src = coverUrl;
      if (backdrop) backdrop.style.backgroundImage = `url('${coverUrl}')`;

      // Attach stage container
      const stage = document.getElementById('lyrics-fullscreen-lines');
      if (stage && this.lyrics) {
        this.lyrics.attachFullscreenContainer(stage, (timeSec) => this.audio.seek(timeSec));
      }

      // Restore offset & font size from storage
      const trackOffsetKey = (this.currentTrack && this.currentTrack.id) ? `sonora_lyrics_offset_${this.currentTrack.id}` : null;
      this.lyricsOffsetMs = trackOffsetKey ? Number(localStorage.getItem(trackOffsetKey) || 0) : 0;
      if (this.lyrics) this.lyrics.setManualOffset(this.lyricsOffsetMs);
      const disp = document.getElementById('lyrics-offset-display');
      if (disp) {
        disp.textContent = `${this.lyricsOffsetMs > 0 ? '+' : ''}${(this.lyricsOffsetMs / 1000).toFixed(2)}s`;
      }

      const fs = localStorage.getItem('sonora_lyrics_font_size') || '2';
      document.documentElement.style.setProperty('--lyrics-font-size', `${fs}rem`);

      // Sync active line immediately
      const curTime = this.audio.currentTime || 0;
      if (this.lyrics) this.lyrics.updateTime(curTime);

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    closeFullscreenLyrics() {
      const modal = document.getElementById('lyrics-fullscreen-modal');
      if (!modal) return;
      modal.classList.add('hidden');
    }

    adjustLyricsOffset(deltaMs) {
      this.lyricsOffsetMs = (Number(this.lyricsOffsetMs) || 0) + Number(deltaMs);
      if (this.lyrics) this.lyrics.setManualOffset(this.lyricsOffsetMs);

      const disp = document.getElementById('lyrics-offset-display');
      if (disp) {
        disp.textContent = `${this.lyricsOffsetMs > 0 ? '+' : ''}${(this.lyricsOffsetMs / 1000).toFixed(2)}s`;
      }
      try {
        if (this.currentTrack && this.currentTrack.id) {
          localStorage.setItem(`sonora_lyrics_offset_${this.currentTrack.id}`, String(this.lyricsOffsetMs));
        }
      } catch (_) {}

      const curTime = (this.audio && this.audio.currentTime) || 0;
      if (this.lyrics) this.lyrics.updateTime(curTime);
    }

    resetLyricsOffset() {
      this.lyricsOffsetMs = 0;
      if (this.lyrics) this.lyrics.setManualOffset(0);

      const disp = document.getElementById('lyrics-offset-display');
      if (disp) disp.textContent = '0.00s';

      try {
        if (this.currentTrack && this.currentTrack.id) {
          localStorage.removeItem(`sonora_lyrics_offset_${this.currentTrack.id}`);
        }
      } catch (_) {}

      const curTime = (this.audio && this.audio.currentTime) || 0;
      if (this.lyrics) this.lyrics.updateTime(curTime);
    }

    adjustLyricsFontSize(delta) {
      let cur = parseFloat(localStorage.getItem('sonora_lyrics_font_size') || '2.0');
      cur = Math.max(1.25, Math.min(2.75, cur + (delta * 0.25)));
      document.documentElement.style.setProperty('--lyrics-font-size', `${cur}rem`);
      try {
        localStorage.setItem('sonora_lyrics_font_size', String(cur));
      } catch (_) {}
    }

    _bindFullscreenLyricsEvents() {
      if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
        window.addEventListener('keydown', (e) => {
          if (e.key === 'Escape') {
            this.closeFullscreenLyrics();
          }
        });
      }
    }

    // =========================================================================
    // LIBRERIA, PREFERITI & PLAYLIST
    // =========================================================================

    async toggleCurrentLike() {
      if (!this.audio.currentTrack) return;
      const track = this.audio.currentTrack;
      const isLiked = await this.isTrackLiked(track.id);
      await this.setTrackLiked(track, !isLiked);
    }

    async isTrackLiked(trackId) {
      if (!this.db || !this.db.db) return false;
      try {
        const liked = await this.db.getLikedTracks();
        return Array.isArray(liked) && liked.some(t => t.id === trackId);
      } catch (_) {
        return false;
      }
    }

    async setTrackLiked(track, isLiked) {
      if (!this.db || !this.db.db) return;
      try {
        await this.db.setTrackLiked(track, isLiked);
        if (typeof this.invalidateDailyMixesCache === 'function') {
          this.invalidateDailyMixesCache();
        }
        this._updateHeartButtonUI(track.id, isLiked);
        this.updateFavoritesCount();

        // Cross-tab broadcast (Blocco B2)
        if (this.tabSync) {
          this.tabSync.broadcast('LIKE_CHANGED', { track, isLiked });
        }

        // Trigger non-destructive background cloud sync
        this.syncLibraryCloud().catch(() => {});
      } catch (_) {}
    }

    async updateFavoritesCount() {
      if (!this.db || !this.db.db) return;
      try {
        const liked = await this.db.getLikedTracks();
        const countEl = document.getElementById('sidebar-fav-count');
        if (countEl) countEl.textContent = `${liked.length} brani`;
      } catch (_) {}
    }

    async loadPlaylistsSidebar() {
      const playlists = (await this.db.getUserPlaylists()) || [];
      const container = document.getElementById('sidebar-playlists-list');
      if (container) {
        container.innerHTML = '';

        if (playlists.length === 0) {
          container.innerHTML = '<div class="px-2 py-1 text-[11px] text-white/30 italic">Nessuna playlist</div>';
        } else {
          playlists.forEach((pl) => {
            const btn = document.createElement('button');
            btn.className = 'w-full text-white/70 hover:text-white rounded-xl px-3 py-1.5 flex items-center justify-between text-left text-xs transition-all hover:bg-white/5 group';
            btn.innerHTML = `
              <span class="truncate">${this._escapeHtml(pl.title)}</span>
              <span class="text-[10px] text-white/30 font-mono">${(pl.tracks || []).length}</span>
            `;
            btn.onclick = () => this.openPlaylistView(pl.id);
            container.appendChild(btn);
          });
        }
      }

      await this.renderLibraryPlaylistsGrid(playlists);
      this.updateFavoritesCount();
    }

    async renderLibraryPlaylistsGrid(preloadedPlaylists = null) {
      const grid = document.getElementById('library-playlists-grid');
      if (!grid) return;

      const playlists = Array.isArray(preloadedPlaylists)
        ? preloadedPlaylists
        : ((await this.db.getUserPlaylists()) || []);

      grid.innerHTML = '';

      if (playlists.length === 0) {
        grid.innerHTML = `
          <div onclick="sonoraApp.promptCreatePlaylist()" class="col-span-full glass-card p-5 rounded-2xl border border-dashed border-white/15 hover:border-emerald-400/40 flex items-center justify-between gap-4 cursor-pointer group transition-all">
            <div class="flex items-center gap-3.5">
              <div class="w-11 h-11 rounded-xl bg-emerald-500/15 border border-emerald-500/30 flex items-center justify-center text-emerald-400 group-hover:scale-105 transition-transform">
                <i data-lucide="plus" class="w-5 h-5"></i>
              </div>
              <div>
                <h4 class="text-sm font-bold text-white">Non hai ancora creato playlist</h4>
                <p class="text-xs text-white/50">Tocca qui per creare la tua prima playlist o sincronizza il tuo account Sonora</p>
              </div>
            </div>
            <span class="px-3 py-1.5 rounded-xl bg-white/[0.06] text-xs font-semibold text-emerald-300 group-hover:bg-emerald-500/20 transition-colors">Crea ora</span>
          </div>
        `;
        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
        return;
      }

      playlists.forEach((pl) => {
        const tracks = pl.tracks || [];
        const firstTrackWithCover = tracks.find(t => t && (t.coverUrl || t.cover));
        const cover = pl.coverUrl || (firstTrackWithCover && (firstTrackWithCover.coverUrl || firstTrackWithCover.cover)) || null;
        const card = document.createElement('div');
        card.className = 'glass-card p-3 rounded-2xl border border-white/[0.06] hover:border-white/[0.15] hover:bg-white/[0.06] cursor-pointer group transition-all flex items-center gap-3';
        card.innerHTML = `
          <div class="w-12 h-12 rounded-xl overflow-hidden bg-gradient-to-br from-emerald-500/20 via-cyan-500/15 to-purple-500/20 border border-white/10 flex items-center justify-center flex-shrink-0 relative">
            ${cover
              ? `<img src="${cover}" alt="${this._escapeHtml(pl.title)}" class="w-full h-full object-cover group-hover:scale-105 transition-transform">`
              : `<i data-lucide="disc-3" class="w-5 h-5 text-emerald-300"></i>`
            }
          </div>
          <div class="min-w-0 flex-1">
            <h4 class="text-sm font-bold text-white truncate group-hover:text-emerald-300 transition-colors">${this._escapeHtml(pl.title || 'Playlist')}</h4>
            <p class="text-[11px] font-mono text-white/45">${tracks.length} ${tracks.length === 1 ? 'brano' : 'brani'}</p>
          </div>
        `;
        card.onclick = () => this.openPlaylistView(pl.id);
        grid.appendChild(card);
      });

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    async promptCreatePlaylist() {
      const modal = document.getElementById('playlist-modal-overlay');
      if (modal) modal.classList.remove('hidden');
    }

    closePlaylistModal() {
      const modal = document.getElementById('playlist-modal-overlay');
      if (modal) modal.classList.add('hidden');
    }

    async saveNewPlaylist() {
      const input = document.getElementById('playlist-name-input');
      const title = input ? input.value.trim() : '';
      if (!title) return;

      const newPl = {
        id: `pl_${Date.now()}`,
        title,
        tracks: [],
        createdAt: Date.now()
      };

      await this.db.savePlaylist(newPl);
      if (this.tabSync) {
        this.tabSync.broadcast('PLAYLIST_CHANGED', { action: 'created', playlistId: newPl.id, playlist: newPl });
      }
      if (input) input.value = '';
      this.closePlaylistModal();
      await this.loadPlaylistsSidebar();
      this.openPlaylistView(newPl.id);

      // Trigger cloud sync
      this.syncLibraryCloud().catch(() => {});
    }

    get currentPlaylistId() {
      return this.activePlaylistId;
    }

    set currentPlaylistId(val) {
      this.activePlaylistId = val;
    }

    get currentPlaylistData() {
      return this._currentPlaylistData;
    }

    set currentPlaylistData(val) {
      this._currentPlaylistData = val;
    }

    get pendingAddToPlaylistTrack() {
      return this._trackToAddToPlaylist;
    }

    set pendingAddToPlaylistTrack(val) {
      this._trackToAddToPlaylist = val;
    }

    async openPlaylistView(playlistId, pushToStack = true) {
      this.activePlaylistId = playlistId;
      const playlists = await this.db.getUserPlaylists();
      let pl = playlists.find(p => p.id === playlistId) || await this.db.getPlaylistById(playlistId);
      if (!pl && this._dailyMixesMap && this._dailyMixesMap[playlistId]) {
        pl = this._dailyMixesMap[playlistId];
      }
      if (!pl) return;
      this._currentPlaylistData = pl;

      const titleEl = document.getElementById('library-view-title');
      const badgeEl = document.getElementById('library-view-badge');
      const toolbar = document.getElementById('playlist-action-toolbar');
      const filtersBar = document.getElementById('library-filters-bar');
      const playlistsSection = document.getElementById('library-playlists-section');
      const artistsSection = document.getElementById('library-artists-section');
      const albumsSection = document.getElementById('library-albums-section');
      const offlineSection = document.getElementById('library-offline-section');
      const tracksHeading = document.getElementById('library-tracks-heading');
      const tracksContainer = document.getElementById('library-tracks-container');
      const backBtn = document.getElementById('btn-back-to-library');
      const publicBtn = document.getElementById('btn-toggle-playlist-public');
      const publicLabel = document.getElementById('btn-toggle-playlist-public-label');

      if (titleEl) titleEl.textContent = pl.title;
      if (badgeEl) badgeEl.textContent = pl.isDailyMix ? 'DAILY MIX' : 'PLAYLIST';
      if (toolbar) {
        if (pl.isDailyMix) toolbar.classList.add('hidden');
        else toolbar.classList.remove('hidden');
      }
      const isPublic = pl.is_public !== false && pl.isPublic !== false;
      if (publicLabel) publicLabel.textContent = isPublic ? 'Pubblica' : 'Privata';
      if (publicBtn) {
        publicBtn.classList.toggle('text-emerald-400', isPublic);
        publicBtn.classList.toggle('border-emerald-500/30', isPublic);
      }
      if (filtersBar) filtersBar.classList.add('hidden');
      if (playlistsSection) playlistsSection.classList.add('hidden');
      if (artistsSection) artistsSection.classList.add('hidden');
      if (albumsSection) albumsSection.classList.add('hidden');
      if (offlineSection) offlineSection.classList.add('hidden');
      if (tracksHeading) tracksHeading.classList.add('hidden');
      if (tracksContainer) tracksContainer.classList.remove('hidden');
      if (backBtn) backBtn.classList.remove('hidden');

      // Explicit deterministic sort: respects positionKey, positionUpdatedAt, or _originalIdx
      const rawTracks = pl.tracks || [];
      const indexedTracks = rawTracks.map((track, idx) => ({ ...track, _originalIdx: idx }));
      const sortedTracks = indexedTracks.sort((a, b) => {
        const keyA = a.positionKey != null ? Number(a.positionKey) : (a.position != null ? (Number(a.position) + 1) * 1000.0 : (a._originalIdx + 1) * 1000.0);
        const keyB = b.positionKey != null ? Number(b.positionKey) : (b.position != null ? (Number(b.position) + 1) * 1000.0 : (b._originalIdx + 1) * 1000.0);
        if (keyA !== keyB) return keyA - keyB;
        const upA = a.positionUpdatedAt || 0;
        const upB = b.positionUpdatedAt || 0;
        if (upA !== upB) return upB - upA;
        return (a._originalIdx || 0) - (b._originalIdx || 0);
      });

      this.renderTrackListInContainer('library-tracks-container', sortedTracks, !pl.isDailyMix);
      this.switchView('library', { playlistId: pl.id }, pushToStack);
    }

    async openFavoritesView(pushToStack = true) {
      this.activePlaylistId = 'favorites';
      this._currentPlaylistData = null;
      const titleEl = document.getElementById('library-view-title');
      const badgeEl = document.getElementById('library-view-badge');
      const toolbar = document.getElementById('playlist-action-toolbar');
      const filtersBar = document.getElementById('library-filters-bar');
      const backBtn = document.getElementById('btn-back-to-library');

      if (titleEl) titleEl.textContent = 'La tua Libreria';
      if (badgeEl) badgeEl.textContent = 'LIBRERIA PERSONALE';
      if (toolbar) toolbar.classList.add('hidden');
      if (filtersBar) filtersBar.classList.remove('hidden');
      if (backBtn) backBtn.classList.add('hidden');

      await this._applyLibraryFiltersAndRender();
      this.switchView('library', { playlistId: 'favorites' }, pushToStack);
    }

    setLibraryTab(tab = 'all') {
      this.libraryTab = tab || 'all';
      ['all', 'playlists', 'favorites', 'artists', 'albums', 'offline'].forEach(t => {
        const btn = document.getElementById(`lib-tab-${t}`);
        if (btn && btn.classList) {
          btn.classList.toggle('active', t === this.libraryTab);
        }
      });
      this._applyLibraryFiltersAndRender();
    }

    handleLibrarySearch(query = '') {
      this.librarySearchQuery = String(query || '').trim().toLowerCase();
      this._applyLibraryFiltersAndRender();
    }

    handleLibrarySort(sortOrder = 'recent') {
      this.librarySortOrder = sortOrder || 'recent';
      this._applyLibraryFiltersAndRender();
    }

    async _applyLibraryFiltersAndRender() {
      const playlistsSection = document.getElementById('library-playlists-section');
      const artistsSection = document.getElementById('library-artists-section');
      const albumsSection = document.getElementById('library-albums-section');
      const offlineSection = document.getElementById('library-offline-section');
      const tracksHeading = document.getElementById('library-tracks-heading');
      const tracksContainer = document.getElementById('library-tracks-container');

      const [rawPlaylists, rawLiked, rawArtists, rawAlbums, rawOffline] = await Promise.all([
        (this.db && typeof this.db.getUserPlaylists === 'function') ? this.db.getUserPlaylists().catch(() => []) : [],
        (this.db && typeof this.db.getLikedTracks === 'function') ? this.db.getLikedTracks().catch(() => []) : [],
        (this.db && typeof this.db.getFollowedArtists === 'function') ? this.db.getFollowedArtists().catch(() => []) : [],
        (this.db && typeof this.db.getSavedAlbums === 'function') ? this.db.getSavedAlbums().catch(() => []) : [],
        (this.db && typeof this.db.getAudioCacheRecords === 'function') ? this.db.getAudioCacheRecords().catch(() => []) : []
      ]);

      const q = (this.librarySearchQuery || '').trim().toLowerCase();
      const sort = this.librarySortOrder || 'recent';

      // Filter by query
      let playlists = (rawPlaylists || []).filter(p => !q || String(p.title || p.name || '').toLowerCase().includes(q));
      let liked = (rawLiked || []).filter(t => !q || String(t.title || '').toLowerCase().includes(q) || String(t.artist || '').toLowerCase().includes(q));
      let artists = (rawArtists || []).filter(a => !q || String(a.name || '').toLowerCase().includes(q));
      let albums = (rawAlbums || []).filter(a => !q || String(a.title || '').toLowerCase().includes(q) || String(a.artist || '').toLowerCase().includes(q));
      let offline = (rawOffline || []).filter(r => {
        const t = r.track || r;
        return !q || String(t.title || '').toLowerCase().includes(q) || String(t.artist || '').toLowerCase().includes(q);
      });

      // Sort
      if (sort === 'az') {
        playlists = [...playlists].sort((a, b) => String(a.title || a.name || '').localeCompare(String(b.title || b.name || '')));
        liked = [...liked].sort((a, b) => String(a.title || '').localeCompare(String(b.title || '')));
        artists = [...artists].sort((a, b) => String(a.name || '').localeCompare(String(b.name || '')));
        albums = [...albums].sort((a, b) => String(a.title || '').localeCompare(String(b.title || '')));
      } else if (sort === 'count') {
        playlists = [...playlists].sort((a, b) => ((b.tracks || []).length) - ((a.tracks || []).length));
        albums = [...albums].sort((a, b) => (Number(b.trackCount || 0) - Number(a.trackCount || 0)));
      }

      const tab = this.libraryTab || 'all';
      const showPlaylists = tab === 'all' || tab === 'playlists';
      const showFavorites = tab === 'all' || tab === 'favorites';
      const showArtists = tab === 'artists' || (tab === 'all' && artists.length > 0);
      const showAlbums = tab === 'albums' || (tab === 'all' && albums.length > 0);
      const showOffline = tab === 'offline' || (tab === 'all' && offline.length > 0);

      if (playlistsSection) playlistsSection.classList.toggle('hidden', !showPlaylists);
      if (tracksHeading) tracksHeading.classList.toggle('hidden', !showFavorites);
      if (tracksContainer) tracksContainer.classList.toggle('hidden', !showFavorites);
      if (artistsSection) artistsSection.classList.toggle('hidden', !showArtists);
      if (albumsSection) albumsSection.classList.toggle('hidden', !showAlbums);
      if (offlineSection) offlineSection.classList.toggle('hidden', !showOffline);

      if (showPlaylists) {
        await this.renderLibraryPlaylistsGrid(playlists);
      }
      if (showFavorites) {
        this.renderTrackListInContainer('library-tracks-container', liked, false);
      }
      if (showArtists) {
        this.renderLibraryArtistsGrid(artists);
      }
      if (showAlbums) {
        this.renderLibraryAlbumsGrid(albums);
      }
      if (showOffline) {
        this.renderLibraryOfflineTracks(offline);
      }
    }

    renderLibraryArtistsGrid(artists = []) {
      const grid = document.getElementById('library-artists-grid');
      if (!grid) return;
      grid.innerHTML = '';

      if (!artists || artists.length === 0) {
        grid.innerHTML = '<div class="col-span-full py-6 text-center text-xs text-white/40">Non segui ancora nessun artista. Visita il profilo di un artista e clicca su "Segui".</div>';
        return;
      }

      artists.forEach(art => {
        const card = document.createElement('div');
        card.className = 'glass-card p-3.5 rounded-2xl flex flex-col items-center text-center gap-2.5 cursor-pointer hover:bg-white/[0.08] transition-all group';
        const pic = art.pictureUrl || art.picture_big || art.picture_medium || 'logo.png';
        card.innerHTML = `
          <img src="${this._escapeHtml(pic)}" alt="${this._escapeHtml(art.name || 'Artista')}" class="w-20 h-20 rounded-full object-cover shadow-lg border border-white/10 group-hover:scale-105 transition-transform" onerror="this.onerror=null;this.src='logo.png'">
          <div class="overflow-hidden w-full">
            <h4 class="font-bold text-xs text-white truncate">${this._escapeHtml(art.name || 'Artista')}</h4>
            <p class="text-[10px] text-sky-400 font-mono">Seguito</p>
          </div>
        `;
        card.onclick = () => this.openArtistView(art.id);
        grid.appendChild(card);
      });
    }

    renderLibraryAlbumsGrid(albums = []) {
      const grid = document.getElementById('library-albums-grid');
      if (!grid) return;
      grid.innerHTML = '';

      if (!albums || albums.length === 0) {
        grid.innerHTML = '<div class="col-span-full py-6 text-center text-xs text-white/40">Nessun album salvato. Apri un album e clicca su "Salva Album".</div>';
        return;
      }

      albums.forEach(alb => {
        const card = document.createElement('div');
        card.className = 'glass-card p-3 rounded-2xl flex flex-col gap-2 cursor-pointer hover:bg-white/[0.08] transition-all group';
        const cov = alb.coverUrl || alb.cover_big || alb.cover_medium || 'logo.png';
        card.innerHTML = `
          <img src="${this._escapeHtml(cov)}" alt="${this._escapeHtml(alb.title || 'Album')}" class="w-full aspect-square rounded-xl object-cover shadow-lg border border-white/10 group-hover:scale-105 transition-transform" onerror="this.onerror=null;this.src='logo.png'">
          <div class="overflow-hidden w-full">
            <h4 class="font-bold text-xs text-white truncate">${this._escapeHtml(alb.title || 'Album')}</h4>
            <p class="text-[11px] text-white/50 truncate">${this._escapeHtml(alb.artist || '')}</p>
          </div>
        `;
        card.onclick = () => this.openAlbumView(alb.id);
        grid.appendChild(card);
      });
    }

    renderLibraryOfflineTracks(records = []) {
      const list = document.getElementById('library-offline-list');
      if (!list) return;
      list.innerHTML = '';

      if (!records || records.length === 0) {
        list.innerHTML = '<div class="py-6 text-center text-xs text-white/40">Nessun brano salvato nella cache offline. Clicca sull\'icona download accanto a un brano per ascoltarlo anche senza rete.</div>';
        return;
      }

      const tracks = records.map(r => r.track || {
        id: r.trackId,
        title: r.title || r.trackId,
        artist: r.artist || 'Artista',
        coverUrl: r.coverUrl || 'logo.png',
        durationSeconds: r.durationSeconds || 180
      });

      this.renderTrackListInContainer('library-offline-list', tracks, false);
    }

    async toggleCurrentPlaylistPublic() {
      if (!this.activePlaylistId || this.activePlaylistId === 'favorites') return;
      const pl = await this.db.getPlaylistById(this.activePlaylistId);
      if (!pl) return;
      const currentPublic = pl.is_public !== false && pl.isPublic !== false;
      const nextPublic = !currentPublic;
      pl.is_public = nextPublic;
      pl.isPublic = nextPublic;
      this._currentPlaylistData = pl;
      await this.db.savePlaylist(pl);
      if (this.tabSync) {
        this.tabSync.broadcast('PLAYLIST_CHANGED', { action: 'updated', playlistId: this.activePlaylistId, playlist: pl });
      }
      await this.openPlaylistView(this.activePlaylistId, false);
      this._showToast(
        nextPublic ? 'Playlist impostata come Pubblica 🌐' : 'Playlist impostata come Privata 🔒',
        'info'
      );
      this.syncLibraryCloud().catch(() => {});
    }

    async duplicateCurrentPlaylist() {
      if (!this.activePlaylistId || this.activePlaylistId === 'favorites') return;
      const pl = await this.db.getPlaylistById(this.activePlaylistId);
      if (!pl) return;
      const copyPl = {
        id: `pl_${Date.now()}`,
        title: `${pl.title || 'Playlist'} (Copia)`,
        tracks: Array.isArray(pl.tracks) ? pl.tracks.map(t => ({ ...t })) : [],
        is_public: pl.is_public !== false,
        createdAt: Date.now()
      };
      await this.db.savePlaylist(copyPl);
      if (this.tabSync) {
        this.tabSync.broadcast('PLAYLIST_CHANGED', { action: 'created', playlistId: copyPl.id, playlist: copyPl });
      }
      await this.loadPlaylistsSidebar();
      await this.openPlaylistView(copyPl.id);
      this._showToast(`Playlist duplicata come "${copyPl.title}"! 📋`, 'success');
      this.syncLibraryCloud().catch(() => {});
    }

    async sendCurrentPlaylistToQueue() {
      const pl = this._currentPlaylistData;
      if (!pl || !Array.isArray(pl.tracks) || pl.tracks.length === 0) {
        this._showToast('La playlist è vuota', 'info');
        return;
      }
      if (this.party && this.party.roomCode) {
        for (const t of pl.tracks) {
          this.party.addToQueue(t);
        }
        this._showToast(`${pl.tracks.length} brani inviati alla Coda Condivisa Sonora Party! 🎉`, 'success');
        return;
      }
      for (const t of pl.tracks) {
        this.addToQueue(t);
      }
      this._showToast(`${pl.tracks.length} brani aggiunti in coda! 🎶`, 'success');
    }

    renderTrackListInContainer(containerId, tracks, isCustomPlaylist = false) {
      const container = document.getElementById(containerId);
      if (!container) return;
      container.innerHTML = '';

      if (tracks.length === 0) {
        container.innerHTML = '<div class="text-center py-12 text-white/40">Nessun brano salvato qui.</div>';
        return;
      }

      tracks.forEach((track, idx) => {
        const row = document.createElement('div');
        row.className = 'glass-card p-3 rounded-xl flex items-center justify-between gap-4 cursor-pointer group hover:bg-white/[0.06] transition-all';
        if (isCustomPlaylist) {
          row.draggable = true;
          row.setAttribute('data-playlist-index', String(idx));
        }

        const dur = this.audio ? this.audio.formatTime(track.durationSeconds || track.duration) : '0:00';
        const cover = track.coverUrl || track.cover || 'logo.png';
        const encodedTrack = JSON.stringify(track).replace(/"/g, '&quot;');
        
        row.innerHTML = `
          <div class="flex items-center gap-3 overflow-hidden flex-1 min-w-0 pointer-events-none">
            ${isCustomPlaylist ? '<span class="cursor-grab text-white/20 group-hover:text-white/60 pointer-events-auto pr-1" title="Trascina per riordinare"><i data-lucide="grip-vertical" class="w-3.5 h-3.5"></i></span>' : ''}
            <span class="w-6 text-center text-xs font-mono text-white/40 group-hover:hidden">${idx + 1}</span>
            <button class="w-6 text-center hidden group-hover:flex items-center justify-center text-cyan-400">
              <i data-lucide="play" class="w-4 h-4 fill-cyan-400"></i>
            </button>
            <img src="${cover}" alt="Cover" class="w-10 h-10 rounded-lg object-cover bg-black/40 flex-shrink-0">
            <div class="overflow-hidden flex-1 min-w-0">
              <h4 class="font-bold text-sm text-white truncate">${this._escapeHtml(track.title || 'Senza titolo')}</h4>
              <p class="text-xs text-white/50 truncate">${this._escapeHtml(track.artist || 'Sconosciuto')}</p>
            </div>
          </div>
          <div class="flex items-center gap-2 text-xs font-mono text-white/40 flex-shrink-0">
            <button onclick="event.stopPropagation(); sonoraApp.shareTrack(${encodedTrack})" class="p-1.5 rounded-lg hover:bg-white/10 text-white/40 hover:text-sky-400 transition-colors" title="Condividi brano">
              <i data-lucide="share-2" class="w-4 h-4"></i>
            </button>
            <button onclick="event.stopPropagation(); sonoraApp.toggleDownloadTrack(${encodedTrack})" class="p-1.5 rounded-lg hover:bg-white/10 text-white/40 hover:text-emerald-400 transition-colors" data-download-track-id="${track.id}" title="Scarica per ascolto offline">
              <i data-lucide="download" class="w-4 h-4"></i>
            </button>
            <button onclick="event.stopPropagation(); app.promptAddToPlaylist(${encodedTrack})" class="p-1.5 rounded-lg hover:bg-white/10 text-white/40 hover:text-white transition-colors" title="Aggiungi a una playlist">
              <i data-lucide="folder-plus" class="w-4 h-4"></i>
            </button>
            ${isCustomPlaylist ? `
              <button onclick="event.stopPropagation(); app.removeTrackFromCurrentPlaylist('${track.id}')" class="p-1.5 rounded-lg hover:bg-red-500/20 text-white/40 hover:text-red-400 transition-colors" title="Rimuovi dalla playlist">
                <i data-lucide="x" class="w-4 h-4"></i>
              </button>
            ` : ''}
            <span class="tabular-nums">${dur}</span>
          </div>
        `;
        row.onclick = () => this.playTrack(track, tracks, idx);
        container.appendChild(row);
      });

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();

      if (isCustomPlaylist) {
        this._attachPlaylistDragAndDrop(container);
      }
    }

    _attachPlaylistDragAndDrop(container) {
      let draggedIndex = null;
      const rows = container.querySelectorAll('[data-playlist-index]');
      rows.forEach((row) => {
        row.addEventListener('dragstart', (e) => {
          draggedIndex = parseInt(row.getAttribute('data-playlist-index'), 10);
          row.classList.add('opacity-40');
          if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
        });
        row.addEventListener('dragend', () => {
          row.classList.remove('opacity-40');
        });
        row.addEventListener('dragover', (e) => {
          e.preventDefault();
          if (e.dataTransfer) e.dataTransfer.dropEffect = 'move';
        });
        row.addEventListener('drop', (e) => {
          e.preventDefault();
          const targetIndex = parseInt(row.getAttribute('data-playlist-index'), 10);
          if (draggedIndex !== null && !isNaN(targetIndex) && draggedIndex !== targetIndex) {
            this.reorderCurrentPlaylistTracks(draggedIndex, targetIndex);
          }
        });
      });
    }

    async promptRenameCurrentPlaylist() {
      if (!this.activePlaylistId || this.activePlaylistId === 'favorites') return;
      const pl = await this.db.getPlaylistById(this.activePlaylistId);
      if (!pl) return;
      const promptFn = typeof prompt !== 'undefined' ? prompt : (typeof globalThis !== 'undefined' ? globalThis.prompt : null);
      const newTitle = promptFn ? promptFn('Nuovo nome per la playlist:', pl.title) : null;
      if (newTitle && newTitle.trim() && newTitle.trim() !== pl.title) {
        pl.title = newTitle.trim();
        this._currentPlaylistData = pl;
        await this.db.savePlaylist(pl);
        if (this.tabSync) {
          this.tabSync.broadcast('PLAYLIST_CHANGED', { action: 'updated', playlistId: this.activePlaylistId, playlist: pl });
        }
        await this.loadPlaylistsSidebar();
        await this.openPlaylistView(this.activePlaylistId);
        this.syncLibraryCloud().catch(() => {});
      }
    }

    async deleteCurrentPlaylist() {
      if (!this.activePlaylistId || this.activePlaylistId === 'favorites') return;
      const pl = await this.db.getPlaylistById(this.activePlaylistId);
      if (!pl) return;
      const confirmFn = typeof confirm !== 'undefined' ? confirm : (typeof globalThis !== 'undefined' ? globalThis.confirm : null);
      const confirmed = confirmFn ? confirmFn(`Sei sicuro di voler eliminare la playlist "${pl.title}"?`) : true;
      if (confirmed) {
        const deletedId = this.activePlaylistId;
        await this.db.deletePlaylist(deletedId);
        if (this.tabSync) {
          this.tabSync.broadcast('PLAYLIST_CHANGED', { action: 'deleted', playlistId: deletedId });
        }
        this.activePlaylistId = null;
        this._currentPlaylistData = null;
        await this.loadPlaylistsSidebar();
        await this.openFavoritesView();
        this.syncLibraryCloud().catch(() => {});
      }
    }

    async promptAddToPlaylist(track) {
      if (!track) return;
      const tid = String(track.id || track.trackId || track.yt_id || track.mediaId || '');
      if (track.id && String(track.id) !== 'undefined' && String(track.id) !== 'null') {
        this._trackToAddToPlaylist = track;
      } else {
        this._trackToAddToPlaylist = {
          ...track,
          id: tid && tid !== 'undefined' && tid !== 'null' ? tid : `tr_${Date.now()}_${Math.random().toString(36).substr(2, 6)}`
        };
      }
      const modal = document.getElementById('add-to-playlist-modal-overlay');
      const titleEl = document.getElementById('add-to-playlist-track-title');
      const listEl = document.getElementById('add-to-playlist-list');
      if (titleEl) titleEl.textContent = `${track.title} • ${track.artist}`;

      if (listEl) {
        const playlists = await this.db.getUserPlaylists();
        if (playlists.length === 0) {
          listEl.innerHTML = '<div class="text-xs text-white/40 text-center py-4">Nessuna playlist creata. Creane una nuova sotto!</div>';
        } else {
          listEl.innerHTML = playlists.map(p => `
            <button onclick="app.addTrackToSelectedPlaylist('${p.id}')" class="w-full p-2.5 rounded-xl bg-white/[0.03] hover:bg-white/[0.08] border border-white/[0.05] text-left transition-all flex items-center justify-between group">
              <div class="overflow-hidden">
                <p class="text-xs font-bold text-white group-hover:text-emerald-400 truncate">${this._escapeHtml(p.title)}</p>
                <p class="text-[10px] text-white/40">${(p.tracks || []).length} brani</p>
              </div>
              <i data-lucide="plus" class="w-3.5 h-3.5 text-white/40 group-hover:text-emerald-400"></i>
            </button>
          `).join('');
          if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
        }
      }
      if (modal) modal.classList.remove('hidden');
    }

    closeAddToPlaylistModal() {
      const modal = document.getElementById('add-to-playlist-modal-overlay');
      if (modal) modal.classList.add('hidden');
      this._trackToAddToPlaylist = null;
    }

    async addTrackToSelectedPlaylist(playlistId) {
      if (!this._trackToAddToPlaylist || !playlistId) return;
      try {
        await this.db.addTrackToPlaylist(playlistId, this._trackToAddToPlaylist);
        if (this.tabSync) {
          this.tabSync.broadcast('PLAYLIST_CHANGED', { action: 'track_added', playlistId, track: this._trackToAddToPlaylist });
        }
        this.closeAddToPlaylistModal();
        await this.loadPlaylistsSidebar();
        if (this.currentView === 'library' && this.activePlaylistId === playlistId) {
          await this.openPlaylistView(playlistId);
        }
        this.syncLibraryCloud().catch(() => {});
      } catch (e) {
        if (typeof alert !== 'undefined') alert('Errore aggiunta brano: ' + e.message);
      }
    }

    async removeTrackFromCurrentPlaylist(trackId) {
      if (!this.activePlaylistId || this.activePlaylistId === 'favorites') return;
      await this.db.removeTrackFromPlaylist(this.activePlaylistId, trackId);
      if (this.tabSync) {
        this.tabSync.broadcast('PLAYLIST_CHANGED', { action: 'track_removed', playlistId: this.activePlaylistId, trackId });
      }
      const updatedPl = await this.db.getPlaylistById(this.activePlaylistId);
      this._currentPlaylistData = updatedPl;
      await this.openPlaylistView(this.activePlaylistId);
      this.syncLibraryCloud().catch(() => {});
    }

    async reorderCurrentPlaylistTracks(fromIndex, toIndex) {
      if (!this.activePlaylistId || this.activePlaylistId === 'favorites') return;
      const pl = await this.db.getPlaylistById(this.activePlaylistId);
      if (!pl || !Array.isArray(pl.tracks)) return;
      // Sort tracks deterministically first so the DOM index aligns 100% with the array items
      const tracks = [...pl.tracks].sort((a, b) => {
        const posA = a.position != null ? Number(a.position) : (a.positionKey != null ? Number(a.positionKey) : 0);
        const posB = b.position != null ? Number(b.position) : (b.positionKey != null ? Number(b.positionKey) : 0);
        if (posA !== posB) return posA - posB;
        const upA = a.positionUpdatedAt || 0;
        const upB = b.positionUpdatedAt || 0;
        if (upA !== upB) return upB - upA;
        return String(a.id || '').localeCompare(String(b.id || ''));
      });
      const [moved] = tracks.splice(fromIndex, 1);
      tracks.splice(toIndex, 0, moved);
      await this.db.reorderPlaylistTracks(this.activePlaylistId, tracks);
      if (this.tabSync) {
        this.tabSync.broadcast('PLAYLIST_CHANGED', { action: 'reordered', playlistId: this.activePlaylistId });
      }
      const updatedPl = await this.db.getPlaylistById(this.activePlaylistId);
      this._currentPlaylistData = updatedPl;
      await this.openPlaylistView(this.activePlaylistId);
      this.syncLibraryCloud().catch(() => {});
    }

    /**
     * Non-destructive cloud synchronization using read-before-write and tombstones plrem:
     */
    async syncLibraryCloud(options = {}) {
      if (!this.api.token) return; // Only sync when logged in

      try {
        const syncRes = await this.db.syncWithCloud(this.api, options);
        console.log('[Sonora Cloud Sync] Non-destructive sync completed:', syncRes);

        // Broadcast sync completion to other open tabs (Blocco B2)
        if (syncRes && syncRes.success && this.tabSync) {
          this.tabSync.broadcast('SYNC_COMPLETED', {
            revision: syncRes.revision,
            strategy: syncRes.strategy
          });
        }

        // Update all library & favorites UI components
        await this.loadPlaylistsSidebar();
        await this.updateFavoritesCount();

        if (this.currentView === 'library') {
          const currentPlId = this.activePlaylistId;
          if (currentPlId && currentPlId !== 'favorites') {
            await this.openPlaylistView(currentPlId, false);
          } else {
            await this.openFavoritesView(false);
          }
        } else if (this.currentView === 'favorites') {
          await this.openFavoritesView(false);
        } else if (this.currentView === 'wrapped') {
          await this.renderWrappedView();
        }

        if (typeof this.invalidateDailyMixesCache === 'function') {
          this.invalidateDailyMixesCache();
          this.loadDailyMixes(true).catch(() => {});
        }
      } catch (err) {
        console.warn('[Sonora Cloud Sync] Sync failed:', err);
      }
    }

    // =========================================================================
    // SONORA WRAPPED / STATISTICHE D'ASCOLTO (ListeningStatsScreen Parity)
    // =========================================================================

    async renderWrappedView(days = 7, syncCloud = true) {
      if (syncCloud && this.api && this.api.isAuthenticated()) {
        try {
          const cloudState = await this.api.readCloudLibrary();
          if (cloudState && cloudState.listening_stats_json) {
            await this.db._mergeAndPersistCloudListeningStats(cloudState.listening_stats_json);
          }
        } catch (e) {
          console.warn('[Sonora Wrapped] Cloud stats sync error:', e);
        }
      }

      const [stats, weekly, topTracksList] = await Promise.all([
        this.db.getListeningStats(days),
        this.db.getWeeklyBreakdown(),
        this.db.getTopTracks(10, days)
      ]);
      const container = document.getElementById('view-wrapped');
      if (!container) return;

      const totalHours = Math.floor(stats.totalMinutes / 60);
      const remMinutes = stats.totalMinutes % 60;
      const hoursDisplay = totalHours > 0 ? `${totalHours}h ${remMinutes}m` : `${remMinutes} min`;
      const isEmpty = (stats.totalPlays === 0 && (!topTracksList || topTracksList.length === 0));

      container.innerHTML = `
        <div class="space-y-8 max-w-5xl mx-auto py-4">
          <!-- Wrapped Header -->
          <div class="flex items-center justify-between pb-4 border-b border-white/5">
            <div>
              <span class="badge-pill badge-pro mb-1">Sonora Wrapped</span>
              <h2 class="text-3xl font-black text-white tracking-tight mt-1">Le tue Statistiche di Ascolto</h2>
              <p class="text-xs text-white/50 mt-0.5">Analisi d'ascolto studio-grade, affinità generi e podio artisti (sincronizzato con Android)</p>
            </div>
            <!-- Actions: Sync & Days toggle -->
            <div class="flex items-center gap-2">
              <button onclick="sonoraApp.refreshWrappedCloudSync(${days})" class="px-3 py-1.5 rounded-xl bg-white/5 hover:bg-white/10 text-white/70 hover:text-white border border-white/10 flex items-center gap-1.5 transition-all text-xs font-semibold btn-press" title="Sincronizza statistiche con l'app Android">
                <i data-lucide="refresh-cw" class="w-3.5 h-3.5 text-cyan-400"></i>
                <span class="hidden sm:inline">Sincronizza App</span>
              </button>
              <div class="flex items-center bg-white/5 p-1 rounded-xl border border-white/10 text-xs font-semibold">
                <button onclick="sonoraApp.renderWrappedView(7, false)" class="px-3 py-1.5 rounded-lg ${days === 7 ? 'bg-cyan-500 text-black font-bold' : 'text-white/60 hover:text-white'}">7 Giorni</button>
                <button onclick="sonoraApp.renderWrappedView(30, false)" class="px-3 py-1.5 rounded-lg ${days === 30 ? 'bg-cyan-500 text-black font-bold' : 'text-white/60 hover:text-white'}">30 Giorni</button>
              </div>
            </div>
          </div>

          ${isEmpty ? `
            <div class="glass-card p-12 rounded-3xl text-center space-y-4 border border-white/10 max-w-md mx-auto my-8">
              <div class="w-16 h-16 rounded-3xl bg-cyan-500/20 border border-cyan-500/30 mx-auto flex items-center justify-center text-cyan-300">
                <i data-lucide="headphones" class="w-8 h-8"></i>
              </div>
              <div class="space-y-1">
                <h3 class="text-lg font-bold text-white">Nessuna riproduzione qualificata ancora</h3>
                <p class="text-xs text-white/50 leading-relaxed">Ascolta un brano per almeno 30 secondi (Web o App Android) per iniziare a comporre il tuo Sonora Wrapped!</p>
              </div>
            </div>
          ` : `
            <!-- Bento Grid Container for Wrapped Stats -->
            <div class="bento-container">
              <!-- Hero Card Brano #1 Più Ascoltato (Bento Col 12) -->
              ${topTracksList && topTracksList.length > 0 ? `
                <div id="wrapped-hero-card" class="bento-card bento-col-12 p-6 rounded-3xl border border-amber-500/30 bg-gradient-to-r from-amber-500/10 via-black/40 to-transparent relative overflow-hidden group">
                  <div class="flex flex-col md:flex-row md:items-center justify-between gap-6">
                    <div class="flex items-center gap-5 min-w-0">
                      <div class="relative w-24 h-24 rounded-2xl overflow-hidden shadow-2xl flex-shrink-0 border border-white/10 group-hover:scale-105 transition-transform duration-300 bg-white/5">
                        <img src="${topTracksList[0].coverUrl || 'logo.png'}" alt="${topTracksList[0].title}" class="w-full h-full object-cover">
                        <button onclick="sonoraApp.playTopTrack('${topTracksList[0].trackId}')" class="absolute inset-0 bg-black/40 flex items-center justify-center opacity-0 group-hover:opacity-100 transition-opacity">
                          <i data-lucide="play" class="w-8 h-8 text-white fill-white"></i>
                        </button>
                      </div>
                      <div class="space-y-1.5 min-w-0">
                        <div class="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full bg-amber-500/20 border border-amber-500/40 text-amber-300 text-[10px] font-bold tracking-wider uppercase">
                          <i data-lucide="crown" class="w-3.5 h-3.5 fill-amber-400 text-amber-400"></i>
                          <span>BRANO #1 PIÙ ASCOLTATO</span>
                        </div>
                        <h3 class="text-2xl font-black text-white tracking-tight truncate">${topTracksList[0].title}</h3>
                        <p class="text-sm font-semibold text-white/70 truncate">${topTracksList[0].artist}</p>
                        <div class="flex items-center gap-3 text-xs text-white/50 font-mono pt-1">
                          <span class="text-amber-400 font-bold">${topTracksList[0].playCount} riproduzioni</span>
                          <span>•</span>
                          <span>${Math.floor((topTracksList[0].durationSeconds || 180) / 60)}:${String((topTracksList[0].durationSeconds || 180) % 60).padStart(2, '0')}</span>
                        </div>
                      </div>
                    </div>
                    <div class="flex-shrink-0">
                      <button onclick="sonoraApp.playTopTrack('${topTracksList[0].trackId}')" class="px-5 py-3 rounded-2xl bg-amber-400 hover:bg-amber-300 text-black font-extrabold text-xs transition-all flex items-center gap-2 shadow-lg shadow-amber-400/20 btn-press">
                        <i data-lucide="play" class="w-4 h-4 fill-black"></i>
                        <span>Riproduci Brano #1</span>
                      </button>
                    </div>
                  </div>
                </div>
              ` : ''}

              <!-- Metric 1: Listening Time (Bento Col 4) -->
              <div class="bento-card bento-col-4 space-y-2">
                <p class="text-xs text-white/50 font-medium">Tempo di Ascolto</p>
                <h3 class="text-3xl font-black text-white mt-1.5 font-mono">${hoursDisplay}</h3>
                <span class="badge-pill badge-lossless text-[8px]">Qualificati (>30s)</span>
              </div>

              <!-- Metric 2: Total Plays (Bento Col 4) -->
              <div class="bento-card bento-col-4 space-y-2">
                <p class="text-xs text-white/50 font-medium">Brani Ascoltati</p>
                <h3 class="text-3xl font-black text-white mt-1.5 font-mono">${stats.totalPlays}</h3>
                <span class="badge-pill badge-pro text-[8px]">${stats.completedCount} completati</span>
              </div>

              <!-- Metric 3: Distinct Artists (Bento Col 4) -->
              <div class="bento-card bento-col-4 space-y-2">
                <p class="text-xs text-white/50 font-medium">Artisti Diversi</p>
                <h3 class="text-3xl font-black text-white mt-1.5 font-mono">${stats.topArtists.length}</h3>
                <span class="badge-pill badge-live text-[8px]">Esplorazione</span>
              </div>

              <!-- Weekly Lun-Dom Bar Chart (Bento Col 6) -->
              <div class="bento-card bento-col-6 space-y-4">
                <h4 class="text-base font-bold text-white flex items-center justify-between">
                  <span>Minuti d'ascolto giornalieri</span>
                  <span class="text-xs font-mono text-cyan-400 font-bold">${stats.totalMinutes}m totali</span>
                </h4>
                <div class="flex items-end justify-between h-36 gap-2 pt-6 px-2">
                  ${(weekly && weekly.breakdown ? weekly.breakdown : []).map((item) => {
                    const sampleMin = item.minutes || 0;
                    const heightPercent = Math.min(100, Math.max(12, Math.round((item.fraction || 0.06) * 100)));
                    return `
                      <div class="flex-1 flex flex-col items-center gap-2 h-full justify-end group">
                        <span class="text-[10px] font-mono text-cyan-400 opacity-0 group-hover:opacity-100 transition-opacity">${sampleMin}m</span>
                        <div class="w-full max-w-[36px] bg-gradient-to-t from-cyan-500 to-white rounded-t-lg transition-all group-hover:brightness-125" style="height: ${heightPercent}%"></div>
                        <span class="text-xs font-mono text-white/40">${item.label}</span>
                      </div>
                    `;
                  }).join('')}
                </div>
              </div>

              <!-- Top Artists Podium (Bento Col 6) -->
              <div class="bento-card bento-col-6 space-y-4">
                <h4 class="text-base font-bold text-white">I tuoi Artisti Più Ascoltati</h4>
                <div class="space-y-3">
                  ${stats.topArtists.slice(0, 5).map(([artist, count], i) => {
                    const maxPlays = stats.topArtists[0] ? stats.topArtists[0][1] : 1;
                    const percent = Math.round((count / maxPlays) * 100);
                    return `
                      <div class="flex items-center gap-3">
                        <span class="w-5 text-xs font-bold font-mono text-cyan-400">#${i + 1}</span>
                        <div class="flex-1">
                          <div class="flex justify-between text-xs font-semibold mb-1">
                            <span class="text-white">${artist}</span>
                            <span class="text-white/50">${count} riproduzioni</span>
                          </div>
                          <div class="w-full h-2 bg-white/10 rounded-full overflow-hidden">
                            <div class="h-full bg-cyan-400 rounded-full" style="width: ${percent}%"></div>
                          </div>
                        </div>
                      </div>
                    `;
                  }).join('')}
                  ${stats.topArtists.length === 0 ? '<p class="text-xs text-white/40 text-center py-4">Ascolta musica per sbloccare il podio artisti.</p>' : ''}
                </div>
              </div>

              <!-- Top 10 Tracks Chart (Bento Col 12) -->
              ${topTracksList && topTracksList.length > 0 ? `
                <div class="bento-card bento-col-12 space-y-4">
                  <div class="flex items-center justify-between">
                    <div>
                      <h4 class="text-base font-bold text-white flex items-center gap-2">
                        <span>La tua Top 10</span>
                        <span class="badge-pill badge-live text-[8px]">CLASSIFICA</span>
                      </h4>
                      <p class="text-xs text-white/50">I brani più suonati nel periodo selezionato</p>
                    </div>
                  </div>
                  <div class="space-y-1 divide-y divide-white/5">
                    ${topTracksList.map((t, idx) => `
                      <div onclick="sonoraApp.playTopTrack('${t.trackId}')" class="flex items-center justify-between p-2.5 rounded-xl hover:bg-white/5 cursor-pointer transition-colors group">
                        <div class="flex items-center gap-3 min-w-0">
                          <span class="w-6 text-center text-xs font-bold font-mono ${idx < 3 ? 'text-amber-400' : 'text-white/40'}">#${idx + 1}</span>
                          <div class="w-10 h-10 rounded-lg overflow-hidden flex-shrink-0 bg-white/5 border border-white/10 relative">
                            <img src="${t.coverUrl || 'logo.png'}" alt="" class="w-full h-full object-cover">
                            <div class="absolute inset-0 bg-black/40 flex items-center justify-center opacity-0 group-hover:opacity-100 transition-opacity">
                              <i data-lucide="play" class="w-4 h-4 text-white fill-white"></i>
                            </div>
                          </div>
                          <div class="min-w-0">
                            <p class="text-xs font-bold text-white group-hover:text-cyan-400 transition-colors truncate">${t.title}</p>
                            <p class="text-[11px] text-white/50 truncate">${t.artist}</p>
                          </div>
                        </div>
                        <div class="flex items-center gap-4 text-xs font-mono text-white/40 flex-shrink-0">
                          <span class="badge-pill badge-pro text-[9px]">${t.playCount} play</span>
                          <span>${Math.floor((t.durationSeconds || 180) / 60)}:${String((t.durationSeconds || 180) % 60).padStart(2, '0')}</span>
                        </div>
                      </div>
                    `).join('')}
                  </div>
                </div>
              ` : ''}
            </div>
          `}
        </div>
      `;

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    async refreshWrappedCloudSync(days = 7) {
      this._showToast('Sincronizzazione statistiche con l\'app Android in corso... 🔄', 'info');
      try {
        if (!this.api || !this.api.isAuthenticated()) {
          this._showToast('Accedi al tuo account Sonora per sincronizzare con l\'app Android', 'info');
          return;
        }
        const cloudState = await this.api.readCloudLibrary();
        if (cloudState && cloudState.listening_stats_json) {
          await this.db._mergeAndPersistCloudListeningStats(cloudState.listening_stats_json);
          this._showToast('Statistiche sincronizzate con successo dall\'app Android! 📱🎧', 'success');
        } else {
          this._showToast('Statistiche cloud già aggiornate all\'ultima versione.', 'info');
        }
        await this.renderWrappedView(days, false);
      } catch (err) {
        this._showToast('Errore sincronizzazione cloud: ' + (err.message || 'Riprova più tardi'), 'error');
      }
    }

    async playTopTrack(trackId) {
      if (!trackId) return;
      try {
        const events = await this.db.getRecentlyPlayed(500);
        const ev = events.find(e => String(e.trackId || (e.track && e.track.id)) === String(trackId));
        if (ev && ev.track) {
          await this.playTrack(ev.track);
          return;
        }
        const liked = await this.db.getLikedTracks();
        const lk = liked.find(t => String(t.id) === String(trackId));
        if (lk) {
          await this.playTrack(lk);
          return;
        }
        const topChart = await this.db.getTopTracks(50, 30);
        const topMatch = topChart.find(t => String(t.trackId) === String(trackId));
        if (topMatch) {
          await this.playTrack({
            id: topMatch.trackId,
            title: topMatch.title,
            artist: topMatch.artist,
            coverUrl: topMatch.coverUrl || 'logo.png',
            durationSeconds: topMatch.durationSeconds || 180,
            duration: topMatch.durationSeconds || 180
          });
          return;
        }
        await this.playTrack({ id: trackId, title: 'Brano #' + trackId, artist: 'Artista' });
      } catch (err) {
        console.error('[Sonora Wrapped] Error playing top track:', err);
      }
    }

    // =========================================================================
    // UI VIEW SWITCHING & DOM HELPERS
    // =========================================================================

    /** Sincronizza l'hash di navigazione (browser Back/Forward) supportando deep-link per viste ed entità (artist, album, playlist). */
    _syncHistory(viewName, data = null) {
      if (this._suppressHistory) return;
      try {
        if (typeof history !== 'undefined' && typeof history.pushState === 'function' && typeof location !== 'undefined') {
          let hash = '#';
          if (viewName && viewName !== 'discover') {
            if (viewName === 'artist' && data && data.artistId) {
              hash = `#artist/${encodeURIComponent(data.artistId)}`;
            } else if (viewName === 'album' && data && data.albumId) {
              hash = `#album/${encodeURIComponent(data.albumId)}`;
            } else if (viewName === 'library' && data && data.playlistId) {
              hash = `#playlist/${encodeURIComponent(data.playlistId)}`;
            } else if (viewName === 'user-profile' && data && data.username) {
              hash = `#user/${encodeURIComponent(data.username)}`;
            } else if (viewName === 'category' && data && data.categoryName) {
              hash = `#category/${encodeURIComponent(data.categoryName)}`;
            } else {
              hash = `#${encodeURIComponent(viewName)}`;
            }
          }
          const currentState = (history && typeof history.state === 'object' && history.state) ? history.state : null;
          const isSameHash = location.hash === hash;
          const isSameEntity = currentState &&
            currentState.sonoraView === viewName &&
            (currentState.sonoraData?.artistId === data?.artistId) &&
            (currentState.sonoraData?.albumId === data?.albumId) &&
            (currentState.sonoraData?.playlistId === data?.playlistId) &&
            (currentState.sonoraData?.username === data?.username);

          if (!isSameHash || !isSameEntity) {
            history.pushState({ sonoraView: viewName, sonoraData: data }, '', hash);
          }
        }
      } catch (_) {}
    }

    _viewFromHash() {
      try {
        if (typeof location === 'undefined' || !location.hash) return null;
        const raw = decodeURIComponent(String(location.hash).replace(/^#\/?/, '')).trim();
        if (!raw) return null;

        if (raw.startsWith('artist/')) {
          const artistId = raw.slice(7).trim();
          return { view: 'artist', data: { artistId }, toString() { return this.view; } };
        }
        if (raw.startsWith('album/')) {
          const albumId = raw.slice(6).trim();
          return { view: 'album', data: { albumId }, toString() { return this.view; } };
        }
        if (raw.startsWith('playlist/')) {
          const playlistId = raw.slice(9).trim();
          return { view: 'library', data: { playlistId }, toString() { return this.view; } };
        }
        if (raw.startsWith('track/')) {
          const trackId = raw.slice(6).trim();
          return { view: 'track', data: { trackId }, toString() { return this.view; } };
        }
        if (raw.startsWith('user/')) {
          const username = raw.slice(5).trim();
          return { view: 'user-profile', data: { username }, toString() { return this.view; } };
        }
        if (raw.startsWith('category/')) {
          const categoryName = decodeURIComponent(raw.slice(9).trim());
          return { view: 'category', data: { categoryName }, toString() { return this.view; } };
        }

        const allowed = ['discover', 'search', 'party', 'community', 'library', 'wrapped', 'settings', 'artist', 'album', 'user-profile', 'category'];
        if (allowed.includes(raw)) {
          return { view: raw, data: null, toString() { return this.view; } };
        }
        return null;
      } catch (_) {
        return null;
      }
    }

    /** Risolve e riproduce un brano condiviso tramite deep-link #track/{id}. */
    async openSharedTrack(trackId) {
      if (!trackId) return;
      try {
        const cleanId = String(trackId).trim();
        let found = (this.queue || []).find(t => String(t.id) === cleanId);
        if (!found && this.db && typeof this.db.getTrack === 'function') {
          found = await this.db.getTrack(cleanId);
        }
        if (!found && this.api && typeof this.api.getDeezer === 'function') {
          const dzId = cleanId.replace(/^dz_|^trk_/, '');
          if (/^\d+$/.test(dzId)) {
            const rawTrack = await this.api.getDeezer(`track/${dzId}`);
            if (rawTrack && rawTrack.id) {
              found = this.normalizeDeezerTrack(
                rawTrack,
                rawTrack.artist ? rawTrack.artist.name : 'Artista',
                rawTrack.album ? (rawTrack.album.cover_big || rawTrack.album.cover_medium) : 'logo.png',
                rawTrack.album ? rawTrack.album.title : ''
              );
            }
          }
        }
        if (found) {
          await this.playTrack(found);
        }
      } catch (err) {
        console.warn('[Sonora] Impossibile aprire il brano condiviso:', err);
      }
    }

    /** Inizializza il routing da history/hash: il tasto Back non esce più dall'app e rispetta le entità. */
    _initHistory() {
      try {
        if (typeof window === 'undefined' || typeof window.addEventListener !== 'function') return;
        const navigateToViewOrEntity = (view, data) => {
          if (!view) return;
          this._suppressHistory = true;
          try {
            if (view === 'artist' && data && data.artistId) {
              this.openArtistView(data.artistId, false);
            } else if (view === 'album' && data && data.albumId) {
              this.openAlbumView(data.albumId, false);
            } else if (view === 'library' && data && data.playlistId) {
              this.openPlaylistView(data.playlistId, false);
            } else if (view === 'category' && data && data.categoryName) {
              this.openCategoryView(data.categoryName, null, false);
            } else if (view === 'user-profile' && data && data.username) {
              this.openUserProfileView(data.username, false);
            } else if (view === 'track' && data && data.trackId) {
              this.switchView('discover', null, false);
              this.openSharedTrack(data.trackId);
            } else {
              this.switchView(view, data, false);
            }
          } finally {
            this._suppressHistory = false;
          }
        };

        window.addEventListener('popstate', (e) => {
          const state = e && e.state;
          const parsed = this._viewFromHash();
          const view = (state && state.sonoraView) || (parsed && parsed.view);
          const data = (state && state.sonoraData) || (parsed && parsed.data);
          if (view) {
            navigateToViewOrEntity(view, data);
          }
        });

        const initial = this._viewFromHash();
        if (initial) {
          navigateToViewOrEntity(initial.view, initial.data);
        }
      } catch (_) {}
    }

    /** Apre/chiude il drawer di navigazione su mobile (no-op su desktop). */
    toggleMobileNav(force) {
      if (typeof document === 'undefined' || !document.querySelector) return;
      const sidebar = document.querySelector('.sidebar-wrapper');
      const backdrop = document.getElementById('mobile-nav-backdrop');
      if (!sidebar) return;
      const open = force !== undefined ? Boolean(force) : !sidebar.classList.contains('mobile-open');
      sidebar.classList.toggle('mobile-open', open);
      if (backdrop) backdrop.classList.toggle('hidden', !open);
    }

    switchView(viewName, data = null, pushToStack = true) {
      // Chiude il drawer di navigazione mobile dopo ogni cambio vista.
      this.toggleMobileNav(false);
      if (viewName === 'favorites') {
        this.openFavoritesView(pushToStack);
        return;
      }
      if (viewName === 'library' && (!data || !data.playlistId)) {
        this.openFavoritesView(pushToStack);
        if (this.api && this.api.isAuthenticated()) {
          this.syncLibraryCloud().catch(() => {});
        }
        return;
      }
      if (viewName === 'lyrics') {
        this.openFullscreenLyrics();
        return;
      }

      this.currentView = viewName;
      this.currentViewData = data;
      this._syncHistory(viewName, data);

      if (pushToStack && this.navStack) {
        const top = this.navStack.peek();
        if (!top || top.view !== viewName || JSON.stringify(top.data) !== JSON.stringify(data)) {
          this.navStack.push(viewName, data);
        }
      }

      // Hide all views
      ['discover', 'search', 'library', 'lyrics', 'party', 'community', 'user-profile', 'wrapped', 'settings', 'artist', 'album', 'category'].forEach((v) => {
        const el = document.getElementById(`view-${v}`);
        if (el) el.classList.add('hidden');
      });

      // Show target view
      const target = document.getElementById(`view-${viewName}`);
      if (target) target.classList.remove('hidden');

      // Update sidebar nav active state preserving .nav-link-btn styling
      ['discover', 'search', 'party', 'community', 'library', 'wrapped', 'settings'].forEach((v) => {
        const navBtn = document.getElementById(`nav-${v}`);
        if (navBtn && navBtn.classList) {
          navBtn.classList.add('nav-link-btn');
          navBtn.classList.toggle('active', v === viewName || (v === 'community' && viewName === 'user-profile') || (v === 'search' && viewName === 'category'));
        }
      });

      // Lazy render dynamic views
      if (viewName === 'wrapped') {
        this.renderWrappedView(7);
      } else if (viewName === 'party') {
        this._renderPartyView();
      } else if (viewName === 'community') {
        this.renderCommunityView();
      } else if (viewName === 'settings') {
        this._renderSettingsView();
      } else if (viewName === 'search') {
        const searchInput = document.getElementById('global-search-input');
        if (!searchInput || !searchInput.value.trim()) {
          const homeState = document.getElementById('search-home-state');
          const resultsState = document.getElementById('search-results-state');
          if (homeState) homeState.classList.remove('hidden');
          if (resultsState) resultsState.classList.add('hidden');
          this.renderSearchHome();
        }
      }
    }

    _createTrackCard(track, rankNum = null, trackContext = null) {
      const card = document.createElement('div');
      card.className = 'glass-card p-3 rounded-2xl flex items-center justify-between gap-3 cursor-pointer group min-w-0 w-full overflow-hidden';

      const cover = track.coverUrl || track.cover || 'logo.png';
      const durSec = Number(track.durationSeconds || track.duration || 0);
      const durationStr = (this.audio && typeof this.audio.formatTime === 'function')
        ? this.audio.formatTime(durSec)
        : `${Math.floor(durSec / 60)}:${('0' + (Math.floor(durSec) % 60)).slice(-2)}`;

      card.innerHTML = `
        <div class="flex items-center gap-3 overflow-hidden min-w-0 flex-1">
          ${rankNum !== null ? `<span class="w-5 text-center text-xs font-mono font-bold text-white/40 group-hover:hidden">${rankNum}</span>` : ''}
          <div class="w-5 text-center hidden group-hover:flex items-center justify-center text-cyan-400">
            <i data-lucide="play" class="w-4 h-4 fill-cyan-400"></i>
          </div>
          <img src="${this._escapeHtml(cover)}" alt="Cover" class="w-12 h-12 rounded-xl object-cover bg-black/40 flex-shrink-0 shadow-md" onerror="this.onerror=null;this.src='logo.png'">
          <div class="overflow-hidden min-w-0 flex-1">
            <h4 class="font-bold text-sm text-white truncate max-w-[170px] sm:max-w-xs md:max-w-none">${this._escapeHtml(track.title)}</h4>
            <p class="text-xs text-white/50 truncate max-w-[170px] sm:max-w-xs md:max-w-none">${this._escapeHtml(track.artist)}</p>
          </div>
        </div>
        <div class="flex items-center gap-1.5 flex-shrink-0">
          <button type="button" data-action="queue" class="opacity-0 group-hover:opacity-100 p-1.5 rounded-lg text-white/40 hover:text-emerald-400 hover:bg-white/10 transition-all" title="Aggiungi in coda">
            <i data-lucide="list-plus" class="w-4 h-4"></i>
          </button>
          <button type="button" data-action="playlist" class="opacity-0 group-hover:opacity-100 p-1.5 rounded-lg text-white/40 hover:text-emerald-400 hover:bg-white/10 transition-all" title="Aggiungi a playlist">
            <i data-lucide="folder-plus" class="w-4 h-4"></i>
          </button>
          <span class="text-xs font-mono text-white/40 ml-0.5">${durationStr}</span>
        </div>
      `;

      const queueBtn = typeof card.querySelector === 'function' ? card.querySelector('[data-action="queue"]') : null;
      if (queueBtn && typeof queueBtn.addEventListener === 'function') {
        queueBtn.addEventListener('click', (e) => {
          e.stopPropagation();
          this.addToQueue(track);
        });
      }
      const plBtn = typeof card.querySelector === 'function' ? card.querySelector('[data-action="playlist"]') : null;
      if (plBtn && typeof plBtn.addEventListener === 'function') {
        plBtn.addEventListener('click', (e) => {
          e.stopPropagation();
          this.openAddToPlaylistModal(track);
        });
      }

      card.onclick = () => {
        this.playTrack(track, trackContext);
      };

      return card;
    }

    _updateBottomBarTrackInfo(track) {
      const titleEl = document.getElementById('bottom-track-title');
      const artistEl = document.getElementById('bottom-track-artist');
      const coverImg = document.getElementById('bottom-cover-img');
      const drawerTitle = document.getElementById('drawer-title');
      const drawerArtist = document.getElementById('drawer-artist');
      const drawerCover = document.getElementById('drawer-cover-img');

      const cover = track.coverUrl || track.cover || 'logo.png';

      if (titleEl) titleEl.textContent = track.title;
      if (artistEl) artistEl.textContent = track.artist;
      if (coverImg) {
        coverImg.crossOrigin = 'anonymous';
        coverImg.src = cover;
      }

      if (drawerTitle) drawerTitle.textContent = track.title;
      if (drawerArtist) drawerArtist.textContent = track.artist;
      if (drawerCover) {
        drawerCover.crossOrigin = 'anonymous';
        drawerCover.src = cover;
      }

      this.isTrackLiked(track.id).then((liked) => {
        this._updateHeartButtonUI(track.id, liked);
      });

      if (typeof window !== 'undefined' && window.sonoraAmbient && track) {
        window.sonoraAmbient.updateFromTrack(track);
      }
    }

    _updatePlayPauseButtonUI(isPlaying) {
      const icon = document.getElementById('play-pause-icon');
      const btn = document.getElementById('btn-play-pause');
      if (btn) {
        btn.setAttribute('aria-label', isPlaying ? 'Pausa (Spazio)' : 'Riproduci (Spazio)');
        btn.setAttribute('aria-pressed', isPlaying ? 'true' : 'false');
      }
      if (icon) {
        icon.setAttribute('data-lucide', isPlaying ? 'pause' : 'play');
        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      }
      if (isPlaying) {
        this._updateBufferingUI(false);
      }
    }

    _updateBufferingUI(isBuffering) {
      const btn = document.getElementById('btn-play-pause');
      if (!btn) return;
      if (isBuffering) {
        btn.classList.add('is-buffering');
        btn.setAttribute('aria-busy', 'true');
      } else {
        btn.classList.remove('is-buffering');
        btn.removeAttribute('aria-busy');
      }
    }

    _updateHeartButtonUI(trackId, isLiked) {
      const btn = document.getElementById('bottom-heart-btn');
      if (!btn) return;
      btn.setAttribute('aria-pressed', isLiked ? 'true' : 'false');
      btn.setAttribute('aria-label', isLiked ? 'Rimuovi dai Preferiti' : 'Aggiungi ai Preferiti');
      btn.innerHTML = isLiked
        ? '<i data-lucide="heart" class="w-4 h-4 fill-emerald-400 text-emerald-400"></i>'
        : '<i data-lucide="heart" class="w-4 h-4 text-white/60"></i>';
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    _updateScrubberUI(currentTime, duration) {
      const curEl = document.getElementById('time-current');
      const totEl = document.getElementById('time-total');
      const fillEl = document.getElementById('timeline-fill');
      const thumbEl = document.getElementById('timeline-thumb');
      const timeline = document.getElementById('timeline-container');

      const curFormatted = this.audio.formatTime(currentTime);
      const totFormatted = this.audio.formatTime(duration);

      if (curEl) curEl.textContent = curFormatted;
      if (totEl) totEl.textContent = totFormatted;

      const percent = duration > 0 ? Math.min(100, Math.max(0, (currentTime / duration) * 100)) : 0;
      if (fillEl) fillEl.style.width = `${percent}%`;
      if (thumbEl) thumbEl.style.left = `${percent}%`;
      if (timeline) {
        timeline.setAttribute('aria-valuenow', String(Math.round(percent)));
        timeline.setAttribute('aria-valuetext', `${curFormatted} di ${totFormatted}`);
      }
    }

    _bindUIEventListeners() {
      // Timeline Scrubber Dragging & Seeking (fallback when UIEnhancements pointer capture is absent)
      const timeline = document.getElementById('timeline-container');
      const hasUIEnhancements = Boolean((typeof window !== 'undefined' && window.UIEnhancements) || global.UIEnhancements);
      if (timeline && !hasUIEnhancements) {
        const handleSeek = (e) => {
          const rect = timeline.getBoundingClientRect();
          const clickX = e.clientX - rect.left;
          const fraction = Math.max(0, Math.min(1, clickX / rect.width));
          const dur = (this.audio && typeof this.audio.duration === 'number' && this.audio.duration > 0)
            ? this.audio.duration
            : (this.audio && this.audio.currentTrack ? Number(this.audio.currentTrack.durationSeconds || this.audio.currentTrack.duration || 0) : 0);
          this.audio.seek(fraction * dur);
        };

        timeline.addEventListener('click', handleSeek);
      }

      // Search input keydown
      const searchInput = document.getElementById('global-search-input');
      if (searchInput) {
        searchInput.addEventListener('input', (e) => this.handleSearchInput(e.target.value));
      }

      // Keyboard shortcuts: Space (Play/Pause), Arrow Right/Left (Seek ±5s), Ctrl+K (Search)
      if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
        window.addEventListener('keydown', (e) => {
          // Ignore typing in input fields or focused buttons
          const tag = (e.target && e.target.tagName) ? e.target.tagName.toUpperCase() : '';
          if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || tag === 'BUTTON' || (e.target && e.target.isContentEditable)) return;

          if (e.code === 'Space') {
            e.preventDefault();
            this.togglePlayPause();
          } else if (e.code === 'ArrowRight' || e.key === 'ArrowRight') {
            e.preventDefault();
            this.audio.seek(this.audio.currentTime + 5);
          } else if (e.code === 'ArrowLeft' || e.key === 'ArrowLeft') {
            e.preventDefault();
            this.audio.seek(Math.max(0, this.audio.currentTime - 5));
          } else if (!hasUIEnhancements && (e.ctrlKey || e.metaKey) && e.key && e.key.toLowerCase() === 'k') {
            e.preventDefault();
            if (searchInput) searchInput.focus();
          }
        });
      }
    }

    _bindPWAInstallPrompt() {
      if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
        window.addEventListener('beforeinstallprompt', (e) => {
          e.preventDefault();
          this.deferredPrompt = e;
          const btn = document.getElementById('btn-install-pwa');
          if (btn) {
            btn.classList.remove('hidden');
            btn.onclick = async () => {
              if (this.deferredPrompt) {
                this.deferredPrompt.prompt();
                const { outcome } = await this.deferredPrompt.userChoice;
                if (outcome === 'accepted') {
                  btn.classList.add('hidden');
                }
                this.deferredPrompt = null;
              }
            };
          }
        });
      }
    }

    checkUrlParameters() {
      const params = new URLSearchParams(window.location.search);
      const partyCode = params.get('party');
      if (partyCode) {
        this.joinPartyRoom(partyCode);
      }
    }

    // =========================================================================
    // AUTHENTICATION & MODAL CONTROLS
    // =========================================================================

    handleProfileClick() {
      if (this.api && this.api.isAuthenticated()) {
        if (global.UIEnhancements && typeof global.UIEnhancements.toggleProfileDropdown === 'function') {
          global.UIEnhancements.toggleProfileDropdown();
        }
      } else {
        this.openAuthModal();
      }
    }

    openAuthModal() {
      const modal = document.getElementById('auth-modal-overlay');
      if (modal) modal.classList.remove('hidden');
      if (!this.api || !this.api.isAuthenticated()) {
        this.switchAuthTab('login');
      }
      this.updateAuthUI();
    }

    closeAuthModal() {
      const modal = document.getElementById('auth-modal-overlay');
      if (modal) modal.classList.add('hidden');
    }

    updateAuthUI() {
      const nameEl = document.getElementById('sidebar-user-name');
      const tierEl = document.getElementById('sidebar-user-tier');
      const proBadge = document.getElementById('header-pro-badge');
      const step1 = document.getElementById('auth-form-step1');
      const step2 = document.getElementById('auth-form-step2');
      const regForm = document.getElementById('auth-form-register');
      const regOtpForm = document.getElementById('auth-form-register-otp');
      const forgotForm = document.getElementById('auth-form-forgot');
      const resetForm = document.getElementById('auth-form-reset');
      const tabsNav = document.getElementById('auth-tabs-nav');
      const loggedIn = document.getElementById('auth-logged-in-state');
      const userDisplay = document.getElementById('auth-user-display');
      const emailDisplay = document.getElementById('auth-email-display');
      const tierBadge = document.getElementById('auth-tier-badge');
      const proBox = document.getElementById('auth-pro-redemption-box');
      const topbarName = document.getElementById('topbar-user-name');
      const topbarRing = document.getElementById('topbar-avatar-ring');
      const topbarAvatar = document.getElementById('topbar-avatar-img');
      const sidebarAvatar = document.getElementById('sidebar-avatar-img');
      const menuDisplay = document.getElementById('menu-user-display');
      const menuTier = document.getElementById('menu-user-tier');
      const menuLoginBtn = document.getElementById('menu-login-btn');
      const menuAccountBtn = document.getElementById('menu-account-btn');
      const menuEditBtn = document.getElementById('menu-edit-profile-btn');
      const menuDivider = document.getElementById('menu-divider');
      const menuLogoutBtn = document.getElementById('menu-logout-btn');

      if (this.api.user && this.api.token) {
        if (this.party) {
          this.party.token = this.api.token || '';
          this.party.userId = this.api.user.id || this.party.userId;
          this.party.displayName = this.api.user.username || this.party.displayName;
        }
        const u = this.api.user;
        const isPro = Boolean(this.api.isPro ? this.api.isPro() : (u.is_pro || u.isPro || u.account_tier === 'pro' || u.accountTier === 'pro'));
        const displayName = u.display_name || u.displayName || u.username || 'Utente';
        if (nameEl) nameEl.textContent = displayName;
        if (tierEl) tierEl.textContent = isPro ? 'Sonora Pro 👑' : 'Modalità Free';
        if (proBadge) proBadge.style.display = isPro ? 'inline-flex' : 'none';
        if (topbarName) topbarName.textContent = displayName;
        if (topbarRing) topbarRing.classList.toggle('is-pro', isPro);
        if (menuDisplay) menuDisplay.textContent = displayName;
        if (menuTier) menuTier.textContent = isPro ? 'Sonora Pro a Vita 👑' : 'Modalità Free';

        if (menuLoginBtn) menuLoginBtn.classList.add('hidden');
        if (menuAccountBtn) menuAccountBtn.classList.remove('hidden');
        if (menuEditBtn) menuEditBtn.classList.remove('hidden');
        if (menuDivider) menuDivider.classList.remove('hidden');
        if (menuLogoutBtn) menuLogoutBtn.classList.remove('hidden');

        let avatarSrc = 'logo.png';
        if (u.avatar_url) {
          avatarSrc = u.avatar_url.startsWith('http') ? u.avatar_url : `${this.api.baseUrl}${u.avatar_url.startsWith('/') ? '' : '/'}${u.avatar_url}`;
        }
        if (topbarAvatar) topbarAvatar.src = avatarSrc;
        if (sidebarAvatar) sidebarAvatar.src = avatarSrc;

        if (tabsNav) tabsNav.classList.add('hidden');
        [step1, step2, regForm, regOtpForm, forgotForm, resetForm].forEach(f => { if (f) f.classList.add('hidden'); });
        if (loggedIn) loggedIn.classList.remove('hidden');
        if (userDisplay) userDisplay.textContent = displayName;
        if (emailDisplay) emailDisplay.textContent = u.email || '';
        if (tierBadge) {
          tierBadge.textContent = isPro ? '👑 PRO' : 'FREE';
          tierBadge.className = isPro ? 'badge-pill badge-pro text-[10px] font-bold' : 'badge-pill badge-lossless text-[10px] font-bold';
        }
        if (proBox) {
          proBox.classList.toggle('hidden', isPro);
        }
      } else {
        if (this.party) {
          this.party.token = '';
        }
        if (nameEl) nameEl.textContent = 'Accedi a Sonora';
        if (tierEl) tierEl.textContent = 'Modalità Free';
        if (proBadge) proBadge.style.display = 'none';
        if (topbarName) topbarName.textContent = 'Accedi';
        if (topbarRing) topbarRing.classList.remove('is-pro');
        if (topbarAvatar) topbarAvatar.src = 'logo.png';
        if (sidebarAvatar) sidebarAvatar.src = 'logo.png';
        if (menuDisplay) menuDisplay.textContent = 'Ospite Sonora';
        if (menuTier) menuTier.textContent = 'Modalità Free';

        if (menuLoginBtn) menuLoginBtn.classList.remove('hidden');
        if (menuAccountBtn) menuAccountBtn.classList.add('hidden');
        if (menuEditBtn) menuEditBtn.classList.add('hidden');
        if (menuDivider) menuDivider.classList.add('hidden');
        if (menuLogoutBtn) menuLogoutBtn.classList.add('hidden');

        if (loggedIn) loggedIn.classList.add('hidden');
        this.switchAuthTab('login');
      }
    }

    switchAuthTab(tab) {
      const step1 = document.getElementById('auth-form-step1');
      const step2 = document.getElementById('auth-form-step2');
      const reg = document.getElementById('auth-form-register');
      const regOtp = document.getElementById('auth-form-register-otp');
      const forgot = document.getElementById('auth-form-forgot');
      const reset = document.getElementById('auth-form-reset');
      const tabsNav = document.getElementById('auth-tabs-nav');
      const tabLogin = document.getElementById('tab-btn-login');
      const tabRegister = document.getElementById('tab-btn-register');

      // Hide all forms first
      [step1, step2, reg, regOtp, forgot, reset].forEach(f => { if (f) f.classList.add('hidden'); });

      if (tab === 'login') {
        if (step1) step1.classList.remove('hidden');
        if (tabsNav) tabsNav.classList.remove('hidden');
        if (tabLogin) {
          tabLogin.className = 'flex-1 py-1.5 rounded-lg text-xs font-bold transition-all bg-white text-black shadow-sm';
        }
        if (tabRegister) {
          tabRegister.className = 'flex-1 py-1.5 rounded-lg text-xs font-bold text-white/60 hover:text-white transition-all';
        }
      } else if (tab === 'register') {
        if (reg) reg.classList.remove('hidden');
        if (tabsNav) tabsNav.classList.remove('hidden');
        if (tabLogin) {
          tabLogin.className = 'flex-1 py-1.5 rounded-lg text-xs font-bold text-white/60 hover:text-white transition-all';
        }
        if (tabRegister) {
          tabRegister.className = 'flex-1 py-1.5 rounded-lg text-xs font-bold transition-all bg-white text-black shadow-sm';
        }
      } else if (tab === 'register-otp') {
        if (regOtp) regOtp.classList.remove('hidden');
        if (tabsNav) tabsNav.classList.add('hidden');
      } else if (tab === 'forgot') {
        if (forgot) forgot.classList.remove('hidden');
        if (tabsNav) tabsNav.classList.add('hidden');
      } else if (tab === 'reset') {
        if (reset) reset.classList.remove('hidden');
        if (tabsNav) tabsNav.classList.add('hidden');
      }
    }

    async submitLogin(e) {
      if (e && e.preventDefault) e.preventDefault();
      const usernameInput = document.getElementById('login-username');
      const passwordInput = document.getElementById('login-password');
      const errorMsg = document.getElementById('login-error-msg');
      const btn = document.getElementById('btn-submit-login');

      if (!usernameInput || !passwordInput) return;
      if (errorMsg) errorMsg.classList.add('hidden');

      if (btn) {
        btn.disabled = true;
        btn.textContent = 'Accesso in corso...';
      }

      try {
        const res = await this.api.login(usernameInput.value.trim(), passwordInput.value);
        if (res.requires_2fa) {
          // Transition to Step 2 (2FA OTP)
          const step1 = document.getElementById('auth-form-step1');
          const step2 = document.getElementById('auth-form-step2');
          const tabsNav = document.getElementById('auth-tabs-nav');
          if (tabsNav) tabsNav.classList.add('hidden');
          if (step1) step1.classList.add('hidden');
          if (step2) step2.classList.remove('hidden');
        } else {
          // Logged in directly
          this.updateAuthUI();
          this.closeAuthModal();
          this.syncLibraryCloud({ forceFullSync: true }).catch(() => {});
        }
      } catch (err) {
        if (errorMsg) {
          if (err && err.status === 429) {
            const waitSec = err.retryAfter || 60;
            errorMsg.textContent = `Troppe richieste. Riprova tra ${waitSec} secondi.`;
            if (btn) this._runCooldown(btn, waitSec);
            this._showToast(err.message || 'Troppe richieste: attendi prima di riprovare', 'error');
          } else {
            errorMsg.textContent = err.message || 'Errore di accesso';
          }
          errorMsg.classList.remove('hidden');
        }
      } finally {
        if (btn && (!btn.dataset || btn.dataset.inCooldown !== 'true')) {
          btn.disabled = false;
          btn.textContent = (btn.dataset && btn.dataset.cooldownOriginal) || 'Accedi';
        }
      }
    }

    async submit2FA(e) {
      if (e && e.preventDefault) e.preventDefault();
      const otpInput = document.getElementById('login-otp-code');
      const errorMsg = document.getElementById('otp-error-msg');
      const submitBtn = document.getElementById('btn-submit-otp');

      if (!otpInput) return;
      if (errorMsg) errorMsg.classList.add('hidden');

      const cleanCode = (otpInput.value || '').replace(/\D/g, '').trim();
      if (cleanCode.length !== 6) {
        if (errorMsg) {
          errorMsg.textContent = 'Inserisci il codice completo a 6 cifre inviato via email';
          errorMsg.classList.remove('hidden');
        }
        return;
      }

      if (submitBtn) {
        submitBtn.disabled = true;
        submitBtn.textContent = 'Verifica in corso...';
      }

      try {
        await this.api.verifyLogin(null, cleanCode);
        this.updateAuthUI();
        this.closeAuthModal();
        this.syncLibraryCloud({ forceFullSync: true }).catch(() => {});
      } catch (err) {
        if (errorMsg) {
          if (err && err.status === 429) {
            const waitSec = err.retryAfter || 60;
            errorMsg.textContent = `Troppi tentativi. Riprova tra ${waitSec} secondi.`;
            if (submitBtn) this._runCooldown(submitBtn, waitSec);
            this._showToast(err.message || 'Troppi tentativi: attendi prima di riprovare', 'error');
          } else {
            errorMsg.textContent = err.message || 'Codice OTP non valido o scaduto';
          }
          errorMsg.classList.remove('hidden');
        }
      } finally {
        if (submitBtn && (!submitBtn.dataset || submitBtn.dataset.inCooldown !== 'true')) {
          submitBtn.disabled = false;
          submitBtn.textContent = 'Verifica e Accedi';
        }
      }
    }

    async resend2FA() {
      const btn = document.getElementById('btn-resend-otp');
      try {
        await this.api.resendLoginCode();
        this._showToast('Nuovo codice OTP inviato alla tua email', 'success');
      } catch (err) {
        if (err && err.status === 429) {
          this._runCooldown(btn, err.retryAfter || 60);
          this._showToast(err.message, 'error');
          return;
        }
        this._showToast('Errore rinvio codice: ' + err.message, 'error');
      }
    }

    async submitRegister(e) {
      e.preventDefault();
      const uInput = document.getElementById('register-username');
      const eInput = document.getElementById('register-email');
      const pInput = document.getElementById('register-password');
      const errEl = document.getElementById('register-error-msg');
      const btn = document.getElementById('btn-submit-register');

      if (!uInput || !eInput || !pInput) return;
      if (errEl) errEl.classList.add('hidden');

      if (btn) {
        btn.disabled = true;
        btn.textContent = 'Creazione in corso...';
      }

      try {
        const res = await this.api.register(uInput.value.trim(), eInput.value.trim(), pInput.value);
        this._pendingRegisterUsername = uInput.value.trim();
        if (res.requires_verification || res.requires_otp || res.pending_verification) {
          this.switchAuthTab('register-otp');
        } else {
          this.updateAuthUI();
          this.closeAuthModal();
          this.syncLibraryCloud({ forceFullSync: true }).catch(() => {});
        }
      } catch (err) {
        if (errEl) {
          if (err && err.status === 429) {
            const waitSec = err.retryAfter || 60;
            errEl.textContent = `Troppe richieste. Riprova tra ${waitSec} secondi.`;
            if (btn) this._runCooldown(btn, waitSec);
            this._showToast(err.message || 'Troppe richieste: attendi prima di riprovare', 'error');
          } else {
            errEl.textContent = err.message || 'Registrazione fallita';
          }
          errEl.classList.remove('hidden');
        }
      } finally {
        if (btn && (!btn.dataset || btn.dataset.inCooldown !== 'true')) {
          btn.disabled = false;
          btn.textContent = 'Crea Account';
        }
      }
    }

    get pendingRegisterIdentifier() {
      return this._pendingRegisterUsername;
    }

    set pendingRegisterIdentifier(val) {
      this._pendingRegisterUsername = val;
    }

    get pendingResetIdentifier() {
      return this._pendingResetIdentifier;
    }

    set pendingResetIdentifier(val) {
      this._pendingResetIdentifier = val;
    }

    async submitRegisterOtp(e) {
      if (e && e.preventDefault) e.preventDefault();
      const codeInput = document.getElementById('register-otp-code');
      const errEl = document.getElementById('register-otp-error-msg');
      const btn = document.getElementById('btn-submit-register-otp');

      if (!codeInput) return;
      if (errEl) errEl.classList.add('hidden');

      const code = (codeInput.value || '').replace(/\D/g, '').trim();
      if (code.length !== 6) {
        if (errEl) {
          errEl.textContent = 'Inserisci il codice completo a 6 cifre';
          errEl.classList.remove('hidden');
        }
        return;
      }

      if (btn) {
        btn.disabled = true;
        btn.textContent = 'Verifica in corso...';
      }

      try {
        await this.api.verifyRegistration(this._pendingRegisterUsername, code);
        this.updateAuthUI();
        this.closeAuthModal();
        this.syncLibraryCloud({ forceFullSync: true }).catch(() => {});
      } catch (err) {
        if (errEl) {
          if (err && err.status === 429) {
            const waitSec = err.retryAfter || 60;
            errEl.textContent = `Troppi tentativi. Riprova tra ${waitSec} secondi.`;
            if (btn) this._runCooldown(btn, waitSec);
            this._showToast(err.message || 'Troppi tentativi: attendi prima di riprovare', 'error');
          } else {
            errEl.textContent = err.message || 'Codice OTP non valido o scaduto';
          }
          errEl.classList.remove('hidden');
        }
      } finally {
        if (btn && (!btn.dataset || btn.dataset.inCooldown !== 'true')) {
          btn.disabled = false;
          btn.textContent = 'Attiva e Accedi';
        }
      }
    }

    async resendRegisterOtp() {
      const btn = document.getElementById('btn-resend-register-otp');
      try {
        await this.api.resendRegistrationCode(this._pendingRegisterUsername);
        this._showToast('Nuovo codice OTP inviato alla tua email', 'success');
      } catch (err) {
        if (err && err.status === 429) {
          this._runCooldown(btn, err.retryAfter || 60);
          this._showToast(err.message, 'error');
          return;
        }
        this._showToast('Errore rinvio codice: ' + err.message, 'error');
      }
    }

    async submitForgotPassword(e) {
      if (e && e.preventDefault) e.preventDefault();
      const idInput = document.getElementById('forgot-identifier');
      const errEl = document.getElementById('forgot-error-msg');
      const btn = document.getElementById('btn-submit-forgot');

      if (!idInput) return;
      if (errEl) errEl.classList.add('hidden');

      const id = idInput.value.trim();
      if (!id) return;

      if (btn) {
        btn.disabled = true;
        btn.textContent = 'Invio in corso...';
      }

      try {
        await this.api.forgotPassword(id);
        this._pendingResetIdentifier = id;
        this.switchAuthTab('reset');
      } catch (err) {
        if (errEl) {
          if (err && err.status === 429) {
            const waitSec = err.retryAfter || 60;
            errEl.textContent = `Troppe richieste. Riprova tra ${waitSec} secondi.`;
            if (btn) this._runCooldown(btn, waitSec);
            this._showToast(err.message || 'Troppe richieste: attendi prima di riprovare', 'error');
          } else {
            errEl.textContent = err.message || 'Errore richiesta ripristino';
          }
          errEl.classList.remove('hidden');
        }
      } finally {
        if (btn && (!btn.dataset || btn.dataset.inCooldown !== 'true')) {
          btn.disabled = false;
          btn.textContent = 'Invia Codice di Ripristino';
        }
      }
    }

    async submitResetPassword(e) {
      if (e && e.preventDefault) e.preventDefault();
      const codeInput = document.getElementById('reset-otp-code');
      const passInput = document.getElementById('reset-new-password');
      const errEl = document.getElementById('reset-error-msg');
      const btn = document.getElementById('btn-submit-reset');

      if (!codeInput || !passInput) return;
      if (errEl) errEl.classList.add('hidden');

      const code = (codeInput.value || '').replace(/\D/g, '').trim();
      const newPass = passInput.value;
      if (code.length !== 6) {
        if (errEl) {
          errEl.textContent = 'Inserisci il codice a 6 cifre';
          errEl.classList.remove('hidden');
        }
        return;
      }
      if (newPass.length < 8) {
        if (errEl) {
          errEl.textContent = 'La password deve avere almeno 8 caratteri';
          errEl.classList.remove('hidden');
        }
        return;
      }

      if (btn) {
        btn.disabled = true;
        btn.textContent = 'Reimpostazione...';
      }

      try {
        const verifyRes = await this.api.verifyResetCode(this._pendingResetIdentifier, code);
        await this.api.resetPassword(verifyRes.reset_token, newPass);
        this.updateAuthUI();
        this.closeAuthModal();
        this.syncLibraryCloud().catch(() => {});
        alert('Password reimpostata con successo! Benvenuto in Sonora 🎵');
      } catch (err) {
        if (errEl) {
          if (err && err.status === 429) {
            const waitSec = err.retryAfter || 60;
            errEl.textContent = `Troppi tentativi. Riprova tra ${waitSec} secondi.`;
            if (btn) this._runCooldown(btn, waitSec);
            this._showToast(err.message || 'Troppi tentativi: attendi prima di riprovare', 'error');
          } else {
            errEl.textContent = err.message || 'Errore ripristino password';
          }
          errEl.classList.remove('hidden');
        }
      } finally {
        if (btn && (!btn.dataset || btn.dataset.inCooldown !== 'true')) {
          btn.disabled = false;
          btn.textContent = 'Reimposta Password e Accedi';
        }
      }
    }

    async logout(options = {}) {
      if (this._loggingOut) return;
      this._loggingOut = true;

      // 1. Notifica Cross-Tab via BroadcastChannel per allineare le altre schede
      try {
        if (!options.fromBroadcast && this.tabSync && typeof this.tabSync.broadcast === 'function') {
          this.tabSync.broadcast('AUTH_LOGOUT', {});
        }
      } catch (_) {}

      // 2. Disconnessione e stop riproduzione
      try { if (this.party && typeof this.party.leaveRoom === 'function') this.party.leaveRoom(); } catch (_) {}
      try { if (this.audio && typeof this.audio.stop === 'function') this.audio.stop(); } catch (_) {}
      if (this.currentTrack && typeof this._updateHeartButtonUI === 'function') {
        try { this._updateHeartButtonUI(this.currentTrack.id, false); } catch (_) {}
      }

      // 3. Pulizia token e chiusura modali auth
      try { this.api.clearTokens(); } catch (_) {}
      try { this.updateAuthUI(); } catch (_) {}
      try { this.closeAuthModal(); } catch (_) {}

      // 4. Pulizia dati locali: svuota IndexedDB per evitare perdite o contaminazioni tra account
      try {
        if (this.db) {
          if (typeof this.db.clearUserData === 'function') {
            await this.db.clearUserData();
          } else if (typeof this.db.clearAll === 'function') {
            await this.db.clearAll();
          }
        }
      } catch (err) {
        console.warn('[Sonora] Errore clear IndexedDB durante logout:', err);
      }

      // 5. Rimozione chiavi localStorage e sessionStorage (preservando rigorosamente sonora_device_id)
      try {
        const preservedDeviceId = (typeof localStorage !== 'undefined') ? localStorage.getItem('sonora_device_id') : null;
        if (typeof localStorage !== 'undefined') {
          localStorage.removeItem('sonora_queue_v1');
          localStorage.removeItem('sonora_cloud_listening_stats');
          localStorage.removeItem('sonora_tab_sync');
          if (preservedDeviceId && !localStorage.getItem('sonora_device_id')) {
            localStorage.setItem('sonora_device_id', preservedDeviceId);
          }
        }
        if (typeof sessionStorage !== 'undefined') {
          sessionStorage.removeItem('sonora_daily_mixes');
        }
      } catch (_) {}

      // 6. Reset stato in memoria
      this.queue = [];
      this.queueIndex = -1;
      this.activePlaylistId = null;
      this._currentPlaylistData = null;
      this._cachedDailyMixes = null;
      this._dailyMixesMap = {};
      if (this.likedTrackIds && typeof this.likedTrackIds.clear === 'function') {
        this.likedTrackIds.clear();
      }

      // 7. Aggiornamento reattivo UI
      try { this.renderQueueList(); } catch (_) {}
      try { await this.loadPlaylistsSidebar(); } catch (_) {}
      try { await this.updateFavoritesCount(); } catch (_) {}

      const libraryContainer = document.getElementById('library-tracks-container');
      if (libraryContainer) {
        libraryContainer.innerHTML = '<div class="text-center py-12 text-white/40">Accedi per visualizzare la tua libreria.</div>';
      }

      // 8. Reindirizzamento a Discover e banner Daily Mix per ospiti
      try { this.switchView('discover'); } catch (_) {}
      try { this.renderGuestDailyMixesBanner(); } catch (_) {}

      this._loggingOut = false;
    }

    // =========================================================================
    // MODALE SONORA PARTY UI
    // =========================================================================

    openPartyModal() {
      const modal = document.getElementById('party-modal-overlay');
      if (modal) modal.classList.remove('hidden');
      for (let i = 0; i < 6; i++) {
        const box = document.getElementById(`party-pin-${i}`);
        if (box) box.value = '';
      }
      const hidden = document.getElementById('party-room-code-input');
      if (hidden) hidden.value = '';
      const firstBox = document.getElementById('party-pin-0');
      if (firstBox) {
        firstBox.focus();
        if (typeof firstBox.select === 'function') firstBox.select();
      }
    }

    closePartyModal() {
      const modal = document.getElementById('party-modal-overlay');
      if (modal) modal.classList.add('hidden');
    }

    _renderPartyView() {
      const container = document.getElementById('view-party');
      if (!container) return;

      const isConnected = Boolean(this.party && this.party.roomCode);

      if (!isConnected) {
        container.innerHTML = `
          <div class="max-w-md mx-auto py-16 text-center space-y-6">
            <div class="w-16 h-16 rounded-3xl bg-purple-500/20 border border-purple-500/30 mx-auto flex items-center justify-center text-purple-300">
              <i data-lucide="radio" class="w-8 h-8"></i>
            </div>
            <div>
              <h2 class="text-2xl font-extrabold text-white">Sonora Party</h2>
              <p class="text-sm text-white/60 mt-1">Ascolta la musica in sincrono con i tuoi amici ovunque si trovino.</p>
            </div>
            <div class="flex gap-4 justify-center">
              <button onclick="sonoraApp.createPartyRoom()" class="px-6 py-3 rounded-xl bg-purple-500 hover:bg-purple-600 text-white font-bold text-sm transition-all">
                Crea Stanza
              </button>
              <button onclick="sonoraApp.openPartyModal()" class="px-6 py-3 rounded-xl bg-white/10 hover:bg-white/15 text-white font-bold text-sm transition-all border border-white/10">
                Inserisci Codice
              </button>
            </div>
          </div>
        `;
        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
        return;
      }

      // Connected room view
      container.innerHTML = `
        <div class="max-w-2xl mx-auto py-6 space-y-6">
          <div class="glass-card p-6 rounded-3xl space-y-4 border border-purple-500/30">
            <div class="flex items-center justify-between">
              <div>
                <span class="text-xs font-mono text-purple-300 uppercase tracking-widest font-bold">Sonora Party Live</span>
                <h3 class="text-3xl font-black text-white tracking-wider font-mono mt-0.5">${this._escapeHtml(this.party.roomCode)}</h3>
              </div>
              <button onclick="sonoraApp.leaveParty()" class="px-4 py-2 rounded-xl bg-rose-500/20 border border-rose-500/30 text-rose-300 text-xs font-bold hover:bg-rose-500/30 transition-all">
                Esci dalla Stanza
              </button>
            </div>

            <!-- Party Invite & QR Actions (Blocco C5) -->
            <div class="flex flex-wrap items-center gap-2 pt-1">
              <button onclick="sonoraApp.copyPartyInviteLink()" class="px-3.5 py-1.5 rounded-xl bg-purple-500/20 hover:bg-purple-500/30 text-purple-300 border border-purple-500/30 text-xs font-semibold flex items-center gap-1.5 transition-all btn-press">
                <i data-lucide="link" class="w-3.5 h-3.5"></i>
                <span>Copia Link Invito</span>
              </button>
              <button onclick="sonoraApp.togglePartyQrCode()" class="px-3.5 py-1.5 rounded-xl bg-white/10 hover:bg-white/15 text-white/90 border border-white/10 text-xs font-semibold flex items-center gap-1.5 transition-all btn-press">
                <i data-lucide="qr-code" class="w-3.5 h-3.5"></i>
                <span id="party-qr-btn-label">Mostra QR Code</span>
              </button>
            </div>

            <!-- Expandable QR Code Container -->
            <div id="party-qr-card" class="hidden p-4 rounded-2xl bg-black/40 border border-purple-500/20 text-center space-y-3">
              <p class="text-xs text-white/60">Inquadra per unirti subito alla stanza da smartphone o tablet:</p>
              <div id="party-qr-container" class="inline-block p-3 rounded-2xl bg-white shadow-xl shadow-purple-500/10">
                <!-- SVG QR Code rendered here via togglePartyQrCode() -->
              </div>
              <p class="text-[11px] font-mono text-purple-300/70 break-all select-all">${this._escapeHtml(this.getPartyInviteUrl())}</p>
            </div>

            <!-- Settings Toggles -->
            <div class="pt-4 border-t border-white/5 space-y-3">
              <div class="flex items-center justify-between">
                <div>
                  <p class="text-sm font-semibold text-white">Ascolta su questo computer</p>
                  <p class="text-xs text-white/50">Disattiva per usare questo PC solo come telecomando silenzioso</p>
                </div>
                <input type="checkbox" ${this.party.listenAlongEnabled ? 'checked' : ''} onchange="sonoraApp.party.setListenAlong(this.checked)" class="w-5 h-5 accent-purple-500 cursor-pointer">
              </div>

              ${this.party.isHost ? `
                <div class="flex items-center justify-between pt-2 border-t border-white/5">
                  <div>
                    <p class="text-sm font-semibold text-white">Controlli agli invitati</p>
                    <p class="text-xs text-white/50">Permetti a tutti di cambiare brani e riordinare la coda</p>
                  </div>
                  <input type="checkbox" ${this.party.allowGuestControls ? 'checked' : ''} onchange="sonoraApp.party.setGuestControls(this.checked)" class="w-5 h-5 accent-purple-500 cursor-pointer">
                </div>
              ` : ''}
            </div>
          </div>

          <!-- Participants List -->
          <div class="glass-card p-6 rounded-3xl space-y-3">
            <h4 class="text-sm font-bold text-white uppercase tracking-wider">Partecipanti</h4>
            <div id="party-participants-container" class="flex flex-wrap gap-2">
              <!-- Rendered via _renderPartyParticipants -->
            </div>
          </div>

          <!-- Collaborative Shared Queue -->
          <div class="glass-card p-6 rounded-3xl space-y-4 border border-white/5">
            <div class="flex items-center justify-between">
              <div>
                <h4 class="text-sm font-bold text-white uppercase tracking-wider flex items-center gap-2">
                  <span>Coda Condivisa Sonora</span>
                  <span class="badge-pill badge-pro text-[8px]" id="party-queue-count">0 brani</span>
                </h4>
                <p class="text-xs text-white/50">${this.party.allowGuestControls ? 'Tutti i partecipanti possono proporre e riordinare brani' : 'Solo l\'host può modificare la coda'}</p>
              </div>
              <button onclick="sonoraApp.promptAddCurrentTrackToParty()" class="px-3 py-1.5 rounded-xl bg-purple-500/20 hover:bg-purple-500/30 text-purple-300 border border-purple-500/30 text-xs font-bold transition-all flex items-center gap-1.5 btn-press">
                <i data-lucide="plus" class="w-3.5 h-3.5"></i>
                <span>Aggiungi brano in ascolto</span>
              </button>
            </div>
            <div id="party-shared-queue-container" class="space-y-2 max-h-80 overflow-y-auto pr-1">
              <!-- Rendered via _renderPartySharedQueue -->
            </div>
          </div>
        </div>
      `;

      this._renderPartyParticipants(this.party.participants || []);
      this._renderPartySharedQueue(this.party.sharedQueue || []);
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    _renderPartyParticipants(participants = []) {
      const container = document.getElementById('party-participants-container');
      if (!container) return;
      container.innerHTML = '';

      participants.forEach((p) => {
        const pill = document.createElement('div');
        pill.className = 'px-3 py-1.5 rounded-full bg-white/10 border border-white/10 text-xs font-semibold text-white flex items-center gap-2';
        pill.innerHTML = `
          <span>${this._escapeHtml(p.displayName || p.name || 'Ospite')}</span>
          ${p.isHost ? '<span class="text-[10px] text-purple-300 font-bold">HOST</span>' : ''}
        `;
        container.appendChild(pill);
      });
    }

    _renderPartySharedQueue(queue = []) {
      const container = document.getElementById('party-shared-queue-container');
      if (!container) return;
      const countEl = document.getElementById('party-queue-count');
      if (countEl) countEl.textContent = `${queue.length} brani`;

      if (!queue || queue.length === 0) {
        container.innerHTML = `
          <div class="text-center py-8 text-xs text-white/40 space-y-1">
            <p>Nessun brano nella coda condivisa.</p>
            <p class="text-[11px] text-white/30">Clicca su "Aggiungi brano in ascolto" per arricchire il party!</p>
          </div>
        `;
        return;
      }

      const canControl = Boolean(this.party.isHost || this.party.allowGuestControls);

      container.innerHTML = queue.map((item, index) => {
        const track = item.track || item;
        const qId = item.queueItemId || item.id || `q_${index}`;
        const addedByName = item.addedByName || item.addedBy || 'Ospite';
        const durationSec = track.durationSeconds || track.duration || 0;
        const durationStr = durationSec ? `${Math.floor(durationSec / 60)}:${String(durationSec % 60).padStart(2, '0')}` : '--:--';
        const cover = track.coverUrl || track.cover || 'logo.png';

        return `
          <div class="flex items-center justify-between p-2.5 rounded-xl bg-white/5 border border-white/5 hover:border-purple-500/20 transition-all group party-queue-row" data-party-queue-id="${this._escapeHtml(qId)}">
            <div class="flex items-center gap-3 min-w-0">
              <span class="w-5 text-center text-xs font-mono text-white/40 font-bold">${index + 1}</span>
              <div class="w-10 h-10 rounded-lg overflow-hidden flex-shrink-0 bg-white/10 border border-white/10 relative">
                <img src="${this._escapeHtml(cover)}" alt="" class="w-full h-full object-cover">
                ${canControl ? `
                  <button onclick="sonoraApp.playPartyQueueTrack('${this._escapeHtml(qId)}')" class="absolute inset-0 bg-black/50 flex items-center justify-center opacity-0 group-hover:opacity-100 transition-opacity">
                    <i data-lucide="play" class="w-4 h-4 text-white fill-white"></i>
                  </button>
                ` : ''}
              </div>
              <div class="min-w-0">
                <p class="text-xs font-bold text-white truncate">${this._escapeHtml(track.title || 'Brano')}</p>
                <div class="flex items-center gap-2 text-[11px] text-white/50 truncate">
                  <span>${this._escapeHtml(track.artist || 'Artista')}</span>
                  <span>•</span>
                  <span class="text-purple-300/80 font-mono party-added-by">Aggiunto da ${this._escapeHtml(addedByName)}</span>
                </div>
              </div>
            </div>
            <div class="flex items-center gap-2 flex-shrink-0">
              <span class="text-xs font-mono text-white/40 mr-1">${durationStr}</span>
              ${canControl ? `
                <div class="flex items-center gap-1">
                  ${index > 0 ? `
                    <button onclick="sonoraApp.movePartyQueueTrack(${index}, ${index - 1})" title="Sposta su" class="p-1 rounded-lg hover:bg-white/10 text-white/40 hover:text-white transition-colors">
                      <i data-lucide="chevron-up" class="w-3.5 h-3.5"></i>
                    </button>
                  ` : ''}
                  ${index < queue.length - 1 ? `
                    <button onclick="sonoraApp.movePartyQueueTrack(${index}, ${index + 1})" title="Sposta giù" class="p-1 rounded-lg hover:bg-white/10 text-white/40 hover:text-white transition-colors">
                      <i data-lucide="chevron-down" class="w-3.5 h-3.5"></i>
                    </button>
                  ` : ''}
                  <button onclick="sonoraApp.removePartyQueueTrack('${qId}')" title="Rimuovi dalla coda" aria-label="Rimuovi dalla coda" class="min-w-[32px] min-h-[32px] w-8 h-8 flex items-center justify-center rounded-lg hover:bg-rose-500/20 text-white/40 hover:text-rose-400 transition-colors">
                    <i data-lucide="trash-2" class="w-3.5 h-3.5"></i>
                  </button>
                </div>
              ` : ''}
            </div>
          </div>
        `;
      }).join('');

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    // =========================================================================
    // SETTINGS VIEW & DSP EQUALIZER BENTO GRID
    // =========================================================================

    _renderSettingsView() {
      const container = document.getElementById('view-settings');
      if (!container) return;

      container.innerHTML = `
        <div class="max-w-4xl mx-auto py-6 space-y-8">
          <div>
            <span class="badge-pill badge-lossless mb-2">Audiofilo DSP Studio</span>
            <h2 class="text-3xl font-black text-white tracking-tight mt-1">Impostazioni & Sonora Pro</h2>
            <p class="text-xs text-white/50 mt-0.5">Controllo DSP avanzato, hardware equalization e gestione licenze</p>
          </div>

          <div class="bento-container">
            <!-- 1. Hardware 5-Band Equalizer Canvas & Presets (Bento Col 12) -->
            <div class="bento-card bento-col-12 space-y-6">
              <div class="flex items-center justify-between">
                <div>
                  <h3 class="text-lg font-bold text-white flex items-center gap-2">
                    <span>Equalizzatore Hardware a 5 Bande</span>
                    <span class="badge-pill badge-lossless text-[8px]">STUDIO GRADE</span>
                  </h3>
                  <p class="text-xs text-white/50">Curva di risposta spline Bezier in tempo reale (±12 dB)</p>
                </div>
                <!-- Presets Dropdown -->
                <select id="eq-preset-select" onchange="sonoraApp.handlePresetChange(this.value)" class="bg-black/60 border border-white/10 text-white rounded-xl px-3 py-1.5 text-xs font-semibold focus:outline-none focus:border-emerald-400">
                  ${Object.keys(this.audio.PRESETS).map(name => `<option value="${name}" ${this.audio.currentPreset === name ? 'selected' : ''}>${name}</option>`).join('')}
                </select>
              </div>

              <!-- Spline Canvas -->
              <div class="w-full h-44 rounded-2xl bg-black/60 border border-white/10 overflow-hidden relative shadow-inner">
                <canvas id="eq-spline-canvas" width="600" height="176" class="w-full h-full"></canvas>
              </div>

              <!-- 5 Band Sliders -->
              <div class="grid grid-cols-5 gap-2 text-center pt-2">
                ${((this.audio && this.audio.eqFrequencies) || [60, 230, 910, 3600, 14000]).map((freq, idx) => {
                  const label = freq >= 1000 ? `${(freq / 1000) % 1 === 0 ? (freq / 1000) : (freq / 1000).toFixed(1)}kHz` : `${freq}Hz`;
                  const gain = (this.audio && this.audio.eqGains && this.audio.eqGains[idx]) || 0;
                  return `
                    <div class="flex flex-col items-center gap-2">
                      <span class="text-[10px] font-mono text-emerald-400 font-bold" id="eq-gain-label-${idx}">${gain > 0 ? '+' : ''}${gain}dB</span>
                      <input 
                        type="range" 
                        min="-12" 
                        max="12" 
                        step="0.5" 
                        value="${gain}" 
                        oninput="sonoraApp.handleEqBandChange(${idx}, this.value)"
                        class="h-28 -rotate-90 my-6 accent-emerald-400 cursor-pointer"
                      >
                      <span class="text-xs font-mono text-white/40">${label}</span>
                    </div>
                  `;
                }).join('')}
              </div>
            </div>

            <!-- 2. DSP Boost: Bass Boost (Bento Col 6) -->
            <div class="bento-card bento-col-6 space-y-3">
              <div class="flex justify-between items-center">
                <span class="text-xs font-bold text-white flex items-center gap-1.5">
                  <i data-lucide="zap" class="w-3.5 h-3.5 text-emerald-400"></i> Bass Boost (100Hz Lowshelf)
                </span>
                <span id="bass-boost-val" class="text-xs font-mono text-emerald-400 font-bold">${this.audio.bassStrength}%</span>
              </div>
              <input type="range" min="0" max="100" value="${this.audio.bassStrength}" oninput="sonoraApp.handleBassBoostChange(this.value)" class="w-full accent-emerald-400 cursor-pointer">
            </div>

            <!-- 3. DSP Boost: 3D Spatial Virtualizer (Bento Col 6) -->
            <div class="bento-card bento-col-6 space-y-3">
              <div class="flex justify-between items-center">
                <span class="text-xs font-bold text-white flex items-center gap-1.5">
                  <i data-lucide="compass" class="w-3.5 h-3.5 text-purple-400"></i> 3D Spatial Virtualizer (Mid/Side)
                </span>
                <span id="virt-val" class="text-xs font-mono text-purple-400 font-bold">${this.audio.virtualizerStrength}%</span>
              </div>
              <input type="range" min="0" max="100" value="${this.audio.virtualizerStrength}" oninput="sonoraApp.handleVirtualizerChange(this.value)" class="w-full accent-purple-400 cursor-pointer">
            </div>

            <!-- 3b. Audio Modifier Presets: Originale / Sped Up / Slowed + Reverb (Bento Col 12) -->
            <div class="bento-card bento-col-12 space-y-3">
              <div class="flex items-center justify-between">
                <div>
                  <h3 class="text-sm font-bold text-white flex items-center gap-2">
                    <i data-lucide="wand-2" class="w-4 h-4 text-cyan-400"></i>
                    <span>Modificatore Audio Real-Time (Pitch & Speed + Riverbero)</span>
                  </h3>
                  <p class="text-xs text-white/50">Trasforma qualsiasi brano in tempo reale in stile Nightcore / Sped Up o Slowed + Reverb</p>
                </div>
                <span id="settings-modifier-label" class="text-[11px] font-mono text-cyan-400 font-bold">${(this.audio && this.audio.MODIFIER_PRESETS && this.audio.MODIFIER_PRESETS[this.audio.modifierPreset || 'original']?.label) || 'Originale (1.0x)'}</span>
              </div>
              <div class="grid grid-cols-3 gap-3">
                <button id="settings-btn-mod-original" type="button" onclick="sonoraApp.setAudioModifierPreset('original')" class="px-4 py-2.5 rounded-xl text-xs font-bold border transition-all flex items-center justify-center gap-2 ${(this.audio?.modifierPreset || 'original') === 'original' ? 'bg-emerald-500/20 border-emerald-500/40 text-emerald-300' : 'bg-white/[0.04] border-white/[0.08] text-white/60 hover:text-white'}">
                  <span>🎵 Originale (1.0x)</span>
                </button>
                <button id="settings-btn-mod-sped_up" type="button" onclick="sonoraApp.setAudioModifierPreset('sped_up')" class="px-4 py-2.5 rounded-xl text-xs font-bold border transition-all flex items-center justify-center gap-2 ${this.audio?.modifierPreset === 'sped_up' ? 'bg-emerald-500/20 border-emerald-500/40 text-emerald-300' : 'bg-white/[0.04] border-white/[0.08] text-white/60 hover:text-white'}">
                  <span>⚡ Sped Up (1.25x)</span>
                </button>
                <button id="settings-btn-mod-slowed_reverb" type="button" onclick="sonoraApp.setAudioModifierPreset('slowed_reverb')" class="px-4 py-2.5 rounded-xl text-xs font-bold border transition-all flex items-center justify-center gap-2 ${this.audio?.modifierPreset === 'slowed_reverb' ? 'bg-emerald-500/20 border-emerald-500/40 text-emerald-300' : 'bg-white/[0.04] border-white/[0.08] text-white/60 hover:text-white'}">
                  <span>🌙 Slowed + Reverb (0.85x)</span>
                </button>
              </div>
            </div>

            <!-- 4. Sonora Pro Redeem Card (Bento Col 6) -->
            <div class="bento-card bento-col-6 space-y-4">
              <h3 class="text-sm font-bold text-white flex items-center gap-2">
                <span>Riscatta Codice Sonora Pro</span> 👑
              </h3>
              <p class="text-xs text-white/50">Inserisci il codice licenza a vita (es. SONORA-PRO-DEV).</p>
              <div class="flex gap-2.5">
                <input id="pro-code-input" type="text" placeholder="SONORA-XXXX" class="flex-1 h-10 px-3.5 rounded-xl bg-black/50 border border-white/10 text-xs text-white focus:outline-none focus:border-emerald-400 uppercase font-mono">
                <button onclick="sonoraApp.redeemProCode()" class="px-5 py-2 rounded-xl bg-white text-black font-bold text-xs uppercase hover:bg-slate-100 transition-all btn-press">
                  Riscatta
                </button>
              </div>
            </div>

            <!-- 5. Universal Playlist Importer (URL + File .CSV/.TXT/.M3U) (Bento Col 6) -->
            <div class="bento-card bento-col-6 space-y-3">
              <h3 class="text-sm font-bold text-white flex items-center gap-2">
                <span>Importatore Universale</span> 🌐
              </h3>
              <p class="text-xs text-white/50">Incolla link Spotify, Deezer, Apple Music, YouTube o carica un file locale.</p>
              <div class="flex gap-2.5">
                <input id="import-url-input" type="text" placeholder="https://open.spotify.com/playlist/..." class="flex-1 h-10 px-3.5 rounded-xl bg-black/50 border border-white/10 text-xs text-white focus:outline-none focus:border-emerald-400">
                <button onclick="sonoraApp.importExternalUrl()" class="px-5 py-2 rounded-xl bg-emerald-500 hover:bg-emerald-600 text-black font-extrabold text-xs uppercase transition-all btn-press">
                  Importa
                </button>
              </div>
              <div class="pt-1 flex items-center justify-between gap-2">
                <input id="import-playlist-file-input" type="file" accept=".csv,.txt,.m3u,.m3u8" class="hidden" onchange="sonoraApp.handlePlaylistFileImport(event)">
                <button type="button" onclick="document.getElementById('import-playlist-file-input')?.click()" class="w-full py-2 px-3 rounded-xl bg-white/[0.05] hover:bg-white/[0.1] border border-white/10 text-xs font-semibold text-white/80 hover:text-white transition-all flex items-center justify-center gap-2">
                  <i data-lucide="file-up" class="w-3.5 h-3.5 text-emerald-400"></i>
                  <span>Importa da File (.CSV, .M3U, .TXT)</span>
                </button>
              </div>
            </div>

            <!-- 6. Profilo Utente & Avatar (Bento Col 6) -->
            <div class="bento-card bento-col-6 space-y-4">
              <div class="flex items-center justify-between">
                <h3 class="text-sm font-bold text-white flex items-center gap-2">
                  <span>Profilo Utente</span> 👤
                </h3>
                <button onclick="sonoraApp.openEditProfileModal()" class="px-3.5 py-1.5 rounded-xl bg-white/[0.06] hover:bg-white/[0.12] text-xs font-semibold text-white/90 hover:text-white transition-all flex items-center gap-1.5 btn-press">
                  <i data-lucide="edit-3" class="w-3.5 h-3.5 text-sky-400"></i>
                  <span>Modifica Profilo</span>
                </button>
              </div>
              <div class="flex items-center gap-3.5 p-3 rounded-2xl bg-white/[0.02] border border-white/[0.06]">
                <div class="w-12 h-12 rounded-full overflow-hidden border border-white/10 bg-black/40 flex-shrink-0">
                  <img id="settings-avatar-img" src="${(this.api.user && this.api.user.avatar_url) ? (this.api.user.avatar_url.startsWith('http') ? this.api.user.avatar_url : (this.api.baseUrl + (this.api.user.avatar_url.startsWith('/') ? '' : '/') + this.api.user.avatar_url)) : 'logo.png'}" alt="Avatar" class="w-full h-full object-cover">
                </div>
                <div class="overflow-hidden flex-1 min-w-0">
                  <p class="text-sm font-bold text-white truncate">${(this.api.user && (this.api.user.display_name || this.api.user.displayName || this.api.user.username)) || 'Accedi per gestire il profilo'}</p>
                  <p class="text-xs text-white/50 truncate">${(this.api.user && this.api.user.email) || 'Nessun account attivo'}</p>
                </div>
              </div>
            </div>

            <!-- 6b. Smart Cache Offline & Storage Manager (Bento Col 6) -->
            <div class="bento-card bento-col-6 space-y-4">
              <div class="flex items-center justify-between">
                <div>
                  <h3 class="text-sm font-bold text-white flex items-center gap-2">
                    <span>Smart Cache Offline</span> 💾
                  </h3>
                  <p class="text-xs text-white/50">Spazio occupato dai brani scaricati nel browser</p>
                </div>
                <span id="settings-cache-size-label" class="text-xs font-mono font-bold text-emerald-400">0.0 MB</span>
              </div>
              <div class="flex items-center gap-2.5 pt-1">
                <button type="button" onclick="sonoraApp.setLibraryTab('offline'); sonoraApp.openFavoritesView();" class="flex-1 py-2.5 px-3 rounded-xl bg-white/[0.05] hover:bg-white/[0.1] border border-white/10 text-xs font-semibold text-white/80 hover:text-white transition-all flex items-center justify-center gap-1.5">
                  <i data-lucide="folder-heart" class="w-3.5 h-3.5 text-emerald-400"></i>
                  <span>Brani Scaricati</span>
                </button>
                <button type="button" onclick="sonoraApp.clearOfflineAudioCache()" class="py-2.5 px-4 rounded-xl bg-rose-500/15 hover:bg-rose-500/25 border border-rose-500/30 text-xs font-bold text-rose-300 transition-all flex items-center justify-center gap-1.5">
                  <i data-lucide="trash-2" class="w-3.5 h-3.5"></i>
                  <span>Svuota Cache</span>
                </button>
              </div>
            </div>

            <!-- 7. Dispositivi Connessi & Revoca Sessioni (Bento Col 12) -->
            <div class="bento-card bento-col-12 space-y-4">
              <div class="flex items-center justify-between">
                <div>
                  <h3 class="text-sm font-bold text-white flex items-center gap-2">
                    <span>Dispositivi Connessi</span> 💻
                  </h3>
                  <p class="text-xs text-white/50">Sessioni attive registrate sul server Sonora Cloud</p>
                </div>
                <button onclick="sonoraApp.loadDevicesSettings()" class="p-2 text-white/40 hover:text-white rounded-xl bg-white/[0.04] hover:bg-white/[0.08] transition-all btn-press" data-tooltip="Aggiorna lista dispositivi">
                  <i data-lucide="refresh-cw" class="w-3.5 h-3.5"></i>
                </button>
              </div>
              <div id="settings-devices-list" class="space-y-2.5">
                <!-- Popolato dinamicamente da loadDevicesSettings() -->
              </div>
            </div>

          </div>
        </div>
      `;

      // Draw initial spline curve
      const canvas = document.getElementById('eq-spline-canvas');
      if (canvas) this.audio.renderSplineCanvas(canvas);

      // Carica i dispositivi connessi e la dimensione della cache
      this.loadDevicesSettings();
      this._refreshSettingsCacheSize();
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    async _refreshSettingsCacheSize() {
      const label = document.getElementById('settings-cache-size-label');
      if (!label || !this.db || typeof this.db.getAudioCacheSizeBytes !== 'function') return;
      try {
        const bytes = await this.db.getAudioCacheSizeBytes();
        const mb = (Number(bytes || 0) / (1024 * 1024)).toFixed(1);
        label.textContent = `${mb} MB`;
      } catch (_) {}
    }

    async clearOfflineAudioCache() {
      if (!this.db) return;
      try {
        if (this.db.audioCache && typeof this.db.audioCache.clearAll === 'function') {
          await this.db.audioCache.clearAll();
        }
        await this._refreshSettingsCacheSize();
        this._showToast('Smart Cache Offline svuotata con successo! 🧹', 'success');
      } catch (err) {
        this._showToast(err.message || 'Errore pulizia cache', 'error');
      }
    }

    async handlePlaylistFileImport(event) {
      const file = event && event.target && event.target.files && event.target.files[0];
      if (!file) return;
      try {
        const text = await file.text();
        const ext = (file.name.split('.').pop() || '').toLowerCase();
        const importer = global.UniversalImporter || (typeof window !== 'undefined' && window.UniversalImporter);
        if (!importer) throw new Error('Modulo UniversalImporter non disponibile');

        let parsedTracks = [];
        if (ext === 'csv') {
          parsedTracks = importer.parseCSV(text);
        } else if (ext === 'm3u' || ext === 'm3u8') {
          parsedTracks = importer.parseM3U(text);
        } else {
          parsedTracks = importer.parseTXT(text);
        }

        if (!parsedTracks || parsedTracks.length === 0) {
          this._showToast('Nessun brano valido trovato nel file selezionato', 'error');
          return;
        }

        const baseName = file.name.replace(/\.[^.]+$/, '') || 'Playlist Importata';
        const newPl = {
          id: `pl_file_${Date.now()}`,
          title: baseName,
          tracks: parsedTracks.map((t, idx) => ({
            id: t.id || `imp_${Date.now()}_${idx}`,
            title: t.title || 'Senza titolo',
            artist: t.artist || 'Artista',
            album: t.album || '',
            durationSeconds: t.durationSeconds || t.duration || 180,
            coverUrl: t.coverUrl || 'logo.png'
          })),
          createdAt: Date.now()
        };

        await this.db.savePlaylist(newPl);
        await this.loadPlaylistsSidebar();
        this.closeImportPlaylistModal();
        await this.openPlaylistView(newPl.id);
        this._showToast(`Importati ${newPl.tracks.length} brani da "${file.name}"! 📂`, 'success');
        this.syncLibraryCloud().catch(() => {});
      } catch (err) {
        this._showToast(err.message || 'Errore importazione file playlist', 'error');
      } finally {
        if (event && event.target) event.target.value = '';
      }
    }

    setAudioModifierPreset(presetId) {
      if (!this.audio || typeof this.audio.setModifierPreset !== 'function') return;
      const preset = this.audio.setModifierPreset(presetId);
      this._syncEqualizerUI();
      if (preset && preset.label) {
        this._showToast(`Modificatore Audio: ${preset.label}`, 'info');
      }
    }

    toggleEqualizerModal(forceOpen) {
      const modal = document.getElementById('equalizer-modal-overlay');
      if (!modal) return;

      const shouldOpen = (forceOpen !== undefined) ? Boolean(forceOpen) : modal.classList.contains('hidden');
      if (!shouldOpen) {
        this.closeEqualizerModal();
        return;
      }

      modal.classList.remove('hidden');

      // Populate presets dropdown
      const presetSelect = document.getElementById('eq-modal-preset-select');
      if (presetSelect && this.audio && this.audio.PRESETS) {
        presetSelect.innerHTML = Object.keys(this.audio.PRESETS)
          .map((name) => `<option value="${name}" ${this.audio.currentPreset === name ? 'selected' : ''}>${name}</option>`)
          .join('');
      }

      // Populate 5 band sliders container
      const bandsContainer = document.getElementById('eq-modal-bands-container');
      if (bandsContainer && this.audio) {
        const freqs = (this.audio && this.audio.eqFrequencies) || [60, 230, 910, 3600, 14000];
        bandsContainer.innerHTML = freqs.map((freq, idx) => {
          const label = freq >= 1000 ? `${(freq / 1000) % 1 === 0 ? (freq / 1000) : (freq / 1000).toFixed(1)}kHz` : `${freq}Hz`;
          const gain = (this.audio.eqGains && this.audio.eqGains[idx]) || 0;
          return `
            <div class="flex flex-col items-center gap-1.5">
              <span class="text-[10px] font-mono text-emerald-400 font-bold" id="eq-modal-gain-label-${idx}">${gain > 0 ? '+' : ''}${gain}dB</span>
              <input 
                id="eq-modal-slider-${idx}"
                type="range" 
                min="-12" 
                max="12" 
                step="0.5" 
                value="${gain}" 
                oninput="sonoraApp.handleEqBandChange(${idx}, this.value)"
                class="h-24 -rotate-90 my-5 accent-emerald-400 cursor-pointer"
              >
              <span class="text-[10px] font-mono text-white/40">${label}</span>
            </div>
          `;
        }).join('');
      }

      // Populate Bass Boost & Virtualizer
      const bassSlider = document.getElementById('eq-modal-bass-slider');
      const bassVal = document.getElementById('eq-modal-bass-val');
      if (bassSlider) bassSlider.value = this.audio.bassStrength || 0;
      if (bassVal) bassVal.textContent = `${this.audio.bassStrength || 0}%`;

      const virtSlider = document.getElementById('eq-modal-virt-slider');
      const virtVal = document.getElementById('eq-modal-virt-val');
      if (virtSlider) virtSlider.value = this.audio.virtualizerStrength || 0;
      if (virtVal) virtVal.textContent = `${this.audio.virtualizerStrength || 0}%`;

      this._syncEqualizerUI();

      // Render spline canvas
      const canvas = document.getElementById('eq-modal-spline-canvas');
      if (canvas && this.audio) {
        this.audio.renderSplineCanvas(canvas);
      }

      if (typeof lucide !== 'undefined' && lucide.createIcons) {
        lucide.createIcons();
      }
    }

    closeEqualizerModal() {
      const modal = document.getElementById('equalizer-modal-overlay');
      if (modal) modal.classList.add('hidden');
    }

    resetEqualizerToFlat() {
      if (!this.audio) return;
      this.audio.resetToFlat();
      if (typeof this.audio.setModifierPreset === 'function') {
        this.audio.setModifierPreset('original');
      }
      this._syncEqualizerUI();
    }

    _syncEqualizerUI() {
      if (!this.audio) return;

      // 1. Presets dropdowns
      const modalPreset = document.getElementById('eq-modal-preset-select');
      if (modalPreset) modalPreset.value = this.audio.currentPreset || 'Flat';
      const settingsPreset = document.getElementById('eq-preset-select');
      if (settingsPreset) settingsPreset.value = this.audio.currentPreset || 'Flat';

      // 2. 5 band sliders & labels
      for (let idx = 0; idx < 5; idx++) {
        const gain = (this.audio.eqGains && this.audio.eqGains[idx]) || 0;
        const gainText = `${gain > 0 ? '+' : ''}${gain}dB`;

        const modalLabel = document.getElementById(`eq-modal-gain-label-${idx}`);
        if (modalLabel) modalLabel.textContent = gainText;
        const modalSlider = document.getElementById(`eq-modal-slider-${idx}`);
        if (modalSlider) modalSlider.value = gain;

        const settingsLabel = document.getElementById(`eq-gain-label-${idx}`);
        if (settingsLabel) settingsLabel.textContent = gainText;
        const settingsGrid = (typeof document !== 'undefined' && typeof document.querySelector === 'function')
          ? document.querySelector('#view-settings .grid-cols-5')
          : null;
        if (settingsGrid && typeof settingsGrid.querySelectorAll === 'function') {
          const sliders = settingsGrid.querySelectorAll('input[type="range"]');
          if (sliders && sliders[idx]) sliders[idx].value = gain;
        }
      }

      // 3. Bass Boost & Virtualizer
      const bassValText = `${this.audio.bassStrength || 0}%`;
      const virtValText = `${this.audio.virtualizerStrength || 0}%`;

      const modalBassVal = document.getElementById('eq-modal-bass-val');
      if (modalBassVal) modalBassVal.textContent = bassValText;
      const modalBassSlider = document.getElementById('eq-modal-bass-slider');
      if (modalBassSlider) modalBassSlider.value = this.audio.bassStrength || 0;

      const modalVirtVal = document.getElementById('eq-modal-virt-val');
      if (modalVirtVal) modalVirtVal.textContent = virtValText;
      const modalVirtSlider = document.getElementById('eq-modal-virt-slider');
      if (modalVirtSlider) modalVirtSlider.value = this.audio.virtualizerStrength || 0;

      const settingsBassVal = document.getElementById('bass-boost-val');
      if (settingsBassVal) settingsBassVal.textContent = bassValText;
      const settingsVirtVal = document.getElementById('virt-val');
      if (settingsVirtVal) settingsVirtVal.textContent = virtValText;

      // 3b. Audio Modifier Preset buttons & labels
      const activeMod = this.audio.modifierPreset || 'original';
      const modPresets = (this.audio && this.audio.MODIFIER_PRESETS) || {};
      const modLabelText = (modPresets[activeMod] && modPresets[activeMod].label) || 'Originale (1.0x)';
      const modalModLabel = document.getElementById('eq-modal-modifier-label');
      if (modalModLabel) modalModLabel.textContent = modLabelText;
      const settingsModLabel = document.getElementById('settings-modifier-label');
      if (settingsModLabel) settingsModLabel.textContent = modLabelText;

      ['original', 'sped_up', 'slowed_reverb'].forEach(modKey => {
        const isActive = modKey === activeMod;
        const mBtn = document.getElementById(`btn-mod-${modKey}`);
        if (mBtn && mBtn.classList) {
          mBtn.className = `px-2.5 py-2 rounded-xl text-[11px] font-bold border transition-all ${isActive ? 'bg-emerald-500/20 border-emerald-500/40 text-emerald-300' : 'bg-white/[0.04] border-white/[0.08] text-white/60 hover:text-white'}`;
        }
        const sBtn = document.getElementById(`settings-btn-mod-${modKey}`);
        if (sBtn && sBtn.classList) {
          sBtn.className = `px-4 py-2.5 rounded-xl text-xs font-bold border transition-all flex items-center justify-center gap-2 ${isActive ? 'bg-emerald-500/20 border-emerald-500/40 text-emerald-300' : 'bg-white/[0.04] border-white/[0.08] text-white/60 hover:text-white'}`;
        }
      });

      // 4. Canvases
      const modalCanvas = document.getElementById('eq-modal-spline-canvas');
      if (modalCanvas) this.audio.renderSplineCanvas(modalCanvas);

      const settingsCanvas = document.getElementById('eq-spline-canvas');
      if (settingsCanvas) this.audio.renderSplineCanvas(settingsCanvas);
    }

    handleEqBandChange(bandIdx, val) {
      const numVal = parseFloat(val);
      this.audio.setEqGain(bandIdx, numVal);

      // Aggiorna label e slider modale
      const modalLabel = document.getElementById(`eq-modal-gain-label-${bandIdx}`);
      if (modalLabel) modalLabel.textContent = `${numVal > 0 ? '+' : ''}${numVal}dB`;
      const modalSlider = document.getElementById(`eq-modal-slider-${bandIdx}`);
      if (modalSlider && modalSlider.value != numVal) modalSlider.value = numVal;

      const modalSelect = document.getElementById('eq-modal-preset-select');
      if (modalSelect) modalSelect.value = 'Custom';

      // Aggiorna label e slider settings view (se presente)
      const settingsLabel = document.getElementById(`eq-gain-label-${bandIdx}`);
      if (settingsLabel) settingsLabel.textContent = `${numVal > 0 ? '+' : ''}${numVal}dB`;
      const settingsSelect = document.getElementById('eq-preset-select');
      if (settingsSelect) settingsSelect.value = 'Custom';

      const modalCanvas = document.getElementById('eq-modal-spline-canvas');
      if (modalCanvas) this.audio.renderSplineCanvas(modalCanvas);

      const settingsCanvas = document.getElementById('eq-spline-canvas');
      if (settingsCanvas) this.audio.renderSplineCanvas(settingsCanvas);
    }

    handlePresetChange(presetName) {
      this.audio.setEqPreset(presetName);
      this._syncEqualizerUI();
    }

    handleBassBoostChange(val) {
      const num = parseInt(val, 10);
      this.audio.setBassBoost(num);
      const text = `${num}%`;

      const modalVal = document.getElementById('eq-modal-bass-val');
      if (modalVal) modalVal.textContent = text;
      const modalSlider = document.getElementById('eq-modal-bass-slider');
      if (modalSlider && modalSlider.value != num) modalSlider.value = num;

      const settingsVal = document.getElementById('bass-boost-val');
      if (settingsVal) settingsVal.textContent = text;

      const modalCanvas = document.getElementById('eq-modal-spline-canvas');
      if (modalCanvas) this.audio.renderSplineCanvas(modalCanvas);
      const settingsCanvas = document.getElementById('eq-spline-canvas');
      if (settingsCanvas) this.audio.renderSplineCanvas(settingsCanvas);
    }

    handleVirtualizerChange(val) {
      const num = parseInt(val, 10);
      this.audio.setSpatialVirtualizer(num);
      const text = `${num}%`;

      const modalVal = document.getElementById('eq-modal-virt-val');
      if (modalVal) modalVal.textContent = text;
      const modalSlider = document.getElementById('eq-modal-virt-slider');
      if (modalSlider && modalSlider.value != num) modalSlider.value = num;

      const settingsVal = document.getElementById('virt-val');
      if (settingsVal) settingsVal.textContent = text;

      const modalCanvas = document.getElementById('eq-modal-spline-canvas');
      if (modalCanvas) this.audio.renderSplineCanvas(modalCanvas);
      const settingsCanvas = document.getElementById('eq-spline-canvas');
      if (settingsCanvas) this.audio.renderSplineCanvas(settingsCanvas);
    }

    showConnectivityToast(isOnline) {
      const toast = document.getElementById('offline-toast-notification');
      const text = document.getElementById('offline-toast-text');
      if (!toast) return;

      if (isOnline) {
        toast.className = 'fixed bottom-24 left-1/2 -translate-x-1/2 z-50 flex items-center gap-2.5 px-4 py-2.5 rounded-2xl border border-emerald-500/30 bg-[#121414]/95 shadow-xl text-xs text-emerald-300 backdrop-blur-md transition-all';
        if (text) text.textContent = 'Online: connessione e sincronizzazione ripristinata';
        // Auto background sync when returning online
        if (this.db && typeof this.db.syncWithCloud === 'function') {
          this.db.syncWithCloud().catch(() => {});
        }
      } else {
        toast.className = 'fixed bottom-24 left-1/2 -translate-x-1/2 z-50 flex items-center gap-2.5 px-4 py-2.5 rounded-2xl border border-amber-500/30 bg-[#121414]/95 shadow-xl text-xs text-amber-300 backdrop-blur-md transition-all';
        if (text) text.textContent = 'Modalità Offline: riproduzione dalla cache locale';
      }

      toast.classList.remove('hidden');
      if (this._connectivityTimer) clearTimeout(this._connectivityTimer);
      this._connectivityTimer = setTimeout(() => {
        toast.classList.add('hidden');
        this._connectivityTimer = null;
      }, 4000);
    }

    openRedeemProModal() {
      const modal = document.getElementById('pro-redeem-modal-overlay');
      if (modal) {
        modal.classList.remove('hidden');
        const input = document.getElementById('modal-pro-code-input');
        if (input) {
          input.value = '';
          setTimeout(() => input.focus(), 50);
        }
      }
    }

    closeRedeemProModal() {
      const modal = document.getElementById('pro-redeem-modal-overlay');
      if (modal) modal.classList.add('hidden');
    }

    async redeemProCode(codeArg) {
      let code = (typeof codeArg === 'string') ? codeArg.trim() : null;
      if (code === null) {
        const candidates = [
          document.getElementById('modal-pro-code-input'),
          document.getElementById('settings-pro-code-input'),
          document.getElementById('pro-code-input'),
          document.getElementById('redeem-pro-code-input')
        ];
        for (const el of candidates) {
          if (el && el.value && el.value.trim()) {
            code = el.value.trim();
            break;
          }
        }
      }

      if (!code) {
        this._showToast('Inserisci un codice licenza Sonora Pro valido (es. SONORA-VIP-2026)', 'error');
        return;
      }

      if (!this.api || !this.api.isAuthenticated()) {
        this._showToast('Accedi al tuo account Sonora per riscattare la licenza Pro a vita', 'info');
        if (typeof this.openAuthModal === 'function') {
          this.openAuthModal();
        }
        return;
      }

      const btn = document.getElementById('btn-modal-redeem-pro');
      const origBtnText = btn ? btn.innerHTML : null;
      if (btn) {
        btn.disabled = true;
        btn.innerHTML = `<i data-lucide="loader" class="w-4 h-4 animate-spin"></i><span>Attivazione in corso...</span>`;
        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      }

      try {
        const res = await this.api.redeemPro(code);
        this.closeRedeemProModal();
        this.updateAuthUI();
        const msg = (res && res.message) || 'Licenza Sonora Pro a vita attivata con successo! 👑';
        this._showToast(msg, 'success');
        if (typeof confetti === 'function') {
          try { confetti({ particleCount: 100, spread: 70, origin: { y: 0.6 } }); } catch (_) {}
        }
      } catch (e) {
        const errMsg = e.message || 'Errore durante il riscatto del codice Pro';
        this._showToast(errMsg, 'error');
      } finally {
        if (btn && origBtnText) {
          btn.disabled = false;
          btn.innerHTML = origBtnText;
          if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
        }
      }
    }

    openImportPlaylistModal() {
      const modal = document.getElementById('import-playlist-modal-overlay');
      if (modal) {
        modal.classList.remove('hidden');
        this.switchImportTab('url');
        const input = document.getElementById('modal-import-url-input');
        if (input) {
          input.value = '';
          setTimeout(() => input.focus(), 50);
        }
      }
    }

    closeImportPlaylistModal() {
      const modal = document.getElementById('import-playlist-modal-overlay');
      if (modal) modal.classList.add('hidden');
    }

    switchImportTab(tab) {
      const isUrl = tab === 'url';
      const urlBtn = document.getElementById('import-tab-url-btn');
      const fileBtn = document.getElementById('import-tab-file-btn');
      const urlPanel = document.getElementById('import-panel-url');
      const filePanel = document.getElementById('import-panel-file');

      if (urlBtn) {
        urlBtn.className = isUrl
          ? 'flex-1 py-1.5 rounded-lg bg-emerald-500 text-black font-bold transition-all flex items-center justify-center gap-1.5'
          : 'flex-1 py-1.5 rounded-lg text-white/60 hover:text-white transition-all flex items-center justify-center gap-1.5';
      }
      if (fileBtn) {
        fileBtn.className = !isUrl
          ? 'flex-1 py-1.5 rounded-lg bg-emerald-500 text-black font-bold transition-all flex items-center justify-center gap-1.5'
          : 'flex-1 py-1.5 rounded-lg text-white/60 hover:text-white transition-all flex items-center justify-center gap-1.5';
      }
      if (urlPanel) urlPanel.classList.toggle('hidden', !isUrl);
      if (filePanel) filePanel.classList.toggle('hidden', isUrl);
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    async importExternalUrl(urlArg) {
      let url = (typeof urlArg === 'string') ? urlArg.trim() : null;
      if (url === null) {
        const inputModal = document.getElementById('modal-import-url-input');
        const inputSettings = document.getElementById('import-url-input');
        url = (inputModal && inputModal.value ? inputModal.value : (inputSettings && inputSettings.value ? inputSettings.value : '')).trim();
      }

      if (!url) {
        this._showToast('Inserisci un link playlist valido (Spotify, Deezer, Apple Music, YouTube)', 'error');
        return;
      }

      const btn = document.getElementById('btn-modal-import-url');
      const origBtnText = btn ? btn.innerHTML : null;
      if (btn) {
        btn.disabled = true;
        btn.innerHTML = `<i data-lucide="loader" class="w-4 h-4 animate-spin"></i><span>Importazione in corso...</span>`;
        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      }

      this._showToast('Risoluzione e importazione playlist in corso... ⏳', 'info');

      try {
        const res = await this.api.importExternalUrl(url);
        if (res && res.tracks && res.tracks.length > 0) {
          const newPl = {
            id: `pl_imported_${Date.now()}`,
            title: res.title || 'Playlist Importata',
            tracks: res.tracks.map((t, idx) => ({
              id: t.id || `imp_${Date.now()}_${idx}`,
              title: t.title || 'Senza titolo',
              artist: t.artist || 'Artista sconosciuto',
              album: t.album || res.title || '',
              durationSeconds: t.durationSeconds || t.duration || 180,
              duration: t.duration || t.durationSeconds || 180,
              coverUrl: t.coverUrl || t.albumCover || 'logo.png'
            })),
            createdAt: Date.now(),
            isExternal: true
          };

          await this.db.savePlaylist(newPl);
          await this.loadPlaylistsSidebar();
          this.closeImportPlaylistModal();
          await this.openPlaylistView(newPl.id);
          this._showToast(`Importati con successo ${newPl.tracks.length} brani da "${newPl.title}"! 🎵`, 'success');
          this.syncLibraryCloud().catch(() => {});
        } else {
          throw new Error((res && res.error) || 'Nessun brano trovato nella playlist indicata');
        }
      } catch (e) {
        this._showToast('Errore importazione playlist: ' + (e.message || 'Verifica il link e riprova'), 'error');
      } finally {
        if (btn && origBtnText) {
          btn.disabled = false;
          btn.innerHTML = origBtnText;
          if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
        }
      }
    }

    // =========================================================================
    // CONNECTED DEVICES MANAGEMENT (W11 UI / B3)
    // =========================================================================

    async loadDevicesSettings() {
      const container = document.getElementById('settings-devices-list');
      if (!container) return;

      if (!this.api || !this.api.token) {
        container.innerHTML = `
          <div class="p-4 rounded-xl bg-white/[0.02] border border-white/[0.06] text-center text-xs text-white/40">
            Accedi con il tuo account Sonora per visualizzare e gestire i dispositivi connessi.
          </div>
        `;
        return;
      }

      container.innerHTML = `
        <div class="flex items-center justify-center p-6 text-xs text-white/40 gap-2">
          <i data-lucide="loader-2" class="w-4 h-4 animate-spin text-emerald-400"></i>
          <span>Caricamento dispositivi...</span>
        </div>
      `;
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();

      try {
        const res = await this.api.getDevices();
        const devices = (res && Array.isArray(res.devices)) ? res.devices : [];
        if (devices.length === 0) {
          container.innerHTML = `
            <div class="p-4 rounded-xl bg-white/[0.02] border border-white/[0.06] text-center text-xs text-white/40">
              Nessun altro dispositivo registrato.
            </div>
          `;
          return;
        }

        const currentDeviceId = this.api.deviceId;
        container.innerHTML = devices.map(dev => {
          const isCurrent = dev.device_id === currentDeviceId;
          const isWeb = dev.device_type === 'web' || (dev.device_id && dev.device_id.startsWith('web_'));
          const devIcon = isWeb ? 'monitor' : 'smartphone';
          const devName = dev.device_name || (isWeb ? 'Browser Web' : 'Dispositivo Mobile');
          const lastActiveStr = dev.last_active ? (typeof formatLocalDate === 'function' ? formatLocalDate(dev.last_active) : new Date(dev.last_active).toLocaleString()) : 'Di recente';

          return `
            <div class="flex items-center justify-between p-3.5 rounded-2xl bg-white/[0.03] border border-white/[0.06] hover:bg-white/[0.05] transition-all">
              <div class="flex items-center gap-3">
                <div class="w-9 h-9 rounded-xl flex items-center justify-center ${isCurrent ? 'bg-emerald-500/20 text-emerald-400' : 'bg-white/[0.06] text-white/60'}">
                  <i data-lucide="${devIcon}" class="w-4 h-4"></i>
                </div>
                <div>
                  <div class="flex items-center gap-2">
                    <span class="text-xs font-bold text-white">${this._escapeHtml(devName)}</span>
                    ${isCurrent ? '<span class="device-current-badge">Questo browser</span>' : ''}
                  </div>
                  <p class="text-[11px] text-white/40 font-mono mt-0.5">Ultimo accesso: ${lastActiveStr}</p>
                </div>
              </div>
              <button onclick="sonoraApp.handleRevokeDevice('${dev.device_id}')" class="px-3 py-1.5 rounded-xl bg-red-500/10 hover:bg-red-500/20 text-red-400 hover:text-red-300 text-xs font-semibold border border-red-500/20 transition-all flex items-center gap-1.5 btn-press">
                <i data-lucide="log-out" class="w-3 h-3"></i>
                <span>${isCurrent ? 'Disconnetti qui' : 'Disconnetti'}</span>
              </button>
            </div>
          `;
        }).join('');

        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      } catch (err) {
        console.warn('[Sonora] Errore caricamento dispositivi:', err);
        container.innerHTML = `
          <div class="p-4 rounded-xl bg-red-500/10 border border-red-500/20 text-center text-xs text-red-300">
            Impossibile caricare i dispositivi: ${err.message || 'Errore di connessione'}
          </div>
        `;
      }
    }

    async handleRevokeDevice(deviceId) {
      if (!deviceId) return;
      const isCurrent = deviceId === this.api.deviceId;
      const confirmMsg = isCurrent 
        ? 'Vuoi davvero disconnettere questa sessione dal browser corrente?'
        : 'Vuoi davvero disconnettere questo dispositivo da remoto?';
      if (typeof confirm === 'function' && !confirm(confirmMsg)) return;

      try {
        await this.api.revokeDevice(deviceId);
        if (isCurrent) {
          this._showToast('Dispositivo corrente revocato: disconnessione...', 'info');
          await this.logout();
        } else {
          this._showToast('Dispositivo disconnesso con successo', 'success');
          await this.loadDevicesSettings();
        }
      } catch (err) {
        this._showToast(err.message || 'Errore disconnessione dispositivo', 'error');
      }
    }

    // =========================================================================
    // USER PROFILE & AVATAR MODAL
    // =========================================================================

    openEditProfileModal() {
      const modal = document.getElementById('edit-profile-modal-overlay');
      if (!modal) return;
      const u = this.api.user || {};
      const nameInput = document.getElementById('edit-profile-name-input');
      const bioInput = document.getElementById('edit-profile-bio-input');
      const previewImg = document.getElementById('edit-profile-avatar-preview');
      const fileInput = document.getElementById('edit-profile-avatar-file');
      if (nameInput) nameInput.value = u.display_name || u.displayName || u.username || '';
      if (bioInput) bioInput.value = u.bio || '';
      if (previewImg) {
        let avatarSrc = 'logo.png';
        if (u.avatar_url) {
          avatarSrc = u.avatar_url.startsWith('http') ? u.avatar_url : `${this.api.baseUrl}${u.avatar_url.startsWith('/') ? '' : '/'}${u.avatar_url}`;
        }
        previewImg.src = avatarSrc;
      }
      if (fileInput) fileInput.value = '';
      this._pendingAvatarBase64 = null;
      modal.classList.remove('hidden');
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    closeEditProfileModal() {
      const modal = document.getElementById('edit-profile-modal-overlay');
      if (modal) modal.classList.add('hidden');
      this._pendingAvatarBase64 = null;
    }

    async handleAvatarFileSelection(event) {
      const file = event && event.target && event.target.files && event.target.files[0];
      if (!file) return;

      if (!file.type.startsWith('image/')) {
        this._showToast('Seleziona un file immagine valido (JPEG, PNG o WebP)', 'error');
        return;
      }

      try {
        const base64 = await new Promise((resolve, reject) => {
          const reader = new FileReader();
          reader.onload = (e) => {
            const img = new Image();
            img.onload = () => {
              const maxDim = 512;
              let width = img.width;
              let height = img.height;
              if (width > maxDim || height > maxDim) {
                if (width > height) {
                  height = Math.round((height * maxDim) / width);
                  width = maxDim;
                } else {
                  width = Math.round((width * maxDim) / height);
                  height = maxDim;
                }
              }
              const canvas = document.createElement('canvas');
              canvas.width = width;
              canvas.height = height;
              const ctx = canvas.getContext('2d');
              ctx.drawImage(img, 0, 0, width, height);
              resolve(canvas.toDataURL('image/jpeg', 0.85));
            };
            img.onerror = () => reject(new Error('Impossibile decodificare l\'immagine'));
            img.src = e.target.result;
          };
          reader.onerror = () => reject(new Error('Errore lettura file'));
          reader.readAsDataURL(file);
        });

        this._pendingAvatarBase64 = base64;
        const previewImg = document.getElementById('edit-profile-avatar-preview');
        if (previewImg) previewImg.src = base64;
      } catch (err) {
        this._showToast(err.message || 'Errore elaborazione immagine', 'error');
      }
    }

    async saveUserProfile() {
      const saveBtn = document.getElementById('btn-save-profile');
      const nameInput = document.getElementById('edit-profile-name-input');
      const bioInput = document.getElementById('edit-profile-bio-input');
      const newName = nameInput ? nameInput.value.trim() : '';
      const newBio = bioInput ? bioInput.value.trim() : undefined;

      if (!newName) {
        this._showToast('Inserisci un nome visualizzato valido', 'error');
        return;
      }

      if (saveBtn) {
        saveBtn.disabled = true;
        saveBtn.textContent = 'Salvataggio in corso...';
      }

      try {
        if (this._pendingAvatarBase64) {
          await this.api.uploadAvatar(this._pendingAvatarBase64);
        }
        const profilePayload = { displayName: newName };
        if (newBio !== undefined) profilePayload.bio = newBio;
        await this.api.updateProfile(profilePayload);
        this.updateAuthUI();
        this.closeEditProfileModal();
        this._showToast('Profilo aggiornato con successo! ✨', 'success');
        this._renderSettingsView();
      } catch (err) {
        this._showToast(err.message || 'Errore salvataggio profilo', 'error');
      } finally {
        if (saveBtn) {
          saveBtn.disabled = false;
          saveBtn.textContent = 'Salva Modifiche';
        }
      }
    }

    // =========================================================================
    // COMMUNITY, FRIENDS & PUBLIC USER PROFILES (Android CommunityScreen Parity)
    // =========================================================================

    _resolveUserAvatarUrl(avatarUrl) {
      if (!avatarUrl) return 'logo.png';
      if (String(avatarUrl).startsWith('http') || String(avatarUrl).startsWith('data:')) return avatarUrl;
      return `${this.api.baseUrl}${String(avatarUrl).startsWith('/') ? '' : '/'}${avatarUrl}`;
    }

    async renderCommunityView() {
      const container = document.getElementById('view-community');
      if (!container) return;

      const isAuthenticated = Boolean(this.api && this.api.isAuthenticated());
      const [friends, requests] = isAuthenticated
        ? await Promise.all([
            this.api.getFriends().catch(() => []),
            this.api.getFriendRequests().catch(() => ({ incoming: [], outgoing: [] }))
          ])
        : [[], { incoming: [], outgoing: [] }];

      const incoming = (requests && Array.isArray(requests.incoming)) ? requests.incoming : [];
      const outgoing = (requests && Array.isArray(requests.outgoing)) ? requests.outgoing : [];

      const navBadge = document.getElementById('nav-community-badge');
      if (navBadge) {
        if (incoming.length > 0) {
          navBadge.textContent = String(incoming.length);
          navBadge.classList.remove('hidden');
        } else {
          navBadge.classList.add('hidden');
        }
      }

      const myUsername = (this.api && this.api.user && this.api.user.username) ? this.api.user.username : null;

      container.innerHTML = `
        <div class="max-w-5xl mx-auto py-4 space-y-8">
          <!-- Community Header -->
          <div class="flex flex-col sm:flex-row sm:items-center justify-between gap-4 pb-4 border-b border-white/[0.06]">
            <div>
              <span class="badge-pill badge-pro mb-1">Sonora Social</span>
              <h2 class="text-3xl font-black text-white tracking-tight mt-1">Community & Amici</h2>
              <p class="text-xs text-white/50 mt-0.5">Cerca altri appassionati di musica, esplora le loro playlist pubbliche e invitali nei tuoi Sonora Party</p>
            </div>
            ${myUsername ? `
              <button onclick="sonoraApp.openUserProfileView('${this._escapeHtml(myUsername)}')" class="px-4 py-2.5 rounded-2xl bg-white/[0.06] hover:bg-white/[0.12] border border-white/10 text-xs font-bold text-white flex items-center gap-2 transition-all btn-press">
                <i data-lucide="user" class="w-4 h-4 text-emerald-400"></i>
                <span>Il mio Profilo Pubblico</span>
              </button>
            ` : ''}
          </div>

          <!-- Search Users Bar -->
          <div class="glass-card p-5 rounded-3xl border border-white/[0.08] space-y-4">
            <div class="relative">
              <i data-lucide="search" class="w-4 h-4 text-white/40 absolute left-4 top-1/2 -translate-y-1/2 pointer-events-none"></i>
              <input
                id="community-search-input"
                type="search"
                placeholder="Cerca utenti per @username o nome visualizzato..."
                oninput="sonoraApp.handleCommunitySearch(this.value)"
                class="w-full h-11 pl-11 pr-4 rounded-2xl bg-black/50 border border-white/10 text-sm text-white placeholder:text-white/40 focus:outline-none focus:border-emerald-400"
              >
            </div>
            <div id="community-search-results" class="hidden space-y-2 pt-1"></div>
          </div>

          ${!isAuthenticated ? `
            <div class="glass-card p-8 rounded-3xl border border-white/10 text-center space-y-4 max-w-md mx-auto">
              <div class="w-14 h-14 rounded-2xl bg-emerald-500/15 border border-emerald-500/30 mx-auto flex items-center justify-center text-emerald-400">
                <i data-lucide="users" class="w-7 h-7"></i>
              </div>
              <div class="space-y-1">
                <h3 class="text-base font-bold text-white">Accedi per gestire i tuoi Amici</h3>
                <p class="text-xs text-white/50">Puoi cercare ed esplorare i profili pubblici liberamente, oppure accedere per aggiungere amici e invitarli nei Sonora Party.</p>
              </div>
              <button onclick="uiManager.openAuthModal()" class="px-6 py-2.5 rounded-xl bg-white text-black font-extrabold text-xs uppercase hover:bg-slate-100 transition-all">
                Accedi / Registrati
              </button>
            </div>
          ` : `
            <!-- Pending Friend Requests -->
            ${incoming.length > 0 ? `
              <div id="community-requests-section" class="space-y-3">
                <h3 class="text-xs font-mono font-bold text-amber-400 uppercase tracking-widest flex items-center gap-2">
                  <i data-lucide="bell" class="w-4 h-4"></i>
                  <span>Richieste di Amicizia in arrivo (${incoming.length})</span>
                </h3>
                <div class="grid grid-cols-1 md:grid-cols-2 gap-3">
                  ${incoming.map(req => {
                    const u = req.user || req;
                    const reqId = req.request_id || req.id;
                    const avatar = this._resolveUserAvatarUrl(u.avatar_url);
                    const disp = u.display_name || u.username || 'Utente';
                    return `
                      <div class="glass-card p-4 rounded-2xl border border-amber-500/30 flex items-center justify-between gap-3">
                        <div onclick="sonoraApp.openUserProfileView('${this._escapeHtml(u.username || u.id)}')" class="flex items-center gap-3 cursor-pointer min-w-0">
                          <img src="${this._escapeHtml(avatar)}" alt="" class="w-11 h-11 rounded-full object-cover border border-white/10 flex-shrink-0" onerror="this.onerror=null;this.src='logo.png'">
                          <div class="min-w-0">
                            <p class="text-sm font-bold text-white truncate">${this._escapeHtml(disp)}</p>
                            <p class="text-xs text-white/50 font-mono truncate">@${this._escapeHtml(u.username || '')}</p>
                          </div>
                        </div>
                        <div class="flex items-center gap-2 flex-shrink-0">
                          <button onclick="sonoraApp.respondFriendRequestUI(${reqId}, 'accept', '${this._escapeHtml(u.id || '')}')" class="px-3 py-1.5 rounded-xl bg-emerald-500 hover:bg-emerald-400 text-black font-bold text-xs transition-all">
                            Accetta
                          </button>
                          <button onclick="sonoraApp.respondFriendRequestUI(${reqId}, 'reject', '${this._escapeHtml(u.id || '')}')" class="px-3 py-1.5 rounded-xl bg-white/10 hover:bg-rose-500/20 text-white/70 hover:text-rose-300 font-semibold text-xs transition-all">
                            Rifiuta
                          </button>
                        </div>
                      </div>
                    `;
                  }).join('')}
                </div>
              </div>
            ` : ''}

            <!-- Friends List -->
            <div class="space-y-3">
              <div class="flex items-center justify-between">
                <h3 class="text-xs font-mono font-bold text-white/70 uppercase tracking-widest flex items-center gap-2">
                  <i data-lucide="users" class="w-4 h-4 text-emerald-400"></i>
                  <span>I tuoi Amici (${friends.length})</span>
                </h3>
                ${outgoing.length > 0 ? `<span class="text-[11px] font-mono text-white/40">${outgoing.length} richieste inviate in attesa</span>` : ''}
              </div>

              ${friends.length === 0 ? `
                <div class="glass-card p-8 rounded-3xl border border-white/[0.06] text-center space-y-2">
                  <p class="text-sm font-bold text-white">Non hai ancora aggiunto amici</p>
                  <p class="text-xs text-white/45">Usa la barra di ricerca qui sopra per trovare i tuoi amici su Sonora!</p>
                </div>
              ` : `
                <div id="community-friends-list" class="grid grid-cols-1 md:grid-cols-2 gap-3">
                  ${friends.map(f => {
                    const u = f.user || f;
                    const avatar = this._resolveUserAvatarUrl(u.avatar_url);
                    const disp = u.display_name || u.username || 'Utente';
                    const isPro = String(u.account_tier || '').toLowerCase() === 'pro';
                    return `
                      <div class="glass-card p-4 rounded-2xl border border-white/[0.06] hover:border-white/[0.15] transition-all flex items-center justify-between gap-3">
                        <div onclick="sonoraApp.openUserProfileView('${this._escapeHtml(u.username || u.id)}')" class="flex items-center gap-3 cursor-pointer min-w-0 flex-1">
                          <img src="${this._escapeHtml(avatar)}" alt="" class="w-12 h-12 rounded-full object-cover border border-white/10 flex-shrink-0" onerror="this.onerror=null;this.src='logo.png'">
                          <div class="min-w-0">
                            <div class="flex items-center gap-1.5">
                              <p class="text-sm font-bold text-white hover:text-emerald-400 transition-colors truncate">${this._escapeHtml(disp)}</p>
                              ${isPro ? '<span class="badge-pill badge-pro text-[8px]">PRO</span>' : ''}
                            </div>
                            <p class="text-xs text-white/45 font-mono truncate">@${this._escapeHtml(u.username || '')}</p>
                          </div>
                        </div>
                        <div class="flex items-center gap-1.5 flex-shrink-0">
                          <button onclick="sonoraApp.inviteFriendToPartyUI('${this._escapeHtml(u.id)}', '${this._escapeHtml(disp)}')" class="px-3 py-1.5 rounded-xl bg-purple-500/20 hover:bg-purple-500/30 border border-purple-500/30 text-purple-300 text-xs font-bold flex items-center gap-1.5 transition-all" title="Invita nel Sonora Party">
                            <i data-lucide="radio" class="w-3.5 h-3.5"></i>
                            <span class="hidden sm:inline">Party</span>
                          </button>
                          <button onclick="sonoraApp.openUserProfileView('${this._escapeHtml(u.username || u.id)}')" class="p-2 rounded-xl bg-white/[0.05] hover:bg-white/[0.12] text-white/70 hover:text-white transition-all" title="Vedi Profilo Pubblico">
                            <i data-lucide="external-link" class="w-3.5 h-3.5"></i>
                          </button>
                          <button onclick="sonoraApp.removeFriendUI('${this._escapeHtml(u.id)}')" class="p-2 rounded-xl bg-white/[0.04] hover:bg-rose-500/20 text-white/40 hover:text-rose-300 transition-all" title="Rimuovi dagli amici">
                            <i data-lucide="user-minus" class="w-3.5 h-3.5"></i>
                          </button>
                        </div>
                      </div>
                    `;
                  }).join('')}
                </div>
              `}
            </div>
          `}
        </div>
      `;

      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    handleCommunitySearch(query = '') {
      if (this.communitySearchTimer) clearTimeout(this.communitySearchTimer);
      const resultsEl = document.getElementById('community-search-results');
      const cleanQ = String(query || '').trim();
      if (!cleanQ) {
        if (resultsEl) {
          resultsEl.classList.add('hidden');
          resultsEl.innerHTML = '';
        }
        return;
      }

      this.communitySearchTimer = setTimeout(async () => {
        if (!resultsEl) return;
        resultsEl.classList.remove('hidden');
        resultsEl.innerHTML = '<div class="py-4 text-center text-xs text-white/40 animate-pulse">Ricerca utenti in corso...</div>';
        try {
          const users = await this.api.searchUsers(cleanQ, 15);
          if (!users || users.length === 0) {
            resultsEl.innerHTML = '<div class="py-4 text-center text-xs text-white/40">Nessun utente trovato per questa ricerca.</div>';
            return;
          }
          resultsEl.innerHTML = users.map(u => {
            const avatar = this._resolveUserAvatarUrl(u.avatar_url);
            const disp = u.display_name || u.username || 'Utente';
            const isPro = String(u.account_tier || '').toLowerCase() === 'pro';
            const isMe = this.api && this.api.user && String(this.api.user.id) === String(u.id);
            return `
              <div class="flex items-center justify-between p-3 rounded-2xl bg-white/[0.03] hover:bg-white/[0.06] border border-white/[0.06] transition-all">
                <div onclick="sonoraApp.openUserProfileView('${this._escapeHtml(u.username || u.id)}')" class="flex items-center gap-3 cursor-pointer min-w-0 flex-1">
                  <img src="${this._escapeHtml(avatar)}" alt="" class="w-10 h-10 rounded-full object-cover border border-white/10 flex-shrink-0" onerror="this.onerror=null;this.src='logo.png'">
                  <div class="min-w-0">
                    <div class="flex items-center gap-1.5">
                      <span class="text-xs font-bold text-white hover:text-emerald-400 transition-colors truncate">${this._escapeHtml(disp)}</span>
                      ${isPro ? '<span class="badge-pill badge-pro text-[8px]">PRO</span>' : ''}
                    </div>
                    <p class="text-[11px] font-mono text-white/45 truncate">@${this._escapeHtml(u.username || '')}</p>
                  </div>
                </div>
                <div class="flex items-center gap-2 flex-shrink-0">
                  <button onclick="sonoraApp.openUserProfileView('${this._escapeHtml(u.username || u.id)}')" class="px-3 py-1.5 rounded-xl bg-white/[0.06] hover:bg-white/[0.12] text-xs font-semibold text-white transition-all">
                    Profilo
                  </button>
                  ${(!isMe && this.api && this.api.isAuthenticated()) ? `
                    <button onclick="sonoraApp.sendFriendRequestUI('${this._escapeHtml(u.id)}')" class="px-3 py-1.5 rounded-xl bg-emerald-500/20 hover:bg-emerald-500/30 border border-emerald-500/30 text-emerald-300 text-xs font-bold flex items-center gap-1 transition-all">
                      <i data-lucide="user-plus" class="w-3.5 h-3.5"></i>
                      <span>Aggiungi</span>
                    </button>
                  ` : ''}
                </div>
              </div>
            `;
          }).join('');
          if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
        } catch (err) {
          resultsEl.innerHTML = `<div class="py-3 text-center text-xs text-rose-400">${this._escapeHtml(err.message || 'Errore ricerca utenti')}</div>`;
        }
      }, 280);
    }

    async sendFriendRequestUI(targetUserId) {
      if (!targetUserId) return;
      try {
        await this.api.sendFriendRequest(targetUserId);
        this._showToast('Richiesta di amicizia inviata! 🤝', 'success');
        if (this.currentView === 'community') {
          await this.renderCommunityView();
        }
      } catch (err) {
        this._showToast(err.message || 'Impossibile inviare richiesta', 'error');
      }
    }

    async respondFriendRequestUI(requestId, action, friendId = null) {
      try {
        await this.api.respondFriendRequest(requestId, action, friendId);
        this._showToast(action === 'accept' ? 'Richiesta di amicizia accettata! 🎉' : 'Richiesta rifiutata', action === 'accept' ? 'success' : 'info');
        await this.renderCommunityView();
      } catch (err) {
        this._showToast(err.message || 'Errore gestione richiesta', 'error');
      }
    }

    async removeFriendUI(friendId) {
      if (!friendId) return;
      try {
        await this.api.removeFriend(friendId);
        this._showToast('Amico rimosso', 'info');
        await this.renderCommunityView();
      } catch (err) {
        this._showToast(err.message || 'Errore rimozione amico', 'error');
      }
    }

    async inviteFriendToPartyUI(friendId, friendName = 'Amico') {
      if (!friendId) return;
      try {
        if (!this.party || !this.party.roomCode) {
          await this.createPartyRoom();
        }
        if (this.party && this.party.roomCode) {
          await this.api.sendPartyInvitation(this.party.roomCode, friendId);
          this._showToast(`Invito al Sonora Party (${this.party.roomCode}) inviato a ${friendName}! 🎉`, 'success');
        }
      } catch (err) {
        this._showToast(err.message || 'Impossibile inviare invito al Party', 'error');
      }
    }

    async openUserProfileView(usernameOrId, pushToStack = true) {
      const cleanTarget = String(usernameOrId || '').trim();
      if (!cleanTarget) return;
      this.switchView('user-profile', { username: cleanTarget }, pushToStack);

      const container = document.getElementById('view-user-profile');
      if (!container) return;

      container.innerHTML = `
        <div class="max-w-4xl mx-auto py-8 text-center text-white/40 animate-pulse">
          Caricamento profilo pubblico di @${this._escapeHtml(cleanTarget)}...
        </div>
      `;

      try {
        const profile = await this.api.getUserProfile(cleanTarget);
        this.currentPublicUserProfile = profile;
        const avatar = this._resolveUserAvatarUrl(profile.avatar_url);
        const disp = profile.display_name || profile.username || 'Utente Sonora';
        const isPro = String(profile.account_tier || '').toLowerCase() === 'pro';
        const playlists = Array.isArray(profile.playlists) ? profile.playlists : [];
        const recentTracks = Array.isArray(profile.recent_tracks) ? profile.recent_tracks : [];
        const isMe = this.api && this.api.user && String(this.api.user.id) === String(profile.id);

        container.innerHTML = `
          <div class="max-w-5xl mx-auto py-4 space-y-8">
            <div class="flex items-center gap-3">
              <button onclick="sonoraApp.navigateBack()" class="px-3.5 py-1.5 rounded-full bg-white/[0.06] hover:bg-white/[0.12] text-xs font-semibold text-white/80 hover:text-white flex items-center gap-2 transition-all">
                <i data-lucide="arrow-left" class="w-3.5 h-3.5"></i>
                <span>Indietro</span>
              </button>
            </div>

            <!-- Public Profile Hero Card -->
            <div class="glass-card p-7 rounded-3xl border border-white/[0.08] flex flex-col md:flex-row items-center md:items-end justify-between gap-6">
              <div class="flex flex-col md:flex-row items-center gap-6 text-center md:text-left">
                <img src="${this._escapeHtml(avatar)}" alt="${this._escapeHtml(disp)}" class="w-28 h-28 rounded-full object-cover shadow-2xl border-2 ${isPro ? 'border-amber-400' : 'border-white/20'}" onerror="this.onerror=null;this.src='logo.png'">
                <div class="space-y-1.5">
                  <div class="flex items-center justify-center md:justify-start gap-2">
                    <span class="text-xs font-mono text-white/50">@${this._escapeHtml(profile.username || '')}</span>
                    ${isPro ? '<span class="badge-pill badge-pro text-[9px]">👑 SONORA PRO</span>' : '<span class="badge-pill badge-lossless text-[9px]">COMMUNITY</span>'}
                  </div>
                  <h2 class="text-3xl md:text-4xl font-black text-white tracking-tight">${this._escapeHtml(disp)}</h2>
                  ${profile.bio ? `<p class="text-xs text-white/70 max-w-xl leading-relaxed">${this._escapeHtml(profile.bio)}</p>` : ''}
                  <p class="text-[11px] font-mono text-white/40 pt-1">${playlists.length} playlist pubbliche • ${recentTracks.length} ascolti recenti</p>
                </div>
              </div>

              <div class="flex flex-wrap items-center gap-2.5">
                ${isMe ? `
                  <button onclick="sonoraApp.openEditProfileModal()" class="px-4 py-2.5 rounded-2xl bg-white/[0.08] hover:bg-white/[0.15] border border-white/10 text-xs font-bold text-white flex items-center gap-2 transition-all">
                    <i data-lucide="edit-3" class="w-3.5 h-3.5 text-sky-400"></i>
                    <span>Modifica Profilo</span>
                  </button>
                ` : (this.api && this.api.isAuthenticated()) ? `
                  <button onclick="sonoraApp.sendFriendRequestUI('${this._escapeHtml(profile.id)}')" class="px-4 py-2.5 rounded-2xl bg-emerald-500 hover:bg-emerald-400 text-black font-extrabold text-xs flex items-center gap-2 transition-all">
                    <i data-lucide="user-plus" class="w-4 h-4"></i>
                    <span>Aggiungi Amico</span>
                  </button>
                  <button onclick="sonoraApp.inviteFriendToPartyUI('${this._escapeHtml(profile.id)}', '${this._escapeHtml(disp)}')" class="px-4 py-2.5 rounded-2xl bg-purple-500/20 hover:bg-purple-500/30 border border-purple-500/30 text-purple-300 font-bold text-xs flex items-center gap-2 transition-all">
                    <i data-lucide="radio" class="w-4 h-4"></i>
                    <span>Invita al Party</span>
                  </button>
                ` : ''}
              </div>
            </div>

            <!-- Public Playlists Section -->
            <div class="space-y-4">
              <h3 class="text-lg font-black text-white tracking-tight">Playlist Pubbliche (${playlists.length})</h3>
              ${playlists.length === 0 ? `
                <div class="glass-card p-6 rounded-2xl border border-white/[0.05] text-center text-xs text-white/40">
                  Nessuna playlist pubblica condivisa da questo utente.
                </div>
              ` : `
                <div class="grid grid-cols-1 sm:grid-cols-2 md:grid-cols-3 gap-4">
                  ${playlists.map((pl, pIdx) => {
                    const pTracks = Array.isArray(pl.tracks) ? pl.tracks : [];
                    const firstCover = pTracks.find(t => t && (t.coverUrl || t.cover));
                    const cover = pl.custom_cover_url || pl.coverUrl || (firstCover && (firstCover.coverUrl || firstCover.cover)) || 'logo.png';
                    return `
                      <div onclick="sonoraApp.playPublicUserPlaylist(${pIdx})" class="glass-card p-4 rounded-2xl border border-white/[0.06] hover:border-emerald-500/30 cursor-pointer group transition-all flex items-center gap-3.5">
                        <img src="${this._escapeHtml(cover)}" alt="" class="w-14 h-14 rounded-xl object-cover bg-black/40 border border-white/10 flex-shrink-0" onerror="this.onerror=null;this.src='logo.png'">
                        <div class="min-w-0 flex-1">
                          <h4 class="text-sm font-bold text-white group-hover:text-emerald-400 transition-colors truncate">${this._escapeHtml(pl.name || pl.title || 'Playlist')}</h4>
                          <p class="text-xs text-white/45 font-mono">${pl.track_count || pTracks.length} brani</p>
                        </div>
                        <i data-lucide="play-circle" class="w-5 h-5 text-white/30 group-hover:text-emerald-400 flex-shrink-0"></i>
                      </div>
                    `;
                  }).join('')}
                </div>
              `}
            </div>

            <!-- Recent Tracks Section -->
            <div class="space-y-4">
              <h3 class="text-lg font-black text-white tracking-tight">Ascoltati di Recente</h3>
              <div id="user-profile-recent-tracks" class="flex flex-col gap-1.5"></div>
            </div>
          </div>
        `;

        if (recentTracks.length > 0) {
          this.renderTrackListInContainer('user-profile-recent-tracks', recentTracks, false);
        } else {
          const recEl = document.getElementById('user-profile-recent-tracks');
          if (recEl) recEl.innerHTML = '<div class="glass-card p-6 rounded-2xl border border-white/[0.05] text-center text-xs text-white/40">Nessun ascolto recente visibile.</div>';
        }

        if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
      } catch (err) {
        container.innerHTML = `
          <div class="max-w-md mx-auto py-12 text-center space-y-4">
            <p class="text-sm font-bold text-rose-400">${this._escapeHtml(err.message || 'Profilo utente non trovato')}</p>
            <button onclick="sonoraApp.switchView('community')" class="px-4 py-2 rounded-xl bg-white/10 text-xs font-bold text-white">Torna alla Community</button>
          </div>
        `;
      }
    }

    playPublicUserPlaylist(playlistIndex) {
      if (!this.currentPublicUserProfile || !Array.isArray(this.currentPublicUserProfile.playlists)) return;
      const pl = this.currentPublicUserProfile.playlists[playlistIndex];
      if (!pl || !Array.isArray(pl.tracks) || pl.tracks.length === 0) {
        this._showToast('Questa playlist non contiene brani riproducibili', 'info');
        return;
      }
      this.playTrack(pl.tracks[0], pl.tracks, 0);
      this._showToast(`Riproduzione di "${pl.name || pl.title || 'Playlist'}" avviata! 🎶`, 'success');
    }

    // =========================================================================
    // OFFLINE DOWNLOAD & PLAYBACK UI (AudioCacheManager)
    // =========================================================================

    async toggleDownloadTrack(track) {
      if (!track || !track.id) return;
      if (this.db) {
        if (!this.db.api) this.db.api = this.api;
        if (this.db.audioCache && !this.db.audioCache.api) this.db.audioCache.api = this.api;
      }
      if (!this.api || (typeof this.api.isPro === 'function' && !this.api.isPro())) {
        this._showToast('Il download per ascolto offline è una funzione Sonora Pro 👑', 'info');
        this.switchView('settings');
        return;
      }

      const tid = String(track.id);
      const isCached = await this.db.getCachedAudioBlob(tid);

      if (isCached) {
        if (typeof this.db.deleteAudioCacheRecord === 'function') {
          await this.db.deleteAudioCacheRecord(tid);
        } else if (this.db.audioCache && typeof this.db.audioCache.removeTrack === 'function') {
          await this.db.audioCache.removeTrack(tid);
        }
        this._showToast(`"${track.title || 'Brano'}" rimosso dai download`, 'info');
        this._updateTrackDownloadIcons(tid, false);
      } else {
        this._showToast(`Download di "${track.title || 'brano'}" in corso...`, 'info');
        try {
          if (this.db.audioCache && typeof this.db.audioCache.downloadAndCacheTrack === 'function') {
            await this.db.audioCache.downloadAndCacheTrack(track);
          } else {
            throw new Error('Motore di download cache non disponibile');
          }
          this._showToast(`"${track.title || 'Brano'}" salvato per ascolto offline! 💾`, 'success');
          this._updateTrackDownloadIcons(tid, true);
        } catch (err) {
          this._showToast(err.message || 'Errore durante il download', 'error');
        }
      }
    }

    async downloadCurrentTrack() {
      if (this.audio && this.audio.currentTrack) {
        await this.toggleDownloadTrack(this.audio.currentTrack);
      } else {
        this._showToast('Nessun brano in riproduzione da scaricare', 'info');
      }
    }

    _updateTrackDownloadIcons(trackId, isDownloaded) {
      const tid = String(trackId);
      const buttons = document.querySelectorAll(`[data-download-track-id="${tid}"]`);
      buttons.forEach(btn => {
        btn.classList.toggle('text-emerald-400', isDownloaded);
        btn.classList.toggle('text-white/40', !isDownloaded);
        btn.setAttribute('title', isDownloaded ? 'Scaricato offline (clicca per rimuovere)' : 'Scarica per ascolto offline');
        btn.innerHTML = `<i data-lucide="${isDownloaded ? 'check-circle' : 'download'}" class="w-4 h-4"></i>`;
      });
      if (typeof lucide !== 'undefined' && lucide.createIcons) lucide.createIcons();
    }

    // =========================================================================
    // WEB SHARE API & DEEP LINK SHARING
    // =========================================================================

    async shareTrack(track) {
      if (!track) return;
      const tid = track.id || track.trackId || '';
      const title = track.title || 'Brano Sonora';
      const artist = track.artist || 'Sonora';
      const shareUrl = `${(typeof window !== 'undefined' && window.location ? window.location.origin + window.location.pathname : 'https://api.example.com/')}#track/${encodeURIComponent(tid)}`;
      const shareData = {
        title: `${title} — ${artist}`,
        text: `Ascolta "${title}" di ${artist} su Sonora`,
        url: shareUrl
      };

      if (typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
        try {
          await navigator.share(shareData);
          return;
        } catch (err) {
          if (err && err.name === 'AbortError') return;
        }
      }

      if (typeof navigator !== 'undefined' && navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
        try {
          await navigator.clipboard.writeText(shareUrl);
          this._showToast('Link del brano copiato negli appunti! 📋', 'success');
          return;
        } catch (_) {}
      }

      this._showToast(`Condividi: ${shareUrl}`, 'info');
    }

    async sharePlaylist(playlist) {
      if (!playlist) return;
      const pid = playlist.id || '';
      const title = playlist.title || 'Playlist Sonora';
      const shareUrl = `${(typeof window !== 'undefined' && window.location ? window.location.origin + window.location.pathname : 'https://api.example.com/')}#playlist/${encodeURIComponent(pid)}`;
      const shareData = {
        title: `${title} su Sonora`,
        text: `Ascolta la playlist "${title}" su Sonora`,
        url: shareUrl
      };

      if (typeof navigator !== 'undefined' && typeof navigator.share === 'function') {
        try {
          await navigator.share(shareData);
          return;
        } catch (err) {
          if (err && err.name === 'AbortError') return;
        }
      }

      if (typeof navigator !== 'undefined' && navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
        try {
          await navigator.clipboard.writeText(shareUrl);
          this._showToast('Link della playlist copiato negli appunti! 📋', 'success');
          return;
        } catch (_) {}
      }

      this._showToast(`Condividi: ${shareUrl}`, 'info');
    }

    async shareCurrentTrack() {
      if (this.audio && this.audio.currentTrack) {
        await this.shareTrack(this.audio.currentTrack);
      } else {
        this._showToast('Nessun brano in riproduzione da condividere', 'info');
      }
    }

    async shareCurrentPlaylist() {
      if (this._currentPlaylistData) {
        await this.sharePlaylist(this._currentPlaylistData);
      } else {
        this._showToast('Nessuna playlist attiva da condividere', 'info');
      }
    }
  }

  // Instantiate application singleton
  const app = new SonoraApp();
  global.SonoraApp = SonoraApp;
  global.sonoraApp = app;
  global.app = app;
  global.showToast = (msg, type) => app._showToast(msg, type);
  if (typeof window !== 'undefined') window.showToast = global.showToast;

  // Compatibility aliases for inline HTML onclick handlers
  global.uiManager = {
    switchView: (v) => app.switchView(v),
    focusSearch: () => { app.switchView('search'); document.getElementById('global-search-input')?.focus(); },
    openPartyModal: () => app.openPartyModal(),
    closePartyModal: () => app.closePartyModal(),
    joinPartyRoom: (c) => app.joinPartyRoom(c),
    createPartyRoom: () => app.createPartyRoom(),
    openAuthModal: () => app.openAuthModal(),
    closeAuthModal: () => app.closeAuthModal(),
    promptCreatePlaylist: () => app.promptCreatePlaylist(),
    closePlaylistModal: () => app.closePlaylistModal(),
    saveNewPlaylist: () => app.saveNewPlaylist(),
    toggleRightDrawer: (f) => {
      const d = document.getElementById('right-side-drawer');
      if (d) d.classList.toggle('hidden', f !== undefined ? !f : undefined);
    },
    backToStep1: () => {
      document.getElementById('auth-form-step2')?.classList.add('hidden');
      document.getElementById('auth-form-step1')?.classList.remove('hidden');
    },
    playDailyMix: (index = 0) => app.playDailyMix(index),
    openDailyMix: (index = 0) => app.openDailyMix(index),
    playCuratedTag: (tag) => {
      // Rende visibile il risultato: passa alla vista ricerca, popola l'input ed esegue la ricerca.
      app.switchView('search');
      const input = document.getElementById('global-search-input');
      if (input) input.value = tag;
      app.performSearch(tag);
    },
    navigateBack: () => app.navigateBack(),
    openFullscreenLyrics: () => app.openFullscreenLyrics(),
    closeFullscreenLyrics: () => app.closeFullscreenLyrics(),
    clearAllRecentSearches: () => app.clearAllRecentSearches(),
    setSearchFilter: (f) => app.setSearchFilter(f),
    playArtistTopTracks: () => app.playArtistTopTracks(),
    playCurrentAlbumAll: () => app.playCurrentAlbumAll(),
    adjustLyricsOffset: (d) => app.adjustLyricsOffset(d),
    resetLyricsOffset: () => app.resetLyricsOffset(),
    adjustLyricsFontSize: (d) => app.adjustLyricsFontSize(d),
    openSleepTimerModal: () => app.openSleepTimerModal(),
    closeSleepTimerModal: () => app.closeSleepTimerModal(),
    setSleepTimer: (m, e) => app.setSleepTimer(m, e),
    clearQueue: () => app.clearQueue(),
    removeFromQueue: (i) => app.removeFromQueue(i),
    playQueueTrack: (i) => app.playQueueTrack(i),
    promptRenameCurrentPlaylist: () => app.promptRenameCurrentPlaylist(),
    deleteCurrentPlaylist: () => app.deleteCurrentPlaylist(),
    promptAddToPlaylist: (t) => app.promptAddToPlaylist(t),
    closeAddToPlaylistModal: () => app.closeAddToPlaylistModal(),
    addTrackToSelectedPlaylist: (id) => app.addTrackToSelectedPlaylist(id),
    removeTrackFromCurrentPlaylist: (id) => app.removeTrackFromCurrentPlaylist(id),
    getPartyPinValue: () => app.getPartyPinValue(),
    promptAddCurrentTrackToParty: () => app.promptAddCurrentTrackToParty(),
    removePartyQueueTrack: (id) => app.removePartyQueueTrack(id),
    movePartyQueueTrack: (f, t) => app.movePartyQueueTrack(f, t),
    playPartyQueueTrack: (id) => app.playPartyQueueTrack(id),
    copyPartyInviteLink: () => app.copyPartyInviteLink(),
    togglePartyQrCode: () => app.togglePartyQrCode(),
    respondToPartyInvitation: (a) => app.respondToPartyInvitation(a),
    checkPendingPartyInvitations: () => app.checkPendingPartyInvitations(),
    playTopTrack: (id) => app.playTopTrack(id),
    toggleEqualizerModal: (f) => app.toggleEqualizerModal(f),
    closeEqualizerModal: () => app.closeEqualizerModal(),
    resetEqualizerToFlat: () => app.resetEqualizerToFlat(),
    setAudioModifierPreset: (p) => app.setAudioModifierPreset(p),
    openUserProfileView: (u) => app.openUserProfileView(u),
    setLibraryTab: (t) => app.setLibraryTab(t),
    openRedeemProModal: () => app.openRedeemProModal(),
    closeRedeemProModal: () => app.closeRedeemProModal(),
    openImportPlaylistModal: () => app.openImportPlaylistModal(),
    closeImportPlaylistModal: () => app.closeImportPlaylistModal(),
    switchImportTab: (t) => app.switchImportTab(t),
    openCategoryView: (n, m, p) => app.openCategoryView(n, m, p),
    playCategoryTracks: (s) => app.playCategoryTracks(s),
    playCategoryTrackAt: (i) => app.playCategoryTrackAt(i),
    openDeezerPlaylist: (id, t, a) => app.openDeezerPlaylist(id, t, a),
    refreshWrappedCloudSync: (d) => app.refreshWrappedCloudSync(d)
  };

  global.audioManager = {
    togglePlayPause: () => app.togglePlayPause(),
    toggleCurrentLike: () => app.toggleCurrentLike(),
    toggleMute: () => {
      const volBtn = typeof document !== 'undefined' ? document.getElementById('btn-volume-icon') : null;
      if (volBtn && typeof volBtn.click === 'function') {
        volBtn.click();
        return;
      }
      if (app.audio && app.audio.audioElement) {
        const nextMuted = !app.audio.audioElement.muted;
        app.audio.audioElement.muted = nextMuted;
        if (typeof app.audio.setMasterVolume === 'function') {
          app.audio.setMasterVolume(nextMuted ? 0 : 0.8);
        }
      }
    },
    playAllInView: async () => {
      // "Ascolta Tutti": riproduce la playlist aperta, altrimenti l'intera libreria dei preferiti.
      const plData = app.currentPlaylistData;
      if (plData && Array.isArray(plData.tracks) && plData.tracks.length > 0) {
        app.playTrack(plData.tracks[0], plData.tracks, 0);
        return;
      }
      try {
        const liked = await app.db.getLikedTracks();
        if (liked.length > 0) app.playTrack(liked[0], liked, 0);
      } catch (_) { /* DB non disponibile */ }
    }
  };

  global.queueManager = {
    toggleShuffle: () => app.toggleShuffle(),
    toggleRepeat: () => app.toggleRepeat(),
    nextTrack: () => app.nextTrack(),
    prevTrack: () => app.prevTrack(),
    addToQueue: (t) => app.addToQueue(t),
    playNext: (t) => app.playNext(t),
    removeFromQueue: (i) => app.removeFromQueue(i),
    clearQueue: () => app.clearQueue(),
    moveQueueItem: (from, to) => app.moveQueueItem(from, to),
    playQueueTrack: (i) => app.playQueueTrack(i)
  };

  global.sonoraAPI = {
    submitLogin: (e) => app.submitLogin(e),
    submit2FA: (e) => app.submit2FA(e),
    resend2FA: () => app.resend2FA(),
    submitRegister: (e) => app.submitRegister(e),
    submitRegisterOtp: (e) => app.submitRegisterOtp(e),
    resendRegisterOtp: () => app.resendRegisterOtp(),
    submitForgotPassword: (e) => app.submitForgotPassword(e),
    submitResetPassword: (e) => app.submitResetPassword(e),
    switchAuthTab: (t) => app.switchAuthTab(t),
    redeemProCode: () => app.redeemProCode(),
    logout: () => app.logout(),
    loadItalianCharts: () => app.loadCharts('IT')
  };

  // Boot on DOM ready
  if (typeof document !== 'undefined') {
    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', () => app.init());
    } else {
      app.init();
    }
  }

  global.TabSyncManager = TabSyncManager;
  global.SonoraApp = SonoraApp;
  global.DailyMixScoringEngine = DailyMixScoringEngine;

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = { SonoraApp, TabSyncManager, DailyMixScoringEngine };
  }
})(typeof window !== 'undefined' ? window : globalThis);
