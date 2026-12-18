package com.lagradost.cloudstream3.desktop.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvIdleTransitionTest {
    @Test
    fun `waits for idle before reporting success`() = runBlocking {
        var waits = 0
        assertTrue(awaitMpvIdle({ if (waits == 2) "yes" else "no" }) { waits++ })
        assertEquals(2, waits)
    }

    @Test
    fun `unknown or stuck state fails closed within the retry budget`() = runBlocking {
        var waits = 0
        assertFalse(awaitMpvIdle({ null }) { waits++ })
        assertEquals(20, waits)
    }

    @Test
    fun `cancellation is not converted into idle success`() = runBlocking {
        assertFailsWith<CancellationException> {
            awaitMpvIdle({ "no" }) { throw CancellationException("superseded") }
        }
        Unit
    }
}
