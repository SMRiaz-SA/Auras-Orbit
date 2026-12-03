# Android application

This directory is the canonical Android Gradle project. The separate `android-reference/` tree remains the legacy app and updater baseline; the desktop root also maps its `:library` module from `android-reference/library`.

## Version and variants

The latest public Android and desktop release remains `1.0.0.14` (Android version code `100000014`), published under tag [`v1.0.0.14`](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.14). The coordinated candidate targets `1.0.0.15` (Android version code `100000015`) and is not tagged or published as a release; current build and inspection evidence is recorded in the [2026-12-03 project status report](../PROJECT_STATUS_REPORT_2026-12-03.md). The root `APP_VERSION` and Android `ORBIT_RELEASE_VERSION_NAME` match. `LEGACY_ANDROID_APP_VERSION=1.0.0.06` remains the separate reference app's updater baseline. The Android release version code is derived from the numeric version components. Stable release builds keep application ID `com.auras.orbit` for the legacy updater path.

The player, Library/My Lists, saved-rating, and phone playback-settings changes carried into `.15` were accepted against `.14` builds on 2026-12-01; those dated checks remain tied to `.14`. The refreshed .15 source keeps provider links in **Sources**, video renditions and audio choices in **Tracks**, and subtitle controls in **Subtitles/CC**. See the [2026-12-03 project status report](../PROJECT_STATUS_REPORT_2026-12-03.md) for the latest local APK identity, targeted tests, and emulator checks. The player drawer uses compact 16:9 episode artwork with title/caption overlays and episode-specific art fallbacks; the earlier E35–E37 fallback observation refers to a prior .15 APK build. See the [Android changelog](CHANGELOG.md) and [Android feature gap register](../ANDROID_FEATURE_GAP_REGISTER.md). Published artifact sizes and hashes for `.14` remain in the [2026-11-29 published release report](../PROJECT_STATUS_REPORT_2026-11-29.md).

Debug and diagnostic variants use version name `0.1.0-shell`; diagnostic variants apply their configured application ID suffixes. The `cs3Acceptance` variant uses `.cs3acceptance`. These variants are for development and acceptance work, not stable release delivery.

## Build

Use JDK 17 and an installed Android SDK. From this directory:

```powershell
.\gradlew.bat :app:testDebugUnitTest --no-daemon --no-configuration-cache --console=plain
.\gradlew.bat :app:assembleDebug --no-daemon --no-configuration-cache --console=plain
.\gradlew.bat :app:assembleCs3Acceptance --no-daemon --no-configuration-cache --console=plain
```

Local stable builds automatically read the existing update-compatible signer from `android-reference/app/build/test-signing/local-signing.properties`, beside `android-reference/app/build/test-signing/auras-orbit-local-test.p12`. The `test-signing` name is historical: this private key matches the stable `.06` signer and is required for in-place updates. These files are ignored local build data; never commit or paste their contents. CI can continue to supply `AURAS_RELEASE_STORE_FILE`, `AURAS_RELEASE_STORE_PASSWORD`, `AURAS_RELEASE_KEY_ALIAS`, and `AURAS_RELEASE_KEY_PASSWORD` as protected environment secrets. The Gradle build has no debug-key fallback. From the repository root, the release verifier checks package/version metadata, the established legacy signer, native libraries, and APK alignment.

## Stable release — 2026-11-23

The public `1.0.0.12` release (2026-11-23) makes Home provider shelf pagination wait for horizontal scrolling into the final seven adapter items, with RTL-aware end detection, instead of prefetching adjacent posters or requesting another page as soon as a rail mounts. Android Home hero cards use provider background artwork when available for the selected title, while keeping its poster visible as a fallback. The Android Release APK keeps the existing update-compatible signer and application ID. The release workflow checks package/version metadata, signer, native libraries, and 16 KB alignment before attaching an APK to the project [GitHub Releases page](https://github.com/SMRiaz-SA/Auras-Orbit/releases).

## Stable coordinated release — 1.0.0.14 (2026-11-29)

The only functional fix in this release is for Android TV Home provider rails: all six visible posters now use a consistent width, including Home rails without pagination state. Phone and desktop functionality are unchanged. The TV emulator check confirmed six equal-width cards across multiple provider rails, horizontal scrolling, and D-pad focus movement. Build and acceptance details are in the [2026-11-29 published release report](../PROJECT_STATUS_REPORT_2026-11-29.md).

## Stable coordinated release — 1.0.0.13 (2026-11-29)

The release includes the Android Home, View All, title-page and player changes together with the desktop Home hero artwork/cache update. Android's Home captions use the provider feed's year when present; missing years remain blank. The View All grid uses balanced gutters while retaining its three-column phone layout and existing card dimensions. Emulator checks and published asset hashes are recorded in the [2026-11-29 published release report](../PROJECT_STATUS_REPORT_2026-11-29.md); the non-blocking TV picker and live-stream follow-ups are tracked in the [Android feature gap register](../ANDROID_FEATURE_GAP_REGISTER.md).

Local release artifacts are built without publishing: the Android APK is `app/build/outputs/apk/release/app-release.apk`; the versioned APK copy, portable Windows ZIP, installer, and source ZIP are under `../desktop-app/build/outputs/`. Exact published-release sizes and SHA-256 values for `.14` are in the [2026-11-29 published release report](../PROJECT_STATUS_REPORT_2026-11-29.md). The existing signing setup and application ID remain in use. The local delivery helper supports `-SkipPublishedReleaseCheck`, which skips only the public-release API comparison while retaining local version checks; default release/CI behavior is unchanged.

The featured Home card uses the title logo when available with a text fallback, then shows media type/year, rating, runtime, and synopsis on both phone and TV. Rating stars are gold on featured cards and poster captions. Missing metadata is fetched asynchronously and prefetched for up to two upcoming cards across the combined provider carousel. Home poster captions place media type left, year centered, and rating right without provider attribution; the year is shown when the Home feed item supplies it.

The hosted release workflow rebuilt and verified the published APKs from the release tag. Local package hashes and hosted release hashes are listed separately in the current status report because the hosted workflow rebuilds the binaries. Jellyfin, casting, and Zoom remain deferred.

## Subtitle implementation

Subtitle defaults are stored per profile. The language setting supports automatic selection using the device language, explicit `None`, or a chosen language tag. Subtitle appearance settings include text size, text color, background, and outline style, and apply to the player.

The player can select embedded text tracks or provider-reported subtitles for the current video link, load a local document (VTT, SRT, TTML/XML, SSA, or ASS), and search/load online subtitles through the four configured repositories: OpenSubtitles, Addic7ed, SubDL, and SubSource. The CC control toggles the selected track on and off.

Subtitle delay is session-only and adjusts in 250 ms steps within ±10 seconds. Reloading the current source for a timing change preserves the playback position and applies the source's video/provider and subtitle-specific headers.

## Third-party sources

See [third-party notices](THIRD-PARTY-NOTICES.md). The patched Torrentserver source is retained under `third-party/torrentserver/`; its required runtime AAR is in `app/libs/`.
