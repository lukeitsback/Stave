/**
 * Sonora Web Player — Tier 5: Search Parity, Deezer Details & Fullscreen Lyrics Tests
 * File: website/tests/tier5_search_details.test.js
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach } = global.TestFramework || require('./test_framework.js');
  const { ApiClient, LyricsEngine } = global.SonoraLoader || require('./loader.js');

  // ===========================================================================
  // 1. NAVIGATION STACK
  // ===========================================================================

  describe('Tier 5: Navigation Stack & Route History', () => {
    // Recreate NavigationStack logic for isolated contract validation
    class NavigationStack {
      constructor() {
        this.stack = [];
      }
      push(viewName, data = null) {
        this.stack.push({ view: viewName, data });
      }
      pop() {
        return this.stack.pop() || null;
      }
      peek() {
        return this.stack.length > 0 ? this.stack[this.stack.length - 1] : null;
      }
      canGoBack() {
        return this.stack.length > 1;
      }
      clear() {
        this.stack = [];
      }
    }

    let nav;
    beforeEach(() => {
      nav = new NavigationStack();
    });

    it('starts empty with canGoBack returning false', () => {
      expect(nav.peek()).toBe(null);
      expect(nav.canGoBack()).toBe(false);
      expect(nav.pop()).toBe(null);
    });

    it('pushes initial view and retains it at top', () => {
      nav.push('discover');
      expect(nav.peek().view).toBe('discover');
      expect(nav.canGoBack()).toBe(false);
    });

    it('supports deep multi-level navigation and unwinds in reverse order', () => {
      nav.push('discover');
      nav.push('search', { query: 'Coldplay' });
      nav.push('artist', { artistId: '123' });
      nav.push('album', { albumId: '456' });

      expect(nav.canGoBack()).toBe(true);
      expect(nav.peek().view).toBe('album');
      expect(nav.peek().data.albumId).toBe('456');

      // Pop album -> returns to artist
      const popped1 = nav.pop();
      expect(popped1.view).toBe('album');
      expect(nav.peek().view).toBe('artist');
      expect(nav.peek().data.artistId).toBe('123');

      // Pop artist -> returns to search
      const popped2 = nav.pop();
      expect(popped2.view).toBe('artist');
      expect(nav.peek().view).toBe('search');
      expect(nav.peek().data.query).toBe('Coldplay');

      // Pop search -> returns to discover
      const popped3 = nav.pop();
      expect(popped3.view).toBe('search');
      expect(nav.peek().view).toBe('discover');
      expect(nav.canGoBack()).toBe(false);
    });
  });

  // ===========================================================================
  // 2. TRACK NORMALIZATION CONTRACT
  // ===========================================================================

  describe('Tier 5: Deezer Track Normalization', () => {
    function normalizeDeezerTrack(t, fallbackArtist = null, fallbackCover = null) {
      if (!t) return null;
      const idStr = String(t.id || '');
      const trackId = idStr.startsWith('dz_') ? idStr : `dz_${idStr}`;
      return {
        id: trackId,
        title: t.title || t.title_short || 'Brano',
        artist: (t.artist && t.artist.name) || fallbackArtist || t.artist || 'Artista',
        artistId: (t.artist && t.artist.id) ? String(t.artist.id) : null,
        album: (t.album && t.album.title) || t.album || '',
        albumId: (t.album && t.album.id) ? String(t.album.id) : null,
        coverUrl: (t.album && (t.album.cover_big || t.album.cover_medium || t.album.cover)) ||
                  (t.artist && (t.artist.picture_big || t.artist.picture_medium)) ||
                  fallbackCover || 'logo.png',
        durationSeconds: Number(t.duration || 0),
        preview: t.preview || null,
        streamUrl: t.preview || null
      };
    }

    it('normalizes full Deezer track object with numeric ID and nested artist/album', () => {
      const raw = {
        id: 3135556,
        title: 'Harder, Better, Faster, Stronger',
        duration: 224,
        preview: 'https://cdns-preview-d.dzcdn.net/stream/sample.mp3',
        artist: { id: 27, name: 'Daft Punk', picture_big: 'https://e-cdns-images.dzcdn.net/artist.jpg' },
        album: { id: 302127, title: 'Discovery', cover_big: 'https://e-cdns-images.dzcdn.net/album.jpg' }
      };

      const track = normalizeDeezerTrack(raw);
      expect(track.id).toBe('dz_3135556');
      expect(track.title).toBe('Harder, Better, Faster, Stronger');
      expect(track.artist).toBe('Daft Punk');
      expect(track.artistId).toBe('27');
      expect(track.album).toBe('Discovery');
      expect(track.albumId).toBe('302127');
      expect(track.coverUrl).toBe('https://e-cdns-images.dzcdn.net/album.jpg');
      expect(track.durationSeconds).toBe(224);
      expect(track.preview).toBe('https://cdns-preview-d.dzcdn.net/stream/sample.mp3');
    });

    it('handles already prefixed dz_ IDs without doubling prefix', () => {
      const raw = { id: 'dz_999888', title: 'Test Track', artist: { name: 'Band' } };
      const track = normalizeDeezerTrack(raw);
      expect(track.id).toBe('dz_999888');
    });

    it('uses fallback artist and cover when nested metadata is missing', () => {
      const raw = { id: 12345, title: 'Bonus Track', duration: 180 };
      const track = normalizeDeezerTrack(raw, 'Artista Primario', 'https://example.com/fallback.jpg');
      expect(track.artist).toBe('Artista Primario');
      expect(track.coverUrl).toBe('https://example.com/fallback.jpg');
      expect(track.durationSeconds).toBe(180);
    });

    it('safely handles null or undefined inputs', () => {
      expect(normalizeDeezerTrack(null)).toBe(null);
      expect(normalizeDeezerTrack(undefined)).toBe(null);
    });
  });

  // ===========================================================================
  // 3. FULLSCREEN LYRICS & OFFSET CALIBRATION
  // ===========================================================================

  describe('Tier 5: Lyrics Offset Calibration & Multi-Container', () => {
    let engine;
    beforeEach(() => {
      engine = new LyricsEngine();
    });

    it('adjusts timestamps when manual offset is applied (+/- ms)', () => {
      const lrc = `
        [00:10.00]Prima riga
        [00:20.00]Seconda riga
      `;
      engine.parse(lrc);
      expect(engine.lines[0].time).toBe(10.0);
      expect(engine.lines[1].time).toBe(20.0);

      // Advance lyrics by +500ms (lines appear 0.5s earlier or shifted)
      engine.setManualOffset(500);
      expect(engine.lines[0].time).toBe(10.5);
      expect(engine.lines[1].time).toBe(20.5);

      // Delay lyrics by -500ms
      engine.setManualOffset(-500);
      expect(engine.lines[0].time).toBe(9.5);
      expect(engine.lines[1].time).toBe(19.5);

      // Reset to 0
      engine.setManualOffset(0);
      expect(engine.lines[0].time).toBe(10.0);
      expect(engine.lines[1].time).toBe(20.0);
    });

    it('binary search findActiveIndex accurately reflects offset adjustments', () => {
      const lrc = `
        [00:10.00]Riga 1
        [00:20.00]Riga 2
        [00:30.00]Riga 3
      `;
      engine.parse(lrc);

      // At 19.8s with offset 0 -> active is line 0 (Riga 1)
      expect(engine.findActiveIndex(19.8)).toBe(0);

      // If we apply offset -500ms -> Riga 2 moves to 19.5s
      engine.setManualOffset(-500);
      expect(engine.lines[1].time).toBe(19.5);
      // Now at 19.8s -> active is line 1 (Riga 2)
      expect(engine.findActiveIndex(19.8)).toBe(1);
    });

    it('supports structured JSON lyrics array from backend /api/lyrics', () => {
      const jsonPayload = [
        { text: 'First line', timestampMs: 12000 },
        { text: 'Second line', timestampMs: 25500 }
      ];

      const lines = engine.parse(jsonPayload);
      expect(lines.length).toBe(2);
      expect(lines[0].time).toBe(12.0);
      expect(lines[0].text).toBe('First line');
      expect(lines[1].time).toBe(25.5);
      expect(lines[1].text).toBe('Second line');

      // Calibrate offset on JSON parsed lines
      engine.setManualOffset(250);
      expect(engine.lines[0].time).toBe(12.25);
      expect(engine.lines[1].time).toBe(25.75);
    });

    it('supports response wrapper object { lyrics: [...] }', () => {
      const resObj = {
        lyrics: [
          { text: 'Intro', timestampMs: 5000 },
          { text: 'Verse', timestampMs: 15000 }
        ]
      };
      const lines = engine.parse(resObj);
      expect(lines.length).toBe(2);
      expect(lines[0].time).toBe(5.0);
      expect(lines[1].time).toBe(15.0);
    });
  });

  // ===========================================================================
  // 4. RECENT SEARCHES MANAGEMENT
  // ===========================================================================

  describe('Tier 5: Recent Searches Storage & History', () => {
    let mockStorage = {};
    const storageManager = {
      get() {
        return mockStorage['sonora_recent_searches'] ? JSON.parse(mockStorage['sonora_recent_searches']) : [];
      },
      add(item) {
        const recents = this.get().filter(r => {
          if (item.id && r.id === item.id) return false;
          if (item.query && r.query && r.query.toLowerCase() === item.query.toLowerCase()) return false;
          return true;
        });
        recents.unshift(item);
        mockStorage['sonora_recent_searches'] = JSON.stringify(recents.slice(0, 12));
      },
      remove(id) {
        const recents = this.get().filter(r => r.id !== id && r.query !== id);
        mockStorage['sonora_recent_searches'] = JSON.stringify(recents);
      },
      clear() {
        delete mockStorage['sonora_recent_searches'];
      }
    };

    beforeEach(() => {
      mockStorage = {};
    });

    it('stores recent query search item and prevents duplicates', () => {
      storageManager.add({ type: 'query', id: 'q_maroon 5', query: 'Maroon 5' });
      expect(storageManager.get().length).toBe(1);

      // Re-adding with different casing moves to front without duplicating
      storageManager.add({ type: 'query', id: 'q_maroon 5', query: 'maroon 5' });
      expect(storageManager.get().length).toBe(1);
      expect(storageManager.get()[0].query).toBe('maroon 5');
    });

    it('caps recent search history at 12 items (LRU)', () => {
      for (let i = 1; i <= 15; i++) {
        storageManager.add({ type: 'query', id: `q_${i}`, query: `Query ${i}` });
      }
      const items = storageManager.get();
      expect(items.length).toBe(12);
      expect(items[0].query).toBe('Query 15');
      expect(items[11].query).toBe('Query 4');
    });

    it('removes individual item by id', () => {
      storageManager.add({ type: 'query', id: 'q_1', query: 'Artist 1' });
      storageManager.add({ type: 'query', id: 'q_2', query: 'Artist 2' });
      expect(storageManager.get().length).toBe(2);

      storageManager.remove('q_1');
      const items = storageManager.get();
      expect(items.length).toBe(1);
      expect(items[0].id).toBe('q_2');
    });

    it('clears all recent search items', () => {
      storageManager.add({ type: 'query', id: 'q_1', query: 'Artist 1' });
      storageManager.add({ type: 'query', id: 'q_2', query: 'Artist 2' });
      expect(storageManager.get().length).toBe(2);

      storageManager.clear();
      expect(storageManager.get().length).toBe(0);
    });
  });

  // ===========================================================================
  // 5. DEEZER API CLIENT CONTRACT
  // ===========================================================================

  describe('Tier 5: Deezer API Proxy Client Contract', () => {
    let client;
    beforeEach(() => {
      client = new ApiClient();
    });

    it('implements getDeezer, getDeezerArtist, getDeezerAlbum, and searchDeezer', () => {
      expect(typeof client.getDeezer).toBe('function');
      expect(typeof client.getDeezerArtist).toBe('function');
      expect(typeof client.getDeezerArtistTop).toBe('function');
      expect(typeof client.getDeezerArtistAlbums).toBe('function');
      expect(typeof client.getDeezerAlbum).toBe('function');
      expect(typeof client.searchDeezer).toBe('function');
      expect(typeof client.getLyrics).toBe('function');
    });

    it('searchDeezer returns empty array when query is empty', async () => {
      const results = await client.searchDeezer('');
      expect(results).toEqual([]);
      const resultsSpaces = await client.searchDeezer('   ');
      expect(resultsSpaces).toEqual([]);
    });

    it('getDeezerAlbum sanitizes albumId prefixes before querying endpoint', async () => {
      let requestedPath = null;
      client.getDeezer = async (path) => {
        requestedPath = path;
        return { id: 302127, title: 'Discovery' };
      };

      await client.getDeezerAlbum('dz_302127');
      expect(requestedPath).toBe('album/302127');

      await client.getDeezerAlbum('alb_54321');
      expect(requestedPath).toBe('album/54321');

      await client.getDeezerAlbum(999);
      expect(requestedPath).toBe('album/999');
    });

    it('getDeezerArtist sanitizes artistId prefixes before querying endpoint', async () => {
      let requestedPath = null;
      client.getDeezer = async (path) => {
        requestedPath = path;
        return { id: 27, name: 'Daft Punk' };
      };

      await client.getDeezerArtist('art_27');
      expect(requestedPath).toBe('artist/27');

      await client.getDeezerArtist('dz_123');
      expect(requestedPath).toBe('artist/123');
    });
  });

})(typeof window !== 'undefined' ? window : globalThis);
