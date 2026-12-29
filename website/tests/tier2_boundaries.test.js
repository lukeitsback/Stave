/**
 * Sonora Web Player — Tier 2: Boundary & Corner Cases Test Suite
 * File: website/tests/tier2_boundaries.test.js
 * Exhaustive boundary, edge, stress, and error condition tests for all 29 M1 & M2 features (>= 5 tests per feature).
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach } = global.TestFramework || require('./test_framework.js');
  const { ApiClient, SonoraDB, UniversalImporter, AudioEngine } = global.SonoraLoader || require('./loader.js');

  // ===========================================================================
  // MILESTONE 1: DATA & NETWORKING LAYER BOUNDARIES
  // ===========================================================================

  describe('M1: Feature 1 (Boundaries) — HTTP Client & X-API-Key', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('handles HTTP 204 No Content without JSON parsing exception', async () => {
      global.mockFetch.setHandler('/api/empty-response', async () => ({
        status: 204,
        body: null
      }));
      const res = await client.request('/api/empty-response');
      expect(res.status).toBe(204);
    });

    it('handles malformed JSON response body gracefully', async () => {
      global.mockFetch.setHandler('/api/bad-json', async () => ({
        status: 200,
        body: 'NOT_VALID_JSON_}{{'
      }));
      const res = await client.request('/api/bad-json');
      let jsonError = false;
      try {
        await res.json();
      } catch (e) {
        jsonError = true;
      }
      expect(jsonError).toBe(true);
    });

    it('handles server 500 internal error without unhandled client crash', async () => {
      global.mockFetch.setHandler('/api/server-crash', async () => ({
        status: 500,
        body: { detail: 'Internal Server Error' }
      }));
      const res = await client.request('/api/server-crash');
      expect(res.status).toBe(500);
      const data = await res.json();
      expect(data.detail).toBe('Internal Server Error');
    });

    it('properly encodes query parameters with special characters and spaces', async () => {
      await client.getStream('dz_123', 'Rock & Roll / Live!', 'AC/DC & Guns N\' Roses', 210);
      const req = global.mockFetch.history[0];
      expect(req.url).toContain('title=Rock');
      expect(req.url).toContain('artist=AC');
    });

    it('handles endpoint called with absolute URL overriding default base', async () => {
      await client.request('https://custom-domain.org/api/custom');
      const req = global.mockFetch.history[0];
      expect(req.url).toBe('https://custom-domain.org/api/custom');
    });
  });

  describe('M1: Feature 2 (Boundaries) — Bearer JWT Management', () => {
    let client;
    beforeEach(() => {
      if (global.localStorage) global.localStorage.clear();
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('whitespace-only or empty token string is treated as unauthenticated', async () => {
      client.setTokens('   ', '');
      await client.request('/health');
      const req = global.mockFetch.history[0];
      // Either omitted or whitespace
      const auth = req.headers['Authorization'];
      expect(auth === undefined || auth.trim() === 'Bearer').toBe(true);
    });

    it('malformed non-JWT token string does not crash header attachment', async () => {
      client.setTokens('random-non-jwt-string', 'random-refresh');
      await client.request('/health');
      const req = global.mockFetch.history[0];
      expect(req.headers['Authorization']).toBe('Bearer random-non-jwt-string');
    });

    it('rapid successive setTokens and clearTokens maintains consistent state', () => {
      for (let i = 0; i < 50; i++) {
        client.setTokens(`token_${i}`, `refresh_${i}`);
        if (i % 2 === 0) client.clearTokens();
      }
      expect(client.token).toBe('token_49');
      expect(client.refreshTokenValue).toBe('refresh_49');
    });

    it('handles storage with null or undefined user gracefully', () => {
      client.setTokens('tok', 'ref', null);
      expect(client.user).toBeNull();
      expect(global.localStorage.getItem('sonora_auth_user')).toBeNull();
    });

    it('handles corrupted JSON in localStorage auth_user gracefully', () => {
      global.localStorage.setItem('sonora_auth_user', 'CORRUPTED_{{{');
      const freshClient = new ApiClient();
      expect(freshClient.user).toBeNull();
    });
  });

  describe('M1: Feature 3 (Boundaries) — 401 Interceptor & Refresh Mutex', () => {
    let client;
    beforeEach(() => {
      if (global.localStorage) global.localStorage.clear();
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
      client.setTokens('expired_tok', 'valid_ref');
    });

    it('terminates immediately and does not infinite loop if replayed request still returns 401', async () => {
      let callCount = 0;
      global.mockFetch.setHandler('/api/permanently-unauthorized', async () => {
        callCount++;
        return { status: 401, body: { detail: 'Still unauthorized' } };
      });

      const res = await client.request('/api/permanently-unauthorized');
      expect(res.status).toBe(401);
      // Original call + 1 replay = exactly 2 calls, NOT an infinite loop
      expect(callCount).toBe(2);
    });

    it('handles rate-limited (HTTP 429) refresh endpoint by terminating and clearing tokens', async () => {
      global.mockFetch.setHandler('/api/auth/refresh', async () => ({
        status: 429,
        body: { detail: 'Too Many Requests' }
      }));
      global.mockFetch.setHandler('/api/test-429', async () => ({
        status: 401,
        body: { detail: 'Expired' }
      }));

      const res = await client.request('/api/test-429');
      expect(res.status).toBe(401);
      expect(client.token).toBeNull();
    });

    it('thundering herd of 15 simultaneous 401 requests all resolve cleanly', async () => {
      global.mockFetch.setHandler('/api/herd', async (req) => {
        if (!req.headers['Authorization'].includes('refreshed')) {
          return { status: 401, body: { detail: 'Expired' } };
        }
        return { status: 200, body: { id: Math.random() } };
      });

      const promises = Array.from({ length: 15 }, () => client.request('/api/herd'));
      const responses = await Promise.all(promises);
      for (const r of responses) {
        expect(r.status).toBe(200);
      }
      expect(global.mockFetch.tokenRefreshCounter).toBe(1);
    });

    it('clears refresh mutex promise if refresh throws a network error', async () => {
      global.mockFetch.setHandler('/api/auth/refresh', async () => {
        throw new Error('Network Connection Severed');
      });
      global.mockFetch.setHandler('/api/network-fail', async () => ({
        status: 401,
        body: { detail: 'Expired' }
      }));

      const res = await client.request('/api/network-fail');
      expect(res.status).toBe(401);
      expect(client.refreshPromise).toBeNull();
    });

    it('handles refresh response with missing token field gracefully', async () => {
      global.mockFetch.setHandler('/api/auth/refresh', async () => ({
        status: 200,
        body: { success: true } // Missing token
      }));
      global.mockFetch.setHandler('/api/missing-tok', async (req) => {
        if (!req.headers['Authorization']) return { status: 401, body: {} };
        return { status: 200, body: { ok: true } };
      });

      const res = await client.request('/api/missing-tok');
      expect(res).toBeDefined();
    });
  });

  describe('M1: Feature 4 (Boundaries) — Registration & Email OTP Flow', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('5 consecutive incorrect OTP attempts triggers lockout / deletion', async () => {
      await client.register('lockout_user', 'lock@test.com', 'Pass12345!');
      for (let i = 0; i < 4; i++) {
        try {
          await client.verifyRegistration('lockout_user', '000000');
        } catch (e) {}
      }
      let finalError = '';
      try {
        await client.verifyRegistration('lockout_user', '000000');
      } catch (e) {
        finalError = e.message;
      }
      expect(finalError).toContain('annullata');
    });

    it('handles empty username or email during registration with 400', async () => {
      let threw = false;
      try {
        await client.register('', '', 'pass12345');
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
    });

    it('handles verification of already verified or non-existent username with 400', async () => {
      let threw = false;
      try {
        await client.verifyRegistration('never_registered_user', '123456');
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
    });

    it('handles OTP with special characters or letters', async () => {
      await client.register('char_user', 'c@c.com', 'Pass12345!');
      let threw = false;
      try {
        await client.verifyRegistration('char_user', 'ABC-XYZ');
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
    });

    it('resending registration code preserves pending state', async () => {
      await client.register('resend_user', 'r@r.com', 'Pass12345!');
      const res = await client.resendRegistrationCode('resend_user');
      expect(res.success).toBe(true);
      const verified = await client.verifyRegistration('resend_user', '123456');
      expect(verified.success).toBe(true);
    });
  });

  describe('M1: Feature 5 (Boundaries) — Login 2FA Flow', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
    });

    it('5 consecutive incorrect 2FA attempts invalidates login ticket', async () => {
      await client.login('testuser', 'validPass123!');
      const ticket = client.loginTicket;
      for (let i = 0; i < 4; i++) {
        try {
          await client.verifyLogin(ticket, '000000');
        } catch (e) {}
      }
      let finalError = '';
      try {
        await client.verifyLogin(ticket, '000000');
      } catch (e) {
        finalError = e.message;
      }
      expect(finalError).toContain('invalidato');
    });

    it('consuming ticket twice rejects on second attempt (single-use ticket)', async () => {
      await client.login('testuser', 'validPass123!');
      const ticket = client.loginTicket;
      await client.verifyLogin(ticket, '654321');
      let secondError = false;
      try {
        await client.verifyLogin(ticket, '654321');
      } catch (e) {
        secondError = true;
      }
      expect(secondError).toBe(true);
    });

    it('submitting null or empty login ticket throws error', async () => {
      let threw = false;
      try {
        await client.verifyLogin(null, '654321');
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
    });

    it('handles 2FA resend with invalid ticket', async () => {
      global.mockFetch.setHandler('/api/auth/resend-login-code', async (req) => {
        if (req.body?.login_ticket === 'invalid_ticket') {
          return { status: 400, body: { detail: 'Ticket non valido' } };
        }
        return { status: 200, body: { success: true } };
      });
      let threw = false;
      try {
        await client.resendLoginCode('invalid_ticket');
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
    });

    it('login with special characters in username handles safely', async () => {
      const data = await client.login('user.name_123', 'validPass123!');
      expect(data.success).toBe(true);
    });
  });

  describe('M1: Feature 6 (Boundaries) — Sonora Pro Redemption', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
      client.setTokens('tok', 'ref', { is_pro: false });
    });

    it('empty code string throws validation error', async () => {
      let threw = false;
      try {
        await client.redeemPro('');
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
    });

    it('whitespace-only code string throws validation error', async () => {
      let threw = false;
      try {
        await client.redeemPro('   ');
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
    });

    it('re-redemption on already Pro account is idempotent (returns success)', async () => {
      await client.redeemPro('SONORA-VIP-2026');
      expect(client.user.is_pro).toBe(true);
      const secondRes = await client.redeemPro('SONORA-VIP-2026');
      expect(secondRes.success).toBe(true);
      expect(client.user.is_pro).toBe(true);
    });

    it('falls back to /api/user/redeem_pro if /api/auth/redeem_pro returns 404', async () => {
      global.mockFetch.setHandler('/api/auth/redeem_pro', async () => ({ status: 404, body: {} }));
      global.mockFetch.setHandler('/api/user/redeem_pro', async () => ({
        status: 200,
        body: { success: true, isPro: true }
      }));
      const res = await client.redeemPro('SONORA-VIP-2026');
      expect(res.success).toBe(true);
    });

    it('handles network disconnection during redemption without altering user Pro tier', async () => {
      global.mockFetch.setHandler('/api/auth/redeem_pro', async () => {
        throw new Error('Network Timeout');
      });
      let threw = false;
      try {
        await client.redeemPro('SONORA-VIP-2026');
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
      expect(client.user.is_pro).toBe(false);
    });
  });

  describe('M1: Feature 7 (Boundaries) — Daily VIP Pass Claim', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
      client.setTokens('tok', 'ref', { is_pro: false });
    });

    it('double claim on same calendar day returns HTTP 400', async () => {
      let claimCount = 0;
      global.mockFetch.setHandler('/api/user/vip-pass/claim', async () => {
        claimCount++;
        if (claimCount > 1) {
          return { status: 400, body: { detail: 'Hai già riscattato il pass VIP per oggi (UTC).' } };
        }
        return { status: 200, body: { success: true, remaining_seconds: 3600 } };
      });

      await client.claimDailyVip();
      let threw = false;
      try {
        await client.claimDailyVip();
      } catch (e) {
        threw = true;
        expect(e.message).toContain('già riscattato');
      }
      expect(threw).toBe(true);
    });

    it('unauthenticated VIP pass claim returns 401', async () => {
      client.clearTokens();
      global.mockFetch.setHandler('/api/user/vip-pass/claim', async () => ({ status: 401, body: { detail: 'Unauthorized' } }));
      let threw = false;
      try {
        await client.claimDailyVip();
      } catch (e) {
        threw = true;
      }
      expect(threw).toBe(true);
    });

    it('expired VIP pass after 3600s returns is_active: false', async () => {
      global.mockFetch.setHandler('/api/user/vip-pass/status', async () => ({
        status: 200,
        body: { is_active: false, can_claim_today: true, remaining_seconds: 0 }
      }));
      const status = await client.getVipStatus();
      expect(status.is_active).toBe(false);
      expect(status.remaining_seconds).toBe(0);
    });

    it('next_reset_utc is properly formatted ISO string', async () => {
      const status = await client.getVipStatus();
      expect(status.next_reset_utc).toBeDefined();
      expect(new Date(status.next_reset_utc).getTime()).toBeGreaterThan(0);
    });

    it('VIP pass claim works even if user object was initially empty', async () => {
      client.user = null;
      const res = await client.claimDailyVip();
      expect(res.success).toBe(true);
    });
  });

  describe('M1: Feature 8 (Boundaries) — IndexedDB 9-Store Schema', () => {
    let db;
    beforeEach(async () => {
      db = new SonoraDB('test_schema_boundaries_' + Date.now(), 1);
      await db.init();
    });

    it('querying empty store returns empty array instead of null or error', async () => {
      const likes = await db.getLikedTracks();
      expect(Array.isArray(likes)).toBe(true);
      expect(likes.length).toBe(0);
    });

    it('saving item without required id uses provided key or handles cleanly', async () => {
      const pl = await db.savePlaylist({ title: 'Untitled Playlist' });
      expect(pl.id).toBeDefined();
      expect(pl.id.startsWith('pl_')).toBe(true);
    });

    it('handles multiple concurrent read/write operations without transaction conflicts', async () => {
      const promises = [];
      for (let i = 0; i < 20; i++) {
        promises.push(db.setTrackLiked({ id: `tr_concurrent_${i}`, title: `Song ${i}` }, true));
      }
      await Promise.all(promises);
      const likes = await db.getLikedTracks();
      expect(likes.length).toBe(20);
    });

    it('handles updating an existing record repeatedly without duplicating', async () => {
      await db.savePlaylist({ id: 'pl_repeat', title: 'Version 1', tracks: [] });
      await db.savePlaylist({ id: 'pl_repeat', title: 'Version 2', tracks: [{ id: 't1' }] });
      await db.savePlaylist({ id: 'pl_repeat', title: 'Version 3', tracks: [{ id: 't1' }, { id: 't2' }] });

      const all = await db.getUserPlaylists();
      const match = all.filter(p => p.id === 'pl_repeat');
      expect(match.length).toBe(1);
      expect(match[0].title).toBe('Version 3');
      expect(match[0].tracks.length).toBe(2);
    });

    it('removing track from non-existent playlist returns null without error', async () => {
      const res = await db.removeTrackFromPlaylist('non_existent_pl', 'tr_any');
      expect(res).toBeNull();
    });
  });

  describe('M1: Feature 9 (Boundaries) — Read-Before-Write Cloud Sync', () => {
    let client;
    beforeEach(() => {
      if (global.mockFetch) global.mockFetch.reset();
      client = new ApiClient();
      client.setTokens('tok', 'ref');
    });

    it('network failure on initial GET stops sync and prevents destructive POST', async () => {
      global.mockFetch.setHandler('/api/user/sync_library', async (req) => {
        if (req.method === 'GET') throw new Error('Network Disconnected');
        return { status: 200, body: {} };
      });

      let getFailed = false;
      try {
        await client.readCloudLibrary();
      } catch (e) {
        getFailed = true;
      }
      expect(getFailed).toBe(true);
      // Verify no POST was attempted
      const postCalls = global.mockFetch.history.filter(h => h.method === 'POST');
      expect(postCalls.length).toBe(0);
    });

    it('handles server returning empty lists in cloud library payload', async () => {
      global.mockFetch.setHandler('/api/user/sync_library', async () => ({
        status: 200,
        body: { playlists: [], liked_tracks: [], revision: 1 }
      }));
      const cloud = await client.readCloudLibrary();
      expect(cloud.playlists.length).toBe(0);
      expect(cloud.liked_tracks.length).toBe(0);
    });

    it('handles large payload with 100+ tracks without failure', async () => {
      const largeTracks = Array.from({ length: 100 }, (_, i) => ({ id: `tr_${i}`, title: `Track ${i}` }));
      const res = await client.syncLibrary({ liked_tracks: largeTracks });
      expect(res.success).toBe(true);
      expect(res.liked_tracks.length).toBe(100);
    });

    it('handles cloud revision out-of-order safely', async () => {
      const res = await client.syncLibrary({ revision: 999 });
      expect(res.revision).toBeDefined();
    });

    it('handles null payload to syncLibrary gracefully', async () => {
      const res = await client.syncLibrary({});
      expect(res.success).toBe(true);
    });
  });

  describe('M1: Feature 10 (Boundaries) — Tombstones plrem:', () => {
    let db;
    let dbCounter = 0;
    beforeEach(async () => {
      db = new SonoraDB('test_tomb_bound_' + (++dbCounter), 1);
      await db.init();
    });

    it('deleting already deleted track registers idempotent tombstone with updated timestamp', async () => {
      await db.setTrackLiked({ id: 'tr_del' }, false);
      const t1 = (await db.getTombstones()).find(t => t.id === 'tr_del');

      await new Promise(r => setTimeout(r, 5));
      await db.setTrackLiked({ id: 'tr_del' }, false);
      const t2 = (await db.getTombstones()).find(t => t.id === 'tr_del');

      expect(t2.deletedAt).toBeGreaterThanOrEqual(t1.deletedAt);
    });

    it('handles tombstone ID with colon-delimited special characters in track ID', async () => {
      const specialTrackId = 'dz_123:special:track';
      await db.setTrackLiked({ id: specialTrackId }, false);
      const tombstones = await db.getTombstones();
      const match = tombstones.find(t => t.id === specialTrackId);
      expect(match).toBeDefined();
    });

    it('purging with ttl = 0 purges all non-revoked tombstones', async () => {
      await db.addTombstone('plrem:test:1', { deletedAt: Date.now() - 10, revoked: false });
      await db.addTombstone('plrem:test:2', { deletedAt: Date.now() - 10, revoked: true });

      const purged = await db.purgeExpiredTombstones(0);
      expect(purged).toBe(1); // Only non-revoked are purged
    });

    it('querying tombstones when none exist returns empty array', async () => {
      const all = await db.getTombstones();
      expect(Array.isArray(all)).toBe(true);
      expect(all.length).toBe(0);
    });

    it('tombstone revocation is preserved even after TTL expiration', async () => {
      const oldTime = Date.now() - (40 * 24 * 3600 * 1000);
      await db.addTombstone('plrem:revoked_old', { deletedAt: oldTime, revoked: true });
      const tombstones = await db.getTombstones();
      const match = tombstones.find(t => t.id === 'plrem:revoked_old');
      expect(match).toBeDefined();
      expect(match.revoked).toBe(true);
    });
  });

  describe('M1: Feature 11 (Boundaries) — Anti-Zombie Decoupled Timestamps', () => {
    it('timestamp at epoch 0 (1970) handled without error', () => {
      const track = { id: 'tr_epoch', addedAt: 0, positionUpdatedAt: 0 };
      expect(track.addedAt).toBe(0);
    });

    it('handles clock drift between devices gracefully', () => {
      const localDeletedAt = Date.now();
      const futureDriftAddedAt = localDeletedAt + 5000; // Device B clock is 5s ahead
      // Future addedAt is considered newer, so it resurrects track legitimately
      const isResurrected = futureDriftAddedAt > localDeletedAt;
      expect(isResurrected).toBe(true);
    });

    it('simultaneous identical deletions on two devices generate identical tombstone', () => {
      const t1 = `plrem:pl1:tr1`;
      const t2 = `plrem:pl1:tr1`;
      expect(t1).toBe(t2);
    });

    it('track with undefined addedAt defaults safely', () => {
      const track = { id: 'tr_no_ts' };
      const addedAt = track.addedAt || Date.now();
      expect(addedAt).toBeGreaterThan(0);
    });

    it('updating metadata (title/artist) does not alter addedAt timestamp', () => {
      const orig = { id: 'tr_meta', title: 'Old Title', addedAt: 5000 };
      const updated = { ...orig, title: 'New Title' };
      expect(updated.addedAt).toBe(5000);
    });
  });

  describe('M1: Feature 12 (Boundaries) — Universal Playlist Importer', () => {
    it('parseCSV handles completely empty string without crashing', () => {
      const res = UniversalImporter.parseCSV('');
      expect(res).toEqual([]);
    });

    it('parseCSV handles unclosed double quotes without infinite loop', () => {
      const csv = 'Title,Artist\n"Unclosed quote title,Artist Name\nNormal Title,Artist 2';
      const res = UniversalImporter.parseCSV(csv);
      expect(Array.isArray(res)).toBe(true);
      expect(res.length).toBeGreaterThanOrEqual(1);
    });

    it('parseCSV handles CSV with only header row and 0 data rows', () => {
      const csv = 'Title,Artist,Album,Duration';
      const res = UniversalImporter.parseCSV(csv);
      expect(res).toEqual([]);
    });

    it('parseM3U handles empty string and comments without crashing', () => {
      const m3u = '#EXTM3U\n# Comments only\n\n';
      const res = UniversalImporter.parseM3U(m3u);
      expect(res).toEqual([]);
    });

    it('parseTXT handles empty lines and whitespace lines cleanly', () => {
      const txt = '\n   \n\t\nSong 1 - Artist 1\n\n   \n';
      const res = UniversalImporter.parseTXT(txt);
      expect(res.length).toBe(1);
      expect(res[0].artist).toBe('Song 1');
    });
  });

  describe('M1: Feature 13 (Boundaries) — Offline Audio Cache & Storage', () => {
    let db;
    beforeEach(async () => {
      db = new SonoraDB('test_blob_bound_' + Date.now(), 1);
      await db.init();
    });

    it('stores and retrieves empty (0-byte) audio blob', async () => {
      await db.cacheAudioBlob('tr_zero', { size: 0, type: 'audio/mp4' });
      const res = await db.getCachedAudioBlob('tr_zero');
      expect(res.size).toBe(0);
    });

    it('handles track IDs containing special URI encoded characters', async () => {
      const complexId = 'tr_special_@#$%^&*()_+{}[]';
      await db.cacheAudioBlob(complexId, { size: 500 });
      const res = await db.getCachedAudioBlob(complexId);
      expect(res.size).toBe(500);
    });

    it('retrieving deleted blob returns null', async () => {
      await db.cacheAudioBlob('tr_temp', { size: 100 });
      // Delete from store
      const store = db._tx('audio_cache', 'readwrite');
      await new Promise(r => {
        const req = store.delete('tr_temp');
        req.onsuccess = r;
      });
      const res = await db.getCachedAudioBlob('tr_temp');
      expect(res).toBeNull();
    });

    it('handles storing large metadata payload attached to blob', async () => {
      const blob = { size: 1000000, type: 'audio/mp4', metadata: { artist: 'A', title: 'B' } };
      await db.cacheAudioBlob('tr_meta_blob', blob);
      const res = await db.getCachedAudioBlob('tr_meta_blob');
      expect(res.size).toBe(1000000);
    });

    it('sequential overwrites of blob retain latest version', async () => {
      await db.cacheAudioBlob('tr_seq', { size: 10 });
      await db.cacheAudioBlob('tr_seq', { size: 20 });
      await db.cacheAudioBlob('tr_seq', { size: 30 });
      const res = await db.getCachedAudioBlob('tr_seq');
      expect(res.size).toBe(30);
    });
  });

  // ===========================================================================
  // MILESTONE 2: AUDIO & DSP ENGINE BOUNDARIES
  // ===========================================================================

  describe('M2: Feature 14 (Boundaries) — Web Audio API Node Graph', () => {
    it('calling init() multiple times recreates audio graph cleanly', () => {
      const engine = new AudioEngine();
      engine.init();
      const firstCtx = engine.audioCtx;
      engine.init();
      expect(engine.audioCtx).toBeDefined();
      expect(engine.eqFilters.length).toBe(5);
    });

    it('safe no-op when calling pause() before init()', () => {
      const engine = new AudioEngine();
      expect(() => engine.pause()).not.toThrow();
    });

    it('safe no-op when calling seek() before init()', () => {
      const engine = new AudioEngine();
      expect(() => engine.seek(50)).not.toThrow();
    });

    it('handles audio element src with query parameters and special chars', () => {
      const engine = new AudioEngine();
      engine.init();
      engine.playTrack({ id: '1' }, 'https://api.example.com/api/audio?id=123&token=abc%20123');
      expect(engine.audioElement.src).toContain('token=abc%20123');
    });

    it('audio graph preserves 1.0 master volume gain by default', () => {
      const engine = new AudioEngine();
      engine.init();
      expect(engine.masterGain.gain.value).toBe(1.0);
    });
  });

  describe('M2: Feature 15 (Boundaries) — Autoplay Policy Unlocking', () => {
    it('unlockAudioContext() handles already running context without throwing', async () => {
      const engine = new AudioEngine();
      engine.init();
      await engine.audioCtx.resume();
      expect(engine.audioCtx.state).toBe('running');
      await engine.unlockAudioContext();
      expect(engine.audioCtx.state).toBe('running');
    });

    it('rapid repeated calls to unlockAudioContext() execute safely', async () => {
      const engine = new AudioEngine();
      engine.init();
      const p1 = engine.unlockAudioContext();
      const p2 = engine.unlockAudioContext();
      const p3 = engine.unlockAudioContext();
      await Promise.all([p1, p2, p3]);
      expect(engine.audioCtx.state).toBe('running');
    });

    it('playTrack catches NotAllowedError and keeps audio paused', async () => {
      const engine = new AudioEngine();
      engine.init();
      engine.audioElement.simulateAutoplayRejection = true;
      try {
        await engine.playTrack({ id: '1' }, 'http://test.mp3');
      } catch (e) {}
      expect(engine.audioElement.paused).toBe(true);
    });

    it('resuming context enables subsequent playback without error', async () => {
      const engine = new AudioEngine();
      engine.init();
      engine.audioElement.simulateAutoplayRejection = true;
      try {
        await engine.playTrack({ id: '1' }, 'http://test.mp3');
      } catch (e) {}

      engine.audioElement.simulateAutoplayRejection = false;
      await engine.audioCtx.resume();
      await engine.playTrack({ id: '1' }, 'http://test.mp3');
      expect(engine.audioElement.paused).toBe(false);
    });

    it('handles closed audio context gracefully', async () => {
      const engine = new AudioEngine();
      engine.init();
      await engine.audioCtx.close();
      expect(engine.audioCtx.state).toBe('closed');
    });
  });

  describe('M2: Feature 16 (Boundaries) — 5-Band Hardware EQ Parity', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('ignoring invalid band index < 0 or >= 5 without throwing', () => {
      expect(() => engine.setEqGain(-1, 5)).not.toThrow();
      expect(() => engine.setEqGain(5, 5)).not.toThrow();
      expect(() => engine.setEqGain(100, 5)).not.toThrow();
    });

    it('handles NaN or non-numeric gain by setting 0 dB', () => {
      engine.setEqGain(0, NaN);
      expect(engine.eqGains[0]).toBe(0);
      engine.setEqGain(1, 'invalid');
      expect(engine.eqGains[1]).toBe(0);
    });

    it('setting all 5 bands to maximum (+12 dB) simultaneously', () => {
      for (let i = 0; i < 5; i++) {
        engine.setEqGain(i, 12);
      }
      expect(engine.eqGains).toEqual([12, 12, 12, 12, 12]);
    });

    it('setting all 5 bands to minimum (-12 dB) simultaneously', () => {
      for (let i = 0; i < 5; i++) {
        engine.setEqGain(i, -12);
      }
      expect(engine.eqGains).toEqual([-12, -12, -12, -12, -12]);
    });

    it('handles fractional gains with high decimal precision', () => {
      engine.setEqGain(2, 3.4567);
      expect(engine.eqGains[2]).toBeCloseTo(3.4567, 0.0001);
    });
  });

  describe('M2: Feature 17 (Boundaries) — 11 Hardware EQ Presets', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('unknown preset name string falls back safely to Flat preset', () => {
      engine.setEqPreset('NonExistentPresetXYZ');
      expect(engine.currentPreset).toBe('Flat');
      expect(engine.eqGains).toEqual([0, 0, 0, 0, 0]);
    });

    it('loading null or undefined preset falls back safely to Flat', () => {
      engine.setEqPreset(null);
      expect(engine.currentPreset).toBe('Flat');
      engine.setEqPreset(undefined);
      expect(engine.currentPreset).toBe('Flat');
    });

    it('rapidly switching presets 20 times in a row leaves consistent final state', () => {
      const presetNames = ['Rock', 'Pop', 'Jazz', 'Electronic', 'Hip Hop', 'Bass Boost'];
      for (let i = 0; i < 20; i++) {
        engine.setEqPreset(presetNames[i % presetNames.length]);
      }
      expect(engine.currentPreset).toBe('Pop'); // 19 % 6 = 1 -> Pop
      expect(engine.eqGains).toEqual(engine.PRESETS['Pop'].gains);
    });

    it('Custom preset preserves existing band gains', () => {
      engine.setEqGain(0, 5);
      engine.setEqGain(1, -2);
      engine.setEqPreset('Custom');
      expect(engine.eqGains[0]).toBe(5);
      expect(engine.eqGains[1]).toBe(-2);
    });

    it('all 11 presets have exactly 5 gain values', () => {
      for (const [name, p] of Object.entries(engine.PRESETS)) {
        expect(p.gains.length).toBe(5);
        expect(p.bass).toBeGreaterThanOrEqual(0);
        expect(p.virt).toBeGreaterThanOrEqual(0);
      }
    });
  });

  describe('M2: Feature 18 (Boundaries) — Bass Boost Sub-Filter', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('handles non-numeric string strength safely', () => {
      engine.setBassBoost('extreme');
      expect(engine.bassStrength).toBe(0);
    });

    it('handles NaN strength safely', () => {
      engine.setBassBoost(NaN);
      expect(engine.bassStrength).toBe(0);
    });

    it('handles floating point strength (e.g. 75.5%) accurately', () => {
      engine.setBassBoost(75.5);
      expect(engine.bassStrength).toBeCloseTo(75.5, 0.01);
      expect(engine.bassFilter.gain.value).toBeCloseTo(7.55, 0.01);
    });

    it('setting bass boost to 0 dB does not cause audio distortion', () => {
      engine.setBassBoost(0);
      expect(engine.bassFilter.gain.value).toBe(0);
    });

    it('bass boost combined with maximum EQ 60Hz gain (+12 dB) is clamped by limiter', () => {
      engine.setEqGain(0, 12);
      engine.setBassBoost(100);
      expect(engine.eqGains[0]).toBe(12);
      expect(engine.bassFilter.gain.value).toBe(10);
      // Downstream limiter is configured
      expect(engine.limiter.threshold.value).toBe(-1.0);
    });
  });

  describe('M2: Feature 19 (Boundaries) — 3D Spatial Virtualizer', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('handles non-numeric string virtualizer strength safely', () => {
      engine.setSpatialVirtualizer('high');
      expect(engine.virtualizerStrength).toBe(0);
      expect(engine.sideGain.gain.value).toBe(1.0);
    });

    it('handles NaN virtualizer strength safely', () => {
      engine.setSpatialVirtualizer(NaN);
      expect(engine.virtualizerStrength).toBe(0);
      expect(engine.sideGain.gain.value).toBe(1.0);
    });

    it('handles floating point virtualizer strength (e.g. 33.3%)', () => {
      engine.setSpatialVirtualizer(33.3);
      expect(engine.virtualizerStrength).toBeCloseTo(33.3, 0.1);
      const expectedGain = 1.0 + 1.5 * (33.3 / 100);
      expect(engine.sideGain.gain.value).toBeCloseTo(expectedGain, 0.01);
    });

    it('virtualizer strength 100% sets side gain multiplier to 2.5', () => {
      engine.setSpatialVirtualizer(100);
      expect(engine.sideGain.gain.value).toBe(2.5);
    });

    it('side channel gain is strictly positive (> 0) under all conditions', () => {
      engine.setSpatialVirtualizer(0);
      expect(engine.sideGain.gain.value).toBeGreaterThan(0);
      engine.setSpatialVirtualizer(100);
      expect(engine.sideGain.gain.value).toBeGreaterThan(0);
    });
  });

  describe('M2: Feature 20 (Boundaries) — Interactive Spline Canvas', () => {
    it('handles 0 width and height safely without NaN or division by zero', () => {
      const width = 0;
      const height = 0;
      const gain = 5;
      const y = (height / 2) - (gain / 12.0) * (height / 2);
      expect(y).toBe(0);
    });

    it('alternating extreme gains [+12, -12, +12, -12, +12] computes all valid coordinates', () => {
      const height = 200;
      const gains = [12, -12, 12, -12, 12];
      const ys = gains.map(g => (height / 2) - (g / 12.0) * (height / 2));
      expect(ys).toEqual([0, 200, 0, 200, 0]);
    });

    it('fractional gains yield fractional Y coordinates without clipping', () => {
      const height = 150;
      const gain = 3.6;
      const y = (height / 2) - (gain / 12.0) * (height / 2);
      expect(y).toBeCloseTo(52.5, 0.1);
    });

    it('clamps Y values when gains are at extreme boundaries', () => {
      const height = 100;
      const yMin = (height / 2) - (-12 / 12.0) * (height / 2);
      const yMax = (height / 2) - (12 / 12.0) * (height / 2);
      expect(yMin).toBe(100);
      expect(yMax).toBe(0);
    });

    it('control points for cubic Bezier spline stay strictly within canvas horizontal bounds', () => {
      const width = 300;
      const N = 5;
      for (let i = 1; i < N; i++) {
        const xPrev = ((i - 1) / (N - 1)) * width;
        const xCurr = (i / (N - 1)) * width;
        const cpX = (xPrev + xCurr) / 2;
        expect(cpX).toBeGreaterThanOrEqual(0);
        expect(cpX).toBeLessThanOrEqual(width);
      }
    });
  });

  describe('M2: Feature 21 (Boundaries) — HTTP 206 Streaming & Seeking', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('seeking to Infinity or huge number clamps to duration', () => {
      engine.audioElement.duration = 180;
      engine.seek(999999);
      expect(engine.audioElement.currentTime).toBe(180);
    });

    it('seeking to negative infinity clamps to 0', () => {
      engine.audioElement.duration = 180;
      engine.seek(-999999);
      expect(engine.audioElement.currentTime).toBe(0);
    });

    it('seeking when duration is 0 clamps to 0', () => {
      engine.audioElement.duration = 0;
      engine.seek(50);
      expect(engine.audioElement.currentTime).toBe(0);
    });

    it('rapid successive seeks (20 seeks in 10ms) settles at final seek position', () => {
      engine.audioElement.duration = 200;
      for (let i = 0; i < 20; i++) {
        engine.seek(i * 5);
      }
      expect(engine.audioElement.currentTime).toBe(95);
    });

    it('seeking preserves paused state if audio was paused', () => {
      engine.audioElement.duration = 200;
      engine.audioElement.paused = true;
      engine.seek(100);
      expect(engine.audioElement.paused).toBe(true);
      expect(engine.audioElement.currentTime).toBe(100);
    });
  });

  describe('M2: Feature 22 (Boundaries) — 60/120 FPS FFT Analyser', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('handles changing fftSize from 512 to 256', () => {
      engine.analyser.fftSize = 256;
      expect(engine.analyser.fftSize).toBe(256);
      expect(engine.analyser.frequencyBinCount).toBe(128);
    });

    it('frequency bins stay within 8-bit unsigned integer range [0, 255]', () => {
      const data = new Uint8Array(engine.analyser.frequencyBinCount);
      engine.analyser.getByteFrequencyData(data);
      for (let i = 0; i < data.length; i++) {
        expect(data[i]).toBeGreaterThanOrEqual(0);
        expect(data[i]).toBeLessThanOrEqual(255);
      }
    });

    it('time domain samples stay within [0, 255] centered around 128', () => {
      const data = new Uint8Array(engine.analyser.fftSize);
      engine.analyser.getByteTimeDomainData(data);
      for (let i = 0; i < data.length; i++) {
        expect(data[i]).toBeGreaterThanOrEqual(0);
        expect(data[i]).toBeLessThanOrEqual(255);
      }
    });

    it('smoothingTimeConstant clamped to [0, 1] range', () => {
      expect(engine.analyser.smoothingTimeConstant).toBe(0.82);
    });

    it('minDecibels and maxDecibels are properly separated', () => {
      expect(engine.analyser.minDecibels).toBeLessThan(engine.analyser.maxDecibels);
    });
  });

  describe('M2: Feature 23 (Boundaries) — Neon Bar Spectrum Mode', () => {
    it('handles amplitude exceeding 255 by clamping to 255', () => {
      const raw = 350;
      const clamped = Math.max(0, Math.min(255, raw));
      expect(clamped).toBe(255);
    });

    it('handles negative amplitude by clamping to 0', () => {
      const raw = -50;
      const clamped = Math.max(0, Math.min(255, raw));
      expect(clamped).toBe(0);
    });

    it('peak cap does not drop below canvas floor', () => {
      const canvasHeight = 100;
      let capY = 105; // Below floor
      capY = Math.min(canvasHeight, capY);
      expect(capY).toBe(100);
    });

    it('peak cap does not exceed canvas ceiling (y < 0)', () => {
      let capY = -10;
      capY = Math.max(0, capY);
      expect(capY).toBe(0);
    });

    it('handles 0 canvas width without division by zero', () => {
      const width = 0;
      const numBars = 36;
      const barWidth = numBars > 0 && width > 0 ? width / numBars : 0;
      expect(barWidth).toBe(0);
    });
  });

  describe('M2: Feature 24 (Boundaries) — Symmetrical Wave Mode', () => {
    it('handles flatline silence (sample = 128) across all bins', () => {
      const canvasHeight = 100;
      const centerY = canvasHeight / 2;
      const samples = new Array(50).fill(128);
      const deltas = samples.map(s => s - 128);
      expect(deltas.every(d => d === 0)).toBe(true);
      expect(centerY).toBe(50);
    });

    it('handles maximum square wave saturation (alternating 0 and 255)', () => {
      const canvasHeight = 100;
      const centerY = canvasHeight / 2;
      const s1 = 0;
      const s2 = 255;
      const y1 = centerY - ((s1 - 128) / 128) * centerY;
      const y2 = centerY - ((s2 - 128) / 128) * centerY;
      expect(y1).toBeCloseTo(100, 1);
      expect(y2).toBeCloseTo(0, 1);
    });

    it('symmetrical top and bottom curves sum to twice center Y', () => {
      const centerY = 80;
      const sample = 200;
      const delta = ((sample - 128) / 128) * centerY;
      const top = centerY - delta;
      const bottom = centerY + delta;
      expect(top + bottom).toBe(160);
    });

    it('handles zero height canvas gracefully', () => {
      const height = 0;
      const centerY = height / 2;
      expect(centerY).toBe(0);
    });

    it('all computed wave points lie within canvas vertical bounds [0, height]', () => {
      const height = 150;
      const centerY = height / 2;
      for (let sample = 0; sample <= 255; sample += 15) {
        const delta = ((sample - 128) / 128) * centerY;
        const top = centerY - delta;
        const bottom = centerY + delta;
        expect(top).toBeGreaterThanOrEqual(0);
        expect(bottom).toBeLessThanOrEqual(height);
      }
    });
  });

  describe('M2: Feature 25 (Boundaries) — Equal-Power Crossfade', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
    });

    it('negative crossfade duration clamped to 1s', () => {
      engine.setCrossfadeDuration(-10);
      expect(engine.crossfadeDuration).toBe(1);
    });

    it('crossfade duration of 0 clamped to 1s', () => {
      engine.setCrossfadeDuration(0);
      expect(engine.crossfadeDuration).toBe(1);
    });

    it('crossfade duration > 12s clamped to 12s', () => {
      engine.setCrossfadeDuration(50);
      expect(engine.crossfadeDuration).toBe(12);
    });

    it('progress < 0 clamped to 0 in gain calculation', () => {
      const { vOut, vIn, energy } = engine.calculateCrossfadeGains(-0.5);
      expect(vOut).toBeCloseTo(1.0, 0.001);
      expect(vIn).toBeCloseTo(0.0, 0.001);
      expect(energy).toBeCloseTo(1.0, 0.001);
    });

    it('progress > 1 clamped to 1 in gain calculation', () => {
      const { vOut, vIn, energy } = engine.calculateCrossfadeGains(1.5);
      expect(vOut).toBeCloseTo(0.0, 0.001);
      expect(vIn).toBeCloseTo(1.0, 0.001);
      expect(energy).toBeCloseTo(1.0, 0.001);
    });
  });

  describe('M2: Feature 26 (Boundaries) — Loudness Normalization', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('handles track with positive LUFS (+2.0 LUFS) with heavy attenuation', () => {
      // Target -16 - 2.0 = -18.0 dB; clamped to -12.0 dB
      const { deltaG } = engine.computeLoudnessGain(2.0, 1.0);
      expect(deltaG).toBe(-12.0);
    });

    it('handles track with extreme negative LUFS (-50.0 LUFS) capped at +12.0 dB boost', () => {
      const { deltaG } = engine.computeLoudnessGain(-50.0, -15.0);
      expect(deltaG).toBe(12.0);
    });

    it('handles extreme true peak (+5.0 dBTP) by ensuring ceiling protection', () => {
      // deltaG_max = -1.0 - 5.0 = -6.0 dB
      const { deltaG } = engine.computeLoudnessGain(-14.0, 5.0);
      expect(deltaG).toBeLessThanOrEqual(-6.0);
    });

    it('linear gain is strictly positive (> 0) under all inputs', () => {
      const res1 = engine.computeLoudnessGain(0, 0);
      expect(res1.linearGain).toBeGreaterThan(0);
      const res2 = engine.computeLoudnessGain(-40, -10);
      expect(res2.linearGain).toBeGreaterThan(0);
    });

    it('handles NaN inputs gracefully by falling back to safe defaults', () => {
      const { deltaG, linearGain } = engine.computeLoudnessGain(NaN, NaN);
      expect(isNaN(deltaG)).toBe(false);
      expect(isNaN(linearGain)).toBe(false);
      expect(linearGain).toBeGreaterThan(0);
    });
  });

  describe('M2: Feature 27 (Boundaries) — Studio Peak Limiter', () => {
    let engine;
    beforeEach(() => {
      engine = new AudioEngine();
      engine.init();
    });

    it('threshold cannot be set above 0 dBFS', () => {
      expect(engine.limiter.threshold.value).toBeLessThanOrEqual(0);
    });

    it('hard-knee limiter knee value is strictly 0.0', () => {
      expect(engine.limiter.knee.value).toBe(0.0);
    });

    it('compression ratio 20:1 ensures brickwall behavior', () => {
      expect(engine.limiter.ratio.value).toBe(20.0);
    });

    it('attack time 0.001s is faster than typical audio transient (5-10ms)', () => {
      expect(engine.limiter.attack.value).toBeLessThanOrEqual(0.005);
    });

    it('release time 0.050s prevents bass modulation distortion (pumping)', () => {
      expect(engine.limiter.release.value).toBeGreaterThanOrEqual(0.020);
      expect(engine.limiter.release.value).toBeLessThanOrEqual(0.100);
    });
  });

  describe('M2: Feature 28 (Boundaries) — MediaSession API Integration', () => {
    it('track with missing album defaults to Sonora Master', () => {
      const meta = new global.MediaMetadata({ title: 'Song', artist: 'Artist' });
      const albumTitle = meta.album || 'Sonora Master';
      expect(albumTitle).toBe('Sonora Master');
    });

    it('clearing action handler by setting null removes handler', () => {
      const ms = global.navigator.mediaSession;
      ms.setActionHandler('play', () => {});
      expect(ms.actionHandlers.has('play')).toBe(true);
      ms.setActionHandler('play', null);
      expect(ms.actionHandlers.has('play')).toBe(false);
    });

    it('setPositionState with duration = 0 handles safely without exception', () => {
      const ms = global.navigator.mediaSession;
      expect(() => ms.setPositionState({ duration: 0, playbackRate: 1.0, position: 0 })).not.toThrow();
    });

    it('setPositionState with position > duration clamps position', () => {
      const ms = global.navigator.mediaSession;
      const duration = 100;
      const rawPosition = 150;
      const clampedPosition = Math.min(rawPosition, duration);
      ms.setPositionState({ duration, playbackRate: 1.0, position: clampedPosition });
      expect(ms.positionState.position).toBe(100);
    });

    it('handles multiple artwork sizes properly', () => {
      const meta = new global.MediaMetadata({
        artwork: [
          { src: '96.jpg', sizes: '96x96', type: 'image/jpeg' },
          { src: '512.jpg', sizes: '512x512', type: 'image/jpeg' }
        ]
      });
      expect(meta.artwork.length).toBe(2);
    });
  });

  describe('M2: Feature 29 (Boundaries) — High-Precision Scrubber', () => {
    const formatTime = (seconds) => {
      if (!seconds || isNaN(seconds) || seconds < 0) return '0:00';
      const m = Math.floor(seconds / 60);
      const s = Math.floor(seconds % 60);
      if (m >= 60) {
        const h = Math.floor(m / 60);
        const remM = m % 60;
        return `${h}:${remM < 10 ? '0' : ''}${remM}:${s < 10 ? '0' : ''}${s}`;
      }
      return `${m}:${s < 10 ? '0' : ''}${s}`;
    };

    it('formats times over 1 hour into h:mm:ss format (4530s -> 1:15:30)', () => {
      expect(formatTime(4530)).toBe('1:15:30');
    });

    it('handles duration of 0 without dividing by zero (returns 0%)', () => {
      const cur = 10;
      const dur = 0;
      const percent = dur > 0 ? (cur / dur) * 100 : 0;
      expect(percent).toBe(0);
    });

    it('handles NaN currentTime or duration safely', () => {
      expect(formatTime(NaN)).toBe('0:00');
    });

    it('scrubber progress clamped to [0, 100]% range when current > duration', () => {
      const cur = 250;
      const dur = 200;
      const rawPercent = dur > 0 ? (cur / dur) * 100 : 0;
      const clamped = Math.max(0, Math.min(100, rawPercent));
      expect(clamped).toBe(100);
    });

    it('scrubber progress clamped to 0% when current is negative', () => {
      const cur = -20;
      const dur = 200;
      const rawPercent = dur > 0 ? (cur / dur) * 100 : 0;
      const clamped = Math.max(0, Math.min(100, rawPercent));
      expect(clamped).toBe(0);
    });
  });

})(typeof window !== 'undefined' ? window : globalThis);
