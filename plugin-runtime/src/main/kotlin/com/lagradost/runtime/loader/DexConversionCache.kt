package com.lagradost.runtime.loader

import com.lagradost.runtime.security.PluginArchiveLimits
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * The cache is an optimization for compatibility-mode conversion. Entries are
 * usable only when their source, policy and output hashes match. The lock
 * covers publication, copying and eviction across application processes.
 */
internal object DexConversionCache {
    private const val MAX_ENTRIES = 16
    private const val MAX_BYTES = 512L * 1024 * 1024
    private val entryName = Regex("[a-zA-Z0-9_-]{1,80}-[0-9a-f]{64}\\.jar")

    @Synchronized
    fun prepare(
        source: File,
        destination: File,
        directory: File,
        policy: String,
        convert: (File, File) -> Unit = { input, output -> DexConversionWorker.convert(input, output) },
        valid: (File) -> Boolean,
    ) {
        com.lagradost.runtime.security.PluginIsolationPolicy.requireCompatibilityAllowed("Unrestricted DEX conversion")
        require(source.isFile && source.canonicalFile != destination.canonicalFile)
        require(policy.matches(Regex("[a-zA-Z0-9_-]{1,80}")))
        Files.createDirectories(directory.toPath())
        FileChannel.open(
            directory.resolve(".lock").toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        ).use { channel ->
            channel.lock().use {
                directory.listFiles()?.filter { it.name.startsWith(".dex-cache-") && it.isFile }?.forEach { it.delete() }
                val sourceHash = ExtensionLoader.sha256(source)
                val entry = directory.resolve("$policy-$sourceHash.jar")
                val identity = File(entry.path + ".identity")
                val prefix = "$policy:$sourceHash:"
                val hit = runCatching {
                    Files.isRegularFile(entry.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        Files.isRegularFile(identity.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        identity.length() in 1L..256L &&
                        identity.readText() == prefix + ExtensionLoader.sha256(entry) &&
                        valid(entry) && run {
                            PluginArchiveLimits.verify(entry)
                            true
                        }
                }.getOrDefault(false)
                if (!hit) {
                    entry.delete()
                    identity.delete()
                    val temporary = Files.createTempFile(directory.toPath(), ".dex-cache-", ".jar").toFile()
                    val temporaryIdentity = Files.createTempFile(directory.toPath(), ".dex-cache-", ".identity").toFile()
                    try {
                        convert(source, temporary)
                        check(valid(temporary)) { "Converted plugin entry point is missing" }
                        check(ExtensionLoader.sha256(source) == sourceHash) { "Plugin source changed during conversion" }
                        PluginArchiveLimits.verify(temporary)
                        temporaryIdentity.writeText(prefix + ExtensionLoader.sha256(temporary))
                        move(temporary, entry)
                        move(temporaryIdentity, identity)
                    } finally {
                        temporary.delete()
                        temporaryIdentity.delete()
                    }
                }
                Files.copy(entry.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
                check(ExtensionLoader.sha256(source) == sourceHash) { "Plugin source changed during conversion" }
                check(identity.readText() == prefix + ExtensionLoader.sha256(destination)) { "Cached conversion changed during copy" }
                entry.setLastModified(System.currentTimeMillis())
                prune(directory, entry)
            }
        }
    }

    private fun move(source: File, destination: File) {
        try {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun prune(directory: File, current: File) {
        val entries = directory.listFiles()?.filter {
            entryName.matches(it.name) && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
        }?.sortedByDescending { it.lastModified() } ?: return
        var count = 1
        var bytes = current.length()
        for (entry in entries.filter { it != current }) {
            if (count >= MAX_ENTRIES || entry.length() > MAX_BYTES - bytes) {
                if (entry.delete()) File(entry.path + ".identity").delete()
            } else {
                count++
                bytes += entry.length()
            }
        }
        directory.listFiles()?.filter {
            it.name.endsWith(".jar.identity") && entryName.matches(it.name.removeSuffix(".identity")) &&
                !File(it.path.removeSuffix(".identity")).exists()
        }?.forEach { it.delete() }
    }
}
