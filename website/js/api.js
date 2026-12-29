/**
 * Sonora Web Player — High-Performance API Client & Authentication Engine
 * File: website/js/api.js
 * 
 * Production-ready API client conforming 100% to PROJECT.md § Interface Contracts.
 * Features:
 * - Mandatory X-API-Key injection from runtime config (globalThis.SONORA_API_KEY)
 * - Target Base URL: https://api.example.com
 * - Bearer JWT state management (24h Access Token, 30d Refresh Token)
 * - Transparent 401 Interceptor with Concurrency-Safe Refresh Mutex
 * - 2FA Registration flow: register, verifyRegistration, resendRegistrationCode
 * - Sonora Pro: redeemPro (/api/auth/redeem_pro), claimDailyVip, getVipStatus
 * - Charts: getCharts (Deezer IT 1116187241 / Global 3155776842)
 * - Search: search (tracks, albums, artists)
 * - Cloud Library Sync: read-before-write syncLibrary and readCloudLibrary
 * - Universal Playlist URL Import: importExternalUrl
 */

class ApiError extends Error {
  constructor(message, status = 0, detail = null, data = null) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.detail = detail || message;
    this.data = data;
    this.ok = false;
  }
}

class SessionExpiredError extends ApiError {
  constructor(message = "Sessione scaduta: effettua di nuovo l'accesso.") {
    super(message, 401, message);
    this.name = 'SessionExpiredError';
  }
}

class ApiClient {
  constructor(baseUrl = null, apiKey = null) {
    if (baseUrl && typeof baseUrl === 'object') {
      apiKey = baseUrl.apiKey;
      baseUrl = baseUrl.baseUrl;
    }
    let resolvedBase = baseUrl;
    if (!resolvedBase && typeof document !== 'undefined' && typeof document.querySelector === 'function') {
      const metaBase = document.querySelector('meta[name="sonora-api-base"]');
      if (metaBase && metaBase.content && metaBase.content.trim()) {
        resolvedBase = metaBase.content.trim();
      }
    }
    if (!resolvedBase && typeof window !== 'undefined' && window.SONORA_API_BASE) {
      resolvedBase = window.SONORA_API_BASE;
    }
    this.baseUrl = (resolvedBase || (typeof globalThis !== 'undefined' && globalThis.SONORA_API_BASE) || 'https://api.example.com').replace(/\/+$/, '');

    let resolvedKey = apiKey;
    if (resolvedKey === null || resolvedKey === undefined) {
      if (typeof document !== 'undefined' && typeof document.querySelector === 'function') {
        const metaKey = document.querySelector('meta[name="sonora-api-key"]');
        if (metaKey && metaKey.content && metaKey.content.trim()) {
          resolvedKey = metaKey.content.trim();
        }
      }
      if (!resolvedKey && typeof window !== 'undefined' && window.SONORA_API_KEY) {
        resolvedKey = window.SONORA_API_KEY;
      }
      if (!resolvedKey && typeof globalThis !== 'undefined' && globalThis.SONORA_API_KEY) {
        resolvedKey = globalThis.SONORA_API_KEY;
      }
    }
    this.apiKey = (resolvedKey !== undefined && resolvedKey !== null)
      ? String(resolvedKey).trim()
      : '';

    // Storage keys (supporting both contract reference and explorer keys)
    this.storageKeyToken = 'sonora_auth_token';
    this.storageKeyRefresh = 'sonora_refresh_token';
    this.storageKeyUser = 'sonora_auth_user';
    this.storageKeyTokenAlt = 'sonora_access_token';
    this.storageKeyUserAlt = 'sonora_user_profile';
    this.storageKeyDeviceId = 'sonora_device_id';

    // In-memory token & profile cache
    this.token = null;
    this.refreshTokenValue = null;
    this.user = null;
    this.loginTicket = null;
    this.deviceId = null;

    // Multi-step auth memory
    this.pendingRegistration = null; // { username, email }
    this.pendingLogin = null;        // { loginTicket, emailMasked, username }

    // Concurrency-Safe 401 Refresh Mutex
    this.refreshPromise = null;

    // Event listeners
    this._listeners = {
      authChange: new Set(),
      sessionExpired: new Set(),
      proUpdated: new Set()
    };

    // Initialize state from storage
    this._loadState();
  }

  // Alias getters & setters for token naming consistency
  get accessToken() {
    return this.token;
  }

  set accessToken(val) {
    this.token = val;
  }

  get refreshToken() {
    return this.refreshTokenValue;
  }

  set refreshToken(val) {
    this.refreshTokenValue = val;
  }

  // ===========================================================================
  // STORAGE & STATE MANAGEMENT
  // ===========================================================================

  _getStorage(key) {
    try {
      return typeof localStorage !== 'undefined' ? localStorage.getItem(key) : null;
    } catch (e) {
      return null;
    }
  }

  _setStorage(key, val) {
    try {
      if (typeof localStorage !== 'undefined') {
        if (val === null || val === undefined) {
          localStorage.removeItem(key);
        } else {
          localStorage.setItem(key, String(val));
        }
      }
    } catch (e) {}
  }

  _getJsonStorage(key) {
    const raw = this._getStorage(key);
    try {
      return raw ? JSON.parse(raw) : null;
    } catch (e) {
      return null;
    }
  }

  _generateDeviceId() {
    return 'web_' + (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID().replace(/-/g, '').slice(0, 16)
      : Math.random().toString(36).slice(2, 10) + Date.now().toString(36));
  }

  getDeviceId() {
    if (!this.deviceId || !String(this.deviceId).startsWith('web_')) {
      this.deviceId = this._getStorage(this.storageKeyDeviceId) || null;
      if (!this.deviceId || !String(this.deviceId).startsWith('web_')) {
        this.deviceId = this._generateDeviceId();
        this._setStorage(this.storageKeyDeviceId, this.deviceId);
      }
    }
    return this.deviceId;
  }

  _loadState() {
    this.token = this._getStorage(this.storageKeyToken) || this._getStorage(this.storageKeyTokenAlt) || null;
    this.refreshTokenValue = this._getStorage(this.storageKeyRefresh) || null;
    this.user = this._getJsonStorage(this.storageKeyUser) || this._getJsonStorage(this.storageKeyUserAlt) || null;

    this.deviceId = this._getStorage(this.storageKeyDeviceId) || null;
    if (!this.deviceId || !String(this.deviceId).startsWith('web_')) {
      this.deviceId = this._generateDeviceId();
      this._setStorage(this.storageKeyDeviceId, this.deviceId);
    }

    const rawReg = this._getStorage('sonora_pending_registration');
    this.pendingRegistration = rawReg ? JSON.parse(rawReg) : null;

    const rawLogin = this._getStorage('sonora_pending_login');
    this.pendingLogin = rawLogin ? JSON.parse(rawLogin) : null;
    if (this.pendingLogin && this.pendingLogin.loginTicket) {
      this.loginTicket = this.pendingLogin.loginTicket;
    }
  }

  _saveState() {
    this._setStorage(this.storageKeyToken, this.token);
    this._setStorage(this.storageKeyTokenAlt, this.token);
    this._setStorage(this.storageKeyRefresh, this.refreshTokenValue);

    const userJson = this.user ? JSON.stringify(this.user) : null;
    this._setStorage(this.storageKeyUser, userJson);
    this._setStorage(this.storageKeyUserAlt, userJson);

    if (this.pendingRegistration) {
      this._setStorage('sonora_pending_registration', JSON.stringify(this.pendingRegistration));
    } else {
      this._setStorage('sonora_pending_registration', null);
    }

    if (this.pendingLogin) {
      this._setStorage('sonora_pending_login', JSON.stringify(this.pendingLogin));
    } else {
      this._setStorage('sonora_pending_login', null);
    }
  }

  setTokens(token, refreshToken, user = null) {
    this.token = token && String(token).trim().length > 0 ? String(token).trim() : null;
    this.refreshTokenValue = refreshToken && String(refreshToken).trim().length > 0 ? String(refreshToken).trim() : null;
    if (user !== undefined) {
      this.user = user;
    }
    this._saveState();
    this._emit('authChange', { user: this.user, isAuthenticated: this.isAuthenticated() });
  }

  clearTokens() {
    this.token = null;
    this.refreshTokenValue = null;
    this.user = null;
    this.loginTicket = null;
    this.pendingRegistration = null;
    this.pendingLogin = null;
    this._saveState();
    this._emit('authChange', { user: null, isAuthenticated: false });
    this._emit('sessionExpired', null);
  }

  logout() {
    this.clearTokens();
  }

  async logoutAll() {
    try {
      await this.request('/api/auth/logout_all', { method: 'POST' });
    } catch (_) {}
    this.clearTokens();
  }

  setBaseUrl(url) {
    this.baseUrl = (url || 'https://api.example.com').replace(/\/+$/, '');
  }

  isAuthenticated() {
    return Boolean(this.token || this.refreshTokenValue);
  }

  isPro() {
    if (!this.user) return false;
    if (this.user.is_pro === true || this.user.isPro === true) return true;
    const tier = String(this.user.account_tier || this.user.accountTier || '').toLowerCase();
    if (['pro', 'lifetime', 'admin'].includes(tier)) return true;

    // Check active VIP Pass
    if (this.user.vip_expiry && typeof this.user.vip_expiry === 'number') {
      const nowSec = Date.now() / 1000;
      return this.user.vip_expiry > nowSec;
    }
    return false;
  }

  getUser() {
    return this.user;
  }

  async getCurrentUser() {
    try {
      const res = await this.request('/api/auth/me');
      if (res.status === 401) {
        this.clearTokens();
        return null;
      }
      const data = await res.json();
      const userData = (data && data.user) ? data.user : data;
      if (userData && (userData.id || userData.username)) {
        this.user = { ...(this.user || {}), ...userData };
        this._saveState();
        this._emit('authChange', { user: this.user, isAuthenticated: true });
        return this.user;
      } else {
        if (!this.refreshTokenValue) {
          this.clearTokens();
        }
        return null;
      }
    } catch (_) {
      if (!this.refreshTokenValue) {
        this.clearTokens();
      }
      return null;
    }
  }

  async getDevices() {
    const res = await this.request('/api/user/devices');
    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Impossibile recuperare i dispositivi');
    }
    return data;
  }

  async revokeDevice(deviceId) {
    if (!deviceId) throw new Error('Device ID richiesto');
    const res = await this.request(`/api/user/devices/${encodeURIComponent(deviceId)}`, {
      method: 'DELETE'
    });
    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Impossibile revocare il dispositivo');
    }
    return data;
  }

  async updateProfile(profileData = {}) {
    const payload = {};
    if (profileData.displayName !== undefined) payload.display_name = String(profileData.displayName || '').trim();
    if (profileData.display_name !== undefined) payload.display_name = String(profileData.display_name || '').trim();
    if (profileData.bio !== undefined) payload.bio = String(profileData.bio || '').trim();
    if (profileData.avatarUrl !== undefined) payload.avatar_url = String(profileData.avatarUrl || '').trim();
    if (profileData.avatar_url !== undefined) payload.avatar_url = String(profileData.avatar_url || '').trim();

    const res = await this.request('/api/user/profile', {
      method: 'POST',
      body: JSON.stringify(payload)
    });
    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Impossibile aggiornare il profilo');
    }

    if (this.user) {
      if (payload.display_name !== undefined) this.user.display_name = payload.display_name;
      if (payload.bio !== undefined) this.user.bio = payload.bio;
      if (payload.avatar_url !== undefined) this.user.avatar_url = payload.avatar_url;
      this._saveState();
      this._emit('authChange', { user: this.user, isAuthenticated: true });
    }
    return data;
  }

  async uploadAvatar(base64Image) {
    if (!base64Image || typeof base64Image !== 'string') {
      throw new Error('Immagine Base64 non valida');
    }
    const cleanB64 = base64Image.trim();
    const res = await this.request('/api/user/avatar', {
      method: 'POST',
      body: JSON.stringify({ avatar_base64: cleanB64 })
    });
    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Caricamento avatar fallito');
    }
    if (data && data.avatar_url && this.user) {
      this.user.avatar_url = data.avatar_url;
      this._saveState();
      this._emit('authChange', { user: this.user, isAuthenticated: true });
    }
    return data;
  }

  // ===========================================================================
  // EVENT SUBSCRIPTIONS
  // ===========================================================================

  on(event, callback) {
    if (this._listeners[event]) {
      this._listeners[event].add(callback);
    }
    return () => this.off(event, callback);
  }

  off(event, callback) {
    if (this._listeners[event]) {
      this._listeners[event].delete(callback);
    }
  }

  _emit(event, data) {
    if (this._listeners[event]) {
      for (const cb of this._listeners[event]) {
        try { cb(data); } catch (e) { console.error(`[ApiClient] Event ${event} listener error:`, e); }
      }
    }
    try {
      if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function') {
        window.dispatchEvent(new CustomEvent(`sonora:${event}`, { detail: data }));
      }
    } catch (_) {}
  }

  /**
   * Costruisce un Error semanticamente arricchito da una Response HTTP non-ok.
   * Per i 429 estrae l'header Retry-After (fallback 60s) così la UI può mostrare un countdown.
   */
  _httpError(res, data, fallbackMessage) {
    const detail = (data && (data.detail || data.message)) || fallbackMessage;
    const err = new Error(detail);
    err.status = res ? res.status : 0;
    if (res && res.status === 429) {
      let retryAfter = 0;
      try {
        if (res.headers && typeof res.headers.get === 'function') {
          retryAfter = parseInt(res.headers.get('Retry-After') || '', 10);
        } else if (res.headers && (res.headers['Retry-After'] || res.headers['retry-after'])) {
          retryAfter = parseInt(res.headers['Retry-After'] || res.headers['retry-after'], 10);
        }
      } catch (_) { retryAfter = 0; }
      err.retryAfter = (retryAfter > 0) ? retryAfter : 60;
    }
    return err;
  }

  // ===========================================================================
  // CORE FETCH & 401 INTERCEPTOR WITH CONCURRENCY MUTEX
  // ===========================================================================

  async request(endpoint, options = {}, isRetry = false) {
    const url = endpoint.startsWith('http')
      ? endpoint
      : `${this.baseUrl}${endpoint.startsWith('/') ? '' : '/'}${endpoint}`;

    const headers = {
      'Content-Type': 'application/json',
      ...(options.headers || {})
    };

    // Mandatory Global API Key
    if (!headers['X-API-Key'] && !headers['x-api-key'] && this.apiKey) {
      headers['X-API-Key'] = this.apiKey;
    }

    // Attach Bearer Access Token if present and not empty whitespace
    if (this.token && typeof this.token === 'string' && this.token.trim().length > 0) {
      if (!headers['Authorization'] && !headers['authorization']) {
        headers['Authorization'] = `Bearer ${this.token.trim()}`;
      }
    }

    // Handle JSON body serialization
    let body = options.body;
    if (body && typeof body === 'object' && typeof FormData !== 'undefined' && !(body instanceof FormData) && typeof Blob !== 'undefined' && !(body instanceof Blob)) {
      body = JSON.stringify(body);
    }

    const fetchOptions = {
      ...options,
      headers,
      body
    };

    let response;
    try {
      response = await fetch(url, fetchOptions);
    } catch (networkErr) {
      throw new ApiError(`Errore di rete o connessione assente: ${networkErr.message}`, 0, networkErr.message);
    }

    // Transparent HTTP 401 Interceptor with concurrency-safe refresh mutex
    const isAuthEndpoint = endpoint.includes('/auth/refresh') || endpoint.includes('/auth/login');
    if (response.status === 401 && this.refreshTokenValue && !isRetry && !isAuthEndpoint) {
      if (!this.refreshPromise) {
        this.refreshPromise = this.refreshAuthToken()
          .then((res) => {
            this.refreshPromise = null;
            return res;
          })
          .catch((err) => {
            this.refreshPromise = null;
            this.clearTokens();
            throw err;
          });
      }

      try {
        await this.refreshPromise;
        return this.request(endpoint, options, true);
      } catch (refreshErr) {
        return response;
      }
    }

    // If 401 occurs on an unauthenticated call, expired token, or refresh failed, ensure clean state
    if (response.status === 401 && (isAuthEndpoint || isRetry || !this.refreshTokenValue)) {
      if (endpoint.includes('/auth/refresh') || isRetry || !this.refreshTokenValue) {
        this.clearTokens();
      }
    }

    // Cache body once to support multiple res.json() calls and property passthrough
    try {
      const cloned = response.clone ? response.clone() : null;
      let cachedJson = null;
      let cachedText = null;

      const originalJson = response.json.bind(response);
      const originalText = response.text.bind(response);

      response.json = async () => {
        if (cachedJson !== null) return JSON.parse(JSON.stringify(cachedJson));
        try {
          cachedJson = await (cloned ? cloned.json() : originalJson());
          return JSON.parse(JSON.stringify(cachedJson));
        } catch (e) {
          return originalJson();
        }
      };

      response.text = async () => {
        if (cachedText !== null) return cachedText;
        try {
          cachedText = await (cloned ? cloned.text() : originalText());
          return cachedText;
        } catch (e) {
          return originalText();
        }
      };
    } catch (_) {}

    return response;
  }

  // ===========================================================================
  // REGISTRATION & 2FA EMAIL OTP FLOW (Feature 4)
  // ===========================================================================

  async register(username, email, password) {
    const cleanUsername = (username || '').trim().toLowerCase();
    const cleanEmail = (email || '').trim().toLowerCase();

    const res = await this.request('/api/auth/register', {
      method: 'POST',
      body: JSON.stringify({
        username: cleanUsername,
        email: cleanEmail,
        password: password,
        display_name: (username || '').trim(),
        device_id: this.deviceId
      })
    });

    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Registration failed');
    }

    if (data.requires_verification) {
      this.pendingRegistration = { username: cleanUsername, email: cleanEmail };
      this._saveState();
    } else if (data.token) {
      this.setTokens(data.token, data.refresh_token, data.user);
      this.pendingRegistration = null;
      this._saveState();
    }

    return data;
  }

  async verifyRegistration(usernameOrEmail, otpCode) {
    let resolvedUsername = (usernameOrEmail || '').trim().toLowerCase();
    if (resolvedUsername.includes('@') && this.pendingRegistration && this.pendingRegistration.email === resolvedUsername) {
      resolvedUsername = this.pendingRegistration.username;
    }

    const res = await this.request('/api/auth/verify-registration', {
      method: 'POST',
      body: JSON.stringify({
        username: resolvedUsername,
        code: (otpCode || '').trim(),
        device_id: this.deviceId
      })
    });

    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Registration verification failed');
    }

    if (data.token) {
      this.setTokens(data.token, data.refresh_token, data.user);
      this.pendingRegistration = null;
      this._saveState();
    }

    return data;
  }

  async resendRegistrationCode(usernameOrEmail) {
    let resolvedUsername = (usernameOrEmail || '').trim().toLowerCase();
    if (resolvedUsername.includes('@') && this.pendingRegistration && this.pendingRegistration.email === resolvedUsername) {
      resolvedUsername = this.pendingRegistration.username;
    }

    const res = await this.request('/api/auth/resend-registration-code', {
      method: 'POST',
      body: JSON.stringify({ username: resolvedUsername })
    });

    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Resend registration code failed');
    }

    return data;
  }

  // ===========================================================================
  // LOGIN 2FA FLOW (Feature 5)
  // ===========================================================================

  async login(usernameOrEmail, password) {
    const cleanIdentifier = (usernameOrEmail || '').trim().toLowerCase();

    const res = await this.request('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify({
        username: cleanIdentifier,
        password: password,
        device_id: this.deviceId
      })
    });

    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Login failed');
    }

    if (data.requires_2fa && data.login_ticket) {
      this.loginTicket = data.login_ticket;
      this.pendingLogin = {
        loginTicket: data.login_ticket,
        emailMasked: data.email_masked,
        username: data.username || cleanIdentifier
      };
      this._saveState();
    } else if (data.token) {
      this.setTokens(data.token, data.refresh_token, data.user);
      this.loginTicket = null;
      this.pendingLogin = null;
      this._saveState();
    }

    return data;
  }

  async verifyLogin(loginTicket, otpCode) {
    const ticket = (loginTicket || this.loginTicket || (this.pendingLogin && this.pendingLogin.loginTicket) || '').trim();
    const cleanCode = String(otpCode || '').replace(/\D/g, '').trim();

    const res = await this.request('/api/auth/verify-login', {
      method: 'POST',
      body: JSON.stringify({
        login_ticket: ticket,
        code: cleanCode,
        otp_code: cleanCode,
        device_id: this.deviceId
      })
    });

    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, '2FA verification failed');
    }

    if (data.token) {
      this.setTokens(data.token, data.refresh_token, data.user);
      this.loginTicket = null;
      this.pendingLogin = null;
      this._saveState();
    }

    return data;
  }

  async resendLoginCode(loginTicket) {
    const ticket = (loginTicket || this.loginTicket || (this.pendingLogin && this.pendingLogin.loginTicket) || '').trim();

    const res = await this.request('/api/auth/resend-login-code', {
      method: 'POST',
      body: JSON.stringify({ login_ticket: ticket })
    });

    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Resend login code failed');
    }

    return data;
  }

  // ===========================================================================
  // TOKEN REFRESH (Feature 3)
  // ===========================================================================

  async refreshAuthToken() {
    if (!this.refreshTokenValue) {
      throw new Error('No refresh token available');
    }

    const headers = {
      'Content-Type': 'application/json'
    };
    if (this.apiKey && String(this.apiKey).trim().length > 0) {
      headers['X-API-Key'] = String(this.apiKey).trim();
    }

    const res = await fetch(`${this.baseUrl}/api/auth/refresh`, {
      method: 'POST',
      headers,
      body: JSON.stringify({
        refresh_token: this.refreshTokenValue,
        device_id: this.getDeviceId()
      })
    });

    let data;
    try {
      data = await res.json();
    } catch (_) {
      data = { detail: 'Invalid refresh response' };
    }

    if (!res.ok || !data || !data.token) {
      this.clearTokens();
      throw this._httpError(res, data, 'Refresh token failed');
    }

    this.setTokens(data.token, data.refresh_token || this.refreshTokenValue, data.user || this.user);
    return data;
  }

  // ===========================================================================
  // PASSWORD RECOVERY (OTP FLOW)
  // ===========================================================================

  async forgotPassword(identifier) {
    const clean = (identifier || '').trim().toLowerCase();
    const res = await this.request('/api/auth/forgot-password', {
      method: 'POST',
      body: JSON.stringify({ identifier: clean })
    });
    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Errore invio codice di ripristino');
    }
    return data;
  }

  async verifyResetCode(identifier, code) {
    const cleanId = (identifier || '').trim().toLowerCase();
    const cleanCode = String(code || '').trim();
    const res = await this.request('/api/auth/verify-reset-code', {
      method: 'POST',
      body: JSON.stringify({ identifier: cleanId, code: cleanCode })
    });
    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Verifica codice fallita');
    }
    return data;
  }

  async resetPassword(resetToken, newPassword) {
    const res = await this.request('/api/auth/reset-password', {
      method: 'POST',
      body: JSON.stringify({ reset_token: resetToken, new_password: newPassword })
    });
    const data = await res.json();
    if (!res.ok) {
      throw this._httpError(res, data, 'Ripristino password fallito');
    }
    if (data.token) {
      this.setTokens(data.token, data.refresh_token, data.user);
    }
    return data;
  }

  // ===========================================================================
  // SONORA PRO & VIP PASS (Features 6 & 7)
  // ===========================================================================

  async redeemPro(code) {
    const cleanCode = (code || '').trim().toUpperCase();

    let res = await this.request('/api/auth/redeem_pro', {
      method: 'POST',
      body: JSON.stringify({ code: cleanCode })
    });

    if (res.status === 404) {
      res = await this.request('/api/user/redeem_pro', {
        method: 'POST',
        body: JSON.stringify({ code: cleanCode })
      });
    }

    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Redeem Pro failed');
    }

    if (!this.user) {
      this.user = { is_pro: true, account_tier: 'pro' };
    } else {
      this.user.is_pro = true;
      this.user.account_tier = 'pro';
      if (data.user) {
        this.user = { ...this.user, ...data.user, is_pro: true, account_tier: 'pro' };
      }
    }

    data.isPro = true;
    this._saveState();
    this._emit('proUpdated', { isPro: true, user: this.user });
    this._emit('authChange', { user: this.user, isAuthenticated: true });

    return data;
  }

  async claimDailyVip() {
    const res = await this.request('/api/user/vip-pass/claim', {
      method: 'POST'
    });

    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Claim VIP failed');
    }

    if (data.vip_expiry) {
      if (!this.user) {
        this.user = { vip_expiry: data.vip_expiry };
      } else {
        this.user.vip_expiry = data.vip_expiry;
      }
      this._saveState();
      this._emit('proUpdated', { isPro: this.isPro(), user: this.user });
    }

    return data;
  }

  async getVipStatus() {
    const res = await this.request('/api/user/vip-pass/status');
    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Get VIP status failed');
    }
    return data;
  }

  // ===========================================================================
  // STREAMING AUDIO SIGNING (< 25ms TTFB)
  // ===========================================================================

  async getStream(trackId, title = '', artist = '', duration = 0) {
    if (!trackId) {
      throw new Error('Parametro trackId mancante');
    }

    const durSec = parseInt(duration || 0, 10);
    const q = `${artist || ''} - ${title || ''}`.trim();

    const params = new URLSearchParams({
      id: trackId,
      title: title || '',
      artist: artist || '',
      duration: durSec ? String(durSec) : '0'
    });

    if (q && q !== '-') {
      params.set('q', q);
    }

    const res = await this.request(`/api/stream?${params.toString()}`);
    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Get stream URL failed');
    }

    return {
      id: data.id || trackId,
      videoId: data.videoId || data.yt_id || null,
      yt_id: data.yt_id || data.videoId || null,
      title: data.title || title,
      artist: data.artist || artist,
      duration: data.duration != null ? data.duration : durSec,
      streamUrl: data.streamUrl,
      directStreamUrl: data.directStreamUrl || data.streamUrl,
      bitrate: data.bitrate || 256,
      loudness_lufs: typeof data.loudness_lufs === 'number' ? data.loudness_lufs : null,
      true_peak_dbtp: typeof data.true_peak_dbtp === 'number' ? data.true_peak_dbtp : null,
      sample_rate_hz: data.sample_rate_hz || 44100,
      bit_depth: data.bit_depth || 16,
      channels: data.channels || 2
    };
  }

  // ===========================================================================
  // CHARTS & EXPLORE (DEEZER TOP 50 IT / GLOBAL)
  // ===========================================================================

  async getCharts(chartOrCountry = 'IT') {
    const str = String(chartOrCountry || 'IT').toUpperCase();
    const isGlobal = str === 'GLOBAL' || str === '3155776842';
    const countryCode = isGlobal ? 'GLOBAL' : 'IT';
    const deezerId = isGlobal ? '3155776842' : '1116187241';

    this._chartsCache = this._chartsCache || {};
    this._chartsInFlight = this._chartsInFlight || {};

    const now = Date.now();
    if (this._chartsCache[countryCode] && (now - this._chartsCache[countryCode].ts < 120000)) {
      return this._chartsCache[countryCode].tracks;
    }

    if (this._chartsInFlight[countryCode]) {
      return this._chartsInFlight[countryCode];
    }

    this._chartsInFlight[countryCode] = (async () => {
      try {
        const res = await this.request(`/api/explore/charts?country=${countryCode}&limit=50`);
        const data = await res.json();
        if (res.ok && data && Array.isArray(data.tracks) && data.tracks.length > 0) {
          const mapped = data.tracks.map(t => {
            const isPreview = typeof t.streamUrl === 'string' && (t.streamUrl.includes('dzcdn.net') || t.streamUrl.includes('preview'));
            return {
              ...t,
              preview: t.preview || (isPreview ? t.streamUrl : null),
              streamUrl: isPreview ? null : t.streamUrl
            };
          });
          this._chartsCache[countryCode] = { tracks: mapped, ts: Date.now() };
          return mapped;
        }
      } catch (_) {}

      try {
        const res = await this.request(`/api/playlist/details?id=chart_${deezerId}&source=deezer_playlist_${deezerId}`);
        const data = await res.json();
        if (res.ok && data && Array.isArray(data.tracks) && data.tracks.length > 0) {
          const mapped = data.tracks.map(t => {
            const isPreview = typeof t.streamUrl === 'string' && (t.streamUrl.includes('dzcdn.net') || t.streamUrl.includes('preview'));
            return {
              ...t,
              preview: t.preview || (isPreview ? t.streamUrl : null),
              streamUrl: isPreview ? null : t.streamUrl
            };
          });
          this._chartsCache[countryCode] = { tracks: mapped, ts: Date.now() };
          return mapped;
        }
      } catch (_) {}

      return [];
    })().finally(() => {
      delete this._chartsInFlight[countryCode];
    });

    return this._chartsInFlight[countryCode];
  }

  // ===========================================================================
  // SEARCH & MULTIMODAL CATALOG
  // ===========================================================================

  async search(query, type = 'all') {
    const cleanQ = (query || '').trim();
    if (!cleanQ) {
      return { tracks: [], artists: [], albums: [] };
    }

    const encodedQ = encodeURIComponent(cleanQ);

    if (type === 'tracks' || type === 'songs') {
      const res = await this.request(`/api/search?q=${encodedQ}`);
      const data = await res.json();
      return { tracks: data.tracks || [], artists: [], albums: [] };
    }

    if (type === 'albums') {
      const res = await this.request(`/api/search_albums?q=${encodedQ}`);
      const data = await res.json();
      return { tracks: [], artists: [], albums: data.albums || [] };
    }

    // Parallel fetch for type === 'all'
    const [tracksResult, albumsResult] = await Promise.allSettled([
      this.request(`/api/search?q=${encodedQ}`).then((r) => r.json()),
      this.request(`/api/search_albums?q=${encodedQ}`).then((r) => r.json())
    ]);

    const tracks = tracksResult.status === 'fulfilled' && tracksResult.value ? (tracksResult.value.tracks || []) : [];
    const albums = albumsResult.status === 'fulfilled' && albumsResult.value ? (albumsResult.value.albums || []) : [];

    const artistMap = new Map();
    for (const t of tracks) {
      if (t.artist && !artistMap.has(t.artist)) {
        artistMap.set(t.artist, {
          id: `art_${encodeURIComponent(t.artist)}`,
          name: t.artist,
          coverUrl: t.coverUrl
        });
      }
    }

    return {
      tracks,
      artists: Array.from(artistMap.values()).slice(0, 10),
      albums
    };
  }

  // ===========================================================================
  // CLOUD LIBRARY SYNC (READ-BEFORE-WRITE) (Feature 9)
  // ===========================================================================

  async syncLibrary(localPayload = null) {
    if (!localPayload) {
      return this.readCloudLibrary();
    }

    const res = await this.request('/api/user/sync_library', {
      method: 'POST',
      body: JSON.stringify(localPayload)
    });

    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Sync library failed');
    }

    return JSON.parse(JSON.stringify(data));
  }

  async readCloudLibrary() {
    const res = await this.request('/api/user/sync_library', {
      method: 'GET'
    });

    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Read cloud library failed');
    }

    return JSON.parse(JSON.stringify(data));
  }

  // ===========================================================================
  // DELTA SYNC ENGINE (Feature B1)
  // ===========================================================================

  async syncDelta(deltaPayload = {}) {
    const res = await this.request('/api/user/sync_delta', {
      method: 'POST',
      body: JSON.stringify({
        base_revision: deltaPayload.base_revision || 0,
        device_id: deltaPayload.device_id || this.deviceId || 'web_client',
        device_info: deltaPayload.device_info || {
          device_name: 'Sonora Web Player',
          device_type: 'web',
          app_version: '2.0.0'
        },
        mutations: Array.isArray(deltaPayload.mutations) ? deltaPayload.mutations : []
      })
    });

    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Delta sync failed');
    }

    return JSON.parse(JSON.stringify(data));
  }

  async getDelta(sinceRevision = 0, etag = null) {
    const headers = {};
    if (etag) {
      headers['If-None-Match'] = etag;
    }

    const res = await this.request(`/api/user/sync_delta?since_revision=${encodeURIComponent(sinceRevision)}`, {
      method: 'GET',
      headers
    });

    if (res.status === 304) {
      return { notModified: true, require_full_sync: false, events: [] };
    }

    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Get delta failed');
    }

    return JSON.parse(JSON.stringify(data));
  }

  // ===========================================================================
  // UNIVERSAL PLAYLIST URL IMPORT (Feature 12)
  // ===========================================================================

  async importExternalUrl(url) {
    const cleanUrl = (url || '').trim();
    if (!cleanUrl) {
      throw new Error('URL playlist mancante');
    }

    const res = await this.request('/api/playlist/import_url', {
      method: 'POST',
      body: JSON.stringify({ url: cleanUrl })
    });

    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Import playlist URL failed');
    }

    return data;
  }

  // ===========================================================================
  // DEEZER PROXY & ARTIST/ALBUM DETAILS (Server-Side Cached)
  // ===========================================================================

  async getDeezer(path, params = {}, signal = undefined) {
    const cleanPath = String(path || '').replace(/^\/+/, '');
    const query = new URLSearchParams(params).toString();
    const url = `/api/deezer/${cleanPath}${query ? '?' + query : ''}`;
    // Deezer passa SEMPRE dal proxy backend /api/deezer/* (nessuna chiamata JSONP diretta).
    const res = await this.request(url, signal ? { signal } : {});
    if (!res.ok) {
      throw new Error(`Deezer API proxy error: ${res.status}`);
    }
    return await res.json();
  }

  async getDeezerArtist(artistId) {
    const cleanId = String(artistId || '').replace(/^art_|^dz_/, '');
    return await this.getDeezer(`artist/${cleanId}`);
  }

  async getDeezerArtistTop(artistId, limit = 10) {
    const cleanId = String(artistId || '').replace(/^art_|^dz_/, '');
    const data = await this.getDeezer(`artist/${cleanId}/top`, { limit });
    return (data && data.data) ? data.data : (Array.isArray(data) ? data : []);
  }

  async getDeezerArtistAlbums(artistId, limit = 25) {
    const cleanId = String(artistId || '').replace(/^art_|^dz_/, '');
    const data = await this.getDeezer(`artist/${cleanId}/albums`, { limit });
    return (data && data.data) ? data.data : (Array.isArray(data) ? data : []);
  }

  async getDeezerAlbum(albumId) {
    const cleanId = String(albumId || '').replace(/^dz_|^alb_/, '');
    return await this.getDeezer(`album/${cleanId}`);
  }

  async searchDeezer(query, type = 'track', limit = 25, signal = undefined) {
    const cleanQ = (query || '').trim();
    if (!cleanQ) return [];
    let endpoint = 'search';
    if (type === 'artist' || type === 'artists') endpoint = 'search/artist';
    else if (type === 'album' || type === 'albums') endpoint = 'search/album';

    const data = await this.getDeezer(endpoint, { q: cleanQ, limit }, signal);
    return (data && data.data) ? data.data : (Array.isArray(data) ? data : []);
  }

  async getLyrics(trackId, title, artist, durationSeconds) {
    const params = new URLSearchParams();
    if (trackId) params.set('id', trackId);
    if (title) params.set('title', title);
    if (artist) params.set('artist', artist);
    if (durationSeconds) params.set('duration', String(durationSeconds));

    const res = await this.request(`/api/lyrics?${params.toString()}`);
    if (!res.ok) {
      throw new Error(`Lyrics request failed: ${res.status}`);
    }
    return await res.json();
  }

  async fetchTrackRadio(track, limit = 20) {
    if (!track) return [];
    const params = new URLSearchParams({
      track_id: track.id || '',
      artist: track.artist || '',
      title: track.title || '',
      limit: String(limit)
    });
    try {
      const res = await this.request(`/api/radio?${params.toString()}`);
      if (!res.ok) return [];
      const data = await res.json();
      return (data && Array.isArray(data.tracks)) ? data.tracks : [];
    } catch (e) {
      console.warn('[Sonora API] fetchTrackRadio fallback:', e);
      return [];
    }
  }

  // ===========================================================================
  // PARTY INVITATIONS
  // ===========================================================================

  async sendPartyInvitation(roomCode, receiverId) {
    const res = await this.request('/api/party/invitations', {
      method: 'POST',
      body: JSON.stringify({ room_code: roomCode, receiver_id: receiverId })
    });
    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Invio invito fallito');
    }
    return data;
  }

  async getPendingPartyInvitations() {
    try {
      const res = await this.request('/api/party/invitations/pending', {
        method: 'GET'
      });
      if (!res.ok) return { invitations: [], count: 0 };
      return await res.json();
    } catch (_) {
      return { invitations: [], count: 0 };
    }
  }

  async respondPartyInvitation(invitationId, action) {
    const res = await this.request(`/api/party/invitations/${encodeURIComponent(invitationId)}/respond`, {
      method: 'POST',
      body: JSON.stringify({ action })
    });
    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Risposta invito fallita');
    }
    return data;
  }

  // ===========================================================================
  // COMMUNITY, FRIENDS & PUBLIC USER PROFILES (PARITY WITH ANDROID)
  // ===========================================================================

  _authHeaders() {
    const h = {};
    if (this.token && typeof this.token === 'string' && this.token.trim().length > 0) {
      h['Authorization'] = `Bearer ${this.token.trim()}`;
    }
    if (this.apiKey) {
      h['X-API-Key'] = this.apiKey;
    }
    return h;
  }

  async searchUsers(query, limit = 20) {
    const q = (query || '').trim();
    if (!q) return [];
    const res = await this.request(
      `/api/users/search?q=${encodeURIComponent(q)}&limit=${encodeURIComponent(limit)}`,
      { method: 'GET', headers: this._authHeaders() }
    );
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Errore ricerca utenti');
    }
    return (data && Array.isArray(data.users)) ? data.users : [];
  }

  async getUserProfile(target) {
    const cleanTarget = (target || '').trim();
    if (!cleanTarget) throw new Error('Utente non specificato');
    const res = await this.request(
      `/api/users/${encodeURIComponent(cleanTarget)}`,
      { method: 'GET', headers: this._authHeaders() }
    );
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Profilo utente non trovato');
    }
    return data;
  }

  async getFriends() {
    if (!this.isAuthenticated()) return [];
    try {
      const res = await this.request('/api/friends', {
        method: 'GET',
        headers: this._authHeaders()
      });
      if (!res.ok) return [];
      const data = await res.json().catch(() => ({}));
      return (data && Array.isArray(data.friends)) ? data.friends : [];
    } catch (_) {
      return [];
    }
  }

  async getFriendRequests() {
    if (!this.isAuthenticated()) return { incoming: [], outgoing: [] };
    try {
      const res = await this.request('/api/friends/requests', {
        method: 'GET',
        headers: this._authHeaders()
      });
      if (!res.ok) return { incoming: [], outgoing: [] };
      const data = await res.json().catch(() => ({}));
      return {
        incoming: (data && Array.isArray(data.incoming)) ? data.incoming : [],
        outgoing: (data && Array.isArray(data.outgoing)) ? data.outgoing : []
      };
    } catch (_) {
      return { incoming: [], outgoing: [] };
    }
  }

  async sendFriendRequest(targetUserId) {
    const cleanId = (targetUserId || '').trim();
    if (!cleanId) throw new Error('Destinatario non valido');
    const res = await this.request('/api/friends/request', {
      method: 'POST',
      headers: this._authHeaders(),
      body: JSON.stringify({ target_user_id: cleanId })
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Impossibile inviare la richiesta di amicizia');
    }
    return data;
  }

  async respondFriendRequest(requestId, action, friendId = null) {
    const payload = { action: String(action || '').trim().toLowerCase() };
    if (requestId !== null && requestId !== undefined) payload.request_id = Number(requestId);
    if (friendId) payload.friend_id = String(friendId).trim();
    const res = await this.request('/api/friends/respond', {
      method: 'POST',
      headers: this._authHeaders(),
      body: JSON.stringify(payload)
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Impossibile rispondere alla richiesta');
    }
    return data;
  }

  async removeFriend(friendId) {
    const cleanId = (friendId || '').trim();
    if (!cleanId) throw new Error('ID amico non valido');
    const res = await this.request(`/api/friends/${encodeURIComponent(cleanId)}`, {
      method: 'DELETE',
      headers: this._authHeaders()
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(data.detail || data.message || 'Impossibile rimuovere amico');
    }
    return data;
  }
}

// Global Singleton Instance
const api = new ApiClient();

// Browser & GlobalThis environment compatibility
if (typeof window !== 'undefined') {
  window.ApiClient = ApiClient;
  window.SonoraApi = ApiClient;
  window.api = api;
  window.ApiError = ApiError;
  window.SessionExpiredError = SessionExpiredError;
}
if (typeof globalThis !== 'undefined') {
  globalThis.ApiClient = ApiClient;
  globalThis.SonoraApi = ApiClient;
  globalThis.api = api;
  globalThis.ApiError = ApiError;
  globalThis.SessionExpiredError = SessionExpiredError;
}

// CommonJS module.exports compatibility for Node test runner
if (typeof module !== 'undefined' && module.exports) {
  module.exports = ApiClient;
  module.exports.ApiClient = ApiClient;
  module.exports.api = api;
  module.exports.ApiError = ApiError;
  module.exports.SessionExpiredError = SessionExpiredError;
  module.exports.default = ApiClient;
}
