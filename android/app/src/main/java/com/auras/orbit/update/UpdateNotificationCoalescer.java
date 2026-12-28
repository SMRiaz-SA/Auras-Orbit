package com.auras.orbit.update;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/** Latest-state notification: at most one queued main-thread delivery. */
final class UpdateNotificationCoalescer {
    private final Predicate<Runnable> schedule;
    private final Runnable deliver;
    private final AtomicBoolean pending = new AtomicBoolean();

    UpdateNotificationCoalescer(Predicate<Runnable> schedule, Runnable deliver) {
        this.schedule = schedule;
        this.deliver = deliver;
    }

    void request() {
        if (!pending.compareAndSet(false, true)) return;
        boolean accepted = false;
        try {
            accepted = schedule.test(() -> {
                pending.set(false);
                deliver.run();
            });
        } finally {
            if (!accepted) pending.set(false);
        }
    }
}
