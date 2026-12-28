package com.auras.orbit.providers;
import org.junit.Test;
import static org.junit.Assert.*;
public class MetaCatalogBufferPolicyTest {
    @Test public void replenishesOnlyBelowTarget() {
        var p=MetaCatalogBufferPolicy.forWorkers(3);
        assertTrue(p.needsShelves(2,false));
        assertFalse(p.needsShelves(3,false));
        assertTrue(p.needsShelves(3,true));
        assertFalse(p.needsShelves(4,true));
        assertEquals(40,p.titleTarget(12,20));
        assertFalse(p.needsTitles(40,12,20));
        assertTrue(p.needsTitles(39,12,20));
    }
    @Test public void boundedByTierAndActualRetainedContent() {
        var low=MetaCatalogBufferPolicy.forWorkers(2);
        assertEquals(32,low.titleTarget(24,100));
        assertTrue(low.allowsSpeculation(511,31));
        assertFalse(low.allowsSpeculation(512,31));
        assertFalse(low.allowsSpeculation(511,32));
        assertEquals(64,MetaCatalogBufferPolicy.forWorkers(4).titleTarget(24,Integer.MAX_VALUE));
    }
}
