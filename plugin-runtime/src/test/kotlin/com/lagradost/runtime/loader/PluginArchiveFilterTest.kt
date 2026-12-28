package com.lagradost.runtime.loader

import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PluginArchiveFilterTest {
    @Test
    fun archiveRejectsAmbiguousAndUnsafeWindowsPaths() {
        val file = Files.createTempFile("orbit-archive-path-", ".jar").toFile()
        try {
            fun write(vararg names: String) {
                java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
                    for (name in names) {
                        zip.putNextEntry(java.util.zip.ZipEntry(name))
                        if (!name.endsWith("/")) zip.write(byteArrayOf(1))
                        zip.closeEntry()
                    }
                }
            }
            write("META-INF/", "META-INF/MANIFEST.MF", "fixture/Provider.class")
            com.lagradost.runtime.security.PluginArchiveLimits.verify(file)
            for (name in listOf("a/../b", "a//b", "a/./b", "a/b. ", "C:/b", "a/b:stream")) {
                write(name)
                kotlin.test.assertFailsWith<IllegalArgumentException> {
                    com.lagradost.runtime.security.PluginArchiveLimits.verify(file)
                }
            }
            write("fixture/Provider.class", "FIXTURE/provider.class")
            kotlin.test.assertFailsWith<IllegalArgumentException> {
                com.lagradost.runtime.security.PluginArchiveLimits.verify(file)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun sourceScansExcludeGeneratedSecureAndJvmSidecars() {
        val directory = Files.createTempDirectory("plugin-archive-filter-").toFile()
        try {
            val sourceJar = directory.resolve("fixture.jar").apply { writeText("source") }
            val sourceCs3 = directory.resolve("fixture.cs3").apply { writeText("source") }
            val secureJar = directory.resolve("fixture-secure.jar").apply { writeText("secure") }
            val jvmJar = directory.resolve("fixture-jvm.jar").apply { writeText("jvm") }
            val otherFile = directory.resolve("readme.txt").apply { writeText("text") }
            val legitimateTempNamedRepository = directory.resolve("auras-dex-translate-repo").apply { mkdirs() }
            val repositoryPlugin = legitimateTempNamedRepository.resolve("fixture.jar").apply { writeText("source") }
            val translationWorkDirectory = directory.resolve("auras-dex-translate-in-progress").apply { mkdirs() }
            val translatingJar = translationWorkDirectory.resolve("classes-1.jar").apply { writeText("partial") }
            File(translationWorkDirectory, PluginArchiveFilter.TRANSIENT_WORK_MARKER).writeText("dex-translation")

            assertTrue(PluginArchiveFilter.isLoadablePluginArchive(sourceJar))
            assertTrue(PluginArchiveFilter.isLoadablePluginArchive(sourceCs3))
            assertFalse(PluginArchiveFilter.isLoadablePluginArchive(secureJar))
            assertFalse(PluginArchiveFilter.isLoadablePluginArchive(jvmJar))
            assertFalse(PluginArchiveFilter.isLoadablePluginArchive(otherFile))
            assertTrue(PluginArchiveFilter.isLoadablePluginArchive(repositoryPlugin))
            assertFalse(PluginArchiveFilter.isLoadablePluginArchive(translatingJar))
            for (name in listOf(".orbit-preparing-incomplete", ".plugin-rollback-owned", ".orbit-retired-terminal")) {
                val recovery = directory.resolve(name).apply { mkdir() }
                val artifact = recovery.resolve("fixture.jar").apply { writeText("recovery data") }
                assertFalse(PluginArchiveFilter.isLoadablePluginArchive(artifact))
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
