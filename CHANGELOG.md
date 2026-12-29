# Release history

The **Unreleased** section records changes being prepared for the next release. Versioned sections contain release notes; their headings link to GitHub Releases after publication.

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
- Windows: add bounded provider .torrent retrieval, exact torrent-file selection, and an authenticated per-session loopback relay.
- Windows: verify cached TorrServer executables against the digest for their exact release tag and reject unknown or modified binaries.
- Windows: propagate cancellation through torrent management requests and close in-flight responses promptly.
- Windows: give the disposable DEX conversion worker a bounded 4 GiB heap; live AurasRepo StreamplayForAuras v743 conversion passed after a 2 GiB exhaustion was reproduced.
- Android: bind resume refresh and failover to the selected provider and unique link fingerprint; require a source choice when unavailable and keep alternate-provider fingerprints out of the saved title binding.
- Windows: keep Cancel available throughout torrent connection setup until playback is ready, and remove it from accessibility when the probing overlay closes.
- Windows: align pointer seeks with the full-width timeline preview and restore the prior position when a drag is cancelled.
- Android: accept BTIH magnets that include extra provider metadata while passing only supported magnet fields to the torrent engine.
- Windows: continue retrying failed torrent cleanup in the background so abandoned streams are removed without another playback action.
- Windows: stop the bundled torrent service and its child processes when Orbit is force-closed, and remove stale session data only after its recorded owner exits.
- Android: restrict native torrent stream and statistics requests to per-playback capabilities, revoke them on release, and clean staged files after stale callbacks.
- Android: retain staged torrent metadata until native capability revocation succeeds and retry torrent removal after active readers finish.
- Android: defer torrent removal and settings resets while playback or preload is active, and report when an operation cannot proceed safely.
- Android: connect to UDP and HTTP(S) trackers only after checking each destination, and verify HTTPS tracker certificates.
- Qualification: add a release-signed Android instrumentation lane for exercising the current APK on the TV emulator.
- Windows torrent compatibility: preserve supplied UDP, HTTP, and HTTPS tracker URLs and check every native connection, including redirects. Keep supplied tracker tiers for private metainfo and magnets awaiting metadata; trackerless hash magnets use DHT until metainfo is known, and configured fallbacks apply to known public metainfo.
- Windows: allow public IPv4 tracker, peer, and DHT destinations through the special-use blocklist lookup while keeping private and reserved ranges blocked.
- Windows torrent compatibility: BEP19 WebSeed fetching is not implemented in the pinned MatriX backend, so WebSeed and magnet URL-fetch extensions remain unsupported.
- Windows: retain only global IPv4 peer hints and verify native torrent removal against its authenticated live list.
- Windows security: keep MatriX DHT and PEX available while its per-session blocklist denies special-use IPv4 peers, except globally reachable 192.0.0.9 and 192.0.0.10; disable IPv6, local peer discovery, Bonjour, and UPnP port mapping.
- Windows: validate provider .torrent metadata destinations and redirects, blocking private and reserved network addresses.
- Windows: reject unauthorized stream requests on the authenticated per-session torrent relay.
- Windows: reject malformed torrent layouts, inconsistent piece counts, and unsafe file paths before upload to the native engine.
- Windows: resolve relative plugin catalog paths against the final repository manifest URL after redirects.
- Android: reject duplicate and non-video torrent file selections instead of opening the wrong file.
- Qualification: include signed-release torrent-selection and native-listener checks in the isolated Android test bundle.
- Windows: verify the official TorrServer MatriX.152 x64 download against its pinned SHA-256 when GitHub release metadata is unreachable, and show its actual download size.


## [1.0.0.35](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.35) — 2026-12-23

- Windows: preserve caller cancellation during browser requests and prevent unrelated hosts from activating a pending browser session.
- Windows: retire replaced pending browser sessions without closing promoted sessions.
- Windows: retry torrent retirement safely and normalize mixed-case magnet links.
- Windows: clean download staging without following directory links.

- Windows: retry failed torrent cleanup without interrupting another stream.
- Windows: keep local download paths and titles out of diagnostic logs.
- Windows: retain the correct plugin owner when selecting providers with identical names.

- Windows: prevent TVmaze from applying metadata for a conflicting IMDb title or premiere year.
- Windows: avoid accessing the native window peer after fullscreen disposal.
- Windows: bind browser debugging to protected temporary profiles and verify the launched browser identity.
- Windows: prevent WebView warmup from starting after shutdown.

- Windows: apply provider overrides from their descriptors without starting every plugin worker again during startup.
- Windows: retire independent plugin workers concurrently during application shutdown.

- Android: require encrypted transport for Jellyfin credentials and playback except on literal loopback addresses.
- Windows: redact private network URLs from download, browser and plugin diagnostics, and retain ownership of replacement browser sessions.

- Windows: keep the player source picker synchronized with current playback links when the WebView becomes ready.

- Windows: load the player and WebView libraries from bundled locations only.
- Windows: prevent requests from retaining workers during retirement.
- Windows: bound release metadata and executable downloads before verification.

- Windows: support application information and lifecycle callback types used by additional community extensions.

- Windows: wait for advancing playback before reporting readiness and recover from premature stream endings.
- Windows: validate the pinned MPV library before packaging.
- Windows: avoid recompressing single-DEX plugin conversions during installation.
- Windows: prevent plugin cleanup and removal from following directory links or junctions outside the intended folders.
- Windows: defer factory reset until the application exits and prevent other instances from accessing data during reset.
- Android: validate update download size and digest before syncing the installer session.
- Android: coalesce update notifications, reject duplicate progress and avoid redundant installer reconciliation while downloading.
- Android: use one reconciled update UI snapshot and recover worker startup failure.
- Android: signal shared Stremio extraction subscribers on progress, completion and cancellation instead of polling every 50 ms.
- Android: bound repeated remote VOD HTTP failures, detect stuck playback and measure source recovery without logging stream URLs.
- Android TV: respect logical rail and sidebar directions in right-to-left layouts.
- Android: reject duplicate and stale installer callbacks and abandon sessions with missing confirmation.
- Documentation: update Android download links for 1.0.0.35.

## [1.0.0.34](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.34) — 2026-12-20

- Android: improve update-state persistence responsiveness and refresh supporting libraries.

- Android TV: add a remote-focusable Back button to trailer playback and unavailable trailers.

## [1.0.0.33](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.33) — 2026-12-19

- Android TV: keep Library navigation aligned across lists, collections and recently saved titles.

- Android TV: move saved poster and episode actions to long Select, keeping directional navigation on the cards.
- Windows: update release version metadata to 1.0.0.33.
- Windows: remove the first-launch plugin security choice and administrator provisioning requirement for normal extension installs. Extensions run with the current user's permissions.
## [1.0.0.32](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.32) — 2026-12-19

- Windows: protect provisioned plugin archives and identity records against replacement during strict worker startup.
- Windows: require isolated plugin workers by default and warn before enabling compatibility mode in Advanced settings.
- Android TV: recover missing featured title logos even when backgrounds are already available.

- Windows: keep concurrent network diagnostics consistent and discard cleared or expired requests.
- Windows: fix plugin installation and updates failing when browser validation data is stored in a long application-data path.

- Windows: update release version metadata to 1.0.0.32.

- Android TV: show app update installation status and confirm before exiting from Home.

- Android TV: recover missing featured backgrounds independently of the Home screen and retry launcher publication after process interruption.

- Android TV: compact trailer controls to match the title-page button styling.

- Android TV: use teal Orbit controls below YouTube trailers for remote playback and seeking.

- Android TV: remove the extra outer focus highlight around YouTube trailers.

- Android TV: keep Up and Down within the active navigation pane and make title-page controls reachable from the header.

- Android TV: keep the title-page focus underline within the Back button.

## [1.0.0.31](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.31) — 2026-12-19

- Windows: fix series and anime details failing when a provider returns a read-only latest-episode summary.

- Android TV: update the provider name below playback controls when a link fails over to another provider.

- Windows: create private browser worker folders with protected permissions from the start.

- Windows: improve plugin update reliability with shorter browser worker paths, verified conversion reuse, clearer installation errors and safer recovery.

- Windows: allow the installer to package a selected app image and exclude the portable marker from standard installations.

- Windows: preserve plugin bytecode frames during compatibility processing and recover idle worker capacity. Strict worker mode now supports separately provisioned, scoped network access and rejects untrusted installations.

- Android: public Stremio catalogues can follow bounded, validated HTTPS redirects. Local APKs omit encrypted Play dependency metadata to support reproducible builds.

- Android TV: keep featured launcher selections available while Home and providers restore, so selecting a movie or series can open playback.

- Hardened Windows worker staging and scoped directory access checks. Plugin entry classes now load from their admitted archive while shared host APIs retain their class identity.

- Added an Android isolated UID worker with verified FD transfer, in-memory DEX, bounded registration/search and explicitly granted HTTPS GET capability. Windows worker host RPC is bound to the originating coroutine operation and serializes final-frame retirement. Android minSdk remains 26.

- Hardened opt-in Windows AppContainer qualification: reject unrestricted conversion, in-process loading and compatibility launcher paths; disable unprovisioned browser integration and host delegation, avoid worker-writable classpath caches. Android: enforce exact managed archive admission and revoke completed shared extraction results on profile cancellation.

- Hardened canonical Stremio series identity and added bounded in-flight sharing for immutable, profile-scoped Stremio extraction results. Cancelled reference and extraction calls retain their reservations until actual retirement; stateful CS3 action/verifier sessions remain request-owned.

- Windows: opt-in pre-provisioned AppContainer qualification route for provider workers; reject unprovisioned launches and unrestricted host extractor delegation. Android: exact next-episode preload identity, Stremio canonical episode checks, role-specific artwork credentials, renewed artwork retries, and launcher metadata.

- Added native surface ownership and bounded startup/retirement handling; hardened Android provider verification and TV artwork cleanup.

- Windows: reject host-owned plugin entry classes, clean up failed loader initialization, avoid closing shared application loaders, and bind MPV synchronization teardown to the actual engine handle; stop previous media before releasing transport resources.
- Android: retain failed plugin activation handles until quiescence and registration rollback, publish admitted package identity before provider notifications, and release plugin assets after cleanup.

- Windows: add an opt-in, pre-staged AppContainer launcher primitive with suspended-child token checks; production provider routing remains in compatibility mode pending integration.
- Android: bind CS3 provider registration and hook restoration to the actually loaded package digest; bound normalization work and reverify package admission.
- Android: reject invalid update digests before offering downloads, validate HTTPS redirect origins and transfer size, and check download-folder capabilities off the UI thread.
- Android: handle synchronous media-source creation failures without recursive failover and stop stale-profile TV preview cleanup.

- Windows: restore the complete native JNI bridge, bound native worker process trees, sanitize the worker environment, and reject missing packaged worker-host resources.
- Android: verify installed CS3 archive digests at activation and capture credential-free artifact identity at playback failure.

- Windows: stop and confirm idle before changing owner transport state; clear stale headers and resume offsets, use structured MPV commands, and bind subtitle work to the active playback coroutine.

- Windows: serialize native surface lifecycle, marshal host callbacks to the WebView UI thread, discard retired surface work, handle startup failures, and separate packaged player resources from development overrides.
- Android: require complete person-search totals, verified person names and both filmography sections.

- Windows: prevent provider-supplied titles, links, track names and artwork from being interpreted as player-control markup or script.

- Windows: restore normal WebView2 browser security and guard player initialization when its browser loader or temporary directory is unavailable.

- Windows: enforce the trusted controls/trailer navigation and message-origin policy in the split CMake WebView2 bridge, and refuse readiness when its security handler cannot register.

- Windows: preserve failed download records until replacement admission commits, prevent resume during deletion, and require complete unambiguous title/year metadata search results instead of popularity-ranked guesses.
- Windows: validate filmography response types and include crew credits within the existing bounded filmography model.

- Windows: release WebView2 callback references and clean up partially initialized controllers if registration fails; use monotonic TMDB throttling; reject ambiguous archive paths and redact credential-bearing URL paths.
- Android: validate the complete resume episode variant before queue publication, reject mismatched resume media types, and reject inconsistent empty actor search responses.

- Android and Windows: verify selected filmography listings using full provider Details and typed external-ID comparison, reject conflicts, and explicitly confirm unverified listings.
- Windows: scope raw and enriched Details caches and in-flight keys to provider object and profile; remove implicit cross-provider title fallback and validate TMDB response identity before enrichment.

- Windows: reserve download identity before asynchronous database admission, suppress dispatch during bulk cancellation, pin staging to the saved destination, preserve unowned partial files and directories, and retain records when requested file deletion fails.

- Android: reject explicitly declared non-media HTTP documents before playback parsing; remove superseded queued actor lookups and reject incomplete person-search/filmography responses.
- Windows: prevent bulk pause persistence from overwriting newer download state, publish pause/cancel state before cancelling jobs, and preserve unowned legacy partial files during cleanup.

- Windows: refuse plugin host-process fallback when a worker factory is configured, prevent closed workers from relaunching, clean up interrupted process launches, and make process waits cancellation-aware.
- Android and Windows: require explicit selection for unverified filmography matches, reject conflicting title/type/year evidence and suppress stale search results.

- Windows: retain TMDB actor IDs through cast navigation, avoid merging homonymous official cast entries, and validate returned person identity.
- Windows: make WebView2 warmup shutdown event-driven, serialize restart with cleanup, and release COM resources on early failures.
- Windows: coordinate completed-download publication with pause/cancel and release job slots even when work is cancelled before starting.
- Windows: enforce archive path and transformed-output size limits during plugin processing.
- Android: bound resume episode catalogue preparation and discard cancelled preparation jobs or unavailable saved progress.

- Android: reuse resolved movie/series cast credits and person IDs for actor profiles, cache recent lookups, distinguish incomplete or ambiguous searches, and reject conflicting-year filmography matches.

- Android TV: position title details metadata, synopsis, actions and genres near the bottom of the hero, with matching spacing around the metadata rules.

- Android: resume eligible Continue Watching titles directly in Finding Links, restoring the saved position and validating the current provider and episode.

- Android TV: place title-page Back actions in the fixed header using the square Sources-button theme; preserve return routing, focus tags and the existing phone layout.

- Windows: bind metadata identity to the exact origin and profile, use explicit Stremio movie/episode identity for playback, scope addon requests and callbacks to each discovery attempt, and guard offline episode selection.
- Windows: preserve existing completed files during download publication, use distinct destination names for new downloads, and persist current download state instead of stale queued progress writes.
- Android: enforce catalogue write/read size parity, clean failed staging writes and retain previous catalogue data for recovery.

- Windows: reject invalid browser debugging endpoints and oversized or invalid avatar images, preserve the previous avatar when an image download fails, and guard native string access against failed JNI allocations.

- Windows: synchronize JNI listener replacement, dispatch and teardown; bound local browser, torrent and update responses; preserve original plugin archives on transformation failure.
- Windows: bound plugin class and preference reads, match coroutine compatibility signatures precisely, bound legacy data migration reads and strengthen diagnostic redaction.
- Android: serialize Jellyfin credential operations across store instances and shut down the reporting worker even when a terminal playback snapshot is unavailable.

- Windows: isolate cached playback sources by provider instance, profile and title; use the selected episode for addon discovery, preserve watch history during source recovery and limit automatic recovery to one attempt.
- Windows: preserve caller cancellation across plugin deadlines and prevent stale-profile discovery updates.
- Android: bind update sessions to Orbit's package identity and use unique installer session callbacks.
- Windows: keep distinct browser routes separate in the clearance cache, use monotonic cache expiry and omit raw stream URLs from selected diagnostics.
- Android: enforce subtitle count limits using a single admission snapshot, revalidate resolved playback references and stop TV Home writes when a profile changes during launcher queries.

- Android: separated bounded playback reference preparation from extraction workers, published Stremio stream candidates before optional subtitles, coalesced discovery updates and reused unchanged owner projections. Reserved later-provider representation under source-budget pressure; clarified unverified link counts and unsupported media responses.

- Android keeps manual source choices during recovery, defers playback while backgrounded, and reports clearer provider matching outcomes while retaining usable partial links.

- Android: expose live per-provider discovery outcomes and admitted link counts, preserve provider ownership in the Sources picker, and distinguish unmatched titles from empty stream results.

- Android fixes movie and episode player handoff after CS3 provider refreshes.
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
