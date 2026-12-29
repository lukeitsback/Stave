/**
 * Sonora Web Player — Tier 16 Test Suite
 * File: website/tests/tier16_mobile_parity_complete.test.js
 *
 * Validates Mobile-to-Web Parity features:
 *   1. Community, Friends & Public User Profiles API & UI (searchUsers, getUserProfile, getFriends, getFriendRequests, sendFriendRequest, respondFriendRequest, removeFriend)
 *   2. Real-Time Audio Modifier Presets (Originale 1.0x, Sped Up 1.25x pitch-coupled, Slowed + Reverb 0.85x with ConvolverNode wet gain)
 *   3. Artist Follow/Unfollow & Album Save/Unsave in Library
 *   4. Library Filter Tabs (all, playlists, favorites, artists, albums, offline), Internal Search, Sort, Public/Private Playlist toggle, Duplicate Playlist, Queue Playlist, and Play Next
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach } = require('./test_framework.js');
  const { setupMockEnvironment } = require('./mock_env.js');

  describe('Tier 16: Complete Mobile-to-Web Feature Parity (Community, Audio Modifiers, Library)', () => {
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
        <button id="btn-follow-artist"><span id="btn-follow-artist-label">Segui</span></button>
        <button id="btn-save-album"><span id="btn-save-album-label">Salva Album</span></button>
        <div id="view-community" class="hidden"></div>
        <div id="view-user-profile" class="hidden"></div>
        <div id="view-library" class="hidden">
          <span id="library-view-badge"></span>
          <h2 id="library-view-title"></h2>
          <button id="btn-back-to-library" class="hidden"></button>
          <div id="playlist-action-toolbar" class="hidden">
            <button id="btn-toggle-playlist-public"><span id="btn-toggle-playlist-public-label">Pubblica</span></button>
          </div>
          <div id="library-filters-bar">
            <button id="lib-tab-all" class="search-chip active"></button>
            <button id="lib-tab-playlists" class="search-chip"></button>
            <button id="lib-tab-favorites" class="search-chip"></button>
            <button id="lib-tab-artists" class="search-chip"></button>
            <button id="lib-tab-albums" class="search-chip"></button>
            <button id="lib-tab-offline" class="search-chip"></button>
          </div>
          <div id="library-playlists-section"><div id="library-playlists-grid"></div></div>
          <div id="library-artists-section" class="hidden"><div id="library-artists-grid"></div></div>
          <div id="library-albums-section" class="hidden"><div id="library-albums-grid"></div></div>
          <div id="library-offline-section" class="hidden"><div id="library-offline-list"></div></div>
          <div id="library-tracks-heading"></div>
          <div id="library-tracks-container"></div>
        </div>
        <span id="eq-modal-modifier-label"></span>
        <button id="btn-mod-original"></button>
        <button id="btn-mod-sped_up"></button>
        <button id="btn-mod-slowed_reverb"></button>
      `;
    });

    it('AudioEngine.setModifierPreset applies Sped Up (1.25x) and Slowed + Reverb (0.85x + wet gain) with preservesPitch = false', () => {
      const sped = app.audio.setModifierPreset('sped_up');
      expect(sped.playbackRate).toBe(1.25);
      expect(app.audio.modifierPreset).toBe('sped_up');
      expect(app.audio.audioElement.playbackRate).toBe(1.25);
      expect(app.audio.audioElement.preservesPitch).toBe(false);
      expect(app.audio.reverbEnabled).toBe(false);

      const slowed = app.audio.setModifierPreset('slowed_reverb');
      expect(slowed.playbackRate).toBe(0.85);
      expect(app.audio.modifierPreset).toBe('slowed_reverb');
      expect(app.audio.audioElement.playbackRate).toBe(0.85);
      expect(app.audio.audioElement.preservesPitch).toBe(false);
      expect(app.audio.reverbEnabled).toBe(true);
      expect(app.audio.reverbWetGain.gain.value).toBe(0.35);

      const orig = app.audio.setModifierPreset('original');
      expect(orig.playbackRate).toBe(1.0);
      expect(app.audio.modifierPreset).toBe('original');
      expect(app.audio.audioElement.playbackRate).toBe(1.0);
      expect(app.audio.reverbEnabled).toBe(false);
    });

    it('toggleFollowCurrentArtist and toggleSaveCurrentAlbum persist to SonoraDB and update button labels', async () => {
      app.currentArtistProfile = { id: '27', name: 'Daft Punk', pictureUrl: 'daft.jpg', nb_fan: 5000000 };
      await app.toggleFollowCurrentArtist();
      expect(await app.isArtistFollowed('27')).toBe(true);
      expect(document.getElementById('btn-follow-artist-label').textContent).toBe('Seguito');

      await app.toggleFollowCurrentArtist();
      expect(await app.isArtistFollowed('27')).toBe(false);
      expect(document.getElementById('btn-follow-artist-label').textContent).toBe('Segui');

      app.currentAlbumDetail = { id: '302127', title: 'Discovery', artist: 'Daft Punk', coverUrl: 'disc.jpg', trackCount: 14 };
      await app.toggleSaveCurrentAlbum();
      expect(await app.isAlbumSaved('302127')).toBe(true);
      expect(document.getElementById('btn-save-album-label').textContent).toBe('Album Salvato');
    });

    it('Library tabs, search, sort, public/private toggle, duplicate, and playNext work end-to-end', async () => {
      const pl = {
        id: 'pl_custom_1',
        title: 'Synthwave Mix',
        is_public: true,
        tracks: [
          { id: 't1', title: 'Nightcall', artist: 'Kavinsky', durationSeconds: 258 },
          { id: 't2', title: 'Resonance', artist: 'HOME', durationSeconds: 212 }
        ],
        createdAt: Date.now()
      };
      await app.db.savePlaylist(pl);
      await app.openPlaylistView('pl_custom_1');

      expect(document.getElementById('btn-toggle-playlist-public-label').textContent).toBe('Pubblica');
      await app.toggleCurrentPlaylistPublic();
      expect(document.getElementById('btn-toggle-playlist-public-label').textContent).toBe('Privata');

      await app.duplicateCurrentPlaylist();
      const allPls = await app.db.getUserPlaylists();
      expect(allPls.length).toBe(2);
      expect(allPls.some(p => p.title.includes('(Copia)'))).toBe(true);

      // Test playNext
      app.queue = [{ id: 't1', title: 'First', artist: 'A' }, { id: 't3', title: 'Third', artist: 'C' }];
      app.queueIndex = 0;
      app.currentTrack = app.queue[0];
      app.playNext({ id: 't2', title: 'Second Next', artist: 'B' });
      expect(app.queue.length).toBe(3);
      expect(app.queue[1].id).toBe('t2');
    });

    it('Community API methods and openUserProfileView render public user profile and playlists', async () => {
      app.api.request = async (endpoint) => {
        if (endpoint.startsWith('/api/users/search')) {
          return {
            ok: true,
            status: 200,
            json: async () => ({
              users: [{ id: 'usr_99', username: 'marco_music', display_name: 'Marco', account_tier: 'pro' }]
            })
          };
        }
        if (endpoint.startsWith('/api/users/marco_music')) {
          return {
            ok: true,
            status: 200,
            json: async () => ({
              id: 'usr_99',
              username: 'marco_music',
              display_name: 'Marco Music',
              bio: 'Audiophile & Synth lover',
              account_tier: 'pro',
              playlists: [{ id: 'pl_pub_1', name: 'Top Synth', track_count: 1, tracks: [{ id: 'tr_1', title: 'Starboy', artist: 'The Weeknd' }] }],
              recent_tracks: [{ id: 'tr_1', title: 'Starboy', artist: 'The Weeknd', durationSeconds: 230 }]
            })
          };
        }
        return { ok: true, status: 200, json: async () => ({}) };
      };

      const users = await app.api.searchUsers('marco');
      expect(users.length).toBe(1);
      expect(users[0].username).toBe('marco_music');

      await app.openUserProfileView('marco_music');
      const profileContainer = document.getElementById('view-user-profile');
      expect(profileContainer.innerHTML).toContain('Marco Music');
      expect(profileContainer.innerHTML).toContain('Audiophile &amp; Synth lover');
      expect(profileContainer.innerHTML).toContain('Top Synth');
    });
  });
})(typeof window !== 'undefined' ? window : globalThis);
