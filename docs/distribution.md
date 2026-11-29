# VoiceKey Android distribution

## After GitLab review

| Channel | Fit for VoiceKey | Update ownership |
| --- | --- | --- |
| **GitHub Releases with Obtainium** | Lowest-effort first public release. A signed ARM64 APK works for direct installs and gives Obtainium users a release URL to follow. | Existing installs can keep the built-in Wi-Fi checker. Obtainium users can turn off VoiceKey's automatic checks and let Obtainium handle updates. |
| **René's own F-Droid-compatible repository** | A single signed catalog for VoiceKey and future Android utilities. Users add the repository to an F-Droid-compatible client once. The catalog requires its own signed index and HTTPS hosting. | The repository serves the developer-signed managed APK. The client handles updates. |
| **Official F-Droid catalog** | A discovery channel after the source is public under an approved free-software license. Reviewers need to assess the build recipe, prebuilt native dependencies, optional model downloads and the accessibility service. | F-Droid builds and signs by default. A reproducible-build submission can preserve the developer's APK signature. |
| **IzzyOnDroid** | The APK now fits the usual 30 MB limit. Its policy generally rejects apps with generative-AI-written code, which makes this a poor fit for this project. | IzzyOnDroid normally follows signed upstream release assets. |

Sources: [Obtainium](https://github.com/ImranR98/Obtainium), [F-Droid repository setup](https://f-droid.org/docs/Setup_an_F-Droid_App_Repo/), [F-Droid inclusion](https://f-droid.org/docs/Inclusion_Policy/), [F-Droid reproducible builds and upstream signatures](https://f-droid.org/docs/Reproducible_Builds/), [IzzyOnDroid inclusion and AI policy](https://izzyondroid.org/docs/general/AppInclusionPolicy/).

## Release and update paths

- The direct APK keeps `com.renezander.voicekey` and the existing release signer. Release assets and the existing Ash `latest.json` feed can carry the same signed file after approval. Existing Android installations continue to check that feed. The downloader pins the release host, the exact versioned file path, package ID, installed signer, SHA-256 and increasing version code.
- The managed APK uses the same app ID and, when signed by the developer, the same signer. It has no built-in update job or APK installer permission. A catalog is responsible for delivering updates. Use one update channel per install and keep version codes increasing across releases. A differently signed F-Droid build requires a reinstall to switch channels.
- Android developer verification for off-Play distribution has a separate Android Developer Console. Check the official rollout for the launch regions. Android can also require users to explicitly allow restricted settings for Accessibility after a sideload. [Developer verification](https://developer.android.com/developer-verification) · [Restricted settings](https://support.google.com/android/answer/12623953)
