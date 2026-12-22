#!/bin/bash
# Builds Flippery on macOS. Usage: ./build-mac.sh   -> out/flippery.apk
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}"
BT="$SDK/build-tools/35.0.0"; JAR="$SDK/platforms/android-35/android.jar"
O="$DIR/out"; rm -rf "$O"; mkdir -p "$O/stubs" "$O/classes" "$O/dex" "$O/res"
javac -nowarn --release 11 -cp "$JAR" -d "$O/stubs" $(find "$DIR/stubs/de" "$DIR/stubs/hidden" -name '*.java') 2>&1 | grep -v '^Note:' || true
javac -nowarn --release 11 -cp "$O/stubs:$JAR" -d "$O/classes" $(find "$DIR/src" -name '*.java') 2>"$O/javac.log" || { cat "$O/javac.log"; exit 1; }
"$BT/d8" --release --min-api 31 --lib "$JAR" --classpath "$O/stubs" --output "$O/dex" $(find "$O/classes" -name '*.class')
"$BT/aapt2" compile --dir "$DIR/res" -o "$O/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest "$DIR/AndroidManifest.xml" -A "$DIR/assets" -o "$O/unsigned.apk" "$O/res.zip"
(cd "$O/dex" && zip -q "$O/unsigned.apk" classes*.dex)
"$BT/zipalign" -f -p 4 "$O/unsigned.apk" "$O/aligned.apk"
"$BT/apksigner" sign --ks "$DIR/signing/debug.keystore" --ks-pass pass:android --key-pass pass:android --out "$O/flippery.apk" "$O/aligned.apk"
"$BT/apksigner" verify "$O/flippery.apk"; echo "Built $O/flippery.apk"
