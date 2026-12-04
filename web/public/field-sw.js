// Service worker for the NexusPrism field app. It keeps the app itself (the page, its
// scripts and styles, and the logo) on the phone so the app opens without signal. Job data
// and work waiting to be sent live in the app's own storage (IndexedDB), not here, and API
// calls always go to the network.
const CACHE = 'np-field-v1';
const SHELL = ['/field.html', '/field.webmanifest', '/favicon.png', '/logo-full.png', '/logo-mark.png', '/field-icon-192.png'];

async function cacheShell() {
  const cache = await caches.open(CACHE);
  const res = await fetch('/field.html', { cache: 'no-store' });
  if (!res.ok) throw new Error('field.html ' + res.status);
  const html = await res.clone().text();
  await cache.put('/field.html', res);
  // The page names its hashed scripts and styles; keep those too.
  const assets = [...html.matchAll(/(?:src|href)="(\/assets\/[^"]+)"/g)].map((m) => m[1]);
  await cache.addAll([...new Set([...SHELL.filter((u) => u !== '/field.html'), ...assets])]);
}

self.addEventListener('install', (event) => {
  event.waitUntil(cacheShell().then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil((async () => {
    for (const key of await caches.keys()) if (key !== CACHE) await caches.delete(key);
    await self.clients.claim();
  })());
});

self.addEventListener('message', (event) => {
  // The app asks for a refresh after it loads online, so a new release is picked up.
  if (event.data === 'refresh-shell') event.waitUntil(cacheShell().catch(() => undefined));
});

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);
  if (event.request.method !== 'GET' || url.origin !== self.location.origin || url.pathname.startsWith('/api/')) return;
  if (event.request.mode === 'navigate') {
    // The page: the network when there is signal (so updates arrive), the kept copy when not.
    event.respondWith((async () => {
      try {
        const res = await fetch(event.request);
        if (res.ok) (await caches.open(CACHE)).put('/field.html', res.clone());
        return res;
      } catch {
        return (await caches.match('/field.html')) ?? Response.error();
      }
    })());
    return;
  }
  // Scripts, styles and images: hashed names never change, so a kept copy is always right.
  event.respondWith((async () => {
    const hit = await caches.match(event.request);
    if (hit) return hit;
    const res = await fetch(event.request);
    if (res.ok && (url.pathname.startsWith('/assets/') || url.pathname.endsWith('.png'))) {
      (await caches.open(CACHE)).put(event.request, res.clone());
    }
    return res;
  })());
});
