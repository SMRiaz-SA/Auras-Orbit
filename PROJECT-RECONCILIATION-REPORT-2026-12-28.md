# Auras Orbit — full project reconciliation and qualification report

**Status snapshot:** 2026-12-28, before GitHub publication

**Repository:** Auras Orbit (`SMRiaz-SA/Auras-Orbit`)

**Branch:** `main`

**Candidate:** Windows and Android release build `1.0.0.36`

This report records the qualification and project state at the pre-publication cut. At that point, GitHub's latest release was `1.0.0.35`; the candidate had not yet been pushed, tagged, or published. The version-free commit and GitHub workflow sequence are documented in [RELEASE-PUBLISHING.md](RELEASE-PUBLISHING.md).

## Executive status

All planned app qualification areas passed for the release candidate. Android passed live provider selection and attribution, a live AurasRepo provider, torrent playback and seeking, cold resume, Tamil local-file playback, Back cancellation during active torrent acquisition, and torrent cleanup. Windows passed portable torrent playback and seek, cold restart and process cleanup, visible cancellation and cache cleanup, provider discovery and source switching, and local Tamil playback with user-confirmed audio. The native MPV integration failover test passed; the user also confirmed repeated visible source failover tests. Provider links that fail at their endpoint are provider availability results.

The full local deliverables closeout passed 730 JUnit tests with zero failures, errors, or skips, plus the Go suites, formatting, desktop JVM/native tests, JNI compilation, Android release checks, packaging, and integrity checks. The candidate is qualified locally. GitHub publication remained the release step after this report's cutoff.

## Qualification ledger

| Area | Result | Recorded evidence |
| --- | --- | --- |
| Android release APK identity | **PASS** | APK SHA-256: `1E7420AA3CA5004A91C496EB9D2081B3D85556E10AE95381C6E3F6CF2D3B8416`; signing certificate SHA-256: `92647a8d29d7eeca8d51ba91344fe1eb46ac46bccb46d2a88be3998a9b39b344`. |
| Android provider source attribution and selection | **PASS** | Displayed source attribution, selected provider/source/URI, and Media3 attribution agreed. |
| Android live provider | **PASS** | The signed qualification runner exercised the AurasRepo plugin and provider result. |
| Android cold resume | **PASS** | A stale saved source failed closed to source choice; unavailable links errored; the matching StreamPlay link rendered video and advanced. |
| Android torrent playback | **PASS** | Viewpoint BTIH magnet reached decoded playback and passed seek checks. |
| Android cancellation and torrent cleanup | **PASS** | Back was exercised during active acquisition. The player exited, the session was released, the session count returned to baseline, and the engine became inactive. |
| Android Tamil local-file playback | **PASS** | The unchanged fixture hash matched; a video frame rendered, the timeline advanced, an audio track was selected, and the player exited cleanly. Audible output was not independently recorded on Android. |
| Windows portable torrent playback, seek, restart, and cleanup | **PASS** | First frame and seek passed; playback resumed after cold restart; normal and forced process exit cleanup and stale-session recovery passed. The live-tested runtime embedded JAR SHA-256 is `1552960948BF48F32936D1E1760D89D1E1DDF955324FADCBE884D9BF4DF69F5F`. |
| Windows visible Cancel and cache cleanup | **PASS** | Visible Cancel stopped an active torrent request; MPV terminated and TorrServer closed the matching cache. |
| Windows provider UI | **PASS** | Provider discovery, results, manual source selection, playback, and saved-position recovery passed. The user confirmed repeated visible automatic provider-source failover tests. |
| Windows MPV failover integration | **PASS** | A controlled primary endpoint returned HTTP 503; the alternate source returned ranges, decoded video, and carried playback position forward. |
| Windows Tamil local-file playback and audio | **PASS; audible output user-confirmed** | The portable rendered 1280×718 video and advanced from 0:05 to 1:10 of 2:22. `Audio 1 (Stereo)` was selected and unmuted at 100%; the user confirmed the sound was fine. |
| Full local deliverables build | **PASS, 730 tests** | Zero test failures, errors, or skips; Go suites, formatting, desktop/JNI, Android release checks, archives, installer, and integrity checks passed. |

Raw screenshots, device logs, workflow output, and the local build folder are not linked from this tracked report because they are local-only and ignored by Git. The verified local artifact names and SHA-256 values are recorded in [the release publishing guide](RELEASE-PUBLISHING.md); the Android fixture attribution is tracked at [android/app/src/androidTest/assets/README.md](android/app/src/androidTest/assets/README.md).

## Reconciled project scope

The candidate changes span Android torrent acquisition and playback, source identity and resume ownership, patched TorrServer tracker/redirect/storage lifecycle, Windows torrent acquisition and cleanup, MPV state and failover, download and plugin network handling, shared stream proxy and path code, packaging, qualification tooling, and release documentation.

### Android and shared playback

Resume refresh and persistence are bound to the selected provider and unique link fingerprint. Another provider's fingerprint is not stored under the saved title owner. The signed Android qualification package includes source-selection, live-provider, torrent-playback, Tamil-file, and active-acquisition cancellation checks. Device qualification ran under disposable user 13; user 0 was not used.

The current magnet path reached decoded playback and passed seek checks. Back cancellation was sent only after active fetch/session/engine work was observed. Cleanup returned session state to baseline and left no active engine operation.

### Windows and packaged runtime

The portable runtime passed direct magnet playback, seek, cold restart, process/session cleanup, visible acquisition cancellation, provider source discovery and selection, and local file playback. The final rebuilt portable embeds the same desktop JAR digest as the live-tested runtime. Automatic failover passed the bundled MPV integration test and was confirmed in repeated visible Orbit tests by the user. A provider endpoint returning an error remains an unavailable provider result.

### Repository and local artifacts

- At this report's cutoff, the release candidate was on `main`; the separate `experiments/Meta` worktree was clean.
- Local qualification evidence and build outputs remain local and are not tracked in Git.

## Known supported boundaries

- Android requires API 26; API 23 restoration has not been qualified.
- The pinned MatriX torrent backend does not implement BEP19 WebSeed fetching or magnet URL-fetch extensions.
- Third-party provider outages and links that return no metadata or media remain provider availability outcomes; they do not change the passing app qualification results above.

## Final disposition at the report cutoff

The current candidate passed the recorded Windows and Android qualification gates and the full local deliverables build. No app qualification item remained open at the cutoff. The only release operation still pending was GitHub publication: push the candidate to `main`, wait for green main CI, tag that exact main commit, wait for Release Tag Validation, then publish the locally verified assets. The release workflows and verified artifact identities are in [RELEASE-PUBLISHING.md](RELEASE-PUBLISHING.md).
