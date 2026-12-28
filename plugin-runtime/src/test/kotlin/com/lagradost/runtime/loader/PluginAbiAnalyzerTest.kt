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

class PluginAbiAnalyzerTest {
    @Test
    fun identifiesMissingMembersEvenWhenHostClassExistsWithoutExecutingPlugin() {
        val owner = "android/webkit/WebView"
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "fixture/AbiProbe", null, "java/lang/Object", null)
        val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "check", "()V", null, null)
        method.visitCode()
        method.visitInsn(Opcodes.ACONST_NULL)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, owner, "getSettings", "()Landroid/webkit/WebSettings;", false)
        method.visitInsn(Opcodes.POP)
        method.visitInsn(Opcodes.ACONST_NULL)
        method.visitInsn(Opcodes.ICONST_0)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, owner, "setVisibility", "(I)V", false)
        method.visitInsn(Opcodes.ACONST_NULL)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, owner, "nonexistentFixtureMethod", "()V", false)
        method.visitMethodInsn(Opcodes.INVOKESTATIC, owner, "destroy", "()V", false)
        method.visitFieldInsn(Opcodes.GETSTATIC, owner, "VISIBLE", "I")
        method.visitInsn(Opcodes.POP)
        method.visitFieldInsn(Opcodes.GETSTATIC, owner, "nonexistentFixtureField", "I")
        method.visitInsn(Opcodes.POP)
        method.visitTypeInsn(Opcodes.CHECKCAST, "android/nonexistent/Fixture")
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(2, 0)
        method.visitEnd()
        writer.visitEnd()

        val dir = Files.createTempDirectory("orbit-abi-regression-").toFile()
        try {
            val archive = dir.resolve("fixture.jar")
            ZipOutputStream(archive.outputStream()).use {
                it.putNextEntry(ZipEntry("fixture/AbiProbe.class"))
                it.write(writer.toByteArray())
                it.closeEntry()
            }
            val report = PluginAbiAnalyzer.scan(archive)
            assertEquals(1, report.classesScanned)
            val issues = report.issues.associate { it.symbol to it.kind }
            assertEquals(PluginAbiAnalyzer.Kind.MISSING_METHOD, issues["$owner.nonexistentFixtureMethod()V"])
            assertEquals(PluginAbiAnalyzer.Kind.STATIC_MISMATCH, issues["$owner.destroy()V"])
            assertEquals(PluginAbiAnalyzer.Kind.MISSING_FIELD, issues["$owner.nonexistentFixtureFieldI"])
            assertEquals(PluginAbiAnalyzer.Kind.MISSING_CLASS, issues["android/nonexistent/Fixture"])
            assertFalse(issues.keys.any { "getSettings" in it || "setVisibility" in it || "VISIBLE" in it })
            assertTrue(report.issues.all { it.caller == "fixture/AbiProbe.check()V" })
        } finally {
            dir.deleteRecursively()
        }
    }
}
