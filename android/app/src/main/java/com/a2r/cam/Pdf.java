package com.a2r.cam;

import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Locale;

/**
 * PDF الإيصالات بنفس تقسيم A2R: كل صفحة عرضها 595 = شريط أبيض فيه الورقة (رقم الصفحة) + صورة الإيصال.
 * الصور بتتكتب في الملف زي ما هي (JPEG) من غير فك، عشان الذاكرة على الموبايلات الضعيفة.
 */
final class Pdf {
    private Pdf() {}

    private static final class Out {
        final OutputStream o; long n = 0;
        Out(OutputStream o) { this.o = o; }
        void s(String t) throws IOException { byte[] b = t.getBytes("ISO-8859-1"); o.write(b); n += b.length; }
        void b(byte[] b, int len) throws IOException { o.write(b, 0, len); n += len; }
    }

    private static String f(float v) { return String.format(Locale.US, "%.2f", v); }

    static boolean build(File[] imgs, File out, String name, String unit, String date, boolean[] nt, String keywords) {
        FileOutputStream fo = null;
        File tmp = new File(out.getAbsolutePath() + ".tmp");
        try {
            fo = new FileOutputStream(tmp);
            Out w = new Out(new java.io.BufferedOutputStream(fo, 65536));
            int n = imgs.length;
            ArrayList<Long> offs = new ArrayList<Long>();
            offs.add(0L);
            // 1 catalog, 2 pages, then per page: img, tagImg, content, page  (4 objects)
            int total = 3 + 4 * n; // +1 لبيانات الـPDF الداخلية (القراية الأولية)
            for (int i = 0; i <= total; i++) offs.add(0L);
            w.s("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n");
            offs.set(1, w.n);
            w.s("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
            StringBuilder kids = new StringBuilder();
            for (int i = 0; i < n; i++) kids.append(6 + 4 * i).append(" 0 R ");
            offs.set(2, w.n);
            w.s("2 0 obj\n<< /Type /Pages /Kids [" + kids + "] /Count " + n + " >>\nendobj\n");
            final float pageW = 595f, pad = pageW * 0.02f;
            byte[] buf = new byte[65536];
            for (int i = 0; i < n; i++) {
                int im = 3 + 4 * i, tg = 4 + 4 * i, ct = 5 + 4 * i, pg = 6 + 4 * i;
                int[] sz = Img.size(imgs[i]);
                if (sz[0] <= 0 || sz[1] <= 0) throw new IOException("bad image " + i);
                long len = imgs[i].length();
                offs.set(im, w.n);
                w.s(im + " 0 obj\n<< /Type /XObject /Subtype /Image /Width " + sz[0] + " /Height " + sz[1]
                        + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length " + len + " >>\nstream\n");
                FileInputStream in = new FileInputStream(imgs[i]);
                int r;
                while ((r = in.read(buf)) > 0) w.b(buf, r);
                in.close();
                w.s("\nendstream\nendobj\n");
                // الورقة (بعرض مناسب للطباعة والتوقيع جواها تحت يمين) — وصفحة ملف جاهز (nt)
                // من غير ورقة بيانات بيتحط تحتها شريط التوقيع الأبيض (التوقيع شماله ~١١٪)،
                // من غير ما يغطي بيانات الصفحة. لو رسم التوقيع فشل الـPDF كله بيفشل بخطأ
                // واضح بدل ما يطلع ناقص بصمت.
                boolean noTag = nt != null && i < nt.length && nt[i];
                Bitmap t = noTag ? Img.signatureStrip(1400)
                        : Img.tagAtWidth(1400f * 0.96f, name, unit, date, false, (i + 1) + " / " + n);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                Bitmap flat = Bitmap.createBitmap(t.getWidth(), t.getHeight(), Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(flat);
                c.drawColor(0xFFFFFFFF);
                c.drawBitmap(t, 0, 0, null);
                flat.compress(Bitmap.CompressFormat.JPEG, 95, bo);
                int tw = t.getWidth(), th = t.getHeight();
                t.recycle(); flat.recycle();
                byte[] tb = bo.toByteArray();
                offs.set(tg, w.n);
                w.s(tg + " 0 obj\n<< /Type /XObject /Subtype /Image /Width " + tw + " /Height " + th
                        + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length " + tb.length + " >>\nstream\n");
                w.b(tb, tb.length);
                w.s("\nendstream\nendobj\n");
                float imgH = pageW * sz[1] / (float) sz[0];
                float tW = pageW * 0.96f, tH = tW * th / (float) tw;
                float band = tH + pad * 2;
                float sigH = noTag ? pageW * th / (float) tw : 0f; // شريط التوقيع بعرض الصفحة كلها تحت الصورة
                float pageH = noTag ? imgH + sigH + 1 : band + imgH + 1;
                String cs = noTag
                        ? "q " + f(pageW) + " 0 0 " + f(imgH) + " 0 " + f(sigH) + " cm /Im0 Do Q"
                                + "\nq " + f(pageW) + " 0 0 " + f(sigH) + " 0 0 cm /Tg0 Do Q"
                        : "q " + f(pageW) + " 0 0 " + f(imgH) + " 0 0 cm /Im0 Do Q"
                                + "\nq " + f(tW) + " 0 0 " + f(tH) + " " + f((pageW - tW) / 2) + " " + f(imgH + 1 + pad) + " cm /Tg0 Do Q";
                offs.set(ct, w.n);
                w.s(ct + " 0 obj\n<< /Length " + cs.length() + " >>\nstream\n" + cs + "\nendstream\nendobj\n");
                offs.set(pg, w.n);
                w.s(pg + " 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + f(pageW) + " " + f(pageH)
                        + "] /Resources << /XObject << /Im0 " + im + " 0 R /Tg0 " + tg + " 0 R >> >> /Contents " + ct + " 0 R >>\nendobj\n");
            }
            int info = total;
            offs.set(info, w.n);
            w.s(info + " 0 obj\n<< /Producer (A2R-CAM)" + (keywords != null && keywords.length() > 0 ? " /Keywords (" + keywords + ")" : "") + " >>\nendobj\n");
            long xr = w.n;
            StringBuilder x = new StringBuilder();
            x.append("xref\n0 ").append(total + 1).append("\n0000000000 65535 f \n");
            for (int i = 1; i <= total; i++) x.append(String.format(Locale.US, "%010d 00000 n \n", offs.get(i)));
            x.append("trailer\n<< /Size ").append(total + 1).append(" /Root 1 0 R /Info ").append(info).append(" 0 R >>\nstartxref\n").append(xr).append("\n%%EOF\n");
            w.s(x.toString());
            w.o.flush();
            w.o.close();
            fo = null;
            if (out.exists()) out.delete();
            return tmp.renameTo(out);
        } catch (Throwable e) {
            try { if (fo != null) fo.close(); } catch (Throwable t) { /* ignore */ }
            tmp.delete(); // مفيش PDF ناقص يفضل ورا الفشل
            return false;
        }
    }
}
