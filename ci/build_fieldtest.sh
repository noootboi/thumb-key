#!/usr/bin/env bash
# Builds the field test app with the SDK's own tools, without Gradle
set -euo pipefail
out="$1"
here="$(cd "$(dirname "$0")/fieldtest" && pwd)"
bt="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)"
jar="$(ls -d "$ANDROID_HOME"/platforms/android-* | sort -V | tail -n 1)/android.jar"
work="$(mktemp -d)"
javac --release 8 -classpath "$jar" -d "$work/classes" "$here"/src/com/thumbkeytest/fields/*.java
"$bt/d8" --min-api 21 --lib "$jar" --output "$work" "$work"/classes/com/thumbkeytest/fields/*.class
"$bt/aapt2" link -o "$work/base.apk" -I "$jar" --manifest "$here/AndroidManifest.xml" \
  --min-sdk-version 21 --target-sdk-version 34
(cd "$work" && zip -q base.apk classes.dex)
"$bt/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
keytool -genkeypair -keystore "$work/test.jks" -storepass android -keypass android -alias test \
  -keyalg RSA -keysize 2048 -validity 365 -dname "CN=Field test" >/dev/null 2>&1
"$bt/apksigner" sign --ks "$work/test.jks" --ks-pass pass:android --key-pass pass:android \
  --out "$out" "$work/aligned.apk"
