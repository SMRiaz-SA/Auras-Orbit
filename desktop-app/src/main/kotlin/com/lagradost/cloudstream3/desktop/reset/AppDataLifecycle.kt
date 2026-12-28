package com.lagradost.cloudstream3.desktop.reset

import com.lagradost.common.platform.PlatformPaths
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * Coordinates app-data access across processes. Lock files live beside the data
 * root and are never removed, so every process locks the same file identity.
 */
internal object AppDataLifecycle {
    private val root: Path get() = PlatformPaths.appDataDirectoryLocation().canonicalFile.toPath()
    private fun sidecar(suffix: String): Path {
        val root = root
        val digest = MessageDigest.getInstance("SHA-256").digest(root.toString().toByteArray())
            .joinToString("") { "%02x".format(it) }
        return root.parent.resolve(".auras-$digest.$suffix")
    }
    private fun channel(suffix: String): FileChannel = FileChannel.open(
        sidecar(suffix),
        StandardOpenOption.CREATE,
        StandardOpenOption.READ,
        StandardOpenOption.WRITE,
        LinkOption.NOFOLLOW_LINKS,
    )

    @Synchronized
    private fun <T> guarded(action: () -> T): T {
        Files.createDirectories(root.parent)
        return channel("guard").use { it.lock().use { action() } }
    }
    private fun lock(channel: FileChannel, shared: Boolean): FileLock? = try {
        channel.tryLock(0, Long.MAX_VALUE, shared)
    } catch (_: OverlappingFileLockException) {
        null
    }
    private var heldChannel: FileChannel? = null
    private var heldLock: FileLock? = null
    private fun acquire(shared: Boolean): Boolean {
        val channel = channel("lifecycle")
        val lock = lock(channel, shared)
        if (lock == null) {
            channel.close()
            return false
        }
        heldChannel = channel
        heldLock = lock
        return true
    }
    private fun release() {
        heldLock?.release()
        heldChannel?.close()
        heldLock = null
        heldChannel = null
    }
    private fun pending(): Path = sidecar("reset")
    private fun pendingText(): String? {
        val path = pending()
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return null
        check(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) <= 256) {
            "Invalid reset coordination record"
        }
        return Files.readString(path)
    }
    private fun writePending(value: String) {
        Files.writeString(
            pending(),
            value,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS,
        )
    }

    /** Returns a warning if an earlier reset worker terminated without finishing. */
    fun enterApplication(): String? = guarded {
        check(heldLock == null)
        val pending = pendingText()
        var warning: String? = null
        if (pending != null) {
            check(acquire(false)) { "An application data reset is in progress" }
            try {
                val fields = pending.split('|')
                val pid = fields.getOrNull(1)?.toLongOrNull()
                val started = fields.getOrNull(2)?.toLongOrNull()
                val alive = pid != null && started != null && ProcessHandle.of(pid).orElse(null)?.let {
                    it.isAlive && it.info().startInstant().orElse(null)?.toEpochMilli() == started
                } == true
                check(!alive) { "An application data reset is in progress" }
                Files.delete(pending())
                warning = "A previous factory reset did not finish. Some application data may remain."
            } finally {
                release()
            }
        }
        check(acquire(true)) { "Application data is in use by a reset worker" }
        warning
    }

    /** Release access when an application session ends. */
    fun leaveApplication() = guarded { release() }

    /** Upgrade the initiating instance to exclusive access before starting a reset. */
    fun beginReset(token: String, launch: () -> Process) = guarded {
        check(heldLock != null && pendingText() == null) { "Application data is busy" }
        release()
        if (!acquire(false)) {
            check(acquire(true)) { "Application data is busy" }
            error("Close other Auras Orbit instances before resetting")
        }
        try {
            val self = ProcessHandle.current()
            val started = self.info().startInstant().orElseThrow().toEpochMilli()
            writePending("$token|${self.pid()}|$started|starting")
            val child = launch().toHandle()
            val childStarted = child.info().startInstant().orElseThrow().toEpochMilli()
            writePending("$token|${child.pid()}|$childStarted|active")
        } catch (failure: Exception) {
            Files.deleteIfExists(pending())
            release()
            check(acquire(true)) { "Application data is busy" }
            throw failure
        }
        // Keep the exclusive lock until this application exits.
    }

    /** Called by the worker after the initiating process has exited. */
    fun enterWorker(token: String) = guarded {
        check(pendingText()?.startsWith("$token|") == true) { "Reset request is no longer active" }
        check(acquire(false)) { "Application data is still in use" }
    }

    fun finishWorker(token: String, success: Boolean) = guarded {
        try {
            if (pendingText()?.startsWith("$token|") == true) {
                if (success) Files.deleteIfExists(pending()) else writePending("$token|0|0|failed")
            }
        } finally {
            release()
        }
    }
}
