package com.auras.orbit.ui;

import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class BoundedTaskExecutorCancellationTest {
    @Test public void cancelledPendingWorkFreesCapacityWithoutRunning() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch currentDone = new CountDownLatch(1);
        AtomicBoolean staleRan = new AtomicBoolean(false);
        try (BoundedTaskExecutor executor = new BoundedTaskExecutor("tv-cue-test", 1, 1)) {
            assertTrue(executor.submit(() -> {
                started.countDown();
                try { release.await(); } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Runnable stale = () -> staleRan.set(true);
            assertTrue(executor.submit(stale));
            assertFalse(executor.submit(currentDone::countDown));
            assertTrue(executor.removeQueued(stale));
            assertFalse(executor.removeQueued(stale));
            assertTrue(executor.submit(currentDone::countDown));
            release.countDown();
            assertTrue(currentDone.await(5, TimeUnit.SECONDS));
            assertFalse(staleRan.get());
        } finally { release.countDown(); }
    }
}