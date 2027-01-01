package com.a2r.cam;

/**
 * فلاتر A2R (نفس الأسامي والترتيب والمعادلات) — بتشتغل صف صف عشان الذاكرة (أندرويد 4.1+).
 * نفس الكود بالظبط موجود JavaScript في نسخة الموقع (web_shim.js → FLT) علشان النتيجة تطلع واحدة.
 *  receipt «إيصال» | thermal «حراري باهت» | receiptBw «فوتوكوبي» | adaptive «تلقائي» | original «أصلي»
 *  gentle «تحسين خفيف» | clean «تنضيف» | levels «ضبط مستويات» | document «مستند» | lighten «تفتيح» | sharpen «حدة»
 */
final class Flt {
    interface Px {
        int w();
        int h();
        void get(int y, int[] row);
        void set(int y, int[] row);
    }

    private Flt() {}

    /** أسامي CAM القديمة (قبل v6). */
    static String norm(String f) {
        if (f == null || f.length() == 0) return "adaptive";
        if (f.equals("auto")) return "adaptive";
        if (f.equals("bw")) return "receiptBw";
        if (f.equals("orig")) return "original";
        return f;
    }

    /** بيطبّق الفلتر وبيرجّع اسم الفلتر اللي اتطبق فعلاً (للتلقائي). */
    static String apply(Px p, String filter) { return apply(p, filter, 0, 0, 0); }

    // v7: التباين/السطوع زي editMatrix بتاع A2R: k = 1 + تباين، الإزاحة = k·(t0 − 127.5) + 127.5 + سطوع·100
    static double[] edit(double[] m, double c, double b) {
        if (c == 0 && b == 0) return m;
        double k = 1 + c;
        double[] o = m != null ? m.clone() : new double[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
        for (int i = 0; i < 3; i++) {
            o[i * 4] *= k; o[i * 4 + 1] *= k; o[i * 4 + 2] *= k;
            o[i * 4 + 3] = k * (o[i * 4 + 3] - 127.5) + 127.5 + b * 100;
        }
        return o;
    }

    private static double num(double v, double lo, double hi) { if (v != v) return 0; return v < lo ? lo : (v > hi ? hi : v); }

    static boolean isClean(String f) { return f.equals("receipt") || f.equals("thermal") || f.equals("receiptBw") || f.equals("clean"); }

    /** c = تباين −0.5..1، b = سطوع −1..1، s = حدة 0..1 (زي محرر A2R). */
    static String apply(Px p, String filter, double c0, double b0, double s0) {
        String f = norm(filter);
        double c = num(c0, -0.5, 1), b = num(b0, -1, 1), sh = num(s0, 0, 1);
        int w = p.w(), h = p.h();
        if (w < 1 || h < 1) return f;
        int[] sm = null;
        int sw = 0, shh = 0;
        if (f.equals("adaptive") || f.equals("levels")) {
            int[] d = sample(p);
            sw = d[0]; shh = d[1];
            sm = new int[sw * shh];
            System.arraycopy(d, 2, sm, 0, sw * shh);
        }
        if (f.equals("adaptive")) f = choose(sm, sw, shh);
        // effSharpness: فلتر «حدة» بحد أدنى 0.7، والقوة الفعلية = 0.8 × (أقصى 0.9) زي _sharpenJob
        double eff = f.equals("sharpen") ? Math.max(sh, 0.7) : sh;
        double k = Math.min(0.9, Math.max(0, eff * 0.8));
        if (isClean(f)) {
            if (f.equals("receipt")) clean(p, false, false, false);
            else if (f.equals("thermal")) clean(p, true, false, false);
            else if (f.equals("receiptBw")) clean(p, true, false, true);
            else clean(p, false, true, false);
            if (c != 0 || b != 0 || k > 0) matrix(p, edit(null, c, b), k);
            return f;
        }
        double[] m = null;
        if (f.equals("gentle")) m = diag(1.08, -7);
        else if (f.equals("lighten")) m = diag(1.1, 38);
        else if (f.equals("document")) m = sat(0.75, 1.35, 127.5 * (1 - 1.35) + 22);
        else if (f.equals("levels")) m = levels(sm);
        else if (!f.equals("sharpen")) f = "original";
        m = edit(m, c, b);
        if (m != null || k > 0) matrix(p, m, k);
        return f;
    }

    /** v7: قص الهوامش البيضاء زي _trimJob بتاع A2R. بيرجّع {x0, y0, w, h} أو null لو مفيش داعي. */
    static int[] trimRect(Px p) {
        int w = p.w(), h = p.h();
        int[] rows = new int[h], cols = new int[w], row = new int[w];
        for (int y = 0; y < h; y++) {
            p.get(y, row);
            for (int x = 0; x < w; x++) {
                int v = row[x];
                if (((v >> 16) & 255) + ((v >> 8) & 255) + (v & 255) < 744) { rows[y]++; cols[x]++; }
            }
        }
        int y0 = 0, y1 = h - 1, x0 = 0, x1 = w - 1;
        while (y0 < h && rows[y0] < 2) y0++;
        while (y1 > y0 && rows[y1] < 2) y1--;
        while (x0 < w && cols[x0] < 2) x0++;
        while (x1 > x0 && cols[x1] < 2) x1--;
        if (y0 >= y1 || x0 >= x1) return null;
        int px = Math.max(6, (int) Math.round(w * 0.03)), py = Math.max(6, (int) Math.round(h * 0.02));
        x0 = Math.max(0, x0 - px); x1 = Math.min(w - 1, x1 + px); y0 = Math.max(0, y0 - py); y1 = Math.min(h - 1, y1 + py);
        int nw = x1 - x0 + 1, nh = y1 - y0 + 1;
        if (nw < w * 0.2 || nh < h * 0.1 || (double) nw * nh > (double) w * h * 0.97) return null;
        return new int[]{x0, y0, nw, nh};
    }

    // ---------------- عينة صغيرة (160) ----------------
    /** [w, h, pixels...] متوسط مربعات (ثابت في الجافا والـJS). */
    static int[] sample(Px p) {
        int w = p.w(), h = p.h();
        double k = Math.min(1.0, 160.0 / Math.max(w, h));
        int sw = Math.max(1, (int) Math.round(w * k)), sh = Math.max(1, (int) Math.round(h * k));
        int[] o = new int[2 + sw * sh];
        o[0] = sw; o[1] = sh;
        int[] row = new int[w];
        int[] xs = new int[w];
        for (int x = 0; x < w; x++) xs[x] = Math.min(sw - 1, (int) ((long) x * sw / w));
        long[] ar = new long[sw], ag = new long[sw], ab = new long[sw];
        int[] an = new int[sw];
        int ty = 0;
        for (int y = 0; y < h; y++) {
            int t = Math.min(sh - 1, (int) ((long) y * sh / h));
            if (t != ty) { flush(o, ty, sw, ar, ag, ab, an); ty = t; }
            p.get(y, row);
            for (int x = 0; x < w; x++) {
                int c = row[x], j = xs[x];
                ar[j] += (c >> 16) & 255; ag[j] += (c >> 8) & 255; ab[j] += c & 255; an[j]++;
            }
        }
        flush(o, ty, sw, ar, ag, ab, an);
        return o;
    }

    private static void flush(int[] o, int ty, int sw, long[] ar, long[] ag, long[] ab, int[] an) {
        for (int j = 0; j < sw; j++) {
            int n = Math.max(1, an[j]);
            int r = (int) ((ar[j] + n / 2) / n), g = (int) ((ag[j] + n / 2) / n), b = (int) ((ab[j] + n / 2) / n);
            o[2 + ty * sw + j] = 0xFF000000 | (r << 16) | (g << 8) | b;
            ar[j] = 0; ag[j] = 0; ab[j] = 0; an[j] = 0;
        }
    }

    private static int lum(int c) { return ((((c >> 16) & 255) * 54 + ((c >> 8) & 255) * 183 + (c & 255) * 19) >> 8); }

    private static int pct(int[] hist, int n, double p) {
        int target = (int) Math.floor(n * p), acc = 0;
        for (int t = 0; t < 256; t++) { acc += hist[t]; if (acc >= target) return t; }
        return 255;
    }

    /** chooseImageFilter بتاع A2R: إيصال / حراري باهت / فوتوكوبي. */
    static String choose(int[] px, int w, int h) {
        int[] hist = new int[256];
        int n = 0, colored = 0, dark = 0, ink = 0;
        int x0 = (int) Math.floor(w * .12), x1 = (int) Math.ceil(w * .88);
        int y0 = (int) Math.floor(h * .12), y1 = (int) Math.ceil(h * .88);
        for (int y = y0; y < y1 && y < h; y++) for (int x = x0; x < x1 && x < w; x++) {
            int c = px[y * w + x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            int l = (r * 54 + g * 183 + b * 19) >> 8;
            hist[l]++;
            if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) > 38) colored++;
            if (l < 120) dark++;
            if (l < 210) ink++;
            n++;
        }
        if (n < 16) return "receipt";
        int low = pct(hist, n, .08), mid = pct(hist, n, .50), high = pct(hist, n, .92);
        if (colored / (double) n > .07 || mid < 170 || high < 205) return "receipt";
        if (high - low < 65 || (dark / (double) n < .015 && ink / (double) n > .015)) return "thermal";
        if (mid > 218 && dark / (double) n >= .015) return "receiptBw";
        return "receipt";
    }

    // ---------------- مصفوفات الألوان (editMatrix في A2R) ----------------
    private static double[] diag(double c, double t0) {
        return new double[]{c, 0, 0, t0, 0, c, 0, t0, 0, 0, c, t0};
    }

    private static double[] sat(double s, double c, double t0) {
        double lr = 0.2126, lg = 0.7152, lb = 0.0722;
        return new double[]{
                c * (lr * (1 - s) + s), c * lg * (1 - s), c * lb * (1 - s), t0,
                c * lr * (1 - s), c * (lg * (1 - s) + s), c * lb * (1 - s), t0,
                c * lr * (1 - s), c * lg * (1 - s), c * (lb * (1 - s) + s), t0};
    }

    /** «ضبط مستويات»: أدنى حبر (1%) وأعلى ورق لكل قناة (85%). */
    private static double[] levels(int[] px) {
        int n = px.length;
        int[] hl = new int[256], hr = new int[256], hg = new int[256], hb = new int[256];
        for (int i = 0; i < n; i++) {
            int c = px[i];
            hl[lum(c)]++; hr[(c >> 16) & 255]++; hg[(c >> 8) & 255]++; hb[c & 255]++;
        }
        if (n < 16) return diag(1, 0);
        int lo = Math.max(0, Math.min(90, pct(hl, n, 0.01)));
        int[][] hc = {hr, hg, hb};
        double[] m = new double[12];
        for (int c = 0; c < 3; c++) {
            int hi = Math.max(lo + 70, Math.min(255, pct(hc[c], n, 0.85)));
            double sc = 255.0 / Math.max(40.0, hi - lo);
            m[c * 4 + c] = sc;
            m[c * 4 + 3] = -sc * lo;
        }
        return m;
    }

    private static int cl(double v) { return v < 0 ? 0 : (v > 255 ? 255 : (int) Math.round(v)); }

    /** m = null → من غير مصفوفة. k > 0 → حدة (Unsharp 3x3) بعدها. */
    static void matrix(Px p, double[] m, double k) {
        int w = p.w(), h = p.h();
        int[] a = new int[w], b = new int[w], c = new int[w], o = new int[w];
        int[] t;
        p.get(0, b); mrow(b, m);
        if (h > 1) { p.get(1, c); mrow(c, m); }
        if (k <= 0) {
            p.set(0, b);
            for (int y = 1; y < h; y++) {
                if (y > 1) { p.get(y, c); mrow(c, m); }
                p.set(y, c);
            }
            return;
        }
        p.set(0, b);
        for (int y = 1; y < h - 1; y++) {
            t = a; a = b; b = c; c = t;
            p.get(y + 1, c); mrow(c, m);
            sharpRow(a, b, c, o, w, k, false);
            p.set(y, o);
        }
        if (h > 1) p.set(h - 1, c);
    }

    private static void mrow(int[] r, double[] m) {
        if (m == null) return;
        for (int x = 0; x < r.length; x++) {
            int v = r[x];
            double R = (v >> 16) & 255, G = (v >> 8) & 255, B = v & 255;
            int nr = cl(m[0] * R + m[1] * G + m[2] * B + m[3]);
            int ng = cl(m[4] * R + m[5] * G + m[6] * B + m[7]);
            int nb = cl(m[8] * R + m[9] * G + m[10] * B + m[11]);
            r[x] = 0xFF000000 | (nr << 16) | (ng << 8) | nb;
        }
    }

    /** صف y من الصورة المتظبطة (b) بالحدة باستعمال الصف اللي فوقه (a) واللي تحته (c). */
    private static void sharpRow(int[] a, int[] b, int[] c, int[] o, int w, double k, boolean th) {
        o[0] = b[0];
        if (w > 1) o[w - 1] = b[w - 1];
        for (int x = 1; x < w - 1; x++) {
            int v = b[x];
            int r = (v >> 16) & 255, g = (v >> 8) & 255, bl = v & 255;
            if (th && r > 246 && g > 246 && bl > 246) { o[x] = v; continue; }
            int L = b[x - 1], R = b[x + 1], U = a[x], D = c[x];
            int nr = cl(r * (1 + 4 * k) - k * (((L >> 16) & 255) + ((R >> 16) & 255) + ((U >> 16) & 255) + ((D >> 16) & 255)));
            int ng = cl(g * (1 + 4 * k) - k * (((L >> 8) & 255) + ((R >> 8) & 255) + ((U >> 8) & 255) + ((D >> 8) & 255)));
            int nb = cl(bl * (1 + 4 * k) - k * ((L & 255) + (R & 255) + (U & 255) + (D & 255)));
            o[x] = 0xFF000000 | (nr << 16) | (ng << 8) | nb;
        }
    }

    // ---------------- _cleanJob بتاع A2R (إيصال/حراري/فوتوكوبي/تنضيف) ----------------
    static void clean(Px p, boolean th, boolean plain, boolean photocopy) {
        int w = p.w(), h = p.h();
        int bs = Math.max(th ? 12 : 16, (int) Math.round(Math.max(w, h) / (th ? 48.0 : 40.0)));
        int gw = (w + bs - 1) / bs, gh = (h + bs - 1) / bs;
        double[] b0 = new double[gw * gh], b1 = new double[gw * gh], b2 = new double[gw * gh];
        int[] hist = new int[256];
        int[] buf = new int[w * bs];
        int[] row = new int[w];
        for (int gy = 0; gy < gh; gy++) {
            int y0 = gy * bs, y1 = Math.min(h, y0 + bs);
            for (int y = y0; y < y1; y++) {
                p.get(y, row);
                System.arraycopy(row, 0, buf, (y - y0) * w, w);
            }
            for (int gx = 0; gx < gw; gx++) {
                int x0 = gx * bs, x1 = Math.min(w, x0 + bs);
                for (int t = 0; t < 256; t++) hist[t] = 0;
                for (int y = y0; y < y1; y++) {
                    int o = (y - y0) * w;
                    for (int x = x0; x < x1; x++) hist[lum(buf[o + x])]++;
                }
                int target = (int) Math.floor((x1 - x0) * (y1 - y0) * 0.8), acc = 0, thr = 255;
                for (int t = 0; t < 256; t++) { acc += hist[t]; if (acc >= target) { thr = t; break; } }
                long sr = 0, sg = 0, sb = 0;
                int n = 0;
                for (int y = y0; y < y1; y++) {
                    int o = (y - y0) * w;
                    for (int x = x0; x < x1; x++) {
                        int c = buf[o + x];
                        if (lum(c) >= thr) { sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255; n++; }
                    }
                }
                int kk = gy * gw + gx;
                if (n > 0) { b0[kk] = sr / (double) n; b1[kk] = sg / (double) n; b2[kk] = sb / (double) n; }
                else { b0[kk] = 255; b1[kk] = 255; b2[kk] = 255; }
            }
        }
        buf = null;
        b0 = blur(blur(b0, gw, gh), gw, gh);
        b1 = blur(blur(b1, gw, gh), gw, gh);
        b2 = blur(blur(b2, gw, gh), gw, gh);
        double wp = th ? 242.0 : (plain ? 255.0 : 238.0);
        double gam = photocopy ? 1.25 : (th ? 1.65 : (plain ? 1.0 : 1.25));
        double black = photocopy ? 45.0 : 0.0;
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            double t = (i - black) / (wp - black);
            if (t < 0) t = 0; if (t > 1) t = 1;
            lut[i] = cl(255.0 * Math.pow(t, gam));
        }
        int[] cx0 = new int[w], cx1 = new int[w];
        double[] ctx = new double[w];
        for (int x = 0; x < w; x++) {
            double fx = (x + 0.5) / bs - 0.5;
            if (fx < 0) fx = 0; if (fx > gw - 1.0) fx = gw - 1.0;
            cx0[x] = (int) Math.floor(fx);
            cx1[x] = Math.min(gw - 1, cx0[x] + 1);
            ctx[x] = fx - cx0[x];
        }
        double k = th ? 0.30 : (plain ? 0.15 : 0.35);
        CleanMap cm = new CleanMap(w, bs, gw, gh, b0, b1, b2, lut, cx0, cx1, ctx, photocopy);
        int[] a = new int[w], b = new int[w], c = new int[w], o = new int[w], t;
        p.get(0, b); cm.map(0, b);
        if (h > 1) { p.get(1, c); cm.map(1, c); }
        p.set(0, b);
        for (int y = 1; y < h - 1; y++) {
            t = a; a = b; b = c; c = t;
            p.get(y + 1, c); cm.map(y + 1, c);
            sharpRow(a, b, c, o, w, k, th);
            p.set(y, o);
        }
        if (h > 1) p.set(h - 1, c);
    }

    private static final class CleanMap {
        final int w, bs, gw, gh;
        final double[] b0, b1, b2, ctx;
        final int[] lut, cx0, cx1;
        final boolean photocopy;

        CleanMap(int w, int bs, int gw, int gh, double[] b0, double[] b1, double[] b2, int[] lut,
                 int[] cx0, int[] cx1, double[] ctx, boolean photocopy) {
            this.w = w; this.bs = bs; this.gw = gw; this.gh = gh; this.b0 = b0; this.b1 = b1; this.b2 = b2;
            this.lut = lut; this.cx0 = cx0; this.cx1 = cx1; this.ctx = ctx; this.photocopy = photocopy;
        }

        void map(int y, int[] r) {
            double fy = (y + 0.5) / bs - 0.5;
            if (fy < 0) fy = 0; if (fy > gh - 1.0) fy = gh - 1.0;
            int y0 = (int) Math.floor(fy), y1 = Math.min(gh - 1, y0 + 1);
            double ty = fy - y0;
            for (int x = 0; x < w; x++) {
                double tx = ctx[x];
                int a0 = y0 * gw + cx0[x], a1 = y0 * gw + cx1[x], c0 = y1 * gw + cx0[x], c1 = y1 * gw + cx1[x];
                double pr = (b0[a0] * (1 - tx) + b0[a1] * tx) * (1 - ty) + (b0[c0] * (1 - tx) + b0[c1] * tx) * ty;
                double pg = (b1[a0] * (1 - tx) + b1[a1] * tx) * (1 - ty) + (b1[c0] * (1 - tx) + b1[c1] * tx) * ty;
                double pb = (b2[a0] * (1 - tx) + b2[a1] * tx) * (1 - ty) + (b2[c0] * (1 - tx) + b2[c1] * tx) * ty;
                int v = r[x];
                double vr = ((v >> 16) & 255) * 255.0 / (pr < 40 ? 40 : pr);
                double vg = ((v >> 8) & 255) * 255.0 / (pg < 40 ? 40 : pg);
                double vb = (v & 255) * 255.0 / (pb < 40 ? 40 : pb);
                if (vr > 255) vr = 255;
                if (vg > 255) vg = 255;
                if (vb > 255) vb = 255;
                int R, G, B;
                if (photocopy) {
                    int l = cl((vr * 54 + vg * 183 + vb * 19) / 256);
                    R = G = B = lut[l];
                } else {
                    R = lut[(int) Math.round(vr)]; G = lut[(int) Math.round(vg)]; B = lut[(int) Math.round(vb)];
                }
                r[x] = 0xFF000000 | (R << 16) | (G << 8) | B;
            }
        }
    }

    private static double[] blur(double[] g, int gw, int gh) {
        double[] o = new double[g.length];
        for (int y = 0; y < gh; y++) for (int x = 0; x < gw; x++) {
            double s = 0;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                int yy = Math.max(0, Math.min(gh - 1, y + dy)), xx = Math.max(0, Math.min(gw - 1, x + dx));
                s += g[yy * gw + xx];
            }
            o[y * gw + x] = s / 9;
        }
        return o;
    }
}
