package com.dsh.m3u8tool;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.EditText;
import android.widget.TextView;

/** Shared restrained midnight theme. Geometry and application state live in their owners. */
final class UiTheme {
    static final int BG = 0xFF0B111C;
    static final int BG_END = 0xFF111827;
    static final int CARD_TOP = 0xFF192635;
    static final int CARD = 0xFF14202E;
    static final int CARD_BOTTOM = 0xFF141C2B;
    static final int INPUT = 0xFF0F1925;
    static final int BUTTON = 0xFF233244;
    static final int BUTTON_BOTTOM = 0xFF1C293B;
    static final int BORDER = 0xFF35465B;
    static final int ACCENT_START = 0xFF285C78;
    static final int ACCENT = 0xFF465DAE;
    static final int ACCENT_END = 0xFF5C4E99;
    static final int ACCENT_BORDER = 0xFF698BC7;
    static final int CYAN = 0xFF8CDBEC;
    static final int TEXT = 0xFFF1F5FC;
    static final int SUB = 0xFFB4C0D3;
    static final int DIM = 0xFF96A6BA;
    static final int DANGER = 0xFFFFA4B5;
    static final int DANGER_SURFACE = 0xFF372634;
    static final int DANGER_BORDER = 0xFF6D4358;
    static final int SUCCESS = 0xFF76DDB0;
    static final int RIPPLE = 0x338CDBEC;
    static final int TRACK = 0x7796A6BA;
    static final float DIALOG_DIM = .75f;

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

    private static int alpha(int color,int opacity){
        return (color&0x00FFFFFF)|(opacity<<24);
    }

    static Drawable background(){
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{BG,BG,BG_END});
    }

    private static GradientDrawable gradient(Context c,int[] colors,float radius,int stroke){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,colors);
        g.setCornerRadius(dp(c,radius));
        if(stroke!=0)g.setStroke(dp(c,1),stroke);
        return g;
    }

    /** The same surface is used on the home screen and within transparent overlays. */
    static GradientDrawable card(Context c,float radius,boolean glass,boolean featured){
        int top=featured?BUTTON:CARD_TOP;
        int middle=featured?CARD_TOP:CARD;
        int bottom=CARD_BOTTOM;
        if(glass)return gradient(c,new int[]{alpha(top,225),alpha(middle,215),alpha(bottom,210)},
                radius,alpha(featured?ACCENT_BORDER:BORDER,featured?205:180));
        return gradient(c,new int[]{top,middle,bottom},radius,featured?ACCENT_BORDER:BORDER);
    }

    static GradientDrawable surface(Context c, int fill, float radius, int stroke) {
        if(fill==CARD)return card(c,radius,false,false);
        if(fill==ACCENT)return gradient(c,new int[]{ACCENT_START,ACCENT,ACCENT_END},radius,stroke);
        if(fill==BUTTON)return gradient(c,new int[]{BUTTON,BUTTON_BOTTOM},radius,stroke);
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radius));
        if (stroke != 0) g.setStroke(dp(c, 1), stroke);
        return g;
    }

    private static GradientDrawable control(Context c,int fill,boolean glass,boolean focus){
        int border=focus?CYAN:fill==ACCENT?ACCENT_BORDER:fill==DANGER_SURFACE?DANGER_BORDER:BORDER;
        int opacity=glass?224:255;
        if(fill==ACCENT){
            return gradient(c,new int[]{alpha(ACCENT_START,opacity),alpha(ACCENT,opacity),
                    alpha(ACCENT_END,opacity)},10,alpha(border,glass?210:255));
        }
        if(fill==DANGER_SURFACE){
            return gradient(c,new int[]{alpha(DANGER_SURFACE,glass?150:255),alpha(CARD_BOTTOM,opacity)},
                    10,alpha(border,glass?190:255));
        }
        if(fill==BUTTON){
            return gradient(c,new int[]{alpha(BUTTON,opacity),alpha(BUTTON_BOTTOM,opacity)},10,
                    alpha(border,glass?170:255));
        }
        return surface(c,glass?alpha(fill,opacity):fill,10,border);
    }

    static Drawable button(Context c, int fill) {
        return action(c,fill,false);
    }

    /** Shared focus, ripple and selected state; only the opacity differs in overlays. */
    static Drawable action(Context c,int fill,boolean glass){
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused},control(c,fill,glass,true));
        states.addState(new int[]{},control(c,fill,glass,false));
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE), states, null);
    }

    static Drawable iconTile(Context c){
        return gradient(c,new int[]{alpha(BUTTON,205),alpha(CARD,195)},11,alpha(ACCENT_BORDER,133));
    }

    /** Vertical accent for section titles with no added row/padding or height. */
    static void sectionTitle(TextView text,float heightDp){
        Context c=text.getContext();
        GradientDrawable mark=surface(c,CYAN,2,0);
        mark.setBounds(0,0,dp(c,3),dp(c,heightDp));
        text.setCompoundDrawablesRelative(mark,null,null,null);
        text.setCompoundDrawablePadding(dp(c,8));
    }

    static Drawable playerBar(boolean bottom){
        return new GradientDrawable(bottom?GradientDrawable.Orientation.BOTTOM_TOP:GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{alpha(BG,218),alpha(CARD,177)});
    }

    static GradientDrawable hud(Context c,float radius){
        return gradient(c,new int[]{alpha(CARD_TOP,234),alpha(CARD_BOTTOM,225)},radius,alpha(BORDER,204));
    }

    static Drawable playCircle(Context c){
        GradientDrawable shape=new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(alpha(BUTTON,211));
        shape.setStroke(dp(c,1),alpha(CYAN,115));
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE),shape,null);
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
