package com.lagradost.cloudstream3.desktop.downloader

import com.lagradost.runtime.loader.NoFollowTreeDeletion
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class LegacyChunkCleanupTest {
    @Test fun cleansOwnedChunksWithoutFollowingLinks() {
        val root = Files.createTempDirectory("legacy-chunk-cleanup")
        try {
            val temp = root.resolve("video.part").toFile()
            val chunks = Files.createDirectory(root.resolve("video.part.chunks"))
            val outside = Files.createDirectory(root.resolve("outside"))
            val sentinel = Files.writeString(outside.resolve("sentinel"), "preserved")
            Files.writeString(chunks.resolve("chunk"), "old")
            if (System.getProperty("os.name").startsWith("Windows")) {
                val process = ProcessBuilder(
                    "cmd.exe",
                    "/c",
                    "mklink",
                    "/J",
                    chunks.resolve("link").toString(),
                    outside.toString(),
                ).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                check(process.waitFor() == 0) { output }
            } else {
                try {
                    Files.createSymbolicLink(chunks.resolve("link"), outside)
                } catch (e: IOException) {
                    assumeTrue(false, "Symbolic links unavailable on this host")
                } catch (e: UnsupportedOperationException) {
                    assumeTrue(false, "Symbolic links unavailable on this host")
                }
            }
            deleteLegacyChunkDirectory(temp)
            assertFalse(Files.exists(chunks))
            assertEquals("preserved", Files.readString(sentinel))
            deleteLegacyChunkDirectory(temp)
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }
}
