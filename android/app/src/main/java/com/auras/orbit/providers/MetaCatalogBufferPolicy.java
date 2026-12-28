package com.auras.orbit.providers;

/** Bounded speculative admission, never a limit on explicit user browsing.
 * One unknown-sized response may exceed the soft retention watermark;
 * once reached, speculation stops without discarding unreplayable pages.
 */
public final class MetaCatalogBufferPolicy {
    private final int shelves, pages, titleCap, itemWatermark, shelfWatermark;
    private MetaCatalogBufferPolicy(int shelves, int pages, int titleCap, int itemWatermark,
                                    int shelfWatermark) {
        this.shelves=shelves; this.pages=pages; this.titleCap=titleCap;
        this.itemWatermark=itemWatermark; this.shelfWatermark=shelfWatermark;
    }
    public static MetaCatalogBufferPolicy forWorkers(int workers) {
        if (workers <= 2) return new MetaCatalogBufferPolicy(2,1,32,512,32);
        if (workers == 3) return new MetaCatalogBufferPolicy(3,2,48,1024,64);
        return new MetaCatalogBufferPolicy(4,2,64,2048,96);
    }
    public boolean allowsSpeculation(long items, int rows) {
        return items < itemWatermark && rows < shelfWatermark;
    }
    public boolean needsShelves(int ahead, boolean movingDown) {
        return ahead < shelves + (movingDown ? 1 : 0);
    }
    public int titleTarget(int prediction, int observedPageSize) {
        long pageBudget=(long)Math.max(1, observedPageSize)*pages;
        return (int)Math.min(titleCap, Math.max(prediction, Math.min(pageBudget,titleCap)));
    }
    public boolean needsTitles(int ahead, int prediction, int observedPageSize) {
        return ahead < titleTarget(prediction, observedPageSize);
    }
}
