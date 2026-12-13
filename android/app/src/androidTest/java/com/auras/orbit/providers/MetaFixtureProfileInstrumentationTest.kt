package com.auras.orbit.providers

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.auras.orbit.OrbitApplication
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MetaFixtureProfileInstrumentationTest {
    @Test fun selectBlankFixtureProfile() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.auras.orbit.meta", target.packageName)
        val app = target.applicationContext as OrbitApplication
        val store = app.localProfileStore
        val profile = store.profiles.firstOrNull { it.name == "Meta deterministic fixtures" }
            ?: store.createProfile("Meta deterministic fixtures")!!
        store.selectProfile(profile.id)
        val latch = CountDownLatch(1)
        var success = false
        app.reconcilePluginsForProfile(profile.id) { ok, _ -> success = ok; latch.countDown() }
        assertTrue(latch.await(90, TimeUnit.SECONDS) && success)
        assertTrue("fixture profile must have no registered providers", app.getMediaProvidersForProfile(profile.id).isEmpty())
    }
}