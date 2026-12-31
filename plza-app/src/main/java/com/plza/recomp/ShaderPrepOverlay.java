package com.plza.recomp;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

public final class ShaderPrepOverlay extends FrameLayout {
    private final HexCoreView core;
    private final ProgressBar bar;
    private final TextView status;
    private boolean skipped;

    public ShaderPrepOverlay(Context c, String driverLabel, Runnable onSkip, Runnable onPauseExit) {
        super(c);
        setClickable(true);
        setBackgroundColor(LumioseUi.BG);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = LumioseUi.dp(c, 24);
        col.setPadding(pad, pad, pad, pad);

        FrameLayout art = new FrameLayout(c);
        File icon = ObbInstaller.iconFile(c);
        Bitmap bmp = icon.isFile() ? BitmapFactory.decodeFile(icon.getPath()) : null;
        int side = LumioseUi.dp(c, bmp != null ? 140 : 120);
        if (bmp != null) {
            ImageView iv = new ImageView(c);
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            float r = LumioseUi.dp(c, 20);
            iv.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r); }
            });
            iv.setClipToOutline(true);
            LayoutParams ip = new LayoutParams(side, side);
            ip.rightMargin = LumioseUi.dp(c, 34);
            ip.bottomMargin = LumioseUi.dp(c, 24);
            art.addView(iv, ip);
        }
        core = new HexCoreView(c);
        int cs = LumioseUi.dp(c, bmp != null ? 86 : 116);
        core.setBackground(LumioseUi.box(LumioseUi.SURFACE, cs / 2f, LumioseUi.EMERALD, LumioseUi.dp(c, 2)));
        art.addView(core, new LayoutParams(cs, cs, bmp != null ? Gravity.BOTTOM | Gravity.END : Gravity.CENTER));
        col.addView(art, new LinearLayout.LayoutParams(-2, -2));

        TextView title = LumioseUi.text(c, BuildConfig.GAME_NAME, 22f, LumioseUi.TEXT, true);
        title.setGravity(Gravity.CENTER);
        LumioseUi.addTop(col, title, 14);

        bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(LumioseUi.dp(c, 340), -2);
        bp.topMargin = LumioseUi.dp(c, 16);
        col.addView(bar, bp);

        status = LumioseUi.text(c, "Building shaders…", 15f, LumioseUi.EMERALD, true);
        status.setGravity(Gravity.CENTER);
        LumioseUi.addTop(col, status, 10);

        TextView drv = LumioseUi.text(c, "GPU Driver: " + driverLabel, 13f, LumioseUi.MUTED, false);
        drv.setGravity(Gravity.CENTER);
        LumioseUi.addTop(col, drv, 6);

        TextView hint = LumioseUi.text(c, "Skippable & resumable — progress saves automatically every 30s and on exit.", 12f, LumioseUi.MUTED, false);
        hint.setGravity(Gravity.CENTER);
        LumioseUi.addTop(col, hint, 10);

        addView(col, new LayoutParams(-2, -2, Gravity.CENTER));

        LinearLayout actions = new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button skipBtn = LumioseUi.primaryButton(c, "Skip", v -> {
            if (skipped) return;
            skipped = true;
            v.setAlpha(0.5f);
            status.setText("Saving shader progress, starting game…");
            onSkip.run();
        });
        Button exitBtn = LumioseUi.tonalButton(c, "Pause & Exit", v -> onPauseExit.run());
        actions.addView(skipBtn);
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(-2, -2);
        ep.setMarginStart(LumioseUi.dp(c, 10));
        actions.addView(exitBtn, ep);
        LayoutParams ap = new LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        ap.topMargin = LumioseUi.dp(c, 18);
        ap.rightMargin = LumioseUi.dp(c, 22);
        addView(actions, ap);
        LumioseUi.applySystemInsets(this, 0, 0, 0, 0);
    }

    public void setProgress(int done, int total) {
        if (skipped || total <= 0) return;
        done = Math.min(done, total);
        bar.setMax(total);
        bar.setProgress(done);
        int pct = (int) (100L * done / total);
        status.setText(String.format(Locale.US, "Building shaders · %,d of %,d · %d%%", done, total, pct));
        core.setFraction(done / (float) total);
    }

    private static final class HexCoreView extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path hex = new Path();
        private final RectF oval = new RectF();
        private float target, shown, spin;
        private ValueAnimator anim;

        HexCoreView(Context c) {
            super(c);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            fill.setStyle(Paint.Style.FILL);
        }

        void setFraction(float f) {
            target = Math.max(0f, Math.min(1f, f));
            if (anim == null) { shown = target; invalidate(); }
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (!ValueAnimator.areAnimatorsEnabled()) return;
            anim = ValueAnimator.ofFloat(0f, 360f);
            anim.setDuration(4200);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setInterpolator(new LinearInterpolator());
            anim.addUpdateListener(v -> {
                spin = (float) v.getAnimatedValue();
                shown += (target - shown) * 0.14f;
                invalidate();
            });
            anim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (anim != null) { anim.cancel(); anim = null; }
            super.onDetachedFromWindow();
        }

        private void buildHex(float cx, float cy, float r) {
            hex.reset();
            for (int i = 0; i < 6; i++) {
                double a = Math.toRadians(-90 + i * 60);
                float x = cx + (float) Math.cos(a) * r;
                float y = cy + (float) Math.sin(a) * r;
                if (i == 0) hex.moveTo(x, y); else hex.lineTo(x, y);
            }
            hex.close();
        }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float rad = Math.min(getWidth(), getHeight()) * 0.42f;
            float sw = Math.max(2f, rad * 0.11f);
            oval.set(cx - rad, cy - rad, cx + rad, cy + rad);
            stroke.setStrokeWidth(sw);
            stroke.setColor(LumioseUi.STROKE);
            c.drawArc(oval, 0, 360, false, stroke);
            stroke.setColor(LumioseUi.EMERALD);
            c.drawArc(oval, -90, Math.max(8f, 360f * shown), false, stroke);
            stroke.setColor(0xAAF4C64E);
            stroke.setStrokeWidth(Math.max(1.5f, sw * 0.55f));
            c.drawArc(oval, spin - 90f, 36f, false, stroke);
            float hr = rad * 0.62f;
            buildHex(cx, cy, hr);
            fill.setColor(LumioseUi.SURFACE);
            c.drawPath(hex, fill);
            stroke.setColor(LumioseUi.EMERALD);
            stroke.setStrokeWidth(Math.max(1.5f, rad * 0.055f));
            c.drawPath(hex, stroke);
            buildHex(cx, cy, hr * (0.28f + 0.56f * shown));
            fill.setColor(0xCC2EE6A6);
            c.drawPath(hex, fill);
        }
    }
}
