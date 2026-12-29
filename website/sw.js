/**
 * Sonora Web Player — Progressive Web App Service Worker
 * File: website/sw.js
 * Version: v9
 *
 * Implements offline caching strategy:
 *   - Absolute bypass for audio streaming chunks (HTTP 206 Range) and WebSockets
 *   - Cache-First for static assets (Images, Fonts, Logos)
 *   - Network-First for API JSON endpoints
 *   - Network-First with cached offline shell fallback for HTML/JS/CSS
 */

// Versione cache: bumpare CACHE_NAME e ASSET_V insieme (e i ?v= in player.html)
// ogni volta che cambiano gli asset, per garantire la pulizia delle cache stale.
const CACHE_NAME = 'sonora-web-v16';
const ASSET_V = '16';

const PRECACHE_ASSETS = [
  './player.html',
  `./player.css?v=${ASSET_V}`,
  './index.html',
  './terms.html',
  './logo.png',
  './manifest.json',
  `./js/api.js?v=${ASSET_V}`,
  `./js/db.js?v=${ASSET_V}`,
  `./js/audio.js?v=${ASSET_V}`,
  `./js/lyrics.js?v=${ASSET_V}`,
  `./js/party.js?v=${ASSET_V}`,
  `./js/ui-enhancements.js?v=${ASSET_V}`,
  `./js/ambient-mesh.js?v=${ASSET_V}`,
  `./js/app.js?v=${ASSET_V}`
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME).then((cache) => {
      console.log(`[Sonora SW] Pre-caching offline app shell v${ASSET_V}`);
      // addAll fallisce se un asset 404: precache best-effort per non bloccare l'install.
      return Promise.all(
        PRECACHE_ASSETS.map((asset) =>
          cache.add(asset).catch((err) => console.warn('[Sonora SW] precache miss:', asset, err))
        )
      );
    }).then(() => self.skipWaiting())
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((keys) => {
      return Promise.all(
        keys.filter((key) => key !== CACHE_NAME).map((key) => {
          console.log('[Sonora SW] Deleting obsolete cache:', key);
          return caches.delete(key);
        })
      );
    }).then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);

  // 1. Absolute Isolation for Audio Streams, Range requests, and WebSockets (Directive #4)
  if (
    url.protocol === 'ws:' ||
    url.protocol === 'wss:' ||
    event.request.headers.has('range') ||
    url.pathname.includes('/api/audio') ||
    url.pathname.includes('/api/party/ws') ||
    url.pathname.includes('/api/user/ws') ||
    url.pathname.includes('/api/stream')
  ) {
    return;
  }

  // 2. Network-First for Dynamic API Calls (fallback alla cache solo per GET)
  if (url.pathname.startsWith('/api/')) {
    event.respondWith(
      fetch(event.request).catch(async () => {
        if (event.request.method === 'GET') {
          const cached = await caches.match(event.request);
          if (cached) return cached;
        }
        return new Response(JSON.stringify({ detail: 'offline' }), {
          status: 503,
          headers: { 'Content-Type': 'application/json' }
        });
      })
    );
    return;
  }

  // 3. Network-First for Code & App Shell (HTML, JS, CSS) with Offline Fallback
  if (
    url.pathname.endsWith('.html') ||
    url.pathname.endsWith('.js') ||
    url.pathname.endsWith('.css') ||
    url.pathname === '/' ||
    url.pathname.endsWith('/player') ||
    event.request.mode === 'navigate'
  ) {
    event.respondWith(
      fetch(event.request)
        .then((networkResponse) => {
          if (networkResponse && networkResponse.status === 200) {
            const responseToCache = networkResponse.clone();
            caches.open(CACHE_NAME).then((cache) => {
              cache.put(event.request, responseToCache);
            });
          }
          return networkResponse;
        })
        .catch(async () => {
          const cached = await caches.match(event.request);
          if (cached) return cached;
          if (event.request.mode === 'navigate' || url.pathname.endsWith('.html') || url.pathname === '/') {
            const shell = (await caches.match('./player.html')) || (await caches.match('/player.html'));
            if (shell) return shell;
          }
          return new Response('Risorsa non disponibile offline.', {
            status: 503,
            headers: { 'Content-Type': 'text/plain; charset=utf-8' }
          });
        })
    );
    return;
  }

  // 4. Cache-First for Static Binary Media (Images, Fonts)
  event.respondWith(
    caches.match(event.request).then((cachedResponse) => {
      if (cachedResponse) {
        return cachedResponse;
      }
      return fetch(event.request).then((networkResponse) => {
        if (!networkResponse || networkResponse.status !== 200 || networkResponse.type !== 'basic') {
          return networkResponse;
        }
        const responseToCache = networkResponse.clone();
        caches.open(CACHE_NAME).then((cache) => {
          cache.put(event.request, responseToCache);
        });
        return networkResponse;
      });
    })
  );
});