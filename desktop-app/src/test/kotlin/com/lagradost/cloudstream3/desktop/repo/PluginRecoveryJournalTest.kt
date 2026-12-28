package com.lagradost.cloudstream3.desktop.repo

import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.*

class PluginRecoveryJournalTest {
    private fun fixture(action: (File, File, File, File) -> Unit) {
        val root = Files.createTempDirectory("orbit-journal-test-").toFile()
        try {
            val target = root.resolve("plugin.cs3").apply { writeText("previous") }
            val new = root.resolve("plugin-jvm.jar")
            val journal = Files.createTempDirectory(root.toPath(), ".plugin-rollback-").toFile()
            val backup = journal.resolve("0").apply { writeText("previous") }
            PluginRecoveryJournal.prepare(journal, listOf(target to backup, new to null))
            action(root, target, new, journal)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun restoresInterruptedUpdateAndIsIdempotent() = fixture { root, target, new, journal ->
        target.writeText("candidate")
        new.writeText("candidate cache")
        assertTrue(PluginRecoveryJournal.recoverOffline(root, journal))
        assertEquals("previous", target.readText())
        assertFalse(new.exists())
        assertFalse(PluginRecoveryJournal.recoverOffline(root, journal))
    }

    @Test fun committedUpdateIsNotRolledBack() = fixture { root, target, new, journal ->
        target.writeText("candidate")
        new.writeText("candidate cache")
        PluginRecoveryJournal.finish(journal, "committed")
        assertFalse(PluginRecoveryJournal.recoverOffline(root, journal))
        assertEquals("candidate", target.readText())
        assertTrue(new.exists())
    }

    @Test fun corruptedBackupRefusesAllWrites() = fixture { root, target, new, journal ->
        target.writeText("candidate")
        new.writeText("candidate cache")
        journal.resolve("0").writeText("corrupt")
        assertFailsWith<IllegalArgumentException> { PluginRecoveryJournal.recoverOffline(root, journal) }
        assertEquals("candidate", target.readText())
        assertTrue(new.exists())
    }

    @Test fun pathEscapeRefusesAllWrites() = fixture { root, target, new, journal ->
        target.writeText("candidate")
        val manifest = journal.resolve("transaction.properties")
        val props = Properties().apply { manifest.inputStream().use(::load) }
        props.setProperty("target.1", root.parentFile.resolve("outside.cs3").absolutePath)
        manifest.outputStream().use { props.store(it, null) }
        assertFailsWith<IllegalArgumentException> { PluginRecoveryJournal.recoverOffline(root, journal) }
        assertEquals("candidate", target.readText())
    }

    @Test fun overlappingJournalsRequireReconciliation() = fixture { root, target, _, journal ->
        target.writeText("candidate")
        Files.createTempDirectory(root.toPath(), ".plugin-rollback-")
        assertFailsWith<IllegalArgumentException> { PluginRecoveryJournal.recoverOffline(root, journal) }
        assertEquals("candidate", target.readText())
    }

    private fun ownedFixture(action: (File, File, File, File) -> Unit) = fixture { root, target, new, journal ->
        val candidate = root.resolve("candidate.tmp").apply { writeText("candidate") }
        val cache = root.resolve("cache.tmp").apply { writeText("candidate cache") }
        PluginRecoveryJournal.prepare(
            journal,
            listOf(target to journal.resolve("0"), new to null),
            mapOf(target to PluginFileUtils.sha256(candidate), new to PluginFileUtils.sha256(cache)),
        )
        candidate.delete()
        cache.delete()
        action(root, target, new, journal)
    }

    @Test fun startupRecoversOwnedInterruptedPromotionAndRetiresJournal() = ownedFixture { root, target, new, journal ->
        target.writeText("candidate")
        new.writeText("candidate cache")
        assertTrue(PluginRecoveryJournal.recoverStartup(root))
        assertEquals("previous", target.readText())
        assertFalse(new.exists())
        assertFalse(journal.exists())
        assertFalse(PluginRecoveryJournal.recoverStartup(root))
    }

    @Test fun startupRecoveryRefusesUnknownArtifactWithoutAnyWrites() = ownedFixture { root, target, new, journal ->
        target.writeText("candidate")
        new.writeText("unrelated content")
        assertFailsWith<IllegalArgumentException> { PluginRecoveryJournal.recoverStartup(root) }
        assertEquals("candidate", target.readText())
        assertEquals("unrelated content", new.readText())
        assertTrue(journal.exists())
    }

    @Test fun startupRecoveryPreservesCommittedCandidate() = ownedFixture { root, target, new, journal ->
        target.writeText("candidate")
        new.writeText("candidate cache")
        PluginRecoveryJournal.finish(journal, "committed")
        assertFalse(PluginRecoveryJournal.recoverStartup(root))
        assertEquals("candidate", target.readText())
        assertEquals("candidate cache", new.readText())
        assertFalse(journal.exists())
    }

    @Test fun unownedJournalRequiresManualReconciliation() = fixture { root, target, new, journal ->
        target.writeText("candidate")
        assertFailsWith<IllegalArgumentException> { PluginRecoveryJournal.recoverStartup(root) }
        assertFailsWith<IllegalStateException> { PluginRecoveryJournal.requireNoPendingRecovery(root) }
        assertEquals("candidate", target.readText())
        assertTrue(journal.exists())
    }

    @Test fun partialPromotionWithMissingSourceRestoresPrevious() = ownedFixture { root, target, new, journal ->
        assertTrue(target.delete())
        new.writeText("candidate cache")
        assertTrue(PluginRecoveryJournal.recoverStartup(root))
        assertEquals("previous", target.readText())
        assertFalse(new.exists())
        assertFalse(journal.exists())
    }

    @Test fun incompletePreparationAndRetiredSnapshotsDoNotBlockStartup() {
        val root = Files.createTempDirectory("orbit-retirement-test-").toFile()
        try {
            val active = root.resolve("fixture.jar").apply { writeText("working") }
            val preparing = root.resolve(".orbit-preparing-crashed").apply { mkdir() }
            preparing.resolve("0").writeText("partial snapshot")
            val retired = root.resolve(".orbit-retired-crashed").apply { mkdir() }
            retired.resolve("0").writeText("retired snapshot")
            assertFalse(PluginRecoveryJournal.recoverStartup(root))
            PluginRecoveryJournal.requireNoPendingRecovery(root)
            assertEquals("working", active.readText())
            // Unknown remnants are retained, not recursively deleted.
            assertTrue(preparing.isDirectory)
            assertTrue(retired.isDirectory)
        } finally {
            root.deleteRecursively()
        }
    }
}
