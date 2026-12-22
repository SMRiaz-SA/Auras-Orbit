package com.auras.orbit.update;

/** Reconciles persisted installer state after activity or process replacement. */
final class UpdateReconciliation {
    private UpdateReconciliation() { }

    /** Only unfinished work can require an installer session query. */
    static boolean needsInstallerReconciliation(String phase, boolean workerLive) {
        return ("downloading".equals(phase) && !workerLive)
                || "committing".equals(phase) || "confirmation".equals(phase);
    }

    static boolean shouldPublishProgress(int previous, int percent) {
        return percent >= 0 && percent <= 100 && percent > previous;
    }

    static boolean confirmationLost(boolean sameProcess, boolean pending, boolean launched) {
        return !sameProcess || (!pending && !launched);
    }

    static boolean commitOrphaned(boolean workerLive, boolean sessionCommitted) {
        return !workerLive && !sessionCommitted;
    }

    /** Installer events are admitted only at the durable commit boundary.
     * A duplicate pending action cannot reopen a confirmation already delivered.
     * The installed-version reconciliation remains authoritative after process death.
     */
    static boolean acceptInstallerStatus(String phase, boolean pendingAction) {
        return "committing".equals(phase) || (!pendingAction && "confirmation".equals(phase));
    }

    static String resolve(String phase, long target, long installed, boolean sessionLive, boolean workerLive) {
        if (target > 0 && installed >= target) return "success";
        if ("downloading".equals(phase)) return workerLive ? phase : "failed";
        if ("committing".equals(phase) || "confirmation".equals(phase)) {
            return sessionLive ? phase : "failed";
        }
        return phase;
    }
}
