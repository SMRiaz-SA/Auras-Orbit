package com.lagradost.cloudstream3.desktop.pluginworker

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress

class ScopedPluginHttpBrokerTest {
    @Test fun handleRejectsPrivateAddressFromResolver() {
        var clockReads = 0
        ScopedPluginHttpBroker(
            setOf("https://example.com"),
            nanoTime = {
                clockReads++
                0L
            },
            resolveForTest = { _, _ -> listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) },
        ).use { broker ->
            val frame = ProviderRpcJson.mapper.createObjectNode()
                .put("operation", "brokerHttp").put("requestId", "private")
                .put("capability", broker.capability).put("method", "GET")
                .put("url", "https://example.com/")
            assertFalse(broker.handle(frame).path("ok").asBoolean())
            assertEquals(2, clockReads)
        }
    }

    @Test fun handleRejectsWhenDnsConsumesDeadline() {
        var now = 0L
        var resolved = false
        var clockReads = 0
        ScopedPluginHttpBroker(
            setOf("https://example.com"),
            nanoTime = {
                clockReads++
                now
            },
            resolveForTest = { host, budget ->
                assertEquals("example.com", host)
                assertEquals(java.util.concurrent.TimeUnit.SECONDS.toNanos(15), budget)
                resolved = true
                now += budget
                // No DNS or external network is used by this test.
                listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)))
            },
        ).use { broker ->
            val frame = ProviderRpcJson.mapper.createObjectNode()
                .put("operation", "brokerHttp").put("requestId", "deadline")
                .put("capability", broker.capability).put("method", "GET")
                .put("url", "https://example.com/")
            assertFalse(broker.handle(frame).path("ok").asBoolean())
            assertTrue(resolved)
            assertEquals(3, clockReads)
        }
    }

    @Test fun rejectsPrivateAndSpecialAddresses() {
        for (address in listOf(
            "127.0.0.1", "10.0.0.1", "169.254.169.254", "100.64.0.1",
            "192.0.0.8", "192.0.0.11", "192.0.1.1", "192.168.0.1",
            "::1", "fe80::1", "fc00::1", "2001::1", "2001:1::4", "2001:2::1",
            "2001:4::1", "2001:4:111::1", "2001:40::1", "2001:db8::1", "2002::1",
            "3fff::1", "3fff:0fff::1",
        )) {
            assertFalse(ScopedPluginHttpBroker.isPublic(InetAddress.getByName(address)), address)
        }
        for (address in listOf(
            "8.8.8.8", "192.0.0.9", "192.0.0.10", "2001:1::1", "2001:1::2", "2001:1::3",
            "2001:3::1", "2001:4:112::1", "2001:20::1", "2001:2f::1", "2001:30::1", "2001:3f::1",
            "2606:4700:4700::1111", "3fff:1000::1",
        )) {
            assertTrue(ScopedPluginHttpBroker.isPublic(InetAddress.getByName(address)), address)
        }
    }

    @Test fun dnsTimeConsumesCallBudget() {
        assertEquals(25L, ScopedPluginHttpBroker.remainingNanos(100L, 75L))
        assertThrows(IllegalArgumentException::class.java) { ScopedPluginHttpBroker.remainingNanos(100L, 100L) }
        assertThrows(IllegalArgumentException::class.java) { ScopedPluginHttpBroker.remainingNanos(100L, 101L) }
    }

    @Test fun parsesOnlyCanonicalBoundedGrants() {
        fun parse(value: String) = ScopedPluginHttpBroker.parseApprovedOrigins(value.toByteArray(Charsets.US_ASCII))
        assertEquals(
            setOf("https://example.com", "https://cdn.example.com:8443"),
            parse("https://example.com\r\nhttps://cdn.example.com:8443\r\n"),
        )
        assertEquals("https://example.com", ScopedPluginHttpBroker.originOf("https://example.com:443/path?q=1".toHttpUrl()))
        assertEquals("https://cdn.example.com:8443", ScopedPluginHttpBroker.originOf("https://cdn.example.com:8443/path".toHttpUrl()))
        for (invalid in listOf(
            "", "http://example.com", "https://EXAMPLE.com", "https://example.com/",
            "https://example.com/path", "https://user@example.com", "https://example.com?token=x",
            "https://example.com\nhttps://example.com", "https://example.com\n\n",
        )) {
            try {
                parse(invalid)
                fail(invalid)
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun requiresCapabilityAndExplicitOrigin() {
        ScopedPluginHttpBroker(setOf("https://example.com")).use { broker ->
            fun frame(capability: String, url: String) = ProviderRpcJson.mapper.createObjectNode()
                .put("operation", "brokerHttp").put("requestId", "test")
                .put("capability", capability).put("method", "GET").put("url", url)
            assertFalse(broker.handle(frame("wrong", "https://example.com/")).path("ok").asBoolean())
            assertFalse(broker.handle(frame(broker.capability, "https://example.org/")).path("ok").asBoolean())
            assertFalse(broker.handle(frame(broker.capability, "http://example.com/")).path("ok").asBoolean())
            broker.close()
            assertFalse(broker.handle(frame(broker.capability, "https://example.com/")).path("ok").asBoolean())
        }
    }

    @Test fun workerRejectsUnsupportedMethodsWithoutHostCall() {
        val interceptor = ScopedPluginHttpInterceptor("capability") { error("Unexpected host call") }
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        try {
            client.newCall(
                Request.Builder().url("https://example.com/").post(
                    byteArrayOf(1).toRequestBody(),
                ).build(),
            ).execute().close()
            fail("POST accepted")
        } catch (_: IOException) { }
    }
}
