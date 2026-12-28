package com.lagradost.cloudstream3.desktop.torrent

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.storage.DesktopDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

data class P2pLiveTelemetry(
    val active: Boolean = false,
    val hash: String? = null,
    val downloadSpeed: Long = 0L,
    val uploadSpeed: Long = 0L,
    val peers: Int = 0,
    val seeds: Int = 0,
    val preloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val progressPercent: Int = 0,
    val statusText: String? = null,
)

/** A consumer owns its stream until release, including while resolution is suspended. */
class TorrentStreamOwner {
    internal val closed = AtomicBoolean(false)

    fun release() {
        if (closed.compareAndSet(false, true)) DesktopTorrentEngine.release(this)
    }
}

/** Serializes server mutations and shares a torrent until its last consumer releases it. */
internal class TorrentOwnership(
    private val add: suspend (String, String) -> String?,
    private val drop: suspend (String) -> Boolean,
) {
    private val mutex = Mutex()
    private val owners = mutableMapOf<TorrentStreamOwner, String>()
    private val pendingRetirements = linkedSetOf<String>()
    private val retirementScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var retirementRetryJob: Job? = null

    private suspend fun tryRetire(hash: String): Boolean = try {
        withTimeoutOrNull(RETIREMENT_DROP_TIMEOUT_MS) { drop(hash) } == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    // Retry one old retirement per operation, rotating failures to keep the work bounded.
    private suspend fun retryPending(): Boolean? {
        val hash = pendingRetirements.firstOrNull() ?: return null
        pendingRetirements.remove(hash)
        if (hash in owners.values) return true
        val removed = withContext(NonCancellable) { tryRetire(hash) }
        if (!removed) pendingRetirements.add(hash)
        return removed
    }

    private fun schedulePendingRetirementRetry() {
        if (retirementRetryJob?.isActive == true) return
        retirementRetryJob = retirementScope.launch {
            var backoffMs = RETIREMENT_RETRY_INITIAL_DELAY_MS
            while (isActive) {
                val retired = mutex.withLock {
                    if (pendingRetirements.isEmpty()) {
                        retirementRetryJob = null
                        return@withLock null
                    }
                    retryPending()
                } ?: return@launch

                if (retired) {
                    backoffMs = RETIREMENT_RETRY_INITIAL_DELAY_MS
                } else {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(RETIREMENT_RETRY_MAX_DELAY_MS)
                }
            }
        }
    }

    suspend fun acquire(owner: TorrentStreamOwner, link: String, title: String, addOverride: (suspend () -> String?)? = null): String =
        mutex.withLock {
            check(!owner.closed.get()) { "Torrent stream was released" }
            check(owner !in owners) { "Torrent stream owner is already in use" }
            retryPending()
            check(owners.size + pendingRetirements.size < 128) { "Too many active torrent streams" }
            check(!owner.closed.get()) { "Torrent stream was released" }
            // A blocking add may finish after its caller is cancelled. Record the result
            // before returning to a cancellable context so release can retire it.
            withContext(NonCancellable) {
                val hash = (if (addOverride != null) addOverride() else add(link, title))
                    ?: throw IllegalStateException("Failed to add torrent to TorrServer")
                owners[owner] = hash
                hash
            }
        }

    suspend fun release(owner: TorrentStreamOwner) {
        mutex.withLock {
            retryPending()
            val hash = owners.remove(owner) ?: return
            if (hash !in owners.values) {
                // Keep the lock until the bounded retirement attempts finish. A new
                // acquire must not race an old drop for the same torrent.
                withContext(NonCancellable) {
                    repeat(2) { attempt ->
                        val removed = tryRetire(hash)
                        if (removed) return@withContext
                        if (attempt == 0) delay(250)
                    }
                    pendingRetirements.add(hash)
                    schedulePendingRetirementRetry()
                    AppLogger.w("DesktopTorrentEngine: Torrent retirement failed")
                }
            }
        }
    }

    private companion object {
        const val RETIREMENT_DROP_TIMEOUT_MS = 20_000L
        const val RETIREMENT_RETRY_INITIAL_DELAY_MS = 250L
        const val RETIREMENT_RETRY_MAX_DELAY_MS = 30_000L
    }
}

internal fun extractTorrentMagnet(rawUrl: String): String? {
    val prefix = "magnet:?xt="
    val start = rawUrl.indexOf(prefix, ignoreCase = true)
    return if (start < 0) null else prefix + rawUrl.substring(start + prefix.length)
}

internal fun selectTorrentVideoFile(files: List<TorrServerFileStat>, requestedIndex: Int?): TorrServerFileStat? {
    val videoExtensions = setOf("mkv", "mp4", "avi", "mov", "webm", "ts", "m4v", "mpeg", "mpg", "m2ts")
    fun isVideo(file: TorrServerFileStat): Boolean =
        file.id >= 0 && file.length > 0 && file.path.substringAfterLast('.', "").lowercase() in videoExtensions

    // Go's omitempty can omit ID zero only on the first entry of a zero-based list.
    val normalized = if (files.firstOrNull()?.id == -1 &&
        files.drop(1).withIndex().all { (index, file) -> file.id == index + 1 }
    ) {
        listOf(files.first().copy(id = 0)) + files.drop(1)
    } else {
        files
    }
    if (normalized.any { it.id < 0 } || normalized.map { it.id }.distinct().size != normalized.size) return null

    if (requestedIndex != null) {
        // TorrServer versions use zero-based or one-based IDs. Only translate
        // an explicit index when the complete list has an unambiguous sequence.
        val ordered = normalized.sortedBy { it.id }
        val base = ordered.firstOrNull()?.id ?: return null
        if (base !in 0..1 || ordered.withIndex().any { (index, file) -> file.id != index + base }) return null
        return ordered.getOrNull(requestedIndex)?.takeIf(::isVideo)
    }
    return normalized.filter(::isVideo).maxByOrNull { it.length }
}

internal fun torrentStreamUrl(baseUrl: String, hash: String, fileId: Int): String {
    require(hash.matches(Regex("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}"))) { "Invalid torrent hash returned by server" }
    require(fileId >= 0) { "Invalid torrent file ID" }
    return "$baseUrl/stream?link=$hash&index=$fileId&play"
}

object DesktopTorrentEngine {
    private const val STREMIO_FILE_INDEX_PREFIX = "stremio-file-index:"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val binary = DesktopTorrServerBinary()
    val api = DesktopTorrServerApi(binary)

    private val _telemetry = MutableStateFlow(P2pLiveTelemetry())
    val telemetry: StateFlow<P2pLiveTelemetry> = _telemetry.asStateFlow()

    private var pollingJob: Job? = null
    private var pollingOwner: TorrentStreamOwner? = null
    private val pollingLock = Any()
    private val ownership = TorrentOwnership({ link, title -> api.addTorrent(link, title) }, api::dropTorrent)
    private var legacyOwner: TorrentStreamOwner? = null

    val isP2pEnabled: Boolean
        get() = DesktopDataStore.getKey<Boolean>(DesktopDataStore.PREF_P2P_ENABLED) ?: false

    fun isTorrentProvider(provider: com.lagradost.cloudstream3.MainAPI?): Boolean {
        if (provider == null) return false
        return provider.supportedTypes.any { it.name.contains("Torrent", ignoreCase = true) } ||
            provider.name.contains("torrent", ignoreCase = true) ||
            provider.name.equals("yts", ignoreCase = true) ||
            provider.mainUrl.contains("yts", ignoreCase = true) ||
            provider.mainUrl.contains("torrent", ignoreCase = true)
    }

    fun isTorrentLink(link: ExtractorLink): Boolean {
        val url = link.url.trim()
        val urlPath = url.substringBefore('#').substringBefore('?')
        return link.type == ExtractorLinkType.TORRENT ||
            link.type == ExtractorLinkType.MAGNET ||
            url.startsWith("magnet:", ignoreCase = true) ||
            url.contains("magnet:?xt=", ignoreCase = true) ||
            urlPath.endsWith(".torrent", ignoreCase = true) ||
            (url.length == 40 && url.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' })
    }

    /** Carries Stremio's optional torrent file selection through the existing playback link model. */
    fun applyStremioFileIndex(link: ExtractorLink, fileIdx: Int?) {
        if (fileIdx != null && fileIdx >= 0) {
            link.extractorData = "$STREMIO_FILE_INDEX_PREFIX$fileIdx"
        }
    }

    /** Compatibility entry point for callers using stopStream. */
    suspend fun transformLink(link: ExtractorLink): ExtractorLink {
        val owner = TorrentStreamOwner()
        synchronized(pollingLock) {
            legacyOwner?.release()
            legacyOwner = owner
        }
        return transformLink(link, owner)
    }

    suspend fun transformLink(link: ExtractorLink, owner: TorrentStreamOwner): ExtractorLink = try {
        withContext(Dispatchers.IO) { resolveLink(link, owner) }
    } catch (failure: Throwable) {
        owner.release()
        throw failure
    }

    private suspend fun resolveLink(link: ExtractorLink, owner: TorrentStreamOwner): ExtractorLink {
        if (!isP2pEnabled) {
            AppLogger.w("DesktopTorrentEngine: P2P Torrent Streaming is disabled in settings. Blocking playback.")
            throw IllegalStateException("P2P Torrent Streaming is disabled. Please enable it in Settings to stream torrents.")
        }

        val rawUrl = link.url.trim().substringBefore("#orbit-file-index=")
        val stremioFileIdx = link.extractorData
            ?.takeIf { it.startsWith(STREMIO_FILE_INDEX_PREFIX) }
            ?.removePrefix(STREMIO_FILE_INDEX_PREFIX)
            ?.toIntOrNull()
            ?.takeIf { it >= 0 }
        val extractedMagnet = extractTorrentMagnet(rawUrl)
        val magnetLink = when {
            extractedMagnet != null -> extractedMagnet
            rawUrl.length == 40 && rawUrl.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' } -> {
                buildMagnetUri(rawUrl)
            }
            else -> rawUrl
        }

        AppLogger.i("DesktopTorrentEngine initializing stream")
        synchronized(pollingLock) {
            if (!owner.closed.get() && pollingOwner == null) {
                pollingOwner = owner
                _telemetry.value = P2pLiveTelemetry(active = true, statusText = "Connecting to swarm...")
            }
        }

        binary.start()

        val hash = if (magnetLink.startsWith("http://", ignoreCase = true) || magnetLink.startsWith("https://", ignoreCase = true)) {
            when (val source = ProviderTorrentMetainfo().fetch(magnetLink, link.getAllHeaders())) {
                is ProviderTorrentSource.Metainfo -> ownership.acquire(owner, magnetLink, link.name) { api.uploadTorrent(source.bytes, link.name) }
                is ProviderTorrentSource.Magnet ->
                    ownership.acquire(owner, TorrentMagnetUri.sanitize(source.url), link.name)
            }
        } else {
            require(magnetLink.startsWith("magnet:", ignoreCase = true)) { "Unsupported torrent source" }
            ownership.acquire(owner, TorrentMagnetUri.sanitize(magnetLink), link.name)
        }
        currentCoroutineContext().ensureActive()

        // Use the file IDs returned by the server; zero is valid. Do not silently
        // substitute a different episode or a non-video file if metadata is missing.
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
        var stats: TorrServerStats? = null
        while (System.nanoTime() < deadline) {
            currentCoroutineContext().ensureActive()
            check(!owner.closed.get()) { "Torrent stream was released" }
            stats = api.getTorrentStats(hash)
            if (!stats?.fileStats.isNullOrEmpty()) break
            delay(500)
        }
        val metadata = checkNotNull(stats?.takeIf { it.fileStats.isNotEmpty() }) {
            "Torrent metadata did not become available"
        }
        val file = checkNotNull(selectTorrentVideoFile(metadata.fileStats, stremioFileIdx)) {
            if (stremioFileIdx != null) "Requested torrent video file was not found" else "Torrent contains no supported video file"
        }
        check(!owner.closed.get()) { "Torrent stream was released" }
        // Reuse the existing torrent by hash instead of making TorrServer fetch
        // the provider URL again for every MPV request.
        val endpoint = binary.requireEndpoint()
        val streamUrl = torrentStreamUrl(endpoint.baseUrl, hash, file.id)
        AppLogger.i("DesktopTorrentEngine resolved stream (File #${file.id}, Seeds: ${metadata.connectedSeeders}, Peers: ${metadata.activePeers})")

        startStatsPolling(owner, hash)

        return newExtractorLink(
            source = link.source,
            name = link.name,
            url = streamUrl,
            type = ExtractorLinkType.VIDEO,
        ) {
            this.referer = ""
            this.headers = mapOf("Authorization" to endpoint.authorization)
            this.quality = link.quality
        }
    }

    private fun startStatsPolling(owner: TorrentStreamOwner, hash: String) = synchronized(pollingLock) {
        if (owner.closed.get()) return@synchronized
        pollingOwner = owner
        pollingJob?.cancel()
        pollingJob = scope.launch {
            while (isActive && !owner.closed.get()) {
                val stats = api.getTorrentStats(hash)
                if (stats != null) {
                    val progress = if (stats.preloadSize > 0) {
                        ((stats.preloadedBytes.toDouble() / stats.preloadSize) * 100).toInt().coerceIn(0, 100)
                    } else if (stats.torrentSize > 0) {
                        ((stats.loadedSize.toDouble() / stats.torrentSize) * 100).toInt().coerceIn(0, 100)
                    } else {
                        0
                    }

                    val stateText = when {
                        stats.stat == 1 -> "Connecting to peers..."
                        stats.stat == 2 -> "Preloading buffer ($progress%)..."
                        stats.stat == 3 -> "Downloading..."
                        else -> stats.statString ?: "Streaming"
                    }

                    synchronized(pollingLock) {
                        if (pollingOwner === owner && !owner.closed.get()) {
                            _telemetry.value = P2pLiveTelemetry(
                                active = true,
                                hash = hash,
                                downloadSpeed = stats.downloadSpeedLong,
                                uploadSpeed = stats.uploadSpeedLong,
                                peers = stats.activePeers,
                                seeds = stats.connectedSeeders,
                                preloadedBytes = stats.preloadedBytes,
                                totalBytes = stats.torrentSize,
                                progressPercent = progress,
                                statusText = stateText,
                            )
                        }
                    }
                }
                delay(1000)
            }
        }
    }

    internal fun release(owner: TorrentStreamOwner) {
        synchronized(pollingLock) {
            if (pollingOwner === owner) {
                pollingJob?.cancel()
                pollingJob = null
                pollingOwner = null
                _telemetry.value = P2pLiveTelemetry()
            }
            if (legacyOwner === owner) legacyOwner = null
        }
        scope.launch { ownership.release(owner) }
    }

    fun stopStream() {
        val owner = synchronized(pollingLock) { legacyOwner }
        owner?.release()
    }
    private fun buildMagnetUri(infoHash: String): String {
        return TorrentMagnetUri.fromInfoHash(infoHash.lowercase())
    }
}
