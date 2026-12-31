package com.plza.recomp;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

public final class ObbInstaller {
    private ObbInstaller() {}

    private static final String TAG = "plza";
    private static final long HEADROOM_BYTES = 512L << 20;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile boolean running;

    public interface Callback {
        void onProgress(String phase, String currentPath, long bytesDone, long bytesTotal, int filesDone, int filesTotal, long bytesPerSec);
        void onDone(boolean ok, String error);
    }

    public static boolean isRunning() { return running; }

    public static File extRoot(Context c) {
        File d = c.getExternalFilesDir(null);
        return d != null ? d : c.getFilesDir();
    }

    public static File installDir(Context c) { return new File(extRoot(c), "plza"); }
    public static File gameNup(Context c) { return new File(installDir(c), "game.nup"); }
    public static File packDir(Context c) { return new File(installDir(c), "pack"); }
    public static File iconFile(Context c) { return new File(installDir(c), "icon.png"); }
    public static File obbDir(Context c) { return c.getObbDir(); }

    public static String expectedObbName(Context c) {
        return ObbFormat.expectedName(BuildConfig.VERSION_CODE, c.getPackageName());
    }

    public static File findObb(Context c) {
        return ObbFormat.findBestObb(c.getObbDir(), c.getPackageName(), BuildConfig.VERSION_CODE);
    }

    public static boolean isInstalled(Context c) {
        return ObbFormat.isInstalled(installDir(c));
    }

    public static long freeBytes(Context c) {
        File dir = extRoot(c);
        if (!dir.exists()) dir.mkdirs();
        return dir.getUsableSpace();
    }

    public static boolean hasSpaceFor(Context c, long totalBytes) {
        return totalBytes + HEADROOM_BYTES <= freeBytes(c);
    }

    public static boolean deleteObb(Context c) {
        File dir = c.getObbDir();
        if (dir == null || !dir.isDirectory()) return true;
        File[] list = dir.listFiles();
        if (list == null) return true;
        Pattern p = Pattern.compile("^main\\..*\\.obb$", Pattern.CASE_INSENSITIVE);
        boolean ok = true;
        for (File f : list) {
            if (f.isFile() && p.matcher(f.getName()).matches()) {
                if (!f.delete()) ok = false;
            }
        }
        return ok;
    }

    /** One-time import of staged GPU drivers and Mesa shader cache placed into external files during package migration. */
    public static void importStagedData(Context c) {
        File ext = extRoot(c);
        File drvImport = new File(ext, "gpu_drivers_import");
        if (drvImport.isDirectory()) {
            boolean allOk = true;
            File[] kids = drvImport.listFiles();
            if (kids != null) {
                File dstRoot = DriverManager.root(c);
                for (File f : kids) {
                    if (f.isDirectory() && new File(f, "meta.json").isFile()) {
                        File dst = new File(dstRoot, f.getName());
                        try {
                            copyDir(f, dst);
                            if (PlzaPrefs.gpuDriver(c).isEmpty()) {
                                PlzaPrefs.setGpuDriver(c, f.getName());
                            }
                            Log.i(TAG, "Imported staged GPU driver: " + f.getName());
                        } catch (IOException e) {
                            allOk = false;
                            Log.w(TAG, "Failed importing driver " + f.getName() + ": " + e.getMessage());
                        }
                    }
                }
            }
            if (allOk) ObbFormat.deleteTree(drvImport);
        }

        File cacheImport = new File(ext, "cache_import");
        if (cacheImport.isDirectory()) {
            boolean allOk = true;
            File[] kids = cacheImport.listFiles();
            if (kids != null) {
                File dstCache = c.getCacheDir();
                for (File f : kids) {
                    if (f.isDirectory()) {
                        try {
                            copyDir(f, new File(dstCache, f.getName()));
                            Log.i(TAG, "Imported staged cache: " + f.getName());
                        } catch (IOException e) {
                            allOk = false;
                            Log.w(TAG, "Failed importing cache " + f.getName() + ": " + e.getMessage());
                        }
                    }
                }
            }
            if (allOk) ObbFormat.deleteTree(cacheImport);
        }

        ensureFirmwareFonts(c);
    }

    public static void ensureFirmwareFonts(Context c) {
        File src = new File(installDir(c), "firmware/fonts");
        File dst = new File(c.getFilesDir(), "firmware/fonts");
        if (!src.isDirectory()) return;
        File std = new File(dst, "standard.ttf");
        if (std.isFile() && std.length() > 0) return;
        try {
            copyDir(src, dst);
        } catch (IOException e) {
            Log.w(TAG, "Firmware font copy failed: " + e.getMessage());
        }
    }

    public static void installFromFile(Context c, File obbFile, AtomicBoolean cancel, Callback cb) {
        if (running) { cb.onDone(false, "An OBB install is already running."); return; }
        Context app = c.getApplicationContext();
        running = true;
        new Thread(() -> {
            PowerManager.WakeLock wl = acquireWakeLock(app);
            long started = System.nanoTime();
            try {
                ObbFormat.Manifest m = ObbFormat.readManifest(obbFile);
                if (!hasSpaceFor(app, m.totalBytes)) {
                    throw new IOException("Not enough free storage: need " + gib(m.totalBytes + HEADROOM_BYTES)
                            + " GiB free (" + gib(freeBytes(app)) + " GiB available).");
                }
                ObbFormat.installFromZipFile(obbFile, installDir(app), cancel, (phase, path, done, total, fd, ft) -> {
                    long bps = speed(started, done);
                    UI.post(() -> cb.onProgress(phase, path, done, total, fd, ft, bps));
                });
                ensureFirmwareFonts(app);
                UI.post(() -> cb.onDone(true, null));
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "OBB file install failed: " + e.getMessage());
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                UI.post(() -> cb.onDone(false, msg));
            } finally {
                running = false;
                releaseWakeLock(wl);
            }
        }, "plza-obb-install").start();
    }

    public static void installFromUri(Context c, Uri uri, AtomicBoolean cancel, Callback cb) {
        if (running) { cb.onDone(false, "An OBB install is already running."); return; }
        Context app = c.getApplicationContext();
        running = true;
        new Thread(() -> {
            PowerManager.WakeLock wl = acquireWakeLock(app);
            long started = System.nanoTime();
            try {
                String name = queryName(app, uri);
                long size = querySize(app, uri);
                if (size > 0 && !hasSpaceFor(app, size)) {
                    throw new IOException("Not enough free storage: need about " + gib(size + HEADROOM_BYTES)
                            + " GiB free (" + gib(freeBytes(app)) + " GiB available).");
                }
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("Cannot open the selected OBB file.");
                    ObbFormat.installFromInputStream(in, name, size, installDir(app), cancel, (phase, path, done, total, fd, ft) -> {
                        long bps = speed(started, done);
                        UI.post(() -> cb.onProgress(phase, path, done, total, fd, ft, bps));
                    });
                }
                ensureFirmwareFonts(app);
                UI.post(() -> cb.onDone(true, null));
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "OBB URI install failed: " + e.getMessage());
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                UI.post(() -> cb.onDone(false, msg));
            } finally {
                running = false;
                releaseWakeLock(wl);
            }
        }, "plza-obb-import").start();
    }

    private static void copyDir(File src, File dst) throws IOException {
        if (!src.isDirectory()) return;
        if (!dst.isDirectory() && !dst.mkdirs()) throw new IOException("Cannot create " + dst);
        File[] list = src.listFiles();
        if (list == null) return;
        for (File f : list) {
            File out = new File(dst, f.getName());
            if (f.isDirectory()) copyDir(f, out);
            else if (f.isFile()) Files.copy(f.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static long speed(long startNs, long bytes) {
        double secs = Math.max(0.05, (System.nanoTime() - startNs) / 1e9);
        return (long) (bytes / secs);
    }

    private static PowerManager.WakeLock acquireWakeLock(Context c) {
        try {
            PowerManager pm = c.getSystemService(PowerManager.class);
            if (pm == null) return null;
            PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "plza:obb");
            wl.acquire(60 * 60_000L);
            return wl;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void releaseWakeLock(PowerManager.WakeLock wl) {
        if (wl != null && wl.isHeld()) {
            try { wl.release(); } catch (RuntimeException ignored) {}
        }
    }

    private static String queryName(Context c, Uri uri) {
        try (Cursor cur = c.getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) return cur.getString(0);
        } catch (RuntimeException ignored) {}
        return "picked.obb";
    }

    private static long querySize(Context c, Uri uri) {
        try (Cursor cur = c.getContentResolver().query(uri, new String[] {OpenableColumns.SIZE}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) return cur.getLong(0);
        } catch (RuntimeException ignored) {}
        return 0;
    }

    public static String gib(long bytes) {
        return String.format(Locale.ROOT, "%.2f", bytes / (double) (1L << 30));
    }
}
