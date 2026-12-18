package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class PlaybackArtifactProvenanceTest {
    private static final String A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    @Test public void matchesCapturedRegistrationAndHook() {
        assertEquals(A, PlaybackArtifactProvenance.resolve(A, A.toUpperCase(java.util.Locale.ROOT)));
        assertEquals(A, PlaybackArtifactProvenance.resolve(A, ""));
        assertEquals(B, PlaybackArtifactProvenance.resolve("", B));
    }

    @Test public void missingInvalidOrConflictingEvidenceNeverLeaksInput() {
        assertEquals("unknown", PlaybackArtifactProvenance.resolve(null, ""));
        assertEquals("unknown", PlaybackArtifactProvenance.resolve("invalid\ninput", B));
        assertEquals("conflict", PlaybackArtifactProvenance.resolve(A, B));
    }
}
