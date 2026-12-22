package com.lagradost.cloudstream3.desktop.player

import com.lagradost.cloudstream3.desktop.ui.screens.player.acceptsPlaybackAttempt
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerPhase
import com.lagradost.cloudstream3.desktop.ui.screens.player.contract.PlayerUiState
import com.lagradost.cloudstream3.desktop.ui.screens.player.isCurrentProbe
import com.lagradost.cloudstream3.desktop.ui.screens.player.isCurrentSource
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerSourceSelectionTest {
    @Suppress("DEPRECATION")
    private val link = ExtractorLink(
        source = "Test",
        name = "Source",
        url = "https://example.test/a.m3u8",
        referer = "",
        quality = 0,
        type = ExtractorLinkType.M3U8,
    )

    @Test fun repeatedSelectionIsIgnoredWhileProbingOrPlaying() {
        for (phase in listOf(PlayerPhase.Probing(link, false), PlayerPhase.Playing(link, false))) {
            assertTrue(phase.isCurrentSource(link.url))
            assertFalse(phase.isCurrentSource("https://example.test/b.m3u8"))
        }
    }

    @Test fun sameSourceCanBeSelectedAgainAfterFailure() {
        assertFalse(PlayerPhase.Idle.isCurrentSource(link.url))
        assertFalse(PlayerPhase.Exhausted("failed", emptyMap(), "").isCurrentSource(link.url))
    }

    @Test fun staleCallbacksCannotAcceptAReattemptOfTheSameUrl() {
        val retry = PlayerUiState(
            phase = PlayerPhase.Probing(link, stillScraping = false, isRetry = true),
            playbackGeneration = 12L,
        )
        assertFalse(retry.acceptsPlaybackAttempt(11L))
        assertTrue(retry.acceptsPlaybackAttempt(12L))
        assertFalse(
            retry.copy(phase = PlayerPhase.Exhausted("failed", emptyMap(), ""))
                .acceptsPlaybackAttempt(12L),
        )
    }

    @Test fun timeoutOnlyAppliesToTheCurrentProbingAttempt() {
        val probing = PlayerUiState(
            phase = PlayerPhase.Probing(link, stillScraping = false),
            playbackGeneration = 12L,
        )
        assertTrue(probing.isCurrentProbe(12L, link.url))
        assertFalse(probing.isCurrentProbe(11L, link.url))
        assertFalse(probing.isCurrentProbe(12L, "https://example.test/b.m3u8"))
        assertFalse(probing.copy(phase = PlayerPhase.Playing(link, false)).isCurrentProbe(12L, link.url))
    }
}
