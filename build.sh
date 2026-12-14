#!/bin/bash
# Kroma 共存版（dev.kroma.open.hex）构建脚本
# 环境：arm64 Linux + JDK 17 + Android SDK 34（本机 /tmp/android-sdk）
# arm64 没有官方 aapt2 8.6，用系统 aapt2（Debian 14）覆盖；构建目录放 /tmp（/sdcard 不可执行）
# 注意：/sdcard 上没有 rsync，也没有可执行位 → 用 tar 复制、chmod +x gradlew
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64

VER=$(grep -oP 'versionName "\K[^"]+' "$HERE/app/build.gradle")
CODE=$(grep -oP 'versionCode \K[0-9]+' "$HERE/app/build.gradle")
OUT="$HERE/../Kroma-$VER-arm64.apk"

rm -rf /tmp/kroma-build
mkdir -p /tmp/kroma-build
(cd "$HERE" && tar --exclude='./build' --exclude='./app/build' --exclude='./.gradle' --exclude='./local.properties' -cf - .) | tar -xf - -C /tmp/kroma-build
cd /tmp/kroma-build
printf 'sdk.dir=/tmp/android-sdk\n' > local.properties
chmod +x gradlew
./gradlew assembleGithubDebug --no-daemon -Pandroid.aapt2FromMavenOverride=/usr/bin/aapt2

cp app/build/outputs/apk/github/debug/app-github-debug.apk "$OUT"
echo "APK: $OUT"
echo "versionCode=$CODE versionName=$VER"
sha256sum "$OUT"
