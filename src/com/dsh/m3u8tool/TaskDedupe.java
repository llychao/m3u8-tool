package com.dsh.m3u8tool;

import java.util.Locale;

/** 下载任务去重键与进度优先级（纯 Java，便于单测）。 */
public final class TaskDedupe {
    private TaskDedupe() {}

    public static String key(String url, String suggestedName, String filename, String directory) {
        String base = M3u8Parser.safeFileName(filename);
        if (base.isEmpty()) base = M3u8Parser.safeFileName(suggestedName);
        String low = base.toLowerCase(Locale.US);
        if (low.endsWith(".ts")) base = base.substring(0, base.length() - 3);
        else if (low.endsWith(".mp4")) base = base.substring(0, base.length() - 4);
        String dir = directory == null || directory.trim().isEmpty() ? "Download/DSH-Go" : directory.trim();
        return M3u8Parser.stableUrl(url) + "\n" + dir + "\n" + base;
    }

    public static long score(boolean completed, int done, int total) {
        if (completed) return 4000000000000L;
        if (total > 0) {
            long ratio = (long) Math.max(0, done) * 1000000L / Math.max(1, total);
            return ratio * 1000L + Math.min(999L, Math.max(0, done));
        }
        return Math.max(0, done) * 1000L;
    }
}
