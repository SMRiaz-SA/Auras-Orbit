# Signed release qualification

Build with PowerShell from this directory using `./build.ps1`. The script creates a new temporary Android checkout, copies the qualification tests and builds the release instrumentation APK offline. It uses the existing local release signer configuration. The script does not install anything or modify the production checkout. The test APK targets the current source candidate. Verify its version and certificate against the matching signed candidate before installation. Testing an older archived release requires separate compatibility verification.

Verify the test APK against the matching candidate APK with Android SDK `apksigner verify --verbose --print-certs` before installation. Both must have the same certificate. Use a separate disposable Android user with a nonzero ID. Never run these tests in the primary user. The test guard requires the actual user ID to match the explicit `disposableUserId` argument.

## Runtime procedure

The matched catalogue fixture requires the local server in `android/tools/qualification/tv-matched-catalogue/stremio_fixture.py` and `adb reverse tcp:18766 tcp:18766`. Install the matching candidate and the test APK for the disposable user using the device's supported installation procedure. Substitute the actual nonzero user ID for USER below. Run each command separately and inspect its output.

```powershell
adb shell am instrument --user USER -w -e disposableUserId USER -e class com.auras.orbit.performance.OrbitMatchedCatalogueFixtureTest -e matchedCataloguePhase seed com.auras.orbit.qualification.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument --user USER -w -e disposableUserId USER -e class com.auras.orbit.performance.OrbitMatchedCatalogueFixtureTest -e matchedCataloguePhase verify com.auras.orbit.qualification.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument --user USER -w -e disposableUserId USER -e class com.auras.orbit.ui.OrbitShellEnduranceInstrumentationTest com.auras.orbit.qualification.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument --user USER -w -e disposableUserId USER -e metadataSoak true -e class com.auras.orbit.performance.OrbitReleaseMetadataSoakTest com.auras.orbit.qualification.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument --user USER -w -e disposableUserId USER -e class com.auras.orbit.performance.OrbitMatchedCatalogueFixtureTest -e matchedCataloguePhase cleanup com.auras.orbit.qualification.test/androidx.test.runner.AndroidJUnitRunner
```

The optional profile-switch check uses `-e profileSwitch true -e class com.auras.orbit.performance.OrbitReleaseProfileSwitchTest` with the same runner and disposable user. It creates and removes a second fixture profile and verifies cache isolation over 100 switches. The seed guard inspects initialized database tables read-only and refuses populated tables.

The soak runs for at least 30 minutes and logs periodic cache read/write counts, Java and native heap, and database/WAL lengths under `OrbitReleaseSoak`. Capture logcat separately. Shell endurance covers directional input and route cycles. Long playback seeking requires separate runtime qualification.

## Build evidence

The initial isolated build and subsequent soak build succeeded offline. The final test APK SHA-256 was `4BE6C4D233452463B11669BC45ECF0B77F67E6E51B5E46FC6585FD62757178A6`. The archived release SHA-256 was `16CF7201204E0DB034A3AB7E5E9AEA819EBD786FE3069E9998D88EE86F44295C`. Both verified with APK Signature Scheme v2 and certificate SHA-256 `92647a8d29d7eeca8d51ba91344fe1eb46ac46bccb46d2a88be3998a9b39b344`. Manifest inspection confirmed target `com.auras.orbit` and runner `androidx.test.runner.AndroidJUnitRunner`. Runtime execution remains unverified.


