package com.dsh.m3u8tool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Check only while the main activity is visible. Never install automatically. */
final class AppUpdates {
    private final Activity host;
    private static final String REPO = "llychao/m3u8-tool";
    private static final String RELEASES = "https://github.com/" + REPO + "/releases";
    private static final String APK = "M3U8Tool-v";
    private final SharedPreferences prefs;
    private final Handler handler=new Handler(Looper.getMainLooper());
    final String version;
    private boolean visible, checking, manual;
    private AlertDialog dialog;
    private final Runnable daily=new Runnable(){
        public void run(){
            if(!visible)return;
            check(false);
            handler.postDelayed(this, 15*60*1000L);
        }
    };

    AppUpdates(Activity host){
        this.host=host;
        prefs=host.getSharedPreferences("app-updates",Context.MODE_PRIVATE);
        String current;
        try {current=host.getPackageManager().getPackageInfo(host.getPackageName(),0).versionName;}
        catch(Exception e){current="未知";}
        version=current;
    }

    static boolean newer(String candidate,String current){
        String pattern="[0-9]{1,8}([.][0-9]{1,8}){1,2}";
        if(!candidate.matches(pattern)||!current.matches(pattern))return false;
        String[] parts=candidate.split("[.]"), installed=current.split("[.]");
        for(int i=0;i<3;i++){
            int a=i<parts.length?Integer.parseInt(parts[i]):0, b=i<installed.length?Integer.parseInt(installed[i]):0;
            if(a!=b)return a>b;
        }
        return false;
    }

    void resume(){
        visible=true;
        handler.removeCallbacks(daily);
        handler.postDelayed(daily,2000);
    }

    void pause(){
        visible=false;
        handler.removeCallbacks(daily);
    }

    private void toast(String msg){
        Toast.makeText(host,msg,Toast.LENGTH_SHORT).show();
    }

    void check(final boolean explicit){
        if(!visible || (dialog!=null && dialog.isShowing()))return;
        if(checking){manual|=explicit;return;}
        final String today=new SimpleDateFormat("yyyy-MM-dd",Locale.US).format(new Date());
        if(!explicit && today.equals(prefs.getString("checked","")))return;
        checking=true;
        manual=explicit;
        if(explicit)toast("正在检查更新…");
        new Thread(new Runnable(){public void run(){
            String available=null;
            try {
                JSONObject release=new JSONObject(latestRelease());
                String tag=release.getString("tag_name");
                if(tag.startsWith("v") && !release.optBoolean("draft") && !release.optBoolean("prerelease")){
                    String v=tag.substring(1);
                    JSONArray assets=release.getJSONArray("assets");
                    for(int i=0;i<assets.length();i++){
                        JSONObject asset=assets.getJSONObject(i);
                        if((APK+v+".apk").equals(asset.optString("name"))
                                && "uploaded".equals(asset.optString("state")) && asset.optLong("size")>0){
                            available=v;
                            break;
                        }
                    }
                }
            } catch(Exception ignored){}
            final String next=available;
            host.runOnUiThread(new Runnable(){public void run(){
                checking=false;
                if(!visible||host.isFinishing()||host.isDestroyed())return;
                if(next==null || !next.matches("[0-9]{1,8}([.][0-9]{1,8}){1,2}")){
                    if(manual)failure();
                    return;
                }
                prefs.edit().putString("checked",today).apply();
                if(newer(next,version))prompt(next,manual);
                else if(manual)toast("当前已是最新版本 v"+version);
            }});
        }}, "release-check").start();
    }

    private String latestRelease() throws Exception {
        URL url = new URL("https://api.github.com/repos/" + REPO + "/releases/latest");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent", host.getPackageName());
        conn.setUseCaches(false);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
            StringBuilder body = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) body.append(line);
            return body.toString();
        } finally {
            conn.disconnect();
        }
    }

    private void failure() {
        dialog = new AlertDialog.Builder(host)
                .setTitle("暂时无法检查更新")
                .setMessage("请稍后重试，或前往 GitHub 查看最新版本。")
                .setNegativeButton("取消", null)
                .setPositiveButton("查看发布页", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        open(RELEASES + "/latest");
                    }
                }).show();
    }

    private void prompt(final String next, boolean explicit) {
        dialog = new AlertDialog.Builder(host)
                .setTitle("发现新版本 M3U8小工具 v" + next)
                .setMessage("当前版本 v" + version + "。下载完成后，请打开安装包确认更新。")
                .setNegativeButton(explicit ? "取消" : "下次更新", null)
                .setPositiveButton(explicit ? "下载" : "更新", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        open(RELEASES + "/download/v" + next + "/" + APK + next + ".apk");
                    }
                }).show();
    }

    private void open(String url) {
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (RuntimeException e) {
            toast("无法打开链接，请检查浏览器设置");
        }
    }
}
