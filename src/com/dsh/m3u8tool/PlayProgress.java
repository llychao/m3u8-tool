package com.dsh.m3u8tool;

/** 播放进度的标识与恢复规则（纯 Java，便于单测）。 */
public final class PlayProgress {
    private PlayProgress() {}

    /** 正在恢复的进度与当前播放位置相差在这个范围内时，视为 seek 已到位。 */
    public static final int RESTORE_TOLERANCE_MS = 1500;
    /** 小于这个位置的进度不恢复，避免开头反复跳转。 */
    public static final int MIN_RESTORE_MS = 1000;
    /** 距结尾不足这个位置时视为已看完，下次从头播放。 */
    public static final int END_GUARD_MS = 1000;

    /**
     * 新版本的主键：按视频分片指纹保存。不依赖缓存目录/文件名，
     * 同名不同视频不会串进度；token 刷新或改名后仍能找回。
     */
    public static String contentKey(String fingerprint) {
        String fp = fingerprint == null ? "" : fingerprint.trim();
        if (fp.isEmpty()) return null;
        return "pc_" + fp;
    }

    /** 兼容旧版的按 URL 保存的 key（去掉查询参数后的稳定地址）。 */
    public static String urlKey(String url) {
        String u = url == null ? "" : url.trim();
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        return "p_" + Integer.toHexString(u.hashCode());
    }

    /**
     * 主键有记录就用主键（包括 0，表示已看完）；否则回退到 URL 记录。
     * 绝不取两者最大值，避免旧进度复活。
     */
    public static int chooseSaved(boolean hasContent, int content, boolean hasUrl, int url) {
        if (hasContent) return Math.max(0, content);
        if (hasUrl) return Math.max(0, url);
        return 0;
    }

    /** 根据已保存进度和当前视频总时长决定恢复到哪；0 表示从头播放。 */
    public static int restoreTarget(int saved, int duration) {
        if (saved <= MIN_RESTORE_MS) return 0;
        // 看完时 onCompletion 会主动保存 0；这里接近结尾的进度是用户退出位置，应当恢复。
        return saved;
    }

    /**
     * 需要落盘的位置：恢复还没到位时返回恢复目标，防止把 0 覆盖进度；
     * 其余时候返回当前真实位置。
     */
    public static int positionToSave(boolean restoring, int restoreTarget, int current) {
        int pos = Math.max(0, current);
        if (restoring && pos < restoreTarget - RESTORE_TOLERANCE_MS) return restoreTarget;
        return pos;
    }
}
