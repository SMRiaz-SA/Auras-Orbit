package com.lagradost.cloudstream3.desktop.pluginworker

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Host-owned, per-worker capability. Origins must come from trusted, explicit provisioning.
 * This class grants no origins by default and never uses the host cookie jar or proxy.
 * The owning worker must close the broker when it retires.
 */
internal class ScopedPluginHttpBroker(
    approvedOrigins: Set<String>,
    private val nanoTime: () -> Long = System::nanoTime,
    private val resolveForTest: ((String, Long) -> List<InetAddress>)? = null,
) : Closeable {
    private val origins = approvedOrigins.map { origin ->
        val url = origin.toHttpUrl()
        require(
            url.scheme == "https" && url.username.isEmpty() && url.password.isEmpty() &&
                url.encodedPath == "/" && url.query == null && url.fragment == null,
        )
        originOf(url)
    }.toSet()
    val capability: String = ByteArray(32).also(SecureRandom()::nextBytes).let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }
    private val closed = AtomicBoolean(false)
    private val calls = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    private val resolutions = ConcurrentHashMap.newKeySet<java.util.concurrent.Future<*>>()
    private val permits = java.util.concurrent.Semaphore(4)

    /** Called only by the host's active, process-bound RPC dispatch. */
    fun handle(frame: JsonNode): ObjectNode {
        val reply = ProviderRpcJson.mapper.createObjectNode()
            .put("hostResponseId", frame.path("requestId").asText().take(80))
        if (!permits.tryAcquire()) return reply.put("ok", false).put("error", "Broker busy")
        try {
            require(!closed.get() && frame.path("operation").asText() == "brokerHttp")
            val supplied = frame.path("capability").asText()
            require(
                supplied.length == capability.length && MessageDigest.isEqual(
                    supplied.toByteArray(Charsets.US_ASCII),
                    capability.toByteArray(Charsets.US_ASCII),
                ),
            )
            val method = frame.path("method").asText()
            require(method == "GET" || method == "HEAD")
            val rawUrl = frame.path("url").asText()
            require(rawUrl.length in 1..4096)
            var url = rawUrl.toHttpUrl()
            val visited = mutableSetOf<String>()
            val deadline = nanoTime() + TimeUnit.SECONDS.toNanos(15)
            for (hop in 0..4) {
                require(
                    !closed.get() && url.scheme == "https" && url.username.isEmpty() &&
                        url.password.isEmpty() && url.fragment == null && originOf(url) in origins &&
                        visited.add(url.toString()),
                ) { "Destination denied" }
                val remaining = deadline - nanoTime()
                require(remaining > 0)
                val addresses = resolveForTest?.invoke(url.host, remaining)
                    ?: resolvePublic(url.host, remaining, closed, resolutions)
                require(addresses.isNotEmpty() && addresses.all(::isPublic))
                val callBudget = remainingNanos(deadline, nanoTime())
                val client = OkHttpClient.Builder()
                    .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                    .retryOnConnectionFailure(false)
                    .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                    .dns(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> {
                            if (!hostname.equals(url.host, true)) throw java.net.UnknownHostException()
                            return addresses
                        }
                    })
                    .callTimeout(callBudget, TimeUnit.NANOSECONDS).build()
                val request = Request.Builder().url(url).method(method, null).build()
                val call = client.newCall(request)
                calls.add(call)
                if (closed.get()) call.cancel()
                try {
                    call.execute().use { response ->
                        if (response.code in setOf(301, 302, 303, 307, 308)) {
                            require(hop < 4)
                            val locations = response.headers.values("Location")
                            require(locations.size == 1 && locations[0].length <= 4096)
                            url = requireNotNull(url.resolve(locations[0]))
                        } else {
                            val body = response.body
                            require(body.contentLength() <= MAX_BYTES)
                            val bytes = body.byteStream().readNBytes(MAX_BYTES + 1)
                            require(bytes.size <= MAX_BYTES)
                            reply.put("ok", true).put("status", response.code)
                                .put("body", Base64.getEncoder().encodeToString(bytes))
                            response.header("Content-Type")?.takeIf { it.length <= 256 }?.let {
                                reply.put("contentType", it)
                            }
                            return reply
                        }
                    }
                } finally {
                    calls.remove(call)
                }
            }
        } catch (_: Exception) {
            // Never return URLs, credentials, DNS details, or host exception text to the worker.
        } finally {
            permits.release()
        }
        return reply.put("ok", false).put("error", "Broker request denied or failed")
    }

    override fun close() {
        closed.set(true)
        calls.forEach { it.cancel() }
        resolutions.forEach { it.cancel(true) }
    }

    companion object {
        private const val MAX_BYTES = 1024 * 1024
        private val dnsWorkers = ThreadPoolExecutor(
            2,
            2,
            0,
            TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(8),
            { task -> Thread(task, "plugin-broker-dns").apply { isDaemon = true } },
        )

        internal fun remainingNanos(deadline: Long, now: Long): Long = (deadline - now).also {
            require(it > 0) { "Broker deadline expired" }
        }

        internal fun originOf(url: HttpUrl): String = url.newBuilder().username("").password("")
            .encodedPath("/").query(null).fragment(null).build().toString().removeSuffix("/")

        /** Parse bytes obtained from the installer-verified, pinned grant record.
         * File ownership and handle identity must be verified by the provisioning boundary.
         */
        internal fun parseApprovedOrigins(bytes: ByteArray): Set<String> {
            require(
                bytes.size in 1..16_384 && bytes.all {
                    val c = it.toInt() and 255
                    c in 0x21..0x7e || c == 10 || c == 13
                },
            ) { "Invalid origin grant record" }
            val lines = bytes.toString(Charsets.US_ASCII).split(Regex("\r?\n"))
                .let { if (it.last().isEmpty()) it.dropLast(1) else it }
            require(lines.size in 1..64)
            val result = linkedSetOf<String>()
            for (line in lines) {
                val url = line.toHttpUrl()
                require(
                    url.scheme == "https" && url.username.isEmpty() && url.password.isEmpty() &&
                        url.encodedPath == "/" && url.query == null && url.fragment == null &&
                        line == url.toString().removeSuffix("/"),
                ) { "Noncanonical origin grant" }
                require(result.add(line)) { "Duplicate origin grant" }
            }
            return result
        }
        private fun resolvePublic(
            host: String,
            timeout: Long,
            closed: AtomicBoolean,
            resolutions: MutableSet<java.util.concurrent.Future<*>>,
        ): List<InetAddress> {
            val future = try {
                dnsWorkers.submit<List<InetAddress>> { Dns.SYSTEM.lookup(host) }
            } catch (_: RejectedExecutionException) {
                throw IOException("DNS busy")
            }
            resolutions.add(future)
            if (closed.get()) future.cancel(true)
            try {
                val addresses = future.get(timeout, TimeUnit.NANOSECONDS)
                return addresses
            } finally {
                resolutions.remove(future)
                if (!future.isDone) future.cancel(true)
                dnsWorkers.purge()
            }
        }

        internal fun isPublic(address: InetAddress): Boolean {
            val b = address.address
            if (b.size == 4) {
                val a = b[0].toInt() and 255
                val c = b[1].toInt() and 255
                val d = b[2].toInt() and 255
                val e = b[3].toInt() and 255
                return a != 0 && a != 10 && a != 127 && a < 224 &&
                    !(a == 100 && c in 64..127) && !(a == 169 && c == 254) &&
                    !(a == 172 && c in 16..31) &&
                    !(
                        a == 192 && (
                            c == 168 || c == 2 || c == 88 && d == 99 ||
                                c == 0 && !(d == 0 && e in 9..10)
                            )
                        ) &&
                    !(a == 198 && (c in 18..19 || c == 51 && d == 100)) &&
                    !(a == 203 && c == 0 && d == 113)
            }
            if (b.size != 16) return false
            val a = b[0].toInt() and 255
            val c = b[1].toInt() and 255
            val d = b[2].toInt() and 255
            val e = b[3].toInt() and 255
            val in2001SpecialRange = a == 0x20 && c == 1 && (d < 2 || d == 0x0d && e == 0xb8)
            val in2001GlobalException = if (a == 0x20 && c == 1) {
                when {
                    d == 0 && e == 1 -> b.copyOfRange(4, 15).all { it == 0.toByte() } &&
                        (b[15].toInt() and 255) in 1..3 // 2001:1::1-3
                    d == 0 && e == 3 -> true // 2001:3::/32
                    d == 0 && e == 4 && (b[4].toInt() and 255) == 1 &&
                        (b[5].toInt() and 255) == 0x12 -> true // 2001:4:112::/48
                    d == 0 && (e and 0xf0) == 0x20 -> true // 2001:20::/28
                    d == 0 && (e and 0xf0) == 0x30 -> true // 2001:30::/28
                    else -> false
                }
            } else {
                false
            }
            val in3fffDocumentationRange = a == 0x3f && c == 0xff && (d and 0xf0) == 0
            return a and 0xe0 == 0x20 &&
                !(in2001SpecialRange && !in2001GlobalException) &&
                !(a == 0x20 && c == 2) &&
                !in3fffDocumentationRange
        }
    }
}

/** Worker-side application interceptor. Never falls through to the network. */
internal class ScopedPluginHttpInterceptor(
    private val capability: String,
    private val requestHost: (ObjectNode) -> JsonNode,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method !in setOf("GET", "HEAD") || request.body != null) {
            throw IOException("Broker supports only bodyless GET and HEAD")
        }
        if (request.headers.names().any { it.lowercase(java.util.Locale.ROOT) !in setOf("accept", "user-agent", "accept-encoding") }) {
            throw IOException("Broker does not support custom or credential headers")
        }
        val frame = ProviderRpcJson.mapper.createObjectNode()
            .put("event", "hostRequest").put("operation", "brokerHttp")
            .put("requestId", java.util.UUID.randomUUID().toString())
            .put("capability", capability).put("method", request.method).put("url", request.url.toString())
        val reply = requestHost(frame)
        if (reply.path("hostResponseId").asText() != frame.path("requestId").asText() ||
            !reply.path("ok").asBoolean()
        ) {
            throw IOException("Broker request denied or failed")
        }
        val encoded = reply.path("body").asText()
        if (encoded.length > 1_398_104) throw IOException("Broker response exceeds limit")
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            throw IOException("Invalid broker response")
        }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(reply.path("status").asInt()).message("Broker")
            .body(
                bytes.toResponseBody(
                    reply.path("contentType").asText(null)?.let {
                        it.toMediaTypeOrNull()
                    },
                ),
            ).build()
    }
}
