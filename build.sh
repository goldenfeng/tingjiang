#!/bin/sh
# 无 Gradle 的 Android 构建脚本：aapt2 -> javac -> d8 -> zipalign -> apksigner
# 版本号规则：每次构建自动 +0.01（从 version.txt 读当前号并写回新号），
# 大版本号升级由用户手动改 version.txt 决定。
# 产物名 = 听讲v[版本号].apk；不带参数则用 version.txt 当前号 +0.01。
# 脚本可在工程根目录或任意上级目录调用：先定位自身所在工程根，再执行构建。
set -e

cd "$(dirname "$0")"

SDK=${ANDROID_SDK_ROOT:-/opt/android-sdk}
BT="$SDK/build-tools/34.0.0"
AJ="$SDK/platforms/android-34/android.jar"
SRC=src/main
OUT=build

# 版本号管理：base = 传入参数 或 version.txt；本次产物版本 = base + 0.01，并写回 version.txt
VERSION_FILE="version.txt"
if [ -n "${1:-}" ]; then
    BASE_VERSION="$1"
else
    if [ -f "$VERSION_FILE" ]; then
        BASE_VERSION="$(head -n1 "$VERSION_FILE" | tr -d '[:space:]')"
    else
        BASE_VERSION="1.16"
    fi
fi
# 十进制 +0.01（仅当未显式传参数时递增；显式传参则原样使用）
if [ -n "${1:-}" ]; then
    NEW_VERSION="$1"
else
    NEW_VERSION=$(awk -v v="$BASE_VERSION" 'BEGIN{printf "%.2f", v + 0.01}')
fi
if [ -z "${1:-}" ] && [ -f "$VERSION_FILE" ]; then
    echo "$NEW_VERSION" > "$VERSION_FILE"
fi
VARIANT="$NEW_VERSION"
NAME="听讲v${VARIANT}"
# 应用版本号（APK 元数据）：versionName = 本次产物版本；
# versionCode 取整数形式，1.17 -> 117
VERSION_NAME="$VARIANT"
VERSION_CODE="${VERSION_NAME//./}"

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/res"

echo "[1/6] aapt2 compile"
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/res.zip"

echo "[2/6] aapt2 link"
"$BT/aapt2" link -o "$OUT/base.apk" \
    -I "$AJ" \
    --manifest "$SRC/AndroidManifest.xml" \
    -R "$OUT/res.zip" \
    --java "$OUT/gen" \
    --min-sdk-version 26 \
    --target-sdk-version 34 \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
    --auto-add-overlay

# 第三方依赖（SMB 用 jcifs-ng + slf4j-api + bouncycastle；jar 放在 libs/，缺失时自动下载）
LIBS="$PWD/libs"
mkdir -p "$LIBS"
fetch_jar() {
    [ -f "$LIBS/$1" ] && return 0
    echo "  下载依赖 $1"
    curl -fsSL -o "$LIBS/$1" "https://repo1.maven.org/maven2/$2" || {
        echo "下载失败：$1（可以手动放到 $LIBS/）"; exit 1; }
}
# 注意：bcprov 的正式包是多版本 jar（META-INF/versions/9 + module-info.class），
# build-tools 34 的 d8 处理不了，仓库里的 libs/bcprov-jdk18on-1.76.jar 已剔除这些条目
# （Android 的 ART 本来也不支持 multi-release jar）。
# 版本必须跟 jcifs-ng 2.1.10 声明的 bcprov-jdk18on 1.76 对齐：
# 1.70(jdk15on) 里 DLApplicationSpecific 不继承 ASN1TaggedObject，SPNEGO 解析会 ClassCastException。
fetch_jar jcifs-ng-2.1.10.jar eu/agno3/jcifs/jcifs-ng/2.1.10/jcifs-ng-2.1.10.jar
fetch_jar slf4j-api-1.7.36.jar org/slf4j/slf4j-api/1.7.36/slf4j-api-1.7.36.jar
fetch_jar bcprov-jdk18on-1.76.jar org/bouncycastle/bcprov-jdk18on/1.76/bcprov-jdk18on-1.76.jar
LIBCP=$(ls "$LIBS"/*.jar | tr '\n' ':')

echo "[3/6] javac"
find "$SRC/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac --release 11 -encoding UTF-8 \
    -classpath "$AJ:$LIBCP" \
    -d "$OUT/classes" @"$OUT/sources.txt"

echo "[4/6] d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --release --lib "$AJ" --min-api 26 --output "$OUT/dex" @"$OUT/classes.txt" "$LIBS"/*.jar

echo "[5/6] package dex + zipalign"
(cd "$OUT/dex" && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "[6/6] sign"
# 签名密钥放在工程根目录，避免被 rm -rf build 清掉导致每次签名不同、无法覆盖安装
KS="localplayer.keystore"
if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -alias player \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass android -keypass android \
        -dname "CN=LocalAudioPlayer, OU=Dev, O=Dev, L=NA, ST=NA, C=CN"
fi
"$BT/apksigner" sign --ks "$KS" \
    --ks-pass pass:android --key-pass pass:android \
    --out "$NAME.apk" "$OUT/aligned.apk"

"$BT/apksigner" verify --verbose "$NAME.apk" | head -5
echo "OK -> $NAME.apk"
