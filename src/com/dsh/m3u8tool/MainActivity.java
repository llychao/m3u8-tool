package com.dsh.m3u8tool;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {
    private AppUpdates appUpdates;
    private final View.OnClickListener checkUpdates = new View.OnClickListener() {
        @Override public void onClick(View view) { appUpdates.check(true); }
    };

    private static final int C_BG = UiTheme.BG;
    private static final int C_CARD = UiTheme.CARD;
    private static final int C_INPUT = UiTheme.INPUT;
    private static final int C_BTN = UiTheme.BUTTON;
    private static final int C_BORDER = UiTheme.BORDER;
    private static final int C_ACCENT = UiTheme.ACCENT;
    private static final int C_TEXT = UiTheme.TEXT;
    private static final int C_SUB = UiTheme.SUB;
    private static final int C_DIM = UiTheme.DIM;
    private static final int C_DANGER = UiTheme.DANGER;

    private EditText input;
    private TextView resultView;
    private TextView statusView;
    private ProgressBar progress;
    private Button parseBtn;
    private Button pasteBtn;
    private Button copyBtn;
    private Button playBtn;
    private Button downloadBtn;
    private Button tasksBtn;
    private PopupWindow taskNameTip;
    private EditText dirInput;
    private EditText nameInput;
    private final Button[] concBtns = new Button[6];
    private int concurrency = 4;

    private String currentM3u8;
    private String currentReferer;
    /** 最初让用户输入/内置浏览器加载的播放页面，用于 token 过期后重新解析。直链 m3u8 时为 null。 */
    private String sourcePageUrl;
    private String streamReferer;
    private String streamUserAgent;
    private String pageTitle = "";
    private HttpUtil.Net cookies = new HttpUtil.Net();
    private volatile boolean parsing = false;
    private volatile boolean downloading = false;
    private DownloadCenter.Listener downloadListener;
    private DownloadCenter.TaskListener taskListener;
    private Dialog taskDialog;
    private LinearLayout taskListBox;
    private ScrollView taskScroll;
    private final Map<Long, TaskRow> taskRows = new HashMap<Long, TaskRow>();
    private boolean taskRefreshPending = false;
    private final Runnable taskRefreshRunnable = new Runnable() {
        @Override public void run() {
            taskRefreshPending = false;
            refreshTaskList();
        }
    };
    private boolean sawActiveDownload = false;
    private long lastHandledDownloadSeq = -1;
    private static final int[] CONC_OPTIONS = {1, 4, 8, 12, 16, 32};
    private final Handler main = new Handler(Looper.getMainLooper());
    private Dialog webDialog;
    private WebView webView;
    private static final int REQ_LOCAL_FILE = 3001;
    private static final int REQ_LOCAL_TREE = 3002;

    private volatile String currentTreeName = "合并视频";

    private static class TaskRow {
        long id;
        int index;
        String state;
        String title;
        int concurrency;
        TextView infoView;
        ProgressBar progressBar;
    }

    private static class LocalChild {
        Uri uri;
        String name;
        String mime;
        long size;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        appUpdates = new AppUpdates(this);
        getWindow().setStatusBarColor(C_BG);
        getWindow().setNavigationBarColor(C_BG);
        DownloadCenter.get().init(this);
        setContentView(buildUi());
        updateButtons();
        handleIntent(getIntent());
        downloadListener = new DownloadCenter.Listener() {
            @Override
            public void onDownloadChanged(final DownloadCenter.Snapshot s) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        applyDownloadState(s);
                    }
                });
            }
        };
        taskListener = new DownloadCenter.TaskListener() {
            @Override
            public void onTasksChanged(java.util.List<DownloadCenter.TaskInfo> tasks) {
                if (!taskRefreshPending) {
                    taskRefreshPending = true;
                    main.postDelayed(taskRefreshRunnable, 200);
                }
            }
        };
    }

    @Override
    protected void onResume() {
        super.onResume();
        appUpdates.resume();
        WebM3u8Refresh.setForegroundActivity(this);
    }

    @Override
    protected void onPause() {
        WebM3u8Refresh.clearForegroundActivity(this);
        appUpdates.pause();
        super.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (downloadListener != null) DownloadCenter.get().addListener(downloadListener);
        if (taskListener != null) DownloadCenter.get().addTaskListener(taskListener);
    }

    @Override
    protected void onStop() {
        if (downloadListener != null) DownloadCenter.get().removeListener(downloadListener);
        if (taskListener != null) DownloadCenter.get().removeTaskListener(taskListener);
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onDestroy() {
        if (taskListener != null) DownloadCenter.get().removeTaskListener(taskListener);
        main.removeCallbacks(taskRefreshRunnable);
        if (taskDialog != null) {
            try { taskDialog.dismiss(); } catch (Exception ignore) {}
            taskDialog = null;
        }
        if (webDialog != null) {
            try { webDialog.dismiss(); } catch (Exception ignore) {}
        }
        super.onDestroy();
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            Uri data = intent.getData();
            if (data != null) openPickedLocal(data);
            return;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri stream = null;
            try { stream = (Uri) intent.getParcelableExtra(Intent.EXTRA_STREAM); } catch (Exception ignore) {}
            if (stream != null) {
                openPickedLocal(stream);
                return;
            }
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null && !text.trim().isEmpty()) {
                input.setText(M3u8Parser.extractFirstUrl(text));
                doParse();
            }
        }
    }

    private void chooseLocal() {
        final String[] items = {"选择单个视频 / m3u8 文件", "选择缓存文件夹(视频片段分片)"};
        DialogSkin.choices(this,"本地播放",null,items,
                new int[]{DialogSkin.PLAY,DialogSkin.FOLDER},
                new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) pickLocalFile(); else pickLocalTree();
                    }
                });
    }

    private void pickLocalFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, REQ_LOCAL_FILE);
    }

    private void pickLocalTree() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, REQ_LOCAL_TREE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignore) {}
        if (requestCode == REQ_LOCAL_FILE) openPickedLocal(uri);
        else if (requestCode == REQ_LOCAL_TREE) scanPickedTree(uri);
    }

    private String queryDisplayName(Uri uri) {
        String name = null;
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignore) {}
        if (c != null) try { c.close(); } catch (Exception ignore) {}
        if (name == null || name.trim().isEmpty()) name = uri.getLastPathSegment();
        if (name == null || name.trim().isEmpty()) name = "本地视频";
        return name;
    }

    private boolean looksLikePlaylist(Uri uri) {
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) return false;
            byte[] b = new byte[256];
            int n = in.read(b);
            if (n <= 0) return false;
            String s = new String(b, 0, n, "UTF-8");
            return s.contains("#EXTM3U");
        } catch (Exception e) {
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignore) {}
        }
    }

    private boolean isM3u8Name(String name) {
        if (name == null) return false;
        String l = name.toLowerCase(Locale.US);
        return l.endsWith(".m3u8") || l.endsWith(".m3u");
    }

    private static boolean isHiddenName(String name) {
        return name != null && name.startsWith(".");
    }

    private boolean isSegmentLike(LocalChild f) {
        if (f == null || f.name == null || isHiddenName(f.name)) return false;
        String l = f.name.toLowerCase(Locale.US);
        if (l.endsWith(".ts") || l.endsWith(".seg") || l.endsWith(".m4s")) return true;
        if (f.mime != null) {
            String m = f.mime.toLowerCase(Locale.US);
            if (m.equals("video/mp2t") || m.equals("video/iso.segment")) return true;
            if ((m.equals("application/octet-stream") || m.isEmpty())
                    && !isVideoExt(f.name) && !isM3u8Name(f.name)) return true;
        }
        return l.lastIndexOf('.') < 0;
    }

    private static int naturalCompare(String a, String b) {
        String x = a == null ? "" : a;
        String y = b == null ? "" : b;
        int i = 0, j = 0;
        while (i < x.length() && j < y.length()) {
            char cx = x.charAt(i), cy = y.charAt(j);
            if (Character.isDigit(cx) && Character.isDigit(cy)) {
                int si = i, sj = j;
                while (i < x.length() && x.charAt(i) == '0') i++;
                while (j < y.length() && y.charAt(j) == '0') j++;
                int ei = i, ej = j;
                while (ei < x.length() && Character.isDigit(x.charAt(ei))) ei++;
                while (ej < y.length() && Character.isDigit(y.charAt(ej))) ej++;
                int len1 = ei - i, len2 = ej - j;
                if (len1 != len2) return len1 < len2 ? -1 : 1;
                for (int k = 0; k < len1; k++) {
                    char d1 = x.charAt(i + k), d2 = y.charAt(j + k);
                    if (d1 != d2) return d1 < d2 ? -1 : 1;
                }
                i = ei; j = ej;
            } else {
                char lx = Character.toLowerCase(cx), ly = Character.toLowerCase(cy);
                if (lx != ly) return lx < ly ? -1 : 1;
                i++; j++;
            }
        }
        return (x.length() - i) - (y.length() - j);
    }

    private byte[] readHead(Uri uri, int max) {
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) return new byte[0];
            byte[] b = new byte[max];
            int n = 0;
            while (n < max) {
                int r = in.read(b, n, max - n);
                if (r < 0) break;
                n += r;
            }
            if (n == max) return b;
            byte[] out = new byte[n];
            System.arraycopy(b, 0, out, 0, n);
            return out;
        } catch (Exception e) {
            return new byte[0];
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignore) {}
        }
    }

    private boolean isVideoExt(String name) {
        if (name == null) return false;
        String l = name.toLowerCase(Locale.US);
        return l.endsWith(".mp4") || l.endsWith(".mkv") || l.endsWith(".webm")
                || l.endsWith(".mov") || l.endsWith(".m4v") || l.endsWith(".ts")
                || l.endsWith(".3gp") || l.endsWith(".avi") || l.endsWith(".flv")
                || l.endsWith(".wmv") || l.endsWith(".rmvb") || l.endsWith(".mpg")
                || l.endsWith(".mpeg") || l.endsWith(".m2ts") || l.endsWith(".ogv");
    }

    private void openPickedLocal(Uri uri) {
        String name = queryDisplayName(uri);
        boolean hls = isM3u8Name(name) || looksLikePlaylist(uri);
        if (hls) toast("本地 m3u8 已打开；若分片无法读取，请改用“选择缓存文件夹”");
        launchLocal(uri, name, null, hls);
    }

    private void launchLocal(Uri uri, String name, Uri treeUri, boolean hls) {
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra("localUri", uri.toString());
        it.putExtra("title", name);
        if (hls) it.putExtra("localPlaylist", true);
        if (treeUri != null) it.putExtra("treeUri", treeUri.toString());
        startActivity(it);
    }

    private void launchMerged(File merged) {
        if (merged == null || !merged.exists()) return;
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra("localUri", Uri.fromFile(merged).toString());
        it.putExtra("title", "本地缓存视频");
        it.putExtra("merged", true);
        it.putExtra("exportName", currentTreeName);
        startActivity(it);
    }

    private void scanPickedTree(final Uri treeUri) {
        statusView.setText("正在读取本地缓存文件夹…");
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<LocalChild> files = new ArrayList<LocalChild>();
                final String[] error = new String[1];
                try {
                    String root = DocumentsContract.getTreeDocumentId(treeUri);
                    String treeName = "合并视频";
                    try {
                        Uri rootDoc = DocumentsContract.buildDocumentUriUsingTree(treeUri, root);
                        Cursor nc = getContentResolver().query(rootDoc,
                                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null);
                        if (nc != null) {
                            try {
                                if (nc.moveToFirst()) {
                                    String nm = nc.getString(0);
                                    if (nm != null && !nm.trim().isEmpty()) treeName = nm.trim();
                                }
                            } finally { nc.close(); }
                        }
                    } catch (Exception ignore) {}
                    currentTreeName = treeName;
                    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, root);
                    String[] proj = {
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                            DocumentsContract.Document.COLUMN_MIME_TYPE,
                            DocumentsContract.Document.COLUMN_SIZE};
                    Cursor c = getContentResolver().query(children, proj, null, null, null);
                    if (c != null) {
                        try {
                            while (c.moveToNext()) {
                                String docId = c.getString(0);
                                String name = c.getString(1);
                                String mime = c.getString(2);
                                long size = c.isNull(3) ? 0 : c.getLong(3);
                                if (docId == null) continue;
                                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                                LocalChild f = new LocalChild();
                                f.uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                                f.name = name == null ? "未命名" : name;
                                f.mime = mime == null ? "" : mime;
                                f.size = size;
                                if (f.size != 0) files.add(f);
                            }
                        } finally { c.close(); }
                        Collections.sort(files, new Comparator<LocalChild>() {
                            @Override
                            public int compare(LocalChild a, LocalChild b) {
                                return naturalCompare(a.name, b.name);
                            }
                        });
                    }
                } catch (Exception e) {
                    error[0] = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        progress.setIndeterminate(false);
                        progress.setVisibility(View.GONE);
                        if (error[0] != null) {
                            toast("读取文件夹失败：" + error[0]);
                            statusView.setText("读取文件夹失败");
                            return;
                        }
                        handleTreeFiles(treeUri, files);
                    }
                });
            }
        }, "local-tree-scan").start();
    }

    private void handleTreeFiles(final Uri treeUri, final List<LocalChild> files) {
        List<LocalChild> playlists = new ArrayList<LocalChild>();
        List<LocalChild> videos = new ArrayList<LocalChild>();
        for (LocalChild f : files) {
            if (f == null || f.name == null || isHiddenName(f.name)) continue;
            String lname = f.name.toLowerCase(Locale.US);
            String mime = f.mime == null ? "" : f.mime.toLowerCase(Locale.US);
            if (isM3u8Name(f.name) || mime.contains("mpegurl")) {
                playlists.add(f);
            } else if (isSegmentLike(f) || isVideoExt(f.name) || mime.startsWith("video/")) {
                videos.add(f);
            }
        }
        if (!playlists.isEmpty()) {
            if (playlists.size() == 1) {
                launchLocal(playlists.get(0).uri, playlists.get(0).name, treeUri, true);
            } else {
                showLocalChoice(playlists, treeUri, true, "选择 m3u8");
            }
            return;
        }
        if (videos.isEmpty()) {
            toast("这个文件夹里没有视频或 m3u8，请选择单个视频的缓存文件夹");
            statusView.setText("未找到可播放文件，请选择单个视频的缓存文件夹");
            return;
        }
        if (videos.size() == 1) {
            launchLocal(videos.get(0).uri, videos.get(0).name, treeUri, false);
            return;
        }
        boolean allSegments = true;
        for (LocalChild f : videos) {
            if (!isSegmentLike(f)) { allSegments = false; break; }
        }
        if (allSegments) {
            showSegmentChoice(treeUri, videos);
        } else {
            showVideoChoice(treeUri, videos);
        }
    }

    private void showSegmentChoice(final Uri treeUri, final List<LocalChild> items) {
        final String[] choices = {"自动合并后播放（推荐）", "按顺序逐个播放", "选择单个文件"};
        DialogSkin.choices(this,"本地分片",items.size()+" 个分片",choices,
                new int[]{DialogSkin.MERGE,DialogSkin.QUEUE,DialogSkin.FILE},
                new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) mergeTs(treeUri, items);
                        else if (which == 1) launchLocalQueue(items);
                        else showLocalChoice(items, treeUri, false, "选择分片");
                    }
                });
    }

    private void showVideoChoice(final Uri treeUri, final List<LocalChild> items) {
        int n = Math.min(items.size(), 79);
        final String[] names = new String[n + 1];
        names[0] = "按顺序逐个播放全部（" + items.size() + "）";
        for (int i = 0; i < n; i++) names[i + 1] = items.get(i).name;
        int[] icons=new int[names.length];
        java.util.Arrays.fill(icons,DialogSkin.PLAY);icons[0]=DialogSkin.QUEUE;
        DialogSkin.choices(this,"选择播放方式",items.size()+" 个视频",names,icons,
                new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) launchLocalQueue(items);
                        else {
                            LocalChild f = items.get(which - 1);
                            launchLocal(f.uri, f.name, treeUri, isM3u8Name(f.name));
                        }
                    }
                });
    }

    private void launchLocalQueue(List<LocalChild> items) {
        if (items == null || items.isEmpty()) return;
        ArrayList<String> uris = new ArrayList<String>();
        for (LocalChild f : items) uris.add(f.uri.toString());
        Intent it = new Intent(this, PlayerActivity.class);
        it.putStringArrayListExtra("localQueue", uris);
        it.putExtra("localUri", uris.get(0));
        it.putExtra("title", "顺序播放");
        startActivity(it);
    }

    private void showLocalChoice(final List<LocalChild> items, final Uri treeUri,
                                 final boolean hls, String title) {
        int n = Math.min(items.size(), 80);
        final String[] names = new String[n];
        for (int i = 0; i < n; i++) names[i] = items.get(i).name;
        DialogSkin.choices(this,title,items.size()+" 个文件",names,null,
                new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        LocalChild f = items.get(which);
                        launchLocal(f.uri, f.name, treeUri, isM3u8Name(f.name) ? true : hls);
                    }
                });
    }

    private String mergeKey(Uri treeUri, List<LocalChild> parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(treeUri.toString().getBytes("UTF-8"));
            for (LocalChild f : parts) {
                md.update(("\n" + f.name + ":" + f.size).getBytes("UTF-8"));
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.US, "%02x", d[i] & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(System.currentTimeMillis());
        }
    }

    private void mergeTs(final Uri treeUri, final List<LocalChild> parts) {
        final List<LocalChild> list = new ArrayList<LocalChild>(parts);
        statusView.setText("正在合并 " + list.size() + " 个分片…");
        progress.setIndeterminate(false);
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        new Thread(new Runnable() {
            @Override
            public void run() {
                File out = null;
                final String[] error = new String[1];
                try {
                    boolean anyTs = false, anyMp4 = false;
                    List<LocalChild> init = new ArrayList<LocalChild>();
                    List<LocalChild> ordered = new ArrayList<LocalChild>();
                    for (LocalChild f : list) {
                        byte[] h = readHead(f.uri, 2048);
                        boolean ts = h.length > 0 && (h[0] & 0xff) == 0x47
                                && (h.length <= 188 || (h[188] & 0xff) == 0x47);
                        String hs = new String(h, "ISO-8859-1");
                        boolean mp4 = hs.contains("ftyp") || hs.contains("styp") || hs.contains("moof") || hs.contains("moov");
                        if (ts) anyTs = true;
                        if (mp4) anyMp4 = true;
                        if (mp4 && hs.contains("moov") && !hs.contains("moof")) init.add(f);
                        ordered.add(f);
                    }
                    if (!init.isEmpty()) {
                        List<LocalChild> initCopy = new ArrayList<LocalChild>(init);
                        ordered.removeAll(initCopy);
                        ordered.addAll(0, initCopy);
                    }
                    String ext = (anyMp4 && !anyTs) ? ".mp4" : ".ts";
                    final String key = mergeKey(treeUri, ordered);
                    long total = 0;
                    for (LocalChild f : ordered) if (f.size > 0) total += f.size;
                    out = new File(getCacheDir(), "local_hls_" + key + ext);
                    if (!(out.exists() && total > 0 && out.length() == total)) {
                        File tmp = new File(getCacheDir(), out.getName() + ".part");
                        long copied = 0;
                        OutputStream os = new FileOutputStream(tmp);
                        try {
                            for (int i = 0; i < ordered.size(); i++) {
                                LocalChild f = ordered.get(i);
                                InputStream in = getContentResolver().openInputStream(f.uri);
                                if (in == null) throw new Exception("无法打开 " + f.name);
                                try {
                                    byte[] buf = new byte[65536];
                                    int n;
                                    while ((n = in.read(buf)) != -1) {
                                        os.write(buf, 0, n);
                                        copied += n;
                                    }
                                } finally { in.close(); }
                                final int pct = total > 0 ? (int) Math.min(100, copied * 100 / total) : (i + 1) * 100 / ordered.size();
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!isFinishing()) progress.setProgress(pct);
                                    }
                                });
                            }
                        } finally { os.close(); }
                        if (out.exists()) out.delete();
                        if (!tmp.renameTo(out)) throw new Exception("无法写入合并文件");
                    }
                } catch (Exception e) {
                    error[0] = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final File merged = out;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        progress.setVisibility(View.GONE);
                        if (error[0] != null || merged == null || !merged.exists()) {
                            toast("合并本地分片失败：" + (error[0] == null ? "未知错误" : error[0]));
                            statusView.setText("合并本地分片失败");
                            return;
                        }
                        statusView.setText("正在播放本地缓存视频");
                        launchMerged(merged);
                    }
                });
            }
        }, "local-hls-merge").start();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable round(int fill, float radiusDp, int stroke) {
        return UiTheme.surface(this, fill, radiusDp, stroke);
    }

    private TextView tv(String text, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private Button mkBtn(String text, int bg) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(C_TEXT);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setBackground(UiTheme.button(this, bg));
        b.setPadding(dp(6), dp(4), dp(6), dp(4));
        b.setMinHeight(dp(32));
        b.setMinimumHeight(dp(32));
        b.setMinWidth(0);
        b.setStateListAnimator(null);
        return b;
    }

    private Button mkHomeBtn(String text, int bg) {
        Button b = mkBtn(text, bg);
        int height = dp(32 * 1.15f);
        b.setMinHeight(height);
        b.setMinimumHeight(height);
        return b;
    }

    private void setHomeActionIcon(Button button, int iconId, int color) {
        android.graphics.drawable.Drawable icon = getDrawable(iconId).mutate();
        icon.setTint(color);
        icon.setBounds(0, 0, dp(16), dp(16));
        button.setCompoundDrawablesRelative(icon, null, null, null);
        button.setCompoundDrawablePadding(dp(3));
        button.setPadding(dp(5), dp(4), dp(5), dp(4));
    }

    private EditText mkEdit(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(C_DIM);
        e.setTextColor(C_TEXT);
        e.setTextSize(13);
        e.setSingleLine(true);
        e.setText(value == null ? "" : value);
        UiTheme.input(e);
        e.setPadding(dp(10), 0, dp(10), 0);
        return e;
    }

    private View buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{C_BG, C_BG, 0xFF171132}));
        sv.setClipToPadding(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        root.setPadding(p, dp(6), p, dp(18));
        sv.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignore) {}
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        logoLp.rightMargin = dp(12);
        header.addView(logo, logoLp);
        TextView appTitle = tv("M3U8 小工具", 23, C_TEXT, true);
        appTitle.setIncludeFontPadding(false);
        header.addView(appTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView versionView = tv("v" + (version == null ? "" : version), 11, UiTheme.CYAN, false);
        versionView.setIncludeFontPadding(false);
        versionView.setOnClickListener(checkUpdates);
        versionView.setContentDescription(versionView.getText() + "，检查更新");
        versionView.setPadding(dp(8), dp(2), dp(8), dp(2));
        versionView.setBackground(round(C_BTN, 10, C_BORDER));
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        verLp.leftMargin = dp(8);
        verLp.bottomMargin = dp(1);
        header.addView(versionView, verLp);
        root.addView(header);

        TextView sub = tv("解析 · 在线播放 · 下载 · 本地播放", 12, C_SUB, false);
        sub.setPadding(0, dp(4), 0, dp(10));
        root.addView(sub);

        LinearLayout sourceCard = new LinearLayout(this);
        sourceCard.setOrientation(LinearLayout.VERTICAL);
        sourceCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        sourceCard.setBackground(round(C_CARD, 22, C_BORDER));
        root.addView(sourceCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sourceCard.addView(tv("链接解析", 17, C_TEXT, true));
        TextView sourceHint = tv("视频页面 URL 或 m3u8 地址", 12, C_SUB, false);
        sourceHint.setPadding(0, dp(4), 0, dp(2));
        sourceCard.addView(sourceHint);

        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setPadding(0, dp(6), 0, 0);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        input = new EditText(this);
        input.setHint("粘贴链接或 .m3u8 地址");
        input.setEllipsize(TextUtils.TruncateAt.END);
        input.setHintTextColor(C_DIM);
        input.setTextColor(C_TEXT);
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        UiTheme.input(input);
        input.setPadding(dp(14), 0, dp(14), 0);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                    doParse();
                    return true;
                }
                return false;
            }
        });
        urlRow.addView(input, new LinearLayout.LayoutParams(0, UiTheme.controlHeight(this, 36, 14), 1f));
        Button clearBtn = mkHomeBtn("✕", C_BTN);
        clearBtn.setTextSize(15);
        clearBtn.setContentDescription("清空链接");
        clearBtn.setPadding(0, dp(4), 0, dp(4));
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                input.setText("");
                input.requestFocus();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(6);
        urlRow.addView(clearBtn, clp);
        pasteBtn = mkHomeBtn("粘贴", C_BTN);
        pasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteFromClipboard();
            }
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(8);
        urlRow.addView(pasteBtn, plp);
        sourceCard.addView(urlRow);

        parseBtn = mkHomeBtn("解析 M3U8", C_ACCENT);
        parseBtn.setTextColor(UiTheme.GOLD);
        parseBtn.setBackground(UiTheme.glassButton(this));
        parseBtn.setMinHeight(dp(36 * 1.15f));
        parseBtn.setMinimumHeight(dp(36 * 1.15f));
        parseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doParse();
            }
        });
        LinearLayout.LayoutParams parseLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        parseLp.topMargin = dp(8);
        sourceCard.addView(parseBtn, parseLp);

        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        Button localBtn = mkHomeBtn("本地播放", C_BTN);
        localBtn.setTextSize(13);
        localBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseLocal();
            }
        });
        quickRow.addView(localBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tasksBtn = mkHomeBtn("下载任务", C_BTN);
        tasksBtn.setTextSize(13);
        tasksBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTaskList();
            }
        });
        LinearLayout.LayoutParams tasksLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tasksLp.leftMargin = dp(8);
        quickRow.addView(tasksBtn, tasksLp);
        LinearLayout.LayoutParams quickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        quickLp.topMargin = dp(8);
        root.addView(quickRow, quickLp);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(C_CARD, 22, C_BORDER));
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(10);
        root.addView(card, cardLp);

        card.addView(tv("解析结果", 17, C_TEXT, true));
        resultView = tv("尚未解析", 14, C_DIM, false);
        resultView.setTextIsSelectable(true);
        resultView.setLineSpacing(dp(4), 1.0f);
        resultView.setPadding(dp(10), dp(6), dp(10), dp(6));
        resultView.setBackground(round(C_INPUT, 10, C_BORDER));
        LinearLayout.LayoutParams resultLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resultLp.topMargin = dp(6);
        resultLp.bottomMargin = dp(8);
        card.addView(resultView, resultLp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        copyBtn = mkHomeBtn("复制", C_BTN);
        playBtn = mkHomeBtn("在线播放", C_BTN);
        downloadBtn = mkHomeBtn("一键下载", C_ACCENT);
        downloadBtn.setTextColor(Color.WHITE);
        setHomeActionIcon(playBtn, R.drawable.ic_play, UiTheme.CYAN);
        setHomeActionIcon(downloadBtn, R.drawable.ic_download, Color.WHITE);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyM3u8();
            }
        });
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playM3u8();
            }
        });
        downloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onDownloadClick();
            }
        });
        btnRow.addView(copyBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f);
        l2.leftMargin = dp(8);
        btnRow.addView(playBtn, l2);
        LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f);
        l3.leftMargin = dp(8);
        btnRow.addView(downloadBtn, l3);
        card.addView(btnRow);

        LinearLayout settings = new LinearLayout(this);
        settings.setOrientation(LinearLayout.VERTICAL);
        settings.setPadding(dp(14), dp(10), dp(14), dp(10));
        settings.setBackground(round(C_CARD, 22, C_BORDER));
        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        settingsLp.topMargin = dp(10);
        root.addView(settings, settingsLp);
        TextView settingsTitle = tv("下载设置", 17, C_TEXT, true);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = 0;
        settings.addView(settingsTitle, stLp);
        LinearLayout concRow = new LinearLayout(this);
        concRow.setOrientation(LinearLayout.HORIZONTAL);
        concRow.setGravity(Gravity.CENTER_VERTICAL);
        concRow.setPadding(0, dp(6), 0, 0);
        TextView concLabel = tv("并发", 12, C_SUB, false);
        concLabel.setGravity(Gravity.CENTER_VERTICAL);
        concRow.addView(concLabel, new LinearLayout.LayoutParams(dp(38), ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < CONC_OPTIONS.length; i++) {
            final int value = CONC_OPTIONS[i];
            Button b = mkHomeBtn(String.valueOf(value), C_BTN);
            b.setTextSize(12);
            b.setPadding(0, dp(4), 0, dp(4));
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    concurrency = value;
                    updateConcButtons();
                }
            });
            concBtns[i] = b;
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            blp.leftMargin = dp(3);
            concRow.addView(b, blp);
        }
        settings.addView(concRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView dirLabel = tv("保存目录（Download 下，可含子目录）", 11, C_DIM, false);
        LinearLayout.LayoutParams dirLabelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dirLabelLp.topMargin = dp(8);
        settings.addView(dirLabel, dirLabelLp);
        dirInput = mkEdit("Download", "Download");
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.controlHeight(this, 36, 13));
        dlp.topMargin = dp(4);
        settings.addView(dirInput, dlp);
        TextView nameLabel = tv("文件名（留空则用页面标题）", 11, C_DIM, false);
        LinearLayout.LayoutParams nameLabelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nameLabelLp.topMargin = dp(8);
        settings.addView(nameLabel, nameLabelLp);
        nameInput = mkEdit("自定义文件名，不含扩展名", "");
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.controlHeight(this, 36, 13));
        nlp.topMargin = dp(4);
        settings.addView(nameInput, nlp);
        updateConcButtons();

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(C_ACCENT));
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        progLp.topMargin = dp(18);
        root.addView(progress, progLp);

        statusView = tv("", 12, C_SUB, false);
        statusView.setLineSpacing(dp(3), 1.0f);
        statusView.setPadding(0, dp(8), 0, 0);
        root.addView(statusView);

        LinearLayout tipsBox = new LinearLayout(this);
        tipsBox.setOrientation(LinearLayout.VERTICAL);
        tipsBox.setBackground(round(C_INPUT, 12, C_BORDER));
        tipsBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView tips = tv("提示\n• 解析到多个地址时可选择\n• 播放与下载自动携带页面 Cookie / Referer\n• 下载任务可暂停、继续，长按任务名复制原始链接，关闭软件后仍会保留\n• 播放页左侧可切换倍速、原画截图和锁定",
                11.5f, C_DIM, false);
        tips.setLineSpacing(dp(4), 1.0f);
        tipsBox.addView(tips);
        LinearLayout.LayoutParams tipsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipsLp.topMargin = dp(12);
        root.addView(tipsBox, tipsLp);

        LinearLayout aboutBox = new LinearLayout(this);
        aboutBox.setOrientation(LinearLayout.VERTICAL);
        aboutBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        aboutBox.setBackground(round(C_CARD, 14, C_BORDER));
        TextView aboutTitle = tv("关于 M3U8小工具（Android）", 12.5f, C_TEXT, true);
        aboutBox.addView(aboutTitle);
        TextView aboutInfo = tv("版本 v" + (version == null ? "" : version)
                + " · 包名 " + getPackageName(), 11.5f, C_DIM, false);
        aboutInfo.setLineSpacing(dp(4), 1.0f);
        aboutInfo.setPadding(0, dp(5), 0, dp(2));
        aboutBox.addView(aboutInfo);
        LinearLayout devRow = new LinearLayout(this);
        devRow.setOrientation(LinearLayout.HORIZONTAL);
        devRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView devLabel = tv("开发者 GitHub：", 11.5f, C_DIM, false);
        devRow.addView(devLabel);
        TextView aboutLink = tv("@llychao/m3u8-tool", 11.5f, UiTheme.CYAN, false);
        aboutLink.setPaintFlags(aboutLink.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        aboutLink.setPadding(dp(1), dp(3), dp(3), dp(3));
        aboutLink.setClickable(true);
        aboutLink.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/llychao/m3u8-tool")));
                } catch (Exception e) {
                    toast("无法打开浏览器");
                }
            }
        });
        devRow.addView(aboutLink);
        aboutBox.addView(devRow);
        TextView checkApp = tv("检查更新", 13, UiTheme.CYAN, true);
        checkApp.setBackground(round(C_BTN, 10, C_BORDER));
        checkApp.setGravity(Gravity.CENTER);
        checkApp.setMinHeight(dp(37));
        checkApp.setOnClickListener(checkUpdates);
        aboutBox.addView(checkApp);
        LinearLayout.LayoutParams aboutLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aboutLp.topMargin = dp(10);
        aboutLp.bottomMargin = dp(6);
        root.addView(aboutBox, aboutLp);
        return sv;
    }

    private void updateConcButtons() {
        for (int i = 0; i < concBtns.length; i++) {
            if (concBtns[i] == null) continue;
            boolean sel = CONC_OPTIONS[i] == concurrency;
            concBtns[i].setBackground(UiTheme.button(this, sel ? C_ACCENT : C_BTN));
            concBtns[i].setTextColor(sel ? Color.WHITE : C_TEXT);
        }
    }

    private void updateButtons() {
        downloading = DownloadCenter.get().isActive();
        boolean has = currentM3u8 != null;
        boolean busy = parsing;
        copyBtn.setEnabled(has && !parsing);
        copyBtn.setAlpha((has && !parsing) ? 1f : 0.4f);
        playBtn.setEnabled(has && !parsing);
        playBtn.setAlpha((has && !parsing) ? 1f : 0.4f);
        downloadBtn.setEnabled(has && !parsing);
        downloadBtn.setAlpha((has && !parsing) ? 1f : 0.4f);
        downloadBtn.setText("一键下载");
        if (tasksBtn != null) {
            int count = DownloadCenter.get().getTasks().size();
            tasksBtn.setText(count > 0 ? "下载任务（" + count + "）" : "下载任务");
        }
        parseBtn.setEnabled(!busy);
        parseBtn.setAlpha(busy ? 0.4f : 1f);
        pasteBtn.setEnabled(!busy);
        pasteBtn.setAlpha(busy ? 0.4f : 1f);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private String msg(Exception e) {
        String m = e == null ? "" : e.getMessage();
        return (m == null || m.isEmpty()) ? (e == null ? "未知错误" : e.toString()) : m;
    }

    private void pasteFromClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                toast("剪贴板为空");
                return;
            }
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) {
                toast("剪贴板为空");
                return;
            }
            CharSequence cs = cd.getItemAt(0).coerceToText(this);
            if (cs == null || cs.toString().trim().isEmpty()) {
                toast("剪贴板为空");
                return;
            }
            input.setText(M3u8Parser.extractFirstUrl(cs.toString()));
        } catch (Exception e) {
            toast("读取剪贴板失败");
        }
    }

    private void doParse() {
        final String raw = input.getText().toString().trim();
        if (raw.isEmpty()) {
            toast("请先输入视频页面 URL 或 m3u8 地址");
            return;
        }
        if (parsing) return;
        final String url = M3u8Parser.normalizeInput(M3u8Parser.extractFirstUrl(raw));
        streamReferer = null;
        streamUserAgent = null;
        sourcePageUrl = null;
        final boolean direct = url.toLowerCase(Locale.US).contains(".m3u8");
        parsing = true;
        updateButtons();
        statusView.setTextColor(C_SUB);
        statusView.setText("正在请求页面…");
        progress.setVisibility(View.GONE);
        final HttpUtil.Net net = new HttpUtil.Net();
        final Map<String, String> pageHeaders = browserHeaders();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final HttpUtil.TextResult tr = HttpUtil.fetchText(url, pageHeaders, net);
                    final String body = tr.body;
                    final String finalUrl = tr.finalUrl != null ? tr.finalUrl : url;
                    if (direct) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                cookies = net;
                                currentReferer = finalUrl;
                                sourcePageUrl = null;
                                pageTitle = "";
                                parsing = false;
                                applyM3u8(finalUrl, "直接使用输入的 m3u8 地址");
                            }
                        });
                        return;
                    }
                    if (M3u8Parser.looksLikePlaylist(body)) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                cookies = net;
                                currentReferer = finalUrl;
                                sourcePageUrl = finalUrl;
                                pageTitle = "";
                                parsing = false;
                                applyM3u8(finalUrl, "直接使用输入的 m3u8 地址");
                            }
                        });
                        return;
                    }
                    final String title = M3u8Parser.extractTitle(body);
                    final List<String> cands = M3u8Parser.extractM3u8(body, finalUrl);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cookies = net;
                            currentReferer = finalUrl;
                            sourcePageUrl = finalUrl;
                            pageTitle = title;
                            parsing = false;
                            if (cands.isEmpty()) {
                                updateButtons();
                                if (!direct) {
                                    statusView.setText("页面未直接包含 m3u8，改用内置浏览器加载…");
                                    openWebViewParse(finalUrl);
                                } else {
                                    statusView.setText("未找到 m3u8 地址。可检查链接是否正确，或稍后重试。");
                                    toast("未找到 m3u8 地址");
                                }
                            } else if (cands.size() == 1) {
                                applyM3u8(cands.get(0), "已解析到 1 个 m3u8 地址");
                            } else {
                                showCandidateDialog(cands);
                            }
                        }
                    });
                } catch (final Exception e) {
                    final String m = msg(e);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            parsing = false;
                            updateButtons();
                            if (!direct && !url.toLowerCase(Locale.US).startsWith("http")) {
                                statusView.setText("解析失败：" + m);
                                toast("解析失败");
                                return;
                            }
                            if (!direct) {
                                statusView.setText("请求失败（" + m + "），改用内置浏览器加载页面…");
                                openWebViewParse(url);
                                return;
                            }
                            // m3u8 直链请求可能被 CDN 拦截，但仍可直接用于播放/下载，由下载器带请求头重试
                            cookies = net;
                            currentReferer = url;
                            sourcePageUrl = null;
                            pageTitle = "";
                            applyM3u8(url, "请求校验失败（" + m + "），已按直链保留，可直接播放或下载");
                        }
                    });
                }
            }
        }, "parse-url").start();
    }

    private void showCandidateDialog(final List<String> cands) {
        String[] items = new String[cands.size()];
        for (int i = 0; i < cands.size(); i++) {
            String s = cands.get(i);
            items[i] = s.length() > 110 ? s.substring(0, 110) + "…" : s;
        }
        new AlertDialog.Builder(this)
                .setTitle("选择 m3u8 地址（" + cands.size() + " 个）")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        applyM3u8(cands.get(which), "已选择第 " + (which + 1) + " 个地址");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
        statusView.setText("解析到 " + cands.size() + " 个候选地址，请选择");
        updateButtons();
    }

    private void applyM3u8(String url, String note) {
        currentM3u8 = url;
        if (!M3u8Parser.isUsefulTitle(pageTitle)) {
            String fb = M3u8Parser.fallbackTitleFromUrl(currentReferer != null ? currentReferer : url);
            if (M3u8Parser.isUsefulTitle(fb)) pageTitle = fb;
            else pageTitle = M3u8Parser.fileNameFromUrl(url);
        }
        if (nameInput != null) nameInput.setText(pageTitle == null ? "" : pageTitle);
        String show = url;
        if (pageTitle != null && !pageTitle.isEmpty()) {
            show = url + "\n\n标题：" + pageTitle;
        }
        resultView.setText(show);
        resultView.setTextColor(C_TEXT);
        statusView.setTextColor(C_SUB);
        statusView.setText(note);
        updateButtons();
    }

    private void copyM3u8() {
        if (currentM3u8 == null) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("m3u8", currentM3u8));
            toast("已复制 m3u8 地址");
        }
    }

    private Map<String, String> browserHeaders() {
        Map<String, String> ph = new HashMap<>();
        ph.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8");
        ph.put("Upgrade-Insecure-Requests", "1");
        ph.put("Sec-Fetch-Dest", "document");
        ph.put("Sec-Fetch-Mode", "navigate");
        ph.put("Sec-Fetch-Site", "none");
        ph.put("Sec-Fetch-User", "?1");
        ph.put("Sec-CH-UA", "\"Chromium\";v=\"122\", \"Not(A:Brand\";v=\"24\", \"Google Chrome\";v=\"122\"");
        ph.put("Sec-CH-UA-Mobile", "?0");
        ph.put("Sec-CH-UA-Platform", "\"Windows\"");
        return ph;
    }

    private Map<String, String> buildHeaders() {
        Map<String, String> h = new HashMap<>();
        String ref = streamReferer != null && !streamReferer.isEmpty() ? streamReferer : currentReferer;
        if (ref != null) h.put("Referer", ref);
        if (streamUserAgent != null && !streamUserAgent.isEmpty()) h.put("User-Agent", streamUserAgent);
        HttpUtil.Net merged = new HttpUtil.Net();
        if (cookies != null) merged.addFromCookieHeader(cookies.cookieHeader());
        try {
            String wc = CookieManager.getInstance().getCookie(currentM3u8);
            if (wc != null && !wc.isEmpty()) merged.addFromCookieHeader(wc);
            if (streamReferer != null && !streamReferer.isEmpty()) {
                String wc3 = CookieManager.getInstance().getCookie(streamReferer);
                if (wc3 != null && !wc3.isEmpty()) merged.addFromCookieHeader(wc3);
            }
            if (currentReferer != null) {
                String wc2 = CookieManager.getInstance().getCookie(currentReferer);
                if (wc2 != null && !wc2.isEmpty()) merged.addFromCookieHeader(wc2);
            }
        } catch (Exception ignore) {}
        String ck = merged.cookieHeader();
        if (ck != null && !ck.isEmpty()) h.put("Cookie", ck);
        return h;
    }

    // ---------- 内置 WebView 加载页面（处理 403 / JS 动态加载） ----------

    private void dismissWeb() {
        if (webDialog != null) {
            try { webDialog.dismiss(); } catch (Exception ignore) {}
            webDialog = null;
        }
    }

    private List<String> webCandidates(LinkedHashSet<String> hits, String html, String base) {
        List<String> out = new ArrayList<>();
        for (String h : hits) {
            if (h != null && (h.startsWith("http://") || h.startsWith("https://")) && !out.contains(h)) out.add(h);
        }
        if (html != null && !html.isEmpty()) {
            for (String u : M3u8Parser.extractM3u8(html, base)) {
                if (!out.contains(u)) out.add(u);
            }
        }
        return out;
    }

    private void openWebViewParse(final String pageUrl) {
        if (webDialog != null || isFinishing()) return;
        parsing = true;
        updateButtons();
        statusView.setText("内置浏览器加载页面中…");
        final WebView wv = new WebView(this);
        webView = wv;
        WebSettings st = wv.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setDatabaseEnabled(true);
        st.setLoadWithOverviewMode(true);
        st.setUseWideViewPort(true);
        st.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(wv, true);
        } catch (Exception ignore) {}

        final TextView loading = tv("正在加载页面…（如出现人机验证，请手动完成）", 13, C_TEXT, false);
        loading.setPadding(dp(12), dp(12), dp(12), dp(8));
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(C_CARD, 14, C_BORDER));
        box.setPadding(dp(4), dp(4), dp(4), dp(4));
        box.addView(loading);
        box.addView(wv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        Button close = mkBtn("关闭", C_BTN);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissWeb();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(dp(8), dp(6), dp(8), dp(8));
        box.addView(close, clp);

        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(box);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.86));
            win.setGravity(Gravity.BOTTOM);
        }
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (webDialog == dialog) {
                    webDialog = null;
                    webView = null;
                }
                try {
                    wv.stopLoading();
                    wv.destroy();
                } catch (Exception ignore) {}
                if (parsing) {
                    parsing = false;
                    updateButtons();
                }
            }
        });
        webDialog = dialog;

        final LinkedHashSet<String> hits = new LinkedHashSet<>();
        final java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean checking = new java.util.concurrent.atomic.AtomicBoolean(false);
        final String[] htmlState = new String[]{""};

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                loading.setText("正在加载页面…（如出现人机验证，请手动完成）");
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                try {
                    if (request == null || request.isForMainFrame()) {
                        CharSequence d = error == null ? null : error.getDescription();
                        loading.setText("页面加载失败：" + (d == null ? "网络错误" : d.toString()) + "（可点关闭后重试解析）");
                    }
                } catch (Exception ignore) {}
            }

            @Override
            public void onPageFinished(final WebView view, final String u) {
                if (done.get() || !checking.compareAndSet(false, true)) return;
                loading.setText("页面已加载，正在查找 m3u8…（也可在页面里点播放）");
                final long startAt = System.currentTimeMillis();
                final Runnable[] self = new Runnable[1];
                final Runnable sc = new Runnable() {
                    @Override
                    public void run() {
                        if (done.get()) return;
                        if (System.currentTimeMillis() - startAt > 45000L) {
                            if (done.compareAndSet(false, true)) {
                                String fu = view.getUrl() != null ? view.getUrl() : pageUrl;
                                finishWebParse(fu, hits, htmlState[0], loading, dialog);
                            }
                            return;
                        }
                        view.evaluateJavascript(
                                "(function(){var p=[];try{performance.getEntriesByType('resource').forEach(function(r){p.push(r.name);});}catch(e){}"
                                        + "return JSON.stringify({html:document.documentElement?document.documentElement.outerHTML:'',res:p});})()",
                                new ValueCallback<String>() {
                                    @Override
                                    public void onReceiveValue(String raw) {
                                        if (done.get()) return;
                                        String html = htmlState[0];
                                        try {
                                            Object decoded = new JSONTokener(raw).nextValue();
                                            if (decoded instanceof String) {
                                                JSONObject obj = new JSONObject((String) decoded);
                                                String h = obj.optString("html", "");
                                                if (h != null && !h.isEmpty()) html = h;
                                                JSONArray res = obj.optJSONArray("res");
                                                if (res != null) {
                                                    for (int i = 0; i < res.length(); i++) {
                                                        String ru = res.optString(i, "");
                                                        if (ru.toLowerCase(Locale.US).contains("m3u8")) hits.add(ru);
                                                    }
                                                }
                                            }
                                        } catch (Exception ignore) {}
                                        htmlState[0] = html;
                                        String fu = view.getUrl() != null ? view.getUrl() : pageUrl;
                                        final List<String> cands = webCandidates(hits, html, fu);
                                        if (!cands.isEmpty()) {
                                            if (done.compareAndSet(false, true)) {
                                                finishWebParse(fu, hits, html, loading, dialog);
                                            }
                                        } else if (self[0] != null) {
                                            view.postDelayed(self[0], 2000);
                                        }
                                    }
                                });
                    }
                };
                self[0] = sc;
                view.postDelayed(sc, 2000);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                try {
                    if (request != null && request.getUrl() != null) {
                        String ru = request.getUrl().toString();
                        if (ru.toLowerCase(Locale.US).contains("m3u8")) {
                            hits.add(ru);
                            // 记录 WebView 请求播放流时真正使用的 Referer/UA，避免 iframe 播放器防盗链
                            try {
                                Map<String, String> rh = request.getRequestHeaders();
                                if (rh != null) {
                                    for (Map.Entry<String, String> e : rh.entrySet()) {
                                        if (e.getKey() == null || e.getValue() == null) continue;
                                        if (e.getKey().equalsIgnoreCase("Referer")) streamReferer = e.getValue();
                                        else if (e.getKey().equalsIgnoreCase("User-Agent")) streamUserAgent = e.getValue();
                                    }
                                }
                            } catch (Exception ignore) {}
                        }
                    }
                } catch (Exception ignore) {}
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }
        });
        dialog.show();
        wv.loadUrl(pageUrl);
    }

    private void finishWebParse(final String pageUrl, final LinkedHashSet<String> hits,
                                final String html, final TextView loading, final Dialog dialog) {
        final String fu = pageUrl;
        final List<String> cands = webCandidates(hits, html, fu);
        HttpUtil.Net n = new HttpUtil.Net();
        try {
            String ck = CookieManager.getInstance().getCookie(fu);
            n.addFromCookieHeader(ck);
        } catch (Exception ignore) {}
        cookies = n;
        currentReferer = fu;
        sourcePageUrl = fu;
        String t = M3u8Parser.extractTitle(html == null ? "" : html);
        if (M3u8Parser.isUsefulTitle(t)) pageTitle = t;
        else if (!M3u8Parser.isUsefulTitle(pageTitle)) {
            String fb = M3u8Parser.fallbackTitleFromUrl(fu);
            if (M3u8Parser.isUsefulTitle(fb)) pageTitle = fb;
        }
        parsing = false;
        if (webDialog == dialog && dialog.isShowing()) {
            try { dialog.dismiss(); } catch (Exception ignore) {}
        }
        updateButtons();
        if (cands.isEmpty()) {
            statusView.setText("页面已加载，但未找到 m3u8 地址。可在内置浏览器里点一下视频播放后再试，或用浏览器抓包后粘贴 .m3u8 直链。");
            toast("未找到 m3u8 地址");
        } else if (cands.size() == 1) {
            applyM3u8(cands.get(0), "已通过内置浏览器解析到 1 个 m3u8 地址");
        } else {
            showCandidateDialog(cands);
        }
    }

    private String currentTitle() {
        return TextUtils.isEmpty(pageTitle) ? M3u8Parser.fileNameFromUrl(currentM3u8) : pageTitle;
    }

    private void playM3u8() {
        if (currentM3u8 == null || parsing) return;
        Intent it = new Intent(this, PlayerActivity.class);
        it.putExtra("url", currentM3u8);
        String title = currentTitle();
        it.putExtra("title", title);
        String name = nameInput == null ? "" : nameInput.getText().toString().trim();
        if (name.isEmpty()) name = title;
        String dir = dirInput == null ? "Download" : dirInput.getText().toString().trim();
        // 播放时把分片缓存到与下载相同的目录/文件名下，后续下载可复用，不重复消耗流量
        it.putExtra("dir", dir);
        it.putExtra("name", name);
        it.putExtra("conc", concurrency);
        it.putExtra("pageUrl", sourcePageUrl == null ? "" : sourcePageUrl);
        it.putExtra("headers", new HashMap<>(buildHeaders()));
        startActivity(it);
    }

    private void onDownloadClick() {
        if (currentM3u8 == null) return;
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1001);
            return;
        }
        startDownload();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == AppUpdates.REQUEST_UPDATE_STORAGE) {
            if (appUpdates != null) appUpdates.onStoragePermissionResult(grantResults);
            return;
        }
        if (requestCode == 1001) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startDownload();
            } else {
                toast("需要存储权限才能保存文件");
            }
        }
    }

    private void startDownload() {
        if (currentM3u8 == null) return;
        final String url = currentM3u8;
        // 默认名与播放页保持一致，保证边下载边播放时访问同一个分片缓存目录
        final String name = currentTitle();
        final String fileName = nameInput == null ? "" : nameInput.getText().toString().trim();
        final String dir = dirInput == null ? "Download" : dirInput.getText().toString().trim();
        final String sourcePage = sourcePageUrl;
        final int conc = concurrency;
        DownloadCenter.StartResult result = DownloadCenter.get().startTask(this, url, sourcePage, buildHeaders(),
                name, fileName, dir, conc);
        if (result.id > 0) {
            toast(result.created ? "已创建下载任务，可在“下载任务列表”中查看"
                    : "该视频已在列表中，已复用原任务");
        } else {
            toast("创建下载任务失败");
        }
        updateButtons();
    }

    private void applyDownloadState(final DownloadCenter.Snapshot s) {
        if (isFinishing()) return;
        if (s.active) {
            downloading = true;
            sawActiveDownload = true;
            updateButtons();
            progress.setVisibility(View.GONE);
            statusView.setTextColor(C_SUB);
            statusView.setText("下载中，可在“下载任务列表”查看进度");
            return;
        }
        downloading = false;
        updateButtons();
        if (s.seq == 0 || s.seq == lastHandledDownloadSeq) return;
        lastHandledDownloadSeq = s.seq;
        boolean wasActive = sawActiveDownload;
        sawActiveDownload = false;
        if (parsing) return;
        progress.setVisibility(View.GONE);
        if ("paused".equals(s.state)) {
            statusView.setTextColor(C_SUB);
            statusView.setText("下载已暂停，可在任务列表中继续");
            if (wasActive) toast("已暂停");
        } else if ("deleted".equals(s.state)) {
            statusView.setTextColor(C_SUB);
            statusView.setText("下载任务已删除");
            if (wasActive) toast("已删除任务");
        } else if (s.finished) {
            statusView.setTextColor(0xFF7CE38B);
            statusView.setText("已保存：" + s.savedPath + "（最终大小 " + formatSize(s.savedSize) + "）");
            if (wasActive) toast("下载完成");
        } else if (s.cancelled) {
            statusView.setTextColor(C_SUB);
            statusView.setText("已取消下载");
            if (wasActive) toast("已取消");
        } else {
            statusView.setTextColor(0xFFFF6B6B);
            statusView.setText("下载失败：" + (s.error == null ? "未知错误" : s.error));
            if (wasActive) toast("下载失败");
        }
    }

    private void showTaskList() {
        DownloadCenter.get().init(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(round(C_CARD, 20, C_BORDER));
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.setElevation(dp(12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = tv("下载任务列表", 17, C_TEXT, true);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button close = mkBtn("✕", C_BTN);
        close.setTextSize(14);
        close.setContentDescription("关闭弹窗");
        close.setPadding(0, dp(4), 0, dp(4));
        reduceTaskButtonSpacing(close);
        header.addView(close, new LinearLayout.LayoutParams(dp(32), ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(header);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.topMargin = dp(12);
        panel.addView(scroll, scrollLp);

        taskListBox = box;
        taskScroll = scroll;
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(panel, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        taskDialog = dialog;
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                taskDialog = null;
                taskListBox = null;
                taskScroll = null;
                taskRows.clear();
                if (taskNameTip != null) { taskNameTip.dismiss(); taskNameTip = null; }
            }
        });
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
            }
        });
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            int height = Math.round(getResources().getDisplayMetrics().heightPixels * 0.5f);
            w.setLayout(width, height);
        }
        refreshTaskList();
    }

    private void refreshTaskList() {
        if (taskDialog == null || taskListBox == null || !taskDialog.isShowing()) return;
        List<DownloadCenter.TaskInfo> list = DownloadCenter.get().getTasks();
        if (!list.isEmpty() && applyTaskProgressOnly(list)) return;
        taskListBox.removeAllViews();
        taskListBox.setGravity(list.isEmpty() ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        taskRows.clear();
        if (list.isEmpty()) {
            TextView empty = tv("暂无下载任务\n解析视频后点击「一键下载」即可创建", 13, C_SUB, false);
            empty.setGravity(Gravity.CENTER);
            empty.setLineSpacing(dp(5), 1.0f);
            taskListBox.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            empty.setPadding(0, dp(18), 0, dp(18));
            return;
        }
        for (final DownloadCenter.TaskInfo t : list) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setBackground(round(C_INPUT, 14, C_BORDER));
            item.setPadding(dp(12), dp(8), dp(12), dp(8));
            String title = taskTitle(t);
            final TextView nameView = tv(title, 14, C_TEXT, true);
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            nameView.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showTaskNameTip(nameView, title);
                }
            });
            nameView.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    String link = t.pageUrl != null && !t.pageUrl.trim().isEmpty()
                            ? t.pageUrl.trim() : t.url;
                    if (link == null || link.trim().isEmpty()) return true;
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("原始链接", link.trim()));
                        toast("已复制原始链接");
                    }
                    return true;
                }
            });
            item.addView(nameView);
            int pct = taskPercent(t);
            int infoColor = taskInfoColor(t);
            TextView infoView = tv(taskInfoText(t), 12, infoColor, false);
            infoView.setPadding(0, dp(3), 0, dp(6));
            item.addView(infoView);
            if (DownloadCenter.STATE_DOWNLOADING.equals(t.state) && pct > 0) {
                ProgressBar pb = new ProgressBar(this, null,
                        android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                pb.setProgress(pct);
                pb.setProgressTintList(ColorStateList.valueOf(C_ACCENT));
                pb.setProgressBackgroundTintList(ColorStateList.valueOf(C_BORDER));
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
                plp.bottomMargin = dp(8);
                item.addView(pb, plp);
            }
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            int actionIndex = 0;
            Button play = mkBtn("播放", C_ACCENT);
            styleTaskActionButton(play);
            play.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    playTask(t);
                }
            });
            actions.addView(play, taskActionLp(actionIndex++));
            if (!DownloadCenter.STATE_COMPLETED.equals(t.state)) {
                Button concBtn = mkBtn("并发 " + t.concurrency, C_BTN);
                styleTaskActionButton(concBtn);
                concBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showTaskConcurrencyDialog(t);
                    }
                });
                actions.addView(concBtn, taskActionLp(actionIndex++));
            }
            if (DownloadCenter.STATE_DOWNLOADING.equals(t.state)
                    || DownloadCenter.STATE_QUEUED.equals(t.state)) {
                Button pause = mkBtn("暂停", C_BTN);
                styleTaskActionButton(pause);
                pause.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        DownloadCenter.get().pause(t.id);
                        scheduleTaskRefresh();
                    }
                });
                actions.addView(pause, taskActionLp(actionIndex++));
            } else if (DownloadCenter.STATE_PAUSED.equals(t.state)
                    || DownloadCenter.STATE_ERROR.equals(t.state)) {
                Button resume = mkBtn("继续", C_BTN);
                styleTaskActionButton(resume);
                resume.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        DownloadCenter.get().resume(MainActivity.this, t.id);
                        scheduleTaskRefresh();
                    }
                });
                actions.addView(resume, taskActionLp(actionIndex++));
            }
            Button del = mkBtn("删除", C_BTN);
            styleTaskActionButton(del);
            del.setTextColor(C_DANGER);
            del.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    confirmDeleteTask(t);
                }
            });
            actions.addView(del, taskActionLp(actionIndex++));
            item.addView(actions);
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            itemLp.bottomMargin = dp(8);
            taskListBox.addView(item, itemLp);
            TaskRow row = new TaskRow();
            row.id = t.id;
            row.index = taskRows.size();
            row.state = t.state;
            row.title = title;
            row.concurrency = t.concurrency;
            row.infoView = infoView;
            row.progressBar = null;
            for (int vi = 0; vi < item.getChildCount(); vi++) {
                View child = item.getChildAt(vi);
                if (child instanceof ProgressBar) { row.progressBar = (ProgressBar) child; break; }
            }
            taskRows.put(t.id, row);
        }
    }

    /** 任务集合、顺序和每个任务的状态都没变时，只更新进度文字和进度条，不重建整个列表。 */
    private boolean applyTaskProgressOnly(List<DownloadCenter.TaskInfo> list) {
        if (taskRows.size() != list.size()) return false;
        for (int i = 0; i < list.size(); i++) {
            DownloadCenter.TaskInfo t = list.get(i);
            TaskRow row = taskRows.get(t.id);
            if (row == null || row.index != i || !row.state.equals(t.state)
                    || row.concurrency != t.concurrency || !row.title.equals(taskTitle(t))) return false;
            int pct = taskPercent(t);
            boolean needBar = DownloadCenter.STATE_DOWNLOADING.equals(t.state) && pct > 0;
            if (needBar != (row.progressBar != null)) return false;
            row.infoView.setText(taskInfoText(t));
            if (row.progressBar != null) row.progressBar.setProgress(pct);
        }
        return true;
    }

    private String taskTitle(DownloadCenter.TaskInfo t) {
        String title = t.filename != null && !t.filename.trim().isEmpty()
                ? t.filename : t.suggestedName;
        if (title == null || title.trim().isEmpty()) title = t.url;
        return title;
    }

    private int taskPercent(DownloadCenter.TaskInfo t) {
        if (t.total <= 0 || !DownloadCenter.STATE_DOWNLOADING.equals(t.state)) return 0;
        return (int) (t.done * 100L / t.total);
    }

    private int taskInfoColor(DownloadCenter.TaskInfo t) {
        if (DownloadCenter.STATE_QUEUED.equals(t.state)) return C_DIM;
        if (DownloadCenter.STATE_DOWNLOADING.equals(t.state)) return UiTheme.CYAN;
        if (DownloadCenter.STATE_COMPLETED.equals(t.state)) return 0xFF7CE38B;
        if (DownloadCenter.STATE_ERROR.equals(t.state)) return C_DANGER;
        return C_SUB;
    }

    private String taskInfoText(DownloadCenter.TaskInfo t) {
        String info;
        if (DownloadCenter.STATE_QUEUED.equals(t.state)) info = "排队中";
        else if (DownloadCenter.STATE_DOWNLOADING.equals(t.state)) {
            if (t.total > 0) info = "下载中 " + t.done + "/" + t.total + "（" + taskPercent(t) + "%）";
            else info = "下载中 · " + (t.stage == null || t.stage.isEmpty() ? "准备中" : t.stage);
        } else if (DownloadCenter.STATE_PAUSED.equals(t.state)) {
            info = "已暂停" + (t.total > 0 ? "（" + t.done + "/" + t.total + "）" : "");
        } else if (DownloadCenter.STATE_COMPLETED.equals(t.state)) {
            info = "已完成";
        } else {
            info = "失败：" + (t.error == null || t.error.isEmpty() ? "未知错误" : t.error);
        }
        if (DownloadCenter.STATE_COMPLETED.equals(t.state) && t.savedSize > 0) {
            return info + " · 大小 " + formatSize(t.savedSize);
        }
        if (t.totalBytes > 0) return info + " · 约 " + formatSize(t.totalBytes);
        if (DownloadCenter.STATE_COMPLETED.equals(t.state)) return info + " · 大小未知";
        return info + " · 大小计算中";
    }

    private void playTask(final DownloadCenter.TaskInfo t) {
        if (t == null) return;
        Intent it = new Intent(this, PlayerActivity.class);
        String title = taskTitle(t);
        it.putExtra("title", title);
        if (DownloadCenter.STATE_COMPLETED.equals(t.state)
                && t.savedUri != null && !t.savedUri.isEmpty()) {
            it.putExtra("localUri", t.savedUri);
            startActivity(it);
            return;
        }
        String name = t.filename != null && !t.filename.trim().isEmpty()
                ? t.filename.trim() : t.suggestedName;
        if (name == null || name.trim().isEmpty()) name = title;
        it.putExtra("url", t.url);
        it.putExtra("name", name);
        it.putExtra("dir", t.directory == null || t.directory.trim().isEmpty() ? "Download/DSH-Go" : t.directory);
        it.putExtra("conc", t.concurrency);
        it.putExtra("pageUrl", t.pageUrl == null ? "" : t.pageUrl);
        it.putExtra("headers", new HashMap<String, String>(t.headers));
        startActivity(it);
    }

    private void styleTaskActionButton(Button b) {
        b.setTextSize(12);
        b.setPadding(0, dp(4), 0, dp(4));
        b.setSingleLine(true);
        reduceTaskButtonSpacing(b);
    }

    private void reduceTaskButtonSpacing(Button b) {
        // Reduce the actual space around the unchanged text by 20%, including
        // spare space imposed by the old 32dp minimum (not just padding).
        android.graphics.Paint.FontMetricsInt fm = b.getPaint().getFontMetricsInt();
        int textHeight = fm.bottom - fm.top;
        int oldHeight = Math.max(dp(32), textHeight + dp(8));
        int height = Math.round(textHeight + (oldHeight - textHeight) * 0.8f);
        b.setPadding(b.getPaddingLeft(), dp(3.2f), b.getPaddingRight(), dp(3.2f));
        b.setMinHeight(height);
        b.setMinimumHeight(height);
    }

    private LinearLayout.LayoutParams taskActionLp(int index) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (index > 0) lp.leftMargin = dp(4);
        return lp;
    }

    private void showTaskNameTip(final View anchor, final String text) {
        if (taskNameTip != null && taskNameTip.isShowing()) taskNameTip.dismiss();
        final TextView tip = new TextView(this);
        tip.setText(text == null ? "" : text);
        tip.setTextColor(C_TEXT);
        tip.setTextSize(12.5f);
        tip.setPadding(dp(10), dp(7), dp(10), dp(7));
        tip.setBackground(round(C_CARD, 10, C_BORDER));
        tip.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.78f));
        final PopupWindow popup = new PopupWindow(tip, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setTouchable(true);
        int maxW = (int) (getResources().getDisplayMetrics().widthPixels * 0.78f);
        tip.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int xoff = Math.max(0, (anchor.getWidth() - tip.getMeasuredWidth()) / 2);
        popup.showAsDropDown(anchor, xoff, -tip.getMeasuredHeight() - dp(4));
        taskNameTip = popup;
    }

    private void scheduleTaskRefresh() {
        if (taskRefreshPending) return;
        taskRefreshPending = true;
        main.postDelayed(taskRefreshRunnable, 200);
    }

    private void showTaskConcurrencyDialog(final DownloadCenter.TaskInfo task) {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(round(C_CARD, 18, C_BORDER));
        panel.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView title = tv("单任务并发", 16, C_TEXT, true);
        panel.addView(title);
        TextView sub = tv("只影响当前任务；正在下载时会从已有缓存继续。", 12, C_SUB, false);
        sub.setLineSpacing(dp(3), 1.0f);
        sub.setPadding(0, dp(6), 0, dp(8));
        panel.addView(sub);
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 3; col++) {
                final int value = CONC_OPTIONS[row * 3 + col];
                boolean sel = value == task.concurrency;
                Button b = mkBtn(String.valueOf(value), sel ? C_ACCENT : C_BTN);
                b.setTextColor(sel ? Color.WHITE : C_TEXT);
                b.setTextSize(13);
                b.setPadding(0, dp(4), 0, dp(4));
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        DownloadCenter.get().setConcurrency(task.id, value);
                        dialog.dismiss();
                        scheduleTaskRefresh();
                        toast("已设置该任务并发为 " + value);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.leftMargin = col == 0 ? 0 : dp(6);
                line.addView(b, lp);
            }
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lineLp.bottomMargin = dp(6);
            panel.addView(line, lineLp);
        }
        dialog.setContentView(panel);
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void confirmDeleteTask(final DownloadCenter.TaskInfo task) {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(round(C_CARD, 18, C_BORDER));
        panel.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView title = tv("删除任务", 16, C_TEXT, true);
        panel.addView(title);
        TextView msg = tv("删除该下载任务及其未完成的分片缓存？\n已合并完成的视频文件不会删除。", 13, C_SUB, false);
        msg.setLineSpacing(dp(4), 1.0f);
        msg.setPadding(0, dp(6), 0, dp(10));
        panel.addView(msg);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        Button cancel = mkBtn("取消", C_BTN);
        cancel.setTextSize(13);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(88), ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = dp(8);
        row.addView(cancel, clp);
        Button ok = mkBtn("删除", 0xFF9C3E59);
        ok.setTextSize(13);
        ok.setTextColor(Color.WHITE);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                DownloadCenter.get().delete(task.id);
                scheduleTaskRefresh();
            }
        });
        row.addView(ok, new LinearLayout.LayoutParams(dp(88), ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(row);
        dialog.setContentView(panel);
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private String formatSize(long size) {
        if (size >= 1024L * 1024L * 1024L) return String.format(Locale.US, "%.2f GB", size / 1073741824.0);
        if (size >= 1024L * 1024L) return String.format(Locale.US, "%.2f MB", size / 1048576.0);
        if (size >= 1024L) return String.format(Locale.US, "%.1f KB", size / 1024.0);
        return size + " B";
    }

    Dialog showUpdateDialog(String title, String versions, String message,
                            String later, String confirm, final Runnable action) {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(round(C_CARD, 18, C_BORDER));
        panel.setPadding(dp(16), dp(14), dp(16), dp(14));
        panel.addView(tv(title, 16, C_TEXT, true));
        if (versions != null) {
            TextView badge = tv(versions, 15, UiTheme.CYAN, true);
            badge.setPadding(0, dp(8), 0, 0);
            panel.addView(badge);
        }
        TextView msg = tv(message, 13, C_SUB, false);
        msg.setLineSpacing(dp(4), 1f);
        msg.setPadding(0, dp(6), 0, dp(12));
        panel.addView(msg);
        LinearLayout row = new LinearLayout(this);
        Button cancel = mkBtn(later, C_BTN);
        Button ok = mkBtn(confirm, C_ACCENT);
        cancel.setTextSize(13);
        ok.setTextSize(13);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                action.run();
            }
        });
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -2, 1);
        left.rightMargin = dp(8);
        row.addView(cancel, left);
        row.addView(ok, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(row);
        dialog.setContentView(panel);
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Math.min(dp(380), (int)(getResources().getDisplayMetrics().widthPixels * .88f)), -2);
        }
        return dialog;
    }
}
