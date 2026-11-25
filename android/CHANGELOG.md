# Changelog

## Unreleased — local workspace changes

- Normalize typography across non-Home TV pages, including Downloads and Settings, with fluid page-title, heading, body, supporting, metadata, and action sizes. Home and phone sizing stay unchanged.
- Add profile-scoped **Resume/Play** actions to movie and series title pages. Resume the saved episode, advance to the next playable episode at 90% completion, and offer **Start Over** from a long press without jumping to S1E1.
- Keep the episode card caption on the current Play/Resume target. Watched, unwatched, and watched-through actions update the target while preserving a manually selected playable episode.
- Match the TV episode preview columns in height, use square-corner artwork, and show available rating/runtime/air-date metadata between the episode title and synopsis with more spacious type and a gold rating star while keeping actions remote-accessible.
- Show six Home posters across on TV with larger readable captions, simplify the Home header, and improve remote focus visibility for Home controls and list/category selectors.
- Normalize TV navigation-rail sizing across destinations so items such as Downloads keep consistent sizing and remain readable.
- Use Home's separate artwork and caption layout for TV Similar Titles. Use teal focus underlines on episode artwork and Similar Titles, red below cast captions and on actor-filmography artwork; keep the selected episode cue separate from D-pad focus.
- Refine the TV Home hero carousel with aligned controls and 30-second auto-advance that pauses while focused or while the app window is unfocused; update the hero in place and wrap to the first item.
- Improve TV hero and title-page artwork presentation. Size title-page artwork responsively, replace repeated movie/series title text with the provider logo when it loads successfully, retain the text fallback, and add space below the provider line to lower the logo-through-actions group.
- Add breathing room below Home poster captions on phone and TV; phone visual follow-up remains pending.
- Remove the duplicate movie runtime/“Feature presentation” line and the pre-play source-check prompt from title pages. Phone visual follow-up is tracked in the feature todo.
- Keep TV Similar Titles on one line and use responsive text roles for title-page sections, subtitles, and cast. Phone typography remains a separate follow-up in the feature todo.
- Close the TV title-page hero-to-supporting-section gap to 8dp when no body content intervenes; retain a 12dp gap after episode content.
- Keep the TV hero image's left text scrim and replace the full-width dark bottom fade with a subtle narrow edge fade on Home and title pages. Phone fade review is tracked in the feature todo.

These local entries are unpublished, do not assign a release version, and include no desktop changes.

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
