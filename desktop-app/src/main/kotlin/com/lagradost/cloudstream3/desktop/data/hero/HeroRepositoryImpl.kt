package com.lagradost.cloudstream3.desktop.data.hero

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.desktop.domain.hero.repository.HeroRepository
import com.lagradost.cloudstream3.desktop.domain.hero.repository.HeroRepository.HeroUpdate
import com.lagradost.cloudstream3.desktop.repo.HeroCache
import com.lagradost.cloudstream3.desktop.repo.HeroMeta
import com.lagradost.cloudstream3.desktop.repo.isHeroMetaFresh
import com.lagradost.cloudstream3.desktop.repo.mergeHeroMetaPreservingArtwork
import com.lagradost.cloudstream3.desktop.ui.screens.details.DetailsCache
import com.lagradost.cloudstream3.desktop.ui.screens.details.DetailsRepository
import com.lagradost.cloudstream3.desktop.ui.screens.details.HybridEnrichmentService
import com.lagradost.cloudstream3.desktop.utils.TitleUtils
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.storage.WatchHistory
import com.lagradost.runtime.executor.SafePluginInvoker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private const val HERO_PROVIDER_LOAD_TIMEOUT_MS = 8_000L

class HeroRepositoryImpl : HeroRepository {
    private val prefetchingUrls = ConcurrentHashMap.newKeySet<String>()
    private val prefetchingHistoryUrls = ConcurrentHashMap.newKeySet<String>()
    private val backgroundSemaphore = Semaphore(3)

    override fun cleanHeroTitle(title: String): String = TitleUtils.cleanProviderTitle(title).first

    override suspend fun prefetchTopHistory(topHistory: List<WatchHistory>, providers: List<MainAPI>) {
        withContext(Dispatchers.IO) {
            for (history in topHistory) {
                val provider = providers.find { it.name == history.apiName }
                val cacheKey = "${history.apiName}_${history.showUrl}"
                if (provider != null && !DetailsCache.containsKey(provider, history.showUrl) && HeroCache.getOrLoadPersisted(cacheKey) == null) {
                    if (!prefetchingHistoryUrls.add(cacheKey)) continue
                    try {
                        val raw = DetailsRepository.fetchRaw(provider, history.showUrl)
                        if (raw != null) {
                            HybridEnrichmentService.enrich(raw, history.showUrl, fetchCast = false, onScreenshotsLoaded = {})
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.e("HeroRepository", "Failed to prefetch history item", e)
                    } finally {
                        prefetchingHistoryUrls.remove(cacheKey)
                    }
                }
            }
        }
    }

    override fun prefetchHeroItem(
        provider: MainAPI?,
        item: SearchResponse,
    ): Flow<HeroUpdate> = callbackFlow {
        val cacheKey = "${provider?.name}_${item.url}"
        var existing = HeroCache.getOrLoadPersisted(cacheKey)

        val existingIsFresh = existing?.let { isHeroMetaFresh(it, System.currentTimeMillis()) } == true
        val existingHasBackdrop = !existing?.backdropUrl.isNullOrBlank()
        if (existing != null && (existingIsFresh || existingHasBackdrop)) {
            trySend(HeroUpdate.Meta(item.url, existing))
            val colorTarget = existing.backdropUrl ?: provider?.fixUrlNull(item.posterUrl)
            if (colorTarget != null) trySend(HeroUpdate.ColorTarget(item.url, colorTarget))
            if (existingIsFresh) {
                close()
                return@callbackFlow
            }
        } else if (existing != null) {
            // An expired negative result should not cause a poster to flash while it is retried.
            HeroCache.remove(cacheKey)
            existing = null
        }

        if (!prefetchingUrls.add(cacheKey)) {
            close()
            return@callbackFlow
        }

        val (cleanItemTitle, parsedYear) = TitleUtils.cleanProviderTitle(item.name)
        val metaLock = Any()
        var bestMeta: HeroMeta? = existing
        var currentLoaded: LoadResponse? = null

        fun publishMeta(candidate: HeroMeta, persist: Boolean = true): HeroMeta {
            val merged = synchronized(metaLock) {
                val proposed = mergeHeroMetaPreservingArtwork(candidate, bestMeta)
                val stored = if (persist) HeroCache.putAndPersist(cacheKey, proposed) else proposed
                bestMeta = stored
                stored
            }
            trySend(HeroUpdate.Meta(item.url, merged))
            val colorTarget = merged.backdropUrl ?: provider?.fixUrlNull(item.posterUrl)
            if (colorTarget != null) trySend(HeroUpdate.ColorTarget(item.url, colorTarget))
            return merged
        }

        try {
            backgroundSemaphore.withPermit {
                val isSeriesPattern = Regex("""(?i)\b(?:season|series|s\d{1,2}|episodes?|complete|all-episodes|web-series|tv-series)\b""").containsMatchIn(item.name) ||
                    Regex("""(?i)\b(?:season|series|s\d{1,2}|episodes?|all-episodes|web-series|tv-series)\b""").containsMatchIn(item.url)
                val isAnime = item.type == com.lagradost.cloudstream3.TvType.Anime || item.type == com.lagradost.cloudstream3.TvType.AnimeMovie
                val actualType = when {
                    isAnime -> com.lagradost.cloudstream3.TvType.Anime
                    isSeriesPattern -> com.lagradost.cloudstream3.TvType.TvSeries
                    item.type != null && item.type != com.lagradost.cloudstream3.TvType.Movie -> item.type!!
                    else -> com.lagradost.cloudstream3.TvType.Movie
                }

                AppLogger.i("Enrichment", "[HERO] prefetch | raw='${item.name}' | clean='$cleanItemTitle' | type=$actualType | url=${item.url}")

                if (provider == null) {
                    publishMeta(fallbackHeroMeta(cleanItemTitle, item), persist = false)
                    return@withPermit
                }

                val providerDetails = loadProviderHeroDetails(provider, item)
                val loaded = providerDetails ?: provider.newMovieLoadResponse(
                    name = item.name,
                    url = item.url,
                    type = actualType,
                    dataUrl = item.url,
                ) {
                    this.posterUrl = item.posterUrl
                    if (this.year == null && parsedYear != null) this.year = parsedYear
                }
                currentLoaded = loaded
                if (loaded.url.isBlank()) loaded.url = item.url
                if (loaded.posterUrl.isNullOrBlank()) loaded.posterUrl = provider.fixUrlNull(item.posterUrl)
                loaded.backgroundPosterUrl = provider.fixUrlNull(loaded.backgroundPosterUrl)
                loaded.logoUrl = provider.fixUrlNull(loaded.logoUrl)
                if (loaded.year == null && parsedYear != null) loaded.year = parsedYear

                val providerMeta = heroMetaFromResponse(loaded, provider, cleanItemTitle, item.name)
                if (!providerMeta.backdropUrl.isNullOrBlank()) {
                    // Publish provider artwork immediately; logo and metadata enrichment continue
                    // independently after the hero already has its preferred backdrop.
                    publishMeta(providerMeta)
                }

                HybridEnrichmentService.enrich(
                    loaded = loaded,
                    url = if (providerDetails != null) item.url else "dummy_${item.url}",
                    fetchCast = false,
                    onScreenshotsLoaded = {},
                    onBackdropLoaded = { backdropUrl ->
                        val normalizedBackdrop = provider.fixUrlNull(backdropUrl)
                        if (!normalizedBackdrop.isNullOrBlank()) {
                            // Enrichers mutate the same LoadResponse concurrently. Publish the
                            // discovered URL over the last stable snapshot; the complete metadata
                            // is emitted after the pipeline finishes.
                            val stableBase = synchronized(metaLock) { bestMeta }
                                ?: fallbackHeroMeta(cleanItemTitle, item)
                            val progressive = stableBase.copy(
                                backdropUrl = normalizedBackdrop,
                                cachedAtMs = System.currentTimeMillis(),
                            )
                            publishMeta(progressive)
                        }
                    },
                )

                val enrichedMeta = heroMetaFromResponse(loaded, provider, cleanItemTitle, item.name)
                val finalMeta = publishMeta(enrichedMeta)
                AppLogger.i(
                    "Enrichment",
                    "[HERO] RESULT | title='${finalMeta.title}' | backdrop=${!finalMeta.backdropUrl.isNullOrBlank()} | logo=${!finalMeta.logoUrl.isNullOrBlank()} | tags=${finalMeta.tags.orEmpty()}",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("Enrichment", "[HERO] CRASHED for '${item.name}' — ${e::class.simpleName}: ${e.message}", e)
            val retained = synchronized(metaLock) { bestMeta }
            if (retained != null && !retained.backdropUrl.isNullOrBlank()) {
                trySend(HeroUpdate.Meta(item.url, retained))
            } else {
                val fallback = currentLoaded?.let { loaded ->
                    provider?.let { heroMetaFromResponse(loaded, it, cleanItemTitle, item.name) }
                } ?: fallbackHeroMeta(cleanItemTitle, item)
                // A failure enables the poster fallback for this render, but is not cached as a
                // confirmed miss; a later visit may retry the lookup.
                trySend(HeroUpdate.Meta(item.url, fallback.copy(backdropUrl = null, cachedAtMs = 0L)))
            }
        } finally {
            prefetchingUrls.remove(cacheKey)
        }
        close()
        awaitClose { }
    }.flowOn(Dispatchers.IO)

    private suspend fun loadProviderHeroDetails(provider: MainAPI, item: SearchResponse): LoadResponse? {
        val providerTimeout = provider.loadTimeoutMs
            ?.takeIf { it > 0L }
            ?.coerceAtMost(HERO_PROVIDER_LOAD_TIMEOUT_MS)
            ?: HERO_PROVIDER_LOAD_TIMEOUT_MS
        return SafePluginInvoker.invokeOrNull(
            // MainAPI.load() may be unsupported by a provider's default implementation. Do not
            // attribute this optional hero probe to the provider-wide circuit breaker.
            tag = "PluginCall",
            timeoutMs = providerTimeout,
            penalizeOnTimeout = false,
        ) { provider.load(item.url) }
    }

    private fun heroMetaFromResponse(
        loaded: LoadResponse,
        provider: MainAPI,
        cleanItemTitle: String,
        rawItemTitle: String,
    ): HeroMeta {
        val backdrop = provider.fixUrlNull(loaded.backgroundPosterUrl)?.takeIf { it.isNotBlank() }
        val logo = provider.fixUrlNull(loaded.logoUrl)?.takeIf { it.isNotBlank() }
        val title = loaded.name.takeIf {
            it.isNotBlank() && it != cleanItemTitle && it != rawItemTitle
        } ?: cleanItemTitle
        return HeroMeta(
            title = title,
            backdropUrl = backdrop,
            logoUrl = logo,
            tags = loaded.tags?.take(4) ?: emptyList(),
            plot = loaded.plot?.take(200),
            score = loaded.score?.toString(),
            year = loaded.year,
            type = loaded.type,
            contentRating = loaded.contentRating,
            duration = loaded.duration,
            cachedAtMs = System.currentTimeMillis(),
        )
    }

    private fun fallbackHeroMeta(title: String, item: SearchResponse): HeroMeta = HeroMeta(
        title = title,
        backdropUrl = null,
        logoUrl = null,
        tags = emptyList(),
        plot = null,
        score = item.score?.toString(),
        year = null,
        type = item.type,
        contentRating = null,
        duration = null,
        cachedAtMs = 0L,
    )
}
