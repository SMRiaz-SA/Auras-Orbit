package com.lagradost.cloudstream3.desktop.player.webview

import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WarmupLifecycleTest {
    @Test
    fun shutdownPreventsLateWarmupAndRunsOnce() {
        val lifecycle = WarmupLifecycle()
        val events = mutableListOf<String>()
        lifecycle.shutdown { events.add("stop") }
        lifecycle.warmup { events.add("start") }
        lifecycle.shutdown { events.add("stop again") }
        assertEquals(listOf("stop"), events)
    }

    @Test
    fun shutdownWaitsForAnInFlightWarmup() {
        val lifecycle = WarmupLifecycle()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopping = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val start = executor.submit {
                lifecycle.warmup {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    events.add("start")
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val stop = executor.submit {
                stopping.countDown()
                lifecycle.shutdown { events.add("stop") }
            }
            assertTrue(stopping.await(5, TimeUnit.SECONDS))
            release.countDown()
            start.get(5, TimeUnit.SECONDS)
            stop.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("start", "stop"), events.toList())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }
}
