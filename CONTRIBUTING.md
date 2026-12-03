# Contributing

## Changelog entries

Record every bug fix, feature, and user-visible behavior change in the changelog in the same change. Add the entry to the root `CHANGELOG.md`; for Android changes, add the matching entry to `android/CHANGELOG.md` as well. Keep unreleased work under `## [Unreleased]` and move it into the version section when cutting a release. Changelog updates are required for all fixes and features, including maintenance changes that alter application behavior.

## Commit messages

Write commit subjects and bodies to describe the change and its purpose. Never include release version numbers in commit messages or annotated tag messages. Keep version numbers in release tag names, build metadata, the README, and the changelog.

Prefer a short, specific subject that names the affected behavior, such as “Improve Android TV catalog navigation” or “Harden desktop download cancellation.”
