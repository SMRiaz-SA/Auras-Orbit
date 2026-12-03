# TV emulator renderer inspection — 2026-12-01

The supplied PowerShell paste is an Android Emulator 37.2.13.0 startup log for `AurasTVAudit` (`emulator-5554`). It detects an NVIDIA GeForce RTX 3050, then reports that `opengl32sw` could not load, software OpenGL failed, and the emulator fell back to system OpenGL. Android still booted in 23.904 seconds. The log has 35 `Failed to find ColorBuffer` messages, 35 matching `Failed to bind to texture: invalid color buffer` messages, and two `UpdateLayeredWindowIndirect` failures.

Those are emulator/host rendering-surface diagnostics. They could explain blank or corrupted emulator surfaces, but this startup log does not report Orbit artwork requests, provider responses, or image decoding, so it cannot establish whether a poster URL or metadata response failed.

The TV AVD was relaunched using `-gpu swangle` as a runtime override; no AVD configuration file was edited. The [Home screenshot](home-swangle.png) shows the basic UI rendering, but the fresh `Inspection` profile has no Home sources selected, so poster loading remains unverified. The new launch's redirected emulator stdout/stderr files were empty, so the original ColorBuffer count could not be compared after the renderer change.

The same-version local TV release APK (`1.0.0.14` / code `100000014`) was reinstalled after Gradle's connected-test cleanup removed the package. Its pulled installed APK SHA-256 matches the local release APK. This reset the prior TV profile data; Orbit is now open on Home with the fresh `Inspection` profile. The version/hash/activity check is in [package-restoration.txt](package-restoration.txt).
