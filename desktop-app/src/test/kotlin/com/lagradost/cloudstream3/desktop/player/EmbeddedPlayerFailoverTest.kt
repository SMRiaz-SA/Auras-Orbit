package com.lagradost.cloudstream3.desktop.player

import com.lagradost.cloudstream3.desktop.ui.VideoLaunchData
import com.lagradost.cloudstream3.desktop.ui.screens.player.EmbeddedPlayerViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiEvent
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.common.storage.WatchHistory
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertIs

class EmbeddedPlayerFailoverTest {
    @Test
    fun terminalPrimaryFailureAutomaticallyProbesReachableAlternateAtCurrentPosition() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/primary") { exchange ->
            exchange.sendResponseHeaders(503, -1)
            exchange.close()
        }
        server.createContext("/alternate") { exchange ->
            val payload = "reachable".toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()

        val viewModel = EmbeddedPlayerViewModel()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val primary = createLink("Primary", Qualities.P1080.value, "$baseUrl/primary")
            val alternate = createLink("Alternate", Qualities.P720.value, "$baseUrl/alternate")
            assertEquals(503, responseCode(primary.url), "The primary fixture must fail")
            assertEquals(200, responseCode(alternate.url), "The alternate fixture must be reachable")

            viewModel.onEvent(
                PlayerUiEvent.OnInit(
                    VideoLaunchData(
                        links = listOf(primary, alternate),
                        initialIndex = 0,
                        title = "Failover fixture",
                        subtitles = emptyList(),
                        startPositionMs = 0L,
                        history = WatchHistory(
                            parentId = "failover-test",
                            showName = "Failover fixture",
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

            val firstProbe = assertIs<PlayerPhase.Probing>(viewModel.uiState.value.phase)
            assertEquals(primary.url, firstProbe.link.url)

            repeat(3) { attempt ->
                val state = viewModel.uiState.value
                val active = state.activeLink ?: error("Expected primary to remain active through retry $attempt")
                assertEquals(primary.url, active.url)
                if (attempt == 2) {
                    viewModel.playerState._positionMs.value = 42_500L
                }
                viewModel.onEvent(
                    PlayerUiEvent.OnPlaybackError(
                        generation = state.playbackGeneration,
                        failedUrl = primary.url,
                        reason = "Primary endpoint returned HTTP 503",
                    ),
                )
            }

            val fallbackState = runBlocking {
                withTimeout(3_000L) {
                    viewModel.uiState.first { state ->
                        (state.phase as? PlayerPhase.Probing)?.link?.url == alternate.url
                    }
                }
            }
            val fallback = assertIs<PlayerPhase.Probing>(fallbackState.phase)
            assertEquals(alternate.url, fallback.link.url)
            assertEquals(42_500L, fallbackState.launchData?.startPositionMs)
            assertEquals("Primary endpoint returned HTTP 503", fallbackState.failedLinks[primary.url])
        } finally {
            viewModel.dispose()
            server.stop(0)
        }
    }

    @Suppress("DEPRECATION")
    private fun createLink(name: String, quality: Int, url: String) =
        ExtractorLink(
            source = "FailoverTest",
            name = name,
            url = url,
            referer = "",
            quality = quality,
            type = ExtractorLinkType.VIDEO,
        )

    private fun responseCode(url: String): Int =
        (URI(url).toURL().openConnection() as HttpURLConnection).run {
            try {
                connectTimeout = 1_000
                readTimeout = 1_000
                requestMethod = "GET"
                responseCode
            } finally {
                disconnect()
            }
        }
}
