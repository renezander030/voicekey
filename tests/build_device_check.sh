#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
TOOLS="$SDK/build-tools/36.0.0"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
OUT="$PWD/build/device-check"
mkdir -p "$OUT"/{assets,classes,dex}
FIXTURES="$PWD/vendor/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/test_wavs"
BASE=https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/ed5d745623472f97cfc2e6c2916ee248798fc5a8/test_wavs
fixture() {
  local name="$1" checksum="$2" target="$OUT/assets/$1"
  if [[ -f "$FIXTURES/$name" ]]; then
    cp "$FIXTURES/$name" "$target"
  elif ! printf '%s  %s\n' "$checksum" "$target" | shasum -a 256 -c --status; then
    curl -fsSL --retry 2 "$BASE/$name" -o "$target"
  fi
  printf '%s  %s\n' "$checksum" "$target" | shasum -a 256 -c --status
}
fixture en.wav 148b936b43ce7c546a866e64da059f0458aee2d65e617f16e9d94f06e8d99ed6
fixture de.wav 36d3c4845b9808a1656a2a2e92d884590e2db94389e6fe559643291ae0cd3710
"$TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest tests/device/AndroidManifest.xml \
  --min-sdk-version 33 --target-sdk-version 36 --version-code 1 --version-name 1.0 \
  -A "$OUT/assets" -o "$OUT/unsigned.apk"
javac --release 17 -cp "$ANDROID_JAR:$PWD/build/${VERSION_CODE:-12}/classes" \
  -d "$OUT/classes" tests/device/*.java
jar cf "$OUT/tests.jar" -C "$OUT/classes" .
"$TOOLS/d8" --release --min-api 33 --lib "$ANDROID_JAR" --output "$OUT/dex" "$OUT/tests.jar"
(cd "$OUT/dex" && zip -q -j "$OUT/unsigned.apk" classes.dex)
"$TOOLS/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$TOOLS/apksigner" sign --ks .signing/release.p12 --ks-pass file:.signing/password \
  --ks-key-alias voicekey --out "$OUT/VoiceKeyDeviceCheck.apk" "$OUT/aligned.apk"
