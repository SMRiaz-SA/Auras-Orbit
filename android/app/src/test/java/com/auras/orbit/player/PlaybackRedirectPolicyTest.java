package com.auras.orbit.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class PlaybackRedirectPolicyTest {
    @Test public void followsSameOriginRedirectsWithoutChangingHeaderPolicy() {
        assertEquals(PlaybackRedirectPolicy.Decision.SAME_ORIGIN,
                PlaybackRedirectPolicy.decide(
                        "https://media.example/watch.m3u8",
                        "https://media.example/live/master.m3u8"));
        assertEquals(PlaybackRedirectPolicy.Decision.SAME_ORIGIN,
                PlaybackRedirectPolicy.decide(
                        "http://media.example/watch.m3u8",
                        "http://media.example/live/master.m3u8"));
    }

    @Test public void followsCrossOriginRedirectOnlyBetweenHttpsOriginsAndStripsHeaders() {
        assertEquals(PlaybackRedirectPolicy.Decision.CROSS_ORIGIN_STRIP_HEADERS,
                PlaybackRedirectPolicy.decide(
                        "https://media.example/watch.m3u8",
                        "https://cdn.example/live/master.m3u8"));
        assertEquals(PlaybackRedirectPolicy.Decision.CROSS_ORIGIN_STRIP_HEADERS,
                PlaybackRedirectPolicy.decide(
                        "https://media.example:443/watch.m3u8",
                        "https://cdn.example:443/live/master.m3u8"));
    }

    @Test public void rejectsCleartextCrossOriginAndProtocolDowngradeRedirects() {
        assertEquals(PlaybackRedirectPolicy.Decision.REJECT,
                PlaybackRedirectPolicy.decide(
                        "http://media.example/watch.m3u8",
                        "http://cdn.example/live/master.m3u8"));
        assertEquals(PlaybackRedirectPolicy.Decision.REJECT,
                PlaybackRedirectPolicy.decide(
                        "http://media.example/watch.m3u8",
                        "https://cdn.example/live/master.m3u8"));
        assertEquals(PlaybackRedirectPolicy.Decision.REJECT,
                PlaybackRedirectPolicy.decide(
                        "https://media.example/watch.m3u8",
                        "http://cdn.example/live/master.m3u8"));
    }

    @Test public void rejectsInvalidAndCredentialBearingRedirectTargets() {
        assertEquals(PlaybackRedirectPolicy.Decision.REJECT,
                PlaybackRedirectPolicy.decide(
                        "https://media.example/watch.m3u8",
                        "file:///sdcard/live.m3u8"));
        assertEquals(PlaybackRedirectPolicy.Decision.REJECT,
                PlaybackRedirectPolicy.decide(
                        "https://media.example/watch.m3u8",
                        "https://user:password@cdn.example/live/master.m3u8"));
        assertEquals(PlaybackRedirectPolicy.Decision.REJECT,
                PlaybackRedirectPolicy.decide("not a url", "https://cdn.example/live.m3u8"));
    }

    @Test public void crossOriginRedirectKeepsInterceptorDisabledForFreshDataSources() {
        PlaybackRedirectPolicy.ProviderInterceptorGate gate =
                new PlaybackRedirectPolicy.ProviderInterceptorGate();

        assertTrue(gate.allows(true, false));
        assertTrue(gate.allows(false, false));
        gate.onRedirect(PlaybackRedirectPolicy.Decision.CROSS_ORIGIN_STRIP_HEADERS);

        // A new Media3 data source from the same factory must inherit the deny state.
        assertFalse(gate.allows(false, false));
        assertFalse(gate.allows(true, false));
        assertFalse(gate.allows(true, true));
    }

    @Test public void sameOriginRedirectKeepsExistingInterceptorPolicy() {
        PlaybackRedirectPolicy.ProviderInterceptorGate gate =
                new PlaybackRedirectPolicy.ProviderInterceptorGate();

        gate.onRedirect(PlaybackRedirectPolicy.Decision.SAME_ORIGIN);

        assertTrue(gate.allows(true, false));
        assertTrue(gate.allows(false, false));
        assertFalse(gate.allows(false, true));
    }

    @Test public void admittedInterceptorRequestIsRejectedIfGateClosesBeforeNetwork() {
        PlaybackRedirectPolicy.ProviderInterceptorGate gate =
                new PlaybackRedirectPolicy.ProviderInterceptorGate();

        boolean admitted = gate.admitsProviderInterceptor(true);
        assertTrue(admitted);
        gate.onRedirect(PlaybackRedirectPolicy.Decision.CROSS_ORIGIN_STRIP_HEADERS);

        assertTrue(gate.mustRejectBeforeNetwork(admitted));
    }

    @Test public void requestCreatedAfterGateClosesSkipsHookWithoutStaleAdmissionRejection() {
        PlaybackRedirectPolicy.ProviderInterceptorGate gate =
                new PlaybackRedirectPolicy.ProviderInterceptorGate();
        gate.onRedirect(PlaybackRedirectPolicy.Decision.CROSS_ORIGIN_STRIP_HEADERS);

        boolean requestEligible = gate.allows(false, false);
        boolean admitted = gate.admitsProviderInterceptor(requestEligible);

        assertFalse(requestEligible);
        assertFalse(admitted);
        assertFalse(gate.mustRejectBeforeNetwork(admitted));
    }
}
