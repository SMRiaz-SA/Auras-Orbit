package com.lagradost.cloudstream3.desktop.downloader

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.desktop.torrent.DesktopTorrentEngine
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.common.db.DatabaseFactory
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.platform.PlatformPaths
import com.lagradost.runtime.loader.NoFollowTreeDeletion
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object DesktopDownloadManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mapper = jacksonObjectMapper()

    private fun getTurboDownloader(): TurboChunkDownloader {
        val threads = com.lagradost.common.storage.DesktopDataStore.getKey<Float>(com.lagradost.common.storage.DesktopDataStore.PREF_DOWNLOAD_THREADS)?.toInt() ?: 8
        return TurboChunkDownloader(maxWorkers = threads.coerceIn(1, 16))
    }

    fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "-")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ' ')
    }

    val downloadsDir: File
        get() {
            val custom = com.lagradost.common.storage.DesktopDataStore.getKey<String>(com.lagradost.common.storage.DesktopDataStore.PREF_DOWNLOAD_PATH)
            val dir = if (!custom.isNullOrBlank()) {
                File(custom)
            } else {
                File(PlatformPaths.appDataDir, "downloads")
            }
            dir.mkdirs()
            return dir
        }

    /** Derive staging from the persisted destination, not the current folder preference. */
    internal fun stagingDirectoryFor(task: DownloadTask): File? {
        if (!runCatching { UUID.fromString(task.id).toString() == task.id }.getOrDefault(false)) return null
        val destination = File(task.filePath)
        if (!destination.isAbsolute || destination.canonicalFile != destination.absoluteFile) return null
        val category = if (task.isMovie) {
            destination.parentFile?.parentFile
        } else {
            destination.parentFile?.parentFile?.parentFile
        }
        if (category == null || category.name != (if (task.isMovie) "Movies" else "Shows")) return null
        val root = category.parentFile?.absoluteFile ?: return null
        if (root.canonicalFile != root) return null
        val base = File(root, ".temp")
        val staging = File(base, task.id)
        // Decline redirected staging directories, including links into a different root.
        if (base.canonicalFile != base || staging.canonicalFile != staging) return null
        return staging
    }

    /** Delete only the validated task staging tree using the no-follow deletion helper. */
    internal fun cleanTaskStaging(task: DownloadTask): Long {
        val root = runCatching { stagingDirectoryFor(task)?.toPath()?.toAbsolutePath()?.normalize() }
            .getOrNull() ?: return 0L
        if (!runCatching {
                NoFollowTreeDeletion.isDirectoryWithoutLinks(root) && root.toRealPath() == root
            }.getOrDefault(false)
        ) {
            return 0L
        }

        // Count regular files for the storage display. Deletion itself uses locked,
        // no-follow traversal, independently of this best-effort measurement.
        var bytes = 0L
        runCatching {
            Files.walkFileTree(
                root,
                object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                    override fun preVisitDirectory(
                        dir: java.nio.file.Path,
                        attrs: java.nio.file.attribute.BasicFileAttributes,
                    ): java.nio.file.FileVisitResult =
                        if (NoFollowTreeDeletion.isDirectoryWithoutLinks(dir)) {
                            java.nio.file.FileVisitResult.CONTINUE
                        } else {
                            java.nio.file.FileVisitResult.SKIP_SUBTREE
                        }

                    override fun visitFile(
                        file: java.nio.file.Path,
                        attrs: java.nio.file.attribute.BasicFileAttributes,
                    ): java.nio.file.FileVisitResult {
                        if (attrs.isRegularFile && !attrs.isSymbolicLink) bytes += attrs.size()
                        return java.nio.file.FileVisitResult.CONTINUE
                    }
                },
            )
        }.getOrElse { bytes = 0L }
        NoFollowTreeDeletion.delete(root)
        return bytes
    }
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val cancelledTasks = ConcurrentHashMap.newKeySet<String>()

    // Reservations are protected by the same monitor as queue admission and dispatch.
    private val pendingAdmissions = LinkedHashMap<String, DownloadTask>()
    private val replacementAdmissions = HashMap<String, String>()
    private val deletingTasks = HashSet<String>()
    private val cleaningTasks = HashSet<String>()
    private fun isReserved(taskId: String): Boolean = taskId in deletingTasks || taskId in cleaningTasks || taskId in replacementAdmissions.values
    private var initialized = false
    private var bulkCancellation = false

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _activeSpeed = MutableStateFlow(0L)
    val activeSpeed: StateFlow<Long> = _activeSpeed.asStateFlow()

    init {
        loadTasksFromDatabase()
    }

    private fun loadTasksFromDatabase() {
        scope.launch {
            try {
                val dbTasks = DatabaseFactory.database.cloudstreamDBQueries.selectAllDownloads().executeAsList()
                val list = dbTasks.map { row ->
                    val headers: Map<String, String> = row.headersJson?.let {
                        try {
                            mapper.readValue(it)
                        } catch (_: Exception) {
                            emptyMap()
                        }
                    } ?: emptyMap()

                    var initialStatus = try {
                        DownloadStatus.valueOf(row.status)
                    } catch (_: Exception) {
                        DownloadStatus.PAUSED
                    }
                    // Reconcile interrupted active downloads on startup
                    if (initialStatus == DownloadStatus.DOWNLOADING) {
                        initialStatus = DownloadStatus.PAUSED
                        try {
                            DatabaseFactory.database.cloudstreamDBQueries.updateDownloadStatus(
                                status = DownloadStatus.PAUSED.name,
                                dateCompleted = null,
                                id = row.id,
                            )
                        } catch (_: Exception) {}
                    }

                    val existsOnDisk = try {
                        val f = File(row.filePath)
                        f.exists() && f.length() > 0L
                    } catch (_: Exception) {
                        false
                    }

                    DownloadTask(
                        id = row.id,
                        canonicalKey = row.canonicalKey,
                        showName = row.showName,
                        showUrl = row.showUrl,
                        episodeTitle = row.episodeTitle,
                        posterUrl = row.posterUrl,
                        backdropUrl = row.backdropUrl,
                        season = row.season?.toInt(),
                        episode = row.episode?.toInt(),
                        filePath = row.filePath,
                        streamUrl = row.streamUrl,
                        totalBytes = row.totalBytes,
                        downloadedBytes = row.downloadedBytes,
                        status = initialStatus,
                        quality = row.quality.toInt(),
                        apiName = row.apiName,
                        headers = headers,
                        dateAdded = row.dateAdded,
                        dateCompleted = row.dateCompleted,
                        existsOnDisk = existsOnDisk,
                    )
                }
                synchronized(this@DesktopDownloadManager) {
                    _tasks.value = list
                    initialized = true
                }

                // Startup orphan cleanup
                cleanOrphanedTempFiles()
            } catch (e: Exception) {
                AppLogger.e("Failed to load downloads from SQLite: ${e.message}")
            }
        }
    }

    fun getMaxConcurrent(): Int {
        val max = com.lagradost.common.storage.DesktopDataStore.getKey<Float>(com.lagradost.common.storage.DesktopDataStore.PREF_DOWNLOAD_MAX_CONCURRENT)?.toInt() ?: 2
        return max.coerceIn(1, 5)
    }

    @Synchronized
    fun dispatchNextTasks() {
        if (!initialized || bulkCancellation) return
        val max = getMaxConcurrent()
        // A paused/cancelled job still owns its network and file handles until its
        // finally block runs. Keep that slot occupied until the job actually exits.
        val activeCount = activeJobs.size
        val slotsAvailable = (max - activeCount).coerceAtLeast(0)
        if (slotsAvailable <= 0) return

        val queued = _tasks.value.filter { it.status == DownloadStatus.QUEUED && !activeJobs.containsKey(it.id) && !isReserved(it.id) }.take(slotsAvailable)
        for (task in queued) {
            startDownloadInternal(task.id)
        }
    }

    @Synchronized
    fun enqueue(
        canonicalKey: String,
        showName: String,
        showUrl: String,
        episodeTitle: String? = null,
        posterUrl: String? = null,
        backdropUrl: String? = null,
        season: Int? = null,
        episode: Int? = null,
        link: ExtractorLink,
        apiName: String = "",
    ): String {
        if (!initialized) {
            com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showInfo("Downloads are not ready yet. Please retry.")
            return ""
        }
        val isAdaptive = link.isM3u8 || link.isDash || link.type == ExtractorLinkType.M3U8 || link.type == ExtractorLinkType.DASH ||
            link.url.contains(".m3u8", ignoreCase = true) || link.url.contains(".mpd", ignoreCase = true)
        if (isAdaptive) {
            com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showInfo("Adaptive streams (HLS/DASH) are for live streaming only.")
            return ""
        }
        // Pending database inserts already own a reservation for this provider/work/episode.
        val existingTask = (pendingAdmissions.values + _tasks.value).find {
            (
                (canonicalKey.isNotBlank() && it.canonicalKey == canonicalKey && it.apiName == apiName) ||
                    (showUrl.isNotBlank() && it.showUrl == showUrl && it.apiName == apiName)
                ) &&
                it.season == season && it.episode == episode
        }
        if (existingTask != null) {
            if (isReserved(existingTask.id)) return existingTask.id
            val dest = File(existingTask.filePath)
            if (existingTask.status == DownloadStatus.COMPLETED && dest.exists() && dest.length() > 0) {
                com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showInfo("'$showName' is already downloaded.")
                return existingTask.id
            } else if (existingTask.status == DownloadStatus.DOWNLOADING || existingTask.status == DownloadStatus.QUEUED ||
                existingTask.status == DownloadStatus.PAUSED || activeJobs.containsKey(existingTask.id)
            ) {
                com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showInfo("'$showName' is already in download queue.")
                return existingTask.id
            }
            // Keep a failed/stale record until its replacement is durably admitted.
            // A failed folder check or insert must not discard the original task.
        }

        val id = UUID.randomUUID().toString()
        val isMovie = season == null && episode == null
        val cleanShow = sanitizeFileName(showName).take(100).trimEnd('.', ' ').ifBlank { "Untitled" }
        val downloadRoot = downloadsDir.canonicalFile
        val subDir = if (isMovie) {
            File(downloadRoot, "Movies/$cleanShow")
        } else {
            val seasonFolder = if (season != null && season > 0) "Season %02d".format(season) else "Season 01"
            File(downloadRoot, "Shows/$cleanShow/$seasonFolder")
        }

        if (subDir.canonicalFile != subDir.absoluteFile ||
            !subDir.toPath().startsWith(downloadRoot.toPath())
        ) {
            com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showError("The download folder is redirected or unavailable.")
            return ""
        }

        val sanitizedEp = com.lagradost.cloudstream3.desktop.ui.badges.CardTitleSanitizer.sanitizeEpisodeTitle(episodeTitle)
        val baseName = if (isMovie) {
            "$cleanShow (${link.quality}p)"
        } else {
            val sNum = season ?: 1
            val eNum = episode ?: 1
            val cleanEpTitle = sanitizedEp?.let { sanitizeFileName(it) }?.takeIf { it.isNotBlank() }
            if (cleanEpTitle != null) {
                "$cleanShow - S%02dE%02d - $cleanEpTitle (${link.quality}p)".format(sNum, eNum)
            } else {
                "$cleanShow - S%02dE%02d (${link.quality}p)".format(sNum, eNum)
            }
        }

        val ext = "mkv"
        // New tasks own distinct paths even for homonymous titles, concurrent admissions and other Orbit instances.
        val destinationFile = File(subDir, "${baseName.take(120).trimEnd('.', ' ')}-$id.$ext")

        val task = DownloadTask(
            id = id,
            canonicalKey = canonicalKey,
            showName = showName,
            showUrl = showUrl,
            episodeTitle = sanitizedEp,
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            season = season,
            episode = episode,
            filePath = destinationFile.absolutePath,
            streamUrl = link.url,
            totalBytes = 0L,
            downloadedBytes = 0L,
            status = DownloadStatus.QUEUED,
            quality = link.quality,
            apiName = apiName,
            headers = link.headers.toMap(),
            dateAdded = System.currentTimeMillis(),
        )

        pendingAdmissions[id] = task
        if (existingTask != null) replacementAdmissions[id] = existingTask.id
        scope.launch {
            try {
                val headersJson = mapper.writeValueAsString(task.headers)
                synchronized(this@DesktopDownloadManager) {
                    val admitted = pendingAdmissions[id] ?: return@launch
                    if (subDir.canonicalFile != subDir.absoluteFile ||
                        (!subDir.isDirectory && !subDir.mkdirs()) ||
                        subDir.canonicalFile != subDir.absoluteFile
                    ) {
                        throw java.io.IOException("Download folder is unavailable")
                    }
                    val queries = DatabaseFactory.database.cloudstreamDBQueries
                    queries.transaction {
                        queries.insertDownloadTask(
                            id = task.id,
                            canonicalKey = task.canonicalKey,
                            showName = task.showName,
                            showUrl = task.showUrl,
                            episodeTitle = task.episodeTitle,
                            posterUrl = task.posterUrl,
                            backdropUrl = task.backdropUrl,
                            season = task.season?.toLong(),
                            episode = task.episode?.toLong(),
                            filePath = task.filePath,
                            streamUrl = task.streamUrl,
                            totalBytes = 0L,
                            downloadedBytes = 0L,
                            status = admitted.status.name,
                            quality = task.quality.toLong(),
                            apiName = task.apiName,
                            headersJson = headersJson,
                            dateAdded = task.dateAdded,
                            dateCompleted = null,
                        )
                        replacementAdmissions[id]?.let { queries.deleteDownloadTask(it) }
                    }
                    val replaced = replacementAdmissions.remove(id)
                    _tasks.update { current -> current.filterNot { it.id == replaced } + admitted }
                    pendingAdmissions.remove(id)
                    dispatchNextTasks()
                }
                com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showSuccess("Added '${task.displayTitle}' (${task.quality}p) to download queue")
            } catch (e: Exception) {
                AppLogger.w("Failed to enqueue download task (${e.javaClass.simpleName})")
                com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showError("Could not save the download to the queue.")
            } finally {
                synchronized(this@DesktopDownloadManager) {
                    pendingAdmissions.remove(id)
                    replacementAdmissions.remove(id)
                    dispatchNextTasks()
                }
            }
        }

        return id
    }

    /** A completed transfer never overwrites an existing destination, even after a folder change. */
    internal fun publishCompletedFile(
        part: File,
        destination: File,
        commit: (() -> Boolean) -> Boolean = { publish -> publish() },
    ): Boolean {
        if (!part.isFile || part.length() <= 0L || destination.exists()) return false
        var candidate: java.nio.file.Path? = null
        return try {
            val target = destination.toPath().toAbsolutePath()
            if (Files.getFileStore(part.toPath()) == Files.getFileStore(target.parent)) {
                return commit {
                    Files.move(part.toPath(), target)
                    true
                }
            }
            // Staging and destination may be on different volumes. Prepare a complete
            // sibling before publishing, and keep the original part until publication.
            val sibling = Files.createTempFile(target.parent, ".orbit-download-", ".part")
            candidate = sibling
            Files.copy(part.toPath(), sibling, StandardCopyOption.REPLACE_EXISTING)
            if (Files.size(sibling) != part.length()) return false
            if (!commit {
                    Files.move(sibling, target)
                    true
                }
            ) {
                return false
            }
            // After publication, cleanup failure must not report a failed transfer.
            runCatching { Files.deleteIfExists(part.toPath()) }
            true
        } catch (e: Exception) {
            AppLogger.e("Failed to publish completed download", e)
            false
        } finally {
            candidate?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    fun startDownload(taskId: String) {
        resume(taskId)
    }

    @Synchronized
    private fun startDownloadInternal(taskId: String) {
        val currentTask = _tasks.value.find { it.id == taskId } ?: return
        if (activeJobs.containsKey(taskId) || isReserved(taskId) || currentTask.status != DownloadStatus.QUEUED) return

        cancelledTasks.remove(taskId)

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val destination = File(currentTask.filePath)
            if (destination.canonicalFile != destination.absoluteFile) {
                throw java.io.IOException("Download destination is redirected")
            }
            val stagingDir = stagingDirectoryFor(currentTask)
                ?: throw java.io.IOException("Download staging location is unavailable")
            if (!stagingDir.isDirectory && !stagingDir.mkdirs()) {
                throw java.io.IOException("Download staging could not be created")
            }
            if (stagingDirectoryFor(currentTask) != stagingDir) {
                throw java.io.IOException("Download staging location changed")
            }
            val tempPart = File(stagingDir, "stream.part")
            val streamUrl = currentTask.streamUrl
            val isTorrent = DesktopTorrentEngine.isTorrentLink(
                com.lagradost.cloudstream3.utils.newExtractorLink(
                    source = currentTask.apiName,
                    name = currentTask.showName,
                    url = streamUrl,
                    type = ExtractorLinkType.VIDEO,
                ),
            )

            AppLogger.i("DesktopDownloadManager starting sandbox download for task $taskId: ${currentTask.displayTitle}")

            try {
                val success = if (isTorrent) {
                    val owner = com.lagradost.cloudstream3.desktop.torrent.TorrentStreamOwner()
                    try {
                        val resolved = DesktopTorrentEngine.transformLink(
                            com.lagradost.cloudstream3.utils.newExtractorLink(
                                source = currentTask.apiName,
                                name = currentTask.showName,
                                url = streamUrl,
                                type = ExtractorLinkType.TORRENT,
                            ) { headers = currentTask.headers },
                            owner,
                        )
                        val proxy = com.lagradost.player.impl.proxy.LocalStreamProxy
                        val credential = checkNotNull(resolved.getAllHeaders()["Authorization"])
                        val relay = proxy.registerTorrentRelay(resolved.url, credential)
                        try {
                            getTurboDownloader().download(
                                url = proxy.torrentRelayUrl(relay),
                                headers = emptyMap(),
                                destinationFile = destination,
                                tempPartFile = tempPart,
                                totalBytesEstimated = currentTask.totalBytes,
                                onProgress = { dl, total, speed -> updateProgress(taskId, dl, total, speed) },
                                isCancelled = { cancelledTasks.contains(taskId) },
                            )
                        } finally {
                            proxy.unregisterSession(relay)
                        }
                    } finally {
                        owner.release()
                    }
                } else {
                    getTurboDownloader().download(
                        url = streamUrl,
                        headers = currentTask.headers,
                        destinationFile = destination,
                        tempPartFile = tempPart,
                        totalBytesEstimated = currentTask.totalBytes,
                        onProgress = { dl, total, speed ->
                            updateProgress(taskId, dl, total, speed)
                        },
                        isCancelled = { cancelledTasks.contains(taskId) },
                    )
                }

                if (success && !cancelledTasks.contains(taskId)) {
                    if (tempPart.exists() && tempPart.length() > 0L) {
                        destination.parentFile?.mkdirs()
                        val moved = publishCompletedFile(tempPart, destination) { publish ->
                            // Only the short final move and state transition share the pause/cancel
                            // monitor; a potentially slow cross-volume copy occurs outside it.
                            synchronized(this@DesktopDownloadManager) {
                                val current = _tasks.value.firstOrNull { it.id == taskId }
                                if (cancelledTasks.contains(taskId) || current == null ||
                                    current.status != DownloadStatus.DOWNLOADING ||
                                    current.filePath != currentTask.filePath ||
                                    destination.canonicalFile != destination.absoluteFile
                                ) {
                                    false
                                } else if (!publish()) {
                                    false
                                } else {
                                    updateTaskCompleted(taskId, destination.length())
                                    true
                                }
                            }
                        }

                        if (moved) {
                            runCatching { cleanTaskStaging(currentTask) }
                            val finalSize = destination.length()
                            com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showSuccess("Finished download: ${currentTask.displayTitle}")
                            AppLogger.i("DesktopDownloadManager task completed: ${currentTask.displayTitle} ($finalSize bytes)")
                        } else if (failActiveDownload(taskId, "Failed to save file to destination folder")) {
                            com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showError("Failed to save '${currentTask.displayTitle}' to disk.")
                        }
                    } else {
                        if (failActiveDownload(taskId, "Empty downloaded file")) {
                            com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showError("Download failed: empty stream for '${currentTask.displayTitle}'")
                        }
                    }
                } else if (cancelledTasks.contains(taskId)) {
                    // pause/cancel/resume owns the status transition; do not overwrite it here.
                } else {
                    if (failActiveDownload(taskId, "Download failed")) {
                        com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showError("Download failed for '${currentTask.displayTitle}'")
                    }
                }
            } catch (e: CancellationException) {
                AppLogger.d("Download task $taskId cancelled/paused: ${e.message}")
            } catch (e: Exception) {
                AppLogger.w("Download error on task $taskId: ${e.javaClass.simpleName}")
                failActiveDownload(taskId, "Download failed")
            }
        }

        if (activeJobs.putIfAbsent(taskId, job) != null) {
            job.cancel()
            return
        }
        updateTaskStatus(taskId, DownloadStatus.DOWNLOADING)
        // Completion runs even if cancellation occurs before the coroutine body starts.
        job.invokeOnCompletion { failure ->
            synchronized(this@DesktopDownloadManager) {
                if (activeJobs.remove(taskId, job)) {
                    if (failure != null && failure !is CancellationException) {
                        failActiveDownload(taskId, "Download failed")
                    }
                    cancelledTasks.remove(taskId)
                    lastDbProgressUpdate.remove(taskId)
                    recalculateTotalSpeed()
                    dispatchNextTasks()
                }
            }
        }
        job.start()
    }

    @Synchronized
    private fun failActiveDownload(taskId: String, message: String): Boolean {
        if (cancelledTasks.contains(taskId) || _tasks.value.none {
                it.id == taskId && it.status == DownloadStatus.DOWNLOADING
            }
        ) {
            return false
        }
        updateTaskStatus(taskId, DownloadStatus.FAILED, message)
        return true
    }

    @Synchronized
    fun pause(taskId: String) {
        if (isReserved(taskId)) return
        pendingAdmissions[taskId]?.let {
            pendingAdmissions[taskId] = it.copy(status = DownloadStatus.PAUSED)
            return
        }
        if (_tasks.value.none { it.id == taskId && (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED) }) return
        val activeJob = activeJobs[taskId]
        if (activeJob == null) {
            cancelledTasks.remove(taskId)
        } else {
            cancelledTasks.add(taskId)
        }
        // The completion callback can run synchronously during cancel.
        updateTaskStatus(taskId, DownloadStatus.PAUSED)
        activeJob?.cancel()
        recalculateTotalSpeed()
        dispatchNextTasks()
    }

    @Synchronized
    fun resume(taskId: String) {
        if (isReserved(taskId)) return
        pendingAdmissions[taskId]?.let {
            pendingAdmissions[taskId] = it.copy(status = DownloadStatus.QUEUED)
            return
        }
        if (_tasks.value.none { it.id == taskId && it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED, DownloadStatus.FAILED) }) return
        if (!activeJobs.containsKey(taskId)) cancelledTasks.remove(taskId)
        updateTaskStatus(taskId, DownloadStatus.QUEUED)
        dispatchNextTasks()
    }

    @Synchronized
    fun cancel(taskId: String) {
        if (!isReserved(taskId)) cancelAndCleanup(taskId)
    }

    @Synchronized
    private fun cancelAndCleanup(taskId: String): Job {
        if (pendingAdmissions.remove(taskId) != null) return Job().apply { complete() }
        val task = _tasks.value.find { it.id == taskId } ?: return Job().apply { complete() }
        val activeJob = activeJobs[taskId]
        if (task.status != DownloadStatus.COMPLETED) {
            if (activeJob == null) {
                cancelledTasks.remove(taskId)
            } else {
                cancelledTasks.add(taskId)
            }
            updateTaskStatus(taskId, DownloadStatus.CANCELLED)
            activeJob?.cancel()
        }
        cleaningTasks.add(taskId)
        val cleanupJob = scope.launch(Dispatchers.IO) {
            activeJob?.join()
            try {
                cleanTaskStaging(task)
            } catch (e: Exception) {
                AppLogger.w("DesktopDownloadManager: Error cleaning files on cancel: ${e.message}")
            }
        }
        cleanupJob.invokeOnCompletion {
            synchronized(this@DesktopDownloadManager) {
                cleaningTasks.remove(taskId)
                dispatchNextTasks()
            }
        }
        recalculateTotalSpeed()
        dispatchNextTasks()
        return cleanupJob
    }

    suspend fun delete(taskId: String, deleteFile: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        val cleanup = synchronized(this@DesktopDownloadManager) {
            if (isReserved(taskId)) return@withContext false
            deletingTasks.add(taskId)
            cancelAndCleanup(taskId)
        }
        try {
            cleanup.join()
            val task = _tasks.value.find { it.id == taskId }
            var fileDeleted = true
            if (task != null && deleteFile && task.status == DownloadStatus.COMPLETED) {
                val file = File(task.filePath)
                try {
                    if (!file.isAbsolute || file.canonicalFile != file.absoluteFile) return@withContext false
                    NoFollowTreeDeletion.deleteRegularFile(file.toPath())
                } catch (e: Exception) {
                    fileDeleted = false
                    AppLogger.w("DesktopDownloadManager: Error deleting file: ${e.message}")
                }
            }
            if (!fileDeleted) return@withContext false
            // Do not discard the task record when the requested file could not be removed.
            cancelledTasks.remove(taskId)
            lastDbProgressUpdate.remove(taskId)
            try {
                synchronized(this@DesktopDownloadManager) {
                    DatabaseFactory.database.cloudstreamDBQueries.deleteDownloadTask(taskId)
                    _tasks.update { current -> current.filterNot { it.id == taskId } }
                }
            } catch (e: Exception) {
                AppLogger.w("Failed to delete download task from DB (${e.javaClass.simpleName})")
                return@withContext false
            }
            true
        } finally {
            synchronized(this@DesktopDownloadManager) {
                deletingTasks.remove(taskId)
                dispatchNextTasks()
            }
        }
    }

    @Synchronized
    fun pauseAll() {
        pendingAdmissions.replaceAll { _, task -> task.copy(status = DownloadStatus.PAUSED) }
        val targets = _tasks.value.filter { !isReserved(it.id) && (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED) }
        val jobs = targets.mapNotNull { t ->
            val job = activeJobs[t.id]
            if (job == null) {
                cancelledTasks.remove(t.id)
            } else {
                cancelledTasks.add(t.id)
            }
            updateTaskStatus(t.id, DownloadStatus.PAUSED)
            job
        }
        // Mark the entire batch before a completion can dispatch another queued job.
        jobs.forEach { it.cancel() }
        // updateTaskStatus already persists the latest synchronized state. Never write
        // an older PAUSED snapshot after a user has resumed or deleted the task.
        recalculateTotalSpeed()
    }

    @Synchronized
    fun resumeAll() {
        pendingAdmissions.replaceAll { _, task -> task.copy(status = DownloadStatus.QUEUED) }
        val paused = _tasks.value.filter { !isReserved(it.id) && (it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED) }
        for (t in paused) {
            if (!activeJobs.containsKey(t.id)) cancelledTasks.remove(t.id)
            updateTaskStatus(t.id, DownloadStatus.QUEUED)
        }
        dispatchNextTasks()
    }

    @Synchronized
    fun cancelAll() {
        val activeOrQueued = _tasks.value.filter { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED }
        pendingAdmissions.clear()
        bulkCancellation = true
        try {
            for (t in activeOrQueued) cancel(t.id)
        } finally {
            bulkCancellation = false
            recalculateTotalSpeed()
            dispatchNextTasks()
        }
    }

    @Synchronized
    fun cleanOrphanedTempFiles(): Long {
        var reclaimedBytes = 0L
        try {
            // Only a persisted terminal task establishes ownership of its staging directory.
            // Untracked or legacy partials are preserved for manual recovery.
            for (task in _tasks.value) {
                if (task.id !in activeJobs.keys && !isReserved(task.id) &&
                    task.status in setOf(DownloadStatus.COMPLETED, DownloadStatus.CANCELLED)
                ) {
                    reclaimedBytes += runCatching { cleanTaskStaging(task) }.getOrDefault(0L)
                }
            }

            AppLogger.i("DesktopDownloadManager: Cleaned orphaned temp files ($reclaimedBytes bytes reclaimed)")
        } catch (e: Exception) {
            AppLogger.w("Failed to clean orphaned temp files: ${e.message}")
        }
        return reclaimedBytes
    }

    private val lastDbProgressUpdate = ConcurrentHashMap<String, Long>()

    @Synchronized
    private fun updateProgress(taskId: String, downloaded: Long, total: Long, speed: Long) {
        if (cancelledTasks.contains(taskId) || _tasks.value.none { it.id == taskId && it.status == DownloadStatus.DOWNLOADING }) return
        _tasks.update { current ->
            current.map { t ->
                if (t.id == taskId) {
                    val remaining = (total - downloaded).coerceAtLeast(0L)
                    val eta = if (speed > 0L) remaining / speed else 0L
                    t.copy(
                        downloadedBytes = downloaded,
                        totalBytes = total,
                        speedBytesSec = speed,
                        etaSeconds = eta,
                    )
                } else {
                    t
                }
            }
        }
        recalculateTotalSpeed()

        val now = System.currentTimeMillis()
        val lastUpdate = lastDbProgressUpdate[taskId] ?: 0L
        if (now - lastUpdate > 3000L) {
            lastDbProgressUpdate[taskId] = now
            scope.launch(Dispatchers.IO) { persistLatestTask(taskId) }
        }
    }

    @Synchronized
    private fun updateTaskStatus(taskId: String, status: DownloadStatus, error: String? = null) {
        _tasks.update { current ->
            current.map { t ->
                if (t.id == taskId) {
                    t.copy(
                        status = status,
                        speedBytesSec = 0L,
                        errorMessage = error,
                        dateCompleted = if (status == DownloadStatus.COMPLETED) t.dateCompleted else null,
                    )
                } else {
                    t
                }
            }
        }
        scope.launch(Dispatchers.IO) { persistLatestTask(taskId) }
    }

    @Synchronized
    private fun updateTaskCompleted(taskId: String, finalSize: Long) {
        _tasks.update { current ->
            current.map { t ->
                if (t.id == taskId) {
                    t.copy(
                        status = DownloadStatus.COMPLETED,
                        downloadedBytes = finalSize,
                        totalBytes = finalSize,
                        speedBytesSec = 0L,
                        dateCompleted = System.currentTimeMillis(),
                        existsOnDisk = true,
                    )
                } else {
                    t
                }
            }
        }
        scope.launch(Dispatchers.IO) { persistLatestTask(taskId) }
    }

    /** Async writes persist the latest snapshot under the same monitor as state mutations.
     * A delayed progress write therefore cannot restore DOWNLOADING after completion or pause. */
    @Synchronized
    private fun persistLatestTask(taskId: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        try {
            val queries = DatabaseFactory.database.cloudstreamDBQueries
            queries.transaction {
                queries.updateDownloadProgress(
                    downloadedBytes = task.downloadedBytes,
                    totalBytes = task.totalBytes,
                    status = task.status.name,
                    id = taskId,
                )
                queries.updateDownloadStatus(
                    status = task.status.name,
                    dateCompleted = task.dateCompleted,
                    id = taskId,
                )
            }
        } catch (e: Exception) {
            AppLogger.e("Failed to persist download state", e)
        }
    }

    private fun recalculateTotalSpeed() {
        val total = _tasks.value.filter { it.status == DownloadStatus.DOWNLOADING }.sumOf { it.speedBytesSec }
        _activeSpeed.value = total
    }
}
