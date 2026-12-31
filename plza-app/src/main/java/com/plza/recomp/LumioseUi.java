package com.plza.recomp;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

public final class LumioseUi {
    public static final int BG = 0xFF071018;
    public static final int SURFACE = 0xFF0E1C2A;
    public static final int CARD = 0xFF122334;
    public static final int STROKE = 0xFF1F4258;
    public static final int EMERALD = 0xFF2EE6A6;
    public static final int ON_EMERALD = 0xFF04241A;
    public static final int GOLD = 0xFFF4C64E;
    public static final int TEXT = 0xFFEEF7FA;
    public static final int MUTED = 0xFF90B4C7;
    public static final int DANGER = 0xFFFF6B6B;
    public static final int DANGER_BG = 0xFF2E1418;

    private LumioseUi() {}

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable box(int fill, float radiusPx, int strokeColor, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0) d.setStroke(strokePx, strokeColor);
        return d;
    }

    public static RippleDrawable ripple(Context c, int fill, float radiusDp, int strokeColor, float strokeDp) {
        GradientDrawable content = box(fill, dp(c, radiusDp), strokeColor, dp(c, strokeDp));
        GradientDrawable mask = box(0xFFFFFFFF, dp(c, radiusDp), 0, 0);
        return new RippleDrawable(ColorStateList.valueOf(0x332EE6A6), content, mask);
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        l.setBackground(box(SURFACE, dp(c, 18), STROKE, dp(c, 1)));
        return l;
    }

    public static TextView sectionTitle(Context c, String title) {
        TextView t = text(c, title.toUpperCase(java.util.Locale.ROOT), 12f, GOLD, true);
        t.setLetterSpacing(0.08f);
        t.setPadding(dp(c, 4), 0, 0, dp(c, 8));
        return t;
    }

    public static Button primaryButton(Context c, String label, View.OnClickListener click) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15.5f);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(ON_EMERALD);
        b.setBackground(ripple(c, EMERALD, 14, 0, 0));
        b.setMinimumHeight(dp(c, 48));
        b.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        b.setStateListAnimator(null);
        b.setOnClickListener(click);
        return b;
    }

    public static Button tonalButton(Context c, String label, View.OnClickListener click) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(TEXT);
        b.setBackground(ripple(c, CARD, 12, STROKE, 1));
        b.setMinimumHeight(dp(c, 42));
        b.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        b.setStateListAnimator(null);
        b.setOnClickListener(click);
        return b;
    }

    public static Button dangerButton(Context c, String label, View.OnClickListener click) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(DANGER);
        b.setBackground(ripple(c, DANGER_BG, 12, 0xFF6A2930, 1));
        b.setMinimumHeight(dp(c, 42));
        b.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        b.setStateListAnimator(null);
        b.setOnClickListener(click);
        return b;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(0x551F4258);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1)));
        lp.topMargin = dp(c, 6);
        lp.bottomMargin = dp(c, 6);
        v.setLayoutParams(lp);
        return v;
    }

    public static View valueRow(Context c, String title, String value, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 8), dp(c, 10), dp(c, 8), dp(c, 10));
        row.setBackground(ripple(c, 0x00000000, 10, 0, 0));
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(c, title, 15f, TEXT, true));
        TextView val = text(c, value, 13f, EMERALD, false);
        val.setPadding(0, dp(c, 2), 0, 0);
        col.addView(val);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView chev = text(c, "›", 20f, MUTED, false);
        chev.setPadding(dp(c, 8), 0, dp(c, 4), 0);
        row.addView(chev);
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);
        return row;
    }

    public interface BoolListener { void onChanged(boolean value); }
    public interface IntListener { void onChanged(int value); }

    public static View toggleRow(Context c, String title, String subtitle, boolean checked, BoolListener listener) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8));
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(c, title, 15f, TEXT, true));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = text(c, subtitle, 12.5f, MUTED, false);
            sub.setPadding(0, dp(c, 2), 0, 0);
            col.addView(sub);
        }
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(c);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((b, isChecked) -> listener.onChanged(isChecked));
        row.addView(sw);
        row.setClickable(true);
        row.setOnClickListener(v -> sw.toggle());
        return row;
    }

    public static View sliderRow(Context c, String title, int min, int max, int current, String suffix, IntListener listener) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 6));
        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.addView(text(c, title, 15f, TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView val = text(c, current + suffix, 13.5f, EMERALD, true);
        top.addView(val);
        col.addView(top);
        SeekBar bar = new SeekBar(c);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, current - min)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = min + progress;
                val.setText(v + suffix);
                if (fromUser) listener.onChanged(v);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        col.addView(bar);
        return col;
    }

    public static AlertDialog.Builder dialog(Context c) {
        return new AlertDialog.Builder(c, R.style.Theme_Plza_Dialog);
    }

    public static void addTop(LinearLayout parent, View child, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(parent.getContext(), topDp);
        parent.addView(child, lp);
    }

    public static void applySystemInsets(View target, int baseLeftDp, int baseTopDp, int baseRightDp, int baseBottomDp) {
        int l0 = dp(target.getContext(), baseLeftDp);
        int t0 = dp(target.getContext(), baseTopDp);
        int r0 = dp(target.getContext(), baseRightDp);
        int b0 = dp(target.getContext(), baseBottomDp);
        target.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets sys = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            v.setPadding(l0 + sys.left, t0 + sys.top, r0 + sys.right, b0 + sys.bottom);
            return insets;
        });
        target.requestApplyInsets();
    }
}
