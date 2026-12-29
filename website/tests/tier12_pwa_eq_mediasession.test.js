/**
 * Sonora Web Player — Tier 12 Test Suite
 * File: website/tests/tier12_pwa_eq_mediasession.test.js
 *
 * Validates:
 *   - Blocco C1: PWA Manifest & Service Worker v6 (offline fallback, Range/WS bypass)
 *   - Blocco C3: Hardware 5-Band Equalizer DSP, localStorage persistence, Retina DPR Spline Canvas, modal UI
 *   - Blocco C4: MediaSession API (playbackState, seekforward/seekbackward/stop, HD multi-size artwork, sanitization)
 */

const fs = require('fs');
const path = require('path');
const { describe, it, expect, beforeEach } = require('./test_framework');

// Require mock environment
const { setupMockEnvironment } = require('./mock_env');

describe('Tier 12: PWA Manifest & Service Worker v6 (Blocco C1)', () => {
  it('manifest.json conforms to modern PWA specifications with maskable icons', () => {
    const manifestPath = path.resolve(__dirname, '../manifest.json');
    expect(fs.existsSync(manifestPath)).toBe(true);

    const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
    expect(manifest.id).toBe('com.sonora.webplayer');
    expect(manifest.start_url).toBe('./player.html');
    expect(manifest.scope).toBe('./');
    expect(manifest.display).toBe('standalone');
    expect(manifest.orientation).toBe('any');
    expect(Array.isArray(manifest.icons)).toBe(true);
    expect(manifest.icons.length).toBeGreaterThanOrEqual(2);

    const icon192 = manifest.icons.find((i) => i.sizes === '192x192');
    const icon512 = manifest.icons.find((i) => i.sizes === '512x512');
    expect(icon192).toBeDefined();
    expect(icon192.purpose).toBe('any maskable');
    expect(icon512).toBeDefined();
    expect(icon512.purpose).toBe('any maskable');
  });

  it('sw.js declares cache version and precaches complete app shell', () => {
    const swPath = path.resolve(__dirname, '../sw.js');
    expect(fs.existsSync(swPath)).toBe(true);

    const swContent = fs.readFileSync(swPath, 'utf8');
    expect(/CACHE_NAME\s*=\s*'sonora-web-v\d+'/.test(swContent)).toBe(true);
    // Precache versionata (chiavi con query ?v=): verifichiamo i path di base.
    expect(swContent.includes('player.html')).toBe(true);
    expect(swContent.includes('player.css')).toBe(true);
    expect(swContent.includes('manifest.json')).toBe(true);
    expect(swContent.includes('logo.png')).toBe(true);
    expect(swContent.includes('js/audio.js')).toBe(true);
    expect(swContent.includes('js/db.js')).toBe(true);
    expect(swContent.includes('js/api.js')).toBe(true);
  });

  it('sw.js strictly isolates Range requests, WebSockets, and audio streams (Directive #4)', () => {
    const swPath = path.resolve(__dirname, '../sw.js');
    const swContent = fs.readFileSync(swPath, 'utf8');

    // Must check url.protocol === 'ws:' and headers.has('range') and bypass immediately
    expect(swContent.includes("url.protocol === 'ws:'")).toBe(true);
    expect(swContent.includes("url.protocol === 'wss:'")).toBe(true);
    expect(swContent.includes("event.request.headers.has('range')")).toBe(true);
    expect(swContent.includes("url.pathname.includes('/api/audio')")).toBe(true);
    expect(swContent.includes("url.pathname.includes('/api/party/ws')")).toBe(true);
  });

  it('sw.js includes fallback to cached player.html on offline navigation', () => {
    const swPath = path.resolve(__dirname, '../sw.js');
    const swContent = fs.readFileSync(swPath, 'utf8');

    expect(swContent.includes("event.request.mode === 'navigate'")).toBe(true);
    expect(swContent.includes("caches.match('./player.html')")).toBe(true);
  });
});

describe('Tier 12: Hardware 5-Band Equalizer DSP & Persistence (Blocco C3)', () => {
  let env;

  beforeEach(() => {
    env = setupMockEnvironment();
    // Clear localStorage
    global.localStorage.clear();
  });

  it('AudioEngine loads persisted EQ settings from localStorage on initialization', () => {
    const savedSettings = {
      gains: [4, 2, -1, 3, 5],
      bass: 75,
      virt: 50,
      preset: 'Custom'
    };
    global.localStorage.setItem('sonora_eq_settings', JSON.stringify(savedSettings));

    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    expect(audio.eqGains).toEqual([4, 2, -1, 3, 5]);
    expect(audio.bassStrength).toBe(75);
    expect(audio.virtualizerStrength).toBe(50);
    expect(audio.currentPreset).toBe('Custom');
  });

  it('setEqGain clamps gain to [-12, +12] dB and persists to localStorage', () => {
    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    audio.setEqGain(0, 18); // Clamped to +12
    audio.setEqGain(1, -20); // Clamped to -12
    audio.setEqGain(2, 3.5);

    expect(audio.eqGains[0]).toBe(12);
    expect(audio.eqGains[1]).toBe(-12);
    expect(audio.eqGains[2]).toBe(3.5);
    expect(audio.currentPreset).toBe('Custom');

    const raw = global.localStorage.getItem('sonora_eq_settings');
    expect(raw).toBeDefined();
    const parsed = JSON.parse(raw);
    expect(parsed.gains[0]).toBe(12);
    expect(parsed.gains[1]).toBe(-12);
    expect(parsed.gains[2]).toBe(3.5);
    expect(parsed.preset).toBe('Custom');
  });

  it('setEqPreset applies hardware preset gains, bass, virtualizer, and persists', () => {
    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    audio.setEqPreset('Bass Boost');
    expect(audio.currentPreset).toBe('Bass Boost');
    expect(audio.eqGains).toEqual([7, 5, 1, 2, 4]);
    expect(audio.bassStrength).toBe(85);
    expect(audio.virtualizerStrength).toBe(30);

    const parsed = JSON.parse(global.localStorage.getItem('sonora_eq_settings'));
    expect(parsed.preset).toBe('Bass Boost');
    expect(parsed.gains).toEqual([7, 5, 1, 2, 4]);
    expect(parsed.bass).toBe(85);
    expect(parsed.virt).toBe(30);
  });

  it('resetToFlat resets all 5 bands to 0 dB, bass to 0%, virtualizer to 0%, and preset to Flat', () => {
    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    audio.setEqPreset('Rock');
    expect(audio.currentPreset).toBe('Rock');

    audio.resetToFlat();
    expect(audio.currentPreset).toBe('Flat');
    expect(audio.eqGains).toEqual([0, 0, 0, 0, 0]);
    expect(audio.bassStrength).toBe(0);
    expect(audio.virtualizerStrength).toBe(0);

    const parsed = JSON.parse(global.localStorage.getItem('sonora_eq_settings'));
    expect(parsed.preset).toBe('Flat');
    expect(parsed.gains).toEqual([0, 0, 0, 0, 0]);
    expect(parsed.bass).toBe(0);
    expect(parsed.virt).toBe(0);
  });

  it('renderSplineCanvas implements Retina DPR scaling (Directive #2)', () => {
    global.window.devicePixelRatio = 2;

    const mockCtx = {
      save: () => { mockCtx._saved = true; },
      restore: () => { mockCtx._restored = true; },
      scale: (x, y) => { mockCtx._scaleX = x; mockCtx._scaleY = y; },
      clearRect: () => {},
      beginPath: () => {},
      moveTo: () => {},
      lineTo: () => {},
      stroke: () => {},
      closePath: () => {},
      bezierCurveTo: () => {},
      arc: () => {},
      fill: () => {},
      setLineDash: () => {},
      createLinearGradient: () => ({ addColorStop: () => {} })
    };

    const mockCanvas = {
      width: 500,
      height: 144,
      style: {},
      getBoundingClientRect: () => ({ width: 500, height: 144 }),
      getContext: (type) => (type === '2d' ? mockCtx : null)
    };

    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    audio.renderSplineCanvas(mockCanvas);

    // Canvas resolution scaled for 2x DPR
    expect(mockCanvas.width).toBe(1000);
    expect(mockCanvas.height).toBe(288);
    // CSS dimensions preserved
    expect(mockCanvas.style.width).toBe('500px');
    expect(mockCanvas.style.height).toBe('144px');
    // Context scale applied
    expect(mockCtx._scaleX).toBe(2);
    expect(mockCtx._scaleY).toBe(2);
    expect(mockCtx._saved).toBe(true);
    expect(mockCtx._restored).toBe(true);
  });
});

describe('Tier 12: MediaSession API Deep Integration (Blocco C4)', () => {
  beforeEach(() => {
    setupMockEnvironment();
  });

  it('setMediaSessionPlaybackState updates navigator.mediaSession.playbackState', () => {
    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    audio.setMediaSessionPlaybackState('playing');
    expect(global.navigator.mediaSession.playbackState).toBe('playing');

    audio.setMediaSessionPlaybackState('paused');
    expect(global.navigator.mediaSession.playbackState).toBe('paused');

    audio.setMediaSessionPlaybackState('none');
    expect(global.navigator.mediaSession.playbackState).toBe('none');
  });

  it('setupMediaSession registers seekforward, seekbackward, and stop handlers', () => {
    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    let forwardTriggered = false;
    let backwardTriggered = false;
    let stopTriggered = false;

    audio.setupMediaSession({
      seekforward: () => { forwardTriggered = true; },
      seekbackward: () => { backwardTriggered = true; },
      stop: () => { stopTriggered = true; }
    });

    const ms = global.navigator.mediaSession;
    expect(ms.actionHandlers.has('seekforward')).toBe(true);
    expect(ms.actionHandlers.has('seekbackward')).toBe(true);
    expect(ms.actionHandlers.has('stop')).toBe(true);

    ms.actionHandlers.get('seekforward')({ seekOffset: 15 });
    expect(forwardTriggered).toBe(true);

    ms.actionHandlers.get('seekbackward')({ seekOffset: 15 });
    expect(backwardTriggered).toBe(true);

    ms.actionHandlers.get('stop')();
    expect(stopTriggered).toBe(true);
  });

  it('updateMediaSessionMetadata resolves absolute URLs and generates multi-size artwork', () => {
    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    audio.updateMediaSessionMetadata({
      title: 'Blinding Lights',
      artist: 'The Weeknd',
      album: 'After Hours',
      coverUrl: 'https://e-cdns-images.dzcdn.net/images/cover/12345/250x250-000000-80-0-0.jpg'
    });

    const meta = global.navigator.mediaSession.metadata;
    expect(meta).toBeDefined();
    expect(meta.title).toBe('Blinding Lights');
    expect(meta.artist).toBe('The Weeknd');
    expect(meta.album).toBe('After Hours');
    expect(Array.isArray(meta.artwork)).toBe(true);
    expect(meta.artwork.length).toBe(6);

    const art512 = meta.artwork.find((a) => a.sizes === '512x512');
    expect(art512).toBeDefined();
    expect(art512.src.includes('512x512-')).toBe(true);
  });

  it('updateMediaSessionPosition strictly sanitizes duration and position (Directive #3)', () => {
    const { AudioEngine } = require('../js/audio.js');
    const audio = new AudioEngine();

    // 1. Position exceeding duration must be clamped to duration
    audio.updateMediaSessionPosition(350, 200);
    let posState = global.navigator.mediaSession.positionState;
    expect(posState.duration).toBe(200);
    expect(posState.position).toBe(200); // Clamped to duration

    // 2. Negative position must be clamped to 0
    audio.updateMediaSessionPosition(-10, 200);
    posState = global.navigator.mediaSession.positionState;
    expect(posState.position).toBe(0);

    // 3. NaN, undefined, or zero duration must not throw and must not call setPositionState
    global.navigator.mediaSession.positionState = null;
    audio.updateMediaSessionPosition(10, NaN);
    expect(global.navigator.mediaSession.positionState).toBeNull();

    audio.updateMediaSessionPosition(10, 0);
    expect(global.navigator.mediaSession.positionState).toBeNull();
  });
});

describe('Tier 12: Equalizer Modal UI & Connectivity Toast (SonoraApp)', () => {
  let app;

  beforeEach(async () => {
    setupMockEnvironment();

    const eqOverlay = document.getElementById('equalizer-modal-overlay');
    eqOverlay.classList.add('hidden');

    const presetSelect = document.getElementById('eq-modal-preset-select');
    const bandsContainer = document.getElementById('eq-modal-bands-container');
    const bassSlider = document.getElementById('eq-modal-bass-slider');
    const bassVal = document.getElementById('eq-modal-bass-val');
    const virtSlider = document.getElementById('eq-modal-virt-slider');
    const virtVal = document.getElementById('eq-modal-virt-val');

    const splineCanvas = document.getElementById('eq-modal-spline-canvas');
    splineCanvas.width = 500;
    splineCanvas.height = 144;
    splineCanvas.getContext = () => ({
      save: () => {},
      restore: () => {},
      scale: () => {},
      clearRect: () => {},
      beginPath: () => {},
      moveTo: () => {},
      lineTo: () => {},
      stroke: () => {},
      closePath: () => {},
      bezierCurveTo: () => {},
      arc: () => {},
      fill: () => {},
      setLineDash: () => {},
      createLinearGradient: () => ({ addColorStop: () => {} })
    });

    const toast = document.getElementById('offline-toast-notification');
    toast.classList.add('hidden');
    const toastText = document.getElementById('offline-toast-text');

    const { SonoraApp } = require('../js/app.js');
    app = new SonoraApp();
    await app.init();
  });

  it('toggleEqualizerModal opens overlay and populates preset options and 5 band sliders', () => {
    const modal = document.getElementById('equalizer-modal-overlay');
    expect(modal.classList.contains('hidden')).toBe(true);

    app.toggleEqualizerModal(true);
    expect(modal.classList.contains('hidden')).toBe(false);

    const presetSelect = document.getElementById('eq-modal-preset-select');
    expect(presetSelect.innerHTML.includes('<option value="Bass Boost"')).toBe(true);
    expect(presetSelect.innerHTML.includes('<option value="Flat"')).toBe(true);

    const bandsContainer = document.getElementById('eq-modal-bands-container');
    expect(bandsContainer.innerHTML.includes('eq-modal-slider-0')).toBe(true);
    expect(bandsContainer.innerHTML.includes('eq-modal-slider-4')).toBe(true);
    expect(bandsContainer.innerHTML.includes('60Hz')).toBe(true);
    expect(bandsContainer.innerHTML.includes('14kHz')).toBe(true);

    app.closeEqualizerModal();
    expect(modal.classList.contains('hidden')).toBe(true);
  });

  it('resetEqualizerToFlat resets audio DSP and synchronizes modal UI', () => {
    app.audio.setEqPreset('Bass Boost');
    expect(app.audio.currentPreset).toBe('Bass Boost');

    app.toggleEqualizerModal(true);
    app.resetEqualizerToFlat();

    expect(app.audio.currentPreset).toBe('Flat');
    expect(app.audio.eqGains).toEqual([0, 0, 0, 0, 0]);
    expect(app.audio.bassStrength).toBe(0);
    expect(app.audio.virtualizerStrength).toBe(0);

    const presetSelect = document.getElementById('eq-modal-preset-select');
    expect(presetSelect.value).toBe('Flat');
    const bassVal = document.getElementById('eq-modal-bass-val');
    expect(bassVal.textContent).toBe('0%');
    const virtVal = document.getElementById('eq-modal-virt-val');
    expect(virtVal.textContent).toBe('0%');
  });

  it('showConnectivityToast displays toast with appropriate online/offline messaging', () => {
    const toast = document.getElementById('offline-toast-notification');
    const toastText = document.getElementById('offline-toast-text');

    app.showConnectivityToast(false);
    expect(toast.classList.contains('hidden')).toBe(false);
    expect(toastText.textContent.includes('Offline')).toBe(true);

    app.showConnectivityToast(true);
    expect(toast.classList.contains('hidden')).toBe(false);
    expect(toastText.textContent.includes('Online')).toBe(true);
  });
});
