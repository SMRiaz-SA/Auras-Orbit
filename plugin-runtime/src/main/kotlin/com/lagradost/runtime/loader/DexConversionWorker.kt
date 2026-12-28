package com.lagradost.runtime.loader

import com.lagradost.runtime.executor.PluginWorkerProcess
import com.lagradost.runtime.security.PluginArchiveLimits
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipFile
import kotlin.system.exitProcess

/**
 * Conversion runs in a disposable process, never executes the plugin, and only
 * publishes a verified complete archive. No plugin-supplied command is invoked.
 */
object DexConversionWorker {
    private const val DEFAULT_TIMEOUT_MS = 180_000L

    // Live AurasRepo StreamplayForAuras conversion exceeds 2 GiB on the packaged
    // Windows runtime. Keep conversion in its disposable child with a bounded 4 GiB heap.
    private const val HEAP_OPTION = "-Xmx4096m"
    private const val INVALID_INPUT = 20
    private const val CONVERSION_FAILED = 21
    private const val METHOD_TOO_LARGE = 22
    private const val HEAP_EXHAUSTED = 23
    private const val TRANSFORM_FAILED = 24
    private const val INVALID_OUTPUT = 25

    @Synchronized
    fun convert(source: File, destination: File, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        com.lagradost.runtime.security.PluginIsolationPolicy.requireCompatibilityAllowed("Unrestricted DEX conversion")
        require(timeoutMs in 1..600_000L) { "Invalid conversion deadline" }
        require(source.isFile && source.canonicalFile != destination.canonicalFile) { "Invalid conversion input" }
        require(source.length() <= 64L * 1024 * 1024) { "Plugin archive exceeds compressed size limit" }
        val parent = destination.absoluteFile.parentFile
        require(parent.isDirectory) { "Conversion output directory does not exist" }
        val work = Files.createTempDirectory(parent.toPath().toRealPath(), ".orbit-conversion-").toFile()
        var process: Process? = null
        try {
            File(work, PluginArchiveFilter.TRANSIENT_WORK_MARKER).writeText("isolated-conversion")
            val snapshot = File(work, "source.cs3")
            Files.copy(source.toPath(), snapshot.toPath())
            val originalHash = sha256(snapshot)
            val output = File(work, "result.jar")
            val builder = ProcessBuilder(command(work, snapshot, output))
                .directory(work)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
            // The bundled launcher uses JNI rather than java.exe; JAVA_TOOL_OPTIONS
            // supplies the conversion-only heap cap without changing app JVM options.
            builder.environment()["JAVA_TOOL_OPTIONS"] = HEAP_OPTION
            process = builder.start()
            process.outputStream.close()
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw failure("Desktop plugin conversion exceeded its deadline")
            }
            val code = process.exitValue()
            if (code != 0) {
                throw failure(
                    when (code) {
                        INVALID_INPUT -> "Invalid or oversized plugin archive"
                        CONVERSION_FAILED -> "DEX translation failed in the conversion worker"
                        METHOD_TOO_LARGE -> "Converted method still exceeds the JVM 65,535-byte limit"
                        HEAP_EXHAUSTED -> "The conversion worker exhausted its JVM heap"
                        TRANSFORM_FAILED -> "JVM bytecode transformation failed in the conversion worker"
                        INVALID_OUTPUT -> "Conversion worker produced an invalid JVM archive"
                        else -> "Desktop plugin conversion worker exited unexpectedly (code $code)"
                    },
                )
            }
            validateOutput(output)
            check(MessageDigest.isEqual(originalHash, sha256(source))) { "Plugin source changed during conversion" }
            try {
                Files.move(output.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(output.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (interrupted: InterruptedException) {
            // Clear interruption while stopping the child, then restore it.
            process?.let(::stopWorker)
            Thread.currentThread().interrupt()
            throw PluginDexConversionException("Desktop plugin conversion interrupted", interrupted)
        } catch (failure: PluginDexConversionException) {
            throw failure
        } catch (failure: Exception) {
            throw PluginDexConversionException("Desktop plugin conversion could not complete", failure)
        } finally {
            process?.let { if (it.isAlive) stopWorker(it) }
            cleanWorkDirectory(work)
        }
    }

    private fun stopWorker(process: Process) {
        PluginWorkerProcess.destroyTree(process)
        if (process.isAlive) {
            process.destroyForcibly()
            try {
                process.waitFor(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /**
     * On Windows a recently terminated process or antivirus may still hold a
     * file handle briefly. Never remove the transient marker while data remains.
     */
    internal fun cleanWorkDirectory(work: File) {
        val marker = File(work, PluginArchiveFilter.TRANSIENT_WORK_MARKER)
        repeat(20) {
            if (Files.notExists(work.toPath(), LinkOption.NOFOLLOW_LINKS)) return
            val ordinaryDirectory = try {
                NoFollowTreeDeletion.isDirectoryWithoutLinks(work.toPath())
            } catch (_: java.io.IOException) {
                return
            }
            if (!ordinaryDirectory) {
                NoFollowTreeDeletion.deleteIfPossible(work.toPath())
                return
            }
            val remaining = work.listFiles()?.filter { it != marker } ?: return
            remaining.forEach { NoFollowTreeDeletion.deleteIfPossible(it.toPath()) }
            if (work.listFiles()?.all { it == marker } == true) {
                marker.delete()
                if (work.delete() || !work.exists()) return
                runCatching { marker.writeText("isolated-conversion") }
            }
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private fun failure(message: String) = PluginDexConversionException(message, IllegalStateException(message))

    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    private fun validateOutput(output: File) {
        require(output.isFile) { "Conversion output is missing" }
        PluginArchiveLimits.verify(output)
        ZipFile(output).use { zip ->
            require(zip.entries().asSequence().any { !it.isDirectory && it.name.endsWith(".class") }) {
                "Conversion produced no JVM classes"
            }
        }
    }

    private fun command(work: File, input: File, output: File): List<String> {
        val arguments = listOf(input.absolutePath, output.absolutePath)
        val launcher = ProcessHandle.current().info().command().orElse(null)?.let(::File)
        if (launcher != null && launcher.isFile && launcher.name.equals("Auras-Orbit.exe", ignoreCase = true)) {
            return listOf(launcher.absolutePath, "--auras-dex-conversion-worker") + arguments
        }
        val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val java = File(System.getProperty("java.home"), if (windows) "bin/java.exe" else "bin/java")
        check(java.isFile) { "Cannot locate Java for conversion worker" }
        val classPath = System.getProperty("java.class.path").split(File.pathSeparatorChar)
            .filter(String::isNotBlank)
            .joinToString(" ") { File(it).absoluteFile.toURI().toASCIIString() }
        check(classPath.isNotBlank()) { "Missing conversion worker classpath" }
        // Manifest indirection avoids Windows command-line length limits.
        val pathJar = File(work, "classpath.jar")
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes.putValue("Class-Path", classPath)
        }
        JarOutputStream(pathJar.outputStream(), manifest).use { }
        return listOf(java.absolutePath, HEAP_OPTION, "-cp", pathJar.absolutePath, DexConversionWorker::class.java.name) + arguments
    }

    /** Entry point for both a normal JVM and the packaged Windows launcher. */
    @JvmStatic
    fun main(args: Array<String>) {
        exitProcess(run(args))
    }

    fun run(args: Array<String>): Int {
        if (args.size != 2) return INVALID_INPUT
        val input = File(args[0]).canonicalFile
        val output = File(args[1]).canonicalFile
        if (!input.isFile || input == output || input.parentFile != output.parentFile ||
            input.name != "source.cs3" || output.name != "result.jar" ||
            !File(input.parentFile, PluginArchiveFilter.TRANSIENT_WORK_MARKER).isFile
        ) {
            return INVALID_INPUT
        }
        // Keep conversion diagnostics and any framework initialization away from the live profile.
        System.setProperty("auras.data.dir", File(input.parentFile, "data").absolutePath)
        System.setProperty("auras.logs.dir", File(input.parentFile, "logs").absolutePath.replace('\\', '/'))
        try {
            PluginArchiveLimits.verify(input)
        } catch (_: Exception) {
            return INVALID_INPUT
        }
        try {
            DexToJvmTranslator.translateArchive(input, output)
        } catch (_: PluginDexMethodTooLargeException) {
            return METHOD_TOO_LARGE
        } catch (error: OutOfMemoryError) {
            return HEAP_EXHAUSTED
        } catch (error: Exception) {
            if (generateSequence<Throwable>(error) { it.cause }.any { it is OutOfMemoryError }) return HEAP_EXHAUSTED
            return CONVERSION_FAILED
        }
        try {
            PluginBytecodeTransformer.transform(output)
        } catch (_: OutOfMemoryError) {
            return HEAP_EXHAUSTED
        } catch (_: Exception) {
            return TRANSFORM_FAILED
        }
        try {
            validateOutput(output)
        } catch (_: Exception) {
            return INVALID_OUTPUT
        }
        return 0
    }
}
