package com.lagradost.cloudstream3.network;

import org.junit.Test;

import static org.junit.Assert.assertThrows;

public final class OrbitJsonInputLimitsTest {
    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int i = 0; i < count; i++) result.append(value);
        return result.toString();
    }

    @Test public void normalAndEscapedTextRemainAccepted() {
        OrbitJsonInputLimits.check("{\"title\":\"quote \\\" and \\\\ " + repeat('[', 200)
                + "\",\"items\":[1,-12.5e-20,2E+30],\"year\":2026}");
        OrbitJsonInputLimits.check(repeat('[', 128) + "0" + repeat(']', 128));
        OrbitJsonInputLimits.check("1e1000");
    }

    @Test public void rejectsExcessiveDepthBeforeEitherDecoderRuns() {
        assertThrows(IllegalArgumentException.class, () ->
                OrbitJsonInputLimits.check(repeat('[', 129) + "0" + repeat(']', 129)));
        assertThrows(IllegalArgumentException.class, () ->
                OrbitJsonInputLimits.check(repeat('[', 10000)));
    }

    @Test public void rejectsUnboundedNumbersAndExponents() {
        assertThrows(IllegalArgumentException.class, () ->
                OrbitJsonInputLimits.check(repeat('1', 1001)));
        assertThrows(IllegalArgumentException.class, () -> OrbitJsonInputLimits.check("1e1001"));
        assertThrows(IllegalArgumentException.class, () -> OrbitJsonInputLimits.check("1e-999999999"));
    }

    @Test public void rejectsOverBudgetDocuments() {
        assertThrows(IllegalArgumentException.class, () ->
                OrbitJsonInputLimits.check(repeat(' ', OrbitJsonInputLimits.MAX_DOCUMENT_CHARS + 1)));
    }
}
