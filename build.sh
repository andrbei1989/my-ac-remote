#!/bin/bash
# Сборка без Gradle: sdk/ (build-tools 35, platform 34), ключ подписи задаётся через KS и KSPASS_FILE
set -e
cd "$(dirname "$0")"; B=sdk/android-15; J=sdk/android-34/android.jar
rm -rf out; mkdir -p out/c out/gen
$B/aapt2 compile --dir res -o out/res.zip
$B/aapt2 link -I $J --manifest AndroidManifest.xml -A assets --java out/gen -o out/a.apk out/res.zip --min-sdk-version 24 --target-sdk-version 34
javac -nowarn -source 11 -target 11 -cp $J -d out/c $(find src out/gen -name '*.java') 2>&1 | grep -v "warning\|^Note\|Picked" || true
$B/d8 --release --min-api 24 --lib $J --output out $(find out/c -name '*.class')
(cd out && zip -q a.apk classes.dex)
$B/zipalign -f 4 out/a.apk out/b.apk
$B/apksigner sign --ks "$KS" --ks-pass "file:$KSPASS_FILE" --out out/my-ac.apk out/b.apk
$B/apksigner verify --verbose --print-certs out/my-ac.apk | grep -i "^Verified\|SHA-256" ; ls -l out/my-ac.apk
