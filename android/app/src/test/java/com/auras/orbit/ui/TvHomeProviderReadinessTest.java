package com.auras.orbit.ui;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class TvHomeProviderReadinessTest {
    @Test public void waitsOnlyForScopedStremioWhileManifestRefreshIsRunning() {
        String scopedId = "stremio-0123456789abcdef0123456789abcdef";
        assertTrue(OrbitShellActivity.TvHomeProviderReadiness.shouldWait(true, scopedId));
        assertFalse(OrbitShellActivity.TvHomeProviderReadiness.shouldWait(false, scopedId));
        assertFalse(OrbitShellActivity.TvHomeProviderReadiness.shouldWait(true, null));
        assertFalse(OrbitShellActivity.TvHomeProviderReadiness.shouldWait(true, "cs3-provider"));
        assertFalse(OrbitShellActivity.TvHomeProviderReadiness.shouldWait(true, "stremio-invalid"));
        assertFalse(OrbitShellActivity.TvHomeProviderReadiness.shouldWait(true,
                "stremio-0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"));
    }
}
