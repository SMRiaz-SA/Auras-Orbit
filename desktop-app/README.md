# Auras Orbit Desktop App

This module contains Auras Orbit's Windows desktop client. It uses Compose for Desktop on Kotlin/JVM; it is not currently an iOS or Android application module.

## Overview

The desktop client runs in a JVM environment. To support extensions built for Android, it integrates with `:plugin-runtime` for Dalvik DEX-to-JVM translation and `:android-stubs` for Android API compatibility.

The plugin runtime handles single- and multidex archives and splits oversized methods into smaller JVM helper methods before writing class files. It rejects conversion when a class or method cannot be translated safely, so incomplete conversions are not cached as loadable plugins. The desktop app does not embed Android ART; plugins that use DEX features the converter cannot represent still require an Android CloudStream runtime.

Plugin settings use declared AndroidX preferences where supported. Custom Android settings screens require a desktop adapter. See the project-level README for the supported controls and user workflow.

## Stable coordinated release — 1.0.0.14

The latest public desktop release is `1.0.0.14`, published with Android under tag `v1.0.0.14`. That release fixed inconsistent Android TV Home provider-rail poster widths; desktop behavior did not change. The coordinated `1.0.0.15` candidate is not tagged or published as a release. Its desktop player separates provider links under **Sources**, selected-link video renditions and audio tracks under **Tracks**, and subtitles under **Subtitles/CC**. The local portable build and runtime checks are recorded in the project-level [2026-12-03 status report](../PROJECT_STATUS_REPORT_2026-12-03.md).

The local Windows installer and portable ZIP are created under `desktop-app/build/outputs/` by the repository's local delivery helper. Run it with `-SkipPublishedReleaseCheck` to build without querying GitHub; local version checks and package verification remain active.

## Architecture Guidelines

- **UI framework:** Write desktop UI in Compose for Desktop, using the existing reactive state and MVI patterns.
- **Dialogs:** Use `CloudstreamAlertDialog` or `CloudstreamCustomDialog` from `com.lagradost.cloudstream3.desktop.ui.components.CloudstreamDialogs` for consistent behavior and theme support.
- **Thread safety:** Run database writes and file I/O on background dispatchers (`Dispatchers.IO`).
- **Build and packaging:** Follow the root README for Windows development and release packaging instructions. The local delivery script builds and verifies the application, installer, and source archive.
