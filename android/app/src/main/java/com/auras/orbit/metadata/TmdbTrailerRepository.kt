package com.auras.orbit.metadata

import android.util.Log
import android.view.KeyEvent
import com.uwetrottmann.tmdb2.Tmdb
import com.uwetrottmann.tmdb2.entities.Videos
import com.uwetrottmann.tmdb2.enumerations.VideoType
import com.lagradost.cloudstream3.metaproviders.createOrbitTmdbClient
import retrofit2.Call
import java.io.IOException
import java.net.URI
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val TRAILER_LOG_TAG = "OrbitTmdbTrailer"

/** User-action-only TMDB trailer lookups. YouTube playback stays in Orbit's embedded player. */
class TmdbTrailerRepository internal constructor(
    private val source: TmdbTrailerSource,
    private val identityResolver: TmdbImdbIdentityResolver,
) {
    private val activeCancellation = AtomicReference<TrailerCancellation?>(null)

    @JvmOverloads
    constructor(tmdb: Tmdb = createOrbitTmdbClient()) : this(
        RetrofitTmdbTrailerSource(tmdb), TmdbImdbIdentityResolver(tmdb))

    constructor(identityResolver: TmdbImdbIdentityResolver) : this(
        RetrofitTmdbTrailerSource(createOrbitTmdbClient()), identityResolver)

    internal constructor(source: TmdbTrailerSource) : this(source, TmdbImdbIdentityResolver())

    /** Cancel only this repository's current TMDB metadata request. */
    fun cancelActiveResolution() {
        activeCancellation.get()?.cancel()
    }

    /** Load videos only for the caller's exact, already linked and typed TMDB ID. */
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
            val tmdbId = try {
                identityResolver.resolve(imdbId, kind, cancellation)
            } catch (_: TmdbImdbIdentityFailure) {
                return@withNetworkCancellation emptyList()
            } ?: return@withNetworkCancellation emptyList()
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
            val video = results[index] ?: continue
            val site: String? = video.site
            if (video.type != VideoType.TRAILER || !site.equals("YouTube", ignoreCase = true)) {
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
        val ranked = TmdbTrailerCandidateRanking.rank(accepted, REQUESTED_LANGUAGE, REQUESTED_COUNTRY)
            .take(MAX_TRAILERS)
        Log.i(TRAILER_LOG_TAG, "Validated trailer videos: ${ranked.size}")
        return Collections.unmodifiableList(ranked)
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

    private companion object {
        const val MOVIE = "MOVIE"
        const val SERIES = "SERIES"
        const val MAX_TRAILERS = 4
        const val MAX_SCANNED_VIDEOS = 256
        const val MAX_NAME_CHARS = 240
        const val MAX_TRAILER_METADATA_CHARS = 64 * 1024
        const val REQUESTED_LANGUAGE = "en"
        const val REQUESTED_COUNTRY = "US"
        val YOUTUBE_KEY = Regex("[A-Za-z0-9_-]{11}")
        val IMDB_ID = Regex("tt[0-9]{7,8}")
    }
}

/** Stable ranking from TMDB's available locale fields. Unmatched locales remain fallbacks. */
internal object TmdbTrailerCandidateRanking {
    fun rank(
        candidates: List<TmdbTrailerVideo>,
        language: String,
        country: String,
    ): List<TmdbTrailerVideo> {
        val normalizedLanguage = normalize(language)
        val normalizedCountry = normalize(country)
        return candidates.withIndex()
            .sortedWith(compareBy<IndexedValue<TmdbTrailerVideo>>(
                { localeRank(it.value, normalizedLanguage, normalizedCountry) },
                { it.index },
            ))
            .map { it.value }
    }

    private fun localeRank(video: TmdbTrailerVideo, language: String, country: String): Int {
        val videoLanguage = normalize(video.languageCode)
        val videoCountry = normalize(video.countryCode)
        return when {
            videoLanguage == language && videoCountry == country -> 0
            videoLanguage == language -> 1
            videoCountry == country -> 2
            videoLanguage.isEmpty() && videoCountry.isEmpty() -> 3
            else -> 4
        }
    }

    private fun normalize(value: String?): String = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
}

/** Builds the official YouTube IFrame player document using only validated video IDs. */
const val YOUTUBE_TRAILER_PAGE_BASE_ORIGIN = "https://www.youtube-nocookie.com/"
private val YOUTUBE_TRAILER_KEY = Regex("[A-Za-z0-9_-]{11}")
private val YOUTUBE_TRAILER_HOSTS = setOf(
    "youtube.com",
    "www.youtube.com",
    "m.youtube.com",
    "youtube-nocookie.com",
    "www.youtube-nocookie.com",
)
private const val MAX_YOUTUBE_TRAILER_NAVIGATION_URL_CHARS = 2048

enum class YouTubeTrailerCommand(val jsName: String, val feedbackMessage: String) {
    SEEK_BACKWARD("seekBackward", "Rewinding 10 seconds"),
    SEEK_FORWARD("seekForward", "Forward 10 seconds"),
    TOGGLE("toggle", "Play / pause"),
    PLAY("play", "Playing"),
    PAUSE("pause", "Paused"),
}

fun createYouTubeTrailerCommandScript(command: YouTubeTrailerCommand): String =
    "window.orbitTrailerCommand('${command.jsName}')"

fun youtubeTrailerCommandForKeyCode(keyCode: Int): YouTubeTrailerCommand? = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND ->
        YouTubeTrailerCommand.SEEK_BACKWARD
    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
        YouTubeTrailerCommand.SEEK_FORWARD
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> YouTubeTrailerCommand.TOGGLE
    KeyEvent.KEYCODE_MEDIA_PLAY -> YouTubeTrailerCommand.PLAY
    KeyEvent.KEYCODE_MEDIA_PAUSE -> YouTubeTrailerCommand.PAUSE
    else -> null
}

fun createYouTubeTrailerEmbedHtml(videos: List<TmdbTrailerVideo>): String {
    val ids = videos.asSequence()
        .mapNotNull { video -> video.key.takeIf(YOUTUBE_TRAILER_KEY::matches) }
        .distinct()
        .take(4)
        .toList()
    if (ids.isEmpty()) return unavailableDocument()
    val idsLiteral = ids.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
    return """
            <!doctype html>
            <html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>
              html, body, #player { width:100%; height:100%; margin:0; background:#050709; }
              #unavailable { display:none; position:absolute; inset:0; color:#f3f4f1;
                background:#050709; align-items:center; justify-content:center;
                text-align:center; font:24px sans-serif; }
            </style></head><body>
            <div id="player"></div>
            <div id="unavailable" role="status" aria-live="polite">Trailer unavailable. Press Back to return.</div>
            <script>
              const trailerIds = $idsLiteral;
              let trailerIndex = 0;
              let trailerPlayer = null;
              let trailerPlayerReady = false;
              let trailerUnavailable = false;
              let candidateFallbackPending = false;
              let playerStartupTimeout = null;
              let candidateTimeout = null;
              const pendingTrailerCommands = [];
              function clearPlayerStartupTimeout() {
                if (playerStartupTimeout !== null) window.clearTimeout(playerStartupTimeout);
                playerStartupTimeout = null;
              }
              function clearCandidateTimeout() {
                if (candidateTimeout !== null) window.clearTimeout(candidateTimeout);
                candidateTimeout = null;
              }
              function showUnavailable() {
                if (trailerUnavailable) return;
                trailerUnavailable = true;
                clearPlayerStartupTimeout();
                clearCandidateTimeout();
                candidateFallbackPending = false;
                pendingTrailerCommands.length = 0;
                if (trailerPlayer && trailerPlayerReady) {
                  try { trailerPlayer.stopVideo(); } catch (ignored) {}
                }
                trailerPlayerReady = false;
                const player = document.getElementById('player');
                if (player) player.style.display = 'none';
                const message = document.getElementById('unavailable');
                if (message) message.style.display = 'flex';
              }
              function armCandidateTimeout() {
                if (trailerUnavailable) return;
                clearCandidateTimeout();
                candidateTimeout = window.setTimeout(tryNextCandidate, 20000);
              }
              function onPlayerStartupTimeout() {
                clearPlayerStartupTimeout();
                if (!trailerUnavailable && !trailerPlayerReady) showUnavailable();
              }
              function armPlayerStartupTimeout() {
                if (trailerUnavailable) return;
                clearPlayerStartupTimeout();
                playerStartupTimeout = window.setTimeout(onPlayerStartupTimeout, 20000);
              }
              function tryNextCandidate() {
                if (trailerUnavailable) return;
                clearCandidateTimeout();
                if (!trailerPlayerReady) {
                  candidateFallbackPending = true;
                  return;
                }
                candidateFallbackPending = false;
                trailerIndex += 1;
                if (trailerIndex < trailerIds.length) {
                  trailerPlayer.loadVideoById(trailerIds[trailerIndex]);
                  armCandidateTimeout();
                } else {
                  showUnavailable();
                }
              }
              function onPlayerReady(event) {
                if (trailerUnavailable) return;
                clearPlayerStartupTimeout();
                trailerPlayerReady = true;
                if (candidateFallbackPending) {
                  candidateFallbackPending = false;
                  tryNextCandidate();
                } else {
                  armCandidateTimeout();
                  event.target.playVideo();
                }
                while (pendingTrailerCommands.length > 0) {
                  runTrailerCommand(pendingTrailerCommands.shift());
                }
              }
              function onPlayerStateChange(event) {
                if (trailerUnavailable) return;
                if (event.data === 1) clearCandidateTimeout();
                else if (event.data === 3) armCandidateTimeout();
                else if (event.data === 5 && candidateTimeout === null) armCandidateTimeout();
                else if (event.data === 2) clearCandidateTimeout();
              }
              function onPlayerError(event) {
                if (trailerUnavailable) return;
                tryNextCandidate();
              }
              function runTrailerCommand(command) {
                if (trailerUnavailable || !trailerPlayer || !trailerPlayerReady) return;
                if (command === 'seekBackward' || command === 'seekForward') {
                  const delta = command === 'seekBackward' ? -10 : 10;
                  const target = Math.max(0, trailerPlayer.getCurrentTime() + delta);
                  trailerPlayer.seekTo(target, true);
                } else if (command === 'play') {
                  trailerPlayer.playVideo();
                } else if (command === 'pause') {
                  trailerPlayer.pauseVideo();
                } else if (command === 'toggle') {
                  if (trailerPlayer.getPlayerState() === 1) trailerPlayer.pauseVideo();
                  else trailerPlayer.playVideo();
                }
              }
              window.orbitTrailerCommand = function(command) {
                if (trailerUnavailable) return;
                if (!trailerPlayerReady) {
                  if (pendingTrailerCommands.length < 8) pendingTrailerCommands.push(command);
                  return;
                }
                runTrailerCommand(command);
              }
              function onYouTubeIframeAPIReady() {
                if (trailerUnavailable) return;
                clearPlayerStartupTimeout();
                trailerPlayer = new YT.Player('player', {
                  width:'100%', height:'100%', host:'https://www.youtube-nocookie.com',
                  videoId:trailerIds[0],
                  playerVars:{controls:0, fs:0, disablekb:1, playsinline:1, rel:0,
                    origin:'https://www.youtube-nocookie.com'},
                  events:{onReady:onPlayerReady, onError:onPlayerError,
                    onStateChange:onPlayerStateChange}
                });
                armPlayerStartupTimeout();
              }
              armPlayerStartupTimeout();
            </script>
            <script src="https://www.youtube.com/iframe_api" onerror="showUnavailable()"></script>
            </body></html>
        """.trimIndent()
}

fun isAllowedYouTubeTrailerMainFrameNavigation(rawUrl: String?): Boolean {
    if (rawUrl.isNullOrBlank() || rawUrl.length > MAX_YOUTUBE_TRAILER_NAVIGATION_URL_CHARS
        || rawUrl.any(Char::isISOControl)) return false
    return try {
        val uri = URI(rawUrl)
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        uri.scheme.equals("https", ignoreCase = true)
            && uri.rawUserInfo == null
            && uri.port in listOf(-1, 443)
            && host in YOUTUBE_TRAILER_HOSTS
    } catch (_: Exception) {
        false
    }
}

private fun unavailableDocument(): String = """
        <!doctype html><html><body style="margin:0;background:#050709;color:#f3f4f1;
          display:flex;align-items:center;justify-content:center;height:100vh;
          font:24px sans-serif;text-align:center">
          Trailer unavailable. Press Back to return.
        </body></html>
    """.trimIndent()

internal interface TmdbTrailerSource {
    fun load(id: Int, kind: String, cancellation: TrailerCancellation): TmdbTrailerResponse
}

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

internal class TrailerCancellation : TmdbLookupCancellation {
    private val cancelled = AtomicBoolean(false)
    private val activeCall = AtomicReference<(() -> Unit)?>(null)

    fun cancel() {
        cancelled.set(true)
        activeCall.get()?.invoke()
    }

    @Throws(IOException::class)
    override fun ensureActive() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) {
            throw IOException("Trailer network operation was cancelled")
        }
    }

    @Throws(IOException::class)
    override fun attach(cancelCall: () -> Unit) {
        ensureActive()
        activeCall.set(cancelCall)
        if (cancelled.get()) {
            activeCall.compareAndSet(cancelCall, null)
            cancelCall()
            throw IOException("Trailer network operation was cancelled")
        }
    }

    override fun detach(cancelCall: () -> Unit) {
        activeCall.compareAndSet(cancelCall, null)
    }
}
