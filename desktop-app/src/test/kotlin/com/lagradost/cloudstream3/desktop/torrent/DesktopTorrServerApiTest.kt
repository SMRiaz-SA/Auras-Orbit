package com.lagradost.cloudstream3.desktop.torrent

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.common.storage.DesktopDataStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopTorrServerApiTest {
    private val mapper = jacksonObjectMapper()

    @Test
    fun addGetAndDropVerifyTheTorrentIsAbsentAfterAnEmptyDropResponse() = runBlocking {
        val requests = LinkedBlockingQueue<JsonNode>()
        val fixture = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fixture.createContext("/torrents") { exchange ->
            assertEquals("Basic fixture-auth", exchange.requestHeaders.getFirst("Authorization"))
            val request = mapper.readTree(exchange.requestBody)
            requests.put(request)
            val response = when (request.path("action").asText()) {
                "add" -> """{"hash":"0123456789abcdef0123456789abcdef01234567"}"""
                "get" -> """{"hash":"0123456789abcdef0123456789abcdef01234567","file_stats":[{"id":1,"path":"fixture.mp4","length":4096}]}"""
                "list" -> "[]"
                else -> ""
            }.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            if (response.isEmpty()) {
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.sendResponseHeaders(200, response.size.toLong())
                exchange.responseBody.use { it.write(response) }
            }
            exchange.close()
        }
        fixture.start()

        val previousPort = DesktopDataStore.getKey<Int>(DesktopDataStore.PREF_P2P_PORT)
        DesktopDataStore.setKey(DesktopDataStore.PREF_P2P_PORT, fixture.address.port)
        try {
            val api = DesktopTorrServerApi { TorrServerEndpoint("http://127.0.0.1:${fixture.address.port}", "Basic fixture-auth") }
            val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
            val hash = api.addTorrent(magnet, title = "Fixture torrent")
            val stats = api.getTorrentStats(hash!!)

            assertEquals("0123456789abcdef0123456789abcdef01234567", hash)
            assertNotNull(stats)
            assertEquals("fixture.mp4", stats.fileStats.single().path)
            assertTrue(api.dropTorrent(hash))

            val add = requests.poll()
            assertEquals("add", add.path("action").asText())
            assertEquals(magnet, add.path("link").asText())
            assertEquals("Fixture torrent", add.path("title").asText())
            assertTrue(add.has("save_to_db"))
            assertFalse(add.path("save_to_db").asBoolean())

            val get = requests.poll()
            assertEquals("get", get.path("action").asText())
            assertEquals(hash, get.path("hash").asText())

            val drop = requests.poll()
            assertEquals("drop", drop.path("action").asText())
            assertEquals(hash, drop.path("hash").asText())
            val list = requests.poll()
            assertEquals("list", list.path("action").asText())
            assertTrue(listOf(add, get, drop, list).all { it.path("action").asText() in setOf("add", "get", "drop", "list") })
            assertTrue(requests.isEmpty())
        } finally {
            fixture.stop(0)
            if (previousPort == null) {
                DesktopDataStore.removeKey(DesktopDataStore.PREF_P2P_PORT)
            } else {
                DesktopDataStore.setKey(DesktopDataStore.PREF_P2P_PORT, previousPort)
            }
        }
    }

    @Test
    fun successfulDropResponseReturnsFalseWhenTheNativeListStillContainsTheTorrent() = runBlocking {
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val actions = LinkedBlockingQueue<String>()
        val fixture = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fixture.createContext("/torrents") { exchange ->
            val request = mapper.readTree(exchange.requestBody)
            val action = request.path("action").asText()
            actions.put(action)
            val response = if (action == "list") """[{"hash":"$hash"}]""" else ""
            val bytes = response.toByteArray()
            exchange.sendResponseHeaders(200, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        fixture.start()

        try {
            val api = DesktopTorrServerApi {
                TorrServerEndpoint("http://127.0.0.1:${fixture.address.port}", "Basic fixture-auth")
            }

            assertFalse(api.dropTorrent(hash), "A 2xx drop response must not hide a still-present native torrent")
            assertEquals(listOf("drop", "list"), listOf(actions.poll(), actions.poll()))
            assertTrue(actions.isEmpty())
        } finally {
            fixture.stop(0)
        }
    }

    @Test
    fun cancellationAbortsEveryManagementCallAndClosesTheResponseSocket() = runBlocking {
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val calls: List<suspend (DesktopTorrServerApi) -> Unit> = listOf(
            { it.addTorrent("magnet:?xt=urn:btih:$hash") },
            { it.uploadTorrent("d4:infodee".toByteArray(), "Fixture") },
            { it.getTorrentStats(hash) },
            { it.dropTorrent(hash) },
        )

        for (invoke in calls) {
            BlockingHttpResponse().use { fixture ->
                val api = DesktopTorrServerApi {
                    TorrServerEndpoint("http://127.0.0.1:${fixture.port}", "Basic fixture-auth")
                }
                val request = async(Dispatchers.IO) { invoke(api) }
                try {
                    assertTrue(fixture.responseStarted.await(3, TimeUnit.SECONDS), "Request did not reach fixture")
                    val cancelledAt = System.nanoTime()
                    request.cancelAndJoin()
                    val cancellationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelledAt)

                    assertTrue(cancellationMillis < 2_000, "Cancellation took ${cancellationMillis}ms")
                    assertTrue(fixture.clientDisconnected.await(2, TimeUnit.SECONDS), "OkHttp socket remained open after cancellation")
                    assertTrue(fixture.serverFinished.await(2, TimeUnit.SECONDS), "Fixture response handler did not finish")
                } finally {
                    request.cancelAndJoin()
                }
            }
        }
    }

    private class BlockingHttpResponse : AutoCloseable {
        private val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        private val executor = Executors.newSingleThreadExecutor()

        @Volatile private var accepted: Socket? = null
        val port: Int get() = server.localPort
        val responseStarted = CountDownLatch(1)
        val clientDisconnected = CountDownLatch(1)
        val serverFinished = CountDownLatch(1)

        init {
            executor.execute {
                try {
                    server.accept().use { socket ->
                        accepted = socket
                        socket.soTimeout = 4_000
                        val input = socket.getInputStream()
                        val headers = readHeaders(input)
                        val contentLength = Regex("(?im)^content-length:\\s*(\\d+)\\r?$")
                            .find(headers)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        repeat(contentLength) {
                            if (input.read() < 0) throw IOException("Client closed while sending request")
                        }

                        val output = socket.getOutputStream()
                        output.write(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1048576\r\nConnection: keep-alive\r\n\r\n{".toByteArray(Charsets.US_ASCII),
                        )
                        output.flush()
                        responseStarted.countDown()

                        if (input.read() == -1) clientDisconnected.countDown()
                    }
                } catch (_: IOException) {
                    clientDisconnected.countDown()
                } finally {
                    serverFinished.countDown()
                }
            }
        }

        private fun readHeaders(input: java.io.InputStream): String {
            val bytes = ByteArrayOutputStream()
            var match = 0
            while (match < 4) {
                val next = input.read()
                if (next < 0) throw IOException("Client closed before completing request headers")
                bytes.write(next)
                match = when {
                    match == 0 && next == '\r'.code -> 1
                    match == 1 && next == '\n'.code -> 2
                    match == 2 && next == '\r'.code -> 3
                    match == 3 && next == '\n'.code -> 4
                    next == '\r'.code -> 1
                    else -> 0
                }
            }
            return bytes.toString(Charsets.ISO_8859_1)
        }

        override fun close() {
            runCatching { accepted?.close() }
            runCatching { server.close() }
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
    }
}
