#!/bin/bash
# 手动构建脚本（不依赖 Gradle）
# 使用前请根据本机环境修改下面 4 个路径变量。
set -e

# ====== 按你的环境修改 ======
SDK=${SDK:-/opt/android-sdk}                 # Android SDK 根目录
PROJ=${PROJ:-$(cd "$(dirname "$0")/.." && pwd)}  # 项目根目录（默认本仓库根目录）
ENG=${ENG:-$PROJ/eng}                         # 依赖 jar 目录（见下方说明）
OUT=${OUT:-$PROJ/离线语音翻译.apk}             # 输出 APK
# =============================

BUILD_TOOLS=$SDK/build-tools/34.0.0
ANDROID_JAR=$SDK/platforms/android-34/android.jar
BUILD=$PROJ/build_tmp

# ENG 目录需包含以下依赖 jar（从对应 AAR/Maven 提取）：
#   eng/aar/classes.jar          sherpa-onnx Android AAR 的 classes.jar
#   eng/mt/ortcls/classes.jar    onnxruntime-android 的 classes.jar
#   eng/kotlin-stdlib.jar        kotlin-stdlib
#   eng/annotations.jar          androidx annotations（或兼容实现）
# 同时把 assets/model/ 下的大模型文件补齐（见 README 的 Releases 说明）。

for f in "$BUILD_TOOLS/aapt2" "$ANDROID_JAR" "$ENG/aar/classes.jar" "$ENG/mt/ortcls/classes.jar"; do
    [ -e "$f" ] || { echo "缺少依赖: $f"; exit 1; }
done

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/keystore"

echo "[1/9] 编译资源..."
$BUILD_TOOLS/aapt2 compile --dir "$PROJ/res" -o "$BUILD/compiled_res.zip"

echo "[2/9] 链接资源并生成 R.java..."
$BUILD_TOOLS/aapt2 link \
    -o "$BUILD/base.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$PROJ/AndroidManifest.xml" \
    -R "$BUILD/compiled_res.zip" \
    --java "$BUILD/gen" \
    --min-sdk-version 21 \
    --target-sdk-version 34 \
    --version-code 2 \
    --version-name 2.0 \
    --auto-add-overlay

echo "[3/9] 编译 Java 源码..."
find "$PROJ/src" "$BUILD/gen" -name "*.java" > "$BUILD/sources.txt"
javac -encoding UTF-8 -Xlint:-options -source 8 -target 8 \
    -cp "$ANDROID_JAR:$ENG/aar/classes.jar:$ENG/mt/ortcls/classes.jar" \
    -d "$BUILD/classes" \
    @"$BUILD/sources.txt"

echo "[4/9] 解包依赖 jar..."
mkdir -p "$BUILD/deps"
cd "$BUILD/deps"
unzip -q -o "$ENG/aar/classes.jar"
unzip -q -o "$ENG/kotlin-stdlib.jar" -x 'META-INF/*'
unzip -q -o "$ENG/annotations.jar" -x 'META-INF/*'
unzip -q -o "$ENG/mt/ortcls/classes.jar" -x 'META-INF/*'
rm -rf META-INF module-info.class 2>/dev/null || true
cd /

echo "[5/9] 打包 class 并转换为 dex..."
jar cf "$BUILD/appclasses.jar" -C "$BUILD/classes" .
jar cf "$BUILD/deps.jar" -C "$BUILD/deps" .
$BUILD_TOOLS/d8 --lib "$ANDROID_JAR" --min-api 21 \
    --output "$BUILD/dex" "$BUILD/appclasses.jar" "$BUILD/deps.jar"

echo "[6/9] 组装 APK（关键：以 base.apk 为基础追加，切勿全量重打包）..."
cp "$BUILD/base.apk" "$BUILD/unsigned.apk"
STAGE="$BUILD/stage"
rm -rf "$STAGE"
mkdir -p "$STAGE/lib/arm64-v8a" "$STAGE/lib/armeabi-v7a"
for f in "$BUILD/dex"/classes*.dex; do [ -e "$f" ] && cp "$f" "$STAGE"/; done
cp "$PROJ/jniLibs/arm64-v8a/"*.so "$STAGE/lib/arm64-v8a/"
cp "$PROJ/jniLibs/armeabi-v7a/"*.so "$STAGE/lib/armeabi-v7a/"
cp -r "$PROJ/assets" "$STAGE/assets"
cd "$STAGE"
# dex 与 native lib 用默认压缩
zip -q -r "$BUILD/unsigned.apk" classes*.dex lib
# 关键：assets 里的模型必须 Stored(-0) 不压缩。
# sherpa-onnx JNI 用 AAsset_getBuffer() 读取模型，该 API 只能映射未压缩 asset；
# 压缩文件返回 NULL 会导致 ASR/TTS 初始化失败（"离线引擎尚未就绪"）。
zip -q -r -0 "$BUILD/unsigned.apk" assets
cd /

echo "[7/9] 生成签名密钥..."
if [ ! -f "$BUILD/keystore/debug.jks" ]; then
    keytool -genkeypair -keystore "$BUILD/keystore/debug.jks" \
        -storepass android -keypass android -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

echo "[8/9] 对齐并签名..."
$BUILD_TOOLS/zipalign -f -v 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk" >/dev/null
$BUILD_TOOLS/apksigner sign \
    --ks "$BUILD/keystore/debug.jks" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --out "$OUT" "$BUILD/aligned.apk"

echo "[9/9] 验证 APK..."
$BUILD_TOOLS/apksigner verify "$OUT" && echo "签名验证通过"
echo "✓ 构建完成: $OUT"
ls -lh "$OUT"
