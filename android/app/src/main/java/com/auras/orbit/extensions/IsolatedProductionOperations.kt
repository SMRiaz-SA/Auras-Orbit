package com.auras.orbit.extensions

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlin.coroutines.Continuation
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Restricted movie-only wire projection. Unsupported features fail closed. */
internal object IsolatedProductionOperations {
    private fun text(value: String?, max: Int): String {
        val result = value.orEmpty()
        require(result.length <= max && !result.any { it == '\u0000' })
        return result
    }

    private fun searchItem(item: SearchResponse): JSONObject? {
        val kind = when (item.type) {
            TvType.Movie -> "MOVIE"
            TvType.TvSeries -> "SERIES"
            else -> return null
        }
        val url = text(item.url, 2048)
        require(url.isNotBlank())
        return JSONObject().put("name", text(item.name, 256)).put("url", url)
            .put("kind", kind).put("poster", "")
    }

    @JvmStatic fun execute(api: MainAPI, operation: String, argument: String): JSONObject = runBlocking {
        require(argument.isNotBlank() && argument.length <= 2048)
        when (operation) {
            "search" -> {
                require(argument.length <= 256)
                val result = api.search(argument, 1) ?: error("No search response")
                require(result.items.size <= 32 && !result.hasNext) { "Incomplete search" }
                val items = JSONArray()
                for (item in result.items) {
                    searchItem(item)?.let { items.put(it) }
                }
                JSONObject().put("items", items)
            }
            "details" -> {
                val item = api.load(argument) ?: error("Details unavailable")
                val kind = when (item) {
                    is MovieLoadResponse -> "MOVIE"
                    is TvSeriesLoadResponse -> "SERIES"
                    else -> error("Unsupported details")
                }
                val episodes = JSONArray()
                if (item is TvSeriesLoadResponse) {
                    require(item.episodes.size <= 64)
                    val coordinates = HashSet<Pair<Int, Int>>()
                    for (episode in item.episodes) {
                        val season = episode.season ?: error("Missing season")
                        val number = episode.episode ?: error("Missing episode")
                        require(season in 0..999 && number in 0..9999 && coordinates.add(season to number))
                        episodes.put(JSONObject().put("season", season).put("number", number)
                            .put("name", text(episode.name, 240)).put("data", text(episode.data, 2048)))
                    }
                }
                JSONObject().put("name", text(item.name, 256)).put("url", text(item.url, 2048))
                    .put("kind", kind).put("poster", "").put("year", item.year ?: 0)
                    .put("plot", text(item.plot, 8192)).put("episodes", episodes)
                    .put("data", if (item is MovieLoadResponse) text(item.dataUrl, 2048) else "")
            }
            "links" -> {
                // Provider-owned interceptors and verifiers cannot cross the process boundary.
                fun overrides(name: String, vararg args: Class<*>): Boolean =
                    try { api.javaClass.getMethod(name, *args).declaringClass != MainAPI::class.java }
                    catch (_: ReflectiveOperationException) { true }
                require(!overrides("getVideoInterceptor", ExtractorLink::class.java))
                require(!overrides("extractorVerifierJob", String::class.java, Continuation::class.java))
                val rows = JSONArray()
                val subtitles = JSONArray()
                val lock = Any()
                var rejected = false
                var accepting = true
                val success = try {
                    api.loadLinks(argument, false, { subtitle ->
                        synchronized(lock) {
                            if (accepting) {
                                if (!subtitle.headers.isNullOrEmpty() || subtitles.length() >= 16 ||
                                    subtitle.url.length > 2048) rejected = true
                                else subtitles.put(JSONObject().put("url", text(subtitle.url, 2048))
                                    .put("language", text(subtitle.lang, 32))
                                    .put("mime", text(subtitle.mimeType, 128)))
                            }
                        }
                    }, { link ->
                        synchronized(lock) {
                            if (accepting) {
                                if (link.javaClass != ExtractorLink::class.java ||
                                    link.type !in setOf(ExtractorLinkType.VIDEO, ExtractorLinkType.M3U8) ||
                                    link.headers.isNotEmpty() || link.referer.isNotEmpty() ||
                                    !link.extractorData.isNullOrEmpty() || link.audioTracks.isNotEmpty() ||
                                    rows.length() >= 16 || link.url.length > 2048) {
                                    rejected = true
                                } else {
                                    rows.put(JSONObject().put("url", text(link.url, 2048))
                                        .put("name", text(link.name, 256))
                                        .put("type", link.type.name).put("quality", link.quality))
                                }
                            }
                        }
                    })
                } finally {
                    synchronized(lock) { accepting = false }
                }
                require(success && !rejected && rows.length() > 0) { "Unsupported playback metadata" }
                JSONObject().put("links", rows).put("subtitles", subtitles)
            }
            "home" -> {
                require(argument == "1" && api.hasMainPage)
                val pages = api.mainPage.map { it as? MainPageData ?: error("Invalid Home descriptor") }
                require(pages.size <= 8)
                val sections = JSONArray()
                for (page in pages) {
                    val result = api.getMainPage(1, MainPageRequest(page.name, page.data, page.horizontalImages))
                        ?: error("Home unavailable")
                    require(!result.hasNext && result.items.size <= 8)
                    for (section in result.items) {
                        require(section.list.size <= 16 && sections.length() < 16)
                        val items = JSONArray()
                        for (item in section.list) searchItem(item)?.let { items.put(it) }
                        sections.put(JSONObject().put("name", text(section.name, 256)).put("items", items))
                    }
                }
                JSONObject().put("sections", sections)
            }
            else -> error("Unsupported isolated operation")
        }
    }
}
