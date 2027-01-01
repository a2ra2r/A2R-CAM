package com.a2r.cam;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * قراية ورقة الباتش من نص الـ OCR (Tesseract) — نفس منطق A2R (parseBatchRows) بالظبط،
 * ومعاه تحمّل لغلطات القراية (O بدل 0، S بدل 5، فواصل متلخبطة، كلمات ناقصة حرف).
 * Java عادي من غير Android علشان يتجرب لوحده.
 */
public final class BatchParser {
    private BatchParser() {}

    /** سطر نص من الـ OCR بمكانه في الصورة. */
    public static final class Line {
        public final String text;
        public final float l, t, r, b;
        public Line(String text, float l, float t, float r, float b) {
            this.text = text; this.l = l; this.t = t; this.r = r; this.b = b;
        }
        float cy() { return (t + b) / 2f; }
        float cx() { return (l + r) / 2f; }
        float h() { return b - t; }
    }

    /** كلمة من الـ OCR بثقتها (للفصل بين الأوراق جنب بعض). */
    public static final class Word {
        public final String text;
        public final float l, t, r, b, conf;
        public Word(String text, float l, float t, float r, float b, float conf) {
            this.text = text; this.l = l; this.t = t; this.r = r; this.b = b; this.conf = conf;
        }
    }

    /** نتيجة القراية. null = متقراش (الخانة تفضل فاضية). */
    public static final class Result {
        public String count, total;
        public int parts = 1, missing = 0;
        // v7.4: أكتر من ورقة في صورة واحدة
        public String batchNo, tid;
        public int slips = 1;
        public List<String> dates, batchNos;
        public boolean dup = false;
        public List<Integer> missList;
        /** قوة القراية: 2 متأكدة (مجموع الكروت = الإجمالي)، 1 اتقرت في سطرين، 0 مرة واحدة، -1 مفيش */
        public int cStr = -1, tStr = -1;
        public String detail = "";
        // تنبيهات زي A2R
        public boolean summary, reprint, batchClosed, hasText;
        public String date; // dd/MM/yyyy
        public int dY, dM, dD;
        Result(String c, String t) { count = c; total = t; }
    }

    // ---------------- تنضيف النص ----------------
    private static final String AR = "٠١٢٣٤٥٦٧٨٩", FA = "۰۱۲۳۴۵۶۷۸۹";

    static String arDigits(String r) {
        StringBuilder b = new StringBuilder(r.length());
        for (int k = 0; k < r.length(); k++) {
            char ch = r.charAt(k);
            int i = AR.indexOf(ch), j = FA.indexOf(ch);
            if (i >= 0) b.append((char) ('0' + i));
            else if (j >= 0) b.append((char) ('0' + j));
            else if (ch == '٫') b.append('.');
            else b.append(ch);
        }
        return b.toString();
    }

    private static final Pattern NUMTOK = Pattern.compile("[0-9OoSsIl|BZ][0-9OoSsIl|BZ,.]*[0-9OoSsIl|BZ]|[0-9]");
    private static final Pattern SPLIT_DEC = Pattern.compile("(\\d)(?:\\s+([.,])\\s*|([.,])\\s+)(\\d{2})(?![\\d])");
    private static final Pattern SPLIT_THOU = Pattern.compile("(\\d{1,3}),\\s+(\\d{3})(?=[.,]\\d{2}(?![\\d]))");

    /**
     * أرقام متلخبطة من القراية: «24,O49.95» → «24,049.95»، «S,275.78» → «5,275.78»، «24.049, 95» → «24.049,95».
     * بيتلمس بس الكلمة اللي فيها رقمين على الأقل ومفيهاش حروف تانية (علشان Sale / Total يفضلوا زي ما هم).
     */
    static String messyNumbers(String row) {
        String r = arDigits(row);
        r = SPLIT_DEC.matcher(r).replaceAll("$1$2$3$4");
        r = SPLIT_THOU.matcher(r).replaceAll("$1,$2");
        Matcher m = NUMTOK.matcher(r);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String tk = m.group();
            int digits = 0;
            for (int i = 0; i < tk.length(); i++) if (Character.isDigit(tk.charAt(i))) digits++;
            int letters = 0;
            for (int i = 0; i < tk.length(); i++) if (Character.isLetter(tk.charAt(i))) letters++;
            boolean edgeOk = (m.start() == 0 || !Character.isLetter(r.charAt(m.start() - 1)))
                    && (m.end() >= r.length() || !Character.isLetter(r.charAt(m.end())));
            if (digits >= 2 && letters <= Math.max(1, digits / 3) && edgeOk) {
                StringBuilder o = new StringBuilder();
                for (int i = 0; i < tk.length(); i++) {
                    char c = tk.charAt(i);
                    switch (c) {
                        case 'O': case 'o': o.append('0'); break;
                        case 'S': case 's': o.append('5'); break;
                        case 'I': case 'l': case '|': o.append('1'); break;
                        case 'B': o.append('8'); break;
                        case 'Z': o.append('2'); break;
                        default: o.append(c);
                    }
                }
                tk = o.toString();
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(tk));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** حروف بس (كابيتال) مع تحويل الأرقام اللي شبه الحروف — للبحث عن الكلمات المهمة. */
    static String letters(String s) {
        StringBuilder b = new StringBuilder(s.length());
        String u = s.toUpperCase(Locale.US);
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c >= 'A' && c <= 'Z') b.append(c);
            else if (c == '0') b.append('O');
            else if (c == '1' || c == '|' || c == '!') b.append('I');
            else if (c == '5' || c == '$') b.append('S');
            else if (c == '8') b.append('B');
            else if (c == '6') b.append('G');
            else if (c == '2') b.append('Z');
        }
        return b.toString();
    }

    /** في كلمة قريبة من word جوه text (فرق k حروف بالكتير)؟ text و word حروف بس. */
    static boolean fuzzy(String text, String word, int k) {
        int n = word.length();
        if (n == 0) return true;
        int[] prev = new int[n + 1], cur = new int[n + 1];
        for (int i = 0; i <= n; i++) prev[i] = i;
        if (prev[n] <= k) return true;
        for (int j = 1; j <= text.length(); j++) {
            cur[0] = 0;
            char tc = text.charAt(j - 1);
            for (int i = 1; i <= n; i++) {
                int sub = prev[i - 1] + (word.charAt(i - 1) == tc ? 0 : 1);
                int del = prev[i] + 1, ins = cur[i - 1] + 1;
                cur[i] = Math.min(sub, Math.min(del, ins));
            }
            if (cur[n] <= k) return true;
            int[] t = prev; prev = cur; cur = t;
        }
        return false;
    }

    static boolean kw(String row, String word) {
        String L = letters(row);
        int k = word.length() >= 10 ? 2 : (word.length() >= 5 ? 1 : 0);
        return fuzzy(L, word, k);
    }

    // ---------------- نفس أنماط A2R ----------------
    static final Pattern DEC = Pattern.compile("(?<![\\d.,])\\d[\\d,]*[.,]\\d{2}(?![\\d.,])");
    static final Pattern COUNT_KW = Pattern.compile("count|cnt|txn|trans|no\\.?\\s*of|number|qty|عدد", Pattern.CASE_INSENSITIVE);
    static final Pattern TOTAL_KW = Pattern.compile("total|amount|amt|sum|sales?|net|egp|اجمالي|إجمالي|مبلغ", Pattern.CASE_INSENSITIVE);
    static final Pattern INT = Pattern.compile("(?<![\\d.,:/\\-])\\d{1,6}(?![\\d.,:/\\-])");
    static final Pattern PAREN = Pattern.compile("[(\\[{]([^)\\]}\\r\\n]*)[)\\]}]");
    static final Pattern WHOLE_COUNT = Pattern.compile("^[0-9OoIl]{1,6}$");
    static final Pattern OPEN = Pattern.compile("[(\\[{]");
    static final Pattern DATE_ISO = Pattern.compile("(?<!\\d)(20\\d{2})\\s?[-/.]\\s?(\\d{1,2})\\s?[-/.]\\s?(\\d{1,2})(?!\\d)");
    static final Pattern DATE_DMY = Pattern.compile("(?<!\\d)(\\d{1,2})\\s?[-/.]\\s?(\\d{1,2})\\s?[-/.]\\s?(20\\d{2})(?!\\d)");
    static final Pattern ALNUM = Pattern.compile("[A-Za-z0-9]");

    static Double num(String raw) {
        Matcher m = Pattern.compile("[.,](\\d{2})$").matcher(raw);
        if (!m.find()) return null;
        String ip = raw.substring(0, m.start()).replaceAll("[.,]", "");
        try { return Double.parseDouble(ip + "." + m.group(1)); } catch (Exception e) { return null; }
    }

    static String fix2(double v) { return String.format(Locale.US, "%.2f", v); }
    static long cents(String t) { return Math.round(Double.parseDouble(t) * 100); }

    static boolean isGrand(String r) { return kw(r, "GRAND"); }
    static boolean isEnd(String r) {
        String L = letters(r);
        return fuzzy(L, "THANK", 1) || fuzzy(L, "HOTLINE", 1) || L.contains("NBE");
    }
    static boolean isSaleOrTotal(String r) {
        String L = letters(r);
        return fuzzy(L, "SALE", 1) || fuzzy(L, "TOTAL", 1);
    }
    static boolean isNetAmount(String r) {
        String L = letters(r);
        return fuzzy(L, "NETAMOUNT", 2);
    }

    /** القيم اللي اتقرت في صف: المبالغ (بالقرش) والأعداد (بين أقواس أو «Sale 057 18,957.49»). */
    static void rowValues(String r, Map<Long, Integer> decs, Map<String, Integer> counts) {
        String rn = messyNumbers(r);
        Matcher dm = DEC.matcher(rn);
        while (dm.find()) {
            Double v = num(dm.group());
            if (v != null) inc(decs, Math.round(v * 100));
        }
        Matcher pm = PAREN.matcher(rn);
        boolean any = false;
        List<String> parenVals = new ArrayList<String>();
        while (pm.find()) {
            String tok = pm.group(1).trim();
            if (!WHOLE_COUNT.matcher(tok).matches()) continue; // زبالة بين أقواس = تتساب
            any = true;
            tok = tok.replaceAll("[Oo]", "0").replaceAll("[Il]", "1");
            parenVals.add(tok);
            inc(counts, tok);
        }
        // Tesseract ساعات بيشيل الأقواس: «Sale 057 18,957.49» — العدد هو الرقم قبل المبلغ
        // v7.4: وساعات بيقرا نفس العدد مرتين بقيمتين («Sale 057 ... (087)») — العدد اللي من غير
        // أقواس بيتسجل كمان لو مختلف، فالتصويت ومجموع الكروت يقدروا يحسموه.
        if (isSaleOrTotal(r) && !isNetAmount(r)) {
            Matcher d2 = DEC.matcher(rn);
            if (d2.find()) {
                String before = rn.substring(0, d2.start()).replaceAll("[^0-9 ]", " ");
                Matcher im = Pattern.compile("(?<!\\d)\\d{2,4}(?!\\d)").matcher(before);
                List<String> got = new ArrayList<String>();
                while (im.find()) got.add(im.group());
                if (got.size() == 1) {
                    String bv = got.get(0);
                    if (!any || (!parenVals.contains(bv) && !parenVals.contains(String.valueOf(toInt(bv))))) inc(counts, bv);
                }
            }
        }
    }

    static <K> void inc(Map<K, Integer> m, K k) { Integer v = m.get(k); m.put(k, v == null ? 1 : v + 1); }

    /** أكتر قيمة اتكررت (لو في تعادل = مش أكيد → null). */
    static <K> K mode(Map<K, Integer> m) {
        K best = null; int bn = 0; boolean tie = false;
        for (Map.Entry<K, Integer> e : m.entrySet()) {
            if (e.getValue() > bn) { best = e.getKey(); bn = e.getValue(); tie = false; }
            else if (e.getValue() == bn) tie = true;
        }
        return tie ? null : best;
    }
    static <K> int freq(Map<K, Integer> m, K k) { Integer v = m.get(k); return v == null ? 0 : v; }

    /** العدد: أكتر قراية، ولو تعادل بين «021» و«621» ناخد اللي بيبدأ بصفر (الماكينة بتطبع 3 أرقام). */
    static Integer countMode(Map<String, Integer> m) {
        Map<Integer, Integer> byVal = new LinkedHashMap<Integer, Integer>();
        for (Map.Entry<String, Integer> e : m.entrySet()) {
            int v = Integer.parseInt(e.getKey());
            Integer o = byVal.get(v); byVal.put(v, (o == null ? 0 : o) + e.getValue());
        }
        Integer md = mode(byVal);
        if (md != null) return md;
        int top = 0;
        for (int v : byVal.values()) top = Math.max(top, v);
        Integer z = null; int nz = 0;
        for (Map.Entry<String, Integer> e : m.entrySet()) {
            if (byVal.get(Integer.parseInt(e.getKey())) != top) continue;
            if (e.getKey().length() == 3 && e.getKey().charAt(0) == '0') { nz++; z = Integer.parseInt(e.getKey()); }
        }
        return nz == 1 ? z : null;
    }

    /**
     * ورقة NBE واحدة. A2R بياخد أكبر مبلغ في بلوك GRAND TOTALS والعدد اللي بين الأقواس.
     * هنا نفس الفكرة بس مع تأكيد علشان قراية Tesseract أضعف:
     *  - قوة 2: مجموع الكروت (VISA / MASTER / MEZZA) اللي فوق = الإجمالي اللي اتقرا تحت.
     *  - قوة 1: القيمة اتقرت صح في سطرين على الأقل (Sale و Total).
     *  - قوة 0: اتقرت مرة واحدة بس.
     */
    static Result sheetAt(List<String> rows, int start, int g, int to) {
        // الكروت فوق GRAND TOTALS
        long cardSum = 0; int cardCnt = 0, cards = 0;
        boolean cardsOk = true, cntOk = true;
        Map<Long, Integer> cd = new LinkedHashMap<Long, Integer>();
        Map<String, Integer> cc = new LinkedHashMap<String, Integer>();
        for (int i = start; i < g; i++) {
            String r = rows.get(i);
            rowValues(r, cd, cc);
            if (isNetAmount(r)) {
                Long a = mode(cd);
                if (a == null || freq(cd, a) < 2) cardsOk = false; else cardSum += a;
                Integer n = countMode(cc);
                if (n == null) cntOk = false; else cardCnt += n;
                cards++;
                cd.clear(); cc.clear();
            }
        }
        if (cards == 0) { cardsOk = false; cntOk = false; }
        // بلوك GRAND TOTALS
        Map<Long, Integer> gd = new LinkedHashMap<Long, Integer>();
        Map<String, Integer> gc = new LinkedHashMap<String, Integer>();
        for (int i = g; i < to; i++) {
            String r = rows.get(i);
            if (i > g && isEnd(r)) break;
            rowValues(r, gd, gc);
        }
        Result res = new Result(null, null);
        Long tot = null;
        if (cardsOk && gd.containsKey(cardSum)) { tot = cardSum; res.tStr = 2; }
        else {
            Long m = mode(gd);
            if (m != null && freq(gd, m) >= 2) { tot = m; res.tStr = 1; }
            else if (m != null) {
                long mx = Long.MIN_VALUE; for (long v : gd.keySet()) mx = Math.max(mx, v);
                tot = mx; res.tStr = 0;
            }
        }
        if (tot != null) res.total = fix2(tot / 100.0);
        Integer gm = countMode(gc);
        Map<Integer, Integer> gv = new LinkedHashMap<Integer, Integer>();
        for (Map.Entry<String, Integer> e : gc.entrySet()) {
            int v = Integer.parseInt(e.getKey()); Integer o = gv.get(v); gv.put(v, (o == null ? 0 : o) + e.getValue());
        }
        // v7.4.1: لو العدد اللي تحت GRAND TOTALS اتقرا مرتين ومختلف عن مجموع أعداد الكروت (زي 051 اتقرت 081) → القراية التانية تحسم
        boolean gClash = cntOk && gm != null && gm.intValue() != cardCnt && !gv.containsKey(cardCnt);
        if (gClash) { res.count = String.valueOf(gm); res.cStr = 1; }
        else if (cntOk && res.tStr == 2) { res.count = String.valueOf(cardCnt); res.cStr = 2; }
        else if (cntOk && gv.containsKey(cardCnt)) { res.count = String.valueOf(cardCnt); res.cStr = 2; }
        else if (gm != null) { res.count = String.valueOf(gm); res.cStr = freq(gv, gm) >= 2 ? 1 : 0; }
        return res;
    }

    public static List<Result> sheets(List<String> rows) {
        List<Integer> gis = new ArrayList<Integer>();
        for (int i = 0; i < rows.size(); i++) if (isGrand(rows.get(i))) gis.add(i);
        List<Result> out = new ArrayList<Result>();
        int start = 0;
        for (int k = 0; k < gis.size(); k++) {
            int g = gis.get(k);
            int to = k + 1 < gis.size() ? gis.get(k + 1) : rows.size();
            out.add(sheetAt(rows, start, g, to));
            // الورقة اللي بعدها بتبدأ بعد THANK بتاع دي
            start = g + 1;
            for (int i = g + 1; i < to; i++) if (isEnd(rows.get(i))) { start = i + 1; break; }
        }
        return out;
    }

    public static Result sum(List<Result> ss) {
        int n = 0, parts = 0, missing = 0; long c = 0;
        List<String> cs = new ArrayList<String>(), ts = new ArrayList<String>();
        int cS = 2, tS = 2;
        for (Result x : ss) {
            if (x.count == null || x.total == null) { missing++; continue; }
            cS = Math.min(cS, x.cStr); tS = Math.min(tS, x.tStr);
            n += Integer.parseInt(x.count);
            c += cents(x.total);
            parts++;
            cs.add(x.count); ts.add(x.total);
        }
        Result r = new Result(null, null);
        r.missing = missing;
        if (parts == 0) return r;
        r.count = String.valueOf(n);
        r.total = fix2(c / 100.0);
        r.parts = parts;
        r.cStr = cS; r.tStr = tS;
        if (parts > 1) r.detail = "العدد " + join(cs, " + ") + " - الإجمالي " + join(ts, " + ");
        return r;
    }

    static String join(List<String> a, String sep) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.size(); i++) { if (i > 0) b.append(sep); b.append(a.get(i)); }
        return b.toString();
    }

    static String firstInt(String r) {
        String cleaned = DEC.matcher(r).replaceAll(" ");
        Matcher m = INT.matcher(cleaned);
        List<int[]> ms = new ArrayList<int[]>();
        while (m.find()) ms.add(new int[]{m.start(), m.end()});
        if (ms.size() != 1) return null;
        int s = ms.get(0)[0], e = ms.get(0)[1];
        if ((s > 0 && ALNUM.matcher(String.valueOf(cleaned.charAt(s - 1))).matches())
                || (e < cleaned.length() && ALNUM.matcher(String.valueOf(cleaned.charAt(e))).matches())) return null;
        return cleaned.substring(s, e);
    }

    /** الطريقة العامة (أي ورقة مش NBE) — نفس A2R. */
    static Result generic(List<String> raw) {
        List<String> rs = new ArrayList<String>();
        for (String r : raw) rs.add(messyNumbers(r));
        Double best = null; int bestRow = -1;
        for (int pass = 0; pass < 2 && best == null; pass++) {
            for (int i = 0; i < rs.size(); i++) {
                if (pass == 0 && !TOTAL_KW.matcher(rs.get(i)).find()) continue;
                Matcher m = DEC.matcher(rs.get(i));
                while (m.find()) {
                    Double v = num(m.group());
                    if (v != null && (best == null || v > best)) { best = v; bestRow = i; }
                }
            }
        }
        String count = null; boolean saw = false;
        for (int i = 0; i < rs.size() && count == null; i++) {
            if (!COUNT_KW.matcher(rs.get(i)).find()) continue;
            saw = true;
            count = firstInt(rs.get(i));
            if (count == null && !rs.get(i).matches(".*\\d.*") && i + 1 < rs.size()) {
                String nx = rs.get(i + 1);
                if (!COUNT_KW.matcher(nx).find() && !TOTAL_KW.matcher(nx).find()) count = firstInt(nx);
            }
        }
        if (count == null && !saw && bestRow >= 0) {
            String r = rs.get(bestRow);
            Matcher dm = DEC.matcher(r);
            if (dm.find()) count = firstInt(r.substring(0, dm.start()));
        }
        Result res = new Result(count == null ? null : String.valueOf(Integer.parseInt(count)), best == null ? null : fix2(best));
        if (res.count != null) res.cStr = 0;
        if (res.total != null) {
            int n = 0; String want = res.total;
            for (String r : rs) { Matcher m = DEC.matcher(r); while (m.find()) { Double v = num(m.group()); if (v != null && fix2(v).equals(want)) n++; } }
            res.tStr = n >= 2 ? 1 : 0;
        }
        return res;
    }

    /**
     * دمج قرايتين للصورة (معالجتين مختلفتين). القيمة بتتحط في الخانة بس لو:
     * اتأكدت بمجموع الكروت (قوة 2) — أو القرايتين طلعوا نفس الرقم. غير كده الخانة تفضل فاضية.
     */
    public static Result combine(Result a, Result b) {
        Result r = new Result(null, null);
        Result base = a != null ? a : b;
        if (base == null) return r;
        r.parts = base.parts; r.missing = base.missing; r.detail = base.detail;
        r.count = pick(a == null ? null : a.count, a == null ? -1 : a.cStr, b == null ? null : b.count, b == null ? -1 : b.cStr);
        r.total = pick(a == null ? null : a.total, a == null ? -1 : a.tStr, b == null ? null : b.total, b == null ? -1 : b.tStr);
        if (b != null && b.parts > r.parts && r.count != null && r.count.equals(b.count)) { r.parts = b.parts; r.detail = b.detail; r.missing = b.missing; }
        return r;
    }

    static String pick(String x, int xs, String y, int ys) {
        boolean xs2 = x != null && xs >= 2, ys2 = y != null && ys >= 2;
        if (xs2 && ys2) return x.equals(y) ? x : null;
        if (xs2) return x;
        if (ys2) return y;
        if (x != null && x.equals(y)) return x;
        return null;
    }

    /** لو اتعملت قراية واحدة بس (التانية فشلت / الوقت خلص): ناخد المتأكد بس. */
    public static Result single(Result a) { return combine(a, null); }

    /** v7.4.1: تصويت بين أكتر من قراية لنفس الورقة: قيمة مؤكدة (قوة 2) من غير تعارض، أو نفس القيمة في قرايتين على الأقل. */
    public static Result vote(List<Result> rs) {
        Result r = new Result(null, null);
        String[] c = voteOne(rs, true), t = voteOne(rs, false);
        r.count = c[0]; r.cStr = c[0] == null ? -1 : Integer.parseInt(c[1]);
        r.total = t[0]; r.tStr = t[0] == null ? -1 : Integer.parseInt(t[1]);
        return r;
    }
    private static String[] voteOne(List<Result> rs, boolean cnt) {
        String strong = null; boolean clash = false;
        Map<String, Integer> m = new LinkedHashMap<String, Integer>();
        for (Result x : rs) {
            if (x == null) continue;
            String v = cnt ? x.count : x.total; int st = cnt ? x.cStr : x.tStr;
            if (v == null) continue;
            if (st >= 2) { if (strong == null) strong = v; else if (!strong.equals(v)) clash = true; }
            inc(m, v);
        }
        if (clash) return new String[]{null, "-1"};
        if (strong != null) return new String[]{strong, "2"};
        String best = mode(m);
        if (best == null || freq(m, best) < 2) return new String[]{null, "-1"};
        return new String[]{best, "1"};
    }

    /** ورقة/شاشة السيستم بتاعة A2R (Operations Console / SYSTEM TOTAL) — مش ورقة باتش. */
    static boolean isSystemSlip(List<String> rows) {
        for (String r : rows) {
            String L = letters(r);
            if (fuzzy(L, "SYSTEMTOTAL", 2) || fuzzy(L, "OPERATIONSCONSOLE", 3) || fuzzy(L, "AZRSYSTEM", 1)) return true;
        }
        return false;
    }

    /** صفوف الورقة (ورقة أو أكتر فوق بعض). */
    public static Result parseRows(List<String> rows) {
        List<Result> ss = sheets(rows);
        if (ss.size() > 1) return sum(ss);
        if (!ss.isEmpty()) return ss.get(0); // زي A2R: مبنرجعش عدد GRAND TOTALS المرفوض من الطريقة العامة
        if (isSystemSlip(rows)) return new Result(null, null); // ورقة السيستم (الكونسول) مش باتش — متتكتبش أرقامها
        return generic(rows);
    }

    // ---------------- تنبيهات زي A2R (من غير بيانات الشركة) ----------------
    public static void meta(Result r, List<String> rows) {
        StringBuilder all = new StringBuilder();
        int lettersCount = 0;
        for (String x : rows) {
            all.append(x).append('\n');
            for (int i = 0; i < x.length(); i++) if (Character.isLetter(x.charAt(i))) lettersCount++;
        }
        String joined = all.toString();
        String L = letters(joined);
        r.hasText = rows.size() >= 3 && lettersCount >= 20; // قراية فاضية / زبالة = مفيش تنبيهات
        if (!r.hasText) return;
        r.reprint = fuzzy(L, "REPRINT", 1) || fuzzy(L, "DUPLICATE", 1);
        r.summary = fuzzy(L, "SUMMARY", 1);
        r.batchClosed = fuzzy(L, "BATCHCLOSEDSUCCESS", 3);
        String dj = messyNumbers(joined.replace('\n', ' '));
        Matcher mi = DATE_ISO.matcher(dj), md = DATE_DMY.matcher(dj);
        int y = 0, mo = 0, d = 0;
        if (mi.find()) { y = toInt(mi.group(1)); mo = toInt(mi.group(2)); d = toInt(mi.group(3)); }
        else if (md.find()) { d = toInt(md.group(1)); mo = toInt(md.group(2)); y = toInt(md.group(3)); }
        if (y > 0 && mo >= 1 && mo <= 12 && d >= 1 && d <= 31) {
            r.dY = y; r.dM = mo; r.dD = d;
            r.date = (d < 10 ? "0" : "") + d + "/" + (mo < 10 ? "0" : "") + mo + "/" + y;
        }
    }

    static int toInt(String s) { try { return Integer.parseInt(s); } catch (Exception e) { return 0; } }

    // ---------------- تجميع السطور في صفوف (زي _ocrRowsOfLines) ----------------
    public static List<String> rowsOf(List<Line> in) {
        List<Line> ls = new ArrayList<Line>(in);
        Collections.sort(ls, new Comparator<Line>() {
            public int compare(Line a, Line b) { return Float.compare(a.cy(), b.cy()); }
        });
        List<List<Line>> groups = new ArrayList<List<Line>>();
        float cy = Float.NaN, ch = Float.NaN;
        for (Line l : ls) {
            float c = l.cy(), h = l.h();
            if (!Float.isNaN(cy) && Math.abs(c - cy) < Math.max(ch, h) * 0.6f) {
                groups.get(groups.size() - 1).add(l);
                cy = (cy + c) / 2f;
            } else {
                List<Line> g = new ArrayList<Line>();
                g.add(l);
                groups.add(g);
                cy = c; ch = h;
            }
        }
        List<String> out = new ArrayList<String>();
        for (List<Line> g : groups) {
            Collections.sort(g, new Comparator<Line>() {
                public int compare(Line a, Line b) { return Float.compare(a.l, b.l); }
            });
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < g.size(); i++) { if (i > 0) b.append(' '); b.append(g.get(i).text); }
            out.add(b.toString());
        }
        return out;
    }

    // ---------------- v7.4: أكتر من ورقة باتش جنب بعض في نفس الصورة ----------------
    // A2R (ML Kit) بيفصل الأوراق بالفراغ الأفقي بين سطور النص. Tesseract بيلزق سطور الورقتين في سطر واحد،
    // فهنا بنفصل بالكلمات (الكلمة عمرها ما بتعدّي من ورقة للتانية)، وبعدين كل ورقة بتتقرا لوحدها بدقة كاملة.
    private static boolean goodWord(Word wd, int h) {
        if (wd.conf < 50) return false;
        int a = 0;
        for (int i = 0; i < wd.text.length(); i++) {
            char c = wd.text.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) a++;
        }
        // v7.4.1: كلمة عرضها أكبر بكتير من عدد حروفها = زبالة معدية الفراغ بين ورقتين
        float wh = wd.b - wd.t;
        return a >= 2 && wh <= h * 0.08f && (wd.r - wd.l) <= Math.max(wh, 8f) * (wd.text.length() + 1) * 1.1f;
    }
    /** أعمدة الأوراق: [[x0, x1], ...] بالبكسل — فاضية لو مفيش ورقتين واضحين على الأقل. */
    public static List<float[]> columns(List<Word> words, int w, int h) {
        int[] cov = new int[w];
        List<Word> gw = new ArrayList<Word>();
        for (Word wd : words) {
            if (!goodWord(wd, h)) continue;
            gw.add(wd);
            int a = Math.max(0, (int) Math.floor(wd.l)), b = Math.min(w - 1, (int) Math.ceil(wd.r));
            for (int x = a; x <= b; x++) cov[x]++;
        }
        int minGap = Math.max(6, Math.round(w * 0.012f));
        List<float[]> runs = new ArrayList<float[]>();
        int s = -1, lastEnd = -1, mc = 0;
        for (int x = 0; x < w; x++) mc = Math.max(mc, cov[x]);
        int lim = mc >= 15 ? 1 : 0; // v7.4.1: كلمة واحدة غلط في الفراغ متلزقش الورقتين
        for (int x = 0; x <= w; x++) {
            boolean on = x < w && cov[x] > lim;
            if (on && s < 0) {
                if (!runs.isEmpty() && x - lastEnd - 1 < minGap) s = (int) runs.remove(runs.size() - 1)[0];
                else s = x;
            } else if (!on && s >= 0) { runs.add(new float[]{s, x - 1}); lastEnd = x - 1; s = -1; }
        }
        List<float[]> slips = new ArrayList<float[]>();
        Pattern amountW = Pattern.compile("\\d[\\d,]*[.,]\\d{2}");
        for (float[] rs : runs) {
            List<Word> ws = new ArrayList<Word>();
            for (Word g : gw) { float cx = (g.l + g.r) / 2f; if (cx >= rs[0] && cx <= rs[1]) ws.add(g); }
            if (ws.size() < 6 || rs[1] - rs[0] < w * 0.12f) continue;
            StringBuilder txt = new StringBuilder();
            int amounts = 0, totals = 0;
            for (Word wd : ws) {
                txt.append(wd.text).append(' ');
                if (amountW.matcher(messyNumbers(wd.text)).find()) amounts++;
                String lt = letters(wd.text);
                if (fuzzy(lt, "TOTAL", 1) && lt.length() <= 7) totals++;
            }
            String L = letters(txt.toString());
            boolean slipLike = amounts >= 1 && (fuzzy(L, "GRAND", 1) || fuzzy(L, "TERMINAL", 1)
                    || fuzzy(L, "BATCHCLOSED", 2) || totals >= 2);
            if (slipLike) slips.add(new float[]{rs[0], rs[1]});
        }
        if (slips.size() < 2) return new ArrayList<float[]>();
        List<float[]> out = new ArrayList<float[]>();
        for (int i = 0; i < slips.size(); i++) {
            float x0 = i == 0 ? 0 : Math.round((slips.get(i - 1)[1] + slips.get(i)[0]) / 2f);
            float x1 = i == slips.size() - 1 ? w : Math.round((slips.get(i)[1] + slips.get(i + 1)[0]) / 2f);
            out.add(new float[]{x0, x1});
        }
        return out;
    }
    private static String dd2(int n) { return (n < 10 ? "0" : "") + n; }
    /** كل التواريخ المقروءة في الصفوف (dd/MM/yyyy) — صالحة بس. */
    public static List<String> dateReads(List<String> rows) {
        List<String> out = new ArrayList<String>();
        for (String row : rows) {
            String r = messyNumbers(row);
            Matcher mi = DATE_ISO.matcher(r);
            boolean anyIso = false;
            while (mi.find()) {
                anyIso = true;
                int y = toInt(mi.group(1)), mo = toInt(mi.group(2)), d = toInt(mi.group(3));
                if (mo >= 1 && mo <= 12 && d >= 1 && d <= 31) out.add(dd2(d) + "/" + dd2(mo) + "/" + y);
            }
            if (anyIso) continue;
            Matcher md = DATE_DMY.matcher(r);
            while (md.find()) {
                int d = toInt(md.group(1)), mo = toInt(md.group(2)), y = toInt(md.group(3));
                if (mo >= 1 && mo <= 12 && d >= 1 && d <= 31) out.add(dd2(d) + "/" + dd2(mo) + "/" + y);
            }
        }
        return out;
    }
    /** التاريخ اللي اتقرا مرتين على الأقل (من القرايتين أو من سطرين) — غير كده null. */
    public static String sureDate(List<String> reads) {
        Map<String, Integer> m = new LinkedHashMap<String, Integer>();
        for (String d : reads) inc(m, d);
        String best = mode(m);
        return best != null && freq(m, best) >= 2 ? best : null;
    }
    private static String fieldAfter(List<String> rows, String word, int k, Pattern re) {
        for (String row : rows) {
            String L = letters(row.replaceAll("[0-9]", ""));
            if (!fuzzy(L, word, k)) continue;
            Matcher m = re.matcher(messyNumbers(row));
            if (m.find()) return m.group(1);
        }
        return null;
    }
    /** رقم الباتش (BATCH NO: 000395) و رقم الماكينة (TERMINAL ID: 50335987). */
    public static String batchNo(List<String> rows) {
        return fieldAfter(rows, "BATCHNO", 1, Pattern.compile("(?:^|[^\\d])(\\d{3,6})(?!\\d)"));
    }
    public static String tidOf(List<String> rows) {
        return fieldAfter(rows, "TERMINALID", 2, Pattern.compile("(?:^|[^\\d])(\\d{8})(?!\\d)"));
    }
    /** جمع نتايج الأوراق زي A2R (sumBatchSheets): لازم كل الأوراق تتقرا وإلا الخانات تفضل فاضية. */
    public static Result multi(List<Result> rs) {
        List<Result> ok = new ArrayList<Result>();
        List<Integer> miss = new ArrayList<Integer>();
        List<String> dates = new ArrayList<String>(), nos = new ArrayList<String>();
        for (int i = 0; i < rs.size(); i++) {
            Result x = rs.get(i);
            if (x.count == null || x.total == null) miss.add(i + 1); else ok.add(x);
            dates.add(x.date); nos.add(x.batchNo);
        }
        Result r;
        if (!miss.isEmpty()) { r = new Result(null, null); r.missing = miss.size(); r.missList = miss; }
        else r = sum(ok);
        boolean dup = false;
        for (int i = 0; i < rs.size(); i++) for (int j = i + 1; j < rs.size(); j++) {
            Result a = rs.get(i), b = rs.get(j);
            if (a.batchNo != null && a.batchNo.equals(b.batchNo)) {
                if (a.tid == null || b.tid == null || a.tid.equals(b.tid)) dup = true;
                else {
                    int dd = 0;
                    for (int q = 0; q < a.tid.length() && q < b.tid.length(); q++)
                        if (a.tid.charAt(q) != b.tid.charAt(q)) dd++;
                    if (dd <= 1) dup = true;
                }
            }
        }
        r.slips = rs.size(); r.dates = dates; r.batchNos = nos; r.dup = dup;
        r.hasText = false; r.summary = false; r.reprint = false; r.batchClosed = false;
        for (Result x : rs) {
            r.hasText = r.hasText || x.hasText; r.summary = r.summary || x.summary;
            r.reprint = r.reprint || x.reprint; r.batchClosed = r.batchClosed || x.batchClosed;
        }
        String d = null; boolean same = true;
        for (String dt : dates) if (dt != null) { if (d == null) d = dt; else if (!d.equals(dt)) same = false; }
        r.date = same ? d : null;
        return r;
    }

    /** زي readBatchInfo في A2R: الصورة كلها، ولو في أوراق جنب بعض كل واحدة لوحدها وتتجمع. */
    public static Result read(List<Line> lines) {
        List<String> allRows = rowsOf(lines);
        Result whole = parseRows(allRows);
        List<float[]> spans = new ArrayList<float[]>();
        for (Line l : lines) spans.add(new float[]{l.l, l.r});
        Collections.sort(spans, new Comparator<float[]>() {
            public int compare(float[] a, float[] b) { return Float.compare(a[0], b[0]); }
        });
        List<float[]> segs = new ArrayList<float[]>();
        for (float[] sp : spans) {
            if (!segs.isEmpty() && sp[0] <= segs.get(segs.size() - 1)[1]) {
                float[] last = segs.get(segs.size() - 1);
                last[1] = Math.max(last[1], sp[1]);
            } else segs.add(new float[]{sp[0], sp[1]});
        }
        Result res = whole;
        if (segs.size() > 1) {
            List<Result> found = new ArrayList<Result>();
            boolean broken = false;
            for (float[] sg : segs) {
                List<Line> ls = new ArrayList<Line>();
                for (Line l : lines) if (l.cx() >= sg[0] && l.cx() <= sg[1]) ls.add(l);
                if (ls.size() < 6) continue;
                for (Result x : sheets(rowsOf(ls))) {
                    if (x.count == null || x.total == null) broken = true; else found.add(x);
                }
            }
            if (!broken && !found.isEmpty()) {
                Result r = sum(found);
                if (r.parts >= whole.parts) res = r;
            }
        }
        meta(res, allRows);
        return res;
    }
}
