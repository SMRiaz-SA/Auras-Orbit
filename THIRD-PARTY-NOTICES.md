# Auras Orbit third-party notices

This file records the principal third-party components used by the Auras Orbit desktop client. Each component remains under its own license. The exact resolved dependency versions and the native binary provenance must be checked for every public binary release.

## Project and upstream components

| Component | License / notice location |
| --- | --- |
| Auras Orbit desktop-specific code | GNU GPL v3; see [LICENSE](LICENSE) and [NOTICE.md](NOTICE.md). |
| CloudStream upstream/reference code | Retained upstream notices and GPL text in `android-reference/LICENSE`. |
| Torrentserver Android AAR | GPL-3.0; built from [recloudstream/torrentserver commit `7861970e`](https://github.com/recloudstream/torrentserver/tree/7861970e038b35cd8c6918384e49caf26903e09e). The vendored AAR and native rebuild details are in [`android-reference/app/libs/torrentserver-7861970-16kb.md`](android-reference/app/libs/torrentserver-7861970-16kb.md); the license text is in `android-reference/LICENSE`. |

## Bundled/native components

| Component | License / notice location |
| --- | --- |
| `libmpv-2.dll` | Windows distributions pin `mpv-dev-x86_64-20261210-git-afd386480c.7z` from [shinchiro/mpv-winbuild-cmake](https://github.com/shinchiro/mpv-winbuild-cmake/releases/tag/20261210). Archive SHA-256 `9F7CB0C52E4E1297AA5AB2E33FE59273B81646A8D93B9361042D8D4C875D3AF5`. DLL SHA-256 `0CDEA144D82472C0FA7B74E6184D30CBEA123D2BCAD9F4F8DEC9BDED4FCCB62A`. The [matching upstream GPL text](https://github.com/mpv-player/mpv/blob/afd386480c27e8556e9fdef503a9ca82ab754d4f/LICENSE.GPL) and build provenance are packaged under `legal/`. `.github/scripts/fetch-mpv.ps1` verifies both hashes. |
| `player_bridge.dll` | Auras Orbit native bridge source is under this repository's GPLv3-compatible project terms; it links against Windows system libraries and uses the WebView2 SDK headers. |
| WebView2 SDK and `WebView2Loader.dll` | Microsoft `LICENSE.txt` and `NOTICE.txt` are retained under `desktop-app/src/main/cpp/webview2/` and copied into the packaged `legal/` directory. |
| Microsoft WebView2 Runtime | Normally supplied by the user's Windows installation or installed separately; it is not the same artifact as the loader DLL. Follow Microsoft's runtime distribution terms. |

## Direct JVM dependencies

The portable application contains third-party JARs from the Gradle dependency graph, including Kotlin, Compose Multiplatform, JNA, OkHttp, Jackson, Gson, Bouncy Castle, Conscrypt, Coil, Decompose, SQLDelight, Logback, SLF4J, ASM, Rhino, NewPipe Extractor, NiceHttp, and related transitive components. Their license and notice files are retained in their JAR metadata where supplied and in the generated JDK runtime `runtime/legal` directory where applicable.

NewPipe Extractor v0.27.1 and NiceHttp 0.4.18 declare GPL version 3 in their resolved metadata. See [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1) and [NiceHttp](https://github.com/Blatzar/NiceHttp/tree/0.4.18). The pinned [nanojson source](https://github.com/TeamNewPipe/nanojson/blob/e9d656ddb49a412a5a0a5d5ef20ca7ef09549996/src/main/java/com/grack/nanojson/JsonObject.java) carries Apache 2.0 notices.

`plugin-runtime` includes an adapted copy of Raku/nqp's `AutosplitMethodWriter` to split JVM methods at safe control-flow boundaries. It is licensed under Artistic License 2.0; the full license is packaged at `META-INF/third-party/LICENSE-NQP-Artistic-2.0.txt`. Auras changes the ASM API level, reserves helper names against plugin methods, and corrects `PUTFIELD` and `NEWARRAY` stack effects.

The build copies this inventory plus the project, upstream CloudStream, WebView2 SDK, and exact MPV license texts into the portable app's `legal/` directory; the installer consumes the same tree. The JDK runtime retains its generated `runtime/legal` notices, and third-party JAR metadata remains in the bundled application. Review this inventory against the resolved dependency graph again whenever dependencies or native vendor builds change. Do not treat this summary as permission to remove upstream notices.
