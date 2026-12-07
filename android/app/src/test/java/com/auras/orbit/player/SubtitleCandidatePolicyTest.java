package com.auras.orbit.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class SubtitleCandidatePolicyTest {
    @Test public void unsafeCandidatesAreCountedAsSkipped() {
        assertTrue(SubtitleCandidatePolicy.shouldCountAsSkipped(false, false, true));
        assertTrue(SubtitleCandidatePolicy.shouldCountAsSkipped(true, false, true));
        assertTrue(SubtitleCandidatePolicy.shouldCountAsSkipped(true, true, false));
        assertFalse(SubtitleCandidatePolicy.shouldCountAsSkipped(true, true, true));
    }
}
