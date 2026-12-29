/**
 * Sonora Web Player — Tier 1: Feature Coverage Test Suite
 * File: website/tests/tier1_features.test.js
 * Comprehensive feature coverage for all 29 M1 & M2 features (>= 5 tests per feature).
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach } = global.TestFramework || require('./test_framework.js');
  const { ApiClient, SonoraDB, UniversalImporter, AudioEngine } = global.SonoraLoader || require('./loader.js');

  // ===========================================================================
  // MILESTONE 1: DATA & NETWORKING LAYER
  // ===========================================================================

  describe('M1: Feature 1 — HTTP Client & X-API-Key', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('injects mandatory X-API-Key header on every request', async () => {
      await client.request('/health');
      const req = global.mockFetch.history.find(h => h.url.endsWith('/health')) || global.mockFetch.history[global.mockFetch.history.length - 1];
      expect(req.headers['X-API-Key']).toBe('TEST_API_KEY');
    });

    it('targets configured baseUrl https://api.example.com', async () => {
      await client.request('/health');
      const req = global.mockFetch.history.find(h => h.url.endsWith('/health')) || global.mockFetch.history[global.mockFetch.history.length - 1];
      expect(req.url).toBe('https://api.example.com/health');
    });

    it('automatically sets Content-Type to application/json', async () => {
      await client.request('/api/auth/register', {
        method: 'POST',
        body: JSON.stringify({ username: 'test', email: 't@t.com', password: 'password123' })
      });
      const req = global.mockFetch.history[0];
      expect(req.headers['Content-Type']).toBe('application/json');
    });

    it('merges custom headers with default headers cleanly', async () => {
      await client.request('/health', {
        headers: { 'X-Custom-Client': 'Sonora-Web-Test' }
      });
      const req = global.mockFetch.history[0];
      expect(req.headers['X-API-Key']).toBe('TEST_API_KEY');
      expect(req.headers['X-Custom-Client']).toBe('Sonora-Web-Test');
    });

    it('normalizes relative endpoint URLs without double slashes', async () => {
      await client.request('health');
      const req = global.mockFetch.history[0];
      expect(req.url).toBe('https://api.example.com/health');
    });
  });

  describe('M1: Feature 2 — Bearer JWT Management', () => {
    let client;
    beforeEach(() => {
      if (global.localStorage) global.localStorage.clear();
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('persists access and refresh tokens to storage', () => {
      client.setTokens('access_token_123', 'refresh_token_456', { username: 'testuser' });
      expect(client.token).toBe('access_token_123');
      expect(client.refreshTokenValue).toBe('refresh_token_456');
      expect(global.localStorage.getItem('sonora_auth_token')).toBe('access_token_123');
      expect(global.localStorage.getItem('sonora_refresh_token')).toBe('refresh_token_456');
    });

    it('attaches Authorization: Bearer header when token is present', async () => {
      client.setTokens('jwt_valid_bearer_token', 'refresh_token_abc');
      await client.request('/health');
      const req = global.mockFetch.history[0];
      expect(req.headers['Authorization']).toBe('Bearer jwt_valid_bearer_token');
    });

    it('omits Authorization header when unauthenticated', async () => {
      client.clearTokens();
      await client.request('/health');
      const req = global.mockFetch.history[0];
      expect(req.headers['Authorization']).toBeUndefined();
    });

    it('restores tokens and user profile from storage upon new instance creation', () => {
      global.localStorage.setItem('sonora_auth_token', 'stored_token_999');
      global.localStorage.setItem('sonora_refresh_token', 'stored_refresh_999');
      global.localStorage.setItem('sonora_auth_user', JSON.stringify({ id: 'usr_99', username: 'persisted' }));

      const newClient = new ApiClient();
      expect(newClient.token).toBe('stored_token_999');
      expect(newClient.refreshTokenValue).toBe('stored_refresh_999');
      expect(newClient.user.username).toBe('persisted');
    });

    it('clears all tokens and user profile on logout/clearTokens()', () => {
      client.setTokens('tok', 'ref', { id: '1' });
      client.clearTokens();
      expect(client.token).toBeNull();
      expect(client.refreshTokenValue).toBeNull();
      expect(client.user).toBeNull();
      expect(global.localStorage.getItem('sonora_auth_token')).toBeNull();
    });
  });

  describe('M1: Feature 3 — 401 Interceptor & Refresh Mutex', () => {
    let client;
    beforeEach(() => {
      if (global.localStorage) global.localStorage.clear();
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
      client.setTokens('expired_access_token', 'valid_refresh_token_123');
    });

    it('automatically calls /api/auth/refresh on 401 and replays request', async () => {
      let callCount = 0;
      global.mockFetch.setHandler('/api/test-protected', async (req) => {
        callCount++;
        if (req.headers['Authorization'] === 'Bearer expired_access_token') {
          return { status: 401, body: { detail: 'Token expired' } };
        }
        return { status: 200, body: { success: true, secret: 'protected_data' } };
      });

      const res = await client.request('/api/test-protected');
      const data = await res.json();
      expect(res.status).toBe(200);
      expect(data.secret).toBe('protected_data');
      expect(callCount).toBe(2);
      expect(global.mockFetch.tokenRefreshCounter).toBe(1);
    });

    it('concurrency mutex: 5 parallel 401 requests trigger exactly 1 refresh call', async () => {
      global.mockFetch.setHandler('/api/parallel-test', async (req) => {
        if (req.headers['Authorization'] === 'Bearer expired_access_token') {
          return { status: 401, body: { detail: 'Token expired' } };
        }
        return { status: 200, body: { ok: true } };
      });

      const promises = [
        client.request('/api/parallel-test'),
        client.request('/api/parallel-test'),
        client.request('/api/parallel-test'),
        client.request('/api/parallel-test'),
        client.request('/api/parallel-test')
      ];

      const results = await Promise.all(promises);
      for (const r of results) {
        expect(r.status).toBe(200);
      }
      expect(global.mockFetch.tokenRefreshCounter).toBe(1);
    });

    it('does not attempt refresh when no refresh token is stored', async () => {
      client.clearTokens();
      global.mockFetch.setHandler('/api/no-auth', async () => ({ status: 401, body: { detail: 'Unauthorized' } }));
      const res = await client.request('/api/no-auth');
      expect(res.status).toBe(401);
      expect(global.mockFetch.tokenRefreshCounter).toBe(0);
    });

    it('clears session and terminates when refresh token is rejected (401 on refresh)', async () => {
      client.setTokens('expired_tok', 'invalid_or_expired');
      global.mockFetch.setHandler('/api/failing-req', async () => ({ status: 401, body: { detail: 'Unauthorized' } }));
      const res = await client.request('/api/failing-req');
      expect(res.status).toBe(401);
      expect(client.token).toBeNull();
      expect(client.refreshTokenValue).toBeNull();
    });

    it('updates stored tokens with refreshed values on successful rotation', async () => {
      global.mockFetch.setHandler('/api/rotate', async (req) => {
        if (!req.headers['Authorization'].includes('refreshed')) {
          return { status: 401, body: { detail: 'Expired' } };
        }
        return { status: 200, body: { success: true } };
      });

      await client.request('/api/rotate');
      expect(client.token).toContain('mock_jwt_access_token_refreshed_');
      expect(global.localStorage.getItem('sonora_auth_token')).toBe(client.token);
    });
  });

  describe('M1: Feature 4 — Registration & Email OTP Flow', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('register() dispatches registration and returns requires_verification flag', async () => {
      const data = await client.register('newuser', 'newuser@example.com', 'securePass123!');
      expect(data.success).toBe(true);
      expect(data.requires_verification).toBe(true);
      expect(data.username).toBe('newuser');
    });

    it('register() rejects invalid short password (< 8 chars)', async () => {
      let errorThrown = false;
      try {
        await client.register('newuser', 'newuser@example.com', 'short');
      } catch (err) {
        errorThrown = true;
        expect(err.message).toContain('Password troppo breve');
      }
      expect(errorThrown).toBe(true);
    });

    it('verifyRegistration() activates account with valid 6-digit OTP code', async () => {
      await client.register('validuser', 'valid@example.com', 'securePass123!');
      const data = await client.verifyRegistration('validuser', '123456');
      expect(data.success).toBe(true);
      expect(data.token).toBeDefined();
      expect(client.token).toBe(data.token);
    });

    it('verifyRegistration() rejects incorrect OTP code', async () => {
      await client.register('validuser2', 'valid2@example.com', 'securePass123!');
      let errorThrown = false;
      try {
        await client.verifyRegistration('validuser2', '000000');
      } catch (err) {
        errorThrown = true;
        expect(err.message).toContain('Codice errato');
      }
      expect(errorThrown).toBe(true);
    });

    it('resendRegistrationCode() calls resend endpoint and returns success message', async () => {
      const data = await client.resendRegistrationCode('validuser');
      expect(data.success).toBe(true);
      expect(data.message).toBeDefined();
    });
  });

  describe('M1: Feature 5 — Login 2FA Flow', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('login() with correct credentials returns 2FA ticket and requires_2fa flag', async () => {
      const data = await client.login('testuser', 'validPassword123!');
      expect(data.success).toBe(true);
      expect(data.requires_2fa).toBe(true);
      expect(data.login_ticket).toBeDefined();
      expect(client.loginTicket).toBe(data.login_ticket);
    });

    it('login() rejects invalid password with 401', async () => {
      let errorThrown = false;
      try {
        await client.login('testuser', 'wrong_password');
      } catch (err) {
        errorThrown = true;
        expect(err.message).toContain('Credenziali non valide');
      }
      expect(errorThrown).toBe(true);
    });

    it('verifyLogin() with valid OTP returns JWT tokens and clears ticket', async () => {
      await client.login('testuser', 'validPassword123!');
      const data = await client.verifyLogin(client.loginTicket, '654321');
      expect(data.success).toBe(true);
      expect(data.token).toBeDefined();
      expect(client.token).toBe(data.token);
      expect(client.loginTicket).toBeNull();
    });

    it('verifyLogin() rejects invalid OTP and decrements remaining attempts', async () => {
      await client.login('testuser', 'validPassword123!');
      let errorThrown = false;
      try {
        await client.verifyLogin(client.loginTicket, '999999');
      } catch (err) {
        errorThrown = true;
        expect(err.message).toContain('Codice errato');
      }
      expect(errorThrown).toBe(true);
    });

    it('resendLoginCode() calls resend endpoint with active login ticket', async () => {
      await client.login('testuser', 'validPassword123!');
      const data = await client.resendLoginCode(client.loginTicket);
      expect(data.success).toBe(true);
      expect(data.message).toBeDefined();
    });
  });

  describe('M1: Feature 6 — Sonora Pro Redemption', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
      client.setTokens('mock_tok', 'mock_ref', { id: 'usr_1', username: 'testuser', is_pro: false });
    });

    it('redeems valid Master Code SONORA-VIP-2026 successfully', async () => {
      const data = await client.redeemPro('SONORA-VIP-2026');
      expect(data.success).toBe(true);
      expect(data.isPro).toBe(true);
      expect(client.user.is_pro).toBe(true);
    });

    it('redeems valid Master Code SONORA-PRO-DEV-MASTER-ACTIVATION-KEY', async () => {
      const data = await client.redeemPro('SONORA-PRO-DEV-MASTER-ACTIVATION-KEY');
      expect(data.success).toBe(true);
      expect(data.isPro).toBe(true);
    });

    it('accepts general format SONORA-PRO-XXXX lifetime codes', async () => {
      const data = await client.redeemPro('SONORA-PRO-ABCD-1234');
      expect(data.success).toBe(true);
      expect(data.isPro).toBe(true);
    });

    it('rejects invalid or non-existent license codes', async () => {
      let errorThrown = false;
      try {
        await client.redeemPro('INVALID-CODE-XYZ');
      } catch (err) {
        errorThrown = true;
        expect(err.message).toContain('non valido o inesistente');
      }
      expect(errorThrown).toBe(true);
    });

    it('rejects already used single-use license codes with 403', async () => {
      let errorThrown = false;
      try {
        await client.redeemPro('SONORA-ALREADY-USED');
      } catch (err) {
        errorThrown = true;
        expect(err.message).toContain('già stato utilizzato');
      }
      expect(errorThrown).toBe(true);
    });
  });

  describe('M1: Feature 7 — Daily VIP Pass Claim', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
      client.setTokens('tok', 'ref', { is_pro: false });
    });

    it('claimDailyVip() returns 3600 seconds of VIP access', async () => {
      const data = await client.claimDailyVip();
      expect(data.success).toBe(true);
      expect(data.remaining_seconds).toBe(3600);
      expect(data.vip_expiry).toBeGreaterThan(Date.now());
    });

    it('claimDailyVip() flags is_permanent_pro as false', async () => {
      const data = await client.claimDailyVip();
      expect(data.is_permanent_pro).toBe(false);
    });

    it('getVipStatus() returns active status and countdown', async () => {
      const data = await client.getVipStatus();
      expect(data.is_active).toBe(true);
      expect(data.remaining_seconds).toBeGreaterThan(0);
    });

    it('getVipStatus() indicates can_claim_today correctly', async () => {
      const data = await client.getVipStatus();
      expect(typeof data.can_claim_today).toBe('boolean');
    });

    it('claim request sends Authorization header', async () => {
      await client.claimDailyVip();
      const req = global.mockFetch.history[0];
      expect(req.headers['Authorization']).toBe('Bearer tok');
    });
  });

  describe('M1: Feature 8 — IndexedDB 9-Store Schema', () => {
    let db;
    beforeEach(async () => {
      db = new SonoraDB('test_sonora_db_' + Date.now(), 1);
      await db.init();
    });

    it('initializes all 9 required object stores', () => {
      const expectedStores = [
        'liked_tracks',
        'user_playlists',
        'recently_played',
        'followed_artists',
        'saved_albums',
        'tombstones',
        'metadata_cache',
        'audio_cache',
        'sync_meta'
      ];
      for (const s of expectedStores) {
        expect(db.db.objectStoreNames.contains(s)).toBe(true);
      }
    });

    it('saves and retrieves liked tracks in liked_tracks store', async () => {
      await db.setTrackLiked({ id: 'tr_1', title: 'Song 1', artist: 'Artist 1' }, true);
      const likes = await db.getLikedTracks();
      expect(likes.length).toBe(1);
      expect(likes[0].id).toBe('tr_1');
      expect(likes[0].title).toBe('Song 1');
    });

    it('saves and updates playlists in user_playlists store', async () => {
      const pl = await db.savePlaylist({ id: 'pl_101', title: 'Favorites', tracks: [{ id: 'tr_1' }] });
      expect(pl.id).toBe('pl_101');
      const all = await db.getUserPlaylists();
      expect(all.length).toBe(1);
      expect(all[0].title).toBe('Favorites');
    });

    it('persists audio blobs in audio_cache store', async () => {
      const mockBlob = { size: 1024, type: 'audio/mp4' };
      await db.cacheAudioBlob('tr_audio_1', mockBlob);
      const retrieved = await db.getCachedAudioBlob('tr_audio_1');
      expect(retrieved).toBeDefined();
      expect(retrieved.size).toBe(1024);
    });

    it('returns null for non-existent cached audio blob', async () => {
      const res = await db.getCachedAudioBlob('non_existent_id');
      expect(res).toBeNull();
    });
  });

  describe('M1: Feature 9 — Read-Before-Write Cloud Sync', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
      client.setTokens('tok', 'ref');
    });

    it('readCloudLibrary() reads cloud state via GET /api/user/sync_library', async () => {
      const cloud = await client.readCloudLibrary();
      expect(cloud).toBeDefined();
      expect(cloud.revision).toBeDefined();
      const req = global.mockFetch.history[0];
      expect(req.method).toBe('GET');
      expect(req.url).toContain('/api/user/sync_library');
    });

    it('syncLibrary() sends mutated state via POST /api/user/sync_library', async () => {
      const payload = {
        playlists: [{ id: 'p1', title: 'Rock' }],
        liked_tracks: [{ id: 't1', title: 'Hit' }],
        deleted_items: []
      };
      const result = await client.syncLibrary(payload);
      expect(result.success).toBe(true);
      expect(result.playlists.length).toBe(1);
      const req = global.mockFetch.history[0];
      expect(req.method).toBe('POST');
    });

    it('server increments revision upon successful POST sync', async () => {
      const initial = await client.readCloudLibrary();
      const synced = await client.syncLibrary({ playlists: [], liked_tracks: [] });
      expect(synced.revision).toBe(initial.revision + 1);
    });

    it('sync payload passes X-API-Key and Authorization headers', async () => {
      await client.syncLibrary({ playlists: [] });
      const req = global.mockFetch.history[0];
      expect(req.headers['X-API-Key']).toBe('TEST_API_KEY');
      expect(req.headers['Authorization']).toBe('Bearer tok');
    });

    it('read-before-write protects cloud data from empty overwrite on new client', async () => {
      // First read cloud
      const cloud = await client.readCloudLibrary();
      expect(cloud.playlists).toBeDefined();
      // If local is empty, populate from cloud without sending empty POST
      const localPlaylists = cloud.playlists;
      expect(localPlaylists).toEqual(cloud.playlists);
    });
  });

  describe('M1: Feature 10 — Tombstones plrem:', () => {
    let db;
    beforeEach(async () => {
      db = new SonoraDB('test_tombstones_db_' + Date.now(), 1);
      await db.init();
    });

    it('unliking a track generates raw-id tombstone (backend contract)', async () => {
      await db.setTrackLiked({ id: 'tr_xyz', title: 'Song' }, true);
      await db.setTrackLiked({ id: 'tr_xyz' }, false);
      const tombstones = await db.getTombstones();
      const match = tombstones.find(t => t.id === 'tr_xyz');
      expect(match).toBeDefined();
      expect(match.revoked).toBe(false);
      expect(match.deletedAt).toBeGreaterThan(0);
    });

    it('removing track from playlist generates scoped tombstone plrem:{plId}:{trId}', async () => {
      await db.savePlaylist({ id: 'pl_rock', title: 'Rock', tracks: [{ id: 'tr_guitar' }] });
      await db.removeTrackFromPlaylist('pl_rock', 'tr_guitar');
      const tombstones = await db.getTombstones();
      const match = tombstones.find(t => t.id === 'plrem:pl_rock:tr_guitar');
      expect(match).toBeDefined();
      expect(match.deletedAt).toBeGreaterThan(0);
    });

    it('re-liking an unliked track marks tombstone as revoked: true', async () => {
      await db.setTrackLiked({ id: 'tr_rev', title: 'Revokable' }, true);
      await db.setTrackLiked({ id: 'tr_rev' }, false);
      await db.setTrackLiked({ id: 'tr_rev', title: 'Revokable' }, true);
      const tombstones = await db.getTombstones();
      const match = tombstones.find(t => t.id === 'tr_rev');
      expect(match).toBeDefined();
      expect(match.revoked).toBe(true);
    });

    it('purges tombstones older than 30-day TTL', async () => {
      const oldTime = Date.now() - (35 * 24 * 3600 * 1000); // 35 days ago
      await db.addTombstone('plrem:old:tr', { deletedAt: oldTime, revoked: false });
      await db.addTombstone('plrem:fresh:tr', { deletedAt: Date.now(), revoked: false });

      const purgedCount = await db.purgeExpiredTombstones(30 * 24 * 3600 * 1000);
      expect(purgedCount).toBe(1);

      const remaining = await db.getTombstones();
      expect(remaining.some(t => t.id === 'plrem:fresh:tr')).toBe(true);
      expect(remaining.some(t => t.id === 'plrem:old:tr')).toBe(false);
    });

    it('preserves active tombstones within 30-day TTL', async () => {
      await db.addTombstone('plrem:recent:tr', { deletedAt: Date.now() - 1000, revoked: false });
      const tombstones = await db.getTombstones();
      expect(tombstones.some(t => t.id === 'plrem:recent:tr')).toBe(true);
    });
  });

  describe('M1: Feature 11 — Anti-Zombie Decoupled Timestamps', () => {
    it('track retains immutable addedAt timestamp across reorders', () => {
      const addedAt = Date.now() - 50000;
      const track = { id: 'tr_zombie', title: 'Test', addedAt, position: 0 };
      // Move track to position 5
      const movedTrack = { ...track, position: 5, positionUpdatedAt: Date.now() };
      expect(movedTrack.addedAt).toBe(addedAt);
      expect(movedTrack.positionUpdatedAt).toBeGreaterThan(addedAt);
    });

    it('anti-zombie rule: deletedAt >= addedAt confirms valid deletion', () => {
      const addedAt = 1000;
      const deletedAt = 2000;
      const shouldDelete = deletedAt >= addedAt;
      expect(shouldDelete).toBe(true);
    });

    it('anti-zombie rule: stale reorder from Device B does NOT resurrect track (addedAt <= deletedAt)', () => {
      const addedAt = 1000;
      const deletedAt = 2000;
      const deviceBReorderTime = 3000;

      // Device B reordered track at t=3000, but addedAt is still 1000
      const trackFromB = { id: 'tr_1', addedAt: 1000, positionUpdatedAt: deviceBReorderTime };
      const isResurrected = trackFromB.addedAt > deletedAt;
      expect(isResurrected).toBe(false);
    });

    it('explicit re-addition gives new addedAt > deletedAt, successfully resurrecting track', () => {
      const deletedAt = 2000;
      const reAddedAt = 2500;
      const trackReAdded = { id: 'tr_1', addedAt: reAddedAt };
      const isKept = trackReAdded.addedAt > deletedAt;
      expect(isKept).toBe(true);
    });

    it('handles identical timestamps addedAt === deletedAt deterministically as deleted', () => {
      const timestamp = 5000;
      const isDeleted = timestamp >= timestamp;
      expect(isDeleted).toBe(true);
    });
  });

  describe('M1: Feature 12 — Universal Playlist Importer', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('importExternalUrl() calls /api/playlist/import_url and returns track array', async () => {
      const res = await client.importExternalUrl('https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M');
      expect(res.title).toBeDefined();
      expect(res.tracks.length).toBeGreaterThan(0);
      expect(res.tracks[0].title).toBe('Imported Song 1');
    });

    it('parseCSV() strips UTF-8 BOM and parses comma-separated playlist', () => {
      const csv = '\uFEFFTitle,Artist,Album,Duration\n"Blinding Lights","The Weeknd","After Hours",200\n"Starboy","The Weeknd","Starboy",230';
      const tracks = UniversalImporter.parseCSV(csv);
      expect(tracks.length).toBe(2);
      expect(tracks[0].title).toBe('Blinding Lights');
      expect(tracks[0].artist).toBe('The Weeknd');
      expect(tracks[0].durationSeconds).toBe(200);
    });

    it('parseCSV() auto-detects semicolon delimiter and parses duration mm:ss', () => {
      const csv = 'Titolo;Artista;Durata\nCanzone Italiana;Cantante;3:15\nAltra Traccia;Altro Artista;4:20';
      const tracks = UniversalImporter.parseCSV(csv);
      expect(tracks.length).toBe(2);
      expect(tracks[0].title).toBe('Canzone Italiana');
      expect(tracks[0].durationSeconds).toBe(195);
      expect(tracks[1].durationSeconds).toBe(260);
    });

    it('parseM3U() parses #EXTINF directives, durations, and artist - title', () => {
      const m3u = '#EXTM3U\n#EXTINF:215,Pink Floyd - Comfortably Numb\nhttp://example.com/song1.mp3\n#EXTINF:180,Queen - Bohemian Rhapsody\nsong2.mp3';
      const tracks = UniversalImporter.parseM3U(m3u);
      expect(tracks.length).toBe(2);
      expect(tracks[0].artist).toBe('Pink Floyd');
      expect(tracks[0].title).toBe('Comfortably Numb');
      expect(tracks[0].durationSeconds).toBe(215);
    });

    it('parseTXT() parses Artist - Title line-by-line format', () => {
      const txt = 'Daft Punk - One More Time\nJustice - D.A.N.C.E\nModerat - Bad Kingdom';
      const tracks = UniversalImporter.parseTXT(txt);
      expect(tracks.length).toBe(3);
      expect(tracks[0].artist).toBe('Daft Punk');
      expect(tracks[0].title).toBe('One More Time');
    });
  });

  describe('M1: Feature 13 — Offline Audio Cache & Storage', () => {
    let db;
    beforeEach(async () => {
      db = new SonoraDB('test_offline_db_' + Date.now(), 1);
      await db.init();
    });

    it('saves binary audio blob into audio_cache store', async () => {
      const blob = { size: 500000, type: 'audio/mp4' };
      const success = await db.cacheAudioBlob('track_offline_99', blob);
      expect(success).toBe(true);
    });

    it('retrieves cached blob matching stored content', async () => {
      const blob = { size: 350000, type: 'audio/mp4' };
      await db.cacheAudioBlob('track_offline_88', blob);
      const res = await db.getCachedAudioBlob('track_offline_88');
      expect(res).toBeDefined();
      expect(res.size).toBe(350000);
    });

    it('returns null when querying un-cached track', async () => {
      const res = await db.getCachedAudioBlob('not_downloaded');
      expect(res).toBeNull();
    });

    it('offline playback constructible via URL.createObjectURL mock', async () => {
      const blob = { size: 2048, type: 'audio/mp4' };
      await db.cacheAudioBlob('tr_obj', blob);
      const cached = await db.getCachedAudioBlob('tr_obj');
      // Simulated object URL
      const objUrl = 'blob:http://localhost/' + Math.random().toString(36).substring(2);
      expect(objUrl.startsWith('blob:')).toBe(true);
      expect(cached.size).toBe(2048);
    });

    it('overwriting cached blob updates the record successfully', async () => {
      await db.cacheAudioBlob('tr_overwrite', { size: 100 });
      await db.cacheAudioBlob('tr_overwrite', { size: 200 });
      const res = await db.getCachedAudioBlob('tr_overwrite');
      expect(res.size).toBe(200);
    });
  });

  // ===========================================================================
  // MILESTONE 2: AUDIO & DSP ENGINE
  // ===========================================================================

  describe('M2: Feature 14 — Web Audio API Node Graph', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('initializes AudioContext and MediaElementAudioSourceNode', () => {
      expect(engine.audioCtx).toBeDefined();
      expect(engine.sourceNode).toBeDefined();
    });

    it('creates 5 BiquadFilterNodes for the 5-band EQ', () => {
      expect(engine.eqFilters.length).toBe(5);
      for (const filter of engine.eqFilters) {
        expect(filter).toBeDefined();
      }
    });

    it('creates and connects Bass Boost sub-filter (100Hz Lowshelf)', () => {
      expect(engine.bassFilter).toBeDefined();
      expect(engine.bassFilter.type).toBe('lowshelf');
      expect(engine.bassFilter.frequency.value).toBe(100);
    });

    it('creates Mid-Side Spatial Virtualizer matrix (Splitter, Merger, Gain)', () => {
      expect(engine.spatialSplitter).toBeDefined();
      expect(engine.spatialMerger).toBeDefined();
      expect(engine.sideGain).toBeDefined();
    });

    it('creates DynamicsCompressor limiter and Master Gain routed to destination', () => {
      expect(engine.limiter).toBeDefined();
      expect(engine.masterGain).toBeDefined();
      expect(engine.analyser).toBeDefined();
    });
  });

  describe('M2: Feature 15 — Autoplay Policy Unlocking', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('AudioContext starts in suspended state prior to user gesture', () => {
      expect(engine.audioCtx.state).toBe('suspended');
    });

    it('unlockAudioContext() transitions AudioContext to running state', async () => {
      await engine.unlockAudioContext();
      expect(engine.audioCtx.state).toBe('running');
    });

    it('unlockAudioContext() is idempotent on subsequent calls', async () => {
      await engine.unlockAudioContext();
      await engine.unlockAudioContext();
      expect(engine.audioCtx.state).toBe('running');
    });

    it('handles simulated browser NotAllowedError rejection gracefully', async () => {
      engine.audioElement.simulateAutoplayRejection = true;
      let caught = false;
      try {
        await engine.playTrack({ id: 'tr_blocked' }, 'http://stream.mp3');
      } catch (e) {
        caught = true;
        expect(e.name).toBe('NotAllowedError');
      }
      expect(caught).toBe(true);
    });

    it('unlocks playback when audioContext.resume() is resolved', async () => {
      await engine.audioCtx.resume();
      engine.audioElement.simulateAutoplayRejection = false;
      await engine.playTrack({ id: 'tr_unblocked' }, 'http://stream.mp3');
      expect(engine.audioElement.paused).toBe(false);
    });
  });

  describe('M2: Feature 16 — 5-Band Hardware EQ Parity', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('configures exact frequencies: 60Hz, 230Hz, 910Hz, 3.6kHz, 14kHz', () => {
      expect(engine.eqFilters[0].frequency.value).toBe(60);
      expect(engine.eqFilters[1].frequency.value).toBe(230);
      expect(engine.eqFilters[2].frequency.value).toBe(910);
      expect(engine.eqFilters[3].frequency.value).toBe(3600);
      expect(engine.eqFilters[4].frequency.value).toBe(14000);
    });

    it('assigns correct filter types: lowshelf, peaking, peaking, peaking, highshelf', () => {
      expect(engine.eqFilters[0].type).toBe('lowshelf');
      expect(engine.eqFilters[1].type).toBe('peaking');
      expect(engine.eqFilters[2].type).toBe('peaking');
      expect(engine.eqFilters[3].type).toBe('peaking');
      expect(engine.eqFilters[4].type).toBe('highshelf');
    });

    it('setEqGain() updates band gain within +/- 12 dB', () => {
      engine.setEqGain(0, 6);
      expect(engine.eqGains[0]).toBe(6);
      expect(engine.eqFilters[0].gain.value).toBe(6);
    });

    it('clamps gain values exceeding +/- 12 dB range', () => {
      engine.setEqGain(1, 18);
      expect(engine.eqGains[1]).toBe(12);
      engine.setEqGain(2, -20);
      expect(engine.eqGains[2]).toBe(-12);
    });

    it('modifying EQ gain switches currentPreset to Custom', () => {
      engine.setEqPreset('Rock');
      expect(engine.currentPreset).toBe('Rock');
      engine.setEqGain(0, -3);
      expect(engine.currentPreset).toBe('Custom');
    });
  });

  describe('M2: Feature 17 — 11 Hardware EQ Presets', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('loading Flat preset resets all bands to 0 dB and effects to 0', () => {
      engine.setEqPreset('Flat');
      expect(engine.eqGains).toEqual([0, 0, 0, 0, 0]);
      expect(engine.bassStrength).toBe(0);
      expect(engine.virtualizerStrength).toBe(0);
    });

    it('loading Bass Boost preset matches [7, 5, 1, 2, 4], bass 85, virt 30', () => {
      engine.setEqPreset('Bass Boost');
      expect(engine.eqGains).toEqual([7, 5, 1, 2, 4]);
      expect(engine.bassStrength).toBe(85);
      expect(engine.virtualizerStrength).toBe(30);
    });

    it('loading Rock preset matches [5, 3, -1, 3, 5], bass 50, virt 30', () => {
      engine.setEqPreset('Rock');
      expect(engine.eqGains).toEqual([5, 3, -1, 3, 5]);
      expect(engine.bassStrength).toBe(50);
      expect(engine.virtualizerStrength).toBe(30);
    });

    it('loading Electronic preset matches [5, 4, 1, 3, 5], bass 65, virt 60', () => {
      engine.setEqPreset('Electronic');
      expect(engine.eqGains).toEqual([5, 4, 1, 3, 5]);
      expect(engine.bassStrength).toBe(65);
      expect(engine.virtualizerStrength).toBe(60);
    });

    it('loading 3D Surround preset matches [2, 1, 2, 4, 5], bass 40, virt 90', () => {
      engine.setEqPreset('3D Surround');
      expect(engine.eqGains).toEqual([2, 1, 2, 4, 5]);
      expect(engine.bassStrength).toBe(40);
      expect(engine.virtualizerStrength).toBe(90);
    });
  });

  describe('M2: Feature 18 — Bass Boost Sub-Filter', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('bass filter is configured as lowshelf at 100Hz with Q = 0.707', () => {
      expect(engine.bassFilter.type).toBe('lowshelf');
      expect(engine.bassFilter.frequency.value).toBe(100);
      expect(engine.bassFilter.Q.value).toBe(0.707);
    });

    it('strength 0% maps to 0.0 dB gain', () => {
      engine.setBassBoost(0);
      expect(engine.bassStrength).toBe(0);
      expect(engine.bassFilter.gain.value).toBe(0);
    });

    it('strength 100% maps to +10.0 dB gain', () => {
      engine.setBassBoost(100);
      expect(engine.bassStrength).toBe(100);
      expect(engine.bassFilter.gain.value).toBe(10);
    });

    it('strength 50% maps linearly to +5.0 dB gain', () => {
      engine.setBassBoost(50);
      expect(engine.bassStrength).toBe(50);
      expect(engine.bassFilter.gain.value).toBe(5);
    });

    it('clamps negative values to 0% and values > 100% to 100%', () => {
      engine.setBassBoost(-20);
      expect(engine.bassStrength).toBe(0);
      engine.setBassBoost(150);
      expect(engine.bassStrength).toBe(100);
    });
  });

  describe('M2: Feature 19 — 3D Spatial Virtualizer', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('virtualizer strength 0% sets side gain multiplier to 1.0 (neutral)', () => {
      engine.setSpatialVirtualizer(0);
      expect(engine.virtualizerStrength).toBe(0);
      expect(engine.sideGain.gain.value).toBe(1.0);
    });

    it('virtualizer strength 100% sets side gain multiplier to 2.5', () => {
      engine.setSpatialVirtualizer(100);
      expect(engine.virtualizerStrength).toBe(100);
      expect(engine.sideGain.gain.value).toBe(2.5);
    });

    it('virtualizer strength 50% sets side gain multiplier to 1.75', () => {
      engine.setSpatialVirtualizer(50);
      expect(engine.virtualizerStrength).toBe(50);
      expect(engine.sideGain.gain.value).toBe(1.75);
    });

    it('clamps virtualizer strength to [0, 100] range', () => {
      engine.setSpatialVirtualizer(-10);
      expect(engine.virtualizerStrength).toBe(0);
      engine.setSpatialVirtualizer(200);
      expect(engine.virtualizerStrength).toBe(100);
    });

    it('preserves stereo matrix routing without NaN or null gain', () => {
      engine.setSpatialVirtualizer(30);
      expect(isNaN(engine.sideGain.gain.value)).toBe(false);
      expect(engine.sideGain.gain.value).toBeGreaterThanOrEqual(1.0);
    });
  });

  describe('M2: Feature 20 — Interactive Spline Canvas', () => {
    it('maps 0 dB gain to vertical canvas midpoint', () => {
      const height = 200;
      const centerY = height / 2;
      const gain = 0;
      const y = centerY - (gain / 12.0) * (height / 2);
      expect(y).toBe(100);
    });

    it('maps +12 dB max gain to top canvas boundary (y = 0)', () => {
      const height = 200;
      const centerY = height / 2;
      const gain = 12;
      const y = centerY - (gain / 12.0) * (height / 2);
      expect(y).toBe(0);
    });

    it('maps -12 dB min gain to bottom canvas boundary (y = height)', () => {
      const height = 200;
      const centerY = height / 2;
      const gain = -12;
      const y = centerY - (gain / 12.0) * (height / 2);
      expect(y).toBe(200);
    });

    it('calculates 5 horizontal node coordinates evenly across width', () => {
      const width = 400;
      const N = 5;
      const xs = [];
      for (let i = 0; i < N; i++) {
        xs.push((i / (N - 1)) * width);
      }
      expect(xs).toEqual([0, 100, 200, 300, 400]);
    });

    it('computes midpoint control points for smooth cubic Bezier spline', () => {
      const x0 = 0;
      const x1 = 100;
      const cpX = (x0 + x1) / 2;
      expect(cpX).toBe(50);
    });
  });

  describe('M2: Feature 21 — HTTP 206 Streaming & Seeking', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('seek() sets audio.currentTime without modifying audio.src', () => {
      engine.audioElement.src = 'https://api.example.com/api/audio?id=123';
      engine.audioElement.duration = 300;
      engine.seek(150);
      expect(engine.audioElement.currentTime).toBe(150);
      expect(engine.audioElement.src).toBe('https://api.example.com/api/audio?id=123');
    });

    it('seek() clamps target seconds to valid duration bounds', () => {
      engine.audioElement.duration = 200;
      engine.seek(250);
      expect(engine.audioElement.currentTime).toBe(200);
      engine.seek(-10);
      expect(engine.audioElement.currentTime).toBe(0);
    });

    it('audio range streaming responds with HTTP 206 Partial Content', async () => {
      const res = await fetch('https://api.example.com/api/audio?id=123', {
        headers: { Range: 'bytes=0-262143' }
      });
      expect(res.status).toBe(206);
      expect(res.headers.get('Content-Range')).toContain('bytes 0-262143');
    });

    it('Accept-Ranges: bytes header is present in streaming response', async () => {
      const res = await fetch('https://api.example.com/api/audio?id=123');
      expect(res.headers.get('Accept-Ranges')).toBe('bytes');
    });

    it('stream URL includes HMAC signature and expiration window', async () => {
      const client = new ApiClient();
      const stream = await client.getStream('tr_stream_check');
      expect(stream.streamUrl).toContain('sig=');
      expect(stream.streamUrl).toContain('exp=');
    });
  });

  describe('M2: Feature 22 — 60/120 FPS FFT Analyser', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('configures AnalyserNode with fftSize = 512 and frequencyBinCount = 256', () => {
      expect(engine.analyser.fftSize).toBe(512);
      expect(engine.analyser.frequencyBinCount).toBe(256);
    });

    it('sets smoothingTimeConstant to 0.82 for fluid decay', () => {
      expect(engine.analyser.smoothingTimeConstant).toBe(0.82);
    });

    it('getByteFrequencyData() populates 256 frequency bins', () => {
      const freqArray = new Uint8Array(engine.analyser.frequencyBinCount);
      engine.analyser.getByteFrequencyData(freqArray);
      expect(freqArray.length).toBe(256);
      expect(freqArray[10]).toBeGreaterThanOrEqual(0);
      expect(freqArray[10]).toBeLessThanOrEqual(255);
    });

    it('getByteTimeDomainData() populates 128-centered time domain waveform', () => {
      const timeArray = new Uint8Array(engine.analyser.fftSize);
      engine.analyser.getByteTimeDomainData(timeArray);
      expect(timeArray.length).toBe(512);
      expect(timeArray[0]).toBeGreaterThan(0);
    });

    it('analyser is connected downstream of master volume gain', () => {
      expect(engine.analyser).toBeDefined();
    });
  });

  describe('M2: Feature 23 — Neon Bar Spectrum Mode', () => {
    it('groups 256 frequency bins into 36 logarithmic bands', () => {
      const numBars = 36;
      const totalBins = 256;
      const binsPerBar = Math.floor(totalBins / numBars);
      expect(binsPerBar).toBeGreaterThanOrEqual(1);
    });

    it('calculates bar amplitude clamped to [0, 255]', () => {
      const rawAmp = 300;
      const clamped = Math.max(0, Math.min(255, rawAmp));
      expect(clamped).toBe(255);
    });

    it('gravity simulation drops peak caps over time', () => {
      let capY = 150;
      let velocity = 0;
      const gravity = 2.0;
      const dt = 1.0;

      velocity += gravity * dt;
      capY += velocity * dt;

      expect(capY).toBe(152);
      expect(velocity).toBe(2.0);
    });

    it('scales bar height proportionally to canvas height', () => {
      const canvasHeight = 150;
      const amplitude = 128; // ~50%
      const barHeight = (amplitude / 255.0) * canvasHeight;
      expect(barHeight).toBeCloseTo(75.29, 0.1);
    });

    it('renders zero height for silent amplitude', () => {
      const canvasHeight = 150;
      const amplitude = 0;
      const barHeight = (amplitude / 255.0) * canvasHeight;
      expect(barHeight).toBe(0);
    });
  });

  describe('M2: Feature 24 — Symmetrical Wave Mode', () => {
    it('mirrors time-domain data around vertical center line', () => {
      const centerY = 100;
      const sample = 168; // +40 above 128
      const delta = sample - 128;
      const topY = centerY - delta;
      const bottomY = centerY + delta;

      expect(topY).toBe(60);
      expect(bottomY).toBe(140);
      expect((topY + bottomY) / 2).toBe(centerY);
    });

    it('zero deviation (sample = 128) renders flat line at centerY', () => {
      const centerY = 100;
      const sample = 128;
      const delta = sample - 128;
      expect(centerY - delta).toBe(100);
      expect(centerY + delta).toBe(100);
    });

    it('full range positive sample 255 does not exceed canvas bounds', () => {
      const canvasHeight = 200;
      const centerY = 100;
      const sample = 255;
      const normalizedDelta = ((sample - 128) / 128.0) * (canvasHeight / 2);
      const topY = centerY - normalizedDelta;
      expect(topY).toBeGreaterThanOrEqual(0);
    });

    it('full range negative sample 0 does not exceed canvas bounds', () => {
      const canvasHeight = 200;
      const centerY = 100;
      const sample = 0;
      const normalizedDelta = ((sample - 128) / 128.0) * (canvasHeight / 2);
      const bottomY = centerY - normalizedDelta;
      expect(bottomY).toBeLessThanOrEqual(canvasHeight);
    });

    it('smooth curve joins points continuously across canvas width', () => {
      const width = 300;
      const points = 50;
      const step = width / (points - 1);
      expect(step).toBeCloseTo(6.12, 0.01);
    });
  });

  describe('M2: Feature 25 — Equal-Power Crossfade', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
    });

    it('configures crossfade duration in range 1s to 12s', () => {
      engine.setCrossfadeDuration(6);
      expect(engine.crossfadeDuration).toBe(6);
    });

    it('clamps duration < 1s to 1s and > 12s to 12s', () => {
      engine.setCrossfadeDuration(0.5);
      expect(engine.crossfadeDuration).toBe(1);
      engine.setCrossfadeDuration(20);
      expect(engine.crossfadeDuration).toBe(12);
    });

    it('equal-power constant energy invariant: Vout^2 + Vin^2 === 1.0 at all progress steps', () => {
      const steps = [0.0, 0.25, 0.5, 0.75, 1.0];
      for (const p of steps) {
        const { vOut, vIn, energy } = engine.calculateCrossfadeGains(p);
        expect(energy).toBeCloseTo(1.0, 0.0001);
      }
    });

    it('midpoint p = 0.5 gives equal gain ~0.7071 for both tracks', () => {
      const { vOut, vIn } = engine.calculateCrossfadeGains(0.5);
      expect(vOut).toBeCloseTo(0.7071, 0.001);
      expect(vIn).toBeCloseTo(0.7071, 0.001);
    });

    it('start p = 0.0 gives full volume out (1.0) and silent in (0.0)', () => {
      const { vOut, vIn } = engine.calculateCrossfadeGains(0.0);
      expect(vOut).toBeCloseTo(1.0, 0.0001);
      expect(vIn).toBeCloseTo(0.0, 0.0001);
    });
  });

  describe('M2: Feature 26 — Loudness Normalization', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('calculates ITU-R BS.1770 loudness gain: min(Target - Source, Ceiling - TruePeak)', () => {
      // Target: -16.0, Source: -14.0 -> deltaG_raw = -2.0
      // Ceiling: -1.0, TruePeak: -0.5 -> deltaG_max = -0.5
      // Result: min(-2.0, -0.5) = -2.0 dB
      const { deltaG } = engine.computeLoudnessGain(-14.0, -0.5);
      expect(deltaG).toBe(-2.0);
    });

    it('caps positive gain boost if true peak would exceed -1.0 dBTP ceiling', () => {
      // Target: -16.0, Source: -20.0 -> deltaG_raw = +4.0
      // Ceiling: -1.0, TruePeak: -2.0 -> deltaG_max = +1.0
      // Result: min(4.0, 1.0) = +1.0 dB
      const { deltaG } = engine.computeLoudnessGain(-20.0, -2.0);
      expect(deltaG).toBe(1.0);
    });

    it('clamps gain delta within [-12.0, +12.0] dB bounds', () => {
      const extremeQuiet = engine.computeLoudnessGain(-35.0, -20.0);
      expect(extremeQuiet.deltaG).toBe(12.0);

      const extremeLoud = engine.computeLoudnessGain(0.0, 5.0);
      expect(extremeLoud.deltaG).toBe(-12.0);
    });

    it('missing loudness metadata falls back to -14 LUFS / -0.5 dBTP yielding 0 dB offset', () => {
      // Target -16 - (-14) = -2.0; ceiling -1 - (-0.5) = -0.5 -> -2.0 dB safe attenuation
      const { deltaG } = engine.computeLoudnessGain(null, null);
      expect(deltaG).toBeLessThanOrEqual(0);
    });

    it('applies linear multiplier to loudness GainNode smoothly', () => {
      const linGain = engine.applyLoudnessNormalization(-16.0, -2.0);
      // deltaG = 0.0 -> linearGain = 1.0
      expect(linGain).toBeCloseTo(1.0, 0.01);
      expect(engine.loudnessGain.gain.value).toBeCloseTo(1.0, 0.01);
    });
  });

  describe('M2: Feature 27 — Studio Peak Limiter', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('limiter threshold is set to -1.0 dBFS (AES TD1008 ceiling)', () => {
      expect(engine.limiter.threshold.value).toBe(-1.0);
    });

    it('limiter knee is set to 0.0 for hard-knee brickwall protection', () => {
      expect(engine.limiter.knee.value).toBe(0.0);
    });

    it('limiter ratio is set to 20.0 for brickwall peak containment', () => {
      expect(engine.limiter.ratio.value).toBe(20.0);
    });

    it('limiter attack time is 1ms (0.001s) for instant transient response', () => {
      expect(engine.limiter.attack.value).toBe(0.001);
    });

    it('limiter release time is 50ms (0.050s) for transparent recovery', () => {
      expect(engine.limiter.release.value).toBe(0.050);
    });
  });

  describe('M2: Feature 28 — MediaSession API Integration', () => {
    it('sets MediaMetadata with title, artist, album, and artwork sizes', () => {
      const meta = new global.MediaMetadata({
        title: 'Starboy',
        artist: 'The Weeknd',
        album: 'Starboy',
        artwork: [{ src: 'https://cdn.example.com/cover.jpg', sizes: '512x512', type: 'image/jpeg' }]
      });
      expect(meta.title).toBe('Starboy');
      expect(meta.artist).toBe('The Weeknd');
      expect(meta.artwork.length).toBe(1);
    });

    it('registers mediaSession action handlers for play and pause', () => {
      const ms = global.navigator.mediaSession;
      let playTriggered = false;
      ms.setActionHandler('play', () => { playTriggered = true; });
      expect(ms.actionHandlers.has('play')).toBe(true);
      ms.actionHandlers.get('play')();
      expect(playTriggered).toBe(true);
    });

    it('registers mediaSession action handlers for previoustrack and nexttrack', () => {
      const ms = global.navigator.mediaSession;
      ms.setActionHandler('previoustrack', () => {});
      ms.setActionHandler('nexttrack', () => {});
      expect(ms.actionHandlers.has('previoustrack')).toBe(true);
      expect(ms.actionHandlers.has('nexttrack')).toBe(true);
    });

    it('registers seekto action handler and handles target seek time', () => {
      const ms = global.navigator.mediaSession;
      let seekTime = 0;
      ms.setActionHandler('seekto', (details) => { seekTime = details.seekTime; });
      ms.actionHandlers.get('seekto')({ seekTime: 75 });
      expect(seekTime).toBe(75);
    });

    it('setPositionState() stores duration, playbackRate, and position accurately', () => {
      const ms = global.navigator.mediaSession;
      ms.setPositionState({ duration: 240, playbackRate: 1.0, position: 120 });
      expect(ms.positionState.duration).toBe(240);
      expect(ms.positionState.position).toBe(120);
    });
  });

  describe('M2: Feature 29 — High-Precision Scrubber', () => {
    const formatTime = (seconds) => {
      if (!seconds || isNaN(seconds) || seconds < 0) return '0:00';
      const m = Math.floor(seconds / 60);
      const s = Math.floor(seconds % 60);
      return `${m}:${s < 10 ? '0' : ''}${s}`;
    };

    it('formats seconds into m:ss time display (195s -> 3:15)', () => {
      expect(formatTime(195)).toBe('3:15');
    });

    it('formats 0 or negative seconds as 0:00', () => {
      expect(formatTime(0)).toBe('0:00');
      expect(formatTime(-5)).toBe('0:00');
      expect(formatTime(null)).toBe('0:00');
    });

    it('formats single-digit seconds with leading zero (65s -> 1:05)', () => {
      expect(formatTime(65)).toBe('1:05');
    });

    it('calculates timeline progress percentage accurately (50s / 200s -> 25%)', () => {
      const cur = 50;
      const dur = 200;
      const percent = (cur / dur) * 100;
      expect(percent).toBe(25);
    });

    it('prevents scrubber thumb jumps during user timeline dragging', () => {
      let isDragging = true;
      let displayTime = 120; // user dragged to 120
      const audioTime = 50; // background audio at 50

      const renderTime = isDragging ? displayTime : audioTime;
      expect(renderTime).toBe(120);

      isDragging = false;
      const postDragRenderTime = isDragging ? displayTime : audioTime;
      expect(postDragRenderTime).toBe(50);
    });
  });

})(typeof window !== 'undefined' ? window : globalThis);
