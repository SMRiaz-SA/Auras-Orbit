# Release publishing guide

This runbook publishes the locally qualified Windows and Android deliverables after the source reaches `main` and both GitHub workflows pass.

## Candidate qualification — status snapshot before publication, 2026-12-28

At this snapshot, the source and Android release version are `1.0.0.36`, GitHub's latest release is `1.0.0.35`, and publication of the current candidate is pending.

The current local deliverables run passed **730 JUnit tests** with no failures, errors, or skips, the Go dependency and server suites, formatting, desktop and native tests, JNI compilation, Android release lint and alignment checks, package/archive creation, and integrity checks. The table below records the non-recursive artifact identities; the generated `SHA256SUMS.txt` is authoritative for the full upload bundle, including the source ZIP.

Live qualification passed on Android and Windows. Android checks covered provider attribution/selection, live AurasRepo provider results, Viewpoint magnet playback and seek, cold resume to a matching StreamPlay result, Tamil fixture playback, Back cancellation during active acquisition, and torrent cleanup. Windows portable checks covered magnet playback, seek, cold restart, process/session cleanup, visible cancellation and cache cleanup, provider discovery and manual source switching, and local Tamil playback. The user confirmed the Tamil stereo audio sounded fine and confirmed repeated automatic provider-source failover in the visible player. A failed provider endpoint is recorded as provider availability, not as an app playback failure.

The fixture attribution for the Android Tamil playback qualification is tracked beside the media in `android/app/src/androidTest/assets/README.md`. Detailed runtime captures and logs are local evidence and are not linked from this repository document.

Historical baseline runs passed: [CI run 51193718937](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/51193718937) on the prior remote `main` and [Release Tag Validation run 51196174731](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/51196174731) for `1.0.0.35`. They do not validate the current candidate. An earlier CI run failed 19 of 479 desktop tests because temporary paths were resolved inconsistently; the follow-up path fix restored the workflow to green. The candidate push must still pass its own CI run before tagging.

The Windows installer is unsigned under the owner's accepted decision. Android signing remains local; do not commit signing properties or keystores.

## Local artifact identities

The verified release bundle folder is `build/release-bundle-20261228`.

| File | Size | SHA-256 |
| --- | ---: | --- |
| `Auras-Orbit-Setup.exe` | 253,219,567 bytes | `A0447117899126430A93EE0EC9F89FD1C2AFE14CDFFD207A3749ECDE4BA88618` |
| `Auras-Orbit-Portable-1.0.0.36.zip` | 303,228,027 bytes | `70F7815BD5699E9B9D6D8066D1F38EEF112986D55CD1F901D28C6913B950E2BE` |
| `1.0.0.36.apk` and `Auras-Orbit.apk` | 130,144,416 bytes each | `1E7420AA3CA5004A91C496EB9D2081B3D85556E10AE95381C6E3F6CF2D3B8416` |
| `TorrServer-build.json` | 1,386 bytes | `88157062236F68884712C3F27D104ABBA761886117822F075EBE3904BF0A43B8` |

The APK signing certificate SHA-256 is `92647a8d29d7eeca8d51ba91344fe1eb46ac46bccb46d2a88be3998a9b39b344`. The portable embeds desktop JAR SHA-256 `1552960948BF48F32936D1E1760D89D1E1DDF955324FADCBE884D9BF4DF69F5F`.

The adjacent `SHA256SUMS.txt` is authoritative for the uploaded deliverables and includes the source ZIP digest. The source ZIP contains this guide, so refresh the source ZIP and checksum manifest from the final repository state; do not hard-code either recursive digest here. The manifest does not list its own digest.

## Publish sequence

1. Confirm `APP_VERSION` in `gradle.properties` and `ORBIT_RELEASE_VERSION_NAME` in `android/gradle.properties` match the release tag without its `v` prefix. Confirm the staged files contain no local evidence, build output, credentials, signing material, or user data.
2. Commit the source and refreshed documentation with a commit subject that contains no version number. Push `main`.
3. Wait for the automatic `CI` workflow on the pushed `main` SHA. It runs formatting; JVM and library tests; desktop plugin-runtime and native tests; a portable distribution build and version/notices verification; and Android debug unit tests. Inspect the uploaded test report if any step fails. Do not create a release tag until this run is green.
4. Create and push the release tag on the exact current `main` commit. `Release Tag Validation` rejects a new tag that is not on current `main`, checks the tag against `ORBIT_RELEASE_VERSION_NAME`, then runs the formatting, JVM, plugin-runtime, native, distribution, and Android unit checks. Wait for this workflow to pass.
5. Create a GitHub draft release for the validated tag and upload the verified local assets. The tag workflow validates but does not create or publish a GitHub Release. Do not dispatch `Rebuild Android Release Assets`; it repairs an existing published release.
6. Compare every uploaded asset name, size, and SHA-256 with the local output and manifest. Publish the draft and verify the release page has both updater APK names plus the Windows installer, portable archive, source archive, and checksum manifest.

## Create and verify the GitHub release

After the release tag workflow passes, create a draft against the existing tag with `gh release create v1.0.0.36 --draft --verify-tag --title "Auras Orbit 1.0.0.36"`. Upload the local bundle from `build/release-bundle-20261228` with `gh release upload v1.0.0.36 <files>`. Include these files:

- `Auras-Orbit-Setup.exe`
- `Auras-Orbit-Portable-1.0.0.36.zip`
- `Auras-Orbit-Source-1.0.0.36.zip`
- `1.0.0.36.apk`
- `Auras-Orbit.apk`
- `SHA256SUMS.txt`
- `TorrServer-build.json`

Verify the draft's tag target, asset names, sizes, and SHA-256 values against the local bundle before publishing it. The tag workflow does not create or publish the GitHub Release. Android release signing remains local. `Rebuild Android Release Assets` is a manually dispatched repair workflow for an existing release and is not part of publishing a new release.

## Recovery

Inspect the existing draft and assets after any failed upload. Retry missing files without `--clobber`. Replacing an asset deletes the existing copy first and can leave it missing if the upload fails. Published immutable releases cannot have assets replaced. Keep signing credentials in the approved local store and never include them in source archives or logs.

## References

- [GitHub releases](https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases)
- [Create a release](https://cli.github.com/manual/gh_release_create)
- [Upload release assets](https://cli.github.com/manual/gh_release_upload)
