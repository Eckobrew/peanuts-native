package dev.peanuts.ui;

import dev.peanuts.app.PeanutBackgroundView;
import dev.peanuts.app.R;

import android.animation.ValueAnimator;
import android.app.Activity;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/**
 * The screen over the game while its shaders are prepared before it starts (GameActivity.prewarmTick: the startup prewarm's pipelines, then the shader
 * parts of the game's programs, vka_pso.c pp_prepare; minutes for a large game, once per GPU driver). The home screen's drifting background, the game's
 * cover with a peanut that cracks open as the count goes up, the game's name, the app's progress strip with the count, and a line saying it happens once.
 */
public final class PrepareCover extends FrameLayout {
    private interface ProgressEmblem { void open(float p); }

    private final ProgressEmblem emblem;
    private final ProgressBar bar;
    private final TextView count;
    private final PeanutBackgroundView back;
    private final boolean lumiose;

    private boolean skipped, closed;

    /** driver: the GPU driver's name as the settings show it, null for the system's; playAnyway: the step stops and the game starts; close: the game is left */
    public PrepareCover(Activity a, String titleId, String name, String driver, Runnable playAnyway, Runnable close) {
        super(a);
        lumiose = Themes.LUMIOSE.equals(Themes.current(a));
        setClickable(true);   // nothing under it takes a touch
        setBackgroundColor(PUi.col(a, R.color.pn_bg));
        back = new PeanutBackgroundView(a);
        addView(back, new LayoutParams(-1, -1));
        back.setRunning(true);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = PUi.dp(a, 24);
        col.setPadding(pad, pad, pad, pad);

        // The cover, the emblem over its lower right corner (alone and larger when the game has no cover yet)
        Bitmap icon = cover(a, titleId);
        int side = PUi.dp(a, 176), nut = PUi.dp(a, icon != null ? 104 : 140), out = PUi.dp(a, 44);
        FrameLayout art = new FrameLayout(a);
        if (icon != null) {
            ImageView img = new ImageView(a);
            img.setImageBitmap(icon);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            final float r = PUi.dp(a, 18);
            img.setOutlineProvider(new ViewOutlineProvider() { @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r); } });
            img.setClipToOutline(true);
            img.setElevation(PUi.dp(a, 6));
            LayoutParams ip = new LayoutParams(side, side);
            ip.rightMargin = out; ip.bottomMargin = out * 2 / 3;
            art.addView(img, ip);
        }
        View emblemView;
        if (lumiose) {
            LumioseCore core = new LumioseCore(a);
            emblem = core;
            emblemView = core;
            emblemView.setBackground(PUi.round(PUi.col(a, R.color.pn_card), nut / 2f, PUi.col(a, R.color.pn_primary), PUi.dp(a, 2.5f)));
        } else {
            Peanut p = new Peanut(a);
            emblem = p;
            emblemView = p;
            // on a round card of its own, so it reads on any cover
            emblemView.setBackground(PUi.round(PUi.col(a, R.color.pn_card), nut / 2f, PUi.col(a, R.color.pn_primary_deep), PUi.dp(a, 3)));
        }
        emblemView.setElevation(PUi.dp(a, 10));
        art.addView(emblemView, new LayoutParams(nut, nut, icon != null ? Gravity.BOTTOM | Gravity.END : Gravity.CENTER));
        col.addView(art, new LinearLayout.LayoutParams(-2, -2));

        if (name != null && !name.isEmpty() && !"null".equals(name)) {
            TextView title = PUi.text(a, name, 22, R.color.pn_text, 700);
            title.setGravity(Gravity.CENTER);
            title.setMaxLines(2);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(PUi.dp(a, 420), -2);
            tp.topMargin = PUi.dp(a, 18);
            col.addView(title, tp);
        }
        bar = Strip.of(a, PUi.col(a, R.color.pn_card_stroke), false);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(PUi.dp(a, 340), -2);
        bp.topMargin = PUi.dp(a, 16);
        col.addView(bar, bp);
        count = PUi.text(a, lumiose ? "Building shaders" : "Preparing shaders", 15, R.color.pn_text, 500);
        count.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.topMargin = PUi.dp(a, 10);
        col.addView(count, cp);
        TextView drv = PUi.text(a, driver == null ? "For the system's graphics driver" : "For the graphics driver " + driver, 14, R.color.pn_text_2, 500);
        drv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(-2, -2);
        dp.topMargin = PUi.dp(a, 6);
        col.addView(drv, dp);
        TextView once = PUi.small(a, lumiose
                ? "Skippable and resumable — progress saves automatically every 30s and on exit. Runs once per GPU driver."
                : "This happens once for each graphics driver. After that the game starts right away.");
        once.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(-2, -2);
        op.topMargin = PUi.dp(a, 14);
        col.addView(once, op);

        addView(col, new LayoutParams(-2, -2, Gravity.CENTER));

        // Top right, as Home's header: Skip / Play anyway (what is prepared so far is kept, the rest at the next start) and Pause & Close / Close
        LinearLayout actions = new LinearLayout(a);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        final View[] play = new View[1];
        play[0] = Library.headerAction(a, R.drawable.ic_play,
                lumiose ? "Skip" : "Play anyway",
                lumiose ? "Skip: start the game now and resume building remaining shaders next time"
                        : "Play anyway: start the game now and prepare the rest next time",
                null, v -> {
            if (skipped) return;
            skipped = true;
            play[0].setAlpha(0.4f);
            count.setText(lumiose ? "Saving shader progress, then starting the game…"
                    : "Finishing the shader in progress, then the game starts");   // (a large one can take most of a minute)
            playAnyway.run();
        });
        actions.addView(play[0], PUi.wrap());
        View shut = Library.headerAction(a, R.drawable.ic_close,
                lumiose ? "Pause & Close" : "Close",
                lumiose ? "Pause & Close: save shader progress so far and resume next launch"
                        : "Close: leave the game. Shaders prepared up to the last half minute are kept",
                null, v -> { if (closed) return; closed = true; close.run(); });
        LinearLayout.LayoutParams sp = PUi.wrap();
        sp.leftMargin = PUi.dp(a, 14);
        actions.addView(shut, sp);
        LayoutParams ap = new LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        ap.topMargin = PUi.dp(a, 16); ap.rightMargin = PUi.dp(a, 20);
        addView(actions, ap);
    }

    /** done of total, from the host (Native.prewarmProgress) */
    public void set(int done, int total) {
        if (total <= 0 || skipped) return;
        if (done > total) done = total;
        bar.setMax(total);
        bar.setProgress(done);
        count.setText(PUi.joined(lumiose ? "Building shaders" : "Preparing shaders", String.format(Locale.US, "%,d of %,d", done, total), (int) (100L * done / total) + "%"));
        emblem.open(done / (float) total);
    }

    @Override protected void onDetachedFromWindow() { back.setRunning(false); super.onDetachedFromWindow(); }

    private static Bitmap cover(Context c, String titleId) {
        if (titleId == null || titleId.isEmpty() || "null".equals(titleId)) return null;
        File f = new File(c.getFilesDir(), "icons/" + titleId + ".png");
        if (!f.isFile()) return null;
        // about twice the 176 dp it is shown at: a full-size icon is not decoded whole
        int target = Math.round(352 * c.getResources().getDisplayMetrics().density);
        BitmapFactory.Options b = new BitmapFactory.Options(); b.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), b);
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = 1;
        while (o.inSampleSize < 16 && b.outWidth / (o.inSampleSize * 2) >= target && b.outHeight / (o.inSampleSize * 2) >= target) o.inSampleSize *= 2;
        return BitmapFactory.decodeFile(f.getPath(), o);
    }

    /**
     * The app's peanut (PeanutArt: the shell of res/drawable/ic_peanut.xml of the peanuts source set, 108 units across) split along its seam: a crack runs down it
     * over the first two fifths of the progress, then the halves swing apart about the foot and show the two kernels. It rocks a little all the while, so the
     * screen is seen to be alive between two counts (still when the system's animations are off).
     */
    private static final class LumioseCore extends View implements ProgressEmblem {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path hex = new Path(), diamond = new Path();
        private final RectF oval = new RectF();
        private float open, shown, spin;
        private ValueAnimator anim;

        LumioseCore(Context c) {
            super(c);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
        }

        @Override public void open(float p) {
            open = Math.max(0f, Math.min(1f, p));
            if (anim == null) { shown = open; invalidate(); }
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
                shown += (open - shown) * 0.14f;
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
                if (i == 0) hex.moveTo(x, y);
                else hex.lineTo(x, y);
            }
            hex.close();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float rad = Math.min(w, h) * 0.42f;
            float sw = Math.max(2f, rad * 0.11f);

            // Outer track ring
            stroke.setStrokeWidth(sw);
            stroke.setColor(0xFF1F4258);
            oval.set(cx - rad, cy - rad, cx + rad, cy + rad);
            c.drawArc(oval, 0, 360, false, stroke);

            // Progress arc + rotating scanner tick
            stroke.setColor(0xFF2EE6A6);
            c.drawArc(oval, -90, Math.max(6f, 360f * shown), false, stroke);
            stroke.setColor(0xAAF4C64E);
            stroke.setStrokeWidth(Math.max(1.5f, sw * 0.55f));
            c.drawArc(oval, spin - 90f, 34f, false, stroke);

            // Inner hexagonal Lumiose prism frame
            float hr = rad * 0.64f;
            buildHex(cx, cy, hr);
            fill.setColor(0xFF0E1C2A);
            c.drawPath(hex, fill);
            stroke.setStrokeWidth(Math.max(1.5f, rad * 0.055f));
            stroke.setColor(0xFF2EE6A6);
            c.drawPath(hex, stroke);

            // Scaling emerald core fill reflecting shader progress
            float cr = hr * (0.28f + 0.56f * shown);
            buildHex(cx, cy, cr);
            fill.setColor(0xCC2EE6A6);
            c.drawPath(hex, fill);

            // Subtle Prism Gold vertical calibration diamonds
            float dr = Math.max(2f, rad * 0.075f);
            fill.setColor(0xFFF4C64E);
            for (int sign : new int[] {-1, 1}) {
                float dy = cy + sign * hr * 0.72f;
                diamond.reset();
                diamond.moveTo(cx, dy - dr);
                diamond.lineTo(cx + dr * 0.75f, dy);
                diamond.lineTo(cx, dy + dr);
                diamond.lineTo(cx - dr * 0.75f, dy);
                diamond.close();
                c.drawPath(diamond, fill);
            }
        }
    }

    private static final class Peanut extends View implements ProgressEmblem {
        private final PeanutArt art = new PeanutArt();
        private float open, shown;   // the progress asked for, and the one drawn (eased towards it)
        private float rock;
        private ValueAnimator anim;

        Peanut(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);   // clipPath of the halves, on every device
        }

        @Override public void open(float p) { open = Math.max(0f, Math.min(1f, p)); if (anim == null) { shown = open; invalidate(); } }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (!ValueAnimator.areAnimatorsEnabled()) return;
            anim = ValueAnimator.ofFloat(0f, (float) (2 * Math.PI));
            anim.setDuration(1600); anim.setRepeatCount(ValueAnimator.INFINITE); anim.setInterpolator(new LinearInterpolator());
            anim.addUpdateListener(v -> { rock = (float) v.getAnimatedValue(); shown += (open - shown) * 0.12f; invalidate(); });
            anim.start();
        }
        @Override protected void onDetachedFromWindow() { if (anim != null) { anim.cancel(); anim = null; } super.onDetachedFromWindow(); }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()) / 108f * 1.16f;   // (the shell is 70 of the 108 units high: most of its round card)
            c.save();
            c.translate(getWidth() / 2f - 54 * s, getHeight() / 2f - 55 * s);
            c.scale(s, s);
            // a knock every turn of the clock: two quick rocks, then still
            float k = (float) (Math.sin(rock * 3) * Math.max(0, Math.sin(rock)) * 3.5);
            c.rotate(k, 54, 90);
            float crackT = Math.min(1f, shown / 0.4f), swing = Math.max(0f, (shown - 0.4f) / 0.6f);
            float deg = 30f * swing * swing * (3 - 2 * swing);   // eased
            art.draw(c, crackT, swing, deg, 255);
            c.restore();
        }
    }
}
