package com.auras.orbit.providers;

import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public class MetaProviderQueueTest {
    private MetaProviderQueue.Task<Void> task(int priority, long ms) {
        return new MetaProviderQueue.Task<>(priority, () -> null, TimeUnit.MILLISECONDS.toNanos(ms));
    }

    @Test public void userActionPassesRecentBackgroundWork() {
        MetaProviderQueue q = new MetaProviderQueue(8);
        var background = task(3, 0);
        var catalog = task(2, 100);
        var foreground = task(0, 200);
        assertTrue(q.offer(background));
        assertTrue(q.offer(catalog));
        assertTrue(q.offer(foreground));
        assertSame(foreground, q.poll());
        assertSame(catalog, q.poll());
        assertSame(background, q.poll());
    }

    @Test public void oldBackgroundWorkCanPassNewForegroundWork() {
        MetaProviderQueue q = new MetaProviderQueue(8);
        var background = task(3, 0);
        var later = task(0, 6000);
        q.offer(later); q.offer(background);
        assertSame(background, q.poll());
    }

    @Test public void reservesAdmissionAndCancellationUnlinksExactTask() {
        MetaProviderQueue q = new MetaProviderQueue(4);
        var a = task(2, 0);
        assertTrue(q.offer(a)); assertTrue(q.offer(task(2, 1)));
        assertFalse(q.offer(task(2, 2)));
        assertTrue(q.offer(task(0, 3))); assertTrue(q.offer(task(0, 4)));
        assertFalse(q.offer(task(0, 5)));
        assertTrue(q.remove(a)); assertTrue(q.offer(task(0, 6)));
        assertEquals(4, q.size());
    }
}
