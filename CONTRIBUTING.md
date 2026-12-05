# Contributing

## Changelog entries

Record every bug fix, feature, and user-visible behavior change in the changelog in the same change. Add the entry to the root `CHANGELOG.md`; for Android changes, add the matching entry to `android/CHANGELOG.md` as well. Keep unreleased work under `## [Unreleased]` and move it into the version section when cutting a release. Changelog updates are required for all fixes and features, including maintenance changes that alter application behavior.

## Public documentation and release evidence

Publish user-facing documentation and sanitized release evidence only. Do not commit session reports, AVD or device IDs, profile or account state, absolute developer-workstation paths, watched media, raw logs, or screenshots. Review all staged changes for private information before committing.

## Commit messages

Write commit subjects and bodies to describe the change and its purpose. Never include release version numbers in commit messages or annotated tag messages. Keep version numbers in release tag names, build metadata, the README, and the changelog.

Prefer a short, specific subject that names the affected behavior, such as “Improve Android TV catalog navigation” or “Harden desktop download cancellation.”
