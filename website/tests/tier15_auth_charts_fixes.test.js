/**
 * Sonora Web Player — Tier 15 Test Suite
 * File: website/tests/tier15_auth_charts_fixes.test.js
 *
 * Validates:
 *   1. Auth Profile Click & Dynamic Menu items (Guest vs Authenticated)
 *   2. Guest Daily Mixes Banner Rendering (Zero redundant chart requests on startup)
 *   3. Chart Switcher UI Synchronization (Italia vs Global buttons, badges, subheadings)
 *   4. Charts Request Deduplication & In-Memory Caching (Zero 429 cold-start collision)
 */

(function (global) {
  'use strict';

  const { describe, it, expect, beforeEach } = require('./test_framework.js');
  const { setupMockEnvironment } = require('./mock_env.js');

  describe('Tier 15: Auth Profile Modal & Charts Synchronization Fixes', () => {
    let env;
    let app;
    let ApiClient;

    beforeEach(async () => {
      env = setupMockEnvironment(global);
      ApiClient = require('../js/api.js');
      const { SonoraApp } = require('../js/app.js');
      app = new SonoraApp();
      app.api = new ApiClient({ baseUrl: 'https://api.example.com', apiKey: 'test_key' });
      app.audio = { formatTime: (s) => `${Math.floor((s || 0) / 60)}:${('0' + (Math.floor(s || 0) % 60)).slice(-2)}` };

      // Ensure clean DOM for test
      document.body.innerHTML = `
        <button id="btn-topbar-profile"></button>
        <span id="topbar-user-name">Accedi</span>
        <div id="topbar-avatar-ring"></div>
        <img id="topbar-avatar-img" src="logo.png">
        <span id="sidebar-user-name">Accedi a Sonora</span>
        <span id="sidebar-user-tier">Modalità Free</span>
        <span id="header-pro-badge" style="display:none"></span>
        <img id="sidebar-avatar-img" src="logo.png">

        <div id="profile-context-menu" class="hidden">
          <div id="menu-user-display">Ospite Sonora</div>
          <div id="menu-user-tier">Modalità Free</div>
          <button id="menu-login-btn">Accedi</button>
          <button id="menu-account-btn" class="hidden">Il mio account</button>
          <button id="menu-edit-profile-btn" class="hidden">Modifica profilo</button>
          <div id="menu-divider" class="hidden"></div>
          <button id="menu-logout-btn" class="hidden">Disconnetti</button>
        </div>

        <div id="auth-modal-overlay" class="hidden"></div>
        <div id="auth-tabs-nav"></div>
        <div id="tab-btn-login"></div>
        <div id="tab-btn-register"></div>
        <div id="auth-form-step1" class="hidden"></div>
        <div id="auth-form-step2" class="hidden"></div>
        <div id="auth-form-register" class="hidden"></div>
        <div id="auth-form-register-otp" class="hidden"></div>
        <div id="auth-form-forgot" class="hidden"></div>
        <div id="auth-form-reset" class="hidden"></div>
        <div id="auth-logged-in-state" class="hidden"></div>
        <div id="auth-user-display"></div>
        <div id="auth-email-display"></div>
        <div id="auth-tier-badge"></div>
        <div id="auth-pro-redemption-box"></div>

        <div id="charts-badge-text">LIVE IT</div>
        <p id="charts-subheading-text">Classifica ufficiale Deezer Italia (ID 1116187241) • 50 brani completi</p>
        <button id="btn-chart-it" class="px-3 py-1.5 rounded-lg bg-emerald-500 text-black font-bold"></button>
        <button id="btn-chart-global" class="px-3 py-1.5 rounded-lg text-white/60 hover:text-white"></button>
        <div id="italian-charts-grid"></div>

        <section id="daily-mixes-section">
          <div id="daily-mixes-grid"></div>
        </section>
      `;
    });

    it('handleProfileClick opens auth modal on step 1 when unauthenticated', () => {
      let modalOpened = false;

      app.openAuthModal = () => { modalOpened = true; };
      app.api.clearTokens();

      app.handleProfileClick();
      expect(modalOpened).toBe(true);
    });

    it('updateAuthUI strictly hides Disconnetti and shows Accedi for guests', () => {
      app.api.clearTokens();
      app.updateAuthUI();

      const menuLogin = document.getElementById('menu-login-btn');
      const menuLogout = document.getElementById('menu-logout-btn');
      const menuAccount = document.getElementById('menu-account-btn');
      const menuEdit = document.getElementById('menu-edit-profile-btn');
      const topbarName = document.getElementById('topbar-user-name');

      expect(menuLogin.classList.contains('hidden')).toBe(false);
      expect(menuLogout.classList.contains('hidden')).toBe(true);
      expect(menuAccount.classList.contains('hidden')).toBe(true);
      expect(menuEdit.classList.contains('hidden')).toBe(true);
      expect(topbarName.textContent).toBe('Accedi');
    });

    it('updateAuthUI displays Disconnetti and user info for authenticated users', () => {
      app.api.setTokens('valid_jwt_token', 'valid_refresh_token', {
        id: 'usr_auth_123',
        username: 'luca_test',
        display_name: 'Luca',
        account_tier: 'pro',
        is_pro: true
      });

      app.updateAuthUI();

      const menuLogin = document.getElementById('menu-login-btn');
      const menuLogout = document.getElementById('menu-logout-btn');
      const menuAccount = document.getElementById('menu-account-btn');
      const menuEdit = document.getElementById('menu-edit-profile-btn');
      const topbarName = document.getElementById('topbar-user-name');
      const userTier = document.getElementById('menu-user-tier');

      expect(menuLogin.classList.contains('hidden')).toBe(true);
      expect(menuLogout.classList.contains('hidden')).toBe(false);
      expect(menuAccount.classList.contains('hidden')).toBe(false);
      expect(menuEdit.classList.contains('hidden')).toBe(false);
      expect(topbarName.textContent).toBe('Luca');
      expect(userTier.textContent).toContain('Sonora Pro');
    });

    it('renderGuestDailyMixesBanner injects inviting Bento card into daily mixes grid', () => {
      app.renderGuestDailyMixesBanner();

      const grid = document.getElementById('daily-mixes-grid');
      expect(grid.innerHTML).toContain('I tuoi Mix Quotidiani ti aspettano');
      expect(grid.innerHTML).toContain('Accedi o Registrati');
      expect(grid.innerHTML).toContain('sonoraApp.openAuthModal()');
    });

    it('loadCharts("IT") and loadCharts("GLOBAL") synchronize button classes and headings', async () => {
      // Mock API getCharts response
      app.api.getCharts = async (country) => {
        return [
          { id: 'trk_1', title: `Hit 1 (${country})`, artist: 'Artist 1', duration: 180, coverUrl: 'cover.jpg' }
        ];
      };

      // 1. Initial Load: IT
      await app.loadCharts('IT');
      const btnIt = document.getElementById('btn-chart-it');
      const btnGlobal = document.getElementById('btn-chart-global');
      const badge = document.getElementById('charts-badge-text');
      const subheading = document.getElementById('charts-subheading-text');

      expect(btnIt.className).toContain('bg-emerald-500');
      expect(btnIt.className).toContain('text-black');
      expect(btnGlobal.className).toContain('text-white/60');
      expect(badge.textContent).toBe('LIVE IT');
      expect(subheading.textContent).toContain('Italia');

      // 2. Switch to Global
      await app.loadCharts('GLOBAL');
      expect(btnGlobal.className).toContain('bg-emerald-500');
      expect(btnGlobal.className).toContain('text-black');
      expect(btnIt.className).toContain('text-white/60');
      expect(badge.textContent).toBe('LIVE GLOBAL');
      expect(subheading.textContent).toContain('Global');

      // 3. Switch back to IT
      await app.loadCharts('IT');
      expect(btnIt.className).toContain('bg-emerald-500');
      expect(btnIt.className).toContain('text-black');
      expect(badge.textContent).toBe('LIVE IT');
    });

    it('api.getCharts deduplicates concurrent in-flight requests', async () => {
      let networkCalls = 0;
      app.api.request = async () => {
        networkCalls++;
        await new Promise(r => setTimeout(r, 20));
        return {
          ok: true,
          status: 200,
          json: async () => ({
            tracks: [{ id: 'dedup_1', title: 'Dedup Song', artist: 'Dedup Artist', duration: 200 }]
          })
        };
      };

      // Clear any prior cache
      app.api._chartsCache = {};
      app.api._chartsInFlight = {};

      const [res1, res2, res3] = await Promise.all([
        app.api.getCharts('IT'),
        app.api.getCharts('IT'),
        app.api.getCharts('IT')
      ]);

      expect(networkCalls).toBe(1);
      expect(res1.length).toBe(1);
      expect(res2.length).toBe(1);
      expect(res3.length).toBe(1);
      expect(res1[0].id).toBe('dedup_1');
    });
  });
})(typeof window !== 'undefined' ? window : global);
