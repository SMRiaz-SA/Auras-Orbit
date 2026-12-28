package com.auras.orbit.player;

import org.junit.Test;
import static org.junit.Assert.*;

public class PlaybackCompletionPolicyTest {
    @Test public void thresholdIsExactAndUnknownDurationCannotComplete() {
        assertFalse(PlaybackCompletionPolicy.reachesThreshold(89_999, 100_000));
        assertTrue(PlaybackCompletionPolicy.reachesThreshold(90_000, 100_000));
        assertTrue(PlaybackCompletionPolicy.reachesThreshold(99_000, 100_000));
        assertFalse(PlaybackCompletionPolicy.reachesThreshold(50_000, 0));
        assertFalse(PlaybackCompletionPolicy.reachesThreshold(29_000, 29_000));
        assertTrue(PlaybackCompletionPolicy.reachesThreshold(Long.MAX_VALUE, Long.MAX_VALUE));
    }
    @Test public void creditsMustBeCredibleAndNearTheEnd() {
        assertTrue(PlaybackCompletionPolicy.reachesEndCredits(85_000, 100_000, 85_000, 99_000));
        assertFalse(PlaybackCompletionPolicy.reachesEndCredits(84_999, 100_000, 85_000, 99_000));
        assertFalse(PlaybackCompletionPolicy.reachesEndCredits(15_000, 100_000, 10_000, 99_000));
        assertFalse(PlaybackCompletionPolicy.reachesEndCredits(85_000, 100_000, 85_000, 90_000));
        assertFalse(PlaybackCompletionPolicy.reachesEndCredits(90_000, 100_000, 85_000, 110_000));
    }
}
