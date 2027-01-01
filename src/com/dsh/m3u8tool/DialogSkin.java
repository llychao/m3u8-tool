package com.dsh.m3u8tool;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** Shared transparent dialog surface. The actual controls remain inside the centered panel. */
final class DialogSkin {
    static final int FILE=0,FOLDER=1,MERGE=2,QUEUE=3,LINK=4,PLAY=5;
    private static int dp(Context c,float n){return UiTheme.dp(c,n);}
    static TextView text(Context c,String value,float sp,int color,boolean bold){
        TextView v=new TextView(c);
        v.setText(value);v.setTextSize(sp);v.setTextColor(color);v.setIncludeFontPadding(false);
        v.setTypeface(Typeface.create("sans-serif",bold?Typeface.BOLD:Typeface.NORMAL));
        return v;
    }

    /** Lightly tinted glass cards, with no opaque dialog shell. */
    static Drawable glass(Context c,boolean active){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                active?new int[]{0xE0203754,0xC8192348}:new int[]{0xD51C2943,0xBA111C32});
        g.setCornerRadius(dp(c,15));
        g.setStroke(dp(c,1),active?0xA878BFE8:0x624E6A93);
        return g;
    }
    static Drawable action(Context c,boolean active,boolean danger){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                active?new int[]{0xE03579B8,0xE0534BCD}
                :danger?new int[]{0x522F263F,0x352A2036}:new int[]{0x752B3A58,0x60212D47});
        g.setCornerRadius(dp(c,10));
        g.setStroke(dp(c,1),active?0xCC7CA8F4:danger?0x506D4862:0x70435B81);
        return new RippleDrawable(ColorStateList.valueOf(0x337CD9EE),g,null);
    }

    static Dialog create(Activity a){
        Dialog d=new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        return d;
    }

    /** Keep the caller's exact panel bounds; taps outside dismiss, inside gestures do not. */
    static void show(Activity a,final Dialog d,View panel,int width,int height){
        FrameLayout overlay=new FrameLayout(a);
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        panel.setBackgroundColor(Color.TRANSPARENT);
        panel.setClickable(true);
        overlay.addView(panel,new FrameLayout.LayoutParams(width,height,Gravity.CENTER));
        d.setContentView(overlay);
        d.setCancelable(true);
        d.setCanceledOnTouchOutside(true);
        d.show();
        Window w=d.getWindow();
        if(w!=null){
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(.85f);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    static LinearLayout panel(Activity a){
        LinearLayout p=new LinearLayout(a);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(a,14),dp(a,12),dp(a,14),dp(a,12));
        return p;
    }

    static final class Header {
        final LinearLayout row;
        final TextView subtitle;
        Header(LinearLayout row,TextView subtitle){this.row=row;this.subtitle=subtitle;}
    }
    static Header header(Activity a,final Dialog dialog,String title,String subtitle){
        LinearLayout row=new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout heading=new LinearLayout(a);
        heading.setOrientation(LinearLayout.VERTICAL);
        TextView label=text(a,title,19,UiTheme.TEXT,true);
        label.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(label,new LinearLayout.LayoutParams(-1,-2));
        if(Build.VERSION.SDK_INT>=28)label.setAccessibilityHeading(true);
        TextView sub=text(a,subtitle==null?"":subtitle,11,UiTheme.SUB,false);
        sub.setPadding(0,dp(a,4),0,0);
        sub.setVisibility(subtitle==null||subtitle.isEmpty()?View.GONE:View.VISIBLE);
        heading.addView(sub,new LinearLayout.LayoutParams(-1,-2));
        View mark=new View(a);mark.setBackground(UiTheme.surface(a,UiTheme.CYAN,2,0));
        LinearLayout.LayoutParams mlp=new LinearLayout.LayoutParams(dp(a,3),dp(a,24));
        mlp.rightMargin=dp(a,10);row.addView(mark,mlp);
        row.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        TextView close=text(a,"关闭  ×",12,UiTheme.SUB,true);
        close.setGravity(Gravity.CENTER);
        close.setBackground(action(a,false,false));
        close.setPadding(dp(a,10),dp(a,7),dp(a,10),dp(a,7));
        close.setMinHeight(dp(a,32));
        close.setContentDescription("关闭弹窗");
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-2,-2);cp.leftMargin=dp(a,8);
        row.addView(close,cp);
        return new Header(row,sub);
    }

    static void addTitle(Activity a,Dialog d,LinearLayout p,String title,String subtitle){
        p.addView(header(a,d,title,subtitle).row,new LinearLayout.LayoutParams(-1,-2));
    }

    static Dialog choices(final Activity a,String title,String subtitle,String[] names,
                          String[] descriptions,int[] icons,final DialogInterface.OnClickListener selected){
        final Dialog d=create(a);
        LinearLayout p=panel(a);
        addTitle(a,d,p,title,subtitle);
        final int maxHeight=Math.round(a.getResources().getDisplayMetrics().heightPixels*.60f);
        ScrollView scroll=new ScrollView(a){
            @Override protected void onMeasure(int ws,int hs){
                int max=View.MeasureSpec.getMode(hs)==View.MeasureSpec.UNSPECIFIED?maxHeight:
                        Math.min(View.MeasureSpec.getSize(hs),maxHeight);
                super.onMeasure(ws,View.MeasureSpec.makeMeasureSpec(max,View.MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout list=new LinearLayout(a);list.setOrientation(LinearLayout.VERTICAL);
        for(int i=0;i<names.length;i++){
            final int choice=i;
            int icon=icons!=null&&i<icons.length?icons[i]:FILE;
            String detail=descriptions!=null&&i<descriptions.length?descriptions[i]:"";
            View row=choiceRow(a,names[i],detail,icon,i==0&&descriptions!=null);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss();selected.onClick(d,choice); }
            });
            row.setFocusable(true);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
            if(i>0)lp.topMargin=dp(a,7);list.addView(row,lp);
        }
        scroll.addView(list,new ScrollView.LayoutParams(-1,-2));
        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(-1,-2);
        slp.topMargin=dp(a,12);p.addView(scroll,slp);
        int width=Math.min(dp(a,460),Math.round(a.getResources().getDisplayMetrics().widthPixels*.92f));
        show(a,d,p,width,ViewGroup.LayoutParams.WRAP_CONTENT);
        return d;
    }

    private static View choiceRow(Context c,String name,String description,int icon,boolean featured){
        LinearLayout row=new LinearLayout(c);row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c,12),dp(c,10),dp(c,12),dp(c,10));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x337CD9EE),glass(c,featured),null));
        LinearLayout skull=new LinearLayout(c);
        skull.setGravity(Gravity.CENTER);
        skull.setBackground(UiTheme.surface(c,0x70435C8C,11,0x555C80B4));
        skull.addView(new ChoiceIcon(c,icon),new LinearLayout.LayoutParams(dp(c,23),dp(c,23)));
        row.addView(skull,new LinearLayout.LayoutParams(dp(c,39),dp(c,39)));
        LinearLayout lines=new LinearLayout(c);lines.setOrientation(LinearLayout.VERTICAL);
        TextView title=text(c,name,14,UiTheme.TEXT,true);
        title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
        lines.addView(title,new LinearLayout.LayoutParams(-1,-2));
        if(description!=null&&!description.isEmpty()){
            TextView desc=text(c,description,11.5f,UiTheme.SUB,false);
            desc.setPadding(0,dp(c,4),0,0);lines.addView(desc,new LinearLayout.LayoutParams(-1,-2));
        }
        LinearLayout.LayoutParams tlp=new LinearLayout.LayoutParams(0,-2,1);tlp.leftMargin=dp(c,11);
        row.addView(lines,tlp);
        TextView chevron=text(c,"›",21,UiTheme.CYAN,false);
        chevron.setPadding(dp(c,8),0,0,0);row.addView(chevron);
        return row;
    }

    private static final class ChoiceIcon extends View {
        private final int kind;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        ChoiceIcon(Context c,int kind){super(c);this.kind=kind;}
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);
            canvas.save();canvas.scale(getWidth()/24f,getHeight()/24f);
            p.setColor(UiTheme.CYAN);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.6f);
            p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            Path path=new Path();
            if(kind==FOLDER){
                path.moveTo(3,6);path.lineTo(9,6);path.lineTo(11,8);path.lineTo(21,8);
                path.lineTo(21,19);path.lineTo(3,19);path.close();canvas.drawPath(path,p);
            }else if(kind==MERGE||kind==QUEUE){
                canvas.drawRoundRect(4,4,20,20,3,3,p);
                canvas.drawLine(7,8,17,8,p);canvas.drawLine(7,12,17,12,p);canvas.drawLine(7,16,12,16,p);
            }else if(kind==LINK){
                canvas.drawRoundRect(3,8,14,16,4,4,p);canvas.drawRoundRect(10,8,21,16,4,4,p);
                canvas.drawLine(8,12,16,12,p);
            }else{
                canvas.drawRoundRect(3,5,21,19,3,3,p);
                path.moveTo(10,9);path.lineTo(15,12);path.lineTo(10,15);path.close();canvas.drawPath(path,p);
            }
            canvas.restore();
        }
    }
}
