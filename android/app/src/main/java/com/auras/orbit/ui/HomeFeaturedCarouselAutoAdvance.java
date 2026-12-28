package com.auras.orbit.ui;

final class HomeFeaturedCarouselAutoAdvance {
    static final long DISPLAY_INTERVAL_MS = 30_000L;
    private static final long CHECK_INTERVAL_MS = 500L;

    interface Scheduler {
        long nowMillis();
        void postDelayed(Runnable runnable, long delayMillis);
        void removeCallbacks(Runnable runnable);
    }

    interface Host {
        boolean isCurrent();
        boolean hasFocus();
        boolean hasWindowFocus();
        void advance();
    }

    private final Scheduler scheduler;
    private final Host host;
    private final Runnable tick = this::onTick;
    private boolean running;
    private boolean suspended;
    private boolean pausedForFocus;
    private long remainingDisplayMillis = DISPLAY_INTERVAL_MS;
    private long lastCheckMillis;

    HomeFeaturedCarouselAutoAdvance(Scheduler scheduler, Host host) {
        this.scheduler = scheduler;
        this.host = host;
    }

    void start() {
        if (running) return;
        running = true;
        suspended = false;
        pausedForFocus = isBlocked();
        remainingDisplayMillis = DISPLAY_INTERVAL_MS;
        lastCheckMillis = scheduler.nowMillis();
        scheduleNextCheck();
    }

    void pause() {
        if (!running || suspended) return;
        suspended = true;
        scheduler.removeCallbacks(tick);
    }

    void resume() {
        if (!running || !suspended) return;
        suspended = false;
        pausedForFocus = isBlocked();
        remainingDisplayMillis = DISPLAY_INTERVAL_MS;
        lastCheckMillis = scheduler.nowMillis();
        scheduleNextCheck();
    }

    void restartInterval() {
        if (!running || suspended) return;
        pausedForFocus = isBlocked();
        remainingDisplayMillis = DISPLAY_INTERVAL_MS;
        lastCheckMillis = scheduler.nowMillis();
        scheduleNextCheck();
    }

    void onFocusStateChanged() {
        if (!running || suspended) return;
        long now = scheduler.nowMillis();
        if (isBlocked()) {
            pausedForFocus = true;
            remainingDisplayMillis = DISPLAY_INTERVAL_MS;
        } else if (pausedForFocus) {
            pausedForFocus = false;
            remainingDisplayMillis = DISPLAY_INTERVAL_MS;
        } else {
            remainingDisplayMillis -= Math.max(0L, now - lastCheckMillis);
        }
        lastCheckMillis = now;
        scheduleNextCheck();
    }

    void stop() {
        running = false;
        suspended = false;
        pausedForFocus = false;
        remainingDisplayMillis = DISPLAY_INTERVAL_MS;
        scheduler.removeCallbacks(tick);
    }

    private void onTick() {
        if (!running || suspended) return;
        if (!host.isCurrent()) {
            stop();
            return;
        }
        long now = scheduler.nowMillis();
        if (isBlocked()) {
            pausedForFocus = true;
            remainingDisplayMillis = DISPLAY_INTERVAL_MS;
            lastCheckMillis = now;
            scheduleNextCheck();
            return;
        }
        if (pausedForFocus) {
            pausedForFocus = false;
            remainingDisplayMillis = DISPLAY_INTERVAL_MS;
            lastCheckMillis = now;
            scheduleNextCheck();
            return;
        }

        remainingDisplayMillis -= Math.max(0L, now - lastCheckMillis);
        lastCheckMillis = now;
        if (remainingDisplayMillis > 0L) {
            scheduleNextCheck();
            return;
        }
        remainingDisplayMillis = DISPLAY_INTERVAL_MS;
        host.advance();
        if (running && !suspended && host.isCurrent()) {
            scheduleNextCheck();
        } else if (running && !suspended) {
            stop();
        }
    }

    private void scheduleNextCheck() {
        scheduler.removeCallbacks(tick);
        scheduler.postDelayed(tick, Math.min(CHECK_INTERVAL_MS,
                Math.max(1L, remainingDisplayMillis)));
    }

    private boolean isBlocked() {
        return host.hasFocus() || !host.hasWindowFocus();
    }

    static int nextIndex(int selectedIndex, int itemCount) {
        if (itemCount <= 0) return -1;
        if (selectedIndex < 0 || selectedIndex >= itemCount - 1) return 0;
        return selectedIndex + 1;
    }
}
