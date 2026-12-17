package com.dsh.m3u8tool;

import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 纯 Java 的 m3u8 播放列表解析：主列表选清晰度、媒体列表取分片与 AES-128 密钥。 */
public final class HlsParser {
    private HlsParser() {}

    public static final class Key {
        public String method;
        public String uri;
        public String ivHex;
    }

    public static final class Variant {
        public String url;
        public long bandwidth;
        public String resolution;
    }

    public static final class Segment {
        public String url;
        public long seq;
        public Key key;
        public String mapUrl;
        public Key mapKey;
        public double duration;
    }

    public static final class Media {
        public List<Segment> segments = new ArrayList<>();
        public boolean fmp4 = false;
        public boolean unsupported = false;
        public String unsupportedReason;
        public String playlistText;
        public String playlistUrl;
    }

    public static boolean isMaster(String text) {
        return text != null && text.contains("#EXT-X-STREAM-INF");
    }

    public static List<Variant> parseVariants(String text, String baseUrl) {
        List<Variant> list = new ArrayList<>();
        if (text == null) return list;
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue;
            Map<String, String> attrs = parseAttrs(line);
            String url = null;
            for (int j = i + 1; j < lines.length; j++) {
                String l = lines[j].trim();
                if (l.isEmpty() || l.startsWith("#")) continue;
                url = l;
                break;
            }
            if (url == null) continue;
            Variant v = new Variant();
            v.url = resolveChild(baseUrl, url);
            try {
                v.bandwidth = Long.parseLong(attrs.get("BANDWIDTH"));
            } catch (Exception e) {
                v.bandwidth = 0;
            }
            v.resolution = attrs.get("RESOLUTION");
            list.add(v);
        }
        return list;
    }

    public static Variant pickBestVariant(List<Variant> variants) {
        Variant best = null;
        if (variants == null) return null;
        for (Variant v : variants) {
            if (best == null) {
                best = v;
                continue;
            }
            long bh = resolutionHeight(best.resolution);
            long vh = resolutionHeight(v.resolution);
            if (v.bandwidth > best.bandwidth || (v.bandwidth == best.bandwidth && vh > bh)) {
                best = v;
            }
        }
        return best;
    }

    public static String describe(Variant v) {
        if (v == null) return "";
        StringBuilder sb = new StringBuilder();
        if (v.resolution != null && !v.resolution.isEmpty()) sb.append(v.resolution).append(" · ");
        if (v.bandwidth > 0) sb.append(Math.round(v.bandwidth / 1000.0)).append(" kbps");
        if (sb.length() == 0 || sb.toString().endsWith(" · ")) sb.append("默认");
        return sb.toString();
    }

    public static Media parseMedia(String text, String baseUrl) {
        Media m = new Media();
        if (text == null) {
            m.unsupported = true;
            m.unsupportedReason = "播放列表为空";
            return m;
        }
        m.playlistText = text;
        m.playlistUrl = baseUrl;
        String[] lines = text.split("\\r?\\n");
        long mediaSeq = 0;
        long index = 0;
        double duration = 0;
        Key key = null;
        String mapUrl = null;
        Key mapKey = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#")) {
                if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                    try {
                        mediaSeq = Long.parseLong(line.substring(line.indexOf(':') + 1).trim());
                    } catch (Exception ignore) {}
                } else if (line.startsWith("#EXTINF:")) {
                    try {
                        String d = line.substring(line.indexOf(':') + 1);
                        int comma = d.indexOf(',');
                        if (comma >= 0) d = d.substring(0, comma);
                        duration = Double.parseDouble(d.trim());
                    } catch (Exception ignore) {
                        duration = 0;
                    }
                } else if (line.startsWith("#EXT-X-KEY:")) {
                    Map<String, String> a = parseAttrs(line);
                    String method = a.get("METHOD");
                    if (method == null) continue;
                    method = method.toUpperCase();
                    if (method.equals("NONE")) {
                        key = null;
                    } else if (method.equals("AES-128")) {
                        Key k = new Key();
                        k.method = method;
                        String uri = a.get("URI");
                        k.uri = uri == null ? null : resolveChild(baseUrl, uri);
                        k.ivHex = a.get("IV");
                        key = k;
                    } else {
                        m.unsupported = true;
                        m.unsupportedReason = "不支持的加密方式: " + method;
                    }
                } else if (line.startsWith("#EXT-X-MAP:")) {
                    Map<String, String> a = parseAttrs(line);
                    String uri = a.get("URI");
                    if (uri != null) {
                        mapUrl = resolveChild(baseUrl, uri);
                        mapKey = key;
                        m.fmp4 = true;
                    }
                }
                continue;
            }
            Segment s = new Segment();
            s.url = resolveChild(baseUrl, line);
            s.seq = mediaSeq + index;
            s.key = key;
            s.mapUrl = mapUrl;
            s.mapKey = mapKey;
            s.duration = duration;
            duration = 0;
            m.segments.add(s);
            index++;
        }
        return m;
    }

    /**
     * 解析播放列表内的子地址（清晰度列表 / 分片 / 密钥 / init map）。
     * 播放列表 URL 带有时效查询参数（如 token、expires）时，相对子地址会丢掉这些参数；
     * 同源子地址补回基地址的查询串，避免分片与密钥请求 403。
     */
    static String resolveChild(String baseUrl, String ref) {
        String u = M3u8Parser.resolve(baseUrl, ref);
        if (u == null) return null;
        try {
            URL b = new URL(baseUrl);
            URL c = new URL(u);
            if (b.getQuery() != null && c.getQuery() == null
                    && b.getHost().equalsIgnoreCase(c.getHost())
                    && b.getPort() == c.getPort()) {
                return u + "?" + b.getQuery();
            }
        } catch (Exception ignore) {}
        return u;
    }

    public static Map<String, String> parseAttrs(String line) {
        Map<String, String> map = new HashMap<>();
        int idx = line.indexOf(':');
        if (idx < 0) return map;
        String s = line.substring(idx + 1);
        int i = 0;
        int n = s.length();
        while (i < n) {
            while (i < n && (s.charAt(i) == ',' || Character.isWhitespace(s.charAt(i)))) i++;
            if (i >= n) break;
            int eq = s.indexOf('=', i);
            if (eq < 0) break;
            String k = s.substring(i, eq).trim();
            int j = eq + 1;
            String v;
            if (j < n && s.charAt(j) == '"') {
                int end = s.indexOf('"', j + 1);
                if (end < 0) end = n;
                v = s.substring(j + 1, end);
                j = end + 1;
                while (j < n && s.charAt(j) != ',') j++;
            } else {
                int end = s.indexOf(',', j);
                if (end < 0) end = n;
                v = s.substring(j, end).trim();
                j = end;
            }
            map.put(k, v);
            i = j + 1;
        }
        return map;
    }

    private static long resolutionHeight(String res) {
        if (res == null) return 0;
        int x = res.toLowerCase().indexOf('x');
        if (x < 0) return 0;
        try {
            return Long.parseLong(res.substring(x + 1).trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
