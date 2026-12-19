package com.lagradost.cloudstream3.desktop.pluginworker

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Explicit qualification-only AppContainer provisioning. The trusted host must provision
 * a dedicated SID and narrow ACLs for the runtime, archive and scoped storage first.
 * No profile files or credentials are copied, and missing provisioning fails closed.
 * This is not a complete provider capability broker.
 */
internal object WindowsPluginIsolationProvision {
    private const val ROOT = "auras.plugin.worker.appContainerRoot"
    private const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
    private val sidPattern = Regex("S-1-15-2(?:-[0-9]{1,10}){7}")

    // Freeze policy in the trusted host for its lifetime; no per-call downgrade.
    val required: Boolean = com.lagradost.runtime.security.PluginIsolationPolicy.requiresAppContainer
    private val configuredRoot = System.getProperty(ROOT)

    data class Scope(val packageSid: String, val storage: File, val archive: File)

    /** The grant record is installed beside sid.txt and pinned before it is read. */
    fun approvedOrigins(scope: Scope): Set<String> {
        val record = scope.storage.parentFile.resolve("origins.txt").absoluteFile
        val bytes = WindowsTrustedLauncher.withPinned(record) {
            Files.newInputStream(record.toPath(), LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(16385) }
        }
        require(bytes.size <= 16384) { "Plugin origin record exceeds limit" }
        return ScopedPluginHttpBroker.parseApprovedOrigins(bytes)
    }

    fun resolve(plugin: File, profile: File): Scope? {
        if (!required) return null
        val root = File(requireNotNull(configuredRoot) { "Required AppContainer provisioning is missing" })
        return resolveProvisioned(root, plugin, profile, verifyTrust = true)
    }

    internal fun resolveProvisioned(root: File, plugin: File, profile: File, verifyTrust: Boolean = false): Scope {
        require(root.isAbsolute) { "AppContainer provisioning root must be absolute" }
        val rootPath = checkedDirectory(root.toPath())
        val pluginPath = plugin.toPath().toAbsolutePath().normalize()
        require(Files.isRegularFile(pluginPath, LinkOption.NOFOLLOW_LINKS))
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(pluginPath).use { input ->
            val buffer = ByteArray(8192)
            var bytes = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(count > 0) { "Plugin archive read stalled" }
                bytes += count
                require(bytes <= MAX_ARCHIVE_BYTES) { "Plugin archive exceeds isolation admission budget" }
                digest.update(buffer, 0, count)
            }
            require(bytes > 0) { "Empty plugin archive" }
        }
        val archiveId = HexFormat.of().formatHex(digest.digest())
        val profileId = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256")
                .digest(profile.canonicalPath.toByteArray(Charsets.UTF_8)),
        )
        val archiveDirectory = checkedDirectory(rootPath.resolve(archiveId))
        val stagedArchive = archiveDirectory.resolve("plugin.cs3")
        require(
            Files.isRegularFile(stagedArchive, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(stagedArchive) in 1L..MAX_ARCHIVE_BYTES,
        ) { "Missing staged plugin archive" }
        val stagedDigest = MessageDigest.getInstance("SHA-256")
        fun <T> readTrusted(path: Path, operation: () -> T): T =
            if (verifyTrust) WindowsTrustedLauncher.withPinned(path.toFile(), operation) else operation()
        readTrusted(stagedArchive) {
            Files.newInputStream(stagedArchive).use { input ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(count > 0)
                    total += count
                    require(total <= MAX_ARCHIVE_BYTES)
                    stagedDigest.update(buffer, 0, count)
                }
            }
        }
        require(HexFormat.of().formatHex(stagedDigest.digest()) == archiveId) {
            "Staged plugin archive digest mismatch"
        }
        val scopeDirectory = checkedDirectory(archiveDirectory.resolve(profileId))
        val sidFile = scopeDirectory.resolve("sid.txt")
        require(
            Files.isRegularFile(sidFile, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(sidFile) in 1L..256L,
        ) { "Missing or invalid AppContainer SID record" }
        val sid = readTrusted(sidFile) { Files.newInputStream(sidFile).use { it.readNBytes(257) } }.let {
            require(it.size <= 256) { "AppContainer SID record exceeded size limit" }
            String(it, Charsets.US_ASCII).trim()
        }
        require(sidPattern.matches(sid)) { "Invalid AppContainer SID" }
        val storage = checkedDirectory(scopeDirectory.resolve("data"))
        val profilePath = profile.canonicalFile.toPath()
        require(!storage.startsWith(profilePath) && !profilePath.startsWith(storage)) {
            "AppContainer storage must be separate from application data"
        }
        return Scope(sid, storage.toFile(), stagedArchive.toFile())
    }

    private fun checkedDirectory(path: Path): Path {
        require(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)) {
            "Missing or redirected AppContainer provisioning directory"
        }
        val normalized = path.toAbsolutePath().normalize()
        val real = path.toRealPath()
        require(real == normalized) { "Redirected AppContainer provisioning directory" }
        return real
    }
}
