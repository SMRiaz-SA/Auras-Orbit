package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.common.logging.AppLogger
import com.lagradost.common.platform.PlatformPaths
import com.lagradost.runtime.loader.ExtensionLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

/**
 * Internal file utility for plugin downloads, hashing, and cache directories.
 * Not part of the public API — consumed by the desktop plugin repository and lifecycle UI.
 */
internal object PluginFileUtils {
    internal class ConversionFailure(pluginName: String, cause: Throwable) :
        IllegalStateException("Plugin DEX conversion failed for $pluginName", cause)

    fun getExtensionsDir(): File = PlatformPaths.extensionsDir

    fun safeDirectoryName(value: String): String {
        val cleaned = value.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return if (cleaned.isBlank() || cleaned.all { it == '.' }) "_" else cleaned
    }

    fun repositoryDirectoryCollisionKey(repoName: String): String =
        safeDirectoryName(repoName).lowercase(Locale.ROOT)

    internal fun hasRepositoryFolderCollision(repositories: List<com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData>, repoName: String): Boolean {
        val matchingRepositories = repositories.filter { it.name == repoName }
        if (matchingRepositories.size > 1) return true
        val folderName = matchingRepositories.singleOrNull()?.storageName ?: repoName
        val folderKey = repositoryDirectoryCollisionKey(folderName)
        return repositories.count { repositoryDirectoryCollisionKey(it.storageName) == folderKey } > 1
    }

    fun repositoryDirectory(repoName: String): File {
        val root = getExtensionsDir().canonicalFile
        val repositories = DesktopRepositoryManager.getSavedRepositories()
        require(!hasRepositoryFolderCollision(repositories, repoName)) {
            "Repository '$repoName' shares a legacy plugin folder; install and update operations are blocked until the folder identity is resolved."
        }
        val storageName = repositories.singleOrNull { it.name == repoName }?.storageName ?: repoName
        val directory = File(root, safeDirectoryName(storageName)).canonicalFile
        require(directory.parentFile == root) { "Repository directory must be inside Extensions" }
        return directory
    }

    fun pluginFile(repoName: String, internalName: String, suffix: String): File {
        val directory = repositoryDirectory(repoName)
        val file = File(directory, safeDirectoryName(internalName) + suffix).canonicalFile
        require(file.parentFile == directory) { "Plugin file must be inside its repository" }
        return file
    }

    /**
     * Returns a source plugin package and all of its generated cache artifacts, including
     * identity markers. Callers pass the source path selected by the installed-plugin scan.
     */
    internal fun pluginArtifactFiles(pluginFile: File): List<File> {
        val name = pluginFile.name
        val sourceSuffix = listOf(".cs3", ".dex", ".jar")
            .firstOrNull { name.endsWith(it, ignoreCase = true) }
        val stem = sourceSuffix?.let { name.dropLast(it.length) } ?: pluginFile.nameWithoutExtension
        val parent = pluginFile.parentFile
        val archives = listOf(
            File(parent, "$stem.jar"),
            File(parent, "$stem-jvm.jar"),
            File(parent, "$stem-secure.jar"),
            File(parent, "$stem.cs3"),
            File(parent, "$stem.dex"),
        )
        return withCacheIdentityFiles(archives)
    }

    /** Manifest internalName is the stable identity across versions and repositories. */
    internal fun installedPluginIdentity(internalName: String): String = internalName

    /** Read the candidate itself without the installed-manifest cache. */
    internal fun requireCandidateIdentity(file: File, expected: String) {
        val manifest = java.util.zip.ZipFile(file).use { zip ->
            val entry = zip.getEntry("manifest.json") ?: error("Candidate manifest is missing")
            require(entry.size in 1L..65536L) { "Candidate manifest exceeds the size limit" }
            zip.getInputStream(entry).use { input ->
                val bytes = input.readNBytes(65537)
                require(bytes.size <= 65536) { "Candidate manifest exceeds the size limit" }
                PluginNetworkClient.mapper.readTree(bytes)
            }
        }
        val actual = manifest.path("internalName").takeIf { it.isTextual }?.asText()
            ?: manifest.path("name").takeIf { it.isTextual }?.asText()
            ?: manifest.path("pluginClassName").takeIf { it.isTextual }?.asText()?.substringAfterLast('.')
        require(!actual.isNullOrBlank() && actual == expected) {
            "Candidate plugin identity '${actual ?: "missing"}' does not match '$expected'"
        }
    }

    /** Adds each JVM archive's cache identity marker to a rollback or cleanup set. */
    internal fun withCacheIdentityFiles(files: List<File>): List<File> = files
        .flatMap { file ->
            if (file.extension.equals("jar", ignoreCase = true)) {
                listOf(file, File(file.path + ".identity"))
            } else {
                listOf(file)
            }
        }
        .distinctBy { it.absoluteFile.normalize().path }

    private fun isCanonicalWithoutFollowingLinks(path: Path, canonical: Path): Boolean {
        return try {
            val normalized = path.toAbsolutePath().normalize()
            if (Files.exists(normalized, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                normalized.toRealPath(java.nio.file.LinkOption.NOFOLLOW_LINKS) == canonical
            } else {
                val parent = normalized.parent ?: return false
                val canonicalParent = canonical.parent ?: return false
                normalized.fileName == canonical.fileName &&
                    parent.toRealPath(java.nio.file.LinkOption.NOFOLLOW_LINKS) ==
                    canonicalParent.toRealPath(java.nio.file.LinkOption.NOFOLLOW_LINKS)
            }
        } catch (_: java.io.IOException) {
            false
        }
    }

    /**
     * Keep the current plugin files available until a replacement has downloaded and loaded.
     * The callbacks unload a partially loaded replacement before restoring files, then reload
     * the previous plugin after every file has been restored.
     */
    internal suspend fun <T> withFileRollback(
        files: List<File>,
        onBeforeRestore: () -> Unit = {},
        onAfterRestore: () -> Unit = {},
        backupRoot: File = getExtensionsDir(),
        promotedHashes: Map<File, String?>? = null,
        checkpoint: (String) -> Unit = {},
        operation: suspend () -> T,
    ): T = withContext(Dispatchers.IO) {
        val targets = withCacheIdentityFiles(files).map { it.canonicalFile }.distinct()
        if (!backupRoot.exists()) backupRoot.mkdirs()
        val owned = promotedHashes != null
        val preparing = Files.createTempDirectory(
            backupRoot.toPath(),
            if (owned) ".orbit-preparing-" else ".plugin-rollback-",
        ).toFile()
        var backupDir = preparing
        val backups = try {
            targets.mapIndexed { index, target ->
                val backup = File(backupDir, index.toString())
                val existed = target.isFile
                if (existed) Files.copy(target.toPath(), backup.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
                target to backup.takeIf { existed }
            }.let { snapshots ->
                PluginRecoveryJournal.prepare(backupDir, snapshots, promotedHashes)
                if (!owned) {
                    snapshots
                } else {
                    val published = backupRoot.resolve(".plugin-rollback-" + java.util.UUID.randomUUID())
                    Files.move(preparing.toPath(), published.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    backupDir = published
                    checkpoint("published")
                    snapshots.map { (target, backup) -> target to backup?.let { published.resolve(it.name) } }
                }
            }
        } catch (failure: Throwable) {
            com.lagradost.runtime.loader.NoFollowTreeDeletion.deleteIfPossible(backupDir.toPath())
            throw failure
        }

        var preserveBackup = false
        try {
            operation().also { PluginRecoveryJournal.finish(backupDir, "committed") }
        } catch (failure: Throwable) {
            preserveBackup = true
            var restored = true
            try {
                onBeforeRestore()
            } catch (rollbackFailure: Throwable) {
                restored = false
                failure.addSuppressed(rollbackFailure)
            }

            backups.forEach { (target, backup) ->
                try {
                    if (backup == null) {
                        Files.deleteIfExists(target.toPath())
                    } else {
                        target.parentFile?.mkdirs()
                        restoreAtomically(backup, target)
                    }
                } catch (rollbackFailure: Throwable) {
                    restored = false
                    failure.addSuppressed(rollbackFailure)
                }
            }
            if (restored) {
                try {
                    onAfterRestore()
                } catch (rollbackFailure: Throwable) {
                    restored = false
                    failure.addSuppressed(rollbackFailure)
                }
            }
            if (restored) {
                try {
                    PluginRecoveryJournal.finish(backupDir, "restored")
                } catch (journalFailure: Throwable) {
                    restored = false
                    failure.addSuppressed(journalFailure)
                }
            }
            preserveBackup = !restored
            throw failure
        } finally {
            if (preserveBackup) {
                AppLogger.w("Plugin rollback incomplete; recovery snapshots retained in " + backupDir.name)
            } else if (owned) {
                // A terminal manifest is atomically retired before any snapshot
                // is deleted. Retain evidence if cleanup cannot be completed.
                runCatching { PluginRecoveryJournal.retireOwnedTerminal(backupRoot, backupDir, checkpoint) }
                    .onFailure { AppLogger.w("Plugin transaction cleanup deferred: " + backupDir.name) }
            } else {
                com.lagradost.runtime.loader.NoFollowTreeDeletion.deleteIfPossible(backupDir.toPath())
            }
        }
    }

    internal suspend fun removeOwnedArtifacts(
        root: File,
        files: List<File>,
        before: () -> Unit = {},
        afterRestore: () -> Unit = {},
        checkpoint: (String) -> Unit = {},
        repositoryMetadata: ByteArray? = null,
    ) {
        val base = root.canonicalFile.toPath()
        val targets = withCacheIdentityFiles(files).map { file ->
            val canonical = file.canonicalFile
            require(
                isCanonicalWithoutFollowingLinks(file.toPath(), canonical.toPath()) &&
                    canonical.toPath().startsWith(base) && canonical.toPath() != base &&
                    canonical.name.matches(Regex("(?i).+\\.(jar|cs3|dex)(\\.identity)?")),
            ) {
                "Uninstall target outside permitted plugin artifacts"
            }
            require(!canonical.exists() || Files.isRegularFile(canonical.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            canonical
        }.distinct()
        val metadata = root.canonicalFile.resolve("repos.json")
        val promoted = targets.associateWith<File, String?> { null }.toMutableMap()
        if (repositoryMetadata != null) {
            require(!metadata.exists() || Files.isRegularFile(metadata.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            promoted[metadata] = "sha256-" + MessageDigest.getInstance("SHA-256").digest(repositoryMetadata)
                .joinToString("") { "%02x".format(it) }
        }
        if (promoted.isEmpty()) return
        withFileRollback(
            files = promoted.keys.toList(),
            backupRoot = root,
            promotedHashes = promoted,
            onAfterRestore = afterRestore,
            checkpoint = checkpoint,
        ) {
            before()
            targets.forEachIndexed { index, file ->
                Files.deleteIfExists(file.toPath())
                checkpoint("uninstall-$index")
            }
            if (repositoryMetadata != null) {
                writeAtomicBytes(metadata, repositoryMetadata)
                checkpoint("repository-metadata")
            }
        }
    }

    internal fun writeAtomicBytes(file: File, bytes: ByteArray) {
        val target = file.toPath()
        Files.createDirectories(target.parent)
        require(
            !Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
                Files.isRegularFile(target, java.nio.file.LinkOption.NOFOLLOW_LINKS),
        ) { "Invalid metadata target" }
        val temp = Files.createTempFile(target.parent, ".orbit-metadata-", ".tmp")
        try {
            java.nio.channels.FileChannel.open(temp, java.nio.file.StandardOpenOption.WRITE).use { channel ->
                val buffer = java.nio.ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun restoreAtomically(backup: File, target: File) {
        target.parentFile?.mkdirs()
        val temporary = File.createTempFile(".${target.name}.", ".restore", target.parentFile)
        try {
            Files.copy(backup.toPath(), temporary.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
            java.nio.channels.FileChannel.open(temporary.toPath(), java.nio.file.StandardOpenOption.WRITE).use { it.force(true) }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temporary.delete()
        }
    }

    internal fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { fis ->
            val buffer = ByteArray(8192)
            var read = fis.read(buffer)
            while (read != -1) {
                digest.update(buffer, 0, read)
                read = fis.read(buffer)
            }
        }
        return "sha256-" + digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun alternatePluginUrls(
        plugin: SitePlugin,
        candidates: List<Pair<String, SitePlugin>>,
    ): List<String> = candidates.asSequence()
        .map { it.second }
        .filter {
            plugin.fileHash != null &&
                it.internalName == plugin.internalName &&
                it.fileHash.equals(plugin.fileHash, ignoreCase = true) &&
                it.url != plugin.url && PluginNetworkClient.isAllowedRepositoryUrl(it.url)
        }
        .map { it.url }
        .distinct()
        .toList()

    /**
     * Downloads a `.jar` or `.cs3` plugin to the correct repository directory.
     * Optionally fetches a pre-compiled JVM bytecode jar to bypass Dex2Jar.
     */
    suspend fun downloadPlugin(repoName: String, plugin: SitePlugin): File? = withContext(Dispatchers.IO) {
        val destFile = pluginFile(repoName, plugin.internalName, ".jar")
        val alternateUrls = alternatePluginUrls(plugin, DesktopRepositoryManager.getAllPlugins())
        downloadPlugin(plugin, destFile, (listOf(plugin.url) + alternateUrls).distinct(), PluginNetworkClient.pluginDownloadClient)
    }

    internal suspend fun downloadPlugin(
        plugin: SitePlugin,
        destFile: File,
        candidateUrls: List<String>,
        client: okhttp3.OkHttpClient,
        backupRoot: File = getExtensionsDir(),
    ): File? = withContext(Dispatchers.IO) {
        val repoDir = destFile.parentFile ?: return@withContext null
        if (!repoDir.exists()) repoDir.mkdirs()
        val tempFile = File.createTempFile(destFile.name, ".tmp", repoDir)
        val safeClient = PluginNetworkClient.enforceRepositoryTransport(client)

        try {
            var downloadSuccess = false
            for (candidateUrl in candidateUrls) {
                try {
                    require(PluginNetworkClient.isAllowedRepositoryUrl(candidateUrl)) {
                        "Plugin downloads require HTTPS"
                    }
                    val request = Request.Builder().url(candidateUrl).build()
                    safeClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw Exception("HTTP ${response.code} downloading from $candidateUrl")
                        val body = response.body
                        val contentLength = body.contentLength()
                        if (contentLength > 64 * 1024 * 1024L) {
                            throw IllegalStateException("Plugin package exceeded 64 MB maximum buffer limit")
                        }
                        FileOutputStream(tempFile).use { out ->
                            val buffer = ByteArray(8192)
                            var totalBytes = 0L
                            val input = body.byteStream()
                            var read = input.read(buffer)
                            while (read != -1) {
                                totalBytes += read
                                if (totalBytes > 64 * 1024 * 1024L) {
                                    throw IllegalStateException("Plugin package exceeded 64 MB maximum buffer limit")
                                }
                                out.write(buffer, 0, read)
                                read = input.read(buffer)
                            }
                        }
                    }

                    if (plugin.fileHash != null) {
                        val downloadHash = sha256(tempFile)
                        if (!plugin.fileHash.equals(downloadHash, ignoreCase = true)) {
                            throw IllegalStateException("Extension hash mismatch when validating '${destFile.name}'! Expected: '${plugin.fileHash}', got: '$downloadHash'.")
                        }
                    }

                    com.lagradost.runtime.security.PluginArchiveLimits.verify(tempFile)
                    downloadSuccess = true
                    break
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    AppLogger.w("Plugin download failed (${e.javaClass.simpleName}). Trying next mirror if available...")
                }
            }

            if (!downloadSuccess) {
                return@withContext null
            }

            // [PERFORMANCE] Stage and transform a pre-compiled JVM jar before committing either
            // artifact. Its marker is bound to the staged source and remains valid after both
            // files are moved into place.
            val jvmDestFile = File(destFile.parentFile, "${destFile.nameWithoutExtension}-jvm.jar")
            val jvmIdentityFile = File(jvmDestFile.path + ".identity")
            val secureDestFile = File(destFile.parentFile, "${destFile.nameWithoutExtension}-secure.jar")
            val secureIdentityFile = File(secureDestFile.path + ".identity")
            val sourceIdentityFile = File(destFile.path + ".identity")
            val dexPackageFile = File(destFile.parentFile, "${destFile.nameWithoutExtension}.cs3")
            val extractedDexFile = File(destFile.parentFile, "${destFile.nameWithoutExtension}.dex")
            val jvmTempFile = File.createTempFile(jvmDestFile.name, ".tmp", jvmDestFile.parentFile)
            val jvmTempIdentityFile = File(jvmTempFile.path + ".identity")
            var preparedJvmSidecar = false
            if (!com.lagradost.runtime.security.PluginIsolationPolicy.requiresExternalWorker &&
                !plugin.jarUrl.isNullOrBlank() && !plugin.jarHash.isNullOrBlank()
            ) {
                try {
                    require(PluginNetworkClient.isAllowedRepositoryUrl(plugin.jarUrl)) {
                        "Pre-compiled plugin downloads require HTTPS"
                    }
                    val jvmRequest = Request.Builder().url(plugin.jarUrl).build()
                    safeClient.newCall(jvmRequest).execute().use { response ->
                        if (response.isSuccessful) {
                            val body = response.body
                            if (body.contentLength() > 64 * 1024 * 1024L) {
                                throw IllegalStateException("JVM plugin exceeded 64 MB maximum buffer limit")
                            }
                            FileOutputStream(jvmTempFile).use { out ->
                                val buffer = ByteArray(8192)
                                var totalBytes = 0L
                                val input = body.byteStream()
                                var read = input.read(buffer)
                                while (read != -1) {
                                    totalBytes += read
                                    if (totalBytes > 64 * 1024 * 1024L) {
                                        throw IllegalStateException("JVM plugin exceeded 64 MB maximum buffer limit")
                                    }
                                    out.write(buffer, 0, read)
                                    read = input.read(buffer)
                                }
                            }

                            com.lagradost.runtime.security.PluginArchiveLimits.verify(jvmTempFile)
                            val downloadHash = sha256(jvmTempFile)
                            if (plugin.jarHash != downloadHash) {
                                throw IllegalStateException("JVM Extension hash mismatch when validating '${jvmDestFile.name}'! Expected: '${plugin.jarHash}', got: '$downloadHash'.")
                            }

                            ExtensionLoader.preparePrecompiledJvmJar(tempFile, jvmTempFile)
                            preparedJvmSidecar = true
                            AppLogger.i("Successfully prepared JVM bytecode for ${plugin.internalName}!")
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    AppLogger.i("Failed to download pre-compiled JVM jar (${e.javaClass.simpleName})")
                }
            }

            try {
                // A DEX candidate must translate before replacing installed files.
                // A valid precompiled sidecar keeps its existing fast path.
                if (!preparedJvmSidecar && !com.lagradost.runtime.security.PluginIsolationPolicy.requiresExternalWorker) {
                    try {
                        val conversionCache = PlatformPaths.appDataDir.resolve("plugin-conversion-cache")
                        preparedJvmSidecar = ExtensionLoader.prepareDexJvmJarIfNeeded(tempFile, jvmTempFile, conversionCache)
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        throw ConversionFailure(plugin.internalName, failure)
                    }
                }
                withFileRollback(withCacheIdentityFiles(listOf(destFile, jvmDestFile, secureDestFile, dexPackageFile, extractedDexFile)), backupRoot = backupRoot) {
                    moveReplacing(tempFile, destFile)
                    Files.deleteIfExists(sourceIdentityFile.toPath())
                    Files.deleteIfExists(secureDestFile.toPath())
                    Files.deleteIfExists(secureIdentityFile.toPath())
                    Files.deleteIfExists(dexPackageFile.toPath())
                    Files.deleteIfExists(extractedDexFile.toPath())
                    if (preparedJvmSidecar) {
                        moveReplacing(jvmTempFile, jvmDestFile)
                        moveReplacing(jvmTempIdentityFile, jvmIdentityFile)
                    } else {
                        // A cache generated from the previous source package cannot be reused
                        // with this replacement. Remove it and its marker as a single rollback set.
                        Files.deleteIfExists(jvmDestFile.toPath())
                        Files.deleteIfExists(jvmIdentityFile.toPath())
                    }
                }
            } finally {
                jvmTempFile.delete()
                jvmTempIdentityFile.delete()
            }

            return@withContext destFile
        } catch (e: CancellationException) {
            throw e
        } catch (e: ConversionFailure) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("Failed to download or unzip plugin (${e.javaClass.simpleName})")
            return@withContext null
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    /** Unloads jars and physically deletes the repo directory. */
    fun deleteRepositoryDirectory(repoName: String) {
        val repoDir = repositoryDirectory(repoName)
        if (repoDir.exists()) {
            // Must explicitly unload all plugins from this repo first to release Windows file locks
            val jars = repoDir.listFiles { f -> f.isFile && (f.extension == "jar" || f.extension == "cs3") }
            jars?.forEach { jar ->
                com.lagradost.runtime.loader.ExtensionLoader.unloadPlugin(jar.absolutePath)
            }

            // GC and finalize to release locks (same as individual plugin uninstall)
            @Suppress("ExplicitGarbageCollectionCall")
            System.gc()
            Thread.sleep(150)
            @Suppress("deprecation")
            System.runFinalization()

            val deleted = com.lagradost.runtime.loader.NoFollowTreeDeletion.deleteIfPossible(repoDir.toPath())
            AppLogger.i("Deleted physical repository directory '${repoDir.name}': ok=$deleted")
        }
    }
}
