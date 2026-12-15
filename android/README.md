# Auras Orbit for Android

Auras Orbit for Android brings your selected extensions to phones and Android TV. Browse provider shelves and catalogs, search for titles and people, play streams, and keep your own library and progress on the device.

**Latest stable release:** [Android APKs, version 1.0.0.20](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20)<br>
**Downloads:** [Android APKs, version 1.0.0.20](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20)

## Install and get started

1. Download an Android APK from the [1.0.0.20 release](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20) to your phone or TV and install it. Android may ask you to allow installs from the app used to open the APK.
2. Open Orbit and choose or create a local profile.
3. Open **Extensions**, add a repository you trust, and install the providers you want to use.
4. Browse **Home**, search, or use **Explore** for catalogs, genres, and providers.
5. Save titles to your **Library** to find them again and keep playback progress in your profile.

Providers and add-ons control which titles, streams, and details are available. Some require their own settings or accounts. Orbit does not host media or verify a provider's catalogs and links.

## Playback

Choose a provider link under **Sources**, then select available video and audio tracks under **Tracks**. Subtitle options are under **Subtitles/CC**. Your available choices depend on the selected provider and stream. Orbit's Android player includes playback speed, screen-fit, and subtitle-delay controls; phones and TVs present controls suited to touch or remote use.

Optional peer-to-peer torrent streaming is off by default. When enabled, other peers in the swarm can see your public IP address. Only access content you are authorized to watch.

### Local version 1.0.0.22

The locally closed 1.0.0.22 build uses an icon-first phone toolbar with source counts, speed and subtitle timing. It keeps the toolbar on one row where space permits. The player centers the transport controls, aligns elapsed and total time with the seek bar, and shows a time label and thumbnail while scrubbing. Published downloads remain at 1.0.0.20.

The local build requires Android 8.0 (API 26) or later and targets API 36. An isolated target-37 test build exposes a local-network consent action under Connections. Android 17 grant and denial behavior remains unverified. Installed extensions share the app's local-network permission, so grant it only when you trust your extensions.

The local build uses Jackson 2.21.10 (annotations 2.21) and Guava 33.8.0-android. Its resolved Android dependencies matched the earlier 248-coordinate scan, which reported zero known OSV matches at the time. No fresh online advisory lookup was performed.

TV local-plugin import uses the application-document chooser and verifies read grants. Selection and cancellation passed in the recorded checks. Phone playback was accepted by the user after confirming torrent playback.

### Release signing

Android release builds require a signer through the AURAS_RELEASE_* environment variables or an ignored local signing properties file. The local 1.0.0.22 APK uses a test certificate compatible with the locally preserved 1.0.0.20 APK. Production signing identity remains unconfirmed and was accepted as non-blocking for local closure. Android updates still require a compatible signing identity. Never share signing keys or passwords.

## Profiles and privacy

Profiles, saved titles, playback progress, history, settings, and extension data are stored in local app data. Orbit has no Auras watch-tracking account or cross-device sync. Catalog browsing and stream lookup send the necessary search text or title IDs to the extensions and add-ons you select.

Use HTTPS for Jellyfin and repository connections whenever possible. Plain HTTP can expose or alter traffic in transit. Install extensions only from sources you trust because they can use the app’s permissions.

The `.orbitlib` library export contains saved titles, provider URLs, statuses, and playback progress. Keep exported files private. The export does not contain account credentials or extension settings.

## Links

- [Download Android](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20)
- [Release history](CHANGELOG.md)
- [Main Orbit guide](../README.md)
- [Report a problem or request a feature](https://github.com/SMRiaz-SA/Auras-Orbit/issues)
- [License](../LICENSE) · [Third-party notices](../THIRD-PARTY-NOTICES.md)
