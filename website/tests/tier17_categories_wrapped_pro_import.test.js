/**
 * Sonora Web Player — Tier 17 Test Suite
 * File: website/tests/tier17_categories_wrapped_pro_import.test.js
 *
 * Validates:
 *   1. Category Exploration Pages (openCategoryView, hash routing #category/..., hero rendering, Deezer tracks & playlists)
 *   2. Sonora Wrapped & Android Listening Stats Bidirectional Cloud Sync
 *   3. Sonora PRO Code Redemption (dedicated modal, multi-input fallback, error/success toasts, tier upgrade)
 *   4. Universal Playlist Importer (dedicated modal, tab switching, URL import, file import, cloud sync)
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach } = require('./test_framework.js');
  const { setupMockEnvironment } = require('./mock_env.js');

  describe('Tier 17: Search Categories, Wrapped Sync, Pro Redeem & Playlist Import', () => {
    let app;
    let ApiClient;
    let AudioEngine;
    let SonoraDB;

    beforeEach(async () => {
      setupMockEnvironment(global);
      const apiMod = require('../js/api.js');
      ApiClient = apiMod.ApiClient || apiMod;
      const audioMod = require('../js/audio.js');
      AudioEngine = audioMod.AudioEngine || audioMod;
      const dbMod = require('../js/db.js');
      SonoraDB = dbMod.SonoraDB || dbMod;
      const { SonoraApp } = require('../js/app.js');

      app = new SonoraApp();
      app.api = new ApiClient({ baseUrl: 'https://api.example.com', apiKey: 'test_key' });
      app.db = new SonoraDB();
      await app.db.init();
      app.audio = new AudioEngine();
      app.audio.init(new Audio());

      document.body.innerHTML = `
        <!-- Views -->
        <div id="view-discover"></div>
        <div id="view-search" class="hidden"></div>
        <div id="view-library" class="hidden"></div>
        <div id="view-lyrics" class="hidden"></div>
        <div id="view-party" class="hidden"></div>
        <div id="view-community" class="hidden"></div>
        <div id="view-user-profile" class="hidden"></div>
        <div id="view-wrapped" class="hidden"></div>
        <div id="view-settings" class="hidden"></div>
        <div id="view-artist" class="hidden"></div>
        <div id="view-album" class="hidden"></div>
        <div id="view-category" class="hidden">
          <div id="category-hero-bg"></div>
          <span id="category-type-badge"></span>
          <h1 id="category-title"></h1>
          <p id="category-subtitle"></p>
          <i id="category-hero-icon"></i>
          <span id="category-tracks-count"></span>
          <span id="category-playlists-count"></span>
          <div id="category-tracks-list"></div>
          <div id="category-playlists-grid"></div>
        </div>

        <!-- Sidebar Navigation Buttons -->
        <button id="nav-discover" class="nav-link-btn"></button>
        <button id="nav-search" class="nav-link-btn"></button>
        <button id="nav-party" class="nav-link-btn"></button>
        <button id="nav-community" class="nav-link-btn"></button>
        <button id="nav-library" class="nav-link-btn"></button>
        <button id="nav-wrapped" class="nav-link-btn"></button>
        <button id="nav-settings" class="nav-link-btn"></button>

        <!-- Pro Redeem Modal -->
        <div id="pro-redeem-modal-overlay" class="hidden">
          <input id="modal-pro-code-input" value="">
          <button id="btn-modal-redeem-pro"></button>
        </div>

        <!-- Hidden Auth Modal input (the previous bug source) -->
        <div id="auth-modal-overlay" class="hidden">
          <input id="redeem-pro-code-input" value="">
        </div>

        <!-- Settings Pro input -->
        <input id="pro-code-input" value="">

        <!-- Import Playlist Modal -->
        <div id="import-playlist-modal-overlay" class="hidden">
          <button id="import-tab-url-btn"></button>
          <button id="import-tab-file-btn"></button>
          <div id="import-panel-url">
            <input id="modal-import-url-input" value="">
            <button id="btn-modal-import-url"></button>
          </div>
          <div id="import-panel-file" class="hidden">
            <input id="modal-playlist-file-input" type="file">
          </div>
        </div>

        <!-- Settings Import input -->
        <input id="import-url-input" value="">

        <!-- Auth UI elements -->
        <div id="auth-user-display"></div>
        <div id="auth-email-display"></div>
        <span id="auth-tier-badge"></span>
        <div id="user-avatar-initials"></div>
        <img id="user-avatar-img">
        <div id="auth-pro-badge" class="hidden"></div>
      `;

      // In Node mock environment, initialize classList sets corresponding to HTML classes
      document.getElementById('view-category').classList.add('hidden');
      document.getElementById('pro-redeem-modal-overlay').classList.add('hidden');
      document.getElementById('import-playlist-modal-overlay').classList.add('hidden');
      document.getElementById('import-panel-url').classList.remove('hidden');
      document.getElementById('import-panel-file').classList.add('hidden');
    });

    // -------------------------------------------------------------------------
    // 1. CATEGORY EXPLORATION PAGES
    // -------------------------------------------------------------------------
    it('openCategoryView opens category exploration view with hero, tracks, and curated playlists', async () => {
      // Mock Deezer API responses
      app.api.getDeezer = async (endpoint, params) => {
        if (endpoint === 'search') {
          return {
            data: [
              { id: '101', title: 'Song HipHop 1', artist: { id: 1, name: 'Artist 1' }, album: { id: 1, title: 'Album 1' }, duration: 200 },
              { id: '102', title: 'Song HipHop 2', artist: { id: 2, name: 'Artist 2' }, album: { id: 2, title: 'Album 2' }, duration: 180 }
            ]
          };
        }
        if (endpoint === 'search/playlist') {
          return {
            data: [
              { id: '501', title: 'Hip Hop Bangers', nb_tracks: 50, user: { name: 'Curator' } }
            ]
          };
        }
        return { data: [] };
      };

      await app.openCategoryView('Hip Hop', null, false);

      expect(app.currentView).toBe('category');

      const title = document.getElementById('category-title').textContent;
      expect(title).toBe('Hip Hop');

      const badge = document.getElementById('category-type-badge').textContent;
      expect(badge).toBe('GENERE MUSICALE');

      const tracksList = document.getElementById('category-tracks-list');
      expect(tracksList.innerHTML.includes('Song HipHop 1')).toBe(true);
      expect(tracksList.innerHTML.includes('Song HipHop 2')).toBe(true);

      const playlistsGrid = document.getElementById('category-playlists-grid');
      expect(playlistsGrid.innerHTML.includes('Hip Hop Bangers')).toBe(true);

      // Verify category tracks were cached on the instance
      expect(app._currentCategoryTracks).toBeDefined();
      expect(app._currentCategoryTracks.length).toBe(2);

      // Test playback of category tracks
      let playedTrack = null;
      app.playTrack = (track) => { playedTrack = track; };
      app.playCategoryTrackAt(1);
      expect(playedTrack).toBeDefined();
      expect(playedTrack.title).toBe('Song HipHop 2');
    });

    it('_viewFromHash parses #category/Rock%20%26%20Indie properly', () => {
      window.location.hash = '#category/Rock%20%26%20Indie';
      const parsed = app._viewFromHash();
      expect(parsed).toBeDefined();
      expect(parsed.view).toBe('category');
      expect(parsed.data.categoryName).toBe('Rock & Indie');
    });

    // -------------------------------------------------------------------------
    // 2. SONORA WRAPPED & ANDROID CLOUD STATS SYNC
    // -------------------------------------------------------------------------
    it('merges cloud listening stats from Android and reflects them in Wrapped view', async () => {
      const androidCloudStats = {
        totalListeningSeconds: 12000,
        totalPlays: 45,
        completedCount: 38,
        skipCount: 3,
        tracks: {
          'and_trk_1': {
            trackId: 'and_trk_1',
            title: 'Android Song 1',
            artist: 'Mobile Artist',
            coverUrl: 'https://cover.jpg',
            playCount: 15,
            listenedSeconds: 4500,
            durationSeconds: 300,
            lastPlayed: Date.now() - 3600000
          }
        },
        days: {
          '2026-11-01': 55
        },
        topArtists: [['Mobile Artist', 15]],
        topTracks: [{ trackId: 'and_trk_1', playCount: 15 }]
      };

      await app.db._mergeAndPersistCloudListeningStats(androidCloudStats);

      const stats = await app.db.getListeningStats(7);
      expect(stats.totalPlays >= 45).toBe(true);
      expect(stats.totalMinutes >= 200).toBe(true);
      expect(stats.topArtists.length > 0).toBe(true);
      expect(stats.topArtists[0][0]).toBe('Mobile Artist');

      const topTracks = await app.db.getTopTracks(5, 7);
      expect(topTracks.length > 0).toBe(true);
      expect(topTracks[0].title).toBe('Android Song 1');
      expect(topTracks[0].artist).toBe('Mobile Artist');

      // Render Wrapped view and verify Android stats appear
      await app.renderWrappedView(7, false);
      const container = document.getElementById('view-wrapped');
      expect(container.innerHTML.includes('Android Song 1')).toBe(true);
      expect(container.innerHTML.includes('Mobile Artist')).toBe(true);
      expect(container.innerHTML.includes('BRANO #1 PIÙ ASCOLTATO')).toBe(true);
      expect(container.innerHTML.includes('Sincronizza App')).toBe(true);

      // Verify playing top track from cloud
      let playedTop = null;
      app.playTrack = (t) => { playedTop = t; };
      await app.playTopTrack('and_trk_1');
      expect(playedTop).toBeDefined();
      expect(playedTop.title).toBe('Android Song 1');
    });

    // -------------------------------------------------------------------------
    // 3. SONORA PRO REDEMPTION BUTTON & MODAL
    // -------------------------------------------------------------------------
    it('openRedeemProModal and closeRedeemProModal toggle modal visibility correctly', () => {
      const modal = document.getElementById('pro-redeem-modal-overlay');
      expect(modal.classList.contains('hidden')).toBe(true);

      app.openRedeemProModal();
      expect(modal.classList.contains('hidden')).toBe(false);

      app.closeRedeemProModal();
      expect(modal.classList.contains('hidden')).toBe(true);
    });

    it('redeemProCode successfully redeems license from modal without being blocked by empty auth input', async () => {
      // Authenticate user
      app.api.user = { id: 'usr_test', username: 'TestUser', account_tier: 'free', is_pro: false };
      app.api.token = 'dummy_access_token';

      let redeemCalledWith = null;
      app.api.redeemPro = async (code) => {
        redeemCalledWith = code;
        app.api.user.account_tier = 'pro';
        app.api.user.is_pro = true;
        return { success: true, message: 'Attivata con successo' };
      };

      app.openRedeemProModal();
      const modalInput = document.getElementById('modal-pro-code-input');
      modalInput.value = 'SONORA-VIP-2026';

      await app.redeemProCode();

      expect(redeemCalledWith).toBe('SONORA-VIP-2026');
      const modal = document.getElementById('pro-redeem-modal-overlay');
      expect(modal.classList.contains('hidden')).toBe(true);

      const tierBadge = document.getElementById('auth-tier-badge');
      expect(tierBadge.textContent.includes('PRO')).toBe(true);
    });

    it('redeemProCode shows error toast when code is empty', async () => {
      let toastMsg = null;
      let toastType = null;
      app._showToast = (msg, type) => { toastMsg = msg; toastType = type; };

      document.getElementById('modal-pro-code-input').value = '';
      document.getElementById('pro-code-input').value = '';
      document.getElementById('redeem-pro-code-input').value = '';

      await app.redeemProCode('');
      expect(toastType).toBe('error');
      expect(toastMsg.includes('codice licenza')).toBe(true);
    });

    // -------------------------------------------------------------------------
    // 4. UNIVERSAL PLAYLIST IMPORTER
    // -------------------------------------------------------------------------
    it('openImportPlaylistModal and switchImportTab toggle modal and tabs', () => {
      const modal = document.getElementById('import-playlist-modal-overlay');
      expect(modal.classList.contains('hidden')).toBe(true);

      app.openImportPlaylistModal();
      expect(modal.classList.contains('hidden')).toBe(false);

      const urlPanel = document.getElementById('import-panel-url');
      const filePanel = document.getElementById('import-panel-file');
      expect(urlPanel.classList.contains('hidden')).toBe(false);
      expect(filePanel.classList.contains('hidden')).toBe(true);

      app.switchImportTab('file');
      expect(urlPanel.classList.contains('hidden')).toBe(true);
      expect(filePanel.classList.contains('hidden')).toBe(false);

      app.closeImportPlaylistModal();
      expect(modal.classList.contains('hidden')).toBe(true);
    });

    it('importExternalUrl imports tracks, saves playlist, and closes modal', async () => {
      app.api.importExternalUrl = async (url) => {
        return {
          title: 'Top Hits 2026',
          tracks: [
            { title: 'Track Alpha', artist: 'Artist One', durationSeconds: 210 },
            { title: 'Track Beta', artist: 'Artist Two', durationSeconds: 195 }
          ]
        };
      };

      app.openImportPlaylistModal();
      const modalInput = document.getElementById('modal-import-url-input');
      modalInput.value = 'https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M';

      await app.importExternalUrl();

      const modal = document.getElementById('import-playlist-modal-overlay');
      expect(modal.classList.contains('hidden')).toBe(true);

      const playlists = await app.db.getUserPlaylists();
      const imported = playlists.find(p => p.title === 'Top Hits 2026');
      expect(imported).toBeDefined();
      expect(imported.tracks.length).toBe(2);
      expect(imported.tracks[0].title).toBe('Track Alpha');
    });
  });
})(typeof window !== 'undefined' ? window : globalThis);
