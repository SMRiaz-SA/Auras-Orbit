package com.auras.orbit.update;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class UpdateNotificationCoalescerTest {
    @Test public void burstQueuesOneDeliveryOfLatestState() {
        Queue<Runnable> queue = new ArrayDeque<>();
        AtomicInteger current = new AtomicInteger(), observed = new AtomicInteger(-1);
        UpdateNotificationCoalescer notifications =
                new UpdateNotificationCoalescer(queue::offer, () -> observed.set(current.get()));
        for (int i = 0; i < 1000; i++) {
            current.set(i);
            notifications.request();
        }
        assertEquals(1, queue.size());
        queue.remove().run();
        assertEquals(999, observed.get());
        assertTrue(queue.isEmpty());
        current.set(1000);
        notifications.request();
        queue.remove().run();
        assertEquals(1000, observed.get());
    }

    @Test public void requestDuringDeliverySchedulesNextState() {
        Queue<Runnable> queue = new ArrayDeque<>();
        AtomicInteger deliveries = new AtomicInteger();
        UpdateNotificationCoalescer[] holder = new UpdateNotificationCoalescer[1];
        holder[0] = new UpdateNotificationCoalescer(queue::offer, () -> {
            if (deliveries.incrementAndGet() == 1) holder[0].request();
        });
        holder[0].request();
        queue.remove().run();
        assertEquals(1, queue.size());
        queue.remove().run();
        assertEquals(2, deliveries.get());
        assertTrue(queue.isEmpty());
    }

    @Test public void rejectedScheduleDoesNotLeaveNotificationsArmed() {
        Queue<Runnable> queue = new ArrayDeque<>();
        AtomicInteger attempts = new AtomicInteger();
        UpdateNotificationCoalescer notifications = new UpdateNotificationCoalescer(
                task -> attempts.incrementAndGet() > 1 && queue.offer(task), () -> {});
        notifications.request();
        assertTrue(queue.isEmpty());
        notifications.request();
        assertEquals(1, queue.size());
    }
}
