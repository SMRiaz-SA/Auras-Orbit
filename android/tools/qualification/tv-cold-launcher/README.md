# TV cold launcher fixture

Use a disposable TV user with the queueRender package only. Build and install the
matching queueRender app and instrumentation APKs using the repository's
`-PorbitQueueRenderAndroidTest=true` lane. The fixture refuses an existing add-on
registry, Orbit TV rows or enabled active-profile projection. No production
network policy is changed. The queueRender network configuration permits
cleartext to `127.0.0.1` only for this endpoint.

From `android`, start the host server with a playable MP4 of at least five seconds.
Keep it running through every cold launch. Substitute the serial and absolute media
path below. Use Python 3 (`py -3` on Windows).

    py -3 tools/qualification/tv-cold-launcher/stremio_fixture.py --media C:\path\to\fixture.mp4
    adb -s SERIAL reverse tcp:18765 tcp:18765
    adb -s SERIAL shell pm list instrumentation

Use the instrumentation component targeting `com.auras.orbit.queuerender` as
`RUNNER`. Run seed once, then inspect `OrbitTvStremioCold` logcat for the four
opaque keys. The fixture creates a disposable profile and installs the local
manifest through the normal Stremio registry. Two watch rows and two distinct
featured rows are published. The server supplies movie and episode metadata,
stream responses and byte-range MP4 delivery.

    adb -s SERIAL shell am instrument -w -e class com.auras.orbit.tvhome.TvHomeStremioColdFixtureTest -e orbitTvStremioFixture true -e orbitTvStremioPhase seed RUNNER
    adb -s SERIAL logcat -s OrbitTvStremioCold:I

For each key, force-stop `com.auras.orbit.queuerender` and launch the actual
published launcher row. Capture UI and server requests, including the matching
metadata and stream request and player playback. A key can also be launched with
the published `intent_uri` from the TV provider if launcher UI is unavailable.
Do not run instrumentation between force-stop and the launch. The optional
verify phase checks persisted row ownership and key resolution, and does not prove
playback by itself.

    adb -s SERIAL shell am instrument -w -e class com.auras.orbit.tvhome.TvHomeStremioColdFixtureTest -e orbitTvStremioFixture true -e orbitTvStremioPhase verify RUNNER
    adb -s SERIAL shell am instrument -w -e class com.auras.orbit.tvhome.TvHomeStremioColdFixtureTest -e orbitTvStremioFixture true -e orbitTvStremioPhase cleanup RUNNER
    adb -s SERIAL reverse --remove tcp:18765

Always run cleanup after seed, even if qualification fails. Keep the same package
and user until cleanup succeeds. Cleanup restores the previous profile and removes
the owned add-on and fixture progress. If cleanup fails, retain the journal and
retry cleanup on the same disposable install. Stop the host server after cleanup.

## Automated route checks

With the matching queueRender app and test APK installed on a disposable TV
emulator, start the fixture server and redirect its stderr to a file. Use that
file as ServerLog. Get the runner name from `adb shell pm list instrumentation`.
Run the following from the Android directory in PowerShell, substituting the
emulator name, serial, runner and paths.

    .\tools\qualification\tv-cold-launcher\verify-routes.ps1 -Serial emulator-5554 -ExpectedAvd DisposableTv -Runner PACKAGE/RUNNER -ServerLog C:\temp\fixture.log -EvidenceDirectory C:\temp\tv-routes

The script seeds a fresh disposable profile for each route, launches the
published URI after a force-stop, and checks for the matching stream and media
requests. It cleans up each seeded profile and removes the adb reverse mapping.
Use `-CaptureScreens` to save player and Back screenshots for inspection.
Actual launcher UI visibility and selection still require manual qualification.