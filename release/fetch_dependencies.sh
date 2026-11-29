#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p vendor
cd vendor

fetch() {
  local source="$1" name="${3:-${1##*/}}" expected="$2"
  if ! printf '%s  %s\n' "$expected" "$name" | shasum -a 256 -c --status; then
    curl -fL --retry 2 "$source" -o "$name.part"
    printf '%s  %s\n' "$expected" "$name.part" | shasum -a 256 -c
    mv -f "$name.part" "$name"
  fi
}
fetch https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-2.0.3.aar \
  4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
fetch https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.4.0/kotlin-stdlib-2.4.0.jar \
  ccb14ff83fabcb11458b798dbc9824748ccdffeec79c9aba789e6ed1cda86b1c
fetch https://dl.google.com/dl/android/maven2/com/android/tools/r8/9.1.57/r8-9.1.57.jar \
  2c21870df0294bba3d5597a3de8f79e385650ea309d6dc55ffbeaa700bad18a5

fetch https://raw.githubusercontent.com/enz/german-wordlist/1071d87d9535b57b80ec076c699f2578a28ee9dc/words \
  20095928ca70974fb5d86e44f10181cee16e2831b0d4b1a4ddd12c261aebc5e9 german-words.txt
fetch https://registry.npmjs.org/dictionary-en/-/dictionary-en-4.0.0.tgz \
  160cba5e6c0230d43d70b0c929e498566ff2c3c4bcf840318d98ce28e31ee756

# The distribution archive restores the same upstream notices included in the signed APK.
notice=ONNXRuntime-ThirdPartyNotices.txt
notice_sha=e9e90971a8e75a9a8ac0c6412e29c1202d079998389915aa485f46c816c3b4cc
if [[ ! -f "../app/src/main/assets/$notice" ]] && ! printf '%s  %s\n' "$notice_sha" "$notice" | shasum -a 256 -c --status; then
  fetch https://github.com/renezander030/voicekey/releases/download/v1.1.0/VoiceKey-1.1.0.apk \
    8468772ab6d69fc9fd93fc2ff0ef3a99a5c92f1a4298a5612ac37de859a46cab VoiceKey-1.1.0-notices.apk
  unzip -p VoiceKey-1.1.0-notices.apk "assets/$notice" > "$notice.part"
  printf '%s  %s\n' "$notice_sha" "$notice.part" | shasum -a 256 -c
  mv -f "$notice.part" "$notice"
fi
