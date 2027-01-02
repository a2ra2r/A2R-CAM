package com.a2r.cam;

import android.content.Context;
import android.util.Base64;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * قراية أولية لإيصالات الدفع بتتكتب في بيانات الـPDF الداخلية لـPOS2:
 * مكان كل إيصال وترتيبه والمبلغ ورقم الكارت زي المطبوع أول6 وآخر4
 * ورقم الإيصال والوقت وبصمة الإيصال وجودة القراية.
 * الحساب في خيط خلفي بعد التصوير ومش بيوقف الموظف ولا الإرسال:
 * الـPDF بياخد اللي جاهز في الكاش بس، ولو مش جاهز بيطلع من غير بيانات.
 */
final class RcMeta {
    private RcMeta() {}
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final int CACHE_MAX = 40;
    private static final Map<String, JSONArray> CACHE = new LinkedHashMap<String, JSONArray>();
    private static final Set<String> WARNED = new HashSet<String>();
    private static volatile boolean cacheLoaded = false;

    private static String key(File f) { return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified(); }

    private static void ensureLoaded(Context ctx) {
        if (cacheLoaded || ctx == null) return;
        synchronized (CACHE) {
            if (cacheLoaded) return;
            try {
                File cf = new File(ctx.getFilesDir(), "rc_meta_cache.json");
                if (cf.exists()) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    FileInputStream fi = new FileInputStream(cf);
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = fi.read(buf)) > 0) bo.write(buf, 0, n);
                    fi.close();
                    JSONObject obj = new JSONObject(bo.toString("UTF-8"));
                    Iterator<String> it = obj.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        JSONArray a = obj.optJSONArray(k);
                        if (a != null) CACHE.put(k, a);
                    }
                    while (CACHE.size() > CACHE_MAX) {
                        Iterator<String> ki = CACHE.keySet().iterator();
                        if (ki.hasNext()) { ki.next(); ki.remove(); } else break;
                    }
                }
            } catch (Throwable t) { /* ignore */ }
            cacheLoaded = true;
        }
    }

    private static void saveCache(Context ctx) {
        try {
            JSONObject obj = new JSONObject();
            synchronized (CACHE) {
                for (Map.Entry<String, JSONArray> e : CACHE.entrySet()) obj.put(e.getKey(), e.getValue());
            }
            File cf = new File(ctx.getFilesDir(), "rc_meta_cache.json");
            File tmp = new File(ctx.getFilesDir(), "rc_meta_cache.json.tmp");
            FileOutputStream fo = new FileOutputStream(tmp);
            fo.write(obj.toString().getBytes("UTF-8"));
            fo.flush();
            fo.close();
            tmp.renameTo(cf);
        } catch (Throwable t) { /* ignore */ }
    }

    static void warm(final Context ctx, final File[] files) {
        EXEC.execute(new Runnable() {
            @Override public void run() {
                ensureLoaded(ctx);
                for (File f : files) {
                    try {
                        String k = key(f);
                        synchronized (CACHE) { if (CACHE.containsKey(k)) continue; }
                        JSONArray rc = pageMeta(ctx, f, 0);
                        synchronized (CACHE) {
                            CACHE.remove(k);
                            while (CACHE.size() >= CACHE_MAX) {
                                Iterator<String> ki = CACHE.keySet().iterator();
                                if (ki.hasNext()) { ki.next(); ki.remove(); } else break;
                            }
                            CACHE.put(k, rc);
                        }
                        saveCache(ctx);
                        int weak = 0;
                        for (int i = 0; i < rc.length(); i++) if (rc.optJSONObject(i) != null && rc.optJSONObject(i).optInt("q", 0) == 0) weak++;
                        boolean shouldWarn = false;
                        if (rc.length() == 0 || weak * 2 > rc.length()) {
                            synchronized (WARNED) { shouldWarn = WARNED.add(k); }
                        }
                        if (shouldWarn) {
                            final Context c = ctx;
                            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                                @Override public void run() {
                                    try { Toast.makeText(c, "جودة صورة الإيصالات ضعيفة — لو تقدر صوّرها تاني أوضح", Toast.LENGTH_LONG).show(); } catch (Throwable t) { /* ignore */ }
                                }
                            });
                        }
                    } catch (Throwable t) { /* الخلفية ما توقفش الشغل */ }
                }
            }
        });
    }

    /** بحث الأرشيف/ملفاتي بالمبلغ وآخر ٤: من الكاش الجاهز بس، من غير قراية جديدة ولا بحث في نص الإيصال. */
    static String cachedText(Context ctx, File f) {
        try {
            if (ctx == null || f == null || !f.exists()) return "";
            ensureLoaded(ctx);
            JSONArray rc;
            synchronized (CACHE) { rc = CACHE.get(key(f)); }
            if (rc == null) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < rc.length(); i++) {
                JSONObject e = rc.optJSONObject(i);
                if (e == null) continue;
                if (e.has("amt")) {
                    double v = e.optDouble("amt", 0);
                    sb.append(' ').append(String.format(Locale.US, "%.2f", v));
                    if (v == Math.floor(v)) sb.append(' ').append((long) v);
                }
                String card = e.optString("card", "");
                if (card.length() >= 4) sb.append(' ').append(card.substring(card.length() - 4));
            }
            return sb.toString();
        } catch (Throwable t) { return ""; }
    }

    static String keywordsFor(Context ctx, File[] imgs) {
        try {
            // أول إرسال بعد فتح التطبيق: الكاش المحفوظ لازم يتحمّل قبل البحث،
            // وإلا الـPDF يطلع من غير البيانات المضمّنة رغم إنها موجودة على الجهاز.
            ensureLoaded(ctx);
            JSONArray all = new JSONArray();
            for (int i = 0; i < imgs.length; i++) {
                JSONArray rc;
                synchronized (CACHE) { rc = CACHE.get(key(imgs[i])); }
                if (rc == null) continue;
                for (int j = 0; j < rc.length(); j++) {
                    JSONObject e = new JSONObject(rc.getJSONObject(j).toString());
                    e.put("p", i + 1);
                    all.put(e);
                }
            }
            if (all.length() == 0) return null;
            JSONObject root = new JSONObject();
            root.put("v", 1);
            root.put("rc", all);
            String payload = Base64.encodeToString(root.toString().getBytes("UTF-8"),
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            return "A2RRC1:" + payload;
        } catch (Throwable t) { return null; }
    }

    private static String confuse(String s) {
        return s.replaceAll("[Oo]", "0").replaceAll("[lI|]", "1").replace('S', '5').replace('B', '8');
    }

    private static final Pattern CARD = Pattern.compile("(?<!\\d)((?:[456]\\d{5}|2[2-7]\\d{4}))\\s*[\\*xX\\u2022\\u00b7\\u00b0#=\\-_,~:;+.]{2,12}\\s*(\\d{4})(?!\\d)");
    private static String cardIn(String text) {
        if (Pattern.compile("202\\d[-/]\\d|\\d{1,2}[-/]\\d{1,2}[-/]20\\d{2}").matcher(text).find()) return "";
        Matcher m = CARD.matcher(confuse(text));
        return m.find() ? m.group(1) + "******" + m.group(2) : "";
    }

    private static Double amountIn(String t) {
        Matcher m = Pattern.compile("(\\d{1,3}(?:[,\\s]\\d{3})*(?:\\.\\d{2})|\\d+\\.\\d{2})")
                .matcher(confuse(t).replace(",", ""));
        if (!m.find()) return null;
        try {
            double v = Double.parseDouble(m.group(1).replace(" ", ""));
            return (v < 1 || v > 1000000) ? null : v;
        } catch (Throwable e) { return null; }
    }

    private static List<Double> clusters(List<Double> vals, double tol) {
        List<Double> out = new ArrayList<Double>();
        if (vals.isEmpty()) return out;
        Collections.sort(vals);
        double sum = vals.get(0); int n = 1;
        for (int i = 1; i < vals.size(); i++) {
            if (vals.get(i) - vals.get(i - 1) > tol) { out.add(sum / n); sum = vals.get(i); n = 1; }
            else { sum += vals.get(i); n++; }
        }
        out.add(sum / n);
        return out;
    }

    private static int band(double v, List<Double> centers) {
        int best = 0; double bd = Double.MAX_VALUE;
        for (int i = 0; i < centers.size(); i++) {
            double d = Math.abs(v - centers.get(i));
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    private static String fingerprint(String src) {
        long h1 = 0x811c9dc5L, h2 = 0x01000193L;
        try {
            for (byte b : src.getBytes("UTF-8")) {
                h1 = ((h1 ^ (b & 255)) * 0x01000193L) & 0xffffffffL;
                h2 = ((h2 + (b & 255)) * 0x85ebca6bL) & 0xffffffffL;
                h2 ^= h2 >> 13;
            }
        } catch (Throwable t) { return ""; }
        return String.format(Locale.US, "%08x%08x", h1, h2);
    }

    private static JSONArray pageMeta(Context ctx, File file, int page) throws Exception {
        JSONArray out = new JSONArray();
        List<BatchParser.Line> lines = Ocr.readLinesSync(ctx, file);
        List<BatchParser.Line> anchors = new ArrayList<BatchParser.Line>();
        for (BatchParser.Line l : lines) if (cardIn(l.text).length() > 0) anchors.add(l);
        if (anchors.isEmpty()) return out;
        List<Float> hs = new ArrayList<Float>();
        for (BatchParser.Line l : lines) hs.add(l.h());
        Collections.sort(hs);
        double lh = hs.isEmpty() ? 20 : hs.get(hs.size() / 2);
        List<Double> rowVals = new ArrayList<Double>(), colVals = new ArrayList<Double>();
        for (BatchParser.Line l : anchors) { rowVals.add((double) l.cy()); colVals.add((double) l.cx()); }
        List<Double> rows = clusters(rowVals, lh * 3);
        List<Double> cols = clusters(colVals, lh * 6);
        Map<String, List<BatchParser.Line>> cells = new HashMap<String, List<BatchParser.Line>>();
        for (BatchParser.Line l : lines) {
            String k = band(l.cy(), rows) + ":" + band(l.cx(), cols);
            List<BatchParser.Line> cell = cells.get(k);
            if (cell == null) { cell = new ArrayList<BatchParser.Line>(); cells.put(k, cell); }
            cell.add(l);
        }
        int seq = 0;
        for (int r = 0; r < rows.size(); r++) for (int c = 0; c < cols.size(); c++) {
            List<BatchParser.Line> cell = cells.get(r + ":" + c);
            if (cell == null) continue;
            Collections.sort(cell, new Comparator<BatchParser.Line>() {
                @Override public int compare(BatchParser.Line a, BatchParser.Line b) { return Float.compare(a.cy(), b.cy()); }
            });
            String card = ""; Float cardCy = null;
            for (BatchParser.Line l : cell) {
                card = cardIn(l.text);
                if (card.length() > 0) { cardCy = l.cy(); break; }
            }
            if (card.length() == 0) continue;
            seq++;
            Double amount = null;
            for (BatchParser.Line l : cell) {
                if (cardCy != null && l.cy() <= cardCy) continue;
                String t = l.text.toUpperCase(Locale.US);
                if (t.contains("VERSION")) continue;
                if (Pattern.compile("E[CGQ6O0]P").matcher(confuse(t)).find()) {
                    amount = amountIn(l.text);
                    if (amount != null) break;
                }
            }
            if (amount == null) {
                for (int i = 0; i < cell.size() && amount == null; i++) {
                    if (!cell.get(i).text.toUpperCase(Locale.US).contains("AMOUNT")) continue;
                    for (int j : new int[]{i, i - 1, i + 1, i + 2}) {
                        if (j < 0 || j >= cell.size()) continue;
                        if (cardCy != null && cell.get(j).cy() <= cardCy && j != i) continue;
                        amount = amountIn(cell.get(j).text);
                        if (amount != null) break;
                    }
                }
            }
            StringBuilder allSb = new StringBuilder();
            for (BatchParser.Line l : cell) allSb.append(l.text).append(' ');
            String all = allSb.toString();
            String receiptNo = "";
            Matcher rrn = Pattern.compile("(?<!\\d)(63[4-9]\\d{9})(?!\\d)").matcher(confuse(all).replace(" ", ""));
            if (rrn.find()) receiptNo = rrn.group(1).substring(6);
            if (receiptNo.length() == 0) {
                Matcher m = Pattern.compile("RECE[I1l]PT\\D{0,10}([\\dOlI]{4,7})", Pattern.CASE_INSENSITIVE).matcher(all);
                if (m.find()) {
                    String cand = confuse(m.group(1));
                    if (cand.matches("\\d+")) receiptNo = String.format(Locale.US, "%06d", Integer.parseInt(cand));
                }
            }
            String time = "";
            Matcher tm = Pattern.compile("T[I1l]ME\\s*[:.;]?\\s*([\\dOlI]{1,2})\\s*[:.; ]\\s*([\\dOlI]{2})", Pattern.CASE_INSENSITIVE).matcher(all);
            if (tm.find()) {
                int hh = Integer.parseInt(confuse(tm.group(1)));
                String mm = confuse(tm.group(2));
                if (hh < 24 && Integer.parseInt(mm) < 60) time = String.format(Locale.US, "%02d:%s", hh, mm);
            }
            String date = "";
            Matcher dm = Pattern.compile("(20\\d{2})[-/](\\d{1,2})[-/](\\d{1,2})").matcher(all);
            if (dm.find()) date = dm.group(1) + "-" + String.format(Locale.US, "%02d-%02d", Integer.parseInt(dm.group(2)), Integer.parseInt(dm.group(3)));
            JSONObject e = new JSONObject();
            e.put("p", page); e.put("r", r); e.put("c", c); e.put("s", seq); e.put("card", card);
            if (amount != null) e.put("amt", amount.doubleValue());
            if (receiptNo.length() > 0) e.put("no", receiptNo);
            if (time.length() > 0) e.put("time", time);
            if (date.length() > 0) e.put("date", date);
            if (amount != null && receiptNo.length() > 0)
                e.put("fp", fingerprint(card + "|" + String.format(Locale.US, "%.2f", amount) + "|" + receiptNo + "|" + time + "|" + date));
            e.put("q", (amount != null && receiptNo.length() > 0 && time.length() > 0) ? 2 : (amount != null ? 1 : 0));
            out.put(e);
        }
        return out;
    }
}
