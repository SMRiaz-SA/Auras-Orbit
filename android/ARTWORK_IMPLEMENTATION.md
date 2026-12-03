# Android artwork pipeline repair

**Status:** Implemented and locally built as Orbit Android 1.0.0.16. Automated checks, release installation, and the provider-backed TV acceptance flow passed.

**Scope:** Android phone and TV application only. No desktop source changes or GitHub writes. The user-provided `aurasrepo` short URL was used only to configure a provider on the TV AVD.

## Findings

- Home quick-save could save a provider title without an image when the selected result lacked a usable poster or its request failed. That route did not use the detail-page fallback.
- Partial provider refreshes overwrote previously saved poster, year, synopsis, provider identity, media type, or detail URL with blank/default values.
- Continue Watching relied on retained local images even though the player could separately display a matching TMDB still or provider episode image.
- Async episode-art completion was vulnerable to applying to newer progress for the same title unless it compared the full profile/title/episode/artwork snapshot.
- Shell and Player had separate HTTP fetch loops with different redirect, timeout, and cancellation logic.

## Implementation

- Added a shared Android `ArtworkRepository` candidate, bounded fetch, validation/retention, and cleanup boundary used by My List and player episode-art requests.
- The shared fetch pins redirects to the original origin, reevaluates candidate headers for each target, blocks provider credentials to TMDB hostnames (including trailing-dot forms), enforces a 6 MiB response cap, preserves each caller's timeout, and supports Player cancellation.
- My List quick-save tries the selected result, one bounded details fallback, and permitted linked catalog artwork. Existing saved artwork is retained if no new image validates.
- `LocalLibraryStore.saveTitle` keeps known nonblank metadata when a later provider result is partial, while still accepting nonblank replacements.
- Player episode art is retained before it can populate Continue Watching. Compare-and-set updates require the exact current profile, title, episode coordinates, update time, and previous artwork reference.
- Provider headers for episode images use the validated origin of that exact episode image; they are withheld from other origins and all TMDB candidates.

## Changed files

- `CHANGELOG.md`
- `android/CHANGELOG.md`
- `android/ARTWORK_IMPLEMENTATION.md`
- `android/app/src/main/java/com/auras/orbit/artwork/ArtworkRepository.java`
- `android/app/src/test/java/com/auras/orbit/artwork/ArtworkRepositoryTest.java`
- `android/app/src/test/java/com/auras/orbit/artwork/ArtworkRepositoryFetchTest.java`
- `android/app/src/main/java/com/auras/orbit/library/LocalLibraryStore.java`
- `android/app/src/androidTest/java/com/auras/orbit/library/LocalLibraryStorePartialMetadataInstrumentationTest.java`
- `android/app/src/androidTest/java/com/auras/orbit/library/LocalLibraryStoreResumeArtworkCompareAndSetInstrumentationTest.java`
- `android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java`
- `android/app/src/main/java/com/auras/orbit/player/OrbitPlayerActivity.java`

No desktop source files changed.

## Verification

- Unit tests passed: `:app:testDebugUnitTest --tests com.auras.orbit.artwork.ArtworkRepositoryTest --tests com.auras.orbit.artwork.ArtworkRepositoryFetchTest --tests com.auras.orbit.ui.ProviderTitleArtworkDisplayPolicyTest` (13 tests, 0 failures).
- TV AVD instrumentation passed on Android 16: partial-metadata preservation (1/1), and resume-artwork compare-and-set (2/2) in separate filtered runs.
- The release build passed: `:app:assembleRelease "-PORBIT_RELEASE_VERSION_NAME=1.0.0.16"`.
- `android/app/build/outputs/apk/release/app-release.apk` reports package `com.auras.orbit`, version name `1.0.0.16`, and version code `100000016`; its SHA-256 is `43020CBFC7F4295B215EE14759DD6007C09567F768DF0C80CFB4570FF86C19ED`. `apksigner` verified v1 and v2 signatures. The APK installed and launched on `emulator-5554` (`AurasOrbitPreviewTV`).
- On `AurasOrbitPreviewTV` (`emulator-5554`, Android 16), the user-provided `aurasrepo` shortcut resolved to `SMRiaz-SA/Auras-Orbit-Extensions`; `StreamplayForAuras` v729 was enabled for the `Test` profile. Searching *Star Trek: Strange New Worlds* opened its provider title page with series artwork and episode stills. The title was saved with status **Watching** and its poster appeared in the Library Watching grid. S01E04, “Memento Mori,” played from the ready `[4K] Vidlink - MP4` source (53:53 duration; playback advanced to 0:04). After returning Home, Continue Watching displayed the S01E04 still and episode label. This resolves the provider setup blocker from the initial emulator pass.
- The connected instrumentation runner had previously removed the user-installed package during teardown. The release APK was installed afterward; the AVD now has a temporary local profile named `Test` created during the first-run check.
- `git diff --check` passed after implementation and documentation changes.

## Revert record

The verified implementation is recorded in local commit `f064fdd`. To roll back the code and its changelog entries, run `git revert f064fdd` from the project root. This is a local operation; nothing is pushed or published. The release APK is a generated local artifact and is not tracked by Git.

**Implementation commit:** `f064fdd` (`fix(android): unify artwork handling`).
