package com.lagradost.cloudstream3.desktop.network

import com.lagradost.common.logging.LogBuffer
import com.lagradost.common.logging.LogLevel
import kotlinx.coroutines.CompletableDeferred
import okhttp3.WebSocket
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BrowserProxyOwnershipTest {
    private fun socket(send: () -> Boolean = { error("Unexpected socket operation") }): WebSocket = Proxy.newProxyInstance(
        WebSocket::class.java.classLoader,
        arrayOf(WebSocket::class.java),
    ) { _, method, _ ->
        if (method.name == "send") send() else error("Unexpected socket operation")
    } as WebSocket

    private fun session(): SystemBrowserCdpBypass.ProxySession {
        val process = object : Process() {
            override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
            override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun waitFor() = 0
            override fun exitValue() = 0
            override fun destroy() = Unit
        }
        return SystemBrowserCdpBypass.ProxySession("example.test", 1, process, "test", File("test"))
    }

    @Test
    fun oldSocketCannotClearReplacementSocketOrSession() {
        val session = session()
        val oldSocket = socket()
        val newSocket = socket()
        session.webSocket = newSocket
        val sessions = ConcurrentHashMap<String, SystemBrowserCdpBypass.ProxySession>()
        sessions[session.domain] = session

        SystemBrowserCdpBypass.releaseProxySocket(session, oldSocket, sessions)
        assertSame(newSocket, session.webSocket)
        assertSame(session, sessions[session.domain])
        SystemBrowserCdpBypass.releaseProxySocket(session, newSocket, sessions)
        assertNull(session.webSocket)
        assertFalse(sessions.containsKey(session.domain))
    }

    @Test
    fun oldSessionCannotRemoveEqualReplacement() {
        val old = session()
        val socket = socket()
        old.webSocket = socket
        old.settledDomain = "alias.test"
        val replacement = old.copy()
        val sessions = ConcurrentHashMap<String, SystemBrowserCdpBypass.ProxySession>()
        sessions[old.domain] = replacement
        sessions[old.settledDomain!!] = replacement

        SystemBrowserCdpBypass.releaseProxySocket(old, socket, sessions)
        assertSame(replacement, sessions[old.domain])
        assertSame(replacement, sessions[old.settledDomain!!])
    }

    @Test
    fun browserNetworkFailureDoesNotExportSignedUrl() {
        val url = "https://example.test/PATH_CANARY?signature=SIGNATURE_CANARY"
        val entry = LogBuffer.record(
            LogLevel.ERROR,
            "SystemBrowserCdpBypass",
            "Browser request failed",
            IllegalStateException("Failed to fetch $url"),
        )
        val exported = LogBuffer.exportLogsAsText(listOf(entry))
        assertFalse(exported.contains("PATH_CANARY"))
        assertFalse(exported.contains("SIGNATURE_CANARY"))
    }

    @Test
    fun failedOrClosedSocketCannotLeavePendingRequest() {
        val session = session()
        val deferred = CompletableDeferred<String?>()
        session.webSocket = socket { false }
        assertFalse(SystemBrowserCdpBypass.sendProxyCommand(session, 1, deferred, "command"))
        assertFalse(session.pendingFetches.containsKey(1))
        session.webSocket = socket { throw IllegalStateException("send failed") }
        assertFalse(SystemBrowserCdpBypass.sendProxyCommand(session, 2, deferred, "command"))
        assertFalse(session.pendingFetches.containsKey(2))
        session.webSocket = socket { true }
        session.closed = true
        assertFalse(SystemBrowserCdpBypass.sendProxyCommand(session, 3, deferred, "command"))
        assertFalse(session.pendingFetches.containsKey(3))
    }

    @Test
    fun successfulSendRegistersRequest() {
        val session = session()
        val deferred = CompletableDeferred<String?>()
        session.webSocket = socket { true }
        assertTrue(SystemBrowserCdpBypass.sendProxyCommand(session, 1, deferred, "command"))
        assertSame(deferred, session.pendingFetches[1])
    }
}
