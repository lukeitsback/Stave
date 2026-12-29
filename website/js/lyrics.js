/**
 * Sonora Web Player — Synced Lyrics Engine (LRC & Karaoke)
 * File: website/js/lyrics.js
 *
 * Implements millisecond-precision LRC parsing, auto-scroll tracking,
 * interactive click-to-seek, and plain-text lyric fallback.
 * Parity with Sonora Android LyricsCoordinator.
 */

(function (global) {
  'use strict';

  class LyricsEngine {
    constructor() {
      this.rawLyrics = '';
      this.lines = []; // Array of { time: number (seconds), text: string }
      this.metadata = {}; // ti, ar, al, by, offset
      this.offsetMs = 0;
      this.activeIndex = -1;
      this.containerEl = null;
      this.fullscreenContainerEl = null;
      this.isUserScrolling = false;
      this._userScrollTimeout = null;
      this._boundUserInteraction = null;
      this._boundFsInteraction = null;
      this.onLineClick = null; // Callback: (timestampSeconds) => void
      this.onFullscreenLineClick = null; // Callback: (timestampSeconds) => void
      this.onActiveLineChange = null; // Callback: (index, line) => void
      this.manualOffsetMs = 0;
    }

    /**
     * Parses an LRC string, structured JSON array, or lyrics response object.
     * Supports:
     *   - Structured JSON array: [{ timestampMs, timestampSeconds, text }]
     *   - Multiple timestamps per line: [00:12.00][00:24.00]Repetitive chorus
     *   - 2-digit and 3-digit millisecond fractions: [01:23.45], [01:23.456]
     *   - Metadata tags: [ti:Title], [ar:Artist], [al:Album], [offset:+/-500]
     *   - Plain text fallback if no valid timestamps are detected.
     * @param {string|Array|Object} lrcInput Raw LRC string, JSON array, or lyrics response
     * @returns {Array<{time: number, text: string}>}
     */
    parse(lrcInput) {
      this.reset();
      if (!lrcInput) {
        return [];
      }

      // 1. Structured JSON array from backend /api/lyrics: [{ text, timestampMs, timestampSeconds }]
      if (Array.isArray(lrcInput)) {
        this.lines = lrcInput.map((item, idx) => {
          const ms = item.timestampMs !== undefined ? Number(item.timestampMs) : (Number(item.timestampSeconds || 0) * 1000);
          const time = ms > 0 ? (ms / 1000.0) : (idx * 4.5);
          return {
            time: Math.max(0, time + (this.offsetMs / 1000.0) + (this.manualOffsetMs / 1000.0)),
            rawTime: time,
            text: String(item.text || '').trim(),
            isPlainText: ms === 0 && !item.synced
          };
        }).filter(line => line.text.length > 0);
        return this.lines;
      }

      // 2. Response wrapper object containing { lyrics, lrc, syncedLyrics, plainLyrics }
      if (typeof lrcInput === 'object' && lrcInput !== null) {
        if (Array.isArray(lrcInput.lyrics)) {
          return this.parse(lrcInput.lyrics);
        }
        if (typeof lrcInput.lrc === 'string') {
          return this.parse(lrcInput.lrc);
        }
        if (typeof lrcInput.syncedLyrics === 'string') {
          return this.parse(lrcInput.syncedLyrics);
        }
        if (typeof lrcInput.plainLyrics === 'string') {
          return this.parse(lrcInput.plainLyrics);
        }
      }

      if (typeof lrcInput !== 'string') {
        return [];
      }

      const lrcText = lrcInput;
      this.rawLyrics = lrcText;
      const rawLines = lrcText.split(/\r?\n/);
      const parsedLines = [];

      // Regex for timestamps: [mm:ss.xx] or [mm:ss.xxx] or [mm:ss]
      const timeRegex = /\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?\]/g;
      // Regex for metadata tags: [key:value]
      const metaRegex = /^\[([a-zA-Z]+):([^\]]*)\]$/;

      let hasTimestamps = false;

      for (const line of rawLines) {
        const trimmed = line.trim();
        if (!trimmed) continue;

        // Check for metadata tag
        const metaMatch = trimmed.match(metaRegex);
        if (metaMatch && !trimmed.match(timeRegex)) {
          const key = metaMatch[1].toLowerCase();
          const val = metaMatch[2].trim();
          this.metadata[key] = val;
          if (key === 'offset') {
            this.offsetMs = parseInt(val, 10) || 0;
          }
          continue;
        }

        // Check for lyric line with timestamp(s)
        let matches = [];
        let match;
        timeRegex.lastIndex = 0;
        while ((match = timeRegex.exec(trimmed)) !== null) {
          const min = parseInt(match[1], 10);
          const sec = parseInt(match[2], 10);
          let ms = 0;
          if (match[3]) {
            if (match[3].length === 1) ms = parseInt(match[3], 10) * 100;
            else if (match[3].length === 2) ms = parseInt(match[3], 10) * 10;
            else ms = parseInt(match[3].substring(0, 3), 10);
          }
          const totalSeconds = min * 60 + sec + ms / 1000.0;
          matches.push(totalSeconds);
        }

        if (matches.length > 0) {
          hasTimestamps = true;
          const text = trimmed.replace(timeRegex, '').trim();
          for (const time of matches) {
            parsedLines.push({
              time: Math.max(0, time + this.offsetMs / 1000.0 + (this.manualOffsetMs / 1000.0)),
              rawTime: time,
              text
            });
          }
        }
      }

      // If no valid timestamps were found, treat as plain text
      if (!hasTimestamps) {
        for (let i = 0; i < rawLines.length; i++) {
          const text = rawLines[i].trim();
          if (text) {
            parsedLines.push({
              time: i * 5,
              rawTime: i * 5,
              text,
              isPlainText: true
            });
          }
        }
      } else {
        parsedLines.sort((a, b) => a.time - b.time);
      }

      this.lines = parsedLines;
      return this.lines;
    }

    /**
     * Updates manual sync offset (+/- ms) and adjusts all timestamps in-place.
     * @param {number} offsetMs Offset in milliseconds (e.g. +250 or -500)
     */
    setManualOffset(offsetMs) {
      this.manualOffsetMs = Number(offsetMs) || 0;
      if (this.lines && this.lines.length > 0) {
        for (const line of this.lines) {
          const base = line.rawTime !== undefined ? line.rawTime : line.time;
          line.time = Math.max(0, base + (this.offsetMs / 1000.0) + (this.manualOffsetMs / 1000.0));
        }
      }
    }

    /**
     * Resets internal state and parsed lines.
     */
    reset() {
      this.rawLyrics = '';
      this.lines = [];
      this.metadata = {};
      this.offsetMs = 0;
      this.manualOffsetMs = 0;
      this.activeIndex = -1;
      if (this._userScrollTimeout) {
        clearTimeout(this._userScrollTimeout);
        this._userScrollTimeout = null;
      }
      this.isUserScrolling = false;
      if (this.containerEl) {
        this.containerEl.innerHTML = '';
      }
      if (this.fullscreenContainerEl) {
        this.fullscreenContainerEl.innerHTML = '';
      }
    }

    /**
     * Finds the active lyric line index for a given playback position in seconds.
     * Uses binary search for high efficiency.
     * @param {number} currentTimeSeconds
     * @returns {number} Active line index (-1 if before first line or empty)
     */
    findActiveIndex(currentTimeSeconds) {
      if (!this.lines || this.lines.length === 0) return -1;
      if (currentTimeSeconds < this.lines[0].time) return -1;

      let low = 0;
      let high = this.lines.length - 1;
      let best = 0;

      while (low <= high) {
        const mid = Math.floor((low + high) / 2);
        if (this.lines[mid].time <= currentTimeSeconds) {
          best = mid;
          low = mid + 1; // Look for closer line further right
        } else {
          high = mid - 1;
        }
      }

      return best;
    }

    /**
     * Synchronizes current playback timestamp.
     * Updates active class in DOM and triggers smooth auto-scroll.
     * @param {number} currentTimeSeconds
     */
    updateTime(currentTimeSeconds) {
      const newIndex = this.findActiveIndex(currentTimeSeconds);
      if (newIndex !== this.activeIndex) {
        this.activeIndex = newIndex;
        this._updateDOMActiveLine();
        if (this.onActiveLineChange) {
          const activeLine = newIndex >= 0 ? this.lines[newIndex] : null;
          this.onActiveLineChange(newIndex, activeLine);
        }
      }
    }

    _handleUserInteraction() {
      this.isUserScrolling = true;
      if (this._userScrollTimeout) {
        clearTimeout(this._userScrollTimeout);
      }
      this._userScrollTimeout = setTimeout(() => {
        this.isUserScrolling = false;
        this._scrollToActiveLine();
      }, 3500);
    }

    _scrollToActiveLine() {
      if (!this.containerEl || this.activeIndex < 0) return;
      const rows = this.containerEl.querySelectorAll('.lyric-row');
      const activeRow = rows[this.activeIndex];
      if (activeRow && typeof activeRow.scrollIntoView === 'function') {
        activeRow.scrollIntoView({ behavior: 'smooth', block: 'center' });
      }
    }

    /**
     * Binds the engine to a DOM container element and renders all parsed lines.
     * Listens to wheel, touchmove, and pointerdown for dwell timeout (3.5s).
     * @param {HTMLElement} containerEl Container element for lyric rows
     * @param {Function} [onLineClick] Optional callback when user clicks a line: (timeSec) => void
     */
    attachContainer(containerEl, onLineClick) {
      if (this.containerEl && this._boundUserInteraction && typeof this.containerEl.removeEventListener === 'function') {
        this.containerEl.removeEventListener('wheel', this._boundUserInteraction);
        this.containerEl.removeEventListener('touchmove', this._boundUserInteraction);
        this.containerEl.removeEventListener('pointerdown', this._boundUserInteraction);
      }

      this.containerEl = containerEl;
      if (onLineClick) this.onLineClick = onLineClick;

      if (this.containerEl && typeof this.containerEl.addEventListener === 'function') {
        this._boundUserInteraction = () => this._handleUserInteraction();
        this.containerEl.addEventListener('wheel', this._boundUserInteraction, { passive: true });
        this.containerEl.addEventListener('touchmove', this._boundUserInteraction, { passive: true });
        this.containerEl.addEventListener('pointerdown', this._boundUserInteraction, { passive: true });
      }

      this.render();
    }

    /**
     * Renders parsed lyric lines into the container(s).
     */
    render() {
      if (this.containerEl) {
        this.containerEl.innerHTML = '';

        if (this.lines.length === 0) {
          const empty = document.createElement('div');
          empty.className = 'lyrics-empty-state';
          empty.textContent = 'Nessun testo sincronizzato disponibile';
          this.containerEl.appendChild(empty);
        } else {
          const frag = document.createDocumentFragment();
          this.lines.forEach((lineObj, idx) => {
            const row = document.createElement('div');
            row.className = 'lyric-row';
            row.dataset.index = idx;
            row.dataset.time = lineObj.time;

            const textSpan = document.createElement('span');
            textSpan.className = 'lyric-text';
            textSpan.textContent = lineObj.text || '♪';
            row.appendChild(textSpan);

            row.addEventListener('click', () => {
              if (this.onLineClick && !lineObj.isPlainText) {
                this.onLineClick(lineObj.time);
              }
            });

            frag.appendChild(row);
          });
          this.containerEl.appendChild(frag);
        }
      }

      if (this.fullscreenContainerEl) {
        this.renderFullscreen();
      } else {
        this._updateDOMActiveLine();
      }
    }

    /**
     * Binds the fullscreen modal stage container.
     * @param {HTMLElement} containerEl Container element for fullscreen lyric rows
     * @param {Function} [onLineClick] Optional click-to-seek callback
     */
    attachFullscreenContainer(containerEl, onLineClick) {
      if (this.fullscreenContainerEl && this._boundFsInteraction && typeof this.fullscreenContainerEl.removeEventListener === 'function') {
        this.fullscreenContainerEl.removeEventListener('wheel', this._boundFsInteraction);
        this.fullscreenContainerEl.removeEventListener('touchmove', this._boundFsInteraction);
        this.fullscreenContainerEl.removeEventListener('pointerdown', this._boundFsInteraction);
      }

      this.fullscreenContainerEl = containerEl;
      if (onLineClick) this.onFullscreenLineClick = onLineClick;

      if (this.fullscreenContainerEl && typeof this.fullscreenContainerEl.addEventListener === 'function') {
        this._boundFsInteraction = () => this._handleUserInteraction();
        this.fullscreenContainerEl.addEventListener('wheel', this._boundFsInteraction, { passive: true });
        this.fullscreenContainerEl.addEventListener('touchmove', this._boundFsInteraction, { passive: true });
        this.fullscreenContainerEl.addEventListener('pointerdown', this._boundFsInteraction, { passive: true });
      }

      this.renderFullscreen();
    }

    /**
     * Renders parsed lyric lines into the fullscreen modal container.
     */
    renderFullscreen() {
      if (!this.fullscreenContainerEl) return;
      this.fullscreenContainerEl.innerHTML = '';

      if (this.lines.length === 0) {
        const empty = document.createElement('div');
        empty.className = 'lyrics-empty-state text-lg font-bold text-white/40 py-20';
        empty.textContent = 'Nessun testo sincronizzato disponibile per questo brano';
        this.fullscreenContainerEl.appendChild(empty);
        return;
      }

      const frag = document.createDocumentFragment();

      this.lines.forEach((lineObj, idx) => {
        const row = document.createElement('div');
        row.className = 'lyric-row';
        row.dataset.index = idx;
        row.dataset.time = lineObj.time;

        const textSpan = document.createElement('span');
        textSpan.className = 'lyric-text';
        textSpan.textContent = lineObj.text || '♪';
        row.appendChild(textSpan);

        row.addEventListener('click', () => {
          const cb = this.onFullscreenLineClick || this.onLineClick;
          if (cb && !lineObj.isPlainText) {
            cb(lineObj.time);
          }
        });

        frag.appendChild(row);
      });

      this.fullscreenContainerEl.appendChild(frag);
      this._updateDOMActiveLine();
    }

    /**
     * Updates CSS classes and auto-scrolls to the active lyric row across all attached containers.
     * Respects 3.5s dwell timeout during user interaction.
     */
    _updateDOMActiveLine() {
      const updateContainer = (container) => {
        if (!container) return;
        const rows = container.querySelectorAll('.lyric-row');
        rows.forEach((row, i) => {
          if (i === this.activeIndex) {
            if (!row.classList.contains('active')) {
              row.classList.add('active');
              row.classList.remove('passed');
              if (!this.isUserScrolling && typeof row.scrollIntoView === 'function') {
                row.scrollIntoView({ behavior: 'smooth', block: 'center' });
              }
            }
          } else if (i < this.activeIndex) {
            row.classList.remove('active');
            row.classList.add('passed');
          } else {
            row.classList.remove('active');
            row.classList.remove('passed');
          }
        });
      };

      updateContainer(this.containerEl);
      updateContainer(this.fullscreenContainerEl);
    }
  }

  // Export module
  const exportObj = { LyricsEngine };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = exportObj;
  }
  if (typeof global !== 'undefined') {
    global.LyricsEngine = LyricsEngine;
  }
})(typeof window !== 'undefined' ? window : globalThis);
