# Auras Orbit — project status report

**As of:** 2026-11-28
**Scope:** Local Android `1.0.0.13` candidate and unchanged desktop `1.0.0.12`.
**Publication:** This report records local build and emulator acceptance. It does not authorize publication.

## Current release disposition

The TV emulator's local-file picker limitation and real live-stream interruption testing are **unverified, non-blocking follow-ups**. The owner has confirmed that neither item is a release blocker for Android `1.0.0.13`.

- **TV local-file import:** The Android TV emulator routes the picker intent to the framework `DocumentsStub`, which returns without a usable file-selection screen. The Pixel AVD importer was exercised with the local verifier-fixed v719 candidate; the supplied canonical archive remains invalid as documented in the feature checklist. TV picker behavior remains unverified on a usable TV picker.
- **Live-stream recovery:** Retry-policy unit coverage passed, but no suitable live provider stream was available to test brief and sustained interruptions in playback. Runtime interruption behavior remains unverified.

These items remain visible in the [v1.0.0.13 feature checklist](V1.0.0.13_FEATURE_GAP_TODO.md) for follow-up, but they do not block release. Overall release readiness and publication authorization remain separate decisions.

## Android candidate

- Version: `1.0.0.13`, version code `100000013`; no version bump was made.
- Build: `:app:testDebugUnitTest` passed 216 tests; `:app:assembleRelease` succeeded.
- APK: [app-release.apk](android/app/build/outputs/apk/release/app-release.apk), 71,454,554 bytes.
- SHA-256: `C55540E1A99FD2CF610B76285F8645A4BC17FA3C25B8C88E59CDAFD326A3473E`.
- Installed on the TV emulator and Pixel 6 phone AVD. Both were left on Orbit Home with StreamPlay content loaded.
- Pixel AVD acceptance passed direct-MP4 preview display/cleanup, hidden-control double-tap rewind/advance, PiP seek/play/pause and exit, blocked-transfer cancellation cleanup, and Jellyfin fixture playback UI. TV episode playback, navigation, trailer placement, Auto Next, and recap-skip behavior were also exercised.
- The physical USB phone was not tested or modified; emulator acceptance was accepted for this work.

## Platform and scope

- Desktop remains `1.0.0.12`; no desktop code changes or desktop build were needed.
- Jellyfin, casting, and Zoom remain deferred.
- No commit, tag, push, GitHub publication, or release was made.

See the root and Android changelogs and [Android README](android/README.md) for the concise candidate summary.
