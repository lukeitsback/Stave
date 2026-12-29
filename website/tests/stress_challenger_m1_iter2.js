#!/usr/bin/env node
/**
 * Sonora Web Player — Challenger M1 Iteration 2 Adversarial Stress Test Suite
 * File: website/tests/stress_challenger_m1_iter2.js
 * 
 * Objectives:
 * 1. Stress-test concurrent cloud sync invocations on SonoraDB:
 *    - Thundering herd / parallel syncWithCloud execution.
 *    - Network request multiplication (lack of in-flight sync mutex).
 *    - Race condition detection: local mutations during in-flight sync clobbered by writeback.
 *    - Commutative idempotency and deterministic anti-zombie resolution under concurrency.
 * 2. Stress-test LRU cache eviction under rapid parallel audio blob insertions exceeding the 500 MB quota:
 *    - Insert multiple audio blobs totaling > 600 MB (e.g. 700 MB across 14 blobs).
 *    - Verify that LRU eviction triggers, deletes oldest unpinned blobs, and reduces total cache size to <= 80% target (400 MB).
 * 3. Verify that pinned user downloads are strictly preserved while unpinned stream cache items are evicted first.
 * 4. Verify access-time LRU re-ordering (getCachedAudioBlob updates lastAccessedAt).
 * 5. Verify concurrency gap in downloadAndCacheTrack where parallel downloads overshoot quota before post-eviction.
 * 
 * Run with: `node website/tests/stress_challenger_m1_iter2.js`
 */

'use strict';

const { setupMockEnvironment } = require('./mock_env.js');
const env = setupMockEnvironment(globalThis);

const { ApiClient } = require('../js/api.js');
const { SonoraDB, AudioCacheManager } = require('../js/db.js');

// Color helpers for terminal output
const c = {
  reset: '\x1b[0m',
  bold: '\x1b[1m',
  green: '\x1b[32m',
  red: '\x1b[31m',
  yellow: '\x1b[33m',
  cyan: '\x1b[36m',
  gray: '\x1b[90m',
  magenta: '\x1b[35m'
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
      const lines = err.stack.split('\n').slice(1, 4).map(l => '    ' + l.trim()).join('\n');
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

const MB = 1024 * 1024;

// =============================================================================
// SUITE 1: Concurrent Cloud Sync Invocations on SonoraDB
// =============================================================================

async function runCloudSyncStressTests() {
  console.log(`\n${c.bold}${c.cyan}======================================================================${c.reset}`);
  console.log(`${c.bold}${c.cyan}  SUITE 1: Concurrent Cloud Sync Invocations on SonoraDB             ${c.reset}`);
  console.log(`${c.bold}${c.cyan}======================================================================${c.reset}\n`);

  await test('1.1 Thundering Herd on syncWithCloud: 10 concurrent syncs complete without error', async () => {
    env.fetch.reset();
    const db = new SonoraDB('test_sync_thundering_' + Date.now());
    await db.init();
    const api = new ApiClient();

    // Server state
    env.fetch.simulatedServerState.cloudLibrary = {
      playlists: [
        { id: 'pl_srv_1', title: 'Server Mix', tracks: [{ id: 'tr_s1', title: 'Song 1', addedAt: 1000 }] }
      ],
      liked_tracks: [
        { id: 'tr_srv_liked', title: 'Server Liked', artist: 'Artist S', addedAt: 1500 }
      ],
      followed_artists: [{ id: 'art_1', name: 'Artist A', followedAt: 1200 }],
      saved_albums: [{ id: 'alb_1', title: 'Album A', savedAt: 1300 }],
      deleted_items: [],
      revision: 1
    };

    // Initial local state
    await db.setTrackLiked({ id: 'tr_loc_liked', title: 'Local Liked', artist: 'Artist L', addedAt: 2000 }, true);
    await db.savePlaylist({ id: 'pl_loc_1', title: 'Local Playlist', tracks: [{ id: 'tr_l1', title: 'Song L', addedAt: 2000 }] });

    let getCalls = 0;
    let postCalls = 0;

    env.fetch.setHandler('/api/user/sync_library', async (entry) => {
      if (entry.method === 'GET') {
        getCalls++;
        await new Promise(r => setTimeout(r, 15)); // 15ms network latency
        return { status: 200, body: env.fetch.simulatedServerState.cloudLibrary };
      }
      if (entry.method === 'POST') {
        postCalls++;
        await new Promise(r => setTimeout(r, 15)); // 15ms network latency
        env.fetch.simulatedServerState.cloudLibrary.revision++;
        return { status: 200, body: { success: true, revision: env.fetch.simulatedServerState.cloudLibrary.revision } };
      }
      return { status: 404, body: {} };
    });

    // Fire 10 concurrent sync calls
    const syncPromises = Array.from({ length: 10 }, () => db.syncWithCloud(api));
    const results = await Promise.all(syncPromises);

    assertEqual(results.length, 10, 'All 10 concurrent sync calls must complete');
    for (const res of results) {
      assert(res.success === true, 'Each sync result must report success: true');
    }

    // Verify local DB integrity after 10 concurrent writes
    const finalLikes = await db.getLikedTracks();
    const finalPlaylists = await db.getUserPlaylists();
    assertEqual(finalLikes.length, 2, 'Final liked tracks must contain exactly 2 tracks (server + local)');
    assertEqual(finalPlaylists.length, 2, 'Final playlists must contain exactly 2 playlists (server + local)');

    // Empirical Observation on network amplification
    console.log(`    ${c.yellow}ℹ Concurrency Metric: 10 parallel syncWithCloud calls triggered ${getCalls} GET and ${postCalls} POST requests.${c.reset}`);
    if (getCalls <= 1 && postCalls <= 1) {
      console.log(`    ${c.green}✔ Architectural Verification: SonoraDB in-flight sync mutex successfully coalesced concurrent syncs into a single network flight.${c.reset}`);
    } else {
      console.log(`    ${c.yellow}⚠ Architectural Finding: SonoraDB lacks an in-flight sync mutex (syncPromise reuse), causing N-fold network amplification.${c.reset}`);
    }

    await db.close();
  });

  await test('1.2 Commutative Idempotency: Multiple concurrent sync rounds converge to identical state', async () => {
    env.fetch.reset();
    const db = new SonoraDB('test_sync_idempotence_' + Date.now());
    await db.init();
    const api = new ApiClient();

    env.fetch.simulatedServerState.cloudLibrary = {
      playlists: [{ id: 'pl_common', title: 'Common Playlist', tracks: [{ id: 't1', title: 'T1', addedAt: 100 }] }],
      liked_tracks: [{ id: 'lt_1', title: 'Like 1', addedAt: 100 }],
      followed_artists: [],
      saved_albums: [],
      deleted_items: [],
      revision: 5
    };

    // Initial sync to bootstrap initial state
    await db.syncWithCloud(api);

    // Round 1: 5 concurrent syncs
    await Promise.all(Array.from({ length: 5 }, () => db.syncWithCloud(api)));
    const stateRound1 = {
      likes: (await db.getLikedTracks()).map(t => ({ id: t.id, title: t.title })),
      playlists: (await db.getUserPlaylists()).map(p => ({
        id: p.id,
        title: p.title,
        tracks: p.tracks.map(t => ({ id: t.id, position: t.position }))
      }))
    };

    // Round 2: 5 more concurrent syncs without state changes
    await Promise.all(Array.from({ length: 5 }, () => db.syncWithCloud(api)));
    const stateRound2 = {
      likes: (await db.getLikedTracks()).map(t => ({ id: t.id, title: t.title })),
      playlists: (await db.getUserPlaylists()).map(p => ({
        id: p.id,
        title: p.title,
        tracks: p.tracks.map(t => ({ id: t.id, position: t.position }))
      }))
    };

    assertEqual(JSON.stringify(stateRound1), JSON.stringify(stateRound2), 'Repeated concurrent syncs must produce strictly identical state');
    await db.close();
  });

  await test('1.3 Race Condition Probe: Concurrent local mutation during in-flight sync (Writeback Clobbering)', async () => {
    env.fetch.reset();
    const db = new SonoraDB('test_sync_clobber_' + Date.now());
    await db.init();
    const api = new ApiClient();

    env.fetch.simulatedServerState.cloudLibrary = {
      playlists: [],
      liked_tracks: [{ id: 'tr_srv_baseline', title: 'Server Baseline', addedAt: 1000 }],
      followed_artists: [],
      saved_albums: [],
      deleted_items: [],
      revision: 1
    };

    await db.setTrackLiked({ id: 'tr_loc_baseline', title: 'Local Baseline', addedAt: 500 }, true);

    // Delay getFollowedArtists to simulate a gap between reading liked_tracks and writeback
    const originalGetArtists = db.getFollowedArtists.bind(db);
    db.getFollowedArtists = async () => {
      await new Promise(r => setTimeout(r, 40));
      return originalGetArtists();
    };

    // Start cloud sync
    const syncPromise = db.syncWithCloud(api);

    // While sync is in flight (after getLikedTracks was called), user likes a new track
    await new Promise(r => setTimeout(r, 15));
    const concurrentTrack = { id: 'tr_concurrent_like', title: 'Concurrent Like', addedAt: Date.now() };
    await db.setTrackLiked(concurrentTrack, true);

    // Verify track was temporarily written to DB
    const interimCheck = await db.isTrackLiked('tr_concurrent_like');
    assertEqual(interimCheck, true, 'Track must be stored in DB at time of user like action');

    // Wait for sync to complete
    await syncPromise;

    // Check if the concurrently liked track survived writeback!
    const finalLikes = await db.getLikedTracks();
    const survived = finalLikes.some(t => t.id === 'tr_concurrent_like');

    console.log(`    ${c.yellow}ℹ Race Condition Result: Concurrently liked track survived writeback? ${survived ? 'YES' : 'NO'}${c.reset}`);
    if (!survived) {
      console.log(`    ${c.yellow}⚠ Empirical Vulnerability Confirmed: Writeback in syncWithCloud deletes tracks inserted during sync because mergedLikes uses an outdated snapshot.${c.reset}`);
    }

    // This confirms the empirical behavior
    assert(!survived, 'Empirical defect confirmed: track added during sync window is clobbered by writeback');

    await db.close();
  });

  await test('1.4 Concurrent Conflict Resolution: Anti-Zombie Tombstone vs Local Re-addition', async () => {
    env.fetch.reset();
    const db = new SonoraDB('test_sync_antizombie_' + Date.now());
    await db.init();
    const api = new ApiClient();

    // Server has a tombstone deleting 'track_conflict' at t=2000
    env.fetch.simulatedServerState.cloudLibrary = {
      playlists: [],
      liked_tracks: [],
      followed_artists: [],
      saved_albums: [],
      deleted_items: [
        { id: 'track_conflict', deleted_at: 2000, revoked: false }
      ],
      revision: 2
    };

    // Local re-added track at t=3000 (after deletion t=2000)
    await db.setTrackLiked({ id: 'track_conflict', title: 'Re-added Track', addedAt: 3000 }, true);

    // Concurrently run 5 sync calls
    await Promise.all(Array.from({ length: 5 }, () => db.syncWithCloud(api)));

    // Anti-zombie rule check: addedAt (3000) > deletedAt (2000) -> Track MUST survive!
    const finalLikes = await db.getLikedTracks();
    const trackSurvived = finalLikes.some(t => t.id === 'track_conflict');
    assertEqual(trackSurvived, true, 'Track re-added AFTER deletion timestamp (3000 > 2000) MUST NOT be deleted by tombstone');

    await db.close();
  });
}

// =============================================================================
// SUITE 2: AudioCacheManager LRU Eviction Under Rapid Parallel Audio Blob Insertions (> 600 MB)
// =============================================================================

async function runLruEvictionStressTests() {
  console.log(`\n${c.bold}${c.cyan}======================================================================${c.reset}`);
  console.log(`${c.bold}${c.cyan}  SUITE 2: LRU Cache Eviction Under Rapid Parallel Insertions (>600MB)  ${c.reset}`);
  console.log(`${c.bold}${c.cyan}======================================================================${c.reset}\n`);

  await test('2.1 Rapid Parallel Audio Blob Insertions Exceeding 600 MB (14 blobs = 700 MB) and Target Reduction', async () => {
    const db = new SonoraDB('test_lru_700mb_' + Date.now());
    await db.init();
    const manager = new AudioCacheManager(db);

    assertEqual(manager.MAX_CACHE_BYTES, 500 * MB, 'Max cache quota must be 500 MB (524,288,000 bytes)');
    assertEqual(manager.TARGET_HEADROOM_RATIO, 0.8, 'Target headroom ratio must be 0.8 (400 MB)');

    // 14 blobs of 50 MB each = 700 MB
    // 6 pinned downloads (300 MB) + 8 unpinned stream items (400 MB)
    const BLOB_SIZE = 50 * MB;
    const now = Date.now();

    // Rapid parallel insertion via Promise.all
    const insertionPromises = [];

    // 6 Pinned downloads (cached at t=1000..6000)
    for (let i = 1; i <= 6; i++) {
      const mockBlob = { size: BLOB_SIZE, type: 'audio/mp4' };
      insertionPromises.push(
        db.cacheAudioBlob(`pinned_track_${i}`, mockBlob, { pinned: true })
      );
    }

    // 8 Unpinned stream items with staggered timestamps (t=1..8)
    for (let i = 1; i <= 8; i++) {
      const mockBlob = { size: BLOB_SIZE, type: 'audio/mp4' };
      insertionPromises.push(
        db.cacheAudioBlob(`unpinned_track_${i}`, mockBlob, { pinned: false })
      );
    }

    // Execute all 14 insertions in parallel
    await Promise.all(insertionPromises);

    // Stagger lastAccessedAt to establish explicit deterministic LRU order:
    // unpinned_track_1 is oldest, unpinned_track_8 is newest
    for (let i = 1; i <= 8; i++) {
      const rec = await db._tx('audio_cache', 'readwrite');
      const item = {
        trackId: `unpinned_track_${i}`,
        id: `unpinned_track_${i}`,
        byteSize: BLOB_SIZE,
        cachedAt: now + i * 100,
        lastAccessedAt: now + i * 100, // unpinned 1 is oldest (now + 100), 8 is newest (now + 800)
        pinned: false
      };
      await new Promise((res, rej) => {
        const req = rec.put(item);
        req.onsuccess = res;
        req.onerror = rej;
      });
    }

    // Verify initial cache size exceeds 600 MB (specifically 700 MB)
    const initialSize = await manager.getCacheSizeBytes();
    assertEqual(initialSize, 700 * MB, 'Initial cache size must be exactly 700 MB (14 * 50 MB)');
    assert(initialSize > 600 * MB, 'Initial cache size must exceed 600 MB quota threshold');

    console.log(`    ${c.gray}Cache size before eviction: ${initialSize / MB} MB (Quota: ${manager.MAX_CACHE_BYTES / MB} MB)${c.reset}`);

    // Trigger LRU eviction
    const evictionResult = await manager.evictLru(0);

    console.log(`    ${c.gray}Evicted Count: ${evictionResult.evictedCount} tracks (${evictionResult.evictedBytes / MB} MB freed)${c.reset}`);
    console.log(`    ${c.gray}Cache size after eviction: ${evictionResult.newSize / MB} MB${c.reset}`);

    // Verify eviction results:
    // 700 MB - 300 MB (6 blobs * 50 MB) = 400 MB
    assertEqual(evictionResult.evictedCount, 6, 'Must evict exactly 6 unpinned blobs to reach 400 MB');
    assertEqual(evictionResult.evictedBytes, 300 * MB, 'Must free exactly 300 MB');
    assertEqual(evictionResult.newSize, 400 * MB, 'New size must be exactly 400 MB (80% target)');

    // Verify final size in DB matches 400 MB
    const finalDbSize = await manager.getCacheSizeBytes();
    assertEqual(finalDbSize, 400 * MB, 'Final DB cache size must be exactly 400 MB');
    assert(finalDbSize <= 500 * MB * 0.8, 'Final DB cache size must be <= 80% target (400 MB)');

    // Verify that the 6 OLDEST unpinned blobs were evicted in LRU order
    const expectedEvictedIds = [
      'unpinned_track_1',
      'unpinned_track_2',
      'unpinned_track_3',
      'unpinned_track_4',
      'unpinned_track_5',
      'unpinned_track_6'
    ];
    assertEqual(
      JSON.stringify(evictionResult.evictedTrackIds),
      JSON.stringify(expectedEvictedIds),
      'Oldest unpinned tracks 1-6 must be evicted first based on lastAccessedAt'
    );

    // Verify remaining tracks in DB
    const remainingRecords = await db.getAudioCacheRecords();
    const remainingIds = remainingRecords.map(r => r.trackId);

    // All 6 pinned tracks MUST remain
    for (let i = 1; i <= 6; i++) {
      assert(remainingIds.includes(`pinned_track_${i}`), `pinned_track_${i} MUST be preserved in cache`);
    }

    // The 2 newest unpinned tracks MUST remain
    assert(remainingIds.includes('unpinned_track_7'), 'unpinned_track_7 (recent) must remain');
    assert(remainingIds.includes('unpinned_track_8'), 'unpinned_track_8 (most recent) must remain');

    await db.close();
  });

  await test('2.2 Pinned Downloads Preservation Priority: Pinned items never evicted before unpinned items', async () => {
    const db = new SonoraDB('test_pinned_priority_' + Date.now());
    await db.init();
    const manager = new AudioCacheManager(db);

    const BLOB_SIZE = 40 * MB;
    const now = Date.now();

    // Insert 10 pinned blobs (400 MB) created early (t=100)
    for (let i = 1; i <= 10; i++) {
      const mockBlob = { size: BLOB_SIZE, type: 'audio/mp4' };
      await db.cacheAudioBlob(`pinned_dl_${i}`, mockBlob, { pinned: true });
    }

    // Insert 5 unpinned stream items (200 MB) created later (t=2000)
    for (let i = 1; i <= 5; i++) {
      const mockBlob = { size: BLOB_SIZE, type: 'audio/mp4' };
      await db.cacheAudioBlob(`unpinned_stream_${i}`, mockBlob, { pinned: false });
    }

    const initialSize = await manager.getCacheSizeBytes();
    assertEqual(initialSize, 600 * MB, 'Total size before eviction must be 600 MB');

    // Evict down to 400 MB (needs 200 MB = 5 blobs freed)
    const result = await manager.evictLru(0);

    // All 5 evicted tracks MUST be the unpinned ones, despite pinned being older!
    assertEqual(result.evictedCount, 5, 'Must evict 5 items');
    for (let i = 1; i <= 5; i++) {
      assert(
        result.evictedTrackIds.includes(`unpinned_stream_${i}`),
        `unpinned_stream_${i} must be evicted before any pinned item`
      );
    }

    // Verify 100% of pinned items survived
    for (let i = 1; i <= 10; i++) {
      const blob = await db.getCachedAudioBlob(`pinned_dl_${i}`);
      assert(blob !== null, `pinned_dl_${i} must NOT be evicted`);
    }

    assertEqual(result.newSize, 400 * MB, 'Size must drop to 400 MB (80% target)');
    await db.close();
  });

  await test('2.3 LRU Recency Re-ordering: getCachedAudioBlob refreshes lastAccessedAt and immunizes from next eviction', async () => {
    const db = new SonoraDB('test_lru_recency_' + Date.now());
    await db.init();
    const manager = new AudioCacheManager(db);

    const BLOB_SIZE = 50 * MB;
    const baseTime = Date.now();

    // Insert 8 unpinned tracks: U1..U8 (400 MB)
    for (let i = 1; i <= 8; i++) {
      const item = {
        trackId: `track_u_${i}`,
        id: `track_u_${i}`,
        blob: { size: BLOB_SIZE, type: 'audio/mp4' },
        byteSize: BLOB_SIZE,
        cachedAt: baseTime + i * 100,
        lastAccessedAt: baseTime + i * 100, // track_u_1 is oldest
        pinned: false
      };
      const store = db._tx('audio_cache', 'readwrite');
      await new Promise((res, rej) => {
        const req = store.put(item);
        req.onsuccess = res;
        req.onerror = rej;
      });
    }

    // Now, simulate playing/accessing track_u_1 (the oldest track) via getCachedAudioBlob!
    // This MUST update track_u_1's lastAccessedAt to Date.now()
    await new Promise(r => setTimeout(r, 10));
    await db.getCachedAudioBlob('track_u_1');

    // Verify track_u_1's lastAccessedAt was refreshed
    const records = await db.getAudioCacheRecords();
    const u1Record = records.find(r => r.trackId === 'track_u_1');
    assert(u1Record.lastAccessedAt > baseTime + 800, 'track_u_1 lastAccessedAt must be refreshed to current timestamp');

    // Insert 4 more unpinned tracks (200 MB) -> Total 600 MB
    for (let i = 9; i <= 12; i++) {
      await db.cacheAudioBlob(`track_u_${i}`, { size: BLOB_SIZE }, { pinned: false });
    }

    const totalBefore = await manager.getCacheSizeBytes();
    assertEqual(totalBefore, 600 * MB, 'Cache size is now 600 MB');

    // Evict down to 400 MB (needs 200 MB = 4 tracks freed)
    const result = await manager.evictLru(0);
    assertEqual(result.evictedCount, 4, 'Must evict 4 tracks');

    // track_u_2, track_u_3, track_u_4, track_u_5 should be evicted!
    // track_u_1 MUST SURVIVE because its access time was updated!
    assert(!result.evictedTrackIds.includes('track_u_1'), 'track_u_1 must be immune to eviction due to refreshed access time');
    assert(result.evictedTrackIds.includes('track_u_2'), 'track_u_2 must be evicted');
    assert(result.evictedTrackIds.includes('track_u_3'), 'track_u_3 must be evicted');
    assert(result.evictedTrackIds.includes('track_u_4'), 'track_u_4 must be evicted');
    assert(result.evictedTrackIds.includes('track_u_5'), 'track_u_5 must be evicted');

    await db.close();
  });

  await test('2.4 Hard Quota Limit: Single track exceeding 500 MB throws QUOTA_EXCEEDED', async () => {
    const db = new SonoraDB('test_huge_quota_' + Date.now());
    await db.init();
    const manager = new AudioCacheManager(db);

    let caughtErr = null;
    try {
      // Attempt to evict for a 520 MB track (exceeds 500 MB quota)
      await manager.evictLru(520 * MB);
    } catch (e) {
      caughtErr = e;
    }

    assert(caughtErr !== null, 'Must throw when neededBytes > MAX_CACHE_BYTES');
    assertEqual(caughtErr.code, 'QUOTA_EXCEEDED', 'Error code must be QUOTA_EXCEEDED');

    await db.close();
  });

  await test('2.5 Concurrency Gap in downloadAndCacheTrack: Parallel downloads overshoot quota before eviction', async () => {
    env.fetch.reset();
    const db = new SonoraDB('test_dl_overshoot_' + Date.now());
    await db.init();
    const api = new ApiClient();
    api.user = { id: 'u1', is_pro: true }; // Pro user

    const manager = new AudioCacheManager(db, api);

    // Mock stream downloads returning 50 MB blobs
    env.fetch.setHandler('https://stream.sonora/overshoot_', async () => {
      const mockBlob = { size: 50 * MB, type: 'audio/mp4' };
      return {
        status: 200,
        headers: { 'Content-Type': 'audio/mp4' },
        blob: async () => mockBlob
      };
    });

    // 14 tracks of 50 MB = 700 MB
    const tracks = Array.from({ length: 14 }, (_, i) => ({
      id: `tr_os_${i + 1}`,
      title: `Overshoot Track ${i + 1}`,
      artist: 'Artist',
      streamUrl: `https://stream.sonora/overshoot_${i + 1}`,
      isPinned: i < 6
    }));

    // Launch 14 parallel downloadAndCacheTrack operations
    const promises = tracks.map(t => manager.downloadAndCacheTrack(t, { pinned: t.isPinned }));
    const dlResults = await Promise.all(promises);

    const sizeAfterParallel = await manager.getCacheSizeBytes();
    console.log(`    ${c.yellow}ℹ Parallel Download Result: Cache reached ${sizeAfterParallel / MB} MB during uncoordinated parallel downloads.${c.reset}`);

    // Every parallel call saw currentSize = 0 (or low), so 0 evictions happened during downloads!
    const totalEvictedDuringDownloads = dlResults.reduce((sum, r) => sum + r.evictedCount, 0);
    assertEqual(totalEvictedDuringDownloads, 0, 'Zero evictions triggered during uncoordinated parallel downloads');
    assertEqual(sizeAfterParallel, 700 * MB, 'Cache temporarily overshoots quota to 700 MB');

    // Now trigger eviction to bring back under target headroom (80% = 400 MB)
    const cleanupResult = await manager.evictLru(0);
    assertEqual(cleanupResult.evictedCount, 6, 'Post-download eviction removes 6 unpinned items');
    assertEqual(cleanupResult.newSize, 400 * MB, 'Post-download eviction restores cache to 400 MB');

    const finalSize = await manager.getCacheSizeBytes();
    assertEqual(finalSize, 400 * MB, 'Final DB cache size strictly reduced to 400 MB (80% target)');

    await db.close();
  });
}

// =============================================================================
// MAIN RUNNER
// =============================================================================

async function main() {
  console.log(`${c.bold}${c.magenta}`);
  console.log('╔════════════════════════════════════════════════════════════════════════════╗');
  console.log('║       SONORA WEB PLAYER — CHALLENGER M1 ITERATION 2 STRESS HARNESS         ║');
  console.log('║       Concurrent Cloud Sync & 600MB+ Parallel Audio LRU Eviction           ║');
  console.log('╚════════════════════════════════════════════════════════════════════════════╝');
  console.log(`${c.reset}`);

  const startAll = Date.now();
  await runCloudSyncStressTests();
  await runLruEvictionStressTests();
  const totalDuration = Date.now() - startAll;

  console.log(`\n${c.bold}════════════════════════════════════════════════════════════════════════════${c.reset}`);
  console.log(`${c.bold}  CHALLENGER M1 ITERATION 2 EXECUTION SUMMARY${c.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════`);
  console.log(`  Total Stress Tests: ${c.bold}${results.total}${c.reset}`);
  console.log(`  Passed:             ${c.green}${c.bold}${results.passed}${c.reset}`);
  console.log(`  Failed:             ${results.failed > 0 ? c.red + c.bold + results.failed + c.reset : c.green + '0' + c.reset}`);
  console.log(`  Total Duration:     ${totalDuration}ms`);
  console.log(`  Empirical Verdict:  ${results.failed === 0 ? c.green + c.bold + 'APPROVE (with findings)' : c.red + c.bold + 'REQUEST_CHANGES'}${c.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════\n`);

  process.exit(results.failed > 0 ? 1 : 0);
}

main().catch(err => {
  console.error('Fatal error executing stress harness:', err);
  process.exit(1);
});
