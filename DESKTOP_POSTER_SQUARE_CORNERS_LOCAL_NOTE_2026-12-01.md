# Local change note: desktop poster corners

Date: 2026-12-01

## Current status

The desktop-only square-corner change is active locally for review. Artwork, card clipping, hover shadow, and teal hover outline use rectangular geometry. Poster sizes, aspect ratios, crop behavior, labels, badges, colors, and hover behavior were left unchanged. The shared radius preference was not reset; it remains in use for Continue Watching/history cards.

## Changed source

- `desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/components/PosterCards.kt` — shared Home, category, search, details, and poster-editor cards.
- `desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/screens/library/components/BookmarkCard.kt` — Library/Saved cards, including the existing teal and missing-provider orange hover borders.
- `desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/explore/ui/ExploreScreen.kt` — Explore poster cards, including the parent clip that also clipped the artwork.

The keyboard-navigation fix added code to these same files. Do not restore the complete files from HEAD to revert only the square-corner change, because that would also remove keyboard behavior.

To revert only the square corners:

- In `PosterCards.kt`, restore the shape to `remember(style.roundingDp) { RoundedCornerShape(style.roundingDp.dp) }` and restore its `RoundedCornerShape` import.
- In `BookmarkCard.kt`, restore the `posterRoundingDp` state read and remembered `RoundedCornerShape` expression.
- In `ExploreScreen.kt`, change the poster shape back to `RoundedCornerShape(8.dp)`.

Leave the `desktopKeyboardAction` calls, focus requesters, row indices, and keyboard-navigation helper intact. No preference values or history-card corner code needs to be changed to revert the square-corner styling.

## Earlier reverted attempt

The first square-corner attempt was reverted at the user's request. Its review did not look square because the hover shadow/teal outline retained rounded geometry, and Explore used a separate renderer. The restored baseline was rebuilt and audited before this new scoped change.

## Build and package

- Desktop-only offline build and checks passed with `:desktop-app:spotlessCheck`, `:desktop-app:compileKotlin`, `:desktop-app:test`, and `:desktop-app:createDistributable`; 44 Gradle tasks succeeded. No Android build, installer build, GitHub check, or release was run.
- Three existing compiler warnings remain in `HomeHeroCarousel.kt`; the changed poster files compiled without warnings.
- Fresh review portable: `desktop-app/build/outputs/Auras-Orbit-Desktop-Poster-Square-Review-2026-12-01.zip`
- Archive verification read all 407 entries successfully and confirmed the desktop executable is present. Size: 276,103,518 bytes. SHA-256: `9CE0DFD67D706CCF389C14A3EBCD91B226865C8597BDE321260D748BFF27E13D`.
- Existing versioned portable ZIPs were left untouched. All work and review artifacts are local; nothing was published or sent to GitHub.

## Desktop keyboard navigation added locally

Date: 2026-12-01

- Added a shared focused-control helper with a visible teal focus cue, Enter/Space activation, semantic button activation, and directional focus movement.
- Home poster shelves, Continue Watching styles, the hero thumbnail strip, Search result rows, Explore poster cards, Library/Saved bookmark cards, and dock items use keyboard focus and activation. Home lazy rows scroll and focus off-screen items when moving Left/Right.
- On initial Home entry with the dock enabled, the selected Home dock item receives a one-shot focus request. The request is disabled after leaving Home; Search keeps its own text-field focus behavior.
- Pointer-based primary activation still focuses the poster/history card before calling the existing action. Secondary-click context-menu paths remain in place.
- Arrow handlers live on the focused controls; Search text-field key handling and the window-level shortcut handler were left in place.
- New shared source: `desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/components/DesktopKeyboardNavigation.kt`.
- Previous review portable: `desktop-app/build/outputs/Auras-Orbit-Desktop-Keyboard-Review-2026-12-02.zip` (409 entries, 313,018,975 bytes; SHA-256 `F5BF68710808A28869E267C89318E05B9028BC93DE85F7636D0D122554F0459A`). Superseded by the Home-entry portable below.
- Desktop `compileKotlin` and `createDistributable` passed offline for the Home-entry follow-up. No tests or runtime keyboard review were run; the fresh portable has not been opened.

## Home inward-arrow entry follow-up

Date: 2026-12-02

- The Home dock item routes its inward arrow into a Home-only focus-entry coordinator. Direction follows dock placement: Right from the left rail, Left from the right rail, Down from the top, and Up from the bottom/compact tabs.
- The coordinator focuses the first available Home focus target in feed composition order. When Upcoming Episodes is visible, it enters on its existing “Show week” TextButton with the shared teal focus cue. If that section is hidden or disposed, focus falls through to the first available Home poster/history row. Search does not receive the Home coordinator.
- Independent source audit found no remaining actionable issue in the coordinator entry and visibility behavior. Runtime keyboard behavior remains unverified.
- Fresh desktop portable: `desktop-app/build/outputs/Auras-Orbit-Desktop-Keyboard-Home-Entry-Review-2026-12-02.zip` (407 entries fully read, including the desktop executable and 8 legal files; 276,139,296 bytes; SHA-256 `B2CE87008AA084AFD39F34C12C7463140257EA10208BBC7F689BD3830F740024`). The Compose distributable was built offline into a separate output directory because the default image was in use; all work remains local.
- No Android build, emulator, tests, runtime keyboard check, GitHub action, or release was run for this follow-up.
## Desktop TMDB actor lookup fix

Date: 2026-12-02

- Replaced the invalid desktop built-in TMDB fallback with the existing Android public default key. The desktop user custom-key override remains first and continues to use the existing Integrations setting; no credential value is repeated in this note.
- Live `/search/person` probe using the Android public default returned HTTP 200 and included Gina Torres. The old desktop fallback returned HTTP 401/status 7.
- Desktop `:desktop-app:compileKotlin :desktop-app:test --offline` passed. Desktop `:desktop-app:createDistributable --offline` passed to an isolated output directory so the already-open desktop instance was untouched.
- Fresh desktop portable: `desktop-app/build/outputs/Auras-Orbit-Desktop-Tmdb-Actor-Review-2026-12-02.zip` (407 entries fully read, executable and 8 legal files included, 276,139,274 bytes; SHA-256 `9C25A2FAFAC11F26D9930D2CFC9B3ADAECF424CA48EAD8ACD6354BBDFFB27EC5`). Its packaged app JAR matches the fresh Gradle output.
- Local only. No GitHub action, Android build, or emulator was used.
- Packaged runtime check: opened the fresh portable, searched for TRINITY, clicked Gugu Mbatha-Raw in Cast & Crew, received a TMDB candidate, and opened her profile. The profile showed biography and 79 credits. The portable remains open at the actor profile for inspection.
- Android reference check: the Android TMDB key store supplies the valid built-in default and supports user custom-key replacement. A direct person-search request with that default returned Gina Torres; no Android build or emulator was used.

## Coordinated .15 release disposition

The desktop keyboard/focus updates, square-corner poster cards, and TMDB actor-search fallback change described here are included in the coordinated local `1.0.0.15` candidate. The dated portable review archives above remain review snapshots rather than release packages. The signed Android APK, Windows distributable/installer, final hashes, and verification state are recorded in the [2026-12-02 project status report](PROJECT_STATUS_REPORT_2026-12-02.md). The Hindmoviez source question remains pending and is tracked in [RESEARCH_CHECKLIST.md](RESEARCH_CHECKLIST.md); this desktop UI update does not change the StreamPlay resolver.
