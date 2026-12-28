package com.lagradost.cloudstream3.desktop.torrent

import com.lagradost.cloudstream3.desktop.download.executableReleaseAsset
import com.lagradost.cloudstream3.desktop.download.pinnedExecutableReleaseDigest
import com.lagradost.common.platform.PlatformPaths
import com.lagradost.common.storage.DesktopDataStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.InflaterInputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopTorrServerBinaryTest {
    @TempDir
    lateinit var tempDirectory: Path

    @Test
    fun writesSortedPeerGuardRangesAndPreservesPublicDiscoverySettings() {
        val directory = Files.createDirectory(tempDirectory.resolve("network-policy"))

        writeTorrServerNetworkPolicy(directory)

        val ranges = Files.readAllLines(directory.resolve("blocklist"))
        assertEquals(16, ranges.size)
        val parsedRanges = ranges.map { line ->
            val range = line.substringAfter(':')
            val first = range.substringBefore('-')
            val last = range.substringAfter('-')
            assertTrue(range.contains('-'), "Invalid PeerGuardian range: $line")
            assertTrue(last.contains('.'), "The blocklist must contain only IPv4 ranges")
            val start = InetAddress.getByName(first).address.asUnsignedLong()
            val end = InetAddress.getByName(last).address.asUnsignedLong()
            assertTrue(start <= end, "Invalid descending PeerGuardian range: $line")
            start to end
        }
        assertTrue(
            parsedRanges.zipWithNext().all { (left, right) -> left.first < right.first && left.second < right.first },
            "PeerGuardian ranges must be sorted and non-overlapping",
        )
        assertEquals("Orbit protocol assignments:192.0.0.0-192.0.0.8", ranges[6])
        assertEquals("Orbit protocol assignments:192.0.0.11-192.0.0.255", ranges[7])
        fun isBlocked(address: String): Boolean {
            val value = InetAddress.getByName(address).address.asUnsignedLong()
            return parsedRanges.any { (start, end) -> value in start..end }
        }
        assertTrue(isBlocked("192.0.0.8"), "The address immediately before the globally reachable exceptions stays blocked")
        assertFalse(isBlocked("192.0.0.9"), "Globally reachable 192.0.0.9 must remain allowed")
        assertFalse(isBlocked("192.0.0.10"), "Globally reachable 192.0.0.10 must remain allowed")
        assertTrue(isBlocked("192.0.0.11"), "The address immediately after the globally reachable exceptions stays blocked")

        val settings = Files.readString(directory.resolve("settings.json"))
        assertTrue(settings.contains("\"RetrackersMode\":1"))
        assertTrue(settings.contains("\"EnableIPv6\":false"))
        assertTrue(settings.contains("\"DisableDHT\":false"))
        assertTrue(settings.contains("\"DisablePEX\":false"))
        assertTrue(settings.contains("\"DisableUPNP\":true"))
        assertTrue(settings.contains("\"EnableBonjour\":false"))
        assertTrue(settings.contains("\"EnableLPD\":false"))
        assertTrue(settings.contains("\"ConnectionsLimit\":25"))
        assertTrue(settings.contains("\"CacheSize\":67108864"))
    }

    @Test
    fun packagedTorrServerManifestSelectsChecksumVerifiedExecutable() {
        val resourcesRoot = Files.createDirectory(tempDirectory.resolve("valid-torrserver-resources"))
        val bytes = ByteArray(32 * 1024) { index -> (index % 251).toByte() }
        val expectedSha256 = bytes.sha256()
        writePackagedTorrServer(resourcesRoot, bytes, expectedSha256)

        val packaged = assertNotNull(resolvePackagedTorrServerExecutable(resourcesRoot.toFile()))

        assertEquals("MatriX.152", packaged.version)
        assertEquals(expectedSha256, packaged.sha256)
        assertEquals(
            resourcesRoot.resolve("torrserver/TorrServer-windows-amd64.exe").toFile().canonicalFile,
            packaged.file.canonicalFile,
        )
    }

    @Test
    fun missingPackagedTorrServerKeepsVerifiedUpstreamDownloadFallback() = runBlocking {
        val resourcesRoot = Files.createDirectory(tempDirectory.resolve("missing-torrserver-resources"))
        assertNull(resolvePackagedTorrServerExecutable(resourcesRoot.toFile()))

        val target = tempDirectory.resolve("upstream/TorrServer.exe").toFile()
        val releaseBytes = ByteArray(2 * 1024 * 1024) { index -> (index % 251).toByte() }
        var downloadCalled = false
        val resolved = resolveVerifiedTorrServerExecutable(
            targetFile = target,
            installedVersion = "Unknown",
            downloadVersion = "MatriX.152",
            verifyReleaseAsset = { file, version -> version == "MatriX.152" && file.readBytes().contentEquals(releaseBytes) },
            downloadReleaseAsset = { version ->
                assertEquals("MatriX.152", version)
                downloadCalled = true
                target.parentFile.mkdirs()
                target.writeBytes(releaseBytes)
            },
        )

        assertTrue(downloadCalled)
        assertEquals(target.canonicalFile, resolved.file.canonicalFile)
        assertEquals("MatriX.152", resolved.version)
    }

    @Test
    fun mismatchedPackagedTorrServerFailsClosedInsteadOfUsingUpstreamFallback() {
        val resourcesRoot = Files.createDirectory(tempDirectory.resolve("mismatched-torrserver-resources"))
        val bytes = ByteArray(32 * 1024) { index -> (index % 249).toByte() }
        writePackagedTorrServer(resourcesRoot, bytes, "0".repeat(64))

        assertFailsWith<IllegalArgumentException> {
            resolvePackagedTorrServerExecutable(resourcesRoot.toFile())
        }
    }

    @Test
    fun exactPatchedMatriXReportsPrivateMetainfoTrackerInsteadOfTrackersFileTier() = runBlocking {
        org.junit.jupiter.api.Assumptions.assumeTrue(
            PlatformPaths.currentOS == PlatformPaths.OS.WINDOWS,
            "The patched TorrServer fixture is a Windows executable",
        )
        val nativeResourcesRoot = nativeTorrServerResourceRoot()
        org.junit.jupiter.api.Assumptions.assumeTrue(nativeResourcesRoot != null, "Patched TorrServer build output is unavailable")
        val packaged = assertNotNull(resolvePackagedTorrServerExecutable(nativeResourcesRoot))
        val binary = packaged.file
        assertEquals("MatriX.152", packaged.version)

        fun localTracker(includeTrackerList: Boolean = false): HttpServer =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/announce") { exchange ->
                    val response = "d8:intervali1e5:peers0:e".toByteArray(Charsets.US_ASCII)
                    exchange.sendResponseHeaders(200, response.size.toLong())
                    exchange.responseBody.use { it.write(response) }
                }
                if (includeTrackerList) {
                    createContext("/trackers.txt") { exchange ->
                        val response = "udp://unused-list-tracker.invalid:6969/announce\n".toByteArray(Charsets.US_ASCII)
                        exchange.sendResponseHeaders(200, response.size.toLong())
                        exchange.responseBody.use { it.write(response) }
                    }
                }
                start()
            }

        val suppliedTracker = localTracker()
        val logFile = tempDirectory.resolve("private-tracker-matrix.log")
        var defaultTracker: HttpServer? = null
        var trackerFile: HttpServer? = null
        var process: Process? = null

        try {
            val defaultTrackerServer = localTracker(includeTrackerList = true)
            defaultTracker = defaultTrackerServer
            val trackerFileServer = localTracker()
            trackerFile = trackerFileServer
            val sessionDirectory = Files.createDirectory(tempDirectory.resolve("private-tracker-session"))
            val secret = java.util.UUID.randomUUID().toString().replace("-", "")
            Files.writeString(sessionDirectory.resolve("accs.db"), """{"orbit":"$secret"}""")
            Files.createFile(sessionDirectory.resolve("blocklist"))
            val suppliedTrackerUrl = "http://127.0.0.1:${suppliedTracker.address.port}/announce"
            val defaultTrackerUrl = "http://127.0.0.1:${defaultTrackerServer.address.port}/announce"
            val trackerFileUrl = "http://127.0.0.1:${trackerFileServer.address.port}/announce"
            val trackerListUrl = "http://127.0.0.1:${defaultTrackerServer.address.port}/trackers.txt"
            Files.writeString(sessionDirectory.resolve("trackers.txt"), "$trackerFileUrl\n")
            val settings = TORRSERVER_SESSION_SETTINGS
                .replace("\"RetrackersMode\":1", "\"RetrackersMode\":2")
                .replace("\"TrackersListURL\":\"\"", "\"TrackersListURL\":\"$trackerListUrl\",\"DefaultTrackers\":\"$defaultTrackerUrl\"")
                .replace("\"DisableDHT\":false", "\"DisableDHT\":true")
                .replace("\"DisablePEX\":false", "\"DisablePEX\":true")
            Files.writeString(sessionDirectory.resolve("settings.json"), settings)
            assertTrue(settings.contains("\"RetrackersMode\":2"))
            assertTrue(settings.contains(defaultTrackerUrl))
            assertTrue(Files.readString(sessionDirectory.resolve("trackers.txt")).contains(trackerFileUrl))

            val port = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val startedProcess = ProcessBuilder(
                binary.absolutePath,
                "-p", port.toString(),
                "--ip", "127.0.0.1",
                "-d", sessionDirectory.toString(),
                "--ssl=false",
                "--httpauth",
            ).directory(binary.parentFile).redirectErrorStream(true).redirectOutput(logFile.toFile()).start()
            process = startedProcess
            val baseUrl = "http://127.0.0.1:$port"
            val authorization = "Basic " + Base64.getEncoder().encodeToString(
                "orbit:$secret".toByteArray(Charsets.US_ASCII),
            )
            val client = HttpClient.newBuilder()
                .proxy(ProxySelector.of(null))
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()
            fun post(body: String): HttpResponse<String> = client.send(
                HttpRequest.newBuilder(URI.create("$baseUrl/torrents"))
                    .timeout(Duration.ofSeconds(4))
                    .header("Authorization", authorization)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )

            val readyDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            var ready = false
            while (System.nanoTime() < readyDeadline && startedProcess.isAlive && !ready) {
                ready = runCatching { post("""{"action":"list"}""").statusCode() == 200 }.getOrDefault(false)
                if (!ready) Thread.sleep(100L)
            }
            assertTrue(ready, "Pinned MatriX private-tracker fixture did not become ready: ${logFile.toFile().readText()}")

            val api = DesktopTorrServerApi { TorrServerEndpoint(baseUrl, authorization) }
            val hash = assertNotNull(
                api.uploadTorrent(privateSingleFileTorrent(suppliedTrackerUrl), "private-tracker-canary"),
                "The exact MatriX runtime must accept the private torrent fixture",
            )
            var reportedTrackers: List<String>? = null
            val statusDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
            while (reportedTrackers == null && System.nanoTime() < statusDeadline) {
                val response = post("""{"action":"get","hash":"$hash"}""")
                if (response.statusCode() == 200) {
                    val token = Regex("\"torrs_hash\"\\s*:\\s*\"([A-Za-z0-9]+)\"")
                        .find(response.body())?.groupValues?.get(1)
                    if (token != null) reportedTrackers = decodeTorrsHashTrackers(token)
                }
                if (reportedTrackers == null) Thread.sleep(100L)
            }
            assertEquals(
                listOf(suppliedTrackerUrl),
                assertNotNull(reportedTrackers, "MatriX status must expose the loaded torrent's first tracker tier"),
                "Mode 2 must retain the private metainfo tier; legacy trackers.txt append would replace it as tier 0",
            )
        } finally {
            try {
                process?.let { stopOwnedProcess(it, "Private-tracker MatriX fixture", logFile) }
            } finally {
                suppliedTracker.stop(0)
                defaultTracker?.stop(0)
                trackerFile?.stop(0)
            }
        }
    }

    @Test
    fun pinnedMatriXBlocksTrackerReturnedLoopbackPeerAndKeepsPublicDiscoveryEnabled() = runBlocking {
        val appData = System.getenv("APPDATA")
        org.junit.jupiter.api.Assumptions.assumeTrue(appData != null, "Windows APPDATA is unavailable")
        val binary = File(checkNotNull(appData), "AurasOrbit/torrserver/bin/TorrServer.exe")
        val assetUrl = "https://github.com/YouROK/TorrServer/releases/download/MatriX.152/TorrServer-windows-amd64.exe"
        val expected = pinnedExecutableReleaseDigest(executableReleaseAsset(assetUrl))
        org.junit.jupiter.api.Assumptions.assumeTrue(binary.isFile && expected != null, "Pinned MatriX.152 is unavailable")
        assertEquals(checkNotNull(expected), binary.sha256(), "The live test must execute exact pinned MatriX.152 bytes")

        val sessionRoot = Files.createDirectory(tempDirectory.resolve("live-matrix-cache"))
        val logFile = tempDirectory.resolve("live-matrix.log")
        // A separate loopback address lets the test expose only the tracker to a
        // test-only policy while retaining the peer address in the deny range.
        val peerServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.2"))
        peerServer.soTimeout = 250
        val peerDialCount = AtomicInteger()
        val peerDialObserved = CountDownLatch(1)
        val peerListener = Thread({
            while (!peerServer.isClosed) {
                try {
                    peerServer.accept().use {
                        peerDialCount.incrementAndGet()
                        peerDialObserved.countDown()
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    // Continue observing the complete tracker announce window.
                } catch (_: IOException) {
                    break
                }
            }
        }, "matrix-private-peer-canary").apply { isDaemon = true }
        val trackerAnnounces = AtomicInteger()
        val trackerResponsesWritten = AtomicInteger()
        val tracker = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val compactPeer = byteArrayOf(
            127,
            0,
            0,
            2,
            (peerServer.localPort ushr 8).toByte(),
            peerServer.localPort.toByte(),
        )
        val trackerResponse = byteArrayOf('d'.code.toByte()) +
            "8:intervali1e5:peers6:".toByteArray(Charsets.US_ASCII) + compactPeer + byteArrayOf('e'.code.toByte())
        tracker.createContext("/announce") { exchange ->
            trackerAnnounces.incrementAndGet()
            val response = trackerResponse
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
            trackerResponsesWritten.incrementAndGet()
        }
        val trackerUrl = "http://127.0.0.1:${tracker.address.port}/announce"
        val encodedTracker = URLEncoder.encode(trackerUrl, Charsets.UTF_8)
        val canaryMagnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=peer-guard-canary&tr=$encodedTracker"
        val port = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val server = DesktopTorrServerBinary(
            binaryFileOverride = { binary },
            portOverride = { port },
            portProbe = { false },
            installedVersionReader = { "MatriX.152" },
            requestedVersionReader = { "MatriX.152" },
            sessionDirectoryRoot = { sessionRoot },
            logFileOverride = { logFile.toFile() },
        )

        try {
            tracker.start()
            peerListener.start()

            // Positive control: run the exact pinned binary with a test-only empty blocklist and
            // DHT/PEX disabled. MatriX must consume this tracker response and attempt the advertised
            // loopback peer, proving the later production-policy zero-dial assertion is meaningful.
            val controlDirectory = Files.createDirectory(tempDirectory.resolve("matrix-no-blocklist-control"))
            val controlSecret = java.util.UUID.randomUUID().toString().replace("-", "")
            Files.writeString(controlDirectory.resolve("accs.db"), """{"orbit":"$controlSecret"}""")
            val controlSettings = TORRSERVER_SESSION_SETTINGS
                .replace("\"DisableDHT\":false", "\"DisableDHT\":true")
                .replace("\"DisablePEX\":false", "\"DisablePEX\":true")
            Files.writeString(controlDirectory.resolve("settings.json"), controlSettings)
            Files.createFile(controlDirectory.resolve("blocklist"))
            assertTrue(Files.readString(controlDirectory.resolve("blocklist")).isEmpty())
            assertTrue(controlSettings.contains("\"DisableDHT\":true"))
            assertTrue(controlSettings.contains("\"DisablePEX\":true"))
            assertTrue(controlSettings.contains("\"RetrackersMode\":1"))
            val controlPort = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val controlLog = tempDirectory.resolve("matrix-no-blocklist-control.log")
            val controlProcess = ProcessBuilder(
                binary.absolutePath,
                "-p", controlPort.toString(),
                "--ip", "127.0.0.1",
                "-d", controlDirectory.toString(),
                "--ssl=false",
                "--httpauth",
            ).directory(binary.parentFile).redirectErrorStream(true).redirectOutput(controlLog.toFile()).start()
            try {
                val controlBaseUrl = "http://127.0.0.1:$controlPort"
                val controlAuthorization = "Basic " + Base64.getEncoder().encodeToString(
                    "orbit:$controlSecret".toByteArray(Charsets.US_ASCII),
                )
                val authClient = HttpClient.newBuilder()
                    .proxy(ProxySelector.of(null))
                    .connectTimeout(Duration.ofSeconds(2))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build()
                fun postControl(body: String): HttpResponse<String> = authClient.send(
                    HttpRequest.newBuilder(URI.create("$controlBaseUrl/torrents"))
                        .timeout(Duration.ofSeconds(4))
                        .header("Authorization", controlAuthorization)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                val readyDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                var controlReady = false
                while (System.nanoTime() < readyDeadline && controlProcess.isAlive && !controlReady) {
                    controlReady = runCatching { postControl("""{"action":"list"}""").statusCode() == 200 }.getOrDefault(false)
                    if (!controlReady) Thread.sleep(250L)
                }
                assertTrue(
                    controlReady,
                    "Pinned MatriX no-blocklist positive control did not become ready: " +
                        controlLog.toFile().takeIf { it.isFile }?.readText().orEmpty(),
                )
                val previousControlAnnounces = trackerAnnounces.get()
                val previousControlResponses = trackerResponsesWritten.get()
                val controlAdd = postControl(
                    """{"action":"add","link":"$canaryMagnet","save_to_db":false,"title":"control-canary"}""",
                )
                assertEquals(200, controlAdd.statusCode(), "No-blocklist MatriX control must add the tracker canary")
                val controlHash = assertNotNull(
                    Regex("\"hash\"\\s*:\\s*\"([0-9a-fA-F]{40,64})\"")
                        .find(controlAdd.body())?.groupValues?.get(1),
                    "No-blocklist MatriX control must return the canary hash",
                )
                assertEquals("0123456789abcdef0123456789abcdef01234567", controlHash.lowercase())
                val controlAnnounceDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                while (trackerAnnounces.get() <= previousControlAnnounces && System.nanoTime() < controlAnnounceDeadline) {
                    Thread.sleep(50L)
                }
                assertTrue(trackerAnnounces.get() > previousControlAnnounces, "The positive control must consume the local tracker fixture")
                val controlResponseDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (
                    trackerResponsesWritten.get() <= previousControlResponses &&
                    System.nanoTime() < controlResponseDeadline
                ) {
                    Thread.sleep(50L)
                }
                assertTrue(
                    trackerResponsesWritten.get() > previousControlResponses,
                    "The local tracker must finish sending its compact loopback-peer response to the positive control",
                )
                assertTrue(
                    peerDialObserved.await(10, TimeUnit.SECONDS),
                    "Without a blocklist, MatriX must attempt the tracker-advertised loopback peer",
                )
                // MatriX.152 omits a range-count log line when the blocklist file is empty; the
                // temp data-dir file plus the observed loopback connection are the positive proof.
                val controlLoadedRanges = Regex("Readed ranges: ([0-9]+)")
                    .find(controlLog.toFile().readText())?.groupValues?.get(1)
                assertTrue(
                    controlLoadedRanges == null || controlLoadedRanges == "0",
                    "An explicit positive-control blocklist log must report zero ranges",
                )
            } finally {
                stopOwnedProcess(controlProcess, "No-blocklist control process", controlLog)
            }
            // Let the accept listener drain any last control-process connect before measuring the
            // production-policy process independently.
            Thread.sleep(300L)
            peerDialCount.set(0)
            server.start()

            val session = Files.list(sessionRoot).use { entries ->
                entries.filter { it.fileName.toString().startsWith("orbit-session-") }.findFirst().orElse(null)
            }
            assertNotNull(session)
            assertEquals(TORRSERVER_PEER_BLOCKLIST, Files.readString(session.resolve("blocklist")))
            val sessionSettings = Files.readString(session.resolve("settings.json"))
            assertTrue(
                sessionSettings.contains("\"RetrackersMode\":1"),
                "The exact MatriX runtime must retain configured fallback trackers for public torrents",
            )
            val log = Files.readString(logFile)
            assertTrue(log.contains("Readed ranges: 16"), "MatriX did not load every IPv4 range: $log")
            assertTrue(log.contains("\"EnableIPv6\":false"), "MatriX did not load the IPv6 restriction: $log")
            assertTrue(log.contains("\"DisableDHT\":false"), "DHT must remain enabled for public discovery: $log")
            assertTrue(log.contains("\"DisablePEX\":false"), "PEX must remain enabled for public discovery: $log")
            assertTrue(log.contains("\"DisableUPNP\":true"), "UPnP port mapping must remain disabled: $log")
            assertTrue(log.contains("\"EnableBonjour\":false"), "Bonjour must remain disabled: $log")
            assertTrue(log.contains("\"EnableLPD\":false"), "Local peer discovery must be disabled: $log")
            assertFalse(log.contains("Multicasting on"), "MatriX must not start local peer discovery")

            val api = DesktopTorrServerApi(server)
            val productionTrackerAnnouncesBefore = trackerAnnounces.get()
            val productionTrackerResponsesBefore = trackerResponsesWritten.get()
            val hash = assertNotNull(api.addTorrent(canaryMagnet, "drop-canary"), "MatriX must add the disposable hash-only drop canary")
            assertEquals("0123456789abcdef0123456789abcdef01234567", hash)
            assertNotNull(api.getTorrentStats(hash), "The canary must exist before removal")
            val productionTrackerDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (
                trackerAnnounces.get() == productionTrackerAnnouncesBefore &&
                System.nanoTime() < productionTrackerDeadline
            ) {
                Thread.sleep(50L)
            }
            assertEquals(
                productionTrackerAnnouncesBefore,
                trackerAnnounces.get(),
                "The full 15-range production blocklist must prevent the local 127.0.0.1 tracker announce; " +
                    "baselineResponses=$productionTrackerResponsesBefore, log=${Files.readString(logFile)}",
            )
            assertEquals(
                productionTrackerResponsesBefore,
                trackerResponsesWritten.get(),
                "The full production blocklist must prevent a response from the local tracker canary",
            )
            val streamHash = assertNotNull(
                api.uploadTorrent(privateSingleFileTorrent(), "stream-auth-canary"),
                "MatriX must register a complete metainfo stream-auth canary",
            )
            assertNotNull(api.getTorrentStats(streamHash), "The stream-auth canary must be registered before probing")

            val endpoint = server.requireEndpoint()
            val authClient = HttpClient.newBuilder()
                .proxy(ProxySelector.of(null))
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()
            fun streamRequest(authorization: String?, method: String = "GET") = HttpRequest.newBuilder(
                URI.create("${endpoint.baseUrl}/stream?link=$streamHash&index=0&stat"),
            ).timeout(Duration.ofSeconds(4)).apply {
                authorization?.let { header("Authorization", it) }
            }.method(method, HttpRequest.BodyPublishers.noBody()).build()
            fun streamStatus(authorization: String?, method: String = "GET"): Int {
                val response = authClient.send(
                    streamRequest(authorization, method),
                    HttpResponse.BodyHandlers.ofInputStream(),
                )
                response.body().use { }
                return response.statusCode()
            }
            val unauthenticatedStatus = streamStatus(null)
            val badAuthorization = "Basic " + Base64.getEncoder().encodeToString("wrong:credential".toByteArray(Charsets.US_ASCII))
            val invalidCredentialStatus = streamStatus(badAuthorization)
            // HEAD exercises the same native route and credential check without waiting for
            // payload bytes from this deliberately unseeded synthetic canary.
            val authenticatedStatus = streamStatus(endpoint.authorization, "HEAD")
            assertTrue(unauthenticatedStatus in 401..403, "Registered stream status without auth must be denied")
            assertTrue(invalidCredentialStatus in 401..403, "Registered stream status with a bad credential must be denied")
            assertEquals(200, authenticatedStatus, "The same registered stream status with the correct credential must return HTTP 200")

            val authenticatedList = authClient.send(
                HttpRequest.newBuilder(URI.create("${endpoint.baseUrl}/torrents"))
                    .timeout(Duration.ofSeconds(4))
                    .header("Authorization", endpoint.authorization)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""{"action":"list"}"""))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, authenticatedList.statusCode(), "The session credential must still authorize management requests")
            assertTrue(authenticatedList.body().contains(hash), "Authenticated list must contain the exact registered hash")
            assertTrue(authenticatedList.body().contains(streamHash), "Authenticated list must contain the same stream-auth hash")

            assertTrue(api.dropTorrent(hash), "MatriX must remove the canary from its live list")
            assertNull(api.getTorrentStats(hash), "The dropped hash must return not found in the live API")
            assertTrue(api.dropTorrent(streamHash), "MatriX must remove the stream-auth canary")
            assertNull(api.getTorrentStats(streamHash), "The dropped stream-auth hash must return not found in the live API")

            // Final controlled isolation: a single exact PeerGuardian host range blocks
            // only the advertised peer. The local tracker remains reachable; DHT/PEX are
            // disabled as in the positive control to isolate the native IP filter.
            val fixtureBlocklist = "Orbit loopback peer-canary:127.0.0.2-127.0.0.2\n"
            val fixtureDirectory = Files.createDirectory(tempDirectory.resolve("matrix-single-peer-range-isolation"))
            val fixtureSecret = java.util.UUID.randomUUID().toString().replace("-", "")
            Files.writeString(fixtureDirectory.resolve("accs.db"), """{"orbit":"$fixtureSecret"}""")
            val fixtureSettings = TORRSERVER_SESSION_SETTINGS
                .replace("\"DisableDHT\":false", "\"DisableDHT\":true")
                .replace("\"DisablePEX\":false", "\"DisablePEX\":true")
            Files.writeString(fixtureDirectory.resolve("settings.json"), fixtureSettings)
            Files.writeString(fixtureDirectory.resolve("blocklist"), fixtureBlocklist)
            assertEquals(listOf("Orbit loopback peer-canary:127.0.0.2-127.0.0.2"), Files.readAllLines(fixtureDirectory.resolve("blocklist")))
            assertTrue(fixtureSettings.contains("\"DisableDHT\":true"), "The controlled isolation must disable DHT")
            assertTrue(fixtureSettings.contains("\"DisablePEX\":true"), "The controlled isolation must disable PEX")
            assertTrue(fixtureSettings.contains("\"RetrackersMode\":1"), "The fixture must retain the production retracker mode")

            val fixturePort = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val fixtureLogFile = tempDirectory.resolve("matrix-single-peer-range-isolation.log")
            val fixtureProcess = ProcessBuilder(
                binary.absolutePath,
                "-p", fixturePort.toString(),
                "--ip", "127.0.0.1",
                "-d", fixtureDirectory.toString(),
                "--ssl=false",
                "--httpauth",
            ).directory(binary.parentFile).redirectErrorStream(true).redirectOutput(fixtureLogFile.toFile()).start()
            try {
                val fixtureBaseUrl = "http://127.0.0.1:$fixturePort"
                val fixtureAuthorization = "Basic " + Base64.getEncoder().encodeToString(
                    "orbit:$fixtureSecret".toByteArray(Charsets.US_ASCII),
                )
                val fixtureClient = HttpClient.newBuilder()
                    .proxy(ProxySelector.of(null))
                    .connectTimeout(Duration.ofSeconds(2))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build()
                fun fixturePost(body: String): HttpResponse<String> = fixtureClient.send(
                    HttpRequest.newBuilder(URI.create("$fixtureBaseUrl/torrents"))
                        .timeout(Duration.ofSeconds(4))
                        .header("Authorization", fixtureAuthorization)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                val fixtureReadyDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                var fixtureReady = false
                while (System.nanoTime() < fixtureReadyDeadline && fixtureProcess.isAlive && !fixtureReady) {
                    fixtureReady = runCatching { fixturePost("""{"action":"list"}""").statusCode() == 200 }
                        .getOrDefault(false)
                    if (!fixtureReady) Thread.sleep(250L)
                }
                assertTrue(
                    fixtureReady,
                    "Pinned MatriX single-peer-range isolation did not become ready: " +
                        fixtureLogFile.toFile().takeIf { it.isFile }?.readText().orEmpty(),
                )
                val previousFixtureAnnounces = trackerAnnounces.get()
                val previousFixtureResponses = trackerResponsesWritten.get()
                val fixtureAdd = fixturePost(
                    """{"action":"add","link":"$canaryMagnet","save_to_db":false,"title":"policy-canary"}""",
                )
                assertEquals(200, fixtureAdd.statusCode(), "Single-range MatriX must add the controlled tracker canary")
                val fixtureAnnounceDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                while (trackerAnnounces.get() <= previousFixtureAnnounces && System.nanoTime() < fixtureAnnounceDeadline) {
                    Thread.sleep(50L)
                }
                assertTrue(
                    trackerAnnounces.get() > previousFixtureAnnounces,
                    "Single-peer-range policy did not permit the local tracker to announce; " +
                        "trackerAnnouncesBefore=$previousFixtureAnnounces, trackerAnnouncesAfter=${trackerAnnounces.get()}, " +
                        "trackerResponsesBefore=$previousFixtureResponses, trackerResponsesAfter=${trackerResponsesWritten.get()}, " +
                        "blocklist=${Files.readString(fixtureDirectory.resolve("blocklist"))}, " +
                        "log=${fixtureLogFile.toFile().readText()}",
                )
                assertTrue(
                    trackerResponsesWritten.get() > previousFixtureResponses,
                    "The local tracker must finish writing its compact 127.0.0.2 peer response",
                )
                val fixtureLog = fixtureLogFile.toFile().readText()
                assertTrue(fixtureLog.contains("Readed ranges: 1"), "MatriX must load the exact single peer range: $fixtureLog")
                assertTrue(fixtureLog.contains("\"DisableDHT\":true"), "The controlled isolation must disable DHT")
                assertTrue(fixtureLog.contains("\"DisablePEX\":true"), "The controlled isolation must disable PEX")
                // Exceed the positive-control dial allowance (10s) with a 12s observation
                // after the complete tracker response, then check again after authenticated
                // list/drop while the process is still live.
                Thread.sleep(12_000L)
                assertEquals(0, peerDialCount.get(), "The single-range native blocklist must prevent every 127.0.0.2 dial")
                val fixtureList = fixturePost("""{"action":"list"}""")
                assertEquals(200, fixtureList.statusCode(), "The test credential must authorize the fixture management request")
                assertTrue(fixtureList.body().contains("0123456789abcdef0123456789abcdef01234567"))
                fixturePost("""{"action":"drop","hash":"0123456789abcdef0123456789abcdef01234567"}""")
                assertEquals(0, peerDialCount.get(), "No peer dial may occur through authenticated fixture list/drop")
            } finally {
                stopOwnedProcess(fixtureProcess, "Single-range fixture process", fixtureLogFile)
            }
        } finally {
            try {
                server.stop()
            } finally {
                tracker.stop(0)
                peerServer.close()
                peerListener.join(1_000L)
            }
        }

        assertEquals(0L, Files.list(sessionRoot).use { it.count() }, "The disposable native session directory must be removed")
    }

    @Test
    fun cancelledStartupTerminatesOwnedProcessAndAllowsRestart() = runBlocking {
        val runtime = FakeRuntime()
        val server = fakeServer(runtime)

        val firstStart = async { server.start() }
        val firstProcess = withTimeout(3_000L) { runtime.launched.receive() }
        firstStart.cancelAndJoin()

        assertFalse(firstProcess.isAlive)
        assertEquals(1, runtime.launchCount.get())

        runtime.healthCheck = { runtime.lastProcess?.isAlive == true }
        val restarted = async { server.start() }
        val secondProcess = withTimeout(3_000L) { runtime.launched.receive() }
        restarted.await()

        assertTrue(secondProcess.isAlive)
        assertEquals(2, runtime.launchCount.get())
        server.stop()
        assertFalse(secondProcess.isAlive)
    }

    @Test
    fun stopDuringStartupTerminatesChildAndFailsTheStartCall() = runBlocking {
        supervisorScope {
            val runtime = FakeRuntime()
            val healthCheckEntered = CountDownLatch(1)
            val finishHealthCheck = CountDownLatch(1)
            runtime.healthCheck = {
                if (runtime.lastProcess != null) {
                    healthCheckEntered.countDown()
                    finishHealthCheck.await(3_000L, TimeUnit.MILLISECONDS)
                }
                false
            }
            val server = fakeServer(runtime)
            val starting = async { server.start() }
            val process = withTimeout(3_000L) { runtime.launched.receive() }
            val stopEntered = CountDownLatch(1)

            assertTrue(healthCheckEntered.await(3_000L, TimeUnit.MILLISECONDS))
            val stopping = async(Dispatchers.IO) {
                stopEntered.countDown()
                server.stop()
            }
            assertTrue(stopEntered.await(3_000L, TimeUnit.MILLISECONDS))
            finishHealthCheck.countDown()
            stopping.await()
            val failure = assertFailsWith<IllegalStateException> { starting.await() }

            assertTrue(failure.message.orEmpty().contains("stopped"))
            assertFalse(process.isAlive)
        }
    }

    @Test
    fun startDuringStopCleanupIsRejectedUntilStopFinishes() = runBlocking {
        val runtime = FakeRuntime()
        runtime.healthCheck = { true }
        val removalEntered = CountDownLatch(1)
        val releaseRemoval = CountDownLatch(1)
        val server = fakeServer(runtime) {
            removalEntered.countDown()
            check(releaseRemoval.await(3_000L, TimeUnit.MILLISECONDS))
        }
        server.start()
        val process = runtime.lastProcess!!
        val stopping = async(Dispatchers.IO) { server.stop() }

        try {
            assertTrue(removalEntered.await(3_000L, TimeUnit.MILLISECONDS))
            val failure = assertFailsWith<IllegalStateException> { server.start() }

            assertTrue(failure.message.orEmpty().contains("stop is still in progress"))
            assertEquals(1, runtime.launchCount.get(), "a start during stop must not launch a replacement")
        } finally {
            releaseRemoval.countDown()
        }

        stopping.await()
        assertFalse(process.isAlive)
    }

    @Test
    fun stopReportsStartupTimeoutAndCanFinishCleanupAfterStartupExits() = runBlocking {
        val launchEntered = CountDownLatch(1)
        val releaseLaunch = CountDownLatch(1)
        val runtime = FakeRuntime(
            beforeLaunchReturns = {
                launchEntered.countDown()
                check(releaseLaunch.await(3_000L, TimeUnit.MILLISECONDS))
            },
        )
        val server = DesktopTorrServerBinary(
            runtime = runtime,
            portOverride = { 19_092 },
            portProbe = { false },
            stopStartupTimeoutMs = 25L,
        )
        val starting = async(Dispatchers.IO) { runCatching { server.start() } }

        try {
            assertTrue(launchEntered.await(3_000L, TimeUnit.MILLISECONDS))
            val stopping = async(Dispatchers.IO) { runCatching { server.stop() } }
            val stopFailure = withTimeout(3_000L) { stopping.await().exceptionOrNull() }

            assertTrue(stopFailure is IllegalStateException)
            assertTrue(stopFailure.message.orEmpty().contains("did not stop within 25ms"))
            assertTrue(starting.isActive, "startup remains blocked until the fake launch is released")
        } finally {
            releaseLaunch.countDown()
        }

        val startupFailure = withTimeout(3_000L) { starting.await().exceptionOrNull() }
        assertTrue(startupFailure is IllegalStateException)
        assertTrue(startupFailure.message.orEmpty().contains("stopped"))
        assertFalse(runtime.lastProcess!!.isAlive)
        assertEquals(1, runtime.launchCount.get())
        server.stop()
    }

    @Test
    fun interruptedStopWaitRestoresInterruptStatusAndLeavesStartupRetryable() = runBlocking {
        val launchEntered = CountDownLatch(1)
        val releaseLaunch = CountDownLatch(1)
        val runtime = FakeRuntime(
            beforeLaunchReturns = {
                launchEntered.countDown()
                check(releaseLaunch.await(3_000L, TimeUnit.MILLISECONDS))
            },
        )
        val server = fakeServer(runtime)
        val starting = async(Dispatchers.IO) { runCatching { server.start() } }
        assertTrue(launchEntered.await(3_000L, TimeUnit.MILLISECONDS))
        val stopEntered = CountDownLatch(1)
        val stopFinished = CountDownLatch(1)
        val stopFailure = java.util.concurrent.atomic.AtomicReference<IllegalStateException?>()
        val interruptRestored = java.util.concurrent.atomic.AtomicBoolean()
        val stopThread = Thread {
            stopEntered.countDown()
            try {
                server.stop()
            } catch (error: IllegalStateException) {
                stopFailure.set(error)
            } finally {
                interruptRestored.set(Thread.currentThread().isInterrupted)
                stopFinished.countDown()
            }
        }
        stopThread.start()

        try {
            assertTrue(stopEntered.await(3_000L, TimeUnit.MILLISECONDS))
            stopThread.interrupt()
            assertTrue(stopFinished.await(3_000L, TimeUnit.MILLISECONDS))
            assertTrue(stopFailure.get()?.message.orEmpty().contains("Interrupted while waiting"))
            assertTrue(interruptRestored.get(), "stop must restore the interrupted thread's status")
        } finally {
            releaseLaunch.countDown()
            stopThread.join(3_000L)
        }

        val startupFailure = withTimeout(3_000L) { starting.await().exceptionOrNull() }
        assertTrue(startupFailure is IllegalStateException)
        assertTrue(startupFailure.message.orEmpty().contains("stopped"))
        assertFalse(runtime.lastProcess!!.isAlive)
        server.stop()
    }

    @Test
    fun stopKeepsUnterminatedProcessTrackedUntilExit() = runBlocking {
        val runtime = FakeRuntime()
        runtime.refusesTermination = true
        runtime.healthCheck = { true }
        val server = fakeServer(runtime)

        server.start()
        val process = runtime.lastProcess!!
        val sessionDirectory = runtime.lastSessionDirectory!!
        assertTrue(sessionDirectory.exists())

        assertFailsWith<IllegalStateException> { server.stop() }

        assertTrue(process.isAlive, "a process that refuses termination must remain observable")
        assertTrue(sessionDirectory.exists(), "keep the live process's session directory until it exits")
        assertTrue(process.destroyRequests.get() > 0)
        assertTrue(process.forcefulDestroyRequests.get() > 0)
        val firstDestroyRequestCount = process.destroyRequests.get()
        val firstForcefulDestroyRequestCount = process.forcefulDestroyRequests.get()

        val failure = assertFailsWith<IllegalStateException> { server.start() }

        assertTrue(failure.message.orEmpty().contains("still alive after stop"))
        assertEquals(1, runtime.launchCount.get(), "a replacement must not launch while the old process is alive")

        assertFailsWith<IllegalStateException> { server.stop() }

        assertTrue(process.isAlive)
        assertTrue(process.destroyRequests.get() > firstDestroyRequestCount, "a later stop must retry termination")
        assertTrue(process.forcefulDestroyRequests.get() > firstForcefulDestroyRequestCount)
        assertTrue(sessionDirectory.exists())

        process.exit()
        server.stop()
        assertFalse(sessionDirectory.exists(), "remove the session directory after the process exits")

        runtime.refusesTermination = false
        runtime.healthCheck = { runtime.lastProcess?.isAlive == true }
        server.start()
        val replacement = runtime.lastProcess!!
        assertTrue(replacement !== process)
        assertEquals(2, runtime.launchCount.get())
        server.stop()
        server.stop()
        assertFalse(replacement.isAlive)
    }

    @Test
    fun failedSessionDirectoryRemovalRemainsTrackedAndStartRetries() = runBlocking {
        val runtime = FakeRuntime()
        runtime.healthCheck = { true }
        val removalAttempts = AtomicInteger()
        val server = fakeServer(runtime) {
            val attempt = removalAttempts.incrementAndGet()
            if (attempt == 2) {
                assertEquals(1, runtime.launchCount.get(), "retry cleanup before launching a replacement")
            }
            if (attempt == 1) {
                throw IOException("simulated session directory deletion failure")
            }
        }

        server.start()
        val firstProcess = runtime.lastProcess!!
        val firstSessionDirectory = runtime.lastSessionDirectory!!
        assertFailsWith<IllegalStateException> { server.stop() }

        assertFalse(firstProcess.isAlive)
        assertTrue(firstSessionDirectory.exists(), "a failed directory deletion must remain pending")
        assertEquals(1, removalAttempts.get())

        runtime.healthCheck = { runtime.lastProcess?.isAlive == true }
        server.start()

        assertEquals(2, removalAttempts.get(), "start must retry pending directory cleanup")
        assertFalse(firstSessionDirectory.exists())
        assertEquals(2, runtime.launchCount.get())
        server.stop()
        assertFalse(runtime.lastProcess!!.isAlive)
    }

    @Test
    fun failedLaunchAndDirectoryRemovalRemainRetryable() = runBlocking {
        val runtime = FakeRuntime()
        runtime.launchFailure = IllegalStateException("simulated launch failure")
        runtime.healthCheck = { true }
        val removalAttempts = AtomicInteger()
        val server = fakeServer(runtime) {
            val attempt = removalAttempts.incrementAndGet()
            if (attempt == 2) {
                assertEquals(0, runtime.launchCount.get(), "retry directory cleanup before launching a process")
            }
            if (attempt == 1) {
                throw IOException("simulated session directory deletion failure")
            }
        }

        val failure = assertFailsWith<IllegalStateException> { server.start() }
        val failedSessionDirectory = runtime.lastSessionDirectory!!

        assertEquals("simulated launch failure", failure.message)
        assertTrue(failedSessionDirectory.exists(), "preserve the directory when its first cleanup fails")
        assertEquals(0, runtime.launchCount.get(), "the throwing launch must not create a registered process")
        assertEquals(1, removalAttempts.get())

        runtime.launchFailure = null
        server.start()

        assertEquals(2, removalAttempts.get(), "start must retry cleanup left by the failed launch")
        assertFalse(failedSessionDirectory.exists())
        assertEquals(1, runtime.launchCount.get())
        server.stop()
        assertFalse(runtime.lastProcess!!.isAlive)
    }

    @Test
    fun stopDuringLaunchBeforeProcessRegistrationTerminatesChild() = runBlocking {
        val launchEntered = CountDownLatch(1)
        val releaseLaunch = CountDownLatch(1)
        val runtime = FakeRuntime(
            beforeLaunchReturns = {
                launchEntered.countDown()
                check(releaseLaunch.await(3_000L, TimeUnit.MILLISECONDS))
            },
        )
        val server = fakeServer(runtime)
        val starting = async(Dispatchers.IO) { runCatching { server.start() } }
        val stopEntered = CountDownLatch(1)

        try {
            val reachedLaunch = launchEntered.await(3_000L, TimeUnit.MILLISECONDS)
            val startupOutcome = if (starting.isCompleted) {
                starting.await().fold(
                    { "startup completed" },
                    { "startup failed: ${it::class.simpleName}: ${it.message}" },
                )
            } else {
                "startup still active"
            }
            assertTrue(reachedLaunch, "launchEntered=$reachedLaunch; $startupOutcome")
            val process = runtime.lastProcess!!
            val sessionDirectory = runtime.lastSessionDirectory!!
            assertTrue(sessionDirectory.exists())

            val stopping = async(Dispatchers.IO) {
                stopEntered.countDown()
                server.stop()
            }
            assertTrue(stopEntered.await(3_000L, TimeUnit.MILLISECONDS))
            kotlinx.coroutines.delay(100)
            assertFalse(stopping.isCompleted, "stop must wait while launch is still blocked")

            assertTrue(process.isAlive, "launch is still blocked before the process can be registered")
            releaseLaunch.countDown()
            val startupFailure = withTimeout(3_000L) { starting.await().exceptionOrNull() }
            assertTrue(startupFailure is IllegalStateException)
            assertTrue(startupFailure.message.orEmpty().contains("stopped"))
            stopping.await()
            assertFalse(process.isAlive, "stop must return only after the child exits")
            assertFalse(sessionDirectory.exists(), "stop must return only after session cleanup")
        } finally {
            releaseLaunch.countDown()
        }
        assertEquals(1, runtime.launchCount.get())
    }

    @Test
    fun stopDuringAutomaticDownloadCancelsOnlyTheStartupOwnedDownload() = runBlocking {
        supervisorScope {
            val selectedPort = 19091
            val target = tempDirectory.resolve("TorrServer.exe").toFile()
            val downloadStarted = CompletableDeferred<Unit>()
            val downloadCancelled = CompletableDeferred<Unit>()
            val unrelatedUpdate = launch { awaitCancellation() }
            try {
                val runtime = FakeRuntime(resolveFallback = true)
                val server = DesktopTorrServerBinary(
                    runtime = runtime,
                    binaryFileOverride = { target },
                    portOverride = { selectedPort },
                    portProbe = { false },
                    installedVersionReader = { "Unknown" },
                    requestedVersionReader = { "MatriX.152" },
                    installedVersionWriter = { error("cancelled startup must not persist a version") },
                    startupDownloadStarter = { _, requestedTarget ->
                        assertEquals(target, requestedTarget)
                        launch(start = CoroutineStart.LAZY) {
                            downloadStarted.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                downloadCancelled.complete(Unit)
                            }
                        }
                    },
                    startupDownloadCanceller = { it.cancel() },
                )
                val starting = async { server.start() }

                withTimeout(3_000L) { downloadStarted.await() }
                val stopEntered = CountDownLatch(1)
                val stopping = async(Dispatchers.IO) {
                    stopEntered.countDown()
                    server.stop()
                }
                assertTrue(stopEntered.await(3_000L, TimeUnit.MILLISECONDS))
                withTimeout(3_000L) { downloadCancelled.await() }
                stopping.await()
                val failure = assertFailsWith<IllegalStateException> { starting.await() }

                assertTrue(failure.message.orEmpty().contains("stopped"))
                assertTrue(unrelatedUpdate.isActive, "stop must leave unrelated/manual update jobs active")
                assertFalse(target.exists(), "cancelled startup must not replace or create the executable")
                assertEquals(0, runtime.launchCount.get(), "cancelled startup must not launch TorrServer")
            } finally {
                unrelatedUpdate.cancelAndJoin()
            }
        }
    }

    @Test
    fun stopBeforeStartupDownloadRegistrationCancelsReservedJobBeforeItStarts() = runBlocking {
        supervisorScope {
            val selectedPort = 19091
            val target = tempDirectory.resolve("unstarted-TorrServer.exe").toFile()
            val starterEntered = CountDownLatch(1)
            val releaseStarter = CountDownLatch(1)
            val downloadStarted = CompletableDeferred<Unit>()
            val runtime = FakeRuntime(resolveFallback = true)
            val server = DesktopTorrServerBinary(
                runtime = runtime,
                binaryFileOverride = { target },
                portOverride = { selectedPort },
                portProbe = { false },
                installedVersionReader = { "Unknown" },
                requestedVersionReader = { "MatriX.152" },
                installedVersionWriter = { error("cancelled startup must not persist a version") },
                startupDownloadStarter = { _, requestedTarget ->
                    assertEquals(target, requestedTarget)
                    starterEntered.countDown()
                    check(releaseStarter.await(3_000L, TimeUnit.MILLISECONDS))
                    launch(start = CoroutineStart.LAZY) { downloadStarted.complete(Unit) }
                },
                startupDownloadCanceller = { it.cancel() },
            )
            val starting = async(Dispatchers.IO) { server.start() }
            val stopEntered = CountDownLatch(1)
            var stopping: kotlinx.coroutines.Deferred<Unit>? = null
            try {
                val reachedStarter = starterEntered.await(3_000L, TimeUnit.MILLISECONDS)
                val startupFailure = if (starting.isCompleted) {
                    runCatching { starting.await() }.exceptionOrNull()?.toString() ?: "completed successfully"
                } else {
                    "startup job still active"
                }
                assertTrue(
                    reachedStarter,
                    "startup starter was not reached; completed=${starting.isCompleted}; cause=$startupFailure",
                )
                stopping = async(Dispatchers.IO) {
                    stopEntered.countDown()
                    server.stop()
                }
                assertTrue(stopEntered.await(3_000L, TimeUnit.MILLISECONDS))
            } finally {
                releaseStarter.countDown()
            }

            checkNotNull(stopping).await()
            assertFailsWith<CancellationException> { starting.await() }
            assertFalse(downloadStarted.isCompleted, "a stop before registration must leave the reserved job unstarted")
            assertFalse(target.exists(), "the unstarted job must not write an executable")
            assertEquals(0, runtime.launchCount.get(), "the canceled startup must not launch TorrServer")
        }
    }

    @Test
    fun prematureProcessExitFailsStartupAndClearsOwnedProcess() = runBlocking {
        val runtime = FakeRuntime()
        runtime.healthCheck = {
            runtime.lastProcess?.exit()
            false
        }
        val server = fakeServer(runtime)

        val failure = assertFailsWith<IllegalStateException> { server.start() }

        assertTrue(failure.message.orEmpty().contains("exited prematurely"))
        assertFalse(runtime.lastProcess!!.isAlive)
        server.stop()
        assertEquals(1, runtime.launchCount.get())
    }

    @Test
    fun startRejectsAnUnownedHealthyServiceAndStopLeavesItRunning() = runBlocking {
        val fixture = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fixture.createContext("/echo") { exchange ->
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        fixture.start()
        val previousPort = DesktopDataStore.getKey<Int>(DesktopDataStore.PREF_P2P_PORT)
        val fixturePort = fixture.address.port
        DesktopDataStore.setKey(DesktopDataStore.PREF_P2P_PORT, fixturePort)

        try {
            val server = DesktopTorrServerBinary()
            val failure = assertFailsWith<IllegalStateException> { server.start() }
            assertTrue(failure.message.orEmpty().contains("already occupied"))

            server.stop()
            val response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:$fixturePort/echo")).GET().build(),
                HttpResponse.BodyHandlers.discarding(),
            )
            assertEquals(200, response.statusCode())
        } finally {
            fixture.stop(0)
            if (previousPort == null) {
                DesktopDataStore.removeKey(DesktopDataStore.PREF_P2P_PORT)
            } else {
                DesktopDataStore.setKey(DesktopDataStore.PREF_P2P_PORT, previousPort)
            }
        }
    }

    private class FakeRuntime(
        private val resolveFallback: Boolean = false,
        private val beforeLaunchReturns: (() -> Unit)? = null,
    ) : TorrServerRuntime {
        val launchCount = AtomicInteger()
        val launched = Channel<FakeProcess>(Channel.UNLIMITED)

        @Volatile var lastProcess: FakeProcess? = null

        @Volatile var lastSessionDirectory: File? = null

        @Volatile var refusesTermination = false

        @Volatile var launchFailure: RuntimeException? = null

        @Volatile var healthCheck: () -> Boolean = { false }

        override suspend fun resolveBinary(fallback: suspend () -> File): File = if (resolveFallback) {
            fallback()
        } else {
            File(System.getProperty("java.io.tmpdir"), "fake-torrserver/TorrServer")
        }

        override fun launch(command: List<String>, workingDirectory: File, logFile: File): Process {
            val directoryIndex = command.indexOf("-d")
            if (directoryIndex >= 0 && directoryIndex + 1 < command.size) {
                lastSessionDirectory = File(command[directoryIndex + 1])
            }
            launchFailure?.let { throw it }
            val process = FakeProcess(refusesTermination)
            lastProcess = process
            launchCount.incrementAndGet()
            launched.trySend(process)
            beforeLaunchReturns?.invoke()
            return process
        }

        override fun isHealthy(endpoint: TorrServerEndpoint): Boolean = healthCheck()
    }

    private fun fakeServer(runtime: FakeRuntime, sessionDirectoryRemovalHook: ((Path) -> Unit)? = null) = DesktopTorrServerBinary(
        runtime = runtime,
        portOverride = { 19_092 },
        portProbe = { false },
        sessionDirectoryRemovalHook = sessionDirectoryRemovalHook,
    )

    private fun nativeTorrServerResourceRoot(): File? {
        val candidateRoots = LinkedHashSet<File>()
        var currentDirectory: File? = File(System.getProperty("user.dir")).canonicalFile
        while (currentDirectory != null) {
            candidateRoots.add(File(currentDirectory, "build/native"))
            candidateRoots.add(File(currentDirectory, "desktop-app/build/native"))
            currentDirectory = currentDirectory.parentFile
        }
        return candidateRoots.firstOrNull { root ->
            val packageDirectory = File(root, "torrserver")
            File(packageDirectory, "TorrServer-windows-amd64.exe").exists() ||
                File(packageDirectory, "TorrServer-build.json").exists()
        }
    }

    private fun privateSingleFileTorrent(announceUrl: String? = null): ByteArray {
        val payload = ByteArray(16 * 1024) { (it % 251).toByte() }
        val pieceHash = java.security.MessageDigest.getInstance("SHA-1").digest(payload)
        return ByteArrayOutputStream().apply {
            write("d".toByteArray(Charsets.US_ASCII))
            announceUrl?.let {
                write("8:announce${it.toByteArray(Charsets.UTF_8).size}:$it".toByteArray(Charsets.UTF_8))
            }
            write("4:infod6:lengthi16384e4:name11:fixture.mp4".toByteArray(Charsets.US_ASCII))
            write("12:piece lengthi16384e6:pieces20:".toByteArray(Charsets.US_ASCII))
            write(pieceHash)
            write("7:privatei1eee".toByteArray(Charsets.US_ASCII))
        }.toByteArray()
    }

    private fun writePackagedTorrServer(resourcesRoot: Path, bytes: ByteArray, sha256: String) {
        val directory = Files.createDirectories(resourcesRoot.resolve("torrserver"))
        val fileName = "TorrServer-windows-amd64.exe"
        Files.write(directory.resolve(fileName), bytes)
        Files.writeString(
            directory.resolve("TorrServer-build.json"),
            """{"formatVersion":1,"version":"MatriX.152","sha256":"$sha256","sizeBytes":${bytes.size},"sourceCommit":"cfefc6c99699471d96d781fe3a3e30f300fc56a5","dependencyCommit":"0da80895fafaa007c8814c3d54382cd32b7922ab","buildId":"test-build","binaryFilename":"$fileName"}""",
        )
    }

    private fun decodeTorrsHashTrackers(token: String): List<String> {
        val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        var number = BigInteger.ZERO
        for (character in token) {
            val digit = alphabet.indexOf(character)
            require(digit >= 0) { "TorrsHash token contains a non-base62 character" }
            number = number.multiply(BigInteger.valueOf(62L)).add(BigInteger.valueOf(digit.toLong()))
        }
        val base62Bytes = number.toByteArray()
        val compressed = if (base62Bytes.size > 1 && base62Bytes[0] == 0.toByte()) {
            base62Bytes.copyOfRange(1, base62Bytes.size)
        } else {
            base62Bytes
        }
        val packed = InflaterInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        require(packed.size >= 20) { "TorrsHash payload is shorter than its 20-byte hash" }

        val trackers = mutableListOf<String>()
        var offset = 20
        while (offset < packed.size) {
            val tag = packed[offset++].toInt() and 0xff
            if (tag == 4) {
                require(offset + Long.SIZE_BYTES <= packed.size) { "TorrsHash size field is truncated" }
                offset += Long.SIZE_BYTES
                continue
            }
            require(offset + 2 <= packed.size) { "TorrsHash string field length is truncated" }
            val length = (packed[offset].toInt() and 0xff) or ((packed[offset + 1].toInt() and 0xff) shl 8)
            offset += 2
            require(offset + length <= packed.size) { "TorrsHash string field is truncated" }
            val value = String(packed, offset, length, Charsets.UTF_8)
            if (tag == 2) trackers += value
            offset += length
        }
        return trackers
    }

    private fun ByteArray.sha256(): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(this)
        .joinToString("") { "%02x".format(it) }

    private fun ByteArray.asUnsignedLong(): Long = fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 0xffL) }

    private fun stopOwnedProcess(process: Process, description: String, outputLog: Path) {
        val descendants = process.toHandle().descendants().use { it.toList() }.asReversed()
        process.destroy()
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                assertTrue(process.waitFor(3, TimeUnit.SECONDS), "$description must terminate")
            }
        } finally {
            descendants.forEach { descendant ->
                if (descendant.isAlive) descendant.destroyForcibly()
            }
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
            runCatching { process.outputStream.close() }
        }

        // A native child can keep its inherited stdout handle after the parent exits.
        // Wait for those handles to close before JUnit removes the per-test directory.
        var lastFailure: IOException? = null
        repeat(30) {
            try {
                Files.deleteIfExists(outputLog)
                return
            } catch (failure: IOException) {
                lastFailure = failure
                Thread.sleep(100L)
            }
        }
        throw IOException("$description left its output log locked after termination: $outputLog", lastFailure)
    }

    private fun File.sha256(): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(readBytes())
        .joinToString("") { "%02x".format(it) }

    private class FakeProcess(private val refusesTermination: Boolean) : Process() {
        @Volatile private var alive = true

        val destroyRequests = AtomicInteger()
        val forcefulDestroyRequests = AtomicInteger()

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun waitFor(): Int = exitValue()
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive
        override fun exitValue(): Int {
            if (alive) throw IllegalThreadStateException("Process is still running")
            return 23
        }
        override fun destroy() {
            destroyRequests.incrementAndGet()
            if (!refusesTermination) alive = false
        }
        override fun destroyForcibly(): Process {
            forcefulDestroyRequests.incrementAndGet()
            if (!refusesTermination) alive = false
            return this
        }
        override fun isAlive(): Boolean = alive

        fun exit() {
            alive = false
        }
    }
}
