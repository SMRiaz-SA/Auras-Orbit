package com.auras.orbit.ui;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ProviderTitleArtworkDisplayPolicyTest {
    @Test
    public void posterIsHiddenUntilArtworkLookupsSettleButBackdropCanShowImmediately() {
        assertFalse(ProviderTitleArtworkDisplayPolicy.shouldDisplay(
                "https://images.example/poster.jpg", false, true));
        assertTrue(ProviderTitleArtworkDisplayPolicy.shouldDisplay(
                "https://images.example/poster.jpg", false, false));
        assertTrue(ProviderTitleArtworkDisplayPolicy.shouldDisplay(
                "https://images.example/backdrop.jpg", true, true));
        assertFalse(ProviderTitleArtworkDisplayPolicy.shouldDisplay("", true, false));
    }

    @Test
    public void loadedDetailsBackdropTakesPrecedenceAndSeedBackdropIsFallback() {
        assertEquals("details-backdrop", ProviderTitleArtworkDisplayPolicy.preferredBackdrop(
                "details-backdrop", "seed-backdrop"));
        assertEquals("seed-backdrop", ProviderTitleArtworkDisplayPolicy.preferredBackdrop(
                "", "seed-backdrop"));
        assertEquals("", ProviderTitleArtworkDisplayPolicy.preferredBackdrop(null, null));
    }
}
