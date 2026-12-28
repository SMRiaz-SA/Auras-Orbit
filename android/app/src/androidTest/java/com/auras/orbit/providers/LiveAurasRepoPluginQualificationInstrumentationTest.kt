package com.auras.orbit.providers

import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.auras.orbit.OrbitApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Installs the current AurasRepo StreamPlay package into the active disposable profile. */
@RunWith(AndroidJUnit4::class)
class LiveAurasRepoPluginQualificationInstrumentationTest {
    @Test
    fun currentAurasRepoStreamPlayInstallsAndRegistersForTheActiveProfile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val disposableUserId = Process.myUserHandle().hashCode()
        assertTrue("live provider qualification must run in a disposable Android user",
            disposableUserId != 0)
        assertEquals("explicit disposable Android user ID required", disposableUserId.toString(),
            InstrumentationRegistry.getArguments().getString("disposableUserId", ""))
        assertEquals("com.auras.orbit", context.packageName)
        val app = context.applicationContext as OrbitApplication
        val manager = app.cloudStreamExtensionManager

        val repository = manager.addRepository("aurasrepo")
        val refreshedRepository = manager.refreshRepository(repository.repository.url)
        val refreshedCatalog = manager.getCatalog(refreshedRepository.url)
        assertTrue("AurasRepo must expose plugin entries", refreshedCatalog.isNotEmpty())
        val candidates = refreshedCatalog.filter {
            it.internalName.equals("StreamplayForAuras", ignoreCase = true)
        }
        assertEquals("AurasRepo must resolve exactly one StreamPlay record", 1, candidates.size)
        val candidate = candidates.single()
        val expectedDigest = candidate.expectedSha256?.takeIf { it.isNotBlank() }
        val installed = checkNotNull(manager.getInstalledPlugin(candidate.id)?.takeIf {
            it.version == candidate.version &&
                (expectedDigest == null || it.sha256.equals(expectedDigest, ignoreCase = true))
        } ?: manager.installPlugin(candidate))
        assertEquals(candidate.id, installed.id)
        assertEquals(candidate.version, installed.version)
        if (expectedDigest != null) {
            assertEquals(expectedDigest.lowercase(), installed.sha256.lowercase())
        }

        val profile = checkNotNull(app.localProfileStore.activeProfile) {
            "The disposable Orbit profile must be active"
        }
        assertTrue(manager.setEnabledForProfile(profile.id, installed.id, true))

        val completed = CountDownLatch(1)
        var success = false
        var failureCount = -1
        app.reconcilePluginsForProfile(profile.id) { ok, failures ->
            success = ok
            failureCount = failures.size
            completed.countDown()
        }
        assertTrue("StreamPlay profile reconciliation timed out", completed.await(90, TimeUnit.SECONDS))
        assertTrue("StreamPlay profile reconciliation failed ($failureCount errors)", success)

        val providers = app.getMediaProvidersForProfile(profile.id)
        val streamPlay = providers.singleOrNull { it.owningPluginId() == installed.id }
        assertTrue(
            "The installed AurasRepo package must register a live provider",
            streamPlay != null,
        )
        val searchResults = checkNotNull(streamPlay).search(SearchRequest("Sintel", SearchType.ALL, 1))
        assertTrue(
            "The live AurasRepo StreamPlay provider must complete the licensed Sintel discovery query",
            searchResults.any { it.title.contains("Sintel", ignoreCase = true) },
        )
        Log.i("OrbitLiveQualification", "AurasRepo StreamPlay installed and registered; providerCount=${providers.size}")
    }
}
