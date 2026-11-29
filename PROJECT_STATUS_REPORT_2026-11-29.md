# Auras Orbit — release validation report

**As of:** 2026-11-29
**Scope:** Coordinated release `1.0.0.14`.

## Release disposition

The only functional fix in `1.0.0.14` is Android TV Home provider rail sizing: every TV Home provider rail uses a shared width based on the laid-out viewport, including rails without pagination state. Six cards fit evenly across the screen. Phone and desktop functionality are unchanged. The root desktop version and Android release version are aligned at `1.0.0.14`; Android version code is `100000014`.

This report replaces the `.13` validation summary on the main branch. The published `.13` record remains available in the `v1.0.0.13` tag and its release artifacts.

## Local build outputs

All files are under `desktop-app/build/outputs/`:

| Artifact | Size | SHA-256 |
| --- | ---: | --- |
| `Auras-Orbit-Setup.exe` | 229,768,758 bytes | `E5A22A131C4FD29695A9973FACC0C820EF5891B584108CA119702CF4ADA02FF0` |
| `Auras-Orbit-Portable-1.0.0.14.zip` | 276,104,066 bytes | `AA4F669965CE534C89F3F36B10DFB3C5D4BFB2D047D8AAED850DA81014650028` |
| `Auras-Orbit-Source-1.0.0.14.zip` | 94,149,298 bytes | `69BC5437F1A8EEC0D5A2AFDCD0767132E3A25DFA419CE8176CB88C6EE1804FF5` |
| `1.0.0.14.apk` and `Auras-Orbit.apk` | 71,470,922 bytes each | `7BD17F03AD4DB7290AA36C412417D2A7C8077017C0E4F6CD6EF412C2B903C68C` |

The APK verifier confirmed package `com.auras.orbit`, version `1.0.0.14`, code `100000014`, the established signer, and 16 KB alignment for all four 64-bit native libraries. Both APK output copies are byte-identical.

## Verification

- Android `:app:testDebugUnitTest` passed 225 tests with zero failures, errors, or skips.
- The local delivery helper passed formatting, desktop compilation and tests, shared-module tests, native tests, Windows distribution creation, installer compilation, legal-inventory checks, Android release packaging, and artifact verification.
- The installable Android APK and Windows portable archive contain no `.cs3` provider package or repository file; the app releases ship without preinstalled plugins or repositories.
- The TV emulator ran version `1.0.0.14`. Two Home provider rails showed six full-width cards each; every measured card was 248 px wide. D-pad focus moved across the row, and moving right beyond the sixth card scrolled to the next item while retaining focus.
- The TV emulator remains open on the Home provider rails.

The GitHub tag workflow will rebuild and verify the hosted Windows and Android release assets. Its publication result and hosted hashes will be recorded after it completes.
