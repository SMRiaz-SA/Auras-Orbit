package com.auras.orbit.providers;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Priority and admission are separate: running speculative calls cannot consume
 * the reserved foreground worker. Never block a worker inside a provider task. */
final class MetaProviderQueue extends PriorityBlockingQueue<Runnable> {
    private static final AtomicLong sequence = new AtomicLong();
    // Explicit primitive comparisons avoid desugared Comparator default-method
    // linkage differences between the release target and its instrumentation APK.
    private static final Comparator<Runnable> ORDER = (left, right) -> {
        int time = Long.compare(orderTime(left), orderTime(right));
        return time != 0 ? time : Long.compare(orderSequence(left), orderSequence(right));
    };
    private final int capacity;
    private final int speculativeLimit;
    private final Set<Runnable> admitted = new HashSet<>();

    MetaProviderQueue(int capacity) { this(capacity, Integer.MAX_VALUE); }

    MetaProviderQueue(int capacity, int speculativeLimit) {
        super(Math.min(capacity, 16), ORDER);
        if (capacity < 2 || speculativeLimit < 1) throw new IllegalArgumentException("capacity");
        this.capacity = capacity;
        this.speculativeLimit = speculativeLimit;
    }

    @Override public synchronized boolean offer(Runnable task) {
        int priority = task instanceof Task ? ((Task<?>) task).priority : 0;
        int limit = priority > 0 ? Math.max(1, capacity - 2) : capacity;
        if (size() >= limit || !super.offer(task)) return false;
        notifyAll();
        return true;
    }

    private static boolean speculative(Runnable task) {
        return task instanceof Task && ((Task<?>) task).priority >= 2;
    }

    // Every consumer enters under this monitor. Cancellation may remove a queued
    // task concurrently, so retry selection if removal loses that race.
    @Override public synchronized Runnable poll() {
        if (speculativeLimit == Integer.MAX_VALUE) return super.poll();
        while (true) {
            Runnable best = null;
            for (Runnable task : this) {
                if (speculative(task) && admitted.size() >= speculativeLimit) continue;
                if (best == null || ORDER.compare(task, best) < 0) best = task;
            }
            if (best == null) return null;
            if (!super.remove(best)) continue;
            if (speculative(best)) admitted.add(best);
            return best;
        }
    }

    @Override public synchronized Runnable take() throws InterruptedException {
        if (speculativeLimit == Integer.MAX_VALUE) {
            while (true) { Runnable task = super.poll(); if (task != null) return task; wait(); }
        }
        while (true) { Runnable task = poll(); if (task != null) return task; wait(); }
    }

    @Override public synchronized Runnable poll(long timeout, TimeUnit unit) throws InterruptedException {
        long end = System.nanoTime() + unit.toNanos(timeout);
        while (true) {
            Runnable task = poll();
            if (task != null) return task;
            long remaining = end - System.nanoTime();
            if (remaining <= 0) return null;
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
    }

    /** Promote only a queued task; never interrupt work already running. */
    synchronized boolean promote(Runnable runnable) {
        if (!(runnable instanceof Task) || !super.remove(runnable)) return false;
        Task<?> task = (Task<?>) runnable;
        task.priority = 0;
        task.orderTime = task.enqueuedAt;
        super.offer(task); // Same queue slot; no new admission.
        notifyAll();
        return true;
    }

    synchronized void completed(Runnable task) {
        if (admitted.remove(task)) notifyAll();
    }

    @Override public int remainingCapacity() { return Math.max(0, capacity - size()); }

    private static long orderTime(Runnable task) {
        return task instanceof Task ? ((Task<?>) task).orderTime : Long.MIN_VALUE;
    }

    private static long orderSequence(Runnable task) {
        return task instanceof Task ? ((Task<?>) task).orderSequence : 0;
    }

    static class Task<T> extends FutureTask<T> {
        int priority;
        long orderTime;
        final long enqueuedAt;
        final long orderSequence = sequence.getAndIncrement();
        Task(int priority, Callable<T> callable) { this(priority, callable, System.nanoTime()); }
        Task(int priority, Callable<T> callable, long now) {
            super(callable);
            this.priority = priority;
            this.enqueuedAt = now;
            this.orderTime = now + TimeUnit.MILLISECONDS.toNanos(priority * 1500L);
        }
    }
}
