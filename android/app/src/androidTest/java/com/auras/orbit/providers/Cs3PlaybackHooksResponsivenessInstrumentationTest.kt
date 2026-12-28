package com.auras.orbit.providers

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Guards the player UI thread from a slow CS3 video-interceptor callback. */
@RunWith(AndroidJUnit4::class)
class Cs3PlaybackHooksResponsivenessInstrumentationTest {
    @Test
    fun selectedProviderVideoInterceptorCallbackRunsOffMainThread() {
        val coordinator = ProviderOperationCoordinator(1)
        val providerEntered = CountDownLatch(1)
        val releaseProvider = CountDownLatch(1)
        val providerExited = CountDownLatch(1)
        val callbackTimedOut = AtomicBoolean()
        val heartbeat = CountDownLatch(1)
        val heartbeatRanOnMainThread = AtomicBoolean()
        val predicateHeartbeat = CountDownLatch(1)
        val predicateHeartbeatRanOnMainThread = AtomicBoolean()
        val mainThread = AtomicReference<Thread?>()
        val slowCurrent = AtomicBoolean(true)
        val recordSlowCurrentChecks = AtomicBoolean()
        val slowCurrentChecks = AtomicInteger()
        val slowCurrentThread = AtomicReference<Thread?>()
        val lastSlowCurrentResult = AtomicBoolean()
        val gateWorkerCurrentPredicate = AtomicBoolean()
        val workerCurrentGateClaimed = AtomicBoolean()
        val workerCurrentPredicateEntered = CountDownLatch(1)
        val releaseWorkerCurrentPredicate = CountDownLatch(1)
        val workerCurrentPredicateTimedOut = AtomicBoolean()
        val slowStillCurrent: () -> Boolean = {
            val current = slowCurrent.get()
            if (recordSlowCurrentChecks.get()) {
                slowCurrentChecks.incrementAndGet()
                slowCurrentThread.set(Thread.currentThread())
                lastSlowCurrentResult.set(current)
                if (gateWorkerCurrentPredicate.get()
                    && Thread.currentThread() !== mainThread.get()
                    && workerCurrentGateClaimed.compareAndSet(false, true)
                ) {
                    workerCurrentPredicateEntered.countDown()
                    try {
                        if (!releaseWorkerCurrentPredicate.await(
                                CURRENT_PREDICATE_TIMEOUT_MS, TimeUnit.MILLISECONDS,
                            )
                        ) {
                            workerCurrentPredicateTimedOut.set(true)
                        }
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        workerCurrentPredicateTimedOut.set(true)
                    }
                }
            }
            current
        }
        val verifierPredicateTracking = AtomicBoolean()
        val verifierMainPredicateCalls = AtomicInteger()
        val verifierWorkerPredicateCalls = AtomicInteger()
        val verifierWorkerThread = AtomicReference<Thread?>()
        val verifierWorkerPredicateEntered = CountDownLatch(1)
        val verifierStillCurrent: () -> Boolean = {
            if (verifierPredicateTracking.get()) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    verifierMainPredicateCalls.incrementAndGet()
                } else {
                    verifierWorkerPredicateCalls.incrementAndGet()
                    verifierWorkerThread.set(Thread.currentThread())
                    verifierWorkerPredicateEntered.countDown()
                }
            }
            true
        }

        val slowLink = fixtureLink(
            "fixture-slow", "Slow HLS fixture", "https://media.example/slow.m3u8",
            ExtractorLinkType.M3U8,
        )
        val sameProviderDashLink = fixtureLink(
            "fixture-same-provider-dash", "Same provider DASH fixture",
            "https://media.example/same-provider.mpd", ExtractorLinkType.DASH,
        )
        val otherProviderHlsLink = fixtureLink(
            "fixture-other-provider-hls", "Other provider HLS fixture",
            "https://media.example/other-provider.m3u8", ExtractorLinkType.M3U8,
        )

        val slowTrace = CallbackTrace()
        val sameProviderDashTrace = CallbackTrace()
        val otherProviderHlsTrace = CallbackTrace()
        val slowHookReference = AtomicReference<Cs3PlaybackHooks?>()
        val sameProviderDashHookReference = AtomicReference<Cs3PlaybackHooks?>()
        val otherProviderHlsHookReference = AtomicReference<Cs3PlaybackHooks?>()

        val sameProvider = object : MainAPI() {
            override fun getVideoInterceptor(link: ExtractorLink): Interceptor? {
                val trace = when (link.url) {
                    slowLink.url -> slowTrace
                    sameProviderDashLink.url -> sameProviderDashTrace
                    else -> throw AssertionError("unexpected fixture link: ${link.url}")
                }
                val hookReference = when (link.url) {
                    slowLink.url -> slowHookReference
                    sameProviderDashLink.url -> sameProviderDashHookReference
                    else -> throw AssertionError("unexpected fixture link: ${link.url}")
                }
                recordCallback(trace, hookReference)
                if (link.url == slowLink.url) {
                    providerEntered.countDown()
                    try {
                        if (!releaseProvider.await(CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                            callbackTimedOut.set(true)
                        }
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw AssertionError("fake HLS provider callback was interrupted", interrupted)
                    } finally {
                        providerExited.countDown()
                    }
                }
                return fixtureInterceptor()
            }
        }
        val otherProvider = object : MainAPI() {
            override fun getVideoInterceptor(link: ExtractorLink): Interceptor? {
                if (link.url != otherProviderHlsLink.url) {
                    throw AssertionError("unexpected other-provider fixture link: ${link.url}")
                }
                recordCallback(otherProviderHlsTrace, otherProviderHlsHookReference)
                return fixtureInterceptor()
            }
        }

        val slowSeed = playbackHook(
            "fixture-slow-plugin", "fixture-slow-provider", "Slow fixture provider",
            sameProvider, slowLink, coordinator, slowStillCurrent,
        )
        val sameProviderDashHook = playbackHook(
            "fixture-same-provider-plugin", "fixture-same-provider", "Same provider fixture",
            sameProvider, sameProviderDashLink, coordinator,
        ).also(sameProviderDashHookReference::set)
        val otherProviderHlsHook = playbackHook(
            "fixture-other-provider-plugin", "fixture-other-provider", "Other provider fixture",
            otherProvider, otherProviderHlsLink, coordinator,
        ).also(otherProviderHlsHookReference::set)

        val noHookProviderCalls = AtomicInteger()
        val noHookProvider = object : MainAPI() {
            override fun getVideoInterceptor(link: ExtractorLink): Interceptor? {
                noHookProviderCalls.incrementAndGet()
                return fixtureInterceptor()
            }
        }
        val noHook = Cs3PlaybackHooks(
            "fixture-no-video-plugin", "fixture-profile", "fixture-no-video-provider", 0,
            "No-video fixture provider", "3".repeat(64), noHookProvider, null, null,
            { true }, coordinator,
        )
        val verifierDataHook = Cs3PlaybackHooks(
            "fixture-verifier-plugin", "fixture-profile", "fixture-verifier-provider", 0,
            "Verifier fixture provider", "4".repeat(64), object : MainAPI() {}, null,
            "fixture-verifier-data", verifierStillCurrent, coordinator,
        )

        val mainHandler = Handler(Looper.getMainLooper())
        val mainTasks = mutableListOf<CountDownLatch>()
        val workers = mutableListOf<WorkerInvocation>()
        val slowChildPreparationFailure = AtomicReference<Throwable?>()
        val slowChildPreparationFinished = CountDownLatch(1)
        val slowChecksAfterFork = AtomicInteger(-1)
        val slowChecksAfterActivation = AtomicInteger(-1)
        mainTasks.add(slowChildPreparationFinished)
        val slowWrapper = AtomicReference<Interceptor?>()
        val slowWrapperFailure = AtomicReference<Throwable?>()
        val slowWrapperDurationNanos = AtomicLong(Long.MAX_VALUE)
        val slowWrapperReturned = CountDownLatch(1)
        mainTasks.add(slowWrapperReturned)

        try {
            sameProviderDashHook.activate(coordinator)
            otherProviderHlsHook.activate(coordinator)
            noHook.activate(coordinator)

            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                mainThread.set(Thread.currentThread())
            }
            // Trace the seed's registry predicate only after candidate construction. Its child
            // is forked and activated from main, matching the production playback path.
            recordSlowCurrentChecks.set(true)
            val currentChecksBeforeFork = slowCurrentChecks.get()
            assertTrue("main thread must accept slow-hook fork and activation", mainHandler.post {
                try {
                    val child = slowSeed.fork()
                    slowHookReference.set(child)
                    slowChecksAfterFork.set(slowCurrentChecks.get())
                    child.activate(coordinator)
                    slowChecksAfterActivation.set(slowCurrentChecks.get())
                } catch (failure: Throwable) {
                    slowChildPreparationFailure.set(failure)
                } finally {
                    slowChildPreparationFinished.countDown()
                }
            })
            assertTrue("slow-hook child must fork and activate on main promptly",
                slowChildPreparationFinished.await(WRAPPER_RETURN_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            assertNull("slow-hook child preparation must not fail", slowChildPreparationFailure.get())
            assertEquals("seed fork and child initialization skip main-thread registry checks",
                currentChecksBeforeFork, slowChecksAfterFork.get())
            assertEquals("activation performs exactly one registry check on main", 1,
                slowChecksAfterActivation.get() - slowChecksAfterFork.get())
            assertSame("activation registry check runs on Android main",
                mainThread.get(), slowCurrentThread.get())
            val slowHook = slowHookReference.get()
                ?: throw AssertionError("slow-hook child should be prepared")
            val currentChecksBeforeWrapper = slowCurrentChecks.get()
            gateWorkerCurrentPredicate.set(true)

            var verifierChecksBeforeActivate = -1
            var verifierChecksAfterActivate = -1
            var verifierChecksAfterStart = -1
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                verifierPredicateTracking.set(true)
                verifierChecksBeforeActivate = verifierMainPredicateCalls.get()
                verifierDataHook.activate(coordinator)
                verifierChecksAfterActivate = verifierMainPredicateCalls.get()
                verifierDataHook.startVerifierJob()
                verifierChecksAfterStart = verifierMainPredicateCalls.get()
            }
            assertEquals("verifier hook activation checks current registry state once", 1,
                verifierChecksAfterActivate - verifierChecksBeforeActivate)
            assertEquals("main-thread startVerifierJob adds no registry predicate call",
                verifierChecksAfterActivate, verifierChecksAfterStart)
            assertTrue("verifier registry predicate runs on its worker",
                verifierWorkerPredicateEntered.await(WORKER_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            assertTrue("verifier current check runs on a non-main worker",
                verifierWorkerPredicateCalls.get() > 0)
            assertNotSame("verifier registry predicate does not run on Android main",
                mainThread.get(), verifierWorkerThread.get())

            // Ask the main thread only to create the wrapper. The selected provider callback
            // must remain deferred until the wrapper is run on the simulated player worker.
            assertTrue("main thread must accept wrapper acquisition", mainHandler.post {
                val startedAt = System.nanoTime()
                try {
                    slowWrapper.set(slowHook.videoInterceptor())
                } catch (failure: Throwable) {
                    slowWrapperFailure.set(failure)
                } finally {
                    slowWrapperDurationNanos.set(System.nanoTime() - startedAt)
                    slowWrapperReturned.countDown()
                }
            })
            assertTrue(
                "selected HLS interceptor wrapper must return promptly on main",
                slowWrapperReturned.await(WRAPPER_RETURN_TIMEOUT_MS, TimeUnit.MILLISECONDS),
            )
            assertNull("slow HLS wrapper acquisition must not fail", slowWrapperFailure.get())
            val slowInterceptor = slowWrapper.get()
            assertNotNull("selected HLS link keeps an interceptor wrapper", slowInterceptor)
            assertTrue(
                "wrapper acquisition itself must stay within the prompt-return budget",
                slowWrapperDurationNanos.get() < WRAPPER_PROMPT_BUDGET_MS * NANOS_PER_MILLI,
            )
            assertEquals("provider callback is deferred until worker execution", 0, slowTrace.calls.get())
            assertEquals("main-thread wrapper acquisition skips registry validation",
                currentChecksBeforeWrapper, slowCurrentChecks.get())
            assertEquals("same-provider DASH callback is not selected", 0,
                sameProviderDashTrace.calls.get())
            assertEquals("other-provider HLS callback is not selected", 0,
                otherProviderHlsTrace.calls.get())

            val slowChain = FixtureChain(Request.Builder().url(slowLink.url).build())
            val slowInvocation = executeOnWorker(
                slowInterceptor!!, slowChain, "cs3-okhttp-datasource-slow-hls",
            ).also(workers::add)
            assertTrue("slow request must reach a worker-side current-state check",
                workerCurrentPredicateEntered.await(WORKER_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            assertSame("slow current-state predicate blocks on the wrapper worker",
                slowInvocation.thread, slowCurrentThread.get())
            assertTrue("main thread must accept the current-state heartbeat", mainHandler.post {
                predicateHeartbeatRanOnMainThread.set(Looper.myLooper() == Looper.getMainLooper())
                predicateHeartbeat.countDown()
            })
            assertTrue("main heartbeat runs while registry validation is gated on the worker",
                predicateHeartbeat.await(HEARTBEAT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            assertTrue("current-state heartbeat executes on Android main",
                predicateHeartbeatRanOnMainThread.get())
            assertEquals("worker current-state predicate is still held", 1L,
                releaseWorkerCurrentPredicate.count)
            releaseWorkerCurrentPredicate.countDown()
            gateWorkerCurrentPredicate.set(false)
            assertTrue("selected HLS provider callback must start", providerEntered.await(
                WORKER_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS,
            ))

            assertTrue("main thread must accept the heartbeat", mainHandler.post {
                heartbeatRanOnMainThread.set(Looper.myLooper() == Looper.getMainLooper())
                heartbeat.countDown()
            })
            assertTrue(
                "main-thread heartbeat must run while the worker provider callback is blocked",
                heartbeat.await(HEARTBEAT_TIMEOUT_MS, TimeUnit.MILLISECONDS),
            )
            assertTrue("heartbeat must execute on Android main", heartbeatRanOnMainThread.get())
            assertEquals("test has not released the slow callback yet", 1L, releaseProvider.count)
            assertEquals("slow callback remains blocked through the heartbeat", 1L,
                providerExited.count)
            assertSame("slow callback runs on the wrapper execution worker",
                slowInvocation.thread, slowTrace.thread.get())
            assertNotSame("slow callback runs on a thread distinct from Android main",
                mainThread.get(), slowTrace.thread.get())
            assertFalse("slow callback must not run on Android main", slowTrace.ranOnMainThread.get())
            assertTrue("slow callback runs for its active hook", slowTrace.ownerWasActive.get())
            assertFalse("worker current-state predicate does not hit its timeout",
                workerCurrentPredicateTimedOut.get())
            assertTrue("slow request validates current registry state on the worker",
                slowCurrentChecks.get() > currentChecksBeforeWrapper)
            assertSame("current-state predicate runs on the wrapper execution worker",
                slowInvocation.thread, slowCurrentThread.get())
            assertNotSame("current-state predicate does not run on Android main",
                mainThread.get(), slowCurrentThread.get())
            assertTrue("slow request remains current while its provider callback runs",
                lastSlowCurrentResult.get())

            releaseProvider.countDown()
            assertTrue("slow provider callback must exit after bounded release", providerExited.await(
                WORKER_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS,
            ))
            assertTrue("slow wrapper must pass through to its chain", slowInvocation.finished.await(
                WORKER_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS,
            ))
            assertNull("slow wrapper execution must not fail", slowInvocation.failure.get())
            assertFalse("slow callback must not hit its own timeout", callbackTimedOut.get())
            assertEquals("same provider receives the selected HLS callback once", 1,
                slowTrace.calls.get())
            assertEquals("selected HLS fixture metadata is HLS", ExtractorLinkType.M3U8,
                slowLink.type)
            assertPassThrough("slow HLS", slowChain, slowInvocation.response.get(), slowLink.url)

            assertEquals("same-provider control metadata is DASH", ExtractorLinkType.DASH,
                sameProviderDashLink.type)
            assertEquals("other-provider control metadata is HLS", ExtractorLinkType.M3U8,
                otherProviderHlsLink.type)
            assertFastWorkerCase(
                "same-provider DASH", mainHandler, mainTasks, workers, mainThread.get(),
                sameProviderDashHook, sameProviderDashTrace, sameProviderDashLink,
                "cs3-okhttp-datasource-same-provider-dash",
            )
            assertFastWorkerCase(
                "other-provider HLS", mainHandler, mainTasks, workers, mainThread.get(),
                otherProviderHlsHook, otherProviderHlsTrace, otherProviderHlsLink,
                "cs3-okhttp-datasource-other-provider-hls",
            )

            val currentChecksBeforeStaleWrapper = slowCurrentChecks.get()
            val staleInterceptor = acquireWrapperOnMain(
                mainHandler, mainTasks, slowHook, "stale selected HLS",
            )
            assertEquals("stale wrapper acquisition also skips registry validation",
                currentChecksBeforeStaleWrapper, slowCurrentChecks.get())
            slowCurrent.set(false)
            val staleChain = FixtureChain(Request.Builder().url(slowLink.url).build())
            val staleInvocation = executeOnWorker(
                staleInterceptor, staleChain, "cs3-okhttp-datasource-stale-hls",
            ).also(workers::add)
            assertTrue("stale interceptor request must finish", staleInvocation.finished.await(
                WORKER_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS,
            ))
            assertTrue("stale interceptor request fails closed with IOException",
                staleInvocation.failure.get() is IOException)
            assertTrue("stale interceptor request validates registry state",
                slowCurrentChecks.get() > currentChecksBeforeStaleWrapper)
            assertSame("stale current-state check runs on the request worker",
                staleInvocation.thread, slowCurrentThread.get())
            assertNotSame("stale current-state check does not run on Android main",
                mainThread.get(), slowCurrentThread.get())
            assertFalse("stale current-state check observes revoked state",
                lastSlowCurrentResult.get())
            assertEquals("stale request does not invoke the provider callback", 1,
                slowTrace.calls.get())
            assertEquals("stale request does not reach the downstream chain", 0,
                staleChain.proceedCalls.get())

            assertNull("link without a video hook safely has no interceptor", noHook.videoInterceptor())
            assertEquals("no-hook lookup does not call the provider", 0, noHookProviderCalls.get())
        } finally {
            releaseProvider.countDown()
            releaseWorkerCurrentPredicate.countDown()
            mainTasks.forEach { it.await(CLEANUP_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            workers.forEach { it.thread.join(CLEANUP_TIMEOUT_MS) }
            val mainQueueDrained = CountDownLatch(1)
            mainHandler.post { mainQueueDrained.countDown() }
            mainQueueDrained.await(CLEANUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            slowHookReference.get()?.close()
            slowSeed.close()
            sameProviderDashHook.close()
            otherProviderHlsHook.close()
            noHook.close()
            verifierDataHook.close()
            coordinator.close()
        }
    }

    private fun acquireWrapperOnMain(
        mainHandler: Handler,
        mainTasks: MutableList<CountDownLatch>,
        hook: Cs3PlaybackHooks,
        label: String,
    ): Interceptor {
        val result = AtomicReference<Interceptor?>()
        val failure = AtomicReference<Throwable?>()
        val durationNanos = AtomicLong(Long.MAX_VALUE)
        val completed = CountDownLatch(1)
        mainTasks.add(completed)
        assertTrue("main thread must accept $label wrapper acquisition", mainHandler.post {
            val startedAt = System.nanoTime()
            try {
                result.set(hook.videoInterceptor())
            } catch (caught: Throwable) {
                failure.set(caught)
            } finally {
                durationNanos.set(System.nanoTime() - startedAt)
                completed.countDown()
            }
        })
        assertTrue(
            "$label interceptor wrapper must return promptly on main",
            completed.await(WRAPPER_RETURN_TIMEOUT_MS, TimeUnit.MILLISECONDS),
        )
        assertNull("$label wrapper acquisition must not fail", failure.get())
        assertTrue(
            "$label wrapper acquisition itself must stay within the prompt-return budget",
            durationNanos.get() < WRAPPER_PROMPT_BUDGET_MS * NANOS_PER_MILLI,
        )
        return result.get() ?: throw AssertionError("$label link should keep an interceptor wrapper")
    }

    private fun assertFastWorkerCase(
        label: String,
        mainHandler: Handler,
        mainTasks: MutableList<CountDownLatch>,
        workers: MutableList<WorkerInvocation>,
        mainThread: Thread?,
        hook: Cs3PlaybackHooks,
        trace: CallbackTrace,
        link: ExtractorLink,
        workerName: String,
    ) {
        val interceptor = acquireWrapperOnMain(mainHandler, mainTasks, hook, label)
        assertEquals("$label provider callback waits for worker execution", 0, trace.calls.get())
        val chain = FixtureChain(Request.Builder().url(link.url).build())
        val invocation = executeOnWorker(interceptor, chain, workerName).also(workers::add)
        assertTrue("$label case must complete quickly", invocation.finished.await(
            FAST_CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS,
        ))
        assertNull("$label wrapper execution must not fail", invocation.failure.get())
        assertEquals("$label provider callback runs once", 1, trace.calls.get())
        assertSame("$label callback runs on its wrapper execution worker",
            invocation.thread, trace.thread.get())
        assertNotSame("$label callback runs on a thread distinct from Android main",
            mainThread, trace.thread.get())
        assertFalse("$label callback must not run on Android main", trace.ranOnMainThread.get())
        assertTrue("$label callback runs for its active hook", trace.ownerWasActive.get())
        assertTrue("$label callback is fast",
            trace.durationNanos.get() < CONTROL_CALLBACK_BUDGET_MS * NANOS_PER_MILLI)
        assertPassThrough(label, chain, invocation.response.get(), link.url)
    }

    private fun recordCallback(trace: CallbackTrace, hook: AtomicReference<Cs3PlaybackHooks?>) {
        val startedAt = System.nanoTime()
        trace.calls.incrementAndGet()
        trace.thread.set(Thread.currentThread())
        trace.ranOnMainThread.set(Looper.myLooper() == Looper.getMainLooper())
        trace.ownerWasActive.set(hook.get()?.isActiveOwner() == true)
        trace.durationNanos.set(System.nanoTime() - startedAt)
    }

    private fun fixtureLink(
        id: String,
        name: String,
        url: String,
        type: ExtractorLinkType,
    ) = ExtractorLink(id, name, url, "", 1080, emptyMap(), null, type, emptyList())

    private fun playbackHook(
        pluginId: String,
        providerId: String,
        apiName: String,
        provider: MainAPI,
        link: ExtractorLink,
        coordinator: ProviderOperationCoordinator,
        stillCurrent: () -> Boolean = { true },
    ) = Cs3PlaybackHooks(
        pluginId, "fixture-profile", providerId, 0, apiName, "2".repeat(64),
        provider, link, null, stillCurrent, coordinator,
    )

    private fun fixtureInterceptor(): Interceptor = Interceptor { chain ->
        chain.proceed(chain.request())
    }

    private fun executeOnWorker(
        interceptor: Interceptor,
        chain: FixtureChain,
        threadName: String,
    ): WorkerInvocation {
        val response = AtomicReference<Response?>()
        val failure = AtomicReference<Throwable?>()
        val finished = CountDownLatch(1)
        val thread = Thread({
            try {
                response.set(interceptor.intercept(chain.delegate))
            } catch (caught: Throwable) {
                failure.set(caught)
            } finally {
                finished.countDown()
            }
        }, threadName).apply { isDaemon = true }
        val invocation = WorkerInvocation(thread, response, failure, finished)
        thread.start()
        return invocation
    }

    private fun assertPassThrough(label: String, chain: FixtureChain, response: Response?, url: String) {
        assertNotNull("$label wrapper must produce a response", response)
        assertEquals("$label delegate passes through once", 1, chain.proceedCalls.get())
        assertEquals("$label delegate passes through the original URL", url,
            chain.proceededRequest.get()?.url?.toString())
        assertEquals("$label wrapper preserves the downstream response", 200, response!!.code)
    }

    private class CallbackTrace {
        val calls = AtomicInteger()
        val thread = AtomicReference<Thread?>()
        val ranOnMainThread = AtomicBoolean()
        val ownerWasActive = AtomicBoolean()
        val durationNanos = AtomicLong(Long.MAX_VALUE)
    }

    private data class WorkerInvocation(
        val thread: Thread,
        val response: AtomicReference<Response?>,
        val failure: AtomicReference<Throwable?>,
        val finished: CountDownLatch,
    )

    private class FixtureChain(private val originalRequest: Request) {
        val proceedCalls = AtomicInteger()
        val proceededRequest = AtomicReference<Request?>()

        val delegate: Interceptor.Chain = Proxy.newProxyInstance(
            Interceptor.Chain::class.java.classLoader,
            arrayOf(Interceptor.Chain::class.java),
        ) { _, method, arguments ->
            when (method.name) {
                "request" -> originalRequest
                "proceed" -> proceed(arguments!![0] as Request)
                else -> throw UnsupportedOperationException(
                    "fixture chain does not support ${method.name}",
                )
            }
        } as Interceptor.Chain

        private fun proceed(request: Request): Response {
            proceedCalls.incrementAndGet()
            proceededRequest.set(request)
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("fixture response")
                .body("fixture body".toResponseBody())
                .build()
        }
    }

    private companion object {
        const val WRAPPER_RETURN_TIMEOUT_MS = 2_000L
        const val WRAPPER_PROMPT_BUDGET_MS = 1_000L
        const val WORKER_CALLBACK_TIMEOUT_MS = 3_000L
        const val FAST_CONTROL_TIMEOUT_MS = 2_000L
        const val CONTROL_CALLBACK_BUDGET_MS = 1_000L
        const val CALLBACK_TIMEOUT_MS = 8_000L
        const val CURRENT_PREDICATE_TIMEOUT_MS = 8_000L
        const val HEARTBEAT_TIMEOUT_MS = 2_000L
        const val CLEANUP_TIMEOUT_MS = 5_000L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
