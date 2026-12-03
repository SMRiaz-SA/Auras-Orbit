# Auras Orbit project status — 2026-12-02

## Local release candidate

Desktop and Android remain aligned on **1.0.0.15**; Android version code is **100000015**. This is a local, unpublished candidate. **1.0.0.14 remains the latest public release.** No version bump, GitHub query, push, tag, or publication was made. Dated .14 acceptance records remain historical evidence for the builds they identify.

The refreshed .15 packages contain the coordinated source state recorded at package time. Desktop includes the keyboard focus and activation work, square-corner poster cards, and TMDB actor-profile fallback key update. Android carries forward the previously accepted player, Continue Watching, Library/My Lists, saved-rating, card-action, phone playback-settings, and episode-artwork changes, plus the Extensions overview, Search layout, TV Sources and Continue Watching dialogs, TV player episode catalogue, and separate genre/classification row below title-page actions on phone and TV. The TV episode drawer uses compact fixed-size landscape rows, `S1 · E1` coordinates, text-safe focus underlines, episode-specific art only (no series-poster substitution), and bounded TMDB image requests. Its 200 dp panel minimizes blank space while keeping 170×96 dp stills intact. TV season buttons use `S00`, `S01`… labels; four 42 dp slots fit the row, and any additional focused tab scrolls fully into view. The final .15 APK was installed on `emulator-5554`; the episode art, player controls, sources/tracks, and remote navigation were reviewed. The Android keyboard dismissal fix is now included in the refreshed .15 APK and was checked on both phone and TV. The phone Sources dialog and Continue Watching sheet are unchanged. No Hindmoviez resolver change is included.

## Local build artifacts

All artifacts remain local under desktop-app/build/outputs/ and android/app/build/outputs/apk/release/. The generic and versioned .15 installer aliases are byte-identical.

| Artifact | Size | SHA-256 |
| --- | ---: | --- |
| Auras-Orbit-Setup.exe and Auras-Orbit-Setup-1.0.0.15.exe | 229,815,115 bytes | 51DFB0357D3823FD705ABD8D6857F570610179E02B7178E3EB2A1861C4538D0C |
| Auras-Orbit-Portable-1.0.0.15.zip | 276,139,305 bytes | AB878460FA0A3D177CBFAF7044E6D118A73812095F14A255B92F84389C301431 |
| `android/app/build/outputs/apk/release/app-release.apk` | 71,504,953 bytes | F2EFDF4A2538DC0708F5BCA753B70F20F5BB17626171767BCF1CC6E5EBD466E |
| Auras-Orbit-Source-1.0.0.15.zip | 94,617,704 bytes | 6D8A398B9F938BDB6EF722D663F0C1A1777291640F6EECA5D25ECD1648047C02 |

The refreshed source archive contains 3,075 entries and passed the official local release script's archive validation. It omits local status/research notes and contains no saved profiles, databases, credentials, or private app data. The prior .14 installer and versioned .14 APK/archives remain in place.

## Build and package checks

- The local release-version gate passed: root APP_VERSION and Android ORBIT_RELEASE_VERSION_NAME are 1.0.0.15; Android derives version code 100000015, above the legacy reference 1.0.0.06. The gate skipped querying published releases.
- The official local-deliverables script completed successfully. Desktop formatting, compilation, unit tests, native tests, native bridge build, and distribution checks passed (78 tasks; 5m 8s). Inno Setup 6.7.4 compiled the installer and the package inventory passed validation. Existing Desktop compiler warnings remain in HomeHeroCarousel.
- Spotless now excludes generated build-local output directories from Kotlin source formatting checks; the previous generated Compose class conflict is avoided. This affects build tooling only.
- Android assembleRelease completed successfully (54 tasks; 3m 17s). The release APK reports package com.auras.orbit, version 1.0.0.15 / code 100000015, and signer SHA-256 92647a8d29d7eeca8d51ba91344fe1eb46ac46bccb46d2a88be3998a9b39b344. The release check verified 16 KB alignment for four 64-bit native libraries and the APK ZIP layout. Android emitted existing deprecation/condition warnings. This packaging run did not run Android unit tests.
- The latest APK was reassembled and installed with `adb install -r` on TV emulator `emulator-5554`, preserving existing app data. It reports version `1.0.0.15` / code `100000015`. The phone emulator had a debug-signed Orbit install; a temporary copy of the same release build was signed with its existing debug key and updated in place, also preserving app data and reporting `.15` / `100000015`. The install-time episode-drawer inspection confirmed E2's TMDB still, the `S1 · E2` separator, reduced right-side whitespace, and active S1E2 playback. All four current tabs (`S00`–`S03`) fit without clipping; D-pad focus moved to S03 with the complete tab visible. The later search and Android-wide checks used these installs. TV was left on Home in `Settings_QA`; the phone was returned to `PlaybackCheck`. The earlier E35–E37 fallback observation remains historical evidence from a previous .15 APK.
- The focused Android rerun passed `:app:testDebugUnitTest` and `:app:assembleRelease`; JUnit reports 225 tests, zero failures, errors, or skips. The refreshed release APK is 71,504,953 bytes with SHA-256 `F2EFDF4A2538DC0708F5BCA753B70F20F5BB17626171767BCF1CC6E5EBD466E`.
- TV player D-pad review verified bottom-row traversal across Sources, CC, Tracks, Speed, Fit, and Subs; subtitle-delay increase/reset; Tracks Apply; Sources navigation from link pane through subtitles to **Apply & play**; Fit and Speed cycling; episode-season tabs S00–S03; episode selection; Next; Replay; drawer close via X and Back; and restoration of player focus. A Back regression that previously closed both the drawer and player was fixed and retested. Skip intro appeared briefly during the resumed episode, but remote focus/activation of that one control was not verified.
- Home quick search and the Search page returned StreamPlay results for `Iron Man` on phone and TV. For both routes on both devices, `dumpsys input_method` changed from `mInputShown=true` before submission to `false` afterward, and the result cards remained visible. Repeated TV D-pad Down events moved through the underlying filters/results after the IME closed. The phone's `SearchAuditTmp` profile was used for provider checks, then `PlaybackCheck` was restored. Library and Favorites empty states, Downloads, and Settings/Extensions loaded on both devices. Opening Play launched Orbit Player on both, but the sampled StreamPlay source failed and Orbit kept trying the next source at `0:00`; successful playback remains unverified by this pass. The test-created Iron Man Continue Watching progress was removed on both profiles after inspection.
- No app data/cache was cleared. No GitHub release/API query, push, tag, or publication was performed.

## Search keyboard fix

The fix hides the soft keyboard from both submit handlers in `OrbitShellActivity.java`. Phone and TV checks confirmed that Search and Home quick search close the IME after Search/Enter, keep the submitted query and provider results visible, and allow the TV remote to continue into the page. Before the fix, the same TV paths left Gboard open. The official Phisher Repo and StreamPlay v719 remain installed on the phone, enabled for `SearchAuditTmp`; `PlaybackCheck` was restored and has no Home sources selected.
## Hindmoviez follow-up

HindiMoviez/Hindmoviez remains a pending source investigation after the desktop update. Check the official StreamPlay and StreamPlay-for-Auras plugin paths, reproduce on updated desktop and Android independently, and capture plugin versions/hashes plus redacted diagnostics. Do not count another working StreamPlay source as evidence that the Hindmoviez path works. The desktop `.15` UI changes do not alter the resolver.

## Worktree

The search keyboard fix and its changelog/status updates are committed locally alongside the existing .15 work. The Auras Orbit repository and the inspected local CloudStream/StreamPlay research repositories are clean. No other repositories were changed. No GitHub push or tag was created.
