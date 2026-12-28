package com.auras.orbit.ui;

/** Guards profile-bound provider actions against a stale shell selection. */
public final class ProfilePlaybackScopeBinding {
    private ProfilePlaybackScopeBinding() {}

    public static boolean isCurrent(String expectedProfileId, String selectedProfileId,
            String activeProfileId, boolean profileConfirmed, boolean profileSwitchPending) {
        return profileConfirmed && !profileSwitchPending
                && hasValue(expectedProfileId)
                && expectedProfileId.equals(selectedProfileId)
                && expectedProfileId.equals(activeProfileId);
    }

    private static boolean hasValue(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
