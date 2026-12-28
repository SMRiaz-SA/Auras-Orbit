package com.lagradost.cloudstream3.desktop.player.ytdl

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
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

    @Test fun windowsAbruptOwnerExitKillsOnlyItsJobChild() = runBlocking {
        if (!com.sun.jna.Platform.isWindows()) return@runBlocking
        val fixtureDirectory = Files.createTempDirectory("orbit-job-owner-test-")
        fixtureDirectory.toFile().deleteOnExit()
        val childPidFile = fixtureDirectory.resolve("job-child.pid")
        val independentPidFile = fixtureDirectory.resolve("independent-child.pid")
        val classpathJar = shortClasspathJar(fixtureDirectory.resolve("classpath.jar"))
        classpathJar.toFile().deleteOnExit()
        val java = File(System.getProperty("java.home"), "bin/java.exe").absolutePath
        val independent = ProcessBuilder(
            java,
            "-cp",
            classpathJar.toString(),
            WindowsJobChildFixture::class.java.name,
            independentPidFile.toString(),
        ).start()
        var owner: Process? = null
        try {
            val independentPid = awaitPid(independentPidFile)
            owner = ProcessBuilder(
                java,
                "-cp",
                classpathJar.toString(),
                WindowsJobOwnerFixture::class.java.name,
                childPidFile.toString(),
                classpathJar.toString(),
            ).start()
            val childPid = awaitPid(childPidFile)
            assertTrue(owner.isAlive, "The owner fixture must stay alive while its job child is running")

            owner.destroyForcibly()
            assertTrue(owner.waitFor(5, TimeUnit.SECONDS), "The abrupt owner termination must finish")
            assertTrue(awaitProcessExit(childPid), "Closing the owner's job must stop its contained child")
            assertTrue(
                ProcessHandle.of(independentPid).orElse(null)?.isAlive == true,
                "An independent process outside the job must remain alive",
            )
        } finally {
            owner?.let {
                if (it.isAlive) it.destroyForcibly()
                it.waitFor(5, TimeUnit.SECONDS)
            }
            if (independent.isAlive) independent.destroyForcibly()
            independent.waitFor(5, TimeUnit.SECONDS)
            deleteFixturePath(childPidFile)
            deleteFixturePath(independentPidFile)
            deleteFixturePath(classpathJar)
            deleteFixturePath(fixtureDirectory)
        }
    }

    private fun deleteFixturePath(path: Path) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            try {
                Files.deleteIfExists(path)
                return
            } catch (_: IOException) {
                Thread.sleep(50)
            }
        }
        // Windows may briefly retain a launched classpath JAR after its process exits.
        // Keep the test's temp fixture scheduled for cleanup when the JVM exits.
        path.toFile().deleteOnExit()
    }

    private fun shortClasspathJar(target: Path): Path {
        val entries = System.getProperty("java.class.path")
            .split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .map { File(it).absoluteFile.toURI().toURL().toExternalForm() }
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.CLASS_PATH] = entries.joinToString(" ")
        }
        JarOutputStream(Files.newOutputStream(target), manifest).use { }
        return target
    }

    private fun awaitPid(file: Path): Long {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            runCatching { Files.readString(file).trim().toLongOrNull() }
                .getOrNull()
                ?.let { return it }
            Thread.sleep(25)
        }
        throw AssertionError("Timed out waiting for child PID file: $file")
    }

    private fun awaitProcessExit(pid: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            if (ProcessHandle.of(pid).orElse(null)?.isAlive != true) return true
            Thread.sleep(25)
        }
        return ProcessHandle.of(pid).orElse(null)?.isAlive != true
    }
}

internal object WindowsJobChildFixture {
    @JvmStatic
    fun main(args: Array<String>) {
        Files.writeString(Path.of(args.single()), ProcessHandle.current().pid().toString())
        while (true) Thread.sleep(1_000)
    }
}

internal object WindowsJobOwnerFixture {
    @JvmStatic
    fun main(args: Array<String>) {
        val java = File(System.getProperty("java.home"), "bin/java.exe").absolutePath
        val child = WindowsJobProcess.start(
            listOf(java, "-cp", args[1], WindowsJobChildFixture::class.java.name, args[0]),
        )
        while (!child.waitFor(TimeUnit.SECONDS.toNanos(1))) {
            // Keep the job handle owned by this process until the test terminates it.
        }
    }
}
