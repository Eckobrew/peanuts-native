package dev.peanuts.obb;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.util.Log;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.app.AppStorage;
import dev.peanuts.app.BuildConfig;
import dev.peanuts.app.StandaloneBridge;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Android wrapper for Pokémon Legends: Z-A OBB installation: discovers main.&lt;versionCode&gt;.dev.nxnative.android.plza.obb
 * inside Context.getObbDir() (zero MANAGE_EXTERNAL_STORAGE needed), unpacks and verifies into AppStorage.root/plza,
 * copies optional icon.png and firmware fonts/miimodel into PeanutsPrefs directories, and registers the game.
 */
public final class ObbInstaller {
    private ObbInstaller() {}

    private static final String TAG = "PlzaObb";
    private static final long HEADROOM_BYTES = 512L << 20;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile boolean running;

    public interface Callback {
        void onProgress(String phase, String currentPath, long bytesDone, long bytesTotal, int filesDone, int filesTotal, long bytesPerSec);
        void onDone(boolean ok, String error);
    }

    public static boolean isRunning() { return running; }

    public static File installDir(Context c) { return new File(AppStorage.root(c), "plza"); }
    public static File gameNup(Context c) { return new File(installDir(c), "game.nup"); }
    public static File packDir(Context c) { return new File(installDir(c), "pack"); }

    public static File obbDir(Context c) { return c.getObbDir(); }

    public static String expectedObbName(Context c) {
        return ObbFormat.expectedName(BuildConfig.VERSION_CODE, c.getPackageName());
    }

    public static File findObb(Context c) {
        return ObbFormat.findBestObb(c.getObbDir(), c.getPackageName(), BuildConfig.VERSION_CODE);
    }

    public static boolean isInstalled(Context c) { return ObbFormat.isInstalled(installDir(c)); }

    public static boolean matchesObb(Context c, File obb) { return ObbFormat.matchesObb(installDir(c), obb); }

    public static long freeBytes(Context c) {
        File dir = AppStorage.root(c);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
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
        Pattern p = Pattern.compile("^main\\.(\\d+)\\." + Pattern.quote(c.getPackageName()) + "\\.obb$");
        boolean ok = true;
        for (File f : list) {
            if (f.isFile() && p.matcher(f.getName()).matches()) {
                if (!f.delete()) ok = false;
            }
        }
        return ok;
    }

    public static void installFromFile(Context c, File obbFile, AtomicBoolean cancel, Callback cb) {
        if (running) { cb.onDone(false, "An OBB install is already running."); return; }
        Context app = c.getApplicationContext();
        running = true;
        new Thread(() -> {
            PowerManager.WakeLock wl = acquireWakeLock(app);
            long[] started = {System.nanoTime()};
            try {
                ObbFormat.Manifest m = ObbFormat.readManifest(obbFile);
                if (!hasSpaceFor(app, m.totalBytes)) {
                    throw new IOException("Not enough free storage: need " + gib(m.totalBytes + HEADROOM_BYTES)
                            + " GiB free (" + gib(freeBytes(app)) + " GiB available).");
                }
                ObbFormat.installFromZipFile(obbFile, installDir(app), cancel, (phase, path, done, total, fd, ft) -> {
                    long bps = speed(started[0], done);
                    UI.post(() -> cb.onProgress(phase, path, done, total, fd, ft, bps));
                });
                finalizeInstall(app, m.name);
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
            long[] started = {System.nanoTime()};
            try {
                String name = queryName(app, uri);
                long size = querySize(app, uri);
                if (size > 0 && !hasSpaceFor(app, size)) {
                    throw new IOException("Not enough free storage: need about " + gib(size + HEADROOM_BYTES)
                            + " GiB free (" + gib(freeBytes(app)) + " GiB available).");
                }
                ObbFormat.Manifest m;
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("Cannot open the selected OBB file.");
                    m = ObbFormat.installFromInputStream(in, name, size, installDir(app), cancel, (phase, path, done, total, fd, ft) -> {
                        long bps = speed(started[0], done);
                        UI.post(() -> cb.onProgress(phase, path, done, total, fd, ft, bps));
                    });
                }
                finalizeInstall(app, m.name);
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

    /** Copies optional icon.png + firmware files and registers the installed game with the launcher. */
    public static void finalizeInstall(Context c, String name) {
        File root = installDir(c);
        File icon = new File(root, "icon.png");
        if (icon.isFile() && icon.length() > 0) {
            File outDir = PeanutsPrefs.iconsDir(c);
            if (outDir.isDirectory() || outDir.mkdirs()) {
                try {
                    Files.copy(icon.toPath(), new File(outDir, ObbFormat.TITLE_ID + ".png").toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    Log.w(TAG, "icon copy failed: " + e.getMessage());
                }
            }
        }
        copyDirIfPresent(new File(root, "firmware/fonts"), PeanutsPrefs.fontsDir(c));
        copyDirIfPresent(new File(root, "firmware/miimodel"), PeanutsPrefs.miiModelDir(c));
        StandaloneBridge.registerGame(c, ObbFormat.TITLE_ID, name != null && !name.isEmpty() ? name : "Pokémon Legends: Z-A", gameNup(c), packDir(c));
    }

    private static void copyDirIfPresent(File src, File dst) {
        if (!src.isDirectory()) return;
        File[] list = src.listFiles();
        if (list == null) return;
        if (!dst.isDirectory() && !dst.mkdirs()) return;
        for (File f : list) {
            File out = new File(dst, f.getName());
            if (f.isDirectory()) copyDirIfPresent(f, out);
            else if (f.isFile()) {
                try { Files.copy(f.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING); }
                catch (IOException e) { Log.w(TAG, "copy " + f + " failed: " + e.getMessage()); }
            }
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
        return String.format(java.util.Locale.ROOT, "%.2f", bytes / (double) (1L << 30));
    }
}
