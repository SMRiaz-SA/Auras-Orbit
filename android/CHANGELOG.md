# Android release history

The **Unreleased** section records Android changes being prepared for the next release. Versioned sections contain release notes; their headings link to GitHub Releases after publication.

## [Unreleased]

## [1.0.0.37](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.37) — 2026-12-29

- Android: match provider playback sources through verified IMDb identity when title, year, or overview metadata differs, while keeping conflicting IMDb IDs and media types separate.

## [1.0.0.36](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.36) — 2026-12-28

- Android: keep playback open when title details refresh during link discovery.
- Android: reuse recently verified title information during repeated multi-provider link discovery.
- Android: keep provider playback valid when the system reclaims the background Details screen.
- Android TV: increase torrent stream read-ahead to reduce pauses when peer speeds fluctuate.
- Android: allow provider magnet links, including Stremio info-hash streams, through an app-wide peer-to-peer approval setting.
- Android: allow approved provider .torrent links to be securely fetched, validated and played.
- Android: follow secure live-stream CDN redirects without forwarding provider headers to the new host.
- Android: bind resume refresh and failover to the selected provider and unique link fingerprint; require a source choice when unavailable and keep alternate-provider fingerprints out of the saved title binding.
- Android: show provider attribution in direct-provider source rows and their accessibility labels.
- Android: accept BTIH magnets with extra provider metadata and pass only supported magnet fields to the torrent engine.
- Android: restrict native torrent stream and statistics requests to per-playback capabilities, revoke them on release, and clean staged files after stale callbacks.
- Android: retain staged torrent metadata until native capability revocation succeeds and retry torrent removal after active readers finish.
- Android: let active playback and preload finish before removing torrents or resetting torrent settings, and report when the operation must be retried.
- Android: report when torrent settings cannot be reset safely.
- Android: validate tracker destinations at each native HTTP dial, pin UDP and HTTP trackers to checked IP addresses, and verify HTTPS tracker certificates.
- Android: accept native torrent cleanup responses without JSON bodies and record generic cleanup failures.
- Android: reject duplicate and non-video torrent file selections instead of opening the wrong file.


## [1.0.0.35](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.35) — 2026-12-23

- Android: require HTTPS for Jellyfin credentials and playback except on literal loopback addresses.

- Android: validate update download size and digest before syncing the installer session.
- Android: coalesce update notifications, reject duplicate progress and avoid redundant installer reconciliation while downloading.
- Android: use one reconciled update UI snapshot and recover worker startup failure.
- Android: signal shared Stremio extraction subscribers on progress, completion and cancellation instead of polling every 50 ms.
- Android: bound repeated remote VOD HTTP failures, detect stuck playback and measure source recovery without logging stream URLs.
- Android TV: respect logical rail and sidebar directions in right-to-left layouts.
- Android: reject duplicate and stale installer callbacks and abandon sessions with missing confirmation.
- Documentation: update Android download links for 1.0.0.35.

## [1.0.0.34](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.34) — 2026-12-20

- Android: reduce blocking update-state writes and refresh supporting libraries.

- Android TV: add a remote-focusable Back button to trailer playback and unavailable trailers.

## [1.0.0.33](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.33) — 2026-12-19

- Android TV: keep Library navigation aligned across lists, collections and recently saved titles.

- Android TV: use long Select for saved poster actions and episode downloads to keep remote navigation on cards.
## [1.0.0.32](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.32) — 2026-12-19

- Android TV: recover missing featured title logos even when backgrounds are already available.

- Android TV: show app update installation status and confirm before exiting from Home.

- Android TV: recover missing featured backgrounds independently of the Home screen and retry launcher publication after process interruption.

- Android TV: compact trailer controls to match the title-page button styling.

- Android TV: use teal Orbit controls below YouTube trailers for remote playback and seeking.

- Android TV: remove the extra outer focus highlight around YouTube trailers.

- Android TV: keep Up and Down within the active navigation pane and make title-page controls reachable from the header.

- Android TV: keep the title-page focus underline within the Back button.

## [1.0.0.31](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.31) — 2026-12-19

- Android TV: update the provider name below playback controls when a link fails over to another provider.

- Stremio: allow public catalogue requests to follow validated HTTPS redirects while blocking unsafe destinations.

- Android TV: keep featured launcher selections available while Home and providers restore, so selecting a movie or series can open playback.

- Added explicit per-profile isolation settings with archive-bound consent, bounded home/search/detail projection, and brokered direct and HLS playback with supported headerless subtitles. Unsupported capabilities fail closed.

- Added an API 29+ isolated CS3 worker with bounded archive/IPC, explicit public HTTPS origin grants and disposable session lifecycle. The compatibility runtime remains the default.

- Enforce exact managed CS3 archive paths during activation and preflight; retain shared extraction results under profile revocation until subscribers return.

- Hardened canonical Stremio series identity and added bounded in-flight sharing for immutable, profile-scoped Stremio extraction results. Cancelled reference and extraction calls retain their reservations until actual retirement; stateful CS3 action/verifier sessions remain request-owned.

- Retain non-cacheable next-episode preloads for a bounded exact-owner handoff; harden Stremio canonical episode identity, artwork credentials/retry recovery, and launcher programme metadata.

- Hardened shared provider verification cancellation, late callback admission, TV artwork revocation recovery and TMDB request cancellation.

- Android: retain failed plugin activation handles until quiescence and registration rollback, publish admitted package identity before provider notifications, and release plugin assets after cleanup.

- Android: bind CS3 provider registration and hook restoration to the actually loaded package digest; bound normalization work and reverify package admission.
- Android: reject invalid update digests before offering downloads, validate HTTPS redirect origins and transfer size, and check download-folder capabilities off the UI thread.
- Android: handle synchronous media-source creation failures without recursive failover and stop stale-profile TV preview cleanup.

- Android: verify installed CS3 archive digests at activation and capture credential-free artifact identity at playback failure.

- Android: require complete person-search totals, verified person names and both filmography sections.

- Android: validate resume media identity and duplicate episode IDs before navigation publication; reject inconsistent empty actor search responses.

- Android: verify selected filmography listings against provider Details and typed TMDB identity, reject conflicts and require confirmation when verification is unavailable.

- Android: reject explicitly declared non-media HTTP documents before playback parsing, remove superseded queued actor lookups, and reject incomplete person-search/filmography responses.

- Android: require explicit selection of filmography search candidates even when only one is returned, and discard stale actor-generation search results.

- Android: bound resume episode catalogue preparation and discard cancelled preparation jobs or unavailable saved progress.

- Android: reuse resolved movie/series cast credits and person IDs for actor profiles, cache recent lookups, distinguish incomplete or ambiguous searches, and reject conflicting-year filmography matches.

- Android TV: position title details metadata, synopsis, actions and genres near the bottom of the hero, with matching spacing around the metadata rules.

- Android: resume eligible Continue Watching titles directly in Finding Links, restoring the saved position and validating the current provider and episode.

- Android TV: place title-page Back actions in the fixed header using the square Sources-button theme; preserve return routing, focus tags and the existing phone layout.

- Android: enforce catalogue write/read size parity, clean failed staging writes and retain previous catalogue data for recovery.

- Android: serialize Jellyfin credential operations across store instances and shut down the reporting worker even when a terminal playback snapshot is unavailable.

- Android: bind update sessions to Orbit's package identity and use unique installer session callbacks.
- Android: enforce subtitle count limits using a single admission snapshot, revalidate resolved playback references and stop TV Home writes when a profile changes during launcher queries.

- Android: separated bounded playback reference preparation from extraction workers, published Stremio stream candidates before optional subtitles, coalesced discovery updates and reused unchanged owner projections. Reserved later-provider representation under source-budget pressure; clarified unverified link counts and unsupported media responses.

- Android keeps manual source choices during recovery, defers playback while backgrounded, and reports clearer provider matching outcomes while retaining usable partial links.

- Android: expose live per-provider discovery outcomes and admitted link counts, preserve provider ownership in the Sources picker, and distinguish unmatched titles from empty stream results.

- Android opens movie and episode playback when the CS3 registry recreates a current provider adapter.
- Android retries the affected provider when a playback link expires, including freshly discovered links.
- Android avoids ambiguous matches across search pages and shares concurrent provider discovery.
- Android TV retries failed channel visibility requests.

- Android TV Home: deterministic owned-row fault reconciliation, verified duplicate-channel cleanup, opt-in/profile transition checks and artwork candidate recovery during concurrent refresh.

- Android: recognize bounded series premiere-year ranges; reject incomplete or unlocatable alternative search results; isolate failed canonical lookups and diagnostic failures from independent provider outcomes. Added deterministic cached-origin, metadata-only, and partial-search fixtures.

- Android: updated Coil and Compose; removed obsolete SDK checks for the existing Android 8 minimum, hardened durable TV launcher state, and rejected ambiguous episode coordinates and invalidated playback references.

- Android playback reuses verified provider-local references briefly and resolves compatible stream-only series after independent episode evidence checks.

- Android TV Home now prepares eligible artwork independently, retries temporary failures, validates continuation eligibility and verifies launcher database reconciliation.

- Android rejects updates without a valid published APK digest before opening an installation session.
- Android rolls back newly acquired download-folder permissions when the selection cannot be saved.
- Android journals incomplete folder selection transactions and reconciles them before admitting new downloads.
- Android unifies eligible providers in Orbit Player link discovery, preserving original title history and provider-specific playback ownership. Adds combined movie, episode, next-episode and catalogue discovery with bounded identity matching.
- Android TV retains authorised featured previews and artwork during temporary channel failures and retries unconfirmed launcher cleanup.

## [1.0.0.30](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.30) — 2026-12-16

- Android adds isolated signed-release performance qualification tooling for seeded catalogues and metadata endurance.

- Retain TV Home preview channels while retrying logo writes through the Android TV provider.

- The bundled torrent engine uses an updated Go runtime and dependencies to address security advisories.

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

- Personal metadata corrections and rejected links survive changes to provider URLs when the stable title identity is unchanged.
- Eligible IMDb IDs can enrich titles again, and TMDB lookups recover after request limits.
- Corrected metadata refreshes across cards and Details. Catalog links respect title type, and ambiguous actor names no longer select an arbitrary match.

## [1.0.0.22](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.22) — 2026-12-15

- Android 8.0 (API 26) or later is required. The build targets API 36.
- Updated Jackson and Guava address the previously identified dependency advisories.
- TV local-plugin import uses the document chooser and checks read access to the selected file.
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

## [1.0.0.19](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.19) — 2026-12-13

- Continue Watching preserves episode-specific progress through archive and restore, reconciles watched successor episodes, and keeps card metadata and artwork current across playback and provider updates without crossing profile or provider boundaries.
- TV Home’s expanded View all grid opens on a visibly selected poster and keeps the selection marker with D-pad navigation.

## [1.0.0.18](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.18) — 2026-12-12

- TV navigation keeps the focused card’s horizontal position between shelves and ignores focus restores from older screen updates.
- Android TV playback controls regain remote focus after skip prompts without changing paused playback; shelves load more provider catalogs and restore visible cards when you return.
- Android TV Home and Continue Watching keep artwork and focus available during scrolling, and Favorites update more reliably during rapid browsing and memory pressure.
- Android Home and Search keep provider results visible while details refresh, avoid unnecessary refreshes when Stremio settings are unchanged, and show clear loading and catalog-limit states.
- Continue Watching restores missing artwork from verified episode or title images without mixing profiles.
- Fullscreen trailers use YouTube controls, and Back returns to the title on TV and phones.
- Android saves preferred source server and video quality per profile, reuses eligible links from a bounded in-memory cache, removes duplicate source results, and prepares the next episode when playback is stable.
- Playback waits for provider links to finish loading, or starts with discovered sources when you select Skip Loading and cancels remaining link discovery.
- Episodes count as watched at the 90% threshold or with valid end-credit data; near-complete history is reconciled when provider details confirm episode order, and Continue Watching advances to an available following episode.
- Encrypted library recovery survives process restarts, and oversized or deeply nested provider responses are bounded for stability.

## [1.0.0.17](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.17) — 2026-12-07

- TV Home quick search now refreshes provider status and title results as the search completes or is retried.
- TV actor filmographies now match Home poster sizing and caption hierarchy while keeping cast roles as a compact secondary line.
- Trailers play inside Orbit on Android phones and TV. TV remotes support play, pause, and seeking, and Back returns to the title.
- On Android TV, hold Select on eligible Home posters to open **Save & organize**, including from the expanded **View all** grid. Regular Select still opens title details.
- **Help & Manual** adds an offline searchable Android guide from the TV rail and phone Settings, with one clear TV page heading and a fully visible two-line rail label.
- Completed episodes are now marked watched, including when playback automatically advances to the next episode.
- TV playback controls stay responsive while a provider takes time to prepare a source.
- Search and Similar Titles posters match Home sizing and caption details. Across TV poster sections, one-line titles sit on the lower caption row and two-line titles start on the upper row, including Home, Search, Similar Titles, Library, My Lists, and related titles.
- Android fills missing title details and poster artwork from verified catalog matches, while episodes and playback continue to come from the provider.

## [1.0.0.16](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.16) — 2026-12-05

- Android TV shelves move more reliably left and right, load more titles at the end, and keep your place when you return. Shelf artwork is ready as you scroll.
- Quick search has a larger, easier-to-read input. Settings, Library, and title details keep your place and remote selection when the display changes.
- Incoming requests on Android TV are brought into view, with remote selection moved to an available action.
- Repository links that use HTTP and bulk plugin updates show clearer confirmation details before you proceed.
- My List keeps saved posters when a provider has incomplete details. Continue Watching uses episode artwork when available and falls back to title artwork when it is missing.
- Episode pages show each episode's own runtime when available. Track-selection and actor-title dialogs close when you leave their screens.
- Changing an audio track or recovering from a failed optional track preserves the current pause or play state.
- Source searches follow each provider's configured wait time and show links as they arrive. Unresolved links remain visible as unavailable, and protected links are clearly marked.
- A source you choose applies to the current playback or download; Orbit no longer carries that choice to later titles or episodes.
- Episode artwork falls back to available title artwork when needed, and subtitle options use clearer names.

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
