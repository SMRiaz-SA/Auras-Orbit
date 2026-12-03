# Phone playback settings acceptance — 2026-12-01

The phone-only instrumentation run passed on `AurasOrbitPhoneAudit` (`emulator-5556`, Android 16). It verified that Speed cycles 1× → 1.25× → 1.5× → 0.75× → 1× and changes ExoPlayer's playback parameters, and Fit cycles Fit → Fill → Zoom → Fit and changes `PlayerView`'s resize mode. Both controls stayed in the existing Playback sheet after every cycle without opening a nested dialog.

Result: **2 tests passed, 0 failures**. The filtered logcat captured both test completion records and contained no `WindowLeaked` or fatal-exception entries. It was cleared before the run, then captured with `adb -s emulator-5556 logcat -d -v brief | Select-String -Pattern 'TestRunner|WindowLeaked|FATAL EXCEPTION'`. The test teardown dismisses the settings sheet before finishing the player.

The final run used `adb shell am instrument` directly against the phone AVD. This avoided Gradle's connected-device fan-out, which also selected the TV AVD and hit its installed-release/debug-version mismatch. APKs were installed with `adb install -r`; the test did not uninstall the app or clear the selected `Torrent QA` profile.

Evidence files:

- [Instrumentation output](instrumentation-output.txt)
- [Filtered instrumentation logcat](instrumentation-logcat.txt)
- [Debug APK assembly output](build-output.txt)

Command:

```powershell
adb -s emulator-5556 shell am instrument -w -r -e class com.auras.orbit.player.PhonePlaybackSettingsInstrumentationTest com.auras.orbit.test/com.auras.orbit.testing.OrbitIsolatedAndroidJUnitRunner
```
