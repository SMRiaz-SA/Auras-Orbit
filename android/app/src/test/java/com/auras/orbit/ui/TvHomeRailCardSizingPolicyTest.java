package com.auras.orbit.ui;

import org.junit.Test;

import static com.auras.orbit.navigation.ShellRoute.HOME;
import static com.auras.orbit.navigation.ShellRoute.SEARCH;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class TvHomeRailCardSizingPolicyTest {
    @Test public void sixCardSizingAppliesToEveryTvHomeRail() {
        assertTrue("TV Home rails use the shared six-card sizing policy even without a HomeRailState",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldFitSixCardsAcross(true, HOME));
        assertFalse("title search keeps its established card sizing",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldFitSixCardsAcross(true, SEARCH));
        assertFalse("phone Home keeps its established card sizing",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldFitSixCardsAcross(false, HOME));
    }

    @Test public void allHoldersShareWidthUntilLaidOutViewportChanges() {
        OrbitShellActivity.TvHomeRailCardSizingPolicy policy =
                new OrbitShellActivity.TvHomeRailCardSizingPolicy(1598, 6, 22, 1);

        int initialWidthPx = policy.getCardWidthPx();
        assertEquals("six cards and five 22px gaps fit the laid-out viewport",
                248, initialWidthPx);

        // Creating more holders during a transient remeasure does not update this shared value.
        assertEquals("a second holder must use the same adapter-wide width",
                initialWidthPx, policy.getCardWidthPx());

        assertTrue("a real laid-out viewport change updates the shared width",
                policy.updateForLaidOutViewport(1798));
        assertEquals("the resized viewport still divides evenly across six cards",
                281, policy.getCardWidthPx());
        assertFalse("repeating the same viewport width is a no-op",
                policy.updateForLaidOutViewport(1798));
    }
}
