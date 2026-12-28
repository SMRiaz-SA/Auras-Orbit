package com.lagradost.cloudstream3.desktop.network

import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

class BrowserProxyCancellationTest {
    private fun session(domain: String = "example.test"): SystemBrowserCdpBypass.ProxySession {
        val process = object : Process() {
            override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
            override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun waitFor() = 0
            override fun exitValue() = 0
            override fun destroy() = Unit
        }
        return SystemBrowserCdpBypass.ProxySession(domain, 1, process, "test", File("test"))
    }

    @Test
    fun localTimeoutReturnsNullAndRemovesRequest() = runBlocking {
        val session = session()
        val response = CompletableDeferred<String?>()
        session.pendingFetches[1] = response
        assertNull(SystemBrowserCdpBypass.awaitProxyResponse(session, 1, response, 5))
        assertFalse(session.pendingFetches.containsKey(1))
    }

    @Test
    fun callerCancellationPropagatesAndRemovesRequest() = runBlocking {
        val session = session()
        val response = CompletableDeferred<String?>()
        session.pendingFetches[1] = response
        assertFailsWith<TimeoutCancellationException> {
            withTimeout(20) {
                SystemBrowserCdpBypass.awaitProxyResponse(session, 1, response, 60_000)
            }
        }
        assertFalse(session.pendingFetches.containsKey(1))
    }

    @Test
    fun unrelatedHostCannotActivatePendingSession() {
        val pending = session()
        val active = session("other.test")
        assertNull(SystemBrowserCdpBypass.selectProxySession("unrelated.test", pending) { null })
        assertSame(active, SystemBrowserCdpBypass.selectProxySession("other.test", pending) { active })
        assertSame(pending, SystemBrowserCdpBypass.selectProxySession(" EXAMPLE.TEST ", pending) { null })
        assertSame(pending, SystemBrowserCdpBypass.selectProxySession("", pending) { null })
    }

    @Test
    fun replacingPendingSessionRetiresOnlyPreviousOwner() {
        val previous = session()
        val replacement = session("other.test")
        val pending = AtomicReference<SystemBrowserCdpBypass.ProxySession?>(previous)
        val retired = mutableListOf<SystemBrowserCdpBypass.ProxySession>()
        SystemBrowserCdpBypass.replacePendingSession(pending, replacement) { retired.add(it) }
        assertSame(replacement, pending.get())
        assertEquals(1, retired.size)
        assertSame(previous, retired.single())
        SystemBrowserCdpBypass.replacePendingSession(pending, replacement) { retired.add(it) }
        assertEquals(1, retired.size)
    }
}
