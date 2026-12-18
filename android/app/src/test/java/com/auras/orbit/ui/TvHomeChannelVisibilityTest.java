package com.auras.orbit.tvhome;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public final class TvHomeChannelVisibilityTest {
    @Test public void failedDispatchRollsBackAndAllowsRetry() {
        List<String> events = new ArrayList<>();
        try {
            TvHomeChannelVisibility.request(() -> { events.add("persist"); return true; },
                    () -> { events.add("dispatch"); throw new IllegalStateException(); },
                    () -> events.add("rollback"));
            fail("Expected dispatch failure");
        } catch (IllegalStateException expected) {}
        assertEquals(Arrays.asList("persist", "dispatch", "rollback"), events);
        TvHomeChannelVisibility.request(() -> { events.add("persist"); return true; },
                () -> events.add("dispatch"), () -> fail("Unexpected rollback"));
        assertEquals(Arrays.asList("persist", "dispatch", "rollback", "persist", "dispatch"), events);
    }

    @Test public void failedPersistenceDoesNotDispatch() {
        List<String> events = new ArrayList<>();
        try {
            TvHomeChannelVisibility.request(() -> false, () -> fail("Unexpected dispatch"),
                    () -> events.add("rollback"));
            fail("Expected persistence failure");
        } catch (IllegalStateException expected) {}
        assertEquals(Arrays.asList("rollback"), events);
    }

    @Test public void rollbackFailureIsReportedWithDispatchFailure() {
        try {
            TvHomeChannelVisibility.request(() -> true,
                    () -> { throw new IllegalStateException("dispatch"); },
                    () -> { throw new IllegalStateException("rollback"); });
            fail("Expected dispatch failure");
        } catch (IllegalStateException expected) {
            assertEquals("dispatch", expected.getMessage());
            assertEquals(1, expected.getSuppressed().length);
            assertEquals("rollback", expected.getSuppressed()[0].getMessage());
        }
    }
}
