package com.auras.orbit.metadata

import android.util.Log
import com.auras.orbit.providers.ProviderLinkCandidate
import com.auras.orbit.providers.ProviderTrailerResult
import com.uwetrottmann.tmdb2.Tmdb
import com.uwetrottmann.tmdb2.entities.FindResults
import com.uwetrottmann.tmdb2.entities.Videos
import com.uwetrottmann.tmdb2.enumerations.ExternalSource
import com.uwetrottmann.tmdb2.enumerations.VideoType
import com.lagradost.cloudstream3.metaproviders.createOrbitTmdbClient
import com.lagradost.cloudstream3.MainActivityKt
import com.auras.orbit.player.PlaybackDnsPinning
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.StreamInfo
import retrofit2.Call
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val TRAILER_LOG_TAG = "OrbitTmdbTrailer"

/** User-action-only TMDB trailer lookups and YouTube stream resolution. */
class TmdbTrailerRepository internal constructor(
    private val source: TmdbTrailerSource,
) {
    private val boundedNewPipeDownloader by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OrbitTrailerNewPipeDownloader()
    }
    private val activeCancellation = AtomicReference<TrailerCancellation?>(null)

    @JvmOverloads
    constructor(tmdb: Tmdb = createOrbitTmdbClient()) : this(RetrofitTmdbTrailerSource(tmdb))

    /** Cancel only this repository's current trailer network operation. */
    fun cancelActiveResolution() {
        activeCancellation.get()?.cancel()
    }

    /** Load only videos for the caller's exact, already linked and typed TMDB ID. */
    fun load(id: Int, kind: String): List<TmdbTrailerVideo> {
        require(id > 0 && (kind == MOVIE || kind == SERIES)) {
            "A positive, typed TMDB title ID is required"
        }
        val response = withNetworkCancellation { cancellation ->
            cancellation.ensureActive()
            source.load(id, kind, cancellation)
        }
        return retainValidTrailers(id, response)
    }

    /** Find an exact TMDB movie or TV ID from the title's typed IMDb identity. */
    fun loadFromImdbId(imdbId: String, kind: String): List<TmdbTrailerVideo> {
        require(IMDB_ID.matches(imdbId) && (kind == MOVIE || kind == SERIES)) {
            "A validated IMDb ID and movie or TV kind are required"
        }
        return withNetworkCancellation { cancellation ->
            cancellation.ensureActive()
            val found = source.find(imdbId, cancellation)
            if (found.statusCode !in 200..299) return@withNetworkCancellation emptyList()
            val tmdbId = exactTmdbId(found.body, kind)
                ?: return@withNetworkCancellation emptyList()
            cancellation.ensureActive()
            retainValidTrailers(tmdbId, source.load(tmdbId, kind, cancellation))
        }
    }

    private fun retainValidTrailers(id: Int, response: TmdbTrailerResponse): List<TmdbTrailerVideo> {
        if (response.statusCode !in 200..299 || response.body?.id != id) {
            Log.i(TRAILER_LOG_TAG, "Validated trailer videos: 0")
            return emptyList()
        }
        val results = response.body.results
        if (results == null) {
            Log.i(TRAILER_LOG_TAG, "Validated trailer videos: 0")
            return emptyList()
        }
        val accepted = ArrayList<TmdbTrailerVideo>(MAX_TRAILERS)
        val acceptedKeys = HashSet<String>()
        var retainedChars = 0
        val scanLimit = minOf(results.size, MAX_SCANNED_VIDEOS)
        for (index in 0 until scanLimit) {
            if (accepted.size >= MAX_TRAILERS) break
            val video = results[index] ?: continue
            val site: String? = video.site
            if (video.type != VideoType.TRAILER
                || !site.equals("YouTube", ignoreCase = true)) {
                continue
            }
            val key = video.key?.trim().orEmpty()
            if (!YOUTUBE_KEY.matches(key)) continue
            val name = video.name?.trim().orEmpty()
            if (name.isEmpty() || name.length > MAX_NAME_CHARS
                || name.any(Char::isISOControl)) continue
            val language = video.iso_639_1?.trim().orEmpty()
            val country = video.iso_3166_1?.trim().orEmpty()
            val nextChars = key.length + name.length + language.length + country.length
            if (nextChars > MAX_TRAILER_METADATA_CHARS - retainedChars
                || key in acceptedKeys) continue
            retainedChars += nextChars
            acceptedKeys += key
            accepted += TmdbTrailerVideo(key, name, language, country)
        }
        Log.i(TRAILER_LOG_TAG, "Validated trailer videos: ${accepted.size}")
        return Collections.unmodifiableList(accepted)
    }

    private fun exactTmdbId(body: FindResults?, kind: String): Int? {
        body ?: return null
        val movies = body.movie_results ?: emptyList()
        val shows = body.tv_results ?: emptyList()
        if (movies.size + shows.size != 1) return null
        val id = when (kind) {
            MOVIE -> {
                if (movies.size != 1 || shows.isNotEmpty()) return null
                val result = movies.firstOrNull() ?: return null
                val mediaType: String? = result.media_type
                if (mediaType != null && mediaType != "movie") return null
                result.id
            }
            SERIES -> {
                if (shows.size != 1 || movies.isNotEmpty()) return null
                val result = shows.firstOrNull() ?: return null
                val mediaType: String? = result.media_type
                if (mediaType != null && mediaType != "tv") return null
                result.id
            }
            else -> return null
        }
        return id?.takeIf { it > 0 }
    }

    /** Extract one YouTube trailer without depending on the current title provider. */
    fun resolve(video: TmdbTrailerVideo): ProviderTrailerResult {
        return resolveAll(listOf(video))
    }

    /**
     * Resolves a bounded set of TMDB trailer entries into player sources. All entries share one
     * network budget so one title cannot multiply the extraction time limit by returning many
     * YouTube videos.
     */
    fun resolveAll(videos: List<TmdbTrailerVideo>): ProviderTrailerResult {
        if (videos.isEmpty()) return ProviderTrailerResult.unavailable()
        return try {
            withNetworkCancellation { cancellation ->
                TrailerNetworkBudgetHolder.withBudget(cancellation) {
                    val links = ArrayList<ProviderLinkCandidate>(MAX_TRAILER_RESULT_LINKS)
                    val seenKeys = HashSet<String>()
                    val seenUris = HashSet<String>()
                    var extractionOrdinal = 0
                    for (video in videos.take(MAX_TRAILERS_TO_RESOLVE)) {
                        cancellation.ensureActive()
                        if (video.key.isEmpty() || !YOUTUBE_KEY.matches(video.key)
                            || !seenKeys.add(video.key)) continue
                        extractionOrdinal++
                        val resolved = resolveYoutubeWithinBudget(
                            video, cancellation, extractionOrdinal)
                        for (candidate in resolved) {
                            if (links.size >= MAX_TRAILER_RESULT_LINKS) break
                            if (seenUris.add(candidate.uri)) links += candidate
                        }
                        if (links.size >= MAX_TRAILER_RESULT_LINKS) break
                    }
                    if (links.isEmpty()) ProviderTrailerResult.unavailable()
                    else ProviderTrailerResult.available(links)
                }
            }
        } catch (failure: Exception) {
            Log.w(TRAILER_LOG_TAG,
                "Trailer resolution failed: stage=resolve_all exception=${safeExceptionType(failure)}")
            return ProviderTrailerResult.unavailable()
        } catch (failure: LinkageError) {
            Log.w(TRAILER_LOG_TAG,
                "Trailer resolution failed: stage=resolve_all exception=${safeExceptionType(failure)}")
            return ProviderTrailerResult.unavailable()
        }
    }

    private fun resolveYoutubeWithinBudget(
        video: TmdbTrailerVideo,
        cancellation: TrailerCancellation,
        extractionOrdinal: Int,
    ): List<ProviderLinkCandidate> {
        var stage = "extractor_create"
        var candidateCount = 0
        var sawVideoStreams = false
        var sawHls = false
        var sawDash = false
        return try {
            val info = loadTrailerStreamInfo(video.youtubeUrl(), cancellation) {
                stage = "stream_info_get"
            }
            cancellation.ensureActive()
            stage = "video_streams"
            val streams = info.videoStreams ?: emptyList()
            sawVideoStreams = streams.isNotEmpty()
            stage = "hls_url"
            val hlsUrl = info.hlsUrl
            sawHls = !hlsUrl.isNullOrBlank()
            stage = "dash_mpd_url"
            val dashUrl = info.dashMpdUrl
            sawDash = !dashUrl.isNullOrBlank()
            stage = "candidate_extract"
            val candidates = ArrayList<ProviderLinkCandidate>(MAX_PLAYABLE_LINKS_PER_VIDEO)
            val scanLimit = minOf(streams.size, MAX_SCANNED_STREAMS)
            var retainedChars = 0
            val name = bounded(video.name, MAX_NAME_CHARS).ifEmpty { "Trailer" }
            for (index in 0 until scanLimit) {
                if (candidates.size >= MAX_PLAYABLE_LINKS_PER_VIDEO) break
                val stream = streams[index] ?: continue
                if (stream.isVideoOnly()) continue
                if (!stream.isUrl()) continue
                val uri = safeYoutubeMediaUri(stream.content) ?: continue
                val resolution = bounded(stream.getResolution(), 32)
                val type = when {
                    uri.rawPath?.endsWith(".m3u8", ignoreCase = true) == true -> "M3U8"
                    uri.rawPath?.endsWith(".mpd", ignoreCase = true) == true -> "DASH"
                    else -> "VIDEO"
                }
                val count = uri.toASCIIString().length + name.length + 64
                if (count > MAX_TRAILER_METADATA_CHARS - retainedChars) continue
                retainedChars += count
                val quality = resolution.removeSuffix("p").toIntOrNull()?.coerceIn(0, 10000) ?: 0
                candidates += ProviderLinkCandidate(
                    "tmdb-youtube:${video.key}:$index",
                    name,
                    "TMDB · YouTube",
                    uri.toASCIIString(),
                    "",
                    quality,
                    type,
                    "",
                    emptyMap(),
                )
                candidateCount = candidates.size
            }
            if (candidates.isEmpty()) {
                val manifest = listOfNotNull(hlsUrl, dashUrl)
                    .asSequence()
                    .mapNotNull(::safeYoutubeMediaUri)
                    .firstOrNull()
                if (manifest != null) {
                    val type = if (manifest.rawPath?.endsWith(".m3u8", true) == true) {
                        "M3U8"
                    } else {
                        "DASH"
                    }
                    candidates += ProviderLinkCandidate(
                        "tmdb-youtube:${video.key}:manifest",
                        name,
                        "TMDB · YouTube",
                        manifest.toASCIIString(),
                        "",
                        0,
                        type,
                        "",
                        emptyMap(),
                    )
                    candidateCount = candidates.size
                }
            }
            Log.i(TRAILER_LOG_TAG,
                "Trailer extraction #$extractionOrdinal: candidates=$candidateCount "
                    + "videoStreams=$sawVideoStreams hls=$sawHls dash=$sawDash")
            candidates
        } catch (failure: Exception) {
            Log.w(TRAILER_LOG_TAG,
                "Trailer extraction #$extractionOrdinal failed: stage=$stage "
                    + "exception=${safeExceptionType(failure)} candidates=$candidateCount "
                    + "videoStreams=$sawVideoStreams hls=$sawHls dash=$sawDash "
                    + "frames=${safeExceptionFrames(failure)}")
            cancellation.ensureActive()
            emptyList()
        } catch (failure: LinkageError) {
            Log.w(TRAILER_LOG_TAG,
                "Trailer extraction #$extractionOrdinal failed: stage=$stage "
                    + "exception=${safeExceptionType(failure)} candidates=$candidateCount "
                    + "videoStreams=$sawVideoStreams hls=$sawHls dash=$sawDash "
                    + "frames=${safeExceptionFrames(failure)}")
            cancellation.ensureActive()
            emptyList()
        }
    }

    private fun safeExceptionType(failure: Throwable): String =
        failure.javaClass.simpleName.take(80).ifBlank { "unknown" }

    private fun safeExceptionFrames(failure: Throwable): String =
        failure.stackTrace.asSequence().take(MAX_DIAGNOSTIC_STACK_FRAMES)
            .mapNotNull { frame ->
                val className = safeStackToken(frame.className, MAX_DIAGNOSTIC_CLASS_CHARS)
                val methodName = safeStackToken(frame.methodName, MAX_DIAGNOSTIC_METHOD_CHARS)
                if (className.isEmpty() || methodName.isEmpty()) null
                else "$className.$methodName"
            }
            .joinToString(" <- ")
            .take(MAX_DIAGNOSTIC_STACK_CHARS)
            .ifBlank { "unavailable" }

    private fun safeStackToken(value: String, maximum: Int): String =
        value.filter { it.isLetterOrDigit() || it == '_' || it == '.' || it == '$' }
            .take(maximum)

    private fun safeYoutubeMediaUri(raw: String?): URI? {
        if (raw.isNullOrBlank() || raw.length > MAX_STREAM_URL_CHARS) return null
        return try {
            val uri = URI(raw)
            val host = uri.host?.lowercase() ?: return null
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in listOf(-1, 443)
                || !(host == "googlevideo.com" || host.endsWith(".googlevideo.com"))) return null
            uri
        } catch (_: Exception) {
            null
        }
    }

    private fun bounded(value: String?, maximum: Int): String = value
        ?.takeIf { it.length <= maximum && it.none(Char::isISOControl) }
        ?.trim().orEmpty()

    private companion object {
        const val MOVIE = "MOVIE"
        const val SERIES = "SERIES"
        const val MAX_TRAILERS_TO_RESOLVE = 4
        const val MAX_TRAILERS = MAX_TRAILERS_TO_RESOLVE
        const val MAX_SCANNED_VIDEOS = 256
        const val MAX_NAME_CHARS = 240
        const val MAX_TRAILER_METADATA_CHARS = 64 * 1024
        const val MAX_PLAYABLE_LINKS_PER_VIDEO = 4
        const val MAX_TRAILER_RESULT_LINKS = 16
        const val MAX_SCANNED_STREAMS = 256
        const val MAX_STREAM_URL_CHARS = 16_384
        const val MAX_DIAGNOSTIC_STACK_FRAMES = 3
        const val MAX_DIAGNOSTIC_CLASS_CHARS = 120
        const val MAX_DIAGNOSTIC_METHOD_CHARS = 80
        const val MAX_DIAGNOSTIC_STACK_CHARS = 360
        val YOUTUBE_KEY = Regex("[A-Za-z0-9_-]{11}")
        val IMDB_ID = Regex("tt[0-9]{7,8}")
        val NEWPIPE_SETUP_LOCK = Any()
    }

    /** Keep the trailer downloader installed for NewPipe's complete synchronous extraction. */
    private fun loadTrailerStreamInfo(
        url: String,
        cancellation: TrailerCancellation,
        onStreamInfoStarting: () -> Unit,
    ): StreamInfo = synchronized(NEWPIPE_SETUP_LOCK) {
        val previousDownloader = NewPipe.getDownloader()
        val previousLocalization = NewPipe.getPreferredLocalization()
        val previousCountry = NewPipe.getPreferredContentCountry()
        val trailerDownloader = boundedNewPipeDownloader
        trailerDownloader.setDelegate(previousDownloader)
        try {
            initializeNewPipe(trailerDownloader, previousLocalization, previousCountry)
            val extractor = ServiceList.YouTube.getStreamExtractor(url)
            if (extractor.downloader !== trailerDownloader) {
                throw IOException("NewPipe did not retain Orbit's trailer downloader")
            }
            cancellation.ensureActive()
            onStreamInfoStarting()
            StreamInfo.getInfo(extractor)
        } finally {
            val currentDownloader = NewPipe.getDownloader()
            val currentLocalization = NewPipe.getPreferredLocalization()
            val currentCountry = NewPipe.getPreferredContentCountry()
            if (currentDownloader === trailerDownloader) {
                initializeNewPipe(previousDownloader, currentLocalization, currentCountry)
            } else {
                // A plugin replaced NewPipe during extraction. Preserve its global choice and
                // route any extractor that still captured Orbit's wrapper through that client.
                trailerDownloader.setDelegate(currentDownloader)
            }
        }
    }

    private fun initializeNewPipe(
        downloader: Downloader?,
        localization: org.schabi.newpipe.extractor.localization.Localization?,
        country: org.schabi.newpipe.extractor.localization.ContentCountry?,
    ) {
        when {
            localization != null && country != null -> NewPipe.init(downloader, localization, country)
            localization != null -> NewPipe.init(downloader, localization)
            else -> NewPipe.init(downloader)
        }
    }

    private fun <T> withNetworkCancellation(block: (TrailerCancellation) -> T): T {
        val cancellation = TrailerCancellation()
        if (!activeCancellation.compareAndSet(null, cancellation)) {
            cancellation.cancel()
            throw IOException("Another Orbit trailer network operation is active")
        }
        return try {
            block(cancellation)
        } finally {
            activeCancellation.compareAndSet(cancellation, null)
        }
    }
}

internal interface TmdbTrailerSource {
    fun find(imdbId: String, cancellation: TrailerCancellation): TmdbFindResponse
    fun load(id: Int, kind: String, cancellation: TrailerCancellation): TmdbTrailerResponse
}

internal data class TmdbFindResponse(val statusCode: Int, val body: FindResults?)

internal data class TmdbTrailerResponse(val statusCode: Int, val body: Videos?)

private fun logTmdbResponse(endpoint: String, statusCode: Int, successful: Boolean) {
    val outcome = if (successful) "TMDb endpoint=$endpoint status=$statusCode"
        else "TMDb request failed endpoint=$endpoint status=$statusCode"
    if (successful) Log.i(TRAILER_LOG_TAG, outcome) else Log.w(TRAILER_LOG_TAG, outcome)
}

private fun logTmdbFailure(endpoint: String, failure: Throwable) {
    val type = failure.javaClass.simpleName.take(80).ifBlank { "unknown" }
    Log.w(TRAILER_LOG_TAG, "TMDb request failed endpoint=$endpoint exception=$type")
}

private class RetrofitTmdbTrailerSource(private val tmdb: Tmdb) : TmdbTrailerSource {
    override fun find(imdbId: String, cancellation: TrailerCancellation): TmdbFindResponse {
        val endpoint = "find_by_imdb"
        val call: Call<FindResults> = tmdb.findService().find(
            imdbId, ExternalSource.IMDB_ID, "en-US")
        val activeCall = { call.cancel() }
        cancellation.attach(activeCall)
        val response = try {
            cancellation.ensureActive()
            call.execute()
        } catch (failure: Exception) {
            logTmdbFailure(endpoint, failure)
            throw failure
        } catch (failure: LinkageError) {
            logTmdbFailure(endpoint, failure)
            throw failure
        } finally {
            cancellation.detach(activeCall)
        }
        logTmdbResponse(endpoint, response.code(), response.isSuccessful)
        if (!response.isSuccessful) response.errorBody()?.close()
        return TmdbFindResponse(response.code(), if (response.isSuccessful) response.body() else null)
    }

    override fun load(id: Int, kind: String,
            cancellation: TrailerCancellation): TmdbTrailerResponse {
        val endpoint = if (kind == "MOVIE") "movie_videos" else "tv_videos"
        val call: Call<Videos> = if (kind == "MOVIE") {
            tmdb.moviesService().videos(id, "en-US")
        } else {
            tmdb.tvService().videos(id, "en-US")
        }
        val activeCall = { call.cancel() }
        cancellation.attach(activeCall)
        val response = try {
            cancellation.ensureActive()
            call.execute()
        } catch (failure: Exception) {
            logTmdbFailure(endpoint, failure)
            throw failure
        } catch (failure: LinkageError) {
            logTmdbFailure(endpoint, failure)
            throw failure
        } finally {
            cancellation.detach(activeCall)
        }
        logTmdbResponse(endpoint, response.code(), response.isSuccessful)
        if (!response.isSuccessful) response.errorBody()?.close()
        return TmdbTrailerResponse(response.code(), if (response.isSuccessful) response.body() else null)
    }
}

internal class TrailerCancellation {
    private val cancelled = AtomicBoolean(false)
    private val activeCall = AtomicReference<(() -> Unit)?>(null)

    fun cancel() {
        cancelled.set(true)
        activeCall.get()?.invoke()
    }

    @Throws(IOException::class)
    fun ensureActive() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) {
            throw IOException("Trailer network operation was cancelled")
        }
    }

    @Throws(IOException::class)
    fun attach(cancelCall: () -> Unit) {
        ensureActive()
        activeCall.set(cancelCall)
        if (cancelled.get()) {
            activeCall.compareAndSet(cancelCall, null)
            cancelCall()
            throw IOException("Trailer network operation was cancelled")
        }
    }

    fun detach(cancelCall: () -> Unit) {
        activeCall.compareAndSet(cancelCall, null)
    }
}

private data class TrailerNetworkBudget(
    val deadlineNanos: Long,
    val cancellation: TrailerCancellation,
    var requests: Int = 0,
    var bytes: Long = 0,
)

private object TrailerNetworkBudgetHolder {
    const val MAX_RESOLUTION_NANOS = 25_000_000_000L
    private val current = ThreadLocal<TrailerNetworkBudget?>()

    fun <T> withBudget(cancellation: TrailerCancellation, block: () -> T): T {
        val previous = current.get()
        current.set(TrailerNetworkBudget(
            System.nanoTime() + MAX_RESOLUTION_NANOS, cancellation))
        return try {
            block()
        } finally {
            if (previous == null) current.remove() else current.set(previous)
        }
    }

    fun budget(): TrailerNetworkBudget? = current.get()
}

/** A host-bounded NewPipe downloader used only after the viewer selects a trailer. */
private class OrbitTrailerNewPipeDownloader : Downloader() {
    @Volatile
    private var delegateDownloader: Downloader? = null

    private val client: OkHttpClient = MainActivityKt.getApp().baseClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .dns(PlaybackDnsPinning.newDns(false))
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override fun execute(request: Request): Response {
        val budget = TrailerNetworkBudgetHolder.budget()
        if (budget == null) {
            val delegate = delegateDownloader
                ?: throw IOException("NewPipe has no previous downloader to delegate to")
            if (delegate === this) throw IOException("NewPipe downloader delegation is recursive")
            return delegate.execute(request)
        }
        return executeTrailerRequest(request, budget)
    }

    fun setDelegate(downloader: Downloader?) {
        if (downloader !== this) delegateDownloader = downloader
    }

    private fun executeTrailerRequest(request: Request, budget: TrailerNetworkBudget): Response {
        val cancellation = budget.cancellation
        var currentUrl = safeYoutubeRequestUrl(request.url())
            ?: throw IOException("YouTube trailer request used an unsupported host")
        var method = request.httpMethod().uppercase(Locale.ROOT)
        var requestBody = request.dataToSend()
        var headers = boundedRequestHeaders(request.headers())
        var redirects = 0

        while (true) {
            cancellation.ensureActive()
            if (Thread.currentThread().isInterrupted) {
                throw IOException("YouTube trailer extraction was cancelled")
            }
            if (++budget.requests > MAX_REQUESTS || System.nanoTime() >= budget.deadlineNanos) {
                throw IOException("YouTube trailer extraction exceeded its request budget")
            }
            budget.bytes += requestBody?.size?.toLong() ?: 0L
            if (budget.bytes > MAX_TOTAL_RESPONSE_BYTES) {
                throw IOException("YouTube trailer traffic exceeded its size limit")
            }
            if ((requestBody?.size ?: 0) > MAX_REQUEST_BODY_BYTES) {
                throw IOException("YouTube trailer request body exceeded its size limit")
            }
            val body = requestBody?.toRequestBody(null)
            val builder = okhttp3.Request.Builder()
                .url(currentUrl.toASCIIString())
                .method(method, body)
                .header("User-Agent", USER_AGENT)
            appendRequestHeaders(builder, headers)
            val callTimeoutMs = ((budget.deadlineNanos - System.nanoTime()) / 1_000_000L)
                .takeIf { remaining -> remaining > 0L }
                ?.coerceAtMost(MAX_CALL_TIMEOUT_MS)
                ?: throw IOException("YouTube trailer extraction exceeded its time limit")
            val call = client.newBuilder().callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
                .build().newCall(builder.build())
            val cancelCall: () -> Unit = { call.cancel() }
            cancellation.attach(cancelCall)
            try {
                call.execute().use { response ->
                    if (response.code == 429) {
                        throw ReCaptchaException(
                            "YouTube requested a rate-limit challenge", currentUrl.toASCIIString())
                    }
                    val locationHeaders = response.headers.values("Location")
                    if (response.code in REDIRECT_STATUS_CODES && locationHeaders.isNotEmpty()) {
                        if (locationHeaders.size != 1 || redirects >= MAX_REDIRECTS) {
                            throw IOException("YouTube trailer redirect exceeded its safety limit")
                        }
                        val nextUrl = safeRedirectTarget(currentUrl, locationHeaders.single())
                            ?: throw IOException("YouTube trailer redirect used an unsupported host")
                        val nextMethod = redirectedMethod(response.code, method)
                        val dropBody = nextMethod != method || nextMethod == "GET" || nextMethod == "HEAD"
                        if (!sameOrigin(currentUrl, nextUrl)) {
                            headers = headers.filterKeys { !isSensitiveHeader(it) }
                        }
                        if (dropBody) {
                            requestBody = null
                            headers = headers.filterKeys { !isEntityHeader(it) }
                        }
                        method = nextMethod
                        currentUrl = nextUrl
                        redirects++
                        return@use
                    }
                    val responseBody = response.body
                    if (responseBody.contentLength() > MAX_RESPONSE_BYTES) {
                        throw IOException("YouTube trailer response exceeded its size limit")
                    }
                    val bytes = responseBody.byteStream().use { input ->
                        val output = ByteArrayOutputStream(minOf(MAX_RESPONSE_BYTES, 32 * 1024))
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            cancellation.ensureActive()
                            if (System.nanoTime() >= budget.deadlineNanos) {
                                throw IOException("YouTube trailer extraction exceeded its time limit")
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_RESPONSE_BYTES
                                || budget.bytes + total > MAX_TOTAL_RESPONSE_BYTES) {
                                throw IOException("YouTube trailer response exceeded its size limit")
                            }
                            output.write(buffer, 0, read)
                        }
                        total.toLong().also { budget.bytes += it }
                        output.toByteArray()
                    } ?: ByteArray(0)
                    return Response(
                        response.code,
                        response.message,
                        boundedResponseHeaders(response.headers.toMultimap()),
                        String(bytes, StandardCharsets.UTF_8),
                        currentUrl.toASCIIString(),
                    )
                }
            } finally {
                cancellation.detach(cancelCall)
            }
        }
    }

    private fun appendRequestHeaders(
        builder: okhttp3.Request.Builder,
        headers: Map<String, List<String>>,
    ) {
        for ((name, values) in headers) {
            values.forEach { value ->
                if (name.equals("User-Agent", ignoreCase = true)) builder.header(name, value)
                else builder.addHeader(name, value)
            }
        }
    }

    private fun boundedRequestHeaders(headers: Map<String, List<String>>): Map<String, List<String>> {
        if (headers.size > MAX_RESPONSE_HEADERS) {
            throw IOException("YouTube trailer request has too many headers")
        }
        val result = LinkedHashMap<String, List<String>>(headers.size)
        var retained = 0
        for ((name, values) in headers) {
            if (name.isEmpty() || name.length > 128 || name.any(Char::isISOControl)
                || values.size > MAX_HEADER_VALUES) {
                throw IOException("Invalid YouTube trailer request headers")
            }
            val safeValues = ArrayList<String>(values.size)
            for (value in values) {
                if (value.length > MAX_HEADER_VALUE_CHARS || value.any(Char::isISOControl)) {
                    throw IOException("Invalid YouTube trailer request headers")
                }
                retained += name.length + value.length
                if (retained > MAX_RESPONSE_HEADER_CHARS) {
                    throw IOException("YouTube trailer request headers exceed their limit")
                }
                safeValues += value
            }
            result[name] = safeValues
        }
        return result
    }

    private fun boundedResponseHeaders(
        headers: Map<String, List<String>>,
    ): Map<String, List<String>> {
        if (headers.size > MAX_RESPONSE_HEADERS) {
            throw IOException("YouTube trailer response has too many headers")
        }
        val result = LinkedHashMap<String, List<String>>(headers.size)
        var retained = 0
        for ((name, values) in headers) {
            if (name.length > 128 || values.size > MAX_HEADER_VALUES) {
                throw IOException("YouTube trailer response headers exceed their limit")
            }
            val safeValues = ArrayList<String>(values.size)
            for (value in values) {
                if (value.length > MAX_HEADER_VALUE_CHARS) {
                    throw IOException("YouTube trailer response headers exceed their limit")
                }
                retained += name.length + value.length
                if (retained > MAX_RESPONSE_HEADER_CHARS) {
                    throw IOException("YouTube trailer response headers exceed their limit")
                }
                safeValues += value
            }
            result[name] = safeValues
        }
        return result
    }

    private fun safeYoutubeRequestUrl(raw: String): URI? = try {
        if (raw.length > MAX_REQUEST_URL_CHARS) return null
        val uri = URI(raw)
        val host = uri.host?.lowercase() ?: return null
        val supportedHost = host == "youtube.com" || host.endsWith(".youtube.com")
            || host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")
            || host == "youtubei.googleapis.com" || host == "youtube.googleapis.com"
            || host == "googlevideo.com" || host.endsWith(".googlevideo.com")
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in listOf(-1, 443)
            || !supportedHost) null else uri
    } catch (_: Exception) {
        null
    }

    private fun safeRedirectTarget(current: URI, rawLocation: String): URI? {
        if (rawLocation.isBlank() || rawLocation.length > MAX_REQUEST_URL_CHARS
            || rawLocation.any(Char::isISOControl)) return null
        return try {
            val target = current.resolve(URI(rawLocation)).normalize()
            safeYoutubeRequestUrl(target.toASCIIString())
        } catch (_: Exception) {
            null
        }
    }

    private fun redirectedMethod(status: Int, method: String): String = when (status) {
        303 -> if (method == "HEAD") "HEAD" else "GET"
        301, 302 -> if (method == "POST") "GET" else method
        else -> method // 307/308 preserve method and body.
    }

    private fun sameOrigin(first: URI, second: URI): Boolean =
        first.scheme.equals(second.scheme, ignoreCase = true)
            && first.host.equals(second.host, ignoreCase = true)
            && effectivePort(first) == effectivePort(second)

    private fun effectivePort(uri: URI): Int = if (uri.port == -1) 443 else uri.port

    private fun isSensitiveHeader(name: String): Boolean =
        name.equals("Authorization", ignoreCase = true)
            || name.equals("Cookie", ignoreCase = true)
            || name.equals("Proxy-Authorization", ignoreCase = true)

    private fun isEntityHeader(name: String): Boolean =
        name.equals("Content-Type", ignoreCase = true)
            || name.equals("Content-Length", ignoreCase = true)
            || name.equals("Content-Encoding", ignoreCase = true)
            || name.equals("Transfer-Encoding", ignoreCase = true)

    private companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val MAX_CALL_TIMEOUT_MS = 8_000L
        const val MAX_REQUESTS = 20
        const val MAX_REDIRECTS = 5
        const val MAX_REQUEST_URL_CHARS = 8_192
        const val MAX_REQUEST_BODY_BYTES = 1 * 1024 * 1024
        const val MAX_RESPONSE_HEADERS = 64
        const val MAX_HEADER_VALUES = 16
        const val MAX_HEADER_VALUE_CHARS = 4_096
        const val MAX_RESPONSE_HEADER_CHARS = 16 * 1024
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        const val MAX_TOTAL_RESPONSE_BYTES = 12L * 1024L * 1024L
        val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
    }
}
