// A2R CAM (نسخة الموقع): يفتح من غير نت بعد أول مرة، وبيبلّغ الصفحة لو الموقع اتحدّث على GitHub.
// v7.4.1: ocr.js (ملف القراية الصغير) من النت الأول، عشان تعديلات القراية توصل (كان بيفضل القديم من الكاش للأبد)
// v7: index.html من النت الأول (ولو مفيش نت من الكاش)، والصفحة بتشيّك على التحديث وهي مفتوحة.
'use strict';
var SHELL = 'a2rcam-shell-v4', OCR = 'a2rcam-ocr-v1';
var FILES = ['./', './index.html', './manifest.json', './icon-192.png', './icon-512.png', './icon-maskable-512.png', './apple-touch-icon.png'];
self.addEventListener('install', function (e) {
  // بيشتغل على طول (زي v6) — الصفحات المفتوحة بيظهرلها «في تحديث جديد للموقع» ومحدش بيتعمله reload غصب عنه
  self.skipWaiting();
  e.waitUntil(caches.open(SHELL).then(function (c) {
    return Promise.all(FILES.map(function (f) { return c.add(new Request(f, { cache: 'reload' }))['catch'](function () {}); }));
  }));
});
var pending = false;
self.addEventListener('activate', function (e) {
  e.waitUntil(caches.keys().then(function (ks) {
    var old = ks.filter(function (k) { return k.indexOf('a2rcam-shell-') === 0 && k !== SHELL; });
    if (old.length) pending = true; // تحديث (مش أول مرة)
    return Promise.all(ks.filter(function (k) { return k.indexOf('a2rcam-') === 0 && k !== SHELL && k !== OCR; }).map(function (k) { return caches['delete'](k); }));
  }).then(function () { return self.clients.claim(); }).then(function () { if (pending) return notify(); }));
});
self.addEventListener('message', function (e) {
  if (!e.data) return;
  if (e.data.type === 'SKIP_WAITING') { self.skipWaiting(); return; }
  if (e.data.type === 'A2R_HELLO' && pending && e.source) { pending = false; e.source.postMessage({ type: 'A2R_UPDATE' }); } // v7.1: مرة واحدة بس (كان بيفضل يبعت بعد كل تحديث → البانر يرجع)
});
function notify() {
  return self.clients.matchAll({ type: 'window' }).then(function (cs) { cs.forEach(function (c) { c.postMessage({ type: 'A2R_UPDATE' }); }); });
}
// الصفحة: من النت الأول (عشان التحديث يوصل على طول)، ولو النت مقطوع أو بطيء (أكتر من 4 ثواني) من الكاش
function page(e) {
  var key = './index.html';
  e.respondWith(caches.open(SHELL).then(function (c) {
    return new Promise(function (res) {
      var done = false;
      function fromCache() {
        return c.match(key).then(function (hit) { return hit || c.match('./'); });
      }
      var t = setTimeout(function () {
        fromCache().then(function (hit) { if (hit && !done) { done = true; res(hit); } });
      }, 4000);
      fetch(new Request(key, { cache: 'no-cache' })).then(function (r) {
        if (r && r.ok) {
          c.put(key, r.clone());
          if (!done) { done = true; clearTimeout(t); res(r); }
          return;
        }
        throw new Error('bad');
      })['catch'](function () {
        fromCache().then(function (hit) {
          if (done) return;
          done = true; clearTimeout(t);
          res(hit || new Response('<meta charset="utf-8"><p style="font:18px sans-serif;text-align:center;margin-top:40px">مفيش نت — افتح الموقع مرة واحدة وانت متصل</p>', { headers: { 'Content-Type': 'text/html; charset=utf-8' } }));
        });
      });
    });
  }));
}
self.addEventListener('fetch', function (e) {
  var rq = e.request, u = new URL(rq.url);
  if (rq.method !== 'GET' || u.origin !== self.location.origin) return;
  var scope = new URL(self.registration.scope).pathname;
  var p = u.pathname;
  if (p === scope + 'sw.js') return;
  // فحص التحديث من الصفحة (index.html?v=…): من النت على طول من غير كاش
  if (p === scope + 'index.html' && u.search && rq.mode !== 'navigate') return;
  if (rq.mode === 'navigate' || p === scope || p === scope + 'index.html') { page(e); return; }
  if (p === scope + 'ocr/ocr.js') {
    // v7.4.1: من النت الأول (من غير كاش المتصفح)، ولو مفيش نت أو بطيء (4 ثواني) من الكاش
    e.respondWith(caches.open(OCR).then(function (c) {
      return new Promise(function (res) {
        var done = false;
        var t = setTimeout(function () {
          c.match(rq, { ignoreSearch: true }).then(function (hit) { if (hit && !done) { done = true; res(hit); } });
        }, 4000);
        fetch(new Request(u.pathname, { cache: 'no-cache' })).then(function (r) {
          if (r && r.ok) { c.put(rq, r.clone()); if (!done) { done = true; clearTimeout(t); res(r); } return; }
          throw new Error('bad');
        })['catch'](function () {
          c.match(rq, { ignoreSearch: true }).then(function (hit) {
            if (done) return; done = true; clearTimeout(t);
            res(hit || Response.error());
          });
        });
      });
    }));
    return;
  }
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
