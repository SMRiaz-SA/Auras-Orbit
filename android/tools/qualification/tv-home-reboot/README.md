# TV Home reboot qualification

Use only the disposable queueRender TV package. Build the matching APKs with
`-PorbitQueueRenderAndroidTest=true` and install them for the disposable user.
The test never runs without both opt-in arguments.

Run each phase separately with the actual instrumentation component reported by
adb shell pm list instrumentation. Replace SERIAL and RUNNER accordingly.

    adb -s SERIAL shell am instrument -w -e class com.auras.orbit.tvhome.TvHomeRebootQualificationTest -e orbitTvRebootFixture true -e orbitTvRebootPhase seed RUNNER
    adb -s SERIAL reboot
    adb -s SERIAL wait-for-device

Wait for sys.boot_completed=1 and user unlock. Do not launch Orbit or run
instrumentation yet. Capture adb shell dumpsys activity broadcasts and
adb shell pidof com.auras.orbit.queuerender. Look for delivery of
android.intent.action.BOOT_COMPLETED to TvHomeBootReceiver. Where the TV provider
allows shell reads, query the package's watch-next, preview and channel rows
before starting instrumentation. Save the evidence with the report.

    adb -s SERIAL shell am instrument -w -e class com.auras.orbit.tvhome.TvHomeRebootQualificationTest -e orbitTvRebootFixture true -e orbitTvRebootPhase verify RUNNER
    adb -s SERIAL shell am instrument -w -e class com.auras.orbit.tvhome.TvHomeRebootQualificationTest -e orbitTvRebootFixture true -e orbitTvRebootPhase cleanup RUNNER

Always run cleanup after seed, including after failure. Seed refuses existing
Orbit launcher rows or an enabled existing profile. It records a persistent
journal, creates a disposable profile and publishes synthetic rows. Cleanup restores the
previous profile and removes only the synthetic profile and its watch data.
If cleanup fails, preserve the journal and retry cleanup on the same install.

Verification checks that the published keys remain resolvable after boot or
replacement. OrbitApplication.onCreate also schedules reconciliation, so verify
alone cannot establish receiver causality or prove republication. Capture boot
receiver delivery and rows before starting instrumentation. If delivery or
pre-instrumentation restoration cannot be observed, report it as unverified.

## Package replacement phase

After seed, perform an in-place install of the same signed package with
adb install -r, preserving its data. Ensure lastUpdateTime advances. Do not
launch Orbit before capturing package-replaced broadcast delivery and the
restored rows. Run

    adb -s SERIAL shell am instrument -w -e class com.auras.orbit.tvhome.TvHomeRebootQualificationTest -e orbitTvRebootFixture true -e orbitTvRebootPhase verifyReplacement RUNNER

The phase requires lastUpdateTime greater than the seed timestamp and checks
the same restored keys and settings without scheduling reconciliation. Run
cleanup afterward. Application startup can also schedule sync, so capture
broadcast and provider evidence before instrumentation as with reboot.
