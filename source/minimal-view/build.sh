#!/bin/bash
# Builds without Gradle. Needs: BT (build-tools), JAR (android-24/android.jar), KS (keystore)
set -e
cd "$(dirname "$0")"
rm -rf build && mkdir -p build/classes build/gen build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/u.apk -I "$JAR" --manifest AndroidManifest.xml --java build/gen -A assets build/res.zip
javac -nowarn --release 8 -cp "$JAR:libs/conscrypt.jar" -d build/classes $(find src build/gen -name '*.java') 2>&1 | grep -vE '^(warning|Note|Picked|[0-9]+ warning)' || true
${D8:-"$BT/d8"} --release --min-api 24 --lib "$JAR" --output build/dex libs/conscrypt.jar $(find build/classes -name '*.class')
(cd build/dex && zip -q ../u.apk classes*.dex)
cp -r jni build/lib && (cd build && zip -qr u.apk lib)
"$BT/zipalign" -f 4 build/u.apk build/a.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:${KS_PASS:?} --key-pass pass:${KS_PASS:?} --out build/MinimalView.apk build/a.apk
"$BT/apksigner" verify --print-certs build/MinimalView.apk | head -2
ls -la build/MinimalView.apk
