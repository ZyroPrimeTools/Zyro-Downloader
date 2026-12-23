package com.zyro.downloader;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Liquid Luxury design system: emerald on midnight / premium white. */
public final class Ui {
    public final boolean dark;
    public final int bg, surface, surface2, text, muted, accent, accentDeep, onAccent, border, danger;

    public Ui(boolean dark) {
        this.dark = dark;
        if (dark) {
            bg = Color.parseColor("#07110D");
            surface = Color.parseColor("#10201A");
            surface2 = Color.parseColor("#16281F");
            text = Color.parseColor("#F2F7F4");
            muted = Color.parseColor("#9DB4A9");
            accent = Color.parseColor("#10B981");
            accentDeep = Color.parseColor("#047857");
            onAccent = Color.parseColor("#04120C");
            border = Color.parseColor("#1E3A2E");
            danger = Color.parseColor("#F87171");
        } else {
            bg = Color.parseColor("#F7FAF8");
            surface = Color.parseColor("#FFFFFF");
            surface2 = Color.parseColor("#EDF5F0");
            text = Color.parseColor("#122019");
            muted = Color.parseColor("#5C7267");
            accent = Color.parseColor("#059669");
            accentDeep = Color.parseColor("#047857");
            onAccent = Color.parseColor("#FFFFFF");
            border = Color.parseColor("#D9E8DF");
            danger = Color.parseColor("#DC2626");
        }
    }

    public static int dp(Context c, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
            c.getResources().getDisplayMetrics());
    }

    public GradientDrawable rounded(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, (int) radiusDp));
        return g;
    }

    public GradientDrawable cardBg(Context c) {
        GradientDrawable g = new GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            new int[]{surface2, surface});
        g.setCornerRadius(dp(c, 24));
        g.setStroke(dp(c, 1), border);
        return g;
    }

    public GradientDrawable accentBg(Context c) {
        GradientDrawable g = new GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{accent, accentDeep});
        g.setCornerRadius(dp(c, 20));
        return g;
    }

    public TextView text(Context c, String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    public Button primaryButton(Context c, String label) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setTextColor(onAccent);
        b.setBackground(accentBg(c));
        b.setPadding(dp(c, 20), dp(c, 12), dp(c, 20), dp(c, 12));
        b.setStateListAnimator(null);
        return b;
    }

    public Button ghostButton(Context c, String label) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(accent);
        GradientDrawable g = rounded(surface2, 16, c);
        g.setStroke(dp(c, 1), border);
        b.setBackground(g);
        b.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        b.setStateListAnimator(null);
        return b;
    }

    public Button smallButton(Context c, String label, boolean dangerBtn) {
        Button b = ghostButton(c, label);
        b.setTextSize(13);
        if (dangerBtn) b.setTextColor(danger);
        b.setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4));
        b.setMinHeight(dp(c, 36));
        b.setMinimumHeight(dp(c, 36));
        return b;
    }

    public LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(cardBg(c));
        l.setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(c, 14));
        l.setLayoutParams(lp);
        return l;
    }

    public LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public View spacer(Context c, int heightDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, heightDp)));
        return v;
    }

    public void pressEffect(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start();
            } else if (ev.getAction() == android.view.MotionEvent.ACTION_UP
                    || ev.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
            }
            return false;
        });
    }

    public LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }
}
