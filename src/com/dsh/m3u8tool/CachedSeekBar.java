package com.dsh.m3u8tool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.util.AttributeSet;
import android.widget.SeekBar;

import java.util.List;

/**
 * 进度条：灰色底轨，绿色已缓存区间，蓝色已播放进度，再叠加系统滑块。
 * 缓存区间由外部定时刷新，用户可以直接点/拖到绿色区域。
 */
public final class CachedSeekBar extends SeekBar {

    private static final int TRACK_COLOR = UiTheme.TRACK;
    private static final int CACHE_COLOR = UiTheme.SUCCESS;
    private static final int PLAYED_COLOR = UiTheme.CYAN;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private List<long[]> cachedRanges;
    private long durationMs = 0;

    public CachedSeekBar(Context context) {
        super(context);
        init();
    }

    public CachedSeekBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public CachedSeekBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setProgressDrawable(new ColorDrawable(Color.TRANSPARENT));
    }

    public void setCachedRanges(List<long[]> ranges, long totalMs) {
        cachedRanges = ranges;
        durationMs = totalMs;
        invalidate();
    }

    @Override
    protected synchronized void onDraw(Canvas canvas) {
        int left = getPaddingLeft();
        int right = getWidth() - getPaddingRight();
        if (right > left) {
            float cy = getHeight() / 2f;
            float d = getResources().getDisplayMetrics().density;
            float half = 2f * d;
            float cacheHalf = 3.5f * d;
            float width = right - left;

            rect.set(left, cy - half, right, cy + half);
            paint.setColor(TRACK_COLOR);
            canvas.drawRoundRect(rect, half, half, paint);

            long max = Math.max(1L, getMax());
            // 缓存区间（与总时长换算）
            if (durationMs > 0 && cachedRanges != null) {
                for (long[] range : cachedRanges) {
                    if (range == null || range.length < 2) continue;
                    long s = Math.max(0, range[0]);
                    long e = Math.min(durationMs, range[1]);
                    if (e <= s) continue;
                    float x1 = left + width * s / durationMs;
                    float x2 = left + width * e / durationMs;
                    rect.set(x1, cy - cacheHalf, x2, cy + cacheHalf);
                    paint.setColor(CACHE_COLOR);
                    canvas.drawRoundRect(rect, cacheHalf, cacheHalf, paint);
                }
            }
            // 已播放进度
            float played = width * Math.min(max, Math.max(0, getProgress())) / max;
            if (played > 0f) {
                rect.set(left, cy - half, left + played, cy + half);
                paint.setColor(PLAYED_COLOR);
                canvas.drawRoundRect(rect, half, half, paint);
            }
        }
        super.onDraw(canvas);
    }
}
