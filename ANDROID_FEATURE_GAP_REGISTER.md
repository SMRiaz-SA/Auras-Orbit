# Orbit Android feature gap register and acceptance history

> **Current status (2026-12-05):** Android [1.0.0.16](https://github.com/SMRiaz-SA/Auras-Orbit/releases/tag/v1.0.0.16) / version code 100000016 is the latest public release. Focused API 36 TV AVD suites pass for player tracks (including pause preservation after optional-audio failure), artwork/profile merge, HLS recovery, actor filmography, Home rails, back navigation, and incoming-request review. The two observed Android window leaks are fixed and covered by reruns. Debug and release lint have no active findings, with 12 dependency-version notices filtered by the lint baseline to retain the project's API 23 minimum. Upgrading the recommended Compose and Jackson versions would raise the minimum Android version above 23. Google TV launcher and Cast/media-shell diagnostics are platform messages, and Cast remains deferred. See the [2026-12-05 project status report](PROJECT_STATUS_REPORT_2026-12-05.md) for current results and limitations. The dated .15 and .14 acceptance records and older .13 checklist below are historical.

## Historical 1.0.0.15 local candidate — Android scope (2026-12-02)

The local candidate carries forward the Android playback, Continue Watching, Library/My Lists, saved-rating, and phone settings changes accepted against existing .14 builds on 2026-12-01. Their emulator evidence below remains tied to those .14 artifacts. The .15 package includes episode artwork refresh and fallback behavior: Edit display details can fetch stills from the saved, accepted TMDB series link; matching stills overlay provider episodes, relative provider poster paths are normalized, and cards fall back to series backdrop then poster when episode artwork is absent. This affects display metadata and does not replace or reorder provider playback episodes. The TV player episode drawer now receives stills matched by season/episode, and its full-width vertical cards copy the title page's 16:9 artwork and caption style with a consistent teal lower focus line. Still loading is lazy and bounded, with retained episode/series art and the Orbit mark as fallbacks. The .15 source also includes the Extensions overview and Search changes, TV Sources and Continue Watching dialogs, TV episode catalogue drawer separate from the capped Next queue, and separate scrollable genre/classification rows on phone and TV title pages. The refreshed APK builds successfully and is installed; these specific screens have not received runtime review. The coordinated desktop update is documented in the root [changelog](CHANGELOG.md) and local status report. No StreamPlay or Hindmoviez resolver change is included.

### Episode artwork — earlier 1.0.0.15 TV check (2026-12-02)

An earlier .15 Release APK (SHA-256 852EF360FC636D3CE5BA8E6C4C83B407EDDA53F7646E9BCFB96F392D2B182D8A), built for source snapshot bf2cc0e, was installed on emulator-5554. In Search → Dar-E-Nijaat, the saved TMDB link was visible and S1 E35, E36, and E37 showed the series-art fallback. This verifies fallback presentation on that earlier build for episodes without episode-specific images. The refreshed APK retains this fallback implementation, but it was not rechecked after rebuilding. This does not establish that refreshing TMDB supplies stills for those episodes or explain why episode-specific artwork is absent. Current APK identity is in the [2026-12-02 status report](PROJECT_STATUS_REPORT_2026-12-02.md).

### Built .15 Android UI changes — runtime review pending

The refreshed .15 APK includes the shared TV/phone CloudStream extensions overview cleanup and Search presentation; TV Sources retains its two-pane layout and pinned Apply & play action with a direct D-pad path. TV Continue Watching long press uses the compact Orbit-styled dialog with episode/progress context and both Cancel and remote Back dismissal. The TV player includes a season-filtered episode catalogue drawer separate from the capped Next queue, with current-episode focus, provider-backed selection, progress preservation, and bounded payload. Its vertically stacked, equal-width 16:9 cards reuse the title page's still/title/caption hierarchy and teal lower focus line; the drawer loads exact-match TMDB stills lazily and falls back to retained art. Phone and TV movie/series details show provider genre/classification chips in a separate horizontally scrollable row below the actions. The phone Sources dialog and Continue Watching sheet are unchanged. Build, package identity, and emulator Home launch are confirmed; screen-specific runtime acceptance remains open.
Hindmoviez remains a separate pending research check, including independent desktop and Android behavior. See the [research checklist](RESEARCH_CHECKLIST.md); no current release or emulator record establishes that Hindmoviez is fixed or working.

## Historical same-version Android follow-up — 1.0.0.14 (2026-12-01)

The accepted local Android source includes locator-aware, profile-scoped Continue Watching recovery; numeric sequential episode ordering with stale end-callback protection; Android TV player focus/layout updates and bottom-row Speed/Fit/subtitle-delay controls; and phone Playback settings that cycle Speed and Fit in place. At the time, these changes did not bump the app version or change desktop behavior; they are carried into the local `.15` candidate. The concise change summary is in the [Android changelog](android/CHANGELOG.md); the dated local project snapshot is in the [2026-12-01 status report](PROJECT_STATUS_REPORT_2026-12-01.md). Published artifact sizes and hashes remain in the [2026-11-29 release report](PROJECT_STATUS_REPORT_2026-11-29.md).

The same-version local Library follow-up now uses the Home poster width and 2:3 artwork across saved-title list grids, collection title grids, Recently saved, and Home My Lists. Captions sit below the artwork with media type, year when present, gold-star provider rating when available, and a progress-only status such as `0% Watched`; they omit raw source IDs and redundant list names. Provider ratings are stored as optional saved-title metadata and can be filled only from an exact provider/stable-ID match in Home feeds. Saved-title clicks reuse the same provider Details screen as Home and Search and return to the originating page. Top-right card menus remove a title from a list or collection; Recently saved offers a confirmed Remove title action. TV cards retain only the teal lower focus underline.

### Android TV player bottom controls — complete (2026-12-01)

The dedicated TV **Options** action is replaced by direct **Speed** and **Fit** controls plus a **Subs** action for the subtitle-delay panel. Speed cycles through 0.75×, 1×, 1.25×, and 1.5×. Fit cycles Fit → Fill → Zoom → Fit. Subs opens a compact in-player panel with ±0.25-second adjustments and Reset. The phone player behavior is unchanged and was not part of this TV check.

- [x] `:app:assembleRelease` succeeded without a version bump; the installed APK on `emulator-5554` matched the local APK SHA-256.
- [x] D-pad runtime checks confirmed the Speed and Fit cycles, subtitle-delay adjustment/reset, and focus returning to Subs after the panel closes. At the end of that TV player check, the emulator was left on Iron Man at Speed 1×, Fit, and Subs 0.00s.

### Phone player settings — complete (2026-12-01)

The rounded phone Playback settings sheet now cycles Speed (1× → 1.25× → 1.5× → 0.75× → 1×) and Fit (Fit → Fill → Zoom → Fit) in place. The existing inline subtitle-delay controls remain in the sheet.

- [x] The focused phone instrumentation passed both checks on `AurasOrbitPhoneAudit`: all four Speed states and all three Fit states update the actual Media3 player state, and neither control opens a nested choice dialog. The tests dismiss the Playback sheet before finishing the player.
- [x] `:app:assembleDebug` and `:app:assembleDebugAndroidTest` succeeded. A phone-only `adb shell am instrument` run passed 2 tests with 0 failures; the final log contained no `WindowLeaked` diagnostic. The command output and filtered logcat are in the [acceptance evidence bundle](android/artifacts/phone-playback-settings-acceptance-2026-12-01/README.md). Android remains `1.0.0.14` / code `100000014`.
- [!] The earlier Gradle connected-test cleanup uninstalled Orbit from `AurasOrbitRev005P0Phone16k` and cleared its local profile data. Snapshot restore failed and Android backup is disabled, so that profile could not be restored. A later Gradle connected-test attempt selected both attached AVDs and hit a debug-versus-release version-code downgrade on TV; its cleanup also removed the TV release package. The TV app was reinstalled at the same version and its profile data was reset; it now has a fresh `Inspection` profile at Home with no sources selected. Final verification ran directly on the phone AVD. For the phone playback-settings inspection, `AurasOrbitPhoneAudit` is open on `emulator-5556` with its existing `Torrent QA` profile; no Home sources are selected. See the status report for the renderer inspection.

### Active follow-ups — non-blocking

- **TV local-file import:** the picker resolves to Android TV's framework `DocumentsStub` and returns without a selectable file UI. This remains unverified and does not block release.
- **Real-provider live recovery:** a real provider interruption remains unverified because no suitable live source was available. Local CMAF/HLS fixtures do not claim provider acceptance; this remains non-blocking.
- **Phone Home metadata timing:** the observed featured-card metadata transition was about one second; prefetch has not been shown to eliminate that delay. Keep it tracked as a performance follow-up.
- **Phone and TV Library card review — complete:** on the `AurasOrbitRev005P0Phone16k` (`emulator-5556`) and `AurasTVAudit` (`emulator-5554`) AVDs, StreamPlay-backed Library cards and Home My Lists cards were checked with matching list content. Phone Library grids and Home rails use 114dp, 2:3 posters; TV Library cards and Home rails use 248 × 372 px posters. Captions showed card title, type, rating, and progress; the TV pass also showed the year. Home and Library card taps opened the normal provider Details page and returned to the originating page. **Remove from list** worked on both form factors. Temporary test titles were removed, leaving both profiles with zero saved titles; both emulators were returned to Home with two sources available. See the 2026-12-01 local progress report for the missing-year recovery case and exact-match safeguards.

Jellyfin, casting, and Zoom remain deferred. The historical .13 plan and its dated evidence below are retained for traceability; older candidate status and unchecked historical acceptance steps are not current release instructions.

## Continue Watching and sequential Next — same-version acceptance complete

The locator-first Continue Watching repair, guarded Details recovery, and sequential episode-queue fix are implemented. The same-version Android `1.0.0.14` APK (version code `100000014`) was rebuilt, verified, and installed on both TV and phone AVDs. The release signer and 16 KB alignment checks passed; all 225 unit tests passed. APK SHA-256: `1F6AE2F20A087B61AD1BEF2DA25E62B021D3C894E6FAA389066BFAAC5AB37071`. No version bump, desktop change, GitHub push, or release was made.

- [x] TV emulator: long-press an unsaved Continue Watching series item and choose **Details**. The provider title page opened with **Resume · S1 · E1** and the matching episode selected; it did not start playback. The visible **My List** action confirmed the tested title was unsaved.
- [x] TV emulator: choose **Resume** for the saved S1E1 item. Orbit opened the matching series and player; video played. Advance to S1E2, return Home, and confirm the Continue Watching card changes to **S1 · E02 · Adrift**.
- [x] TV emulator: choose Continue Watching **Resume** again for S1E2. The player opened at **S1 · E2 — Adrift** with a playable HLS source, and playback advanced from the saved position. The app remained open on Home afterward.
- [x] No app crash or ANR was observed during this TV session. Initial provider fallback requests logged DNS capacity/timeouts; retry returned a playable source. This session did not change the bounded DNS policy.

Acceptance evidence on both AVDs: `Cs3ProviderFlowInstrumentationTest#fakeCs3ProviderFlowsThroughHomeUniversalSearchAndDetails`, `#continueWatchingResumeRequiresTheSavedProviderIdentity`, `#continueWatchingDetailsRecoveryRequiresOneExactCurrentListing`, and `LocalLibraryStoreResumeLocatorInstrumentationTest` each passed on TV and phone. Sampled post-test and post-install logs contained no Orbit fatal exception or ANR.

- [x] Provider movie Continue Watching Resume preserves its saved 12-second position and active profile/provider identity on TV and phone AVDs.
- [x] Unsaved Details recovery accepts one exact current provider match with a usable locator; ambiguous and missing matches return to Search recovery without starting playback or loading links.
- [x] Details can open a changed stable ID without attaching old progress or starting playback. Resume remains bound to the exact saved stable ID.
- [x] Legacy progress with no locator uses strict title-search fallback; failure recovery does not leave a stale Details sheet or start a nonmatching title.
- [x] Profile/provider isolation blocks a saved item's playback when its source is unavailable in the active profile. Locator values are not emitted in sampled provider logs.
- [x] Phone AVD: the provider movie Continue Watching route passed end-to-end. The series resume-target test selected the saved S1E3 and preserved its exact provider payload; the full series Continue Watching UI route was not separately replayed on phone. Emulator testing is the accepted target; no USB phone rerun was needed.

### Reported Tracker S1E8 → S1E11 Next-episode jump — resolved

- [x] The queue builder no longer skips sequential episodes just because they are already marked watched, and sorts provider episodes by numeric season/episode coordinates. A deliberately unsorted S1E8, E11, E12, E9, E10 fixture with E9/E10 marked watched now gives E9 as the next queue item. The focused test passed on both TV and phone AVDs.
- [x] The separate player callback test passed on both AVDs: a stale E8 end notification is ignored during E9 preparation and again after E9 is ready and playing; E10 remains next.
- [x] A final release APK was rebuilt and installed in place on both AVDs as `1.0.0.14` / code `100000014`; Orbit launched to Home on both. This emulator regression is synthetic and does not claim playback through the live Tracker provider.

## Post-1.0.0.14 follow-up — Android TV player (2026-11-30)

**Historical player-control note:** The 2026-11-30 entries below record the prior bottom row that still included **Options**. On 2026-12-01 it was replaced by the direct-cycle controls documented at the top of this register; phone and desktop behavior remain unchanged.

This dated follow-up supplements the historical `.13` record below. Its scope is Android TV only; desktop behavior is unchanged. The TV changes are implemented locally without a version bump: Android remains `1.0.0.14` (version code `100000014`). The rebuilt APK is installed and Orbit is open on the TV emulator. Phone Playback settings have a separate follow-up above.

### Priority 1 — Keep remote navigation usable after Skip intro/recap — complete

- [x] Reproduced the paused skip case with a deterministic direct-MP4 TV fixture. The skip sought to the segment end, remained paused, restored focus to Play/Pause, and resumed only after a second remote activation.
- [x] Added an explicit TV focus handoff before skip activation and restored focus when a focused skip prompt disappears as playback passes its segment. Playback state is preserved.
- [x] Verified the paused skip flow and D-pad traversal from Play/Pause through the timeline and Sources, Captions, Tracks, and Options. The focused TV instrumentation test passed (1 test, 0 failures). The player layout/navigation TV instrumentation test also passed (1 test, 0 failures). Back behavior remains covered by the existing TV acceptance checks.

**Resolution:** Orbit's `activatePrompt()` sought to the segment end and refreshed prompt visibility without explicitly moving TV focus. Since `updateTimeAndPrompts()` hides the skip button when the playhead leaves its segment, focus could be stranded on a removed control. Orbit now moves focus to Play/Pause before activating the skip and restores it when the prompt disappears. This follows CloudStream's TV focus handoff pattern and Android TV's predictable D-pad navigation guidance.

References: [Orbit prompt activation and focus recovery](android/app/src/main/java/com/auras/orbit/player/OrbitPlayerActivity.java#L3799), [CloudStream skip focus handoff](android-reference/app/src/main/java/com/lagradost/cloudstream3/ui/player/FullScreenPlayer.kt#L1205), [CloudStream TV skip focus links](android-reference/app/src/main/res/layout/player_custom_layout_tv.xml#L328).

### Priority 2 — TV Play/Pause and timeline layout — complete

- [x] Moved TV Play/Pause into the timeline row before elapsed time: `[Play/Pause] [elapsed time] [seek bar] [duration]`.
- [x] Removed the visible center **Rewind 10s** and **Forward 10s** controls on TV. The phone transport layout and hidden-controls D-pad seeking path remain unchanged.
- [x] Kept the top Back/Restart/queued Next controls and lower Sources/Captions/Tracks/Options actions. TV focus traversal through Play/Pause, timeline, and each lower action passed the focused instrumentation check.
- [x] Verified TV control bounds and alignment, compact Play/Pause sizing, 8sp elapsed-time text, and focus styling. Existing TV acceptance covers the final-minute Next and no-next behaviors; this change does not alter their playback logic.

**Verification note:** The two named TV instrumentation tests passed individually. A whole-class invocation was not green because two phone-only tests were counted as failures on the TV runner and the shared setup test could not find its CONNECT control before reaching player assertions; the isolated TV player test passed on rerun. No version bump, release, or GitHub action was performed.

## Historical .13 release-candidate plan — status at time of packaging

This section preserves the original `.13` packaging checklist and its status before the `.13` and `.14` releases. The accepted local `.14` work and current non-blocking follow-ups are recorded above; do not treat this older candidate snapshot as current release instructions.

The coordinated local release target is desktop and Android `1.0.0.13` (Android version code `100000013`). Local artifacts and automated checks are complete. The latest public release remains `1.0.0.12`; this candidate is local and unpublished. The final local handoff uses a commit to leave the worktree clean; do not tag, push, or publish to GitHub. Jellyfin, casting, and Zoom remain deferred. The TV local-file picker and live-stream interruption runtime checks below remain unverified follow-ups; the owner has confirmed that neither is a release blocker. The newly built APK was not installed on devices during this packaging pass; prior emulator acceptance is recorded separately below and in the [2026-11-29 status report](PROJECT_STATUS_REPORT_2026-11-29.md).

### Priority 1 — Build

- [x] Build the local Android `1.0.0.13` candidate. Earlier `.13` emulator acceptance was on the TV and Pixel 6 phone AVD at code `100000013`; the newly built APK from this packaging pass was not installed. The USB phone was not retested or updated.
- [x] Set the desktop and Android release versions to `1.0.0.13`; preserve the legacy Android updater reference at `1.0.0.06`.
- [x] Build the coordinated local desktop and Android artifacts, verify versions/signing/package contents, and record file sizes and SHA-256 hashes in the [2026-11-29 project status report](PROJECT_STATUS_REPORT_2026-11-29.md), the historical record for that build.
- [x] Keep Windows portable ZIP, installer, Android APK and source ZIP local under `desktop-app/build/outputs/`; no GitHub release, tag, or push.

### Priority 2 — Automated tests

- [x] Android `:app:testDebugUnitTest`: 223 tests, zero failures, errors, or skips; `:app:assembleRelease` succeeded and passed signer/version/16 KB alignment checks.
- [x] Desktop `spotlessCheck`, `:desktop-app:test`, `:desktop-app:nativeTest`, `:library:jvmTest`, and shared module test tasks passed in the local delivery build.

### Priority 3 — Device verification

#### Execution plan for the remaining checks

1. Add deterministic unit coverage for live retry limits/statuses and skip-segment parsing, plus player fixtures for direct-MP4 previews and PiP actions. Run the blocked-transfer cancellation instrumentation test on the Pixel AVD. **Done:** unit coverage passed; the transfer test passed after disconnecting and cleaning staging.
2. Finish Pixel accessibility and playback checks, and verify recap behavior with MobLand S1E10, the episode that exposes the matching discovered segment. **Done:** TalkBack action labels, PiP actions/exit, direct-MP4 preview lifecycle, and declining the TV recap skip were checked.
3. Earlier `.13` emulator acceptance opened Home on both TV and Pixel AVDs and moved through featured cards; TV artwork/logo/metadata were present by the 300 ms capture. On phone, a confirmed lookahead card showed fallback text/basic metadata at 300 ms and its full artwork/logo/year/runtime/synopsis by 1.2 s. Home poster rows were checked on both AVDs: media type left, year centered, rating right, with gold stars. Tested StreamPlay Home items omit year although Street Fighter details provides 2026. No crash or ANR was found in sampled logs. Phone transition was about one second in that sample; the prefetch change was not shown to eliminate that delay. Current automated verification is updated above; the final APK bytes built in this packaging pass were not reinstalled on devices.
4. Record the two non-blocking follow-ups accurately: no suitable live provider source is available for interruption testing, and the TV picker intent resolves only to a framework stub. Unit fixtures do not claim provider/device acceptance; neither follow-up blocks the release. These are follow-up verification items, not release acceptance criteria.

#### TV — accepted

- [x] D-pad focus/access to Back, Restart, queued Next, timeline, Sources, Captions, Tracks, and Options.
- [x] 10-second remote seeking, hidden-control seek/reveal, final-minute manual Next, natural-completion Auto Next, and movie no-next behavior.
- [x] Episode advance/restart, Skip recap, trailer placement/focus, and centered season/episode download controls.
- [x] Sample playback memory; no ANR or fatal error observed in the acceptance session.

#### Android-wide — accepted, with listed limits

- [x] Phone Continue Watching long-press sheet exposes Resume, Details, and Remove; clearing progress refreshes the empty state.
- [x] With TalkBack enabled on the Pixel `V013_Test` profile, long-press a Continue Watching card and open the action sheet. TalkBack was bound and active; the `Resume`, `Details`, and `Remove from Continue Watching` actions were exposed with matching accessible labels. The service was returned to its original off state afterward.
- [x] Quick Search, return-to-default Home, media filters/provider attribution, and stale-callback protections passed the phone/TV and focused instrumentation checks.
- [x] Profile isolation passed on TV; switching back to `Settings_QA` restored its saved entries.
- [x] Extension update recovery passed on Pixel: a local verifier-fixed same-version v719 package loaded, and a deliberately invalid higher-version test archive was rejected with v719 restored. The disabled state on `RecoveryQA` remained disabled. The temporary v720 archive was removed after the check. The supplied canonical v719 archive itself is not usable as-is: ART rejects `invokeZinkmovies` because a register has Integer type where `String` is expected. Canonical archive SHA-256: `E2C8C377573019A56CA450EE480AA454F3FE06D32F9AB1FF96315B177B00DF20`; local repaired candidate SHA-256: `870ca781167dfbc5071be2b6517bafc66d9ae23978005dde2441262f74af4c17`. The canonical source/dist archives were left untouched.
- [ ] **Non-blocking follow-up — TV local-file import:** still unverified because the picker intent resolves only to the Android TV framework `DocumentsStub`, which immediately returns without a selectable file UI. The in-app importer was exercised on Pixel using the local verifier-fixed v719 candidate; the supplied canonical v719 archive remains invalid as documented above. This does not block release.
- [x] Pixel AVD blocked-transfer cancellation instrumentation passed: the operation reported canceled only after the worker disconnected and removed staging; no installed package or transaction remained.
- [x] Manual source choice, provider-aware labels, saved preference on reopen, and fallback after the initially selected source failed were observed on the Pixel AVD. The player later reopened on the saved source and rendered video.
- [x] Bounded live-recovery policy unit coverage passed for retry bounds/backoff, nested network failures, transient HTTP 408/425/429/5xx, permanent 401/404, and cancellation/permanent local errors.
- [ ] **Non-blocking follow-up — real provider live recovery:** the local CMAF/HLS runtime fixture passed brief-interruption recovery, bounded sustained failure, and cancel-on-exit tests on both TV and phone AVDs (3 tests per device). A real provider stream interruption remains unverified because no suitable live source was available. The owner confirmed this follow-up does not block release.
- [x] Trailer playback succeeded on phone and TV. On Pixel, returning from trailer left MobLand at Resume S1 E5, confirming trailer playback did not replace episode progress/history.
- [x] Pixel phone Skip intro sought from 4:36 to about 5:23; playback continued.
- [x] TV recap prompt was verified on MobLand S1E10 (“The Beast in Me”). Leaving “Skip recap” unselected let playback continue from the prompt through the recap segment; at 1:35 the prompt had disappeared and the player timeline had advanced naturally. This confirms declining the skip does not seek.
- [x] **Featured-card visual check — TV:** on the latest `1.0.0.13` APK, TV Home loaded and selected cards displayed their artwork, logo, and metadata within the 300 ms capture. No crash or ANR was found in sampled logs.

#### Phone — accepted, with listed limits

- [x] StreamPlay Home, hero changes, caption inset/clipping, landscape artwork transition, Quick Search/reset, series Resume target, and Next episode behavior.
- [x] TV-matched phone Home/title fades, preserving the horizontal text scrims.
- [x] Latest featured-card layout: provider logo with text fallback, media type/year, valid rating, runtime, and synopsis. Zero/invalid scores are hidden; phone Home visual confirmation captured.
- [x] Latest phone Home metadata runtime check: a confirmed lookahead card reached full artwork/logo/year/runtime/synopsis by 1.2 s, while the 300 ms capture still showed fallback title/basic metadata. The observed ~1 s transition means phone prefetch has not yet been shown to eliminate the delay; keep this as a performance follow-up.
- [x] PiP entry, video visibility, system Close/exit, and play/pause action response were observed. PiP controls include Play/Pause and ±10-second seek.
- [x] Pixel AVD PiP instrumentation verified actual position changes: 355 ms → 10,394 ms after Forward 10 seconds → 394 ms after Back 10 seconds. Play/pause actions worked, and Android's expand action returned the same player Activity to full-screen with controls visible.
- [x] HLS scrubbing updated the target-time readout (`22:09`) without a thumbnail, as expected for an unsupported preview source.
- [x] Pixel AVD headerless direct HTTP MP4 fixture produced preview frames; moving the scrub target changed the displayed time from `0:07` to `0:21`, and releasing the scrub removed the preview.
- [x] Pixel AVD double-tap controls were exercised with the preview fixture while transport controls were hidden: left-side double-tap rewound about 10 seconds and right-side double-tap advanced about 10 seconds. The focused instrumentation test passed (`OK (1 test)`). The test change was independently reviewed; no concrete defect found.

### Priority 4 — Fixes from verification

- [x] Keep Home/title artwork neutral until the preferred backdrop resolves, with poster fallback only when no usable backdrop exists. Verify on phone Home/Search and TV Home.
- [x] Avoid plugin-file hashing on the UI path when rebuilding the cold installed-plugin index.
- [x] Complete rollback-aware local `.cs3` update/import and exercise Pixel same-version repair plus invalid-candidate rollback.
- [x] Open both AVDs to Home and exercise featured-card changes on the latest metadata-prefetch build. TV metadata was present within the 300 ms capture; phone retained about a one-second full-hero transition in the sampled lookahead. No fatal exception or ANR was found. Keep phone prefetch latency visible for follow-up. No version bump, commit, tag, push, or release.

### Deferred — outside the current version

- Jellyfin remains deferred; its Continue Watching integration and related tracking work are not required for `1.0.0.13`.
- Casting remains deferred and is not required for `1.0.0.13`.
- Android TV launcher rows are deferred for `1.0.0.13`; in-app D-pad navigation was verified and accepted.
- Player Zoom remains a deferred discussion. Current Fit behavior and resize modes were not changed.
- Additional trackers, cloud sync, social features, and manga/novel support are separate follow-up decisions.

## Scope and evidence

This document records the comparison research, approved decisions, completed local work, and remaining work in priority order. Completed local changes are unpublished; this document does not bump a version or authorize a release.

- Orbit baseline: `main` at `496bfaac`, documented stable release `1.0.0.12`.
- CloudStream baseline: pinned `v4.8.0`, commit `3796406e636356f556c16e04e1da4e37d6a19038`.
- Sozo comparison: official repository checked 2026-11-24; latest published release is v3.2.1. Sozo is a separate cross-platform client, not an Orbit provider.
- “Candidate” means a source-backed comparison that still needs product discussion or runtime confirmation. CloudStream features are references, not automatic parity requirements.

## Build, automated-test, and device-verification history

### 2026-11-25

#### Build

- [x] `:app:assembleRelease` succeeded after the shared Home hero artwork repair.

#### Automated tests

- [x] `:app:testDebugUnitTest` passed: 180 tests, zero failures, errors, or skips.

#### Device verification

- [x] Installed the final APK on the TV emulator with StreamPlay active. A manual hero change showed neutral Home artwork first, then the selected backdrop, without briefly showing the poster.
- [x] Confirmed StreamPlay was the only installed TV provider and configured repository.
- [x] Installed the final APK on the restarted phone emulator and confirmed **Automatic picture-in-picture** is visible and **On**. Actual PiP playback and frame-preview behavior remain open.
- [x] Phone Home verification was blocked at that time: StreamPlay was disabled on the phone test profile, and an activation attempt temporarily made ADB unresponsive. This was later resolved; see the 2026-11-27 phone check.

### 2026-11-26

#### Build

- [x] Rebuilt `:app:assembleRelease` after the grouped TV fixes.

#### Automated tests

- [x] `:app:testDebugUnitTest` passed: 180 tests, zero failures, errors, or skips.

#### Device verification

- [x] Installed the updated `1.0.0.13` APK on the TV emulator and opened MobLand title details with StreamPlay active.
- [x] Verified MobLand E8→E9 advances through **Next episode** in under five seconds and updates both the player header and episode caption.
- [x] Verified **Restart** returns the displayed E9 to 0:00. Pressing Restart immediately after Next kept E9 active while its next-episode lookup was pending.
- [x] Verified **Skip recap** seeks to 1:05 and playback continues; season and episode download icons are centered in their gray controls.
- [x] Checked the phone emulator's Downloads screen and Settings overview; non-Home text sizes are legible and consistent. Home, provider, title, and playback behavior remained unverified there because no Home source was selected.
- [x] Replaced 1.0.0.12 with 1.0.0.13 on the USB-connected JLN-LX1 using `adb install -r`; verified version code `100000013` and opened Orbit in the existing Riaz profile. StreamPlay Home initially reported **Could not load — Network unavailable**.
- [x] Verified trailer handoff on the TV emulator and USB-connected phone. **Watch trailer** opened Orbit Player within about 350 ms; **Finding trailer…** appeared inside the player; both trailers resolved and played.

### 2026-11-27

#### Build

- [x] Rebuilt and installed the same local `1.0.0.13` Android candidate on the TV emulator; no version bump.

#### Device verification

- [x] TV player acceptance verified D-pad access to Back, Restart, queued Next, timeline, Sources, Captions, Tracks, and Options. Timeline Left/Right changed playback by 10 seconds; hidden-control Left/Right sought and restored controls; Up revealed controls while playback continued.
- [x] Verified the final-minute manual Next prompt, natural-completion Auto Next, and the no-next movie state. The no-next header shows Back and Restart without Next; source inspection confirms hidden Next is removed from focus.
- [x] Verified title-page trailer placement/focus. Playback memory was sampled (PSS about 347 MB; RSS about 448 MB); no app ANR or fatal error was observed in the session.
- [x] Initial USB-phone checks found a route-dependent poster flash on Search/Continue Watching but neutral artwork from the Home hero. That finding prompted the grouped fix; the final candidate's neutral-to-backdrop transition was verified from Search and Home below.
- [x] StreamPlay Home loaded. A manual carousel change to **Street Fighter** showed landscape artwork without a poster flash in the immediate capture. Home keeps the poster hidden while a supplied/details-loaded backdrop is pending, then uses the poster only when no usable backdrop exists or loading fails.

The Android acceptance notes above preserve the device evidence from the Android-only checkpoint. The current coordinated local candidate includes desktop Home hero artwork/cache changes at `1.0.0.13`; current package evidence is in the project status report. No GitHub release, tag, or push is part of this work.

#### Final grouped candidate — rebuilt and checked

- [x] Fixed phone title-art loading so Search and Home hold neutral artwork while the preferred backdrop resolves, then settle on the backdrop without first flashing the poster. Added a completion callback for rejected title-detail work so the neutral placeholder cannot remain indefinitely.
- [x] Removed installed-plugin file hashing from the cold metadata-index path; an independent review of that change found no remaining issue.
- [x] `:app:testDebugUnitTest` passed: 187 tests, zero failures, errors, or skips.
- [x] `:app:assembleRelease` succeeded. The local APK is 71,454,546 bytes with SHA-256 `7461B00A8A01FB777DB1BBE771CC3F47FC7DDA69221CCBC4BD2D3177B6A2BE3A`.
- [x] Replaced the older phone install and installed the candidate on the TV emulator. Both report version `1.0.0.13` / code `100000013`; no version bump.
- [x] On the phone, loaded the StreamPlay Home feed, checked hero switching/artwork, caption inset, Quick Search and clearing, Continue Watching actions, title artwork from Search, saved-episode target caption, trailer playback, and PiP entry. On TV, Home search showed the StreamPlay result, cleared back to the default feed, and remained clear after a request/clear race.
- Additional phone playback, spoken accessibility, and trailer progress/history acceptance remain open as listed above. Live-stream runtime recovery is an explicitly non-blocking follow-up. `AurasOrbitPhoneAudit` remains providerless; the separate `V013_Test` profile was later enabled with the already-installed v715 plugin by user approval. Emulator testing is accepted; no physical-phone behavior rerun is required.
- [x] Opened the Android 36 Pixel 6 phone AVD and installed a debug-signed build of the current source in place to preserve its app data. Settings and Downloads text remained readable. This debug variant is a test artifact (`0.1.0-shell`), not the `.13` release APK.
- [x] At that time, the AVD Search screen reported `No providers connected` and Home showed zero selected sources; that empty state did not count as provider search, artwork, or playback acceptance. The later `V013_Test` run enabled the already-installed v715 plugin and supplied provider-backed results.
The attempt to serve the supplied v719 package through a temporary local feed was rejected by automatic review. No server was started and the review was not bypassed; v719 remains blocked as described in the current checklist.

#### Latest grouped local rebuild — 2026-11-27

- [x] Aligned phone Home and title-page bottom fades with TV's narrow 8%-edge fade while preserving the horizontal text scrims. Independent source review found no actionable issue.
- [x] Added the audited profile-scope gates for provider callbacks, Continue Watching actions, deferred availability checks, and watched-state reads/writes. The helper's focused unit test passed; the historical progress anomaly remains unverified at runtime.
- [x] Added late-arriving preferred-source handling and queued-episode selection for the saved source/quality preference; focused selector tests passed. End-to-end preference/fallback behavior remains open.
- [x] `:app:testDebugUnitTest` passed 190 tests with zero failures, errors, or skips; `:app:assembleRelease` succeeded. Final APK SHA-256: `8FFF7B70D1C0BD8D087D5C3D6CC0EF817CB926644A6C31220F77A3D1ACCC72E8`.
- [x] Installed the final local APK on the TV emulator, Pixel 6 phone AVD, and USB-connected JLN-LX1 phone; all report version `1.0.0.13` / code `100000013` and their installed APK hashes match the local artifact. The TV emulator remains on Home. The phone AVD has zero enabled providers, so its empty hero state does not provide a provider-art visual comparison. No physical-phone behavior rerun, version bump, commit, tag, or publication was made.

#### Phone Next episode follow-up — 2026-11-27

- [x] Added the phone Next episode action after Back and Restart when a queued episode exists. It uses the existing guarded episode-advance handler and accessibility label; the phone target is 48×48 dp with the existing centered 20×20 dp glyph. TV remains 32×32 dp and is unchanged.
- [x] Independent source audit passed the phone ordering, queue visibility, accessible label, handler, phone touch target, and unchanged TV size.
- [x] Re-ran `:app:testDebugUnitTest`: 190 tests, zero failures, errors, or skips. `:app:assembleRelease` succeeded; APK SHA-256 `DE4920050AB1D967C269FCA9C757C81AD87CF2106E2A11BA8CB2122028BC4260`.
- [x] Installed this local APK in place on the Pixel 6 phone AVD and TV emulator. Both report version `1.0.0.13` / code `100000013`; both installed APK hashes match the local artifact. The USB phone was not changed or behavior-tested.
- [x] On Pixel `V013_Test` with StreamPlay v715 enabled, MobLand S1 E1 advanced with Next to S1 E2 “Jigsaw Puzzle”; the player header updated and a playable link list loaded.
- [x] Rechecked TV and phone search filters and profile isolation; details are recorded in the current Priority 3 checklist.
- No version bump, commit, tag, GitHub action, or release was made.

## Scope decisions for this discussion

- **Removed from active 1.0.0.13 considerations:** Android Follow schedule / Coming Up and provider health diagnostics.
- **Deferred until after Jellyfin:** additional tracker services, cross-device/cloud sync, social features, and manga/novel support.
- **Deferred for 1.0.0.13:** casting, including deciding whether Google Cast is a target. No casting work is required to complete this candidate.
- **Approved as-is:** keep Android download queue concurrency fixed at two active transfers. Do not add a concurrency preference or per-download parallel-connection control unless user feedback or measurements show a need; these controls would not solve the separate app-stop/background-service limitation.
- **Approved recommendation:** use the existing Home search control as the explicit exit/reset while search is open, so one action clears the quick search and returns to the default Home feed.
- **Approved Android player behavior:** add a persistent **Next episode** control after **Back** and **Restart** when a queued next episode exists. Keep the existing final-minute **Next** prompt as a second manual advance action; do not replace it. Automatic advance at natural completion remains unchanged. This decision is Android-wide; its TV implementation and acceptance are first in the work order, with the phone adaptation reviewed later as a device-specific follow-up.
- **Approved Android link-label design:** use one consistent provider-aware row in the pre-play source chooser and the in-player source list. Show the link name as the main label, with source, provider-advertised quality, and format as distinct secondary details when available. Show provider/add-on attribution only when it adds information. Preserve original provider strings; do not assume a `source` value is a server/mirror or parse arbitrary labels to invent one. Keep provider-advertised quality distinct from adaptive renditions selected inside HLS/DASH.
- **Approved source/quality preference direction:** add one saved preference that ranks known provider-declared quality and source values for initial link selection. Keep every returned link available, preserve manual source selection and the existing failure fallback order, and skip persistent ranking where a reliable identity or quality is unavailable. Do not key preferences by generated source-list index or URL. Keep provider link quality separate from adaptive HLS/DASH renditions; do not add automatic Wi-Fi/mobile profiles at this stage.
- **Approved phone Picture-in-Picture scope:** let active playback shrink into a small movable window on the same phone when the viewer leaves Orbit, with a setting to turn off automatic entry and a direct PiP action in the player. Keep video visible and offer play/pause and seek controls; include previous/next only when an episode queue supports them. Check device support and handle unavailable PiP cleanly. Android TV PiP remains outside this decision and will be reviewed with the rest of the TV player behavior.
- **Deferred recommendation:** do not add manual rotation, software-decoding, or extra-brightness controls now. Revisit only if a real playback, orientation, or brightness problem is reported and reproduced.
- **Approved Android plugin-update recommendation:** put **Check for updates** on the Installed list. Report each plugin as update available, up to date, or unable to check; offer individual updates and an optional **Update all** that runs sequentially, reports per-plugin failures, and retains Orbit's rollback and disabled-plugin behavior. Keep updates user-started; no automatic background updates or separate persistent history screen for now.
- **Approved recent-search recommendation:** on the Android Search destination, show up to 10 recent submitted queries when the search is empty. Keep them locally per profile; tapping repeats a query using the currently selected provider and media-type filters. Allow removing one query or clearing the list. Do not include Home quick searches, remote autocomplete, voice search, or cross-device sync.
- **Approved provider-details action order:** in the title details action row, keep **Play** first, place any added action buttons after it, then keep **Download** and **My List** in that order. The approved order for a supported trailer action is **Play → Watch trailer → Download → My List**.
- **Approved Android provider-trailer behavior:** carry supported provider-supplied trailer data into title details, preserving extractor URL, referrer, headers, and raw-link flag. Put **Watch trailer** immediately after **Play** and before **Download**; show it only when the provider supplied a supported trailer. Resolve only after an explicit tap, without delaying title details. Do not autoplay behind artwork or search YouTube externally. If missing, unsupported, or failed, keep the title page usable and report unavailable. Do not count trailer playback as watch progress or persist trailer data in library/history. TV placement and focus were verified on 2026-11-27.
- **Android TV scope and work order:** TV changes remain TV-exclusive and must leave phone behavior unchanged. Current execution order is build batch first, then TV verification, Android-wide verification, and phone verification. Implement only the TV behavior explicitly approved for that surface.
- **Approved Android TV poster focus:** keep poster artwork unchanged and square-cornered. Retain the teal underline on the lower edge only; remove the teal outline, overlay, and other teal focus treatments around poster artwork.
- **Approved TV section underlines:** Home and Similar Titles use the same teal lower underline; Favorites and group tabs use red; Cast/actors use red. Keep each underline below its text so it does not crop or overlap letters.
- **Current approved Home poster captions (Android phone and TV, 2026-11-28):** replace provider attribution with one aligned row: media type left, year centered, rating right. Keep the existing two-line title and breathing space below the caption. Render the rating star in gold. Older approval to retain the `StreamPlay · Movie` / `StreamPlay · Series` line is superseded.
- **Approved and implemented Android TV Home typography:** poster titles are 14sp and caption metadata is 11sp. Titles stay within two lines with ellipsis. The caption row places media type left, year centered, and rating right. These Home sizes remain separate from the responsive roles used on other TV pages.
- **Approved and implemented Android TV Home labels:** My Lists is 14sp; its list tabs are 13sp; Continue Watching and provider section names are 14sp. Remove the redundant provider-attribution line below provider names. These are distinct from the poster-caption sizes above.
- **TV review:** player D-pad/focus handling, 10-second seek behavior, control sizing, and memory were accepted on the emulator. The six-poster interactive mockup currently has the **Teal focus** variant selected; treat that as mockup state, not approval to replace the actual TV left-rail focus or add a poster outline. Phone decisions do not approve TV player changes.
- **Approved TV player timeline layout (2026-11-30):** place the elapsed time and total duration above the seek bar, aligned to its left and right ends. Show only the time values; do not display an “Elapsed” label. Play/Pause is an icon-only button with no circular background, centered vertically with the seek bar.

## Decisions recorded for Continue Watching

- **Scope:** Orbit's local profile Continue Watching rail only. Jellyfin Continue Watching stays deferred.
- **Tap:** keep the current direct resume behavior.
- **Long press:** open an action sheet with **Resume**, **Details**, and **Remove from Continue Watching**. Resume remains in the sheet as well as on tap.
- **Clear All:** place the action after the last item in the rail and confirm before clearing.
- **Removal semantics:** delete resume progress for the active profile only. Keep My Lists, favorites, and watched status.
- **Clear All coverage:** remove every active-profile Continue Watching entry, including entries beyond the eight cards currently shown on Home.

### Continue Watching implementation status

The long-press sheet, profile-scoped progress-only removal, and confirmed Clear All are implemented in the local Android source. Pixel AVD touch behavior, visible TalkBack action labels, and empty-state refresh were checked. Spoken TalkBack output was not recorded. Keep Jellyfin's rail and progress data outside this feature until separately discussed.

### Home quick-search reset status

Implemented in the local Android source with request-generation checks to reject stale callbacks. Phone and TV clear/return-to-feed were exercised, and the stale-callback race passed on both AVDs and the focused instrumentation checks.

## Gap review

The comparison bullets below describe the `1.0.0.12` baseline. The execution priorities and historical build/device records near the top are the current implementation and acceptance record.

### Home, discovery, and Continue Watching

- **Orbit Android — present:** provider Home shelves, reorderable Home sources, hero artwork, provider shelf pagination, local lists, and Continue Watching. Release 1.0.0.12 already addresses the recent Home shelf prefetch/pagination issue. Continue Watching is capped at eight Home cards and tapping resumes; the current rail has no long-press actions or Clear All. The UI reads the local progress table through `LocalLibraryStore.getContinueWatching` ([OrbitShellActivity.java](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L2602), [LocalLibraryStore.java](android/app/src/main/java/com/auras/orbit/library/LocalLibraryStore.java#L279), [rail renderer](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L20654)). `removeSavedTitle` deletes the saved-title row, so it is not the correct operation for the agreed progress-only removal ([LocalLibraryStore.java](android/app/src/main/java/com/auras/orbit/library/LocalLibraryStore.java#L559)).
- **Windows desktop — present:** configurable Home sections and a followed-series **Coming Up** feed. Continue Watching has a per-card removal action and the history screen has a confirmed Clear All ([HomeFeedSectionKey.kt](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/screens/home/HomeFeedSectionKey.kt#L3), [HomeHistoryRow.kt](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/screens/home/HomeHistoryRow.kt#L155), [HistoryScreen.kt](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/screens/HistoryScreen.kt#L126)).
- **CloudStream — reference:** its Home resume cards expose remove actions, its history screen supports Clear All, and TV launcher Watch Next is a separate Android TV integration. These are useful patterns, not requirements to copy wholesale.
- **Sozo — reference:** the Continue card opens directly; long press opens a sheet with Resume, Recap when available, and Remove. Its history page has Clear All and individual swipe removal ([home history actions](https://github.com/professorDeveloper/sozo/blob/master/lib/features/home/presentation/widgets/home_history_section.dart), [history page](https://github.com/professorDeveloper/sozo/blob/master/lib/features/history/presentation/pages/history_page.dart)).
- **Status:** the local Android management gap is confirmed and its scope is decided above. A Follow schedule / Coming Up gap exists in the comparison, but it has been removed from active 1.0.0.13 considerations.

### Home quick-search reset (newly reported)

- Orbit Android's Home search is a quick search for the **first selected Home source**, separate from the all-provider Search destination. Submitting adds a results section above the existing Continue Watching, lists, and provider feeds ([OrbitShellActivity.java](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L2099), [Home render](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L2597)).
- The search-field UI has no clear button. The header search toggle only closes/reopens the field; it does not clear `homeQuickSearchSubmittedQuery` or results ([OrbitShellActivity.java](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L2100), [search field](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L2141)). There is a hidden reset route: erase the text and submit an empty query, which clears the result state. General state cleanup also runs on profile/source/route changes ([submit/reset](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L2981), [clear state](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L3303)).
- **Why it is complicated:** the field text, last submitted query, and asynchronous result batch are separate state. Typing only changes the field text; closing the panel only hides it; existing submitted results remain. An explicit reset needs to clear both query values, cancel/close the active batch so late responses cannot repopulate it, clear its outcomes, and rebuild Home. The empty-submit route currently bundles part of that work, while route/profile/source changes use a broader cleanup path. Keep these transitions aligned so a clear action cannot leave stale results or an apparently empty search with results still displayed.
- **Approved recommendation:** reuse the existing header search control instead of adding another button. When search is closed, it opens quick search; when open, show a close/clear state and describe it as **Clear search and return Home**. Activating it clears the draft and submitted queries, provider ID, outcomes, and active batch, dismisses the keyboard, closes the panel, and restores the normal Home feed. Reopening search starts blank. Back while the panel is open follows the same reset behavior after the phone keyboard has been dismissed. This follows Android `SearchView` close behavior, which clears the query when the search view collapses ([Android SearchView API](https://developer.android.com/reference/android/widget/SearchView#setIconified%28boolean%29)). For TV, keep the control focusable, visibly focused, and clear about its action because navigation depends on D-pad focus ([Android TV focus guidance](https://developer.android.com/design/ui/tv/guides/styles/focus-system)).
- **Implementation note:** `clearHomeQuickSearchState()` already closes the active batch, clears its key/results and both query values, resets the provider ID, hides the keyboard, and closes the panel. Use this shared path, then refresh through the viewport-preserving Home route renderer so the normal feed and scroll position are restored; verify late provider callbacks cannot repopulate the cleared results.
- **Acceptance still needed:** the source implementation is present; verify clear, return-to-feed, and late-callback behavior on phone and TV.

### Search and title details

- **Already present:** Orbit Android supports Titles and People search, provider scope, and media-type filters. Do not list basic search as a gap.
- **Gap and implementation study:** Orbit's Search destination keeps its current query in activity state and shows a blank-search prompt; it does not persist a recent-query list ([Search screen](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L4951), [search submit/results](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L5415)). Desktop persists the 20 latest unique query strings, moving a repeated term to the top, and supports removing one or clearing all. CloudStream Android stores submitted queries per account with a timestamp, offers tap/remove/clear, and does not record Home quick-searches; its media-type history field is still unimplemented. Desktop/CloudStream autocomplete is a separate feature and is not needed for this decision. Stream Goat 10.0.0, a CloudStream-based app, documents a per-profile recent list with tap/remove/clear ([release notes](https://github.com/sherazi5110/stream-goat/releases)).
- **Approved recommendation:** on Orbit Android's Search destination, show up to 10 recent submitted queries only when the search is empty. Save them locally per profile; tap reruns the phrase with the provider and media-type filters currently selected. Allow one-item removal and **Clear all**. Keep Home quick search separate. Do not add remote autocomplete, voice search, or cross-device sync. TV-specific layout and focus behavior stay with the separate TV review.
- **Provider-trailer implementation study:** CloudStream's `LoadResponse` trailer entry is more than a URL: it can include an extractor URL, referrer, headers, and a raw-link flag. CloudStream runs trailer links through its extractor path and offers a trailer player on the details page. Desktop maps provider trailers only when it can identify a YouTube video, then presents them in a collapsed **Videos & Trailers** section with manual playback; its metadata pipeline also merges other trailer sources. Sozo advertises a muted trailer behind the poster, but its release notes do not establish that these are provider-supplied trailers. Orbit's CS3 adapter currently ignores `loaded.trailers`, and the provider-neutral `MediaItem` has no trailer field.
- **Approved recommendation:** preserve optional provider trailer metadata in Orbit's provider-neutral title details, including the provider's extractor URL, referrer, headers, and raw flag. On phones, put **Watch trailer** in the title details action row directly below the synopsis, following the approved order: **Play → Watch trailer → Download → My List**. Show it only when the provider supplies a supported entry. Do not make another request or resolve a trailer while title details are loading. Resolve it through the existing provider/extractor path only after the viewer taps. No autoplay behind artwork and no external YouTube search fallback. If unsupported or resolution fails, keep title details usable and report the trailer as unavailable. Do not count trailer playback as watch progress or persist trailer data in library/history. Decide TV placement during the separate TV review.
- Evidence: [Orbit search UI](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L4950), [Orbit CS3 detail mapping](android/app/src/main/java/com/auras/orbit/providers/Cs3MediaProviderAdapter.kt#L301), [CloudStream search view model](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchViewModel.kt#L85), [CloudStream result page](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentPhone.kt#L266), [desktop search](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/screens/search/SearchScreen.kt#L129), [CloudStream trailer data](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/library/src/commonMain/kotlin/com/lagradost/cloudstream3/MainAPI.kt#L1813), [CloudStream trailer resolution](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultViewModel2.kt#L2718), [Orbit MediaItem](android/app/src/main/java/com/auras/orbit/providers/MediaItem.java#L14), [desktop trailer mapping](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/metadata/MetadataPipeline.kt#L149), [desktop trailer section](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/screens/details/DetailsTrailersSection.kt#L66), [Sozo v3.2.0 release note](https://github.com/professorDeveloper/sozo/releases/tag/v3.2.0).

### Providers, extensions, and source reliability

- **Already present:** Orbit Android has repository management, installed extension management, plugin settings, profile-specific activation, and Home source ordering. No broad extension-install workflow gap surfaced.
- **Candidate:** CloudStream exposes provider preferences such as language/media type and sub/dub filters. Orbit has no equivalent general provider-preferences category; consider source language/media preferences only if they solve a real provider-selection problem.
- **Status:** provider health diagnostics were reviewed as an enhancement and removed from active 1.0.0.13 considerations.
- Evidence: [Orbit extension routes and UI](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L18309), [CloudStream provider preferences](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/res/xml/settings_providers.xml#L4), [Sozo source model](https://github.com/professorDeveloper/sozo/blob/master/lib/features/sources/presentation/pages/sources_hub_page.dart).

### Plugin updater compared with CloudStream

- **CloudStream v4.8:** checks registered repositories at startup (automatic updates default to on) and has a manual **Update Plugins** action that force-updates all matching installed plugins. It has no per-plugin update action or persistent update-history view in the inspected UI. Failed plugins are omitted from the success notification, so failure detail is limited.
- **Windows desktop:** checks and applies plugin updates after startup and periodically while open. It also has a dedicated **Update History** view that records successes and failures. This is more visible after the fact, but it updates without asking each time ([periodic updater](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/init/AppUpdateDialog.kt#L38), [history tab](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/ui/screens/extensions/UpdateHistoryTab.kt#L36), [update records](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/repo/DesktopRepositoryManager.kt#L692)).
- **Orbit Android:** update checks are explicit and report per-plugin status in Installed; updates can be applied individually or sequentially with **Update all**. There is no persistent update-history screen. Orbit rechecks availability at operation time, serializes operations, shows preparation/download/commit status, and keeps rollback data if replacement or reload fails ([update checks and operations](android/app/src/main/java/com/auras/orbit/extensions/ExtensionOperationController.java#L264), [operation status](android/app/src/main/java/com/auras/orbit/extensions/ExtensionOperationController.java#L403), [extension UI](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L19515), [replacement recovery](android/app/src/main/java/com/auras/orbit/extensions/CloudStreamExtensionManager.java#L467)).
- **Sozo:** supports several source and extension ecosystems, including CloudStream plugins, and lets people add repositories in its Sources area. Its current README's **Check for updates** action refers to updating the Sozo app itself; the public material reviewed does not establish an equivalent plugin-update screen. Do not treat that app updater as a source updater ([Sozo README](https://github.com/professorDeveloper/sozo/blob/master/README.md), [latest releases](https://github.com/professorDeveloper/sozo/releases)).
- **Comparison:** CloudStream offers startup automation and a convenient force-update-all action; desktop adds periodic automation and history. Orbit keeps each update explicit and has stronger rollback, but makes users find updates in the catalog and lacks an aggregate check/result. CloudStream verifies a downloaded hash before replacement but does not restore the previous plugin if loading the replacement fails; its manual update path deletes the old file before downloading.
- **Approved recommendation — implemented and checked on Pixel AVD:** the Installed list offers **Check for updates**, per-plugin status, individual updates, and sequential **Update all** with per-plugin progress and failures. A local same-version repair loaded; a deliberately invalid higher-version package was rejected and the known-good v719 package restored. The `RecoveryQA` profile's disabled state remained disabled. Rollback and prior enabled/disabled state are preserved.
- Evidence: [CloudStream updater](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/java/com/lagradost/cloudstream3/plugins/PluginManager.kt#L274), [CloudStream update settings](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/res/xml/settings_updates.xml#L55), [desktop updater](desktop-app/src/main/kotlin/com/lagradost/cloudstream3/desktop/repo/DesktopRepositoryManager.kt#L692), [Sozo source model and app update flow](https://github.com/professorDeveloper/sozo/blob/master/README.md), [Orbit update detection](android/app/src/main/java/com/auras/orbit/extensions/ExtensionOperationController.java#L264), [Orbit rollback](android/app/src/main/java/com/auras/orbit/extensions/CloudStreamExtensionManager.java#L1213).

### Playback feature gap: CloudStream vs Orbit Android

- **Already present in Orbit:** manual source selection and automatic fallback after a source error; audio-track selection; embedded, provider, local-file, and online subtitles; profile subtitle defaults/style; playback speed; screen fit; session subtitle delay. For episodic playback, Orbit already has two distinct behaviors: a manual `Next · [episode]` prompt during the final minute, and automatic advance at natural completion when the request queue has another item. Auto Next is on by default, with no setting in the accepted Android design. If there is no queued next item, the current item completes normally. Orbit also has a generic skip-segment prompt path ([Orbit sources/tracks](android/app/src/main/java/com/auras/orbit/player/OrbitPlayerActivity.java#L1516), [Orbit player settings](android/app/src/main/java/com/auras/orbit/player/OrbitPlayerActivity.java#L2776), [queue completion](android/app/src/main/java/com/auras/orbit/player/OrbitPlayerActivity.java#L1459), [skip prompts](android/app/src/main/java/com/auras/orbit/player/OrbitPlayerActivity.java#L2610)). Subtitle handling is not a clear gap.
- **Source/quality preference — approved, implemented, and checked on Pixel AVD:** one saved preference ranks known provider-declared source and quality values only when identity/data is reliable. It does not filter links, preserves manual source switching and existing failover, and does not persist priority by generated index or URL. Provider quality is not treated as the current adaptive HLS/DASH rendition. Automatic Wi-Fi/mobile profiles remain out of scope.
- **Picture-in-picture — approved phone enhancement, implemented and checked on Pixel AVD:** enter when leaving Orbit while playing unless automatic entry is disabled; provide a direct PiP action. Keep the small window focused on video and expose play/pause and seek actions, plus Next only when the queue supports it. AVD checks confirmed video visibility, seek position changes, play/pause, and return to the full player. Android TV behavior remains deferred to its separate review.
- **Touch controls — approved phone enhancement, implemented and checked on Pixel AVD:** double-tap on the left/right side seeks backward/forward by 10 seconds, including while player controls are hidden. The direct-MP4 fixture confirmed both direction and approximately ten-second movement. Keep the visible controls and seek bar; preserve usable targets for the skip actions. This scope is phone-only; Android TV remains remote-first. Horizontal swipe seeking, vertical brightness/volume swipes, and hold-for-speed remain out of scope.
- **Preview seeking — approved phone enhancement, implemented and checked on Pixel AVD:** while scrubbing the Android phone seek bar, show a small 16:9 frame and target time above it. A headerless direct HTTP MP4 fixture produced frames at changed target times and cleared on release. Live, torrent, DRM-protected, credential-bearing, or unsupported sources keep normal seeking and a time readout. Source-provided storyboard/VTT thumbnails remain unavailable because the provider model does not carry that metadata. Android TV preview behavior is not approved by this phone decision.
- **Skip openings/endings — approved and implemented in local source; parsing and playback prompts checked:** unit coverage validates IntroDB/AniSkip identifiers, timing, transient/permanent network status handling, and merge behavior. TV recap and phone intro prompts were exercised. The desktop has a separate resolver and optional auto-skip settings.
- **Next episode — approved and implemented for TV and phone in local source; AVD acceptance passed:** persistent manual **Next episode** appears after **Back** and **Restart** when another item is queued. MobLand E8→E9 and the pending-lookup Restart race passed on TV; Pixel advanced S1 E1→E2 with a playable link list. Final-minute prompt, natural-completion Auto Next, no-next state, and TV remote focus were verified.
- **Android link labels — approved, implemented, and checked during Pixel AVD source selection and playback:** the pre-play chooser and in-player list use the same provider-aware formatting. Keep link name primary and show source, provider-advertised quality, and format separately when available. Include provider attribution only when it adds information; do not infer a server from arbitrary labels or equate provider quality with adaptive HLS/DASH quality. Preserve structured provider values.
- **Rotation, decoder, and extra-brightness controls — deferred:** recommendation approved to leave these out unless a real playback, orientation, or brightness problem is reported and reproduced. Software decoding can make playback slower or choppy; Orbit should retain its normal decoder behavior meanwhile.
- **Buffering and live network recovery — approved and implemented in local source; policy tests passed, live-source acceptance pending:** keep RAM/disk/time buffer controls out of Android settings and retain Media3 defaults for on-demand playback. Recovery distinguishes live windows, uses bounded same-source retry for transient failures, and seeks to the live default position after `ERROR_CODE_BEHIND_LIVE_WINDOW`. Brief and sustained network drops still need a suitable live source.
- **Android TV seek steps — accepted:** emulator verification confirmed 10-second remote seeking, including when controls are hidden. CloudStream exposes different configurable seek increments depending on player visibility; no seek-step change is currently queued.
- **Casting — deferred:** casting, including FCast receiver acceptance and deciding whether Google Cast is a target, is outside the current version and does not block its completion.
- **Download concurrency — approved as-is:** retain Orbit Android's fixed limit of two active transfers. Do not add a concurrency preference or per-download parallel-connection setting unless user feedback or measurements show a need. A concurrency control would not address the separate app-stop/background-service limitation.
- Evidence: [Orbit Settings categories](android/app/src/main/java/com/auras/orbit/ui/OrbitShellActivity.java#L16882), [Orbit download queue](android/app/src/main/java/com/auras/orbit/downloads/DownloadQueueManager.java#L73), [CloudStream player settings](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/res/xml/settings_player.xml#L59), [CloudStream gesture implementation](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerGestureHelper.kt#L200), [CloudStream PiP](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerPipHelper.kt), [CloudStream source priority](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/java/com/lagradost/cloudstream3/ui/player/source_priority/QualityDataHelper.kt), [CloudStream download settings](https://github.com/recloudstream/cloudstream/blob/3796406e636356f556c16e04e1da4e37d6a19038/app/src/main/res/xml/settings_general.xml#L20).

### Library, profiles, and tracking

- **Already present:** Orbit Android has profile-local favorites, watch statuses, and collections; the local-library import/export flow is documented. Desktop custom lists and CloudStream remote libraries are useful comparison points, but Orbit's local collections are not a missing feature.
- **Deferred until after Jellyfin:** additional tracker services and cross-device/cloud history sync. These would expand Orbit's account, privacy, and data-sync scope; revisit after Jellyfin.
- **Also deferred until after Jellyfin:** social features and manga/novel reading, as broader product-scope changes.
- **Review item:** desktop and Sozo offer profile PIN/kids features. Confirm what Android currently exposes before proposing parity, and do not equate a “Kids” label with actual content filtering.

### Explore, settings, and platform review

- Orbit Android has five top-level destinations and no dedicated Explore route. The current app still exposes provider feeds and search; legacy Explore/Catalog entry points resolve to Home/Search. CloudStream's Auras Explore/Catalog screens are customized reference features, so a dedicated Orbit Explore dashboard is optional product direction, not a CloudStream requirement.
- Desktop's Home feed has more visibility/order controls and richer settings. Android supports Home source ordering, but full section customization is not established here.
- Windows MPV/VLC, filesystem controls, keyboard shortcuts, and Discord Rich Presence are platform-specific; port equivalent outcomes only where Android use makes sense.
- Orbit's accepted Android appearance/layout is fixed and English-only. TV player acceptance is complete; phone TalkBack review and broader accessibility/localization remain separate follow-up topics.
- Android TV in-app D-pad acceptance is complete. Launcher rows are a separate OS integration and remain recommended for deferral. Jellyfin remains deferred as decided.

## Completed locally — unreleased

These approved Android changes and the desktop Home hero artwork/cache work are present in the coordinated local `1.0.0.13` candidate. Android acceptance remains summarized here; desktop implementation and package verification are recorded in the [2026-11-29 project status report](PROJECT_STATUS_REPORT_2026-11-29.md), the historical record for that build. No GitHub release, tag, or push was made.

- **Android TV Home:** six posters fit across the visible rail with larger TV-only cards; poster titles are 14sp and caption metadata is 11sp. Home captions place type left, year center, and rating right without provider attribution (the same content layout is used on phone at its phone size). The tested StreamPlay Home entries omit year, so the centered year is blank unless supplied by the Home feed. My Lists is 14sp, list tabs 13sp, Continue Watching/provider section names 14sp, and the redundant attribution under provider names is removed. The Home poster keeps only its teal lower-edge underline. The 30-second hero carousel wraps, pauses for hero/window focus, and updates in place without rebuilding shelves.
- **Phone and TV featured Home card:** show the title logo when available with text fallback; show media type/year, rating, runtime, and synopsis below the title; load selected-card details asynchronously and prefetch up to two upcoming cards across the combined provider carousel with a compact scoped cache and stale-result protection.
- **Android TV details and artwork:** higher-resolution hero/title artwork, provider-logo title display with a text fallback, the lower logo-to-actions group, reduced empty section gaps, the approved edge fade, episode-sheet metadata/layout, teal Similar Titles and red Cast/actor underlines, and title-page caption sizing/spacing are implemented.
- **Android TV non-Home typography:** fluid page-title, heading, body, supporting, metadata, and action roles now cover Downloads, Search, title details, and Settings. Home sizing is preserved; phone typography and phone card layout are unchanged.
- **Android phone and TV title playback:** title-page Play/Resume targets saved progress and the current/next playable series episode; long-press offers Start Over for the displayed episode; watched-state changes update the selected episode cue and playback target.
- **Artwork quality:** Android title artwork requests use higher-resolution TMDB image paths and Jellyfin image requests allow larger dimensions. Phone-specific image-pipeline sizing remains to be reviewed separately.
- **Android-wide source implementation:** Continue Watching actions and Clear All; Home quick-search reset and provider scoping; recent-query history; installed-plugin update checks; provider-aware source labels and source/quality preference; bounded live-network recovery; and validated IntroDB/AniSkip skip-segment discovery are present in the local source. Runtime acceptance is tracked below feature by feature.
- **Android player source implementation:** the persistent queued **Next episode** control is present and retains the final-minute prompt and natural-completion Auto Next behavior. TV Restart cancels a still-pending Next lookup and both TV episode actions use the shared rectangular focus state. TV player acceptance, including remote focus, seeking, no-next behavior, Auto Next, memory sampling, and trailer placement/focus, passed on the emulator. Phone-specific behavior is tracked below.
- **Provider trailer support:** provider trailer metadata and bounded resolution are present in the local source. Successful trailer resolution, immediate player handoff, playback, TV placement/focus, and Pixel progress/history suppression are verified. MobLand had no playable trailer from StreamPlay, so its graceful unavailable state was observed on the TV emulator and USB-connected phone.

Desktop Home hero now requests provider backdrop/logo data before metadata enrichment, prefetches the selected slide and next two items, retains backdrop metadata in a bounded persistent cache, and blurs the poster only when no backdrop is available. The desktop Help & Manual describes this behavior and the first-load/network caveat.

## Research references

- [Sozo official feature overview](https://github.com/professorDeveloper/sozo/blob/master/README.md)
- [Sozo Continue Watching actions](https://github.com/professorDeveloper/sozo/blob/master/lib/features/home/presentation/widgets/home_history_section.dart)
- [Sozo v3.2.0 release notes](https://github.com/professorDeveloper/sozo/blob/master/docs/releases/v3.2.0.md)
- [Pinned CloudStream v4.8.0 source](https://github.com/recloudstream/cloudstream/tree/3796406e636356f556c16e04e1da4e37d6a19038)
