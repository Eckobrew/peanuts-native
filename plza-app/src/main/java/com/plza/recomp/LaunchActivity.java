package com.plza.recomp;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class LaunchActivity extends Activity {
    public static final String ACTION_SETTINGS = "com.plza.recomp.ACTION_SETTINGS";
    private static final int REQ_PICK_OBB = 41;

    private AtomicBoolean cancelFlag;
    private String phase = "";
    private String currentPath = "";
    private String lastError = "";
    private long doneBytes, totalBytes, bps;
    private int filesDone, filesTotal;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ObbInstaller.importStagedData(this);

        Intent intent = getIntent();
        if (ACTION_SETTINGS.equals(intent.getAction()) || intent.getBooleanExtra("open_settings", false)) {
            startActivity(new Intent(this, SettingsActivity.class));
            finish();
            return;
        }

        if (checkUnexpectedExit()) {
            Intent s = new Intent(this, SettingsActivity.class);
            s.putExtra("crash_notice", true);
            startActivity(s);
            finish();
            return;
        }

        if (ObbInstaller.isInstalled(this)) {
            launchGame();
            return;
        }

        renderSetup();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!ObbInstaller.isRunning() && ObbInstaller.isInstalled(this)) {
            launchGame();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_OBB && resultCode == RESULT_OK && data != null && data.getData() != null) {
            startUriInstall(data.getData());
        }
    }

    private boolean checkUnexpectedExit() {
        File rec = new File(getFilesDir(), "last-exit.txt");
        if (!rec.isFile()) return false;
        String text = "";
        try {
            text = new String(Files.readAllBytes(rec.toPath()), StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
        rec.delete();
        if (text.contains("state=stopped")) return false;
        if (text.contains("state=native")) return true;
        if (text.contains("rc=")) {
            for (String line : text.split("\n")) {
                if (line.startsWith("rc=")) {
                    String val = line.substring(3).trim();
                    if (!"0".equals(val) && !val.isEmpty()) return true;
                }
            }
        }
        return false;
    }

    private void launchGame() {
        startActivity(new Intent(this, GameActivity.class));
        finish();
    }

    private void renderSetup() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(LumioseUi.BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        int pad = LumioseUi.dp(this, 24);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout card = LumioseUi.card(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        int cp = LumioseUi.dp(this, 22);
        card.setPadding(cp, cp, cp, cp);

        ImageView crest = new ImageView(this);
        crest.setImageResource(R.drawable.ic_lumiose_crest);
        card.addView(crest, new LinearLayout.LayoutParams(LumioseUi.dp(this, 78), LumioseUi.dp(this, 78)));

        TextView title = LumioseUi.text(this, BuildConfig.GAME_NAME, 22f, LumioseUi.TEXT, true);
        title.setGravity(Gravity.CENTER);
        LumioseUi.addTop(card, title, 12);

        TextView sub = LumioseUi.text(this, "Install game data (.obb) to begin", 13.5f, LumioseUi.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        LumioseUi.addTop(card, sub, 4);

        boolean installing = ObbInstaller.isRunning();
        File obb = ObbInstaller.findObb(this);

        if (installing) {
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgress(totalBytes > 0 ? (int) Math.min(1000L, doneBytes * 1000L / totalBytes) : 0);
            LumioseUi.addTop(card, bar, 20);

            String label = (phase.isEmpty() ? "extracting" : phase).toUpperCase(Locale.ROOT)
                    + " · " + ObbInstaller.gib(doneBytes) + " / " + ObbInstaller.gib(totalBytes) + " GiB"
                    + (filesTotal > 0 ? " (" + filesDone + "/" + filesTotal + ")" : "")
                    + (bps > 0 ? " · " + (bps / (1024 * 1024)) + " MB/s" : "");
            TextView tv = LumioseUi.text(this, label, 13f, LumioseUi.EMERALD, true);
            tv.setGravity(Gravity.CENTER);
            LumioseUi.addTop(card, tv, 10);

            if (!currentPath.isEmpty()) {
                TextView p = LumioseUi.text(this, currentPath, 12f, LumioseUi.MUTED, false);
                p.setGravity(Gravity.CENTER);
                LumioseUi.addTop(card, p, 4);
            }

            Button cancel = LumioseUi.dangerButton(this, "Cancel", v -> {
                if (cancelFlag != null) cancelFlag.set(true);
            });
            LumioseUi.addTop(card, cancel, 16);
        } else {
            if (!lastError.isEmpty()) {
                TextView err = LumioseUi.text(this, lastError, 13f, LumioseUi.DANGER, true);
                err.setBackground(LumioseUi.box(LumioseUi.DANGER_BG, LumioseUi.dp(this, 10), 0xFF6A2930, LumioseUi.dp(this, 1)));
                int ep = LumioseUi.dp(this, 12);
                err.setPadding(ep, ep, ep, ep);
                LumioseUi.addTop(card, err, 14);
            }

            if (obb != null) {
                Button install = LumioseUi.primaryButton(this,
                        "Install Game Data (" + ObbInstaller.gib(obb.length()) + " GiB)",
                        v -> startFileInstall(obb));
                LumioseUi.addTop(card, install, 20);
            } else {
                Button pick = LumioseUi.primaryButton(this, "Pick .obb File", v -> pickObb());
                LumioseUi.addTop(card, pick, 20);

                Button rescan = LumioseUi.tonalButton(this, "Rescan OBB Folder", v -> {
                    lastError = "";
                    if (ObbInstaller.findObb(this) == null) {
                        Toast.makeText(this, "No .obb found in " + ObbInstaller.obbDir(this), Toast.LENGTH_LONG).show();
                    }
                    renderSetup();
                });
                LumioseUi.addTop(card, rescan, 10);

                TextView hint = LumioseUi.text(this,
                        "Place " + ObbInstaller.expectedObbName(this) + " in:\n" + ObbInstaller.obbDir(this),
                        12f, LumioseUi.MUTED, false);
                hint.setGravity(Gravity.CENTER);
                hint.setTextIsSelectable(true);
                LumioseUi.addTop(card, hint, 12);
            }

            Button settings = LumioseUi.tonalButton(this, "Settings & GPU Driver",
                    v -> startActivity(new Intent(this, SettingsActivity.class)));
            LumioseUi.addTop(card, settings, 12);
        }

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(card, clp);
        scroll.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        LumioseUi.applySystemInsets(root, 24, 24, 24, 24);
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

    private void startFileInstall(File obb) {
        lastError = "";
        cancelFlag = new AtomicBoolean(false);
        phase = "verifying";
        currentPath = obb.getName();
        doneBytes = 0;
        totalBytes = obb.length();
        filesDone = 0;
        filesTotal = 0;
        bps = 0;
        ObbInstaller.installFromFile(this, obb, cancelFlag, installCallback());
        renderSetup();
    }

    private void startUriInstall(Uri uri) {
        lastError = "";
        cancelFlag = new AtomicBoolean(false);
        phase = "extracting";
        currentPath = "Reading selected OBB…";
        doneBytes = 0;
        totalBytes = 0;
        filesDone = 0;
        filesTotal = 0;
        bps = 0;
        ObbInstaller.installFromUri(this, uri, cancelFlag, installCallback());
        renderSetup();
    }

    private ObbInstaller.Callback installCallback() {
        return new ObbInstaller.Callback() {
            private long lastUi;

            @Override
            public void onProgress(String p, String path, long done, long total, int fd, int ft, long speed) {
                phase = p;
                currentPath = path;
                doneBytes = done;
                totalBytes = total;
                filesDone = fd;
                filesTotal = ft;
                bps = speed;
                long now = SystemClock.uptimeMillis();
                if (now - lastUi >= 250 || "done".equals(p)) {
                    lastUi = now;
                    if (!isFinishing() && !isDestroyed()) renderSetup();
                }
            }

            @Override
            public void onDone(boolean ok, String error) {
                cancelFlag = null;
                if (isFinishing() || isDestroyed()) return;
                if (ok) {
                    launchGame();
                } else {
                    lastError = "cancelled".equals(error) ? "Installation cancelled. Verified files stay staged." : error;
                    renderSetup();
                }
            }
        };
    }
}
