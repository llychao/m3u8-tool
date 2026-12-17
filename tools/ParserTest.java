import com.dsh.m3u8tool.HlsParser;
import com.dsh.m3u8tool.HttpUtil;
import com.dsh.m3u8tool.M3u8Parser;
import com.dsh.m3u8tool.PlayProgress;
import com.dsh.m3u8tool.PrefetchPlanner;
import com.dsh.m3u8tool.TaskDedupe;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class ParserTest {
    static int passed = 0;

    static void check(boolean cond, String name) {
        if (!cond) {
            System.out.println("FAIL: " + name);
            throw new RuntimeException("test failed: " + name);
        }
        passed++;
        System.out.println("ok: " + name);
    }

    static boolean has(List<String> list, String url) {
        return list.contains(url);
    }

    public static void main(String[] args) throws Exception {
        String html = "<html><head><title>测试视频 - 站点</title></head><body>"
                + "<script>var url = \"https:\\/\\/cdn.example.com\\/live\\/index.m3u8?token=abc\";</script>"
                + "<script>var rel = \"/video/720/index.m3u8\";</script>"
                + "<script>var rel2 = \"sub/480/index.m3u8\";</script>"
                + "<source src=\"https://cdn2.example.com/a.m3u8\">"
                + "</body></html>";
        String base = "https://www.example.com/page.html";
        List<String> list = M3u8Parser.extractM3u8(html, base);
        check(has(list, "https://cdn.example.com/live/index.m3u8?token=abc"), "escaped absolute url");
        check(has(list, "https://www.example.com/video/720/index.m3u8"), "root relative url");
        check(has(list, "https://www.example.com/sub/480/index.m3u8"), "path relative url");
        check(has(list, "https://cdn2.example.com/a.m3u8"), "source url");
        check("abc".equals(M3u8Parser.queryParam(
                "https://cdn.example.com/live/index.m3u8?token=abc&expires=1", "token")),
                "query param parse");
        check(M3u8Parser.expiresAt("https://cdn.example.com/a.m3u8?expires=1900000000") == 1900000000L,
                "expires seconds");
        check(M3u8Parser.expiresAt("https://cdn.example.com/a.m3u8?expires=1900000000000") == 1900000000L,
                "expires milliseconds");
        check(M3u8Parser.isExpiring("https://cdn.example.com/a.m3u8?expires=1", 5),
                "expired url detected");
        check(!M3u8Parser.isExpiring("https://cdn.example.com/a.m3u8?expires="
                + (System.currentTimeMillis() / 1000L + 3600), 60), "future expires allowed");
        check(!M3u8Parser.isExpiring("https://cdn.example.com/a.m3u8", 60),
                "no expires never expiring");
        check("测试视频 - 站点".equals(M3u8Parser.extractTitle(html)), "title extraction");
        check(M3u8Parser.safeFileName("a/b:c?d").equals("a b c d"), "safe filename");
        check(M3u8Parser.normalizeInput("example.com/x").equals("https://example.com/x"), "normalize input");
        check(M3u8Parser.normalizeInput("//example.com/x").equals("https://example.com/x"), "protocol relative input");
        check(M3u8Parser.stableUrl("https://cdn.example.com/a/index.m3u8?token=t&expires=1#x")
                .equals("https://cdn.example.com/a/index.m3u8"), "stable url strips query and fragment");
        check(M3u8Parser.looksLikePlaylist(" #EXTM3U\n"), "playlist detect");
        check(M3u8Parser.resolve("https://a.com/x/y.m3u8", "../z.ts").equals("https://a.com/z.ts"), "resolve relative");
        check(M3u8Parser.extractFirstUrl("看看这个 https://a.com/v 好看").equals("https://a.com/v"), "share text url");

        String master = "#EXTM3U\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n"
                + "low/index.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720\n"
                + "high/index.m3u8\n";
        List<HlsParser.Variant> variants = HlsParser.parseVariants(master, "https://x.com/a/master.m3u8");
        check(variants.size() == 2, "variants size");
        HlsParser.Variant best = HlsParser.pickBestVariant(variants);
        check(best != null && "https://x.com/a/high/index.m3u8".equals(best.url), "pick best variant");

        String media = "#EXTM3U\n"
                + "#EXT-X-MEDIA-SEQUENCE:10\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x0000000000000000000000000000000a\n"
                + "#EXT-X-MAP:URI=\"init.mp4\"\n"
                + "#EXTINF:10,\nseg1.ts\n"
                + "#EXTINF:10,\nseg2.ts\n"
                + "#EXT-X-KEY:METHOD=NONE\n"
                + "#EXTINF:10,\nseg3.ts\n";
        HlsParser.Media m = HlsParser.parseMedia(media, "https://x.com/a/index.m3u8");
        check(!m.unsupported, "media supported");
        check(m.segments.size() == 3, "segments size");
        check("https://x.com/a/seg1.ts".equals(m.segments.get(0).url), "segment url");
        check(m.segments.get(0).seq == 10, "segment media seq");
        check(m.segments.get(1).seq == 11, "segment seq 11");
        check(m.segments.get(0).key != null
                && "https://x.com/a/key.bin".equals(m.segments.get(0).key.uri), "key uri resolved");
        check("0x0000000000000000000000000000000a".equals(m.segments.get(0).key.ivHex), "key iv");
        check("https://x.com/a/init.mp4".equals(m.segments.get(0).mapUrl), "map url");
        check(m.segments.get(2).key == null, "key none clears key");

        String tokenBase = "https://cdn.example.com/a/index.m3u8?token=t&expires=1";
        HlsParser.Media tm = HlsParser.parseMedia(media, tokenBase);
        check("https://cdn.example.com/a/seg1.ts?token=t&expires=1".equals(tm.segments.get(0).url),
                "token query carried to segment");
        check("https://cdn.example.com/a/key.bin?token=t&expires=1".equals(tm.segments.get(0).key.uri),
                "token query carried to key");
        check("https://cdn.example.com/a/init.mp4?token=t&expires=1".equals(tm.segments.get(0).mapUrl),
                "token query carried to map");
        List<HlsParser.Variant> tv = HlsParser.parseVariants(master,
                "https://cdn.example.com/a/master.m3u8?token=t&expires=1");
        check("https://cdn.example.com/a/high/index.m3u8?token=t&expires=1".equals(tv.get(1).url),
                "token query carried to variant");

        String unsupported = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n#EXTINF:1,\na.ts\n";
        HlsParser.Media bad = HlsParser.parseMedia(unsupported, "https://x.com/a.m3u8");
        check(bad.unsupported, "SAMPLE-AES flagged unsupported");

        HttpUtil.Net net = new HttpUtil.Net();
        net.addFromCookieHeader("a=1; b=two; c=3");
        check("a=1; b=two; c=3".equals(net.cookieHeader()), "cookie header merge");

        check(PlayProgress.contentKey("abc").equals("pc_abc"), "content progress key");
        check(PlayProgress.contentKey("") == null, "empty content key");
        check(PlayProgress.urlKey("https://a.com/x").startsWith("p_"), "url progress key");
        check(PlayProgress.urlKey("https://a.com/x").equals(PlayProgress.urlKey("https://a.com/x#frag")), "url key ignores fragment");
        check(PlayProgress.chooseSaved(true, 0, false, 0) == 0, "content 0 beats stale url progress");
        check(PlayProgress.chooseSaved(false, 0, true, 50000) == 50000, "fallback to url progress");
        check(PlayProgress.chooseSaved(true, 12000, true, 50000) == 12000, "primary beats url max");
        check(PlayProgress.chooseSaved(false, 0, false, 0) == 0, "no progress returns 0");
        check(PlayProgress.restoreTarget(0, 100000) == 0, "zero not restored");
        check(PlayProgress.restoreTarget(50000, 100000) == 50000, "mid progress restored");
        check(PlayProgress.restoreTarget(99600, 100000) == 99600, "near end exit position restored");
        check(PlayProgress.restoreTarget(50000, 0) == 50000, "unknown duration restores");
        check(PlayProgress.positionToSave(true, 50000, 0) == 50000, "restore target protects from zero overwrite");
        check(PlayProgress.positionToSave(true, 50000, 1000) == 50000, "restore target protects early position");
        check(PlayProgress.positionToSave(true, 50000, 49000) == 49000, "real position after seek saves");
        check(PlayProgress.positionToSave(false, -1, 12345) == 12345, "normal save");
        check(TaskDedupe.key("https://a.com/v.m3u8?token=1", "视频", "", "Download/DSH-Go")
                .equals(TaskDedupe.key("https://a.com/v.m3u8?token=2", "视频", "", "Download/DSH-Go")),
                "task dedupe ignores token query");
        check(TaskDedupe.key("https://a.com/v.m3u8", "视频", "视频.mp4", "Download/DSH-Go")
                .equals(TaskDedupe.key("https://a.com/v.m3u8", "视频.mp4", "", "Download/DSH-Go")),
                "task dedupe ignores mp4 extension");
        check(!TaskDedupe.key("https://a.com/v.m3u8", "视频", "", "Download/DSH-Go")
                .equals(TaskDedupe.key("https://a.com/v.m3u8", "视频", "", "Download/Other")),
                "task dedupe separates directories");
        check(TaskDedupe.key("https://a.com/v.m3u8", "视频", "", "")
                .equals(TaskDedupe.key("https://a.com/v.m3u8", "视频", "", "Download")),
                "task dedupe defaults to Download");
        check(TaskDedupe.score(false, 80, 100) > TaskDedupe.score(false, 20, 100),
                "dedupe keeps more progress");
        check(TaskDedupe.score(true, 100, 100) > TaskDedupe.score(false, 99, 100),
                "dedupe prefers completed task");

        // 轮次区间规划：以 12 片、当前第 3 片、已缓存 1~3 为例
        boolean[] pc = new boolean[12];
        for (int i = 0; i < 3; i++) pc[i] = true;
        PrefetchPlanner.Interval iv = PrefetchPlanner.plan(2, 12, pc);
        check(iv != null && iv.start == 3 && iv.far == 5 && iv.end == 11,
                "round1 interval 4-6");
        for (int i = 3; i <= 5; i++) pc[i] = true;
        iv = PrefetchPlanner.plan(2, 12, pc);
        check(iv != null && iv.start == 6 && iv.far == 7 && iv.end == 11,
                "round2 interval 7-8");
        for (int i = 6; i <= 7; i++) pc[i] = true;
        iv = PrefetchPlanner.plan(2, 12, pc);
        check(iv != null && iv.start == 8 && iv.far == 9 && iv.end == 11,
                "round3 interval 9-10");
        for (int i = 8; i <= 9; i++) pc[i] = true;
        iv = PrefetchPlanner.plan(2, 12, pc);
        check(iv != null && iv.start == 10 && iv.far == 10,
                "round4 both threads target 11");
        pc[10] = true;
        iv = PrefetchPlanner.plan(2, 12, pc);
        check(iv != null && iv.start == 11 && iv.far == 11,
                "round5 both threads target 12");
        pc[11] = true;
        check(PrefetchPlanner.plan(2, 12, pc) == null, "round loop ends when all cached");

        boolean[] split = new boolean[100];
        for (int i = 0; i < 30; i++) split[i] = true;
        for (int i = 50; i < 100; i++) split[i] = true;
        iv = PrefetchPlanner.plan(0, 100, split);
        check(iv != null && iv.start == 30 && iv.far == 35 && iv.end == 49,
                "prefetch stops at next cached segment");
        boolean[] wrap = new boolean[10];
        for (int i = 0; i < 10; i++) wrap[i] = true;
        wrap[3] = false;
        iv = PrefetchPlanner.plan(8, 10, wrap);
        check(iv != null && iv.start == 3 && iv.far == 3, "prefetch wraps forward");
        boolean[] onlyCurrent = new boolean[10];
        for (int i = 1; i < 10; i++) onlyCurrent[i] = true;
        check(PrefetchPlanner.plan(0, 10, onlyCurrent) == null, "prefetch skips current segment");
        boolean[] all = new boolean[10];
        for (int i = 0; i < 10; i++) all[i] = true;
        check(PrefetchPlanner.allCached(10, all), "prefetch all cached detection");

        final ServerSocket ss = new ServerSocket(0);
        final AtomicReference<Socket> held = new AtomicReference<>();
        Thread server = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Socket s = ss.accept();
                    held.set(s);
                    Thread.sleep(5000);
                } catch (Exception ignore) {}
            }
        });
        server.setDaemon(true);
        server.start();
        final AtomicBoolean cancel = new AtomicBoolean(false);
        Thread stopper = new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(250); } catch (Exception ignore) {}
                cancel.set(true);
            }
        });
        stopper.start();
        long t0 = System.currentTimeMillis();
        boolean aborted = false;
        try {
            HttpUtil.fetchBytes("http://127.0.0.1:" + ss.getLocalPort() + "/hang",
                    new HashMap<String, String>(), null, cancel);
        } catch (IOException e) {
            aborted = true;
        }
        long elapsed = System.currentTimeMillis() - t0;
        check(aborted, "cancel aborts in-flight HTTP request");
        check(elapsed < 3000, "cancel latency under 3 seconds");
        cancel.set(true);
        try { Socket s = held.get(); if (s != null) s.close(); } catch (Exception ignore) {}
        try { ss.close(); } catch (Exception ignore) {}

        System.out.println("ALL " + passed + " PARSER TESTS PASSED");
    }
}
