package com.dsh.m3u8tool;

import android.app.Activity;
import android.content.Context;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 在后台线程调用：弹出一个 WebView 加载来源页面，等待页面重新产生 m3u8 请求。
 * 用于 Cloudflare / 人机验证 / JS 动态播放器页面：用户可以在弹窗里手动完成验证。
 */
public final class WebM3u8Refresh {
    private WebM3u8Refresh() {}

    public static final class Result {
        public String url;
        public String userAgent;
        public String cookie;
    }

    private static final Object LOCK = new Object();
    private static volatile WeakReference<Activity> foregroundRef = new WeakReference<Activity>(null);

    /** 主页面/播放页在 onResume/onPause 登记，供后台下载在 App 内复用任意可见页面刷新。 */
    public static void setForegroundActivity(Activity activity) {
        foregroundRef = new WeakReference<Activity>(activity);
    }

    public static void clearForegroundActivity(Activity activity) {
        if (foregroundRef.get() == activity) foregroundRef = new WeakReference<Activity>(null);
    }

    public static Activity getForegroundActivity() {
        Activity a = foregroundRef.get();
        if (a == null || a.isFinishing() || a.isDestroyed()) return null;
        return a;
    }

    /** 当前有可见页面时静默刷新；下载器传入的是 Application Context 时也能使用。 */
    public static Result loadNearby(Context context, String pageUrl, String currentUrl)
            throws IOException {
        Activity host = getForegroundActivity();
        if (host == null && context instanceof Activity) host = (Activity) context;
        if (host == null || host.isFinishing() || host.isDestroyed()) {
            throw new IOException("没有可用的前台页面，无法刷新播放地址");
        }
        return loadSilent(host, pageUrl, currentUrl);
    }

    public static Result load(final Activity activity, final String pageUrl, final String currentUrl)
            throws IOException {
        return load(activity, pageUrl, currentUrl, false);
    }

    /**
     * 静默刷新：把 WebView 以 1x1 透明方式挂在当前页面后面加载来源页，不弹任何窗口。
     * 适用于播放/下载过程中 token 过期，用户希望继续看视频而不是被弹窗打断。
     */
    public static Result loadSilent(final Activity activity, final String pageUrl, final String currentUrl)
            throws IOException {
        return load(activity, pageUrl, currentUrl, true);
    }

    private static Result load(final Activity activity, final String pageUrl, final String currentUrl,
                               final boolean silent) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IOException("不能在主线程刷新播放地址");
        }
        synchronized (LOCK) {
            final CountDownLatch latch = new CountDownLatch(1);
            final Result[] holder = new Result[1];
            final String[] error = new String[1];
            final Handler main = new Handler(Looper.getMainLooper());
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (activity.isFinishing()) {
                        error[0] = "页面已关闭";
                        latch.countDown();
                        return;
                    }
                    new Session(activity, pageUrl, currentUrl, latch, holder, error, silent).show();
                }
            });
            try {
                if (!latch.await(silent ? 35 : 70, TimeUnit.SECONDS)) {
                    throw new IOException("刷新播放地址超时");
                }
            } catch (InterruptedException e) {
                throw new IOException("已取消刷新播放地址");
            }
            if (holder[0] != null) return holder[0];
            throw new IOException(error[0] == null ? "未能刷新播放地址" : error[0]);
        }
    }

    private static final class Session {
        final Activity activity;
        final String pageUrl;
        final String currentUrl;
        final CountDownLatch latch;
        final Result[] holder;
        final String[] error;
        final boolean silent;
        final Handler handler = new Handler(Looper.getMainLooper());
        final AtomicBoolean done = new AtomicBoolean(false);
        final LinkedHashSet<String> hits = new LinkedHashSet<>();
        final WebView[] webRef = new WebView[1];
        ViewGroup silentParent;
        Dialog dialog;
        TextView label;
        String html = "";
        long startedAt;

        Session(Activity activity, String pageUrl, String currentUrl,
                CountDownLatch latch, Result[] holder, String[] error, boolean silent) {
            this.activity = activity;
            this.pageUrl = pageUrl;
            this.currentUrl = currentUrl;
            this.latch = latch;
            this.holder = holder;
            this.error = error;
            this.silent = silent;
        }

        void show() {
            try {
                final WebView wv = new WebView(activity);
                webRef[0] = wv;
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

                if (!silent) {
                    int pad = dp(12);
                    LinearLayout box = new LinearLayout(activity);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setBackground(UiTheme.surface(activity, UiTheme.CARD, 22, UiTheme.BORDER));
                    box.setPadding(pad, pad, pad, pad);

                    label = new TextView(activity);
                    label.setTextColor(UiTheme.TEXT);
                    label.setTextSize(13);
                    label.setText("播放地址已过期，正在刷新…\n如出现人机验证请手动完成，必要时点一下页面播放。");
                    box.addView(label, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    box.addView(wv, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

                    Button close = new Button(activity);
                    close.setText("取消刷新");
                    close.setTextSize(14);
                    close.setMinHeight(dp(32));
                    close.setMinimumHeight(dp(32));
                    close.setPadding(dp(8), dp(4), dp(8), dp(4));
                    close.setTextColor(UiTheme.TEXT);
                    close.setBackground(UiTheme.button(activity, UiTheme.BUTTON));
                    close.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            finish(null, "已取消刷新");
                        }
                    });
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    clp.topMargin = dp(8);
                    box.addView(close, clp);

                    dialog = new Dialog(activity);
                    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
                    dialog.setContentView(box);
                    dialog.setCanceledOnTouchOutside(false);
                    Window win = dialog.getWindow();
                    if (win != null) {
                        win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                        win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                                (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.86));
                        win.setGravity(Gravity.BOTTOM);
                    }
                    dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                        @Override
                        public void onDismiss(android.content.DialogInterface d) {
                            finish(null, "已取消刷新");
                        }
                    });
                }

                wv.setWebViewClient(new WebViewClient() {
                    @Override
                    public void onPageFinished(WebView view, String url) {
                        if (done.get()) return;
                        if (label != null) label.setText("页面已加载，正在刷新播放地址…");
                        poll(view);
                    }

                    @Override
                    public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                        try {
                            if (request != null && request.getUrl() != null) {
                                String ru = request.getUrl().toString();
                                if (ru.toLowerCase(Locale.US).contains("m3u8")) {
                                    synchronized (hits) {
                                        hits.add(ru);
                                    }
                                    final WebView v = webRef[0];
                                    if (v != null) {
                                        v.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                collect(true);
                                            }
                                        });
                                    }
                                }
                            }
                        } catch (Exception ignore) {}
                        return null;
                    }
                });
                if (silent) {
                    wv.setAlpha(0f);
                    wv.setFocusable(false);
                    wv.setFocusableInTouchMode(false);
                    wv.setClickable(false);
                    ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
                    silentParent = decor;
                    decor.addView(wv, new ViewGroup.LayoutParams(1, 1));
                } else if (dialog != null) {
                    dialog.show();
                }
                startedAt = System.currentTimeMillis();
                wv.loadUrl(pageUrl);
            } catch (Exception e) {
                finish(null, e.getMessage() == null ? "无法打开页面" : e.getMessage());
            }
        }

        void poll(final WebView view) {
            if (done.get()) return;
            if (System.currentTimeMillis() - startedAt > (silent ? 20000L : 45000L)) {
                finish(null, "刷新播放地址超时，请确认页面能正常打开");
                return;
            }
            collect(false);
            if (done.get()) return;
            view.evaluateJavascript(
                    "(function(){var p=[];try{performance.getEntriesByType('resource').forEach(function(r){p.push(r.name);});}catch(e){}"
                            + "return JSON.stringify({html:document.documentElement?document.documentElement.outerHTML:'',res:p});})()",
                    new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String raw) {
                            if (done.get()) return;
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
                                            if (ru.toLowerCase(Locale.US).contains("m3u8")) {
                                                synchronized (hits) {
                                                    hits.add(ru);
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (Exception ignore) {}
                            if (done.get()) return;
                            if (collect(false)) return;
                            view.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    poll(view);
                                }
                            }, 1500);
                        }
                    });
        }

        boolean collect(boolean fromIntercept) {
            if (done.get()) return true;
            WebView wv = webRef[0];
            String base = wv != null && wv.getUrl() != null ? wv.getUrl() : pageUrl;
            List<String> cands = new ArrayList<>();
            synchronized (hits) {
                for (String h : hits) {
                    if (h != null && !h.isEmpty() && !cands.contains(h)) cands.add(h);
                }
            }
            if (!cands.isEmpty()) {
                // 刷新是为了拿到新地址，排除当前正在使用的同一个完整 URL
                List<String> filtered = new ArrayList<String>();
                for (String u : cands) {
                    if (u != null && !u.equals(currentUrl.trim()) && !filtered.contains(u)) filtered.add(u);
                }
                cands = filtered;
            }
            if (!html.isEmpty()) {
                for (String u : M3u8Parser.extractM3u8(html, base)) {
                    if (!u.equals(currentUrl.trim()) && !cands.contains(u)) cands.add(u);
                }
            }
            String pick = M3u8Refresher.pickCandidate(cands, currentUrl);
            if (pick != null && M3u8Refresher.isRelated(pick, currentUrl)) {
                finish(pick, null);
                return true;
            }
            if (fromIntercept && pick == null) {
                if (label != null) label.setText("检测到视频地址，等待有效的 m3u8…");
            }
            return false;
        }

        void finish(String url, String err) {
            if (!done.compareAndSet(false, true)) return;
            Result r = null;
            if (url != null) {
                r = new Result();
                r.url = url;
                try {
                    WebView wv = webRef[0];
                    if (wv != null) {
                        r.userAgent = wv.getSettings().getUserAgentString();
                        String ck = CookieManager.getInstance().getCookie(pageUrl);
                        StringBuilder sb = new StringBuilder();
                        if (ck != null && !ck.isEmpty()) sb.append(ck);
                        String ck2 = CookieManager.getInstance().getCookie(url);
                        if (ck2 != null && !ck2.isEmpty()) {
                            if (sb.length() > 0) sb.append("; ");
                            sb.append(ck2);
                        }
                        r.cookie = sb.toString();
                    }
                } catch (Exception ignore) {}
                holder[0] = r;
            } else if (error[0] == null) {
                error[0] = err;
            }
            try {
                if (dialog != null) dialog.dismiss();
            } catch (Exception ignore) {}
            try {
                WebView wv = webRef[0];
                if (wv != null) {
                    if (silentParent != null) {
                        silentParent.removeView(wv);
                    }
                    wv.stopLoading();
                    wv.destroy();
                }
            } catch (Exception ignore) {}
            handler.removeCallbacksAndMessages(null);
            latch.countDown();
        }

        int dp(int v) {
            return (int) (activity.getResources().getDisplayMetrics().density * v + 0.5f);
        }
    }
}
