package com.auras.orbit.providers;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProviderHandoffLifetimeTest {
    @Test public void navigationAndNewHandoffsRevokeOldTokens() {
        long first = ProviderHandoffLifetime.begin();
        assertTrue(ProviderHandoffLifetime.isCurrent(first));
        long second = ProviderHandoffLifetime.begin();
        assertFalse(ProviderHandoffLifetime.isCurrent(first));
        ProviderHandoffLifetime.invalidate(first);
        assertTrue(ProviderHandoffLifetime.isCurrent(second));
        ProviderHandoffLifetime.invalidate();
        assertFalse(ProviderHandoffLifetime.isCurrent(second));
    }
}
