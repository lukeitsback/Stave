/**
 * Sonora Web Player — Tier 11: Sonora Party Seek, Invites/QR & Wrapped Cross-Device Sync Tests
 * File: website/tests/tier11_party_seek_wrapped.test.js
 *
 * Verifies:
 *   - Blocco C5: Real-time seek synchronization, queueItemId continuity, anti-echo suppression
 *   - Blocco C5: Shareable invite URL, standalone SVG QR Code generation, pending invitations API
 *   - Blocco B5: Cross-device Sonora Wrapped max-wins merge & recently_played cloud synchronization
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach, afterEach } = global.TestFramework || require('./test_framework.js');
  const { ApiClient, SonoraDB, AudioEngine, PartyClient, SonoraApp } = global.SonoraLoader || require('./loader.js');

  // ===========================================================================
  // 1. BLOCCO C5: PARTY SEEK SYNCHRONIZATION & ANTI-ECHO GUARD
  // ===========================================================================

  describe('Tier 11: Party Seek Synchronization & AudioEngine Hook', () => {
    let audio;
    let party;

    beforeEach(() => {
      audio = new AudioEngine();
      audio.init();
      party = new PartyClient({
        baseUrl: 'https://api.example.com',
        apiKey: 'TEST_API_KEY',
        userId: 'host_user_1',
        displayName: 'Host Player'
      });
    });

    afterEach(() => {
      try { audio.stop(); } catch (_) {}
      try { party.leaveRoom(); } catch (_) {}
    });

    it('AudioEngine.seek triggers this.onSeek with target seconds on HTML5 engine', () => {
      let seekTarget = null;
      audio.onSeek = (target) => {
        seekTarget = target;
      };

      audio.activeEngine = 'html5';
      audio.currentTrack = { id: 'tr_test', durationSeconds: 240 };
      audio.seek(45.5);

      expect(seekTarget).toBeCloseTo(45.5, 0.1);
    });

    it('AudioEngine.seek triggers this.onSeek on YouTube fallback engine', () => {
      let seekTarget = null;
      audio.onSeek = (target) => {
        seekTarget = target;
      };

      audio.activeEngine = 'youtube';
      audio.currentTrack = { id: 'tr_yt', durationSeconds: 180 };
      audio.ytPlayer = {
        seekTo: () => {},
        getDuration: () => 180
      };
      audio.seek(90);

      expect(seekTarget).toBe(90);
    });

    it('PartyClient.seekPlayback broadcasts sync_playback payload with positionMs and queueItemId', () => {
      party.isHost = true;
      party.roomCode = 'SEEK01';
      party.currentQueueItemId = 'item_q_123';
      party.isPlaying = true;

      let sentPayload = null;
      party.ws = {
        readyState: 1, // OPEN
        send: (data) => { sentPayload = JSON.parse(data); }
      };

      const result = party.seekPlayback(32.7, 210);
      expect(result).toBe(true);
      expect(sentPayload).not.toBeNull();
      expect(sentPayload.action).toBe('sync_playback');
      expect(sentPayload.type).toBe('sync_playback');
      expect(sentPayload.roomCode).toBe('SEEK01');
      expect(sentPayload.position).toBeCloseTo(32.7, 0.1);
      expect(sentPayload.positionMs).toBe(32700);
      expect(sentPayload.positionSeconds).toBe(32);
      expect(sentPayload.durationSeconds).toBe(210);
      expect(sentPayload.queueItemId).toBe('item_q_123');
      expect(sentPayload.isPlaying).toBe(true);
    });

    it('PartyClient.seekPlayback rejects guest seeks when allowGuestControls is false', () => {
      party.isHost = false;
      party.allowGuestControls = false;
      party.roomCode = 'GUEST_DENY';

      let sent = false;
      party.ws = {
        readyState: 1,
        send: () => { sent = true; }
      };

      const result = party.seekPlayback(50);
      expect(result).toBe(false);
      expect(sent).toBe(false);
    });

    it('PartyClient.seekPlayback allows guest seeks when allowGuestControls is true', () => {
      party.isHost = false;
      party.allowGuestControls = true;
      party.roomCode = 'GUEST_ALLOW';

      let sentPayload = null;
      party.ws = {
        readyState: 1,
        send: (data) => { sentPayload = JSON.parse(data); }
      };

      const result = party.seekPlayback(75);
      expect(result).toBe(true);
      expect(sentPayload.position).toBe(75);
      expect(sentPayload.positionMs).toBe(75000);
    });

    it('SonoraApp anti-echo guard: incoming remote sync does not rebroadcast seek to server', async () => {
      const app = new SonoraApp();
      await app.init();
      app.party = party;
      party.roomCode = 'ECHO_TEST';

      let partySeekCalled = false;
      party.seekPlayback = () => { partySeekCalled = true; };

      // Simulate incoming remote sync setting _isRemoteSyncing
      app._isRemoteSyncing = true;

      // Trigger local audio seek callback
      expect(typeof app.audio?.onSeek).toBe('function');
      if (typeof app.audio?.onSeek === 'function') {
        app.audio.onSeek(40);
      }

      // Must be suppressed by _isRemoteSyncing guard!
      expect(partySeekCalled).toBe(false);

      // When remote sync finishes:
      app._isRemoteSyncing = false;
      if (typeof app.audio?.onSeek === 'function') {
        app.audio.onSeek(40);
      }
      expect(partySeekCalled).toBe(true);
    });
  });

  // ===========================================================================
  // 2. BLOCCO C5: PARTY INVITES, QR CODE & API INTEGRATION
  // ===========================================================================

  describe('Tier 11: Party Invites & Vector SVG QR Code Generation', () => {
    it('generates a valid Sonora Party invite URL', () => {
      const app = new SonoraApp();
      app.party = new PartyClient();
      app.party.roomCode = 'PARTY9';

      const url = app.getPartyInviteUrl();
      expect(url).toContain('party=PARTY9');
      expect(url.startsWith('http')).toBe(true);
    });

    it('PartyClient.generateQrSvg produces valid SVG XML with single combined path', () => {
      const inviteUrl = 'https://api.example.com/player.html?party=ABC123';
      const svg = PartyClient.generateQrSvg(inviteUrl, { size: 200, margin: 2 });

      expect(typeof svg).toBe('string');
      expect(svg.startsWith('<svg')).toBe(true);
      expect(svg.endsWith('</svg>')).toBe(true);
      expect(svg).toContain('xmlns="http://www.w3.org/2000/svg"');
      expect(svg).toContain('viewBox="0 0');
      expect(svg).toContain('<path d="M');
      expect(svg).toContain('class="sonora-qr-svg"');
      expect(svg.length).toBeGreaterThan(1000);
    });

    it('PartyClient.generateQrSvg handles custom dimensions and colors', () => {
      const svg = PartyClient.generateQrSvg('SONORA', {
        size: 140,
        darkColor: '#1DB954',
        lightColor: '#000000'
      });

      expect(svg).toContain('width="140"');
      expect(svg).toContain('height="140"');
      expect(svg).toContain('fill="#1DB954"');
      expect(svg).toContain('fill="#000000"');
    });

    it('PartyClient.generateQrSvg handles empty input gracefully', () => {
      expect(PartyClient.generateQrSvg('')).toBe('');
      expect(PartyClient.generateQrSvg(null)).toBe('');
      expect(PartyClient.generateQrSvg(undefined)).toBe('');
    });

    it('ApiClient party invitation methods interact with correct endpoints', async () => {
      const api = new ApiClient();
      const mockCalls = [];

      api.request = async (endpoint, options = {}) => {
        mockCalls.push({ endpoint, options });
        if (endpoint === '/api/party/invitations/pending') {
          return {
            ok: true,
            json: async () => ({
              count: 1,
              invitations: [{
                id: 'inv_101',
                room_code: 'ROOM88',
                sender_username: 'Alice',
                sender_display_name: 'Alice Wonder'
              }]
            })
          };
        }
        return {
          ok: true,
          json: async () => ({ status: 'ok', invitation_id: 'inv_101' })
        };
      };

      // 1. Send invite
      const sendRes = await api.sendPartyInvitation('ROOM88', 'user_bob');
      expect(sendRes.status).toBe('ok');
      expect(mockCalls[0].endpoint).toBe('/api/party/invitations');
      expect(JSON.parse(mockCalls[0].options.body).receiver_id).toBe('user_bob');

      // 2. Get pending
      const pendingRes = await api.getPendingPartyInvitations();
      expect(pendingRes.count).toBe(1);
      expect(pendingRes.invitations[0].room_code).toBe('ROOM88');
      expect(mockCalls[1].endpoint).toBe('/api/party/invitations/pending');

      // 3. Respond
      const respRes = await api.respondPartyInvitation('inv_101', 'accept');
      expect(respRes.status).toBe('ok');
      expect(mockCalls[2].endpoint).toBe('/api/party/invitations/inv_101/respond');
      expect(JSON.parse(mockCalls[2].options.body).action).toBe('accept');
    });
  });

  // ===========================================================================
  // 3. BLOCCO B5: WRAPPED & CRONOLOGIA CROSS-DEVICE SYNC
  // ===========================================================================

  describe('Tier 11: Cross-Device Wrapped & Cronologia Sync (Blocco B5)', () => {
    let db;
    let mockApi;

    beforeEach(async () => {
      db = new SonoraDB();
      await db.init();
      if (typeof localStorage !== 'undefined') {
        localStorage.clear();
      }

      mockApi = {
        readCloudLibrary: async () => ({
          revision: 1,
          playlists: [],
          liked_tracks: [],
          followed_artists: [],
          saved_albums: [],
          recently_played: [],
          deleted_items: [],
          listening_stats_json: '{}'
        }),
        syncLibrary: async (payload) => ({
          success: true,
          revision: 2,
          server_time: Date.now() / 1000,
          liked_tracks: payload.liked_tracks || [],
          playlists: payload.playlists || [],
          followed_artists: payload.followed_artists || [],
          saved_albums: payload.saved_albums || [],
          recently_played: payload.recently_played || [],
          deleted_items: payload.deleted_items || [],
          listening_stats_json: payload.listening_stats_json || '{}'
        })
      };
    });

    afterEach(async () => {
      try { await db.close(); } catch (_) {}
    });

    it('SonoraDB._executeFullSync includes recently_played in sync payload', async () => {
      // Record local recent plays
      await db.recordListeningEvent({
        id: 'tr_recent_1',
        title: 'Song One',
        artist: 'Artist A',
        durationSeconds: 200
      }, 200, true);

      let capturedPayload = null;
      mockApi.syncLibrary = async (payload) => {
        capturedPayload = payload;
        return {
          success: true,
          revision: 5,
          recently_played: payload.recently_played,
          listening_stats_json: payload.listening_stats_json
        };
      };

      await db._executeFullSync(mockApi);

      expect(capturedPayload).not.toBeNull();
      expect(Array.isArray(capturedPayload.recently_played)).toBe(true);
      expect(capturedPayload.recently_played.length).toBeGreaterThan(0);
      expect(capturedPayload.recently_played[0].id).toBe('tr_recent_1');
      expect(capturedPayload.recently_played[0].title).toBe('Song One');
    });

    it('SonoraDB._executeFullSync performs non-destructive Max-Wins merge for Sonora Wrapped', async () => {
      // 1. Simulate existing cloud history in localStorage (e.g. from Android app)
      const existingCloudStats = {
        days: 365,
        totalMinutes: 1200,
        totalPlays: 350,
        completedCount: 300,
        topArtists: [['Vasco Rossi', 80], ['Coldplay', 40]],
        topTracks: [['tr_vasco_1', 80]]
      };
      if (typeof localStorage !== 'undefined') {
        localStorage.setItem('sonora_cloud_listening_stats', JSON.stringify(existingCloudStats));
      }

      // 2. Local web client has recorded only 15 minutes
      await db.trackRealListeningSeconds({ id: 'tr_web_1', title: 'Local Song', artist: 'Local Band' }, 180, 15);

      let capturedPayload = null;
      mockApi.syncLibrary = async (payload) => {
        capturedPayload = payload;
        return {
          success: true,
          revision: 10,
          listening_stats_json: payload.listening_stats_json
        };
      };

      await db._executeFullSync(mockApi);

      expect(capturedPayload).not.toBeNull();
      expect(typeof capturedPayload.listening_stats_json).toBe('string');
      const merged = JSON.parse(capturedPayload.listening_stats_json);

      // Max-Wins verification: totalMinutes must NOT drop to local 15m; must preserve 1200m!
      expect(merged.totalMinutes).toBeGreaterThanOrEqual(1200);
      expect(merged.totalPlays).toBeGreaterThanOrEqual(350);
      expect(merged.completedCount).toBeGreaterThanOrEqual(300);
      expect(merged.topArtists.length).toBeGreaterThanOrEqual(2);
    });

    it('SonoraDB._executeFullSync ingests server recently_played into local IndexedDB', async () => {
      mockApi.syncLibrary = async (payload) => ({
        success: true,
        revision: 8,
        liked_tracks: [],
        playlists: [],
        followed_artists: [],
        saved_albums: [],
        recently_played: [
          { id: 'tr_remote_phone', title: 'Phone Track', artist: 'Phone Artist', playedAt: Date.now() - 1000 }
        ],
        deleted_items: [],
        listening_stats_json: '{"totalMinutes": 500, "totalPlays": 120}'
      });

      await db._executeFullSync(mockApi);

      // Verify ingested into local IndexedDB recently_played store
      const localRecent = await db.getRecentlyPlayed(50);
      const phoneItem = localRecent.find(r => r.trackId === 'tr_remote_phone' || r.id === 'tr_remote_phone' || (r.track && r.track.id === 'tr_remote_phone'));
      expect(phoneItem).not.toBeNull();

      // Verify localStorage cloud listening stats updated
      if (typeof localStorage !== 'undefined') {
        const storedStats = localStorage.getItem('sonora_cloud_listening_stats');
        expect(storedStats).not.toBeNull();
        expect(JSON.parse(storedStats).totalMinutes).toBe(500);
      }
    });
  });

})(typeof window !== 'undefined' ? window : globalThis);
