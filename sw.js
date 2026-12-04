// A2R CAM (نسخة الموقع): يفتح من غير نت بعد أول مرة، وبيبلّغ الصفحة لو index.html اتغير على GitHub.
'use strict';
var SHELL = 'a2rcam-shell-v2', OCR = 'a2rcam-ocr-v1';
var FILES = ['./', './index.html', './manifest.json', './icon-192.png', './icon-512.png', './icon-maskable-512.png', './apple-touch-icon.png'];
self.addEventListener('install', function (e) {
  self.skipWaiting();
  e.waitUntil(caches.open(SHELL).then(function (c) {
    return Promise.all(FILES.map(function (f) { return c.add(new Request(f, { cache: 'reload' }))['catch'](function () {}); }));
  }));
});
self.addEventListener('activate', function (e) {
  e.waitUntil(caches.keys().then(function (ks) {
    return Promise.all(ks.filter(function (k) { return k.indexOf('a2rcam-') === 0 && k !== SHELL && k !== OCR; }).map(function (k) { return caches['delete'](k); }));
  }).then(function () { return self.clients.claim(); }));
});
var pending = false;
self.addEventListener('message', function (e) {
  if (e.data && e.data.type === 'A2R_HELLO' && pending && e.source) e.source.postMessage({ type: 'A2R_UPDATE' });
});
function notify() {
  pending = true;
  return self.clients.matchAll({ type: 'window' }).then(function (cs) { cs.forEach(function (c) { c.postMessage({ type: 'A2R_UPDATE' }); }); });
}
// الصفحة: من الكاش على طول (سريع ومن غير نت)، وفي الخلفية نجيب الجديدة؛ لو اتغيرت نحفظها ونظهر «في تحديث جديد للموقع»
function page(e) {
  var key = './index.html';
  var cP = caches.open(SHELL);
  var oldP = cP.then(function (c) { return c.match(key); });
  var oldCmp = oldP.then(function (o) { return o ? o.clone() : null; });
  var netP = fetch(new Request(key, { cache: 'no-cache' }));
  var netPage = netP.then(function (r) { return r.clone(); });
  var upd = Promise.all([cP, oldCmp, netP]).then(function (a) {
    var c = a[0], old = a[1], r = a[2];
    if (!r || !r.ok) return;
    if (!old) return c.put(key, r);
    var keep = r.clone();
    return Promise.all([old.text(), r.text()]).then(function (t) {
      if (t[0] !== t[1]) return c.put(key, keep).then(notify);
    });
  })['catch'](function () {});
  e.waitUntil(upd);
  e.respondWith(oldP.then(function (old) {
    return old || netPage;
  })['catch'](function () { return netPage; }));
}
self.addEventListener('fetch', function (e) {
  var rq = e.request, u = new URL(rq.url);
  if (rq.method !== 'GET' || u.origin !== self.location.origin) return;
  var scope = new URL(self.registration.scope).pathname;
  var p = u.pathname;
  if (rq.mode === 'navigate' || p === scope || p === scope + 'index.html') { page(e); return; }
  if (p.indexOf(scope + 'ocr/') === 0) {
    // ملفات القراية (كبيرة): تتحمل مرة واحدة وقت أول قراية وتتحفظ
    e.respondWith(caches.open(OCR).then(function (c) {
      return c.match(rq, { ignoreSearch: true }).then(function (hit) {
        return hit || fetch(rq).then(function (r) { if (r && r.ok) c.put(rq, r.clone()); return r; });
      });
    }));
    return;
  }
  e.respondWith(caches.open(SHELL).then(function (c) {
    return c.match(rq, { ignoreSearch: true }).then(function (hit) {
      return hit || fetch(rq).then(function (r) { if (r && r.ok) c.put(rq, r.clone()); return r; });
    });
  }));
});
