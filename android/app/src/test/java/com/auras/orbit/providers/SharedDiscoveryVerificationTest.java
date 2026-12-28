package com.auras.orbit.providers;

import org.junit.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class SharedDiscoveryVerificationTest {
    @Test public void interruptingFirstWaiterDoesNotCancelSharedVerification() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ExecutorService waiters = Executors.newFixedThreadPool(2);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        SharedDiscoveryVerification<String> shared = new SharedDiscoveryVerification<>(worker, () -> {
            calls.incrementAndGet();
            entered.countDown();
            release.await();
            return "verified";
        });
        try {
            Future<String> first = waiters.submit(shared::await);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            Future<String> second = waiters.submit(shared::await);
            assertTrue(first.cancel(true));
            release.countDown();
            assertEquals("verified", second.get(2, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
        } finally {
            shared.cancel();
            release.countDown();
            waiters.shutdownNow();
            worker.shutdownNow();
        }
    }

    @Test public void explicitBatchCancellationInterruptsSharedWork() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ExecutorService waiter = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        SharedDiscoveryVerification<String> shared = new SharedDiscoveryVerification<>(worker, () -> {
            entered.countDown();
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException cancelled) { interrupted.countDown(); throw cancelled; }
            return "unexpected";
        });
        try {
            Future<String> outcome = waiter.submit(shared::await);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            shared.cancel();
            assertTrue(interrupted.await(2, TimeUnit.SECONDS));
            try { outcome.get(2, TimeUnit.SECONDS); fail("Cancellation must propagate"); }
            catch (ExecutionException expected) { assertTrue(expected.getCause() instanceof CancellationException); }
        } finally {
            shared.cancel();
            waiter.shutdownNow();
            worker.shutdownNow();
        }
    }

    @Test public void rejectedVerificationTerminatesEveryWaiter() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        SharedDiscoveryVerification<String> shared = new SharedDiscoveryVerification<>(runnable -> {
            throw new RejectedExecutionException("fixture");
        }, () -> { calls.incrementAndGet(); return "unexpected"; });
        for (int i = 0; i < 2; i++) {
            try { shared.await(); fail("Rejected verification must not wait forever"); }
            catch (ExecutionException expected) { assertTrue(expected.getCause() instanceof RejectedExecutionException); }
        }
        assertEquals(0, calls.get());
    }
}
