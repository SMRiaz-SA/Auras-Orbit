package com.lagradost.cloudstream3.desktop.pluginworker

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RetiringWorkerRegistryTest {
    @Test
    fun staleWorkerCannotPublishAfterRetirementAndReplacement() {
        val registry = RetiringWorkerRegistry<String, Any>()
        val first = registry.getOrCreate("plugin") { Any() }
        registry.retire("plugin") { }
        val replacement = registry.getOrCreate("plugin") { Any() }
        var published = false
        assertFailsWith<IllegalStateException> {
            registry.publishIfCurrent("plugin", first) { published = true }
        }
        assertTrue(!published)
        registry.publishIfCurrent("plugin", replacement) { published = true }
        assertTrue(published)
    }

    @Test
    fun publicationCompletesBeforeRetirementCanDispose() {
        val registry = RetiringWorkerRegistry<String, Any>()
        val worker = registry.getOrCreate("plugin") { Any() }
        val publishing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val retirementStarted = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val publication = executor.submit {
                registry.publishIfCurrent("plugin", worker) {
                    publishing.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
            }
            assertTrue(publishing.await(5, TimeUnit.SECONDS))
            val retirement = executor.submit {
                retirementStarted.countDown()
                registry.retire("plugin") { assertSame(worker, it) }
            }
            assertTrue(retirementStarted.await(5, TimeUnit.SECONDS))
            release.countDown()
            publication.get(5, TimeUnit.SECONDS)
            retirement.get(5, TimeUnit.SECONDS)
            assertFailsWith<IllegalStateException> { registry.publishIfCurrent("plugin", worker) { } }
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun pluginRetirementRejectsAdmissionUntilDisposalFinishes() {
        val registry = RetiringWorkerRegistry<String, Any>()
        val first = registry.getOrCreate("plugin") { Any() }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val retirement = executor.submit {
                registry.retire("plugin") { worker ->
                    assertSame(first, worker)
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFailsWith<IllegalStateException> { registry.getOrCreate("plugin") { Any() } }
            val other = registry.getOrCreate("other") { Any() }
            assertSame(other, registry.getOrCreate("other") { Any() })
            release.countDown()
            retirement.get(5, TimeUnit.SECONDS)
            assertNotSame(first, registry.getOrCreate("plugin") { Any() })
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun globalRetirementRejectsNewKeysAndReopensAfterFailure() {
        val registry = RetiringWorkerRegistry<String, Any>()
        val first = registry.getOrCreate("plugin") { Any() }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val retirement = executor.submit {
                assertFailsWith<IllegalStateException> {
                    registry.retireAll { workers ->
                        assertSame(first, workers["plugin"])
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        error("disposal failed")
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFailsWith<IllegalStateException> { registry.getOrCreate("plugin") { Any() } }
            assertFailsWith<IllegalStateException> { registry.getOrCreate("new") { Any() } }
            release.countDown()
            retirement.get(5, TimeUnit.SECONDS)
            assertNotSame(first, registry.getOrCreate("plugin") { Any() })
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun failedPluginDisposalReopensAdmission() {
        val registry = RetiringWorkerRegistry<String, Any>()
        val first = registry.getOrCreate("plugin") { Any() }
        assertFailsWith<IllegalStateException> { registry.retire("plugin") { error("failed") } }
        assertNotSame(first, registry.getOrCreate("plugin") { Any() })
    }
}
