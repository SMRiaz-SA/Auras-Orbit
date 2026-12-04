# Android release history

These notes cover published Android releases and local builds. Published versions are available from [GitHub Releases](https://github.com/SMRiaz-SA/Auras-Orbit/releases). Version 1.0.0.16 below is a local build and has not been published.

## [Unreleased]

- My List preserves saved posters when a provider refresh omits artwork. Playback progress keeps the provider's poster URL separate from retained resume artwork, with artwork updates matched to the profile, provider, title, and episode.
- Continue Watching fills a missing episode image from available episode artwork, then uses safe series background or poster artwork. Late artwork updates cannot replace a newer episode or cross provider/profile boundaries.
- Android TV Home rails preserve focus while provider results append, load more titles when right is pressed at the rail edge even if the row cannot scroll, and keep left/right remote navigation predictable in both left-to-right and right-to-left layouts.
- Provider episode playback carries validated series artwork as a fallback, keeps links arriving through callbacks available, and presents subtitle rows with readable labels while retaining the provider subtitle ID.
- SAF folder validation and dynamic receiver registration use AndroidX compatibility APIs; WebView service-worker cleanup and updater response-size handling remain compatible with the supported Android versions.
- Android dependencies and platform API usage were updated while retaining API 23 support. Lint reports no new issues; the baseline filters 13 dependency advisories that require newer Android APIs or are not published.

## 1.0.0.16 — Local build (2026-12-03)

- Android no longer remembers provider source choices. A chosen source applies only to the current playback or download; future title and episode source lists follow provider quality and callback order.
- My List preserves an existing poster and title details when provider refresh results are partial; quick-save can fall back to title details or already-linked catalog artwork.
- Continue Watching can fill a missing episode image from available episode artwork and keeps that image attached to the episode whose progress is current.
- Provider sources appear as link callbacks arrive on title and episode pages. Details and season downloads use the provider's bounded link-resolution timeout, and partial results remain visible but unavailable if resolution ends early.
- DRM-protected provider links remain visible with a clear unavailable explanation; Orbit Android does not offer them as ordinary playable streams.
- TV AVD acceptance verified Star Trek: Strange New Worlds saved with its poster in Watching, S01E04 playback start, and its episode still in Continue Watching.

## [1.0.0.15](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.15)

- Playback options now separate provider links (**Sources**), video and audio choices (**Tracks**), and subtitles (**Subtitles/CC**), with shorter, clearer labels.
- Android TV adds a season and episode drawer in the player, with remote navigation and episode artwork. Playback controls make speed, screen fit, and subtitle delay easier to reach.
- Search results are grouped by provider, search submissions close the on-screen keyboard, and saved-title screens show clearer progress and actions.

## [1.0.0.14](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.14)

- Android TV Home provider shelves now use consistent widths for their six visible posters.

## [1.0.0.13](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.13)

- Home cards and title pages use provider logos when available, with title text as a fallback. Home cards show available type, year, rating, and featured-title details more clearly.
- Home list categories and captions are easier to scan on phones and TV.

## [1.0.0.12](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.12)

- Home shelves load more titles as you scroll, and featured cards use provider background artwork when available.

## [1.0.0.11](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.11)

- Home loads nearby shelf artwork ahead of time. Choosing **View all** opens a title's details directly.

## [1.0.0.10](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.10)

- Episode menus show artwork and a synopsis. Playback handles provider links, subtitles, and media details more reliably.
- The launcher and splash logos fit device icon shapes more cleanly.

## [1.0.0.06](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.06)

- Android TV improves remote focus and scrolling in Explore and Catalog, makes watchlists easier to navigate, and keeps portrait posters in their proper shape.
- TV detail pages retry while providers load, and slow provider links no longer hold up other results.

## [1.0.0.05](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.05)

- Android TV adds Orbit resume items and a provider discovery row to the device launcher.
- Android Explore puts the latest resume item first and adds status-based watchlists to Catalog.

## [1.0.0.04](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.04)

- Explore puts the latest resume item first. Catalog adds six status-based watchlists while keeping provider browsing available.
- Provider details and episodes appear sooner while optional details continue loading.

## [1.0.0.03](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.03)

- Android TV Explore adds provider selection, searchable provider lists, resume progress, and discovery shelves. Downloads adds a remote-accessible action to open a local video.

## [1.0.0.02](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.02)

- Library errors give clearer guidance, catalog requests can be retried, and subtitle searches show useful empty or error results.

## [1.0.0.01](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.01)

- Search separates **Titles** and **People** so results are easier to browse.
- Orbit checks for published Android updates when it starts.

## [1.0.0.00](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.00)

- First public release of Auras Orbit for Android.
