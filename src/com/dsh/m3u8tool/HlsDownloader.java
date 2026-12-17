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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HLS 下载器：分片缓存在下载目录的「文件名」子文件夹内（支持断点续传），
 * 可调并发、AES-128 解密，合并完成后删除分片文件夹。
 */
public final class HlsDownloader {
    private HlsDownloader() {}

    public interface Callback {
        void onStage(String text);
        void onProgress(int done, int total, long estimatedTotalBytes);
        void onDone(String savedPath, long size, String savedUri);
        void onError(String message);
    }

    public static void download(final Context ctx, final String url, final Map<String, String> headers,
                                final String suggestedName, final String filename,
                                final String directory, final int concurrency,
                                final Callback cb, final AtomicBoolean cancel) {
        download(ctx, url, null, headers, suggestedName, filename, directory, concurrency, cb, cancel);
    }

    public static void download(final Context ctx, final String url, final String pageUrl,
                                final Map<String, String> headers,
                                final String suggestedName, final String filename,
                                final String directory, final int concurrency,
                                final Callback cb, final AtomicBoolean cancel) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                runDownload(ctx, url, pageUrl, headers, suggestedName, filename, directory, concurrency, cb, cancel);
            }
        }, "hls-download");
        t.start();
    }

    static String normalizeDir(String directory) {
        String d = directory == null ? "" : directory.trim().replace('\\', '/');
        while (d.startsWith("/")) d = d.substring(1);
        while (d.endsWith("/")) d = d.substring(0, d.length() - 1);
        int idx = d.indexOf("Download/");
        if (idx >= 0) d = d.substring(idx);
        if (d.isEmpty() || d.equalsIgnoreCase("Download")) d = "Download";
        else if (!d.startsWith("Download/")) d = "Download/" + d;
        return d;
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

    /** 根据已完成分片的平均大小估算整个视频大小。 */
    static long estimateCachedBytes(Context ctx, String suggestedName, String filename,
                                    String directory, int total) {
        if (ctx == null || total <= 0) return 0;
        String baseName = M3u8Parser.safeFileName(filename);
        if (baseName.isEmpty()) baseName = M3u8Parser.safeFileName(suggestedName);
        if (baseName.isEmpty()) return 0;
        String low = baseName.toLowerCase(Locale.US);
        if (low.endsWith(".ts")) baseName = baseName.substring(0, baseName.length() - 3);
        else if (low.endsWith(".mp4")) baseName = baseName.substring(0, baseName.length() - 4);
        if (baseName.isEmpty()) return 0;
        Map<Integer, Long> rows = SegmentCacheMeta.readSegments(ctx, normalizeDir(directory) + "/" + baseName);
        long sum = 0;
        int n = 0;
        for (Long v : rows.values()) {
            if (v != null && v > 0) { sum += v; n++; }
        }
        if (n == 0) return 0;
        return Math.round(sum * (double) total / n);
    }

    private static long estimateTotal(SegStore fs, int total) {
        if (fs == null || total <= 0) return 0;
        long sum = 0;
        int n = 0;
        for (Long v : fs.expected.values()) {
            if (v != null && v > 0) { sum += v; n++; }
        }
        if (n == 0) return 0;
        return Math.round(sum * (double) total / n);
    }

    /** 分片存储：API29+ 用 MediaStore 写入下载目录，低版本直接写文件。 */
    /** 删除某个任务的分片/元数据缓存，保留已合并完成的成片文件。 */
    static void deletePartialCache(Context ctx, String suggestedName, String filename, String directory) {
        if (ctx == null) return;
        String baseName = M3u8Parser.safeFileName(filename);
        if (baseName.isEmpty()) baseName = M3u8Parser.safeFileName(suggestedName);
        if (baseName.isEmpty()) return;
        String low = baseName.toLowerCase(Locale.US);
        if (low.endsWith(".ts")) baseName = baseName.substring(0, baseName.length() - 3);
        else if (low.endsWith(".mp4")) baseName = baseName.substring(0, baseName.length() - 4);
        String relDir = normalizeDir(directory);
        new SegStore(ctx, relDir, baseName).clearAll();
    }

    private static final class SegStore {
        final Context ctx;
        final boolean media;
        final String folderRel;
        final File dir;
        final Pattern segPattern = Pattern.compile("^(\\d{6})( \\(\\d+\\))?\\.seg$");
        final Map<Integer, Uri> uris = new ConcurrentHashMap<>();
        final Map<Integer, Long> expected = new ConcurrentHashMap<>();
        final Set<Integer> existingRows = ConcurrentHashMap.newKeySet();
        private volatile long expectedStamp = Long.MIN_VALUE;

        SegStore(Context ctx, String relDir, String baseName) {
            this.ctx = ctx;
            this.media = Build.VERSION.SDK_INT >= 29;
            this.folderRel = relDir + "/" + baseName;
            this.dir = new File(Environment.getExternalStorageDirectory(), folderRel);
        }

        void ensureDir() throws IOException {
            if (!media) {
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建分片目录：" + dir);
            }
        }

        private List<Uri> querySegUris(boolean includeAll) {
            List<Uri> out = new ArrayList<>();
            if (!media) return out;
            ContentResolver cr = ctx.getContentResolver();
            String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME};
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
            if (!includeAll) {
                sel += " AND " + MediaStore.MediaColumns.IS_PENDING + "=0";
            }
            String[] args = {folderRel + "/"};
            Cursor c = null;
            try {
                c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null);
                if (c != null) {
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        String name = c.getString(1);
                        if (name == null) continue;
                        Matcher m = segPattern.matcher(name);
                        if (m.matches()) {
                            int idx;
                            try {
                                idx = Integer.parseInt(m.group(1));
                            } catch (Exception e) {
                                continue;
                            }
                            Uri u = android.content.ContentUris.withAppendedId(
                                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
                            if (!includeAll) {
                                long size = SegmentCacheMeta.mediaSize(ctx, u);
                                if (size <= 0) continue;
                                uris.put(idx, u);
                            }
                            out.add(u);
                        }
                    }
                }
            } catch (Exception ignore) {
            } finally {
                if (c != null) try { c.close(); } catch (Exception ignore) {}
            }
            return out;
        }

        private void syncExpected(boolean force) {
            long stamp = SegmentCacheMeta.segmentsVersion(ctx, folderRel);
            if (force || stamp != expectedStamp) {
                expected.clear();
                expected.putAll(SegmentCacheMeta.readSegments(ctx, folderRel));
                expectedStamp = stamp;
            }
        }

        /** 查询目录中该序号已经完整写入的行（不依赖可能丢失的完成记录）。 */
        private Uri findVerifiedRow(int idx) {
            if (!media) return null;
            ContentResolver cr = ctx.getContentResolver();
            String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME};
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                    + MediaStore.MediaColumns.IS_PENDING + "=0 AND "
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
                        if (SegmentCacheMeta.mediaSize(ctx, u) <= 0) continue;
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

        /** 查询同序号任意一行（含 pending 残留），用于原地覆盖，避免删除后再插入触发 (1)。 */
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

        /** 调度前快速跳过已知分片；工作线程拿锁后会再次动态查询。 */
        boolean hasInitial(int idx) {
            if (media) return uris.containsKey(idx);
            return has(idx);
        }

        /** 载入已存在的分片，返回已存在的数量。直接复用目录内完整写入的分片，不依赖签名/完成记录。 */
        int scanPresent() {
            syncExpected(true);
            if (media) {
                uris.clear();
                existingRows.clear();
                SegmentCacheMeta.dedupeSegments(ctx, folderRel, segPattern);
                ContentResolver cr = ctx.getContentResolver();
                String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.IS_PENDING};
                String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
                String[] args = {folderRel + "/"};
                Cursor c = null;
                try {
                    c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null);
                    if (c != null) {
                        while (c.moveToNext()) {
                            long id = c.getLong(0);
                            String name = c.getString(1);
                            int pending = c.getInt(2);
                            if (name == null) continue;
                            Matcher m = segPattern.matcher(name);
                            if (!m.matches()) continue;
                            int idx;
                            try {
                                idx = Integer.parseInt(m.group(1));
                            } catch (Exception e) {
                                continue;
                            }
                            existingRows.add(idx);
                            if (pending != 0) continue;
                            Uri u = android.content.ContentUris.withAppendedId(
                                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
                            long size = SegmentCacheMeta.mediaSize(ctx, u);
                            if (size <= 0) continue;
                            Long old = expected.get(idx);
                            if (old == null || old != size) {
                                SegmentCacheMeta.recordSegment(ctx, folderRel, idx, (int) Math.min(size, Integer.MAX_VALUE));
                                expected.put(idx, size);
                            }
                            Uri cur = uris.get(idx);
                            String canonicalName = String.format(Locale.US, "%06d.seg", idx);
                            if (cur == null || name.equals(canonicalName)) uris.put(idx, u);
                        }
                    }
                } catch (Exception ignore) {
                } finally {
                    if (c != null) try { c.close(); } catch (Exception ignore) {}
                }
                expectedStamp = SegmentCacheMeta.segmentsVersion(ctx, folderRel);
                return uris.size();
            }
            // 低版本文件：同序号只保留 000001.seg（若只有 (1) 等旧名则直接改名复用）
            Map<Integer, File> canonical = new HashMap<Integer, File>();
            Map<Integer, File> fallback = new HashMap<Integer, File>();
            File[] fs = dir.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    Matcher m = segPattern.matcher(f.getName());
                    if (!m.matches()) continue;
                    int idx;
                    try { idx = Integer.parseInt(m.group(1)); } catch (Exception e) { continue; }
                    String canonicalName = String.format(Locale.US, "%06d.seg", idx);
                    if (f.getName().equals(canonicalName)) {
                        if (f.length() > 0) canonical.put(idx, f);
                    } else {
                        fallback.put(idx, f);
                    }
                }
            }
            int n = 0;
            for (Map.Entry<Integer, File> e : fallback.entrySet()) {
                int idx = e.getKey();
                File f = e.getValue();
                if (canonical.containsKey(idx)) {
                    try { f.delete(); } catch (Exception ignore) {}
                    continue;
                }
                File dst = new File(dir, String.format(Locale.US, "%06d.seg", idx));
                if (f.length() > 0 && f.renameTo(dst)) canonical.put(idx, dst);
            }
            for (Map.Entry<Integer, File> e : canonical.entrySet()) {
                File f = e.getValue();
                if (f.isFile() && f.length() > 0) {
                    long len = f.length();
                    Long old = expected.get(e.getKey());
                    if (old == null || old != len) {
                        SegmentCacheMeta.recordSegment(ctx, folderRel, e.getKey(), (int) Math.min(len, Integer.MAX_VALUE));
                        expected.put(e.getKey(), len);
                    }
                    n++;
                }
            }
            expectedStamp = SegmentCacheMeta.segmentsVersion(ctx, folderRel);
            return n;
        }

        void clearAll() {
            if (media) {
                for (Uri u : querySegUris(true)) {
                    try { ctx.getContentResolver().delete(u, null, null); } catch (Exception ignore) {}
                }
                if (dir != null) dir.delete();
            } else {
                deleteFileDir(dir);
            }
            uris.clear();
            existingRows.clear();
            expected.clear();
            expectedStamp = Long.MIN_VALUE;
            SegmentCacheMeta.clearMeta(ctx, folderRel);
            PlaylistMeta.delete(ctx, folderRel);
        }

        boolean has(int idx) {
            if (media) {
                if (uris.containsKey(idx)) return true;
                Uri u = findVerifiedRow(idx);
                if (u != null) {
                    uris.put(idx, u);
                    return true;
                }
                return false;
            }
            File f = new File(dir, String.format(Locale.US, "%06d.seg", idx));
            return f.isFile() && f.length() > 0;
        }

        /** 删除同一序号的旧条目/失败残留，避免 MediaStore 自动改名导致读取错文件。 */
        private void deleteOldRows(int idx) {
            if (!media) return;
            ContentResolver cr = ctx.getContentResolver();
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                    + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
            String[] args = {folderRel + "/", String.format(Locale.US, "%06d", idx) + "%"};
            Cursor c = null;
            try {
                c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.MediaColumns._ID}, sel, args, null);
                if (c != null) {
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        try {
                            cr.delete(android.content.ContentUris.withAppendedId(
                                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, id), null, null);
                        } catch (Exception ignore) {}
                    }
                }
            } catch (Exception ignore) {
            } finally {
                if (c != null) try { c.close(); } catch (Exception ignore) {}
            }
        }

        void put(int idx, byte[] data) throws IOException {
            if (!media) {
                File tmp = new File(dir, String.format(Locale.US, "%06d.part", idx));
                File dst = new File(dir, String.format(Locale.US, "%06d.seg", idx));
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
                expected.put(idx, (long) data.length);
                SegmentCacheMeta.recordSegment(ctx, folderRel, idx, data.length);
                return;
            }
            ContentResolver cr = ctx.getContentResolver();
            // 有同序号行就原地覆盖（包括崩溃残留的 pending 行），完全不删除重建，避免 MediaStore 自动改名 (1)
            Uri uri = findAnyRow(idx);
            boolean inserted = false;
            if (uri != null) {
                ContentValues pending = new ContentValues();
                pending.put(MediaStore.MediaColumns.IS_PENDING, 1);
                try { cr.update(uri, pending, null, null); } catch (Exception ignore) {}
            } else {
                inserted = true;
                ContentValues v = new ContentValues();
                String name = String.format(Locale.US, "%06d.seg", idx);
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, folderRel + "/");
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IOException("无法创建分片文件 " + idx);
            }
            try {
                OutputStream os = cr.openOutputStream(uri);
                if (os == null) throw new IOException("无法写入分片文件 " + idx);
                try {
                    os.write(data);
                    os.flush();
                } finally {
                    os.close();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                uris.put(idx, uri);
                existingRows.add(idx);
                expected.put(idx, (long) data.length);
                SegmentCacheMeta.recordSegment(ctx, folderRel, idx, data.length);
                expectedStamp = SegmentCacheMeta.segmentsVersion(ctx, folderRel);
            } catch (Exception e) {
                if (inserted) try { cr.delete(uri, null, null); } catch (Exception ignore) {}
                throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage());
            }
        }

        InputStream open(int idx) throws IOException {
            if (media) {
                Uri u = uris.get(idx);
                if (u == null) {
                    querySegUris(false);
                    u = uris.get(idx);
                }
                if (u == null) throw new IOException("缺少分片 " + (idx + 1));
                InputStream in = ctx.getContentResolver().openInputStream(u);
                if (in == null) throw new IOException("无法读取分片 " + (idx + 1));
                return in;
            }
            File f = new File(dir, String.format(Locale.US, "%06d.seg", idx));
            if (!f.exists()) throw new IOException("缺少分片 " + (idx + 1));
            return new FileInputStream(f);
        }

        void cleanup() {
            if (media) {
                for (Uri u : querySegUris(true)) {
                    try { ctx.getContentResolver().delete(u, null, null); } catch (Exception ignore) {}
                }
                if (dir != null) dir.delete();
            } else {
                deleteFileDir(dir);
            }
            uris.clear();
            existingRows.clear();
            expected.clear();
            expectedStamp = Long.MIN_VALUE;
            SegmentCacheMeta.clearMeta(ctx, folderRel);
            PlaylistMeta.delete(ctx, folderRel);
        }
    }

    private static void runDownload(Context ctx, String url, String pageUrl, Map<String, String> headers,
                                    String suggestedName, String filename,
                                    String directory, int concurrency,
                                    Callback cb, AtomicBoolean cancel) {
        SegStore store = null;
        Uri mediaUri = null;
        File outFile = null;
        boolean success = false;
        try {
            cb.onStage("正在读取播放列表…");
            final HttpUtil.Net net = new HttpUtil.Net();
            final Map<String, String> reqHeaders = new HashMap<String, String>();
            if (headers != null) reqHeaders.putAll(headers);
            final M3u8Refresher refresher = new M3u8Refresher(ctx, pageUrl, url, reqHeaders, net);
            HlsParser.Media media = loadMediaWithRefresh(refresher, reqHeaders, net, cancel, cb);
            final AtomicReference<List<HlsParser.Segment>> segsRef =
                    new AtomicReference<List<HlsParser.Segment>>(media.segments);
            final List<HlsParser.Segment> segs = media.segments;
            if (segs.isEmpty()) throw new IOException("未找到视频分片（可能是直播流或格式不受支持）");
            final int total = segs.size();
            final String urlSig = SegmentCacheMeta.signature(segs);
            final String contentFp = SegmentCacheMeta.contentFingerprint(segs);
            final boolean fmp4 = media.fmp4;

            String baseName = M3u8Parser.safeFileName(filename);
            if (baseName.isEmpty()) baseName = M3u8Parser.safeFileName(suggestedName);
            if (baseName.isEmpty()) {
                baseName = "m3u8_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            }
            String low = baseName.toLowerCase(Locale.US);
            if (low.endsWith(".ts")) baseName = baseName.substring(0, baseName.length() - 3);
            else if (low.endsWith(".mp4")) baseName = baseName.substring(0, baseName.length() - 4);
            final String finalBase = baseName;
            String ext = fmp4 ? ".mp4" : ".ts";
            final String fileName = finalBase + ext;
            final String relDir = normalizeDir(directory);
            final String folderRel = relDir + "/" + finalBase;
            // 保存媒体播放列表，后续边下边播可直接启动本地代理，无需先联网
            PlaylistMeta.save(ctx, folderRel, media);

            store = new SegStore(ctx, relDir, finalBase);
            // 以分片目录为 key 判断缓存签名，播放时缓存的分片可直接复用
            boolean same = SegmentCacheMeta.matches(ctx, folderRel, contentFp, urlSig,
                    M3u8Parser.stableUrl(url));
            if (!same) {
                // 标记用于记录内容归属，不清理完成记录；分片复用只看目录中是否已有完整文件
                SegmentCacheMeta.write(ctx, folderRel, contentFp, urlSig);
            }
            store.ensureDir();

            final SegStore fs = store;
            final AtomicInteger done = new AtomicInteger(0);
            int pre = store.scanPresent();
            done.set(pre);
            cb.onStage(pre > 0
                    ? "共 " + total + " 个分片，复用已有缓存 " + pre + " 个，剩余 "
                            + (total - pre) + " 个，并发 " + concurrency
                    : "共 " + total + " 个分片，并发 " + concurrency + "，开始下载…");
            cb.onProgress(pre, total, estimateTotal(fs, total));

            final AtomicReference<String> firstErr = new AtomicReference<>();
            final Object refreshLock = new Object();
            final AtomicLong reloadCount = new AtomicLong(0);
            final ConcurrentHashMap<String, byte[]> keyCache = new ConcurrentHashMap<>();
            final ConcurrentHashMap<String, byte[]> mapCache = new ConcurrentHashMap<>();
            int threads = Math.max(1, Math.min(concurrency, total));
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < total; i++) {
                final int idx = i;
                if (fs.hasInitial(idx)) continue;
                futures.add(pool.submit(new Callable<Void>() {
                    @Override
                    public Void call() {
                        if (cancel.get() || firstErr.get() != null) return null;
                        synchronized (SegmentCacheMeta.segmentLock(folderRel, idx)) {
                            // 播放可能刚把这个分片缓存好了，拿到锁后再确认一次
                            if (fs.has(idx)) {
                                int d = done.incrementAndGet();
                                cb.onProgress(d, total, estimateTotal(fs, total));
                                return null;
                            }
                            try {
                                IOException last = null;
                                int attempts = refresher.canRefresh() ? 5 : 1;
                                for (int attempt = 0; attempt < attempts; attempt++) {
                                    long expectedReload = reloadCount.get();
                                    HlsParser.Segment seg = segsRef.get().get(idx);
                                    try {
                                        byte[] data = fetchSegment(seg.url, reqHeaders, net, cancel);
                                        if (seg.key != null && "AES-128".equalsIgnoreCase(seg.key.method)) {
                                            byte[] k = getKey(seg.key.uri, reqHeaders, net, keyCache, cancel);
                                            data = decrypt(data, k, ivOf(seg.key, seg.seq));
                                        }
                                        fs.put(idx, data);
                                        int d = done.incrementAndGet();
                                        cb.onProgress(d, total, estimateTotal(fs, total));
                                        return null;
                                    } catch (IOException e) {
                                        last = e;
                                        boolean retryable = HttpUtil.isForbidden(e)
                                                || M3u8Parser.isExpiring(seg.url, 5)
                                                || (seg.key != null && M3u8Parser.isExpiring(seg.key.uri, 5));
                                        if (!retryable || !refresher.canRefresh() || attempt >= attempts - 1) {
                                            throw e;
                                        }
                                        refreshDownloadMedia(refresher, segsRef, reqHeaders, net, cancel,
                                                refreshLock, reloadCount, expectedReload, keyCache, mapCache,
                                                ctx, folderRel);
                                    }
                                }
                                throw last == null ? new IOException("分片下载失败") : last;
                            } catch (Exception e) {
                                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                                firstErr.compareAndSet(null, "分片 " + (idx + 1) + " 下载失败: " + msg);
                            }
                        }
                        return null;
                    }
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception e) {
                    firstErr.compareAndSet(null, e.getMessage() == null ? e.toString() : e.getMessage());
                }
            }
            pool.shutdown();
            try {
                pool.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException ignore) {}
            if (cancel.get()) throw new IOException("已取消");
            if (firstErr.get() != null) throw new IOException(firstErr.get());
            if (done.get() < total) throw new IOException("分片下载不完整（" + done.get() + "/" + total + "）");

            cb.onStage("正在合并分片…");
            OutputStream os;
            String savedPath;
            String segFolderPath = relDir + "/" + finalBase;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = ctx.getContentResolver();
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                v.put(MediaStore.MediaColumns.MIME_TYPE, fmp4 ? "video/mp4" : "video/mp2t");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, relDir);
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                mediaUri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (mediaUri == null) throw new IOException("无法创建下载文件");
                os = cr.openOutputStream(mediaUri);
                if (os == null) throw new IOException("无法打开下载文件");
                savedPath = relDir + "/" + fileName;
            } else {
                File dir = new File(Environment.getExternalStorageDirectory(), relDir);
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建保存目录");
                File target = new File(dir, fileName);
                int n = 1;
                while (target.exists()) {
                    int dot = fileName.lastIndexOf('.');
                    target = new File(dir, fileName.substring(0, dot) + "_" + n + fileName.substring(dot));
                    n++;
                }
                outFile = target;
                os = new FileOutputStream(outFile);
                savedPath = outFile.getAbsolutePath();
            }

            long size = 0;
            String lastMap = null;
            try {
                for (int i = 0; i < total; i++) {
                    if (cancel.get()) throw new IOException("已取消");
                    HlsParser.Segment seg = segsRef.get().get(i);
                    String mapKey = seg.mapUrl == null ? null : M3u8Parser.stableUrl(seg.mapUrl);
                    if (mapKey != null && !mapKey.equals(lastMap)) {
                        byte[] mapData = mapCache.get(mapKey);
                        if (mapData == null) {
                            IOException last = null;
                            int attempts = refresher.canRefresh() ? 5 : 1;
                            for (int attempt = 0; attempt < attempts; attempt++) {
                                seg = segsRef.get().get(i);
                                if (seg.mapUrl == null) throw new IOException("缺少初始化分片");
                                mapKey = M3u8Parser.stableUrl(seg.mapUrl);
                                try {
                                    mapData = fetchSegment(seg.mapUrl, reqHeaders, net, cancel);
                                    if (seg.mapKey != null && "AES-128".equalsIgnoreCase(seg.mapKey.method)) {
                                        byte[] k = getKey(seg.mapKey.uri, reqHeaders, net, keyCache, cancel);
                                        mapData = decrypt(mapData, k, ivOf(seg.mapKey, seg.seq));
                                    }
                                    mapCache.put(mapKey, mapData);
                                    break;
                                } catch (IOException e) {
                                    last = e;
                                    boolean retryable = HttpUtil.isForbidden(e)
                                            || M3u8Parser.isExpiring(seg.mapUrl, 5)
                                            || (seg.mapKey != null && M3u8Parser.isExpiring(seg.mapKey.uri, 5));
                                    if (!retryable || !refresher.canRefresh() || attempt >= attempts - 1) {
                                        throw e;
                                    }
                                    long expectedReload = reloadCount.get();
                                    refreshDownloadMedia(refresher, segsRef, reqHeaders, net, cancel,
                                            refreshLock, reloadCount, expectedReload, keyCache, mapCache,
                                            ctx, folderRel);
                                }
                            }
                            if (mapData == null) {
                                throw last == null ? new IOException("初始化分片下载失败") : last;
                            }
                        }
                        if (!mapKey.equals(lastMap)) {
                            os.write(mapData);
                            size += mapData.length;
                            lastMap = mapKey;
                        }
                    }
                    InputStream in = fs.open(i);
                    try {
                        byte[] buf = new byte[65536];
                        int r;
                        while ((r = in.read(buf)) > 0) {
                            os.write(buf, 0, r);
                            size += r;
                        }
                    } finally {
                        in.close();
                    }
                    if (i % 5 == 0) cb.onStage("正在合并 " + (i + 1) + "/" + total);
                }
                os.flush();
            } finally {
                try {
                    os.close();
                } catch (Exception ignore) {}
            }

            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                ctx.getContentResolver().update(mediaUri, v, null, null);
            }
            cb.onStage("正在清理分片目录…");
            fs.cleanup();
            success = true;
            String savedUri = mediaUri != null ? mediaUri.toString() : (outFile != null ? Uri.fromFile(outFile).toString() : null);
            cb.onDone(savedPath, size, savedUri);
        } catch (Exception e) {
            if (mediaUri != null) {
                try {
                    ctx.getContentResolver().delete(mediaUri, null, null);
                } catch (Exception ignore) {}
            }
            if (outFile != null) {
                try {
                    outFile.delete();
                } catch (Exception ignore) {}
            }
            cb.onError(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private static HlsParser.Media fetchMediaFromTop(String top, Map<String, String> headers,
                                                     HttpUtil.Net net, AtomicBoolean cancel,
                                                     Callback cb) throws IOException {
        String playlistUrl = top;
        String text = fetchPlaylist(playlistUrl, headers, net, cancel);
        for (int depth = 0; depth < 4 && HlsParser.isMaster(text); depth++) {
            List<HlsParser.Variant> variants = HlsParser.parseVariants(text, playlistUrl);
            HlsParser.Variant best = HlsParser.pickBestVariant(variants);
            if (best == null || best.url == null) break;
            if (cb != null) cb.onStage("已选择清晰度：" + HlsParser.describe(best));
            playlistUrl = best.url;
            if (cancel.get()) throw new IOException("已取消");
            text = fetchPlaylist(playlistUrl, headers, net, cancel);
        }
        HlsParser.Media media = HlsParser.parseMedia(text, playlistUrl);
        if (media.unsupported) {
            throw new IOException(media.unsupportedReason != null ? media.unsupportedReason : "不支持的播放列表");
        }
        if (media.segments.isEmpty()) throw new IOException("未找到视频分片（可能是直播流或格式不受支持）");
        return media;
    }

    private static HlsParser.Media loadMediaWithRefresh(M3u8Refresher refresher,
                                                        Map<String, String> headers,
                                                        HttpUtil.Net net, AtomicBoolean cancel,
                                                        Callback cb) throws IOException {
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
                return fetchMediaFromTop(top, headers, net, cancel, cb);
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
        throw last == null ? new IOException("播放列表加载失败") : last;
    }

    private static boolean compatible(List<HlsParser.Segment> oldList,
                                      List<HlsParser.Segment> newList) {
        if (oldList == null || newList == null || oldList.size() != newList.size()) return false;
        for (int i = 0; i < oldList.size(); i++) {
            if (Math.abs(oldList.get(i).duration - newList.get(i).duration) > 0.5) return false;
        }
        return true;
    }

    private static void refreshDownloadMedia(M3u8Refresher refresher,
                                             AtomicReference<List<HlsParser.Segment>> segsRef,
                                             Map<String, String> headers, HttpUtil.Net net,
                                             AtomicBoolean cancel, Object lock,
                                             AtomicLong reloadCount, long expectedReload,
                                             ConcurrentHashMap<String, byte[]> keyCache,
                                             ConcurrentHashMap<String, byte[]> mapCache,
                                             Context ctx, String folderRel)
            throws IOException {
        synchronized (lock) {
            if (reloadCount.get() != expectedReload) return;
            refresher.refresh();
            HlsParser.Media media = fetchMediaFromTop(refresher.getCurrentUrl(),
                    headers, net, cancel, null);
            List<HlsParser.Segment> oldList = segsRef.get();
            if (!compatible(oldList, media.segments)) {
                throw new IOException("视频播放列表已变化，请重新开始下载");
            }
            keyCache.clear();
            mapCache.clear();
            segsRef.set(media.segments);
            PlaylistMeta.save(ctx, folderRel, media);
            reloadCount.incrementAndGet();
        }
    }

    private static byte[] fetchSegment(String url, Map<String, String> headers, HttpUtil.Net net,
                                       AtomicBoolean cancel)
            throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 12; attempt++) {
            if (cancel != null && cancel.get()) throw new IOException("已取消");
            try {
                return HttpUtil.fetchBytes(url, headers, net, cancel);
            } catch (IOException e) {
                if (cancel != null && cancel.get()) throw new IOException("已取消");
                last = e;
                if (HttpUtil.isForbidden(e)) throw e;
                String m = e.getMessage() == null ? "" : e.getMessage();
                boolean reset = m.contains("reset") || m.contains("closed") || m.contains("timed out")
                        || m.contains("EOF") || m.contains("aborted");
                long wait = reset ? 800L * (attempt + 1) : 300L * (attempt + 1);
                if (wait > 4000L) wait = 4000L;
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException ie) {
                    throw new IOException("已取消");
                }
                if (cancel != null && cancel.get()) throw new IOException("已取消");
            }
        }
        throw last == null ? new IOException("下载失败") : last;
    }

    private static String fetchPlaylist(String url, Map<String, String> headers, HttpUtil.Net net,
                                        AtomicBoolean cancel) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (cancel != null && cancel.get()) throw new IOException("已取消");
            try {
                return HttpUtil.fetchText(url, headers, net, cancel).body;
            } catch (IOException e) {
                if (cancel != null && cancel.get()) throw new IOException("已取消");
                last = e;
                if (HttpUtil.isForbidden(e)) throw e;
                try {
                    Thread.sleep(600L * (attempt + 1));
                } catch (InterruptedException ie) {
                    throw new IOException("已取消");
                }
                if (cancel != null && cancel.get()) throw new IOException("已取消");
            }
        }
        throw last == null ? new IOException("播放列表加载失败") : last;
    }

    private static byte[] getKey(String url, Map<String, String> headers, HttpUtil.Net net,
                                 ConcurrentHashMap<String, byte[]> cache, AtomicBoolean cancel)
            throws IOException {
        if (url == null) throw new IOException("缺少密钥地址");
        byte[] k = cache.get(url);
        if (k != null) return k;
        byte[] raw = fetchSegment(url, headers, net, cancel);
        byte[] k16 = new byte[16];
        System.arraycopy(raw, 0, k16, 0, Math.min(16, raw.length));
        cache.put(url, k16);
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

    private static void deleteFileDir(File dir) {
        if (dir == null) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) deleteFileDir(f);
                else f.delete();
            }
        }
        dir.delete();
    }
}
