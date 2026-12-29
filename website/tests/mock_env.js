/**
 * Sonora Web Player — Test Mock Environment
 * File: website/tests/mock_env.js
 * Provides full mocks for Web Audio API, IndexedDB (9 stores), fetch, localStorage, and MediaSession.
 */

(function (global) {
  'use strict';

  // ===========================================================================
  // 1. STORAGE MOCK (localStorage & sessionStorage)
  // ===========================================================================
  class MockStorage {
    constructor() {
      this._store = new Map();
    }
    get length() {
      return this._store.size;
    }
    getItem(key) {
      return this._store.has(String(key)) ? this._store.get(String(key)) : null;
    }
    setItem(key, value) {
      this._store.set(String(key), String(value));
    }
    removeItem(key) {
      this._store.delete(String(key));
    }
    clear() {
      this._store.clear();
    }
    key(index) {
      const keys = Array.from(this._store.keys());
      return keys[index] || null;
    }
  }

  // ===========================================================================
  // 2. WEB AUDIO API MOCKS
  // ===========================================================================
  class MockAudioParam {
    constructor(defaultValue = 0, minValue = -100, maxValue = 100) {
      this.value = defaultValue;
      this.defaultValue = defaultValue;
      this.minValue = minValue;
      this.maxValue = maxValue;
      this._targetHistory = [];
    }

    setValueAtTime(value, startTime) {
      this.value = value;
      this._targetHistory.push({ type: 'setValue', value, startTime });
      return this;
    }

    setTargetAtTime(target, startTime, timeConstant) {
      this.value = target;
      this._targetHistory.push({ type: 'setTarget', target, startTime, timeConstant });
      return this;
    }

    setValueCurveAtTime(values, startTime, duration) {
      if (values.length > 0) this.value = values[values.length - 1];
      this._targetHistory.push({ type: 'setValueCurve', values, startTime, duration });
      return this;
    }

    linearRampToValueAtTime(value, endTime) {
      this.value = value;
      this._targetHistory.push({ type: 'linearRamp', value, endTime });
      return this;
    }

    exponentialRampToValueAtTime(value, endTime) {
      this.value = value;
      this._targetHistory.push({ type: 'exponentialRamp', value, endTime });
      return this;
    }
  }

  class MockAudioNode {
    constructor(context, numberOfInputs = 1, numberOfOutputs = 1) {
      this.context = context;
      this.numberOfInputs = numberOfInputs;
      this.numberOfOutputs = numberOfOutputs;
      this.connectedTo = [];
    }

    connect(destination, outputIndex = 0, inputIndex = 0) {
      this.connectedTo.push({ destination, outputIndex, inputIndex });
      return destination;
    }

    disconnect(outputIndex) {
      if (outputIndex !== undefined) {
        this.connectedTo = this.connectedTo.filter(c => c.outputIndex !== outputIndex);
      } else {
        this.connectedTo = [];
      }
    }
  }

  class MockGainNode extends MockAudioNode {
    constructor(context) {
      super(context, 1, 1);
      this.gain = new MockAudioParam(1.0, 0, 10);
    }
  }

  class MockBiquadFilterNode extends MockAudioNode {
    constructor(context) {
      super(context, 1, 1);
      this.type = 'lowpass';
      this.frequency = new MockAudioParam(350, 10, 22050);
      this.gain = new MockAudioParam(0, -40, 40);
      this.Q = new MockAudioParam(1.0, 0.0001, 1000);
      this.detune = new MockAudioParam(0, -153600, 153600);
    }

    getFrequencyResponse(frequencyHz, magResponse, phaseResponse) {
      for (let i = 0; i < frequencyHz.length; i++) {
        // Approximate magnitude response based on gain and filter type
        magResponse[i] = Math.pow(10, this.gain.value / 20);
        phaseResponse[i] = 0;
      }
    }
  }

  class MockDynamicsCompressorNode extends MockAudioNode {
    constructor(context) {
      super(context, 1, 1);
      this.threshold = new MockAudioParam(-24, -100, 0);
      this.knee = new MockAudioParam(30, 0, 40);
      this.ratio = new MockAudioParam(12, 1, 20);
      this.attack = new MockAudioParam(0.003, 0, 1);
      this.release = new MockAudioParam(0.25, 0, 1);
      this.reduction = 0;
    }
  }

  class MockAnalyserNode extends MockAudioNode {
    constructor(context) {
      super(context, 1, 1);
      this._fftSize = 512;
      this.smoothingTimeConstant = 0.82;
      this.minDecibels = -90;
      this.maxDecibels = -10;
    }

    get fftSize() {
      return this._fftSize;
    }
    set fftSize(val) {
      this._fftSize = val;
    }
    get frequencyBinCount() {
      return this._fftSize / 2;
    }

    getByteFrequencyData(array) {
      for (let i = 0; i < array.length; i++) {
        // Generate simulated dynamic frequency content
        const binFraction = i / array.length;
        const base = Math.max(0, Math.sin(binFraction * Math.PI) * 220);
        array[i] = Math.min(255, Math.floor(base + (i % 7) * 4));
      }
    }

    getByteTimeDomainData(array) {
      for (let i = 0; i < array.length; i++) {
        // Generate 128-centered waveform
        array[i] = Math.floor(128 + 40 * Math.sin((i / array.length) * 2 * Math.PI));
      }
    }
  }

  class MockChannelSplitterNode extends MockAudioNode {
    constructor(context, numberOfOutputs = 2) {
      super(context, 1, numberOfOutputs);
    }
  }

  class MockChannelMergerNode extends MockAudioNode {
    constructor(context, numberOfInputs = 2) {
      super(context, numberOfInputs, 1);
    }
  }

  class MockDelayNode extends MockAudioNode {
    constructor(context, maxDelayTime = 1.0) {
      super(context, 1, 1);
      this.delayTime = new MockAudioParam(0, 0, maxDelayTime);
    }
  }

  class MockMediaElementAudioSourceNode extends MockAudioNode {
    constructor(context, options) {
      super(context, 0, 1);
      this.mediaElement = options?.mediaElement || null;
    }
  }

  class MockAudioContext {
    constructor() {
      this.state = 'suspended';
      this.currentTime = 0;
      this.sampleRate = 44100;
      this.destination = new MockAudioNode(this, 1, 0);
      this._autoplayLocked = true;
    }

    async resume() {
      this.state = 'running';
      this._autoplayLocked = false;
      return Promise.resolve();
    }

    async suspend() {
      this.state = 'suspended';
      return Promise.resolve();
    }

    async close() {
      this.state = 'closed';
      return Promise.resolve();
    }

    createGain() {
      return new MockGainNode(this);
    }
    createBiquadFilter() {
      return new MockBiquadFilterNode(this);
    }
    createDynamicsCompressor() {
      return new MockDynamicsCompressorNode(this);
    }
    createAnalyser() {
      return new MockAnalyserNode(this);
    }
    createChannelSplitter(numberOfOutputs = 2) {
      return new MockChannelSplitterNode(this, numberOfOutputs);
    }
    createChannelMerger(numberOfInputs = 2) {
      return new MockChannelMergerNode(this, numberOfInputs);
    }
    createDelay(maxDelayTime = 1.0) {
      return new MockDelayNode(this, maxDelayTime);
    }
    createMediaElementSource(mediaElement) {
      return new MockMediaElementAudioSourceNode(this, { mediaElement });
    }
  }

  // ===========================================================================
  // 3. HTML5 AUDIO ELEMENT MOCK
  // ===========================================================================
  class MockAudioElement {
    constructor() {
      this.src = '';
      this.currentTime = 0;
      this.duration = 200;
      this.volume = 1.0;
      this.paused = true;
      this.muted = false;
      this.playbackRate = 1.0;
      this.crossOrigin = null;
      this._listeners = new Map();
      this.simulateAutoplayRejection = false;
    }

    addEventListener(event, handler) {
      if (!this._listeners.has(event)) {
        this._listeners.set(event, []);
      }
      this._listeners.get(event).push(handler);
    }

    removeEventListener(event, handler) {
      if (this._listeners.has(event)) {
        this._listeners.set(event, this._listeners.get(event).filter(h => h !== handler));
      }
    }

    dispatchEvent(event) {
      const type = typeof event === 'string' ? event : event.type;
      const handlers = this._listeners.get(type) || [];
      for (const h of handlers) {
        try {
          h(event);
        } catch (e) {
          console.error(`Error in audio listener for ${type}:`, e);
        }
      }
    }

    play() {
      if (this.simulateAutoplayRejection) {
        const err = new Error('play() failed because the user didn\'t interact with the document first.');
        err.name = 'NotAllowedError';
        return Promise.reject(err);
      }
      this.paused = false;
      this.dispatchEvent({ type: 'play' });
      this.dispatchEvent({ type: 'playing' });
      return Promise.resolve();
    }

    pause() {
      this.paused = true;
      this.dispatchEvent({ type: 'pause' });
    }

    seek(seconds) {
      this.currentTime = Math.max(0, Math.min(seconds, this.duration));
      this.dispatchEvent({ type: 'seeking' });
      this.dispatchEvent({ type: 'seeked' });
      this.dispatchEvent({ type: 'timeupdate' });
    }

    removeAttribute(attr) {
      if (attr === 'src') {
        this.src = '';
      } else {
        delete this[attr];
      }
    }
  }

  // ===========================================================================
  // 4. INDEXEDDB 9-STORE IN-MEMORY MOCK
  // ===========================================================================
  class MockIDBRequest {
    constructor() {
      this.result = null;
      this.error = null;
      this.readyState = 'pending';
      this.onsuccess = null;
      this.onerror = null;
    }

    _resolve(res) {
      this.result = res;
      this.readyState = 'done';
      queueMicrotask(() => {
        if (typeof this.onsuccess === 'function') {
          this.onsuccess({ target: this });
        }
      });
    }

    _reject(err) {
      this.error = err instanceof Error ? err : new Error(String(err));
      this.readyState = 'done';
      queueMicrotask(() => {
        if (typeof this.onerror === 'function') {
          this.onerror({ target: this });
        }
      });
    }
  }

  class MockIDBObjectStore {
    constructor(name, keyPath = 'id') {
      this.name = name;
      this.keyPath = keyPath;
      this._records = new Map();
      this.indexes = new Map();
    }

    _clone(val) {
      if (val === undefined) return undefined;
      try {
        if (typeof structuredClone === 'function') {
          return structuredClone(val);
        }
      } catch (_) {}
      return JSON.parse(JSON.stringify(val));
    }

    get(key) {
      const req = new MockIDBRequest();
      const val = this._records.get(String(key));
      req._resolve(val ? this._clone(val) : undefined);
      return req;
    }

    getAll() {
      const req = new MockIDBRequest();
      const items = Array.from(this._records.values()).map(v => this._clone(v));
      req._resolve(items);
      return req;
    }

    put(value, optionalKey) {
      const req = new MockIDBRequest();
      const key = optionalKey !== undefined ? String(optionalKey) : String(value[this.keyPath]);
      this._records.set(key, this._clone(value));
      req._resolve(key);
      return req;
    }

    add(value, optionalKey) {
      const key = optionalKey !== undefined ? String(optionalKey) : String(value[this.keyPath]);
      const req = new MockIDBRequest();
      if (this._records.has(key)) {
        req._reject(new Error(`ConstraintError: Key ${key} already exists`));
      } else {
        this._records.set(key, this._clone(value));
        req._resolve(key);
      }
      return req;
    }

    delete(key) {
      const req = new MockIDBRequest();
      this._records.delete(String(key));
      req._resolve(undefined);
      return req;
    }

    clear() {
      const req = new MockIDBRequest();
      this._records.clear();
      req._resolve(undefined);
      return req;
    }

    count() {
      const req = new MockIDBRequest();
      req._resolve(this._records.size);
      return req;
    }

    createIndex(name, keyPath, options) {
      this.indexes.set(name, { keyPath, options });
    }
  }

  class MockIDBTransaction {
    constructor(db, storeNames, mode = 'readonly') {
      this.db = db;
      this.storeNames = Array.isArray(storeNames) ? storeNames : [storeNames];
      this.mode = mode;
      this.oncomplete = null;
      this.onerror = null;
      this.onabort = null;

      queueMicrotask(() => {
        if (typeof this.oncomplete === 'function') {
          this.oncomplete({ target: this });
        }
      });
    }

    objectStore(name) {
      return this.db._stores.get(name);
    }

    abort() {
      if (typeof this.onabort === 'function') {
        this.onabort({ target: this });
      }
    }
  }

  class MockIDBDatabase {
    constructor(name, version) {
      this.name = name;
      this.version = version;
      this._stores = new Map();
      this.objectStoreNames = {
        contains: (s) => this._stores.has(s),
        get length() { return this._stores.size; }
      };
    }

    createObjectStore(name, options = {}) {
      const store = new MockIDBObjectStore(name, options.keyPath || 'id');
      this._stores.set(name, store);
      return store;
    }

    transaction(storeNames, mode = 'readonly') {
      const names = Array.isArray(storeNames) ? storeNames : [storeNames];
      for (const name of names) {
        if (!this._stores.has(name)) {
          throw new Error(`NotFoundError: Object store "${name}" does not exist in database`);
        }
      }
      return new MockIDBTransaction(this, names, mode);
    }

    close() {}
  }

  class MockIDBFactory {
    constructor() {
      this._databases = new Map();
    }

    open(name, version = 1) {
      const req = new MockIDBRequest();
      queueMicrotask(() => {
        let db = this._databases.get(name);
        const oldVersion = db ? db.version : 0;
        const needsUpgrade = !db || version > oldVersion;

        if (!db) {
          db = new MockIDBDatabase(name, version);
          this._databases.set(name, db);
        } else {
          db.version = version;
        }

        req.result = db;

        if (needsUpgrade && typeof req.onupgradeneeded === 'function') {
          const upgradeEvent = {
            target: req,
            oldVersion,
            newVersion: version
          };
          req.onupgradeneeded(upgradeEvent);
        }

        req._resolve(db);
      });
      return req;
    }

    deleteDatabase(name) {
      const req = new MockIDBRequest();
      this._databases.delete(name);
      req._resolve(undefined);
      return req;
    }
  }

  // ===========================================================================
  // 5. MOCK FETCH & BACKEND ENDPOINT RESPONDER
  // ===========================================================================
  class MockFetch {
    constructor() {
      this.history = [];
      this.customHandlers = new Map();
      this.defaultLatencyMs = 0;
      this.simulatedServerState = {
        users: new Map(),
        tokens: new Map(),
        pendingRegistrations: new Map(),
        pendingLogins: new Map(),
        cloudLibrary: {
          playlists: [],
          liked_tracks: [],
          followed_artists: [],
          saved_albums: [],
          recently_played: [],
          deleted_items: [],
          revision: 1,
          server_time: Date.now() / 1000
        },
        vipPasses: new Map(),
        pendingResets: new Map()
      };
      this.tokenRefreshCounter = 0;
      this.auto401Threshold = 0;
    }

    reset() {
      this.history = [];
      this.customHandlers.clear();
      this.tokenRefreshCounter = 0;
      this.auto401Threshold = 0;
      this.simulatedServerState = {
        users: new Map(),
        tokens: new Map(),
        pendingRegistrations: new Map(),
        pendingLogins: new Map(),
        pendingResets: new Map(),
        cloudLibrary: {
          playlists: [],
          liked_tracks: [],
          followed_artists: [],
          saved_albums: [],
          recently_played: [],
          deleted_items: [],
          revision: 1,
          server_time: Date.now() / 1000
        },
        vipPasses: new Map()
      };
    }

    setHandler(pathPattern, handler) {
      this.customHandlers.set(pathPattern, handler);
    }

    async fetch(url, options = {}) {
      const entry = {
        url: String(url),
        method: options.method || 'GET',
        headers: options.headers || {},
        body: options.body ? (typeof options.body === 'string' ? JSON.parse(options.body) : options.body) : null,
        timestamp: Date.now()
      };
      this.history.push(entry);

      if (this.defaultLatencyMs > 0) {
        await new Promise(r => setTimeout(r, this.defaultLatencyMs));
      }

      // Check custom handler
      for (const [pattern, handler] of this.customHandlers.entries()) {
        const matches = typeof pattern === 'string' ? entry.url.includes(pattern) : pattern.test(entry.url);
        if (matches) {
          const res = await handler(entry);
          return this._createResponse(res.status || 200, res.body, res.headers, res.blob);
        }
      }

      // Default endpoint handlers
      const path = new URL(entry.url, 'https://api.example.com').pathname;

      // 1. Health check
      if (path === '/health') {
        return this._createResponse(200, { status: 'healthy', version: '2.5.0' });
      }

      // 2. Auth: Register
      if (path === '/api/auth/register') {
        const { username, email, password } = entry.body || {};
        if (!username || !email || !password) {
          return this._createResponse(400, { detail: 'Parametri registrazione mancanti' });
        }
        if (password.length < 8) {
          return this._createResponse(400, { detail: 'Password troppo breve (minimo 8 caratteri)' });
        }
        this.simulatedServerState.pendingRegistrations.set(username, { email, otp: '123456', attempts: 0 });
        return this._createResponse(200, {
          success: true,
          requires_verification: true,
          username,
          email
        });
      }

      // 3. Auth: Verify Registration
      if (path === '/api/auth/verify-registration') {
        const { username, code } = entry.body || {};
        const pending = this.simulatedServerState.pendingRegistrations.get(username);
        if (!pending) {
          return this._createResponse(400, { detail: 'Nessuna registrazione in sospeso trovata.' });
        }
        if (code !== pending.otp) {
          pending.attempts++;
          if (pending.attempts >= 5) {
            this.simulatedServerState.pendingRegistrations.delete(username);
            return this._createResponse(400, { detail: 'Tentativi esauriti. Registrazione annullata.' });
          }
          return this._createResponse(400, { detail: `Codice errato. Tentativi rimasti: ${5 - pending.attempts}` });
        }
        this.simulatedServerState.pendingRegistrations.delete(username);
        return this._createResponse(200, {
          success: true,
          token: 'mock_jwt_access_token_' + Date.now(),
          refresh_token: 'mock_jwt_refresh_token_' + Date.now(),
          user: { id: 'usr_1', username, email: pending.email, is_pro: false, account_tier: 'free' }
        });
      }

      // 4. Auth: Resend Registration Code
      if (path === '/api/auth/resend-registration-code') {
        return this._createResponse(200, { success: true, message: 'Nuovo codice inviato via email' });
      }

      // 5. Auth: Login
      if (path === '/api/auth/login') {
        const { username, password } = entry.body || {};
        if (password === 'wrong_password') {
          return this._createResponse(401, { detail: 'Credenziali non valide' });
        }
        const ticket = 'ticket_' + Math.random().toString(36).substring(2, 10);
        this.simulatedServerState.pendingLogins.set(ticket, { username, otp: '654321', attempts: 0 });
        return this._createResponse(200, {
          success: true,
          requires_2fa: true,
          login_ticket: ticket,
          email_masked: 'u***@example.com',
          username
        });
      }

      // 6. Auth: Verify Login OTP
      if (path === '/api/auth/verify-login') {
        const { login_ticket, code, otp_code } = entry.body || {};
        const inputOtp = code || otp_code;
        const pending = this.simulatedServerState.pendingLogins.get(login_ticket);
        if (!pending) {
          return this._createResponse(400, { detail: 'Ticket 2FA scaduto o non valido.' });
        }
        if (inputOtp !== pending.otp) {
          pending.attempts++;
          if (pending.attempts >= 5) {
            this.simulatedServerState.pendingLogins.delete(login_ticket);
            return this._createResponse(400, { detail: 'Troppi tentativi errati. Ticket invalidato.' });
          }
          return this._createResponse(400, { detail: `Codice errato. Tentativi rimasti: ${5 - pending.attempts}` });
        }
        this.simulatedServerState.pendingLogins.delete(login_ticket);
        return this._createResponse(200, {
          success: true,
          token: 'mock_jwt_access_token_' + Date.now(),
          refresh_token: 'mock_jwt_refresh_token_' + Date.now(),
          user: { id: 'usr_1', username: pending.username, is_pro: false, account_tier: 'free' }
        });
      }

      // 6b. Auth: Resend Login Code
      if (path === '/api/auth/resend-login-code') {
        return this._createResponse(200, { success: true, message: 'Nuovo codice 2FA inviato via email' });
      }

      // 6c. Auth: Forgot Password
      if (path === '/api/auth/forgot-password') {
        const { identifier } = entry.body || {};
        if (!identifier) {
          return this._createResponse(400, { detail: 'Parametro identificatore mancante' });
        }
        this.simulatedServerState.pendingResets.set(identifier.toLowerCase(), { otp: '123456', attempts: 0 });
        return this._createResponse(200, { success: true, message: 'Codice di recupero inviato via email' });
      }

      // 6d. Auth: Verify Reset Code
      if (path === '/api/auth/verify-reset-code') {
        const { identifier, code } = entry.body || {};
        const pending = this.simulatedServerState.pendingResets.get((identifier || '').toLowerCase());
        if (!pending || String(code).trim() !== pending.otp) {
          return this._createResponse(400, { detail: 'Codice di verifica non valido o scaduto' });
        }
        return this._createResponse(200, { success: true, reset_token: 'mock_reset_token_valid_' + Date.now() });
      }

      // 6e. Auth: Reset Password
      if (path === '/api/auth/reset-password') {
        const { reset_token, new_password } = entry.body || {};
        if (!reset_token || !reset_token.startsWith('mock_reset_token_')) {
          return this._createResponse(400, { detail: 'Token di ripristino non valido' });
        }
        if (!new_password || new_password.length < 8) {
          return this._createResponse(400, { detail: 'La password deve contenere almeno 8 caratteri' });
        }
        return this._createResponse(200, {
          success: true,
          token: 'mock_jwt_access_token_reset_' + Date.now(),
          refresh_token: 'mock_jwt_refresh_token_reset_' + Date.now(),
          user: { id: 'usr_reset', username: 'recovered_user', is_pro: false, account_tier: 'free' }
        });
      }

      // 7. Auth: Refresh Token
      if (path === '/api/auth/refresh') {
        this.tokenRefreshCounter++;
        const { refresh_token } = entry.body || {};
        if (!refresh_token || refresh_token === 'invalid_or_expired') {
          return this._createResponse(401, { detail: 'Sessione scaduta: effettua di nuovo l\'accesso' });
        }
        return this._createResponse(200, {
          success: true,
          token: 'mock_jwt_access_token_refreshed_' + this.tokenRefreshCounter,
          refresh_token: 'mock_jwt_refresh_token_refreshed_' + this.tokenRefreshCounter,
          user: { id: 'usr_1', username: 'testuser', is_pro: false, account_tier: 'free' }
        });
      }

      // 8. Auth: Redeem Pro
      if (path === '/api/auth/redeem_pro' || path === '/api/user/redeem_pro') {
        const { code } = entry.body || {};
        if (!code) {
          return this._createResponse(400, { detail: 'Codice licenza mancante' });
        }
        const validMasterCodes = [
          'SONORA-VIP-2026-PREMIUM-LIFETIME-ACCESS',
          'SONORA-PRO-DEV-MASTER-ACTIVATION-KEY',
          'SONORA-VIP-2026',
          'SONORA-PRO-DEV',
          'SONORA-PREMIUM-LIFETIME'
        ];
        if (validMasterCodes.includes(code) || code.startsWith('SONORA-PRO-')) {
          return this._createResponse(200, {
            success: true,
            isPro: true,
            user: { id: 'usr_1', username: 'testuser', is_pro: true, account_tier: 'pro' },
            message: 'Sonora Pro attivato con successo a vita!'
          });
        }
        if (code === 'SONORA-ALREADY-USED') {
          return this._createResponse(403, { detail: 'Questo codice di licenza è già stato utilizzato da un altro account.' });
        }
        return this._createResponse(400, { detail: 'Codice di licenza non valido o inesistente.' });
      }

      // 9. VIP Pass Claim
      if (path === '/api/user/vip-pass/claim') {
        return this._createResponse(200, {
          success: true,
          is_permanent_pro: false,
          vip_expiry: Date.now() + 3600000,
          remaining_seconds: 3600
        });
      }

      // 10. VIP Pass Status
      if (path === '/api/user/vip-pass/status') {
        return this._createResponse(200, {
          is_active: true,
          can_claim_today: false,
          remaining_seconds: 3500,
          next_reset_utc: '2026-09-17T00:00:00Z'
        });
      }

      // 11. Stream URL Resolution
      if (path === '/api/stream') {
        const urlObj = new URL(entry.url, 'https://api.example.com');
        const id = urlObj.searchParams.get('id') || 'track_123';
        const title = urlObj.searchParams.get('title') || 'Test Track';
        const artist = urlObj.searchParams.get('artist') || 'Test Artist';
        const duration = parseInt(urlObj.searchParams.get('duration') || '180', 10);

        const exp = Math.floor(Date.now() / 1000) + 300;
        return this._createResponse(200, {
          streamUrl: `https://api.example.com/api/audio?id=${id}&exp=${exp}&sig=mock_hmac_signature_999`,
          loudness_lufs: -14.5,
          true_peak_dbtp: -0.8,
          bitrate: 320,
          duration
        });
      }

      // 12. Audio Range Streaming (HTTP 206)
      if (path === '/api/audio') {
        const rangeHeader = entry.headers['Range'] || entry.headers['range'];
        const totalSize = 5242880; // 5 MB
        let start = 0;
        let end = 262143; // 256 KB chunk
        if (rangeHeader && rangeHeader.startsWith('bytes=')) {
          const parts = rangeHeader.replace('bytes=', '').split('-');
          start = parseInt(parts[0], 10) || 0;
          if (parts[1]) end = parseInt(parts[1], 10);
          else end = Math.min(start + 262143, totalSize - 1);
        }
        return this._createResponse(206, 'MOCK_AUDIO_STREAM_BINARY_BYTES', {
          'Content-Range': `bytes ${start}-${end}/${totalSize}`,
          'Accept-Ranges': 'bytes',
          'Content-Type': 'audio/mp4',
          'Content-Length': String(end - start + 1)
        });
      }

      // 13. Charts
      if (path === '/api/explore/charts') {
        const urlObj = new URL(entry.url, 'https://api.example.com');
        const country = urlObj.searchParams.get('country') || 'IT';
        const tracks = Array.from({ length: 50 }, (_, i) => ({
          id: `dz_${100000 + i}`,
          title: `Canzone ${country} #${i + 1}`,
          artist: `Artista ${i + 1}`,
          album: `Album ${i + 1}`,
          coverUrl: 'https://cdn-images.dzcdn.net/cover.jpg',
          durationSeconds: 180 + i * 2,
          rank: i + 1
        }));
        return this._createResponse(200, {
          country,
          limit: 50,
          total: 50,
          updatedAt: Date.now() / 1000,
          tracks
        });
      }

      // 14. Library Sync (GET)
      if (path === '/api/user/sync_library' && entry.method === 'GET') {
        return this._createResponse(200, this.simulatedServerState.cloudLibrary);
      }

      // 15. Library Sync (POST)
      if (path === '/api/user/sync_library' && entry.method === 'POST') {
        const payload = entry.body || {};
        this.simulatedServerState.cloudLibrary.revision++;
        this.simulatedServerState.cloudLibrary.playlists = payload.playlists || [];
        this.simulatedServerState.cloudLibrary.liked_tracks = payload.liked_tracks || [];
        this.simulatedServerState.cloudLibrary.deleted_items = payload.deleted_items || [];
        return this._createResponse(200, {
          success: true,
          revision: this.simulatedServerState.cloudLibrary.revision,
          playlists: this.simulatedServerState.cloudLibrary.playlists,
          liked_tracks: this.simulatedServerState.cloudLibrary.liked_tracks,
          deleted_items: this.simulatedServerState.cloudLibrary.deleted_items
        });
      }

      // 15b. Delta Sync (POST)
      if ((path === '/api/user/sync_delta' || path === '/api/user/delta_sync') && entry.method === 'POST') {
        const payload = entry.body || {};
        const mutations = Array.isArray(payload.mutations) ? payload.mutations : [];
        const applied = [];
        if (!this.simulatedServerState.syncEvents) {
          this.simulatedServerState.syncEvents = [];
        }
        for (const m of mutations) {
          this.simulatedServerState.cloudLibrary.revision++;
          const rev = this.simulatedServerState.cloudLibrary.revision;
          applied.push(m.mutation_id);
          const ev = {
            revision: rev,
            action: m.action,
            mutation_id: m.mutation_id,
            timestamp: m.timestamp || Date.now() / 1000,
            payload: m.payload || {}
          };
          this.simulatedServerState.syncEvents.push(ev);

          const p = m.payload || {};
          if (m.action === 'LIKE_TRACK' && p.track) {
            const list = this.simulatedServerState.cloudLibrary.liked_tracks || [];
            if (!list.some(t => t.id === p.track.id)) list.push(p.track);
            this.simulatedServerState.cloudLibrary.liked_tracks = list;
          } else if (m.action === 'UNLIKE_TRACK') {
            const tid = p.track_id || p.track?.id;
            this.simulatedServerState.cloudLibrary.liked_tracks = (this.simulatedServerState.cloudLibrary.liked_tracks || []).filter(t => t.id !== tid);
          } else if (m.action === 'CREATE_PLAYLIST' && p.playlist) {
            const pls = this.simulatedServerState.cloudLibrary.playlists || [];
            const idx = pls.findIndex(pl => pl.id === p.playlist.id);
            if (idx >= 0) pls[idx] = p.playlist; else pls.push(p.playlist);
            this.simulatedServerState.cloudLibrary.playlists = pls;
          } else if (m.action === 'DELETE_PLAYLIST') {
            const pid = p.playlist_id || p.playlist?.id;
            this.simulatedServerState.cloudLibrary.playlists = (this.simulatedServerState.cloudLibrary.playlists || []).filter(pl => pl.id !== pid);
          }
        }
        return this._createResponse(200, {
          success: true,
          current_revision: this.simulatedServerState.cloudLibrary.revision,
          revision: this.simulatedServerState.cloudLibrary.revision,
          applied_mutations: applied,
          ignored_mutations: [],
          require_full_sync: false
        });
      }

      // 15c. Delta Sync (GET)
      if ((path === '/api/user/sync_delta' || path === '/api/user/delta_sync') && entry.method === 'GET') {
        const urlObj = new URL(entry.url, 'https://api.example.com');
        const sinceRev = parseInt(urlObj.searchParams.get('since_revision') || '0', 10);
        if (!this.simulatedServerState.syncEvents) {
          this.simulatedServerState.syncEvents = [];
        }
        const events = this.simulatedServerState.syncEvents.filter(e => e.revision > sinceRev);
        return this._createResponse(200, {
          success: true,
          current_revision: this.simulatedServerState.cloudLibrary.revision,
          revision: this.simulatedServerState.cloudLibrary.revision,
          require_full_sync: false,
          events
        });
      }

      // 16. Playlist Import URL
      if (path === '/api/playlist/import_url') {
        const { url: importUrl } = entry.body || {};
        if (!importUrl) {
          return this._createResponse(400, { detail: 'URL playlist mancante' });
        }
        return this._createResponse(200, {
          title: 'Playlist Importata da ' + importUrl.split('/')[2],
          coverUrl: 'https://cdn.example.com/playlist_cover.jpg',
          trackCount: 3,
          tracks: [
            { id: 'imp_1', title: 'Imported Song 1', artist: 'Artist A', durationSeconds: 210 },
            { id: 'imp_2', title: 'Imported Song 2', artist: 'Artist B', durationSeconds: 195 },
            { id: 'imp_3', title: 'Imported Song 3', artist: 'Artist C', durationSeconds: 240 }
          ]
        });
      }

      // Default 404
      return this._createResponse(404, { detail: `Endpoint non trovato: ${path}` });
    }

    _createResponse(status, body, headers = {}, customBlob = null) {
      const isJson = typeof body === 'object' && body !== null;
      const textBody = isJson ? JSON.stringify(body) : String(body);
      const resHeaders = {
        'Content-Type': isJson ? 'application/json' : 'text/plain',
        ...headers
      };

      return {
        status,
        ok: status >= 200 && status < 300,
        headers: {
          get: (name) => resHeaders[name] || resHeaders[name.toLowerCase()] || null,
          has: (name) => name in resHeaders || name.toLowerCase() in resHeaders
        },
        text: async () => textBody,
        json: async () => JSON.parse(textBody),
        blob: async () => {
          if (typeof customBlob === 'function') return customBlob();
          if (customBlob) return customBlob;
          if (typeof Blob !== 'undefined') {
            return new Blob([textBody], { type: resHeaders['Content-Type'] || 'application/octet-stream' });
          }
          return { size: Buffer.byteLength(textBody) };
        }
      };
    }
  }

  // ===========================================================================
  // 6. MEDIASESSION MOCK
  // ===========================================================================
  class MockMediaMetadata {
    constructor(init = {}) {
      this.title = init.title || '';
      this.artist = init.artist || '';
      this.album = init.album || '';
      this.artwork = init.artwork || [];
    }
  }

  class MockMediaSession {
    constructor() {
      this.metadata = null;
      this.playbackState = 'none';
      this.actionHandlers = new Map();
      this.positionState = null;
    }

    setActionHandler(action, handler) {
      if (handler) {
        this.actionHandlers.set(action, handler);
      } else {
        this.actionHandlers.delete(action);
      }
    }

    setPositionState(state) {
      this.positionState = state;
    }
  }

  // ===========================================================================
  // 7. YOUTUBE IFRAME PLAYER API MOCK
  // ===========================================================================
  class MockYTPlayer {
    constructor(elementId, config = {}) {
      this.elementId = elementId;
      this.config = config;
      this.videoId = config.videoId || '';
      this.volume = 100;
      this.muted = false;
      this.currentTime = 0;
      this.duration = 210;
      this.state = -1; // UNSTARTED
      this.events = config.events || {};

      if (typeof this.events.onReady === 'function') {
        try {
          this.events.onReady({ target: this });
        } catch (_) {}
      }
    }

    loadVideoById(options) {
      if (typeof options === 'string') {
        this.videoId = options;
      } else if (options && options.videoId) {
        this.videoId = options.videoId;
        if (options.startSeconds !== undefined) {
          this.currentTime = options.startSeconds;
        }
      }
      this.state = 1; // PLAYING
      if (typeof this.events.onStateChange === 'function') {
        this.events.onStateChange({ data: 1 });
      }
    }

    cueVideoById(options) {
      if (typeof options === 'string') {
        this.videoId = options;
      } else if (options && options.videoId) {
        this.videoId = options.videoId;
      }
      this.state = 5; // CUED
      if (typeof this.events.onStateChange === 'function') {
        this.events.onStateChange({ data: 5 });
      }
    }

    playVideo() {
      this.state = 1; // PLAYING
      if (typeof this.events.onStateChange === 'function') {
        this.events.onStateChange({ data: 1 });
      }
    }

    pauseVideo() {
      this.state = 2; // PAUSED
      if (typeof this.events.onStateChange === 'function') {
        this.events.onStateChange({ data: 2 });
      }
    }

    stopVideo() {
      this.state = 0; // ENDED
      this.currentTime = 0;
      if (typeof this.events.onStateChange === 'function') {
        this.events.onStateChange({ data: 0 });
      }
    }

    seekTo(seconds, allowSeekAhead) {
      this.currentTime = seconds;
    }

    setVolume(volume) {
      this.volume = Math.max(0, Math.min(100, volume));
    }

    getVolume() {
      return this.volume;
    }

    mute() {
      this.muted = true;
    }

    unMute() {
      this.muted = false;
    }

    isMuted() {
      return this.muted;
    }

    getCurrentTime() {
      return this.currentTime;
    }

    getDuration() {
      return this.duration;
    }

    getPlayerState() {
      return this.state;
    }
  }

  const MockYT = {
    Player: MockYTPlayer,
    PlayerState: {
      UNSTARTED: -1,
      ENDED: 0,
      PLAYING: 1,
      PAUSED: 2,
      BUFFERING: 3,
      CUED: 5
    }
  };

  // ===========================================================================
  // 7. BROADCAST CHANNEL MOCK
  // ===========================================================================
  class MockBroadcastChannel {
    static _channels = new Map(); // channelName -> Set<MockBroadcastChannel>

    static reset() {
      for (const [, set] of MockBroadcastChannel._channels.entries()) {
        for (const ch of set) {
          ch.closed = true;
          ch._listeners.clear();
          ch.onmessage = null;
        }
      }
      MockBroadcastChannel._channels.clear();
    }

    constructor(name) {
      this.name = String(name);
      this.closed = false;
      this.onmessage = null;
      this.onmessageerror = null;
      this._listeners = new Map();

      if (!MockBroadcastChannel._channels.has(this.name)) {
        MockBroadcastChannel._channels.set(this.name, new Set());
      }
      MockBroadcastChannel._channels.get(this.name).add(this);
    }

    postMessage(message) {
      if (this.closed) {
        throw new Error("Failed to execute 'postMessage' on 'BroadcastChannel': Channel is closed");
      }
      const instances = MockBroadcastChannel._channels.get(this.name);
      if (!instances) return;

      const clonedData = typeof structuredClone === 'function'
        ? structuredClone(message)
        : JSON.parse(JSON.stringify(message));

      const defer = typeof queueMicrotask === 'function' ? queueMicrotask : (fn) => setTimeout(fn, 0);

      for (const instance of instances) {
        if (instance !== this && !instance.closed) {
          defer(() => {
            if (instance.closed) return;
            const event = {
              data: clonedData,
              origin: 'http://localhost',
              target: instance,
              type: 'message'
            };
            if (typeof instance.onmessage === 'function') {
              try {
                instance.onmessage(event);
              } catch (e) {
                console.error('[MockBroadcastChannel] Error in onmessage:', e);
              }
            }
            const listeners = instance._listeners.get('message');
            if (listeners) {
              for (const listener of [...listeners]) {
                try {
                  listener.call(instance, event);
                } catch (e) {
                  console.error('[MockBroadcastChannel] Error in event listener:', e);
                }
              }
            }
          });
        }
      }
    }

    addEventListener(type, callback) {
      if (!this._listeners.has(type)) {
        this._listeners.set(type, new Set());
      }
      this._listeners.get(type).add(callback);
    }

    removeEventListener(type, callback) {
      const listeners = this._listeners.get(type);
      if (listeners) {
        listeners.delete(callback);
      }
    }

    close() {
      this.closed = true;
      const instances = MockBroadcastChannel._channels.get(this.name);
      if (instances) {
        instances.delete(this);
        if (instances.size === 0) {
          MockBroadcastChannel._channels.delete(this.name);
        }
      }
      this._listeners.clear();
      this.onmessage = null;
    }
  }

  // ===========================================================================
  // 8. ENVIRONMENT BOOTSTRAPPER
  // ===========================================================================
  function setupMockEnvironment(targetGlobal = globalThis) {
    targetGlobal.AudioContext = MockAudioContext;
    targetGlobal.webkitAudioContext = MockAudioContext;
    targetGlobal.AudioParam = MockAudioParam;
    targetGlobal.AudioNode = MockAudioNode;
    targetGlobal.GainNode = MockGainNode;
    targetGlobal.BiquadFilterNode = MockBiquadFilterNode;
    targetGlobal.DynamicsCompressorNode = MockDynamicsCompressorNode;
    targetGlobal.AnalyserNode = MockAnalyserNode;
    targetGlobal.ChannelSplitterNode = MockChannelSplitterNode;
    targetGlobal.ChannelMergerNode = MockChannelMergerNode;
    targetGlobal.DelayNode = MockDelayNode;
    targetGlobal.MediaElementAudioSourceNode = MockMediaElementAudioSourceNode;
    targetGlobal.Audio = MockAudioElement;
    targetGlobal.HTMLAudioElement = MockAudioElement;

    if (!targetGlobal.localStorage) {
      targetGlobal.localStorage = new MockStorage();
    }
    if (!targetGlobal.sessionStorage) {
      targetGlobal.sessionStorage = new MockStorage();
    }

    targetGlobal.indexedDB = new MockIDBFactory();
    targetGlobal.MediaMetadata = MockMediaMetadata;

    if (!targetGlobal.navigator) {
      targetGlobal.navigator = {};
    }
    targetGlobal.navigator.mediaSession = new MockMediaSession();
    targetGlobal.navigator.onLine = true;

    function _createMockElement(tag = 'div', id = '') {
      const _attrs = new Map();
      const _classes = new Set();
      return {
        id: id || '',
        tagName: (tag || 'DIV').toUpperCase(),
        style: {},
        textContent: '',
        _html: '',
        get innerHTML() { return this._html; },
        set innerHTML(val) { this._html = val; },
        children: [],
        appendChild(c) { this.children.push(c); return c; },
        removeChild(c) {
          const idx = this.children.indexOf(c);
          if (idx >= 0) this.children.splice(idx, 1);
          return c;
        },
        setAttribute(k, v) { _attrs.set(k, String(v)); },
        getAttribute(k) { return _attrs.has(k) ? _attrs.get(k) : null; },
        removeAttribute(k) { _attrs.delete(k); },
        hasAttribute(k) { return _attrs.has(k); },
        classList: {
          _classes,
          add(c) { _classes.add(c); },
          remove(c) { _classes.delete(c); },
          toggle(c, f) {
            if (f === undefined) {
              if (_classes.has(c)) _classes.delete(c);
              else _classes.add(c);
            } else if (f) _classes.add(c);
            else _classes.delete(c);
          },
          contains(c) { return _classes.has(c); }
        },
        _listeners: new Map(),
        addEventListener: function(event, fn) {
          if (!this._listeners.has(event)) this._listeners.set(event, []);
          this._listeners.get(event).push(fn);
        },
        removeEventListener: function(event, fn) {
          if (!this._listeners.has(event)) return;
          this._listeners.set(event, this._listeners.get(event).filter(f => f !== fn));
        },
        dispatchEvent: function(evt) {
          const type = typeof evt === 'string' ? evt : (evt && evt.type) || '';
          const handlers = this._listeners.get(type) || [];
          for (const h of handlers) h(evt);
          return true;
        },
        value: '',
        focus: function() {},
        select: function() {},
        click: function() {
          this.dispatchEvent({ type: 'click' });
        },
        querySelectorAll: function(sel) {
          if (sel.includes('queue-index')) {
            const matches = (this._html || '').match(/data-queue-index="(\d+)"/g) || [];
            return matches.map((m) => {
              const idx = m.match(/\d+/)[0];
              const el = _createMockElement('div');
              el.setAttribute('data-queue-index', idx);
              return el;
            });
          }
          if (sel.includes('playlist-index')) {
            const matches = (this._html || '').match(/data-playlist-index="(\d+)"/g) || [];
            return matches.map((m) => {
              const idx = m.match(/\d+/)[0];
              const el = _createMockElement('div');
              el.setAttribute('data-playlist-index', idx);
              return el;
            });
          }
          return [];
        }
      };
    }

    if (!targetGlobal.document) {
      targetGlobal.document = {
        createElement: (tag) => {
          if (tag.toLowerCase() === 'audio') return new MockAudioElement();
          if (tag.toLowerCase() === 'canvas') {
            return {
              width: 300,
              height: 150,
              style: {},
              getContext: () => ({
                clearRect: () => {},
                fillRect: () => {},
                beginPath: () => {},
                moveTo: () => {},
                lineTo: () => {},
                stroke: () => {},
                fill: () => {},
                arc: () => {},
                roundRect: () => {},
                createLinearGradient: () => ({ addColorStop: () => {} }),
                shadowBlur: 0,
                shadowColor: ''
              })
            };
          }
          return _createMockElement(tag);
        },
        head: { appendChild: () => {} },
        body: { appendChild: () => {}, classList: { add: () => {}, remove: () => {} } },
        _elements: {},
        getElementById: function(id) {
          if (!this._elements[id]) {
            this._elements[id] = _createMockElement('div', id);
          }
          return this._elements[id];
        },
        querySelector: function(sel) {
          return null;
        },
        querySelectorAll: function(sel) {
          return [];
        },
        addEventListener: () => {},
        removeEventListener: () => {}
      };
    }

    if (!targetGlobal.alert) targetGlobal.alert = () => {};
    if (!targetGlobal.confirm) targetGlobal.confirm = () => true;
    if (!targetGlobal.prompt) targetGlobal.prompt = () => '';

    if (!targetGlobal.location) {
      targetGlobal.location = { origin: 'http://localhost:3000', href: 'http://localhost:3000/' };
    }

    if (!targetGlobal.window) {
      targetGlobal.window = targetGlobal;
    }
    if (!targetGlobal.window.addEventListener) {
      targetGlobal.window.addEventListener = () => {};
      targetGlobal.window.removeEventListener = () => {};
    }
    if (!targetGlobal.window.location) {
      targetGlobal.window.location = targetGlobal.location;
    }

    targetGlobal.YT = MockYT;
    targetGlobal.window.YT = MockYT;

    targetGlobal.BroadcastChannel = MockBroadcastChannel;
    if (targetGlobal.window) {
      targetGlobal.window.BroadcastChannel = MockBroadcastChannel;
    }

    const mockFetchInstance = new MockFetch();
    targetGlobal.fetch = mockFetchInstance.fetch.bind(mockFetchInstance);
    targetGlobal.mockFetch = mockFetchInstance;

    return {
      audioContext: MockAudioContext,
      indexedDB: targetGlobal.indexedDB,
      fetch: mockFetchInstance,
      localStorage: targetGlobal.localStorage,
      YT: MockYT,
      BroadcastChannel: MockBroadcastChannel
    };
  }

  const exportObj = {
    setupMockEnvironment,
    MockAudioContext,
    MockAudioElement,
    MockIDBFactory,
    MockFetch,
    MockStorage,
    MockMediaSession,
    MockYT,
    MockYTPlayer,
    MockBroadcastChannel
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = exportObj;
  }
  if (typeof global !== 'undefined') {
    global.MockEnv = exportObj;
  }
})(typeof window !== 'undefined' ? window : globalThis);
