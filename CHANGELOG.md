# Release history

These notes cover published releases and local builds. Published versions are available from [GitHub Releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases). Version 1.0.0.16 below is a local build and has not been published.

## [Unreleased]

- Android keeps saved and Continue Watching artwork scoped to the matching profile, provider, title, and episode. Missing episode stills fall back to available title artwork, and playback progress no longer replaces the provider's declared poster URL.
- Android TV Home rails preserve the focused card as provider results append, load another page when right is pressed at the rail edge even if the row cannot scroll, and keep left/right navigation inside the rail across left-to-right and right-to-left layouts.
- Android provider playback, subtitle handling, metadata requests, and SAF download-folder access now use bounded, profile-aware and Android 23-compatible paths.

## 1.0.0.16 — Local build (2026-12-03)

- Android no longer remembers provider source choices. A chosen source applies only to the current playback or download; future title and episode source lists follow provider quality and callback order.
- Android keeps saved posters and title details when provider responses are incomplete, and uses available title or episode artwork more consistently in My List and Continue Watching.
- Windows provider link lookup now honors each plugin's timeout setting within the supported 5-second to 8-minute range. A malformed or oversized link callback no longer stops later callbacks; oversized optional metadata is omitted while stream URLs, headers, playlist data, and DRM fields are preserved.
- Android title and episode pages show provider links as callbacks arrive, apply provider-specific timeouts to link lookup and season downloads, and retain unconfirmed discoveries as unavailable if lookup ends early.
- Android marks DRM-protected provider links unavailable with a clear explanation instead of treating them as ordinary streams.
- Local release packaging can run offline without test tasks and compile the Windows JNI bridge with installed Visual Studio C++ Build Tools when the pinned compiler is absent.

## [1.0.0.15](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.15)

- Playback choices are easier to scan: provider links, video and audio tracks, and subtitles have separate menus with concise labels.
- Android TV adds a season and episode drawer in the player, with remote navigation and episode artwork. Search, saved-title browsing, and playback controls are clearer across Android phone and TV.
- Windows adds keyboard navigation and visible focus across the main screens and poster cards.

## [1.0.0.14](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.14)

- Android TV Home provider shelves now use consistent widths for their six visible posters.

## [1.0.0.13](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.13)

- Android Home cards and title pages make better use of provider logos, artwork, ratings, and available title details.
- Windows Home loads and keeps provider artwork more reliably, with a blurred poster fallback when no background image is available.

## [1.0.0.12](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.12)

- Android Home loads more provider-shelf content as you scroll and uses provider background artwork on featured cards when available.

## [1.0.0.11](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.11)

- Android Home loads nearby shelf artwork ahead of time. Choosing **View all** opens a title's details directly.

## [1.0.0.10](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.10)

- Android episode menus show artwork and a synopsis, and playback handles provider links, request details, and subtitles more reliably.
- Windows playback progress and seeking stay up to date more reliably.

## [1.0.0.06](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.06)

- Android TV improves remote focus and scrolling in Explore and Catalog, with easier watchlist navigation and clearer portrait and landscape artwork.
- Windows handles canceled downloads more cleanly and improves support for supported video links.

## [1.0.0.05](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.05)

- Android TV adds Orbit resume items and provider discovery to its launcher, and profiles keep their resume state when their names or avatars change.
- Windows Explore loads provider catalogs as they arrive and improves title matching and playback preparation.

## [1.0.0.04](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.04)

- Android Explore and Catalog bring resume items forward, add status-based watchlists, and show provider details sooner while optional details continue loading.
- Windows Explore shows provider catalogs progressively and improves title matching.

## [1.0.0.03](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.03)

- Android TV Explore adds provider selection, resume progress, discovery shelves, and a local-video option in Downloads.

## [1.0.0.02](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.02)

- Android provides clearer library errors, retry for catalog requests, and clearer subtitle-search results.
- Windows adds playback progress and pause, resume, and seek controls when using the VLC process started by Orbit.

## [1.0.0.01](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.01)

- Search separates **Titles** and **People** on Android and Windows.
- Orbit checks for published app updates and opens the release page when a desktop update is available.

## [1.0.0.00](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.00)

- First public release of Auras Orbit for Windows and Android.
