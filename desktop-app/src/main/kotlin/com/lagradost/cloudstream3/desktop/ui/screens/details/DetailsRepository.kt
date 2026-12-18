package com.lagradost.cloudstream3.desktop.ui.screens.details

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.desktop.profile.ProfileManager
import com.lagradost.cloudstream3.desktop.ui.screens.details.contract.DetailsUiState
import com.lagradost.cloudstream3.desktop.utils.KeyedMutex
import com.lagradost.runtime.executor.SafePluginInvoker
import kotlinx.coroutines.CancellationException
import java.util.Collections
import java.util.LinkedHashMap

// TmdbRateLimiter extracted to TmdbEnrichmentService.kt

/** Cache and single-flight keys never conflate equal URLs belonging to different providers. */
internal class DetailsOwnerKey(val provider: MainAPI, val profile: String, val url: String) {
    override fun equals(other: Any?): Boolean =
        other is DetailsOwnerKey && provider === other.provider && profile == other.profile && url == other.url
    override fun hashCode(): Int = 31 * (31 * System.identityHashCode(provider) + profile.hashCode()) + url.hashCode()
}

private fun currentDetailsProfile(): String = ProfileManager.activeProfileId.toString()

object DetailsCache {
    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<DetailsOwnerKey, LoadResponse>(50, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DetailsOwnerKey, LoadResponse>?): Boolean = size > 50
        },
    )

    fun get(provider: MainAPI, url: String, profile: String = currentDetailsProfile()): LoadResponse? {
        if (url.startsWith("dummy_") || profile != currentDetailsProfile()) return null
        return cache[DetailsOwnerKey(provider, profile, url)]?.takeIf { it.apiName == provider.name }
    }

    fun put(provider: MainAPI, url: String, response: LoadResponse, profile: String = currentDetailsProfile()) {
        if (!url.startsWith("dummy_") && profile == currentDetailsProfile() && response.apiName == provider.name) {
            cache[DetailsOwnerKey(provider, profile, url)] = response
        }
    }

    fun remove(provider: MainAPI, url: String, profile: String = currentDetailsProfile()) {
        cache.remove(DetailsOwnerKey(provider, profile, url))
    }
    fun clear() = cache.clear()
    fun containsKey(provider: MainAPI, url: String): Boolean = get(provider, url) != null
}

object EnrichedDetailsCache {
    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<DetailsOwnerKey, DetailsUiState>(50, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DetailsOwnerKey, DetailsUiState>?): Boolean = size > 50
        },
    )

    fun get(provider: MainAPI, url: String, profile: String = currentDetailsProfile()): DetailsUiState? {
        if (url.startsWith("dummy_") || profile != currentDetailsProfile()) return null
        return cache[DetailsOwnerKey(provider, profile, url)]?.takeIf {
            it.response?.apiName == provider.name && it.fakeData == null
        }
    }

    fun put(provider: MainAPI, url: String, state: DetailsUiState, profile: String = currentDetailsProfile()) {
        if (!url.startsWith("dummy_") && profile == currentDetailsProfile() &&
            state.response?.apiName == provider.name && state.fakeData == null
        ) {
            cache[DetailsOwnerKey(provider, profile, url)] = state
        }
    }

    fun remove(provider: MainAPI, url: String, profile: String = currentDetailsProfile()) {
        cache.remove(DetailsOwnerKey(provider, profile, url))
    }
    fun clear() = cache.clear()
    fun containsKey(provider: MainAPI, url: String): Boolean = get(provider, url) != null
}

object DetailsRepository {
    private val inflightMutexes = KeyedMutex<DetailsOwnerKey>()

    /** Normalize a fresh, owner-validated response before retaining it for navigation. */
    internal fun prepareOwnedDetails(provider: MainAPI, url: String, response: LoadResponse) {
        require(response.apiName == provider.name) { "Provider returned details for a different owner" }
        response.posterUrl = provider.fixUrlNull(response.posterUrl)
        response.backgroundPosterUrl = provider.fixUrlNull(response.backgroundPosterUrl)
        response.logoUrl = provider.fixUrlNull(response.logoUrl)
        if (response is TvSeriesLoadResponse) {
            response.episodes.forEach { it.posterUrl = provider.fixUrlNull(it.posterUrl) }
        } else if (response is AnimeLoadResponse) {
            response.episodes.values.flatten().forEach { it.posterUrl = provider.fixUrlNull(it.posterUrl) }
        }
        if (response.url.isBlank()) response.url = url
    }

    suspend fun fetchRaw(provider: MainAPI, url: String, fallbackName: String? = null): LoadResponse? {
        val profile = currentDetailsProfile()
        DetailsCache.get(provider, url, profile)?.let { return it }
        return inflightMutexes.withLock(DetailsOwnerKey(provider, profile, url)) {
            if (profile != currentDetailsProfile()) return@withLock null
            DetailsCache.get(provider, url, profile)?.let { return@withLock it }
            doFetchRaw(provider, url, fallbackName, profile)
        }
    }

    private suspend fun doFetchRaw(provider: MainAPI, url: String, fallbackName: String?, profile: String): LoadResponse? {
        val targetProvider = provider
        var targetUrl = url

        if (targetProvider.name.equals("YouTube", ignoreCase = true) &&
            (
                com.lagradost.cloudstream3.desktop.player.ytdl.DesktopYoutubeResolver.isYoutubeChannelOrPlaylistUrl(targetUrl) ||
                    com.lagradost.cloudstream3.desktop.player.ytdl.DesktopYoutubeResolver.isYoutubeUrl(targetUrl)
                )
        ) {
            val ytdlLoaded = com.lagradost.cloudstream3.desktop.player.ytdl.DesktopYoutubeResolver.resolve(targetUrl, fallbackName)
            if (ytdlLoaded != null) {
                com.lagradost.common.logging.AppLogger.i("Plugin:YouTube", "Successfully resolved via DesktopYoutubeResolver: title='${ytdlLoaded.name}', episodes=${(ytdlLoaded as? com.lagradost.cloudstream3.TvSeriesLoadResponse)?.episodes?.size ?: 0}")
                if (profile != currentDetailsProfile() || ytdlLoaded.apiName != provider.name) return null
                DetailsCache.put(provider, url, ytdlLoaded, profile)
                return ytdlLoaded
            }
        }

        if (targetUrl.contains("themoviedb.org") && !fallbackName.isNullOrBlank()) {
            // The catalogue URL does not authorize a different provider or an arbitrary first hit.
            val results = SafePluginInvoker.invokeOrNull(
                tag = "DetailsRepo:Search:${provider.name}",
                timeoutMs = 2500L,
            ) { provider.search(fallbackName, 1)?.items }
            val exact = results.orEmpty().filter {
                it.name.equals(fallbackName, ignoreCase = true) &&
                    it.url.isNotBlank() && !it.url.contains("themoviedb.org")
            }.distinctBy { it.url }.singleOrNull()
                ?: throw IllegalStateException("Choose an exact title listing from the selected provider.")
            targetUrl = exact.url
        }

        var lastError: Throwable? = null
        for (attempt in 0 until 3) {
            try {
                com.lagradost.common.logging.AppLogger.i("Plugin:${targetProvider.name}", "Fetching media details for: $targetUrl (attempt ${attempt + 1}/3)")
                val result = SafePluginInvoker.invoke(
                    tag = "DetailsRepo:Load:${targetProvider.name}",
                    timeoutMs = SafePluginInvoker.TIMEOUT_LOAD_MS,
                ) { targetProvider.load(targetUrl) }

                if (result.isSuccess) {
                    val loaded = result.getOrNull()
                    if (loaded != null) {
                        if (profile != currentDetailsProfile()) return null
                        if (loaded.apiName != provider.name) {
                            throw IllegalStateException("Provider returned details for a different owner")
                        }
                        com.lagradost.common.logging.AppLogger.i("Plugin:${targetProvider.name}", "Loaded details: title='${loaded.name}', type=${loaded.type}")
                        if (loaded is com.lagradost.cloudstream3.TvSeriesLoadResponse) {
                            if (loaded.episodes.isEmpty() && targetProvider.name.equals("YouTube", ignoreCase = true)) {
                                com.lagradost.common.logging.AppLogger.w("Plugin:YouTube", "Plugin returned 0 episodes for YouTube series. Running DesktopYoutubeResolver fallback...")
                                val fallbackResponse = com.lagradost.cloudstream3.desktop.player.ytdl.DesktopYoutubeResolver.resolve(targetUrl, loaded.name)
                                if (fallbackResponse is com.lagradost.cloudstream3.TvSeriesLoadResponse && fallbackResponse.episodes.isNotEmpty()) {
                                    loaded.episodes = fallbackResponse.episodes
                                    if (loaded.posterUrl.isNullOrBlank()) loaded.posterUrl = fallbackResponse.posterUrl
                                    if (loaded.backgroundPosterUrl.isNullOrBlank()) loaded.backgroundPosterUrl = fallbackResponse.backgroundPosterUrl
                                }
                            }
                        }
                        prepareOwnedDetails(targetProvider, targetUrl, loaded)
                        DetailsCache.put(provider, url, loaded, profile)
                        if (targetUrl != url) DetailsCache.put(provider, targetUrl, loaded, profile)
                        return loaded
                    }
                } else {
                    lastError = result.exceptionOrNull()
                    val errMessage = lastError?.message ?: ""
                    if (lastError is com.lagradost.cloudstream3.ErrorLoadingException ||
                        errMessage.contains("GEO-LOCKED", ignoreCase = true) ||
                        errMessage.contains("not available in your region", ignoreCase = true) ||
                        errMessage.contains("VPN", ignoreCase = true)
                    ) {
                        break
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // Always re-throw cancellation immediately
            } catch (e: Throwable) {
                lastError = e
                com.lagradost.common.logging.AppLogger.e("Plugin:${targetProvider.name}", "fetchRaw attempt ${attempt + 1}/3 failed for $targetUrl", e)
                if (attempt < 2) kotlinx.coroutines.delay(500L * (attempt + 1)) // 0.5s then 1s backoff
            }
        }

        val finalErrorMsg = lastError?.message?.takeIf { it.isNotBlank() } ?: "Server unreachable or returned empty response"
        com.lagradost.cloudstream3.desktop.ui.components.AppToastManager.showPluginError(
            pluginName = targetProvider.name,
            action = "Details fetch",
            error = finalErrorMsg,
        )
        throw (lastError ?: RuntimeException(finalErrorMsg))
    }
}

// TmdbEnrichmentService extracted to TmdbEnrichmentService.kt
