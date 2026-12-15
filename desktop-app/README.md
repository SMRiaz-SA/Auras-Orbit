# Auras Orbit for Windows

Auras Orbit for Windows brings your chosen extensions into a desktop app for discovering titles, playing streams, and keeping a local library and watch progress.

**Latest stable release:** [Windows downloads, version 1.0.0.20](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20)<br>
**Supported system:** Windows 10 or 11, 64-bit<br>
**Downloads:** [Windows installer and portable ZIP](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20)

**Local version 1.0.0.22:** The Windows player timeline stays in sync with playback and dragging. The local installer passed installation, upgrade, launch and uninstall checks. The installer is unsigned, and signing is non-blocking for this local release. Published downloads remain at 1.0.0.20.

## Install and get started

1. Download the Windows installer or portable ZIP from [GitHub Releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20).
2. Run the installer, or extract the portable ZIP and keep its folders together. Start **Auras-Orbit**.
3. Choose or create a local profile.
4. Open **Extensions**, add a repository you trust, and install the providers you want to use.
5. Browse Home, Search, or Explore, then save titles to your Library to find them again.

## Playback and extensions

Orbit includes the MPV player. You can also select VLC as an external player if VLC is installed separately. Windows' embedded player interface requires Microsoft's [WebView2 Evergreen Runtime](https://developer.microsoft.com/microsoft-edge/webview2/); install it if Orbit asks, then restart the app.

Orbit supports many extensions made for CloudStream, but some Android-only features or custom extension settings may not be available on Windows. Available catalogs and streams depend on the extensions you choose.

## Profiles and privacy

Profiles, settings, bookmarks, history, extension data, and playback progress stay in local app data. Standard installs store data under `%APPDATA%\AurasOrbit`; portable copies use an `AurasOrbitData` folder beside the app. Orbit has no Auras watch-tracking account or cross-device sync.

Windows diagnostic logs are stored with app data and can include search terms or title names. Review them before sharing a support report.

Orbit does not host or verify provider catalogs, links, or availability. Provider search and stream requests go to the selected extensions and add-ons. Windows Torrent Search sends the title query to the Magnetz service. Optional peer-to-peer torrent streaming is off by default; when enabled, other peers in the swarm can see your public IP address. Install only repositories you trust, and only access content you are authorized to watch.

## Links

- [Download Orbit for Windows](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20)
- [Main Orbit guide](../README.md) · [Release history](../CHANGELOG.md)
- [Android guide](../android/README.md)
- [Report a problem or request a feature](https://github.com/SMRiaz-SA/Auras-Orbit/issues)
- [License](../LICENSE) · [Third-party notices](../THIRD-PARTY-NOTICES.md)
