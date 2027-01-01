package com.a2r.cam;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * تحديث التطبيق من GitHub (آخر Release في نفس الريبو).
 * - بيدوّر بهدوء أول ما التطبيق يفتح (وكل ~6 ساعات وهو مفتوح) — طلب واحد بس.
 * - لو في نسخة أحدث فيها APK: «في تحديث جديد vX — حدّث دلوقتي» (حدّث / بعدين) — مبيقفلش الشغل ومبيثبتش لوحده.
 * - «حدّث»: بينزّل الـAPK بنسبة، وبعدين بيفتح شاشة التثبيت بتاعة أندرويد. لو التنزيل فشل (زي أندرويد 4 وTLS) بيفتح اللينك في المتصفح.
 */
public class Updater {
    static final String OWNER = "a2ra2r";
    static final String REPO = "A2R-CAM";
    static final String API = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest";
    static final String WEB = "https://github.com/" + OWNER + "/" + REPO + "/releases/latest";
    // v0.47: قايمة النسخ (فيها التجريبي) — للضغطة الطويلة المخفية بس. التحديث العادي بيقرا releases/latest (GitHub بيستبعد التجريبي منها)
    static final String API_LIST = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases?per_page=30";
    static final String APK_NAME = "A2R-CAM.apk"; // اسم الملف في الـRelease (من build.yml)
    static final long EVERY = 6L * 60 * 60 * 1000;
    static final String MIME = "application/vnd.android.package-archive";

    private final MainActivity act;
    private final SharedPreferences sp;
    private volatile boolean busy = false;
    private String skipTag = null;          // ✕ = النسخة دي بس متظهرش تاني لحد الفتحة الجاية (في الذاكرة)
    private long lastCheck = 0;
    // آخر نسخة لقيناها
    private String tag = null, apkUrl = null, pageUrl = null;
    private long apkSize = -1;
    // أحدث نسخة تجريبية (منفصلة عن آخر نسخة منشورة علشان «في تحديث جديد» العادي عمره ما يعرض التجريبي)
    private String preTag = null, preUrl = null;
    private long preSize = -1;
    private File pendingInstall = null;    // مستني إذن «تثبيت تطبيقات غير معروفة» (أندرويد 8+)
    private volatile boolean cancelDl = false;
    // شريط التحديث الثابت (زي Contacts): حالة في الذاكرة بس، ✕ للفتحة دي
    private String bTag = null, bUrl = null, bError = null;
    private long bSize = -1, bGot = 0, bTotal = -1;
    private volatile boolean bDownloading = false;
    // نافذة التحديث الواضحة (زي الأول): الشريط اللي فوق ممكن محدش ياخد باله منه،
    // فالتنبيه بيظهر نافذة على الشاشة الرئيسية، والتحميل بيظهر نافذة بالنسبة.
    // خيارات الشريط نفسه (تحديث/تثبيت/استكمال/إلغاء/فتح في المتصفح/✕) زي ما هي من غير تغيير.
    private String dlgTag = null;           // النافذة اتعرضت للنسخة دي في الفتحة دي
    private ProgressDialog dlPd = null;     // نافذة التحميل

    Updater(MainActivity a) {
        act = a;
        sp = a.getSharedPreferences("upd", MainActivity.MODE_PRIVATE);
        cleanOld();
    }

    // ---------------- النسخة ----------------
    String curName() {
        try {
            PackageInfo pi = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    int curCode() {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** الأرقام بس من النسخة: "v0.57" → [0, 57]. */
    static int[] nums(String s) {
        if (s == null) return new int[0];
        String[] p = s.replaceAll("[^0-9]+", " ").trim().split(" ");
        if (p.length == 1 && p[0].length() == 0) return new int[0];
        int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            try { r[i] = Integer.parseInt(p[i]); } catch (Exception e) { r[i] = 0; }
        }
        return r;
    }

    /** مقارنة رقمية جزء بجزء (v0.10 أحدث من v0.9). >0 لو a أحدث من b. */
    static int compare(String a, String b) {
        int[] x = nums(a), y = nums(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int u = i < x.length ? x[i] : 0, v = i < y.length ? y[i] : 0;
            if (u != v) return u < v ? -1 : 1;
        }
        return 0;
    }

    /** النسخة اللي على GitHub أحدث من المتثبتة؟ (versionName = "0.N" والتاج = "v0.N") */
    static boolean newer(String remoteTag, String curName, int curCode) {
        if (remoteTag == null || nums(remoteTag).length == 0) return false;
        if (curName != null && nums(curName).length > 0) return compare(remoteTag, curName) > 0;
        int[] r = nums(remoteTag);
        return r[r.length - 1] > curCode;
    }

    // ---------------- الشبكة ----------------
    private boolean online() {
        try {
            ConnectivityManager cm = (ConnectivityManager) act.getSystemService(MainActivity.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) {
            return true; // مش عارفين — نجرّب
        }
    }

    /** أندرويد 4.1–4.4: TLS 1.2 موجود بس مش شغال تلقائي، وGitHub محتاجه. */
    static class Tls12 extends SSLSocketFactory {
        private final SSLSocketFactory d;
        Tls12(SSLSocketFactory d) { this.d = d; }
        private Socket fix(Socket s) {
            if (s instanceof SSLSocket) {
                try {
                    SSLSocket ss = (SSLSocket) s;
                    java.util.ArrayList<String> want = new java.util.ArrayList<String>();
                    String[] sup = ss.getSupportedProtocols();
                    for (String p : sup) if ("TLSv1.2".equals(p) || "TLSv1.1".equals(p) || "TLSv1".equals(p)) want.add(p);
                    if (!want.isEmpty()) ss.setEnabledProtocols(want.toArray(new String[want.size()]));
                } catch (Throwable t) {
                    // ignore
                }
            }
            return s;
        }
        @Override public String[] getDefaultCipherSuites() { return d.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return d.getSupportedCipherSuites(); }
        @Override public Socket createSocket(Socket s, String h, int p, boolean ac) throws java.io.IOException { return fix(d.createSocket(s, h, p, ac)); }
        @Override public Socket createSocket(String h, int p) throws java.io.IOException { return fix(d.createSocket(h, p)); }
        @Override public Socket createSocket(String h, int p, InetAddress la, int lp) throws java.io.IOException { return fix(d.createSocket(h, p, la, lp)); }
        @Override public Socket createSocket(InetAddress h, int p) throws java.io.IOException { return fix(d.createSocket(h, p)); }
        @Override public Socket createSocket(InetAddress h, int p, InetAddress la, int lp) throws java.io.IOException { return fix(d.createSocket(h, p, la, lp)); }
    }

    private static SSLSocketFactory tlsFactory = null;

    static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (Build.VERSION.SDK_INT < 21 && c instanceof HttpsURLConnection) {
            try {
                if (tlsFactory == null) {
                    SSLContext ctx = SSLContext.getInstance("TLSv1.2");
                    ctx.init(null, null, null);
                    tlsFactory = new Tls12(ctx.getSocketFactory());
                }
                ((HttpsURLConnection) c).setSSLSocketFactory(tlsFactory);
            } catch (Throwable t) {
                // نكمل بالعادي
            }
        }
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "A2R-CAM-Updater");
        return c;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int r;
        int total = 0;
        while ((r = in.read(b)) > 0) {
            bo.write(b, 0, r);
            total += r;
            if (total > 2 * 1024 * 1024) break; // حماية للذاكرة
        }
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    /** بيرجع true لو عرف آخر نسخة (حتى لو مفيش APK). */
    private boolean fetchLatest() {
        tag = null; apkUrl = null; pageUrl = null; apkSize = -1;
        HttpURLConnection c = null;
        try {
            c = open(API);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            if (c.getResponseCode() == 200) {
                JSONObject o = new JSONObject(readAll(c.getInputStream()));
                if (o.optBoolean("draft") || o.optBoolean("prerelease")) return false;
                tag = o.optString("tag_name", null);
                pageUrl = o.optString("html_url", WEB);
                JSONArray as = o.optJSONArray("assets");
                if (as != null) {
                    for (int i = 0; i < as.length(); i++) {
                        JSONObject a = as.optJSONObject(i);
                        if (a == null) continue;
                        String n = a.optString("name", "");
                        if (n.toLowerCase().endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", null);
                            apkSize = a.optLong("size", -1);
                            if (APK_NAME.equals(n)) break;
                        }
                    }
                }
                return tag != null;
            }
        } catch (Throwable t) {
            // نجرّب الطريقة التانية
        } finally {
            try { if (c != null) c.disconnect(); } catch (Throwable t) { /* ignore */ }
        }
        // احتياطي: صفحة releases/latest بتحوّل على /releases/tag/vX
        try {
            c = open(WEB);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            String loc = c.getHeaderField("Location");
            if (code >= 300 && code < 400 && loc != null) {
                int k = loc.indexOf("/releases/tag/");
                if (k >= 0) {
                    tag = Uri.decode(loc.substring(k + 14));
                    pageUrl = loc;
                    // الـAPK اسمه ثابت في الـworkflow
                    apkUrl = "https://github.com/" + OWNER + "/" + REPO + "/releases/download/" + Uri.encode(tag) + "/" + APK_NAME;
                    return true;
                }
            }
        } catch (Throwable t) {
            // ignore
        } finally {
            try { if (c != null) c.disconnect(); } catch (Throwable t) { /* ignore */ }
        }
        return false;
    }

    /** v0.47: أحدث نسخة تجريبية فيها APK وأحدث من المتثبتة. بيرجع true لو قدر يقرا القايمة (حتى لو مفيش). */
    private boolean fetchPre() {
        preTag = null; preUrl = null; preSize = -1;
        HttpURLConnection c = null;
        try {
            c = open(API_LIST);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            if (c.getResponseCode() != 200) return false;
            JSONArray arr = new JSONArray(readAll(c.getInputStream()));
            String cn = curName();
            int cc = curCode();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !o.optBoolean("prerelease") || o.optBoolean("draft")) continue;
                String t = o.optString("tag_name", null);
                if (t == null || !newer(t, cn, cc)) continue;
                String u = null;
                long sz = -1;
                JSONArray as = o.optJSONArray("assets");
                if (as != null) {
                    for (int k = 0; k < as.length(); k++) {
                        JSONObject a = as.optJSONObject(k);
                        if (a == null) continue;
                        String n = a.optString("name", "");
                        if (!n.toLowerCase().endsWith(".apk")) continue;
                        u = a.optString("browser_download_url", null);
                        sz = a.optLong("size", -1);
                        if (APK_NAME.equals(n)) break;
                    }
                }
                if (u == null || u.length() == 0) continue;
                if (preTag == null || compare(t, preTag) > 0) { preTag = t; preUrl = u; preSize = sz; }
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (c != null) c.disconnect(); } catch (Throwable t) { /* ignore */ }
        }
    }

    /** v0.47: من الضغطة الطويلة المخفية — مبيظهرش لوحده أبداً، ومبيغيّرش التحديث العادي. */
    void checkPre() {
        if (busy) { toast("بيدوّر على تحديث…"); return; }
        if (!online()) { toast("مفيش نت — جرّب تاني لما النت يشتغل"); return; }
        busy = true;
        toast("بيدوّر على نسخة تجريبية…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = fetchPre();
                act.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        if (act.isFinishing()) return;
                        if (!ok) { msg("مقدرتش أوصل لـGitHub دلوقتي. جرّب تاني بعدين."); return; }
                        if (preUrl == null) { msg("مفيش نسخة تجريبية أحدث"); return; }
                        final String u = preUrl, t = preTag;
                        final long sz = preSize;
                        String v = t.startsWith("v") ? t : "v" + t;
                        long[] loc = inspect(t, sz);
                        int pct = loc[1] > 0 ? (int) Math.min(100, loc[0] * 100 / loc[1]) : 0;
                        String btn = loc[2] == 1 ? "تثبيت" : (loc[0] > 0 ? "استكمال التحميل " + pct + "%" : "جرّبها");
                        try {
                            new AlertDialog.Builder(act)
                                    .setTitle("نسخة تجريبية " + v + " — جرّبها؟")
                                    .setMessage("دي نسخة لسه مش منشورة للموظفين.\nشغلك وبياناتك مش هيتمسحوا.\nإنت دلوقتي على v" + curName())
                                    .setPositiveButton(btn, new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface d, int w) { dl(u, t, sz); }
                                    })
                                    .setNegativeButton("لأ", null)
                                    .show();
                        } catch (Throwable e) {
                            // ignore
                        }
                    }
                });
            }
        }, "a2r-upd-pre").start();
    }

    // ---------------- الفحص ----------------
  // ---------------- شريط التحديث الثابت (زي A2R Contacts) ----------------
  // الشريط في عمود الشاشة الرئيسية في الصفحة، والحالة بتتبعت لها JSON.
  // ✕ بيخفيه للفتحة دي بس (skipTag في الذاكرة) والملف والحالة مبيتمسوش،
  // فبيرجع الفتحة الجاية من الاسترجاع قبل فحص GitHub (حتى من غير نت).
  private String mb(long b) {
      return String.format(java.util.Locale.US, "%.1f ميجا", b / 1048576.0);
  }

  private void sendBanner(final boolean goHome) {
      if (bTag == null || bTag.equals(skipTag)) { act.call("A2RUpdBanner", null); return; }
      try {
          JSONObject o = new JSONObject();
          String v = bTag.startsWith("v") ? bTag : "v" + bTag;
          o.put("v", v);
          o.put("home", goHome);
          if (bDownloading) {
              int pct = bTotal > 0 ? (int) Math.min(100, bGot * 100 / bTotal) : 0;
              o.put("downloading", true);
              o.put("pct", pct);
              o.put("size", bTotal > 0 ? mb(bGot) + " من " + mb(bTotal) : mb(bGot));
          } else {
              long[] loc = inspect(bTag, bSize, false);
              boolean complete = loc[2] == 1;
              int pct = loc[1] > 0 ? (int) Math.min(100, loc[0] * 100 / loc[1]) : 0;
              o.put("ready", complete);
              o.put("partial", !complete && loc[0] > 0);
              o.put("pct", pct);
              if (bError != null) o.put("error", bError);
          }
          act.call("A2RUpdBanner", o);
      } catch (Throwable t) {
          // ignore
      }
  }

  private void setBanner(String tg, String url, long size, boolean goHome) {
      bTag = tg; bUrl = url; bSize = size; bError = null;
      sendBanner(goHome);
      // الصفحة بتقرر: النافذة على الشاشة الرئيسية بس (مش وسط شغل)،
      // ولو مش عليها بتستنى لحد ما يرجع للرئيسية (A2RUpdAsk في الصفحة).
      act.callJs("A2RUpdAsk");
  }

  /** نافذة «في تحديث جديد» زي الأول — مرة واحدة للنسخة في الفتحة، و«بعدين» بيقفل النافذة بس والشريط يفضل. */
  private void showUpdateDialog() {
      if (bTag == null || bDownloading || act.isFinishing()) return;
      if (bTag.equals(skipTag) || bTag.equals(dlgTag)) return;
      dlgTag = bTag;
      String v = bTag.startsWith("v") ? bTag : "v" + bTag;
      long[] loc = inspect(bTag, bSize, false);
      int pct = loc[1] > 0 ? (int) Math.min(100, loc[0] * 100 / loc[1]) : 0;
      String btn = loc[2] == 1 ? "تثبيت" : (loc[0] > 0 ? "استكمال التحميل " + pct + "%" : "حدّث");
      String msg = loc[2] == 1 ? "التحديث اتنزّل وجاهز للتثبيت.\nشغلك وبياناتك مش هيتمسحوا.\nإنت دلوقتي على v" + curName()
              : "حدّث دلوقتي؟\nشغلك وبياناتك مش هيتمسحوا.\nإنت دلوقتي على v" + curName();
      try {
          new AlertDialog.Builder(act)
                  .setTitle("في تحديث جديد " + v)
                  .setMessage(msg)
                  .setPositiveButton(btn, new DialogInterface.OnClickListener() {
                      @Override
                      public void onClick(DialogInterface d, int w) { bannerGo(); }
                  })
                  .setNegativeButton("بعدين", null)
                  .show();
      } catch (Throwable t) {
          // الشريط لسه موجود زي ما هو
      }
  }

  /** الصفحة بتناديها لما تكون على الشاشة الرئيسية ويكون في تحديث */
  void showBanner(boolean goHome) {
      if ((bTag != null && bTag.equals(skipTag)) || act.isFinishing()) return;
      if (bTag == null && tag != null) { bTag = tag; bUrl = apkUrl; bSize = apkSize; }
      sendBanner(goHome);
      showUpdateDialog();
  }

  void bannerGo() {
      if (bTag == null || bDownloading) return;
      dl(bUrl, bTag, bSize);
  }

  void bannerClose() {
      skipTag = bTag; // للفتحة دي بس — الملف والحالة مبيتمسوش
      act.call("A2RUpdBanner", null);
  }

  void bannerBrowser() {
      openBrowser(bUrl != null ? bUrl : (apkUrl != null ? apkUrl : WEB));
  }

  void bannerCancel() { cancelDl = true; }

  // ---------------- الفحص ----------------
  /** manual = من زرار «دوّر على تحديث» في الإعدادات. */
  void check(final boolean manual) {
      if (busy) { if (manual) toast("بيدوّر على تحديث…"); return; }
      if (manual) { skipTag = null; dlgTag = null; } // فحص يدوي = الشريط والنافذة يرجعوا حتى لو اتقفلوا
      busy = true;
      lastCheck = System.currentTimeMillis();
      if (manual) toast("بيدوّر على تحديث…");
      new Thread(new Runnable() {
          @Override
          public void run() {
              // الاسترجاع الأول: اللي نزل قبل كده يظهر في الشريط حتى لو مفيش نت
              final boolean saved = loadPersisted();
              final String sTag = saved ? tag : null;
              final String sUrl = saved ? apkUrl : null;
              final long sSize = saved ? apkSize : -1;
              if (saved) {
                  act.runOnUiThread(new Runnable() {
                      @Override
                      public void run() { if (!act.isFinishing()) setBanner(sTag, sUrl, sSize, manual); }
                  });
              }
              if (!online()) {
                  act.runOnUiThread(new Runnable() {
                      @Override
                      public void run() {
                          busy = false;
                          if (act.isFinishing()) return;
                          if (!saved && manual) toast("مفيش نت — جرّب تاني لما النت يشتغل");
                      }
                  });
                  return;
              }
              final boolean ok = fetchLatest();
              boolean nw = ok && apkUrl != null && newer(tag, curName(), curCode());
              if (ok && !nw) cleanUpTo(tag); // النسخة المحفوظة اتثبتت/اتنسخت بنسخة أحدث
              final boolean nwF = nw;
              final String fTag = tag, fUrl = apkUrl;
              final long fSize = apkSize;
              act.runOnUiThread(new Runnable() {
                  @Override
                  public void run() {
                      busy = false;
                      if (act.isFinishing()) return;
                      if (nwF) {
                          // أحدث من المحفوظ هو اللي يتعرض، وملف القديم
                          // بيتمسح وقت ما تنزيل الجديد يبدأ مش قبل كده
                          if (saved && compare(sTag, fTag) > 0) setBanner(sTag, sUrl, sSize, manual);
                          else setBanner(fTag, fUrl, fSize, manual);
                      } else if (ok) {
                          bTag = null;
                          act.call("A2RUpdBanner", null);
                          if (manual) msg("إنت على آخر نسخة v" + curName());
                      } else if (saved) {
                          setBanner(sTag, sUrl, sSize, manual); // GitHub مش واصل: المحفوظ يفضل
                      } else if (manual) {
                          msg("مقدرتش أوصل لـGitHub دلوقتي. جرّب تاني بعدين.");
                      }
                  }
              });
          }
      }, "a2r-upd").start();
  }

  /** من onResume: كل ~6 ساعات وهو مفتوح + نكمل التثبيت بعد إذن «مصادر غير معروفة». */
  void onResume() {
      if (pendingInstall != null) {
          File f = pendingInstall;
          if (Build.VERSION.SDK_INT < 26 || act.getPackageManager().canRequestPackageInstalls()) {
              pendingInstall = null;
              install(f);
          } else {
              pendingInstall = null;
              toast("لازم تسمح بتثبيت التحديث من الإعدادات علشان يتحدّث");
          }
          return;
      }
      if (lastCheck > 0 && System.currentTimeMillis() - lastCheck > EVERY) check(false);
  }

    private void msg(String m) {
        try {
            new AlertDialog.Builder(act).setMessage(m).setPositiveButton("تمام", null).show();
        } catch (Throwable t) {
            toast(m);
        }
    }

    private void toast(String t) {
        try { Toast.makeText(act, t, Toast.LENGTH_SHORT).show(); } catch (Throwable e) { /* ignore */ }
    }

        // ---------------- التنزيل والتثبيت ----------------
    // ملف التحديث يفضل محفوظ بعد الخروج: فولدر خارجي ظاهر للتطبيق
    // (Android/data/com.a2r.cam/files/Download/updates) واسمه فيه رقم النسخة،
    // وجنبه .part للجزء اللي اتنزّل و .state لحالة التحميل (للاستكمال بـ Range).
    private File dlDir() {
        File d = null;
        try { d = act.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS); } catch (Throwable t) { /* ignore */ }
        if (d == null) d = act.getFilesDir();
        d = new File(d, "updates");
        d.mkdirs();
        return d;
    }

    private static String safeTag(String tg) {
        return tg == null ? "" : tg.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private File finFile(String tg) { return new File(dlDir(), "A2R-CAM-" + safeTag(tg) + ".apk"); }
    private File partFile(String tg) { return new File(dlDir(), "A2R-CAM-" + safeTag(tg) + ".apk.part"); }
    private File stateFile(String tg) { return new File(dlDir(), "A2R-CAM-" + safeTag(tg) + ".apk.state"); }

    private void writeState(String tg, String url, long total, long got) {
        OutputStream os = null;
        try {
            java.util.Properties pr = new java.util.Properties();
            pr.setProperty("tag", tg == null ? "" : tg);
            pr.setProperty("url", url == null ? "" : url);
            pr.setProperty("page", pageUrl == null ? WEB : pageUrl);
            pr.setProperty("total", String.valueOf(total));
            pr.setProperty("got", String.valueOf(got));
            os = new FileOutputStream(stateFile(tg));
            pr.store(os, "a2r update");
        } catch (Throwable t) {
            // ignore
        } finally {
            try { if (os != null) os.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    private java.util.Properties readState(File f) {
        InputStream in = null;
        try {
            java.util.Properties pr = new java.util.Properties();
            in = new FileInputStream(f);
            pr.load(in);
            return pr;
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    private static long propLong(java.util.Properties pr, String k) {
        try { return Long.parseLong(pr.getProperty(k, "-1")); } catch (Throwable t) { return -1; }
    }

    /** نسخة أحدث بتنسخ اللي قبلها: نمسح ملفات أي نسخة تانية. keepTag=null يعني الكل. */
    private void cleanOthers(String keepTag) {
        try {
            String keep = keepTag == null ? null : "A2R-CAM-" + safeTag(keepTag) + ".apk";
            File[] l = dlDir().listFiles();
            if (l == null) return;
            for (File f : l) {
                String n = f.getName();
                if (!n.startsWith("A2R-CAM-")) continue;
                if (keep != null && n.startsWith(keep)) continue;
                // الأحدث من اللي بنعرضه (زي تجريبي) مبيتمسحش
                if (keepTag != null && compare(tagOfFile(n), keepTag) > 0) continue;
                f.delete();
            }
        } catch (Throwable t) {
            // ignore
        }
    }

    private static String tagOfFile(String n) {
        String x = n.substring("A2R-CAM-".length());
        if (x.endsWith(".part")) x = x.substring(0, x.length() - 5);
        if (x.endsWith(".state")) x = x.substring(0, x.length() - 6);
        if (x.endsWith(".apk")) x = x.substring(0, x.length() - 4);
        return x;
    }

    /** نمسح المحفوظ اللي نسخته <= maxTag (اتثبتت أو جت أحدث منها). */
    private void cleanUpTo(String maxTag) {
        try {
            File[] l = dlDir().listFiles();
            if (l == null) return;
            for (File f : l) {
                String n = f.getName();
                if (!n.startsWith("A2R-CAM-")) continue;
                String tg = tagOfFile(n);
                if (!newer(tg, curName(), curCode()) || (maxTag != null && compare(tg, maxTag) <= 0)) f.delete();
            }
        } catch (Throwable t) {
            // ignore
        }
    }

    private void cleanOld() {
        try {
            // الكاش القديم (قبل الحفظ الدائم) يتنضف زي ما كان
            File[] ds = {act.getExternalCacheDir(), act.getCacheDir()};
            for (File d : ds) {
                if (d == null) continue;
                File[] l = new File(d, "upd").listFiles();
                if (l != null) for (File f : l) f.delete();
            }
        } catch (Throwable t) {
            // ignore
        }
        // المحفوظ: اللي اتثبت يمشي، ويفضل أحدث نسخة واحدة بس
        cleanUpTo(null);
        try {
            String best = null;
            File[] l = dlDir().listFiles();
            if (l != null) for (File f : l) {
                String n = f.getName();
                if (!n.startsWith("A2R-CAM-")) continue;
                String tg = tagOfFile(n);
                if (best == null || compare(tg, best) > 0) best = tg;
            }
            if (best != null) cleanOthers(best);
        } catch (Throwable t) {
            // ignore
        }
    }

    /**
     * حالة النسخة دي على الموبايل: {got, total, complete?1:0}
     * الكامل لازم حجمه يطابق و validApk (نفس التطبيق ونسخة أحدث) يعدي.
     */
    private long[] inspect(String tg, long size0) {
        return inspect(tg, size0, true);
    }

    // clean=false وقت عرض الشريط: ملف النسخة الأقدم بيتمسح وقت ما
    // تنزيل الأحدث يبدأ (dl بـ clean=true) مش وقت العرض
    private long[] inspect(String tg, long size0, boolean clean) {
        if (clean) cleanOthers(tg);
        long total = size0;
        java.util.Properties pr = readState(stateFile(tg));
        if (total <= 0 && pr != null) total = propLong(pr, "total");
        File fin = finFile(tg), part = partFile(tg);
        if (fin.exists()) {
            long len = fin.length();
            if ((total <= 0 || len == total) && validApk(fin)) {
                return new long[]{len, total > 0 ? total : len, 1};
            }
            try {
                if (!part.exists() && total > 0 && len < total) fin.renameTo(part);
                else fin.delete();
            } catch (Throwable t) { /* ignore */ }
        }
        long got = part.exists() ? part.length() : 0;
        if (total > 0 && got > total) { part.delete(); got = 0; }
        if (total > 0 && got == total) {
            if (validApk(part) && part.renameTo(fin)) return new long[]{got, total, 1};
            part.delete();
            got = 0;
        }
        return new long[]{got, total, 0};
    }

    /** GitHub مش واصل: في تحديث محفوظ أحدث من المتثبت؟ نجهزه للعرض. */
    private boolean loadPersisted() {
        try {
            String bestTag = null, bestUrl = null, bestPage = null;
            long bestSize = -1;
            File[] l = dlDir().listFiles();
            if (l == null) return false;
            for (File f : l) {
                if (!f.getName().endsWith(".apk.state")) continue;
                java.util.Properties pr = readState(f);
                if (pr == null) continue;
                String tg = pr.getProperty("tag", "");
                String u = pr.getProperty("url", "");
                if (tg.length() == 0 || u.length() == 0) continue;
                if (!newer(tg, curName(), curCode())) continue;
                if (bestTag == null || compare(tg, bestTag) > 0) {
                    bestTag = tg;
                    bestUrl = u;
                    bestPage = pr.getProperty("page", WEB);
                    bestSize = propLong(pr, "total");
                }
            }
            if (bestTag == null) { cleanOthers(null); return false; }
            long[] loc = inspect(bestTag, bestSize, false);
            if (loc[2] != 1 && loc[0] <= 0) return false;
            tag = bestTag;
            apkUrl = bestUrl;
            pageUrl = bestPage;
            apkSize = loc[1] > 0 ? loc[1] : bestSize;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void download() { dl(apkUrl, tag, apkSize); }

    /** التنزيل والتثبيت (نفس الطريقة للنسخة المنشورة والتجريبية) — بيكمل من مكان ما وقف. */
    private void dl(final String url, final String tg, final long size0) {
        if (url == null || tg == null || bDownloading) return;
        long[] loc0 = inspect(tg, size0);
        bTag = tg; bUrl = url; bSize = size0; bError = null;
        if (loc0[2] == 1) {
            // متنزّل جاهز (inspect فحص الحزمة/النسخة/التوقيع) → الشريط
            // بيقول «اتنزل» + «تثبيت» والتثبيت على طول من غير تنزيل
            sendBanner(false);
            install(finFile(tg));
            return;
        }
        cancelDl = false;
        // التنزيل بيبان في الشريط نفسه (زي Contacts) و✕ مقفول وهو بينزل،
        // وفوقه نافذة تحميل واضحة بالنسبة زي الأول (إلغاء منها أو من الشريط، الاتنين شغالين)
        bDownloading = true;
        bGot = loc0[0]; bTotal = loc0[1];
        sendBanner(false);
        try {
            dlPd = new ProgressDialog(act);
            dlPd.setTitle("بينزّل التحديث " + (tg.startsWith("v") ? tg : "v" + tg));
            dlPd.setMessage("استنى لحد ما يخلص…");
            dlPd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
            dlPd.setIndeterminate(bTotal <= 0);
            dlPd.setMax(100);
            if (bTotal > 0) dlPd.setProgress((int) Math.min(100, bGot * 100 / bTotal));
            dlPd.setCancelable(false);
            dlPd.setButton(DialogInterface.BUTTON_NEGATIVE, "إلغاء", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) { cancelDl = true; }
            });
            dlPd.show();
        } catch (Throwable t) {
            dlPd = null;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                File fin = finFile(tg), part = partFile(tg);
                long[] loc = inspect(tg, size0);
                long got = loc[0], total = loc[1];
                String err = null;
                HttpURLConnection c = null;
                InputStream in = null;
                OutputStream os = null;
                try {
                    if (loc[2] == 1) {
                        // كمل بين العرض والضغط
                    } else {
                        writeState(tg, url, total, got);
                        c = open(url);
                        c.setInstanceFollowRedirects(true);
                        c.setReadTimeout(30000);
                        if (got > 0) c.setRequestProperty("Range", "bytes=" + got + "-");
                        int code = c.getResponseCode();
                        if (code == 416 && total > 0 && got == total) {
                            // الجزء المحفوظ هو الملف كله أصلاً
                        } else if (code == 200 || code == 206) {
                            if (code == 206) {
                                String cr = c.getHeaderField("Content-Range");
                                long start = -1, crTotal = -1;
                                if (cr != null) {
                                    try {
                                        String x = cr.substring(cr.indexOf(' ') + 1);
                                        start = Long.parseLong(x.substring(0, x.indexOf('-')));
                                        String tt = x.substring(x.indexOf('/') + 1);
                                        if (!"*".equals(tt)) crTotal = Long.parseLong(tt);
                                    } catch (Throwable t) { /* ignore */ }
                                }
                                if (start != got) { part.delete(); throw new Exception("range"); }
                                if (crTotal > 0) total = crTotal;
                                int cl = c.getContentLength();
                                if (total <= 0 && cl > 0) total = got + cl;
                            } else {
                                got = 0; // السيرفر مردش بـ Range → نبدأ من الأول
                                int cl = c.getContentLength();
                                if (cl > 0) total = cl;
                                if (total <= 0) total = size0;
                            }
                            in = c.getInputStream();
                            os = new FileOutputStream(part, code == 206);
                            byte[] b = new byte[32768];
                            int r, lastP = -1;
                            long sinceState = 0, lastStateAt = System.currentTimeMillis();
                            while ((r = in.read(b)) != -1) {
                                if (cancelDl) throw new InterruptedException();
                                os.write(b, 0, r);
                                got += r;
                                sinceState += r;
                                if (sinceState >= 1024 * 1024 || System.currentTimeMillis() - lastStateAt >= 2000) {
                                    sinceState = 0;
                                    lastStateAt = System.currentTimeMillis();
                                    os.flush(); // البايتات والحالة يتسجلوا أول بأول
                                    writeState(tg, url, total, got);
                                }
                                if (total > 0) {
                                    final int p = (int) Math.min(100, got * 100 / total);
                                    if (p != lastP) {
                                        lastP = p;
                                          final long gotF2 = got, totalF2 = total;
                                        act.runOnUiThread(new Runnable() {
                                            @Override
                                            public void run() {
                                                bGot = gotF2; bTotal = totalF2; sendBanner(false);
                                                try {
                                                    if (dlPd != null) {
                                                        dlPd.setIndeterminate(false);
                                                        dlPd.setProgress((int) Math.min(100, gotF2 * 100 / totalF2));
                                                    }
                                                } catch (Throwable t) { /* ignore */ }
                                            }
                                        });
                                    }
                                }
                            }
                            os.flush();
                            os.close(); os = null;
                            writeState(tg, url, total, got);
                        } else {
                            throw new Exception("HTTP " + code);
                        }
                        if (total > 0 && got != total) throw new Exception("size");
                        if (!validApk(part)) { part.delete(); throw new Exception("apk"); }
                        if (fin.exists()) fin.delete();
                        if (!part.renameTo(fin)) throw new Exception("rename");
                        writeState(tg, url, total > 0 ? total : got, got);
                    }
                } catch (InterruptedException ie) {
                    err = "cancel";
                } catch (Throwable t) {
                    err = String.valueOf(t);
                } finally {
                    try { if (os != null) os.close(); } catch (Throwable t) { /* ignore */ }
                    try { if (in != null) in.close(); } catch (Throwable t) { /* ignore */ }
                    try { if (c != null) c.disconnect(); } catch (Throwable t) { /* ignore */ }
                    // الجزء المحفوظ يفضل مكانه مهما حصل (إيقاف/نت قطع) علشان الاستكمال
                    try { writeState(tg, url, total, part.exists() ? part.length() : got); } catch (Throwable t) { /* ignore */ }
                }
                final String e = err;
                final File f = fin;
                final long gotF = part.exists() ? part.length() : got;
                final long totalF = total;
                act.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        bDownloading = false;
                        try { if (dlPd != null) dlPd.dismiss(); } catch (Throwable t) { /* ignore */ }
                        dlPd = null;
                        if (e == null) {
                            // كامل وجاهز: الشريط بيقول «اتنزل» + «تثبيت» ويفضل لو التثبيت ماكملش
                            bError = null;
                            sendBanner(false);
                            install(f);
                            return;
                        }
                        int pct = totalF > 0 ? (int) Math.min(100, gotF * 100 / totalF) : 0;
                        // اللي نزل محفوظ والشريط بيقول وقف عند كام % (زي Contacts)
                        bError = gotF > 0
                                ? "التنزيل وقف عند " + pct + "% — دوس «استكمال التحميل» وهنكمّل من مكان ما وقف."
                                : "مش قادر ينزل التحديث، جرّب تاني.";
                        sendBanner(false);
                    }
                });
            }
        }, "a2r-upd-dl").start();
    }
/** الملف APK سليم ولنفس التطبيق ونسخته أحدث؟ */
    private java.util.Set<String> certSet(PackageInfo info) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        try {
            if (info == null) return out;
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            android.content.pm.Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                android.content.pm.SigningInfo si = info.signingInfo;
                if (si == null) return out;
                sigs = si.hasMultipleSigners() ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
            } else {
                sigs = info.signatures;
            }
            if (sigs != null) {
                for (android.content.pm.Signature s : sigs) {
                    byte[] d = md.digest(s.toByteArray());
                    StringBuilder sb = new StringBuilder();
                    for (byte b : d) sb.append(String.format("%02x", b));
                    out.add(sb.toString());
                }
            }
        } catch (Throwable t) {
            // ignore
        }
        return out;
    }

    private boolean validApk(File f) {
        try {
            if (f.length() < 100 * 1024) return false;
            int flags = Build.VERSION.SDK_INT >= 28
                    ? android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                    : android.content.pm.PackageManager.GET_SIGNATURES;
            PackageInfo pi = act.getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), flags);
            if (pi == null) return false;
            if (!act.getPackageName().equals(pi.packageName)) return false;
            if (pi.versionCode <= curCode()) return false;
            // نفس التوقيع (زي Contacts) — لو النظام مقدرش يقراه،
            // أندرويد نفسه هيرفض التسطيب لو التوقيع مختلف
            java.util.Set<String> a = certSet(pi);
            java.util.Set<String> b = certSet(act.getPackageManager().getPackageInfo(act.getPackageName(), flags));
            if (!a.isEmpty() && !b.isEmpty()) {
                a.retainAll(b);
                if (a.isEmpty()) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void install(File f) {
        try {
            if (!f.exists()) { toast("ملف التحديث مش موجود — جرّب تاني"); return; }
            if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
                pendingInstall = f;
                toast("اسمح لـA2R-CAM بتثبيت التحديثات وارجع");
                Intent s = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName()));
                act.startActivity(s);
                return;
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            Uri u;
            if (Build.VERSION.SDK_INT >= 24) {
                u = Files.uriFor(act, f);
                if (u == null) throw new Exception("uri");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                try { f.setReadable(true, false); f.getParentFile().setExecutable(true, false); f.getParentFile().setReadable(true, false); } catch (Throwable t) { /* ignore */ }
                u = Uri.fromFile(f);
            }
            i.setDataAndType(u, MIME);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Throwable t) {
            toast("مقدرتش أفتح التثبيت — هفتحلك اللينك في المتصفح");
            openBrowser(apkUrl != null ? apkUrl : WEB);
        }
    }

    private void openBrowser(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl != null ? pageUrl : WEB));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(i);
            } catch (Throwable t2) {
                msg("افتح اللينك ده من المتصفح ونزّل التحديث:\n" + WEB);
            }
        }
    }
}
