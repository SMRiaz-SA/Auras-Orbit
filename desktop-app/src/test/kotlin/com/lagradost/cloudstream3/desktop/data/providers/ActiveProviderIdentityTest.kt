package com.lagradost.cloudstream3.desktop.data.providers

import com.lagradost.cloudstream3.MainAPI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ActiveProviderIdentityTest {
    private fun provider(source: String) = object : MainAPI() {
        override var name = "StreamPlay"
        override var mainUrl = "https://example.invalid"
    }.also { it.sourcePlugin = source }

    @Test fun scopedKeysAndSelectionsRequireTheOwner() {
        val first = provider("C:/Extensions/AurasRepo/StreamPlay.jar")
        val second = provider("C:/Extensions/OtherRepo/StreamPlay.jar")
        val ordered = listOf(second, first)
        val key = ActiveProviderIdentity.key(first)
        assertEquals("AurasRepo::StreamPlay", key)
        assertSame(first, ordered.firstOrNull { ActiveProviderIdentity.matches(it, key) })
        assertFalse(ActiveProviderIdentity.matches(second, key))
        assertFalse(ActiveProviderIdentity.matches(second, "Missing::StreamPlay"))
        assertSame(first, ActiveProviderIdentity.resolve(ordered, first.name, first.sourcePlugin))
        assertNull(ActiveProviderIdentity.resolve(listOf(second), first.name, first.sourcePlugin))
        assertFalse(ActiveProviderIdentity.sameOwner(first, second))
        assertTrue(ActiveProviderIdentity.sameOwner(first, provider(first.sourcePlugin!!)))
        assertTrue(ActiveProviderIdentity.shouldCloseProxy(first, second))
        assertTrue(ActiveProviderIdentity.shouldCloseProxy(first, null))
        assertFalse(ActiveProviderIdentity.shouldCloseProxy(first, provider(first.sourcePlugin!!)))
        assertFalse(ActiveProviderIdentity.shouldCloseProxy(null, first))
    }

    @Test fun legacyNamesRemainUnscoped() {
        val first = provider("C:/Extensions/AurasRepo/StreamPlay.jar")
        assertTrue(ActiveProviderIdentity.matches(first, first.name))
        assertSame(first, ActiveProviderIdentity.resolve(listOf(first), first.name, null))
    }
}
