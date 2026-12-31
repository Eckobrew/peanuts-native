package dev.peanuts.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Environment;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.app.BuildConfig;
import dev.peanuts.app.R;
import dev.peanuts.app.StandaloneBridge;
import dev.peanuts.controllers.ControllersActivity;
import dev.peanuts.obb.ObbFormat;
import dev.peanuts.obb.ObbInstaller;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single-game Lumiose Z-A Home Hub for standalone APK + OBB builds ({@code BuildConfig.NX_STANDALONE_GAME}).
 * Never invokes {@code FakeEngine}; offers direct Play, OBB install/import/cleanup, Custom GPU Driver picker,
 * Graphics Settings, Controls, Saves/Firmware, and Theme selection.
 */
public final class StandaloneHub {
    private StandaloneHub() {}

    public static final int REQ_PICK_OBB = 94;
    private static final String GAME_TITLE = "Pokémon Legends: Z-A";
    private static final String[] EXTERNAL_ROOTS = {"/sdcard/Pokemon Legends Z-A", "/sdcard/Peanut Roms"};

    private static AtomicBoolean activeCancel;
    private static String activePhase = "", activePath = "", lastError;
    private static long activeDone, activeTotal, activeBps;
    private static int activeFilesDone, activeFilesTotal;
    private static boolean externalScanned;

    public static boolean isStandalone() {
        return !BuildConfig.NX_STANDALONE_GAME.isEmpty();
    }

    public static void onResume(Activity a) {
        if (!isStandalone()) return;
        String tid = BuildConfig.NX_STANDALONE_GAME;
        if (ObbInstaller.isInstalled(a) && !StandaloneBridge.hasGame(a, tid)) {
            ObbInstaller.finalizeInstall(a, GAME_TITLE);
        }
    }

    public static void onObbPicked(Activity a, Uri uri) {
        if (uri == null || ObbInstaller.isRunning()) return;
        startUriInstall(a, uri);
    }

    public static void build(Activity a, LinearLayout content) {
        String tid = BuildConfig.NX_STANDALONE_GAME;
        if (!externalScanned && !ObbInstaller.isInstalled(a) && Environment.isExternalStorageManager()) {
            externalScanned = true;
            scanExternal(a, tid);
        }
        if (ObbInstaller.isInstalled(a) && !StandaloneBridge.hasGame(a, tid)) {
            ObbInstaller.finalizeInstall(a, GAME_TITLE);
        }

        // Top Header
        LinearLayout trailing = new LinearLayout(a);
        trailing.setOrientation(LinearLayout.HORIZONTAL);
        trailing.setGravity(Gravity.CENTER_VERTICAL);
        ImageView themeBtn = PUi.iconButton(a, R.drawable.ic_settings, "Theme", PUi.Kind.TONAL, v -> ThemePage.open(a));
        themeBtn.setImageDrawable(Icons.get(a, "contrast", Icons.Ink.NORMAL));
        themeBtn.setContentDescription("Theme and look");
        trailing.addView(themeBtn);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(PUi.dp(a, 44), PUi.dp(a, 44));
        sLp.setMarginStart(PUi.dp(a, 8));
        ImageView settingsBtn = PUi.iconButton(a, R.drawable.ic_settings, "All settings", PUi.Kind.TONAL, v -> StandaloneBridge.openSettings(a, "graphics"));
        trailing.addView(settingsBtn, sLp);

        String subtitle = "Standalone · v" + BuildConfig.VERSION_NAME + " · " + tid;
        content.addView(PUi.header(a, Themes.badge(a, 44), GAME_TITLE, subtitle, trailing));

        // Hero Game Card
        PUi.add(content, heroCard(a, tid), 16);

        // Quick-Access Control Deck (always available even before OBB installation)
        PUi.add(content, PUi.section(a, "Configuration"), 22);
        PUi.add(content, controlDeck(a, tid), 10);

        // Storage & OBB Tools Footer Card
        PUi.add(content, PUi.section(a, "OBB & Data"), 22);
        PUi.add(content, obbCard(a, tid), 10);
    }

    private static View heroCard(Activity a, String tid) {
        LinearLayout card = PUi.card(a);
        int pad = PUi.dp(a, 18);
        card.setPadding(pad, pad, pad, pad);
        boolean wide = a.getResources().getConfiguration().screenWidthDp >= 600;

        boolean installed = ObbInstaller.isInstalled(a);
        boolean externalReady = !installed && StandaloneBridge.hasGame(a, tid);
        boolean ready = installed || externalReady;
        File obbFile = ObbInstaller.findObb(a);
        boolean installing = ObbInstaller.isRunning();
        boolean obbUpdate = installed && obbFile != null && !ObbInstaller.matchesObb(a, obbFile);

        // Top row: cover art + status + title + summary pills
        LinearLayout top = PUi.row(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(coverArt(a, tid, wide ? 96 : 76));

        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(PUi.dp(a, 16), 0, 0, 0);

        String badgeText;
        int badgeColor;
        if (installing) { badgeText = "Installing OBB…"; badgeColor = R.color.pn_accent; }
        else if (ready) { badgeText = obbUpdate ? "Ready · New OBB available" : "Ready to Play"; badgeColor = R.color.pn_leaf; }
        else if (obbFile != null) { badgeText = "OBB Found · Ready to Install"; badgeColor = R.color.pn_accent; }
        else { badgeText = "Awaiting Game Data (OBB)"; badgeColor = R.color.pn_accent; }

        TextView st = PUi.status(a, badgeText, badgeColor);
        info.addView(st, PUi.wrap());

        TextView name = PUi.text(a, GAME_TITLE, wide ? 24 : 20, R.color.pn_text, 800);
        PUi.add(info, name, 4);

        String driver = StandaloneBridge.activeDriverLabel(a, tid);
        String gpu = StandaloneBridge.gpuName();
        String gfx = StandaloneBridge.graphicsSummary(a, tid);
        TextView hw = PUi.text(a, (gpu != null ? gpu + " · " : "") + "Driver: " + driver, 13, R.color.pn_text_2, 600);
        hw.setMaxLines(2);
        hw.setEllipsize(TextUtils.TruncateAt.END);
        PUi.add(info, hw, 6);

        TextView gfxLine = PUi.text(a, gfx, 12.5f, R.color.pn_accent, 600);
        gfxLine.setMaxLines(2);
        gfxLine.setEllipsize(TextUtils.TruncateAt.END);
        PUi.add(info, gfxLine, 3);

        top.addView(info, PUi.weight());
        card.addView(top);

        // Live extraction progress block
        if (installing) {
            LinearLayout prog = new LinearLayout(a);
            prog.setOrientation(LinearLayout.VERTICAL);
            int pct = activeTotal > 0 ? (int) Math.min(1000L, activeDone * 1000L / activeTotal) : 0;
            ProgressBar bar = Strip.card(a);
            bar.setMax(1000);
            bar.setProgress(pct);
            PUi.add(prog, bar, 16);
            String label = (activePhase.isEmpty() ? "extracting" : activePhase).toUpperCase(Locale.ROOT)
                    + " · " + ObbInstaller.gib(activeDone) + " / " + ObbInstaller.gib(activeTotal) + " GiB"
                    + (activeFilesTotal > 0 ? " (" + activeFilesDone + "/" + activeFilesTotal + ")" : "")
                    + (activeBps > 0 ? " · " + (activeBps / (1024 * 1024)) + " MB/s" : "");
            PUi.add(prog, PUi.text(a, label, 13, R.color.pn_text, 600), 8);
            if (!activePath.isEmpty()) PUi.add(prog, PUi.small(a, activePath), 2);
            Button cancelBtn = PUi.button(a, "Cancel", PUi.Kind.DANGER, v -> {
                if (activeCancel != null) activeCancel.set(true);
                Toasts.makeText(a, "Stopping installation…", Toast.LENGTH_SHORT).show();
            });
            PUi.add(prog, cancelBtn, 12, PUi.wrap());
            card.addView(prog);
            return card;
        }

        if (lastError != null && !lastError.isEmpty()) {
            TextView err = PUi.text(a, lastError, 13, R.color.pn_danger, 600);
            err.setPadding(PUi.dp(a, 12), PUi.dp(a, 10), PUi.dp(a, 12), PUi.dp(a, 10));
            err.setBackground(PUi.round(PUi.col(a, R.color.pn_danger_tint), PUi.dp(a, 12), 0, 0));
            PUi.add(card, err, 14);
        }

        // Action Buttons
        LinearLayout actions = PUi.row(a);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        if (ready) {
            Button playBtn = PUi.button(a, "Play Pokémon Legends: Z-A", PUi.Kind.PRIMARY, v -> StandaloneBridge.play(a, tid));
            playBtn.setFocusedByDefault(true);
            actions.addView(playBtn, PUi.weight());
            if (obbUpdate) {
                LinearLayout.LayoutParams uLp = PUi.wrap();
                uLp.setMarginStart(PUi.dp(a, 10));
                actions.addView(PUi.button(a, "Update OBB", PUi.Kind.TONAL, v -> startFileInstall(a, obbFile)), uLp);
            }
        } else if (obbFile != null) {
            Button installBtn = PUi.button(a, "Install Game Data (" + ObbInstaller.gib(obbFile.length()) + " GiB)", PUi.Kind.PRIMARY,
                    v -> startFileInstall(a, obbFile));
            installBtn.setFocusedByDefault(true);
            actions.addView(installBtn, PUi.weight());
        } else {
            Button pickBtn = PUi.button(a, "Pick .obb File", PUi.Kind.PRIMARY, v -> pickObb(a));
            pickBtn.setFocusedByDefault(true);
            actions.addView(pickBtn, PUi.weight());
            LinearLayout.LayoutParams rLp = PUi.wrap();
            rLp.setMarginStart(PUi.dp(a, 10));
            actions.addView(PUi.button(a, "Rescan", PUi.Kind.TONAL, v -> rescan(a, tid)), rLp);
        }
        PUi.add(card, actions, 18);

        if (installed && obbFile != null && !obbUpdate) {
            Button freeBtn = PUi.button(a, "Free OBB Storage (" + ObbInstaller.gib(obbFile.length()) + " GiB)", PUi.Kind.SOFT, v -> {
                if (ObbInstaller.deleteObb(a)) {
                    Toasts.makeText(a, "Removed installer .obb. Your game and saves stay intact.", Toast.LENGTH_LONG).show();
                    rebuild(a);
                } else {
                    Toasts.makeText(a, "Could not delete the .obb file.", Toast.LENGTH_LONG).show();
                }
            });
            PUi.add(card, freeBtn, 10);
        }

        if (!ready && obbFile == null) {
            TextView guide = PUi.small(a, "Copy " + ObbInstaller.expectedObbName(a) + " to:\n"
                    + ObbInstaller.obbDir(a).getPath() + "\nor tap Pick .obb File to install from Downloads.");
            guide.setTextIsSelectable(true);
            PUi.add(card, guide, 12);
        }
        return card;
    }

    private static View controlDeck(Activity a, String tid) {
        boolean wide = a.getResources().getConfiguration().screenWidthDp >= 600;
        LinearLayout deck = new LinearLayout(a);
        deck.setOrientation(LinearLayout.VERTICAL);

        String driverNow = StandaloneBridge.activeDriverLabel(a, tid);
        String gfxNow = StandaloneBridge.graphicsSummary(a, tid);
        String fwNow = PeanutsPrefs.hasFonts(a) ? "Firmware fonts installed" : "Optional: import Switch firmware fonts";

        View[] cards = {
                actionTile(a, "driver", "Custom GPU Driver", driverNow + "\nPick Turnip / Mesa Vulkan .zip or download builds.",
                        v -> DriverActivity.openForGame(a, tid, GAME_TITLE)),
                actionTile(a, "resolution", "Graphics Settings", gfxNow + "\nResolution, FPS cap, upscaler, frame gen & Vulkan tweaks.",
                        v -> StandaloneBridge.openGraphics(a, tid)),
                actionTile(a, "controller", "Controls & Touch", "Auto on-screen overlay when no external gamepad is detected; map controllers & gyro.",
                        v -> StandaloneBridge.openSettings(a, "controls")),
                actionTile(a, "folder-saves", "Saves & Firmware", fwNow + "\nBack up or import saves and system fonts.",
                        v -> StandaloneBridge.openSaves(a, tid)),
                actionTile(a, "contrast", "Theme: " + Themes.name(Themes.current(a)), "Lumiose Z-A blueprint, Glass panels & custom colors.",
                        v -> ThemePage.open(a)),
                actionTile(a, "settings", "All Settings", "Display, audio, screen rotation, logs & readiness check.",
                        v -> StandaloneBridge.openSettings(a, "graphics")),
        };

        int cols = wide ? 2 : 1;
        for (int i = 0; i < cards.length; i += cols) {
            LinearLayout row = PUi.row(a);
            row.setBaselineAligned(false);
            PUi.add(deck, row, i == 0 ? 0 : 10);
            for (int k = 0; k < cols; k++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (k > 0) lp.setMarginStart(PUi.dp(a, 10));
                if (i + k < cards.length) row.addView(cards[i + k], lp);
                else row.addView(new android.widget.Space(a), lp);
            }
        }
        return deck;
    }

    private static View obbCard(Activity a, String tid) {
        LinearLayout card = PUi.listCard(a);
        File obbDir = ObbInstaller.obbDir(a);
        File obbFile = ObbInstaller.findObb(a);
        long free = ObbInstaller.freeBytes(a);
        String extPath = StandaloneBridge.registeredGamePath(a, tid);

        PUi.Setting status = new PUi.Setting(a, "", "Storage & OBB Status", null)
                .value("Free space: " + ObbInstaller.gib(free) + " GiB"
                        + (ObbInstaller.isInstalled(a) ? " · Installed in app storage (no All files access needed)"
                        : extPath != null ? " · Using external folder: " + extPath
                        : obbFile != null ? " · Found " + obbFile.getName() + " (" + ObbInstaller.gib(obbFile.length()) + " GiB)"
                        : " · Expected: " + obbDir.getPath() + "/" + ObbInstaller.expectedObbName(a)));
        status.view.setClickable(false);
        status.view.setFocusable(false);
        Icons.tile((TextView) status.view.getChildAt(0), "storage");
        card.addView(status.view);

        PUi.Setting pick = new PUi.Setting(a, "", "Install from .obb file", v -> pickObb(a))
                .value("Select a built main.*.obb archive from Downloads or storage").chevron(a);
        Icons.tile((TextView) pick.view.getChildAt(0), "pack_in");
        card.addView(pick.view);

        PUi.Setting ext = new PUi.Setting(a, "", "Use external folder (optional)", v -> {
            if (!Environment.isExternalStorageManager()) {
                StandaloneBridge.openAccessSettings(a);
                Toasts.makeText(a, "Grant All files access to scan /sdcard/Pokemon Legends Z-A.", Toast.LENGTH_LONG).show();
            } else {
                rescan(a, tid);
            }
        }).value(Environment.isExternalStorageManager()
                ? "Scan /sdcard/Pokemon Legends Z-A & /sdcard/Peanut Roms"
                : "Requires All files access (not needed for OBB mode)").chevron(a);
        Icons.tile((TextView) ext.view.getChildAt(0), "folder-games");
        card.addView(ext.view);

        if (ObbInstaller.isInstalled(a) && obbFile != null) {
            PUi.Setting clean = new PUi.Setting(a, "", "Delete installer .obb", v -> {
                if (ObbInstaller.deleteObb(a)) {
                    Toasts.makeText(a, "Deleted " + obbFile.getName() + ". Game data and saves were kept.", Toast.LENGTH_LONG).show();
                    rebuild(a);
                } else {
                    Toasts.makeText(a, "Could not delete " + obbFile.getName(), Toast.LENGTH_LONG).show();
                }
            }).value("Reclaim " + ObbInstaller.gib(obbFile.length()) + " GiB from Android/obb").chevron(a);
            Icons.tile((TextView) clean.view.getChildAt(0), "trash");
            card.addView(clean.view);
        }

        PUi.Setting hint = new PUi.Setting(a, "", "Build OBB on PC", null)
                .value("./scripts/build-plza.sh obb <game.nup | base.nsp update.nsp> --push");
        hint.view.setClickable(false);
        hint.view.setFocusable(false);
        Icons.tile((TextView) hint.view.getChildAt(0), "terminal");
        card.addView(hint.view);

        return card;
    }

    private static View actionTile(Activity a, String iconName, String title, String subtitle, View.OnClickListener onClick) {
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        int p = PUi.dp(a, 14);
        t.setPadding(p, p, p, p);
        t.setBackground(ThemeParts.pressable(a, ThemeParts.Part.CARD, PUi.col(a, R.color.pn_card), PUi.dp(a, 18),
                PUi.col(a, R.color.pn_card_stroke), PUi.dp(a, 1)));

        TextView tile = new TextView(a);
        tile.setLayoutParams(new LinearLayout.LayoutParams(PUi.dp(a, 42), PUi.dp(a, 42)));
        tile.setBackground(ThemeParts.surface(a, ThemeParts.Part.TILE, PUi.col(a, R.color.pn_tint), PUi.dp(a, 12), 0, 0));
        tile.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        Icons.tile(tile, iconName);
        t.addView(tile);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(PUi.dp(a, 12), 0, PUi.dp(a, 8), 0);
        col.addView(PUi.text(a, title, 15.5f, R.color.pn_text, 700));
        TextView sub = PUi.text(a, subtitle, 12.5f, R.color.pn_text_2, 400);
        sub.setMaxLines(3);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        PUi.add(col, sub, 3);
        t.addView(col, PUi.weight());

        ImageView chev = new ImageView(a);
        chev.setImageDrawable(PUi.icon(a, R.drawable.ic_chevron, R.color.pn_text_2));
        chev.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        t.addView(chev, new LinearLayout.LayoutParams(PUi.dp(a, 18), PUi.dp(a, 18)));

        t.setClickable(true);
        t.setFocusable(true);
        t.setContentDescription(title + ". " + subtitle);
        t.setOnClickListener(Haptics.on(Haptics.Word.CLICK, onClick));
        return t;
    }

    private static View coverArt(Activity a, String tid, int sizeDp) {
        int px = PUi.dp(a, sizeDp);
        File icon = new File(PeanutsPrefs.iconsDir(a), tid + ".png");
        if (icon.isFile() && icon.length() > 0) {
            Bitmap b = BitmapFactory.decodeFile(icon.getPath());
            if (b != null) {
                ImageView iv = new ImageView(a);
                iv.setImageBitmap(b);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackground(ThemeParts.surface(a, ThemeParts.Part.COVER, PUi.col(a, R.color.pn_tint), PUi.dp(a, 18),
                        PUi.col(a, R.color.pn_card_stroke), PUi.dp(a, 1)));
                iv.setClipToOutline(true);
                iv.setLayoutParams(new LinearLayout.LayoutParams(px, px));
                iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                return iv;
            }
        }
        FrameLayout box = new FrameLayout(a);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xFF0E293A, 0xFF091722});
        bg.setCornerRadius(PUi.dp(a, 18));
        bg.setStroke(PUi.dp(a, 1.5f), PUi.col(a, R.color.pn_primary));
        box.setBackground(bg);
        box.setLayoutParams(new LinearLayout.LayoutParams(px, px));
        ImageView crest = Themes.badge(a, Math.round(sizeDp * 0.72f));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(PUi.dp(a, Math.round(sizeDp * 0.72f)), PUi.dp(a, Math.round(sizeDp * 0.72f)), Gravity.CENTER);
        box.addView(crest, lp);
        return box;
    }

    private static void pickObb(Activity a) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivityForResult(i, REQ_PICK_OBB);
        } catch (android.content.ActivityNotFoundException e) {
            Toasts.makeText(a, "No file picker available on this device.", Toast.LENGTH_LONG).show();
        }
    }

    private static void rescan(Activity a, String tid) {
        lastError = null;
        externalScanned = false;
        File obb = ObbInstaller.findObb(a);
        if (obb != null) {
            Toasts.makeText(a, "Found " + obb.getName(), Toast.LENGTH_SHORT).show();
        } else if (Environment.isExternalStorageManager() && scanExternal(a, tid)) {
            Toasts.makeText(a, "Found Pokémon Legends: Z-A game files.", Toast.LENGTH_SHORT).show();
        } else {
            Toasts.makeText(a, "No OBB found in Android/obb/" + a.getPackageName(), Toast.LENGTH_LONG).show();
        }
        rebuild(a);
    }

    private static boolean scanExternal(Activity a, String tid) {
        for (String p : EXTERNAL_ROOTS) {
            if (StandaloneBridge.tryRegisterExternal(a, tid, GAME_TITLE, new File(p))) return true;
        }
        List<String> extra = PeanutsPrefs.gameDirs(a);
        for (String p : extra) {
            if (StandaloneBridge.tryRegisterExternal(a, tid, GAME_TITLE, new File(p))) return true;
        }
        return false;
    }

    private static void startFileInstall(Activity a, File obbFile) {
        lastError = null;
        activeCancel = new AtomicBoolean(false);
        activePhase = "verifying";
        activePath = obbFile.getName();
        activeDone = 0;
        activeTotal = obbFile.length();
        activeFilesDone = 0;
        activeFilesTotal = 0;
        activeBps = 0;
        try {
            ObbFormat.Manifest m = ObbFormat.readManifest(obbFile);
            activeTotal = m.totalBytes;
            activeFilesTotal = m.files.size();
            if (!ObbInstaller.hasSpaceFor(a, m.totalBytes)) {
                lastError = "Not enough free storage: need " + ObbInstaller.gib(m.totalBytes + (512L << 20))
                        + " GiB free (" + ObbInstaller.gib(ObbInstaller.freeBytes(a)) + " GiB available).";
                rebuild(a);
                return;
            }
        } catch (IOException e) {
            lastError = "Invalid OBB: " + e.getMessage();
            rebuild(a);
            return;
        }
        ObbInstaller.installFromFile(a, obbFile, activeCancel, new ObbInstaller.Callback() {
            private long lastUi;
            @Override public void onProgress(String phase, String path, long done, long total, int fd, int ft, long bps) {
                activePhase = phase; activePath = path; activeDone = done; activeTotal = total;
                activeFilesDone = fd; activeFilesTotal = ft; activeBps = bps;
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastUi >= 250 || "done".equals(phase)) { lastUi = now; rebuild(a); }
            }
            @Override public void onDone(boolean ok, String error) {
                activeCancel = null;
                if (ok) {
                    lastError = null;
                    Toasts.makeText(a, "Pokémon Legends: Z-A installed and verified!", Toast.LENGTH_LONG).show();
                } else {
                    lastError = "cancelled".equals(error) ? "Installation cancelled. Verified files remain staged for resume." : error;
                }
                rebuild(a);
            }
        });
        rebuild(a);
    }

    private static void startUriInstall(Activity a, Uri uri) {
        lastError = null;
        activeCancel = new AtomicBoolean(false);
        activePhase = "extracting";
        activePath = "Reading selected OBB…";
        activeDone = 0;
        activeTotal = 0;
        activeFilesDone = 0;
        activeFilesTotal = 0;
        activeBps = 0;
        ObbInstaller.installFromUri(a, uri, activeCancel, new ObbInstaller.Callback() {
            private long lastUi;
            @Override public void onProgress(String phase, String path, long done, long total, int fd, int ft, long bps) {
                activePhase = phase; activePath = path; activeDone = done; activeTotal = total;
                activeFilesDone = fd; activeFilesTotal = ft; activeBps = bps;
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastUi >= 250 || "done".equals(phase)) { lastUi = now; rebuild(a); }
            }
            @Override public void onDone(boolean ok, String error) {
                activeCancel = null;
                if (ok) {
                    lastError = null;
                    Toasts.makeText(a, "Pokémon Legends: Z-A installed and verified!", Toast.LENGTH_LONG).show();
                } else {
                    lastError = "cancelled".equals(error) ? "Installation cancelled." : error;
                }
                rebuild(a);
            }
        });
        rebuild(a);
    }

    private static void rebuild(Activity a) {
        if (a.isFinishing() || a.isDestroyed()) return;
        StandaloneBridge.refreshHome(a);
    }
}
