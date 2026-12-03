# Auras Orbit — project status report

**As of:** 2026-11-28
**Scope:** Local Android `1.0.0.13` candidate and unchanged desktop `1.0.0.12`.
**Publication:** This report records local build and emulator acceptance. It does not authorize publication.

## Current release disposition

The TV emulator's local-file picker limitation and real live-stream interruption testing are **unverified, non-blocking follow-ups**. The owner has confirmed that neither item is a release blocker for Android `1.0.0.13`.

- **TV local-file import:** The Android TV emulator routes the picker intent to the framework `DocumentsStub`, which returns without a usable file-selection screen. The Pixel AVD importer was exercised with the local verifier-fixed v719 candidate; the supplied canonical archive remains invalid as documented in the Android feature gap register. TV picker behavior remains unverified on a usable TV picker.
- **Live-stream recovery:** Retry-policy unit coverage passed, but no suitable live provider stream was available to test brief and sustained interruptions in playback. Runtime interruption behavior remains unverified.

These items remain visible in the [Android feature gap register](ANDROID_FEATURE_GAP_REGISTER.md) for follow-up, but they do not block release. Overall release readiness and publication authorization remain separate decisions.

## Android candidate

- Version: `1.0.0.13`, version code `100000013`; no version bump was made.
- Build: `:app:testDebugUnitTest` passed 216 tests before the latest featured-metadata change; `:app:assembleRelease` succeeded afterward. Unit tests were not rerun after that change.
- APK: [app-release.apk](android/app/build/outputs/apk/release/app-release.apk), 71,470,928 bytes.
- SHA-256: `65F6F56914A13413A1C5216DE30E8488F4B06434AC108CE898A2FAC5FF8E1F78`.
- Installed on the TV emulator and Pixel 6 phone AVD at `1.0.0.13` / code `100000013`. Both were left on Orbit Home. New emulator Home check: TV selected featured cards showed artwork/logo/metadata within the 300 ms capture; on phone, a confirmed lookahead item showed fallback title/basic metadata at 300 ms and the complete hero by 1.2 s. No crash or ANR was found in the sampled logs. The phone's roughly one-second transition means prefetch has not yet been shown to eliminate the delay there. Screenshots confirm gold stars on Home hero cards and poster captions on both AVDs. Poster captions align type left, year center, and rating right; the tested StreamPlay Home items omit year although Street Fighter details provides 2026.
- Pixel AVD acceptance passed direct-MP4 preview display/cleanup, hidden-control double-tap rewind/advance, PiP seek/play/pause and exit, blocked-transfer cancellation cleanup, and Jellyfin fixture playback UI. TV episode playback, navigation, trailer placement, Auto Next, and recap-skip behavior were also exercised.
- The physical USB phone was not tested or modified; emulator acceptance was accepted for this work.

## Platform and scope

- Desktop remains `1.0.0.12`; no desktop code changes or desktop build were needed.
- Jellyfin, casting, and Zoom remain deferred.
- No commit, tag, push, GitHub publication, or release was made.

See the root and Android changelogs and [Android README](android/README.md) for the concise candidate summary.
