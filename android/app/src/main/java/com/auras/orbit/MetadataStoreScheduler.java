package com.auras.orbit;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Single serialized metadata store worker. Optional work cannot consume user-write capacity. */
final class MetadataStoreScheduler implements Executor {
    private static final int BURST = 8;
    private final ArrayDeque<Runnable> background = new ArrayDeque<>();
    private final ArrayDeque<Runnable> foreground = new ArrayDeque<>();
    private final ArrayDeque<Runnable> decisions = new ArrayDeque<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "orbit-metadata-store");
        thread.setDaemon(true);
        return thread;
    });
    private final int backgroundLimit, foregroundLimit, decisionLimit;
    private boolean draining, closed;
    private int decisionBurst, foregroundBurst;

    MetadataStoreScheduler(int backgroundLimit, int foregroundLimit, int decisionLimit) {
        if (backgroundLimit < 1 || foregroundLimit < 1 || decisionLimit < 1)
            throw new IllegalArgumentException("positive capacities required");
        this.backgroundLimit = backgroundLimit;
        this.foregroundLimit = foregroundLimit;
        this.decisionLimit = decisionLimit;
    }

    @Override public void execute(Runnable task) { enqueue(background, backgroundLimit, task); }
    void executeForeground(Runnable task) { enqueue(foreground, foregroundLimit, task); }
    void executeDecision(Runnable task) { enqueue(decisions, decisionLimit, task); }

    private synchronized void enqueue(ArrayDeque<Runnable> queue, int limit, Runnable task) {
        java.util.Objects.requireNonNull(task);
        if (closed || queue.size() >= limit) throw new RejectedExecutionException("metadata lane unavailable");
        queue.addLast(task);
        if (!draining) {
            draining = true;
            try { worker.execute(this::drain); }
            catch (RuntimeException failure) {
                draining = false;
                queue.removeLast();
                throw failure;
            }
        }
    }

    private synchronized Runnable next() {
        if (closed) return null;
        // Prefer user decisions, but after a bounded burst give reads a turn.
        if (!decisions.isEmpty() && (decisionBurst < BURST
                || foreground.isEmpty() && background.isEmpty())) {
            decisionBurst = Math.min(BURST, decisionBurst + 1);
            return decisions.removeFirst();
        }
        decisionBurst = 0;
        if (!foreground.isEmpty() && (foregroundBurst < BURST || background.isEmpty())) {
            foregroundBurst = Math.min(BURST, foregroundBurst + 1);
            return foreground.removeFirst();
        }
        foregroundBurst = 0;
        return background.pollFirst();
    }

    private void drain() {
        try {
            for (;;) {
                Runnable task = next();
                if (task == null) return;
                task.run();
            }
        } finally {
            synchronized (this) {
                draining = false;
                if (!closed && (!decisions.isEmpty() || !foreground.isEmpty() || !background.isEmpty())) {
                    draining = true;
                    worker.execute(this::drain);
                }
            }
        }
    }

    synchronized void shutdownNow() {
        closed = true;
        decisions.clear();
        foreground.clear();
        background.clear();
        worker.shutdownNow();
    }
}
