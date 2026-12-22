#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
ANDROID_JAR="/data/data/com.termux/files/usr/share/java/android.jar"
BUILD="$DIR/build"

rm -rf "$BUILD/stub_classes" "$BUILD/classes" "$BUILD/dex" "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
mkdir -p "$BUILD/stub_classes" "$BUILD/classes" "$BUILD/dex"

echo "[1/5] Compiling Xposed & hidden framework stubs..."
javac --release 11 -cp "$ANDROID_JAR" -d "$BUILD/stub_classes" \
  $(find "$DIR/stubs/de" "$DIR/stubs/hidden" -name '*.java')

echo "[2/5] Compiling CoverSplit module..."
javac --release 11 -cp "$ANDROID_JAR:$BUILD/stub_classes" -d "$BUILD/classes" \
  $(find "$DIR/src" -name '*.java')

echo "[3/5] Converting classes to DEX..."
d8 --min-api 31 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class')

echo "[4/5] Packaging APK with aapt..."
aapt package -f -M "$DIR/AndroidManifest.xml" -S "$DIR/res" -A "$DIR/assets" \
  -I /system/framework/framework-res.apk -F "$BUILD/unsigned.apk"
(cd "$BUILD/dex" && aapt add "$BUILD/unsigned.apk" classes.dex >/dev/null)

echo "[5/5] Zipaligning and signing APK..."
zipalign -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
if [ ! -f "$BUILD/debug.keystore" ]; then
  keytool -genkeypair -v -keystore "$BUILD/debug.keystore" \
    -storepass android -alias androiddebugkey -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=CoverSplit,O=yungbae,C=US"
fi
apksigner sign --ks "$BUILD/debug.keystore" --ks-pass pass:android \
  --key-pass pass:android --out "$BUILD/CoverSplit.apk" "$BUILD/aligned.apk"
apksigner verify "$BUILD/CoverSplit.apk"

echo "Built: $BUILD/CoverSplit.apk"
