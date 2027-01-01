package com.dsh.m3u8tool;

import java.util.Random;

public final class VideoTransformTest {
    private static int assertions;
    private static void check(boolean condition, String description) {
        assertions++;
        if (!condition) throw new AssertionError(description);
    }
    private static void near(float value, float expected, String description) {
        check(Math.abs(value - expected) < 0.01f, description + ": " + value + " != " + expected);
    }
    public static void main(String[] args) {
        VideoTransform v = new VideoTransform();
        check(!v.isChanged(), "default hidden restore");
        v.move(500, 300, 500, 300, 2, 1000, 600, 1000, 600);
        near(v.scale, 2, "center pinch");
        near(v.x, 0, "no horizontal jump");
        near(v.y, 0, "no vertical jump");
        v.move(500, 300, 630, 240, 1, 1000, 600, 1000, 600);
        near(v.x, 130, "two finger pan x");
        near(v.y, -60, "two finger pan y");
        v.move(630, 240, 630, 240, 1.5f, 1000, 600, 1000, 600);
        near(v.x, 130, "focal point stable x");
        near(v.y, -60, "focal point stable y");
        check(v.isChanged(), "show restore on changed ratio");
        v.resize(1000, 600, 600, 1000, 600, 1000);
        near(v.x, 78, "rotate scales horizontal pan");
        near(v.y, -100, "rotate scales vertical pan");
        v.reset();
        near(v.scale, 1, "reset scale");
        near(v.x, 0, "reset x");
        near(v.y, 0, "reset y");
        check(!v.isChanged(), "restore hidden after reset");

        v.move(500, 300, 500, 300, .1f, 1000, 600, 1000, 600);
        near(v.scale, .5f, "minimum zoom");
        v.move(500, 300, 10000, -10000, 1, 1000, 600, 1000, 600);
        near(v.x, 250, "small image stays within left/right edge");
        near(v.y, -150, "small image stays top/bottom edge");
        v.move(500, 300, 500, 300, 100, 1000, 600, 1000, 600);
        near(v.scale, 4, "maximum zoom");
        v.reset();

        VideoTransform.PinchSession g = new VideoTransform.PinchSession();
        check(!g.active, "single touch not latched");
        g.begin();
        g.anchor(42, 400, 300, 17, 600, 300);
        g.move(v, 300, 300, 700, 300, 1000, 600, 1000, 600);
        near(v.scale, 2, "ID-paired pinch applied");
        g.clearAnchor();
        check(g.active, "one finger remaining cannot become seek/tap");
        float prior = v.scale;
        g.move(v, 20, 20, 600, 600, 1000, 600, 1000, 600);
        near(v.scale, prior, "remaining finger movement ignored");
        g.anchor(17, 350, 350, 88, 650, 350);
        g.move(v, 380, 350, 680, 350, 1000, 600, 1000, 600);
        near(v.scale, 2, "replacement finger no scale jump");
        near(v.x, 30, "replacement finger pan");
        g.end();
        check(!g.active && g.firstId == -1 && g.secondId == -1, "final up/cancel unlatches");
        near(v.scale, 2, "released fingers retain zoom");
        near(v.x, 30, "released fingers retain position");
        v.reset();

        Random random = new Random(42);
        for (int i=0; i<1000; i++) {
            int w=i%2==0?1000:600, h=i%2==0?600:1000, vw=w, vh=w*9/16;
            v.move(random.nextFloat()*w, random.nextFloat()*h,
                   random.nextFloat()*w, random.nextFloat()*h,
                   .1f+random.nextFloat()*5f, w,h,vw,vh);
            check(v.scale>=VideoTransform.MIN_SCALE && v.scale<=VideoTransform.MAX_SCALE, "scale bounds");
            check(Math.abs(v.x)<=Math.abs(w-vw*v.scale)/2f+.01f, "pan x bounds");
            check(Math.abs(v.y)<=Math.abs(h-vh*v.scale)/2f+.01f, "pan y bounds");
        }
        check(VideoTransform.skipTo(15000, 60000, 10000)==25000, "forward 10s");
        check(VideoTransform.skipTo(15000, 60000,-10000)==5000, "rewind 10s");
        check(VideoTransform.skipTo(1000, 60000,-10000)==0, "rewind lower clamp");
        check(VideoTransform.skipTo(55000, 60000,10000)==60000, "forward end clamp");
        check(VideoTransform.skipTo(Integer.MAX_VALUE-1,Integer.MAX_VALUE,10000)==Integer.MAX_VALUE,"no integer overflow");
        System.out.println("VideoTransform: "+assertions+" assertions passed");
    }
}
