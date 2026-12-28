package com.auras.orbit.providers

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.auras.orbit.OrbitApplication
import com.auras.orbit.ui.OrbitShellActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MetaLiveRepositoryInstrumentationTest {
    private val i = InstrumentationRegistry.getInstrumentation()
    private val target = i.targetContext
    private fun find(v: View, predicate: (View) -> Boolean): View? {
        if (predicate(v)) return v
        if (v is ViewGroup) for (n in 0 until v.childCount) {
            find(v.getChildAt(n), predicate)?.let { return it }
        }
        return null
    }
    private fun field(o: Any, name: String): Any? =
        o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)
    private fun await(ms: Long, message: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        assertTrue(message, condition())
    }
    @Test fun publishedRepositoryHomeAndWarmReturn() {
        assertTrue(target.packageName in setOf("com.auras.orbit.meta", "com.auras.orbit.metabench"))
        val app = target.applicationContext as OrbitApplication
        val manager = app.cloudStreamExtensionManager
        val added = manager.addRepository("aurasrepo")
        assertTrue(added.pluginCount > 0)
        val plugin = manager.getCatalog(added.repository.url).first { it.internalName == "StreamplayForAuras" }
        val installed = manager.getInstalledPlugin(plugin.id)?.takeIf { it.version == plugin.version }
            ?: manager.installPlugin(plugin)
        Log.i("MetaLive", "repo=${added.repository.name} plugin=${plugin.name} version=${plugin.version}")
        val store = app.localProfileStore
        val profile = store.profiles.firstOrNull { it.name == "Meta live acceptance" }
            ?: store.createProfile("Meta live acceptance")!!
        store.selectProfile(profile.id)
        assertTrue(manager.setEnabledForProfile(profile.id, installed.id, true))
        val ready = CountDownLatch(1)
        var success = false
        app.reconcilePluginsForProfile(profile.id) { ok, errors ->
            success = ok
            Log.i("MetaLive", "reconcile=$ok errors=${errors.size}")
            ready.countDown()
        }
        assertTrue("live plugin reconciliation", ready.await(90, TimeUnit.SECONDS) && success)
        await(60000, "live Home provider registration") { app.getMediaProvidersForProfile(profile.id).any { it.descriptor().homeFeed } }
        val providers = app.getMediaProvidersForProfile(profile.id).filter { it.descriptor().homeFeed }
        Log.i("MetaLive", "homeProviders=${providers.size} names=${providers.joinToString { it.descriptor().name }}")
        val provider = providers.first()
        val ids = app.getMediaProvidersForProfile(profile.id).map { it.descriptor().id }
        app.providerSelectionStore.setOrderedProviderIds(profile.id, ids)
        app.providerSelectionStore.setSelectedProviderIds(profile.id, listOf(provider.descriptor().id), ids)
        val activity = i.startActivitySync(Intent(target, OrbitShellActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as OrbitShellActivity
        fun tap(tag: String) {
            i.runOnMainSync { assertTrue("missing navigation $tag", find(activity.window.decorView) { it.tag == tag }?.performClick() == true) }
        }
        val start = SystemClock.elapsedRealtime()
        i.runOnMainSync { find(activity.window.decorView) { it is TextView && it.text.toString() == "Continue" }?.performClick() }
        await(20000, "Home navigation") { var ok=false; i.runOnMainSync { ok=find(activity.window.decorView) { it.tag=="nav_HOME" }!=null }; ok }
        var initial: Any? = null
        var count = 0
        await(40000,"live catalog must return nonempty content") {
            i.runOnMainSync {
                val outcomes = field(activity,"homeProviderOutcomes") as List<*>
                val result = outcomes.filterIsInstance<ProviderOutcome<*>>().firstOrNull { it.status==ProviderOutcome.Status.SUCCESS }
                val page = result?.value as? AttributedHomePage
                count = page?.sections?.sumOf { it.section.items.size } ?: 0
                if(count>0) initial=result
            }
            count>0
        }
        Log.i("MetaLive","coldHomeMs=${SystemClock.elapsedRealtime()-start} items=$count provider=${provider.descriptor().name}")
        tap("nav_SEARCH")
        val warmStart=SystemClock.elapsedRealtime()
        tap("nav_HOME")
        var reused=false
        await(10000,"warm Home must reuse the same provider outcome") {
            i.runOnMainSync { reused=(field(activity,"homeProviderOutcomes") as List<*>).any { it===initial } }
            reused
        }
        Log.i("MetaLive","warmHomeMs=${SystemClock.elapsedRealtime()-warmStart} reused=$reused")
        val initialPage=(initial as ProviderOutcome<*>).value as AttributedHomePage
        val originalSection=initialPage.sections.first { it.section.items.isNotEmpty() }.section
        val expectCache=InstrumentationRegistry.getArguments().getString("expectSessionCache")=="true"
        if(expectCache) {
            val request=HomeRequest::class.java.getMethod("forSessionHome").invoke(null) as HomeRequest
            val begin=SystemClock.elapsedRealtime()
            val batch=app.providerOperationCoordinator.loadHomePages(listOf(provider),request,30000,null)
            try {
                await(30000,"session cache probe completes") { batch.isComplete }
                val result=batch.snapshot().first()
                assertEquals(ProviderOutcome.Status.SUCCESS,result.status)
                assertSame("exact live-registration page is reused",originalSection,result.value.sections.first { it.section.items.isNotEmpty() }.section)
                Log.i("MetaLive","sessionCacheMs=${SystemClock.elapsedRealtime()-begin} sameSection=true")
            } finally { batch.close() }
        }
        i.runOnMainSync { activity.finish() }
        await(5000,"first activity destroyed") { activity.isDestroyed }
        val reopenStart=SystemClock.elapsedRealtime()
        val reopened=i.startActivitySync(Intent(target,OrbitShellActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as OrbitShellActivity
        i.runOnMainSync { find(reopened.window.decorView) { it is TextView && it.text.toString()=="Continue" }?.performClick() }
        var reopenedPage: AttributedHomePage?=null
        await(40000,"reopened Home catalog") {
            i.runOnMainSync {
                val outcomes=field(reopened,"homeProviderOutcomes") as List<*>
                reopenedPage=outcomes.filterIsInstance<ProviderOutcome<*>>()
                    .firstOrNull { it.status==ProviderOutcome.Status.SUCCESS }?.value as? AttributedHomePage
            }
            reopenedPage?.sections?.any { it.section.items.isNotEmpty() }==true
        }
        val reopenedSection=reopenedPage!!.sections.first { it.section.items.isNotEmpty() }.section
        val reopenReused=reopenedSection===originalSection
        Log.i("MetaLive","reopenHomeMs=${SystemClock.elapsedRealtime()-reopenStart} reused=$reopenReused")
        if(expectCache) assertTrue("activity recreation reuses exact session catalog",reopenReused)
        i.runOnMainSync { reopened.finish() }
        val page=reopenedPage!!
        val nextRequest=if(page.nextProviderCursor.isNotBlank() && page.hasMoreProviderSections && !page.retryAvailable)
            HomeRequest.forProviderContinuation(page.nextProviderCursor,emptyList())
        else if(reopenedSection.nextCursor.isNotBlank())
            HomeRequest.forSection(reopenedSection.id,2,reopenedSection.nextCursor,emptyList())
        else null
        if(nextRequest!=null) {
            val nextStart=SystemClock.elapsedRealtime()
            val next=app.providerOperationCoordinator.loadHomePages(listOf(provider),nextRequest,30000,null)
            try {
                await(35000,"live continuation finishes") { next.isComplete }
                val outcome=next.snapshot().first()
                assertEquals("live continuation outcome",ProviderOutcome.Status.SUCCESS,outcome.status)
                val nextPage=outcome.value
                val nextCount=nextPage.sections.sumOf { it.section.items.size }
                assertTrue("live next page has new catalog titles",nextCount>0)
                Log.i("MetaLive","continuationMs=${SystemClock.elapsedRealtime()-nextStart} items=$nextCount providerCursor=${nextRequest.isProviderContinuationRequest}")
            } finally { next.close() }
        } else Log.i("MetaLive","continuation unavailable from live initial catalog")
    }
}
