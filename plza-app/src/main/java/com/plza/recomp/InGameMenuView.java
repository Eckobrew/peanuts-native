package com.plza.recomp;

import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public final class InGameMenuView extends FrameLayout {
    public interface Callbacks {
        boolean isPaused();
        void onResume();
        void onTogglePause();
        void onFpsChanged(int fps);
        void onFgChanged(boolean on, int mult);
        void onShowFpsChanged(boolean show);
        void onTouchModeChanged(int mode);
        void onEditTouchLayout();
        void onOpenSettings();
        void onExitGame();
    }

    private final Callbacks cb;
    private final LinearLayout drawer;
    private final LinearLayout rows;
    private final List<View> items = new ArrayList<>();
    private int focusIdx;

    public InGameMenuView(Context c, Callbacks cb) {
        super(c);
        this.cb = cb;
        setVisibility(GONE);
        setBackgroundColor(0x99000000);
        setOnClickListener(v -> close());

        drawer = new LinearLayout(c);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackground(LumioseUi.box(0xF509141E, LumioseUi.dp(c, 20), LumioseUi.STROKE, LumioseUi.dp(c, 1.5f)));
        int p = LumioseUi.dp(c, 16);
        drawer.setPadding(p, p, p, p);
        drawer.setClickable(true);

        TextView head = LumioseUi.text(c, BuildConfig.GAME_NAME, 17f, LumioseUi.TEXT, true);
        drawer.addView(head);
        TextView sub = LumioseUi.text(c, "In-Game Menu", 12f, LumioseUi.GOLD, true);
        drawer.addView(sub);

        ScrollView scroll = new ScrollView(c);
        rows = new LinearLayout(c);
        rows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(rows);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, 0, 1);
        slp.topMargin = LumioseUi.dp(c, 10);
        drawer.addView(scroll, slp);

        LayoutParams dlp = new LayoutParams(LumioseUi.dp(c, 320), -1, Gravity.END);
        int m = LumioseUi.dp(c, 12);
        dlp.setMargins(m, m, m, m);
        addView(drawer, dlp);
        LumioseUi.applySystemInsets(this, 0, 0, 0, 0);
    }

    public boolean isOpen() { return getVisibility() == VISIBLE; }

    public void open() {
        focusIdx = 0;
        rebuild();
        setVisibility(VISIBLE);
        drawer.setTranslationX(drawer.getWidth() > 0 ? drawer.getWidth() : LumioseUi.dp(getContext(), 340));
        drawer.animate().translationX(0).setDuration(180).start();
    }

    public void close() {
        if (!isOpen()) return;
        setVisibility(GONE);
    }

    public boolean handleKey(KeyEvent e) {
        if (!isOpen() || e.getAction() != KeyEvent.ACTION_DOWN) return isOpen();
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_BUTTON_B) {
            close();
            cb.onResume();
            return true;
        }
        if (k == KeyEvent.KEYCODE_DPAD_UP && focusIdx > 0) {
            focusIdx--;
            highlight();
            return true;
        }
        if (k == KeyEvent.KEYCODE_DPAD_DOWN && focusIdx < items.size() - 1) {
            focusIdx++;
            highlight();
            return true;
        }
        if (k == KeyEvent.KEYCODE_BUTTON_A || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
            if (focusIdx >= 0 && focusIdx < items.size()) items.get(focusIdx).performClick();
            return true;
        }
        return true;
    }

    private void rebuild() {
        Context c = getContext();
        rows.removeAllViews();
        items.clear();

        addItem("Resume Game", null, false, () -> { close(); cb.onResume(); });
        addItem(cb.isPaused() ? "Unpause Game" : "Pause Game", null, false, () -> { cb.onTogglePause(); close(); });

        int fps = PlzaPrefs.fpsCap(c);
        addItem("Frame Rate Cap", fps == 0 ? "Uncapped" : fps + " fps", false, () -> {
            int next = cycleFps(PlzaPrefs.fpsCap(c));
            PlzaPrefs.setFpsCap(c, next);
            cb.onFpsChanged(next);
            rebuild();
        });

        if (BuildConfig.LSFG_ENABLED) {
            boolean fgOn = PlzaPrefs.frameGen(c);
            int mult = PlzaPrefs.fgMult(c);
            addItem("Frame Generation", fgOn ? mult + "×" : "Off", false, () -> {
                if (!fgOn) { PlzaPrefs.setFrameGen(c, true); PlzaPrefs.setFgMult(c, 2); cb.onFgChanged(true, 2); }
                else if (mult < 4) { PlzaPrefs.setFgMult(c, mult + 1); cb.onFgChanged(true, mult + 1); }
                else { PlzaPrefs.setFrameGen(c, false); cb.onFgChanged(false, mult); }
                rebuild();
            });
        }

        boolean showFps = PlzaPrefs.showFps(c);
        addItem("FPS Counter", showFps ? "On" : "Off", false, () -> {
            PlzaPrefs.setShowFps(c, !showFps);
            cb.onShowFpsChanged(!showFps);
            rebuild();
        });

        int tm = PlzaPrefs.touchMode(c);
        String tmName = tm == PlzaPrefs.TOUCH_ON ? "Always On" : (tm == PlzaPrefs.TOUCH_OFF ? "Always Off" : "Auto");
        addItem("On-Screen Gamepad", tmName, false, () -> {
            int next = (tm + 1) % 3;
            PlzaPrefs.setTouchMode(c, next);
            cb.onTouchModeChanged(next);
            rebuild();
        });

        addItem("Edit Touch Layout", null, false, () -> { close(); cb.onEditTouchLayout(); });
        addItem("Settings & GPU Driver", "Restarts game", false, () -> { close(); cb.onOpenSettings(); });
        addItem("Exit Game", null, true, () -> { close(); cb.onExitGame(); });
        highlight();
    }

    private void addItem(String title, String val, boolean danger, Runnable run) {
        Context c = getContext();
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        int p = LumioseUi.dp(c, 12);
        r.setPadding(p, p, p, p);
        TextView tv = LumioseUi.text(c, title, 14.5f, danger ? LumioseUi.DANGER : LumioseUi.TEXT, true);
        r.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (val != null) {
            r.addView(LumioseUi.text(c, val, 13f, LumioseUi.EMERALD, true));
        }
        r.setClickable(true);
        r.setFocusable(true);
        r.setOnClickListener(v -> run.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = LumioseUi.dp(c, 6);
        rows.addView(r, lp);
        items.add(r);
    }

    private void highlight() {
        for (int i = 0; i < items.size(); i++) {
            boolean sel = i == focusIdx;
            items.get(i).setBackground(LumioseUi.box(
                    sel ? 0xFF153835 : LumioseUi.SURFACE,
                    LumioseUi.dp(getContext(), 12),
                    sel ? LumioseUi.EMERALD : LumioseUi.STROKE,
                    LumioseUi.dp(getContext(), sel ? 1.8f : 1f)));
        }
    }

    private static int cycleFps(int cur) {
        for (int i = 0; i < PlzaPrefs.FPS_CHOICES.length; i++) {
            if (PlzaPrefs.FPS_CHOICES[i] == cur) {
                return PlzaPrefs.FPS_CHOICES[(i + 1) % PlzaPrefs.FPS_CHOICES.length];
            }
        }
        return 30;
    }
}
