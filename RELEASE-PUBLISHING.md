# Release publishing guide

Releases use locally verified deliverables. Confirm the tag, workflow results and draft assets before publication. Build and verify the version declared in the source locally before publishing its assets.

The 1.0.0.34 portable passed the fresh-profile AurasRepo qualification. StreamplayForAuras 740 registered the StreamPlay provider. The tested ZIP SHA-256 was `7CB77F20693147126B5A4B65CCAD9B1E6980373410D1AB62F8D0FF20ED7DBE0F`. Evidence is in `build/reports/34-portable-qualification/auras-portable-qualification-bdc66cf28215461ab5e65cc877436033`.

The initial 1.0.0.33 candidate failed clean portable AurasRepo installation because mandatory AppContainer provisioning was missing. The corrected portable passed a fresh-profile AurasRepo installation and registered StreamplayForAuras version 740 with the StreamPlay provider. The verified ZIP SHA-256 was `6B33C3288690BFDC335E6B90D6896B524AFFE98F366291DA355E3573DFE55095`.

The portable qualification runner is `.github/scripts/qualify-portable-aurasrepo.ps1`. Compile `:desktop-app:compileTestKotlin` and pass the portable ZIP, `desktop-app/build/classes/kotlin/test`, and an evidence directory to the runner. It uses a disposable launcher copy and a fresh profile. The successful run is recorded under `build/reports/33-portable-qualification/auras-portable-qualification-c184e5e37f9d481189907e2dda8f3cf2`.

## Prepare

1. Confirm `APP_VERSION` in `gradle.properties` and `ORBIT_RELEASE_VERSION_NAME` in `android/gradle.properties` match the intended tag without the `v` prefix.
2. Review and commit the approved source. Exclude local releases, device data, logs, credentials and signing material. Do not add the local signing properties or keystore.
3. Build the Windows installer, portable ZIP, curated source ZIP and signed Android APK using the local deliverables script. Verify the APK signature and update compatibility, Windows version metadata, archive contents and SHA-256 checksums. Keep the numeric APK name for updater discovery and the identical `Auras-Orbit.apk` alias.
4. Push the approved commit to main and push its version tag after authorization. Wait for the main CI and Release Tag Validation workflows to finish successfully. Tag validation builds and tests without publishing or requiring Android signing secrets.

## Publish the locally verified assets

After authorization, create a draft for the existing version tag with `gh release create <version-tag> --draft --verify-tag`. Upload the reviewed files with `gh release upload <version-tag> <files>`. Store the reviewed release bundle in `local-releases/<version>-reconciled`. The build script writes to `desktop-app/build/outputs`. For version `<version>`, the expected files are

- `Auras-Orbit-Setup.exe`
- `Auras-Orbit-Portable-<version>.zip`
- `Auras-Orbit-Source-<version>.zip`
- `<version>.apk`
- `Auras-Orbit.apk`

Include the reviewed checksum manifest when available. Verify the draft tag target, asset names, sizes and SHA-256 hashes against the local files. Publish the draft after the authorized review. Verify the published release and updater asset names through GitHub.

The tag workflow never creates or publishes a release. No workflow needs to be triggered by a tag or release created with a workflow token. Android release signing remains local for this publishing path. The separate Android repair workflow is manually dispatched and requires its configured signing secrets.

For 1.0.0.30, publish the qualified signed APK with SHA-256
`16CF7201204E0DB034A3AB7E5E9AEA819EBD786FE3069E9998D88EE86F44295C`.
A fresh local rebuild differed in two dex files and two baseline profile entries.
The qualified APK remains the release artifact until a rebuilt APK is separately qualified.

## Recovery

Inspect the existing draft and assets after any failed upload. Retry missing files without `--clobber`. Replacing an asset deletes the existing copy first and can leave it missing if the upload fails. Published immutable releases cannot have assets replaced. Keep signing credentials in the approved local store and never include them in source archives or logs.

## References

- [GitHub releases](https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases)
- [Create a release](https://cli.github.com/manual/gh_release_create)
- [Upload release assets](https://cli.github.com/manual/gh_release_upload)
