package com.auras.orbit.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertTrue(html.contains("playerVars:{controls:1, fs:1, playsinline:1, rel:0"))
        assertTrue(html.contains("iframe:focus { outline: none; }"))
        assertFalse(html.contains("disablekb:1"))
        assertTrue(html.contains("Trailer unavailable. Press Back to return."))
        assertTrue(html.contains("playVideo"))
        assertFalse(html.contains("orbitTrailerCommand"))
        assertFalse(html.contains("seekTo"))
        assertFalse(html.contains("pauseVideo"))
        assertFalse(html.contains("window.open"))
        assertFalse(html.contains("intent:"))
    }

    @Test
    fun televisionUsesOrbitControlsOutsideTheYouTubePlayer() {
        val html = createYouTubeTrailerEmbedHtml(listOf(
            trailer("A0000000001", "Trailer", "en", "US")
        ), television = true)
        assertTrue(html.contains("controls:0, disablekb:1, fs:0"))
        assertTrue(html.contains("event.target.getIframe().tabIndex = -1"))
        assertTrue(html.contains("function orbitTrailerAction(action)"))
        assertTrue(html.contains("trailerPlayer.pauseVideo()"))
        assertTrue(html.contains("trailerPlayer.seekTo("))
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
