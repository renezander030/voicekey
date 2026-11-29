#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

VERSION_CODE="${VERSION_CODE:-12}"
VERSION_NAME="${VERSION_NAME:-1.1.0}"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
TOOLS="$SDK/build-tools/36.0.0"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
CHANNEL="${UPDATE_CHANNEL:-direct}"
MANIFEST="app/src/main/AndroidManifest.xml"
case "$CHANNEL" in
  direct) OUT="$PWD/build/$VERSION_CODE"; SELF_UPDATES=true; SUFFIX="" ;;
  managed) OUT="$PWD/build/$VERSION_CODE-managed"; SELF_UPDATES=false; SUFFIX="-managed" ;;
  *) echo "Unknown update channel: $CHANNEL" >&2; exit 1 ;;
esac
KEY="$PWD/.signing/release.p12"
PASSWORD="$PWD/.signing/password"
mkdir -p "$OUT"/{assets,classes,dex,jars} delivery
if [[ "$CHANNEL" == managed ]]; then
  python3 release/prepare_manifest.py "$MANIFEST" "$OUT/AndroidManifest.xml"
  MANIFEST="$OUT/AndroidManifest.xml"
fi
cat > "$OUT/BuildChannel.java" <<CHANNEL_JAVA
package com.renezander.voicekey;
final class BuildChannel { static final boolean SELF_UPDATES = $SELF_UPDATES; }
CHANNEL_JAVA

python3 release/prepare_assets.py "$OUT/assets"
cp app/src/main/assets/* "$OUT/assets/"
unzip -p vendor/sherpa-onnx-2.0.3.aar classes.jar > "$OUT/jars/sherpa-onnx.jar"
DEPS=("$OUT/jars/sherpa-onnx.jar" "$PWD/vendor/kotlin-stdlib-2.4.0.jar")
DEP_CLASSPATH="$(IFS=:; echo "${DEPS[*]}")"
SOURCES=(app/src/main/java/com/renezander/voicekey/*.java)

"$TOOLS/aapt2" compile --dir app/src/main/res -o "$OUT/resources.zip"
"$TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest "$MANIFEST" \
  --min-sdk-version 33 --target-sdk-version 36 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --java "$OUT/classes" -A "$OUT/assets" -o "$OUT/resources.apk" "$OUT/resources.zip"

javac --release 17 -encoding UTF-8 -cp "$ANDROID_JAR:$DEP_CLASSPATH" \
  -d "$OUT/classes" "$OUT/classes/com/renezander/voicekey/R.java" "$OUT/BuildChannel.java" "${SOURCES[@]}"
jar cf "$OUT/jars/app.jar" -C "$OUT/classes" .
java -cp "$PWD/vendor/r8-9.1.57.jar" com.android.tools.r8.D8 \
  --release --min-api 33 --lib "$ANDROID_JAR" --output "$OUT/dex" \
  "$OUT/jars/app.jar" "${DEPS[@]}"
python3 release/package_apk.py "$OUT"
"$TOOLS/zipalign" -f -P 16 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
APK="$PWD/delivery/VoiceKey-${VERSION_NAME}${SUFFIX}.apk"
if [[ "${UNSIGNED:-0}" == 1 ]]; then
  cp "$OUT/aligned.apk" "$APK"
else
  mkdir -p .signing
  chmod 700 .signing
  if [[ ! -e "$KEY" && ! -e "$PASSWORD" ]]; then
    (umask 077; openssl rand -hex 32 > "$PASSWORD")
    keytool -genkeypair -keystore "$KEY" -storetype PKCS12 -storepass:file "$PASSWORD" \
      -alias voicekey -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=VoiceKey Android Release"
  fi
  [[ -s "$KEY" && -s "$PASSWORD" ]]
  "$TOOLS/apksigner" sign --ks "$KEY" --ks-pass "file:$PASSWORD" --ks-key-alias voicekey --out "$APK" "$OUT/aligned.apk"
  "$TOOLS/apksigner" verify --verbose --print-certs "$APK"
fi
"$TOOLS/zipalign" -c -P 16 4 "$APK"
shasum -a 256 "$APK"
ls -lh "$APK"
