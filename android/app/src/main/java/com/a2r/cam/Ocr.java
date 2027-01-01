package com.a2r.cam;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.StatFs;
import android.util.Log;

import com.googlecode.tesseract.android.ResultIterator;
import com.googlecode.tesseract.android.TessBaseAPI;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * قراية «عدد المعاملات» و«الإجمالي» من صورة الباتش بـ Tesseract (شغال من أندرويد 4.1).
 * بيشتغل في خيط لوحده (مش نفس خيط الصور) فمبيعطلش أي حاجة، ولو فشل الخانات بتفضل فاضية.
 */
final class Ocr {
    private static final String TAG = "A2R-OCR";
    static final long TIMEOUT_MS = 60000;      // أقصى وقت للقرايتين مع بعض
    private static final int SHORT_SIDE = 1000; // عرض الورقة بعد التكبير/التصغير
    private static final int MAX_PIX = 3000000; // حد البكسلات (ذاكرة الموبايلات الضعيفة)
    private static final String TRAINED = "eng.traineddata";
    private static final long TRAINED_SIZE = 4113088L;

    static final Object OCR_LOCK = new Object();
    static final long SYNC_TIMEOUT_MS = 25000;
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static volatile boolean disabled = false;
    private static volatile int seq = 0;
    private static volatile TessBaseAPI running = null;

    interface Done { void done(BatchParser.Result r, String err, long ms); }

    private Ocr() {}

    /** نسخ ملف اللغة من جوه التطبيق لملفات التطبيق (مرة واحدة). */
    private static File dataDir(Context c) throws Exception {
        File base = new File(c.getFilesDir(), "tess");
        File td = new File(base, "tessdata");
        File f = new File(td, TRAINED);
        if (f.isFile() && f.length() == TRAINED_SIZE) return base;
        td.mkdirs();
        long free;
        try {
            StatFs st = new StatFs(c.getFilesDir().getAbsolutePath());
            free = (long) st.getAvailableBlocks() * (long) st.getBlockSize();
        } catch (Throwable t) { free = Long.MAX_VALUE; }
        if (free < TRAINED_SIZE + 3 * 1024 * 1024) throw new Exception("no space");
        File tmp = new File(td, TRAINED + ".tmp");
        AssetManager am = c.getAssets();
        InputStream in = null; OutputStream out = null;
        try {
            in = am.open("tessdata/" + TRAINED);
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            if (in != null) try { in.close(); } catch (Exception e) { /* ignore */ }
            if (out != null) try { out.close(); } catch (Exception e) { /* ignore */ }
        }
        if (tmp.length() != TRAINED_SIZE || !tmp.renameTo(f)) { tmp.delete(); throw new Exception("copy"); }
        return base;
    }

    /** صورة الورقة رمادي (بايت لكل بكسل)، عرض الورقة حوالي 1000 بكسل. */
    static final class Gray { byte[] px; int w, h; }

    private static Bitmap decodeSampled(File f) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sw = Math.min(o.outWidth, o.outHeight);
        int sample = 1;
        while (sw / (sample * 2) >= SHORT_SIDE && (long) (o.outWidth / sample) * (o.outHeight / sample) > MAX_PIX) sample *= 2;
        Bitmap b = null;
        for (int tries = 0; tries < 3 && b == null; tries++) {
            try {
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                o2.inPreferredConfig = Bitmap.Config.RGB_565; // نص الذاكرة
                b = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
            } catch (OutOfMemoryError e) { System.gc(); sample *= 2; }
        }
        return b;
    }

    private static Gray loadGray(File f) {
        Bitmap b = decodeSampled(f);
        if (b == null) return null;
        return grayOf(b);
    }

    /** v7.4: عمود ورقة واحدة (x0f/x1f من عرض الصورة) بيتقص من الصورة الأصلية بدقتها الكاملة. */
    private static Gray loadGrayRegion(File f, float x0f, float x1f) {
        Bitmap b = decodeSampled(f);
        if (b == null) return null;
        int sx = Math.max(0, (int) Math.floor(b.getWidth() * x0f));
        int cw = Math.max(1, Math.min(b.getWidth(), (int) Math.ceil(b.getWidth() * x1f)) - sx);
        Bitmap c = null;
        try { c = Bitmap.createBitmap(b, sx, 0, cw, b.getHeight()); } catch (Throwable t) { b.recycle(); return null; }
        b.recycle();
        return grayOf(c);
    }

    private static Gray grayOf(Bitmap b) {
        int w0 = b.getWidth(), h0 = b.getHeight();
        byte[] g0 = new byte[w0 * h0];
        int[] row = new int[w0];
        for (int y = 0; y < h0; y++) {
            b.getPixels(row, 0, w0, 0, y, w0, 1);
            int off = y * w0;
            for (int x = 0; x < w0; x++) {
                int p = row[x];
                g0[off + x] = (byte) ((((p >> 16) & 255) * 77 + ((p >> 8) & 255) * 150 + (p & 255) * 29) >> 8);
            }
        }
        b.recycle();
        double k = SHORT_SIDE / (double) Math.min(w0, h0);
        if ((double) w0 * k * h0 * k > MAX_PIX) k = Math.sqrt(MAX_PIX / ((double) w0 * h0));
        Gray g = new Gray();
        if (Math.abs(k - 1) < 0.05) { g.px = g0; g.w = w0; g.h = h0; return g; }
        int w = Math.max(1, (int) (w0 * k)), h = Math.max(1, (int) (h0 * k));
        byte[] px = new byte[w * h];
        // تكبير/تصغير خطي
        for (int y = 0; y < h; y++) {
            double sy = (y + 0.5) / k - 0.5;
            int y1 = (int) Math.floor(sy); double fy = sy - y1;
            if (y1 < 0) { y1 = 0; fy = 0; }
            int y2 = Math.min(h0 - 1, y1 + 1); y1 = Math.min(h0 - 1, y1);
            for (int x = 0; x < w; x++) {
                double sx = (x + 0.5) / k - 0.5;
                int x1 = (int) Math.floor(sx); double fx = sx - x1;
                if (x1 < 0) { x1 = 0; fx = 0; }
                int x2 = Math.min(w0 - 1, x1 + 1); x1 = Math.min(w0 - 1, x1);
                double a = (g0[y1 * w0 + x1] & 255) * (1 - fx) + (g0[y1 * w0 + x2] & 255) * fx;
                double c = (g0[y2 * w0 + x1] & 255) * (1 - fx) + (g0[y2 * w0 + x2] & 255) * fx;
                px[y * w + x] = (byte) (int) (a * (1 - fy) + c * fy + 0.5);
            }
        }
        g.px = px; g.w = w; g.h = h;
        return g;
    }

    /** أبيض وأسود حسب متوسط المنطقة حوالين كل بكسل (ورق حراري بإضاءة مش متساوية). */
    static byte[] threshold(byte[] g, int w, int h) {
        int r = Math.max(8, Math.min(w, h) / 40);
        byte[] hm = new byte[w * h];
        for (int y = 0; y < h; y++) {
            int off = y * w, s = 0, n = 0;
            for (int x = 0; x <= Math.min(w - 1, r); x++) { s += g[off + x] & 255; n++; }
            for (int x = 0; x < w; x++) {
                hm[off + x] = (byte) ((s + n / 2) / n);
                int add = x + r + 1, rem = x - r;
                if (add < w) { s += g[off + add] & 255; n++; }
                if (rem >= 0) { s -= g[off + rem] & 255; n--; }
            }
        }
        byte[] out = new byte[w * h];
        int[] cs = new int[w];
        int n = 0;
        for (int y = 0; y <= Math.min(h - 1, r); y++) { for (int x = 0; x < w; x++) cs[x] += hm[y * w + x] & 255; n++; }
        for (int y = 0; y < h; y++) {
            int off = y * w;
            for (int x = 0; x < w; x++) {
                int mean = cs[x] / n;
                out[off + x] = (byte) ((g[off + x] & 255) * 100 < mean * 90 ? 0 : 255);
            }
            int add = y + r + 1, rem = y - r;
            if (add < h) { for (int x = 0; x < w; x++) cs[x] += hm[add * w + x] & 255; n++; }
            if (rem >= 0) { for (int x = 0; x < w; x++) cs[x] -= hm[rem * w + x] & 255; n--; }
        }
        return out;
    }

    /** نتيجة قراية واحدة: السطور + الكلمات (الكلمات للفصل بين الأوراق جنب بعض). */
    static final class Rec {
        List<BatchParser.Line> lines = new ArrayList<BatchParser.Line>();
        List<BatchParser.Word> words = new ArrayList<BatchParser.Word>();
    }

    private static Rec recognize(TessBaseAPI api, byte[] px, int w, int h, int psm) {
        api.setPageSegMode(psm);
        api.setImage(px, w, h, 1, w);
        api.getUTF8Text(); // بيشغّل القراية
        Rec out = new Rec();
        ResultIterator it = api.getResultIterator();
        if (it == null) return out;
        try {
            it.begin();
            do {
                String t = it.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE);
                Rect rc = it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE);
                if (t == null || rc == null) continue;
                t = t.replace('\n', ' ').trim();
                if (t.length() == 0) continue;
                out.lines.add(new BatchParser.Line(t, rc.left, rc.top, rc.right, rc.bottom));
            } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE));
        } finally {
            it.delete();
        }
        // الكلمات (بثقتها) — Tesseract بيلزق سطور الورقتين في سطر واحد، بس الكلمة عمرها ما بتعدّي من ورقة للتانية
        ResultIterator wit = api.getResultIterator();
        if (wit != null) {
            try {
                wit.begin();
                do {
                    String t = wit.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD);
                    Rect rc = wit.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD);
                    if (t == null || rc == null) continue;
                    t = t.trim();
                    if (t.length() == 0) continue;
                    float cf = 0;
                    try { cf = wit.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD); } catch (Throwable ignored) {}
                    out.words.add(new BatchParser.Word(t, rc.left, rc.top, rc.right, rc.bottom, cf));
                } while (wit.next(TessBaseAPI.PageIteratorLevel.RIL_WORD));
            } catch (Throwable ignored) {
            } finally {
                wit.delete();
            }
        }
        return out;
    }

    /** إلغاء أي قراية شغالة (لما الصورة تتغير). */
    static void cancel() {
        seq++;
        TessBaseAPI a = running;
        if (a != null) try { a.stop(); } catch (Throwable t) { /* ignore */ }
    }

    /** قراية ورقة (أو الصورة كلها): قرايتين زي زمان + تأكيد التاريخ + رقم الباتش. */
    static final class GH {
        BatchParser.Result a, b, r;
        List<BatchParser.Word> words = new ArrayList<BatchParser.Word>();
        List<String> rows = new ArrayList<String>();
        List<float[]> cols = new ArrayList<float[]>();
        String date;
        boolean dead = false;
    }

    private static GH readGray(TessBaseAPI api, Gray g, long until, int my, boolean findCols) {
        GH o = new GH();
        byte[] bw = threshold(g.px, g.w, g.h);
        Rec la = recognize(api, bw, g.w, g.h, TessBaseAPI.PageSegMode.PSM_SINGLE_COLUMN);
        o.words = la.words;
        o.a = BatchParser.read(la.lines);
        o.rows = BatchParser.rowsOf(la.lines);
        if (findCols) {
            o.cols = BatchParser.columns(la.words, g.w, g.h);
            if (o.cols.size() >= 2) return o; // كل ورقة هتتقرا لوحدها
        }
        boolean sure = o.a.count != null && o.a.cStr >= 2 && o.a.total != null && o.a.tStr >= 2;
        if (!sure && my == seq && System.currentTimeMillis() < until) {
            try {
                Rec l2 = recognize(api, g.px, g.w, g.h, TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK);
                o.b = BatchParser.read(l2.lines);
                o.rows.addAll(BatchParser.rowsOf(l2.lines));
                Log.i(TAG, "pass2 c=" + o.b.count + "/" + o.b.cStr + " t=" + o.b.total + "/" + o.b.tStr);
            } catch (Throwable t) {
                o.dead = true; // القراية التانية فشلت (غالبًا خلص الوقت) — الأولى كفاية
            }
        }
        if (o.cols.size() >= 2) return o;
        List<String> reads = BatchParser.dateReads(o.rows);
        o.date = BatchParser.sureDate(reads);
        if (o.date == null && !reads.isEmpty() && !o.dead && my == seq && System.currentTimeMillis() < until) {
            try {
                List<String> r2 = dateLine(api, g, la.lines);
                List<String> all = new ArrayList<String>(reads);
                all.addAll(r2);
                o.date = BatchParser.sureDate(all);
            } catch (Throwable ignored) { /* التاريخ يفضل مش متأكد */ }
        }
        BatchParser.Result a = o.a, b = o.b;
        BatchParser.Result r = b == null ? BatchParser.single(a) : BatchParser.combine(a, b);
        BatchParser.Result m = a.hasText ? a : (b != null && b.hasText ? b : a);
        r.hasText = m.hasText; r.summary = m.summary || (b != null && b.summary);
        r.reprint = m.reprint || (b != null && b.reprint);
        r.batchClosed = a.batchClosed || (b != null && b.batchClosed);
        // v7.4: التاريخ بيتكتب بس لو اتقرا مرتين (قراية واحدة غلط زي 05 ← 08 متطلعش تنبيه)
        r.date = o.date;
        r.batchNo = BatchParser.batchNo(o.rows); r.tid = BatchParser.tidOf(o.rows);
        o.r = r;
        return o;
    }

    /** v7.8: نسخة رمادي متنضفة من الظل (للقراية بس، مش بتتحفظ): لون الورق في كل بلاطة (أفتح 20%) بيتنعّم ويتقسم عليه. */
    static byte[] shadowClean(byte[] g, int w, int h) {
        int bs = Math.max(16, Math.round(Math.max(w, h) / 40f));
        int gw = (w + bs - 1) / bs, gh = (h + bs - 1) / bs;
        float[] bg = new float[gw * gh];
        int[] hist = new int[256];
        for (int gy = 0; gy < gh; gy++) {
            for (int gx = 0; gx < gw; gx++) {
                int x0 = gx * bs, y0 = gy * bs, x1 = Math.min(w, x0 + bs), y1 = Math.min(h, y0 + bs), n = 0;
                java.util.Arrays.fill(hist, 0);
                for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) { hist[g[y * w + x] & 0xFF]++; n++; }
                int tg = (int) (n * 0.8f), acc = 0, thr = 255;
                for (int t = 0; t < 256; t++) { acc += hist[t]; if (acc >= tg) { thr = t; break; } }
                long s2 = 0, n2 = 0;
                for (int t = thr; t < 256; t++) { s2 += (long) t * hist[t]; n2 += hist[t]; }
                bg[gy * gw + gx] = n2 > 0 ? (float) s2 / n2 : 255f;
            }
        }
        for (int pass = 0; pass < 2; pass++) {
            float[] o = new float[bg.length];
            for (int yy = 0; yy < gh; yy++) for (int xx = 0; xx < gw; xx++) {
                float s3 = 0;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++)
                    s3 += bg[Math.max(0, Math.min(gh - 1, yy + dy)) * gw + Math.max(0, Math.min(gw - 1, xx + dx))];
                o[yy * gw + xx] = s3 / 9f;
            }
            bg = o;
        }
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) lut[i] = Math.max(0, Math.min(255, (int) Math.round(255 * Math.pow(Math.min(1.0, i / 238.0), 1.25))));
        byte[] out = new byte[w * h];
        for (int y = 0; y < h; y++) {
            float fy = Math.max(0f, Math.min(gh - 1f, (y + 0.5f) / bs - 0.5f));
            int ya = (int) fy, yb = Math.min(gh - 1, ya + 1);
            float ty = fy - ya;
            for (int x = 0; x < w; x++) {
                float fx = Math.max(0f, Math.min(gw - 1f, (x + 0.5f) / bs - 0.5f));
                int xa = (int) fx, xb = Math.min(gw - 1, xa + 1);
                float tx = fx - xa;
                float p = (bg[ya * gw + xa] * (1 - tx) + bg[ya * gw + xb] * tx) * (1 - ty) + (bg[yb * gw + xa] * (1 - tx) + bg[yb * gw + xb] * tx) * ty;
                float v = (g[y * w + x] & 0xFF) * 255f / (p < 40f ? 40f : p);
                out[y * w + x] = (byte) lut[v > 255f ? 255 : (int) v];
            }
        }
        return out;
    }

    /** v7.8: القراية التانية بتملا الخانات الفاضية بس (العدد/الإجمالي). لو الأولى مقرتش نص خالص بناخد التانية كلها. */
    static BatchParser.Result fillEmpty(BatchParser.Result a, BatchParser.Result b) {
        if (b == null) return a;
        if (a == null) return b;
        if (a.count != null && a.total != null) return a;
        if (b.count == null && b.total == null) return a;
        if (!a.hasText && a.count == null && a.total == null) return b;
        if (a.parts != b.parts) return a;
        if (a.count == null && b.count != null) { a.count = b.count; a.cStr = b.cStr; }
        if (a.total == null && b.total != null) { a.total = b.total; a.tStr = b.tStr; }
        if (a.date == null && b.date != null) a.date = b.date;
        if (a.batchNo == null && b.batchNo != null) a.batchNo = b.batchNo;
        if (a.tid == null && b.tid != null) a.tid = b.tid;
        a.batchClosed = a.batchClosed || b.batchClosed;
        return a;
    }

    /** سطر التاريخ لوحده بتكبير ×2 (PSM 7) — تأكيد لما التاريخ يتقرا مرة واحدة بس. */
    private static List<String> dateLine(TessBaseAPI api, Gray g, List<BatchParser.Line> lines) {
        BatchParser.Line ln = null;
        for (BatchParser.Line l : lines) if (!BatchParser.dateReads(java.util.Collections.singletonList(l.text)).isEmpty()) { ln = l; break; }
        List<String> out = new ArrayList<String>();
        if (ln == null) return out;
        int ph = Math.max(4, (int) Math.round((ln.b - ln.t) * 0.5f));
        int x0 = Math.max(0, (int) Math.floor(ln.l - ph)), y0 = Math.max(0, (int) Math.floor(ln.t - ph));
        int x1 = Math.min(g.w, (int) Math.ceil(ln.r + ph)), y1 = Math.min(g.h, (int) Math.ceil(ln.b + ph));
        int cw = x1 - x0, ch = y1 - y0;
        if (cw < 8 || ch < 4) return out;
        int k = 2, w = cw * k, h = ch * k;
        byte[] px = new byte[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++)
            px[y * w + x] = g.px[(y0 + y / k) * g.w + x0 + x / k];
        Rec r = recognize(api, px, w, h, TessBaseAPI.PageSegMode.PSM_SINGLE_LINE);
        for (BatchParser.Line l : r.lines) out.add(l.text);
        return BatchParser.dateReads(out);
    }

    /** v7.4: كل ورقة لوحدها، والجمع زي A2R (sumBatchSheets). */
    private static List<BatchParser.Result> readSlips(TessBaseAPI api, File file, int gw, List<float[]> cols, long until, int my, List<BatchParser.Word> words) throws Exception {
        List<BatchParser.Result> res = new ArrayList<BatchParser.Result>();
        for (float[] c : cols) {
            if (my != seq) throw new Exception("cancelled");
            Gray g = loadGrayRegion(file, c[0] / gw, c[1] / gw);
            if (g == null) throw new Exception("decode");
            GH o = readGray(api, g, until, my, false);
            BatchParser.Result r = o.r;
            if (r.count == null || r.total == null) {
                BatchParser.Result v = retrySlip(api, g, o, wordsRead(words, c), until, my);
                Log.i(TAG, "retry slip c=" + v.count + " t=" + v.total);
                if (v.count != null && v.total != null) { r.count = v.count; r.total = v.total; r.cStr = v.cStr; r.tStr = v.tStr; }
            }
            res.add(r);
        }
        return res;
    }

    /** v7.4.1: كلمات القراية الأولى (الصورة كلها) اللي جوه عمود الورقة → قراية زيادة ببلاش. */
    private static BatchParser.Result wordsRead(List<BatchParser.Word> words, float[] c) {
        List<BatchParser.Line> ls = new ArrayList<BatchParser.Line>();
        if (words != null) for (BatchParser.Word wd : words) {
            float cx = (wd.l + wd.r) / 2;
            if (cx >= c[0] && cx < c[1]) ls.add(new BatchParser.Line(wd.text, wd.l, wd.t, wd.r, wd.b));
        }
        return ls.size() >= 6 ? BatchParser.read(ls) : null;
    }

    /** v7.4.1: لو الورقة متقريتش بالقرايتين: قرايتين كمان بطريقة تانية + كلمات القراية الأولى، وتصويت. */
    private static BatchParser.Result retrySlip(TessBaseAPI api, Gray g, GH o, BatchParser.Result extra, long until, int my) {
        List<BatchParser.Result> reads = new ArrayList<BatchParser.Result>();
        reads.add(o.a); reads.add(o.b); reads.add(extra);
        BatchParser.Result v = BatchParser.vote(reads);
        if (v.count != null && v.total != null) return v;
        int[] psms = {TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK, TessBaseAPI.PageSegMode.PSM_SINGLE_COLUMN};
        byte[] bw = threshold(g.px, g.w, g.h);
        for (int i = 0; i < 2; i++) {
            if (my != seq || o.dead || System.currentTimeMillis() >= until) break;
            try {
                Rec rr = recognize(api, i == 0 ? bw : g.px, g.w, g.h, psms[i]);
                reads.add(BatchParser.read(rr.lines));
            } catch (Throwable t) { o.dead = true; break; }
            v = BatchParser.vote(reads);
            if (v.count != null && v.total != null) return v;
        }
        return BatchParser.vote(reads);
    }

    /** سطور الصورة لقراية الإيصالات الأولية — بتتنادى من خيط خلفي بس. */
    static List<BatchParser.Line> readLinesSync(Context ctx, File file) {
        synchronized (OCR_LOCK) {
            TessBaseAPI api = null;
            final TessBaseAPI[] holder = new TessBaseAPI[1];
            Thread watch = new Thread(new Runnable() {
                @Override public void run() {
                    try { Thread.sleep(SYNC_TIMEOUT_MS); } catch (InterruptedException e) { return; }
                    TessBaseAPI a = holder[0];
                    if (a != null) try { a.stop(); } catch (Throwable t) { /* ignore */ }
                }
            });
            try {
                File base = dataDir(ctx);
                Gray g = loadGray(file);
                if (g == null) return new ArrayList<BatchParser.Line>();
                api = new TessBaseAPI();
                if (!api.init(base.getAbsolutePath(), "eng", TessBaseAPI.OEM_LSTM_ONLY))
                    return new ArrayList<BatchParser.Line>();
                holder[0] = api;
                watch.setDaemon(true);
                watch.start();
                byte[] bw = threshold(g.px, g.w, g.h);
                return recognize(api, bw, g.w, g.h, TessBaseAPI.PageSegMode.PSM_AUTO).lines;
            } catch (Throwable t) {
                return new ArrayList<BatchParser.Line>();
            } finally {
                watch.interrupt();
                holder[0] = null;
                if (api != null) try { api.end(); } catch (Throwable t) { /* ignore */ }
            }
        }
    }

    static void read(final Context ctx, final File file, final Done cb) {
        final int my = ++seq;
        final long t0 = System.currentTimeMillis();
        final long until = t0 + TIMEOUT_MS;
        final TessBaseAPI[] holder = new TessBaseAPI[1];
        // ساعة: لو القراية طولت نوقفها
        final Thread watch = new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(TIMEOUT_MS); } catch (InterruptedException e) { return; }
                TessBaseAPI a = holder[0];
                if (a != null) try { a.stop(); } catch (Throwable t) { /* ignore */ }
            }
        });
        EXEC.execute(new Runnable() {
            @Override public void run() {
                if (my != seq) { cb.done(null, "cancelled", 0); return; }
                if (disabled) { cb.done(null, "disabled", 0); return; }
                BatchParser.Result out = null;
                TessBaseAPI api = null;
                String err = null;
                synchronized (OCR_LOCK) {
                try {
                    File base = dataDir(ctx);
                    Gray g = loadGray(file);
                    if (g == null) throw new Exception("decode");
                    try {
                        api = new TessBaseAPI();
                    } catch (Throwable t) { // مكتبة Tesseract مش شغالة على الموبايل ده
                        disabled = true;
                        throw new Exception("lib: " + t);
                    }
                    if (!api.init(base.getAbsolutePath(), "eng", TessBaseAPI.OEM_LSTM_ONLY)) throw new Exception("init");
                    holder[0] = api; running = api;
                    watch.setDaemon(true);
                    watch.start();
                    GH o = readGray(api, g, until, my, true);
                    Log.i(TAG, "pass1 c=" + o.a.count + "/" + o.a.cStr + " t=" + o.a.total + "/" + o.a.tStr + " cols=" + o.cols.size());
                    out = o.r;
                    if (o.cols.size() >= 2 && my == seq) {
                        // ورقتين أو أكتر جنب بعض: القراية الكاملة مش نافعة (Tesseract بيلزق السطور) → كل ورقة لوحدها
                        try {
                            out = BatchParser.multi(readSlips(api, file, g.w, o.cols, until, my, o.words));
                            Log.i(TAG, "multi slips=" + out.slips + " c=" + out.count + " t=" + out.total);
                        } catch (Exception e) {
                            if ("cancelled".equals(e.getMessage())) throw e;
                            BatchParser.Result r = new BatchParser.Result(null, null);
                            r.slips = o.cols.size(); r.missing = o.cols.size();
                            r.hasText = o.a.hasText; r.batchClosed = o.a.batchClosed;
                            out = r;
                        }
                    } else if (out != null && (out.count == null || out.total == null) && !o.dead && my == seq
                            && until - System.currentTimeMillis() > 4000) {
                        // v7.8: ورقة واحدة والعدد أو الإجمالي فاتوا → قراية تانية من نسخة متنضفة من الظل (للقراية بس)
                        try {
                            Gray gc = new Gray();
                            gc.px = shadowClean(g.px, g.w, g.h); gc.w = g.w; gc.h = g.h;
                            GH o2 = readGray(api, gc, until, my, false);
                            out = fillEmpty(out, o2.r);
                            Log.i(TAG, "shadow pass c=" + out.count + " t=" + out.total);
                        } catch (Throwable t2) {
                            Log.w(TAG, "shadow pass failed: " + t2);
                        }
                    }
                } catch (Throwable t) {
                    err = String.valueOf(t);
                    Log.w(TAG, "ocr failed: " + err);
                } finally {
                    watch.interrupt();
                    holder[0] = null; running = null;
                    if (api != null) try { api.end(); } catch (Throwable t) { /* ignore */ }
                }
                }
                long ms = System.currentTimeMillis() - t0;
                if (my != seq) { cb.done(null, "cancelled", ms); return; }
                if (ms > TIMEOUT_MS + 2000) { cb.done(null, "timeout", ms); return; }
                if (out == null) { cb.done(null, err == null ? "empty" : err, ms); return; }
                cb.done(out, err, ms);
            }
        });
    }
}
