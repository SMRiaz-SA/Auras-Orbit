package com.auras.orbit.providers;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;

/** Batch-owned shared work. Interrupting one waiter never interrupts another provider's evidence lookup. */
final class SharedDiscoveryVerification<T> {
    private final Executor executor;
    private final AtomicBoolean submitted = new AtomicBoolean();
    private final VerificationTask<T> task;

    private static final class VerificationTask<T> extends FutureTask<T> {
        VerificationTask(Callable<T> call) { super(call); }
        void reject(RuntimeException unavailable) { setException(unavailable); }
    }

    SharedDiscoveryVerification(Executor executor, Callable<T> call) {
        this.executor = Objects.requireNonNull(executor);
        this.task = new VerificationTask<>(Objects.requireNonNull(call));
    }

    T await() throws InterruptedException, ExecutionException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (submitted.compareAndSet(false, true) && !task.isCancelled()) {
            try {
                executor.execute(task);
                if (task.isCancelled()) removeQueuedTask();
            } catch (RuntimeException unavailable) {
                task.reject(unavailable);
            }
        }
        return task.get();
    }

    void cancel() {
        task.cancel(true);
        removeQueuedTask();
    }

    private void removeQueuedTask() {
        if (executor instanceof ThreadPoolExecutor) ((ThreadPoolExecutor) executor).remove(task);
    }
}
