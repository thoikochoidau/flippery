#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
ANDROID_JAR="/data/data/com.termux/files/usr/share/java/android.jar"
STUBS="/data/data/com.termux/files/home/coversplit/stubs"
KEYSTORE="/data/data/com.termux/files/home/coversplit/build/debug.keystore"
BUILD="$DIR/build"

rm -rf "$BUILD/stub_classes" "$BUILD/classes" "$BUILD/dex" "$BUILD/unsigned.apk" "$BUILD/aligned.apk" "$BUILD/SwapD0D1.apk"
mkdir -p "$BUILD/stub_classes" "$BUILD/classes" "$BUILD/dex"

echo "[1/5] Compiling Xposed stubs..."
javac --release 11 -cp "$ANDROID_JAR" -d "$BUILD/stub_classes" \
  $(find "$STUBS/de" -name '*.java')

echo "[2/5] Compiling SwapD0D1..."
javac --release 11 -cp "$ANDROID_JAR:$BUILD/stub_classes" -d "$BUILD/classes" \
  $(find "$DIR/src" -name '*.java')

echo "[3/5] Converting classes to DEX..."
d8 --min-api 31 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class')

echo "[4/5] Packaging APK..."
aapt package -f -M "$DIR/AndroidManifest.xml" -S "$DIR/res" -A "$DIR/assets" \
  -I /system/framework/framework-res.apk -F "$BUILD/unsigned.apk"
(cd "$BUILD/dex" && aapt add "$BUILD/unsigned.apk" classes.dex >/dev/null)

echo "[5/5] Zipaligning & signing..."
zipalign -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
apksigner sign --ks "$KEYSTORE" --ks-pass pass:android \
  --key-pass pass:android --out "$BUILD/SwapD0D1.apk" "$BUILD/aligned.apk"
apksigner verify "$BUILD/SwapD0D1.apk"
echo "Built: $BUILD/SwapD0D1.apk"
