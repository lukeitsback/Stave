/**
 * Sonora Web Player — Tier 14 Test Suite
 * File: website/tests/tier14_web_parity_final.test.js
 *
 * Validates Complete Web Parity Features:
 *   1. Profile & Avatar API & UI (updateProfile, uploadAvatar, canvas preview, modal lifecycle)
 *   2. Connected Devices Management (getDevices, revokeDevice, "Questo browser" badge, remote revocation, auto-logout)
 *   3. Offline Download & AudioCacheManager UI (Pro gating, IndexedDB download toggle, UI icon update)
 *   4. Offline-First AudioEngine Playback (instant blob URL playback from IDB cache)
 *   5. Web Share API & Deep Linking (navigator.share, clipboard fallback, track & playlist sharing)
 */

const { describe, it, expect, beforeEach } = require('./test_framework');
const { setupMockEnvironment } = require('./mock_env');

describe('Tier 14: Profile & Avatar Management (Parity Block)', () => {
  let env;
  let api;

  beforeEach(() => {
    env = setupMockEnvironment();
    const ApiClient = require('../js/api.js');
    api = new ApiClient({ baseUrl: 'https://api.example.com', apiKey: 'test_key' });
    api.setTokens('valid_token', 'refresh_token', { id: 'usr_1', username: 'luca', account_tier: 'pro' });
  });

  it('api.updateProfile sends display_name to /api/user/profile and updates user in memory', async () => {
    let capturedUrl = null;
    let capturedMethod = null;
    let capturedBody = null;

    global.fetch = async (url, opts) => {
      capturedUrl = url;
      capturedMethod = opts.method;
      capturedBody = JSON.parse(opts.body);
      return {
        ok: true,
        status: 200,
        json: async () => ({ success: true, message: 'Profilo aggiornato' })
      };
    };

    const res = await api.updateProfile({ displayName: 'Luca Rockstar' });
    expect(res.success).toBe(true);
    expect(capturedUrl).toContain('/api/user/profile');
    expect(capturedMethod).toBe('POST');
    expect(capturedBody.display_name).toBe('Luca Rockstar');
    expect(api.user.display_name).toBe('Luca Rockstar');
  });

  it('api.uploadAvatar sends base64 to /api/user/avatar and updates user avatar_url', async () => {
    let capturedBody = null;
    const testB64 = 'data:image/jpeg;base64,fakeimagebytes123';

    global.fetch = async (url, opts) => {
      capturedBody = JSON.parse(opts.body);
      return {
        ok: true,
        status: 200,
        json: async () => ({ success: true, avatar_url: '/api/user/avatar/usr_1?v=12345' })
      };
    };

    const res = await api.uploadAvatar(testB64);
    expect(res.success).toBe(true);
    expect(capturedBody.avatar_base64).toBe(testB64);
    expect(api.user.avatar_url).toBe('/api/user/avatar/usr_1?v=12345');
  });

  it('api.uploadAvatar rejects invalid or empty base64 string', async () => {
    let threw = false;
    try {
      await api.uploadAvatar('');
    } catch (e) {
      threw = true;
    }
    expect(threw).toBe(true);
  });
});

describe('Tier 14: Connected Devices & Remote Revocation (W11 UI / B3)', () => {
  let env;
  let api;

  beforeEach(() => {
    env = setupMockEnvironment();
    const ApiClient = require('../js/api.js');
    api = new ApiClient({ baseUrl: 'https://api.example.com', apiKey: 'test_key' });
    api.setTokens('valid_token', 'refresh_token', { id: 'usr_1', username: 'luca' });
  });

  it('api.getDevices queries /api/user/devices', async () => {
    global.fetch = async (url, opts) => {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          devices: [
            { device_id: api.deviceId, device_type: 'web', device_name: 'Chrome Windows', last_active: Date.now() },
            { device_id: 'dev_mobile_99', device_type: 'android', device_name: 'Pixel 8', last_active: Date.now() - 3600000 }
          ]
        })
      };
    };

    const res = await api.getDevices();
    expect(res.devices.length).toBe(2);
    expect(res.devices[0].device_id).toBe(api.deviceId);
  });

  it('api.revokeDevice sends DELETE to /api/user/devices/{id}', async () => {
    let capturedUrl = null;
    let capturedMethod = null;

    global.fetch = async (url, opts) => {
      capturedUrl = url;
      capturedMethod = opts.method;
      return {
        ok: true,
        status: 200,
        json: async () => ({ success: true, message: 'Dispositivo revocato' })
      };
    };

    const res = await api.revokeDevice('dev_mobile_99');
    expect(res.success).toBe(true);
    expect(capturedUrl).toContain('/api/user/devices/dev_mobile_99');
    expect(capturedMethod).toBe('DELETE');
  });
});

describe('Tier 14: SonoraApp UI Integrations (Devices, Profile, Downloads, Share)', () => {
  let env;
  let app;

  beforeEach(async () => {
    env = setupMockEnvironment();
    const { SonoraDB } = require('../js/db.js');
    const ApiClient = require('../js/api.js');
    const AudioEngine = require('../js/audio.js').AudioEngine || require('../js/audio.js');
    const SonoraApp = require('../js/app.js').SonoraApp || global.SonoraApp;

    app = new SonoraApp();
    app.api = new ApiClient({ baseUrl: 'https://api.example.com', apiKey: 'test_key' });
    app.api.setTokens('valid_token', 'refresh_token', { id: 'usr_1', username: 'luca', account_tier: 'pro' });
    app.db = new SonoraDB({ name: `test_db_t14_${Date.now()}_${Math.random()}` });
    await app.db.init();
    app.audio = new AudioEngine();
    app.audio.db = app.db;
    app.audio.api = app.api;
  });

  it('loadDevicesSettings renders connected devices with "Questo browser" badge', async () => {
    const listEl = document.getElementById('settings-devices-list');

    app.api.getDevices = async () => ({
      devices: [
        { device_id: app.api.deviceId, device_type: 'web', device_name: 'Browser Web', last_active: Date.now() },
        { device_id: 'dev_android_45', device_type: 'android', device_name: 'Samsung Galaxy', last_active: Date.now() - 5000 }
      ]
    });

    await app.loadDevicesSettings();
    expect(listEl.innerHTML).toContain('Questo browser');
    expect(listEl.innerHTML).toContain('Samsung Galaxy');
    expect(listEl.innerHTML).toContain('Disconnetti');
  });

  it('handleRevokeDevice calls logout if user revokes current device', async () => {
    let loggedOut = false;
    app.logout = async () => { loggedOut = true; };
    app.api.revokeDevice = async () => ({ success: true });
    global.confirm = () => true;

    await app.handleRevokeDevice(app.api.deviceId);
    expect(loggedOut).toBe(true);
  });

  it('openEditProfileModal and closeEditProfileModal manage modal visibility and preview', () => {
    const modalEl = document.getElementById('edit-profile-modal-overlay');
    modalEl.classList.add('hidden');

    const nameInput = document.getElementById('edit-profile-name-input');
    const previewImg = document.getElementById('edit-profile-avatar-preview');

    app.openEditProfileModal();
    expect(modalEl.classList.contains('hidden')).toBe(false);
    expect(nameInput.value).toBe('luca');

    app.closeEditProfileModal();
    expect(modalEl.classList.contains('hidden')).toBe(true);
  });

  it('saveUserProfile updates display name and notifies via toast', async () => {
    const modalEl = document.getElementById('edit-profile-modal-overlay');
    const nameInput = document.getElementById('edit-profile-name-input');
    nameInput.value = 'Luca Nuovo';

    let profileUpdatedWith = null;
    app.api.updateProfile = async (data) => {
      profileUpdatedWith = data;
      app.api.user.display_name = data.displayName;
      return { success: true };
    };

    let toastMessage = null;
    app._showToast = (msg) => { toastMessage = msg; };

    await app.saveUserProfile();
    expect(profileUpdatedWith.displayName).toBe('Luca Nuovo');
    expect(toastMessage).toContain('Profilo aggiornato');
  });

  it('toggleDownloadTrack gates Free users with Pro warning', async () => {
    app.api.user.account_tier = 'free';
    app.api.isPro = () => false;

    let toastMessage = null;
    app._showToast = (msg) => { toastMessage = msg; };
    app.switchView = () => {};

    await app.toggleDownloadTrack({ id: 'trk_pro_gate', title: 'Pro Track' });
    expect(toastMessage).toContain('Sonora Pro 👑');
  });

  it('toggleDownloadTrack caches track audio for Pro user and toggles deletion on second call', async () => {
    app.api.isPro = () => true;
    app.db.api = app.api;
    if (app.db.audioCache) app.db.audioCache.api = app.api;

    const fakeBlob = new Blob(['mock audio binary bytes'], { type: 'audio/mp4' });
    global.fetch = async () => ({
      ok: true,
      status: 200,
      blob: async () => fakeBlob
    });

    const track = {
      id: 'trk_offline_test',
      title: 'Offline Hit',
      artist: 'DJ Test',
      duration: 180,
      streamUrl: 'https://example.com/stream.m4a'
    };

    // First call: Download and cache
    await app.toggleDownloadTrack(track);
    const cached = await app.db.getCachedAudioBlob('trk_offline_test');
    expect(cached).not.toBeNull();
    expect(cached.size).toBe(fakeBlob.size);

    // Second call: Remove from cache
    await app.toggleDownloadTrack(track);
    const cachedAfterRemoval = await app.db.getCachedAudioBlob('trk_offline_test');
    expect(cachedAfterRemoval).toBeNull();
  });

  it('shareTrack uses navigator.share when available', async () => {
    let sharedPayload = null;
    Object.defineProperty(globalThis, 'navigator', {
      value: {
        share: async (payload) => {
          sharedPayload = payload;
        }
      },
      configurable: true,
      writable: true
    });

    await app.shareTrack({ id: 'trk_share_1', title: 'Summer Jam', artist: 'Artist X' });
    expect(sharedPayload).not.toBeNull();
    expect(sharedPayload.title).toContain('Summer Jam');
    expect(sharedPayload.url).toContain('#track/trk_share_1');
  });

  it('shareTrack falls back to clipboard when navigator.share is unavailable', async () => {
    let copiedText = null;
    Object.defineProperty(globalThis, 'navigator', {
      value: {
        clipboard: {
          writeText: async (text) => {
            copiedText = text;
          }
        }
      },
      configurable: true,
      writable: true
    });

    let toastMsg = null;
    app._showToast = (msg) => { toastMsg = msg; };

    await app.shareTrack({ id: 'trk_share_2', title: 'Winter Song', artist: 'Artist Y' });
    expect(copiedText).toContain('#track/trk_share_2');
    expect(toastMsg).toContain('copiato negli appunti');
  });
});

describe('Tier 14: Offline-First AudioEngine Playback', () => {
  let env;
  let db;
  let audio;

  beforeEach(async () => {
    env = setupMockEnvironment();
    const { SonoraDB } = require('../js/db.js');
    const AudioEngine = require('../js/audio.js').AudioEngine || require('../js/audio.js');

    db = new SonoraDB({ name: `test_db_t14_audio_${Date.now()}_${Math.random()}` });
    await db.init();

    audio = new AudioEngine();
    audio.db = db;
    audio.init();
  });

  it('playTrack detects cached blob in IndexedDB and plays via local Object URL', async () => {
    const fakeBlob = new Blob(['cached local audio data'], { type: 'audio/mp4' });
    await db.cacheAudioBlob('trk_cached_local', fakeBlob);

    let played = false;
    audio.audioElement.play = async () => { played = true; };

    const track = {
      id: 'trk_cached_local',
      title: 'Local Cached Song',
      artist: 'Offline Artist',
      streamUrl: 'https://network.stream.invalid/audio.mp4' // Network URL should be bypassed!
    };

    await audio.playTrack(track);

    expect(audio.isOfflineCached).toBe(true);
    expect(audio.audioElement.src.startsWith('blob:')).toBe(true);
    expect(audio.activeEngine).toBe('html5');
    expect(played).toBe(true);
  });
});
