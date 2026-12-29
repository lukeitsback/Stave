/**
 * Sonora Web Player — Sonora Party Mode (Real-Time WebSocket Sync)
 * File: website/js/party.js
 *
 * Implements multi-device synchronized listening:
 *   - Bidirectional WebSocket on /api/party/ws/{roomCode}
 *   - NTP clock synchronization with IQR bufferbloat spike filtering
 *   - Dual-mode operation: Synchronized Speaker vs Silent Remote Control (listenAlongEnabled)
 *   - Guest permission controls (allowGuestControls)
 *   - Exponential backoff reconnection & heartbeat ping
 * Parity with Sonora Android PartyCoordinator.
 */

(function (global) {
  'use strict';

  class PartyClient {
    constructor(options = {}) {
      this.baseUrl = (options.baseUrl || 'https://api.example.com').replace(/\/+$/, '');
      this.apiKey = options.apiKey || (global.SONORA_API_KEY || '');
      this.token = options.token || (global.api && global.api.token) || '';

      this.ws = null;
      this.roomCode = null;
      this.isHost = false;
      this.userId = options.userId || `user_${Math.random().toString(36).substring(2, 9)}`;
      this.displayName = options.displayName || 'Sonora Web';

      // Modes
      this.listenAlongEnabled = true;  // true = Synchronized Speaker; false = Silent Remote Control
      this.allowGuestControls = false; // Host setting: default coerente col backend (guest controls off)
      this.participants = [];
      this.sharedQueue = [];
      this.currentTrack = null;
      this.isPlaying = false;
      this.playbackPosition = 0;
      this.lastSyncServerTime = 0;
      this.currentQueueItemId = null;

      // NTP Clock Alignment & IQR Filter
      this.clockOffset = 0;       // (ServerTime - ClientTime) in ms
      this.rttSamples = [];       // Rolling array of { rtt, offset }
      this.maxRttSamples = 15;
      this.spikeCounter = 0;      // Tracks consecutive network bufferbloat spikes
      this._pingIntervalId = null;

      // Reconnection state
      this.reconnectAttempts = 0;
      this.maxReconnectAttempts = 10;
      this.isExplicitlyClosed = false;
      this._reconnectTimer = null;

      // Event Callbacks
      this.onRoomJoined = null;       // ({ roomCode, isHost, participants }) => void
      this.onPlaybackSync = null;     // ({ track, position, isPlaying, serverTimestamp }) => void
      this.onQueueUpdated = null;     // (sharedQueue) => void
      this.onParticipantsChanged = null; // (participants) => void
      this.onGuestControlsChanged = null; // (allowGuestControls) => void
      this.onError = null;            // (error) => void
      this.onConnectionStatus = null; // ('connecting' | 'connected' | 'reconnecting' | 'disconnected') => void
    }

    /**
     * Derives the WebSocket URL from configured HTTP baseUrl.
     * Maps https:// -> wss:// and http:// -> ws://.
     */
    _getWsUrl(roomCode) {
      const wsProtocol = this.baseUrl.startsWith('https') ? 'wss:' : 'ws:';
      const host = this.baseUrl.replace(/^https?:\/\//, '');
      // Nessuna credenziale in query string: api_key e token JWT viaggiano SOLO nell'envelope
      // del subprotocol `sonora-auth.` (e l'API key è iniettata upstream da Caddy).
      return `${wsProtocol}//${host}/api/party/ws/${roomCode.toUpperCase()}`;
    }

    _getAuthProtocol() {
      const token = this.token || (global.api && global.api.token) || (global.sonoraApp && global.sonoraApp.api && global.sonoraApp.api.token) || '';
      const envelopeData = {
        apiKey: this.apiKey || '',
        participantId: this.userId || '',
        displayName: this.displayName || 'Sonora Web',
        hostToken: this.hostToken || '',
        token: token
      };
      const jsonStr = JSON.stringify(envelopeData);
      let b64;
      if (typeof Buffer !== 'undefined') {
        b64 = Buffer.from(jsonStr).toString('base64url');
      } else if (typeof btoa !== 'undefined') {
        b64 = btoa(unescape(encodeURIComponent(jsonStr)))
          .replace(/\+/g, '-')
          .replace(/\//g, '_')
          .replace(/=+$/, '');
      } else {
        b64 = '';
      }
      return `sonora-auth.${b64}`;
    }

    /**
     * Creates a new Sonora Party room.
     * Generates a 6-character room code and initiates connection as Host.
     * Calls POST /api/party/rooms prior to connection with Pro authentication.
     * @param {string} [customCode] Optional custom code
     * @param {Object} [initialTrack] Currently playing track
     */
    async createRoom(customCode, initialTrack = null) {
      this.isHost = true;
      this.allowGuestControls = false;
      this.currentTrack = initialTrack;
      const token = this.token || (global.api && global.api.token) || (global.sonoraApp && global.sonoraApp.api && global.sonoraApp.api.token) || '';

      const fetchFn = typeof fetch !== 'undefined' ? fetch : (global.fetch || null);
      if (fetchFn) {
        const headers = {
          'Content-Type': 'application/json',
          ...(this.apiKey ? { 'X-API-Key': this.apiKey } : {})
        };
        if (token) {
          headers['Authorization'] = `Bearer ${token}`;
        }
        let res;
        try {
          res = await fetchFn(`${this.baseUrl}/api/party/rooms`, {
            method: 'POST',
            headers,
            body: JSON.stringify({})
          });
        } catch (netErr) {
          throw new Error('Impossibile contattare il server Sonora Party: ' + netErr.message);
        }

        if (res && res.ok) {
          const data = await res.json();
          if (data && data.roomCode) {
            this.roomCode = data.roomCode;
            this.hostToken = data.hostToken || '';
          }
        } else if (res) {
          let errDetail = `Errore creazione stanza (${res.status})`;
          try {
            const errJson = await res.json();
            if (errJson && errJson.detail) {
              errDetail = errJson.detail;
            }
          } catch (_) {}
          throw new Error(errDetail);
        }
      }

      if (!this.roomCode) {
        if (customCode) {
          this.roomCode = customCode.toUpperCase();
        } else {
          throw new Error('Impossibile creare la stanza Party sul server.');
        }
      }

      await this.connect(this.roomCode);
      return this.roomCode;
    }

    /**
     * Joins an existing Sonora Party room as Guest.
     * Validates room existence and entitlement before opening WebSocket.
     * @param {string} roomCode 6-character room code
     */
    async joinRoom(roomCode) {
      if (!roomCode || roomCode.trim().length < 4) {
        throw new Error('Codice stanza non valido');
      }
      this.isHost = false;
      this.roomCode = roomCode.trim().toUpperCase();
      const token = this.token || (global.api && global.api.token) || (global.sonoraApp && global.sonoraApp.api && global.sonoraApp.api.token) || '';

      const fetchFn = typeof fetch !== 'undefined' ? fetch : (global.fetch || null);
      if (fetchFn) {
        const headers = {
          ...(this.apiKey ? { 'X-API-Key': this.apiKey } : {})
        };
        if (token) {
          headers['Authorization'] = `Bearer ${token}`;
        }
        let res;
        try {
          res = await fetchFn(`${this.baseUrl}/api/party/rooms/${this.roomCode}`, {
            method: 'GET',
            headers
          });
        } catch (netErr) {
          // If network error, proceed to connect attempt
        }
        if (res && !res.ok) {
          let errDetail = res.status === 404 ? 'Party non trovato o terminato' : `Accesso stanza rifiutato (${res.status})`;
          try {
            const errJson = await res.json();
            if (errJson && errJson.detail) {
              errDetail = errJson.detail;
            }
          } catch (_) {}
          throw new Error(errDetail);
        }
      }

      await this.connect(this.roomCode);
      return this.roomCode;
    }

    /**
     * Establishes WebSocket connection to the party room.
     */
    connect(roomCode) {
      this.isExplicitlyClosed = false;
      if (this._reconnectTimer) {
        clearTimeout(this._reconnectTimer);
        this._reconnectTimer = null;
      }

      if (this.ws) {
        try {
          this.ws.close();
        } catch (e) {}
        this.ws = null;
      }

      this._emitStatus('connecting');

      return new Promise((resolve, reject) => {
        try {
          const wsUrl = this._getWsUrl(roomCode);
          const protocol = this._getAuthProtocol();
          try {
            this.ws = new WebSocket(wsUrl, [protocol]);
          } catch (_) {
            this.ws = new WebSocket(wsUrl);
          }

          let resolved = false;

          this.ws.onopen = () => {
            this.reconnectAttempts = 0;
            this._emitStatus('connected');
            this._startHeartbeatAndNtp();

            // Send handshake
            this.send({
              type: 'join',
              roomCode: this.roomCode,
              userId: this.userId,
              displayName: this.displayName,
              isHost: this.isHost,
              listenAlong: this.listenAlongEnabled
            });

            if (this.isHost && this.currentTrack) {
              this.send({
                action: 'host_set_current',
                type: 'host_set_current',
                roomCode: this.roomCode,
                userId: this.userId,
                track: this.currentTrack,
                isPlaying: Boolean(this.isPlaying),
                position: this.playbackPosition || 0,
                positionSeconds: Math.floor(this.playbackPosition || 0)
              });
            }

            resolved = true;
            resolve(this);
          };

          this.ws.onmessage = (event) => {
            this._handleMessage(event.data);
          };

          this.ws.onerror = (err) => {
            if (!resolved) {
              resolved = true;
              reject(err);
            }
            if (this.onError) this.onError(err);
          };

          this.ws.onclose = (event) => {
            this._stopHeartbeat();
            if (event && event.code === 1008) {
              const reason = event.reason || 'Connessione rifiutata dal server Party';
              const err = new Error(reason);
              if (!resolved) {
                resolved = true;
                reject(err);
              }
              if (this.onError) this.onError(err);
              this._emitStatus('disconnected');
              return;
            }
            if (!this.isExplicitlyClosed) {
              this._handleDisconnect();
            } else {
              this._emitStatus('disconnected');
            }
          };
        } catch (err) {
          reject(err);
        }
      });
    }

    /**
     * Sends JSON payload over WebSocket safely.
     */
    send(payload) {
      if (this.ws && this.ws.readyState === WebSocket.OPEN) {
        try {
          this.ws.send(JSON.stringify(payload));
          return true;
        } catch (e) {
          return false;
        }
      }
      return false;
    }

    /**
     * Disconnects and leaves the current party room.
     */
    leaveRoom() {
      this.isExplicitlyClosed = true;
      this._stopHeartbeat();
      if (this._reconnectTimer) {
        clearTimeout(this._reconnectTimer);
        this._reconnectTimer = null;
      }

      if (this.ws) {
        try {
          this.send({ type: 'leave', userId: this.userId, roomCode: this.roomCode });
          this.ws.close(1000, 'User left party');
        } catch (e) {}
        this.ws = null;
      }

      this.roomCode = null;
      this.allowGuestControls = false;
      this.participants = [];
      this.sharedQueue = [];
      // Consenti una nuova onRoomJoined al prossimo ingresso (evita stato stale sulla 2ª stanza).
      this._roomJoinedTriggered = false;
      this._emitStatus('disconnected');
    }

    // =========================================================================
    // ROOM CONTROL ACTIONS
    // =========================================================================

    /**
     * Plays a track in the shared room.
     * Permitted if user is Host OR allowGuestControls is enabled.
     */
    playTrack(track, position = 0) {
      if (!this.isHost && !this.allowGuestControls) {
        console.warn('[Party] Control denied: Guest controls disabled by host');
        return false;
      }

      this.currentTrack = track;
      this.playbackPosition = position;
      this.isPlaying = true;

      return this.send({
        action: this.isHost ? 'host_play_track' : 'play_track_now',
        type: this.isHost ? 'host_play_track' : 'play_track',
        roomCode: this.roomCode,
        userId: this.userId,
        track,
        position,
        positionMs: Math.round(position * 1000),
        isPlaying: true,
        timestamp: this.getSyncedServerTime()
      });
    }

    /**
     * Broadcasts pause or resume state.
     */
    setPlaybackState(isPlaying, position = 0) {
      if (!this.isHost && !this.allowGuestControls) {
        return false;
      }

      this.isPlaying = isPlaying;
      this.playbackPosition = position;

      return this.send({
        action: 'play_pause',
        type: 'sync_playback',
        roomCode: this.roomCode,
        userId: this.userId,
        isPlaying,
        position,
        positionMs: Math.round(position * 1000),
        positionSeconds: Math.floor(position),
        timestamp: this.getSyncedServerTime()
      });
    }

    /**
     * Broadcasts seek position in seconds across Sonora Party.
     * Permitted if user is Host OR allowGuestControls is enabled.
     */
    seekPlayback(position, durationSeconds = null) {
      if (!this.isHost && !this.allowGuestControls) {
        console.warn('[Party] Control denied: Guest controls disabled by host');
        return false;
      }

      this.playbackPosition = Math.max(0, Number(position) || 0);
      const dur = durationSeconds != null ? Number(durationSeconds) : (this.durationSeconds || undefined);

      return this.send({
        action: 'sync_playback',
        type: 'sync_playback',
        roomCode: this.roomCode,
        userId: this.userId,
        queueItemId: this.currentQueueItemId || undefined,
        isPlaying: this.isPlaying,
        position: this.playbackPosition,
        positionMs: Math.round(this.playbackPosition * 1000),
        positionSeconds: Math.floor(this.playbackPosition),
        durationSeconds: dur,
        timestamp: this.getSyncedServerTime()
      });
    }

    /**
     * Sostituisce l'intera coda condivisa (solo per import massivo).
     * Le mutazioni singole usano le azioni granulari add_track/remove_track/move_track:
     * il backend `import_playlist` è append-only e causava duplicati.
     */
    updateQueue(queue) {
      if (!this.isHost && !this.allowGuestControls) return false;
      this.sharedQueue = queue;
      this.send({
        action: 'import_playlist',
        type: 'queue_update',
        roomCode: this.roomCode,
        userId: this.userId,
        tracks: queue.map(item => item.track || item)
      });
      return true;
    }

    /**
     * Appends a track to the collaborative shared queue (azione granulare `add_track`).
     */
    addTrackToQueue(track) {
      if (!this.isHost && !this.allowGuestControls) return false;
      const item = {
        queueItemId: `q_${Date.now()}_${Math.random().toString(36).substr(2, 6)}`,
        track: track,
        addedBy: this.userId,
        addedByName: this.displayName || 'Anonimo',
        addedAt: Date.now()
      };
      // Optimistic local append; il server genera il queueItemId reale e riconcilia al broadcast 'state'.
      this.sharedQueue = [...this.sharedQueue, item];
      this.send({
        action: 'add_track',
        type: 'add_track',
        roomCode: this.roomCode,
        userId: this.userId,
        track
      });
      return true;
    }

    /**
     * Removes a track from the collaborative shared queue (azione granulare `remove_track`).
     */
    removeTrackFromQueue(queueItemId) {
      if (!this.isHost && !this.allowGuestControls) return false;
      this.sharedQueue = this.sharedQueue.filter(item => item.queueItemId !== queueItemId && item.id !== queueItemId);
      this.send({
        action: 'remove_track',
        type: 'remove_track',
        roomCode: this.roomCode,
        userId: this.userId,
        queueItemId
      });
      return true;
    }

    /**
     * Reorders tracks in the collaborative shared queue (azione granulare `move_track`).
     */
    moveQueueItem(fromIndex, toIndex) {
      if (!this.isHost && !this.allowGuestControls) return false;
      if (fromIndex < 0 || fromIndex >= this.sharedQueue.length || toIndex < 0 || toIndex >= this.sharedQueue.length) return false;
      const newQueue = [...this.sharedQueue];
      const [moved] = newQueue.splice(fromIndex, 1);
      newQueue.splice(toIndex, 0, moved);
      this.sharedQueue = newQueue;
      const itemId = moved && (moved.queueItemId || moved.id);
      if (itemId) {
        this.send({
          action: 'move_track',
          type: 'move_track',
          roomCode: this.roomCode,
          userId: this.userId,
          queueItemId: itemId,
          toIndex
        });
      }
      return true;
    }

    /**
     * Host setting: Toggles guest controls.
     */
    setGuestControls(allowed) {
      if (!this.isHost) return false;
      this.allowGuestControls = Boolean(allowed);
      return this.send({
        action: 'set_permissions',
        type: 'host_control',
        roomCode: this.roomCode,
        allowGuestControls: this.allowGuestControls
      });
    }

    /**
     * Toggles between Synchronized Speaker and Silent Remote Control.
     * When false: Client can manage queue and room without playing audio locally.
     * @param {boolean} enabled
     */
    setListenAlong(enabled) {
      // listenAlong è uno stato locale (Speaker sincronizzato vs Telecomando muto):
      // il backend non gestisce `update_participant_state`, quindi non inviamo nulla.
      this.listenAlongEnabled = Boolean(enabled);
    }

    // =========================================================================
    // NTP CLOCK SYNCHRONIZATION WITH IQR SPIKE FILTER
    // =========================================================================

    /**
     * Initiates NTP ping request: records client transmit time T0.
     */
    _sendNtpPing() {
      const t0 = Date.now();
      this.send({
        action: 'party_ping',
        type: 'party_ping',
        clientSendMs: t0,
        clientTime: t0
      });
    }

    /**
     * Processes server pong response with T0, T1, T2, T3 to calculate clock offset.
     * Applies Interquartile Range (IQR) filtering over rolling samples to discard
     * transient bufferbloat network spikes.
     */
    _handleNtpPong(msg) {
      const t3 = Date.now();
      const t0 = msg.clientSendMs || msg.clientTime || (t3 - 50);
      const t1 = msg.serverRecvAtMs || msg.serverReceiveTime || msg.serverTime || t3;
      const t2 = msg.serverSentAtMs || msg.serverTransmitTime || msg.serverTime || t1;

      const rtt = Math.max(0, (t3 - t0) - (t2 - t1));
      const offset = ((t1 - t0) + (t2 - t3)) / 2;

      this._addRttSample(rtt, offset);
    }

    /**
     * Adds RTT sample and updates clock offset using IQR filtering.
     * Evaluates candidates against historical baseline to prevent outlier pollution.
     */
    _addRttSample(rtt, offset) {
      if (this.rttSamples.length < 3) {
        this.rttSamples.push({ rtt, offset });
        this.clockOffset = offset;
        return;
      }

      // Calculate IQR on existing baseline samples
      const sortedRtt = [...this.rttSamples].sort((a, b) => a.rtt - b.rtt);
      const q1 = sortedRtt[Math.floor(sortedRtt.length * 0.25)].rtt;
      const q3 = sortedRtt[Math.floor(sortedRtt.length * 0.75)].rtt;
      const iqr = q3 - q1;
      const maxAllowedRtt = q3 + 1.5 * iqr;

      // Check if candidate RTT is an outlier spike
      if (rtt > maxAllowedRtt) {
        this.spikeCounter++;
        // If 3 consecutive spikes occur (network handoff Wi-Fi <-> 4G/5G), reset samples
        if (this.spikeCounter >= 3) {
          this.rttSamples = [{ rtt, offset }];
          this.clockOffset = offset;
          this.spikeCounter = 0;
        }
        return;
      }

      // Valid non-outlier sample: accept into history
      this.spikeCounter = 0;
      this.rttSamples.push({ rtt, offset });
      if (this.rttSamples.length > this.maxRttSamples) {
        this.rttSamples.shift();
      }

      // Median offset of samples
      const sortedOffsets = [...this.rttSamples].sort((a, b) => a.offset - b.offset);
      const mid = Math.floor(sortedOffsets.length / 2);
      this.clockOffset = sortedOffsets[mid].offset;
    }

    /**
     * Returns the calibrated server time in milliseconds.
     */
    getSyncedServerTime() {
      return Date.now() + this.clockOffset;
    }

    /**
     * Calculates calibrated track position taking elapsed time into account.
     */
    computeCalibratedPosition(basePosition, serverTimestamp, isPlaying) {
      if (!isPlaying) return basePosition;
      const currentServerTime = this.getSyncedServerTime();
      const elapsedSeconds = Math.max(0, (currentServerTime - serverTimestamp) / 1000.0);
      return basePosition + elapsedSeconds;
    }

    // =========================================================================
    // INTERNAL MESSAGE DISPATCH & LIFECYCLE
    // =========================================================================

    _handleMessage(raw) {
      let msg;
      try {
        msg = JSON.parse(raw);
      } catch (e) {
        return;
      }

      switch (msg.type) {
        case 'party_pong':
        case 'pong':
          this._handleNtpPong(msg);
          break;

        case 'party_terminated':
          this.isExplicitlyClosed = true;
          this._stopHeartbeat();
          if (this.ws) {
            try { this.ws.close(1000, 'Party terminato'); } catch (e) {}
            this.ws = null;
          }
          this._emitStatus('disconnected');
          if (this.onError) {
            this.onError(new Error(msg.reason || 'La sessione Sonora Party è stata terminata.'));
          }
          break;

        case 'state': {
          this.roomCode = msg.roomCode || this.roomCode;
          this.participants = msg.participants || [];
          this.sharedQueue = msg.queue || [];
          this.allowGuestControls = msg.allowGuestControls === true;

          const me = this.participants.find(p => p.id === this.userId);
          if (me && me.isHost !== undefined) {
            this.isHost = Boolean(me.isHost);
          }

          if (this.onRoomJoined && !this._roomJoinedTriggered) {
            this._roomJoinedTriggered = true;
            this.onRoomJoined({
              roomCode: this.roomCode,
              isHost: this.isHost,
              participants: this.participants,
              allowGuestControls: this.allowGuestControls
            });
          }

          if (this.onParticipantsChanged) {
            this.onParticipantsChanged(this.participants);
          }

          if (this.onQueueUpdated) {
            this.onQueueUpdated(this.sharedQueue);
          }

          if (this.onGuestControlsChanged) {
            this.onGuestControlsChanged(this.allowGuestControls);
          }

          this.currentQueueItemId = msg.currentQueueItemId || null;
          const currentQueueItem = this.sharedQueue.find(item => item.queueItemId === msg.currentQueueItemId);
          const track = currentQueueItem ? (currentQueueItem.track || currentQueueItem) : this.currentTrack;
          if (track) {
            this.currentTrack = track;
          }
          this.isPlaying = Boolean(msg.isPlaying);
          this.playbackPosition = (msg.positionMs !== undefined ? msg.positionMs / 1000.0 : (msg.positionSeconds || 0));
          this.lastSyncServerTime = msg.playbackUpdatedAtMs || msg.serverSentAtMs || this.getSyncedServerTime();

          if (this.onPlaybackSync) {
            const calibratedPos = this.computeCalibratedPosition(this.playbackPosition, this.lastSyncServerTime, this.isPlaying);
            this.onPlaybackSync({
              track: this.currentTrack,
              position: calibratedPos,
              rawPosition: this.playbackPosition,
              isPlaying: this.isPlaying,
              serverTimestamp: this.lastSyncServerTime,
              listenAlong: this.listenAlongEnabled
            });
          }
          break;
        }

        case 'room_joined':
          this.roomCode = msg.roomCode || this.roomCode;
          this.isHost = Boolean(msg.isHost);
          this.allowGuestControls = msg.allowGuestControls === true;
          this.participants = msg.participants || [];
          this.sharedQueue = msg.queue || [];
          if (this.onRoomJoined) {
            this.onRoomJoined({
              roomCode: this.roomCode,
              isHost: this.isHost,
              participants: this.participants,
              allowGuestControls: this.allowGuestControls
            });
          }
          break;

        case 'sync_playback':
        case 'track_changed':
          this.currentTrack = msg.track || this.currentTrack;
          this.isPlaying = Boolean(msg.isPlaying);
          this.playbackPosition = msg.position || (msg.positionMs ? msg.positionMs / 1000.0 : 0);
          this.lastSyncServerTime = msg.timestamp || msg.playbackUpdatedAtMs || this.getSyncedServerTime();

          if (this.onPlaybackSync) {
            const calibratedPos = this.computeCalibratedPosition(this.playbackPosition, this.lastSyncServerTime, this.isPlaying);
            this.onPlaybackSync({
              track: this.currentTrack,
              position: calibratedPos,
              rawPosition: this.playbackPosition,
              isPlaying: this.isPlaying,
              serverTimestamp: this.lastSyncServerTime,
              listenAlong: this.listenAlongEnabled
            });
          }
          break;

        case 'queue_updated':
          this.sharedQueue = msg.queue || [];
          if (this.onQueueUpdated) this.onQueueUpdated(this.sharedQueue);
          break;

        case 'participants_updated':
          this.participants = msg.participants || [];
          if (this.onParticipantsChanged) this.onParticipantsChanged(this.participants);
          break;

        case 'guest_controls_updated':
          this.allowGuestControls = msg.allowGuestControls === true;
          if (this.onGuestControlsChanged) this.onGuestControlsChanged(this.allowGuestControls);
          break;

        case 'error':
          if (this.onError) this.onError(new Error(msg.detail || msg.message || 'Party error'));
          break;
      }
    }

    _startHeartbeatAndNtp() {
      this._stopHeartbeat();
      // Initial burst of 3 pings for rapid clock alignment
      this._sendNtpPing();
      setTimeout(() => this._sendNtpPing(), 500);
      setTimeout(() => this._sendNtpPing(), 1500);

      // Periodic ping every 25s
      this._pingIntervalId = setInterval(() => {
        this._sendNtpPing();
      }, 25000);
    }

    _stopHeartbeat() {
      if (this._pingIntervalId) {
        clearInterval(this._pingIntervalId);
        this._pingIntervalId = null;
      }
    }

    _handleDisconnect() {
      this._stopHeartbeat();
      if (this.isExplicitlyClosed || !this.roomCode) return;

      this.reconnectAttempts++;
      if (this.reconnectAttempts <= this.maxReconnectAttempts) {
        this._emitStatus('reconnecting');
        // Exponential backoff: min(1000 * 2^(attempts-1), 10000)
        const delay = Math.min(1000 * Math.pow(2, this.reconnectAttempts - 1), 10000);
        this._reconnectTimer = setTimeout(() => {
          if (!this.isExplicitlyClosed && this.roomCode) {
            this.connect(this.roomCode).catch(() => {});
          }
        }, delay);
      } else {
        this._emitStatus('disconnected');
        if (this.onError) this.onError(new Error('Impossibile riconnettersi alla stanza Sonora Party'));
      }
    }

    _emitStatus(status) {
      if (this.onConnectionStatus) this.onConnectionStatus(status);
    }

    _generateRoomCode() {
      const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'; // Unambiguous chars
      let code = '';
      for (let i = 0; i < 6; i++) {
        code += chars.charAt(Math.floor(Math.random() * chars.length));
      }
      return code;
    }

    /**
     * Generates a self-contained, crisp vector SVG QR Code (Version 1-6)
     * using a single combined SVG <path> for optimal DOM rendering performance.
     * Zero-dependencies, 100% offline.
     * @param {string} text Text or URL to encode
     * @param {Object} [options] Rendering options
     * @returns {string} SVG XML string
     */
    static generateQrSvg(text, options = {}) {
      if (!text || typeof text !== 'string') return '';
      const size = options.size || 180;
      const margin = options.margin !== undefined ? options.margin : 2;
      const darkColor = options.darkColor || '#121414';
      const lightColor = options.lightColor || '#FFFFFF';

      // GF(256) tables with primitive polynomial 0x11D
      const exp = new Uint8Array(512);
      const log = new Uint8Array(256);
      let x = 1;
      for (let i = 0; i < 255; i++) {
        exp[i] = x;
        exp[i + 255] = x;
        log[x] = i;
        x = (x << 1) ^ (x & 128 ? 0x11d : 0);
      }
      function gfMul(a, b) {
        return (a === 0 || b === 0) ? 0 : exp[log[a] + log[b]];
      }
      function rsCalc(data, n) {
        let poly = [1];
        for (let i = 0; i < n; i++) {
          const next = new Array(poly.length + 1).fill(0);
          for (let j = 0; j < poly.length; j++) {
            next[j] ^= gfMul(poly[j], exp[i]);
            next[j + 1] ^= poly[j];
          }
          poly = next;
        }
        const res = new Uint8Array(n);
        for (let i = 0; i < data.length; i++) {
          const coef = data[i] ^ res[0];
          for (let j = 0; j < n - 1; j++) {
            res[j] = res[j + 1] ^ gfMul(poly[n - 1 - j], coef);
          }
          res[n - 1] = gfMul(poly[0], coef);
        }
        return res;
      }

      const TABLE = [
        [1, 21, 26, 19, 7, []],
        [2, 25, 44, 34, 10, [6, 18]],
        [3, 29, 70, 55, 15, [6, 22]],
        [4, 33, 100, 80, 20, [6, 26]],
        [5, 37, 134, 108, 26, [6, 30]],
        [6, 41, 172, 136, 36, [6, 34]]
      ];

      const utf8 = [];
      for (let i = 0; i < text.length; i++) {
        const c = text.charCodeAt(i);
        if (c < 128) utf8.push(c);
        else if (c < 2048) { utf8.push(192 | (c >> 6)); utf8.push(128 | (c & 63)); }
        else { utf8.push(224 | (c >> 12)); utf8.push(128 | ((c >> 6) & 63)); utf8.push(128 | (c & 63)); }
      }

      let row = TABLE[0];
      for (const r of TABLE) {
        if (utf8.length <= r[3] - 3) { row = r; break; }
        row = r;
      }
      const [, dim, totalCW, dataCW, ecCW, alignPos] = row;

      const bits = [];
      function pushBits(val, len) {
        for (let i = len - 1; i >= 0; i--) bits.push((val >> i) & 1);
      }
      pushBits(4, 4); // Byte mode
      pushBits(utf8.length, 8); // Length indicator
      for (const b of utf8) pushBits(b, 8);
      const maxBits = dataCW * 8;
      const termLen = Math.min(4, maxBits - bits.length);
      pushBits(0, termLen);
      while (bits.length % 8 !== 0) bits.push(0);
      const pad = [0xEC, 0x11];
      let p = 0;
      while (bits.length < maxBits) { pushBits(pad[p % 2], 8); p++; }

      const dataBytes = new Uint8Array(dataCW);
      for (let i = 0; i < dataCW; i++) {
        let b = 0;
        for (let j = 0; j < 8; j++) b = (b << 1) | bits[i * 8 + j];
        dataBytes[i] = b;
      }
      const ecBytes = rsCalc(dataBytes, ecCW);
      const cw = new Uint8Array(totalCW);
      cw.set(dataBytes, 0);
      cw.set(ecBytes, dataCW);

      // Matrix
      const mat = Array.from({ length: dim }, () => new Array(dim).fill(0));
      const res = Array.from({ length: dim }, () => new Array(dim).fill(false));

      function setFinder(startR, startC) {
        for (let r = -1; r <= 7; r++) {
          for (let c = -1; c <= 7; c++) {
            const nr = startR + r, nc = startC + c;
            if (nr < 0 || nr >= dim || nc < 0 || nc >= dim) continue;
            res[nr][nc] = true;
            if (r >= 0 && r <= 6 && c >= 0 && c <= 6) {
              mat[nr][nc] = (r === 0 || r === 6 || c === 0 || c === 6 || (r >= 2 && r <= 4 && c >= 2 && c <= 4)) ? 1 : 0;
            } else {
              mat[nr][nc] = 0;
            }
          }
        }
      }
      setFinder(0, 0);
      setFinder(0, dim - 7);
      setFinder(dim - 7, 0);

      // Timing
      for (let i = 8; i < dim - 8; i++) {
        mat[6][i] = (i % 2 === 0) ? 1 : 0; res[6][i] = true;
        mat[i][6] = (i % 2 === 0) ? 1 : 0; res[i][6] = true;
      }

      // Alignment
      if (alignPos.length > 0) {
        for (const r of alignPos) {
          for (const c of alignPos) {
            if (res[r][c]) continue;
            for (let dr = -2; dr <= 2; dr++) {
              for (let dc = -2; dc <= 2; dc++) {
                res[r + dr][c + dc] = true;
                mat[r + dr][c + dc] = (Math.abs(dr) === 2 || Math.abs(dc) === 2 || (dr === 0 && dc === 0)) ? 1 : 0;
              }
            }
          }
        }
      }

      // Dark module
      mat[dim - 8][8] = 1;
      res[dim - 8][8] = true;

      // Format info area reserved
      for (let i = 0; i <= 8; i++) {
        if (i !== 6) { res[8][i] = true; res[i][8] = true; }
      }
      for (let i = 0; i < 8; i++) {
        res[8][dim - 1 - i] = true;
        res[dim - 1 - i][8] = true;
      }

      // Place codewords in zigzag
      const cwBits = [];
      for (let i = 0; i < totalCW; i++) {
        for (let j = 7; j >= 0; j--) cwBits.push((cw[i] >> j) & 1);
      }

      let bitIdx = 0;
      let dir = -1;
      let currR = dim - 1;
      for (let currC = dim - 1; currC > 0; currC -= 2) {
        if (currC === 6) currC--;
        while (true) {
          for (let cOffset = 0; cOffset < 2; cOffset++) {
            const c = currC - cOffset;
            if (!res[currR][c]) {
              const bit = bitIdx < cwBits.length ? cwBits[bitIdx++] : 0;
              const mask = ((currR + c) % 2 === 0) ? 1 : 0;
              mat[currR][c] = bit ^ mask;
            }
          }
          const nextR = currR + dir;
          if (nextR < 0 || nextR >= dim) {
            dir = -dir;
            break;
          }
          currR = nextR;
        }
      }

      // Format info: Level L (01), Mask 0 (000) -> 0x77C4 (111011111000100)
      const fmt = 0x77C4;
      for (let i = 0; i < 15; i++) {
        const bit = (fmt >> i) & 1;
        if (i < 6) mat[8][i] = bit;
        else if (i < 8) mat[8][i + 1] = bit;
        else if (i === 8) mat[7][8] = bit;
        else mat[14 - i][8] = bit;

        if (i < 8) mat[dim - 1 - i][8] = bit;
        else mat[8][dim - 15 + i] = bit;
      }

      // Build combined SVG path
      let pathD = '';
      for (let r = 0; r < dim; r++) {
        for (let c = 0; c < dim; c++) {
          if (mat[r][c] === 1) {
            pathD += `M${c + margin},${r + margin}h1v1h-1z `;
          }
        }
      }

      const viewBoxSize = dim + margin * 2;
      return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${viewBoxSize} ${viewBoxSize}" width="${size}" height="${size}" shape-rendering="crispEdges" class="sonora-qr-svg"><rect width="${viewBoxSize}" height="${viewBoxSize}" fill="${lightColor}" rx="1"/><path d="${pathD.trim()}" fill="${darkColor}"/></svg>`;
    }
  }

  // Export module
  const exportObj = {
    PartyClient,
    generateQrSvg: PartyClient.generateQrSvg
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = exportObj;
  }
  if (typeof global !== 'undefined') {
    global.PartyClient = PartyClient;
    global.generatePartyQrSvg = PartyClient.generateQrSvg;
  }
})(typeof window !== 'undefined' ? window : globalThis);
