/**
 * Sonora Web Player — Tier 4 YouTube IFrame Audio Engine Test Suite
 * File: website/tests/tier4_youtube_engine.test.js
 * Verifies the Zero-Raspberry YouTube IFrame dual-engine playback, volume, seeking,
 * timeupdate polling, track end handling, and harmonic visualizer synthesis.
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach, afterEach } = global.TestFramework || require('./test_framework.js');
  const { AudioEngine } = global.SonoraLoader || require('./loader.js');

  describe('Tier 4: Zero-Raspberry YouTube IFrame Engine', () => {
  let audio;

  beforeEach(() => {
    audio = new AudioEngine();
    audio.init();
  });

  afterEach(() => {
    if (audio) {
      audio.stop();
      audio.activeEngine = 'html5';
    }
  });

  it('initializes YouTube IFrame player container and binds YT mock', () => {
    expect(audio).toBeDefined();
    audio.initYouTubePlayer();
    expect(audio.ytPlayer).toBeDefined();
    expect(audio.ytPlayerReady).toBe(true);
  });

  it('switches to activeEngine "youtube" when videoId is passed to playTrack', async () => {
    const track = {
      id: 'dz_12345',
      title: 'Test Song',
      artist: 'Test Artist',
      durationSeconds: 180,
      videoId: 'dQw4w9WgXcQ'
    };

    await audio.playTrack(track, null, {}, 'dQw4w9WgXcQ');

    expect(audio.activeEngine).toBe('youtube');
    expect(audio.currentTrack.id).toBe('dz_12345');
    expect(audio.ytPlayer.videoId).toBe('dQw4w9WgXcQ');
    expect(audio.ytPlayer.getPlayerState()).toBe(1); // PLAYING
  });

  it('routes pause(), resume(), stop(), and seek() to ytPlayer when activeEngine is "youtube"', async () => {
    const track = { id: 'dz_seek', title: 'Seek Test', artist: 'Artist', duration: 200, videoId: 'abc12345678' };
    await audio.playTrack(track, null, {}, 'abc12345678');

    audio.pause();
    expect(audio.ytPlayer.getPlayerState()).toBe(2); // PAUSED

    await audio.resume();
    expect(audio.ytPlayer.getPlayerState()).toBe(1); // PLAYING

    audio.seek(45);
    expect(audio.ytPlayer.getCurrentTime()).toBe(45);

    audio.setMasterVolume(0.65);
    expect(audio.ytPlayer.getVolume()).toBe(65);

    audio.stop();
    expect(audio.ytPlayer.getPlayerState()).toBe(0); // ENDED
    expect(audio.ytPlayer.getCurrentTime()).toBe(0);
  });

  it('triggers onTimeUpdate during YouTube playback polling', async () => {
    const track = { id: 'dz_time', title: 'Time Test', artist: 'Artist', duration: 210, videoId: 'time1234567' };
    let timeUpdateReceived = false;
    let receivedCur = 0;
    let receivedDur = 0;

    audio.onTimeUpdate = (cur, dur) => {
      timeUpdateReceived = true;
      receivedCur = cur;
      receivedDur = dur;
    };

    await audio.playTrack(track, null, {}, 'time1234567');
    audio.seek(15);

    await new Promise((resolve) => setTimeout(resolve, 120));

    expect(timeUpdateReceived).toBe(true);
    expect(receivedCur).toBe(15);
    expect(receivedDur).toBe(210);
  });

  it('triggers onTrackEnded when YouTube player state transitions to ENDED', async () => {
    const track = { id: 'dz_end', title: 'End Test', artist: 'Artist', duration: 100, videoId: 'end12345678' };
    let trackEndedCalled = false;
    let endedTrack = null;

    audio.onTrackEnded = (t) => {
      trackEndedCalled = true;
      endedTrack = t;
    };

    await audio.playTrack(track, null, {}, 'end12345678');
    expect(trackEndedCalled).toBe(false);

    // Simulate YouTube player reaching ENDED state (0)
    audio._handleYouTubeStateChange(0);

    expect(trackEndedCalled).toBe(true);
    expect(endedTrack.id).toBe('dz_end');
  });

  it('falls back seamlessly to HTML5 engine when videoId is absent', async () => {
    const track = {
      id: 'dz_local',
      title: 'Local MP3',
      artist: 'Local Artist',
      streamUrl: 'https://example.com/audio.mp3'
    };

    await audio.playTrack(track, 'https://example.com/audio.mp3');

    expect(audio.activeEngine).toBe('html5');
    expect(audio.audioElement.src).toBe('https://example.com/audio.mp3');
  });

  it('prioritizes HTML5 engine and applies LUFS normalization when full stream is available even if videoId is passed', async () => {
    const track = {
      id: 'dz_full',
      title: 'Full Track',
      artist: 'Artist',
      duration: 240,
      videoId: 'yt_full12345'
    };
    const metadata = { loudness_lufs: -14.0, true_peak_dbtp: -1.0 };

    await audio.playTrack(track, 'https://backend/api/audio/stream.mp4', metadata, 'yt_full12345');

    expect(audio.activeEngine).toBe('html5');
    expect(audio.audioElement.crossOrigin).toBe('anonymous');
    expect(audio.audioElement.src).toBe('https://backend/api/audio/stream.mp4');
    expect(audio.loudnessGain.gain.value).toBeCloseTo(0.7943, 0.05);
  });

  it('routes to YouTube engine if streamUrl is a Deezer 30s preview and videoId is available', async () => {
    const track = {
      id: 'dz_preview',
      title: 'Preview Track',
      artist: 'Artist',
      duration: 200,
      videoId: 'yt_fullvideo'
    };

    await audio.playTrack(track, 'https://cdns-preview-d.dzcdn.net/stream/preview.mp3', {}, 'yt_fullvideo');

    expect(audio.activeEngine).toBe('youtube');
    expect(audio.ytPlayer.videoId).toBe('yt_fullvideo');
  });

  it('fails over transparently to YouTube IFrame on a hard HTML5 error (404)', async () => {
    const track = {
      id: 'dz_failover',
      title: 'Failover Track',
      artist: 'Artist',
      duration: 180,
      videoId: 'yt_backup123'
    };

    await audio.playTrack(track, 'https://backend/api/audio/expired.mp4', {}, 'yt_backup123');
    expect(audio.activeEngine).toBe('html5');

    audio.audioElement.currentTime = 32;
    // 404 = hard fail -> failover immediato e sincrono
    audio.audioElement.onerror(new Error('Network 404 Not Found'));

    expect(audio.activeEngine).toBe('youtube');
    expect(audio.ytPlayer.videoId).toBe('yt_backup123');
  });

  it('attempts HMAC renewal on 403 only once, then fails over to YouTube', async () => {
    const track = {
      id: 'dz_403',
      title: 'Forbidden Track',
      artist: 'Artist',
      duration: 180,
      videoId: 'yt_backup403'
    };

    await audio.playTrack(track, 'https://backend/api/audio/forbidden.mp4', {}, 'yt_backup403');
    expect(audio.activeEngine).toBe('html5');

    // Cap raggiunto: il secondo 403 non ritenta il rinnovo -> failover immediato
    audio._hmac403RenewAttempts = 1;
    audio.audioElement.onerror(new Error('Network 403 Forbidden'));

    expect(audio.activeEngine).toBe('youtube');
    expect(audio.ytPlayer.videoId).toBe('yt_backup403');
  });
});
})(typeof window !== 'undefined' ? window : global);
