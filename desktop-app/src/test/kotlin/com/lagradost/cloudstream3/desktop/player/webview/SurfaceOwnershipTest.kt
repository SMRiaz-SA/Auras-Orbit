package com.lagradost.cloudstream3.desktop.player.webview

import org.junit.jupiter.api.Test
import kotlin.test.*

class SurfaceOwnershipTest {
    @Test fun failedOpenDoesNotGrantRetirementRights() {
        val gate = SurfaceOwnership()
        val first = Any()
        val second = Any()
        val failed = assertNotNull(gate.begin(first))
        assertFalse(gate.opened(failed, false))
        val next = assertNotNull(gate.begin(second))
        assertFalse(gate.opened(next, true))
        assertNull(gate.retire(first))
        assertSame(next, gate.active(second))
        assertFalse(gate.isActive(failed))
    }

    @Test fun delayedRetirementCannotReleaseAnotherOwner() {
        val gate = SurfaceOwnership()
        val first = Any()
        val second = Any()
        val a = assertNotNull(gate.begin(first))
        gate.opened(a, true)
        assertSame(a, gate.retire(first))
        assertFalse(gate.isActive(a))
        assertNull(gate.begin(second))
        assertNull(gate.retire(first))
        gate.retired(a)
        val b = assertNotNull(gate.begin(second))
        gate.opened(b, true)
        assertFailsWith<IllegalStateException> { gate.retired(a) }
        assertSame(b, gate.active(second))
        assertNull(gate.retire(first))
    }

    @Test fun cancellationDuringOpeningRequiresTeardownOnlyAfterSuccessfulOpen() {
        val gate = SurfaceOwnership()
        val owner = Any()
        val opening = assertNotNull(gate.begin(owner))
        assertNull(gate.retire(owner))
        assertNull(gate.begin(Any()))
        assertTrue(gate.opened(opening, true))
        assertFalse(gate.isActive(opening))
        gate.retired(opening)
        assertTrue(gate.available())

        val failure = assertNotNull(gate.begin(owner))
        assertNull(gate.retire(owner))
        assertFalse(gate.opened(failure, false))
        assertTrue(gate.available())
    }

    @Test fun staleOperationsAndCallbacksDoNotCrossOwnershipGeneration() {
        val gate = SurfaceOwnership()
        val owner = Any()
        val old = assertNotNull(gate.begin(owner))
        gate.opened(old, true)
        gate.retire(owner)
        gate.retired(old)
        val fresh = assertNotNull(gate.begin(owner))
        gate.opened(fresh, true)
        assertFalse(gate.isActive(old))
        var calls = 0
        gate.runActive(Any()) { calls++ }
        gate.runActive(owner) {
            assertSame(fresh, it)
            calls++
        }
        assertEquals(1, calls)
    }
}
