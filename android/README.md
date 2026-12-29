# Auras Orbit for Android

**Current source version:** 1.0.0.37. Android currently requires API 26; API 23 restoration is not qualified.

Version 1.0.0.37 updates provider-source matching to use verified title identity across provider metadata differences. Published APKs are available from the GitHub release page.

Auras Orbit for Android brings your selected extensions to phones and Android TV. Browse provider shelves and catalogs, search for titles and people, play streams, and keep your own library and progress on the device.

**Latest GitHub release:** [Android APK downloads](https://github.com/SMRiaz-SA/Auras-Orbit/releases/latest)<br>
**Downloads:** [Android release assets](https://github.com/SMRiaz-SA/Auras-Orbit/releases/latest)

## Install and get started

1. Download an Android APK from [GitHub Releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases/latest) to your phone or TV and install it. Android may ask you to allow installs from the app used to open the APK.
2. Open Orbit and choose or create a local profile.
3. Open **Extensions**, add a repository you trust, and install the providers you want to use.
4. Browse **Home**, search, or use **Explore** for catalogs, genres, and providers.
5. Save titles to your **Library** to find them again and keep playback progress in your profile.

Providers and add-ons control which titles, streams, and details are available. Some require their own settings or accounts. Orbit does not host media or verify a provider's catalogs and links.

## Playback

Choose a provider link under **Sources**, then select available video and audio tracks under **Tracks**. Subtitle options are under **Subtitles/CC**. Your available choices depend on the selected provider and stream. Orbit's Android player includes playback speed, screen-fit, and subtitle-delay controls; phones and TVs present controls suited to touch or remote use.

Optional peer-to-peer torrent streaming is off by default. When enabled, other peers in the swarm can see your public IP address. Only access content you are authorized to watch.

### Playback controls

Phone playback has an icon-first toolbar with source counts, speed and subtitle timing. The player centers the transport controls, aligns elapsed and total time with the seek bar, and shows a time label and thumbnail while scrubbing.

On TV, Play/Pause and the timeline share one remote focus stop. Left and Right seek in 10-second steps, and Center toggles playback. Seeking preserves the current playback state. Up from Sources returns directly to Play/Pause.

### Release signing

Android requires a compatible signing certificate to install an update over an existing copy. Verify that an update is compatible with the installed copy before upgrading. Never share signing keys or passwords.

## Profiles and privacy

Profiles, saved titles, playback progress, history, settings, and extension data are stored in local app data. Orbit has no Auras watch-tracking account or cross-device sync. Catalog browsing and stream lookup send the necessary search text or title IDs to the extensions and add-ons you select.

Use HTTPS for Jellyfin and repository connections whenever possible. Plain HTTP can expose or alter traffic in transit. Install extensions only from sources you trust because they can use the app’s permissions. Extension archive checks and provider identity validation are not an OS-enforced untrusted-code sandbox.

The `.orbitlib` library export contains saved titles, provider URLs, statuses, and playback progress. Keep exported files private. The export does not contain account credentials or extension settings.

## Links

- [Android releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases/latest)
- [Release history](CHANGELOG.md)
- [Main Orbit guide](../README.md)
- [Report a problem or request a feature](https://github.com/SMRiaz-SA/Auras-Orbit/issues)
- [License](../LICENSE) · [Third-party notices](../THIRD-PARTY-NOTICES.md)
