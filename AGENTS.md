# Project instructions

## Changelog policy

- Every bug fix, feature, and behavior change must be recorded in the same change; do not leave code changes without a changelog entry.
- Add every project change to the root `CHANGELOG.md` under `## [Unreleased]` until a release is cut.
- For Android changes, also add the corresponding note to `android/CHANGELOG.md`.
- When cutting a release, move the applicable notes into that version's section and leave an `## [Unreleased]` section for future work.
- Write changelog entries for users: describe the changed behavior and affected platform without internal implementation details.
