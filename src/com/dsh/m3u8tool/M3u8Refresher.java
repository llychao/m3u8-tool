package com.dsh.m3u8tool;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 当 m3u8 地址中的 token/expires 失效时，从原始播放页重新解析出新的 m3u8 地址。
 * 优先直接请求页面，遇到 Cloudflare / JS 动态页面时用透明 WebView 在后台静默加载，
 * 不弹窗打断播放；刷新过程全部在后台线程完成。
 * 播放器代理和下载器各持有一个实例，实例只在后台线程中刷新。
 */
public final class M3u8Refresher {
    private static final long SUCCESS_COOLDOWN_MS = 8000L;
    private static final long FAIL_COOLDOWN_MS = 4000L;
    private static final String URL_PREFS = "m3u8_refreshed_urls";

    private final Context context;
    private final String pageUrl;
    private final Map<String, String> headers;
    private final HttpUtil.Net net;
    private final String urlCacheKey;
    private String currentUrl;
    private long version;
    private long lastSuccessAt;
    private long lastFailAt;
    private String lastError = "";

    public M3u8Refresher(Context context, String pageUrl, String currentUrl,
            Map<String, String> headers, HttpUtil.Net net) {
        this.context = context;
        this.pageUrl = pageUrl == null ? "" : pageUrl.trim();
        this.currentUrl = currentUrl == null ? "" : currentUrl.trim();
        this.urlCacheKey = M3u8Parser.stableUrl(this.currentUrl);
        this.headers = headers == null ? new HashMap<String, String>() : headers;
        this.net = net == null ? new HttpUtil.Net() : net;
        String remembered = loadRemembered(context, urlCacheKey);
        if (remembered != null && !remembered.equals(this.currentUrl)
                && !M3u8Parser.isExpiring(remembered, 30)) {
            // 下载器或上次播放刷新出的可用地址直接复用，避免播放时再次等页面刷新。
            this.currentUrl = remembered;
            this.version = 1;
        }
        // 统一由 net 管理 Cookie，避免 headers 里的旧 Cookie 覆盖刷新后的 Cookie。
        Iterator<Map.Entry<String, String>> it = this.headers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> e = it.next();
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("Cookie")) {
                if (e.getValue() != null && !e.getValue().trim().isEmpty()) {
                    this.net.addFromCookieHeader(e.getValue());
                }
                it.remove();
            }
        }
    }

    public synchronized String getCurrentUrl() {
        return currentUrl;
    }

    public synchronized long getVersion() {
        return version;
    }

    public synchronized boolean canRefresh() {
        String low = pageUrl.toLowerCase(Locale.ROOT);
        return (low.startsWith("http://") || low.startsWith("https://")) && !low.contains(".m3u8");
    }

    public synchronized void setCurrentUrl(String url) {
        if (url == null) return;
        String u = url.trim();
        if (!u.isEmpty() && !u.equals(currentUrl)) {
            currentUrl = u;
            version++;
        }
    }

    public synchronized boolean shouldRefresh(String url, long marginSeconds) {
        return M3u8Parser.isExpiring(url, marginSeconds)
                || M3u8Parser.isExpiring(currentUrl, marginSeconds);
    }

    /**
     * 重新获取可用的 m3u8 地址。必须在后台线程调用；失败时抛出 IOException。
     * 成功返回的地址会更新 currentUrl 和 version。
     */
    public synchronized String refresh() throws IOException {
        if (!canRefresh()) {
            throw new IOException("没有可刷新的视频页面地址");
        }
        long now = System.currentTimeMillis();
        if (now - lastSuccessAt < SUCCESS_COOLDOWN_MS
                && !M3u8Parser.isExpiring(currentUrl, 5)) {
            return currentUrl;
        }
        if (now - lastFailAt < FAIL_COOLDOWN_MS) {
            throw new IOException(lastError.isEmpty() ? "刷新播放地址失败，请稍后重试" : lastError);
        }

        String fresh = null;
        String err = "";
        try {
            fresh = tryHttp();
            if (fresh == null) {
                WebM3u8Refresh.Result r =
                        WebM3u8Refresh.loadNearby(context, pageUrl, currentUrl);
                if (r != null && r.url != null && !r.url.isEmpty()) {
                    fresh = r.url;
                    applyWebResult(r);
                }
            }
        } catch (IOException e) {
            err = e.getMessage() == null ? "刷新播放地址失败" : e.getMessage();
        } catch (Exception e) {
            err = e.getMessage() == null ? "刷新播放地址失败" : e.getMessage();
        }

        if (fresh == null || fresh.trim().isEmpty()) {
            lastFailAt = System.currentTimeMillis();
            lastError = err.isEmpty() ? "未能从页面刷新到新的 m3u8 地址" : err;
            throw new IOException(lastError);
        }
        fresh = fresh.trim();
        if (!fresh.equals(currentUrl)) {
            currentUrl = fresh;
            version++;
            lastSuccessAt = System.currentTimeMillis();
            remember(context, urlCacheKey, fresh);
        } else {
            // 页面刷新回来还是同一个地址，下次失败时必须继续尝试，不能卡在冷却期
            lastSuccessAt = 0;
        }
        lastError = "";
        return fresh;
    }

    private static String loadRemembered(Context ctx, String key) {
        if (ctx == null || key == null || key.isEmpty()) return null;
        try {
            String v = ctx.getSharedPreferences(URL_PREFS, Context.MODE_PRIVATE)
                    .getString(key, "");
            return v == null || v.trim().isEmpty() ? null : v.trim();
        } catch (Exception e) {
            return null;
        }
    }

    private static void remember(Context ctx, String key, String url) {
        if (ctx == null || key == null || key.isEmpty() || url == null || url.isEmpty()) return;
        try {
            ctx.getSharedPreferences(URL_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(key, url).apply();
        } catch (Exception ignore) {}
    }

    private String tryHttp() {
        try {
            Map<String, String> ph = new HashMap<String, String>();
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (e.getKey().equalsIgnoreCase("Cookie")
                        || e.getKey().equalsIgnoreCase("Range")) continue;
                ph.put(e.getKey(), e.getValue());
            }
            ph.put("Referer", pageUrl);
            ph.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            HttpUtil.TextResult tr = HttpUtil.fetchText(pageUrl, ph, net);
            String finalUrl = tr.finalUrl == null || tr.finalUrl.isEmpty() ? pageUrl : tr.finalUrl;
            if (M3u8Parser.looksLikePlaylist(tr.body)
                    && (finalUrl.startsWith("http://") || finalUrl.startsWith("https://"))
                    && !M3u8Parser.isExpiring(finalUrl, 5)) {
                return finalUrl;
            }
            List<String> cands = M3u8Parser.extractM3u8(tr.body, finalUrl);
            String pick = pickCandidate(cands, currentUrl);
            if (pick != null && isRelated(pick, currentUrl) && !pick.equals(currentUrl)) return pick;
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private void applyWebResult(WebM3u8Refresh.Result r) {
        if (r.userAgent != null && !r.userAgent.trim().isEmpty()) {
            putHeader("User-Agent", r.userAgent.trim());
        }
        if (r.cookie != null && !r.cookie.trim().isEmpty()) {
            removeHeader("Cookie");
            net.addFromCookieHeader(r.cookie);
        }
    }

    private void putHeader(String name, String value) {
        String old = null;
        for (String k : headers.keySet()) {
            if (k != null && k.equalsIgnoreCase(name)) {
                old = k;
                break;
            }
        }
        if (old != null && !old.equals(name)) headers.remove(old);
        headers.put(name, value);
    }

    private void removeHeader(String name) {
        Iterator<Map.Entry<String, String>> it = headers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> e = it.next();
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) it.remove();
        }
    }

    /** 从多个候选中挑一个最像当前视频地址的（优先保留相同稳定地址，其次相同 vid / 目录）。 */
    public static String pickCandidate(List<String> cands, String current) {
        if (cands == null || cands.isEmpty()) return null;
        String curStable = M3u8Parser.stableUrl(current);
        String curVid = M3u8Parser.queryParam(current, "vid");
        String curDir = pathDir(current);
        String curHost = host(current);
        long now = System.currentTimeMillis() / 1000L;
        String best = null;
        long bestScore = -1;
        for (String c : cands) {
            if (c == null) continue;
            String u = c.trim();
            if (u.isEmpty()) continue;
            long exp = M3u8Parser.expiresAt(u);
            if (exp > 0 && exp <= now + 15) continue;
            long score = 0;
            if (!curStable.isEmpty() && curStable.equals(M3u8Parser.stableUrl(u))) score += 1000000L;
            String vid = M3u8Parser.queryParam(u, "vid");
            if (!curVid.isEmpty() && curVid.equals(vid)) score += 100000L;
            if (curDir.length() > 1 && curDir.equals(pathDir(u))) score += 10000L;
            if (!curHost.isEmpty() && curHost.equals(host(u))) score += 100L;
            if (!M3u8Parser.fileNameFromUrl(current).isEmpty()
                    && M3u8Parser.fileNameFromUrl(current).equals(M3u8Parser.fileNameFromUrl(u))) {
                score += 10L;
            }
            if (score > bestScore) {
                bestScore = score;
                best = u;
            }
        }
        return best;
    }

    /** 新地址是否看起来仍是同一个视频（避免页面广告里的 m3u8 被误选）。 */
    public static boolean isRelated(String candidate, String current) {
        if (candidate == null || current == null) return false;
        String cStable = M3u8Parser.stableUrl(candidate);
        String curStable = M3u8Parser.stableUrl(current);
        if (!cStable.isEmpty() && cStable.equals(curStable)) return true;
        String cVid = M3u8Parser.queryParam(candidate, "vid");
        String curVid = M3u8Parser.queryParam(current, "vid");
        if (!cVid.isEmpty() && cVid.equals(curVid)) return true;
        String cDir = pathDir(candidate);
        String curDir = pathDir(current);
        return cDir.length() > 1 && cDir.equals(curDir);
    }

    private static String pathDir(String url) {
        String s = M3u8Parser.stableUrl(url);
        if (s.isEmpty()) return "";
        try {
            String p = new URL(s).getPath();
            int i = p.lastIndexOf('/');
            return i >= 0 ? p.substring(0, i + 1) : "/";
        } catch (Exception e) {
            int i = s.lastIndexOf('/');
            return i >= 0 ? s.substring(0, i + 1) : "";
        }
    }

    private static String host(String url) {
        String s = M3u8Parser.stableUrl(url);
        if (s.isEmpty()) return "";
        try {
            return new URL(s).getHost();
        } catch (Exception e) {
            return "";
        }
    }
}
