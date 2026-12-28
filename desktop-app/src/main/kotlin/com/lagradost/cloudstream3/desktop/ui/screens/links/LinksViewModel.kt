package com.lagradost.cloudstream3.desktop.ui.screens.links

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.desktop.profile.ProfileManager
import com.lagradost.cloudstream3.desktop.ui.base.BaseMviViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.links.contract.LinksUiEffect
import com.lagradost.cloudstream3.desktop.ui.screens.links.contract.LinksUiEvent
import com.lagradost.cloudstream3.desktop.ui.screens.links.contract.LinksUiState
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.storage.DesktopDataStore
import com.lagradost.runtime.executor.SafePluginInvoker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LinksViewModel : BaseMviViewModel<LinksUiState, LinksUiEvent, LinksUiEffect>(
    initialState = LinksUiState(
        preferredPlayer = "mpv",
        autoPlayEnabled = true,
    ),
) {
    private var scrapeJob: Job? = null
    private val scrapeGeneration = AtomicLong()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val prefPlayer = DesktopDataStore.getKey<String>("preferred_player") ?: "mpv"
            val autoPlay = DesktopDataStore.getKey<Boolean>(com.lagradost.cloudstream3.desktop.player.PlayerConfig.PREF_AUTO_PLAY) ?: true
            val p2p = DesktopDataStore.getKey<Boolean>(DesktopDataStore.PREF_P2P_ENABLED) ?: false
            updateState { copy(preferredPlayer = prefPlayer, autoPlayEnabled = autoPlay, isP2pEnabled = p2p) }
        }
    }

    override fun handleEvent(event: LinksUiEvent) {
        when (event) {
            is LinksUiEvent.OnScrape -> scrapeLinks(event.provider, event.dataUrl)
            is LinksUiEvent.OnCancelScrape -> cancelScrape()
            is LinksUiEvent.OnStatusTextChanged -> updateState { copy(statusText = event.text) }
            is LinksUiEvent.OnSaveWatchPosition -> saveWatchPosition(event.history, event.positionMs, event.durationMs)
            is LinksUiEvent.OnPreferredPlayerChanged -> {
                updateState { copy(preferredPlayer = event.player) }
                viewModelScope.launch(Dispatchers.IO) {
                    DesktopDataStore.setKey("preferred_player", event.player)
                }
            }
            is LinksUiEvent.OnAddLinks -> {
                updateState {
                    val combined = (links + event.links).distinctBy { it.url }
                    val sorted = com.lagradost.cloudstream3.desktop.player.QualityDataHelper.sortLinks(combined)
                    copy(links = sorted, statusText = "Ready — ${sorted.size} stream${if (sorted.size == 1) "" else "s"} available.")
                }
            }
            is LinksUiEvent.OnPlayLink -> handlePlayLink(event)
            is LinksUiEvent.OnFilterQuality -> updateState { copy(selectedQuality = event.quality) }
            is LinksUiEvent.OnFilterFormat -> updateState { copy(selectedFormat = event.format) }
            is LinksUiEvent.OnPlayerLaunchFinished -> updateState {
                copy(
                    isLaunchingPlayer = false,
                    currentPlayingUrl = null,
                    playerLaunchError = event.error,
                )
            }
            is LinksUiEvent.OnP2pEnabledChanged -> {
                updateState { copy(isP2pEnabled = event.enabled) }
                viewModelScope.launch(Dispatchers.IO) {
                    DesktopDataStore.setKey(DesktopDataStore.PREF_P2P_ENABLED, event.enabled)
                }
            }
            is LinksUiEvent.OnSetEmbeddedError -> updateState { copy(embeddedError = event.error) }
            is LinksUiEvent.OnSetLinkToDownload -> updateState { copy(linkToDownload = event.link) }
            is LinksUiEvent.OnUpdateVlcSavedPosition -> updateState { copy(lastVlcSavedPositionSec = event.posSec) }
        }
    }

    private fun scrapeLinks(provider: MainAPI, dataUrl: String) {
        val generation = scrapeGeneration.incrementAndGet()
        val profileId = ProfileManager.activeProfileId
        val callbacksOpen = AtomicBoolean(true)
        fun current() = scrapeGeneration.get() == generation && ProfileManager.activeProfileId == profileId
        scrapeJob?.cancel()

        updateState {
            copy(
                provider = provider,
                links = emptyList(),
                subtitles = emptyList(),
                isScraping = true,
                statusText = "Finding streams for you...",
            )
        }

        scrapeJob = viewModelScope.launch {
            try {
                val linkCallback = SafePluginInvoker.wrapCallback("LinkCallback") { link: ExtractorLink ->
                    if (!current() || !callbacksOpen.get()) return@wrapCallback
                    AppLogger.i("Plugin:${provider.name}", "Extracted link: ${link.name} (quality=${link.quality}, source=${link.source})")
                    updateState {
                        if (!current() || !callbacksOpen.get()) return@updateState this
                        val newLinks = com.lagradost.cloudstream3.desktop.player.QualityDataHelper.sortLinks(links + link)
                        val text = "Found ${newLinks.size} stream${if (newLinks.size == 1) "" else "s"}..."
                        copy(links = newLinks, statusText = text)
                    }
                }

                val request = com.lagradost.cloudstream3.desktop.stremio.StremioPlaybackIdentity.fromPayload(dataUrl)
                val addonJob = launch(Dispatchers.IO) {
                    if (request != null) {
                        com.lagradost.cloudstream3.desktop.stremio.StremioAddonManager
                            .streamByExactIdentity(request, linkCallback)
                    }
                }

                val result = SafePluginInvoker.invoke(
                    tag = "LinksViewModel:${provider.name}",
                    providerName = provider.name,
                    timeoutMs = SafePluginInvoker.resolveScrapeTimeoutMs(provider.loadLinksTimeoutMs),
                    // Timeout on scraping is expected — links stream via callback and may already
                    // be in UI. A slow/dead extractor should not trip the circuit breaker.
                    penalizeOnTimeout = false,
                ) {
                    provider.loadLinks(
                        data = dataUrl,
                        isCasting = false,
                        subtitleCallback = SafePluginInvoker.wrapCallback("SubtitleCallback") { sub: SubtitleFile ->
                            if (!current() || !callbacksOpen.get()) return@wrapCallback
                            val cleanUrl = sub.url.trim()
                            if (cleanUrl.isNotBlank()) {
                                val cleanSub = sub.copy(url = cleanUrl, lang = sub.lang.trim())
                                AppLogger.i("Plugin:${provider.name}", "Extracted subtitle: [${cleanSub.lang}]")
                                updateState { if (current() && callbacksOpen.get()) copy(subtitles = (subtitles + cleanSub).distinctBy { it.url.trim() }) else this }
                            }
                        },
                        callback = linkCallback,
                    )
                }

                addonJob.join()
                callbacksOpen.set(false)
                if (!current()) return@launch
                if (result.isSuccess && result.getOrNull() == true) {
                    val finalLinks = uiState.value.links
                    val finalText = when {
                        finalLinks.isEmpty() -> "No streams found for this title."
                        else -> "Ready — ${finalLinks.size} stream${if (finalLinks.size == 1) "" else "s"} available."
                    }
                    AppLogger.i("Plugin:${provider.name}", "Scraping complete: ${finalLinks.size} streams, ${uiState.value.subtitles.size} subtitles")
                    updateState { if (current()) copy(isScraping = false, statusText = finalText) else this }
                } else {
                    val ex = result.exceptionOrNull()
                    if (ex is kotlinx.coroutines.CancellationException) {
                        val finalLinks = uiState.value.links
                        val text = "Search stopped (${finalLinks.size} found)."
                        AppLogger.i("Plugin:${provider.name}", "Scraping cancelled by user")
                        updateState { if (current()) copy(isScraping = false, statusText = text) else this }
                    } else {
                        val finalLinks = uiState.value.links
                        if (finalLinks.isNotEmpty()) {
                            // Timeout fired after links were already delivered via callback — not an error.
                            val text = "Ready — ${finalLinks.size} stream${if (finalLinks.size == 1) "" else "s"} available."
                            AppLogger.d("Plugin:${provider.name}", "Scrape timed out but ${finalLinks.size} links already found — suppressing error")
                            updateState { if (current()) copy(isScraping = false, statusText = text) else this }
                        } else {
                            AppLogger.e("Plugin:${provider.name}", "Error loading links: ${ex?.message}", ex)
                            val text = "Error: ${ex?.message ?: "Failed to load streams"}"
                            updateState { if (current()) copy(isScraping = false, statusText = text) else this }
                        }
                    }
                }
            } finally {
                callbacksOpen.set(false)
            }
        }
    }

    private fun cancelScrape() {
        scrapeGeneration.incrementAndGet()
        scrapeJob?.cancel()
        updateState { copy(isScraping = false, statusText = "Search stopped (${links.size} found).") }
    }

    private fun saveWatchPosition(history: com.lagradost.common.storage.WatchHistory, positionMs: Long, durationMs: Long) {
        val posSec = positionMs / 1000L
        val durSec = durationMs / 1000L
        if (posSec > 0 && durSec > 0) {
            val updated = history.copy(
                position = posSec,
                duration = durSec,
                updateTime = System.currentTimeMillis(),
            )
            viewModelScope.launch(Dispatchers.IO) {
                DesktopDataStore.setLastWatched(updated)
            }
        }
    }

    override fun dispose() {
        scrapeGeneration.incrementAndGet()
        scrapeJob?.cancel()
        super.dispose()
    }

    private fun handlePlayLink(event: LinksUiEvent.OnPlayLink) {
        val state = uiState.value
        if (state.isLaunchingPlayer) return

        val link = event.link
        val displayTitle = event.displayTitle
        val history = event.history
        val loadResponse = event.loadResponse

        val validation = com.lagradost.player.impl.PlayerLinkHandler.validate(
            link,
            displayTitle,
            createProxySession = false,
        )
        if (validation.isFailure) {
            updateState { copy(statusText = validation.exceptionOrNull()?.message ?: "Invalid stream") }
            return
        }

        updateState {
            copy(
                isLaunchingPlayer = true,
                currentPlayingUrl = link.url,
                playerLaunchError = null,
            )
        }

        val effectivePlayer = if (state.preferredPlayer == "vlc" && com.lagradost.player.impl.PlayerLinkHandler.shouldPreferMpv(link)) {
            "mpv"
        } else {
            state.preferredPlayer
        }

        updateState { copy(statusText = "Launching ${effectivePlayer.uppercase()}...") }

        val isLive = loadResponse?.type == com.lagradost.cloudstream3.TvType.Live
        val startSec = if (isLive) 0L else com.lagradost.player.impl.PlayerLinkHandler.resumeStartSeconds(history.position, history.duration)
        val startMs = startSec * 1000L

        if (effectivePlayer == "vlc") {
            val srtSubtitles = state.subtitles.filter { it.url.endsWith(".srt", ignoreCase = true) }.map { it.url }
            sendEffect(LinksUiEffect.LaunchVlc(link, displayTitle, srtSubtitles, startMs))
        } else {
            val initialIndex = state.links.indexOfFirst { it.url == link.url }.coerceAtLeast(0)
            val launchData = com.lagradost.cloudstream3.desktop.ui.VideoLaunchData(
                provider = state.provider,
                links = state.links,
                initialIndex = initialIndex,
                title = displayTitle,
                subtitles = state.subtitles,
                startPositionMs = startMs,
                history = history,
                loadResponse = loadResponse,
                enrichedActors = event.enrichedActors,
                enrichedLogoUrl = event.enrichedLogoUrl,
                enrichedBackdropUrl = event.enrichedBackdropUrl,
            )
            sendEffect(LinksUiEffect.LaunchEmbeddedPlayer(launchData))
            updateState { copy(statusText = "Playing in embedded player: ${link.name}") }
        }
    }
}
