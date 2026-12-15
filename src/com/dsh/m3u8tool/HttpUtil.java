package com.dsh.m3u8tool;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

/** 轻量 HTTP 工具：手动跟随重定向、记录 Cookie、处理 gzip。 */
public final class HttpUtil {
    private HttpUtil() {}

    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";

    public static final class Net {
        private final LinkedHashMap<String, String> cookies = new LinkedHashMap<>();

        public synchronized void addFromSetCookie(String header) {
            if (header == null) return;
            int semi = header.indexOf(';');
            String pair = semi >= 0 ? header.substring(0, semi) : header;
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = pair.substring(0, eq).trim();
                String v = pair.substring(eq + 1).trim();
                if (!k.isEmpty()) cookies.put(k, v);
            }
        }

        public synchronized void addFromCookieHeader(String header) {
            if (header == null) return;
            for (String part : header.split(";")) {
                addFromSetCookie(part.trim());
            }
        }

        public synchronized String cookieHeader() {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : cookies.entrySet()) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            return sb.toString();
        }
    }

    public static final class TextResult {
        public String body;
        public String finalUrl;
        public String contentType;
    }

    public static TextResult fetchText(String url, Map<String, String> headers, Net net) throws IOException {
        return fetchText(url, headers, net, null);
    }

    public static TextResult fetchText(String url, Map<String, String> headers, Net net,
                                       AtomicBoolean cancel) throws IOException {
        String[] meta = new String[3];
        byte[] data = request(url, headers, net, meta, cancel);
        TextResult r = new TextResult();
        r.finalUrl = meta[0];
        r.contentType = meta[1];
        r.body = decode(data, charsetFromContentType(meta[1]));
        return r;
    }

    public static byte[] fetchBytes(String url, Map<String, String> headers, Net net) throws IOException {
        return request(url, headers, net, new String[3], null);
    }

    /** 可取消下载：取消标志置位后会主动断开正在进行的连接，避免阻塞到 30 秒读超时。 */
    public static byte[] fetchBytes(String url, Map<String, String> headers, Net net,
                                    AtomicBoolean cancel) throws IOException {
        return request(url, headers, net, new String[3], cancel);
    }

    private static final ScheduledExecutorService CANCEL_WATCHER =
            Executors.newSingleThreadScheduledExecutor(new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "http-cancel");
                    t.setDaemon(true);
                    return t;
                }
            });

    /** 是否为鉴权失败（401/403），这类错误应刷新播放地址而不是原样重试。 */
    public static boolean isForbidden(Throwable e) {
        Throwable cur = e;
        while (cur != null) {
            String m = cur.getMessage();
            if (m != null && (m.startsWith("HTTP 401") || m.startsWith("HTTP 403"))) return true;
            cur = cur.getCause();
        }
        return false;
    }

    private static final String UA_ANDROID =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36";
    private static final String UA_MEDIA = "stagefright/1.2 (Linux;Android 13)";

    private static String[] userAgents(Map<String, String> headers) {
        java.util.ArrayList<String> list = new java.util.ArrayList<>();
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase("User-Agent")
                        && e.getValue() != null && !e.getValue().trim().isEmpty()) {
                    list.add(e.getValue().trim());
                }
            }
        }
        list.add(UA);
        list.add(UA_ANDROID);
        list.add(UA_MEDIA);
        java.util.LinkedHashSet<String> uniq = new java.util.LinkedHashSet<>(list);
        return uniq.toArray(new String[0]);
    }

    private static byte[] request(String url, Map<String, String> headers, Net net, String[] meta,
                                  final AtomicBoolean cancel) throws IOException {
        String current = url;
        final String[] uas = userAgents(headers);
        for (int hop = 0; hop < 6; hop++) {
            int lastCode = -1;
            for (int ui = 0; ui < uas.length; ui++) {
                HttpURLConnection c = null;
                ScheduledFuture<?> watcher = null;
                try {
                    if (cancel != null && cancel.get()) throw new IOException("已取消");
                    c = (HttpURLConnection) new URL(current).openConnection();
                    c.setInstanceFollowRedirects(false);
                    c.setConnectTimeout(12000);
                    c.setReadTimeout(30000);
                    c.setRequestMethod("GET");
                    if (cancel != null) {
                        final HttpURLConnection watchConn = c;
                        watcher = CANCEL_WATCHER.scheduleAtFixedRate(new Runnable() {
                            @Override public void run() {
                                if (cancel.get()) {
                                    try { watchConn.disconnect(); } catch (Throwable ignore) {}
                                }
                            }
                        }, 100, 100, TimeUnit.MILLISECONDS);
                    }
                    c.setRequestProperty("User-Agent", uas[ui]);
                    c.setRequestProperty("Accept", "*/*");
                    c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
                    c.setRequestProperty("Accept-Encoding", "gzip");
                    if (headers != null) {
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            if (e.getKey() == null || e.getValue() == null) continue;
                            String k = e.getKey();
                            if (k.equalsIgnoreCase("Host") || k.equalsIgnoreCase("Content-Length")
                                    || k.equalsIgnoreCase("User-Agent") || k.equalsIgnoreCase("Accept-Encoding")
                                    || k.equalsIgnoreCase("Cookie")) continue;
                            c.setRequestProperty(k, e.getValue());
                        }
                    }
                    if (net != null) {
                        String ck = net.cookieHeader();
                        if (!ck.isEmpty()) c.setRequestProperty("Cookie", ck);
                    }
                    if (headers != null) {
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            if (e.getKey() != null && e.getKey().equalsIgnoreCase("Cookie")
                                    && e.getValue() != null && !e.getValue().trim().isEmpty()) {
                                String existing = c.getRequestProperty("Cookie");
                                c.setRequestProperty("Cookie",
                                        existing == null || existing.isEmpty()
                                                ? e.getValue() : existing + "; " + e.getValue());
                            }
                        }
                    }
                    int code = c.getResponseCode();
                    lastCode = code;
                    if (net != null) {
                        Map<String, List<String>> hf = c.getHeaderFields();
                        if (hf != null) {
                            for (Map.Entry<String, List<String>> e : hf.entrySet()) {
                                if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie")
                                        && e.getValue() != null) {
                                    for (String v : e.getValue()) net.addFromSetCookie(v);
                                }
                            }
                        }
                    }
                    if (code == 403 && ui < uas.length - 1) {
                        continue;
                    }
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String loc = c.getHeaderField("Location");
                        if (loc == null) throw new IOException("重定向缺少地址");
                        current = M3u8Parser.resolve(current, loc);
                        break;
                    }
                    if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
                    long contentLength = c.getContentLengthLong();
                    InputStream raw = c.getInputStream();
                    CountingInputStream counted = new CountingInputStream(raw);
                    String enc = c.getContentEncoding();
                    boolean gzip = enc != null && enc.toLowerCase().contains("gzip");
                    InputStream in = gzip ? new GZIPInputStream(counted) : counted;
                    byte[] data = readAll(in, cancel);
                    in.close();
                    // 服务器声明了长度但连接提前结束：宁可在下载器里重试，也不能把残缺分片写入缓存
                    if (!gzip && contentLength >= 0 && counted.count != contentLength) {
                        throw new IOException("连接提前结束，数据不完整");
                    }
                    meta[0] = current;
                    meta[1] = c.getContentType();
                    return data;
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException(e.getMessage() == null ? e.toString() : e.getMessage());
                } finally {
                    if (watcher != null) watcher.cancel(false);
                    if (c != null) c.disconnect();
                }
            }
            if (lastCode == 301 || lastCode == 302 || lastCode == 303 || lastCode == 307 || lastCode == 308) {
                continue;
            }
            if (lastCode < 0) throw new IOException("请求失败");
            throw new IOException("HTTP " + lastCode);
        }
        throw new IOException("重定向次数过多");
    }

    private static byte[] readAll(InputStream in, AtomicBoolean cancel) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int r;
        while ((r = in.read(buf)) != -1) {
            if (cancel != null && cancel.get()) throw new IOException("已取消");
            if (r > 0) bos.write(buf, 0, r);
        }
        if (cancel != null && cancel.get()) throw new IOException("已取消");
        return bos.toByteArray();
    }

    private static final class CountingInputStream extends InputStream {
        final InputStream in;
        long count;

        CountingInputStream(InputStream in) {
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            int r = in.read();
            if (r >= 0) count++;
            return r;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int r = in.read(b, off, len);
            if (r > 0) count += r;
            return r;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private static Charset charsetFromContentType(String ct) {
        if (ct != null) {
            int i = ct.toLowerCase().indexOf("charset=");
            if (i >= 0) {
                String cs = ct.substring(i + 8).trim();
                int semi = cs.indexOf(';');
                if (semi >= 0) cs = cs.substring(0, semi);
                cs = cs.replace("\"", "").trim();
                try {
                    return Charset.forName(cs);
                } catch (Exception ignore) {}
            }
        }
        return Charset.forName("UTF-8");
    }

    private static String decode(byte[] data, Charset cs) {
        return new String(data, cs);
    }
}
