package com.auras.orbit.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProviderCardRetentionTest {
    @Test public void expiryIsNotExtendedByReading() {
        ProviderCardRetention retention = new ProviderCardRetention(2);
        assertNull(retention.remember("a/1", 0, 60));
        assertFalse(retention.expire("a/1", 59));
        assertTrue(retention.expire("a/1", 60));
        assertFalse(retention.expire("a/1", 61));
    }

    @Test public void capacityEvictsLeastRecentlyUsedAndPrefixInvalidationIsScoped() {
        ProviderCardRetention retention = new ProviderCardRetention(2);
        retention.remember("a/1", 0, 100);
        retention.remember("b/1", 0, 100);
        assertFalse(retention.expire("a/1", 1));
        assertEquals("b/1", retention.remember("a/2", 2, 100));
        retention.removePrefix("a/");
        assertNull(retention.remember("c/1", 3, 100));
        assertNull(retention.remember("d/1", 3, 100));
        retention.clear();
        assertNull(retention.remember("e/1", 4, 100));
    }
}
