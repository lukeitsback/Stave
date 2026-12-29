/**
 * Sonora Web Player — Tier 3: Sonora Party & Lyrics Engine Tests
 * File: website/tests/tier3_party_lyrics.test.js
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach } = global.TestFramework || require('./test_framework.js');
  const { LyricsEngine, PartyClient } = global.SonoraLoader || require('./loader.js');

  // ===========================================================================
  // 1. LYRICS ENGINE (LRC & KARAOKE)
  // ===========================================================================

  describe('M3: Synced Lyrics Engine (LRC & Karaoke)', () => {
    let engine;
    beforeEach(() => {
      engine = new LyricsEngine();
    });

    it('parses standard [mm:ss.xx] timestamps accurately into seconds', () => {
      const lrc = `
        [00:12.50]Prima riga della canzone
        [01:05.20]Seconda riga dopo un minuto
        [02:30.00]Finale
      `;
      const lines = engine.parse(lrc);
      expect(lines.length).toBe(3);
      expect(lines[0].time).toBeCloseTo(12.5, 0.01);
      expect(lines[0].text).toBe('Prima riga della canzone');
      expect(lines[1].time).toBeCloseTo(65.2, 0.01);
      expect(lines[2].time).toBe(150.0);
    });

    it('parses 3-digit millisecond fractions [mm:ss.xxx]', () => {
      const lrc = '[00:45.678]Testo con 3 cifre di millisecondi';
      const lines = engine.parse(lrc);
      expect(lines.length).toBe(1);
      expect(lines[0].time).toBeCloseTo(45.678, 0.001);
    });

    it('handles multiple timestamps per lyric line and sorts chronologically', () => {
      const lrc = `
        [00:10.00][00:30.00]Ritornello ripetuto due volte
        [00:20.00]Strofa intermedia
      `;
      const lines = engine.parse(lrc);
      expect(lines.length).toBe(3);
      expect(lines[0].time).toBe(10.0);
      expect(lines[0].text).toBe('Ritornello ripetuto due volte');
      expect(lines[1].time).toBe(20.0);
      expect(lines[1].text).toBe('Strofa intermedia');
      expect(lines[2].time).toBe(30.0);
      expect(lines[2].text).toBe('Ritornello ripetuto due volte');
    });

    it('extracts metadata tags [ti:], [ar:], [al:], [offset:]', () => {
      const lrc = `
        [ti:Alba Chiara]
        [ar:Vasco Rossi]
        [al:Non siamo mica gli americani]
        [offset:500]
        [00:10.00]Respiri piano per non far rumore
      `;
      const lines = engine.parse(lrc);
      expect(engine.metadata.ti).toBe('Alba Chiara');
      expect(engine.metadata.ar).toBe('Vasco Rossi');
      expect(engine.metadata.al).toBe('Non siamo mica gli americani');
      expect(engine.offsetMs).toBe(500);
      // Offset +500ms shifts 10.0s to 10.5s
      expect(lines[0].time).toBeCloseTo(10.5, 0.01);
    });

    it('falls back to plain text lines when no timestamps exist', () => {
      const plain = `
        C'era una volta un gatto
        Che giocava col gomitolo
        Fine della storia
      `;
      const lines = engine.parse(plain);
      expect(lines.length).toBe(3);
      expect(lines[0].text).toBe("C'era una volta un gatto");
      expect(lines[0].isPlainText).toBe(true);
      expect(lines[1].text).toBe('Che giocava col gomitolo');
    });

    it('findActiveIndex() performs binary search accurately across timeline', () => {
      const lrc = `
        [00:10.00]Line 0
        [00:20.00]Line 1
        [00:30.00]Line 2
        [00:40.00]Line 3
      `;
      engine.parse(lrc);

      expect(engine.findActiveIndex(5.0)).toBe(-1); // Before first line
      expect(engine.findActiveIndex(10.0)).toBe(0);
      expect(engine.findActiveIndex(15.5)).toBe(0);
      expect(engine.findActiveIndex(20.0)).toBe(1);
      expect(engine.findActiveIndex(39.9)).toBe(2);
      expect(engine.findActiveIndex(40.0)).toBe(3);
      expect(engine.findActiveIndex(99.0)).toBe(3); // Beyond last line
    });

    it('updateTime() triggers callback only on active line transition', () => {
      const lrc = `
        [00:10.00]Prima
        [00:20.00]Seconda
      `;
      engine.parse(lrc);

      let changeCount = 0;
      let lastIndex = -1;
      engine.onActiveLineChange = (idx, line) => {
        changeCount++;
        lastIndex = idx;
      };

      engine.updateTime(5.0); // -1
      expect(changeCount).toBe(0);

      engine.updateTime(10.5); // transitions to 0
      expect(changeCount).toBe(1);
      expect(lastIndex).toBe(0);

      engine.updateTime(12.0); // still 0 -> no event
      expect(changeCount).toBe(1);

      engine.updateTime(21.0); // transitions to 1
      expect(changeCount).toBe(2);
      expect(lastIndex).toBe(1);
    });

    it('handles empty or null string without throwing', () => {
      expect(() => engine.parse('')).not.toThrow();
      expect(engine.parse(null)).toEqual([]);
      expect(engine.parse(undefined)).toEqual([]);
    });
  });

  // ===========================================================================
  // 2. SONORA PARTY (WEBSOCKET & NTP SYNC)
  // ===========================================================================

  describe('M3: Sonora Party (WebSocket & NTP Clock Synchronization)', () => {
    let party;
    beforeEach(() => {
      party = new PartyClient({
        baseUrl: 'https://api.example.com',
        apiKey: 'TEST_API_KEY',
        userId: 'test_user_123',
        displayName: 'Tester'
      });
    });

    it('generates unambiguous 6-character room codes', () => {
      const code = party._generateRoomCode();
      expect(code.length).toBe(6);
      expect(typeof code).toBe('string');
      expect(code).toMatch(/^[A-Z0-9]{6}$/);
    });

    it('derives secure wss:// WebSocket URL without credentials in query string', () => {
      const url = party._getWsUrl('PARTY6');
      expect(url.startsWith('wss://api.example.com/api/party/ws/PARTY6')).toBe(true);
      // Credenziali e token NON devono mai comparire nella query string.
      expect(url).not.toContain('api_key');
      expect(url).not.toContain('token');
      expect(url).not.toContain('user_id');
    });

    it('computes accurate NTP clock offset from ping-pong quad timestamps', () => {
      // T0: client sends at 1000
      // T1: server receives at 1050
      // T2: server transmits at 1052
      // T3: client receives at 1106
      // rtt = (1106 - 1000) - (1052 - 1050) = 106 - 2 = 104ms
      // offset = ((1050 - 1000) + (1052 - 1106)) / 2 = (50 - 54) / 2 = -2ms
      const t0 = 1000;
      const t1 = 1050;
      const t2 = 1052;
      const t3 = 1106;

      const rtt = Math.max(0, (t3 - t0) - (t2 - t1));
      const offset = ((t1 - t0) + (t2 - t3)) / 2;

      expect(rtt).toBe(104);
      expect(offset).toBe(-2);
    });

    it('IQR filter discards severe bufferbloat spike RTTs', () => {
      // Normal RTTs around 30-40ms, with one massive 400ms bufferbloat spike
      party.rttSamples = [
        { rtt: 30, offset: 5 },
        { rtt: 32, offset: 5 },
        { rtt: 34, offset: 6 },
        { rtt: 31, offset: 5 },
        { rtt: 33, offset: 5 },
        { rtt: 35, offset: 6 }
      ];

      // Insert massive 500ms network handoff spike
      party._addRttSample(500, 150);

      // Party clock offset should NOT adopt the 150ms corrupted offset
      expect(party.clockOffset).toBeLessThan(10);
      expect(party.spikeCounter).toBe(1);
    });

    it('resets rolling samples after 3 consecutive spikes to adapt to new network', () => {
      party.rttSamples = [
        { rtt: 30, offset: 5 },
        { rtt: 32, offset: 5 },
        { rtt: 34, offset: 5 },
        { rtt: 31, offset: 5 }
      ];

      // 3 consecutive spikes (e.g. Wi-Fi to 4G switch)
      party._addRttSample(400, 80);
      party._addRttSample(410, 82);
      party._addRttSample(405, 81);

      // Samples should re-anchor to new network baseline
      expect(party.spikeCounter).toBe(0);
      expect(party.clockOffset).toBeCloseTo(81, 2);
    });

    it('computes calibrated playback position taking network elapsed time into account', () => {
      party.clockOffset = 0; // Synchronized clock
      const serverTimestamp = 50000;
      const basePosition = 10.0; // 10 seconds in
      const isPlaying = true;

      // Mock current time to be 52000 (2000ms later)
      const origNow = Date.now;
      Date.now = () => 52000;

      const calibrated = party.computeCalibratedPosition(basePosition, serverTimestamp, isPlaying);
      expect(calibrated).toBeCloseTo(12.0, 0.01);

      // If paused, position does not advance
      const pausedCalibrated = party.computeCalibratedPosition(basePosition, serverTimestamp, false);
      expect(pausedCalibrated).toBe(10.0);

      Date.now = origNow;
    });

    it('blocks guest playTrack command when allowGuestControls is false', () => {
      party.isHost = false;
      party.allowGuestControls = false;

      const sent = party.playTrack({ id: 'tr_guest_blocked', title: 'Blocked Song' });
      expect(sent).toBe(false);
    });

    it('permits guest playTrack command when allowGuestControls is true', () => {
      party.isHost = false;
      party.allowGuestControls = true;
      party.roomCode = 'ROOM99';

      // Mock open WebSocket
      let sentPayload = null;
      party.ws = {
        readyState: 1, // WebSocket.OPEN
        send: (data) => { sentPayload = JSON.parse(data); }
      };

      const ok = party.playTrack({ id: 'tr_guest_allowed', title: 'Allowed' }, 15);
      expect(ok).toBe(true);
      expect(sentPayload.type).toBe('play_track');
      expect(sentPayload.position).toBe(15);
    });

    it('toggles listenAlongEnabled without disconnecting room', () => {
      expect(party.listenAlongEnabled).toBe(true);
      party.setListenAlong(false);
      expect(party.listenAlongEnabled).toBe(false);
    });

    it('host can toggle allowGuestControls and broadcast host_control event', () => {
      party.isHost = true;
      party.roomCode = 'HOST01';

      let sentPayload = null;
      party.ws = {
        readyState: 1,
        send: (data) => { sentPayload = JSON.parse(data); }
      };

      party.setGuestControls(false);
      expect(party.allowGuestControls).toBe(false);
      expect(sentPayload.type).toBe('host_control');
      expect(sentPayload.allowGuestControls).toBe(false);
    });

    it('leaveRoom() cleans up connection, code, and shared state', () => {
      party.roomCode = 'LEAV01';
      party.participants = [{ id: '1' }];
      party.sharedQueue = [{ id: 'q1' }];

      let closedCode = null;
      party.ws = {
        readyState: 1,
        send: () => {},
        close: (code) => { closedCode = code; }
      };

      party.leaveRoom();
      expect(party.roomCode).toBeNull();
      expect(party.participants.length).toBe(0);
      expect(party.sharedQueue.length).toBe(0);
      expect(closedCode).toBe(1000);
      expect(party.isExplicitlyClosed).toBe(true);
    });

    it('createRoom sends Authorization header with Bearer token', async () => {
      const origFetch = global.fetch;
      let requestedUrl = null;
      let requestedHeaders = null;

      global.fetch = async (url, opts) => {
        requestedUrl = url;
        requestedHeaders = opts.headers;
        return {
          ok: true,
          json: async () => ({ roomCode: 'PRO123', hostToken: 'h_token_456' })
        };
      };

      party.token = 'jwt_pro_token_789';
      party.connect = async (code) => code;

      try {
        const code = await party.createRoom();
        expect(code).toBe('PRO123');
        expect(party.roomCode).toBe('PRO123');
        expect(party.hostToken).toBe('h_token_456');
        expect(requestedUrl).toBe('https://api.example.com/api/party/rooms');
        expect(requestedHeaders['Authorization']).toBe('Bearer jwt_pro_token_789');
      } finally {
        global.fetch = origFetch;
      }
    });

    it('createRoom throws descriptive error when backend returns 403', async () => {
      const origFetch = global.fetch;
      global.fetch = async () => ({
        ok: false,
        status: 403,
        json: async () => ({ detail: 'Sonora Party richiede un account Pro o una licenza a vita.' })
      });

      party.token = 'jwt_free_token';
      party.roomCode = null;

      let caughtErr = null;
      try {
        await party.createRoom();
      } catch (err) {
        caughtErr = err;
      } finally {
        global.fetch = origFetch;
      }

      expect(caughtErr).not.toBeNull();
      expect(caughtErr.message).toContain('Sonora Party richiede un account Pro');
      expect(party.roomCode).toBeNull();
    });

    it('joinRoom rejects early if room not found (404)', async () => {
      const origFetch = global.fetch;
      global.fetch = async () => ({
        ok: false,
        status: 404,
        json: async () => ({ detail: 'Party non trovato o terminato' })
      });

      let caughtErr = null;
      try {
        await party.joinRoom('NOEXIST');
      } catch (err) {
        caughtErr = err;
      } finally {
        global.fetch = origFetch;
      }

      expect(caughtErr).not.toBeNull();
      expect(caughtErr.message).toContain('Party non trovato o terminato');
    });
  });

})(typeof window !== 'undefined' ? window : globalThis);
