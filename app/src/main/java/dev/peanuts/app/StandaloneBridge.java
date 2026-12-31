package dev.peanuts.app;

import android.app.Activity;
import android.content.Context;

import java.io.File;
import java.util.List;

/**
 * Type-safe bridge between {@code dev.peanuts.obb} / {@code dev.peanuts.ui.StandaloneHub} and package-private classes
 * in {@code dev.peanuts.app} ({@link Game}, {@link GameSettings}, {@link GpuDriver}, {@link Prefs}, {@link MainActivity}).
 */
public final class StandaloneBridge {
    private StandaloneBridge() {}

    public static void registerGame(Context c, String titleId, String name, File gameFile, File packDir) {
        Game.put(c, new Game(titleId, name, gameFile.getPath(), packDir.getPath()));
    }

    public static boolean hasGame(Context c, String titleId) {
        return findGame(c, titleId) != null;
    }

    private static Game findGame(Context c, String titleId) {
        for (Game g : Game.load(c)) {
            if (g.titleId.equalsIgnoreCase(titleId) && new File(g.gameDir).exists() && new File(g.packDir, "pack.tsv").isFile()) {
                return g;
            }
        }
        return null;
    }

    public static void play(Activity a, String titleId) {
        if (!(a instanceof MainActivity)) return;
        Game g = findGame(a, titleId);
        if (g == null) {
            ((MainActivity) a).error("Game data is not installed yet. Install the OBB or choose your game folder first.");
            return;
        }
        ((MainActivity) a).launch(g);
    }

    public static void openGraphics(Activity a, String titleId) {
        if (!(a instanceof MainActivity)) return;
        MainActivity m = (MainActivity) a;
        Game g = findGame(a, titleId);
        if (g != null) {
            dev.peanuts.ui.GamePage.openAt(dev.peanuts.ui.GameAreas.GRAPHICS);
            GameSettings.openOn(m, g, GameSettings.PERFORMANCE);
        } else m.openSettingsSection("graphics");
    }

    public static void openSaves(Activity a, String titleId) {
        if (!(a instanceof MainActivity)) return;
        MainActivity m = (MainActivity) a;
        Game g = findGame(a, titleId);
        if (g != null) GameSettings.openOn(m, g, GameSettings.SAVES);
        else m.openSettingsSection("console");
    }

    public static void openSettings(Activity a, String section) {
        if (!(a instanceof MainActivity)) return;
        ((MainActivity) a).openSettingsSection(section);
    }

    public static void refreshHome(Activity a) {
        if (a instanceof MainActivity) ((MainActivity) a).refreshHomeIfVisible();
    }

    public static void openAccessSettings(Activity a) {
        if (!(a instanceof MainActivity)) return;
        ((MainActivity) a).openAccessSettings();
    }

    /** If a loose Z-A .nup + pack already exist in a well-known external folder (or one subfolder deep, e.g. /sdcard/Peanut Roms/Game/), register it automatically. */
    public static boolean tryRegisterExternal(Context c, String titleId, String name, File root) {
        return scanDir(c, titleId, name, root, 0);
    }

    private static boolean scanDir(Context c, String titleId, String name, File dir, int depth) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] items = dir.listFiles();
        if (items == null) return false;
        for (File f : items) {
            if (f.isFile() && f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".nup")) {
                try {
                    String id = Pack.playableIdOf(f);
                    if (!titleId.equalsIgnoreCase(id)) continue;
                    PackFind.Found pf = Folders.find(c, null, f, titleId);
                    if (pf != null && pf.dir != null) {
                        registerGame(c, titleId, name, f, pf.dir);
                        return true;
                    }
                } catch (java.io.IOException ignored) {}
            } else if (f.isDirectory() && (new File(f, "base/exefs/main.npdm").isFile() || new File(f, "exefs/main.npdm").isFile())) {
                try {
                    String id = Pack.playableIdOf(f);
                    if (!titleId.equalsIgnoreCase(id)) continue;
                    PackFind.Found pf = Folders.find(c, null, f, titleId);
                    if (pf != null && pf.dir != null) {
                        registerGame(c, titleId, name, f, pf.dir);
                        return true;
                    }
                } catch (java.io.IOException ignored) {}
            } else if (depth < 1 && f.isDirectory()) {
                String n = f.getName();
                if (!n.endsWith("-work") && !"android-pack".equals(n) && scanDir(c, titleId, name, f, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static String activeDriverLabel(Context c, String titleId) {
        GpuDriver.Info info = GpuDriver.selected(c, titleId);
        return info == null ? "System Vulkan" : info.label();
    }

    public static String graphicsSummary(Context c, String titleId) {
        String res = Prefs.windowName(Prefs.of(c).getString(Prefs.gameKey("window", titleId), Prefs.window(c)), true);
        int cap = Prefs.fpsCap(c, titleId);
        String capStr = cap <= 0 ? "Native fps" : cap + " fps";
        int ups = GameUpscaler.mode(c, titleId);
        String upsShort = ups == GameUpscaler.MODE_FSR ? "FSR 1"
                : ups == 4 ? "SGSR 1"
                : ups == 3 ? "Native"
                : ups == 1 ? "Bilinear" : "Nearest";
        String fg = BuildConfig.NX_LSFG ? Lsfg.summary(c, titleId) : "No FG";
        return res + " · " + capStr + " · " + upsShort + (fg == null || fg.startsWith("Off") ? "" : " · " + fg);
    }

    public static String gpuName() {
        String n = GpuGl.name();
        return n == null || n.isEmpty() || "Unknown".equalsIgnoreCase(n) ? null : n;
    }

    public static String registeredGamePath(Context c, String titleId) {
        Game g = findGame(c, titleId);
        return g == null ? null : g.gameDir;
    }
}
