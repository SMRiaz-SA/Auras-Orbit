# Changelog

## Unreleased — local workspace changes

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
- Add breathing room below Home poster captions. Phone visual follow-up remains pending.
- Remove the duplicate movie runtime/“Feature presentation” line and the pre-play source-check prompt from title pages. Phone visual follow-up is tracked in the feature todo.
- Remove the initial “Choose an episode…” prompt and “Choose a season…” helper text while retaining the season selector.

No desktop changes are included in this local work. These entries are unpublished and do not assign a release version.

## 1.0.0.12 — 2026-11-23

### Stable release

- Make Android Home shelf pagination scroll-driven: mounting a rail no longer triggers adjacent-poster prefetch or an automatic next-page request. Horizontal scrolling into the final seven adapter items requests the next page, including in RTL layouts.
- Use provider background artwork on Android Home hero cards when the selected title's details supply it; load details only for the active hero and keep the poster visible underneath as a fallback.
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
