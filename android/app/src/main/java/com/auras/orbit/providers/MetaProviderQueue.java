package com.auras.orbit.providers;

import java.util.Comparator;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded queue for the existing worker pool. Only queued work is reordered.
 * Time-based priority offsets allow older background work to outrank newer actions.
 */
final class MetaProviderQueue extends PriorityBlockingQueue<Runnable> {
    private static final AtomicLong sequence = new AtomicLong();
    private final int capacity;

    MetaProviderQueue(int capacity) {
        super(Math.min(capacity, 16), Comparator
                .comparingLong(MetaProviderQueue::orderTime)
                .thenComparingLong(MetaProviderQueue::orderSequence));
        if (capacity < 2) throw new IllegalArgumentException("capacity");
        this.capacity = capacity;
    }

    @Override public synchronized boolean offer(Runnable task) {
        int priority = task instanceof Task ? ((Task<?>) task).priority : 0;
        int limit = priority > 0 ? Math.max(1, capacity - 2) : capacity;
        return size() < limit && super.offer(task);
    }

    @Override public int remainingCapacity() {
        return Math.max(0, capacity - size());
    }

    private static long orderTime(Runnable task) {
        return task instanceof Task ? ((Task<?>) task).orderTime : Long.MIN_VALUE;
    }

    private static long orderSequence(Runnable task) {
        return task instanceof Task ? ((Task<?>) task).orderSequence : 0;
    }

    static class Task<T> extends FutureTask<T> {
        final int priority;
        final long orderTime;
        final long orderSequence = sequence.getAndIncrement();

        Task(int priority, Callable<T> callable) {
            this(priority, callable, System.nanoTime());
        }

        Task(int priority, Callable<T> callable, long now) {
            super(callable);
            this.priority = priority;
            this.orderTime = now + TimeUnit.MILLISECONDS.toNanos(priority * 1500L);
        }
    }
}
