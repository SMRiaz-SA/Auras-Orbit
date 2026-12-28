package com.lagradost.cloudstream3.desktop.player

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MpvPlaybackCompletionTest {
    @Test fun delayedRetryRunsWithoutAnotherEofAndCannotCrossSources() {
        val retry = MpvRetryDeadline()
        retry.schedule(4, 1_500)
        assertFalse(retry.takeDue(4, 1_499))
        assertTrue(retry.takeDue(4, 1_500))
        assertFalse(retry.takeDue(4, 2_000))
        retry.schedule(4, 3_000)
        assertFalse(retry.takeDue(5, 4_000))
        assertFalse(retry.takeDue(4, 4_000))
        retry.schedule(5, 5_000)
        retry.cancel()
        assertFalse(retry.takeDue(5, 5_000))
    }

    @Test fun liveNameHeuristicCannotChangeVodLifecycle() {
        val vod = MpvSourcePolicy.forLink(false, "Delivery", "https://example.test/delivery/video")
        assertFalse(vod.live)
        assertTrue(vod.liveCache)
        assertTrue(MpvSourcePolicy.forLink(true, "Channel", "https://example.test/feed").live)
    }

    @Test fun liveEofIsThrottledAndFailsOnceAfterThreeReconnects() {
        val recovery = MpvLiveEofRecovery()
        assertEquals(MpvLiveEofRecovery.Action.RELOAD, recovery.onEof(0))
        assertEquals(MpvLiveEofRecovery.Action.WAIT, recovery.onEof(100))
        assertEquals(MpvLiveEofRecovery.Action.RELOAD, recovery.onEof(1_500))
        assertEquals(MpvLiveEofRecovery.Action.RELOAD, recovery.onEof(3_000))
        assertEquals(MpvLiveEofRecovery.Action.FAILED, recovery.onEof(4_500))
        assertEquals(MpvLiveEofRecovery.Action.WAIT, recovery.onEof(6_000))
    }

    @Test fun stableLivePlaybackRestoresReconnectBudget() {
        val recovery = MpvLiveEofRecovery()
        assertEquals(MpvLiveEofRecovery.Action.RELOAD, recovery.onEof(0))
        for (second in 0..16) recovery.observePosition(second.toDouble(), 2_000L + second * 1_000L)
        assertEquals(MpvLiveEofRecovery.Action.RELOAD, recovery.onEof(19_000))
        assertEquals(MpvLiveEofRecovery.Action.RELOAD, recovery.onEof(20_500))
        assertEquals(MpvLiveEofRecovery.Action.RELOAD, recovery.onEof(22_000))
        assertEquals(MpvLiveEofRecovery.Action.FAILED, recovery.onEof(23_500))
    }

    @Test fun loadedWithoutAdvancingFailsAndDoesNotFinishTwice() {
        val completion = MpvPlaybackCompletion()
        assertFalse(completion.observePosition(0.0))
        assertFalse(completion.observePosition(0.0))
        assertEquals(MpvPlaybackCompletion.Decision.FAILED, completion.eof(0.0, 100.0))
        completion.allowNextEof()
        assertNull(completion.eof(0.0, 100.0))
        assertFalse(completion.reportError())
    }

    @Test fun resumeAndSeekRequireAdvancingPlaybackBeforeReady() {
        val completion = MpvPlaybackCompletion()
        assertFalse(completion.observePosition(0.0))
        assertFalse(completion.observePosition(120.0))
        completion.discontinuity()
        assertFalse(completion.observePosition(121.0))
        assertTrue(completion.observePosition(121.1))
    }

    @Test fun interruptedPlaybackFailsAndNextFileCanFinish() {
        val completion = MpvPlaybackCompletion()
        completion.observePosition(0.0)
        completion.observePosition(1.0)
        assertEquals(MpvPlaybackCompletion.Decision.FAILED, completion.eof(1.0, 100.0))
        completion.reset()
        completion.observePosition(98.0)
        completion.observePosition(99.0)
        assertEquals(MpvPlaybackCompletion.Decision.FINISHED, completion.eof(99.0, 100.0))
        assertNull(completion.eof(100.0, 100.0))
    }

    @Test fun unknownDurationCanFinishAfterProgressAndExplicitErrorsAreReportedOnce() {
        val completion = MpvPlaybackCompletion()
        completion.observePosition(Double.NaN)
        completion.observePosition(0.0)
        completion.observePosition(0.2)
        assertEquals(MpvPlaybackCompletion.Decision.FINISHED, completion.eof(0.2, 0.0))
        completion.reset()
        assertTrue(completion.reportError())
        assertNull(completion.eof(0.0, 0.0))
    }
}
