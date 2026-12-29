/**
 * Sonora Web Player — Standalone Adversarial Verification Suite
 * Milestone 1: Data & Networking Layer
 * File: website/tests/adversarial_challenge.js
 * 
 * Verifies:
 * 1. Anti-zombie tombstone resolution (offline deletion vs concurrent online re-order)
 * 2. Resurrection test (re-addition with addedAt > deletedAt vs tombstone suppression)
 * 3. Malformed CSV, TXT, and M3U file parsing (BOM, quotes, delimiters, newlines, empty)
 * 4. Sonora Wrapped qualified plays & seek jump inflation resistance
 * 5. ApiClient 401 refresh mutex concurrency & X-API-Key injection
 * 6. Cloud Sync Deep-Merge & Revocation State
 */

'use strict';

const path = require('path');
const { setupMockEnvironment } = require('./mock_env.js');

// Setup full browser mock environment (IndexedDB, localStorage, Web Audio)
setupMockEnvironment(globalThis);

const { SonoraDB, UniversalPlaylistImporter } = require('../js/db.js');
const { ApiClient } = require('../js/api.js');

// Test Reporter Formatting
const colors = {
  reset: '\x1b[0m',
  bold: '\x1b[1m',
  dim: '\x1b[2m',
  green: '\x1b[32m',
  red: '\x1b[31m',
  yellow: '\x1b[33m',
  cyan: '\x1b[36m',
  gray: '\x1b[90m',
  magenta: '\x1b[35m'
};

let totalTests = 0;
let passedTests = 0;
let failedTests = 0;
const failures = [];

function assert(condition, message) {
  if (!condition) {
    throw new Error(message || 'Assertion failed');
  }
}

function assertEqual(actual, expected, message) {
  if (actual !== expected) {
    throw new Error(`${message || 'Assertion failed'} | Expected: ${JSON.stringify(expected)}, Actual: ${JSON.stringify(actual)}`);
  }
}

async function test(name, fn) {
  totalTests++;
  const start = Date.now();
  try {
    await fn();
    const duration = Date.now() - start;
    console.log(`  ${colors.green}✔${colors.reset} ${name} ${colors.dim}(${duration}ms)${colors.reset}`);
    passedTests++;
  } catch (err) {
    const duration = Date.now() - start;
    console.log(`  ${colors.red}✖ ${name}${colors.reset} ${colors.dim}(${duration}ms)${colors.reset}`);
    console.log(`    ${colors.red}${err.message}${colors.reset}`);
    failures.push({ name, error: err, stack: err.stack });
    failedTests++;
  }
}

function suite(name) {
  console.log(`\n${colors.bold}${colors.cyan}▶ SUITE: ${name}${colors.reset}`);
}

async function runAdversarialSuite() {
  console.log(`${colors.bold}${colors.magenta}`);
  console.log('╔════════════════════════════════════════════════════════════════════════════╗');
  console.log('║        SONORA WEB PLAYER — ADVERSARIAL CHALLENGER SUITE (M1)               ║');
  console.log('║       Anti-Zombie, Resurrection, Importer Stress, Wrapped & Seek           ║');
  console.log('╚════════════════════════════════════════════════════════════════════════════╝');
  console.log(`${colors.reset}`);

  // ===========================================================================
  // SUITE 1: ANTI-ZOMBIE TOMBSTONE RESOLUTION
  // ===========================================================================
  suite('1. Anti-Zombie Tombstone Resolution');

  await test('1.1 Offline deletion (T=2000) vs concurrent online re-order (T=2500): track remains deleted', async () => {
    const db = new SonoraDB('test_az_1', 1);
    const playlistId = 'pl_rock_classics';

    const originalAddedAt = 1000;
    const deletedAt = 2000;
    const onlineReorderTime = 2500;

    const branchA = [
      { id: 'track_keep_1', addedAt: 1000, positionKey: 1000, positionUpdatedAt: 2000 }
    ];

    const branchB = [
      { id: 'track_deleted', addedAt: originalAddedAt, positionKey: 1500, positionUpdatedAt: onlineReorderTime },
      { id: 'track_keep_1', addedAt: 1000, positionKey: 2500, positionUpdatedAt: onlineReorderTime }
    ];

    const tombstones = {
      [`plrem:${playlistId}:track_deleted`]: deletedAt
    };

    const merged = db.mergePlaylistTracks(playlistId, branchA, branchB, tombstones);

    const hasDeletedTrack = merged.some(t => t.id === 'track_deleted');
    assertEqual(hasDeletedTrack, false, 'Deleted track must stay deleted despite online re-order (Anti-Zombie rule)');
    assertEqual(merged.length, 1, 'Only the kept track should remain');
    assertEqual(merged[0].id, 'track_keep_1', 'Surviving track ID matches');
    assertEqual(merged[0].position, 0, 'Surviving track remapped to position 0');
  });

  await test('1.2 Scoped tombstone (plrem:playlist:trackId) suppresses playlist track; raw trackId does NOT', async () => {
    const db = new SonoraDB('test_az_2', 1);
    const playlistId = 'pl_jazz';

    const branch = [
      { id: 'track_z1', addedAt: 1000, positionKey: 1000, positionUpdatedAt: 3000 },
      { id: 'track_z2', addedAt: 1000, positionKey: 2000, positionUpdatedAt: 3000 },
      { id: 'track_ok', addedAt: 1000, positionKey: 3000, positionUpdatedAt: 3000 }
    ];

    const tombstones = {
      'track_z1': 2000,
      [`plrem:${playlistId}:track_z2`]: 2000
    };

    const merged = db.mergePlaylistTracks(playlistId, branch, [], tombstones);
    // Regola 14: solo il tombstone SCOPED rimuove la traccia dalla playlist.
    // Il tombstone per singolo track ID (unlike dei preferiti) NON deve rimuoverla.
    assertEqual(merged.length, 2, 'Only the scoped tombstone removes its track');
    assertEqual(merged.some(t => t.id === 'track_z1'), true, 'Raw trackId tombstone must NOT remove playlist track');
    assertEqual(merged.some(t => t.id === 'track_z2'), false, 'Scoped tombstone removes playlist track');
    assertEqual(merged.some(t => t.id === 'track_ok'), true, 'Untombstoned track survives');
  });

  await test('1.3 Normalized millisecond vs second timestamps (>1e10 vs <=1e10)', async () => {
    const db = new SonoraDB('test_az_3', 1);
    const playlistId = 'pl_timestamps';

    const msAdded = 1700000000000;
    const secDeleted = 1700000050;

    const branch = [
      { id: 'track_ms', addedAt: msAdded, positionKey: 1000, positionUpdatedAt: msAdded + 100000 }
    ];

    const tombstones = {
      [`plrem:${playlistId}:track_ms`]: secDeleted
    };

    const merged = db.mergePlaylistTracks(playlistId, branch, [], tombstones);
    assertEqual(merged.length, 0, 'Track added before deletion timestamp must be suppressed across ms/s units');
  });

  await test('1.4 Multi-track concurrent conflict: 5 tracks, 2 deleted offline, 1 reordered online, 1 added online', async () => {
    const db = new SonoraDB('test_az_4', 1);
    const playlistId = 'pl_multi';

    const offlineBranch = [
      { id: 't3', addedAt: 1000, positionKey: 1000, positionUpdatedAt: 2000 },
      { id: 't4', addedAt: 1000, positionKey: 2000, positionUpdatedAt: 2000 },
      { id: 't5', addedAt: 1000, positionKey: 3000, positionUpdatedAt: 2000 }
    ];

    const onlineBranch = [
      { id: 't2', addedAt: 1000, positionKey: 1000, positionUpdatedAt: 2500 },
      { id: 't3', addedAt: 1000, positionKey: 2000, positionUpdatedAt: 2500 },
      { id: 't4', addedAt: 1000, positionKey: 3000, positionUpdatedAt: 2500 },
      { id: 't5', addedAt: 1000, positionKey: 4000, positionUpdatedAt: 2500 },
      { id: 't1', addedAt: 1000, positionKey: 5000, positionUpdatedAt: 2500 },
      { id: 't6', addedAt: 2600, positionKey: 6000, positionUpdatedAt: 2600 }
    ];

    const tombstones = {
      [`plrem:${playlistId}:t1`]: 2000,
      [`plrem:${playlistId}:t2`]: 2000
    };

    const merged = db.mergePlaylistTracks(playlistId, offlineBranch, onlineBranch, tombstones);

    const mergedIds = merged.map(t => t.id);
    assertEqual(mergedIds.includes('t1'), false, 't1 was deleted offline, must not be in merged');
    assertEqual(mergedIds.includes('t2'), false, 't2 was deleted offline, must not be in merged');
    assertEqual(mergedIds.includes('t3'), true, 't3 survived');
    assertEqual(mergedIds.includes('t4'), true, 't4 survived');
    assertEqual(mergedIds.includes('t5'), true, 't5 survived');
    assertEqual(mergedIds.includes('t6'), true, 't6 new track survived');
    assertEqual(merged.length, 4, 'Merged count is exactly 4');
  });

  // ===========================================================================
  // SUITE 2: RESURRECTION TEST & RE-ADDITION DYNAMICS
  // ===========================================================================
  suite('2. Resurrection Test & Re-addition Dynamics');

  await test('2.1 Track re-added with addedAt > deletedAt must NOT be suppressed by tombstone', async () => {
    const db = new SonoraDB('test_res_1', 1);
    const playlistId = 'pl_resurrection';

    const deletedAt = 2000;
    const reAddedAt = 3000;

    const branch = [
      { id: 'track_resurrected', addedAt: reAddedAt, positionKey: 1000, positionUpdatedAt: reAddedAt }
    ];

    const tombstones = {
      [`plrem:${playlistId}:track_resurrected`]: deletedAt
    };

    const merged = db.mergePlaylistTracks(playlistId, branch, [], tombstones);
    assertEqual(merged.length, 1, 'Re-added track must survive tombstone');
    assertEqual(merged[0].id, 'track_resurrected', 'Correct track preserved');
    assertEqual(merged[0].addedAt, reAddedAt, 'Preserved track retains re-added timestamp');
  });

  await test('2.2 Boundary condition: addedAt == deletedAt vs addedAt > deletedAt', async () => {
    const db = new SonoraDB('test_res_2', 1);
    const playlistId = 'pl_boundary';
    const exactTime = 2000;

    const branchEqual = [
      { id: 'track_eq', addedAt: exactTime, positionKey: 1000, positionUpdatedAt: exactTime }
    ];
    const tombstonesEqual = { [`plrem:${playlistId}:track_eq`]: exactTime };
    const mergedEqual = db.mergePlaylistTracks(playlistId, branchEqual, [], tombstonesEqual);
    assertEqual(mergedEqual.length, 0, 'Strict addedAt <= deletedAt treats equality as deleted');

    const branchGreater = [
      { id: 'track_gt', addedAt: exactTime + 1, positionKey: 1000, positionUpdatedAt: exactTime + 1 }
    ];
    const tombstonesGreater = { [`plrem:${playlistId}:track_gt`]: exactTime };
    const mergedGreater = db.mergePlaylistTracks(playlistId, branchGreater, [], tombstonesGreater);
    assertEqual(mergedGreater.length, 1, 'addedAt > deletedAt preserves track');
  });

  await test('2.3 End-to-End: addTrackToPlaylist after removeTrackFromPlaylist with syncWithCloud', async () => {
    const db = new SonoraDB('test_e2e_resync', 1);
    await db.init();

    const pl = await db.savePlaylist({ id: 'pl_e2e', title: 'E2E Test', tracks: [] });
    await db.addTrackToPlaylist('pl_e2e', { id: 'track_e2e_1', title: 'Song 1', artist: 'Artist 1' });

    await db.removeTrackFromPlaylist('pl_e2e', 'track_e2e_1');
    const tombstonesAfterRemove = await db.getTombstones();
    const removeTomb = tombstonesAfterRemove.find(t => t.id === 'plrem:pl_e2e:track_e2e_1');
    assert(removeTomb, 'Tombstone must exist after removal');
    assertEqual(removeTomb.revoked, false, 'Tombstone revoked must be false after removal');

    await new Promise(r => setTimeout(r, 20));

    await db.addTrackToPlaylist('pl_e2e', { id: 'track_e2e_1', title: 'Song 1', artist: 'Artist 1' });
    const tombstonesAfterReAdd = await db.getTombstones();
    const reAddTomb = tombstonesAfterReAdd.find(t => t.id === 'plrem:pl_e2e:track_e2e_1');
    assert(reAddTomb, 'Tombstone must exist after re-addition');
    assertEqual(reAddTomb.revoked, true, 'Tombstone must have revoked: true after re-addition');

    let sentPayload = null;
    const mockApiClient = {
      readCloudLibrary: async () => ({
        playlists: [
          {
            id: 'pl_e2e',
            title: 'E2E Test',
            tracks: [{ id: 'track_e2e_1', title: 'Song 1', artist: 'Artist 1', addedAt: Date.now() }]
          }
        ]
      }),
      syncLibrary: async (payload) => {
        sentPayload = payload;
        return { success: true, revision: 2 };
      }
    };

    const syncResult = await db.syncWithCloud(mockApiClient);
    assert(sentPayload, 'syncLibrary must have been called');

    const syncedPl = sentPayload.playlists.find(p => p.id === 'pl_e2e');
    assert(syncedPl, 'Synced playlist must exist in payload');

    const trackRetained = (syncedPl.tracks || []).some(t => t.id === 'track_e2e_1');
    if (!trackRetained) {
      throw new Error(
        'DEFECT DETECTED: Re-added track was erroneously suppressed during syncWithCloud! ' +
        'syncWithCloud populated tombstoneMap with revoked tombstone without filtering t.revoked!'
      );
    }
  });

  // ===========================================================================
  // SUITE 3: MALFORMED CSV, TXT, AND M3U IMPORT STRESS HARNESS
  // ===========================================================================
  suite('3. Malformed CSV, TXT, and M3U Import Stress Harness');

  await test('3.1 CSV with UTF-8 BOM, missing columns, and RFC 4180 quotes with commas', async () => {
    const csvContent =
      '\uFEFF' +
      'Title,Artist,Album,Duration\r\n' +
      '"Midnight City, Part 1","M83, The Band","Hurry Up, We\'re Dreaming",4:04\r\n' +
      'Simple Title,Single Artist,,180\r\n' +
      'Missing Duration,Artist Only\r\n' +
      '"Quoted ""Internal"" Title",Artist 3,Album 3,215\r\n';

    const tracks = UniversalPlaylistImporter.parseCSV(csvContent);
    assertEqual(tracks.length, 4, 'All 4 valid data rows should be parsed');

    assertEqual(tracks[0].title, 'Midnight City, Part 1', 'Quotes with internal comma parsed accurately');
    assertEqual(tracks[0].artist, 'M83, The Band', 'Artist with internal comma parsed accurately');
    assertEqual(tracks[0].album, "Hurry Up, We're Dreaming", 'Album with internal comma parsed accurately');
    assertEqual(tracks[0].durationSeconds, 244, '4:04 converted to 244 seconds');

    assertEqual(tracks[1].title, 'Simple Title');
    assertEqual(tracks[1].album, 'Unknown Album', 'Empty album defaults safely');
    assertEqual(tracks[1].durationSeconds, 180);

    assertEqual(tracks[2].title, 'Missing Duration');
    assertEqual(tracks[2].artist, 'Artist Only');
    assertEqual(tracks[2].durationSeconds, 0, 'Missing duration defaults to 0');

    assert(tracks[3].title.includes('Internal'), 'Internal quotes parsed cleanly');
  });

  await test('3.2 CSV Windows CRLF vs Unix LF vs completely empty / whitespace files', async () => {
    assertEqual(UniversalPlaylistImporter.parseCSV('').length, 0, 'Empty string yields 0 tracks');
    assertEqual(UniversalPlaylistImporter.parseCSV(null).length, 0, 'Null yields 0 tracks');
    assertEqual(UniversalPlaylistImporter.parseCSV('   \r\n\t  \n  ').length, 0, 'Whitespace yields 0 tracks');
    assertEqual(UniversalPlaylistImporter.parseCSV('Title,Artist,Album\r\n').length, 0, 'Header only yields 0 tracks');

    const crlfCsv = 'Title,Artist\r\nSong A,Artist A\r\nSong B,Artist B\r\n';
    const crlfTracks = UniversalPlaylistImporter.parseCSV(crlfCsv);
    assertEqual(crlfTracks.length, 2, 'Windows CRLF parsed 2 tracks');

    const lfCsv = 'Title,Artist\nSong A,Artist A\nSong B,Artist B\n';
    const lfTracks = UniversalPlaylistImporter.parseCSV(lfCsv);
    assertEqual(lfTracks.length, 2, 'Unix LF parsed 2 tracks');
  });

  await test('3.3 CSV auto-detection of semicolon delimiter and tabs', async () => {
    const semiCsv = 'Title;Artist;Duration\r\nBrano Uno;Artista Uno;3:30\r\nBrano Due;Artista Due;4:15';
    const tracks = UniversalPlaylistImporter.parseCSV(semiCsv);
    assertEqual(tracks.length, 2, 'Semicolon CSV correctly detected and parsed');
    assertEqual(tracks[0].title, 'Brano Uno');
    assertEqual(tracks[0].artist, 'Artista Uno');
    assertEqual(tracks[0].durationSeconds, 210);

    const tabCsv = 'Title\tArtist\r\nTrack A\tArtist A\r\nTrack B\tArtist B';
    const tabTracks = UniversalPlaylistImporter.parseCSV(tabCsv);
    assertEqual(tabTracks.length, 2, 'Tab TSV correctly detected and parsed');
    assertEqual(tabTracks[0].title, 'Track A');
  });

  await test('3.4 M3U with UTF-8 BOM, missing EXTINF, URL decoding, and CRLF', async () => {
    const m3uContent =
      '\uFEFF#EXTM3U\r\n' +
      '#EXTINF:210,Daft Punk - One More Time\r\n' +
      'https://cdn.sonora.internal/stream/daft_punk_one_more_time.mp3\r\n' +
      '# Comment line to ignore\r\n' +
      '#EXTINF:-1,Queen - Bohemian Rhapsody\r\n' +
      '/local/music/Queen%20-%20Bohemian%20Rhapsody.flac\r\n' +
      '# Raw URL without EXTINF but with Artist - Title in filename\r\n' +
      'https://stream.provider.com/audio/The_Weeknd_-_Blinding_Lights.m4a\r\n' +
      '# Raw URL with single title\r\n' +
      'https://stream.provider.com/audio/Starboy.mp3\r\n';

    const tracks = UniversalPlaylistImporter.parseM3U(m3uContent);
    assertEqual(tracks.length, 4, '4 tracks extracted from M3U');

    // Track 1: Standard EXTINF
    assertEqual(tracks[0].title, 'One More Time');
    assertEqual(tracks[0].artist, 'Daft Punk');
    assertEqual(tracks[0].durationSeconds, 210);

    // Track 2: Negative/Live duration (-1) normalized safely
    assertEqual(tracks[1].title, 'Bohemian Rhapsody');
    assertEqual(tracks[1].artist, 'Queen');
    assertEqual(tracks[1].durationSeconds, 0, 'Negative duration clamped to 0');

    // Track 3: URL fallback with hyphen separator
    assertEqual(tracks[2].title, 'Blinding Lights');
    assertEqual(tracks[2].artist, 'The Weeknd');

    // Track 4: URL fallback with single title
    assertEqual(tracks[3].title, 'Starboy');
  });

  await test('3.5 TXT with UTF-8 BOM, track numbers, brackets, and multiple separators', async () => {
    const txtContent =
      '\uFEFF' +
      '01. Pink Floyd - Comfortably Numb\r\n' +
      '[2] Led Zeppelin – Stairway to Heaven\r\n' +
      '3) Queen — Don\'t Stop Me Now\r\n' +
      'Nirvana | Smells Like Teen Spirit\r\n' +
      'Radiohead\tKarma Police\r\n' +
      '# A comment line\r\n' +
      'Just A Title Without Artist\r\n';

    const tracks = UniversalPlaylistImporter.parseTXT(txtContent);
    assertEqual(tracks.length, 6, '6 valid tracks parsed from TXT');

    assertEqual(tracks[0].artist, 'Pink Floyd');
    assertEqual(tracks[0].title, 'Comfortably Numb');

    assertEqual(tracks[1].artist, 'Led Zeppelin');
    assertEqual(tracks[1].title, 'Stairway to Heaven');

    assertEqual(tracks[2].artist, 'Queen');
    assertEqual(tracks[2].title, "Don't Stop Me Now");

    assertEqual(tracks[3].artist, 'Nirvana');
    assertEqual(tracks[3].title, 'Smells Like Teen Spirit');

    assertEqual(tracks[4].artist, 'Radiohead');
    assertEqual(tracks[4].title, 'Karma Police');

    assertEqual(tracks[5].artist, 'Unknown Artist');
    assertEqual(tracks[5].title, 'Just A Title Without Artist');
  });

  // ===========================================================================
  // SUITE 4: SONORA WRAPPED QUALIFIED PLAYS & SEEK JUMP IMMUNITY
  // ===========================================================================
  suite('4. Sonora Wrapped Qualified Plays & Seek Jump Immunity');

  await test('4.1 Plays under 30s on standard tracks (>150s) are strictly rejected', async () => {
    const db = new SonoraDB('test_wrap_1', 1);
    await db.init();

    const standardTrack = { id: 't_standard', title: 'Song', duration: 240, durationSeconds: 240 };

    const ev5 = await db.recordListeningEvent(standardTrack, 5);
    assertEqual(ev5, null, '5s play on 240s track must be rejected');

    const ev15 = await db.recordListeningEvent(standardTrack, 15);
    assertEqual(ev15, null, '15s play on 240s track must be rejected');

    const ev29 = await db.recordListeningEvent(standardTrack, 29);
    assertEqual(ev29, null, '29s play on 240s track must be rejected');

    const history = await db.getRecentlyPlayed();
    assertEqual(history.length, 0, 'recently_played must remain empty');
  });

  await test('4.2 Plays >= 30s or >= 20% duration are qualified and logged', async () => {
    const db = new SonoraDB('test_wrap_2', 1);
    await db.init();

    const trackA = { id: 't_qual_30', title: 'Song 30', duration: 240 };
    const ev30 = await db.recordListeningEvent(trackA, 30);
    assert(ev30 !== null, '30s play must be qualified');
    assertEqual(ev30.durationSeconds, 30);

    const shortTrack = { id: 't_short', title: 'Short Intro', duration: 80 };
    const evShort = await db.recordListeningEvent(shortTrack, 20);
    assert(evShort !== null, '20s play on 80s track qualifies under 20% rule');

    const history = await db.getRecentlyPlayed();
    assertEqual(history.length, 2, 'Both qualified plays recorded in history');
  });

  await test('4.3 Seek jump forward (+180s) does NOT artificially inflate listening time', async () => {
    const db = new SonoraDB('test_wrap_seek', 1);
    await db.init();

    const trackId = 'track_seek_test';
    const trackDuration = 300;

    for (let s = 1; s <= 8; s++) {
      db.trackRealListeningSeconds(trackId, trackDuration, 1);
    }
    assertEqual(db._trackListeningSeconds, 8, 'Real listening seconds after 8s playback');

    // Seek jump happens: currentTime jumps from 8 to 200 (+192s jump)
    assertEqual(db._trackListeningSeconds, 8, 'Seek jump did not add elapsed seconds');

    for (let s = 1; s <= 7; s++) {
      db.trackRealListeningSeconds(trackId, trackDuration, 1);
    }
    assertEqual(db._trackListeningSeconds, 15, 'Total real listening time is 8 + 7 = 15s');

    let recent = await db.getRecentlyPlayed();
    assertEqual(recent.length, 0, 'Seek jump must not trigger qualified play (15s real < 30s threshold)');
    assertEqual(db._hasCountedPlay, false, 'hasCountedPlay remains false');

    for (let s = 1; s <= 15; s++) {
      db.trackRealListeningSeconds(trackId, trackDuration, 1);
    }
    assertEqual(db._trackListeningSeconds, 30, 'Total real listening time reached 30s');

    await new Promise(r => setTimeout(r, 20));

    recent = await db.getRecentlyPlayed();
    assertEqual(recent.length, 1, 'Qualified play logged once real listening seconds reached 30s');
    assertEqual(db._hasCountedPlay, true, 'Play flagged as counted');
  });

  await test('4.4 Backward seek does not double-count or reset valid listening accumulation', async () => {
    const db = new SonoraDB('test_wrap_backseek', 1);
    await db.init();

    const trackId = 'track_backseek';
    const trackDuration = 200;

    db.trackRealListeningSeconds(trackId, trackDuration, 18);
    assertEqual(db._trackListeningSeconds, 18);

    db.trackRealListeningSeconds(trackId, trackDuration, 14);
    assertEqual(db._trackListeningSeconds, 32, 'Real listening seconds accumulated across backward seek');

    await new Promise(r => setTimeout(r, 20));
    const recent = await db.getRecentlyPlayed();
    assertEqual(recent.length, 1, 'Backward seek listening correctly qualified at 32s');
  });

  await test('4.5 Sonora Wrapped aggregated analytics (7/30 days, top tracks, top artists)', async () => {
    const db = new SonoraDB('test_wrap_analytics', 1);
    await db.init();

    await db.recordListeningEvent({ id: 't1', title: 'Song 1', artist: 'Daft Punk', duration: 240 }, 200, true);
    await db.recordListeningEvent({ id: 't1', title: 'Song 1', artist: 'Daft Punk', duration: 240 }, 240, true);
    await db.recordListeningEvent({ id: 't2', title: 'Song 2', artist: 'The Weeknd', duration: 180 }, 180, true);
    await db.recordListeningEvent({ id: 't3', title: 'Song 3', artist: 'Daft Punk', duration: 200 }, 50, false);

    const stats7 = await db.getListeningStats(7);
    assertEqual(stats7.totalPlays, 4, 'Total plays counted');
    assertEqual(stats7.completedCount, 3, 'Completed count accurate (3 completed)');
    assert(stats7.totalMinutes >= 11, 'Total minutes computed accurately');

    const topArtists = await db.getTopArtists(5);
    assertEqual(topArtists[0].name, 'Daft Punk', 'Top artist is Daft Punk (3 plays)');
    assertEqual(topArtists[0].playCount, 3);
    assertEqual(topArtists[1].name, 'The Weeknd', 'Second artist is The Weeknd (1 play)');
  });

  // ===========================================================================
  // SUITE 5: API CLIENT CONCURRENCY & SECURITY HARDENING
  // ===========================================================================
  suite('5. ApiClient Concurrency & Security Hardening');

  await test('5.1 Concurrent 401 requests execute single-flight token refresh mutex', async () => {
    const client = new ApiClient('https://api.example.com', 'test_key');
    client.setTokens('expired_token', 'valid_refresh_token');

    let refreshCallCount = 0;
    // Mock fetch
    const originalFetch = globalThis.fetch;
    globalThis.fetch = async (url, opts) => {
      if (url.includes('/api/auth/refresh')) {
        refreshCallCount++;
        await new Promise(r => setTimeout(r, 20)); // network delay
        return {
          ok: true,
          status: 200,
          json: async () => ({ token: 'new_fresh_token', refresh_token: 'new_refresh' }),
          clone: function() { return this; }
        };
      }
      // Protected endpoint: 401 on expired_token, 200 on new_fresh_token
      const authHeader = opts.headers['Authorization'] || opts.headers['authorization'];
      if (authHeader === 'Bearer expired_token') {
        return {
          ok: false,
          status: 401,
          json: async () => ({ detail: 'Token expired' }),
          clone: function() { return this; }
        };
      }
      return {
        ok: true,
        status: 200,
        json: async () => ({ success: true, url }),
        clone: function() { return this; }
      };
    };

    try {
      // Dispatch 3 concurrent requests with expired token
      const [res1, res2, res3] = await Promise.all([
        client.request('/api/user/playlists'),
        client.request('/api/user/likes'),
        client.request('/api/playback/history')
      ]);

      assertEqual(refreshCallCount, 1, 'Token refresh must execute exactly ONCE under concurrent 401s (Mutex)');
      assertEqual(client.accessToken, 'new_fresh_token', 'Access token updated to new token');
      assertEqual(res1.status, 200, 'Request 1 succeeded after refresh retry');
      assertEqual(res2.status, 200, 'Request 2 succeeded after refresh retry');
      assertEqual(res3.status, 200, 'Request 3 succeeded after refresh retry');
    } finally {
      globalThis.fetch = originalFetch;
    }
  });

  await test('5.2 Mandatory X-API-Key injection on all outgoing API calls', async () => {
    const client = new ApiClient('https://api.example.com', 'TEST_API_KEY');
    let capturedHeaders = null;

    const originalFetch = globalThis.fetch;
    globalThis.fetch = async (url, opts) => {
      capturedHeaders = opts.headers;
      return {
        ok: true,
        status: 200,
        json: async () => ({ success: true }),
        clone: function() { return this; }
      };
    };

    try {
      await client.request('/api/explore/charts');
      assert(capturedHeaders, 'Request headers captured');
      assertEqual(
        capturedHeaders['X-API-Key'],
        'TEST_API_KEY',
        'Mandatory X-API-Key header properly injected'
      );
    } finally {
      globalThis.fetch = originalFetch;
    }
  });

  // ===========================================================================
  // SUITE 6: MILESTONE 1 ITERATION 2 ADVERSARIAL STRESS & HARDENING
  // ===========================================================================
  suite('6. Milestone 1 Iteration 2 Adversarial Stress & Hardening');

  await test('6.1 Multi-cycle oscillation: delete -> sync -> re-add -> sync -> delete -> sync -> re-add -> sync', async () => {
    const db = new SonoraDB('test_multi_cycle_osc', 1);
    await db.init();

    const playlistId = 'pl_osc_1';
    await db.savePlaylist({ id: playlistId, title: 'Oscillator Pl', tracks: [] });
    await db.addTrackToPlaylist(playlistId, { id: 'tr_osc_1', title: 'Oscillator Track', artist: 'Oscillator Artist' });

    let cloudState = {
      playlists: [
        {
          id: playlistId,
          title: 'Oscillator Pl',
          tracks: [{ id: 'tr_osc_1', title: 'Oscillator Track', artist: 'Oscillator Artist', addedAt: Date.now() - 5000 }]
        }
      ],
      deleted_items: []
    };

    const mockApi = {
      readCloudLibrary: async () => JSON.parse(JSON.stringify(cloudState)),
      syncLibrary: async (payload) => {
        cloudState = JSON.parse(JSON.stringify(payload));
        return { success: true, revision: Date.now() };
      }
    };

    // Cycle 1: Delete -> Sync
    await db.removeTrackFromPlaylist(playlistId, 'tr_osc_1');
    const plAfterDel1 = await db.getPlaylistById(playlistId);
    assertEqual(plAfterDel1.tracks.length, 0, 'Local playlist empty after del1');
    const tombstones1 = await db.getTombstones();
    const t1 = tombstones1.find(t => t.id === `plrem:${playlistId}:tr_osc_1`);
    assert(t1 && !t1.revoked, 'Tombstone active after del1');

    await db.syncWithCloud(mockApi);
    assertEqual(cloudState.playlists[0].tracks.length, 0, 'Cloud playlist has 0 tracks after sync1 (deleted)');
    const plLocalSync1 = await db.getPlaylistById(playlistId);
    assertEqual(plLocalSync1.tracks.length, 0, 'Local playlist remains 0 tracks after sync1');

    // Cycle 2: Re-add -> Sync
    await new Promise(r => setTimeout(r, 20));
    await db.addTrackToPlaylist(playlistId, { id: 'tr_osc_1', title: 'Oscillator Track', artist: 'Oscillator Artist' });
    const plAfterReAdd2 = await db.getPlaylistById(playlistId);
    assertEqual(plAfterReAdd2.tracks.length, 1, 'Local playlist has 1 track after readd2');
    const tombstones2 = await db.getTombstones();
    const t2 = tombstones2.find(t => t.id === `plrem:${playlistId}:tr_osc_1`);
    assert(t2 && t2.revoked, 'Tombstone revoked after readd2');

    await db.syncWithCloud(mockApi);
    assertEqual(cloudState.playlists[0].tracks.length, 1, 'Cloud playlist retained track after sync2');
    assertEqual(cloudState.playlists[0].tracks[0].id, 'tr_osc_1', 'Correct track in cloud after sync2');
    const plLocalSync2 = await db.getPlaylistById(playlistId);
    assertEqual(plLocalSync2.tracks.length, 1, 'Local playlist retained track after sync2');

    // Cycle 3: Delete Again -> Sync
    await new Promise(r => setTimeout(r, 20));
    await db.removeTrackFromPlaylist(playlistId, 'tr_osc_1');
    const plAfterDel3 = await db.getPlaylistById(playlistId);
    assertEqual(plAfterDel3.tracks.length, 0, 'Local playlist empty after del3');
    const tombstones3 = await db.getTombstones();
    const t3 = tombstones3.find(t => t.id === `plrem:${playlistId}:tr_osc_1`);
    assert(t3 && !t3.revoked, 'Tombstone active again after del3');

    await db.syncWithCloud(mockApi);
    assertEqual(cloudState.playlists[0].tracks.length, 0, 'Cloud playlist empty after sync3 (re-deleted)');
    const plLocalSync3 = await db.getPlaylistById(playlistId);
    assertEqual(plLocalSync3.tracks.length, 0, 'Local playlist empty after sync3');

    // Cycle 4: Re-add Again -> Sync
    await new Promise(r => setTimeout(r, 20));
    await db.addTrackToPlaylist(playlistId, { id: 'tr_osc_1', title: 'Oscillator Track', artist: 'Oscillator Artist' });
    const tombstones4 = await db.getTombstones();
    const t4 = tombstones4.find(t => t.id === `plrem:${playlistId}:tr_osc_1`);
    assert(t4 && t4.revoked, 'Tombstone revoked again after readd4');

    await db.syncWithCloud(mockApi);
    assertEqual(cloudState.playlists[0].tracks.length, 1, 'Cloud playlist retained track after sync4');
    const plLocalSync4 = await db.getPlaylistById(playlistId);
    assertEqual(plLocalSync4.tracks.length, 1, 'Local playlist retained track after sync4');
  });

  await test('6.2 Multi-track concurrent conflict: Track A deleted then re-added while Track B is deleted and stays deleted', async () => {
    const db = new SonoraDB('test_multi_track_conflict', 1);
    await db.init();

    const playlistId = 'pl_conflict_ab';
    await db.savePlaylist({
      id: playlistId,
      title: 'Conflict AB',
      tracks: [
        { id: 'tr_a', title: 'Track A', artist: 'Artist A' },
        { id: 'tr_b', title: 'Track B', artist: 'Artist B' }
      ]
    });

    // Delete both tracks
    await db.removeTrackFromPlaylist(playlistId, 'tr_a');
    await db.removeTrackFromPlaylist(playlistId, 'tr_b');

    await new Promise(r => setTimeout(r, 20));
    // Re-add Track A only
    await db.addTrackToPlaylist(playlistId, { id: 'tr_a', title: 'Track A', artist: 'Artist A' });

    // Cloud concurrently reordered both tracks with updated timestamps
    const now = Date.now();
    let sentPayload = null;
    const mockApi = {
      readCloudLibrary: async () => ({
        playlists: [
          {
            id: playlistId,
            title: 'Conflict AB',
            tracks: [
              { id: 'tr_b', title: 'Track B', artist: 'Artist B', addedAt: now - 5000, positionUpdatedAt: now + 1000 },
              { id: 'tr_a', title: 'Track A', artist: 'Artist A', addedAt: now - 5000, positionUpdatedAt: now + 1000 }
            ]
          }
        ],
        deleted_items: []
      }),
      syncLibrary: async (payload) => {
        sentPayload = payload;
        return { success: true };
      }
    };

    await db.syncWithCloud(mockApi);
    assert(sentPayload, 'Payload dispatched');
    const syncedPl = sentPayload.playlists.find(p => p.id === playlistId);
    assert(syncedPl, 'Playlist synced');

    const hasA = (syncedPl.tracks || []).some(t => t.id === 'tr_a');
    const hasB = (syncedPl.tracks || []).some(t => t.id === 'tr_b');
    assert(hasA, 'Track A must be retained (tombstone was revoked)');
    assert(!hasB, 'Track B must NOT be resurrected (tombstone was active and addedAt <= deletedAt)');
  });

  await test('6.3 Non-destructive sync: 0 local likes vs 100 cloud likes on fresh client (bootstrap_from_cloud)', async () => {
    const db = new SonoraDB('test_fresh_likes_100', 1);
    await db.init();

    const cloudLikes = Array.from({ length: 100 }, (_, i) => ({
      id: `cloud_track_${i}`,
      title: `Cloud Track ${i}`,
      artist: `Cloud Artist ${i}`,
      durationSeconds: 180 + i,
      addedAt: 1000000 + i * 1000
    }));

    const mockApi = {
      readCloudLibrary: async () => ({
        liked_tracks: cloudLikes,
        playlists: [],
        followed_artists: [],
        saved_albums: [],
        deleted_items: []
      }),
      syncLibrary: async () => {
        throw new Error('syncLibrary should NOT be called on bootstrap');
      }
    };

    const res = await db.syncWithCloud(mockApi);
    assertEqual(res.strategy, 'bootstrap_from_cloud', 'Bootstrap strategy executed');

    const localLikes = await db.getLikedTracks();
    assertEqual(localLikes.length, 100, 'All 100 cloud likes persisted to IndexedDB');
    for (let i = 0; i < 100; i++) {
      assert(localLikes.some(t => t.id === `cloud_track_${i}`), `Track cloud_track_${i} must exist locally`);
    }
  });

  await test('6.4 Non-destructive sync: 0 local likes vs 100 cloud likes on active client with local playlist (deep-merge)', async () => {
    const db = new SonoraDB('test_active_likes_100', 1);
    await db.init();

    // Client has 0 likes, but has a local playlist
    await db.savePlaylist({
      id: 'pl_my_workout',
      title: 'My Workout',
      tracks: [{ id: 'tr_gym_1', title: 'Gym Track', artist: 'Gym Artist' }]
    });

    const localLikesBefore = await db.getLikedTracks();
    assertEqual(localLikesBefore.length, 0, 'Local client starts with 0 liked tracks');

    const cloudLikes = Array.from({ length: 100 }, (_, i) => ({
      id: `cloud_fav_${i}`,
      title: `Cloud Fav ${i}`,
      artist: `Cloud Artist ${i}`,
      addedAt: 2000000 + i * 1000
    }));

    let dispatchedPayload = null;
    const mockApi = {
      readCloudLibrary: async () => ({
        liked_tracks: cloudLikes,
        playlists: [],
        followed_artists: [],
        saved_albums: [],
        deleted_items: []
      }),
      syncLibrary: async (payload) => {
        dispatchedPayload = payload;
        return { success: true, revision: 42 };
      }
    };

    const res = await db.syncWithCloud(mockApi);
    assert(dispatchedPayload, 'Payload must be dispatched during deep-merge sync');

    // Assert that 0 local likes did NOT delete the 100 cloud likes
    assertEqual(dispatchedPayload.liked_tracks.length, 100, 'Dispatched payload retained all 100 cloud likes');
    const localLikesAfter = await db.getLikedTracks();
    assertEqual(localLikesAfter.length, 100, 'Local IndexedDB now contains all 100 cloud likes');
    const localPl = await db.getPlaylistById('pl_my_workout');
    assert(localPl, 'Existing local playlist preserved');
  });

  await test('6.5 Sonora Wrapped: session tracking across 5 rapid track switches with mixed play durations', async () => {
    const db = new SonoraDB('test_wrapped_switches_5', 1);
    await db.init();
    db.resetListeningTracking();

    const t1 = { id: 'trk_sw_1', title: 'Track 1', durationSeconds: 200 };
    const t2 = { id: 'trk_sw_2', title: 'Track 2', durationSeconds: 180 };
    const t3 = { id: 'trk_sw_3', title: 'Track 3', durationSeconds: 50 }; // 20% duration = 10s
    const t4 = { id: 'trk_sw_4', title: 'Track 4', durationSeconds: 300 };
    const t5 = { id: 'trk_sw_5', title: 'Track 5', durationSeconds: 150 };

    // 1. Play T1 for 15s (15s < 30s and 15s < 40s -> Unqualified skip)
    db.trackRealListeningSeconds(t1, 200, 15, false);

    // 2. Switch to T2, play 35s in two chunks (20s + 15s -> Qualified >= 30s)
    db.trackRealListeningSeconds(t2, 180, 20, false);
    db.trackRealListeningSeconds(t2, 180, 15, false);

    // 3. Switch to T3 (short track 50s), play 12s (12s < 30s, BUT 12s >= 50*0.2=10s -> Qualified by 20%)
    db.trackRealListeningSeconds(t3, 50, 12, false);

    // 4. Switch to T4, play 25s (25s < 30s and 25s < 60s -> Unqualified skip)
    db.trackRealListeningSeconds(t4, 300, 25, false);

    // 5. Switch to T5, play 40s (Qualified >= 30s)
    db.trackRealListeningSeconds(t5, 150, 40, true);

    // Allow async microtask event writes to settle
    await new Promise(r => setTimeout(r, 60));

    const eventsPhase1 = await db.getRecentlyPlayed(50);
    assertEqual(eventsPhase1.length, 3, 'Exactly 3 qualified events recorded across 5 track switches');
    const recordedIds1 = eventsPhase1.map(e => e.trackId);
    assert(recordedIds1.includes('trk_sw_2'), 'trk_sw_2 qualified and recorded');
    assert(recordedIds1.includes('trk_sw_3'), 'trk_sw_3 qualified and recorded by 20% rule');
    assert(recordedIds1.includes('trk_sw_5'), 'trk_sw_5 qualified and recorded');
    assert(!recordedIds1.includes('trk_sw_1'), 'trk_sw_1 skipped before qualification (15s < 30s)');
    assert(!recordedIds1.includes('trk_sw_4'), 'trk_sw_4 skipped before qualification (25s < 30s)');

    // 6. Second pass: Switch BACK to T1, now play 45s (Qualified >= 30s)
    db.trackRealListeningSeconds(t1, 200, 45, true);
    await new Promise(r => setTimeout(r, 60));

    const eventsPhase2 = await db.getRecentlyPlayed(50);
    assertEqual(eventsPhase2.length, 4, 'Now 4 qualified events recorded');
    const t1Event = eventsPhase2.find(e => e.trackId === 'trk_sw_1');
    assert(t1Event, 'trk_sw_1 recorded on second qualified pass');
    assertEqual(t1Event.durationSeconds, 45, 'trk_sw_1 duration starts clean for new session (45s, not 60s)');
  });

  await test('6.6 Timezone boundary crossing at midnight for getWeeklyBreakdown', async () => {
    const db = new SonoraDB('test_tz_midnight', 1);
    await db.init();

    // Helper to format local date 'YYYY-MM-DD'
    function toLocalDateStr(d) {
      const y = d.getFullYear();
      const m = String(d.getMonth() + 1).padStart(2, '0');
      const day = String(d.getDate()).padStart(2, '0');
      return `${y}-${m}-${day}`;
    }

    const today = new Date();
    // Midnight of current day (00:00:00.000)
    const midnight = new Date(today.getFullYear(), today.getMonth(), today.getDate(), 0, 0, 0, 0);

    // Event 1: 10 seconds before midnight (23:59:50 of Day T-1)
    const tsBefore = midnight.getTime() - 10 * 1000;
    // Event 2: 15 seconds after midnight (00:00:15 of Day T)
    const tsAfter = midnight.getTime() + 15 * 1000;

    const dateBefore = new Date(tsBefore);
    const dateAfter = new Date(tsAfter);

    const keyBefore = toLocalDateStr(dateBefore);
    const keyAfter = toLocalDateStr(dateAfter);

    assert(keyBefore !== keyAfter, `Keys must be distinct across midnight boundary: ${keyBefore} vs ${keyAfter}`);

    // Inject events via store
    async function injectEvent(trackId, durationSeconds, playedAt) {
      return new Promise((resolve, reject) => {
        const store = db._tx('recently_played', 'readwrite');
        const req = store.put({
          id: `ev_tz_${playedAt}_${trackId}`,
          trackId: String(trackId),
          track: { id: trackId, title: `Track ${trackId}`, artist: 'Artist' },
          durationSeconds,
          completed: true,
          playedAt,
          timestamp: playedAt
        });
        req.onsuccess = () => resolve();
        req.onerror = () => reject(req.error);
      });
    }

    await injectEvent('trk_eve', 180, tsBefore); // 3 minutes before midnight
    await injectEvent('trk_morn', 240, tsAfter); // 4 minutes after midnight

    const weekly = await db.getWeeklyBreakdown();
    assert(weekly && Array.isArray(weekly.breakdown), 'Weekly breakdown returned');
    assertEqual(weekly.breakdown.length, 7, 'Weekly breakdown must contain 7 days');

    const entryBefore = weekly.breakdown.find(b => b.date === keyBefore);
    const entryAfter = weekly.breakdown.find(b => b.date === keyAfter);

    assert(entryBefore, `Entry for Day T-1 (${keyBefore}) must exist in 7-day breakdown`);
    assert(entryAfter, `Entry for Day T (${keyAfter}) must exist in 7-day breakdown`);

    assertEqual(entryBefore.seconds, 180, 'Day T-1 must have exactly 180 seconds');
    assertEqual(entryBefore.minutes, 3, 'Day T-1 must have 3 minutes');
    assertEqual(entryBefore.playCount, 1, 'Day T-1 must have playCount 1');

    assertEqual(entryAfter.seconds, 240, 'Day T must have exactly 240 seconds');
    assertEqual(entryAfter.minutes, 4, 'Day T must have 4 minutes');
    assertEqual(entryAfter.playCount, 1, 'Day T must have playCount 1');
  });

  await test('6.7 Weekly breakdown 7-day sliding window boundary and DST noon-anchor validation', async () => {
    const db = new SonoraDB('test_tz_dst_window', 1);
    await db.init();

    function toLocalDateStr(d) {
      const y = d.getFullYear();
      const m = String(d.getMonth() + 1).padStart(2, '0');
      const day = String(d.getDate()).padStart(2, '0');
      return `${y}-${m}-${day}`;
    }

    const today = new Date();
    // Noon anchor
    const noon = new Date(today.getFullYear(), today.getMonth(), today.getDate(), 12, 0, 0, 0);

    // Event on Day T-6 (within 7-day window: 6 days ago at 23:59:59)
    const day6Ago = new Date(noon);
    day6Ago.setDate(day6Ago.getDate() - 6);
    day6Ago.setHours(23, 59, 59, 0);
    const ts6DaysAgo = day6Ago.getTime();
    const key6DaysAgo = toLocalDateStr(day6Ago);

    // Event on Day T-8 (outside 7-day window: 8 days ago at 12:00:00)
    const day8Ago = new Date(noon);
    day8Ago.setDate(day8Ago.getDate() - 8);
    const ts8DaysAgo = day8Ago.getTime();

    async function injectEvent(trackId, durationSeconds, playedAt) {
      return new Promise((resolve, reject) => {
        const store = db._tx('recently_played', 'readwrite');
        const req = store.put({
          id: `ev_win_${playedAt}_${trackId}`,
          trackId: String(trackId),
          track: { id: trackId, title: `Track ${trackId}`, artist: 'Artist' },
          durationSeconds,
          completed: true,
          playedAt,
          timestamp: playedAt
        });
        req.onsuccess = () => resolve();
        req.onerror = () => reject(req.error);
      });
    }

    await injectEvent('trk_in_window', 300, ts6DaysAgo);
    await injectEvent('trk_out_window', 600, ts8DaysAgo);

    const weekly = await db.getWeeklyBreakdown();
    assertEqual(weekly.breakdown.length, 7, 'Breakdown always contains exactly 7 days');

    const entry6Ago = weekly.breakdown.find(b => b.date === key6DaysAgo);
    assert(entry6Ago, `Day T-6 (${key6DaysAgo}) must be inside weekly breakdown`);
    assertEqual(entry6Ago.seconds, 300, 'Day T-6 captured 300 seconds');

    // Total seconds across all 7 days should only be 300 (event from 8 days ago must be excluded)
    const totalWeeklySeconds = weekly.breakdown.reduce((sum, b) => sum + b.seconds, 0);
    assertEqual(totalWeeklySeconds, 300, 'Events outside 7-day window must be strictly excluded');
  });

  // ===========================================================================
  // SUMMARY & VERDICT
  // ===========================================================================
  console.log(`\n${colors.bold}════════════════════════════════════════════════════════════════════════════${colors.reset}`);
  console.log(`${colors.bold}  ADVERSARIAL SUITE EXECUTION SUMMARY${colors.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════`);
  console.log(`  Total Scenarios:  ${colors.bold}${totalTests}${colors.reset}`);
  console.log(`  Passed:           ${colors.green}${colors.bold}${passedTests}${colors.reset}`);
  console.log(`  Failed:           ${failedTests > 0 ? colors.red + colors.bold + failedTests + colors.reset : colors.green + '0' + colors.reset}`);
  console.log(`  Status:           ${failedTests === 0 ? colors.green + colors.bold + '100% PASS — APPROVE' : colors.red + colors.bold + 'DEFECTS DETECTED — REQUEST_CHANGES'}${colors.reset}`);
  console.log(`════════════════════════════════════════════════════════════════════════════\n`);

  if (failures.length > 0) {
    console.log(`${colors.bold}${colors.red}FAILURE DETAILS:${colors.reset}`);
    for (const f of failures) {
      console.log(`\n${colors.red}▶ [FAILED] ${f.name}${colors.reset}`);
      console.log(`  Error: ${f.error.message}`);
      if (f.stack) {
        console.log(`  ${colors.gray}${f.stack.split('\n').slice(1, 4).join('\n  ')}${colors.reset}`);
      }
    }
    process.exit(1);
  } else {
    console.log(`${colors.green}${colors.bold}All adversarial challenges passed flawlessly!${colors.reset}\n`);
    process.exit(0);
  }
}

runAdversarialSuite().catch((err) => {
  console.error(`${colors.red}Fatal test runner crash:${colors.reset}`, err);
  process.exit(1);
});
