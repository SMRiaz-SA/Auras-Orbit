package com.lagradost.runtime.loader

import com.googlecode.d2j.Method
import com.googlecode.d2j.dex.writer.DexFileWriter
import com.googlecode.d2j.reader.Op
import org.junit.jupiter.api.Test
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DexConversionWorkerTest {
    @Test
    fun cleanupDoesNotListAWindowsJunctionAsWorkRoot() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val root = Files.createTempDirectory("orbit-conversion-cleanup-")
        try {
            val outside = Files.createDirectory(root.resolve("outside"))
            val sentinel = Files.writeString(outside.resolve("sentinel"), "keep")
            val marker = Files.writeString(outside.resolve(PluginArchiveFilter.TRANSIENT_WORK_MARKER), "keep")
            val junction = root.resolve("work")
            val process = ProcessBuilder(
                "cmd.exe",
                "/c",
                "mklink",
                "/J",
                junction.toString(),
                outside.toString(),
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            check(process.waitFor() == 0) { output }
            DexConversionWorker.cleanWorkDirectory(junction.toFile())
            assertTrue(Files.notExists(junction, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            assertEquals("keep", Files.readString(sentinel))
            assertEquals("keep", Files.readString(marker))
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(root)
        }
    }

    @Test
    fun isolatedConversionProducesExecutableClassAndLeavesOriginalUnchanged() {
        val dir = Files.createTempDirectory("orbit conversion fixture ").toFile()
        try {
            val source = fixture(dir)
            val original = source.readBytes()
            val result = dir.resolve("converted.jar")
            DexConversionWorker.convert(source, result, 30_000)
            assertContentEquals(original, source.readBytes())
            URLClassLoader(arrayOf(result.toURI().toURL()), javaClass.classLoader).use { loader ->
                assertEquals(42, loader.loadClass("fixture.Conversion").getMethod("value").invoke(null))
            }
            assertTrue(dir.walkTopDown().filter { it.parentFile != dir }.none(PluginArchiveFilter::isLoadablePluginArchive))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun failureAndTimeoutNeverReplaceAnExistingArtifact() {
        val dir = Files.createTempDirectory("orbit conversion failure ").toFile()
        try {
            val result = dir.resolve("converted.jar").apply { writeText("last-known-good") }
            val bad = dir.resolve("bad.cs3").apply { writeText("not a zip") }
            assertFailsWith<PluginDexConversionException> { DexConversionWorker.convert(bad, result, 30_000) }
            assertEquals("last-known-good", result.readText())
            val source = fixture(dir)
            assertFailsWith<PluginDexConversionException> { DexConversionWorker.convert(source, result, 1) }
            assertEquals("last-known-good", result.readText())
            assertTrue(dir.walkTopDown().filter { it.parentFile != dir }.none(PluginArchiveFilter::isLoadablePluginArchive))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stagedConversionBindsCacheIdentityToSourceAndOutput() {
        val dir = Files.createTempDirectory("orbit staged conversion ").toFile()
        try {
            val source = fixture(dir)
            val output = dir.resolve("staged-jvm.jar")
            assertTrue(ExtensionLoader.prepareDexJvmJarIfNeeded(source, output))
            assertTrue(ExtensionLoader.isTransformedCacheValid(source, output))
            val original = source.readBytes()
            val finalSource = dir.resolve("installed.cs3")
            val finalOutput = dir.resolve("installed-jvm.jar")
            Files.move(source.toPath(), finalSource.toPath())
            Files.move(output.toPath(), finalOutput.toPath())
            Files.move(File(output.path + ".identity").toPath(), File(finalOutput.path + ".identity").toPath())
            assertContentEquals(original, finalSource.readBytes())
            assertTrue(ExtensionLoader.isTransformedCacheValid(finalSource, finalOutput))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun fixture(dir: File): File {
        val owner = "Lfixture/Conversion;"
        val writer = DexFileWriter()
        val clazz = writer.visit(1, owner, "Ljava/lang/Object;", null)
        val method = clazz.visitMethod(9, Method(owner, "value", emptyArray(), "I"))
        val code = method.visitCode()
        code.visitRegister(1)
        code.visitConstStmt(Op.CONST_16, 0, 42)
        code.visitStmt1R(Op.RETURN, 0)
        code.visitEnd()
        method.visitEnd()
        clazz.visitEnd()
        writer.visitEnd()
        return dir.resolve("fixture.cs3").also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("classes.dex"))
                zip.write(writer.toByteArray())
                zip.closeEntry()
            }
        }
    }
}
