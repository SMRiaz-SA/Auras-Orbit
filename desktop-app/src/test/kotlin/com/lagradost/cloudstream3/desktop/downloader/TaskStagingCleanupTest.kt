package com.lagradost.cloudstream3.desktop.downloader

import com.lagradost.runtime.loader.NoFollowTreeDeletion
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class TaskStagingCleanupTest {
    private fun task(root: Path): DownloadTask = DownloadTask(
        id = UUID.randomUUID().toString(),
        canonicalKey = "fixture",
        showName = "Movie",
        showUrl = "",
        filePath = root.resolve("Movies/Movie/video.mkv").toString(),
        streamUrl = "",
    )

    @Test fun removesOnlyTaskStagingAndCountsBytes() {
        val root = Files.createTempDirectory("task-cleanup").toRealPath()
        try {
            val task = task(root)
            val staging = Files.createDirectories(root.resolve(".temp").resolve(task.id).resolve("nested")).parent
            Files.writeString(staging.resolve("one"), "abc")
            Files.writeString(staging.resolve("nested/two"), "12345")
            val other = Files.writeString(root.resolve(".temp/other"), "keep")
            assertEquals(0L, DesktopDownloadManager.cleanTaskStaging(task.copy(id = "../other")))
            assertEquals(8L, DesktopDownloadManager.cleanTaskStaging(task))
            assertFalse(Files.exists(staging, LinkOption.NOFOLLOW_LINKS))
            assertEquals("keep", Files.readString(other))
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }

    @Test fun nestedLinkDoesNotDeleteOutside() {
        val root = Files.createTempDirectory("task-cleanup-link").toRealPath()
        try {
            val task = task(root)
            val staging = Files.createDirectories(root.resolve(".temp").resolve(task.id))
            val outside = Files.createDirectory(root.resolve("outside"))
            val sentinel = Files.writeString(outside.resolve("sentinel"), "keep")
            val link = staging.resolve("link")
            try {
                if (System.getProperty("os.name").startsWith("Windows")) {
                    val process = ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), outside.toString())
                        .redirectErrorStream(true).start()
                    val output = process.inputStream.bufferedReader().use { it.readText() }
                    check(process.waitFor() == 0) { output }
                } else {
                    Files.createSymbolicLink(link, outside)
                }
            } catch (failure: Exception) {
                Assumptions.abort<Unit>("Directory links unavailable: ${failure.message}")
            }
            Files.writeString(staging.resolve("part"), "abc")
            assertEquals(3L, DesktopDownloadManager.cleanTaskStaging(task))
            assertFalse(Files.exists(staging, LinkOption.NOFOLLOW_LINKS))
            assertEquals("keep", Files.readString(sentinel))
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }
}
