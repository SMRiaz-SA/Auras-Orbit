package com.auras.orbit;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public final class MetadataStoreSchedulerTest {
    @Test public void saturatedBackgroundCannotRejectDecisionsAndForegroundReads() throws Exception {
        MetadataStoreScheduler scheduler = new MetadataStoreScheduler(128, 2, 2);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(131);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        try {
            scheduler.execute(() -> {
                started.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 128; i++) scheduler.execute(() -> { order.add("background"); finished.countDown(); });
            try { scheduler.execute(() -> {}); fail("background must be bounded"); }
            catch (RejectedExecutionException expected) {}
            scheduler.executeForeground(() -> { order.add("read"); finished.countDown(); });
            scheduler.executeDecision(() -> { order.add("save"); finished.countDown(); });
            scheduler.executeDecision(() -> { order.add("undo"); finished.countDown(); });
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertEquals(java.util.Arrays.asList("save", "undo", "read"), order.subList(0, 3));
        } finally { release.countDown(); scheduler.shutdownNow(); }
    }

    @Test public void sustainedDecisionsStillAllowBackgroundProgress() throws Exception {
        MetadataStoreScheduler scheduler = new MetadataStoreScheduler(2, 2, 16);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(13);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        try {
            scheduler.execute(() -> {
                started.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            scheduler.execute(() -> { order.add("background"); finished.countDown(); });
            for (int i = 0; i < 12; i++) scheduler.executeDecision(() -> { order.add("decision"); finished.countDown(); });
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertEquals(8, order.indexOf("background"));
        } finally { release.countDown(); scheduler.shutdownNow(); }
    }
}
