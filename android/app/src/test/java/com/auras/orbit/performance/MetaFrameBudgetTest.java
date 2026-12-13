package com.auras.orbit.performance;
import org.junit.Test;
import static org.junit.Assert.*;
public class MetaFrameBudgetTest {
    @Test public void sustainedPressureAndRecovery() {
        MetaFrameBudget b=new MetaFrameBudget();
        for(int n=0;n<3;n++) b.record(true,n*17);
        assertFalse(b.underPressure(35));
        b.record(true,51); assertTrue(b.underPressure(51));
        for(int n=0;n<5;n++) b.record(false,68+n*17);
        assertTrue(b.underPressure(136));
        b.record(false,153); assertFalse(b.underPressure(153));
    }
    @Test public void staleSignalsDoNotSuppressNewWork() {
        MetaFrameBudget b=new MetaFrameBudget();
        for(int n=0;n<4;n++) b.record(true,n*17);
        assertFalse(b.underPressure(2000));
        b.record(false,2000); assertFalse(b.underPressure(2000));
        b.reset(); assertFalse(b.hasRecentSamples(2001));
    }
}
