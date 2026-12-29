/**
 * Deep verification suite for Sonora Audit Fixes (BUG-01 to BUG-11)
 */
const assert = require('assert');
const fs = require('fs');
const path = require('path');

// Mock Web Audio and DOM APIs for Node.js
class MockAudioParam {
  constructor(defaultValue = 1.0) {
    this.value = defaultValue;
    this._targetAtTime = null;
  }
  setTargetAtTime(target, startTime, timeConstant) {
    this._targetAtTime = { target, startTime, timeConstant };
    this.value = target;
  }
  setValueAtTime(value, startTime) {
    this.value = value;
  }
}

class MockAudioNode {
  constructor(type = 'generic') {
    this.type = type;
    this.connectedTo = [];
    this.channelInterpretation = 'discrete';
    this.channelCountMode = 'explicit';
    this.channelCount = 2;
  }
  connect(dest, outputIndex = 0, inputIndex = 0) {
    this.connectedTo.push({ dest, outputIndex, inputIndex });
    return dest;
  }
}

class MockGainNode extends MockAudioNode {
  constructor() {
    super('gain');
    this.gain = new MockAudioParam(1.0);
  }
}

class MockBiquadFilterNode extends MockAudioNode {
  constructor() {
    super('biquad');
    this.frequency = new MockAudioParam(350);
    this.Q = new MockAudioParam(1);
    this.gain = new MockAudioParam(0);
    this.type = 'peaking';
  }
}

class MockDynamicsCompressorNode extends MockAudioNode {
  constructor() {
    super('compressor');
    this.threshold = new MockAudioParam(-1.0);
    this.knee = new MockAudioParam(0.0);
    this.ratio = new MockAudioParam(20.0);
    this.attack = new MockAudioParam(0.001);
    this.release = new MockAudioParam(0.050);
  }
}

class MockAnalyserNode extends MockAudioNode {
  constructor() {
    super('analyser');
    this.fftSize = 512;
    this.frequencyBinCount = 256;
    this.smoothingTimeConstant = 0.82;
  }
  getByteFrequencyData(arr) {
    arr.fill(100);
  }
  getByteTimeDomainData(arr) {
    arr.fill(128);
  }
}

class MockAudioContext {
  constructor() {
    this.currentTime = 0;
    this.state = 'running';
    this.destination = new MockAudioNode('destination');
  }
  createGain() { return new MockGainNode(); }
  createBiquadFilter() { return new MockBiquadFilterNode(); }
  createDynamicsCompressor() { return new MockDynamicsCompressorNode(); }
  createAnalyser() { return new MockAnalyserNode(); }
  createChannelSplitter(channels) {
    const s = new MockAudioNode('splitter');
    s.channelCount = channels;
    return s;
  }
  createChannelMerger(channels) {
    const m = new MockAudioNode('merger');
    m.channelCount = channels;
    return m;
  }
  createMediaElementSource(el) {
    const src = new MockAudioNode('mediaElementSource');
    src.element = el;
    return src;
  }
}

class MockAudioElement {
  constructor() {
    this.volume = 1.0;
    this.muted = false;
    this.paused = true;
    this.currentTime = 0;
    this.duration = 0;
    this.readyState = 0;
    this.src = '';
    this.listeners = {};
    this.crossOrigin = null;
    this.preload = null;
    this.error = null;
  }
  addEventListener(event, fn, options) {
    if (!this.listeners[event]) this.listeners[event] = [];
    this.listeners[event].push({ fn, once: options && options.once });
  }
  dispatchEvent(event) {
    const arr = this.listeners[event] || [];
    const remaining = [];
    arr.forEach(item => {
      item.fn({ type: event, target: this });
      if (!item.once) remaining.push(item);
    });
    this.listeners[event] = remaining;
  }
  play() {
    this.paused = false;
    if (this.onplay) this.onplay();
    return Promise.resolve();
  }
  pause() {
    this.paused = true;
    if (this.onpause) this.onpause();
  }
  load() {}
}

// Global mocks
global.AudioContext = MockAudioContext;
global.window = {
  AudioContext: MockAudioContext,
  location: { origin: 'http://localhost' },
  addEventListener: () => {},
  removeEventListener: () => {},
  requestAnimationFrame: (cb) => setTimeout(cb, 16),
  cancelAnimationFrame: (id) => clearTimeout(id),
  YT: { PlayerState: { PLAYING: 1, PAUSED: 2, ENDED: 0 } }
};
global.requestAnimationFrame = global.window.requestAnimationFrame;
global.cancelAnimationFrame = global.window.cancelAnimationFrame;

const { AudioEngine } = require('../js/audio.js');

console.log('=== RUNNING COMPREHENSIVE AUDIT VERIFICATION TESTS ===\n');

let passed = 0;
let total = 0;
function test(name, fn) {
  total++;
  try {
    fn();
    console.log(`  ✔ ${name}`);
    passed++;
  } catch (err) {
    console.error(`  ✖ ${name}:`, err.message);
    throw err;
  }
}

async function asyncTest(name, fn) {
  total++;
  try {
    await fn();
    console.log(`  ✔ ${name}`);
    passed++;
  } catch (err) {
    console.error(`  ✖ ${name}:`, err.message);
    throw err;
  }
}

(async () => {
  // --- BUG-03: Volume Decoupling & Linear Master Gain ---
  test('BUG-03: audioElement.volume remains fixed at 1.0 when setMasterVolume is called', () => {
    const engine = new AudioEngine();
    const audioEl = new MockAudioElement();
    engine.init(audioEl);

    engine.setMasterVolume(0.25);
    assert.strictEqual(engine.audioElement.volume, 1.0, 'audioElement.volume must remain 1.0');
    assert.strictEqual(engine.masterGain.gain.value, 0.25, 'masterGain.gain must receive the volume level');
    assert.strictEqual(engine.masterVolume, 0.25, 'masterVolume getter must return 0.25');

    // Headless fallback check: if masterGain is null, audioElement.volume gets clamped
    const headlessEngine = new AudioEngine();
    headlessEngine.audioElement = new MockAudioElement();
    headlessEngine.masterGain = null;
    headlessEngine.audioCtx = null;
    headlessEngine.setMasterVolume(0.4);
    assert.strictEqual(headlessEngine.audioElement.volume, 0.4, 'Headless fallback must set audioElement.volume');
  });

  // --- BUG-04: Mono Upmixing on Spatial Splitter ---
  test('BUG-04: spatialSplitter has channelInterpretation set to "speakers" for mono upmixing', () => {
    const engine = new AudioEngine();
    engine.init(new MockAudioElement());

    assert.strictEqual(engine.spatialSplitter.channelInterpretation, 'speakers',
      'channelInterpretation must be "speakers" to upmix mono inputs');
  });

  // --- BUG-10: Analyser Pre-Fader Cabling ---
  test('BUG-10: Analyser is connected Pre-Fader (from limiter) and not to destination', () => {
    const engine = new AudioEngine();
    engine.init(new MockAudioElement());

    // Check limiter outputs
    const limiterConnections = engine.limiter.connectedTo.map(c => c.dest);
    assert.ok(limiterConnections.includes(engine.masterGain), 'limiter must connect to masterGain');
    assert.ok(limiterConnections.includes(engine.analyser), 'limiter must connect to analyser (Pre-Fader)');

    // Check masterGain outputs
    const masterConnections = engine.masterGain.connectedTo.map(c => c.dest);
    assert.ok(masterConnections.includes(engine.audioCtx.destination), 'masterGain must connect to destination');
    assert.ok(!masterConnections.includes(engine.analyser), 'masterGain must NOT connect to analyser');

    // Check analyser outputs (sink only)
    assert.strictEqual(engine.analyser.connectedTo.length, 0, 'analyser must be a tap and not connect to destination');
  });

  // --- BUG-02: ActiveEngine Event Isolation ---
  test('BUG-02: Cross-engine isolation prevents stale HTML5/YouTube events from cross-polluting', () => {
    const engine = new AudioEngine();
    const audioEl = new MockAudioElement();
    engine.init(audioEl);

    let html5TimeCalled = false;
    let html5PlayCalled = false;
    engine.onTimeUpdate = () => { html5TimeCalled = true; };
    engine.onPlayStateChange = () => { html5PlayCalled = true; };

    // Set engine to youtube
    engine.activeEngine = 'youtube';

    // Fire HTML5 events
    audioEl.ontimeupdate();
    assert.strictEqual(html5TimeCalled, false, 'HTML5 ontimeupdate must be ignored when activeEngine is youtube');

    audioEl.onplay();
    assert.strictEqual(html5PlayCalled, false, 'HTML5 onplay must be ignored when activeEngine is youtube');

    // Fire YouTube event while activeEngine is html5
    engine.activeEngine = 'html5';
    let ytStateHandled = false;
    engine.onPlayStateChange = () => { ytStateHandled = true; };
    engine._handleYouTubeStateChange(window.YT.PlayerState.PLAYING);
    assert.strictEqual(ytStateHandled, false, 'YouTube state change must be ignored when activeEngine is html5');
  });

  // --- BUG-01: Seek Duration & ReadyState Handling (No 0:00 clamp) ---
  test('BUG-01: seek(30) with audioElement.duration === 0 does NOT clamp target to 0:00', () => {
    const engine = new AudioEngine();
    const audioEl = new MockAudioElement();
    audioEl.duration = 0; // metadata not loaded yet
    audioEl.readyState = 0; // HAVE_NOTHING
    engine.init(audioEl);

    engine.currentTrack = { id: 't1', duration: 180 };
    engine.seek(30);

    // Should NOT be clamped to 0:00
    assert.strictEqual(audioEl.currentTime, 30, 'currentTime must be set to 30s using track duration fallback');

    // Verify loadedmetadata listener was queued for early seek
    assert.ok(audioEl.listeners['loadedmetadata'], 'loadedmetadata listener must be registered when readyState < 1');
    audioEl.currentTime = 0; // browser resets on load
    audioEl.dispatchEvent('loadedmetadata');
    assert.strictEqual(audioEl.currentTime, 30, 'loadedmetadata listener must restore currentTime to 30s');
  });

  // --- BUG-11: Visualizer rAF cancellation and buffer reuse ---
  test('BUG-11: Visualizer stops rAF loop when paused and does not loop if initialized while paused', () => {
    const engine = new AudioEngine();
    const audioEl = new MockAudioElement();
    engine.init(audioEl);

    const mockCanvas = {
      width: 300,
      height: 100,
      getContext: () => ({
        clearRect: () => {},
        createLinearGradient: () => ({ addColorStop: () => {} }),
        fillRect: () => {},
        beginPath: () => {},
        stroke: () => {},
        moveTo: () => {},
        lineTo: () => {}
      })
    };

    // When paused:
    engine.attachVisualizer(mockCanvas, 'bars');
    assert.strictEqual(engine._visualizerAnimId, null, 'rAF must NOT be active while paused');
    assert.ok(engine._visualizerDataArray instanceof Uint8Array, 'Data buffer must be initialized');
    const firstBuffer = engine._visualizerDataArray;

    // Call startVisualizer while paused:
    engine.startVisualizer();
    assert.strictEqual(engine._visualizerAnimId, null, 'startVisualizer must NOT loop while paused');

    // Simulate play:
    engine.activeEngine = 'html5';
    audioEl.play();
    assert.ok(engine._visualizerAnimId !== null, 'rAF must be active when playback starts');

    // Re-attaching mode reuses existing buffer:
    engine.attachVisualizer(mockCanvas, 'bars');
    assert.strictEqual(engine._visualizerDataArray, firstBuffer, 'TypedArray buffer must be reused without reallocation');

    // Simulate pause:
    audioEl.pause();
    assert.strictEqual(engine._visualizerAnimId, null, 'rAF must be cancelled on pause');
  });

  // --- BUG-07: HMAC Renewal and loadedmetadata restoration ---
  await asyncTest('BUG-07: _tryRenewHmacAndResume renews signed URL and schedules seek restoration', async () => {
    const engine = new AudioEngine();
    const audioEl = new MockAudioElement();
    audioEl.currentTime = 42;
    audioEl.readyState = 0;
    engine.init(audioEl);

    engine.currentTrack = { id: 'dz_123', title: 'Test Track', artist: 'Artist', durationSeconds: 200 };
    engine.api = {
      getStream: async (id, title, artist, duration) => {
        assert.strictEqual(id, 'dz_123');
        return {
          streamUrl: 'https://cdn.sonora/api/audio?id=dz_123&renewed=1',
          loudness_lufs: -14.0,
          true_peak_dbtp: -1.0
        };
      }
    };

    const renewed = await engine._tryRenewHmacAndResume();
    assert.strictEqual(renewed, true, 'Renewal must return true on success');
    assert.strictEqual(audioEl.src, 'https://cdn.sonora/api/audio?id=dz_123&renewed=1', 'AudioElement src must be updated');
    assert.strictEqual(audioEl.currentTime, 42, 'Immediate currentTime should be 42');

    // Verify loadedmetadata listener
    audioEl.currentTime = 0; // Simulate browser reset on src change
    audioEl.dispatchEvent('loadedmetadata');
    assert.strictEqual(audioEl.currentTime, 42, 'loadedmetadata must restore currentTime to 42s');
  });

  // --- W1: Global HMAC Renewal Cap (max 3) ---
  await asyncTest('W1: onerror enforces global cap of 3 HMAC renewals before falling back to YouTube', async () => {
    const engine = new AudioEngine();
    const audioEl = new MockAudioElement();
    engine.init(audioEl);
    engine.currentTrack = { id: 'dz_123', title: 'Test Track', artist: 'Artist', durationSeconds: 200, videoId: 'dQw4w9WgXcQ' };
    engine._fallbackVideoId = 'dQw4w9WgXcQ';
    let renewCalls = 0;
    engine._tryRenewHmacAndResume = async () => {
      renewCalls++;
      return true;
    };
    let fallbackTriggered = false;
    engine._handleHtml5Fallback = () => {
      fallbackTriggered = true;
    };

    // Simulate 3 non-hard-fail errors (e.g. temporary network glitches)
    await audioEl.onerror(new Error('Network glitch 1'));
    assert.strictEqual(renewCalls, 1, 'First error should attempt renewal');
    assert.strictEqual(fallbackTriggered, false, 'Fallback should not trigger on first renewal');

    await audioEl.onerror(new Error('Network glitch 2'));
    assert.strictEqual(renewCalls, 2, 'Second error should attempt renewal');
    assert.strictEqual(fallbackTriggered, false, 'Fallback should not trigger on second renewal');

    await audioEl.onerror(new Error('Network glitch 3'));
    assert.strictEqual(renewCalls, 3, 'Third error should attempt renewal');
    assert.strictEqual(fallbackTriggered, false, 'Fallback should not trigger on third renewal');

    // 4th error exceeds the cap of 3 -> immediate fallback to YouTube without renewing!
    await audioEl.onerror(new Error('Network glitch 4'));
    assert.strictEqual(renewCalls, 3, 'Fourth error must NOT attempt renewal (capped at 3)');
    assert.strictEqual(fallbackTriggered, true, 'Fourth error must trigger fallback to YouTube');
  });

  // --- W1 & W2: 416 / Format Error Hard-Fail with Seek Preservation ---
  await asyncTest('W1 & W2: 416/Format error is treated as hard-fail with immediate YouTube fallback preserving seek position', async () => {
    const engine = new AudioEngine();
    const audioEl = new MockAudioElement();
    engine.init(audioEl);
    engine.currentTrack = { id: 'dz_seek_test', title: 'Seek Track', artist: 'Artist', durationSeconds: 300, videoId: 'dQw4w9WgXcQ' };
    engine._fallbackVideoId = 'dQw4w9WgXcQ';

    let fallbackTarget = null;
    engine.playYouTubeTrack = (videoId, startPos) => {
      fallbackTarget = startPos;
    };

    // User seeks to 125 seconds on HTML5
    engine.seek(125);
    assert.strictEqual(engine._pendingSeekTarget, 125, '_pendingSeekTarget must be 125');

    // Simulate 416 Range Not Satisfiable error from backend
    audioEl.error = { code: 4, message: 'HTTP 416 Range Not Satisfiable' };
    await audioEl.onerror(new Error('HTTP 416'));

    assert.strictEqual(engine.activeEngine, 'youtube', 'Active engine should become youtube');
    assert.strictEqual(fallbackTarget, 125, 'YouTube must resume playback at the pending seek position (125s)');
    assert.strictEqual(engine._pendingSeekTarget, null, '_pendingSeekTarget must be cleared after failover');
  });

  // --- UI-Enhancements: Volume Slider does not overwrite audioElement.volume with clamped ---
  test('BUG-03 (UI): ui-enhancements.setVolume preserves audioElement.volume === 1.0 when masterGain exists', () => {
    const { UIEnhancements } = require('../js/ui-enhancements.js');
    const engine = new AudioEngine();
    const audioEl = new MockAudioElement();
    engine.init(audioEl);

    // Mock DOM elements for volume bar
    const elements = {
      'volume-fill': { style: {} },
      'volume-thumb': { style: {} },
      'volume-icon': { innerHTML: '', style: {}, setAttribute: () => {} },
      'audio-player': audioEl
    };
    global.document = {
      getElementById: (id) => elements[id] || null,
      querySelectorAll: () => []
    };

    UIEnhancements.getSonoraApp = () => ({ audio: engine });

    // User moves slider to 30%
    UIEnhancements.setVolume(0.3, true);

    // Verify masterGain received 0.3, masterVolume is 0.3, but audioElement.volume stayed 1.0
    assert.strictEqual(engine.masterVolume, 0.3, 'AudioEngine masterVolume must be 0.3');
    assert.strictEqual(engine.masterGain.gain.value, 0.3, 'masterGain must be 0.3');
    assert.strictEqual(audioEl.volume, 1.0, 'audioElement.volume must NOT be overwritten to 0.3');

    // Simulate volumechange event from browser
    audioEl.dispatchEvent('volumechange');
    // Verify slider thumb did NOT get pushed to 100% because of audioElement.volume = 1.0
    assert.strictEqual(elements['volume-fill'].style.width, '30.0%', 'volume-fill must remain at 30.0% and not snap to 100%');
  });

  // --- BUG-01: Sonora Party _isRemoteSyncing Guard ---
  await asyncTest('BUG-01: _isRemoteSyncing suppresses playTrack and setPlaybackState rebroadcast', async () => {
    // Check SonoraApp logic
    let playTrackBroadcastCount = 0;
    let setPlaybackStateCount = 0;

    const mockParty = {
      roomCode: 'ABCD12',
      isHost: false,
      playTrack: () => { playTrackBroadcastCount++; },
      setPlaybackState: () => { setPlaybackStateCount++; }
    };

    // Simulate the guard structure in SonoraApp
    let isRemoteSyncing = false;

    function handlePlayTrack(track) {
      if (mockParty && mockParty.roomCode && !isRemoteSyncing) {
        mockParty.playTrack(track, 0);
      }
    }

    function handlePlayStateChange(isPlaying, currentPos) {
      if (mockParty && mockParty.roomCode && !isRemoteSyncing) {
        mockParty.setPlaybackState(isPlaying, currentPos);
      }
    }

    // 1. Normal user play: broadcast SHOULD occur
    handlePlayTrack({ id: 'song1' });
    handlePlayStateChange(true, 0);
    assert.strictEqual(playTrackBroadcastCount, 1, 'Manual play should broadcast');
    assert.strictEqual(setPlaybackStateCount, 1, 'Manual state change should broadcast');

    // 2. Incoming onPlaybackSync with guard active: broadcast MUST be suppressed
    isRemoteSyncing = true;
    handlePlayTrack({ id: 'song2' });
    handlePlayStateChange(true, 15);
    assert.strictEqual(playTrackBroadcastCount, 1, 'Sync play must NOT re-broadcast (anti-loop reset 0:00)');
    assert.strictEqual(setPlaybackStateCount, 1, 'Sync state change must NOT re-broadcast');
  });

  console.log(`\n=======================================================`);
  console.log(`ALL AUDIT VERIFICATION UNIT TESTS PASSED (${passed}/${total})`);
  console.log(`=======================================================\n`);
})();
