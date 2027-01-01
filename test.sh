#!/bin/bash
# M3U8小工具 交付前冒烟测试：解析器单测 + 构建 + APK 完整性 + 关键代码检查
set -e
cd "$(dirname "$0")"
SDK=${ANDROID_SDK:-${ANDROID_HOME:-/root/android-sdk}}
if [ -d "$SDK/build-tools/34.0.0" ]; then
  export PATH="$SDK/build-tools/34.0.0:$PATH"
fi
AAPT=$SDK/p33/aapt
[ -x "$AAPT" ] || AAPT=aapt
APK="M3U8小工具.apk"

echo "[1/6] 解析器纯 Java 单测"
rm -rf build-test && mkdir -p build-test
javac -source 8 -target 8 -encoding UTF-8 -d build-test \
    src/com/dsh/m3u8tool/M3u8Parser.java src/com/dsh/m3u8tool/HlsParser.java src/com/dsh/m3u8tool/HttpUtil.java src/com/dsh/m3u8tool/PlayProgress.java src/com/dsh/m3u8tool/TaskDedupe.java src/com/dsh/m3u8tool/PrefetchPlanner.java tools/ParserTest.java
java -cp build-test ParserTest

echo "[2/6] 清理旧产物"
rm -f "$APK" "$APK.idsig" ../M3U8小工具.apk

echo "[3/6] 构建 APK"
bash build.sh >build-test/build.log 2>&1 || { cat build-test/build.log; exit 1; }
tail -1 build-test/build.log

echo "[4/6] 校验 APK 文件与签名"
[ -s "$APK" ] || { echo "APK 缺失或为空"; exit 1; }
apksigner verify "$APK"

echo "[5/6] 校验包名/版本/权限"
BADGE=$($AAPT dump badging "$APK")
echo "$BADGE" | head -1
echo "$BADGE" | grep -q "package: name='com.dsh.m3u8tool'" || { echo "包名错误"; exit 1; }
echo "$BADGE" | grep -q "versionCode='54'" || { echo "versionCode 错误"; exit 1; }
echo "$BADGE" | grep -q "uses-permission: name='android.permission.INTERNET'" || { echo "缺少 INTERNET 权限"; exit 1; }

echo "[6/6] 关键源码/资源检查"
python3 tools/test_theme.py
grep -q 'class MainActivity' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'PlayerActivity' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'setPlaybackParams' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'MediaMetadataRetriever' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'takeScreenshot' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'PixelCopy' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'MODE_SEEK' src/com/dsh/m3u8tool/PlayerActivity.java
    grep -q 'PlaylistMeta' src/com/dsh/m3u8tool/PlaybackProxy.java
    grep -q 'PlaylistMeta' src/com/dsh/m3u8tool/HlsDownloader.java
    grep -q '关于 M3U8小工具' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'segmentLock' src/com/dsh/m3u8tool/HlsDownloader.java
grep -q 'segmentLock' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'leftBar' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'class SegStore' src/com/dsh/m3u8tool/HlsDownloader.java
grep -q 'setLocked' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'normalizeDir' src/com/dsh/m3u8tool/HlsDownloader.java
grep -q 'isUsefulTitle' src/com/dsh/m3u8tool/M3u8Parser.java
grep -q 'extractM3u8' src/com/dsh/m3u8tool/M3u8Parser.java
grep -q 'AES/CBC/PKCS5Padding' src/com/dsh/m3u8tool/HlsDownloader.java
grep -q 'openWebViewParse' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'class PlaybackProxy' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'play_progress' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'streamReferer' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'fetchPlaylist' src/com/dsh/m3u8tool/HlsDownloader.java
grep -q 'resolveChild' src/com/dsh/m3u8tool/HlsParser.java
grep -q 'stableUrl' src/com/dsh/m3u8tool/M3u8Parser.java
grep -q 'pendingRestorePos' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'PlayProgress' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'handleTap' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'doubleTap' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'progressKeyAlt' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'launchMode="singleTop"' AndroidManifest.xml
grep -q 'clearBtn' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'android.intent.action.SEND' AndroidManifest.xml
grep -q 'class SegmentCacheMeta' src/com/dsh/m3u8tool/SegmentCacheMeta.java
grep -q 'recordSegment' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'IS_PENDING' src/com/dsh/m3u8tool/HlsDownloader.java
grep -q 'contentLength' src/com/dsh/m3u8tool/HttpUtil.java
grep -q 'class DownloadCenter' src/com/dsh/m3u8tool/DownloadCenter.java
grep -q 'class CachedSeekBar' src/com/dsh/m3u8tool/CachedSeekBar.java
grep -q 'getCachedRanges' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'PrefetchPlanner' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'startPlayerDownload' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'speedBtn' src/com/dsh/m3u8tool/PlayerActivity.java
! grep -q 'speedBar' src/com/dsh/m3u8tool/PlayerActivity.java
! grep -q 'speedHint' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'loadNearby' src/com/dsh/m3u8tool/M3u8Refresher.java
grep -q 'setForegroundActivity' src/com/dsh/m3u8tool/WebM3u8Refresh.java
grep -q 'prefetchOne' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'newFixedThreadPool(4)' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'getCachedRanges' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'PrefetchPlanner' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'applyDownloadState' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'versionView' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'showTaskList' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'heightPixels \* 0.5f' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'DialogSkin.show(this,dialog,panel,width,height)' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'DialogSkin.choices(this,"本地播放"' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'panel.setBackgroundColor(Color.TRANSPARENT)' src/com/dsh/m3u8tool/DialogSkin.java
grep -q 'overlay.setOnClickListener(new View.OnClickListener()' src/com/dsh/m3u8tool/DialogSkin.java
# The custom Android bootclasspath lacks LambdaMetafactory.metafactory.
# Do not introduce Java lambda expressions or method references into native UI.
if grep -Eq -- 'setOnClickListener\([^)]*->|::' src/com/dsh/m3u8tool/DialogSkin.java; then
    echo "DialogSkin must use explicit listeners for Android javac bootclasspath"; exit 1
fi
grep -q 'class LocalHlsProxy' src/com/dsh/m3u8tool/LocalHlsProxy.java
grep -q 'localPlaylist' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'ACTION_OPEN_DOCUMENT_TREE' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'mergeTs' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'isSegmentLike' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'showSegmentChoice' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'localQueue' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'exportBtn' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'exportMerged' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'chooseExportFolder' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'ACTION_OPEN_DOCUMENT_TREE' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'launchMerged' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'showTaskList' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'class TaskInfo' src/com/dsh/m3u8tool/DownloadCenter.java
grep -q 'public void pause' src/com/dsh/m3u8tool/DownloadCenter.java
grep -q 'public void resume' src/com/dsh/m3u8tool/DownloadCenter.java
grep -q 'hqScreenshot' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'hqShotBtn' src/com/dsh/m3u8tool/PlayerActivity.java
grep -q 'startTask' src/com/dsh/m3u8tool/DownloadCenter.java
grep -q 'setConcurrency' src/com/dsh/m3u8tool/DownloadCenter.java
grep -q 'deletePartialCache' src/com/dsh/m3u8tool/DownloadCenter.java
grep -q 'showTaskConcurrencyDialog' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'notifyTasksNow' src/com/dsh/m3u8tool/DownloadCenter.java
grep -q 'applyTaskProgressOnly' src/com/dsh/m3u8tool/MainActivity.java
grep -q 'segmentsVersion' src/com/dsh/m3u8tool/PlaybackProxy.java
grep -q 'existingRows' src/com/dsh/m3u8tool/HlsDownloader.java
[ -f res/drawable/ic_launcher.png ] || { echo "缺少图标"; exit 1; }

cp -f "$APK" "../$APK"
echo "SHA256: $(sha256sum "$APK" | awk '{print $1}')"
echo "ALL TESTS PASSED"
