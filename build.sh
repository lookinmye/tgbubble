#!/usr/bin/env bash
# 手动构建（工程无 Gradle Wrapper 时用）：aapt2 + javac + d8 + zipalign + apksigner
# 环境变量可覆盖：JAVA_HOME / BUILD_TOOLS / ANDROID_JAR / KEYSTORE / KS_PASS
set -euo pipefail
cd "$(dirname "$0")"

JAVA_HOME="${JAVA_HOME:?需设置 JAVA_HOME（JDK 17+）}"
BUILD_TOOLS="${BUILD_TOOLS:?需设置 BUILD_TOOLS（Android build-tools 目录）}"
ANDROID_JAR="${ANDROID_JAR:?需设置 ANDROID_JAR（android.jar 路径）}"
KEYSTORE="${KEYSTORE:-./tgbubble-release.jks}"
KS_PASS="${KS_PASS:?需通过环境变量 KS_PASS 提供签名口令}"
VERSION_CODE=109
VERSION_NAME=12.2
OUT="TGBubble-${VERSION_NAME}.apk"

export PATH="$JAVA_HOME/bin:$PATH"
WORK=build/manual
rm -rf "$WORK"
mkdir -p "$WORK/gen" "$WORK/classes" "$WORK/dex"

# 1) 资源编译 + 链接（临时清单注入 package，源码清单保持 Gradle 规范）
"$BUILD_TOOLS/aapt2" compile --dir app/src/main/res -o "$WORK/res.zip"
sed 's/<manifest /<manifest package="com.tgbubble.app" /' \
  app/src/main/AndroidManifest.xml > "$WORK/AndroidManifest.xml"
"$BUILD_TOOLS/aapt2" link -o "$WORK/base.apk" \
  --manifest "$WORK/AndroidManifest.xml" \
  -I "$ANDROID_JAR" \
  -A app/src/main/assets \
  --java "$WORK/gen" \
  --min-sdk-version 26 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  "$WORK/res.zip"

# 2) Java 编译（Xposed 桩仅编译期）
find app/src/main/java "$WORK/gen" -name '*.java' > "$WORK/sources.txt"
javac --release 11 -encoding UTF-8 \
  -classpath "$ANDROID_JAR:app/libs/xposed-stub.jar" \
  -d "$WORK/classes" @"$WORK/sources.txt"

# 3) dex
"$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 26 \
  --output "$WORK/dex" $(find "$WORK/classes" -name '*.class')

# 4) 合并 dex 进 apk、对齐、签名
cp "$WORK/base.apk" "$WORK/unsigned.apk"
(cd "$WORK/dex" && zip -q ../unsigned.apk classes.dex)
"$BUILD_TOOLS/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -alias tgbubble -keyalg RSA -keysize 2048 -validity 10950 \
    -dname "CN=TGBubble, O=duwu" >/dev/null
  echo "已生成签名钥匙: $KEYSTORE（勿删，删了无法覆盖升级）"
fi
"$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" \
  --key-pass "pass:$KS_PASS" --out "$OUT" "$WORK/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --verbose "$OUT" | head -5
ls -lh "$OUT"
sha256sum "$OUT"
