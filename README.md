# Auras Orbit

**Release version:** 1.0.0.32. Android baseline currently requires API 26 due to maintained dependencies; API 23 restoration is not yet qualified.

The local 1.0.0.33 candidate is blocked from publication. A clean Windows portable install of AurasRepo failed because trusted AppContainer provisioning is missing.

### Your extensions. Your watchlist. Your screen.

Auras Orbit brings the extensions you choose into one place to discover titles, play streams, and keep your own library and watch progress. It is an independent client: Orbit does not host media or curate provider catalogs, and what you can browse depends on the extensions and add-ons you install.

**Release:** [Version 1.0.0.32 on GitHub Releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.32)<br>
**Platforms:** Windows 10 or 11 (64-bit), Android phones, and Android TV<br>
**Downloads:** [Windows and Android downloads for 1.0.0.32](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.32)

Version 1.0.0.32 requires Android 8.0 (API 26) or later.

## What you can do

- Browse Home shelves, extension catalogs, genres, and providers; search for titles or people.
- Save titles to your library and keep local profiles, bookmarks, history, and playback progress.
- Choose a provider stream, video or audio track, and subtitle from separate playback menus.
- Use a remote on Android TV or a keyboard and mouse on Windows.
- On Windows, watch with Orbit's built-in MPV player or choose VLC as an optional external player.

What is available depends on your selected providers. Some extensions require their own setup or may not support every Orbit feature.

## Screenshots

![Auras Orbit Home with its extension onboarding card and discovery layout](assets/auras-orbit-home.jpg)

![Auras Orbit profile selector with the active profile and profile management options](assets/auras-orbit-profile-picker.jpg)

![Auras Orbit for Windows Explore dashboard with Catalogs, Torrent Search, Genres, and Providers](assets/auras-orbit-explore.jpg)

### Android phone

These screens show a clean installation with no repositories or providers installed.

<p align="center">
  <img src="assets/auras-orbit-phone-home-clean.png" width="260" alt="Auras Orbit Android home screen on a clean installation" />
  <img src="assets/auras-orbit-phone-extensions-empty.png" width="260" alt="Auras Orbit Android extensions screen with no repositories or providers installed" />
</p>

## Get started

### Windows

The Windows release includes an installer and a portable ZIP. The installer is unsigned, so Windows may show a publisher warning.

1. Download the Windows installer or portable ZIP from [GitHub Releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.32).
2. Install Orbit, or extract the portable ZIP while keeping its folders together, then start **Auras-Orbit**.
3. Choose or create a local profile.
4. Open **Extensions**, add a repository you trust, and install the providers you want to use.
5. Browse **Home** or **Explore**, then save titles to your **Library** to find them again.

The embedded player interface requires Microsoft's [WebView2 Evergreen Runtime](https://developer.microsoft.com/microsoft-edge/webview2/). If Orbit reports that it is missing, install the runtime and restart Orbit.

### Android phone or TV

1. Download the Android APK from [GitHub Releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.32) and install it on your device.
2. Open Orbit and choose or create a local profile.
3. In **Extensions**, add a repository you trust and install providers.
4. Browse Home, Search, or Explore. Android TV supports remote navigation.

More Android setup and playback details are in the [Android guide](android/README.md). Windows-specific details are in the [Windows guide](desktop-app/README.md).

## Providers and privacy

Install only repositories and extensions you trust. Orbit does not host or verify their catalogs, links, or availability. Windows defaults to isolated workers requiring administrator provisioning. If you explicitly select compatibility mode, extensions can exercise the current user's filesystem and network authority. Android extensions can exercise the app's permissions. Archive validation does not establish that code is trustworthy. Providers and add-ons may receive the search text or title IDs needed to answer your requests; their own privacy practices apply.

Orbit keeps profiles, settings, bookmarks, history, and playback progress in local app data. There is no Auras watch-tracking account or cross-device sync. Exported `.orbitlib` files contain saved titles, provider URLs, statuses, and progress; keep them private.

Windows diagnostic logs are stored with app data and can include search terms or title names. Review them before sharing a support report.

Catalog requests go to the selected extensions or add-ons. Windows' Explore screen includes Torrent Search, which sends title queries to the Magnetz service; Android search uses the extensions and add-ons you select. Optional peer-to-peer torrent streaming is off by default; when enabled, other peers in the swarm can see your public IP address. Only access content you are authorized to watch.

## Useful links

- [Download Orbit](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.32)
- [Release history](CHANGELOG.md)
- [Android guide](android/README.md) · [Windows guide](desktop-app/README.md)
- [Report a problem or request a feature](https://github.com/SMRiaz-SA/Auras-Orbit/issues)
- [License](LICENSE) · [Attribution and third-party notices](NOTICE.md)

Auras Orbit is distributed under the [GNU GPL v3](LICENSE). It is independent and is not affiliated with the Android CloudStream project. Orbit builds on CloudStream source code and extension APIs; see [NOTICE.md](NOTICE.md) and [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for attribution.
