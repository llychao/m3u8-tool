package com.dsh.m3u8tool;

/**
 * 播放预取轮次规划（纯 Java，便于测试）。
 * 规则（每轮只处理一段区间，做完再进入下一轮）：
 * 1. 从当前播放分片之后开始向后绕回，找第一个未缓存分片 s（当前播放分片本身不参与预取）；
 * 2. 取 s 开始的连续未缓存段 [s, e]，长度 N = e-s+1；
 * 3. 远端起点 f = s + N/4（向下取整）；本轮区间为 [s, f]；
 *    近端 2 线程从 s 向后、远端 2 线程从 f 向前（向 s 方向）领取，原子抢占不重复；
 * 4. 等 [s, f] 全部缓存后，重新从当前播放位置之后找下一个未缓存 s，进入下一轮。
 */
public final class PrefetchPlanner {
    public static final class Interval {
        public final int start;
        public final int far;
        public final int end;

        Interval(int start, int far, int end) {
            this.start = start;
            this.far = far;
            this.end = end;
        }
    }

    private PrefetchPlanner() {}

    /**
     * cached 为缓存状态快照；是否正在下载由调用方在领取时用原子标记判断。
     * 返回 null 表示除当前播放分片外没有未缓存分片。
     */
    public static Interval plan(int current, int total, boolean[] cached) {
        if (total <= 0 || cached == null || cached.length < total) return null;
        int p = ((current % total) + total) % total;
        int s = -1;
        for (int off = 1; off < total; off++) {
            int idx = (p + off) % total;
            if (!cached[idx]) {
                s = idx;
                break;
            }
        }
        if (s < 0) return null;
        // 从 s 开始的连续未缓存段，右端遇到下一个已缓存分片停止
        int e = total - 1;
        for (int i = s + 1; i < total; i++) {
            if (cached[i]) {
                e = i - 1;
                break;
            }
        }
        int n = e - s + 1;
        int f = s + n / 4;
        if (f > e) f = e;
        if (f < s) f = s;
        return new Interval(s, f, e);
    }

    public static boolean allCached(int total, boolean[] cached) {
        if (total <= 0 || cached == null || cached.length < total) return false;
        for (int i = 0; i < total; i++) if (!cached[i]) return false;
        return true;
    }
}
