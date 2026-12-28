# Orbit Torrentserver source and build

## Provenance

The pristine upstream base is the official [`recloudstream/torrentserver` commit
`7861970e038b35cd8c6918384e49caf26903e09e`](https://github.com/recloudstream/torrentserver/tree/7861970e038b35cd8c6918384e49caf26903e09e),
which matches the read-only compatibility record at
[`android-reference/app/libs/torrentserver-7861970-16kb.md`](../../../android-reference/app/libs/torrentserver-7861970-16kb.md).

The checked-in `upstream/` directory is **not pristine upstream**. It is the Orbit-patched
working snapshot based on that exact commit. `orbit-loopback.patch` is the complete diff from a
clean checkout of the pinned commit to this snapshot. To reproduce it, check out the pinned
commit and apply the patch from the source repository root:

```sh
git clone https://github.com/recloudstream/torrentserver.git torrentserver
cd torrentserver
git checkout --detach 7861970e038b35cd8c6918384e49caf26903e09e
git apply /path/to/orbit-loopback.patch
```

The upstream prebuilt AAR is intentionally omitted and is not a runtime dependency. Orbit builds
the native library from the patched Go source.

## Orbit changes

- Bind `net.Listen` to `127.0.0.1` and retain that same listener through startup. Pass it directly
to `http.Server.Serve`; do not close and rebind the selected port. Startup returns success only
after an authenticated `/echo` readiness request reaches the serving HTTP server. Orbit's Java
wrapper performs its own authenticated `/echo` check as well.
- Require the in-memory `X-Orbit-Torrent-Token` on every local HTTP route. `/stream` requests,
including `stat`, also require an `X-Orbit-Torrent-Session` capability registered for that exact
infohash and file index. The capability is sent only in a request header and revoked on session
release; it is not written to a URL, preference, log, or command line. Wildcard CORS and request
logging are removed.
- Keep the management token for authenticated session registration and revocation at
`/orbit/session`. Session capabilities are process-local and never authorize management routes.
- Keep only the Orbit add and stream routes. Disable tracker-list retrieval, tracker mutation,
metadata migration, viewed-state writes, and torrent metadata persistence. Magnets and query
strings are not logged or persisted by the engine.
- Keep native loading explicit through the pinned `upstream/fixed_classes`; the Orbit binding
stub exports only `startTorrentServer(String, long, String)` and has no native stop method.

- Before native startup, Android atomically provisions the private cache directory with the exact versioned `Auras Orbit peer exclusions v1` dual-stack CIDR list. Native startup fails closed when the policy is missing, oversized, malformed, unsorted, overlapping, incomplete, or overbroad.
- The pinned torrent module source is carried under `upstream/torrent-dependency/` and selected by the local `replace` in `upstream/go.mod`. It is copied from `github.com/tsynik/torrent` v1.2.13 (module path `github.com/anacrolix/torrent`) with Orbit's scoped tracker transport changes. Keep this directory in every source archive; a missing fork makes the local replacement unbuildable.
- `ClientConfig.TrackerDialContext` validates every HTTP(S) tracker transport destination, resolves hostnames per connection, rejects blocked or malformed answers, and dials only the validated IP literal. Redirect destinations use the same callback. Tracker HTTP proxying fails closed because the proxy hides its final destination. Tracker URLs are pinned to their validated IP for UDP, HTTP and HTTPS; default ports are 80 for UDP/HTTP and 443 for HTTPS, with original HTTP Host and TLS ServerName kept separately. HTTPS uses normal certificate verification.
- Peer candidates use the same dual-stack blocklist. Android rejects private/reserved tracker literals early. The policy blocks every address in 192.0.0.0/24 except globally reachable 192.0.0.9 and .10, and carves globally reachable allocations out of the broader 2001::/23 rule.
- Parsed IPv4 and IPv6 ranges are kept in separate, family-specific sorted lists. This avoids the dependency `iplist` implementation's IPv4-to-mapped-IPv6 fallback from matching public IPv4 addresses against IPv4 ranges.

## Native cleanup and tracker egress qualification update (2026-12-25)

- `go test ./torr/utils ./torr -count=1` passed with the pinned Go 1.27.5 toolchain. Tests cover malformed policy inputs, IANA special-use ranges, mapped private IPv4 rejection, mapped public IPv4 allowance, globally reachable exceptions, and native startup failure when the blocklist is missing.
- Native tracker tests passed: a no-port HTTP tracker resolving privately was denied before a dial; a public no-port control reached its validated literal; a redirect to private DNS was denied before its dial; and HTTPS accepted a trusted test certificate while rejecting an untrusted self-signed certificate. The local dependency test passed for no-port UDP/UDP4/HTTP/HTTPS default ports and explicit port preservation.
- Native open-reader removal tests passed: `drop` and remove-and-forget refused while a reader was active, preserved the torrent, and allowed removal after the reader closed. Java keeps staged metadata until native revocation succeeds and uses a per-infohash start/removal gate.
- Android instrumentation source now includes transient revocation retry, staged-file retention, same-hash start/removal interleaving, tracker literal exception, and wrong/missing process-token coverage. These tests have not yet run against the rebuilt AAR.
- The checked-in Android AAR has been rebuilt from the current `upstream/` tree. Rerun signed Android security instrumentation before claiming packaged runtime coverage.

## Rebuild and packaging

Pinned build inputs:

- Go 1.27.5 (official Windows amd64 distribution, SHA-256 `D32FAC0B088B92C35DF5C230FD5E8A71F3B68C5196C5C53DD349CBCB989E1847`); module minimum Go 1.26.10
- `golang.org/x/mobile` `v0.0.0-20261210021432-8278c22f72ca`
- Android NDK 28.2.13676358 and Android API 21
- `gomobile bind -target android -androidapi 21`, producing `arm`, `arm64`, `386`, and `amd64`

The source snapshot records `golang.org/x/mobile/cmd/gobind` as a Go tool. Run `go mod tidy` with the pinned Go toolchain before binding.

With the pinned Go, gomobile/gobind, and Android NDK configured in the environment, run from the
patched source root:

```sh
CGO_LDFLAGS="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384" gomobile bind -target android -androidapi 21 -o /tmp/torrentserver-generated.aar ./bindings
```

For the checked-in Orbit AAR, keep the four generated `jni/<abi>/libgojni.so` files. Overlay the
pinned `go` and `torrServer` classes from `upstream/fixed_classes` into the generated
`classes.jar`, then compile and overlay the Orbit stub:

```sh
jar uf classes.jar -C upstream/fixed_classes go -C upstream/fixed_classes torrServer
javac --release 8 -d /tmp/orbit-stub-classes orbit/TorrServer.java
jar uf classes.jar -C /tmp/orbit-stub-classes torrServer/TorrServer.class
```

Place that `classes.jar` into the generated AAR and repackage it without changing the four native
libraries. This preserves explicit `go.Seq.load()` and prevents class loading from starting the
native runtime before an explicit playback request.

- Orbit patch SHA-256: `1808948F8A45A99F6B3C3BFC74F3A77124B0ED1699E0EA9810CCA7440153D0D8`
- Packaged AAR SHA-256: `1AC5E975DFC5C60E14DFE9C49A46F0A7978F40689996A5C8CB8A3C0D818F6481`
- Rebuilt from the current source with Go 1.27.5, pinned `golang.org/x/mobile`
  `v0.0.0-20261210021432-8278c22f72ca`, and NDK 28.2.13676358. `llvm-readelf` found four
  `LOAD` segments in each of `armeabi-v7a`, `arm64-v8a`, `x86`, and `x86_64`; every segment has
  `0x4000` alignment. The AAR passed ZIP integrity checks and contains the pinned Go and Orbit
  Java classes. The prior checked-in AAR SHA-256 `2D14F2E674184BA2FE386518AD783AE343A12C119C7542938CE17C2313738ED4`
  is preserved in the final candidate evidence folder.

Torrentserver is GPL-3.0. The full license text is in the repository root [`LICENSE`](../../../LICENSE).

Native dependency notices are in [NATIVE-LICENSES.txt](NATIVE-LICENSES.txt). The [security audit](NATIVE-SECURITY-AUDIT.md) records verification scope and results.
