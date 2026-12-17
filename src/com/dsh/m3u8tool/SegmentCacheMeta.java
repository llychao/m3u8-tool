package com.dsh.m3u8tool;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.os.ParcelFileDescriptor;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 分片缓存元数据：记录某个分片目录对应哪一份播放列表（分片 URL / key / map 签名），
 * 播放和下载共用同一规则，保证播放时缓存的分片在下载时可以直接复用。
 */
final class SegmentCacheMeta {
    private SegmentCacheMeta() {}

    /** 播放代理与下载器共用同一组按目录/序号分片的锁，避免同时写同一个分片。 */
    private static final Object[] SEG_LOCKS = new Object[128];
    static {
        for (int i = 0; i < SEG_LOCKS.length; i++) SEG_LOCKS[i] = new Object();
    }

    static Object segmentLock(String folderRel, int idx) {
        int h = (folderRel == null ? 0 : folderRel.hashCode()) * 31 + idx;
        return SEG_LOCKS[(h & 0x7fffffff) % SEG_LOCKS.length];
    }

    static String signature(List<HlsParser.Segment> segs) {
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

    /**
     * 视频内容指纹：只看分片数量、时长、加密方式和是否有 init map，
     * 不包含可能随 token 刷新而变化的 URL 路径/域名。用于进度保存和缓存目录归属判断。
     */
    static String contentFingerprint(List<HlsParser.Segment> segs) {
        StringBuilder sb = new StringBuilder();
        sb.append("c1:").append(segs == null ? 0 : segs.size());
        if (segs != null) {
            for (HlsParser.Segment s : segs) {
                sb.append('|').append(Math.round(s.duration * 1000L))
                        .append(':').append(s.key == null ? "" : s.key.method)
                        .append(':').append(s.mapUrl == null ? '0' : '1');
            }
        }
        return hashOf(sb.toString());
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

    private static File dir(Context ctx) {
        File d = new File(ctx.getCacheDir(), "hls_sig");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 以分片目录为 key，同一目录无论从哪个页面/候选地址进入都共用。 */
    private static File folderFile(Context ctx, String folderRel) {
        return new File(dir(ctx), "f_" + hashOf(folderRel) + ".txt");
    }

    /** 1.x/2.0/2.1 的旧标记，以播放列表稳定地址为 key，仅用于升级时迁移。 */
    private static File legacyFile(Context ctx, String urlStable) {
        return new File(dir(ctx), hashOf(urlStable) + ".txt");
    }

    private static String read(File f) {
        if (f == null || !f.isFile()) return null;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = fis.read(buf)) > 0) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignore) {}
        }
    }

    private static void write(File f, String sig) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(f);
            fos.write(sig.getBytes("UTF-8"));
        } catch (Exception ignore) {
        } finally {
            if (fos != null) try { fos.close(); } catch (Exception ignore) {}
        }
    }

    /**
     * 每个已完整写入的分片记录一行 "序号 字节数"。
     * 没有记录、长度不符或仍处于 IS_PENDING 的分片都视为不可信，必须重新下载。
     */
    private static File segFile(Context ctx, String folderRel) {
        return new File(dir(ctx), "s_" + hashOf(folderRel) + ".txt");
    }

    static synchronized void recordSegment(Context ctx, String folderRel, int idx, int len) {
        File f = segFile(ctx, folderRel);
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(f, true);
            fos.write((idx + " " + len + "\n").getBytes("UTF-8"));
        } catch (Exception ignore) {
        } finally {
            if (fos != null) try { fos.close(); } catch (Exception ignore) {}
        }
    }

    /** 完成记录文件的版本标记；变化时才需要重新读取，避免每个分片都解析整个文件。 */
    static long segmentsVersion(Context ctx, String folderRel) {
        File f = segFile(ctx, folderRel);
        if (!f.isFile()) return 0;
        return f.lastModified() * 131L + f.length();
    }

    static Map<Integer, Long> readSegments(Context ctx, String folderRel) {
        Map<Integer, Long> out = new HashMap<>();
        File f = segFile(ctx, folderRel);
        if (!f.isFile()) return out;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length != 2) continue;
                try {
                    out.put(Integer.parseInt(p[0]), Long.parseLong(p[1]));
                } catch (Exception ignore) {}
            }
        } catch (Exception ignore) {
        } finally {
            if (br != null) try { br.close(); } catch (Exception ignore) {}
        }
        return out;
    }

    /** 该序号缓存是否既有完整写入记录，实际大小也与记录一致。 */
    static boolean segmentComplete(Map<Integer, Long> expected, int idx, long actualSize) {
        Long len = expected.get(idx);
        return actualSize > 0 && len != null && len == actualSize;
    }

    /** 直接读取文件描述符的真实大小，避免部分机型 MediaStore 的 SIZE 列未及时刷新导致误判。 */
    static long mediaSize(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return -1;
        ParcelFileDescriptor pfd = null;
        try {
            pfd = ctx.getContentResolver().openFileDescriptor(uri, "r");
            return pfd == null ? -1 : pfd.getStatSize();
        } catch (Exception e) {
            return -1;
        } finally {
            if (pfd != null) try { pfd.close(); } catch (Exception ignore) {}
        }
    }

    static void clearSegments(Context ctx, String folderRel) {
        try {
            File f = segFile(ctx, folderRel);
            if (f.exists()) f.delete();
        } catch (Exception ignore) {}
    }

    /** 删除某个缓存目录的完成记录和目录归属标记。 */
    static void clearMeta(Context ctx, String folderRel) {
        clearSegments(ctx, folderRel);
        try {
            File f = folderFile(ctx, folderRel);
            if (f.exists()) f.delete();
        } catch (Exception ignore) {}
    }

    /**
     * 判断目录里现有的缓存是否就是这份分片列表。命中旧标记时会迁移成目录标记。
     * 目录标记存在且不同，说明同一目录已被另一个视频占用，必须清空。
     */
    private static String markerValue(String contentFp, String urlSig) {
        return "v2c:" + contentFp + "\n" + urlSig;
    }

    private static String markerContent(String raw) {
        if (raw == null) return null;
        if (raw.startsWith("v2c:")) {
            String v = raw.substring(4);
            int nl = v.indexOf('\n');
            return (nl >= 0 ? v.substring(0, nl) : v).trim();
        }
        return raw.trim();
    }

    /**
     * 新版标记按内容指纹匹配，token 路径变化后仍能复用旧分片；
     * 旧版标记是 URL 签名，匹配时只迁移标记，不清完成记录。
     */
    static boolean matches(Context ctx, String folderRel, String contentFp, String urlSig,
                           String legacyUrlStable) {
        File ff = folderFile(ctx, folderRel);
        String cur = read(ff);
        if (cur != null) {
            if (cur.startsWith("v2c:")) return contentFp.equals(markerContent(cur));
            if (urlSig != null && urlSig.equals(cur.trim())) {
                write(ff, markerValue(contentFp, urlSig));
                return true;
            }
            if (legacyUrlStable != null && !legacyUrlStable.isEmpty()) {
                String old = read(legacyFile(ctx, legacyUrlStable));
                if (old != null && urlSig != null && urlSig.equals(old.trim())) {
                    write(ff, markerValue(contentFp, urlSig));
                    return true;
                }
            }
            return false;
        }
        if (legacyUrlStable != null && !legacyUrlStable.isEmpty()) {
            String old = read(legacyFile(ctx, legacyUrlStable));
            if (old != null && urlSig != null && urlSig.equals(old.trim())) {
                write(ff, markerValue(contentFp, urlSig));
                return true;
            }
        }
        return false;
    }

    /**
     * 写入/更新标记。分片是否可复用以目录中实际完整写入的 .seg 文件为准，
     * 不因标记变化清空完成记录，避免升级/清缓存后已下载分片被当成未缓存重新下载。
     */
    static void write(Context ctx, String folderRel, String contentFp, String urlSig) {
        write(folderFile(ctx, folderRel), markerValue(contentFp, urlSig));
    }

    /**
     * 清理同序号重复分片（MediaStore 自动改名产生的 `000001 (1).seg` 等）。
     * 每组只保留一条：优先非 pending 且名为标准 `%06d.seg` 的行，其次任意非 pending 行，
     * 再次 pending 标准名，最后其它行；删除失败不影响播放/下载继续复用。
     */
    static void dedupeSegments(Context ctx, String folderRel, Pattern pat) {
        if (ctx == null || folderRel == null || pat == null) return;
        ContentResolver cr = ctx.getContentResolver();
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.IS_PENDING};
        String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
        String[] args = {folderRel + "/"};
        Map<Integer, Long> keepId = new HashMap<Integer, Long>();
        Map<Integer, Integer> keepPrio = new HashMap<Integer, Integer>();
        List<Long> delIds = new ArrayList<Long>();
        Cursor c = null;
        try {
            c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null);
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    int pending = c.getInt(2);
                    if (name == null) continue;
                    java.util.regex.Matcher m = pat.matcher(name);
                    if (!m.matches()) continue;
                    int idx;
                    try { idx = Integer.parseInt(m.group(1)); } catch (Exception e) { continue; }
                    boolean canonical = name.equals(String.format(Locale.US, "%06d.seg", idx));
                    int prio = pending == 0 ? (canonical ? 3 : 2) : (canonical ? 1 : 0);
                    Integer cur = keepPrio.get(idx);
                    if (cur == null || prio > cur) {
                        Long old = keepId.get(idx);
                        if (old != null) delIds.add(old);
                        keepId.put(idx, id);
                        keepPrio.put(idx, prio);
                    } else {
                        delIds.add(id);
                    }
                }
            }
        } catch (Exception ignore) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignore) {}
        }
        for (Long id : delIds) {
            try {
                cr.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id),
                        null, null);
            } catch (Exception ignore) {}
        }
    }
}
