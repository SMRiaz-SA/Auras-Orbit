package com.lagradost.cloudstream3.desktop.ui.screens.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.window.WindowPlacement
import com.lagradost.cloudstream3.desktop.player.ComposeNativeWebPlayer
import com.lagradost.cloudstream3.desktop.player.webview.WebView2RuntimeDetector
import com.lagradost.cloudstream3.desktop.profile.ProfileManager
import com.lagradost.cloudstream3.desktop.ui.LocalFullscreenController
import com.lagradost.cloudstream3.desktop.ui.LocalWindowState
import com.lagradost.cloudstream3.desktop.ui.VideoLaunchData
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiEvent
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.common.performance.PerformanceDiagnosticStage
import com.lagradost.common.performance.PerformanceDiagnosticStatus
import com.lagradost.common.performance.PerformanceDiagnostics
import com.lagradost.common.performance.normalizePerformanceSourceLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EmbeddedVideoPlayer(
    launchData: VideoLaunchData,
    viewModel: EmbeddedPlayerViewModel,
    isExiting: Boolean = false,
    onClose: () -> Unit,
    onError: (String) -> Unit = {},
) {
    val coroutineScope = rememberCoroutineScope()
    val nativeSurface = remember(viewModel) { com.lagradost.cloudstream3.desktop.player.webview.NativeSurfaceSession() }
    val uriHandler = LocalUriHandler.current
    var webView2RuntimeAvailable by remember { mutableStateOf<Boolean?>(null) }
    var downloadLinkFailed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        webView2RuntimeAvailable = withContext(Dispatchers.IO) {
            WebView2RuntimeDetector.isInstalled()
        }
    }

    DisposableEffect(viewModel) {
        onDispose {
            viewModel.dispose()
        }
    }

    if (webView2RuntimeAvailable != true) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (webView2RuntimeAvailable == null) {
                CircularProgressIndicator()
            } else {
                WebView2RuntimeRequired(
                    onOpenDownload = {
                        downloadLinkFailed = runCatching {
                            uriHandler.openUri(WebView2RuntimeDetector.DOWNLOAD_URL)
                        }.isFailure
                    },
                    onRetry = {
                        coroutineScope.launch {
                            webView2RuntimeAvailable = withContext(Dispatchers.IO) {
                                WebView2RuntimeDetector.isInstalled()
                            }
                        }
                    },
                    onClose = onClose,
                    downloadLinkFailed = downloadLinkFailed,
                )
            }
        }
        return
    }

    LaunchedEffect(launchData) {
        viewModel.onEvent(PlayerUiEvent.OnInit(launchData))
    }

    LaunchedEffect(viewModel) {
        viewModel.effectFlow.collect { effect ->
            when (effect) {
                is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiEffect.ShowToast -> {
                    nativeSurface.postMessage(
                        "{\"type\":\"show_toast\",\"message\":\"${effect.message.replace("\"", "\\\"")}\"}",
                    )
                }
                is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiEffect.ClosePlayer -> {
                    onClose()
                }
                is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiEffect.ShowError -> {
                    onError(effect.message)
                }
            }
        }
    }

    val uiState by viewModel.uiState.collectAsState()
    val currentLaunchData = uiState.launchData
    val phase = uiState.phase
    val isLoadingNextEpisode = phase is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Scraping
    val nextEpisodeError = uiState.nextEpisodeError
    val nextEpisodeLinks = uiState.nextEpisodeLinks
    val targetEpisodeData = uiState.targetEpisodeData

    if (currentLaunchData == null) return

    val actualLaunchData = currentLaunchData
    val lastSavedHistorySecond = remember(actualLaunchData.history.parentId, actualLaunchData.history.episodeId) {
        java.util.concurrent.atomic.AtomicLong(actualLaunchData.history.position)
    }

    var isLoading by remember(actualLaunchData.history.episodeId) { mutableStateOf(true) }
    var showSources by remember { mutableStateOf(false) }
    var isFinished by remember { mutableStateOf(false) }

    val windowState = LocalWindowState.current
    val fullscreenController = LocalFullscreenController.current
    val isFullscreen = fullscreenController?.isFullscreen ?: false
    val initialPlacement = remember { windowState?.placement ?: WindowPlacement.Floating }

    val playerState = viewModel.playerState
    val diagnosticActiveLink = uiState.activeLink
    val diagnosticLinkStartedAtNanos = remember(diagnosticActiveLink?.url) { System.nanoTime() }
    var diagnosticFirstFrame by remember(diagnosticActiveLink?.url) { mutableStateOf(false) }
    var diagnosticBufferStartedAtNanos by remember(diagnosticActiveLink?.url) { mutableStateOf<Long?>(null) }
    val diagnosticIsBuffering by playerState.isBuffering.collectAsState(false)

    LaunchedEffect(diagnosticActiveLink?.url, diagnosticIsBuffering) {
        if (diagnosticActiveLink == null) return@LaunchedEffect
        if (diagnosticIsBuffering) {
            if (diagnosticBufferStartedAtNanos == null) diagnosticBufferStartedAtNanos = System.nanoTime()
        } else {
            val bufferingStarted = diagnosticBufferStartedAtNanos ?: return@LaunchedEffect
            val bufferingDuration = ((System.nanoTime() - bufferingStarted) / 1_000_000L).coerceAtLeast(0L)
            val sourceLabel = normalizePerformanceSourceLabel(diagnosticActiveLink.source) ?: "unknown"
            val status = PerformanceDiagnosticStatus.SUCCESS
            PerformanceDiagnostics.recordAsync(
                PerformanceDiagnosticStage.BUFFERING,
                sourceLabel,
                profileId = ProfileManager.activeProfileId.toString(),
                status = status,
                durationMs = bufferingDuration,
            )
            if (diagnosticFirstFrame) {
                PerformanceDiagnostics.recordAsync(
                    PerformanceDiagnosticStage.RECOVERY,
                    sourceLabel,
                    profileId = ProfileManager.activeProfileId.toString(),
                    status = status,
                    durationMs = bufferingDuration,
                )
            }
            diagnosticBufferStartedAtNanos = null
        }
    }

    LaunchedEffect(actualLaunchData.history.episodeId) {
        // isLoading is already reset to true by remember(episodeId) above
        playerState.reset()
        com.lagradost.player.impl.proxy.LocalStreamProxyState.loadingStatus.value = null

        // Pre-fetch skip intervals in parallel with stream scraping for 0ms startup delay
        val currentEp = uiState.episodes.find { it.data == actualLaunchData.history.episodeId }
        val epNum = actualLaunchData.history.episode ?: currentEp?.episode ?: 1
        val seasonNum = actualLaunchData.history.season ?: currentEp?.season ?: 1
        val showTitle = actualLaunchData.history.showName.ifBlank { actualLaunchData.loadResponse?.name ?: actualLaunchData.title.orEmpty() }
        val isOffline = actualLaunchData.history.apiName in listOf("Offline", "Local")
        if (showTitle.isNotBlank() && !isOffline) {
            playerState.loadSkipIntervals(
                title = showTitle,
                episode = epNum,
                season = seasonNum,
                durationSeconds = 0.0,
            )
        }
    }

    LaunchedEffect(nextEpisodeError) {
        // Release local loading lock without crashing to modal error
        if (nextEpisodeError != null) {
            isLoading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        BoxWithConstraints(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val playerMaxWidth = maxWidth
            val playerMaxHeight = maxHeight

            if (!isFinished) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                    // activeLink is owned entirely by the ViewModel — no local picking logic here.
                    val activeLink = uiState.activeLink
                    val safeLink = if (isExiting || isLoadingNextEpisode) null else activeLink

                    val currentDisplayLinks = uiState.nextEpisodeLinks.ifEmpty { actualLaunchData.links }
                    val displayLinkIndex = if (activeLink != null) {
                        currentDisplayLinks.indexOfFirst { it.url == activeLink.url }.coerceAtLeast(0)
                    } else {
                        -1
                    }
                    val uiFailedLinks = currentDisplayLinks
                        .mapIndexedNotNull { index, link -> uiState.failedLinks[link.url]?.let { index to it } }
                        .toMap()

                    val displayTitle = if (targetEpisodeData != null) {
                        buildString {
                            append(actualLaunchData.history.showName)
                            val s = targetEpisodeData.season
                            val e = targetEpisodeData.episode
                            if (s != null && e != null) {
                                append(" - S${s}E$e")
                            } else if (e != null) {
                                append(" - E$e")
                            }
                            val name = targetEpisodeData.name
                            if (!name.isNullOrBlank() && name != "Episode $e") {
                                append(" - $name")
                            }
                        }
                    } else {
                        actualLaunchData.title
                    }

                    val displayEpisodeId = targetEpisodeData?.data ?: actualLaunchData.history.episodeId
                    val displayEpisodeNumber = targetEpisodeData?.episode ?: actualLaunchData.history.episode
                    val displaySeasonNumber = targetEpisodeData?.season ?: actualLaunchData.history.season
                    val episodes = uiState.episodes
                    val provider = actualLaunchData.loadResponse?.apiName?.let { com.lagradost.cloudstream3.APIHolder.getApiFromNameNull(it) }
                        ?: actualLaunchData.history.apiName.let { com.lagradost.cloudstream3.APIHolder.getApiFromNameNull(it) }

                    val rawSeriesPoster = actualLaunchData.loadResponse?.posterUrl?.takeIf { it.isNotBlank() }
                        ?: actualLaunchData.history.posterUrl?.takeIf { it.isNotBlank() }
                        ?: actualLaunchData.loadResponse?.backgroundPosterUrl?.takeIf { it.isNotBlank() }
                    val resolvedSeriesPosterUrl = rawSeriesPoster?.let { raw ->
                        (provider?.fixUrlNull(raw) ?: raw).let { if (it.startsWith("//")) "https:$it" else it }
                    }

                    val rawBackdrop = actualLaunchData.enrichedBackdropUrl?.takeIf { it.isNotBlank() }
                        ?: actualLaunchData.loadResponse?.backgroundPosterUrl?.takeIf { it.isNotBlank() }
                        ?: actualLaunchData.loadResponse?.posterUrl?.takeIf { it.isNotBlank() }
                        ?: actualLaunchData.history.posterUrl?.takeIf { it.isNotBlank() }
                    val resolvedBackdropUrl = rawBackdrop?.let { raw ->
                        (provider?.fixUrlNull(raw) ?: raw).let { if (it.startsWith("//")) "https:$it" else it }
                    }

                    val rawLogo = actualLaunchData.enrichedLogoUrl?.takeIf { it.isNotBlank() }
                        ?: actualLaunchData.loadResponse?.logoUrl?.takeIf { it.isNotBlank() }
                    val resolvedLogoUrl = rawLogo?.let { raw ->
                        (provider?.fixUrlNull(raw) ?: raw).let { if (it.startsWith("//")) "https:$it" else it }
                    }

                    val plot = targetEpisodeData?.description ?: actualLaunchData.loadResponse?.plot
                    val year = uiState.launchData?.loadResponse?.year
                    val tags = actualLaunchData.loadResponse?.tags
                    val contentRating = actualLaunchData.loadResponse?.contentRating
                    val rating = targetEpisodeData?.score?.toFloat(10)?.toDouble()
                        ?: actualLaunchData.loadResponse?.score?.toFloat(10)?.toDouble()
                    // Always use the start position from launchData — it is the canonical
                    // source of truth set by the ViewModel. Falling back to playerState.positionMs
                    val computedStartPos = actualLaunchData.startPositionMs
                    val displayLoadingStatus = if (phase is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Probing && !phase.isInitial) {
                        if (phase.isRetry) "Reconnecting..." else "Trying next source..."
                    } else {
                        null
                    }

                    ComposeNativeWebPlayer(
                        nativeSurface = nativeSurface,
                        link = safeLink,
                        title = displayTitle,
                        seriesPosterUrl = resolvedSeriesPosterUrl,
                        plot = plot,
                        year = year,
                        tags = tags,
                        contentRating = contentRating,
                        rating = rating,
                        actors = actualLaunchData.enrichedActors ?: actualLaunchData.loadResponse?.actors ?: emptyList(),
                        isLive = actualLaunchData.loadResponse?.type == com.lagradost.cloudstream3.TvType.Live || safeLink?.name?.contains("Live", ignoreCase = true) == true || safeLink?.url?.contains("live", ignoreCase = true) == true,
                        subtitles = actualLaunchData.subtitles,
                        isExiting = isExiting,
                        startPositionMs = computedStartPos,
                        shouldPauseForResume = false,
                        links = currentDisplayLinks,
                        currentLinkIndex = displayLinkIndex,
                        playbackGeneration = uiState.playbackGeneration,
                        episodes = episodes,
                        currentEpisodeId = displayEpisodeId,
                        currentEpisodeNumber = displayEpisodeNumber,
                        currentSeasonNumber = displaySeasonNumber,
                        isLoading = isLoading || isLoadingNextEpisode,
                        loadingStatusText = displayLoadingStatus,
                        isProbing = !isExiting && (phase is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Scraping || phase is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Probing),
                        isPlaybackReady = phase is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Playing,
                        isScraping = !isExiting && (phase is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Scraping),
                        failedLinks = uiFailedLinks,
                        backdropUrl = resolvedBackdropUrl,
                        logoUrl = resolvedLogoUrl,
                        isExhausted = phase is com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Exhausted,
                        exhaustionReason = (phase as? com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Exhausted)?.reason,
                        exhaustionDiagnostics = (phase as? com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase.Exhausted)?.diagnostics,
                        onRetryPlayback = {
                            viewModel.onEvent(PlayerUiEvent.OnRetryPlayback)
                        },
                        onLinkChange = { targetUrl ->
                            com.lagradost.common.logging.AppLogger.i("EmbeddedVideoPlayer: onLinkChange -> $targetUrl")
                            playerState.pause()
                            isLoading = true
                            viewModel.onEvent(PlayerUiEvent.OnLinkChange(targetUrl))
                        },
                        onEpisodeChange = { epId ->
                            com.lagradost.common.logging.AppLogger.i("EmbeddedVideoPlayer: onEpisodeChange triggered -> new episodeId: $epId")
                            playerState.pause()
                            playerState.reset()
                            isLoading = true
                            val targetEp = episodes.find { it.data == epId }
                            if (targetEp != null) {
                                viewModel.onEvent(PlayerUiEvent.OnLoadEpisode(targetEp))
                            }
                        },
                        onNextEpisode = {
                            playerState.pause()
                            playerState.reset()
                            isLoading = true
                            viewModel.onEvent(PlayerUiEvent.OnLoadNextEpisode)
                        },
                        onReplayEpisode = {
                            com.lagradost.common.logging.AppLogger.i("EmbeddedVideoPlayer: onReplayEpisode triggered")
                            playerState.pause()
                            playerState.reset()
                            isLoading = true
                            val currentEp = episodes.find { it.data == actualLaunchData.history.episodeId }
                            if (currentEp != null) {
                                viewModel.onEvent(PlayerUiEvent.OnLoadEpisode(currentEp))
                            } else {
                                viewModel.onEvent(PlayerUiEvent.OnInit(actualLaunchData.copy(startPositionMs = 0L)))
                            }
                        },
                        onPlaybackReady = {
                            com.lagradost.common.logging.AppLogger.i("EmbeddedVideoPlayer: onPlaybackReady for link index $displayLinkIndex")
                            if (!diagnosticFirstFrame && safeLink != null) {
                                diagnosticFirstFrame = true
                                val sourceLabel = normalizePerformanceSourceLabel(safeLink.source) ?: "unknown"
                                val firstFrameDuration = ((System.nanoTime() - diagnosticLinkStartedAtNanos) / 1_000_000L).coerceAtLeast(0L)
                                PerformanceDiagnostics.recordAsync(
                                    PerformanceDiagnosticStage.FIRST_FRAME,
                                    sourceLabel,
                                    profileId = ProfileManager.activeProfileId.toString(),
                                    status = PerformanceDiagnosticStatus.SUCCESS,
                                    durationMs = firstFrameDuration,
                                )
                                PerformanceDiagnostics.recordAsync(
                                    PerformanceDiagnosticStage.SOURCE_SUCCESS,
                                    sourceLabel,
                                    profileId = ProfileManager.activeProfileId.toString(),
                                    status = PerformanceDiagnosticStatus.SUCCESS,
                                    durationMs = firstFrameDuration,
                                )
                            }
                            isLoading = false
                            viewModel.onEvent(PlayerUiEvent.OnPlaybackReady)
                            nativeSurface.postMessage("{\"type\":\"dismiss_probing\"}")

                            val currentEp = episodes.find { it.data == actualLaunchData.history.episodeId }
                            val epNum = currentEp?.episode ?: 1
                            val seasonNum = currentEp?.season ?: 1
                            val showTitle = actualLaunchData.history.showName.ifBlank { actualLaunchData.loadResponse?.name ?: actualLaunchData.title.orEmpty() }
                            val isOffline = actualLaunchData.history.apiName in listOf("Offline", "Local")
                            if (playerState.skipIntervals.value.isEmpty() && showTitle.isNotBlank() && !isOffline) {
                                playerState.loadSkipIntervals(
                                    title = showTitle,
                                    episode = epNum,
                                    season = seasonNum,
                                    durationSeconds = playerState.durationMs.value / 1000.0,
                                )
                            }
                        },
                        onPositionChange = { posMs, durMs ->
                            if (safeLink == null || isLoading || isLoadingNextEpisode) return@ComposeNativeWebPlayer
                            playerState.updateDurationFromPlayer(durMs)
                            // Use the canonical, seek-debounced position instead of the raw MPV
                            // sample, which can briefly report the pre-seek time.
                            val acceptedPosSec = playerState.positionMs.value / 1000L
                            val durSec = playerState.durationMs.value / 1000L
                            if (acceptedPosSec >= 0 && lastSavedHistorySecond.getAndSet(acceptedPosSec) != acceptedPosSec) {
                                val updatedHistory = actualLaunchData.history.copy(
                                    position = acceptedPosSec,
                                    duration = if (durSec > 0) durSec else actualLaunchData.history.duration,
                                    updateTime = System.currentTimeMillis(),
                                )
                                viewModel.onEvent(PlayerUiEvent.OnSavePosition(updatedHistory))
                            }
                        },
                        onCloseRequest = {
                            onClose()
                        },
                        onSkipScraping = {
                            viewModel.onEvent(PlayerUiEvent.OnCancelScraping)
                        },
                        onFinished = {
                            // Clear loading first so JS isAppLoading=false before showVideoEnded runs.
                            isLoading = false
                            val hasNext = uiState.hasNextEpisode
                            val autoPlay = uiState.autoPlayEnabled
                            nativeSurface.executeScript("window.showVideoEnded && window.showVideoEnded($hasNext, $autoPlay);")
                            viewModel.onEvent(PlayerUiEvent.OnPlaybackFinished)
                        },
                        onPlaybackError = { err ->
                            com.lagradost.common.logging.AppLogger.e("EmbeddedVideoPlayer: Playback error — $err")
                            val failedUrl = uiState.activeLink?.url
                            if (failedUrl != null) {
                                viewModel.onEvent(PlayerUiEvent.OnPlaybackError(failedUrl, reason = err))
                            }
                            isLoading = true
                        },
                        onFullscreenToggle = {
                            fullscreenController?.toggle?.invoke()
                        },
                        playerState = playerState,
                    )
                } // end outer Box
            } // end if (!error && !finished)

            if (isFinished) {
                com.lagradost.cloudstream3.desktop.ui.screens.player.components.VideoEndedOverlay(onClose = onClose)
            }
        } // end BoxWithConstraints
    } // end Column
} // end EmbeddedVideoPlayer
