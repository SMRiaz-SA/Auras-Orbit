package com.auras.orbit.providers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

public final class DetailsRequestSingleFlightTest {
    @Test public void concurrentSubscribersShareOneProviderCall() throws Exception {
        DetailsRequestSingleFlight<String> requests = new DetailsRequestSingleFlight<>();
        Object provider = new Object();
        CountDownLatch operationStarted = new CountDownLatch(1);
        CountDownLatch releaseOperation = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<String> owner = executor.submit(() -> requests.execute(
                    provider, "profile", "item", () -> {
                        callCount.incrementAndGet();
                        operationStarted.countDown();
                        releaseOperation.await();
                        return "details";
                    }));
            assertTrue(operationStarted.await(2, TimeUnit.SECONDS));

            AtomicReference<Thread> subscriberThread = new AtomicReference<>();
            Future<String> subscriber = executor.submit(() -> {
                subscriberThread.set(Thread.currentThread());
                return requests.execute(provider, "profile", "item", () -> {
                    callCount.incrementAndGet();
                    return "unexpected second call";
                });
            });
            awaitWaitingSubscriber(subscriberThread, callCount);

            releaseOperation.countDown();
            assertEquals("details", owner.get(2, TimeUnit.SECONDS));
            assertEquals("details", subscriber.get(2, TimeUnit.SECONDS));
            assertEquals(1, callCount.get());
            assertEquals(0, requests.activeCount());
        } finally {
            releaseOperation.countDown();
            executor.shutdownNow();
        }
    }

    @Test public void timedOutSubscriberLeavesSharedRequestRunning() throws Exception {
        DetailsRequestSingleFlight<String> requests = new DetailsRequestSingleFlight<>();
        Object provider = new Object();
        CountDownLatch operationStarted = new CountDownLatch(1);
        CountDownLatch releaseOperation = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<String> owner = executor.submit(() -> requests.execute(
                    provider, "profile", "item", () -> {
                        callCount.incrementAndGet();
                        operationStarted.countDown();
                        releaseOperation.await();
                        return "details";
                    }));
            assertTrue(operationStarted.await(2, TimeUnit.SECONDS));

            try {
                requests.execute(provider, "profile", "item", () -> {
                    callCount.incrementAndGet();
                    return "unexpected second call";
                }, 25L);
                fail("Expected the subscriber wait to time out");
            } catch (TimeoutException expected) {
                // A subscriber timeout must not cancel the shared owner operation.
            }
            assertEquals(1, callCount.get());
            assertEquals(1, requests.activeCount());

            releaseOperation.countDown();
            assertEquals("details", owner.get(2, TimeUnit.SECONDS));
            assertEquals(0, requests.activeCount());
        } finally {
            releaseOperation.countDown();
            executor.shutdownNow();
        }
    }

    @Test public void failedOwnerIsRemovedSoTheNextCallCanRetry() throws Exception {
        DetailsRequestSingleFlight<String> requests = new DetailsRequestSingleFlight<>();
        Object provider = new Object();
        AtomicInteger callCount = new AtomicInteger();

        try {
            requests.execute(provider, "profile", "item", () -> {
                callCount.incrementAndGet();
                throw new IllegalStateException("provider failed");
            });
            fail("Expected the provider failure");
        } catch (IllegalStateException expected) {
            assertEquals("provider failed", expected.getMessage());
        }

        assertEquals(0, requests.activeCount());
        assertEquals("retry", requests.execute(provider, "profile", "item", () -> {
            callCount.incrementAndGet();
            return "retry";
        }));
        assertEquals(2, callCount.get());
        assertEquals(0, requests.activeCount());
    }

    private static void awaitWaitingSubscriber(AtomicReference<Thread> subscriberThread,
            AtomicInteger callCount) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        Thread thread;
        while ((thread = subscriberThread.get()) == null && System.nanoTime() < deadlineNanos) {
            Thread.sleep(1L);
        }
        assertTrue("Subscriber task did not start", subscriberThread.get() != null);

        while (System.nanoTime() < deadlineNanos) {
            if (callCount.get() != 1) fail("Subscriber started another provider call");
            if (thread.getState() == Thread.State.WAITING
                    || thread.getState() == Thread.State.TIMED_WAITING) return;
            Thread.sleep(1L);
        }
        fail("Subscriber did not wait for the shared result");
    }
}
