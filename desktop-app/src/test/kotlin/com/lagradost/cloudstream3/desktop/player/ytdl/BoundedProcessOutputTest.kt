package com.lagradost.cloudstream3.desktop.player.ytdl

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoundedProcessOutputTest {
    private fun command(mode: String): List<String> {
        val executable = if (com.sun.jna.Platform.isWindows()) "bin/java.exe" else "bin/java"
        val java = File(System.getProperty("java.home"), executable).absolutePath
        val classes = File(MetadataProcessFixture::class.java.protectionDomain.codeSource.location.toURI()).absolutePath
        return listOf(java, "-cp", classes, MetadataProcessFixture::class.java.name, mode)
    }

    @Test fun limitsAndExitStatus() = runBlocking {
        assertEquals("{\"title\":\"test\"}", BoundedProcessOutput.run(command("ok"), 10000))
        assertNull(BoundedProcessOutput.run(command("large"), 10000, 100))
        assertNull(BoundedProcessOutput.run(command("bad"), 10000))
        assertNull(BoundedProcessOutput.run(command("sleep"), 300))
    }

    @Test fun cancellationStopsWaiting() = runBlocking {
        val start = System.nanoTime()
        assertFailsWith<CancellationException> {
            withTimeout(500) { BoundedProcessOutput.run(command("sleep"), 30000) }
        }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 8000)
        Unit
    }

    @Test fun inheritedPipesDoNotBlockTheCaller() = runBlocking {
        val start = System.nanoTime()
        assertNull(BoundedProcessOutput.run(command("inherited"), 1200))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 8000)
    }

    @Test fun argumentsRoundTrip() = runBlocking {
        val arguments = listOf("", "two words", "quote\"inside", "trailing\\", "雪")
        val ascii = arguments.dropLast(1)
        val expected = ascii.joinToString("|") { Base64.getEncoder().encodeToString(it.toByteArray()) }
        assertEquals(expected, BoundedProcessOutput.run(command("arguments") + ascii, 10000))
        // Windows Java launchers can translate non-ASCII arguments through the active code page.
        // Compare with the platform's ordinary process launch for that case.
        val unicode = arguments.takeLast(1)
        val baseline = ProcessBuilder(command("arguments") + unicode).start()
        val baselineOutput = baseline.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, baseline.waitFor())
        assertEquals(baselineOutput, BoundedProcessOutput.run(command("arguments") + unicode, 10000))
        assertEquals("\"雪\"", WindowsJobProcess.quoteArgument("雪"))
    }

    @Test fun windowsJobKillsChildAfterParentExits() = runBlocking {
        if (!com.sun.jna.Platform.isWindows()) return@runBlocking
        val pidFile = Files.createTempFile("orbit-child-", ".pid")
        try {
            assertNull(BoundedProcessOutput.run(command("orphan") + pidFile.toString(), 2000))
            val pid = Files.readString(pidFile).trim().toLong()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (ProcessHandle.of(pid).orElse(null)?.isAlive == true && System.nanoTime() < deadline) {
                Thread.sleep(25)
            }
            assertTrue(ProcessHandle.of(pid).orElse(null)?.isAlive != true)
        } finally {
            Files.deleteIfExists(pidFile)
        }
    }
}
