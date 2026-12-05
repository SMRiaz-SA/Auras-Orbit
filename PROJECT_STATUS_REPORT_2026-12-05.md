# Project status report — 2026-12-05

## Release state

The latest public release is [**1.0.0.16**](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.16), with Android version code **100000016** and minimum Android API 23. The release source commit `7ecfb0186c3c0f899cd1317e8854f34d02103133` was pushed to `main` and tagged `v1.0.0.16`.

The tag-based GitHub Actions release workflow completed successfully (run `47493261574`); version checks, formatting, JVM/native tests, distribution verification, Android APK verification, installer and portable packaging, and release publication all passed. The release provides the Android APKs, Windows installer, and portable ZIP. This status report and current-version documentation are being reconciled in a follow-up `main` commit; the release tag remains on the verified release source commit.

## Warning audit

- A fresh `:app:testDebugUnitTest :app:lintDebug :app:lintRelease --warning-mode=all` run completed successfully. All **250 unit tests passed**; both lint variants have **no active findings**. Twelve `NewerVersionAvailable` advisories remain filtered by the lint baseline: four Jackson artifacts and eight JetBrains Compose artifacts.
- The current Android minimum is API 23, which the project explicitly retains. Compose 1.13 requires API 24 and Jackson 2.23 requires API 26; upgrading would drop support for Android 23–25. Those 12 dependency-version notices remain intentionally baseline-filtered for compatibility. They are not active compiler or lint findings.
- `tmdb-java` was updated to published version 2.14.0, which removed its stale baseline entry. TMDB episode data now supplies each episode's runtime, removing the deprecated series-wide runtime access and providing episode durations where available.
- The TV emulator exposed leaked player track dialogs and an actor-title dialog when their activities were destroyed. Player dialogs are dismissed during teardown, a second track menu closes the first, and actor-credit dialogs are tracked and dismissed with their search. Focused emulator reruns cover these paths.
- A playback audit found optional audio selection and failure recovery always resumed the player. They now retain the player's prior play/pause state; the TV test asserts paused fallback and waits for actual playback after resume. Screenshot failures also remove partial or stale fixture files.
- The local Windows packaging build surfaced one redundant safe call and two unannotated experimental Coil usages in the Home hero. The safe call is removed and the focused function opts into the existing blackhole-decoder API. The final packaging rerun compiled desktop Kotlin without warnings.
- Test logs also contain platform messages from the Google TV launcher and media shell. The `ContinueWatchingRepository` refresh error was emitted by `com.google.android.tvlauncher`; Cast setup errors came from the separate media-shell process. Casting remains deferred. Android 16's window-back dispatcher also logs callback cancellation during teardown; the affected back-navigation tests pass, with no Orbit window leak, fatal exception, or ANR in their logs.
- The audio fallback test deliberately supplies a missing local audio file to exercise recovery, so its player log contains an expected `FileNotFoundException` / source-error entry. The same TV AVD emits Goldfish `Codec2`/`MediaCodec`, inaccessible `vendor.display-size`, and audio-output warnings while playing the fixture; playback recovers and the 5-test suite passes. These are emulator codec/platform diagnostics, not lint/compiler findings or an Orbit crash.
- The Gradle message recommending configuration-cache use is informational. It is not a compiler or lint warning.

## Verification

- `:app:testDebugUnitTest`: **250 tests passed; 0 failed, 0 errors, 0 skipped** in the fresh run.
- `:app:lintDebug` and `:app:lintRelease`: both succeeded with **0 active findings**. Lint explicitly reports 12 baseline-filtered dependency advisories; the latest run used `--warning-mode=all` and emitted only the informational configuration-cache suggestion.
- `Cs3AudioTracksInstrumentationTest`: **5/5 passed** on `AurasOrbitPreviewTV` (Android 16 / API 36) after rebuilding with the pause-preservation fix; the prior two dialog leaks were absent from the fresh per-test logs, and the sampled log scan found no fatal exception, ANR, or window leak.
- `HomeCardSizingInstrumentationTest`: **7/7 passed** on the TV AVD, including the profile-isolation case that had failed in an earlier broad run.
- `LiveHlsRecoveryRuntimeInstrumentationTest`: **3/3 passed** on the TV AVD after extending only the player-activity launch monitor wait to 30 seconds.
- `ActorFilmographyTmdbInstrumentationTest`: **7/7 passed** on the TV AVD; no actor-dialog leak was found in the fresh logs.
- `HomeFeedRouteRetentionInstrumentationTest`: **9/9 passed**, including D-pad paging, rapid artwork reuse, and focus/anchor restoration.
- `OrbitShellActivityBackNavigationInstrumentationTest`: **8/8 passed** in a fresh `connectedQueueRenderAndroidTest` run on the required isolated QueueRender package, including the Continue Watching empty state.
- `IncomingRequestConfirmationInstrumentationTest`: **8/8 passed** in its isolated fixture after creating the variant's production-application gate and a disposable test profile.
- A first BackNavigation attempt used regular Debug and stopped at its QueueRender package precondition; the correctly isolated rerun passed 8/8. A first incoming-request attempt lacked its isolated app gate/profile and stopped during setup; the suite then passed under its required setup.
- One unfiltered QueueRender command selected tests belonging to several isolated variants and reported setup failures. It is not a valid all-suite product result; release evidence uses focused runs under each test's required variant.
- `git diff --check` passed after the latest source, changelog, and status-report edits.

The current evidence is from a TV AVD running Android 16 / API 36. The HLS instrumentation uses a local fixture, so it does not prove recovery with a real provider stream. Jellyfin and Cast were not tested because they remain deferred.

## Local release outputs

The final `build-local-deliverables.ps1 -ForceArchives` run completed all formatting checks, JVM tests, native tests, desktop packaging, Android release assembly, distribution verification, and source packaging. Its Android release checks confirmed version `1.0.0.16`, version code `100000016`, minSdk 23, the existing release signer, and 16 KB alignment for four 64-bit native libraries. The APK was installed on the TV AVD and launched into `OrbitShellActivity`.

- `Auras-Orbit-Setup.exe` — 229,835,091 bytes; SHA-256 `D3A376203A76B0B7F47D82F6C9EF133DD1DF0D26ED2E320F029D58D73C609182`.
- `Auras-Orbit-Portable-1.0.0.16.zip` — 276,155,691 bytes; SHA-256 `4B95DC35533B5179227342897DA3958634EC59D3E8A2537FAC10B0028BA2E313`.
- `Auras-Orbit-Source-1.0.0.16.zip` — 94,683,911 bytes; SHA-256 `9D1DB4E2F0C307E3583A8A8D7DF614B66EF04062E0037C6780C61B9C385F3862`.
- `Auras-Orbit.apk` and `1.0.0.16.apk` — 71,680,227 bytes each; SHA-256 `543B5D7C4B6700239766DF9FE2E3678D7966E7F9EBBC649F7BCFCABCB6F38C32`.

The deliverable output folders contain only version `.16` release files; no older numbered release artifacts remain there. These are local build outputs from the verified `.16` release source. The GitHub release workflow independently rebuilt and published the installer, portable ZIP, and APKs; the source ZIP remains a local deliverable.

## Worktree and emulator

The release source and `v1.0.0.16` tag are published on GitHub. The isolated incoming-request test used the separate `com.auras.orbit.debug` package and a disposable `OrbitAudit` profile; it did not alter the regular Orbit profile.

User-facing changes are recorded in the [root changelog](CHANGELOG.md) and [Android changelog](android/CHANGELOG.md). Historical feature-gap notes remain in [ANDROID_FEATURE_GAP_REGISTER.md](ANDROID_FEATURE_GAP_REGISTER.md).
