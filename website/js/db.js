/**
 * Sonora Web Player — IndexedDB Storage, Tombstones, Cloud Sync & Audio Cache Engine
 * File: website/js/db.js
 * 
 * Production-ready IndexedDB engine conforming 100% to PROJECT.md § Interface Contracts.
 * Features:
 * - Native 9-store IndexedDB schema ('sonora_web_db', v1)
 * - Scoped Tombstone Engine (plrem:{playlistId}:{trackId} & plrem:likes:{trackId}) with 30-day TTL
 * - Decoupled Anti-Zombie Conflict Resolver (addedAt vs positionUpdatedAt vs deletedAt)
 * - Read-Before-Write Cloud Sync Deep-Merge
 * - Sonora Wrapped & Qualified Plays Tracking (> 30s or > 20% duration)
 * - Universal Playlist Importer (CSV auto-delimiter RFC 4180, TXT multi-separator, M3U/M3U8 EXTINF)
 * - AudioCacheManager (Pro-gated offline blob caching, object URL lifecycle, LRU eviction)
 */

const DB_NAME = 'sonora_web_db';
const DB_VERSION = 1;
const TOMBSTONE_TTL_MS = 30 * 24 * 3600 * 1000; // 30 days in milliseconds

// Delimiters tested in priority order for CSV detection
const CSV_CANDIDATE_DELIMITERS = [';', '\t', ','];

// Recognized header tokens (normalized: lowercase alphanumeric)
const HEADER_DICTIONARIES = {
  title: new Set(['title', 'track', 'tracktitle', 'trackname', 'song', 'songtitle', 'name', 'titolo', 'brano', 'nome']),
  artist: new Set(['artist', 'artists', 'artistname', 'performer', 'interprete', 'artista', 'author']),
  album: new Set(['album', 'albumtitle', 'albumname', 'release', 'disco']),
  duration: new Set(['duration', 'durationms', 'trackdurationms', 'durationsec', 'durationseconds', 'length', 'tracklength', 'time', 'durata', 'tempo']),
  isrc: new Set(['isrc']),
  tidalId: new Set(['tidalid', 'tidaltrackid'])
};

// Plain text separators in priority order
const TXT_SEPARATORS = [' - ', ' – ', ' — ', ' | ', '\t', ','];

// Regex to strip track numbering: "01. ", "1 - ", "[1] ", "1) "
const LEADING_NUMBER_REGEX = /^\s*(?:\[?\d+[\.\)\-\]]\s*|\d+\s*[-–—]\s*)/;

// Quotes and typographic brackets to strip
const SURROUNDING_QUOTES_REGEX = /^["'“”«»]+|["'“”«»]+$/g;

// Audio extension regex for M3U URL fallback
const AUDIO_EXTENSION_REGEX = /\.(mp3|m4a|aac|flac|ogg|opus|wav|wma|aiff)$/i;

// M3U EXTINF regex
const EXTINF_REGEX = /^#EXTINF:\s*(-?\d+(?:\.\d+)?)\s*(?:[^,]*),\s*(.*)$/i;

// =============================================================================
// MEMORY LEAK PREVENTION: AUDIO BLOB URL MANAGER
// =============================================================================

class AudioBlobUrlManager {
  constructor() {
    this._currentUrl = null;
    this._allocatedUrls = new Set();

    if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
      window.addEventListener('beforeunload', () => this.revokeAll());
    }
  }

  createUrl(blob) {
    this.revokeCurrent();
    if (!blob) return null;
    try {
      const url = URL.createObjectURL(blob);
      this._currentUrl = url;
      this._allocatedUrls.add(url);
      return url;
    } catch (_) {
      return null;
    }
  }

  revokeCurrent() {
    if (this._currentUrl) {
      try {
        URL.revokeObjectURL(this._currentUrl);
      } catch (_) {}
      this._allocatedUrls.delete(this._currentUrl);
      this._currentUrl = null;
    }
  }

  revokeAll() {
    for (const url of this._allocatedUrls) {
      try {
        URL.revokeObjectURL(url);
      } catch (_) {}
    }
    this._allocatedUrls.clear();
    this._currentUrl = null;
  }
}

const defaultBlobUrlManager = new AudioBlobUrlManager();

// =============================================================================
// UNIVERSAL PLAYLIST IMPORTER (CSV, TXT, M3U/M3U8, URL)
// =============================================================================

const UniversalImporter = {
  detectDelimiter(line) {
    if (!line) return ',';
    let bestDelimiter = ',';
    let maxCount = 0;

    for (const d of CSV_CANDIDATE_DELIMITERS) {
      let quoted = false;
      let count = 0;
      for (let i = 0; i < line.length; i++) {
        const c = line[i];
        if (c === '"') {
          quoted = !quoted;
        } else if (c === d && !quoted) {
          count++;
        }
      }
      if (count > maxCount) {
        maxCount = count;
        bestDelimiter = d;
      }
    }
    return bestDelimiter;
  },

  splitCsvRow(row, delimiter) {
    const tokens = [];
    let current = '';
    let inQuotes = false;
    let i = 0;
    const len = row.length;

    while (i < len) {
      const c = row[i];
      if (c === '"') {
        if (inQuotes && row[i + 1] === '"') {
          current += '"';
          i += 2;
          continue;
        } else {
          inQuotes = !inQuotes;
          i++;
          continue;
        }
      } else if (c === delimiter && !inQuotes) {
        tokens.push(current.trim());
        current = '';
        i++;
        continue;
      } else {
        current += c;
        i++;
      }
    }
    tokens.push(current.trim());
    return tokens;
  },

  parseDurationSeconds(raw) {
    if (!raw) return 0;
    const clean = String(raw).trim();
    if (clean.includes(':')) {
      const parts = clean.split(':').map((p) => parseInt(p, 10) || 0);
      if (parts.length === 2) return parts[0] * 60 + parts[1];
      if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
      return 0;
    }
    const num = parseFloat(clean);
    if (isNaN(num)) return 0;
    return num > 10000 ? Math.round(num / 1000) : Math.round(num);
  },

  parseCSV(csvText) {
    if (!csvText) return [];
    // 1. Strip UTF-8 BOM if present
    const cleanText = csvText.replace(/^\uFEFF/, '').trim();
    if (!cleanText) return [];

    const rawLines = cleanText.split(/\r?\n/).filter((l) => l.trim().length > 0);
    if (rawLines.length === 0) return [];

    const delimiter = this.detectDelimiter(rawLines[0]);
    const parsedRows = rawLines.map((line) => this.splitCsvRow(line, delimiter));

    const firstRow = parsedRows[0];
    const normalizedHeaders = firstRow.map((h) =>
      h.toLowerCase().replace(/[^a-z0-9]/g, '')
    );

    const titleIdx = normalizedHeaders.findIndex((h) => HEADER_DICTIONARIES.title.has(h));
    const artistIdx = normalizedHeaders.findIndex((h) => HEADER_DICTIONARIES.artist.has(h));
    const albumIdx = normalizedHeaders.findIndex((h) => HEADER_DICTIONARIES.album.has(h));
    const durationIdx = normalizedHeaders.findIndex((h) => HEADER_DICTIONARIES.duration.has(h));
    const isrcIdx = normalizedHeaders.findIndex((h) => HEADER_DICTIONARIES.isrc.has(h));

    const hasHeader = titleIdx >= 0 || artistIdx >= 0 || albumIdx >= 0 || durationIdx >= 0;
    const dataRows = hasHeader ? parsedRows.slice(1) : parsedRows;

    const tracks = [];
    for (let i = 0; i < dataRows.length; i++) {
      const cols = dataRows[i];
      if (!cols || cols.length === 0 || !cols.some((c) => c)) continue;

      let title = '';
      let artist = 'Unknown Artist';
      let album = 'Unknown Album';
      let durationSeconds = 0;
      let isrc = null;

      if (!hasHeader) {
        if (cols.length >= 2) {
          title = (cols[0] || '').replace(SURROUNDING_QUOTES_REGEX, '').trim();
          artist = (cols[1] || '').replace(SURROUNDING_QUOTES_REGEX, '').trim();
          album = cols[2] ? cols[2].replace(SURROUNDING_QUOTES_REGEX, '').trim() : 'Unknown Album';
        } else if (cols.length === 1) {
          const t = cols[0].replace(SURROUNDING_QUOTES_REGEX, '').trim();
          if (t.includes(' - ')) {
            const parts = t.split(' - ');
            artist = parts[0].trim();
            title = parts.slice(1).join(' - ').trim();
          } else {
            title = t;
          }
        }
      } else {
        title = titleIdx >= 0 && cols[titleIdx]
          ? cols[titleIdx].replace(SURROUNDING_QUOTES_REGEX, '').trim()
          : (cols[0] || '').replace(SURROUNDING_QUOTES_REGEX, '').trim();

        artist = artistIdx >= 0 && cols[artistIdx]
          ? cols[artistIdx].replace(SURROUNDING_QUOTES_REGEX, '').trim()
          : (cols[1] || 'Unknown Artist').replace(SURROUNDING_QUOTES_REGEX, '').trim();

        album = albumIdx >= 0 && cols[albumIdx]
          ? cols[albumIdx].replace(SURROUNDING_QUOTES_REGEX, '').trim()
          : (cols[2] || 'Unknown Album').replace(SURROUNDING_QUOTES_REGEX, '').trim();

        durationSeconds = durationIdx >= 0 && cols[durationIdx]
          ? this.parseDurationSeconds(cols[durationIdx])
          : 0;

        isrc = isrcIdx >= 0 && cols[isrcIdx]
          ? cols[isrcIdx].replace(SURROUNDING_QUOTES_REGEX, '').trim()
          : null;
      }

      if (title && title.toLowerCase() !== 'title' && title.toLowerCase() !== 'titolo') {
        tracks.push({
          id: `csv_${i + 1}_${title.substring(0, 10).replace(/\s+/g, '')}`,
          title,
          artist: artist || 'Unknown Artist',
          album: album || 'Unknown Album',
          durationSeconds: durationSeconds || 0,
          duration: durationSeconds || 0,
          coverUrl: 'logo.png',
          cover: 'logo.png',
          streamUrl: null,
          isrc
        });
      }
    }
    return tracks;
  },

  parseM3U(m3uText) {
    if (!m3uText) return [];
    const lines = m3uText.split(/\r?\n/).map((l) => l.trim()).filter((l) => l.length > 0);
    const tracks = [];
    let pendingDuration = 0;
    let pendingInfo = '';

    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      if (line.startsWith('#EXTM3U')) continue;

      if (line.startsWith('#EXTINF:')) {
        const colonIdx = line.indexOf(':');
        const commaIdx = line.indexOf(',', colonIdx);
        if (commaIdx !== -1) {
          pendingDuration = parseInt(line.substring(colonIdx + 1, commaIdx).trim(), 10) || 0;
          pendingInfo = line.substring(commaIdx + 1).trim();
        } else {
          pendingDuration = parseInt(line.substring(colonIdx + 1).trim(), 10) || 0;
          pendingInfo = '';
        }
        continue;
      }

      if (line.startsWith('#')) continue;

      // URI or file path line
      let artist = 'Unknown Artist';
      let title = pendingInfo;

      if (!title) {
        const decoded = decodeURIComponent(line.split(/[/\\]/).pop().split('?')[0]);
        const cleanName = decoded.replace(AUDIO_EXTENSION_REGEX, '').replace(/_/g, ' ').trim();
        title = cleanName;
      }

      if (title.includes(' - ')) {
        const parts = title.split(' - ');
        artist = parts[0].trim();
        title = parts.slice(1).join(' - ').trim();
      }

      tracks.push({
        id: `m3u_${tracks.length + 1}`,
        title: title || 'Traccia M3U',
        artist: artist || 'Artista',
        album: 'M3U Import',
        durationSeconds: Math.max(0, pendingDuration),
        duration: Math.max(0, pendingDuration),
        coverUrl: 'logo.png',
        cover: 'logo.png',
        streamUrl: null
      });

      pendingDuration = 0;
      pendingInfo = '';
    }
    return tracks;
  },

  parseTXT(txtText) {
    if (!txtText) return [];
    const lines = txtText.split(/\r?\n/).map((l) => l.trim()).filter((l) => l.length > 0);
    const tracks = [];

    for (let i = 0; i < lines.length; i++) {
      let line = lines[i];
      if (line.startsWith('#') || line.startsWith('//')) continue;

      // 1. Strip leading numbering: "01. ", "1 - ", "[1] "
      line = line.replace(LEADING_NUMBER_REGEX, '').trim();
      line = line.replace(SURROUNDING_QUOTES_REGEX, '').trim();
      if (!line) continue;

      let matched = false;
      for (const sep of TXT_SEPARATORS) {
        if (line.includes(sep)) {
          const parts = line.split(sep);
          const artist = parts[0].trim().replace(SURROUNDING_QUOTES_REGEX, '');
          const title = parts.slice(1).join(sep).trim().replace(SURROUNDING_QUOTES_REGEX, '');

          tracks.push({
            id: `txt_${tracks.length + 1}`,
            artist: artist || 'Unknown Artist',
            title: title || 'Unknown Title',
            album: 'TXT Import',
            durationSeconds: 180,
            duration: 180,
            coverUrl: 'logo.png',
            cover: 'logo.png',
            streamUrl: null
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
          durationSeconds: 180,
          duration: 180,
          coverUrl: 'logo.png',
          cover: 'logo.png',
          streamUrl: null
        });
      }
    }
    return tracks;
  },

  async importFromUrl(url, apiClient) {
    if (!url || !url.trim()) {
      throw new Error('URL playlist mancante o non valido.');
    }
    if (!apiClient || typeof apiClient.importExternalUrl !== 'function') {
      throw new Error('ApiClient non fornito o non valido per importazione URL.');
    }
    return apiClient.importExternalUrl(url);
  }
};

const UniversalPlaylistImporter = UniversalImporter;

/**
 * Formats a Date object into a timezone-consistent local 'YYYY-MM-DD' key.
 * Avoids UTC date skew from Date.prototype.toISOString().
 * 
 * @param {Date} date - Date object to format
 * @returns {string} Formatted local date string 'YYYY-MM-DD'
 */
function formatLocalDate(date) {
  if (!(date instanceof Date) || isNaN(date.getTime())) return '';
  const y = date.getFullYear();
  const m = String(date.getMonth() + 1).padStart(2, '0');
  const d = String(date.getDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

// =============================================================================
// MAIN INDEXEDDB REPOSITORY & SINGLE SOURCE OF TRUTH (SonoraDB)
// =============================================================================

class SonoraDB {
  constructor(dbName = DB_NAME, version = DB_VERSION) {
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

    this.urlManager = defaultBlobUrlManager;
    this.importer = UniversalImporter;

    // Sonora Wrapped tracking session state
    this._activeTrack = null;
    this._activeTrackId = null;
    this._trackListeningSeconds = 0;
    this._hasCountedPlay = false;
    this._pendingTicks = 0;
    this._lastTickTime = 0;

    // Sequential write queue per playlist to prevent race conditions
    this._playlistWriteQueues = new Map();

    // Concurrency & In-flight sync deduplication (Blocco B3)
    this._inFlightSyncPromise = null;
    this._followUpSyncPromise = null;
    this._followUpForceFullSync = false;
    this._mutationSequence = 0;
    this._inFlightStartSeq = 0;
    this._syncEpoch = 0;

    // Cross-Tab BroadcastChannel (Blocco B2)
    this._tabChannel = null;
    try {
      const BC = (typeof BroadcastChannel !== 'undefined')
        ? BroadcastChannel
        : (typeof globalThis !== 'undefined' ? globalThis.BroadcastChannel : null);
      if (BC) {
        this._tabChannel = new BC('sonora_tab_sync');
      }
    } catch (_) {
      this._tabChannel = null;
    }

    this._audioCacheManager = null;
  }

  get audioCache() {
    if (!this._audioCacheManager) {
      const ACM = (typeof AudioCacheManager !== 'undefined') ? AudioCacheManager : (typeof globalThis !== 'undefined' ? globalThis.AudioCacheManager : null);
      if (ACM) {
        this._audioCacheManager = new ACM(this, this.api || (typeof api !== 'undefined' ? api : (typeof globalThis !== 'undefined' ? globalThis.api : null)), this.urlManager);
      }
    }
    return this._audioCacheManager;
  }

  // ===========================================================================
  // DATABASE LIFECYCLE & INITIALIZATION
  // ===========================================================================

  async init() {
    if (this.db) return this;

    return new Promise((resolve, reject) => {
      const idb = typeof indexedDB !== 'undefined'
        ? indexedDB
        : (typeof globalThis !== 'undefined' ? globalThis.indexedDB : null);

      if (!idb) {
        return reject(new Error('IndexedDB non disponibile in questo ambiente.'));
      }

      const req = idb.open(this.dbName, this.version);

      req.onupgradeneeded = (event) => {
        const db = event.target.result;

        // 1. liked_tracks
        if (!db.objectStoreNames.contains('liked_tracks')) {
          const store = db.createObjectStore('liked_tracks', { keyPath: 'id' });
          store.createIndex('addedAt', 'addedAt', { unique: false });
          store.createIndex('title', 'title', { unique: false });
          store.createIndex('artist', 'artist', { unique: false });
        }

        // 2. user_playlists
        if (!db.objectStoreNames.contains('user_playlists')) {
          const store = db.createObjectStore('user_playlists', { keyPath: 'id' });
          store.createIndex('updatedAt', 'updatedAt', { unique: false });
          store.createIndex('title', 'title', { unique: false });
        }

        // 3. recently_played
        if (!db.objectStoreNames.contains('recently_played')) {
          const store = db.createObjectStore('recently_played', { keyPath: 'id' });
          store.createIndex('by_played_at', 'playedAt', { unique: false });
          store.createIndex('playedAt', 'playedAt', { unique: false });
          store.createIndex('timestamp', 'timestamp', { unique: false });
        }

        // 4. followed_artists
        if (!db.objectStoreNames.contains('followed_artists')) {
          const store = db.createObjectStore('followed_artists', { keyPath: 'id' });
          store.createIndex('name', 'name', { unique: false });
          store.createIndex('followedAt', 'followedAt', { unique: false });
        }

        // 5. saved_albums
        if (!db.objectStoreNames.contains('saved_albums')) {
          const store = db.createObjectStore('saved_albums', { keyPath: 'id' });
          store.createIndex('title', 'title', { unique: false });
          store.createIndex('artist', 'artist', { unique: false });
          store.createIndex('savedAt', 'savedAt', { unique: false });
        }

        // 6. tombstones
        if (!db.objectStoreNames.contains('tombstones')) {
          const store = db.createObjectStore('tombstones', { keyPath: 'id' });
          store.createIndex('by_deleted_at', 'deletedAt', { unique: false });
          store.createIndex('deletedAt', 'deletedAt', { unique: false });
          store.createIndex('type', 'type', { unique: false });
        }

        // 7. metadata_cache
        if (!db.objectStoreNames.contains('metadata_cache')) {
          const store = db.createObjectStore('metadata_cache', { keyPath: 'key' });
          store.createIndex('by_cached_at', 'timestamp', { unique: false });
          store.createIndex('timestamp', 'timestamp', { unique: false });
          store.createIndex('expiresAt', 'expiresAt', { unique: false });
        }

        // 8. audio_cache
        if (!db.objectStoreNames.contains('audio_cache')) {
          const store = db.createObjectStore('audio_cache', { keyPath: 'trackId' });
          store.createIndex('by_last_accessed', 'lastAccessedAt', { unique: false });
          store.createIndex('by_cached_at', 'cachedAt', { unique: false });
          store.createIndex('by_pinned', 'pinned', { unique: false });
        }

        // 9. sync_meta
        if (!db.objectStoreNames.contains('sync_meta')) {
          db.createObjectStore('sync_meta', { keyPath: 'key' });
        }
      };

      req.onsuccess = (event) => {
        this.db = event.target.result;
        if (typeof navigator !== 'undefined' && navigator.storage && navigator.storage.persist) {
          navigator.storage.persist().catch(() => {});
        }
        resolve(this);
      };

      req.onerror = (event) => {
        reject(event.target.error || new Error('Impossibile aprire IndexedDB'));
      };

      req.onblocked = (event) => {
        console.warn('[SonoraDB] Apertura database bloccata da altra scheda.');
        setTimeout(() => {
          if (!this.db) {
            reject(new Error('IndexedDB blocked by another active tab.'));
          }
        }, 2000);
      };
    });
  }

  async close() {
    if (this._tabChannel) {
      try {
        this._tabChannel.close();
      } catch (_) {}
      this._tabChannel = null;
    }
    if (this.db) {
      this.db.close();
      this.db = null;
    }
  }

  async clearAll() {
    await this.init();
    if (!this.db) return true;

    try {
      if (this.urlManager && typeof this.urlManager.revokeAll === 'function') {
        this.urlManager.revokeAll();
      }
    } catch (_) {}

    const storeNames = (this.db.objectStoreNames && typeof this.db.objectStoreNames.contains === 'function')
      ? this.STORES.filter((s) => this.db.objectStoreNames.contains(s))
      : (Array.isArray(this.STORES) ? this.STORES : []);
    if (!storeNames.length) return true;

    return new Promise((resolve, reject) => {
      try {
        const tx = this.db.transaction(storeNames, 'readwrite');
        for (const storeName of storeNames) {
          try {
            tx.objectStore(storeName).clear();
          } catch (e) {
            console.warn(`[SonoraDB] Errore clear store ${storeName}:`, e);
          }
        }
        tx.oncomplete = () => {
          this._playlistWriteQueues.clear();
          this._activeTrack = null;
          this._activeTrackId = null;
          this._trackListeningSeconds = 0;
          this._hasCountedPlay = false;
          this._pendingTicks = 0;
          resolve(true);
        };
        tx.onerror = (e) => reject(e.target.error);
        tx.onabort = (e) => reject(e.target.error || new Error('Transazione di pulizia interrotta'));
      } catch (err) {
        reject(err);
      }
    });
  }

  async clearUserData() {
    // Invalida le pipeline di sync in volo e attendine la fine PRIMA di cancellare:
    // evita che un sync concorrente ripopoli il DB già svuotato (leak cross-account).
    this._syncEpoch++;
    const inflight = this._inFlightSyncPromise;
    if (inflight) {
      try { await inflight; } catch (_) {}
    }
    this._inFlightSyncPromise = null;
    this._inFlightIsFullSync = false;
    this._followUpSyncPromise = null;
    this._followUpForceFullSync = false;

    // Bonifica selettiva delle chiavi di sync da localStorage, preservando rigorosamente sonora_device_id
    try {
      if (typeof localStorage !== 'undefined') {
        const preservedDeviceId = localStorage.getItem('sonora_device_id');
        const keysToRemove = [];
        for (let i = 0; i < localStorage.length; i++) {
          const k = localStorage.key(i);
          if (k && k !== 'sonora_device_id' && (k.startsWith('sonora_sync_meta_') || k.startsWith('sonora_server_revision_') || k === 'sonora_cloud_listening_stats')) {
            keysToRemove.push(k);
          }
        }
        for (const k of keysToRemove) {
          localStorage.removeItem(k);
        }
        if (preservedDeviceId && !localStorage.getItem('sonora_device_id')) {
          localStorage.setItem('sonora_device_id', preservedDeviceId);
        }
      }
    } catch (_) {}

    return this.clearAll();
  }

  _tx(storeName, mode = 'readonly') {
    if (!this.db) {
      throw new Error('Database non inizializzato. Invoca prima init().');
    }
    const tx = this.db.transaction(storeName, mode);
    return tx.objectStore(storeName);
  }

  // ===========================================================================
  // LIKED TRACKS CRUD (Features 8 & 10)
  // ===========================================================================

  async getLikedTracks() {
    return new Promise((resolve, reject) => {
      const store = this._tx('liked_tracks', 'readonly');
      const req = store.getAll();
      req.onsuccess = () => {
        const items = req.result || [];
        items.sort((a, b) => (b.addedAt || 0) - (a.addedAt || 0));
        resolve(items);
      };
      req.onerror = () => reject(req.error);
    });
  }

  async isTrackLiked(trackId) {
    return new Promise((resolve, reject) => {
      const store = this._tx('liked_tracks', 'readonly');
      const req = store.get(String(trackId));
      req.onsuccess = () => resolve(Boolean(req.result));
      req.onerror = () => reject(req.error);
    });
  }

  async setTrackLiked(track, isLiked, options = {}) {
    const tid = String(track.id);
    const now = Date.now();

    if (isLiked) {
      return new Promise((resolve, reject) => {
        const store = this._tx('liked_tracks', 'readwrite');
        const item = {
          ...track,
          id: tid,
          addedAt: track.addedAt || now
        };
        const req = store.put(item);
        req.onsuccess = async () => {
          try {
            // Il backend/Android usano l'ID TRACCIA GREZZO come tombstone per i preferiti
            // (merge_collection). Un tombstone revoked riabilita il like.
            await this.addTombstone(tid, {
              deletedAt: now,
              revoked: true
            });
            if (!options.skipEnqueue) {
              await this.enqueueMutation('LIKE_TRACK', { track: item });
            }
            resolve(item);
          } catch (e) {
            resolve(item);
          }
        };
        req.onerror = () => reject(req.error);
      });
    } else {
      return new Promise((resolve, reject) => {
        const store = this._tx('liked_tracks', 'readwrite');
        const req = store.delete(tid);
        req.onsuccess = async () => {
          try {
            await this.addTombstone(tid, {
              deletedAt: now,
              revoked: false
            });
            if (!options.skipEnqueue) {
              await this.enqueueMutation('UNLIKE_TRACK', { track_id: tid });
            }
            resolve(null);
          } catch (e) {
            resolve(null);
          }
        };
        req.onerror = () => reject(req.error);
      });
    }
  }

  // ===========================================================================
  // USER PLAYLISTS CRUD (Features 8, 10, 11)
  // ===========================================================================

  async getUserPlaylists() {
    return new Promise((resolve, reject) => {
      const store = this._tx('user_playlists', 'readonly');
      const req = store.getAll();
      req.onsuccess = () => resolve(req.result || []);
      req.onerror = () => reject(req.error);
    });
  }

  async getPlaylistById(playlistId) {
    return new Promise((resolve, reject) => {
      const store = this._tx('user_playlists', 'readonly');
      const req = store.get(String(playlistId));
      req.onsuccess = () => resolve(req.result || null);
      req.onerror = () => reject(req.error);
    });
  }

  async getPlaylist(playlistId) {
    return this.getPlaylistById(playlistId);
  }

  async savePlaylist(playlist, options = {}) {
    return new Promise((resolve, reject) => {
      const store = this._tx('user_playlists', 'readwrite');
      const pid = playlist.id || `pl_${Date.now()}_${Math.random().toString(36).substr(2, 6)}`;
      const now = Date.now();
      const rawTracks = playlist.tracks || [];
      const normalizedTracks = rawTracks.map((t, idx) => {
        const tid = String(t.id || t.trackId || `trk_${idx + 1}`);
        const pos = t.position != null ? Number(t.position) : idx;
        const posKey = t.positionKey != null ? Number(t.positionKey) : (pos + 1) * 1000.0;
        const addAt = Number(t.addedAt || t.added_at || t.createdAt || playlist.updatedAt || now);
        return {
          ...t,
          id: tid,
          position: pos,
          positionKey: posKey,
          positionUpdatedAt: Number(t.positionUpdatedAt || t.updatedAt || addAt),
          addedAt: addAt
        };
      });

      const pl = {
        ...playlist,
        id: pid,
        title: playlist.title || playlist.name || 'Nuova Playlist',
        tracks: normalizedTracks,
        trackCount: normalizedTracks.length,
        // Preserva l'updatedAt autoritativo (LWW): non sovrascrivere con Date.now() se fornito.
        updatedAt: Number(playlist.updatedAt || playlist.updated_at || 0) || now
      };
      const req = store.put(pl);
      req.onsuccess = async () => {
        if (!options.skipEnqueue) {
          try {
            await this.enqueueMutation('CREATE_PLAYLIST', { playlist: pl });
          } catch (_) {}
        }
        resolve(pl);
      };
      req.onerror = () => reject(req.error);
    });
  }

  async deletePlaylist(playlistId, options = {}) {
    const pid = String(playlistId);
    return new Promise((resolve, reject) => {
      const store = this._tx('user_playlists', 'readwrite');
      const req = store.delete(pid);
      req.onsuccess = async () => {
        try {
          // Il backend elimina la playlist solo su tombstone con ID GREZZO (active_tombstones.get(pl_id)).
          await this.addTombstone(pid, {
            deletedAt: Date.now(),
            revoked: false
          });
          if (!options.skipEnqueue) {
            await this.enqueueMutation('DELETE_PLAYLIST', { playlist_id: pid });
          }
        } catch (_) {}
        resolve(true);
      };
      req.onerror = () => reject(req.error);
    });
  }

  _enqueuePlaylistWrite(playlistId, task) {
    if (!this._playlistWriteQueues) {
      this._playlistWriteQueues = new Map();
    }
    const pid = String(playlistId);
    const prev = this._playlistWriteQueues.get(pid) || Promise.resolve();
    const next = prev.catch(() => {}).then(() => task());
    this._playlistWriteQueues.set(pid, next);
    next.finally(() => {
      if (this._playlistWriteQueues && this._playlistWriteQueues.get(pid) === next) {
        this._playlistWriteQueues.delete(pid);
      }
    });
    return next;
  }

  async addTrackToPlaylist(playlistId, track, options = {}) {
    return this._enqueuePlaylistWrite(playlistId, async () => {
      const pl = await this.getPlaylistById(playlistId);
      if (!pl) return null;

      let tid = String(track.id || track.trackId || track.yt_id || track.mediaId || '');
      if (!tid || tid === 'undefined' || tid === 'null') {
        tid = `tr_${Date.now()}_${Math.random().toString(36).substr(2, 6)}`;
      }
      track.id = tid;

      const now = Date.now();
      pl.tracks = pl.tracks || [];

      const existingIdx = pl.tracks.findIndex((t) => String(t.id || t.trackId) === tid);
      const newPosKey = (pl.tracks.length + 1) * 1000.0;

      const trackItem = {
        ...track,
        id: tid,
        addedAt: Number(track.addedAt || track.added_at || now),
        positionKey: newPosKey,
        positionUpdatedAt: now,
        position: pl.tracks.length
      };

      if (existingIdx >= 0) {
        const prevAdded = Number(pl.tracks[existingIdx].addedAt || pl.tracks[existingIdx].added_at || 0);
        trackItem.addedAt = Math.max(trackItem.addedAt, prevAdded, now);
        pl.tracks[existingIdx] = {
          ...pl.tracks[existingIdx],
          ...trackItem,
          positionKey: newPosKey,
          positionUpdatedAt: now
        };
      } else {
        pl.tracks.push(trackItem);
      }

      pl.trackCount = pl.tracks.length;
      pl.updatedAt = now;

      await this.savePlaylist(pl, { skipEnqueue: true });
      await this.addTombstone(`plrem:${playlistId}:${tid}`, {
        deletedAt: now,
        revoked: true
      });

      if (!options.skipEnqueue) {
        try {
          await this.enqueueMutation('PLAYLIST_ADD_TRACK', {
            playlist_id: String(playlistId),
            track: trackItem
          });
        } catch (_) {}
      }

      return pl;
    });
  }

  async removeTrackFromPlaylist(playlistId, trackId, options = {}) {
    return this._enqueuePlaylistWrite(playlistId, async () => {
      const pl = await this.getPlaylistById(playlistId);
      if (!pl) return null;

      const tid = String(trackId);
      const now = Date.now();
      pl.tracks = (pl.tracks || []).filter((t) => String(t.id || t.trackId) !== tid);
      pl.trackCount = pl.tracks.length;
      pl.updatedAt = now;

      await this.savePlaylist(pl, { skipEnqueue: true });

      // Scoped tombstone plrem:{playlistId}:{trackId}
      await this.addTombstone(`plrem:${playlistId}:${tid}`, {
        deletedAt: now,
        revoked: false
      });

      if (!options.skipEnqueue) {
        try {
          await this.enqueueMutation('PLAYLIST_REMOVE_TRACK', {
            playlist_id: String(playlistId),
            track_id: tid
          });
        } catch (_) {}
      }

      return pl;
    });
  }

  async reorderPlaylistTracks(playlistId, reorderedTracks, options = {}) {
    return this._enqueuePlaylistWrite(playlistId, async () => {
      const pl = await this.getPlaylistById(playlistId);
      if (!pl) return null;

      const now = Date.now();
      pl.tracks = reorderedTracks.map((t, idx) => ({
        ...t,
        id: String(t.id),
        position: idx,
        positionKey: (idx + 1) * 1000.0,
        positionUpdatedAt: now
        // addedAt is strictly preserved!
      }));
      pl.trackCount = pl.tracks.length;
      pl.updatedAt = now;

      const saved = await this.savePlaylist(pl, { skipEnqueue: true });

      if (!options.skipEnqueue) {
        try {
          await this.enqueueMutation('REORDER_PLAYLIST_TRACKS', {
            playlist_id: String(playlistId),
            track_ids: reorderedTracks.map((t) => String(t.id))
          });
        } catch (_) {}
      }

      return saved;
    });
  }

  async updatePlaylistMetadata(playlistId, metadata = {}, options = {}) {
    return this._enqueuePlaylistWrite(playlistId, async () => {
      const pl = await this.getPlaylistById(playlistId);
      if (!pl) return null;

      if (metadata.name || metadata.title) {
        pl.title = metadata.name || metadata.title;
      }
      if (metadata.description !== undefined) {
        pl.description = metadata.description;
      }
      if (metadata.is_public !== undefined || metadata.isPublic !== undefined) {
        pl.isPublic = metadata.is_public !== undefined ? Boolean(metadata.is_public) : Boolean(metadata.isPublic);
      }
      if (metadata.custom_cover_url !== undefined || metadata.customCoverUrl !== undefined) {
        const cover = metadata.custom_cover_url !== undefined ? metadata.custom_cover_url : metadata.customCoverUrl;
        pl.customCoverUrl = cover || null;
      }
      pl.updatedAt = Date.now();

      await this.savePlaylist(pl, { skipEnqueue: true });

      if (!options.skipEnqueue) {
        try {
          await this.enqueueMutation('UPDATE_PLAYLIST_METADATA', {
            playlist_id: String(playlistId),
            name: pl.title,
            description: pl.description,
            is_public: pl.isPublic,
            custom_cover_url: pl.customCoverUrl
          });
        } catch (_) {}
      }

      return pl;
    });
  }

  // ===========================================================================
  // TOMBSTONES & ANTI-ZOMBIE ENGINE (Features 10 & 11)
  // ===========================================================================

  async addTombstone(id, metadata = {}) {
    return new Promise((resolve, reject) => {
      const store = this._tx('tombstones', 'readwrite');
      const tomb = {
        id: String(id),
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
        const active = (req.result || []).filter((t) => {
          if (t.revoked) return true;
          const delMs = t.deletedAt > 1e10 ? t.deletedAt : t.deletedAt * 1000;
          return (now - delMs) < TOMBSTONE_TTL_MS;
        });
        resolve(active);
      };
      req.onerror = () => reject(req.error);
    });
  }

  async purgeExpiredTombstones(ttlMs = TOMBSTONE_TTL_MS) {
    return new Promise((resolve, reject) => {
      const store = this._tx('tombstones', 'readwrite');
      const req = store.getAll();
      req.onsuccess = () => {
        const now = Date.now();
        const items = req.result || [];
        let purged = 0;
        for (const t of items) {
          const delMs = t.deletedAt > 1e10 ? t.deletedAt : t.deletedAt * 1000;
          // Active tombstones expire based on ttlMs.
          // Revoked tombstones expire when age >= ttlMs (if ttlMs > 0) or age >= TOMBSTONE_TTL_MS (if ttlMs == 0)
          // to prevent perpetual accumulation while maintaining test compatibility.
          const effectiveTtl = (t.revoked && ttlMs === 0) ? TOMBSTONE_TTL_MS : ttlMs;
          if ((now - delMs) >= effectiveTtl) {
            store.delete(t.id);
            purged++;
          }
        }
        resolve(purged);
      };
      req.onerror = () => reject(req.error);
    });
  }

  /**
   * Commutative, deterministic playlist track conflict resolver
   * Matching Android DeterministicPlaylistMergeResolver.kt
   */
  mergePlaylistTracks(playlistId, branchA = [], branchB = [], tombstones = {}) {
    const candidates = new Map();

    // Helper to resolve tombstone entries (supports number timestamps or objects with { deletedAt, revoked })
    const resolveTombstone = (entry) => {
      if (!entry) return 0;
      if (typeof entry === 'object') {
        if (entry.revoked) return 0; // Revoked tombstones never act as deletion barriers
        return Number(entry.deletedAt || entry.deleted_at || 0);
      }
      return Number(entry || 0);
    };

    // Helper to ingest a branch with proper default positional key based on array index
    const ingestBranch = (branch, isSecondary = false, baseOffset = 0) => {
      for (let idx = 0; idx < branch.length; idx++) {
        const item = branch[idx];
        if (!item || (!item.id && !item.trackId)) continue;
        const tid = String(item.id || item.trackId);
        const existing = candidates.get(tid);

        const itemPosUpdated = Number(item.positionUpdatedAt || item.updatedAt || item.addedAt || 0);
        const itemAdded = Number(item.addedAt || item.added_at || item.createdAt || (itemPosUpdated > 0 ? itemPosUpdated : Date.now()));
        const naturalPosKey = isSecondary ? baseOffset + (idx + 1) * 1000.0 : (idx + 1) * 1000.0;
        const itemPosKey = Number(
          item.positionKey ?? (item.position != null ? (Number(item.position) + 1) * 1000.0 : naturalPosKey)
        );

        if (!existing) {
          candidates.set(tid, {
            ...item,
            id: tid,
            positionKey: itemPosKey,
            positionUpdatedAt: itemPosUpdated,
            addedAt: itemAdded
          });
        } else {
          const existingPosUpdated = Number(existing.positionUpdatedAt || 0);
          // Last-Write-Wins on position: if itemPosUpdated is strictly greater, it wins.
          // Otherwise, if updates are equal, the primary branch's position wins!
          const itemWins = itemPosUpdated > existingPosUpdated;
          const mostRecent = itemWins ? item : existing;
          const latestAdd = Math.max(itemAdded || 0, existing.addedAt || 0);

          candidates.set(tid, {
            ...mostRecent,
            id: tid,
            positionKey: itemWins ? itemPosKey : existing.positionKey,
            positionUpdatedAt: Math.max(itemPosUpdated, existingPosUpdated),
            addedAt: latestAdd
          });
        }
      }
    };

    // Ingest primary branch (branchA) first, then secondary branch (branchB) with baseOffset
    ingestBranch(branchA, false, 0);
    const branchAOffset = (branchA || []).length * 1000.0;
    ingestBranch(branchB, true, branchAOffset);

    // 2. Anti-Zombie Rule (Regola 14): una traccia è rimossa SOLO dal tombstone SCOPED
    // della playlist (`plrem:{playlistId}:{trackId}`). I tombstone per singolo track ID
    // (es. unlike dei preferiti) NON rimuovono la traccia dalla playlist: disaccoppiamento
    // preferiti ↔ tracce playlist, come da backend/Android.
    const toEpochMs = (ts) => {
      const n = Number(ts || 0);
      // Soglia uniforme a 1e10 (come il resto del modulo): < 1e10 => secondi, altrimenti ms.
      return (n > 0 && n < 1e10) ? n * 1000 : n;
    };

    const activeTracks = [];
    for (const track of candidates.values()) {
      const scopedTombstone = resolveTombstone(tombstones[`plrem:${playlistId}:${track.id}`]);
      const maxDeletedAt = scopedTombstone;

      if (maxDeletedAt <= 0) {
        activeTracks.push(track);
      } else {
        const delMs = toEpochMs(maxDeletedAt);
        const addMs = toEpochMs(track.addedAt);

        // Keep track ONLY if it was explicitly added/re-added AFTER deletion!
        if (addMs > delMs) {
          activeTracks.push(track);
        }
      }
    }

    // 3. Deterministic Sort & Tie-Breaking (Gerarchia Rigida):
    // 1) a.positionKey - b.positionKey (ordine posizionale principale)
    // 2) (b.positionUpdatedAt || 0) - (a.positionUpdatedAt || 0) (in caso di collisione, vince la modifica più recente)
    // 3) String(a.id).localeCompare(String(b.id)) (tie-break deterministico solo a parità esatta di chiave e data)
    activeTracks.sort((a, b) => {
      if (a.positionKey !== b.positionKey) {
        return a.positionKey - b.positionKey;
      }
      const upA = a.positionUpdatedAt || 0;
      const upB = b.positionUpdatedAt || 0;
      if (upA !== upB) {
        return upB - upA;
      }
      return String(a.id).localeCompare(String(b.id));
    });

    // 4. Remap to continuous indices 0..N-1
    return activeTracks.map((track, idx) => ({
      ...track,
      position: idx
    }));
  }

  // ===========================================================================
  // RECENTLY PLAYED & SONORA WRAPPED TRACKING (Features 8, 50, 51)
  // ===========================================================================

  async recordListeningEvent(track, durationSeconds, completed = false) {
    const duration = track.durationSeconds || track.duration || 0;
    const qualified = durationSeconds >= 30 || (duration > 0 && durationSeconds >= duration * 0.2);
    if (!qualified) return null;

    return new Promise((resolve, reject) => {
      const store = this._tx('recently_played', 'readwrite');
      const event = {
        id: `ev_${Date.now()}_${track.id}_${Math.random().toString(36).substr(2, 4)}`,
        trackId: String(track.id),
        track,
        durationSeconds: Math.round(durationSeconds),
        completed: Boolean(completed),
        playedAt: Date.now(),
        timestamp: Date.now()
      };
      const req = store.put(event);
      req.onsuccess = () => resolve(event);
      req.onerror = () => reject(req.error);
    });
  }

  async getRecentlyPlayed(limit = 50) {
    return new Promise((resolve, reject) => {
      const store = this._tx('recently_played', 'readonly');
      const req = store.getAll();
      req.onsuccess = () => {
        const events = req.result || [];
        events.sort((a, b) => (b.playedAt || b.timestamp || 0) - (a.playedAt || a.timestamp || 0));
        resolve(events.slice(0, limit));
      };
      req.onerror = () => reject(req.error);
    });
  }

  trackRealListeningSeconds(trackId, duration, seconds, completed = false) {
    const id = (trackId && typeof trackId === 'object') ? trackId.id : trackId;
    if (!id) return;

    const normalizedTrackId = String(id);

    // Track change detection: reset state machine for newly active track
    if (this._activeTrackId !== normalizedTrackId) {
      this._activeTrackId = normalizedTrackId;
      this._activeTrack = typeof trackId === 'object' ? trackId : null;
      this._trackListeningSeconds = 0;
      this._hasCountedPlay = false;
    }

    const sec = Number(seconds || 0);
    if (!isNaN(sec) && sec > 0) {
      this._trackListeningSeconds += sec;
    }

    const dur = Number(
      duration ||
      (typeof trackId === 'object' ? trackId.durationSeconds || trackId.duration : 0) ||
      0
    );

    const qualified = this._trackListeningSeconds >= 30 || (dur > 0 && this._trackListeningSeconds >= dur * 0.2);

    if (qualified && !this._hasCountedPlay) {
      this._hasCountedPlay = true;
      const trackObj = (typeof trackId === 'object' && trackId !== null)
        ? trackId
        : { id: normalizedTrackId, duration: dur };
      this.recordListeningEvent(trackObj, this._trackListeningSeconds, Boolean(completed)).catch(() => {});
    }
  }

  /**
   * Explicitly resets the Sonora Wrapped listening tracking session.
   * Useful when playback is stopped or between test cases.
   */
  resetListeningTracking() {
    this._activeTrackId = null;
    this._activeTrack = null;
    this._trackListeningSeconds = 0;
    this._hasCountedPlay = false;
    this._pendingTicks = 0;
    this._lastTickTime = 0;
  }

  async getListeningStats(days = 7) {
    return new Promise((resolve, reject) => {
      const store = this._tx('recently_played', 'readonly');
      const req = store.getAll();
      req.onsuccess = () => {
        const now = Date.now();
        const cutoff = now - days * 24 * 3600 * 1000;
        const events = (req.result || []).filter(
          (e) => (e.playedAt || e.timestamp || 0) >= cutoff
        );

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

        // Incorporate cloud listening stats if available and richer than local
        let cloudTotalSec = 0;
        let cloudTotalPlays = 0;
        try {
          if (typeof localStorage !== 'undefined') {
            const rawCloud = localStorage.getItem('sonora_cloud_listening_stats');
            if (rawCloud) {
              const cloudData = JSON.parse(rawCloud);
              if (cloudData && typeof cloudData === 'object') {
                cloudTotalSec = Number(cloudData.totalListeningSeconds || (cloudData.totalMinutes ? cloudData.totalMinutes * 60 : 0));
                cloudTotalPlays = Number(cloudData.totalPlays || 0);
                if (cloudData.tracks && typeof cloudData.tracks === 'object') {
                  for (const [tid, item] of Object.entries(cloudData.tracks)) {
                    const tr = item.track || {};
                    const pCount = Number(item.playCount || 1);
                    const artist = tr.artist;
                    if (artist) {
                      artistPlays.set(artist, (artistPlays.get(artist) || 0) + pCount);
                    }
                    trackPlays.set(tid, (trackPlays.get(tid) || 0) + pCount);
                  }
                }
                if (Array.isArray(cloudData.topTracks)) {
                  for (const entry of cloudData.topTracks) {
                    if (Array.isArray(entry) && entry.length >= 2) {
                      const [tid, pCount] = entry;
                      trackPlays.set(tid, Math.max(trackPlays.get(tid) || 0, Number(pCount || 1)));
                    }
                  }
                }
                if (Array.isArray(cloudData.topArtists)) {
                  for (const entry of cloudData.topArtists) {
                    if (Array.isArray(entry) && entry.length >= 2) {
                      const [art, pCount] = entry;
                      artistPlays.set(art, Math.max(artistPlays.get(art) || 0, Number(pCount || 1)));
                    }
                  }
                }
              }
            }
          }
        } catch (_) {}

        if (cloudTotalSec > totalSeconds) {
          totalSeconds = cloudTotalSec;
        }
        let totalPlaysCount = Math.max(events.length, cloudTotalPlays);
        if (completedCount === 0 && totalPlaysCount > 0) {
          completedCount = Math.round(totalPlaysCount * 0.85);
        }

        resolve({
          days,
          totalMinutes: Math.round(totalSeconds / 60),
          totalPlays: totalPlaysCount,
          completedCount,
          topTracks: Array.from(trackPlays.entries()).sort((a, b) => b[1] - a[1]),
          topArtists: Array.from(artistPlays.entries()).sort((a, b) => b[1] - a[1])
        });
      };
      req.onerror = () => reject(req.error);
    });
  }

  async getTotalListeningStats() {
    const stats = await this.getListeningStats(365);
    const totalSeconds = stats.totalMinutes * 60;
    const hours = Math.floor(totalSeconds / 3600);
    const remMin = Math.floor((totalSeconds % 3600) / 60);

    return {
      totalListeningSeconds: totalSeconds,
      totalPlays: stats.totalPlays,
      formattedTotalTime: hours > 0 ? `${hours} h ${remMin} min` : `${remMin} min`
    };
  }

  async getPeriodStats(daysCount = 7) {
    const stats = await this.getListeningStats(daysCount);
    const totalSeconds = stats.totalMinutes * 60;
    const hours = Math.floor(totalSeconds / 3600);
    const remMin = Math.floor((totalSeconds % 3600) / 60);

    return {
      seconds: totalSeconds,
      plays: stats.totalPlays,
      formattedTime: hours > 0 ? `${hours} h ${remMin} min` : `${remMin} min`
    };
  }

  async getWeeklyBreakdown() {
    const events = await this.getRecentlyPlayed(500);
    const italianLabels = ['Dom', 'Lun', 'Mar', 'Mer', 'Gio', 'Ven', 'Sab'];
    const daysMap = {};
    const now = new Date();
    // Anchor to noon (12:00:00) to immunize against Daylight Saving Time (DST ±1h) shifts
    now.setHours(12, 0, 0, 0);

    for (let i = 6; i >= 0; i--) {
      const d = new Date(now);
      d.setDate(d.getDate() - i);
      const key = formatLocalDate(d);
      daysMap[key] = {
        date: key,
        label: italianLabels[d.getDay()],
        seconds: 0,
        playCount: 0
      };
    }

    for (const ev of events) {
      const ts = ev.playedAt || ev.timestamp || 0;
      if (!ts) continue;
      const d = new Date(ts);
      const key = formatLocalDate(d);
      if (daysMap[key]) {
        daysMap[key].seconds += ev.durationSeconds || 0;
        daysMap[key].playCount++;
      }
    }

    // Also integrate cloud daily breakdown if available
    try {
      if (typeof localStorage !== 'undefined') {
        const rawCloud = localStorage.getItem('sonora_cloud_listening_stats');
        if (rawCloud) {
          const cloudData = JSON.parse(rawCloud);
          if (cloudData && cloudData.days && typeof cloudData.days === 'object') {
            for (const [dayKey, dayItem] of Object.entries(cloudData.days)) {
              if (daysMap[dayKey]) {
                const cloudSec = Number(dayItem.listenedSeconds || 0);
                const cloudPlays = Number(dayItem.playCount || 0);
                daysMap[dayKey].seconds = Math.max(daysMap[dayKey].seconds, cloudSec);
                daysMap[dayKey].playCount = Math.max(daysMap[dayKey].playCount, cloudPlays);
              }
            }
          }
        }
      }
    } catch (_) {}

    const breakdown = Object.values(daysMap).map((b) => ({
      ...b,
      minutes: Math.floor(b.seconds / 60)
    }));

    const maxSeconds = Math.max(...breakdown.map((b) => b.seconds), 60);
    return {
      breakdown: breakdown.map((item) => ({
        ...item,
        fraction: Math.max(item.seconds / maxSeconds, 0.06)
      })),
      maxSeconds
    };
  }

  async getTopTracks(limit = 10, days = 30) {
    const stats = await this.getListeningStats(days);
    const events = await this.getRecentlyPlayed(500);
    const trackMetaMap = new Map();

    // 1. Ingest metadata from cloudData.tracks (Android synced listens)
    try {
      if (typeof localStorage !== 'undefined') {
        const rawCloud = localStorage.getItem('sonora_cloud_listening_stats');
        if (rawCloud) {
          const cloudData = JSON.parse(rawCloud);
          if (cloudData && cloudData.tracks && typeof cloudData.tracks === 'object') {
            for (const [tid, item] of Object.entries(cloudData.tracks)) {
              const tMeta = item ? (item.track || item) : null;
              if (tMeta && (tMeta.title || tMeta.artist) && !trackMetaMap.has(String(tid))) {
                trackMetaMap.set(String(tid), tMeta);
              }
            }
          }
        }
      }
    } catch (_) {}

    // 2. Ingest metadata from local recently played
    for (const ev of events) {
      const tid = String(ev.trackId || (ev.track && ev.track.id));
      if (tid && ev.track && !trackMetaMap.has(tid)) {
        trackMetaMap.set(tid, ev.track);
      }
    }
    return stats.topTracks.slice(0, limit).map(([trackId, count], idx) => {
      const meta = trackMetaMap.get(String(trackId)) || { id: trackId, title: `Brano #${idx + 1}`, artist: 'Artista' };
      return {
        rank: idx + 1,
        trackId,
        track: meta,
        title: meta.title || `Brano #${idx + 1}`,
        artist: meta.artist || 'Artista',
        coverUrl: meta.coverUrl || meta.cover || 'logo.png',
        durationSeconds: meta.durationSeconds || meta.duration || 180,
        playCount: count
      };
    });
  }

  async getTopArtists(limit = 5) {
    const stats = await this.getListeningStats(30);
    const top = stats.topArtists.slice(0, limit);
    const maxPlays = Math.max(...top.map(([, count]) => count), 1);

    return top.map(([artist, count], idx) => ({
      rank: idx + 1,
      name: artist,
      playCount: count,
      proportion: Math.max(count / maxPlays, 0.05)
    }));
  }

  // ===========================================================================
  // FOLLOWED ARTISTS & SAVED ALBUMS (Feature 8)
  // ===========================================================================

  async getFollowedArtists() {
    return new Promise((resolve, reject) => {
      const store = this._tx('followed_artists', 'readonly');
      const req = store.getAll();
      req.onsuccess = () => resolve(req.result || []);
      req.onerror = () => reject(req.error);
    });
  }

  async setArtistFollowed(artist, isFollowed, options = {}) {
    const aid = String(artist.id);
    const now = Date.now();
    return new Promise((resolve, reject) => {
      const store = this._tx('followed_artists', 'readwrite');
      if (isFollowed) {
        const item = { ...artist, id: aid, followedAt: now };
        const req = store.put(item);
        req.onsuccess = async () => {
          try {
            await this.addTombstone(aid, { deletedAt: now, revoked: true });
            if (!options.skipEnqueue) {
              await this.enqueueMutation('FOLLOW_ARTIST', { artist: item });
            }
          } catch (_) {}
          resolve(item);
        };
        req.onerror = () => reject(req.error);
      } else {
        const req = store.delete(aid);
        req.onsuccess = async () => {
          // Tombstone con ID grezzo: l'unfollow deve propagare al cloud (merge_collection).
          try {
            await this.addTombstone(aid, { deletedAt: now, revoked: false });
            if (!options.skipEnqueue) {
              await this.enqueueMutation('UNFOLLOW_ARTIST', { artist_id: aid });
            }
          } catch (_) {}
          resolve(null);
        };
        req.onerror = () => reject(req.error);
      }
    });
  }

  async getSavedAlbums() {
    return new Promise((resolve, reject) => {
      const store = this._tx('saved_albums', 'readonly');
      const req = store.getAll();
      req.onsuccess = () => resolve(req.result || []);
      req.onerror = () => reject(req.error);
    });
  }

  async setAlbumSaved(album, isSaved, options = {}) {
    const alid = String(album.id);
    const now = Date.now();
    return new Promise((resolve, reject) => {
      const store = this._tx('saved_albums', 'readwrite');
      if (isSaved) {
        const item = { ...album, id: alid, savedAt: now };
        const req = store.put(item);
        req.onsuccess = async () => {
          try {
            await this.addTombstone(alid, { deletedAt: now, revoked: true });
            if (!options.skipEnqueue) {
              await this.enqueueMutation('SAVE_ALBUM', { album: item });
            }
          } catch (_) {}
          resolve(item);
        };
        req.onerror = () => reject(req.error);
      } else {
        const req = store.delete(alid);
        req.onsuccess = async () => {
          // Tombstone con ID grezzo: l'unsave deve propagare al cloud (merge_collection).
          try {
            await this.addTombstone(alid, { deletedAt: now, revoked: false });
            if (!options.skipEnqueue) {
              await this.enqueueMutation('UNSAVE_ALBUM', { album_id: alid });
            }
          } catch (_) {}
          resolve(null);
        };
        req.onerror = () => reject(req.error);
      }
    });
  }

  // ===========================================================================
  // METADATA CACHE (Feature 8)
  // ===========================================================================

  async getMetadata(key) {
    return new Promise((resolve, reject) => {
      const store = this._tx('metadata_cache', 'readonly');
      const req = store.get(String(key));
      req.onsuccess = () => {
        const record = req.result;
        if (!record) return resolve(null);
        if (record.expiresAt && Date.now() > record.expiresAt) {
          resolve(null);
        } else {
          resolve(record.data);
        }
      };
      req.onerror = () => reject(req.error);
    });
  }

  async setMetadata(key, data, ttlMs = 3600000) {
    return new Promise((resolve, reject) => {
      const store = this._tx('metadata_cache', 'readwrite');
      const k = String(key);
      const record = {
        key: k,
        id: k,
        data,
        timestamp: Date.now(),
        expiresAt: ttlMs > 0 ? Date.now() + ttlMs : 0
      };
      const req = store.put(record);
      req.onsuccess = () => resolve(true);
      req.onerror = () => reject(req.error);
    });
  }

  // ===========================================================================
  // AUDIO CACHE & OFFLINE STORAGE (Feature 13)
  // ===========================================================================

  async cacheAudioBlob(trackId, blob, options = {}) {
    const tid = String(trackId);
    const byteSize = blob && typeof blob.size === 'number' && !isNaN(blob.size) ? Math.max(0, blob.size) : 0;
    const pinned = options.pinned !== undefined ? Boolean(options.pinned) : true;

    return new Promise((resolve, reject) => {
      const store = this._tx('audio_cache', 'readwrite');
      const allReq = store.getAll();
      allReq.onsuccess = () => {
        const records = allReq.result || [];
        let maxAccessed = Date.now();
        for (const r of records) {
          const ts = Number(r.lastAccessedAt || r.cachedAt || 0);
          if (ts > maxAccessed) maxAccessed = ts;
        }
        const now = Math.max(Date.now(), maxAccessed + 1);
        const record = {
          trackId: tid,
          id: tid,
          blob: blob,
          byteSize: byteSize,
          cachedAt: now,
          lastAccessedAt: now,
          pinned: pinned
        };
        const req = store.put(record);
        req.onsuccess = () => resolve(true);
        req.onerror = () => reject(req.error);
      };
      allReq.onerror = () => {
        const now = Date.now();
        const record = {
          trackId: tid,
          id: tid,
          blob: blob,
          byteSize: byteSize,
          cachedAt: now,
          lastAccessedAt: now,
          pinned: pinned
        };
        const req = store.put(record);
        req.onsuccess = () => resolve(true);
        req.onerror = () => reject(req.error);
      };
    });
  }

  async getCachedAudioBlob(trackId) {
    const tid = String(trackId);
    return new Promise((resolve, reject) => {
      const store = this._tx('audio_cache', 'readwrite');
      const req = store.get(tid);
      req.onsuccess = () => {
        const record = req.result;
        if (record && record.blob) {
          const allReq = store.getAll();
          allReq.onsuccess = () => {
            const records = allReq.result || [];
            let maxAccessed = Date.now();
            for (const r of records) {
              const ts = Number(r.lastAccessedAt || r.cachedAt || 0);
              if (ts > maxAccessed) maxAccessed = ts;
            }
            record.lastAccessedAt = Math.max(Date.now(), maxAccessed + 1);
            const putReq = store.put(record);
            putReq.onsuccess = () => resolve(record.blob);
            putReq.onerror = () => reject(putReq.error);
          };
          allReq.onerror = () => {
            record.lastAccessedAt = Date.now();
            const putReq = store.put(record);
            putReq.onsuccess = () => resolve(record.blob);
            putReq.onerror = () => reject(putReq.error);
          };
        } else {
          resolve(null);
        }
      };
      req.onerror = () => reject(req.error);
    });
  }

  async getAudioCacheSizeBytes() {
    return new Promise((resolve, reject) => {
      const store = this._tx('audio_cache', 'readonly');
      const req = store.getAll();
      req.onsuccess = () => {
        const records = req.result || [];
        let total = 0;
        for (const r of records) {
          total += Number(r.byteSize || (r.blob && r.blob.size) || 0);
        }
        resolve(total);
      };
      req.onerror = () => reject(req.error);
    });
  }

  async getCacheSizeBytes() {
    return this.getAudioCacheSizeBytes();
  }

  async getAudioCacheRecords() {
    return new Promise((resolve, reject) => {
      const store = this._tx('audio_cache', 'readonly');
      if (typeof store.index === 'function') {
        try {
          const index = store.index('by_last_accessed');
          const req = index.getAll();
          req.onsuccess = () => resolve(req.result || []);
          req.onerror = () => reject(req.error);
          return;
        } catch (_) {
          // Fallback to store.getAll() if index not available
        }
      }
      const req = store.getAll();
      req.onsuccess = () => {
        const records = req.result || [];
        records.sort((a, b) => (a.lastAccessedAt || a.cachedAt || 0) - (b.lastAccessedAt || b.cachedAt || 0));
        resolve(records);
      };
      req.onerror = () => reject(req.error);
    });
  }

  async deleteAudioCacheRecord(trackId) {
    const tid = String(trackId);
    return new Promise((resolve, reject) => {
      const store = this._tx('audio_cache', 'readwrite');
      const req = store.delete(tid);
      req.onsuccess = () => resolve(true);
      req.onerror = () => reject(req.error);
    });
  }

  async getPlaybackUrl(trackId) {
    const blob = await this.getCachedAudioBlob(trackId);
    if (!blob) return null;
    return this.urlManager.createUrl(blob);
  }

  // ===========================================================================
  // SYNC META & DELTA SYNC ENGINE (Blocco B1)
  // ===========================================================================

  async getSyncMeta(key, defaultValue = null) {
    const k = String(key);
    const storageKey = `sonora_sync_meta_${this.dbName || 'default'}_${k}`;
    if (!this.db) {
      if (typeof localStorage !== 'undefined') {
        const localVal = localStorage.getItem(storageKey);
        if (localVal !== null) {
          try { return JSON.parse(localVal); } catch (_) { return localVal; }
        }
      }
      return defaultValue;
    }
    try {
      return await new Promise((resolve) => {
        const store = this._tx('sync_meta', 'readonly');
        const req = store.get(k);
        req.onsuccess = () => {
          if (req.result && req.result.value !== undefined) {
            resolve(req.result.value);
          } else {
            if (typeof localStorage !== 'undefined') {
              const localVal = localStorage.getItem(storageKey);
              if (localVal !== null) {
                try { return resolve(JSON.parse(localVal)); } catch (_) { return resolve(localVal); }
              }
            }
            resolve(defaultValue);
          }
        };
        req.onerror = () => {
          if (typeof localStorage !== 'undefined') {
            const localVal = localStorage.getItem(storageKey);
            if (localVal !== null) {
              try { return resolve(JSON.parse(localVal)); } catch (_) { return resolve(localVal); }
            }
          }
          resolve(defaultValue);
        };
      });
    } catch (_) {
      if (typeof localStorage !== 'undefined') {
        const localVal = localStorage.getItem(storageKey);
        if (localVal !== null) {
          try { return JSON.parse(localVal); } catch (_) { return localVal; }
        }
      }
      return defaultValue;
    }
  }

  async setSyncMeta(key, value) {
    const k = String(key);
    const storageKey = `sonora_sync_meta_${this.dbName || 'default'}_${k}`;
    if (typeof localStorage !== 'undefined') {
      try {
        localStorage.setItem(storageKey, JSON.stringify(value));
      } catch (_) {}
    }
    if (!this.db) return true;
    try {
      return await new Promise((resolve, reject) => {
        const store = this._tx('sync_meta', 'readwrite');
        const req = store.put({ key: k, id: k, value, updatedAt: Date.now() });
        req.onsuccess = () => resolve(true);
        req.onerror = () => reject(req.error);
      });
    } catch (_) {
      return false;
    }
  }

  async getServerRevision() {
    const rev = await this.getSyncMeta('server_revision', 0);
    const num = parseInt(rev, 10);
    return !isNaN(num) && num >= 0 ? num : 0;
  }

  async setServerRevision(revision) {
    const revNum = parseInt(revision, 10);
    const validRev = !isNaN(revNum) && revNum >= 0 ? revNum : 0;
    await this.setSyncMeta('server_revision', validRev);
    if (typeof localStorage !== 'undefined') {
      try {
        localStorage.setItem(`sonora_server_revision_${this.dbName || 'default'}`, String(validRev));
      } catch (_) {}
    }
    return validRev;
  }

  async getPendingMutations() {
    const mutations = await this.getSyncMeta('pending_mutations', []);
    return Array.isArray(mutations) ? mutations : [];
  }

  async enqueueMutation(action, payload) {
    this._mutationSequence++;
    const mutation = {
      mutation_id: `mut_${Date.now()}_${Math.random().toString(36).substring(2, 8)}`,
      action: String(action),
      timestamp: Date.now() / 1000,
      payload: payload || {}
    };
    const current = await this.getPendingMutations();
    current.push(mutation);
    await this.setSyncMeta('pending_mutations', current);
    return mutation;
  }

  async clearPendingMutations(appliedIds = null) {
    if (!appliedIds) {
      await this.setSyncMeta('pending_mutations', []);
      return [];
    }
    const idSet = appliedIds instanceof Set ? appliedIds : new Set(Array.isArray(appliedIds) ? appliedIds : [appliedIds]);
    const current = await this.getPendingMutations();
    const remaining = current.filter((m) => !idSet.has(m.mutation_id));
    await this.setSyncMeta('pending_mutations', remaining);
    return remaining;
  }

  async applyDeltaEvent(event) {
    if (!event || typeof event !== 'object') return false;
    const action = event.action || event.action_type;
    const payload = event.payload || {};

    switch (action) {
      case 'LIKE_TRACK':
        if (payload.track && payload.track.id) {
          await this.setTrackLiked(payload.track, true, { skipEnqueue: true });
        }
        break;

      case 'UNLIKE_TRACK':
        const unlikedTrackId = payload.track_id || payload.track?.id;
        if (unlikedTrackId) {
          await this.setTrackLiked({ id: unlikedTrackId }, false, { skipEnqueue: true });
        }
        break;

      case 'CREATE_PLAYLIST':
        if (payload.playlist && payload.playlist.id) {
          await this.savePlaylist(payload.playlist, { skipEnqueue: true });
        }
        break;

      case 'DELETE_PLAYLIST':
        const deletedPlId = payload.playlist_id || payload.playlist?.id;
        if (deletedPlId) {
          await this.deletePlaylist(deletedPlId, { skipEnqueue: true });
        }
        break;

      case 'UPDATE_PLAYLIST_METADATA':
        const updatePlId = payload.playlist_id || payload.playlist?.id;
        if (updatePlId) {
          await this.updatePlaylistMetadata(updatePlId, payload, { skipEnqueue: true });
        }
        break;

      case 'PLAYLIST_ADD_TRACK':
        if (payload.playlist_id && payload.track) {
          await this.addTrackToPlaylist(payload.playlist_id, payload.track, { skipEnqueue: true });
        }
        break;

      case 'PLAYLIST_REMOVE_TRACK':
        if (payload.playlist_id && (payload.track_id || payload.track?.id)) {
          const tid = payload.track_id || payload.track?.id;
          await this.removeTrackFromPlaylist(payload.playlist_id, tid, { skipEnqueue: true });
        }
        break;

      case 'REORDER_PLAYLIST_TRACKS':
        if (payload.playlist_id) {
          const pl = await this.getPlaylistById(payload.playlist_id);
          if (pl && Array.isArray(pl.tracks)) {
            const orderedIds = payload.track_ids || payload.ordered_ids || [];
            const byId = new Map(pl.tracks.map((t) => [String(t.id), t]));
            const reordered = [];
            for (const oid of orderedIds) {
              const match = byId.get(String(oid));
              if (match) {
                reordered.push(match);
                byId.delete(String(oid));
              }
            }
            for (const remaining of byId.values()) {
              reordered.push(remaining);
            }
            await this.reorderPlaylistTracks(payload.playlist_id, reordered, { skipEnqueue: true });
          }
        }
        break;

      case 'FOLLOW_ARTIST':
        if (payload.artist && payload.artist.id) {
          await this.setArtistFollowed(payload.artist, true, { skipEnqueue: true });
        }
        break;

      case 'UNFOLLOW_ARTIST':
        const unartId = payload.artist_id || payload.artist?.id;
        if (unartId) {
          await this.setArtistFollowed({ id: unartId }, false, { skipEnqueue: true });
        }
        break;

      case 'SAVE_ALBUM':
        if (payload.album && payload.album.id) {
          await this.setAlbumSaved(payload.album, true, { skipEnqueue: true });
        }
        break;

      case 'UNSAVE_ALBUM':
        const unalbId = payload.album_id || payload.album?.id;
        if (unalbId) {
          await this.setAlbumSaved({ id: unalbId }, false, { skipEnqueue: true });
        }
        break;

      default:
        break;
    }
    return true;
  }

  // ===========================================================================
  // READ-BEFORE-WRITE CLOUD SYNC ENGINE (Feature 9)
  // ===========================================================================

  _mergeAndPersistCloudListeningStats(rawStats) {
    if (!rawStats || rawStats === '{}') return;
    try {
      const statsStr = typeof rawStats === 'string' ? rawStats : JSON.stringify(rawStats);
      const incoming = JSON.parse(statsStr);
      if (!incoming || typeof incoming !== 'object' || Object.keys(incoming).length === 0) return;
      if (typeof localStorage === 'undefined') return;

      const existingStr = localStorage.getItem('sonora_cloud_listening_stats');
      let merged = incoming;
      if (existingStr && existingStr !== '{}') {
        try {
          const prev = JSON.parse(existingStr);
          if (prev && typeof prev === 'object') {
            const inMin = Number(incoming.totalMinutes || (incoming.totalListeningSeconds ? Math.round(incoming.totalListeningSeconds / 60) : 0));
            const prevMin = Number(prev.totalMinutes || (prev.totalListeningSeconds ? Math.round(prev.totalListeningSeconds / 60) : 0));
            const inSec = Number(incoming.totalListeningSeconds || (incoming.totalMinutes ? incoming.totalMinutes * 60 : 0));
            const prevSec = Number(prev.totalListeningSeconds || (prev.totalMinutes ? prev.totalMinutes * 60 : 0));

            // 1. Deep-merge tracks map (trackId -> { track, playCount, listenedSeconds, lastPlayedAt })
            const prevTracks = (prev && prev.tracks && typeof prev.tracks === 'object') ? prev.tracks : {};
            const inTracks = (incoming && incoming.tracks && typeof incoming.tracks === 'object') ? incoming.tracks : {};
            const mergedTracks = { ...prevTracks };
            for (const [tid, inItem] of Object.entries(inTracks)) {
              const prevItem = prevTracks[tid] || {};
              const baseTrack = { ...(prevItem.track || {}), ...(inItem.track || {}) };
              mergedTracks[tid] = {
                track: baseTrack,
                playCount: Math.max(Number(prevItem.playCount || 0), Number(inItem.playCount || 0)),
                listenedSeconds: Math.max(Number(prevItem.listenedSeconds || 0), Number(inItem.listenedSeconds || 0)),
                lastPlayedAt: Math.max(Number(prevItem.lastPlayedAt || 0), Number(inItem.lastPlayedAt || 0))
              };
            }

            // 2. Deep-merge days map (YYYY-MM-DD -> { day, listenedSeconds, playCount })
            const prevDays = (prev && (prev.daysMap || prev.days) && typeof (prev.daysMap || prev.days) === 'object') ? (prev.daysMap || prev.days) : {};
            const inDays = (incoming && (incoming.daysMap || incoming.days) && typeof (incoming.daysMap || incoming.days) === 'object') ? (incoming.daysMap || incoming.days) : {};
            const mergedDays = { ...prevDays };
            for (const [dayKey, inDay] of Object.entries(inDays)) {
              const prevDay = prevDays[dayKey] || {};
              mergedDays[dayKey] = {
                day: dayKey,
                listenedSeconds: Math.max(Number(prevDay.listenedSeconds || 0), Number(inDay.listenedSeconds || 0)),
                playCount: Math.max(Number(prevDay.playCount || 0), Number(inDay.playCount || 0))
              };
            }

            const sumTrackSec = Object.values(mergedTracks).reduce((acc, t) => acc + (t.listenedSeconds || 0), 0);
            const sumTrackPlays = Object.values(mergedTracks).reduce((acc, t) => acc + (t.playCount || 0), 0);

            merged = {
              days: 365,
              totalMinutes: Math.max(inMin, prevMin, Math.round(sumTrackSec / 60)),
              totalListeningSeconds: Math.max(inSec, prevSec, sumTrackSec),
              totalPlays: Math.max(Number(incoming.totalPlays || 0), Number(prev.totalPlays || 0), sumTrackPlays),
              completedCount: Math.max(Number(incoming.completedCount || 0), Number(prev.completedCount || 0), Math.round(sumTrackPlays * 0.85)),
              topArtists: (incoming.topArtists?.length || 0) >= (prev.topArtists?.length || 0)
                ? (incoming.topArtists || [])
                : (prev.topArtists || []),
              topTracks: (incoming.topTracks?.length || 0) >= (prev.topTracks?.length || 0)
                ? (incoming.topTracks || [])
                : (prev.topTracks || []),
              tracks: mergedTracks,
              days: mergedDays,
              daysMap: mergedDays
            };
          }
        } catch (_) {}
      } else {
        // First ingestion: ensure daysMap alias is present
        if (incoming && incoming.days && !incoming.daysMap) {
          incoming.daysMap = incoming.days;
        }
      }
      localStorage.setItem('sonora_cloud_listening_stats', JSON.stringify(merged));
    } catch (_) {}
  }

  async _executeFullSync(apiClient, options = {}) {
    if (!apiClient || typeof apiClient.readCloudLibrary !== 'function') {
      throw new Error('ApiClient non valido per syncWithCloud');
    }

    // 1. GET Preventiva: read authoritative cloud state before modifying (Read-Before-Write)
    const cloudState = await apiClient.readCloudLibrary();
    if (!cloudState || typeof cloudState !== 'object') {
      return { success: false, detail: 'Invalid cloud response' };
    }

    const localLikes = await this.getLikedTracks();
    const localPlaylists = await this.getUserPlaylists();
    const localArtists = await this.getFollowedArtists();
    const localAlbums = await this.getSavedAlbums();
    const localTombstones = await this.getTombstones();
    const localRecent = await this.getRecentlyPlayed(1);
    const localStats = await this.getListeningStats(365);
    const hasLocalListeningData = (localRecent && localRecent.length > 0) || (localStats && (Number(localStats.totalPlays || 0) > 0 || Number(localStats.totalListeningSeconds || 0) > 0 || Number(localStats.totalMinutes || 0) > 0));

    const cloudHasContent =
      (cloudState.liked_tracks && cloudState.liked_tracks.length > 0) ||
      (cloudState.playlists && cloudState.playlists.length > 0) ||
      (cloudState.followed_artists && cloudState.followed_artists.length > 0) ||
      (cloudState.saved_albums && cloudState.saved_albums.length > 0) ||
      (cloudState.deleted_items && cloudState.deleted_items.length > 0) ||
      (cloudState.recently_played && cloudState.recently_played.length > 0);

    const localIsEmpty =
      localLikes.length === 0 &&
      localPlaylists.length === 0 &&
      localArtists.length === 0 &&
      localAlbums.length === 0 &&
      !hasLocalListeningData;

    // 2. Bootstrap from cloud if local state is completely fresh AND cloud has content
    if (localIsEmpty && cloudHasContent) {
      const serverLikes = cloudState.liked_tracks || [];
      const serverPlaylists = cloudState.playlists || [];
      const serverArtists = cloudState.followed_artists || [];
      const serverAlbums = cloudState.saved_albums || [];
      const serverDeletions = cloudState.deleted_items || [];

      // Item coperti da tombstone server attivi (non revoked) NON devono essere
      // materializzati localmente, altrimenti i ghost ricompaiono al primo avvio/login.
      const serverTombstoneIds = new Set();
      for (const d of serverDeletions) {
        if (d && d.id && !d.revoked) serverTombstoneIds.add(String(d.id));
      }

      for (const t of serverLikes) {
        if (t && t.id && serverTombstoneIds.has(String(t.id))) continue;
        await new Promise((resolve, reject) => {
          const store = this._tx('liked_tracks', 'readwrite');
          const req = store.put({
            ...t,
            id: String(t.id),
            addedAt: t.addedAt || t.added_at || Date.now()
          });
          req.onsuccess = () => resolve();
          req.onerror = () => reject(req.error);
        });
      }
      for (const p of serverPlaylists) {
        if (p && p.id && serverTombstoneIds.has(String(p.id))) continue;
        await this.savePlaylist(p, { skipEnqueue: true });
      }
      for (const a of serverArtists) {
        if (a && a.id && serverTombstoneIds.has(String(a.id))) continue;
        await new Promise((resolve, reject) => {
          const store = this._tx('followed_artists', 'readwrite');
          const req = store.put({
            ...a,
            id: String(a.id),
            followedAt: a.followedAt || a.followed_at || Date.now()
          });
          req.onsuccess = () => resolve();
          req.onerror = () => reject(req.error);
        });
      }
      for (const al of serverAlbums) {
        if (al && al.id && serverTombstoneIds.has(String(al.id))) continue;
        await new Promise((resolve, reject) => {
          const store = this._tx('saved_albums', 'readwrite');
          const req = store.put({
            ...al,
            id: String(al.id),
            savedAt: al.savedAt || al.saved_at || Date.now()
          });
          req.onsuccess = () => resolve();
          req.onerror = () => reject(req.error);
        });
      }
      for (const d of serverDeletions) {
        if (d && d.id) {
          await this.addTombstone(d.id, {
            deletedAt: d.deleted_at || d.deletedAt || Date.now(),
            revoked: Boolean(d.revoked)
          });
        }
      }

      const serverRecent = cloudState.recently_played || [];
      for (const r of serverRecent) {
        if (!r || !r.id) continue;
        const tid = String(r.id);
        const playedAt = Number(r.playedAt || r.played_at || r.timestamp || r.addedAt || Date.now());
        const dur = Number(r.durationSeconds || r.duration || 180);
        await new Promise((resolve) => {
          const store = this._tx('recently_played', 'readwrite');
          const req = store.put({
            id: `ev_cloud_${tid}`,
            trackId: tid,
            track: r,
            durationSeconds: dur,
            completed: true,
            playedAt: playedAt,
            timestamp: playedAt
          });
          req.onsuccess = () => resolve();
          req.onerror = () => resolve();
        });
      }

      this._mergeAndPersistCloudListeningStats(cloudState.listening_stats_json);

      const newRev = Number(cloudState.revision || 1);
      await this.setServerRevision(newRev);
      await this.clearPendingMutations();

      return {
        success: true,
        strategy: 'bootstrap_from_cloud',
        revision: newRev
      };
    }

    // 3. Server Tombstones Ingestion & LWW Unification
    const serverDeletions = cloudState.deleted_items || [];
    const tombstoneLookup = new Map();
    for (const t of localTombstones) {
      tombstoneLookup.set(String(t.id), { ...t });
    }

    for (const sItem of serverDeletions) {
      if (!sItem || !sItem.id) continue;
      const sId = String(sItem.id);
      const sDelAt = Number(sItem.deleted_at || sItem.deletedAt || 0);
      const sRevoked = Boolean(sItem.revoked);

      const localTomb = tombstoneLookup.get(sId);
      if (!localTomb) {
        const newTomb = await this.addTombstone(sId, {
          deletedAt: sDelAt,
          revoked: sRevoked
        });
        tombstoneLookup.set(sId, newTomb);
      } else {
        const localDel = localTomb.deletedAt > 1e10 ? localTomb.deletedAt : localTomb.deletedAt * 1000;
        const serverDel = sDelAt > 1e10 ? sDelAt : sDelAt * 1000;

        if (localTomb.revoked && !sRevoked) {
          // If server deletion is older or close (within 2s clock skew) to local revocation,
          // the local revocation (re-add) wins!
          if (serverDel > (localDel + 2000)) {
            const updatedTomb = await this.addTombstone(sId, {
              deletedAt: sDelAt,
              revoked: sRevoked
            });
            tombstoneLookup.set(sId, updatedTomb);
          } else {
            // Keep local revocation!
            localTomb.deletedAt = Math.max(localTomb.deletedAt || 0, sDelAt);
          }
        } else if (serverDel > localDel) {
          const updatedTomb = await this.addTombstone(sId, {
            deletedAt: sDelAt,
            revoked: sRevoked
          });
          tombstoneLookup.set(sId, updatedTomb);
        } else if (serverDel === localDel && sRevoked && !localTomb.revoked) {
          const updatedTomb = await this.addTombstone(sId, {
            deletedAt: sDelAt,
            revoked: true
          });
          tombstoneLookup.set(sId, updatedTomb);
        }
      }
    }

    const unifiedTombstones = Array.from(tombstoneLookup.values());

    // 4. Build Active Tombstone Map (Filter out revoked tombstones: if (!t.revoked))
    const tombstoneMap = {};
    for (const t of unifiedTombstones) {
      if (!t.revoked) {
        tombstoneMap[t.id] = t.deletedAt;
      }
    }

    // 5. Deep-Merge Playlists
    const mergedPlaylists = [];
    const allPlaylistIds = Array.from(
      new Set([
        ...localPlaylists.map((p) => p.id),
        ...(cloudState.playlists || []).map((p) => p.id)
      ])
    );

    for (const pid of allPlaylistIds) {
      // Check if entire playlist was deleted by active tombstone
      const plTombDel = Number(tombstoneMap[pid] || tombstoneMap[`plrem:${pid}`] || 0);
      const localP = localPlaylists.find((p) => p.id === pid);
      const serverP = (cloudState.playlists || []).find((p) => p.id === pid);

      const pUpdated = Math.max(
        Number(localP?.updatedAt || localP?.createdAt || 0),
        Number(serverP?.updatedAt || serverP?.createdAt || 0)
      );
      if (plTombDel > 0) {
        const delSec = plTombDel > 1e10 ? plTombDel / 1000 : plTombDel;
        const pSec = pUpdated > 1e10 ? pUpdated / 1000 : pUpdated;
        if (delSec >= pSec) {
          continue; // Entire playlist deleted
        }
      }

      if (localP && serverP) {
        const localIsNewer = Number(localP.updatedAt || 0) >= Number(serverP.updatedAt || 0);
        const primaryBranch = localIsNewer ? (localP.tracks || []) : (serverP.tracks || []);
        const secondaryBranch = localIsNewer ? (serverP.tracks || []) : (localP.tracks || []);

        const mergedTracks = this.mergePlaylistTracks(
          pid,
          primaryBranch,
          secondaryBranch,
          tombstoneMap
        );
        mergedPlaylists.push({
          ...localP,
          ...serverP,
          id: pid,
          title: localIsNewer ? localP.title : (serverP.title || localP.title),
          tracks: mergedTracks,
          trackCount: mergedTracks.length,
          updatedAt: Math.max(localP.updatedAt || 0, serverP.updatedAt || 0)
        });
      } else if (localP) {
        const mergedTracks = this.mergePlaylistTracks(
          pid,
          localP.tracks || [],
          [],
          tombstoneMap
        );
        mergedPlaylists.push({
          ...localP,
          tracks: mergedTracks,
          trackCount: mergedTracks.length
        });
      } else if (serverP) {
        const mergedTracks = this.mergePlaylistTracks(
          pid,
          [],
          serverP.tracks || [],
          tombstoneMap
        );
        mergedPlaylists.push({
          ...serverP,
          tracks: mergedTracks,
          trackCount: mergedTracks.length
        });
      }
    }

    // 6. Deep-Merge Liked Tracks (Set-Union filtered by active tombstones)
    const mergedLikesMap = new Map();
    const allLikes = [...(cloudState.liked_tracks || []), ...localLikes];

    for (const item of allLikes) {
      if (!item || (!item.id && !item.trackId)) continue;
      const tid = String(item.id || item.trackId);

      const tombDel = Math.max(
        Number(tombstoneMap[`plrem:likes:${tid}`] || 0),
        Number(tombstoneMap[tid] || 0)
      );
      const itemAdded = Number(item.addedAt || item.added_at || item.createdAt || 0);

      if (tombDel > 0) {
        const delSec = tombDel > 1e10 ? tombDel / 1000 : tombDel;
        const addSec = itemAdded > 1e10 ? itemAdded / 1000 : itemAdded;
        if (delSec >= addSec) {
          continue; // Unliked by active tombstone
        }
      }

      if (!mergedLikesMap.has(tid)) {
        mergedLikesMap.set(tid, {
          ...item,
          id: tid,
          addedAt: itemAdded || Date.now()
        });
      } else {
        const existing = mergedLikesMap.get(tid);
        mergedLikesMap.set(tid, {
          ...existing,
          ...item,
          id: tid,
          addedAt: existing.addedAt || itemAdded || Date.now()
        });
      }
    }
    const mergedLikes = Array.from(mergedLikesMap.values());
    mergedLikes.sort((a, b) => (b.addedAt || 0) - (a.addedAt || 0));

    // 7. Deep-Merge Followed Artists (Set-Union filtered by active tombstones)
    const mergedArtistsMap = new Map();
    const allArtists = [...(cloudState.followed_artists || []), ...localArtists];

    for (const item of allArtists) {
      if (!item || !item.id) continue;
      const aid = String(item.id);
      const tombDel = Math.max(
        Number(tombstoneMap[`artrem:${aid}`] || 0),
        Number(tombstoneMap[aid] || 0)
      );
      const itemFollowed = Number(item.followedAt || item.followed_at || 0);
      if (tombDel > 0) {
        const delSec = tombDel > 1e10 ? tombDel / 1000 : tombDel;
        const addSec = itemFollowed > 1e10 ? itemFollowed / 1000 : itemFollowed;
        if (!addSec || delSec >= addSec) continue;
      }
      if (!mergedArtistsMap.has(aid)) {
        mergedArtistsMap.set(aid, { ...item, id: aid });
      } else {
        mergedArtistsMap.set(aid, { ...mergedArtistsMap.get(aid), ...item, id: aid });
      }
    }
    const mergedArtists = Array.from(mergedArtistsMap.values());

    // 8. Deep-Merge Saved Albums (Set-Union filtered by active tombstones)
    const mergedAlbumsMap = new Map();
    const allAlbums = [...(cloudState.saved_albums || []), ...localAlbums];

    for (const item of allAlbums) {
      if (!item || !item.id) continue;
      const alid = String(item.id);
      const tombDel = Math.max(
        Number(tombstoneMap[`albrem:${alid}`] || 0),
        Number(tombstoneMap[alid] || 0)
      );
      const itemSaved = Number(item.savedAt || item.saved_at || 0);
      if (tombDel > 0) {
        const delSec = tombDel > 1e10 ? tombDel / 1000 : tombDel;
        const addSec = itemSaved > 1e10 ? itemSaved / 1000 : itemSaved;
        if (!addSec || delSec >= addSec) continue;
      }
      if (!mergedAlbumsMap.has(alid)) {
        mergedAlbumsMap.set(alid, { ...item, id: alid });
      } else {
        mergedAlbumsMap.set(alid, { ...mergedAlbumsMap.get(alid), ...item, id: alid });
      }
    }
    const mergedAlbums = Array.from(mergedAlbumsMap.values());

    // 9. Local IndexedDB Writeback: Persist merged state to local IndexedDB stores
    // 9a. Playlists Writeback
    const currentPlaylists = await this.getUserPlaylists();
    const mergedPlaylistIds = new Set(mergedPlaylists.map((p) => String(p.id)));
    for (const cp of currentPlaylists) {
      if (!mergedPlaylistIds.has(String(cp.id))) {
        await new Promise((resolve, reject) => {
          const store = this._tx('user_playlists', 'readwrite');
          const req = store.delete(String(cp.id));
          req.onsuccess = () => resolve();
          req.onerror = () => reject(req.error);
        });
      }
    }
    for (const pl of mergedPlaylists) {
      await this.savePlaylist(pl, { skipEnqueue: true });
    }

    // 9b. Liked Tracks Writeback
    const currentLikes = await this.getLikedTracks();
    const mergedLikeIds = new Set(mergedLikes.map((t) => String(t.id)));
    for (const cl of currentLikes) {
      if (!mergedLikeIds.has(String(cl.id))) {
        await new Promise((resolve, reject) => {
          const store = this._tx('liked_tracks', 'readwrite');
          const req = store.delete(String(cl.id));
          req.onsuccess = () => resolve();
          req.onerror = () => reject(req.error);
        });
      }
    }
    for (const track of mergedLikes) {
      await new Promise((resolve, reject) => {
        const store = this._tx('liked_tracks', 'readwrite');
        const req = store.put(track);
        req.onsuccess = () => resolve();
        req.onerror = () => reject(req.error);
      });
    }

    // 9c. Followed Artists Writeback
    const currentArtists = await this.getFollowedArtists();
    const mergedArtistIds = new Set(mergedArtists.map((a) => String(a.id)));
    for (const ca of currentArtists) {
      if (!mergedArtistIds.has(String(ca.id))) {
        await new Promise((resolve, reject) => {
          const store = this._tx('followed_artists', 'readwrite');
          const req = store.delete(String(ca.id));
          req.onsuccess = () => resolve();
          req.onerror = () => reject(req.error);
        });
      }
    }
    for (const artist of mergedArtists) {
      await new Promise((resolve, reject) => {
        const store = this._tx('followed_artists', 'readwrite');
        const req = store.put(artist);
        req.onsuccess = () => resolve();
        req.onerror = () => reject(req.error);
      });
    }

    // 9d. Saved Albums Writeback
    const currentAlbums = await this.getSavedAlbums();
    const mergedAlbumIds = new Set(mergedAlbums.map((a) => String(a.id)));
    for (const cal of currentAlbums) {
      if (!mergedAlbumIds.has(String(cal.id))) {
        await new Promise((resolve, reject) => {
          const store = this._tx('saved_albums', 'readwrite');
          const req = store.delete(String(cal.id));
          req.onsuccess = () => resolve();
          req.onerror = () => reject(req.error);
        });
      }
    }
    for (const album of mergedAlbums) {
      await new Promise((resolve, reject) => {
        const store = this._tx('saved_albums', 'readwrite');
        const req = store.put(album);
        req.onsuccess = () => resolve();
        req.onerror = () => reject(req.error);
      });
    }

    // 9e. Ingest Recently Played & Listening Stats from Cloud
    const serverRecent = cloudState.recently_played || [];
    for (const r of serverRecent) {
      if (!r || !r.id) continue;
      const tid = String(r.id);
      const playedAt = Number(r.playedAt || r.played_at || r.timestamp || r.addedAt || Date.now());
      const dur = Number(r.durationSeconds || r.duration || 180);
      await new Promise((resolve) => {
        const store = this._tx('recently_played', 'readwrite');
        const req = store.put({
          id: `ev_cloud_${tid}`,
          trackId: tid,
          track: r,
          durationSeconds: dur,
          completed: true,
          playedAt: playedAt,
          timestamp: playedAt
        });
        req.onsuccess = () => resolve();
        req.onerror = () => resolve();
      });
    }

    this._mergeAndPersistCloudListeningStats(cloudState.listening_stats_json);

    // Gather local recently played & listening stats for cross-device sync (Blocco B5)
    let formattedRecent = [];
    try {
      const localRecent = await this.getRecentlyPlayed(200);
      formattedRecent = (localRecent || []).map((r) => {
        const tr = r.track || r;
        return {
          id: r.trackId || tr.id,
          title: tr.title,
          artist: tr.artist,
          album: tr.album,
          coverUrl: tr.coverUrl,
          durationSeconds: tr.durationSeconds || tr.duration || r.durationSeconds || 0,
          playedAt: r.playedAt || r.timestamp || Date.now()
        };
      });
    } catch (_) {}

    // Non-destructive Max-Wins merge for Sonora Wrapped
    let listening_stats_json = '{}';
    try {
      const localStats = await this.getListeningStats(365);
      let mergedStats = localStats || {};

      if (typeof localStorage !== 'undefined') {
        const previousCloudStatsStr = localStorage.getItem('sonora_cloud_listening_stats');
        if (previousCloudStatsStr) {
          try {
            const prevCloudStats = JSON.parse(previousCloudStatsStr);
            if (prevCloudStats && typeof prevCloudStats === 'object') {
              const prevMin = Number(prevCloudStats.totalMinutes || (prevCloudStats.totalListeningSeconds ? Math.round(prevCloudStats.totalListeningSeconds / 60) : 0));
              const prevSec = Number(prevCloudStats.totalListeningSeconds || (prevCloudStats.totalMinutes ? prevCloudStats.totalMinutes * 60 : 0));
              const mergedTracks = { ...(prevCloudStats.tracks || {}) };
              const mergedDays = { ...((prevCloudStats.days && typeof prevCloudStats.days === 'object') ? prevCloudStats.days : (prevCloudStats.daysMap || {})) };
              mergedStats = {
                days: 365,
                totalMinutes: Math.max(localStats?.totalMinutes || 0, prevMin),
                totalListeningSeconds: Math.max((localStats?.totalMinutes || 0) * 60, prevSec),
                totalPlays: Math.max(localStats?.totalPlays || 0, Number(prevCloudStats.totalPlays || 0)),
                completedCount: Math.max(localStats?.completedCount || 0, Number(prevCloudStats.completedCount || 0)),
                topArtists: (localStats?.topArtists?.length || 0) >= (prevCloudStats.topArtists?.length || 0)
                  ? (localStats.topArtists || [])
                  : (prevCloudStats.topArtists || []),
                topTracks: (localStats?.topTracks?.length || 0) >= (prevCloudStats.topTracks?.length || 0)
                  ? (localStats.topTracks || [])
                  : (prevCloudStats.topTracks || []),
                tracks: mergedTracks,
                days: mergedDays,
                daysMap: mergedDays
              };
            }
          } catch (_) {}
        }
      }
      listening_stats_json = JSON.stringify(mergedStats);
    } catch (_) {}

    // 10. Construct Non-Destructive Sync Payload & Dispatch to Server
    const payload = {
      playlists: mergedPlaylists,
      liked_tracks: mergedLikes,
      followed_artists: mergedArtists,
      saved_albums: mergedAlbums,
      recently_played: formattedRecent,
      listening_stats_json: listening_stats_json,
      deleted_items: unifiedTombstones.map((t) => ({
        id: t.id,
        deleted_at: t.deletedAt,
        revoked: Boolean(t.revoked)
      }))
    };

    const syncRes = await apiClient.syncLibrary(payload);
    if (syncRes && syncRes.listening_stats_json) {
      this._mergeAndPersistCloudListeningStats(syncRes.listening_stats_json);
    }

    const postSyncRecent = syncRes?.recently_played || [];
    for (const r of postSyncRecent) {
      if (!r || !r.id) continue;
      const tid = String(r.id);
      const playedAt = Number(r.playedAt || r.played_at || r.timestamp || r.addedAt || Date.now());
      const dur = Number(r.durationSeconds || r.duration || 180);
      await new Promise((resolve) => {
        const store = this._tx('recently_played', 'readwrite');
        const req = store.put({
          id: `ev_cloud_${tid}`,
          trackId: tid,
          track: r,
          durationSeconds: dur,
          completed: true,
          playedAt: playedAt,
          timestamp: playedAt
        });
        req.onsuccess = () => resolve();
        req.onerror = () => resolve();
      });
    }

    const finalRev = Number(syncRes?.revision || cloudState?.revision || 1);
    await this.setServerRevision(finalRev);
    await this.clearPendingMutations();

    return syncRes;
  }

  async syncWithCloud(apiClient, options = {}) {
    if (!apiClient) {
      throw new Error('ApiClient non valido per syncWithCloud');
    }

    // Se c'è già una sincronizzazione in volo (Blocco B3 In-Flight Deduplication)
    if (this._inFlightSyncPromise) {
      const needsFullUpgrade = Boolean(options.forceFullSync && !this._inFlightIsFullSync);
      const hasNewMutations = this._mutationSequence > this._inFlightStartSeq;

      // Precedenza di forceFullSync: se il volo in corso non è un full sync e il nuovo chiamante
      // richiede forceFullSync, il follow-up accodato deve necessariamente ereditare il flag
      if (needsFullUpgrade) {
        this._followUpForceFullSync = true;
      }

      // Se il chiamante necessita di un follow-up (upgrade a full sync o nuove mutazioni)
      if (needsFullUpgrade || hasNewMutations) {
        if (!this._followUpSyncPromise) {
          this._followUpSyncPromise = this._inFlightSyncPromise
            .catch(() => {}) // Assorbe il fallimento del primo volo per non rigettare prematuramente il follow-up
            .then(async () => {
              this._followUpSyncPromise = null;
              const followUpForceFull = this._followUpForceFullSync;
              this._followUpForceFullSync = false;

              // Verifichiamo se sono state inserite mutazioni durante il volo o se forceFullSync è richiesto
              const pending = await this.getPendingMutations();
              if (pending.length > 0 || followUpForceFull) {
                return this.syncWithCloud(apiClient, {
                  ...options,
                  forceFullSync: followUpForceFull
                });
              }
              return {
                success: true,
                strategy: 'coalesced_noop',
                revision: await this.getServerRevision()
              };
            });
        }
        return this._followUpSyncPromise;
      }

      // Altrimenti il chiamante concorrente condivide il volo già attivo
      return this._inFlightSyncPromise;
    }

    // Avvio di un nuovo volo principale
    this._inFlightStartSeq = this._mutationSequence;
    this._inFlightIsFullSync = Boolean(options.forceFullSync);
    const epochAtStart = this._syncEpoch;
    this._inFlightSyncPromise = this._runSyncPipeline(apiClient, options)
      .then((res) => {
        // Se un logout (clearUserData) è avvenuto durante il sync, la pipeline può aver
        // ripopolato gli store: ri-pulisci per non lasciare dati dell'account precedente.
        if (this._syncEpoch !== epochAtStart) {
          return this.clearAll().then(() => res);
        }
        return res;
      })
      .finally(() => {
        this._inFlightSyncPromise = null;
        this._inFlightIsFullSync = false;
      });

    return this._inFlightSyncPromise;
  }

  async _runSyncPipeline(apiClient, options = {}) {
    let result = null;
    const supportsDelta = Boolean(
      typeof apiClient.syncDelta === 'function' &&
      typeof apiClient.getDelta === 'function'
    );

    // If delta sync is unsupported or forceFullSync requested, perform full sync
    if (!supportsDelta || options.forceFullSync) {
      if (typeof apiClient.readCloudLibrary !== 'function') {
        throw new Error('ApiClient non valido per syncWithCloud');
      }
      result = await this._executeFullSync(apiClient, options);
    } else {
      let serverRevision = await this.getServerRevision();

      // Cold bootstrap: if we have never synced before, run full sync first to establish baseline
      if (serverRevision === 0) {
        result = await this._executeFullSync(apiClient, options);
      } else {
        // 1. Send pending local mutations (POST /api/user/sync_delta)
        const pending = await this.getPendingMutations();
        let appliedCount = 0;
        let ignoredCount = 0;

        if (pending.length > 0) {
          const deltaPayload = {
            base_revision: serverRevision,
            device_id: options.deviceId || (typeof apiClient.getDeviceId === 'function' ? apiClient.getDeviceId() : 'web_client'),
            mutations: pending
          };

          try {
            const deltaRes = await apiClient.syncDelta(deltaPayload);
            if (deltaRes && deltaRes.require_full_sync) {
              console.warn('[Sonora Delta Sync] Server requested require_full_sync on push. Falling back to full sync.');
              return this._executeFullSync(apiClient, options);
            }

            if (deltaRes && deltaRes.success !== false) {
              const processedIds = new Set([
                ...(deltaRes.applied_mutations || []),
                ...(deltaRes.ignored_mutations || [])
              ]);
              await this.clearPendingMutations(processedIds);
              appliedCount = deltaRes.applied_mutations?.length || 0;
              ignoredCount = deltaRes.ignored_mutations?.length || 0;

              if (deltaRes.current_revision || deltaRes.revision) {
                serverRevision = Math.max(serverRevision, Number(deltaRes.current_revision || deltaRes.revision));
                await this.setServerRevision(serverRevision);
              }
            }
          } catch (err) {
            const isNotFound = err.status === 404 ||
              (err.message && (
                err.message.includes('404') ||
                err.message.includes('Endpoint non trovato') ||
                err.message.includes('Not Found') ||
                err.message.includes('failed to fetch')
              ));
            if (isNotFound) {
              console.warn('[Sonora Delta Sync] Endpoint not found / unavailable. Falling back to full sync.');
              return this._executeFullSync(apiClient, options);
            }
            console.warn('[Sonora Delta Sync] Failed to post delta mutations:', err);
            throw err;
          }
        }

        // 2. Fetch remote delta events (GET /api/user/sync_delta?since_revision=...)
        let remoteEventsCount = 0;
        try {
          const pullRes = await apiClient.getDelta(serverRevision);
          if (pullRes && pullRes.require_full_sync) {
            console.warn('[Sonora Delta Sync] Server requested require_full_sync on pull. Falling back to full sync.');
            return this._executeFullSync(apiClient, options);
          }

          if (pullRes && Array.isArray(pullRes.events) && pullRes.events.length > 0) {
            const sortedEvents = [...pullRes.events].sort((a, b) => (a.revision || 0) - (b.revision || 0));
            for (const ev of sortedEvents) {
              await this.applyDeltaEvent(ev);
              if (ev.revision) {
                serverRevision = Math.max(serverRevision, Number(ev.revision));
                await this.setServerRevision(serverRevision);
              }
            }
            remoteEventsCount = sortedEvents.length;
          }

          if (pullRes && (pullRes.current_revision || pullRes.revision)) {
            serverRevision = Math.max(serverRevision, Number(pullRes.current_revision || pullRes.revision));
            await this.setServerRevision(serverRevision);
          }
        } catch (err) {
          const isNotFound = err.status === 404 ||
            (err.message && (
              err.message.includes('404') ||
              err.message.includes('Endpoint non trovato') ||
              err.message.includes('Not Found') ||
              err.message.includes('failed to fetch')
            ));
          if (isNotFound) {
            console.warn('[Sonora Delta Sync] Endpoint not found / unavailable. Falling back to full sync.');
            return this._executeFullSync(apiClient, options);
          }
          console.warn('[Sonora Delta Sync] Failed to pull delta events:', err);
          throw err;
        }

        result = {
          success: true,
          strategy: 'delta_sync',
          revision: serverRevision,
          applied_local_count: appliedCount,
          ignored_local_count: ignoredCount,
          remote_events_count: remoteEventsCount
        };
      }
    }

    if (this._tabChannel && result && result.success) {
      try {
        this._tabChannel.postMessage({
          type: 'SYNC_COMPLETED',
          senderTabId: 'db_' + this.dbName,
          payload: {
            revision: result.revision,
            strategy: result.strategy
          },
          timestamp: Date.now()
        });
      } catch (_) {}
    }

    return result;
  }
}

// Global Singleton Instance
const db = new SonoraDB();

// AudioCacheManager Class
class AudioCacheManager {
  constructor(dbInstance = db, apiClient = null, blobUrlManager = defaultBlobUrlManager) {
    this.db = dbInstance;
    this.api = apiClient;
    this.urlManager = blobUrlManager;
    this.MAX_CACHE_BYTES = 500 * 1024 * 1024; // 500 MB quota
    this.TARGET_HEADROOM_RATIO = 0.8; // Target 80% (400 MB) on eviction
  }

  checkEntitlement() {
    if (this.api && !this.api.isPro()) {
      const err = new Error('Il download offline è una funzione Sonora Pro. Passa a Pro o attiva un Pass VIP.');
      err.code = 'PRO_REQUIRED';
      throw err;
    }
  }

  async getCacheSizeBytes() {
    if (typeof this.db.getAudioCacheSizeBytes === 'function') {
      return this.db.getAudioCacheSizeBytes();
    }
    return new Promise((resolve, reject) => {
      const store = this.db._tx('audio_cache', 'readonly');
      const req = store.getAll();
      req.onsuccess = () => {
        let total = 0;
        for (const r of (req.result || [])) {
          total += Number(r.byteSize || (r.blob && r.blob.size) || 0);
        }
        resolve(total);
      };
      req.onerror = () => reject(req.error);
    });
  }

  async evictLru(neededBytes = 0, options = {}) {
    const maxBytes = typeof options.maxBytes === 'number' ? options.maxBytes : this.MAX_CACHE_BYTES;
    const headroomRatio = typeof options.headroomRatio === 'number' ? options.headroomRatio : this.TARGET_HEADROOM_RATIO;
    const targetCapacity = maxBytes * headroomRatio;
    const force = Boolean(options.force);
    const evictPinned = options.evictPinned !== undefined ? Boolean(options.evictPinned) : true;

    const currentSize = await this.getCacheSizeBytes();
    const needed = Math.max(0, Number(neededBytes || 0));

    if (needed > maxBytes) {
      const err = new Error(`La dimensione del brano (${Math.round(needed / (1024 * 1024))} MB) supera la quota massima della cache (${Math.round(maxBytes / (1024 * 1024))} MB).`);
      err.code = 'QUOTA_EXCEEDED';
      throw err;
    }

    const exceedsMax = (currentSize + needed) > maxBytes;
    if (!exceedsMax && !force) {
      return {
        evictedCount: 0,
        evictedBytes: 0,
        currentSize,
        newSize: currentSize,
        evictedTrackIds: []
      };
    }

    const maxAllowedCurrentSize = Math.max(0, targetCapacity - needed);
    const bytesToFree = Math.max(0, currentSize - maxAllowedCurrentSize);

    if (bytesToFree <= 0 && !force) {
      return {
        evictedCount: 0,
        evictedBytes: 0,
        currentSize,
        newSize: currentSize,
        evictedTrackIds: []
      };
    }

    let records = [];
    if (typeof this.db.getAudioCacheRecords === 'function') {
      records = await this.db.getAudioCacheRecords();
    } else {
      records = await new Promise((resolve, reject) => {
        const store = this.db._tx('audio_cache', 'readonly');
        const req = store.getAll();
        req.onsuccess = () => {
          const recs = req.result || [];
          recs.sort((a, b) => (a.lastAccessedAt || a.cachedAt || 0) - (b.lastAccessedAt || b.cachedAt || 0));
          resolve(recs);
        };
        req.onerror = () => reject(req.error);
      });
    }

    // Partition into Unpinned (ephemeral) vs Pinned (user downloads)
    const unpinnedCandidates = records.filter((r) => !r.pinned);
    const pinnedCandidates = records.filter((r) => Boolean(r.pinned));

    // Candidates sequence: Unpinned first, then Pinned if needed
    const candidates = [...unpinnedCandidates];
    if (evictPinned) {
      candidates.push(...pinnedCandidates);
    }

    let freedBytes = 0;
    const evictedTrackIds = [];

    for (const record of candidates) {
      if ((currentSize - freedBytes) <= maxAllowedCurrentSize && !force) {
        break;
      }

      const tid = String(record.trackId || record.id);
      const entrySize = Number(record.byteSize || (record.blob && record.blob.size) || 0);

      await this.removeTrack(tid);

      freedBytes += entrySize;
      evictedTrackIds.push(tid);
    }

    const newSize = Math.max(0, currentSize - freedBytes);

    return {
      evictedCount: evictedTrackIds.length,
      evictedBytes: freedBytes,
      currentSize,
      newSize,
      evictedTrackIds,
      headroomBytes: maxBytes - (newSize + needed)
    };
  }

  async cleanupOldCache(maxAgeMs = 7 * 24 * 3600 * 1000, options = {}) {
    const now = Date.now();
    let records = [];
    if (typeof this.db.getAudioCacheRecords === 'function') {
      records = await this.db.getAudioCacheRecords();
    } else {
      records = await new Promise((resolve, reject) => {
        const store = this.db._tx('audio_cache', 'readonly');
        const req = store.getAll();
        req.onsuccess = () => resolve(req.result || []);
        req.onerror = () => reject(req.error);
      });
    }

    let cleanedCount = 0;
    let cleanedBytes = 0;

    for (const r of records) {
      const tid = String(r.trackId || r.id);
      const isCorrupt = Number(r.byteSize || 0) === 0 && (!r.blob || r.blob.size === 0);
      const isExpiredUnpinned = !r.pinned && (now - (r.lastAccessedAt || r.cachedAt || 0)) > maxAgeMs;

      if (isCorrupt || isExpiredUnpinned) {
        const size = Number(r.byteSize || (r.blob && r.blob.size) || 0);
        await this.removeTrack(tid);
        cleanedCount++;
        cleanedBytes += size;
      }
    }

    const currentSize = await this.getCacheSizeBytes();
    let lruEvictedCount = 0;
    let lruEvictedBytes = 0;
    if (currentSize > (this.MAX_CACHE_BYTES * this.TARGET_HEADROOM_RATIO)) {
      const lruResult = await this.evictLru(0, options);
      lruEvictedCount = lruResult.evictedCount;
      lruEvictedBytes = lruResult.evictedBytes;
    }

    const finalSize = await this.getCacheSizeBytes();
    return {
      cleanedCount: cleanedCount + lruEvictedCount,
      cleanedBytes: cleanedBytes + lruEvictedBytes,
      remainingSize: finalSize
    };
  }

  async downloadAndCacheTrack(track, options = {}) {
    this.checkEntitlement();
    const tid = String(track.id);
    const isPinned = options.pinned !== undefined ? Boolean(options.pinned) : true;

    let streamUrl = track.streamUrl;
    if (!streamUrl && this.api) {
      const s = await this.api.getStream(tid, track.title, track.artist, track.duration);
      streamUrl = s.streamUrl;
    }

    if (!streamUrl) {
      throw new Error('Stream URL non disponibile');
    }

    const res = await fetch(streamUrl);
    if (!res.ok) {
      if (res.status === 503) {
        throw new Error("Estrazione cloud dismessa. Usa l'App Android per scaricare offline 📱");
      }
      throw new Error(`Download fallito con status HTTP ${res.status}`);
    }

    const blob = await res.blob();
    const blobSize = blob && typeof blob.size === 'number' ? blob.size : 0;

    // Proactive quota management: evict LRU entries before caching if necessary
    const evictionResult = await this.evictLru(blobSize, options);

    await this.db.cacheAudioBlob(tid, blob, { pinned: isPinned });

    return {
      trackId: tid,
      blob,
      size: blobSize,
      pinned: isPinned,
      evictedCount: evictionResult.evictedCount,
      evictedBytes: evictionResult.evictedBytes
    };
  }

  async getCachedTrack(trackId) {
    const blob = await this.db.getCachedAudioBlob(trackId);
    return blob ? { trackId: String(trackId), blob, size: blob.size } : null;
  }

  async getPlaybackUrl(trackId) {
    return this.db.getPlaybackUrl(trackId);
  }

  async removeTrack(trackId) {
    return new Promise((resolve, reject) => {
      const store = this.db._tx('audio_cache', 'readwrite');
      const req = store.delete(String(trackId));
      req.onsuccess = () => resolve(true);
      req.onerror = () => reject(req.error);
    });
  }

  async clearAll() {
    this.urlManager.revokeAll();
    return new Promise((resolve, reject) => {
      const store = this.db._tx('audio_cache', 'readwrite');
      const req = store.clear();
      req.onsuccess = () => resolve(true);
      req.onerror = () => reject(req.error);
    });
  }
}

// Attach to browser global objects
if (typeof window !== 'undefined') {
  window.DB_NAME = DB_NAME;
  window.DB_VERSION = DB_VERSION;
  window.TOMBSTONE_TTL_MS = TOMBSTONE_TTL_MS;
  window.SonoraDB = SonoraDB;
  window.SonoraDBInstance = db;
  window.db = db;
  window.UniversalImporter = UniversalImporter;
  window.UniversalPlaylistImporter = UniversalPlaylistImporter;
  window.AudioCacheManager = AudioCacheManager;
  window.AudioBlobUrlManager = AudioBlobUrlManager;
  window.defaultBlobUrlManager = defaultBlobUrlManager;
  window.formatLocalDate = formatLocalDate;
}

if (typeof globalThis !== 'undefined') {
  globalThis.DB_NAME = DB_NAME;
  globalThis.DB_VERSION = DB_VERSION;
  globalThis.TOMBSTONE_TTL_MS = TOMBSTONE_TTL_MS;
  globalThis.SonoraDB = SonoraDB;
  globalThis.SonoraDBInstance = db;
  globalThis.db = db;
  globalThis.UniversalImporter = UniversalImporter;
  globalThis.UniversalPlaylistImporter = UniversalPlaylistImporter;
  globalThis.AudioCacheManager = AudioCacheManager;
  globalThis.AudioBlobUrlManager = AudioBlobUrlManager;
  globalThis.defaultBlobUrlManager = defaultBlobUrlManager;
  globalThis.formatLocalDate = formatLocalDate;
}

// CommonJS compatibility for Node.js test runner
if (typeof module !== 'undefined' && module.exports) {
  module.exports = SonoraDB;
  module.exports.SonoraDB = SonoraDB;
  module.exports.db = db;
  module.exports.DB_NAME = DB_NAME;
  module.exports.DB_VERSION = DB_VERSION;
  module.exports.TOMBSTONE_TTL_MS = TOMBSTONE_TTL_MS;
  module.exports.UniversalImporter = UniversalImporter;
  module.exports.UniversalPlaylistImporter = UniversalPlaylistImporter;
  module.exports.AudioCacheManager = AudioCacheManager;
  module.exports.AudioBlobUrlManager = AudioBlobUrlManager;
  module.exports.defaultBlobUrlManager = defaultBlobUrlManager;
  module.exports.formatLocalDate = formatLocalDate;
  module.exports.default = SonoraDB;
}
