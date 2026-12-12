package com.auras.orbit.providers;

import org.junit.Test;
import static org.junit.Assert.*;

public class MetaLookaheadPolicyTest {
    @Test public void slowPageRaisesLookaheadAndRemainsBounded() {
        MetaLookaheadPolicy p = new MetaLookaheadPolicy();
        int initial = p.distance();
        for (int i=0; i<20; i++) p.recordPage(6000);
        assertTrue(p.distance() > initial);
        assertTrue(p.distance() <= 24);
    }
    @Test public void fastPageReducesLookaheadWithoutDroppingBelowBaseline() {
        MetaLookaheadPolicy p = new MetaLookaheadPolicy();
        for (int i=0; i<20; i++) p.recordPage(100);
        assertEquals(7, p.distance());
    }
    @Test public void invalidAndReverseSamplesRemainBounded() {
        MetaLookaheadPolicy p = new MetaLookaheadPolicy();
        p.recordPosition(-1, 0);
        p.recordPosition(10, 100);
        p.recordPosition(1, 200);
        p.recordPosition(100, 201);
        assertTrue(p.distance() >= 7 && p.distance() <= 24);
    }
}
