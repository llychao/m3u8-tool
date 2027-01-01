package com.dsh.m3u8tool;

/** The same click-time mapping is used by PixelCopy and original-frame screenshots. */
public final class ScreenshotGeometryTest {
    private static int checks;
    private static void check(boolean value, String label) {
        checks++;
        if (!value) throw new AssertionError(label);
    }
    private static void near(float value, float expected, String label) {
        check(Math.abs(value - expected) < .02f, label + ": " + value + " != " + expected);
    }
    private static ScreenshotGeometry shot(int vw, int vh, int w, int h,
                                           float scale, float x, float y) {
        return new ScreenshotGeometry(vw, vh, w, h, (vw-w)/2, (vh-h)/2,
                w/2f, h/2f, scale, scale, x, y);
    }
    public static void main(String[] args) {
        ScreenshotGeometry d=shot(1000, 600, 1000, 560, 1, 0, 0);
        check(!d.transformed, "unchanged screen keeps previous image-only screenshot");
        check(d.outputSize(1920,1080,true)[0]==1920 && d.outputSize(1920,1080,true)[1]==1080, "original-quality default preserved");

        ScreenshotGeometry z=shot(1000, 600, 1000, 600, 2, 0, 0);
        check(z.transformed, "zoomed shot composed");
        near(z.left,-500,"scale around center");
        near(z.top,-300,"scale around center y");
        near(z.sourceX(0,1000),250,"center crop left");
        near(z.sourceX(1000,1000),750,"center crop right");
        near(z.sourceY(0,600),150,"center crop top");
        near(z.sourceY(600,600),450,"center crop bottom");
        check(z.outputSize(1000,600,false)[0]==1000 && z.outputSize(1000,600,false)[1]==600,"matches screen dimensions");

        ScreenshotGeometry pan=shot(1000, 600, 1000, 600, 2, 300, -100);
        near(pan.sourceX(0,1000),100,"drag right samples left portion");
        near(pan.sourceX(1000,1000),600,"drag right samples left portion end");
        near(pan.sourceY(0,600),200,"drag up samples lower portion");
        near(pan.sourceY(600,600),500,"drag up samples lower portion end");
        near(pan.sourceX(0,1920),192,"HQ frame same normalized crop");
        near(pan.sourceX(1000,1920),1152,"HQ frame same normalized crop end");

        ScreenshotGeometry edge=shot(1000, 600, 1000, 600, 2, -500, 300);
        near(edge.sourceX(0,1000),500,"rightmost image crop");
        near(edge.sourceX(1000,1000),1000,"right edge visible");
        near(edge.sourceY(0,600),0,"top edge visible");
        ScreenshotGeometry shrink=shot(1000,600,1000,600,.5f,250,-150);
        near(shrink.left,500,"shrunk image moves to right edge");
        near(shrink.top,0,"shrunk image moves to top edge");
        near(shrink.right,1000,"visible image right");
        near(shrink.bottom,300,"visible image bottom");
        check(shrink.sourceX(200,1000)<0 && shrink.sourceY(500,600)>600,"black margins outside the image");
        check(shrink.outputSize(1000,600,false)[0]==1000 && shrink.outputSize(1000,600,false)[1]==600,"black margins retained in screen-shot viewport");
        int[] hq=shrink.outputSize(4000,2400,true);
        check(hq[0]>=1000 && hq[1]>=600 && (long)hq[0]*hq[1]<=8_000_000L,"HQ allocation bounded");
        check(Math.abs(hq[0]/(float)hq[1]-1000f/600)<.01f,"HQ aspect ratio retained");

        ScreenshotGeometry portrait=shot(600,1000,600,338,1,0,200);
        check(portrait.transformed,"position-only changes composed");
        near(portrait.top,531,"letterboxed viewport pan");
        check(portrait.sourceY(200,338)<0,"no image above moved frame");
        ScreenshotGeometry nonCenter=new ScreenshotGeometry(600,1000,600,338,0,331,0,0,1.5f,1.5f,-100,40);
        near(nonCenter.left,-100,"actual pivot and translation used");
        near(nonCenter.top,371,"actual view top used");
        near(nonCenter.right,800,"actual transformed right");

        System.out.println("ScreenshotGeometry: "+checks+" assertions passed");
    }
}
