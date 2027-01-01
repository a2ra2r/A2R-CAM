package com.a2r.cam;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * مزوّد ملفات بسيط (بدل androidx FileProvider) علشان التطبيق يشتغل من أندرويد 4.1:
 * content://com.a2r.cam.fp/<root>/<name>  — root: c (cache) | f (files) | e (external files) | x (external cache) | p (الصور العامة)
 */
public class Files extends ContentProvider {
    static final String AUTH = "com.a2r.cam.fp";

    @Override
    public boolean onCreate() { return true; }

    static File root(Context c, String r) {
        if ("c".equals(r)) return c.getCacheDir();
        if ("f".equals(r)) return c.getFilesDir();
        if ("x".equals(r)) return c.getExternalCacheDir();
        if ("e".equals(r)) return c.getExternalFilesDir(null);
        if ("p".equals(r)) return MainActivity.publicBase();
        return null;
    }

    static Uri uriFor(Context c, File f) {
        String[] rs = {"f", "c", "e", "x", "p"};
        try {
            String p = f.getCanonicalPath();
            for (String r : rs) {
                File d = root(c, r);
                if (d == null) continue;
                String dp = d.getCanonicalPath();
                if (p.startsWith(dp + "/")) {
                    return new Uri.Builder().scheme("content").authority(AUTH)
                            .appendPath(r).appendEncodedPath(Uri.encode(p.substring(dp.length() + 1), "/")).build();
                }
            }
        } catch (Exception e) {
            // ignore
        }
        return null;
    }

    private File fileOf(Uri u) throws FileNotFoundException {
        java.util.List<String> seg = u.getPathSegments();
        if (seg.size() < 2) throw new FileNotFoundException();
        File d = root(getContext(), seg.get(0));
        if (d == null) throw new FileNotFoundException();
        StringBuilder rel = new StringBuilder();
        for (int i = 1; i < seg.size(); i++) { if (i > 1) rel.append('/'); rel.append(seg.get(i)); }
        try {
            File f = new File(d, rel.toString()).getCanonicalFile();
            if (!f.getPath().startsWith(d.getCanonicalPath() + "/")) throw new FileNotFoundException();
            return f;
        } catch (java.io.IOException e) {
            throw new FileNotFoundException();
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = fileOf(uri);
        int m;
        if (mode != null && mode.contains("w")) {
            File p = f.getParentFile();
            if (p != null) p.mkdirs();
            m = ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE;
        } else m = ParcelFileDescriptor.MODE_READ_ONLY;
        return ParcelFileDescriptor.open(f, m);
    }

    @Override
    public String getType(Uri uri) {
        String n = uri.getLastPathSegment();
        if (n == null) return "application/octet-stream";
        n = n.toLowerCase();
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".apk")) return "application/vnd.android.package-archive";
        return "application/octet-stream";
    }

    @Override
    public Cursor query(Uri uri, String[] proj, String sel, String[] args, String sort) {
        File f;
        try { f = fileOf(uri); } catch (FileNotFoundException e) { return null; }
        if (proj == null) proj = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        String[] cols = new String[proj.length];
        Object[] vals = new Object[proj.length];
        int k = 0;
        for (String c : proj) {
            if (OpenableColumns.DISPLAY_NAME.equals(c)) { cols[k] = c; vals[k++] = f.getName(); }
            else if (OpenableColumns.SIZE.equals(c)) { cols[k] = c; vals[k++] = f.length(); }
        }
        String[] c2 = new String[k]; Object[] v2 = new Object[k];
        System.arraycopy(cols, 0, c2, 0, k); System.arraycopy(vals, 0, v2, 0, k);
        MatrixCursor mc = new MatrixCursor(c2, 1);
        mc.addRow(v2);
        return mc;
    }

    @Override
    public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }

    @Override
    public int delete(Uri uri, String s, String[] a) { return 0; }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
