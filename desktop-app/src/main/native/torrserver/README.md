# Windows TorrServer native build

`Build-Windows.ps1` builds the Windows amd64 TorrServer executable from the
pinned MatriX.152 source and the pinned `tsynik/torrent` v1.2.34 dependency.
It applies the checked-in patches, runs the focused tracker and server tests,
and emits `TorrServer-windows-amd64.exe` plus `TorrServer-build.json` in
`desktop-app/build/native/torrserver/`.

Run from the repository root:

```powershell
pwsh -File desktop-app/src/main/native/torrserver/Build-Windows.ps1
```

Offline builds use the local source and Go caches without making network
requests:

```powershell
pwsh -File desktop-app/src/main/native/torrserver/Build-Windows.ps1 -Offline
```

The script runs focused tests and both complete Go module suites. A full-suite
failure stops the build by default. If a reviewed platform-only suite failure
should not prevent producing a local inspection binary, pass
`-ContinueOnFullTestFailure`; the manifest records each full-suite result and
the server test failure lines. This option does not mark the test gate passed.

Offline mode expects the pinned source clones in `$env:TEMP\auras-torrserver-matrix152`
and `$env:TEMP\auras-torrent-dependency-v1.2.34`, plus Go 1.25.7 in
`$env:TEMP\auras-go1.25.7-win-amd64\go\bin\go.exe`. Cache paths can be passed
with `-SourceCachePath` and `-DependencyCachePath`. The script verifies the
source commits and Go archive checksum before it uses them.

The native dial guard validates each actual UDP and HTTP(S) tracker connection.
HTTP redirects use the URL of each hop for Host and TLS SNI, retain normal TLS
certificate checks, and fail closed when a configured proxy hides the tracker
destination. When IPv6 is disabled, the guard skips IPv6 DNS results while
still allowing unblocked IPv4 results from mixed DNS answers. Kotlin preserves
tracker URL hostnames and does not pre-resolve tracker DNS.

The pinned dependency parses the BEP 19 `url-list` field but has no active
webseed fetch implementation. Provider metainfo and magnet sanitation therefore
remove webseed and other unsupported fetch hints while retaining supported
tracker schemes: `udp`, `udp4`, `udp6`, `http`, and `https`.

Private torrents keep their metainfo tracker tiers. The native runtime does not
append configured defaults or `trackers.txt` entries to known-private torrents
or metadata-less magnets; public torrents with complete, non-private metainfo
retain the configured fallback behavior. Hash-only magnets contain no
app-injected public trackers before their privacy flag is known; trackerless
public magnets can use DHT, and explicit provider tracker URLs are preserved.
