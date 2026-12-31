package com.plza.recomp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class TouchOverlayView extends FrameLayout {
    private static final int KIND_BTN = 0;
    private static final int KIND_STICK = 1;
    private static final int KIND_DPAD = 2;

    private static final long BTN_A = 1L << 0;
    private static final long BTN_B = 1L << 1;
    private static final long BTN_X = 1L << 2;
    private static final long BTN_Y = 1L << 3;
    private static final long BTN_L = 1L << 6;
    private static final long BTN_R = 1L << 7;
    private static final long BTN_ZL = 1L << 8;
    private static final long BTN_ZR = 1L << 9;
    private static final long BTN_PLUS = 1L << 10;
    private static final long BTN_MINUS = 1L << 11;
    private static final long BTN_LEFT = 1L << 12;
    private static final long BTN_UP = 1L << 13;
    private static final long BTN_RIGHT = 1L << 14;
    private static final long BTN_DOWN = 1L << 15;

    static final class Ctl {
        final int kind;
        final long bits;
        final int stick;
        final String label;
        float x, y, r;

        Ctl(int kind, long bits, int stick, float x, float y, float r, String label) {
            this.kind = kind;
            this.bits = bits;
            this.stick = stick;
            this.x = x;
            this.y = y;
            this.r = r;
            this.label = label;
        }
    }

    private final List<Ctl> ctls = new ArrayList<>();
    private final long[] pressed = new long[24];
    private final float[] stickState = new float[4];
    private final PadCanvas canvasView;
    private final LinearLayout editBar;

    private boolean externalGamepad;
    private boolean editMode;
    private int selectedIdx = -1;
    private int dragIdx = -1;
    private float dragOffX, dragOffY;
    private Runnable onMenuPressed;
    private Runnable onEditClosed;
    private final RectF menuRect = new RectF();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public TouchOverlayView(Context context) {
        super(context);
        canvasView = new PadCanvas(context);
        addView(canvasView, new LayoutParams(-1, -1));

        editBar = new LinearLayout(context);
        editBar.setOrientation(LinearLayout.HORIZONTAL);
        editBar.setGravity(Gravity.CENTER_VERTICAL);
        int ep = LumioseUi.dp(context, 8);
        editBar.setPadding(ep, ep, ep, ep);
        editBar.setBackground(LumioseUi.box(0xE60E1C2A, LumioseUi.dp(context, 14), LumioseUi.EMERALD, LumioseUi.dp(context, 1.5f)));
        editBar.setVisibility(GONE);

        Button smaller = LumioseUi.tonalButton(context, "− Size", v -> resizeSelected(-0.01f));
        Button bigger = LumioseUi.tonalButton(context, "+ Size", v -> resizeSelected(0.01f));
        Button reset = LumioseUi.tonalButton(context, "Reset", v -> {
            PlzaPrefs.setTouchLayoutJson(context, "");
            loadLayout();
            pushLayoutToHost();
            canvasView.invalidate();
        });
        Button save = LumioseUi.primaryButton(context, "Save", v -> {
            saveLayout();
            setEditMode(false);
        });
        int sp = LumioseUi.dp(context, 6);
        for (Button b : new Button[]{smaller, bigger, reset, save}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMarginStart(sp);
            lp.setMarginEnd(sp);
            editBar.addView(b, lp);
        }
        LayoutParams barLp = new LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        barLp.topMargin = LumioseUi.dp(context, 14);
        addView(editBar, barLp);

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);

        loadLayout();
    }

    public void setOnMenuPressed(Runnable r) { this.onMenuPressed = r; }
    public void setOnEditClosed(Runnable r) { this.onEditClosed = r; }

    public void setExternalGamepadConnected(boolean connected) {
        externalGamepad = connected;
        applyVisibility();
    }

    public boolean controlsVisible() {
        int m = PlzaPrefs.touchMode(getContext());
        if (m == PlzaPrefs.TOUCH_OFF) return false;
        if (m == PlzaPrefs.TOUCH_ON) return true;
        return !externalGamepad;
    }

    public boolean isEditMode() { return editMode; }

    public void setEditMode(boolean on) {
        editMode = on;
        selectedIdx = -1;
        dragIdx = -1;
        editBar.setVisibility(on ? VISIBLE : GONE);
        if (on) {
            setVisibility(VISIBLE);
            NativeHost.touchControlsEnable(false);
        } else {
            applyVisibility();
            if (onEditClosed != null) onEditClosed.run();
        }
        canvasView.invalidate();
    }

    public void reloadSettings() {
        loadLayout();
        pushLayoutToHost();
        applyVisibility();
        canvasView.invalidate();
    }

    public void syncHostNow() {
        pushLayoutToHost();
        applyVisibility();
    }

    private void applyVisibility() {
        boolean show = editMode || controlsVisible();
        NativeHost.touchControlsEnable(!editMode && show);
        canvasView.invalidate();
    }

    private void loadLayout() {
        ctls.clear();
        String json = PlzaPrefs.touchLayoutJson(getContext());
        if (!json.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length() && i < 24; i++) {
                    JSONObject o = arr.getJSONObject(i);
                    ctls.add(new Ctl(o.getInt("k"), o.getLong("b"), o.getInt("s"),
                            (float) o.getDouble("x"), (float) o.getDouble("y"), (float) o.getDouble("r"),
                            o.getString("l")));
                }
                if (!ctls.isEmpty()) return;
            } catch (JSONException ignored) {
                ctls.clear();
            }
        }
        float scale = PlzaPrefs.touchScale(getContext()) / 100f;
        // Exact nxin_touch_default_layout positions from engine/host/android/input_map.c
        ctls.add(new Ctl(KIND_STICK, 0, 0, 0.13f, 0.60f, 0.15f * scale, "L"));
        ctls.add(new Ctl(KIND_DPAD, BTN_UP | BTN_DOWN | BTN_LEFT | BTN_RIGHT, 0, 0.28f, 0.83f, 0.11f * scale, "+"));
        ctls.add(new Ctl(KIND_BTN, BTN_A, 0, 0.935f, 0.55f, 0.065f * scale, "A"));
        ctls.add(new Ctl(KIND_BTN, BTN_B, 0, 0.87f, 0.69f, 0.065f * scale, "B"));
        ctls.add(new Ctl(KIND_BTN, BTN_X, 0, 0.87f, 0.41f, 0.065f * scale, "X"));
        ctls.add(new Ctl(KIND_BTN, BTN_Y, 0, 0.805f, 0.55f, 0.065f * scale, "Y"));
        ctls.add(new Ctl(KIND_STICK, 0, 1, 0.72f, 0.83f, 0.11f * scale, "R"));
        ctls.add(new Ctl(KIND_BTN, BTN_ZL, 0, 0.05f, 0.10f, 0.065f * scale, "ZL"));
        ctls.add(new Ctl(KIND_BTN, BTN_L, 0, 0.14f, 0.12f, 0.065f * scale, "L"));
        ctls.add(new Ctl(KIND_BTN, BTN_R, 0, 0.86f, 0.12f, 0.065f * scale, "R"));
        ctls.add(new Ctl(KIND_BTN, BTN_ZR, 0, 0.95f, 0.10f, 0.065f * scale, "ZR"));
        ctls.add(new Ctl(KIND_BTN, BTN_MINUS, 0, 0.40f, 0.08f, 0.045f * scale, "−"));
        ctls.add(new Ctl(KIND_BTN, BTN_PLUS, 0, 0.60f, 0.08f, 0.045f * scale, "+"));
    }

    private void saveLayout() {
        JSONArray arr = new JSONArray();
        for (Ctl c : ctls) {
            try {
                JSONObject o = new JSONObject();
                o.put("k", c.kind);
                o.put("b", c.bits);
                o.put("s", c.stick);
                o.put("x", c.x);
                o.put("y", c.y);
                o.put("r", c.r);
                o.put("l", c.label);
                arr.put(o);
            } catch (JSONException ignored) {}
        }
        PlzaPrefs.setTouchLayoutJson(getContext(), arr.toString());
        pushLayoutToHost();
    }

    private void resizeSelected(float delta) {
        if (selectedIdx < 0 || selectedIdx >= ctls.size()) return;
        Ctl c = ctls.get(selectedIdx);
        c.r = Math.max(0.03f, Math.min(0.24f, c.r + delta));
        canvasView.invalidate();
    }

    private void pushLayoutToHost() {
        float[] f = new float[ctls.size() * 6];
        for (int i = 0; i < ctls.size(); i++) {
            Ctl c = ctls.get(i);
            int o = i * 6;
            f[o] = c.kind;
            f[o + 1] = (float) c.bits;
            f[o + 2] = c.stick;
            f[o + 3] = c.x;
            f[o + 4] = c.y;
            f[o + 5] = c.r;
        }
        NativeHost.touchControlsSet(f);
        for (int i = 0; i < ctls.size(); i++) {
            if (ctls.get(i).kind == KIND_DPAD) NativeHost.touchDpadShape(i, 1.0f, 1.0f, false);
        }
        int inv = (PlzaPrefs.invertRX(getContext()) ? 1 : 0) | (PlzaPrefs.invertRY(getContext()) ? 2 : 0);
        NativeHost.touchInvert(inv);
        if (getWidth() > 0 && getHeight() > 0) {
            NativeHost.touchLayout(getWidth(), getHeight(), 0f, 0f, 1f, 1f);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            float mw = LumioseUi.dp(getContext(), 72);
            float mh = LumioseUi.dp(getContext(), 28);
            float top = LumioseUi.dp(getContext(), 10);
            menuRect.set((w - mw) / 2f, top, (w + mw) / 2f, top + mh);
            pushLayoutToHost();
        }
    }

    private final class PadCanvas extends View {
        PadCanvas(Context context) {
            super(context);
            setWillNotDraw(false);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return false;
            int action = e.getActionMasked();

            if (editMode) {
                float ex = e.getX(), ey = e.getY();
                if (action == MotionEvent.ACTION_DOWN) {
                    dragIdx = hitControl(ex, ey, w, h);
                    selectedIdx = dragIdx;
                    if (dragIdx >= 0) {
                        Ctl c = ctls.get(dragIdx);
                        dragOffX = c.x - ex / w;
                        dragOffY = c.y - ey / h;
                    }
                    invalidate();
                    return true;
                } else if (action == MotionEvent.ACTION_MOVE && dragIdx >= 0) {
                    Ctl c = ctls.get(dragIdx);
                    c.x = Math.max(0.04f, Math.min(0.96f, ex / w + dragOffX));
                    c.y = Math.max(0.08f, Math.min(0.94f, ey / h + dragOffY));
                    invalidate();
                    return true;
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    dragIdx = -1;
                    return true;
                }
                return true;
            }

            if (action == MotionEvent.ACTION_DOWN && menuRect.contains(e.getX(), e.getY())) {
                if (onMenuPressed != null) onMenuPressed.run();
                return true;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                for (int i = 0; i < e.getPointerCount(); i++) {
                    NativeHost.touch2(action, e.getPointerId(i), e.getX(i) / w, e.getY(i) / h, e.getTouchMajor(i) / h);
                }
            } else {
                int idx = e.getActionIndex();
                NativeHost.touch2(action, e.getPointerId(idx), e.getX(idx) / w, e.getY(idx) / h, e.getTouchMajor(idx) / h);
            }
            if (controlsVisible()) invalidate();
            return true;
        }

        private int hitControl(float px, float py, int w, int h) {
            int best = -1;
            float bestD = Float.MAX_VALUE;
            for (int i = 0; i < ctls.size(); i++) {
                Ctl c = ctls.get(i);
                float cx = c.x * w, cy = c.y * h, rad = c.r * h * 1.15f;
                float d = (float) Math.hypot(px - cx, py - cy);
                if (d <= rad && d < bestD) { best = i; bestD = d; }
            }
            return best;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            boolean showPad = editMode || controlsVisible();
            int opacity = PlzaPrefs.touchOpacity(getContext());
            int alpha = Math.round(opacity * 2.55f);

            // Top-center translucent Menu pill (always reachable even when external controller is auto-hiding buttons)
            if (!editMode) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(withAlpha(LumioseUi.SURFACE, showPad ? Math.min(200, alpha) : 90));
                canvas.drawRoundRect(menuRect, menuRect.height() / 2f, menuRect.height() / 2f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(LumioseUi.dp(getContext(), 1));
                paint.setColor(withAlpha(LumioseUi.EMERALD, showPad ? 160 : 80));
                canvas.drawRoundRect(menuRect, menuRect.height() / 2f, menuRect.height() / 2f, paint);
                textPaint.setTextSize(LumioseUi.dp(getContext(), 11));
                textPaint.setColor(withAlpha(LumioseUi.TEXT, showPad ? 230 : 140));
                canvas.drawText("MENU", menuRect.centerX(), menuRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
            }

            if (!showPad) return;

            NativeHost.touchControlsState(pressed, stickState);

            for (int i = 0; i < ctls.size(); i++) {
                Ctl c = ctls.get(i);
                float cx = c.x * w, cy = c.y * h, rad = c.r * h;
                boolean active = !editMode && pressed[i] != 0;
                boolean selected = editMode && i == selectedIdx;
                int strokeCol = selected ? LumioseUi.GOLD : (active ? LumioseUi.EMERALD : LumioseUi.STROKE);

                if (c.kind == KIND_STICK) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(withAlpha(LumioseUi.BG, Math.round(alpha * 0.55f)));
                    canvas.drawCircle(cx, cy, rad, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(LumioseUi.dp(getContext(), selected ? 2.5f : 1.5f));
                    paint.setColor(withAlpha(selected ? LumioseUi.GOLD : LumioseUi.EMERALD, Math.round(alpha * 0.85f)));
                    canvas.drawCircle(cx, cy, rad, paint);

                    float sx = editMode ? 0f : stickState[c.stick * 2];
                    float sy = editMode ? 0f : stickState[c.stick * 2 + 1];
                    float tx = cx + sx * rad * 0.5f;
                    float ty = cy - sy * rad * 0.5f;
                    float tr = rad * 0.42f;
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(withAlpha(LumioseUi.SURFACE, Math.min(230, alpha + 30)));
                    canvas.drawCircle(tx, ty, tr, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(LumioseUi.dp(getContext(), 1.8f));
                    paint.setColor(withAlpha(Math.hypot(sx, sy) > 0.1f ? LumioseUi.GOLD : LumioseUi.EMERALD, alpha));
                    canvas.drawCircle(tx, ty, tr, paint);
                    textPaint.setTextSize(tr * 0.72f);
                    textPaint.setColor(withAlpha(LumioseUi.TEXT, alpha));
                    canvas.drawText(c.label, tx, ty - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
                } else if (c.kind == KIND_DPAD) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(withAlpha(LumioseUi.BG, Math.round(alpha * 0.45f)));
                    canvas.drawCircle(cx, cy, rad, paint);
                    float arm = rad * 0.34f;
                    float ext = rad * 0.96f;
                    path.reset();
                    path.moveTo(cx - arm, cy - ext);
                    path.lineTo(cx + arm, cy - ext);
                    path.lineTo(cx + arm, cy - arm);
                    path.lineTo(cx + ext, cy - arm);
                    path.lineTo(cx + ext, cy + arm);
                    path.lineTo(cx + arm, cy + arm);
                    path.lineTo(cx + arm, cy + ext);
                    path.lineTo(cx - arm, cy + ext);
                    path.lineTo(cx - arm, cy + arm);
                    path.lineTo(cx - ext, cy + arm);
                    path.lineTo(cx - ext, cy - arm);
                    path.lineTo(cx - arm, cy - arm);
                    path.close();
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(withAlpha(LumioseUi.SURFACE, Math.round(alpha * 0.85f)));
                    canvas.drawPath(path, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(LumioseUi.dp(getContext(), selected ? 2.5f : 1.5f));
                    paint.setColor(withAlpha(selected ? LumioseUi.GOLD : LumioseUi.EMERALD, alpha));
                    canvas.drawPath(path, paint);

                    long p = editMode ? 0L : pressed[i];
                    drawDirHighlight(canvas, cx, cy - ext * 0.62f, arm * 0.55f, (p & BTN_UP) != 0, alpha);
                    drawDirHighlight(canvas, cx, cy + ext * 0.62f, arm * 0.55f, (p & BTN_DOWN) != 0, alpha);
                    drawDirHighlight(canvas, cx - ext * 0.62f, cy, arm * 0.55f, (p & BTN_LEFT) != 0, alpha);
                    drawDirHighlight(canvas, cx + ext * 0.62f, cy, arm * 0.55f, (p & BTN_RIGHT) != 0, alpha);
                } else {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(withAlpha(active ? LumioseUi.EMERALD : LumioseUi.SURFACE, active ? Math.min(230, alpha + 40) : Math.round(alpha * 0.8f)));
                    canvas.drawCircle(cx, cy, rad, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(LumioseUi.dp(getContext(), selected ? 2.5f : 1.6f));
                    paint.setColor(withAlpha(active ? LumioseUi.GOLD : strokeCol, alpha));
                    canvas.drawCircle(cx, cy, rad, paint);
                    textPaint.setTextSize(rad * (c.label.length() > 1 ? 0.62f : 0.78f));
                    textPaint.setColor(withAlpha(active ? LumioseUi.ON_EMERALD : LumioseUi.TEXT, Math.min(255, alpha + 25)));
                    canvas.drawText(c.label, cx, cy - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
                }
            }
        }

        private void drawDirHighlight(Canvas canvas, float x, float y, float r, boolean on, int alpha) {
            if (!on) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(withAlpha(LumioseUi.EMERALD, alpha));
            canvas.drawCircle(x, y, r, paint);
        }
    }

    private static int withAlpha(int color, int a) {
        return (Math.max(0, Math.min(255, a)) << 24) | (color & 0x00FFFFFF);
    }
}
