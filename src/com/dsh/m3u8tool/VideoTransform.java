package com.dsh.m3u8tool;

/** Geometry for the video surface only. Controls and the gesture layer stay in screen coordinates. */
final class VideoTransform {
    static final float MIN_SCALE = .5f;
    static final float MAX_SCALE = 4f;
    float scale = 1f;
    float x;
    float y;

    boolean isChanged() {
        return Math.abs(scale - 1f) > .001f || Math.abs(x) > .5f || Math.abs(y) > .5f;
    }

    void reset() {
        scale = 1f;
        x = y = 0f;
    }

    void move(float oldX, float oldY, float newX, float newY, float ratio,
              int viewportW, int viewportH, int videoW, int videoH) {
        if (viewportW <= 0 || viewportH <= 0 || videoW <= 0 || videoH <= 0
                || !(ratio > 0f) || Float.isInfinite(ratio)) return;
        float target = Math.max(MIN_SCALE, Math.min(MAX_SCALE, scale * ratio));
        if (Math.abs(target - 1f) < .001f) target = 1f;
        float applied = target / scale;
        // Keep the same video pixel under the two-finger centroid while it moves.
        x = newX - viewportW / 2f - (oldX - viewportW / 2f - x) * applied;
        y = newY - viewportH / 2f - (oldY - viewportH / 2f - y) * applied;
        scale = target;
        clamp(viewportW, viewportH, videoW, videoH);
    }

    void resize(int oldW, int oldH, int viewportW, int viewportH, int videoW, int videoH) {
        if (oldW > 0 && viewportW > 0) x *= viewportW / (float) oldW;
        if (oldH > 0 && viewportH > 0) y *= viewportH / (float) oldH;
        clamp(viewportW, viewportH, videoW, videoH);
    }

    void clamp(int viewportW, int viewportH, int videoW, int videoH) {
        if (viewportW <= 0 || viewportH <= 0 || videoW <= 0 || videoH <= 0) return;
        // Large frames may pan up to their edges; small frames may move within the viewport.
        float limitX = Math.abs(viewportW - videoW * scale) / 2f;
        float limitY = Math.abs(viewportH - videoH * scale) / 2f;
        x = Math.max(-limitX, Math.min(limitX, x));
        y = Math.max(-limitY, Math.min(limitY, y));
        if (Math.abs(x) <= .5f) x = 0f;
        if (Math.abs(y) <= .5f) y = 0f;
    }

    /** Latches multi-touch until the final UP/CANCEL even when just one finger remains. */
    static final class PinchSession {
        boolean active;
        int firstId = -1, secondId = -1;
        private float focusX, focusY, span;

        void begin() { active = true; }
        void clearAnchor() { firstId = secondId = -1; }
        void end() { active = false; clearAnchor(); }

        void anchor(int a, float ax, float ay, int b, float bx, float by) {
            firstId = a;
            secondId = b;
            focusX = (ax + bx) / 2f;
            focusY = (ay + by) / 2f;
            span = Math.max(1f, (float) Math.hypot(ax - bx, ay - by));
        }

        void move(VideoTransform transform, float ax, float ay, float bx, float by,
                  int viewportW, int viewportH, int videoW, int videoH) {
            if (!active || firstId < 0 || secondId < 0) return;
            float x = (ax + bx) / 2f, y = (ay + by) / 2f;
            float nextSpan = Math.max(1f, (float) Math.hypot(ax - bx, ay - by));
            transform.move(focusX, focusY, x, y, nextSpan / span,
                    viewportW, viewportH, videoW, videoH);
            focusX = x;
            focusY = y;
            span = nextSpan;
        }
    }

    static int skipTo(int current, int duration, int delta) {
        if (duration <= 0) return Math.max(0, current);
        return (int) Math.max(0L, Math.min((long) duration, (long) Math.max(0, current) + delta));
    }
}
