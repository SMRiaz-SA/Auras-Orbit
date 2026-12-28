package com.auras.orbit.player;

/** HTTP responses that can indicate an expired or revoked provider link. */
final class UnifiedOwnerRecoveryPolicy {
    private UnifiedOwnerRecoveryPolicy() {}
    static boolean mayBeExpired(int httpStatus) {
        return httpStatus == 401 || httpStatus == 403 || httpStatus == 410;
    }
    static boolean mayRefresh(boolean cached, boolean expiryDiagnosed, boolean current,
            boolean sameProfile, boolean alreadyRefreshed) {
        return (cached || expiryDiagnosed) && current && sameProfile && !alreadyRefreshed;
    }
}
