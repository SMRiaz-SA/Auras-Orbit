package com.lagradost.cloudstream3.desktop.reset

import com.lagradost.common.platform.PlatformPaths
import com.lagradost.runtime.loader.NoFollowTreeDeletion
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.SecureRandom
import java.util.HexFormat
import java.util.concurrent.TimeUnit

/** Deferred reset runs after the application exits and releases its file handles. */
internal object FactoryResetWorker {
    const val MODE = "--auras-factory-reset-worker"
    private val tokenPattern = Regex("[0-9a-f]{64}")

    internal fun ordinaryRoot(root: Path): Boolean = try {
        val absolute = root.toAbsolutePath().normalize()
        val protected = listOf("user.home", "user.dir").map {
            File(System.getProperty(it)).toPath().toAbsolutePath().normalize()
        } + listOf("APPDATA", "LOCALAPPDATA", "SystemRoot", "ProgramFiles").mapNotNull {
            System.getenv(it)?.let { location -> File(location).toPath().toAbsolutePath().normalize() }
        }
        absolute.parent != null && absolute.fileName.toString().lowercase() in setOf("aurasorbit", "aurasorbitdata") &&
            protected.none { it.startsWith(absolute) } &&
            NoFollowTreeDeletion.isDirectoryWithoutLinks(absolute) && absolute.toRealPath() == absolute
    } catch (_: Exception) {
        false
    }

    private fun marker(root: Path, token: String) = root.resolve(".orbit-reset-$token")
    private fun ready(root: Path, token: String) = root.resolve(".orbit-reset-$token.ready")

    internal fun validMarker(root: Path, token: String): Boolean = try {
        tokenPattern.matches(token) && ordinaryRoot(root) &&
            Files.isRegularFile(marker(root, token), LinkOption.NOFOLLOW_LINKS) &&
            Files.size(marker(root, token)) == 64L && Files.readString(marker(root, token)) == token
    } catch (_: Exception) {
        false
    }

    /** Returns only after the worker has verified the marker and is waiting for this process. */
    fun start() {
        val root = PlatformPaths.appDataDir.toPath().toAbsolutePath().normalize()
        check(ordinaryRoot(root)) { "Application data directory is redirected or protected" }
        val token = HexFormat.of().formatHex(ByteArray(32).also(SecureRandom()::nextBytes))
        AppDataLifecycle.beginReset(token) { launch(root, token) }
    }

    private fun launch(root: Path, token: String): Process {
        val marker = marker(root, token)
        val ready = ready(root, token)
        Files.writeString(marker, token, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        var process: Process? = null
        try {
            val parent = ProcessHandle.current()
            val started = parent.info().startInstant().orElseThrow().toEpochMilli()
            val launcher = parent.info().command().orElse(null)?.let(::File)
            val command = if (launcher != null && launcher.isFile && launcher.name.equals("Auras-Orbit.exe", true)) {
                check(System.getProperty("auras.data.dir") == null) { "Custom reset location requires a JVM launch" }
                listOf(launcher.absolutePath)
            } else {
                val windows = System.getProperty("os.name").startsWith("Windows", true)
                val java = File(System.getProperty("java.home"), if (windows) "bin/java.exe" else "bin/java")
                check(java.isFile) { "Cannot locate reset worker Java runtime" }
                val custom = System.getProperty("auras.data.dir")?.let { listOf("-Dauras.data.dir=$it") }.orEmpty()
                listOf(java.absolutePath) + custom + listOf(
                    "-cp",
                    System.getProperty("java.class.path"),
                    "com.lagradost.cloudstream3.desktop.MainKt",
                )
            } + listOf(MODE, parent.pid().toString(), started.toString(), token)
            process = ProcessBuilder(command).directory(File(System.getProperty("user.dir")))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (System.nanoTime() < deadline && process.isAlive) {
                if (Files.isRegularFile(ready, LinkOption.NOFOLLOW_LINKS) && Files.readString(ready) == token) return process
                Thread.sleep(50)
            }
            error("Reset worker did not acknowledge the request")
        } catch (failure: Exception) {
            process?.destroyForcibly()
            if (ordinaryRoot(root)) {
                Files.deleteIfExists(ready)
                Files.deleteIfExists(marker)
            }
            throw failure
        }
    }

    /** No path is accepted from the command line. */
    fun run(args: Array<String>): Boolean = try {
        require(args.size == 3)
        val pid = args[0].toLong()
        val started = args[1].toLong()
        val token = args[2]
        require(pid > 0 && pid != ProcessHandle.current().pid())
        require(tokenPattern.matches(token))
        val root = PlatformPaths.appDataDir.toPath().toAbsolutePath().normalize()
        check(validMarker(root, token))
        val parent = ProcessHandle.of(pid).orElseThrow()
        check(parent.info().startInstant().orElseThrow().toEpochMilli() == started)
        Files.writeString(ready(root, token), token, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        parent.onExit().get(120, TimeUnit.SECONDS)
        AppDataLifecycle.enterWorker(token)
        var success = false
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (System.nanoTime() < deadline) {
                check(validMarker(root, token))
                Files.newDirectoryStream(root).use { children ->
                    for (child in children) {
                        if (child != marker(root, token) && child != ready(root, token)) {
                            NoFollowTreeDeletion.deleteIfPossible(child)
                        }
                    }
                }
                val remaining = Files.newDirectoryStream(root).use { children ->
                    children.any { it != marker(root, token) && it != ready(root, token) }
                }
                if (!remaining) {
                    Files.deleteIfExists(ready(root, token))
                    Files.delete(marker(root, token))
                    Files.delete(root)
                    success = true
                    break
                }
                Thread.sleep(250)
            }
        } finally {
            AppDataLifecycle.finishWorker(token, success)
        }
        success
    } catch (_: Exception) {
        false
    }
}
