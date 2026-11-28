package com.auras.orbit.ui;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;

import org.junit.Test;

public final class WeakPendingImageRequestsTest {
    @Test public void waiterOverflowIsReportedInsteadOfSilentlyDroppingTheView() {
        WeakPendingImageRequests<Object> requests = new WeakPendingImageRequests<>(2);
        Object first = new Object();
        Object second = new Object();
        Object overflow = new Object();

        assertEquals(WeakPendingImageRequests.JoinResult.STARTED,
                requests.startOrJoin("same-artwork", first));
        assertEquals(WeakPendingImageRequests.JoinResult.JOINED,
                requests.startOrJoin("same-artwork", second));
        assertEquals(WeakPendingImageRequests.JoinResult.REJECTED,
                requests.startOrJoin("same-artwork", overflow));
        assertEquals(Arrays.asList(first, second), requests.complete("same-artwork"));
        assertEquals(WeakPendingImageRequests.JoinResult.STARTED,
                requests.startOrJoin("same-artwork", overflow));
    }
}
