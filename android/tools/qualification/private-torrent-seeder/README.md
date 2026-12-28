# Private torrent playback fixture

The host fixture binds TCP 127.0.0.1:18764 (tracker) and 127.0.0.1:18765
(peer). Android Emulator maps 10.0.2.2 to the host loopback. The torrent
has its private flag set, one deterministic 64 KiB file, and only the
local tracker. The seeder disables DHT, trackers and port forwarding.

With the pinned Go toolchain on PATH, from
android/third-party/torrentserver/upstream:

    go build -o <temporary-directory>/orbit-seeder.exe <path-to>/main.go
    <temporary-directory>/orbit-seeder.exe

Wait for ORBIT_METAINFO_BASE64 to appear. Keep the process running.
Install the app and matching Android test APK on the disposable emulator,
then identify the runner with adb shell pm list instrumentation and run

    adb -s <serial> shell am instrument -w -e class com.auras.orbit.player.OrbitPrivateTorrentPlaybackInstrumentationTest -e orbitPrivateTorrentFixture true <test-package>/<runner>

The test constructs the same private metainfo locally, stages it in app
storage, grants consent through the test callback, and compares the entire
authenticated stream to the expected bytes. Without the opt-in argument it
is skipped. Stop the host fixture with Ctrl+C. This setup is specific to
the Android Emulator host alias and has not been qualified on a physical
device. No public torrent is used.

For P03, start the same executable with `-mode delay` to hold payload reads
for ten seconds from the first request, then run the healthy byte-integrity
instrumentation test above. Start with `-mode stall` for an indefinitely
held request (each read has a 180-second safety limit). Run
`com.auras.orbit.player.OrbitPrivateTorrentStallP03InstrumentationTest`
with `-e orbitPrivateTorrentStall true` to exercise cancellation. Enter
`resume` on the seeder's standard input to release a stalled peer and
exercise recovery with the byte-integrity test. The modes share the same
private metainfo and fixed loopback endpoints. Restart the seeder between
scenarios and stop it after qualification.

The stall test checks cancellation after a five-second blocked read. It
does not establish the native player's full buffering watchdog deadline.

For uncached recovery, pass `-nonce <lowercase-alphanumeric-id>` to the
seeder and `-e orbitPrivateTorrentNonce <same-id>` to the byte-integrity test.
The seeder emits `ORBIT_PAYLOAD_BLOCKED` on the first delayed or stalled read.
For a stall, wait for that signal before entering `resume`. Enter `stop` to
shut down gracefully and remove the fixture's temporary directory.

