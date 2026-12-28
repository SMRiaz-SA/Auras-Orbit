package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.runtime.loader.NoFollowTreeDeletion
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
            NoFollowTreeDeletion.deleteIfPossible(root.toPath())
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

    @Test fun validationDataIsSeparateAndRemovedAfterSuccessOrFailure() = fixture { extensions, stage, active ->
        for (reject in listOf(false, true)) {
            var profile: File? = null
            val install = suspend {
                PluginCandidateTransaction.install(
                    active,
                    { active },
                    stage,
                    extensions,
                    download = { candidate, _ -> candidate.apply { writeText("candidate") } },
                    validate = { candidate, data ->
                        profile = data
                        assertTrue(data.isDirectory)
                        assertFalse(data.toPath().startsWith(stage.toPath()))
                        assertTrue(candidate.toPath().startsWith(stage.toPath()))
                        data.resolve("plugin-browser-profiles").mkdir()
                        data.resolve("plugin-browser-profiles/state").writeText("temporary")
                        if (reject) error("bootstrap failed")
                    },
                    unload = {},
                    activate = {},
                )
            }
            if (reject) assertFailsWith<IllegalStateException> { install() } else install()
            assertNotNull(profile)
            assertFalse(profile!!.exists())
            assertTrue(stage.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun validationCleanupDoesNotTraverseWindowsJunctions() = fixture { extensions, stage, active ->
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val outside = extensions.resolve("outside").apply { mkdir() }
        val sentinel = outside.resolve("sentinel").apply { writeText("keep") }
        var junction: File? = null
        try {
            PluginCandidateTransaction.install(
                active,
                { active },
                stage,
                extensions,
                download = { candidate, _ -> candidate.apply { writeText("candidate") } },
                validate = { _, data ->
                    junction = data.resolve("junction")
                    val process = ProcessBuilder(
                        "cmd.exe",
                        "/c",
                        "mklink",
                        "/J",
                        junction!!.absolutePath,
                        outside.absolutePath,
                    ).redirectErrorStream(true).start()
                    val output = process.inputStream.bufferedReader().use { it.readText() }
                    check(process.waitFor() == 0) { output }
                },
                unload = {},
                activate = {},
            )
            assertEquals("keep", sentinel.readText())
            assertFalse(junction!!.exists())
        } finally {
            junction?.let { Files.deleteIfExists(it.toPath()) }
        }
    }

    @Test fun stageCleanupDoesNotTraverseWindowsJunctions() = fixture { extensions, stage, active ->
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val outside = extensions.resolve("outside").apply { mkdir() }
        val sentinel = outside.resolve("sentinel").apply { writeText("keep") }
        var junction: File? = null
        try {
            PluginCandidateTransaction.install(
                active,
                { active },
                stage,
                extensions,
                download = { candidate, directory ->
                    junction = directory.resolve("junction")
                    val process = ProcessBuilder(
                        "cmd.exe",
                        "/c",
                        "mklink",
                        "/J",
                        junction!!.absolutePath,
                        outside.absolutePath,
                    ).redirectErrorStream(true).start()
                    val output = process.inputStream.bufferedReader().use { it.readText() }
                    check(process.waitFor() == 0) { output }
                    candidate.apply { writeText("candidate") }
                },
                validate = { _, _ -> },
                unload = {},
                activate = {},
            )
            assertEquals("keep", sentinel.readText())
            assertFalse(junction!!.exists())
            assertTrue(stage.listFiles().orEmpty().isEmpty())
        } finally {
            junction?.let { Files.deleteIfExists(it.toPath()) }
        }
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
