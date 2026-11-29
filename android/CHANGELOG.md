# Changelog

## 1.0.0.14 — stable Android release (2026-11-29)

- **TV only:** fixed inconsistent poster widths across Home provider rails. Six visible cards now share a consistent width, including Home rails without pagination state. This is the only functional fix in the release; phone and desktop functionality are unchanged.

Published under tag [`v1.0.0.14`](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.14). The signed local APK passed package/version, signer, and 16 KB native-library alignment checks. The complete Android unit suite passed; the TV emulator confirmed equal widths on two Home provider rails and working horizontal D-pad focus/scroll. CI run [97](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/46310391457) and Build and Release run [25](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/46310776355) passed. See the [local status report](../PROJECT_STATUS_REPORT_2026-11-29.md) for published artifact hashes.

## 1.0.0.13 — stable Android release (2026-11-29)

- On Android phone and TV Home, featured cards use the title logo when available with the title text as fallback, followed by media type/year, rating, runtime, and synopsis. Rating stars are gold on featured cards and poster captions. Orbit preloads missing metadata for up to two upcoming featured cards across the combined provider list, using a compact profile/provider-scoped memory cache and retaining the asynchronous details fallback.
- Home poster captions on phone and TV place the media type at left, the year at center, and the rating at the right; rating stars are gold and visible provider attribution is removed. Year appears when the provider's Home feed item supplies it.
- On phone and TV full title pages, use a matching title logo in the hero title slot for movies, series, and other title types, with the title text as fallback. Phone no longer repeats the logo below its metadata strip. Home caption separators use small, vertically centered teal dots.
- On phone Home, remove the “My Lists” label, rename “Plan to Watch” to “Planned,” and center the six category items across the available row so Completed remains visible. TV keeps its label and layout.
- Move the Home hero logo and its text-title fallback upward together on TV and phone. Hide provider and media-kind labels on movie title pages; show only an available series status. Remove provider attribution from Home View All headings and spoken card labels while retaining the existing type/year/rating captions.
- Keep Home rail pagination silent while more titles load; retry messaging remains available after a failed request.

Published under tag [`v1.0.0.13`](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.13). Android `:app:testDebugUnitTest` passed 223 tests with zero failures, errors, or skips. The exact local APK passed signer, package/version, and 16 KB native-library alignment verification and was installed on the phone and TV AVDs for a launch/Home smoke check. GitHub Actions rebuilt and verified the hosted release APKs; local and published APK hashes are recorded separately in the [release status report](../PROJECT_STATUS_REPORT_2026-11-29.md). Coordinated desktop changes are in the repository-root [changelog](../CHANGELOG.md).

Earlier local build (2026-11-29; silent Home rail pagination): `:app:assembleRelease` succeeded at unchanged `1.0.0.13` / code `100000013`. APK SHA-256 was `20382D7351AC42E3C072B1B200BA5245E47310E3BBA4B129690BB69E231E5E52` (71,470,941 bytes). Replaced the app in place on the connected Huawei phone, Pixel phone AVD, and TV AVD; app data was preserved. No unit tests were run. No desktop changes, version bump, commit, tag, GitHub publication, or release.

Previous local build (2026-11-29; title-page and View All attribution update): `:app:assembleRelease` succeeded at unchanged `1.0.0.13` / code `100000013`. APK SHA-256 was `A458AC120F8E88B94787EE10F7F14E7A95EA2CA762E8CCB6B289831165400312`. Replaced the app in place on the connected Huawei phone, Pixel phone AVD, and TV AVD; app data was preserved. No unit tests were run. No desktop changes, version bump, commit, tag, GitHub publication, or release.

Previous local build (2026-11-28): `:app:assembleRelease` succeeded at the unchanged `1.0.0.13` / code `100000013`. APK SHA-256 is `876F10F7442DD49E71BFE8A0C8DB566B209F8B2C27A962CFB5C15DDAEFE6D7DD` (71,470,929 bytes), installed on the Pixel phone AVD and connected Huawei nova 9 SE; the TV AVD retains its prior local build because this change is phone-only. The phone AVD screenshot verifies all six list categories are centered, including Planned and Completed. The 216-test unit suite passed before the latest Home and title-page UI changes and was not rerun. No desktop changes, version bump, commit, tag, GitHub publication, or release.

Earlier acceptance evidence (2026-11-28): `:app:testDebugUnitTest` passed 216 tests and `:app:assembleRelease` succeeded. APK SHA-256: `C55540E1A99FD2CF610B76285F8645A4BC17FA3C25B8C88E59CDAFD326A3473E` (71,454,554 bytes). Installed on the TV and Pixel phone AVDs at `1.0.0.13` / code `100000013`, with no version bump. Pixel AVD checks passed direct-MP4 preview display/cleanup, hidden-control double-tap rewind/advance, PiP seek/play/pause and exit, blocked-transfer cancellation cleanup, and the Jellyfin fixture playback UI. TV S1E10 recap was declined by leaving the skip unselected; playback continued naturally. TalkBack exposed Continue Watching sheet actions with matching labels. The TV file picker resolves only to Android's `DocumentsStub`; runtime live recovery still needs an appropriate provider stream. **These two checks remain unverified, non-blocking follow-ups; neither blocks release.** The connected USB phone was not tested or modified. See `V1.0.0.13_FEATURE_GAP_TODO.md` for details. No desktop changes; desktop remains `1.0.0.12`. Jellyfin, casting, and Zoom remain deferred. No commit, tag, GitHub publication, or release was made.

Final local Android build and device evidence (2026-11-27): `:app:assembleRelease` and `:app:testDebugUnitTest` succeeded; 187 unit tests passed with zero failures, errors, or skips. The unchanged `1.0.0.13` APK was installed on the TV emulator and the USB phone. Its SHA-256 is `7461B00A8A01FB777DB1BBE771CC3F47FC7DDA69221CCBC4BD2D3177B6A2BE3A`. A distinct phone provider check returned MobLand from StreamPlay and started a `Vidlink · video/mp4` stream in Orbit Player. PiP entry and dismissal were observed. The PiP action controls did not yield a confirmed play/pause or seek change in this pass. Scrubbing an HLS stream showed the target-time readout without a frame, matching the unsupported-source fallback; direct MP4 thumbnail preview remains unverified. Remaining runtime checks are listed in `V1.0.0.13_FEATURE_GAP_TODO.md`. No desktop code changed; this candidate remains unpublished.

Latest grouped local rebuild later on 2026-11-27 supersedes that APK: 190 unit tests passed, `:app:assembleRelease` succeeded, and SHA-256 is `8FFF7B70D1C0BD8D087D5C3D6CC0EF817CB926644A6C31220F77A3D1ACCC72E8`. The same `1.0.0.13` version was installed on the TV emulator, Pixel 6 phone AVD, and USB-connected JLN-LX1. Phone Home and title-page bottom fades now match TV's subtle 8%-edge fade; left-side text scrims are unchanged. The AVD has zero enabled providers, so provider-art appearance was not verified there. Profile-scope and saved source-preference helper tests passed, while runtime acceptance remains open. StreamplayForAuras v719 replacement is blocked pending a reachable HTTP(S) repository. No desktop code changed; this candidate remains unpublished.

Added an app-native local `.cs3` update path to replace a previously installed plugin when its repository endpoint cannot serve the package. The flow requires the original registered repository and exact installed plugin identity, accepts only a matching plugin class/name at a higher manifest version, stages and validates the archive, and uses the same rollback-aware package transaction. Profile enablement is preserved; active plugin cleanup/reload follows the existing update lifecycle. Device acceptance was pending when this local-build entry was written; the change is included in the coordinated release.

- Normalize typography across non-Home TV pages, including Downloads and Settings, with fluid page-title, heading, body, supporting, metadata, and action sizes. Home and phone sizing stay unchanged.
- Add profile-scoped **Resume/Play** actions to movie and series title pages. Resume the saved episode, advance to the next playable episode at 90% completion, and offer **Start Over** from a long press without jumping to S1E1.
- Keep the episode card caption on the current Play/Resume target. Watched, unwatched, and watched-through actions update the target while preserving a manually selected playable episode.
- Match the TV episode preview columns in height, use square-corner artwork, and show available rating/runtime/air-date metadata between the episode title and synopsis with more spacious type and a gold rating star while keeping actions remote-accessible.
- Show six Home posters across on TV with larger readable captions, simplify the Home header, and improve remote focus visibility for Home controls and list/category selectors.
- Normalize TV navigation-rail sizing across destinations so items such as Downloads keep consistent sizing and remain readable.
- Use Home's separate artwork and caption layout for TV Similar Titles. Use teal focus underlines on episode artwork and Similar Titles, red below cast captions and on actor-filmography artwork; keep the selected episode cue separate from D-pad focus.
- Refine the TV Home hero carousel with aligned controls and 30-second auto-advance that pauses while focused or while the app window is unfocused; update the hero in place and wrap to the first item.
- Improve TV hero and title-page artwork presentation. Size title-page artwork responsively, replace repeated movie/series title text with the provider logo when it loads successfully, retain the text fallback, and add space below the provider line to lower the logo-through-actions group.
- Add breathing room below Home poster captions on phone and TV; phone Home captions were checked for inset and first-letter clipping.
- Remove the duplicate movie runtime/“Feature presentation” line and the pre-play source-check prompt from title pages. Phone artwork transitions were checked; remaining layout, typography, and accessibility checks are tracked in the feature todo.
- Keep TV Similar Titles on one line and use responsive text roles for title-page sections, subtitles, and cast. Phone typography remains a separate follow-up in the feature todo.
- Close the TV title-page hero-to-supporting-section gap to 8dp when no body content intervenes; retain a 12dp gap after episode content.
- Keep the TV hero image's left text scrim and replace the full-width dark bottom fade with a subtle narrow edge fade on Home and title pages. Phone fade review is tracked in the feature todo.

This file records Android-specific changes. Coordinated desktop changes are recorded in the repository-root changelog. Historical local-build notes below describe the state at the time each build was recorded; the current stable release is `1.0.0.13`.

## 1.0.0.12 — 2026-11-23

### Stable release

- Make Home shelf pagination scroll-driven: mounting a rail no longer triggers adjacent-poster prefetch or an automatic next-page request. Horizontal scrolling into the final seven adapter items requests the next page, including in RTL layouts.
- Use provider background artwork on Home hero cards when the selected title's details supply it; load details only for the active hero and keep the poster visible underneath as a fallback.
- No desktop code changes are included in this release.

## 1.0.0.11 — 2026-11-23

- Prefetch up to two adjacent posters on visible Home provider shelves, using the shared artwork cache and a bounded request queue.
- Open a selected title's details immediately from a Home shelf's **View all** page by dismissing the expanded shelf first.

## 1.0.0.10 — 2026-11-23

- Add episode artwork and synopsis to the long-press sheet while retaining its title and actions. Separate the sheet sections with teal dividers and use nested scrolling to keep touch gestures distinct.
- Add safe-area padding to the phone launcher icon and Android 12 splash mark to prevent logo cropping.
- Preserve provider and add-on stream results without an arbitrary item-count limit. Handle malformed Stremio entries individually, map declared media types, and retain valid playback and subtitle request metadata.
- Keep the existing profile subtitle controls and selection behavior while improving subtitle data handling at provider boundaries.
- Replace misleading Appearance and language placeholders with accurate status. Wire the Settings download-folder, storage usage, and active-profile actions to their existing Android screens.
- Keep automatic Android backup off by design and direct users to the encrypted `.orbitlib` archive.

## 1.0.0.09 — TMDB API key controls

- Added About settings to view the app-default public TMDB v3 key, enter a personal 32-character key after validating it against TMDB, and restore the app default. The personal key is stored locally and is not required for users who keep the default.

## 1.0.0.08 — local phone acceptance passed; unpublished

- Added profile-scoped subtitle defaults: automatic selection follows the device language, `None` disables automatic selection, and explicit language tags are supported. Profile-scoped appearance settings cover text size, color, background, and outline.
- Added link-specific selection of embedded and provider-reported subtitles, local document loading for VTT/SRT/TTML/XML/SSA/ASS, and online search/resource loading through OpenSubtitles, Addic7ed, SubDL, and SubSource. The CC control toggles the selected track.
- Added session-only subtitle timing adjustment in 250 ms steps, bounded to ±10 seconds. Source reloads preserve playback position and use the configured video/provider and subtitle-specific headers.
- Detect and parse provider-reported SubRip content even when the link labels it `text/vtt`; operator-observed StreamPlay phone acceptance confirmed visible captions and the in-player CC On/Off control on one title/link. No screenshot or raw device log is retained. The historical acceptance record remains in workspace-only evidence and is not included in the source archive.
- The 1.0.0.08 Release APK was assembled, signed with the established update-compatible certificate, aligned for 16 KB pages, and installed in place on the Huawei phone without clearing app data. Its local SHA-256 is `CCD195504974654BE3982B75240F8008887DBED7B2597F867B94EA67F09FC8E9`. This device check covers one StreamPlay title/link and is not a provider-wide playback campaign. The APK remains unpublished.
- Android app sources compile, and 14 focused helper JUnit tests passed when invoked directly. Gradle `:app:testDebugUnitTest` remains blocked by an existing unrelated Kotlin test type mismatch. Published `.06` to `.08` updater/data migration acceptance remains open.
