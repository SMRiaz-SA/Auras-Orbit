package com.auras.orbit.providers;

import java.util.List;

/** A provider search page with explicit completion evidence. A negative next page means unknown. */
public final class ProviderSearchPage {
    public final List<MediaItem> items;
    public final int nextPage;
    public final int droppedRecords;
    public ProviderSearchPage(List<MediaItem> items, int nextPage) {
        this(items, nextPage, 0);
    }
    public ProviderSearchPage(List<MediaItem> items, int nextPage, int droppedRecords) {
        if (droppedRecords < 0) throw new IllegalArgumentException("Negative dropped record count");
        this.droppedRecords = droppedRecords;
        this.items = items;
        this.nextPage = nextPage;
    }
}
