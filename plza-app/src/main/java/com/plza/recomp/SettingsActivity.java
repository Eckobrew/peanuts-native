package com.plza.recomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SettingsActivity extends Activity {
    private static final int REQ_PICK_DRIVER = 51;
    private static final int REQ_PICK_OBB = 52;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean crashNotice;
    private boolean installingObb;
    private String obbStatus = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        crashNotice = getIntent().getBooleanExtra("crash_notice", false);
        render();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_PICK_DRIVER) {
            installDriverUri(uri);
        } else if (requestCode == REQ_PICK_OBB) {
            installingObb = true;
            obbStatus = "Installing OBB…";
            render();
            ObbInstaller.installFromUri(this, uri, new AtomicBoolean(false), new ObbInstaller.Callback() {
                @Override public void onProgress(String phase, String path, long done, long total, int fd, int ft, long bps) {
                    obbStatus = phase.toUpperCase(java.util.Locale.ROOT) + " · " + ObbInstaller.gib(done)
                            + (total > 0 ? " / " + ObbInstaller.gib(total) + " GiB" : " GiB");
                }
                @Override public void onDone(boolean ok, String error) {
                    installingObb = false;
                    obbStatus = "";
                    Toast.makeText(SettingsActivity.this, ok ? "Game data installed." : "OBB error: " + error, Toast.LENGTH_LONG).show();
                    if (!isFinishing() && !isDestroyed()) render();
                }
            });
        }
    }

    private void render() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(LumioseUi.BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = LumioseUi.dp(this, 16);
        root.setPadding(pad, LumioseUi.dp(this, 20), pad, LumioseUi.dp(this, 36));

        // Header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView crest = new ImageView(this);
        crest.setImageResource(R.drawable.ic_lumiose_crest);
        head.addView(crest, new LinearLayout.LayoutParams(LumioseUi.dp(this, 44), LumioseUi.dp(this, 44)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(LumioseUi.dp(this, 12), 0, 0, 0);
        titles.addView(LumioseUi.text(this, BuildConfig.GAME_NAME, 19f, LumioseUi.TEXT, true));
        titles.addView(LumioseUi.text(this, "Native Standalone · v" + BuildConfig.VERSION_NAME, 12.5f, LumioseUi.MUTED, false));
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(head);

        if (crashNotice) {
            LinearLayout warn = new LinearLayout(this);
            warn.setOrientation(LinearLayout.VERTICAL);
            int wp = LumioseUi.dp(this, 14);
            warn.setPadding(wp, wp, wp, wp);
            warn.setBackground(LumioseUi.box(LumioseUi.DANGER_BG, LumioseUi.dp(this, 14), 0xFF6A2930, LumioseUi.dp(this, 1)));
            warn.addView(LumioseUi.text(this, "Previous session ended unexpectedly", 14.5f, LumioseUi.DANGER, true));
            warn.addView(LumioseUi.text(this, "Settings opened so you can switch GPU drivers or adjust graphics before relaunching.", 12.5f, LumioseUi.TEXT, false));
            LumioseUi.addTop(root, warn, 14);
        }

        if (ObbInstaller.isInstalled(this)) {
            Button play = LumioseUi.primaryButton(this, "Play " + BuildConfig.GAME_NAME, v -> {
                startActivity(new Intent(this, GameActivity.class));
                finish();
            });
            LumioseUi.addTop(root, play, 16);
        }

        // Card 1: Custom GPU Driver
        LumioseUi.addTop(root, LumioseUi.sectionTitle(this, "Custom GPU Driver"), 22);
        LinearLayout drvCard = LumioseUi.card(this);
        drvCard.addView(LumioseUi.valueRow(this, "Active Vulkan Driver", DriverManager.selectedLabel(this), v -> showDriverPicker()));
        LinearLayout drvBtns = new LinearLayout(this);
        drvBtns.setOrientation(LinearLayout.HORIZONTAL);
        Button pickZip = LumioseUi.tonalButton(this, "Install .zip", v -> pickDriverZip());
        Button dlBtn = LumioseUi.tonalButton(this, "Download", v -> showRepoPicker());
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        b1.setMarginEnd(LumioseUi.dp(this, 8));
        drvBtns.addView(pickZip, b1);
        drvBtns.addView(dlBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LumioseUi.addTop(drvCard, drvBtns, 10);
        if (DriverManager.selected(this) != null) {
            Button rm = LumioseUi.dangerButton(this, "Remove Selected Driver", v -> {
                DriverManager.Info sel = DriverManager.selected(this);
                if (sel != null) {
                    DriverManager.delete(this, sel);
                    Toast.makeText(this, "Removed " + sel.label(), Toast.LENGTH_SHORT).show();
                    render();
                }
            });
            LumioseUi.addTop(drvCard, rm, 10);
        }
        root.addView(drvCard);

        // Card 2: Graphics Settings
        LumioseUi.addTop(root, LumioseUi.sectionTitle(this, "Graphics Settings"), 22);
        LinearLayout gfxCard = LumioseUi.card(this);
        gfxCard.addView(LumioseUi.valueRow(this, "FPS Cap", fpsLabel(PlzaPrefs.fpsCap(this)), v -> showFpsPicker()));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.valueRow(this, "Upscaler", valueLabel(PlzaPrefs.UPSCALER_VALUES, PlzaPrefs.UPSCALER_LABELS, PlzaPrefs.upscaler(this)), v -> showUpscalerPicker()));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.valueRow(this, "Resolution Scale", valueLabel(PlzaPrefs.RES_SCALE_VALUES, PlzaPrefs.RES_SCALE_LABELS, PlzaPrefs.resScale(this)), v -> showResScalePicker()));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.toggleRow(this, "Docked Mode", "Higher resolution profile (off = Handheld)", PlzaPrefs.docked(this), v -> PlzaPrefs.setDocked(this, v)));
        if (BuildConfig.LSFG_ENABLED) {
            gfxCard.addView(LumioseUi.divider(this));
            gfxCard.addView(LumioseUi.valueRow(this, "Frame Generation", fgLabel(), v -> showFgPicker()));
            if (PlzaPrefs.frameGen(this)) {
                gfxCard.addView(LumioseUi.divider(this));
                gfxCard.addView(LumioseUi.valueRow(this, "Frame Gen Multiplier", PlzaPrefs.fgMult(this) + "×", v -> showFgMultPicker()));
            }
        }
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.toggleRow(this, "Background Pipelines", "Compile shader pipelines asynchronously", PlzaPrefs.psoAsync(this), v -> PlzaPrefs.setPsoAsync(this, v)));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.toggleRow(this, "Stretch to Screen", "Fill widescreen display", PlzaPrefs.stretch(this), v -> PlzaPrefs.setStretch(this, v)));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.toggleRow(this, "Show FPS Counter", "Display compact FPS pill in-game", PlzaPrefs.showFps(this), v -> PlzaPrefs.setShowFps(this, v)));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.toggleRow(this, "RAM Saver", "File-back texture and shader pools", PlzaPrefs.ramSaver(this), v -> PlzaPrefs.setRamSaver(this, v)));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.toggleRow(this, "Instanced Draws", "Batch instanced Vulkan draws", PlzaPrefs.instancedDraws(this), v -> PlzaPrefs.setInstancedDraws(this, v)));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.toggleRow(this, "Classic Render Passes", "Fallback for drivers with dynamic rendering bugs", PlzaPrefs.classicPasses(this), v -> PlzaPrefs.setClassicPasses(this, v)));
        gfxCard.addView(LumioseUi.divider(this));
        gfxCard.addView(LumioseUi.valueRow(this, "Game Language", valueLabel(PlzaPrefs.LANG_VALUES, PlzaPrefs.LANG_LABELS, PlzaPrefs.gameLang(this)), v -> showLangPicker()));
        root.addView(gfxCard);

        // Card 3: Controls & On-Screen Gamepad
        LumioseUi.addTop(root, LumioseUi.sectionTitle(this, "Controls & On-Screen Gamepad"), 22);
        LinearLayout ctlCard = LumioseUi.card(this);
        String[] touchModes = {"Auto (hide when external controller detected)", "Always On", "Always Off"};
        int tm = Math.max(0, Math.min(2, PlzaPrefs.touchMode(this)));
        ctlCard.addView(LumioseUi.valueRow(this, "On-Screen Gamepad", touchModes[tm], v -> {
            LumioseUi.dialog(this).setTitle("On-Screen Gamepad")
                    .setSingleChoiceItems(touchModes, PlzaPrefs.touchMode(this), (d, w) -> {
                        PlzaPrefs.setTouchMode(this, w);
                        d.dismiss();
                        render();
                    }).show();
        }));
        ctlCard.addView(LumioseUi.divider(this));
        ctlCard.addView(LumioseUi.sliderRow(this, "Overlay Opacity", 20, 100, PlzaPrefs.touchOpacity(this), "%", v -> PlzaPrefs.setTouchOpacity(this, v)));
        ctlCard.addView(LumioseUi.divider(this));
        ctlCard.addView(LumioseUi.sliderRow(this, "Button Scale", 60, 150, PlzaPrefs.touchScale(this), "%", v -> PlzaPrefs.setTouchScale(this, v)));
        ctlCard.addView(LumioseUi.divider(this));
        ctlCard.addView(LumioseUi.toggleRow(this, "Swap A/B & X/Y", "Match Xbox/PlayStation button labels instead of position", PlzaPrefs.swapAB(this), v -> PlzaPrefs.setSwapAB(this, v)));
        ctlCard.addView(LumioseUi.divider(this));
        ctlCard.addView(LumioseUi.sliderRow(this, "Stick Deadzone", 0, 40, PlzaPrefs.deadzone(this), "%", v -> PlzaPrefs.setDeadzone(this, v)));
        ctlCard.addView(LumioseUi.divider(this));
        ctlCard.addView(LumioseUi.toggleRow(this, "Invert Right Stick X", "Flip camera horizontal axis", PlzaPrefs.invertRX(this), v -> PlzaPrefs.setInvertRX(this, v)));
        ctlCard.addView(LumioseUi.divider(this));
        ctlCard.addView(LumioseUi.toggleRow(this, "Invert Right Stick Y", "Flip camera vertical axis", PlzaPrefs.invertRY(this), v -> PlzaPrefs.setInvertRY(this, v)));
        ctlCard.addView(LumioseUi.divider(this));
        ctlCard.addView(LumioseUi.toggleRow(this, "Rumble", "Haptic vibration on device and controllers", PlzaPrefs.rumble(this), v -> PlzaPrefs.setRumble(this, v)));
        ctlCard.addView(LumioseUi.divider(this));
        ctlCard.addView(LumioseUi.sliderRow(this, "Gyro Sensitivity", 0, 200, PlzaPrefs.gyroSens(this), "%", v -> PlzaPrefs.setGyroSens(this, v)));
        Button resetTouch = LumioseUi.tonalButton(this, "Reset Touch Layout", v -> {
            PlzaPrefs.setTouchLayoutJson(this, "");
            Toast.makeText(this, "Touch layout reset to default.", Toast.LENGTH_SHORT).show();
        });
        LumioseUi.addTop(ctlCard, resetTouch, 10);
        root.addView(ctlCard);

        // Card 4: Game Data & Storage
        LumioseUi.addTop(root, LumioseUi.sectionTitle(this, "Game Data & Storage"), 22);
        LinearLayout dataCard = LumioseUi.card(this);
        boolean installed = ObbInstaller.isInstalled(this);
        File obb = ObbInstaller.findObb(this);
        String st = installingObb ? obbStatus : (installed ? "Installed & verified (" + ObbInstaller.gib(ObbInstaller.gameNup(this).length()) + " GiB ROM)" : "Not installed");
        dataCard.addView(LumioseUi.text(this, st, 13.5f, installed ? LumioseUi.EMERALD : LumioseUi.GOLD, true));
        if (installed && obb != null) {
            Button free = LumioseUi.tonalButton(this, "Free Installer .obb (" + ObbInstaller.gib(obb.length()) + " GiB)", v -> {
                if (ObbInstaller.deleteObb(this)) Toast.makeText(this, "Installer .obb removed. Game data and saves are kept.", Toast.LENGTH_LONG).show();
                else Toast.makeText(this, "Could not delete installer .obb.", Toast.LENGTH_SHORT).show();
                render();
            });
            LumioseUi.addTop(dataCard, free, 10);
        }
        Button repick = LumioseUi.tonalButton(this, installed ? "Re-install from .obb…" : "Pick .obb File…", v -> pickObb());
        LumioseUi.addTop(dataCard, repick, 10);
        Button clearCache = LumioseUi.dangerButton(this, "Clear Shader Cache", v -> {
            ObbFormat.deleteTree(new File(getCacheDir(), "mesa_shader_cache"));
            ObbFormat.deleteTree(new File(getCacheDir(), "radv_builtin_shaders"));
            Toast.makeText(this, "Driver shader cache cleared. Shaders will rebuild on next launch.", Toast.LENGTH_LONG).show();
        });
        LumioseUi.addTop(dataCard, clearCache, 10);
        root.addView(dataCard);

        scroll.addView(root);
        setContentView(scroll);
        LumioseUi.applySystemInsets(root, 16, 20, 16, 36);
    }

    private String fpsLabel(int fps) {
        for (int i = 0; i < PlzaPrefs.FPS_CHOICES.length; i++) {
            if (PlzaPrefs.FPS_CHOICES[i] == fps) return PlzaPrefs.FPS_LABELS[i];
        }
        return fps == 0 ? "Uncapped" : fps + " fps";
    }

    private String fgLabel() {
        if (!PlzaPrefs.frameGen(this)) return "Off";
        String b = PlzaPrefs.fgBackend(this);
        return ("lsfg".equals(b) ? "LSFG" : "ZeroFG") + " · " + PlzaPrefs.fgMult(this) + "×";
    }

    private static String valueLabel(String[] vals, String[] labels, String cur) {
        for (int i = 0; i < vals.length; i++) {
            if (vals[i].equals(cur)) return labels[i];
        }
        return cur;
    }

    private void showDriverPicker() {
        List<DriverManager.Info> list = DriverManager.installed(this);
        DriverManager.Info sel = DriverManager.selected(this);
        String[] labels = new String[list.size() + 1];
        labels[0] = "System Vulkan";
        int checked = 0;
        for (int i = 0; i < list.size(); i++) {
            labels[i + 1] = list.get(i).label();
            if (sel != null && sel.dir.equals(list.get(i).dir)) checked = i + 1;
        }
        LumioseUi.dialog(this).setTitle("Select GPU Driver")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    DriverManager.select(this, w == 0 ? null : list.get(w - 1));
                    d.dismiss();
                    render();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pickDriverZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK_DRIVER);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No file picker available.", Toast.LENGTH_LONG).show();
        }
    }

    private void pickObb() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK_OBB);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No file picker available.", Toast.LENGTH_LONG).show();
        }
    }

    private void installDriverUri(Uri uri) {
        AlertDialog wait = LumioseUi.dialog(this).setMessage("Installing GPU driver…").setCancelable(false).create();
        wait.show();
        new Thread(() -> {
            DriverManager.Info info = null;
            String err = null;
            try {
                info = DriverManager.install(this, uri);
                DriverManager.select(this, info);
            } catch (Throwable t) {
                err = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            }
            DriverManager.Info got = info;
            String fail = err;
            ui.post(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    try { wait.dismiss(); } catch (RuntimeException ignored) {}
                    Toast.makeText(this, fail != null ? "Driver failed: " + fail : "Installed " + got.label(), Toast.LENGTH_LONG).show();
                    render();
                }
            });
        }, "plza-drv-install").start();
    }

    private void showRepoPicker() {
        String[] labels = new String[DriverManager.REPOS.length];
        for (int i = 0; i < DriverManager.REPOS.length; i++) {
            labels[i] = DriverManager.REPOS[i][1] + "\ngithub.com/" + DriverManager.REPOS[i][0];
        }
        LumioseUi.dialog(this).setTitle("Download Driver")
                .setItems(labels, (d, w) -> fetchRepo(DriverManager.REPOS[w][0]))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void fetchRepo(String repo) {
        AlertDialog wait = LumioseUi.dialog(this).setMessage("Loading releases from " + repo + "…").setCancelable(false).create();
        wait.show();
        new Thread(() -> {
            List<DriverManager.Asset> assets = null;
            String err = null;
            try {
                assets = DriverManager.listAssets(repo);
            } catch (Throwable t) {
                err = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            }
            List<DriverManager.Asset> got = assets;
            String fail = err;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                try { wait.dismiss(); } catch (RuntimeException ignored) {}
                if (fail != null) { Toast.makeText(this, fail, Toast.LENGTH_LONG).show(); return; }
                if (got == null || got.isEmpty()) { Toast.makeText(this, "No .zip releases found.", Toast.LENGTH_SHORT).show(); return; }
                String[] names = new String[got.size()];
                for (int i = 0; i < got.size(); i++) names[i] = got.get(i).label();
                LumioseUi.dialog(this).setTitle(repo)
                        .setItems(names, (d, w) -> downloadAsset(got.get(w)))
                        .setNegativeButton("Back", (d, w) -> showRepoPicker())
                        .show();
            });
        }, "plza-drv-list").start();
    }

    private void downloadAsset(DriverManager.Asset asset) {
        AlertDialog wait = LumioseUi.dialog(this).setMessage("Downloading " + asset.name + "…").setCancelable(false).create();
        wait.show();
        new Thread(() -> {
            DriverManager.Info info = null;
            String err = null;
            try {
                info = DriverManager.downloadAndInstall(this, asset);
                DriverManager.select(this, info);
            } catch (Throwable t) {
                err = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            }
            DriverManager.Info got = info;
            String fail = err;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                try { wait.dismiss(); } catch (RuntimeException ignored) {}
                Toast.makeText(this, fail != null ? "Download failed: " + fail : "Installed " + got.label(), Toast.LENGTH_LONG).show();
                render();
            });
        }, "plza-drv-dl").start();
    }

    private void showFpsPicker() {
        int checked = 0;
        for (int i = 0; i < PlzaPrefs.FPS_CHOICES.length; i++) {
            if (PlzaPrefs.FPS_CHOICES[i] == PlzaPrefs.fpsCap(this)) checked = i;
        }
        LumioseUi.dialog(this).setTitle("FPS Cap")
                .setSingleChoiceItems(PlzaPrefs.FPS_LABELS, checked, (d, w) -> {
                    PlzaPrefs.setFpsCap(this, PlzaPrefs.FPS_CHOICES[w]);
                    d.dismiss();
                    render();
                }).show();
    }

    private void showUpscalerPicker() {
        int checked = 0;
        for (int i = 0; i < PlzaPrefs.UPSCALER_VALUES.length; i++) {
            if (PlzaPrefs.UPSCALER_VALUES[i].equals(PlzaPrefs.upscaler(this))) checked = i;
        }
        LumioseUi.dialog(this).setTitle("Upscaler")
                .setSingleChoiceItems(PlzaPrefs.UPSCALER_LABELS, checked, (d, w) -> {
                    PlzaPrefs.setUpscaler(this, PlzaPrefs.UPSCALER_VALUES[w]);
                    d.dismiss();
                    render();
                }).show();
    }

    private void showResScalePicker() {
        int checked = 2;
        for (int i = 0; i < PlzaPrefs.RES_SCALE_VALUES.length; i++) {
            if (PlzaPrefs.RES_SCALE_VALUES[i].equals(PlzaPrefs.resScale(this))) checked = i;
        }
        LumioseUi.dialog(this).setTitle("Resolution Scale")
                .setSingleChoiceItems(PlzaPrefs.RES_SCALE_LABELS, checked, (d, w) -> {
                    PlzaPrefs.setResScale(this, PlzaPrefs.RES_SCALE_VALUES[w]);
                    d.dismiss();
                    render();
                }).show();
    }

    private void showFgPicker() {
        List<String> vals = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        vals.add("off"); labels.add("Off");
        if (BuildConfig.ZEROFG_ENABLED) { vals.add("zerofg"); labels.add("ZeroFG (Built-in)"); }
        vals.add("lsfg"); labels.add("LSFG (Needs Lossless.dll)");
        String cur = PlzaPrefs.frameGen(this) ? PlzaPrefs.fgBackend(this) : "off";
        int checked = Math.max(0, vals.indexOf(cur));
        LumioseUi.dialog(this).setTitle("Frame Generation")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, w) -> {
                    String v = vals.get(w);
                    if ("off".equals(v)) PlzaPrefs.setFrameGen(this, false);
                    else { PlzaPrefs.setFrameGen(this, true); PlzaPrefs.setFgBackend(this, v); }
                    d.dismiss();
                    render();
                }).show();
    }

    private void showFgMultPicker() {
        String[] labels = {"2×", "3×", "4×"};
        int checked = Math.max(0, PlzaPrefs.fgMult(this) - 2);
        LumioseUi.dialog(this).setTitle("Frame Gen Multiplier")
                .setSingleChoiceItems(labels, checked, (d, w) -> {
                    PlzaPrefs.setFgMult(this, PlzaPrefs.FG_MULT_VALUES[w]);
                    d.dismiss();
                    render();
                }).show();
    }

    private void showLangPicker() {
        int checked = 0;
        for (int i = 0; i < PlzaPrefs.LANG_VALUES.length; i++) {
            if (PlzaPrefs.LANG_VALUES[i].equals(PlzaPrefs.gameLang(this))) checked = i;
        }
        LumioseUi.dialog(this).setTitle("Game Language")
                .setSingleChoiceItems(PlzaPrefs.LANG_LABELS, checked, (d, w) -> {
                    PlzaPrefs.setGameLang(this, PlzaPrefs.LANG_VALUES[w]);
                    d.dismiss();
                    render();
                }).show();
    }
}
