/**
 * Sonora Web Player — Audio & DSP Engine
 * File: website/js/audio.js
 *
 * Implements the studio-grade Web Audio API processing graph:
 *   SourceNode -> 5-Band EQ -> Bass Boost -> 3D Spatial Virtualizer ->
 *   Loudness Normalizer -> Studio Peak Limiter -> Master Gain -> Analyser -> Destination
 *
 * Fully compliant with PROJECT.md § Milestone 2 and Android DSP parity.
 */

(function (global) {
  'use strict';

  class AudioEngine {
    constructor() {
      // Web Audio API core nodes
      this.audioCtx = null;
      this.audioElement = null;
      this.sourceNode = null;

      // DSP Node Graph
      this.eqFilters = [];           // 5 BiquadFilterNodes (60Hz, 230Hz, 910Hz, 3.6kHz, 14kHz)
      this.bassFilter = null;        // Lowshelf at 100Hz
      this.spatialSplitter = null;   // ChannelSplitter(2)
      this.spatialMerger = null;     // ChannelMerger(2)
      this.sideGain = null;          // Side channel stereo expansion gain
      this.loudnessGain = null;      // GainNode for ITU-R BS.1770 / AES TD1008
      this.limiter = null;           // DynamicsCompressor (brickwall -1.0 dBFS)
      this.masterGain = null;        // Master volume GainNode
      this.analyser = null;          // AnalyserNode (FFT 512)

      // State & Playback
      this.currentTrack = null;
      this.crossfadeDuration = 4;    // 1s to 12s
      this.eqFrequencies = [60, 230, 910, 3600, 14000];
      this.eqGains = [0, 0, 0, 0, 0];
      this.bassStrength = 0;         // 0 - 100%
      this.virtualizerStrength = 0;  // 0 - 100%

      // Dual-Engine Architecture (HTML5 Audio + Official YouTube IFrame Engine)
      this.activeEngine = 'html5';   // 'html5' | 'youtube'
      this.ytPlayer = null;
      this.ytPlayerReady = false;
      this.ytTimeUpdateInterval = null;
      this._masterVolume = 1.0;
      this._ytVolume = 1.0;
      this._ytTargetVideoId = null;
      this._ytTargetStartSeconds = 0;
      this._fallbackVideoId = null;
      this._isRenewingHmac = false;
      this._hmacRenewAttempts = 0;
      this._pendingSeekTarget = null;
      this._seekTimeoutTimer = null;
      this.db = null;
      this.isOfflineCached = false;

      // Visualizer State
      this._visualizerAnimId = null;
      this._visualizerMode = 'bars'; // 'bars' | 'wave'
      this._visualizerDataArray = null;
      this._visualizerCanvas = null;
      this._peakCaps = [];           // Float array for bar peak gravity drops
      this._peakVelocities = [];     // Gravity drop velocities

      // Hardware EQ Presets
      this.PRESETS = {
        'Flat':         { gains: [0, 0, 0, 0, 0], bass: 0, virt: 0 },
        'Bass Boost':   { gains: [7, 5, 1, 2, 4], bass: 85, virt: 30 },
        'Hip Hop':      { gains: [6, 3, -1, 2, 4], bass: 70, virt: 35 },
        'Pop':          { gains: [-1, 2, 5, 3, -1], bass: 30, virt: 20 },
        'Rock':         { gains: [5, 3, -1, 3, 5], bass: 50, virt: 30 },
        'Electronic':   { gains: [5, 4, 1, 3, 5], bass: 65, virt: 60 },
        'Vocal Boost':  { gains: [-2, 1, 5, 4, 1], bass: 10, virt: 20 },
        'Acoustic':     { gains: [3, 2, 1, 3, 4], bass: 25, virt: 30 },
        'Jazz':         { gains: [3, 2, 0, 2, 4], bass: 30, virt: 40 },
        '3D Surround':  { gains: [2, 1, 2, 4, 5], bass: 40, virt: 90 },
        'Custom':       { gains: [0, 0, 0, 0, 0], bass: 0, virt: 0 }
      };
      this.currentPreset = 'Flat';

      // Audio Modifier Presets (Parity with Android ModifierPreset.kt)
      this.MODIFIER_PRESETS = {
        'original':      { id: 'original',      label: 'Originale', speed: 1.0,  playbackRate: 1.0,  pitch: 1.0,  reverbEnabled: false },
        'sped_up':       { id: 'sped_up',       label: 'Sped Up ⚡', speed: 1.25, playbackRate: 1.25, pitch: 1.25, reverbEnabled: false },
        'slowed_reverb': { id: 'slowed_reverb', label: 'Slowed 🌙', speed: 0.85, playbackRate: 0.85, pitch: 0.85, reverbEnabled: true }
      };
      this.modifierPreset = 'original';
      this.playbackSpeed = 1.0;
      this.playbackPitch = 1.0;
      this.reverbEnabled = false;
      this.reverbConvolver = null;
      this.reverbWetGain = null;

      this._loadPersistedEqSettings();

      // Event listeners / callbacks
      this.onTimeUpdate = null;
      this.onTrackEnded = null;
      this.onPlayStateChange = null;
      this.onError = null;
      this.onSleepTimerTick = null;
      this.onSeek = null;
      this.onBuffering = null;
      this._isBuffering = false;

      // Sleep Timer State
      this._sleepTimerInterval = null;
      this._sleepTimerRemainingMs = null;
      this._sleepTimerEndOfTrack = false;
      this._sleepTimerBaseVolume = 1.0;
    }

    /**
     * Updates and broadcasts audio buffering/loading state.
     * @param {boolean} isBuffering
     */
    setBuffering(isBuffering) {
      const val = Boolean(isBuffering);
      if (this._isBuffering === val) return;
      this._isBuffering = val;
      if (typeof this.onBuffering === 'function') {
        try {
          this.onBuffering(val);
        } catch (err) {
          console.warn('[AudioEngine] onBuffering callback error:', err);
        }
      }
    }

    /**
     * Initializes the AudioContext, wires the DSP pipeline, and binds Autoplay unlock.
     * Safe to call multiple times to recreate the audio graph cleanly.
     * @param {HTMLMediaElement} [audioElement] Optional existing audio element
     */
    init(audioElement) {
      // 1. Audio element setup (YouTube IFrame is loaded lazily on-demand in playYouTubeTrack / fallback - W9)
      this.audioElement = audioElement || this.audioElement || (typeof Audio !== 'undefined' ? new Audio() : null);
      if (this.audioElement) {
        this.audioElement.crossOrigin = 'anonymous';
        this.audioElement.preload = 'auto';
        this.audioElement.volume = 1.0; // Decoupled: always 1.0; attenuation managed solely by Web Audio masterGain

        // Bind standard events
        this.audioElement.ontimeupdate = () => {
          if (this.activeEngine !== 'html5') return;
          if (this.onTimeUpdate) {
            this.onTimeUpdate(this.audioElement.currentTime, this.audioElement.duration || 0);
          }
          this.updateMediaSessionPosition();
        };

        this.audioElement.onwaiting = () => {
          if (this.activeEngine !== 'html5') return;
          this.setBuffering(true);
        };

        this.audioElement.onplaying = () => {
          if (this.activeEngine !== 'html5') return;
          this.setBuffering(false);
        };

        this.audioElement.oncanplay = () => {
          if (this.activeEngine !== 'html5') return;
          this.setBuffering(false);
        };

        this.audioElement.onseeking = () => {
          if (this.activeEngine !== 'html5') return;
          this.setBuffering(true);
        };

        this.audioElement.onended = () => {
          if (this.activeEngine !== 'html5') return;
          this.setBuffering(false);
          this.stopVisualizer();
          this._clearProactiveHmacRenewal();
          if (this.onTrackEnded) this.onTrackEnded(this.currentTrack);
        };

        this.audioElement.onplay = () => {
          if (this.activeEngine !== 'html5') return;
          this.setBuffering(false);
          this.startVisualizer();
          this.setMediaSessionPlaybackState('playing');
          if (this.onPlayStateChange) this.onPlayStateChange(true);
          this._scheduleProactiveHmacRenewal();
        };

        this.audioElement.onpause = () => {
          if (this.activeEngine !== 'html5') return;
          this.setBuffering(false);
          this.stopVisualizer();
          this._clearProactiveHmacRenewal();
          this.setMediaSessionPlaybackState('paused');
          if (this.onPlayStateChange) this.onPlayStateChange(false);
        };

        this.audioElement.onseeked = () => {
          this.setBuffering(false);
          this._clearSeekTimeout();
          this._pendingSeekTarget = null;
        };

        this.audioElement.onerror = async (e) => {
          if (this.activeEngine !== 'html5') return;
          console.warn('[AudioEngine] Segnalazione evento errore HTML5 Audio Element:', (e && e.type) || 'error');
          this._clearProactiveHmacRenewal();
          this._clearSeekTimeout();

          const failedSrc = (this.audioElement && this.audioElement.src) || '';
          if (failedSrc && (failedSrc.includes('dzcdn.net') || failedSrc.includes('preview'))) {
            this._failedPreviews = this._failedPreviews || new Set();
            this._failedPreviews.add(failedSrc);
            if (this.currentTrack) {
              this.currentTrack._previewFailed = true;
            }
          }

          const mediaErr = this.audioElement && this.audioElement.error;
          const errCode = (mediaErr && mediaErr.code) || 0;
          const errMsg = (e && e.message) || (mediaErr && mediaErr.message) || '';
          const is403 = Boolean(errMsg && errMsg.includes('403'));
          const is416 = Boolean(errMsg && errMsg.includes('416'));
          const isFormatOrDecodeError = Boolean(
            errCode === 3 /* MEDIA_ERR_DECODE */ ||
            errCode === 4 /* MEDIA_ERR_SRC_NOT_SUPPORTED */ ||
            (errMsg && (
              errMsg.includes('Format error') ||
              errMsg.includes('MEDIA_ELEMENT_ERROR') ||
              errMsg.includes('DEMUXER_ERROR')
            ))
          );
          const isHardFail = is416 || isFormatOrDecodeError || Boolean(errMsg && (errMsg.includes('404') || errMsg.includes('NotAllowedError')));

          // 404 / 416 (seek oltre chunk cache) / formato non supportato / autoplay bloccato -> failover immediato su YouTube IFrame
          if (isHardFail) {
            const recovered = this._handleHtml5Fallback();
            if (!recovered && this.onError) this.onError(e);
            return;
          }

          // Cap globale rinnovi HMAC per traccia (max 3 tentativi) per evitare loop infiniti
          const MAX_HMAC_RENEW_ATTEMPTS = 3;
          if ((this._hmacRenewAttempts || 0) >= MAX_HMAC_RENEW_ATTEMPTS) {
            console.warn(`[AudioEngine] Limite massimo rinnovi HMAC (${MAX_HMAC_RENEW_ATTEMPTS}) raggiunto per traccia. Failover su YouTube.`);
            const recovered = this._handleHtml5Fallback();
            if (!recovered && this.onError) this.onError(e);
            return;
          }

          // 403 (traccia eliminata / IP bloccato): massimo 1 tentativo di rinnovo per non
          // entrare in loop infinito, poi failover su YouTube IFrame.
          if (is403) {
            if ((this._hmac403RenewAttempts || 0) >= 1) {
              const recovered = this._handleHtml5Fallback();
              if (!recovered && this.onError) this.onError(e);
              return;
            }
            this._hmac403RenewAttempts = (this._hmac403RenewAttempts || 0) + 1;
          }

          this._hmacRenewAttempts = (this._hmacRenewAttempts || 0) + 1;

          // 401 / scadenza HMAC / 403: rinnovo della Signed URL prima di declassare su YouTube (BUG-07)
          const renewed = await this._tryRenewHmacAndResume();
          if (!renewed) {
            const recovered = this._handleHtml5Fallback();
            if (!recovered && this.onError) this.onError(e);
          }
        };
      }

      // 2. AudioContext initialization
      const AudioContextClass = (typeof window !== 'undefined' && (window.AudioContext || window.webkitAudioContext)) ||
                                (typeof global !== 'undefined' && global.AudioContext);
      if (!AudioContextClass) {
        return this;
      }

      this.audioCtx = new AudioContextClass();

      // 3. Autoplay Policy Gesture Listeners (Unlock on first interaction)
      const unlock = () => {
        this.unlockAudioContext();
      };
      if (typeof window !== 'undefined' && window.addEventListener) {
        ['click', 'keydown', 'touchstart', 'pointerdown'].forEach((evt) => {
          window.addEventListener(evt, unlock, { once: true, passive: true });
        });
      }

      // 4. Source Node
      if (this.audioElement && this.audioCtx.createMediaElementSource) {
        try {
          this.sourceNode = this.audioCtx.createMediaElementSource(this.audioElement);
        } catch (e) {
          // In case element is already connected to another source node
          if (!this.sourceNode && this.audioCtx.createGain) {
            this.sourceNode = this.audioCtx.createGain();
          }
        }
      }

      // 5. 5-Band Hardware EQ BiquadFilters
      // [60Hz (lowshelf), 230Hz (peaking), 910Hz (peaking), 3.6kHz (peaking), 14kHz (highshelf)]
      this.eqFilters = this.eqFrequencies.map((freq, idx) => {
        const filter = this.audioCtx.createBiquadFilter();
        filter.frequency.value = freq;
        if (idx === 0) {
          filter.type = 'lowshelf';
          filter.Q.value = 0.707;
        } else if (idx === 4) {
          filter.type = 'highshelf';
          filter.Q.value = 0.707;
        } else {
          filter.type = 'peaking';
          filter.Q.value = 1.0;
        }
        filter.gain.value = this.eqGains[idx] || 0;
        return filter;
      });

      // 6. Bass Boost Sub-Filter (100Hz Lowshelf, Q 0.707)
      this.bassFilter = this.audioCtx.createBiquadFilter();
      this.bassFilter.type = 'lowshelf';
      this.bassFilter.frequency.value = 100;
      this.bassFilter.Q.value = 0.707;
      this.bassFilter.gain.value = (this.bassStrength / 100.0) * 10.0;

      // 7. 3D Spatial Virtualizer (Mid-Side Matrix)
      // Mid  = 0.5 * (L + R)
      // Side = 0.5 * (L - R)
      // L_out = Mid + W * Side
      // R_out = Mid - W * Side
      this.spatialSplitter = this.audioCtx.createChannelSplitter(2);
      try {
        this.spatialSplitter.channelCount = 2;
        this.spatialSplitter.channelCountMode = 'explicit';
        this.spatialSplitter.channelInterpretation = 'speakers';
      } catch (_) {
        // According to W3C Web Audio spec, ChannelSplitter channelInterpretation is fixed to 'discrete'
      }
      this.spatialMerger = this.audioCtx.createChannelMerger(2);
      try {
        this.spatialMerger.channelInterpretation = 'speakers';
      } catch (_) {}

      this.midGainL = this.audioCtx.createGain();
      this.midGainL.gain.value = 0.5;
      this.midGainR = this.audioCtx.createGain();
      this.midGainR.gain.value = 0.5;

      this.sideGainL = this.audioCtx.createGain();
      this.sideGainL.gain.value = 0.5;
      this.sideGainR = this.audioCtx.createGain();
      this.sideGainR.gain.value = -0.5;

      this.sideGain = this.audioCtx.createGain();
      this.sideGain.gain.value = 1.0 + 1.5 * (this.virtualizerStrength / 100.0);

      this.invSideGain = this.audioCtx.createGain();
      this.invSideGain.gain.value = -1.0;

      // 8. Loudness Normalization GainNode
      this.loudnessGain = this.audioCtx.createGain();
      this.loudnessGain.gain.value = 1.0;

      // 9. Studio Peak Limiter (DynamicsCompressor: threshold -1.0 dBFS, knee 0.0, ratio 20.0, attack 0.001s, release 0.050s)
      this.limiter = this.audioCtx.createDynamicsCompressor();
      this.limiter.threshold.value = -1.0;
      this.limiter.knee.value = 0.0;
      this.limiter.ratio.value = 20.0;
      this.limiter.attack.value = 0.001;
      this.limiter.release.value = 0.050;

      // 10. Master Volume GainNode
      this.masterGain = this.audioCtx.createGain();
      this.masterGain.gain.value = this._masterVolume !== undefined ? this._masterVolume : 1.0;

      // 11. AnalyserNode for Real-Time Visualizer
      this.analyser = this.audioCtx.createAnalyser();
      this.analyser.fftSize = 512;
      this.analyser.smoothingTimeConstant = 0.82;

      // 12. Connect Node Graph Pipeline:
      // Source -> EQ(0..4) -> BassFilter -> Mid/Side Spatial Matrix -> LoudnessGain -> Limiter -> MasterGain -> Analyser & Destination
      if (this.sourceNode) {
        let currentHead = this.sourceNode;
        for (const eq of this.eqFilters) {
          currentHead.connect(eq);
          currentHead = eq;
        }

        currentHead.connect(this.bassFilter);
        currentHead = this.bassFilter;

        // True Mid-Side Spatial Wiring
        currentHead.connect(this.spatialSplitter);

        // Mid = 0.5 * L + 0.5 * R
        this.spatialSplitter.connect(this.midGainL, 0);
        this.spatialSplitter.connect(this.midGainR, 1);
        this.midGainL.connect(this.spatialMerger, 0, 0); // Mid -> L_out
        this.midGainL.connect(this.spatialMerger, 0, 1); // Mid -> R_out
        this.midGainR.connect(this.spatialMerger, 0, 0); // Mid -> L_out
        this.midGainR.connect(this.spatialMerger, 0, 1); // Mid -> R_out

        // Side = 0.5 * L - 0.5 * R
        this.spatialSplitter.connect(this.sideGainL, 0);
        this.spatialSplitter.connect(this.sideGainR, 1);
        this.sideGainL.connect(this.sideGain);
        this.sideGainR.connect(this.sideGain);

        // Decoded Side -> +W to Left, -W to Right
        this.sideGain.connect(this.spatialMerger, 0, 0); // +W * Side -> L_out
        this.sideGain.connect(this.invSideGain);
        this.invSideGain.connect(this.spatialMerger, 0, 1); // -W * Side -> R_out

        this.spatialMerger.connect(this.loudnessGain);

        // Parallel Reverb Send Branch for Slowed + Reverb preset (non-intrusive to dry path)
        try {
          if (typeof this.audioCtx.createGain === 'function') {
            this.reverbWetGain = this.audioCtx.createGain();
            this.reverbWetGain.gain.value = this.reverbEnabled ? 0.35 : 0.0;
            if (typeof this.audioCtx.createConvolver === 'function' && typeof this.audioCtx.createBuffer === 'function') {
              this.reverbConvolver = this.audioCtx.createConvolver();
              this.reverbConvolver.buffer = this._buildReverbImpulseBuffer();
              this.spatialMerger.connect(this.reverbConvolver);
              this.reverbConvolver.connect(this.reverbWetGain);
              this.reverbWetGain.connect(this.loudnessGain);
            }
          }
        } catch (_) {}

        this.loudnessGain.connect(this.limiter);
        this.limiter.connect(this.masterGain);
        this.limiter.connect(this.analyser); // Pre-Fader: visualizer receives peak-normalized signal regardless of master fader

        this.masterGain.connect(this.audioCtx.destination);
      }

      this._applyCurrentModifierPreset();

      return this;
    }

    /**
     * Initializes YouTube IFrame Player API for instant, bot-immune web playback.
     * Implements Accorgimenti 1 & 3: preloaded warm player and strict playerVars.
     */
    initYouTubePlayer() {
      if (typeof window === 'undefined') return;

      const setupPlayer = () => {
        if (this.ytPlayer || !window.YT || !window.YT.Player) return;
        try {
          const container = document.getElementById('yt-player-container');
          if (!container) return;

          const player = new window.YT.Player('yt-player-container', {
            width: '200',
            height: '200',
            playerVars: {
              autoplay: 1,
              controls: 0,
              disablekb: 1,
              fs: 0,
              rel: 0,
              iv_load_policy: 3,
              modestbranding: 1,
              playsinline: 1,
              origin: window.location.origin
            },
            events: {
              onReady: (event) => {
                this.ytPlayerReady = true;
                if (!this.ytPlayer && event && event.target) {
                  this.ytPlayer = event.target;
                }
                const ytInstance = this.ytPlayer || (event && event.target);
                if (ytInstance && ytInstance.setVolume) {
                  ytInstance.setVolume(Math.round((this._ytVolume !== undefined ? this._ytVolume : 1.0) * 100));
                }
                if (this._ytTargetVideoId) {
                  const vid = this._ytTargetVideoId;
                  const startSec = this._ytTargetStartSeconds || 0;
                  this._ytTargetVideoId = null;
                  this._ytTargetStartSeconds = 0;
                  this.playYouTubeTrack(vid, startSec);
                }
              },
              onStateChange: (event) => {
                this._handleYouTubeStateChange(event.data);
              },
              onError: (event) => {
                if (this.activeEngine !== 'youtube') return;
                const errCode = event && event.data;
                console.warn('[SonoraAudio] YouTube Player Event Error:', errCode, event);
                // 101, 150: Video owner does not allow embedding
                // 100: Video removed or private
                // 2, 5: Invalid request / HTML5 player error
                const previewUrl = this.currentTrack && this.currentTrack.preview;
                const previewFailed = previewUrl && (this._failedPreviews?.has(previewUrl) || this.currentTrack?._previewFailed);
                if (previewUrl && !previewFailed) {
                  console.info('[SonoraAudio] YouTube playback restricted (error ' + errCode + '), falling back to preview stream...');
                  this.activeEngine = 'html5';
                  if (this.audioElement) {
                    this.audioElement.src = previewUrl;
                    this.audioElement.play().catch((playErr) => console.warn('Preview playback error:', playErr));
                  }
                  return;
                }
                this.setBuffering(false);
                if (this.onError) this.onError(event);
              }
            }
          });
          if (!this.ytPlayer) {
            this.ytPlayer = player;
          }
          if (this.ytPlayerReady && this._ytTargetVideoId) {
            const vid = this._ytTargetVideoId;
            const startSec = this._ytTargetStartSeconds || 0;
            this._ytTargetVideoId = null;
            this._ytTargetStartSeconds = 0;
            this.playYouTubeTrack(vid, startSec);
          }
        } catch (e) {
          console.warn('YouTube IFrame player initialization warning:', e);
        }
      };

      if (window.YT && window.YT.Player) {
        setupPlayer();
      } else {
        const prev = window.onYouTubeIframeAPIReady;
        window.onYouTubeIframeAPIReady = () => {
          if (typeof prev === 'function') {
            try { prev(); } catch (_) {}
          }
          setupPlayer();
        };

        if (typeof document !== 'undefined' && !document.querySelector('script[src*="youtube.com/iframe_api"]')) {
          try {
            const tag = document.createElement('script');
            tag.src = 'https://www.youtube.com/iframe_api';
            tag.async = true;
            (document.head || document.body || document.documentElement).appendChild(tag);
          } catch (_) {}
        }

        // Safety fallback: poll for window.YT.Player in case onYouTubeIframeAPIReady already fired
        let pollCount = 0;
        const pollInterval = setInterval(() => {
          pollCount++;
          if (window.YT && window.YT.Player) {
            clearInterval(pollInterval);
            setupPlayer();
          } else if (pollCount > 40) {
            clearInterval(pollInterval);
          }
        }, 100);
      }
    }

    _handleYouTubeStateChange(state) {
      if (this.activeEngine !== 'youtube') return;
      if (typeof window === 'undefined' || !window.YT) return;
      const YTState = window.YT.PlayerState;
      if (!YTState) return;

      if (state === YTState.PLAYING) {
        this.setBuffering(false);
        this.startVisualizer();
        this.setMediaSessionPlaybackState('playing');
        if (this.onPlayStateChange) this.onPlayStateChange(true);
        this._startYtTimePolling();
        if (this.currentTrack) {
          this.updateMediaSessionMetadata(this.currentTrack);
          this.updateMediaSessionPosition();
        }
      } else if (state === YTState.PAUSED) {
        this.setBuffering(false);
        this.stopVisualizer();
        this.setMediaSessionPlaybackState('paused');
        if (this.onPlayStateChange) this.onPlayStateChange(false);
        this._stopYtTimePolling();
      } else if (state === YTState.ENDED) {
        this.setBuffering(false);
        this.stopVisualizer();
        this._stopYtTimePolling();
        this.setMediaSessionPlaybackState('none');
        if (this.onPlayStateChange) this.onPlayStateChange(false);
        if (this.onTrackEnded) this.onTrackEnded(this.currentTrack);
      } else if (state === YTState.BUFFERING) {
        this.setBuffering(true);
      }
    }

    _startYtTimePolling() {
      this._stopYtTimePolling();
      this.ytTimeUpdateInterval = setInterval(() => {
        if (this.activeEngine !== 'youtube' || !this.ytPlayer || !this.ytPlayer.getCurrentTime) return;
        try {
          const cur = this.ytPlayer.getCurrentTime() || 0;
          const dur = this.ytPlayer.getDuration() || (this.currentTrack ? (this.currentTrack.durationSeconds || this.currentTrack.duration) : 0) || 0;
          if (this.onTimeUpdate) {
            this.onTimeUpdate(cur, dur);
          }
          this.updateMediaSessionPosition(cur, dur);
        } catch (e) {}
      }, 50);
    }

    _stopYtTimePolling() {
      if (this.ytTimeUpdateInterval) {
        clearInterval(this.ytTimeUpdateInterval);
        this.ytTimeUpdateInterval = null;
      }
    }

    playYouTubeTrack(videoId, startSeconds = 0) {
      if (!videoId) return;
      this.setBuffering(true);
      if (!this.ytPlayer || !this.ytPlayerReady || !this.ytPlayer.loadVideoById) {
        this._ytTargetVideoId = videoId;
        this._ytTargetStartSeconds = startSeconds;
        this.initYouTubePlayer();

        // Safety timeout: if player doesn't become ready in 3.5s, fall back to preview
        setTimeout(() => {
          if (this._ytTargetVideoId === videoId && (!this.ytPlayer || !this.ytPlayerReady)) {
            console.warn('[SonoraAudio] YouTube player failed to initialize in 3.5s, checking preview fallback...');
            const previewUrl = this.currentTrack && this.currentTrack.preview;
            const previewFailed = previewUrl && (this._failedPreviews?.has(previewUrl) || this.currentTrack?._previewFailed);
            if (previewUrl && !previewFailed && this.audioElement) {
              this.activeEngine = 'html5';
              this.audioElement.crossOrigin = 'anonymous';
              this.audioElement.src = previewUrl;
              this.audioElement.play().catch(() => {});
            } else {
              this.setBuffering(false);
            }
          }
        }, 3500);
        return;
      }

      try {
        if (typeof this.ytPlayer.loadVideoById === 'function') {
          try {
            this.ytPlayer.loadVideoById(videoId, startSeconds);
          } catch (_) {
            this.ytPlayer.loadVideoById({ videoId: videoId, startSeconds: startSeconds });
          }
        }
        if (this.ytPlayer.unMute) {
          this.ytPlayer.unMute();
        }
        if (this.ytPlayer.setVolume) {
          this.ytPlayer.setVolume(Math.round((this._ytVolume !== undefined ? this._ytVolume : 1.0) * 100));
        }
        if (this.ytPlayer.playVideo) {
          this.ytPlayer.playVideo();
        }
      } catch (err) {
        console.warn('YouTube playVideo error:', err);
      }
    }

    /**
     * Unlocks the AudioContext if suspended by the browser autoplay policy.
     */
    async unlockAudioContext() {
      if (this.audioCtx && this.audioCtx.state === 'suspended') {
        try {
          await this.audioCtx.resume();
        } catch (e) {
          // Autoplay policy rejection or closed context
        }
      }
    }

    /**
     * Sets EQ band gain in decibels with smooth 15ms slew rate (prevents zipper noise).
     * @param {number} bandIndex Band index [0..4]
     * @param {number} gainDb Gain in dB [-12..+12]
     */
    setEqGain(bandIndex, gainDb) {
      if (bandIndex < 0 || bandIndex >= this.eqFrequencies.length) return;
      const numGain = (gainDb !== null && gainDb !== undefined && !isNaN(gainDb)) ? Number(gainDb) : 0;
      const clampedGain = Math.max(-12, Math.min(12, numGain));
      this.eqGains[bandIndex] = clampedGain;

      const filter = this.eqFilters && this.eqFilters[bandIndex];
      if (filter && this.audioCtx) {
        filter.gain.setTargetAtTime(clampedGain, this.audioCtx.currentTime, 0.015);
      }
      this.currentPreset = 'Custom';
      this._persistEqSettings();
    }

    /**
     * Applies a hardware EQ preset with 15ms slew rate.
     * @param {string} presetName One of the 11 preset names
     */
    setEqPreset(presetName) {
      if (presetName === 'Custom') {
        this.currentPreset = 'Custom';
        this._persistEqSettings();
        return;
      }
      const preset = (presetName && this.PRESETS[presetName]) || this.PRESETS['Flat'];
      this.currentPreset = (presetName && presetName in this.PRESETS) ? presetName : 'Flat';

      for (let i = 0; i < 5; i++) {
        const gain = preset.gains[i];
        this.eqGains[i] = gain;
        if (this.eqFilters[i] && this.audioCtx) {
          this.eqFilters[i].gain.setTargetAtTime(gain, this.audioCtx.currentTime, 0.015);
        }
      }
      this.setBassBoost(preset.bass);
      this.setSpatialVirtualizer(preset.virt);
      this._persistEqSettings();
    }

    /**
     * Sets Bass Boost effect strength (0 - 100%) with 15ms slew rate.
     * Maps linearly to 0.0 dB - +10.0 dB on 100Hz Lowshelf.
     * @param {number} strengthPercent
     */
    setBassBoost(strengthPercent) {
      const num = (strengthPercent !== null && strengthPercent !== undefined && !isNaN(strengthPercent)) ? Number(strengthPercent) : 0;
      const clamped = Math.max(0, Math.min(100, num));
      this.bassStrength = clamped;
      const gainDb = (clamped / 100.0) * 10.0;

      if (this.bassFilter && this.audioCtx) {
        this.bassFilter.gain.setTargetAtTime(gainDb, this.audioCtx.currentTime, 0.015);
      }
      this._persistEqSettings();
    }

    /**
     * Sets 3D Spatial Virtualizer strength (0 - 100%) with 15ms slew rate.
     * Multiplies side channel gain from 1.0 (neutral) to 2.5 (wide surround).
     * @param {number} strengthPercent
     */
    setSpatialVirtualizer(strengthPercent) {
      const num = (strengthPercent !== null && strengthPercent !== undefined && !isNaN(strengthPercent)) ? Number(strengthPercent) : 0;
      const clamped = Math.max(0, Math.min(100, num));
      this.virtualizerStrength = clamped;
      const sideMultiplier = 1.0 + 1.5 * (clamped / 100.0);

      if (this.sideGain && this.audioCtx) {
        this.sideGain.gain.setTargetAtTime(sideMultiplier, this.audioCtx.currentTime, 0.015);
      }
      this._persistEqSettings();
    }

    /**
     * Resets hardware EQ, Bass Boost, and Spatial Virtualizer to neutral flat (0 dB).
     * Uses 15ms ramp to prevent audio zipper noise or clipping.
     */
    resetToFlat() {
      this.currentPreset = 'Flat';
      for (let i = 0; i < 5; i++) {
        this.eqGains[i] = 0;
        if (this.eqFilters[i] && this.audioCtx) {
          this.eqFilters[i].gain.setTargetAtTime(0, this.audioCtx.currentTime, 0.015);
        }
      }
      this.setBassBoost(0);
      this.setSpatialVirtualizer(0);
      this.setModifierPreset('original');
      this._persistEqSettings();
    }

    /**
     * Applies an Audio Modifier Preset ('original', 'sped_up', 'slowed_reverb')
     * matching Android ModifierPreset.kt (speed + proportional pitch shift + atmospheric reverb).
     * @param {'original'|'sped_up'|'slowed_reverb'} presetId
     */
    setModifierPreset(presetId) {
      const normalized = String(presetId || 'original').toLowerCase();
      const preset = this.MODIFIER_PRESETS[normalized] || this.MODIFIER_PRESETS['original'];
      this.modifierPreset = preset.id;
      this.playbackSpeed = preset.speed;
      this.playbackPitch = preset.pitch;
      this.reverbEnabled = Boolean(preset.reverbEnabled);
      this._applyCurrentModifierPreset();
      this._persistEqSettings();
      return preset;
    }

    _applyCurrentModifierPreset() {
      const speed = this.playbackSpeed || 1.0;
      const pitch = this.playbackPitch || 1.0;
      const preservePitch = (speed === 1.0 && pitch === 1.0);

      if (this.audioElement) {
        try {
          this.audioElement.preservesPitch = preservePitch;
          this.audioElement.mozPreservesPitch = preservePitch;
          this.audioElement.webkitPreservesPitch = preservePitch;
          this.audioElement.defaultPlaybackRate = speed;
          this.audioElement.playbackRate = speed;
        } catch (_) {}
      }

      if (this.ytPlayer && typeof this.ytPlayer.setPlaybackRate === 'function') {
        try {
          // YouTube IFrame API supports离散 playback rates (0.75, 1.0, 1.25, 1.5, etc.)
          const ytRate = speed < 1.0 ? 0.75 : speed;
          this.ytPlayer.setPlaybackRate(ytRate);
        } catch (_) {}
      }

      if (this.reverbWetGain && this.audioCtx) {
        const targetWet = this.reverbEnabled ? 0.35 : 0.0;
        try {
          this.reverbWetGain.gain.value = targetWet;
          if (typeof this.reverbWetGain.gain.setTargetAtTime === 'function') {
            this.reverbWetGain.gain.setTargetAtTime(targetWet, this.audioCtx.currentTime || 0, 0.020);
          }
        } catch (_) {
          this.reverbWetGain.gain.value = targetWet;
        }
      }
    }

    _buildReverbImpulseBuffer() {
      if (!this.audioCtx || typeof this.audioCtx.createBuffer !== 'function') return null;
      const sampleRate = this.audioCtx.sampleRate || 44100;
      const durationSeconds = 2.2;
      const length = Math.floor(sampleRate * durationSeconds);
      const impulse = this.audioCtx.createBuffer(2, length, sampleRate);
      const decay = 2.8;
      for (let ch = 0; ch < 2; ch++) {
        const channelData = typeof impulse.getChannelData === 'function' ? impulse.getChannelData(ch) : null;
        if (!channelData) continue;
        for (let i = 0; i < length; i++) {
          const env = Math.pow(1 - i / length, decay);
          channelData[i] = ((Math.random() * 2) - 1) * env * 0.45;
        }
      }
      return impulse;
    }

    _loadPersistedEqSettings() {
      try {
        if (typeof localStorage !== 'undefined') {
          const raw = localStorage.getItem('sonora_eq_settings');
          if (raw) {
            const data = JSON.parse(raw);
            if (Array.isArray(data.gains) && data.gains.length === 5) {
              this.eqGains = data.gains.map((g) => Math.max(-12, Math.min(12, Number(g) || 0)));
            }
            if (typeof data.bass === 'number') {
              this.bassStrength = Math.max(0, Math.min(100, data.bass));
            }
            if (typeof data.virt === 'number') {
              this.virtualizerStrength = Math.max(0, Math.min(100, data.virt));
            }
            if (typeof data.preset === 'string' && (data.preset in this.PRESETS || data.preset === 'Custom')) {
              this.currentPreset = data.preset;
            }
            if (typeof data.modifierPreset === 'string' && data.modifierPreset in this.MODIFIER_PRESETS) {
              const mod = this.MODIFIER_PRESETS[data.modifierPreset];
              this.modifierPreset = mod.id;
              this.playbackSpeed = mod.speed;
              this.playbackPitch = mod.pitch;
              this.reverbEnabled = Boolean(mod.reverbEnabled);
            }
          }
        }
      } catch (_) {}
    }

    _persistEqSettings() {
      try {
        if (typeof localStorage !== 'undefined') {
          const data = {
            gains: this.eqGains,
            bass: this.bassStrength,
            virt: this.virtualizerStrength,
            preset: this.currentPreset,
            modifierPreset: this.modifierPreset || 'original'
          };
          localStorage.setItem('sonora_eq_settings', JSON.stringify(data));
        }
      } catch (_) {}
    }

    /**
     * Sets crossfade duration between 1s and 12s.
     * @param {number} seconds
     */
    setCrossfadeDuration(seconds) {
      const val = (seconds !== null && seconds !== undefined && !isNaN(seconds)) ? Number(seconds) : 4;
      this.crossfadeDuration = Math.max(1, Math.min(12, val));
    }

    /**
     * Computes equal-power crossfade gains preserving constant energy:
     *   Vout^2 + Vin^2 === 1.0
     * @param {number} progress Normalized progress [0..1]
     */
    calculateCrossfadeGains(progress) {
      const p = Math.max(0, Math.min(1, progress));
      const vOut = Math.cos((Math.PI / 2) * p);
      const vIn = Math.sin((Math.PI / 2) * p);
      return { vOut, vIn, energy: vOut * vOut + vIn * vIn };
    }

    /**
     * Computes ITU-R BS.1770 / AES TD1008 loudness gain with true-peak protection:
     *   Target = -16.0 LUFS, Ceiling = -1.0 dBTP
     *   DeltaG = min(Target - Source, Ceiling - TruePeak)
     *   Clamped to [-12.0, +12.0] dB
     * @param {number} measuredLufs Measured track loudness
     * @param {number} truePeakDbTp Measured track true peak
     * @param {string} [mode='TRACK'] Normalization mode
     */
    computeLoudnessGain(measuredLufs, truePeakDbTp, mode = 'TRACK') {
      const hasLufs = measuredLufs !== null && measuredLufs !== undefined && !isNaN(measuredLufs);
      const hasPeak = truePeakDbTp !== null && truePeakDbTp !== undefined && !isNaN(truePeakDbTp);

      // Nessuna misura disponibile -> UNITY GAIN (nessuna attenuazione costante).
      // Solo se almeno un valore reale è presente si applica la normalizzazione.
      if (!hasLufs && !hasPeak) {
        return { deltaG: 0, linearGain: 1.0 };
      }

      const targetLUFS = -16.0;
      const sourceLUFS = hasLufs ? Number(measuredLufs) : -14.0;
      const effectivePeak = hasPeak ? Number(truePeakDbTp) : -0.5;

      const deltaG_raw = targetLUFS - sourceLUFS;
      const deltaG_max = -1.0 - effectivePeak;
      const deltaG = Math.max(-12.0, Math.min(12.0, Math.min(deltaG_raw, deltaG_max)));
      const linearGain = Math.pow(10, deltaG / 20.0);

      return { deltaG, linearGain };
    }

    /**
     * Applies loudness normalization to the loudness GainNode.
     */
    applyLoudnessNormalization(measuredLufs, truePeakDbTp, mode = 'TRACK') {
      const { linearGain } = this.computeLoudnessGain(measuredLufs, truePeakDbTp, mode);
      if (this.loudnessGain && this.audioCtx) {
        this.loudnessGain.gain.setTargetAtTime(linearGain, this.audioCtx.currentTime, 0.020);
      }
      return linearGain;
    }

    /**
     * Riporta il gain di normalizzazione a unity (1.0). Usato quando non esistono
     * misure LUFS/True-Peak, per non trascinare il gain del brano precedente.
     */
    resetLoudnessToUnity() {
      if (this.loudnessGain && this.audioCtx) {
        this.loudnessGain.gain.setTargetAtTime(1.0, this.audioCtx.currentTime, 0.020);
      }
      return 1.0;
    }

    /**
     * Sets master volume with range clamping [0, 1].
     */
    setMasterVolume(volume) {
      const clamped = Math.max(0, Math.min(1, Number(volume) || 0));
      this._masterVolume = clamped;
      this._ytVolume = clamped;
      if (this.ytPlayer && this.ytPlayer.setVolume) {
        try {
          this.ytPlayer.setVolume(Math.round(clamped * 100));
          if (clamped === 0 && typeof this.ytPlayer.mute === 'function') {
            this.ytPlayer.mute();
          } else if (clamped > 0 && typeof this.ytPlayer.unMute === 'function') {
            this.ytPlayer.unMute();
          }
        } catch (_) {}
      }
      if (this.masterGain && this.audioCtx) {
        this.masterGain.gain.setTargetAtTime(clamped, this.audioCtx.currentTime, 0.015);
        if (this.audioElement) {
          // Disaccoppiamento volume: audioElement resta fisso a 1.0 per eliminare il doppio squaring (BUG-03)
          this.audioElement.volume = 1.0;
        }
      } else if (this.audioElement) {
        // Fallback headless o assenza Web Audio AudioContext
        this.audioElement.volume = clamped;
      }
    }

    /**
     * Master volume level across HTML5 and YouTube engines.
     * @returns {number} Clamped volume [0, 1]
     */
    get masterVolume() {
      return this._masterVolume !== undefined ? this._masterVolume : (this._ytVolume !== undefined ? this._ytVolume : 1.0);
    }

    get volume() {
      return this.masterVolume;
    }

    set volume(val) {
      this.setMasterVolume(val);
    }

    /**
     * Checks whether a sleep timer is currently running or armed for end-of-track.
     * @returns {boolean}
     */
    isSleepTimerActive() {
      return !!(this._sleepTimerInterval || this._sleepTimerEndOfTrack);
    }

    /**
     * Sets a sleep timer to pause playback after a specified duration (minutes)
     * or at the end of the current track, applying a linear 4-second fade-out.
     * @param {number} minutes Minutes until pause (e.g. 5, 10, 15, 30, 45, 60)
     * @param {boolean} [endOfTrack=false] True if timer should pause when track finishes
     */
    setSleepTimer(minutes, endOfTrack = false) {
      if (this._sleepTimerInterval) {
        clearInterval(this._sleepTimerInterval);
        this._sleepTimerInterval = null;
      }
      this._sleepTimerRemainingMs = null;
      this._sleepTimerEndOfTrack = !!endOfTrack;
      this._sleepTimerMinutes = minutes;
      this._sleepTimerBaseVolume = this._masterVolume !== undefined ? this._masterVolume : (this._ytVolume !== undefined ? this._ytVolume : 1.0);

      if (endOfTrack) {
        console.info('[AudioEngine] Sleep Timer attivato: alla fine del brano');
        if (this.onSleepTimerTick) {
          this.onSleepTimerTick({ active: true, endOfTrack: true, remainingMs: 0 });
        }
        return;
      }

      if (!minutes || minutes <= 0) {
        console.info('[AudioEngine] Sleep Timer disattivato');
        if (this.onSleepTimerTick) {
          this.onSleepTimerTick({ active: false, endOfTrack: false, remainingMs: 0 });
        }
        return;
      }

      const targetEndTime = Date.now() + (minutes * 60 * 1000);
      console.info(`[AudioEngine] Sleep Timer attivato: ${minutes} minuti`);
      if (this.onSleepTimerTick) {
        this.onSleepTimerTick({ active: true, endOfTrack: false, remainingMs: minutes * 60 * 1000 });
      }

      this._sleepTimerInterval = setInterval(() => {
        const remainingMs = targetEndTime - Date.now();
        this._sleepTimerRemainingMs = remainingMs;

        if (this.onSleepTimerTick) {
          this.onSleepTimerTick({ active: true, endOfTrack: false, remainingMs: Math.max(0, remainingMs) });
        }

        // Dissolvenza lineare negli ultimi 4 secondi (4000ms)
        if (remainingMs <= 4000 && remainingMs > 0) {
          const factor = Math.max(0, remainingMs / 4000);
          this.setMasterVolume(this._sleepTimerBaseVolume * factor);
        } else if (remainingMs <= 0) {
          clearInterval(this._sleepTimerInterval);
          this._sleepTimerInterval = null;
          this.pause();
          this.setMasterVolume(this._sleepTimerBaseVolume);
          this._sleepTimerRemainingMs = null;
          if (this.onSleepTimerTick) {
            this.onSleepTimerTick({ active: false, endOfTrack: false, remainingMs: 0 });
          }
          console.info('[AudioEngine] Sleep Timer scaduto: riproduzione arrestata');
        }
      }, 500);
    }

    cancelSleepTimer() {
      this.setSleepTimer(0);
    }

    /**
     * Seeks to a position in seconds across the active engine.
     */
    seek(seconds) {
      const numSec = (seconds !== null && seconds !== undefined && !isNaN(seconds)) ? Number(seconds) : 0;
      if (this.activeEngine === 'youtube') {
        const dur = (this.ytPlayer && this.ytPlayer.getDuration ? this.ytPlayer.getDuration() : 0) || (this.currentTrack ? (this.currentTrack.durationSeconds || this.currentTrack.duration) : 0) || 0;
        const target = dur > 0 ? Math.max(0, Math.min(numSec, dur)) : Math.max(0, numSec);
        if (this.ytPlayer && this.ytPlayer.seekTo) {
          try {
            this.ytPlayer.seekTo(target, true);
          } catch (_) {}
        }
        this.updateMediaSessionPosition(target, dur);
        if (typeof this.onSeek === 'function') {
          try { this.onSeek(target); } catch (_) {}
        }
        return;
      }

      if (!this.audioElement) return;
      const rawDur = (this.audioElement.duration && !isNaN(this.audioElement.duration) && isFinite(this.audioElement.duration) && this.audioElement.duration > 0)
        ? this.audioElement.duration
        : (this.currentTrack ? (Number(this.currentTrack.durationSeconds || this.currentTrack.duration) || 0) : 0);
      const target = rawDur > 0 ? Math.max(0, Math.min(numSec, rawDur)) : Math.max(0, numSec);

      this._clearSeekTimeout();
      this._pendingSeekTarget = target;
      this.audioElement.currentTime = target;
      if (this.audioElement.readyState < 1 && target > 0 && typeof this.audioElement.addEventListener === 'function') {
        const onMeta = () => {
          try { this.audioElement.currentTime = target; } catch (_) {}
        };
        this.audioElement.addEventListener('loadedmetadata', onMeta, { once: true });
      }
      if (typeof this.audioElement.seek === 'function') {
        this.audioElement.seek(target);
      }
      // Timeout difensivo per stalli o risposte 416 non notificate direttamente
      this._seekTimeoutTimer = setTimeout(() => {
        this._seekTimeoutTimer = null;
        if (this.activeEngine === 'html5' && this._pendingSeekTarget !== null) {
          console.warn('[AudioEngine] Seek timeout su HTML5: failover automatico su YouTube.');
          this._handleHtml5Fallback();
        }
      }, 4000);
      if (this._seekTimeoutTimer && typeof this._seekTimeoutTimer.unref === 'function') {
        this._seekTimeoutTimer.unref();
      }
      this.updateMediaSessionPosition(target, rawDur);
      if (typeof this.onSeek === 'function') {
        try { this.onSeek(target); } catch (_) {}
      }
    }

    /**
     * Plays a track across HTML5 Audio (primary for full streams with Web Audio DSP)
     * or YouTube IFrame (fallback when full stream is unavailable, preview fallback failover).
     * @param {Object} track Track domain object
     * @param {string} [streamUrl] Optional audio URL
     * @param {Object} [metadata] Metadata
     * @param {string} [videoId] YouTube 11-char video ID
     */
    async playTrack(track, streamUrl, metadata = {}, videoId = null) {
      this._clearSeekTimeout();
      this._pendingSeekTarget = null;
      this.setBuffering(true);
      this.currentTrack = track;
      // Reset contatore tentativi di rinnovo HMAC su 403 e globale per ogni nuova traccia.
      this._hmac403RenewAttempts = 0;
      this._hmacRenewAttempts = 0;
      this._fallbackVideoId = videoId || (metadata && metadata.videoId) || (track && (track.videoId || track.yt_id)) || null;

      // Rilevamento preview a 30s e assegnazione sincrona immediata (Directive #1 / backward compatibility)
      let targetSrc = streamUrl || (track && track.streamUrl);
      const isDeezerPreview = targetSrc && (targetSrc.includes('dzcdn.net') || targetSrc.includes('preview'));
      let hasFullStream = targetSrc && !isDeezerPreview;

      if (hasFullStream && this.audioElement && this.audioElement.src !== targetSrc) {
        this.audioElement.src = targetSrc;
      }

      // Controllo Offline-First: verifica se il brano è presente nella cache locale IndexedDB (solo con DB inizializzato)
      let isOfflineCached = false;
      const trackId = track && (track.id || track.trackId);
      const dbInstance = this.db || (typeof db !== 'undefined' ? db : (typeof globalThis !== 'undefined' ? globalThis.db : null));
      if (trackId && dbInstance && dbInstance.db) {
        try {
          if (typeof dbInstance.getCachedAudioBlob === 'function') {
            const cachedBlob = await dbInstance.getCachedAudioBlob(trackId);
            if (cachedBlob && cachedBlob.size > 0) {
              let offlineUrl = null;
              if (typeof dbInstance.getPlaybackUrl === 'function') {
                offlineUrl = await dbInstance.getPlaybackUrl(trackId);
              } else if (typeof URL !== 'undefined' && URL.createObjectURL) {
                offlineUrl = URL.createObjectURL(cachedBlob);
              }
              if (offlineUrl) {
                targetSrc = offlineUrl;
                hasFullStream = true;
                isOfflineCached = true;
                this.isOfflineCached = true;
                if (this.audioElement && this.audioElement.src !== targetSrc) {
                  this.audioElement.src = targetSrc;
                }
              }
            }
          }
        } catch (e) {
          console.warn('[AudioEngine] Controllo offline cache fallback:', e);
        }
      }
      if (!isOfflineCached) {
        this.isOfflineCached = false;
      }

      // Priorità 1: Stream Diretto Completo via HTML5 + Web Audio DSP
      if (hasFullStream) {
        this.activeEngine = 'html5';
        if (this.ytPlayer && typeof this.ytPlayer.pauseVideo === 'function') {
          try { this.ytPlayer.pauseVideo(); } catch (_) {}
          this._stopYtTimePolling();
        }

        if (this.audioElement) {
          if (targetSrc && targetSrc.startsWith('blob:')) {
            if (typeof this.audioElement.removeAttribute === 'function') {
              this.audioElement.removeAttribute('crossorigin');
            }
          } else {
            this.audioElement.crossOrigin = 'anonymous';
          }
          if (this.audioElement.src !== targetSrc) {
            this.audioElement.src = targetSrc;
            if (typeof this.audioElement.load === 'function') {
              this.audioElement.load();
            }
          }

          // Loudness normalization: applica se c'è almeno una misura reale, altrimenti RESET a unity.
          if (metadata && (metadata.loudness_lufs != null || metadata.true_peak_dbtp != null)) {
            this.applyLoudnessNormalization(metadata.loudness_lufs, metadata.true_peak_dbtp);
          } else {
            this.resetLoudnessToUnity();
          }

          this._applyCurrentModifierPreset();

          try {
            await this.audioElement.play();
            this.setBuffering(false);
          } catch (err) {
            this.setBuffering(false);
            console.warn('[AudioEngine] Riproduzione HTML5 bloccata/fallita:', err);
            if (this._fallbackVideoId && err && err.name !== 'NotAllowedError') {
              this._handleHtml5Fallback();
            } else {
              throw err;
            }
          }
        }
        this.updateMediaSessionMetadata(track);
        return;
      }

      // Priorità 2: Riproduzione YouTube IFrame se il flusso diretto non è disponibile o è solo preview Deezer a 30s
      if (this._fallbackVideoId) {
        this.activeEngine = 'youtube';
        if (this.audioElement) {
          this.audioElement.pause();
          if (typeof this.audioElement.removeAttribute === 'function') {
            this.audioElement.removeAttribute('src');
          } else {
            this.audioElement.src = '';
          }
        }
        this.updateMediaSessionMetadata(track);
        this.playYouTubeTrack(this._fallbackVideoId, 0);
        return;
      }

      // Fallback estremo su preview Deezer solo se nessun videoId esiste
      if (targetSrc && this.audioElement) {
        this.activeEngine = 'html5';
        if (this.ytPlayer && typeof this.ytPlayer.pauseVideo === 'function') {
          try { this.ytPlayer.pauseVideo(); } catch (_) {}
          this._stopYtTimePolling();
        }
        this.audioElement.crossOrigin = 'anonymous';
        this.audioElement.src = targetSrc;
        if (typeof this.audioElement.load === 'function') {
          this.audioElement.load();
        }
        this.updateMediaSessionMetadata(track);
        try {
          const playPromise = this.audioElement.play();
          if (playPromise !== undefined && typeof playPromise.catch === 'function') {
            playPromise.catch(() => {});
          }
        } catch (_) {}
      }
    }

    /**
     * Intercepts 401/HMAC expiry on HTML5 playback and renews Signed URL
     * via /api/stream before downgrading to YouTube IFrame. (BUG-07)
     * @returns {Promise<boolean>} True if stream was renewed and resumed
     */
    async _tryRenewHmacAndResume() {
      if (this._isRenewingHmac || !this.currentTrack || !this.currentTrack.id) {
        return false;
      }
      this._isRenewingHmac = true;
      try {
        console.info('[AudioEngine] Rilevato possibile errore HMAC/401. Tentativo rinnovo Signed URL per track:', this.currentTrack.id);
        const resumePos = this.audioElement ? (this.audioElement.currentTime || 0) : 0;
        const api = this.api || (typeof window !== 'undefined' && window.sonoraApp && window.sonoraApp.api) || (global.sonoraApp && global.sonoraApp.api) || (global.api);

        let newStreamUrl = null;
        let metadata = null;
        if (api && typeof api.getStream === 'function') {
          const streamData = await api.getStream(
            this.currentTrack.id,
            this.currentTrack.title,
            this.currentTrack.artist,
            this.currentTrack.durationSeconds || this.currentTrack.duration || 0
          );
          if (streamData && streamData.streamUrl) {
            newStreamUrl = streamData.streamUrl;
            metadata = streamData;
          }
        } else {
          const baseUrl = (api && api.baseUrl) || '';
          const params = new URLSearchParams({
            id: this.currentTrack.id,
            title: this.currentTrack.title || '',
            artist: this.currentTrack.artist || '',
            duration: String(this.currentTrack.durationSeconds || this.currentTrack.duration || 0)
          });
          const res = await fetch(`${baseUrl}/api/stream?${params.toString()}`);
          if (res.ok) {
            const data = await res.json();
            if (data && data.streamUrl) {
              newStreamUrl = data.streamUrl;
              metadata = data;
            }
          }
        }

        if (newStreamUrl && this.audioElement) {
          console.info('[AudioEngine] Signed URL HMAC rinnovata con successo. Ripristino stream da', resumePos, 'secondi');
          this.currentTrack.streamUrl = newStreamUrl;
          this.audioElement.crossOrigin = 'anonymous';
          this.audioElement.src = newStreamUrl;
          if (typeof this.audioElement.load === 'function') {
            this.audioElement.load();
          }
          if (metadata && (metadata.loudness_lufs != null || metadata.true_peak_dbtp != null)) {
            this.applyLoudnessNormalization(metadata.loudness_lufs, metadata.true_peak_dbtp);
          } else {
            this.resetLoudnessToUnity();
          }
          if (resumePos > 0) {
            if (this.audioElement.readyState < 1 && typeof this.audioElement.addEventListener === 'function') {
              const onMeta = () => {
                try { this.audioElement.currentTime = resumePos; } catch (_) {}
              };
              this.audioElement.addEventListener('loadedmetadata', onMeta, { once: true });
            }
            try { this.audioElement.currentTime = resumePos; } catch (_) {}
          }
          await this.audioElement.play();
          return true;
        }
      } catch (renewErr) {
        console.warn('[AudioEngine] Rinnovo Signed URL fallito:', renewErr);
      } finally {
        this._isRenewingHmac = false;
      }
      return false;
    }

    /**
     * Rinnovo proattivo della Signed URL prima della scadenza TTL (300s).
     * Pianifica un rinnovo a 240s durante la riproduzione continua, così lo stream non
     * scade mai a metà ascolto/scrobble. Se la traccia è ferma il timer non viene armato.
     */
    _scheduleProactiveHmacRenewal() {
      this._clearProactiveHmacRenewal();
      if (!this.isPlaying || this.activeEngine !== 'html5') return;
      this._hmacRenewTimer = setTimeout(() => {
        this._hmacRenewTimer = null;
        if (this.isPlaying && this.activeEngine === 'html5' && this.currentTrack && this.currentTrack.id) {
          this._tryRenewHmacAndResume().catch(() => {});
        }
      }, 240000);
      // Non trattenere il process loop (Node/test) a causa del timer: in browser è no-op.
      if (this._hmacRenewTimer && typeof this._hmacRenewTimer.unref === 'function') {
        this._hmacRenewTimer.unref();
      }
    }

    _clearProactiveHmacRenewal() {
      if (this._hmacRenewTimer) {
        clearTimeout(this._hmacRenewTimer);
        this._hmacRenewTimer = null;
      }
    }

    _clearSeekTimeout() {
      if (this._seekTimeoutTimer) {
        clearTimeout(this._seekTimeoutTimer);
        this._seekTimeoutTimer = null;
      }
    }

    _handleHtml5Fallback() {
      this._clearSeekTimeout();
      const targetPos = (this._pendingSeekTarget !== null && this._pendingSeekTarget !== undefined)
        ? this._pendingSeekTarget
        : (this.audioElement ? (this.audioElement.currentTime || 0) : 0);
      this._pendingSeekTarget = null;

      if (!this._fallbackVideoId) {
        const previewUrl = this.currentTrack && this.currentTrack.preview;
        const previewFailed = previewUrl && (this._failedPreviews?.has(previewUrl) || this.currentTrack?._previewFailed);
        if (previewUrl && !previewFailed && this.audioElement && this.audioElement.src !== previewUrl) {
          console.warn('[AudioEngine] Failover su preview Deezer:', previewUrl);
          this.activeEngine = 'html5';
          this.audioElement.crossOrigin = 'anonymous';
          this.audioElement.src = previewUrl;
          if (typeof this.audioElement.load === 'function') this.audioElement.load();
          this.audioElement.play().catch(() => {});
          return true;
        }
        if (this.audioElement) {
          this.audioElement.pause();
          if (typeof this.audioElement.removeAttribute === 'function') {
            this.audioElement.removeAttribute('src');
          } else {
            this.audioElement.src = '';
          }
        }
        this.setBuffering(false);
        return false;
      }
      console.warn('[AudioEngine] Failover trasparente su YouTube IFrame:', this._fallbackVideoId);

      this.activeEngine = 'youtube';
      if (this.audioElement) {
        this.audioElement.pause();
        if (typeof this.audioElement.removeAttribute === 'function') {
          this.audioElement.removeAttribute('src');
        } else {
          this.audioElement.src = '';
        }
      }

      if (this.currentTrack) {
        this.updateMediaSessionMetadata(this.currentTrack);
      }
      this.playYouTubeTrack(this._fallbackVideoId, targetPos);
      return true;
    }

    /**
     * Pauses playback on the active engine.
     */
    pause() {
      this.setBuffering(false);
      this.stopVisualizer();
      this.setMediaSessionPlaybackState('paused');
      if (this.activeEngine === 'youtube') {
        if (this.ytPlayer && this.ytPlayer.pauseVideo) {
          try { this.ytPlayer.pauseVideo(); } catch (_) {}
        }
        this._stopYtTimePolling();
        if (this.onPlayStateChange) this.onPlayStateChange(false);
      } else if (this.audioElement) {
        this.audioElement.pause();
      }
    }

    /**
     * Resumes playback on the active engine.
     */
    resume() {
      this.startVisualizer();
      this.setMediaSessionPlaybackState('playing');
      if (this.activeEngine === 'youtube') {
        if (this.ytPlayer && this.ytPlayer.playVideo) {
          try { this.ytPlayer.playVideo(); } catch (_) {}
        }
        return Promise.resolve();
      }
      if (this.audioElement) {
        return this.audioElement.play();
      }
      return Promise.resolve();
    }

    /**
     * Stops playback and resets timeline to 0.
     */
    stop() {
      this.setBuffering(false);
      this.stopVisualizer();
      this.setMediaSessionPlaybackState('none');
      if (this.activeEngine === 'youtube') {
        if (this.ytPlayer && this.ytPlayer.stopVideo) {
          try { this.ytPlayer.stopVideo(); } catch (_) {}
        }
        this._stopYtTimePolling();
        if (this.onPlayStateChange) this.onPlayStateChange(false);
      } else if (this.audioElement && typeof this.audioElement.pause === 'function') {
        this.audioElement.pause();
        this.audioElement.currentTime = 0;
      }
    }

    get currentTime() {
      if (this.activeEngine === 'youtube' && this.ytPlayer && typeof this.ytPlayer.getCurrentTime === 'function') {
        return this.ytPlayer.getCurrentTime() || 0;
      }
      return this.audioElement ? (this.audioElement.currentTime || 0) : 0;
    }

    get duration() {
      let d = 0;
      if (this.activeEngine === 'youtube') {
        d = (this.ytPlayer && this.ytPlayer.getDuration) ? this.ytPlayer.getDuration() : 0;
      } else if (this.audioElement) {
        d = this.audioElement.duration || 0;
      }
      if (!d || isNaN(d) || d <= 0) {
        if (this.currentTrack) {
          d = Number(this.currentTrack.durationSeconds || this.currentTrack.duration || 0);
        }
      }
      return (!d || isNaN(d) || d < 0) ? 0 : d;
    }

    get isPlaying() {
      if (this.activeEngine === 'youtube') {
        const playingConst = (typeof window !== 'undefined' && window.YT && window.YT.PlayerState) ? window.YT.PlayerState.PLAYING : 1;
        return this.ytPlayer && this.ytPlayer.getPlayerState ? this.ytPlayer.getPlayerState() === playingConst : false;
      }
      return Boolean(this.audioElement && this.audioElement.paused === false);
    }

    /**
     * Formats seconds into human-readable m:ss or h:mm:ss string.
     */
    formatTime(seconds) {
      if (!seconds || isNaN(seconds) || seconds < 0) return '0:00';
      const m = Math.floor(seconds / 60);
      const s = Math.floor(seconds % 60);
      if (m >= 60) {
        const h = Math.floor(m / 60);
        const remM = m % 60;
        return `${h}:${remM < 10 ? '0' : ''}${remM}:${s < 10 ? '0' : ''}${s}`;
      }
      return `${m}:${s < 10 ? '0' : ''}${s}`;
    }

    // =========================================================================
    // MEDIASESSION API INTEGRATION
    // =========================================================================

    /**
     * Updates native MediaSession playbackState ('playing' | 'paused' | 'none').
     * Keeps OS lockscreen, notification controls, and car dashboards in sync.
     * @param {'playing'|'paused'|'none'} state
     */
    setMediaSessionPlaybackState(state) {
      if (typeof navigator === 'undefined' || !navigator.mediaSession) return;
      try {
        navigator.mediaSession.playbackState = state;
      } catch (_) {}
    }

    /**
     * Initializes MediaSession API handlers for lockscreen / system media controls.
     * @param {Object} handlers Object mapping action names to callbacks
     */
    setupMediaSession(handlers = {}) {
      if (typeof navigator === 'undefined' || !navigator.mediaSession) return;

      const actions = ['play', 'pause', 'previoustrack', 'nexttrack', 'seekto', 'seekforward', 'seekbackward', 'stop'];
      for (const action of actions) {
        try {
          if (handlers[action]) {
            navigator.mediaSession.setActionHandler(action, handlers[action]);
          } else if (action === 'seekto') {
            navigator.mediaSession.setActionHandler('seekto', (details) => {
              if (details && details.seekTime !== undefined) {
                this.seek(details.seekTime);
              }
            });
          } else if (action === 'seekforward') {
            navigator.mediaSession.setActionHandler('seekforward', (details) => {
              const offset = (details && details.seekOffset) || 10;
              this.seek(this.currentTime + offset);
            });
          } else if (action === 'seekbackward') {
            navigator.mediaSession.setActionHandler('seekbackward', (details) => {
              const offset = (details && details.seekOffset) || 10;
              this.seek(Math.max(0, this.currentTime - offset));
            });
          } else if (action === 'stop') {
            navigator.mediaSession.setActionHandler('stop', () => {
              this.stop();
            });
          }
        } catch (e) {
          // Some browsers reject unsupported action handlers
        }
      }
    }

    /**
     * Updates MediaSession metadata with track title, artist, album, and HD artwork.
     * Generates absolute URLs and multi-resolution descriptors for lockscreen/wearables.
     */
    updateMediaSessionMetadata(track) {
      if (typeof navigator === 'undefined' || !navigator.mediaSession) return;
      if (!track) return;

      const MediaMetadataClass = (typeof window !== 'undefined' && window.MediaMetadata) ||
                                 (typeof global !== 'undefined' && global.MediaMetadata);
      if (!MediaMetadataClass) return;

      const artwork = [];
      let coverUrl = track.cover_url || track.coverUrl || track.albumArt || track.artwork || track.cover;
      const origin = (typeof window !== 'undefined' && window.location && window.location.href)
        ? window.location.href
        : 'http://localhost/';

      if (coverUrl) {
        try {
          coverUrl = new URL(coverUrl, origin).href;
        } catch (_) {}

        const sizes = ['96x96', '128x128', '192x192', '256x256', '384x384', '512x512'];
        sizes.forEach((sz) => {
          let src = coverUrl;
          if (coverUrl.includes('dzcdn.net') && coverUrl.includes('/250x250-')) {
            const dim = sz.split('x')[0];
            src = coverUrl.replace('/250x250-', `/${dim}x${dim}-`);
          }
          artwork.push({ src, sizes: sz, type: 'image/jpeg' });
        });
      } else {
        try {
          const logoUrl = new URL('logo.png', origin).href;
          artwork.push({ src: logoUrl, sizes: '192x192', type: 'image/png' });
          artwork.push({ src: logoUrl, sizes: '512x512', type: 'image/png' });
        } catch (_) {}
      }

      navigator.mediaSession.metadata = new MediaMetadataClass({
        title: track.title || 'Sonora Track',
        artist: track.artist || 'Sonora Artist',
        album: track.album || 'Sonora Master',
        artwork
      });
    }

    /**
     * Synchronizes MediaSession position state for native timeline scrubbing.
     * Strictly sanitized per Chromium MediaSession specifications to prevent uncatchable TypeErrors.
     * @param {number} [forcedPosition] Optional current position in seconds
     * @param {number} [forcedDuration] Optional duration in seconds
     */
    updateMediaSessionPosition(forcedPosition, forcedDuration) {
      if (typeof navigator === 'undefined' || !navigator.mediaSession || !navigator.mediaSession.setPositionState) return;

      const rawDuration = forcedDuration !== undefined
        ? forcedDuration
        : (this.activeEngine === 'youtube' ? this.duration : (this.audioElement ? this.audioElement.duration : 0));
      const rawPosition = forcedPosition !== undefined
        ? forcedPosition
        : (this.activeEngine === 'youtube' ? this.currentTime : (this.audioElement ? this.audioElement.currentTime : 0));

      const duration = Number.isFinite(rawDuration) && rawDuration > 0 ? rawDuration : 0;
      const position = Number.isFinite(rawPosition) && rawPosition >= 0 ? Math.min(rawPosition, duration) : 0;

      if (duration > 0) {
        try {
          navigator.mediaSession.setPositionState({
            duration,
            playbackRate: 1.0,
            position
          });
        } catch (e) {}
      }
    }

    // =========================================================================
    // CANVAS VISUALIZATION & INTERACTIVE SPLINE EQ
    // =========================================================================

    /**
     * Draws an interactive cubic Bezier frequency response spline across the 5 EQ nodes.
     * Calibrated for Retina / Hi-DPI displayPixelRatio to guarantee razor-sharp rendering.
     * @param {HTMLCanvasElement} canvas
     */
    renderSplineCanvas(canvas) {
      if (!canvas || typeof canvas.getContext !== 'function') return;
      const ctx = canvas.getContext('2d');
      if (!ctx) return;

      const rect = (typeof canvas.getBoundingClientRect === 'function' && canvas.getBoundingClientRect())
        || { width: canvas.width || 600, height: canvas.height || 176 };
      const cssWidth = (rect.width > 0) ? rect.width : (canvas.width || 600);
      const cssHeight = (rect.height > 0) ? rect.height : (canvas.height || 176);

      const dpr = (typeof window !== 'undefined' && window.devicePixelRatio) ? window.devicePixelRatio : 1;

      if (canvas.style) {
        canvas.style.width = `${cssWidth}px`;
        canvas.style.height = `${cssHeight}px`;
      }
      canvas.width = Math.floor(cssWidth * dpr);
      canvas.height = Math.floor(cssHeight * dpr);

      if (canvas.width === 0 || canvas.height === 0) return;

      ctx.save();
      ctx.scale(dpr, dpr);
      ctx.clearRect(0, 0, cssWidth, cssHeight);

      const width = cssWidth;
      const height = cssHeight;

      // Grid & midpoint line (0 dB)
      const centerY = height / 2;
      ctx.strokeStyle = 'rgba(255, 255, 255, 0.08)';
      ctx.lineWidth = 1;
      ctx.setLineDash([4, 4]);
      ctx.beginPath();
      ctx.moveTo(0, centerY);
      ctx.lineTo(width, centerY);
      ctx.stroke();
      ctx.setLineDash([]);

      // Compute 5 node coordinates
      const N = 5;
      const points = [];
      for (let i = 0; i < N; i++) {
        const x = (i / (N - 1)) * width;
        const gain = this.eqGains[i] || 0;
        // Map [-12, +12] dB to [height, 0]
        const y = centerY - (gain / 12.0) * centerY;
        points.push({ x, y: Math.max(0, Math.min(height, y)), gain });
      }

      // Draw smooth filled gradient under curve
      const gradient = ctx.createLinearGradient(0, 0, 0, height);
      gradient.addColorStop(0, 'rgba(29, 185, 84, 0.35)');
      gradient.addColorStop(1, 'rgba(29, 185, 84, 0.0)');

      ctx.beginPath();
      ctx.moveTo(0, height);
      ctx.lineTo(points[0].x, points[0].y);

      for (let i = 0; i < points.length - 1; i++) {
        const p0 = points[i];
        const p1 = points[i + 1];
        const cpX = (p0.x + p1.x) / 2;
        ctx.bezierCurveTo(cpX, p0.y, cpX, p1.y, p1.x, p1.y);
      }

      ctx.lineTo(width, height);
      ctx.closePath();
      ctx.fillStyle = gradient;
      ctx.fill();

      // Draw spline curve line
      ctx.beginPath();
      ctx.moveTo(points[0].x, points[0].y);
      for (let i = 0; i < points.length - 1; i++) {
        const p0 = points[i];
        const p1 = points[i + 1];
        const cpX = (p0.x + p1.x) / 2;
        ctx.bezierCurveTo(cpX, p0.y, cpX, p1.y, p1.x, p1.y);
      }
      ctx.strokeStyle = '#1DB954';
      ctx.lineWidth = 2.5;
      ctx.stroke();

      // Draw node circles
      for (const pt of points) {
        ctx.beginPath();
        ctx.arc(pt.x, pt.y, 5, 0, Math.PI * 2);
        ctx.fillStyle = '#FFFFFF';
        ctx.shadowColor = '#1DB954';
        ctx.shadowBlur = 8;
        ctx.fill();
        ctx.shadowBlur = 0;
      }
      ctx.restore();
    }

    /**
     * Attaches real-time 60/120 FPS FFT audio visualizer loop to a Canvas element.
     * Modes:
     *   - 'bars': Neon bar spectrum (36 logarithmic bars with gravity peak drops)
     *   - 'wave': Symmetrical mirrored time-domain waveform
     * Implements Accorgimento 4: atmospheric harmonic spectrum fallback when streaming via YouTube.
     * @param {HTMLCanvasElement} canvas
     * @param {'bars'|'wave'} [mode='bars']
     */
    attachVisualizer(canvas, mode = 'bars') {
      this._visualizerCanvas = canvas;
      this._visualizerMode = mode;
      if (!canvas) return;

      if (this._visualizerAnimId) {
        cancelAnimationFrame(this._visualizerAnimId);
      }

      const numBars = 36;
      if (this._peakCaps.length !== numBars) {
        this._peakCaps = new Array(numBars).fill(canvas.height);
        this._peakVelocities = new Array(numBars).fill(0);
      }

      const render = () => {
        if (!canvas) return;
        const ctx = canvas.getContext('2d');
        if (!ctx) return;

        const width = canvas.width;
        const height = canvas.height;
        if (width === 0 || height === 0) {
          if (this.isPlaying) {
            this._visualizerAnimId = requestAnimationFrame(render);
          } else {
            this._visualizerAnimId = null;
          }
          return;
        }

        ctx.clearRect(0, 0, width, height);

        if (this._visualizerMode === 'bars') {
          // 1. NEON BAR SPECTRUM MODE (Buffer reused across frames - BUG-11)
          const bufferLength = this.analyser ? this.analyser.frequencyBinCount : 256;
          if (!this._visualizerDataArray || this._visualizerDataArray.length !== bufferLength) {
            this._visualizerDataArray = new Uint8Array(bufferLength);
          }
          const dataArray = this._visualizerDataArray;

          if (this.activeEngine === 'youtube') {
            // Accorgimento 4: Atmospheric harmonic spectrum during YouTube playback
            const isPlaying = this.ytPlayer && this.ytPlayer.getPlayerState ? this.ytPlayer.getPlayerState() === ((typeof window !== 'undefined' && window.YT) ? window.YT.PlayerState.PLAYING : 1) : false;
            const nowSec = (this.ytPlayer && this.ytPlayer.getCurrentTime ? this.ytPlayer.getCurrentTime() : 0) || (Date.now() / 1000);
            for (let b = 0; b < bufferLength; b++) {
              if (!isPlaying) {
                dataArray[b] = 0;
              } else {
                const bassPulse = Math.sin(nowSec * 4.2) * 0.5 + 0.5;
                const harmonic = Math.sin(nowSec * 8.4 + b * 0.3) * 0.3;
                const freqDecay = Math.pow(1 - (b / bufferLength), 1.35);
                const amp = (bassPulse * 0.55 + harmonic * 0.35 + 0.3) * freqDecay * (this._ytVolume !== undefined ? this._ytVolume : 1.0);
                dataArray[b] = Math.round(Math.min(255, Math.max(0, amp * 220)));
              }
            }
          } else if (this.analyser) {
            this.analyser.getByteFrequencyData(dataArray);
          }

          const barWidth = width / numBars;
          const binsPerBar = Math.max(1, Math.floor(bufferLength / numBars));
          const gravity = 0.5;

          const barGrad = ctx.createLinearGradient(0, height, 0, 0);
          barGrad.addColorStop(0, '#1DB954');
          barGrad.addColorStop(0.7, '#1ED760');
          barGrad.addColorStop(1, '#A7F3D0');

          for (let i = 0; i < numBars; i++) {
            let sum = 0;
            const startBin = i * binsPerBar;
            for (let j = 0; j < binsPerBar && (startBin + j) < bufferLength; j++) {
              sum += dataArray[startBin + j];
            }
            const avgAmp = sum / binsPerBar;
            const clampedAmp = Math.max(0, Math.min(255, avgAmp));
            const barHeight = (clampedAmp / 255.0) * height;

            const x = i * barWidth;
            const y = height - barHeight;

            // Render neon bar
            ctx.fillStyle = barGrad;
            ctx.fillRect(x + 1, y, Math.max(1, barWidth - 2), barHeight);

            // Gravity simulation for peak caps
            this._peakVelocities[i] += gravity;
            this._peakCaps[i] += this._peakVelocities[i];

            if (y < this._peakCaps[i]) {
              this._peakCaps[i] = y;
              this._peakVelocities[i] = 0;
            }

            this._peakCaps[i] = Math.max(0, Math.min(height, this._peakCaps[i]));

            // Draw floating peak cap line
            ctx.fillStyle = '#FFFFFF';
            ctx.fillRect(x + 1, this._peakCaps[i] - 2, Math.max(1, barWidth - 2), 2);
          }
        } else {
          // 2. SYMMETRICAL WAVE MODE (Buffer reused across frames - BUG-11)
          const bufferLength = this.analyser ? this.analyser.fftSize : 512;
          if (!this._visualizerDataArray || this._visualizerDataArray.length !== bufferLength) {
            this._visualizerDataArray = new Uint8Array(bufferLength);
          }
          const dataArray = this._visualizerDataArray;

          if (this.activeEngine === 'youtube') {
            // Accorgimento 4: Smooth rhythmic time-domain waveform during YouTube playback
            const isPlaying = this.ytPlayer && this.ytPlayer.getPlayerState ? this.ytPlayer.getPlayerState() === ((typeof window !== 'undefined' && window.YT) ? window.YT.PlayerState.PLAYING : 1) : false;
            const nowSec = (this.ytPlayer && this.ytPlayer.getCurrentTime ? this.ytPlayer.getCurrentTime() : 0) || (Date.now() / 1000);
            for (let i = 0; i < bufferLength; i++) {
              if (!isPlaying) {
                dataArray[i] = 128;
              } else {
                const wave = Math.sin(nowSec * 6.0 + i * 0.08) * Math.cos(nowSec * 3.0 + i * 0.02);
                dataArray[i] = Math.round(128 + wave * 55 * (this._ytVolume !== undefined ? this._ytVolume : 1.0));
              }
            }
          } else if (this.analyser) {
            this.analyser.getByteTimeDomainData(dataArray);
          }

          const centerY = height / 2;
          const step = width / (bufferLength - 1);

          ctx.beginPath();
          ctx.strokeStyle = '#1DB954';
          ctx.lineWidth = 2;
          ctx.shadowColor = '#1DB954';
          ctx.shadowBlur = 6;

          // Top wave path
          for (let i = 0; i < bufferLength; i++) {
            const sample = dataArray[i];
            const normalizedDelta = ((sample - 128) / 128.0) * centerY;
            const topY = Math.max(0, Math.min(height, centerY - normalizedDelta));
            const x = i * step;
            if (i === 0) ctx.moveTo(x, topY);
            else ctx.lineTo(x, topY);
          }
          ctx.stroke();

          // Bottom wave path (mirrored symmetry)
          ctx.beginPath();
          for (let i = 0; i < bufferLength; i++) {
            const sample = dataArray[i];
            const normalizedDelta = ((sample - 128) / 128.0) * centerY;
            const bottomY = Math.max(0, Math.min(height, centerY + normalizedDelta));
            const x = i * step;
            if (i === 0) ctx.moveTo(x, bottomY);
            else ctx.lineTo(x, bottomY);
          }
          ctx.stroke();
          ctx.shadowBlur = 0;
        }

        if (this.isPlaying) {
          this._visualizerAnimId = requestAnimationFrame(render);
        } else {
          this._visualizerAnimId = null;
        }
      };

      if (this.isPlaying) {
        this._visualizerAnimId = requestAnimationFrame(render);
      } else {
        render();
        if (this._visualizerAnimId) {
          cancelAnimationFrame(this._visualizerAnimId);
          this._visualizerAnimId = null;
        }
      }
    }

    /**
     * Starts or resumes the visualizer animation loop if canvas is bound.
     */
    startVisualizer() {
      if (this._visualizerCanvas && !this._visualizerAnimId) {
        this.attachVisualizer(this._visualizerCanvas, this._visualizerMode || 'bars');
      }
    }

    /**
     * Stops the visualizer animation loop.
     */
    stopVisualizer() {
      if (this._visualizerAnimId) {
        cancelAnimationFrame(this._visualizerAnimId);
        this._visualizerAnimId = null;
      }
    }

    /**
     * Stops visualizer and unbinds canvas to prevent auto-resume when HUD is closed.
     * Clears 2D context to flush GPU buffers and prevent memory leaks.
     */
    detachVisualizer() {
      this.stopVisualizer();
      if (this._visualizerCanvas) {
        try {
          const ctx = this._visualizerCanvas.getContext('2d');
          if (ctx && typeof ctx.clearRect === 'function') {
            const w = this._visualizerCanvas.width || 600;
            const h = this._visualizerCanvas.height || 160;
            ctx.clearRect(0, 0, w, h);
          }
        } catch (_) {}
      }
      this._visualizerCanvas = null;
    }

    /**
     * Sets visualizer mode ('bars' or 'wave').
     */
    setVisualizerMode(mode) {
      this._visualizerMode = mode;
    }
  }

  // Export module
  const exportObj = { AudioEngine };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = exportObj;
  }
  if (typeof global !== 'undefined') {
    global.AudioEngine = AudioEngine;
  }
})(typeof window !== 'undefined' ? window : globalThis);
