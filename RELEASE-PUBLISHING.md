# Release publishing guide

This runbook publishes the locally qualified Windows and Android deliverables after the source reaches `main` and both pre-publish gates pass: `CI` and `Release Tag Validation`. The separate local publisher runs after those two workflows.

## Release qualification and publication — status snapshot, 2026-12-29

`v1.0.0.37` is published as the latest stable GitHub release. Its annotated tag points to source commit `247436618d4d0b79ab63f937c98f2d4911bb44c8`. GitHub Actions CI run 136 and Release Tag Validation run 42 passed for that commit. Local publisher run 8 passed on the self-hosted Windows runner; GitHub reports all seven release assets with the expected names, sizes, and SHA-256 digests. The published release description was checked against the release notes and contains the identity-matching change and qualification summary without private test or workstation details.

The release adds Android provider-source matching by verified IMDb identity after TMDB confirms the typed IMDb-to-TMDB mapping. It accepts title and year differences when provider details carry the same verified IMDb ID, while keeping media type and conflicting-ID checks in place.

The local run passed the Windows TorrServer dependency and server Go suites, Gradle formatting, desktop and library JVM tests, desktop native tests, the desktop runtime verifier, all **517 Android unit tests**, Android release lint, APK signature and 16 KB native alignment checks, Windows distribution and installer creation, source and portable archives, and deliverable integrity checks. The focused source-matching cases cover metadata title/year differences, conflicting IDs, wrong media type, and mixed-kind TMDB `/find` responses.

On the TV emulator, `.37` was installed and exercised with Eclipsia, EclipsiaIMDb, and StreamPlay enabled. Searching The Matrix from EclipsiaIMDb started discovery across all three providers. One observed snapshot showed 90 links: EclipsiaIMDb 10, Eclipsia 11, and StreamPlay 69; StreamPlay was still resolving when the test was stopped before playback. The displayed title/year matched across the results, so this qualifies live multi-provider discovery while the exact title/year-difference case remains covered by the automated matching tests.

The root, Android, and Windows READMEs link through GitHub's `/releases/latest` URL, which now resolves to this stable release. Publisher runs 1–7 exposed local shell/policy/temp-file issues and GitHub release lookup/PowerShell argument handling; those were corrected, and run 8 completed successfully. The tag workflow only validates the source and build. Asset publication is a separate workflow dispatched from `main`.

Android signing remains local; do not commit signing properties or keystores. The Windows installer is unsigned, as accepted for this project.

## Local artifact identities

The verified release bundle folder is `build/release-bundle-20261229`.

| File | Size | SHA-256 |
| --- | ---: | --- |
| `Auras-Orbit-Setup.exe` | 253,215,109 bytes | `3CFB6B970B7AF35C4CCA622C8FD470E00FCAB2E9B0AAB3F4A81E0BAAC7244F4F` |
| `Auras-Orbit-Portable-1.0.0.37.zip` | 303,234,723 bytes | `DD348EDB3FD286CC25330356FF641ED1BBC989AD631233C13C4D302B9D7823D1` |
| `Auras-Orbit-Source-1.0.0.37.zip` | 165,596,480 bytes | `36B546F546B29AE078929278C022CA1329A04D50F04EEC5B2AC217AF00EEDFAE` |
| `1.0.0.37.apk` and `Auras-Orbit.apk` | 128,807,456 bytes each | `446CFFD2A9E986E25152C62AA51D3774CD974022F9583738B6C584BEDD9BEB4D` |
| `SHA256SUMS.txt` | 541 bytes | `E6AE1BCF64EFB90EEB760DAF558B5DBDF9B7754F4BBF1915C2DC328D0269711C` |
| `TorrServer-build.json` | 1,386 bytes | `667E671E32741CF19E9DAA8BAE64AEFF1D473BD46287709818CA0B4B5FA9724C` |

The APK signing certificate SHA-256 is `92647a8d29d7eeca8d51ba91344fe1eb46ac46bccb46d2a88be3998a9b39b344`. The portable embeds desktop JAR SHA-256 `1552960948BF48F32936D1E1760D89D1E1DDF955324FADCBE884D9BF4DF69F5F`.

The adjacent `SHA256SUMS.txt` is authoritative for the uploaded deliverables and includes the source ZIP digest. The source ZIP contains the runbook from the release-tag snapshot; it predates this post-publication documentation follow-up. The current runbook is on `main`, and the already published source archive remains unchanged. The manifest does not list its own digest.

## Publish sequence

1. Confirm `APP_VERSION` in `gradle.properties` and `ORBIT_RELEASE_VERSION_NAME` in `android/gradle.properties` match `1.0.0.37`. Confirm the staged files contain no local evidence, build output, credentials, signing material, or user data.
2. Commit the source and refreshed documentation with a commit subject that contains no version number. Push `main`.
3. Wait for the automatic `CI` workflow on the pushed `main` SHA. It runs formatting; JVM and library tests; desktop plugin-runtime and native tests; a portable distribution build and version/notices verification; and Android debug unit tests. Inspect the uploaded test report if any step fails. Do not create a release tag until this run is green.
4. Create and push the release tag on the exact current `main` commit. `Release Tag Validation` rejects a new tag that is not on current `main`, checks the tag against `ORBIT_RELEASE_VERSION_NAME`, then runs the formatting, JVM, plugin-runtime, native, distribution, and Android unit checks. It has read-only contents permission and does not publish assets. Wait for this workflow to pass.
5. On GitHub Actions, dispatch `Publish Local Release Bundle` from `main`. Enter the validated release tag and the absolute path to its verified local bundle on the self-hosted Windows runner. The workflow creates the draft, uploads the assets, compares every GitHub asset name, size, and SHA-256 digest with the local output and manifest, then publishes the stable release. Do not dispatch `Rebuild Android Release Assets`; it repairs an existing published release.
6. Verify the published release page has both updater APK names plus the Windows installer, portable archive, source archive, checksum manifest, and TorrServer build metadata. Confirm the stable release points at the validated tag.

## Create and verify the GitHub release

After Release Tag Validation passes, use GitHub Actions' `Publish Local Release Bundle` workflow on `main`. The job runs on the registered self-hosted Windows runner and reads the already qualified bundle directly from its local path. The action token grants release-content write access for that job; the local GitHub CLI does not need a separately configured login. The workflow verifies the tag's ancestry and version metadata, checks local files against `SHA256SUMS.txt`, creates or resumes a draft, uploads missing files without replacing existing assets, checks GitHub's reported asset sizes and SHA-256 digests, and publishes only after all seven assets match.

The verified bundle folder for this candidate is `build/release-bundle-20261229`. Include these files:

- `Auras-Orbit-Setup.exe`
- `Auras-Orbit-Portable-1.0.0.37.zip`
- `Auras-Orbit-Source-1.0.0.37.zip`
- `1.0.0.37.apk`
- `Auras-Orbit.apk`
- `SHA256SUMS.txt`
- `TorrServer-build.json`

Android release signing remains local. `Rebuild Android Release Assets` is a manually dispatched repair workflow for an existing release and is not part of publishing a new release.

## Verified Actions history

| Evidence | Result |
| --- | --- |
| [Main CI run 136](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/52494098996), on the release source commit | Passed |
| [Release Tag Validation run 42](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/52495554462) | Passed; validates source/build and does not publish |
| [Publish Local Release Bundle run 8](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/52510716821) | Passed; verified and published all seven assets |
| [`.35` validation run 39](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/51196174731) and [`.36` validation run 41](https://github.com/SMRiaz-SA/Auras-Orbit/actions/runs/52323116708) | Passed validation-only jobs; their separate release uploads were outside those workflows |

The local publisher workflow did not exist at `.35` or `.36`. Publisher runs 1–7 recorded shell/policy/temp-file and GitHub release lookup/PowerShell argument-handling failures; the corrected workflow passed in run 8.

## Recovery

Inspect the existing draft and assets after any failed upload. Retry missing files without `--clobber`. Replacing an asset deletes the existing copy first and can leave it missing if the upload fails. Published immutable releases cannot have assets replaced. Keep signing credentials in the approved local store and never include them in source archives or logs.

## References

- [GitHub releases](https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases)
- [Create a release](https://cli.github.com/manual/gh_release_create)
- [Upload release assets](https://cli.github.com/manual/gh_release_upload)
