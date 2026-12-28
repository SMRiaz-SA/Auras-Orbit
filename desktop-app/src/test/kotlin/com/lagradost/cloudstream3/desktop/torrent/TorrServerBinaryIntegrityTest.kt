package com.lagradost.cloudstream3.desktop.torrent

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TorrServerBinaryIntegrityTest {
    @TempDir
    lateinit var tempDirectory: Path

    private val releaseVersion = "MatriX.152"
    private val oldVersion = "MatriX.144.1"

    @Test
    fun reusesCachedBinaryOnlyWhenItsRecordedReleaseDigestMatches() = runBlocking {
        val target = binaryFile("trusted.exe", marker = 1)
        val expected = sha256(target)
        var downloadCalls = 0

        val result = resolveVerifiedTorrServerExecutable(
            targetFile = target,
            installedVersion = releaseVersion,
            downloadVersion = releaseVersion,
            verifyReleaseAsset = { file, version -> version == releaseVersion && sha256(file) == expected },
            downloadReleaseAsset = { downloadCalls++ },
        )

        assertEquals(releaseVersion, result.version)
        assertEquals(target, result.file)
        assertEquals(0, downloadCalls)
    }

    @Test
    fun replacesTamperedCachedBinaryOnlyAfterDownloadedBytesMatchTheReleaseDigest() = runBlocking {
        val target = binaryFile("tampered.exe", marker = 1)
        val trustedBytes = bytes(marker = 2)
        val expected = sha256(trustedBytes)
        var downloadCalls = 0

        val result = resolveVerifiedTorrServerExecutable(
            targetFile = target,
            installedVersion = releaseVersion,
            downloadVersion = releaseVersion,
            verifyReleaseAsset = { file, version -> version == releaseVersion && sha256(file) == expected },
            downloadReleaseAsset = { version ->
                assertEquals(releaseVersion, version)
                downloadCalls++
                Files.write(target.toPath(), trustedBytes)
            },
        )

        assertEquals(releaseVersion, result.version)
        assertEquals(1, downloadCalls)
        assertEquals(expected, sha256(result.file))
    }

    @Test
    fun unknownRecordedVersionIsNotTrustedWithoutExactReleaseVerification() = runBlocking {
        val target = binaryFile("unknown.exe", marker = 1)
        val trustedBytes = bytes(marker = 3)
        val expected = sha256(trustedBytes)
        val verifiedVersions = mutableListOf<String>()

        val result = resolveVerifiedTorrServerExecutable(
            targetFile = target,
            installedVersion = "Unknown",
            downloadVersion = releaseVersion,
            verifyReleaseAsset = { file, version ->
                verifiedVersions += version
                version == releaseVersion && sha256(file) == expected
            },
            downloadReleaseAsset = { version ->
                assertEquals(releaseVersion, version)
                Files.write(target.toPath(), trustedBytes)
            },
        )

        assertEquals(releaseVersion, result.version)
        assertEquals(listOf(releaseVersion), verifiedVersions)
        assertEquals(expected, sha256(result.file))
    }

    @Test
    fun failedDownloadCannotFallBackToAnUnverifiedOldBinary() {
        val target = binaryFile("old.exe", marker = 4)
        val oldDigest = sha256(target)
        val expectedRecordedDigest = oldDigest.reversed()
        var downloadCalls = 0

        assertFailsWith<IllegalStateException> {
            runBlocking {
                resolveVerifiedTorrServerExecutable(
                    targetFile = target,
                    installedVersion = oldVersion,
                    downloadVersion = releaseVersion,
                    verifyReleaseAsset = { file, version ->
                        version == oldVersion && sha256(file) == expectedRecordedDigest
                    },
                    downloadReleaseAsset = { downloadCalls++ },
                )
            }
        }

        assertEquals(1, downloadCalls)
        assertEquals(oldDigest, sha256(target))
        assertTrue(target.isFile)
    }

    private fun binaryFile(name: String, marker: Byte): File {
        val file = tempDirectory.resolve(name).toFile()
        Files.write(file.toPath(), bytes(marker))
        return file
    }

    private fun bytes(marker: Byte): ByteArray = ByteArray(1_000_001) { marker }

    private fun sha256(file: File): String = sha256(Files.readAllBytes(file.toPath()))

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
