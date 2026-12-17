/* Service worker mínimo — deixa o site instalável (PWA) e funciona offline.
 * Só intercepta requisições do próprio site; vídeo/API (cross-origin)
 * passam direto pela rede. Tudo usa REDE PRIMEIRO (cada publicação chega na
 * hora, inclusive no app Android); o cache só serve quando não há internet.
 */
const CACHE = "ponyflix-v11";
const SHELL = [
  "./", "./index.html", "./style.css", "./app.js", "./episodios.js",
  "./animes.html", "./series.html", "./data/cat/index.js", "./data/cat/featured.js",
  "./manifest.json",
  "./assets/icon-192.png", "./assets/icon-512.png",
];

self.addEventListener("install", (e) => {
  e.waitUntil(
    caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting())
  );
});

self.addEventListener("activate", (e) => {
  e.waitUntil(
    caches.keys()
      .then((ks) => Promise.all(ks.filter((k) => k !== CACHE).map((k) => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

self.addEventListener("fetch", (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== "GET" || url.origin !== location.origin) return; // deixa passar
  e.respondWith(
    fetch(e.request).then((res) => {
      if (res.ok) {
        const copy = res.clone();
        caches.open(CACHE).then((c) => c.put(e.request, copy));
      }
      return res;
    }).catch(() => caches.match(e.request))
  );
});
