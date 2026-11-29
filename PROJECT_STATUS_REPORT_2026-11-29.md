# Auras Orbit — local deliverables report

**As of:** 2026-11-29

**Scope:** Coordinated local desktop and Android `1.0.0.13` candidate.

**Publication:** Local build only. No GitHub release, push, or tag was made.

## Release disposition

The latest public release remains `1.0.0.12`. Desktop `APP_VERSION` and Android `ORBIT_RELEASE_VERSION_NAME` are aligned at `1.0.0.13`; the Android version code is `100000013`. The legacy Android updater reference remains `1.0.0.06`.

The local package helper ran with `-SkipPublishedReleaseCheck`. Its local parity, bounds, legacy-version, signer, and package checks remained enabled; it did not query published releases or publish anything.

## Candidate scope

- **Desktop Home hero:** Check provider details for a backdrop before metadata-service enrichment; prefetch the selected slide and next two; retain bounded hero metadata and image results for later visits; preserve known-good artwork when refresh data is missing; show a blurred poster only when no backdrop exists. The desktop Help & Manual now has a “Home featured hero artwork” topic describing source order, background loading/cache behavior, the fallback, and availability caveats.
- **Android:** Current Home featured metadata and captions, View All spacing, title-page artwork and navigation updates, and silent Home rail pagination. The Android README and changelog summarize the platform-specific work; earlier emulator checks are recorded in the historical entries below.

## Local deliverables

All files are under `desktop-app/build/outputs/`:

| Artifact | Size | SHA-256 |
| --- | ---: | --- |
| `Auras-Orbit-Setup.exe` | 229,780,637 bytes | `09938CF57C4429B52B29D9179F912CA5E0FCE22126DDFAA128CA98C6AD666259` |
| `Auras-Orbit-Portable-1.0.0.13.zip` | 276,104,058 bytes | `CAAE5652FD9CC0C0CBF69693AEBAF727DA08895B57EBB43E8AC5D8178059C8AE` |
| `Auras-Orbit-Source-1.0.0.13.zip` | 94,147,236 bytes | `D38FAB55BEA886C14521B3EE02404525B801CE1A26CF9E426A80644298749385` |
| `1.0.0.13.apk` and `Auras-Orbit.apk` | 71,470,943 bytes each | `2A5F7C2ED6C44BB768C76B2834D9F6004678F8FDEB2FAF32D349FB90B81BFF91` |

The APK verifier confirmed package `com.auras.orbit`, version `1.0.0.13`, code `100000013`, the established signer, and 16 KB alignment for all four 64-bit native libraries and the APK ZIP layout. Both APK output copies match the verified release APK.

## Verification

- The local delivery build passed formatting, desktop compilation, shared module tests, `:library:jvmTest`, `:desktop-app:test`, `:desktop-app:nativeTest`, native bridge compilation, Windows distributable creation, installer compilation, and portable/legal-inventory checks.
- Android `:app:testDebugUnitTest` passed 223 tests with zero failures, errors, or skips; `:app:assembleRelease` succeeded.
- The final packaged desktop app showed version `1.0.0.13`; its Help & Manual search returned the new Home hero artwork topic, and the article showed the corrected backdrop/enrichment order and fallback explanation.
- Android release compilation emitted pre-existing deprecation and redundant-condition warnings in trailer/provider compatibility code. Desktop compilation emitted a redundant safe-call warning and Coil experimental-API opt-in warnings in the updated Home hero carousel; the build and tests passed.
- The newly built APK was not installed on devices during this packaging pass. Prior `.13` emulator acceptance remains documented in the earlier Android report and changelog entries; those checks do not claim verification of these exact package bytes.

## Open follow-ups and deferred work

The TV emulator local-file picker and live-stream interruption recovery remain unverified, non-blocking follow-ups. The owner has confirmed they are not release blockers. Jellyfin, casting, and Zoom remain deferred.

See [the feature checklist](V1.0.0.13_FEATURE_GAP_TODO.md) and platform changelogs for the full scope and historical device evidence. This candidate remains local and unpublished.
