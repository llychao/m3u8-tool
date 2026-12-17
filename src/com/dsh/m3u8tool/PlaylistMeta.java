package com.dsh.m3u8tool;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 保存已解析的媒体播放列表（文本 + 最终 media playlist 地址）。
 * 边下边播时优先读这里，直接启动本地代理；只有分片未缓存时才联网。
 */
final class PlaylistMeta {
    private static final String MAGIC = "M3U8PLAYLIST1";

    private PlaylistMeta() {}

    private static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "hls_playlists");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File file(Context ctx, String folderRel) {
        return new File(dir(ctx), "p_" + hashOf(folderRel) + ".txt");
    }

    private static String hashOf(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = md.digest((s == null ? "" : s).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append(String.format(Locale.US, "%02x", b[i]));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s == null ? 0 : s.hashCode());
        }
    }

    static synchronized void save(Context ctx, String folderRel, HlsParser.Media media) {
        if (ctx == null || media == null || media.playlistText == null
                || media.playlistUrl == null || media.playlistUrl.isEmpty()) return;
        File tmp = null;
        FileOutputStream fos = null;
        try {
            File f = file(ctx, folderRel);
            tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            StringBuilder sb = new StringBuilder();
            sb.append(MAGIC).append('\n').append(media.playlistUrl).append('\n');
            sb.append(media.playlistText);
            fos = new FileOutputStream(tmp);
            fos.write(sb.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
            fos = null;
            if (!tmp.renameTo(f)) {
                // 某些存储上 rename 失败时退回直接写入
                FileOutputStream f2 = new FileOutputStream(f);
                try {
                    f2.write(sb.toString().getBytes("UTF-8"));
                } finally {
                    try { f2.close(); } catch (Exception ignore) {}
                }
                tmp.delete();
            }
        } catch (Exception ignore) {
        } finally {
            if (fos != null) try { fos.close(); } catch (Exception ignore) {}
        }
    }

    static synchronized void delete(Context ctx, String folderRel) {
        if (ctx == null) return;
        try {
            File f = file(ctx, folderRel);
            if (f.exists()) f.delete();
        } catch (Exception ignore) {}
    }

    static synchronized HlsParser.Media load(Context ctx, String folderRel) {
        if (ctx == null) return null;
        File f = file(ctx, folderRel);
        if (!f.isFile()) return null;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = fis.read(buf)) > 0) bos.write(buf, 0, r);
            String all = new String(bos.toByteArray(), "UTF-8");
            int n1 = all.indexOf('\n');
            if (n1 < 0 || !MAGIC.equals(all.substring(0, n1).trim())) return null;
            int n2 = all.indexOf('\n', n1 + 1);
            if (n2 < 0) return null;
            String url = all.substring(n1 + 1, n2).trim();
            String text = all.substring(n2 + 1);
            if (url.isEmpty() || text.isEmpty()) return null;
            HlsParser.Media m = HlsParser.parseMedia(text, url);
            if (m.unsupported || m.segments.isEmpty()) return null;
            return m;
        } catch (Exception e) {
            return null;
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignore) {}
        }
    }
}
