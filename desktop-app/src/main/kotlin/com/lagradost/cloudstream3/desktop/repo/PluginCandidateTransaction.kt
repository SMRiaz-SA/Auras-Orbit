package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.cloudstream3.desktop.pluginbrowser.BrowserWorkerDirectory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/** Private, short-lived app data for candidate workers. Never follows links on cleanup. */
private class CandidateValidationData : AutoCloseable {
    val directory: File = BrowserWorkerDirectory.create().toFile()

    override fun close() {
        Files.walkFileTree(
            directory.toPath(),
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    // Windows junctions can be reported as directories and traversed
                    // even without FOLLOW_LINKS. Delete the reparse point itself.
                    if (attrs.isOther || attrs.isSymbolicLink) {
                        Files.delete(dir)
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, failure: java.io.IOException?): FileVisitResult {
                    if (failure != null) throw failure
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
}

/**
 * Serialize new candidate transactions across threads and cooperating app processes.
 * The lock is never deleted: another process may already have opened the inode.
 */
internal object PluginMutationLock {
    private val local = Mutex()

    suspend fun <T> own(root: File, operation: suspend () -> T): T = local.withLock {
        withContext(Dispatchers.IO) {
            Files.createDirectories(root.toPath())
            val path = root.canonicalFile.resolve(".orbit-plugin-mutation.lock").toPath()
            FileChannel.open(
                path,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS,
            ).use { channel ->
                var lock = channel.tryLock()
                while (lock == null) {
                    delay(50)
                    lock = channel.tryLock()
                }
                lock.use { operation() }
            }
        }
    }
}

/** A candidate must bootstrap successfully before any active artifact or worker is touched. */
internal object PluginCandidateTransaction {
    private suspend fun <T> runStage(name: String, operation: suspend () -> T): T =
        try {
            operation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IllegalStateException("Plugin $name failed: ${failure.message ?: failure.javaClass.simpleName}", failure)
        }

    suspend fun install(
        destination: File,
        current: () -> File?,
        stagingRoot: File,
        rollbackRoot: File,
        download: suspend (File, File) -> File?,
        validate: suspend (File, File) -> Unit,
        unload: (File) -> Unit,
        activate: (File) -> Unit,
        afterActivation: (File) -> Unit = {},
        checkpoint: (String) -> Unit = {},
        expectedInternalName: String? = null,
    ): File? = PluginMutationLock.own(rollbackRoot) {
        // Do not start a new mutation over unresolved rollback evidence.
        PluginRecoveryJournal.requireNoPendingRecovery(rollbackRoot)
        val target = destination.canonicalFile
        val root = rollbackRoot.canonicalFile.toPath()
        require(target.toPath().startsWith(root)) { "Plugin destination outside Extensions" }
        val old = current()?.canonicalFile ?: target.takeIf(File::isFile)
        require(old == null || old.toPath().startsWith(root)) { "Active plugin outside Extensions" }
        val targetArtifacts = PluginFileUtils.pluginArtifactFiles(target).map(File::getCanonicalFile)
        val oldArtifacts = old?.let(PluginFileUtils::pluginArtifactFiles).orEmpty().map(File::getCanonicalFile)
        val artifacts = (targetArtifacts + oldArtifacts).distinct()
        fun snapshot() = artifacts.associateWith { file ->
            if (file.isFile) PluginFileUtils.sha256(file) else null
        }
        val before = snapshot()
        Files.createDirectories(stagingRoot.toPath())
        val stage = Files.createTempDirectory(stagingRoot.toPath(), ".orbit-candidate-").toFile()
        try {
            val candidate = stage.resolve(target.name)
            val downloaded = runStage("download and conversion") { download(candidate, stage) } ?: return@own null
            require(downloaded.canonicalFile == candidate.canonicalFile && candidate.isFile)
            if (expectedInternalName != null) {
                runStage("identity validation") { PluginFileUtils.requireCandidateIdentity(candidate, expectedInternalName) }
            }
            val originalHash = PluginFileUtils.sha256(candidate)
            // Keep the archive beside the destination for atomic promotion. Browser
            // data needs a much shorter path than the staged archive can provide.
            CandidateValidationData().use { validation ->
                runStage("worker bootstrap") { validate(candidate, validation.directory) }
            }
            check(PluginFileUtils.sha256(candidate) == originalHash) { "Candidate changed during validation" }
            check(snapshot() == before) { "Installed plugin changed during validation" }

            val stagedArtifacts = PluginFileUtils.pluginArtifactFiles(candidate)
            val promotion = stagedArtifacts.zip(targetArtifacts).filter { (source, _) ->
                Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)
            }
            require(promotion.any { (source, _) -> source == candidate }) { "Candidate archive missing" }
            val hashes = promotion.associate { (source, _) -> source to PluginFileUtils.sha256(source) }
            // Flush staged artifacts before publishing the prepared journal.
            promotion.forEach { (source, _) ->
                FileChannel.open(source.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
            }
            val expected = artifacts.associateWith { artifact ->
                promotion.firstOrNull { it.second == artifact }?.first?.let(hashes::getValue)
            }
            PluginFileUtils.withFileRollback(
                files = artifacts,
                backupRoot = rollbackRoot,
                promotedHashes = expected,
                checkpoint = checkpoint,
                onBeforeRestore = { unload(target) },
                onAfterRestore = { old?.takeIf(File::isFile)?.let(activate) },
            ) {
                old?.let(unload)
                if (old != target) unload(target)
                target.parentFile.mkdirs()
                val promotedDestinations = promotion.map { it.second }.toSet()
                artifacts.forEachIndexed { index, file ->
                    // Keep existing destinations intact until their atomic replacement.
                    if (file !in promotedDestinations) Files.deleteIfExists(file.toPath())
                    checkpoint("delete-$index")
                }
                promotion.forEachIndexed { index, (source, dest) ->
                    check(PluginFileUtils.sha256(source) == hashes.getValue(source)) { "Staged artifact changed" }
                    Files.move(
                        source.toPath(),
                        dest.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                    check(PluginFileUtils.sha256(dest) == hashes.getValue(source)) { "Promoted artifact mismatch" }
                    checkpoint("promote-$index")
                }
                runStage("activation") {
                    activate(target)
                    afterActivation(target)
                }
                target
            }
        } finally {
            // Only a directory allocated by this transaction; no live profile.
            stage.deleteRecursively()
        }
    }
}
