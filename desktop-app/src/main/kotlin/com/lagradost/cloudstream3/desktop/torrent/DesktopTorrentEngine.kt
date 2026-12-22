package com.lagradost.cloudstream3.desktop.torrent

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.storage.DesktopDataStore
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
import java.net.URLEncoder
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

    private suspend fun tryRetire(hash: String): Boolean = try {
        drop(hash)
    } catch (_: Exception) {
        false
    }

    // Retry one old retirement per operation, rotating failures to keep the work bounded.
    private suspend fun retryPending() {
        val hash = pendingRetirements.firstOrNull() ?: return
        pendingRetirements.remove(hash)
        if (hash in owners.values) return
        if (!withContext(NonCancellable) { tryRetire(hash) }) pendingRetirements.add(hash)
    }

    suspend fun acquire(owner: TorrentStreamOwner, link: String, title: String): String =
        mutex.withLock {
            check(!owner.closed.get()) { "Torrent stream was released" }
            check(owner !in owners) { "Torrent stream owner is already in use" }
            retryPending()
            check(owners.size + pendingRetirements.size < 128) { "Too many active torrent streams" }
            check(!owner.closed.get()) { "Torrent stream was released" }
            // A blocking add may finish after its caller is cancelled. Record the result
            // before returning to a cancellable context so release can retire it.
            withContext(NonCancellable) {
                val hash = add(link, title) ?: throw IllegalStateException("Failed to add torrent to TorrServer")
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
                    AppLogger.w("DesktopTorrentEngine: Torrent retirement failed")
                }
            }
        }
    }
}

internal fun extractTorrentMagnet(rawUrl: String): String? {
    val prefix = "magnet:?xt="
    val start = rawUrl.indexOf(prefix, ignoreCase = true)
    return if (start < 0) null else prefix + rawUrl.substring(start + prefix.length)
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

        val rawUrl = link.url.trim()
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

        val hash = ownership.acquire(owner, magnetLink, link.name)
        currentCoroutineContext().ensureActive()

        // Wait up to 12 seconds for torrent metadata (files list) from DHT / trackers
        var fileIdx = 1
        var seeds = 0
        var peers = 0
        var totalSize = 0L

        for (i in 0..24) {
            val stats = api.getTorrentStats(hash)
            if (stats != null) {
                seeds = stats.connectedSeeders
                peers = stats.activePeers
                totalSize = stats.torrentSize
                if (stats.fileStats.isNotEmpty()) {
                    val requestedFile = stremioFileIdx?.let { requestedIndex ->
                        // Stremio indexes torrent files from zero; TorrServer exposes its selected
                        // files in order and uses its own file id in the stream URL.
                        stats.fileStats.getOrNull(requestedIndex)
                            ?: stats.fileStats.firstOrNull { it.id == requestedIndex }
                    }
                    if (requestedFile != null) {
                        fileIdx = if (requestedFile.id > 0) requestedFile.id else 1
                        AppLogger.i("DesktopTorrentEngine selected Stremio file index $stremioFileIdx (TorrServer id=$fileIdx)")
                        break
                    }

                    val videoFiles = stats.fileStats.filter { file ->
                        val ext = file.path.substringAfterLast('.', "").lowercase()
                        ext in listOf("mkv", "mp4", "avi", "mov", "webm", "ts", "m4v")
                    }
                    val bestFile = videoFiles.maxByOrNull { it.length } ?: stats.fileStats.maxByOrNull { it.length }
                    if (bestFile != null) {
                        fileIdx = if (bestFile.id > 0) bestFile.id else 1
                        AppLogger.i("DesktopTorrentEngine matched video file (id=$fileIdx, size=${bestFile.length})")
                        break
                    }
                }
            }
            delay(500)
        }

        // TorrServer has no `preload` action on POST /torrents. Its preload query is
        // handled synchronously by GET /stream and may block until its configured
        // preload completes. Let MPV's existing /stream?...&play request drive
        // buffering instead of issuing an unsupported action or delaying that GET.
        check(!owner.closed.get()) { "Torrent stream was released" }
        val encodedMagnet = URLEncoder.encode(magnetLink, "UTF-8")
        val streamUrl = "${binary.baseUrl}/stream?link=$encodedMagnet&index=$fileIdx&play"
        AppLogger.i("DesktopTorrentEngine resolved stream (File #$fileIdx, Seeds: $seeds, Peers: $peers)")

        startStatsPolling(owner, hash)

        return newExtractorLink(
            source = link.source,
            name = link.name,
            url = streamUrl,
            type = ExtractorLinkType.VIDEO,
        ) {
            this.referer = ""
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
