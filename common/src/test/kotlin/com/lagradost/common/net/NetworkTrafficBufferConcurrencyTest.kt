package com.lagradost.common.net

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NetworkTrafficBufferConcurrencyTest {
    @Test
    fun concurrentCompletionsPreserveEveryEntry() {
        NetworkTrafficBuffer.clear()
        val pool = Executors.newFixedThreadPool(12)
        try {
            val tasks = (1..240).map { number ->
                Callable {
                    val id = NetworkTrafficBuffer.recordStart(
                        "GET",
                        "https://example.invalid/$number",
                        "example.invalid",
                        "/$number",
                        emptyMap(),
                    )
                    NetworkTrafficBuffer.recordComplete(id, 200, "OK", 1, emptyMap())
                    id
                }
            }
            val ids = pool.invokeAll(tasks, 30, TimeUnit.SECONDS).map { it.get() }.toSet()
            val snapshot = NetworkTrafficBuffer.getSnapshot()
            assertEquals(240, ids.size)
            assertEquals(ids, snapshot.map { it.id }.toSet())
            assertEquals(240, snapshot.size)
            assertTrue(snapshot.all { it.statusCode == 200 })
        } finally {
            pool.shutdownNow()
            NetworkTrafficBuffer.clear()
        }
    }

    @Test
    fun clearedRequestsDoNotReappearOnCompletion() {
        NetworkTrafficBuffer.clear()
        val id = NetworkTrafficBuffer.recordStart("GET", "https://example.invalid", "example.invalid", "/", emptyMap())
        NetworkTrafficBuffer.clear()
        NetworkTrafficBuffer.recordComplete(id, 200, "OK", 1, emptyMap())
        assertTrue(NetworkTrafficBuffer.getSnapshot().isEmpty())
    }
}
