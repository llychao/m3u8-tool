package com.dsh.m3u8tool;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Compact, opaque chooser for local playback only. */
final class DialogSkin {
    static final int FILE=0,FOLDER=1,MERGE=2,QUEUE=3,PLAY=5;
    private static int dp(Context c,float n){return UiTheme.dp(c,n);}
    private static TextView text(Context c,String value,float sp,int color,boolean bold){
        TextView v=new TextView(c);
        v.setText(value);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setTypeface(Typeface.create("sans-serif",bold?Typeface.BOLD:Typeface.NORMAL));
        return v;
    }

    static void choices(final Activity a,String title,String subtitle,String[] names,
                        int[] icons,final DialogInterface.OnClickListener selected){
        final Dialog d=new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel=new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(a,16),dp(a,8),dp(a,16),dp(a,10));
        // Opaque midnight surface: only the rounded window corners are transparent.
        panel.setBackground(UiTheme.surface(a,UiTheme.CARD,20,UiTheme.BORDER));
        LinearLayout header=new LinearLayout(a);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(a,44));
        TextView label=text(a,title,18,UiTheme.TEXT,true);
        if(Build.VERSION.SDK_INT>=28)label.setAccessibilityHeading(true);
        header.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        if(subtitle!=null&&!subtitle.isEmpty()){
            TextView detail=text(a,subtitle,12,UiTheme.SUB,false);
            detail.setPadding(dp(a,6),0,dp(a,8),0);
            header.addView(detail,new LinearLayout.LayoutParams(-2,-2));
        }
        TextView close=text(a,"×",24,UiTheme.SUB,false);
        close.setGravity(Gravity.CENTER);
        close.setMinimumHeight(dp(a,44));
        close.setContentDescription("关闭弹窗");
        close.setBackground(UiTheme.button(a,UiTheme.INPUT));
        close.setOnClickListener(new View.OnClickListener(){
            @Override public void onClick(View v){d.dismiss();}
        });
        header.addView(close,new LinearLayout.LayoutParams(dp(a,44),-2));
        panel.addView(header,new LinearLayout.LayoutParams(-1,-2));

        final int maxHeight=Math.round(a.getResources().getDisplayMetrics().heightPixels*.50f);
        ScrollView scroll=new ScrollView(a){
            @Override protected void onMeasure(int ws,int hs){
                int max=View.MeasureSpec.getMode(hs)==View.MeasureSpec.UNSPECIFIED?maxHeight:
                        Math.min(View.MeasureSpec.getSize(hs),maxHeight);
                super.onMeasure(ws,View.MeasureSpec.makeMeasureSpec(max,View.MeasureSpec.AT_MOST));
            }
        };
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout list=new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(UiTheme.surface(a,UiTheme.INPUT,12,UiTheme.BORDER));
        for(int i=0;i<names.length;i++){
            final int choice=i;
            int icon=icons!=null&&i<icons.length?icons[i]:FILE;
            if(i>0){
                View divider=new View(a);
                divider.setBackgroundColor(UiTheme.BORDER);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(a,1));
                lp.leftMargin=dp(a,40);lp.rightMargin=dp(a,10);
                list.addView(divider,lp);
            }
            LinearLayout row=new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(a,44));
            row.setPadding(dp(a,10),dp(a,5),dp(a,10),dp(a,5));
            android.util.TypedValue selectable=new android.util.TypedValue();
            if(a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground,selectable,true)
                    &&selectable.resourceId!=0)row.setBackgroundResource(selectable.resourceId);
            row.addView(new ChoiceIcon(a,icon),new LinearLayout.LayoutParams(dp(a,20),dp(a,20)));
            TextView name=text(a,names[i],15,UiTheme.TEXT,false);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameLp=new LinearLayout.LayoutParams(0,-2,1);
            nameLp.leftMargin=dp(a,10);
            row.addView(name,nameLp);
            TextView arrow=text(a,"›",19,UiTheme.DIM,false);
            arrow.setPadding(dp(a,8),0,0,0);
            row.addView(arrow,new LinearLayout.LayoutParams(-2,-2));
            row.setContentDescription(names[i]);
            row.setFocusable(true);
            row.setOnClickListener(new View.OnClickListener(){
                @Override public void onClick(View v){d.dismiss();selected.onClick(d,choice);}
            });
            list.addView(row,new LinearLayout.LayoutParams(-1,-2));
        }
        scroll.addView(list,new ScrollView.LayoutParams(-1,-2));
        LinearLayout.LayoutParams listLp=new LinearLayout.LayoutParams(-1,-2);
        listLp.topMargin=dp(a,6);
        panel.addView(scroll,listLp);
        d.setContentView(panel);
        d.setCancelable(true);
        d.setCanceledOnTouchOutside(true);
        d.show();
        Window w=d.getWindow();
        if(w!=null){
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(.68f);
            int width=Math.min(dp(a,420),Math.round(a.getResources().getDisplayMetrics().widthPixels*.90f));
            w.setLayout(width,ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private static final class ChoiceIcon extends View {
        private final int kind;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        ChoiceIcon(Context c,int kind){super(c);this.kind=kind;}
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);
            c.save();
            c.scale(getWidth()/24f,getHeight()/24f);
            p.setColor(UiTheme.CYAN);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.7f);
            p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            Path path=new Path();
            if(kind==FOLDER){
                path.moveTo(3,6);path.lineTo(9,6);path.lineTo(11,8);path.lineTo(21,8);
                path.lineTo(21,19);path.lineTo(3,19);path.close();c.drawPath(path,p);
            }else if(kind==MERGE||kind==QUEUE){
                c.drawRoundRect(4,4,20,20,3,3,p);
                c.drawLine(7,8,17,8,p);c.drawLine(7,12,17,12,p);c.drawLine(7,16,12,16,p);
            }else if(kind==FILE){
                path.moveTo(6,3);path.lineTo(14,3);path.lineTo(19,8);
                path.lineTo(19,21);path.lineTo(6,21);path.close();c.drawPath(path,p);
                c.drawLine(14,3,14,8,p);c.drawLine(14,8,19,8,p);
            }else{
                c.drawRoundRect(3,5,21,19,3,3,p);
                path.moveTo(10,9);path.lineTo(15,12);path.lineTo(10,15);path.close();c.drawPath(path,p);
            }
            c.restore();
        }
    }
}
