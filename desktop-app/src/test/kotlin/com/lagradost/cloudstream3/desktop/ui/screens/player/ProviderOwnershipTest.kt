package com.lagradost.cloudstream3.desktop.ui.screens.player

import com.lagradost.cloudstream3.MainAPI
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ProviderOwnershipTest {
    private fun provider(path: String) = object : MainAPI() {
        override var name = "StreamPlay"
        override var mainUrl = "https://example.invalid"
    }.also { it.sourcePlugin = path }

    @Test fun selectedInstanceAndPersistentSourceDisambiguateNames() {
        val first = provider("C:/Extensions/AurasRepo/StreamPlay.jar")
        val second = provider("C:/Extensions/PhisherRepo/StreamPlay.jar")
        val registered = listOf(first, second)
        assertSame(first, ProviderOwnership.resolve(first, first.name, null, registered))
        assertNull(ProviderOwnership.resolve(null, first.name, null, registered))
        val id = ProviderOwnership.sourceId(first)
        assertSame(first, ProviderOwnership.resolve(null, first.name, id, registered))
        assertNull(ProviderOwnership.resolve(null, first.name, id, listOf(second)))
        assertNull(ProviderOwnership.resolve(first, first.name, id, listOf(second)))
        assertEquals(id, ProviderOwnership.sourceId(provider("D:/Portable/Extensions/AurasRepo/StreamPlay.jar")))
        val builtIn = provider("built-in")
        assertSame(builtIn, ProviderOwnership.resolve(null, builtIn.name, ProviderOwnership.sourceId(builtIn), listOf(builtIn, first)))
    }
}
