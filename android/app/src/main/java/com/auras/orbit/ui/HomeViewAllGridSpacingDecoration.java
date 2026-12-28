package com.auras.orbit.ui;

import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/** Adds balanced gutters to a column-based View all grid. */
public final class HomeViewAllGridSpacingDecoration extends RecyclerView.ItemDecoration {
    private final int spanCount;
    private final int spacingPx;
    private final int horizontalEdgeLeftPx;
    private final int horizontalEdgeRightPx;

    /**
     * @param spanCount number of grid columns
     * @param spacingPx total gutter width in pixels, including outer edges and inter-card gaps
     */
    public HomeViewAllGridSpacingDecoration(int spanCount, int spacingPx) {
        this(spanCount, spacingPx, spacingPx, spacingPx);
    }

    /**
     * @param spanCount number of grid columns
     * @param spacingPx total gap between neighboring cards and rows
     * @param horizontalEdgeLeftPx left edge share for the first column
     * @param horizontalEdgeRightPx right edge share for the last column
     */
    public HomeViewAllGridSpacingDecoration(int spanCount, int spacingPx,
            int horizontalEdgeLeftPx, int horizontalEdgeRightPx) {
        if (spanCount < 1) {
            throw new IllegalArgumentException("spanCount must be positive");
        }
        if (spacingPx < 0) {
            throw new IllegalArgumentException("spacingPx must not be negative");
        }
        if (horizontalEdgeLeftPx < 0 || horizontalEdgeRightPx < 0) {
            throw new IllegalArgumentException("horizontal edge offsets must not be negative");
        }
        this.spanCount = spanCount;
        this.spacingPx = spacingPx;
        this.horizontalEdgeLeftPx = horizontalEdgeLeftPx;
        this.horizontalEdgeRightPx = horizontalEdgeRightPx;
    }

    @Override
    public void getItemOffsets(Rect outRect, View view, RecyclerView parent,
            RecyclerView.State state) {
        RecyclerView.LayoutManager layoutManager = parent.getLayoutManager();
        ViewGroup.LayoutParams params = view.getLayoutParams();
        int spanIndex;
        boolean fullSpan = false;
        if (layoutManager instanceof GridLayoutManager
                && params instanceof GridLayoutManager.LayoutParams) {
            GridLayoutManager.LayoutParams gridParams =
                    (GridLayoutManager.LayoutParams) params;
            fullSpan = gridParams.getSpanSize() == spanCount;
            spanIndex = gridParams.getSpanIndex();
            if (spanIndex < 0 || spanIndex >= spanCount) {
                spanIndex = HomeViewAllGridSpacingGeometry.fallbackSpanIndex(spanCount,
                        parent.getChildAdapterPosition(view));
            }
        } else {
            spanIndex = HomeViewAllGridSpacingGeometry.fallbackSpanIndex(spanCount,
                    parent.getChildAdapterPosition(view));
        }
        HomeViewAllGridSpacingGeometry.Offsets offsets =
                HomeViewAllGridSpacingGeometry.calculate(spanCount, spacingPx, spanIndex,
                        fullSpan, horizontalEdgeLeftPx, horizontalEdgeRightPx);
        outRect.set(offsets.left, offsets.top, offsets.right, offsets.bottom);
    }
}

/** Pure integer gutter math, kept independent of Android for local JVM tests. */
final class HomeViewAllGridSpacingGeometry {
    private HomeViewAllGridSpacingGeometry() { }

    static Offsets calculate(int spanCount, int spacingPx, int spanIndex) {
        return calculate(spanCount, spacingPx, spanIndex, false);
    }

    static Offsets calculate(int spanCount, int spacingPx, int spanIndex,
            boolean fullSpan) {
        return calculate(spanCount, spacingPx, spanIndex, fullSpan, spacingPx);
    }

    static Offsets calculate(int spanCount, int spacingPx, int spanIndex,
            boolean fullSpan, int horizontalEdgePx) {
        return calculate(spanCount, spacingPx, spanIndex, fullSpan,
                horizontalEdgePx, horizontalEdgePx);
    }

    static Offsets calculate(int spanCount, int spacingPx, int spanIndex,
            boolean fullSpan, int horizontalEdgeLeftPx, int horizontalEdgeRightPx) {
        if (spanCount < 1) {
            throw new IllegalArgumentException("spanCount must be positive");
        }
        if (spacingPx < 0) {
            throw new IllegalArgumentException("spacingPx must not be negative");
        }
        if (horizontalEdgeLeftPx < 0 || horizontalEdgeRightPx < 0) {
            throw new IllegalArgumentException("horizontal edge offsets must not be negative");
        }

        int column = Math.max(0, Math.min(spanCount - 1, spanIndex));
        int left;
        int right;
        if (horizontalEdgeLeftPx == spacingPx && horizontalEdgeRightPx == spacingPx) {
            // Preserve the original balanced-edge geometry used by the phone grid.
            int leftShare = (int) (((long) column * spacingPx) / spanCount);
            int rightShare = (int) (((long) (column + 1) * spacingPx) / spanCount);
            left = fullSpan ? spacingPx : spacingPx - leftShare;
            right = fullSpan ? spacingPx : rightShare;
        } else {
            int leftShare = spacingPx - spacingPx / 2;
            int rightShare = spacingPx / 2;
            left = fullSpan ? horizontalEdgeLeftPx : leftShare;
            right = fullSpan ? horizontalEdgeRightPx : rightShare;
        }
        int top = spacingPx / 2;
        int bottom = spacingPx - top;
        return new Offsets(left, top, right, bottom);
    }

    static int fallbackSpanIndex(int spanCount, int adapterPosition) {
        if (spanCount < 1) {
            throw new IllegalArgumentException("spanCount must be positive");
        }
        return adapterPosition < 0 ? 0 : adapterPosition % spanCount;
    }

    static final class Offsets {
        final int left;
        final int top;
        final int right;
        final int bottom;

        Offsets(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }
}
