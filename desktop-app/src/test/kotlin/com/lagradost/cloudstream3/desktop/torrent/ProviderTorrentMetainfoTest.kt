package com.lagradost.cloudstream3.desktop.torrent

import com.lagradost.common.storage.DesktopDataStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProviderTorrentMetainfoTest {
    private val pieceHashes = "0123456789abcdefghij"
    private val sample = torrent(singleInfo()).toByteArray()
    private val fetcher = ProviderTorrentMetainfo(Dns.SYSTEM) { true }

    private fun bstring(value: String): String = "${value.toByteArray(Charsets.UTF_8).size}:$value"

    private fun torrent(info: String): String = "d4:info$info" + "e"

    private fun torrentWithRootFields(info: String, fields: Map<String, String>): String {
        val root = (fields + ("info" to info)).toSortedMap()
        return "d${root.entries.joinToString("") { (key, value) -> bstring(key) + value }}e"
    }

    private fun singleInfo(
        name: String? = "test",
        utf8Name: String? = null,
        length: Long? = 4,
        pieceLength: Long? = 16_384,
        pieces: String? = pieceHashes,
        metaVersion: Long? = null,
    ): String {
        val fields = sortedMapOf<String, String>()
        if (length != null) fields["length"] = "i${length}e"
        if (metaVersion != null) fields["meta version"] = "i${metaVersion}e"
        if (name != null) fields["name"] = bstring(name)
        if (utf8Name != null) fields["name.utf-8"] = bstring(utf8Name)
        if (pieceLength != null) fields["piece length"] = "i${pieceLength}e"
        if (pieces != null) fields["pieces"] = bstring(pieces)
        return "d${fields.entries.joinToString("") { (key, value) -> bstring(key) + value }}e"
    }

    private fun multiInfo(
        paths: List<List<String>> = listOf(listOf("one.mp4"), listOf("two.mkv")),
        utf8Paths: List<List<String>>? = null,
    ): String {
        require(utf8Paths == null || utf8Paths.size == paths.size)
        val files = paths.mapIndexed { index, path ->
            val fields = sortedMapOf(
                "length" to "i5e",
                "path" to "l${path.joinToString("") { bstring(it) }}e",
            )
            utf8Paths?.get(index)?.let { utf8Path ->
                fields["path.utf-8"] = "l${utf8Path.joinToString("") { bstring(it) }}e"
            }
            "d${fields.entries.joinToString("") { (key, value) -> bstring(key) + value }}e"
        }.joinToString("")
        val fields = sortedMapOf(
            "files" to "l${files}e",
            "name" to bstring("bundle"),
            "piece length" to "i16384e",
            "pieces" to bstring(pieceHashes),
        )
        return "d${fields.entries.joinToString("") { (key, value) -> bstring(key) + value }}e"
    }

    private fun bencodedFileTree(length: Long): String =
        "d0:d6:lengthi${length}e11:pieces root32:0123456789abcdefghijklmnopqrstuvee"

    private fun hybridInfo(
        v1Length: Long = 4,
        v2Length: Long = 4,
        fileTreeValue: String = bencodedFileTree(v2Length),
    ): String {
        val fields = sortedMapOf(
            "file tree" to fileTreeValue,
            "length" to "i${v1Length}e",
            "meta version" to "i2e",
            "name" to bstring("test"),
            "piece length" to "i16384e",
            "pieces" to bstring(pieceHashes),
        )
        return "d${fields.entries.joinToString("") { (key, value) -> bstring(key) + value }}e"
    }

    private fun pureV2Info(): String {
        val fields = sortedMapOf(
            "file tree" to bencodedFileTree(4),
            "meta version" to "i2e",
            "name" to bstring("test"),
            "piece length" to "i16384e",
        )
        return "d${fields.entries.joinToString("") { (key, value) -> bstring(key) + value }}e"
    }

    private fun conflictingSingleAndMultiInfo(): String {
        val file = "d6:lengthi5e4:pathl7:one.mp4ee"
        val fields = sortedMapOf(
            "files" to "l${file}e",
            "length" to "i5e",
            "name" to bstring("bundle"),
            "piece length" to "i16384e",
            "pieces" to bstring(pieceHashes),
        )
        return "d${fields.entries.joinToString("") { (key, value) -> bstring(key) + value }}e"
    }

    @Test
    fun followsRedirectAndDoesNotForwardHeadersAcrossOrigins(): Unit = runBlocking {
        val first = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val second = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val firstHeader = AtomicReference<String>()
        val secondHeader = AtomicReference<String>()
        first.createContext("/source") {
            firstHeader.set(it.requestHeaders.getFirst("User-Agent"))
            it.responseHeaders.set("Location", "http://127.0.0.1:${second.address.port}/file")
            it.sendResponseHeaders(302, -1)
            it.close()
        }
        second.createContext("/file") {
            secondHeader.set(it.requestHeaders.getFirst("User-Agent"))
            it.sendResponseHeaders(200, sample.size.toLong())
            it.responseBody.use { body -> body.write(sample) }
            it.close()
        }
        first.start()
        second.start()
        try {
            val result = fetcher.fetch("http://127.0.0.1:${first.address.port}/source", mapOf("User-Agent" to "OrbitFixture"))
            assertContentEquals(sample, assertIs<ProviderTorrentSource.Metainfo>(result).bytes)
            assertEquals("OrbitFixture", firstHeader.get())
            assertTrue(secondHeader.get() != "OrbitFixture")
        } finally {
            first.stop(0)
            second.stop(0)
        }
    }

    @Test
    fun refusesPrivateDestinationsAndCleartextCredentials(): Unit = runBlocking {
        assertFails { ProviderTorrentMetainfo().fetch("http://127.0.0.1:9/file", emptyMap()) }
        assertFails { fetcher.fetch("http://127.0.0.1:9/file", mapOf("Authorization" to "fixture")) }
        assertFails { fetcher.fetch("http://127.0.0.1:9/file?token=fixture", emptyMap()) }
    }

    @Test
    fun rejectsProviderHeadersOverCountAndByteBudgetsBeforeRequest(): Unit = runBlocking {
        val requestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/metadata") { exchange ->
            requestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, sample.size.toLong())
            exchange.responseBody.use { body -> body.write(sample) }
            exchange.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/metadata"
            val tooManyHeaders = (0..MAX_PROVIDER_HEADER_COUNT).associate { "X-Fixture-$it" to "value" }
            val tooManyBytes = mapOf("X-Fixture" to "x".repeat(MAX_PROVIDER_HEADER_BYTES))

            assertFailsWith<IllegalArgumentException> { fetcher.fetch(url, tooManyHeaders) }
            assertFailsWith<IllegalArgumentException> { fetcher.fetch(url, tooManyBytes) }
            assertEquals(0, requestCount.get(), "Over-budget provider headers must be rejected before HTTP fetch")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rejectsMixedDnsMetadataDestinationBeforeRequest(): Unit = runBlocking {
        val requestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/metadata") { exchange ->
            requestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, sample.size.toLong())
            exchange.responseBody.use { body -> body.write(sample) }
            exchange.close()
        }
        server.start()
        val resolver = localRequestPolicyFixtureDns()
        val fixtureFetcher = ProviderTorrentMetainfo(resolver) { address ->
            // Permit the local fixture address; production policy must still reject the private second answer.
            address.isLoopbackAddress || TorrentDestinationPolicy.isSafeAddress(address)
        }
        try {
            val failure = assertFailsWith<IllegalArgumentException> {
                fixtureFetcher.fetch("http://mixed.test:${server.address.port}/metadata", emptyMap())
            }
            assertEquals("Torrent metadata destination denied", failure.message)
            assertEquals(0, requestCount.get(), "A mixed allowed/private DNS answer must be denied before HTTP fetch")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rejectsRedirectToDeniedDestinationBeforeTargetRequest(): Unit = runBlocking {
        val sourceRequestCount = AtomicInteger()
        val targetRequestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/source") { exchange ->
            sourceRequestCount.incrementAndGet()
            exchange.responseHeaders.set("Location", "http://mixed.test:${server.address.port}/target")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/target") { exchange ->
            targetRequestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, sample.size.toLong())
            exchange.responseBody.use { body -> body.write(sample) }
            exchange.close()
        }
        server.start()
        val resolver = localRequestPolicyFixtureDns()
        val fixtureFetcher = ProviderTorrentMetainfo(resolver) { address ->
            // Permit the local source fixture while applying production address policy to the redirect answers.
            address.isLoopbackAddress || TorrentDestinationPolicy.isSafeAddress(address)
        }
        try {
            val failure = assertFailsWith<IllegalArgumentException> {
                fixtureFetcher.fetch("http://127.0.0.1:${server.address.port}/source", emptyMap())
            }
            assertEquals("Torrent metadata destination denied", failure.message)
            assertEquals(1, sourceRequestCount.get())
            assertEquals(0, targetRequestCount.get(), "A denied redirect destination must not receive a request")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refusesIpv6DocumentationMetadataBeforeHttpRequestAndPreservesPublicControl(): Unit = runBlocking {
        val resolver = policyFixtureDns()
        val requestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/metadata") { exchange ->
            requestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, sample.size.toLong())
            exchange.responseBody.use { body -> body.write(sample) }
            exchange.close()
        }
        server.start()
        try {
            assertTrue(TorrentDestinationPolicy.isSafeHost("public-v6.test", resolver))
            val failure = assertFailsWith<IllegalArgumentException> {
                ProviderTorrentMetainfo(resolver).fetch(
                    "http://documentation-v6.test:${server.address.port}/metadata",
                    emptyMap(),
                )
            }
            assertEquals("Torrent metadata destination denied", failure.message)
            assertEquals(0, requestCount.get(), "Documentation-prefix DNS answers must be denied before HTTP fetch")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun cancellationClosesHeldMetainfoResponseSocket(): Unit = runBlocking {
        val responseStarted = CountDownLatch(1)
        val clientDisconnected = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/held-body") { exchange ->
            try {
                exchange.sendResponseHeaders(200, 0)
                responseStarted.countDown()
                val chunk = ByteArray(32 * 1024)
                while (true) {
                    exchange.responseBody.write(chunk)
                    exchange.responseBody.flush()
                    Thread.sleep(10)
                }
            } catch (_: IOException) {
                clientDisconnected.countDown()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                exchange.close()
            }
        }
        server.start()
        val fetch = async(Dispatchers.IO) {
            fetcher.fetch("http://127.0.0.1:${server.address.port}/held-body", emptyMap())
        }
        try {
            assertTrue(responseStarted.await(3, TimeUnit.SECONDS), "The held response must reach the client")
            withTimeout(3_000) { fetch.cancelAndJoin() }
            assertTrue(
                clientDisconnected.await(3, TimeUnit.SECONDS),
                "Cancelling metainfo fetch must close the underlying HTTP response socket",
            )
        } finally {
            fetch.cancelAndJoin()
            server.stop(0)
        }
    }

    @Test
    fun preservesSupportedTrackersAndDropsUnsupportedFetchHintsWithoutChangingInfoHashBytes(): Unit = runBlocking {
        val source = torrentWithRootFields(
            singleInfo(),
            mapOf(
                "announce" to bstring("udp://private.test:6881/announce?pass=private"),
                "announce-list" to "ll${bstring("udp://public.test:6969/announce")}${bstring("udp://loopback.test:6969/announce")}el${bstring("https://mixed.test/announce")}${bstring("https://8.8.4.4/announce")}ee",
                "httpseeds" to "l${bstring("https://public.test/file")}${bstring("https://private.test/file")}${bstring("https://8.8.8.8/file")}e",
                "url-list" to bstring("http://linklocal.test/file"),
                "nodes" to "ll${bstring("private.test")}i6881eee",
            ),
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bytes = source.toByteArray()
        server.createContext("/torrent") {
            it.sendResponseHeaders(200, bytes.size.toLong())
            it.responseBody.use { body -> body.write(bytes) }
            it.close()
        }
        server.start()
        try {
            val resolver = Dns { host ->
                if (host == "127.0.0.1") {
                    listOf(InetAddress.getByName(host))
                } else {
                    throw UnknownHostException("Tracker sanitation must not resolve $host")
                }
            }
            val result = ProviderTorrentMetainfo(resolver, { true }).fetch(
                "http://127.0.0.1:${server.address.port}/torrent",
                emptyMap(),
            ) as ProviderTorrentSource.Metainfo
            val sanitized = result.bytes.toString(Charsets.UTF_8)

            assertTrue(sanitized.contains("4:info${singleInfo()}"), "The validated info dictionary must remain byte-identical")
            assertTrue(sanitized.contains("udp://private.test:6881/announce?pass=private"))
            assertTrue(sanitized.contains("udp://public.test:6969/announce"))
            assertTrue(sanitized.contains("udp://loopback.test:6969/announce"))
            assertTrue(sanitized.contains("https://mixed.test/announce"))
            assertTrue(sanitized.contains("https://8.8.4.4/announce"))
            assertFalse(sanitized.contains("linklocal.test"))
            assertFalse(sanitized.contains("5:nodes"))
            assertFalse(sanitized.contains("url-list"), "Webseed URLs must be removed to prevent native redirects")
            assertFalse(sanitized.contains("httpseeds"), "Webseed URLs must be removed to prevent native redirects")
            assertFalse(sanitized.contains("https://8.8.8.8/file"), "HTTP(S) webseeds must be removed even when literal")
            assertFalse(sanitized.contains("https://private.test/file"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun trackerUrlPolicyKeepsOriginalUrlsWithoutResolvingOrPinningThem(): Unit = runBlocking {
        assertEquals(
            "udp://mixed.test:6969/announce?token=kept",
            TorrentDestinationPolicy.normalizeTrackerUrl("udp://mixed.test:6969/announce?token=kept", setOf("udp")),
        )
        assertEquals(
            "https://private.test:443/announce",
            TorrentDestinationPolicy.normalizeTrackerUrl("https://private.test:443/announce", setOf("https")),
        )
        assertEquals(null, TorrentDestinationPolicy.normalizeTrackerUrl("ftp://public.test/file", setOf("udp", "http", "https")))
        assertEquals(null, TorrentDestinationPolicy.normalizeTrackerUrl("https://user@public.test/file", setOf("https")))
    }

    private fun policyFixtureDns() = Dns { host ->
        when (host.removePrefix("[").removeSuffix("]")) {
            "public.test" -> listOf(InetAddress.getByName("8.8.8.8"))
            "private.test" -> listOf(InetAddress.getByName("10.23.4.5"))
            "loopback.test" -> listOf(InetAddress.getByName("127.0.0.1"))
            "linklocal.test" -> listOf(InetAddress.getByName("169.254.10.5"))
            "mixed.test" -> listOf(InetAddress.getByName("8.8.4.4"), InetAddress.getByName("192.168.1.9"))
            "documentation-v6.test" -> listOf(InetAddress.getByName("3fff::1"))
            "public-v6.test" -> listOf(InetAddress.getByName("2606:4700:4700::1111"))
            "::1" -> listOf(InetAddress.getByName("::1"))
            "fe80::1" -> listOf(InetAddress.getByName("fe80::1"))
            "127.0.0.1" -> listOf(InetAddress.getByName("127.0.0.1"))
            else -> throw UnknownHostException(host)
        }
    }

    private fun localRequestPolicyFixtureDns() = Dns { host ->
        when (host.removePrefix("[").removeSuffix("]")) {
            "mixed.test" -> listOf(InetAddress.getByName("127.0.0.1"), InetAddress.getByName("192.168.1.9"))
            "127.0.0.1" -> listOf(InetAddress.getByName("127.0.0.1"))
            else -> throw UnknownHostException(host)
        }
    }

    @Test
    fun handlesMagnetRedirectAndRejectsOversizedOrInvalidBody(): Unit = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
        server.createContext("/magnet") {
            it.responseHeaders.set("Location", magnet)
            it.sendResponseHeaders(302, -1)
            it.close()
        }
        server.createContext("/bad") {
            val data = "not torrent metadata".toByteArray()
            it.sendResponseHeaders(200, data.size.toLong())
            it.responseBody.use { body -> body.write(data) }
            it.close()
        }
        server.createContext("/large") {
            it.sendResponseHeaders(200, (MAX_PROVIDER_TORRENT_BYTES + 1).toLong())
            it.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            assertEquals(magnet, assertIs<ProviderTorrentSource.Magnet>(fetcher.fetch("$url/magnet", emptyMap())).url)
            assertFails { fetcher.fetch("$url/bad", emptyMap()) }
            assertFails { fetcher.fetch("$url/large", emptyMap()) }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rejectsMalformedOrAmbiguousBencodeBeforeReturningMetainfo(): Unit = runBlocking {
        val badSamples = listOf(
            "d4:infodee", // empty info dictionary
            "d4:infod4:name4:test", // truncated dictionaries
            "d4:infod4:name4:test4:name4:teste", // duplicate key
            "d4:infod6:pieces0:4:name4:testee", // unordered keys
            "d4:infod4:namei01e6:pieces0:eee", // non-canonical integer
            "d4:infod4:name6:testee", // truncated byte string
            "d4:infod4:name4:test12:piece lengthi16384e6:pieces0:eex", // trailing data
            torrent(singleInfo(length = null)), // missing v1 file length
            torrent(singleInfo(name = null)), // missing required name
            torrent(singleInfo(pieceLength = null)), // missing required piece length
            torrent(singleInfo(pieces = null)), // missing required piece hashes
            torrent(singleInfo(pieces = null, metaVersion = 2)), // pure v2 metadata has no v1 pieces
            torrent(singleInfo(pieceLength = 0)), // invalid piece length
            torrent(singleInfo(length = -1, pieces = "")), // negative file length
            torrent(singleInfo(length = 16_385)), // piece count does not match file length
            torrent(singleInfo(name = "../escape")), // unsafe torrent name
            torrent(singleInfo(utf8Name = "../escape")), // unsafe effective UTF-8 torrent name
            torrent(singleInfo(utf8Name = "bad\u0000name")), // control character in effective UTF-8 torrent name
            torrent(singleInfo(utf8Name = "CON.txt")), // reserved Windows device in effective UTF-8 torrent name
            torrent(singleInfo(pieces = "short")), // pieces must contain 20-byte hashes
            torrent(singleInfo(metaVersion = 3)), // unsupported metadata version
            torrent(multiInfo(paths = listOf(listOf("..", "escape.mp4")))), // unsafe multi-file path
            torrent(multiInfo(utf8Paths = listOf(listOf("..", "escape.mp4"), listOf("two.mkv")))), // unsafe effective UTF-8 file path
            torrent(multiInfo(utf8Paths = listOf(listOf("bad\u0000name.mp4"), listOf("two.mkv")))), // control in effective UTF-8 file path
            torrent(multiInfo(utf8Paths = listOf(listOf("NUL.txt"), listOf("two.mkv")))), // reserved Windows device in effective UTF-8 file path
            torrent(multiInfo(paths = listOf(listOf("same.mp4"), listOf("same.mp4")))), // duplicate file path
            torrent(multiInfo(paths = listOf(listOf("a"), listOf("a-foo"), listOf("a", "b")))), // file/directory conflict across a sort gap
            torrent(conflictingSingleAndMultiInfo()), // both v1 layouts
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        badSamples.forEachIndexed { index, value ->
            server.createContext("/bad-$index") {
                val bytes = value.toByteArray()
                it.sendResponseHeaders(200, bytes.size.toLong())
                it.responseBody.use { body -> body.write(bytes) }
                it.close()
            }
        }
        server.createContext("/valid") {
            it.sendResponseHeaders(200, sample.size.toLong())
            it.responseBody.use { body -> body.write(sample) }
            it.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            badSamples.indices.forEach { index -> assertFails { fetcher.fetch("$base/bad-$index", emptyMap()) } }
            assertIs<ProviderTorrentSource.Metainfo>(fetcher.fetch("$base/valid", emptyMap()))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun acceptsValidSingleFileAndMultiFileV1Metainfo(): Unit = runBlocking {
        val validSamples = listOf(
            torrent(singleInfo()),
            torrent(singleInfo(utf8Name = "café")),
            torrent(multiInfo()),
            torrent(multiInfo(utf8Paths = listOf(listOf("média.mp4"), listOf("日本語.mkv")))),
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        validSamples.forEachIndexed { index, value ->
            server.createContext("/valid-$index") {
                val bytes = value.toByteArray()
                it.sendResponseHeaders(200, bytes.size.toLong())
                it.responseBody.use { body -> body.write(bytes) }
                it.close()
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            validSamples.forEachIndexed { index, value ->
                assertContentEquals(
                    value.toByteArray(),
                    assertIs<ProviderTorrentSource.Metainfo>(fetcher.fetch("$base/valid-$index", emptyMap())).bytes,
                )
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rejectsV2AndHybridMetainfoUntilFileTreeValidationIsSupported(): Unit = runBlocking {
        val unsupportedSamples = listOf(
            torrent(hybridInfo()), // internally consistent hybrid v1/v2 fields
            torrent(hybridInfo(fileTreeValue = bstring("not-a-file-tree"))), // malformed v2 file tree
            torrent(hybridInfo(v1Length = 4, v2Length = 5)), // v1/v2 file length mismatch
            torrent(pureV2Info()), // pure v2 has no v1 pieces or file layout
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        unsupportedSamples.forEachIndexed { index, value ->
            server.createContext("/unsupported-$index") {
                val bytes = value.toByteArray()
                it.sendResponseHeaders(200, bytes.size.toLong())
                it.responseBody.use { body -> body.write(bytes) }
                it.close()
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            unsupportedSamples.indices.forEach { index ->
                val failure = assertFailsWith<IllegalArgumentException> {
                    fetcher.fetch("$base/unsupported-$index", emptyMap())
                }
                assertEquals("BitTorrent v2 and hybrid metadata are not supported", failure.message)
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun uploadsMetainfoOnceToLocalTorrentServer(): Unit = runBlocking {
        val count = AtomicInteger()
        val requestBody = AtomicReference<String>()
        val fixture = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val hash = "0123456789abcdef0123456789abcdef01234567"
        fixture.createContext("/torrent/upload") {
            count.incrementAndGet()
            requestBody.set(it.requestBody.readBytes().toString(Charsets.UTF_8))
            val bytes = """{"hash":"$hash"}""".toByteArray()
            it.sendResponseHeaders(200, bytes.size.toLong())
            it.responseBody.use { body -> body.write(bytes) }
            it.close()
        }
        fixture.start()
        val previousPort = DesktopDataStore.getKey<Int>(DesktopDataStore.PREF_P2P_PORT)
        DesktopDataStore.setKey(DesktopDataStore.PREF_P2P_PORT, fixture.address.port)
        try {
            val api = DesktopTorrServerApi { TorrServerEndpoint("http://127.0.0.1:${fixture.address.port}", "Basic fixture-auth") }
            assertEquals(hash, api.uploadTorrent(sample, "Fixture"))
            assertEquals(1, count.get())
            assertTrue(requestBody.get().contains("filename=\"source.torrent\""))
            assertTrue(requestBody.get().contains(sample.toString(Charsets.UTF_8)))
            assertFalse(requestBody.get().contains("name=\"save\""))
        } finally {
            fixture.stop(0)
            if (previousPort == null) {
                DesktopDataStore.removeKey(DesktopDataStore.PREF_P2P_PORT)
            } else {
                DesktopDataStore.setKey(DesktopDataStore.PREF_P2P_PORT, previousPort)
            }
        }
    }
}
