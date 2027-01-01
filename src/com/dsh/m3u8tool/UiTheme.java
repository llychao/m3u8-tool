package com.dsh.m3u8tool;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.EditText;

/** Shared midnight palette, echoing the launcher icon. No application state lives here. */
final class UiTheme {
    static final int BG = 0xFF090E23;
    static final int CARD = 0xFF131D37;
    static final int INPUT = 0xFF0C142B;
    static final int BUTTON = 0xFF202E50;
    static final int BORDER = 0xFF304163;
    static final int ACCENT = 0xFF5573ED;
    static final int GOLD = 0xFFF5D38A;
    static final int CYAN = 0xFF7CD9EE;
    static final int TEXT = 0xFFF0F5FF;
    static final int SUB = 0xFFADBBD6;
    static final int DIM = 0xFF8D9DBD;
    static final int DANGER = 0xFFFFA6B4;

    static int dp(Context c, float value) {
        return (int) (value * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    // Fixed-size controls must still fit scaled text plus breathing room.
    static int controlHeight(Context c, float preferredDp, float textSp) {
        Paint paint = new Paint();
        paint.setTextSize(textSp * c.getResources().getDisplayMetrics().scaledDensity);
        Paint.FontMetricsInt fm = paint.getFontMetricsInt();
        return Math.max(dp(c, preferredDp), fm.bottom - fm.top + dp(c, 8));
    }

    static GradientDrawable surface(Context c, int fill, float radius, int stroke) {
        GradientDrawable g;
        if (fill == CARD) {
            g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xFF192742, CARD, 0xFF181B3A});
        } else if (fill == ACCENT) {
            g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xFF287EAD, 0xFF4167D6, 0xFF6551CD});
        } else {
            g = new GradientDrawable();
            g.setColor(fill);
        }
        g.setCornerRadius(dp(c, radius));
        if (stroke != 0) g.setStroke(dp(c, 1), stroke);
        return g;
    }

    static Drawable button(Context c, int fill) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, surface(c, fill, 10, CYAN));
        states.addState(new int[]{}, surface(c, fill, 10, fill == ACCENT ? 0xFF6F9DE5 : BORDER));
        return new RippleDrawable(ColorStateList.valueOf(0x337CD9EE), states, null);
    }

    /** Translucent matte glass without blurring text or requiring an API-31 backdrop effect. */
    static Drawable glassButton(Context c) {
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x337C9BCD, 0x146F8EC0, 0x244D508B});
        glass.setCornerRadius(dp(c, 12));
        glass.setStroke(dp(c, 1), 0x80B5C3DC);
        return new RippleDrawable(ColorStateList.valueOf(0x40F5D38A), glass, null);
    }

    static void input(EditText e) {
        e.setTextColor(TEXT);
        e.setHintTextColor(DIM);
        e.setBackgroundTintList(null);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, surface(e.getContext(), INPUT, 12, CYAN));
        states.addState(new int[]{}, surface(e.getContext(), INPUT, 12, BORDER));
        e.setBackground(states);
        int p = dp(e.getContext(), 12);
        e.setPadding(p, dp(e.getContext(), 4), p, dp(e.getContext(), 4));
    }
}
