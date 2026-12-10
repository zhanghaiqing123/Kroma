#!/bin/bash
# Kroma 共存版（dev.kroma.open.hex）构建脚本
# 环境：arm64 Linux + JDK 17 + Android SDK 34（本机 /tmp/android-sdk）
# arm64 没有官方 aapt2 8.6，用系统 aapt2（Debian 14）覆盖；构建目录放 /tmp（/sdcard 不可执行）
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
rm -rf /tmp/kroma-build
mkdir -p /tmp/kroma-build
rsync -a --exclude build --exclude .gradle --exclude local.properties "$HERE/" /tmp/kroma-build/
cd /tmp/kroma-build
printf 'sdk.dir=/tmp/android-sdk\n' > local.properties
./gradlew assembleGithubDebug --no-daemon -Pandroid.aapt2FromMavenOverride=/usr/bin/aapt2
cp app/build/outputs/apk/github/debug/app-github-debug.apk "$HERE/../Kroma-0.11.0-hex.1-arm64.apk"
echo "APK: $HERE/../Kroma-0.11.0-hex.1-arm64.apk"
