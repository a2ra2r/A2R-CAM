// BatchParser — نقل حرفي من BatchParser.java (A2R-CAM APK) علشان نسخة الموقع تقرا الباتش بنفس القواعد.
// من غير lookbehind (متصفحات قديمة) — بيتعمل بالإيد في mfind().
var BatchParser = (function () {
  'use strict';
  var F = Math.fround || function (x) { return x; };

  function Line(text, l, t, r, b) { this.text = text; this.l = F(l); this.t = F(t); this.r = F(r); this.b = F(b); }
  Line.prototype.cy = function () { return F(F(this.t + this.b) / 2); };
  Line.prototype.cx = function () { return F(F(this.l + this.r) / 2); };
  Line.prototype.h = function () { return F(this.b - this.t); };

  function Result(c, t) {
    this.count = c; this.total = t; this.parts = 1; this.missing = 0; this.cStr = -1; this.tStr = -1; this.detail = '';
    this.summary = false; this.reprint = false; this.batchClosed = false; this.hasText = false; this.date = null; this.dY = 0; this.dM = 0; this.dD = 0;
  }

  // خريطة بترتيب الإضافة (زي LinkedHashMap) — مفاتيح أرقام أو نصوص
  function OMap() { this.k = []; this.v = []; this.ix = {}; }
  OMap.prototype.key = function (k) { return (typeof k) + ':' + k; };
  OMap.prototype.get = function (k) { var i = this.ix[this.key(k)]; return i === undefined ? null : this.v[i]; };
  OMap.prototype.has = function (k) { return this.ix[this.key(k)] !== undefined; };
  OMap.prototype.put = function (k, val) { var kk = this.key(k), i = this.ix[kk]; if (i === undefined) { this.ix[kk] = this.k.length; this.k.push(k); this.v.push(val); } else this.v[i] = val; };
  OMap.prototype.clear = function () { this.k = []; this.v = []; this.ix = {}; };
  OMap.prototype.size = function () { return this.k.length; };

  var AR = '٠١٢٣٤٥٦٧٨٩', FA = '۰۱۲۳۴۵۶۷۸۹';
  function arDigits(r) {
    var b = '', k, ch, i, j;
    for (k = 0; k < r.length; k++) {
      ch = r.charAt(k); i = AR.indexOf(ch); j = FA.indexOf(ch);
      if (i >= 0) b += String.fromCharCode(48 + i);
      else if (j >= 0) b += String.fromCharCode(48 + j);
      else if (ch === '٫') b += '.';
      else b += ch;
    }
    return b;
  }
  function isDigit(c) { return c >= '0' && c <= '9'; }
  // Character.isLetter (تقريبي: أي حرف له كابيتال/سمول أو حروف عربي)
  function isLetter(c) {
    if (!c) return false;
    if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) return true;
    var n = c.charCodeAt(0);
    if (n < 0xAA) return false;
    if (c.toUpperCase() !== c.toLowerCase()) return true;
    return (n >= 0x0620 && n <= 0x064A) || (n >= 0x066E && n <= 0x06D3) || n === 0xAA || n === 0xBA;
  }

  // بحث بنمط + شرط على الحرف اللي قبله (بديل lookbehind). re لازم يكون global.
  function mfind(re, s, badPrev) {
    var out = [], m;
    re.lastIndex = 0;
    while ((m = re.exec(s)) !== null) {
      if (badPrev && m.index > 0 && badPrev(s.charAt(m.index - 1))) { re.lastIndex = m.index + 1; continue; }
      out.push({ s: m.index, e: m.index + m[0].length, g: m });
      if (m[0].length === 0) re.lastIndex++;
    }
    return out;
  }
  function replaceAllM(re, s, ms, fn) {
    var o = '', last = 0, i;
    for (i = 0; i < ms.length; i++) { o += s.substring(last, ms[i].s) + fn(ms[i]); last = ms[i].e; }
    return o + s.substring(last);
  }

  var NUMTOK = /[0-9OoSsIl|BZ][0-9OoSsIl|BZ,.]*[0-9OoSsIl|BZ]|[0-9]/g;
  var SPLIT_DEC = /(\d)(?:\s+([.,])\s*|([.,])\s+)(\d{2})(?![\d])/g;
  var SPLIT_THOU = /(\d{1,3}),\s+(\d{3})(?=[.,]\d{2}(?![\d]))/g;

  function messyNumbers(row) {
    var r = arDigits(row);
    r = r.replace(SPLIT_DEC, function (a, g1, g2, g3, g4) { return g1 + (g2 || '') + (g3 || '') + g4; });
    r = r.replace(SPLIT_THOU, '$1,$2');
    var ms = mfind(NUMTOK, r, null);
    return replaceAllM(NUMTOK, r, ms, function (m) {
      var tk = m.g[0], digits = 0, letters = 0, i, c, o;
      for (i = 0; i < tk.length; i++) if (isDigit(tk.charAt(i))) digits++;
      for (i = 0; i < tk.length; i++) if (isLetter(tk.charAt(i))) letters++;
      var edgeOk = (m.s === 0 || !isLetter(r.charAt(m.s - 1))) && (m.e >= r.length || !isLetter(r.charAt(m.e)));
      if (digits >= 2 && letters <= Math.max(1, Math.floor(digits / 3)) && edgeOk) {
        o = '';
        for (i = 0; i < tk.length; i++) {
          c = tk.charAt(i);
          if (c === 'O' || c === 'o') o += '0';
          else if (c === 'S' || c === 's') o += '5';
          else if (c === 'I' || c === 'l' || c === '|') o += '1';
          else if (c === 'B') o += '8';
          else if (c === 'Z') o += '2';
          else o += c;
        }
        tk = o;
      }
      return tk;
    });
  }

  function letters(s) {
    var b = '', u = s.toUpperCase(), i, c;
    for (i = 0; i < u.length; i++) {
      c = u.charAt(i);
      if (c >= 'A' && c <= 'Z') b += c;
      else if (c === '0') b += 'O';
      else if (c === '1' || c === '|' || c === '!') b += 'I';
      else if (c === '5' || c === '$') b += 'S';
      else if (c === '8') b += 'B';
      else if (c === '6') b += 'G';
      else if (c === '2') b += 'Z';
    }
    return b;
  }

  function fuzzy(text, word, k) {
    var n = word.length, i, j;
    if (n === 0) return true;
    var prev = [], cur = [], t;
    for (i = 0; i <= n; i++) { prev[i] = i; cur[i] = 0; }
    if (prev[n] <= k) return true;
    for (j = 1; j <= text.length; j++) {
      cur[0] = 0;
      var tc = text.charAt(j - 1);
      for (i = 1; i <= n; i++) {
        var sub = prev[i - 1] + (word.charAt(i - 1) === tc ? 0 : 1);
        var del = prev[i] + 1, ins = cur[i - 1] + 1;
        cur[i] = Math.min(sub, Math.min(del, ins));
      }
      if (cur[n] <= k) return true;
      t = prev; prev = cur; cur = t;
    }
    return false;
  }
  function kw(row, word) {
    var L = letters(row);
    var k = word.length >= 10 ? 2 : (word.length >= 5 ? 1 : 0);
    return fuzzy(L, word, k);
  }

  function notNumPrev(c) { return isDigit(c) || c === '.' || c === ','; }
  var DEC_RE = /\d[\d,]*[.,]\d{2}(?![\d.,])/g;
  function decFind(s) { return mfind(DEC_RE, s, notNumPrev); }
  var COUNT_KW = /count|cnt|txn|trans|no\.?\s*of|number|qty|عدد/i;
  var TOTAL_KW = /total|amount|amt|sum|sales?|net|egp|اجمالي|إجمالي|مبلغ/i;
  var INT_RE = /\d{1,6}(?![\d.,:\/\-])/g;
  function intPrev(c) { return isDigit(c) || c === '.' || c === ',' || c === ':' || c === '/' || c === '-'; }
  var PAREN = /[(\[{]([^)\]}\r\n]*)[)\]}]/g;
  var WHOLE_COUNT = /^[0-9OoIl]{1,6}$/;
  var DATE_ISO = /(20\d{2})\s?[-\/.]\s?(\d{1,2})\s?[-\/.]\s?(\d{1,2})(?!\d)/g;
  var DATE_DMY = /(\d{1,2})\s?[-\/.]\s?(\d{1,2})\s?[-\/.]\s?(20\d{2})(?!\d)/g;
  var ALNUM = /^[A-Za-z0-9]$/;
  var N24 = /\d{2,4}(?!\d)/g;

  function num(raw) {
    var m = /[.,](\d{2})$/.exec(raw);
    if (!m) return null;
    var ip = raw.substring(0, m.index).replace(/[.,]/g, '');
    var v = parseFloat(ip + '.' + m[1]);
    return isNaN(v) ? null : v;
  }
  function fix2(v) { return v.toFixed(2); }
  function cents(t) { return Math.round(parseFloat(t) * 100); }

  function isGrand(r) { return kw(r, 'GRAND'); }
  function isEnd(r) { var L = letters(r); return fuzzy(L, 'THANK', 1) || fuzzy(L, 'HOTLINE', 1) || L.indexOf('NBE') >= 0; }
  function isSaleOrTotal(r) { var L = letters(r); return fuzzy(L, 'SALE', 1) || fuzzy(L, 'TOTAL', 1); }
  function isNetAmount(r) { return fuzzy(letters(r), 'NETAMOUNT', 2); }

  function inc(m, k) { var v = m.get(k); m.put(k, v === null ? 1 : v + 1); }
  function mode(m) {
    var best = null, bn = 0, tie = false, i;
    for (i = 0; i < m.k.length; i++) {
      if (m.v[i] > bn) { best = m.k[i]; bn = m.v[i]; tie = false; }
      else if (m.v[i] === bn) tie = true;
    }
    return tie ? null : best;
  }
  function freq(m, k) { var v = m.get(k); return v === null ? 0 : v; }
  function pInt(s) { return parseInt(s, 10); }

  function countMode(m) {
    var byVal = new OMap(), i, v, o;
    for (i = 0; i < m.k.length; i++) { v = pInt(m.k[i]); o = byVal.get(v); byVal.put(v, (o === null ? 0 : o) + m.v[i]); }
    var md = mode(byVal);
    if (md !== null) return md;
    var top = 0;
    for (i = 0; i < byVal.v.length; i++) top = Math.max(top, byVal.v[i]);
    var z = null, nz = 0, key;
    for (i = 0; i < m.k.length; i++) {
      key = m.k[i];
      if (byVal.get(pInt(key)) !== top) continue;
      if (key.length === 3 && key.charAt(0) === '0') { nz++; z = pInt(key); }
    }
    return nz === 1 ? z : null;
  }

  function rowValues(r, decs, counts) {
    var rn = messyNumbers(r), i, ms = decFind(rn), v;
    for (i = 0; i < ms.length; i++) { v = num(ms[i].g[0]); if (v !== null) inc(decs, Math.round(v * 100)); }
    var pm, any = false, tok, parenVals = [];
    PAREN.lastIndex = 0;
    while ((pm = PAREN.exec(rn)) !== null) {
      tok = pm[1].trim();
      if (!WHOLE_COUNT.test(tok)) continue;
      any = true;
      tok = tok.replace(/[Oo]/g, '0').replace(/[Il]/g, '1');
      parenVals.push(tok);
      inc(counts, tok);
    }
    // v7.4: Tesseract ساعات بيقرا نفس العدد مرتين بقيمتين مختلفتين — «Sale 057 ... (087)»:
    // العدد اللي من غير أقواس بيتسجل كمان (لو مختلف عن اللي بين الأقواس)، فالتصويت ومجموع الكروت يقدروا يحسموه.
    if (isSaleOrTotal(r) && !isNetAmount(r)) {
      var d2 = decFind(rn);
      if (d2.length) {
        var before = rn.substring(0, d2[0].s).replace(/[^0-9 ]/g, ' ');
        var got = mfind(N24, before, isDigit);
        if (got.length === 1) {
          var bv = got[0].g[0];
          if (!any || parenVals.indexOf(bv) < 0 && parenVals.indexOf(String(pInt(bv))) < 0) inc(counts, bv);
        }
      }
    }
  }

  function sheetAt(rows, start, g, to) {
    var cardSum = 0, cardCnt = 0, cards = 0, cardsOk = true, cntOk = true, i, r;
    var cd = new OMap(), cc = new OMap();
    for (i = start; i < g; i++) {
      r = rows[i];
      rowValues(r, cd, cc);
      if (isNetAmount(r)) {
        var a = mode(cd);
        if (a === null || freq(cd, a) < 2) cardsOk = false; else cardSum += a;
        var n = countMode(cc);
        if (n === null) cntOk = false; else cardCnt += n;
        cards++;
        cd.clear(); cc.clear();
      }
    }
    if (cards === 0) { cardsOk = false; cntOk = false; }
    var gd = new OMap(), gc = new OMap();
    for (i = g; i < to; i++) {
      r = rows[i];
      if (i > g && isEnd(r)) break;
      rowValues(r, gd, gc);
    }
    var res = new Result(null, null), tot = null;
    if (cardsOk && gd.has(cardSum)) { tot = cardSum; res.tStr = 2; }
    else {
      var m = mode(gd);
      if (m !== null && freq(gd, m) >= 2) { tot = m; res.tStr = 1; }
      else if (m !== null) {
        var mx = -Infinity;
        for (i = 0; i < gd.k.length; i++) mx = Math.max(mx, gd.k[i]);
        tot = mx; res.tStr = 0;
      }
    }
    if (tot !== null) res.total = fix2(tot / 100);
    var gm = countMode(gc), gv = new OMap(), v, o;
    for (i = 0; i < gc.k.length; i++) { v = pInt(gc.k[i]); o = gv.get(v); gv.put(v, (o === null ? 0 : o) + gc.v[i]); }
    // v7.4.1: لو العدد اللي تحت GRAND TOTALS اتقرا مرتين ومختلف عن مجموع أعداد الكروت (زي 051 اتقرت 081 → 147 بدل 117)
    // يبقى في رقم غلط: مناخدش مجموع الكروت على إنه مؤكد، والقراية التانية تحسم
    var gClash = cntOk && gm !== null && gm !== cardCnt && !gv.has(cardCnt);
    if (gClash) { res.count = String(gm); res.cStr = 1; }
    else if (cntOk && res.tStr === 2) { res.count = String(cardCnt); res.cStr = 2; }
    else if (cntOk && gv.has(cardCnt)) { res.count = String(cardCnt); res.cStr = 2; }
    else if (gm !== null) { res.count = String(gm); res.cStr = freq(gv, gm) >= 2 ? 1 : 0; }
    return res;
  }

  function sheets(rows) {
    var gis = [], i, k, out = [], start = 0;
    for (i = 0; i < rows.length; i++) if (isGrand(rows[i])) gis.push(i);
    for (k = 0; k < gis.length; k++) {
      var g = gis[k], to = k + 1 < gis.length ? gis[k + 1] : rows.length;
      out.push(sheetAt(rows, start, g, to));
      start = g + 1;
      for (i = g + 1; i < to; i++) if (isEnd(rows[i])) { start = i + 1; break; }
    }
    return out;
  }

  function sum(ss) {
    var n = 0, parts = 0, missing = 0, c = 0, cs = [], ts = [], cS = 2, tS = 2, i, x;
    for (i = 0; i < ss.length; i++) {
      x = ss[i];
      if (x.count === null || x.total === null) { missing++; continue; }
      cS = Math.min(cS, x.cStr); tS = Math.min(tS, x.tStr);
      n += pInt(x.count); c += cents(x.total); parts++;
      cs.push(x.count); ts.push(x.total);
    }
    var r = new Result(null, null);
    r.missing = missing;
    if (parts === 0) return r;
    r.count = String(n); r.total = fix2(c / 100); r.parts = parts; r.cStr = cS; r.tStr = tS;
    if (parts > 1) r.detail = 'العدد ' + cs.join(' + ') + ' - الإجمالي ' + ts.join(' + ');
    return r;
  }

  function firstInt(r) {
    var cleaned = replaceAllM(DEC_RE, r, decFind(r), function () { return ' '; });
    var ms = mfind(INT_RE, cleaned, intPrev);
    if (ms.length !== 1) return null;
    var s = ms[0].s, e = ms[0].e;
    if ((s > 0 && ALNUM.test(cleaned.charAt(s - 1))) || (e < cleaned.length && ALNUM.test(cleaned.charAt(e)))) return null;
    return cleaned.substring(s, e);
  }

  function generic(raw) {
    var rs = [], i, pass, ms, j, v, best = null, bestRow = -1;
    for (i = 0; i < raw.length; i++) rs.push(messyNumbers(raw[i]));
    for (pass = 0; pass < 2 && best === null; pass++) {
      for (i = 0; i < rs.length; i++) {
        if (pass === 0 && !TOTAL_KW.test(rs[i])) continue;
        ms = decFind(rs[i]);
        for (j = 0; j < ms.length; j++) { v = num(ms[j].g[0]); if (v !== null && (best === null || v > best)) { best = v; bestRow = i; } }
      }
    }
    var count = null, saw = false;
    for (i = 0; i < rs.length && count === null; i++) {
      if (!COUNT_KW.test(rs[i])) continue;
      saw = true;
      count = firstInt(rs[i]);
      if (count === null && !/\d/.test(rs[i]) && i + 1 < rs.length) {
        var nx = rs[i + 1];
        if (!COUNT_KW.test(nx) && !TOTAL_KW.test(nx)) count = firstInt(nx);
      }
    }
    if (count === null && !saw && bestRow >= 0) {
      var r = rs[bestRow], dm = decFind(r);
      if (dm.length) count = firstInt(r.substring(0, dm[0].s));
    }
    var res = new Result(count === null ? null : String(pInt(count)), best === null ? null : fix2(best));
    if (res.count !== null) res.cStr = 0;
    if (res.total !== null) {
      var n = 0, want = res.total;
      for (i = 0; i < rs.length; i++) { ms = decFind(rs[i]); for (j = 0; j < ms.length; j++) { v = num(ms[j].g[0]); if (v !== null && fix2(v) === want) n++; } }
      res.tStr = n >= 2 ? 1 : 0;
    }
    return res;
  }

  function pick(x, xs, y, ys) {
    var xs2 = x !== null && xs >= 2, ys2 = y !== null && ys >= 2;
    if (xs2 && ys2) return x === y ? x : null;
    if (xs2) return x;
    if (ys2) return y;
    if (x !== null && x === y) return x;
    return null;
  }
  function combine(a, b) {
    var r = new Result(null, null), base = a !== null ? a : b;
    if (base === null) return r;
    r.parts = base.parts; r.missing = base.missing; r.detail = base.detail;
    r.count = pick(a === null ? null : a.count, a === null ? -1 : a.cStr, b === null ? null : b.count, b === null ? -1 : b.cStr);
    r.total = pick(a === null ? null : a.total, a === null ? -1 : a.tStr, b === null ? null : b.total, b === null ? -1 : b.tStr);
    if (b !== null && b.parts > r.parts && r.count !== null && r.count === b.count) { r.parts = b.parts; r.detail = b.detail; r.missing = b.missing; }
    return r;
  }
  function single(a) { return combine(a, null); }
  /** v7.4.1: تصويت بين أكتر من قراية لنفس الورقة: قيمة مؤكدة (قوة 2) من غير تعارض، أو نفس القيمة في قرايتين على الأقل. */
  function vote(rs) {
    function one(get, str) {
      var strong = null, clash = false, m = new OMap(), i, v;
      for (i = 0; i < rs.length; i++) {
        if (rs[i] === null) continue;
        v = get(rs[i]); if (v === null) continue;
        if (str(rs[i]) >= 2) { if (strong === null) strong = v; else if (strong !== v) clash = true; }
        inc(m, v);
      }
      if (clash) return [null, -1];
      if (strong !== null) return [strong, 2];
      var best = mode(m);
      if (best === null || freq(m, best) < 2) return [null, -1];
      for (i = 0; i < m.k.length; i++) if (m.k[i] !== best && m.v[i] === freq(m, best)) return [null, -1];
      return [best, 1];
    }
    var r = new Result(null, null);
    var c = one(function (x) { return x.count; }, function (x) { return x.cStr; });
    var t = one(function (x) { return x.total; }, function (x) { return x.tStr; });
    r.count = c[0]; r.cStr = c[1]; r.total = t[0]; r.tStr = t[1];
    return r;
  }

  function isSystemSlip(rows) {
    for (var i = 0; i < rows.length; i++) {
      var L = letters(rows[i]);
      if (fuzzy(L, 'SYSTEMTOTAL', 2) || fuzzy(L, 'OPERATIONSCONSOLE', 3) || fuzzy(L, 'AZRSYSTEM', 1)) return true;
    }
    return false;
  }
  function parseRows(rows) {
    var ss = sheets(rows);
    if (ss.length > 1) return sum(ss);
    if (ss.length) return ss[0];
    if (isSystemSlip(rows)) return new Result(null, null);
    return generic(rows);
  }
  function toInt(s) { var v = parseInt(s, 10); return isNaN(v) ? 0 : v; }

  function meta(r, rows) {
    var all = '', lc = 0, i, j, x;
    for (i = 0; i < rows.length; i++) { x = rows[i]; all += x + '\n'; for (j = 0; j < x.length; j++) if (isLetter(x.charAt(j))) lc++; }
    var L = letters(all);
    r.hasText = rows.length >= 3 && lc >= 20;
    if (!r.hasText) return;
    r.reprint = fuzzy(L, 'REPRINT', 1) || fuzzy(L, 'DUPLICATE', 1);
    r.summary = fuzzy(L, 'SUMMARY', 1);
    r.batchClosed = fuzzy(L, 'BATCHCLOSEDSUCCESS', 3);
    var dj = messyNumbers(all.replace(/\n/g, ' '));
    var mi = mfind(DATE_ISO, dj, isDigit), md = mfind(DATE_DMY, dj, isDigit), y = 0, mo = 0, d = 0;
    if (mi.length) { y = toInt(mi[0].g[1]); mo = toInt(mi[0].g[2]); d = toInt(mi[0].g[3]); }
    else if (md.length) { d = toInt(md[0].g[1]); mo = toInt(md[0].g[2]); y = toInt(md[0].g[3]); }
    if (y > 0 && mo >= 1 && mo <= 12 && d >= 1 && d <= 31) {
      r.dY = y; r.dM = mo; r.dD = d;
      r.date = (d < 10 ? '0' : '') + d + '/' + (mo < 10 ? '0' : '') + mo + '/' + y;
    }
  }

  // ترتيب ثابت (stable) زي Collections.sort
  function msort(a, cmp) {
    if (a.length < 2) return a.slice();
    var mid = a.length >> 1, l = msort(a.slice(0, mid), cmp), r = msort(a.slice(mid), cmp), o = [], i = 0, j = 0;
    while (i < l.length && j < r.length) { if (cmp(r[j], l[i]) < 0) o.push(r[j++]); else o.push(l[i++]); }
    while (i < l.length) o.push(l[i++]);
    while (j < r.length) o.push(r[j++]);
    return o;
  }
  function fcmp(a, b) { return a < b ? -1 : (a > b ? 1 : 0); }

  function rowsOf(input) {
    var ls = msort(input, function (a, b) { return fcmp(a.cy(), b.cy()); });
    var groups = [], cy = NaN, ch = NaN, i, l, c, h;
    var K = F(0.6);
    for (i = 0; i < ls.length; i++) {
      l = ls[i]; c = l.cy(); h = l.h();
      if (!isNaN(cy) && F(Math.abs(F(c - cy))) < F(Math.max(ch, h) * K)) {
        groups[groups.length - 1].push(l);
        cy = F(F(cy + c) / 2);
      } else { groups.push([l]); cy = c; ch = h; }
    }
    var out = [], g, b;
    for (i = 0; i < groups.length; i++) {
      g = msort(groups[i], function (a, b2) { return fcmp(a.l, b2.l); });
      b = [];
      for (var j = 0; j < g.length; j++) b.push(g[j].text);
      out.push(b.join(' '));
    }
    return out;
  }

  function read(lines) {
    var allRows = rowsOf(lines), whole = parseRows(allRows), i, spans = [], segs = [];
    for (i = 0; i < lines.length; i++) spans.push([lines[i].l, lines[i].r]);
    spans = msort(spans, function (a, b) { return fcmp(a[0], b[0]); });
    for (i = 0; i < spans.length; i++) {
      var sp = spans[i];
      if (segs.length && sp[0] <= segs[segs.length - 1][1]) { var last = segs[segs.length - 1]; last[1] = Math.max(last[1], sp[1]); }
      else segs.push([sp[0], sp[1]]);
    }
    var res = whole;
    if (segs.length > 1) {
      var found = [], broken = false, s, j, ls, xs;
      for (s = 0; s < segs.length; s++) {
        ls = [];
        for (j = 0; j < lines.length; j++) if (lines[j].cx() >= segs[s][0] && lines[j].cx() <= segs[s][1]) ls.push(lines[j]);
        if (ls.length < 6) continue;
        xs = sheets(rowsOf(ls));
        for (j = 0; j < xs.length; j++) { if (xs[j].count === null || xs[j].total === null) broken = true; else found.push(xs[j]); }
      }
      if (!broken && found.length) { var rr = sum(found); if (rr.parts >= whole.parts) res = rr; }
    }
    meta(res, allRows);
    return res;
  }

  // ---------------- v7.4: أكتر من ورقة باتش جنب بعض في نفس الصورة ----------------
  // A2R (ML Kit) بيفصل الأوراق بالفراغ الأفقي بين سطور النص. Tesseract بيلزق سطور الورقتين في سطر واحد،
  // فهنا بنفصل بالكلمات (الكلمة عمرها ما بتعدّي من ورقة للتانية)، وبعدين كل ورقة بتتقرا لوحدها بدقة كاملة.
  function Word(text, l, t, r, b, conf) { this.text = text; this.l = F(l); this.t = F(t); this.r = F(r); this.b = F(b); this.conf = F(conf); }
  var AMOUNT_W = /\d[\d,]*[.,]\d{2}/;
  function goodWord(wd, h) {
    if (wd.conf < 50) return false;
    var a = 0, i, c;
    for (i = 0; i < wd.text.length; i++) { c = wd.text.charAt(i); if (isDigit(c) || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) a++; }
    // v7.4.1: كلمة عرضها أكبر بكتير من عدد حروفها = زبالة معدية الفراغ بين ورقتين (زي «so» عرضها 170 بكسل)
    var wh = wd.b - wd.t;
    return a >= 2 && wh <= h * 0.08 && (wd.r - wd.l) <= Math.max(wh, 8) * (wd.text.length + 1) * 1.1;
  }
  /** أعمدة الأوراق: [[x0, x1], ...] بالبكسل — فاضية لو مفيش ورقتين واضحين على الأقل. */
  function columns(words, w, h) {
    var cov = [], i, x, gw = [], wd;
    for (x = 0; x < w; x++) cov.push(0);
    for (i = 0; i < words.length; i++) {
      wd = words[i];
      if (!goodWord(wd, h)) continue;
      gw.push(wd);
      var a = Math.max(0, Math.floor(wd.l)), b = Math.min(w - 1, Math.ceil(wd.r));
      for (x = a; x <= b; x++) cov[x]++;
    }
    var minGap = Math.max(6, Math.round(w * 0.012)), runs = [], s = -1, lastEnd = -1, mc = 0;
    for (x = 0; x < w; x++) mc = Math.max(mc, cov[x]);
    // v7.4.1: كلمة واحدة غلط في الفراغ متلزقش الورقتين (لو في سطور كتير)
    var lim = mc >= 15 ? 1 : 0;
    for (x = 0; x <= w; x++) {
      var on = x < w && cov[x] > lim;
      if (on && s < 0) {
        if (runs.length && x - lastEnd - 1 < minGap) { s = runs.pop()[0]; } else s = x;
      } else if (!on && s >= 0) { runs.push([s, x - 1]); lastEnd = x - 1; s = -1; }
    }
    var slips = [];
    for (i = 0; i < runs.length; i++) {
      var rs = runs[i], ws = [], txt = '', amounts = 0, totals = 0, j;
      for (j = 0; j < gw.length; j++) {
        var cx = (gw[j].l + gw[j].r) / 2;
        if (cx >= rs[0] && cx <= rs[1]) ws.push(gw[j]);
      }
      if (ws.length < 6 || rs[1] - rs[0] < w * 0.12) continue;
      for (j = 0; j < ws.length; j++) {
        txt += ws[j].text + ' ';
        if (AMOUNT_W.test(messyNumbers(ws[j].text))) amounts++;
        if (fuzzy(letters(ws[j].text), 'TOTAL', 1) && letters(ws[j].text).length <= 7) totals++;
      }
      var L = letters(txt);
      var slipLike = amounts >= 1 && (fuzzy(L, 'GRAND', 1) || fuzzy(L, 'TERMINAL', 1) || fuzzy(L, 'BATCHCLOSED', 2) || totals >= 2);
      if (slipLike) slips.push([rs[0], rs[1]]);
    }
    if (slips.length < 2) return [];
    // الحدود في نص الفراغ بين كل ورقتين
    var out = [];
    for (i = 0; i < slips.length; i++) {
      var x0 = i === 0 ? 0 : Math.round((slips[i - 1][1] + slips[i][0]) / 2);
      var x1 = i === slips.length - 1 ? w : Math.round((slips[i][1] + slips[i + 1][0]) / 2);
      out.push([x0, x1]);
    }
    return out;
  }
  function dd2(n) { return (n < 10 ? '0' : '') + n; }
  /** كل التواريخ المقروءة في الصفوف (dd/MM/yyyy) — صالحة بس. */
  function dateReads(rows) {
    var out = [], i, k, ms, y, mo, d;
    for (i = 0; i < rows.length; i++) {
      var r = messyNumbers(rows[i]);
      ms = mfind(DATE_ISO, r, isDigit);
      for (k = 0; k < ms.length; k++) { y = toInt(ms[k].g[1]); mo = toInt(ms[k].g[2]); d = toInt(ms[k].g[3]); if (mo >= 1 && mo <= 12 && d >= 1 && d <= 31) out.push(dd2(d) + '/' + dd2(mo) + '/' + y); }
      if (ms.length) continue;
      ms = mfind(DATE_DMY, r, isDigit);
      for (k = 0; k < ms.length; k++) { d = toInt(ms[k].g[1]); mo = toInt(ms[k].g[2]); y = toInt(ms[k].g[3]); if (mo >= 1 && mo <= 12 && d >= 1 && d <= 31) out.push(dd2(d) + '/' + dd2(mo) + '/' + y); }
    }
    return out;
  }
  /** التاريخ اللي اتقرا مرتين على الأقل (من القرايتين أو من سطرين) — غير كده null. */
  function sureDate(reads) {
    var m = new OMap(), i;
    for (i = 0; i < reads.length; i++) inc(m, reads[i]);
    var best = mode(m);
    return best !== null && freq(m, best) >= 2 ? best : null;
  }
  /** رقم الباتش (BATCH NO: 000395) و رقم الماكينة (TERMINAL ID: 50335987). */
  function fieldAfter(rows, word, k, re) {
    for (var i = 0; i < rows.length; i++) {
      var L = letters(rows[i].replace(/[0-9]/g, ''));
      if (!fuzzy(L, word, k)) continue;
      var m = re.exec(messyNumbers(rows[i]));
      if (m) return m[1];
    }
    return null;
  }
  function batchNo(rows) { return fieldAfter(rows, 'BATCHNO', 1, /(?:^|[^\d])(\d{3,6})(?!\d)/); }
  function tidOf(rows) { return fieldAfter(rows, 'TERMINALID', 2, /(?:^|[^\d])(\d{8})(?!\d)/); }

  return { Line: Line, Result: Result, read: read, combine: combine, single: single, parseRows: parseRows, meta: meta,
    messyNumbers: messyNumbers, letters: letters, fuzzy: fuzzy, rowsOf: rowsOf, sum: sum,
    Word: Word, columns: columns, vote: vote, dateReads: dateReads, sureDate: sureDate, batchNo: batchNo, tidOf: tidOf };
})();
if (typeof module !== 'undefined') module.exports = BatchParser;
// قراية الباتش في نسخة الموقع — نفس Ocr.java: قرايتين (أبيض وأسود PSM 4، وبعدين رمادي PSM 6 لو مش متأكد)
// وبعدين BatchParser (منقول حرفيًا). كل حاجة على الموبايل نفسه — مفيش صور بتتبعت لأي سيرفر.
(function () {
  'use strict';
  var W = window, BP = W.BatchParser;
  var TIMEOUT_MS = 60000, SHORT_SIDE = 1000, MAX_PIX = 3000000;
  var base = (function () {
    var s = document.getElementsByTagName('script'), i;
    for (i = s.length - 1; i >= 0; i--) { var m = /^(.*\/)ocr\.js(\?.*)?$/.exec(s[i].src || ''); if (m) return m[1]; }
    return new URL('ocr/', location.href).href;
  })();
  var worker = null, workerP = null, seq = 0, disabled = false;

  function loadScript(src) {
    return new Promise(function (ok, no) {
      var sc = document.createElement('script');
      sc.src = src; sc.onload = function () { ok(); }; sc.onerror = function () { no(new Error('load ' + src)); };
      document.getElementsByTagName('head')[0].appendChild(sc);
    });
  }
  function getWorker() {
    if (worker) return Promise.resolve(worker);
    if (workerP) return workerP;
    workerP = (W.Tesseract ? Promise.resolve() : loadScript(base + 'tesseract.min.js')).then(function () {
      return W.Tesseract.createWorker('eng', 1, { workerPath: base + 'ocr-worker.min.js', corePath: base, langPath: base, gzip: true, workerBlobURL: false });
    }).then(function (w) { worker = w; workerP = null; return w; }, function (e) { workerP = null; throw e; });
    return workerP;
  }
  function killWorker() {
    var w = worker; worker = null; workerP = null;
    if (w) try { w.terminate(); } catch (e) { /* ignore */ }
  }

  function loadImg(b) {
    return new Promise(function (ok, no) {
      var u = URL.createObjectURL(b), im = new Image();
      im.onload = function () { ok({ im: im, u: u }); };
      im.onerror = function () { URL.revokeObjectURL(u); no(new Error('decode')); };
      im.src = u;
    });
  }
  /** صورة رمادي بعرض حوالي 1000 (زي Ocr.loadGray). */
  // v7.4: x0f/x1f (اختياري) = جزء من عرض الصورة (عمود ورقة واحدة) بيتقص من الصورة الأصلية بدقتها الكاملة
  function loadGray(b, x0f, x1f) {
    return loadImg(b).then(function (r) {
      var im = r.im, W0 = im.naturalWidth, h0 = im.naturalHeight, sx0 = 0, w0 = W0;
      if (x0f !== undefined) { sx0 = Math.max(0, Math.floor(W0 * x0f)); w0 = Math.max(1, Math.min(W0, Math.ceil(W0 * x1f)) - sx0); }
      var c = document.createElement('canvas'); c.width = w0; c.height = h0;
      var g = c.getContext('2d'); g.drawImage(im, -sx0, 0);
      URL.revokeObjectURL(r.u);
      var d = g.getImageData(0, 0, w0, h0).data, g0 = new Uint8Array(w0 * h0), i;
      for (i = 0; i < w0 * h0; i++) g0[i] = (d[i * 4] * 77 + d[i * 4 + 1] * 150 + d[i * 4 + 2] * 29) >> 8;
      var k = SHORT_SIDE / Math.min(w0, h0);
      if (w0 * k * h0 * k > MAX_PIX) k = Math.sqrt(MAX_PIX / (w0 * h0));
      if (Math.abs(k - 1) < 0.05) return { px: g0, w: w0, h: h0 };
      var w = Math.max(1, Math.floor(w0 * k)), h = Math.max(1, Math.floor(h0 * k)), px = new Uint8Array(w * h), x, y;
      for (y = 0; y < h; y++) {
        var sy = (y + 0.5) / k - 0.5, y1 = Math.floor(sy), fy = sy - y1;
        if (y1 < 0) { y1 = 0; fy = 0; }
        var y2 = Math.min(h0 - 1, y1 + 1); y1 = Math.min(h0 - 1, y1);
        for (x = 0; x < w; x++) {
          var sx = (x + 0.5) / k - 0.5, x1 = Math.floor(sx), fx = sx - x1;
          if (x1 < 0) { x1 = 0; fx = 0; }
          var x2 = Math.min(w0 - 1, x1 + 1); x1 = Math.min(w0 - 1, x1);
          var a = g0[y1 * w0 + x1] * (1 - fx) + g0[y1 * w0 + x2] * fx;
          var cc = g0[y2 * w0 + x1] * (1 - fx) + g0[y2 * w0 + x2] * fx;
          px[y * w + x] = (a * (1 - fy) + cc * fy + 0.5) | 0;
        }
      }
      return { px: px, w: w, h: h };
    });
  }
  /** أبيض وأسود حسب متوسط المنطقة (زي Ocr.threshold). */
  function threshold(g, w, h) {
    var r = Math.max(8, Math.floor(Math.min(w, h) / 40)), hm = new Uint8Array(w * h), x, y, s, n;
    for (y = 0; y < h; y++) {
      var off = y * w; s = 0; n = 0;
      for (x = 0; x <= Math.min(w - 1, r); x++) { s += g[off + x]; n++; }
      for (x = 0; x < w; x++) {
        hm[off + x] = Math.floor((s + Math.floor(n / 2)) / n);
        var add = x + r + 1, rem = x - r;
        if (add < w) { s += g[off + add]; n++; }
        if (rem >= 0) { s -= g[off + rem]; n--; }
      }
    }
    var out = new Uint8Array(w * h), cs = new Int32Array(w);
    n = 0;
    for (y = 0; y <= Math.min(h - 1, r); y++) { for (x = 0; x < w; x++) cs[x] += hm[y * w + x]; n++; }
    for (y = 0; y < h; y++) {
      var o2 = y * w;
      for (x = 0; x < w; x++) { var mean = Math.floor(cs[x] / n); out[o2 + x] = g[o2 + x] * 100 < mean * 90 ? 0 : 255; }
      var ad = y + r + 1, rm = y - r;
      if (ad < h) { for (x = 0; x < w; x++) cs[x] += hm[ad * w + x]; n++; }
      if (rm >= 0) { for (x = 0; x < w; x++) cs[x] -= hm[rm * w + x]; n--; }
    }
    return out;
  }
  /** v7.8: نسخة رمادي متنضفة من الظل (للقراية بس، مش بتتحفظ): لون الورق في كل بلاطة (أفتح 20%)
   *  بيتنعّم ويتقسم عليه، فالظل والإضاءة المش متساوية بيروحوا والحبر يفضل غامق. */
  function shadowClean(g, w, h) {
    var bs = Math.max(16, Math.round(Math.max(w, h) / 40)), gw = Math.ceil(w / bs), gh = Math.ceil(h / bs);
    var bg = new Float32Array(gw * gh), hist = new Int32Array(256), gx, gy, x, y, t, i;
    for (gy = 0; gy < gh; gy++) {
      for (gx = 0; gx < gw; gx++) {
        var x0 = gx * bs, y0 = gy * bs, x1 = Math.min(w, x0 + bs), y1 = Math.min(h, y0 + bs), n = 0;
        for (t = 0; t < 256; t++) hist[t] = 0;
        for (y = y0; y < y1; y++) for (x = x0; x < x1; x++) { hist[g[y * w + x]]++; n++; }
        var tg = Math.floor(n * 0.8), acc = 0, thr = 255;
        for (t = 0; t < 256; t++) { acc += hist[t]; if (acc >= tg) { thr = t; break; } }
        var s2 = 0, n2 = 0;
        for (t = thr; t < 256; t++) { s2 += t * hist[t]; n2 += hist[t]; }
        bg[gy * gw + gx] = n2 ? s2 / n2 : 255;
      }
    }
    function blur(a) {
      var o = new Float32Array(a.length), xx, yy, dx, dy, s3;
      for (yy = 0; yy < gh; yy++) for (xx = 0; xx < gw; xx++) {
        s3 = 0;
        for (dy = -1; dy <= 1; dy++) for (dx = -1; dx <= 1; dx++) {
          s3 += a[Math.max(0, Math.min(gh - 1, yy + dy)) * gw + Math.max(0, Math.min(gw - 1, xx + dx))];
        }
        o[yy * gw + xx] = s3 / 9;
      }
      return o;
    }
    bg = blur(blur(bg));
    var lut = new Uint8Array(256);
    for (i = 0; i < 256; i++) lut[i] = Math.max(0, Math.min(255, Math.round(255 * Math.pow(Math.min(1, i / 238), 1.25))));
    var out = new Uint8Array(w * h);
    for (y = 0; y < h; y++) {
      var fy = Math.max(0, Math.min(gh - 1, (y + 0.5) / bs - 0.5)), ya = Math.floor(fy), yb = Math.min(gh - 1, ya + 1), ty = fy - ya;
      for (x = 0; x < w; x++) {
        var fx = Math.max(0, Math.min(gw - 1, (x + 0.5) / bs - 0.5)), xa = Math.floor(fx), xb = Math.min(gw - 1, xa + 1), tx = fx - xa;
        var p = (bg[ya * gw + xa] * (1 - tx) + bg[ya * gw + xb] * tx) * (1 - ty) + (bg[yb * gw + xa] * (1 - tx) + bg[yb * gw + xb] * tx) * ty;
        var v = g[y * w + x] * 255 / (p < 40 ? 40 : p);
        out[y * w + x] = lut[v > 255 ? 255 : (v | 0)];
      }
    }
    return out;
  }
  /** v7.8: القراية التانية بتملا الخانات الفاضية بس (العدد/الإجمالي). لو الأولى مقرتش نص خالص بناخد التانية كلها. */
  function fillEmpty(a, b) {
    if (!b) return a;
    if (!a) return b;
    if (a.count !== null && a.total !== null) return a;
    if (b.count === null && b.total === null) return a;
    if (!a.hasText && a.count === null && a.total === null) return b;
    if ((a.parts || 1) !== (b.parts || 1)) return a;
    if (a.count === null && b.count !== null) { a.count = b.count; a.cStr = b.cStr; }
    if (a.total === null && b.total !== null) { a.total = b.total; a.tStr = b.tStr; }
    if (a.date === null && b.date !== null && b.date !== undefined) a.date = b.date;
    if (!a.batchNo && b.batchNo) a.batchNo = b.batchNo;
    if (!a.tid && b.tid) a.tid = b.tid;
    a.batchClosed = a.batchClosed || b.batchClosed;
    return a;
  }
  function toCanvas(px, w, h) {
    var c = document.createElement('canvas'); c.width = w; c.height = h;
    var g = c.getContext('2d'), id = g.createImageData(w, h), d = id.data, i;
    for (i = 0; i < w * h; i++) { d[i * 4] = d[i * 4 + 1] = d[i * 4 + 2] = px[i]; d[i * 4 + 3] = 255; }
    g.putImageData(id, 0, 0);
    return c;
  }
  function recognize(wk, px, w, h, psm) {
    return wk.setParameters({ tessedit_pageseg_mode: String(psm) }).then(function () {
      return wk.recognize(toCanvas(px, w, h), {}, { text: true, blocks: true });
    }).then(function (res) {
      var out = [], bl = (res && res.data && res.data.blocks) || [], i, j, k, q;
      out.words = [];
      for (i = 0; i < bl.length; i++) {
        var ps = bl[i].paragraphs || [];
        for (j = 0; j < ps.length; j++) {
          var ls = ps[j].lines || [];
          for (k = 0; k < ls.length; k++) {
            var t = String(ls[k].text || '').replace(/\n/g, ' ').trim(), b = ls[k].bbox, ws = ls[k].words || [];
            for (q = 0; q < ws.length; q++) {
              var wt = String(ws[q].text || '').trim(), wb = ws[q].bbox;
              if (wt && wb) out.words.push(new BP.Word(wt, wb.x0, wb.y0, wb.x1, wb.y1, ws[q].confidence || 0));
            }
            if (!t || !b) continue;
            out.push(new BP.Line(t, b.x0, b.y0, b.x1, b.y1));
          }
        }
      }
      return out;
    });
  }
  function withTimeout(p, ms) {
    return new Promise(function (ok, no) {
      var t = setTimeout(function () { no(new Error('timeout')); }, ms);
      p.then(function (v) { clearTimeout(t); ok(v); }, function (e) { clearTimeout(t); no(e); });
    });
  }

  /** سطر التاريخ لوحده بتكبير ×2 (PSM 7) — تأكيد لما التاريخ يتقرا مرة واحدة بس. */
  function dateLine(wk, g, lines) {
    var i, ln = null;
    for (i = 0; i < lines.length; i++) if (BP.dateReads([lines[i].text]).length) { ln = lines[i]; break; }
    if (!ln) return Promise.resolve([]);
    var ph = Math.max(4, Math.round((ln.b - ln.t) * 0.5));
    var x0 = Math.max(0, Math.floor(ln.l - ph)), y0 = Math.max(0, Math.floor(ln.t - ph));
    var x1 = Math.min(g.w, Math.ceil(ln.r + ph)), y1 = Math.min(g.h, Math.ceil(ln.b + ph));
    var cw = x1 - x0, ch = y1 - y0;
    if (cw < 8 || ch < 4) return Promise.resolve([]);
    var k = 2, w = cw * k, h = ch * k, px = new Uint8Array(w * h), x, y;
    for (y = 0; y < h; y++) for (x = 0; x < w; x++) px[y * w + x] = g.px[(y0 + Math.floor(y / k)) * g.w + x0 + Math.floor(x / k)];
    return recognize(wk, px, w, h, 7).then(function (ls) {
      var t = [], j; for (j = 0; j < ls.length; j++) t.push(ls[j].text);
      return BP.dateReads(t);
    }, function () { return []; });
  }
  /** قراية ورقة (أو الصورة كلها): قرايتين زي Ocr.java + تأكيد التاريخ + رقم الباتش. */
  function readGray(wk, g, until, my, findCols) {
    var o = { a: null, b: null, words: [], rows: [], cols: [] }, la = null;
    var bw = threshold(g.px, g.w, g.h);
    var left = function () { return until - Date.now(); };
    return withTimeout(recognize(wk, bw, g.w, g.h, 4), Math.max(1, left())).then(function (lines) {
      la = lines; o.words = lines.words || [];
      o.a = BP.read(lines);
      o.rows = BP.rowsOf(lines);
      if (findCols) {
        o.cols = BP.columns(o.words, g.w, g.h);
        if (o.cols.length >= 2) return; // كل ورقة هتتقرا لوحدها
      }
      var sure = o.a.count !== null && o.a.cStr >= 2 && o.a.total !== null && o.a.tStr >= 2;
      if (!sure && my === seq && left() > 0) {
        return withTimeout(recognize(wk, g.px, g.w, g.h, 6), left()).then(function (l2) { o.b = BP.read(l2); o.rows = o.rows.concat(BP.rowsOf(l2)); }, function (e) {
          if (String(e.message) === 'timeout') { killWorker(); o.dead = true; }
        });
      }
    }).then(function () {
      if (o.cols.length >= 2) return;
      var reads = BP.dateReads(o.rows);
      o.date = BP.sureDate(reads);
      if (o.date === null && reads.length && !o.dead && my === seq && left() > 0) {
        return withTimeout(dateLine(wk, g, la), left()).then(function (r2) {
          o.date = BP.sureDate(reads.concat(r2));
        }, function () { /* التاريخ يفضل مش متأكد */ });
      }
    }).then(function () {
      if (o.cols.length >= 2) return o;
      var a = o.a, b = o.b;
      var r = b === null ? BP.single(a) : BP.combine(a, b);
      var m = a.hasText ? a : (b !== null && b.hasText ? b : a);
      r.hasText = m.hasText; r.summary = m.summary || (b !== null && b.summary);
      r.reprint = m.reprint || (b !== null && b.reprint);
      r.batchClosed = a.batchClosed || (b !== null && b.batchClosed);
      // v7.4: التاريخ بيتكتب بس لو اتقرا مرتين (قراية واحدة غلط زي 05 ← 08 متطلعش تنبيه)
      r.date = o.date;
      r.batchNo = BP.batchNo(o.rows); r.tid = BP.tidOf(o.rows);
      o.r = r;
      return o;
    });
  }
  /** v7.4: كل ورقة لوحدها، والجمع زي A2R (sumBatchSheets): لازم كل الأوراق تتقرا وإلا الخانات تفضل فاضية. */
  // v7.4.1: كلمات القراية الأولى (الصورة كلها) اللي جوه عمود الورقة → قراية زيادة ببلاش
  function wordsRead(words, c) {
    var ls = [], i, wd, cx;
    for (i = 0; i < words.length; i++) {
      wd = words[i]; cx = (wd.l + wd.r) / 2;
      if (cx >= c[0] && cx < c[1]) ls.push(new BP.Line(wd.text, wd.l, wd.t, wd.r, wd.b));
    }
    return ls.length >= 6 ? BP.read(ls) : null;
  }
  // v7.4.1: لو الورقة متقريتش بالقرايتين: قرايتين كمان بطريقة تانية + كلمات القراية الأولى، وتصويت
  function retrySlip(wk, g, o, extra, until, my) {
    var reads = [o.a, o.b, extra], bw = null;
    var left = function () { return until - Date.now(); };
    function more(px, psm) {
      if (my !== seq || left() <= 0 || o.dead) return Promise.resolve();
      return withTimeout(recognize(wk, px, g.w, g.h, psm), left()).then(function (ls) { reads.push(BP.read(ls)); }, function (e) {
        if (String(e.message) === 'timeout') { killWorker(); o.dead = true; }
      });
    }
    function done() { var v = BP.vote(reads); return v.count !== null && v.total !== null; }
    if (done()) return Promise.resolve(BP.vote(reads));
    bw = threshold(g.px, g.w, g.h);
    return more(bw, 6).then(function () {
      if (done()) return;
      return more(g.px, 4);
    }).then(function () { return BP.vote(reads); });
  }
  function readSlips(wk, blob, gw, cols, until, my, words) {
    var res = [], k = 0;
    function next() {
      if (k >= cols.length) return Promise.resolve(res);
      var c = cols[k++], gg = null;
      return loadGray(blob, c[0] / gw, c[1] / gw).then(function (g) {
        if (my !== seq) throw new Error('cancelled');
        gg = g;
        return readGray(wk, g, until, my);
      }).then(function (o) {
        var r = o.r;
        if (r.count !== null && r.total !== null) { res.push(r); return next(); }
        return retrySlip(wk, gg, o, wordsRead(words || [], c), until, my).then(function (v) {
          if (v.count !== null && v.total !== null) { r.count = v.count; r.total = v.total; r.cStr = v.cStr; r.tStr = v.tStr; }
          res.push(r); return next();
        });
      });
    }
    return next();
  }
  function multiResult(rs) {
    var ok = [], i, x, r, miss = [], dates = [], nos = [], dup = false;
    for (i = 0; i < rs.length; i++) {
      x = rs[i];
      if (x.count === null || x.total === null) miss.push(i + 1); else ok.push(x);
      dates.push(x.date); nos.push(x.batchNo || null);
    }
    if (miss.length) { r = new BP.Result(null, null); r.missing = miss.length; r.missList = miss; }
    else r = BP.sum(ok);
    for (i = 0; i < rs.length; i++) for (var j = i + 1; j < rs.length; j++) {
      var a = rs[i], b = rs[j];
      if (a.batchNo && a.batchNo === b.batchNo) {
        if (!a.tid || !b.tid || a.tid === b.tid) dup = true;
        else { var dd = 0, q; for (q = 0; q < a.tid.length && q < b.tid.length; q++) if (a.tid.charAt(q) !== b.tid.charAt(q)) dd++; if (dd <= 1) dup = true; }
      }
    }
    r.slips = rs.length; r.dates = dates; r.batchNos = nos; r.dup = dup;
    r.hasText = false; r.summary = false; r.reprint = false; r.batchClosed = false;
    for (i = 0; i < rs.length; i++) {
      x = rs[i];
      r.hasText = r.hasText || x.hasText; r.summary = r.summary || x.summary; r.reprint = r.reprint || x.reprint; r.batchClosed = r.batchClosed || x.batchClosed;
    }
    // التاريخ العام: لو كل الأوراق المتأكدة نفس التاريخ
    var d = null, same = true;
    for (i = 0; i < dates.length; i++) if (dates[i] !== null) { if (d === null) d = dates[i]; else if (d !== dates[i]) same = false; }
    r.date = same ? d : null;
    return r;
  }

  function read(blob, cb) {
    var my = ++seq, t0 = Date.now(), out = null, err = null, g = null, until = 0, wk0 = null;
    if (disabled) { cb(null, 'disabled', 0); return; }
    loadGray(blob).then(function (gr) {
      g = gr;
      return getWorker()['catch'](function (e) { disabled = true; throw new Error('lib: ' + e); });
    }).then(function (wk) {
      if (my !== seq) throw new Error('cancelled');
      wk0 = wk;
      until = Date.now() + TIMEOUT_MS;
      return readGray(wk, g, until, my, true);
    }).then(function (o) {
      out = o.r || null;
      var cols = o.cols;
      if (cols.length >= 2 && my === seq) {
        // ورقتين أو أكتر جنب بعض: القراية الكاملة مش نافعة (Tesseract بيلزق السطور) → كل ورقة لوحدها
        return readSlips(wk0, blob, g.w, cols, until, my, o.words).then(function (rs) { out = multiResult(rs); }, function (e) {
          var m = String(e && e.message || e);
          if (m === 'cancelled') throw e;
          var r = new BP.Result(null, null); r.slips = cols.length; r.missing = cols.length; r.hasText = o.a.hasText; r.batchClosed = o.a.batchClosed;
          out = r;
          if (m === 'timeout') killWorker();
        });
      }
      // v7.8: ورقة واحدة والعدد أو الإجمالي فاتوا → قراية تانية من نسخة متنضفة من الظل (للقراية بس)
      if (out !== null && (out.count === null || out.total === null) && !o.dead && my === seq && until - Date.now() > 4000) {
        var gc = { px: shadowClean(g.px, g.w, g.h), w: g.w, h: g.h };
        return readGray(wk0, gc, until, my).then(function (o2) {
          if (my === seq && o2 && o2.r) out = fillEmpty(out, o2.r);
        }, function (e) {
          if (String(e && e.message || e) === 'timeout') killWorker();
        });
      }
    })['catch'](function (e) {
      err = String(e && e.message || e);
      if (err === 'timeout') killWorker();
    }).then(function () {
      var ms = Date.now() - t0;
      if (my !== seq || err === 'cancelled') { cb(null, 'cancelled', ms); return; }
      if (out === null) { cb(null, err || 'empty', ms); return; }
      cb(out, err, ms);
    });
  }
  W.A2ROCR = { read: read, cancel: function () { seq++; }, _shadowClean: shadowClean, _fillEmpty: fillEmpty };
})();
