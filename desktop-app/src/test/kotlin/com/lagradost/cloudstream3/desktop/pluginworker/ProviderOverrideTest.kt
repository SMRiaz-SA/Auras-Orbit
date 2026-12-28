package com.lagradost.cloudstream3.desktop.pluginworker

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.ProvidersInfoJson
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ProviderOverrideTest {
    @Test
    fun appliesOnlyMatchingOverridesWhenProviderAllowsThem() {
        val provider = object : MainAPI() {}
        provider.name = "Original"
        provider.mainUrl = "https://original.example"
        provider.storedCredentials = "old"
        val overrides = mapOf("Example" to ProvidersInfoJson("Updated", "https://updated.example", "new", 1))

        applyProviderOverride(provider, "Other", overrides)
        assertEquals("Original", provider.name)
        assertEquals("https://original.example", provider.mainUrl)
        assertEquals("old", provider.storedCredentials)

        provider.canBeOverridden = false
        applyProviderOverride(provider, "Example", overrides)
        assertFalse(provider.canBeOverridden)
        assertEquals("Original", provider.name)
        assertEquals("https://original.example", provider.mainUrl)
        assertEquals("old", provider.storedCredentials)

        provider.canBeOverridden = true
        applyProviderOverride(provider, "Example", overrides)
        assertEquals("Updated", provider.name)
        assertEquals("https://updated.example", provider.mainUrl)
        assertEquals("new", provider.storedCredentials)
    }

    @Test
    fun preservesUrlForUnspecifiedOverrideAndClearsCredentials() {
        val provider = object : MainAPI() {}
        provider.mainUrl = "https://original.example"
        provider.storedCredentials = "old"
        applyProviderOverride(provider, "Example", mapOf("Example" to ProvidersInfoJson("Updated", "NONE", null, 1)))
        assertEquals("https://original.example", provider.mainUrl)
        assertEquals(null, provider.storedCredentials)
    }
}
