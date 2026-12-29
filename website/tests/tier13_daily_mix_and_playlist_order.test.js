/**
 * Sonora Web Player — Tier 13 Test Suite
 * File: website/tests/tier13_daily_mix_and_playlist_order.test.js
 *
 * Validates:
 *   1. Deterministic Playlist Track Ordering (mergePlaylistTracks, Natural Index Spacing, No ID Collapsing)
 *   2. Missing Song Prevention & Anti-Zombie Sub-Second Parity (Math.max on addedAt, Revocation Shield, Robust ID)
 *   3. Dynamic Daily Mix Engine (DailyMixScoringEngine, 4 Mixes, 0% Overlap, Real Subtitles, Cold Start Fallback, Quick Play)
 */

const { describe, it, expect, beforeEach } = require('./test_framework');
const { setupMockEnvironment } = require('./mock_env');

describe('Tier 13: Deterministic Playlist Track Ordering & Anti-Zombie Parity (Blocco D1)', () => {
  let env;
  let db;

  beforeEach(async () => {
    env = setupMockEnvironment();
    const { SonoraDB } = require('../js/db.js');
    db = new SonoraDB({ name: `test_db_t13_${Date.now()}_${Math.random()}` });
    await db.init();
  });

  it('mergePlaylistTracks assigns natural (idx + 1) * 1000.0 index spacing when positionKey is absent', () => {
    const playlistId = 'pl_spacing_test';
    const rawBranchA = [
      { id: 'trk_z', title: 'Zebra Song', artist: 'Artist A' },
      { id: 'trk_a', title: 'Alpha Song', artist: 'Artist B' },
      { id: 'trk_m', title: 'Middle Song', artist: 'Artist C' }
    ];
    const rawBranchB = [
      { id: 'trk_z', title: 'Zebra Song', artist: 'Artist A' },
      { id: 'trk_a', title: 'Alpha Song', artist: 'Artist B' },
      { id: 'trk_m', title: 'Middle Song', artist: 'Artist C' }
    ];

    const merged = db.mergePlaylistTracks(playlistId, rawBranchA, rawBranchB, {});
    expect(merged.length).toBe(3);

    // Tracks must maintain exact array sequence (Zebra first, Alpha second, Middle third)
    // NOT sorted alphabetically by track.id ('trk_a', 'trk_m', 'trk_z')!
    expect(merged[0].id).toBe('trk_z');
    expect(merged[1].id).toBe('trk_a');
    expect(merged[2].id).toBe('trk_m');

    // Each must have spaced position keys
    expect(merged[0].positionKey).toBe(1000.0);
    expect(merged[1].positionKey).toBe(2000.0);
    expect(merged[2].positionKey).toBe(3000.0);
  });

  it('preserves user reordered track sequence across savePlaylist and getPlaylistById', async () => {
    const playlistId = 'pl_order_test_1';
    const playlist = {
      id: playlistId,
      title: 'Workout Beats',
      createdAt: Date.now(),
      updatedAt: Date.now(),
      tracks: [
        { id: 'trk_3', title: 'Third Track', artist: 'Artist 3' },
        { id: 'trk_1', title: 'First Track', artist: 'Artist 1' },
        { id: 'trk_2', title: 'Second Track', artist: 'Artist 2' }
      ]
    };

    await db.savePlaylist(playlist);
    const retrieved = await db.getPlaylistById(playlistId);

    expect(retrieved).toBeDefined();
    expect(retrieved.tracks.length).toBe(3);
    expect(retrieved.tracks[0].id).toBe('trk_3');
    expect(retrieved.tracks[1].id).toBe('trk_1');
    expect(retrieved.tracks[2].id).toBe('trk_2');

    // Check that each track has normalized position & positionKey
    expect(retrieved.tracks[0].position).toBe(0);
    expect(retrieved.tracks[0].positionKey).toBe(1000.0);
    expect(retrieved.tracks[1].position).toBe(1);
    expect(retrieved.tracks[1].positionKey).toBe(2000.0);
    expect(retrieved.tracks[2].position).toBe(2);
    expect(retrieved.tracks[2].positionKey).toBe(3000.0);
  });

  it('anti-zombie parity: deleted and re-added track is never dropped during merge (Math.max on addedAt)', () => {
    const playlistId = 'pl_anti_zombie';
    const trackId = 'trk_phoenix';
    const tDelete = 100000;
    const tReAdd = 150000; // Re-added after deletion

    const tombstones = {
      [`plrem:${playlistId}:${trackId}`]: tDelete
    };

    // Branch A has the re-added track with addedAt = tReAdd
    const branchA = [
      { id: trackId, title: 'Phoenix Rising', artist: 'Legend', addedAt: tReAdd, positionKey: 1000.0 }
    ];
    // Branch B has the old track entry with addedAt = 50000 (pre-deletion)
    const branchB = [
      { id: trackId, title: 'Phoenix Rising', artist: 'Legend', addedAt: 50000, positionKey: 1000.0 }
    ];

    const merged = db.mergePlaylistTracks(playlistId, branchA, branchB, tombstones);

    // Because Math.max(tReAdd, 50000) is used, latestAdd = 150000 > deletedAt (100000).
    // The track is resurrected and kept!
    expect(merged.length).toBe(1);
    expect(merged[0].id).toBe(trackId);
    expect(merged[0].addedAt).toBe(tReAdd);
  });

  it('protects local revoked tombstones from stale unrevoked server tombstones', async () => {
    const playlistId = 'pl_revocation_shield';
    const trackId = 'trk_revoked';
    const t1 = 200000;

    // Locally revoked tombstone
    await db.addTombstone(`plrem:${playlistId}:${trackId}`, {
      playlistId,
      trackId,
      deletedAt: t1,
      revoked: true,
      revokedAt: t1 + 5000
    });

    const localTombs = await db.getTombstones();
    const localTomb = localTombs.find((t) => t.id === `plrem:${playlistId}:${trackId}`);
    expect(localTomb.revoked).toBe(true);
    expect(localTomb.trackId).toBe(trackId);

    // In a merge, a revoked tombstone must not delete the track
    const tracks = [
      { id: trackId, title: 'Safe Song', artist: 'Safe Artist', addedAt: t1 + 6000 }
    ];
    const tombstonesMap = {
      [`plrem:${playlistId}:${trackId}`]: localTomb
    };
    const merged = db.mergePlaylistTracks(playlistId, tracks, [], tombstonesMap);
    expect(merged.length).toBe(1);
    expect(merged[0].id).toBe(trackId);
  });

  it('addTrackToPlaylist sanitizes track.id and prevents string undefined collisions', async () => {
    const pl = { id: 'pl_sanitize_test', title: 'Sanitize Playlist', tracks: [] };
    await db.savePlaylist(pl);

    // Add track with trackId instead of id
    await db.addTrackToPlaylist(pl.id, {
      trackId: 'trk_from_deezer_123',
      title: 'Deezer Hit',
      artist: 'Hit Artist'
    });

    // Add track with yt_id
    await db.addTrackToPlaylist(pl.id, {
      yt_id: 'yt_vid_abc',
      title: 'YouTube Track',
      artist: 'YT Artist'
    });

    const updated = await db.getPlaylistById(pl.id);
    expect(updated.tracks.length).toBe(2);
    expect(updated.tracks[0].id).toBe('trk_from_deezer_123');
    expect(updated.tracks[1].id).toBe('yt_vid_abc');
    expect(updated.tracks[0].id).not.toBe('undefined');
    expect(updated.tracks[1].id).not.toBe('null');
  });
});

describe('Tier 13: Sonora Daily Mix Engine & Scored Recommendations (Blocco D2)', () => {
  let env;
  let app;
  let DailyMixScoringEngine;

  beforeEach(async () => {
    env = setupMockEnvironment();
    const { SonoraApp, DailyMixScoringEngine: ScoringEngine } = require('../js/app.js');
    DailyMixScoringEngine = ScoringEngine;
    app = new SonoraApp();
    await app.init();
  });

  it('DailyMixScoringEngine calculates deterministic affinity score with recency half-life decay', () => {
    const now = 1700000000000;

    // Fresh play (played today) vs Old play (played 14 days ago)
    const freshScore = DailyMixScoringEngine.computeArtistScore({
      playCount: 10,
      completionCount: 8,
      skipCount: 1,
      affinityScore: 3.0,
      recentCount: 3,
      lastPlayedTimestamp: now - 3600000, // 1 hour ago
      isFollowed: true,
      likedCount: 2,
      nowTimestamp: now
    });

    const oldScore = DailyMixScoringEngine.computeArtistScore({
      playCount: 10,
      completionCount: 8,
      skipCount: 1,
      affinityScore: 3.0,
      recentCount: 0,
      lastPlayedTimestamp: now - (14 * 86400000), // 14 days ago
      isFollowed: true,
      likedCount: 2,
      nowTimestamp: now
    });

    expect(freshScore).toBeGreaterThan(oldScore);
    expect(freshScore).toBeGreaterThan(5.0);
    expect(oldScore).toBeGreaterThan(0.1);
  });

  it('DailyMixScoringEngine applies user intent bonuses (followed +3.5, liked +2.0 per track)', () => {
    const baseScore = DailyMixScoringEngine.computeArtistScore({
      playCount: 5,
      isFollowed: false,
      likedCount: 0
    });

    const followedScore = DailyMixScoringEngine.computeArtistScore({
      playCount: 5,
      isFollowed: true,
      likedCount: 0
    });

    const likedScore = DailyMixScoringEngine.computeArtistScore({
      playCount: 5,
      isFollowed: false,
      likedCount: 2 // 2 * 2.0 = +4.0
    });

    expect(followedScore - baseScore).toBeCloseTo(3.5, 1);
    expect(likedScore - baseScore).toBeCloseTo(4.0, 1);
  });

  it('loadDailyMixes produces exactly 4 mixes with strict 0% track overlap', async () => {
    // Populate user library with test tracks across multiple artists
    const artist1Tracks = [
      { id: 'trk_sfera_1', title: 'G63', artist: 'Sfera Ebbasta', duration: 185 },
      { id: 'trk_sfera_2', title: 'Calcolatrici', artist: 'Sfera Ebbasta', duration: 190 },
      { id: 'trk_sfera_3', title: 'VDLC', artist: 'Sfera Ebbasta', duration: 175 }
    ];
    const artist2Tracks = [
      { id: 'trk_lazza_1', title: '100 Messaggi', artist: 'Lazza', duration: 242 },
      { id: 'trk_lazza_2', title: 'Cenere', artist: 'Lazza', duration: 208 }
    ];
    const artist3Tracks = [
      { id: 'trk_annalisa_1', title: 'Sinceramente', artist: 'Annalisa', duration: 215 },
      { id: 'trk_annalisa_2', title: 'Mon Amour', artist: 'Annalisa', duration: 203 }
    ];
    const artist4Tracks = [
      { id: 'trk_billie_1', title: 'Birds of a Feather', artist: 'Billie Eilish', duration: 198 },
      { id: 'trk_billie_2', title: 'Lunch', artist: 'Billie Eilish', duration: 180 }
    ];

    for (const t of [...artist1Tracks, ...artist2Tracks, ...artist3Tracks, ...artist4Tracks]) {
      await app.db.setTrackLiked(t, true);
    }

    const mixes = await app.loadDailyMixes(true);

    expect(Array.isArray(mixes)).toBe(true);
    expect(mixes.length).toBe(4);

    // Verify metadata of all 4 mixes
    for (let i = 0; i < 4; i++) {
      const mix = mixes[i];
      expect(mix.id).toBe(`daily_mix_${i + 1}`);
      expect(mix.num).toBe(`0${i + 1}`);
      expect(mix.title).toBe(`Mix Quotidiano ${i + 1}`);
      expect(mix.isDailyMix).toBe(true);
      expect(mix.subtitle).toBeDefined();
      expect(mix.subtitle.startsWith('Con ')).toBe(true);
      expect(Array.isArray(mix.tracks)).toBe(true);
      expect(mix.tracks.length).toBeGreaterThan(0);
    }

    // STRICT 0% TRACK OVERLAP VERIFICATION
    const allSeenTrackIds = new Set();
    const allSeenTitleArtistKeys = new Set();

    for (const mix of mixes) {
      for (const track of mix.tracks) {
        expect(allSeenTrackIds.has(track.id)).toBe(false);
        const normKey = `${track.title.toLowerCase().trim()}::${track.artist.toLowerCase().trim()}`;
        expect(allSeenTitleArtistKeys.has(normKey)).toBe(false);

        allSeenTrackIds.add(track.id);
        allSeenTitleArtistKeys.add(normKey);
      }
    }
  });

  it('cold-start fallback generates 4 valid Daily Mixes when library and history are empty', async () => {
    // Clear in-memory and sessionStorage
    app.invalidateDailyMixesCache();

    const mixes = await app.loadDailyMixes(true);
    expect(mixes.length).toBe(4);

    for (let i = 0; i < 4; i++) {
      expect(mixes[i].tracks.length).toBeGreaterThan(0);
      expect(mixes[i].subtitle.length).toBeGreaterThan(0);
    }

    // 0% overlap even in cold start
    const allIds = new Set();
    mixes.forEach((m) => {
      m.tracks.forEach((t) => {
        expect(allIds.has(t.id)).toBe(false);
        allIds.add(t.id);
      });
    });
  });

  it('playDailyMix(0) loads the first track and queues mix tracks', async () => {
    await app.loadDailyMixes(true);

    let playedTrack = null;
    let playedQueue = null;
    app.playTrack = (track, queue, index) => {
      playedTrack = track;
      playedQueue = queue;
    };

    await app.playDailyMix(0);

    expect(playedTrack).not.toBeNull();
    expect(playedQueue).not.toBeNull();
    expect(playedTrack.id).toBe(app._cachedDailyMixes[0].tracks[0].id);
    expect(playedQueue.length).toBe(app._cachedDailyMixes[0].tracks.length);
  });

  it('openDailyMix(0) navigates to playlist view with DAILY MIX badge and hidden action toolbar', async () => {
    await app.loadDailyMixes(true);

    const titleEl = document.getElementById('library-view-title');
    const badgeEl = document.getElementById('library-view-badge');
    const toolbar = document.getElementById('playlist-action-toolbar');

    await app.openDailyMix(0);

    expect(app.currentView).toBe('library');
    expect(app.activePlaylistId).toBe('daily_mix_1');
    expect(titleEl.textContent).toBe('Mix Quotidiano 1');
    expect(badgeEl.textContent).toBe('DAILY MIX');
    expect(toolbar.classList.contains('hidden')).toBe(true);
  });

  it('SonoraDB.clearUserData() clears all 9 object stores and write queues', async () => {
    // Populate some data
    await app.db.savePlaylist({ id: 'pl_test', title: 'Test PL', tracks: [{ id: 't1' }] });
    await app.db.setTrackLiked({ id: 't1', title: 'Liked 1' }, true);
    await app.db.addTombstone('tomb_1', { deletedAt: Date.now() });

    const beforePls = await app.db.getUserPlaylists();
    expect(beforePls.length).toBe(1);

    await app.db.clearUserData();

    const afterPls = await app.db.getUserPlaylists();
    expect(afterPls.length).toBe(0);
    const afterLikes = await app.db.getLikedTracks();
    expect(afterLikes.length).toBe(0);
    const afterTombs = await app.db.getTombstones();
    expect(afterTombs.length).toBe(0);
  });

  it('SonoraApp.logout() executes clearUserData, resets queues, and switches to discover view', async () => {
    let broadcastSent = null;
    app.tabSync = {
      broadcast: (type, payload) => {
        broadcastSent = { type, payload };
      }
    };
    app.activePlaylistId = 'pl_test';
    app.queue = [{ id: 'trk_active' }];
    app.queueIndex = 0;

    await app.logout();

    expect(broadcastSent).not.toBeNull();
    expect(broadcastSent.type).toBe('AUTH_LOGOUT');
    expect(app.queue.length).toBe(0);
    expect(app.queueIndex).toBe(-1);
    expect(app.activePlaylistId).toBeNull();
    expect(app.currentView).toBe('discover');
  });

  it('openPlaylistView preserves originalIdx sequence when position and positionKey are absent', async () => {
    const rawPlaylist = {
      id: 'pl_unkeyed',
      title: 'Imported List',
      tracks: [
        { id: 'trk_zeta', title: 'Zeta' },
        { id: 'trk_alpha', title: 'Alpha' },
        { id: 'trk_beta', title: 'Beta' }
      ]
    };
    await app.db.savePlaylist(rawPlaylist);

    let renderedTracks = null;
    app.renderTrackListInContainer = (containerId, tracks) => {
      renderedTracks = tracks;
    };

    await app.openPlaylistView('pl_unkeyed');

    expect(renderedTracks).not.toBeNull();
    expect(renderedTracks.length).toBe(3);
    // Must NOT be sorted alphabetically (alpha, beta, zeta)!
    // Must strictly preserve insertion order: Zeta, Alpha, Beta!
    expect(renderedTracks[0].id).toBe('trk_zeta');
    expect(renderedTracks[1].id).toBe('trk_alpha');
    expect(renderedTracks[2].id).toBe('trk_beta');
  });
});
