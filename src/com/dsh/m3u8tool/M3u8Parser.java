package com.dsh.m3u8tool;

import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 纯 Java 的页面解析工具：从网页 HTML 里提取 m3u8 地址。不依赖 Android，便于单元测试。 */
public final class M3u8Parser {
    private M3u8Parser() {}

    private static final Pattern FULL = Pattern.compile(
            "(?i)(?:https?:)?//[^\\s\"'<>\\\\()\\[\\]{}]+?\\.m3u8(?:\\?[^\\s\"'<>\\\\()\\[\\]{}]*)?");
    private static final Pattern REL = Pattern.compile(
            "(?i)(?:^|[\\s\"'=(,:])(/[^\\s\"'<>\\\\()\\[\\]{}]+?\\.m3u8(?:\\?[^\\s\"'<>\\\\()\\[\\]{}]*)?)");
    private static final Pattern REL2 = Pattern.compile(
            "(?i)(?:^|[\\s\"'=(,:])([A-Za-z0-9_\\-.][^\\s\"'<>\\\\()\\[\\]{}]*?\\.m3u8(?:\\?[^\\s\"'<>\\\\()\\[\\]{}]*)?)");

    public static String normalizeInput(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("//")) return "https:" + s;
        if (!s.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")) return "https://" + s;
        return s;
    }

    /** 去掉查询串和片段后的稳定地址，用于缓存/进度标识（token、expires 等会变化）。 */
    public static String stableUrl(String url) {
        if (url == null) return "";
        String s = url.trim();
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        return s;
    }

    /** 解析 m3u8 查询串里的过期时间，返回 Unix 秒；没有则返回 0。 */
    public static long expiresAt(String url) {
        String raw = queryParam(url, "expires");
        if (raw.isEmpty()) raw = queryParam(url, "expire");
        if (raw.isEmpty()) raw = queryParam(url, "expires_at");
        if (raw.isEmpty()) raw = queryParam(url, "expire_at");
        if (raw.isEmpty()) return 0;
        try {
            long v;
            if (raw.matches("\\d+")) v = Long.parseLong(raw);
            else v = (long) Double.parseDouble(raw);
            if (v > 1000000000000000L) v = v / 1000000L;
            else if (v > 100000000000L) v = v / 1000L;
            return v;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 地址是否将在 marginSeconds 秒内过期（没有 expires 参数时返回 false）。 */
    public static boolean isExpiring(String url, long marginSeconds) {
        long exp = expiresAt(url);
        if (exp <= 0) return false;
        return exp <= System.currentTimeMillis() / 1000L + marginSeconds;
    }

    public static String queryParam(String url, String name) {
        if (url == null || name == null) return "";
        int q = url.indexOf('?');
        if (q < 0) return "";
        String query = url.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) query = query.substring(0, hash);
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                k = URLDecoder.decode(k, "UTF-8");
                if (!k.equalsIgnoreCase(name)) continue;
                return URLDecoder.decode(v, "UTF-8");
            } catch (Exception e) {
                if (k.equalsIgnoreCase(name)) return v;
            }
        }
        return "";
    }

    public static String extractFirstUrl(String text) {
        if (text == null) return "";
        Matcher m = Pattern.compile("https?://\\S+").matcher(text);
        if (m.find()) return m.group();
        return text.trim();
    }

    public static boolean looksLikePlaylist(String text) {
        return text != null && text.trim().startsWith("#EXTM3U");
    }

    public static String unescape(String s) {
        if (s == null) return "";
        return s.replace("\\/", "/")
                .replace("\\u002F", "/").replace("\\u002f", "/")
                .replace("\\u0026", "&").replace("\\u003D", "=").replace("\\u003d", "=")
                .replace("&amp;", "&").replace("&#38;", "&").replace("&quot;", "\"")
                .replace("&#x2F;", "/").replace("&#x2f;", "/");
    }

    public static String resolve(String base, String ref) {
        if (ref == null) return null;
        String r = ref.trim();
        if (r.startsWith("http://") || r.startsWith("https://")) return r;
        if (r.startsWith("//")) {
            try {
                return new URL(base).getProtocol() + ":" + r;
            } catch (Exception e) {
                return "https:" + r;
            }
        }
        try {
            return new URL(new URL(base), r).toString();
        } catch (Exception e) {
            try {
                URL b = new URL(base);
                String origin = b.getProtocol() + "://" + b.getHost()
                        + (b.getPort() > 0 ? ":" + b.getPort() : "");
                if (r.startsWith("/")) return origin + r;
                String path = b.getPath();
                int slash = path.lastIndexOf('/');
                return origin + (slash >= 0 ? path.substring(0, slash + 1) : "/") + r;
            } catch (Exception e2) {
                return r;
            }
        }
    }

    public static List<String> extractM3u8(String content, String baseUrl) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        String s = unescape(content);
        Matcher m = FULL.matcher(s);
        while (m.find()) addCandidate(out, resolve(baseUrl, m.group()));
        m = REL.matcher(s);
        while (m.find()) addCandidate(out, resolve(baseUrl, m.group(1)));
        m = REL2.matcher(s);
        while (m.find()) {
            String g = m.group(1);
            if (g.startsWith("http")) continue;
            addCandidate(out, resolve(baseUrl, g));
        }
        return new ArrayList<>(out);
    }

    private static void addCandidate(Set<String> out, String url) {
        if (url == null) return;
        String u = url.trim();
        if (!(u.startsWith("http://") || u.startsWith("https://"))) return;
        while (u.endsWith(",") || u.endsWith(";") || u.endsWith(".")) {
            u = u.substring(0, u.length() - 1);
        }
        u = u.replace(" ", "%20");
        if (u.length() > 2000) return;
        out.add(u);
    }

    public static String extractTitle(String html) {
        if (html == null) return "";
        String best = "";
        Matcher og = Pattern.compile("(?is)<meta[^>]+(?:property|name)\\s*=\\s*[\"'](?:og:title|twitter:title|title)[\"'][^>]*>").matcher(html);
        while (og.find()) {
            String tag = og.group();
            Matcher c = Pattern.compile("(?is)content\\s*=\\s*[\"']([^\"']*)[\"']").matcher(tag);
            if (c.find()) {
                String t = cleanTitle(unescape(c.group(1)));
                if (isUsefulTitle(t)) { best = t; break; }
            }
        }
        if (best.isEmpty()) {
            Matcher h1 = Pattern.compile("(?is)<h1[^>]*>(.*?)</h1>").matcher(html);
            while (h1.find()) {
                String t = cleanTitle(unescape(h1.group(1)));
                if (isUsefulTitle(t)) { best = t; break; }
            }
        }
        if (best.isEmpty()) {
            Matcher m = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(html);
            if (m.find()) {
                String t = cleanTitle(unescape(m.group(1)));
                if (isUsefulTitle(t)) best = t;
            }
        }
        if (best.isEmpty()) {
            Matcher j = Pattern.compile("(?i)[\"'](?:video_?title|title|name)[\"']\\s*:\\s*[\"']([^\"']{4,120})[\"']").matcher(html);
            while (j.find()) {
                String t = cleanTitle(unescape(j.group(1)));
                if (isUsefulTitle(t)) { best = t; break; }
            }
        }
        return best;
    }

    private static String cleanTitle(String s) {
        if (s == null) return "";
        return s.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }

    /** 过滤 Cloudflare 等待页等无效标题。 */
    public static boolean isUsefulTitle(String t) {
        if (t == null) return false;
        String s = t.trim();
        if (s.length() < 2) return false;
        String l = s.toLowerCase();
        if (l.equals("请稍候") || l.equals("请稍候…") || l.equals("请稍候...") || l.equals("please wait")
                || l.contains("just a moment") || l.contains("attention required") || l.contains("checking your browser")
                || l.contains("cloudflare") || l.contains("loading") || l.equals("video") || l.equals("高清")
                || l.equals("在线播放") || l.equals("m3u8")) return false;
        return true;
    }

    /** 从页面 URL 的 slug 推导兜底标题，如 juq-911-chinese-subtitle。 */
    public static String fallbackTitleFromUrl(String url) {
        if (url == null) return "";
        try {
            URL u = new URL(url);
            String p = u.getPath();
            while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
            int s = p.lastIndexOf('/');
            String n = s >= 0 ? p.substring(s + 1) : p;
            n = n.replaceAll("(?i)\\.(html?|php|aspx?|jsp|m3u8)$", "");
            n = n.replace('-', ' ').replace('_', ' ').replaceAll("\\s+", " ").trim();
            if (n.length() > 60) n = n.substring(0, 60).trim();
            return n;
        } catch (Exception e) {
            return "";
        }
    }

    public static String safeFileName(String title) {
        String t = title == null ? "" : title;
        t = t.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", " ").replaceAll("\\s+", " ").trim();
        if (t.length() > 60) t = t.substring(0, 60).trim();
        return t;
    }

    public static String fileNameFromUrl(String url) {
        try {
            URL u = new URL(url);
            String p = u.getPath();
            int s = p.lastIndexOf('/');
            String n = s >= 0 ? p.substring(s + 1) : p;
            if (n.toLowerCase().endsWith(".m3u8")) n = n.substring(0, n.length() - 5);
            return n;
        } catch (Exception e) {
            return "";
        }
    }
}
