package com.lagradost.cloudstream3.desktop.downloader

import com.lagradost.runtime.loader.NoFollowTreeDeletion
import java.io.IOException
import java.nio.file.Files
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StagingFileValidationTest {
    @Test fun acceptsOrdinaryFilesAndMissingSidecars() {
        val root = Files.createTempDirectory("staging-validation").toRealPath()
        try {
            val part = Files.writeString(root.resolve("stream.part"), "partial")
            Files.writeString(root.resolve("stream.part.identity"), "identity")
            validateStagingFiles(part.toFile())
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }

    @Test fun rejectsLinkedPartAndSidecarsWithoutTouchingTarget() {
        val root = Files.createTempDirectory("staging-validation-link").toRealPath()
        try {
            val sentinel = Files.writeString(root.resolve("outside"), "preserved")
            val part = root.resolve("stream.part")
            for (suffix in listOf("", ".identity", ".identity.tmp", ".complete", ".complete.tmp", ".download.meta", ".download.meta.tmp", ".offsets")) {
                val link = root.resolve("stream.part$suffix")
                try {
                    Files.createSymbolicLink(link, sentinel)
                } catch (e: IOException) {
                    Assumptions.abort<Unit>("Symbolic links unavailable: ${e.message}")
                } catch (e: UnsupportedOperationException) {
                    Assumptions.abort<Unit>("Symbolic links unavailable: ${e.message}")
                }
                assertFailsWith<IOException> { validateStagingFiles(part.toFile()) }
                assertEquals("preserved", Files.readString(sentinel))
                Files.delete(link)
            }
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }
}
