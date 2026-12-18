package com.lagradost.runtime.loader

import com.lagradost.cloudstream3.plugins.BasePlugin
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExtensionLoaderIdentityTest {
    @Test
    fun rescanLoadsNewestArchiveForAnAlreadyLoadedManifestIdentity() {
        val directory = Files.createTempDirectory("plugin-duplicate-identity-").toFile()
        val firstArchive = directory.resolve("first.jar")
        val duplicateArchive = directory.resolve("duplicate.jar")
        val loadedPaths = mutableListOf<String>()
        var factoryCalls = 0
        val previousFactory = ExtensionLoader.isolatedPluginFactory
        val previousOnLoaded = ExtensionLoader.onPluginLoaded
        val previousOnUnloaded = ExtensionLoader.onPluginUnloaded

        try {
            writePluginArchive(firstArchive)
            writePluginArchive(duplicateArchive)
            firstArchive.setLastModified(1_000_000L)
            duplicateArchive.setLastModified(2_000_000L)

            ExtensionLoader.isolatedPluginFactory = { _, _ ->
                factoryCalls++
                IsolatedFixturePlugin()
            }
            ExtensionLoader.onPluginLoaded = { loadedPaths += it.canonicalPath }
            ExtensionLoader.onPluginUnloaded = null

            assertEquals(1, ExtensionLoader.rescanAndLoadNewPlugins(directory))
            assertEquals(1, factoryCalls)
            assertEquals(listOf(duplicateArchive.canonicalPath), loadedPaths)
            assertEquals(duplicateArchive.canonicalFile, ExtensionLoader.getLoadedPluginPath("shared.plugin")?.canonicalFile)
            assertFalse(ExtensionLoader.isPluginLoaded(firstArchive.absolutePath))
            assertTrue(ExtensionLoader.isPluginLoaded(duplicateArchive.absolutePath))

            assertFailsWith<IllegalStateException> {
                ExtensionLoader.loadAndInit(firstArchive)
            }
            assertEquals(1, factoryCalls)
            assertEquals(listOf(duplicateArchive.canonicalPath), loadedPaths)
        } finally {
            ExtensionLoader.unloadPlugin(firstArchive.absolutePath)
            ExtensionLoader.unloadPlugin(duplicateArchive.absolutePath)
            ExtensionLoader.isolatedPluginFactory = previousFactory
            ExtensionLoader.onPluginLoaded = previousOnLoaded
            ExtensionLoader.onPluginUnloaded = previousOnUnloaded
            directory.deleteRecursively()
        }
    }

    @Test
    fun configuredWorkerFactoryCannotFallBackToHostExecution() {
        val directory = Files.createTempDirectory("plugin-no-host-fallback-").toFile()
        val archive = directory.resolve("fixture.jar")
        val previousFactory = ExtensionLoader.isolatedPluginFactory
        try {
            writePluginArchive(archive)
            ExtensionLoader.isolatedPluginFactory = { _, _ -> null }
            val failure = assertFailsWith<IllegalStateException> {
                ExtensionLoader.loadAndInit(archive)
            }
            assertTrue(failure.message.orEmpty().contains("refusing in-process fallback"))
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith("-secure.jar") })
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith("-jvm.jar") })
            assertFalse(ExtensionLoader.isPluginLoaded(archive.absolutePath))
        } finally {
            ExtensionLoader.unloadPlugin(archive.absolutePath)
            ExtensionLoader.isolatedPluginFactory = previousFactory
            directory.deleteRecursively()
        }
    }

    @Test
    fun registrationCallbackFailureRemovesNewHandleAndPreservesOriginalFailure() {
        val directory = Files.createTempDirectory("plugin-failed-registration-").toFile()
        val archive = directory.resolve("fixture.jar")
        val previousFactory = ExtensionLoader.isolatedPluginFactory
        val previousOnLoaded = ExtensionLoader.onPluginLoaded
        val previousOnUnloaded = ExtensionLoader.onPluginUnloaded
        var unloads = 0
        val expected = IllegalStateException("synthetic worker bootstrap failure")
        try {
            writePluginArchive(archive)
            ExtensionLoader.isolatedPluginFactory = { _, _ -> IsolatedFixturePlugin() }
            ExtensionLoader.onPluginLoaded = { throw expected }
            ExtensionLoader.onPluginUnloaded = { unloads++ }
            val actual = assertFailsWith<IllegalStateException> { ExtensionLoader.loadAndInit(archive) }
            assertTrue(actual === expected)
            assertEquals(1, unloads)
            assertFalse(ExtensionLoader.isPluginLoaded(archive.absolutePath))
            assertEquals(null, ExtensionLoader.getLoadedPluginPath("shared.plugin"))
        } finally {
            ExtensionLoader.onPluginUnloaded = previousOnUnloaded
            ExtensionLoader.unloadPlugin(archive.absolutePath)
            ExtensionLoader.isolatedPluginFactory = previousFactory
            ExtensionLoader.onPluginLoaded = previousOnLoaded
            directory.deleteRecursively()
        }
    }

    @Test
    fun manifestCannotUseHostClassAsPluginEntryPoint() {
        val directory = Files.createTempDirectory("plugin-parent-entry-").toFile()
        val archive = directory.resolve("fixture.jar")
        val previousFactory = ExtensionLoader.isolatedPluginFactory
        try {
            ZipOutputStream(archive.outputStream()).use { output ->
                output.putNextEntry(ZipEntry("manifest.json"))
                output.write("""{"pluginClassName":"java.lang.String","internalName":"host.entry","name":"Fixture"}""".toByteArray())
                output.closeEntry()
            }
            ExtensionLoader.isolatedPluginFactory = null
            assertFailsWith<IllegalArgumentException> { ExtensionLoader.loadJar(archive) }
            assertFalse(ExtensionLoader.isPluginLoaded(archive.absolutePath))
            assertTrue(ExtensionLoader.classLoaderToJar.values.none { it.canonicalFile == archive.canonicalFile })
        } finally {
            ExtensionLoader.unloadPlugin(archive.absolutePath)
            ExtensionLoader.isolatedPluginFactory = previousFactory
            directory.deleteRecursively()
        }
    }

    private fun writePluginArchive(file: File) {
        ZipOutputStream(file.outputStream()).use { output ->
            output.putNextEntry(ZipEntry("manifest.json"))
            output.write(
                """{"pluginClassName":"fixture.Plugin","internalName":"shared.plugin","name":"Shared Plugin"}""".toByteArray(),
            )
            output.closeEntry()
            output.putNextEntry(ZipEntry("fixture.txt"))
            output.write("fixture".toByteArray())
            output.closeEntry()
        }
    }

    private class IsolatedFixturePlugin : BasePlugin(), IsolatedPluginHandle
}
