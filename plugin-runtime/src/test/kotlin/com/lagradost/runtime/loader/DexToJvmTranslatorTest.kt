package com.lagradost.runtime.loader

import com.googlecode.d2j.dex.writer.DexFileWriter
import org.junit.jupiter.api.Test
import org.objectweb.asm.MethodTooLargeException
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DexToJvmTranslatorTest {
    @Test
    fun singleDexPreservesClassBytesAndMultidexRejectsDuplicates() {
        val directory = Files.createTempDirectory("orbit-dex-merge").toFile()
        try {
            fun dex(name: String, owner: String) = directory.resolve(name).also { file ->
                val writer = DexFileWriter()
                writer.visit(1, "L$owner;", "Ljava/lang/Object;", null).visitEnd()
                writer.visitEnd()
                file.writeBytes(writer.toByteArray())
            }
            fun entries(file: java.io.File): Map<String, ByteArray> = ZipFile(file).use { zip ->
                zip.entries().asSequence().associate { entry ->
                    entry.name to zip.getInputStream(entry).use { it.readBytes() }
                }
            }
            val first = dex("first.dex", "fixture/First")
            val second = dex("second.dex", "fixture/Second")
            val single = directory.resolve("single.jar")
            val multi = directory.resolve("multi.jar")
            DexToJvmTranslator.translate(listOf(first), single)
            DexToJvmTranslator.translate(listOf(first, second), multi)
            val singleEntries = entries(single)
            val multiEntries = entries(multi)
            assertEquals(setOf("fixture/First.class"), singleEntries.keys)
            assertEquals(setOf("fixture/First.class", "fixture/Second.class"), multiEntries.keys)
            assertContentEquals(singleEntries.getValue("fixture/First.class"), multiEntries.getValue("fixture/First.class"))
            val duplicate = directory.resolve("duplicate.jar")
            assertFailsWith<IllegalStateException> { DexToJvmTranslator.translate(listOf(first, first), duplicate) }
            assertFalse(duplicate.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun identifiesJvmMethodSizeFailureAndKeepsTheDexMethodName() {
        val method = "Lcom/phisher98/StreamPlayExtractor;->invokeMovieBox()Ljava/lang/Object;"
        val conversionFailure = IllegalStateException(
            "DEX translation failed",
            MethodTooLargeException("com/phisher98/StreamPlayExtractor", "invokeMovieBox", "()V", 65_536),
        )

        val compatibilityFailure = DexToJvmTranslator.methodTooLargeFailure(method, conversionFailure)

        assertNotNull(compatibilityFailure)
        assertEquals(method, compatibilityFailure.dexMethod)
        assertSame(conversionFailure, compatibilityFailure.cause)
        assertTrue(compatibilityFailure.message.orEmpty().contains("65,535-byte limit"))
        assertTrue(compatibilityFailure.message.orEmpty().contains("Android Cloudstream runtime"))
    }

    @Test
    fun leavesOtherTranslationFailuresAsOrdinaryConversionErrors() {
        val failure = IllegalStateException("invalid instruction")

        assertNull(DexToJvmTranslator.methodTooLargeFailure("Lfixture/Plugin;->load()V", failure))
    }

    @Test
    fun recognizesMultidexFilesAboveClassesNine() {
        assertTrue(DexToJvmTranslator.isDexEntry("classes.dex"))
        assertTrue(DexToJvmTranslator.isDexEntry("classes2.dex"))
        assertTrue(DexToJvmTranslator.isDexEntry("classes10.dex"))
        assertTrue(DexToJvmTranslator.isDexEntry("classes19.dex"))
        assertTrue(DexToJvmTranslator.isDexEntry("classes20.dex"))
        assertFalse(DexToJvmTranslator.isDexEntry("classes1.dex"))
        assertFalse(DexToJvmTranslator.isDexEntry("backup/classes.dex"))
    }

    @Test
    fun classifiesDexConversionHeapExhaustionForThePluginFailurePath() {
        val failure = OutOfMemoryError("Java heap space")

        val conversionFailure = DexToJvmTranslator.memoryFailure(failure)

        assertSame(failure, conversionFailure.cause)
        assertTrue(conversionFailure.message.orEmpty().contains("ran out of heap memory"))
    }
}
