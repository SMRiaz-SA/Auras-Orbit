package com.lagradost.cloudstream3.desktop.repo

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.*

class PluginCandidateTransactionTest {
    private fun writeManifest(file: File, internalName: String) {
        java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
            zip.write("""{"internalName":"$internalName","pluginClassName":"example.Shared"}""".toByteArray())
            zip.closeEntry()
        }
    }

    @Test fun rejectsDifferentInternalNameEvenWhenEntryClassMatches() = fixture { extensions, stage, active ->
        val events = mutableListOf<String>()
        val failure = assertFailsWith<IllegalStateException> {
            PluginCandidateTransaction.install(
                active,
                { active },
                stage,
                extensions,
                download = { candidate, _ -> candidate.also { writeManifest(it, "Other") } },
                validate = { _, _ -> events.add("validate") },
                unload = { events.add("unload") },
                activate = { events.add("activate") },
                expectedInternalName = "Expected",
            )
        }
        assertTrue(failure.message.orEmpty().contains("identity validation"))
        assertEquals("working", active.readText())
        assertTrue(events.isEmpty())
    }

    @Test fun matchingInternalNamePassesIdentityValidation() = fixture { extensions, stage, active ->
        PluginCandidateTransaction.install(
            active,
            { active },
            stage,
            extensions,
            download = { candidate, _ -> candidate.also { writeManifest(it, "Expected") } },
            validate = { _, _ -> },
            unload = {},
            activate = {},
            expectedInternalName = "Expected",
        )
        PluginFileUtils.requireCandidateIdentity(active, "Expected")
    }

    @Test fun repeatedUpdatesKeepVariantsWithSharedEntryClassSeparate() = fixture { extensions, stage, active ->
        val other = extensions.resolve("StreamplayForAuras.jar")
        writeManifest(other, "StreamplayForAuras")
        val otherHash = PluginFileUtils.sha256(other)
        repeat(3) {
            PluginCandidateTransaction.install(
                active, { active }, stage, extensions,
                download = { candidate, _ -> candidate.also { writeManifest(it, "StreamPlay") } },
                validate = { _, _ -> }, unload = {}, activate = {}, expectedInternalName = "StreamPlay",
            )
            PluginFileUtils.requireCandidateIdentity(active, "StreamPlay")
            assertEquals(otherHash, PluginFileUtils.sha256(other))
        }
        assertFailsWith<IllegalStateException> {
            PluginCandidateTransaction.install(
                active, { active }, stage, extensions,
                download = { candidate, _ -> candidate.also { writeManifest(it, "StreamPlay") } },
                validate = { _, _ -> error("worker startup failed") },
                unload = { error("must retain active version") }, activate = {}, expectedInternalName = "StreamPlay",
            )
        }
        PluginFileUtils.requireCandidateIdentity(active, "StreamPlay")
        assertEquals(otherHash, PluginFileUtils.sha256(other))
    }

    private fun fixture(operation: suspend (File, File, File) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("orbit-candidate-test-").toFile()
        try {
            val extensions = root.resolve("extensions").apply { mkdir() }
            val stage = root.resolve("stage").apply { mkdir() }
            val active = extensions.resolve("fixture.jar").apply { writeText("working") }
            operation(extensions, stage, active)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun rejectedCandidateNeverUnloadsOrChangesExistingFiles() = fixture { extensions, stage, active ->
        val events = mutableListOf<String>()
        assertFailsWith<IllegalStateException> {
            PluginCandidateTransaction.install(
                active,
                { active },
                stage,
                extensions,
                download = { candidate, _ -> candidate.apply { writeText("candidate") } },
                validate = { _, _ -> error("candidate bootstrap failed") },
                unload = { events.add("unload") },
                activate = { events.add("activate") },
            )
        }
        assertEquals("working", active.readText())
        assertTrue(events.isEmpty())
        assertTrue(stage.listFiles().orEmpty().isEmpty())
    }

    @Test fun validCandidateIsPromotedOnlyAfterValidation() = fixture { extensions, stage, active ->
        val events = mutableListOf<String>()
        val result = PluginCandidateTransaction.install(
            active,
            { active },
            stage,
            extensions,
            download = { candidate, _ -> candidate.apply { writeText("candidate") } },
            validate = { candidate, _ ->
                assertEquals("working", active.readText())
                assertEquals("candidate", candidate.readText())
                events.add("validated")
            },
            unload = { events.add("unload") },
            activate = {
                assertEquals("candidate", it.readText())
                events.add("activate")
            },
        ) ?: fail("A valid candidate should be promoted")
        assertTrue(Files.isSameFile(active.toPath(), result.toPath()))
        assertEquals(listOf("validated", "unload", "activate"), events)
        assertEquals("candidate", active.readText())
    }

    @Test fun activationFailureRestoresPreviousArtifact() = fixture { extensions, stage, active ->
        val events = mutableListOf<String>()
        assertFailsWith<IllegalStateException> {
            PluginCandidateTransaction.install(
                active,
                { active },
                stage,
                extensions,
                download = { candidate, _ -> candidate.apply { writeText("candidate") } },
                validate = { _, _ -> events.add("validated") },
                unload = { events.add("unload") },
                activate = {
                    events.add("activate:" + it.readText())
                    if (it.readText() == "candidate") error("activation failed")
                },
            )
        }
        assertEquals("working", active.readText())
        assertEquals(listOf("validated", "unload", "activate:candidate", "unload", "activate:working"), events)
    }

    @Test fun missingDownloadDoesNotUnloadExistingVersion() = fixture { extensions, stage, active ->
        assertNull(
            PluginCandidateTransaction.install(
                active,
                { active },
                stage,
                extensions,
                download = { _, _ -> null },
                validate = { _, _ -> error("unexpected validation") },
                unload = { error("unexpected unload") },
                activate = { error("unexpected activation") },
            ),
        )
        assertEquals("working", active.readText())
    }
}
