package com.lagradost.cloudstream3.desktop.torrent

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.net.readBoundedBytes
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@JsonIgnoreProperties(ignoreUnknown = true)
data class TorrServerFileStat(
    @JsonProperty("id") val id: Int = -1,
    @JsonProperty("path") val path: String = "",
    @JsonProperty("length") val length: Long = 0L,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class TorrServerStats(
    @JsonProperty("hash") val hash: String = "",
    @JsonProperty("title") val title: String? = null,
    @JsonProperty("download_speed") val downloadSpeed: Double = 0.0,
    @JsonProperty("upload_speed") val uploadSpeed: Double = 0.0,
    @JsonProperty("active_peers") val activePeers: Int = 0,
    @JsonProperty("connected_seeders") val connectedSeeders: Int = 0,
    @JsonProperty("total_peers") val totalPeers: Int = 0,
    @JsonProperty("preloaded_bytes") val preloadedBytes: Long = 0L,
    @JsonProperty("preload_size") val preloadSize: Long = 0L,
    @JsonProperty("loaded_size") val loadedSize: Long = 0L,
    @JsonProperty("torrent_size") val torrentSize: Long = 0L,
    @JsonProperty("stat") val stat: Int = 0,
    @JsonProperty("stat_string") val statString: String? = null,
    @JsonProperty("file_stats") val fileStats: List<TorrServerFileStat> = emptyList(),
) {
    val downloadSpeedLong: Long get() = downloadSpeed.toLong()
    val uploadSpeedLong: Long get() = uploadSpeed.toLong()
}

class DesktopTorrServerApi internal constructor(
    private val endpoint: () -> TorrServerEndpoint,
) {
    constructor(binary: DesktopTorrServerBinary) : this(binary::requireEndpoint)

    private fun request(path: String): Request.Builder {
        val current = endpoint()
        return Request.Builder().url(current.baseUrl + path).header("Authorization", current.authorization)
    }
    private val mapper = jacksonObjectMapper().apply {
        configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        configure(DeserializationFeature.ACCEPT_FLOAT_AS_INT, true)
    }

    private val httpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .retryOnConnectionFailure(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /**
     * Read and close the response inside OkHttp's callback so cancellation stays
     * connected to the Call for the entire bounded body read, not only until headers arrive.
     */
    private suspend fun <T> executeCancellable(request: Request, transform: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        continuation.resumeExceptionIfActive(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val result = try {
                            response.use(transform)
                        } catch (error: Throwable) {
                            continuation.resumeExceptionIfActive(error)
                            return
                        }
                        continuation.resumeValueIfActive(result)
                    }
                },
            )
        }

    private fun <T> CancellableContinuation<T>.resumeValueIfActive(value: T) {
        if (!isActive) return
        try {
            resume(value)
        } catch (_: IllegalStateException) {
            // Cancellation may win after the active check. The response is already closed.
        }
    }

    private fun <T> CancellableContinuation<T>.resumeExceptionIfActive(error: Throwable) {
        if (!isActive) return
        try {
            resumeWithException(error)
        } catch (_: IllegalStateException) {
            // Cancellation may win after the active check.
        }
    }

    suspend fun addTorrent(magnetLink: String, title: String? = null): String? = withContext(Dispatchers.IO) {
        val payload = mutableMapOf<String, Any>(
            "action" to "add",
            "link" to magnetLink,
            "save_to_db" to false,
        )
        if (title != null) payload["title"] = title

        try {
            val jsonStr = mapper.writeValueAsString(payload)
            val req = request("/torrents")
                .post(jsonStr.toRequestBody(jsonMedia))
                .build()

            executeCancellable(req) { res ->
                if (!res.isSuccessful) {
                    AppLogger.e("TorrServer addTorrent failed: HTTP ${res.code}")
                    return@executeCancellable null
                }
                val body = res.body.byteStream().readBoundedBytes(8 * 1024 * 1024)
                val root = mapper.readTree(body)
                val hash = root.get("hash")?.asText()?.takeIf { it.matches(Regex("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) }?.lowercase()
                AppLogger.d("TorrServer add completed")
                hash
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            AppLogger.e("TorrServer addTorrent failed (${e.javaClass.simpleName})")
            null
        }
    }

    suspend fun uploadTorrent(bytes: ByteArray, title: String): String? = withContext(Dispatchers.IO) {
        require(bytes.isNotEmpty() && bytes.size <= MAX_PROVIDER_TORRENT_BYTES)
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "source.torrent", bytes.toRequestBody("application/x-bittorrent".toMediaType()))
            .addFormDataPart("title", title)
            .build()
        try {
            val request = request("/torrent/upload").post(form).build()
            executeCancellable(request) { response ->
                if (!response.isSuccessful) {
                    AppLogger.e("TorrServer upload failed: HTTP ${response.code}")
                    return@executeCancellable null
                }
                val body = response.body.byteStream().readBoundedBytes(8 * 1024 * 1024)
                mapper.readTree(body)?.get("hash")?.asText()?.takeIf { it.matches(Regex("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) }?.lowercase()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            AppLogger.e("TorrServer upload failed (${e.javaClass.simpleName})")
            null
        }
    }

    suspend fun getTorrentStats(hash: String): TorrServerStats? = withContext(Dispatchers.IO) {
        val payload = mapOf(
            "action" to "get",
            "hash" to hash,
        )
        try {
            val jsonStr = mapper.writeValueAsString(payload)
            val req = request("/torrents")
                .post(jsonStr.toRequestBody(jsonMedia))
                .build()

            executeCancellable(req) { res ->
                if (!res.isSuccessful) return@executeCancellable null
                val body = res.body.byteStream().readBoundedBytes(8 * 1024 * 1024)
                mapper.readValue<TorrServerStats>(body)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            null
        }
    }

    suspend fun dropTorrent(hash: String): Boolean = withContext(Dispatchers.IO) {
        val payload = mapOf(
            "action" to "drop",
            "hash" to hash,
        )
        try {
            val jsonStr = mapper.writeValueAsString(payload)
            val dropRequest = request("/torrents")
                .post(jsonStr.toRequestBody(jsonMedia))
                .build()

            val accepted = executeCancellable(dropRequest) { response ->
                response.isSuccessful
            }
            if (!accepted) return@withContext false

            val listRequest = request("/torrents")
                .post("""{"action":"list"}""".toRequestBody(jsonMedia))
                .build()
            executeCancellable(listRequest) { response ->
                if (!response.isSuccessful) return@executeCancellable false
                val body = response.body.byteStream().readBoundedBytes(8 * 1024 * 1024)
                val entries = mapper.readTree(body)
                if (!entries.isArray) return@executeCancellable false
                entries.all { entry ->
                    entry.isObject && entry.path("hash").isTextual &&
                        !entry.path("hash").asText().equals(hash, ignoreCase = true)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            false
        }
    }
}
