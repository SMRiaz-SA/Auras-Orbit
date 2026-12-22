package com.lagradost.runtime.loader

import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class NoFollowTreeDeletionTest {
    @Test fun deletesWindowsJunctionsWithoutTraversingTargets() {
        Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val root = Files.createTempDirectory("orbit-junction-test-")
        try {
            val outside = Files.createDirectory(root.resolve("outside"))
            val sentinel = Files.writeString(outside.resolve("sentinel"), "keep")
            val owned = Files.createDirectory(root.resolve("owned"))
            fun junction(link: java.nio.file.Path) {
                val process = ProcessBuilder(
                    "cmd.exe",
                    "/c",
                    "mklink",
                    "/J",
                    link.toString(),
                    outside.toString(),
                ).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                check(process.waitFor() == 0) { output }
            }
            val rootLink = root.resolve("root-link")
            junction(rootLink)
            junction(owned.resolve("nested-link"))
            assertFailsWith<IOException> { NoFollowTreeDeletion.deleteRegularFile(rootLink.resolve("sentinel")) }
            assertFailsWith<IOException> { NoFollowTreeDeletion.deleteRegularFile(rootLink) }
            assertFailsWith<IOException> { NoFollowTreeDeletion.delete(rootLink.resolve("sentinel")) }
            assertEquals("keep", Files.readString(sentinel))
            NoFollowTreeDeletion.delete(rootLink)
            NoFollowTreeDeletion.delete(owned)
            assertFalse(Files.exists(rootLink, LinkOption.NOFOLLOW_LINKS))
            assertFalse(Files.exists(owned, LinkOption.NOFOLLOW_LINKS))
            assertEquals("keep", Files.readString(sentinel))
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }

    @Test fun deletesLinksWithoutTraversingTargets() {
        val root = Files.createTempDirectory("orbit-no-follow-test-")
        try {
            val outside = Files.createDirectory(root.resolve("outside"))
            val sentinel = Files.writeString(outside.resolve("sentinel"), "keep")
            val owned = Files.createDirectory(root.resolve("owned"))
            val nested = Files.createDirectory(owned.resolve("nested"))
            try {
                Files.createSymbolicLink(nested.resolve("directory-link"), outside)
            } catch (failure: Exception) {
                if (failure !is IOException && failure !is UnsupportedOperationException && failure !is SecurityException) throw failure
                Assumptions.abort<Unit>("Symbolic links unavailable: ${failure.message}")
            }
            Files.createSymbolicLink(owned.resolve("dangling"), root.resolve("missing"))
            assertFailsWith<IOException> {
                NoFollowTreeDeletion.delete(nested.resolve("directory-link").resolve("sentinel"))
            }
            NoFollowTreeDeletion.delete(owned)
            assertFalse(Files.exists(owned, LinkOption.NOFOLLOW_LINKS))
            assertEquals("keep", Files.readString(sentinel))
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }

    @Test fun deletesOnlyRegularFiles() {
        val root = Files.createTempDirectory("orbit-file-cleanup-test-")
        try {
            val directory = Files.createDirectory(root.resolve("directory"))
            val sentinel = Files.writeString(directory.resolve("sentinel"), "keep")
            assertFailsWith<IOException> { NoFollowTreeDeletion.deleteRegularFile(directory) }
            assertEquals("keep", Files.readString(sentinel))
            val file = Files.writeString(root.resolve("file"), "remove")
            NoFollowTreeDeletion.deleteRegularFile(file)
            assertFalse(Files.exists(file, LinkOption.NOFOLLOW_LINKS))
            NoFollowTreeDeletion.deleteRegularFile(file)
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }

    @Test fun deletesOrdinaryNestedFiles() {
        val root = Files.createTempDirectory("orbit-cleanup-test-")
        try {
            val nested = Files.createDirectories(root.resolve("owned").resolve("nested"))
            Files.writeString(nested.resolve("file"), "remove")
            NoFollowTreeDeletion.delete(root.resolve("owned"))
            assertFalse(Files.exists(root.resolve("owned"), LinkOption.NOFOLLOW_LINKS))
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }
}
