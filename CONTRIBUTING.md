# Contributing

## Changelog entries

Record every bug fix, feature, and user-visible behavior change in the changelog in the same change. Add the entry to the root `CHANGELOG.md`; for Android changes, add the matching entry to `android/CHANGELOG.md` as well. Keep unreleased work under `## [Unreleased]` and move it into the version section when cutting a release. Changelog updates are required for all fixes and features, including maintenance changes that alter application behavior.

## Public documentation and release evidence

Publish user-facing documentation and sanitized release evidence only. Do not commit session reports, AVD or device IDs, profile or account state, absolute developer-workstation paths, watched media, raw logs, or screenshots. Review all staged changes for private information before committing.

## Release sequence

The latest published release remains the current version in the READMEs and release pages while the next release is in progress. Work prepared for a later release belongs under `## [Unreleased]` in the root `CHANGELOG.md` and, for Android changes, in `android/CHANGELOG.md`. That heading is expected between releases; it does not mean the published release is missing or incomplete.

When preparing a release:

1. Reconcile the user-facing changelog entries and move the release's entries from **Unreleased** into a dated version section in both changelogs as applicable. Keep personal test evidence in private records.
2. Set `APP_VERSION` in root `gradle.properties` and `ORBIT_RELEASE_VERSION_NAME` in `android/gradle.properties` to the same release version. Update the READMEs to point to the newest release only when that release is actually published.
3. Commit and push the release-ready changes to `main` first. Confirm that the intended release commit is on `main`.
4. Create and push the matching `v<version>` tag on that commit. The release workflow runs from version tags, checks that the tag points to `main`, and checks Android and desktop version consistency before publishing artifacts.
5. After the workflow completes, inspect the GitHub release page, notes, tag, and artifacts. Confirm that the version and user-facing notes match the changelog and that the published downloads are present.

Do not move future work into a published version section, update README release links early, or treat an **Unreleased** heading as a stale entry. Never put a version number in commit subjects/bodies or annotated tag messages.

## Commit messages

Write commit subjects and bodies to describe the change and its purpose. Never include release version numbers in commit messages or annotated tag messages. Keep version numbers in release tag names, build metadata, the README, and the changelog.

Prefer a short, specific subject that names the affected behavior, such as “Improve Android TV catalog navigation” or “Harden desktop download cancellation.”
