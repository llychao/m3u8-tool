package com.dsh.m3u8tool;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 进程级下载管理：主页面和播放页共用同一个下载任务，切换界面不会中断。
 * 同一时间只允许一个任务，重复点击由调用方提示“已在后台下载”。
 */
public final class DownloadCenter {

    public static final class Snapshot {
        public final long seq;
        public final boolean active;
        public final boolean finished;
        public final boolean cancelled;
        public final String stage;
        public final int done;
        public final int total;
        public final String savedPath;
        public String savedUri;
        public final long savedSize;
        public final String error;

        Snapshot(long seq, boolean active, boolean finished, boolean cancelled, String stage,
                 int done, int total, String savedPath, long savedSize, String error) {
            this.seq = seq;
            this.active = active;
            this.finished = finished;
            this.cancelled = cancelled;
            this.stage = stage == null ? "" : stage;
            this.done = done;
            this.total = total;
            this.savedPath = savedPath;
            this.savedSize = savedSize;
            this.error = error;
        }
    }

    public interface Listener {
        void onDownloadChanged(Snapshot snapshot);
    }

    private static final DownloadCenter INSTANCE = new DownloadCenter();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<Listener>();
    private final AtomicBoolean cancel = new AtomicBoolean(false);
    private final Object lock = new Object();
    private volatile Snapshot state = new Snapshot(0, false, false, false, "", 0, 0, null, 0, null);
    private long seq = 0;
    private long taskId = 0;

    private DownloadCenter() {}

    public static DownloadCenter get() {
        return INSTANCE;
    }

    public boolean isActive() {
        return state.active;
    }

    public Snapshot getState() {
        return state;
    }

    /** 主页面和播放页共用的启动入口；已有任务时返回 false，不重复启动。 */
    public boolean start(Context context, String url, String pageUrl, Map<String, String> headers,
                         String suggestedName, String filename, String directory, int concurrency) {
        if (context == null) return false;
        final Context app = context.getApplicationContext();
        final long id;
        synchronized (lock) {
            if (state.active) return false;
            id = ++taskId;
            cancel.set(false);
            seq++;
            state = new Snapshot(seq, true, false, false, "准备下载…", 0, 0, null, 0, null);
        }
        notifyListeners();
        try {
            HlsDownloader.download(app, url, pageUrl, headers, suggestedName, filename, directory,
                    concurrency, new HlsDownloader.Callback() {
            @Override
            public void onStage(final String text) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        updateActive(id, text, -1, -1);
                    }
                });
            }

            @Override
            public void onProgress(final int done, final int total) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        updateActive(id, "下载中", done, total);
                    }
                });
            }

            @Override
            public void onDone(final String path, final long size, final String savedUri) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        synchronized (lock) {
                            if (id != taskId) return;
                            seq++;
                            Snapshot done = new Snapshot(seq, false, true, false, "", 0, 0, path, size, null);
                            done.savedUri = savedUri;
                            state = done;
                        }
                        notifyListeners();
                    }
                });
            }

            @Override
            public void onError(final String message) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        boolean isCancel = "已取消".equals(message);
                        synchronized (lock) {
                            if (id != taskId) return;
                            seq++;
                            state = new Snapshot(seq, false, false, isCancel, "", 0, 0, null, 0,
                                    message == null ? "未知错误" : message);
                        }
                        notifyListeners();
                    }
                });
            }
            }, cancel);
        } catch (final Exception e) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    synchronized (lock) {
                        if (id != taskId) return;
                        seq++;
                        state = new Snapshot(seq, false, false, false, "", 0, 0, null, 0,
                                e.getMessage() == null ? e.toString() : e.getMessage());
                    }
                    notifyListeners();
                }
            });
        }
        return true;
    }

    private void updateActive(long id, String stage, int done, int total) {
        synchronized (lock) {
            if (id != taskId || !state.active) return;
            seq++;
            state = new Snapshot(seq, true, false, false, stage,
                    done < 0 ? state.done : done, total < 0 ? state.total : total,
                    null, 0, null);
        }
        notifyListeners();
    }

    public void cancel() {
        synchronized (lock) {
            if (!state.active) return;
            cancel.set(true);
            seq++;
            state = new Snapshot(seq, true, false, false, "正在取消…", state.done, state.total,
                    null, 0, null);
        }
        notifyListeners();
    }

    public void addListener(Listener listener) {
        if (listener == null) return;
        listeners.addIfAbsent(listener);
        listener.onDownloadChanged(state);
    }

    public void removeListener(Listener listener) {
        if (listener != null) listeners.remove(listener);
    }

    private void notifyListeners() {
        final Snapshot snapshot = state;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch(snapshot);
        } else {
            main.post(new Runnable() {
                @Override
                public void run() {
                    dispatch(snapshot);
                }
            });
        }
    }

    private void dispatch(Snapshot snapshot) {
        for (Listener l : listeners) {
            try {
                l.onDownloadChanged(snapshot);
            } catch (Exception ignore) {}
        }
    }
}
