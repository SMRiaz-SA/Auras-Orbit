# Native security audit

The 16 December 2026 build used official Go 1.27.5, NDK 28.2.13676358 and
golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca. The packaged AAR SHA-256 is
5A91D067F45073625F3FBEC01E5FE9485B33C3282FA3214BCD91F79FEEA1F094.
The source patch SHA-256 is
47C1FF5A4AA934675DDE38109BD93AEEF2BCDCE11FA92C578396E469072AFD65.

## Scope and results

- Isolated source copy, go get for the candidate upgrades, go get -tool
  golang.org/x/mobile/cmd/gobind, then go mod tidy. Full resolved graph and
  OSV querybatch results are in verification/. 189 queries included stdlib.
  Ten coordinates matched OSV. None of those module names appears in any
  of the four binary build-info dependency lists. The replacement module
  github.com/tsynik/torrent is recorded in those lists.
- govulncheck ./... on the Windows host returned exit 0, no vulnerabilities.
  govulncheck -mode binary <libgojni.so> returned exit 0, no vulnerabilities
  on each Android ABI. These checks cover known advisories and available
  symbol information. They do not establish absence of unknown vulnerabilities.
- CGO_LDFLAGS="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
  was set for gomobile bind. llvm-readelf -lW reported 0x4000 for every LOAD
  alignment in arm64-v8a, armeabi-v7a, x86 and x86_64.
- A local HTTP fixture exercised the actual authentication middleware and
  readiness function on 127.0.0.1. Valid token returned 200, missing and
  invalid tokens returned 401, and no Access-Control-Allow-Origin was set.
  No swarm was contacted. Android native initialization and the packaged
  listener require the separate OrbitTorrentServerSecurityInstrumentationTest.

## Reproducing the local fixture

Copy verification/orbit_security_local_test.go into upstream/web/ in a
temporary source copy, then run from that source root with the pinned Go
toolchain.

    go test ./web -run '^TestOrbitLocalSecurityFixture$' -count=1 -v

The build instructions and source provenance are in UPSTREAM.md. Build-info
files were obtained with go version -m for each generated Android library.
The OSV batch used the resolved module paths and versions, applying module
replacements, plus stdlib 1.27.5.
