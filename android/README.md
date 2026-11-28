# Android application

This directory is the canonical Android Gradle project. The separate `android-reference/` tree remains the legacy app and updater baseline; the desktop root also maps its `:library` module from `android-reference/library`.

## Version and variants

The latest public Android and desktop stable release is `1.0.0.12` (Android version code `100000012`). The local Android-only candidate is `1.0.0.13` (version code `100000013`); it is unpublished. The desktop root's `APP_VERSION` remains `1.0.0.12`, and no desktop code changes are included. `LEGACY_ANDROID_APP_VERSION=1.0.0.06` remains the separate reference app's updater baseline. Android's `ORBIT_RELEASE_VERSION_NAME` is set independently for this local candidate. The release version code is derived from the numeric version components. Stable release builds keep application ID `com.auras.orbit` for the legacy updater path.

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

The current coordinated Android and desktop stable release is `1.0.0.12`, now the latest public release. It makes Home provider shelf pagination wait for horizontal scrolling into the final seven adapter items, with RTL-aware end detection, instead of prefetching adjacent posters or requesting another page as soon as a rail mounts. Android Home hero cards use provider background artwork when available for the selected title, while keeping its poster visible as a fallback. The Android Release APK keeps the existing update-compatible signer and application ID. The release workflow checks package/version metadata, signer, native libraries, and 16 KB alignment before attaching an APK to the project [GitHub Releases page](https://github.com/SMRiaz-SA/Auras-Orbit/releases).

## Local Android candidate — 1.0.0.13 (unpublished)

The current local work targets Android only. Desktop remains `1.0.0.12` with no desktop code changes. This candidate remains unpublished; no commit, tag, or release was made. On 2026-11-28, `:app:testDebugUnitTest` passed all 216 tests and `:app:assembleRelease` succeeded. The current local APK is `app/build/outputs/apk/release/app-release.apk` (SHA-256 `C55540E1A99FD2CF610B76285F8645A4BC17FA3C25B8C88E59CDAFD326A3473E`; 71,454,554 bytes). It is installed on the TV emulator and Pixel 6 phone AVD at version `1.0.0.13` / code `100000013`. Pixel acceptance passed direct-MP4 preview display/cleanup, hidden-control double-tap rewind/advance, PiP seek/play/pause/exit, blocked-transfer cancellation cleanup, and the Jellyfin fixture playback UI. TV MobLand S1E10 recap was declined without seeking; TalkBack exposed the Continue Watching actions with matching labels. The TV picker resolves only to Android's `DocumentsStub`, and runtime live recovery still needs a suitable provider stream; **these checks remain unverified, non-blocking follow-ups and neither blocks release**. The connected USB phone was not tested or modified; see the [v1.0.0.13 feature TODO](../V1.0.0.13_FEATURE_GAP_TODO.md) and [current project status report](../PROJECT_STATUS_REPORT_2026-11-28.md) for details. Jellyfin, casting, and Zoom remain deferred.

## Subtitle implementation

Subtitle defaults are stored per profile. The language setting supports automatic selection using the device language, explicit `None`, or a chosen language tag. Subtitle appearance settings include text size, text color, background, and outline style, and apply to the player.

The player can select embedded text tracks or provider-reported subtitles for the current video link, load a local document (VTT, SRT, TTML/XML, SSA, or ASS), and search/load online subtitles through the four configured repositories: OpenSubtitles, Addic7ed, SubDL, and SubSource. The CC control toggles the selected track on and off.

Subtitle delay is session-only and adjusts in 250 ms steps within ±10 seconds. Reloading the current source for a timing change preserves the playback position and applies the source's video/provider and subtitle-specific headers.

## Third-party sources

See [third-party notices](THIRD-PARTY-NOTICES.md). The patched Torrentserver source is retained under `third-party/torrentserver/`; its required runtime AAR is in `app/libs/`.
