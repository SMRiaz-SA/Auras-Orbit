# Release history

The **Unreleased** section records changes being prepared for the next release. Versioned sections contain release notes; their headings link to GitHub Releases after publication.

## [Unreleased]

## [1.0.0.30](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.30) — 2026-12-16

- Android adds isolated signed-release performance qualification tooling for seeded catalogues and metadata endurance.

- Android retains TV Home preview channels and retries channel logo writes when the launcher provider is temporarily unavailable.

- Android updates the bundled torrent engine runtime and dependencies to address security advisories.

- Close additional TV Home source-level lifecycle gaps: restore artwork mapping after process death, opt-in boot reconciliation, active-profile validation, and native player handoff.

- Harden TV Home artwork retries, retain existing art while replacements render, clear stale featured cards and bound launcher state.

- Refine native TV Home card safe margins, logo scaling, adaptive contrast and portrait fallback composition.

- Android TV Home uses 16:9 cinematic artwork, title logos or readable title text, and uncropped poster fallbacks.

- Android TV adds opt-in native Continue Watching and one optional featured Orbit launcher row, with playback shortcuts.

- Android adds a controlled featured-artwork HTTP failure regression and reconciles phone/TV layout test fixtures and activity cleanup.

- Disposable metadata pauses cache writes under pinned-reader WAL pressure, resuming after a passive checkpoint; durable corrections remain separate.

- Android reserves serialized metadata worker capacity for personal corrections and foreground reads, and bounds speculative work.
- Featured catalog artwork falls back to provider backdrops on fetch/decode failure; repeated renders do not retry the same failed catalog image.
- CS3 preserves ambiguous session selectors until provider-specific credential semantics are verified; regression tests protect existing IDs.

- Android bounds retained card metadata and rechecks expired reads, preserves explicit clears across legacy correction migration, and honors TMDB Retry-After dates and longer cooldowns.
- Android Home featured artwork follows verified catalog metadata and falls back to provider artwork without sharing provider credentials.

## [1.0.0.23] — 2026-12-15

- Android preserves personal metadata corrections when provider links rotate, restores eligible IMDb enrichment, and avoids permanently exhausting TMDB requests.
- Android refreshes corrected metadata on cards and in Details, keeps incompatible catalog types from appearing, and handles ambiguous actor matches more safely.

## [1.0.0.22](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.22) — 2026-12-15

- The Windows player timeline keeps its position in sync with playback and dragging.
- Windows portable packages verify the bundled security library across dependency updates.
- Windows reports version 1.0.0.22 when launched without an explicit version setting.
- Android 8.0 (API 26) or later is required. The Android build targets API 36.
- Android uses updated Jackson and Guava versions to address previously identified dependency advisories.
- Android TV local-plugin import uses the document chooser and checks read access to the selected file.
- Android TV playback links Play/Pause and the timeline into one remote focus stop. Left/Right seeks immediately in 10-second steps, held arrows continue seeking, Center toggles playback, and seeking preserves playback state. Up from Sources returns directly to Play/Pause.
- Android phone playback uses a compact, icon-first header with the Orbit mark, title and episode information, live source count, inline speed and subtitle timing, and state-aware captions and screen-fit icons. Square translucent controls retain touch targets and accessible labels. Narrow screens use an adaptive second row.
- Android phone playback centers the transport, aligns timestamps with the seek bar, and displays a scrub-position thumbnail with an internal time label. Phone playback buttons follow playback intent during buffering. Isolated side taps reveal controls instead of resuming playback.

## [1.0.0.20](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.20) — 2026-12-13

- Android phone and TV link discovery show title artwork, playable-link counts, and quality or track details, with touch-first phone actions and stable remote focus on TV. Retry, Skip Loading, Back, and playback navigation remain consistent; artwork fallback does not forward credentials.

- Android TV predictive catalog lookahead and continuous, bounded vertical shelf, horizontal rail and expanded-grid buffering prioritize foreground actions, deduplicate continuation cursors and preserve explicit browsing.
- Android TV loads additional plugin catalog rows when pressing Down; no Load more catalogs selection is required. Focus is retained while loading, and Retry remains available on errors.
- Android TV uses targeted catalog and Continue Watching updates, retains unchanged artwork and focus, and avoids unrelated rail notifications; speculative preparation is constrained by resource and frame pressure.
- Meta reuses safe, explicitly public, fresh Stremio previews in a bounded profile-scoped cache and short-lived in-process CS3 previews with registration and generation invalidation.
- TV player navigation controls have consistent visible focus geometry; phone navigation retains separate 48dp touch targets with centered feedback.

- Windows/Desktop package version is synchronized to 1.0.0.20; there are no Desktop code or behavior changes in this release.

## [1.0.0.19](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.19) — 2026-12-13

- Android Continue Watching preserves episode-specific progress through archive and restore, reconciles watched successor episodes, and keeps card metadata and artwork current across playback and provider updates without crossing profile or provider boundaries.
- Android TV Home’s expanded View all grid opens on a visibly selected poster and keeps the selection marker with D-pad navigation.
- Windows/Desktop package version is synchronized to 1.0.0.19; there are no Desktop code or behavior changes in this release.

## [1.0.0.18](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.18) — 2026-12-12

- Android TV keeps the focused card’s horizontal position while moving between shelves and ignores focus restores from older screen updates.
- Android TV remote navigation keeps selection available: playback controls regain focus after skip prompts, provider shelves load more catalogs, and returning to a shelf restores visible cards.
- Android TV Home, Continue Watching, and Favorites browse more reliably, with artwork and focus preserved through scrolling and memory pressure.
- Android Home and Search keep available provider results visible while details or catalog refreshes finish, and report when a catalog reaches its display limit.
- Android restores missing Continue Watching artwork from verified episode or title images without crossing profile boundaries.
- Android trailers open fullscreen with YouTube controls; TV remote Back and phone Back return to the title.
- Android saves preferred source server and video quality per profile, reuses eligible links from a bounded in-memory cache, removes duplicate source results, and prepares the next episode when playback is stable.
- Android playback waits for provider links to finish loading, or starts with discovered sources when you select Skip Loading and cancels remaining link discovery.
- Android marks episodes watched at the 90% threshold or with valid end-credit data, reconciles nearly complete history when provider details confirm episode order, and advances Continue Watching to an available following episode.
- Android library recovery survives process restarts, and provider responses are bounded for stability.
- Windows plugin browsing handles navigation overrides, redirects, stop and reload, and inline-page history more consistently; plugin views receive native title and navigation progress.
- Windows plugin browser settings and data isolation are more reliable, with scoped cookies and cache, safer file and popup handling, and controlled request interception.
- Windows improves extension compatibility and recovery through Android WebView callbacks and Java interface handling, safer imports, and preserving working extensions when an update fails.
- Desktop profile, repository, and cookie changes stay consistent across the app and plugin workers; deleting a profile also removes its preferences.
- Desktop and Windows harden browser and plugin data handling against stale cookies, unsafe XML, malformed archive paths, and interrupted updates.
- Windows plugin removal handles short and full path names consistently while retaining path checks for extension files.
- Windows playback uses a refreshed MPV runtime that release builds pin and verify by SHA-256.

## [1.0.0.17](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.17) — 2026-12-07

- Android TV Home quick search now refreshes provider status and title results as the search completes or is retried.
- Android TV actor filmographies now use Home-sized posters and captions, with cast roles kept as a compact secondary line.
- Android trailers play inside Orbit on phones and TV. TV remotes support play, pause, and seeking, and Back returns to the title.
- Android TV users can hold Select on eligible Home posters to open **Save & organize**, including from the expanded **View all** grid. Regular Select still opens title details.
- Android adds an offline searchable **Help & Manual** from the TV rail and phone Settings, with one clear TV page heading and a fully visible two-line rail label.
- Android marks episodes watched when playback completes, including episodes completed before automatic playback advances to the next one.
- Android TV playback controls stay responsive while a provider takes time to prepare a source.
- Android Search and Similar Titles posters match Home sizing and caption details. Across TV poster sections, one-line titles sit on the lower caption row and two-line titles start on the upper row, including Home, Search, Similar Titles, Library, My Lists, and related titles.
- Android fills missing title details and poster artwork from verified catalog matches, while episodes and playback continue to come from the provider.

## [1.0.0.16](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.16) — 2026-12-05

- Android TV shelves move reliably in either direction and load more titles at the end. Returning to a shelf keeps your place and artwork ready.
- Android quick search has a larger, easier-to-read input, and key screens keep your place and remote selection when the display changes.
- Android TV brings incoming requests into view and moves remote selection to an available action.
- Android gives clearer confirmation before opening repository links that use HTTP or applying bulk plugin updates.
- Saved titles and Continue Watching keep available poster and episode artwork when provider details are incomplete.
- Android episode pages show each episode's own runtime when available, and playback or title-search dialogs close cleanly when you leave those screens.
- Changing or recovering an optional audio track keeps playback paused when you had paused it.
- Provider source searches follow each provider's configured wait time, show links as they arrive, and mark unresolved links unavailable. Windows keeps processing valid links when a provider returns an incomplete one.
- A manually selected Android source applies to the current playback or download and is no longer carried over to later titles or episodes.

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
