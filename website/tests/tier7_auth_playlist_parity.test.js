/**
 * Sonora Web Player — Tier 7: Auth, Sonora Pro & Playlist Operations Parity Suite
 * File: website/tests/tier7_auth_playlist_parity.test.js
 * Verifies full parity of:
 * 1. Multi-tab Auth (Login, Register OTP, Forgot/Reset Password)
 * 2. Sonora Pro Status & License Code Redemption
 * 3. Playlist CRUD (Rename, Delete, Add Track, Remove Track, Reorder)
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach, afterEach } = global.TestFramework || require('./test_framework.js');
  const { SonoraApp, ApiClient } = global.SonoraLoader || require('./loader.js');

  describe('Tier 7: Multi-Tab Auth & Verification State Machine', () => {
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
  });

  it('switches between auth tabs and toggles appropriate form visibility', () => {
    app.openAuthModal();
    const modal = document.getElementById('auth-modal-overlay');
    expect(modal.classList.contains('hidden')).toBe(false);

    // Initial state: login tab
    app.switchAuthTab('login');
    const formLogin = document.getElementById('auth-form-step1');
    const formRegister = document.getElementById('auth-form-register');
    const formForgot = document.getElementById('auth-form-forgot');
    expect(formLogin.classList.contains('hidden')).toBe(false);
    expect(formRegister.classList.contains('hidden')).toBe(true);

    // Switch to register tab
    app.switchAuthTab('register');
    expect(formLogin.classList.contains('hidden')).toBe(true);
    expect(formRegister.classList.contains('hidden')).toBe(false);

    // Switch to forgot password tab
    app.switchAuthTab('forgot');
    expect(formForgot.classList.contains('hidden')).toBe(false);
    expect(formRegister.classList.contains('hidden')).toBe(true);

    // Switch to reset password tab
    app.switchAuthTab('reset');
    const formReset = document.getElementById('auth-form-reset');
    expect(formReset.classList.contains('hidden')).toBe(false);

    // Switch to register OTP tab
    app.switchAuthTab('register-otp');
    const formRegOtp = document.getElementById('auth-form-register-otp');
    expect(formRegOtp.classList.contains('hidden')).toBe(false);
  });

  it('handles complete registration flow with email OTP verification', async () => {
    // 1. Submit Registration
    const usernameInput = document.getElementById('register-username');
    const emailInput = document.getElementById('register-email');
    const passwordInput = document.getElementById('register-password');

    usernameInput.value = 'newsonorauser';
    emailInput.value = 'newuser@example.com';
    passwordInput.value = 'SecurePassword123!';

    const fakeEvent = { preventDefault: () => {} };
    await app.submitRegister(fakeEvent);

    // Should transition to register-otp tab
    const formRegOtp = document.getElementById('auth-form-register-otp');
    expect(formRegOtp.classList.contains('hidden')).toBe(false);
    expect(app.pendingRegisterIdentifier).toBe('newsonorauser');

    // 2. Submit OTP
    const otpInput = document.getElementById('register-otp-code');
    otpInput.value = '123456';

    await app.submitRegisterOtp(fakeEvent);

    // Should authenticate user and update auth state
    expect(app.api.token).toBeTruthy();
    expect(app.api.user).toBeTruthy();
    expect(app.api.user.username).toBe('newsonorauser');
  });

  it('resends registration OTP code without crashing', async () => {
    app.pendingRegisterIdentifier = 'test_resend_user';
    let resendCalled = false;
    app.api.resendRegistrationCode = async (user) => {
      resendCalled = true;
      expect(user).toBe('test_resend_user');
      return { success: true };
    };

    await app.resendRegisterOtp();
    expect(resendCalled).toBe(true);
  });

  it('handles password recovery flow from request to reset', async () => {
    // 1. Submit Forgot Password
    const forgotInput = document.getElementById('forgot-identifier');
    forgotInput.value = 'user_to_reset';

    const fakeEvent = { preventDefault: () => {} };
    await app.submitForgotPassword(fakeEvent);

    const formReset = document.getElementById('auth-form-reset');
    expect(formReset.classList.contains('hidden')).toBe(false);
    expect(app.pendingResetIdentifier).toBe('user_to_reset');

    // 2. Submit Reset with OTP and new password
    const resetOtpInput = document.getElementById('reset-otp-code');
    const resetPwInput = document.getElementById('reset-new-password');
    resetOtpInput.value = '123456';
    resetPwInput.value = 'BrandNewPassword2026!';

    await app.submitResetPassword(fakeEvent);

    // Successfully reset password and authenticated
    expect(app.api.token).toBeTruthy();
  });
});

describe('Tier 7: Sonora Pro State & License Redemption', () => {
  let app;

  beforeEach(async () => {
    app = new SonoraApp();
    await app.init();
  });

  afterEach(() => {
    if (app && app.audio) {
      app.audio.stop();
    }
  });

  it('updates auth UI correctly for FREE tier accounts', () => {
    app.api.user = { id: 'u_free', username: 'freeuser', account_tier: 'free', is_pro: false };
    app.api.token = 'mock_jwt_free';
    app.updateAuthUI();

    const tierBadge = document.getElementById('auth-tier-badge');
    const proBox = document.getElementById('auth-pro-redemption-box');
    expect(tierBadge.textContent).toContain('FREE');
    expect(proBox.classList.contains('hidden')).toBe(false);
  });

  it('updates auth UI correctly for PRO tier accounts', () => {
    app.api.user = { id: 'u_pro', username: 'prouser', account_tier: 'pro', is_pro: true };
    app.api.token = 'mock_jwt_pro';
    app.updateAuthUI();

    const tierBadge = document.getElementById('auth-tier-badge');
    const proBox = document.getElementById('auth-pro-redemption-box');
    expect(tierBadge.textContent).toContain('PRO');
    expect(proBox.classList.contains('hidden')).toBe(true);
  });

  it('redeems Sonora Pro master activation key successfully', async () => {
    app.api.user = { id: 'u_to_pro', username: 'upgrade_user', account_tier: 'free', is_pro: false };
    app.api.token = 'mock_jwt_to_pro';

    const codeInput = document.getElementById('redeem-pro-code-input');
    codeInput.value = 'SONORA-PRO-DEV';

    await app.redeemProCode();

    expect(app.api.user.account_tier).toBe('pro');
    expect(app.api.user.is_pro).toBe(true);

    const tierBadge = document.getElementById('auth-tier-badge');
    expect(tierBadge.textContent).toContain('PRO');
  });
});

describe('Tier 7: Playlist Operations & Deep Parity', () => {
  let app;
  let testPlaylist;

  beforeEach(async () => {
    if (typeof localStorage !== 'undefined') {
      localStorage.clear();
    }
    if (globalThis.mockFetch) {
      globalThis.mockFetch.reset();
    }
    app = new SonoraApp();
    await app.init();
    if (app.api) {
      app.api.clearTokens();
    }

    testPlaylist = {
      id: 'pl_test_crud_' + Date.now() + '_' + Math.random().toString(36).substr(2, 6),
      title: 'Original Playlist Name',
      createdAt: Date.now(),
      tracks: [
        { id: 'trk_a', title: 'Track A', artist: 'Artist A', duration: 180 },
        { id: 'trk_b', title: 'Track B', artist: 'Artist B', duration: 200 },
        { id: 'trk_c', title: 'Track C', artist: 'Artist C', duration: 220 }
      ]
    };

    await app.db.savePlaylist(testPlaylist);
    await app.openPlaylistView(testPlaylist.id);
  });

  afterEach(() => {
    if (app && app.audio) {
      app.audio.stop();
    }
  });

  it('renames current playlist and persists updated title in DB', async () => {
    const originalPrompt = globalThis.prompt;
    globalThis.prompt = () => 'Renamed Sonora Hits 2026';

    try {
      await app.promptRenameCurrentPlaylist();
      expect(app.currentPlaylistData.title).toBe('Renamed Sonora Hits 2026');

      const saved = await app.db.getPlaylist(testPlaylist.id);
      expect(saved.title).toBe('Renamed Sonora Hits 2026');
    } finally {
      globalThis.prompt = originalPrompt;
    }
  });

  it('deletes current playlist from DB and navigates back to library view', async () => {
    const originalConfirm = globalThis.confirm;
    globalThis.confirm = () => true;

    try {
      await app.deleteCurrentPlaylist();
      const saved = await app.db.getPlaylist(testPlaylist.id);
      expect(saved).toBeNull();
      expect(app.currentPlaylistId).toBe('favorites');
    } finally {
      globalThis.confirm = originalConfirm;
    }
  });

  it('opens add-to-playlist modal and adds track to selected target playlist', async () => {
    const targetPl = {
      id: 'pl_target_2',
      title: 'Target Favorites',
      createdAt: Date.now(),
      tracks: []
    };
    await app.db.savePlaylist(targetPl);

    const newTrack = { id: 'trk_new', title: 'Brand New Track', artist: 'Star Artist', duration: 195 };

    // Open modal with track
    app.promptAddToPlaylist(newTrack);
    expect(app.pendingAddToPlaylistTrack).toBe(newTrack);

    const modal = document.getElementById('add-to-playlist-modal-overlay');
    expect(modal.classList.contains('hidden')).toBe(false);

    // Add track to target playlist
    await app.addTrackToSelectedPlaylist(targetPl.id);

    const updatedPl = await app.db.getPlaylist(targetPl.id);
    expect(updatedPl.tracks.length).toBe(1);
    expect(updatedPl.tracks[0].id).toBe('trk_new');
    expect(modal.classList.contains('hidden')).toBe(true);
  });

  it('removes a specific track from the currently active playlist', async () => {
    const originalConfirm = globalThis.confirm;
    globalThis.confirm = () => true;

    try {
      await app.removeTrackFromCurrentPlaylist('trk_b');

      expect(app.currentPlaylistData.tracks.length).toBe(2);
      expect(app.currentPlaylistData.tracks.map(t => t.id)).toEqual(['trk_a', 'trk_c']);

      const saved = await app.db.getPlaylist(testPlaylist.id);
      expect(saved.tracks.length).toBe(2);
      expect(saved.tracks.map(t => t.id)).toEqual(['trk_a', 'trk_c']);
    } finally {
      globalThis.confirm = originalConfirm;
    }
  });

  it('reorders playlist tracks accurately and updates database order', async () => {
    // Original order: trk_a (0), trk_b (1), trk_c (2)
    // Move index 0 to index 2: should become [trk_b, trk_c, trk_a]
    await app.reorderCurrentPlaylistTracks(0, 2);

    expect(app.currentPlaylistData.tracks.map(t => t.id)).toEqual(['trk_b', 'trk_c', 'trk_a']);

    const saved = await app.db.getPlaylist(testPlaylist.id);
    expect(saved.tracks.map(t => t.id)).toEqual(['trk_b', 'trk_c', 'trk_a']);
  });
});

describe('Tier 7: ApiClient Device ID & Per-Device Session Parity (W11 & W7)', () => {
  beforeEach(() => {
    localStorage.removeItem('sonora_device_id');
    if (globalThis.mockFetch) globalThis.mockFetch.reset();
  });

  it('generates persistent deviceId with web_ prefix and saves to localStorage', () => {
    const client = new ApiClient();
    expect(typeof client.deviceId).toBe('string');
    expect(client.deviceId.startsWith('web_')).toBe(true);
    expect(localStorage.getItem('sonora_device_id')).toBe(client.deviceId);

    // Re-instantiating reuses the same deviceId
    const client2 = new ApiClient();
    expect(client2.deviceId).toBe(client.deviceId);
  });

  it('includes device_id in login and register request payloads', async () => {
    const client = new ApiClient('https://test.sonora');
    let capturedRegisterBody = null;
    let capturedLoginBody = null;

    client.request = async (endpoint, options) => {
      const body = typeof options.body === 'string' ? JSON.parse(options.body) : options.body;
      if (endpoint === '/api/auth/register') capturedRegisterBody = body;
      if (endpoint === '/api/auth/login') capturedLoginBody = body;
      return {
        ok: true,
        status: 200,
        json: async () => ({ token: 'mock_token', refresh_token: 'mock_refresh', user: { id: 'u1' } })
      };
    };

    await client.register('user_test', 'user@test.com', 'Pass12345!');
    expect(capturedRegisterBody).not.toBeNull();
    expect(capturedRegisterBody.device_id).toBe(client.deviceId);

    await client.login('user_test', 'Pass12345!');
    expect(capturedLoginBody).not.toBeNull();
    expect(capturedLoginBody.device_id).toBe(client.deviceId);
  });

  it('refreshAuthToken sends device_id and does not include empty X-API-Key (W7)', async () => {
    const client = new ApiClient('https://test.sonora', ''); // Empty apiKey
    client.setTokens('old_token', 'mock_refresh_tok');

    let capturedUrl = null;
    let capturedHeaders = null;
    let capturedBody = null;

    const origFetch = globalThis.fetch;
    globalThis.fetch = async (url, opts) => {
      capturedUrl = url;
      capturedHeaders = opts.headers;
      capturedBody = JSON.parse(opts.body);
      return {
        ok: true,
        status: 200,
        json: async () => ({ token: 'new_token', refresh_token: 'new_refresh' })
      };
    };

    try {
      await client.refreshAuthToken();
      expect(capturedUrl).toBe('https://test.sonora/api/auth/refresh');
      expect(capturedBody.refresh_token).toBe('mock_refresh_tok');
      expect(capturedBody.device_id).toBe(client.deviceId);
      expect(capturedHeaders['X-API-Key']).toBeUndefined();
    } finally {
      globalThis.fetch = origFetch;
    }
  });

  it('supports getDevices and revokeDevice endpoints', async () => {
    const client = new ApiClient('https://test.sonora');
    let calledUrl = null;
    let calledMethod = null;

    client.request = async (endpoint, options = {}) => {
      calledUrl = endpoint;
      calledMethod = options.method || 'GET';
      return {
        ok: true,
        status: 200,
        json: async () => (calledMethod === 'DELETE' ? { status: 'revoked', device_id: 'web_123' } : [{ device_id: 'web_123' }])
      };
    };

    const devices = await client.getDevices();
    expect(calledUrl).toBe('/api/user/devices');
    expect(devices.length).toBe(1);

    const revoked = await client.revokeDevice('web_123');
    expect(calledUrl).toBe('/api/user/devices/web_123');
    expect(calledMethod).toBe('DELETE');
    expect(revoked.status).toBe('revoked');
  });

  it('preserves sonora_device_id in localStorage during logout and clearUserData', async () => {
    localStorage.setItem('sonora_device_id', 'web_immutable_hw_id_9999');
    localStorage.setItem('sonora_queue_v1', JSON.stringify([{ id: 't1' }]));
    localStorage.setItem('sonora_cloud_listening_stats', JSON.stringify({ totalPlays: 10 }));
    localStorage.setItem('sonora_sync_meta_default_rev', '5');

    const testApp = new SonoraApp();
    await testApp.init();

    await testApp.db.clearUserData();
    expect(localStorage.getItem('sonora_device_id')).toBe('web_immutable_hw_id_9999');

    await testApp.logout();
    expect(localStorage.getItem('sonora_device_id')).toBe('web_immutable_hw_id_9999');
    expect(localStorage.getItem('sonora_queue_v1')).toBeNull();
    expect(localStorage.getItem('sonora_cloud_listening_stats')).toBeNull();
  });

  it('enforces strict boolean allowGuestControls = false on party state and room_joined (W4)', () => {
    const { PartyClient } = global.SonoraLoader || require('./loader.js');
    const party = new PartyClient({ baseUrl: 'https://test.sonora', userId: 'usr_me' });
    expect(party.allowGuestControls).toBe(false);

    // Simulated WS state without explicit true
    party._handleMessage(JSON.stringify({
      type: 'state',
      roomCode: 'PRTY99',
      participants: [{ id: 'usr_me', isHost: false }],
      queue: []
      // allowGuestControls omitted
    }));
    expect(party.allowGuestControls).toBe(false);

    // Simulated WS state with non-boolean truthy value
    party._handleMessage(JSON.stringify({
      type: 'state',
      allowGuestControls: 'yes'
    }));
    expect(party.allowGuestControls).toBe(false);

    // Simulated WS state with explicit boolean true
    party._handleMessage(JSON.stringify({
      type: 'state',
      allowGuestControls: true
    }));
    expect(party.allowGuestControls).toBe(true);

    // Simulated room_joined with undefined
    party._handleMessage(JSON.stringify({
      type: 'room_joined',
      roomCode: 'PRTY99',
      isHost: false
    }));
    expect(party.allowGuestControls).toBe(false);
  });

  it('detachVisualizer clears 2D canvas context to flush GPU buffers (W8)', () => {
    const { AudioEngine } = global.SonoraLoader || require('./loader.js');
    const audio = new AudioEngine();
    let clearRectCalled = false;
    let clearedArgs = null;
    const mockCanvas = document.createElement('canvas');
    mockCanvas.width = 640;
    mockCanvas.height = 200;
    const origGetContext = mockCanvas.getContext.bind(mockCanvas);
    mockCanvas.getContext = (type) => {
      const ctx = origGetContext(type);
      ctx.clearRect = (x, y, w, h) => {
        clearRectCalled = true;
        clearedArgs = [x, y, w, h];
      };
      return ctx;
    };

    audio.attachVisualizer(mockCanvas, 'bars');
    expect(audio._visualizerCanvas).toBe(mockCanvas);

    audio.detachVisualizer();
    expect(clearRectCalled).toBe(true);
    expect(clearedArgs).toEqual([0, 0, 640, 200]);
    expect(audio._visualizerCanvas).toBeNull();
  });

  it('displays countdown and triggers button cooldown on 429 rate limit error (W6)', async () => {
    const testApp = new SonoraApp();
    await testApp.init();

    const uInput = document.getElementById('login-username');
    const pInput = document.getElementById('login-password');
    const errEl = document.getElementById('login-error-msg');
    const btn = document.getElementById('btn-submit-login');

    uInput.value = 'ratelimited_user';
    pInput.value = 'Secret123!';

    const err429 = new Error('Troppe richieste');
    err429.status = 429;
    err429.retryAfter = 45;

    testApp.api.login = async () => {
      throw err429;
    };

    await testApp.submitLogin({ preventDefault: () => {} });

    expect(errEl.classList.contains('hidden')).toBe(false);
    expect(errEl.textContent).toContain('45 secondi');
    expect(btn.disabled).toBe(true);
    expect(btn.textContent).toContain('Attendi 45s');
  });

  it('redeemPro invokes /api/auth/redeem_pro directly without dead 404 fallback (W12)', async () => {
    const client = new ApiClient();
    let invokedEndpoint = null;
    let invokedBody = null;

    client.request = async (endpoint, options = {}) => {
      invokedEndpoint = endpoint;
      invokedBody = JSON.parse(options.body || '{}');
      return {
        ok: true,
        status: 200,
        json: async () => ({ success: true, message: 'Pro unlocked' })
      };
    };

    const res = await client.redeemPro('SONORA-PRO-DEV');
    expect(invokedEndpoint).toBe('/api/auth/redeem_pro');
    expect(invokedBody.code).toBe('SONORA-PRO-DEV');
    expect(res.success).toBe(true);
    expect(client.user.is_pro).toBe(true);
  });

  it('_viewFromHash parses artist, album, and playlist hashes with entity IDs (W5)', () => {
    const testApp = new SonoraApp();

    global.location.hash = '#artist/12345';
    const parsedArtist = testApp._viewFromHash();
    expect(parsedArtist).not.toBeNull();
    expect(parsedArtist.view).toBe('artist');
    expect(parsedArtist.data.artistId).toBe('12345');

    global.location.hash = '#album/67890';
    const parsedAlbum = testApp._viewFromHash();
    expect(parsedAlbum).not.toBeNull();
    expect(parsedAlbum.view).toBe('album');
    expect(parsedAlbum.data.albumId).toBe('67890');

    global.location.hash = '#playlist/pl_test_99';
    const parsedPlaylist = testApp._viewFromHash();
    expect(parsedPlaylist).not.toBeNull();
    expect(parsedPlaylist.view).toBe('library');
    expect(parsedPlaylist.data.playlistId).toBe('pl_test_99');

    global.location.hash = '#track/dz_999';
    const parsedTrack = testApp._viewFromHash();
    expect(parsedTrack).not.toBeNull();
    expect(parsedTrack.view).toBe('track');
    expect(parsedTrack.data.trackId).toBe('dz_999');

    global.location.hash = '#settings';
    const parsedSettings = testApp._viewFromHash();
    expect(parsedSettings).not.toBeNull();
    expect(parsedSettings.view).toBe('settings');

    global.location.hash = '';
  });

  it('_syncHistory pushes state with sonoraView and sonoraData on entity change (W5)', () => {
    const testApp = new SonoraApp();
    let pushedState = null;
    let pushedHash = null;

    global.history = global.history || {};
    global.history.pushState = (state, title, hash) => {
      pushedState = state;
      pushedHash = hash;
      global.history.state = state;
      global.location.hash = hash;
    };

    testApp._syncHistory('artist', { artistId: 'dz_777' });
    expect(pushedHash).toBe('#artist/dz_777');
    expect(pushedState.sonoraView).toBe('artist');
    expect(pushedState.sonoraData.artistId).toBe('dz_777');

    testApp._syncHistory('album', { albumId: 'dz_alb_888' });
    expect(pushedHash).toBe('#album/dz_alb_888');
    expect(pushedState.sonoraView).toBe('album');
    expect(pushedState.sonoraData.albumId).toBe('dz_alb_888');

    testApp._syncHistory('discover');
    expect(pushedHash).toBe('#');
    expect(pushedState.sonoraView).toBe('discover');
  });

  it('AudioEngine.init does not eagerly instantiate YouTube player until needed (W9)', () => {
    const { AudioEngine } = global.SonoraLoader || require('./loader.js');
    const audio = new AudioEngine();
    let ytInitialized = false;
    audio.initYouTubePlayer = () => { ytInitialized = true; };

    audio.init();
    expect(ytInitialized).toBe(false);
  });

  it('loadDailyMixes invalidates and regenerates stale cache beyond TTL (W10)', async () => {
    const testApp = new SonoraApp();
    await testApp.init();

    const staleMixes = [
      { id: 'stale_1', title: 'Stale 1', tracks: [] },
      { id: 'stale_2', title: 'Stale 2', tracks: [] },
      { id: 'stale_3', title: 'Stale 3', tracks: [] },
      { id: 'stale_4', title: 'Stale 4', tracks: [] }
    ];

    // Seed sessionStorage with stale mixes generated 24 hours ago
    const yesterday = Date.now() - (24 * 3600 * 1000);
    sessionStorage.setItem('sonora_daily_mixes', JSON.stringify({
      generatedAt: yesterday,
      mixes: staleMixes
    }));

    // loadDailyMixes should detect stale cache and regenerate fresh fallback/scored mixes
    const freshMixes = await testApp.loadDailyMixes(false);
    expect(freshMixes.length).toBe(4);
    expect(freshMixes[0].id).toBe('daily_mix_1');
    expect(freshMixes[0].id).not.toBe('stale_1');
  });
});
})(typeof window !== 'undefined' ? window : global);
