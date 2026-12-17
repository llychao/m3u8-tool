package com.dsh.m3u8tool;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地播放代理：把 m3u8 改写成本机地址交给系统播放器，
 * 分片由本类带请求头下载、解密后缓存到下载目录（与下载器共用），
 * 播放时按需取用，避免重复流量，也便于之后直接续传下载。
 */
public final class PlaybackProxy {
    private final Context ctx;
    private final String sourceUrl;
    private final String pageUrl;
    private final Map<String, String> headers;
    private final String relDir;
    private final String baseName;
    private final String cacheFolderRel;
    private final M3u8Refresher refresher;
    private final Object refreshLock = new Object();

    private ServerSocket server;
    private ExecutorService handlers;
    private ExecutorService prefetch;
    private final ConcurrentHashMap<Integer, Boolean> prefetching = new ConcurrentHashMap<Integer, Boolean>();
    private final Object prefetchWaitLock = new Object();
    private final Object roundLock = new Object();
    private PrefetchPlanner.Interval roundPlan;
    private int roundPlanTotal = -1;
    private int roundPlanPlay = -1;
    private volatile int playIndex = 0;
    private final java.util.concurrent.atomic.AtomicBoolean allCachedNotified = new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile CacheListener cacheListener;
    private Thread acceptThread;
    private volatile boolean stopped = false;
    private int port;
    private volatile List<HlsParser.Segment> segs = new ArrayList<>();
    private volatile String videoFingerprint;
    private SegCache cache;
    private final HttpUtil.Net net = new HttpUtil.Net();
    private final ConcurrentHashMap<String, byte[]> keyCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, byte[]> mapCache = new ConcurrentHashMap<>();

    public PlaybackProxy(Context ctx, String url, Map<String, String> headers,
                         String directory, String filename) {
        this(ctx, url, null, headers, directory, filename);
    }

    public PlaybackProxy(Context ctx, String url, String pageUrl, Map<String, String> headers,
                         String directory, String filename) {
        this.ctx = ctx;
        this.sourceUrl = url;
        this.pageUrl = pageUrl == null ? "" : pageUrl.trim();
        this.headers = headers == null ? new HashMap<String, String>() : headers;
        this.relDir = normalizeDir(directory);
        this.baseName = safeBase(filename);
        this.cacheFolderRel = relDir + "/" + baseName;
        this.refresher = new M3u8Refresher(ctx, this.pageUrl, url, this.headers, net);
    }

    /** 当前播放列表的分片缓存签名指纹；prepare() 之后可用。 */
    public String getVideoFingerprint() {
        return videoFingerprint;
    }

    public String getFolderPath() {
        return cacheFolderRel + "/";
    }

    /** 全部分片已缓存时回调（后台线程调用，调用方自行切回 UI 线程）。 */
    public interface CacheListener {
        void onAllCached();
    }

    public void setCacheListener(CacheListener listener) {
        this.cacheListener = listener;
    }

    public static final class CacheRanges {
        public final List<long[]> ranges;
        public final long totalMs;

        CacheRanges(List<long[]> ranges, long totalMs) {
            this.ranges = ranges;
            this.totalMs = totalMs;
        }
    }

    /** 已缓存的分片映射为合并后的时间区间，供播放页进度条上色。 */
    public CacheRanges getCachedRanges() {
        List<long[]> ranges = new ArrayList<long[]>();
        List<HlsParser.Segment> current = segs;
        SegCache c = cache;
        if (c == null || current == null || current.isEmpty()) return new CacheRanges(ranges, 0);
        Set<Integer> cached = c.cachedIndices(null);
        long t = 0;
        boolean open = false;
        long start = 0;
        long end = 0;
        for (int i = 0; i < current.size(); i++) {
            HlsParser.Segment s = current.get(i);
            long dur = Math.max(0, Math.round(s.duration * 1000));
            if (cached.contains(i) && dur > 0) {
                if (!open) {
                    start = t;
                    open = true;
                }
                t += dur;
                end = t;
            } else {
                if (open) {
                    ranges.add(new long[]{start, end});
                    open = false;
                }
                t += dur;
            }
        }
        if (open) ranges.add(new long[]{start, end});
        if (cached.size() >= current.size()) {
            boolean all = true;
            for (int i = 0; i < current.size(); i++) {
                if (!cached.contains(i)) { all = false; break; }
            }
            if (all) notifyAllCached();
        }
        return new CacheRanges(ranges, t);
    }

    private void notifyAllCached() {
        if (stopped || allCachedNotified.get()) return;
        CacheListener l = cacheListener;
        if (l == null) return;
        if (allCachedNotified.compareAndSet(false, true)) {
            try { l.onAllCached(); } catch (Exception ignore) {}
        }
    }

    private void checkAllCached() {
        if (stopped || allCachedNotified.get() || cache == null) return;
        List<HlsParser.Segment> current = segs;
        if (current == null || current.isEmpty()) return;
        Set<Integer> cached;
        try {
            cached = cache.cachedIndices(null);
        } catch (Exception e) {
            return;
        }
        if (cached.size() < current.size()) return;
        for (int i = 0; i < current.size(); i++) {
            if (!cached.contains(i)) return;
        }
        notifyAllCached();
    }

    private static String normalizeDir(String directory) {
        String d = directory == null ? "" : directory.trim().replace('\\', '/');
        while (d.startsWith("/")) d = d.substring(1);
        while (d.endsWith("/")) d = d.substring(0, d.length() - 1);
        int idx = d.indexOf("Download/");
        if (idx >= 0) d = d.substring(idx);
        if (d.isEmpty() || d.equalsIgnoreCase("Download")) d = "Download";
        else if (!d.startsWith("Download/")) d = "Download/" + d;
        return d;
    }

    private static String safeBase(String name) {
        String s = M3u8Parser.safeFileName(name);
        String low = s.toLowerCase(Locale.US);
        if (low.endsWith(".ts")) s = s.substring(0, s.length() - 3);
        else if (low.endsWith(".mp4")) s = s.substring(0, s.length() - 4);
        if (s.isEmpty()) {
            s = "m3u8_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        }
        return s;
    }

    private static String hashOf(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(16, b.length); i++) sb.append(String.format(Locale.US, "%02x", b[i]));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static String signature(List<HlsParser.Segment> segs) {
        StringBuilder sb = new StringBuilder();
        sb.append(segs.size());
        for (HlsParser.Segment s : segs) {
            sb.append('\n').append(M3u8Parser.stableUrl(s.url));
            if (s.key != null) sb.append('|').append(s.key.method).append('|')
                    .append(M3u8Parser.stableUrl(s.key.uri));
            if (s.mapUrl != null) sb.append('|').append(M3u8Parser.stableUrl(s.mapUrl));
        }
        return sb.toString();
    }

    /** 拉取并解析播放列表、写入缓存标记、启动本地 HTTP 服务。需在后台线程调用。 */
    public void prepare() throws IOException {
        // 优先使用下载器已保存的播放列表元数据，直接启动本地代理；只有不存在时才联网获取
        HlsParser.Media media = PlaylistMeta.load(ctx, cacheFolderRel);
        if (media == null) media = loadMediaWithRefresh();
        this.segs = media.segments;
        this.cache = new SegCache(ctx, relDir, baseName);

        String urlSig = SegmentCacheMeta.signature(segs);
        String contentFp = SegmentCacheMeta.contentFingerprint(segs);
        videoFingerprint = contentFp;
        // 与 HlsDownloader 使用同一内容指纹标记，token 刷新后也能复用已下载分片
        if (!SegmentCacheMeta.matches(ctx, cacheFolderRel, contentFp, urlSig,
                M3u8Parser.stableUrl(sourceUrl))) {
            try {
                // 只重置完成记录，绝不删除分片文件，避免误删正在下载的数据
                SegmentCacheMeta.write(ctx, cacheFolderRel, contentFp, urlSig);
            } catch (Exception ignore) {
                // 缓存不可用时仍允许直接播放
            }
        }
        PlaylistMeta.save(ctx, cacheFolderRel, media);
        try {
            cache.ensureDir();
        } catch (Exception ignore) {}

        server = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        handlers = Executors.newCachedThreadPool();
        // 4 个预取线程：2 个近端按播放位置向后顺序领取；2 个远端按
        // [当前播放后的第一个未缓存片, 下一个未缓存片] 的四分之一位置领取。
        // 全部线程共享 prefetching 原子抢占，遇到已缓存/正在下载的会自动跳过。
        prefetch = Executors.newFixedThreadPool(4);
        for (int w = 0; w < 2; w++) {
            try {
                prefetch.execute(new Runnable() {
                    @Override
                    public void run() {
                        runNearPrefetch();
                    }
                });
            } catch (Exception ignore) {}
        }
        for (int w = 0; w < 2; w++) {
            try {
                prefetch.execute(new Runnable() {
                    @Override
                    public void run() {
                        runIntervalPrefetch();
                    }
                });
            } catch (Exception ignore) {}
        }
        checkAllCached();
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!stopped) {
                    try {
                        final Socket s = server.accept();
                        handlers.execute(new Runnable() {
                            @Override
                            public void run() {
                                handle(s);
                            }
                        });
                    } catch (Exception e) {
                        if (stopped) return;
                    }
                }
            }
        }, "play-proxy-accept");
        acceptThread.start();
    }

    public String getLocalUrl() {
        return "http://127.0.0.1:" + port + "/index.m3u8";
    }

    public void stop() {
        stopped = true;
        try {
            if (server != null) server.close();
        } catch (Exception ignore) {}
        try {
            if (handlers != null) handlers.shutdownNow();
        } catch (Exception ignore) {}
        try {
            if (prefetch != null) prefetch.shutdownNow();
        } catch (Exception ignore) {}
        try {
            if (acceptThread != null) acceptThread.interrupt();
        } catch (Exception ignore) {}
    }

    private HlsParser.Media fetchMediaFromTop(String top) throws IOException {
        String playlistUrl = top;
        String text = fetchText(playlistUrl, 4);
        for (int depth = 0; depth < 4 && HlsParser.isMaster(text); depth++) {
            List<HlsParser.Variant> variants = HlsParser.parseVariants(text, playlistUrl);
            HlsParser.Variant best = HlsParser.pickBestVariant(variants);
            if (best == null || best.url == null) break;
            playlistUrl = best.url;
            text = fetchText(playlistUrl, 4);
        }
        HlsParser.Media media = HlsParser.parseMedia(text, playlistUrl);
        if (media.unsupported) {
            throw new IOException(media.unsupportedReason != null ? media.unsupportedReason : "不支持的播放列表");
        }
        if (media.segments.isEmpty()) throw new IOException("未找到视频分片（可能是直播流或格式不受支持）");
        return media;
    }

    private HlsParser.Media loadMediaWithRefresh() throws IOException {
        IOException last = null;
        for (int round = 0; round < 4; round++) {
            String top = refresher.getCurrentUrl();
            if (round == 0 && refresher.canRefresh() && refresher.shouldRefresh(top, 30)) {
                try {
                    refresher.refresh();
                } catch (IOException re) {
                    last = re;
                }
                top = refresher.getCurrentUrl();
            }
            try {
                return fetchMediaFromTop(top);
            } catch (IOException e) {
                last = e;
                boolean retryable = HttpUtil.isForbidden(e) || M3u8Parser.isExpiring(top, 5);
                if (!retryable || !refresher.canRefresh() || round >= 3) throw e;
                try {
                    refresher.refresh();
                } catch (IOException re) {
                    last = re;
                    break;
                }
            }
        }
        throw last == null ? new IOException("加载播放列表失败") : last;
    }

    private static boolean compatible(List<HlsParser.Segment> oldList,
                                      List<HlsParser.Segment> newList) {
        if (oldList == null || newList == null || oldList.size() != newList.size()) return false;
        for (int i = 0; i < oldList.size(); i++) {
            if (Math.abs(oldList.get(i).duration - newList.get(i).duration) > 0.5) return false;
        }
        return true;
    }

    private void refreshSegments() throws IOException {
        synchronized (refreshLock) {
            if (!refresher.canRefresh()) throw new IOException("播放地址已过期，且没有可刷新的页面");
            IOException last = null;
            for (int round = 0; round < 2; round++) {
                try {
                    refresher.refresh();
                    HlsParser.Media media = fetchMediaFromTop(refresher.getCurrentUrl());
                    List<HlsParser.Segment> oldList = segs;
                    if (!compatible(oldList, media.segments)) {
                        throw new IOException("视频播放列表已变化，请重新进入播放");
                    }
                    segs = media.segments;
                    PlaylistMeta.save(ctx, cacheFolderRel, media);
                    keyCache.clear();
                    mapCache.clear();
                    return;
                } catch (IOException e) {
                    last = e;
                    if (round == 0 && HttpUtil.isForbidden(e)) continue;
                    throw e;
                }
            }
            throw last == null ? new IOException("刷新播放地址失败") : last;
        }
    }

    private HlsParser.Segment segmentAt(int i) throws IOException {
        List<HlsParser.Segment> current = segs;
        if (i < 0 || i >= current.size()) throw new IOException("视频分片索引已变化，请重新进入播放");
        return current.get(i);
    }

    private String fetchText(String url, int attempts) throws IOException {
        IOException last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                HttpUtil.TextResult r = HttpUtil.fetchText(url, headers, net);
                return r.body;
            } catch (IOException e) {
                last = e;
                if (HttpUtil.isForbidden(e)) throw e;
                try {
                    Thread.sleep(600L * (i + 1));
                } catch (InterruptedException ie) {
                    throw new IOException("已取消");
                }
            }
        }
        throw last == null ? new IOException("加载播放列表失败") : last;
    }

    private byte[] fetchBytes(String url) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 8; attempt++) {
            try {
                return HttpUtil.fetchBytes(url, headers, net);
            } catch (IOException e) {
                last = e;
                if (HttpUtil.isForbidden(e)) throw e;
                String m = e.getMessage() == null ? "" : e.getMessage();
                boolean reset = m.contains("reset") || m.contains("closed") || m.contains("timed out")
                        || m.contains("EOF") || m.contains("aborted");
                long wait = reset ? 800L * (attempt + 1) : 300L * (attempt + 1);
                wait = Math.min(wait, 6000L);
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException ie) {
                    throw new IOException("已取消");
                }
            }
        }
        throw last == null ? new IOException("下载分片失败") : last;
    }

    private String buildPlaylist() {
        List<HlsParser.Segment> current = segs;
        StringBuilder sb = new StringBuilder();
        boolean fmp4 = false;
        for (HlsParser.Segment s : current) {
            if (s.mapUrl != null) {
                fmp4 = true;
                break;
            }
        }
        sb.append("#EXTM3U\n#EXT-X-VERSION:").append(fmp4 ? 7 : 3)
                .append("\n#EXT-X-PLAYLIST-TYPE:VOD\n");
        double maxDur = 1;
        for (HlsParser.Segment s : current) {
            double d = s.duration > 0 ? s.duration : 4.0;
            if (d > maxDur) maxDur = d;
        }
        int target = (int) Math.ceil(maxDur);
        if (target < 1) target = 1;
        sb.append("#EXT-X-TARGETDURATION:").append(target).append('\n');
        sb.append("#EXT-X-MEDIA-SEQUENCE:0\n");
        String base = "http://127.0.0.1:" + port;
        boolean mapAdded = false;
        for (int i = 0; i < current.size(); i++) {
            HlsParser.Segment s = current.get(i);
            if (s.mapUrl != null && !mapAdded) {
                sb.append("#EXT-X-MAP:URI=\"").append(base).append("/map?i=").append(i).append("\"\n");
                mapAdded = true;
            }
            double d = s.duration > 0 ? s.duration : 4.0;
            sb.append("#EXTINF:").append(String.format(Locale.US, "%.3f", d)).append(",\n");
            sb.append(base).append("/seg?i=").append(i).append('\n');
        }
        sb.append("#EXT-X-ENDLIST\n");
        return sb.toString();
    }

    private void handle(Socket sock) {
        try {
            sock.setSoTimeout(30000);
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), "UTF-8"));
            String line = in.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            boolean head = parts[0].equalsIgnoreCase("HEAD");
            String target = parts[1];
            String h;
            while ((h = in.readLine()) != null && !h.isEmpty()) {
            }
            if (target.startsWith("/index.m3u8")) {
                byte[] body = buildPlaylist().getBytes("UTF-8");
                send(sock.getOutputStream(), "application/vnd.apple.mpegurl", body, head);
                return;
            }
            if (target.startsWith("/seg?i=")) {
                int i = parseIndex(target);
                if (i < 0 || i >= segs.size()) {
                    sendError(sock.getOutputStream(), "404 Not Found");
                    return;
                }
                byte[] body = loadSegment(i);
                send(sock.getOutputStream(), "video/mp2t", body, head);
                return;
            }
            if (target.startsWith("/map?i=")) {
                int i = parseIndex(target);
                if (i < 0 || i >= segs.size() || segs.get(i).mapUrl == null) {
                    sendError(sock.getOutputStream(), "404 Not Found");
                    return;
                }
                byte[] body = loadMap(i);
                send(sock.getOutputStream(), "video/mp4", body, head);
                return;
            }
            sendError(sock.getOutputStream(), "404 Not Found");
        } catch (Exception ignore) {
        } finally {
            try {
                sock.close();
            } catch (Exception ignore) {}
        }
    }

    private int parseIndex(String target) {
        try {
            int q = target.indexOf("i=");
            if (q < 0) return -1;
            String v = target.substring(q + 2);
            int amp = v.indexOf('&');
            if (amp >= 0) v = v.substring(0, amp);
            return Integer.parseInt(v.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private void send(OutputStream out, String ctype, byte[] body, boolean head) throws IOException {
        String hdr = "HTTP/1.1 200 OK\r\nContent-Type: " + ctype + "\r\nContent-Length: "
                + body.length + "\r\nConnection: close\r\nCache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n\r\n";
        out.write(hdr.getBytes("UTF-8"));
        if (!head) out.write(body);
        out.flush();
    }

    private void sendError(OutputStream out, String status) throws IOException {
        String hdr = "HTTP/1.1 " + status + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        out.write(hdr.getBytes("UTF-8"));
        out.flush();
    }

    private byte[] loadSegment(int i) throws IOException {
        return loadSegment(i, true);
    }

    private byte[] loadSegment(int i, boolean allowPrefetch) throws IOException {
        if (allowPrefetch) {
            playIndex = i;
            wakePrefetch();
        }
        Object lock = SegmentCacheMeta.segmentLock(cacheFolderRel, i);
        synchronized (lock) {
            try {
                if (cache.has(i)) {
                    byte[] cached = readAll(cache.open(i));
                    if (allowPrefetch) wakePrefetch();
                    return cached;
                }
            } catch (Exception ignore) {}
            IOException last = null;
            int attempts = refresher.canRefresh() ? 4 : 1;
            for (int attempt = 0; attempt < attempts; attempt++) {
                HlsParser.Segment seg = segmentAt(i);
                try {
                    if (refresher.canRefresh() && (M3u8Parser.isExpiring(seg.url, 15)
                            || (seg.key != null && M3u8Parser.isExpiring(seg.key.uri, 15))
                            || (seg.mapUrl != null && M3u8Parser.isExpiring(seg.mapUrl, 15)))) {
                        refreshSegments();
                        seg = segmentAt(i);
                    }
                    byte[] data = fetchBytes(seg.url);
                    if (seg.key != null && "AES-128".equalsIgnoreCase(seg.key.method)) {
                        byte[] k = getKey(seg.key.uri);
                        data = decrypt(data, k, ivOf(seg.key, seg.seq));
                    }
                    try {
                        cache.put(i, data);
                    } catch (Exception ignore) {}
                    wakePrefetch();
                    return data;
                } catch (IOException e) {
                    last = e;
                    boolean retryable = HttpUtil.isForbidden(e)
                            || M3u8Parser.isExpiring(seg.url, 5);
                    if (!retryable || !refresher.canRefresh() || attempt >= attempts - 1) throw e;
                    refreshSegments();
                }
            }
            throw last == null ? new IOException("下载分片失败") : last;
        }
    }

    private Set<Integer> cachedSnapshot(SegCache c) {
        try {
            return c == null ? null : c.cachedIndices(null);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean[] toBool(int total, Set<Integer> cached) {
        boolean[] b = new boolean[total];
        if (cached != null) {
            for (Integer v : cached) {
                if (v != null && v >= 0 && v < total) b[v] = true;
            }
        }
        return b;
    }

    private boolean allCached(int total, Set<Integer> cached) {
        if (cached == null) return false;
        for (int i = 0; i < total; i++) if (!cached.contains(i)) return false;
        return true;
    }

    /** 从 [from,to] 顺序找第一个未缓存且未被预取领取的索引；领不到返回 -1。 */
    private int claimRange(int from, int to, Set<Integer> cached) {
        if (from < 0) from = 0;
        if (to >= segs.size()) to = segs.size() - 1;
        for (int i = from; i <= to; i++) {
            if (cached != null && cached.contains(i)) continue;
            if (prefetching.putIfAbsent(i, Boolean.TRUE) == null) return i;
        }
        return -1;
    }

    private int claimNear(int total, Set<Integer> cached) {
        int p = playIndex;
        if (p < 0 || p >= total) p = 0;
        for (int off = 1; off < total; off++) {
            int idx = (p + off) % total;
            if (cached != null && cached.contains(idx)) continue;
            if (prefetching.putIfAbsent(idx, Boolean.TRUE) == null) return idx;
        }
        return -1;
    }

    private boolean prefetchOne(int idx) {
        try {
            if (cache != null && !cache.has(idx)) loadSegment(idx, false);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            prefetching.remove(idx);
            wakePrefetch();
        }
    }

    private void wakePrefetch() {
        synchronized (prefetchWaitLock) {
            prefetchWaitLock.notifyAll();
        }
    }

    private void awaitPrefetch(long ms) {
        synchronized (prefetchWaitLock) {
            try {
                prefetchWaitLock.wait(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 近端 2 个线程：从当前播放分片之后顺序领取，优先覆盖紧接着的 5 片；
     * 已缓存/已在预取中的会跳过并继续向后，绕回前面，直到全部分片缓存完成。
     */
    private void runNearPrefetch() {
        while (!stopped && !Thread.currentThread().isInterrupted()) {
            try {
                List<HlsParser.Segment> current = segs;
                SegCache c = cache;
                if (c == null || current == null || current.isEmpty()) {
                    awaitPrefetch(500);
                    continue;
                }
                int total = current.size();
                Set<Integer> cached = cachedSnapshot(c);
                if (cached == null) {
                    awaitPrefetch(500);
                    continue;
                }
                if (allCached(total, cached)) {
                    checkAllCached();
                    return;
                }
                PrefetchPlanner.Interval iv = getRoundPlan(total, cached);
                if (iv == null) {
                    checkAllCached();
                    awaitPrefetch(300);
                    continue;
                }
                int idx = claimRange(iv.start, iv.far, cached);
                if (idx < 0) {
                    awaitPrefetch(250);
                    continue;
                }
                boolean ok = prefetchOne(idx);
                if (!ok) {
                    try { Thread.sleep(800); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            } catch (Throwable t) {
                awaitPrefetch(500);
            }
        }
    }

    private boolean rangeFullyCached(int from, int to, Set<Integer> cached) {
        if (cached == null) return false;
        for (int i = from; i <= to; i++) if (!cached.contains(i)) return false;
        return true;
    }

    /**
     * 共享当前轮次区间 [s, f]（s=第一个未缓存分片，f=s+连续未缓存段长度/4）。
     * 只有该区间全部缓存、播放位置/分片数变化时才重新计算下一轮。
     */
    private PrefetchPlanner.Interval getRoundPlan(int total, Set<Integer> cached) {
        synchronized (roundLock) {
            int p = playIndex;
            if (roundPlan != null && roundPlanTotal == total && roundPlanPlay == p
                    && !rangeFullyCached(roundPlan.start, roundPlan.far, cached)) {
                return roundPlan;
            }
            boolean[] flags = toBool(total, cached);
            roundPlan = PrefetchPlanner.plan(p, total, flags);
            roundPlanTotal = total;
            roundPlanPlay = p;
            return roundPlan;
        }
    }

    /** 远端 2 个线程：每轮从四分之一位置 f 向 s 方向领取，和近端在区间内原子抢占。 */
    private void runIntervalPrefetch() {
        while (!stopped && !Thread.currentThread().isInterrupted()) {
            try {
                List<HlsParser.Segment> current = segs;
                SegCache c = cache;
                if (c == null || current == null || current.isEmpty()) {
                    awaitPrefetch(500);
                    continue;
                }
                int total = current.size();
                Set<Integer> cached = cachedSnapshot(c);
                if (cached == null) {
                    awaitPrefetch(500);
                    continue;
                }
                if (allCached(total, cached)) {
                    checkAllCached();
                    return;
                }
                PrefetchPlanner.Interval iv = getRoundPlan(total, cached);
                if (iv == null) {
                    checkAllCached();
                    awaitPrefetch(300);
                    continue;
                }
                int idx = claimRangeBackward(iv.far, iv.start, cached);
                if (idx < 0) {
                    awaitPrefetch(250);
                    continue;
                }
                boolean ok = prefetchOne(idx);
                if (!ok) {
                    try { Thread.sleep(800); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            } catch (Throwable t) {
                awaitPrefetch(500);
            }
        }
    }

    private int claimRangeBackward(int from, int to, Set<Integer> cached) {
        if (to < 0) to = 0;
        if (from >= segs.size()) from = segs.size() - 1;
        for (int i = from; i >= to; i--) {
            if (cached != null && cached.contains(i)) continue;
            if (prefetching.putIfAbsent(i, Boolean.TRUE) == null) return i;
        }
        return -1;
    }

    private byte[] loadMap(int i) throws IOException {
        IOException last = null;
        int attempts = refresher.canRefresh() ? 4 : 1;
        for (int attempt = 0; attempt < attempts; attempt++) {
            HlsParser.Segment seg = segmentAt(i);
            try {
                if (refresher.canRefresh() && seg.mapUrl != null
                        && (M3u8Parser.isExpiring(seg.mapUrl, 15)
                        || (seg.mapKey != null && M3u8Parser.isExpiring(seg.mapKey.uri, 15)))) {
                    refreshSegments();
                    seg = segmentAt(i);
                }
                String mu = seg.mapUrl;
                if (mu == null) throw new IOException("缺少初始化分片");
                byte[] m = mapCache.get(mu);
                if (m != null) return m;
                byte[] data = fetchBytes(mu);
                if (seg.mapKey != null && "AES-128".equalsIgnoreCase(seg.mapKey.method)) {
                    byte[] k = getKey(seg.mapKey.uri);
                    data = decrypt(data, k, ivOf(seg.mapKey, seg.seq));
                }
                mapCache.put(mu, data);
                return data;
            } catch (IOException e) {
                last = e;
                boolean retryable = HttpUtil.isForbidden(e)
                        || (seg.mapUrl != null && M3u8Parser.isExpiring(seg.mapUrl, 5));
                if (!retryable || !refresher.canRefresh() || attempt >= attempts - 1) throw e;
                refreshSegments();
            }
        }
        throw last == null ? new IOException("下载初始化分片失败") : last;
    }

    private byte[] getKey(String url) throws IOException {
        if (url == null) throw new IOException("缺少密钥地址");
        byte[] k = keyCache.get(url);
        if (k != null) return k;
        byte[] raw = fetchBytes(url);
        byte[] k16 = new byte[16];
        System.arraycopy(raw, 0, k16, 0, Math.min(16, raw.length));
        keyCache.put(url, k16);
        return k16;
    }

    private static byte[] ivOf(HlsParser.Key key, long seq) {
        byte[] iv = new byte[16];
        if (key.ivHex != null && !key.ivHex.trim().isEmpty()) {
            String hex = key.ivHex.trim().toLowerCase(Locale.US);
            if (hex.startsWith("0x")) hex = hex.substring(2);
            if (hex.length() > 32) hex = hex.substring(hex.length() - 32);
            while (hex.length() < 32) hex = "0" + hex;
            for (int i = 0; i < 16; i++) {
                try {
                    iv[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                } catch (Exception e) {
                    iv[i] = 0;
                }
            }
        } else {
            for (int i = 15; i >= 8; i--) {
                iv[i] = (byte) (seq & 0xff);
                seq >>= 8;
            }
        }
        return iv;
    }

    private static byte[] decrypt(byte[] data, byte[] key, byte[] iv) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e) {
            throw new IOException("解密失败: " + e.getMessage());
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) != -1) {
                if (r > 0) bos.write(buf, 0, r);
            }
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Exception ignore) {}
        }
    }

    /** 播放缓存：与 HlsDownloader 的分片目录/命名保持一致。 */
    private static final class SegCache {
        final Context ctx;
        final boolean media;
        final String folderRel;
        final File dir;
        final Pattern segPattern = Pattern.compile("^(\\d{6})( \\(\\d+\\))?\\.seg$");
        private volatile Map<Integer, Long> expectedCache;
        private long expectedStamp = Long.MIN_VALUE;
        private final Map<Integer, Uri> verifiedUris = new ConcurrentHashMap<Integer, Uri>();

        SegCache(Context ctx, String relDir, String baseName) {
            this.ctx = ctx;
            this.media = Build.VERSION.SDK_INT >= 29;
            this.folderRel = relDir + "/" + baseName;
            this.dir = media ? null : new File(Environment.getExternalStorageDirectory(), folderRel);
            if (media) SegmentCacheMeta.dedupeSegments(ctx, folderRel, segPattern);
        }

        void ensureDir() throws IOException {
            if (!media && !dir.exists() && !dir.mkdirs()) {
                throw new IOException("无法创建缓存目录：" + dir);
            }
        }

        /** 完成记录只在文件版本变化时重新解析。 */
        private synchronized Map<Integer, Long> expected() {
            long stamp = SegmentCacheMeta.segmentsVersion(ctx, folderRel);
            if (expectedCache == null || stamp != expectedStamp) {
                Map<Integer, Long> loaded = SegmentCacheMeta.readSegments(ctx, folderRel);
                verifiedUris.keySet().retainAll(loaded.keySet());
                expectedCache = loaded;
                expectedStamp = stamp;
            }
            return expectedCache;
        }

        Map<Integer, Long> expectedSnapshot() {
            return new HashMap<Integer, Long>(expected());
        }

        void clearAll() {
            if (media) {
                for (Uri u : queryRows(null)) {
                    try {
                        ctx.getContentResolver().delete(u, null, null);
                    } catch (Exception ignore) {}
                }
            } else {
                File[] fs = dir.listFiles();
                if (fs != null) {
                    for (File f : fs) {
                        if (segPattern.matcher(f.getName()).matches()) f.delete();
                    }
                }
            }
            SegmentCacheMeta.clearSegments(ctx, folderRel);
            expectedCache = null;
            expectedStamp = Long.MIN_VALUE;
            verifiedUris.clear();
        }

        /** 列出当前目录下所有分片 Uri；idx 为 null 时返回全部。 */
        private List<Uri> queryRows(Integer idx) {
            List<Uri> out = new ArrayList<>();
            if (!media) return out;
            ContentResolver cr = ctx.getContentResolver();
            String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE};
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
            String[] args;
            if (idx != null) {
                sel = sel + " AND " + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
                args = new String[]{folderRel + "/", String.format(Locale.US, "%06d", idx) + "%"};
            } else {
                args = new String[]{folderRel + "/"};
            }
            Cursor c = null;
            try {
                c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null);
                if (c != null) {
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        String name = c.getString(1);
                        if (name == null) continue;
                        Matcher m = segPattern.matcher(name);
                        if (!m.matches()) continue;
                        if (idx != null) {
                            int ni;
                            try {
                                ni = Integer.parseInt(m.group(1));
                            } catch (Exception e) {
                                continue;
                            }
                            if (ni != idx) continue;
                        }
                        out.add(android.content.ContentUris.withAppendedId(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI, id));
                    }
                }
            } catch (Exception ignore) {
            } finally {
                if (c != null) try { c.close(); } catch (Exception ignore) {}
            }
            return out;
        }

        /** 查询目录中该序号已完整写入（IS_PENDING=0、大小>0）的分片，不依赖可能丢失的完成记录。 */
        private Uri findVerifiedUri(int idx) {
            if (!media) return null;
            ContentResolver cr = ctx.getContentResolver();
            String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME};
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                    + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ? AND "
                    + MediaStore.MediaColumns.IS_PENDING + "=0";
            String[] args = {folderRel + "/", String.format(Locale.US, "%06d", idx) + "%"};
            Cursor c = null;
            try {
                c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null);
                if (c != null) {
                    Uri canonical = null;
                    Uri fallback = null;
                    String canonicalName = String.format(Locale.US, "%06d.seg", idx);
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        String name = c.getString(1);
                        if (name == null) continue;
                        Matcher m = segPattern.matcher(name);
                        if (!m.matches() || Integer.parseInt(m.group(1)) != idx) continue;
                        Uri u = android.content.ContentUris.withAppendedId(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
                        if (SegmentCacheMeta.mediaSize(ctx, u) <= 0) continue;
                        if (name.equals(canonicalName)) canonical = u;
                        else if (fallback == null) fallback = u;
                    }
                    Uri hit = canonical != null ? canonical : fallback;
                    if (hit != null) verifiedUris.put(idx, hit);
                    return hit;
                }
            } catch (Exception ignore) {
            } finally {
                if (c != null) try { c.close(); } catch (Exception ignore) {}
            }
            return null;
        }

        /** 查询同序号任意一行（含 pending 残留），用于原地覆盖而不是删除重建。 */
        private Uri findAnyRow(int idx) {
            if (!media) return null;
            ContentResolver cr = ctx.getContentResolver();
            String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME};
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                    + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
            String[] args = {folderRel + "/", String.format(Locale.US, "%06d", idx) + "%"};
            Cursor c = null;
            try {
                c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null);
                if (c != null) {
                    Uri canonical = null;
                    Uri fallback = null;
                    String canonicalName = String.format(Locale.US, "%06d.seg", idx);
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        String name = c.getString(1);
                        if (name == null) continue;
                        Matcher m = segPattern.matcher(name);
                        if (!m.matches() || Integer.parseInt(m.group(1)) != idx) continue;
                        Uri u = android.content.ContentUris.withAppendedId(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
                        if (name.equals(canonicalName)) canonical = u;
                        else if (fallback == null) fallback = u;
                    }
                    return canonical != null ? canonical : fallback;
                }
            } catch (Exception ignore) {
            } finally {
                if (c != null) try { c.close(); } catch (Exception ignore) {}
            }
            return null;
        }

        boolean has(int idx) {
            if (media) return findVerifiedUri(idx) != null;
            File f = new File(dir, String.format(Locale.US, "%06d.seg", idx));
            return f.isFile() && f.length() > 0;
        }

        /** 一次查询返回所有已完整缓存的分片索引（进度条展示用），复用不依赖完成记录。 */
        Set<Integer> cachedIndices(Map<Integer, Long> expected) {
            Set<Integer> out = new HashSet<Integer>();
            if (!media) {
                File[] fs = dir.listFiles();
                if (fs == null) return out;
                for (File f : fs) {
                    Matcher m = segPattern.matcher(f.getName());
                    if (!m.matches()) continue;
                    int idx;
                    try { idx = Integer.parseInt(m.group(1)); } catch (Exception e) { continue; }
                    if (f.length() > 0) out.add(idx);
                }
                return out;
            }
            ContentResolver cr = ctx.getContentResolver();
            String[] proj = {MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE};
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                    + MediaStore.MediaColumns.IS_PENDING + "=0";
            String[] args = {folderRel + "/"};
            Cursor c = null;
            try {
                c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null);
                if (c != null) {
                    while (c.moveToNext()) {
                        String name = c.getString(0);
                        long size = c.getLong(1);
                        if (name == null || size <= 0) continue;
                        Matcher m = segPattern.matcher(name);
                        if (!m.matches()) continue;
                        int idx;
                        try { idx = Integer.parseInt(m.group(1)); } catch (Exception e) { continue; }
                        out.add(idx);
                    }
                }
            } catch (Exception ignore) {
            } finally {
                if (c != null) try { c.close(); } catch (Exception ignore) {}
            }
            return out;
        }

        InputStream open(int idx) throws IOException {
            if (media) {
                Uri u = findVerifiedUri(idx);
                if (u == null) throw new IOException("分片缓存不存在 " + (idx + 1));
                InputStream in = ctx.getContentResolver().openInputStream(u);
                if (in == null) throw new IOException("无法读取分片缓存 " + (idx + 1));
                return in;
            }
            File f = new File(dir, String.format(Locale.US, "%06d.seg", idx));
            if (!f.isFile() || f.length() <= 0) throw new IOException("分片缓存不存在 " + (idx + 1));
            return new FileInputStream(f);
        }

        void put(int idx, byte[] data) throws IOException {
            String name = String.format(Locale.US, "%06d.seg", idx);
            if (!media) {
                File tmp = new File(dir, String.format(Locale.US, "%06d.part", idx));
                File dst = new File(dir, name);
                FileOutputStream fos = new FileOutputStream(tmp);
                try {
                    fos.write(data);
                    fos.flush();
                } finally {
                    fos.close();
                }
                if (!tmp.renameTo(dst)) {
                    FileOutputStream f2 = new FileOutputStream(dst);
                    try {
                        FileInputStream in = new FileInputStream(tmp);
                        byte[] buf = new byte[65536];
                        int r;
                        while ((r = in.read(buf)) > 0) f2.write(buf, 0, r);
                        in.close();
                    } finally {
                        f2.close();
                    }
                    tmp.delete();
                }
                SegmentCacheMeta.recordSegment(ctx, folderRel, idx, data.length);
                return;
            }
            ContentResolver cr = ctx.getContentResolver();
            // 有同序号行就原地覆盖（含崩溃残留的 pending 行），不删除重建，避免自动改名 (1)
            Uri uri = findAnyRow(idx);
            boolean inserted = false;
            if (uri != null) {
                ContentValues pending = new ContentValues();
                pending.put(MediaStore.MediaColumns.IS_PENDING, 1);
                try { cr.update(uri, pending, null, null); } catch (Exception ignore) {}
            } else {
                inserted = true;
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, folderRel + "/");
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IOException("无法创建分片缓存 " + (idx + 1));
            }
            try {
                OutputStream os = cr.openOutputStream(uri);
                if (os == null) throw new IOException("无法写入分片缓存 " + (idx + 1));
                try {
                    os.write(data);
                    os.flush();
                } finally {
                    os.close();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                SegmentCacheMeta.recordSegment(ctx, folderRel, idx, data.length);
                verifiedUris.put(idx, uri);
                expectedCache = null;
            } catch (Exception e) {
                if (inserted) try { cr.delete(uri, null, null); } catch (Exception ignore) {}
                throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage());
            }
        }
    }
}
