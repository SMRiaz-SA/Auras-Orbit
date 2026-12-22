package com.lagradost.cloudstream3.desktop.pluginworker

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConcurrentWorkerShutdownTest {
    @Test
    fun independentWorkersCloseConcurrentlyAndFailuresDoNotSkipOthers() {
        val started = AtomicInteger()
        val together = CompletableDeferred<Unit>()
        val closed = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val failures = closeWorkersConcurrently(listOf(1, 2, 3)) { worker ->
            if (started.incrementAndGet() >= 2) together.complete(Unit)
            withTimeout(5_000) { together.await() }
            closed.add(worker)
            if (worker == 2) throw IllegalStateException("shutdown failed")
        }
        assertEquals(setOf(1, 2, 3), closed.toSet())
        assertEquals(1, failures.size)
        assertTrue(failures.single() is IllegalStateException)
    }

    @Test
    fun shutdownCanSuspendForWorkOnASingleThreadDispatcher() {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val failures = closeWorkersConcurrently(listOf(1, 2)) {
                withTimeout(5_000) { withContext(dispatcher) { Unit } }
            }
            assertTrue(failures.isEmpty())
        }
    }
}
