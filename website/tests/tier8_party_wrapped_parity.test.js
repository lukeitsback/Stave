/**
 * Sonora Web Player — Tier 8: Sonora Party & Sonora Wrapped Parity Suite
 * File: website/tests/tier8_party_wrapped_parity.test.js
 * Verifies full parity of:
 * 1. Party 6-Digit Segmented PIN Auto-Advance & Paste
 * 2. Party Collaborative Shared Queue (Add, Reorder, Remove, Attribution)
 * 3. Sonora Wrapped Hero Card, Top 10 Chart & Qualified Listening Enforcement
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach, afterEach } = global.TestFramework || require('./test_framework.js');
  const { SonoraApp } = global.SonoraLoader || require('./loader.js');

  describe('Tier 8: Party 6-Digit Segmented PIN & Input Automation', () => {
  let app;

  beforeEach(async () => {
    app = new SonoraApp();
    await app.init();
    if (globalThis.mockFetch) {
      globalThis.mockFetch.reset();
    }
  });

  afterEach(() => {
    if (app && app.audio) {
      app.audio.stop();
    }
    if (app && app.party) {
      app.party.leaveRoom();
    }
  });

  it('openPartyModal resets all 6 PIN boxes and hidden input', () => {
    for (let i = 0; i < 6; i++) {
      const box = document.getElementById(`party-pin-${i}`);
      if (box) box.value = 'X';
    }
    const hidden = document.getElementById('party-room-code-input');
    if (hidden) hidden.value = 'XXXXXX';

    app.openPartyModal();

    for (let i = 0; i < 6; i++) {
      const box = document.getElementById(`party-pin-${i}`);
      expect(box.value).toBe('');
    }
    expect(hidden.value).toBe('');
    const modal = document.getElementById('party-modal-overlay');
    expect(modal.classList.contains('hidden')).toBe(false);
  });

  it('getPartyPinValue accurately concatenates segmented boxes', () => {
    const chars = ['S', 'O', 'N', 'O', 'R', 'A'];
    for (let i = 0; i < 6; i++) {
      const box = document.getElementById(`party-pin-${i}`);
      if (box) box.value = chars[i];
    }

    const pin = app.getPartyPinValue();
    expect(pin).toBe('SONORA');
  });

  it('_bindPartyPinInputs distributes pasted text across all 6 boxes', () => {
    const box0 = document.getElementById('party-pin-0');
    expect(box0).toBeDefined();

    // Trigger paste event
    const mockPasteEvent = {
      type: 'paste',
      preventDefault: () => {},
      clipboardData: {
        getData: () => 'snr-888'
      }
    };

    box0.dispatchEvent(mockPasteEvent);

    expect(document.getElementById('party-pin-0').value).toBe('S');
    expect(document.getElementById('party-pin-1').value).toBe('N');
    expect(document.getElementById('party-pin-2').value).toBe('R');
    expect(document.getElementById('party-pin-3').value).toBe('8');
    expect(document.getElementById('party-pin-4').value).toBe('8');
    expect(document.getElementById('party-pin-5').value).toBe('8');

    expect(app.getPartyPinValue()).toBe('SNR888');
  });

  it('joinPartyRoom reads from segmented PIN and joins the room', async () => {
    let joinedRoomCode = null;
    app.party.joinRoom = async (code) => {
      joinedRoomCode = code;
      app.party.roomCode = code;
      return { roomCode: code, isHost: false };
    };

    const box0 = document.getElementById('party-pin-0');
    box0.dispatchEvent({
      type: 'paste',
      preventDefault: () => {},
      clipboardData: { getData: () => 'ROOM42' }
    });

    await app.joinPartyRoom();

    expect(joinedRoomCode).toBe('ROOM42');
    const modal = document.getElementById('party-modal-overlay');
    expect(modal.classList.contains('hidden')).toBe(true);
  });
});

describe('Tier 8: Party Collaborative Shared Queue', () => {
  let app;

  beforeEach(async () => {
    app = new SonoraApp();
    await app.init();
    app.party.isHost = true;
    app.party.roomCode = 'PRTY88';
    app.party.displayName = 'DJ Host';
    app.party.sharedQueue = [];
  });

  afterEach(() => {
    if (app && app.party) {
      app.party.leaveRoom();
    }
  });

  it('addTrackToQueue appends track with attribution and unique queueItemId', () => {
    const track = { id: 'tr_collab_1', title: 'Starlight', artist: 'Muse', durationSeconds: 240 };
    const ok = app.party.addTrackToQueue(track);
    expect(ok).not.toBe(false);

    expect(app.party.sharedQueue.length).toBe(1);
    const item = app.party.sharedQueue[0];
    expect(item.track.title).toBe('Starlight');
    expect(item.addedByName).toBe('DJ Host');
    expect(item.queueItemId).toBeDefined();
    expect(typeof item.queueItemId).toBe('string');
  });

  it('_renderPartySharedQueue renders DOM rows with attribution badge and duration', () => {
    const queue = [
      {
        queueItemId: 'q_test_1',
        track: { id: 't1', title: 'Luce', artist: 'Elisa', durationSeconds: 215, coverUrl: 'luce.jpg' },
        addedByName: 'Chiara',
        addedBy: 'usr_chiara'
      }
    ];

    app.party.roomCode = 'PRTY88';
    app.party.sharedQueue = queue;
    app._renderPartyView();

    const countEl = document.getElementById('party-queue-count');
    expect(countEl.textContent).toBe('1 brani');

    const qContainer = document.getElementById('party-shared-queue-container');
    expect(qContainer.innerHTML.includes('Luce')).toBe(true);
    expect(qContainer.innerHTML.includes('Elisa')).toBe(true);
    expect(qContainer.innerHTML.includes('Aggiunto da Chiara')).toBe(true);
  });

  it('removePartyQueueTrack removes item from collaborative queue', () => {
    app.party.sharedQueue = [
      { queueItemId: 'q_keep', track: { id: 'tk_keep', title: 'Keep' } },
      { queueItemId: 'q_remove', track: { id: 'tk_remove', title: 'Remove' } }
    ];

    app.removePartyQueueTrack('q_remove');

    expect(app.party.sharedQueue.length).toBe(1);
    expect(app.party.sharedQueue[0].queueItemId).toBe('q_keep');
  });

  it('movePartyQueueTrack reorders tracks accurately in collaborative queue', () => {
    app.party.sharedQueue = [
      { queueItemId: 'q_first', track: { id: 't1', title: 'Track 1' } },
      { queueItemId: 'q_second', track: { id: 't2', title: 'Track 2' } }
    ];

    app.movePartyQueueTrack(0, 1);

    expect(app.party.sharedQueue[0].queueItemId).toBe('q_second');
    expect(app.party.sharedQueue[1].queueItemId).toBe('q_first');
  });

  it('promptAddCurrentTrackToParty adds currently playing track to the shared queue', () => {
    app.currentTrack = { id: 'tr_playing', title: 'Live Now', artist: 'Artist X' };
    app.promptAddCurrentTrackToParty();

    expect(app.party.sharedQueue.length).toBe(1);
    expect(app.party.sharedQueue[0].track.title).toBe('Live Now');
  });

  it('playPartyQueueTrack plays the selected collaborative queue item', async () => {
    let playedTrack = null;
    app.playTrack = async (t) => { playedTrack = t; };

    app.party.sharedQueue = [
      { queueItemId: 'q_target', track: { id: 'tr_target', title: 'Target Track' } }
    ];

    app.playPartyQueueTrack('q_target');
    expect(playedTrack).toBeDefined();
    expect(playedTrack.id).toBe('tr_target');
  });
});

describe('Tier 8: Sonora Wrapped Parity (ListeningStatsScreen)', () => {
  let app;

  beforeEach(async () => {
    app = new SonoraApp();
    await app.init();
    if (app.db && app.db.clearRecentlyPlayed) {
      await app.db.clearRecentlyPlayed();
    }
  });

  afterEach(() => {
    if (app && app.audio) {
      app.audio.stop();
    }
  });

  it('renders empty state card when no qualified listens exist', async () => {
    await app.renderWrappedView(7);

    const container = document.getElementById('view-wrapped');
    expect(container).toBeDefined();
    expect(container.innerHTML.includes('Nessuna riproduzione qualificata ancora')).toBe(true);
    expect(container.innerHTML.includes('Ascolta un brano per almeno 30 secondi')).toBe(true);
  });

  it('records qualified listening event and renders Wrapped Hero Card #1 with Crown badge', async () => {
    const topTrack = {
      id: 'top_hero_1',
      title: 'Bohemian Rhapsody',
      artist: 'Queen',
      durationSeconds: 354,
      coverUrl: 'queen.jpg'
    };

    // Record qualified listen
    await app.db.recordListeningEvent(topTrack, 354, true);

    await app.renderWrappedView(7);

    const container = document.getElementById('view-wrapped');
    expect(container).toBeDefined();
    expect(container.innerHTML.includes('wrapped-hero-card')).toBe(true);
    expect(container.innerHTML.includes('BRANO #1 PIÙ ASCOLTATO')).toBe(true);
    expect(container.innerHTML.includes('Bohemian Rhapsody')).toBe(true);
    expect(container.innerHTML.includes('Queen')).toBe(true);
    expect(container.innerHTML.includes('Riproduci Brano #1')).toBe(true);
  });

  it('renders Top 10 tracks chart with ranking and play capability', async () => {
    const track = {
      id: 'top_chart_1',
      title: 'Clocks',
      artist: 'Coldplay',
      durationSeconds: 307
    };
    await app.db.recordListeningEvent(track, 307, true);

    await app.renderWrappedView(7);

    const container = document.getElementById('view-wrapped');
    expect(container.innerHTML.includes('La tua Top 10')).toBe(true);
    expect(container.innerHTML.includes('Clocks')).toBe(true);
    expect(container.innerHTML.includes('Coldplay')).toBe(true);
    expect(container.innerHTML.includes('#1')).toBe(true);
  });

  it('playTopTrack initiates playback of requested top track', async () => {
    const track = {
      id: 'top_play_target',
      title: 'Fix You',
      artist: 'Coldplay',
      durationSeconds: 295
    };
    await app.db.recordListeningEvent(track, 295, true);

    let playedTrack = null;
    app.playTrack = async (t) => { playedTrack = t; };

    await app.playTopTrack('top_play_target');

    expect(playedTrack).toBeDefined();
    expect(playedTrack.id).toBe('top_play_target');
  });
});
})(typeof window !== 'undefined' ? window : global);
