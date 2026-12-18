package com.lagradost.runtime.loader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SafeComputeClassWriterTest {

    @Test
    fun guardedFileArgumentsKeepBranchAndHandlerFrames() {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "test/GuardedPlugin", null, "java/lang/Object", null)
        val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "compare", "(ZLjava/io/File;Ljava/io/File;)I", null, null)
        val start = org.objectweb.asm.Label()
        val end = org.objectweb.asm.Label()
        val handler = org.objectweb.asm.Label()
        val other = org.objectweb.asm.Label()
        method.visitCode()
        method.visitTryCatchBlock(start, end, handler, "java/lang/RuntimeException")
        method.visitLabel(start)
        method.visitVarInsn(Opcodes.ILOAD, 0)
        method.visitJumpInsn(Opcodes.IFEQ, other)
        method.visitVarInsn(Opcodes.ALOAD, 1)
        method.visitVarInsn(Opcodes.ALOAD, 2)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/File", "compareTo", "(Ljava/io/File;)I", false)
        method.visitLabel(end)
        method.visitInsn(Opcodes.IRETURN)
        method.visitLabel(other)
        method.visitInsn(Opcodes.ICONST_0)
        method.visitInsn(Opcodes.IRETURN)
        method.visitLabel(handler)
        method.visitInsn(Opcodes.POP)
        method.visitInsn(Opcodes.ICONST_M1)
        method.visitInsn(Opcodes.IRETURN)
        method.visitMaxs(0, 0)
        method.visitEnd()
        writer.visitEnd()
        val archive = File.createTempFile("guarded-plugin", ".jar")
        try {
            ZipOutputStream(FileOutputStream(archive)).use {
                it.putNextEntry(ZipEntry("test/GuardedPlugin.class"))
                it.write(writer.toByteArray())
                it.closeEntry()
            }
            PluginBytecodeTransformer.transform(archive)
            val bytes = java.util.zip.ZipFile(archive).use {
                it.getInputStream(it.getEntry("test/GuardedPlugin.class")).use { stream -> stream.readBytes() }
            }
            val loader = object : ClassLoader(javaClass.classLoader) {
                fun define() = defineClass("test.GuardedPlugin", bytes, 0, bytes.size)
            }
            val compare = loader.define().getMethod("compare", Boolean::class.javaPrimitiveType, File::class.java, File::class.java)
            assertEquals(0, compare.invoke(null, true, File("a"), File("a")))
            assertEquals(0, compare.invoke(null, false, File("a"), File("b")))
        } finally {
            archive.delete()
        }
    }

    @Test
    fun largeBranchingClassKeepsVerifiableFrames() {
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "test/LargePlugin", null, "java/lang/Object", null)
        repeat(1000) { index ->
            val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "branch$index", "(Z)I", null, null)
            val other = org.objectweb.asm.Label()
            method.visitCode()
            method.visitVarInsn(Opcodes.ILOAD, 0)
            method.visitJumpInsn(Opcodes.IFEQ, other)
            method.visitInsn(Opcodes.ICONST_1)
            method.visitInsn(Opcodes.IRETURN)
            method.visitLabel(other)
            method.visitInsn(Opcodes.ICONST_0)
            method.visitInsn(Opcodes.IRETURN)
            method.visitMaxs(0, 0)
            method.visitEnd()
        }
        writer.visitEnd()
        val archive = File.createTempFile("large-plugin", ".jar")
        try {
            ZipOutputStream(FileOutputStream(archive)).use {
                it.putNextEntry(ZipEntry("test/LargePlugin.class"))
                it.write(writer.toByteArray())
                it.closeEntry()
            }
            PluginBytecodeTransformer.transform(archive)
            val bytes = java.util.zip.ZipFile(archive).use {
                it.getInputStream(it.getEntry("test/LargePlugin.class")).use { stream -> stream.readBytes() }
            }
            val loader = object : ClassLoader(javaClass.classLoader) {
                fun define() = defineClass("test.LargePlugin", bytes, 0, bytes.size)
            }
            val type = loader.define()
            assertEquals(1, type.getMethod("branch999", Boolean::class.javaPrimitiveType).invoke(null, true))
            assertEquals(0, type.getMethod("branch999", Boolean::class.javaPrimitiveType).invoke(null, false))
        } finally {
            archive.delete()
        }
    }

    private class TestSafeComputeClassWriter : SafeComputeClassWriter() {
        fun resolveCommonSuperClass(type1: String, type2: String): String {
            return getCommonSuperClass(type1, type2)
        }
    }

    @Test
    fun testCommonSuperClassWithStandardTypes() {
        val writer = TestSafeComputeClassWriter()
        assertEquals("java/lang/String", writer.resolveCommonSuperClass("java/lang/String", "java/lang/String"))
        assertEquals("java/lang/Object", writer.resolveCommonSuperClass("java/lang/String", "java/lang/Integer"))
        assertEquals("java/lang/Object", writer.resolveCommonSuperClass("java/lang/Object", "java/lang/String"))
    }

    @Test
    fun testMissingTypeGracefulFallback() {
        val writer = TestSafeComputeClassWriter()
        // Missing synthetic classes should safely fall back to java/lang/Object instead of throwing TypeNotPresentException
        assertEquals("java/lang/Object", writer.resolveCommonSuperClass("com/nonexistent/FakeClass1", "com/nonexistent/FakeClass2"))
        assertEquals("java/lang/Object", writer.resolveCommonSuperClass("java/lang/String", "com/nonexistent/FakeClass2"))
        assertEquals("java/lang/Object", writer.resolveCommonSuperClass("com/nonexistent/FakeClass1", "java/lang/String"))
    }

    @Test
    fun testBytecodeTransformerRoundTrip() {
        val tempJar = File.createTempFile("test_plugin", ".jar")
        tempJar.deleteOnExit()

        // Generate a sample class with branch bytecode
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/test/SamplePlugin", null, "java/lang/Object", null)

        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "testMethod", "(I)Ljava/lang/String;", null, null)
        mv.visitCode()
        val l1 = org.objectweb.asm.Label()
        mv.visitVarInsn(Opcodes.ILOAD, 1)
        mv.visitJumpInsn(Opcodes.IFEQ, l1)
        mv.visitLdcInsn("Branch A")
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitLabel(l1)
        mv.visitLdcInsn("Branch B")
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()

        val classBytes = cw.toByteArray()

        ZipOutputStream(FileOutputStream(tempJar)).use { zos ->
            zos.putNextEntry(ZipEntry("com/test/SamplePlugin.class"))
            zos.write(classBytes)
            zos.closeEntry()
        }

        // Run transformation
        PluginBytecodeTransformer.transform(tempJar)

        // Verify the jar can be opened and contains transformed class
        java.util.zip.ZipFile(tempJar).use { zip ->
            val entry = zip.getEntry("com/test/SamplePlugin.class")
            assertNotNull(entry)
        }
    }

    @Test
    fun testFileOperationsAreGuardedAfterTransformation() {
        val tempJar = File.createTempFile("test_file_guard", ".jar")
        tempJar.deleteOnExit()
        val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/test/FilePlugin", null, "java/lang/Object", null)
        val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "remove", "(Ljava/io/File;)Z", null, null)
        method.visitCode()
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/File", "delete", "()Z", false)
        method.visitInsn(Opcodes.IRETURN)
        method.visitMaxs(0, 0)
        method.visitEnd()
        writer.visitEnd()
        ZipOutputStream(FileOutputStream(tempJar)).use { zip ->
            zip.putNextEntry(ZipEntry("com/test/FilePlugin.class"))
            zip.write(writer.toByteArray())
            zip.closeEntry()
        }

        PluginBytecodeTransformer.transform(tempJar)

        java.util.zip.ZipFile(tempJar).use { zip ->
            val reader = org.objectweb.asm.ClassReader(zip.getInputStream(zip.getEntry("com/test/FilePlugin.class")))
            val node = org.objectweb.asm.tree.ClassNode()
            reader.accept(node, 0)
            val calls = node.methods.first { it.name == "remove" }.instructions
                .filterIsInstance<org.objectweb.asm.tree.MethodInsnNode>()
                .toList()
            assertTrue(calls.any { it.owner.endsWith("PluginFileSecurityStub") && it.name == "checkFile" })
            assertTrue(calls.any { it.owner == "java/io/File" && it.name == "delete" })
        }
    }
}
