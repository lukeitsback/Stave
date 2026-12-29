/**
 * Sonora Web Player — Studio-Grade UI/UX Enhancements & Micro-Interactions
 * File: website/js/ui-enhancements.js
 *
 * Implements:
 * 1. High-precision Scrubber Hover & Dragging (Clamped Tooltip & Pre-buffer Progress)
 * 2. Dynamic Volume Control & Adaptive Icon (Mute, Low, High, Drag & Click Slider)
 * 3. Visual Theme Profiles (Immersive, Balanced, Classic)
 * 4. Dynamic Aurora Mesh Colors from Track Artwork (with CORS & Algorithmic Fallbacks)
 * 5. Micro-Interactions (Heart Burst Pop, Button Ripples, Universal 400ms Tooltips)
 * 6. TopBar User Profile Dropdown Context Menu (Light Dismiss & Smooth Easing)
 * 7. Global Keyboard Shortcuts (Ctrl+K/⌘K, Space, Mute, Lyrics, Escape)
 * 8. Search Quick Clear (✕) Button & Linear Shimmer Loading
 * 9. FFT Visualizer Canvas Integration & Mode Switching
 * 10. Skeleton Loaders for Zero Cumulative Layout Shift (CLS)
 * 11. Lightbox Vinyl Cover Modal
 */

(function (global) {
  'use strict';

  const UIEnhancements = {
    currentThemeProfile: 'immersive', // 'immersive' | 'balanced' | 'classic'
    activeVisualizerMode: 'bars',     // 'bars' | 'wave'
    isVisualizerOpen: false,
    isDraggingTimeline: false,
    activeTimelinePointerId: null,
    isDraggingVolume: false,
    activeVolumePointerId: null,
    lastVolumeBeforeMute: 0.8,
    fpsThreshold: 45,
    fpsLowFrameCount: 0,
    fpsRequiredLowFrames: 60,
    isFpsMonitoringActive: false,
    fpsMonitorRafId: null,
    lastFrameTimestamp: 0,

    /**
     * Initializes all UI/UX enhancement modules once DOM is ready.
     */
    init() {
      console.log('[Sonora UI] Initializing Obsidian Glass & Aurora enhancements...');
      this.initThemeProfile();
      this.initFpsMonitor();
      this.initScrubberHover();
      this.initVolumeControl();
      this.initHeartBurst();
      this.initBufferProgress();
      this.initCoverArtHooks();
      this.initVisualizerControls();
      this.initSearchShortcuts();
      this.initProfileDropdown();
      this.initGlobalKeyboardShortcuts();
      this.syncIcons();
      console.log('[Sonora UI] Studio-grade enhancements ready.');
    },

    syncIcons() {
      if (typeof lucide !== 'undefined' && lucide.createIcons) {
        lucide.createIcons();
      }
    },

    // =========================================================================
    // 1. VISUAL THEME PROFILES (Immersive, Balanced, Classic) & FPS MONITOR
    // =========================================================================

    initThemeProfile() {
      const savedProfile = (typeof localStorage !== 'undefined')
        ? (localStorage.getItem('sonora_theme_profile') || 'immersive')
        : 'immersive';
      this.switchThemeProfile(savedProfile, false);

      const toggleBtn = document.getElementById('btn-theme-profile');
      if (toggleBtn) {
        toggleBtn.addEventListener('click', () => {
          const profiles = ['immersive', 'balanced', 'classic'];
          const nextIdx = (profiles.indexOf(this.currentThemeProfile) + 1) % profiles.length;
          this.switchThemeProfile(profiles[nextIdx], true);
        });
      }
    },

    switchThemeProfile(profile, persist = true) {
      this.currentThemeProfile = profile;
      if (typeof document !== 'undefined' && document.documentElement) {
        document.documentElement.setAttribute('data-theme-profile', profile);

        const backdrop = document.getElementById('aurora-backdrop');
        if (backdrop) {
          backdrop.setAttribute('data-theme-profile', profile);
        }
      }

      if (persist && typeof localStorage !== 'undefined') {
        try {
          localStorage.setItem('sonora_theme_profile', profile);
        } catch (_) {}
      }

      // Update badge label in UI
      if (typeof document !== 'undefined') {
        const badge = document.getElementById('theme-profile-badge');
        if (badge) {
          const labels = {
            immersive: 'Aurora Immersivo ✨',
            balanced: 'Bilanciato ⚖️',
            classic: 'Obsidian Classico ⬛'
          };
          badge.textContent = labels[profile] || profile;
        }
      }

      // Adaptive GPU Guard: manage FPS monitor according to profile
      if (profile === 'immersive') {
        this.startFpsMonitor();
      } else {
        this.stopFpsMonitor();
      }
    },

    initFpsMonitor() {
      if (typeof document !== 'undefined' && !this._hasBoundVisibility) {
        this._hasBoundVisibility = true;
        document.addEventListener('visibilitychange', () => {
          if (document.hidden) {
            this.fpsLowFrameCount = 0;
          } else {
            this.lastFrameTimestamp = (typeof performance !== 'undefined' && performance.now)
              ? performance.now()
              : Date.now();
          }
        });
      }

      if (this.currentThemeProfile === 'immersive') {
        this.startFpsMonitor();
      }
    },

    startFpsMonitor() {
      if (this.isFpsMonitoringActive) return;
      if (typeof window === 'undefined' || typeof window.requestAnimationFrame !== 'function') return;

      this.isFpsMonitoringActive = true;
      this.fpsLowFrameCount = 0;
      this.lastFrameTimestamp = (typeof performance !== 'undefined' && performance.now)
        ? performance.now()
        : Date.now();

      const checkFrame = (now) => {
        if (!this.isFpsMonitoringActive) return;

        // Skip frame calculation if tab is hidden (browser throttles background RAF)
        if (typeof document !== 'undefined' && document.hidden) {
          this.lastFrameTimestamp = (typeof now === 'number' && !isNaN(now))
            ? now
            : ((typeof performance !== 'undefined' && performance.now) ? performance.now() : Date.now());
          if (this.isFpsMonitoringActive && typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
            this.fpsMonitorRafId = window.requestAnimationFrame(checkFrame);
          }
          return;
        }

        const currentNow = (typeof now === 'number' && !isNaN(now))
          ? now
          : ((typeof performance !== 'undefined' && performance.now) ? performance.now() : Date.now());

        const delta = currentNow - this.lastFrameTimestamp;
        this.lastFrameTimestamp = currentNow;

        // Valid delta between 2ms and 500ms (avoids divisions by zero or suspension outliers)
        if (delta >= 2 && delta <= 500) {
          const instantFps = 1000 / delta;
          const downgraded = this.checkFpsDrop(instantFps);
          if (downgraded) return;
        }

        if (this.isFpsMonitoringActive && typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
          this.fpsMonitorRafId = window.requestAnimationFrame(checkFrame);
        }
      };

      this.fpsMonitorRafId = window.requestAnimationFrame(checkFrame);
    },

    checkFpsDrop(instantFps) {
      if (instantFps < this.fpsThreshold) {
        this.fpsLowFrameCount++;
        if (this.fpsLowFrameCount >= this.fpsRequiredLowFrames) {
          console.warn(`[Sonora UI] Sustained low FPS detected (${instantFps.toFixed(1)} FPS < ${this.fpsThreshold} FPS over 60 frames). Downgrading theme profile to 'balanced' to protect GPU.`);
          this.switchThemeProfile('balanced', true);
          this.stopFpsMonitor();
          return true;
        }
      } else {
        if (this.fpsLowFrameCount > 0) {
          this.fpsLowFrameCount = Math.max(0, this.fpsLowFrameCount - 1);
        }
      }
      return false;
    },

    stopFpsMonitor() {
      this.isFpsMonitoringActive = false;
      this.fpsLowFrameCount = 0;
      if (this.fpsMonitorRafId != null && typeof window !== 'undefined' && typeof window.cancelAnimationFrame === 'function') {
        window.cancelAnimationFrame(this.fpsMonitorRafId);
        this.fpsMonitorRafId = null;
      }
    },

    // =========================================================================
    // 2. SCRUBBER TIMELINE HOVER, DRAGGING & FLOATING TOOLTIP (POINTER EVENTS)
    // =========================================================================

    getSonoraApp() {
      if (typeof globalThis !== 'undefined' && globalThis.sonoraApp) return globalThis.sonoraApp;
      if (typeof window !== 'undefined' && window.sonoraApp) return window.sonoraApp;
      if (typeof global !== 'undefined' && global.sonoraApp) return global.sonoraApp;
      return null;
    },

    formatTime(sec) {
      if (!sec || isNaN(sec) || sec < 0) return '0:00';
      const m = Math.floor(sec / 60);
      const s = Math.floor(sec % 60);
      return `${m}:${s < 10 ? '0' : ''}${s}`;
    },

    getAudioDuration() {
      const app = this.getSonoraApp();
      if (app && app.audio) {
        if (typeof app.audio.duration === 'number' && !isNaN(app.audio.duration) && app.audio.duration > 0) {
          return app.audio.duration;
        }
        if (app.audio.currentTrack) {
          const t = app.audio.currentTrack;
          const dur = Number(t.durationSeconds || t.duration || 0);
          if (!isNaN(dur) && dur > 0) return dur;
        }
        if (app.audio.audioElement && app.audio.audioElement.duration && !isNaN(app.audio.audioElement.duration)) {
          return app.audio.audioElement.duration;
        }
      }
      if (typeof document !== 'undefined') {
        const audio = document.getElementById('audio-player');
        return audio ? (audio.duration || 0) : 0;
      }
      return 0;
    },

    handleScrubberMove(clientX, isDragging = false) {
      if (typeof document === 'undefined') return 0;
      if (typeof clientX !== 'number' || isNaN(clientX)) return 0;
      const timeline = document.getElementById('timeline-container');
      const tooltip = document.getElementById('scrubber-tooltip');
      const fillEl = document.getElementById('timeline-fill');
      const thumbEl = document.getElementById('timeline-thumb');
      if (!timeline) return 0;

      const rect = timeline.getBoundingClientRect();
      if (rect.width <= 0) return 0;

      const offsetX = clientX - rect.left;
      const fraction = Math.max(0, Math.min(1, offsetX / rect.width));
      const duration = this.getAudioDuration();
      const targetSec = fraction * duration;

      if (tooltip) {
        tooltip.textContent = this.formatTime(targetSec);
        const pixelPos = fraction * rect.width;
        const minClamp = 26;
        const maxClamp = rect.width - 26;
        const clampedX = Math.max(minClamp, Math.min(maxClamp, pixelPos));
        tooltip.style.left = `${clampedX}px`;
      }

      if (isDragging) {
        if (fillEl) fillEl.style.width = `${(fraction * 100).toFixed(2)}%`;
        if (thumbEl) thumbEl.style.left = `${(fraction * 100).toFixed(2)}%`;
        const curEl = document.getElementById('time-current');
        if (curEl) curEl.textContent = this.formatTime(targetSec);
        if (typeof timeline.setAttribute === 'function') {
          timeline.setAttribute('aria-valuenow', String(Math.round(fraction * 100)));
          timeline.setAttribute('aria-valuetext', `${this.formatTime(targetSec)} di ${this.formatTime(duration)}`);
        }
      }

      return fraction;
    },

    initScrubberHover() {
      const timeline = document.getElementById('timeline-container');
      const tooltip = document.getElementById('scrubber-tooltip');
      if (!timeline || !tooltip) return;

      // Pointermove preview on hover when not dragging
      timeline.addEventListener('pointermove', (e) => {
        if (!this.isDraggingTimeline) {
          this.handleScrubberMove(e.clientX, false);
        }
      });

      // Keyboard navigation support for accessible seeking (WCAG AA)
      timeline.addEventListener('keydown', (e) => {
        const duration = this.getAudioDuration();
        if (!duration || duration <= 0) return;

        const app = this.getSonoraApp();
        const curTime = (app && app.audio && app.audio.audioElement)
          ? app.audio.audioElement.currentTime
          : 0;

        const step = e.shiftKey ? 15 : 5;
        let targetTime = null;

        if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') {
          targetTime = Math.max(0, curTime - step);
        } else if (e.key === 'ArrowRight' || e.key === 'ArrowUp') {
          targetTime = Math.min(duration, curTime + step);
        } else if (e.key === 'Home') {
          targetTime = 0;
        } else if (e.key === 'End') {
          targetTime = duration;
        } else if (e.key === 'PageDown') {
          targetTime = Math.max(0, curTime - 30);
        } else if (e.key === 'PageUp') {
          targetTime = Math.min(duration, curTime + 30);
        }

        if (targetTime !== null) {
          e.preventDefault();
          if (app && app.audio) {
            app.audio.seek(targetTime);
          } else {
            const audio = document.getElementById('audio-player');
            if (audio) audio.currentTime = targetTime;
          }
          const fraction = targetTime / duration;
          const fillEl = document.getElementById('timeline-fill');
          const thumbEl = document.getElementById('timeline-thumb');
          const curEl = document.getElementById('time-current');
          if (fillEl) fillEl.style.width = `${(fraction * 100).toFixed(2)}%`;
          if (thumbEl) thumbEl.style.left = `${(fraction * 100).toFixed(2)}%`;
          if (curEl) curEl.textContent = this.formatTime(targetTime);
          if (typeof timeline.setAttribute === 'function') {
            timeline.setAttribute('aria-valuenow', String(Math.round(fraction * 100)));
            timeline.setAttribute('aria-valuetext', `${this.formatTime(targetTime)} di ${this.formatTime(duration)}`);
          }
        }
      });

      // Handle lostpointercapture to prevent stuck dragging state on touch interruptions
      timeline.addEventListener('lostpointercapture', () => {
        if (this.isDraggingTimeline) {
          this.isDraggingTimeline = false;
          timeline.classList.remove('dragging');
          const app = this.getSonoraApp();
          if (app) {
            app.isDraggingScrubber = false;
          }
          this.activeTimelinePointerId = null;
        }
      });

      // Pointerdown drag initiator with hardware Pointer Capture
      timeline.addEventListener('pointerdown', (e) => {
        // Only respond to primary button (left click or touch)
        if (e.button !== undefined && e.button !== 0) return;

        e.preventDefault();
        this.isDraggingTimeline = true;
        this.activeTimelinePointerId = e.pointerId;
        timeline.classList.add('dragging');
        const app = this.getSonoraApp();
        if (app) {
          app.isDraggingScrubber = true;
        }

        if (typeof timeline.setPointerCapture === 'function' && e.pointerId != null) {
          try {
            timeline.setPointerCapture(e.pointerId);
          } catch (_) {}
        }

        this.handleScrubberMove(e.clientX, true);

        const onPointerMove = (moveEvent) => {
          if (!this.isDraggingTimeline) return;
          if (moveEvent.pointerId != null && this.activeTimelinePointerId != null && moveEvent.pointerId !== this.activeTimelinePointerId) return;
          this.handleScrubberMove(moveEvent.clientX, true);
        };

        const onPointerUp = (upEvent) => {
          if (upEvent && upEvent.pointerId != null && this.activeTimelinePointerId != null && upEvent.pointerId !== this.activeTimelinePointerId) return;

          if (this.isDraggingTimeline) {
            this.isDraggingTimeline = false;
            timeline.classList.remove('dragging');
            const app = this.getSonoraApp();
            if (app) {
              app.isDraggingScrubber = false;
            }

            const pId = (upEvent && upEvent.pointerId != null) ? upEvent.pointerId : this.activeTimelinePointerId;
            if (typeof timeline.releasePointerCapture === 'function' && pId != null) {
              try {
                if (!timeline.hasPointerCapture || timeline.hasPointerCapture(pId)) {
                  timeline.releasePointerCapture(pId);
                }
              } catch (_) {}
            }
            this.activeTimelinePointerId = null;

            if (upEvent && upEvent.type === 'pointercancel') {
              // Gesture cancelled - restore playback UI without seeking
              const curApp = this.getSonoraApp();
              const curTime = (curApp && curApp.audio && curApp.audio.audioElement)
                ? curApp.audio.audioElement.currentTime
                : 0;
              const dur = this.getAudioDuration();
              if (dur > 0) {
                const fraction = curTime / dur;
                const fillEl = document.getElementById('timeline-fill');
                const thumbEl = document.getElementById('timeline-thumb');
                const curEl = document.getElementById('time-current');
                if (fillEl) fillEl.style.width = `${(fraction * 100).toFixed(2)}%`;
                if (thumbEl) thumbEl.style.left = `${(fraction * 100).toFixed(2)}%`;
                if (curEl) curEl.textContent = this.formatTime(curTime);
              }
            } else {
              const finalClientX = (upEvent && typeof upEvent.clientX === 'number') ? upEvent.clientX : e.clientX;
              const finalFraction = this.handleScrubberMove(finalClientX, true);
              const duration = this.getAudioDuration();
              const seekTarget = finalFraction * duration;

              const curApp = this.getSonoraApp();
              if (curApp && curApp.audio) {
                curApp.audio.seek(seekTarget);
              } else {
                const audio = document.getElementById('audio-player');
                if (audio) audio.currentTime = seekTarget;
              }
            }
          }

          timeline.removeEventListener('pointermove', onPointerMove);
          timeline.removeEventListener('pointerup', onPointerUp);
          timeline.removeEventListener('pointercancel', onPointerUp);
          window.removeEventListener('pointermove', onPointerMove);
          window.removeEventListener('pointerup', onPointerUp);
          window.removeEventListener('pointercancel', onPointerUp);
        };

        timeline.addEventListener('pointermove', onPointerMove);
        timeline.addEventListener('pointerup', onPointerUp);
        timeline.addEventListener('pointercancel', onPointerUp);
        window.addEventListener('pointermove', onPointerMove);
        window.addEventListener('pointerup', onPointerUp);
        window.addEventListener('pointercancel', onPointerUp);
      });
    },

    initBufferProgress() {
      const audioEl = document.getElementById('audio-player');
      const bufferBar = document.getElementById('timeline-buffer');
      if (!audioEl || !bufferBar) return;

      const updateBuffer = () => {
        if (audioEl.buffered && audioEl.buffered.length > 0 && audioEl.duration > 0) {
          const bufferedEnd = audioEl.buffered.end(audioEl.buffered.length - 1);
          const percent = Math.min(100, Math.max(0, (bufferedEnd / audioEl.duration) * 100));
          bufferBar.style.width = `${percent}%`;
        }
      };

      audioEl.addEventListener('progress', updateBuffer);
      audioEl.addEventListener('timeupdate', updateBuffer);
    },

    // =========================================================================
    // 3. VOLUME CONTROL, DRAGGING & DYNAMIC ADAPTIVE ICON (POINTER EVENTS)
    // =========================================================================

    setVolume(level, updateAudio = true) {
      const numLevel = (typeof level === 'number' && !isNaN(level)) ? level : 0;
      const clamped = Math.max(0, Math.min(1, numLevel));
      const percent = (clamped * 100).toFixed(1);

      if (typeof document !== 'undefined') {
        const fill = document.getElementById('volume-fill');
        const thumb = document.getElementById('volume-thumb');
        const audioEl = document.getElementById('audio-player');

        if (fill) fill.style.width = `${percent}%`;
        if (thumb) thumb.style.left = `${percent}%`;

        const containerEl = document.getElementById('volume-container');
        if (containerEl && typeof containerEl.setAttribute === 'function') {
          const volInt = Math.round(clamped * 100);
          containerEl.setAttribute('aria-valuenow', String(volInt));
          containerEl.setAttribute('aria-valuetext', `${volInt}%`);
        }

        if (updateAudio) {
          const app = this.getSonoraApp();
          if (app && app.audio && typeof app.audio.setMasterVolume === 'function') {
            app.audio.setMasterVolume(clamped);
          }
          if (audioEl) {
            // Se Web Audio masterGain e attivo, audioElement.volume resta disaccoppiato a 1.0 (BUG-03)
            if (!app || !app.audio || !app.audio.masterGain) {
              audioEl.volume = clamped;
            }
            if (clamped > 0) {
              audioEl.muted = false;
              this.lastVolumeBeforeMute = clamped;
            }
          }
          // Persisti il volume scelto dall'utente (sopravvive al reload, evita di sovrascrivere col mute temporaneo).
          if (!(audioEl && audioEl.muted && clamped === 0)) {
            try { if (typeof localStorage !== 'undefined') localStorage.setItem('sonora_volume', String(clamped)); } catch (_) {}
          }
        }

        this.updateVolumeIcon(clamped, audioEl ? audioEl.muted : false);
      }
      return clamped;
    },

    handleVolumeMove(clientX) {
      if (typeof document === 'undefined') return 0;
      if (typeof clientX !== 'number' || isNaN(clientX)) return this.lastVolumeBeforeMute || 0;
      const container = document.getElementById('volume-container');
      if (!container) return 0;
      const rect = container.getBoundingClientRect();
      if (rect.width <= 0) return 0;
      const offsetX = clientX - rect.left;
      const fraction = Math.max(0, Math.min(1, offsetX / rect.width));
      this.setVolume(fraction, true);
      return fraction;
    },

    initVolumeControl() {
      const container = document.getElementById('volume-container');
      const fill = document.getElementById('volume-fill');
      const iconBtn = document.getElementById('btn-volume-icon');
      const audioEl = document.getElementById('audio-player');

      if (!container || !fill) return;

      // Keyboard control for volume slider (Arrow keys, PageUp/Down, Home, End)
      container.addEventListener('keydown', (e) => {
        const app = this.getSonoraApp();
        const curVol = (app && app.audio && app.audio.masterVolume !== undefined)
          ? app.audio.masterVolume
          : (audioEl ? audioEl.volume : 0.8);

        const step = e.shiftKey ? 0.1 : 0.05;
        let targetVol = null;

        if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') {
          targetVol = Math.max(0, curVol - step);
        } else if (e.key === 'ArrowRight' || e.key === 'ArrowUp') {
          targetVol = Math.min(1, curVol + step);
        } else if (e.key === 'Home') {
          targetVol = 0;
        } else if (e.key === 'End') {
          targetVol = 1.0;
        } else if (e.key === 'PageDown') {
          targetVol = Math.max(0, curVol - 0.1);
        } else if (e.key === 'PageUp') {
          targetVol = Math.min(1, curVol + 0.1);
        }

        if (targetVol !== null) {
          e.preventDefault();
          this.setVolume(targetVol, true);
        }
      });

      container.addEventListener('lostpointercapture', () => {
        if (this.isDraggingVolume) {
          this.isDraggingVolume = false;
          container.classList.remove('dragging');
          this.activeVolumePointerId = null;
        }
      });

      container.addEventListener('pointerdown', (e) => {
        if (e.button !== undefined && e.button !== 0) return;

        e.preventDefault();
        this.isDraggingVolume = true;
        this.activeVolumePointerId = e.pointerId;
        container.classList.add('dragging');

        if (typeof container.setPointerCapture === 'function' && e.pointerId != null) {
          try {
            container.setPointerCapture(e.pointerId);
          } catch (_) {}
        }

        this.handleVolumeMove(e.clientX);

        const onPointerMove = (moveEvt) => {
          if (!this.isDraggingVolume) return;
          if (moveEvt.pointerId != null && this.activeVolumePointerId != null && moveEvt.pointerId !== this.activeVolumePointerId) return;
          this.handleVolumeMove(moveEvt.clientX);
        };

        const onPointerUp = (upEvt) => {
          if (upEvt && upEvt.pointerId != null && this.activeVolumePointerId != null && upEvt.pointerId !== this.activeVolumePointerId) return;

          if (this.isDraggingVolume) {
            this.isDraggingVolume = false;
            container.classList.remove('dragging');

            const pId = (upEvt && upEvt.pointerId != null) ? upEvt.pointerId : this.activeVolumePointerId;
            if (typeof container.releasePointerCapture === 'function' && pId != null) {
              try {
                if (!container.hasPointerCapture || container.hasPointerCapture(pId)) {
                  container.releasePointerCapture(pId);
                }
              } catch (_) {}
            }
            this.activeVolumePointerId = null;

            if (upEvt && upEvt.type !== 'pointercancel' && typeof upEvt.clientX === 'number') {
              this.handleVolumeMove(upEvt.clientX);
            }
          }

          container.removeEventListener('pointermove', onPointerMove);
          container.removeEventListener('pointerup', onPointerUp);
          container.removeEventListener('pointercancel', onPointerUp);
          window.removeEventListener('pointermove', onPointerMove);
          window.removeEventListener('pointerup', onPointerUp);
          window.removeEventListener('pointercancel', onPointerUp);
        };

        container.addEventListener('pointermove', onPointerMove);
        container.addEventListener('pointerup', onPointerUp);
        container.addEventListener('pointercancel', onPointerUp);
        window.addEventListener('pointermove', onPointerMove);
        window.addEventListener('pointerup', onPointerUp);
        window.addEventListener('pointercancel', onPointerUp);
      });

      if (iconBtn) {
        iconBtn.addEventListener('click', () => {
          const app = this.getSonoraApp();
          const isCurrentlyMuted = (audioEl && audioEl.muted) || (app && app.audio && app.audio.masterVolume === 0);
          if (isCurrentlyMuted) {
            if (audioEl) audioEl.muted = false;
            const targetVol = this.lastVolumeBeforeMute > 0 ? this.lastVolumeBeforeMute : 0.8;
            this.setVolume(targetVol, true);
          } else {
            const currentVol = (app && app.audio && app.audio.masterVolume !== undefined)
              ? app.audio.masterVolume
              : (audioEl ? audioEl.volume : 0.8);
            if (currentVol > 0) {
              this.lastVolumeBeforeMute = currentVol;
            }
            if (audioEl) audioEl.muted = true;
            this.setVolume(0, true);
            this.updateVolumeIcon(0, true);
          }
        });
      }

      if (audioEl) {
        audioEl.addEventListener('volumechange', () => {
          if (!this.isDraggingVolume) {
            const app = this.getSonoraApp();
            // Se Web Audio masterGain e attivo, usa masterVolume anziche audioElement.volume fisso a 1.0
            const activeVol = (app && app.audio && app.audio.masterGain && app.audio.masterVolume !== undefined)
              ? app.audio.masterVolume
              : audioEl.volume;
            const currentVol = audioEl.muted ? 0 : activeVol;
            this.setVolume(currentVol, false);
          }
        });
      }

      // Initial volume state: ripristina il volume persistito e applicalo all'audio
      // (prima la UI mostrava 80% mentre l'audio restava al 100%).
      let initialVolume = 0.8;
      try {
        const storedVol = (typeof localStorage !== 'undefined') ? localStorage.getItem('sonora_volume') : null;
        if (storedVol != null) {
          const parsed = parseFloat(storedVol);
          if (!isNaN(parsed)) initialVolume = Math.max(0, Math.min(1, parsed));
        }
      } catch (_) {}
      this.setVolume(initialVolume, true);
    },

    updateVolumeIcon(volume, isMuted) {
      const icon = document.getElementById('volume-icon');
      const iconBtn = document.getElementById('btn-volume-icon');
      if (!icon) return;

      const isSilent = isMuted || volume === 0;
      let iconName = 'volume-2';
      if (isSilent) {
        iconName = 'volume-x';
      } else if (volume < 0.5) {
        iconName = 'volume-1';
      } else {
        iconName = 'volume-2';
      }

      if (icon && typeof icon.setAttribute === 'function') {
        icon.setAttribute('data-lucide', iconName);
      }
      if (iconBtn && typeof iconBtn.setAttribute === 'function') {
        iconBtn.setAttribute('aria-pressed', isSilent ? 'true' : 'false');
        iconBtn.setAttribute('aria-label', isSilent ? 'Attiva audio (M)' : 'Disattiva audio (M)');
      }
      if (this._lastRenderedVolumeIcon !== iconName) {
        this._lastRenderedVolumeIcon = iconName;
        this.syncIcons();
      }
    },

    // =========================================================================
    // 4. DYNAMIC AURORA MESH COLORS (Artwork Sampling + Harmonious Fallback)
    // =========================================================================

    initCoverArtHooks() {
      const coverImg = document.getElementById('bottom-cover-img');
      if (!coverImg) return;

      coverImg.crossOrigin = 'anonymous';

      coverImg.addEventListener('load', () => {
        if (coverImg.src && !coverImg.src.includes('logo.png')) {
          this.extractDominantColorsFromImage(coverImg);
        }
      });

      if (coverImg.complete && coverImg.naturalWidth !== 0 && coverImg.src && !coverImg.src.includes('logo.png')) {
        this.extractDominantColorsFromImage(coverImg);
      }
    },

    extractDominantColorsFromImage(imageSource) {
      if (!imageSource) return null;

      // When passed a URL string: construct Image with crossOrigin strictly set BEFORE src
      if (typeof imageSource === 'string') {
        const ImgClass = (typeof Image !== 'undefined') ? Image : (global.Image || null);
        if (!ImgClass) {
          this.fallbackAuroraFromKey(imageSource);
          return null;
        }
        const img = new ImgClass();
        // CRITICAL: img.crossOrigin = 'anonymous' MUST be set BEFORE assigning img.src
        // to avoid canvas CORS tainting on Deezer / iTunes CDNs
        img.crossOrigin = 'anonymous';
        img.onload = () => {
          this.extractDominantColors(img);
        };
        img.onerror = () => {
          this.fallbackAuroraFromKey(imageSource);
        };
        img.src = imageSource;
        return img;
      }

      // When passed an HTMLImageElement
      const imgElement = imageSource;
      if (!imgElement.crossOrigin) {
        imgElement.crossOrigin = 'anonymous';
      }

      if (imgElement.complete && imgElement.naturalWidth !== 0) {
        this.extractDominantColors(imgElement);
      } else {
        imgElement.addEventListener('load', () => {
          this.extractDominantColors(imgElement);
        }, { once: true });
        imgElement.addEventListener('error', () => {
          this.fallbackAuroraFromKey(imgElement.src || '');
        }, { once: true });
      }

      return imgElement;
    },

    extractDominantColors(imgElement) {
      if (!imgElement) return;
      try {
        if (typeof document === 'undefined') {
          this.fallbackAuroraFromKey(imgElement.src || '');
          return;
        }

        const canvas = document.createElement('canvas');
        if (!canvas || !canvas.getContext) {
          this.fallbackAuroraFromKey(imgElement.src || '');
          return;
        }

        canvas.width = 16;
        canvas.height = 16;
        const ctx = canvas.getContext('2d');
        if (!ctx) {
          this.fallbackAuroraFromKey(imgElement.src || '');
          return;
        }

        ctx.drawImage(imgElement, 0, 0, 16, 16);
        const imgData = ctx.getImageData(0, 0, 16, 16).data;

        let r1 = 0, g1 = 0, b1 = 0, count1 = 0;
        let r2 = 0, g2 = 0, b2 = 0, count2 = 0;

        for (let i = 0; i < imgData.length; i += 16) {
          const r = imgData[i];
          const g = imgData[i + 1];
          const b = imgData[i + 2];
          const brightness = (r * 299 + g * 587 + b * 114) / 1000;
          if (brightness > 30 && brightness < 230) {
            if (i < imgData.length / 2) {
              r1 += r; g1 += g; b1 += b; count1++;
            } else {
              r2 += r; g2 += g; b2 += b; count2++;
            }
          }
        }

        if (count1 === 0 && count2 === 0) {
          // All pixels filtered by brightness (e.g. pure white or pure black artwork)
          this.fallbackAuroraFromKey(imgElement.src || '');
          return;
        }

        if (count1 > 0) {
          r1 = Math.round(r1 / count1);
          g1 = Math.round(g1 / count1);
          b1 = Math.round(b1 / count1);
          if (typeof document !== 'undefined' && document.documentElement) {
            document.documentElement.style.setProperty('--aurora-c1', `rgba(${r1}, ${g1}, ${b1}, 0.28)`);
          }
        }
        if (count2 > 0) {
          r2 = Math.round(r2 / count2);
          g2 = Math.round(g2 / count2);
          b2 = Math.round(b2 / count2);
          if (typeof document !== 'undefined' && document.documentElement) {
            document.documentElement.style.setProperty('--aurora-c2', `rgba(${r2}, ${g2}, ${b2}, 0.24)`);
          }
        } else if (count1 > 0) {
          if (typeof document !== 'undefined' && document.documentElement) {
            document.documentElement.style.setProperty('--aurora-c2', `rgba(${Math.round(r1 * 0.7)}, ${Math.round(g1 * 0.85)}, ${Math.min(255, Math.round(b1 * 1.2))}, 0.24)`);
          }
        }
      } catch (e) {
        // Fallback gracefully on CORS taint or security error: generate deterministic harmonic colors from URL
        this.fallbackAuroraFromKey(imgElement.src || '');
      }
    },

    fallbackAuroraFromKey(key) {
      if (!key) return;
      let hash = 0;
      for (let i = 0; i < key.length; i++) {
        hash = (hash << 5) - hash + key.charCodeAt(i);
        hash |= 0;
      }
      const hue1 = Math.abs(hash) % 360;
      const hue2 = (hue1 + 90) % 360;
      if (typeof document !== 'undefined' && document.documentElement) {
        document.documentElement.style.setProperty('--aurora-c1', `hsla(${hue1}, 75%, 45%, 0.26)`);
        document.documentElement.style.setProperty('--aurora-c2', `hsla(${hue2}, 70%, 40%, 0.22)`);
      }
    },

    // =========================================================================
    // 5. MICRO-INTERACTIONS: HEART BURST & FEEDBACK
    // =========================================================================

    initHeartBurst() {
      const heartBtn = document.getElementById('bottom-heart-btn');
      if (!heartBtn) return;

      heartBtn.addEventListener('click', () => {
        heartBtn.classList.remove('heart-burst');
        void heartBtn.offsetWidth; // Force reflow
        heartBtn.classList.add('heart-burst');
        setTimeout(() => {
          heartBtn.classList.remove('heart-burst');
        }, 450);
      });
    },

    // =========================================================================
    // 6. FFT AUDIO VISUALIZER CANVAS INTEGRATION
    // =========================================================================

    initVisualizerControls() {
      const btnToggle = document.getElementById('btn-visualizer-toggle');
      const hudContainer = document.getElementById('visualizer-hud-container');
      const canvas = document.getElementById('main-fft-canvas');

      if (!btnToggle || !hudContainer || !canvas) return;

      const toggleVis = () => {
        this.isVisualizerOpen = !this.isVisualizerOpen;
        if (this.isVisualizerOpen) {
          hudContainer.classList.remove('hidden');
          btnToggle.classList.add('text-emerald-400');
          const app = this.getSonoraApp();
          if (app && app.audio) {
            app.audio.attachVisualizer(canvas, this.activeVisualizerMode);
          }
        } else {
          hudContainer.classList.add('hidden');
          btnToggle.classList.remove('text-emerald-400');
          const app = this.getSonoraApp();
          if (app && app.audio) {
            if (typeof app.audio.detachVisualizer === 'function') {
              app.audio.detachVisualizer();
            } else if (typeof app.audio.stopVisualizer === 'function') {
              app.audio.stopVisualizer();
            }
          }
        }
      };

      btnToggle.addEventListener('click', toggleVis);

      // Mode toggles
      const btnBars = document.getElementById('btn-vis-mode-bars');
      const btnWave = document.getElementById('btn-vis-mode-wave');

      if (btnBars && btnWave) {
        btnBars.addEventListener('click', () => {
          this.activeVisualizerMode = 'bars';
          btnBars.className = 'fft-mode-btn active';
          btnWave.className = 'fft-mode-btn';
          const app = this.getSonoraApp();
          if (app && app.audio) {
            app.audio.attachVisualizer(canvas, 'bars');
          }
        });

        btnWave.addEventListener('click', () => {
          this.activeVisualizerMode = 'wave';
          btnWave.className = 'fft-mode-btn active';
          btnBars.className = 'fft-mode-btn';
          const app = this.getSonoraApp();
          if (app && app.audio) {
            app.audio.attachVisualizer(canvas, 'wave');
          }
        });
      }
    },

    // =========================================================================
    // 7. KEYBOARD SHORTCUTS & SEARCH QUICK CLEAR
    // =========================================================================

    initSearchShortcuts() {
      const searchInput = document.getElementById('global-search-input');
      const clearBtn = document.getElementById('search-clear-btn');
      const shimmer = document.getElementById('search-loading-shimmer');

      if (searchInput) {
        searchInput.addEventListener('input', (e) => {
          const val = e.target.value.trim();
          if (clearBtn) {
            clearBtn.classList.toggle('hidden', val.length === 0);
          }
          if (shimmer) {
            shimmer.classList.add('active');
            if (this._shimmerTimeout) clearTimeout(this._shimmerTimeout);
            this._shimmerTimeout = setTimeout(() => {
              shimmer.classList.remove('active');
            }, 650);
          }
        });
      }
    },

    clearSearch() {
      const searchInput = document.getElementById('global-search-input');
      const clearBtn = document.getElementById('search-clear-btn');
      const shimmer = document.getElementById('search-loading-shimmer');

      if (searchInput) {
        searchInput.value = '';
        if (clearBtn) clearBtn.classList.add('hidden');
        if (shimmer) shimmer.classList.remove('active');
        searchInput.focus();

        const app = this.getSonoraApp ? this.getSonoraApp() : UIEnhancements.getSonoraApp();
        if (app) {
          app.handleSearchInput('');
        }
      }
    },

    initGlobalKeyboardShortcuts() {
      window.addEventListener('keydown', (e) => {
        const isTyping = e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA';
        const app = UIEnhancements.getSonoraApp();

        // Ctrl+K / Cmd+K -> Focus Search
        if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
          e.preventDefault();
          if (app) app.switchView('search');
          const input = document.getElementById('global-search-input');
          if (input) {
            input.focus();
            input.select();
          }
          return;
        }

        // Escape -> Close TopBar context menu, modals & visualizer
        if (e.key === 'Escape') {
          const menu = document.getElementById('profile-context-menu');
          if (menu && !menu.classList.contains('hidden')) {
            menu.classList.add('hidden');
          }
          const hud = document.getElementById('visualizer-hud-container');
          if (hud && !hud.classList.contains('hidden')) {
            document.getElementById('btn-visualizer-toggle')?.click();
          }
          UIEnhancements.closeCoverLightbox();
          // Chiusura modali da tastiera (accessibilità).
          try {
            if (app) {
              const isOpen = (id) => {
                const el = document.getElementById(id);
                return el && !el.classList.contains('hidden');
              };
              if (isOpen('auth-modal-overlay')) app.closeAuthModal();
              if (isOpen('party-modal-overlay')) app.closePartyModal();
              if (isOpen('playlist-modal-overlay')) app.closePlaylistModal();
              if (isOpen('add-to-playlist-modal-overlay')) app.closeAddToPlaylistModal();
              if (isOpen('sleep-timer-modal')) app.closeSleepTimerModal();
              if (isOpen('equalizer-modal-overlay')) app.closeEqualizerModal();
            }
          } catch (_) {}
          return;
        }

        if (isTyping) return;

        // M -> Mute toggle
        if (e.key.toLowerCase() === 'm') {
          e.preventDefault();
          document.getElementById('btn-volume-icon')?.click();
        }

        // L -> Lyrics toggle
        if (e.key.toLowerCase() === 'l') {
          e.preventDefault();
          if (app) {
            const nextView = app.currentView === 'lyrics' ? 'discover' : 'lyrics';
            app.switchView(nextView);
          }
        }
      });
    },

    // =========================================================================
    // 8. TOPBAR USER PROFILE DROPDOWN (Cubic-Bezier & Light Dismiss)
    // =========================================================================

    initProfileDropdown() {
      const menu = document.getElementById('profile-context-menu');
      const trigger = document.getElementById('btn-topbar-profile');

      if (!menu || !trigger) return;

      // Light dismiss on click outside
      document.addEventListener('mousedown', (e) => {
        if (!menu.classList.contains('hidden')) {
          if (!menu.contains(e.target) && !trigger.contains(e.target)) {
            menu.classList.add('hidden');
          }
        }
      });
    },

    toggleProfileDropdown() {
      const menu = document.getElementById('profile-context-menu');
      if (!menu) return;

      menu.classList.toggle('hidden');

      if (!menu.classList.contains('hidden')) {
        // Update labels with current user
        const userNameEl = document.getElementById('menu-user-display');
        const userTierEl = document.getElementById('menu-user-tier');
        const topbarName = document.getElementById('topbar-user-name');
        const menuLoginBtn = document.getElementById('menu-login-btn');
        const menuAccountBtn = document.getElementById('menu-account-btn');
        const menuEditProfileBtn = document.getElementById('menu-edit-profile-btn');
        const menuDivider = document.getElementById('menu-divider');
        const menuLogoutBtn = document.getElementById('menu-logout-btn');

        const app = this.getSonoraApp ? this.getSonoraApp() : UIEnhancements.getSonoraApp();
        const isAuthed = Boolean(app && app.api && app.api.isAuthenticated() && app.api.user);

        if (menuLoginBtn) menuLoginBtn.classList.toggle('hidden', isAuthed);
        if (menuAccountBtn) menuAccountBtn.classList.toggle('hidden', !isAuthed);
        if (menuEditProfileBtn) menuEditProfileBtn.classList.toggle('hidden', !isAuthed);
        if (menuDivider) menuDivider.classList.toggle('hidden', !isAuthed);
        if (menuLogoutBtn) menuLogoutBtn.classList.toggle('hidden', !isAuthed);

        if (isAuthed) {
          const u = app.api.user;
          const name = u.username || u.displayName || 'Utente Sonora';
          const isPro = Boolean(app.api.isPro ? app.api.isPro() : (u.is_pro || u.isPro || u.account_tier === 'pro' || u.accountTier === 'pro'));
          if (userNameEl) userNameEl.textContent = name;
          if (userTierEl) userTierEl.textContent = isPro ? 'Sonora Pro a Vita 👑' : 'Modalità Free';
          if (topbarName) topbarName.textContent = name;

          if (u.avatar_url) {
            const avatarSrc = u.avatar_url.startsWith('http') ? u.avatar_url : `${app.api.baseUrl || ''}${u.avatar_url.startsWith('/') ? '' : '/'}${u.avatar_url}`;
            const topbarAvatar = document.getElementById('topbar-avatar-img');
            const sidebarAvatar = document.getElementById('sidebar-avatar-img');
            if (topbarAvatar) topbarAvatar.src = avatarSrc;
            if (sidebarAvatar) sidebarAvatar.src = avatarSrc;
          }
        } else {
          if (userNameEl) userNameEl.textContent = 'Ospite Sonora';
          if (userTierEl) userTierEl.textContent = 'Modalità Free';
          if (topbarName) topbarName.textContent = 'Accedi';
        }
        this.syncIcons();
      }
    },

    // =========================================================================
    // 9. SKELETON LOADERS GENERATOR (Zero CLS)
    // =========================================================================

    renderSkeletonRows(containerId, count = 6) {
      const container = document.getElementById(containerId);
      if (!container) return;

      let html = '';
      for (let i = 0; i < count; i++) {
        html += `
          <div class="skeleton-track-row animate-pulse">
            <div class="w-10 h-10 rounded-xl skeleton-shimmer flex-shrink-0"></div>
            <div class="flex-1 space-y-2">
              <div class="h-3.5 w-3/5 rounded-md skeleton-shimmer"></div>
              <div class="h-2.5 w-2/5 rounded-md skeleton-shimmer"></div>
            </div>
            <div class="h-3 w-10 rounded-md skeleton-shimmer"></div>
          </div>
        `;
      }
      container.innerHTML = html;
    },

    // =========================================================================
    // 10. VINYL COVER LIGHTBOX MODAL
    // =========================================================================

    openCoverLightbox() {
      const modal = document.getElementById('cover-lightbox-modal');
      const bottomImg = document.getElementById('bottom-cover-img');
      const lightboxImg = document.getElementById('lightbox-cover-img');
      const lightboxTitle = document.getElementById('lightbox-track-title');
      const lightboxArtist = document.getElementById('lightbox-track-artist');

      const titleEl = document.getElementById('bottom-track-title');
      const artistEl = document.getElementById('bottom-track-artist');

      if (!modal) return;
      if (lightboxImg) lightboxImg.crossOrigin = 'anonymous';
      if (lightboxImg && bottomImg) lightboxImg.src = bottomImg.src;
      if (lightboxTitle && titleEl) lightboxTitle.textContent = titleEl.textContent;
      if (lightboxArtist && artistEl) lightboxArtist.textContent = artistEl.textContent;

      modal.classList.remove('hidden');
    },

    closeCoverLightbox() {
      const modal = document.getElementById('cover-lightbox-modal');
      if (modal) modal.classList.add('hidden');
    }
  };

  // Attach to global window and export
  if (typeof global !== 'undefined') global.UIEnhancements = UIEnhancements;
  if (typeof window !== 'undefined') window.UIEnhancements = UIEnhancements;
  if (typeof globalThis !== 'undefined') globalThis.UIEnhancements = UIEnhancements;
  if (typeof module !== 'undefined' && module.exports) module.exports = { UIEnhancements };

  if (typeof document !== 'undefined') {
    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', () => UIEnhancements.init());
    } else {
      UIEnhancements.init();
    }
  }
})(typeof window !== 'undefined' ? window : (typeof globalThis !== 'undefined' ? globalThis : this));
