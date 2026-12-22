package com.lagradost.cloudstream3.desktop.ui.screens.player

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.desktop.domain.player.interactor.SavePlaybackProgress
import com.lagradost.cloudstream3.desktop.player.PlayerConfig
import com.lagradost.cloudstream3.desktop.profile.ProfileManager
import com.lagradost.cloudstream3.desktop.ui.VideoLaunchData
import com.lagradost.cloudstream3.desktop.ui.base.BaseMviViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiEffect
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiEvent
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiState
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.performance.PerformanceDiagnosticStage
import com.lagradost.common.performance.PerformanceDiagnosticStatus
import com.lagradost.common.performance.PerformanceDiagnostics
import com.lagradost.common.performance.normalizePerformanceSourceLabel
import com.lagradost.common.storage.DesktopDataStore
import com.lagradost.common.storage.WatchHistory
import com.lagradost.runtime.executor.SafePluginInvoker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal fun PlayerPhase.isCurrentSource(url: String): Boolean = when (this) {
    is PlayerPhase.Probing -> link.url == url
    is PlayerPhase.Playing -> link.url == url
    else -> false
}

internal fun PlayerUiState.acceptsPlaybackAttempt(generation: Long): Boolean =
    playbackGeneration == generation && (phase is PlayerPhase.Probing || phase is PlayerPhase.Playing)

internal fun PlayerUiState.isCurrentProbe(generation: Long, url: String): Boolean =
    playbackGeneration == generation && (phase as? PlayerPhase.Probing)?.link?.url == url

class EmbeddedPlayerViewModel(
    private val savePlaybackProgress: SavePlaybackProgress = SavePlaybackProgress(),
) : BaseMviViewModel<PlayerUiState, PlayerUiEvent, PlayerUiEffect>(
    initialState = PlayerUiState(),
) {
    val playerState = PlayerState()
    private var loadLinksJob: Job? = null
    private var saveJob: Job? = null
    private var isDisposing = false

    @Volatile
    private var playbackFinished = false
    private var timeoutJob: Job? = null
    private var countdownJob: Job? = null
    private val scraper = PlayerStreamScraper(viewModelScope, isEpisodeStillNext = { episodeId ->
        val state = uiState.value
        state.nextEpisodeData?.data == episodeId && state.launchData?.history?.episodeId != episodeId
    })
    private val scrapeAttemptGeneration = AtomicLong(0L)

    private val linkRetries = mutableMapOf<String, Int>()

    @Volatile private var pendingFailureGeneration: Long? = null
    companion object {
        private const val MAX_RETRIES = 2
        private const val STREAM_UPDATE_BATCH_MS = 50L
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val autoPlay = DesktopDataStore.getKey<Boolean>(PlayerConfig.PREF_AUTO_PLAY) ?: true
            updateState { copy(autoPlayEnabled = autoPlay) }
        }

        viewModelScope.launch(Dispatchers.IO) {
            var lastSavedPositionSec = 0L

            playerState.positionMs.collect { posMs ->
                val currentPosSec = posMs / 1000L
                val durSec = playerState.durationMs.value / 1000L
                val isPaused = playerState.isPaused.value
                val currentData = uiState.value.launchData

                if (kotlin.math.abs(currentPosSec - lastSavedPositionSec) >= 5) {
                    lastSavedPositionSec = currentPosSec
                    if (currentData != null) {
                        val updatedHistory = currentData.history.copy(
                            position = currentPosSec,
                            duration = durSec,
                            updateTime = System.currentTimeMillis(),
                        )
                        savePosition(updatedHistory)
                    }
                }

                val percentage = if (durSec > 0) currentPosSec.toFloat() / durSec.toFloat() else 0f
                if (percentage >= 0.88f && uiState.value.hasNextEpisode && uiState.value.autoPlayEnabled) {
                    triggerBackgroundPreScrape()
                } else if (percentage < 0.85f && scraper.isPreScrapeActive) {
                    scraper.cancelPreScrape()
                }

                DiscordRpcCoordinator.updatePlaying(
                    launchData = currentData,
                    positionSeconds = currentPosSec,
                    durationSeconds = durSec,
                    isPaused = isPaused,
                )
            }
        }

        DiscordRpcCoordinator.attachPauseObserver(
            scope = viewModelScope,
            playerState = playerState,
            getLaunchData = { uiState.value.launchData },
        )

        viewModelScope.launch(Dispatchers.IO) {
            playerState.isPaused.collect { paused ->
                if (paused) {
                    val currentData = uiState.value.launchData ?: return@collect
                    val currentPosSec = playerState.positionMs.value / 1000L
                    val durSec = playerState.durationMs.value / 1000L
                    if (currentPosSec > 0 && durSec > 0) {
                        savePosition(
                            currentData.history.copy(
                                position = currentPosSec,
                                duration = durSec,
                                updateTime = System.currentTimeMillis(),
                            ),
                            forceNotify = true,
                        )
                    }
                }
            }
        }
    }

    override fun dispose() {
        val pendingSave = synchronized(this) {
            isDisposing = true
            saveJob
        }
        scrapeAttemptGeneration.incrementAndGet()
        scraper.cancelPreScrape()
        countdownJob?.cancel()
        timeoutJob?.cancel()
        loadLinksJob?.cancel()
        com.lagradost.cloudstream3.desktop.discord.DiscordRpcManager.onPlayerStopped()
        kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            pendingSave?.join()
        }
        val currentData = uiState.value.launchData
        val currentDurSec = playerState.durationMs.value / 1000L
        val currentPosSec = playerState.positionMs.value / 1000L
        if (currentData != null && currentDurSec > 0 && (currentPosSec > 0 || playbackFinished)) {
            val screenshotPath = "${com.lagradost.common.platform.PlatformPaths.appDataDir.absolutePath}/screenshots/history_${currentData.history.parentId}.jpg"
            val hasNextEpisode = uiState.value.hasNextEpisode
            val nextEpisodeData = uiState.value.nextEpisodeData
            val updatedHistory = currentData.history.copy(
                position = if (playbackFinished) currentDurSec else currentPosSec,
                duration = currentDurSec,
                updateTime = System.currentTimeMillis(),
            )
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                try {
                    WatchHistoryCoordinator.saveWithOptionalScreenshot(
                        history = updatedHistory,
                        captureScreenshot = {
                            java.io.File(screenshotPath).parentFile?.mkdirs()
                            playerState.takeScreenshot(screenshotPath)
                            screenshotPath.takeIf { java.io.File(it).isFile }?.let { "file:///$it" }
                        },
                        currentHistory = {
                            val latestHistory = uiState.value.launchData?.history?.takeIf {
                                it.parentId == updatedHistory.parentId && it.episodeId == updatedHistory.episodeId
                            } ?: updatedHistory
                            val latestPosition = playerState.positionMs.value / 1000L
                            val latestDuration = playerState.durationMs.value / 1000L
                            latestHistory.copy(
                                position = if (playbackFinished) {
                                    latestDuration.takeIf { it > 0 } ?: updatedHistory.duration
                                } else {
                                    latestPosition.takeIf { it > 0 } ?: updatedHistory.position
                                },
                                duration = latestDuration.takeIf { it > 0 } ?: updatedHistory.duration,
                                updateTime = System.currentTimeMillis(),
                            )
                        },
                        saveHistory = { history ->
                            WatchHistoryCoordinator.saveWithNextEpisodeQueue(
                                history = history,
                                hasNextEpisode = hasNextEpisode,
                                nextEpisode = nextEpisodeData,
                                saveProgress = savePlaybackProgress,
                                forceNotify = true,
                            )
                        },
                        onScreenshotFailure = { failure ->
                            AppLogger.w(
                                "EmbeddedPlayerViewModel",
                                "Screenshot capture failed; saving playback history without a new screenshot",
                                failure,
                            )
                        },
                    )
                } catch (e: Exception) {
                    AppLogger.e("EmbeddedPlayerViewModel", "Failed to save playback history on dispose", e)
                }
            }
        }
        playerState.detachMpv()

        super.dispose()
        saveJob?.cancel()
        countdownJob?.cancel()
        timeoutJob?.cancel()
        scraper.cancelPreScrape()
        updateState { copy(launchData = null, phase = PlayerPhase.Idle, failedLinks = emptyMap()) }
    }

    override fun handleEvent(event: PlayerUiEvent) {
        when (event) {
            is PlayerUiEvent.OnInit -> init(event.launchData)
            is PlayerUiEvent.OnLoadEpisode -> loadEpisode(event.episode)
            is PlayerUiEvent.OnLoadNextEpisode -> loadNextEpisode()
            is PlayerUiEvent.OnLoadPrevEpisode -> loadPrevEpisode()
            is PlayerUiEvent.OnPlayLoadedEpisode -> playLoadedEpisode()
            is PlayerUiEvent.OnCancelLoading -> cancelLoading()
            is PlayerUiEvent.OnCancelScraping -> cancelScraping()
            is PlayerUiEvent.OnSavePosition -> savePosition(event.history)
            is PlayerUiEvent.OnSelectShader -> selectShader(event.shaderName)
            is PlayerUiEvent.OnPlaybackError -> handlePlaybackError(event.generation, event.failedUrl, event.reason)
            is PlayerUiEvent.OnLinkChange -> handleLinkChange(event.url)
            is PlayerUiEvent.OnPlaybackReady -> handlePlaybackReady(event.generation)
            is PlayerUiEvent.OnPlaybackFinished -> handlePlaybackFinished()
            is PlayerUiEvent.OnCancelCountdown -> cancelCountdown()
            is PlayerUiEvent.OnRetryPlayback -> retryPlayback()
        }
    }

    private fun retryPlayback() {
        linkRetries.clear()
        val currentData = uiState.value.launchData ?: return
        val epId = currentData.history.episodeId
        updateState {
            copy(
                failedLinks = emptyMap(),
                nextEpisodeError = null,
            )
        }
        val provider = ProviderOwnership.resolve(currentData)
        val targetEp = currentData.episodes.find { it.data == epId }
        if (provider != null && epId != null) {
            LinkCache.remove(LinkCache.Key(provider, ProfileManager.activeProfileId, currentData.history.showUrl, epId))
            scrapeAttemptGeneration.incrementAndGet()
            updatePhase(PlayerPhase.Scraping, emptyMap())
            loadLinksJob?.cancel()
            loadLinksJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                scrapeAndPlay(provider, epId, currentData, targetEp)
            }
        } else if (currentData.links.isNotEmpty()) {
            val best = pickBestActiveLink(currentData.links, emptySet(), currentData.startPositionMs)
            if (best != null) {
                updatePhase(PlayerPhase.Probing(best, false), emptyMap())
            } else {
                updatePhase(PlayerPhase.Idle, emptyMap())
            }
        }
    }

    // Picks the best available link from the current launchData that hasn't failed.
    // Uses Android-parity QualityDataHelper score engine.
    private fun pickBestActiveLink(
        links: List<ExtractorLink>,
        failed: Set<String>,
        startPositionMs: Long = 0L,
    ): ExtractorLink? {
        val available = links.filter { it.url !in failed }
        if (available.isEmpty()) return null
        return sortLinks(available, startPositionMs).firstOrNull()
    }

    @Synchronized
    private fun updatePhase(phase: PlayerPhase, newFailedLinks: Map<String, String>? = null) {
        countdownJob?.cancel()
        val previousPhase = uiState.value.phase
        val newAttempt = phase is PlayerPhase.Probing && (
            previousPhase !is PlayerPhase.Probing || previousPhase.link.url != phase.link.url || phase.isRetry
            )
        val attemptGeneration = uiState.value.playbackGeneration + if (newAttempt) 1L else 0L
        if (newAttempt) pendingFailureGeneration = null

        // Timeout job is ONLY scheduled when we enter Probing phase.
        if (phase is PlayerPhase.Probing) {
            val isNewProbing = newAttempt
            if (isNewProbing) {
                timeoutJob?.cancel()
                val timedOutUrl = phase.link.url
                val timeoutStr = DesktopDataStore.getKey<String>(PlayerConfig.PREF_AUTO_PLAY_TIMEOUT) ?: "20000"
                val baseTimeoutMs = timeoutStr.toLongOrNull() ?: 20_000L
                val isP2p = com.lagradost.cloudstream3.desktop.torrent.DesktopTorrentEngine.isTorrentLink(phase.link) || phase.link.url.contains("127.0.0.1:8091")
                val timeoutMs = if (isP2p) 35_000L else baseTimeoutMs
                timeoutJob = viewModelScope.launch {
                    delay(timeoutMs)
                    handleProbeTimeout(attemptGeneration, timedOutUrl, timeoutMs)
                }
            }
        } else {
            timeoutJob?.cancel()
        }

        updateState {
            val links = launchData?.links.orEmpty()
            val newLaunch = if (phase is PlayerPhase.Probing) {
                launchData?.copy(initialIndex = links.indexOf(phase.link).coerceAtLeast(0))
            } else {
                launchData
            }
            copy(
                phase = phase,
                launchData = newLaunch,
                // A probing transition is a new native load attempt, including retries
                // of the same URL. BaseMpvPlayer keys its load effect on this generation.
                playbackGeneration = if (newAttempt) attemptGeneration else playbackGeneration,
                countdownToNextEpisode = null,
                failedLinks = newFailedLinks ?: failedLinks,
            )
        }
    }

    @Synchronized
    private fun handleProbeTimeout(generation: Long, url: String, timeoutMs: Long) {
        if (!uiState.value.isCurrentProbe(generation, url)) return
        AppLogger.w("EmbeddedPlayerViewModel", "Stream connection timed out after ${timeoutMs}ms, advancing to next candidate: ${url.take(80)}")
        handlePlaybackError(generation, url, "Connection Timed Out (${timeoutMs / 1000}s)")
    }

    @Synchronized
    fun isCurrentAttempt(generation: Long): Boolean {
        return pendingFailureGeneration != generation && uiState.value.acceptsPlaybackAttempt(generation)
    }

    @Synchronized
    private fun handlePlaybackReady(generation: Long) {
        if (!isCurrentAttempt(generation)) return
        timeoutJob?.cancel()
        val currentPhase = uiState.value.phase
        if (currentPhase is PlayerPhase.Probing && !currentPhase.isInitial) {
            val qualStr = if (currentPhase.link.quality > 0) " (${com.lagradost.cloudstream3.desktop.player.QualityDataHelper.formatQuality(currentPhase.link.quality)})" else ""
            sendEffect(PlayerUiEffect.ShowToast("Now playing: ${currentPhase.link.name}$qualStr"))
        }
        updateState {
            if (currentPhase is PlayerPhase.Probing) {
                copy(phase = PlayerPhase.Playing(currentPhase.link, currentPhase.stillScraping))
            } else {
                this
            }
        }
    }

    private fun handlePlaybackFinished() {
        timeoutJob?.cancel()
        // Re-read the pref fresh so a mid-session toggle takes effect immediately.
        val autoPlay = DesktopDataStore.getKey<Boolean>(PlayerConfig.PREF_AUTO_PLAY) ?: true
        val state = uiState.value
        val currentData = state.launchData
        val durationSeconds = playerState.durationMs.value / 1000L
        if (currentData != null &&
            currentData.loadResponse?.type != com.lagradost.cloudstream3.TvType.Live &&
            durationSeconds > 0
        ) {
            playbackFinished = true
            savePosition(
                currentData.history.copy(
                    position = durationSeconds,
                    duration = durationSeconds,
                    updateTime = System.currentTimeMillis(),
                ),
                forceNotify = true,
            )
        }
        val hasNext = state.hasNextEpisode
        val isOffline = state.launchData?.history?.apiName in listOf("Offline", "Local")
        // When loadResponse is null (history / deep-link launch), episodes is empty so
        // hasNextEpisode is always false. Fall back to the episode number as a heuristic —
        // if the current entry has an episode number it is a series episode and there may
        // be a next one. loadNextEpisode will surface a toast if nothing is found.
        val episodesUnknown = !isOffline && state.episodes.isEmpty() && state.launchData?.history?.episode != null
        if ((hasNext || episodesUnknown) && autoPlay) {
            startCountdown()
        }
    }

    private fun cancelCountdown() {
        countdownJob?.cancel()
        scraper.cancelPreScrape()
        updateState { copy(countdownToNextEpisode = null) }
    }

    private fun startCountdown() {
        countdownJob?.cancel()
        triggerBackgroundPreScrape()
        countdownJob = viewModelScope.launch {
            var ticks = 5L

            while (ticks > 0) {
                updateState { copy(countdownToNextEpisode = ticks.toInt()) }
                delay(1000)
                ticks--
            }
            updateState { copy(countdownToNextEpisode = null) }
            handleEvent(PlayerUiEvent.OnLoadNextEpisode)
        }
    }

    private fun triggerBackgroundPreScrape() {
        val state = uiState.value
        if (!state.autoPlayEnabled || !state.hasNextEpisode) return
        val nextEp = state.nextEpisodeData ?: return
        scraper.preScrapeNextEpisode(nextEp, state.launchData)
    }

    @Synchronized
    private fun handlePlaybackError(generation: Long, failedUrl: String, reason: String) {
        val currentState = uiState.value
        if (!isCurrentAttempt(generation)) return
        val currentPhase = currentState.phase

        // If the error arrived for a link that isn't the currently probing/playing link, ignore.
        val currentLink = when (currentPhase) {
            is PlayerPhase.Probing -> currentPhase.link
            is PlayerPhase.Playing -> currentPhase.link
            else -> null
        }
        if (currentLink == null || currentLink.url != failedUrl) {
            AppLogger.d("EmbeddedPlayerViewModel", "Ignoring error for stale link: $failedUrl")
            return
        }

        // Check retries for this specific link
        val retries = linkRetries.getOrDefault(failedUrl, 0)
        if (retries < MAX_RETRIES) {
            linkRetries[failedUrl] = retries + 1
            AppLogger.w("EmbeddedPlayerViewModel", "Retrying link ($retries/$MAX_RETRIES): $failedUrl")
            if (currentLink != null) {
                sendEffect(PlayerUiEffect.ShowToast("Stream error ($reason). Reconnecting (${retries + 1}/$MAX_RETRIES)..."))
                val startPos = playerState.positionMs.value.takeIf { it > 0L }
                    ?: currentState.launchData?.startPositionMs ?: 0L
                updateState {
                    copy(launchData = launchData?.copy(startPositionMs = startPos))
                }
                updatePhase(PlayerPhase.Probing(currentLink, currentState.isScrapingLinks, isInitial = false, isRetry = true), currentState.failedLinks)
                return
            }
        }

        AppLogger.e("EmbeddedPlayerViewModel", "Playback error on $failedUrl: $reason")
        val newFailed = currentState.failedLinks + (failedUrl to reason)
        val links = currentState.nextEpisodeLinks.ifEmpty { currentState.launchData?.links ?: emptyList() }
        val currentPos = playerState.positionMs.value
        val startPos = if (currentPos > 0L) currentPos else (currentState.launchData?.startPositionMs ?: 0L)
        val next = pickBestActiveLink(links, newFailed.keys, startPos)

        if (next != null) {
            pendingFailureGeneration = generation
            val failedLinkName = currentState.launchData?.links?.find { it.url == failedUrl }?.name ?: "Source"
            val nextQual = if (next.quality > 0) " (${com.lagradost.cloudstream3.desktop.player.QualityDataHelper.formatQuality(next.quality)})" else ""
            sendEffect(PlayerUiEffect.ShowToast("$failedLinkName failed ($reason). Falling back to ${next.name}$nextQual..."))
            updateState {
                copy(
                    launchData = launchData?.copy(startPositionMs = startPos),
                    failedLinks = newFailed,
                )
            }
            viewModelScope.launch {
                // Graceful 500ms breather so the UI can highlight the failed item in red with its reason
                delay(500)
                synchronized(this@EmbeddedPlayerViewModel) {
                    if (uiState.value.playbackGeneration == generation && pendingFailureGeneration == generation) {
                        updatePhase(PlayerPhase.Probing(next, uiState.value.isScrapingLinks, isInitial = false), newFailed)
                    }
                }
            }
        } else if (currentState.isScrapingLinks) {
            // Still scraping, wait for scrapers to produce more links.
            updatePhase(PlayerPhase.Scraping, newFailed)
        } else {
            // All links exhausted and scraping is done — enter in-player failure & diagnostics state
            AppLogger.e("EmbeddedPlayerViewModel", "All sources exhausted ($reason). Entering in-player diagnostic failure state.")
            val showName = currentState.launchData?.history?.showName ?: "Media"
            val epNum = currentState.launchData?.history?.episode?.let { "E$it" } ?: ""
            val providerName = currentState.launchData?.loadResponse?.apiName ?: currentState.launchData?.history?.apiName ?: "Provider"
            val totalCandidates = links.size
            val diagReport = buildString {
                appendLine("=== Playback Diagnostics Report ===")
                appendLine("Title: $showName $epNum".trim())
                appendLine("Provider: $providerName")
                appendLine("Total Sources Discovered: $totalCandidates")
                appendLine("Terminal Reason: $reason")
                appendLine("Failed Candidates Breakdown:")
                links.forEachIndexed { i, link ->
                    val failure = newFailed[link.url] ?: "Skipped"
                    val host = try {
                        java.net.URI(link.url).host ?: "unknown-host"
                    } catch (_: Throwable) {
                        "link-$i"
                    }
                    val q = if (link.quality > 0) "${link.quality}p" else "unknown"
                    appendLine("  [${i + 1}] ${link.name} ($q, host: $host) -> $failure")
                }
                appendLine("Generated At: ${java.time.Instant.now()}")
            }
            updateState { copy(failedLinks = newFailed) }
            updatePhase(
                PlayerPhase.Exhausted(
                    reason = "All $totalCandidates sources failed ($reason)",
                    failedLinks = newFailed,
                    diagnostics = diagReport,
                ),
                newFailed,
            )
        }
    }

    @Synchronized
    private fun handleLinkChange(url: String): Boolean {
        val currentState = uiState.value
        if (currentState.phase.isCurrentSource(url)) return false
        val link = currentState.launchData?.links?.find { it.url == url }
        if (link != null) {
            linkRetries.clear()
            val qualStr = if (link.quality > 0) " (${com.lagradost.cloudstream3.desktop.player.QualityDataHelper.formatQuality(link.quality)})" else ""
            sendEffect(PlayerUiEffect.ShowToast("Switching to ${link.name}$qualStr..."))
            val currentPos = playerState.positionMs.value
            val startPos = if (currentPos > 0L) currentPos else currentState.launchData.startPositionMs
            updateState {
                copy(launchData = launchData?.copy(startPositionMs = startPos))
            }
            updatePhase(PlayerPhase.Probing(link, currentState.isScrapingLinks, isInitial = false), emptyMap())
            return true
        }
        return false
    }

    fun selectSource(url: String): Boolean = handleLinkChange(url)

    private fun selectShader(shaderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            DesktopDataStore.setKey(
                PlayerConfig.PREF_ACTIVE_SHADER,
                shaderName,
            )
        }
        // Note: The shader will be applied on the NEXT player initialization.
        // Hot-swapping requires MPV property commands, which can be added via PlayerUiEffect if needed.
    }

    @Synchronized
    private fun savePosition(history: WatchHistory, forceNotify: Boolean = false) {
        if (isDisposing) return
        val hasNextEpisode = uiState.value.hasNextEpisode
        val nextEpisode = uiState.value.nextEpisodeData
        val previousSave = saveJob
        saveJob = viewModelScope.launch(Dispatchers.IO) {
            // Progress writes must complete in request order; cancelling an in-flight
            // database write can let an older snapshot land after a newer one.
            previousSave?.join()
            WatchHistoryCoordinator.saveWithNextEpisodeQueue(
                history = history,
                hasNextEpisode = hasNextEpisode,
                nextEpisode = nextEpisode,
                saveProgress = savePlaybackProgress,
                forceNotify = forceNotify,
            )
        }
    }

    private fun init(initialData: VideoLaunchData) {
        playbackFinished = false
        scrapeAttemptGeneration.incrementAndGet()
        linkRetries.clear()
        loadLinksJob?.cancel()
        countdownJob?.cancel()
        timeoutJob?.cancel()
        scraper.cancelPreScrape()

        val isFinished = initialData.history.duration > 0 && initialData.history.position >= initialData.history.duration - 15
        val adjustedData = if (isFinished) {
            initialData.copy(
                startPositionMs = 0L,
                history = initialData.history.copy(position = 0L),
            )
        } else {
            initialData
        }
        // Fast-path: Check EnrichedDetailsCache for immediately available logo, backdrop, or actors
        val showUrl = adjustedData.loadResponse?.url ?: adjustedData.history.showUrl
        val cacheOwner = ProviderOwnership.resolve(adjustedData)
        val cachedState = if (showUrl.isNotBlank() && cacheOwner != null) {
            com.lagradost.cloudstream3.desktop.ui.screens.details.EnrichedDetailsCache.get(cacheOwner, showUrl)
        } else {
            null
        }
        val hydratedData = if (cachedState != null) {
            adjustedData.copy(
                enrichedLogoUrl = adjustedData.enrichedLogoUrl?.takeIf { it.isNotBlank() } ?: cachedState.enrichedLogoUrl,
                enrichedBackdropUrl = adjustedData.enrichedBackdropUrl?.takeIf { it.isNotBlank() } ?: cachedState.enrichedBackdropUrl,
                enrichedActors = adjustedData.enrichedActors?.takeIf { it.isNotEmpty() } ?: cachedState.enrichedActors,
                loadResponse = adjustedData.loadResponse ?: cachedState.response,
            )
        } else {
            adjustedData
        }

        updateState {
            copy(
                launchData = hydratedData,
                phase = PlayerPhase.Idle,
                failedLinks = emptyMap(),
                playbackGeneration = playbackGeneration + 1,
            )
        }

        // Background metadata hydration pipeline:
        // Handles history launches (loadResponse == null) and quick-play launches (missing logo/cast)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val currentLaunch = uiState.value.launchData ?: hydratedData
                val currentShowUrl = currentLaunch.loadResponse?.url ?: currentLaunch.history.showUrl
                if (currentShowUrl.isBlank()) return@launch

                // 1. Ensure loadResponse is loaded
                var effectiveResp = currentLaunch.loadResponse
                if (effectiveResp == null) {
                    val provider = ProviderOwnership.resolve(currentLaunch)

                    if (provider != null) {
                        val res = SafePluginInvoker.invokeOrNull(
                            tag = "HistoryLaunch:${provider.name}",
                            timeoutMs = SafePluginInvoker.TIMEOUT_LOAD_MS,
                        ) {
                            provider.load(currentShowUrl)
                        }
                        if (res is com.lagradost.cloudstream3.LoadResponse) {
                            effectiveResp = res
                            updateState {
                                val curr = launchData
                                if (curr != null) {
                                    copy(launchData = curr.copy(loadResponse = res))
                                } else {
                                    this
                                }
                            }
                        }
                    }
                }

                // 2. If logo or cast are still missing, trigger background metadata enrichment
                if (effectiveResp != null) {
                    val activeLaunch = uiState.value.launchData ?: hydratedData
                    val missingLogo = activeLaunch.enrichedLogoUrl.isNullOrBlank() && effectiveResp.logoUrl.isNullOrBlank()
                    val missingCast = activeLaunch.enrichedActors.isNullOrEmpty() && effectiveResp.actors.isNullOrEmpty()
                    val missingBackdrop = activeLaunch.enrichedBackdropUrl.isNullOrBlank() && effectiveResp.backgroundPosterUrl.isNullOrBlank()

                    if (missingLogo || missingCast || missingBackdrop) {
                        com.lagradost.cloudstream3.desktop.metadata.MetadataPipeline.enrich(
                            loaded = effectiveResp,
                            url = currentShowUrl,
                            fetchCast = true,
                            callbacks = com.lagradost.cloudstream3.desktop.metadata.MetadataEnrichmentCallbacks(
                                onLogoLoaded = { logo ->
                                    updateState {
                                        val curr = launchData
                                        if (curr != null && (curr.enrichedLogoUrl.isNullOrBlank() || curr.enrichedLogoUrl != logo)) {
                                            copy(launchData = curr.copy(enrichedLogoUrl = logo))
                                        } else {
                                            this
                                        }
                                    }
                                },
                                onBackdropLoaded = { backdrop ->
                                    updateState {
                                        val curr = launchData
                                        if (curr != null && (curr.enrichedBackdropUrl.isNullOrBlank() || curr.enrichedBackdropUrl != backdrop)) {
                                            copy(launchData = curr.copy(enrichedBackdropUrl = backdrop))
                                        } else {
                                            this
                                        }
                                    }
                                },
                                onActorsLoaded = { actors ->
                                    updateState {
                                        val curr = launchData
                                        if (curr != null && (curr.enrichedActors.isNullOrEmpty() || curr.enrichedActors != actors)) {
                                            copy(launchData = curr.copy(enrichedActors = actors))
                                        } else {
                                            this
                                        }
                                    }
                                },
                                onMetadataLoaded = { _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, actors, _, _ ->
                                    if (!actors.isNullOrEmpty()) {
                                        updateState {
                                            val curr = launchData
                                            if (curr != null && curr.enrichedActors.isNullOrEmpty()) {
                                                copy(launchData = curr.copy(enrichedActors = actors))
                                            } else {
                                                this
                                            }
                                        }
                                    }
                                },
                            ),
                        )
                    }
                }
            } catch (e: Throwable) {
                com.lagradost.common.logging.AppLogger.w("EmbeddedPlayerViewModel", "Background metadata hydration failed: ${e.message}")
            }
        }

        // Auto-scrape initial episode if links are empty
        if (hydratedData.links.isEmpty() && hydratedData.history.episodeId != null) {
            val provider = ProviderOwnership.resolve(hydratedData)
            if (provider != null) {
                val targetEp = provider.newEpisode(hydratedData.history.episodeId!!) {
                    this.name = hydratedData.history.showName
                    this.season = hydratedData.history.season
                    this.episode = hydratedData.history.episode
                }
                updateState {
                    copy(
                        phase = PlayerPhase.Scraping,
                        targetEpisodeData = targetEp,
                        nextEpisodeLinks = emptyList(),
                        nextEpisodeSubtitles = hydratedData.subtitles,
                    )
                }

                loadLinksJob = viewModelScope.launch(Dispatchers.IO) {
                    scrapeAndPlay(provider, hydratedData.history.episodeId!!, hydratedData, targetEp)
                }
            } else {
                // Plugin not installed or apiName unknown — can't scrape, can't play.
                // Surface an error immediately rather than leaving the player on a blank screen.
                AppLogger.e("EmbeddedPlayerViewModel", "Provider missing or ambiguous for this history entry. Cannot scrape links.")
                sendEffect(PlayerUiEffect.ShowError("Plugin not found — cannot load video."))
                sendEffect(PlayerUiEffect.ClosePlayer)
            }
        } else if (hydratedData.links.isNotEmpty()) {
            // Links already provided at launch (e.g. direct open) — pick immediately
            val best = pickBestActiveLink(hydratedData.links, emptySet(), hydratedData.startPositionMs)
            if (best != null) {
                updatePhase(PlayerPhase.Probing(best, false))
            } else {
                updatePhase(PlayerPhase.Idle)
            }
        }
    }

    private fun loadEpisode(episode: Episode) {
        linkRetries.clear()
        val currentData = uiState.value.launchData ?: return

        val lockUnreleased = com.lagradost.cloudstream3.desktop.ui.theme.AppearanceConfig.lockUnreleasedEpisodes.value
        if (lockUnreleased) {
            val status = com.lagradost.cloudstream3.desktop.ui.screens.details.parseEpisodeReleaseStatus(episode)
            if (status.isUnreleased) {
                val toast = status.statusBadgeText ?: "This episode is unreleased."
                sendEffect(PlayerUiEffect.ShowToast(toast))
                return
            }
        }

        playbackFinished = false
        scrapeAttemptGeneration.incrementAndGet()
        countdownJob?.cancel()
        loadLinksJob?.cancel()
        playerState.reset()

        val isOffline = currentData.history.apiName in listOf("Offline", "Local") || java.io.File(episode.data).exists()
        if (isOffline) {
            val file = java.io.File(episode.data)
            if (file.exists()) {
                viewModelScope.launch(Dispatchers.IO) {
                    val offlineLink = com.lagradost.cloudstream3.utils.newExtractorLink(
                        source = "Downloaded (Offline)",
                        name = episode.name ?: file.name,
                        url = file.absolutePath,
                        type = if (file.name.contains(".m3u8", ignoreCase = true)) com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8 else com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO,
                    ) {
                        this.referer = ""
                        this.quality = com.lagradost.cloudstream3.utils.Qualities.Unknown.value
                    }
                    val newLaunchData = currentData.copy(
                        links = listOf(offlineLink),
                        initialIndex = 0,
                        title = episode.name ?: file.name,
                        startPositionMs = 0L,
                        history = currentData.history.copy(
                            showUrl = file.absolutePath,
                            episodeId = file.absolutePath,
                            episode = episode.episode,
                            season = episode.season,
                            position = 0L,
                            duration = 0L,
                            updateTime = System.currentTimeMillis(),
                            episodeName = episode.name,
                        ),
                    )
                    updateState {
                        copy(
                            launchData = newLaunchData,
                            phase = PlayerPhase.Probing(offlineLink, stillScraping = false),
                            targetEpisodeData = null,
                            nextEpisodeLinks = listOf(offlineLink),
                            nextEpisodeError = null,
                        )
                    }
                }
                return
            }
        }

        updateState {
            copy(
                phase = PlayerPhase.Scraping,
                nextEpisodeError = null,
                nextEpisodeLinks = emptyList(),
                nextEpisodeSubtitles = emptyList(),
                targetEpisodeData = episode,
                failedLinks = emptyMap(),
            )
        }

        val provider = ProviderOwnership.resolve(currentData)

        if (provider != null) {
            loadLinksJob = viewModelScope.launch(Dispatchers.IO) {
                scrapeAndPlay(provider, episode.data, currentData, episode)
            }
        } else {
            updateState {
                copy(
                    targetEpisodeData = null,
                    phase = PlayerPhase.Idle,
                )
            }
        }
    }

    private fun cancelLoading() {
        scrapeAttemptGeneration.incrementAndGet()
        loadLinksJob?.cancel()
        updateState {
            copy(
                targetEpisodeData = null,
                phase = PlayerPhase.Idle,
                nextEpisodeError = null,
            )
        }
    }

    private fun playLoadedEpisode() {
        linkRetries.clear()
        viewModelScope.launch(Dispatchers.IO) {
            val currentData = uiState.value.launchData ?: return@launch
            val epData = uiState.value.targetEpisodeData ?: return@launch
            val currentLinks = uiState.value.nextEpisodeLinks
            if (currentLinks.isEmpty()) return@launch

            val pastHistory = DesktopDataStore.getEpisodeWatched(
                parentId = currentData.history.parentId,
                episodeId = epData.data,
            )

            val startPos = if (pastHistory != null && pastHistory.duration > 0 && pastHistory.position < pastHistory.duration - 15) {
                pastHistory.position * 1000L
            } else {
                0L
            }

            val newHistory = currentData.history.copy(
                episodeId = epData.data,
                episode = epData.episode,
                season = epData.season,
                position = startPos / 1000L,
                duration = pastHistory?.duration ?: 0L,
            )

            val newLaunchData = currentData.copy(
                links = currentLinks,
                subtitles = uiState.value.nextEpisodeSubtitles,
                history = newHistory,
                initialIndex = 0,
                startPositionMs = startPos,
                title = buildString {
                    append(newHistory.showName)
                    if (newHistory.season != null && newHistory.episode != null) {
                        append(" - S${newHistory.season}E${newHistory.episode}")
                    } else if (newHistory.episode != null) {
                        append(" - E${newHistory.episode}")
                    }
                },
            )

            val best = pickBestActiveLink(currentLinks, uiState.value.failedLinks.keys, startPos)

            updateState {
                copy(
                    nextEpisodeError = null,
                    targetEpisodeData = null,
                    nextEpisodeLinks = emptyList(),
                    nextEpisodeSubtitles = emptyList(),
                    launchData = newLaunchData,
                )
            }
            if (best != null) {
                updatePhase(PlayerPhase.Probing(best, false))
            } else {
                updatePhase(PlayerPhase.Idle)
            }
        }
    }

    private fun loadNextEpisode() {
        linkRetries.clear()
        val episodes = uiState.value.episodes
        val currentData = uiState.value.launchData ?: return
        val currentEpId = currentData.history.episodeId
        var currentIndex = episodes.indexOfFirst { it.data == currentEpId }

        // Fallback by episode number if data/URL ID matching didn't resolve index
        if (currentIndex == -1) {
            val currentEpNum = currentData.history.episode
            val currentSeasonNum = currentData.history.season
            if (currentEpNum != null) {
                currentIndex = episodes.indexOfFirst { it.episode == currentEpNum && (currentSeasonNum == null || it.season == currentSeasonNum) }
            }
        }

        val nextEpisode = if (currentIndex != -1 && currentIndex + 1 < episodes.size) {
            episodes[currentIndex + 1]
        } else if (currentIndex == -1 && episodes.isNotEmpty()) {
            val currentEpNum = currentData.history.episode
            val currentSeasonNum = currentData.history.season
            if (currentEpNum != null) {
                episodes.find { it.episode == currentEpNum + 1 && (currentSeasonNum == null || it.season == currentSeasonNum) }
                    ?: episodes.find { it.season == (currentSeasonNum ?: 1) + 1 && (it.episode == 1 || it.episode == 0) }
            } else {
                null
            }
        } else {
            null
        }

        if (nextEpisode != null) {
            val lockUnreleased = com.lagradost.cloudstream3.desktop.ui.theme.AppearanceConfig.lockUnreleasedEpisodes.value
            if (lockUnreleased) {
                val status = com.lagradost.cloudstream3.desktop.ui.screens.details.parseEpisodeReleaseStatus(nextEpisode)
                if (status.isUnreleased) {
                    updateState {
                        copy(
                            phase = PlayerPhase.Idle,
                            countdownToNextEpisode = null,
                        )
                    }
                    sendEffect(PlayerUiEffect.ShowToast("Next episode is unreleased (${status.statusBadgeText ?: "Upcoming"})"))
                    return
                }
            }
            loadEpisode(nextEpisode)
        } else {
            updateState {
                copy(
                    phase = PlayerPhase.Idle,
                    countdownToNextEpisode = null,
                )
            }
            sendEffect(PlayerUiEffect.ShowToast("No next episode found"))
        }
    }

    private fun loadPrevEpisode() {
        linkRetries.clear()
        val episodes = uiState.value.episodes
        val currentData = uiState.value.launchData ?: return
        val currentEpId = currentData.history.episodeId
        var currentIndex = episodes.indexOfFirst { it.data == currentEpId }

        if (currentIndex == -1) {
            val currentEpNum = currentData.history.episode
            val currentSeasonNum = currentData.history.season
            if (currentEpNum != null) {
                currentIndex = episodes.indexOfFirst { it.episode == currentEpNum && (currentSeasonNum == null || it.season == currentSeasonNum) }
            }
        }

        val prevEpisode = if (currentIndex > 0) episodes[currentIndex - 1] else null

        if (prevEpisode != null) {
            loadEpisode(prevEpisode)
        } else {
            updateState {
                copy(
                    phase = PlayerPhase.Idle,
                    countdownToNextEpisode = null,
                )
            }
            sendEffect(PlayerUiEffect.ShowToast("No previous episode found"))
        }
    }

    private fun cancelScraping() {
        scrapeAttemptGeneration.incrementAndGet()
        loadLinksJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            val currentLinks = uiState.value.nextEpisodeLinks.ifEmpty { uiState.value.launchData?.links ?: emptyList() }
            val current = uiState.value.launchData
            val startPos = current?.startPositionMs ?: 0L
            val sortedLinks = sortLinks(currentLinks, startPos)
            val best = pickBestActiveLink(sortedLinks, uiState.value.failedLinks.keys, startPos)

            if (best != null && current != null) {
                val epData = uiState.value.targetEpisodeData
                val pastHistory = if (epData != null) {
                    DesktopDataStore.getEpisodeWatched(
                        parentId = current.history.parentId,
                        episodeId = epData.data,
                    )
                } else {
                    null
                }
                val resumeStartPos = if (pastHistory != null && pastHistory.duration > 0 && pastHistory.position < pastHistory.duration - 15) {
                    pastHistory.position * 1000L
                } else {
                    startPos
                }

                val newHistory = if (epData != null) {
                    current.history.copy(
                        episodeId = epData.data,
                        episode = epData.episode,
                        season = epData.season,
                        position = resumeStartPos / 1000L,
                        duration = pastHistory?.duration ?: 0L,
                    )
                } else {
                    current.history
                }

                val newLaunchData = current.copy(
                    links = sortedLinks,
                    subtitles = uiState.value.nextEpisodeSubtitles.ifEmpty { current.subtitles },
                    history = newHistory,
                    initialIndex = sortedLinks.indexOfFirst { it.url == best.url }.coerceAtLeast(0),
                    startPositionMs = resumeStartPos,
                    title = if (epData != null) {
                        buildString {
                            append(newHistory.showName)
                            if (newHistory.season != null && newHistory.episode != null) {
                                append(" - S${newHistory.season}E${newHistory.episode}")
                            } else if (newHistory.episode != null) {
                                append(" - E${newHistory.episode}")
                            }
                        }
                    } else {
                        current.title
                    },
                )

                updateState {
                    copy(
                        launchData = newLaunchData,
                        nextEpisodeLinks = sortedLinks,
                        targetEpisodeData = null,
                        nextEpisodeError = null,
                    )
                }
                updatePhase(PlayerPhase.Probing(best, stillScraping = false))
            } else {
                updateState {
                    val newPhase = when (val p = phase) {
                        is PlayerPhase.Scraping -> PlayerPhase.Idle
                        is PlayerPhase.Probing -> p.copy(stillScraping = false)
                        is PlayerPhase.Playing -> p.copy(stillScraping = false)
                        else -> p
                    }
                    copy(phase = newPhase)
                }
            }
        }
    }

    private fun sortLinks(
        links: List<ExtractorLink>,
        startPositionMs: Long = 0L,
    ): List<ExtractorLink> {
        return com.lagradost.cloudstream3.desktop.player.QualityDataHelper.sortLinks(links)
    }

    private suspend fun scrapeAndPlay(
        provider: MainAPI,
        targetEpisodeId: String,
        baseLaunchData: VideoLaunchData,
        targetEpisodeData: Episode? = null,
        allowSelfHealing: Boolean = true,
    ) {
        val scrapeAttempt = scrapeAttemptGeneration.incrementAndGet()
        val hasStartedPlaying = AtomicBoolean(false)

        // Fetch DB data outside of the callbacks and StateFlow CAS loops!
        val current = if (allowSelfHealing) uiState.value.launchData ?: baseLaunchData else baseLaunchData
        val cacheKey = LinkCache.Key(provider, ProfileManager.activeProfileId, current.history.showUrl, targetEpisodeId)
        fun isCurrentAttempt(): Boolean = scrapeAttempt == scrapeAttemptGeneration.get() &&
            cacheKey.profileId == ProfileManager.activeProfileId
        val pastHistory = if (targetEpisodeData != null) {
            DesktopDataStore.getEpisodeWatched(
                parentId = current.history.parentId,
                episodeId = targetEpisodeData.data,
            )
        } else {
            null
        }

        val startPos = if (pastHistory != null && pastHistory.duration > 0 && pastHistory.position < pastHistory.duration - 15) {
            pastHistory.position * 1000L
        } else {
            0L
        }

        val newHistory = if (targetEpisodeData != null) {
            current.history.copy(
                episodeId = targetEpisodeData.data,
                episode = targetEpisodeData.episode,
                season = targetEpisodeData.season,
                position = startPos / 1000L,
                duration = pastHistory?.duration ?: 0L,
            )
        } else {
            null
        }

        val autoPlay = DesktopDataStore.getKey<Boolean>(PlayerConfig.PREF_AUTO_PLAY) ?: true

        val tmdbId = current.loadResponse?.syncData?.get("tmdb")?.toIntOrNull()
        val targetSeason = targetEpisodeData?.season
        val hasDualCast = current.enrichedActors?.any { it.voiceActor != null } == true
        val newSeasonActors = if (!hasDualCast && tmdbId != null && targetSeason != null && targetSeason > 0 && targetSeason != current.history.season) {
            try {
                val fetched = com.lagradost.cloudstream3.desktop.ui.screens.details.TmdbEnrichmentService.fetchSeasonCredits(tmdbId, targetSeason)
                if (fetched.isNotEmpty()) fetched else current.enrichedActors
            } catch (_: Throwable) {
                current.enrichedActors
            }
        } else {
            current.enrichedActors
        }

        fun buildLaunchData(links: List<ExtractorLink>, subtitles: List<com.lagradost.cloudstream3.SubtitleFile>): VideoLaunchData {
            return if (targetEpisodeData != null && newHistory != null) {
                current.copy(
                    links = links,
                    subtitles = subtitles,
                    history = newHistory,
                    initialIndex = 0,
                    startPositionMs = startPos,
                    enrichedActors = newSeasonActors,
                    title = buildString {
                        append(newHistory.showName)
                        if (newHistory.season != null && newHistory.episode != null) {
                            append(" - S${newHistory.season}E${newHistory.episode}")
                        } else if (newHistory.episode != null) {
                            append(" - E${newHistory.episode}")
                        }
                    },
                )
            } else {
                current.copy(links = links, subtitles = subtitles, initialIndex = 0)
            }
        }

        if (!isCurrentAttempt()) return
        val cached = LinkCache.get(cacheKey)
        if (cached != null && cached.links.isNotEmpty()) {
            AppLogger.i("EmbeddedPlayerViewModel:${provider.name}", "Using cached links for episode")
            val sortedLinks = sortLinks(cached.links, startPos)

            val newLaunchData = if (targetEpisodeData != null && newHistory != null) {
                current.copy(
                    links = sortedLinks,
                    subtitles = cached.subtitles,
                    history = newHistory.copy(position = startPos / 1000L, duration = pastHistory?.duration ?: 0L),
                    initialIndex = 0,
                    startPositionMs = startPos,
                    enrichedActors = newSeasonActors,
                    title = buildString {
                        append(newHistory.showName)
                        if (newHistory.season != null && newHistory.episode != null) {
                            append(" - S${newHistory.season}E${newHistory.episode}")
                        } else if (newHistory.episode != null) {
                            append(" - E${newHistory.episode}")
                        }
                    },
                )
            } else {
                current.copy(
                    links = sortedLinks,
                    subtitles = cached.subtitles,
                    initialIndex = 0,
                )
            }

            val bestLink = pickBestActiveLink(sortedLinks, emptySet(), startPos)
            if (!isCurrentAttempt()) return
            AppLogger.i("EmbeddedPlayerViewModel:${provider.name}", "Cache hit — playable link selected: ${bestLink != null}")
            updateState {
                copy(
                    nextEpisodeLinks = sortedLinks,
                    nextEpisodeSubtitles = cached.subtitles,
                    launchData = newLaunchData,
                    targetEpisodeData = null,
                    nextEpisodeError = null,
                    failedLinks = emptyMap(),
                )
            }
            if (bestLink != null) {
                updatePhase(PlayerPhase.Probing(bestLink, false))
            } else {
                updatePhase(PlayerPhase.Idle)
            }
            return
        }

        val scrapeStartedAtNanos = System.nanoTime()
        val scrapeDiagnosticSource = normalizePerformanceSourceLabel(provider.name) ?: "unknown"

        // Providers can invoke link callbacks rapidly. Keep every result, but sort and
        // publish them in short batches instead of copying the growing list per callback.
        val streamBatchLock = Any()
        val streamFlushLock = Any()
        val pendingStreamLinks = ArrayList<ExtractorLink>()
        var pendingSeekabilityRefresh = false
        var pendingStreamFlushJob: Job? = null

        lateinit var flushPendingStreamUpdates: (Job?) -> Unit

        fun scheduleStreamUpdateFlush() {
            synchronized(streamBatchLock) {
                if (pendingStreamFlushJob?.isActive == true) return
                pendingStreamFlushJob = viewModelScope.launch {
                    delay(STREAM_UPDATE_BATCH_MS)
                    flushPendingStreamUpdates(kotlinx.coroutines.currentCoroutineContext()[Job])
                }
            }
        }

        flushPendingStreamUpdates = flush@{ scheduledJob ->
            // Serialize the timer and end-of-scrape flush so finalization always sees
            // callbacks that were already removed from the pending batch.
            synchronized(streamFlushLock) {
                val (batchLinks, refreshOrdering) = synchronized(streamBatchLock) {
                    if (scheduledJob != null && pendingStreamFlushJob !== scheduledJob) {
                        return@flush
                    }
                    val links = pendingStreamLinks.toList()
                    pendingStreamLinks.clear()
                    val refresh = pendingSeekabilityRefresh
                    pendingSeekabilityRefresh = false
                    val currentJob = pendingStreamFlushJob
                    pendingStreamFlushJob = null
                    if (scheduledJob == null) currentJob?.cancel()
                    links to refresh
                }

                if (!isCurrentAttempt()) return@flush
                if (batchLinks.isEmpty() && !refreshOrdering) return@flush

                updateState {
                    if (!isCurrentAttempt()) return@updateState this
                    val sortedLinks = sortLinks(nextEpisodeLinks + batchLinks, startPos)
                    val currentLaunch = launchData
                    val updatedLaunch = if (currentLaunch != null && currentLaunch.history.episodeId == targetEpisodeId) {
                        currentLaunch.copy(links = sortedLinks)
                    } else {
                        currentLaunch
                    }

                    copy(
                        nextEpisodeLinks = sortedLinks,
                        launchData = updatedLaunch,
                    )
                }

                if (!isCurrentAttempt()) return@flush
                val currentState = uiState.value
                if (currentState.phase is PlayerPhase.Exhausted && !hasStartedPlaying.get()) {
                    val sortedLinks = currentState.nextEpisodeLinks
                    val best = pickBestActiveLink(sortedLinks, emptySet(), startPos)
                    if (best != null && hasStartedPlaying.compareAndSet(false, true)) {
                        val launch = buildLaunchData(sortedLinks, currentState.nextEpisodeSubtitles)
                        updateState {
                            if (!isCurrentAttempt() || phase !is PlayerPhase.Exhausted) {
                                this
                            } else {
                                copy(
                                    launchData = launch,
                                    targetEpisodeData = null,
                                    nextEpisodeError = null,
                                )
                            }
                        }
                        if (
                            isCurrentAttempt() &&
                            uiState.value.phase is PlayerPhase.Exhausted &&
                            uiState.value.launchData?.history?.episodeId == targetEpisodeId
                        ) {
                            LinkCache.set(cacheKey, sortedLinks, currentState.nextEpisodeSubtitles)
                            viewModelScope.launch {
                                if (isCurrentAttempt() && uiState.value.phase is PlayerPhase.Exhausted) {
                                    updatePhase(PlayerPhase.Probing(best, false))
                                }
                            }
                        }
                    }
                }
            }
        }

        val result = scraper.executeScrape(
            provider = provider,
            targetEpisodeId = targetEpisodeId,
            autoPlay = autoPlay,
            currentLaunchData = current,
            targetEpisodeData = targetEpisodeData,
            onSubtitle = { cleanSub ->
                updateState {
                    if (!isCurrentAttempt()) return@updateState this
                    val newSubs = (nextEpisodeSubtitles + cleanSub).distinctBy { it.url.trim().lowercase() }
                    if (!hasStartedPlaying.get()) {
                        copy(nextEpisodeSubtitles = newSubs)
                    } else {
                        val cur = launchData
                        val updatedLaunch = if (cur != null && cur.history.episodeId == targetEpisodeId) {
                            cur.copy(subtitles = (cur.subtitles + cleanSub).distinctBy { it.url.trim().lowercase() })
                        } else {
                            cur
                        }
                        copy(nextEpisodeSubtitles = newSubs, launchData = updatedLaunch)
                    }
                }
            },
            onLink = { link ->
                if (!isCurrentAttempt()) return@executeScrape
                synchronized(streamBatchLock) {
                    pendingStreamLinks.add(link)
                }
                scheduleStreamUpdateFlush()
            },
            onSeekabilityResolved = { _ ->
                if (!isCurrentAttempt()) return@executeScrape
                synchronized(streamBatchLock) {
                    pendingSeekabilityRefresh = true
                }
                scheduleStreamUpdateFlush()
            },
        )

        // Flush synchronous provider callbacks before choosing the first source. Late
        // callbacks (for example from Stremio addons) continue through the same batcher.
        flushPendingStreamUpdates(null)

        PerformanceDiagnostics.recordAsync(
            PerformanceDiagnosticStage.SOURCE_LOOKUP,
            scrapeDiagnosticSource,
            profileId = ProfileManager.activeProfileId.toString(),
            status = if (result.isSuccess) PerformanceDiagnosticStatus.SUCCESS else PerformanceDiagnosticStatus.FAILURE,
            durationMs = ((System.nanoTime() - scrapeStartedAtNanos) / 1_000_000L).coerceAtLeast(0L),
        )

        if (!isCurrentAttempt()) return
        if (result.isSuccess) {
            var bestLinkToProbe: ExtractorLink? = null
            updateState {
                if (!isCurrentAttempt()) return@updateState this
                val sortedLinks = sortLinks(nextEpisodeLinks, startPos)

                if (!hasStartedPlaying.get()) {
                    if (nextEpisodeLinks.isNotEmpty()) {
                        hasStartedPlaying.set(true)
                        val best = pickBestActiveLink(sortedLinks, emptySet(), startPos)
                        if (best != null) {
                            bestLinkToProbe = best
                            val launch = buildLaunchData(sortedLinks, nextEpisodeSubtitles)
                            LinkCache.set(cacheKey, sortedLinks, nextEpisodeSubtitles)
                            copy(
                                nextEpisodeLinks = sortedLinks,
                                launchData = launch,
                                targetEpisodeData = null,
                                nextEpisodeError = null,
                            )
                        } else {
                            copy(
                                phase = PlayerPhase.Exhausted(
                                    reason = "No playable sources found.",
                                    failedLinks = emptyMap(),
                                    diagnostics = "Provider '${provider.name}' returned candidate links, but none met playable criteria.",
                                ),
                                targetEpisodeData = null,
                                nextEpisodeError = null,
                            )
                        }
                    } else {
                        copy(
                            phase = PlayerPhase.Exhausted(
                                reason = "No streams discovered.",
                                failedLinks = emptyMap(),
                                diagnostics = "Provider '${provider.name}' returned 0 streams for this title/episode.",
                            ),
                            targetEpisodeData = null,
                            nextEpisodeError = null,
                        )
                    }
                } else {
                    return@updateState this
                }
            }

            val linkToProbe = bestLinkToProbe
            if (linkToProbe != null) {
                updatePhase(PlayerPhase.Probing(linkToProbe, false))
            }
        } else {
            val ex = result.exceptionOrNull()
            LinkCache.remove(cacheKey)

            val isJsonParseError = ex is com.fasterxml.jackson.core.JsonParseException ||
                ex?.message?.contains("Unrecognized token") == true ||
                ex?.cause is com.fasterxml.jackson.core.JsonParseException

            val showUrl = current.loadResponse?.url ?: current.history.showUrl
            if (allowSelfHealing && isJsonParseError && targetEpisodeId.startsWith("http")) {
                AppLogger.w("Plugin:${provider.name}", "Detected invalid episode data payload. Attempting one automatic recovery.")
                val healed = scraper.attemptSelfHealing(provider, targetEpisodeId, showUrl)
                if (!isCurrentAttempt()) return
                if (healed != null) {
                    val (freshDataUrl, freshResp) = healed
                    val newTargetEp = provider.newEpisode(freshDataUrl) {
                        this.name = freshResp.name
                        this.posterUrl = freshResp.posterUrl
                    }
                    val updatedLaunch = current.copy(
                        loadResponse = freshResp,
                        history = current.history.copy(episodeId = freshDataUrl),
                    )
                    scrapeAndPlay(provider, freshDataUrl, updatedLaunch, newTargetEp, allowSelfHealing = false)
                    return
                }
            }

            var bestFallbackToProbe: ExtractorLink? = null
            updateState {
                if (!isCurrentAttempt()) return@updateState this
                if (hasStartedPlaying.get()) {
                    return@updateState this
                } else if (nextEpisodeLinks.isNotEmpty()) {
                    hasStartedPlaying.set(true)
                    val sortedLinks = sortLinks(nextEpisodeLinks, startPos)
                    val best = pickBestActiveLink(sortedLinks, emptySet(), startPos)
                    if (best != null) {
                        bestFallbackToProbe = best
                        val launch = buildLaunchData(sortedLinks, nextEpisodeSubtitles)
                        LinkCache.set(cacheKey, sortedLinks, nextEpisodeSubtitles)
                        copy(
                            nextEpisodeLinks = sortedLinks,
                            launchData = launch,
                            targetEpisodeData = null,
                            nextEpisodeError = null,
                        )
                    } else {
                        copy(
                            phase = PlayerPhase.Exhausted(
                                reason = "No playable sources found.",
                                failedLinks = emptyMap(),
                                diagnostics = "Provider '${provider.name}' returned candidate links, but none met playable criteria.",
                            ),
                            targetEpisodeData = null,
                            nextEpisodeError = null,
                        )
                    }
                } else {
                    AppLogger.e("Plugin:${provider.name}", "Failed to load links: ${ex?.message}", ex)
                    copy(
                        phase = PlayerPhase.Exhausted(
                            reason = "Failed to load links: ${ex?.message ?: "Unknown error"}",
                            failedLinks = emptyMap(),
                            diagnostics = buildString {
                                appendLine("=== Scrape Exception ===")
                                appendLine("Provider: ${provider.name}")
                                appendLine("Message: ${ex?.message ?: "Unknown error"}")
                                if (ex != null) appendLine("Type: ${ex.javaClass.simpleName}")
                                appendLine("Timestamp: ${java.time.Instant.now()}")
                            },
                        ),
                        targetEpisodeData = null,
                        nextEpisodeError = null,
                    )
                }
            }

            val fallbackToProbe = bestFallbackToProbe
            if (fallbackToProbe != null) {
                updatePhase(PlayerPhase.Probing(fallbackToProbe, false))
            }
        }
    }
}
