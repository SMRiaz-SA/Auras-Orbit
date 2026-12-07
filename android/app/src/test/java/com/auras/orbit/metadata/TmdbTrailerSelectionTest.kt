package com.auras.orbit.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import android.view.KeyEvent

class TmdbTrailerSelectionTest {
    @Test
    fun candidateRankingPrefersMatchingLanguageAndRegionButRetainsOtherLocales() {
        val candidates = listOf(
            trailer("A0000000001", "other-language", "es", "MX"),
            trailer("B0000000002", "global", "", ""),
            trailer("C0000000003", "english-other-region", "en", "GB"),
            trailer("D0000000004", "us-other-language", "fr", "US"),
            trailer("E0000000005", "exact-locale", "en", "US"),
        )

        val ranked = TmdbTrailerCandidateRanking.rank(candidates, "en", "US")

        assertEquals(
            listOf("exact-locale", "english-other-region", "us-other-language", "global", "other-language"),
            ranked.map { it.name },
        )
    }

    @Test
    fun embedPageUsesOnlyValidatedIdsAndTriesNextCandidateOnPlayerError() {
        val first = trailer("A0000000001", "Ignored <script>", "en", "US")
        val second = trailer("B0000000002", "Fallback", "en", "US")

        val html = createYouTubeTrailerEmbedHtml(listOf(first, second))

        assertTrue(html.contains("A0000000001"))
        assertTrue(html.contains("B0000000002"))
        assertFalse(html.contains("Ignored <script>"))
        assertTrue(html.contains("function onPlayerError"))
        assertTrue(html.contains("loadVideoById"))
        assertTrue(html.contains("function tryNextCandidate"))
        assertTrue(html.contains("window.setTimeout(tryNextCandidate, 20000)"))
        assertTrue(html.contains("function armPlayerStartupTimeout"))
        assertTrue(html.contains("window.setTimeout(onPlayerStartupTimeout, 20000)"))
        assertTrue(html.contains(
            "if (!trailerUnavailable && !trailerPlayerReady) showUnavailable();"))
        val playerStateHandler = html.substringAfter("function onPlayerStateChange")
            .substringBefore("function onPlayerError")
        assertTrue(playerStateHandler.contains("if (event.data === 1) clearCandidateTimeout()"))
        assertTrue(playerStateHandler.contains("event.data === 3) armCandidateTimeout()"))
        assertTrue(playerStateHandler.contains("event.data === 5 && candidateTimeout === null"))
        assertTrue(html.contains("playerVars:{controls:0, fs:0, disablekb:1, playsinline:1, rel:0"))
        assertFalse(html.contains("controls:1"))
        assertFalse(html.contains("fs:1"))
        assertTrue(html.contains("Trailer unavailable. Press Back to return."))
        assertTrue(html.contains("window.orbitTrailerCommand"))
        assertTrue(html.contains("seekTo"))
        assertTrue(html.contains("pauseVideo"))
        assertTrue(html.contains("playVideo"))
        assertTrue(html.contains("getPlayerState"))
        assertFalse(html.contains("window.open"))
        assertFalse(html.contains("intent:"))
    }

    @Test
    fun unavailableEmbedIgnoresLatePlayerCallbacksAndCommands() {
        val html = createYouTubeTrailerEmbedHtml(listOf(
            trailer("A0000000001", "Trailer", "en", "US"),
        ))
        val readyHandler = html.substringAfter("function onPlayerReady(event) {")
            .substringBefore("function onPlayerStateChange")
        val stateHandler = html.substringAfter("function onPlayerStateChange(event) {")
            .substringBefore("function onPlayerError")
        val errorHandler = html.substringAfter("function onPlayerError(event) {")
            .substringBefore("function runTrailerCommand")
        val commandHandler = html.substringAfter("function runTrailerCommand(command) {")
            .substringBefore("window.orbitTrailerCommand")
        val publicCommandHandler = html.substringAfter("window.orbitTrailerCommand = function(command) {")
            .substringBefore("function onYouTubeIframeAPIReady")
        val apiReadyHandler = html.substringAfter("function onYouTubeIframeAPIReady() {")
            .substringBefore("clearPlayerStartupTimeout()")

        assertTrue(html.contains("let trailerUnavailable = false;"))
        assertTrue(html.contains("trailerUnavailable = true;"))
        assertFalse(html.contains("autoplay:1"))
        val unavailableGuard = readyHandler.indexOf("if (trailerUnavailable) return;")
        val playbackCall = readyHandler.indexOf("event.target.playVideo();")
        assertTrue(unavailableGuard >= 0 && playbackCall > unavailableGuard)
        assertTrue(stateHandler.contains("if (trailerUnavailable) return;"))
        assertTrue(errorHandler.contains("if (trailerUnavailable) return;"))
        assertTrue(commandHandler.contains(
            "if (trailerUnavailable || !trailerPlayer || !trailerPlayerReady) return;"))
        assertTrue(publicCommandHandler.contains("if (trailerUnavailable) return;"))
        assertTrue(apiReadyHandler.contains("if (trailerUnavailable) return;"))
    }

    @Test
    fun candidateFallbackWaitsForPlayerReadinessAndStopsAfterPause() {
        val html = createYouTubeTrailerEmbedHtml(listOf(
            trailer("A0000000001", "First", "en", "US"),
            trailer("B0000000002", "Second", "en", "US"),
        ))
        val nextCandidate = html.substringAfter("function tryNextCandidate() {")
            .substringBefore("function onPlayerReady(event) {")
        val readyHandler = html.substringAfter("function onPlayerReady(event) {")
            .substringBefore("function onPlayerStateChange(event) {")
        val stateHandler = html.substringAfter("function onPlayerStateChange(event) {")
            .substringBefore("function onPlayerError(event) {")

        assertTrue("an early error waits for the IFrame player to accept API calls",
            nextCandidate.contains("candidateFallbackPending = true;"))
        assertTrue("player readiness resumes a pending candidate fallback",
            readyHandler.contains("if (candidateFallbackPending)"))
        assertTrue("fallback starts before a fresh candidate timeout is armed",
            readyHandler.indexOf("tryNextCandidate();")
                < readyHandler.indexOf("armCandidateTimeout();"))
        assertTrue("a user-paused trailer cancels its candidate timeout",
            stateHandler.contains("event.data === 2) clearCandidateTimeout()"))
    }

    @Test
    fun remoteCommandScriptsAreLimitedToPlayerApiCommands() {
        assertEquals(
            "window.orbitTrailerCommand('seekBackward')",
            createYouTubeTrailerCommandScript(YouTubeTrailerCommand.SEEK_BACKWARD),
        )
        assertEquals(
            "window.orbitTrailerCommand('seekForward')",
            createYouTubeTrailerCommandScript(YouTubeTrailerCommand.SEEK_FORWARD),
        )
        assertEquals(
            "window.orbitTrailerCommand('toggle')",
            createYouTubeTrailerCommandScript(YouTubeTrailerCommand.TOGGLE),
        )
        assertEquals(
            "window.orbitTrailerCommand('play')",
            createYouTubeTrailerCommandScript(YouTubeTrailerCommand.PLAY),
        )
        assertEquals(
            "window.orbitTrailerCommand('pause')",
            createYouTubeTrailerCommandScript(YouTubeTrailerCommand.PAUSE),
        )
    }

    @Test
    fun televisionMediaRewindAndFastForwardMapToTheDpadSeekCommands() {
        assertEquals(YouTubeTrailerCommand.SEEK_BACKWARD,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(YouTubeTrailerCommand.SEEK_BACKWARD,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_MEDIA_REWIND))
        assertEquals(YouTubeTrailerCommand.SEEK_FORWARD,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(YouTubeTrailerCommand.SEEK_FORWARD,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        assertEquals(YouTubeTrailerCommand.TOGGLE,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(YouTubeTrailerCommand.TOGGLE,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_ENTER))
        assertEquals(YouTubeTrailerCommand.TOGGLE,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(YouTubeTrailerCommand.PLAY,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertEquals(YouTubeTrailerCommand.PAUSE,
            youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertEquals(null, youtubeTrailerCommandForKeyCode(KeyEvent.KEYCODE_BACK))
    }

    @Test
    fun mainFramePolicyKeepsNavigationOnBoundedHttpsYoutubeHosts() {
        assertTrue(isAllowedYouTubeTrailerMainFrameNavigation(
            "https://www.youtube.com/watch?v=A0000000001"))
        assertTrue(isAllowedYouTubeTrailerMainFrameNavigation(
            "https://www.youtube-nocookie.com/embed/A0000000001"))
        assertFalse(isAllowedYouTubeTrailerMainFrameNavigation(
            "http://www.youtube.com/watch?v=A0000000001"))
        assertFalse(isAllowedYouTubeTrailerMainFrameNavigation(
            "https://www.youtube.com.attacker.invalid/watch?v=A0000000001"))
        assertFalse(isAllowedYouTubeTrailerMainFrameNavigation(
            "intent://www.youtube.com/watch?v=A0000000001"))
        assertFalse(isAllowedYouTubeTrailerMainFrameNavigation(
            "https://example.com/watch?v=A0000000001"))
    }

    private fun trailer(key: String, name: String, language: String, country: String) =
        TmdbTrailerVideo(key, name, language, country)
}
