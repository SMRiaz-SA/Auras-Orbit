# Release publishing guide

Version 1.0.0.22 is prepared locally. Publication requires a separate owner decision. No tag or release should be created as part of local preparation.

## Before publishing

1. Confirm `APP_VERSION` in `gradle.properties` and `ORBIT_RELEASE_VERSION_NAME` in `android/gradle.properties` both equal the intended tag without its `v` prefix.
2. Review the source changes, including new source files, and exclude local releases, the `delete` folder, device data, logs, credentials and signing material. Commit the approved source before tagging.
3. Verify the APK signature and update compatibility, Windows version metadata, archive contents and SHA-256 checksums. The current local signing pattern is accepted as non-blocking for 1.0.0.22.
4. Check that the intended release files are each under 2 GiB. Keep the numeric Android APK name for updater discovery and retain the identical `Auras-Orbit.apk` alias.

## Existing Actions workflow

`release.yml` starts on a pushed `v*` tag and can publish automatically. Push a tag only after explicit approval. The workflow requires a tag on current `main` for a new release, a matching version, Android signing secrets, and permission to write release contents. It builds its own assets, so compare the resulting asset names, versions and checksums with the intended release. Do not assume a CI rebuild is byte-identical to the local build.

The workflow uploads the Windows installer, portable ZIP, curated source ZIP and Android APKs. The workflow sets overwrite_files to false, so a rerun preserves existing assets and can leave an older file in place. Compare the actual release assets and hashes before treating a rerun as a repair. The local SHA256SUMS.txt is not included in the workflow upload list. Actions test-report artifacts have a retention period and are separate from release assets. A tag pushed by a workflow using `GITHUB_TOKEN` generally does not trigger another push workflow. Use the approved owner-controlled tag process for this workflow.

## Manual draft alternative

Use this only when the automatic tag-release workflow is explicitly coordinated or disabled for the release. Otherwise a tag push can race the manual upload or publish early. After the approved tag exists remotely, `gh release create <tag> --draft --verify-tag` can create a draft and `gh release upload <tag> <files>` can attach the reviewed assets. Inspect the draft and verify downloads and hashes before publishing. The owner must authorize the publication step.

Avoid `--clobber` for routine retries. It deletes the existing asset before uploading its replacement, so a failed upload can leave the asset missing. Inspect the draft after any failure and retry only missing files. Published immutable releases cannot have assets replaced when immutability is enabled.

## Verification and recovery

Check the tag target, release status, asset names, sizes, checksums and workflow conclusion. Verify that the updater can find `1.0.0.22.apk` and that the installer is named `Auras-Orbit-Setup.exe` when using the existing workflow. If an upload fails, preserve the existing release and inspect what succeeded before retrying. Keep signing credentials in the approved secret store. Never include them in the source archive or logs.

Official references

- [Release limits and assets](https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases)
- [Workflow events](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows)
- [GITHUB_TOKEN behavior](https://docs.github.com/en/actions/concepts/security/github_token)
- [Create a release](https://cli.github.com/manual/gh_release_create) and [upload assets](https://cli.github.com/manual/gh_release_upload)
- [Verify release integrity](https://docs.github.com/en/code-security/how-tos/secure-your-supply-chain/secure-your-dependencies/verify-release-integrity)
