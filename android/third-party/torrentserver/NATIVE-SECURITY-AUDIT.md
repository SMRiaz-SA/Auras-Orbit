# Native security audit

## Qualification update — 2026-12-26

The required four-class Android instrumentation subset passed 20/20 tests against the signed 1.0.0.36 qualification package on a disposable Android user. A separate invocation omitted the required disposable-user ID and failed its qualification guard; it must not be counted as a product failure or as a passing run. Live peer egress and reachable-swarm torrent playback remain unverified.

The existing local Windows MatriX.152 bundle reports two full-server test failures: `TestMigrateWAFListsWriteFailureKeepsFiles` and `TestSaveUploadedAndInspect`. Its manifest matched the Windows source patch and executable at the time that bundle was built; it predates the final IPv4 and key-protection repairs. The latest Windows source now passes both full Go suites with no failures, and its native binary SHA-256 is `1fc76d9493a06b22643c3db7239ba5e9f9bca799975126458a5c55931a68bac8`. Current Windows patch hashes are matrix `62a68aad31ef51cd7f5c8210129cba9572ee7c22639022fb8077f1a9eac0ff4a` and dependency `f0e0344a286eb0f1c2291a69222588c3c8a57bdc967d40a577d37a24a354ba09`; the manifest and binary pair match. The separate Android patch `android/third-party/torrentserver/orbit-loopback.patch` is not the Windows build input. Android's current `orbitIPBlocklist.Lookup` already selects a dedicated IPv4 range list after `ip.To4()`, so the Windows dependency fall-through does not apply to that code path. This source inspection does not qualify live Android torrent playback.

## Current source and artifact identity

The current source patch SHA-256 is
`1808948F8A45A99F6B3C3BFC74F3A77124B0ED1699E0EA9810CCA7440153D0D8`.
The currently checked-in AAR SHA-256 is
`1AC5E975DFC5C60E14DFE9C49A46F0A7978F40689996A5C8CB8A3C0D818F6481`.
This AAR was rebuilt from the current cumulative source patch with Go 1.27.5, pinned
`golang.org/x/mobile` `v0.0.0-20261210021432-8278c22f72ca`, and NDK 28.2.13676358. ZIP integrity
checks passed. `llvm-readelf` found four `LOAD` segments for each of `armeabi-v7a`, `arm64-v8a`,
`x86`, and `x86_64`, all aligned to `0x4000` (16 KiB). The previous checked-in AAR SHA-256
`2D14F2E674184BA2FE386518AD783AE343A12C119C7542938CE17C2313738ED4` is preserved in the final
candidate evidence folder.

The four native libraries use `-trimpath` and were built from a neutral source root. Their Go
build metadata contains no per-user Windows source path.

## Current source inspection

The source binds the listener to `127.0.0.1` in `upstream/server.go`.
`upstream/web/server.go` preserves the process management token for all routes and adds an
in-memory per-session capability requirement for `/stream`, including `stat`. Capabilities are
registered and revoked through the globally authenticated `/orbit/session` route, and each is
bound to one infohash and file index. Java sends the capability only in a request header.
`upstream/web/api/route.go` registers Orbit stream routes in the authenticated route group.

`verification/orbit_security_local_test.go` exercises authentication and readiness using a local Go
HTTP server and the `/echo` route. Its presence alone is not a test result. The Android
instrumentation class at
`android/app/src/androidTest/java/com/auras/orbit/player/OrbitTorrentServerSecurityInstrumentationTest.java`
checks active-route access, changed hash/index, missing or wrong process token, post-release
revocation, same-hash session handling, and queued-callback cleanup. Those checks were included in
the signed 1.0.0.36 qualification subset, which passed 20/20 tests across four required classes on
2026-12-26. A separate invocation omitted the required disposable-user ID and failed its
qualification guard; that is a harness setup error, not a product failure or passing evidence.

The passing instrumentation is deterministic packaged-runtime evidence for the tested routes and
lifecycle. It does not establish peer egress behavior or playback from a reachable live swarm.
Those runtime areas remain open.

## Blocklist and tracker destination follow-up — 2026-12-25

The independent source audit found Android server startup did not create a `blocklist` file, while
the native `BTServer.configure()` ignored `ReadBlockedIP()` errors. The earlier tracker code also
left a DNS rebinding gap: no-port HTTP trackers retained hostnames, and UDP trackers dialed the URL
host directly after a separate lookup. A missing list left peer and tracker filtering disabled.

Current source now atomically writes the exact versioned dual-stack list before `TorrServer` starts.
The bytes are checked after commit. The native parser rejects missing/oversized/non-regular files,
unknown or duplicate headers, malformed/non-canonical CIDRs, unsorted/overlapping ranges, missing
address-family coverage, and lists that block public control addresses. The policy blocks every
address in 192.0.0.0/24 except globally reachable 192.0.0.9 and .10. Go and Android tests cover
blocked boundary points .11, .169, .172 and .255 and the public .9/.10 controls. The broader
2001::/23 range carves out the globally reachable 2001:1 host addresses,
2001:3::/32, 2001:4:112::/48, 2001:20::/28 and 2001:30::/28. Lookup handles IPv4-mapped IPv6
values through the IPv4 policy. `BTServer.Connect()` returns an initialization error before
creating a torrent client if the policy cannot be parsed and validated.

The vendored local torrent dependency adds `ClientConfig.TrackerDialContext` to the actual HTTP
transport. Every connection resolves and validates its entire address set, rejects the dial if any
answer is blocked, then dials a validated numeric IP. Redirect destinations pass through the same
callback, preventing the transport from resolving an unvalidated hostname. UDP/HTTP/HTTPS tracker
URLs are pinned to the previously validated IP; omitted ports become 80 for UDP/HTTP and 443 for
HTTPS. Original HTTP Host and TLS ServerName remain intact. HTTPS now verifies certificate chains
and hostnames. Tracker HTTP proxying fails closed because a proxy hides its final destination.
Android also rejects blocked tracker IP literals before native startup.

Targeted native tests passed with Go 1.27.5:

- `go test ./torr/utils ./torr ./web/api -count=1` — `torr/utils` and `torr` passed; `web/api`
  compiled and has no test files.
- `go test . -run TestOrbitTrackerURLPinsNoPortTrackersToValidatedAddress -count=1` from
  `upstream/torrent-dependency` passed.
- Policy tests cover missing, empty, malformed, unsorted and overlapping files; the added IPv4 and
  IPv6 special-use ranges; IPv4-mapped private and public IPv6 forms; and globally reachable
  exceptions. The native HTTP tracker fixture denies private no-port DNS before any dial, allows a
  public scripted control, denies a private redirect before its dial, and verifies trusted versus
  self-signed HTTPS certificates. The UDP test checks no-port pinning and default-port selection.
- Native removal testing verifies refusal while a stream reader is open and successful removal after
  the reader closes. A barrier race test repeats concurrent close/open admission 50 times and checks
  that removal cannot succeed with a newly admitted reader. Preload readers now use the same tracked
  reader admission path, so removal sees their active count. Existing missing-policy startup failure
  testing still passes.
- `BTServer.Connect()` failed before client construction when the required blocklist was missing.

Android instrumentation source asserts the exact versioned policy, same-stream wrong/missing
process-token rejection, transient revocation retry with staged-file retention and eventual direct
`/stream` and `stat` denial, and same-hash start/removal interleaving. The signed qualification
subset passed 20/20 on 2026-12-26. This supersedes the earlier source-only note that those tests had
not run. Runtime peer egress and live torrent behavior remain open; no reachable live peer fixture
was exercised in that qualification.

## Historical results (2026-12-16 artifacts)

The earlier audit record used these now-superseded hashes:

- Packaged AAR SHA-256: `5A91D067F45073625F3FBEC01E5FE9485B33C3282FA3214BCD91F79FEEA1F094`
- Source patch SHA-256: `47C1FF5A4AA934675DDE38109BD93AEEF2BCDCE11FA92C578396E469072AFD65`

That record reported a local `/echo` fixture pass, clean `govulncheck` results,
and 16 KiB `LOAD` alignment for four ABIs. The retained `verification/` directory
contains build-info text with local source paths redacted, resolved-module and OSV
data, and the fixture source. It
does not contain the reported command output or a record tying those checks to the
current artifact hashes. Treat those results as historical reports for the prior
artifact set, not as findings for the current AAR.

The earlier fixture only exercised the local Go HTTP handler and `/echo`; it did not
start the packaged Android native listener or issue stream requests. It cannot prove
runtime stream authentication.
