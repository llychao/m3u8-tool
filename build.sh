#!/bin/bash
# 构建 M3U8小工具 APK（无 Gradle，javac + R8 裁剪混淆 + aapt + apksigner）
set -e
cd "$(dirname "$0")"
SDK=${ANDROID_SDK:-${ANDROID_HOME:-/root/android-sdk}}
JAR=${ANDROID_JAR:-$SDK/platforms/android-33/android.jar}
R8_JAR=${R8_JAR:-$SDK/build-tools/34.0.0/lib/d8.jar}
# Retain compatibility with the original on-device SDK layout.
[ -f "$JAR" ] || JAR=$SDK/p33/android-13/android.jar
[ -f "$R8_JAR" ] || R8_JAR=$SDK/bt/android-14/lib/d8.jar
if [ -d "$SDK/build-tools/34.0.0" ]; then
  export PATH="$SDK/build-tools/34.0.0:$PATH"
fi
KEYSTORE=${M3U8_KEYSTORE:-debug.keystore}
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
if [ ! -f "$KEYSTORE" ]; then
  echo "Signing keystore missing: $KEYSTORE. Restore the fixed signing key; do not generate a new key for each build." >&2
  exit 1
fi
apksigner sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
    --out "$APK" $OUT/app-aligned.apk
apksigner verify "$APK" && echo "BUILD OK -> $(pwd)/$APK"
