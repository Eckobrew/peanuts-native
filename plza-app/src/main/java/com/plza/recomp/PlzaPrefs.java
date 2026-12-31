package com.plza.recomp;

import android.content.Context;
import android.content.SharedPreferences;

public final class PlzaPrefs {
    private static final String PREFS_NAME = "plza_settings";

    public static final int TOUCH_AUTO = 0;
    public static final int TOUCH_ON = 1;
    public static final int TOUCH_OFF = 2;

    public static final int[] FPS_CHOICES = {30, 45, 60, 90, 120, 0};
    public static final String[] FPS_LABELS = {"30 fps (Default)", "45 fps", "60 fps", "90 fps", "120 fps", "Uncapped"};

    public static final String[] UPSCALER_VALUES = {"sgsr1", "fsr1", "bilinear", "nearest", "native"};
    public static final String[] UPSCALER_LABELS = {"SGSR 1 (Recommended)", "FSR 1", "Bilinear", "Nearest Neighbor", "Native"};

    public static final String[] RES_SCALE_VALUES = {"0.5", "0.75", "1.0", "1.25", "1.5", "2.0"};
    public static final String[] RES_SCALE_LABELS = {"0.5×", "0.75×", "1.0× (Native)", "1.25×", "1.5×", "2.0×"};

    public static final String[] FG_BACKEND_VALUES = {"off", "zerofg", "lsfg"};
    public static final String[] FG_BACKEND_LABELS = {"Off", "ZeroFG (Built-in)", "LSFG (Needs Lossless.dll)"};

    public static final int[] FG_MULT_VALUES = {2, 3, 4};

    public static final String[] LANG_VALUES = {"auto", "en-US", "ja", "fr", "de", "es", "it", "ko", "zh-Hans", "zh-Hant"};
    public static final String[] LANG_LABELS = {"System Default", "English (US)", "Japanese", "French", "German", "Spanish", "Italian", "Korean", "Chinese (Simplified)", "Chinese (Traditional)"};

    private PlzaPrefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static String gpuDriver(Context c) { return sp(c).getString("gpu_driver", ""); }
    public static void setGpuDriver(Context c, String folder) {
        sp(c).edit().putString("gpu_driver", folder == null ? "" : folder).commit();
    }

    public static int fpsCap(Context c) { return sp(c).getInt("fps_cap", 30); }
    public static void setFpsCap(Context c, int fps) { sp(c).edit().putInt("fps_cap", fps).commit(); }

    public static String upscaler(Context c) { return sp(c).getString("upscaler", "sgsr1"); }
    public static void setUpscaler(Context c, String v) { sp(c).edit().putString("upscaler", v).commit(); }

    public static String resScale(Context c) { return sp(c).getString("res_scale", "1.0"); }
    public static void setResScale(Context c, String v) { sp(c).edit().putString("res_scale", v).commit(); }

    public static boolean docked(Context c) { return sp(c).getBoolean("docked", true); }
    public static void setDocked(Context c, boolean v) { sp(c).edit().putBoolean("docked", v).commit(); }

    public static boolean frameGen(Context c) { return sp(c).getBoolean("frame_gen", false); }
    public static void setFrameGen(Context c, boolean v) { sp(c).edit().putBoolean("frame_gen", v).commit(); }

    public static String fgBackend(Context c) {
        String def = BuildConfig.ZEROFG_ENABLED ? "zerofg" : "lsfg";
        return sp(c).getString("fg_backend", def);
    }
    public static void setFgBackend(Context c, String v) { sp(c).edit().putString("fg_backend", v).commit(); }

    public static int fgMult(Context c) {
        int m = sp(c).getInt("fg_mult", 2);
        return m < 2 ? 2 : Math.min(4, m);
    }
    public static void setFgMult(Context c, int v) { sp(c).edit().putInt("fg_mult", Math.max(2, Math.min(4, v))).commit(); }

    public static int fgFlow(Context c) { return sp(c).getInt("fg_flow", 50); }
    public static void setFgFlow(Context c, int v) { sp(c).edit().putInt("fg_flow", v).commit(); }

    public static boolean psoAsync(Context c) { return sp(c).getBoolean("pso_async", true); }
    public static void setPsoAsync(Context c, boolean v) { sp(c).edit().putBoolean("pso_async", v).commit(); }

    public static boolean stretch(Context c) { return sp(c).getBoolean("stretch", false); }
    public static void setStretch(Context c, boolean v) { sp(c).edit().putBoolean("stretch", v).commit(); }

    public static boolean showFps(Context c) { return sp(c).getBoolean("show_fps", false); }
    public static void setShowFps(Context c, boolean v) { sp(c).edit().putBoolean("show_fps", v).commit(); }

    public static boolean ramSaver(Context c) { return sp(c).getBoolean("ram_saver", false); }
    public static void setRamSaver(Context c, boolean v) { sp(c).edit().putBoolean("ram_saver", v).commit(); }

    public static boolean instancedDraws(Context c) { return sp(c).getBoolean("instanced_draws", false); }
    public static void setInstancedDraws(Context c, boolean v) { sp(c).edit().putBoolean("instanced_draws", v).commit(); }

    public static boolean classicPasses(Context c) { return sp(c).getBoolean("classic_passes", false); }
    public static void setClassicPasses(Context c, boolean v) { sp(c).edit().putBoolean("classic_passes", v).commit(); }

    public static String gameLang(Context c) { return sp(c).getString("game_lang", "auto"); }
    public static void setGameLang(Context c, String v) { sp(c).edit().putString("game_lang", v).commit(); }

    public static int touchMode(Context c) { return sp(c).getInt("touch_mode", TOUCH_AUTO); }
    public static void setTouchMode(Context c, int m) { sp(c).edit().putInt("touch_mode", m).commit(); }

    public static int touchOpacity(Context c) { return Math.max(20, Math.min(100, sp(c).getInt("touch_opacity", 75))); }
    public static void setTouchOpacity(Context c, int v) { sp(c).edit().putInt("touch_opacity", Math.max(20, Math.min(100, v))).commit(); }

    public static int touchScale(Context c) { return Math.max(60, Math.min(150, sp(c).getInt("touch_scale", 100))); }
    public static void setTouchScale(Context c, int v) { sp(c).edit().putInt("touch_scale", Math.max(60, Math.min(150, v))).commit(); }

    public static String touchLayoutJson(Context c) { return sp(c).getString("touch_layout_json", ""); }
    public static void setTouchLayoutJson(Context c, String v) { sp(c).edit().putString("touch_layout_json", v == null ? "" : v).commit(); }

    public static boolean swapAB(Context c) { return sp(c).getBoolean("swap_ab", false); }
    public static void setSwapAB(Context c, boolean v) { sp(c).edit().putBoolean("swap_ab", v).commit(); }

    public static int deadzone(Context c) { return Math.max(0, Math.min(40, sp(c).getInt("deadzone", 10))); }
    public static void setDeadzone(Context c, int v) { sp(c).edit().putInt("deadzone", Math.max(0, Math.min(40, v))).commit(); }

    public static boolean invertRX(Context c) { return sp(c).getBoolean("invert_rx", false); }
    public static void setInvertRX(Context c, boolean v) { sp(c).edit().putBoolean("invert_rx", v).commit(); }

    public static boolean invertRY(Context c) { return sp(c).getBoolean("invert_ry", false); }
    public static void setInvertRY(Context c, boolean v) { sp(c).edit().putBoolean("invert_ry", v).commit(); }

    public static boolean rumble(Context c) { return sp(c).getBoolean("rumble", true); }
    public static void setRumble(Context c, boolean v) { sp(c).edit().putBoolean("rumble", v).commit(); }

    public static int gyroSens(Context c) { return Math.max(0, Math.min(200, sp(c).getInt("gyro_sens", 50))); }
    public static void setGyroSens(Context c, int v) { sp(c).edit().putInt("gyro_sens", Math.max(0, Math.min(200, v))).commit(); }
}
