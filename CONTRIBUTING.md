# Contributing

## Changelog entries

Record every bug fix, feature, and user-visible behavior change in the changelog in the same change. Add the entry to the root `CHANGELOG.md`; for Android changes, add the matching entry to `android/CHANGELOG.md` as well. Keep unreleased work under `## [Unreleased]` and move it into the version section when cutting a release. Changelog updates are required for all fixes and features, including maintenance changes that alter application behavior.

## Public documentation and release evidence

Publish user-facing documentation and sanitized release evidence only. Do not commit session reports, AVD or device IDs, profile or account state, absolute developer-workstation paths, watched media, raw logs, or screenshots. Review all staged changes for private information before committing.

## Release sequence

The latest published release remains the current version in the READMEs and release pages while the next release is in progress. Work prepared for a later release belongs under `## [Unreleased]` in the root `CHANGELOG.md` and, for Android changes, in `android/CHANGELOG.md`. That heading is expected between releases; it does not mean the published release is missing or incomplete.

When preparing and publishing a release:

1. Build and verify the release candidates locally. Confirm the root and Android version properties agree, and complete the platform release checks before publishing.
2. Reconcile the user-facing changelog entries. Move the release's notes from **Unreleased** into dated version sections, keeping an empty **Unreleased** heading for future work. Until the GitHub release exists, leave the new version heading unlinked so it does not point to a missing release page. Keep private test evidence outside the repository.
3. Commit and push the release-ready changes to `main` first. A push to `main` runs CI; it does not publish a GitHub release. Keep version numbers out of commit subjects and bodies. Confirm that the intended commit is on `main` and wait for CI to pass.
4. Create an annotated `v<version>` tag on that exact current `main` commit, use a tag message with no version number, and push the tag. `Release Tag Validation` checks the tag and runs validation; it does not create or publish a GitHub release. Do not advance `main` between pushing the tag and the workflow's tag-versus-main check.
5. Wait for `Release Tag Validation` to pass. Then dispatch `Publish Local Release Bundle` from `main` with the validated tag and the absolute path to the already qualified local bundle on the self-hosted Windows runner. This separate workflow creates or resumes the draft, verifies every local file, uploads the seven release assets, compares remote names, sizes, and SHA-256 digests, and publishes the stable release only after all checks pass.
6. Verify that the published release is stable, points to the intended tag, and contains the Windows installer, portable ZIP, curated source ZIP, both signed Android APK names, checksum manifest, and TorrServer build metadata. Compare the release description with the approved changelog. Keep device, profile, title, screenshot, log, workstation, and signing details out of public release notes.
7. After publication, move release notes from **Unreleased** into linked version headings in the root and Android changelogs. Check the root, Android, and Windows README download links. Links using `/releases/latest` already resolve to the new stable release; update any version-pinned links. Push this documentation follow-up with a version-free commit message and verify it is on `main`.
8. Retain the successful main CI, tag-validation, and local-publisher runs as references for the publication. Review which failure records are useful before any future Actions cleanup.

Do not move future work into a published version section, link an unpublished version heading, update README release links early, or treat an **Unreleased** heading as a stale entry. Never put a version number in commit subjects/bodies or annotated tag messages.

## Commit messages

Write commit subjects and bodies to describe the change and its purpose. Never include release version numbers in commit messages or annotated tag messages. Keep version numbers in release tag names, build metadata, the README, and the changelog.

Prefer a short, specific subject that names the affected behavior, such as “Improve Android TV catalog navigation” or “Harden desktop download cancellation.”
