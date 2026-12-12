package com.lagradost.runtime.loader

import com.googlecode.d2j.DexLabel
import com.googlecode.d2j.Method
import com.googlecode.d2j.dex.writer.DexFileWriter
import com.googlecode.d2j.node.DexFileNode
import com.googlecode.d2j.reader.DexFileReader
import com.googlecode.d2j.reader.Op
import org.junit.jupiter.api.Test
import java.net.URLClassLoader
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class DexDebugMetadataRegressionTest {
    @Test
    fun translatesAndExecutesDexWithOrphanedRestartLocal() {
        val type = "Lfixture/DebugMetadata;"
        val writer = DexFileWriter()
        val clazz = writer.visit(1, type, "Ljava/lang/Object;", null)
        val method = clazz.visitMethod(9, Method(type, "value", emptyArray(), "I"))
        val code = method.visitCode()
        code.visitRegister(1)
        val label = DexLabel()
        code.visitLabel(label)
        // Reproduce the upstream debug-reader failure independently of any real plugin.
        val debug = code.visitDebug()
        debug.visitRestartLocal(0, label)
        debug.visitEnd()
        code.visitConstStmt(Op.CONST_16, 0, 42)
        code.visitStmt1R(Op.RETURN, 0)
        code.visitEnd()
        method.visitEnd()
        clazz.visitEnd()
        writer.visitEnd()
        val bytes = writer.toByteArray()
        val originalFailure = assertFails { DexFileReader(bytes).accept(DexFileNode()) }
        assertTrue(
            generateSequence(originalFailure) { it.cause }.any {
                it.message.orEmpty().contains("RESTART_LOCAL")
            },
        )

        val directory = Files.createTempDirectory("orbit-dex-debug-regression-").toFile()
        try {
            val dex = directory.resolve("classes.dex").apply { writeBytes(bytes) }
            val jar = directory.resolve("fixture.jar")
            DexToJvmTranslator.translate(listOf(dex), jar)
            URLClassLoader(arrayOf(jar.toURI().toURL()), javaClass.classLoader).use { loader ->
                assertEquals(42, loader.loadClass("fixture.DebugMetadata").getMethod("value").invoke(null))
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
