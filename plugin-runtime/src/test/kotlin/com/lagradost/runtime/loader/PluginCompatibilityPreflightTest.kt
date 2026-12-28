package com.lagradost.runtime.loader

import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PluginCompatibilityPreflightTest {
    @Test
    fun reportsMissingBinaryMemberWithoutPublishingPluginControlledStrings() {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "fixture/PrivateMarker", null, "java/lang/Object", null)
        val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "check", "()V", null, null)
        method.visitCode()
        method.visitInsn(Opcodes.ACONST_NULL)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "android/webkit/WebView", "privateFixtureMarker", "()V", false)
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(1, 0)
        method.visitEnd()
        writer.visitEnd()
        val dir = Files.createTempDirectory("orbit-preflight-").toFile()
        try {
            val file = dir.resolve("fixture.jar")
            ZipOutputStream(file.outputStream()).use {
                it.putNextEntry(ZipEntry("fixture/PrivateMarker.class"))
                it.write(writer.toByteArray())
                it.closeEntry()
            }
            val report = PluginCompatibilityPreflight.inspect(file)
            assertEquals(1, report.classesScanned)
            assertEquals(1, report.counts[PluginAbiAnalyzer.Kind.MISSING_METHOD])
            assertTrue(report.diagnostic().contains("MISSING_METHOD=1"))
            assertFalse(report.diagnostic().contains("privateFixtureMarker"))
            assertFalse(report.diagnostic().contains("PrivateMarker"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun categorizesNestedFailuresWithoutUsingPrivateMessages() {
        val privateMessage = "https://private.example/token"
        assertEquals(
            PluginFailureDiagnostics.Category.MISSING_METHOD,
            PluginFailureDiagnostics.classify(IllegalStateException(privateMessage, NoSuchMethodError(privateMessage))),
        )
        assertEquals(
            PluginFailureDiagnostics.Category.CLASS_VERSION,
            PluginFailureDiagnostics.classify(UnsupportedClassVersionError(privateMessage)),
        )
        assertEquals(
            PluginFailureDiagnostics.Category.JVM_VERIFICATION,
            PluginFailureDiagnostics.classify(VerifyError(privateMessage)),
        )
        assertEquals(
            PluginFailureDiagnostics.Category.DEX_CONVERSION,
            PluginFailureDiagnostics.classify(PluginDexConversionException(privateMessage, IllegalStateException(privateMessage))),
        )
        assertFalse(PluginFailureDiagnostics.classify(IllegalStateException(privateMessage)).name.contains(privateMessage))
    }
}
