package com.auras.orbit.player;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** At most one pending delivery; callers supply a serialized UI scheduler and generation guard. */
final class DiscoveryUpdateCoalescer<T> implements Consumer<T> {
    private final Predicate<Runnable> schedule;
    private final Consumer<T> deliver;
    private T latest;
    private boolean pending;
    DiscoveryUpdateCoalescer(Predicate<Runnable> schedule,Consumer<T> deliver){
        this.schedule=schedule;this.deliver=deliver;
    }
    @Override public void accept(T value){
        synchronized(this){
            latest=value;
            if(pending)return;
            pending=true;
            // The asynchronous UI scheduler may reject a task during shutdown. Never leave
            // the coalescer permanently armed when no callback was actually queued.
            try {
                if (!schedule.test(this::drain)) { pending=false; latest=null; }
            } catch (RuntimeException unavailable) {
                pending=false;
                latest=null;
                throw unavailable;
            }
        }
    }
    private void drain(){
        T value;
        synchronized(this){value=latest;latest=null;pending=false;}
        if(value!=null)deliver.accept(value);
    }
}
