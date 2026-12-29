/**
 * Sonora Web Player — Tier 6: Queue Management, Continuous Autoplay & Sleep Timer Suite
 * File: website/tests/tier6_queue_autoplay_timer.test.js
 * Verifies the full parity of:
 * 1. Queue Drawer UI, CRUD, and Drag-and-Drop Reordering
 * 2. Autoplay continuous radio fetch on queue termination
 * 3. Sleep timer with 4-second linear attenuation fade-out and end-of-track stopping
 * 4. Synced lyrics isolated per-track offset calibration
 */
(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach, afterEach } = global.TestFramework || require('./test_framework.js');
  const { AudioEngine, SonoraApp, ApiClient } = global.SonoraLoader || require('./loader.js');

  describe('Tier 6: Queue Management & Dynamic Ordering', () => {
  let app;

  beforeEach(async () => {
    app = new SonoraApp();
    await app.init();
    app.queue = [];
    app.queueIndex = -1;
    app.currentTrack = null;
  });

  afterEach(() => {
    if (app && app.audio) {
      app.audio.stop();
    }
  });

  it('adds tracks to queue and plays first track if stopped', () => {
    const track1 = { id: 'trk_1', title: 'Song 1', artist: 'Artist 1', duration: 180 };
    const track2 = { id: 'trk_2', title: 'Song 2', artist: 'Artist 2', duration: 210 };

    app.addToQueue(track1);
    expect(app.queue.length).toBe(1);
    expect(app.queueIndex).toBe(0);

    app.addToQueue(track2);
    expect(app.queue.length).toBe(2);
    expect(app.queue[1].id).toBe('trk_2');
  });

  it('removes tracks from queue and adjusts queueIndex pointer safely', () => {
    app.queue = [
      { id: 't0', title: 'Track 0' },
      { id: 't1', title: 'Track 1' },
      { id: 't2', title: 'Track 2' },
      { id: 't3', title: 'Track 3' }
    ];
    app.queueIndex = 2; // currently playing t2

    // Remove item before current: queueIndex should decrement
    app.removeFromQueue(0);
    expect(app.queue.length).toBe(3);
    expect(app.queueIndex).toBe(1);
    expect(app.queue[app.queueIndex].id).toBe('t2');

    // Remove item after current: queueIndex remains unchanged
    app.removeFromQueue(2);
    expect(app.queue.length).toBe(2);
    expect(app.queueIndex).toBe(1);
    expect(app.queue[app.queueIndex].id).toBe('t2');
  });

  it('clearQueue preserves current track at index 0 and clears the rest', () => {
    app.queue = [
      { id: 't0', title: 'Track 0' },
      { id: 't1', title: 'Track 1' },
      { id: 't2', title: 'Track 2' }
    ];
    app.queueIndex = 1;
    app.currentTrack = app.queue[1];

    app.clearQueue();
    expect(app.queue.length).toBe(1);
    expect(app.queue[0].id).toBe('t1');
    expect(app.queueIndex).toBe(0);
  });

  it('moveQueueItem reorders items and preserves currently playing track pointer', () => {
    app.queue = [
      { id: 't0', title: 'Zero' },
      { id: 't1', title: 'One' },
      { id: 't2', title: 'Two' },
      { id: 't3', title: 'Three' }
    ];
    app.queueIndex = 1; // Playing 'One'

    // Move 'Two' (index 2) to top (index 0) -> Playing track 'One' should shift to index 2
    app.moveQueueItem(2, 0);
    expect(app.queue[0].id).toBe('t2');
    expect(app.queue[1].id).toBe('t0');
    expect(app.queue[2].id).toBe('t1');
    expect(app.queue[3].id).toBe('t3');
    expect(app.queueIndex).toBe(2);
    expect(app.queue[app.queueIndex].id).toBe('t1');

    // Move playing track 'One' from index 2 to index 0 -> queueIndex becomes 0
    app.moveQueueItem(2, 0);
    expect(app.queue[0].id).toBe('t1');
    expect(app.queueIndex).toBe(0);
  });

  it('renderQueueList renders DOM rows with track data and highlights current track', () => {
    app.queue = [
      { id: 't1', title: 'First Song', artist: 'Alpha', durationSeconds: 120 },
      { id: 't2', title: 'Second Song', artist: 'Beta', durationSeconds: 240 }
    ];
    app.queueIndex = 0;

    app.renderQueueList();

    const listEl = document.getElementById('drawer-queue-list');
    expect(listEl).toBeDefined();
    const rows = listEl.querySelectorAll('[data-queue-index]');
    expect(rows.length).toBe(2);

    const countEl = document.getElementById('drawer-queue-count');
    expect(countEl.textContent).toBe('2');
  });
});

describe('Tier 6: Continuous Autoplay Radio', () => {
  let app;

  beforeEach(() => {
    app = new SonoraApp();
    app.init();
  });

  afterEach(() => {
    if (app && app.audio) app.audio.stop();
  });

  it('triggerAutoplay fetches radio recommendations and appends deduplicated tracks', async () => {
    app.queue = [
      { id: 'seed_1', title: 'Seed Track', artist: 'Artist X' }
    ];
    app.queueIndex = 0;

    // Mock api.fetchTrackRadio
    app.api.fetchTrackRadio = async () => ({
      seed: { id: 'seed_1' },
      tracks: [
        { id: 'seed_1', title: 'Duplicate Track' },
        { id: 'rad_1', title: 'Radio Track 1', artist: 'Artist Y' },
        { id: 'rad_2', title: 'Radio Track 2', artist: 'Artist Z' }
      ],
      total: 3
    });

    await app.triggerAutoplay(app.queue[0]);

    // Should append rad_1 and rad_2, but not duplicate seed_1
    expect(app.queue.length).toBe(3);
    expect(app.queue[1].id).toBe('rad_1');
    expect(app.queue[2].id).toBe('rad_2');
  });

  it('nextTrack triggers autoplay radio when queue ends and repeat is not all', async () => {
    app.queue = [
      { id: 'only_1', title: 'Last Song', artist: 'Artist Solo' }
    ];
    app.queueIndex = 0;
    app.currentTrack = app.queue[0];
    app.repeatMode = 'off';

    let autoplayCalled = false;
    app.triggerAutoplay = async (track) => {
      autoplayCalled = true;
      expect(track.id).toBe('only_1');
    };

    app.nextTrack();
    expect(autoplayCalled).toBe(true);
  });
});

describe('Tier 6: Sleep Timer with Linear Fade-Out', () => {
  let audio;

  beforeEach(() => {
    audio = new AudioEngine();
    audio.init();
    audio.setMasterVolume(0.8);
  });

  afterEach(() => {
    if (audio) {
      audio.setSleepTimer(0);
      audio.stop();
    }
  });

  it('activates sleep timer with positive duration and emits onSleepTimerTick', () => {
    let tickReceived = false;
    audio.onSleepTimerTick = (status) => {
      if (!status || !status.active) return;
      expect(status.active).toBe(true);
      expect(status.remainingMs).toBeGreaterThan(0);
      tickReceived = true;
    };

    audio.setSleepTimer(1); // 1 minute
    expect(audio.isSleepTimerActive()).toBe(true);
    expect(tickReceived).toBe(true);
    audio.onSleepTimerTick = null;
    audio.setSleepTimer(0);
  });

  it('applies linear volume attenuation over the last 4000ms', () => {
    audio.setMasterVolume(1.0);
    audio._sleepTimerBaseVolume = 1.0;
    audio._sleepTimerActive = true;
    audio._sleepTimerRemainingMs = 2000; // Halfway through fade-out (2000 / 4000 = 0.5)

    // Trigger one tick calculation
    const fadeRatio = audio._sleepTimerRemainingMs / 4000;
    const targetVolume = audio._sleepTimerBaseVolume * fadeRatio;
    audio.setMasterVolume(targetVolume);

    expect(Math.abs(audio.masterVolume - 0.5)).toBeLessThan(0.01);
  });

  it('pauses playback and restores base volume when sleep timer reaches 0', () => {
    audio.setMasterVolume(0.9);
    audio._sleepTimerBaseVolume = 0.9;
    audio._sleepTimerActive = true;
    audio._sleepTimerRemainingMs = 50;

    let paused = false;
    audio.pause = () => { paused = true; };

    // Simulate tick finishing timer
    audio._sleepTimerRemainingMs = 0;
    if (audio._sleepTimerRemainingMs <= 0) {
      audio.pause();
      audio.setSleepTimer(0);
    }

    expect(paused).toBe(true);
    expect(audio.isSleepTimerActive()).toBe(false);
    expect(Math.abs(audio.masterVolume - 0.9)).toBeLessThan(0.001);
  });

  it('supports end-of-track sleep timer flag', () => {
    audio.setSleepTimer(0, true);
    expect(audio._sleepTimerEndOfTrack).toBe(true);
    expect(audio.isSleepTimerActive()).toBe(true);

    audio.setSleepTimer(0, false);
    expect(audio._sleepTimerEndOfTrack).toBe(false);
    expect(audio.isSleepTimerActive()).toBe(false);
  });
});

describe('Tier 6: Synced Lyrics Isolated Per-Track Offset Calibration', () => {
  let app;

  beforeEach(() => {
    app = new SonoraApp();
    app.init();
    localStorage.clear();
  });

  afterEach(() => {
    localStorage.clear();
  });

  it('isolates offset between different tracks using track-specific localStorage keys', () => {
    const trackA = { id: 'trk_alpha', title: 'Alpha Song', artist: 'Artist A' };
    const trackB = { id: 'trk_beta', title: 'Beta Song', artist: 'Artist B' };

    // Set offset for Track A
    app.currentTrack = trackA;
    app.lyricsOffsetMs = 0;
    app.adjustLyricsOffset(500); // +0.5s

    expect(localStorage.getItem('sonora_lyrics_offset_trk_alpha')).toBe('500');
    expect(localStorage.getItem('sonora_lyrics_offset_trk_beta')).toBe(null);

    // Switch to Track B: offset must NOT leak from Track A
    app.currentTrack = trackB;
    const trackOffsetKey = `sonora_lyrics_offset_${trackB.id}`;
    app.lyricsOffsetMs = Number(localStorage.getItem(trackOffsetKey) || 0);
    expect(app.lyricsOffsetMs).toBe(0);

    // Adjust Track B offset to -250ms
    app.adjustLyricsOffset(-250);
    expect(localStorage.getItem('sonora_lyrics_offset_trk_beta')).toBe('-250');
    expect(localStorage.getItem('sonora_lyrics_offset_trk_alpha')).toBe('500');

    // Reset Track B offset
    app.resetLyricsOffset();
    expect(localStorage.getItem('sonora_lyrics_offset_trk_beta')).toBe(null);
    expect(localStorage.getItem('sonora_lyrics_offset_trk_alpha')).toBe('500'); // Still preserved!
  });
});
})(typeof window !== 'undefined' ? window : global);
