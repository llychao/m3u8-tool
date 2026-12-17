package com.dsh.m3u8tool;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 进程级下载管理：主页面和播放页共用任务列表。
 * 任务状态会持久化；重启后未完成的任务转为“已暂停”，需用户手动继续。
 * 同一时间只运行一个任务，其余任务排队，避免多个任务争抢分片目录。
 */
public final class DownloadCenter {
    public static final String STATE_QUEUED = "queued";
    public static final String STATE_DOWNLOADING = "downloading";
    public static final String STATE_PAUSED = "paused";
    public static final String STATE_COMPLETED = "completed";
    public static final String STATE_ERROR = "error";

    private static final String PREFS = "download_tasks";
    private static final String KEY_TASKS = "tasks_v1";

    public static final class TaskInfo {
        public final long id;
        public final String url;
        public final String pageUrl;
        public final String suggestedName;
        public final String filename;
        public final String directory;
        public final int concurrency;
        public final String state;
        public final int done;
        public final int total;
        public final String stage;
        public final String savedPath;
        public final String savedUri;
        public final long savedSize;
        public final long totalBytes;
        public final String error;
        public final long createdAt;
        public final Map<String, String> headers;

        TaskInfo(Task t) {
            this.id = t.id;
            this.url = t.url;
            this.pageUrl = t.pageUrl;
            this.suggestedName = t.suggestedName;
            this.filename = t.filename;
            this.directory = t.directory;
            this.concurrency = t.concurrency;
            this.state = t.state;
            this.done = t.done;
            this.total = t.total;
            this.stage = t.stage;
            this.savedPath = t.savedPath;
            this.savedUri = t.savedUri;
            this.savedSize = t.savedSize;
            this.totalBytes = t.totalBytes;
            this.error = t.error;
            this.createdAt = t.createdAt;
            this.headers = new HashMap<String, String>(t.headers);
        }
    }

    private static final class Task {
        long id;
        String url;
        String pageUrl;
        String suggestedName;
        String filename;
        String directory;
        Map<String, String> headers = new HashMap<String, String>();
        int concurrency = 4;
        String state = STATE_QUEUED;
        int done;
        int total;
        String stage = "等待下载";
        String savedPath;
        String savedUri;
        long savedSize;
        long totalBytes;
        String error;
        long createdAt;
    }

    public static final class Snapshot {
        public final long seq;
        public final long id;
        public final String state;
        public final boolean active;
        public final boolean finished;
        public final boolean cancelled;
        public final String stage;
        public final int done;
        public final int total;
        public final String savedPath;
        public final String savedUri;
        public final long savedSize;
        public final String error;

        Snapshot(long seq, long id, String state, boolean active, boolean finished, boolean cancelled,
                 String stage, int done, int total, String savedPath, String savedUri, long savedSize, String error) {
            this.seq = seq;
            this.id = id;
            this.state = state == null ? "" : state;
            this.active = active;
            this.finished = finished;
            this.cancelled = cancelled;
            this.stage = stage == null ? "" : stage;
            this.done = done;
            this.total = total;
            this.savedPath = savedPath;
            this.savedUri = savedUri;
            this.savedSize = savedSize;
            this.error = error;
        }
    }

    public static final class StartResult {
        public final long id;
        public final boolean created;
        StartResult(long id, boolean created) {
            this.id = id;
            this.created = created;
        }
    }

    public interface Listener {
        void onDownloadChanged(Snapshot snapshot);
    }

    public interface TaskListener {
        void onTasksChanged(List<TaskInfo> tasks);
    }

    private static final DownloadCenter INSTANCE = new DownloadCenter();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<Listener>();
    private final CopyOnWriteArrayList<TaskListener> taskListeners = new CopyOnWriteArrayList<TaskListener>();
    private final Object lock = new Object();
    private final ArrayList<Task> tasks = new ArrayList<Task>();
    private final Set<Long> pauseRequested = new LinkedHashSet<Long>();
    private final Set<Long> restartRequested = new LinkedHashSet<Long>();
    private final Map<Long, Task> pendingDeletes = new HashMap<Long, Task>();
    private volatile Snapshot state = new Snapshot(0, 0, "", false, false, false,
            "", 0, 0, null, null, 0, null);
    private Context app;
    private long seq = 0;
    private long nextId = 1;
    private long activeId = 0;
    private AtomicBoolean cancel = new AtomicBoolean(false);
    private long lastProgressPersist = 0;
    private long lastTaskNotifyAt = 0;

    private DownloadCenter() {}

    public static DownloadCenter get() {
        return INSTANCE;
    }

    /** 在页面 onCreate 调用；读取上次保存的任务，未完成任务转为暂停。 */
    public void init(Context context) {
        if (context == null) return;
        synchronized (lock) {
            if (app != null) return;
            app = context.getApplicationContext();
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_TASKS, "[]");
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Task t = new Task();
                    t.id = o.optLong("id", 0);
                    t.url = o.optString("url", "");
                    t.pageUrl = o.optString("pageUrl", "");
                    t.suggestedName = o.optString("suggestedName", "");
                    t.filename = o.optString("filename", "");
                    t.directory = o.isNull("directory") ? "" : o.optString("directory", "").trim();
                    t.concurrency = o.optInt("concurrency", 4);
                    t.state = o.optString("state", STATE_PAUSED);
                    t.done = o.optInt("done", 0);
                    t.total = o.optInt("total", 0);
                    t.stage = o.optString("stage", "");
                    t.savedPath = o.optString("savedPath", "");
                    t.savedUri = o.optString("savedUri", "");
                    t.savedSize = o.optLong("savedSize", 0);
                    t.totalBytes = o.optLong("totalBytes", 0);
                    t.error = o.optString("error", "");
                    t.createdAt = o.optLong("createdAt", System.currentTimeMillis());
                    JSONObject h = o.optJSONObject("headers");
                    if (h != null) {
                        java.util.Iterator<String> it = h.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            t.headers.put(k, h.optString(k, ""));
                        }
                    }
                    if (t.url == null || t.url.isEmpty() || t.id <= 0) continue;
                    if (t.directory.isEmpty()) {
                        // v2.23 之前默认保存到 Download/DSH-Go；旧任务缺目录时不能跟新默认目录走。
                        t.directory = "Download/DSH-Go";
                    } else if (!STATE_COMPLETED.equals(t.state)) {
                        // 兼容旧版本任务：如果旧默认目录里的分片明显更多，继续使用旧目录和旧缓存。
                        String base = taskBaseName(t);
                        if (!base.isEmpty()) {
                            String curDir = HlsDownloader.normalizeDir(t.directory);
                            String oldDir = "Download/DSH-Go";
                            if (!oldDir.equals(curDir)) {
                                int cur = SegmentCacheMeta.readSegments(app, curDir + "/" + base).size();
                                int old = SegmentCacheMeta.readSegments(app, oldDir + "/" + base).size();
                                if (old > cur && old > 0
                                        && (t.done <= 0
                                        || Math.abs(old - t.done) <= Math.abs(cur - t.done))) {
                                    t.directory = oldDir;
                                    t.stage = "已找到旧缓存，继续使用旧保存目录";
                                }
                            }
                        }
                    }
                    if (STATE_QUEUED.equals(t.state) || STATE_DOWNLOADING.equals(t.state)) {
                        t.state = STATE_PAUSED;
                        t.stage = "上次退出时未完成，已暂停";
                    }
                    if (STATE_PAUSED.equals(t.state) && (t.stage == null || t.stage.isEmpty())) {
                        t.stage = "已暂停";
                    }
                    if (t.totalBytes <= 0 && t.total > 0 && t.savedSize <= 0) {
                        t.totalBytes = HlsDownloader.estimateCachedBytes(app, t.suggestedName,
                                t.filename, t.directory, t.total);
                    }
                    tasks.add(t);
                    if (t.id >= nextId) nextId = t.id + 1;
                }
            } catch (Exception ignore) {}
            persistLocked();
        }
    }

    private static String taskBaseName(Task t) {
        String base = M3u8Parser.safeFileName(t.filename);
        if (base.isEmpty()) base = M3u8Parser.safeFileName(t.suggestedName);
        if (base.isEmpty()) return "";
        String low = base.toLowerCase(Locale.US);
        if (low.endsWith(".ts")) base = base.substring(0, base.length() - 3);
        else if (low.endsWith(".mp4")) base = base.substring(0, base.length() - 4);
        return base;
    }

    private Task findLocked(long id) {
        for (Task t : tasks) if (t.id == id) return t;
        return null;
    }

    public List<TaskInfo> getTasks() {
        synchronized (lock) {
            List<TaskInfo> out = new ArrayList<TaskInfo>();
            for (Task t : tasks) out.add(new TaskInfo(t));
            return out;
        }
    }

    public boolean isActive() {
        synchronized (lock) { return activeId != 0; }
    }

    public Snapshot getState() {
        return state;
    }

    /** 创建任务；同一视频已有任务时复用进度最多的那个。返回任务 id，失败返回 -1。 */
    public long start(Context context, String url, String pageUrl, Map<String, String> headers,
                      String suggestedName, String filename, String directory, int concurrency) {
        return startTask(context, url, pageUrl, headers, suggestedName, filename, directory, concurrency).id;
    }

    /** 创建任务并告知是否新建；同一视频只保留进度最多的任务，不删除其分片缓存。 */
    public StartResult startTask(Context context, String url, String pageUrl, Map<String, String> headers,
                                 String suggestedName, String filename, String directory, int concurrency) {
        if (context == null || url == null || url.trim().isEmpty()) return new StartResult(-1, false);
        init(context);
        final long id;
        final boolean created;
        final boolean resumeExisting;
        synchronized (lock) {
            String dir = directory == null || directory.trim().isEmpty()
                    ? "Download" : directory.trim();
            String key = TaskDedupe.key(url, suggestedName, filename, dir);
            Task best = null;
            long bestScore = Long.MIN_VALUE;
            ArrayList<Task> same = new ArrayList<Task>();
            for (Task t : tasks) {
                if (key.equals(TaskDedupe.key(t.url, t.suggestedName, t.filename, t.directory))) same.add(t);
            }
            for (Task t : same) {
                long score = TaskDedupe.score(STATE_COMPLETED.equals(t.state), t.done, t.total);
                if (score > bestScore) { best = t; bestScore = score; }
            }
            if (best != null) {
                for (Task d : same) {
                    if (d == best) continue;
                    tasks.remove(d);
                    if (activeId == d.id) {
                        pendingDeletes.put(d.id, d);
                        if (cancel != null) cancel.set(true);
                    }
                }
                boolean shouldRun = STATE_PAUSED.equals(best.state) || STATE_ERROR.equals(best.state);
                if (shouldRun) {
                    best.state = STATE_QUEUED;
                    best.stage = "等待下载";
                    best.error = null;
                    best.savedPath = null;
                    best.savedUri = null;
                    best.savedSize = 0;
                }
                id = best.id;
                created = false;
                resumeExisting = shouldRun;
                persistLocked();
            } else {
                Task t = new Task();
                t.id = nextId++;
                t.url = url;
                t.pageUrl = pageUrl;
                t.suggestedName = suggestedName == null ? "" : suggestedName;
                t.filename = filename == null ? "" : filename;
                t.directory = dir;
                t.concurrency = Math.max(1, Math.min(32, concurrency));
                t.createdAt = System.currentTimeMillis();
                if (headers != null) t.headers.putAll(headers);
                tasks.add(t);
                id = t.id;
                created = true;
                resumeExisting = false;
                persistLocked();
            }
        }
        notifyTasks();
        if (created || resumeExisting) pump();
        return new StartResult(id, created);
    }

    /** 单独调整某个任务的下载并发数；正在下载时会从缓存继续应用新并发。 */
    public void setConcurrency(long id, int concurrency) {
        final int c = Math.max(1, Math.min(32, concurrency));
        boolean restart = false;
        boolean changed = false;
        synchronized (lock) {
            Task t = findLocked(id);
            if (t == null || t.concurrency == c) return;
            t.concurrency = c;
            changed = true;
            if (STATE_DOWNLOADING.equals(t.state) && activeId == id) {
                restartRequested.add(id);
                if (cancel != null) cancel.set(true);
                t.stage = "正在应用并发设置…";
                seq++;
                state = snapshotOf(t, true, false, false, t.stage, null);
                restart = true;
            }
            persistLocked();
        }
        if (restart) notifyListeners();
        if (changed) notifyTasks();
    }

    private void pump() {
        final long launchId;
        synchronized (lock) {
            if (app == null || activeId != 0) return;
            Task next = null;
            for (Task t : tasks) {
                if (STATE_QUEUED.equals(t.state)) { next = t; break; }
            }
            if (next == null) return;
            activeId = next.id;
            cancel = new AtomicBoolean(false);
            pauseRequested.remove(next.id);
            next.state = STATE_DOWNLOADING;
            next.stage = "准备下载…";
            next.error = null;
            next.done = 0;
            next.total = 0;
            next.totalBytes = 0;
            launchId = next.id;
            seq++;
            state = snapshotOf(next, true, false, false, next.stage, null);
            persistLocked();
        }
        notifyTasks();
        notifyListeners();
        launch(launchId);
    }

    private void launch(final long id) {
        Context ctx;
        Task copy;
        AtomicBoolean cancelRef;
        synchronized (lock) {
            ctx = app;
            Task t = findLocked(id);
            if (ctx == null || t == null) return;
            copy = new Task();
            copy.id = t.id;
            copy.url = t.url;
            copy.pageUrl = t.pageUrl;
            copy.suggestedName = t.suggestedName;
            copy.filename = t.filename;
            copy.directory = t.directory;
            copy.concurrency = t.concurrency;
            copy.headers = new HashMap<String, String>(t.headers);
            cancelRef = cancel;
        }
        try {
            HlsDownloader.download(ctx, copy.url, copy.pageUrl, copy.headers, copy.suggestedName,
                    copy.filename, copy.directory, copy.concurrency, new HlsDownloader.Callback() {
                @Override
                public void onStage(final String text) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            updateStage(id, text);
                        }
                    });
                }

                @Override
                public void onProgress(final int done, final int total, final long estimatedTotalBytes) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            updateProgress(id, done, total, estimatedTotalBytes);
                        }
                    });
                }

                @Override
                public void onDone(final String savedPath, final long savedSize, final String savedUri) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            finishDone(id, savedPath, savedSize, savedUri);
                        }
                    });
                }

                @Override
                public void onError(final String message) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            finishError(id, message);
                        }
                    });
                }
            }, cancelRef);
        } catch (final Exception e) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    finishError(id, e.getMessage() == null ? e.toString() : e.getMessage());
                }
            });
        }
    }

    private Snapshot snapshotOf(Task t, boolean active, boolean finished, boolean cancelled,
                                String stage, String error) {
        return new Snapshot(seq, t.id, t.state, active, finished, cancelled,
                stage, t.done, t.total, t.savedPath, t.savedUri, t.savedSize, error);
    }

    private void updateStage(final long id, final String text) {
        boolean changed = false;
        synchronized (lock) {
            Task t = findLocked(id);
            if (t == null || !STATE_DOWNLOADING.equals(t.state) || activeId != id) return;
            t.stage = text == null ? "" : text;
            seq++;
            state = snapshotOf(t, true, false, false, t.stage, null);
            changed = true;
        }
        if (changed) {
            notifyListeners();
            notifyTasks();
        }
        persistProgress();
    }

    private void updateProgress(final long id, final int done, final int total, final long estimatedTotalBytes) {
        boolean notifyTasksNow;
        synchronized (lock) {
            Task t = findLocked(id);
            if (t == null || !STATE_DOWNLOADING.equals(t.state) || activeId != id) return;
            t.done = Math.max(0, done);
            t.total = Math.max(0, total);
            if (estimatedTotalBytes > 0) t.totalBytes = estimatedTotalBytes;
            t.stage = "下载中";
            seq++;
            state = snapshotOf(t, true, false, false, t.stage, null);
            long now = SystemClock.uptimeMillis();
            notifyTasksNow = now - lastTaskNotifyAt >= 250;
            if (notifyTasksNow) lastTaskNotifyAt = now;
        }
        notifyListeners();
        if (notifyTasksNow) notifyTasks();
        persistProgress();
    }

    private void finishDone(final long id, final String path, final long size, final String savedUri) {
        boolean found = false;
        synchronized (lock) {
            Task t = findLocked(id);
            if (t != null) {
                t.state = STATE_COMPLETED;
                t.savedPath = path;
                t.savedSize = size;
                t.totalBytes = size > 0 ? size : t.totalBytes;
                t.savedUri = savedUri;
                t.stage = "";
                t.error = null;
                t.done = t.total;
                seq++;
                state = snapshotOf(t, false, true, false, "", null);
                found = true;
            }
            if (activeId == id) {
                activeId = 0;
                cancel = null;
                pauseRequested.remove(id);
            }
            restartRequested.remove(id);
            Task deleted = pendingDeletes.remove(id);
            if (deleted != null) {
                seq++;
                state = new Snapshot(seq, id, "deleted", false, false, true,
                        "", 0, 0, null, null, 0, null);
                persistLocked();
                notifyTasksOnMain();
                notifyListeners();
                cleanupTaskCache(deleted);
                main.post(new Runnable() {
                    @Override public void run() { pump(); }
                });
                return;
            }
            persistLocked();
        }
        if (found) {
            notifyTasks();
            notifyListeners();
        }
        pump();
    }

    private void finishError(final long id, final String message) {
        final Task removedTask;
        final boolean notify;
        synchronized (lock) {
            Task t = findLocked(id);
            removedTask = pendingDeletes.remove(id);
            boolean pause = pauseRequested.remove(id);
            boolean restart = restartRequested.remove(id);
            if (activeId == id) {
                activeId = 0;
                cancel = null;
            }
            if (t == null) {
                if (removedTask != null) {
                    seq++;
                    state = new Snapshot(seq, removedTask.id, "deleted", false, false, true,
                            "", removedTask.done, removedTask.total, null, null, 0, null);
                }
                notify = false;
            } else if (removedTask != null) {
                tasks.remove(t);
                notifyTasksOnMain();
                notify = false;
            } else if (restart) {
                t.state = STATE_QUEUED;
                t.stage = "等待下载";
                t.error = null;
                seq++;
                state = snapshotOf(t, false, false, false, t.stage, null);
                notify = true;
            } else if (pause) {
                t.state = STATE_PAUSED;
                t.stage = "已暂停";
                t.error = null;
                seq++;
                state = snapshotOf(t, false, false, false, t.stage, null);
                notify = true;
            } else {
                boolean wasCancel = "已取消".equals(message);
                t.state = wasCancel ? STATE_PAUSED : STATE_ERROR;
                t.stage = "";
                t.error = wasCancel ? null : (message == null ? "未知错误" : message);
                seq++;
                state = snapshotOf(t, false, false, wasCancel, "", t.error);
                notify = true;
            }
            persistLocked();
        }
        if (removedTask != null) cleanupTaskCache(removedTask);
        if (removedTask != null && findTaskState(id) == null) notifyListeners();
        if (notify) {
            notifyTasks();
            notifyListeners();
        }
        pump();
    }

    /** 任务被手动删除后清理分片缓存目录和分片文件，不触碰已合并的成片。 */
    private void cleanupTaskCache(final Task t) {
        if (app == null || t == null) return;
        final Context ctx = app;
        final String suggested = t.suggestedName;
        final String filename = t.filename;
        final String dir = t.directory;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    HlsDownloader.deletePartialCache(ctx, suggested, filename, dir);
                } catch (Exception ignore) {}
            }
        }, "cleanup-task-cache").start();
    }

    private String findTaskState(long id) {
        synchronized (lock) {
            Task t = findLocked(id);
            return t == null ? null : t.state;
        }
    }

    public void pause(long id) {
        boolean notifySnapshot = false;
        synchronized (lock) {
            Task t = findLocked(id);
            if (t == null) return;
            if (STATE_QUEUED.equals(t.state) || STATE_DOWNLOADING.equals(t.state)) {
                t.state = STATE_PAUSED;
                t.stage = "已暂停";
                t.error = null;
                if (activeId == id) {
                    restartRequested.remove(id);
                    pauseRequested.add(id);
                    if (cancel != null) cancel.set(true);
                    seq++;
                    state = snapshotOf(t, false, false, false, t.stage, null);
                    notifySnapshot = true;
                }
            } else {
                return;
            }
            persistLocked();
        }
        notifyTasks();
        if (notifySnapshot) notifyListeners();
    }

    public void resume(Context context, long id) {
        init(context);
        boolean changed = false;
        synchronized (lock) {
            Task t = findLocked(id);
            if (t == null) return;
            if (STATE_PAUSED.equals(t.state) || STATE_ERROR.equals(t.state)) {
                t.state = STATE_QUEUED;
                t.stage = "等待下载";
                t.error = null;
                t.savedPath = null;
                t.savedUri = null;
                t.savedSize = 0;
                pauseRequested.remove(id);
                if (activeId == id) restartRequested.add(id);
                changed = true;
                persistLocked();
            }
        }
        if (changed) notifyTasks();
        pump();
    }

    public void delete(long id) {
        final Task removed;
        final boolean activeTask;
        synchronized (lock) {
            Task t = findLocked(id);
            if (t == null) return;
            tasks.remove(t);
            activeTask = activeId == id;
            if (activeTask) {
                pendingDeletes.put(id, t);
                if (cancel != null) cancel.set(true);
            }
            removed = activeTask ? null : t;
            persistLocked();
        }
        notifyTasks();
        if (removed != null) cleanupTaskCache(removed);
    }

    // 兼容旧调用：取消当前正在运行的任务（等价于暂停）
    public void cancel() {
        long id;
        synchronized (lock) { id = activeId; }
        if (id != 0) pause(id);
    }

    private void persistProgress() {
        long now = System.currentTimeMillis();
        synchronized (lock) {
            if (now - lastProgressPersist < 1200) return;
            lastProgressPersist = now;
            persistLocked();
        }
    }

    private void persistLocked() {
        if (app == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (Task t : tasks) {
                JSONObject o = new JSONObject();
                o.put("id", t.id);
                o.put("url", t.url);
                o.put("pageUrl", t.pageUrl == null ? "" : t.pageUrl);
                o.put("suggestedName", t.suggestedName == null ? "" : t.suggestedName);
                o.put("filename", t.filename == null ? "" : t.filename);
                o.put("directory", t.directory == null ? "Download/DSH-Go" : t.directory);
                o.put("concurrency", t.concurrency);
                o.put("state", t.state);
                o.put("done", t.done);
                o.put("total", t.total);
                o.put("stage", t.stage == null ? "" : t.stage);
                o.put("savedPath", t.savedPath == null ? "" : t.savedPath);
                o.put("savedUri", t.savedUri == null ? "" : t.savedUri);
                o.put("savedSize", t.savedSize);
                o.put("totalBytes", t.totalBytes);
                o.put("error", t.error == null ? "" : t.error);
                o.put("createdAt", t.createdAt);
                JSONObject h = new JSONObject();
                for (Map.Entry<String, String> e : t.headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) h.put(e.getKey(), e.getValue());
                }
                o.put("headers", h);
                arr.put(o);
            }
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_TASKS, arr.toString()).apply();
        } catch (Exception ignore) {}
    }

    private void notifyTasksOnMain() {
        if (Looper.myLooper() == Looper.getMainLooper()) notifyTasks();
        else main.post(new Runnable() { @Override public void run() { notifyTasks(); } });
    }

    public void addListener(Listener listener) {
        if (listener == null) return;
        listeners.addIfAbsent(listener);
        listener.onDownloadChanged(state);
    }

    public void removeListener(Listener listener) {
        if (listener != null) listeners.remove(listener);
    }

    public void addTaskListener(TaskListener listener) {
        if (listener == null) return;
        taskListeners.addIfAbsent(listener);
        listener.onTasksChanged(getTasks());
    }

    public void removeTaskListener(TaskListener listener) {
        if (listener != null) taskListeners.remove(listener);
    }

    private void notifyTasks() {
        final List<TaskInfo> list = getTasks();
        if (Looper.myLooper() == Looper.getMainLooper()) dispatchTasks(list);
        else main.post(new Runnable() { @Override public void run() { dispatchTasks(list); } });
    }

    private void dispatchTasks(List<TaskInfo> list) {
        for (TaskListener l : taskListeners) {
            try { l.onTasksChanged(list); } catch (Exception ignore) {}
        }
    }

    private void notifyListeners() {
        final Snapshot snapshot = state;
        if (Looper.myLooper() == Looper.getMainLooper()) dispatch(snapshot);
        else main.post(new Runnable() { @Override public void run() { dispatch(snapshot); } });
    }

    private void dispatch(Snapshot snapshot) {
        for (Listener l : listeners) {
            try { l.onDownloadChanged(snapshot); } catch (Exception ignore) {}
        }
    }
}
