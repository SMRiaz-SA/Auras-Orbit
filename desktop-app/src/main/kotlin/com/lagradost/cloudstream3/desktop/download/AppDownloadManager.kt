package com.lagradost.cloudstream3.desktop.download

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.common.logging.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class TaskStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class DownloadTask(
    val id: String,
    val title: String,
    val targetFile: File,
    val tempFile: File,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val status: TaskStatus = TaskStatus.RUNNING,
    val errorMessage: String? = null,
    val job: Job? = null,
    val generationId: String = UUID.randomUUID().toString(),
) {
    val progress: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else -1f

    val percent: Int
        get() = if (totalBytes > 0L) (progress * 100).toInt() else 0

    val speedFormatted: String
        get() = when {
            speedBytesPerSec >= 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB/s", speedBytesPerSec.toFloat() / (1024f * 1024f))
            speedBytesPerSec >= 1024 -> String.format(Locale.ROOT, "%.0f KB/s", speedBytesPerSec.toFloat() / 1024f)
            else -> "$speedBytesPerSec B/s"
        }

    val downloadedMB: String
        get() = String.format(Locale.ROOT, "%.1f MB", bytesDownloaded.toFloat() / (1024f * 1024f))

    val totalMB: String
        get() = if (totalBytes > 0L) String.format(Locale.ROOT, "%.1f MB", totalBytes.toFloat() / (1024f * 1024f)) else "Unknown"

    val etaSeconds: Long
        get() = if (speedBytesPerSec > 0 && totalBytes > bytesDownloaded) {
            (totalBytes - bytesDownloaded) / speedBytesPerSec
        } else {
            0L
        }

    val etaFormatted: String
        get() = when {
            etaSeconds <= 0 -> ""
            etaSeconds < 60 -> "${etaSeconds}s remaining"
            else -> "${etaSeconds / 60}m ${etaSeconds % 60}s remaining"
        }
}

internal object DownloadSizeLimits {
    const val METADATA_BYTES = 8 * 1024 * 1024
    const val EXECUTABLE_BYTES = 512L * 1024 * 1024
    const val MIN_VERIFIED_EXECUTABLE_BYTES = 1_000_000L

    fun checkLength(length: Long, maximum: Long) {
        require(length <= maximum) { "Download exceeds the permitted size" }
    }

    fun checkChunk(downloaded: Long, count: Int, maximum: Long) {
        require(count >= 0 && downloaded >= 0 && downloaded <= maximum - count) {
            "Download exceeds the permitted size"
        }
    }
}

internal data class ExecutableReleaseAsset(val apiUrl: String, val assetName: String, val tag: String?)

// Published by the official TorrServer MatriX.152 GitHub release for this exact Windows asset.
internal fun pinnedExecutableReleaseDigest(releaseAsset: ExecutableReleaseAsset): String? =
    if (
        releaseAsset.apiUrl == "https://api.github.com/repos/YouROK/TorrServer/releases/tags/MatriX.152" &&
        releaseAsset.assetName == "TorrServer-windows-amd64.exe" && releaseAsset.tag == "MatriX.152"
    ) {
        "aaedd084184a25356f2c2b8aaaff411a3106f63919c8ff3203dd4b52a12b3d74"
    } else {
        null
    }

internal suspend fun expectedExecutableReleaseDigest(
    releaseAsset: ExecutableReleaseAsset,
    fetchRemoteDigest: suspend () -> String,
): String = pinnedExecutableReleaseDigest(releaseAsset) ?: fetchRemoteDigest()

internal fun executableReleaseAsset(downloadUrl: String): ExecutableReleaseAsset {
    val uri = URI(downloadUrl)
    val segments = uri.path.trim('/').split('/')
    val latest = segments.size == 6 && segments[3] == "latest" && segments[4] == "download"
    val tagged = segments.size == 6 && segments[3] == "download" && segments[4].matches(Regex("[A-Za-z0-9._-]+")) &&
        segments[4] !in setOf(".", "..")
    require(
        uri.scheme == "https" && uri.host.equals("github.com", ignoreCase = true) &&
            uri.userInfo == null && uri.port == -1 && uri.query == null && uri.fragment == null && uri.rawPath == uri.path &&
            segments.size == 6 && segments[2] == "releases" && (latest || tagged) &&
            segments[0].matches(Regex("[A-Za-z0-9_-]+")) &&
            segments[1].matches(Regex("[A-Za-z0-9._-]+")) && segments[1] !in setOf(".", "..") &&
            segments[5].matches(Regex("[A-Za-z0-9._-]+")) && segments[5] !in setOf(".", ".."),
    ) { "Executable download must be a GitHub release asset" }

    val releasePath = if (latest) "latest" else "tags/${segments[4]}"
    val apiUrl = "https://api.github.com/repos/${segments[0]}/${segments[1]}/releases/$releasePath"
    return ExecutableReleaseAsset(apiUrl, segments[5], if (tagged) segments[4] else null)
}

object AppDownloadManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val taskLock = Any()
    private val activeCalls = ConcurrentHashMap<String, MutableSet<Call>>()
    private val mapper = jacksonObjectMapper()
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val releaseMetadataClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    fun getTask(id: String): DownloadTask? = _tasks.value.firstOrNull { it.id == id }

    fun isTaskActive(id: String): Boolean = _tasks.value.any { it.id == id && it.status == TaskStatus.RUNNING }

    private suspend fun expectedReleaseDigest(downloadUrl: String, id: String, generationId: String): String {
        val releaseAsset = executableReleaseAsset(downloadUrl)
        return expectedExecutableReleaseDigest(releaseAsset) {
            AppLogger.i("Fetching release SHA-256 metadata for ${releaseAsset.assetName}")
            val request = Request.Builder().url(releaseAsset.apiUrl).header("Accept", "application/vnd.github+json").build()
            val call = releaseMetadataClient.newCall(request)
            registerCall(id, generationId, call)
            try {
                call.expectedReleaseDigest(releaseAsset)
            } finally {
                unregisterCall(generationId, call)
            }
        }
    }

    /** Verify a cached executable against the exact GitHub release asset for its recorded version. */
    internal suspend fun verifyExistingReleaseAsset(downloadUrl: String, file: File): Boolean {
        if (!file.isFile ||
            file.length() !in
            DownloadSizeLimits.MIN_VERIFIED_EXECUTABLE_BYTES..DownloadSizeLimits.EXECUTABLE_BYTES
        ) {
            return false
        }
        return try {
            val releaseAsset = executableReleaseAsset(downloadUrl)
            val expectedDigest = expectedExecutableReleaseDigest(releaseAsset) {
                releaseMetadataClient.newCall(
                    Request.Builder().url(releaseAsset.apiUrl).header("Accept", "application/vnd.github+json").build(),
                ).expectedReleaseDigest(releaseAsset)
            }
            val actualDigest = withContext(Dispatchers.IO) {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                val context = currentCoroutineContext()
                file.inputStream().use { input ->
                    while (true) {
                        context.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                digest.digest().toHexString()
            }
            actualDigest.equals(expectedDigest, ignoreCase = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun Call.expectedReleaseDigest(releaseAsset: ExecutableReleaseAsset): String =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(IOException("Could not verify release asset"))
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            val digest = response.use { current ->
                                if (!current.isSuccessful) {
                                    throw IllegalStateException("Could not verify release asset: HTTP ${current.code}")
                                }
                                val body = current.body
                                DownloadSizeLimits.checkLength(body.contentLength(), DownloadSizeLimits.METADATA_BYTES.toLong())
                                val bytes = body.byteStream().use { it.readNBytes(DownloadSizeLimits.METADATA_BYTES + 1) }
                                DownloadSizeLimits.checkLength(bytes.size.toLong(), DownloadSizeLimits.METADATA_BYTES.toLong())
                                val release = mapper.readTree(bytes)
                                if (releaseAsset.tag != null) {
                                    require(release.path("tag_name").asText() == releaseAsset.tag) { "Release tag mismatch" }
                                }
                                val asset = release.path("assets").firstOrNull {
                                    it.path("name").asText() == releaseAsset.assetName
                                } ?: throw IllegalStateException("Release asset not found in GitHub metadata")
                                val match = Regex("sha256:([0-9a-fA-F]{64})")
                                    .matchEntire(asset.path("digest").asText())
                                    ?: throw IllegalStateException("Release asset has no SHA-256 digest")
                                match.groupValues[1].lowercase()
                            }
                            if (continuation.isActive) continuation.resume(digest)
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                },
            )
        }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }

    fun startDownload(
        id: String,
        title: String,
        url: String,
        targetFile: File,
        onComplete: ((File) -> Unit)? = null,
        startImmediately: Boolean = true,
    ): Job {
        targetFile.parentFile?.mkdirs()
        val generationId = UUID.randomUUID().toString()
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.$generationId.download.tmp")
        var downloadJob: Job? = null

        synchronized(taskLock) {
            cancelCurrentTaskLocked(id)
            val createdJob = scope.launch(start = CoroutineStart.LAZY) {
                val attemptJob = coroutineContext[Job]
                    ?: error("Download attempt coroutine has no Job")
                var lastSampleTime = System.currentTimeMillis()
                var bytesSinceSample = 0L
                var currentSpeed = 0L

                try {
                    AppLogger.i("AppDownloadManager: Starting download")
                    val expectedDigest = expectedReleaseDigest(url, id, generationId)
                    val digest = MessageDigest.getInstance("SHA-256")
                    val request = Request.Builder().url(url).build()
                    val call = client.newCall(request)
                    registerCall(id, generationId, call)
                    try {
                        call.execute().use { response ->
                            if (!response.isSuccessful) {
                                throw IllegalStateException("HTTP ${response.code}")
                            }
                            val body = response.body
                            val contentLength = body.contentLength()
                            DownloadSizeLimits.checkLength(contentLength, DownloadSizeLimits.EXECUTABLE_BYTES)

                            updateRunningTask(id, generationId) { it.copy(totalBytes = contentLength) }

                            val buffer = ByteArray(64 * 1024)
                            tempFile.outputStream().use { output ->
                                body.byteStream().use { input ->
                                    var read: Int
                                    var downloaded = 0L

                                    while (input.read(buffer).also { read = it } != -1) {
                                        currentCoroutineContext().ensureActive()
                                        DownloadSizeLimits.checkChunk(downloaded, read, DownloadSizeLimits.EXECUTABLE_BYTES)
                                        output.write(buffer, 0, read)
                                        digest.update(buffer, 0, read)
                                        downloaded += read
                                        bytesSinceSample += read

                                        val now = System.currentTimeMillis()
                                        val elapsed = now - lastSampleTime
                                        if (elapsed >= 500) {
                                            currentSpeed = (bytesSinceSample * 1000L) / elapsed
                                            lastSampleTime = now
                                            bytesSinceSample = 0L

                                            updateRunningTask(id, generationId) {
                                                it.copy(
                                                    bytesDownloaded = downloaded,
                                                    speedBytesPerSec = currentSpeed,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (contentLength > 0 && tempFile.length() != contentLength) {
                                throw IllegalStateException("Downloaded file incomplete (${tempFile.length()} / $contentLength bytes)")
                            }
                            val actualDigest = digest.digest().toHexString()
                            if (actualDigest != expectedDigest) {
                                throw IllegalStateException("Release asset SHA-256 mismatch")
                            }

                            synchronized(taskLock) {
                                val current = findTask(id, generationId)
                                if (current?.status != TaskStatus.RUNNING || !attemptJob.isActive) {
                                    throw CancellationException("Download attempt is no longer current")
                                }

                                try {
                                    Files.move(
                                        tempFile.toPath(),
                                        targetFile.toPath(),
                                        StandardCopyOption.REPLACE_EXISTING,
                                        StandardCopyOption.ATOMIC_MOVE,
                                    )
                                } catch (_: AtomicMoveNotSupportedException) {
                                    Files.move(tempFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                                }

                                targetFile.setExecutable(true)
                                updateRunningTask(id, generationId) {
                                    it.copy(
                                        bytesDownloaded = targetFile.length(),
                                        status = TaskStatus.COMPLETED,
                                        speedBytesPerSec = 0L,
                                    )
                                }
                                AppLogger.i("AppDownloadManager: Download completed")
                                try {
                                    onComplete?.invoke(targetFile)
                                } catch (callbackError: Exception) {
                                    AppLogger.e(
                                        "AppDownloadManager: Completion callback failed (${callbackError.javaClass.simpleName})",
                                    )
                                }
                            }

                            // Auto-dismiss completed task after 4 seconds.
                            delay(4000L)
                            dismissTask(id, generationId)
                        }
                    } finally {
                        unregisterCall(generationId, call)
                    }
                } catch (e: Exception) {
                    val cancelled = e is CancellationException || !currentCoroutineContext().isActive
                    withContext(NonCancellable + Dispatchers.IO) {
                        if (tempFile.exists()) tempFile.delete()
                    }
                    if (cancelled) {
                        AppLogger.i("AppDownloadManager: Download cancelled")
                        updateRunningTask(id, generationId) { it.copy(status = TaskStatus.CANCELLED, speedBytesPerSec = 0L) }
                        scheduleDismiss(id, generationId, 1500L)
                    } else {
                        AppLogger.e("AppDownloadManager: Download failed (${e.javaClass.simpleName})")
                        updateRunningTask(id, generationId) {
                            it.copy(
                                status = TaskStatus.FAILED,
                                errorMessage = "Download failed",
                                speedBytesPerSec = 0L,
                            )
                        }
                    }
                }
            }

            createdJob.invokeOnCompletion { cause ->
                if (cause is CancellationException) cancelCalls(generationId)
            }
            downloadJob = createdJob

            val newTask = DownloadTask(
                id = id,
                title = title,
                targetFile = targetFile,
                tempFile = tempFile,
                generationId = generationId,
                bytesDownloaded = 0L,
                totalBytes = 0L,
                status = TaskStatus.RUNNING,
                job = createdJob,
            )
            _tasks.update { current ->
                current.filterNot { it.id == id } + newTask
            }
        }

        // The lazy job is published on its task before it can run, so an immediate cancel
        // always has a Job and can close any registered HTTP call.
        val job = checkNotNull(downloadJob)
        if (startImmediately) job.start()
        return job
    }

    fun cancelDownload(id: String) {
        synchronized(taskLock) {
            cancelCurrentTaskLocked(id)
        }
    }

    /** Cancel only the still-current task represented by this exact job. */
    fun cancelDownload(job: Job) {
        synchronized(taskLock) {
            val task = _tasks.value.firstOrNull { it.job === job && it.status == TaskStatus.RUNNING } ?: return
            cancelCurrentTaskLocked(task.id, task.generationId)
        }
    }

    private fun cancelCurrentTaskLocked(id: String) {
        cancelCurrentTaskLocked(id, null)
    }

    private fun cancelCurrentTaskLocked(id: String, expectedGenerationId: String?) {
        val task = findTask(id) ?: return
        if (expectedGenerationId != null && task.generationId != expectedGenerationId) return
        task.job?.cancel()
        cancelCalls(task.generationId)
        scope.launch(Dispatchers.IO) {
            if (task.tempFile.exists()) task.tempFile.delete()
        }
        updateTask(id, task.generationId) {
            it.copy(status = TaskStatus.CANCELLED, speedBytesPerSec = 0L)
        }
        scheduleDismiss(id, task.generationId, 1000L)
    }

    fun dismissTask(id: String) {
        _tasks.update { current -> current.filterNot { it.id == id } }
    }

    private fun dismissTask(id: String, generationId: String) {
        _tasks.update { current ->
            current.filterNot { it.id == id && it.generationId == generationId }
        }
    }

    private fun scheduleDismiss(id: String, generationId: String, delayMs: Long) {
        scope.launch {
            delay(delayMs)
            dismissTask(id, generationId)
        }
    }

    private fun findTask(id: String, generationId: String? = null): DownloadTask? =
        _tasks.value.firstOrNull { it.id == id && (generationId == null || it.generationId == generationId) }

    private fun updateTask(id: String, generationId: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list ->
            list.map { if (it.id == id && it.generationId == generationId) transform(it) else it }
        }
    }

    private fun updateRunningTask(id: String, generationId: String, transform: (DownloadTask) -> DownloadTask) {
        updateTask(id, generationId) { task ->
            if (task.status == TaskStatus.RUNNING) transform(task) else task
        }
    }

    private fun registerCall(id: String, generationId: String, call: Call) {
        synchronized(taskLock) {
            val task = findTask(id, generationId)
                ?: throw CancellationException("Download attempt is no longer current")
            if (task.status != TaskStatus.RUNNING) {
                throw CancellationException("Download attempt is no longer active")
            }
            val taskJob = task.job
                ?: throw CancellationException("Download attempt has no job")
            if (!taskJob.isActive) throw CancellationException("Download attempt is no longer active")
            val calls = activeCalls.computeIfAbsent(generationId) { ConcurrentHashMap.newKeySet<Call>() }
            calls.add(call)
            if (!taskJob.isActive) {
                calls.remove(call)
                if (calls.isEmpty()) activeCalls.remove(generationId, calls)
                call.cancel()
                throw CancellationException("Download attempt was cancelled")
            }
        }
    }

    private fun unregisterCall(generationId: String, call: Call) {
        activeCalls.computeIfPresent(generationId) { _, calls ->
            calls.remove(call)
            if (calls.isEmpty()) null else calls
        }
    }

    private fun cancelCalls(generationId: String) {
        activeCalls[generationId]?.toList()?.forEach(Call::cancel)
    }
}
