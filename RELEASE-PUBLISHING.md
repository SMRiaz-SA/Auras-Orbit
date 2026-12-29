# Release publishing guide

This runbook publishes the locally qualified Windows and Android deliverables after the source reaches `main` and both GitHub workflows pass.

## Candidate qualification — status snapshot, 2026-12-29

The source and Android release version are `1.0.0.37`; GitHub's latest published release is `1.0.0.36`. The local candidate build and automated checks passed. The candidate adds Android provider-source matching by verified IMDb identity after TMDB confirms the typed IMDb-to-TMDB mapping. It accepts title and year differences when provider details carry the same verified IMDb ID, while keeping media type and conflicting-ID checks in place.

The local run passed the Windows TorrServer dependency and server Go suites, Gradle formatting, desktop and library JVM tests, desktop native tests, the desktop runtime verifier, all **517 Android unit tests**, Android release lint, APK signature and 16 KB native alignment checks, Windows distribution and installer creation, source and portable archives, and deliverable integrity checks. The focused source-matching cases cover metadata title/year differences, conflicting IDs, wrong media type, and mixed-kind TMDB `/find` responses.

On the TV emulator, `.37` was installed and exercised with Eclipsia, EclipsiaIMDb, and StreamPlay enabled. Searching The Matrix from EclipsiaIMDb started discovery across all three providers. One observed snapshot showed 90 links: EclipsiaIMDb 10, Eclipsia 11, and StreamPlay 69; StreamPlay was still resolving when the test was stopped before playback. The displayed title/year matched across the results, so this qualifies live multi-provider discovery while the exact title/year-difference case remains covered by the automated matching tests.

GitHub CI run 135 passed for the pushed `main` commit. Release Tag Validation has not run yet; pushing the release tag starts that workflow.

Android signing remains local; do not commit signing properties or keystores. The Windows installer is unsigned, as accepted for this project.

## Local artifact identities

The verified release bundle folder is `build/release-bundle-20261229`.

| File | Size | SHA-256 |
| --- | ---: | --- |
| `Auras-Orbit-Setup.exe` | 253,215,109 bytes | `3CFB6B970B7AF35C4CCA622C8FD470E00FCAB2E9B0AAB3F4A81E0BAAC7244F4F` |
| `Auras-Orbit-Portable-1.0.0.37.zip` | 303,234,723 bytes | `DD348EDB3FD286CC25330356FF641ED1BBC989AD631233C13C4D302B9D7823D1` |
| `1.0.0.37.apk` and `Auras-Orbit.apk` | 128,807,456 bytes each | `446CFFD2A9E986E25152C62AA51D3774CD974022F9583738B6C584BEDD9BEB4D` |
| `TorrServer-build.json` | 1,386 bytes | `667E671E32741CF19E9DAA8BAE64AEFF1D473BD46287709818CA0B4B5FA9724C` |

The APK signing certificate SHA-256 is `92647a8d29d7eeca8d51ba91344fe1eb46ac46bccb46d2a88be3998a9b39b344`. The portable embeds desktop JAR SHA-256 `1552960948BF48F32936D1E1760D89D1E1DDF955324FADCBE884D9BF4DF69F5F`.

The adjacent `SHA256SUMS.txt` is authoritative for the uploaded deliverables and includes the source ZIP digest. The source ZIP contains this guide, so refresh the source ZIP and checksum manifest from the final repository state; do not hard-code either recursive digest here. The manifest does not list its own digest.

## Publish sequence

1. Confirm `APP_VERSION` in `gradle.properties` and `ORBIT_RELEASE_VERSION_NAME` in `android/gradle.properties` match `1.0.0.37`. Confirm the staged files contain no local evidence, build output, credentials, signing material, or user data.
2. Commit the source and refreshed documentation with a commit subject that contains no version number. Push `main`.
3. Wait for the automatic `CI` workflow on the pushed `main` SHA. It runs formatting; JVM and library tests; desktop plugin-runtime and native tests; a portable distribution build and version/notices verification; and Android debug unit tests. Inspect the uploaded test report if any step fails. Do not create a release tag until this run is green.
4. Create and push the release tag on the exact current `main` commit. `Release Tag Validation` rejects a new tag that is not on current `main`, checks the tag against `ORBIT_RELEASE_VERSION_NAME`, then runs the formatting, JVM, plugin-runtime, native, distribution, and Android unit checks. Wait for this workflow to pass.
5. Create a GitHub draft release for the validated tag and upload the verified local assets. The tag workflow validates but does not create or publish a GitHub Release. Do not dispatch `Rebuild Android Release Assets`; it repairs an existing published release.
6. Compare every uploaded asset name, size, and SHA-256 with the local output and manifest. Publish the draft and verify the release page has both updater APK names plus the Windows installer, portable archive, source archive, and checksum manifest.

## Create and verify the GitHub release

After the release tag workflow passes, create a draft against the existing tag with `gh release create v1.0.0.37 --draft --verify-tag --title "Auras Orbit 1.0.0.37"`. Upload the local bundle from `build/release-bundle-20261229` with `gh release upload v1.0.0.37 <files>`. Include these files:

- `Auras-Orbit-Setup.exe`
- `Auras-Orbit-Portable-1.0.0.37.zip`
- `Auras-Orbit-Source-1.0.0.37.zip`
- `1.0.0.37.apk`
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
