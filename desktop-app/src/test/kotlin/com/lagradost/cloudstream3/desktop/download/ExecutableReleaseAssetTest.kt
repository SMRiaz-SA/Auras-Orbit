package com.lagradost.cloudstream3.desktop.download

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ExecutableReleaseAssetTest {
    @Test
    fun resolvesQualifiedTagAndExistingLatestAsset() {
        val asset = executableReleaseAsset("https://github.com/YouROK/TorrServer/releases/download/MatriX.152/TorrServer-windows-amd64.exe")
        assertEquals("MatriX.152", asset.tag)
        assertEquals("https://api.github.com/repos/YouROK/TorrServer/releases/tags/MatriX.152", asset.apiUrl)
        assertEquals("TorrServer-windows-amd64.exe", asset.assetName)
        assertNull(executableReleaseAsset("https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe").tag)
    }

    @Test
    fun pinsDigestForExactTorrServerWindowsReleaseAsset() {
        val asset = executableReleaseAsset("https://github.com/YouROK/TorrServer/releases/download/MatriX.152/TorrServer-windows-amd64.exe")

        assertEquals("aaedd084184a25356f2c2b8aaaff411a3106f63919c8ff3203dd4b52a12b3d74", pinnedExecutableReleaseDigest(asset))
    }

    @Test
    fun usesPinnedDigestWithoutCallingReleaseApi() = runBlocking {
        val asset = executableReleaseAsset("https://github.com/YouROK/TorrServer/releases/download/MatriX.152/TorrServer-windows-amd64.exe")
        var remoteLookupCalled = false

        val digest = expectedExecutableReleaseDigest(asset) {
            remoteLookupCalled = true
            error("The pinned asset must not require the GitHub API")
        }

        assertEquals("aaedd084184a25356f2c2b8aaaff411a3106f63919c8ff3203dd4b52a12b3d74", digest)
        assertEquals(false, remoteLookupCalled)
    }

    @Test
    fun doesNotReusePinnedDigestForDifferentAssetOrRelease() {
        val assets = listOf(
            "https://github.com/YouROK/TorrServer/releases/download/MatriX.152/TorrServer-windows-386.exe",
            "https://github.com/YouROK/TorrServer/releases/download/MatriX.153/TorrServer-windows-amd64.exe",
            "https://github.com/yt-dlp/yt-dlp/releases/download/MatriX.152/TorrServer-windows-amd64.exe",
        )

        for (url in assets) {
            assertNull(pinnedExecutableReleaseDigest(executableReleaseAsset(url)), url)
        }
    }

    @Test
    fun rejectsAmbiguousOrNonGithubDownloadPaths() {
        for (url in listOf(
            "http://github.com/YouROK/TorrServer/releases/download/MatriX.152/a.exe",
            "https://github.com.evil.invalid/YouROK/TorrServer/releases/download/MatriX.152/a.exe",
            "https://user@github.com/YouROK/TorrServer/releases/download/MatriX.152/a.exe",
            "https://github.com/YouROK/TorrServer/releases/download/../a.exe",
            "https://github.com/YouROK/TorrServer/releases/download/MatriX%2E152/a.exe",
            "https://github.com/YouROK/TorrServer/releases/download/MatriX.152/a.exe?x=y",
        )) {
            assertFailsWith<IllegalArgumentException> { executableReleaseAsset(url) }
        }
    }
}
