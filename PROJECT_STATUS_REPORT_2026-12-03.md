# Auras Orbit project status — 2026-12-03

## Local release candidate

Desktop and Android remain aligned on **1.0.0.15**; Android version code is **100000015**. The latest public release remains **1.0.0.14**. This is a coordinated local candidate; no version bump is part of this work. The current source changes align playback controls across platforms: provider links use one-line Orbit labels under **Sources**, rendition quality and audio tracks are shown under **Tracks**, and subtitle choices are kept under **Subtitles/CC**. Android video quality changes are staged until **Apply**; automatic selection and external audio remain available. Subtitle labels use readable language-first names and concise variants, with duplicate disambiguation and safe fallbacks.

## Targeted checks

- Android `:app:testDebugUnitTest` passed all 234 tests, including the new `ProviderLinkLabelFormatterTest` regression for CloudStream's unknown-quality sentinel (`400`). That test failed on the old behavior and passed after the formatter fix. `Cs3AudioTracksInstrumentationTest` passed all 5 tests on `emulator-5554`.
- The final Android release APK was built at `1.0.0.15` / code `100000015`, signer-verified, and installed in place on TV emulator `emulator-5554`; Orbit launched with the existing `Main` profile and saved Home content intact. In Orbit, the `aurasrepo` short URL resolved to Auras Orbit Extensions; its single StreamplayForAuras v727 plugin was installed and enabled in the test profile. Search returned Iron Man, provider playback started, and Tracks displayed 1080p, 720p, and 360p choices. Applying a changed quality was not confirmed.
- Desktop player contract tests passed 4/4; `node --check` passed for `player.js`; `:desktop-app:test` passed all 355 tests, and the full local delivery Gradle pass completed the desktop JVM, library, and native tests. The final `.15` portable app launched to Home; an earlier runtime pass confirmed playback and Tracks showed 4K at `3840×1600` with English and Hindi audio choices.
- The local delivery helper completed desktop distribution, installer, Android APK, source archive, and portable ZIP builds. The APK passed package/version/signer checks and 16 KB native-library alignment verification. The installer and archive verifiers passed. The source ZIP contains 3,083 files; its 16 inspected documentation entries have no dangling links to the excluded Dec 3 workspace report.

## Final local artifacts

The following files were generated locally from this source state; none have been uploaded as release assets.

| Artifact | Size | SHA-256 |
| --- | ---: | --- |
| Windows installer (`Auras-Orbit-Setup.exe`) | 229,821,405 | `2F7B8470AF8F2E0E3CC2454CDC8F322F6DF1052BA2A31CD3A92A36C6F93E707C` |
| Windows portable ZIP (`Auras-Orbit-Portable-1.0.0.15.zip`) | 276,152,765 | `4D7057DED02F5FA1B5B241AE188455F188E95C26047033093319BE8F4AE087D8` |
| Android APK (`Auras-Orbit.apk` and `1.0.0.15.apk`, identical) | 71,521,347 | `84DD8FBF0FF44D420540F0ED2EC63034C2FFD0C8F3E3A7ECA11536EF9FC6204F` |
| Source archive (`Auras-Orbit-Source-1.0.0.15.zip`) | 94,635,927 | `C55E48757C782853680DCB02868632719DF36F7F49D81E8239EB869CC66D9A80` |

## GitHub and worktree

The repository CI workflow runs on pushes to `main`; the release workflow runs only for a version tag. This update carries the source to `main` without a version tag or GitHub release; the locally generated build artifacts above are not uploaded by a branch push. The commit message is version-neutral.

## Hindmoviez follow-up

HindiMoviez/Hindmoviez remains a separate research item. No resolver change is included in this candidate; see [RESEARCH_CHECKLIST.md](RESEARCH_CHECKLIST.md) for the desktop and Android investigations.
