package com.auras.orbit.ui;

/** Per-selection fallback state; a failed catalog image must not be retried on every render. */
final class HomeFeaturedArtworkFallback {
    private String catalog = "";
    private String attemptedProvider = "";
    private boolean failed;

    void reset() { catalog = ""; attemptedProvider = ""; failed = false; }

    boolean selectCatalog(String url) {
        if (catalog.equals(url)) return false;
        reset();
        catalog = url;
        return true;
    }

    boolean catalogFailed(String url) {
        if (catalog.isEmpty() || !catalog.equals(url)) return false;
        failed = true;
        return true;
    }

    boolean needsProvider(String url) {
        if ((!catalog.isEmpty() && !failed) || url.isEmpty()
                || url.equals(catalog) || url.equals(attemptedProvider)) return false;
        attemptedProvider = url;
        return true;
    }
}
