# Auras Orbit

### Your extensions. Your watchlist. Your screen.

Still A Work In Progress.

Auras Orbit brings the providers you choose into a personal discovery and watch library on Windows desktop, Android phones, and Android TV. Browse add-on catalogs, find something to watch, play videos, and return to your own progress later. Build a home screen that feels personal, switch between local profiles, and keep bookmarks and watch history close at hand.

Auras Orbit is an independent client. It does not host media or curate provider catalogs. You choose which extensions and add-ons to use, and their catalogs, links, and availability determine what you can find.

**Latest public desktop and Android release:** **1.0.0.14** (2026-11-29; Android version code `100000014`)<br>
**Release tag:** [`v1.0.0.14`](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.14)<br>
**Release scope:** The only functional fix is for Android TV Home provider rails: six visible posters now use a consistent width. Phone and desktop functionality are unchanged.<br>
**Published downloads:** Windows installer, portable ZIP, and Android APKs (`1.0.0.14.apk` and `Auras-Orbit.apk`). Artifact sizes and SHA-256 values are in the [2026-11-29 published release report](PROJECT_STATUS_REPORT_2026-11-29.md).<br>
**Current unreleased candidate:** Coordinated desktop and Android version **1.0.0.15** (Android version code 100000015). Its source may be pushed to `main`; no release tag or public release assets have been published. The candidate keeps provider links under **Sources**, video/audio choices under **Tracks**, and subtitles under **Subtitles/CC**; current build checks and artifact status are recorded in the [2026-12-03 project status report](PROJECT_STATUS_REPORT_2026-12-03.md).<br>
**Latest public release highlights:** Android TV Home provider rails use a shared card width based on the laid-out viewport, including Home rails without pagination state. Phone Home, Search, and desktop behavior were unchanged in `.14`.<br>
**Platform:** Windows 10 or 11, 64-bit; Android phones and TVs<br>
**Public downloads:** [GitHub Releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases)<br>
**Legacy Android updater reference:** **1.0.0.06**<br>
**Changelog:** [Release history](CHANGELOG.md)<br>
**Deferred:** Jellyfin, casting and Zoom remain deferred.<br>

## Navigate this guide

[Why Orbit](#why-orbit) · [Visual tour](#visual-tour) · [Quick start](#quick-start) · [Make it yours](#make-it-yours) · [Extension settings](#extension-settings) · [Browse and discover](#browse-and-discover) · [Playback and torrents](#playback-and-torrents) · [Profiles and privacy](#profiles-and-privacy) · [Build from source](#build-from-source)

## Why Orbit

Auras Orbit gives your chosen extensions a desktop home, with the discovery, playback, and library tools gathered in one app.

- **Bring your own providers.** Add repositories, review the extensions they offer, and install the ones you want. Browse and search through the providers enabled in your profile.
- **Keep search results clear.** Search in separate **Titles** and **People** scopes; title results and people matches stay in their own views on Android and Windows.
- **Use Orbit on your TV.** Android TV brings provider feeds, source selection, watch progress, and title browsing to the big screen with remote navigation. Landscape artwork is presented in a wide frame, while portrait posters retain their portrait shape. The current Android app does not publish Watch Next or Popular Content rows to the TV launcher; launcher integration remains a separate follow-up.
- **Pick up where you left off.** Keep playback progress and watch history in your local profile. Save titles to your library so they are easy to find again.
- **Make Home useful to you.** Return to in-progress titles, browse discovery shelves, and use a spotlight carousel when your enabled sources provide featured or trending items.
- **Explore from one dashboard.** Open add-on catalogs, genres, providers, or Torrent Search from the Explore screen.
- **Watch on your desktop.** Use Orbit's built-in MPV player or choose VLC as an external player. Tune the app's appearance and playback settings to suit your setup.
- **Keep your profiles on your PC.** Profiles, bookmarks, settings, and history are stored locally. There is no separate Auras watch-tracking account.

What appears in Orbit depends on the extensions and add-ons you choose. Providers may require their own setup, and their catalogs and availability can change.

## Visual tour

![Auras Orbit Home with its extension onboarding card and discovery layout](assets/auras-orbit-home.jpg)

![Auras Orbit profile selector with the active profile and profile management options](assets/auras-orbit-profile-picker.jpg)

![Auras Orbit Explore dashboard with Catalogs, Torrent Search, Genres, and Providers](assets/auras-orbit-explore.jpg)

### Android phone

These screens are from a clean installation with no repositories or providers installed.

<p align="center">
  <img src="assets/auras-orbit-phone-home-clean.png" width="260" alt="Auras Orbit Android home screen on a clean installation" />
  <img src="assets/auras-orbit-phone-extensions-empty.png" width="260" alt="Auras Orbit Android extensions screen with no repositories or providers installed" />
</p>

## Quick start

Download the portable ZIP or Windows installer from the [GitHub Releases page](https://github.com/SMRiaz-SA/Auras-Orbit/releases) when a build is published. The **main** branch contains source code, not a ready-to-run application package.

1. Extract the portable ZIP to a folder you control.
2. Keep **Auras-Orbit.exe**, the **app** folder, and the **runtime** folder together.
3. Start **Auras-Orbit.exe** and choose or create a local profile.
4. Open **Extensions**, add a repository you trust, and install the providers you want to use.
5. Visit **Home** to browse your enabled sources, or open **Explore** for catalogs, genres, providers, and Torrent Search.
6. Save titles to your **Library** and return to your history or in-progress shows when you're ready.

The portable folder contains the application runtime and legal notices. Your profiles, settings, extension files, credentials, watch history, and bookmarks are created in the app's data location at runtime; they are not included in the public source or portable deliverables. Standard Windows installs use **%APPDATA%\AurasOrbit**. Portable copies store data in **AurasOrbitData** beside the app.

## Make it yours

Orbit includes controls for shaping both the look of the app and the way its main screens work.

- Choose a theme, background palette, accent color, or local wallpaper.
- Set a custom font and adjust the app's overall UI scale.
- Choose a Home spotlight style and decide whether Continue Watching appears at the top of the feed.
- Reorder navigation buttons, hide optional tabs, and move the navigation dock to a side that suits your display.
- Manage separate profiles with their own library activity and watch progress.

Appearance options are under **Settings → Appearance**. Create and manage profiles from the profile selector. The built-in **Help & Manual** explains the app's screens and setup.

### Extension settings

Orbit renders declared AndroidX preferences as desktop controls for supported setting types, including switches, text, lists, multi-select lists, and seek bars. Changes are staged until you choose **Apply**. The extension reloads after its settings are saved.

Some extensions provide custom Android screens instead of standard preferences. Orbit supports those only when a desktop adapter is available. If a screen has no adapter, Orbit reports that it is unsupported instead of guessing settings from internal plugin data.

## Browse and discover

The **Explore** dashboard brings together four destinations:

- **Catalogs** displays shelves from enabled Stremio add-ons. Orbit reads the search and filter fields each catalog declares and sends supported requests to that add-on.
- **Genres** and **Providers** help you browse the categories and sources exposed by enabled extensions and add-ons.
- **Torrent Search** searches the Magnetz service for title matches and hands playable magnet results to Orbit's torrent playback path.

Catalog results can be checked against enabled Stremio stream add-ons using the media ID supplied by the catalog. For series, Orbit looks for episode IDs from metadata add-ons and asks you to choose an episode when available; it does not guess an episode ID when one is missing. Results depend on what the selected add-ons support, including their declared resource, type, and ID-prefix formats. Some add-ons require a configured manifest URL; Orbit does not host their setup pages.

## Playback and torrents

Orbit includes its MPV native library in the portable package. You can use MPV inside Orbit or select VLC as an external player when VLC is installed. VLC is optional and must be installed separately; Orbit detects a standard VLC installation or a VLC executable on PATH and launches it in its own window. Orbit connects to the VLC process it launches through a private loopback control session, enabling pause, resume, and seeking from Orbit and reporting playback position and duration for watch-progress tracking. Some links that need additional request headers are routed to MPV for compatibility. MPV settings include audio adjustments such as equalization, volume normalization, and audio delay.

Windows must provide the Microsoft Edge **WebView2 Evergreen Runtime** for Orbit's embedded player interface. WebView2 is an app component, not the Edge browser, and it does not change your default browser.

If Orbit reports that WebView2 is missing, install the [Evergreen Bootstrapper](https://developer.microsoft.com/microsoft-edge/webview2/#download-section) while online, or the x64 Evergreen Standalone Installer on an offline PC. Return to Orbit and choose **Check again after installing**; restart Orbit if the player still cannot start.

### Optional torrent streaming

Magnet links from compatible providers and Explore's Torrent Search can be streamed through Orbit's TorrServer engine. Turn on **Settings → Network → Enable P2P Torrent Streaming** to use it; the feature is off by default. If TorrServer is not installed, Orbit downloads it the first time you play a torrent.

Torrent playback connects to other peers in a swarm, so your public IP address is visible to those peers. Only play content you are authorized to access.

## Profiles and privacy

Auras Orbit stores profiles, playback progress, watch history, bookmarks, settings, extension data, and subtitle-service credentials in local application data. Each profile keeps its own library activity on the device. External watch-tracking accounts and playback syncing are not supported.

From **Library → Library file**, export the active profile's saved titles and episode progress as an `.orbitlib` file, or import one into a profile. Imports add missing titles and keep the newer episode progress; matching saved titles are left unchanged and no library entries are deleted. Library files contain title and provider URLs, statuses, and playback progress. They do not contain credentials, extension data, settings, downloads, or screenshots. Store exported files privately.

Catalog browsing and stream lookup send search text or media IDs to the extensions and Stremio add-ons selected for those requests. Torrent Search sends the title query to the Magnetz search API. Avoid copying app-data folders into bug reports or source archives: they can contain profile databases, account identities, watchlist titles, credentials, and tokens. Orbit's portable packaging checks intentionally exclude this private app data.

## Build from source

Source builds require Git, JDK 21, PowerShell 7, and an internet connection to retrieve the hash-pinned native build tools and MPV development package. The full pinned CloudStream-compatible source is included in **android-reference/** with its upstream license. The MPV runtime binary is downloaded and verified for packaging; it is not stored in Git. Building the Windows installer also requires Inno Setup 6.

For a local portable build to test, run:

~~~powershell
.\gradlew.bat :desktop-app:createDistributable
~~~

The app folder is written to **desktop-app/build/compose/binaries/main/app/Auras-Orbit/**. Keep **Auras-Orbit.exe**, **app/**, **runtime/**, and **legal/** together. Add an empty **portable.txt** beside the executable to keep test data in **AurasOrbitData/** beside the app. This local test build does not create an archive.

For release packaging, the helper script below runs formatting checks, compilation, tests, native tests, and distribution verification. It creates versioned deliverables under **desktop-app/build/outputs/**.

~~~powershell
git clone https://github.com/SMRiaz-SA/Auras-Orbit.git
cd Auras-Orbit
pwsh -File .\.github\scripts\build-local-deliverables.ps1 -SkipPublishedReleaseCheck
~~~

The full local packaging helper builds and verifies the portable app, Windows installer, Android release APK, and a source ZIP containing the public source tree. It also runs formatting, compilation, JVM and native tests. `-SkipPublishedReleaseCheck` skips only the public-release API comparison; local version parity, version bounds, signing, packaging, and artifact checks remain enabled. The switch is rejected in GitHub Actions. To refresh only the source ZIP without a GitHub check, signing setup, builds, or tests, run `powershell -NoProfile -File .github/scripts/build-local-deliverables.ps1 -SourceArchiveOnly -ForceArchives`. The current Android application is in **android/**; **android-reference/** is retained as the legacy compatibility source and updater reference.

GitHub Actions CI runs on pushes to **main**, pull requests, and manual dispatches using GitHub-hosted Windows x64 runners. It checks formatting, runs JVM and native tests, builds and verifies a test portable app, and uploads test reports. The separate release workflow runs for version tags beginning with **v** and attaches the Android APK.

The portable application tree includes the WebView2 SDK and required license and provenance notices under **legal/**. The Gradle wrapper pins its version and distribution checksum. Local Maven repositories are disabled unless explicitly enabled with **-PuseMavenLocal=true**. Set **APP_VERSION** in the repository's **gradle.properties** for the Windows application and installer. The Android release version is set separately with **ORBIT_RELEASE_VERSION_NAME** in **android/gradle.properties**; the two values must match, and each must remain above the legacy Android version. Standard invocations also compare with published stable versions; the local-only switch skips that network comparison.

### Android build foundation

The current Android app has a separate Gradle root in **android/** and retains application ID **com.auras.orbit** for the legacy updater's in-place update path. **android-reference/** supplies the legacy package, signing, version, and updater compatibility reference; its library module remains mapped into the desktop build. The Android release variant reads **ORBIT_RELEASE_VERSION_NAME** and uses the established release signer; there is no local test-key fallback. Local builds load the ignored `android-reference/app/build/test-signing/local-signing.properties` automatically, while CI uses protected environment secrets. Release verification checks the APK package/version/code, signer fingerprint, native library and APK alignment, and publishes a numeric **<version>.apk** asset that the old updater recognizes alongside **Auras-Orbit.apk**.

Build and verify local deliverables from the repository root. The Android build reads the existing local signing properties automatically; environment variables can still override them when needed:

~~~powershell
pwsh -File .\.github\scripts\build-local-deliverables.ps1 -SkipPublishedReleaseCheck
~~~

The helper checks local desktop/Android version parity, builds **:app:assembleRelease** from **android/**, and verifies the APK's embedded package/version, established legacy signer, native libraries, and ZIP alignment. With the default options it also checks published stable releases; `-SkipPublishedReleaseCheck` omits that read-only API request. It writes both the numeric updater asset and generic Android APK under **desktop-app/build/outputs/**. The command builds locally and does not publish a release.

## Acknowledgements

Auras Orbit builds on source code and extension APIs from the [CloudStream project](https://github.com/recloudstream/cloudstream), adapted for Windows desktop compatibility. Thank you to the CloudStream maintainers and contributors, and to the teams behind [Kotlin](https://kotlinlang.org/), [Compose Multiplatform](https://www.jetbrains.com/compose-multiplatform/), [MPV](https://mpv.io/), and the many libraries Orbit depends on.

For full attribution and license details, see [NOTICE.md](NOTICE.md) and [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

## License and support

Auras Orbit is distributed under the [GNU GPL v3](LICENSE). See [NOTICE.md](NOTICE.md) and [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for attribution and dependency notices. The project is independent and is not affiliated with the Android CloudStream project.

For bugs and feature requests, use the project's [GitHub issue tracker](https://github.com/SMRiaz-SA/Auras-Orbit/issues). Users are responsible for the extensions and media sources they choose to use.
