package com.auras.orbit.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HomeFeaturedArtworkFallbackTest {
    @Test public void failedCatalogAllowsOneProviderAttemptAndLateDetails() {
        HomeFeaturedArtworkFallback fallback = new HomeFeaturedArtworkFallback();
        assertTrue(fallback.selectCatalog("catalog"));
        assertFalse(fallback.needsProvider("provider"));
        assertTrue(fallback.catalogFailed("catalog"));
        assertFalse(fallback.needsProvider(""));
        assertFalse(fallback.needsProvider("catalog"));
        assertTrue(fallback.needsProvider("provider"));
        assertFalse(fallback.selectCatalog("catalog"));
        assertFalse(fallback.needsProvider("provider"));
        assertTrue(fallback.needsProvider("details-backdrop"));
    }

    @Test public void obsoleteCatalogFailureCannotChangeNewSelection() {
        HomeFeaturedArtworkFallback fallback = new HomeFeaturedArtworkFallback();
        fallback.selectCatalog("old");
        fallback.selectCatalog("new");
        assertFalse(fallback.catalogFailed("old"));
        assertFalse(fallback.needsProvider("provider"));
        fallback.reset();
        assertFalse(fallback.catalogFailed("new"));
        assertTrue(fallback.needsProvider("provider"));
    }
}
