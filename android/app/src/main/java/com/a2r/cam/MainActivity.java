package com.a2r.cam;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.provider.OpenableColumns;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.media.MediaScannerConnection;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class MainActivity extends Activity {
    private static final int REQ_CAM = 11;
    private static final int REQ_CAMPERM = 31;
    private android.webkit.PermissionRequest pendingCamPerm;
    private static final int REQ_GAL = 12;
    private static final int REQ_FILE = 13; // فتح ملف (صورة/PDF) من أي برنامج
    private static final int REQ_SAVE_NEW = 14; // إنشاء ملف جديد للمعدّل (المستخدم يختار مكانه)
    private static final int REQ_SAVE_PICK = 15; // اختيار نفس الملف الأصلي مرة واحدة بإذن كتابة ثابت
    private static final int REQ_BK_SAVE = 21; // v0.47: النسخة الاحتياطية ZIP — مكان الحفظ
    private static final int REQ_BK_OPEN = 22; // v0.47: النسخة الاحتياطية ZIP — اختيار الملف للاسترجاع
    private static final int MAX_SIDE = 2400;   // أقصى ضلع لصورة الكاميرا بعد التجهيز
    private static final int LIGHT_SIDE = 1600; // جودة «خفيفة» للموبايلات الضعيفة
    private static final int SMALL_SIDE = 1000; // نسخة المعاينة والتحديد التلقائي
    private static final String HOST = "a2r.local";
    private static final String BASE = "https://" + HOST + "/";

    private WebView web;
    private boolean pageReady = false;
    private final ArrayList<String> pendingJs = new ArrayList<String>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile File previewFile = null;
    private Updater upd; // تحديث التطبيق من GitHub
    private volatile boolean photoBusy = false; // نتيجة كاميرا/معرض بتتجهز دلوقتي (منع تسليم مكرر)
    private volatile String bkState = null;      // بيانات الصفحة اللي هتتحط في الـZIP (مستنية مكان الحفظ)
    private volatile String saveState = null;    // مواصفة حفظ الملف المعدّل (مستنية مكان الملف الجديد)
    private volatile String restoreState = null; // بيانات الصفحة اللي اتقرت من الـZIP (الصفحة بتاخدها وتدمجها)

    static File publicBase() {
        try {
            return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        } catch (Throwable t) {
            return null;
        }
    }

    private File captureFile() {
        File d = null;
        if (Build.VERSION.SDK_INT < 24) d = getExternalCacheDir();
        if (d == null) d = getCacheDir();
        d.mkdirs();
        return new File(d, "capture.jpg");
    }

    /** «خفيفة» من الإعدادات: صور أصغر عشان الموبايلات الضعيفة (بيتحفظ في التليفون فبيفضل بعد ما الكاميرا تقفل التطبيق). */
    private boolean light() { return getSharedPreferences("cam", MODE_PRIVATE).getBoolean("light", false); }
    private int maxSide() { return light() ? LIGHT_SIDE : MAX_SIDE; }
    private int jpegQ() { return light() ? 85 : 92; }

    private File photoFile() { return new File(getCacheDir(), "photo.jpg"); }
    private File smallFile() { return new File(getCacheDir(), "photo_s.jpg"); }

    private File workDir() {
        File d = new File(getFilesDir(), "work");
        d.mkdirs();
        return d;
    }

    /** ملفات الشغل في نفس مجلد A2R#A2R متقسم Patches وReceipts وScanner. */
    private File saveDir(String kind) {
        if (!allFilesGranted()) {
            ui.post(new Runnable() { public void run() {
                Toast.makeText(MainActivity.this,
                    "اسمح بالوصول لكل الملفات عشان CAM يحفظ في A2R#A2R", Toast.LENGTH_LONG).show();
                requestAllFilesAccess();
            }});
            throw new IllegalStateException("لازم إذن الوصول لكل الملفات للحفظ في A2R#A2R");
        }
        File d = new File(Environment.getExternalStorageDirectory(), "A2R#A2R");
        for (String k : new String[]{"Patches", "Receipts", "Scanner"}) new File(d, k).mkdirs();
        d = new File(d, kind);
        d.mkdirs();
        if (!d.isDirectory()) throw new IllegalStateException("مش قادر يعمل مجلد A2R#A2R");
        return d;
    }

    /** يظهر الملف في المعرض/مدير الملفات (مهم للنسخ القديمة اللي بتحفظ في Pictures). */
    private void scan(File f) {
        try {
            MediaScannerConnection.scanFile(this, new String[]{f.getAbsolutePath()}, null, null);
        } catch (Throwable t) {
            // ignore
        }
    }

    private static boolean copyFile(File a, File b) {
        java.io.InputStream in = null;
        java.io.OutputStream out = null;
        try {
            in = new java.io.FileInputStream(a);
            out = new java.io.FileOutputStream(b);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            return true;
        } catch (Throwable t) {
            b.delete();
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Exception e) { /* ignore */ }
            try { if (out != null) out.close(); } catch (Exception e) { /* ignore */ }
        }
    }

    private static boolean safeName(String n) {
        return n != null && n.length() > 0 && n.length() < 120 && n.matches("[A-Za-z0-9_.-]+") && !n.contains("..");
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0A2350); // نفس لون شاشة البداية (مفيش وميض أبيض)
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        if (Build.VERSION.SDK_INT < 19) {
            try { s.setDatabasePath(getDir("wvdb", Context.MODE_PRIVATE).getPath()); } catch (Throwable t) { /* ignore */ }
        }
        s.setAllowFileAccess(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setTextZoom(100);
        s.setSupportZoom(false);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final android.webkit.PermissionRequest request) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (Build.VERSION.SDK_INT >= 23 &&
                            checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            pendingCamPerm = request;
                            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAMPERM);
                        } else {
                            request.grant(request.getResources());
                        }
                    }
                });
            }
        });
        web.setWebViewClient(new WebViewClient() {
            // النسخة القديمة من الدالة شغالة على كل الإصدارات (من 4.1 لحد آخر إصدار)
            @Override
            @SuppressWarnings("deprecation")
            public WebResourceResponse shouldInterceptRequest(WebView v, String url) {
                return serve(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return true; // مفيش تنقل لأي صفحة برا التطبيق
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                pageReady = true;
                ArrayList<String> q = new ArrayList<String>(pendingJs);
                pendingJs.clear();
                for (String c : q) runJs(c);
            }
        });
        String html;
        try {
            InputStream in = getAssets().open("index.html");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            in.close();
            html = new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            html = "<html><body>error</body></html>";
        }
        web.loadDataWithBaseURL(BASE + "index.html", html, "text/html", "utf-8", null);
        upd = new Updater(this);
        if (b == null) upd.check(false); // فتحة جديدة بس (مش لما الكاميرا تقفل التطبيق ويرجع)
        if (b == null) handleOpenIntent(getIntent()); // اتفتح بـ«فتح باستخدام»/مشاركة
    }

    private WebResourceResponse file(File f, String mime) {
        try {
            if (f == null || !f.exists()) return null;
            return new WebResourceResponse(mime, null, new FileInputStream(f));
        } catch (Exception e) {
            return null;
        }
    }

    private WebResourceResponse serve(String url) {
        try {
            Uri u = Uri.parse(url);
            if (!HOST.equals(u.getHost())) return null;
            String p = u.getPath();
            if (p == null) return null;
            if (p.equals("/photo_s")) return file(smallFile(), "image/jpeg");
            if (p.equals("/prev")) return file(previewFile, "image/jpeg");
            if (p.startsWith("/w/")) {
                String n = p.substring(3);
                if (!safeName(n)) return null;
                return file(new File(workDir(), n), "image/jpeg");
            }
            if (p.equals("/tag")) {
                float w = Float.parseFloat(u.getQueryParameter("w"));
                float ts = 1f;
                try { String sq = u.getQueryParameter("s"); if (sq != null) ts = Math.max(1f, Math.min(3f, Float.parseFloat(sq))); } catch (Exception e) { ts = 1f; }
                String pg = u.getQueryParameter("pg"); // معاينة الإيصال: ورقة إيصالات برقم الصفحة زي الـPDF/المشاركة بالظبط
                Bitmap t = Img.tagAtWidth(Math.max(40f, Math.min(1600f, w)), nz(u.getQueryParameter("n")),
                        nz(u.getQueryParameter("u")), nz(u.getQueryParameter("d")), pg == null, pg, ts);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                t.compress(Bitmap.CompressFormat.PNG, 100, bo);
                t.recycle();
                return new WebResourceResponse("image/png", null, new ByteArrayInputStream(bo.toByteArray()));
            }
        } catch (Throwable e) {
            // fall through
        }
        return null;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private void runJs(String code) {
        try {
            if (Build.VERSION.SDK_INT >= 19) web.evaluateJavascript(code, null);
            else web.loadUrl("javascript:" + code);
        } catch (Throwable t) {
            // ignore
        }
    }

    /** للتحديث: نداء دالة في الصفحة من غير بيانات. */
    void callJs(String fn) { call(fn, null); }

    /** نداء دالة في الصفحة ومعاها JSON (بيتأجل لحد ما الصفحة تجهز — مهم بعد ما الكاميرا تقفل التطبيق). */
    void call(final String fn, final JSONObject data) {
        String payload = data == null ? "null" : data.toString().replace("%", "\\u0025");
        final String code = "window." + fn + "&&" + fn + "(" + payload + ")";
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (pageReady) runJs(code);
                else pendingJs.add(code);
            }
        });
    }

    /** آخر صورة اتجهزت بتتحفظ لحد ما الصفحة تأكد استلامها (ackPhoto):
        لو نتيجة المعرض ضاعت أو التطبيق اتقفل وفتح، الصفحة تطلبها تاني
        بدل ما ترجع لجلسة فاضية في ملفاتي. */
    private void callPhoto(JSONObject o) {
        try { getSharedPreferences("photo", MODE_PRIVATE).edit().putString("last", o.toString()).commit(); } catch (Throwable t) { /* ignore */ }
        photoBusy = false;
        call("onPhoto", o);
    }
    private void clearPhoto() {
        try { getSharedPreferences("photo", MODE_PRIVATE).edit().remove("last").commit(); } catch (Throwable t) { /* ignore */ }
    }

    /** صور المعرض اللي لسه مستنية (لما تختار كذا صورة مرة واحدة). بتتحفظ في ملفات التطبيق فبتفضل لو أندرويد قفل التطبيق. */
    private File queueDir() {
        File d = new File(getFilesDir(), "queue");
        d.mkdirs();
        return d;
    }

    private File[] queued() {
        File[] l = queueDir().listFiles();
        if (l == null) return new File[0];
        java.util.Arrays.sort(l);
        return l;
    }

    private void copyUri(Uri u, File dst) throws Exception {
        InputStream in = getContentResolver().openInputStream(u);
        if (in == null) throw new Exception("no stream");
        OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        } finally {
            try { out.close(); } catch (Throwable t) { /* ignore */ }
            try { in.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    /** يجهز أول صورة مستنية في الطابور ويبعتها للصفحة (onPhoto) — بيشتغل على الـworker. */
    private void nextQueued() {
        JSONObject o = new JSONObject();
        File[] l = queued();
        if (l.length == 0) { photoBusy = false; call("onPhotoCancel", null); return; }
        File f = l[0];
        try {
            o.put("left", l.length - 1);
            int[] wh = (f.length() > 0) ? Img.prepare(f, photoFile(), smallFile(), maxSide(), SMALL_SIDE) : null;
            f.delete();
            if (wh == null) throw new Exception("decode");
            o.put("ok", true);
            o.put("w", wh[0]); o.put("h", wh[1]); o.put("sw", wh[2]); o.put("sh", wh[3]);
            o.put("t", System.currentTimeMillis());
            callPhoto(o);
        } catch (Throwable t) {
            f.delete();
            try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
            photoBusy = false;
            call("onPhotoFail", o);
        }
    }

    @Override
    protected void onActivityResult(int req, final int res, final Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_BK_SAVE || req == REQ_BK_OPEN) { bkResult(req, res, data); return; }
        if (req == REQ_SAVE_NEW) { saveNewResult(res, data); return; }
        if (req == REQ_SAVE_PICK) { savePickResult(res, data); return; }
        if (req == REQ_FILE) {
    if (res != RESULT_OK || data == null) {
        JSONObject o = new JSONObject();
        try { o.put("ok", false); o.put("err", "cancel"); } catch (Exception e) { /* ignore */ }
        call("onOpenFiles", o);
        return;
    }
    ArrayList<Uri> us = new ArrayList<Uri>();
    try {
        ClipData cd = data.getClipData();
        if (cd != null) for (int i = 0; i < cd.getItemCount(); i++) {
            Uri u = cd.getItemAt(i).getUri();
            if (u != null) us.add(u);
        }
        if (us.isEmpty() && data.getData() != null) us.add(data.getData());
    } catch (Throwable t) { /* ignore */ }
    if (us.isEmpty()) {
        JSONObject o = new JSONObject();
        try { o.put("ok", false); o.put("err", "cancel"); } catch (Exception e) { /* ignore */ }
        call("onOpenFiles", o);
        return;
    }
    importUris(us, false, data.getFlags());
    return;
        }
        if (req != REQ_CAM && req != REQ_GAL) return;
        if (res != RESULT_OK) {
            photoBusy = false; clearPhoto();
            call("onPhotoCancel", null);
            return;
        }
        photoBusy = true;
        final boolean gal = req == REQ_GAL;
        worker.execute(new Runnable() {
            @Override
            public void run() {
                if (gal) {
                    // صورة واحدة أو كذا صورة: كلها بتتنسخ الأول للطابور وبعدين بتتجهز واحدة واحدة
                    ArrayList<Uri> us = new ArrayList<Uri>();
                    try {
                        if (data != null) {
                            ClipData cd = data.getClipData();
                            if (cd != null) {
                                for (int i = 0; i < cd.getItemCount(); i++) {
                                    Uri u = cd.getItemAt(i).getUri();
                                    if (u != null) us.add(u);
                                }
                            }
                            if (us.isEmpty() && data.getData() != null) us.add(data.getData());
                        }
                    } catch (Throwable t) { /* ignore */ }
                    for (File old : queued()) old.delete();
                    long ts = System.currentTimeMillis();
                    int n = 0;
                    for (int i = 0; i < us.size(); i++) {
                        File dst = new File(queueDir(), "q" + ts + "_" + (1000 + i) + ".img");
                        try { copyUri(us.get(i), dst); n++; } catch (Throwable t) { dst.delete(); }
                    }
                    if (n == 0) {
                        JSONObject o = new JSONObject();
                        try { o.put("ok", false); o.put("err", "gallery"); } catch (Exception e) { /* ignore */ }
                        photoBusy = false;
                        call("onPhotoFail", o);
                        return;
                    }
                    nextQueued();
                    return;
                }
                JSONObject o = new JSONObject();
                try {
                    File src = captureFile();
                    if (!src.exists() || src.length() == 0) throw new Exception("empty");
                    int[] wh = Img.prepare(src, photoFile(), smallFile(), maxSide(), SMALL_SIDE);
                    if (wh == null) throw new Exception("decode");
                    o.put("ok", true);
                    o.put("left", 0);
                    o.put("w", wh[0]); o.put("h", wh[1]); o.put("sw", wh[2]); o.put("sh", wh[3]);
                    o.put("t", System.currentTimeMillis());
                    callPhoto(o);
                } catch (Throwable t) {
                    try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
                    photoBusy = false;
                    call("onPhotoFail", o);
                }
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == REQ_CAMPERM && pendingCamPerm != null) {
            if (grants.length > 0 && grants[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
                pendingCamPerm.grant(pendingCamPerm.getResources());
            else pendingCamPerm.deny();
            pendingCamPerm = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pageReady) runJs("window.onResumeApp&&onResumeApp()");
        if (upd != null) upd.onResume();
    }

    @Override
    public void onBackPressed() {
        if (!pageReady) { finish(); return; }
        runJs("window.onBackKey&&onBackKey()");
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private Uri shareUri(File f) {
        Uri u = Files.uriFor(this, f);
        if (u == null) u = Uri.fromFile(f);
        return u;
    }

    private static float[] quadOf(JSONArray a) throws Exception {
        float[] q = new float[8];
        for (int i = 0; i < 8; i++) q[i] = (float) a.getDouble(i);
        return q;
    }

    // ---------------- v0.47: نسخة احتياطية ZIP بإيدك («ملفاتي» + الأرشيف + السجل + الإعدادات) ----------------
    // الملف: a2r-cam-backup.json (أول حاجة) + w/<اسم الصورة> لكل صور الشغل. بيشتغل من أندرويد 4.1.
    static final String BK_JSON = "a2r-cam-backup.json";

    private String bkName() {
        return "A2R-CAM-backup-" + new java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US).format(new java.util.Date()) + ".zip";
    }

    private static File downloadsDir() {
        try { return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS); } catch (Throwable t) { return null; }
    }

    /** بيكتب الـZIP. بيرجّع عدد الصور. */
    private int writeZip(OutputStream os, String json) throws Exception {
        ZipOutputStream zo = new ZipOutputStream(new java.io.BufferedOutputStream(os, 65536));
        int n = 0;
        try {
            zo.setLevel(Deflater.DEFAULT_COMPRESSION);
            zo.putNextEntry(new ZipEntry(BK_JSON));
            zo.write(json.getBytes("UTF-8"));
            zo.closeEntry();
            zo.setLevel(Deflater.NO_COMPRESSION); // الصور JPG متضغطة أصلاً — من غير ضغط تاني (أسرع على الموبايلات الضعيفة)
            File[] l = workDir().listFiles();
            if (l != null) {
                java.util.Arrays.sort(l);
                byte[] buf = new byte[65536];
                for (File f : l) {
                    if (!f.isFile() || !safeName(f.getName()) || f.getName().endsWith(".rtmp")) continue;
                    InputStream in = new FileInputStream(f);
                    try {
                        zo.putNextEntry(new ZipEntry("w/" + f.getName()));
                        int r;
                        while ((r = in.read(buf)) > 0) zo.write(buf, 0, r);
                        zo.closeEntry();
                        n++;
                    } finally {
                        try { in.close(); } catch (Throwable t) { /* ignore */ }
                    }
                }
            }
            zo.finish();
        } finally {
            try { zo.close(); } catch (Throwable t) { /* ignore */ }
        }
        return n;
    }

    private void bkDone(boolean ok, String err, int n, String where) {
        JSONObject o = new JSONObject();
        try { o.put("ok", ok); o.put("err", err == null ? "" : err); o.put("n", n); o.put("where", where == null ? "" : where); } catch (Exception e) { /* ignore */ }
        call("onBackupDone", o);
    }

    /** أندرويد 4.1–4.3 (أو لو مفيش اختيار مكان): بيتحفظ في Download على طول. */
    private void bkToDownloads(final String json) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                File d = downloadsDir();
                File f = null, tmp = null;
                try {
                    if (d == null || !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) throw new Exception("nodir");
                    d.mkdirs();
                    f = new File(d, bkName());
                    tmp = new File(d, f.getName() + ".part");
                    int n;
                    OutputStream os = new FileOutputStream(tmp);
                    try { n = writeZip(os, json); } finally { try { os.close(); } catch (Throwable t) { /* ignore */ } }
                    if (!tmp.renameTo(f)) throw new Exception("rename");
                    scan(f);
                    bkDone(true, null, n, "Download/" + f.getName());
                } catch (Throwable t) {
                    if (tmp != null) tmp.delete();
                    bkShare(json, String.valueOf(t));
                }
            }
        });
    }

    /** آخر حل: الملف بيتعمل جوه التطبيق ويتبعت بـ«مشاركة» (واتساب/درايف/...). */
    private void bkShare(final String json, final String why) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    File d = getExternalCacheDir();
                    if (d == null) d = getCacheDir();
                    d = new File(d, "bk");
                    d.mkdirs();
                    File[] old = d.listFiles();
                    if (old != null) for (File x : old) x.delete();
                    final File f = new File(d, bkName());
                    int n;
                    OutputStream os = new FileOutputStream(f);
                    try { n = writeZip(os, json); } finally { try { os.close(); } catch (Throwable t) { /* ignore */ } }
                    final int nn = n;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                Intent i = new Intent(Intent.ACTION_SEND);
                                i.setType("application/zip");
                                i.putExtra(Intent.EXTRA_STREAM, shareUri(f));
                                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                startActivity(Intent.createChooser(i, "احفظ النسخة الاحتياطية"));
                                bkDone(true, null, nn, "share");
                            } catch (Throwable t) {
                                bkDone(false, "share", 0, null);
                            }
                        }
                    });
                } catch (Throwable t) {
                    bkDone(false, why == null ? String.valueOf(t) : why, 0, null);
                }
            }
        });
    }

    private void bkResult(final int req, int res, final Intent data) {
        final Uri u = (res == RESULT_OK && data != null) ? data.getData() : null;
        if (req == REQ_BK_SAVE) {
            final String json = bkState;
            bkState = null;
            if (u == null || json == null) { bkDone(false, "cancel", 0, null); return; }
            call("onBackupBusy", null);
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    OutputStream os = null;
                    try {
                        os = getContentResolver().openOutputStream(u, "w");
                        if (os == null) throw new Exception("open");
                        int n = writeZip(os, json);
                        os = null;
                        bkDone(true, null, n, "picked");
                    } catch (Throwable t) {
                        try { if (os != null) os.close(); } catch (Throwable e) { /* ignore */ }
                        try { if (Build.VERSION.SDK_INT >= 19) android.provider.DocumentsContract.deleteDocument(getContentResolver(), u); } catch (Throwable e) { /* ignore */ }
                        bkDone(false, String.valueOf(t), 0, null);
                    }
                }
            });
            return;
        }
        if (u == null) { restoreDone(false, "cancel", 0, 0); return; }
        restoreFrom(u, null);
    }

    private void restoreDone(boolean ok, String err, int added, int skipped) {
        JSONObject o = new JSONObject();
        try { o.put("ok", ok); o.put("err", err == null ? "" : err); o.put("added", added); o.put("skipped", skipped); } catch (Exception e) { /* ignore */ }
        call("onRestoreData", o);
    }

    /** بيقرا الـZIP: الصور اللي مش موجودة بس بتتضاف (مفيش حاجة بتتكتب فوق حاجة)، والبيانات بتستنى الصفحة تدمجها. */
    private void restoreFrom(final Uri u, final File file) {
        call("onBackupBusy", null);
        worker.execute(new Runnable() {
            @Override
            public void run() {
                InputStream raw = null;
                ZipInputStream zi = null;
                int added = 0, skipped = 0, count = 0;
                String json = null;
                File tmp = null;
                try {
                    raw = file != null ? new FileInputStream(file) : getContentResolver().openInputStream(u);
                    if (raw == null) throw new Exception("open");
                    zi = new ZipInputStream(new java.io.BufferedInputStream(raw, 65536));
                    ZipEntry e;
                    byte[] buf = new byte[65536];
                    while ((e = zi.getNextEntry()) != null) {
                        if (++count > 50000) throw new Exception("count");
                        String nm = e.getName();
                        if (json == null) {
                            // أول حاجة لازم تكون بيانات CAM — غير كده الملف مش نسخة احتياطية
                            if (!BK_JSON.equals(nm)) throw new Exception("notbackup");
                            ByteArrayOutputStream bo = new ByteArrayOutputStream();
                            int r;
                            while ((r = zi.read(buf)) > 0) {
                                bo.write(buf, 0, r);
                                if (bo.size() > 40 * 1024 * 1024) throw new Exception("big");
                            }
                            json = new String(bo.toByteArray(), "UTF-8");
                            if (json.indexOf("\"a2rcam\"") < 0) throw new Exception("notbackup");
                            continue;
                        }
                        if (e.isDirectory() || !nm.startsWith("w/")) continue;
                        String n = nm.substring(2);
                        if (!safeName(n) || n.endsWith(".rtmp")) continue;
                        File dst = new File(workDir(), n);
                        if (dst.exists()) { skipped++; continue; } // موجودة أصلاً — مبنكتبش فوقها
                        tmp = new File(workDir(), n + ".rtmp");
                        OutputStream os = new FileOutputStream(tmp);
                        try {
                            int r;
                            while ((r = zi.read(buf)) > 0) os.write(buf, 0, r);
                        } finally {
                            try { os.close(); } catch (Throwable t) { /* ignore */ }
                        }
                        if (!tmp.renameTo(dst)) throw new Exception("space");
                        tmp = null;
                        added++;
                    }
                    if (json == null) throw new Exception("notbackup");
                    restoreState = json;
                    restoreDone(true, null, added, skipped);
                } catch (Throwable t) {
                    if (tmp != null) tmp.delete();
                    String m = String.valueOf(t.getMessage());
                    String why;
                    if ("notbackup".equals(m)) why = "notbackup";
                    else if (t instanceof java.util.zip.ZipException) why = "corrupt";
                    else if (m.indexOf("ENOSPC") >= 0 || m.indexOf("space") >= 0) why = "space";
                    else why = m;
                    restoreDone(false, why, added, skipped);
                } finally {
                    try { if (zi != null) zi.close(); else if (raw != null) raw.close(); } catch (Throwable t) { /* ignore */ }
                }
            }
        });
    }

    /** أحدث نسخة احتياطية في Download (لأندرويد قديم من غير منتقي ملفات). */
    private File newestBackup() {
        File d = downloadsDir();
        File[] l = d == null ? null : d.listFiles();
        File best = null;
        if (l != null) for (File f : l) {
            String n = f.getName();
            if (f.isFile() && n.startsWith("A2R-CAM-backup") && n.endsWith(".zip") && (best == null || f.lastModified() > best.lastModified())) best = f;
        }
        return best;
    }

    // ---------------- تعديل الملفات (زي A2R): فتح صورة/PDF من بره + إضافة/مسح إيصال ----------------
    private JSONObject saveBitmapItem(Bitmap b, String grp, boolean pdf) throws Exception {
        String name = "of_" + System.currentTimeMillis() + "_" + (int) (Math.random() * 100000) + ".jpg";
        File f = new File(workDir(), name);
        if (!Img.saveJpeg(b, f, jpegQ())) throw new Exception("save");
        float k = Math.min(1f, 260f / Math.max(b.getWidth(), b.getHeight()));
        Bitmap t = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)),
                Math.max(1, Math.round(b.getHeight() * k)), true);
        Img.saveJpeg(t, new File(workDir(), name.replace(".jpg", "_t.jpg")), 75);
        if (t != b) t.recycle();
        // نسخة «الأصل» زي الصور المتصورة: من غيرها «اظبط الصورة» (فلتر/تدوير/تحسين)
        // وتعديل الباتش كانوا بيرفضوا يشتغلوا على الملف المفتوح من بره أصلاً
        String on = name.replace(".jpg", "_o.jpg");
        boolean hasOrig = copyFile(f, new File(workDir(), on));
        JSONObject o = new JSONObject();
        o.put("f", name);
        o.put("o", hasOrig ? on : "");
        o.put("t", name.replace(".jpg", "_t.jpg"));
        o.put("w", b.getWidth());
        o.put("h", b.getHeight());
        o.put("pdf", pdf ? 1 : 0);
        o.put("grp", grp);
        return o;
    }

    private void pdfItems(Uri u, String grp, JSONArray items) throws Exception {
        if (Build.VERSION.SDK_INT < 21) throw new Exception("pdfold");
        // PdfRenderer بالانعكاس علشان التطبيق يفضل شغال على أندرويد 4.1 (minSdk 16)
        android.os.ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(u, "r");
        if (fd == null) throw new Exception("open");
        Object renderer = null;
        try {
            Class<?> rc = Class.forName("android.graphics.pdf.PdfRenderer");
            renderer = rc.getConstructor(android.os.ParcelFileDescriptor.class).newInstance(fd);
            int count = (Integer) rc.getMethod("getPageCount").invoke(renderer);
            Class<?> pc = Class.forName("android.graphics.pdf.PdfRenderer$Page");
            for (int i = 0; i < count && i < 60; i++) {
                Object page = rc.getMethod("openPage", int.class).invoke(renderer, i);
                try {
                    int pw = (Integer) pc.getMethod("getWidth").invoke(page);
                    int ph = (Integer) pc.getMethod("getHeight").invoke(page);
                    float scale = Math.min(2400f / Math.max(1, Math.max(pw, ph)), 3f);
                    int w = Math.max(1, Math.round(pw * scale));
                    int h = Math.max(1, Math.round(ph * scale));
                    Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    new android.graphics.Canvas(b).drawColor(0xFFFFFFFF);
                    pc.getMethod("render", Bitmap.class, android.graphics.Rect.class,
                            android.graphics.Matrix.class, int.class).invoke(page, b, null, null, 1);
                    items.put(saveBitmapItem(b, grp, true));
                    b.recycle();
                } finally {
                    try { pc.getMethod("close").invoke(page); } catch (Throwable t) { /* ignore */ }
                }
            }
        } finally {
            try { if (renderer != null) renderer.getClass().getMethod("close").invoke(renderer); } catch (Throwable t) { /* ignore */ }
            try { fd.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    /** اسم الملف الأصلي زي ما هو عند صاحبه (للعرض في سؤال الحفظ). */
    private String displayName(Uri u) {
        try {
            Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        String n = c.getString(0);
                        if (n != null && n.length() > 0) return n;
                    }
                } finally { c.close(); }
            }
        } catch (Throwable t) { /* ignore */ }
        try {
            String seg = u.getLastPathSegment();
            if (seg != null && seg.length() > 0) return Uri.decode(seg);
        } catch (Throwable t) { /* ignore */ }
        return "";
    }

    private void importUris(final ArrayList<Uri> us, final boolean ext, int flags) {
        // لو البرنامج اللي بعت الملف ادّى صلاحية ثابتة (قراية/كتابة)، ناخدها عشان الحفظ
        // على نفس الملف يفضل شغال حتى بعد ما التطبيق يتقفل ويتفتح.
        if (Build.VERSION.SDK_INT >= 19 && (flags & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) {
            int take = flags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if (take != 0) for (Uri u : us) {
                try { getContentResolver().takePersistableUriPermission(u, take); } catch (Throwable t) { /* ignore */ }
            }
        }
        if (ext) call("onOpenBusy", null); // ملف من بره: «بيفتح الملف» لحد ما يظهر على طول، مش واجهة البداية
        worker.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject o = new JSONObject();
                JSONArray items = new JSONArray();
                String err = "";
                try {
                    for (int i = 0; i < us.size(); i++) {
                        Uri u = us.get(i);
                        String grp = "g" + System.currentTimeMillis() + "_" + i;
                        String mime = null;
                        try { mime = getContentResolver().getType(u); } catch (Throwable t) { /* ignore */ }
                        boolean pdf = mime != null && mime.indexOf("pdf") >= 0;
                        if (!pdf && mime == null && u.toString().toLowerCase().endsWith(".pdf")) pdf = true;
                        int before = items.length();
                        try {
                            if (pdf) {
                                pdfItems(u, grp, items);
                            } else {
                                File tmp = new File(getCacheDir(), "of_tmp_" + i + ".img");
                                copyUri(u, tmp);
                                int rot = Img.exifRotation(tmp);
                                Bitmap b = Img.decode(tmp, maxSide(), false);
                                tmp.delete();
                                if (b == null) throw new Exception("decode");
                                b = Img.rotate(b, rot);
                                items.put(saveBitmapItem(b, grp, false));
                                b.recycle();
                            }
                        } catch (Throwable t) {
                            String m = String.valueOf(t.getMessage());
                            if (m != null && m.indexOf("pdfold") >= 0) err = "pdfold";
                            else if (err.length() == 0) err = "decode";
                        }
                        // الملف الأصلي (URI + اسم + نوع) بيروح للصفحة: أي تعديل بعد كده
                        // يسأل حفظ على نفس الملف في مكانه ولا إنشاء ملف جديد.
                        for (int k = before; k < items.length(); k++) {
                            try {
                                JSONObject it = items.getJSONObject(k);
                                it.put("src", u.toString());
                                it.put("srcName", displayName(u));
                                it.put("srcMime", mime == null ? (pdf ? "application/pdf" : "image/jpeg") : mime);
                            } catch (Throwable t) { /* ignore */ }
                        }
                    }
                    o.put("ok", items.length() > 0);
                    o.put("items", items);
                    o.put("ext", ext ? 1 : 0);
                    if (items.length() == 0) o.put("err", err.length() > 0 ? err : "decode");
                } catch (Throwable t) {
                    try { o.put("ok", false); o.put("err", "decode"); } catch (Exception e) { /* ignore */ }
                }
                call("onOpenFiles", o);
            }
        });
    }

    private void handleOpenIntent(Intent i) {
        if (i == null) return;
        String act = i.getAction();
        if (!Intent.ACTION_VIEW.equals(act) && !Intent.ACTION_SEND.equals(act) && !Intent.ACTION_SEND_MULTIPLE.equals(act)) return;
        ArrayList<Uri> us = new ArrayList<Uri>();
        try {
            if (Intent.ACTION_VIEW.equals(act) && i.getData() != null) us.add(i.getData());
            Object stream = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) us.add((Uri) stream);
            ArrayList<Uri> multi = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (multi != null) for (Uri u : multi) if (u != null && !us.contains(u)) us.add(u);
            ClipData cd = i.getClipData();
            if (cd != null) for (int k = 0; k < cd.getItemCount(); k++) {
                Uri u = cd.getItemAt(k).getUri();
                if (u != null && !us.contains(u)) us.add(u);
            }
        } catch (Throwable t) { /* ignore */ }
        if (!us.isEmpty()) importUris(us, true, i.getFlags());
    }

    // ---------------- حفظ الملف المعدّل: على نفس الملف في مكانه أو إنشاء ملف جديد ----------------
    // الناتج بيتعمل الأول في ملف مؤقت جوه التطبيق، وبعدين بيتنسخ فوق الهدف. لو الهدف
    // مش قابل للكتابة (الملف جاي من POS2/واتساب للقراية بس) بنرجّع err=nowrite والصفحة
    // بتعرض بوضوح: اختيار نفس الملف مرة واحدة من مختار النظام (ACTION_OPEN_DOCUMENT
    // بإذن كتابة ثابت) وبعدها الحفظ فوقه في مكانه والحفظ الجاي مباشر، أو إنشاء جديد،
    // أو رجوع — مفيش حفظ صامت في مكان تاني أبداً.
    private void saveDone(JSONObject a, boolean ok, String err, String where, String uri, String name) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", ok);
            o.put("err", err == null ? "" : err);
            o.put("where", where == null ? "" : where);
            o.put("uri", uri == null ? "" : uri);
            o.put("name", name == null ? "" : name);
            o.put("sid", a == null ? "" : a.optString("sid", ""));
            o.put("mode", a == null ? "" : a.optString("mode", ""));
            o.put("picked", a == null ? "" : a.optString("_picked", ""));
            // هل عرفنا فولدر الأصلي؟ الصفحة تقول «هيفتح على مكانه» بس لو عرفناه فعلاً
            int place = 0;
            if ("nowrite".equals(err) && a != null) {
                try {
                    String ou = a.optString("uri", "");
                    if (ou.length() > 0 && initialUriFor(Uri.parse(ou), a.optString("origName", "")) != null) place = 1;
                } catch (Throwable t) { /* المكان مش معروف */ }
            }
            o.put("place", place);
            o.put("allfiles", allFilesGranted() ? 1 : 0);
        } catch (Exception e) { /* ignore */ }
        call("onSaveEdited", o);
    }

    private int[] paOfSave(JSONObject a) {
        try {
            JSONArray x = a.optJSONArray("pa");
            if (x == null || x.length() < 3) return null;
            return new int[]{x.getInt(0), x.getInt(1), x.getInt(2)};
        } catch (Exception e) {
            return null;
        }
    }

    /** بيجهّز الناتج المعدّل (PDF الإيصالات أو صورة الباتش بالورقة) في ملف مؤقت. */
    private File buildEdited(JSONObject a) throws Exception {
        File dir = new File(getCacheDir(), "saveout");
        dir.mkdirs();
        if ("receipt".equals(a.optString("kind", ""))) {
            JSONArray fs = a.getJSONArray("files");
            if (fs.length() == 0) throw new Exception("empty");
            File[] imgs = new File[fs.length()];
            for (int i = 0; i < imgs.length; i++) {
                String n = fs.getString(i);
                if (!safeName(n)) throw new Exception("name");
                imgs[i] = new File(workDir(), n);
                if (!imgs[i].exists()) throw new Exception("missing " + (i + 1));
            }
            boolean[] nt = new boolean[imgs.length];
            JSONArray nta = a.optJSONArray("nt");
            if (nta != null) for (int i = 0; i < imgs.length && i < nta.length(); i++) nt[i] = nta.optInt(i, 0) != 0;
            File out = new File(dir, "edited_" + System.currentTimeMillis() + ".pdf");
            if (!Pdf.build(imgs, out, a.optString("name", ""), a.optString("unit", ""), a.optString("date", ""), nt, RcMeta.keywordsFor(this, imgs)))
                throw new Exception("pdf");
            return out;
        }
        String file = a.getString("file");
        if (!safeName(file)) throw new Exception("name");
        File src = new File(workDir(), file);
        if (!src.exists()) throw new Exception("missing");
        File out = new File(dir, "edited_" + System.currentTimeMillis() + ".jpg");
        boolean ok = Img.composeBatch(src, out,
                (float) a.optDouble("cx", 0.5), (float) a.optDouble("cy", 0.5), (float) a.optDouble("s", 1),
                a.optBoolean("on", false), a.optString("name", ""), a.optString("unit", ""), a.optString("date", ""), paOfSave(a));
        if (!ok) throw new Exception("compose");
        // صيغة الناتج زي صيغة الأصلي (PNG/WebP ميتكتبش جواه JPEG)
        String mime = a.optString("mime", "");
        if ("image/png".equals(mime) || "image/webp".equals(mime)) {
            Bitmap b = BitmapFactory.decodeFile(out.getAbsolutePath());
            if (b == null) throw new Exception("decode");
            File conv = new File(dir, "edited_" + System.currentTimeMillis() + ("image/png".equals(mime) ? ".png" : ".webp"));
            OutputStream os = new FileOutputStream(conv);
            boolean cok;
            try {
                cok = b.compress("image/png".equals(mime) ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.WEBP, 95, os);
            } finally {
                try { os.close(); } catch (Throwable t) { /* ignore */ }
                b.recycle();
            }
            if (!cok) { conv.delete(); throw new Exception("convert"); }
            out.delete();
            return conv;
        }
        return out;
    }

    /** نسخ الناتج فوق الهدف بنفس الـURI (كتابة فوق الأصلي في مكانه). */
    private void writeEdited(final JSONObject a, final Uri target, final String where) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                File tmp = null;
                OutputStream os = null;
                InputStream in = null;
                boolean built = false;
                try {
                    tmp = buildEdited(a);
                    built = true;
                    // كتابة مباشرة على المسار الحقيقي لو النظام سامح (من غير مختار)
                    if (!"file".equals(target.getScheme())) {
                        String rp = realPathOf(target);
                        if (rp == null)
                            rp = findFileOnStorage(target,
                                    a.optString("origName", ""));
                        File direct = rp == null ? null : new File(rp);
                        long wantSize = sizeOf(target);
                        if (direct != null && direct.isFile() && direct.canWrite()
                                && (wantSize <= 0 || direct.length() == wantSize)) {
                            try {
                                os = new FileOutputStream(direct);
                                in = new FileInputStream(tmp);
                                byte[] b2 = new byte[65536];
                                int n2;
                                while ((n2 = in.read(b2)) > 0) os.write(b2, 0, n2);
                                os.flush(); os.close(); os = null;
                                in.close(); in = null;
                                saveDone(a, true, null, where, target.toString(), displayName(target));
                                return;
                            } catch (Throwable t) {
                                try { if (os != null) os.close(); } catch (Throwable x) { }
                                os = null;
                                try { if (in != null) in.close(); } catch (Throwable x) { }
                                in = null;
                                // المباشر فشل: نكمل بكتابة العنوان العادية
                            }
                        }
                    }
                    // "wt" = كتابة مع تصفير الملف الأول، عشان ميفضلش بقايا من النسخة القديمة
                    os = "file".equals(target.getScheme())
                            ? new FileOutputStream(new File(target.getPath()))
                            : getContentResolver().openOutputStream(target, "wt");
                    if (os == null) throw new SecurityException("open");
                    in = new FileInputStream(tmp);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    os.flush();
                    os.close(); os = null;
                    in.close(); in = null;
                    saveDone(a, true, null, where, target.toString(), displayName(target));
                } catch (Throwable t) {
                    // صلاحية مرفوضة في مرحلة الكتابة = الأصلي للقراية بس (الصفحة هتعرض
                    // اختيار نفس الملف مرة واحدة). فشل تجهيز الناتج نفسه خطأ حفظ عادي.
                    String m = String.valueOf(t).toLowerCase();
                    boolean noWrite = built && (t instanceof SecurityException
                            || m.indexOf("permission") >= 0
                            || m.indexOf("read-only") >= 0 || m.indexOf("readonly") >= 0
                            || m.indexOf("not permitted") >= 0 || m.indexOf("access denied") >= 0
                            || m.indexOf("unsupportedoperation") >= 0);
                    saveDone(a, false, noWrite ? "nowrite" : "write", null, null, null);
                } finally {
                    try { if (os != null) os.close(); } catch (Throwable t) { /* ignore */ }
                    try { if (in != null) in.close(); } catch (Throwable t) { /* ignore */ }
                    if (tmp != null) tmp.delete();
                }
            }
        });
    }

    /** هل الملف اللي اختاره المستخدم هو نفسه الأصلي؟ بنتأكد قبل أي كتابة:
        نفس الـdocument id لو الاتنين من نفس المزوّد، أو نفس الاسم ونفس نوع الملف.
        لو مش هو، مفيش كتابة فوقه أبداً وبنرجّع wrongfile للصفحة تقول كده بوضوح. */
    /** تطبيع الاسم: الهمزة وأشكالها والتشكيل والتطويل وة/ه وى/ي
        اختلافات كتابة لنفس الملف، مش ملف تاني. */
    private String normName(String s) {
        if (s == null) return "";
        String t = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC);
        t = t.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
            .replace('ٱ', 'ا').replace('ؤ', 'و').replace('ئ', 'ي')
            .replace('ى', 'ي').replace('ة', 'ه');
        t = t.replaceAll("[\u064B-\u0652\u0670\u0640]", "");
        return t.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
    }

    private boolean samePickedFile(JSONObject a, Uri picked) {
        try {
            String origUri = a.optString("uri", "");
            if (Build.VERSION.SDK_INT >= 19 && origUri.length() > 0) {
                Uri orig = Uri.parse(origUri);
                if (android.provider.DocumentsContract.isDocumentUri(this, orig)
                        && android.provider.DocumentsContract.isDocumentUri(this, picked)
                        && String.valueOf(orig.getAuthority()).equals(String.valueOf(picked.getAuthority()))) {
                    String d1 = android.provider.DocumentsContract.getDocumentId(orig);
                    String d2 = android.provider.DocumentsContract.getDocumentId(picked);
                    if (d1 != null && d1.equals(d2)) return true;
                    // معرّف مختلف مش رفض لوحده: نفس الملف ممكن ييجي
                    // بمعرّف من مزوّد ويتختار بمعرّف تاني، نكمل للاسم
                }
            }
        } catch (Throwable t) { /* نكمل بفحص الاسم والنوع */ }
        // مسار الأصلي ومسار المختار معروفين بيقين ومختلفين = نسخة تانية بنفس الاسم،
        // مفيش كتابة فوقها أبداً حتى لو الاسم والنوع زي الأصلي بالظبط.
        try {
            String ou = a.optString("uri", "");
            if (ou.length() > 0) {
                String op = realPathOf(Uri.parse(ou));
                String pp = realPathOf(picked);
                if (op != null && pp != null
                        && normName(normPath(op)).equals(normName(normPath(pp))))
                    return true;
                // مسار مختلف مش رفض لوحده لو الاسم بعد التطبيع هو
                // نفسه: المسار الأصلي ممكن يكون مستنتج غلط
            }
        } catch (Throwable t) { /* نكمل بفحص الاسم والنوع */ }
        String origName = a.optString("origName", "");
        String pickedName = displayName(picked);
        if (origName.length() > 0 && (pickedName.length() == 0
                || !normName(origName).equals(normName(pickedName))))
            return false;
        String want = a.optString("mime", "");
        String got = null;
        try { got = getContentResolver().getType(picked); } catch (Throwable t) { /* ignore */ }
        if (want.length() > 0 && got != null && got.length() > 0
                && !"application/octet-stream".equals(got)) {
            boolean wantPdf = want.indexOf("pdf") >= 0;
            boolean gotPdf = got.indexOf("pdf") >= 0;
            boolean wantImg = want.startsWith("image/");
            boolean gotImg = got.startsWith("image/");
            if ((wantPdf && !gotPdf) || (wantImg && !gotImg)) return false;
        }
        return true;
    }


    /** تطبيع المسار: صيغ مختلفة لنفس المكان (/sdcard و/storage/self/primary) تبقى صيغة واحدة. */
    private String normPath(String p) {
        if (p == null) return null;
        p = p.replace('\\', '/');
        while (p.indexOf("//") >= 0) p = p.replace("//", "/");
        if (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if ("/sdcard".equals(p)) return "/storage/emulated/0";
        if (p.startsWith("/sdcard/")) return "/storage/emulated/0/" + p.substring("/sdcard/".length());
        if ("/storage/self/primary".equals(p)) return "/storage/emulated/0";
        if (p.startsWith("/storage/self/primary/"))
            return "/storage/emulated/0/" + p.substring("/storage/self/primary/".length());
        if ("/data/media/0".equals(p)) return "/storage/emulated/0";
        if (p.startsWith("/data/media/0/"))
            return "/storage/emulated/0/" + p.substring("/data/media/0/".length());
        return p;
    }

    private boolean isVolumeId(String v) {
        return v != null && v.matches("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}");
    }

    /** مسار من صف استعلام: _data لو موجود، وإلا relative_path + اسم الملف (أندرويد 10+). */
    private String pathFromCursor(Cursor c) {
        try {
            int di = c.getColumnIndex("_data");
            if (di >= 0 && !c.isNull(di)) {
                String p = c.getString(di);
                if (p != null && p.length() > 0) return normPath(p);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                int ri = c.getColumnIndex("relative_path");
                int ni = c.getColumnIndex("_display_name");
                if (ri >= 0 && ni >= 0 && !c.isNull(ni)) {
                    String nm = c.getString(ni);
                    String rel = c.isNull(ri) ? "" : c.getString(ri);
                    if (nm != null && nm.length() > 0) {
                        if (rel == null) rel = "";
                        rel = rel.replace('\\', '/');
                        while (rel.startsWith("/")) rel = rel.substring(1);
                        while (rel.endsWith("/")) rel = rel.substring(0, rel.length() - 1);
                        String base = "/storage/emulated/0";
                        int vi = c.getColumnIndex("volume_name");
                        if (vi >= 0 && !c.isNull(vi)) {
                            String vol = c.getString(vi);
                            if (vol != null && vol.length() > 0 && !"external_primary".equals(vol))
                                base = "/storage/" + vol;
                        }
                        return normPath(base + "/" + (rel.length() > 0 ? rel + "/" : "") + nm);
                    }
                }
            }
        } catch (Throwable t) { /* مفيش مسار في الصف ده */ }
        return null;
    }

    private String[] pathProj() {
        return Build.VERSION.SDK_INT >= 29
                ? new String[]{"_data", "relative_path", "_display_name", "volume_name"}
                : new String[]{"_data"};
    }

    /** مسار الملف من المزوّد نفسه لو بيرد على _data/relative_path (MediaStore مثلاً). */
    private String queryUriPath(Uri u) {
        try {
            Cursor c = getContentResolver().query(u, pathProj(), null, null, null);
            if (c != null) {
                try { if (c.moveToFirst()) return pathFromCursor(c); }
                finally { c.close(); }
            }
        } catch (Throwable t) {
            // مزوّد بيرفض عمود مش عنده (FileProvider مثلاً): نجرب _data لوحده
            try {
                Cursor c = getContentResolver().query(u, new String[]{"_data"}, null, null, null);
                if (c != null) {
                    try { if (c.moveToFirst()) return pathFromCursor(c); }
                    finally { c.close(); }
                }
            } catch (Throwable t2) { /* المزوّد مش بيقول المسار */ }
        }
        return null;
    }

    /** مسار ملف في مكتبة الوسائط برقمه: ده فكّ msf:<id> وimage:<id> وأخواتهم. */
    private String mediaPathById(Uri base, String id) {
        if (base == null || id == null || id.length() == 0) return null;
        try {
            Cursor c = getContentResolver().query(base, pathProj(), "_id=?", new String[]{id}, null);
            if (c != null) {
                try { if (c.moveToFirst()) return pathFromCursor(c); }
                finally { c.close(); }
            }
        } catch (Throwable t) { /* الرقم مش باين لينا */ }
        return null;
    }

    /** مسار تنزيل برقمه من مدير التنزيلات (docId رقمي بس من مزوّد التنزيلات). */
    private String downloadsPathById(String id) {
        String[] bases = {"content://downloads/public_downloads/", "content://downloads/all_downloads/"};
        for (int b = 0; b < bases.length; b++) {
            try {
                Uri u = Uri.parse(bases[b] + id);
                Cursor c = getContentResolver().query(u,
                        new String[]{"_data", "local_filename", "local_uri"}, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst()) {
                            String p = pathFromCursor(c);
                            if (p != null && p.startsWith("/")) return p;
                            int li = c.getColumnIndex("local_filename");
                            if (li >= 0 && !c.isNull(li)) {
                                String lf = c.getString(li);
                                if (lf != null && lf.startsWith("/")) return normPath(lf);
                            }
                            int ui = c.getColumnIndex("local_uri");
                            if (ui >= 0 && !c.isNull(ui)) {
                                String lu = c.getString(ui);
                                if (lu != null && lu.startsWith("file://"))
                                    return normPath(Uri.parse(lu).getPath());
                            }
                        }
                    } finally { c.close(); }
                }
            } catch (Throwable t) { /* نجرب اللي بعده */ }
        }
        return null;
    }

    private long sizeOf(Uri u) {
        try {
            Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null) {
                try { if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0); }
                finally { c.close(); }
            }
        } catch (Throwable t) { /* الحجم مش معروف */ }
        return -1;
    }

    /** وقت تعديل الأصلي بالملي ثانية لو المزوّد بيقوله، لفكّ تعادل النسخ المكررة بس. */
    private long modifiedOf(Uri u) {
        String[] cols = {"last_modified", "date_modified"};
        for (int i = 0; i < cols.length; i++) {
            try {
                Cursor c = getContentResolver().query(u, new String[]{cols[i]}, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst() && !c.isNull(0)) {
                            long v = c.getLong(0);
                            if (v > 0) return "date_modified".equals(cols[i]) ? v * 1000L : v;
                        }
                    } finally { c.close(); }
                }
            } catch (Throwable t) { /* العمود ده مش عند المزوّد */ }
        }
        return -1;
    }

    /**
     * فكّ معرّف المستند لمسار حقيقي حسب المزوّد نفسه، مش حسب شكل المعرّف بس:
     * externalstorage: ‏primary:/home:/<volume>: = مسار نسبي، raw: = مسار كامل.
     * downloads: ‏raw: مسار كامل، msf:<id> رقم في مكتبة الوسائط، ورقم بس = تنزيل.
     * media: ‏image:/video:/audio:/document:<id> رقم في مكتبة الوسائط.
     * أي مزوّد تاني معرّفه مش مسار ومبنخمّنش منه (msf: وimage: مش فولدرات).
     */
    private String docIdPath(Uri uri) {
        if (Build.VERSION.SDK_INT < 19) return null;
        try {
            if (!android.provider.DocumentsContract.isDocumentUri(this, uri)) return null;
            String auth = uri.getAuthority();
            String docId = android.provider.DocumentsContract.getDocumentId(uri);
            if (auth == null || docId == null) return null;
            int colon = docId.indexOf(':');
            String type = colon > 0 ? docId.substring(0, colon) : "";
            String rest = colon >= 0 ? docId.substring(colon + 1) : docId;
            if ("com.android.externalstorage.documents".equals(auth)) {
                if (rest.length() == 0) return null;
                if ("primary".equals(type)) return normPath("/storage/emulated/0/" + rest);
                if ("home".equals(type)) return normPath("/storage/emulated/0/Documents/" + rest);
                if ("raw".equals(type) && rest.startsWith("/")) return normPath(rest);
                if (isVolumeId(type)) return normPath("/storage/" + type + "/" + rest);
                return null;
            }
            if ("com.android.providers.downloads.documents".equals(auth)) {
                if ("raw".equals(type) && rest.startsWith("/")) return normPath(rest);
                if ("msf".equals(type)) {
                    String p = mediaPathById(MediaStore.Files.getContentUri("external"), rest);
                    if (p == null && Build.VERSION.SDK_INT >= 29)
                        p = mediaPathById(Uri.parse("content://media/external/downloads"), rest);
                    if (p == null) p = queryUriPath(Uri.parse("content://media/external/file/" + rest));
                    if (p == null && Build.VERSION.SDK_INT >= 29)
                        p = queryUriPath(Uri.parse("content://media/external/downloads/" + rest));
                    return p;
                }
                String id = "dl".equals(type) ? rest : docId;
                if (id.matches("[0-9]+")) return downloadsPathById(id);
                return null;
            }
            if ("com.android.providers.media.documents".equals(auth)) {
                Uri base = null;
                if ("image".equals(type)) base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                else if ("video".equals(type)) base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                else if ("audio".equals(type)) base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                else if ("document".equals(type)) base = MediaStore.Files.getContentUri("external");
                if (base == null || !rest.matches("[0-9]+")) return null;
                String p = mediaPathById(base, rest);
                if (p == null) p = mediaPathById(MediaStore.Files.getContentUri("external"), rest);
                if (p == null) p = queryUriPath(Uri.withAppendedPath(base, rest));
                return p;
            }
        } catch (Throwable t) { /* مش مستند أو المعرّف مش مسار */ }
        return null;
    }

    private void addCand(ArrayList<String> cand, ArrayList<Boolean> strong, String p, boolean s) {
        if (p == null) return;
        p = normPath(p);
        if (p == null || p.length() < 2 || cand.contains(p)) return;
        cand.add(p);
        strong.add(Boolean.valueOf(s));
    }

    private String joinSeg(List<String> seg, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < seg.size(); i++) {
            if (i > from) sb.append('/');
            sb.append(seg.get(i));
        }
        return sb.toString();
    }

    /**
     * استنتاج المسار من أجزاء عنوان FileProvider (واتساب/POS2 وغيرهم):
     * ‏.../external_files/Android/media/com.whatsapp/WhatsApp/Media/... أو .../Download/...
     * مرشّح موجود فعلاً وحجمه مطابق بيكسب. مرشّح قوي (بداية معروفة: Android/WhatsApp/
     * Download/DCIM/Pictures/Documents...) واسمه هو اسم الأصلي بيُقبل حتى لو النظام مخبّي
     * الملف عننا (Android/media بتاع تطبيق تاني) — ده مكان الملف نفسه مش تخمين نسخة.
     * مرشّح موجود بحجم مختلف = نسخة تانية، بيترفض ومبيتاخدش مكانه.
     */
    private String pathFromSegments(Uri uri, String name, long size) {
        try {
            List<String> seg = uri.getPathSegments();
            if (seg == null || seg.size() < 2) return null;
            ArrayList<String> cand = new ArrayList<String>();
            ArrayList<Boolean> strong = new ArrayList<Boolean>();
            String[] anchors = {"Android", "Download", "Downloads", "DCIM", "Pictures", "Documents",
                    "Movies", "Music", "WhatsApp", "WhatsApp Business", "Telegram", "Bluetooth", "A2R@POS"};
            String[] roots = {"external_files", "external", "external_storage", "sdcard", "primary", "root",
                    "all_ext", "all-ext", "allext"};
            boolean knownRoot = false;
            for (int r = 0; r < roots.length; r++) if (roots[r].equals(seg.get(0))) knownRoot = true;
            // عنوان فيه المسار الكامل: .../storage/emulated/0/... أو .../storage/<volume>/...
            for (int i = 0; i + 1 < seg.size(); i++) {
                if ("storage".equals(seg.get(i))) addCand(cand, strong, "/" + joinSeg(seg, i), true);
            }
            // بداية معروفة جوه الذاكرة الداخلية
            for (int i = 0; i + 1 < seg.size(); i++) {
                for (int k = 0; k < anchors.length; k++) {
                    if (!anchors[k].equals(seg.get(i))) continue;
                    boolean s = i == 0 || (i == 1 && knownRoot) || "Android".equals(anchors[k])
                            || anchors[k].startsWith("WhatsApp");
                    String rel = joinSeg(seg, i);
                    addCand(cand, strong, "/storage/emulated/0/" + rel, s);
                    if ("Downloads".equals(anchors[k]))
                        addCand(cand, strong, "/storage/emulated/0/Download" + rel.substring("Downloads".length()), s);
                }
            }
            // جذر FileProvider معروف: external_files غالباً هي الذاكرة الداخلية نفسها
            if (knownRoot) addCand(cand, strong, "/storage/emulated/0/" + joinSeg(seg, 1), false);
            // مجلدات التطبيق صاحب العنوان: Android/data|media/<pkg>/files|cache/<الباقي>
            String auth = uri.getAuthority();
            if (auth != null) {
                String pkg = auth;
                String[] suf = {".fileprovider", ".provider", ".fp", ".files"};
                for (int k = 0; k < suf.length; k++)
                    if (pkg.endsWith(suf[k])) pkg = pkg.substring(0, pkg.length() - suf[k].length());
                if (pkg.indexOf('.') > 0 && !pkg.equals(auth)) {
                    String rest = joinSeg(seg, 1);
                    addCand(cand, strong, "/storage/emulated/0/Android/media/" + pkg + "/" + rest, false);
                    addCand(cand, strong, "/storage/emulated/0/Android/data/" + pkg + "/files/" + rest, false);
                    addCand(cand, strong, "/storage/emulated/0/Android/data/" + pkg + "/cache/" + rest, false);
                }
            }
            // جذر FileProvider هو الذاكرة الداخلية نفسها: الأجزاء كلها
            // هي المسار النسبي (فولدر تطبيق تاني في الجذر مثلاً)
            String auth2 = uri.getAuthority();
            if (auth2 != null && auth2.contains("fileprovider")
                    && !auth2.startsWith("com.whatsapp") && seg.size() >= 2
                    && seg.get(seg.size() - 1).indexOf('.') > 0
                    && !"media".equals(seg.get(0)) && !"files".equals(seg.get(0))
                    && !"cache".equals(seg.get(0)) && !"data".equals(seg.get(0))
                    && !"all_ext".equals(seg.get(0)) && !"all-ext".equals(seg.get(0)))
                addCand(cand, strong, "/storage/emulated/0/" + joinSeg(seg, 0), true);
            String firstStrong = null;
            for (int i = 0; i < cand.size(); i++) {
                String p = cand.get(i);
                File f = new File(p);
                boolean isFile = false;
                long len = -1;
                try { isFile = f.isFile(); if (isFile) len = f.length(); }
                catch (Throwable t) { /* النظام مخبّيه */ }
                if (isFile) {
                    // مرشّح قوي قبله مش باين لينا (مكان تطبيق تاني مخفي) بيكسب على
                    // نسخة ظاهرة بعده بنفس الاسم والحجم: الظاهرة دي ممكن تكون النسخة القديمة.
                    if ((size <= 0 || len == size) && firstStrong == null) return p;
                    continue; // موجود بحجم مختلف: نسخة تانية، مش هو
                }
                if (firstStrong == null && strong.get(i).booleanValue()) {
                    String fn = f.getName();
                    if (name == null || name.length() == 0 || normName(fn).equals(normName(name)))
                        firstStrong = p;
                }
            }
            return firstStrong;
        } catch (Throwable t) { /* أجزاء العنوان مش بتقول مكان */ }
        return null;
    }

    /**
     * آخر حل: مكتبة الوسائط بالاسم والحجم، بس لو النتيجة واحدة بس.
     * أكتر من نسخة بنفس الاسم والحجم = مبنخمّنش أنهي الأصلية (غلطها كتابة فوق نسخة تانية)،
     * إلا لو وقت التعديل بيطابق نسخة واحدة بس منهم.
     */
    private String mediaStoreUniquePath(Uri orig, String name, long size) {
        if (name == null || name.length() == 0) return null;
        try {
            String[] proj = Build.VERSION.SDK_INT >= 29
                    ? new String[]{"_data", "relative_path", "_display_name", "volume_name", "date_modified"}
                    : new String[]{"_data", "date_modified"};
            // البحث بالاسم الحرفي بيفشل مع اختلاف الهمزة: ندور
            // بالحجم وبعدين بالامتداد ونطابق بعد التطبيع
            String ext = name.lastIndexOf('.') > 0
                    ? name.substring(name.lastIndexOf('.') + 1) : "";
            String[][] passes = size > 0
                    ? new String[][]{{"_size=?", String.valueOf(size)},
                        {"_display_name LIKE ?", "%." + ext}}
                    : new String[][]{{"_display_name LIKE ?", "%." + ext}};
            Cursor c = null;
            for (String[] pass : passes) {
                if (pass[1].length() <= 2) continue;
                c = getContentResolver().query(
                        MediaStore.Files.getContentUri("external"), proj,
                        pass[0], new String[]{pass[1]}, null);
                if (c != null && c.getCount() > 0) break;
                if (c != null) { c.close(); c = null; }
            }
            if (c == null) return null;
            ArrayList<String> paths = new ArrayList<String>();
            ArrayList<String> modPaths = new ArrayList<String>();
            long mod = -2;
            try {
                int rows = 0;
                while (c.moveToNext() && rows++ < 5000) {
                    String p = pathFromCursor(c);
                    if (p != null && !normName(new File(p).getName())
                            .equals(normName(name))) continue;
                    if (p == null || paths.contains(p)) continue;
                    paths.add(p);
                    int mi = c.getColumnIndex("date_modified");
                    if (mi >= 0 && !c.isNull(mi)) {
                        if (mod == -2) mod = modifiedOf(orig);
                        if (mod > 0 && Math.abs(mod / 1000L - c.getLong(mi)) <= 2
                                && !modPaths.contains(p))
                            modPaths.add(p);
                    }
                }
            } finally { c.close(); }
            if (paths.size() == 1) return paths.get(0);
            if (modPaths.size() == 1) return modPaths.get(0);
        } catch (Throwable t) { /* المكتبة مش باينة لينا */ }
        return null;
    }

    /**
     * المسار الحقيقي للملف لو قدرنا نعرفه بيقين، بالأولوية:
     * معرّف مستند مفكوك حسب مزوّده، مسار المزوّد نفسه (_data/relative_path)،
     * رقم MediaStore/تنزيلات، أجزاء عنوان FileProvider، وأخيراً مكتبة الوسائط
     * بشرط نتيجة واحدة. بيفتح الكتابة المباشرة ومكان الملف في المختار.
     */
    private String realPathOf(Uri uri) {
        try {
            if (uri == null) return null;
            if ("file".equals(uri.getScheme())) return normPath(uri.getPath());
            String p = docIdPath(uri);
            if (p != null) return p;
            p = queryUriPath(uri);
            if (p != null && p.startsWith("/")) return p;
            String auth = uri.getAuthority();
            String last = uri.getLastPathSegment();
            if (last != null && last.matches("[0-9]+")) {
                if ("media".equals(auth)) {
                    p = mediaPathById(MediaStore.Files.getContentUri("external"), last);
                    if (p == null) p = mediaPathById(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, last);
                    if (p != null) return p;
                } else if ("downloads".equals(auth)) {
                    p = downloadsPathById(last);
                    if (p != null) return p;
                }
            }
            String name = displayName(uri);
            long size = sizeOf(uri);
            p = pathFromSegments(uri, name, size);
            if (p != null) return p;
            return mediaStoreUniquePath(uri, name, size);
        } catch (Throwable t) { /* مفيش مسار معروف بيقين */ }
        return null;
    }

    /** فولدر الملف كعنوان مستند externalstorage صحيح (primary:/<volume>: + الفولدر). */
    private Uri externalFolderUri(String path) {
        if (Build.VERSION.SDK_INT < 19 || path == null) return null;
        String parent = new File(normPath(path)).getParent();
        if (parent == null) return null;
        String ext = "com.android.externalstorage.documents";
        if ("/storage/emulated/0".equals(parent))
            return android.provider.DocumentsContract.buildDocumentUri(ext, "primary:");
        if (parent.startsWith("/storage/emulated/0/"))
            return android.provider.DocumentsContract.buildDocumentUri(ext,
                    "primary:" + parent.substring("/storage/emulated/0/".length()));
        if (parent.startsWith("/storage/")) {
            String rest = parent.substring("/storage/".length());
            int slash = rest.indexOf('/');
            String vol = slash >= 0 ? rest.substring(0, slash) : rest;
            if (isVolumeId(vol)) {
                String rel = slash >= 0 ? rest.substring(slash + 1) : "";
                return android.provider.DocumentsContract.buildDocumentUri(ext, vol + ":" + rel);
            }
        }
        return null;
    }

    /**
     * مكان الملف الأصلي عشان المختار يفتح على فولدره على طول:
     * الأولوية للمسار الحقيقي وتحويله لفولدر externalstorage. مبنبنيش فولدر من
     * معرّف مزوّد تاني أبداً (msf: وimage: وraw: مش فولدرات وبيفتحوا مكان غلط).
     * الاحتياطي: معرّف externalstorage نفسه، أو فولدر Download لملفات مزوّد التنزيلات.
     */

    // إذن الوصول لكل الملفات: من غيره بحث مكتبة الوسائط عن ملف جاي من
    // تطبيق تاني بيرجع فاضي، فمكان الأصلي ما بيتعرفش والمختار بيفتح
    // «الأحدث» والملف مش بينهم. بالإذن ده مرة واحدة بنلاقيه ونكتب مباشر.
    private boolean allFilesGranted() {
        try {
            if (Build.VERSION.SDK_INT >= 30)
                return android.os.Environment.isExternalStorageManager();
            if (Build.VERSION.SDK_INT >= 23)
                return checkSelfPermission(
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
            return true;
        } catch (Throwable t) { return false; }
    }

    private boolean requestAllFilesAccess() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                Intent i = new Intent(android.provider.Settings
                    .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return true;
            }
            if (Build.VERSION.SDK_INT >= 23) {
                requestPermissions(new String[]{
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 4109);
                return true;
            }
        } catch (Throwable t) {
            try {
                startActivity(new Intent(android.provider.Settings
                    .ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return true;
            } catch (Throwable t2) { /* مفيش صفحة إذن */ }
        }
        return false;
    }

    private final java.util.HashMap<String, String> foundPathCache =
            new java.util.HashMap<String, String>();

    // بحث في التخزين نفسه بالاسم (بعد التطبيع) والحجم لما العنوان
    // جاي من تطبيق تاني ومفيهوش مسار. نسخة واحدة أو محسومة بوقت
    // التعديل، غير كده null.
    private String findFileOnStorage(Uri uri, String nameFallback) {
        if (!allFilesGranted() || uri == null) return null;
        String meta = displayName(uri);
        long size = sizeOf(uri);
        java.util.HashSet<String> wanted = new java.util.HashSet<String>();
        if (meta != null && meta.length() > 0) wanted.add(normName(meta));
        if (nameFallback != null && nameFallback.length() > 0)
            wanted.add(normName(nameFallback));
        if (wanted.isEmpty()) return null;
        String key = uri.toString() + "|" + wanted + "|" + size;
        String cached = foundPathCache.get(key);
        if (cached != null && new File(cached).isFile()) return cached;
        java.util.ArrayList<File> matches = new java.util.ArrayList<File>();
        java.util.ArrayDeque<Object[]> queue =
            new java.util.ArrayDeque<Object[]>();
        queue.add(new Object[]{new File("/storage/emulated/0/A2R@POS"), 0});
        queue.add(new Object[]{new File("/storage/emulated/0"), 0});
        int visited = 0;
        while (!queue.isEmpty() && visited < 40000 && matches.size() <= 8) {
            Object[] cur = queue.poll();
            File dir = (File) cur[0];
            int depth = (Integer) cur[1];
            File[] kids = null;
            try { kids = dir.listFiles(); } catch (Throwable t) { }
            if (kids == null) continue;
            java.util.Arrays.sort(kids, new java.util.Comparator<File>() {
                @Override public int compare(File a, File b) {
                    int ra = rank(a), rb = rank(b);
                    return ra != rb ? ra - rb
                        : a.getName().compareTo(b.getName());
                }
                private int rank(File f) {
                    String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                    return "android".equals(n) ? 2 : n.startsWith(".") ? 1 : 0;
                }
            });
            for (int i = 0; i < kids.length; i++) {
                visited++;
                if (visited >= 40000) break;
                File f = kids[i];
                if (f.isDirectory()) {
                    String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                    if (depth < 7 && !".thumbnails".equals(n)
                            && !"cache".equals(n) && !".trash".equals(n)
                            && !"obb".equals(n))
                        queue.add(new Object[]{f, depth + 1});
                } else if (f.isFile() && wanted.contains(normName(f.getName()))
                        && (size <= 0 || f.length() == size)) {
                    boolean dup = false;
                    for (int j = 0; j < matches.size(); j++)
                        if (matches.get(j).getAbsolutePath()
                                .equalsIgnoreCase(f.getAbsolutePath())) dup = true;
                    if (!dup) matches.add(f);
                    if (matches.size() > 8) break;
                }
            }
        }
        File hit = null;
        if (matches.size() == 1) hit = matches.get(0);
        else if (matches.size() > 1) {
            String auth = uri.getAuthority();
            if (auth != null && auth.contains("pos_fileprovider")) {
                File posHit = null; int posCount = 0;
                for (int i = 0; i < matches.size(); i++)
                    if (matches.get(i).getAbsolutePath().contains("/A2R@POS/")) {
                        posHit = matches.get(i); posCount++;
                    }
                if (posCount == 1) hit = posHit;
            }
            long mod = modifiedOf(uri);
            File near = null;
            int nearCount = 0;
            if (mod > 0) {
                for (int i = 0; i < matches.size(); i++) {
                    if (Math.abs(matches.get(i).lastModified() - mod) <= 2000) {
                        near = matches.get(i);
                        nearCount++;
                    }
                }
            }
            if (hit == null && nearCount == 1) hit = near;
        }
        if (hit != null) foundPathCache.put(key, hit.getAbsolutePath());
        return hit == null ? null : hit.getAbsolutePath();
    }

    private Uri initialUriFor(Uri orig) { return initialUriFor(orig, ""); }
    private Uri initialUriFor(Uri orig, String origName) {
        if (Build.VERSION.SDK_INT < 19 || orig == null) return null;
        try {
            Uri u = externalFolderUri(realPathOf(orig));
            if (u != null) return u;
            String nm = origName != null && origName.length() > 0
                    ? origName : displayName(orig);
            String mp = mediaStoreUniquePath(orig, nm, sizeOf(orig));
            if (mp != null) {
                u = externalFolderUri(mp);
                if (u != null) return u;
            }
            String found = findFileOnStorage(orig, nm);
            if (found != null) {
                u = externalFolderUri(found);
                if (u != null) return u;
            }
            if ("com.android.externalstorage.documents".equals(orig.getAuthority())
                    && android.provider.DocumentsContract.isDocumentUri(this, orig)) {
                String docId = android.provider.DocumentsContract.getDocumentId(orig);
                int colon = docId == null ? -1 : docId.indexOf(':');
                if (colon > 0) {
                    String type = docId.substring(0, colon);
                    String rest = docId.substring(colon + 1);
                    if ("primary".equals(type) || "home".equals(type) || isVolumeId(type)) {
                        String parent = rest.indexOf('/') >= 0
                                ? rest.substring(0, rest.lastIndexOf('/')) : "";
                        return android.provider.DocumentsContract.buildDocumentUri(
                                "com.android.externalstorage.documents", type + ":" + parent);
                    }
                }
            }
            // آخر حل لملفات مزوّد التنزيلات (msf:/رقم) لو المسار الدقيق مش باين لينا:
            // مكانها فولدر Download أو فولدر جواه، فبنفتح على Download نفسه بدل آخر مكان.
            if ("com.android.providers.downloads.documents".equals(orig.getAuthority()))
                return android.provider.DocumentsContract.buildDocumentUri(
                        "com.android.externalstorage.documents", "primary:Download");
        } catch (Throwable t) { /* المختار يفتح عادي */ }
        return null;
    }

    /** اختيار نفس الملف الأصلي مرة واحدة من مختار النظام بإذن كتابة ثابت:
        ده الحل لما الملف جاي من تطبيق تاني (POS2/واتساب) للقراية بس. بعد الاختيار
        بنكتب فوقه في مكانه، والـURI الجديد بيرجع للصفحة تحفظه للأصل فالحفظ الجاي مباشر. */
    private void pickSameFile(final JSONObject a, final String json) {
        if (Build.VERSION.SDK_INT < 19) { saveDone(a, false, "nopick", null, null, null); return; }
        ui.post(new Runnable() {
            @Override
            public void run() {
                try {
                    String mime = a.optString("mime", "");
                    if (mime.length() == 0)
                        mime = "receipt".equals(a.optString("kind", "")) ? "application/pdf" : "image/*";
                    // نوع صورة غير قياسي (heic/jpg) ممكن يخفي الملف من المختار: نعمّمه
                    if (mime.startsWith("image/") && !"image/jpeg".equals(mime) && !"image/png".equals(mime)
                            && !"image/webp".equals(mime) && !"image/gif".equals(mime) && !"image/bmp".equals(mime))
                        mime = "image/*";
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType(mime);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    // نفتح المختار على فولدر الملف الأصلي على طول (أندرويد 8+)
                    if (Build.VERSION.SDK_INT >= 26) {
                        try {
                            String ou = a.optString("uri", "");
                            if (ou.length() > 0) {
                                Uri init = initialUriFor(Uri.parse(ou), a.optString("origName", ""));
                                if (init != null)
                                    i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, init);
                            }
                        } catch (Throwable t) { /* المختار يفتح عادي */ }
                    }
                    saveState = json;
                    startActivityForResult(i, REQ_SAVE_PICK);
                } catch (Throwable t) {
                    saveState = null;
                    saveDone(a, false, "nopick", null, null, null);
                }
            }
        });
    }

    private void savePickResult(int res, Intent data) {
        final String json = saveState;
        saveState = null;
        JSONObject a = null;
        try { a = json == null ? null : new JSONObject(json); } catch (Exception e) { /* ignore */ }
        Uri u = (res == RESULT_OK && data != null) ? data.getData() : null;
        if (a == null || u == null) { saveDone(a, false, "pickcancel", null, null, null); return; }
        if (!samePickedFile(a, u)) {
            try { a.put("_picked", displayName(u)); } catch (Exception e) { /* ignore */ }
            saveDone(a, false, "wrongfile", null, null, null);
            return;
        }
        // إذن ثابت قراية وكتابة على نفس الملف: الحفظ الجاي مباشر من غير اختيار تاني.
        // لو النظام مادّاش إذن ثابت، الكتابة دلوقتي تتم والصفحة تقول كده بصراحة.
        boolean persisted = false;
        if (Build.VERSION.SDK_INT >= 19
                && (data.getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) {
            int take = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if (take != 0) {
                try { getContentResolver().takePersistableUriPermission(u, take); persisted = true; }
                catch (Throwable t) { /* الكتابة دلوقتي لسه شغالة بالإذن المؤقت */ }
            }
        }
        writeEdited(a, u, persisted ? "samepick" : "samepicknp");
    }

    private void saveNewResult(int res, Intent data) {
        final String json = saveState;
        saveState = null;
        JSONObject a = null;
        try { a = json == null ? null : new JSONObject(json); } catch (Exception e) { /* ignore */ }
        Uri u = (res == RESULT_OK && data != null) ? data.getData() : null;
        if (u == null || a == null) { saveDone(a, false, "cancel", null, null, null); return; }
        // الملف الجديد صلاحيته ثابتة: التعديل الجاي يقدر يكتب عليه لو اختار «نفس الملف»
        if (Build.VERSION.SDK_INT >= 19) {
            try {
                getContentResolver().takePersistableUriPermission(u,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Throwable t) { /* ignore */ }
        }
        writeEdited(a, u, "new");
    }
    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleOpenIntent(i);
    }
    private class Bridge {
        /** زرار الفولدر: مختار نظام بكل برامج المتصفحات والصور والملفات (صورة أو PDF، أكتر من ملف). */
        @JavascriptInterface
        public void openFile() {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                        i.setType("*/*");
                        if (Build.VERSION.SDK_INT >= 19) {
                            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf"});
                        }
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                        if (Build.VERSION.SDK_INT >= 18) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                        // اختيار التطبيقات دايمًا: كل متصفحات الملفات والصور،
                        // مش مختار مستندات النظام اللي اختياراته قليلة
                        startActivityForResult(Intent.createChooser(i, "افتح ملف"), REQ_FILE);
                    } catch (Throwable e) {
                        Toast.makeText(MainActivity.this, "تعذر فتح مختار الملفات", Toast.LENGTH_LONG).show();
                        JSONObject o = new JSONObject();
                        try { o.put("ok", false); o.put("err", "cancel"); } catch (Exception x) { /* ignore */ }
                        call("onOpenFiles", o);
                    }
                }
            });
        }

        @JavascriptInterface
        public boolean allFilesAccess() { return allFilesGranted(); }

        @JavascriptInterface
        public boolean requestAllFiles() {
            final boolean[] out = new boolean[]{false};
            ui.post(new Runnable() {
                @Override public void run() {
                    out[0] = requestAllFilesAccess();
                }
            });
            return true;
        }

        /** حفظ الملف المعدّل: «نفس الملف» فوق الأصلي بنفس الـURI، أو «جديد» بمختار النظام. */
        @JavascriptInterface
        public void saveEdited(final String json) {
            final JSONObject a;
            try { a = new JSONObject(json); } catch (Exception e) { saveDone(null, false, "json", null, null, null); return; }
            if ("samepick".equals(a.optString("mode", ""))) {
                // الأصلي جاي للقراية بس: المستخدم يختار نفس الملف مرة واحدة بإذن كتابة ثابت
                pickSameFile(a, json);
                return;
            }
            if ("same".equals(a.optString("mode", ""))) {
                String uri = a.optString("uri", "");
                if (uri.length() == 0) { saveDone(a, false, "nowrite", null, null, null); return; }
                writeEdited(a, Uri.parse(uri), "same");
                return;
            }
            ui.post(new Runnable() {
                @Override
                public void run() {
                    String mime = a.optString("mime", "");
                    if (mime.length() == 0) mime = "receipt".equals(a.optString("kind", "")) ? "application/pdf" : "image/jpeg";
                    String title = a.optString("title", "");
                    if (title.length() == 0) title = "receipt".equals(a.optString("kind", "")) ? "receipts.pdf" : "batch.jpg";
                    if (Build.VERSION.SDK_INT >= 19) {
                        try {
                            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                            i.addCategory(Intent.CATEGORY_OPENABLE);
                            i.setType(mime);
                            i.putExtra(Intent.EXTRA_TITLE, title);
                            // الملف الجديد يبدأ من فولدر الأصلي (يقدر يغيّر المكان من المختار)
                            if (Build.VERSION.SDK_INT >= 26) {
                                try {
                                    String ou = a.optString("uri", "");
                                    if (ou.length() > 0) {
                                        Uri init = initialUriFor(Uri.parse(ou), a.optString("origName", ""));
                                        if (init != null)
                                            i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, init);
                                    }
                                } catch (Throwable t) { /* المختار يفتح عادي */ }
                            }
                            if (!getPackageManager().queryIntentActivities(i, 0).isEmpty()) {
                                saveState = json;
                                startActivityForResult(i, REQ_SAVE_NEW);
                                return;
                            }
                        } catch (Throwable t) { /* نكمل بالمشاركة */ }
                    }
                    // أندرويد قديم/مفيش مختار حفظ: مشاركة والمستخدم يختار يحفظ فين بنفسه
                    shareEdited(a, mime, title);
                }
            });
        }

        /** آخر حل للملف الجديد: الناتج بيتبعت بمشاركة والمستخدم يختار مكانه (مفيش مكان صامت). */
        private void shareEdited(final JSONObject a, final String mime, final String title) {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        File tmp = buildEdited(a);
                        File base = getExternalCacheDir();
                        if (base == null) base = getCacheDir();
                        File dir = new File(base, "saveout");
                        dir.mkdirs();
                        final File out = new File(dir, title.replaceAll("[\\/:*?\"<>|]", " ").trim());
                        if (!copyFile(tmp, out)) throw new Exception("copy");
                        tmp.delete();
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    Intent i = new Intent(Intent.ACTION_SEND);
                                    i.setType(mime);
                                    i.putExtra(Intent.EXTRA_STREAM, shareUri(out));
                                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                    startActivity(Intent.createChooser(i, "احفظ الملف الجديد"));
                                    saveDone(a, true, null, "share", "", out.getName());
                                } catch (Throwable t) {
                                    saveDone(a, false, "write", null, null, null);
                                }
                            }
                        });
                    } catch (Throwable t) {
                        saveDone(a, false, "write", null, null, null);
                    }
                }
            });
        }
        /** إضافة إيصال جوه صورة (مكان فاضي/سحب/حجم/تكبير على جنب) أو مسح خانة ٣×٥ منها. */
        @JavascriptInterface
        public void composeEdit(final String json) {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject o = new JSONObject();
                    Bitmap base = null, over = null, out = null;
                    try {
                        JSONObject a = new JSONObject(json);
                        String mode = a.optString("mode", "place");
                        String bf = a.getString("base");
                        if (!safeName(bf)) throw new Exception("name");
                        base = Img.decode(new File(workDir(), bf), 8192, false);
                        if (base == null) throw new Exception("decode");
                        int bw = base.getWidth(), bh = base.getHeight();
                        int colW = Math.round(bw / 3f);
                        boolean expand = a.optBoolean("expand", false);
                        int W = expand ? bw + colW : bw;
                        out = Bitmap.createBitmap(W, bh, Bitmap.Config.ARGB_8888);
                        android.graphics.Canvas c = new android.graphics.Canvas(out);
                        c.drawColor(0xFFFFFFFF);
                        c.drawBitmap(base, expand ? colW : 0, 0, null);
                        if ("draw".equals(mode)) {
                            // كتابة وتوقيع بقلم الإصبع: خطوط بنسب من مقاس الصورة بتتحرق فيها
                            JSONArray sts = a.optJSONArray("strokes");
                            if (sts == null || sts.length() == 0) throw new Exception("strokes");
                            for (int si = 0; si < sts.length(); si++) {
                                JSONObject st2 = sts.optJSONObject(si);
                                if (st2 == null) continue;
                                JSONArray pts = st2.optJSONArray("pts");
                                if (pts == null || pts.length() == 0) continue;
                                android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                                int col = 0xFF111111;
                                try { col = 0xFF000000 | Integer.parseInt(st2.optString("c", "#111111").replace("#", ""), 16); } catch (Exception e2) { /* ignore */ }
                                p.setColor(col);
                                p.setStyle(android.graphics.Paint.Style.STROKE);
                                p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                                p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                                p.setStrokeWidth(Math.max(1f, (float) st2.optDouble("w", 0.006) * bw));
                                if (pts.length() == 1) {
                                    JSONArray q0 = pts.optJSONArray(0);
                                    if (q0 != null) {
                                        p.setStyle(android.graphics.Paint.Style.FILL);
                                        c.drawCircle((float) q0.optDouble(0) * bw, (float) q0.optDouble(1) * bh, p.getStrokeWidth() / 2f, p);
                                    }
                                    continue;
                                }
                                android.graphics.Path path = new android.graphics.Path();
                                for (int pj = 0; pj < pts.length(); pj++) {
                                    JSONArray q = pts.optJSONArray(pj);
                                    if (q == null) continue;
                                    float x = (float) q.optDouble(0) * bw, y = (float) q.optDouble(1) * bh;
                                    if (pj == 0) path.moveTo(x, y); else path.lineTo(x, y);
                                }
                                c.drawPath(path, p);
                            }
                        } else if ("erase".equals(mode)) {
                            android.graphics.Paint p = new android.graphics.Paint();
                            p.setColor(0xFFFFFFFF);
                            int col = a.optInt("col", -1), row = a.optInt("row", -1);
                            if (col < 0 || col > 2 || row < 0 || row > 4) throw new Exception("cell");
                            c.drawRect(Math.round(col * bw / 3f), Math.round(row * bh / 5f),
                                    Math.round((col + 1) * bw / 3f), Math.round((row + 1) * bh / 5f), p);
                        } else {
                            String of = a.getString("over");
                            if (!safeName(of)) throw new Exception("name");
                            over = Img.decode(new File(workDir(), of), 8192, false);
                            if (over == null) throw new Exception("decode");
                            float ow = Math.max(10f, (float) a.optDouble("w", 0.3) * bw);
                            float oh = ow * over.getHeight() / (float) Math.max(1, over.getWidth());
                            float cx = expand ? colW / 2f : (float) a.optDouble("cx", 0.5) * bw;
                            float cy = (float) a.optDouble("cy", 0.5) * bh;
                            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
                            c.drawBitmap(over, null, new android.graphics.RectF(cx - ow / 2f, cy - oh / 2f, cx + ow / 2f, cy + oh / 2f), p);
                        }
                        JSONObject it = saveBitmapItem(out, "", false);
                        o.put("ok", true);
                        o.put("file", it.getString("f"));
                        o.put("thumb", it.getString("t"));
                        o.put("orig", it.optString("o", ""));
                        o.put("w", out.getWidth());
                        o.put("h", out.getHeight());
                    } catch (Throwable t) {
                        try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
                    } finally {
                        if (base != null) base.recycle();
                        if (over != null) over.recycle();
                        if (out != null) out.recycle();
                    }
                    call("onEdited", o);
                }
            });
        }
        @JavascriptInterface
        public void openCamera() {
            clearPhoto();
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        File f = captureFile();
                        if (f.exists()) f.delete();
                        Uri uri;
                        if (Build.VERSION.SDK_INT < 24 && !f.getAbsolutePath().startsWith(getCacheDir().getAbsolutePath())) {
                            uri = Uri.fromFile(f); // كاميرات أندرويد القديم بتفهم file:// بس
                        } else {
                            uri = Files.uriFor(MainActivity.this, f);
                        }
                        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                        i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
                        if (!"file".equals(uri.getScheme())) {
                            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            List<ResolveInfo> ls = getPackageManager().queryIntentActivities(i, 0);
                            for (ResolveInfo ri : ls) {
                                grantUriPermission(ri.activityInfo.packageName, uri,
                                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            }
                            if (Build.VERSION.SDK_INT >= 16) i.setClipData(ClipData.newRawUri("", uri));
                        }
                        startActivityForResult(i, REQ_CAM);
                    } catch (ActivityNotFoundException e) {
                        Toast.makeText(MainActivity.this, "مفيش تطبيق كاميرا", Toast.LENGTH_LONG).show();
                        call("onPhotoCancel", null);
                    } catch (Throwable e) {
                        Toast.makeText(MainActivity.this, "تعذر فتح الكاميرا", Toast.LENGTH_LONG).show();
                        call("onPhotoCancel", null);
                    }
                }
            });
        }

        /** مبلغ/آخر٤ من كاش بيانات الإيصالات الجاهز بس — البحث مبيعملش قراية جديدة. */
        @JavascriptInterface
        public String metaText(final String name) {
            try {
                if (!safeName(name)) return "";
                return RcMeta.cachedText(MainActivity.this, new File(workDir(), name));
            } catch (Throwable t) { return ""; }
        }

        @JavascriptInterface
        public void sendText(final String text) {
            ui.post(new Runnable() {
                @Override public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_SEND);
                        i.setType("text/plain");
                        i.putExtra(Intent.EXTRA_TEXT, text == null ? "" : text);
                        startActivity(Intent.createChooser(i, "إرسال"));
                    } catch (Throwable t) { /* ignore */ }
                }
            });
        }

        /** صورة الكاميرا الداخلية (base64) — تتجهز زي صورة كاميرا النظام بالضبط. */
        @JavascriptInterface
        public void saveCapture(final String b64) {
            clearPhoto();
            photoBusy = true;
            worker.execute(new Runnable() {
                @Override public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        byte[] data = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
                        File src = captureFile();
                        java.io.FileOutputStream fos = new java.io.FileOutputStream(src);
                        fos.write(data); fos.close();
                        int[] wh = Img.prepare(src, photoFile(), smallFile(), maxSide(), SMALL_SIDE);
                        if (wh == null) throw new Exception("decode");
                        o.put("ok", true); o.put("left", 0);
                        o.put("w", wh[0]); o.put("h", wh[1]); o.put("sw", wh[2]); o.put("sh", wh[3]);
                        o.put("t", System.currentTimeMillis());
                        callPhoto(o);
                    } catch (Throwable t) {
                        try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
                        photoBusy = false;
                        call("onPhotoFail", o);
                    }
                }
            });
        }

        @JavascriptInterface
        public void openGallery() { gallery(false); }

        /** المعرض مع اختيار أكتر من صورة (أندرويد 4.3+؛ الأقدم بيختار صورة واحدة). */
        @JavascriptInterface
        public void openGalleryMulti() { gallery(true); }

        private void gallery(final boolean multi) {
            clearPhoto();
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                        i.setType("image/*");
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        if (multi && Build.VERSION.SDK_INT >= 18) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                        if (getPackageManager().queryIntentActivities(i, 0).isEmpty()) {
                            // موبايلات قديمة من غير منتقي ملفات: المعرض مباشرة
                            i = new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
                            i.setType("image/*");
                        }
                        startActivityForResult(Intent.createChooser(i, "اختار صورة"), REQ_GAL);
                    } catch (Throwable e) {
                        Toast.makeText(MainActivity.this, "تعذر فتح المعرض", Toast.LENGTH_LONG).show();
                        call("onPhotoCancel", null);
                    }
                }
            });
        }

        /** عدد صور المعرض اللي لسه مستنية. */
        @JavascriptInterface
        public int queueCount() { return queued().length; }

        /** جهّز الصورة الجاية من الطابور (النتيجة بتيجي في onPhoto). */
        @JavascriptInterface
        public void queueNext() {
            if (photoBusy) return; // النتيجة الأصلية لسه بتتجهز وهتوصل لوحدها
            photoBusy = true;
            worker.execute(new Runnable() {
                @Override
                public void run() { nextQueued(); }
            });
        }

        /** الصفحة استلمت الصورة فعلاً: امسح النسخة المحفوظة للتسليم التاني. */
        @JavascriptInterface
        public void ackPhoto(long t) {
            try {
                String last = getSharedPreferences("photo", MODE_PRIVATE).getString("last", null);
                if (last == null) return;
                if (t == 0 || new JSONObject(last).optLong("t", 0) == t) clearPhoto();
            } catch (Throwable e) { clearPhoto(); }
        }

        @JavascriptInterface
        public boolean photoReady() {
            try { return getSharedPreferences("photo", MODE_PRIVATE).getString("last", null) != null; }
            catch (Throwable e) { return false; }
        }

        /** سلّم آخر صورة جاهزة تاني لو onPhoto الأولى ضاعت. */
        @JavascriptInterface
        public void redeliverPhoto() {
            try {
                String last = getSharedPreferences("photo", MODE_PRIVATE).getString("last", null);
                if (last != null) call("onPhoto", new JSONObject(last));
            } catch (Throwable e) { clearPhoto(); }
        }

        @JavascriptInterface
        public void queueClear() {
            worker.execute(new Runnable() {
                @Override
                public void run() { for (File f : queued()) f.delete(); }
            });
        }

        /** قص + منظور + فلتر. preview=true: نسخة صغيرة للمعاينة بس. */
        @JavascriptInterface
        public void process(final String json) {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject o = new JSONObject();
                    Bitmap src = null, out = null;
                    try {
                        JSONObject a = new JSONObject(json);
                        boolean prev = a.optBoolean("preview", true);
                        String filter = a.optString("filter", "adaptive");
                        int rot = a.optInt("rot", 0);
                        float angle = (float) a.optDouble("angle", 0);
                        if (angle != angle || angle < -45 || angle > 45) angle = 0;
                        String reSrc = a.optString("src", "");
                        float[] q = quadOf(a.getJSONArray("quad"));
                        int ms = maxSide();
                        int maxSide = prev ? 900 : ms;
                        src = Img.decode(prev ? smallFile() : photoFile(), prev ? SMALL_SIDE : ms, false);
                        if (reSrc.length() > 0 && !safeName(reSrc)) throw new Exception("name");
                        if (src == null) throw new Exception("decode");
                        try {
                            out = Img.warp(src, q, maxSide, angle);
                        } catch (OutOfMemoryError e) {
                            src.recycle(); src = null; System.gc();
                            src = Img.decode(photoFile(), ms / 2, false);
                            out = Img.warp(src, q, ms / 2, angle);
                        }
                        src.recycle(); src = null;
                        out = Img.rot90(out, rot);
                        String used = Img.enhance(out, filter, a.optDouble("c", 0), a.optDouble("b", 0), a.optDouble("s", 0));
                        o.put("used", used);
                        if (a.optBoolean("trim", false) && Flt.isClean(used)) out = Img.trim(out);
                        File f;
                        if (prev) {
                            f = new File(getCacheDir(), "prev_" + System.currentTimeMillis() + ".jpg");
                            if (!Img.saveJpeg(out, f, 85)) throw new Exception("save");
                            File old = previewFile;
                            previewFile = f;
                            if (old != null && !old.equals(f)) old.delete();
                        } else {
                            String kind = a.optString("kind", "img").replaceAll("[^a-z]", "");
                            String name = kind + "_" + System.currentTimeMillis() + ".jpg";
                            f = new File(workDir(), name);
                            if (!Img.saveJpeg(out, f, jpegQ())) throw new Exception("save");
                            // صورة مصغرة للقوائم
                            float k = Math.min(1f, 260f / Math.max(out.getWidth(), out.getHeight()));
                            Bitmap t = Bitmap.createScaledBitmap(out, Math.max(1, Math.round(out.getWidth() * k)),
                                    Math.max(1, Math.round(out.getHeight() * k)), true);
                            Img.saveJpeg(t, new File(workDir(), name.replace(".jpg", "_t.jpg")), 75);
                            if (t != out) t.recycle();
                            o.put("file", name);
                            o.put("thumb", name.replace(".jpg", "_t.jpg"));
                            // v6: الأصل (قبل القص والفلتر) بيتحفظ جنب الإيصال عشان يتعدّل بعدين — حتى بعد الإرسال
                            if (a.optBoolean("keep", false)) {
                                File orig = new File(workDir(), name.replace(".jpg", "_o.jpg"));
                                if (reSrc.length() > 0 && new File(workDir(), reSrc).exists()) copyFile(new File(workDir(), reSrc), orig);
                                else copyFile(photoFile(), orig);
                                if (orig.exists() && orig.length() > 0) o.put("orig", orig.getName());
                            }
                        }
                        o.put("ok", true);
                        o.put("preview", prev);
                        o.put("w", out.getWidth());
                        o.put("h", out.getHeight());
                        o.put("t", System.currentTimeMillis());
                    } catch (Throwable t) {
                        try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
                    } finally {
                        if (src != null) src.recycle();
                        if (out != null) out.recycle();
                    }
                    call("onProcessed", o);
                }
            });
        }

        @JavascriptInterface
        public String tagAspect(String name, String unit, String date) {
            try { return String.valueOf(Img.tagAspect(name, unit, date, true)); } catch (Throwable t) { return "0.2"; }
        }

        /** v7: نسبة عرض الكتابة لعرض ورقة الباتش (حد التكبير بـ+). */
        @JavascriptInterface
        public String tagContent(String name, String unit, String date) {
            try { return String.valueOf(Img.tagContent(name, unit, date)); } catch (Throwable t) { return "1"; }
        }

        @JavascriptInterface
        public void composeBatch(final String json) {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        JSONObject a = new JSONObject(json);
                        String file = a.getString("file");
                        if (!safeName(file)) throw new Exception("name");
                        String outName = a.getString("outName").replaceAll("[\\\\/:*?\"<>|]", " ").trim();
                        File dir = new File(saveDir("Patches"), "batch/" + System.currentTimeMillis());
                        dir.mkdirs();
                        File out = new File(dir, outName);
                        boolean ok = Img.composeBatch(new File(workDir(), file), out,
                                (float) a.getDouble("cx"), (float) a.getDouble("cy"), (float) a.getDouble("s"),
                                a.optBoolean("on", true), a.getString("name"), a.getString("unit"), a.getString("date"), paOf(a));
                        if (!ok) throw new Exception("compose");
                        scan(out);
                        o.put("ok", true);
                        o.put("path", out.getAbsolutePath());
                        // صورة السيستم (اختيارية): نسخة جنب الباتش بنفس الفولدر علشان تتبعت معاه
                        String sys = a.optString("sys", "");
                        if (sys.length() > 0) {
                            // صورة السيستم مفيهاش ورقة بيانات: شريط التوقيع الأبيض تحتها.
                            // لو مش موجودة أو التركيب فشل بيطلع خطأ واضح — الباتش ميتبعتش
                            // ناقص (من غير السيستم أو من غير التوقيع) بصمت.
                            if (!safeName(sys)) throw new Exception("sys name");
                            File sf = new File(workDir(), sys);
                            String sn = a.optString("sysName", "system.jpg").replaceAll("[\\\\/:*?\"<>|]", " ").trim();
                            File so = new File(dir, sn.length() > 0 ? sn : "system.jpg");
                            if (!sf.exists() || !Img.addSignatureStrip(sf, so, 95)) throw new Exception("system signature");
                            scan(so);
                            o.put("sysPath", so.getAbsolutePath());
                        }
                    } catch (Throwable t) {
                        try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
                    }
                    call("onComposed", o);
                }
            });
        }

        /** v7.6: مكان الباتشات في الصورة المجمعة (للقص وقت الإرسال) — null لو مش موجود. */
        private int[] paOf(JSONObject a) {
            try {
                JSONArray x = a.optJSONArray("pa");
                if (x == null || x.length() < 3) return null;
                return new int[]{x.getInt(0), x.getInt(1), x.getInt(2)};
            } catch (Exception e) {
                return null;
            }
        }

        /** v7.5 «ضيف باتش»: يحط صور الباتشات جنب بعض في صورة واحدة. النتيجة في onMerged. */
        @JavascriptInterface
        public void mergeBatch(final String json) {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        JSONObject a = new JSONObject(json);
                        JSONArray fs = a.getJSONArray("files");
                        File[] imgs = new File[fs.length()];
                        for (int i = 0; i < imgs.length; i++) {
                            String nm = fs.getString(i);
                            if (!safeName(nm)) throw new Exception("name");
                            imgs[i] = new File(workDir(), nm);
                            if (!imgs[i].exists()) throw new Exception("missing " + (i + 1));
                        }
                        String name = "batchm_" + System.currentTimeMillis() + ".jpg";
                        File out = new File(workDir(), name), th = new File(workDir(), name.replace(".jpg", "_t.jpg"));
                        // الذاكرة: الصورة المجمعة متعديش ~40% من ذاكرة التطبيق (الموبايلات الضعيفة) ولا 16.7 ميجا بكسل
                        double mem = Runtime.getRuntime().maxMemory() * 0.4 / 4.0;
                        double maxPix = Math.min(16777216.0, mem);
                        // أقصى ضلع: الخفيفة 1600 زي باقي الصور، العادية 4096 (3 باتشات جنب بعض من غير ما الكتابة تصغر قوي)
                        double side = light() ? LIGHT_SIDE : 4096;
                        int[] wh = Img.mergeBatch(imgs, out, th, a.optDouble("band", 0), a.optBoolean("top", false), maxPix, side, jpegQ());
                        if (wh == null) throw new Exception("merge");
                        o.put("ok", true);
                        o.put("file", name);
                        o.put("thumb", th.getName());
                        o.put("w", wh[0]);
                        o.put("h", wh[1]);
                        if (wh.length >= 5) { JSONArray pa = new JSONArray(); pa.put(wh[2]); pa.put(wh[3]); pa.put(wh[4]); o.put("pa", pa); }
                        o.put("seq", a.optInt("seq", 0));
                    } catch (Throwable t) {
                        try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
                    }
                    call("onMerged", o);
                }
            });
        }

        @JavascriptInterface
        public void buildPdf(final String json) {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        JSONObject a = new JSONObject(json);
                        JSONArray fs = a.getJSONArray("files");
                        File[] imgs = new File[fs.length()];
                        for (int i = 0; i < imgs.length; i++) {
                            String n = fs.getString(i);
                            if (!safeName(n)) throw new Exception("name");
                            imgs[i] = new File(workDir(), n);
                            if (!imgs[i].exists()) throw new Exception("missing " + (i + 1));
                        }
                        boolean[] nt = new boolean[imgs.length];
                        JSONArray nta = a.optJSONArray("nt");
                        if (nta != null) for (int i = 0; i < imgs.length && i < nta.length(); i++) nt[i] = nta.optInt(i, 0) != 0;
                        String outName = a.getString("outName").replaceAll("[\\\\/:*?\"<>|]", " ").trim();
                        File dir = new File(saveDir("Receipts"), "pdfs/" + System.currentTimeMillis());
                        dir.mkdirs();
                        File out = new File(dir, outName);
                        if (!Pdf.build(imgs, out, a.getString("name"), a.getString("unit"), a.getString("date"), nt, RcMeta.keywordsFor(MainActivity.this, imgs)))
                            throw new Exception("pdf");
                        scan(out);
                        o.put("ok", true);
                        o.put("path", out.getAbsolutePath());
                        o.put("size", out.length());
                    } catch (Throwable t) {
                        try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
                    }
                    call("onPdf", o);
                }
            });
        }

        /** قراية أولية وفحص جودة في الخلفية بعد التصوير — مش بيوقف الموظف. */
        @JavascriptInterface
        public void rcMetaWarm(final String json) {
            try {
                JSONArray fs = new JSONArray(json);
                File[] files = new File[fs.length()];
                for (int i = 0; i < fs.length(); i++) {
                    String n = fs.getString(i);
                    if (!safeName(n)) return;
                    files[i] = new File(workDir(), n);
                }
                RcMeta.warm(MainActivity.this, files);
            } catch (Throwable t) { /* ignore */ }
        }

        /** «مشاركة صور»: صفحة الملف الجاهز زي ما هي بالظبط، والصفحة الجديدة بس هي اللي تاخد الورقة. */
        @JavascriptInterface
        public void composeReceipts(final String json) {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        JSONObject a = new JSONObject(json);
                        JSONArray fs = a.getJSONArray("files");
                        JSONArray nta = a.optJSONArray("nt");
                        String base = a.optString("base", "receipts").replaceAll("[\\\\/:*?\"<>|]", " ").trim();
                        if (base.length() == 0) base = "receipts";
                        File dir = new File(saveDir("Receipts"), "imgs/" + System.currentTimeMillis());
                        dir.mkdirs();
                        JSONArray paths = new JSONArray();
                        for (int i = 0; i < fs.length(); i++) {
                            String n = fs.getString(i);
                            if (!safeName(n)) throw new Exception("name");
                            File src = new File(workDir(), n);
                            if (!src.exists()) throw new Exception("missing " + (i + 1));
                            File out = new File(dir, base + "_" + (i + 1) + ".jpg");
                            boolean noTag = nta != null && i < nta.length() && nta.optInt(i, 0) != 0;
                            // من غير ورقة بيانات (صفحة جاهزة): شريط التوقيع تحت الصورة، ولو فشل بيطلع خطأ
                            boolean ok = noTag ? Img.addSignatureStrip(src, out, jpegQ())
                                    : Img.receiptPage(src, out, a.getString("name"), a.getString("unit"),
                                            a.getString("date"), (i + 1) + " / " + fs.length(), jpegQ());
                            if (!ok) throw new Exception("img " + (i + 1));
                            scan(out);
                            paths.put(out.getAbsolutePath());
                        }
                        o.put("ok", true);
                        o.put("paths", paths);
                    } catch (Throwable t) {
                        try { o.put("ok", false); o.put("err", String.valueOf(t)); } catch (Exception e) { /* ignore */ }
                    }
                    call("onReceiptImgs", o);
                }
            });
        }

        @JavascriptInterface
        public void del(String name) {
            if (!safeName(name)) return;
            new File(workDir(), name).delete();
            new File(workDir(), name.replace(".jpg", "_t.jpg")).delete();
            if (!name.endsWith("_o.jpg")) new File(workDir(), name.replace(".jpg", "_o.jpg")).delete();
        }

        /** v6: يفتح صورة محفوظة (الأصل أو الإيصال نفسه) تاني للقص والفلتر — بيرد بـ onPhoto زي الكاميرا. */
        @JavascriptInterface
        public void reopen(final String name) {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject o = new JSONObject();
                    try {
                        if (!safeName(name)) throw new Exception("name");
                        File f = new File(workDir(), name);
                        if (!f.exists() || f.length() == 0) throw new Exception("missing");
                        int[] wh = Img.prepare(f, photoFile(), smallFile(), maxSide(), SMALL_SIDE);
                        if (wh == null) throw new Exception("decode");
                        o.put("ok", true);
                        o.put("left", 0);
                        o.put("w", wh[0]); o.put("h", wh[1]); o.put("sw", wh[2]); o.put("sh", wh[3]);
                        o.put("t", System.currentTimeMillis());
                        o.put("reopen", name);
                        callPhoto(o);
                    } catch (Throwable t) {
                        try { o.put("ok", false); o.put("err", "reopen"); } catch (Exception e) { /* ignore */ }
                        call("onPhotoFail", o);
                    }
                }
            });
        }

        /** v6: لون شريط الحالة وخلفية الصفحة حسب المظهر اللي اختاره الموظف. */
        @JavascriptInterface
        public void setBars(final String bar, final String bg) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (Build.VERSION.SDK_INT >= 21) getWindow().setStatusBarColor(android.graphics.Color.parseColor(bar));
                        web.setBackgroundColor(android.graphics.Color.parseColor(bg));
                    } catch (Throwable t) { /* ignore */ }
                }
            });
        }

        /** v6: المظهر «النظام» — هل الموبايل على الوضع الداكن؟ (أندرويد 10+ بس، الأقدم = فاتح) */
        @JavascriptInterface
        public boolean sysDark() {
            try {
                return (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            } catch (Throwable t) { return false; }
        }

        @JavascriptInterface
        public boolean exists(String name) {
            return safeName(name) && new File(workDir(), name).exists();
        }

        @JavascriptInterface
        public void copyText(final String t) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (Build.VERSION.SDK_INT >= 11) {
                            android.content.ClipboardManager cm =
                                    (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                            cm.setPrimaryClip(ClipData.newPlainText("caption", t));
                        }
                    } catch (Throwable e) {
                        // ignore
                    }
                }
            });
        }

        @JavascriptInterface
        public void send(final String pathsJson, final String caption, final String mime) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        JSONArray arr = new JSONArray(pathsJson);
                        ArrayList<Uri> uris = new ArrayList<Uri>();
                        for (int k = 0; k < arr.length(); k++) uris.add(shareUri(new File(arr.getString(k))));
                        Intent i;
                        if (uris.size() == 1) {
                            i = new Intent(Intent.ACTION_SEND);
                            i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                        } else {
                            i = new Intent(Intent.ACTION_SEND_MULTIPLE);
                            i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                        }
                        i.setType(mime);
                        if (caption != null && caption.length() > 0) i.putExtra(Intent.EXTRA_TEXT, caption);
                        if (Build.VERSION.SDK_INT >= 16) {
                            ClipData cd = ClipData.newRawUri("", uris.get(0));
                            for (int k = 1; k < uris.size(); k++) cd.addItem(new ClipData.Item(uris.get(k)));
                            i.setClipData(cd);
                        }
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(i, "ارسال"));
                    } catch (Throwable e) {
                        Toast.makeText(MainActivity.this, "تعذر الارسال", Toast.LENGTH_LONG).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void toast(final String t) {
            ui.post(new Runnable() {
                @Override
                public void run() { Toast.makeText(MainActivity.this, t, Toast.LENGTH_SHORT).show(); }
            });
        }

        @JavascriptInterface
        public void exit() {
            ui.post(new Runnable() {
                @Override
                public void run() { finish(); }
            });
        }

        @JavascriptInterface
        public int sdk() { return Build.VERSION.SDK_INT; }

        /** قراية عدد المعاملات والإجمالي من صورة الباتش (في الخلفية — مبتعطلش حاجة). النتيجة في onOcr. */
        @JavascriptInterface
        public void ocrBatch(final String json) {
            final String sid, name;
            try {
                JSONObject a = new JSONObject(json);
                sid = a.optString("sid", "");
                name = new File(a.optString("file", "")).getName();
            } catch (Exception e) { return; }
            final File f = new File(workDir(), name);
            Ocr.cancel();
            Ocr.read(getApplicationContext(), f, new Ocr.Done() {
                @Override
                public void done(BatchParser.Result r, String err, long ms) {
                    JSONObject o = new JSONObject();
                    try {
                        o.put("sid", sid);
                        o.put("file", name);
                        o.put("ms", ms);
                        if (r == null) {
                            o.put("ok", false);
                            o.put("err", err == null ? "" : err);
                        } else {
                            o.put("ok", true);
                            if (r.count != null) o.put("count", r.count);
                            if (r.total != null) o.put("total", r.total);
                            o.put("parts", r.parts);
                            o.put("missing", r.missing);
                            o.put("detail", r.detail == null ? "" : r.detail);
                            o.put("hasText", r.hasText);
                            o.put("summary", r.summary);
                            o.put("reprint", r.reprint);
                            o.put("batchClosed", r.batchClosed);
                            if (r.date != null) o.put("date", r.date);
                            // v7.4: أكتر من ورقة في صورة واحدة
                            o.put("slips", r.slips);
                            if (r.batchNo != null) o.put("batchNo", r.batchNo);
                            if (r.tid != null) o.put("tid", r.tid);
                            o.put("dup", r.dup);
                            if (r.dates != null) {
                                JSONArray da = new JSONArray();
                                for (String d : r.dates) da.put(d == null ? JSONObject.NULL : d);
                                o.put("dates", da);
                            }
                            if (r.batchNos != null) {
                                JSONArray bn = new JSONArray();
                                for (String b : r.batchNos) bn.put(b == null ? JSONObject.NULL : b);
                                o.put("batchNos", bn);
                            }
                            if (r.missList != null) {
                                JSONArray ml = new JSONArray();
                                for (Integer m : r.missList) ml.put(m);
                                o.put("missList", ml);
                            }
                        }
                    } catch (Exception e) { /* ignore */ }
                    android.util.Log.i("A2R-OCR", "result " + o);
                    if ("cancelled".equals(err)) return;
                    call("onOcr", o);
                }
            });
        }

        @JavascriptInterface public void ocrText(final String json){
        final String sid,name;final int idx,quiet;
        try{JSONObject a=new JSONObject(json);sid=a.optString("sid","");name=new File(a.optString("file","")).getName();idx=a.optInt("i",0);quiet=a.optInt("quiet",0);}catch(Exception e){return;}
        final File f=new File(workDir(),name);
        new Thread(new Runnable(){@Override public void run(){
        StringBuilder sb=new StringBuilder();
        try{for(BatchParser.Line l:Ocr.readLinesSync(getApplicationContext(),f))if(l.text!=null&&l.text.trim().length()>0)sb.append(l.text.trim()).append("\n");}catch(Throwable t){}
        JSONObject o=new JSONObject();
        try{o.put("sid",sid);o.put("file",name);o.put("i",idx);o.put("quiet",quiet);o.put("ok",sb.length()>0);o.put("text",sb.toString());}catch(Exception e){}
        call("onOcrText",o);}}).start();}
        
        /** هزة خفيفة لما يكون في تنبيه في ورقة الباتش (من غير صلاحية اهتزاز). */
        @JavascriptInterface
        public void buzz() {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (web != null) web.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS,
                                android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                    } catch (Throwable t) { /* ignore */ }
                }
            });
        }

        /** «دوّر على تحديث» من الإعدادات */
        @JavascriptInterface
        public void checkUpdate() {
            ui.post(new Runnable() {
                @Override
                public void run() { if (upd != null) upd.check(true); }
            });
        }

        /** الصفحة بتناديها لما تكون على الشاشة الرئيسية ويكون في تحديث */
        @JavascriptInterface
        public void updShow() {
            ui.post(new Runnable() {
                @Override
                public void run() { if (upd != null) upd.showBanner(false); }
            });
        }

        /** أزرار شريط التحديث الثابت في الشاشة الرئيسية (زي A2R Contacts) */
        @JavascriptInterface
        public void updBannerGo() {
            ui.post(new Runnable() {
                @Override
                public void run() { if (upd != null) upd.bannerGo(); }
            });
        }

        @JavascriptInterface
        public void updBannerClose() {
            ui.post(new Runnable() {
                @Override
                public void run() { if (upd != null) upd.bannerClose(); }
            });
        }

        @JavascriptInterface
        public void updBannerBrowser() {
            ui.post(new Runnable() {
                @Override
                public void run() { if (upd != null) upd.bannerBrowser(); }
            });
        }

        @JavascriptInterface
        public void updBannerCancel() {
            if (upd != null) upd.bannerCancel();
        }

        // ---------------- v0.47: النسخة الاحتياطية ZIP ----------------
        @JavascriptInterface
        public void backupZip(final String json) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 19) {
                        try {
                            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                            i.addCategory(Intent.CATEGORY_OPENABLE);
                            i.setType("application/zip");
                            i.putExtra(Intent.EXTRA_TITLE, bkName());
                            if (!getPackageManager().queryIntentActivities(i, 0).isEmpty()) {
                                bkState = json;
                                startActivityForResult(i, REQ_BK_SAVE);
                                return;
                            }
                        } catch (Throwable t) { /* نكمل بالطريقة التانية */ }
                        if (Build.VERSION.SDK_INT >= 23) { bkShare(json, null); return; }
                    }
                    bkToDownloads(json);
                }
            });
        }

        @JavascriptInterface
        public void restoreZip() {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = new Intent(Build.VERSION.SDK_INT >= 19 ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        if (!getPackageManager().queryIntentActivities(i, 0).isEmpty()) {
                            startActivityForResult(Intent.createChooser(i, "اختار ملف النسخة الاحتياطية (ZIP)"), REQ_BK_OPEN);
                            return;
                        }
                    } catch (Throwable t) { /* نكمل بالطريقة التانية */ }
                    File f = newestBackup();
                    if (f == null) { restoreDone(false, "nofile", 0, 0); return; }
                    restoreFrom(null, f);
                }
            });
        }

        /** الصفحة بتاخد البيانات اللي اتقرت من الـZIP (مرة واحدة). */
        @JavascriptInterface
        public String restoreTake() {
            String s = restoreState;
            restoreState = null;
            return s == null ? "" : s;
        }

        /** v0.47: الضغطة الطويلة المخفية على «دوّر على تحديث» — أحدث نسخة تجريبية (لأحمد بس). */
        @JavascriptInterface
        public void checkPreUpdate() {
            ui.post(new Runnable() {
                @Override
                public void run() { if (upd != null) upd.checkPre(); }
            });
        }

        @JavascriptInterface
        public boolean isLight() { return light(); }

        @JavascriptInterface
        public void setLight(boolean v) {
            getSharedPreferences("cam", MODE_PRIVATE).edit().putBoolean("light", v).commit();
        }
    }
}
