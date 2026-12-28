package com.lagradost.runtime.security

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PluginIsolationPolicyTest {
    @Test fun ordinaryHostCannotEnterVerifiedContainer() {
        assertFailsWith<IllegalStateException> { PluginIsolationPolicy.enterVerifiedContainer() }
    }

    @Test fun strictPolicyIsExplicitAndInvalidValuesAreRejected() {
        assertFalse(PluginIsolationPolicy.parse(null))
        assertFalse(PluginIsolationPolicy.parse("false"))
        assertTrue(PluginIsolationPolicy.parse("true"))
        assertFailsWith<IllegalArgumentException> { PluginIsolationPolicy.parse("TRUE") }
        assertFailsWith<IllegalArgumentException> { PluginIsolationPolicy.parse("") }
    }

    @Test fun compatibilityRouteCannotSatisfyIsolationRequirement() {
        PluginIsolationPolicy.requireCompatibilityAllowed(false, "fixture")
        assertFailsWith<IllegalStateException> {
            PluginIsolationPolicy.requireCompatibilityAllowed(true, "fixture")
        }
    }
}
