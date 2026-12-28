package com.auras.orbit.ui;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Pure JVM coverage for View all grid gutter geometry. */
public final class HomeViewAllGridSpacingDecorationTest {
    @Test
    public void threeColumnsHaveEightPixelOuterGuttersAndEightPixelInternalGaps() {
        HomeViewAllGridSpacingGeometry.Offsets first =
                HomeViewAllGridSpacingGeometry.calculate(3, 8, 0);
        HomeViewAllGridSpacingGeometry.Offsets second =
                HomeViewAllGridSpacingGeometry.calculate(3, 8, 1);
        HomeViewAllGridSpacingGeometry.Offsets third =
                HomeViewAllGridSpacingGeometry.calculate(3, 8, 2);

        assertEquals(8, first.left);
        assertEquals(8, third.right);
        assertEquals(8, first.right + second.left);
        assertEquals(8, second.right + third.left);
        assertEquals(4, first.top);
        assertEquals(4, first.bottom);
        assertEquals(8, first.bottom + second.top);
    }

    @Test
    public void sixColumnTvGridMatchesHomeRailGapAndUsesListEdgePadding() {
        HomeViewAllGridSpacingGeometry.Offsets first =
                HomeViewAllGridSpacingGeometry.calculate(6, 11, 0, false, 6, 5);
        HomeViewAllGridSpacingGeometry.Offsets second =
                HomeViewAllGridSpacingGeometry.calculate(6, 11, 1, false, 6, 5);
        HomeViewAllGridSpacingGeometry.Offsets fifth =
                HomeViewAllGridSpacingGeometry.calculate(6, 11, 4, false, 6, 5);
        HomeViewAllGridSpacingGeometry.Offsets sixth =
                HomeViewAllGridSpacingGeometry.calculate(6, 11, 5, false, 6, 5);

        assertEquals(6, first.left);
        assertEquals(5, sixth.right);
        assertEquals(11, first.right + second.left);
        assertEquals(11, fifth.right + sixth.left);
        assertEquals(11, first.left + first.right);
        assertEquals(11, second.left + second.right);
        assertEquals(11, sixth.left + sixth.right);
        assertEquals(11, first.bottom + second.top);
    }

    @Test
    public void fractionalSharesAreDistributedWithoutChangingTotalGutters() {
        HomeViewAllGridSpacingGeometry.Offsets first =
                HomeViewAllGridSpacingGeometry.calculate(3, 7, 0);
        HomeViewAllGridSpacingGeometry.Offsets second =
                HomeViewAllGridSpacingGeometry.calculate(3, 7, 1);
        HomeViewAllGridSpacingGeometry.Offsets third =
                HomeViewAllGridSpacingGeometry.calculate(3, 7, 2);

        assertEquals(7, first.left);
        assertEquals(7, third.right);
        assertEquals(7, first.right + second.left);
        assertEquals(7, second.right + third.left);
        assertEquals(7, first.bottom + second.top);
    }

    @Test
    public void singleColumnGetsBothOuterGutters() {
        HomeViewAllGridSpacingGeometry.Offsets offsets =
                HomeViewAllGridSpacingGeometry.calculate(1, 8, 0);

        assertEquals(8, offsets.left);
        assertEquals(8, offsets.right);
    }

    @Test
    public void fullSpanRowGetsBalancedHorizontalOuterGutters() {
        HomeViewAllGridSpacingGeometry.Offsets fullSpan =
                HomeViewAllGridSpacingGeometry.calculate(3, 8, 0, true);
        HomeViewAllGridSpacingGeometry.Offsets regularFirstColumn =
                HomeViewAllGridSpacingGeometry.calculate(3, 8, 0);

        assertEquals(8, fullSpan.left);
        assertEquals(8, fullSpan.right);
        assertEquals(4, fullSpan.top);
        assertEquals(4, fullSpan.bottom);
        assertEquals(2, regularFirstColumn.right);
    }

    @Test
    public void invalidSpanIndicesAreClampedToValidColumns() {
        HomeViewAllGridSpacingGeometry.Offsets beforeFirst =
                HomeViewAllGridSpacingGeometry.calculate(3, 8, -1);
        HomeViewAllGridSpacingGeometry.Offsets afterLast =
                HomeViewAllGridSpacingGeometry.calculate(3, 8, 3);

        assertEquals(8, beforeFirst.left);
        assertEquals(2, beforeFirst.right);
        assertEquals(3, afterLast.left);
        assertEquals(8, afterLast.right);
    }

    @Test
    public void adapterPositionProvidesSafeSpanFallback() {
        assertEquals(0, HomeViewAllGridSpacingGeometry.fallbackSpanIndex(3, 0));
        assertEquals(1, HomeViewAllGridSpacingGeometry.fallbackSpanIndex(3, 4));
        assertEquals(0, HomeViewAllGridSpacingGeometry.fallbackSpanIndex(3, -1));
    }
}
