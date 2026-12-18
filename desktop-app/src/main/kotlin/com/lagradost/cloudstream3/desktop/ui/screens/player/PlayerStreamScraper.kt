package com.lagradost.cloudstream3.desktop.ui.screens.player

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.desktop.player.QualityDataHelper
import com.lagradost.cloudstream3.desktop.player.ytdl.DesktopYtDlpBinary
import com.lagradost.cloudstream3.desktop.profile.ProfileManager
import com.lagradost.cloudstream3.desktop.stremio.StremioAddonManager
import com.lagradost.cloudstream3.desktop.ui.VideoLaunchData
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.common.logging.AppLogger
import com.lagradost.runtime.executor.SafePluginInvoker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class PlayerStreamScraper(
    private val scope: CoroutineScope,
    private val isEpisodeStillNext: (String) -> Boolean = { true },
    /** Optional timeout override kept as a seam for controlled pre-scrape callers. */
    private val preScrapeTimeoutMs: Long? = null,
) {
    private val preScrapeLock = Any()
    private var preScrapeGeneration = 0L
    private var activePreScrapeKey: LinkCache.Key? = null

    @Volatile
    private var preScrapeJob: Job? = null

    val isPreScrapeActive: Boolean
        get() = synchronized(preScrapeLock) { preScrapeJob?.isActive == true }

    fun cancelPreScrape() {
        synchronized(preScrapeLock) {
            preScrapeGeneration++
            preScrapeJob?.cancel()
            preScrapeJob = null
            activePreScrapeKey = null
        }
    }

    fun preScrapeNextEpisode(
        nextEp: Episode,
        currentLaunchData: VideoLaunchData?,
    ) {
        val nextEpId = nextEp.data
        if (nextEpId.isBlank()) return
        val currentData = currentLaunchData ?: run {
            cancelPreScrape()
            return
        }
        val apiName = currentData.history.apiName.takeIf { it.isNotBlank() } ?: currentData.loadResponse?.apiName
        val provider = apiName?.let { APIHolder.getApiFromNameNull(it) } ?: run {
            cancelPreScrape()
            return
        }

        val profileId = ProfileManager.activeProfileId
        preScrapeNextEpisode(nextEp, provider, profileId, currentData.history.showUrl) {
            ProfileManager.activeProfileId == profileId && apiName?.let { APIHolder.getApiFromNameNull(it) } === provider
        }
    }

    /** Test seam for fixture providers; production resolves the provider from the current launch data. */
    internal fun preScrapeNextEpisode(
        nextEp: Episode,
        provider: MainAPI,
        profileId: Int = 0,
        showUrl: String = "",
        isScopeCurrent: () -> Boolean = { true },
    ) {
        val nextEpId = nextEp.data
        if (nextEpId.isBlank()) return
        val key = LinkCache.Key(provider, profileId, showUrl, nextEpId)
        cancelSupersededPreScrape(key)
        if (LinkCache.get(key) != null) return

        synchronized(preScrapeLock) {
            if (preScrapeJob?.isActive == true) {
                if (activePreScrapeKey == key) return
                preScrapeJob?.cancel()
            }

            val generation = ++preScrapeGeneration
            activePreScrapeKey = key
            preScrapeJob = scope.launch(Dispatchers.IO) {
                runPreScrape(provider, nextEp, key, generation, isScopeCurrent)
            }
        }
    }

    private fun cancelSupersededPreScrape(requestedKey: LinkCache.Key) {
        synchronized(preScrapeLock) {
            if (
                preScrapeJob?.isActive == true &&
                (activePreScrapeKey != requestedKey || LinkCache.get(requestedKey) != null)
            ) {
                preScrapeGeneration++
                preScrapeJob?.cancel()
                preScrapeJob = null
                activePreScrapeKey = null
            }
        }
    }

    private suspend fun runPreScrape(
        provider: MainAPI,
        nextEp: Episode,
        key: LinkCache.Key,
        generation: Long,
        isScopeCurrent: () -> Boolean,
    ) {
        val episodeId = nextEp.data
        val callbackLock = Any()
        val collectedLinks = mutableListOf<ExtractorLink>()
        val collectedSubs = mutableListOf<SubtitleFile>()
        var callbacksOpen = true

        fun isCurrentAttempt(): Boolean = synchronized(preScrapeLock) {
            preScrapeGeneration == generation && activePreScrapeKey == key && isScopeCurrent()
        }

        val subtitleCallback = SafePluginInvoker.wrapCallback<SubtitleFile>("PreScrapeSubtitleCallback:${provider.name}") { sub ->
            synchronized(callbackLock) {
                if (callbacksOpen && isCurrentAttempt()) collectedSubs.add(sub)
            }
        }
        val linkCallback = SafePluginInvoker.wrapCallback<ExtractorLink>("PreScrapeLinkCallback:${provider.name}") { link ->
            synchronized(callbackLock) {
                if (callbacksOpen && isCurrentAttempt()) collectedLinks.add(link)
            }
        }

        try {
            AppLogger.i("PlayerStreamScraper", "Starting background pre-scrape for next episode")
            val result = SafePluginInvoker.invoke(
                tag = "PlayerStreamScraper:${provider.name}:PreScrape",
                providerName = provider.name,
                timeoutMs = preScrapeTimeoutMs ?: SafePluginInvoker.resolveScrapeTimeoutMs(provider.loadLinksTimeoutMs),
                penalizeOnTimeout = false,
            ) {
                provider.loadLinks(
                    data = episodeId,
                    isCasting = false,
                    subtitleCallback = subtitleCallback,
                    callback = linkCallback,
                )
            }

            val (links, subtitles) = synchronized(callbackLock) {
                callbacksOpen = false
                collectedLinks.toList() to collectedSubs.toList()
            }

            if (result.isFailure || result.getOrNull() != true) {
                AppLogger.w("PlayerStreamScraper", "Background pre-scrape failed (${result.exceptionOrNull()?.javaClass?.simpleName ?: "unresolved"})")
                return
            }
            if (links.isEmpty()) return

            val sortedLinks = QualityDataHelper.sortLinks(links)
            val cached = synchronized(preScrapeLock) {
                if (
                    preScrapeGeneration != generation ||
                    activePreScrapeKey != key ||
                    !isScopeCurrent() || !isEpisodeStillNext(episodeId) ||
                    LinkCache.get(key) != null
                ) {
                    false
                } else {
                    LinkCache.set(key, sortedLinks, subtitles)
                    true
                }
            }

            if (cached) {
                AppLogger.i("PlayerStreamScraper", "Background pre-scrape complete: cached ${sortedLinks.size} streams")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.w("PlayerStreamScraper", "Background pre-scrape error: ${e.message}")
        } finally {
            synchronized(callbackLock) { callbacksOpen = false }
            synchronized(preScrapeLock) {
                if (preScrapeGeneration == generation && activePreScrapeKey == key) {
                    preScrapeJob = null
                    activePreScrapeKey = null
                }
            }
        }
    }

    suspend fun executeScrape(
        provider: MainAPI,
        targetEpisodeId: String,
        autoPlay: Boolean,
        currentLaunchData: VideoLaunchData,
        targetEpisodeData: Episode?,
        onSubtitle: (SubtitleFile) -> Unit,
        onLink: (ExtractorLink) -> Unit,
        onSeekabilityResolved: (ExtractorLink) -> Unit,
    ): Result<Unit> = coroutineScope {
        val callbacksOpen = AtomicBoolean(true)
        val probeCount = AtomicInteger(0)
        val attemptJob = coroutineContext[Job]
        fun acceptsCallbacks() = callbacksOpen.get() && attemptJob?.isActive == true
        try {
            val sharedSubtitleCallback = SafePluginInvoker.wrapCallback("SubtitleCallback") { sub: SubtitleFile ->
                if (!acceptsCallbacks()) return@wrapCallback
                val cleanUrl = sub.url.trim()
                if (cleanUrl.isNotBlank()) {
                    val cleanSub = sub.copy(url = cleanUrl, lang = sub.lang.trim())
                    AppLogger.i("Plugin:${provider.name}", "Extracted subtitle: [${cleanSub.lang}]")
                    onSubtitle(cleanSub)
                }
            }

            val sharedLinkCallback = SafePluginInvoker.wrapCallback("LinkCallback") { link: ExtractorLink ->
                if (!acceptsCallbacks()) return@wrapCallback
                AppLogger.i("Plugin:${provider.name}", "Extracted link: ${link.name} (quality=${link.quality})")

                // Probe range seekability for non-HLS/DASH streams in background
                if (!link.isM3u8 && !link.isDash && link.type != ExtractorLinkType.M3U8 && link.type != ExtractorLinkType.DASH) {
                    if (probeCount.getAndIncrement() < 32) {
                        scope.launch(Dispatchers.IO) {
                            if (!acceptsCallbacks()) return@launch
                            val seekability = QualityDataHelper.probeRangeSeekability(link)
                            if (acceptsCallbacks() && seekability != QualityDataHelper.Seekability.UNKNOWN) {
                                onSeekabilityResolved(link)
                            }
                        }
                    }
                }

                onLink(link)
            }

            // Resolve the selected item only, never reuse a previous episode's opaque identity.
            val loadResp = currentLaunchData.loadResponse
            val payloadIdentity = com.lagradost.cloudstream3.desktop.stremio.StremioPlaybackIdentity.fromPayload(targetEpisodeId)
            val resolvedImdbId = loadResp?.syncData?.get("imdb")?.takeIf { it.matches(Regex("tt[0-9]+")) }
                ?: loadResp?.url?.takeIf { it.matches(Regex("tt[0-9]+")) }
                ?: com.lagradost.cloudstream3.desktop.metadata.MetadataPipeline.getCachedImdbId(loadResp)
            val epNumber = if (targetEpisodeData != null) targetEpisodeData.episode else currentLaunchData.history.episode
            val seasonNumber = if (targetEpisodeData != null) targetEpisodeData.season else currentLaunchData.history.season
            val movieOrigin = loadResp is MovieLoadResponse || loadResp?.type == com.lagradost.cloudstream3.TvType.Movie ||
                loadResp?.type == com.lagradost.cloudstream3.TvType.AnimeMovie
            val request = if (payloadIdentity != null) {
                // An explicit episode coordinate must agree with any known selected coordinates.
                payloadIdentity.takeIf {
                    (resolvedImdbId == null || resolvedImdbId == it.imdbId) &&
                        (seasonNumber == null || it.season == seasonNumber) &&
                        (epNumber == null || it.episode == epNumber) &&
                        (loadResp == null || it.season != null || movieOrigin)
                }
            } else {
                if (seasonNumber == null && epNumber == null && !movieOrigin) {
                    null
                } else {
                    com.lagradost.cloudstream3.desktop.stremio.StremioPlaybackIdentity.fromCoordinates(resolvedImdbId, seasonNumber, epNumber)
                }
            }
            val addonJob = launch(Dispatchers.IO) {
                if (request != null) {
                    StremioAddonManager.streamByExactIdentity(request, sharedLinkCallback)
                }
            }

            // Route YouTube streams directly to yt-dlp resolver
            val isYoutubeTarget = DesktopYtDlpBinary.isYouTubeUrl(targetEpisodeId) ||
                (provider.name.equals("YouTube", ignoreCase = true) && targetEpisodeId.isNotBlank())
            if (isYoutubeTarget) {
                val ytUrl = if (targetEpisodeId.startsWith("http")) targetEpisodeId else "https://www.youtube.com/watch?v=$targetEpisodeId"
                AppLogger.i("PlayerStreamScraper", "Routing YouTube episode to yt-dlp resolver")
                val isLiveStream = currentLaunchData.loadResponse?.type == com.lagradost.cloudstream3.TvType.Live ||
                    currentLaunchData.loadResponse?.tags?.contains("Live") == true ||
                    targetEpisodeData?.name?.contains("Live", ignoreCase = true) == true
                val ytQualities = if (isLiveStream) {
                    listOf(
                        Pair(0, "Live (Auto)"),
                        Pair(com.lagradost.cloudstream3.utils.Qualities.P1080.value, "Live 1080p"),
                        Pair(com.lagradost.cloudstream3.utils.Qualities.P720.value, "Live 720p"),
                        Pair(com.lagradost.cloudstream3.utils.Qualities.P480.value, "Live 480p"),
                    )
                } else {
                    listOf(
                        Pair(0, "Auto"),
                        Pair(com.lagradost.cloudstream3.utils.Qualities.P1080.value, "1080p"),
                        Pair(com.lagradost.cloudstream3.utils.Qualities.P720.value, "720p"),
                        Pair(com.lagradost.cloudstream3.utils.Qualities.P480.value, "480p"),
                        Pair(com.lagradost.cloudstream3.utils.Qualities.P360.value, "360p"),
                    )
                }
                ytQualities.forEach { (qVal, label) ->
                    val qFrag = if (qVal > 0) "#q=$qVal" else "#q=auto"
                    sharedLinkCallback(
                        newExtractorLink(
                            source = provider.name,
                            name = "${provider.name} ($label)",
                            url = "$ytUrl$qFrag",
                        ) {
                            this.extractorData = "yt-dlp"
                            this.quality = qVal
                        },
                    )
                }
                addonJob.cancel()
                return@coroutineScope Result.success(Unit)
            }

            val result = SafePluginInvoker.invoke(
                tag = "PlayerStreamScraper:${provider.name}",
                providerName = provider.name,
                timeoutMs = SafePluginInvoker.resolveScrapeTimeoutMs(provider.loadLinksTimeoutMs),
                penalizeOnTimeout = false,
            ) {
                AppLogger.i("Plugin:${provider.name}", "Scraping streams (autoPlay=$autoPlay)")
                provider.loadLinks(
                    data = targetEpisodeId,
                    isCasting = false,
                    subtitleCallback = sharedSubtitleCallback,
                    callback = sharedLinkCallback,
                )
            }
            addonJob.join()
            result.fold(
                onSuccess = { accepted -> if (accepted) Result.success(Unit) else Result.failure(IllegalStateException("Provider did not resolve playback")) },
                onFailure = { Result.failure(it) },
            )
        } finally {
            callbacksOpen.set(false)
        }
    }

    suspend fun attemptSelfHealing(
        provider: MainAPI,
        targetEpisodeId: String,
        showUrl: String,
    ): Pair<String, MovieLoadResponse>? {
        // Resolving a replacement playback payload must not delete the user's watch history.
        return try {
            val freshResp = SafePluginInvoker.invokeOrNull(
                tag = "SelfHealing:${provider.name}",
                timeoutMs = SafePluginInvoker.TIMEOUT_LOAD_MS,
            ) {
                provider.load(showUrl)
            }
            if (freshResp is MovieLoadResponse && freshResp.dataUrl.isNotBlank() && freshResp.dataUrl != targetEpisodeId) {
                AppLogger.i("Plugin:${provider.name}", "Self-healing resolved valid movie data payload. Retrying scraping...")
                freshResp.dataUrl to freshResp
            } else {
                null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (healEx: Exception) {
            AppLogger.e("Plugin:${provider.name}", "Self-healing re-fetch failed: ${healEx.message}")
            null
        }
    }
}
