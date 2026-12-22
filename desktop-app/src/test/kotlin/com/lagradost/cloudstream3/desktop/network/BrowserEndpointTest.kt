package com.lagradost.cloudstream3.desktop.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BrowserEndpointTest {
    @Test
    fun acceptsOnlyCompleteBrowserEndpoints() {
        val endpoint = SystemBrowserCdpBypass.parseBrowserEndpoint(listOf("12345", "/devtools/browser/abc-123"))
        assertEquals("ws://127.0.0.1:12345/devtools/browser/abc-123", endpoint?.browserSocket)
        listOf(
            listOf("0", "/devtools/browser/abc"),
            listOf("65536", "/devtools/browser/abc"),
            listOf("12345", "/devtools/page/abc"),
            listOf("12345", "/devtools/browser/abc?x"),
            listOf("12345"),
        ).forEach { assertNull(SystemBrowserCdpBypass.parseBrowserEndpoint(it)) }
    }

    @Test
    fun rejectsMalformedPagePaths() {
        assertNull(SystemBrowserCdpBypass.verifiedPageSocket("ws://127.0.0.1:12345/devtools/page/", 12345))
        assertNull(SystemBrowserCdpBypass.verifiedPageSocket("ws://127.0.0.1:12345/devtools/page/a/b", 12345))
    }
}
