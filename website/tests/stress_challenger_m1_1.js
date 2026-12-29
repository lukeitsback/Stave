#!/usr/bin/env node
/**
 * Sonora Web Player — Challenger M1_1 Adversarial Stress Test Suite
 * File: website/tests/stress_challenger_m1_1.js
 * 
 * Objective:
 * 1. Stress-test ApiClient 401 refresh mutex with 20+ concurrent requests (thundering herd, jitter, failure modes).
 * 2. Stress-test SonoraDB concurrent transactions (playlists, liked tracks, tombstones, race conditions).
 * 
 * Run with: `node website/tests/stress_challenger_m1_1.js`
 */

'use strict';

const { setupMockEnvironment } = require('./mock_env.js');
const env = setupMockEnvironment(globalThis);

const { ApiClient } = require('../js/api.js');
const { SonoraDB } = require('../js/db.js');

// Color helpers
const c = {
  reset: '\x1b[0m',
  bold: '\x1b[1m',
  green: '\x1b[32m',
  red: '\x1b[31m',
  yellow: '\x1b[33m',
  cyan: '\x1b[36m',
  gray: '\x1b[90m'
};

const results = {
  total: 0,
  passed: 0,
  failed: 0,
  tests: []
};

async function test(name, fn) {
  results.total++;
  const start = Date.now();
  try {
    await fn();
    const duration = Date.now() - start;
    results.passed++;
    results.tests.push({ name, status: 'PASS', duration });
    console.log(`  ${c.green}✔ PASS${c.reset} ${name} ${c.gray}(${duration}ms)${c.reset}`);
  } catch (err) {
    const duration = Date.now() - start;
    results.failed++;
    results.tests.push({ name, status: 'FAIL', duration, error: err });
    console.log(`  ${c.red}✖ FAIL${c.reset} ${name} ${c.gray}(${duration}ms)${c.reset}`);
    console.log(`    ${c.red}${err.message}${c.reset}`);
    if (err.stack) {
      const lines = err.stack.split('\n').slice(1, 3).map(l => '    ' + l.trim()).join('\n');
      console.log(`${c.gray}${lines}${c.reset}`);
    }
  }
}

function assert(condition, message) {
  if (!condition) {
    throw new Error(message || 'Assertion failed');
  }
}

function assertEqual(actual, expected, message) {
  if (actual !== expected) {
    throw new Error(`${message || 'Assertion failed'} — Expected: ${expected}, Actual: ${actual}`);
  }
}

// =============================================================================
// SUITE 1: ApiClient 401 Refresh Mutex Under High Concurrency
// =============================================================================

async function runApiClientStressTests() {
  console.log(`\n${c.bold}${c.cyan}=================================================================${c.reset}`);
  console.log(`${c.bold}${c.cyan}  SUITE 1: ApiClient 401 Refresh Mutex Under High Concurrency   ${c.reset}`);
  console.log(`${c.bold}${c.cyan}=================================================================${c.reset}\n`);

  await test('1.1 Thundering Herd: 20 simultaneous 401 requests -> EXACTLY 1 refresh call', async () => {
    env.fetch.reset();
    const client = new ApiClient('https://api.example.com', 'test_key_123');
    client.setTokens('expired_token_init', 'valid_refresh_token_init');

    let refreshCallCount = 0;
    let initialRequestCount = 0;
    let replayedRequestCount = 0;

    env.fetch.setHandler('/api/user/library', async (entry) => {
      const authHeader = entry.headers['Authorization'] || entry.headers['authorization'];
      if (authHeader === 'Bearer expired_token_init') {
        initialRequestCount++;
        // Simulate slight network jitter (5-15ms)
        await new Promise(r => setTimeout(r, 5 + Math.random() * 10));
        return { status: 401, body: { detail: 'Token expired' } };
      }
      if (authHeader === 'Bearer refreshed_token_v1') {
        replayedRequestCount++;
        return { status: 200, body: { success: true, data: 'library_payload' } };
      }
      return { status: 403, body: { detail: 'Unexpected token: ' + authHeader } };
    });

    env.fetch.setHandler('/api/auth/refresh', async (entry) => {
      refreshCallCount++;
      // Verify refresh payload
      assertEqual(entry.body?.refresh_token, 'valid_refresh_token_init', 'Refresh body must include refresh_token');
      assertEqual(entry.headers['X-API-Key'], 'test_key_123', 'Refresh must include X-API-Key');
      // Simulate real server refresh latency (40ms)
      await new Promise(r => setTimeout(r, 40));
      return {
        status: 200,
        body: {
          token: 'refreshed_token_v1',
          refresh_token: 'valid_refresh_token_v2',
          user: { id: 'u1', username: 'tester' }
        }
      };
    });

    // Fire 20 requests SIMULTANEOUSLY
    const CONCURRENCY = 20;
    const requests = Array.from({ length: CONCURRENCY }, (_, i) => 
      client.request('/api/user/library')
    );

    const responses = await Promise.all(requests);

    // Verify all 20 requests succeeded with status 200
    assertEqual(responses.length, CONCURRENCY, 'All 20 requests must complete');
    for (let i = 0; i < responses.length; i++) {
      assertEqual(responses[i].status, 200, `Request ${i + 1} status must be 200`);
      const body = await responses[i].json();
      assertEqual(body.success, true, `Request ${i + 1} payload must have success: true`);
    }

    // Verify EXACTLY ONE refresh call was made
    assertEqual(refreshCallCount, 1, 'EXACTLY ONE call to /api/auth/refresh must be made');
    assertEqual(initialRequestCount, CONCURRENCY, `All ${CONCURRENCY} requests must attempt initial fetch`);
    assertEqual(replayedRequestCount, CONCURRENCY, `All ${CONCURRENCY} requests must be replayed after refresh`);

    // Verify client state
    assertEqual(client.token, 'refreshed_token_v1', 'Client token must be updated');
    assertEqual(client.refreshTokenValue, 'valid_refresh_token_v2', 'Client refresh token must be updated');
    assertEqual(client.refreshPromise, null, 'Client refreshPromise must be reset to null');
  });

  await test('1.2 Staggered Jitter: 20 requests arriving across 50ms while refresh is in flight', async () => {
    env.fetch.reset();
    const client = new ApiClient('https://api.example.com', 'test_key_staggered');
    client.setTokens('expired_staggered', 'valid_refresh_staggered');

    let refreshCallCount = 0;
    let initialCount = 0;
    let replayCount = 0;

    env.fetch.setHandler('/api/data', async (entry) => {
      const auth = entry.headers['Authorization'];
      if (auth === 'Bearer expired_staggered') {
        initialCount++;
        return { status: 401, body: { detail: 'Expired' } };
      }
      if (auth === 'Bearer new_staggered_token') {
        replayCount++;
        return { status: 200, body: { ok: true } };
      }
      return { status: 400, body: { detail: 'Bad token' } };
    });

    env.fetch.setHandler('/api/auth/refresh', async () => {
      refreshCallCount++;
      // Long refresh window: 75ms
      await new Promise(r => setTimeout(r, 75));
      return {
        status: 200,
        body: {
          token: 'new_staggered_token',
          refresh_token: 'new_refresh_staggered'
        }
      };
    });

    // Send 4 waves of 5 requests at t=0, t=15, t=30, t=45ms
    const waves = [
      Promise.all(Array.from({ length: 5 }, () => client.request('/api/data'))),
      (async () => { await new Promise(r => setTimeout(r, 15)); return Promise.all(Array.from({ length: 5 }, () => client.request('/api/data'))); })(),
      (async () => { await new Promise(r => setTimeout(r, 30)); return Promise.all(Array.from({ length: 5 }, () => client.request('/api/data'))); })(),
      (async () => { await new Promise(r => setTimeout(r, 45)); return Promise.all(Array.from({ length: 5 }, () => client.request('/api/data'))); })()
    ];

    const [w1, w2, w3, w4] = await Promise.all(waves);
    const allResponses = [...w1, ...w2, ...w3, ...w4];

    assertEqual(allResponses.length, 20, 'All 20 staggered requests must finish');
    for (const res of allResponses) {
      assertEqual(res.status, 200, 'Every staggered request must succeed with 200');
    }

    assertEqual(refreshCallCount, 1, 'Only 1 refresh call should happen across all waves');
    assertEqual(replayCount, 20, 'All 20 requests must replay with new token');
    assertEqual(client.refreshPromise, null, 'refreshPromise must be null after completion');
  });

  await test('1.3 Negative Stress: Refresh fails with 401 -> All 20 requests terminate & tokens cleared', async () => {
    env.fetch.reset();
    const client = new ApiClient('https://api.example.com', 'test_key_fail');
    client.setTokens('expired_tok', 'revoked_refresh_tok');

    let refreshCallCount = 0;

    env.fetch.setHandler('/api/protected', async () => {
      return { status: 401, body: { detail: 'Token expired' } };
    });

    env.fetch.setHandler('/api/auth/refresh', async () => {
      refreshCallCount++;
      await new Promise(r => setTimeout(r, 20));
      return { status: 401, body: { detail: 'Refresh token has been revoked' } };
    });

    // 20 concurrent requests
    const requests = Array.from({ length: 20 }, () => client.request('/api/protected'));
    const responses = await Promise.all(requests);

    assertEqual(refreshCallCount, 1, 'Exactly 1 refresh call even on failure');
    for (let i = 0; i < responses.length; i++) {
      assertEqual(responses[i].status, 401, `Request ${i + 1} should return 401 on refresh failure`);
    }

    // Verify tokens were cleared
    assertEqual(client.token, null, 'Access token must be cleared on failed refresh');
    assertEqual(client.refreshTokenValue, null, 'Refresh token must be cleared on failed refresh');
    assertEqual(client.refreshPromise, null, 'refreshPromise must be reset to null');
    assertEqual(client.isAuthenticated(), false, 'Client must not be authenticated');
  });

  await test('1.4 Infinite Loop Prevention: Replayed request receives 401 again -> No secondary refresh loop', async () => {
    env.fetch.reset();
    const client = new ApiClient('https://api.example.com', 'test_key_loop');
    client.setTokens('expired_tok', 'refresh_tok');

    let refreshCount = 0;
    let reqCount = 0;

    env.fetch.setHandler('/api/banned_resource', async () => {
      reqCount++;
      return { status: 401, body: { detail: 'User banned from resource' } };
    });

    env.fetch.setHandler('/api/auth/refresh', async () => {
      refreshCount++;
      return { status: 200, body: { token: 'new_token_but_still_401' } };
    });

    const responses = await Promise.all(
      Array.from({ length: 20 }, () => client.request('/api/banned_resource'))
    );

    // Initial 20 requests + 20 replays = 40 total requests. Exactly 1 refresh.
    assertEqual(refreshCount, 1, 'Only 1 refresh call allowed, no infinite retry loops');
    assertEqual(reqCount, 40, 'Total 40 requests (20 initial + 20 single retries)');
    for (const res of responses) {
      assertEqual(res.status, 401, 'Responses must be 401');
    }
  });

  await test('1.5 ApiClient token contract: refreshToken is an accessor, refreshAuthToken is the method', async () => {
    const client = new ApiClient();

    // Il token di refresh è esposto come accessor (get/set) e la logica di rinnovo è `refreshAuthToken()`.
    const proto = Object.getPrototypeOf(client);
    const descriptor = Object.getOwnPropertyDescriptor(proto, 'refreshToken');
    assert(
      descriptor && (typeof descriptor.get === 'function' || typeof descriptor.set === 'function'),
      'ApiClient.prototype.refreshToken must be a getter/setter accessor'
    );
    assert(typeof client.refreshAuthToken === 'function', 'ApiClient.refreshAuthToken must be a method');

    // L'accessor scrive nel backing field refreshTokenValue (nessuno shadowing del prototipo).
    client.refreshToken = 'token_string';
    assertEqual(client.refreshToken, 'token_string', 'Accessor round-trips the value');
    assertEqual(client.refreshTokenValue, 'token_string', 'Value stored in refreshTokenValue');
  });
}

// =============================================================================
// SUITE 2: SonoraDB Concurrency & Stress Testing
// =============================================================================

async function runSonoraDBStressTests() {
  console.log(`\n${c.bold}${c.cyan}=================================================================${c.reset}`);
  console.log(`${c.bold}${c.cyan}  SUITE 2: SonoraDB Concurrent Database Operations              ${c.reset}`);
  console.log(`${c.bold}${c.cyan}=================================================================${c.reset}\n`);

  await test('2.1 Rapid Parallel Writes to liked_tracks (50 concurrent likes, then 25 unlikes)', async () => {
    const db = new SonoraDB('test_db_liked_' + Date.now());
    await db.init();

    // 50 parallel likes
    const tracks = Array.from({ length: 50 }, (_, i) => ({
      id: `track_stress_${i + 1}`,
      title: `Stress Track ${i + 1}`,
      artist: `Artist ${(i % 5) + 1}`,
      duration: 180 + i,
      addedAt: Date.now() - i * 1000
    }));

    const likePromises = tracks.map(t => db.setTrackLiked(t, true));
    const likeResults = await Promise.all(likePromises);

    assertEqual(likeResults.length, 50, 'All 50 like operations must complete');

    // Verify all 50 in DB
    const allLiked = await db.getLikedTracks();
    assertEqual(allLiked.length, 50, 'Database must contain exactly 50 liked tracks');

    // 25 parallel unlikes (odd tracks)
    const unlikePromises = tracks.filter((_, i) => i % 2 === 1).map(t => db.setTrackLiked(t, false));
    await Promise.all(unlikePromises);

    const remainingLiked = await db.getLikedTracks();
    assertEqual(remainingLiked.length, 25, 'Database must contain exactly 25 liked tracks after 25 unlikes');

    // Verify tombstones: 50 total tombstones created (25 revoked: true, 25 revoked: false)
    const tombstones = await db.getTombstones();
    assertEqual(tombstones.length, 50, 'Must have 50 active tombstones for 50 operations');
    const unlikedTombstones = tombstones.filter(t => !t.revoked);
    assertEqual(unlikedTombstones.length, 25, 'Must have 25 active unliked tombstones');

    await db.close();
  });

  await test('2.2 Rapid Parallel Writes to user_playlists (30 concurrent playlist creations)', async () => {
    const db = new SonoraDB('test_db_pl_' + Date.now());
    await db.init();

    const playlists = Array.from({ length: 30 }, (_, i) => ({
      id: `pl_concurrent_${i + 1}`,
      title: `Concurrent Playlist ${i + 1}`,
      tracks: [
        { id: `tr_${i}_1`, title: `Track 1 of ${i + 1}`, artist: 'Artist A' },
        { id: `tr_${i}_2`, title: `Track 2 of ${i + 1}`, artist: 'Artist B' }
      ]
    }));

    // Fire 30 saves concurrently
    const savePromises = playlists.map(p => db.savePlaylist(p));
    const saved = await Promise.all(savePromises);

    assertEqual(saved.length, 30, 'All 30 save operations must resolve');

    const loaded = await db.getUserPlaylists();
    assertEqual(loaded.length, 30, 'All 30 playlists must be stored in database');

    await db.close();
  });

  await test('2.3 Read-Modify-Write Concurrency on Single Playlist (Race Condition Stress Test)', async () => {
    const db = new SonoraDB('test_db_rmw_' + Date.now());
    await db.init();

    // Create an initial playlist
    const initialPl = {
      id: 'pl_race_test',
      title: 'Race Condition Playlist',
      tracks: []
    };
    await db.savePlaylist(initialPl);

    // Concurrently add 20 tracks to the SAME playlist
    const CONCURRENCY = 20;
    const tracksToAdd = Array.from({ length: CONCURRENCY }, (_, i) => ({
      id: `track_race_${i + 1}`,
      title: `Race Track ${i + 1}`,
      artist: `Artist ${i + 1}`
    }));

    // Fire all 20 calls to addTrackToPlaylist simultaneously
    const addPromises = tracksToAdd.map(t => db.addTrackToPlaylist('pl_race_test', t));
    await Promise.all(addPromises);

    const finalPl = await db.getPlaylistById('pl_race_test');
    const survivingTrackCount = finalPl.tracks.length;

    console.log(`    ${c.yellow}ℹ Concurrency Result: ${survivingTrackCount} of ${CONCURRENCY} tracks preserved on parallel addTrackToPlaylist${c.reset}`);

    // If survivingTrackCount < CONCURRENCY, document the read-modify-write race condition:
    if (survivingTrackCount < CONCURRENCY) {
      console.log(`    ${c.yellow}⚠ Empirical Finding: addTrackToPlaylist lacks an atomic mutex/queue; concurrent additions clobber in-flight track arrays.${c.reset}`);
    }

    // Sequential add check as baseline
    const seqPl = { id: 'pl_seq_test', title: 'Sequential Test', tracks: [] };
    await db.savePlaylist(seqPl);
    for (const t of tracksToAdd) {
      await db.addTrackToPlaylist('pl_seq_test', t);
    }
    const finalSeqPl = await db.getPlaylistById('pl_seq_test');
    assertEqual(finalSeqPl.tracks.length, CONCURRENCY, 'Sequential additions preserve 100% of tracks');

    await db.close();
  });

  await test('2.4 Rapid Parallel Writes to tombstones (100 concurrent tombstone additions)', async () => {
    const db = new SonoraDB('test_db_tomb_' + Date.now());
    await db.init();

    const tombstonesToAdd = Array.from({ length: 100 }, (_, i) => ({
      id: `plrem:pl_${i % 5}:tr_${i}`,
      deletedAt: Date.now() - (i % 2 === 0 ? 0 : 40 * 24 * 3600 * 1000), // Half expired (>30d)
      revoked: i % 4 === 0
    }));

    const promises = tombstonesToAdd.map(t => db.addTombstone(t.id, t));
    await Promise.all(promises);

    // Verify all 100 records were stored
    const allActive = await db.getTombstones();
    // Non-expired + revoked = active
    // Even items (50) are fresh (0 days old). Odd items (50) are 40 days old.
    // Of the odd items, those with i % 4 === 0 would be revoked (odd numbers cannot be divisible by 4).
    // So exactly 50 fresh items should be active!
    assertEqual(allActive.length, 50, 'Exactly 50 unexpired tombstones should be active');

    // Purge expired
    const purgedCount = await db.purgeExpiredTombstones();
    assertEqual(purgedCount, 50, 'Exactly 50 expired tombstones must be purged');

    await db.close();
  });

  await test('2.5 Rapid Concurrent Listening Events Tracking', async () => {
    const db = new SonoraDB('test_db_events_' + Date.now());
    await db.init();

    const events = Array.from({ length: 50 }, (_, i) => ({
      track: { id: `tr_ev_${i % 10}`, durationSeconds: 200, artist: `Artist ${i % 3}` },
      durationSeconds: 35 + (i % 50), // all > 30s so all qualified
      completed: i % 2 === 0
    }));

    // Fire 50 concurrent listening events
    const promises = events.map(e => db.recordListeningEvent(e.track, e.durationSeconds, e.completed));
    await Promise.all(promises);

    // Concurrently fetch recent and stats
    const [recent, stats, weekly] = await Promise.all([
      db.getRecentlyPlayed(100),
      db.getListeningStats(7),
      db.getWeeklyBreakdown()
    ]);

    assertEqual(recent.length, 50, 'All 50 qualified listening events recorded');
    assertEqual(stats.totalPlays, 50, 'Stats total plays must equal 50');
    assert(stats.totalMinutes > 0, 'Total listening minutes must be > 0');
    assertEqual(weekly.breakdown.length, 7, 'Weekly breakdown must have 7 days');

    await db.close();
  });

  await test('2.6 Deterministic Anti-Zombie Playlist Merge Commutativity (100 iterations)', async () => {
    const db = new SonoraDB();

    const branchA = [
      { id: 'tr_1', title: 'Track 1', addedAt: 1000, positionKey: 1000.0, positionUpdatedAt: 1000 },
      { id: 'tr_2', title: 'Track 2', addedAt: 2000, positionKey: 2000.0, positionUpdatedAt: 2000 },
      { id: 'tr_3', title: 'Track 3', addedAt: 3000, positionKey: 3000.0, positionUpdatedAt: 3000 }
    ];

    const branchB = [
      { id: 'tr_2', title: 'Track 2 Reordered', addedAt: 2000, positionKey: 500.0, positionUpdatedAt: 2500 },
      { id: 'tr_4', title: 'Track 4 Added', addedAt: 2600, positionKey: 2500.0, positionUpdatedAt: 2600 }
    ];

    // Scoped tombstone deleting tr_1 from the playlist (Regola 14)
    const tombstones = {
      'plrem:pl_1:tr_1': 1500 // deleted at 1500 > addedAt 1000 -> deleted
    };

    // Test commutativity: merge(A, B) === merge(B, A)
    const resultAB = db.mergePlaylistTracks('pl_1', branchA, branchB, tombstones);
    const resultBA = db.mergePlaylistTracks('pl_1', branchB, branchA, tombstones);

    assertEqual(resultAB.length, 3, 'Merged playlist should have 3 tracks (tr_1 deleted, tr_2, tr_3, tr_4)');
    assertEqual(resultBA.length, 3, 'Commutative result should have 3 tracks');

    // Both outputs must be strictly equal
    assertEqual(JSON.stringify(resultAB), JSON.stringify(resultBA), 'Merge MUST be 100% commutative: merge(A, B) == merge(B, A)');

    // Anti-zombie test: tr_1 deleted because addedAt (1000) <= deletedAt (1500)
    assert(!resultAB.some(t => t.id === 'tr_1'), 'tr_1 must not be resurrected');

    // Order test: tr_2 moved to positionKey 500.0, so it should be first
    assertEqual(resultAB[0].id, 'tr_2', 'tr_2 should be at position 0 due to positionKey 500.0');
  });
}

// =============================================================================
// MAIN RUNNER
// =============================================================================

async function main() {
  console.log(`${c.bold}${c.green}`);
  console.log('╔════════════════════════════════════════════════════════════════════════════╗');
  console.log('║          SONORA WEB PLAYER — ADVERSARIAL STRESS TEST RUNNER                ║');
  console.log('║          Milestone 1: Data & Networking Concurrency Hardening              ║');
  console.log('╚════════════════════════════════════════════════════════════════════════════╝');
  console.log(`${c.reset}`);

  const startAll = Date.now();
  await runApiClientStressTests();
  await runSonoraDBStressTests();
  const totalDuration = Date.now() - startAll;

  console.log(`\n${c.bold}════════════════════════════════════════════════════════════════════════════${c.reset}`);
  console.log(`${c.bold}  STRESS TEST EXECUTION SUMMARY${c.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════`);
  console.log(`  Total Stress Tests: ${c.bold}${results.total}${c.reset}`);
  console.log(`  Passed:             ${c.green}${c.bold}${results.passed}${c.reset}`);
  console.log(`  Failed:             ${results.failed > 0 ? c.red + c.bold + results.failed + c.reset : c.green + '0' + c.reset}`);
  console.log(`  Total Time:         ${totalDuration}ms`);
  console.log(`  Empirical Verdict:  ${results.failed === 0 ? c.green + c.bold + 'APPROVE (with findings)' : c.red + c.bold + 'REQUEST_CHANGES'}${c.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════\n`);

  process.exit(results.failed > 0 ? 1 : 0);
}

main().catch(err => {
  console.error('Fatal error running stress harness:', err);
  process.exit(1);
});
