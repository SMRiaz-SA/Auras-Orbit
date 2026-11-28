package com.auras.orbit.ui;

/** Selects when title-page artwork can be revealed without a poster-to-backdrop flash. */
final class ProviderTitleArtworkDisplayPolicy {
    private ProviderTitleArtworkDisplayPolicy() {}

    static boolean shouldDisplay(String artworkUrl, boolean isBackdrop,
            boolean artworkResolutionPending) {
        if (artworkUrl == null || artworkUrl.trim().isEmpty()) return false;
        return isBackdrop || !artworkResolutionPending;
    }

    static String preferredBackdrop(String detailsBackdrop, String seedBackdrop) {
        if (detailsBackdrop != null && !detailsBackdrop.trim().isEmpty()) return detailsBackdrop;
        if (seedBackdrop != null && !seedBackdrop.trim().isEmpty()) return seedBackdrop;
        return "";
    }
}
