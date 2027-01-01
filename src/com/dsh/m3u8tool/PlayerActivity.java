package com.dsh.m3u8tool;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.DialogInterface;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** 全屏播放器：进度预览、横竖屏、倍速滑条、长按 2x、亮度/音量手势、锁定、截图。 */
public class PlayerActivity extends Activity {
    private static final float[] SPEEDS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] SPEED_LABELS = {"0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};
    private static final int MODE_NONE = 0;
    private static final int MODE_BRIGHT = 1;
    private static final int MODE_VOLUME = 2;
    private static final int MODE_SEEK = 3;
    private static final int SEEK_RANGE_MS = 120000;
    private static final int SKIP_BUTTON_MS = 10000;

    private VideoView video;
    private MediaPlayer mp;
    private FrameLayout controls;
    private View gesture;
    private TextView titleView;
    private ImageButton playBtn;
    private ImageButton bottomPlayBtn;
    private ImageButton backBtn;
    private ImageButton forwardBtn;
    private TextView resetZoomBtn;
    private LinearLayout topBar, bottomBar, seekRow;
    private View videoViewport;
    private boolean leftControlsShown = true;
    private final VideoTransform videoTransform = new VideoTransform();
    private int viewportWidth, viewportHeight;
    private final VideoTransform.PinchSession pinch = new VideoTransform.PinchSession();
    private TextView orientBtn;
    private TextView downloadBtn;
    private TextView exportBtn;
    private TextView lockBtn;
    private TextView speedBtn;
    private TextView hqShotBtn;
    private boolean hqScreenshot = false;
    private TextView curTimeView;
    private TextView durTimeView;
    private TextView hud;
    private TextView lockOverlay;
    private LinearLayout leftBar;
    private ProgressBar buffering;
    private CachedSeekBar seekBar;
    private FrameLayout previewBox;
    private ImageView previewImage;
    private TextView previewTime;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private volatile String url;
    private String downloadDir;
    private String downloadName;
    private int downloadConcurrency = 4;
    private Map<String, String> headers = new HashMap<>();
    private volatile PlaybackProxy proxy;
    private volatile LocalHlsProxy localProxy;
    private Uri localUri;
    private Uri localTreeUri;
    private boolean localMode = false;
    private boolean localPlaylist = false;
    private boolean localFallbackTried = false;
    private ArrayList<String> localQueue;
    private int localQueueIndex = 0;
    private boolean mergedExport = false;
    private boolean exporting = false;
    private String exportBaseName = "合并视频";
    private String pendingExportBase = "合并视频";
    private String localPlayUrl;
    private String progressKey;
    private String progressKeyAlt;
    private long lastProgressSave = 0;
    private int lastKnownPosition = 0;
    private int pendingRestorePos = -1;
    private long restoreStartedAt = 0;
    private boolean prepared = false;
    private boolean completed = false;
    private volatile boolean destroyed = false;
    private int durationMs = 0;
    private boolean controlsVisible = true;
    private boolean dragging = false;
    private boolean longPressActive = false;
    private boolean wasPlayingOnPause = false;
    private boolean pendingPauseAfterPrepare = false;
    private boolean locked = false;
    private int speedIndex = 1;
    private float currentSpeed = 1.0f;

    private AudioManager audioManager;
    private int maxVolume = 15;
    private float volumeLevel = 0.5f;
    private float brightness = 0.5f;
    private float downX, downY, lastY;
    private int sideMode = MODE_NONE;
    private boolean fingerDown = false;
    private boolean tapMoved = false;
    private float lastTapX = 0f;
    private float lastTapY = 0f;
    private long lastTapUpTime = 0;
    private int seekStartPos = 0;
    private int seekTargetPos = 0;
    private int recentSkipTarget = -1;
    private long recentSkipAt;

    private final ExecutorService previewExec = Executors.newSingleThreadExecutor();
    private final ExecutorService cacheExec = Executors.newSingleThreadExecutor();
    private volatile boolean cacheScanRunning = false;
    private boolean allCacheToastShown = false;
    private DownloadCenter.Listener downloadListener;
    private boolean sawActiveDownload = false;
    private long lastHandledDownloadSeq = -1;
    private final AtomicInteger previewToken = new AtomicInteger(0);
    private MediaMetadataRetriever previewRetriever;
    private final Runnable previewRunnable = new Runnable() {
        @Override
        public void run() {
            if (dragging) requestPreview(seekBar.getProgress());
        }
    };

    private final Runnable hideRunnable = new Runnable() {
        @Override
        public void run() {
            if (dragging || longPressActive || pinch.active) return;
            controlsVisible = false;
            controls.setVisibility(View.GONE);
        }
    };

    private final Runnable singleTapRunnable = new Runnable() {
        @Override
        public void run() {
            toggleControls();
        }
    };

    private final Runnable hideHudRunnable = new Runnable() {
        @Override
        public void run() {
            hud.setVisibility(View.GONE);
        }
    };

    private final Runnable hideLeftRunnable = new Runnable() {
        @Override
        public void run() {
            setLeftControlsVisible(false);
        }
    };

    private final Runnable longPressRunnable = new Runnable() {
        @Override public void run() {
            if (locked || !fingerDown || pinch.active || !video.isPlaying()) return;
            longPressActive = true;
            showHud("2.0x 快进中…");
            applySpeed(2.0f, true);
        }
    };

    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            if (prepared) {
                if (!dragging) {
                    // HLS 刚 prepared 时时长可能未知，运行中拿到真实时长后补上进度条
                    int realDur = video.getDuration();
                    if (realDur > 0 && realDur != durationMs) {
                        durationMs = realDur;
                        seekBar.setMax(Math.max(1, realDur));
                        durTimeView.setText(fmt(realDur));
                    }
                    int pos = video.getCurrentPosition();
                    if (pos < 0) pos = 0;
                    // 切后台返回时 VideoView 可能已重建、暂时未就绪并返回 0；
                    // 此时不能用 0 覆盖已有有效进度，否则 onPrepared 会从头开始
                    boolean staleZero = pos == 0 && lastKnownPosition > 0 && !completed && pendingRestorePos < 0;
                    if (pendingRestorePos < 0 && !completed && !staleZero) lastKnownPosition = pos;
                    if (!staleZero) {
                        if (seekBar.getMax() > 0) seekBar.setProgress(Math.min(pos, seekBar.getMax()));
                        curTimeView.setText(fmt(pos));
                    }
                    long now = SystemClock.uptimeMillis();
                    if (pendingRestorePos >= 0) {
                        boolean reached = pos >= pendingRestorePos - PlayProgress.RESTORE_TOLERANCE_MS;
                        // 长时间没到位且真实进度已经前进，说明 seek 失败，不能永远用旧目标挡住保存
                        boolean stalledPastTarget = now - restoreStartedAt >= 20000 && pos > 3000;
                        if (reached || stalledPastTarget) pendingRestorePos = -1;
                    }
                    if (pendingRestorePos < 0 && !completed && now - lastProgressSave > 2000) {
                        lastProgressSave = now;
                        if (!staleZero) saveProgress(pos);
                    }
                }
                handler.postDelayed(this, 500);
            }
        }
    };

    private final Runnable cacheScanRunnable = new Runnable() {
        @Override
        public void run() {
            if (localMode) return;
            final PlaybackProxy p = proxy;
            if (p == null || destroyed) {
                if (!destroyed) handler.postDelayed(this, 1500);
                return;
            }
            if (!cacheScanRunning) {
                cacheScanRunning = true;
                if (destroyed) return;
                try {
                    cacheExec.execute(new Runnable() {
                        @Override
                        public void run() {
                            PlaybackProxy.CacheRanges tmp;
                            try {
                                tmp = p.getCachedRanges();
                            } catch (Exception e) {
                                tmp = null;
                            }
                            final PlaybackProxy.CacheRanges info = tmp;
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    cacheScanRunning = false;
                                    if (isFinishing() || isDestroyed() || proxy != p) return;
                                    if (info != null) seekBar.setCachedRanges(info.ranges, info.totalMs);
                                }
                            });
                        }
                    });
                } catch (Exception e) {
                    cacheScanRunning = false;
                }
            }
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DownloadCenter.get().init(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            maxVolume = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            volumeLevel = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) maxVolume;
        }
        brightness = initBrightness();

        buildUi();
        applyImmersive();

        url = getIntent().getStringExtra("url");
        final String pageUrl = getIntent().getStringExtra("pageUrl");
        String localUriStr = getIntent().getStringExtra("localUri");
        if (localUriStr != null && !localUriStr.isEmpty()) {
            localUri = Uri.parse(localUriStr);
            localMode = true;
            localPlaylist = getIntent().getBooleanExtra("localPlaylist", false);
            String treeStr = getIntent().getStringExtra("treeUri");
            if (treeStr != null && !treeStr.isEmpty()) localTreeUri = Uri.parse(treeStr);
        }
        ArrayList<String> queue = getIntent().getStringArrayListExtra("localQueue");
        if (queue != null && !queue.isEmpty()) {
            localQueue = queue;
            localQueueIndex = 0;
            localUri = Uri.parse(queue.get(0));
            localMode = true;
            localPlaylist = false;
        }
        mergedExport = getIntent().getBooleanExtra("merged", false);
        String exportName = getIntent().getStringExtra("exportName");
        if (exportName != null && !exportName.trim().isEmpty()) {
            exportBaseName = exportName.trim();
            pendingExportBase = exportBaseName;
        }
        String title = getIntent().getStringExtra("title");
        titleView.setText(TextUtils.isEmpty(title) ? (localMode ? "本地播放" : "在线播放") : title);
        if (localQueue != null) titleView.setText("顺序播放 1/" + localQueue.size());
        @SuppressWarnings("unchecked")
        HashMap<String, String> hs = (HashMap<String, String>) getIntent().getSerializableExtra("headers");
        if (hs != null) headers = new HashMap<String, String>(hs);
        // 原生播放器默认 UA 常被 CDN 当成盗链拒绝，这里补齐与 WebView 一致的浏览器 UA
        boolean hasUa = false;
        for (String k : headers.keySet()) {
            if (k != null && k.equalsIgnoreCase("User-Agent")) {
                hasUa = true;
                break;
            }
        }
        if (!hasUa) {
            String ua = null;
            try {
                ua = WebSettings.getDefaultUserAgent(this);
            } catch (Exception ignore) {}
            headers.put("User-Agent", ua == null || ua.isEmpty() ? HttpUtil.UA : ua);
        }
        boolean hasAccept = false;
        for (String k : headers.keySet()) {
            if (k != null && k.equalsIgnoreCase("Accept")) {
                hasAccept = true;
                break;
            }
        }
        if (!hasAccept) headers.put("Accept", "*/*");

        if (!localMode && (url == null || url.trim().isEmpty())) {
            toast("无效的视频地址");
            finish();
            return;
        }
        if (localMode) {
            downloadBtn.setVisibility(View.GONE);
            if (mergedExport) exportBtn.setVisibility(View.VISIBLE);
        }
        final String cacheDir = getIntent().getStringExtra("dir");
        final String cacheName = getIntent().getStringExtra("name");
        downloadDir = cacheDir;
        downloadName = cacheName;
        downloadConcurrency = getIntent().getIntExtra("conc", 4);
        if (localMode) {
            if (!localPlaylist) setupLocalDirectKeys();
            downloadDir = null;
            downloadName = null;
        } else {
            progressKey = PlayProgress.urlKey(M3u8Parser.stableUrl(url));
            progressKeyAlt = progressKey;
        }
        buffering.setVisibility(View.VISIBLE);
        downloadListener = new DownloadCenter.Listener() {
            @Override
            public void onDownloadChanged(final DownloadCenter.Snapshot s) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        applyDownloadState(s);
                    }
                });
            }
        };

        video.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp0) {
                mp = mp0;
                prepared = true;
                completed = false;
                int rawDur = video.getDuration();
                durationMs = rawDur;
                int dur = rawDur;
                if (dur <= 0) dur = 1;
                seekBar.setMax(dur);
                durTimeView.setText(fmt(dur));
                buffering.setVisibility(View.GONE);
                // 恢复上次观看到的位置：优先按视频指纹 key，旧记录回退到 URL key，绝不取两者最大值
                int savedPos = 0;
                if (pendingRestorePos < 0) {
                    try {
                        android.content.SharedPreferences sp =
                                getSharedPreferences("play_progress", MODE_PRIVATE);
                        boolean hasPrimary = progressKey != null && sp.contains(progressKey);
                        int primary = hasPrimary ? sp.getInt(progressKey, 0) : 0;
                        boolean hasAlt = progressKeyAlt != null && sp.contains(progressKeyAlt);
                        int alt = hasAlt ? sp.getInt(progressKeyAlt, 0) : 0;
                        savedPos = PlayProgress.chooseSaved(hasPrimary, primary, hasAlt, alt);
                    } catch (Exception ignore) {}
                }
                mp0.setOnSeekCompleteListener(new MediaPlayer.OnSeekCompleteListener() {
                    @Override
                    public void onSeekComplete(MediaPlayer seekMp) {
                        if (pendingRestorePos >= 0) {
                            int restorePos = pendingRestorePos;
                            pendingRestorePos = -1;
                            lastKnownPosition = restorePos;
                            lastProgressSave = SystemClock.uptimeMillis();
                            saveProgress(restorePos);
                        }
                    }
                });
                int target = pendingRestorePos >= 0
                        ? PlayProgress.restoreTarget(pendingRestorePos, rawDur)
                        : PlayProgress.restoreTarget(savedPos, rawDur);
                if (target > 0) {
                    pendingRestorePos = target;
                    restoreStartedAt = SystemClock.uptimeMillis();
                    video.seekTo(target);
                    if (seekBar.getMax() > 0) seekBar.setProgress(Math.min(target, seekBar.getMax()));
                    curTimeView.setText(fmt(target));
                    showHud("已恢复上次进度 " + fmt(target));
                }
                // 刚 prepared 时播放器位置还是 0，先别让进度保存把恢复点覆盖掉
                lastProgressSave = SystemClock.uptimeMillis();
                video.start();
                applySpeed(currentSpeed, false);
                if (pendingPauseAfterPrepare) {
                    pendingPauseAfterPrepare = false;
                    video.pause();
                }
                updatePlayButton();
                showControls();
                if (localMode) {
                    if (durationMs > 0) {
                        seekBar.setCachedRanges(Collections.singletonList(new long[]{0, durationMs}), durationMs);
                    }
                } else {
                    handler.removeCallbacks(cacheScanRunnable);
                    handler.post(cacheScanRunnable);
                }
                handler.post(progressRunnable);
            }
        });
        video.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp0) {
                if (localMode && localQueue != null && localQueueIndex + 1 < localQueue.size()) {
                    pendingRestorePos = -1;
                    saveProgress(0, true);
                    localQueueIndex++;
                    startNextLocalQueue();
                    return;
                }
                pendingRestorePos = -1;
                lastKnownPosition = 0;
                completed = true;
                updatePlayButton();
                saveProgress(0, true);
                seekBar.setProgress(seekBar.getMax());
                curTimeView.setText(durTimeView.getText());
                handler.removeCallbacks(hideRunnable);
                controlsVisible = true;
                controls.setVisibility(View.VISIBLE);
                showLeftBar();
            }
        });
        video.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp0, int what, int extra) {
                buffering.setVisibility(View.GONE);
                if (localMode && localQueue != null && localQueueIndex + 1 < localQueue.size()) {
                    toast("跳过无法播放的文件，播放下一个");
                    saveProgress(0, true);
                    localQueueIndex++;
                    startNextLocalQueue();
                    return true;
                }
                if (localMode && !localPlaylist && !localFallbackTried) {
                    localFallbackTried = true;
                    toast("内置播放器不支持此格式，尝试用其他播放器打开");
                    openExternally();
                    finish();
                    return true;
                }
                toast(localMode ? "本地缓存播放失败（可能加密/格式不受支持）" : "播放失败（可能格式 / 防盗链不受支持）");
                finish();
                return true;
            }
        });
        video.setOnInfoListener(new MediaPlayer.OnInfoListener() {
            @Override
            public boolean onInfo(MediaPlayer mp0, int what, int extra) {
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    buffering.setVisibility(View.VISIBLE);
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                        || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    buffering.setVisibility(View.GONE);
                }
                return false;
            }
        });
        if (localMode) {
            if (localPlaylist) {
                buffering.setVisibility(View.VISIBLE);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        LocalHlsProxy lp = null;
                        try {
                            lp = new LocalHlsProxy(PlayerActivity.this, localUri, localTreeUri);
                            lp.prepare();
                            if (destroyed || isFinishing() || isDestroyed()) {
                                lp.stop();
                                return;
                            }
                            localProxy = lp;
                            localPlayUrl = lp.getLocalUrl();
                            final String contentKey = PlayProgress.contentKey(lp.getVideoFingerprint());
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (destroyed || isFinishing() || isDestroyed()) return;
                                    if (contentKey != null) progressKey = contentKey;
                                    video.setVideoURI(Uri.parse(localPlayUrl));
                                }
                            });
                        } catch (final Exception e) {
                            if (lp != null) lp.stop();
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (destroyed || isFinishing() || isDestroyed()) return;
                                    toast("本地缓存无法播放：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
                                    finish();
                                }
                            });
                        }
                    }
                }, "local-hls-prepare").start();
            } else {
                video.setVideoURI(localUri);
            }
            return;
        }
        // 通过本地代理播放：分片带正确请求头下载并缓存到下载目录，后续可复用
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Map<String, String> hcopy = new HashMap<String, String>(headers);
                PlaybackProxy pp = new PlaybackProxy(PlayerActivity.this, url, pageUrl, hcopy, cacheDir, cacheName);
                pp.setCacheListener(new PlaybackProxy.CacheListener() {
                    @Override
                    public void onAllCached() {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed || isFinishing() || isDestroyed() || localMode || allCacheToastShown) return;
                                allCacheToastShown = true;
                                toast("已全部缓存完毕可以点击下载以保存完整视频");
                            }
                        });
                    }
                });
                try {
                    pp.prepare();
                    if (isFinishing() || isDestroyed() || localMode) {
                        pp.stop();
                        return;
                    }
                    proxy = pp;
                    localPlayUrl = pp.getLocalUrl();
                    final String contentKey = PlayProgress.contentKey(pp.getVideoFingerprint());
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing() || isDestroyed() || localMode) return;
                            // 内容指纹主键必须在 onPrepared 读进度和任何保存之前生效
                            if (contentKey != null) progressKey = contentKey;
                            video.setVideoURI(Uri.parse(localPlayUrl));
                        }
                    });
                } catch (final Exception e) {
                    pp.stop();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing() || isDestroyed()) return;
                            // 代理失败时退回系统播放器直连
                            localPlayUrl = null;
                            video.setVideoURI(Uri.parse(url), headers);
                            toast("缓存播放准备失败，改用直连：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
                        }
                    });
                }
            }
        }, "play-proxy-prepare").start();
    }

    private float initBrightness() {
        float b = getWindow().getAttributes().screenBrightness;
        if (b < 0) {
            try {
                b = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS) / 255f;
            } catch (Exception e) {
                b = 0.5f;
            }
        }
        return Math.max(0.05f, Math.min(1f, b));
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable round(int fill, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView mkText(String text, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(8), dp(2), dp(8), dp(2));
        return t;
    }

    private TextView mkButton(String text, float sizeSp) {
        TextView b = mkText(text, sizeSp, Color.WHITE, true);
        b.setMinHeight(dp(28));
        GradientDrawable shape = round(0xB3202E50, 10);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private ImageButton mkIconButton(int icon, String description, boolean edge) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setContentDescription(description);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setPadding(dp(edge ? 10 : 5), dp(4), dp(edge ? 10 : 5), dp(4));
        GradientDrawable background = round(edge ? 0x74202E50 : Color.TRANSPARENT, 9);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x337CD9EE),
                background, round(Color.WHITE, 9)));
        button.setMinimumWidth(0);
        button.setMinimumHeight(dp(28));
        button.setFocusable(true);
        return button;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void setupLocalDirectKeys() {
        String u = localUri == null ? "" : localUri.toString();
        String oldKey = PlayProgress.contentKey("local:" + u);
        String stable = localStableId(localUri);
        if (stable != null) {
            // 主键用 文件名+大小：同一文件即使下次拿到不同 SAF/MediaStore URI 也能恢复进度
            progressKey = PlayProgress.contentKey(stable);
            progressKeyAlt = oldKey;
        } else {
            progressKey = oldKey;
            progressKeyAlt = PlayProgress.urlKey(u);
        }
    }

    /** 本地直连视频的稳定标识；尽量不用会随系统选择器变化的 URI。 */
    private String localStableId(Uri uri) {
        if (uri == null) return null;
        String name = null;
        long size = -1;
        try {
            if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
                java.io.File f = new java.io.File(uri.getPath());
                name = f.getName();
                size = f.length();
            }
        } catch (Exception ignore) {}
        if (name == null || name.isEmpty()) {
            android.database.Cursor c = null;
            try {
                c = getContentResolver().query(uri,
                        new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                        null, null, null);
                if (c != null && c.moveToFirst()) {
                    int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int si = c.getColumnIndex(OpenableColumns.SIZE);
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni);
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
                }
            } catch (Exception ignore) {
            } finally {
                try { if (c != null) c.close(); } catch (Exception ignore) {}
            }
        }
        if (name == null || name.isEmpty()) return null;
        return "local-stable:" + name + ":" + size;
    }

    private void startNextLocalQueue() {
        if (localQueue == null || localQueueIndex < 0 || localQueueIndex >= localQueue.size()) return;
        pendingRestorePos = -1;
        lastKnownPosition = 0;
        completed = false;
        prepared = false;
        localFallbackTried = false;
        localUri = Uri.parse(localQueue.get(localQueueIndex));
        recentSkipTarget = -1;
        videoTransform.reset();
        applyVideoTransform();
        setupLocalDirectKeys();
        titleView.setText("顺序播放 " + (localQueueIndex + 1) + "/" + localQueue.size());
        buffering.setVisibility(View.VISIBLE);
        seekBar.setProgress(0);
        curTimeView.setText("00:00");
        durTimeView.setText("00:00");
        video.setVideoURI(localUri);
    }

    private void saveProgress(int pos) {
        saveProgress(pos, false);
    }

    private void saveProgress(int pos, boolean sync) {
        if (progressKey == null) return;
        try {
            int value = Math.max(0, pos);
            android.content.SharedPreferences.Editor e = getSharedPreferences("play_progress", MODE_PRIVATE)
                    .edit().putInt(progressKey, value);
            if (progressKeyAlt != null && !progressKeyAlt.equals(progressKey)) {
                e.putInt(progressKeyAlt, value);
            }
            if (sync) e.commit();
            else e.apply();
        } catch (Exception ignore) {}
    }

    /** 恢复进度还没 seek 到位时，别把 0 当成新进度覆盖掉。 */
    private int progressToSave() {
        if (completed) return 0;
        int pos = video.getCurrentPosition();
        return PlayProgress.positionToSave(pendingRestorePos >= 0, pendingRestorePos, pos);
    }

    private void showHud(String text) {
        hud.setText(text);
        hud.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideHudRunnable);
        handler.postDelayed(hideHudRunnable, 900);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setClipChildren(true);
        // Once a gesture starts on the video, the second pointer must not be
        // dispatched to a different overlay button and trigger an unrelated click.
        root.setMotionEventSplittingEnabled(false);
        videoViewport = root;

        video = new VideoView(this);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        vlp.gravity = Gravity.CENTER;
        root.addView(video, vlp);
        // VideoView is a SurfaceView. Only apply post-layout scale/translation
        // to that surface; neither the controls nor gestures are transformed.
        View.OnLayoutChangeListener geometryListener = new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                    int oldL, int oldT, int oldR, int oldB) {
                handler.removeCallbacks(syncVideoGeometry);
                handler.post(syncVideoGeometry);
            }
        };
        root.addOnLayoutChangeListener(geometryListener);
        video.addOnLayoutChangeListener(geometryListener);

        gesture = new View(this);
        gesture.setBackgroundColor(Color.TRANSPARENT);
        root.addView(gesture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setupGestures();

        controls = new FrameLayout(this);
        controls.setMotionEventSplittingEnabled(false);
        root.addView(controls, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶栏
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xB3090E23);
        topBar.setPadding(dp(8), dp(4), dp(8), dp(4));
        TextView closeBtn = mkText("✕", 18, Color.WHITE, true);
        closeBtn.setShadowLayer(dp(2), 0, dp(1), 0xDD000000);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(closeBtn, new LinearLayout.LayoutParams(dp(31), ViewGroup.LayoutParams.WRAP_CONTENT));
        titleView = mkText("在线播放", 14, Color.WHITE, true);
        titleView.setGravity(Gravity.CENTER_VERTICAL);
        titleView.setShadowLayer(dp(2), 0, dp(1), 0xDD000000);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(2);
        topBar.addView(titleView, tlp);
        downloadBtn = mkButton("下载", 12);
        downloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startPlayerDownload();
            }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = dp(4);
        topBar.addView(downloadBtn, dlp);
        exportBtn = mkButton("导出", 12);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportMerged();
            }
        });
        exportBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.leftMargin = dp(4);
        topBar.addView(exportBtn, elp);
        orientBtn = mkButton("横屏", 12);
        orientBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleOrientation();
            }
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = dp(4);
        topBar.addView(orientBtn, olp);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP;
        controls.addView(topBar, topLp);

        // 底栏
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setBackgroundColor(0xB3090E23);
        bottomBar.setPadding(dp(12), dp(6), dp(12), dp(8));

        // 拖动预览小窗
        previewBox = new FrameLayout(this);
        previewBox.setBackground(round(0xCC000000, 8));
        previewBox.setVisibility(View.GONE);
        ImageView pv = new ImageView(this);
        pv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        previewImage = pv;
        previewBox.addView(pv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        previewTime = mkText("00:00", 11, Color.WHITE, true);
        previewTime.setBackgroundColor(0x80000000);
        previewTime.setPadding(dp(4), 0, dp(4), 0);
        FrameLayout.LayoutParams ptlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(20));
        ptlp.gravity = Gravity.BOTTOM | Gravity.END;
        previewBox.addView(previewTime, ptlp);
        LinearLayout.LayoutParams pvlp = new LinearLayout.LayoutParams(dp(160), dp(90));
        pvlp.gravity = Gravity.CENTER_HORIZONTAL;
        pvlp.bottomMargin = dp(4);
        bottomBar.addView(previewBox, pvlp);

        seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        backBtn = mkIconButton(R.drawable.ic_replay_10, "快退 10 秒", false);
        bottomPlayBtn = mkIconButton(R.drawable.ic_play, "播放", false);
        forwardBtn = mkIconButton(R.drawable.ic_forward_10, "快进 10 秒", false);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { skipBy(-SKIP_BUTTON_MS); }
        });
        bottomPlayBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlayFromControl(); }
        });
        forwardBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { skipBy(SKIP_BUTTON_MS); }
        });
        seekRow.addView(backBtn, new LinearLayout.LayoutParams(dp(30), dp(28)));
        seekRow.addView(bottomPlayBtn, new LinearLayout.LayoutParams(dp(30), dp(28)));
        seekRow.addView(forwardBtn, new LinearLayout.LayoutParams(dp(30), dp(28)));
        curTimeView = mkText("00:00", 12, Color.WHITE, false);
        curTimeView.setShadowLayer(dp(2), 0, dp(1), 0xD9000000);
        curTimeView.setPadding(dp(3), 0, dp(3), 0);
        seekRow.addView(curTimeView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        seekBar = new CachedSeekBar(this);
        seekBar.setMax(1);
        seekBar.setThumbTintList(ColorStateList.valueOf(UiTheme.CYAN));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    curTimeView.setText(fmt(progress));
                    if (dragging) {
                        previewTime.setText(fmt(progress));
                        handler.removeCallbacks(previewRunnable);
                        handler.postDelayed(previewRunnable, 120);
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                dragging = true;
                recentSkipTarget = -1;
                pendingRestorePos = -1;
                handler.removeCallbacks(hideRunnable);
                handler.removeCallbacks(previewRunnable);
                handler.postDelayed(previewRunnable, 80);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                dragging = false;
                handler.removeCallbacks(previewRunnable);
                previewBox.setVisibility(View.GONE);
                lastKnownPosition = Math.max(0, sb.getProgress());
                if (prepared) {
                    video.seekTo(sb.getProgress());
                    if (video.isPlaying()) applySpeed(currentSpeed, false);
                }
                scheduleHide();
            }
        });
        seekRow.addView(seekBar, new LinearLayout.LayoutParams(0, dp(31), 1f));
        durTimeView = mkText("00:00", 12, Color.WHITE, false);
        durTimeView.setShadowLayer(dp(2), 0, dp(1), 0xD9000000);
        durTimeView.setPadding(dp(3), 0, 0, 0);
        seekRow.addView(durTimeView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bottomBar.addView(seekRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bottomLp.gravity = Gravity.BOTTOM;
        controls.addView(bottomBar, bottomLp);

        buffering = new ProgressBar(this);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(37), dp(37));
        blp.gravity = Gravity.CENTER;
        buffering.setVisibility(View.GONE);
        controls.addView(buffering, blp);

        // 左侧边缘：播放 / 截图 / 锁定 / 倍速 / 恢复，控制项自动隐藏
        leftBar = new LinearLayout(this);
        leftBar.setOrientation(LinearLayout.VERTICAL);
        leftBar.setGravity(Gravity.CENTER);
        playBtn = mkIconButton(R.drawable.ic_play, "播放", true);
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlayFromControl(); }
        });
        LinearLayout.LayoutParams edgePlayLp = new LinearLayout.LayoutParams(dp(44), dp(28));
        edgePlayLp.bottomMargin = dp(4);
        leftBar.addView(playBtn, edgePlayLp);
        TextView shotBtn = mkButton("截图", 12);
        shotBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLeftBar();
                takeScreenshot();
            }
        });
        LinearLayout.LayoutParams shotLp = new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT);
        shotLp.bottomMargin = dp(4);
        leftBar.addView(shotBtn, shotLp);
        hqShotBtn = mkButton("原画关", 10);
        hqShotBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (locked) return;
                hqScreenshot = !hqScreenshot;
                hqShotBtn.setText(hqScreenshot ? "原画开" : "原画关");
                showHud(hqScreenshot ? "原画截图：开（优先提取原画帧）" : "原画截图：关");
                showLeftBar();
                scheduleHide();
            }
        });
        LinearLayout.LayoutParams hqLp = new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT);
        hqLp.bottomMargin = dp(4);
        leftBar.addView(hqShotBtn, hqLp);
        lockBtn = mkButton("🔒", 14);
        lockBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setLocked(!locked);
            }
        });
        leftBar.addView(lockBtn, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        speedBtn = mkButton(SPEED_LABELS[speedIndex], 11);
        speedBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (locked) return;
                speedIndex = (speedIndex + 1) % SPEEDS.length;
                currentSpeed = SPEEDS[speedIndex];
                speedBtn.setText(SPEED_LABELS[speedIndex]);
                if (prepared && video.isPlaying()) applySpeed(currentSpeed, false);
                showHud("倍速 " + SPEED_LABELS[speedIndex]);
                showLeftBar();
                scheduleHide();
            }
        });
        LinearLayout.LayoutParams speedLp = new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT);
        speedLp.topMargin = dp(4);
        leftBar.addView(speedBtn, speedLp);
        resetZoomBtn = mkButton("恢复", 11);
        resetZoomBtn.setTextColor(UiTheme.GOLD);
        resetZoomBtn.setContentDescription("恢复原始画面比例和位置");
        resetZoomBtn.setVisibility(View.GONE);
        resetZoomBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (locked) return;
                videoTransform.reset();
                applyVideoTransform();
                showHud("已恢复原比例");
            }
        });
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT);
        resetLp.topMargin = dp(4);
        leftBar.addView(resetZoomBtn, resetLp);
        FrameLayout.LayoutParams leftLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        leftLp.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
        leftLp.leftMargin = dp(2);
        root.addView(leftBar, leftLp);

        // 锁定小图标（始终显示）
        lockOverlay = mkButton("🔒 已锁定", 11);
        lockOverlay.setVisibility(View.GONE);
        lockOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (locked) {
                    setLocked(false);
                    toast("已解锁");
                }
            }
        });
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
        llp.leftMargin = dp(10);
        root.addView(lockOverlay, llp);

        // 手势提示 HUD
        hud = mkText("", 11, Color.WHITE, false);
        hud.setBackgroundColor(Color.TRANSPARENT);
        hud.setShadowLayer(dp(2.5f), 0, dp(1), 0xE0000000);
        hud.setPadding(dp(4), dp(1), dp(4), dp(1));
        hud.setVisibility(View.GONE);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = dp(42);
        root.addView(hud, hlp);

        setContentView(root);
        updateOrientLabel();
        updateControlLayout();
        refreshLeftBar();
    }

    private void updateControlLayout() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        topBar.setBackgroundColor(landscape ? Color.TRANSPARENT : 0xB3090E23);
        bottomBar.setBackgroundColor(landscape ? Color.TRANSPARENT : 0xB3090E23);
        topBar.setPadding(dp(8), dp(landscape ? 0 : 4), dp(8), dp(landscape ? 0 : 4));
        for (TextView button : new TextView[]{downloadBtn, exportBtn, orientBtn}) {
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
                    round(landscape ? Color.TRANSPARENT : 0xB3202E50, 10), round(Color.WHITE, 10)));
            button.setShadowLayer(dp(2), 0, dp(1), 0xDD000000);
        }
        bottomBar.setPadding(dp(landscape ? 6 : 12), dp(landscape ? 0 : 4),
                dp(landscape ? 6 : 12), dp(landscape ? 1 : 4));
        int rowHeight = UiTheme.controlHeight(this, landscape ? 28 : 34, 12);
        seekRow.getLayoutParams().height = rowHeight;
        seekBar.getLayoutParams().height = dp(landscape ? 28 : 31);
        seekRow.requestLayout();
        FrameLayout.LayoutParams hint = (FrameLayout.LayoutParams) hud.getLayoutParams();
        hint.topMargin = dp(landscape ? 32 : 42);
        hud.setLayoutParams(hint);
    }

    private final Runnable syncVideoGeometry = new Runnable() {
        @Override public void run() {
            if (destroyed || videoViewport == null || video == null) return;
            int w = videoViewport.getWidth(), h = videoViewport.getHeight();
            if (w <= 0 || h <= 0 || video.getWidth() <= 0 || video.getHeight() <= 0) return;
            if (w != viewportWidth || h != viewportHeight) {
                videoTransform.resize(viewportWidth, viewportHeight, w, h, video.getWidth(), video.getHeight());
                viewportWidth = w;
                viewportHeight = h;
            } else {
                videoTransform.clamp(w, h, video.getWidth(), video.getHeight());
            }
            applyVideoTransform();
        }
    };

    private void applyVideoTransform() {
        if (video == null) return;
        video.setPivotX(video.getWidth() / 2f);
        video.setPivotY(video.getHeight() / 2f);
        video.setScaleX(videoTransform.scale);
        video.setScaleY(videoTransform.scale);
        video.setTranslationX(videoTransform.x);
        video.setTranslationY(videoTransform.y);
        refreshLeftBar();
    }

    private void reanchorZoom(MotionEvent e, int excluded) {
        int first = -1, second = -1;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i == excluded) continue;
            if (first < 0) first = i;
            else { second = i; break; }
        }
        if (second < 0) {
            pinch.clearAnchor();
            return;
        }
        pinch.anchor(e.getPointerId(first), e.getX(first), e.getY(first),
                e.getPointerId(second), e.getX(second), e.getY(second));
    }

    private void updateZoom(MotionEvent e) {
        if (locked || !prepared) return;
        int a = e.findPointerIndex(pinch.firstId), b = e.findPointerIndex(pinch.secondId);
        if (a < 0 || b < 0) {
            reanchorZoom(e, -1);
            return;
        }
        pinch.move(videoTransform, e.getX(a), e.getY(a), e.getX(b), e.getY(b),
                videoViewport.getWidth(), videoViewport.getHeight(), video.getWidth(), video.getHeight());
        applyVideoTransform();
    }

    private void setupGestures() {
        final int slop = dp(16);
        gesture.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        handler.removeCallbacks(singleTapRunnable);
                        recentSkipTarget = -1;
                        // 每次手势开始时重新读取系统当前音量/亮度，避免使用启动时的旧值
                        brightness = initBrightness();
                        if (audioManager != null) {
                            maxVolume = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                            volumeLevel = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) maxVolume;
                        }
                        fingerDown = true;
                        tapMoved = false;
                        pinch.end();
                        downX = e.getX();
                        downY = e.getY();
                        lastY = e.getY();
                        sideMode = MODE_NONE;
                        if (!locked) handler.postDelayed(longPressRunnable, 350);
                        return true;
                    case MotionEvent.ACTION_POINTER_DOWN:
                        // A multi-touch gesture owns the rest of the touch stream. Never seek,
                        // toggle playback or change brightness when one finger lifts first.
                        pinch.begin();
                        tapMoved = true;
                        lastTapUpTime = 0;
                        sideMode = MODE_NONE;
                        handler.removeCallbacks(singleTapRunnable);
                        handler.removeCallbacks(longPressRunnable);
                        handler.removeCallbacks(hideHudRunnable);
                        hud.setVisibility(View.GONE);
                        if (longPressActive) {
                            longPressActive = false;
                            applySpeed(currentSpeed, false);
                        }
                        reanchorZoom(e, -1);
                        return true;
                    case MotionEvent.ACTION_POINTER_UP:
                        if (pinch.active) reanchorZoom(e, e.getActionIndex());
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!fingerDown) return true;
                        if (pinch.active) {
                            if (e.getPointerCount() >= 2) updateZoom(e);
                            return true;
                        }
                        float dy = e.getY() - downY;
                        float dx = e.getX() - downX;
                        if (Math.abs(dx) > slop || Math.abs(dy) > slop) {
                            tapMoved = true;
                            handler.removeCallbacks(longPressRunnable);
                        }
                        if (locked) return true;
                        if (sideMode == MODE_NONE && Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) {
                            handler.removeCallbacks(longPressRunnable);
                            float w = v.getWidth();
                            if (downX < w * 0.4f) sideMode = MODE_BRIGHT;
                            else if (downX > w * 0.6f) sideMode = MODE_VOLUME;
                            else sideMode = MODE_NONE;
                            lastY = downY;
                        } else if (sideMode == MODE_NONE && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                            handler.removeCallbacks(longPressRunnable);
                            if (prepared) {
                                sideMode = MODE_SEEK;
                                seekStartPos = video.getCurrentPosition();
                                if (seekStartPos < 0) seekStartPos = 0;
                                seekTargetPos = seekStartPos;
                            }
                        }
                        if (sideMode == MODE_SEEK) {
                            int dur = video.getDuration();
                            if (dur <= 0) dur = 1;
                            float ratio = e.getX() - downX;
                            ratio = ratio / Math.max(1f, v.getWidth());
                            seekTargetPos = Math.max(0, Math.min(dur,
                                    seekStartPos + (int) (ratio * SEEK_RANGE_MS)));
                            showHud((dx >= 0 ? "快进 " : "快退 ") + fmt(seekTargetPos) + " / " + fmt(dur));
                        }
                        if (sideMode != MODE_NONE) {
                            float h = Math.max(1f, v.getHeight());
                            float delta = (lastY - e.getY()) / (h * 0.7f);
                            lastY = e.getY();
                            if (sideMode == MODE_BRIGHT) {
                                brightness = Math.max(0.05f, Math.min(1f, brightness + delta));
                                applyBrightness();
                                showHud("亮度 " + Math.round(brightness * 100) + "%");
                            } else if (sideMode == MODE_VOLUME) {
                                volumeLevel = Math.max(0f, Math.min(1f, volumeLevel + delta));
                                applyVolume();
                                showHud("音量 " + Math.round(volumeLevel * 100) + "%");
                            } else if (sideMode == MODE_SEEK) {
                                // HUD 已在上面更新
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (!fingerDown) return true;
                        fingerDown = false;
                        handler.removeCallbacks(longPressRunnable);
                        if (pinch.active) {
                            pinch.end();
                            sideMode = MODE_NONE;
                            refreshLeftBar();
                            scheduleHide();
                            return true;
                        }
                        if (longPressActive) {
                            longPressActive = false;
                            showHud(SPEED_LABELS[speedIndex] + " 正常播放");
                            applySpeed(currentSpeed, false);
                        } else if (sideMode == MODE_SEEK) {
                            sideMode = MODE_NONE;
                            if (e.getActionMasked() == MotionEvent.ACTION_UP && prepared) {
                                recentSkipTarget = -1;
                                pendingRestorePos = -1;
                                video.seekTo(seekTargetPos);
                                if (video.isPlaying()) applySpeed(currentSpeed, false);
                                showHud("已定位 " + fmt(seekTargetPos));
                            }
                        } else if (sideMode != MODE_NONE) {
                            sideMode = MODE_NONE;
                            handler.removeCallbacks(hideHudRunnable);
                            handler.postDelayed(hideHudRunnable, 400);
                        } else if (e.getActionMasked() == MotionEvent.ACTION_UP && !tapMoved) {
                            handleTap(e.getX(), e.getY());
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    /** 单击切换控制栏，300ms 内的第二次点击切换暂停/播放。 */
    private void handleTap(float x, float y) {
        long now = SystemClock.uptimeMillis();
        float tapSlop = dp(48);
        boolean doubleTap = now - lastTapUpTime <= 380
                && Math.abs(x - lastTapX) <= tapSlop
                && Math.abs(y - lastTapY) <= tapSlop;
        if (doubleTap) {
            lastTapUpTime = 0;
            handler.removeCallbacks(singleTapRunnable);
            if (!locked && prepared) {
                togglePlay();
                showHud(video.isPlaying() ? "继续播放" : "已暂停");
            }
            return;
        }
        lastTapUpTime = now;
        lastTapX = x;
        lastTapY = y;
        handler.removeCallbacks(singleTapRunnable);
        handler.postDelayed(singleTapRunnable, 380);
    }

    private void applyBrightness() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = brightness;
        getWindow().setAttributes(lp);
    }

    private void applyVolume() {
        if (audioManager == null) return;
        int v = Math.round(volumeLevel * maxVolume);
        v = Math.max(0, Math.min(maxVolume, v));
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
        } catch (Exception ignore) {}
    }

    private void setLocked(boolean lock) {
        locked = lock;
        lockBtn.setText(locked ? "🔓" : "🔒");
        lockOverlay.setVisibility(locked ? View.VISIBLE : View.GONE);
        seekBar.setEnabled(!locked);
        seekBar.setAlpha(locked ? 0.4f : 1f);
        backBtn.setEnabled(!locked);
        forwardBtn.setEnabled(!locked);
        backBtn.setAlpha(locked ? 0.4f : 1f);
        forwardBtn.setAlpha(locked ? 0.4f : 1f);
        if (speedBtn != null) {
            speedBtn.setEnabled(!locked);
            speedBtn.setAlpha(locked ? 0.4f : 1f);
        }
        if (locked) {
            if (longPressActive) {
                longPressActive = false;
                applySpeed(currentSpeed, false);
            }
            handler.removeCallbacks(hideHudRunnable);
            hud.setVisibility(View.GONE);
        }
        showControls();
    }

    private void toggleControls() {
        if (controlsVisible && controls.getVisibility() == View.VISIBLE) {
            handler.removeCallbacks(hideRunnable);
            handler.removeCallbacks(hideLeftRunnable);
            controlsVisible = false;
            controls.setVisibility(View.GONE);
            setLeftControlsVisible(false);
        } else {
            showControls();
        }
    }

    private void showControls() {
        controlsVisible = true;
        controls.setVisibility(View.VISIBLE);
        showLeftBar();
        scheduleHide();
    }

    private void refreshLeftBar() {
        if (leftBar == null || resetZoomBtn == null) return;
        boolean restoreVisible = !locked && videoTransform.isChanged();
        boolean showControls = !locked && leftControlsShown;
        leftBar.setVisibility(showControls || restoreVisible ? View.VISIBLE : View.GONE);
        // Keep invisible button slots in place so the restore button stays below speed,
        // including when the normal edge controls time out.
        for (int i = 0; i < leftBar.getChildCount(); i++) {
            View v = leftBar.getChildAt(i);
            int visible = v == resetZoomBtn
                    ? (restoreVisible ? View.VISIBLE : View.GONE)
                    : (showControls ? View.VISIBLE : View.INVISIBLE);
            if (v.getVisibility() != visible) v.setVisibility(visible);
        }
    }

    private void setLeftControlsVisible(boolean visible) {
        leftControlsShown = visible;
        refreshLeftBar();
    }

    private void showLeftBar() {
        if (leftBar == null) return;
        setLeftControlsVisible(!locked);
        handler.removeCallbacks(hideLeftRunnable);
        if (!locked) handler.postDelayed(hideLeftRunnable, 3000);
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideRunnable);
        if (video.isPlaying() && !dragging && !longPressActive && !pinch.active) {
            handler.postDelayed(hideRunnable, 3500);
        }
    }

    private void togglePlayFromControl() {
        togglePlay();
        showLeftBar();
        scheduleHide();
    }

    private void skipBy(int delta) {
        if (locked || !prepared || dragging) return;
        int duration = video.getDuration();
        if (duration <= 0) return;
        long now = SystemClock.uptimeMillis();
        int current = recentSkipTarget >= 0 && now - recentSkipAt < 650
                ? recentSkipTarget : (pendingRestorePos >= 0 ? pendingRestorePos : Math.max(0, video.getCurrentPosition()));
        int target = VideoTransform.skipTo(current, duration, delta);
        recentSkipTarget = target;
        recentSkipAt = now;
        pendingRestorePos = -1;
        lastKnownPosition = target;
        video.seekTo(target);
        if (video.isPlaying()) applySpeed(currentSpeed, false);
        seekBar.setProgress(Math.min(target, seekBar.getMax()));
        curTimeView.setText(fmt(target));
        showHud((delta > 0 ? "快进 " : "快退 ") + fmt(target));
        showLeftBar();
        scheduleHide();
    }

    private void togglePlay() {
        if (!prepared) return;
        if (video.isPlaying()) {
            video.pause();
            saveProgress(progressToSave(), true);
            handler.removeCallbacks(hideRunnable);
        } else {
            completed = false;
            video.start();
            applySpeed(currentSpeed, false);
            scheduleHide();
        }
        updatePlayButton();
    }

    private void updatePlayButton() {
        boolean playing = video.isPlaying();
        int icon = playing ? R.drawable.ic_pause : R.drawable.ic_play;
        String description = playing ? "暂停" : "播放";
        playBtn.setImageResource(icon);
        bottomPlayBtn.setImageResource(icon);
        playBtn.setContentDescription(description);
        bottomPlayBtn.setContentDescription(description);
    }

    private void applySpeed(float s, boolean temp) {
        if (mp == null || !prepared) return;
        try {
            PlaybackParams pp = mp.getPlaybackParams();
            pp.setSpeed(s);
            mp.setPlaybackParams(pp);
        } catch (Exception e) {
            try {
                if (s != 1.0f) mp.setPlaybackParams(new PlaybackParams().setSpeed(s));
            } catch (Exception ignore) {}
        }
    }

    private void requestPreview(final int posMs) {
        if ((!localMode && url == null) || destroyed) return;
        final int token = previewToken.incrementAndGet();
        try {
            previewExec.execute(new Runnable() {
                @Override
                public void run() {
                    if (destroyed || token != previewToken.get()) return;
                    Bitmap bmp = null;
                    try {
                        if (previewRetriever == null) {
                            previewRetriever = new MediaMetadataRetriever();
                            if (localMode) {
                                if (localPlayUrl != null) previewRetriever.setDataSource(localPlayUrl);
                                else previewRetriever.setDataSource(PlayerActivity.this, localUri);
                            } else if (localPlayUrl != null) {
                                previewRetriever.setDataSource(localPlayUrl);
                            } else {
                                previewRetriever.setDataSource(url, headers);
                            }
                        }
                        bmp = previewRetriever.getFrameAtTime(posMs * 1000L,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    } catch (Exception e) {
                        try {
                            if (previewRetriever != null) previewRetriever.release();
                        } catch (Exception ignore) {}
                        previewRetriever = null;
                    }
                    final Bitmap b = bmp;
                    if (b == null || token != previewToken.get() || !dragging || destroyed) return;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing() || isDestroyed()) return;
                            if (token != previewToken.get() || !dragging) return;
                            previewImage.setImageBitmap(b);
                            previewTime.setText(fmt(posMs));
                            previewBox.setVisibility(View.VISIBLE);
                        }
                    });
                }
            });
        } catch (Exception ignore) {}
    }

    private ScreenshotGeometry screenshotGeometry() {
        if (videoViewport == null || video == null) return null;
        int w = video.getWidth(), h = video.getHeight();
        int viewportW = videoViewport.getWidth(), viewportH = videoViewport.getHeight();
        if (w <= 0 || h <= 0 || viewportW <= 0 || viewportH <= 0) return null;
        // Read the actual view transform at the moment of the button press, not a later
        // geometry that may change while a frame is extracted or written in the background.
        return new ScreenshotGeometry(viewportW, viewportH, w, h, video.getLeft(), video.getTop(),
                video.getPivotX(), video.getPivotY(), video.getScaleX(), video.getScaleY(),
                video.getTranslationX(), video.getTranslationY());
    }

    private void takeScreenshot() {
        if ((!localMode && url == null) || !prepared) {
            toast("画面尚未准备好");
            return;
        }
        final ScreenshotGeometry geometry = screenshotGeometry();
        if (geometry == null) {
            toast("画面尚未准备好");
            return;
        }
        if (hqScreenshot) {
            final int pos = Math.max(0, video.getCurrentPosition());
            final String capturedPlayUrl = localPlayUrl;
            final boolean capturedLocal = localMode;
            final Uri capturedLocalUri = localUri;
            final String capturedUrl = url;
            final Map<String, String> capturedHeaders = new HashMap<>(headers);
            toast("正在提取原画帧…");
            try {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        Bitmap bmp = null;
                        MediaMetadataRetriever r = null;
                        try {
                            r = new MediaMetadataRetriever();
                            if (capturedPlayUrl != null) {
                                r.setDataSource(capturedPlayUrl);
                            } else if (capturedLocal) {
                                r.setDataSource(PlayerActivity.this, capturedLocalUri);
                            } else {
                                r.setDataSource(capturedUrl, capturedHeaders);
                            }
                            bmp = r.getFrameAtTime(pos * 1000L,
                                    MediaMetadataRetriever.OPTION_CLOSEST);
                        } catch (Exception | OutOfMemoryError ignore) {
                        } finally {
                            try { if (r != null) r.release(); } catch (Exception ignore) {}
                        }
                        if (destroyed) {
                            if (bmp != null) bmp.recycle();
                            return;
                        }
                        if (bmp != null) {
                            try {
                                final String saved = saveCapturedFrame(bmp, geometry, true);
                                runOnUiThread(new Runnable() {
                                    @Override public void run() {
                                        if (!destroyed) toast("原画截图已保存：" + saved);
                                    }
                                });
                                return;
                            } catch (Exception | OutOfMemoryError ignore) {
                                // saveCapturedFrame owns and recycles the input bitmap.
                            }
                        }
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (!destroyed && !isFinishing()) {
                                    toast("原画截图失败，改用屏幕截图");
                                    // Preserve the click-time viewport for the fallback.
                                    pixelCopyScreenshot(geometry);
                                }
                            }
                        });
                    }
                }, "hq-screenshot").start();
            } catch (Exception e) {
                pixelCopyScreenshot(geometry);
            }
            return;
        }
        pixelCopyScreenshot(geometry);
    }

    /** Save only the visible picture and its black margins; never sample overlay controls. */
    private String saveCapturedFrame(Bitmap source, ScreenshotGeometry geometry,
                                     boolean originalQuality) throws IOException {
        Bitmap rendered = null;
        try {
            rendered = ScreenshotComposer.render(source, geometry, originalQuality);
            return saveScreenshot(rendered);
        } finally {
            if (rendered != null && rendered != source) rendered.recycle();
            source.recycle();
        }
    }

    private void pixelCopyScreenshot(final ScreenshotGeometry geometry) {
        if (destroyed || !prepared || video.getWidth() <= 0 || video.getHeight() <= 0) {
            toast("画面尚未准备好");
            return;
        }
        Bitmap allocated = null;
        try {
            allocated = Bitmap.createBitmap(geometry.videoW, geometry.videoH, Bitmap.Config.ARGB_8888);
            final Bitmap bmp = allocated;
            // Copy the undecorated video buffer. Scaling and clipping are reproduced
            // separately when saving, so neither controls nor progress indicators appear.
            PixelCopy.request(video, bmp, new PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int copyResult) {
                    if (copyResult != PixelCopy.SUCCESS || destroyed) {
                        bmp.recycle();
                        if (!destroyed) toast("截图失败（画面尚未就绪）");
                        return;
                    }
                    try {
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    final String saved = saveCapturedFrame(bmp, geometry, false);
                                    runOnUiThread(new Runnable() {
                                        @Override public void run() {
                                            if (!destroyed) toast("截图已保存：" + saved);
                                        }
                                    });
                                } catch (final Exception | OutOfMemoryError e) {
                                    runOnUiThread(new Runnable() {
                                        @Override public void run() {
                                            if (!destroyed) toast("截图失败：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
                                        }
                                    });
                                }
                            }
                        }, "screenshot-save").start();
                    } catch (RuntimeException | OutOfMemoryError e) {
                        bmp.recycle();
                        toast("截图失败，请重试");
                    }
                }
            }, handler);
            allocated = null; // The callback owns the bitmap after a successful request.
        } catch (Exception | OutOfMemoryError e) {
            if (allocated != null) allocated.recycle();
            toast("截图失败：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    private String saveScreenshot(Bitmap bmp) throws IOException {
        String name = "shot_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()) + ".png";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DSH-Go");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("无法创建图片文件");
            OutputStream os = cr.openOutputStream(uri);
            if (os == null) throw new IOException("无法写入图片文件");
            try {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                os.flush();
            } finally {
                os.close();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, done, null, null);
            return "Pictures/DSH-Go/" + name;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_PICTURES), "DSH-Go");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建图片目录");
        File f = new File(dir, name);
        FileOutputStream fos = new FileOutputStream(f);
        try {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
        } finally {
            fos.close();
        }
        return f.getAbsolutePath();
    }

    private void toggleOrientation() {
        int cur = getResources().getConfiguration().orientation;
        if (cur == Configuration.ORIENTATION_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                updateOrientLabel();
            }
        }, 350);
    }

    private void updateOrientLabel() {
        int cur = getResources().getConfiguration().orientation;
        orientBtn.setText(cur == Configuration.ORIENTATION_LANDSCAPE ? "竖屏" : "横屏");
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Retain crop, but do not reuse screen-space pointer coordinates after rotation.
        handler.removeCallbacks(longPressRunnable);
        handler.removeCallbacks(singleTapRunnable);
        if (longPressActive) {
            longPressActive = false;
            applySpeed(currentSpeed, false);
        }
        pinch.end();
        fingerDown = false;
        tapMoved = true;
        sideMode = MODE_NONE;
        lastTapUpTime = 0;
        updateOrientLabel();
        updateControlLayout();
        scheduleHide();
        applyImmersive();
    }

    private void applyImmersive() {
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    private void startPlayerDownload() {
        if (localMode) {
            toast("本地视频无需下载");
            return;
        }
        if (url == null || url.trim().isEmpty()) return;
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2001);
            return;
        }
        DownloadCenter.StartResult result = DownloadCenter.get().startTask(this, url,
                getIntent().getStringExtra("pageUrl"),
                new HashMap<String, String>(headers), downloadName, "", downloadDir,
                downloadConcurrency);
        if (result.id > 0) toast(result.created ? "已创建下载任务" : "该视频已在列表中，已复用原任务");
        else toast("创建下载任务失败");
        updateDownloadButton();
    }

    private void updateDownloadButton() {
        if (downloadBtn == null) return;
        if (localMode) {
            downloadBtn.setVisibility(View.GONE);
            return;
        }
        downloadBtn.setText("下载");
        downloadBtn.setEnabled(true);
        downloadBtn.setAlpha(1f);
    }

    private void applyDownloadState(DownloadCenter.Snapshot s) {
        if (isFinishing()) return;
        if (s.active) {
            sawActiveDownload = true;
            updateDownloadButton();
            handler.removeCallbacks(cacheScanRunnable);
            handler.post(cacheScanRunnable);
            return;
        }
        updateDownloadButton();
        if (s.seq == 0 || s.seq == lastHandledDownloadSeq) return;
        lastHandledDownloadSeq = s.seq;
        boolean wasActive = sawActiveDownload;
        sawActiveDownload = false;
        if (!wasActive) return;
        if ("paused".equals(s.state)) {
            toast("下载已暂停");
        } else if ("deleted".equals(s.state)) {
            toast("下载任务已删除");
        } else if (s.finished) {
            if (!maybeSwitchToDownloadedFile(s)) toast("后台下载完成");
        } else if (s.cancelled) toast("已取消下载");
        else toast("下载失败：" + (s.error == null ? "未知错误" : s.error));
    }

    private static String normalizeRelDir(String directory) {
        String d = directory == null ? "" : directory.trim().replace('\\', '/');
        while (d.startsWith("/")) d = d.substring(1);
        while (d.endsWith("/")) d = d.substring(0, d.length() - 1);
        int idx = d.indexOf("Download/");
        if (idx >= 0) d = d.substring(idx);
        if (d.isEmpty() || d.equalsIgnoreCase("Download")) d = "Download";
        else if (!d.startsWith("Download/")) d = "Download/" + d;
        return d;
    }

    /** 下载完成后若正是当前播放视频，直接切到合并文件，避免分片目录被清后重新走网络缓存。 */
    private boolean maybeSwitchToDownloadedFile(DownloadCenter.Snapshot s) {
        if (localMode || s == null || s.savedUri == null || s.savedPath == null) return false;
        String rel = normalizeRelDir(downloadDir);
        String base = M3u8Parser.safeFileName(downloadName);
        String lowBase = base.toLowerCase(Locale.US);
        if (lowBase.endsWith(".ts")) base = base.substring(0, base.length() - 3);
        else if (lowBase.endsWith(".mp4")) base = base.substring(0, base.length() - 4);
        if (base.isEmpty()) return false;
        String path = s.savedPath.replace('\\', '/');
        if (!path.startsWith(rel + "/")) return false;
        String fname = path.substring(rel.length() + 1).toLowerCase(Locale.US);
        String low = base.toLowerCase(Locale.US);
        boolean sameName = fname.equals(low + ".ts") || fname.equals(low + ".mp4")
                || fname.startsWith(low + "_") && (fname.endsWith(".ts") || fname.endsWith(".mp4"));
        if (!sameName) return false;
        Uri target;
        try {
            target = Uri.parse(s.savedUri);
        } catch (Exception e) {
            return false;
        }
        int pos = 0;
        boolean wasPlaying = true;
        try {
            if (prepared) {
                pos = video.getCurrentPosition();
                wasPlaying = video.isPlaying();
            }
        } catch (Exception ignore) {}
        try {
            if (proxy != null) proxy.stop();
        } catch (Exception ignore) {}
        proxy = null;
        handler.removeCallbacks(cacheScanRunnable);
        localUri = target;
        localMode = true;
        localPlaylist = false;
        localTreeUri = null;
        mergedExport = false;
        if (downloadBtn != null) downloadBtn.setVisibility(View.GONE);
        if (exportBtn != null) exportBtn.setVisibility(View.GONE);
        pendingRestorePos = pos > 0 ? pos : -1;
        lastKnownPosition = pos > 0 ? pos : 0;
        pendingPauseAfterPrepare = !wasPlaying;
        prepared = false;
        completed = false;
        durationMs = 0;
        try {
            video.stopPlayback();
        } catch (Exception ignore) {}
        buffering.setVisibility(View.VISIBLE);
        video.setVideoURI(localUri);
        toast("下载完成，已切换到下载文件播放");
        return true;
    }

    private String fixedExportExt() {
        String n = localUri == null ? "" : localUri.toString().toLowerCase(Locale.US);
        return n.endsWith(".mp4") || n.endsWith(".m4v") ? ".mp4" : ".ts";
    }

    private String cleanExportBase(String raw, String ext) {
        String b = raw == null ? "" : raw.trim();
        String low = b.toLowerCase(Locale.US);
        if (low.endsWith(ext)) b = b.substring(0, b.length() - ext.length()).trim();
        low = b.toLowerCase(Locale.US);
        if (low.endsWith(".mp4")) b = b.substring(0, b.length() - 4).trim();
        else if (low.endsWith(".ts")) b = b.substring(0, b.length() - 3).trim();
        b = b.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_");
        while (b.endsWith(".") || b.endsWith(" ")) b = b.substring(0, b.length() - 1);
        return b;
    }

    private void exportMerged() {
        if (localUri == null || exporting) return;
        final String ext = fixedExportExt();
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("视频文件名");
        UiTheme.input(input);
        input.setText(exportBaseName);
        input.setSelection(input.getText().length());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(20);
        box.setPadding(pad, dp(8), pad, 0);
        box.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView suffix = new TextView(this);
        suffix.setText(ext);
        suffix.setTextSize(16);
        suffix.setTextColor(Color.WHITE);
        suffix.setPadding(dp(4), dp(10), 0, 0);
        box.addView(suffix);
        new AlertDialog.Builder(this).setTitle("导出文件名（后缀固定为 " + ext + "）")
                .setView(box)
                .setPositiveButton("下一步：选择位置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String base = cleanExportBase(input.getText().toString(), ext);
                        if (base.isEmpty()) {
                            toast("请输入文件名");
                            return;
                        }
                        pendingExportBase = base;
                        showExportLocationDialog();
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void showExportLocationDialog() {
        final SharedPreferences sp = getSharedPreferences("m3u8_export", MODE_PRIVATE);
        final String saved = sp.getString("tree_uri", "");
        final ArrayList<String> labels = new ArrayList<String>();
        final ArrayList<Integer> actions = new ArrayList<Integer>();
        if (saved != null && !saved.isEmpty()) {
            labels.add("导出到上次文件夹（自定义）");
            actions.add(0);
        }
        labels.add("导出到系统下载文件夹（Download）");
        actions.add(1);
        labels.add("选择其他文件夹…");
        actions.add(2);
        new AlertDialog.Builder(this).setTitle("选择导出位置")
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        int act = actions.get(which);
                        if (act == 0) startExportTo(Uri.parse(saved));
                        else if (act == 1) startExportTo(null);
                        else chooseExportFolder();
                    }
                }).show();
    }

    private void chooseExportFolder() {
        new AlertDialog.Builder(this).setTitle("选择其他文件夹")
                .setMessage("Android 系统不允许通过文件夹选择器授权“下载(Download)”根目录。要保存到系统下载文件夹，请选择“改用系统下载文件夹”。")
                .setPositiveButton("继续选择", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                        try {
                            startActivityForResult(it, 2003);
                        } catch (Exception e) {
                            toast("无法打开文件夹选择器");
                        }
                    }
                })
                .setNegativeButton("改用系统下载文件夹", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        startExportTo(null);
                    }
                }).show();
    }

    private boolean isDownloadTreeRoot(Uri tree) {
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            int p = id.indexOf(':');
            String path = p >= 0 ? id.substring(p + 1) : id;
            return "Download".equalsIgnoreCase(path);
        } catch (Exception e) {
            return false;
        }
    }

    private void startExportTo(final Uri treeUri) {
        if (localUri == null || exporting) return;
        if (treeUri == null && Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2002);
            return;
        }
        exporting = true;
        exportBtn.setEnabled(false);
        exportBtn.setText("导出中…");
        String srcName = localUri.getLastPathSegment();
        if (srcName == null) srcName = "";
        String base = cleanExportBase(pendingExportBase, fixedExportExt());
        if (base.isEmpty()) base = "合并视频";
        startExport(localUri, srcName, treeUri, base);
    }

    private void startExport(final Uri src, String srcName, final Uri treeUri, String baseName) {
        final boolean mp4 = srcName.toLowerCase(Locale.US).endsWith(".mp4");
        final String ext = mp4 ? ".mp4" : ".ts";
        final String mime = mp4 ? "video/mp4" : "video/mp2t";
        final String name = baseName + ext;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String[] error = new String[1];
                String saved = null;
                Uri outUri = null;
                try {
                    ContentResolver cr = getContentResolver();
                    InputStream in = cr.openInputStream(src);
                    if (in == null) throw new Exception("无法读取合并文件");
                    OutputStream os;
                    if (treeUri != null) {
                        Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri,
                                DocumentsContract.getTreeDocumentId(treeUri));
                        Uri doc;
                        try {
                            doc = DocumentsContract.createDocument(cr, parent, mime, name);
                        } catch (Exception e) {
                            doc = DocumentsContract.createDocument(cr, parent, "application/octet-stream", name);
                        }
                        if (doc == null) throw new Exception("无法在所选文件夹创建文件");
                        outUri = doc;
                        os = cr.openOutputStream(doc);
                        if (os == null) throw new Exception("无法写入所选文件夹");
                        saved = "所选文件夹/" + name;
                    } else if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                        outUri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                        if (outUri == null) throw new Exception("无法创建导出文件");
                        os = cr.openOutputStream(outUri);
                        if (os == null) throw new Exception("无法写入导出文件");
                    } else {
                        File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建下载目录");
                        File out = new File(dir, name);
                        os = new FileOutputStream(out);
                        saved = out.getAbsolutePath();
                    }
                    try {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
                        os.flush();
                    } finally {
                        try { os.close(); } catch (Exception ignore) {}
                        try { in.close(); } catch (Exception ignore) {}
                    }
                    if (treeUri == null && Build.VERSION.SDK_INT >= 29 && outUri != null) {
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                        cr.update(outUri, done, null, null);
                        saved = Environment.DIRECTORY_DOWNLOADS + "/" + name;
                    }
                } catch (Exception e) {
                    error[0] = e.getMessage() == null ? e.toString() : e.getMessage();
                    if (outUri != null) try { getContentResolver().delete(outUri, null, null); } catch (Exception ignore) {}
                }
                final String savedFinal = saved;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        exporting = false;
                        if (exportBtn != null) {
                            exportBtn.setEnabled(true);
                            exportBtn.setText("导出");
                        }
                        if (destroyed || isFinishing()) return;
                        if (error[0] != null) toast("导出失败：" + error[0]);
                        else toast("已导出到 " + savedFinal);
                    }
                });
            }
        }, "export-merged").start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 2003 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            if (isDownloadTreeRoot(tree)) {
                toast("系统下载文件夹将使用专用方式保存");
                startExportTo(null);
                return;
            }
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignore) {}
            getSharedPreferences("m3u8_export", MODE_PRIVATE).edit().putString("tree_uri", tree.toString()).apply();
            startExportTo(tree);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 2001) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startPlayerDownload();
            } else {
                toast("需要存储权限才能保存文件");
            }
        } else if (requestCode == 2002) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startExportTo(null);
            } else {
                toast("需要存储权限才能导出");
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (downloadListener != null) DownloadCenter.get().addListener(downloadListener);
        updateDownloadButton();
    }

    @Override
    protected void onStop() {
        if (downloadListener != null) DownloadCenter.get().removeListener(downloadListener);
        super.onStop();
    }

    @Override
    protected void onPause() {
        WebM3u8Refresh.clearForegroundActivity(this);
        // 必须先于 super.onPause() 读取位置，避免部分系统在父类回调里提前释放播放器导致读到 0
        if (prepared) {
            int currentPos = video.getCurrentPosition();
            int pausePos = currentPos;
            if (pausePos < 0) pausePos = lastKnownPosition;
            if (pausePos == 0 && lastKnownPosition > 0 && !completed && pendingRestorePos < 0) {
                pausePos = lastKnownPosition;
            }
            if (pendingRestorePos >= 0) pausePos = pendingRestorePos;
            if (completed) pausePos = 0;
            lastKnownPosition = pausePos;
            saveProgress(pausePos, true);
        }
        wasPlayingOnPause = video.isPlaying();
        if (wasPlayingOnPause) video.pause();
        super.onPause();
        handler.removeCallbacks(progressRunnable);
        handler.removeCallbacks(hideRunnable);
        handler.removeCallbacks(hideLeftRunnable);
        handler.removeCallbacks(previewRunnable);
        handler.removeCallbacks(singleTapRunnable);
        handler.removeCallbacks(longPressRunnable);
        recentSkipTarget = -1;
        fingerDown = false;
        tapMoved = true;
        sideMode = MODE_NONE;
        pinch.end();
        longPressActive = false;
        lastTapUpTime = 0;
        handler.removeCallbacks(cacheScanRunnable);
        updatePlayButton();
    }

    @Override
    protected void onResume() {
        super.onResume();
        WebM3u8Refresh.setForegroundActivity(this);
        applyImmersive();
        if (prepared && wasPlayingOnPause && !video.isPlaying()) {
            video.start();
            applySpeed(currentSpeed, false);
        }
        updatePlayButton();
        if (prepared) handler.post(progressRunnable);
        if (prepared && !localMode) handler.post(cacheScanRunnable);
        if (prepared && !wasPlayingOnPause) showControls();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        WebM3u8Refresh.clearForegroundActivity(this);
        // 位置已在 onPause 同步提交；此处播放器可能已释放，getCurrentPosition 为 0，不能再写一次覆盖进度
        try {
            if (proxy != null) proxy.stop();
        } catch (Exception ignore) {}
        try {
            if (localProxy != null) localProxy.stop();
        } catch (Exception ignore) {}
        localProxy = null;
        proxy = null;
        localPlayUrl = null;
        handler.removeCallbacksAndMessages(null);
        previewToken.incrementAndGet();
        try {
            cacheExec.shutdownNow();
        } catch (Exception ignore) {}
        // 释放预览器可能正在等网络，必须排在预览线程排队释放，不能在主线程等锁
        try {
            previewExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (previewRetriever != null) previewRetriever.release();
                    } catch (Exception ignore) {}
                    previewRetriever = null;
                }
            });
        } catch (Exception ignore) {}
        try {
            previewExec.shutdown();
        } catch (Exception ignore) {}
        try {
            video.stopPlayback();
        } catch (Exception ignore) {}
        super.onDestroy();
    }

    private void openExternally() {
        if (localUri == null) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            String type = getContentResolver().getType(localUri);
            i.setDataAndType(localUri, type == null ? "video/*" : type);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception ignore) {}
    }

    private String fmt(int ms) {
        int total = ms / 1000;
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }
}
