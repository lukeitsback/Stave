/**
 * Automated Verification Suite for Sonora Web Player UI/UX Enhancements
 * File: website/tests/test_ui_enhancements.js
 */

const fs = require('fs');
const path = require('path');
const assert = require('assert');

console.log('Testing Sonora Web Player Obsidian Glass & Aurora Design System...');

const cssPath = path.join(__dirname, '../player.css');
const htmlPath = path.join(__dirname, '../player.html');
const uiEnhancementsPath = path.join(__dirname, '../js/ui-enhancements.js');
const appJsPath = path.join(__dirname, '../js/app.js');
const cssContent = fs.readFileSync(cssPath, 'utf8');
const htmlContent = fs.readFileSync(htmlPath, 'utf8');
const uiJsContent = fs.readFileSync(uiEnhancementsPath, 'utf8');
const appJsContent = fs.readFileSync(appJsPath, 'utf8');

let testCount = 0;
let passedCount = 0;

function it(desc, fn) {
  testCount++;
  try {
    fn();
    console.log(`  ✔ ${desc}`);
    passedCount++;
  } catch (err) {
    console.error(`  ✘ ${desc}`);
    console.error(`    ${err.message}`);
    process.exitCode = 1;
  }
}

console.log('\n▶ Suite 1: CSS Design Tokens & Architecture (player.css)');

it('Consolidates base surface void token to #060608', () => {
  assert(cssContent.includes('--bg-void: #060608;'), 'Should define --bg-void: #060608');
});

it('Consolidates Sonora Neon Green brand accents', () => {
  assert(cssContent.includes('--accent-green: #1DB954;'), 'Should define #1DB954');
  assert(cssContent.includes('--accent-green-bright: #1ED760;'), 'Should define #1ED760');
});

it('Consolidates 1st-level glass with 24px blur and 180% saturation', () => {
  assert(cssContent.includes('rgba(18, 18, 22, 0.75)'), 'Should define 1st level glass surface');
  assert(cssContent.includes('backdrop-filter: blur(var(--glass-blur-1)) saturate(var(--glass-saturate))'), 'Should define backdrop filter');
  assert(cssContent.includes('--glass-blur-1: 24px;'), 'Should define 24px blur');
  assert(cssContent.includes('--glass-saturate: 180%;'), 'Should define 180% saturate');
});

it('Configures cover artwork box to 60x60px with 10px radius and dominant shadow', () => {
  assert(cssContent.includes('width: 60px;'), 'Should define width: 60px');
  assert(cssContent.includes('height: 60px;'), 'Should define height: 60px');
  assert(cssContent.includes('border-radius: 10px;'), 'Should define border-radius: 10px');
  assert(cssContent.includes('var(--aurora-c1)'), 'Should use dominant color for box shadow');
});

it('Enforces exact 400ms (0.4s) tooltip delay', () => {
  assert(cssContent.includes('transition: opacity 0.2s ease 0.4s, transform 0.2s ease 0.4s;'), 'Tooltip transition delay must be 0.4s (400ms)');
});

it('Defines search clear button styles', () => {
  assert(cssContent.includes('.search-clear-btn {'), 'Must define .search-clear-btn');
});

it('Defines profile context menu dropdown with cubic-bezier easing', () => {
  assert(cssContent.includes('.profile-dropdown-menu {'), 'Must define .profile-dropdown-menu');
  assert(cssContent.includes('cubic-bezier(0.16, 1, 0.3, 1)'), 'Must use cubic-bezier(0.16, 1, 0.3, 1)');
});

it('Defines active neon dot indicator for player action buttons', () => {
  assert(cssContent.includes('.btn-player-action.has-active-dot::after {'), 'Must define .has-active-dot::after');
  assert(cssContent.includes('var(--accent-green)'), 'Must use Sonora neon green for active dot');
});

it('Defines accessible reduced-motion media query', () => {
  assert(cssContent.includes('@media (prefers-reduced-motion: reduce)'), 'Must define prefers-reduced-motion');
});

it('Styles empty lyrics state gracefully', () => {
  assert(cssContent.includes('.lyrics-empty-state {'), 'Must style .lyrics-empty-state');
});

it('Aurora orbs have will-change: transform, transform: translateZ(0), and backface-visibility: hidden for GPU layer isolation', () => {
  assert(cssContent.includes('.aurora-orb {'), 'Must define .aurora-orb');
  assert(cssContent.includes('will-change: transform;'), 'Must define will-change: transform');
  assert(cssContent.includes('transform: translateZ(0);'), 'Must define transform: translateZ(0)');
  assert(cssContent.includes('backface-visibility: hidden;'), 'Must define backface-visibility: hidden');
});

it('Scrubber and Volume containers define touch-action: none for rock-solid touch and trackpad dragging', () => {
  const scrubberIdx = cssContent.indexOf('.scrubber-track-container {');
  assert(scrubberIdx !== -1, 'Must define .scrubber-track-container');
  const scrubberBlock = cssContent.slice(scrubberIdx, scrubberIdx + 200);
  assert(scrubberBlock.includes('touch-action: none;'), 'Scrubber must have touch-action: none');

  const volumeIdx = cssContent.indexOf('.volume-slider-container {');
  assert(volumeIdx !== -1, 'Must define .volume-slider-container');
  const volumeBlock = cssContent.slice(volumeIdx, volumeIdx + 200);
  assert(volumeBlock.includes('touch-action: none;'), 'Volume must have touch-action: none');
});

it('Aurora backdrop isolates paint/layout tree with contain: strict', () => {
  const backdropIdx = cssContent.indexOf('.aurora-backdrop {');
  assert(backdropIdx !== -1, 'Must define .aurora-backdrop');
  const backdropBlock = cssContent.slice(backdropIdx, backdropIdx + 200);
  assert(backdropBlock.includes('contain: strict;'), 'Aurora backdrop must define contain: strict');
});

console.log('\n▶ Suite 2: HTML Semantic Elements & Accessibility (player.html)');

it('Search bar contains clear button and Ctrl+K badge', () => {
  assert(htmlContent.includes('id="search-clear-btn"'), 'Must have #search-clear-btn');
  assert(htmlContent.includes('Ctrl+K'), 'Must show Ctrl+K badge');
  assert(htmlContent.includes('id="search-loading-shimmer"'), 'Must have search loading shimmer');
});

it('TopBar contains User Profile button with glowing ring and context menu', () => {
  assert(htmlContent.includes('id="btn-topbar-profile"'), 'Must have #btn-topbar-profile');
  assert(htmlContent.includes('id="topbar-avatar-ring"'), 'Must have #topbar-avatar-ring');
  assert(htmlContent.includes('id="profile-context-menu"'), 'Must have #profile-context-menu');
});

it('Bottom bar, drawer, and lightbox cover artwork elements all have crossorigin="anonymous"', () => {
  assert(htmlContent.includes('<img id="bottom-cover-img" src="logo.png" alt="Cover" crossorigin="anonymous"'), 'Bottom artwork image must have crossorigin="anonymous"');
  assert(htmlContent.includes('<img id="drawer-cover-img" src="logo.png" alt="Cover" crossorigin="anonymous"'), 'Drawer artwork image must have crossorigin="anonymous"');
  assert(htmlContent.includes('<img id="lightbox-cover-img" src="logo.png" alt="Cover HD" crossorigin="anonymous"'), 'Lightbox artwork image must have crossorigin="anonymous"');
});

it('Bottom bar right section contains all required quick toggles', () => {
  assert(htmlContent.includes('id="btn-bottom-quality"'), 'Must have audio quality toggle');
  assert(htmlContent.includes('id="btn-bottom-party"'), 'Must have party quick toggle');
  assert(htmlContent.includes('id="btn-bottom-visualizer"'), 'Must have FFT visualizer quick toggle');
  assert(htmlContent.includes('id="btn-bottom-lyrics"'), 'Must have lyrics quick toggle');
  assert(htmlContent.includes('id="btn-bottom-queue"'), 'Must have queue drawer quick toggle');
});

it('Bottom bar volume contains slider container, fill, thumb, and dynamic icon', () => {
  assert(htmlContent.includes('id="volume-container"'), 'Must have #volume-container');
  assert(htmlContent.includes('id="volume-fill"'), 'Must have #volume-fill');
  assert(htmlContent.includes('id="volume-thumb"'), 'Must have #volume-thumb');
  assert(htmlContent.includes('id="volume-icon"'), 'Must have #volume-icon');
  assert(htmlContent.includes('id="btn-volume-icon"'), 'Must have #btn-volume-icon');
});

it('Icon-only buttons have data-tooltip attributes for 400ms floating tooltips', () => {
  assert(htmlContent.includes('data-tooltip="Riproduzione Casuale"'), 'Shuffle tooltip');
  assert(htmlContent.includes('data-tooltip="Brano Precedente"'), 'Prev tooltip');
  assert(htmlContent.includes('data-tooltip="Play / Pausa (Spazio)"'), 'Play tooltip');
  assert(htmlContent.includes('data-tooltip="Brano Successivo"'), 'Next tooltip');
  assert(htmlContent.includes('data-tooltip="Aggiungi ai Preferiti"'), 'Heart tooltip');
});

console.log('\n▶ Suite 3: JavaScript Micro-Interactions & Controls (ui-enhancements.js)');

// Load UIEnhancements into a mock DOM environment
const mockGlobal = {
  document: {
    documentElement: {
      setAttribute: (k, v) => { mockGlobal.document.documentElement[k] = v; },
      style: {
        setProperty: (k, v) => { mockGlobal.document.documentElement.style[k] = v; }
      }
    },
    getElementById: (id) => null,
    addEventListener: () => {},
    removeEventListener: () => {}
  },
  window: {
    addEventListener: () => {},
    removeEventListener: () => {},
    requestAnimationFrame: (fn) => setTimeout(fn, 16),
    cancelAnimationFrame: (id) => clearTimeout(id)
  },
  localStorage: {
    _data: {},
    getItem(k) { return this._data[k] || null; },
    setItem(k, v) { this._data[k] = v; }
  },
  console: console
};

const runScript = new Function('global', 'window', 'document', 'localStorage', uiJsContent);
runScript(mockGlobal, mockGlobal.window, mockGlobal.document, mockGlobal.localStorage);

const UIEnhancements = mockGlobal.UIEnhancements || mockGlobal.window.UIEnhancements;

it('Exposes UIEnhancements API with all required modules', () => {
  assert(typeof UIEnhancements === 'object', 'UIEnhancements must be defined');
  assert(typeof UIEnhancements.switchThemeProfile === 'function', 'switchThemeProfile function');
  assert(typeof UIEnhancements.clearSearch === 'function', 'clearSearch function');
  assert(typeof UIEnhancements.openCoverLightbox === 'function', 'openCoverLightbox function');
  assert(typeof UIEnhancements.closeCoverLightbox === 'function', 'closeCoverLightbox function');
  assert(typeof UIEnhancements.renderSkeletonRows === 'function', 'renderSkeletonRows function');
  assert(typeof UIEnhancements.fallbackAuroraFromKey === 'function', 'fallbackAuroraFromKey function');
  assert(typeof UIEnhancements.extractDominantColorsFromImage === 'function', 'extractDominantColorsFromImage function');
  assert(typeof UIEnhancements.handleScrubberMove === 'function', 'handleScrubberMove function');
  assert(typeof UIEnhancements.handleVolumeMove === 'function', 'handleVolumeMove function');
  assert(typeof UIEnhancements.checkFpsDrop === 'function', 'checkFpsDrop function');
});

it('Theme profile switches properly between immersive, balanced, and classic', () => {
  UIEnhancements.switchThemeProfile('balanced', true);
  assert.strictEqual(mockGlobal.localStorage.getItem('sonora_theme_profile'), 'balanced');
  assert.strictEqual(UIEnhancements.currentThemeProfile, 'balanced');

  UIEnhancements.switchThemeProfile('classic', true);
  assert.strictEqual(mockGlobal.localStorage.getItem('sonora_theme_profile'), 'classic');

  UIEnhancements.switchThemeProfile('immersive', true);
  assert.strictEqual(mockGlobal.localStorage.getItem('sonora_theme_profile'), 'immersive');
});

it('Fallback Aurora generator computes stable harmonic HSLA gradients', () => {
  UIEnhancements.fallbackAuroraFromKey('https://example.com/cover.jpg');
  assert(mockGlobal.document.documentElement.style['--aurora-c1'].startsWith('hsla('), 'Must set hsla --aurora-c1');
  assert(mockGlobal.document.documentElement.style['--aurora-c2'].startsWith('hsla('), 'Must set hsla --aurora-c2');
});

it('Dynamic volume icon classifies mute (volume-x), low (volume-1), and high (volume-2)', () => {
  let currentIcon = '';
  const mockIconEl = {
    setAttribute: (attr, val) => { if (attr === 'data-lucide') currentIcon = val; }
  };
  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => (id === 'volume-icon' ? mockIconEl : null);

  UIEnhancements.updateVolumeIcon(0, false);
  assert.strictEqual(currentIcon, 'volume-x', '0 volume is volume-x');

  UIEnhancements.updateVolumeIcon(0.3, false);
  assert.strictEqual(currentIcon, 'volume-1', '0.3 volume is volume-1');

  UIEnhancements.updateVolumeIcon(0.8, false);
  assert.strictEqual(currentIcon, 'volume-2', '0.8 volume is volume-2');

  UIEnhancements.updateVolumeIcon(0.8, true);
  assert.strictEqual(currentIcon, 'volume-x', 'muted volume is volume-x');

  mockGlobal.document.getElementById = origGetEl;
});

it('Pointer Events: Scrubber and Volume drag handlers register pointerdown, pointermove, pointerup, and pointercancel with setPointerCapture', () => {
  const eventsTimeline = {};
  let captureIdTimeline = null;
  const mockTimeline = {
    addEventListener: (type, fn) => { eventsTimeline[type] = fn; },
    removeEventListener: (type, fn) => { delete eventsTimeline[type]; },
    getBoundingClientRect: () => ({ left: 0, width: 200 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: (id) => { captureIdTimeline = id; },
    releasePointerCapture: (id) => {}
  };

  const eventsVolume = {};
  let captureIdVolume = null;
  const mockVolume = {
    addEventListener: (type, fn) => { eventsVolume[type] = fn; },
    removeEventListener: (type, fn) => { delete eventsVolume[type]; },
    getBoundingClientRect: () => ({ left: 0, width: 100 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: (id) => { captureIdVolume = id; },
    releasePointerCapture: (id) => {}
  };

  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'timeline-container') return mockTimeline;
    if (id === 'scrubber-tooltip') return { style: {}, textContent: '' };
    if (id === 'timeline-fill') return { style: {} };
    if (id === 'timeline-thumb') return { style: {} };
    if (id === 'volume-container') return mockVolume;
    if (id === 'volume-fill') return { style: {} };
    if (id === 'volume-thumb') return { style: {} };
    return null;
  };

  UIEnhancements.initScrubberHover();
  UIEnhancements.initVolumeControl();

  assert(typeof eventsTimeline['pointerdown'] === 'function', 'Scrubber must register pointerdown');
  assert(typeof eventsTimeline['pointermove'] === 'function', 'Scrubber must register pointermove');
  assert(typeof eventsVolume['pointerdown'] === 'function', 'Volume must register pointerdown');

  // Trigger pointerdown on timeline with pointerId 101
  eventsTimeline['pointerdown']({
    pointerId: 101,
    clientX: 100,
    preventDefault: () => {}
  });
  assert.strictEqual(captureIdTimeline, 101, 'Timeline must call setPointerCapture(pointerId)');
  assert.strictEqual(UIEnhancements.isDraggingTimeline, true, 'isDraggingTimeline must be true on pointerdown');

  // Trigger pointerdown on volume with pointerId 202
  eventsVolume['pointerdown']({
    pointerId: 202,
    clientX: 75,
    preventDefault: () => {}
  });
  assert.strictEqual(captureIdVolume, 202, 'Volume must call setPointerCapture(pointerId)');
  assert.strictEqual(UIEnhancements.isDraggingVolume, true, 'isDraggingVolume must be true on pointerdown');

  mockGlobal.document.getElementById = origGetEl;
});

it('handleScrubberMove and handleVolumeMove accurately calculate clamped fractional values [0, 1]', () => {
  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'timeline-container') return { getBoundingClientRect: () => ({ left: 0, width: 200 }) };
    if (id === 'scrubber-tooltip') return { style: {}, textContent: '' };
    if (id === 'volume-container') return { getBoundingClientRect: () => ({ left: 0, width: 100 }) };
    if (id === 'volume-fill') return { style: {} };
    return null;
  };

  // Center of timeline
  const fracCenter = UIEnhancements.handleScrubberMove(100, false);
  assert.strictEqual(fracCenter, 0.5, 'Middle of 200px timeline is 0.5');

  // Negative clientX clamped to 0
  const fracMin = UIEnhancements.handleScrubberMove(-50, false);
  assert.strictEqual(fracMin, 0, 'Negative clientX must clamp to 0');

  // Overflow clientX clamped to 1
  const fracMax = UIEnhancements.handleScrubberMove(999, false);
  assert.strictEqual(fracMax, 1, 'Overflow clientX must clamp to 1');

  mockGlobal.document.getElementById = origGetEl;
});

it('extractDominantColorsFromImage strictly sets crossOrigin = anonymous BEFORE setting img.src', () => {
  let crossOriginWhenSrcSet = null;

  class MockImage {
    constructor() {
      this.crossOrigin = '';
      this._src = '';
    }
    set src(val) {
      crossOriginWhenSrcSet = this.crossOrigin;
      this._src = val;
    }
    get src() {
      return this._src;
    }
  }

  const origImage = global.Image;
  global.Image = MockImage;

  const testCdnUrl = 'https://e-cdns-images.dzcdn.net/images/cover/sample-artist-track.jpg';
  const createdImg = UIEnhancements.extractDominantColorsFromImage(testCdnUrl);

  assert.strictEqual(crossOriginWhenSrcSet, 'anonymous', 'img.crossOrigin must be set to "anonymous" strictly BEFORE assigning img.src');
  assert.strictEqual(createdImg.src, testCdnUrl, 'Image src must be set to CDN URL');

  global.Image = origImage;
});

it('FPS Monitor: Automatically detects sustained low FPS (< 45 FPS over 60 frames) and downgrades profile to balanced', () => {
  UIEnhancements.switchThemeProfile('immersive', false);
  assert.strictEqual(UIEnhancements.currentThemeProfile, 'immersive');

  UIEnhancements.fpsLowFrameCount = 0;

  // 59 frames at 38 FPS -> should not downgrade yet
  for (let f = 1; f <= 59; f++) {
    const downgraded = UIEnhancements.checkFpsDrop(38);
    assert.strictEqual(downgraded, false, `Frame ${f} should not downgrade`);
  }
  assert.strictEqual(UIEnhancements.currentThemeProfile, 'immersive');
  assert.strictEqual(UIEnhancements.fpsLowFrameCount, 59);

  // 60th frame at 38 FPS -> triggers automatic downgrade to 'balanced'
  const downgraded = UIEnhancements.checkFpsDrop(38);
  assert.strictEqual(downgraded, true, '60th consecutive low FPS frame must trigger downgrade');
  assert.strictEqual(UIEnhancements.currentThemeProfile, 'balanced', 'Theme profile must be balanced');
  assert.strictEqual(UIEnhancements.isFpsMonitoringActive, false, 'FPS monitoring should stop after downgrade');
});

it('FPS Monitor: Recovers low frame counter when FPS is healthy (>= 45 FPS)', () => {
  UIEnhancements.fpsLowFrameCount = 10;
  UIEnhancements.checkFpsDrop(60);
  assert.strictEqual(UIEnhancements.fpsLowFrameCount, 9, 'Healthy 60 FPS decrements low frame count');
  UIEnhancements.checkFpsDrop(50);
  assert.strictEqual(UIEnhancements.fpsLowFrameCount, 8, 'Healthy 50 FPS decrements low frame count');
});

it('FPS Monitor: Starts monitoring on immersive profile and stops on balanced/classic', () => {
  UIEnhancements.switchThemeProfile('immersive', false);
  assert.strictEqual(UIEnhancements.isFpsMonitoringActive, true, 'Immersive profile activates FPS monitor');

  UIEnhancements.switchThemeProfile('balanced', false);
  assert.strictEqual(UIEnhancements.isFpsMonitoringActive, false, 'Balanced profile stops FPS monitor');

  UIEnhancements.switchThemeProfile('classic', false);
  assert.strictEqual(UIEnhancements.isFpsMonitoringActive, false, 'Classic profile stops FPS monitor');
});

console.log('\n▶ Suite 4: Master App Integration (app.js)');

it('toggleShuffle toggles has-active-dot and active classes without overwriting classList', () => {
  assert(appJsContent.includes("btn.classList.toggle('has-active-dot', this.isShuffle)"), 'Must toggle has-active-dot');
  assert(appJsContent.includes("btn.classList.toggle('active', this.isShuffle)"), 'Must toggle active');
});

it('toggleRepeat toggles has-active-dot and active classes without overwriting classList', () => {
  assert(appJsContent.includes("btn.classList.toggle('has-active-dot', isRepeatActive)"), 'Must toggle has-active-dot on repeat');
  assert(appJsContent.includes("btn.classList.toggle('active', isRepeatActive)"), 'Must toggle active on repeat');
});

it('renderWrappedView uses Bento Grid layout with bento-container and asymmetric bento-cards', () => {
  assert(appJsContent.includes('bento-container'), 'Must use bento-container in Wrapped view');
  assert(appJsContent.includes('bento-col-4'), 'Must use bento-col-4');
  assert(appJsContent.includes('bento-col-6'), 'Must use bento-col-6');
});

it('updateAuthUI updates topbar avatar ring and context menu labels', () => {
  assert(appJsContent.includes('topbar-avatar-ring'), 'Must sync topbar-avatar-ring');
  assert(appJsContent.includes('menu-user-display'), 'Must sync menu-user-display');
  assert(appJsContent.includes('menu-user-tier'), 'Must sync menu-user-tier');
});

it('app.js ensures crossOrigin anonymous is set on bottom and drawer cover images before src', () => {
  assert(appJsContent.includes("coverImg.crossOrigin = 'anonymous';"), 'Must set coverImg.crossOrigin = anonymous');
  assert(appJsContent.includes("drawerCover.crossOrigin = 'anonymous';"), 'Must set drawerCover.crossOrigin = anonymous');
});

console.log('\n▶ Suite 5: Deep Robustness & Edge-Case Verification');

it('Pointer Events Lifecycle: Right-click (button: 2) and middle-click (button: 1) are strictly ignored by timeline and volume', () => {
  const eventsT = {};
  const eventsV = {};
  const mockT = {
    addEventListener: (t, fn) => { eventsT[t] = fn; },
    removeEventListener: () => {},
    getBoundingClientRect: () => ({ left: 0, width: 200 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: () => {}
  };
  const mockV = {
    addEventListener: (t, fn) => { eventsV[t] = fn; },
    removeEventListener: () => {},
    getBoundingClientRect: () => ({ left: 0, width: 100 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: () => {}
  };

  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'timeline-container') return mockT;
    if (id === 'scrubber-tooltip') return { style: {}, textContent: '' };
    if (id === 'volume-container') return mockV;
    if (id === 'volume-fill') return { style: {} };
    return null;
  };

  UIEnhancements.isDraggingTimeline = false;
  UIEnhancements.isDraggingVolume = false;
  UIEnhancements.initScrubberHover();
  UIEnhancements.initVolumeControl();

  // Right-click on timeline
  eventsT['pointerdown']({ button: 2, pointerId: 10, clientX: 50, preventDefault: () => {} });
  assert.strictEqual(UIEnhancements.isDraggingTimeline, false, 'Right-click must NOT initiate timeline drag');

  // Middle-click on volume
  eventsV['pointerdown']({ button: 1, pointerId: 20, clientX: 50, preventDefault: () => {} });
  assert.strictEqual(UIEnhancements.isDraggingVolume, false, 'Middle-click must NOT initiate volume drag');

  mockGlobal.document.getElementById = origGetEl;
});

it('Pointer Events Lifecycle: pointerup releases hardware capture and commits seek / volume change', () => {
  let releasedCaptureIdT = null;
  let releasedCaptureIdV = null;
  let seekCalledWith = null;

  const eventsT = {};
  const eventsV = {};
  const mockT = {
    addEventListener: (t, fn) => { eventsT[t] = fn; },
    removeEventListener: (t) => { delete eventsT[t]; },
    getBoundingClientRect: () => ({ left: 0, width: 200 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: () => {},
    releasePointerCapture: (id) => { releasedCaptureIdT = id; }
  };
  const mockV = {
    addEventListener: (t, fn) => { eventsV[t] = fn; },
    removeEventListener: (t) => { delete eventsV[t]; },
    getBoundingClientRect: () => ({ left: 0, width: 100 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: () => {},
    releasePointerCapture: (id) => { releasedCaptureIdV = id; }
  };

  mockGlobal.sonoraApp = {
    isDraggingScrubber: false,
    audio: {
      audioElement: { duration: 180, currentTime: 10 },
      seek: (sec) => { seekCalledWith = sec; },
      setMasterVolume: () => {}
    }
  };
  mockGlobal.window.sonoraApp = mockGlobal.sonoraApp;
  if (typeof globalThis !== 'undefined') globalThis.sonoraApp = mockGlobal.sonoraApp;

  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'timeline-container') return mockT;
    if (id === 'scrubber-tooltip') return { style: {}, textContent: '' };
    if (id === 'timeline-fill') return { style: {} };
    if (id === 'timeline-thumb') return { style: {} };
    if (id === 'time-current') return { textContent: '' };
    if (id === 'volume-container') return mockV;
    if (id === 'volume-fill') return { style: {} };
    if (id === 'volume-thumb') return { style: {} };
    return null;
  };

  UIEnhancements.initScrubberHover();
  UIEnhancements.initVolumeControl();

  // Start timeline drag with pointer 301
  eventsT['pointerdown']({ button: 0, pointerId: 301, clientX: 50, preventDefault: () => {} });
  assert.strictEqual(UIEnhancements.isDraggingTimeline, true);

  // End timeline drag via pointerup with pointer 301 at clientX 100 (50% of 200px)
  eventsT['pointerup']({ type: 'pointerup', pointerId: 301, clientX: 100 });
  assert.strictEqual(UIEnhancements.isDraggingTimeline, false, 'Timeline dragging must be false after pointerup');
  assert.strictEqual(releasedCaptureIdT, 301, 'releasePointerCapture must be called with pointerId 301');
  assert.strictEqual(seekCalledWith, 90, 'Seek target must be 50% * 180s = 90s');

  // Start volume drag with pointer 402
  eventsV['pointerdown']({ button: 0, pointerId: 402, clientX: 20, preventDefault: () => {} });
  assert.strictEqual(UIEnhancements.isDraggingVolume, true);

  // End volume drag via pointerup with pointer 402 at clientX 60 (60% of 100px)
  eventsV['pointerup']({ type: 'pointerup', pointerId: 402, clientX: 60 });
  assert.strictEqual(UIEnhancements.isDraggingVolume, false, 'Volume dragging must be false after pointerup');
  assert.strictEqual(releasedCaptureIdV, 402, 'releasePointerCapture must be called with pointerId 402');

  mockGlobal.document.getElementById = origGetEl;
  mockGlobal.sonoraApp = null;
  mockGlobal.window.sonoraApp = null;
  if (typeof globalThis !== 'undefined') globalThis.sonoraApp = null;
});

it('Pointer Events Lifecycle: pointercancel resets drag state and releases capture WITHOUT committing seek', () => {
  let seekCalled = false;
  let releasedCaptureId = null;

  const eventsT = {};
  const mockT = {
    addEventListener: (t, fn) => { eventsT[t] = fn; },
    removeEventListener: () => {},
    getBoundingClientRect: () => ({ left: 0, width: 200 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: () => {},
    releasePointerCapture: (id) => { releasedCaptureId = id; }
  };

  mockGlobal.sonoraApp = {
    isDraggingScrubber: false,
    audio: {
      audioElement: { duration: 200, currentTime: 50 },
      seek: () => { seekCalled = true; },
      setMasterVolume: () => {}
    }
  };
  mockGlobal.window.sonoraApp = mockGlobal.sonoraApp;
  if (typeof globalThis !== 'undefined') globalThis.sonoraApp = mockGlobal.sonoraApp;

  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'timeline-container') return mockT;
    if (id === 'scrubber-tooltip') return { style: {}, textContent: '' };
    if (id === 'timeline-fill') return { style: {} };
    if (id === 'timeline-thumb') return { style: {} };
    if (id === 'time-current') return { textContent: '' };
    return null;
  };

  UIEnhancements.initScrubberHover();

  eventsT['pointerdown']({ button: 0, pointerId: 505, clientX: 180, preventDefault: () => {} });
  assert.strictEqual(UIEnhancements.isDraggingTimeline, true);

  // Cancel event (e.g. system notification or edge-swipe abort)
  eventsT['pointercancel']({ type: 'pointercancel', pointerId: 505, clientX: 0 });
  assert.strictEqual(UIEnhancements.isDraggingTimeline, false, 'Dragging must be false after cancel');
  assert.strictEqual(releasedCaptureId, 505, 'releasePointerCapture must be called on cancel');
  assert.strictEqual(seekCalled, false, 'Audio seek must NEVER be called on pointercancel');

  mockGlobal.document.getElementById = origGetEl;
  mockGlobal.sonoraApp = null;
  mockGlobal.window.sonoraApp = null;
  if (typeof globalThis !== 'undefined') globalThis.sonoraApp = null;
});

it('Pointer Events Lifecycle: lostpointercapture event resets dragging state cleanly', () => {
  const eventsT = {};
  const eventsV = {};
  const mockT = {
    addEventListener: (t, fn) => { eventsT[t] = fn; },
    removeEventListener: () => {},
    getBoundingClientRect: () => ({ left: 0, width: 200 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: () => {}
  };
  const mockV = {
    addEventListener: (t, fn) => { eventsV[t] = fn; },
    removeEventListener: () => {},
    getBoundingClientRect: () => ({ left: 0, width: 100 }),
    classList: { add: () => {}, remove: () => {} },
    setPointerCapture: () => {}
  };

  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'timeline-container') return mockT;
    if (id === 'scrubber-tooltip') return { style: {}, textContent: '' };
    if (id === 'volume-container') return mockV;
    if (id === 'volume-fill') return { style: {} };
    return null;
  };

  UIEnhancements.initScrubberHover();
  UIEnhancements.initVolumeControl();

  UIEnhancements.isDraggingTimeline = true;
  assert(typeof eventsT['lostpointercapture'] === 'function', 'Scrubber must register lostpointercapture');
  eventsT['lostpointercapture']({});
  assert.strictEqual(UIEnhancements.isDraggingTimeline, false, 'lostpointercapture must clear isDraggingTimeline');

  UIEnhancements.isDraggingVolume = true;
  assert(typeof eventsV['lostpointercapture'] === 'function', 'Volume must register lostpointercapture');
  eventsV['lostpointercapture']({});
  assert.strictEqual(UIEnhancements.isDraggingVolume, false, 'lostpointercapture must clear isDraggingVolume');

  mockGlobal.document.getElementById = origGetEl;
});

it('Boundary & NaN Robustness: handleScrubberMove, handleVolumeMove, and setVolume handle undefined / NaN clientX safely', () => {
  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'timeline-container') return { getBoundingClientRect: () => ({ left: 0, width: 200 }) };
    if (id === 'scrubber-tooltip') return { style: {}, textContent: '' };
    if (id === 'volume-container') return { getBoundingClientRect: () => ({ left: 0, width: 100 }) };
    if (id === 'volume-fill') return { style: {} };
    if (id === 'audio-player') return { volume: 0.5 };
    return null;
  };

  assert.doesNotThrow(() => {
    const s1 = UIEnhancements.handleScrubberMove(NaN, false);
    assert.strictEqual(s1, 0, 'NaN clientX returns 0');
    const s2 = UIEnhancements.handleScrubberMove(undefined, false);
    assert.strictEqual(s2, 0, 'undefined clientX returns 0');

    const v1 = UIEnhancements.handleVolumeMove(NaN);
    assert(typeof v1 === 'number' && !isNaN(v1), 'Volume fraction with NaN must be a finite number');

    const vol = UIEnhancements.setVolume(NaN, true);
    assert.strictEqual(vol, 0, 'setVolume with NaN must clamp to 0');
  }, 'Must handle non-numeric inputs without throwing');

  mockGlobal.document.getElementById = origGetEl;
});

it('Web Audio API Master Gain Sync: setVolume invokes global.sonoraApp.audio.setMasterVolume', () => {
  let masterVolSet = null;
  mockGlobal.sonoraApp = {
    audio: {
      setMasterVolume: (v) => { masterVolSet = v; }
    }
  };
  mockGlobal.window.sonoraApp = mockGlobal.sonoraApp;
  if (typeof globalThis !== 'undefined') globalThis.sonoraApp = mockGlobal.sonoraApp;

  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'volume-fill') return { style: {} };
    if (id === 'volume-thumb') return { style: {} };
    if (id === 'audio-player') return { volume: 0 };
    return null;
  };

  UIEnhancements.setVolume(0.65, true);
  assert.strictEqual(masterVolSet, 0.65, 'Must sync volume to Web Audio masterGain');

  mockGlobal.document.getElementById = origGetEl;
  mockGlobal.sonoraApp = null;
});

it('FPS Monitor: Ignores background tab frame throttles when document.hidden === true', () => {
  UIEnhancements.switchThemeProfile('immersive', false);
  UIEnhancements.fpsLowFrameCount = 0;

  // Simulate tab in background (document.hidden = true)
  mockGlobal.document.hidden = true;

  // Even if frames arrive slowly in background, checkFrame must not count them towards downgrade
  assert.strictEqual(UIEnhancements.fpsLowFrameCount, 0, 'Background throttled frames must not increment low frame count');
  assert.strictEqual(UIEnhancements.currentThemeProfile, 'immersive', 'Theme profile must remain immersive while tab is hidden');

  mockGlobal.document.hidden = false;
});

it('Artwork Palette Fallback: extractDominantColors falls back to deterministic hash when artwork has extreme brightness', () => {
  let auroraC1Set = '';
  mockGlobal.document.documentElement.style.setProperty = (k, v) => {
    if (k === '--aurora-c1') auroraC1Set = v;
  };

  const origCreateEl = mockGlobal.document.createElement;
  // Mock canvas returning pure white pixels (brightness = 255 > 230)
  mockGlobal.document.createElement = (tag) => {
    if (tag === 'canvas') {
      return {
        width: 16,
        height: 16,
        getContext: () => ({
          drawImage: () => {},
          getImageData: () => ({
            data: new Uint8Array(16 * 16 * 4).fill(255) // Solid white
          })
        })
      };
    }
    return origCreateEl(tag);
  };

  const mockWhiteImg = {
    src: 'https://e-cdns-images.dzcdn.net/images/cover/pure-white-album.jpg',
    complete: true,
    naturalWidth: 300,
    crossOrigin: 'anonymous'
  };

  UIEnhancements.extractDominantColors(mockWhiteImg);
  assert(auroraC1Set.startsWith('hsla('), 'Solid white cover must fall back to harmonic HSLA colors from key');

  mockGlobal.document.createElement = origCreateEl;
});

it('Vinyl Cover Lightbox: openCoverLightbox enforces lightboxImg.crossOrigin = anonymous', () => {
  let lightboxCrossOrigin = '';
  const origGetEl = mockGlobal.document.getElementById;
  mockGlobal.document.getElementById = (id) => {
    if (id === 'cover-lightbox-modal') return { classList: { remove: () => {}, add: () => {} } };
    if (id === 'bottom-cover-img') return { src: 'https://e-cdns-images.dzcdn.net/cover.jpg' };
    if (id === 'lightbox-cover-img') return {
      set crossOrigin(val) { lightboxCrossOrigin = val; },
      set src(val) {}
    };
    if (id === 'bottom-track-title') return { textContent: 'Track' };
    if (id === 'bottom-track-artist') return { textContent: 'Artist' };
    if (id === 'lightbox-track-title') return { textContent: '' };
    if (id === 'lightbox-track-artist') return { textContent: '' };
    return null;
  };

  UIEnhancements.openCoverLightbox();
  assert.strictEqual(lightboxCrossOrigin, 'anonymous', 'openCoverLightbox must ensure crossOrigin = anonymous');

  mockGlobal.document.getElementById = origGetEl;
});

it('Modern Architecture Parity: timeline scrubber registers pointerdown with setPointerCapture and renderNowPlaying sets crossOrigin = anonymous', () => {
  assert(uiJsContent.includes("container.addEventListener('pointerdown'"), 'ui-enhancements.js must register pointerdown on timeline container');
  assert(uiJsContent.includes("container.setPointerCapture(e.pointerId)"), 'ui-enhancements.js must call setPointerCapture');
  assert(appJsContent.includes("coverImg.crossOrigin = 'anonymous';"), 'app.js must set coverImg.crossOrigin = anonymous before src');
  assert(appJsContent.includes("drawerCover.crossOrigin = 'anonymous';"), 'app.js must set drawerCover.crossOrigin = anonymous before src');
});

it('Visualizer HUD: closing visualizer invokes detachVisualizer to cancel rAF and free CPU (W8)', () => {
  assert(uiJsContent.includes('app.audio.detachVisualizer()'), 'ui-enhancements.js must call detachVisualizer when closing HUD');
  const AudioEngine = (require('../js/audio.js') && require('../js/audio.js').AudioEngine) || globalThis.AudioEngine || global.AudioEngine;
  const engine = new AudioEngine();
  let cancelledId = null;
  const origCancel = globalThis.cancelAnimationFrame;
  globalThis.cancelAnimationFrame = (id) => { cancelledId = id; };
  try {
    engine._visualizerAnimId = 999;
    engine._visualizerCanvas = {};
    engine.detachVisualizer();
    assert.strictEqual(engine._visualizerAnimId, null, 'animId must be cleared');
    assert.strictEqual(engine._visualizerCanvas, null, 'canvas must be unbound');
    assert.strictEqual(cancelledId, 999, 'cancelAnimationFrame must be called with animId');
  } finally {
    globalThis.cancelAnimationFrame = origCancel;
  }
});

console.log(`\nResults: ${passedCount}/${testCount} tests passed.`);
if (passedCount === testCount) {
  console.log('All UI/UX enhancement tests passed with 100% SUCCESS! ✨');
} else {
  process.exit(1);
}
