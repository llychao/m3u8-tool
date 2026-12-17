#!/bin/bash
# 构建 M3U8小工具 APK（无 Gradle，javac + R8 裁剪混淆 + aapt + apksigner）
set -e
cd "$(dirname "$0")"
SDK=${ANDROID_SDK:-/root/android-sdk}
JAR=$SDK/p33/android-13/android.jar
R8_JAR=$SDK/bt/android-14/lib/d8.jar
OUT=build
APK="M3U8小工具.apk"
rm -rf $OUT && mkdir -p $OUT/classes $OUT/dex $OUT/gen

aapt package -f -M AndroidManifest.xml -S res -I "$JAR" -F $OUT/app-unsigned.apk -J $OUT/gen

SRC=$(find src -name '*.java')
R_JAVA=$(find $OUT/gen -name 'R.java')
javac -source 8 -target 8 -bootclasspath "$JAR" -encoding UTF-8 -nowarn \
    -d $OUT/classes $SRC $R_JAVA

java -cp "$R8_JAR" com.android.tools.r8.R8 --release --min-api 24 --lib "$JAR" \
    --pg-conf proguard-rules.pro --pg-map-output $OUT/mapping.txt \
    --output $OUT/dex $(find $OUT/classes -name '*.class')

aapt package -f -M AndroidManifest.xml -S res -I "$JAR" -F $OUT/app-unsigned.apk
( cd $OUT/dex && aapt add ../app-unsigned.apk classes.dex >/dev/null )

zipalign -f 4 $OUT/app-unsigned.apk $OUT/app-aligned.apk
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias m3u8tool -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=M3U8Tool, OU=DSH, O=DSH, L=CN, S=CN, C=CN" >/dev/null 2>&1
fi
apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
    --out "$APK" $OUT/app-aligned.apk
apksigner verify "$APK" && echo "BUILD OK -> $(pwd)/$APK"
