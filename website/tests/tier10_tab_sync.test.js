/**
 * Sonora Web Player — Tier 10: Cross-Tab BroadcastChannel Sync & In-Flight Mutex (Blocco B2 & B3)
 * File: website/tests/tier10_tab_sync.test.js
 * 
 * Verifies full parity and reliability of:
 * 1. MockBroadcastChannel bus mechanics, anti-echo sender exclusion, and reset isolation
 * 2. SonoraDB.syncWithCloud in-flight mutex deduplication (thundering herd elimination)
 * 3. Mutation coalescing & forceFullSync inheritance on in-flight follow-up
 * 4. Error containment: follow-up chain survives network errors in first flight
 * 5. TabSyncManager cross-tab mutations (LIKE_CHANGED, PLAYLIST_CHANGED, SYNC_COMPLETED)
 * 6. Single-Active-Player arbitration (PLAYBACK_STARTED pauses remote tabs without cascading stops)
 * 7. Graceful degradation in restricted/incognito environments (SecurityError handling)
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach, afterEach } = global.TestFramework || require('./test_framework.js');
  const { SonoraDB, ApiClient, SonoraApp, TabSyncManager } = global.SonoraLoader || require('./loader.js');
  const MockBroadcastChannel = global.BroadcastChannel || (global.MockEnv && global.MockEnv.MockBroadcastChannel);

  // Helper to wait for microtask/event-loop dispatch
  const waitTicks = (ms = 15) => new Promise((resolve) => setTimeout(resolve, ms));

  // ===========================================================================
  // SUITE 1: BroadcastChannel Bus Mechanics & Anti-Echo
  // ===========================================================================
  describe('Tier 10: BroadcastChannel Mechanics & Isolation', () => {
    beforeEach(() => {
      if (MockBroadcastChannel && typeof MockBroadcastChannel.reset === 'function') {
        MockBroadcastChannel.reset();
      }
    });

    afterEach(() => {
      if (MockBroadcastChannel && typeof MockBroadcastChannel.reset === 'function') {
        MockBroadcastChannel.reset();
      }
    });

    it('transmits message to other channel instances while strictly excluding the sender', async () => {
      const ch1 = new MockBroadcastChannel('test_bus_1');
      const ch2 = new MockBroadcastChannel('test_bus_1');
      const ch3 = new MockBroadcastChannel('test_bus_1');

      let ch1Received = 0;
      let ch2Received = 0;
      let ch3Received = 0;

      ch1.onmessage = () => { ch1Received++; };
      ch2.onmessage = () => { ch2Received++; };
      ch3.onmessage = () => { ch3Received++; };

      ch1.postMessage({ greeting: 'hello from tab 1' });
      await waitTicks(10);

      expect(ch1Received).toBe(0); // Sender MUST NOT receive its own message
      expect(ch2Received).toBe(1);
      expect(ch3Received).toBe(1);

      ch1.close();
      ch2.close();
      ch3.close();
    });

    it('isolates messages between distinct channel names', async () => {
      const chA = new MockBroadcastChannel('channel_A');
      const chB = new MockBroadcastChannel('channel_B');

      let bReceived = false;
      chB.onmessage = () => { bReceived = true; };

      chA.postMessage({ msg: 'only for A' });
      await waitTicks(10);

      expect(bReceived).toBe(false);

      chA.close();
      chB.close();
    });

    it('stops receiving messages after close() is called', async () => {
      const ch1 = new MockBroadcastChannel('test_close_channel');
      const ch2 = new MockBroadcastChannel('test_close_channel');

      let receivedCount = 0;
      ch2.onmessage = () => { receivedCount++; };

      ch1.postMessage({ step: 1 });
      await waitTicks(10);
      expect(receivedCount).toBe(1);

      ch2.close();

      ch1.postMessage({ step: 2 });
      await waitTicks(10);
      expect(receivedCount).toBe(1); // No new message after close

      ch1.close();
    });
  });

  // ===========================================================================
  // SUITE 2: Single-Flight Mutex & In-Flight Coalescing (Blocco B3)
  // ===========================================================================
  describe('Tier 10: In-Flight Sync Mutex & Coalescing (SonoraDB)', () => {
    let db;
    let mockFetch;

    beforeEach(async () => {
      if (MockBroadcastChannel && typeof MockBroadcastChannel.reset === 'function') {
        MockBroadcastChannel.reset();
      }
      mockFetch = global.mockFetch;
      if (mockFetch && typeof mockFetch.reset === 'function') {
        mockFetch.reset();
      }
      db = new SonoraDB('test_tier10_mutex_' + Date.now() + '_' + Math.random().toString(36).substring(2, 6));
      await db.init();
    });

    afterEach(async () => {
      if (db) {
        await db.close();
      }
    });

    it('coalesces 10 concurrent syncWithCloud calls into exactly 1 GET and 1 POST network flight', async () => {
      let getCalls = 0;
      let postCalls = 0;

      const mockApi = {
        baseUrl: 'https://api.example.com',
        getDeviceId: () => 'device_test_10',
        readCloudLibrary: async () => {
          getCalls++;
          await waitTicks(15);
          return {
            playlists: [],
            liked_tracks: [],
            followed_artists: [],
            saved_albums: [],
            deleted_items: [],
            revision: 1
          };
        },
        syncLibrary: async () => {
          postCalls++;
          await waitTicks(15);
          return { success: true, revision: 2 };
        }
      };

      // Set initial local state to trigger a writeback POST
      await db.setTrackLiked({ id: 'tr_m1', title: 'Song 1', addedAt: 100 }, true);

      // Fire 10 concurrent syncWithCloud invocations
      const promises = Array.from({ length: 10 }, () => db.syncWithCloud(mockApi, { forceFullSync: true }));
      const results = await Promise.all(promises);

      expect(results.length).toBe(10);
      for (const res of results) {
        expect(res.success).toBe(true);
      }

      // In-flight mutex must deduplicate: 1 GET, 1 POST
      expect(getCalls).toBe(1);
      expect(postCalls).toBe(1);
    });

    it('coalesces new mutations arriving during an in-flight sync into a single follow-up sync', async () => {
      let syncRounds = 0;

      const mockApi = {
        syncDelta: async () => {
          syncRounds++;
          await waitTicks(25); // Simulate in-flight flight latency
          return { success: true, revision: 10 + syncRounds, applied_mutations: [] };
        },
        getDelta: async () => {
          await waitTicks(10);
          return { success: true, revision: 10 + syncRounds, events: [] };
        }
      };

      await db.setServerRevision(10);
      await db.enqueueMutation('LIKE_TRACK', { track: { id: 't_first' } });

      // Start Flight 1
      const flight1 = db.syncWithCloud(mockApi);

      // While Flight 1 is in progress, enqueue a new mutation and request sync
      await waitTicks(5);
      await db.enqueueMutation('LIKE_TRACK', { track: { id: 't_second' } });
      const flight2 = db.syncWithCloud(mockApi);

      const [res1, res2] = await Promise.all([flight1, flight2]);

      expect(res1.success).toBe(true);
      expect(res2.success).toBe(true);
      // Flight 1 executed, then Flight 2 coalesced follow-up executed
      expect(syncRounds).toBe(2);
    });

    it('inherits forceFullSync flag on coalesced follow-up if requested by a concurrent caller', async () => {
      let fullSyncExecuted = false;

      const mockApi = {
        baseUrl: 'https://api.example.com',
        syncDelta: async () => {
          await waitTicks(20);
          return { success: true, revision: 5 };
        },
        getDelta: async () => {
          await waitTicks(10);
          return { success: true, revision: 5, events: [] };
        },
        readCloudLibrary: async () => {
          fullSyncExecuted = true;
          return { playlists: [], liked_tracks: [], followed_artists: [], saved_albums: [], deleted_items: [], revision: 6 };
        },
        syncLibrary: async () => ({ success: true, revision: 6 })
      };

      await db.setServerRevision(4);
      await db.enqueueMutation('LIKE_TRACK', { track: { id: 't_delta' } });

      // Flight 1 is a delta sync
      const p1 = db.syncWithCloud(mockApi);

      // Caller 2 arrives while p1 is in flight, demanding forceFullSync: true
      await waitTicks(5);
      const p2 = db.syncWithCloud(mockApi, { forceFullSync: true });

      await Promise.all([p1, p2]);

      // Follow-up must have executed full sync because caller 2 requested it
      expect(fullSyncExecuted).toBe(true);
    });

    it('protects follow-up promise from cascading failure when first flight fails', async () => {
      let attempts = 0;

      const mockApi = {
        syncDelta: async () => {
          attempts++;
          await waitTicks(15);
          if (attempts === 1) {
            throw new Error('Transient 500 Network Error on Flight 1');
          }
          return { success: true, revision: 99, applied_mutations: [] };
        },
        getDelta: async () => ({ success: true, revision: 99, events: [] })
      };

      await db.setServerRevision(50);
      await db.enqueueMutation('LIKE_TRACK', { track: { id: 't_fail' } });

      // Flight 1 will fail
      const p1 = db.syncWithCloud(mockApi).catch((e) => e);

      // Caller 2 joins during flight 1 with a new mutation
      await waitTicks(5);
      await db.enqueueMutation('LIKE_TRACK', { track: { id: 't_recover' } });
      const p2 = db.syncWithCloud(mockApi);

      const err1 = await p1;
      expect(err1 instanceof Error).toBe(true);
      expect(err1.message).toContain('Transient 500');

      // Caller 2's follow-up MUST NOT fail prematurely due to p1's error
      const res2 = await p2;
      expect(res2.success).toBe(true);
      expect(attempts).toBe(2);
    });
  });

  // ===========================================================================
  // SUITE 3: Cross-Tab State Synchronization (TabSyncManager — Blocco B2)
  // ===========================================================================
  describe('Tier 10: TabSyncManager Cross-Tab Instant Sync', () => {
    let appA;
    let appB;

    beforeEach(() => {
      if (MockBroadcastChannel && typeof MockBroadcastChannel.reset === 'function') {
        MockBroadcastChannel.reset();
      }

      appA = {
        currentTrack: { id: 'track_alpha', title: 'Alpha' },
        currentView: 'discover',
        activePlaylistId: null,
        audio: { isPlaying: false, pause: () => { appA.audio.isPlaying = false; } },
        db: {
          setServerRevision: async () => {},
          getServerRevision: async () => 1
        },
        _heartUpdated: null,
        _favoritesCountUpdated: 0,
        _sidebarLoaded: 0,
        _playPauseUI: null,
        _updateHeartButtonUI(id, isLiked) {
          this._heartUpdated = { id, isLiked };
        },
        updateFavoritesCount: async function() {
          this._favoritesCountUpdated++;
        },
        loadPlaylistsSidebar: async function() {
          this._sidebarLoaded++;
        },
        openFavoritesView: async function() {},
        openPlaylistView: async function(id) { this.activePlaylistId = id; },
        _updatePlayPauseButtonUI(isPlaying) {
          this._playPauseUI = isPlaying;
        }
      };

      appB = {
        currentTrack: { id: 'track_alpha', title: 'Alpha' },
        currentView: 'library',
        activePlaylistId: 'favorites',
        audio: { isPlaying: false, pause: () => { appB.audio.isPlaying = false; } },
        db: {
          setServerRevision: async () => {},
          getServerRevision: async () => 1
        },
        _heartUpdated: null,
        _favoritesCountUpdated: 0,
        _sidebarLoaded: 0,
        _playPauseUI: null,
        _updateHeartButtonUI(id, isLiked) {
          this._heartUpdated = { id, isLiked };
        },
        updateFavoritesCount: async function() {
          this._favoritesCountUpdated++;
        },
        loadPlaylistsSidebar: async function() {
          this._sidebarLoaded++;
        },
        openFavoritesView: async function() { this.activePlaylistId = 'favorites'; },
        openPlaylistView: async function(id) { this.activePlaylistId = id; },
        _updatePlayPauseButtonUI(isPlaying) {
          this._playPauseUI = isPlaying;
        }
      };
    });

    afterEach(() => {
      if (MockBroadcastChannel && typeof MockBroadcastChannel.reset === 'function') {
        MockBroadcastChannel.reset();
      }
    });

    it('propagates LIKE_CHANGED from Tab A to Tab B updating heart UI and favorites count', async () => {
      const syncA = new TabSyncManager(appA, { tabId: 'tab_A' }).init();
      const syncB = new TabSyncManager(appB, { tabId: 'tab_B' }).init();

      syncA.broadcast('LIKE_CHANGED', { track: { id: 'track_alpha' }, isLiked: true });
      await waitTicks(15);

      expect(appB._heartUpdated).not.toBe(null);
      expect(appB._heartUpdated.id).toBe('track_alpha');
      expect(appB._heartUpdated.isLiked).toBe(true);
      expect(appB._favoritesCountUpdated).toBeGreaterThan(0);

      syncA.close();
      syncB.close();
    });

    it('propagates PLAYLIST_CHANGED from Tab A to Tab B refreshing sidebar and active view', async () => {
      const syncA = new TabSyncManager(appA, { tabId: 'tab_A' }).init();
      const syncB = new TabSyncManager(appB, { tabId: 'tab_B' }).init();

      appB.activePlaylistId = 'pl_100';

      syncA.broadcast('PLAYLIST_CHANGED', { action: 'deleted', playlistId: 'pl_100' });
      await waitTicks(15);

      expect(appB._sidebarLoaded).toBeGreaterThan(0);
      expect(appB.activePlaylistId).not.toBe('pl_100');
      expect(appB.activePlaylistId).toBe('favorites'); // Deleted active playlist opens favorites view

      syncA.close();
      syncB.close();
    });

    it('enforces single-active-player arbitration: PLAYBACK_STARTED on Tab B pauses Tab A', async () => {
      const syncA = new TabSyncManager(appA, { tabId: 'tab_A' }).init();
      const syncB = new TabSyncManager(appB, { tabId: 'tab_B' }).init();

      // Tab A is currently playing
      appA.audio.isPlaying = true;
      let tabAPaused = false;
      appA.audio.pause = () => {
        appA.audio.isPlaying = false;
        tabAPaused = true;
      };

      // Tab B starts playback
      syncB.broadcast('PLAYBACK_STARTED', { trackId: 'track_beta' });
      await waitTicks(15);

      expect(tabAPaused).toBe(true);
      expect(appA.audio.isPlaying).toBe(false);
      expect(appA._playPauseUI).toBe(false);

      syncA.close();
      syncB.close();
    });

    it('propagates SYNC_COMPLETED across tabs to refresh revision and sidebar', async () => {
      const syncA = new TabSyncManager(appA, { tabId: 'tab_A' }).init();
      const syncB = new TabSyncManager(appB, { tabId: 'tab_B' }).init();

      let updatedRev = 0;
      appB.db.setServerRevision = async (r) => { updatedRev = r; };

      syncA.broadcast('SYNC_COMPLETED', { revision: 45, strategy: 'delta_sync' });
      await waitTicks(15);

      expect(updatedRev).toBe(45);
      expect(appB._sidebarLoaded).toBeGreaterThan(0);
      expect(appB._favoritesCountUpdated).toBeGreaterThan(0);

      syncA.close();
      syncB.close();
    });

    it('handles SecurityError gracefully when BroadcastChannel is blocked in sandbox/private mode', () => {
      const brokenGlobal = {
        BroadcastChannel: function() {
          const err = new Error('The operation is insecure.');
          err.name = 'SecurityError';
          throw err;
        }
      };

      const origBC = global.BroadcastChannel;
      try {
        global.BroadcastChannel = brokenGlobal.BroadcastChannel;
        const manager = new TabSyncManager(appA).init();

        expect(manager.channel).toBe(null);
        // Broadcasting should be a silent no-op without throwing
        expect(() => manager.broadcast('LIKE_CHANGED', {})).not.toThrow();
        expect(() => manager.close()).not.toThrow();
      } finally {
        global.BroadcastChannel = origBC;
      }
    });
  });

})(typeof window !== 'undefined' ? window : globalThis);
