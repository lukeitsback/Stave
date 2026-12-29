/**
 * Sonora Web Player — Contract Reference Implementation
 * File: website/tests/contract_reference.js
 * Authoritative reference implementations conforming 100% to PROJECT.md § Interface Contracts.
 * Used by test runner for contract verification and progressive testability.
 */

(function (global) {
  'use strict';

  // ===========================================================================
  // 1. API CLIENT CONTRACT REFERENCE
  // ===========================================================================
  class ApiClient {
    constructor(baseUrl = 'https://api.example.com', apiKey = (global.SONORA_API_KEY || '')) {
      this.baseUrl = baseUrl.replace(/\/+$/, '');
      this.apiKey = apiKey;
      this.storageKeyToken = 'sonora_auth_token';
      this.storageKeyRefresh = 'sonora_refresh_token';
      this.storageKeyUser = 'sonora_auth_user';

      this.token = this._getStorage(this.storageKeyToken);
      this.refreshTokenValue = this._getStorage(this.storageKeyRefresh);
      this.user = this._getJsonStorage(this.storageKeyUser);
      this.loginTicket = null;

      this.refreshPromise = null; // Concurrency-safe 401 refresh mutex
    }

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
          if (val === null || val === undefined) localStorage.removeItem(key);
          else localStorage.setItem(key, String(val));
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

    setTokens(token, refreshToken, user = null) {
      this.token = token;
      this.refreshTokenValue = refreshToken;
      this._setStorage(this.storageKeyToken, token);
      this._setStorage(this.storageKeyRefresh, refreshToken);
      if (user) {
        this.user = user;
        this._setStorage(this.storageKeyUser, JSON.stringify(user));
      }
    }

    clearTokens() {
      this.token = null;
      this.refreshTokenValue = null;
      this.user = null;
      this.loginTicket = null;
      this._setStorage(this.storageKeyToken, null);
      this._setStorage(this.storageKeyRefresh, null);
      this._setStorage(this.storageKeyUser, null);
    }

    async request(endpoint, options = {}, isRetry = false) {
      const url = endpoint.startsWith('http') ? endpoint : `${this.baseUrl}${endpoint.startsWith('/') ? '' : '/'}${endpoint}`;
      const headers = {
        'Content-Type': 'application/json',
        'X-API-Key': this.apiKey,
        ...(options.headers || {})
      };

      if (this.token) {
        headers['Authorization'] = `Bearer ${this.token}`;
      }

      const fetchOptions = {
        ...options,
        headers
      };

      const response = await fetch(url, fetchOptions);

      // HTTP 401 Interceptor with concurrency-safe refresh mutex
      if (response.status === 401 && this.refreshTokenValue && !isRetry) {
        if (!this.refreshPromise) {
          this.refreshPromise = this.refreshToken()
            .then(res => {
              this.refreshPromise = null;
              return res;
            })
            .catch(err => {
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

      return response;
    }

    async register(username, email, password) {
      const res = await this.request('/api/auth/register', {
        method: 'POST',
        body: JSON.stringify({ username, email, password })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Registration failed');
      return data;
    }

    async verifyRegistration(username, otpCode) {
      const res = await this.request('/api/auth/verify-registration', {
        method: 'POST',
        body: JSON.stringify({ username, code: otpCode })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Registration verification failed');
      if (data.token) {
        this.setTokens(data.token, data.refresh_token, data.user);
      }
      return data;
    }

    async resendRegistrationCode(username) {
      const res = await this.request('/api/auth/resend-registration-code', {
        method: 'POST',
        body: JSON.stringify({ username })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Resend registration code failed');
      return data;
    }

    async login(username, password) {
      const res = await this.request('/api/auth/login', {
        method: 'POST',
        body: JSON.stringify({ username, password })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Login failed');
      if (data.requires_2fa && data.login_ticket) {
        this.loginTicket = data.login_ticket;
      } else if (data.token) {
        this.setTokens(data.token, data.refresh_token, data.user);
      }
      return data;
    }

    async verifyLogin(loginTicket, otpCode) {
      const ticket = loginTicket || this.loginTicket;
      const res = await this.request('/api/auth/verify-login', {
        method: 'POST',
        body: JSON.stringify({ login_ticket: ticket, code: otpCode, otp_code: otpCode })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || '2FA verification failed');
      if (data.token) {
        this.setTokens(data.token, data.refresh_token, data.user);
        this.loginTicket = null;
      }
      return data;
    }

    async resendLoginCode(loginTicket) {
      const ticket = loginTicket || this.loginTicket;
      const res = await this.request('/api/auth/resend-login-code', {
        method: 'POST',
        body: JSON.stringify({ login_ticket: ticket })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Resend login code failed');
      return data;
    }

    async refreshToken() {
      if (!this.refreshTokenValue) throw new Error('No refresh token available');
      const res = await fetch(`${this.baseUrl}/api/auth/refresh`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-API-Key': this.apiKey
        },
        body: JSON.stringify({ refresh_token: this.refreshTokenValue })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Refresh token failed');
      this.setTokens(data.token, data.refresh_token, data.user || this.user);
      return data;
    }

    async redeemPro(code) {
      // Primary /api/auth/redeem_pro with /api/user/redeem_pro fallback
      let res = await this.request('/api/auth/redeem_pro', {
        method: 'POST',
        body: JSON.stringify({ code })
      });
      if (res.status === 404) {
        res = await this.request('/api/user/redeem_pro', {
          method: 'POST',
          body: JSON.stringify({ code })
        });
      }
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Redeem Pro failed');
      if (this.user) {
        this.user.is_pro = true;
        this.user.account_tier = 'pro';
        this._setStorage(this.storageKeyUser, JSON.stringify(this.user));
      }
      return data;
    }

    async claimDailyVip() {
      const res = await this.request('/api/user/vip-pass/claim', { method: 'POST' });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Claim VIP failed');
      return data;
    }

    async getVipStatus() {
      const res = await this.request('/api/user/vip-pass/status');
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Get VIP status failed');
      return data;
    }

    async getStream(trackId, title = '', artist = '', duration = 0) {
      const q = new URLSearchParams({
        id: trackId,
        title: title || '',
        artist: artist || '',
        duration: String(duration || 0)
      });
      const res = await this.request(`/api/stream?${q.toString()}`);
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Get stream URL failed');
      return data;
    }

    async getCharts(country = 'IT') {
      const res = await this.request(`/api/explore/charts?country=${country}&limit=50`);
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Get charts failed');
      return data.tracks || [];
    }

    async syncLibrary(localPayload) {
      const res = await this.request('/api/user/sync_library', {
        method: 'POST',
        body: JSON.stringify(localPayload)
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Sync library failed');
      return data;
    }

    async readCloudLibrary() {
      const res = await this.request('/api/user/sync_library', { method: 'GET' });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Read cloud library failed');
      return data;
    }

    async syncDelta(deltaPayload = {}) {
      const res = await this.request('/api/user/sync_delta', {
        method: 'POST',
        body: JSON.stringify({
          base_revision: deltaPayload.base_revision || 0,
          device_id: deltaPayload.device_id || 'web_client',
          mutations: Array.isArray(deltaPayload.mutations) ? deltaPayload.mutations : []
        })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Sync delta failed');
      return data;
    }

    async getDelta(sinceRevision = 0, etag = null) {
      const headers = {};
      if (etag) headers['If-None-Match'] = etag;
      const res = await this.request(`/api/user/sync_delta?since_revision=${encodeURIComponent(sinceRevision)}`, {
        method: 'GET',
        headers
      });
      if (res.status === 304) {
        return { notModified: true, require_full_sync: false, events: [] };
      }
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Get delta failed');
      return data;
    }

    async importExternalUrl(url) {
      const res = await this.request('/api/playlist/import_url', {
        method: 'POST',
        body: JSON.stringify({ url })
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.detail || 'Import playlist URL failed');
      return data;
    }
  }

  // ===========================================================================
  // 2. INDEXEDDB 9-STORE REPOSITORY (SonoraDB)
  // ===========================================================================
  class SonoraDB {
    constructor(dbName = 'sonora_web_db', version = 1) {
      this.dbName = dbName;
      this.version = version;
      this.db = null;
      this.STORES = [
        'liked_tracks',
        'user_playlists',
        'recently_played',
        'followed_artists',
        'saved_albums',
        'tombstones',
        'metadata_cache',
        'audio_cache',
        'sync_meta'
      ];
    }

    async init() {
      return new Promise((resolve, reject) => {
        const req = indexedDB.open(this.dbName, this.version);

        req.onupgradeneeded = (e) => {
          const db = e.target.result;
          for (const s of this.STORES) {
            if (!db.objectStoreNames.contains(s)) {
              db.createObjectStore(s, { keyPath: 'id' });
            }
          }
        };

        req.onsuccess = (e) => {
          this.db = e.target.result;
          resolve(this);
        };

        req.onerror = (e) => {
          reject(e.target.error || new Error('Failed to open IndexedDB'));
        };
      });
    }

    _tx(storeName, mode = 'readonly') {
      if (!this.db) throw new Error('Database not initialized. Call init() first.');
      const tx = this.db.transaction(storeName, mode);
      return tx.objectStore(storeName);
    }

    async getLikedTracks() {
      return new Promise((resolve, reject) => {
        const store = this._tx('liked_tracks', 'readonly');
        const req = store.getAll();
        req.onsuccess = () => resolve(req.result || []);
        req.onerror = () => reject(req.error);
      });
    }

    async setTrackLiked(track, isLiked) {
      if (isLiked) {
        return new Promise((resolve, reject) => {
          const store = this._tx('liked_tracks', 'readwrite');
          const item = { ...track, addedAt: track.addedAt || Date.now() };
          const req = store.put(item);
          req.onsuccess = () => {
            // Revoke any tombstone on re-like (raw track id, backend contract)
            this.addTombstone(`${track.id}`, { revoked: true })
              .then(() => resolve(item))
              .catch(reject);
          };
          req.onerror = () => reject(req.error);
        });
      } else {
        return new Promise((resolve, reject) => {
          const store = this._tx('liked_tracks', 'readwrite');
          const req = store.delete(track.id);
          req.onsuccess = () => {
            // Record tombstone on unlike (raw track id, backend contract)
            this.addTombstone(`${track.id}`, {
              deletedAt: Date.now(),
              revoked: false
            }).then(() => resolve(null)).catch(reject);
          };
          req.onerror = () => reject(req.error);
        });
      }
    }

    async getUserPlaylists() {
      return new Promise((resolve, reject) => {
        const store = this._tx('user_playlists', 'readonly');
        const req = store.getAll();
        req.onsuccess = () => resolve(req.result || []);
        req.onerror = () => reject(req.error);
      });
    }

    async savePlaylist(playlist) {
      return new Promise((resolve, reject) => {
        const store = this._tx('user_playlists', 'readwrite');
        const pl = {
          id: playlist.id || 'pl_' + Date.now(),
          title: playlist.title || 'Nuova Playlist',
          tracks: playlist.tracks || [],
          updatedAt: Date.now()
        };
        const req = store.put(pl);
        req.onsuccess = () => resolve(pl);
        req.onerror = () => reject(req.error);
      });
    }

    async removeTrackFromPlaylist(playlistId, trackId) {
      const playlists = await this.getUserPlaylists();
      const pl = playlists.find(p => p.id === playlistId);
      if (!pl) return null;

      pl.tracks = (pl.tracks || []).filter(t => t.id !== trackId);
      await this.savePlaylist(pl);

      // Scoped tombstone plrem:{playlistId}:{trackId}
      await this.addTombstone(`plrem:${playlistId}:${trackId}`, {
        deletedAt: Date.now(),
        revoked: false
      });

      return pl;
    }

    async addTombstone(id, metadata = {}) {
      return new Promise((resolve, reject) => {
        const store = this._tx('tombstones', 'readwrite');
        const tomb = {
          id,
          deletedAt: metadata.deletedAt || Date.now(),
          revoked: Boolean(metadata.revoked),
          ...metadata
        };
        const req = store.put(tomb);
        req.onsuccess = () => resolve(tomb);
        req.onerror = () => reject(req.error);
      });
    }

    async getTombstones() {
      return new Promise((resolve, reject) => {
        const store = this._tx('tombstones', 'readonly');
        const req = store.getAll();
        req.onsuccess = () => {
          const now = Date.now();
          const TTL_MS = 30 * 24 * 3600 * 1000; // 30 days
          const active = (req.result || []).filter(t => (now - t.deletedAt) < TTL_MS || t.revoked);
          resolve(active);
        };
        req.onerror = () => reject(req.error);
      });
    }

    async purgeExpiredTombstones(ttlMs = 30 * 24 * 3600 * 1000) {
      return new Promise((resolve, reject) => {
        const store = this._tx('tombstones', 'readwrite');
        const req = store.getAll();
        req.onsuccess = () => {
          const now = Date.now();
          const items = req.result || [];
          let purged = 0;
          for (const t of items) {
            if (!t.revoked && (now - t.deletedAt) >= ttlMs) {
              store.delete(t.id);
              purged++;
            }
          }
          resolve(purged);
        };
        req.onerror = () => reject(req.error);
      });
    }

    async recordListeningEvent(track, durationSeconds, completed = false) {
      const qualified = durationSeconds >= 30 || (track.duration && durationSeconds >= track.duration * 0.2);
      if (!qualified) return null;

      return new Promise((resolve, reject) => {
        const store = this._tx('recently_played', 'readwrite');
        const event = {
          id: `ev_${Date.now()}_${track.id}`,
          trackId: track.id,
          track,
          durationSeconds,
          completed,
          timestamp: Date.now()
        };
        const req = store.put(event);
        req.onsuccess = () => resolve(event);
        req.onerror = () => reject(req.error);
      });
    }

    async getListeningStats(days = 7) {
      return new Promise((resolve, reject) => {
        const store = this._tx('recently_played', 'readonly');
        const req = store.getAll();
        req.onsuccess = () => {
          const now = Date.now();
          const cutoff = now - (days * 24 * 3600 * 1000);
          const events = (req.result || []).filter(e => e.timestamp >= cutoff);

          let totalSeconds = 0;
          let completedCount = 0;
          const trackPlays = new Map();
          const artistPlays = new Map();

          for (const ev of events) {
            totalSeconds += ev.durationSeconds || 0;
            if (ev.completed) completedCount++;

            const tid = ev.trackId || (ev.track && ev.track.id);
            if (tid) trackPlays.set(tid, (trackPlays.get(tid) || 0) + 1);

            const artist = ev.track?.artist;
            if (artist) artistPlays.set(artist, (artistPlays.get(artist) || 0) + 1);
          }

          resolve({
            days,
            totalMinutes: Math.round(totalSeconds / 60),
            totalPlays: events.length,
            completedCount,
            topTracks: Array.from(trackPlays.entries()).sort((a, b) => b[1] - a[1]),
            topArtists: Array.from(artistPlays.entries()).sort((a, b) => b[1] - a[1])
          });
        };
        req.onerror = () => reject(req.error);
      });
    }

    async cacheAudioBlob(trackId, blob) {
      return new Promise((resolve, reject) => {
        const store = this._tx('audio_cache', 'readwrite');
        const req = store.put({ id: trackId, blob, cachedAt: Date.now() });
        req.onsuccess = () => resolve(true);
        req.onerror = () => reject(req.error);
      });
    }

    async getCachedAudioBlob(trackId) {
      return new Promise((resolve, reject) => {
        const store = this._tx('audio_cache', 'readonly');
        const req = store.get(trackId);
        req.onsuccess = () => resolve(req.result ? req.result.blob : null);
        req.onerror = () => reject(req.error);
      });
    }
  }

  // ===========================================================================
  // 3. UNIVERSAL PLAYLIST IMPORTER PARSERS
  // ===========================================================================
  const UniversalImporter = {
    parseCSV(csvText) {
      if (!csvText) return [];
      // Strip UTF-8 BOM
      const cleanText = csvText.replace(/^\uFEFF/, '').trim();
      if (!cleanText) return [];

      const lines = cleanText.split(/\r?\n/).filter(l => l.trim().length > 0);
      if (lines.length === 0) return [];

      // Auto-detect delimiter
      const firstLine = lines[0];
      const countComma = (firstLine.match(/,/g) || []).length;
      const countSemi = (firstLine.match(/;/g) || []).length;
      const countTab = (firstLine.match(/\t/g) || []).length;
      let delimiter = ',';
      if (countSemi > countComma && countSemi > countTab) delimiter = ';';
      else if (countTab > countComma && countTab > countSemi) delimiter = '\t';

      const splitRow = (row) => {
        const tokens = [];
        let curr = '';
        let inQuotes = false;
        for (let i = 0; i < row.length; i++) {
          const c = row[i];
          if (c === '"') {
            if (inQuotes && row[i + 1] === '"') {
              curr += '"';
              i++;
            } else {
              inQuotes = !inQuotes;
            }
          } else if (c === delimiter && !inQuotes) {
            tokens.push(curr.trim());
            curr = '';
          } else {
            curr += c;
          }
        }
        tokens.push(curr.trim());
        return tokens;
      };

      const headers = splitRow(lines[0]).map(h => h.toLowerCase().replace(/[^a-z0-9]/g, ''));
      const titleIdx = headers.findIndex(h => h.includes('title') || h.includes('track') || h.includes('nome') || h.includes('titolo'));
      const artistIdx = headers.findIndex(h => h.includes('artist') || h.includes('artista') || h.includes('author'));
      const albumIdx = headers.findIndex(h => h.includes('album'));
      const durationIdx = headers.findIndex(h => h.includes('duration') || h.includes('durata') || h.includes('length'));

      const tracks = [];
      for (let i = 1; i < lines.length; i++) {
        const cols = splitRow(lines[i]);
        if (cols.length === 0 || !cols.some(c => c)) continue;

        const title = titleIdx >= 0 ? cols[titleIdx] : (cols[0] || 'Unknown Title');
        const artist = artistIdx >= 0 ? cols[artistIdx] : (cols[1] || 'Unknown Artist');
        const album = albumIdx >= 0 ? cols[albumIdx] : 'Unknown Album';
        let duration = 0;
        if (durationIdx >= 0 && cols[durationIdx]) {
          const durStr = cols[durationIdx];
          if (durStr.includes(':')) {
            const parts = durStr.split(':');
            duration = parseInt(parts[0], 10) * 60 + parseInt(parts[1] || '0', 10);
          } else {
            duration = parseInt(durStr, 10) || 0;
          }
        }

        if (title && title !== 'title') {
          tracks.push({
            id: `csv_${i}_${title.substring(0, 10).replace(/\s+/g, '')}`,
            title,
            artist,
            album,
            durationSeconds: duration
          });
        }
      }
      return tracks;
    },

    parseM3U(m3uText) {
      if (!m3uText) return [];
      const lines = m3uText.split(/\r?\n/).map(l => l.trim()).filter(l => l.length > 0);
      const tracks = [];

      for (let i = 0; i < lines.length; i++) {
        const line = lines[i];
        if (line.startsWith('#EXTINF:')) {
          const colonIdx = line.indexOf(':');
          const commaIdx = line.indexOf(',', colonIdx);
          let duration = 0;
          let info = '';
          if (commaIdx !== -1) {
            duration = parseInt(line.substring(colonIdx + 1, commaIdx).trim(), 10) || 0;
            info = line.substring(commaIdx + 1).trim();
          } else {
            info = line.substring(colonIdx + 1).trim();
          }

          let artist = 'Unknown Artist';
          let title = info;
          if (info.includes(' - ')) {
            const parts = info.split(' - ');
            artist = parts[0].trim();
            title = parts.slice(1).join(' - ').trim();
          }

          tracks.push({
            id: `m3u_${tracks.length + 1}`,
            title: title || 'Traccia M3U',
            artist: artist || 'Artista',
            album: 'M3U Import',
            durationSeconds: Math.max(0, duration)
          });
        }
      }
      return tracks;
    },

    parseTXT(txtText) {
      if (!txtText) return [];
      const lines = txtText.split(/\r?\n/).map(l => l.trim()).filter(l => l.length > 0);
      const tracks = [];
      const separators = [' - ', ' – ', ' — ', ' | ', '\t'];

      for (let i = 0; i < lines.length; i++) {
        const line = lines[i];
        let matched = false;
        for (const sep of separators) {
          if (line.includes(sep)) {
            const parts = line.split(sep);
            tracks.push({
              id: `txt_${tracks.length + 1}`,
              artist: parts[0].trim(),
              title: parts.slice(1).join(' ').trim(),
              album: 'TXT Import',
              durationSeconds: 180
            });
            matched = true;
            break;
          }
        }
        if (!matched && line.length > 0) {
          tracks.push({
            id: `txt_${tracks.length + 1}`,
            artist: 'Unknown Artist',
            title: line,
            album: 'TXT Import',
            durationSeconds: 180
          });
        }
      }
      return tracks;
    }
  };

  // ===========================================================================
  // 4. AUDIO ENGINE CONTRACT REFERENCE
  // ===========================================================================
  class AudioEngine {
    constructor() {
      this.audioCtx = null;
      this.audioElement = null;
      this.sourceNode = null;
      this.eqFilters = []; // 5 BiquadFilterNodes
      this.bassFilter = null;
      this.spatialSplitter = null;
      this.spatialMerger = null;
      this.sideGain = null;
      this.loudnessGain = null;
      this.limiter = null;
      this.masterGain = null;
      this.analyser = null;

      this.currentTrack = null;
      this.crossfadeDuration = 4; // 1s to 12s
      this.eqFrequencies = [60, 230, 910, 3600, 14000];
      this.eqGains = [0, 0, 0, 0, 0];
      this.bassStrength = 0;
      this.virtualizerStrength = 0;

      this.PRESETS = {
        'Flat': { gains: [0, 0, 0, 0, 0], bass: 0, virt: 0 },
        'Bass Boost': { gains: [7, 5, 1, 2, 4], bass: 85, virt: 30 },
        'Hip Hop': { gains: [6, 3, -1, 2, 4], bass: 70, virt: 35 },
        'Pop': { gains: [-1, 2, 5, 3, -1], bass: 30, virt: 20 },
        'Rock': { gains: [5, 3, -1, 3, 5], bass: 50, virt: 30 },
        'Electronic': { gains: [5, 4, 1, 3, 5], bass: 65, virt: 60 },
        'Vocal Boost': { gains: [-2, 1, 5, 4, 1], bass: 10, virt: 20 },
        'Acoustic': { gains: [3, 2, 1, 3, 4], bass: 25, virt: 30 },
        'Jazz': { gains: [3, 2, 0, 2, 4], bass: 30, virt: 40 },
        '3D Surround': { gains: [2, 1, 2, 4, 5], bass: 40, virt: 90 },
        'Custom': { gains: [0, 0, 0, 0, 0], bass: 0, virt: 0 }
      };
      this.currentPreset = 'Flat';
    }

    init(audioElement) {
      this.audioElement = audioElement || new Audio();
      this.audioElement.crossOrigin = 'anonymous';

      const AudioContextClass = window.AudioContext || window.webkitAudioContext;
      this.audioCtx = new AudioContextClass();

      // Setup Autoplay unlock listeners
      const unlock = () => {
        if (this.audioCtx && this.audioCtx.state === 'suspended') {
          this.audioCtx.resume();
        }
      };
      ['click', 'keydown', 'touchstart'].forEach(ev => {
        if (typeof window !== 'undefined' && window.addEventListener) {
          window.addEventListener(ev, unlock, { once: true });
        }
      });

      // Build Audio Node Graph
      this.sourceNode = this.audioCtx.createMediaElementSource(this.audioElement);

      // 1. 5-Band Hardware EQ BiquadFilters
      this.eqFilters = this.eqFrequencies.map((freq, idx) => {
        const f = this.audioCtx.createBiquadFilter();
        f.frequency.value = freq;
        if (idx === 0) f.type = 'lowshelf';
        else if (idx === 4) f.type = 'highshelf';
        else f.type = 'peaking';
        f.Q.value = (idx === 0 || idx === 4) ? 0.707 : 1.0;
        f.gain.value = 0;
        return f;
      });

      // 2. Bass Boost Sub-Filter (100Hz Lowshelf)
      this.bassFilter = this.audioCtx.createBiquadFilter();
      this.bassFilter.type = 'lowshelf';
      this.bassFilter.frequency.value = 100;
      this.bassFilter.Q.value = 0.707;
      this.bassFilter.gain.value = 0;

      // 3. 3D Spatial Virtualizer (Mid-Side Matrix)
      this.spatialSplitter = this.audioCtx.createChannelSplitter(2);
      this.spatialMerger = this.audioCtx.createChannelMerger(2);
      this.sideGain = this.audioCtx.createGain();
      this.sideGain.gain.value = 1.0;

      // 4. Loudness Normalization GainNode
      this.loudnessGain = this.audioCtx.createGain();
      this.loudnessGain.gain.value = 1.0;

      // 5. DynamicsCompressor / Studio Peak Limiter (-1.0 dBFS)
      this.limiter = this.audioCtx.createDynamicsCompressor();
      this.limiter.threshold.value = -1.0;
      this.limiter.knee.value = 0.0;
      this.limiter.ratio.value = 20.0;
      this.limiter.attack.value = 0.001;
      this.limiter.release.value = 0.050;

      // 6. Master Volume GainNode
      this.masterGain = this.audioCtx.createGain();
      this.masterGain.gain.value = 1.0;

      // 7. AnalyserNode for FFT Visualizer
      this.analyser = this.audioCtx.createAnalyser();
      this.analyser.fftSize = 512;
      this.analyser.smoothingTimeConstant = 0.82;

      // Wire the serial node pipeline:
      // source -> eq0 -> eq1 -> eq2 -> eq3 -> eq4 -> bass -> spatial -> loudness -> limiter -> master -> destination
      let head = this.sourceNode;
      for (const eq of this.eqFilters) {
        head.connect(eq);
        head = eq;
      }
      head.connect(this.bassFilter);
      head = this.bassFilter;

      // Spatial M/S routing
      head.connect(this.spatialSplitter);
      this.spatialSplitter.connect(this.sideGain, 1);
      this.spatialSplitter.connect(this.spatialMerger, 0, 0);
      this.sideGain.connect(this.spatialMerger, 0, 1);
      this.spatialMerger.connect(this.loudnessGain);

      // Loudness -> Limiter -> Master -> Analyser & Destination
      this.loudnessGain.connect(this.limiter);
      this.limiter.connect(this.masterGain);
      this.masterGain.connect(this.analyser);
      this.masterGain.connect(this.audioCtx.destination);

      return this;
    }

    async unlockAudioContext() {
      if (this.audioCtx && this.audioCtx.state === 'suspended') {
        await this.audioCtx.resume();
      }
    }

    setEqGain(bandIndex, gainDb) {
      if (bandIndex < 0 || bandIndex >= this.eqFilters.length) return;
      const clampedGain = Math.max(-12, Math.min(12, Number(gainDb) || 0));
      this.eqGains[bandIndex] = clampedGain;
      const filter = this.eqFilters[bandIndex];
      if (filter) {
        // 20ms slew rate
        filter.gain.setTargetAtTime(clampedGain, this.audioCtx.currentTime, 0.020);
      }
      this.currentPreset = 'Custom';
    }

    setEqPreset(presetName) {
      if (presetName === 'Custom') {
        this.currentPreset = 'Custom';
        return;
      }
      const preset = this.PRESETS[presetName] || this.PRESETS['Flat'];
      this.currentPreset = presetName in this.PRESETS ? presetName : 'Flat';
      for (let i = 0; i < 5; i++) {
        const gain = preset.gains[i];
        this.eqGains[i] = gain;
        if (this.eqFilters[i]) {
          this.eqFilters[i].gain.setTargetAtTime(gain, this.audioCtx.currentTime, 0.020);
        }
      }
      this.setBassBoost(preset.bass);
      this.setSpatialVirtualizer(preset.virt);
    }

    setBassBoost(strengthPercent) {
      const clamped = Math.max(0, Math.min(100, Number(strengthPercent) || 0));
      this.bassStrength = clamped;
      // Map 0-100% to 0 to +10 dB
      const gainDb = (clamped / 100.0) * 10.0;
      if (this.bassFilter) {
        this.bassFilter.gain.setTargetAtTime(gainDb, this.audioCtx.currentTime, 0.020);
      }
    }

    setSpatialVirtualizer(strengthPercent) {
      const clamped = Math.max(0, Math.min(100, Number(strengthPercent) || 0));
      this.virtualizerStrength = clamped;
      // Map strength to side gain: 1.0 + 1.5 * (s/100)
      const sideMultiplier = 1.0 + 1.5 * (clamped / 100.0);
      if (this.sideGain) {
        this.sideGain.gain.setTargetAtTime(sideMultiplier, this.audioCtx.currentTime, 0.020);
      }
    }

    setCrossfadeDuration(seconds) {
      const val = (seconds !== null && seconds !== undefined && !isNaN(seconds)) ? Number(seconds) : 4;
      this.crossfadeDuration = Math.max(1, Math.min(12, val));
    }

    computeLoudnessGain(measuredLufs, truePeakDbTp, mode = 'TRACK') {
      const hasLufs = measuredLufs != null && !isNaN(measuredLufs);
      const hasPeak = truePeakDbTp != null && !isNaN(truePeakDbTp);
      // Nessuna misura -> unity gain (allineato alla produzione).
      if (!hasLufs && !hasPeak) return { deltaG: 0, linearGain: 1.0 };

      const targetLUFS = -16.0; // Studio / Audiophile AES TD1008
      const sourceLUFS = hasLufs ? Number(measuredLufs) : -14.0;
      const effectivePeak = hasPeak ? Number(truePeakDbTp) : -0.5;

      const deltaG_raw = targetLUFS - sourceLUFS;
      const deltaG_max = -1.0 - effectivePeak;
      const deltaG = Math.max(-12.0, Math.min(12.0, Math.min(deltaG_raw, deltaG_max)));
      const linearGain = Math.pow(10, deltaG / 20.0);

      return { deltaG, linearGain };
    }

    applyLoudnessNormalization(measuredLufs, truePeakDbTp, mode = 'TRACK') {
      const { linearGain } = this.computeLoudnessGain(measuredLufs, truePeakDbTp, mode);
      if (this.loudnessGain && this.audioCtx) {
        this.loudnessGain.gain.setTargetAtTime(linearGain, this.audioCtx.currentTime, 0.020);
      }
      return linearGain;
    }

    calculateCrossfadeGains(progress) {
      const p = Math.max(0, Math.min(1, progress));
      const vOut = Math.cos((Math.PI / 2) * p);
      const vIn = Math.sin((Math.PI / 2) * p);
      return { vOut, vIn, energy: vOut * vOut + vIn * vIn };
    }

    seek(seconds) {
      if (!this.audioElement) return;
      const dur = this.audioElement.duration || 0;
      const target = Math.max(0, Math.min(seconds, dur));
      this.audioElement.currentTime = target;
      if (this.audioElement.seek) this.audioElement.seek(target);
    }

    playTrack(track, streamUrl, metadata = {}) {
      this.currentTrack = track;
      if (this.audioElement) {
        this.audioElement.src = streamUrl || track.streamUrl;
        if (metadata.loudness_lufs !== undefined || metadata.true_peak_dbtp !== undefined) {
          this.applyLoudnessNormalization(metadata.loudness_lufs, metadata.true_peak_dbtp);
        }
        return this.audioElement.play();
      }
      return Promise.resolve();
    }

    pause() {
      if (this.audioElement) this.audioElement.pause();
    }
  }

  // ===========================================================================
  // 5. TAB SYNC MANAGER CONTRACT REFERENCE
  // ===========================================================================
  class TabSyncManager {
    constructor(app, options = {}) {
      this.app = app;
      this.channelName = options.channelName || 'sonora_tab_sync';
      this.tabId = options.tabId || (Math.random().toString(36).slice(2) + Date.now().toString(36));
      this.channel = null;
      this._listeners = new Map();
      this._isPausedByRemoteTab = false;
    }

    init() {
      try {
        const BC = (typeof BroadcastChannel !== 'undefined')
          ? BroadcastChannel
          : (typeof globalThis !== 'undefined' ? globalThis.BroadcastChannel : null);
        if (BC) {
          this.channel = new BC(this.channelName);
          this.channel.onmessage = (event) => this.handleMessage(event);
        }
      } catch (_) {
        this.channel = null;
      }
      return this;
    }

    broadcast(type, payload = {}) {
      if (!this.channel) return;
      try {
        this.channel.postMessage({
          type,
          payload,
          senderTabId: this.tabId,
          timestamp: Date.now()
        });
      } catch (_) {}
    }

    handleMessage(event) {
      if (!event || !event.data || event.data.senderTabId === this.tabId) return;
      const { type, payload } = event.data;
      const customListeners = this._listeners.get(type);
      if (customListeners) {
        for (const fn of customListeners) {
          try { fn(payload, event.data); } catch (_) {}
        }
      }
    }

    on(type, cb) {
      if (!this._listeners.has(type)) this._listeners.set(type, new Set());
      this._listeners.get(type).add(cb);
      return () => this.off(type, cb);
    }

    off(type, cb) {
      const set = this._listeners.get(type);
      if (set) set.delete(cb);
    }

    close() {
      if (this.channel) {
        try { this.channel.close(); } catch (_) {}
        this.channel = null;
      }
      this._listeners.clear();
    }
  }

  const exportObj = {
    ApiClient,
    SonoraDB,
    UniversalImporter,
    AudioEngine,
    TabSyncManager
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = exportObj;
  }
  if (typeof global !== 'undefined') {
    global.ContractReference = exportObj;
  }
})(typeof window !== 'undefined' ? window : globalThis);
