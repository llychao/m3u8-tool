package com.dsh.m3u8tool;

import android.Manifest;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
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
    private final MainActivity host;
    private static final String REPO = "llychao/m3u8-tool";
    private static final String RELEASES = "https://github.com/" + REPO + "/releases";
    private static final String APK = "M3U8Tool-v";
    private final SharedPreferences prefs;
    private final Handler handler=new Handler(Looper.getMainLooper());
    final String version;
    static final int REQUEST_UPDATE_STORAGE = 1002;
    private boolean visible, checking, manual, downloading;
    private String pendingDownloadVersion;
    private Dialog dialog;
    private final Runnable daily=new Runnable(){
        public void run(){
            if(!visible)return;
            check(false);
            handler.postDelayed(this, 15*60*1000L);
        }
    };

    AppUpdates(MainActivity host){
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
        if(downloading){if(explicit)toast("正在准备下载…");return;}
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
        dialog = host.showUpdateDialog("暂时无法检查更新", null,
                "请检查网络，稍后重试或前往 GitHub 查看最新版本。",
                "取消", "查看发布页", new Runnable() {
                    public void run() { open(RELEASES + "/latest"); }
                });
    }

    private void prompt(final String next, boolean explicit) {
        dialog = host.showUpdateDialog("发现新版本", "v" + version + "  →  v" + next,
                "将在后台下载 APK，完成后请从系统下载通知打开安装包。",
                explicit ? "取消" : "下次更新", explicit ? "下载" : "更新", new Runnable() {
                    public void run() { download(next); }
                });
    }

    // Match YingJie's system DownloadManager workflow, except this repository is public
    // and its asset URL needs no GitHub token or signed-URL lookup.
    private void download(final String next) {
        if (downloading) return;
        downloading = true;
        if (Build.VERSION.SDK_INT < 29 && host.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            pendingDownloadVersion = next;
            try {
                host.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_UPDATE_STORAGE);
            } catch (RuntimeException e) {
                pendingDownloadVersion = null;
                downloading = false;
                toast("无法申请存储权限，暂未开始下载");
            }
            return;
        }
        enqueueDownload(next);
    }

    void onStoragePermissionResult(int[] grantResults) {
        String next = pendingDownloadVersion;
        pendingDownloadVersion = null;
        if (next == null) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            enqueueDownload(next);
        } else {
            downloading = false;
            toast("需要存储权限才能将 APK 保存到下载目录");
        }
    }

    private boolean alreadyDownloading(DownloadManager manager, String version) {
        if (!version.equals(prefs.getString("download_version", ""))) return false;
        long id = prefs.getLong("download_id", -1);
        if (id < 0) return false;
        try (Cursor rows = manager.query(new DownloadManager.Query().setFilterById(id))) {
            if (rows == null || !rows.moveToFirst()) return false;
            int status = rows.getInt(rows.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            return status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_RUNNING
                    || status == DownloadManager.STATUS_PAUSED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void enqueueDownload(final String next) {
        toast("正在准备下载…");
        try {
            new Thread(new Runnable() {
                @Override public void run() {
                    boolean started = false;
                    try {
                        DownloadManager manager = (DownloadManager) host.getSystemService(Context.DOWNLOAD_SERVICE);
                        if (manager == null) throw new IllegalStateException("DownloadManager unavailable");
                        if (alreadyDownloading(manager, next)) {
                            started = true;
                        } else {
                            String url = RELEASES + "/download/v" + next + "/" + APK + next + ".apk";
                            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                            request.setTitle("M3U8 小工具 v" + next);
                            request.setMimeType("application/vnd.android.package-archive");
                            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                                    APK + next + "-" + System.currentTimeMillis() + ".apk");
                            long id = manager.enqueue(request);
                            if (id < 0) throw new IllegalStateException("Download enqueue failed");
                            prefs.edit().putString("download_version", next).putLong("download_id", id).apply();
                            started = true;
                        }
                    } catch (Exception ignored) {}
                    final boolean ok = started;
                    host.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            downloading = false;
                            if (host.isFinishing() || host.isDestroyed()) return;
                            if (ok) {
                                toast("已加入系统后台下载，完成后请打开安装包");
                            } else {
                                toast("系统下载不可用，请检查网络或前往发布页下载");
                            }
                        }
                    });
                }
            }, "app-update-download").start();
        } catch (RuntimeException e) {
            downloading = false;
            toast("无法启动系统下载，请稍后重试");
        }
    }

    private void open(String url) {
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (RuntimeException e) {
            toast("无法打开链接，请检查浏览器设置");
        }
    }
}
