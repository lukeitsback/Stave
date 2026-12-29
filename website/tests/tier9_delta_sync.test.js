/**
 * Sonora Web Player — Tier 9: Delta Sync & Sync Meta Engine Suite (Blocco B1)
 * File: website/tests/tier9_delta_sync.test.js
 * 
 * Verifies full parity and reliability of:
 * 1. Sync Meta Store & Revision Persistence (server_revision, pending_mutations)
 * 2. Local Mutation Enqueueing & Scoped Options (skipEnqueue flag)
 * 3. Bidirectional Delta Event Application (applyDeltaEvent)
 * 4. Delta Synchronization Lifecycle (syncDelta push, getDelta pull, require_full_sync fallback)
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach, afterEach } = global.TestFramework || require('./test_framework.js');
  const { SonoraDB, ApiClient } = global.SonoraLoader || require('./loader.js');

  describe('Tier 9: Sync Meta & Mutation Queue Operations', () => {
    let db;

    beforeEach(async () => {
      db = new SonoraDB('test_tier9_meta_' + Date.now() + '_' + Math.random().toString(36).substring(2, 6));
      await db.init();
    });

    afterEach(async () => {
      if (db) {
        await db.close();
      }
    });

    it('retrieves default value when sync_meta key is missing and persists values accurately', async () => {
      const missing = await db.getSyncMeta('non_existent_key', { fallback: true });
      expect(missing.fallback).toBe(true);

      await db.setSyncMeta('custom_key', { a: 1, b: 'test' });
      const retrieved = await db.getSyncMeta('custom_key');
      expect(retrieved.a).toBe(1);
      expect(retrieved.b).toBe('test');
    });

    it('initializes server_revision at 0 and increments on setServerRevision', async () => {
      const initialRev = await db.getServerRevision();
      expect(initialRev).toBe(0);

      await db.setServerRevision(42);
      const updatedRev = await db.getServerRevision();
      expect(updatedRev).toBe(42);
    });

    it('enqueues mutations with unique IDs and appends to pending_mutations queue', async () => {
      const m1 = await db.enqueueMutation('LIKE_TRACK', { track: { id: 't1', title: 'Song 1' } });
      const m2 = await db.enqueueMutation('CREATE_PLAYLIST', { playlist: { id: 'p1', title: 'My Mix' } });

      expect(m1.mutation_id).toContain('mut_');
      expect(m2.mutation_id).toContain('mut_');
      expect(m1.mutation_id !== m2.mutation_id).toBe(true);

      const pending = await db.getPendingMutations();
      expect(pending.length).toBe(2);
      expect(pending[0].action).toBe('LIKE_TRACK');
      expect(pending[1].action).toBe('CREATE_PLAYLIST');
    });

    it('clears all or selectively removes processed mutations from queue', async () => {
      const m1 = await db.enqueueMutation('LIKE_TRACK', { track: { id: 't1' } });
      const m2 = await db.enqueueMutation('LIKE_TRACK', { track: { id: 't2' } });
      const m3 = await db.enqueueMutation('LIKE_TRACK', { track: { id: 't3' } });

      // Selective removal
      await db.clearPendingMutations([m1.mutation_id, m3.mutation_id]);
      let pending = await db.getPendingMutations();
      expect(pending.length).toBe(1);
      expect(pending[0].mutation_id).toBe(m2.mutation_id);

      // Complete clear
      await db.clearPendingMutations();
      pending = await db.getPendingMutations();
      expect(pending.length).toBe(0);
    });
  });

  describe('Tier 9: Local CRUD Mutation Auto-Enqueueing', () => {
    let db;

    beforeEach(async () => {
      db = new SonoraDB('test_tier9_crud_' + Date.now() + '_' + Math.random().toString(36).substring(2, 6));
      await db.init();
    });

    afterEach(async () => {
      if (db) {
        await db.close();
      }
    });

    it('auto-enqueues LIKE_TRACK and UNLIKE_TRACK mutations unless skipEnqueue is set', async () => {
      await db.setTrackLiked({ id: 'tr_like_1', title: 'Liked Track' }, true);
      let pending = await db.getPendingMutations();
      expect(pending.length).toBe(1);
      expect(pending[0].action).toBe('LIKE_TRACK');
      expect(pending[0].payload.track.id).toBe('tr_like_1');

      await db.setTrackLiked({ id: 'tr_like_1' }, false);
      pending = await db.getPendingMutations();
      expect(pending.length).toBe(2);
      expect(pending[1].action).toBe('UNLIKE_TRACK');
      expect(pending[1].payload.track_id).toBe('tr_like_1');

      // With skipEnqueue: true
      await db.setTrackLiked({ id: 'tr_like_2', title: 'Skipped' }, true, { skipEnqueue: true });
      pending = await db.getPendingMutations();
      expect(pending.length).toBe(2); // No new mutation enqueued
    });

    it('auto-enqueues CREATE_PLAYLIST, PLAYLIST_ADD_TRACK, PLAYLIST_REMOVE_TRACK, REORDER, and DELETE', async () => {
      // 1. Create Playlist
      const pl = await db.savePlaylist({ id: 'pl_test_1', title: 'Rock Anthems', tracks: [] });
      let pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'CREATE_PLAYLIST' && m.payload.playlist.id === 'pl_test_1')).toBe(true);

      // 2. Add Track (should enqueue PLAYLIST_ADD_TRACK, and NOT duplicate CREATE_PLAYLIST)
      await db.addTrackToPlaylist('pl_test_1', { id: 'tr_1', title: 'Track 1' });
      pending = await db.getPendingMutations();
      const addMutations = pending.filter(m => m.action === 'PLAYLIST_ADD_TRACK');
      expect(addMutations.length).toBe(1);
      expect(addMutations[0].payload.playlist_id).toBe('pl_test_1');
      expect(addMutations[0].payload.track.id).toBe('tr_1');

      // 3. Reorder Tracks
      await db.addTrackToPlaylist('pl_test_1', { id: 'tr_2', title: 'Track 2' });
      await db.reorderPlaylistTracks('pl_test_1', [{ id: 'tr_2', title: 'Track 2' }, { id: 'tr_1', title: 'Track 1' }]);
      pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'REORDER_PLAYLIST_TRACKS')).toBe(true);

      // 4. Update Metadata
      await db.updatePlaylistMetadata('pl_test_1', { name: 'New Title', is_public: false });
      pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'UPDATE_PLAYLIST_METADATA' && m.payload.name === 'New Title')).toBe(true);

      // 5. Remove Track
      await db.removeTrackFromPlaylist('pl_test_1', 'tr_1');
      pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'PLAYLIST_REMOVE_TRACK' && m.payload.track_id === 'tr_1')).toBe(true);

      // 6. Delete Playlist
      await db.deletePlaylist('pl_test_1');
      pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'DELETE_PLAYLIST' && m.payload.playlist_id === 'pl_test_1')).toBe(true);
    });

    it('auto-enqueues FOLLOW_ARTIST, UNFOLLOW_ARTIST, SAVE_ALBUM, and UNSAVE_ALBUM', async () => {
      // Artist Follow / Unfollow
      await db.setArtistFollowed({ id: 'art_1', name: 'Queen' }, true);
      let pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'FOLLOW_ARTIST' && m.payload.artist.id === 'art_1')).toBe(true);

      await db.setArtistFollowed({ id: 'art_1' }, false);
      pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'UNFOLLOW_ARTIST' && m.payload.artist_id === 'art_1')).toBe(true);

      // Album Save / Unsave
      await db.setAlbumSaved({ id: 'alb_1', title: 'A Night at the Opera' }, true);
      pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'SAVE_ALBUM' && m.payload.album.id === 'alb_1')).toBe(true);

      await db.setAlbumSaved({ id: 'alb_1' }, false);
      pending = await db.getPendingMutations();
      expect(pending.some(m => m.action === 'UNSAVE_ALBUM' && m.payload.album_id === 'alb_1')).toBe(true);
    });
  });

  describe('Tier 9: Bidirectional Event Application (applyDeltaEvent)', () => {
    let db;

    beforeEach(async () => {
      db = new SonoraDB('test_tier9_apply_' + Date.now() + '_' + Math.random().toString(36).substring(2, 6));
      await db.init();
    });

    afterEach(async () => {
      if (db) {
        await db.close();
      }
    });

    it('applies remote LIKE_TRACK and UNLIKE_TRACK without re-enqueueing local mutations', async () => {
      // 1. Remote LIKE_TRACK
      await db.applyDeltaEvent({
        action: 'LIKE_TRACK',
        payload: { track: { id: 'tr_remote_1', title: 'Remote Song', artist: 'Remote Artist' } }
      });

      const isLiked = await db.isTrackLiked('tr_remote_1');
      expect(isLiked).toBe(true);

      // Ensure no mutations were re-enqueued
      let pending = await db.getPendingMutations();
      expect(pending.length).toBe(0);

      // 2. Remote UNLIKE_TRACK
      await db.applyDeltaEvent({
        action: 'UNLIKE_TRACK',
        payload: { track_id: 'tr_remote_1' }
      });

      const isStillLiked = await db.isTrackLiked('tr_remote_1');
      expect(isStillLiked).toBe(false);

      pending = await db.getPendingMutations();
      expect(pending.length).toBe(0);
    });

    it('applies remote CREATE_PLAYLIST, PLAYLIST_ADD_TRACK, REORDER, and DELETE_PLAYLIST', async () => {
      // 1. CREATE_PLAYLIST
      await db.applyDeltaEvent({
        action: 'CREATE_PLAYLIST',
        payload: { playlist: { id: 'pl_remote_1', title: 'Remote Hits', tracks: [] } }
      });

      let pl = await db.getPlaylistById('pl_remote_1');
      expect(pl).not.toBe(null);
      expect(pl.title).toBe('Remote Hits');

      // 2. PLAYLIST_ADD_TRACK
      await db.applyDeltaEvent({
        action: 'PLAYLIST_ADD_TRACK',
        payload: { playlist_id: 'pl_remote_1', track: { id: 'tr_p1', title: 'Song P1' } }
      });
      await db.applyDeltaEvent({
        action: 'PLAYLIST_ADD_TRACK',
        payload: { playlist_id: 'pl_remote_1', track: { id: 'tr_p2', title: 'Song P2' } }
      });

      pl = await db.getPlaylistById('pl_remote_1');
      expect(pl.tracks.length).toBe(2);

      // 3. REORDER_PLAYLIST_TRACKS
      await db.applyDeltaEvent({
        action: 'REORDER_PLAYLIST_TRACKS',
        payload: { playlist_id: 'pl_remote_1', track_ids: ['tr_p2', 'tr_p1'] }
      });

      pl = await db.getPlaylistById('pl_remote_1');
      expect(pl.tracks[0].id).toBe('tr_p2');
      expect(pl.tracks[1].id).toBe('tr_p1');

      // 4. UPDATE_PLAYLIST_METADATA
      await db.applyDeltaEvent({
        action: 'UPDATE_PLAYLIST_METADATA',
        payload: { playlist_id: 'pl_remote_1', name: 'Updated Remote Hits', is_public: true }
      });

      pl = await db.getPlaylistById('pl_remote_1');
      expect(pl.title).toBe('Updated Remote Hits');
      expect(pl.isPublic).toBe(true);

      // 5. DELETE_PLAYLIST
      await db.applyDeltaEvent({
        action: 'DELETE_PLAYLIST',
        payload: { playlist_id: 'pl_remote_1' }
      });

      pl = await db.getPlaylistById('pl_remote_1');
      expect(pl).toBe(null);

      // Zero local mutations enqueued during all remote delta event application
      const pending = await db.getPendingMutations();
      expect(pending.length).toBe(0);
    });
  });

  describe('Tier 9: Delta Synchronization End-to-End Orchestration', () => {
    let db;
    let mockApi;

    beforeEach(async () => {
      db = new SonoraDB('test_tier9_e2e_' + Date.now() + '_' + Math.random().toString(36).substring(2, 6));
      await db.init();
    });

    afterEach(async () => {
      if (db) {
        await db.close();
      }
    });

    it('performs cold bootstrap full sync on first sync (revision 0) and sets server_revision', async () => {
      let fullSyncCalled = false;
      mockApi = {
        readCloudLibrary: async () => {
          fullSyncCalled = true;
          return {
            revision: 10,
            playlists: [{ id: 'pl_srv_1', title: 'Server Mix', tracks: [] }],
            liked_tracks: [{ id: 'tr_srv_1', title: 'Server Track' }],
            followed_artists: [],
            saved_albums: [],
            deleted_items: []
          };
        },
        syncLibrary: async (payload) => {
          return { success: true, revision: 11 };
        },
        syncDelta: async () => { throw new Error('syncDelta should not be called on cold bootstrap'); },
        getDelta: async () => { throw new Error('getDelta should not be called on cold bootstrap'); }
      };

      const result = await db.syncWithCloud(mockApi);
      expect(result.success).toBe(true);
      expect(fullSyncCalled).toBe(true);

      const rev = await db.getServerRevision();
      expect(rev >= 10).toBe(true);

      const likes = await db.getLikedTracks();
      expect(likes.some(t => t.id === 'tr_srv_1')).toBe(true);
    });

    it('performs incremental delta sync on subsequent sync, pushing mutations and pulling remote events', async () => {
      // Establish initial baseline
      await db.setServerRevision(10);

      // Add local mutation
      await db.setTrackLiked({ id: 'tr_loc_delta_1', title: 'Local Delta Track' }, true);
      let pending = await db.getPendingMutations();
      expect(pending.length).toBe(1);

      let deltaPushed = false;
      let deltaPulled = false;

      mockApi = {
        syncDelta: async (payload) => {
          deltaPushed = true;
          expect(payload.base_revision).toBe(10);
          expect(payload.mutations.length).toBe(1);
          return {
            success: true,
            current_revision: 11,
            applied_mutations: [payload.mutations[0].mutation_id],
            ignored_mutations: [],
            require_full_sync: false
          };
        },
        getDelta: async (sinceRev) => {
          deltaPulled = true;
          expect(sinceRev).toBe(11);
          return {
            success: true,
            current_revision: 12,
            events: [
              {
                revision: 12,
                action: 'LIKE_TRACK',
                mutation_id: 'mut_remote_99',
                payload: { track: { id: 'tr_rem_delta_2', title: 'Remote Delta Track' } }
              }
            ],
            require_full_sync: false
          };
        },
        readCloudLibrary: async () => { throw new Error('Full sync should not be called'); },
        syncLibrary: async () => { throw new Error('Full sync should not be called'); }
      };

      const syncResult = await db.syncWithCloud(mockApi);
      expect(syncResult.success).toBe(true);
      expect(syncResult.strategy).toBe('delta_sync');
      expect(deltaPushed).toBe(true);
      expect(deltaPulled).toBe(true);
      expect(syncResult.revision).toBe(12);

      // Local queue is cleared of applied mutations
      pending = await db.getPendingMutations();
      expect(pending.length).toBe(0);

      // Remote event was applied locally
      const isRemoteLiked = await db.isTrackLiked('tr_rem_delta_2');
      expect(isRemoteLiked).toBe(true);

      // Server revision is advanced
      const currentRev = await db.getServerRevision();
      expect(currentRev).toBe(12);
    });

    it('falls back seamlessly to full sync when require_full_sync is true', async () => {
      await db.setServerRevision(5);
      let fullSyncExecuted = false;

      mockApi = {
        syncDelta: async () => ({ require_full_sync: true }),
        getDelta: async () => ({ require_full_sync: true }),
        readCloudLibrary: async () => {
          fullSyncExecuted = true;
          return {
            revision: 20,
            playlists: [],
            liked_tracks: [{ id: 'tr_fb_1', title: 'Fallback Track' }],
            followed_artists: [],
            saved_albums: [],
            deleted_items: []
          };
        },
        syncLibrary: async () => {
          return { success: true, revision: 21 };
        }
      };

      const result = await db.syncWithCloud(mockApi);
      expect(result.success).toBe(true);
      expect(fullSyncExecuted).toBe(true);
      expect(await db.getServerRevision()).toBe(20);
    });
  });

})(typeof window !== 'undefined' ? window : globalThis);
