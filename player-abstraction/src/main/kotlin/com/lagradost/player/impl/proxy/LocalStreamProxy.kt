package com.lagradost.player.impl.proxy

import com.lagradost.cloudstream3.app
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.net.readBoundedBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A synchronized access-order cache whose aggregate payload size and entry age are bounded. */
internal class BoundedTtlByteArrayCache<K : Any>(
    private val maxBytes: Long,
    private val ttlMillis: Long,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Entry(val data: ByteArray, val timestamp: Long)

    private val entries = java.util.LinkedHashMap<K, Entry>(16, 0.75f, true)
    private var cachedBytes = 0L

    @Synchronized
    fun get(key: K): ByteArray? {
        removeExpired(nowMillis())
        return entries[key]?.data
    }

    @Synchronized
    fun put(key: K, data: ByteArray) {
        val now = nowMillis()
        removeExpired(now)
        remove(key)
        if (maxBytes <= 0 || data.isEmpty() || data.size.toLong() > maxBytes) return

        entries[key] = Entry(data, now)
        cachedBytes += data.size
        while (cachedBytes > maxBytes) {
            val iterator = entries.entries.iterator()
            val eldest = iterator.next()
            cachedBytes -= eldest.value.data.size
            iterator.remove()
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        cachedBytes = 0L
    }

    @Synchronized
    fun size(): Int {
        removeExpired(nowMillis())
        return entries.size
    }

    @Synchronized
    fun byteSize(): Long {
        removeExpired(nowMillis())
        return cachedBytes
    }

    private fun removeExpired(now: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (now - entry.timestamp >= ttlMillis) {
                cachedBytes -= entry.data.size
                iterator.remove()
            }
        }
    }

    private fun remove(key: K) {
        entries.remove(key)?.let { cachedBytes -= it.data.size }
    }
}

internal data class ForbiddenRequestKey(val url: String, val range: String?)

/** Short-lived, session-local suppression of repeatedly denied upstream requests. */
internal class ForbiddenUrlCache(
    private val ttlMillis: Long = 30_000,
    private val maxEntries: Int = 256,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val entries = LinkedHashMap<ForbiddenRequestKey, Long>(16, 0.75f, true)

    @Synchronized fun contains(url: ForbiddenRequestKey): Boolean {
        val expires = entries[url] ?: return false
        if (nowMillis() >= expires) {
            entries.remove(url)
            return false
        }
        return true
    }

    /** Returns true only for the first denial in the current interval. */
    @Synchronized fun record(url: ForbiddenRequestKey): Boolean {
        if (contains(url)) return false
        if (maxEntries <= 0 || ttlMillis <= 0) return false
        entries[url] = nowMillis() + ttlMillis
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
        return true
    }
}
private val ProxyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    // Converting callbacks to coroutines is always a nightmare. If OkHttp hangs here, good luck debugging it.
    continuation.invokeOnCancellation {
        try {
            cancel()
        } catch (ex: Throwable) {
            com.lagradost.common.logging.AppLogger.w("Proxy:LocalStream", "Failed to cancel OkHttp call: ${ex.message}", ex)
        }
    }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            if (continuation.isCancelled) {
                response.body.close()
                return
            }
            try {
                // Resume with onCancellation block to prevent leaks if cancelled during dispatch
                continuation.resume(response) { _, cancelledResponse, _ ->
                    cancelledResponse.body.close()
                }
            } catch (e: Exception) {
                com.lagradost.common.logging.AppLogger.e("Proxy:LocalStream", "Error resuming coroutine onResponse: ${e.message}", e)
                response.body.close()
            }
        }
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isCancelled) return
            try {
                continuation.resumeWithException(e)
            } catch (ignored: Exception) {
                com.lagradost.common.logging.AppLogger.e("Proxy:LocalStream", "Error resuming coroutine onFailure: ${ignored.message}", ignored)
            }
        }
    })
}

object LocalStreamProxy {
    var tracksListener: ProxyTracksListener? = LocalStreamProxyState
    private var server: io.ktor.server.engine.EmbeddedServer<*, *>? = null
    var port: Int = 0
        private set

    data class MpdCacheEntry(val content: String, val timestamp: Long)

    data class ProxySession(
        val headers: Map<String, String>,
        val masterCache: java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<ByteArray>> = java.util.concurrent.ConcurrentHashMap(),
        val mpdCache: java.util.concurrent.ConcurrentHashMap<String, MpdCacheEntry> = java.util.concurrent.ConcurrentHashMap(),
        val interceptor: okhttp3.Interceptor? = null,
    ) {
        internal val forbiddenUrls = ForbiddenUrlCache()
    }

    // Torrent capabilities expose exactly one loopback media URL. They never share
    // the generic URL-controlled proxy or its provider cookies/interceptors.
    private class TorrentRelay(val url: String, val authorization: String) {
        private val calls = mutableSetOf<okhttp3.Call>()
        private var revoked = false

        @Synchronized fun attach(call: okhttp3.Call): Boolean {
            if (revoked) return false
            calls.add(call)
            return true
        }

        @Synchronized fun detach(call: okhttp3.Call) {
            calls.remove(call)
        }

        @Synchronized fun revoke() {
            revoked = true
            calls.forEach { it.cancel() }
            calls.clear()
        }
    }
    private val torrentRelays = java.util.concurrent.ConcurrentHashMap<String, TorrentRelay>()
    private val torrentClient = okhttp3.OkHttpClient.Builder()
        .proxy(java.net.Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    fun registerTorrentRelay(url: String, authorization: String): String {
        val parsed = requireNotNull(url.toHttpUrlOrNull())
        require(
            parsed.scheme == "http" && parsed.host == "127.0.0.1" &&
                parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.fragment == null &&
                parsed.encodedPath == "/stream" && parsed.port in 1024..65535,
        )
        require(authorization.startsWith("Basic ") && authorization.length <= 256)
        check(port > 0) { "Local stream proxy is not running" }
        val id = UUID.randomUUID().toString()
        torrentRelays[id] = TorrentRelay(parsed.toString(), authorization)
        return id
    }

    fun torrentRelayUrl(id: String): String {
        require(torrentRelays.containsKey(id)) { "Torrent relay is unavailable" }
        return "http://127.0.0.1:$port/torrent/$id"
    }

    private suspend fun handleTorrentRelay(call: io.ktor.server.application.ApplicationCall) {
        val relay = torrentRelays[call.parameters["id"].orEmpty()]
        if (relay == null) {
            call.respond(HttpStatusCode.NotFound)
            return
        }
        val request = okhttp3.Request.Builder().url(relay.url)
            .header("Authorization", relay.authorization)
            .header("Accept-Encoding", "identity")
        call.request.headers["Range"]?.let { request.header("Range", it) }
        val upstream = torrentClient.newCall(request.build())
        if (!relay.attach(upstream)) {
            call.respond(HttpStatusCode.NotFound)
            return
        }
        try {
            upstream.await().use { response ->
                if (response.code !in setOf(200, 206, 416)) {
                    call.respond(HttpStatusCode.BadGateway)
                    return
                }
                response.header("Content-Range")?.let { call.response.header("Content-Range", it) }
                response.header("Accept-Ranges")?.let { call.response.header("Accept-Ranges", it) }
                call.response.header("Cache-Control", "no-store")
                val body = response.body
                val contentType = response.header("Content-Type")?.let {
                    runCatching { ContentType.parse(it) }.getOrNull()
                } ?: ContentType.Application.OctetStream
                call.respondBytesWriter(
                    contentType = contentType,
                    status = HttpStatusCode.fromValue(response.code),
                    contentLength = body.contentLength().takeIf { it >= 0 },
                ) {
                    withContext(Dispatchers.IO) {
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                writeFully(buffer, 0, n)
                            }
                        }
                    }
                }
            }
        } finally {
            upstream.cancel()
            relay.detach(upstream)
        }
    }

    private const val INIT_CACHE_TTL_MS = 600_000L // 10 minutes
    private const val MAX_INIT_CACHE_BYTES = 128L * 1024 * 1024

    // Raw and cleaned init data share a bounded cache so their combined footprint is capped.
    private enum class InitSegmentKind { RAW, CLEANED }
    private data class InitSegmentCacheKey(val sessionId: String, val url: String, val kind: InitSegmentKind)
    private val initSegmentCache = BoundedTtlByteArrayCache<InitSegmentCacheKey>(
        maxBytes = MAX_INIT_CACHE_BYTES,
        ttlMillis = INIT_CACHE_TTL_MS,
    )
    private const val MAX_ENCODED_PROXY_URL_LENGTH = 65_536

    // Decrypted media segment cache (60 seconds TTL, 150 entries max)
    data class SegmentCacheEntry(val data: ByteArray, val timestamp: Long)
    private val decryptedSegmentCache = java.util.concurrent.ConcurrentHashMap<String, SegmentCacheEntry>()
    private const val SEGMENT_CACHE_TTL_MS = 60_000L
    private const val MAX_SEGMENT_CACHE_SIZE = 150

    // Prefetching scope and tracker
    private val prefetchScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob(),
    )
    private val prefetchingUrls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun cleanupSegmentCache() {
        val now = System.currentTimeMillis()
        decryptedSegmentCache.entries.removeIf { now - it.value.timestamp > SEGMENT_CACHE_TTL_MS }
        if (decryptedSegmentCache.size > MAX_SEGMENT_CACHE_SIZE) {
            val oldest = decryptedSegmentCache.entries.sortedBy { it.value.timestamp }
                .take(decryptedSegmentCache.size - MAX_SEGMENT_CACHE_SIZE / 2)
            oldest.forEach { decryptedSegmentCache.remove(it.key) }
        }
    }

    // Capped LRU cache to prevent memory leaks from abandoned video sessions
    private val sessions = java.util.Collections.synchronizedMap(
        object : java.util.LinkedHashMap<String, ProxySession>(100, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, ProxySession>): Boolean {
                return size > 100
            }
        },
    )

    private val proxyClient by lazy {
        app.baseClient.newBuilder()
            .fastFallback(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
            .connectionPool(okhttp3.ConnectionPool(128, 300, java.util.concurrent.TimeUnit.SECONDS))
            .dispatcher(
                okhttp3.Dispatcher().apply {
                    maxRequests = 256
                    // Video chunking hits the same CDN host repeatedly, requiring paced parallel limits
                    maxRequestsPerHost = 32
                },
            )
            .addNetworkInterceptor(CrossOriginRedirectHeaderInterceptor())
            .apply {
                interceptors().removeAll {
                    it.javaClass.simpleName == "RateLimitInterceptor" ||
                        it.javaClass.simpleName == "DevNetworkInterceptor"
                }
            }
            .build()
    }

    private fun getClientForSession(session: ProxySession?): okhttp3.OkHttpClient {
        val interceptor = session?.interceptor ?: return proxyClient
        return proxyClient.newBuilder().addInterceptor(interceptor).build()
    }

    private val imageProxyClient by lazy {
        val cacheDir = java.io.File(com.lagradost.common.platform.PlatformPaths.appDataDir, "image_cache_http").also { it.mkdirs() }
        app.baseClient.newBuilder()
            .fastFallback(true)
            .dns(ImageProxyDns(app.baseClient.dns))
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .cache(okhttp3.Cache(cacheDir, 256L * 1024 * 1024))
            .addNetworkInterceptor(CrossOriginRedirectHeaderInterceptor())
            .apply {
                interceptors().removeAll {
                    it.javaClass.simpleName == "RateLimitInterceptor" ||
                        it.javaClass.simpleName == "DevNetworkInterceptor"
                }
            }
            .build()
    }

    fun start() {
        if (server != null) return
        auxiliaryCapability = UUID.randomUUID().toString()
        val s = embeddedServer(Netty, port = 0, host = "127.0.0.1") {
            routing {
                get("/torrent/{id}") { handleTorrentRelay(call) }
                get("/proxy") {
                    handleRequest(call)
                }
                get("/proxy/{tail...}") {
                    handleRequest(call)
                }
                get("/image") {
                    if (call.request.queryParameters["cap"] != auxiliaryCapability) {
                        call.respond(HttpStatusCode.Forbidden)
                        return@get
                    }
                    handleImageRequest(call)
                }
                get("/trailer") {
                    if (call.request.queryParameters["cap"] != auxiliaryCapability) {
                        call.respond(HttpStatusCode.Forbidden)
                        return@get
                    }
                    val id = call.request.queryParameters["id"] ?: ""
                    val u = call.request.queryParameters["u"] ?: ""
                    if (id.isNotBlank() && !id.matches(Regex("[A-Za-z0-9_-]{11}"))) {
                        call.respond(HttpStatusCode.BadRequest)
                        return@get
                    }
                    if (id.isBlank() && !u.startsWith("https://", ignoreCase = true) &&
                        !u.startsWith("http://", ignoreCase = true)
                    ) {
                        call.respond(HttpStatusCode.BadRequest)
                        return@get
                    }
                    val escapedUrl = u.replace("&", "&amp;")
                        .replace("\"", "&quot;")
                        .replace("'", "&#39;")
                        .replace("<", "&lt;")
                        .replace(">", "&gt;")
                    val html = if (id.isNotBlank()) {
                        """
                        <!DOCTYPE html>
                        <html>
                        <head>
                            <meta charset="utf-8">
                            <meta name="viewport" content="width=device-width, initial-scale=1.0">
                            <meta name="referrer" content="strict-origin-when-cross-origin">
                            <style>
                                * { margin: 0; padding: 0; box-sizing: border-box; }
                                html, body { width: 100%; height: 100%; background: #000; overflow: hidden; }
                                iframe { width: 100%; height: 100%; border: none; background: #000; }
                            </style>
                        </head>
                        <body style="background: #000;">
                            <iframe
                                src="https://www.youtube-nocookie.com/embed/$id?autoplay=1&mute=1&playsinline=1&rel=0&modestbranding=1&fs=1"
                                style="background: #000;"
                                allowtransparency="true"
                                allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; web-share; fullscreen"
                                allowfullscreen="true"
                                referrerpolicy="strict-origin-when-cross-origin">
                            </iframe>
                            <script>
                                document.addEventListener('DOMContentLoaded', function() {
                                    if (window.chrome && window.chrome.webview) {
                                        window.chrome.webview.postMessage(JSON.stringify({ type: 'ui_ready' }));
                                    }
                                });
                                window.addEventListener('keydown', function(e) {
                                    if (e.key === 'Escape') {
                                        if (window.chrome && window.chrome.webview) {
                                            window.chrome.webview.postMessage(JSON.stringify({ type: 'close' }));
                                        }
                                    }
                                });
                            </script>
                        </body>
                        </html>
                        """.trimIndent()
                    } else {
                        """
                        <!DOCTYPE html>
                        <html>
                        <head>
                            <meta charset="utf-8">
                            <meta name="viewport" content="width=device-width, initial-scale=1.0">
                            <style>
                                * { margin: 0; padding: 0; box-sizing: border-box; }
                                html, body { width: 100%; height: 100%; background: #000; overflow: hidden; display: flex; align-items: center; justify-content: center; }
                                video { width: 100%; height: 100%; object-fit: contain; background: #000; }
                            </style>
                        </head>
                        <body style="background: #000;">
                            <video src="$escapedUrl" autoplay muted controls playsinline style="background: #000;"></video>
                            <script>
                                document.addEventListener('DOMContentLoaded', function() {
                                    if (window.chrome && window.chrome.webview) {
                                        window.chrome.webview.postMessage(JSON.stringify({ type: 'ui_ready' }));
                                    }
                                });
                                window.addEventListener('keydown', function(e) {
                                    if (e.key === 'Escape') {
                                        if (window.chrome && window.chrome.webview) {
                                            window.chrome.webview.postMessage(JSON.stringify({ type: 'close' }));
                                        }
                                    }
                                });
                            </script>
                        </body>
                        </html>
                        """.trimIndent()
                    }
                    call.respondText(html, ContentType.Text.Html)
                }
            }
        }
        s.engineConfig.requestReadTimeoutSeconds = 0
        s.engineConfig.responseWriteTimeoutSeconds = 120
        s.engineConfig.tcpKeepAlive = true
        server = s.start(wait = false)

        port = kotlinx.coroutines.runBlocking {
            server?.engine?.resolvedConnectors()?.firstOrNull()?.port ?: 0
        }
        AppLogger.i("Proxy:LocalStream", "LocalStreamProxy started on port $port")
    }

    fun stop() {
        auxiliaryCapability = UUID.randomUUID().toString()
        server?.stop(1000, 2000)
        server = null
        sessions.clear()
        torrentRelays.values.forEach { it.revoke() }
        torrentRelays.clear()
        initSegmentCache.clear()
    }

    fun registerSession(headers: Map<String, String>, interceptor: okhttp3.Interceptor? = null): String {
        val sessionId = UUID.randomUUID().toString()
        sessions[sessionId] = ProxySession(headers = headers.toMap(), interceptor = interceptor)

        // Clear previous session tracks to prevent ghost subtitles from showing in the UI for the new stream
        LocalStreamProxyState.reset()

        return sessionId
    }

    /** Revoke a playback capability and discard its session-scoped playlist caches. */
    fun unregisterSession(sessionId: String): Boolean {
        val torrent = torrentRelays.remove(sessionId)
        torrent?.revoke()
        return sessions.remove(sessionId) != null || torrent != null
    }

    fun buildProxyUrl(sessionId: String, url: String, action: String? = null, clearKey: String? = null): String {
        val encodedUrl = Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray(Charsets.UTF_8))
        var proxy = "http://127.0.0.1:$port/proxy?s=$sessionId&u=$encodedUrl"
        if (action != null) proxy += "&action=$action"
        if (clearKey != null) proxy += "&ck=$clearKey"
        return proxy
    }

    fun buildImageUrl(url: String): String {
        val encodedUrl = Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray(Charsets.UTF_8))
        return "http://127.0.0.1:$port/image?cap=$auxiliaryCapability&u=$encodedUrl"
    }

    @Volatile private var auxiliaryCapability = UUID.randomUUID().toString()

    fun buildTrailerUrl(id: String? = null, url: String? = null): String {
        val query = if (id != null) {
            "id=${java.net.URLEncoder.encode(id, "UTF-8")}"
        } else {
            "u=${java.net.URLEncoder.encode(url.orEmpty(), "UTF-8")}"
        }
        return "http://127.0.0.1:$port/trailer?cap=$auxiliaryCapability&$query"
    }

    fun prefetchM3u8(sessionId: String, url: String) {
        val session = sessions[sessionId] ?: return
        if (session.masterCache.containsKey(url)) return

        val deferred = ProxyScope.async(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val requestBuilder = okhttp3.Request.Builder().url(url).cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                val mergedHeaders = session.headers.toMutableMap()
                val keysToRemove = mergedHeaders.keys.filter {
                    it.equals("Host", ignoreCase = true)
                }
                keysToRemove.forEach { mergedHeaders.remove(it) }
                if (mergedHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    mergedHeaders["User-Agent"] = com.lagradost.cloudstream3.USER_AGENT
                }
                mergedHeaders.forEach { (k, v) -> requestBuilder.header(k, v) }

                var response: okhttp3.Response? = null
                var lastError: Exception? = null
                val client = getClientForSession(session)
                for (attempt in 1..4) {
                    try {
                        response = client.newCall(requestBuilder.build()).await()
                        if (response.isSuccessful || response.code in 400..499) break
                    } catch (e: Exception) {
                        lastError = e
                    }
                    if (attempt < 4) {
                        response?.body?.close()
                        kotlinx.coroutines.delay(200L * attempt)
                    }
                }

                if (response == null || !response.isSuccessful) {
                    val code = response?.code
                    response?.body?.close()
                    throw Exception("Prefetch HTTP failed. Code: $code Error: ${lastError?.message}")
                }

                val m3u8Content = response.body.use { it.byteStream().readBoundedBytes(4 * 1024 * 1024).toString(Charsets.UTF_8) }
                val finalUrl = response.request.url.toString()
                response.body.close()

                val rewritten = HlsRewriter.rewriteM3u8(m3u8Content, finalUrl, sessionId, tracksListener)
                rewritten.toByteArray(Charsets.UTF_8)
            } catch (e: Exception) {
                AppLogger.w("Proxy:LocalStream", "Playlist prefetch failed")
                ByteArray(0)
            }
        }
        // Immediately store in masterCache to prevent race conditions when MPV requests it right away.
        // If after analysis we find it is not a master playlist, we remove it.
        session.masterCache[url] = deferred
        ProxyScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val bytes = deferred.await()
                val content = String(bytes, Charsets.UTF_8)
                if (!content.contains("#EXT-X-STREAM-INF")) {
                    // Media playlist — do NOT keep in masterCache, let handleRequest fetch fresh on subsequent refreshes
                    session.masterCache.remove(url)
                }
            } catch (e: Exception) {
                session.masterCache.remove(url)
                com.lagradost.common.logging.AppLogger.w("Proxy:LocalStream", "Error analyzing prefetch payload for caching: ${e.message}", e)
            }
        }
    }

    private suspend fun handleImageRequest(call: io.ktor.server.application.ApplicationCall) {
        try {
            val encodedUrl = call.request.queryParameters["u"]
            if (encodedUrl == null) {
                call.respond(io.ktor.http.HttpStatusCode.NotFound)
                return
            }
            val parsedUrl = ImageProxyUrlPolicy.parse(
                String(java.util.Base64.getUrlDecoder().decode(encodedUrl), Charsets.UTF_8),
            )
            if (parsedUrl == null) {
                call.respond(HttpStatusCode.BadRequest)
                return
            }
            val url = parsedUrl.toString()

            val requestBuilder = okhttp3.Request.Builder().url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                .header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")

            val host = parsedUrl.host.lowercase(java.util.Locale.ROOT)
            val isThirdPartyCdn = setOf(
                "image.tmdb.org",
                "anilist.co",
                "kitsu.app",
                "kitsu.io",
                "fanart.tv",
                "imgur.com",
            ).any { host == it || host.endsWith(".$it") }

            if (!isThirdPartyCdn) {
                requestBuilder.header("Referer", "${parsedUrl.scheme}://${parsedUrl.host}/")
            }

            val response = imageProxyClient.newCall(requestBuilder.build()).await()
            if (!response.isSuccessful) {
                response.body.close()
                call.respond(io.ktor.http.HttpStatusCode.fromValue(response.code))
                return
            }
            val contentType = response.header("Content-Type") ?: "image/jpeg"
            if (!ImageProxyResponsePolicy.accepts(contentType, response.body.contentLength())) {
                response.close()
                call.respond(HttpStatusCode.BadRequest)
                return
            }
            val bytes = response.use { ImageProxyResponsePolicy.readBounded(it.body.byteStream()) }
            if (!ImageProxyResponsePolicy.isWithinLimit(bytes)) {
                call.respond(HttpStatusCode.BadRequest)
                return
            }
            call.respondBytes(bytes, io.ktor.http.ContentType.parse(contentType), io.ktor.http.HttpStatusCode.fromValue(response.code))
        } catch (e: BlockedImageHostException) {
            call.respond(HttpStatusCode.Forbidden)
        } catch (e: Exception) {
            com.lagradost.common.logging.AppLogger.e("Proxy:LocalStream", "Image proxy failed", e)
            call.respond(io.ktor.http.HttpStatusCode.InternalServerError)
        }
    }

    private suspend fun handleRequest(call: io.ktor.server.application.ApplicationCall) {
        try {
            val sessionId = call.request.queryParameters["s"]
            val encodedUrl = call.request.queryParameters["u"]
            val isFlatVtt = call.request.queryParameters["flatvtt"] == "true"
            val action = call.request.queryParameters["action"]
            val rep = call.request.queryParameters["rep"]
            val clearKey = call.request.queryParameters["ck"]
            val kid = call.request.queryParameters["kid"]
            val k = call.request.queryParameters["k"]
            val encodedInit = call.request.queryParameters["init"]
            val initUrl = encodedInit?.let {
                try {
                    String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8)
                } catch (_: Exception) {
                    null
                }
            }

            if (sessionId.isNullOrBlank() || encodedUrl.isNullOrBlank() || encodedUrl.length > MAX_ENCODED_PROXY_URL_LENGTH) {
                call.respond(HttpStatusCode.BadRequest)
                return
            }

            val session = sessions[sessionId]
            if (session == null) {
                call.respond(HttpStatusCode.NotFound)
                return
            }

            val url = try {
                String(Base64.getUrlDecoder().decode(encodedUrl), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                call.respond(HttpStatusCode.BadRequest)
                return
            }
            val parsedUrl = url.toHttpUrlOrNull()
            if (parsedUrl == null || parsedUrl.scheme !in setOf("http", "https")) {
                call.respond(HttpStatusCode.BadRequest)
                return
            }

            val requestRange = call.request.headers["Range"] ?: session.headers.entries
                .firstOrNull { it.key.equals("Range", ignoreCase = true) }?.value
            val forbiddenKey = ForbiddenRequestKey(url, requestRange)
            if (session.forbiddenUrls.contains(forbiddenKey)) {
                call.respond(HttpStatusCode.Forbidden)
                return
            }

            // Check if we have an exact cache hit for the exact URL (useful for m3u8 requests)
            val cachedDeferred = session.masterCache.remove(url)
            if (cachedDeferred != null) {
                val bytes = cachedDeferred.await()
                if (bytes.isNotEmpty()) {
                    call.response.header("Content-Type", "application/vnd.apple.mpegurl")
                    call.respondBytes(bytes, status = HttpStatusCode.OK)
                    return
                }
            }

            if (action == "init_decrypt" || action == "init") {
                val cached = initSegmentCache.get(InitSegmentCacheKey(sessionId, url, InitSegmentKind.CLEANED))
                if (cached != null) {
                    call.response.header("Content-Type", "video/mp4")
                    call.response.header("Accept-Ranges", "bytes")
                    call.respondBytes(cached, status = HttpStatusCode.OK)
                    return
                }
            }

            if (action == "decrypt") {
                val cacheKey = "${sessionId}_${url}_${kid ?: ""}_${k ?: ""}"
                val cached = decryptedSegmentCache[cacheKey]
                if (cached != null && System.currentTimeMillis() - cached.timestamp < SEGMENT_CACHE_TTL_MS) {
                    call.response.header("Content-Type", "video/mp4")
                    call.response.header("Accept-Ranges", "bytes")
                    call.respondBytes(cached.data, status = HttpStatusCode.OK)
                    return
                }
            }

            if (action == "dash" && rep != null) {
                val cachedEntry = session.mpdCache[url]
                if (cachedEntry != null) {
                    val isLive = cachedEntry.content.contains("type=\"dynamic\"") || cachedEntry.content.contains("type='dynamic'")
                    val age = System.currentTimeMillis() - cachedEntry.timestamp
                    if (!isLive || age < 1000L) {
                        val m3u8 = NativeMpdConverter().convertMediaPlaylist(cachedEntry.content, rep, port, sessionId, url, clearKey)
                        call.response.header("Content-Type", "application/vnd.apple.mpegurl")
                        call.respondBytes(m3u8.toByteArray(Charsets.UTF_8), status = HttpStatusCode.OK)
                        return
                    }
                }
            }

            val mergedHeaders = session.headers.toMutableMap()

            val keysToRemove = mergedHeaders.keys.filter {
                it.equals("Accept-Encoding", ignoreCase = true) ||
                    it.equals("Host", ignoreCase = true)
            }
            keysToRemove.forEach { mergedHeaders.remove(it) }

            val isM3u8Url = url.contains(".m3u8", ignoreCase = true) ||
                url.contains(".m3u", ignoreCase = true) ||
                url.contains("m3u8", ignoreCase = true) ||
                url.contains("playlist", ignoreCase = true) ||
                url.contains("manifest", ignoreCase = true)

            if (!isM3u8Url) {
                // Request identity encoding to prevent CDNs from compressing binary video/audio segments,
                // avoiding edge decompression mismatches and preserving exact Content-Length for FFmpeg.
                mergedHeaders["Accept-Encoding"] = "identity"
                call.request.headers["Range"]?.let {
                    mergedHeaders["Range"] = it
                }
            } else {
                mergedHeaders.remove("Accept-Encoding")
                mergedHeaders.keys.filter { it.equals("Range", ignoreCase = true) }.forEach { mergedHeaders.remove(it) }
            }

            if (mergedHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                mergedHeaders["User-Agent"] = com.lagradost.cloudstream3.USER_AGENT
            }

            val requestBuilder = okhttp3.Request.Builder().url(url).cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
            mergedHeaders.forEach { (k, v) -> requestBuilder.header(k, v) }

            // Use completely async OkHttp fetch with internal retries to prevent ThreadPool exhaustion
            // and handle CDN connection drops smoothly without breaking FFmpeg.
            var response: okhttp3.Response? = null
            val client = getClientForSession(session)
            for (attempt in 1..4) {
                try {
                    response = client.newCall(requestBuilder.build()).await()
                    if (response.isSuccessful || response.code in 400..499) break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    response = null
                }
                if (attempt < 4) {
                    response?.body?.close()
                    kotlinx.coroutines.delay(200L * attempt)
                }
            }

            var terminalForbidden = response?.code == 403 && mergedHeaders.keys.none { it.equals("Range", ignoreCase = true) }

            // If the request had a Range header and failed with 403, 400, 416, or 405 (method/range not allowed),
            // retry the request WITHOUT the Range header and let the proxy skip the bytes manually.
            // NOTE: Do NOT include 500 here — CDNs that return 500 do so regardless of Range headers,
            // so retrying without Range just wastes 3-4 extra seconds on a permanently dead segment.
            if (response != null && !response.isSuccessful && mergedHeaders.keys.any { it.equals("Range", ignoreCase = true) }) {
                val code = response.code
                if (code == 403 || code == 400 || code == 416 || code == 405) {
                    AppLogger.d("Proxy:LocalStream", "Range request failed with HTTP $code, trying without Range")
                    response.body.close()
                    val retryHeaders = mergedHeaders.toMutableMap()
                    retryHeaders.keys.filter { it.equals("Range", ignoreCase = true) }.forEach { retryHeaders.remove(it) }
                    val retryBuilder = okhttp3.Request.Builder().url(url)
                    retryHeaders.forEach { (k, v) -> retryBuilder.header(k, v) }

                    var retryResponse: okhttp3.Response? = null
                    for (attempt in 1..3) {
                        try {
                            retryResponse = client.newCall(retryBuilder.build()).await()
                            if (retryResponse.isSuccessful || retryResponse.code in 400..499) break
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            retryResponse = null
                        }
                        if (attempt < 3) {
                            retryResponse?.body?.close()
                            kotlinx.coroutines.delay(200L * attempt)
                        }
                    }
                    terminalForbidden = retryResponse?.code == 403 && code == 403
                    if (retryResponse != null && retryResponse.isSuccessful) {
                        response = retryResponse
                    } else {
                        retryResponse?.body?.close()
                    }
                }
            }

            if (response == null) {
                AppLogger.w("Proxy:LocalStream", "Upstream request failed after bounded retries")
                call.respond(HttpStatusCode.InternalServerError)
                return
            }

            if (!response.isSuccessful) {
                if (response.code == 403 && terminalForbidden && session.forbiddenUrls.record(forbiddenKey)) {
                    AppLogger.w("Proxy:LocalStream", "Upstream denied access (HTTP 403)")
                } else if (response.code != 403) {
                    AppLogger.d("Proxy:LocalStream", "Upstream request failed with HTTP ${response.code}")
                }
                response.body.close()
                call.respond(HttpStatusCode.fromValue(response.code))
                return
            }

            if (action == "init_decrypt") {
                val rawBytes = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    response.body.use { it.byteStream().readBoundedBytes(64 * 1024 * 1024) }
                }
                response.body.close()
                initSegmentCache.put(InitSegmentCacheKey(sessionId, url, InitSegmentKind.RAW), rawBytes)
                val cleaned = StreamDecryptor.cleanInitSegment(rawBytes)
                initSegmentCache.put(InitSegmentCacheKey(sessionId, url, InitSegmentKind.CLEANED), cleaned)
                call.response.header("Content-Type", "video/mp4")
                call.response.header("Accept-Ranges", "bytes")
                call.respondBytes(cleaned, status = HttpStatusCode.OK)
                return
            }

            if (action == "decrypt") {
                val mediaBytes = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    response.body.use { it.byteStream().readBoundedBytes(64 * 1024 * 1024) }
                }
                response.body.close()

                var rawInitBytes: ByteArray? = null
                if (initUrl != null) {
                    rawInitBytes = initSegmentCache.get(InitSegmentCacheKey(sessionId, initUrl, InitSegmentKind.RAW))
                    if (rawInitBytes == null) {
                        try {
                            val initReqBuilder = okhttp3.Request.Builder().url(initUrl)
                            mergedHeaders.forEach { (k, v) -> initReqBuilder.header(k, v) }
                            val initResp = client.newCall(initReqBuilder.build()).await()
                            if (initResp.isSuccessful) {
                                val fetchedRaw = initResp.body.use { it.byteStream().readBoundedBytes(16 * 1024 * 1024) }
                                initResp.body.close()
                                if (fetchedRaw.isNotEmpty()) {
                                    rawInitBytes = fetchedRaw
                                    initSegmentCache.put(InitSegmentCacheKey(sessionId, initUrl, InitSegmentKind.RAW), fetchedRaw)
                                    val cleaned = StreamDecryptor.cleanInitSegment(fetchedRaw)
                                    initSegmentCache.put(InitSegmentCacheKey(sessionId, initUrl, InitSegmentKind.CLEANED), cleaned)
                                }
                            } else {
                                initResp.body.close()
                            }
                        } catch (e: Exception) {
                            AppLogger.w("Proxy:LocalStream", "Failed to fetch init segment: ${e.message}")
                        }
                    }
                }

                val decrypted = try {
                    StreamDecryptor.decryptMediaSegment(
                        mediaSegment = mediaBytes,
                        keyIdHex = kid ?: "",
                        keyHex = k ?: "",
                        initSegment = rawInitBytes,
                    )
                } catch (e: Exception) {
                    AppLogger.w("Proxy:LocalStream", "Stream decryption failed")
                    mediaBytes
                }

                val cacheKey = "${sessionId}_${url}_${kid ?: ""}_${k ?: ""}"
                decryptedSegmentCache[cacheKey] = SegmentCacheEntry(decrypted, System.currentTimeMillis())
                cleanupSegmentCache()

                prefetchNextSegments(
                    currentSegmentUrl = url,
                    initUrl = initUrl,
                    rawInitBytes = rawInitBytes,
                    kid = kid ?: "",
                    k = k ?: "",
                    session = session,
                    sessionId = sessionId,
                    headers = mergedHeaders,
                )

                call.response.header("Content-Type", "video/mp4")
                call.response.header("Accept-Ranges", "bytes")
                call.respondBytes(decrypted, status = HttpStatusCode.OK)
                return
            }

            if (action == "dash") {
                val mpdContent = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    response.body.use { it.byteStream().readBoundedBytes(4 * 1024 * 1024).toString(Charsets.UTF_8) }
                }
                response.body.close()
                session.mpdCache[url] = MpdCacheEntry(mpdContent, System.currentTimeMillis())
                val m3u8 = if (rep == null) {
                    NativeMpdConverter().convertMasterPlaylist(mpdContent, port, sessionId, url, clearKey, tracksListener)
                } else {
                    NativeMpdConverter().convertMediaPlaylist(mpdContent, rep, port, sessionId, url, clearKey)
                }
                call.response.header("Content-Type", "application/vnd.apple.mpegurl")
                call.respondBytes(m3u8.toByteArray(Charsets.UTF_8), status = HttpStatusCode.OK)
                return
            }

            val upstreamContentType = response.header("Content-Type") ?: ""
            // CDNs disguise MPEG-TS/AAC segments as .jpg, .js, etc. to evade hotlink protection.
            // FFmpeg's HLS demuxer checks the MIME type and rejects non-media types like
            // 'application/javascript' or 'image/jpeg' even if the binary content is valid TS.
            // Normalize any non-media, non-m3u8 type to application/octet-stream so FFmpeg
            // always tries to decode the actual binary content.
            val rawContentType = upstreamContentType.ifBlank { "application/octet-stream" }
            val isNonMediaType = rawContentType.contains("javascript", ignoreCase = true) ||
                rawContentType.contains("text/", ignoreCase = true) ||
                (rawContentType.contains("image/", ignoreCase = true) && !rawContentType.contains("mpegurl", ignoreCase = true))
            val contentTypeStr = if (isNonMediaType) "application/octet-stream" else rawContentType
            val isM3u8 = url.contains(".m3u8", ignoreCase = true) ||
                url.contains(".m3u", ignoreCase = true) ||
                url.contains("m3u8", ignoreCase = true) ||
                url.contains("playlist", ignoreCase = true) ||
                url.contains("manifest", ignoreCase = true) ||
                rawContentType.contains("mpegurl", ignoreCase = true) ||
                rawContentType.contains("x-mpegURL", ignoreCase = true) ||
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        val s = response.body.source()
                        if (s.request(32)) {
                            val peeked = s.peek().readUtf8(32).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                            peeked.startsWith("#EXTM3U", ignoreCase = true) || peeked.startsWith("#EXT-X-", ignoreCase = true)
                        } else {
                            false
                        }
                    } catch (e: Exception) {
                        false
                    }
                }

            if (isM3u8) {
                try {
                    val m3u8Content = withContext(kotlinx.coroutines.Dispatchers.IO) {
                        response.body.use { it.byteStream().readBoundedBytes(4 * 1024 * 1024).toString(Charsets.UTF_8) }
                    }

                    val finalUrl = response.request.url.toString()

                    if (isFlatVtt) {
                        if (m3u8Content.contains("#EXT-X-KEY") || m3u8Content.contains("#EXT-X-MAP")) {
                            // Edge Case 1: Encrypted or fMP4 subtitles cannot be flattened to text!
                            // Fallback to normal M3U8 proxying for these.
                        } else {
                            call.response.header("Content-Type", "text/vtt")
                            call.respondBytesWriter(status = HttpStatusCode.OK) {
                                writeFully("WEBVTT\n\n".toByteArray(Charsets.UTF_8))
                                val lines = m3u8Content.lines()
                                val vttUrls = lines.filter { !it.startsWith("#") && it.trim().isNotEmpty() }.map { HlsRewriter.resolveUrl(finalUrl, it.trim()) }
                                val client = getClientForSession(session)

                                val headersMap = session.headers.toMutableMap()
                                headersMap.remove("Accept-Encoding")
                                headersMap.remove("Host")
                                if (headersMap.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                                    headersMap["User-Agent"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                                }

                                val chunkedBatches = vttUrls.chunked(16)
                                for (batch in chunkedBatches) {
                                    val downloadedSegments: List<String> = coroutineScope {
                                        val deferreds = batch.map { segUrl ->
                                            async(Dispatchers.IO) {
                                                val reqBuilder = okhttp3.Request.Builder().url(segUrl)
                                                headersMap.forEach { (k, v) -> reqBuilder.header(k, v) }
                                                var content = ""
                                                for (attempt in 1..2) {
                                                    try {
                                                        val segResp = client.newCall(reqBuilder.build()).await()
                                                        val segText = segResp.body.use { it.byteStream().readBoundedBytes(4 * 1024 * 1024).toString(Charsets.UTF_8) }
                                                        segResp.body.close()
                                                        if (segResp.isSuccessful && segText.isNotBlank()) {
                                                            content = segText
                                                            break
                                                        }
                                                    } catch (_: Exception) {}
                                                }
                                                content
                                            }
                                        }
                                        deferreds.map { it.await() }
                                    }

                                    for (result in downloadedSegments) {
                                        if (result.isNotBlank()) {
                                            val segmentLines = result.trimStart('\uFEFF').lines()
                                            for (line in segmentLines) {
                                                val trimmed = line.trim()
                                                if (trimmed == "WEBVTT" || trimmed.startsWith("X-TIMESTAMP-MAP") || trimmed.startsWith("NOTE")) continue
                                                writeFully((line + "\n").toByteArray(Charsets.UTF_8))
                                            }
                                            writeFully("\n".toByteArray(Charsets.UTF_8))
                                        }
                                    }
                                    flush()
                                }
                            }
                            return
                        }
                    }

                    val rewritten = HlsRewriter.rewriteM3u8(m3u8Content, finalUrl, sessionId, tracksListener)

                    val bytes = rewritten.toByteArray(Charsets.UTF_8)

                    // Cache it for subsequent FFmpeg probes to prevent network hit,
                    // BUT ONLY if it's a MASTER playlist. Media playlists MUST NOT be cached,
                    // otherwise mpv will never discover new segments for live streams.
                    if (m3u8Content.contains("#EXT-X-STREAM-INF")) {
                        session.masterCache[url] = ProxyScope.async { bytes }
                    }

                    call.response.header("Content-Type", "application/vnd.apple.mpegurl")
                    call.respondBytes(bytes, status = HttpStatusCode.OK)
                } finally {
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        try {
                            response.body.close()
                        } catch (ignored: Exception) {}
                    }
                }
                return
            } else {
                var finalCode = response.code
                var skipBytes = 0L
                val origRange = call.request.headers["Range"]
                if (origRange != null && origRange.startsWith("bytes=", ignoreCase = true) && response.code == 200) {
                    skipBytes = origRange.substringAfter("=").substringBefore("-").toLongOrNull() ?: 0L
                    if (skipBytes > 0) {
                        finalCode = 206
                    }
                }

                var detectedTsOffset = 0
                if (skipBytes == 0L) {
                    try {
                        val peekSource = response.body.source().peek()
                        val peekBuf = ByteArray(32768)
                        val n = peekSource.read(peekBuf)
                        if (n > 188 * 3 && peekBuf[0] != 0x47.toByte()) {
                            val offset = findTsSyncOffset(peekBuf, n)
                            if (offset > 0) {
                                detectedTsOffset = offset
                                AppLogger.d("Proxy:LocalStream", "Stripping $detectedTsOffset bytes of prepended segment header")
                            }
                        }
                    } catch (_: Exception) {}
                }

                val cl = response.body.contentLength()
                val contentLengthParam = if (skipBytes == 0L && cl >= 0) {
                    if (detectedTsOffset > 0) cl - detectedTsOffset else cl
                } else {
                    null
                }

                val parsedContentType = try {
                    ContentType.parse(contentTypeStr)
                } catch (e: Exception) {
                    ContentType.Application.OctetStream
                }

                if (skipBytes > 0) {
                    val endPart = origRange?.substringAfter("-")
                    val endPos = if (endPart.isNullOrBlank()) (if (cl > 0) cl - 1 else "") else endPart
                    call.response.header("Content-Range", "bytes $skipBytes-$endPos/${if (cl > 0) cl else "*"}")
                } else {
                    response.header("Content-Range")?.let { call.response.header("Content-Range", it) }
                }

                call.response.header("Accept-Ranges", response.header("Accept-Ranges") ?: "bytes")

                // Stream directly to Ktor to avoid GC allocation churn from array copies.

                var streamStarted = false
                try {
                    call.respondBytesWriter(
                        contentType = parsedContentType,
                        status = HttpStatusCode.fromValue(finalCode),
                        contentLength = contentLengthParam,
                    ) {
                        streamStarted = true
                        var currentResponse: okhttp3.Response? = response
                        var streamSource = response.body.source()

                        val totalSkip = skipBytes + detectedTsOffset
                        if (totalSkip > 0) {
                            withContext(kotlinx.coroutines.Dispatchers.IO) {
                                streamSource.skip(totalSkip)
                            }
                        }

                        val ktorChannel = this
                        var totalBytesRead = skipBytes
                        val buffer = ByteArray(65536)
                        // Clear loading popup since we are now streaming data directly to MPV!
                        tracksListener?.onLoadingComplete()

                        try {
                            while (true) {
                                try {
                                    var bytesRead: Int
                                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        while (true) {
                                            val readBytes = try {
                                                streamSource.read(buffer)
                                            } catch (e: java.net.SocketException) {
                                                // CDN closed connection unexpectedly (e.g. timeout or reset).
                                                // We must throw CDN_ERROR to trigger the transparent proxy retry below.
                                                throw Exception("CDN_ERROR", e)
                                            } catch (e: Exception) {
                                                throw Exception("CDN_ERROR", e)
                                            }
                                            if (readBytes == -1) {
                                                val expectedCl = currentResponse?.body?.contentLength() ?: -1L
                                                val expectedBytes = if (expectedCl != -1L) (expectedCl - totalSkip) else -1L
                                                if (expectedBytes != -1L && (totalBytesRead - skipBytes) < expectedBytes) {
                                                    AppLogger.w("Proxy:LocalStream", "Premature EOF from CDN at ${totalBytesRead - skipBytes}/$expectedBytes bytes")
                                                    throw Exception("CDN_ERROR_PREMATURE_EOF")
                                                }
                                                break
                                            }

                                            try {
                                                ktorChannel.writeFully(buffer, 0, readBytes)
                                                ktorChannel.flush()
                                                totalBytesRead += readBytes
                                            } catch (e: Exception) {
                                                AppLogger.d("Proxy:LocalStream", "Write to player socket failed at $totalBytesRead bytes")
                                                throw Exception("CLIENT_DISCONNECT", e)
                                            }
                                        }
                                    }
                                    try {
                                        ktorChannel.flush()
                                    } catch (_: Exception) {}
                                    break // EOF reached naturally
                                } catch (e: Exception) {
                                    val cl = currentResponse?.body?.contentLength() ?: -1L
                                    AppLogger.d("Proxy:LocalStream", "Stream transfer interrupted at $totalBytesRead/$cl bytes")
                                    // If Ktor's channel is closed, or we specifically got a write error, the client (MPV) disconnected. Stop proxying.
                                    if (e.message == "CLIENT_DISCONNECT" || ktorChannel.isClosedForWrite) {
                                        break
                                    }

                                    // If we don't know the total size and it's chunked, or we reached the known size, we're done.
                                    val expectedTotal = if (cl != -1L) (cl - totalSkip) else -1L
                                    if (expectedTotal != -1L && (totalBytesRead - skipBytes) >= expectedTotal) {
                                        break
                                    }

                                    AppLogger.w("Proxy:LocalStream", "CDN connection dropped mid-stream at $totalBytesRead/$cl bytes. Resuming transparently...")
                                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        currentResponse?.body?.close()
                                    }

                                    // Transparently reconnect and resume from totalBytesRead
                                    val resumeBuilder = requestBuilder.build().newBuilder()
                                    val origRangeHeader = mergedHeaders["Range"]
                                    if (origRangeHeader != null && origRangeHeader.startsWith("bytes=", ignoreCase = true)) {
                                        val startPart = origRangeHeader.substringAfter("=").substringBefore("-").toLongOrNull() ?: 0L
                                        val endPart = origRangeHeader.substringAfter("-")
                                        val newStart = startPart + (totalBytesRead - skipBytes) + detectedTsOffset
                                        resumeBuilder.header("Range", "bytes=$newStart-$endPart")
                                    } else {
                                        val newStart = totalBytesRead + detectedTsOffset
                                        resumeBuilder.header("Range", "bytes=$newStart-")
                                    }

                                    var retrySuccess = false
                                    for (attempt in 1..3) {
                                        try {
                                            currentResponse = client.newCall(resumeBuilder.build()).await()
                                            if (currentResponse.code in 400..499) break
                                            if (currentResponse.isSuccessful) {
                                                streamSource = currentResponse.body.source()
                                                if (currentResponse.code == 200 && totalBytesRead > 0) {
                                                    // The CDN ignored our Range request and returned the full file.
                                                    // We MUST manually skip the bytes we've already streamed to MPV!
                                                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                        streamSource.skip(totalBytesRead)
                                                    }
                                                }
                                                retrySuccess = true
                                                break
                                            }
                                        } catch (retryEx: Exception) {
                                            kotlinx.coroutines.delay(500L * attempt)
                                        }
                                        if (attempt < 3) {
                                            currentResponse?.body?.close()
                                        }
                                    }

                                    // If Range request failed (e.g. CDN rejects Range with 403/416), retry without Range header
                                    if (!retrySuccess && (currentResponse?.code in listOf(400, 403, 405, 416))) {
                                        withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            currentResponse?.body?.close()
                                        }
                                        val noRangeBuilder = requestBuilder.build().newBuilder()
                                        noRangeBuilder.removeHeader("Range")
                                        for (attempt in 1..2) {
                                            try {
                                                val fallbackResp = client.newCall(noRangeBuilder.build()).await()
                                                if (fallbackResp.isSuccessful) {
                                                    currentResponse = fallbackResp
                                                    streamSource = fallbackResp.body.source()
                                                    if (totalBytesRead > 0) {
                                                        withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                            streamSource.skip(totalBytesRead)
                                                        }
                                                    }
                                                    retrySuccess = true
                                                    break
                                                } else {
                                                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                        fallbackResp.body.close()
                                                    }
                                                    if (fallbackResp.code == 403 && currentResponse?.code == 403) {
                                                        session.forbiddenUrls.record(forbiddenKey)
                                                    }
                                                    if (fallbackResp.code in 400..499) break
                                                }
                                            } catch (_: Exception) {
                                                kotlinx.coroutines.delay(300L * attempt)
                                            }
                                        }
                                    }

                                    if (!retrySuccess) {
                                        AppLogger.e("Proxy:LocalStream", "Failed to transparently resume CDN stream.")
                                        throw e // Abort and let MPV handle the error
                                    }
                                }
                            }
                        } finally {
                            withContext(kotlinx.coroutines.Dispatchers.IO) {
                                try {
                                    currentResponse?.body?.close()
                                } catch (ignored: Exception) {
                                    com.lagradost.common.logging.AppLogger.w("Proxy:LocalStream", "Failed to close response body: ${ignored.message}", ignored)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!streamStarted) {
                        withContext(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                response.body.close()
                            } catch (ignored: Exception) {
                                com.lagradost.common.logging.AppLogger.w("Proxy:LocalStream", "Failed to close response body on early error: ${ignored.message}", ignored)
                            }
                        }
                    }
                    throw e
                }
            }
        } catch (e: Exception) {
            AppLogger.e("Proxy:LocalStream", "LocalStreamProxy error", e)
            try {
                call.respond(HttpStatusCode.InternalServerError)
            } catch (ex: Exception) {
                com.lagradost.common.logging.AppLogger.e("Proxy:LocalStream", "Failed to send 500 status to client", ex)
            }
        }
    }

    fun resolveUrl(base: String, uri: String): String = HlsRewriter.resolveUrl(base, uri)

    private fun prefetchNextSegments(
        currentSegmentUrl: String,
        initUrl: String?,
        rawInitBytes: ByteArray?,
        kid: String,
        k: String,
        session: ProxySession?,
        sessionId: String,
        headers: Map<String, String>,
        count: Int = 3,
    ) {
        val regex = Regex("""([_\-\./])(\d+)(\.m4[sv]|\.mp4|\.ts)""")
        val match = regex.find(currentSegmentUrl) ?: return
        val prefix = match.groupValues[1]
        val numStr = match.groupValues[2]
        val suffix = match.groupValues[3]
        val currentNum = numStr.toIntOrNull() ?: return
        val numLength = numStr.length

        for (i in 1..count) {
            val nextNum = currentNum + i
            val paddedNextNum = if (numStr.startsWith("0")) nextNum.toString().padStart(numLength, '0') else nextNum.toString()
            val nextUrl = currentSegmentUrl.replace(
                match.value,
                "$prefix$paddedNextNum$suffix",
            )
            val nextCacheKey = "${sessionId}_${nextUrl}_${kid}_$k"

            if (decryptedSegmentCache.containsKey(nextCacheKey) || !prefetchingUrls.add(nextCacheKey)) {
                continue
            }

            prefetchScope.launch {
                try {
                    val client = getClientForSession(session)
                    val reqBuilder = okhttp3.Request.Builder().url(nextUrl)
                    headers.forEach { (hKey, hVal) -> reqBuilder.header(hKey, hVal) }
                    val resp = client.newCall(reqBuilder.build()).await()
                    if (resp.isSuccessful) {
                        val bytes = resp.body.use { it.byteStream().readBoundedBytes(64 * 1024 * 1024) }
                        resp.body.close()
                        if (bytes.isNotEmpty()) {
                            val decrypted = StreamDecryptor.decryptMediaSegment(
                                mediaSegment = bytes,
                                keyIdHex = kid,
                                keyHex = k,
                                initSegment = rawInitBytes,
                            )
                            decryptedSegmentCache[nextCacheKey] = SegmentCacheEntry(decrypted, System.currentTimeMillis())
                            cleanupSegmentCache()
                        }
                    } else {
                        resp.body.close()
                    }
                } catch (_: Exception) {
                } finally {
                    prefetchingUrls.remove(nextCacheKey)
                }
            }
        }
    }

    private fun findTsSyncOffset(buffer: ByteArray, length: Int): Int {
        val syncByte = 0x47.toByte()
        val packetSize = 188
        for (i in 0 until length - packetSize * 2) {
            if (buffer[i] == syncByte &&
                buffer[i + packetSize] == syncByte &&
                buffer[i + packetSize * 2] == syncByte
            ) {
                return i
            }
        }
        return 0
    }
}
