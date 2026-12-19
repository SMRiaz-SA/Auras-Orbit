package com.auras.orbit.update;

/** Reconciles persisted installer state after activity or process replacement. */
final class UpdateReconciliation {
    private UpdateReconciliation() { }

    static boolean confirmationLost(boolean sameProcess, boolean pending, boolean launched) {
        return !sameProcess || (!pending && !launched);
    }

    static boolean commitOrphaned(boolean workerLive, boolean sessionCommitted) {
        return !workerLive && !sessionCommitted;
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
