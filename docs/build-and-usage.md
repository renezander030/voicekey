# VoiceKey for Android

VoiceKey is a floating, on-device dictation button for Android. It recognizes English and German, can clean up filler sounds and spelling, and pastes into the focused text field. The optional **VI** button restyles a short reply in a dry, direct tone inspired by Jason Duval from GTA VI.

## Installation and compatibility

VoiceKey requires Android 13 or later and an ARM64 device. Install the signed APK, open VoiceKey, then choose **Manage speech models** to download a model. Grant microphone permission and enable VoiceKey in Android Accessibility. A sideload can require **Allow restricted settings** in Android's app info first. [Android restricted settings](https://support.google.com/android/answer/12623953)

| Device | Evidence |
| --- | --- |
| **Google Pixel 8a** | Physical phone used for the original 1.0 series. VoiceKey 1.0.9 was confirmed installed on Android 17. |
| **Android 16 ARM64 emulator** | Test environment for the 1.1 review build, including native and keyboard-only editor VI previews. |
| Google Pixel 8, 8 Pro, 9, 9 Pro and 9a | Expected to work based on matching Android and ARM64 requirements. These five models are untested. |

[Google Pixel hardware specifications](https://support.google.com/pixelphone/answer/7158570)

## Offline speech models

Choose **Download**, **Use model** or **Remove** in the model picker. A download shows progress and verifies pinned file sizes and SHA-256 hashes. The first available download becomes active. Existing users who already extracted Parakeet keep it on upgrade and can remove it. Model downloads contact Hugging Face. Speech recognition works offline after download.

| Model | Languages | Download |
| --- | --- | ---: |
| NVIDIA Parakeet TDT v3 | English, German and other European languages | 671 MB |
| Whisper Tiny.en | English only | 104 MB |
| Whisper Base.en | English only | 161 MB |
| Whisper Tiny | Multilingual, including English and German | 104 MB |
| Whisper Base | Multilingual, including English and German | 161 MB |

Parakeet is the original VoiceKey model. Tiny is the smaller Whisper option. Base is larger. [Parakeet model card](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) · [Whisper model documentation](https://github.com/openai/whisper#available-models-and-languages)

## Dictation and cleanup

1. Focus an editable field. Drag the floating microphone to move it.
2. Tap to dictate, then tap the checkmark to finish and paste at the cursor or selection. Tap × to cancel.
3. Turn on **Proofread spelling**, **Remove filler sounds** or **Learn corrected words** as needed. Saved replacements use whole words or phrases. A learning prompt offers Save and Skip after an eligible correction.

VoiceKey processes microphone audio and draft text on the phone, holds them in memory during the operation and keeps no dictation history. It skips password and Android-marked sensitive fields. Word learning looks briefly at the field you just dictated into and saves a replacement when you approve it.

## VI reply examples

Enable **Jason-style rewrite** to add VI beside the microphone and beside Cancel and Finish while recording. VI previews a draft of one or two sentences. The checkmark replaces the original field if its contents still match. Tap × to keep the original. A draft that already uses direct wording can stay as written.

VoiceKey reads the message you are composing, and adds any dictation you make in the same session. It uses only that text. To refer to an earlier message, put the relevant detail in your own reply. For instance, include which keys and what time you mean.

| Your draft | VI preview |
| --- | --- |
| Would you be able to meet me at the diner on Tuesday at 4 to collect the keys? | Can you meet me at the diner on Tuesday at 4 to collect the keys? |
| I will take care of it. There is no rush. | I'll handle it. No rush. |
| Das passt für mich. Ich werde gleich da sein. | Passt für mich. Ich bin gleich da. |

VI uses a built-in [English and German phrase guide](../app/src/main/assets/vi-phrases.tsv) with 93 original transformations for questions, plans, acknowledgments and follow-ups. It runs locally and has no separate model download. Rewriting typed text takes a fraction of a second in the emulator. Rewrites that include new speech also wait for transcription.

[Rockstar's character profile](https://www.rockstargames.com/VI/only-in-leonida/jason). VoiceKey's examples and phrase guide are original fan-inspired text.

## Screenshots

The 1.0 gallery shows the floating VI controls in [Google Messages](screenshots/messages-vi.png) and a [sample group chat](screenshots/after-hours-vi.png) using synthetic drafts.

## App updates and builds

Direct APK installations can use **Automatic updates on Wi-Fi** in VoiceKey after Android grants install permission. The updater verifies each download's version, package, signing certificate and checksum. The store-managed build delegates updates to its store. [Distribution options](distribution.md)

The build uses JDK 21+, Python 3.11+, Android SDK platform 36 and build-tools 36.0.0.

```sh
./release/fetch_dependencies.sh
./build.sh
UPDATE_CHANNEL=managed UNSIGNED=1 ./build.sh
```

`UPDATE_CHANNEL=managed` omits the in-app updater and its installer permissions. `UNSIGNED=1` produces an aligned APK for external signing. A local signed build uses its own key unless the original release signer is available. Existing official installs require the official signer for in-place updates. [Third-party notices](../app/src/main/assets/NOTICE.txt)

The source archive restores the bundled ONNX Runtime notices from the published VoiceKey APK during dependency setup and verifies their checksum.

Built by [René Zander](https://renezander.com/).
