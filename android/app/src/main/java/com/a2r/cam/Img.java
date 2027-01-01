package com.a2r.cam;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.util.Base64;

import java.io.File;
import java.io.FileOutputStream;

/** معالجة الصور كلها هنا (Java عادية) عشان تشتغل على أضعف موبايل من أندرويد 4.1. */
final class Img {
    private Img() {}

    /** فك صورة بأقصى ضلع maxSide (تصغير بالقسمة على 2) ولو الذاكرة مكفتش بيصغّر أكتر. */
    static Bitmap decode(File f, int maxSide, boolean mutable) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / sample > maxSide * 2) sample *= 2;
        // v7.2: الصور الكبيرة جداً (أكتر من ~16.7 ميجا بكسل) بتتصغر بالنص علشان الذاكرة
        while ((long) (o.outWidth / sample) * (o.outHeight / sample) > 16777216L) sample *= 2;
        for (int tries = 0; tries < 4; tries++) {
            try {
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
                if (mutable) o2.inMutable = true;
                Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
                if (b == null) return null;
                int long0 = Math.max(b.getWidth(), b.getHeight());
                if (long0 > maxSide) {
                    float k = maxSide / (float) long0;
                    Bitmap s = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)),
                            Math.max(1, Math.round(b.getHeight() * k)), true);
                    if (s != b) b.recycle();
                    b = s;
                }
                if (mutable && !b.isMutable()) {
                    Bitmap c = b.copy(Bitmap.Config.ARGB_8888, true);
                    b.recycle();
                    b = c;
                }
                return b;
            } catch (OutOfMemoryError e) {
                System.gc();
                sample *= 2;
            }
        }
        return null;
    }

    static int[] size(File f) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        return new int[]{o.outWidth, o.outHeight};
    }

    /** v7.2: نسخة أصغر للـPDF (زي A2R: أصغر ضلع لحد 2200، جودة 78). لو مطلعتش أخف أو حصلت مشكلة → الأصل. */
    static File compactCopy(File src, File dst) {
        Bitmap b = null;
        try {
            int[] sz = size(src);
            if (sz[0] <= 0 || sz[1] <= 0) return src;
            float k = Math.min(1f, 2200f / Math.min(sz[0], sz[1]));
            int side = Math.max(1, Math.round(Math.max(sz[0], sz[1]) * k));
            b = decode(src, side, false);
            if (b == null) return src;
            if (!saveJpeg(b, dst, 78)) return src;
            if (dst.length() <= 0 || dst.length() >= src.length()) { dst.delete(); return src; }
            int[] c = size(dst);
            if (c[0] <= 0 || c[1] <= 0) { dst.delete(); return src; }
            return dst;
        } catch (Throwable t) {
            return src;
        } finally {
            if (b != null) b.recycle();
        }
    }

    /** v7.2: صورة إيصال للمشاركة = نفس صفحة الـPDF: الورقة بعرض 96% ومسافة 2% فوق، وتحتها الإيصال بمقاسه. */
    static boolean receiptPage(File src, File out, String name, String unit, String date, String label, int q) {
        Bitmap im = null, page = null, t = null;
        try {
            int div = 1;
            for (int tries = 0; tries < 3; tries++) {
                try {
                    int[] sz = size(src);
                    if (sz[0] <= 0 || sz[1] <= 0) return false;
                    im = decode(src, Math.max(sz[0], sz[1]) / div, false);
                    if (im == null) return false;
                    int iw = im.getWidth(), ih = im.getHeight();
                    float pad = iw * 0.02f, tw = iw * 0.96f;
                    t = tagAtWidth(tw, name, unit, date, false, label);
                    float th = tw * t.getHeight() / (float) t.getWidth();
                    int band = (int) Math.ceil(th + pad * 2 + iw / 595f);
                    page = Bitmap.createBitmap(iw, ih + band, Bitmap.Config.ARGB_8888);
                    android.graphics.Canvas c = new android.graphics.Canvas(page);
                    c.drawColor(0xFFFFFFFF);
                    Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                    c.drawBitmap(t, null, new android.graphics.RectF((iw - tw) / 2f, pad, (iw + tw) / 2f, pad + th), p);
                    c.drawBitmap(im, 0, band, null);
                    return saveJpeg(page, out, q);
                } catch (OutOfMemoryError e) {
                    if (im != null) { im.recycle(); im = null; }
                    if (page != null) { page.recycle(); page = null; }
                    if (t != null) { t.recycle(); t = null; }
                    System.gc();
                    div *= 2;
                }
            }
            return false;
        } catch (Throwable e) {
            return false;
        } finally {
            if (im != null) im.recycle();
            if (page != null) page.recycle();
            if (t != null) t.recycle();
        }
    }

    static int exifRotation(File f) {
        try {
            ExifInterface ex = new ExifInterface(f.getAbsolutePath());
            int ori = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (ori == ExifInterface.ORIENTATION_ROTATE_90) return 90;
            if (ori == ExifInterface.ORIENTATION_ROTATE_180) return 180;
            if (ori == ExifInterface.ORIENTATION_ROTATE_270) return 270;
        } catch (Throwable t) {
            // ignore
        }
        return 0;
    }

    static Bitmap rotate(Bitmap b, int deg) {
        if (deg == 0 || b == null) return b;
        Matrix m = new Matrix();
        m.postRotate(deg);
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    static boolean saveJpeg(Bitmap b, File f, int q) {
        FileOutputStream out = null;
        try {
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            out = new FileOutputStream(tmp);
            boolean ok = b.compress(Bitmap.CompressFormat.JPEG, q, out);
            out.close();
            out = null;
            if (!ok) { tmp.delete(); return false; }
            if (f.exists()) f.delete();
            return tmp.renameTo(f);
        } catch (Throwable t) {
            try { if (out != null) out.close(); } catch (Throwable e) { /* ignore */ }
            return false;
        }
    }

    /** صورة الكاميرا: تدوير حسب EXIF + أقصى ضلع maxSide، ونسخة صغيرة للمعاينة والتحديد التلقائي. */
    static int[] prepare(File src, File big, File small, int maxSide, int smallSide) {
        int rot = exifRotation(src);
        Bitmap b = decode(src, maxSide, false);
        if (b == null) return null;
        try {
            b = rotate(b, rot);
        } catch (OutOfMemoryError e) {
            b.recycle();
            System.gc();
            b = decode(src, maxSide / 2, false);
            if (b == null) return null;
            b = rotate(b, rot);
        }
        if (!saveJpeg(b, big, 93)) { b.recycle(); return null; }
        int w = b.getWidth(), h = b.getHeight();
        float k = Math.min(1f, smallSide / (float) Math.max(w, h));
        Bitmap s = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
        if (s != b) b.recycle();
        boolean ok = saveJpeg(s, small, 85);
        int sw = s.getWidth(), sh = s.getHeight();
        s.recycle();
        if (!ok) return null;
        return new int[]{w, h, sw, sh};
    }

    private static float dist(float ax, float ay, float bx, float by) {
        float dx = ax - bx, dy = ay - by;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** قص + تعديل منظور: q = 8 أرقام (x,y) نسب من الصورة، بالترتيب: فوق يمين/شمال... TL,TR,BR,BL. */
    static Bitmap warp(Bitmap src, float[] q, int maxSide) { return warp(src, q, maxSide, 0f); }

    /** v7: angle (درجات، موجب = مع عقارب الساعة) = تدوير دقيق حوالين نص الورقة، والأطراف بيضا. */
    static Bitmap warp(Bitmap src, float[] q, int maxSide, float angle) {
        int W = src.getWidth(), H = src.getHeight();
        float[] p = new float[8];
        for (int i = 0; i < 4; i++) { p[i * 2] = q[i * 2] * W; p[i * 2 + 1] = q[i * 2 + 1] * H; }
        float ow = Math.max(dist(p[0], p[1], p[2], p[3]), dist(p[6], p[7], p[4], p[5]));
        float oh = Math.max(dist(p[0], p[1], p[6], p[7]), dist(p[2], p[3], p[4], p[5]));
        if (ow < 8 || oh < 8) { ow = W; oh = H; p = new float[]{0, 0, W, 0, W, H, 0, H}; }
        float k = Math.min(1f, maxSide / Math.max(ow, oh));
        int w = Math.max(8, Math.round(ow * k)), h = Math.max(8, Math.round(oh * k));
        float[] d = new float[]{0, 0, w, 0, w, h, 0, h};
        Matrix m = new Matrix();
        if (!m.setPolyToPoly(p, 0, d, 0, 4)) {
            m.reset();
            m.setRectToRect(new RectF(0, 0, W, H), new RectF(0, 0, w, h), Matrix.ScaleToFit.FILL);
        }
        if (Math.abs(angle) > 0.001f) m.postRotate(angle, w / 2f, h / 2f);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        Paint pt = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        c.drawBitmap(src, m, pt);
        return out;
    }

    /** فلاتر A2R (Flt.java) على الـBitmap صف صف. بيرجّع اسم الفلتر اللي اتطبق (التلقائي بيختار). */
    static String enhance(final Bitmap b, String filter) { return enhance(b, filter, 0, 0, 0); }

    /** v7: c/b/s = التباين والسطوع والحدة بتوع «ضبط الصورة». */
    static String enhance(final Bitmap b, String filter, double c, double br, double s) {
        return Flt.apply(px(b), filter, c, br, s);
    }

    /** v7: قص الهوامش البيضاء (Flt.trimRect). بيرجّع نفس الـBitmap لو مفيش قص. */
    static Bitmap trim(Bitmap b) {
        int[] r = Flt.trimRect(px(b));
        if (r == null) return b;
        Bitmap o = Bitmap.createBitmap(b, r[0], r[1], r[2], r[3]);
        if (o != b) b.recycle();
        return o;
    }

    private static Flt.Px px(final Bitmap b) {
        return new Flt.Px() {
            public int w() { return b.getWidth(); }
            public int h() { return b.getHeight(); }
            public void get(int y, int[] row) { b.getPixels(row, 0, b.getWidth(), 0, y, b.getWidth(), 1); }
            public void set(int y, int[] row) {
                // Flt بيرجّع RGB من غير alpha — لازم 0xFF وإلا الـBitmap تبقى شفافة/سودا
                for (int i = 0; i < row.length; i++) row[i] |= 0xFF000000;
                b.setPixels(row, 0, b.getWidth(), 0, y, b.getWidth(), 1);
            }
        };
    }

    /** تدوير ربع لفّات (1 = 90° مع عقارب الساعة) في Bitmap جديدة قابلة للتعديل. */
    static Bitmap rot90(Bitmap b, int quarters) {
        int q = ((quarters % 4) + 4) % 4;
        if (q == 0 || b == null) return b;
        int w = b.getWidth(), h = b.getHeight();
        int nw = q == 2 ? w : h, nh = q == 2 ? h : w;
        Bitmap r = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(r);
        Matrix m = new Matrix();
        m.postTranslate(-w / 2f, -h / 2f);
        m.postRotate(q * 90);
        m.postTranslate(nw / 2f, nh / 2f);
        c.drawBitmap(b, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        b.recycle();
        return r;
    }

    // ===================== ورقة البيانات (نفس شكل A2R) =====================

    static final float TAG_FONT = 0.05f;
    static final float BATCH_TAG_ASPECT = 0.13f; // أقصى ارتفاع لورقة الباتش = 13% من عرضها

    private static Paint textPaint(float fs) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setColor(Color.BLACK);
        p.setTextSize(fs);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setFakeBoldText(false);
        return p;
    }

    // ===================== توقيع المخرجات (مدمج افتراضيًا زي A2R) =====================
    // التوقيع مدمج في البرنامج نفسه وافتراضي على كل الأجهزة (مش اختياري ومش محتاج اختيار من الإعدادات):
    // صغير ومقروء تحت يمين ورقة البيانات في الجزء الفاضي جنب سطر التاريخ، وفي الباتش أصغر شوية من الإيصالات.
    // ولما مفيش ورقة بيانات (باتش مقفولة/سيستم/مشاركة/صفحة جاهزة) بيتحط في شريط أبيض تحت الصورة،
    // شماله حوالي ١١٪ من العرض، من غير ما يغطي أي بيانات.
    private static final String OUT_SIG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAArwAAAGgCAAAAABtLeviAAB7i0lEQVR42u1dd3wURRt+3pnZvRTSE3rvvXcQUEBRlKKiIoq9oiB2" +
            "P8VeEUVFpFgREGxgBRQFREWUDoL03gmQRKXkbne+P/Zyu1eS3F3uQg73/f0+P3I7O7Mz++w777yVJGyyKTaJ2UtgU6ySsJfApoB0" +
            "5EQ+Thw/nXf8aO6pv09rLjDBHCkZ6ZmZ5eIcjrj4JBu8NpU1Onbsb+fR3Qd3bdx9EppL6pquW0RLzjhnnCdWrNeyVoXkpMwzCmGy" +
            "ZV6bCmB74Gj+np0bVh5yaZobFuT5j5uk+38AOI+v2v7cKuXqZNjgtekMUs7u3f/uWLFit+Z3EJLm/5EF0AAAHQBSz7ugfLU2Nnht" +
            "OhO0e83hQ+tWbQIAxiQgpQW0RSAHABGgAah+eYNavW3w2lSqtGfJ7iPLlp4CwJmUUiJUOBCImHQB6f0ade9gg9emUhIVlqw5tGbp" +
            "KQAKdKmXpCvGyAnUv6j1tTZ4bYo6bftu3c5VhwAokFokMEACTiT0bHNTVRu8NkWRVn26dds6JyCYXixwrac06XWG8yPO84H2vYeX" +
            "t8FrU3Ro7fRV27cBUKSuFynLIiBUqQA0UgZiv9KF1gPuSbLBa1PkpYWZP+zaATDuZXnwRgQRAOnBJiPiIAIBupS6B/FEZGnlISE1" +
            "0eKBK23w2hRR2j9/2pZ9LjAmC0EuI0LBtXhVEUzNqFIjs1xymhrnICZcJ0+dPJqTs3vXwdN6fv5JFwBw8utM6Hq5i5+pa4PXpkjR" +
            "3s0Tl2afBDEERC4xgsFU1aREJbFG/WZ10pMYV9MDqSlOa1rernVLN588efw0QBzekjNxF6q9NNgG7xncYQ+tWcFr1Kvd5iyYS/aO" +
            "ee8dPgEiCoRcxgguCSApM1mp0blN7USeEkyvOa79i77fn70HIKFr3ixcc9zweCUbvGeGVvw4aZ9LAwn1hptaxvhc1m+ZtPikJKIA" +
            "ylziTDoBiCoVk2t26dgg9N5XfrJy318SinR5aR6kfs5bTW3wngHaNfuFw2AgSEAvP6VPLM/lpyXvbAeR2xPBm+VyOAHEN6qc0K5L" +
            "0/BVBNunLV+/HQIuL8WDs87UTjZ4S52+eHkJeMFBWsnP+qRHrM7k+Pyl7+WCB7L7MiGdgNq6Trk2vWuWeKBfPlv+KxSr8EDCWXlC" +
            "Pxu8pUs5rz+fr2gmn1Lzz1kco6Lul999CgjdX6Fl8Nya3SrV7V0jQoPte/+Hn6C4LEMJV+qYm2zwliatevwbxrw2QCo39sYYnMi+" +
            "GYu+hYCfDY3A4QIanl+9/TkRHXDPzE+WQ7is6E1643obvKVHXz24ifscbBTndR/E3Dz2vL/gJ3By+SGXkQtodkm1dlFQo2z65M3D" +
            "VuYrXBnv9bPBW1o08dFjitPnN8U18PMYm8aB8T/87nOCAkAE0oDK1zVrFi1FwC+vfMEsR0PhqjKrvQ3e0hF3nx2X74ddCFenT6vE" +
            "lKz7yner/KHLACmROODSmq2jeUR8+/lcYYoqwtX4y7o2eEuBdo/4gpjm9zPXmk1vFkPTGPPhOn+BgUMD4uvd0b52apSHX/jgcovo" +
            "oDh7z4hWkJsdPWzSxpuWMGiBrsgY+sRnv7jK6X3iBIhJDYmpl19bsRR2kHM/v2OOyXtdYv6Ex2zOG21acc1GHtDuz7XWM+rHyCRW" +
            "PvbTCeK+vga6jkq1RnYsLT/x3Ns+NnkvQ+qcKMUH2Zy3gBYN2W+R1axfNSEpM0bOaW+/foy47sV2GdNcvH6Hh5qU3mOkzOQfedZS" +
            "58ceXmiDN6o0/+ps61FNWG1FSE+PiTl889xScOkl+JBw6vFNe91dqXSfZPqJLzy7mM5+nXSbDd4o0ryh2cJp2Wi9rBRIjIUp7Jzw" +
            "qssXuorTmdyl77DSf5i3jy3m7keRzDn64qjI2naiPQDArMFHLKYhTq7LbzGTa8iY+MQ/v2K05F6RPaRQfsKgN+ecAewi85WKegG2" +
            "dLb3bZvzRo2+uinHIjMIl+POV39/m7n3PdKoZpmfwfG3ns4X3uc0IZ2Oy3tfV/y9u3/9N6FBpO1tbR+8l9znBsnzZw+PiuAlbZLf" +
            "ZkGxfs+VJ0s5GYIKNqfM2WV9Bj/3BfPmQ1wAV00P5t6J5wig8XXfRvqZ+oB7NHUJY6Ixaxu8Un5d3oJdUtBhgZTyYc/SCzTdUsZn" +
            "8G41KMz7nAb0/SgvmHtHA4wTkPVZhB9qgSDyLGFPG7zRwW6WN3YHbpVSHujtAa+CXmV8Bs85oHordglN3j4Y1L0fxHGVQMyBtDkR" +
            "fqwbPEvIUWOJDd4o0Fwf7N56XEopV6Z6DmwKLi7TEzh4C8gqMhBjSHliY3A3/9mgYPYODMyN7IN9R5w86B0RhZn/57UN3w89YurI" +
            "mHAOn5QKAKf+8QhsLl6mYzC33/S2lzWYMZ1fNv/JIKPRZm5W3bPPp0W/RfbJWvXTmEeptd1WlUXeNjHEoiNj5Pzf6+4TuGaa2sqf" +
            "U4YnsGnot8LqkMF1rfL777cL8u6f3vXcK8XxPZF9tKxLPbuXjt2bbfBGmBYMybZgF/LJ59z/XuiJ+mKo3LbsTmDPsF+FJWSJhJZw" +
            "++IhQcdSfnzANCVKj4gaKaqe4nKjV6cN82zwRpZ+tfJdDnr+Cfe/d/xoiVhMTim7M3jkR6t2l8NVbfKEOkHf/c0U05TIXFUj7X3U" +
            "6uKC70Eqzr9s8EaUll110MJ3JT31UMEfefsKNjzSeJeyO4MxH1mxq2h0yTdDgr87d8YJ0/+I44JITzSlrQVfp23wRpJWXbnXKjPQ" +
            "k496Lm1xFrxVJisPKLMz+PYxawoc4Ux5+qvmIdy+8COrDwePfLxOkiciSMfubBu8kaMN1+zwknefMX2m86a74KmHk1RmfXkPPXia" +
            "dFPcdVWb9Ggotx9+11LnRzi7XxzxB6ye5mIFAvW+nTZ4I0Y7b96geLBLpD/1iHkt7w+Yx5jKSWV1Cq9u5CZ2mav9jNAyi/78Dbeo" +
            "KdTLK0f8AavVgwe8R/bZ4I0UHR7xm8l3SWiPjbJcPHrSc0UX55fVKeyYqnuOlYxrl04LTWbNnmiybSiuTpdG/gkzK5o84OjhiHf/" +
            "n/Uq+99X5lGHhPOhZ6wX5+R5RF4ts8xmKnvzKNNNvjt4XIhxjgt+YNL8RssNrhAF8GZ5NL1M/8fmvBGiRz4w49VIcY580Xox5zPN" +
            "fK/xlcvoFP7+Ib/gKYm5rnk9ROxmjyFTHSi0tldH4xnjPJyX42+b80aGXnpFeg7CpOSPeNXr6okjFpG3WUYZncMvhzxTYNp5L2WF" +
            "ePt3y001GWkpQ6Mi2ZPlX06b80aE3ntSIwt2b33N+/LSPI+uQTquKKuTWHDIlG1qjAl1fzj2soXxcr3FDVF5xujyxv8keL8cmU+a" +
            "R97NHzLJ5/r03AJhkmRSh7I6i83g7lAPpr7cKtS7P15vKoiZlnZfdJ7xH8sWxmPs0yijLOuGvz15cYg7B77pK0xuhuckBNURnYc4" +
            "dFqTzpNOKPEqibhwQutPFmzK3HXroFBvzh7nMvVkTGsVnXR4R494uLtEvA3ektPSa45bHBpcvcan+jT445AlVVz3apEeP+fQqQPr" +
            "lv95VIOuSRBniKvctEfDchXTwpMnSY+/LOSHmLTF/D6Zlvx4dJb6uAe8pCHJBm+J6c/rDpjYFa7W4/xSGnx+xHOKh2NQZEdfl73t" +
            "+8X/uJzeSVT3/vGhGtf9mhphOQ5z1xUdQ73nyAyXZxEI1Ld7dNZ6zzbPl6YnpNvgLSntvH2zle9Wf6WhX5OVKHDuJl1pEMGxl29f" +
            "/MVBDSDyOWuQ1E6emD075dq+nYL3YKvk3h8YuiSHwXhNh2U986koLfauQwVrTahQxQZvCenYvb9asKsnvdLDr8nuvy3ukLUittkd" +
            "+H3F+/sAxiEDlIggMFDum+OHXNU32A4v+sYwUsjAyQGLov2f55uMl2hItJKQ/uP5SG3wRoBGzbacU0AvXe7fZPaOApGXgCEREnnX" +
            "Lvx+DqDoUgbOOCkhQcQw7bOhNwcZBtEzwwAvhf4S315vupORXvGeaK32DsvhoWJtG7wlo+cmcbOoLnO9cEeANj+ftHClyISv/TLv" +
            "mzVgXCtaTy+hQTgnL3j0+qA6zRjwqiQJSOSFupt/7TTfO+l31IzSaq/51jSjIBq5Cv9TkcLvxDGPtpEUjArYqJcnmpio3LIIjLp4" +
            "WC1AERScDkGFuPlwUP0eaQUBgFGTjaE90NPcxC6jKpujtdxfgpsh2FEIH/5PgXdGohd2RwZsNKeiR1DjuOJYiQfdfEdNQPXT0BMR" +
            "Y8SIMSJvWHOGnruC6vr7JAgCOPoeDeWJdnSwBPsLvBy19X7GwgbiJ9vgLQl9k2aRkhRcH7jVXWYjgaklHfPYqCbwyWYDEGOMMWaA" +
            "tuAP8zJT0HFHUL3PSgNnjCm4LSeEZxrNTOwyVntTtNb7r/oWNtD8Lxu8JaAlVS3YFeh9IHCzweR5tRwlTeD1cWuC4s11GTeAKuIS" +
            "EtKyMlMS41UGgFkBrqLDvuBylHU17mUhiDdbO3h9w69Fj1mAmVLDwCgM8N85sG0ZsddqnGg6pmLAZuvXmyc6rUPJtLz7Hvz6b05O" +
            "L54LDVAT4xp0bFtDheBS01y5G+au/jsPlhJQ+crvN88IRuPb9fM5ow+6nFQvhADnr383M2JyV91e0VrwnI9AZghbVLJb/1f4bval" +
            "Fn7DkTG3kHZjyMIunirRkB/WA7yOaUwQkFaz94Q1O72F1ON7llxRBRbXFRJ4PMhRDvw17+25+4J/qi0dycp4R0dtxX93eFaSodJc" +
            "O1dZ+HSXBUecqW8X1m6YmbNOYEYJBjxwowJulQVIIfA6/b4tJAHe9utSLOjllLk4OgvxpiUpH6cm66K24sOsuoZu0gZv2PSsBbtM" +
            "8EL5zdHeHgbNUGdF+AOu6gDOrWxXYYjr+NieIm75uqXX5tAqOxoLsb0DcQvjfSFqK76unKlF4RhqgzdsepsLZp6Y6H+FNvwomQoa" +
            "KjQs/AGnVodihS4XcPR8s5ibdvUy0UtceT4aKzHBS03WfE3Ulvx+U4PCUWWRDd5w6YsEi4JX4MbCW46ySg0Twh7wEdVL2iUFOP/N" +
            "4m87dK4pOQg03Rf5ldjR0qLWEHguakv+RznT+UigS1TG+E9EUiy/6wSZHg2uns8X3vSQGUzuSqse5nh5N73g5C5rCjFn62c/C6Ku" +
            "Sfm3GnnKkLj4pgmRX4pfVpt+vMLV6tKorfkb/5qhzVp8/+gM8h/gu7u7ecmS9YrYKn+s5OEXApeHmWz5+CAvswQpSB0erCXgQ5Nf" +
            "ReOUs7edlfHSqKit+VflPOIXOGoctDlvuJ5ki01PMq4nvF5EOq8tBxTTlaRecljD5d7wqWpxNufMee7M14NNGTVgsF7woWm0dkqk" +
            "l2LJMrIUZG9+XdTW/Nl/TMYrlcsrRGWQ/wB4n55m8SQDH39hEW23ewRVcsaHl6Ms77ov1HyLwlaLu3/KBUHfnTTUI7foIufnCC/F" +
            "4dHMsxQkWd860VrzR1eZiaiYnnR7lIY564WGNxVzpyTOirSGrm5gkRo67wxrvMugklVkqD87pNsP9TMrudAFeZFdi1mmBQYCzXZH" +
            "a82/S7WorBm7K0rDnPWc96v/ucwNjGuPjCiq8cZNwpQamtUIZ7yhnytOM5kHd3b7ckBI95fv5/l+NLkishWnc18yczWQzvpUi9Ka" +
            "576YYyZcZzI9WiU4z3bwrnowj1tC1gY+UGTrnWaKFxfCwu6DU4XLkq/ZNeTThiH2UCnOkwtfZP8R0cX4aY1FFNfr3xOtRX9ioYld" +
            "IvlwQxu84VD2o5us3jgtny/SgWXXXI9vDNfr9wxjvPfGMzPbM9fUB6aVD7WLRm2kWUPnRERXY/RpjyRKOh8UrSRsr79p5oEDaY2u" +
            "hA3esA5rcxXNxG6lcUXzgPU/e9QSDM3DSBS+/JkTphqVa8kvjA69j1qdPC8l9ACfImmO6TAHpte8M0pr/sOLOixpg9UXqtrgDYde" +
            "Gqd4NnGul3uza9HNj+qWSu9hxFwduX+nma9aaGmvjgznoct7ZBeJfcciuBqv5JiMV/LrKkZnzbc9etCSs5q7BvaADd4waOoopplK" +
            "MseYYuxJ2Z9bzGtZYaTlHfWT1VM2442bSvhKIpuR+bt15r9Jr3ZrdNY8Z8Qf5gcMplV/MMUGbxi04H6nmQuS6cNuK6b9zvme5hwN" +
            "Q7dofjzdElYvk1++JrzHdljixf/9N4Ki6BHPMYrAbo+O3QAjvlUs3vecjWoNG7yh084HD1ssa67zHyiWaZxmJs8LfVPd8vI/Zs5f" +
            "Jh8KN2moA5IKnuLfyKUT/3K5pfiKrHJNdBb9tg+t2FWcF18KG7xh0MMrhOWwVmt0sef+OZa0ifHdQh5v7ArV8q3c9L9IvJLTkate" +
            "NvWIKfGSvKtKVNZ82GSLzADhbPRcug3eMOiej4UFS+kTiy1QtvUTSE/xtdoDQx1v0cdmAW7V1euFsB/cmryJUaSWY86vFsar17sq" +
            "Kmt+11uqxZmO6ekvNoEN3tDphde5eViT8a8VX9PnaLbptIK0UDnTgReOeY57Ir/5hPATxPwLsyBG5LIDf3ZQmN4GcmT1aKz57eMt" +
            "1kUQw139YIM3dPrkWYsLCmHktcXfMtdpKdnaKdQBf/7eYw1hMu3xEqSu083Mu0hIjJSqYR5Z8vHW6x2NNb95kmLhu8Rdl98HG7yh" +
            "04YnTpDFWtD7geJvOTDDU9WMySrXhzjg7tEm22bawMtK8OwnLCkkk5IjtCDzDli9DYZHIy3k0HcVSx1kCFen15Nt8IZOfz+w0XpY" +
            "qzM2tfh7/jFr4xJSGoc44rIVHtOacLUuUb7bfZbnyMiKzIIs/pwsLs1No5Cr4cigqYpLtyoamk2rCBu8odN9cxTLu8r4sFEQ9yz4" +
            "p4B3ko5QlZPZb3v8tZgWf3dJDKJb15oKN1ROjcyCLNxjkXj1WyLvKbNm0GfCi+86q79bGzZ4wzisvW26dhGUNzoHc9NMsySfnj40" +
            "xBF3/mQa59D9+pI8/JY1ZD57hFJbr/7I4nLhahj5JP5fD/pJaLpVZsh6qx1s8IZxOBlrHtYgtGFB1XY8tN2yWyc3D3HIb057aqK5" +
            "0h4q0dMfOOGJRIpY+aeFm622v2taRHrFx1+7xZvvutJe7gsbvKHTzlFHzIILirPng0HdtS7PUnWpWogaqiOzPIn6iXXsUaLH32VK" +
            "DS5RKyIrsvEdZlF5N4h0JfDcB+/KYy5v7I65DjZ4Q6eckcssrl3Ouq8GZ8T/MMeUGuJuDHG7PrrX1DQkP1Kix9/8jZlNXNaJTAXD" +
            "+RssEWWyf4T3879uelmFtbqRcKWMuRE2eMOgx75QTdcuvfykICWANTDrV6mhloZacdJz2EPjriV6/O0rmSk9N4xIVYGtE6yMt3aE" +
            "DQefDLIGPgFQXFmvlQp2z76aFG9PNK20jMRj5wV5pMm1aFerhKqf/P6U+0DE9PgSBmyt8dTRAiEtIkvy41+WqBzZs0sklztv7OgT" +
            "wqvUhuKsPO5S2OANg/54WuNmHI5zyN1B3vfpXvKUAKLBIQbI5Kw1/ceTSsZ4N0+xiLxqRFRa+940Q5O4VjOi7mQ/vfI1cZc3dutO" +
            "Og82eMOgIyP2csthrf1zwd64TDNj3RyhGk+dx81/1y+ZQXf3X6bUoNUfEIk1mf0nt/hCtu8WweV+buJeoVsdiUjJb/pBG9jgDYfu" +
            "WGqJt3TWeydY95r9Bywx4elhO9WQZP0zSrQLzzSziTOtWiTKbx54g6TJeCvfErnFXvbUt1C8RAbG8ru+Wx82eMOhUZ9b3CC1rPHN" +
            "guZO28yYC1wYquX/tMl8lJIFDuz51HwOjUVEHztnu+l1QbJ55CzDz07ew+GFXeGSNzxTBTZ4w9og3zClO4J4JPjt/4eTBSyEwELe" +
            "rE9pbr5NulKyWnnf5lmkhnrXR2BNssfoZInMGxmptf7l4aWal2ECxF3Jjz5Ymu/7bALv5ofzrHE/V4TwokynHEgR8sZvzYBeIt3j" +
            "vjdhii+IiNQwZ4epRiFqEiEDxd6xU44y75MaI1eNNy+GDd7weMyNm60JRjqMDf7WWRs98QtM6xJyqpwEAUvMfAnou0Mml9QSr4jE" +
            "qrx+2sxFoZcbHpGVzp07aiu8fBkA4UL3CY1ggzc8uudXi8uqq860EMJjF2R73jDRpSFnkjHTrkOWBLw5L+ebz6FXj0SmmU+2WiRe" +
            "vcHASCz0kpfmOhm82C4p+eVuejwdNnjDozc+M+N+iJLHhHLqOooCGxRJGXrez6zWO42RJbkOlWAKn+0yPeilOC81AqvypilJkaaO" +
            "iAR0Z75zklnyOQEAl/kNnhhc+u/8bMlkuqiypcqNQEg5v1fU97hvMVRfGUbNC9VdipXY+PCncLyB6UXGkbkhAqsyJ8tMUM7Q7HiJ" +
            "O/z1kVQw7hMWqoJf8ucZeOdnC+fdcs9+U+WoOC8J6VT99WZuOsNc3ir00bs1X2GwbtI3hj+HyXuYlfFGQoCceMRkvKARJeXlS+ZP" +
            "3k9c132Oq/m1Rt59Jl76WQLe4/euNtORC2e7CSF5BRwk8xXLxmEMn/bgFeAaAOLhW3S3vXXC8g2p90dCn7XSIpbKJpeUsLc5M3eQ" +
            "4tK8f1WcdMWIzmfmtZ8dQsPjZClkTlV+Ca28UyfPN0yUNCesB3gUUDhTkbU57Dncp5ichLFBkViW66113fBOifr65e46AerXC44m" +
            "752pt352gPebZEvqfkFjQ7t7HLdUDLsiJ7xHeCUVAByTw57D4sqmxEtM/SUCy7K4mnkOYNRgV0mOFDcHgi7joLvWnbHXflaIDevv" +
            "sVgnhPPae0K7/bDmETkY2oeZ1PDe9st+2NPhsj5hT+K1/aaWmmlDIuG4+PkeS5euEiQamfbFip1QXU4fDSFpuOi2fmfuvZ8N4D0y" +
            "fKt5WBPOc14OEbtrTC9EJ68U7lN07Xp1Xr3wJ/HaHGtihcRI1M9ZOseSS0KvHm7Y5dH3vlmbA0XP94Wurld67IpM2OAtCb2ywHSH" +
            "5lq1F0JM3rlsocW81q59+M9RoQRZQ9dPOCWkhUu2j8C6fL3FPMQy14jwjpJbn1u64zQUPQDXTbx+eP0z+uLPAvDOGGeJ0AKNDHXD" +
            "3f63h29z/Zy6Z2YSb2w2Nw/mqnl1BLpcOctSs1arFU6Jjb1Lx23fCxJ+0GUuJPZ8tP0ZfvOxD96V95oaJmKum0L2m9pkVb2knZlJ" +
            "jH/XlE7B8XgkdLzfbDQZL3feFLJ/5YHDM6bl/AvGNJfPOY279KQWD118xl99zIN3300HhaVWVa9XQ+1g+TxTanBWbndGJrHqVd3M" +
            "DCmc510YgT7XfUKWdakVojtZzo4/3/jrX4CRt/8NQMLpim959+Ay8O5jHrzPrLa4QWrVx4ac223zNg/4ud651xmZxMvbTaGBkHx3" +
            "JJJ8/bDeIoho14b0Va7Y/dmXJyQxwAe5IOFyJrS/fFiZePexDt4Pp1pSmUI+0DR01k1mvWFUOSOTGD3DEk0jnEMHRKDPzVOt8e61" +
            "gq9+jN+3rXn/CMClv4scKU5n4rl9by8jLz/GwfvLQycsiYy0W+8KuYc9X0tTUeY4I8e1JS+ZOINwNrotEp3+tMrKePsGa79dtHHz" +
            "Z3sAIXXdz7mTcWd+Ut/eN5aZtx/b4N1990FL8SitSxg1+7YtNUsAuVr2PwOTyH38mOUDROoTTSPQ6c53mcW5uVJwjHf21q3f7AeE" +
            "1DV/t2TOnHrmwB5Xl6HXH9vgfXG1mdmJydRnw7COHXCaGc1RrdoZmMSDPwpL0T1n34hUO/3jd0tUSX7n4jUDf/64e9f8PECBr3IB" +
            "AIGRS6txdZe+Zer1xzR4351iFgkkkT+qRxh9LDYDdzScCey+Mtl0oodwNnwsEp0eHG8pn+LKLCaDzeGFS46sXwtAgeb0v0xEmoYu" +
            "V7TrVMbefyyD97uHT5p7o8i/7d4w+lg125InofJFpT+J30aTtSJw2gsRyZLz18+wfBCti9jrD/3x465DG48DTOh6QOQCOspddVHL" +
            "WmUOADEM3h2jsq0uDZ1GhdPJP4dMH1q9Yekryg7ca6l0SKQNDlPTsG3Byt0uV1y9Rh1bAPh7NCz5HxIL853ZPG/xsdw9RwAI0n19" +
            "FwCAGHQdSqPhLRonlUEExDB4Ry+znKf1pMfCUnP9QhbBLqX0J3H7UqtpzdUirC8Q0986dMiolZmQlZp57hUbFkiL+qKFn1Y2z3Vy" +
            "5dy1J3L3nwLAmdRdCIxcDfHlLry+Vs2yiYDYBe9ki0WVuP5EWFv+7g9lwaZNrrjupT6J4V9ZD2ta5ffCMU/k3vHFSYAxkNRP7NqF" +
            "n9467bKUAI+3hgznndCOr/l9yXEtJxdu4OpaQOSSS4Oa3vTOVjXLLARiFrw/PqBZxbq7wiv5lbvXw3mZVmtAaU/inXfMFD8gyHvD" +
            "ShY1cgYXUkqXgTmS2n7LReaqdQsAZP9zkrLXb/pzc77z35MAwIikrgUCLohD06BWrTC4f1pSGcZArIJ3/6N51pR6ncKsA7HhtCVD" +
            "TaZftpG/T512SqkLVSkfjUksfuakl9BwcVhZ8Ca+r3q0W1ICIC5Nq66G3RPOPbjpr91b86Qz3+XmqoCUeuDuiJPTBVY/6+JrqpRx" +
            "EMQqeF+36DG5lvxoeMWjcqc4CwJ2SYfpnHrg8FHt9LF9h/OOHP1H01wJScl1mlWp0TTCc9g+crcXdptNCKvo3nqS3vzT60+Jfx5R" +
            "3QXSCAwkC8ctwBmcLihNK7a/rlbZB0GMgvfDVyxndIhRYSrP/15tbq9alfsA7N536OSBTbvX7/N/v3XvG5QRyTkcunWlxaWByfJv" +
            "hvUFHt5ZXJYe5irIoCaLasoY0zQN5VpXaXNVlZhAQWyC9/f7NI8LIXFtaLhh4ntOWjgUli7N2/bn+sPGmxQFacckQJAE2nrHkg8j" +
            "OIe8O39ULdop7nw4vLTPcQnFVYaXKDaFGmNMOnWgfovMjpekxQoMYhO8o7Kt6SAbhW2U+ijX8w3o2H+je+eUElL6W/c5m3llBM2j" +
            "z8xSLNh1nL4mzOyjyTUlKx68RQKX4NSB1B71srp1iCUYxCR4H/2RW6piJ7wYbp3Q3d9KM0QRkjhJKQMewAkAkzw+cnMYP45bBlJO" +
            "nzcm3J7aJ+YzPZwbCWBEuqYD6V1aptTvnhxjOIhF8M54WVqKpfJnwg2+/uX53cyLK7kCghaGw6/mxPDIVQqZ++RpC+KEs+27YUdv" +
            "Xjb3XdUVUnZKKpiUpgGo3bltUvWWmTEIBJIx98h/Ddxk1TRcNSOMPo6tXr4mb90uKnxLJZB7dQxcUMbFFw2K2BxWD9rKrdaJGtNL" +
            "kKfh4LBZ4DIY+JJZtUgCoMQO3esmV66TjNikGATvkI+s2K05N1RPlj8WrDj694GDGsD1gLMnMhRKxgiCVWzeqnZ5R3K9yOnrtw9c" +
            "a1GSMSSMu74k3R0b/9oxEBWbHdiDcCZ4xbZNWyYlVKuMGKbYA++zT5BuCg1xn4UQrJh7cs2sdfmHD7gAEKcAdlEiAgw1KI9TlKrN" +
            "mjfJYMnpGZGdwqH+v1uVZMw16ukS9rh22gd/nwIYihF+FUWlxKatmtZWkzLTEOsUc+D99toc01VVaC8GWcHj+Il/l/yw5t/cYwCI" +
            "MSn9mS4ZPlQAyiWqVZs0bl1eKVcxGlM4dtV8C3ZJOIdMK3mnW9e+s/bEcV89gjUbKbEuzZvUqayoyek4OyjWwHt40GKLH6Sr/wep" +
            "xd+TffyfJZ9vdP19Cm6LfqA5c6bpAMqlx5Vv26V5iiM1alP4e+gXilkjnYTzkq8i0/G+zV/9sCUfFu9g438F8q7js744qyjWwDvs" +
            "LWvQWrUvi8sEfejgP2s+Xes86QLAqHATE9OBylmJjc7tlJ4a5Snc8IG1BJRw9fwkcpxw3vWHPHAlmVTzyEFrurI6XzU+q8AbY6qy" +
            "MW9Z8h5S8htFYvfI5ryNc5afcEoQGBVh0QdIr12/4cAWpeHQe88H3Au7HT6I4C6+8pDn2yZKf+qaVQ8u84BZ59sem3V2sd6YysP7" +
            "a2VL4R0VDxbeMmfJp2/0TzQEP84YBVIpWPgu1VlcSlN4iDFm5R0N10Sw81VNzIS8Km6XUq6obv5C3DFenk0UU+A9fr5lp1DQfmch" +
            "7VZ/+PrVFQFAcM7IH7iMK6r1V+J4v7RSuHthl6Py95Hs/VWopiydMkNKKSfC/HI5sn61wXuGaDjM5P2cKi8K1GbX1OdHNAEAITgV" +
            "AlwAUBLMwn+MUlaVzgxeiidmZfjlpkay9+3nmGxWwZXGj7dYCnQKdMk+i8AbSzLvF+PMgqHEHI/4Re38vfCP3LW/OQsJyyIQA1zQ" +
            "kNCpZUbtzz9lZsG+7lVLZQavP3nSYlhjwFPXRLL71T+bveuK20ntmRUrPb9q4vdxT9oHtjNAe56wWJCEs7dPaqelc/ceWH4EIDVA" +
            "dAsBRNB0ILNb+4yKLaoBi2GCF/1LxbT/9uNW7BJzPXZvJLs/+om50SjObpcZ/6rw+GUenZKU+mtNL7fBW/p0z1qLH6Sz/kuWSwe+" +
            "/fXQ5m0AFNK1/IBHM12Cyl/cNblCI8NcdnyjRdXAapTGBN59KM+KXeEc/kxE+9/4mRnvrlO3Ak+f/o895VHRaCL3iaYNzxr0xoyA" +
            "86pFdmM80VOXKW/BHee1SgTAVOHn2EqMMUYAqcn9p/24zNLdd5U9BdoZmv1VChOYlmZlFaTg1ogfCYTJk1qZp9nci73OubfZB7bS" +
            "pjXVLEcdjguMX3eO697c0CsoPMDZjDMAlJja5Y3f1hz17m+U5U3TY6WB3QxwL+wOjfAA61IsegWyfhmLM8hS6Stukn1gK13KuWuP" +
            "NYl0k8nIObl35sJjh04BjOvS5cdyjbDE1LgK/fpkpPo7yx6D+T5lKdQF+WjEUetZTeRfPSXCI3ydy6VngWpa86Se89RwLj1i76nH" +
            "GnY7O6SGWAHvUz+bwRMk0Sn/0/f/PHEUgICu+5rOGCOXBiSWT+h8VZ3EgGexves8DljMmRL9eMOPhh+1OEESz79qeqTPsxPM8yxR" +
            "c68MEMOWf+CxvGnKkZebpZ0d6I2NDWJeJrOKBZSQ7ABAnPspcokbVVBrtb7o/T15hW/icR4dsMDAI9F+/g985d3LIj7ER4pnRhzl" +
            "f/QRuup5ib1P2zJv6dHO1n5bBLEARl+mKAQgtVPvh/8suscnTVuUiuej/fxTveRdKOiXG+kh8lqbQ3D08IN2kqXALVc+sWXeUqMH" +
            "VgqXj/rL382GM8rXgcZ1snr3LTboYZ+ZKUdHtP1b333guFe0pbPfBxGPvPlls8d/jGlJfqn1Bm96ziNVSDgfa1nPFhtKh8bHK8Xk" +
            "JnALC+l9bntudTA9/l7Hw6c4GqyI7uO/meS1b6i45HjkB+ltZbwt/K8f7W15CBFxVYfNeQtjKqNPsaLcjslI9dKga3qH3kFytPXb" +
            "zLS8WrfWUX38sY//wy37hprf9/3UiA+ybK25HNJxvX+D9CfXHLbYKj5s/FDsM94YAO9vN+0SrkKBS4ycmoZu3dK7hFBN9BC4aRuu" +
            "GNXHf/5Zq00Yan7f9zIiP8qYQ9wsoJwaKMy589P3ePI7SJ09UedyG7zRpg0zpu8oBLvk9leIu7B7hY41Q+n02DKz0LsrrmY0n/+R" +
            "V/OtNmElv//bWZEfZf1SC+PlgwOq/m77bYowHdNPj2oR+2JvmRZq9j5/efNCPjBihmdslWHTvg9Z0/VDisdEIdBhexRncA+R1a6m" +
            "Rkktdwv3LBKj+ELE/m21LToPgUG2zBs92vnpT/vX6OABEtkwADq4UndIi4qtwuj6cK6lflU0K4Xc9B6D1Rcn/7LJ0VBtHF6qmS9S" +
            "9i1kQrUnDvrbEhT06f1jYpzxllXw7v1i9t6d+SDFP7kCI6kDcQktbmyYHmaWsr2ml7qO6HlD/n3bDGsmBcadgydGJTvN+M0W9052" +
            "W2Fj9H7kEVagUNMZe73+rTZ4I/7Oc35+f8uhU4DwLwvGSdeBpKQ2NzZNDRt1++ZLs+plxc7RmkfujbOsOcoZdw7+KDoLtvi0Zych" +
            "2bZwl8dbf/jB01AXrmdi3cmhrMkxxzZ/2rNSIgARwPQrOICseoPnFWH4DYIWOjycV8GF0ZrJkUsgLFNgHNdGaaRJCR5jI3FMKaLl" +
            "qipeYu85B22ZN2J0ZP+Od387cRLgCFBdSWguVK7Q+NYmJVU1/XPaUoMnWua1g9d9b8ktAkba7ROiNNTPJzxpqkmv1aaIli0nX3nS" +
            "Y4lzKT/fP9UWGyJCxzbt+GjxCQ3EAmURAzGX0rLO7ZEoN7XcYyklTTSJzmx23bDQil2u475onY/mLiAz86DzliIndNHw582sLS51" +
            "WtobtthQclow7cp4AIHcbdzYxTmvRMadZXtLi6Ks+daoTGdTO1hN2hyOp6K2dHdbA97TFxTdeH8PSwg24zyWMzmUDfD+NPnGBAAB" +
            "kyx4ZLmhkfLEWhFvEXnPi8qE1rQxAQWAI3ls1Bbvj4ZmnISK4cU+mtU7klOlBbbMWwL6c9G2z/YCiq7rhXswMK1PxCIP9ptp8HVE" +
            "JfRyyS0brAUnhCvzpRujtn4LN5opnrSEnsU1bz7hGtOUrPEDD3xewxYbwqOct4a1BqCIot3GGNWKXFqkuzwnbob0L6Iwqa9qW7Zm" +
            "QKD89Oit4PZu5OFACq7OKf6OV6yrreCivFjlvGcWvN/c3YcBQi2mnA1IFKkACo221raIvK2PRkFzVd7rHKygxqworuFHVikAk4O4" +
            "I/cy67elYIgtNoRM26euXHYAzKw9amKVfDJ8c9c9QyM27okDFi6fEnlN2QvP/Wv1JFKc9d/qGb1VPPatmbZKuHpdHMQtya9sX2VR" +
            "OSjTq71gq8pCounT9/wJKHAFyBHiGyXBXc1GRm7krS7yKMpYq4hP7P7XXRb3XRLOlm+3jeI6Lv/U6ix8TqVg7qnx7qU7PWKv1NjY" +
            "WjFqJz4j/H7Nja1TAab4JwnhnAC1WpcMk5+AuPpxBAe/0pJtpMIvkZ7atbCmgSQFnTZFdSnv98o0sjHIu75Iszi7MZSfY8u8Qfo5" +
            "Tm5fBYDwP6NxToCj8oUzd/zezGLGVPBIBIffVckDXo4mEQ6EzO4Lzrxk9d77o7qYK9JN7WIoOXieIYv1naPuMhu8QbzdNTdXigOY" +
            "f2YmJhggqnd4a3eelKOFNeCqbSQ9bv9Mt4D3/MjOblcPWHcTxtHvWHTX8zUzCRanGguDv/FS66FNoNU2G7zF0L655yYDxLm/OkEA" +
            "qNnxmT1SSim/jTP17owlRfSwPk4t4FVE6usRnd7qtl5mNUa4IcoLurO2uVBKSO7lh7pa0EsKuh+0wVsUHf6onQIw7sd0uUpA+S43" +
            "F+RaONrHcpBU+RMRfYpeFpG3/LpI9vxDI1+T8H3RXtLvhMeaziglJG3y7paWRSYVFx22wVs4Lb0ooOsCCQXg7QbPNlu+aGEKAh33" +
            "RfQLqmEJeq8TyZicaZW8dDcCSa9Ge0lzLjIzrgl0Du3mldWtmVBU9Dtug7dQJlEeSoAcNyoD6g4ds9fSclE588DOKCOyNrDVFS0i" +
            "70UR7Hh0ko9posI7UV/TlQkeqYFY3LMh3v1ZqrXGgIKrbfAWxndreLmqFMgLAO/3yBLvppb8GSQcT0b2OZ5TTJHX8X7k+n0IXhmd" +
            "VNT9OvqLeoe5kQnUDlmvMYZbRLgoJAw+a8A7FI5AcRFV7pviu1uN8qoA0ibCotg5VseGyKlgbwPzxm7bP6K/pnsqeiZDjN8Yegf3" +
            "WmM9iONeG7wBlUjdiHu753ICur/mr9xZYG6F4JQ+N8JSYiPP5s5QdU+Ees2+yivih1R02VIKizrBYUkMWWlDGD1cbd0OidETMQXe" +
            "0jIPnzrlbQImDerQC9oECNJ+8qTH3klgd/aJ7HOsyylwmyCga4RqAO2+fa41aoJEfu93qpfCon5w2pLPpGGjMHoYd2yeJ4IIkvC8" +
            "8qhtHvanIRZ3f8ZAFZ9YWMhOxi1F71ocivBjPOSREolFKtHnL+1hrUnICYMPlcaSfm+aWxglhidi7+9mVe9xcrwaQ5y31MD7vsqN" +
            "nZVxAm82ZX3gZvNTTfGCs4yIux6c65EaiBJXRUZFVt3HezduVOks6UWWpUK9MLV+O9tan54jcYwNXn8aBjAuBAccTacXprrN7W7q" +
            "m4gj4iJYXmuLyFs7Ilbn5xO95F2BjFIKC9tSy/wQGXsp3G7WNbKq+DjiX7LBG+AtV2MAkNDsvcKZxEhrvSq0jbjJcnEVi30tIrbb" +
            "4SDvIj91fiil9byPW6xrqRvD7uenWt7ojXvJBq8/bX24TauWnT8oIlDlh4oW8wTPXBrxR7jfVOpzRMDP8sjVEN5eZC3XltJq5nUw" +
            "93tOJSmuNq+SN3odz9vgDQMKPbzswlFYw4s9AxDjJReo/+rt7UXG0GtfaS3Wm4nMtK7RwpJ0NT3Dil5G6pOxAV5WljQfLy4STjOk" +
            "pcM1ER8gL89SiqJGiSOAFg+ZL1y6JbGIftXMyqW1WPP/9WTbJdmxRJXkrn4l02XKPjo5n37AVpWFSD+UN62VTFT6PQrKpcoWr5y7" +
            "Strb59V8PHHiHyy9xVpUwyO9k8AHJdWYeJUrYiw2LMVliPPueeqwJ58CuOv29pEfYvEBsxQFOpaws0k37/EKtHRlvfFS6a3WrF0e" +
            "xgs9q2kJexvyapYlw68u+eTr/i77jLcMgXfsz2ZIq3Ced3MUhtgpPRVONVbC7PrP3X3cq06Ks+bUm0tvsXYtt7B8/aY2Je1v6Jg0" +
            "lyU/ta58eOMxG7xB04IPTD7GZKUnoyA8/n3UI/JyvVG1kgUJP6Z515po9ckFpbhas5eaGXk1HoHsg0PHVbSi16l8ds0BG7zB+gc8" +
            "dNxTOhek3XBOFMb4bY1ZRwV9G5Wgp0PXvyIs+foZOS+Y2a40l2u5bhrR9X5tItDjkLFZFvTCqc4dvNUGb3A0frmZM1fRzrsnGmP8" +
            "vt9SwKpxCTpaOXiK0K1qBnbXh/VLc7W+nmNmNSWcF5H6Qle9U92K3nz1p0E/2eANhn6abGKXaxUeyYrGINmm+6tGSeH3M2vQQqGZ" +
            "2BVa8uvjypfqcq04LjwCkKthx8h02m9STZfFzyFfWT3kPRu8QWgahuV4hAYifWCvqIxiFhxmeuO6YXfz1vXbuWaKOMJV4aM7S3e5" +
            "NnxFpl5GDoxURp4+HzVyWnzMnGLf3Y/b4C2WJq7nFi1Z52ejMsgvK2BKDd2ah9vNqHv+tWCXMVeDr/uW8nL9scqUf1wJzSPWb6eZ" +
            "rZwWLyMXP/XMTcdt8BZNP77FpKVm+YMZURll2U6Lljdcxnvgxmd1Mo9qHFrPr9uV8nL9vcj8t9B7R/DTaT6ri9PirKFBvHfZnzZ4" +
            "iwTE3TmebZBIXto/OsPkmFYkDSlhnvKvfl9IzSLu4uaZpV4GdeXH5ucj0Sopgl3X/Ly302Js0zWxcOAMG7xF0BubTaGBac2iZafa" +
            "5VGUca1WeMqGrwYtsh7VFFfi029nlvp6rTnlsbUIV4tBEe27wmdX65qJXqnxrdf8L6eMorcMmKjnpZsusYzRlCgNs7Khh6UoGBxW" +
            "F2+X83I8V5D+YfE35ebkRTb3+OZmZEk1cnPEF+rxcl6hIUzg0hVl0rehDNSkOPjQMdO2RtrgoVEa50+TvxPCMq898wSsFmHmrDBh" +
            "oK/aJOdYzoncEwBcJ09rMv/06dMaGIhxLkjExycoBPCk1OS0ilXCnciOdeZEXCk9Ir5QTzX43y4zLBO6VGatePDOMsh4ywB4J24w" +
            "VbxMr/Z0tMbJ0R2nPSJvGGrZHaOmc4tVDUxv9nYHAEDe3r1Hj+S6cOLo38eOHT3+ryy2r7iU9CqVU5KUtHr1Qz85fkselZ9wthkS" +
            "+ZW6usbdq1SnZxbSKXYN2zCyjg1eP/puvNMjwRFzPVY3WgPt8Yi8TKsSekb0RQ8us1rVQFK5LOOdQ4e1U//mHTiYc9K6qMxzmoLp" +
            "QOz5D6R26tShvwAAWbVqpSV16VghhAfZON3TJ3RE5bTYZebIOYxpFp0Zjf/tnmttmdeHjvfyKggSveIem9t5RF6Bi0NOKj2lMryz" +
            "YRPU+nXKmXxYUVVVEYJzRsUuOjHGhaKo7koymV0vHb4k6CeZZeZ4Yqj0XZSCWu5VvfOoKEi4razl8D3j4B2tmjYdRpnROxl8a6aX" +
            "URFyyNeLiV6HGCtmFUVwFq7WhglFVQCgdq+7Ngf3tVsyQyroErX1+qiyV3geBNB0sg1eKy0s75W//83ojfSRJV4Rj4Z27+FbGAUQ" +
            "sBiniOx+TCgcQP1+vwXxLNszYEm8fVf0Fmx1V6/AaDCB+MHrbPCaaqRLvUIu+x+P3lDPWzI2ZIWWNnXHJd5p9KJBXOFA1q3Fl4Wb" +
            "FmdJUFb9zyi+nP0jyvkx3yovHbfB66ZxQrUIDRkLozfS0UstIm/nvaHcur0beGkYc7gAztld3NP0NLcqgfbRfT1fVvdhvhy8/UIb" +
            "vFJKKZdWMNXtpIjXojjUb5me3VbBFSHtDpdDhCMeEDHGOefCJM45Z4xRYfXBuYoLi+Fs+6qYfp3keDHKL2hTH+5VqgCcodwNq+wA" +
            "TABvHrI4kzl7RVMXk53tCViUoTk2vPu50GXQiGVcCEVRFIWT1HVN0zSXSZqmabquS5DRRvioJjSXmDuu6AEW55DHhUlmXBnlF1R/" +
            "7osVnFaRSZP83/e7P1k2nHXOqJ538jQz5JJrWSPSoziWGU7IXI4WIdy4/3XpW5EzIJcFEaRmhbmqKuWEUAUjznRIHVLTnKfzXa5/" +
            "8y09CgbdM4IuaFvRI33wryV0rlbNqL+j+1s9vgQWe5vUGOU99d7IXs3+2+Dd9ILFt5CxYX2iOdhii7WgVigBi8fMRCUBOS0RQToL" +
            "0OdISktPTopncCSnpSXGZzniEuI5VK5B16We7zz57z+n8rNP5OaezJf5/xzPzjlm2JsV0g1nNZlftJlwq8XCF39TKbylni3fmHjY" +
            "6kmng9iee+vddUGD/zJ4nzUL4EI420a1/u1mE7xMqxpKmgNR2BIxRoR8YwZK+UpV0hMFS6+cVqlijaD73rf30P69/zr3bt96EoBC" +
            "kulK0c7Be09b7Evx55TGa8p4qsO4eVbmC6kxtmVE6yHnN/3PgvfdaRZHSD3tf5WiOVjuXjL5pyOUOxP9+C6BiEjXdADxdSrWqKKI" +
            "qpWqhsOHqridc1Zv2n1syx97AODWokuELzsOU+JomFE6b+qizh+8uc3Lr0PXGVu5smW//q3/m+Dd/yKZYWtMu3JgVEfLzS/IxkMa" +
            "aodyZ7WLp5APcOECgOrt6lfklWtlVSn507VsCeSuXZ9/lKoVExax/WTBw5BUrksrpXeVek/XDyboQpNW+HK2evXnPXr3/y+C95Gt" +
            "FsbrqnNfdEdb7nGwJj2jZ0i33vXxaaFJEAAiSB1Aetc2NR0160X0gJlyTjBCwD+efA2ki1IMP2rbtvubi8GlmVsDmsZp/fpP3292" +
            "c43/Gng/mGYyXibLPVc3qqMdXYiC0QiZLUO6t82L97gYAZBSgokq3XplpNbNOkPLVj3OI/RSx6qlOfKgzt8+vwuMrPAFZ4e//PKb" +
            "Wv2uD+3w/P6u/HsvjcAznSH98t6mlkqBPMzAhuBpSwWPiSIMs9R7VQUAFl+u9WNf/vZX3pnUy68t7zbrEMeU0h78rxcqAOTt0MEU" +
            "BiS3HjDjaJCd5H18fmUAA4+V/HlInhkOcuUnZvQE16v+GOUgxg0d/i0I8eTawFmh3r5t45ycjIYtk9Kq4kxTrx8NN3EOx+I2pT76" +
            "phnvHNCJeRttBFxASuVqAy9ILu4EmXNwxhe7c8Adp26dUPKnOUPg/eCOfDNtGOGDaPs5fzfgtFtVRhBPP4zYpb8GbOZMgnTtvjFn" +
            "YvxdUz7c7YSXWz7AmNSA+LSkLuc3TkksBMF/5/z9w4f7jmgQOhibfnmsgnfPwBUWxqtdOCMlygO++L8CWY3pFWb2iGHwYuUtazQA" +
            "dP7k6mfmAY5O/mjrKYPdWvFL0ADEOcrVbte5epwSH+dILUDtqdP/njq2aeGSf/5xgZjUGXP97znEKniHfGTahYlV+L5JlMfLHTy3" +
            "wB7CtYa/ZMQyeJH72nzo1Pve5DP3CK99unM/ONO8zebEYGgjFMHUzErlK5YTDvUUnLv3Hj5wUnNpADHoEkLXb3glLVbBO/vGv03j" +
            "vnC9+FC0B9zXZRfziLytVsKmktL89zesARSpeeOHCCBISF9YGX50UgKc5ysjHo9IopQzoSrbPTbHkhLS1XFI1Ed0/mtqV9DAhl7J" +
            "qXfv7e+sX5INpnj5IkkJFGjEyVunZZw5GHdqje++PTIPcSbA+6Ylfz9R0jPRP8IfNMfT43vZ0IsE1X4es35ZtSgfTNG9j2/S/R+y" +
            "/g0AxFm+Xmvg9ZFySDsD4P1lusWpT8kfUgpgWn2iQDxiWkonG3gRoksv3ffNnqU/5gMK9ALe6gNik0sR01xoOKBv14iNX/rgPfjk" +
            "fqvQ0Gx4KYy51GnWGVIzbNRFjKrchr0/HVz+QzYAYcq6FtiSW+IlFzTR/5xz2kZw9NIH76wfrUKDdluj6A95fJVFACuv2piLJFUd" +
            "gtyV+w79uviowY4M9JK0YFfqAOIu7FWtY2St6qUO3rWjLUKDcA4YUgpjuv62KFfapNmAizClnAtct+XoyY1/rD/olL4xU4yxKl06" +
            "VU9pFvF0mqUO3rG7rMUnKo9ILYUxT5n6dKl2sMEWDcrMBHD4WF7+iWOH9x7NzTuRL3VHckpCxUo10nlq5ai85tIG77yZFsbLnP17" +
            "lMagG/8pkMJIT2htAy1qVL4gf2GOyyUhmVCiajotZfDuv/8Uk6bQ0O6xUhl13T/mEUIk2RiLPqWWyiilHPr+wXoTu0yPu7l0aqSv" +
            "dXpqTCMjzobW2UKlC94/x5qpZcFw8a2lM+xmjxVcolVl+6Xb4A2HXsy21nVPG1lKw54o0JQR0MJ+5zZ4w6GF35p+QARxfefSGfaI" +
            "JWpbbWa/cxu84dBzOcxS9afRqNI6Jf7jcXyXorr9zm3whkEf/U6W05r6cEopjbvD9CkDt1+5Dd5w6O1/zGB3Qr+rS2vcjXlmroOK" +
            "5ex3boM3dJqxmiwZcsrdX2oDb3OZHL+erea1wRsGfZ7DLTVa7yw9M+0BMI+bSINM+53b4A2Ztmw1PbtIq3pT6c3xH4umzA6jsMEb" +
            "Bi3cbMatMXqiFKtN6xZffttEYYM3DPrrpCc1OXed268U52iJ0eYp9is/e6j0HHPMMCdijnvLl+Ic9TMj49t09nDe8sIsmHtj31Kc" +
            "4lEzH7Mksl+5Dd7Q6ZKqmpHU2eGsf/sZmq2elGi/chu8oVPzO/lpVRGK43T6m01Kc4qqp0whIcV2iLRl3nDogYQ3NwJAvdG9S3WK" +
            "SZY5Jir2K7fBGw4N6/LFwePJlUu9joFixg4r9oHNBm941LLlmZ6ufV6zZd7YojpmHRuXtF+5Dd5YogFpesE0/3Har9wGbyxRt0oF" +
            "eVyQd8p+5TZ4Y4lS71R0QQCIMVvotcEbWzTsOs1FQgiht7Mdc84iEv+JWb6aMWO3DqDGfbY771lE9B85fm99fTnX6z3cyH7jNnht" +
            "ssmWeW2yyQavTTZ4bbLJBq9NNtngtckmG7w22eC1ySYbvDbZZIPXJhu8Ntlkg9cmm2zw2mSTDV6bbPDaZJMNXptsssFrkw1em2yy" +
            "wWuTTTZ4bbKpWBL2EtgUTcqbuqzbwLTo9G0HYNoUTdp6x+L8+NafVrLBe1bRUVe+puvEOFfjzt7KhtdOEzr0x56xxYazgnb8fTI/" +
            "d9+efYdyjv/r0knExadXr12jRrmEShln32THT1N0Xciltswb87Qu+999q5bs+1fTdd9LXKR0Oa9u5eZn2Yc6naRGmnKOLfPGNP1y" +
            "4NjvC3frAMAI0nvdSZLUAdS4tnXbamfRpF8bqTjB9NQljWzwxiptWXpszdfZABiTgDSWnArytEujQCcRyAX06t/7rCkxu2XwSqaB" +
            "4aKvbc4bm7Tphz2LfwOgSGnAloEI0CySA2eQUgdATGpoO3RI+tkx9XHDFSeYVL/rboM3Bung7E1Lfwc413RJABFRQWWBxNT4xCRd" +
            "ZyePHTkBAIxLXUpw5sRFtww4Gya/9bJ1pIPp53+abIM35mjBzM2/aOBc00AGuwXA6zWuUymZElKT1PgEXWen83JyTvy9a9lvOsCl" +
            "Ad+UG586C7Rn798oXCDC1xfBBm+M0Rs/rt4NUjQNRIakyyr36FQhqVKlQEmCd2z6Z/GMbDBICcWJ8yfVjPX57x24gnRwvdPs8jZ4" +
            "Y+vNvbVo9Uko0gUw0iVIrdT3vPT0GkVWnV+1fdIiJ5EOxp3tp9WL8SWYexGTkpj20WDY4D2jdPiXv3tWDbr1njHztmkkdM1Arkis" +
            "fUOH1PrBDLPhle+cXJek5LedFdtKs2PXzGMamGz8ZR0bvGeUZv9vP9KeHhok1508Za/OmCbByQVkVrmud2bFYEf6e9YjB5iUUPN7" +
            "fBbTJrc1nU6RDuEaf2f0xpA2FU8LMgBC8opg2h58tTIH4wQIDiQ1un3NsdAGW3sBGIEU3B7TazaMGIFRlZXRG8IGbxCU3R8q44r4" +
            "OIi237ZmJnSrnTMjJ/ThDg0CJ3BW8ccYXrMdWWCAgsejOIbt2xAEzf9SyQfpSvGn5tWvzcjnXNch4EKTFiPa+1z/cw+VL7ZuePnx" +
            "OfO5pikHXzovdtdsWg5JkJZxTjQHiernd/SPpQeLabLwhzLPRA70IA4war2/uJZTqoFzApgCtB+5xe/6nNpApbeKH/GPKuBgLH1m" +
            "zDLeo/XAARW3RXOQaIJ311uDqlXp+25RTfbcmZpw264y/iI+gSCA491i2m27FhAEkAK0+N8e/wZ/1oSqALOLH/KFREZQcE3Mgvfd" +
            "RCKQiJsWo+D91G3RfqwI6e5CcIZeh8v0ezh0DjGAsZobi263vAMEB8AFaj7+V4AGOVdDIVIomINYcwgItN0Wq+A9BxxQMPBYTIL3" +
            "+LB4qIIxlaUsK7TRy4hjTKVfy/R7mEeMAIGXi2lWFyoAUsCuDzyhueAE4nRfEIPeyRgRqW/FKHa/SScG4mxcVEeJVvTwjsHjT4l8" +
            "l6478e/0whqte1Pk69KllOlTY95rBAmml+9ZZLPvbtiq5AOMOVtPe79zoBbZowEJkOwRxKjXZukkRf6OGD2uvXuM6xBa5/5RHSVK" +
            "4F1z1TyVXAAgybW5sFbTd5EOki2qlOX3sPlnHQDXb25VVKvltx5QnADX5YiZhZhDf17IdIC0Tq2CGLVeKhgI+bGJ3bVrIAGJjtE1" +
            "EkaH6f10+0Y1H2R4WYMX0mr9u9wFIv22Mg3eMSeZDtLii/RJ3X/TbsUJcC3zzSsLaZL9LIMEuPPuYKarCAASztgE74SdXAN31bsy" +
            "usNEhfPOvW6jkg8iadifKxTS7NNsAKRX7ViW38P6H3QAQh9yflGtpq4VToBrTT8v9H19t0ZKgDv79Aph9NgE79FVOgMYWraNPfDO" +
            "vGmXcIKRzgFAVwsJYNoxiaQEkzc3KdNM5DiTIC2+SOzuGs90gGudZ3QrrMmxFyRJgImhWaFo4WMSvNPXkAvMVX4IYg68s0YeEC5w" +
            "6EMvgAAhrUPgdnOOkATpKT3K8ns4ME8nCaEPGFSkYe2IBLjWZELTQpt8vlVKQDgHBueZ7Q50c8QkeH89JSS4bN4/5sA7d8RB4QKX" +
            "dM+U2mAgJDcM2O7IaxokhD60e1l+DxN2kQ5IpXORrVa6IIHkxwuPXD8+9jSTIJkyOCWocXNOQoJiE7zf/kwayBXfF7EG3gV37hUu" +
            "cE15buyGJdABxKmBD3V7CYBUu5Xl9/D3ty4uobi6XFZks2yNpKpddUXhLabtIgkI7dKBwQ288hgkZGzmQfzugKKDydo3xBp4f799" +
            "p3CBa+VefQi/rWUaSXQIHI71yimmQ3H1O7csv4f3NzENkKxn0cm2WnBGOhoX3iD37RNcB9MqXh7kwF/lMkkupWYMYvevX6EBUjkv" +
            "JcbAu+62LYoLXEsbfydwwCUk6cmBJZ+fNhmqwAvKtMf1l/9yCeFqeVXRzfrUcDkEo8IbvLudaQDXLws2FnEdmGSyYY8YBO8PK7kG" +
            "rmeOQGyBd9cNaxQnuJYyfiiALdABxAdWJow/znQIV+cyzXi/Wk8aAHSqW3S76q82OHVKP1K4xPvRv1yCu2peHeTA3+yGDo56TWIP" +
            "u3m/gwBJHepEfaiIGikOX79CzQfT4t8YDODHOdBBSC0XqOmmP4x8Mb3qlOUX8fkh4QJ31bymuIb9Ks89kTCg0MuTN3IXQPLCzkEO" +
            "POWIcEFHLEoNP33JNTA9ZSRiCrw5NyxS8sFk3OtDAWBbtnCRpPMC6jXf2Ms0cK1W77L8HpYvhQQILYo3o7QtSh9/aNa/igbhqntb" +
            "kAPP/4UkuKvGwBgE7/J/VA2EGqWQMzCSYsOdc1QnGNErtwAANhKB9PiAR5TcJRoDuOzUtUxLvJuFBqZlXVfSY98axQlI6tciyBve" +
            "Osg1MDTsGnvYXTOTXCAp7kiNKfDeP0NxgjF9tBEuuvpLqQHEKgc+xZMG5soYUJbfw57FAMBk7RIywL1fnZaA0OoNC/KGid9zHUxL" +
            "vCQWdQ2buQ6SyecjlsD7yhvcJRnXnr7P+HvbdqEDsnVAbcL3J7kE1zsNKsvvYdavwgXSHReXsJ+ZyxQXSGd9agfXftP4E9DB9WbD" +
            "Yg+7R78igEheXTuWwDv1aaeUjDtHPeb+YSMRiNi1gUTe2ctIB7niepXl9/D3Eo0Apte4rWT97PnaJQGu17wvyBtG/6loYJrjmtjD" +
            "Lv6aBQ2Q6lDEEHj/eDSP68Sdw59y/7B1ttQBqbYJ1PrrbKGDyybXluX38MM3zAWS/PyskvXz+c8G4x1YPbj2T78vXADpbWOQ8WLN" +
            "aS7BZO/aMQTerTfvERpx52WeyhnbVnAdTK8XSGpY8gvpgC56lOk8tMtPcAnS0+8u4dLMhA4wveo9wbUf/zTTJZhMfS4GsbtrEnQQ" +
            "5I0ZsQPeA9euU1zgrq5jPJlY9wEg0BWB2M1XWxQNXK9WplnL8pmkAURt6pesn3m/KxpIskHBpTqb+oCUOojr13ePQfDuXs8koFcp" +
            "nSSBEQHvsVuWKk5wV/3Xahb8dHAGpISUnQKdvv+ADoCa1SrT4N0udDA97r6SdbNjKmkA6Rl3BNX807tOkg5wZ68nYxC7+FgHwOVt" +
            "zSLc7+aNgX6NiJHioW+FE1xPetUUcA8tIQnSqwWSF79eyF3gWsZ9Zfk17J9NOgBZq0XJ+vnuD8UJEF0blCnxs2F5XAO4q+GElBjE" +
            "7s5PAElSdChJJ3M2iXZeVqHdc5ev1pt2udW/aQQikF/gnMA4m2D57SuFEQSNChQUfyUUgKNLmQ7engtGIMYnljBlV0vGAEYpfwWV" +
            "qiMNHABHxrcxGfH+pYMRBA08VFQqmvkfvDVheuHZDqaXA2pbs7RNdstPt0Qjb8OsNMbAOF6y/JZ7KThB4NMA7T+P5wSihGll+j2M" +
            "hAAYsraWrJupEATiCCZXgxzjAAfAyDExJrGb08tIrje+8MQsj9/SoxIAXufax/8InOKlORLicJ6Za+tWQBGcKyomRx68y2pCgAQe" +
            "sf64PRMMDFWXBrjhSagAQ80jZfk9rE0nAjhGlqybvS0ZA4jKrQqi8f1EHAAn9mIsQXbVZ5M/mLtbSim3pYOBUe3fCktFckNjACDO" +
            "AaD+yEAM+oUEAUHNCzLtrOkNIQgAOGt1KNLg3dwYAhAY5L3pxjMGhR4INNe6xECMP1K2c21BEIixn0rWzXQY2XbuDwID/cA5AAH+" +
            "bOwg9+MrezXKcCRW7tBvrJQvq4ygopA3u3VYBUBRhOCMc6EoQO8d/q36QYFAa/dff7SGyhgnAAzp2yIM3kM9oAICLTZ7/XwjGCEA" +
            "o5dSTocAGCWtK8vvZF9LMIDTwJJtD4fdjDeh+IRWb9UCZwAJlBsbM9Ad293U5yoXr2oHDmIisDw4ozGgcpDhs08EoeL8PN9WP1YH" +
            "ByN3csnfW0BhrEAvlrE5wuC9FgLglDrf69f91cHAqNriAGgfQAJguKpMv5VfFSIUIrOHchwQIEBgWHENN14bBwGAKaheBvKa5u37" +
            "+aPxE7/ecbzIVvN7qIAiuBCKqihAzTgQBC4IeFx7JQUKB3GCSMmqX9kBAin+SRgfgQKG8r9LKaVc0RKCAx2vUUFgyNgaWfCOZZyB" +
            "hPq+98+/JINBwZ0B7ljAOECMLyzT4L2JGMCpxaaSddOeGEA8fm4x7d6rYSgtOUf75Wd67keXjWhZu3xyXHxazUY3LC283agUQGGG" +
            "rAMY8jqgBJYaHhFQAEaIr//G+s27dn5RjzgEtff9avpDgUCTPCml3NQRQiD1hYMHB0KAIWt7RMH7XRoxkGC+QtqdjBEUvBJoFgar" +
            "7ri/LGN3R6ZxbH6lZN18Ww4MEAGUPF70R18HOAMgQH3P9Locndk2zaJJTb31aCEaryuJBIFxIKNWnbpxIHACGFUK8KUevYUxDgiw" +
            "+tPc+Wy/yWCKg7XyaTg7lYhIjJJSykPnQxGoMlvK3b3AwdHiYCTBu76WkYV1sM/vx+qBg6HyAv9b/swgBuL4sEwz3kkqCESZJTyu" +
            "nUscIJ7weZF6jXuSYWgZFGQ8Gf25HdtZVLL6Jd1VgHGuqA6HKjgj9NwX8Km7gXNAADUGLTySffytVIPzKrjcv/Hx68AZoCD1UVOk" +
            "uAMAhvq0fAIqGLL+lFLKIVAU1PpZSvl9EogYDY+kqmx/e0PR0HS9z4U1lcCh0LUB7plJnECUtapMg7ej8VEOL1kv32cY/Lso8X7l" +
            "cxkAJwAK0GFOiQ6Zf+z1UQT9tHC933jvX96898Tswg6Y/ysHxhkJd25EAnPg+gAN17WBIEBByiD3wft+w1gr6CH/1neBM0Cg5izr" +
            "r8Pq1L7MZ585eCEEGBofk1KOgCpQ8zcppZwKAWLKN5EE7w0GdjO+971wD2cUuBDM4W7ggEDZ1pNtqAgOEvyDknXTBxwgnjSlcD73" +
            "YiUYEgMXyLy1aNXG4U3L1hYhVPx4btq5kyzX14xtrvA63vqe3S8YNWEuC1yjaMOFIE7gAqjUvf/ALgwEJhL9iyBt7w5BgIrGnmvz" +
            "K4MDHA39632NEQZ2G1mzjOesl4f8qlzNjmdEJJ6SUo6FEKi6SEop5WMQYEhZH0HwjnUwBsYS3vO70hYCDGkBdssVccRAXCnbRZpu" +
            "ZYwg0GtviXpZWJE4oOCSwhrMeaIiwIkApgJ9vi7yZD/50QFtqza8cPiEeYEbHKkHwMIUJtQFiAOPWtrM6woIxrgDbwbqYlkjqAQo" +
            "QPcH5uRJeezZckRwwE/tnDvAjd0OJp7WN3Un8vdXuSQRBwSaWcH3/RXNh37h1/QZqGBIWiPlDxlMQdpnBpuvBwaG8w5HDrxzM4mD" +
            "OP+f35W/6oFDwSV5/jcN54wg6LKyXYWiMUQESohdBQEQLzchMNg+uL0cSGEASCE0fiWviK7eH2bqU1Nunx+oyfR4wR3UJ9f9592A" +
            "wogEL7fW0+SjVCiMADBqut2/h8W1oQIkUOf5A+6fXoZK8XjKt+X9bux23mH+tqi6oeR9wm93qWisZq3V1pN+OgCHryZ1Q0swMDTa" +
            "Lfd3hMLjxro/cnCiQPVswgbv6tqG0HCx/w70gCE1BFBuHqhsHL/Ltul+TiYYOFUtWZGtX2sYrKhXbqCLoy42QAuQ4Mh8oKgzwKeX" +
            "EqAKITgXQiWUfz1Ao27gUOhKN2u8BgonAESOFwpavJsAhQQDQKT6Oxb8UgsqwDgGWdRjA6CgvO82OUEYx6+21i/gGc4IAk1963cd" +
            "62G4YVW1InVDUzi4Kny5w+fgIEaPS3k9FPPI8SQEiNSlEQPvvu4Gdmuv97/WCwKMkt/3vzIjgQicmpTt49oAo4TY0JL1cpvBeONe" +
            "9buy++Wb6gJMIYCIc6i3fV+U2u7eJHCFiHEhhOBEKvw3crmnOjgcuMuQJy+HyjgDAI7+BdzbYSAXALF4P/CuqgsFYNzbkr17gOjs" +
            "e4pcVck4tzTxspHeZFha+/hJAqogMJY0w1tfqoKYL3vLuQUcxJRFciy4A+e7lXR/1SACx3l7Iwbe4VAInJIDKPU2NQKHgh7H/S91" +
            "MmDxaJnG7tEmECDmeLNEvaxsaEi8nX1O9tteuroDAEUQQIwziFuLdH/8tjXcHNENPILg8X5nwPHxRMRU45kvh8rcOgyOrm6xIpEE" +
            "R9Yj7cFAFOcL3s1NDezS877Ctl81rUEkAMbSvUTWLR3AQRTnWzLpp4rgIO5dTPDnSgqBSJnksx0lMAKh4u41maSiZQEP/4E4QfHd" +
            "rReFD9534ziBMTVQXb2nOFEA5a+Ucm0WOBhL/bLMAfb356/pc/4lt3x1TEo5qRwRFHQrmVvDQ1AAYtxra1x4d89mDGAqB4gxBsQN" +
            "W1BkN5MzoDAQBzJunz1/3vyRKjE4cJ1vux4QUHDOASmlvA4KR9xTi7qBg+McKaWUX6VAcHT4WT4OAUKWj2dJdk+3vOvFV17q0e5m" +
            "Pxb0isII5MOh5fMkAI7GPuqQvEsNoaGhV0nFGw33Fos4bujOIACOR2V3qCzDA5JhxIlI8Rbibqp4XbjgXZDBOMADK0IHQQFRfADB" +
            "bIQB69J1azi6+MVbb3zo46OFt9j9SJvqBmPLavq/Y3IglKD8EYqgXLmhjSFWNSt4mznLn+nduhIAUgTBXVu7YiFOrR56MR4KwBjS" +
            "nnC/6dccjAka6HO821cfAipulFLKeyE40iZJeRUUcPSWUsqlNSE4emyVOTeAg+O8A973Pw8BkPA26N/OAD+bw45mxvnrXK/ygHn9" +
            "jEXr7tN6oqoQGCXPtv74Q6IggKGXd4XBxQmcQIytfgpCYIRnI88kBoELvZ54Akf1nPDAu7WZ8WY6B1I7bmkBAYE2ARQKrY1Pa3Qp" +
            "QnfNTQ0rqAClNiisBuDhR2tygLgQggG44OtOEOAo1Cm1ONwuvrVdq+a9WhIBxMQoefzAvs2f3NqyUWUOgCmcACY4gPS2H24pprPH" +
            "ORMAY+hkejycAzUeQ3wavhpHRJQwQUo5QeGCOV6VcmNnCDBcJ6U80AtCoMt2Kf+sBQaO53wOaxmMAQIXWn1qPnQwVRXK295NR3IF" +
            "4JTlrfJ42yEogNSwuxsEiKOf9cf9nWC4t3iryva1AQcYmkyqQ6rl25ivMIICL53NhnrErg+T895gRBlUWhHo4hiDvV7gf+XjNDAI" +
            "tNlUatDddUcGADBGAAvsV/59S4AEIyaEEEwQklQACvqGN+LuC5IKjFMAQ+pjT/aoXbViIgCQ8XUYyE1rcNfqo8V19iQ4BzjUYRZO" +
            "8EMmoPg6XZwPBQLt90u5qg4UjrullN9mghHx56SUIyEUNPxLSrmAOJGAt7HqQFPDwFDld29JRAU4HvAR5cFBnLzlluy+Bluq5qOB" +
            "m8RUgCFttRdADCcIZHhHRj0MDoBwTi0SVHGJ5/ebiRGRatWC510IkbYsPPC+xQWBeLnAWvUboYJIec7/ykXGhjOs1LD7RUOAca4q" +
            "QmFCIFAt0afjwTiBKW6fUWLGqSh+bHhDXgLGOOfcnWmaOdz/b/zChMIApDXt+83x4vt6nQkGcKR6Q3XFlS19RbJtjSEgcIWUx/tC" +
            "ERggpZSvQAFDuVlSjmdCoNIS40dBRAk/e93+HHECifjpXqPHMQJD5bk+Kl4V4Kjl7Z04jikABJp6SzMHLgQHGN3kZQpJYQwApxHe" +
            "poxybsddAWK41+QGlcHA0dcqNdwNFdeHd2Cbm2io+QLr8Le3gwBHXf+Sz3uaQ4BRha9KC7vPK2DMOHQDUHGpnx3gwFC38Akktelx" +
            "Xj0Q3KEPTbPDG7Md86nAwdxIJi5UAQDVuwyelRtMV9NVwQCGNKuW6fCPX/zmb854VmFESH5XyvugCLQ/JKWUTxlOLuvknETGWeIs" +
            "KaXc0xYMHJd4udyuqGAoRu6x/nioCxRAMURmD61raWizvEPydrYlBhAxn4CRqcYOnbLO+/PmAIjDS338e0VPrUni6GgaD1akgUHF" +
            "09ZDbJzCa20PC7xr3cr3ngcCXn7DMK0GCA1+yhBeLoosQvcUduHgjeCcoED0HHxTD0YM5X1NU7v6gTOACVS89L2jUq6/0J3Hggfy" +
            "jQqKLvAp4EMGbhWVACDr3Mvu+zlYI0cqOMBYslXoPHAFY3TZDn/NtAoFLbPlNxlcIcOWdeQSCDBUOnSwHYTCjDjuXwQjvwjJgcYL" +
            "beUVqDCKBAGcvH2yXzbEg6q7vX59DIoR6uBtRzh8IXGAeTtoTRCMASDUtFoINjc066QySrSYwJ/kRBBWkfeXWnAYirPQwdvXOKzV" +
            "Wxn48t1QQSQe879yPhQQU8I1uuZs9Oc4C9+44/zbPgpoWN1/GQQDBBqPk1JuzgAnXz/MnRdCEMBBfdwy4P5uRvguyi8I8ym/zYBq" +
            "LVfLVNWQSFD/ouuGf5EXdEfHuhsKAO+AtrshFAV3+LRdWgccHAPlzg5QODeUwHOSicAxUN4FrqCPofh7kjiBMy+B72vDKTveS+u6" +
            "qp6h+6rr9Zr39zWUXJd5Df9jAjNUytUP+zNeYnyRVcWbbKCUk5WXZl9oJhAhLyVWXidwcDQ0D6x/tUQ8rgjPSPEk4wTGM78JfHln" +
            "VwgwVNngd+WbimAQaLE7qGE+ffhBL4eoP0df2fGql3Z6tdk40igMG+gkdvwqI4ISvdZKKeXW6mAC3gfno5dBECCQanrRvgYVAPcE" +
            "AIZOM9v5pcaIa3Lx3fe+9nto/TwCToACL7b1aQoT5GC+h8knIMCQ/rW8DooosAdMhAIix9xZ4AJ1jbP1vgZg4Oi4zXuzEICCnl6K" +
            "q6sgAAic6/1WiBMY0rxC8nJ6ufGI9l5dHOrEGMDQ2HKKy+5qtCUBq3vk7R7hDuDoaBHZsmuDQ7FoV3Z3RFwBiEIF77R4YoCCBwtT" +
            "qgtO4O44Di+6y9hxglPyznAAuMeUfCYa+YP6bLTqBVsBquAqZ2P8Oxjuxu4QYyE2p4OTmOGtdXZjt5IlUO0NqACR+F/4cszWZ9qA" +
            "PMm06j/5zOgZK3JD7uXrBGOdu1rFogMdDJz5eG7t6wkFAg3lVMYFurrl2ftJgKHiwpZQRKo7Lm6xgxhUb0XZvArEQCzlHeuPU8oJ" +
            "AogcT3tJYhcY77C+14FgFAQBIEbeXOQ+wyMU1rcz0ogE9nH0f4BzpWDJiJHVhrWnBjhUU+WxswfiKMttTg8RvMuqGvJR58K8BR+F" +
            "A8ToVv9tsDcUMGRalXuH3n/04XcC7aSbmyHOwalA1br7NgZVcCXOeqaYXhUOZjjv+wvYrxixdRjqhs2vcUz4qG7fVAwv02rWg8Nr" +
            "hkGo0uaSiOFzWAEf8dfaB0tdjWipWl4RbS+qCkDk8DHhvikEgeO+I/VJ8DS3JerPhuAgqtNVJQXXFNiliIEY8worvc5tdLD+trwW" +
            "jCh8b8vYw4aClm72EhrcagIidaoX/oVxToXFceN1xb00HBeZZ8YnOBOW/GN3WXtZkgkG1ROouaMzHMITnRUieC8xPr2aywpTrPY0" +
            "drAlflfejmcEgRaWk+ttnROBhJ4BHFRnQgHxePfZZnNvGF+mQl08H83EZCjklrVa7/K9P9EImbqgQJV6CzGVvDT7c9INoa6i1ynu" +
            "AQO8bfJKAt4XqKAkG3HlobC6eFblBHD2khfnqGMcN5p724Z2dIYCjuprboAwedQ3xqE+CRBo5v4WD9cEB0cXq9SwsanhyWHNc3K0" +
            "H1QDYl7f3qxkzgBGCVYh9nhnw5seDMlWc+HSGu7sPwkmFqbGkxulisXP8hWVK2xoJeOszKiKl/p3SiIYFDzh3jnaQVVNP4nQwPu4" +
            "EATGEt4prMEnhmay+n55eNk3M6ZMnfnDIY/UoIAYN1nni/UBcEGo+qdfNyNJmH57m7pCGHpTi9bx3WQUVO3jqOMjT66rb7zlVgWg" +
            "3pIF5q3b29PZiGZN9uIWaxqBg0gZWxLsbikPBhgaY0bKG2F0sbOhscH18fI3vQkKAI4rfV6KoZDqMk0lBecW6IDeglt1zVlmgefP" +
            "98lgUL11nPcYS9XuiJedSTHsLHHWLX9NLTcckzd5MW5u5BplSLPsV/s7GkcwjqaeX2enQCDz6kQQVHgg9Hw8c2DUxqpwb6Pe2viJ" +
            "8WBQ8YzRtCpUFYPywgLvu3GMgQSuLbTFa8aSqa3aN62elZqckla58YAtUkq5sR04OKoVGEQPD+AQggEsztvjyFA8goGh6U4ppTxw" +
            "MQQHKcZquhNafJ4OwRDX2dBg1/UJF78NCsCpikdzcw0YR0PrdvEsUwHizDsT4McGDtJKJDW8ywosFAA4ZcwLvYv7FAEwVtHr1qkJ" +
            "hktApreP4jfJnACIhpUYYx4nguxL3Scj4qasdRUYiJH13PpOImMA97I3/5jG3O6UNSxb2q4WBhwZmlhkideJs/hLO4KBIX2T1Qam" +
            "uvsYUKCC+L4iFEqYPVYwC3hz7xPMgUvlc0TGLnqed9aHWSlgEOizU+4a24lDVXCp+UGHAt7lbv/zNoE1vPJo9uJm1oS/xDkB6CCl" +
            "lK8b8kabgs2qG5jgblmpsq+9+GvDYfQ5N7/hnCkvvJUEIoj3DRVZJQiOJl9k94ECgVbeyt5JDiNVk0c0nJ1A5G3Zm5dqvLPu3q70" +
            "N7mZ2NESYPdIC4PxpqSBAAi03BBqF9taGHKoF4vd1tatAPAOF9/Q2EAp87ZeLkkkcsuQbQuYam5DcAh0tHhULKpkMM60T70U+e7s" +
            "YGhmnjSPnOuGI8Mg89f5FSkOl2xpY0SL77CojtUC3cHVbhXEnEqGv809YAThVltuHUDMga5bZRtjFooy1Xsp1lcypO+aTWqpYCrD" +
            "VZbDbwjgPX6JsdNWWBIAt9s3fDWsRc2CNP2kxsUpBowTKg0xpAYVRKp7P17aHAov8IymeF+V8a0kQIwWGgIkF8zxuvyrIhhD4gwp" +
            "pdxQF4pAj/VSdoMCBT28t223/885BcDc1ICYQAOLnSfvCoM3V/PG1fw4TiDG3ykJ4/3WYSTbeXFFHfepZ2CoyobHGQc4VVvqfVpS" +
            "ABAp3pvFYLd4ADCOph558Vu38olTlkem+qU8GFTrgWhTO/cH0cJ8xN2dYRz9iVn2xJzLzF9N0e/PxlApa/mG8mBgqFbAp3MGIQ7V" +
            "blBB4LjEiLSfngIu0GOffJIYQcUHUko5qza4imbL5fFmEAAUvwiAo3XIozZXFahevgUhgPdpKATieMH3kLb61zG9K6YlFLijAEbk" +
            "dGL1pq363PzyOiml/KMeMTBUMKa3vAkUBjSs5Xbr9wHv+opgYGi4SUo508E5V1+Xcl46GEOleVLKXc2hcHTfKuW3hu7YO8TxJagA" +
            "o7QCKeFAR3Dy9rJ+jykAEXxk22EQAFHi2pKA93wwgLGMRfLTLDCAAmcOKorcTple6tyPVWHsq96akBdJFBwOiSvmqWukW2qwOtaM" +
            "NIyf5lHpSD93vLqxOxos6nIoJJJAIDg8Pu85Q6FwRxUQiJky867OULl4RS42xLzy7ic7cAkcXP3gTwcjMFRdL6Xc8ZADXEGTDVJ+" +
            "FMcIAlevXPfjwHgIBa2XSfl7FTCAUZZf6NW9htGHKw4FqO8d7Bs8eGc5GFnDSoztf/E3D7ZMVN3fpJuZMqBSux7XvbPa1FmPM/w5" +
            "uudKKeW29lA4lEGHvoAgEFJ9TmzfM0ZQ6Ekp5dIMCM4ek1K+FQfiaLxcytxLIDja/+VWJRJ5C65r6hMDMbrd/ffe8yDI+5Pe2cFw" +
            "GGnn7cDwWzwjgKG5n8l51c/Hg12mpalGsoYRUsoJKjPQG1royBdZxMCQYbWD7WheYAloaeXjHyimdl+gp8lSqxnyG6e25hw7QYCh" +
            "qqkavNEjmA6yHOC4wM03G0qjAq6SPRiKghffMxwcCzjvpi5QFNziPucyZBg2pOXd4ODicbkmDQxguHfpr+81BHGBBqullMvjiQBQ" +
            "SooCqALnrpNSTk0FA1TyT7pyoC0gVIUBqHGNjwtp0ODd2cJwm2vnybey6pvpI+szMmICGFdUA8MgdBrxnY+u6SbD3POJlFJm94LC" +
            "kTJayu8gCBztvJXGedcbiam/kvLIORAKBucZZy4InHtIyic4F6j+m7Fnqn6Ku3FQAIZM90S3dYUCBZ2thr1pUAAi5mMlvNnQqpOf" +
            "Q9y8LBG0JDHY0IWmf2Po6RUApHgl3i6WHjbCwbxk2zsKzl/C6jL7WRxjZnWRJFNwXWKECRNzWDSBrSCg4GJTOnNLHETk+bqeFExF" +
            "96P3QQFHRbccsK8/hIrb5EdGZmW3PPZVUwgVF+dJefgScDBK+FZKuXlsZTgYHpHy+FAynBzjBMAEQ7vVUkq5pwEzfgbjDmDIHiml" +
            "/CWTqRSHVv7uXHJ9nzQAqND1ej/H/aDBe7Nh1XYvxp+fTLijDgBwzhkxRTV9qRjV9nuExVlEYCi/S0qZdzkUjspTpJSfgpN/Auct" +
            "GWBgqLNKygfBFbTeIqWRC0LBdVJ+kUmCxBQppVzRAAICHb3ubkMMYOQWjn5tAxUKGlnFx33dDcbb1dsUP8/t/UWLfJ5+b3PCw0Eu" +
            "044aRpjeDcafV0AFwLh4LwTw3kQKiHm5xLzmPkMxpFvUoD+km+4sENyyuTxboAK3WIv+rAkOFQUWhpxb4KDUyiAQUYERYJRKKios" +
            "ltdAgKOycTJffi4UFXdI+Sk4QKTOllKueDARQkXvo1JK+RApAKHRhA/fbAGoRPdLKeUXUI1Ae8aZCgx2G/cnQRUAmHBwlC8QQS4C" +
            "GJJmB7a4j7jh5se+DHBwCBa8r0AhgOFFKQ98NuaelgDABWdEXCgAEN/ptuENQQCHv5b0HUP3f0WeofDlKP9pgcWGBPnkEf0unhgU" +
            "/E/KDxykoOJiKaU83AgCKm6Wy2tDYW6l9XPgBGYEv3g0CxDkCZTOe7kKFFLQ2Cvp2E8worC8rcWyp6GupExfH/u74cgINu/ofUaE" +
            "V4LbByjnfLfDVeZ3QWPXrVWsYNlPvohjRjJGhpqmheLnWlC46RJQYY2pxW5kzIXX22Fh00YswN3unfRKOBh/+x4oIAbD43b3dYBC" +
            "cTMNrTxD2kopZe7E2lAV3CylXNeQGMBQ67mxT9YF4yrOM57mPUthHq7CYUDy0IWIY4YwLpDuiZ/JuQpQFJUDymUeXeDaG2oldg41" +
            "uWuQ4P0tw3CyaPr5yyP7JAAgVTAiJhQOIL7nw89M3yKzW4GBOPw8so5eDg5ifK6U8i0SnNKnSCnl1kZgIBK/eLceAAZwfCiXVYbC" +
            "yhk8a24GGDiell2hsAJF8y1QweCt/bibOMBw/kEp5Y+XAZyp6OZtxBhqeOo19XaoHlPArK7wyUTxMeJwaZDLmd3EUHL1L+ATO1oZ" +
            "uUu9eX+R9EkcMXDUMvV1axsUcFgG06FrST0IIM1jy7OEPGxIBgOgwGohGRcHInKft+d3gcr5vfIZ42zYTUop53UFE0xMlFI+TSqI" +
            "qOcX34+9DFDc0XGGQFOQTJqrON8t8G1tY3yjiqIIFRUK/NN29ASEoigALreIaMcfrwcADYd5pdP6+aOdMjrgPc8do1GzuqGz4EYe" +
            "AQBo98Rbs4w5LAAjMNTzs5j9Gk8MDNW3SPlzJRIFnjRLVSIwtPGWMvYYR9f6K2V/EqLgoHU3MeKotXEcFI7G7pNBA3BwNLDK12uz" +
            "jCyUs6VceEsVKJwTrvM+gH3FifzLfqzMMtSz3Mf3TO5rxkXFr4NcztEJjAAuXrOyR0Mb1S7Y6KexhtDe3TOt/T2hou6FYCDGPU+9" +
            "qC4cqPBINbjlibqW5I+fxRMDOC602s3eNHI/Py6llM9UhMpxd578MIkIREn3/frh7ZWgCE6vSSnlq25Wml4V4AovUK8tr2WAVFVV" +
            "LghXeYb80EEKETEuCB0WmgLX440AoPwtH3ifgZa9NX78uytkSSk48N5quqwJg+UaeQTqDX9/lqm5GW8kTfFPojfNOJjdK+WhthCe" +
            "netDzgnCN1PAJ4nEoNI98lnBFNTeXLCnK1Bw46IKjDPh9qYbY4jhXlkM57md9lZ8cnlNQGUClX2kmH2tiQNEivcGMZAKfPV8Ij0G" +
            "wVFcgl2r6KHAE4Ju0EflyEjX3zPI1GdjjIwcHqfWI/2hCLzzORQQxRWYeudWg8r4x5sUcmfGmeol6DAC8UQvv42ZqWDgaDJv6yu9" +
            "AAfDHblSHj3PEFdROwlQOJiR+WFNEzIcmyFUAYdHu/aOA4IxRowxZD5vEUNfigMYA1DxBa84tjWfzpg5Y7GMDgUF3qc82CVGzLB+" +
            "stSrps7xUoge7GAoifwklyMXGYknvpbyCgi1YOfLPs8wpPm072VoNT5ZVQ4KpbhZ3u5m4CBx1SUQZujrnVDBkOElE9xLDCDEtUkF" +
            "HIKBBvt+4Be7TQeXeh3XXnLbdBklLvRq/iTi0HxHkKs5M40YwJmX98Cr3F1s4qKDQXXygmHPKbDx7x8AoeA8OQkqGCW4ZaxpWVAZ" +
            "f0W+BHe1ka5Wfc35xGB1JDSO7YZvAiq2EBAq+L25Ukr5BBTD+QsOwVDxI8+0Fc6YEXPXyuKjOKkCQERA3NXetqp5g5IVJbnXhD9k" +
            "6VHx4N33ajcHebykGAGIT271wvyVvqrPzWlgYJTkl5F5eRwRGBpvkG8ypqC9exffnEoMDHW8TRQ7q4CDo9Ofg6CYxpwpyWAAT1JI" +
            "4BK3TLqyETg46lhtubtrF9inKU4Aatc5vqnUrjPO7Qq8AgdWVC2wSKG1lxHg+zSuJH8S7Gpea0iQLbylt/9BEEAK+gWVx2Q0VJCn" +
            "FNuGXuAqGm6Wb0AFo0TjU32xHFQmnpf7znELO/Fe2v3LoXIVLXzUoq0MxR3AHBzl3GmoDnWHwjljqkJgF3kOidn93SYnynjSy2dv" +
            "7RNVk1KSGz3/q+/CHl/x668rSjeve9HgPbZ9XNfacTCwa7gqsPTKN/ywPlDk2IIEIghcccz3wgzGjXS962uQQlkFJ8xpKiMo5KOE" +
            "GmnIHs+/xgVHw4KddkjBcdZyPpsIBcTYCC95VjV2Ua4AIqPnd361PR4p8JxmXomOL3KroiDgFeq6rw0CZ1cOSL/XJw7wAj2Zh4ZD" +
            "GLy3fzC8dwypIEaGmPlVQzAF1f6Q8l1SQYy/JKX880oOB6kvSbkqye3P4u3cNKccAOGbnvJ1hQtGTHFwoKYnKHhTQa1VR61JFkAe" +
            "H1UpNSEps+ZzG32fb+uf6//cJcsCFQHeg5vGtqrkANyvWxAgqjYbtaawkMc7iZGfS5uU8lh/IzXk57IjBEdBkEJBuURvDej6auAg" +
            "JA1uAcGSPcagCwx9OpFivpJHjdBuq9SwqRYVFD4qX/+pv/zNYi+IAoep1hu8TACCkMkBKN7W74sRh9YHg13M+w2NYDW/rfOOAvRe" +
            "EIQA8qrRS+2/ZN6uh8uBKai4SEr5LhSAkPr6d9eVBzmQOElK+XscI4DxdB8L+9v161T3r0R4eYEqvvLdFvRlP1S7Ukp61Rbv+LDN" +
            "Pb998sPmMl06pDDw7lw+ulmG4vEMAxFY7fZP7yrcTHq4DhjA2XQ/vaVxUGiV/TSEpWTBrvJg4Gi4ysczwLCCciJupvxZUtutKxIY" +
            "UMAd1rcAA0MNi+nsuBFNRVSu/aiVgWLXxye6XQG8i5y8LjhHv/tVEBSv2nFD4GDlfwl2LQsyZwbIt3KjIVkKnLuxeOtwMhFAqPv0" +
            "kIoEpqL8HCmlXFrTEOeVREBRkPmRlFJ+oBqR+n7pgI4eCZCxKGd4g3RHcs2WD/oopY789dXCPcdlzFFA8G7+cUzzBPKIuAAYxfX4" +
            "X9FleP8ywNjar0L0/DgiKJi4uQpTUd/TyVcJYFB98rW9rLpHJGLU0MOmHkfBcar8D6b6lYOYVwmEkYbgKjAocNaFcckI4Mkvv8iE" +
            "QlU23gdOUDDFqmRRFLwc9FqOYxxgSJ0lC0Wvgo7FaoiOXlQgmwLEVVR2++/egziDi3AH0MRYhylQGVQ0C/ZEefiTMdPWy7OF/MG7" +
            "8esxTd0OCx6fD8b8fMn81ZMqEVTyD+W9ihgRi//4SqhEZqLKgYauwSuR6OIqBQ5wRJyZ56Rr3MpxhT1jclEIn7jqMaohE3h0cT70" +
            "XBwUZGQZGUhMTC5vDKHgSXmZEb1ggncEuCNQssvC6EbD+6hVIWc51eC9zYqNqp9omH4YY1xlaFTwuf5SAXEK56qDkHKrWze+sRIY" +
            "R8r38j9JPuDdMfPFlgA4Z0Qg4Y7pJN+MVYXaMYS/bfhAdTAQMs/JJGFJzXmoOjg4Glmlhu3NPc6pELjGc3zY3cnjuucREnKvAQej" +
            "LJOPTE8ixd1sRIDny7sHUJEy5VKjsqwn5/PadhAKLjourzMuvGcKqtyBC4LfTb/NYCxQilo3XW9Y+gWqfF5cTzeBOwTniiog+pkm" +
            "ny/rGUuT2Mc0bH/cVqDBVGmD9/iM57sB4MJArspMIF1c/IZUAxwM6X75HJamF2ivOBqYNb1+zgKD6pU/41AvE7uMVzZhPdnwomPc" +
            "EnG2qhoYOC7zgOvLjIK7hd9xX0q5dRC4itQ35BXgZOG8i1tDUdBpv5QPGuB1q9B2DAZ3oMuB4JfyUYPxVj1QKCQVA71pk4rpafew" +
            "AleBPl4ag+X3Xta23aB7vKyq2yeMXi3/8+D99akBCsCNEh9GBN7AB9INl8zM4muKLswAg7BGGBVYe9ziB2depQPvZIzg7dnufrtu" +
            "AFoU/Q8YsBTWSKsfiBFxU7fxZRZU1Lw+DgTuFeli0Kw2UBRUmirlA0Tk9reVUr5ZA0JB4/VSytc4I3C3CeXDjlBUtAwhoeWaxmAg" +
            "xgpXrN0Ctz+5UmxZ9yl3nd+w2UUj3/KLR9rwl7TJF7xv3lgPIIUDICYY4Bg4duqxWUmMQJy9VXxHtxl86z6/Cy0KnEq4Vz7v9hDg" +
            "qG6xaDzDuYXXd9xtVfEYSQhrrLGoMg3H6AJnrY8z4ID61fZyxEDM8ZMvK0uFoqD+XCnl90lgYKz6cinluhsVcAX1f5VSyh8TjMRi" +
            "w/6Y++zVcVBUtA2lMv37RvxbUhHf+QjDgsqtWRALo73LVh204RkEeLOf6aMCimKUSeAA7zN5zhEp/8g0HLyuCKKjThAgJsb7/r6+" +
            "ihu8jDIsWDjQGAKKtedx5TwRLSCuWpj0/IpgAHGHNSv1JxAgztzntYkpUJmYKNckEfM/sY1rBygKmv8hpZTbUg2/vg4TJ93QFEwo" +
            "qGtAfW0CYwABdasCJFR0DCWR8OFLjWr2HYsSkkdxI3pc4NJNNvYiAt5POhKYygBijADefOKC/VJKubuV4fmSFYT/z476EOBo4edR" +
            "Nkp4wlitZ7lZ6WBQLdrWyUkWn1AFl1ucPka7vQo7W3Ex2QDvz1JKefSeBKicvSXl8cuMQIY48yPKfaOnClUo6G5o6XIHupPpORIB" +
            "wRS0cNsUjg2AcOd15Krg6BuSGelHhROIRNGHp/HpEAQwgSZf2uCLAHhXVTIS0jBOgFrhsZ8KXBQfMSI6WTBRABMSwAKWm3AnnwBH" +
            "b6vy9X4QEeOek/nbKVDRvok7bYqZJ8NzEmKUvtDa77uG2DBTSjm/NaAw9qqUUs4zKkQh5ZatUkp5eM41reIMcWhowUHqVwc3PgYo" +
            "Cufo5vHInM+5YAQSCifEDQ+toMoThtRQvphM/d80KDC2pT5lo6/k4B2HOAbiDBBZfeeZ29mCFCOZ13XB9ONWkvrlKDvYsCAtoOql" +
            "u7/USB5bYGEfmwQH6n3X30C64u1gcLWRLdu7DsNsAyzVZ3x8fha4gjjj6JZ9kTt0ATVbtG3drEGGETKNahZ98lMghTMSCgfib7e4" +
            "PzwrACOKVGn2bWjruLaC4UFbbHanv84FN9za2CUrbPyVFLyLyxnZptIbPb/VoivY1cAQeCstC6af7lDAkOjHpCclwm048HYd6QUB" +
            "jiaGlifnQQdUJMz5MZWYkb/Jqv3d0hUMnKp7+6zPdXP0xHKAqiCjQH/0RxUI7k62BADcoQDlBni5it3rrhuBhObeOtfXayYDcFRs" +
            "MOFQiOv4MTiBuPi12JbHbuJGWmCGCu/YACypzPt4JSChzsAfvd3BbgQnkKq+HUw3v9UEh0AHP3/rAe4cQb4uAucaqW62Synl1gEg" +
            "FYnj5QioRj1TL53F4Z6IV7wTu0sptzQlYbBYxQG0MeO5f6gFKIIR50JRHQ4OpHac7fNUX3SqmZZUoV6nD31PVwc+u2vQNa/+eSzU" +
            "ZTzUkzjAaWAwssZrlQ3RgUO5YqUNwRJqG/4Ycf04X9h9XM6obhScefRRw6PMPxl+1wLbmE9E/rlQwChrmpQ7P64LoSLlbSNsFhBo" +
            "7e2aMBoAuvk6mkwCVznnqgNIGGoNbF9/VRoALozUJ6jTc3aAB97+6ZRFhyK3jMsdhpYjOM/f37oCwrC6p762zwZhSfW8fqJZLcND" +
            "qlZQQoMcYLjx3e77+y/VwI1UGT4Ju/oZImvt119vTeAKyk+Xck8PQ7sR72uBeuLcc/zrMGTfWVAGvfcHPpdm9WteDgCofNsLh60t" +
            "jWV8kjECo5prgmuec0u8O4CB0OUbG4URBu8AcICJ+OCksmPdIXwzRxtKBSMkV2G+Bv/R8YbfHwAmVDT+Ukq5oBoYIFg//wECZvt6" +
            "uU/jWo37XDslwKUt7z1wy03DR3+5p3RW8VAdwzc5eAXCh63BhBEzx2752sZhJME7MZGHIDTIbyuAQaCDrwgp+7ttY519w5q3VzVE" +
            "ViG4SrhgjZRSLq7FOAQlBF/MZPlPZUNmXJREDMTi5gZ/y5Zr46AygDhH/J02fCMH3t+qGi5itYO0j/7PcIX188LOPdewL/hVbJTy" +
            "fqgKY0yoDCkPGobQ3L6Icwg8FnureKUh8Q4O6aA3/Ry4XXU4Um6faWMxMuDNvRgCYCx5epC9GFUvmZ/f5CJ3zbZO/tEkedcXqKtu" +
            "9Ah9yy4A/OXmsk/ZNQP4JhdPu56rBG4kkWBIGjLO9mUIkQQC0NT5igtgrouvRlD090FIMK3CRb4X1h+ADtLV/pX87kl65bw5y/LL" +
            "Ne9Sr4/nt7Yf/HQ68XzEHP1xHBLMVbtVaLdV/1+PzyaeZKTDSco/02d+WrN3/yTYFDSR9P9t4dUHuQau1Z5bP7hOFgzdxzXharUw" +
            "xefC009wqav5reeWD3Tb8T2aWjntLFjEgV9wDWr+PWNDv3XhJ++fBgN0Ei6JlGaZTS5s6lnFHWu/ShlZzQZpYRSA8+a8dlBxgsly" +
            "LwWJXSzbxzUA5XyxixbpxwRp6nUBsYu0tLNjDXM3ASAN9cK499xzh341+bgEI4045f6CL6ZkOdS0ZNeJHKeWc+wIOtngDQW8n85V" +
            "nSDS+l8ebCfHwDXSyL/2Y//Lp5wGXTD87F7DFUchwbR2PcO6u1Ona775YO8/AJM6Z1Lbu9d69bbeNkZDAO/iR1wkwfRaTwfdyV5I" +
            "kJ51sf+Vly+aeaznDWf5Gs7PJgmudWoQ5v1NmgzdPmHpseMAJBMMgASR1DSkXjbRhmgI4M179ahwgcCfqx1sH8tXQAchpZn/peT+" +
            "/c/+Ndyocw0utU74PVSq1OXIyvc25x46oVtKFlev91hXG6GhgPf9L4UGcNfgwUH3sXYL0wE4lP/oGiqM60p+o5J9plkXXIBNi37e" +
            "pZ086XSRI9GRcuHA6jY+QwLvT/8jXYJptZ4Jvo9sXc2HRJuU/+gaDvoin+fj0hol7qhBg9uAnOP//CvSspJtbIYM3udPcA3EXKNC" +
            "2ASPASA9od9/dQ0HrZ6+N3Po4xHqLTXVRmV44H1pPtcB7hp8efBd7F8JHUwr1+o/u4jPXbi8wYU2ls4weH96FlKCydqPhGDpWbcc" +
            "OoByif/dVexqH6zOBDGvv575h+sA125vFkIX+44LHUDDBHs1bTpz4H10AdcAxdk/JM1sHhhIsq62Wd6mMwfeRRMBCaZVeTAzlC52" +
            "QgfJuA72Ytp05sD70nGuAUy/tnMoPWz7AxKQalV7MW06Y+B9ej5pgOI674GQeti7ARJAnGovpk1nCrzL39NIgrnShqeH1EN2rtAB" +
            "NLa16jadMfC+ukvRAE4DQzRzngSBgA7p9mLadIbA+85n3AUIZ8NQLUX7IQHwlvZa2nSGwLttkpMkSBN3hmqi3wMJQNg+0zadKfCO" +
            "W666AEb9h4XYQfY+AAAJey1tOjPg/fVj7gKYljEq1A5O5QCA5DZ4bToz4M1+9SDTQcTvbRFqB6fzIEEyvZy9ljadEfAumCWcANM6" +
            "PBxyB7oLAJBmq3ltOiPgPTAREiDJQ8culAQQAJXZa2nTmQDvuoVcB5h+wyWhd5CYRQCg2OC16YyAN4eYBNcz7w6jg6wukgN07JS9" +
            "ljadCfCmSikE4fnm4fTQJs7Jufxbs9fSpjMB3jZDpMulD7slrB56Pp+sOUXfivZa2lTKZOQqy538qeuKh8PtY9HrRy+5Oc1eS5vO" +
            "CHhtsilWxQabbIpF+j/gwl3FW73WHAAAAABJRU5ErkJggg==";
    private static Bitmap outSigBmp;
    private static Rect outSigTrim;

    /** صورة التوقيع المدمج مفكوكة مرة واحدة وبتتخزن. لو فكّها فشل بيرمي خطأ: مفيش مخرج من غير توقيع بصمت. */
    private static synchronized Bitmap outSignature() {
        if (outSigBmp != null && !outSigBmp.isRecycled()) return outSigBmp;
        byte[] raw = Base64.decode(OUT_SIG_B64, Base64.DEFAULT);
        Bitmap b = BitmapFactory.decodeByteArray(raw, 0, raw.length);
        if (b == null) throw new IllegalStateException("out signature decode");
        outSigBmp = b;
        outSigTrim = null;
        return b;
    }

    /** قص الفراغ الأبيض/الشفاف حوالين التوقيع نفسه (نفس حساب A2R). */
    private static synchronized Rect outSignatureTrim() {
        Bitmap b = outSignature();
        if (outSigTrim != null) return outSigTrim;
        int iw = b.getWidth(), ih = b.getHeight();
        int x0 = iw, y0 = ih, x1 = -1, y1 = -1;
        int[] row = new int[iw];
        for (int y = 0; y < ih; y += 2) {
            b.getPixels(row, 0, iw, 0, y, iw, 1);
            for (int x = 0; x < iw; x += 2) {
                int c = row[x];
                if (((c >>> 24) & 255) < 10) continue;
                int lum = (((c >> 16) & 255) * 54 + ((c >> 8) & 255) * 183 + (c & 255) * 19) >> 8;
                if (lum > 245) continue;
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
            }
        }
        if (x1 < x0 || y1 < y0) throw new IllegalStateException("out signature empty");
        outSigTrim = new Rect(x0, y0, x1 + 1, y1 + 1);
        return outSigTrim;
    }

    /** شريط أبيض بعرض الصورة والتوقيع المدمج شماله بحوالي ١١٪ من العرض (صغير ومقروء). */
    static Bitmap signatureStrip(int width) {
        if (width <= 0) throw new IllegalArgumentException("signature strip width");
        Bitmap sig = outSignature();
        Rect tr = outSignatureTrim();
        float sigW = width * 0.11f;
        float sigH = sigW * tr.height() / (float) tr.width();
        float pad = Math.max(4f, width * 0.012f);
        int stripH = (int) Math.ceil(sigH + pad * 2);
        Bitmap strip = Bitmap.createBitmap(width, stripH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(strip);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(sig, tr, new RectF(pad, pad, pad + sigW, pad + sigH), p);
        return strip;
    }

    /** فحص الشريط بعد التركيب: اليمين أبيض نضيف (مش مشوّش) وفيه توقيع غامق على الشمال فعلاً. */
    private static boolean stripLooksOk(Bitmap b, int y0) {
        int w = b.getWidth(), h = b.getHeight() - y0;
        if (w <= 0 || h <= 0) return false;
        int stepX = Math.max(1, w / 240), stepY = Math.max(1, h / 24);
        long sum = 0, cnt = 0;
        for (int y = y0; y < b.getHeight(); y += stepY)
            for (int x = w / 4; x < w; x += stepX) {
                int c = b.getPixel(x, y);
                sum += (((c >> 16) & 255) * 54 + ((c >> 8) & 255) * 183 + (c & 255) * 19) >> 8;
                cnt++;
            }
        int dark = 0;
        int leftW = Math.max(1, (int) (w * 0.16f));
        for (int y = y0; y < b.getHeight(); y += stepY)
            for (int x = 0; x < leftW; x += stepX) {
                int c = b.getPixel(x, y);
                int lum = (((c >> 16) & 255) * 54 + ((c >> 8) & 255) * 183 + (c & 255) * 19) >> 8;
                if (lum < 160) dark++;
            }
        return cnt > 0 && sum / cnt >= 200 && dark > 0;
    }

    /** صورة جديدة = الأصل زي ما هو + شريط التوقيع الأبيض تحته (الأصل مبيتلمسش). */
    private static Bitmap appendSignatureStrip(Bitmap src) {
        Bitmap strip = signatureStrip(src.getWidth());
        try {
            Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight() + strip.getHeight(),
                    Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawColor(Color.WHITE);
            c.drawBitmap(src, 0, 0, null);
            c.drawBitmap(strip, 0, src.getHeight(), null);
            if (!stripLooksOk(out, src.getHeight())) {
                out.recycle();
                throw new IllegalStateException("signature strip garbled");
            }
            return out;
        } finally {
            strip.recycle();
        }
    }

    /**
     * بيضيف شريط التوقيع المدمج تحت صورة جاهزة (سيستم/مشاركة من غير ورقة بيانات).
     * لو فشل بمقاس الصورة الكامل بيعيد المحاولة بمقاس أصغر — ومبيرجعش الصورة من غير توقيع
     * بصمت أبداً: لو فشل خالص بيرجع false والملف الناقص بيتمسح، والمنادي بيطلّع خطأ واضح.
     */
    static boolean addSignatureStrip(File src, File out, int q) {
        int[] sz = size(src);
        if (sz[0] <= 0 || sz[1] <= 0) return false;
        int[] caps = new int[]{0, 2400, 1600}; // 0 = المقاس الكامل
        for (int cap : caps) {
            if (cap > 0 && Math.max(sz[0], sz[1]) <= cap) continue; // هي هي المحاولة اللي فشلت
            Bitmap im = null, composed = null;
            try {
                im = decode(src, cap == 0 ? 100000 : cap, false);
                if (im == null) throw new IllegalStateException("signature strip decode");
                composed = appendSignatureStrip(im);
                if (!saveJpeg(composed, out, q)) throw new IllegalStateException("signature strip save");
                int[] z = size(out);
                if (out.length() <= 0 || z[0] != composed.getWidth() || z[1] != composed.getHeight())
                    throw new IllegalStateException("signature strip size");
                return true;
            } catch (Throwable t) {
                out.delete();
                new File(out.getAbsolutePath() + ".tmp").delete();
                System.gc();
            } finally {
                if (composed != null) composed.recycle();
                if (im != null) im.recycle();
            }
        }
        return false;
    }

    /** ورقة بعرض مرجعي w (زي _renderTag في A2R). */
    static Bitmap renderTag(float w, String name, String unit, String date, boolean batch, String pageLabel) {
        return renderTag(w, name, unit, date, batch, pageLabel, 0f);
    }

    /** capW > 0 (v7، تكبير ورقة الباتش بـ+): عرض الورقة ميعديش عرض الصورة، والكتابة بتكبر والورقة بتطول. */
    static Bitmap renderTag(float w, String name, String unit, String date, boolean batch, String pageLabel, float capW) {
        // الورقة زي ما كانت قبل التوقيع بالظبط: الاسم فوق بعرض الورقة كله، ومفيش مربع محجوز
        // ولا خط فاصل. التوقيع المدمج صغير ومقروء تحت على اليمين في الجزء الفاضي جنب سطر
        // التاريخ، وفي الباتش أصغر شوية من الإيصالات. رقم الصفحة صغير تحت على الشمال.
        Bitmap sig = outSignature(); // لو فك التوقيع فشل بيرمي خطأ — مفيش ورقة من غير توقيع بصمت
        float fs = w * TAG_FONT;
        String l1 = name + "  |  " + unit;
        String l2 = date;
        Paint p1 = null, p3 = null;
        Paint.FontMetrics fm = null, fm3 = null;
        float lh = 0, lh3 = 0, w1 = 0, w2 = 0, w3 = 0;
        float pad = 0, gap = 0, ch = 0, cw = 0, sigW = 0, sigH = 0;
        for (int i = 0; i < 6; i++) {
            p1 = textPaint(fs);
            fm = p1.getFontMetrics();
            lh = fm.descent - fm.ascent;
            w1 = p1.measureText(l1);
            w2 = p1.measureText(l2);
            p3 = null; w3 = 0; lh3 = 0; fm3 = null;
            if (pageLabel != null) {
                // رقم الصفحة بس وبخط صغير تحت على الشمال، بعيد عن الاسم فوق وعن التوقيع
                // تحت على اليمين فمفيش تداخل — بدل المربع الكبير والخط الفاصل اللي كانوا قبل كده
                p3 = textPaint(fs * 0.55f);
                w3 = p3.measureText(pageLabel);
                fm3 = p3.getFontMetrics();
                lh3 = fm3.descent - fm3.ascent;
            }
            // v6: ورقة الباتش «عريضة بس مش ضخمة»: هوامش أقل (0.35 بدل 0.6 من الخط، والمسافة بين السطرين 0.15 بدل 0.25)
            // وأقل نسبة ارتفاع/عرض BATCH_TAG_ASPECT — الورقة بتتمد بالعرض بدل ما تطول لما الاسم والوحدة قصيرين.
            pad = fs * (batch ? 0.35f : 0.3f);
            gap = fs * (batch ? 0.15f : 0.12f);
            ch = lh * 2 + gap + pad * 2;
            sigH = ch * (batch ? 0.34f : 0.40f);
            sigW = sigH * sig.getWidth() / (float) sig.getHeight();
            float textW = Math.max(w1, w2);
            cw = batch ? Math.min(w * 0.96f, Math.max(textW + pad * 2, ch / BATCH_TAG_ASPECT)) : w * 0.96f;
            if (batch && capW > 0 && cw > capW) cw = Math.max(textW + pad * 2, capW);
            // تصغير الخط عند الحاجة بس، وبحد أدنى عشان الورقة تفضل مقروءة: الاسم لازم يفضل
            // بعرض الورقة، وسطر التاريخ يسيب مكان التوقيع على اليمين ورقم الصفحة على الشمال.
            float l2Room = cw - sigW - w3 - pad * 4;
            if ((textW + pad * 2 > cw || w2 > l2Room) && fs > w * 0.032f) {
                float k = 1f;
                if (textW + pad * 2 > cw) k = Math.min(k, cw / (textW + pad * 2));
                if (w2 > l2Room && l2Room > 0) k = Math.min(k, l2Room / w2);
                fs = Math.max(w * 0.032f, fs * k);
                continue;
            }
            break;
        }
        int iw = (int) Math.ceil(cw), ih = (int) Math.ceil(ch);
        Bitmap bm = Bitmap.createBitmap(Math.max(1, iw), Math.max(1, ih), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        float sw = w * (batch ? 0.006f : 0.004f);
        float inset = batch ? sw / 2 : 0f;
        RectF rr = new RectF(inset, inset, cw - inset, ch - inset);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Color.WHITE);
        c.drawRoundRect(rr, fs * 0.5f, fs * 0.5f, fill);
        Paint st = new Paint(Paint.ANTI_ALIAS_FLAG);
        st.setStyle(Paint.Style.STROKE);
        st.setStrokeWidth(sw);
        st.setColor(Color.BLACK);
        c.drawRoundRect(rr, fs * 0.5f, fs * 0.5f, st);
        // الاسم فوق بعرض الورقة كلها في النص
        c.drawText(l1, (cw - w1) / 2, pad - fm.ascent, p1);
        // سطر التاريخ في مكانه الأصلي في النص، ويتزاح شمال بس لو هيخبط في التوقيع
        float l2MaxX = cw - pad - sigW - pad * 0.5f - w2;
        float l2MinX = pad + (p3 == null ? 0f : w3 + pad * 0.5f);
        c.drawText(l2, Math.max(l2MinX, Math.min((cw - w2) / 2, l2MaxX)), pad + lh + gap - fm.ascent, p1);
        if (p3 != null) c.drawText(pageLabel, pad, ch - pad * 0.6f - lh3 - fm3.ascent, p3);
        Paint sp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        c.drawBitmap(sig, null, new RectF(cw - pad - sigW, ch - pad * 0.6f - sigH, cw - pad, ch - pad * 0.6f), sp);
        return bm;
    }

    /** ورقة عرضها النهائي targetW بالبكسل (نفس طريقة A2R: مرجع 1000 وبعدين نفس النسبة). */
    static Bitmap tagAtWidth(float targetW, String name, String unit, String date, boolean batch, String pageLabel) {
        return tagAtWidth(targetW, name, unit, date, batch, pageLabel, 1f);
    }

    /** v7: s > 1 = ورقة الباتش متكبّرة بـ+ (الكتابة × s، والعرض أقصاه targetW / s = عرض الصورة). s ≤ 1 = زي v6 بالظبط. */
    static Bitmap tagAtWidth(float targetW, String name, String unit, String date, boolean batch, String pageLabel, float s) {
        Bitmap ref = renderTag(1000f, name, unit, date, batch, pageLabel);
        float rw = ref.getWidth();
        ref.recycle();
        return renderTag(1000f * targetW / Math.max(1f, rw), name, unit, date, batch, pageLabel, s > 1f ? targetW / s : 0f);
    }

    /** v7: عرض الكتابة نفسها ÷ عرض الورقة (مرجع 1000) — علشان + ميكبّرش الورقة لحد ما الكتابة تخرج برا الصورة. */
    static float tagContent(String name, String unit, String date) {
        float fs = 1000f * TAG_FONT;
        Paint p1 = textPaint(fs);
        float textW = Math.max(p1.measureText(name + "  |  " + unit), p1.measureText(date));
        Bitmap ref = renderTag(1000f, name, unit, date, true, null);
        float iw = ref.getWidth();
        ref.recycle();
        return (textW + fs * 0.35f * 2) / Math.max(1f, iw);
    }

    /** نسبة الارتفاع للعرض في ورقة الباتش (للمعاينة في الواجهة). */
    static float tagAspect(String name, String unit, String date, boolean batch) {
        Bitmap ref = renderTag(1000f, name, unit, date, batch, null);
        float a = ref.getHeight() / (float) ref.getWidth();
        ref.recycle();
        return a;
    }

    /**
     * v7.5 «ضيف باتش»: كذا صورة باتش جنب بعض في صورة واحدة — نفس الطول، فاصل أبيض، أكتر من 3 → صف تاني.
     * band = مكان ورقة البيانات (نسبة من العرض) تحت أو فوق. نفس الحساب بالظبط في الموقع (web shim mergeLayout).
     * returns {w, h} أو null.
     */
    static int[] mergeLayoutSize(int[] ws, int[] hs, double band, double maxPix, double maxSide, int[] outX, int[] outY, int[] outW, int[] outH, boolean top) {
        int n = ws.length;
        if (n < 1) return null;
        double H = hs[0];
        for (int i = 1; i < n; i++) H = Math.min(H, hs[i]);
        int per = n <= 3 ? n : Math.min(3, (n + 1) / 2);
        int rows = (n + per - 1) / per;
        double gap = Math.max(8, Math.round(H * 0.025));
        double[] sw = new double[n];
        double W = 0;
        for (int r = 0; r < rows; r++) {
            double rw = gap;
            for (int i = r * per; i < Math.min(n, (r + 1) * per); i++) { sw[i] = ws[i] * H / hs[i]; rw += sw[i] + gap; }
            W = Math.max(W, rw);
        }
        double bd = band > 0 ? Math.ceil(band * W) + gap : 0;
        double Ht = rows * H + gap * (rows + 1) + bd;
        double k = Math.min(1.0, Math.min(Math.sqrt(maxPix / (W * Ht)), maxSide / Math.max(W, Ht)));
        int Hs = Math.max(1, (int) Math.round(H * k)), g = Math.max(4, (int) Math.round(gap * k));
        int[] wi = new int[n];
        int Wt = 0;
        for (int r = 0; r < rows; r++) {
            int rw = g;
            for (int i = r * per; i < Math.min(n, (r + 1) * per); i++) { wi[i] = Math.max(1, (int) Math.round(sw[i] * k)); rw += wi[i] + g; }
            Wt = Math.max(Wt, rw);
        }
        int b2 = band > 0 ? (int) Math.ceil(band * Wt) + g : 0;
        int Hh = rows * Hs + g * (rows + 1) + b2;
        for (int r = 0; r < rows; r++) {
            int rw = g;
            for (int i = r * per; i < Math.min(n, (r + 1) * per); i++) rw += wi[i] + g;
            int x = (Wt - rw) / 2 + g, y = (top ? b2 : 0) + g + r * (Hs + g);
            for (int i = r * per; i < Math.min(n, (r + 1) * per); i++) {
                outX[i] = x; outY[i] = y; outW[i] = wi[i]; outH[i] = Hs;
                x += wi[i] + g;
            }
        }
        return new int[]{Wt, Hh, g};
    }

    // v7.6: الأبيض الفاضي تحت ورقة الباتش (بعد آخر سطر) — نفس blankKeep في الموقع بالظبط (بحد أقصى 35%، وبيفضل 3% هامش)
    static double blankKeepRows(int[] px, int w, int h) {
        int lim = Math.max(1, (int) Math.floor(w * 0.004)), blank = 0;
        for (int y = h - 1; y >= 0; y--) {
            int dark = 0;
            for (int x = 0; x < w; x++) {
                int c = px[y * w + x];
                if (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114 < 160000) dark++;
            }
            if (dark > lim) break;
            blank++;
        }
        int cut = blank - (int) Math.round(h * 0.03);
        if (cut < Math.round(h * 0.04)) return 1;
        return Math.max(0.65, 1 - cut / (double) h);
    }

    static double blankKeep(File f, int w0, int h0) {
        Bitmap b = null, s2 = null;
        try {
            double k = Math.min(1.0, 400.0 / Math.max(w0, h0));
            int w = Math.max(1, (int) Math.round(w0 * k)), h = Math.max(1, (int) Math.round(h0 * k));
            b = decode(f, 400, false);
            if (b == null) return 1;
            s2 = (b.getWidth() == w && b.getHeight() == h) ? b : Bitmap.createScaledBitmap(b, w, h, true);
            int[] px = new int[w * h];
            s2.getPixels(px, 0, w, 0, 0, w, h);
            return blankKeepRows(px, w, h);
        } catch (Throwable t) {
            return 1;
        } finally {
            if (s2 != null && s2 != b) s2.recycle();
            if (b != null) b.recycle();
        }
    }

    static int[] mergeBatch(File[] src, File out, File thumb, double band, boolean top, double maxPix, double maxSide, int q) {
        int n = src.length;
        int[] ws = new int[n], hs = new int[n];
        double[] keep = new double[n];
        for (int i = 0; i < n; i++) {
            int[] z = size(src[i]);
            if (z[0] <= 0 || z[1] <= 0) return null;
            keep[i] = blankKeep(src[i], z[0], z[1]);
            ws[i] = z[0]; hs[i] = Math.max(1, (int) Math.round(z[1] * keep[i]));
        }
        for (int tries = 0; tries < 4; tries++) {
            int[] X = new int[n], Y = new int[n], WW = new int[n], HH = new int[n];
            int[] wh = mergeLayoutSize(ws, hs, band, maxPix, maxSide, X, Y, WW, HH, top);
            if (wh == null) return null;
            Bitmap c = null;
            try {
                c = Bitmap.createBitmap(wh[0], wh[1], Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(c);
                cv.drawColor(Color.WHITE);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                for (int i = 0; i < n; i++) {
                    Bitmap b = decode(src[i], Math.max(WW[i], HH[i]) + 2, false);
                    if (b == null) { c.recycle(); return null; }
                    int sh = Math.max(1, Math.min(b.getHeight(), (int) Math.round(b.getHeight() * keep[i])));
                    cv.drawBitmap(b, new Rect(0, 0, b.getWidth(), sh), new RectF(X[i], Y[i], X[i] + WW[i], Y[i] + HH[i]), p);
                    b.recycle();
                }
                if (!saveJpeg(c, out, q)) { c.recycle(); return null; }
                float k = Math.min(1f, 260f / Math.max(wh[0], wh[1]));
                Bitmap t = Bitmap.createScaledBitmap(c, Math.max(1, Math.round(wh[0] * k)), Math.max(1, Math.round(wh[1] * k)), true);
                saveJpeg(t, thumb, 75);
                if (t != c) t.recycle();
                c.recycle();
                int y0 = Integer.MAX_VALUE, y1 = 0;
                for (int i = 0; i < n; i++) { y0 = Math.min(y0, Y[i]); y1 = Math.max(y1, Y[i] + HH[i]); }
                return new int[]{wh[0], wh[1], y0, y1, wh[2]};
            } catch (OutOfMemoryError e) {
                if (c != null) c.recycle();
                System.gc();
                maxPix = maxPix / 2;
            }
        }
        return null;
    }

    /** الباتش + الورقة فوق الصورة في مكانها (cx, cy, s نسب من عرض الصورة زي TagPos في A2R). */
    static boolean composeBatch(File src, File out, float cx, float cy, float s, boolean on,
                                String name, String unit, String date) {
        return composeBatch(src, out, cx, cy, s, on, name, unit, date, null);
    }

    /**
     * حفظ ناتج الباتش: بالورقة (التوقيع جواها تحت يمين) زي ما هو، ومن غير ورقة
     * شريط التوقيع الأبيض تحت الصورة بعد القص (مش بيغطي بيانات). لو التركيب فشل
     * بالمقاس الكامل بيعيد بمقاس أصغر، ولو فشل خالص بيرجع false والملف الناقص
     * بيتمسح — مفيش صورة من غير توقيع بتطلع بصمت.
     */
    private static boolean saveBatchOut(Bitmap fin, File out, boolean on) {
        if (on) return saveJpeg(fin, out, 95);
        int[] caps = new int[]{0, 2400, 1600}; // 0 = المقاس الكامل
        for (int cap : caps) {
            if (cap > 0 && fin.getWidth() <= cap) continue; // هي هي المحاولة اللي فشلت
            Bitmap scaled = null, composed = null;
            try {
                Bitmap cur = fin;
                if (cap > 0) {
                    scaled = Bitmap.createScaledBitmap(fin, cap,
                            Math.max(1, Math.round(fin.getHeight() * cap / (float) fin.getWidth())), true);
                    cur = scaled;
                }
                composed = appendSignatureStrip(cur);
                if (!saveJpeg(composed, out, 95)) throw new IllegalStateException("batch signature save");
                int[] z = size(out);
                if (out.length() <= 0 || z[0] != composed.getWidth() || z[1] != composed.getHeight())
                    throw new IllegalStateException("batch signature size");
                return true;
            } catch (Throwable t) {
                out.delete();
                new File(out.getAbsolutePath() + ".tmp").delete();
                System.gc();
            } finally {
                if (composed != null) composed.recycle();
                if (scaled != null && scaled != fin) scaled.recycle();
            }
        }
        return false;
    }

    /** v7.6: pa = {أول سطر في الباتشات، آخر سطر، الهامش} للصورة المجمعة بس — الأبيض الزيادة فوق/تحت الباتشات والورقة بيتقص. */
    static int[][] cropRows(int[] pa, int Hd, double ty0, double ty1) {
        if (pa == null || pa.length < 3) return null;
        double g = pa[2] > 0 ? pa[2] : 4, p0 = pa[0], p1 = pa[1];
        int top = (int) Math.floor(Math.max(0, Math.min(p0, ty0) - g));
        int bot = (int) Math.ceil(Math.min(Hd, Math.max(p1, ty1) + g));
        if (bot - top < 16) return null;
        int[][] sg;
        if (ty1 > ty0 && ty0 > p1 + 2 * g) sg = new int[][]{{top, (int) Math.ceil(p1 + g)}, {(int) Math.floor(ty0), bot}};
        else if (ty1 > ty0 && ty1 < p0 - 2 * g) sg = new int[][]{{top, (int) Math.ceil(ty1)}, {(int) Math.floor(p0 - g), bot}};
        else sg = new int[][]{{top, bot}};
        if (sg.length == 1 && top <= 0 && bot >= Hd) return null;
        return sg;
    }

    static boolean composeBatch(File src, File out, float cx, float cy, float s, boolean on,
                                String name, String unit, String date, int[] pa) {
        Bitmap b = decode(src, 100000, true);
        if (b == null) return false;
        try {
            double ty0 = 1e9, ty1 = -1e9;
            if (on) {
                float W = b.getWidth();
                Bitmap t = tagAtWidth(W * s, name, unit, date, true, null, s);
                Canvas c = new Canvas(b);
                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                ty0 = cy * W - t.getHeight() / 2f;
                ty1 = ty0 + t.getHeight();
                c.drawBitmap(t, cx * W - t.getWidth() / 2f, (float) ty0, p);
                t.recycle();
            }
            int[][] cr = cropRows(pa, b.getHeight(), ty0, ty1);
            if (cr != null) {
                Bitmap c2 = null;
                try {
                    int hh = 0, yy = 0, W2 = b.getWidth();
                    for (int[] r : cr) hh += r[1] - r[0];
                    c2 = Bitmap.createBitmap(W2, hh, Bitmap.Config.ARGB_8888);
                    Canvas cc = new Canvas(c2);
                    cc.drawColor(Color.WHITE);
                    for (int[] r : cr) {
                        cc.drawBitmap(b, new Rect(0, r[0], W2, r[1]), new Rect(0, yy, W2, yy + r[1] - r[0]), null);
                        yy += r[1] - r[0];
                    }
                } catch (OutOfMemoryError e) {
                    if (c2 != null) c2.recycle();
                    c2 = null; // الذاكرة مكفتش → بتتحفظ من غير قص
                }
                if (c2 != null) {
                    try { return saveBatchOut(c2, out, on); } finally { c2.recycle(); }
                }
            }
            return saveBatchOut(b, out, on);
        } finally {
            b.recycle();
        }
    }
}
