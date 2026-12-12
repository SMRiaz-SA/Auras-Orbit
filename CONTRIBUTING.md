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
4. Create an annotated `v<version>` tag on that exact current `main` commit, use a tag message with no version number, and push the tag. The tag workflow builds and publishes the GitHub release. Do not advance `main` between pushing the tag and the workflow's tag-versus-main check.
5. Wait for the tag workflow to pass. Confirm that the release is stable, the tag points to the intended commit, platform versions agree, and the assets include the Windows installer, portable ZIP, curated source ZIP, and signed Android APKs.
6. Compare the GitHub release description with the root changelog. If generated notes contain only a comparison link or omit user-facing changes, replace the description with the approved changelog bullets. Keep device, profile, title, screenshot, log, workstation, and signing details out of the public release notes.
7. After the release page and assets are verified, update the root, Android, and Windows README links to the new release and link the root and Android version headings to its published GitHub page. Push this documentation follow-up with a version-free commit message and verify it is on `main`.
8. Retain the successful main CI and release workflow runs as references for the publication. Review which failure records are useful before any future Actions cleanup.

Do not move future work into a published version section, link an unpublished version heading, update README release links early, or treat an **Unreleased** heading as a stale entry. Never put a version number in commit subjects/bodies or annotated tag messages.

## Commit messages

Write commit subjects and bodies to describe the change and its purpose. Never include release version numbers in commit messages or annotated tag messages. Keep version numbers in release tag names, build metadata, the README, and the changelog.

Prefer a short, specific subject that names the affected behavior, such as “Improve Android TV catalog navigation” or “Harden desktop download cancellation.”
