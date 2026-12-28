package com.auras.orbit.ui;

import android.view.Gravity;

import java.lang.reflect.Method;

import org.junit.Test;

import static com.auras.orbit.navigation.ShellRoute.HOME;
import static com.auras.orbit.navigation.ShellRoute.SEARCH;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class TvHomeRailCardSizingPolicyTest {
    @Test public void sixCardSizingAppliesToTvHomeAndSearchPosterRails() {
        assertTrue("TV Home rails use the shared six-card sizing policy even without a HomeRailState",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldFitSixCardsAcross(true, HOME));
        assertTrue("TV title search matches the six-card Home poster sizing",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldFitSixCardsAcross(true, SEARCH));
        assertFalse("phone Home keeps its established card sizing",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldFitSixCardsAcross(false, HOME));
        assertFalse("phone Search keeps its phone-specific card sizing",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldFitSixCardsAcross(false, SEARCH));
        assertTrue("TV Home rails adapt to their measured viewport",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldUpdateForViewport(true, HOME));
        assertTrue("TV Search keeps Home sizing and adapts to its reduced rail inset",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldUpdateForViewport(true, SEARCH));
        assertFalse("phone Home keeps its phone-specific sizing",
                OrbitShellActivity.TvHomeRailCardSizingPolicy.shouldUpdateForViewport(false, HOME));
    }

    @Test public void tvPosterCaptionTitleUsesHomeLineAlignmentAndKeepsPhoneGravity() {
        int phoneGravity = Gravity.START | Gravity.TOP;
        assertEquals("TV poster titles bottom-align a one-line title on line two",
                Gravity.START | Gravity.BOTTOM,
                posterCaptionTitleGravity(true, phoneGravity));
        assertEquals("phone poster title gravity remains renderer-specific",
                phoneGravity, posterCaptionTitleGravity(false, phoneGravity));
    }

    private int posterCaptionTitleGravity(boolean television, int phoneGravity) {
        try {
            Class<?> policy = Class.forName(OrbitShellActivity.class.getName()
                    + "$TvPosterCaptionTitleGravityPolicy");
            Method gravity = policy.getDeclaredMethod("gravity", boolean.class, int.class);
            gravity.setAccessible(true);
            return (Integer) gravity.invoke(null, television, phoneGravity);
        } catch (ClassNotFoundException | NoSuchMethodException missingPolicy) {
            return phoneGravity;
        } catch (ReflectiveOperationException invocationFailure) {
            throw new AssertionError("Could not evaluate poster title gravity policy",
                    invocationFailure);
        }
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
