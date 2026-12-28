package com.lagradost.cloudstream3.desktop.player

import com.lagradost.cloudstream3.desktop.ui.VideoLaunchData
import com.lagradost.cloudstream3.desktop.ui.screens.player.EmbeddedPlayerViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiEvent
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.common.storage.WatchHistory
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Windows native-runtime qualification. Uses the real DesktopMpvEngine with a
 * headless VO so it can verify HTTP, decoder output, resume positioning, and
 * timeline movement without opening a desktop window or touching app history.
 */
@Tag("native")
class EmbeddedPlayerMpvFailoverQualificationTest {
    @Test
    fun automaticPrimaryFailureLoadsAndResumesByteRangeAlternateThroughMpv() = runBlocking {
        assumeTrue(com.sun.jna.Platform.isWindows(), "This qualification requires the bundled Windows MPV runtime")
        val fixture = findCandidateFixture()
        assertEquals(FIXTURE_SHA256, sha256(fixture), "Candidate fixture digest changed")
        val fixtureBytes = Files.readAllBytes(fixture)
        val observations = ConcurrentLinkedQueue<HttpObservation>()
        val sequence = AtomicLong()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        server.createContext("/primary") { exchange ->
            val request = HttpObservation(sequence.incrementAndGet(), exchange.requestURI.path, exchange.requestHeaders.getFirst("Range"), 503)
            observations.add(request)
            exchange.sendResponseHeaders(503, -1)
            exchange.close()
        }
        server.createContext("/alternate") { exchange ->
            serveByteRangeFixture(exchange, fixtureBytes) { status, range ->
                observations.add(
                    HttpObservation(sequence.incrementAndGet(), exchange.requestURI.path, range, status),
                )
            }
        }
        server.start()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val viewModel = EmbeddedPlayerViewModel()
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val primaryUrl = "$baseUrl/primary"
        val alternateUrl = "$baseUrl/alternate"
        val urlByGeneration = ConcurrentHashMap<Long, String>()
        val activeUrl = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val alternateReadyAtMs = CompletableDeferred<Long>()
        val alternatePositionSamples = ConcurrentLinkedQueue<Long>()
        lateinit var engine: DesktopMpvEngine
        var driverJob: kotlinx.coroutines.Job? = null

        engine = DesktopMpvEngine(
            scope = scope,
            playerState = null,
            onPlaybackReady = { generation ->
                if (urlByGeneration[generation] == alternateUrl && !alternateReadyAtMs.isCompleted) {
                    alternateReadyAtMs.complete((engine.getPropertyDouble("time-pos", -1.0) * 1000).roundToLong())
                }
                viewModel.onEvent(PlayerUiEvent.OnPlaybackReady(generation))
            },
            onPlaybackError = { generation, reason ->
                val failedUrl = urlByGeneration[generation]
                if (failedUrl != null) {
                    viewModel.onEvent(
                        PlayerUiEvent.OnPlaybackError(
                            generation = generation,
                            failedUrl = failedUrl,
                            reason = reason,
                        ),
                    )
                }
            },
            onPositionChange = { positionMs, _ ->
                if (activeUrl.get() == alternateUrl) alternatePositionSamples.add(positionMs)
            },
        )

        try {
            val nativeHandle = engine.createAndInitialize(
                canvasWid = 0L,
                width = 0,
                height = 0,
                onPreInit = { handle, _, _, _ ->
                    listOf(
                        "vo" to "null",
                        "ao" to "null",
                        "audio" to "no",
                        "hwdec" to "no",
                        "terminal" to "no",
                    ).forEach { (name, value) ->
                        val result = MpvLibrary.INSTANCE.mpv_set_option_string(handle, name, value)
                        check(result >= 0) { "MPV rejected qualification option $name=$value (code $result)" }
                    }
                },
            )
            assertNotNull(nativeHandle, "Bundled MPV must initialize for this native qualification")

            driverJob = launch(Dispatchers.IO) {
                try {
                    val loadedGenerations = mutableSetOf<Long>()
                    viewModel.uiState.collect { state ->
                        val probe = state.phase as? PlayerPhase.Probing ?: return@collect
                        val generation = state.playbackGeneration
                        synchronized(loadedGenerations) {
                            if (!loadedGenerations.add(generation)) return@collect
                        }
                        val url = probe.link.url
                        val startPositionMs = state.launchData?.startPositionMs ?: 0L
                        urlByGeneration[generation] = url
                        activeUrl.set(url)

                        check(engine.executeCommand("stop") >= 0) { "MPV rejected stop before $url" }
                        withTimeout(3_000L) {
                            while (engine.getPropertyString("idle-active") != "yes") delay(25L)
                        }
                        check(engine.setPropertyString("http-header-fields", "") >= 0)
                        check(engine.setPropertyString("user-agent", "Auras-Failover-Native-Qualification/1.0") >= 0)
                        listOf(
                            "demuxer-max-bytes" to "100000000",
                            "demuxer-max-back-bytes" to "30000000",
                            "cache" to "yes",
                            "cache-secs" to "30",
                            "demuxer-readahead-secs" to "30",
                            "cache-pause-initial" to "no",
                            "cache-pause-wait" to "3",
                            "demuxer-lavf-o" to "http_persistent=0,reconnect=1,reconnect_streamed=1,reconnect_delay_max=4",
                            "demuxer-seekable-cache" to "yes",
                            "force-seekable" to "yes",
                        ).forEach { (name, value) ->
                            check(engine.setPropertyString(name, value) >= 0) {
                                "MPV rejected progressive test setting $name=$value"
                            }
                        }
                        val startSeconds = startPositionMs / 1000.0
                        check(engine.setPropertyString("start", if (startSeconds > 0) startSeconds.toString() else "none") >= 0)
                        check(engine.loadSource(live = false, target = url, generation = generation) >= 0) {
                            "MPV rejected candidate URL $url"
                        }
                        check(engine.setPropertyString("pause", "no") >= 0)
                    }
                } catch (failure: Throwable) {
                    throw failure
                }
            }

            val primary = createLink("Primary 503", Qualities.P1080.value, primaryUrl)
            val alternate = createLink("Range WebM alternate", Qualities.P720.value, alternateUrl)
            viewModel.onEvent(
                PlayerUiEvent.OnInit(
                    VideoLaunchData(
                        links = listOf(primary, alternate),
                        initialIndex = 0,
                        title = "Windows MPV failover qualification",
                        subtitles = emptyList(),
                        startPositionMs = SEEDED_POSITION_MS,
                        history = WatchHistory(
                            parentId = "native-failover-qualification",
                            showName = "Windows MPV failover qualification",
                            showUrl = "",
                            apiName = "Offline",
                            posterUrl = null,
                            episodeThumbnailUrl = null,
                            screenshotUrl = null,
                            episode = null,
                            season = null,
                            episodeId = null,
                            position = 0L,
                            duration = 0L,
                        ),
                    ),
                ),
            )

            val initialProbe = withTimeout(5_000L) {
                viewModel.uiState.first { (it.phase as? PlayerPhase.Probing)?.link?.url == primaryUrl }
            }
            assertEquals(SEEDED_POSITION_MS, initialProbe.launchData?.startPositionMs)

            val alternateStartMs = withTimeout(90_000L) { alternateReadyAtMs.await() }
            assertTrue(
                alternateStartMs in (SEEDED_POSITION_MS - 8_000L)..(SEEDED_POSITION_MS + 12_000L),
                "MPV alternate time-pos $alternateStartMs ms did not reflect the seeded resume at $SEEDED_POSITION_MS ms",
            )

            val playingAlternate = withTimeout(5_000L) {
                viewModel.uiState.first { (it.phase as? PlayerPhase.Playing)?.link?.url == alternateUrl }
            }
            assertEquals(SEEDED_POSITION_MS, playingAlternate.launchData?.startPositionMs)
            assertEquals(primaryUrl, playingAlternate.failedLinks.keys.single())

            val outputEvidence = withTimeout(10_000L) {
                while (true) {
                    val decoderFps = engine.getPropertyDouble("estimated-vf-fps", -1.0)
                    val width = engine.getPropertyString("video-params/w")?.toIntOrNull() ?: 0
                    val height = engine.getPropertyString("video-params/h")?.toIntOrNull() ?: 0
                    val streamPosition = engine.getPropertyString("stream-pos")?.toLongOrNull() ?: 0L
                    if (decoderFps > 0.0 && width > 0 && height > 0 && streamPosition > 0L) {
                        return@withTimeout DecoderOutputEvidence(decoderFps, width, height, streamPosition)
                    }
                    delay(100L)
                }
                error("unreachable")
            }
            assertTrue(outputEvidence.decoderFps > 0.0, "MPV did not report decoded video output")
            assertTrue(outputEvidence.width > 0 && outputEvidence.height > 0, "MPV did not report decoded video dimensions")
            assertTrue(outputEvidence.streamPosition > 0L, "MPV did not pass alternate media bytes to the decoder")

            val advancedPosition = withTimeout(10_000L) {
                while (true) {
                    val advanced = alternatePositionSamples.firstOrNull { it >= alternateStartMs + 1_000L }
                    if (advanced != null) return@withTimeout advanced
                    delay(100L)
                }
                error("unreachable")
            }
            assertTrue(advancedPosition > alternateStartMs, "Alternate playback timeline did not advance")

            val requests = observations.sortedBy(HttpObservation::sequence)
            val primaryRequests = requests.filter { it.path == "/primary" }
            val alternateRequests = requests.filter { it.path == "/alternate" }
            assertTrue(primaryRequests.size >= 3, "MPV did not exercise the primary retry budget: $primaryRequests")
            assertTrue(primaryRequests.all { it.status == 503 }, "The primary fixture did not consistently fail with 503")
            val firstAlternateOrder = alternateRequests.minOfOrNull(HttpObservation::sequence)
                ?: error("MPV never requested the alternate fixture")
            assertTrue(primaryRequests.maxOf(HttpObservation::sequence) < firstAlternateOrder, "Alternate was requested before primary retries completed")
            assertTrue(
                alternateRequests.any { it.range != null && it.status == 206 },
                "MPV did not issue a successful byte-range request against the alternate fixture: $alternateRequests",
            )
            assertTrue(alternateRequests.all { it.status == 200 || it.status == 206 }, "Alternate returned an invalid HTTP response: $alternateRequests")

            println(
                "Native MPV failover qualified: primary503=${primaryRequests.size}, " +
                    "alternateRequests=${alternateRequests.size}, alternateStartMs=$alternateStartMs, " +
                    "advancedPositionMs=$advancedPosition, decoderFps=${outputEvidence.decoderFps}, " +
                    "videoSize=${outputEvidence.width}x${outputEvidence.height}, streamPosition=${outputEvidence.streamPosition}",
            )
        } finally {
            driverJob?.cancel()
            engine.destroy()
            viewModel.dispose()
            scope.cancel()
            server.stop(0)
        }
    }

    private data class HttpObservation(
        val sequence: Long,
        val path: String,
        val range: String?,
        val status: Int,
    )

    private data class ByteSpan(val start: Long, val endInclusive: Long)

    private data class DecoderOutputEvidence(
        val decoderFps: Double,
        val width: Int,
        val height: Int,
        val streamPosition: Long,
    )

    private fun serveByteRangeFixture(
        exchange: HttpExchange,
        fixture: ByteArray,
        record: (status: Int, range: String?) -> Unit,
    ) {
        val rangeHeader = exchange.requestHeaders.getFirst("Range")
        val requestedRange = rangeHeader?.let { parseRange(it, fixture.size.toLong()) }
        val status = when {
            rangeHeader != null && requestedRange == null -> 416
            requestedRange != null -> 206
            else -> 200
        }
        record(status, rangeHeader)
        exchange.responseHeaders.add("Accept-Ranges", "bytes")
        exchange.responseHeaders.add("Content-Type", "video/webm")
        exchange.responseHeaders.add("Cache-Control", "no-store")
        if (status == 416) {
            exchange.responseHeaders.add("Content-Range", "bytes */${fixture.size}")
            exchange.sendResponseHeaders(416, -1)
            exchange.close()
            return
        }

        val span = requestedRange ?: ByteSpan(0L, fixture.lastIndex.toLong())
        if (requestedRange != null) {
            exchange.responseHeaders.add("Content-Range", "bytes ${span.start}-${span.endInclusive}/${fixture.size}")
        }
        val contentLength = span.endInclusive - span.start + 1L
        if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
            exchange.responseHeaders.add("Content-Length", contentLength.toString())
            exchange.sendResponseHeaders(status, -1)
        } else {
            exchange.sendResponseHeaders(status, contentLength)
            exchange.responseBody.use { body ->
                body.write(fixture, span.start.toInt(), contentLength.toInt())
            }
        }
        exchange.close()
    }

    private fun parseRange(header: String, contentLength: Long): ByteSpan? {
        val match = Regex("(?i)^bytes=(\\d*)-(\\d*)$").matchEntire(header.trim()) ?: return null
        val startText = match.groupValues[1]
        val endText = match.groupValues[2]
        if (startText.isEmpty() && endText.isEmpty()) return null
        val start = if (startText.isEmpty()) {
            val suffixLength = endText.toLongOrNull()?.takeIf { it > 0 } ?: return null
            (contentLength - suffixLength).coerceAtLeast(0L)
        } else {
            startText.toLongOrNull() ?: return null
        }
        if (start >= contentLength) return null
        val end = if (endText.isEmpty()) contentLength - 1L else (endText.toLongOrNull() ?: return null).coerceAtMost(contentLength - 1L)
        return if (end >= start) ByteSpan(start, end) else null
    }

    @Suppress("DEPRECATION")
    private fun createLink(name: String, quality: Int, url: String) =
        ExtractorLink(
            source = "NativeFailoverQualification",
            name = name,
            url = url,
            referer = "",
            quality = quality,
            type = ExtractorLinkType.VIDEO,
        )

    private fun findCandidateFixture(): Path {
        val relatives = listOf(
            Path.of("android", "app", "src", "androidTest", "assets", FIXTURE_NAME),
            Path.of(
                "local-releases",
                "1.0.0.36-final-candidate-20261226",
                "evidence",
                "fixtures",
                FIXTURE_NAME,
            ),
        )
        var directory: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize()
        repeat(8) {
            for (relative in relatives) {
                val candidate = directory?.resolve(relative)
                if (candidate != null && Files.isRegularFile(candidate)) return candidate
            }
            directory = directory?.parent
        }
        error(
            "Candidate fixture is missing. Expected $FIXTURE_NAME in the checked-in Android test assets " +
                "or local release evidence.",
        )
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val FIXTURE_NAME = "WIKITONGUES-Sai-speaking-Tamil.webm"
        private const val FIXTURE_SHA256 = "90f123e6953ada0b3f902bef9ad7d2218c4a28b7891f5cf11bb1d73864a59a28"
        private const val SEEDED_POSITION_MS = 42_500L
    }
}
