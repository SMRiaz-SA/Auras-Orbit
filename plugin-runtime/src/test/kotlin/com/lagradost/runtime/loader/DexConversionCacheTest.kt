package com.lagradost.runtime.loader

import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class DexConversionCacheTest {
    @Test
    fun reusesOnlyMatchingPolicySourceAndOutput() {
        val root = Files.createTempDirectory("dex-cache-test").toFile()
        val source = root.resolve("source.cs3").apply { writeText("source") }
        val cache = root.resolve("cache")
        val destination = root.resolve("output.jar")
        val conversions = AtomicInteger()
        val convert: (File, File) -> Unit = { _, output ->
            conversions.incrementAndGet()
            ZipOutputStream(output.outputStream()).use {
                it.putNextEntry(ZipEntry("fixture/Plugin.class"))
                it.write(byteArrayOf(1, 2, 3))
                it.closeEntry()
            }
        }
        fun prepare(policy: String = "policy-v1") {
            DexConversionCache.prepare(source, destination, cache, policy, convert) { it.length() > 0 }
        }
        try {
            prepare()
            prepare()
            assertEquals(1, conversions.get())
            cache.listFiles()!!.single { it.extension == "jar" }.writeText("corrupt")
            prepare()
            assertEquals(2, conversions.get())
            prepare("policy-v2")
            source.writeText("updated source")
            prepare()
            assertEquals(4, conversions.get())
            assertTrue(destination.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun concurrentRequestsPublishOnceAndFailedConversionCleansTemporaryFiles() {
        val root = Files.createTempDirectory("dex-cache-concurrent").toFile()
        val source = root.resolve("source.cs3").apply { writeText("source") }
        val cache = root.resolve("cache")
        val conversions = AtomicInteger()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val futures = (1..8).map { index ->
                executor.submit {
                    DexConversionCache.prepare(source, root.resolve("out-$index.jar"), cache, "policy", { _, output ->
                        conversions.incrementAndGet()
                        ZipOutputStream(output.outputStream()).use {
                            it.putNextEntry(ZipEntry("fixture/Plugin.class"))
                            it.write(1)
                            it.closeEntry()
                        }
                    }) { true }
                }
            }
            futures.forEach { it.get() }
            assertEquals(1, conversions.get())
            assertFails {
                DexConversionCache.prepare(source, root.resolve("failed.jar"), cache, "other", { _, _ ->
                    error("conversion failed")
                }) { true }
            }
            assertTrue(cache.listFiles()!!.none { it.name.startsWith(".dex-cache-") })
        } finally {
            executor.shutdownNow()
            root.deleteRecursively()
        }
    }
}
