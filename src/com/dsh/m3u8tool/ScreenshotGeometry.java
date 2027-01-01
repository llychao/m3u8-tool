package com.dsh.m3u8tool;

/** Immutable click-time mapping from the untransformed video surface to the visible viewport. */
final class ScreenshotGeometry {
    private static final double MAX_PIXELS = 8_000_000;
    final int viewportW, viewportH, videoW, videoH;
    final float left, top, right, bottom;
    final boolean transformed;

    ScreenshotGeometry(int viewportW, int viewportH, int videoW, int videoH,
                       int layoutLeft, int layoutTop, float pivotX, float pivotY,
                       float scaleX, float scaleY, float translationX, float translationY) {
        if (viewportW <= 0 || viewportH <= 0 || videoW <= 0 || videoH <= 0
                || !(scaleX > 0) || !(scaleY > 0)) {
            throw new IllegalArgumentException("Invalid video bounds");
        }
        this.viewportW = viewportW;
        this.viewportH = viewportH;
        this.videoW = videoW;
        this.videoH = videoH;
        left = layoutLeft + pivotX * (1f - scaleX) + translationX;
        top = layoutTop + pivotY * (1f - scaleY) + translationY;
        right = left + videoW * scaleX;
        bottom = top + videoH * scaleY;
        transformed = Math.abs(scaleX - 1f) > .001f || Math.abs(scaleY - 1f) > .001f
                || Math.abs(translationX) > .5f || Math.abs(translationY) > .5f;
    }

    /** Original mode keeps source quality where possible, but bounds the extra output allocation. */
    int[] outputSize(int sourceW, int sourceH, boolean originalQuality) {
        if (!transformed) return new int[]{sourceW, sourceH};
        double factor = 1.0;
        if (originalQuality) {
            double nativeFactor = Math.min(sourceW / (double) (right - left),
                    sourceH / (double) (bottom - top));
            factor = Math.max(1.0, nativeFactor);
        }
        factor = Math.min(factor, Math.sqrt(MAX_PIXELS / ((double) viewportW * viewportH)));
        return new int[]{Math.max(1, (int) Math.floor(viewportW * factor)),
                Math.max(1, (int) Math.floor(viewportH * factor))};
    }

    /** Coordinate of the source pixel beneath the viewport position, including off-screen values. */
    float sourceX(float screenX, int sourceWidth) {
        return (screenX - left) / (right - left) * sourceWidth;
    }

    float sourceY(float screenY, int sourceHeight) {
        return (screenY - top) / (bottom - top) * sourceHeight;
    }
}
