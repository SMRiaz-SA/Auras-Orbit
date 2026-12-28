package com.auras.orbit.ui;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.junit.Test;

public class HomeFeaturedCarouselAutoAdvanceTest {
    @Test public void advancesAfterThirtySecondsAndKeepsAdvancingAtThatInterval() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);

        autoAdvance.start();
        scheduler.advanceBy(29_999L);
        assertEquals(0, host.advanceCount);

        scheduler.advanceBy(1L);
        assertEquals(1, host.advanceCount);

        scheduler.advanceBy(30_000L);
        assertEquals(2, host.advanceCount);
    }

    @Test public void waitsThirtySecondsAfterCarouselRegainsFocus() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);
        autoAdvance.start();
        host.focused = true;

        scheduler.advanceBy(30_000L);
        assertEquals(0, host.advanceCount);

        host.focused = false;
        scheduler.advanceBy(500L);
        assertEquals(0, host.advanceCount);
        scheduler.advanceBy(29_999L);
        assertEquals(0, host.advanceCount);
        scheduler.advanceBy(1L);
        assertEquals(1, host.advanceCount);
    }

    @Test public void waitsThirtySecondsAfterWindowFocusReturns() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);
        autoAdvance.start();
        host.windowFocused = false;

        scheduler.advanceBy(30_000L);
        assertEquals(0, host.advanceCount);

        host.windowFocused = true;
        scheduler.advanceBy(500L);
        assertEquals(0, host.advanceCount);
        scheduler.advanceBy(29_999L);
        assertEquals(0, host.advanceCount);
        scheduler.advanceBy(1L);
        assertEquals(1, host.advanceCount);
    }

    @Test public void focusLossAndReturnDuringTheIntervalRestartsAFullInterval() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);
        autoAdvance.start();
        scheduler.advanceBy(10_000L);
        host.focused = true;
        scheduler.advanceBy(5_000L);
        host.focused = false;

        scheduler.advanceBy(500L);
        scheduler.advanceBy(29_999L);
        assertEquals(0, host.advanceCount);
        scheduler.advanceBy(1L);
        assertEquals(1, host.advanceCount);
    }

    @Test public void windowFocusLossAndReturnDuringTheIntervalRestartsAFullInterval() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);
        autoAdvance.start();
        scheduler.advanceBy(10_000L);
        host.windowFocused = false;
        scheduler.advanceBy(5_000L);
        host.windowFocused = true;

        scheduler.advanceBy(500L);
        scheduler.advanceBy(29_999L);
        assertEquals(0, host.advanceCount);
        scheduler.advanceBy(1L);
        assertEquals(1, host.advanceCount);
    }

    @Test public void manualSelectionRestartsTheThirtySecondInterval() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);
        autoAdvance.start();
        scheduler.advanceBy(20_000L);

        autoAdvance.restartInterval();
        scheduler.advanceBy(29_999L);
        assertEquals(0, host.advanceCount);
        scheduler.advanceBy(1L);
        assertEquals(1, host.advanceCount);
    }

    @Test public void stopsWhenSelectionIsNoLongerCurrent() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);
        autoAdvance.start();
        host.current = false;

        scheduler.advanceBy(30_000L);
        assertEquals(0, host.advanceCount);
        assertEquals(0, scheduler.pendingCount());
    }

    @Test public void stopCancelsPendingAdvance() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);
        autoAdvance.start();

        autoAdvance.stop();
        scheduler.advanceBy(60_000L);

        assertEquals(0, host.advanceCount);
        assertEquals(0, scheduler.pendingCount());
    }

    @Test public void resumesWithOneFullDisplayIntervalAfterActivityReturns() {
        FakeScheduler scheduler = new FakeScheduler();
        FakeHost host = new FakeHost();
        HomeFeaturedCarouselAutoAdvance autoAdvance =
                new HomeFeaturedCarouselAutoAdvance(scheduler, host);
        autoAdvance.start();
        scheduler.advanceBy(2_000L);
        autoAdvance.pause();
        scheduler.advanceBy(10_000L);
        assertEquals(0, host.advanceCount);

        autoAdvance.resume();
        scheduler.advanceBy(29_999L);
        assertEquals(0, host.advanceCount);
        scheduler.advanceBy(1L);
        assertEquals(1, host.advanceCount);
    }

    @Test public void nextIndexWrapsFromLastItemToFirst() {
        assertEquals(1, HomeFeaturedCarouselAutoAdvance.nextIndex(0, 6));
        assertEquals(0, HomeFeaturedCarouselAutoAdvance.nextIndex(5, 6));
        assertEquals(-1, HomeFeaturedCarouselAutoAdvance.nextIndex(0, 0));
    }

    private static final class FakeHost implements HomeFeaturedCarouselAutoAdvance.Host {
        boolean current = true;
        boolean focused;
        boolean windowFocused = true;
        int advanceCount;

        @Override public boolean isCurrent() { return current; }
        @Override public boolean hasFocus() { return focused; }
        @Override public boolean hasWindowFocus() { return windowFocused; }
        @Override public void advance() { advanceCount++; }
    }

    private static final class FakeScheduler implements HomeFeaturedCarouselAutoAdvance.Scheduler {
        private final List<ScheduledTask> tasks = new ArrayList<>();
        private long now;

        @Override public long nowMillis() { return now; }

        @Override public void postDelayed(Runnable runnable, long delayMillis) {
            tasks.add(new ScheduledTask(runnable, now + delayMillis));
        }

        @Override public void removeCallbacks(Runnable runnable) {
            tasks.removeIf(task -> task.runnable == runnable);
        }

        int pendingCount() { return tasks.size(); }

        void advanceBy(long durationMillis) {
            long targetTime = now + durationMillis;
            while (true) {
                ScheduledTask next = tasks.stream()
                        .min(Comparator.comparingLong(task -> task.runAt))
                        .orElse(null);
                if (next == null || next.runAt > targetTime) break;
                tasks.remove(next);
                now = next.runAt;
                next.runnable.run();
            }
            now = targetTime;
        }
    }

    private static final class ScheduledTask {
        final Runnable runnable;
        final long runAt;

        ScheduledTask(Runnable runnable, long runAt) {
            this.runnable = runnable;
            this.runAt = runAt;
        }
    }
}
