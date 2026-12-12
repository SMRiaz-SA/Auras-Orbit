package com.lagradost.cloudstream3.desktop.repo

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.Properties
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PluginRollbackPreservationTest {
    @Test
    fun preservesOldVersionAndMappingWhenFileRestorationFails() = runBlocking {
        val root = Files.createTempDirectory("orbit-rollback-preserve-").toFile()
        try {
            val backupRoot = root.resolve("backups").apply { mkdir() }
            val target = root.resolve("plugin.cs3").apply { writeText("last-known-good") }
            val error = assertFailsWith<IllegalStateException> {
                PluginFileUtils.withFileRollback(listOf(target), backupRoot = backupRoot) {
                    target.delete()
                    target.mkdir()
                    target.resolve("block-replacement").writeText("fixture")
                    error("new plugin failed")
                }
            }
            assertTrue(generateSequence<Throwable>(error) { it.cause }.any { it.suppressed.isNotEmpty() })
            val backup = assertNotNull(backupRoot.listFiles()?.singleOrNull())
            assertEquals("last-known-good", backup.resolve("0").readText())
            val mapping = Properties()
            backup.resolve("transaction.properties").inputStream().use(mapping::load)
            assertEquals(target.canonicalPath, mapping.getProperty("target.0"))
            assertEquals("true", mapping.getProperty("existed.0"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun successfulRestorationAndSuccessfulUpdateCleanTemporarySnapshots() = runBlocking {
        val root = Files.createTempDirectory("orbit-rollback-clean-").toFile()
        try {
            val backupRoot = root.resolve("backups").apply { mkdir() }
            val target = root.resolve("plugin.cs3").apply { writeText("old") }
            assertFailsWith<IllegalStateException> {
                PluginFileUtils.withFileRollback(listOf(target), backupRoot = backupRoot) {
                    target.writeText("broken")
                    error("load failed")
                }
            }
            assertEquals("old", target.readText())
            assertTrue(backupRoot.listFiles().orEmpty().isEmpty())
            PluginFileUtils.withFileRollback(listOf(target), backupRoot = backupRoot) {
                target.writeText("new")
            }
            assertEquals("new", target.readText())
            assertTrue(backupRoot.listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
