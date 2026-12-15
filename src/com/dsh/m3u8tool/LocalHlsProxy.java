package com.dsh.m3u8tool;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** 本地 m3u8 播放代理：读取 SAF/文件分片，解密后通过 127.0.0.1 提供给系统播放器。 */
public final class LocalHlsProxy {
    private final Context ctx;
    private final Uri playlistUri;
    private final Uri treeUri;
    private final boolean docMode;
    private final boolean treeMode;
    private final String authority;
    private final String rootDocId;
    private final String initialUrl;
    private final HttpUtil.Net net = new HttpUtil.Net();
    private volatile List<HlsParser.Segment> segs = new ArrayList<>();
    private volatile boolean fmp4 = false;
    private volatile ServerSocket server;
    private volatile boolean stopped = false;
    private volatile String videoFingerprint;
    private String localUrl;
    private final ExecutorService handlers = Executors.newCachedThreadPool();

    public LocalHlsProxy(Context ctx, Uri playlistUri, Uri treeUri) {
        this.ctx = ctx.getApplicationContext();
        this.playlistUri = playlistUri;
        this.treeUri = treeUri;
        boolean content = "content".equals(playlistUri.getScheme());
        this.docMode = content;
        String auth = playlistUri.getAuthority();
        String root = null;
        boolean useTree = false;
        String initial;
        if (content) {
            String pd = docId(playlistUri);
            if (pd == null) throw new IllegalArgumentException("无法读取本地文件标识");
            if (treeUri != null) {
                String td = treeDocId(treeUri);
                if (td != null && pd.startsWith(td + "/")) {
                    root = td;
                    useTree = true;
                }
            }
            if (root == null) {
                root = parentDocId(pd);
                useTree = false;
            }
            String rel = relative(root, pd);
            if (rel == null || rel.isEmpty()) rel = lastSegment(pd);
            initial = "file:///local/" + rel;
        } else {
            initial = playlistUri.toString();
        }
        this.authority = auth;
        this.rootDocId = root;
        this.treeMode = useTree;
        this.initialUrl = initial;
    }

    private static String docId(Uri uri) {
        try { return DocumentsContract.getDocumentId(uri); } catch (Exception e) { return null; }
    }

    private static String treeDocId(Uri uri) {
        try { return DocumentsContract.getTreeDocumentId(uri); } catch (Exception e) { return null; }
    }

    private static String parentDocId(String id) {
        if (id == null) return null;
        int i = id.lastIndexOf('/');
        return i > 0 ? id.substring(0, i) : id;
    }

    private static String lastSegment(String id) {
        if (id == null) return "";
        int i = id.lastIndexOf('/');
        return i >= 0 ? id.substring(i + 1) : id;
    }

    private static String relative(String root, String id) {
        if (root == null || id == null) return null;
        if (id.equals(root)) return "";
        if (id.startsWith(root + "/")) return id.substring(root.length() + 1);
        return null;
    }

    public String getLocalUrl() { return localUrl; }
    public String getVideoFingerprint() { return videoFingerprint; }

    public void prepare() throws Exception {
        HlsParser.Media media = loadMedia();
        this.segs = media.segments;
        this.fmp4 = media.fmp4;
        this.videoFingerprint = fingerprint(media);
        startServer();
    }

    private HlsParser.Media loadMedia() throws Exception {
        String current = initialUrl;
        String text = readText(current);
        for (int depth = 0; depth < 4 && HlsParser.isMaster(text); depth++) {
            List<HlsParser.Variant> variants = HlsParser.parseVariants(text, current);
            HlsParser.Variant best = HlsParser.pickBestVariant(variants);
            if (best == null || best.url == null) throw new IOException("播放列表无可用清晰度");
            current = best.url;
            text = readText(current);
        }
        HlsParser.Media media = HlsParser.parseMedia(text, current);
        if (media.unsupported) throw new IOException(media.unsupportedReason == null ? "不支持的播放列表" : media.unsupportedReason);
        if (media.segments.isEmpty()) throw new IOException("本地 m3u8 中没有分片");
        return media;
    }

    private static String normalizeRel(String p) {
        if (p == null) return null;
        String[] parts = p.split("/");
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (out.isEmpty()) return null;
                out.remove(out.size() - 1);
            } else {
                out.add(part);
            }
        }
        if (out.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(out.get(i));
        }
        return sb.toString();
    }

    private static String virtualRel(String url) {
        if (url == null) return null;
        int end = url.length();
        int q = url.indexOf('?');
        if (q >= 0) end = Math.min(end, q);
        int f = url.indexOf('#');
        if (f >= 0) end = Math.min(end, f);
        String base = url.substring(0, end);
        String rel = null;
        if (base.startsWith("file:///local/")) rel = base.substring("file:///local/".length());
        else if (base.startsWith("file:/local/")) rel = base.substring("file:/local/".length());
        if (rel == null) return null;
        try { rel = Uri.decode(rel); } catch (Exception ignore) {}
        return normalizeRel(rel);
    }

    private Uri docUriForRel(String rel) {
        String doc = rootDocId + "/" + rel;
        if (treeMode) return DocumentsContract.buildDocumentUriUsingTree(treeUri, doc);
        return DocumentsContract.buildDocumentUri(authority, doc);
    }

    private byte[] readBytes(String url) throws IOException {
        if (url == null || url.trim().isEmpty()) throw new IOException("空的本地地址");
        Uri u = Uri.parse(url);
        String scheme = u.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            return HttpUtil.fetchBytes(url, new HashMap<String, String>(), net);
        }
        if ("content".equalsIgnoreCase(scheme)) {
            try (InputStream in = ctx.getContentResolver().openInputStream(u)) {
                if (in == null) throw new IOException("无法打开本地文件");
                return readAll(in);
            }
        }
        if ("file".equalsIgnoreCase(scheme)) {
            String rel = virtualRel(url);
            if (rel != null && docMode) {
                Uri d = docUriForRel(rel);
                try (InputStream in = ctx.getContentResolver().openInputStream(d)) {
                    if (in == null) throw new IOException("无法打开本地分片");
                    return readAll(in);
                }
            }
            File file = new File(u.getPath());
            try (InputStream in = new FileInputStream(file)) {
                return readAll(in);
            }
        }
        throw new IOException("不支持的本地地址: " + url);
    }

    private String readText(String url) throws IOException {
        byte[] b = readBytes(url);
        String s = new String(b, StandardCharsets.UTF_8);
        if (!s.isEmpty() && s.charAt(0) == '\uFEFF') s = s.substring(1);
        return s;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static String fingerprint(HlsParser.Media media) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (HlsParser.Segment s : media.segments) {
                md.update((s.url == null ? "" : s.url).getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update((s.mapUrl == null ? "" : s.mapUrl).getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(Double.toString(s.duration).getBytes(StandardCharsets.UTF_8));
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder("local:");
            for (byte x : d) sb.append(String.format(Locale.US, "%02x", x & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "local:" + media.segments.size();
        }
    }

    private void startServer() throws IOException {
        server = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        localUrl = "http://127.0.0.1:" + server.getLocalPort() + "/index.m3u8";
        Thread accept = new Thread(new Runnable() {
            @Override public void run() {
                while (!stopped) {
                    try {
                        final Socket s = server.accept();
                        handlers.execute(new Runnable() {
                            @Override public void run() { handle(s); }
                        });
                    } catch (Exception e) {
                        if (stopped) break;
                    }
                }
            }
        }, "local-hls-accept");
        accept.setDaemon(true);
        accept.start();
    }

    private void handle(final Socket socket) {
        try {
            socket.setSoTimeout(20000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            StringBuilder header = new StringBuilder();
            int c;
            while ((c = in.read()) != -1) {
                header.append((char) c);
                if (header.length() > 8192) break;
                int n = header.length();
                if (n >= 4 && header.charAt(n - 4) == '\r' && header.charAt(n - 3) == '\n'
                        && header.charAt(n - 2) == '\r' && header.charAt(n - 1) == '\n') break;
            }
            String first = header.toString().split("\r\n|\n")[0];
            String[] parts = first.split(" ");
            if (parts.length < 2) return;
            String path = parts[1];
            if (path.startsWith("/index.m3u8")) {
                byte[] body = buildPlaylist().getBytes(StandardCharsets.UTF_8);
                send(out, "application/vnd.apple.mpegurl", body);
            } else if (path.startsWith("/seg?")) {
                int idx = parseIndex(path);
                List<HlsParser.Segment> list = segs;
                if (idx < 0 || idx >= list.size()) { send(out, "text/plain", "bad".getBytes()); return; }
                HlsParser.Segment sg = list.get(idx);
                byte[] data = readBytes(sg.url);
                if (sg.key != null) data = decryptLocal(data, sg.key, sg.seq);
                send(out, fmp4 ? "video/mp4" : "video/mp2t", data);
            } else if (path.startsWith("/map?")) {
                int idx = parseIndex(path);
                List<HlsParser.Segment> list = segs;
                if (idx < 0 || idx >= list.size()) { send(out, "text/plain", "bad".getBytes()); return; }
                HlsParser.Segment sg = list.get(idx);
                String mu = sg.mapUrl;
                if (mu == null) { send(out, "text/plain", "no map".getBytes()); return; }
                byte[] data = readBytes(mu);
                if (sg.mapKey != null) data = decryptLocal(data, sg.mapKey, sg.seq);
                send(out, "video/mp4", data);
            } else {
                send(out, "text/plain", "not found".getBytes());
            }
        } catch (Exception ignore) {
        } finally {
            try { socket.close(); } catch (Exception ignore) {}
        }
    }

    private static int parseIndex(String path) {
        int q = path.indexOf('?');
        String query = q >= 0 ? path.substring(q + 1) : "";
        for (String kv : query.split("&")) {
            if (kv.startsWith("i=")) {
                try { return Integer.parseInt(kv.substring(2)); } catch (Exception e) { return -1; }
            }
        }
        return -1;
    }

    private String buildPlaylist() {
        List<HlsParser.Segment> list = segs;
        double max = 0;
        for (HlsParser.Segment s : list) if (s.duration > max) max = s.duration;
        long target = Math.max(1, (long) Math.ceil(max));
        StringBuilder sb = new StringBuilder();
        sb.append("#EXTM3U\n#EXT-X-VERSION:").append(fmp4 ? 7 : 3).append('\n');
        sb.append("#EXT-X-TARGETDURATION:").append(target).append('\n');
        sb.append("#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n");
        String base = localUrl.endsWith("index.m3u8") ? localUrl.substring(0, localUrl.length() - "index.m3u8".length()) : localUrl;
        String lastMap = null;
        for (int i = 0; i < list.size(); i++) {
            HlsParser.Segment s = list.get(i);
            if (s.mapUrl != null && !s.mapUrl.equals(lastMap)) {
                sb.append("#EXT-X-MAP:URI=\"").append(base).append("map?i=").append(i).append("\"\n");
                lastMap = s.mapUrl;
            }
            sb.append("#EXTINF:").append(String.format(Locale.US, "%.3f", s.duration > 0 ? s.duration : 4.0)).append(",\n");
            sb.append(base).append("seg?i=").append(i).append('\n');
        }
        sb.append("#EXT-X-ENDLIST\n");
        return sb.toString();
    }

    private byte[] decryptWithKeyBytes(byte[] data, HlsParser.Key key, long seq, byte[] kb) throws Exception {
        byte[] iv = ivOf(key.ivHex, seq);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(kb, "AES"), new IvParameterSpec(iv));
        return c.doFinal(data);
    }

    private byte[] decryptLocal(byte[] data, HlsParser.Key key, long seq) throws Exception {
        if (key == null || !"AES-128".equalsIgnoreCase(key.method)) return data;
        byte[] kb = readBytes(key.uri);
        return decryptWithKeyBytes(data, key, seq, kb);
    }

    private static byte[] ivOf(String ivHex, long seq) {
        byte[] iv = new byte[16];
        if (ivHex != null) {
            String h = ivHex.startsWith("0x") || ivHex.startsWith("0X") ? ivHex.substring(2) : ivHex;
            try {
                byte[] raw = new byte[h.length() / 2];
                for (int i = 0; i < raw.length; i++) {
                    raw[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
                }
                int off = 16 - raw.length;
                if (off >= 0) System.arraycopy(raw, 0, iv, off, raw.length);
                else System.arraycopy(raw, raw.length - 16, iv, 0, 16);
                return iv;
            } catch (Exception ignore) {}
        }
        for (int i = 15; i >= 8; i--) {
            iv[i] = (byte) (seq & 0xff);
            seq >>= 8;
        }
        return iv;
    }

    private static void send(OutputStream out, String type, byte[] body) throws IOException {
        String h = "HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    public void stop() {
        stopped = true;
        try { if (server != null) server.close(); } catch (Exception ignore) {}
        try { handlers.shutdownNow(); } catch (Exception ignore) {}
    }
}
