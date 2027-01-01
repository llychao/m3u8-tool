package com.dsh.m3u8tool;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

/** Compose the picture layer only: the same scale, position and clipping as the player. */
final class ScreenshotComposer {
    private ScreenshotComposer() {}

    static Bitmap render(Bitmap source, ScreenshotGeometry geometry, boolean originalQuality) {
        if (!geometry.transformed) return source;
        int[] size = geometry.outputSize(source.getWidth(), source.getHeight(), originalQuality);
        Bitmap output = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(output);
            canvas.drawColor(Color.BLACK);
            float sx = size[0] / (float) geometry.viewportW;
            float sy = size[1] / (float) geometry.viewportH;
            // The bitmap is the complete video surface. Drawing into the transformed rect
            // and clipping to the output bitmap reproduces exactly the visible portion.
            RectF dest = new RectF(geometry.left * sx, geometry.top * sy,
                    geometry.right * sx, geometry.bottom * sy);
            canvas.drawBitmap(source, null, dest, new Paint(Paint.FILTER_BITMAP_FLAG));
            return output;
        } catch (RuntimeException | Error e) {
            output.recycle();
            throw e;
        }
    }
}
