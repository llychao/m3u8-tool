"""Static integration guards after actual geometry unit tests."""
from pathlib import Path

root=Path(__file__).resolve().parents[1]
java=root/"src/com/dsh/m3u8tool"
updates=(java/"AppUpdates.java").read_text()
main=(java/"MainActivity.java").read_text()
player=(java/"PlayerActivity.java").read_text()
composer=(java/"ScreenshotComposer.java").read_text()
assert "android.app.DownloadManager" in updates
assert "manager.enqueue(request)" in updates
assert "DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED" in updates
assert "setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS" in updates
assert "application/vnd.android.package-archive" in updates
assert 'public void run() { download(next); }' in updates
assert 'open(RELEASES + "/download' not in updates
assert "REQUEST_UPDATE_STORAGE" in updates and "onStoragePermissionResult(grantResults)" in main
assert "alreadyDownloading(manager, next)" in updates
assert "final ScreenshotGeometry geometry = screenshotGeometry()" in player
assert "video.getPivotX(), video.getPivotY(), video.getScaleX(), video.getScaleY()" in player
assert "video.getTranslationX(), video.getTranslationY()" in player
assert "saveCapturedFrame(bmp, geometry, true)" in player
assert "saveCapturedFrame(bmp, geometry, false)" in player
assert "PixelCopy.request(video, bmp" in player
assert "pixelCopyScreenshot(geometry)" in player
assert "ScreenshotComposer.render(source, geometry, originalQuality)" in player
assert "canvas.drawColor(Color.BLACK)" in composer and "canvas.drawBitmap(source, null, dest" in composer
print("Background APK download and viewport-only screenshot integration verified")
