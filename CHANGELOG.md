# Changelog

## 1.0.0.15 — local coordinated release candidate (updated 2026-12-03, unpublished)

This candidate brings the local Android follow-up and the latest desktop app update together. Android targets version code `100000015`. The latest published release remains `1.0.0.14`; `.15` is not tagged or published as a release.

- Desktop adds keyboard activation and visible directional focus across Home, Explore, Search, Library, navigation rows, and poster cards; improves initial and inward Home focus; applies square-corner poster cards; and adjusts the TMDB fallback key used for actor-profile enrichment.
- Desktop playback link cards use the one-line Orbit label `[quality] name - format (size)`, omit unavailable or duplicate metadata, and keep long labels on one line. The torrent P2P-off warning remains visible.
- Desktop subtitle tracks use language-first labels with concise `Forced`, `CC`, and `SDH` variants, numbered duplicates, and `Subtitle N` fallbacks; source URLs and codec details stay out of the menus.
- Desktop playback separates provider links under **Sources**, the selected link's video renditions and audio tracks under **Tracks**, and subtitle controls under **Subtitles/CC**. A single native video track uses the stream's actual resolution metadata, so 3840×1600 is labelled 4K instead of 1600p. The portable .15 build was runtime-checked.
- Android and desktop use the same one-line provider-link style, `[quality] name - format (size)`, omit missing or repeated metadata, and keep URLs out of the visible label. Android ignores CloudStream's `Unknown` quality sentinel (`400`) instead of presenting it as `400p`. Android subtitles use readable language-first names with concise `Forced`, `CC`, and `SDH` markers, numbered duplicates, and `Subtitle N` fallbacks.
- Android **Tracks** now keeps video renditions and audio tracks together, separately from provider links in **Sources**. Quality changes are staged until **Apply**; automatic selection and external audio tracks remain available. Android and desktop automated checks passed for the updated track and label behavior; the Dec 3 status report records exact results and current package evidence.
- Android carries forward the local player, Continue Watching, Library/My Lists, saved-rating, card-action, and phone playback-settings updates documented in the [Android changelog](android/CHANGELOG.md). The dated .14 build records below remain historical acceptance evidence for those changes; current .15 build evidence is in the [2026-12-03 project status report](PROJECT_STATUS_REPORT_2026-12-03.md).
- Android title pages can refresh episode stills from the exact saved, accepted TMDB series link. TMDB art overlays only matching episodes already returned by the provider and stays in the disposable metadata cache; the existing .15 version and version code are unchanged.
- Android resolves relative provider episode poster URLs before rendering, matching Desktop's existing details behavior.
- The CloudStream extensions overview removes its redundant subtitle and healthy-state API panel; the warning for missing host APIs remains. This UI change is included in the refreshed local .15 APK; screen-specific runtime review remains open.
- Search now presents recent queries as compact rows and keeps title results grouped into provider rails, without the generic result captions. This TV/phone UI change is included in the refreshed local .15 APK; screen-specific runtime review remains open.
- Android Home quick search and the Search page now hide the soft keyboard when Search/Enter submits. Phone and TV emulator checks returned `Iron Man` results with the keyboard closed; TV D-pad navigation continued into the page.
- The TV Sources dialog keeps its two-pane layout and pinned **Apply & play** action, shortens labels and subtitle details, and adds a direct D-pad path from subtitle choices to the action. The phone dialog is unchanged; this TV-only source change is built into the refreshed local .15 APK; screen-specific runtime review remains open.
- TV Continue Watching long press now uses a compact Orbit-styled dialog with episode/progress context, teal focus on the actions, and both **Cancel** and remote Back dismissal. The phone sheet is unchanged; this TV-only source change is built into the refreshed local .15 APK; screen-specific runtime review remains open.
- TV Orbit Player adds a season-filtered episode drawer over the player, separate from the existing capped **Next** queue. It highlights the current episode, supports D-pad navigation and Back-to-focus restoration, preserves play state when opened or closed, resolves selected episodes through their provider, and keeps current progress. Compact episode cards use fixed 170×96 dp landscape stills with a clearly spaced `S1 · E1`, title, and short overview over a dark gradient; focus is shown by a teal underline without scaling or clipping the overlay. Artwork loads lazily for visible rows in this order: exact TMDB still, cached episode-specific art, provider episode `posterUrl`, then a neutral tile; series artwork is never substituted. From the exact saved, non-rejected TMDB series link, the drawer checks the safe metadata cache and requests only the selected season's missing provider episode coordinates, once per season per drawer session. Results merge by exact season/episode coordinate and preserve cached stills from other seasons. The 200 dp drawer leaves minimal space beside the fixed-size cards. Season tabs use compact `S00`, `S01`… labels; four equal 42 dp slots fit the rail, and additional tabs scroll in whole slots so the focused season remains fully visible. Provider headers, redirects, response size, and load time remain bounded. TV remote acceptance also fixed Back closing both the drawer and player: Back now closes only the drawer, and the selected season tab receives focus when no episode row can take it. The rebuilt .15 APK was installed on TV emulator `emulator-5554`; runtime inspection confirmed the E2 TMDB still, centered coordinate separator, compact drawer, and S1E2 playback.
- Android TV and phone movie and series title pages now show every provider genre/classification chip in a separate horizontally scrollable row below Play and the other actions. The bullet separator after **My List** is removed. This local source change is built into the refreshed local .15 APK; screen-specific runtime review remains open.
- Hindmoviez remains a pending research item. The desktop UI update does not change StreamPlay’s resolver; see [RESEARCH_CHECKLIST.md](RESEARCH_CHECKLIST.md) for the separate desktop and Android checks.

The refreshed local desktop and Android packages remain at `.15` / Android code `100000015`; current build artifacts and inspection evidence are tracked in the [2026-12-03 project status report](PROJECT_STATUS_REPORT_2026-12-03.md). No version bump is part of this candidate.

## Android-only follow-up (2026-12-01; originally recorded at .14)

The local Android source contains Continue Watching recovery, sequential Next episode, bounded recovery for interrupted live streams, Android TV player focus/layout updates, paused-player details with a gold-star episode/title rating and provider-logo fallback, shared Library/My Lists poster cards and actions, and in-player TV controls for playback speed, screen fit, and subtitle delay. The phone Playback settings sheet now cycles Speed and Fit in place while keeping subtitle delay inline. Saved provider ratings persist with saved titles and archives at the original 1.0.0.14 / 100000014 version. Saved-title Details lookup requires exact title/kind and rejects conflicting years when both provide one; it accepts a stable-ID match or otherwise only a unique result. Real-provider live interruption acceptance remains open. Phone acceptance confirmed Home-matched poster sizing, captions, list actions, the shared provider Details route with StreamPlay, and the playback settings cycles. At the time, the Android follow-up did not change desktop code; the current desktop update is included in the .15 candidate above. Details are in the [Android changelog](android/CHANGELOG.md), [2026-12-01 local progress report](PROJECT_STATUS_REPORT_2026-12-01.md), and [Android feature gap register](ANDROID_FEATURE_GAP_REGISTER.md).

## 1.0.0.14 — stable release (2026-11-29)

- **TV only:** fixed inconsistent poster widths across Home provider rails. Six visible cards now share a consistent width, including Home rails without pagination state. This is the only functional fix in the release; phone and desktop functionality are unchanged.

Published as [`v1.0.0.14`](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.14). CI run [97](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/46310391457) and Build and Release run [25](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/46310776355) passed. Local and hosted artifact details are in the [2026-11-29 published release report](PROJECT_STATUS_REPORT_2026-11-29.md).

## 1.0.0.13 — stable release (2026-11-29)

- Desktop Home hero lookup checks provider details for a supplied backdrop before metadata-service enrichment and then merges enriched title/artwork details. It preloads the selected and next two hero backdrops, keeps a bounded persistent metadata cache, preserves good artwork when a refresh misses, and uses a blurred poster only when no backdrop is available. New artwork can take time on the first visit; the desktop Help & Manual explains the loading and fallback behavior.
- Android Home featured cards show available title logos, metadata and synopsis while details load. Home poster captions align media type, year and rating; stars are gold and provider attribution is removed. Android Home View All pages use balanced gutters without changing card size or column count.
- Android phone and TV title pages use matching logos with text fallback, the phone Home list uses the approved centered labels, and Home rail loading remains silent while more titles load.

Published as [`v1.0.0.13`](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.13). GitHub Actions passed the main-branch CI and full release workflow, which rebuilt, verified, and uploaded the Windows installer, portable ZIP, and both Android APK names. The exact local APK was also installed and smoke-checked on the phone and TV AVDs. Local and published asset sizes and SHA-256 values are recorded separately in the [2026-11-29 published release report](PROJECT_STATUS_REPORT_2026-11-29.md).

Earlier Android-only local build records follow; they describe prior APK builds and device installs, not the coordinated package above.

Earlier local build (2026-11-29; silent Home rail pagination): `:app:assembleRelease` succeeded at unchanged `1.0.0.13` / code `100000013`. APK SHA-256 is `20382D7351AC42E3C072B1B200BA5245E47310E3BBA4B129690BB69E231E5E52` (71,470,941 bytes). Replaced the app in place on the connected Huawei phone, Pixel phone AVD, and TV AVD; app data was preserved. No unit tests were run. No desktop changes, version bump, commit, tag, GitHub publication, or release.

Previous local build (2026-11-29; title-page and View All attribution update): `:app:assembleRelease` succeeded at unchanged `1.0.0.13` / code `100000013`. APK SHA-256 was `A458AC120F8E88B94787EE10F7F14E7A95EA2CA762E8CCB6B289831165400312`. Replaced the app in place on the connected Huawei phone, Pixel phone AVD, and TV AVD; app data was preserved. No unit tests were run. No desktop changes, version bump, commit, tag, GitHub publication, or release.

Previous local build (2026-11-28): `:app:assembleRelease` succeeded at the unchanged `1.0.0.13` / code `100000013`. APK SHA-256 is `876F10F7442DD49E71BFE8A0C8DB566B209F8B2C27A962CFB5C15DDAEFE6D7DD` (71,470,929 bytes), installed on the Pixel phone AVD and connected Huawei nova 9 SE; the TV AVD retains its prior local build because this change is phone-only. The phone AVD screenshot verifies all six list categories are centered, including Planned and Completed. The 216-test unit suite passed before the latest Home and title-page UI changes and was not rerun. No desktop changes, version bump, commit, tag, GitHub publication, or release.

Earlier acceptance evidence (2026-11-28): `:app:testDebugUnitTest` passed 216 tests and `:app:assembleRelease` succeeded. The local APK SHA-256 is `C55540E1A99FD2CF610B76285F8645A4BC17FA3C25B8C88E59CDAFD326A3473E` (71,454,554 bytes), installed on the TV and Pixel phone AVDs at `1.0.0.13` / code `100000013`. Pixel AVD acceptance passed the direct-MP4 preview lifecycle (`0:07` → `0:21`, cleared on release), hidden-control double-tap rewind/advance (about 10 seconds each), PiP seek/play/pause and exit, transfer cancellation cleanup, and Jellyfin fixture playback UI. TV MobLand S1E10 recap was allowed to continue without seeking; TalkBack exposed the Continue Watching sheet actions with their labels. The TV picker resolves only to Android's `DocumentsStub`, and live-stream recovery still needs a suitable provider stream for interruption testing; **both checks remain unverified non-blocking follow-ups and neither blocks release**. The connected USB phone was not tested or modified. No desktop changes: desktop remains `1.0.0.12`; Jellyfin, casting, and Zoom remain deferred. No version bump, commit, tag, GitHub publication, or release was made.

On 2026-11-25, the final `:app:assembleRelease` and `:app:testDebugUnitTest` runs succeeded after the shared Home hero artwork repair; the final unit report lists 180 tests with zero failures, errors, or skips. The final APK was installed on the TV emulator with StreamPlay active; manual hero selection showed neutral artwork while the backdrop loaded, then the selected background, without a poster flash. The final APK was also installed and launched on the phone emulator, where **Automatic picture-in-picture** is visible and **On**. Phone Home hero runtime verification remains pending because StreamPlay is disabled on the phone test profile; attempting to enable it made ADB unresponsive until emulator restart, and it remained disabled afterward. The candidate remains unpublished; desktop code is unchanged, and no GitHub publication, commit, tag, or release was made.

On 2026-11-26, the batched `:app:assembleRelease` and `:app:testDebugUnitTest` run succeeded again (180 tests; zero failures, errors, or skips), and the updated APK was installed on the TV emulator. Targeted MobLand playback checks confirmed text-only **Restart** and **Next episode** actions, E8→E9 advance, Restart keeping E9 active when a following episode lookup was still pending, and Skip recap seeking to 1:05. The TV series page shows season and episode download icons centered in their gray rectangles. Broader TV, Android-wide, and phone acceptance remains open as listed in the feature TODO.

On 2026-11-27, the same `1.0.0.13` candidate was rebuilt and installed on the TV emulator without a version bump. Runtime acceptance verified D-pad access to player actions and settings, 10-second seeking, the final-minute manual Next prompt, natural-completion Auto Next, a movie's no-next state, and title-page trailer placement/focus. Memory was sampled during playback; no app ANR or fatal error was observed. On the USB-connected JLN-LX1, movie and series pages opened from Search/Continue Watching showed poster art before switching to landscape artwork as details arrived; a movie opened from Home showed neutral art before the backdrop appeared. After StreamPlay became available, the Home feed loaded; a manual carousel change showed landscape art without a poster flash in the immediate capture. No desktop code changed; the candidate remains local and unpublished.

The final grouped Android candidate was rebuilt after fixing the phone artwork transition and cold installed-plugin metadata index. `:app:testDebugUnitTest` passed 187 tests with zero failures, errors, or skips; `:app:assembleRelease` succeeded, and the resulting APK (SHA-256 `7461B00A8A01FB777DB1BBE771CC3F47FC7DDA69221CCBC4BD2D3177B6A2BE3A`) was installed on both the TV emulator and USB-connected JLN-LX1 phone. Phone Home and Search now retain neutral artwork until the preferred backdrop resolves. Phone Quick Search, Continue Watching actions, episode Resume target, trailer playback, and PiP entry/dismissal were also checked. PiP play/pause and seek actions remain unverified. An HLS seek displayed the target-time readout without a thumbnail, matching the unsupported-source fallback; direct MP4 thumbnail preview remains unverified. A distinct connected-phone provider check returned MobLand from StreamPlay and started the `Vidlink · video/mp4` stream in Orbit Player; saved source/quality preference and fallback checks remain open. TV Home search and clear-during-request behavior passed. Further device checks remain in the feature TODO. Desktop remains `1.0.0.12` with no code changes; no commit, tag, GitHub publication, or release was made.

Latest local rebuild on 2026-11-27: `:app:testDebugUnitTest` passed 190 tests with zero failures, errors, or skips, and `:app:assembleRelease` succeeded. The `.13` version was not bumped. The new APK SHA-256 is `8FFF7B70D1C0BD8D087D5C3D6CC0EF817CB926644A6C31220F77A3D1ACCC72E8`; it was installed on the TV emulator, Pixel 6 phone AVD, and USB-connected phone. Phone Home/title bottom fades now match TV's subtle 8%-edge fade, with horizontal scrims unchanged. The phone AVD has no enabled providers, so provider-art runtime comparison remains open. Profile-scope guards and late source-preference handling are covered by focused unit tests; runtime profile anomaly and competing-link preference behavior remain open. Player Zoom is deferred. StreamplayForAuras v719 replacement remains blocked pending a reachable HTTP(S) repository. Desktop remains `1.0.0.12` with no code changes; no commit, tag, publication, or release was made.

### Android TV

- Normalize typography across non-Home TV pages, including Downloads and Settings, with fluid page-title, heading, body, supporting, metadata, and action sizes. Home and phone sizing stay unchanged.
- Match the TV episode preview columns in height, use square-corner artwork, and show available rating/runtime/air-date metadata between the episode title and synopsis with more spacious type and a gold rating star while keeping actions remote-accessible.
- Show six Home posters across with larger readable captions, simplify the Home header, and improve remote focus visibility for Home controls and list/category selectors.
- Normalize Android TV navigation-rail sizing across destinations so items such as Downloads keep consistent sizing and remain readable.
- Use Home's separate artwork and caption layout for TV Similar Titles. Use teal focus underlines on episode artwork and Similar Titles, red below cast captions and on actor-filmography artwork; keep the selected episode cue separate from D-pad focus.
- Keep TV Similar Titles on one line and use responsive text roles for title-page sections, subtitles, and cast. Phone typography remains a separate follow-up in the feature todo.
- Close the TV title-page hero-to-supporting-section gap to 8dp when no body content intervenes; retain a 12dp gap after episode content.
- Keep the TV hero image's left text scrim and replace the full-width dark bottom fade with a subtle narrow edge fade on Home and title pages. Phone fade review is tracked in the feature todo.
- Refine the Home hero carousel with aligned controls and 30-second auto-advance that pauses while focused or while the app window is unfocused; update the hero in place and wrap to the first item.
- Improve TV hero and title-page artwork presentation. Size title-page artwork responsively, replace repeated movie/series title text with the provider logo when it loads successfully, retain the text fallback, and add space below the provider line to lower the logo-through-actions group.

### Android phone and TV

- Add profile-scoped **Resume/Play** actions to movie and series title pages. Resume the saved episode, advance to the next playable episode at 90% completion, and offer **Start Over** from a long press without jumping to S1E1.
- Keep the episode card caption on the current Play/Resume target. Watched, unwatched, and watched-through actions update the target while preserving a manually selected playable episode.
- Add breathing room below Home poster captions. Phone captions were checked for spacing and first-letter visibility.
- Remove the duplicate movie runtime/“Feature presentation” line and the pre-play source-check prompt from title pages. Phone artwork transitions were checked; remaining layout, typography, and accessibility review is tracked in the feature todo.
- Remove the initial “Choose an episode…” prompt and “Choose a season…” helper text while retaining the season selector.

### Android shared features

- Add profile-scoped Continue Watching actions for Resume, Details, Remove, and confirmed Clear All; removal preserves saved titles, favorites, and watched status.
- Add provider-scoped Home quick search with stale-callback protection, plus up to 10 profile-scoped recent queries on Search.
- Add user-started installed-plugin update checks, individual updates, and sequential Update all with per-plugin results.
- Add consistent provider-aware labels in pre-play and in-player source lists, plus a saved source/quality preference while preserving manual selection and fallbacks.
- Add bounded transient recovery for live streams and manual opening/ending discovery through IntroDB/AniSkip with validated identifiers and intervals.
- Add a persistent queued Next episode action to the TV player while preserving the final-minute prompt and natural-completion Auto Next behavior.
- Use text-only TV Restart and Next episode actions with the shared rectangular teal focus state; cancel an unresolved Next lookup when Restart is pressed. Center TV season and per-episode download icons in their existing rectangular controls; the phone download control remains unchanged.
- Add the explicit **Watch trailer** action after Play, with bounded provider resolution and ephemeral playback that does not update title progress or history. TV placement and focus have been verified.
- Add phone-only optional automatic PiP with a direct PiP action and setting, plus play/pause and 10-second seek actions. Add left/right double-tap seeking and a seek-time/frame preview for supported headerless direct MP4 sources; other streams retain time-only seeking. TV controls remain unchanged.
- Keep neutral Home artwork visible while the selected title's direct or details-backed backdrop is loading; reveal its poster only when no backdrop is available or resolution fails. TV transition is verified. On the physical phone, movie and series title pages were seen switching from poster to landscape artwork as details arrived; the Home hero remains unverified because the provider Home feed timed out during the check.

This coordinated release includes Android and desktop changes. Desktop Home hero metadata/artwork caching is summarized above; Android source implementation and remaining device follow-ups are tracked in the [Android feature gap register](ANDROID_FEATURE_GAP_REGISTER.md).

## 1.0.0.12 — 2026-11-23

### Stable release

- Make Android Home shelf pagination scroll-driven: mounting a rail no longer triggers adjacent-poster prefetch or an automatic next-page request. Horizontal scrolling into the final seven adapter items requests the next page, including in RTL layouts.
- Use provider background artwork on Android Home hero cards when the selected title's details supply it; load details only for the active hero. The poster remains a fallback when no usable backdrop is available or loading fails.
- No desktop code changes are included in this release.

## 1.0.0.11 — 2026-11-23

### Stable release

- Prefetch up to two adjacent posters on visible Home provider shelves, using the shared artwork cache and a bounded request queue.
- Open a selected title's details immediately from a Home shelf's **View all** page by dismissing the expanded shelf first.

## 1.0.0.10 — 2026-11-23

### Stable release

- Add episode artwork, synopsis, and teal separators to the Android episode long-press sheet. Keep the existing episode title and actions, and use nested scrolling so sheet gestures and page swipes do not compete.
- Add safe-area padding to the Android launcher and splash marks so device icon masks do not crop the logo.
- Preserve provider-returned results without an arbitrary link-count ceiling. Keep chooser pagination as a presentation detail and isolate malformed add-on entries so one bad item does not discard valid siblings.
- Improve playback request handling for declared media types, provider headers, subtitle metadata, and cross-origin redirects.
- Refresh desktop playback progress and seeking state reliably while retaining the current player controls.
- Keep plugins with the same manifest identity aligned across loader, installed list, uninstall, and automatic update flows. Preserve the existing rollback path when a replacement fails.
- Update release packaging checks and workflows for the Windows installer, portable package, Android Release APK, and source archive from the coordinated source tree.

## 1.0.0.06 — 2026-10-29

### Stable release

- Improve Android TV focus and scrolling across Explore and Catalog, make watchlists easier to navigate, correct actor and voice-actor focus and actions, and keep portrait posters portrait-shaped alongside 16:9 landscape artwork.
- Retry Android TV detail loads after provider plugins finish loading; bound provider link loads with per-provider timeouts while allowing caller cancellation to propagate.
- Secure desktop MPD XML parsing against external entities and route YouTube links by matching supported host names.
- Track desktop downloads by attempt generation, cancel active requests, and prevent superseded attempts from completing or updating the current task.
- Resolve Android version metadata from packed Git refs, make Maven Local opt-in, and default Windows setup to a per-user install with an elevation option.

## 1.0.0.05 — 2026-10-28

### Workspace version changes — publication not confirmed

- Put the latest resume item first in Android Explore on phone and TV, with other resume files above the current source. Keep poster titles off the artwork while retaining accessible names.
- Add the same resume block and six status-based Watchlists to Android Catalog on phone and TV while retaining provider browsing.
- Load provider details and episodes progressively on Android so the provider response appears before optional metadata enrichment; reject stale results when navigation or episode selection changes.
- Publish resume items to Android TV's system Watch Next area and a **Popular Content** launcher row from the selected provider, using landscape provider art when available and a full-poster wide fallback otherwise.
- Keep long, multi-season Cast queues moving beyond the first metadata window while retaining poster request headers only on the device.
- Persist a stable identity for each local profile so renames and avatar edits do not detach resume or Cast state; reject delayed queue appends after a profile switch.
- Keep Cast session checks on Android's main thread and bound the per-profile poster-header cache.
- Preserve TV profile focus after saving newly created profile identity.
- Prevent delayed Android TV resume updates from restoring cards after a newer source or profile state has replaced them.
- Publish desktop Explore catalogs progressively, retry only failed add-ons, and keep late results from removed sources or earlier profiles from replacing current content.
- Improve desktop metadata identity resolution and cache reuse, and prepare the next episode's stream lookup in the background with cancellation and timeout handling.
- Keep desktop segmented downloads tied to a validated response and make local-stream proxy recovery and subtitle extraction cancellation safer.
- Add local performance diagnostics for metadata, source lookup, first frame, buffering, and recovery using allowlisted timing fields without titles or stream URLs.

## 1.0.0.03 — 2026-10-27

### Workspace version changes — publication not confirmed

- Bring Android TV Explore closer to the phone experience with source selection, searchable provider lists, resume progress, discovery shelves, retry and paging actions, and Help.
- Route TV catalog browsing to Orbit's Auras catalog screen and preserve hidden poster title text with accessible labels and D-pad focus.
- Add a D-pad accessible **Open local video** action to TV downloads and connect it to the existing local file picker.

## 1.0.0.02 — 2026-10-18

### Workspace version changes — publication not confirmed

- Show actionable Android library errors, let catalog requests retry the selected source, and ensure subtitle searches finish loading with useful empty or error results.
- Connect Orbit to the VLC process it launches through a private loopback Remote Control session, adding pause, resume, and seek controls plus playback position and duration status for watch-progress tracking.
- Expand fixture coverage for HLS rewriting of relative URLs, keys and maps, byte ranges, query strings, and live and VOD playlists.
- Restore keyboard focus and accessible names for player controls, with keyboard interaction for buttons, sliders, overlays, and the context menu.

## 1.0.0.01 — 2026-10-15

### Workspace version changes — publication not confirmed

- Separate search into **Titles** and **People** scopes on Android and Windows so results are not mixed; normalize people queries and require at least two characters.
- Route Android startup updates through the digest-verifying updater, compare release versions numerically, and recognize Orbit's APK asset.
- Point the Windows updater at Auras Orbit releases and offer updates only when a matching Windows package is published.
- Keep startup usable when update checks fail, and open the release page for desktop app updates.

## 1.0.0.00 — 2026-10-10

### Stable release

- First stable release of Auras Orbit for Windows desktop and Android.
