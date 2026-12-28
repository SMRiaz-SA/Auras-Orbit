package com.auras.orbit.providers

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.auras.orbit.BuildConfig
import com.auras.orbit.OrbitApplication
import com.auras.orbit.extensions.CloudStreamExtensionManager
import com.auras.orbit.extensions.CS3PluginRuntime
import com.auras.orbit.extensions.OrbitCs3HostServices
import com.auras.orbit.library.LocalLibraryStore
import com.auras.orbit.navigation.ShellRoute
import com.auras.orbit.profile.LocalProfileStore
import com.auras.orbit.profile.ProviderSelectionStore
import com.auras.orbit.ui.OrbitShellActivity
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.plugins.BasePlugin
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assume.assumeTrue

/** Verifies a completed Home feed remains available until its provider metadata changes. */
@RunWith(AndroidJUnit4::class)
class HomeFeedRouteRetentionInstrumentationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var target: Context
    private lateinit var application: OrbitApplication
    private lateinit var profileStore: LocalProfileStore
    private lateinit var selectionStore: ProviderSelectionStore
    private lateinit var extensionManager: CloudStreamExtensionManager
    private lateinit var runtime: CS3PluginRuntime
    private lateinit var hostServices: OrbitCs3HostServices
    private lateinit var registry: Cs3ProviderRegistry
    private lateinit var extensionPreferences: SharedPreferences
    private lateinit var providerPreferences: SharedPreferences
    private lateinit var profilePreferences: SharedPreferences
    private var extensionSnapshot: PreferenceSnapshot? = null
    private var providerSnapshot: PreferenceSnapshot? = null
    private var profileSnapshot: PreferenceSnapshot? = null
    private var originalRuntimeProfileId: String? = null
    private var fixtureProfileId: String? = null
    private var fixtureProfileWritten = false
    private var fixtureExtensionWritten = false
    private var fixtureSelectionWritten = false
    private var shell: OrbitShellActivity? = null
    private var fixtureTransaction: OrbitCs3HostServices.LoadTransaction? = null
    private var fixtureMarker: File? = null
    private var heroArtworkFixture: HeroArtworkFixtureServer? = null

    @Before
    fun launchIsolatedShell() {
        target = instrumentation.targetContext
        assertTrue("the Home retention fixture must use an isolated app",
            target.packageName in setOf("com.auras.orbit.queuerender", "com.auras.orbit.meta", "com.auras.orbit.metabench"))
        assertFalse("the focused feed test must not enable the CS3 canary",
            BuildConfig.CS3_CANARY_BUILD)
        application = target.applicationContext as OrbitApplication
        profileStore = application.localProfileStore
        selectionStore = application.providerSelectionStore
        extensionManager = application.cloudStreamExtensionManager
        runtime = application.cS3PluginRuntime
        hostServices = OrbitCs3HostServices.get()
        registry = application.cs3ProviderRegistry
        originalRuntimeProfileId = runtime.activeProfileId

        extensionPreferences = readField(extensionManager, "preferences") as SharedPreferences
        providerPreferences = readField(selectionStore, "preferences") as SharedPreferences
        profilePreferences = readField(profileStore, "preferences") as SharedPreferences
        extensionSnapshot = snapshotPreferences(EXTENSION_PREFERENCES, extensionPreferences)
        providerSnapshot = snapshotPreferences(PROVIDER_PREFERENCES, providerPreferences)
        profileSnapshot = snapshotPreferences(PROFILE_PREFERENCES, profilePreferences)

        fixtureProfileWritten = true
        val profile = profileStore.createProfile("Home Feed Retention Fixture")
            ?: throw AssertionError("the disposable Home retention profile must be created")
        fixtureProfileId = profile.id
        profileStore.selectProfile(profile.id)

        val launch = android.content.Intent(target, OrbitShellActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(launch)
        assertTrue("the fixture must launch the actual OrbitShellActivity",
            activity is OrbitShellActivity)
        shell = activity as OrbitShellActivity
        await("the selected profile prompt or confirmed Home shell must render") {
            findText(shell!!, "Continue") != null || findTagged(shell!!, "nav_HOME") != null
        }
        findText(shell!!, "Continue")?.let { continueButton -> onMain {
            assertTrue("the disposable profile continues into Orbit", continueButton.performClick())
        } }
        await("the confirmed shell must expose Home navigation") {
            findTagged(shell!!, "nav_HOME") != null
        }
        providerSnapshot = snapshotPreferences(PROVIDER_PREFERENCES, providerPreferences)
    }

    @Test
    fun televisionHomeRecyclerContinuationTracksOnlyCapturedFingerScrolls() {
        val viewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("TV Home exposes the vertical RecyclerView viewport")
        val oldGestureId = onMainValue { readField(shell!!, "homeScrollGestureId") as Long }
        onMain {
            viewport.scrollToPosition(0)
            viewport.requestLayout()
        }
        instrumentation.waitForIdleSync()
        assertEquals("programmatic row positioning does not begin a user gesture",
            oldGestureId, onMainValue { readField(shell!!, "homeScrollGestureId") as Long })
        assertFalse("programmatic row positioning does not count as downward user movement",
            onMainValue { readField(shell!!, "homeScrollGestureScrolledDown") as Boolean })

        dispatchVerticalSwipe(viewport)
        var capturedGestureId = -1L
        await("the Home RecyclerView captures and scopes a downward finger scroll") {
            onMainValue {
                val gestureId = readField(shell!!, "homeScrollGestureId") as Long
                val activeGestureId = readField(shell!!, "homeScrollActiveGestureId") as Long
                if (readField(shell!!, "homeScrollGestureScrolledDown") as Boolean
                    && gestureId > oldGestureId && activeGestureId == gestureId) {
                    capturedGestureId = activeGestureId
                    true
                } else false
            }
        }
        assertTrue("the captured gesture remains scoped to Home", capturedGestureId > oldGestureId)
        assertTrue("no provider is required to exercise the gesture gate",
            fixtureApi.homeRequests.isEmpty())
    }

    @Test
    fun rebindingUnchangedTvHomeRowLayoutParamsDoesNotRequestLayout() {
        val activity = shell ?: throw AssertionError("the TV shell must be launched")
        val viewport = findTagged(activity, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("TV Home exposes its vertical row viewport")
        val adapter = viewport.adapter
            ?: throw AssertionError("TV Home exposes its semantic row adapter")
        await("the featured row has completed its initial layout") {
            onMainValue {
                val holder = viewport.findViewHolderForAdapterPosition(0)
                holder != null && (holder.itemView as? ViewGroup)?.childCount == 1
                    && !holder.itemView.isLayoutRequested
            }
        }
        val holder = onMainValue {
            viewport.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the featured row must remain attached for rebinding")
        }
        val contentHost = holder.itemView as? ViewGroup
            ?: throw AssertionError("the featured row uses a ViewGroup host")
        val originalContent = contentHost.getChildAt(0)
            ?: throw AssertionError("the featured row has one stable content child")
        val originalParams = holder.itemView.layoutParams as? RecyclerView.LayoutParams
            ?: throw AssertionError("the attached row has RecyclerView layout parameters")
        val originalDimensionsAndMargins = listOf(
            originalParams.width, originalParams.height, originalParams.topMargin,
            originalParams.bottomMargin, originalParams.leftMargin, originalParams.rightMargin,
        )
        onMain {
            assertFalse("the original row layout has settled", holder.itemView.isLayoutRequested)
            adapter.notifyItemChanged(0)
        }
        awaitNextAnimationFrame(holder.itemView)
        onMain {
            assertSame("a same-key, same-token bind retains the existing row content",
                originalContent, contentHost.getChildAt(0))
            assertSame("unchanged row binding retains its existing LayoutParams object",
                originalParams, holder.itemView.layoutParams)
            val reboundParams = holder.itemView.layoutParams as RecyclerView.LayoutParams
            assertEquals("unchanged row binding retains its dimensions and margins",
                originalDimensionsAndMargins, listOf(
                    reboundParams.width, reboundParams.height, reboundParams.topMargin,
                    reboundParams.bottomMargin, reboundParams.leftMargin, reboundParams.rightMargin,
                ))
            assertFalse("unchanged row LayoutParams do not request another layout",
                holder.itemView.isLayoutRequested)
        }
    }

    @Test
    fun reattachingHomeRailSkipsUnchangedStatusLayoutAndPreservesRetryControl() {
        val activity = shell ?: throw AssertionError("the TV shell must be launched")
        val viewport = findTagged(activity, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("TV Home exposes its vertical row viewport")
        val adapter = viewport.adapter
            ?: throw AssertionError("TV Home exposes its row adapter")
        val key = "instrumentation:unchanged-status"
        val stateClass = Class.forName("${OrbitShellActivity::class.java.name}\$HomeRailState")
        val state = stateClass.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(key, fixtureProfileId, null, "fixture-section", "Fixture shelf",
                "home_fixture_", 0)
        mutableListField(state, "items").add(null)

        val decor = activity.window.decorView as ViewGroup
        val hostParent = LinearLayout(activity)
        hostParent.clipChildren = false
        hostParent.clipToPadding = false
        val hostMap = mutableMapField(activity, "homeRailStatusHosts")
        val railViews = mutableMapField(activity, "homeRailViews")
        val synchronizedCounts = mutableMapField(activity, "homeRailSynchronizedItemCounts")
        val addStatusHost = OrbitShellActivity::class.java.getDeclaredMethod(
            "addHomeRailStatusHost", LinearLayout::class.java, Boolean::class.javaPrimitiveType,
            stateClass).apply { isAccessible = true }
        val updateStatus = OrbitShellActivity::class.java.getDeclaredMethod(
            "updateHomeRailStatusInPlace", stateClass, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }

        try {
            onMain {
                decor.addView(hostParent, ViewGroup.LayoutParams(1, 1))
                addStatusHost.invoke(activity, hostParent, true, state)
                setField(state, "failed", true)
                setField(state, "error", "Fixture page failed")
                updateStatus.invoke(activity, state, true)
                railViews[key] = RecyclerView(activity)
                synchronizedCounts[key] = 1
            }
            instrumentation.waitForIdleSync()

            val statusHost = hostMap[key] as? ViewGroup
                ?: throw AssertionError("the real status renderer must attach a host")
            assertTrue("the fixture status host is attached", statusHost.isAttachedToWindow)
            val retry = findView(statusHost) {
                it is Button && it.text?.toString() == "Retry"
            } ?: throw AssertionError("failed status exposes its Retry control")
            assertFalse("the initial failed status layout has settled",
                onMainValue { statusHost.isLayoutRequested })

            val rowClass = Class.forName("${OrbitShellActivity::class.java.name}\$TvHomeRowSpec")
            val row = rowClass.declaredConstructors.single().apply { isAccessible = true }
                .newInstance(activity, key, "Fixture shelf", state, "home_fixture_",
                    "fixture-status", 0, 0, null)
            val createHolder = adapter.javaClass.getMethod(
                "onCreateViewHolder", ViewGroup::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            val holder = createHolder.invoke(adapter, viewport, 0) as RecyclerView.ViewHolder
            setField(holder, "boundRow", row)
            val attach = adapter.javaClass.getMethod(
                "onViewAttachedToWindow", RecyclerView.ViewHolder::class.java)
                .apply { isAccessible = true }

            onMain {
                attach.invoke(adapter, holder)
                assertSame("reattaching an unchanged failed shelf keeps its Retry control",
                    retry, findView(statusHost) {
                        it is Button && it.text?.toString() == "Retry"
                    })
                assertFalse("unchanged attached status does not request another layout",
                    statusHost.isLayoutRequested)
            }

            setField(state, "error", "Updated fixture failure")
            onMain { updateStatus.invoke(activity, state, true) }
            instrumentation.waitForIdleSync()
            val updatedRetry = findView(statusHost) {
                it is Button && it.text?.toString() == "Retry"
            } ?: throw AssertionError("updated failed status keeps its Retry control")
            assertFalse("a changed error leaves one current Retry control", updatedRetry === retry)
            assertNotNull("the changed failure message is rendered",
                findView(statusHost) {
                    it is TextView && it.text?.toString() == "Updated fixture failure"
                })

            setField(state, "loading", true)
            onMain { updateStatus.invoke(activity, state, true) }
            instrumentation.waitForIdleSync()
            assertNull("loading status removes the Retry control",
                findView(statusHost) {
                    it is Button && it.text?.toString() == "Retry"
                })

            setField(state, "loading", false)
            setField(state, "failed", false)
            setField(state, "error", "")
            onMain { updateStatus.invoke(activity, state, true) }
            instrumentation.waitForIdleSync()
            assertEquals("successful status clears its transient children", 0,
                onMainValue { statusHost.childCount })
        } finally {
            onMain {
                hostMap.remove(key)
                railViews.remove(key)
                synchronizedCounts.remove(key)
                if (hostParent.parent is ViewGroup) {
                    (hostParent.parent as ViewGroup).removeView(hostParent)
                }
            }
        }
    }

    @Test
    fun tvHomeRowAttachDefersRailCountAndHeroRefreshes() {
        val activity = shell ?: throw AssertionError("the TV shell must be launched")
        val viewport = findTagged(activity, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("TV Home exposes its vertical row viewport")
        val outerAdapter = viewport.adapter
            ?: throw AssertionError("TV Home exposes its row adapter")
        val key = "instrumentation:deferred-attach-count"
        val stateClass = Class.forName("${OrbitShellActivity::class.java.name}\$HomeRailState")
        val state = stateClass.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(key, fixtureProfileId, null, "fixture-section", "Fixture shelf",
                "home_fixture_", 0)
        val railItems = mutableListField(state, "items")

        val decor = activity.window.decorView as ViewGroup
        val fixtureParent = LinearLayout(activity)
        fixtureParent.clipChildren = false
        fixtureParent.clipToPadding = false
        val section = LinearLayout(activity)
        val sectionTagMethod = OrbitShellActivity::class.java.getDeclaredMethod(
            "homeRailSectionHostTag", stateClass).apply { isAccessible = true }
        section.tag = sectionTagMethod.invoke(null, state)
        val rail = RecyclerView(activity).apply {
            tag = "provider_rail_view_instrumentation"
            layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
        }
        val railAdapterClass = Class.forName(
            "${OrbitShellActivity::class.java.name}\$ProviderMediaRailAdapter")
        val railAdapter = railAdapterClass.declaredConstructors.single()
            .apply { isAccessible = true }
            .newInstance(activity, readField(state, "profileId"), railItems, 0, 1, true, false, 94, false, state)
            as RecyclerView.Adapter<*>
        rail.adapter = railAdapter
        section.addView(rail, LinearLayout.LayoutParams(100, 100))

        val rowClass = Class.forName("${OrbitShellActivity::class.java.name}\$TvHomeRowSpec")
        val row = rowClass.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(activity, key, "Fixture shelf", state, "home_fixture_",
                "fixture-count", 0, 0, null)
        val createHolder = outerAdapter.javaClass.getMethod(
            "onCreateViewHolder", ViewGroup::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val holder = createHolder.invoke(outerAdapter, viewport, 0) as RecyclerView.ViewHolder
        setField(holder, "boundRow", row)
        (holder.itemView as ViewGroup).addView(section)
        fixtureParent.addView(holder.itemView, LinearLayout.LayoutParams(100, 100))

        val attach = outerAdapter.javaClass.getMethod(
            "onViewAttachedToWindow", RecyclerView.ViewHolder::class.java)
            .apply { isAccessible = true }
        val synchronizedCounts = mutableMapField(activity, "homeRailSynchronizedItemCounts")
        val railViews = mutableMapField(activity, "homeRailViews")
        val railAdapters = mutableMapField(activity, "homeRailAdapters")
        val railStates = mutableMapField(activity, "homeRailStates")
        val pendingRailSyncs = mutableMapField(activity, "pendingHomeRailAdapterSyncs")
        val pendingHeroRefreshes = mutableMapField(activity, "pendingHomeFeaturedRefreshes")
        val changes = AtomicInteger()
        val changeEvents = java.util.Collections.synchronizedList(ArrayList<String>())
        val observer = object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() {
                changes.incrementAndGet()
                changeEvents.add("changed")
            }
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                changes.incrementAndGet()
                changeEvents.add("inserted:$positionStart:$itemCount")
            }
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                changes.incrementAndGet()
                changeEvents.add("removed:$positionStart:$itemCount")
            }
        }
        railAdapter.registerAdapterDataObserver(observer)

        val previousHeroNeedsRefresh = readField(activity, "homeFeaturedNeedsRefresh") as Boolean
        val previousHeroGeneration = readField(activity, "homeFeaturedSelectionGeneration") as Int
        val heroRefreshToken = readField(activity, "homeFeaturedContentHost")
        var railRefreshWasDeferred = false
        var staleRailRefreshWasIgnored = false
        var currentRailRefreshApplied = false
        var heroRefreshWasDeferred = false
        var staleHeroRefreshWasIgnored = false
        var currentHeroRefreshApplied = false

        try {
            onMain {
                decor.addView(fixtureParent, ViewGroup.LayoutParams(1, 1))
                railStates[key] = state
                synchronizedCounts[key] = 0
            }
            instrumentation.waitForIdleSync()
            assertTrue("the fixture rail is attached to the window",
                onMainValue { rail.isAttachedToWindow })
            val findProviderRail = OrbitShellActivity::class.java.getDeclaredMethod(
                "findProviderRailView", View::class.java).apply { isAccessible = true }
            assertSame("the row attach callback can discover its nested provider rail", rail,
                onMainValue { findProviderRail.invoke(activity, holder.itemView) })
            assertFalse("the fixture rail starts without a pending layout",
                onMainValue { rail.isLayoutRequested })

            onMain {
                railItems.add(null)
                attach.invoke(outerAdapter, holder)
                railRefreshWasDeferred = changes.get() == 0
                        && synchronizedCounts[key] == 0 && !rail.isLayoutRequested
                        && pendingRailSyncs[rail] != null
                setField(state, "requestGeneration", 1)
            }
            await("the stale rail refresh is discarded after its generation changes") {
                onMainValue {
                    pendingRailSyncs[rail] == null
                            && changes.get() == 0 && synchronizedCounts[key] == 0
                }
            }

            onMain {
                setField(state, "requestGeneration", 1)
                attach.invoke(outerAdapter, holder)
                attach.invoke(outerAdapter, holder)
                currentRailRefreshApplied = changes.get() == 0 && synchronizedCounts[key] == 0
            }
            await("the current rail count is applied once after row attach") {
                currentRailRefreshApplied && onMainValue {
                    changes.get() == 1 && synchronizedCounts[key] == 1
                }
            }
            assertEquals("attaching a rail appends only its newly added item",
                listOf("inserted:0:1"), changeEvents.toList())
            staleRailRefreshWasIgnored = true

            onMain { viewport.scrollToPosition(0) }
            await("the current Home featured row remains attached for its refresh check") {
                val hero = findTagged(activity, "home_featured_host")
                hero != null && hero.isAttachedToWindow
                    && viewport.findViewHolderForAdapterPosition(0) != null
            }
            val hero = findTagged(activity, "home_featured_host") as? ViewGroup
                ?: throw AssertionError("the current Home hero remains mounted")
            val heroHolder = onMainValue {
                viewport.findViewHolderForAdapterPosition(0)
                    ?: throw AssertionError("the featured row holder remains attached")
            }
            val heroChildCount = hero.childCount
            val heroFirstChild = hero.getChildAt(0)
            onMain {
                setField(activity, "homeFeaturedNeedsRefresh", true)
                attach.invoke(outerAdapter, heroHolder)
                heroRefreshWasDeferred = readField(activity, "homeFeaturedNeedsRefresh") == true
                        && hero.childCount == heroChildCount
                        && hero.getChildAt(0) === heroFirstChild
                        && !hero.isLayoutRequested && pendingHeroRefreshes[hero] != null
                setField(activity, "homeFeaturedSelectionGeneration", previousHeroGeneration + 1)
            }
            await("the stale hero refresh is discarded after selection changes") {
                onMainValue {
                    pendingHeroRefreshes[hero] == null
                            && readField(activity, "homeFeaturedNeedsRefresh") == true
                            && hero.childCount == heroChildCount
                            && hero.getChildAt(0) === heroFirstChild
                }
            }
            staleHeroRefreshWasIgnored = onMainValue {
                readField(activity, "homeFeaturedNeedsRefresh") == true
                        && hero.childCount == heroChildCount
                        && hero.getChildAt(0) === heroFirstChild
            }

            onMain {
                setField(activity, "homeFeaturedSelectionGeneration", previousHeroGeneration)
                attach.invoke(outerAdapter, heroHolder)
                currentHeroRefreshApplied = readField(activity, "homeFeaturedNeedsRefresh") == true
            }
            await("the current hero refresh applies after row attach") {
                currentHeroRefreshApplied && onMainValue {
                    readField(activity, "homeFeaturedNeedsRefresh") == false
                }
            }
            currentHeroRefreshApplied = onMainValue {
                readField(activity, "homeFeaturedNeedsRefresh") == false
            }

            val failures = buildList {
                if (!railRefreshWasDeferred) add("rail count refresh ran during row attach")
                if (!staleRailRefreshWasIgnored) add("stale rail generation was applied")
                if (!currentRailRefreshApplied) add("current rail count was not applied once")
                if (!heroRefreshWasDeferred) add("hero refreshed during row attach")
                if (!staleHeroRefreshWasIgnored) add("stale hero generation was applied")
                if (!currentHeroRefreshApplied) add("current hero refresh was not applied")
            }
            val diagnostics = onMainValue {
                "railAttached=${rail.isAttachedToWindow}, railPending=${pendingRailSyncs[rail]}, " +
                    "railMapped=${railViews[key] === rail}, " +
                    "adapterMapped=${railAdapters[key] === railAdapter}, " +
                    "stateMapped=${railStates[key] === state}, " +
                    "railChanges=${changes.get()}, synchronized=${synchronizedCounts[key]}, " +
                    "heroAttached=${hero.isAttachedToWindow}, " +
                    "heroIsCurrent=${readField(activity, "homeFeaturedContentHost") === hero}, " +
                    "heroPending=${pendingHeroRefreshes[hero]}, " +
                    "heroNeedsRefresh=${readField(activity, "homeFeaturedNeedsRefresh")}, " +
                    "heroGeneration=${readField(activity, "homeFeaturedSelectionGeneration")}, " +
                    "selectedProfile=${readField(activity, "selectedProfileId")}"
            }
            assertTrue("Home row attach deferral failures: ${failures.joinToString()}; $diagnostics",
                failures.isEmpty())
        } finally {
            onMain {
                setField(activity, "homeFeaturedSelectionGeneration", previousHeroGeneration)
                setField(activity, "homeFeaturedNeedsRefresh", previousHeroNeedsRefresh)
                if (heroRefreshToken != null) setField(activity, "homeFeaturedContentHost", heroRefreshToken)
                synchronizedCounts.remove(key)
                railViews.remove(key)
                railAdapters.remove(key)
                railStates.remove(key)
                if (fixtureParent.parent is ViewGroup) {
                    (fixtureParent.parent as ViewGroup).removeView(fixtureParent)
                }
            }
        }
    }

    private fun installMetaCatalogFixture() {
        val profileId = fixtureProfileId ?: throw AssertionError("fixture profile missing")
        val pluginId = FIXTURE_PLUGIN_ID
        assertFalse(extensionManager.getInstalledPlugin(pluginId) != null)
        fixtureApi.firstHomePageHasNext = true
        fixtureApi.failFirstSecondHomePage = false
        val directory = File(target.cacheDir, FIXTURE_DIRECTORY_NAME)
        assertTrue(directory.mkdirs() || directory.isDirectory)
        fixtureMarker = File(directory, "registration.fixture-marker")
        assertTrue(fixtureMarker!!.createNewFile())
        fixtureExtensionWritten = true
        addFixtureExtensionGrant(profileId, pluginId)
        val plugin = object : BasePlugin() { }
        fixtureTransaction = hostServices.beginPluginLoad(pluginId, fixtureMarker!!.absolutePath, plugin)
        plugin.registerMainAPI(fixtureApi)
        fixtureTransaction!!.commit()
        seedLoadedPluginHandle(plugin, fixtureMarker!!, fixtureTransaction!!, pluginId)
        assertEquals(Cs3ProviderRegistry.MetadataReadiness.READY,
            registry.awaitProviderMetadata(profileId, pluginId, 0, 5_000L))
        val providerId = "$PROVIDER_ID_PREFIX$pluginId:provider-0"
        fixtureSelectionWritten = true
        selectionStore.setOrderedProviderIds(profileId, listOf(providerId))
        selectionStore.setSelectedProviderIds(profileId, listOf(providerId), listOf(providerId))
        onMain { invokeRender(shell!!) }
    }

    private fun focusMetaRail(title: String, expectedCount: Int): RecyclerView {
        await("fixture catalog row becomes available") {
            val viewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
                ?: return@await false
            val rows = readField(viewport.adapter ?: return@await false, "rows") as? List<*>
                ?: return@await false
            rows.any { it != null && readField(it, "title") == title }
        }
        scrollHomeShelfIntoView(shell!!, title)
        var result: RecyclerView? = null
        await("fixture rail becomes attached") {
            onMainValue {
                result = findHomeRailAttached(shell!!, title)
                result?.adapter?.itemCount == expectedCount
            }
        }
        val rail = result ?: throw AssertionError("fixture rail missing")
        onMain {
            rail.layoutDirection = View.LAYOUT_DIRECTION_LTR
            (rail.layoutManager as LinearLayoutManager).scrollToPosition(0)
        }
        await("first fixture card is laid out") {
            onMainValue { (rail.layoutManager as LinearLayoutManager).findViewByPosition(0)
                ?.let { it.isLaidOut && it.width > 0 } == true }
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        val firstCard = onMainValue {
            val first = (rail.layoutManager as LinearLayoutManager).findViewByPosition(0)
                ?: throw AssertionError("first card missing")
            findView(first) { it.isFocusable && it.isClickable }
                ?: throw AssertionError("focusable card missing")
        }
        awaitHomeRailFocusReady(shell!!, rail, firstCard, 0, "Meta fixture card is focusable")
        onMain { assertTrue(firstCard.requestFocus()) }
        return rail
    }

    private fun metaFocusedPosition(rail: RecyclerView): Int = onMainValue {
        val focused = shell!!.currentFocus ?: return@onMainValue RecyclerView.NO_POSITION
        val item = rail.findContainingItemView(focused) ?: return@onMainValue RecyclerView.NO_POSITION
        rail.getChildAdapterPosition(item)
    }

    @Test
    fun metaCatalogEdgeBenchmark() {
        fixtureApi.metaSecondPageDelayMs = 1800L
        installMetaCatalogFixture()
        val rail = focusMetaRail(LONG_SHELF_TITLE, HOME_ITEM_COUNT)
        assertEquals(0, metaFocusedPosition(rail))
        val start = SystemClock.elapsedRealtime()
        for (position in 1 until HOME_ITEM_COUNT) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            await("D-pad retains exact horizontal focus at $position") {
                metaFocusedPosition(rail) == position
            }
            SystemClock.sleep(110L)
        }
        val edge = SystemClock.elapsedRealtime()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("catalog continuation appends the next page") {
            rail.adapter?.itemCount == HOME_ITEM_COUNT + HOME_NEXT_PAGE_ITEM_COUNT
        }
        val ready = SystemClock.elapsedRealtime()
        if (metaFocusedPosition(rail) == HOME_ITEM_COUNT - 1) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        await("first appended card receives focus") { metaFocusedPosition(rail) == HOME_ITEM_COUNT }
        assertEquals("exactly one continuation", 2, fixtureApi.homeRequests.size)
        Log.i("MetaBenchmark", "mode=${BuildConfig.META_LOOKAHEAD} edgeWaitMs=${ready-edge} " +
                "browseMs=${ready-start} requestCount=${fixtureApi.homeRequests.size}")
    }

    @Test
    fun metaBufferedAppendDoesNotNotifyUnrelatedRail() {
        assumeTrue(BuildConfig.META_LOOKAHEAD == "buffered")
        fixtureApi.pauseSecondHomePage = true
        heroArtworkFixture = HeroArtworkFixtureServer()
        fixtureApi.railPosterUrls = (0 until HOME_ITEM_COUNT).map { index ->
            heroArtworkFixture!!.url("/rail-poster-$index.png")
        }
        installMetaCatalogFixture()
        val shortRail = focusMetaRail(SHELF_TITLE, 1)
        val longRail = onMainValue { findHomeRailAttached(shell!!, LONG_SHELF_TITLE) }
            ?: run {
                scrollHomeShelfIntoView(shell!!, LONG_SHELF_TITLE)
                await("neighboring rail is mounted") {
                    onMainValue { findHomeRailAttached(shell!!, LONG_SHELF_TITLE) != null }
                }
                onMainValue { findHomeRailAttached(shell!!, LONG_SHELF_TITLE) }!!
            }
        val longAdapter = longRail.adapter ?: error("neighbor adapter missing")
        val parent = findTagged(shell!!, "route_page_scroll") as RecyclerView
        val parentAdapter = parent.adapter ?: error("parent adapter missing")
        val unrelatedUpdates = AtomicInteger()
        val parentUpdates = AtomicInteger()
        fun observer(count: AtomicInteger) = object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { count.incrementAndGet() }
            override fun onItemRangeChanged(start: Int, size: Int) { count.incrementAndGet() }
            override fun onItemRangeInserted(start: Int, size: Int) { count.incrementAndGet() }
            override fun onItemRangeRemoved(start: Int, size: Int) { count.incrementAndGet() }
            override fun onItemRangeMoved(from: Int, to: Int, size: Int) { count.incrementAndGet() }
        }
        val neighborObserver = observer(unrelatedUpdates)
        val parentObserver = observer(parentUpdates)
        onMain {
            longAdapter.registerAdapterDataObserver(neighborObserver)
            parentAdapter.registerAdapterDataObserver(parentObserver)
        }
        try {
            val shortState = (readField(shell!!, "homeRailStates") as Map<*, *>).values
                .filterNotNull().first { readField(it, "title") == SHELF_TITLE }
            val request = shell!!.javaClass.getDeclaredMethod("requestNextHomeRailPage",
                shortState.javaClass).apply { isAccessible = true }
            onMain { request.invoke(shell!!, shortState) }
            await("one continuation starts") { fixtureApi.homeRequests.size == 2 }
            var poster: ImageView? = null
            await("unrelated visible poster is loaded") {
                onMainValue {
                    val holder = longRail.findViewHolderForAdapterPosition(0)
                    poster = holder?.itemView?.let { findView(it) { view -> view is ImageView } } as? ImageView
                    val visible = Rect()
                    poster?.let { it.drawable is BitmapDrawable && it.getGlobalVisibleRect(visible)
                            && visible.width() >= 20 && visible.height() >= 20 } == true
                }
            }
            val roi = onMainValue {
                Rect().also { assertTrue(poster!!.getGlobalVisibleRect(it)); it.inset(4, 4) }
            }
            fun pixels(): IntArray {
                val screenshot = instrumentation.uiAutomation.takeScreenshot()
                    ?: throw AssertionError("compositor screenshot unavailable")
                val result = IntArray(roi.width() * roi.height())
                try { screenshot.getPixels(result, 0, roi.width(), roi.left, roi.top,
                    roi.width(), roi.height()) } finally { screenshot.recycle() }
                return result
            }
            val reference = pixels()
            assertTrue("unrelated poster crop is not uniform black", reference.any { it != Color.BLACK })
            fixtureApi.releaseSecondHomePage()
            var captured = 0
            val captureUntil = SystemClock.elapsedRealtime() + 1000L
            do {
                assertTrue("visible unrelated poster pixels remain unchanged during append",
                    reference.contentEquals(pixels()))
                captured++
            } while (SystemClock.elapsedRealtime() < captureUntil || captured < 5)
            Log.i("MetaPixelIsolation", "samples=$captured pixels=${reference.size} changed=0")
            await("only requested rail receives an appended card") {
                shortRail.adapter?.itemCount == 2
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(300L)
            onMain {
                assertSame("unrelated rail keeps its adapter", longAdapter, longRail.adapter)
                assertEquals("unrelated adapter receives no notifications", 0, unrelatedUpdates.get())
                assertEquals("parent adapter receives no notifications", 0, parentUpdates.get())
                assertEquals(HOME_ITEM_COUNT, longAdapter.itemCount)
            }
        } finally {
            fixtureApi.releaseSecondHomePage()
            onMain {
                longAdapter.unregisterAdapterDataObserver(neighborObserver)
                parentAdapter.unregisterAdapterDataObserver(parentObserver)
            }
        }
    }

    @Test
    fun metaContinueArtworkChangeOnlyNotifiesContinueRow() {
        assumeTrue(BuildConfig.META_LOOKAHEAD == "buffered")
        val profileId = fixtureProfileId ?: error("fixture profile missing")
        val title = LocalLibraryStore.SavedTitle("meta-cw-isolation", "fixture", "Resume fixture",
            "Series", "", "", "", "")
        LocalLibraryStore(target).use { store ->
            try {
                assertTrue(store.recordPlaybackProgress(profileId, title, 23000L, 120000L,
                    "e1", "First", 1, 1, ""))
                installMetaCatalogFixture()
                val rail = focusMetaRail(LONG_SHELF_TITLE, HOME_ITEM_COUNT)
                val parent = findTagged(shell!!, "route_page_scroll") as RecyclerView
                val adapter = parent.adapter ?: error("parent adapter missing")
                val catalogAdapter = rail.adapter ?: error("catalog adapter missing")
                val rowIndex = onMainValue {
                    val rows = readField(adapter, "rows") as List<*>
                    rows.indexOfFirst { it != null && readField(it, "key") == "home:continue" }
                }
                assertTrue(rowIndex >= 0)
                val changed = java.util.concurrent.CopyOnWriteArrayList<Int>()
                val structural = AtomicInteger()
                val unrelated = AtomicInteger()
                val parentObserver = object : RecyclerView.AdapterDataObserver() {
                    override fun onItemRangeChanged(start: Int, size: Int) {
                        for (i in start until start + size) changed.add(i)
                    }
                    override fun onChanged() { structural.incrementAndGet() }
                    override fun onItemRangeInserted(start: Int, size: Int) { structural.incrementAndGet() }
                    override fun onItemRangeRemoved(start: Int, size: Int) { structural.incrementAndGet() }
                    override fun onItemRangeMoved(from: Int, to: Int, size: Int) { structural.incrementAndGet() }
                }
                val railObserver = object : RecyclerView.AdapterDataObserver() {
                    override fun onChanged() { unrelated.incrementAndGet() }
                    override fun onItemRangeChanged(start: Int, size: Int) { unrelated.incrementAndGet() }
                    override fun onItemRangeInserted(start: Int, size: Int) { unrelated.incrementAndGet() }
                    override fun onItemRangeRemoved(start: Int, size: Int) { unrelated.incrementAndGet() }
                    override fun onItemRangeMoved(from: Int, to: Int, size: Int) { unrelated.incrementAndGet() }
                }
                onMain {
                    adapter.registerAdapterDataObserver(parentObserver)
                    catalogAdapter.registerAdapterDataObserver(railObserver)
                }
                try {
                    val snapshot = store.getPlaybackProgress(profileId, title.stableId)
                        ?: error("playback snapshot missing")
                    val reference = "orbit-library-artwork:" + "a".repeat(64) + ":" + "b".repeat(64)
                    assertTrue(store.compareAndSetResumeArtworkRef(profileId, title.stableId,
                        snapshot.sourceId, snapshot.updatedAt, snapshot.resumeEpisodeId,
                        snapshot.resumeEpisodeTitle, snapshot.resumeSeason, snapshot.resumeEpisodeNumber,
                        snapshot.resumeArtworkRef, reference))
                    await("artwork listener invalidates Continue Watching") { changed.contains(rowIndex) }
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(300)
                    assertEquals(listOf(rowIndex), changed.toList())
                    assertEquals(0, structural.get())
                    assertEquals(0, unrelated.get())
                    onMain { assertSame(catalogAdapter, rail.adapter) }
                } finally {
                    onMain {
                        adapter.unregisterAdapterDataObserver(parentObserver)
                        catalogAdapter.unregisterAdapterDataObserver(railObserver)
                    }
                }
            } finally { store.clearContinueWatching(profileId) }
        }
    }

    @Test
    fun metaVerticalBoundaryBenchmark() {
        assumeTrue(BuildConfig.META_LOOKAHEAD in setOf("predictive", "buffered"))
        fixtureApi.metaExtraDescriptors = 6
        fixtureApi.metaVerticalDelayMs = 1800L
        installMetaCatalogFixture()
        focusMetaRail(SHELF_TITLE, 1)
        // Same dwell time and first-shelf boundary for both modes.
        SystemClock.sleep(2300L)
        fun hasShelf(): Boolean = onMainValue {
            val viewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
                ?: return@onMainValue false
            val rows = readField(viewport.adapter ?: return@onMainValue false, "rows") as? List<*>
                ?: return@onMainValue false
            rows.any { it != null && readField(it, "title") == "Buffer shelf 0" }
        }
        val start = SystemClock.elapsedRealtime()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        if (!hasShelf()) {
            // Use the original explicit continuation action only if the shelf has not
            // arrived and no provider request is already in flight.
            if (BuildConfig.META_LOOKAHEAD != "buffered"
                    && !fixtureApi.homeRequests.contains("1:Buffer catalog 0")) {
                onMain {
                    val viewport = findTagged(shell!!, "route_page_scroll") as RecyclerView
                    val rows = readField(viewport.adapter!!, "rows") as List<*>
                    val index = rows.indexOfFirst {
                        it != null && (readField(it, "key") as? String)?.endsWith(":continuation") == true
                    }
                    assertTrue("continuation row exists", index >= 0)
                    (viewport.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
                }
                var button: View? = null
                await("manual continuation control is available") {
                    onMainValue {
                        button = findView(shell!!.window.decorView) {
                            it is Button && it.text.toString() == "Load more catalogs"
                        }
                        button != null || hasShelf()
                    }
                }
                onMain { button?.performClick() }
            }
            await("next usable catalog arrives at boundary") { hasShelf() }
        }
        Log.i("MetaVerticalBenchmark", "mode=${BuildConfig.META_LOOKAHEAD} boundaryMs=${SystemClock.elapsedRealtime()-start} requests=${fixtureApi.homeRequests.size}")
        assertTrue(hasShelf())
    }

    @Test
    fun metaBufferedVerticalFillsWithoutManualLoadMore() {
        assumeTrue(BuildConfig.META_LOOKAHEAD == "buffered")
        fixtureApi.metaExtraDescriptors = 6
        installMetaCatalogFixture()
        await("idle fill retrieves an upcoming catalog descriptor") {
            fixtureApi.homeRequests.any { it == "1:Buffer catalog 0" }
        }
        await("the upcoming shelf becomes part of Home") {
            val viewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
                ?: return@await false
            val rows = readField(viewport.adapter ?: return@await false, "rows") as? List<*>
                ?: return@await false
            rows.any { it != null && readField(it, "title") == "Buffer shelf 0" }
        }
        SystemClock.sleep(750L)
        assertTrue("idle fill stops before loading the entire provider",
            fixtureApi.homeRequests.size < 7)
        assertEquals("each requested descriptor is unique",
            fixtureApi.homeRequests.size, fixtureApi.homeRequests.distinct().size)
    }

    @Test
    fun metaVerticalDownContinuesWhenSpeculationIsDisabled() {
        assumeTrue(BuildConfig.META_LOOKAHEAD == "buffered")
        fixtureApi.metaExtraDescriptors = 2
        fixtureApi.metaVerticalDelayMs = 1800L
        val budget = OrbitShellActivity::class.java.getDeclaredField("artworkBudgetPercent")
            .apply { isAccessible = true }
        val original = budget.getInt(null)
        try {
            onMain { budget.setInt(null, 50) }
            installMetaCatalogFixture()
            val rail = focusMetaRail(SHELF_TITLE, 1)
            SystemClock.sleep(500)
            assertFalse("no speculative catalog while the budget is restricted",
                fixtureApi.homeRequests.contains("1:Buffer catalog 0"))
            val oldFocus = onMainValue { shell!!.currentFocus }
            repeat(3) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN) }
            await("Down requests the next provider catalog without Select") {
                fixtureApi.homeRequests.contains("1:Buffer catalog 0")
            }
            onMain {
                assertSame("focus remains on the original card while loading", oldFocus, shell!!.currentFocus)
            }
            await("new shelf appended") {
                onMainValue {
                    val viewport = findTagged(shell!!, "route_page_scroll") as RecyclerView
                    val rows = readField(viewport.adapter!!, "rows") as List<*>
                    rows.any { it != null && readField(it, "title") == "Buffer shelf 0" }
                }
            }
            assertEquals(1, fixtureApi.homeRequests.count { it == "1:Buffer catalog 0" })
            assertEquals(0, metaFocusedPosition(rail))
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Down enters the newly appended rail") {
                onMainValue { findHomeRailAttached(shell!!, "Buffer shelf 0")?.hasFocus() == true }
            }
            onMain {
                assertNull("no manual Load more catalogs action in buffered TV mode",
                    findView(shell!!.window.decorView) { it is Button && it.text.toString() == "Load more catalogs" })
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            await("next boundary also loads without Select") {
                fixtureApi.homeRequests.contains("1:Buffer catalog 1")
            }
            await("final catalog appended") {
                onMainValue {
                    val viewport = findTagged(shell!!, "route_page_scroll") as RecyclerView
                    val rows = readField(viewport.adapter!!, "rows") as List<*>
                    rows.any { it != null && readField(it, "title") == "Buffer shelf 1" }
                }
            }
            assertEquals(1, fixtureApi.homeRequests.count { it == "1:Buffer catalog 1" })
        } finally {
            onMain { budget.setInt(null, original) }
        }
    }

    @Test
    fun metaDuplicateOnlyPageWithAdvancingCursorKeepsBrowsing() {
        assumeTrue(BuildConfig.META_LOOKAHEAD != "baseline")
        fixtureApi.metaDuplicateSecondPage = true
        installMetaCatalogFixture()
        val rail = focusMetaRail(SHELF_TITLE, 1)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("duplicate-only page two advances to page three") {
            rail.adapter?.itemCount == 2
        }
        assertEquals(listOf("1:$MAIN_PAGE_NAME", "2:$MAIN_PAGE_NAME", "3:$MAIN_PAGE_NAME"),
            fixtureApi.homeRequests.toList())
        assertEquals(0, metaFocusedPosition(rail))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("new card receives focus") { metaFocusedPosition(rail) == 1 }
    }

    @Test
    fun nonScrollableHomeRailLoadsNextPageOnDpadRightAndKeepsFocus() {
        Log.i("OrbitNonScrollableRail", "stage=start")
        val profileId = fixtureProfileId
            ?: throw AssertionError("the disposable profile was not prepared")
        val pluginId = FIXTURE_PLUGIN_ID
        assertFalse("the fixture plugin ID must not already be installed",
            extensionManager.getInstalledPlugin(pluginId) != null)
        assertFalse("the fixture plugin must not already own a runtime handle", runtime.isLoaded(pluginId))
        assertFalse("APIHolder must not already contain this fixture provider",
            APIHolder.INSTANCE.allProviders.any { it === fixtureApi })
        fixtureApi.firstHomePageHasNext = true
        fixtureApi.failFirstSecondHomePage = false

        val markerDirectory = File(target.cacheDir, FIXTURE_DIRECTORY_NAME)
        assertTrue("the provider runtime marker directory is app-private",
            markerDirectory.mkdirs() || markerDirectory.isDirectory)
        fixtureMarker = File(markerDirectory, "registration.fixture-marker")
        assertTrue("the provider runtime marker is created", fixtureMarker!!.createNewFile())
        fixtureExtensionWritten = true
        addFixtureExtensionGrant(profileId, pluginId)

        val plugin = object : BasePlugin() { }
        fixtureTransaction = hostServices.beginPluginLoad(pluginId, fixtureMarker!!.absolutePath, plugin)
        plugin.registerMainAPI(fixtureApi)
        fixtureTransaction!!.commit()
        seedLoadedPluginHandle(plugin, fixtureMarker!!, fixtureTransaction!!, pluginId)
        assertEquals("the real registry publishes Home metadata for the fake provider",
            Cs3ProviderRegistry.MetadataReadiness.READY,
            registry.awaitProviderMetadata(profileId, pluginId, 0, 5_000L))

        val providerId = "$PROVIDER_ID_PREFIX$pluginId:provider-0"
        fixtureSelectionWritten = true
        selectionStore.setOrderedProviderIds(profileId, listOf(providerId))
        selectionStore.setSelectedProviderIds(profileId, listOf(providerId), listOf(providerId))
        onMain { invokeRender(shell!!) }
        Log.i("OrbitNonScrollableRail", "stage=render-requested")

        await("the fixture provider must start its initial Home request") {
            fixtureApi.homeRequests.size == 1
        }
        Log.i("OrbitNonScrollableRail", "stage=home-request-started")
        await("the one-item Home shelf must enter the semantic row model") {
            val viewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
                ?: return@await false
            val adapter = viewport.adapter ?: return@await false
            val rows = readField(adapter, "rows") as? List<*> ?: return@await false
            rows.any { row -> row != null && readField(row, "title") == SHELF_TITLE }
        }
        scrollHomeShelfIntoView(shell!!, SHELF_TITLE)
        var mountedRail: RecyclerView? = null
        await("the one-item Home shelf and its rail must be attached together") {
            onMainValue {
                val candidate = findHomeRailAttached(shell!!, SHELF_TITLE)
                if (candidate?.adapter?.itemCount == 1) {
                    mountedRail = candidate
                    true
                } else {
                    false
                }
            }
        }
        Log.i("OrbitNonScrollableRail", "stage=shelf-mounted")
        val rail = mountedRail
            ?: throw AssertionError("the one-item provider Home rail must be mounted")
        onMain {
            rail.layoutDirection = View.LAYOUT_DIRECTION_LTR
            rail.requestLayout()
        }
        await("the one-card rail finishes its LTR layout") {
            onMainValue {
                val layout = rail.layoutManager as? LinearLayoutManager
                    ?: return@onMainValue false
                rail.layoutDirection == View.LAYOUT_DIRECTION_LTR
                    && rail.isAttachedToWindow
                    && layout.findViewByPosition(0)?.let { it.isLaidOut && it.width > 0 } == true
            }
        }
        SystemClock.sleep(750L)
        assertFalse("one card cannot scroll left", rail.canScrollHorizontally(-1))
        assertFalse("one card cannot scroll right", rail.canScrollHorizontally(1))
        assertEquals("attaching a non-scrollable shelf does not fetch its next page",
            listOf("1:$MAIN_PAGE_NAME"), fixtureApi.homeRequests.toList())

        fixtureApi.pauseSecondHomePage = true
        val firstCard = onMainValue {
            val layout = rail.layoutManager as? LinearLayoutManager
                ?: throw AssertionError("the Home rail must use a horizontal layout manager")
            val firstItem = layout.findViewByPosition(0)
                ?: throw AssertionError("the first Home card must be attached")
            findView(firstItem) { it.isFocusable && it.isClickable }
                ?: throw AssertionError("the first Home card must be focusable")
        }
        awaitHomeRailFocusReady(shell!!, rail, firstCard, 0,
            "the first Home card is attached, laid out, and eligible for remote focus")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        await("TV remote input leaves touch mode before assigning poster focus") {
            onMainValue { !shell!!.window.decorView.isInTouchMode }
        }
        Log.i("OrbitNonScrollableRail", "stage=focus-ready")
        val firstCardFocusState = homeRailFocusDiagnostics(shell!!, rail, firstCard)
        onMain {
            assertTrue("the attached first Home card can receive remote focus; $firstCardFocusState",
                firstCard.requestFocus())
        }
        val homeNavigationTarget = findTagged(shell!!, "nav_HOME")
            ?: throw AssertionError("the Home navigation target must be mounted")
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        assertSame("DPAD_LEFT at the LTR rail start returns to Home navigation",
            homeNavigationTarget, onMainValue { shell!!.currentFocus })
        Log.i("OrbitNonScrollableRail", "stage=left-edge-focus")
        awaitHomeRailFocusReady(shell!!, rail, firstCard, 0,
            "the first Home card remains focus eligible after focus returns from navigation")
        val regainedFocusState = homeRailFocusDiagnostics(shell!!, rail, firstCard)
        onMain {
            assertTrue("the first Home card can regain remote focus; $regainedFocusState",
                firstCard.requestFocus())
        }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        Log.i("OrbitNonScrollableRail", "stage=right-edge-key")
        await("DPAD_RIGHT at a non-scrollable shelf end requests the next provider page") {
            fixtureApi.homeRequests.size == 2
        }
        Log.i("OrbitNonScrollableRail", "stage=page-two-requested")
        assertSame("focus stays on the one visible card while the page loads",
            firstCard, onMainValue { shell!!.currentFocus })
        assertEquals("the focused edge requests exactly page two",
            listOf("1:$MAIN_PAGE_NAME", "2:$MAIN_PAGE_NAME"), fixtureApi.homeRequests.toList())

        fixtureApi.releaseSecondHomePage()
        await("the next page appends a new card to the same non-scrollable rail") {
            rail.adapter?.itemCount == 2
        }
        Log.i("OrbitNonScrollableRail", "stage=page-two-appended")
        val appendedCard = onMainValue {
            val layout = rail.layoutManager as LinearLayoutManager
            val appendedItem = layout.findViewByPosition(1)
                ?: throw AssertionError("the appended Home card must be attached")
            findView(appendedItem) { it.isFocusable && it.isClickable }
                ?: throw AssertionError("the appended Home card must be focusable")
        }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        assertSame("the newly appended card is the next rightward focus target",
            appendedCard, onMainValue { shell!!.currentFocus })
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        assertSame("DPAD_RIGHT at an exhausted rail stays on its final card",
            appendedCard, onMainValue { shell!!.currentFocus })

        val homeViewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("TV Home uses its vertical RecyclerView for catalog continuation")
        Log.i("OrbitNonScrollableRail", "stage=horizontal-focus-contract-passed")
        val catalogStates = (readField(shell!!, "homeCatalogContinuationStates") as? Map<*, *>)
            ?: throw AssertionError("Home exposes provider-level continuation state")
        val catalogState = catalogStates.values.singleOrNull()
            ?: throw AssertionError("the fixture provider has one catalog continuation state")
        val providerCursor = readField(catalogState, "nextCursor") as? String
        assertEquals("CS3 HomePageResponse.hasNext supplies shelf paging, not a catalog cursor",
            "", providerCursor)
        assertTrue("the CS3 fixture has no provider catalog continuation",
            readField(catalogState, "exhausted") as Boolean)

        val requestCountBeforeVerticalGesture = fixtureApi.homeRequests.size
        val gestureIdBeforeVerticalSwipe = onMainValue {
            readField(shell!!, "homeScrollGestureId") as Long
        }
        onMain {
            val adapter = homeViewport.adapter
                ?: throw AssertionError("TV Home keeps its semantic row adapter mounted")
            homeViewport.scrollToPosition(adapter.itemCount - 1)
        }
        await("the final semantic Home row attaches after programmatic positioning") {
            onMainValue {
                val adapter = homeViewport.adapter ?: return@onMainValue false
                val layout = homeViewport.layoutManager as? LinearLayoutManager
                    ?: return@onMainValue false
                adapter.itemCount > 0
                    && layout.findViewByPosition(adapter.itemCount - 1)?.isLaidOut == true
            }
        }
        SystemClock.sleep(100L)
        assertEquals("programmatic positioning at Home's end does not fetch a continuation",
            requestCountBeforeVerticalGesture, fixtureApi.homeRequests.size)
        dispatchVerticalSwipe(homeViewport)
        assertTrue("the vertical finger swipe reaches the Home gesture gate",
            onMainValue {
                (readField(shell!!, "homeScrollGestureId") as Long) > gestureIdBeforeVerticalSwipe
                    && readField(shell!!, "homeScrollMovePending") as Boolean
                    && !(readField(shell!!, "homeScrollTouchActive") as Boolean)
            })
        SystemClock.sleep(750L)
        val gestureDiagnostics = onMainValue {
            "gestureId=${readField(shell!!, "homeScrollGestureId")}, " +
                "activeGesture=${readField(shell!!, "homeScrollActiveGestureId")}, " +
                "scrolledDown=${readField(shell!!, "homeScrollGestureScrolledDown")}, " +
                "providerCursor=$providerCursor, exhausted=${readField(catalogState, "exhausted")}, " +
                "requests=${fixtureApi.homeRequests.toList()}"
        }
        assertEquals("the captured swipe cannot request catalog page two without a provider cursor; "
                + gestureDiagnostics,
            requestCountBeforeVerticalGesture, fixtureApi.homeRequests.size)
    }

    @Test
    fun rapidHorizontalRecycleReusesCachedProviderArtwork() {
        Log.i("OrbitRapidHomeRail", "stage=start")
        val profileId = fixtureProfileId
            ?: throw AssertionError("the disposable profile was not prepared")
        val pluginId = FIXTURE_PLUGIN_ID
        assertFalse("the fixture plugin ID must not already be installed",
            extensionManager.getInstalledPlugin(pluginId) != null)
        assertFalse("the fixture plugin must not already own a runtime handle", runtime.isLoaded(pluginId))
        assertFalse("APIHolder must not already contain this fixture provider",
            APIHolder.INSTANCE.allProviders.any { it === fixtureApi })

        heroArtworkFixture = HeroArtworkFixtureServer()
        fixtureApi.heroBackgroundUrl = heroArtworkFixture!!.url("/hero-background.png")
        fixtureApi.heroLogoUrl = heroArtworkFixture!!.url("/hero-logo.png")
        fixtureApi.railPosterUrls = (0 until HOME_ITEM_COUNT).map { index ->
            heroArtworkFixture!!.url("/rail-poster-$index.png")
        }
        fixtureApi.firstHomePageHasNext = false
        fixtureApi.pauseFirstHomePage = false
        // Leave enough trailing content to put the long shelf at offset zero.
        // These rows have no artwork and do not participate in the poster budget.
        fixtureApi.additionalHomeShelfCount = 2

        val markerDirectory = File(target.cacheDir, FIXTURE_DIRECTORY_NAME)
        assertTrue("the provider runtime marker directory is app-private",
            markerDirectory.mkdirs() || markerDirectory.isDirectory)
        fixtureMarker = File(markerDirectory, "registration.fixture-marker")
        assertTrue("the provider runtime marker is created", fixtureMarker!!.createNewFile())
        fixtureExtensionWritten = true
        addFixtureExtensionGrant(profileId, pluginId)

        val plugin = object : BasePlugin() { }
        fixtureTransaction = hostServices.beginPluginLoad(pluginId, fixtureMarker!!.absolutePath, plugin)
        plugin.registerMainAPI(fixtureApi)
        fixtureTransaction!!.commit()
        seedLoadedPluginHandle(plugin, fixtureMarker!!, fixtureTransaction!!, pluginId)
        assertEquals("the real registry publishes Home metadata for the fake provider",
            Cs3ProviderRegistry.MetadataReadiness.READY,
            registry.awaitProviderMetadata(profileId, pluginId, 0, 5_000L))

        val providerId = "$PROVIDER_ID_PREFIX$pluginId:provider-0"
        fixtureSelectionWritten = true
        selectionStore.setOrderedProviderIds(profileId, listOf(providerId))
        selectionStore.setSelectedProviderIds(profileId, listOf(providerId), listOf(providerId))
        onMain { invokeRender(shell!!) }
        Log.i("OrbitRapidHomeRail", "stage=render-requested")
        await("the fixture provider starts its Home request") {
            fixtureApi.homeRequests.size == 1
        }
        Log.i("OrbitRapidHomeRail", "stage=home-request-started")
        val homeViewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("TV Home exposes its vertical RecyclerView")
        val homeRowsAdapter = homeViewport.adapter
            ?: throw AssertionError("TV Home exposes its row adapter")
        await("the long provider shelf row enters the Home model; " +
                "requests=${fixtureApi.homeRequests.toList()}") {
            onMainValue {
                val rows = readField(homeRowsAdapter, "rows") as? List<*>
                    ?: return@onMainValue false
                rows.any { row -> row != null && readField(row, "title") == LONG_SHELF_TITLE }
            }
        }
        // Keep the row snapshot and the explicit navigation request on the UI
        // thread. An unchanged publication must not enqueue an old viewport
        // anchor that overrides the explicit scroll in this same main-loop turn.
        val targetRowPosition = onMainValue {
            val homeRows = ArrayList(readField(homeRowsAdapter, "rows") as List<*>)
            val position = homeRows.indexOfFirst { row ->
                row != null && readField(row, "title") == LONG_SHELF_TITLE
            }
            assertTrue("the long provider shelf has a vertical row position", position >= 0)
            val submitRows = homeRowsAdapter.javaClass
                .getDeclaredMethod("submitRows", ArrayList::class.java)
                .apply { isAccessible = true }
            assertTrue("the Home viewport is still attached", homeViewport.isAttachedToWindow)
            submitRows.invoke(homeRowsAdapter, homeRows)
            (homeViewport.layoutManager as LinearLayoutManager)
                .scrollToPositionWithOffset(position, 0)
            position
        }
        val controller = onMainValue { checkNotNull(readField(shell!!, "tvDirectionalFocus")) }
        fun RecyclerView.isSettledForBurst() = isAttachedToWindow && hasWindowFocus()
            && scrollState == RecyclerView.SCROLL_STATE_IDLE && !isComputingLayout
            && !isLayoutRequested && !hasPendingAdapterUpdates()
        fun RecyclerView.layoutState() = "scroll=$scrollState, computing=$isComputingLayout, " +
            "layoutRequested=$isLayoutRequested, updates=${hasPendingAdapterUpdates()}"
        fun shelfOffset(row: View): Int {
            val bounds = Rect()
            homeViewport.getDecoratedBoundsWithMargins(row, bounds)
            return bounds.top - homeViewport.paddingTop
        }
        fun homeDiagnostics() = onUiValue {
            val layout = homeViewport.layoutManager as LinearLayoutManager
            val row = layout.findViewByPosition(targetRowPosition)
            val focusedRow = shell!!.currentFocus?.let(homeViewport::findContainingItemView)
            "targetRow=$targetRowPosition, offset=${row?.let(::shelfOffset)}, " +
                "firstVisible=${layout.findFirstVisibleItemPosition()}, " +
                "focusedRow=${focusedRow?.let(homeViewport::getChildAdapterPosition)}, " +
                "focus=${shell!!.currentFocus?.tag}, touchMode=${homeViewport.isInTouchMode}, " +
                "pendingViewport=${readField(controller, "pendingViewport")}, " +
                "home(${homeViewport.layoutState()})"
        }
        fun awaitHomeSetup(message: String, ready: () -> Boolean) {
            try {
                awaitNextAnimationFrame(homeViewport)
                await(message) { onMainValue(ready) }
            } catch (failure: AssertionError) {
                throw AssertionError("$message: ${homeDiagnostics()}", failure)
            }
        }
        fun awaitShelfAlignment(stage: String) {
            awaitHomeSetup("the long provider shelf aligns at the top $stage") {
                val layout = homeViewport.layoutManager as LinearLayoutManager
                val row = homeViewport.findViewHolderForAdapterPosition(targetRowPosition)
                    ?.itemView ?: return@awaitHomeSetup false
                homeViewport.isSettledForBurst() && layout.findFirstVisibleItemPosition() == targetRowPosition
                    && kotlin.math.abs(shelfOffset(row)) <= 1
                    && findView(row) { it is TextView && it.text?.toString() == LONG_SHELF_TITLE } != null
            }
        }
        awaitShelfAlignment("after an unchanged publication")
        Log.i("OrbitRapidHomeRail", "stage=long-shelf-attached row=$targetRowPosition")

        // Down may move focus to Featured and detach the shelf. Wait for the
        // vertical search to finish, then reacquire the rail only after realigning it.
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        awaitHomeSetup("remote input leaves touch mode and finishes vertical Home navigation") {
            !homeViewport.isInTouchMode && homeViewport.isSettledForBurst()
                && readField(controller, "pendingViewport") == null
        }
        onMain {
            (homeViewport.layoutManager as LinearLayoutManager)
                .scrollToPositionWithOffset(targetRowPosition, 0)
        }
        awaitShelfAlignment("after leaving touch mode")
        val rail = findHomeRail(shell!!, LONG_SHELF_TITLE)
            ?: throw AssertionError("the long provider rail must be mounted")
        onMain {
            rail.layoutDirection = View.LAYOUT_DIRECTION_LTR
            rail.requestLayout()
        }
        await("the rapid recycle fixture uses a stable LTR rail") {
            onMainValue {
                rail.layoutDirection == View.LAYOUT_DIRECTION_LTR
                    && !rail.isLayoutRequested
                    && (rail.layoutManager as? LinearLayoutManager)
                        ?.findFirstVisibleItemPosition() != RecyclerView.NO_POSITION
            }
        }
        val targetIndex = 8
        val targetPath = "/rail-poster-$targetIndex.png"
        val expectedCenterColor = Color.rgb(48, 192, 176)
        onMain {
            val layout = rail.layoutManager as? LinearLayoutManager
                ?: throw AssertionError("the provider shelf uses a horizontal layout manager")
            layout.scrollToPosition(targetIndex)
        }
        await("the target poster card attaches before its artwork is inspected") {
            onMainValue {
                rail.findViewHolderForAdapterPosition(targetIndex)?.itemView?.isShown == true
            }
        }
        Log.i("OrbitRapidHomeRail", "stage=target-attached")
        val targetItemView = onMainValue {
            rail.findViewHolderForAdapterPosition(targetIndex)?.itemView
                ?: throw AssertionError("poster card $targetIndex must be attached")
        }
        val targetCard = onMainValue {
            findView(targetItemView) { it.isFocusable && it.isClickable }
                ?: throw AssertionError("poster card $targetIndex must expose its focusable tile")
        }
        val originalPoster = onMainValue {
            findView(targetCard) { it is ImageView } as? ImageView
                ?: throw AssertionError("poster card $targetIndex must contain its ImageView")
        }
        await("poster $targetIndex loads its local fixture artwork") {
            fixtureArtworkColor(originalPoster) == expectedCenterColor
                && fixtureArtworkFixtureRequestCount(targetPath) >= 1
        }
        Log.i("OrbitRapidHomeRail", "stage=poster-loaded")
        val originalArtworkKey = onMainValue { originalPoster.tag as? String }
            ?: throw AssertionError("loaded poster $targetIndex retains its artwork cache key")
        val originalArtworkBitmap = onMainValue {
            (originalPoster.drawable as? BitmapDrawable)?.bitmap
        } ?: throw AssertionError("loaded poster $targetIndex exposes its decoded bitmap")
        assertEquals("the unique target poster needs one fixture HTTP fetch before recycling",
            1, fixtureArtworkFixtureRequestCount(targetPath))

        fun burstDiagnostics() = onUiValue {
            val focusedItem = shell!!.currentFocus?.let(rail::findContainingItemView)
            val position = focusedItem?.let(rail::getChildAdapterPosition) ?: RecyclerView.NO_POSITION
            homeRailFocusDiagnostics(shell!!, rail, targetCard) +
                ", focusedPosition=$position, ${homeDiagnostics()}, rail(${rail.layoutState()})"
        }
        awaitHomeRailFocusReady(shell!!, rail, targetCard, targetIndex,
            "the target card is ready for D-pad focus")
        // Leave touch mode without moving to another rail.
        instrumentation.setInTouchMode(false)
        onMain {
            assertTrue("the loaded target card receives remote focus; " +
                    homeRailFocusDiagnostics(shell!!, rail, targetCard),
                targetCard.requestFocus())
        }
        fun targetFocusIsStable() = onMainValue {
            val item = rail.findContainingItemView(targetCard) ?: return@onMainValue false
            shell!!.currentFocus === targetCard && !rail.isInTouchMode
                && rail.getChildAdapterPosition(item) == targetIndex
                && homeViewport.isSettledForBurst() && rail.isSettledForBurst()
        }
        try {
            await("the target card owns focus at position $targetIndex before the burst") {
                targetFocusIsStable()
            }
            awaitNextAnimationFrame(homeViewport)
        } catch (failure: AssertionError) {
            throw AssertionError("target focus did not settle: ${burstDiagnostics()}", failure)
        }
        val focusDiagnostics = burstDiagnostics()
        assertTrue("focus stays on the target across layout frames; $focusDiagnostics",
            targetFocusIsStable())
        Log.i("OrbitRapidHomeRail", "stage=target-focused $focusDiagnostics")

        fun focusedRailPosition(): Int = onMainValue {
            val focused = shell!!.currentFocus ?: return@onMainValue RecyclerView.NO_POSITION
            val item = rail.findContainingItemView(focused)
                ?: return@onMainValue RecyclerView.NO_POSITION
            rail.getChildAdapterPosition(item)
        }

        val recyclePastIndex = targetIndex + 20
        val rightKeyCount = recyclePastIndex - targetIndex
        val rightBurstMetrics = sendMeasuredDpadBurst(shell!!, rail,
            KeyEvent.KEYCODE_DPAD_RIGHT, rightKeyCount)
        val rightBurstElapsedMs = rightBurstMetrics.first
        val reachedPosition = focusedRailPosition()
        Log.i("OrbitRapidHomeRail", "stage=right-burst position=$reachedPosition " +
                "keys=$rightKeyCount elapsed=${rightBurstElapsedMs}ms")
        assertTrue("fast DPAD_RIGHT traverses enough unique posters to recycle the target; " +
                "position=$reachedPosition, keyEvents=$rightKeyCount, elapsed=${rightBurstElapsedMs}ms, " +
                "start=$focusDiagnostics, end=" + burstDiagnostics(),
            reachedPosition >= recyclePastIndex)
        assertTrue("fast DPAD_RIGHT stays responsive while recycling; elapsed=${rightBurstElapsedMs}ms",
            rightBurstElapsedMs <= 4_000L)
        assertSmoothRailFocusCpu("right", rightBurstMetrics.second)
        val posterCacheField = OrbitShellActivity::class.java.getDeclaredField("POSTER_CACHE")
            .apply { isAccessible = true }
        val posterCache = posterCacheField.get(null) as android.util.LruCache<*, *>
        val artworkReferenceMethod = OrbitShellActivity::class.java.getDeclaredMethod(
            "providerArtworkReference", String::class.java, String::class.java, String::class.java)
            .apply { isAccessible = true }
        val artworkCacheKeyMethod = OrbitShellActivity::class.java.getDeclaredMethod(
            "sizeAwareArtworkCacheKey", String::class.java,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
        val posterDimensions = onMainValue { originalPoster.width to originalPoster.height }
        val traversedPosterCacheKeys = (targetIndex..recyclePastIndex).map { index ->
            val sourceReference = artworkReferenceMethod.invoke(shell, profileId, providerId,
                fixtureApi.railPosterUrls[index]) as String
            artworkCacheKeyMethod.invoke(null, sourceReference,
                posterDimensions.first, posterDimensions.second) as String
        }.toSet()
        await("all poster decodes from the rightward traversal have settled in memory") {
            posterCache.snapshot().keys.containsAll(traversedPosterCacheKeys)
        }
        val cachedAfterRight = posterCache.snapshot()[originalArtworkKey]
        Log.i("OrbitRapidHomeRail", "cache-after-right size=${posterCache.size()}kb " +
                "max=${posterCache.maxSize()}kb targetRetained=${cachedAfterRight != null} " +
                "targetBytes=${(cachedAfterRight as? Bitmap)?.byteCount ?: 0}")
        assertSame("the memory cache retains the target bitmap while 20 other posters are traversed",
            originalArtworkBitmap, cachedAfterRight)
        await("the original poster holder has left the attached rail window") {
            onMainValue { rail.findViewHolderForAdapterPosition(targetIndex) == null }
        }
        await("recycling clears or rebinds the target holder's old artwork key") {
            onMainValue { originalPoster.tag as? String != originalArtworkKey }
        }

        val leftStartPosition = focusedRailPosition()
        val leftKeyCount = leftStartPosition - targetIndex
        assertEquals("the left burst starts at the expected recycled position",
            recyclePastIndex, leftStartPosition)
        val leftBurstMetrics = sendMeasuredDpadBurst(shell!!, rail,
            KeyEvent.KEYCODE_DPAD_LEFT, leftKeyCount)
        val leftBurstElapsedMs = leftBurstMetrics.first
        val leftEndPosition = focusedRailPosition()
        Log.i("OrbitRapidHomeRail", "stage=left-burst position=${focusedRailPosition()} " +
                "keys=$leftKeyCount elapsed=${leftBurstElapsedMs}ms " +
                "cache=${posterCache.size()}kb/${posterCache.maxSize()}kb")
        assertEquals("fast DPAD_LEFT returns focus to the recycled poster card; " +
                "keyEvents=$leftKeyCount, elapsed=${leftBurstElapsedMs}ms, " +
                "diagnostics=$focusDiagnostics",
            targetIndex, leftEndPosition)
        assertTrue("fast DPAD_LEFT stays responsive while reusing artwork; elapsed=${leftBurstElapsedMs}ms",
            leftBurstElapsedMs <= 4_000L)
        assertSmoothRailFocusCpu("left", leftBurstMetrics.second)
        val artworkRestoreStartedAtMs = SystemClock.elapsedRealtime()
        var returnedArtworkBitmap: Bitmap? = null
        await("the recycled target poster rebinds its correct cached image") {
            val returnedPoster = onMainValue {
                val holder = rail.findViewHolderForAdapterPosition(targetIndex)
                    ?: return@onMainValue null
                findView(holder.itemView) { it is ImageView } as? ImageView
            } ?: return@await false
            val returnedTag = onMainValue { returnedPoster.tag as? String }
            val returnedBitmap = onMainValue {
                (returnedPoster.drawable as? BitmapDrawable)?.bitmap
            }
            val correctArtwork = returnedTag == originalArtworkKey
                && returnedBitmap != null
                && fixtureArtworkColor(returnedPoster) == expectedCenterColor
            if (correctArtwork) returnedArtworkBitmap = returnedBitmap
            correctArtwork
        }
        val artworkRestoreElapsedMs =
            SystemClock.elapsedRealtime() - artworkRestoreStartedAtMs
        assertTrue("the correct poster is visible within 1.5 seconds after focus returns; " +
                "restore=${artworkRestoreElapsedMs}ms",
            artworkRestoreElapsedMs <= 1_500L)
        assertEquals("recycling and rebinding does not refetch the target poster",
            1, fixtureArtworkFixtureRequestCount(targetPath))
        assertSame("the recycled target tile reuses its original in-memory artwork bitmap",
            originalArtworkBitmap, returnedArtworkBitmap)

        val repeatedPosterRequests = (0 until HOME_ITEM_COUNT).mapNotNull { index ->
            val path = "/rail-poster-$index.png"
            val count = fixtureArtworkFixtureRequestCount(path)
            if (count > 1) "$path:$count" else null
        }
        assertTrue("fast bidirectional recycling does not repeat poster HTTP fetches: " +
                repeatedPosterRequests,
            repeatedPosterRequests.isEmpty())
        Log.i("OrbitRapidHomeRail", "rightKeys=$rightKeyCount rightMs=$rightBurstElapsedMs " +
                "leftKeys=$leftKeyCount leftMs=$leftBurstElapsedMs " +
                "rightMainCpuAvg=${rightBurstMetrics.second.average()}ms " +
                "rightMainCpuMax=${rightBurstMetrics.second.maxOrNull()}ms " +
                "leftMainCpuAvg=${leftBurstMetrics.second.average()}ms " +
                "leftMainCpuMax=${leftBurstMetrics.second.maxOrNull()}ms " +
                "artworkRestoreMs=$artworkRestoreElapsedMs " +
                "targetBitmapReused=${returnedArtworkBitmap === originalArtworkBitmap} " +
                "targetArtworkFetches=${fixtureArtworkFixtureRequestCount(targetPath)} " +
                "repeatedPosterFetches=$repeatedPosterRequests")
    }

    private fun dispatchVerticalSwipe(viewport: RecyclerView) {
        val location = onMainValue {
            IntArray(2).also(viewport::getLocationOnScreen)
        }
        val width = onMainValue { viewport.width }
        val height = onMainValue { viewport.height }
        val x = location[0] + width * 0.5f
        val startY = location[1] + height * 0.78f
        val endY = location[1] + height * 0.28f
        val downTime = SystemClock.uptimeMillis()
        val events = listOf(
            MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, startY, 0),
            MotionEvent.obtain(downTime, downTime + 80L, MotionEvent.ACTION_MOVE,
                x, startY - (startY - endY) * 0.45f, 0),
            MotionEvent.obtain(downTime, downTime + 150L, MotionEvent.ACTION_MOVE, x, endY, 0),
            MotionEvent.obtain(downTime, downTime + 190L, MotionEvent.ACTION_UP, x, endY, 0),
        )
        try {
            for (event in events) instrumentation.sendPointerSync(event)
        } finally {
            events.forEach(MotionEvent::recycle)
        }
    }

    private fun sendMeasuredDpadBurst(
        activity: OrbitShellActivity,
        rail: RecyclerView,
        keyCode: Int,
        count: Int,
    ): Pair<Long, List<Long>> {
        val cpuPerFocusChangeMs = ArrayList<Long>(count)
        val lastCpuSample = longArrayOf(0L)
        val listener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            val item = newFocus?.let(rail::findContainingItemView) ?: return@OnGlobalFocusChangeListener
            if (rail.getChildAdapterPosition(item) == RecyclerView.NO_POSITION) {
                return@OnGlobalFocusChangeListener
            }
            val cpuNow = Debug.threadCpuTimeNanos()
            val cpuBefore = lastCpuSample[0]
            if (cpuBefore > 0L) cpuPerFocusChangeMs.add((cpuNow - cpuBefore) / 1_000_000L)
            lastCpuSample[0] = cpuNow
        }
        val observer = onMainValue {
            activity.window.decorView.viewTreeObserver.also { treeObserver ->
                lastCpuSample[0] = Debug.threadCpuTimeNanos()
                treeObserver.addOnGlobalFocusChangeListener(listener)
            }
        }
        val frameTimesNs = java.util.Collections.synchronizedList(ArrayList<Long>())
        val stageIds = intArrayOf(android.view.FrameMetrics.UNKNOWN_DELAY_DURATION,
            android.view.FrameMetrics.INPUT_HANDLING_DURATION, android.view.FrameMetrics.ANIMATION_DURATION,
            android.view.FrameMetrics.LAYOUT_MEASURE_DURATION, android.view.FrameMetrics.DRAW_DURATION,
            android.view.FrameMetrics.SYNC_DURATION, android.view.FrameMetrics.COMMAND_ISSUE_DURATION,
            android.view.FrameMetrics.SWAP_BUFFERS_DURATION)
        val stageNames = arrayOf("unknown", "input", "animation", "layout", "draw", "sync", "commands", "swap")
        val stages = stageIds.map { java.util.Collections.synchronizedList(ArrayList<Long>()) }
        val gpuTimes = java.util.Collections.synchronizedList(ArrayList<Long>())
        val deadlineMisses = AtomicInteger()
        val deadlineSamples = AtomicInteger()
        val lostCallbacks = AtomicInteger()
        val frameThread = android.os.HandlerThread("orbit-benchmark-frames")
        val frameListener = if (android.os.Build.VERSION.SDK_INT >= 24) {
            android.view.Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
                lostCallbacks.addAndGet(dropped)
                if (metrics.getMetric(android.view.FrameMetrics.FIRST_DRAW_FRAME) == 1L)
                    return@OnFrameMetricsAvailableListener
                val duration = metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION)
                if (duration <= 0L) return@OnFrameMetricsAvailableListener
                frameTimesNs.add(duration)
                stageIds.forEachIndexed { index, id ->
                    val time = metrics.getMetric(id)
                    if (time >= 0L) stages[index].add(time)
                }
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    val gpu = metrics.getMetric(android.view.FrameMetrics.GPU_DURATION)
                    if (gpu >= 0L) gpuTimes.add(gpu)
                }
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    val deadline = metrics.getMetric(android.view.FrameMetrics.DEADLINE)
                    if (deadline > 0L) {
                        deadlineSamples.incrementAndGet()
                        if (duration > deadline) deadlineMisses.incrementAndGet()
                    }
                }
            }
        } else null
        if (frameListener != null && android.os.Build.VERSION.SDK_INT >= 24) {
            frameThread.start()
            onMain {
                activity.window.addOnFrameMetricsAvailableListener(frameListener,
                    android.os.Handler(frameThread.looper))
            }
        }
        val startedAtMs = SystemClock.elapsedRealtime()
        var elapsedMs: Long
        try {
            repeat(count) { instrumentation.sendKeyDownUpSync(keyCode) }
            elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
        } finally {
            onMain {
                if (observer.isAlive) observer.removeOnGlobalFocusChangeListener(listener)
            }
            if (frameListener != null && android.os.Build.VERSION.SDK_INT >= 24) {
                // Include the final submitted render; keep this wait outside key-burst timing.
                SystemClock.sleep(120L)
                onMain { activity.window.removeOnFrameMetricsAvailableListener(frameListener) }
                frameThread.quitSafely()
                frameThread.join(2_000L)
            }
        }
        val frames = synchronized(frameTimesNs) { frameTimesNs.toList().sorted() }
        if (frames.isNotEmpty()) {
            val p95 = frames[(kotlin.math.ceil(frames.size * 0.95).toInt() - 1).coerceAtLeast(0)]
            fun p95Ms(values: List<Long>): Double {
                val ordered = synchronized(values) { values.toList().sorted() }
                if (ordered.isEmpty()) return -1.0
                return ordered[(kotlin.math.ceil(ordered.size * 0.95).toInt() - 1).coerceAtLeast(0)] / 1_000_000.0
            }
            Log.i("OrbitTvFrameBenchmark", "stages key=" + keyCode + " " +
                stageNames.indices.joinToString(" ") { stageNames[it] + "=" + p95Ms(stages[it]) } +
                " gpu=" + p95Ms(gpuTimes))
            val memory = Debug.MemoryInfo()
            Debug.getMemoryInfo(memory)
            Log.i("OrbitTvFrameBenchmark", "key=" + keyCode + " frames=" + frames.size +
                " p95Ms=" + p95 / 1_000_000.0 + " maxMs=" + frames.last() / 1_000_000.0 +
                " deadlineSamples=" + deadlineSamples.get() + " misses=" + deadlineMisses.get() +
                " frozen=" + frames.count { it >= 700_000_000L } + " lostCallbacks=" + lostCallbacks.get() +
                " pssKb=" + memory.totalPss)
        }
        return Pair(elapsedMs, cpuPerFocusChangeMs)
    }

    private fun assertSmoothRailFocusCpu(direction: String, samplesMs: List<Long>) {
        assertTrue("$direction burst reports one measured main-thread interval per card focus; " +
                "samples=$samplesMs", samplesMs.size >= 18)
        val slowestFocusChangeMs = samplesMs.maxOrNull() ?: Long.MAX_VALUE
        assertTrue("$direction focus changes stay below two 60 Hz frames of main-thread CPU; " +
                "samples=$samplesMs", slowestFocusChangeMs <= 32L)
    }

    @Test
    fun stalePendingTvHomeFocusDoesNotSuppressNextUpdateOrClearNewerFocusTag() {
        val staleTag = "home_stale_provider_item"
        val newerTag = "settings_profile_back"
        val isCurrent = OrbitShellActivity::class.java.getDeclaredMethod(
            "isPendingTvHomeFocusCurrent", String::class.java).apply { isAccessible = true }
        val hasPendingTvFocus = OrbitShellActivity::class.java.getDeclaredMethod(
            "hasPendingTvHomeFocus").apply { isAccessible = true }

        onMain {
            setField(shell!!, "pendingTvHomeFocusTag", staleTag)
            setField(shell!!, "pendingTvHomeFocusProfileId", "stale-profile-id")
            setField(shell!!, "pendingFocusTag", newerTag)

            assertFalse("the callback for the superseded Home card is no longer current",
                isCurrent.invoke(shell!!, staleTag) as Boolean)
            assertFalse("a subsequent adapter update is no longer diverted to stale TV retries",
                hasPendingTvFocus.invoke(shell!!) as Boolean)
            assertNull("the stale TV callback tag is cleared",
                readField(shell!!, "pendingTvHomeFocusTag"))
            assertNull("the stale TV profile guard is cleared",
                readField(shell!!, "pendingTvHomeFocusProfileId"))
            assertEquals("clearing the stale callback preserves the newer focus request",
                newerTag, readField(shell!!, "pendingFocusTag"))

            val newerTvTag = "home_new_provider_item"
            val newerProfileId = "newer-profile-id"
            setField(shell!!, "pendingTvHomeFocusTag", newerTvTag)
            setField(shell!!, "pendingTvHomeFocusProfileId", newerProfileId)
            setField(shell!!, "pendingFocusTag", newerTvTag)

            assertFalse("an old callback is not current after a newer TV restore replaces it",
                isCurrent.invoke(shell!!, staleTag) as Boolean)
            assertTrue("the newer TV restore remains pending for the next update",
                hasPendingTvFocus.invoke(shell!!) as Boolean)
            assertEquals("the newer TV callback tag remains intact", newerTvTag,
                readField(shell!!, "pendingTvHomeFocusTag"))
            assertEquals("the newer TV profile guard remains intact", newerProfileId,
                readField(shell!!, "pendingTvHomeFocusProfileId"))
            assertEquals("the newer TV callback remains the active focus request", newerTvTag,
                readField(shell!!, "pendingFocusTag"))

            setField(shell!!, "pendingFocusTag", null)
            setField(shell!!, "pendingTvHomeFocusTag", null)
            setField(shell!!, "pendingTvHomeFocusProfileId", null)
        }
    }

    @Test
    fun coldHomeRestoreWaitsForDelayedProviderRowsAndRestoresAnchorAndFocus() {
        assumeTrue("cold Home TV restoration requires the Leanback fixture",
            target.packageManager.hasSystemFeature("android.software.leanback"))
        val profileId = fixtureProfileId
            ?: throw AssertionError("the disposable profile was not prepared")
        val pluginId = FIXTURE_PLUGIN_ID
        fixtureApi.pauseFirstHomePage = true
        // Keep the saved long shelf above the end of the vertical list so its
        // requested anchor offset is physically reachable after the delayed rows arrive.
        fixtureApi.additionalHomeShelfCount = 1
        assertFalse("the fixture plugin ID must not already be installed",
            extensionManager.getInstalledPlugin(pluginId) != null)
        assertFalse("the fixture plugin must not already own a runtime handle", runtime.isLoaded(pluginId))
        assertFalse("APIHolder must not already contain this fixture provider",
            APIHolder.INSTANCE.allProviders.any { it === fixtureApi })

        val markerDirectory = File(target.cacheDir, FIXTURE_DIRECTORY_NAME)
        assertTrue("the fixture marker directory is app-private",
            markerDirectory.mkdirs() || markerDirectory.isDirectory)
        fixtureMarker = File(markerDirectory, "registration.fixture-marker")
        assertTrue("the provider runtime marker is created", fixtureMarker!!.createNewFile())
        fixtureExtensionWritten = true
        addFixtureExtensionGrant(profileId, pluginId)
        val plugin = object : BasePlugin() { }
        fixtureTransaction = hostServices.beginPluginLoad(
            pluginId, fixtureMarker!!.absolutePath, plugin)
        plugin.registerMainAPI(fixtureApi)
        fixtureTransaction!!.commit()
        seedLoadedPluginHandle(plugin, fixtureMarker!!, fixtureTransaction!!, pluginId)
        assertEquals("the real registry publishes Home metadata for the fake provider",
            Cs3ProviderRegistry.MetadataReadiness.READY,
            registry.awaitProviderMetadata(profileId, pluginId, 0, 5_000L))

        val providerId = "$PROVIDER_ID_PREFIX$pluginId:provider-0"
        fixtureSelectionWritten = true
        selectionStore.setOrderedProviderIds(profileId, listOf(providerId))
        selectionStore.setSelectedProviderIds(profileId, listOf(providerId), listOf(providerId))
        onMain { invokeRender(shell!!) }
        await("the controlled provider must start its delayed initial Home request") {
            fixtureApi.homeRequests.size == 1
        }

        val sectionId = "$providerId:home:0:1"
        val rowKeyMethod = OrbitShellActivity::class.java.getDeclaredMethod(
            "homeRailStateKey", String::class.java, String::class.java, String::class.java)
            .apply { isAccessible = true }
        val targetRowKey = "home:rail:" + rowKeyMethod.invoke(null,
            profileId, providerId, sectionId)
        val provider = OrbitShellActivity::class.java.getDeclaredMethod(
            "findProvider", String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(shell, profileId, providerId)
            ?: throw AssertionError("the selected fixture provider is available")
        val stableId = provider.javaClass.getDeclaredMethod("stableId", String::class.java)
            .apply { isAccessible = true }.invoke(provider, "$FIXTURE_TITLE_URL/0") as String
        val safeTag = OrbitShellActivity::class.java.getDeclaredMethod(
            "safeExtensionTag", String::class.java).apply { isAccessible = true }
        val tagPrefix = "home_${safeTag.invoke(null, providerId)}_" +
            Integer.toHexString(providerId.hashCode()) + "_" +
            "${safeTag.invoke(null, sectionId)}_${Integer.toHexString(sectionId.hashCode())}"
        val digest = OrbitShellActivity::class.java.getDeclaredMethod(
            "sha256Hex", String::class.java).apply { isAccessible = true }
            .invoke(shell, stableId) as String
        val targetFocusTag = "${tagPrefix}_item_${digest.take(24)}"
        val anchorOffset = 24
        onMain {
            setField(shell!!, "homeTopRowAnchorKey", targetRowKey)
            setField(shell!!, "homeTopRowAnchorProviderId", providerId)
            setField(shell!!, "homeTopRowAnchorOffset", anchorOffset)
            setField(shell!!, "pendingTopLevelScrollRestore", ShellRoute.HOME)
            setField(shell!!, "pendingFocusTag", targetFocusTag)
            setField(shell!!, "mountedChromeSignature", null)
            setField(shell!!, "mountedRouteContentSignature", null)
            invokeRender(shell!!)
        }
        val loadingViewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("the restored TV Home surface uses a RecyclerView")
        await("a cold restore keeps its requested provider anchor and focus while data loads") {
            readField(shell!!, "pendingTopLevelScrollRestore") == ShellRoute.HOME
                && readField(shell!!, "pendingFocusTag") == targetFocusTag
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("the TV fixture receives remote input before focus restoration") {
            onMainValue { !shell!!.window.decorView.isInTouchMode }
        }
        assertSame("the cold restore keeps the replacement Home viewport mounted",
            loadingViewport, findTagged(shell!!, "route_page_scroll"))

        fixtureApi.releaseFirstHomePage()
        await("delayed provider rows restore the saved card focus and row anchor") {
            val viewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
                ?: return@await false
            val rows = (viewport.adapter?.let { readField(it, "rows") } as? List<*>)
                ?: return@await false
            val anchorPosition = rows.indexOfFirst { candidate ->
                candidate != null && readField(candidate, "key") == targetRowKey
            }
            if (anchorPosition == RecyclerView.NO_POSITION) return@await false
            val layout = viewport.layoutManager as LinearLayoutManager
            val anchorChild = layout.findViewByPosition(anchorPosition) ?: return@await false
            layout.getDecoratedTop(anchorChild) - viewport.paddingTop == anchorOffset
                && shell!!.currentFocus?.tag == targetFocusTag
                && readField(shell!!, "pendingFocusTag") == null
                && readField(shell!!, "pendingTopLevelScrollRestore") == null
        }
        assertEquals("the provider anchor names the saved long shelf", targetRowKey,
            readField(shell!!, "homeTopRowAnchorKey"))

        val missingFocusTag = "${targetFocusTag}_missing"
        onMain {
            setField(shell!!, "homeTopRowAnchorKey", "home:rail:missing-fixture-row")
            setField(shell!!, "homeTopRowAnchorProviderId", providerId)
            setField(shell!!, "homeTopRowAnchorOffset", anchorOffset)
            setField(shell!!, "pendingTopLevelScrollRestore", ShellRoute.HOME)
            setField(shell!!, "pendingFocusTag", missingFocusTag)
            setField(shell!!, "mountedChromeSignature", null)
            setField(shell!!, "mountedRouteContentSignature", null)
            invokeRender(shell!!)
        }
        await("terminally missing provider row and card clear pending restore state") {
            val viewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
                ?: return@await false
            readField(shell!!, "pendingTopLevelScrollRestore") == null
                && readField(shell!!, "pendingFocusTag") == null
                && (viewport.layoutManager as LinearLayoutManager)
                    .findFirstVisibleItemPosition() == 0
        }
        val fallbackViewport = findTagged(shell!!, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("Home remains mounted after terminal restore fallback")
        assertEquals("a missing terminal anchor falls back to the first Home row", 0,
            (fallbackViewport.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition())
    }

    @Test
    fun televisionHelpIsReachableFromTheRailAndOpensAHelpArticle() {
        val help = findTagged(shell!!, "nav_HELP")
        assertNotNull("TV navigation exposes Help & Manual", help)
        val settings = findTagged(shell!!, "nav_SETTINGS")
            ?: throw AssertionError("TV navigation exposes Settings")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        await("TV remote input leaves touch mode before checking navigation focus order") {
            onMainValue { !shell!!.window.decorView.isInTouchMode }
        }
        assertFalse("the Help rail focus order is checked in remote mode",
            onMainValue { shell!!.window.decorView.isInTouchMode })
        assertSame("Help is directly above Settings in remote focus order", help,
            onMainValue { settings.focusSearch(View.FOCUS_UP) })

        onMain { assertTrue("the Help rail item opens the manual", help!!.performClick()) }
        await("the shell enters Help") { shellState(shell!!).name == "HELP" }
        assertNotNull("the manual exposes its offline search field",
            findTagged(shell!!, "help_search"))
        assertEquals("TV Help title is rendered once in the shell header", 1,
            countText(shell!!, "Help & Manual"))
        val routeTitle = findText(shell!!, "Help & Manual")
            ?: throw AssertionError("the TV shell header shows the Help title")
        val subtitle = findText(shell!!, "Search the offline Orbit guide")
            ?: throw AssertionError("the TV Help subtitle remains in the fixed header")
        onMain {
            routeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            routeTitle.requestLayout()
            subtitle.requestLayout()
        }
        await("the TV Help header is remeasured at the largest title text size") {
            onMainValue { !routeTitle.isLayoutRequested && !subtitle.isLayoutRequested }
        }
        val titleFullyVisible = onMainValue {
            val visibleTitleBounds = Rect()
            routeTitle.getGlobalVisibleRect(visibleTitleBounds)
                && visibleTitleBounds.width() == routeTitle.width
                && visibleTitleBounds.height() == routeTitle.height
        }
        assertTrue("the TV Help title is fully visible", titleFullyVisible)
        val subtitleFullyVisible = onMainValue {
            val visibleSubtitleBounds = Rect()
            val visible = subtitle.getLocalVisibleRect(visibleSubtitleBounds)
            visible && subtitle.height == visibleSubtitleBounds.height()
        }
        assertTrue("the TV Help subtitle is fully visible", subtitleFullyVisible)
        assertNull("the duplicate page eyebrow is omitted on TV",
            findText(shell!!, "ORBIT HELP"))
        val activeHelp = findTagged(shell!!, "nav_HELP")
            ?: throw AssertionError("the TV Help rail remains mounted on the Help route")
        val helpLabel = findView(activeHelp) {
            it is TextView && it.text?.toString()?.startsWith("Help") == true
        } as? TextView ?: throw AssertionError("the TV rail has a visible Help label")
        assertEquals("the complete TV Help label is visible", "Help &\nManual",
            helpLabel.text.toString())
        assertEquals("the full TV Help label wraps onto two lines", 2, helpLabel.lineCount)
        assertNull("the TV Help label is not ellipsized", helpLabel.ellipsize)
        val labelParent = helpLabel.parent as? View
            ?: throw AssertionError("the TV Help label has a visible rail parent")
        val labelFullyVisible = onMainValue {
            val visibleLabelBounds = Rect()
            val parentBounds = Rect()
            helpLabel.getGlobalVisibleRect(visibleLabelBounds)
                && labelParent.getGlobalVisibleRect(parentBounds)
                && visibleLabelBounds.width() == helpLabel.width
                && visibleLabelBounds.height() == helpLabel.height
                && parentBounds.contains(visibleLabelBounds)
        }
        assertTrue("the full TV Help rail label fits within its parent", labelFullyVisible)
        val search = findTagged(shell!!, "help_search") as? EditText
            ?: throw AssertionError("Help exposes an editable search field")
        onMain { search.setText("hold select") }
        await("search finds the TV poster guide") {
            findTagged(shell!!, "help_article_tv_home_posters") != null
        }
        val article = findTagged(shell!!, "help_article_tv_home_posters")
            ?: throw AssertionError("the TV Home poster guide is a search result")
        onMain { assertTrue("the TV Home poster guide opens", article.performClick()) }
        await("the selected guide explains the remote gesture") {
            findView(shell!!.window.decorView) {
                it is TextView && it.text?.toString()?.contains("Hold Select") == true
            } != null
        }
        onMain { shell!!.onBackPressed() }
        await("Back returns from the article to Help search results") {
            shellState(shell!!).name == "HELP"
                && findTagged(shell!!, "help_article_tv_home_posters") != null
        }
        onMain { shell!!.onBackPressed() }
        await("Back returns from TV Help to Home") {
            shellState(shell!!) == ShellRoute.HOME
        }
    }

    @Test
    fun phoneHelpIsOpenedFromSettingsAndBackReturnsToSettingsWithoutANavTab() {
        val activity = shell ?: throw AssertionError("the isolated shell must be open")
        setField(activity, "isTelevision", false)
        onMain { invokeRender(activity) }
        clickRoute("nav_SETTINGS", ShellRoute.SETTINGS)

        val helpEntry = findTagged(activity, "settings_help_manual")
        assertNotNull("phone Settings overview links to Help & Manual", helpEntry)
        assertNull("Help does not add a phone bottom-navigation tab",
            findTagged(activity, "nav_HELP"))
        onMain { assertTrue("the Settings Help entry opens the manual", helpEntry!!.performClick()) }
        await("phone Settings opens Help") { shellState(activity).name == "HELP" }
        assertNotNull("phone Help keeps its in-page eyebrow", findText(activity, "ORBIT HELP"))
        assertNotNull("phone Help keeps its in-page title", findText(activity, "Help & Manual"))
        assertNotNull("phone Help keeps its guide description",
            findText(activity, "Search this offline guide for Android features and controls."))
        assertNull("Help still does not appear in the phone bottom navigation",
            findTagged(activity, "nav_HELP"))
        onMain { activity.onBackPressed() }
        await("Back from phone Help returns to Settings") {
            shellState(activity) == ShellRoute.SETTINGS
        }
        assertEquals("Back restores focus to the Settings Help entry", "settings_help_manual",
            onMainValue { activity.currentFocus?.tag })
    }

    @Test
    fun failedFeaturedCatalogImageRestoresProviderBackdrop() {
        heroArtworkFixture = HeroArtworkFixtureServer()
        fixtureApi.heroBackgroundUrl = heroArtworkFixture!!.url("/hero-background.png")
        fixtureApi.heroLogoUrl = heroArtworkFixture!!.url("/hero-logo.png")
        installMetaCatalogFixture()
        val activity = shell ?: throw AssertionError("missing fixture activity")
        var hero: Any? = null
        var details: MediaItem? = null
        var seed: MediaItem? = null
        await("selected provider hero has loaded its backdrop") {
            onMainValue {
                hero = readField(activity, "homeFeaturedHeroViewState")
                val h = hero ?: return@onMainValue false
                val d = readField(activity, "homeFeaturedDetailsState") ?: return@onMainValue false
                details = readField(d, "resolvedDetails") as? MediaItem
                val items = readField(h, "items") as? List<*> ?: return@onMainValue false
                val selected = items[(readField(h, "selectedIndex") as Int)] ?: return@onMainValue false
                seed = readField(selected, "item") as? MediaItem
                val image = readField(h, "backdrop") as ImageView
                details != null && seed != null && fixtureArtworkColor(image) == Color.BLUE
            }
        }
        val h = hero!!
        val image = readField(h, "backdrop") as ImageView
        val failed = heroArtworkFixture!!.missingUrl()
        val method = OrbitShellActivity::class.java.getDeclaredMethod(
            "applyHomeFeaturedCatalogArtwork", h.javaClass, MediaItem::class.java,
            MediaItem::class.java, String::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        onMain {
            method.invoke(activity, h, seed, details, failed, true)
        }
        await("real HTTP failure restores the provider backdrop") {
            heroArtworkFixture!!.requestCount("/missing-catalog.png") > 0 &&
                fixtureArtworkColor(image) == Color.BLUE
        }
        val requests = heroArtworkFixture!!.requestCount("/missing-catalog.png")
        onMain {
            repeat(5) { method.invoke(activity, h, seed, details, failed, true) }
        }
        SystemClock.sleep(250L)
        assertEquals("same failed artwork is not fetched again", requests,
            heroArtworkFixture!!.requestCount("/missing-catalog.png"))
        assertEquals(Color.BLUE, fixtureArtworkColor(image))
    }

    @Test
    fun homeFeedSurvivesRoutesAndActivityStopsUntilMetadataChanges() {
        val profileId = fixtureProfileId
            ?: throw AssertionError("the disposable profile was not prepared")
        val pluginId = FIXTURE_PLUGIN_ID
        assertFalse("the fixture plugin ID must not already be installed",
            extensionManager.getInstalledPlugin(pluginId) != null)
        assertFalse("the fixture plugin must not already own a runtime handle", runtime.isLoaded(pluginId))
        assertFalse("APIHolder must not already contain this fixture provider",
            APIHolder.INSTANCE.allProviders.any { it === fixtureApi })
        heroArtworkFixture = HeroArtworkFixtureServer()
        fixtureApi.heroBackgroundUrl = heroArtworkFixture!!.url("/hero-background.png")
        fixtureApi.heroLogoUrl = heroArtworkFixture!!.url("/hero-logo.png")
        fixtureApi.railPosterUrls = listOf(
            heroArtworkFixture!!.url("/rail-poster-0.png"),
            heroArtworkFixture!!.url("/rail-poster-1.png"),
        )
        fixtureApi.additionalHomeShelfCount = EXTRA_HOME_SHELF_COUNT
        fixtureApi.firstHomePageHasNext = true
        fixtureApi.pauseFirstHomePage = true
        fixtureApi.pauseSelectedHeroDetails = true

        val markerDirectory = File(target.cacheDir, FIXTURE_DIRECTORY_NAME)
        assertTrue("the fixture marker directory is app-private",
            markerDirectory.mkdirs() || markerDirectory.isDirectory)
        fixtureMarker = File(markerDirectory, "registration.fixture-marker")
        assertTrue("the provider runtime marker is created", fixtureMarker!!.createNewFile())
        fixtureExtensionWritten = true
        addFixtureExtensionGrant(profileId, pluginId)

        val plugin = object : BasePlugin() { }
        fixtureTransaction = hostServices.beginPluginLoad(pluginId, fixtureMarker!!.absolutePath, plugin)
        plugin.registerMainAPI(fixtureApi)
        fixtureTransaction!!.commit()
        seedLoadedPluginHandle(plugin, fixtureMarker!!, fixtureTransaction!!, pluginId)
        assertEquals("the real registry publishes Home metadata for the fake provider",
            Cs3ProviderRegistry.MetadataReadiness.READY,
            registry.awaitProviderMetadata(profileId, pluginId, 0, 5_000L))

        val providerId = "$PROVIDER_ID_PREFIX$pluginId:provider-0"
        fixtureSelectionWritten = true
        selectionStore.setOrderedProviderIds(profileId, listOf(providerId))
        selectionStore.setSelectedProviderIds(profileId, listOf(providerId), listOf(providerId))
        onMain { invokeRender(shell!!) }

        await("the fixture provider must start its initial Home request") {
            fixtureApi.homeRequests.size == 1
        }
        val homeScrollBeforeResult = findTagged(shell!!, "route_page_scroll")
            ?: throw AssertionError("the Home scroll host must be mounted before provider results")
        val homeViewportBeforeResult = homeScrollBeforeResult as? RecyclerView
            ?: throw AssertionError("TV Home uses a vertical RecyclerView before provider results")
        val homeViewportLayoutBeforeResult = homeViewportBeforeResult.layoutManager
            as? LinearLayoutManager
            ?: throw AssertionError("TV Home uses a vertical LinearLayoutManager")
        assertEquals("the TV Home row viewport scrolls vertically",
            RecyclerView.VERTICAL, homeViewportLayoutBeforeResult.orientation)
        await("the first Home featured row is attached before provider results") {
            onMainValue {
                homeViewportBeforeResult.findViewHolderForAdapterPosition(0) != null
            }
        }
        val featuredRowViewBeforeResult = onMainValue {
            homeViewportBeforeResult.findViewHolderForAdapterPosition(0)?.itemView
                ?: throw AssertionError("the first Home featured row must be attached")
        }
        val initialRows = readField(homeViewportBeforeResult.adapter!!, "rows") as? List<*>
            ?: throw AssertionError("the Home viewport exposes semantic rows")
        assertEquals("the first vertical RecyclerView item is the featured row",
            "home:featured", readField(initialRows.first()!!, "key"))
        val featuredHostBeforeResult = findTagged(shell!!, "home_featured_host")
            ?: throw AssertionError("the stable featured host must be mounted before provider results")
        onMain { homeViewportBeforeResult.scrollToPosition(0) }
        // A selected source now displays a noninteractive loading hero; focus
        // the stable Home navigation control while the first page is pending.
        val initialHeroFocus = findTagged(shell!!, "nav_HOME")
            ?: throw AssertionError("Home navigation must remain available during loading")
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        onMain { assertTrue("Home navigation receives focus", initialHeroFocus.requestFocus()) }
        val initialHomeAnchor = onMainValue {
            val position = homeViewportLayoutBeforeResult.findFirstVisibleItemPosition()
            val child = homeViewportLayoutBeforeResult.findViewByPosition(position)
                ?: throw AssertionError("the first Home row provides a scroll anchor")
            homeViewportBeforeResult.adapter!!.getItemId(position) to
                (homeViewportLayoutBeforeResult.getDecoratedTop(child)
                    - homeViewportBeforeResult.paddingTop)
        }
        fixtureApi.releaseFirstHomePage()

        try {
            await("the selected provider Home shelf row must arrive") {
                val rows = (readField(homeViewportBeforeResult.adapter!!, "rows") as? List<*>)
                    ?: return@await false
                rows.any { row -> row != null && readField(row, "title") == SHELF_TITLE }
            }
        } catch (failure: AssertionError) {
            throw AssertionError(
                "Initial Home shelf diagnostics: ${homeFeedDiagnostics(shell!!)}", failure)
        }
        assertSame("initial provider results preserve the attached featured row",
            featuredRowViewBeforeResult,
            onMainValue {
                homeViewportBeforeResult.findViewHolderForAdapterPosition(0)?.itemView
            })
        assertSame("initial provider results fill the existing featured host",
            featuredHostBeforeResult, findTagged(shell!!, "home_featured_host"))
        assertSame("provider results keep the original TV Home row viewport",
            homeScrollBeforeResult, findTagged(shell!!, "route_page_scroll"))
        assertEquals("provider row insertion preserves the top-row ID and decorated offset",
            initialHomeAnchor, onMainValue {
                val viewport = homeViewportBeforeResult
                val layout = viewport.layoutManager as LinearLayoutManager
                val position = layout.findFirstVisibleItemPosition()
                val child = layout.findViewByPosition(position)
                    ?: throw AssertionError("the restored top Home row remains attached")
                viewport.adapter!!.getItemId(position) to
                    (layout.getDecoratedTop(child) - viewport.paddingTop)
            })
        assertSame("provider results do not steal focus from the Home navigation control",
            initialHeroFocus, onMainValue { shell!!.currentFocus })
        scrollHomeShelfIntoView(shell!!, SHELF_TITLE)
        await("the selected provider shelf is attached before its heading is inspected") {
            findText(shell!!, SHELF_TITLE) != null
        }
        onMain { homeViewportBeforeResult.scrollToPosition(0) }
        await("the populated Home hero returns to the top with its Details action attached") {
            onMainValue {
                val firstRow = homeViewportBeforeResult.findViewHolderForAdapterPosition(0)
                val details = findView(featuredHostBeforeResult) {
                    it is Button && it.text?.toString() == "Details"
                }
                homeViewportBeforeResult.isAttachedToWindow
                    && firstRow != null && firstRow.itemView.isAttachedToWindow
                    && featuredHostBeforeResult.isAttachedToWindow
                    && details != null && details.isAttachedToWindow && details.isShown
                    && details.isFocusable && details.isEnabled
            }
        }
        assertNull("provider results replace the empty-state source selector",
            findTagged(shell!!, "home_provider_selector"))
        val heroFocusAfterShelfInspection = findView(featuredHostBeforeResult) {
            it is Button && it.text?.toString() == "Details"
        } ?: throw AssertionError("the populated Home hero exposes its Details action")
        onMain {
            assertTrue("the populated Home hero regains focus after shelf inspection",
                heroFocusAfterShelfInspection.requestFocus())
        }
        val focusTagBeforeRecompose = onMainValue { shell!!.currentFocus?.tag as? String }
        val anchorBeforeRecompose = verticalHomeAnchor(homeViewportBeforeResult)
        onMain { invokeRender(shell!!) }
        await("same-route Home recomposition restores its viewport, anchor, and focus tag") {
            onMainValue {
                val viewport = findTagged(shell!!, "route_page_scroll")
                val featuredHost = findTagged(shell!!, "home_featured_host")
                val layout = homeViewportBeforeResult.layoutManager as? LinearLayoutManager
                    ?: return@onMainValue false
                val position = layout.findFirstVisibleItemPosition()
                val child = layout.findViewByPosition(position) ?: return@onMainValue false
                val anchor = VerticalHomeAnchor(
                    homeViewportBeforeResult.adapter!!.getItemId(position),
                    layout.getDecoratedTop(child) - homeViewportBeforeResult.paddingTop)
                viewport === homeViewportBeforeResult
                    && featuredHost === featuredHostBeforeResult
                    && anchor == anchorBeforeRecompose
                    && shell!!.currentFocus?.tag == focusTagBeforeRecompose
            }
        }
        assertSame("same-route Home recomposition keeps the vertical viewport",
            homeViewportBeforeResult, findTagged(shell!!, "route_page_scroll"))
        assertSame("same-route Home recomposition keeps the attached featured host",
            featuredHostBeforeResult, findTagged(shell!!, "home_featured_host"))
        assertEquals("same-route Home recomposition keeps the row ID and decorated offset",
            anchorBeforeRecompose, verticalHomeAnchor(homeViewportBeforeResult))
        assertEquals("same-route Home recomposition restores the focused tag",
            focusTagBeforeRecompose, onMainValue { shell!!.currentFocus?.tag as? String })
        val homeRowsAdapter = homeViewportBeforeResult.adapter
            ?: throw AssertionError("TV Home must expose its virtualized row adapter")
        assertEquals("the provider fixture emits both core shelves plus all extra shelves",
            EXTRA_HOME_SHELF_COUNT + 2, fixtureApi.lastReturnedHomeSectionCount)
        val renderedSectionTitles = ((readField(homeRowsAdapter, "rows") as? List<*>)
            ?: throw AssertionError("the virtualized adapter exposes its semantic rows"))
            .mapNotNull { row -> row?.let { readField(it, "title") as? String } }
            .filter { it == SHELF_TITLE || it == LONG_SHELF_TITLE
                || it.startsWith(EXTRA_SHELF_PREFIX) }
        assertEquals("every emitted provider section has one top-level row",
            fixtureApi.lastReturnedHomeSectionCount, renderedSectionTitles.size)
        assertTrue("the emitted sections plus Home chrome exceed one viewport; rows=${homeRowsAdapter.itemCount}",
            homeRowsAdapter.itemCount >= fixtureApi.lastReturnedHomeSectionCount + 3)
        assertTrue("offscreen Home rows remain detached from the vertical viewport",
            homeViewportBeforeResult.childCount < homeRowsAdapter.itemCount)
        assertTrue("TV Home row IDs are stable and unique",
            (0 until homeRowsAdapter.itemCount).map(homeRowsAdapter::getItemId).distinct().size
                == homeRowsAdapter.itemCount)
        await("the selected hero details request must reach the controlled provider") {
            fixtureApi.selectedHeroDetailsStartedAtMs.get() > 0L
        }
        val detailsDispatchAfterHomeResponseMs =
            fixtureApi.selectedHeroDetailsStartedAtMs.get() - fixtureApi.firstHomePageReleasedAtMs.get()
        assertTrue("Orbit should dispatch selected hero details promptly after Home responds; "
                + "dispatch=" + detailsDispatchAfterHomeResponseMs + "ms",
            detailsDispatchAfterHomeResponseMs in 0L..1_000L)
        val heroBeforeDetails = onMainValue {
            readField(shell!!, "homeFeaturedHeroViewState")
                ?: throw AssertionError("the selected Home hero must be mounted")
        }
        assertEquals("Home immediately renders the provider title while details are pending",
            "$TITLE Short", onMainValue { readField(heroBeforeDetails, "title") }
                .let { (it as? TextView)?.text?.toString() })
        assertEquals("Home immediately renders seed metadata while details are pending",
            "MOVIE", onMainValue { readField(heroBeforeDetails, "meta") }
                .let { (it as? TextView)?.text?.toString() })
        assertTrue("the controlled details response has not completed yet",
            fixtureApi.selectedHeroDetailsCompletedAtMs.get() == 0L)
        SystemClock.sleep(CONTROLLED_HERO_DETAILS_DELAY_MS)
        val seedMetadataRemainsVisible = onMainValue {
            (readField(heroBeforeDetails, "meta") as? TextView)?.text?.toString() == "MOVIE"
        }
        assertTrue("the provider delay leaves the seed metadata visible",
            seedMetadataRemainsVisible)
        fixtureApi.releaseSelectedHeroDetails()
        await("Home requests background details for only its selected hero title") {
            var heroBackgroundReady = false
            onMain {
                heroBackgroundReady = fixtureApi.detailsRequests.isNotEmpty()
                    && (readField(shell!!, "homeFeaturedDetailsState")?.let {
                        readField(it, "backgroundPosterUrl") == fixtureApi.heroBackgroundUrl
                    } == true)
            }
            heroBackgroundReady
        }
        val controlledProviderDelayMs =
            fixtureApi.selectedHeroDetailsCompletedAtMs.get() - fixtureApi.selectedHeroDetailsStartedAtMs.get()
        val orbitApplyDelayMs =
            SystemClock.elapsedRealtime() - fixtureApi.selectedHeroDetailsReleasedAtMs.get()
        assertTrue("the fixture enforces the controlled provider delay; elapsed="
                + controlledProviderDelayMs + "ms",
            controlledProviderDelayMs >= CONTROLLED_HERO_DETAILS_DELAY_MS)
        assertTrue("Orbit should apply hero metadata shortly after the provider responds; "
                + "post-release=" + orbitApplyDelayMs + "ms",
            orbitApplyDelayMs <= 1_000L)
        await("all selected hero metadata and local artwork assets render") {
            onMainValue {
                val heroState = readField(shell!!, "homeFeaturedHeroViewState")
                val meta = readField(heroState!!, "meta") as? TextView
                val description = readField(heroState, "description") as? TextView
                val backdrop = readField(heroState, "backdrop") as? android.widget.ImageView
                val logo = readField(heroState, "logo") as? android.widget.ImageView
                val title = readField(heroState, "title") as? TextView
                val detailsState = readField(shell!!, "homeFeaturedDetailsState")
                readField(detailsState!!, "resolvedDetails") != null
                    && meta?.text?.contains(HERO_DETAILS_YEAR.toString()) == true
                    && meta.text.contains("42 min")
                    && description?.text?.toString() == HERO_DETAILS_OVERVIEW
                    && backdrop?.drawable != null && logo?.drawable != null
                    && title?.visibility == View.GONE
            }
        }
        val completeHeroReadyDelayMs =
            SystemClock.elapsedRealtime() - fixtureApi.selectedHeroDetailsReleasedAtMs.get()
        assertTrue("Orbit should render metadata and local artwork shortly after details respond; "
                + "post-release=" + completeHeroReadyDelayMs + "ms",
            completeHeroReadyDelayMs <= 1_500L)
        assertTrue("the local backdrop fixture must be requested",
            heroArtworkFixture!!.hasServed("/hero-background.png"))
        assertTrue("the local logo fixture must be requested",
            heroArtworkFixture!!.hasServed("/hero-logo.png"))
        Log.i("OrbitHeroTiming", "controlledProviderDelayMs=" + controlledProviderDelayMs
                + " metadataApplyAfterReleaseMs=" + orbitApplyDelayMs
                + " fullHeroAfterReleaseMs=" + completeHeroReadyDelayMs
                + " detailsDispatchAfterHomeResponseMs=" + detailsDispatchAfterHomeResponseMs)
        await("the selected hero and its two lookahead requests are dispatched") {
            listOf("$FIXTURE_TITLE_URL/short", "$FIXTURE_TITLE_URL/0", "$FIXTURE_TITLE_URL/1")
                .all(fixtureApi.detailsRequests::contains)
        }
        val initialHeroDetailRequests = fixtureApi.detailsRequests.toList()
        assertTrue("the selected hero must request its own provider details",
            initialHeroDetailRequests.contains("$FIXTURE_TITLE_URL/short"))
        val expectedInitialHeroDetailRequests = setOf(
            "$FIXTURE_TITLE_URL/short", "$FIXTURE_TITLE_URL/0", "$FIXTURE_TITLE_URL/1")
        assertEquals("the selected hero and its two prefetch candidates each load once",
            expectedInitialHeroDetailRequests, initialHeroDetailRequests.toSet())
        assertEquals("initial hero and lookahead requests do not duplicate provider calls",
            expectedInitialHeroDetailRequests.size, initialHeroDetailRequests.size)
        val heroArtworkTags = ArrayList<String>()
        onMain {
            val heroState = readField(shell!!, "homeFeaturedDetailsState")
                ?: throw AssertionError("the selected Home hero must retain its artwork state")
            val heroOverlay = readField(heroState, "currentOverlay") as? View
                ?: throw AssertionError("the selected hero must retain its backdrop view")
            val heroFrame = heroOverlay.parent as? ViewGroup
                ?: throw AssertionError("the selected hero artwork must remain mounted")
            for (index in 0 until heroFrame.childCount) {
                val tag = heroFrame.getChildAt(index).tag as? String
                if (tag != null && tag.startsWith("orbit-artwork:")) heroArtworkTags.add(tag)
            }
        }
        assertTrue("background artwork overlays the poster while preserving poster fallback; "
                + "targets=$heroArtworkTags",
            heroArtworkTags.size >= 2)
        val shortTitleTile = findView(shell!!.window.decorView) {
            it.contentDescription?.toString()?.startsWith(
                "$TITLE Short, from $PROVIDER_NAME") == true
        } ?: throw AssertionError("the provider short-title tile must be mounted")
        assertNull("hero detail metadata must not supply a Home poster caption year",
            findView(shortTitleTile) {
                it is TextView && it.text?.toString() == HERO_DETAILS_YEAR.toString()
            })
        scrollHomeShelfIntoView(shell!!, LONG_SHELF_TITLE)
        var longTitleTile: View? = null
        await("the provider long-shelf first tile attaches after its row is positioned") {
            onMainValue {
                longTitleTile = findView(shell!!.window.decorView) {
                    it.contentDescription?.toString()?.startsWith(
                        "$TITLE 0, from $PROVIDER_NAME") == true
                }
                longTitleTile?.isAttachedToWindow == true && longTitleTile?.isShown == true
            }
        }
        val mountedLongTitleTile = longTitleTile
            ?: throw AssertionError("the provider long-shelf first tile must be mounted")
        assertNotNull("a non-empty provider item year remains visible in its caption",
            findView(mountedLongTitleTile) {
                it is TextView && it.text?.toString() == "2026"
            })
        assertEquals("recomposing Home with a fresh CS3 adapter must not reload hero details",
            initialHeroDetailRequests, fixtureApi.detailsRequests.toList())
        val homeViewportBeforePagination = findTagged(shell!!, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("the virtualized Home viewport remains mounted before pagination")
        awaitNextAnimationFrame(homeViewportBeforePagination)
        SystemClock.sleep(750L)
        assertEquals("attaching a short Home rail must not fetch its next page automatically",
            listOf("1:$MAIN_PAGE_NAME"), fixtureApi.homeRequests.toList())
        val rail = findHomeRail(shell!!, LONG_SHELF_TITLE)
            ?: throw AssertionError("the provider Home rail must be mounted")
        val siblingRail = findHomeRail(shell!!, SHELF_TITLE)
            ?: throw AssertionError("the sibling Home rail must be mounted")
        val railAdapterBeforeAppend = rail.adapter
            ?: throw AssertionError("the target Home rail adapter must be mounted")
        val siblingAdapterBeforeAppend = siblingRail.adapter
            ?: throw AssertionError("the sibling Home rail adapter must be mounted")
        assertSame("the route scroll remains the original host after initial delivery",
            homeScrollBeforeResult, findTagged(shell!!, "route_page_scroll"))
        assertEquals("the target rail begins with its first-page items",
            HOME_ITEM_COUNT, rail.adapter?.itemCount)
        assertEquals("the sibling rail has its single first-page item",
            1, siblingRail.adapter?.itemCount)

        val railFocusDispatcher = try {
            readField(shell!!, "homeRailFocusIndicatorDispatcher")
        } catch (_: NoSuchFieldException) {
            null
        }
        assertNotNull("TV Home cards share one activity-level focus indicator dispatcher",
            railFocusDispatcher)
        assertEquals("the activity installs one global observer for Home rail focus",
            1, onMainValue { readField(railFocusDispatcher!!, "globalObserverRegistrationCount") })
        assertTrue("one observer serves multiple attached Home cards",
            onMainValue {
                val registrations = readField(railFocusDispatcher!!, "registrations") as? Map<*, *>
                (registrations?.size ?: 0) >= 2
            })

        val firstFocusCard = onMainValue {
            val holder = siblingRail.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the first focused Home card must be attached")
            (holder.itemView as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the first focused Home card tile must be attached")
        }
        val secondFocusCard = onMainValue {
            val holder = rail.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the second focused Home card must be attached")
            (holder.itemView as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the second focused Home card tile must be attached")
        }
        val firstFocusUnderline = findView(firstFocusCard) {
            it.tag == "home_rail_focus_indicator"
        } ?: throw AssertionError("the first Home card must expose its focus underline")
        val secondFocusUnderline = findView(secondFocusCard) {
            it.tag == "home_rail_focus_indicator"
        } ?: throw AssertionError("the second Home card must expose its focus underline")
        val saveCue = findView(firstFocusCard) {
            it is Button && it.contentDescription?.toString()?.startsWith("Save or organize ") == true
        } ?: throw AssertionError("the first Home card must show its save cue")
        val outsideHomeCard = findTagged(shell!!, "nav_HOME")
            ?: throw AssertionError("Home navigation must provide an outside focus target")
        assertEquals("an inactive Home underline remains laid out", View.INVISIBLE,
            onMainValue { firstFocusUnderline.visibility })
        onMain {
            assertTrue("the first Home card receives focus", firstFocusCard.requestFocus())
        }
        assertSame("focus is on the first Home card", firstFocusCard,
            onMainValue { shell!!.currentFocus })
        assertEquals("the first card underline appears on card focus", View.VISIBLE,
            onMainValue { firstFocusUnderline.visibility })
        var previousFocusedTransform = onMainValue {
            Triple(firstFocusCard.scaleX, firstFocusCard.scaleY, firstFocusCard.translationZ)
        }
        var stableFocusedTransformSamples = 0
        await("the focused Home card transform settles") {
            val currentTransform = onMainValue {
                Triple(firstFocusCard.scaleX, firstFocusCard.scaleY, firstFocusCard.translationZ)
            }
            if (currentTransform == previousFocusedTransform) {
                stableFocusedTransformSamples++
            } else {
                stableFocusedTransformSamples = 0
            }
            previousFocusedTransform = currentTransform
            stableFocusedTransformSamples >= 2
        }
        assertEquals("a focused TV Home provider card keeps its horizontal scale",
            1f, onMainValue { firstFocusCard.scaleX }, 0.001f)
        assertEquals("a focused TV Home provider card keeps its vertical scale",
            1f, onMainValue { firstFocusCard.scaleY }, 0.001f)
        assertEquals("a focused TV Home provider card keeps zero elevation",
            0f, onMainValue { firstFocusCard.translationZ }, 0f)
        assertSame("the first card underline stays the last artwork child",
            firstFocusUnderline, onMainValue {
                val artwork = firstFocusUnderline.parent as ViewGroup
                artwork.getChildAt(artwork.childCount - 1)
            })
        assertEquals("the eligible plus remains visible as a static cue", View.VISIBLE,
            onMainValue { saveCue.visibility })
        assertFalse("the TV plus is not a second D-pad focus stop",
            onMainValue { saveCue.isFocusable })
        assertFalse("the TV plus does not handle clicks independently",
            onMainValue { saveCue.isClickable })
        assertEquals("the TV plus is hidden from accessibility traversal",
            View.IMPORTANT_FOR_ACCESSIBILITY_NO,
            onMainValue { saveCue.importantForAccessibility })
        assertSame("focus stays on the Home poster", firstFocusCard,
            onMainValue { shell!!.currentFocus })
        assertEquals("the underline remains visible while focus stays inside its card",
            View.VISIBLE, onMainValue { firstFocusUnderline.visibility })
        assertSame("the poster focus leaves the underline as the last artwork child",
            firstFocusUnderline, onMainValue {
                val artwork = firstFocusUnderline.parent as ViewGroup
                artwork.getChildAt(artwork.childCount - 1)
            })
        val stopDispatcher = railFocusDispatcher!!.javaClass.getDeclaredMethod("stop").apply {
            isAccessible = true
        }
        val startDispatcher = railFocusDispatcher.javaClass.getDeclaredMethod(
            "start", View::class.java).apply { isAccessible = true }
        onMain { stopDispatcher.invoke(railFocusDispatcher) }
        assertEquals("stopping the Activity observer clears its registration",
            0, onMainValue { readField(railFocusDispatcher, "globalObserverRegistrationCount") })
        assertEquals("stopping keeps the old underline laid out but inactive", View.INVISIBLE,
            onMainValue { firstFocusUnderline.visibility })
        onMain { startDispatcher.invoke(railFocusDispatcher, shell!!.window.decorView) }
        assertEquals("restarting attaches one observer to the live decor",
            1, onMainValue { readField(railFocusDispatcher, "globalObserverRegistrationCount") })
        assertEquals("restarting restores the underline for the still-focused poster",
            View.VISIBLE, onMainValue { firstFocusUnderline.visibility })
        onMain {
            assertTrue("a different Home card receives focus", secondFocusCard.requestFocus())
        }
        assertSame("focus moves to the second Home card", secondFocusCard,
            onMainValue { shell!!.currentFocus })
        assertEquals("the old card underline becomes invisible", View.INVISIBLE,
            onMainValue { firstFocusUnderline.visibility })
        assertEquals("the new card underline appears", View.VISIBLE,
            onMainValue { secondFocusUnderline.visibility })
        assertSame("the second card underline stays the last artwork child",
            secondFocusUnderline, onMainValue {
                val artwork = secondFocusUnderline.parent as ViewGroup
                artwork.getChildAt(artwork.childCount - 1)
            })
        onMain {
            assertTrue("focus can leave the Home cards", outsideHomeCard.requestFocus())
        }
        assertEquals("the underline becomes invisible when focus leaves its card", View.INVISIBLE,
            onMainValue { secondFocusUnderline.visibility })

        val posterTileBeforeRebind = onMainValue {
            val holder = siblingRail.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the poster shelf's first card must be attached")
            (holder.itemView as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the poster card tile must be attached to its holder")
        }
        val posterBeforeRebind = findView(posterTileBeforeRebind) { it is ImageView }
            as? ImageView ?: throw AssertionError("the poster card must contain an ImageView")
        onMain { siblingAdapterBeforeAppend.notifyItemChanged(0) }
        awaitNextAnimationFrame(siblingRail)
        val posterTileAfterRebind = onMainValue {
            val holder = siblingRail.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the rebound poster card must remain attached")
            (holder.itemView as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the rebound poster tile must remain attached")
        }
        assertSame("rebinding the same Home card keeps its card view", posterTileBeforeRebind,
            posterTileAfterRebind)
        assertSame("rebinding the same Home card keeps its poster ImageView", posterBeforeRebind,
            findView(posterTileAfterRebind) { it is ImageView })

        @Suppress("UNCHECKED_CAST")
        val targetItems = readField(railAdapterBeforeAppend, "items") as MutableList<Any>
        val originalFirstItem = targetItems[0]
        val replacementFirstItem = targetItems[1]
        val targetTileBeforeRebind = onMainValue {
            val holder = rail.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the target shelf's first card must be attached")
            (holder.itemView as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the target card tile must be attached to its holder")
        }
        val targetPosterBeforeRebind = findView(targetTileBeforeRebind) { it is ImageView }
            as? ImageView ?: throw AssertionError("the target card must contain a poster ImageView")
        await("the target fixture poster must finish loading before the same-item rebind") {
            onMainValue { targetPosterBeforeRebind.drawable != null }
                && heroArtworkFixture!!.hasServed("/rail-poster-0.png")
        }
        val targetPosterTagBeforeRebind = onMainValue { targetPosterBeforeRebind.tag }
        val targetPosterDrawableBeforeRebind = onMainValue { targetPosterBeforeRebind.drawable }
        onMain { railAdapterBeforeAppend.notifyItemChanged(0) }
        awaitNextAnimationFrame(rail)
        assertSame("rebinding unchanged Home data keeps the target poster ImageView",
            targetPosterBeforeRebind,
            findView(targetTileBeforeRebind) { it is ImageView })
        assertSame("rebinding unchanged Home data preserves the loaded poster drawable",
            targetPosterDrawableBeforeRebind,
            onMainValue { targetPosterBeforeRebind.drawable })
        assertEquals("rebinding unchanged Home data preserves the artwork request key",
            targetPosterTagBeforeRebind, onMainValue { targetPosterBeforeRebind.tag })
        try {
            onMain {
                targetItems[0] = replacementFirstItem
                railAdapterBeforeAppend.notifyItemChanged(0)
            }
            awaitNextAnimationFrame(rail)
            val targetTileAfterRebind = onMainValue {
                val holder = rail.findViewHolderForAdapterPosition(0)
                    ?: throw AssertionError("the rebound target card must remain attached")
                (holder.itemView as? ViewGroup)?.getChildAt(0)
                    ?: throw AssertionError("the rebound target tile must remain attached")
            }
            assertSame("rebinding a recycled holder to new data keeps its card view",
                targetTileBeforeRebind, targetTileAfterRebind)
            val targetPosterAfterRebind = findView(targetTileAfterRebind) { it is ImageView }
                as? ImageView
                ?: throw AssertionError("the rebound target card must retain a poster ImageView")
            assertSame("rebinding a recycled holder to new data keeps its poster ImageView",
                targetPosterBeforeRebind, targetPosterAfterRebind)
            assertTrue("the reusable poster target updates its artwork key for the new item",
                targetPosterTagBeforeRebind != targetPosterAfterRebind.tag)
            await("the replacement fixture poster must be served to the reused image target") {
                heroArtworkFixture!!.hasServed("/rail-poster-1.png")
                    && onMainValue {
                        val drawable = targetPosterAfterRebind.drawable
                        drawable is BitmapDrawable && drawable.bitmap.getPixel(0, 0) == Color.GREEN
                    }
            }
            assertTrue("the reusable card updates its accessibility title to the new item",
                targetTileAfterRebind.contentDescription?.toString()
                    ?.startsWith("$TITLE 1, from $PROVIDER_NAME") == true)
            val recycledItem = readField(targetTileAfterRebind, "boundRailItem")
                ?: throw AssertionError("the recycled poster tile keeps its current bound item")
            val unbindTile = targetTileAfterRebind.javaClass.getDeclaredMethod("unbind")
                .apply { isAccessible = true }
            val bindTile = targetTileAfterRebind.javaClass.getDeclaredMethod(
                "bind", recycledItem.javaClass).apply { isAccessible = true }
            assertEquals("the rebound eligible poster exposes one Save & organize action", 1,
                onMainValue {
                    targetTileAfterRebind.createAccessibilityNodeInfo().actionList.count {
                        it.label?.toString() == "Save & organize"
                    }
                })
            onMain { unbindTile.invoke(targetTileAfterRebind) }
            assertEquals("recycling removes its old Save & organize action", 0,
                onMainValue {
                    targetTileAfterRebind.createAccessibilityNodeInfo().actionList.count {
                        it.label?.toString() == "Save & organize"
                    }
                })
            assertFalse("recycling removes the old poster long-press listener",
                onMainValue { targetTileAfterRebind.performLongClick() })
            onMain { bindTile.invoke(targetTileAfterRebind, recycledItem) }
            assertEquals("rebinding adds exactly one current Save & organize action", 1,
                onMainValue {
                    targetTileAfterRebind.createAccessibilityNodeInfo().actionList.count {
                        it.label?.toString() == "Save & organize"
                    }
                })
            assertNotNull("the reusable card updates its visible title to the new item",
                findView(targetTileAfterRebind) {
                    it is TextView && it.text?.toString() == "$TITLE 1"
                })
        } finally {
            onMain {
                targetItems[0] = originalFirstItem
                railAdapterBeforeAppend.notifyItemChanged(0)
            }
            awaitNextAnimationFrame(rail)
        }
        val rtlRailWidths = ArrayList<Int>()
        val rtlRailBoundsListener = View.OnLayoutChangeListener {
                _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val width = right - left
            if (width > 0 && width != oldRight - oldLeft) rtlRailWidths.add(width)
        }
        onMain {
            rail.addOnLayoutChangeListener(rtlRailBoundsListener)
            rail.layoutDirection = View.LAYOUT_DIRECTION_RTL
            rail.requestLayout()
        }
        await("the target Home rail applies RTL layout") {
            onMainValue {
                rail.layoutDirection == View.LAYOUT_DIRECTION_RTL
                    && rail.isAttachedToWindow
                    && !rail.isLayoutRequested
                    && (rail.layoutManager as? LinearLayoutManager)
                        ?.findFirstVisibleItemPosition() != RecyclerView.NO_POSITION
            }
        }
        awaitNextAnimationFrame(rail)
        fixtureApi.pauseSecondHomePage = true
        var observedScrollDx = 0
        fun rtlRailSnapshot(): String = onMainValue {
            val layout = rail.layoutManager as? LinearLayoutManager
            "dir=${rail.layoutDirection}, visible=${layout?.findFirstVisibleItemPosition()}.." +
                "${layout?.findLastVisibleItemPosition()}, width=${rail.width}, " +
                "layoutRequested=${rail.isLayoutRequested}, computing=${rail.isComputingLayout}, " +
                "scrollState=${rail.scrollState}, count=${rail.adapter?.itemCount}"
        }
        onMain {
            rtlRailWidths.clear()
            rtlRailWidths.add(rail.width)
            rail.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    observedScrollDx += dx
                }
            })
            rail.scrollBy(-100_000, 0)
            rtlRailWidths.add(rail.width)
        }
        val rtlAfterScrollSnapshot = rtlRailSnapshot()
        assertTrue("the RTL fixture must move left, observed dx=$observedScrollDx",
            observedScrollDx < 0)
        await("scrolling toward the end of an RTL Home rail loads its next page") {
            fixtureApi.homeRequests.size == 2
        }
        awaitNextAnimationFrame(rail)
        onMain { rtlRailWidths.add(rail.width) }
        val rtlAfterContinuationSnapshot = rtlRailSnapshot()
        val settledRtlRailWidths = onMainValue { rtlRailWidths.distinct() }
        assertTrue("the horizontal rail width stays stable during RTL scrolling and pagination; " +
                "observed=$settledRtlRailWidths, afterScroll=$rtlAfterScrollSnapshot, " +
                "afterContinuation=$rtlAfterContinuationSnapshot",
            settledRtlRailWidths.size == 1)
        onMain { rail.removeOnLayoutChangeListener(rtlRailBoundsListener) }
        val rtlViewportAfterContinuation = onMainValue {
            val layout = rail.layoutManager as LinearLayoutManager
            layout.findFirstVisibleItemPosition() to layout.findLastVisibleItemPosition()
        }
        assertTrue("the paused continuation leaves the RTL viewport at the end of page one; " +
                "visible=$rtlViewportAfterContinuation, width=$settledRtlRailWidths",
            rtlViewportAfterContinuation.first >= HOME_ITEM_COUNT - 7
                && rtlViewportAfterContinuation.second >= HOME_ITEM_COUNT - 2
                && rtlViewportAfterContinuation.second < HOME_ITEM_COUNT)
        var rtlStartPosition = RecyclerView.NO_POSITION
        var rtlStartCard: View? = null
        await("the RTL rail exposes an attached, focusable edge card after the continuation request starts") {
            onMainValue {
                val layout = rail.layoutManager as? LinearLayoutManager
                    ?: return@onMainValue false
                val position = minOf(layout.findLastVisibleItemPosition(), HOME_ITEM_COUNT - 2)
                val item = layout.findViewByPosition(position) ?: return@onMainValue false
                if (position !in 0 until HOME_ITEM_COUNT - 1
                    || !item.isAttachedToWindow || !item.isLaidOut || item.isLayoutRequested) {
                    return@onMainValue false
                }
                val focusTarget = findViewOnUi(item) { it.isFocusable && it.isClickable }
                    ?: return@onMainValue false
                rtlStartPosition = position
                rtlStartCard = focusTarget
                true
            }
        }
        assertTrue("the RTL scroll reaches later first-page items before focus advances",
            rtlStartPosition in 0 until HOME_ITEM_COUNT - 1)
        val rtlStartFocusTarget = rtlStartCard
            ?: throw AssertionError("the captured RTL edge card receives focus")
        awaitHomeRailFocusReady(shell!!, rail, rtlStartFocusTarget, rtlStartPosition,
            "the last currently visible RTL card is ready for remote focus " +
                "(capturedPosition=$rtlStartPosition, afterScroll=$rtlAfterScrollSnapshot, " +
                "afterContinuation=$rtlAfterContinuationSnapshot)")
        await("the captured RTL edge card receives focus while still attached") {
            onMainValue {
                val item = rail.findContainingItemView(rtlStartFocusTarget)
                    ?: return@onMainValue false
                val targetPosition = rail.getChildAdapterPosition(item)
                targetPosition == rtlStartPosition
                    && rtlStartFocusTarget.requestFocus()
                    && shell!!.currentFocus === rtlStartFocusTarget
            }
        }
        fun focusedRtlRailPosition(): Int = onMainValue {
            val focused = shell!!.currentFocus ?: return@onMainValue RecyclerView.NO_POSITION
            val item = rail.findContainingItemView(focused)
                ?: return@onMainValue RecyclerView.NO_POSITION
            rail.getChildAdapterPosition(item)
        }
        var rtlEndKeyCount = 0
        while (focusedRtlRailPosition() < HOME_ITEM_COUNT - 1 && rtlEndKeyCount < 12) {
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
            rtlEndKeyCount++
        }
        assertEquals("DPAD_LEFT reaches the final RTL card before the page response",
            HOME_ITEM_COUNT - 1, focusedRtlRailPosition())
        val rtlLastCard = onMainValue {
            val layout = rail.layoutManager as? LinearLayoutManager
                ?: throw AssertionError("the Home rail must use a horizontal layout manager")
            val lastItem = layout.findViewByPosition(HOME_ITEM_COUNT - 1)
                ?: throw AssertionError("the last first-page card must be visible at the rail end")
            findView(lastItem) { it.isFocusable && it.isClickable }
                ?: throw AssertionError("the last first-page card must be focusable")
        }
        onMain {
            assertTrue("the final RTL Home card can receive remote focus", rtlLastCard.requestFocus())
        }
        val towardRtlStartPosition = onMainValue {
            val candidate = rtlLastCard.focusSearch(View.FOCUS_RIGHT)
                ?: throw AssertionError("DPAD_RIGHT must find the previous card in the RTL rail")
            val item = rail.findContainingItemView(candidate)
                ?: throw AssertionError("the RTL previous-card focus target must remain in the rail")
            rail.getChildAdapterPosition(item)
        }
        assertEquals("DPAD_RIGHT moves one card toward the RTL rail start",
            HOME_ITEM_COUNT - 2, towardRtlStartPosition)
        val endFocusCandidate = onMainValue { rtlLastCard.focusSearch(View.FOCUS_LEFT) }
        assertSame("DPAD toward the logical rail end keeps focus on the last card while its page loads",
            rtlLastCard, endFocusCandidate)
        onMain {
            (rail.layoutManager as LinearLayoutManager).scrollToPosition(0)
            rail.requestLayout()
        }
        await("the first RTL Home card is laid out at the rail start") {
            onMainValue {
                val layout = rail.layoutManager as? LinearLayoutManager
                    ?: return@onMainValue false
                layout.findViewByPosition(0)?.let { it.isLaidOut && it.width > 0 } == true
            }
        }
        val rtlFirstCard = onMainValue {
            val layout = rail.layoutManager as LinearLayoutManager
            val firstItem = layout.findViewByPosition(0)
                ?: throw AssertionError("the first RTL Home card must be visible at the rail start")
            findView(firstItem) { it.isFocusable && it.isClickable }
                ?: throw AssertionError("the first RTL Home card must be focusable")
        }
        val homeNavigationTarget = findTagged(shell!!, "nav_HOME")
            ?: throw AssertionError("the Home navigation target must be mounted")
        onMain {
            assertTrue("the first RTL Home card can receive remote focus", rtlFirstCard.requestFocus())
        }
        val startFocusCandidate = onMainValue { rtlFirstCard.focusSearch(View.FOCUS_RIGHT) }
        assertSame("DPAD_RIGHT at the RTL logical start exits to Home navigation",
            homeNavigationTarget, startFocusCandidate)
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        await("actual DPAD_RIGHT at the RTL logical start focuses Home navigation") {
            onMainValue { shell!!.currentFocus === homeNavigationTarget }
        }
        onMain {
            assertTrue("the first RTL card remains focusable after returning to it",
                rtlFirstCard.requestFocus())
        }
        val viewAll = findHomeViewAllButton(shell!!, LONG_SHELF_TITLE)
            ?: throw AssertionError("the target shelf View all action must be mounted")
        onMain {
            assertTrue("the target shelf opens its expanded View all grid", viewAll.performClick())
        }
        await("the expanded Home grid must be mounted while page two is loading") {
            readField(shell!!, "expandedHomeRailList") is RecyclerView
        }
        val firstExpandedList = readField(shell!!, "expandedHomeRailList") as RecyclerView
        val firstExpandedAdapter = firstExpandedList.adapter
            ?: throw AssertionError("the first expanded Home grid adapter must be mounted")
        assertEquals("the expanded grid has one loading footer after its first page",
            HOME_ITEM_COUNT + 1, firstExpandedAdapter.itemCount)
        assertEquals("the loading footer occupies exactly the final grid row", 1,
            firstExpandedAdapter.getItemViewType(HOME_ITEM_COUNT))
        await("the first View all poster is attached") {
            onMainValue { firstExpandedList.findViewHolderForAdapterPosition(0) != null }
        }
        val firstExpandedPoster = onMainValue {
            val holder = firstExpandedList.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the first View all poster must remain attached")
            (holder.itemView as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the first View all poster tile must be mounted")
        }
        val firstExpandedUnderline = findView(firstExpandedPoster) {
            it.tag == "home_rail_focus_indicator"
        } ?: throw AssertionError("the first View all poster must expose its focus underline")
        val accentColor = readField(shell!!, "accentColor") as Int
        val firstUnderlineColor = onMainValue {
            (firstExpandedUnderline.background as? android.graphics.drawable.ColorDrawable)?.color
        } ?: throw AssertionError("the first View all underline must have a solid accent color")
        assertEquals("the View all focus underline uses the teal Home accent",
            accentColor, firstUnderlineColor)
        await("opening View all focuses the first poster and shows its underline") {
            onMainValue {
                firstExpandedList.findFocus() === firstExpandedPoster
                    && firstExpandedUnderline.visibility == View.VISIBLE
            }
        }
        await("the next View all poster is attached before checking selection transfer") {
            onMainValue { firstExpandedList.findViewHolderForAdapterPosition(1) != null }
        }
        val nextExpandedPoster = onMainValue {
            val holder = firstExpandedList.findViewHolderForAdapterPosition(1)
                ?: throw AssertionError("the next View all poster must be attached")
            (holder.itemView as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the next View all poster tile must be mounted")
        }
        val nextExpandedUnderline = findView(nextExpandedPoster) {
            it.tag == "home_rail_focus_indicator"
        } ?: throw AssertionError("the next View all poster must expose its focus underline")
        assertFalse("the first View all poster is the only selected tile",
            onMainValue {
                nextExpandedPoster.isFocused
                    || nextExpandedUnderline.visibility == View.VISIBLE
            })
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("D-pad Right moves visible focus to the next View all poster") {
            onMainValue {
                firstExpandedList.findFocus() === nextExpandedPoster
                    && firstExpandedUnderline.visibility != View.VISIBLE
                    && nextExpandedUnderline.visibility == View.VISIBLE
            }
        }
        assertEquals("the next selected poster keeps the teal underline",
            accentColor, onMainValue {
                (nextExpandedUnderline.background as? android.graphics.drawable.ColorDrawable)?.color
                    ?: Color.TRANSPARENT
            })
        val firstExpandedDialog = readField(shell!!, "expandedHomeRailDialog") as AlertDialog
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await("Back closes the expanded View all grid") { !firstExpandedDialog.isShowing }
        await("Back restores focus to the originating View all action") {
            onMainValue { viewAll.hasFocus() }
        }
        onMain {
            assertTrue("the same Home shelf can reopen View all after Back",
                viewAll.performClick())
        }
        await("the reopened View all grid is mounted") {
            readField(shell!!, "expandedHomeRailList") is RecyclerView
        }
        val expandedList = readField(shell!!, "expandedHomeRailList") as RecyclerView
        val expandedAdapter = expandedList.adapter
            ?: throw AssertionError("the expanded Home grid adapter must be mounted")
        assertEquals("the expanded grid has one loading footer after its first page",
            HOME_ITEM_COUNT + 1, expandedAdapter.itemCount)
        assertEquals("the loading footer occupies exactly the final grid row", 1,
            expandedAdapter.getItemViewType(HOME_ITEM_COUNT))
        await("the first View all poster is attached") {
            onMainValue { expandedList.findViewHolderForAdapterPosition(0) != null }
        }
        val expandedPoster = onMainValue {
            val holder = expandedList.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the first View all poster must remain attached")
            (holder.itemView as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the View all poster tile must be mounted")
        }
        val expandedSaveCue = findView(expandedPoster) {
            it is Button && it.contentDescription?.toString()?.startsWith("Save or organize ") == true
        } ?: throw AssertionError("the View all poster keeps its visible save cue")
        assertEquals("the View all plus remains visible without a separate focus stop",
            View.VISIBLE, onMainValue { expandedSaveCue.visibility })
        assertFalse("View all plus is not focusable", onMainValue { expandedSaveCue.isFocusable })
        onMain {
            assertTrue("the View all poster can receive remote focus", expandedPoster.requestFocus())
            assertTrue("held Select opens Save & organize from View all",
                expandedPoster.performLongClick())
        }
        await("View all poster long-press shows Save & organize") {
            activeWindowHasExactText("Save & organize")
        }
        val expandedDialog = readField(shell!!, "expandedHomeRailDialog") as? AlertDialog
            ?: throw AssertionError("the View all dialog remains mounted below Save & organize")
        assertTrue("Save & organize is opened over the still-visible View all grid",
            expandedDialog.isShowing)
        val canceledViewAllSave = clickActiveWindowText("Cancel")
        assertTrue("the View all save dialog can be canceled; "
                + activeWindowTextDiagnostics("Cancel"), canceledViewAllSave)
        await("cancel returns focus to the originating View all poster") {
            !activeWindowHasExactText("Save & organize")
                && onMainValue { expandedList.findFocus() === expandedPoster }
        }
        val saveProvider = OrbitShellActivity::class.java.getDeclaredMethod(
            "findProvider", String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(shell, profileId, providerId)
            ?: throw AssertionError("the fixture provider remains available for saving")
        val savedStableId = saveProvider.javaClass.getDeclaredMethod(
            "stableId", String::class.java).apply { isAccessible = true }
            .invoke(saveProvider, "$FIXTURE_TITLE_URL/0") as String
        val homeLibraryStore = readField(shell!!, "libraryStore")
            ?: throw AssertionError("the shell keeps the local library store available")
        val getSavedTitle = homeLibraryStore.javaClass.getDeclaredMethod(
            "getSavedTitle", String::class.java, String::class.java)
            .apply { isAccessible = true }
        fun savedFixtureTitle(): LocalLibraryStore.SavedTitle? = onMainValue {
            getSavedTitle.invoke(homeLibraryStore, profileId, savedStableId)
                as? LocalLibraryStore.SavedTitle
        }
        assertNull("the disposable fixture title starts unsaved", savedFixtureTitle())
        onMain { assertTrue("the View all poster can reopen Save & organize",
            expandedPoster.performLongClick()) }
        await("the View all poster reopens Save & organize for a successful save") {
            activeWindowHasExactText("Save & organize")
        }
        assertTrue("Watching can be selected in Save & organize",
            clickActiveWindowText("Watching"))
        assertTrue("the selected Watching status can be saved",
            clickActiveWindowText("Save"))
        fun saveStateSnapshot(): String {
            val saved = savedFixtureTitle()
            val pendingFocus = onMainValue { readField(shell!!, "pendingFocusTag") }
            val focusedNodes = onMainValue {
                shell!!.currentFocus to expandedList.findFocus()
            }
            val activityFocus = focusedNodes.first
            val gridFocus = focusedNodes.second
            val dialogDecor = onMainValue { expandedDialog.window?.decorView }
            return "dialogOpen=${activeWindowHasExactText("Save & organize")}, " +
                "savedStableId=${saved?.stableId}, savedStatus=${saved?.watchStatus}, " +
                "pendingFocusTag=$pendingFocus, activityFocusTag=${activityFocus?.tag}, " +
                "activityFocusClass=${activityFocus?.javaClass?.simpleName}, " +
                "gridFocusTag=${gridFocus?.tag}, gridFocusClass=${gridFocus?.javaClass?.simpleName}, " +
                "gridFocusAttached=${gridFocus?.isAttachedToWindow}, " +
                "gridFocusInDialog=${gridFocus?.rootView === dialogDecor}, " +
                "viewAllOpen=${expandedDialog.isShowing}"
        }
        Log.i("OrbitSaveFocus", "after Save click: ${saveStateSnapshot()}")
        try {
            await("Save closes after its successful save operation") {
                !activeWindowHasExactText("Save & organize")
            }
        } catch (failure: AssertionError) {
            Log.e("OrbitSaveFocus", "Save dialog close timed out: ${saveStateSnapshot()}", failure)
            throw failure
        }
        Log.i("OrbitSaveFocus", "after dialog close: ${saveStateSnapshot()}")
        await("successful save persists the Watching status") {
            savedFixtureTitle()?.watchStatus == LocalLibraryStore.STATUS_WATCHING
        }
        Log.i("OrbitSaveFocus", "after Watching persisted: ${saveStateSnapshot()}")
        fun focusedSavedTile(): View? = onMainValue {
            val focused = expandedList.findFocus() ?: return@onMainValue null
            val dialogDecor = expandedDialog.window?.decorView ?: return@onMainValue null
            if (!expandedDialog.isShowing || focused.rootView !== dialogDecor
                || focused.tag != expandedPoster.tag || !focused.isAttachedToWindow) {
                return@onMainValue null
            }
            val itemView = expandedList.findContainingItemView(focused)
                ?: return@onMainValue null
            findViewOnUi(itemView) {
                it.tag == expandedPoster.tag && it.isFocusable && it.isFocused
                    && it.javaClass.simpleName == "ProviderMediaRailTile"
            }
        }
        await("successful save restores focus to the tagged View all provider poster") {
            focusedSavedTile() != null
        }
        assertEquals("successful save persists the selected Watching status",
            LocalLibraryStore.STATUS_WATCHING, savedFixtureTitle()?.watchStatus)
        assertTrue("successful save keeps the expanded View all dialog open",
            expandedDialog.isShowing)
        val focusedSavedPoster = focusedSavedTile()
        assertNotNull("focus returns to a ProviderMediaRailTile in the expanded grid",
            focusedSavedPoster)
        assertTrue("the saved poster with the originating stable tag is attached and focused",
            focusedSavedPoster!!.isAttachedToWindow && focusedSavedPoster.isFocused)
        assertEquals("the successful-save focus target keeps the originating poster tag",
            expandedPoster.tag, focusedSavedPoster.tag)
        // An asynchronously loaded TV cue must display the exact saved favorite state.
        val savedCue = onMainValue {
            findView(focusedSavedPoster) {
                it is Button && it.contentDescription?.toString()?.startsWith("Save or organize ") == true
            } as Button
        }
        val refreshCue = focusedSavedPoster.javaClass.getDeclaredMethod("refreshSaveCueAfterDialog")
            .apply { isAccessible = true }
        val savedStore = homeLibraryStore as LocalLibraryStore
        try {
            assertTrue(savedStore.setFavorite(profileId, savedStableId, true))
            // Force the bounded queue to reject the live binding, then release it.
            // The existing card must recover without another bind or a synchronous DB read.
            val cueExecutorField = OrbitShellActivity::class.java
                .getDeclaredField("TV_SAVE_CUE_EXECUTOR").apply { isAccessible = true }
            val cueExecutor = cueExecutorField.get(null) as com.auras.orbit.ui.BoundedTaskExecutor
            val cueWorkerEntered = java.util.concurrent.CountDownLatch(1)
            val cueWorkerRelease = java.util.concurrent.CountDownLatch(1)
            assertTrue(cueExecutor.submit {
                cueWorkerEntered.countDown()
                cueWorkerRelease.await(10, java.util.concurrent.TimeUnit.SECONDS)
            })
            try {
                assertTrue(cueWorkerEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                var queued = 0
                while (queued < 96 && cueExecutor.submit(Runnable {})) queued++
                assertEquals(96, cueExecutor.queuedCount())
                onMain { refreshCue.invoke(focusedSavedPoster) }
                assertEquals(96, cueExecutor.queuedCount())
                assertFalse(onMainValue {
                    savedCue.contentDescription.toString().endsWith(", favorite")
                })
            } finally {
                cueWorkerRelease.countDown()
            }
            await("TV favorite cue recovers from a saturated queue without rebind") {
                onMainValue { savedCue.contentDescription.toString().endsWith(", favorite") }
            }
            assertTrue(savedStore.setFavorite(profileId, savedStableId, false))
            onMain { refreshCue.invoke(focusedSavedPoster) }
            await("TV favorite cue clears on rebind") {
                onMainValue { !savedCue.contentDescription.toString().endsWith(", favorite") }
            }
        } finally {
            savedStore.setFavorite(profileId, savedStableId, false)
        }
        val expandedAdapterChanges = CopyOnWriteArrayList<String>()
        onMain {
            expandedAdapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                    expandedAdapterChanges.add("inserted:$positionStart:$itemCount")
                }

                override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                    expandedAdapterChanges.add("removed:$positionStart:$itemCount")
                }

                override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                    expandedAdapterChanges.add("changed:$positionStart:$itemCount")
                }
            })
        }
        fixtureApi.releaseSecondHomePage()
        val expandedState = readField(expandedAdapter, "state")
            ?: throw AssertionError("the expanded adapter must retain its Home rail state")
        await("the first page-two attempt updates the existing footer to failure") {
            readField(expandedState, "failed") == true
                && expandedAdapterChanges.contains("changed:$HOME_ITEM_COUNT:1")
        }
        assertEquals("failure keeps exactly one expanded-grid status footer",
            HOME_ITEM_COUNT + 1, expandedAdapter.itemCount)
        assertEquals("the failed status still occupies the final grid row", 1,
            expandedAdapter.getItemViewType(HOME_ITEM_COUNT))
        assertEquals("failure changes the existing footer in place",
            listOf("changed:$HOME_ITEM_COUNT:1"), expandedAdapterChanges.toList())

        fixtureApi.pauseSecondHomePageRetry = true
        onMain { expandedList.scrollToPosition(HOME_ITEM_COUNT) }
        await("the failed expanded-grid footer exposes its Retry action") {
            findView(expandedList) {
                it is Button && it.text?.toString() == "Retry"
            } != null
        }
        val retryButton = findView(expandedList) {
            it is Button && it.text?.toString() == "Retry"
        } as? Button ?: throw AssertionError("the expanded-grid Retry action must be available")
        onMain { assertTrue("the failed Home page can be retried", retryButton.performClick()) }
        await("the provider must start the retry request") { fixtureApi.homeRequests.size == 3 }
        assertEquals("retry keeps exactly one expanded-grid loading footer",
            HOME_ITEM_COUNT + 1, expandedAdapter.itemCount)
        assertEquals("retry keeps the status row at the end of the grid", 1,
            expandedAdapter.getItemViewType(HOME_ITEM_COUNT))
        assertEquals("failure and retry each update the same footer once", 2,
            expandedAdapterChanges.count { it == "changed:$HOME_ITEM_COUNT:1" })

        onMain {
            (rail.layoutManager as? LinearLayoutManager
                ?: throw AssertionError("the RTL Home rail must keep its linear layout manager"))
                .scrollToPosition(HOME_ITEM_COUNT / 2)
        }
        await("the retry remains in flight while the RTL viewport moves away from its end") {
            onMainValue {
                val anchors = horizontalRailViewportAnchors(rail)
                anchors.isNotEmpty() && anchors.all { it.adapterPosition < HOME_ITEM_COUNT - 1 }
            }
        }
        val railViewportBeforeAppend = onMainValue { horizontalRailViewportAnchors(rail) }
        assertFalse("the target rail has visible item anchors before append",
            railViewportBeforeAppend.isEmpty())
        assertTrue("viewport preservation is measured away from the RTL continuation edge",
            railViewportBeforeAppend.all { it.adapterPosition < HOME_ITEM_COUNT - 1 })
        fixtureApi.releaseSecondHomePageRetry()
        await("the retry appends unique items and removes its loading footer") {
            rail.adapter?.itemCount == HOME_ITEM_COUNT + HOME_NEXT_PAGE_ITEM_COUNT
                && expandedAdapter.itemCount == HOME_ITEM_COUNT + HOME_NEXT_PAGE_ITEM_COUNT
                && expandedAdapterChanges.contains("removed:$HOME_ITEM_COUNT:1")
                && expandedAdapterChanges.contains(
                    "inserted:$HOME_ITEM_COUNT:$HOME_NEXT_PAGE_ITEM_COUNT")
        }
        assertEquals("expanded grid removes one footer before the page append",
            1, expandedAdapterChanges.count { it == "removed:$HOME_ITEM_COUNT:1" })
        assertEquals("expanded grid receives one precise page-two range insert",
            1, expandedAdapterChanges.count {
                it == "inserted:$HOME_ITEM_COUNT:$HOME_NEXT_PAGE_ITEM_COUNT"
            })
        assertEquals("failure, retry, and success reuse one expanded footer row",
            listOf("changed:$HOME_ITEM_COUNT:1", "changed:$HOME_ITEM_COUNT:1",
                "removed:$HOME_ITEM_COUNT:1",
                "inserted:$HOME_ITEM_COUNT:$HOME_NEXT_PAGE_ITEM_COUNT"),
            expandedAdapterChanges.toList())
        assertEquals("the expanded grid ends with page-two items and no footer",
            HOME_ITEM_COUNT + HOME_NEXT_PAGE_ITEM_COUNT, expandedAdapter.itemCount)
        assertSame("page-two append keeps the same vertical Home viewport",
            homeViewportBeforePagination, findTagged(shell!!, "route_page_scroll"))
        assertSame("page-two append keeps the target RecyclerView mounted",
            rail, findHomeRail(shell!!, LONG_SHELF_TITLE))
        assertSame("page-two append keeps the target adapter mounted",
            railAdapterBeforeAppend, rail.adapter)
        assertSame("page-two append keeps the sibling RecyclerView mounted",
            siblingRail, findHomeRail(shell!!, SHELF_TITLE))
        assertSame("page-two append keeps the sibling adapter mounted",
            siblingAdapterBeforeAppend, siblingRail.adapter)
        assertTrue("the Home route scroll host remains attached", homeScrollBeforeResult.isAttachedToWindow)
        assertTrue("the target rail remains attached", rail.isAttachedToWindow)
        assertTrue("the sibling rail remains attached", siblingRail.isAttachedToWindow)
        var railViewportAfterAppend = emptyList<RailViewportAnchor>()
        val viewportRestoreDeadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < viewportRestoreDeadline) {
            railViewportAfterAppend = onMainValue { horizontalRailViewportAnchors(rail) }
            if (railViewportAfterAppend == railViewportBeforeAppend) break
            SystemClock.sleep(50L)
        }
        val homeRailViewRegistered = onMainValue {
            ((readField(shell!!, "homeRailViews") as? Map<*, *>)?.values
                ?: emptyList<Any>()).any { it === rail }
        }
        assertEquals("appending preserves visible RTL item positions and screen bounds; "
                + "railRegistered=$homeRailViewRegistered, before=$railViewportBeforeAppend, "
                + "after=$railViewportAfterAppend, final=${rtlRailSnapshot()}",
            railViewportBeforeAppend, railViewportAfterAppend)
        onMain { rail.removeOnLayoutChangeListener(rtlRailBoundsListener) }
        assertEquals("the second page is observable as a precise append",
            HOME_ITEM_COUNT + HOME_NEXT_PAGE_ITEM_COUNT, rail.adapter?.itemCount)
        assertEquals("the user scroll starts one continuation and its explicit retry",
            listOf("1:$MAIN_PAGE_NAME", "2:$MAIN_PAGE_NAME", "2:$MAIN_PAGE_NAME"),
            fixtureApi.homeRequests.toList())
        val initialBatch = readField(shell!!, "homeProviderBatch")
        assertNotNull("Home must own a loaded provider batch", initialBatch)
        assertEquals("the provider receives one initial Home request and retries page two once",
            listOf("1:$MAIN_PAGE_NAME", "2:$MAIN_PAGE_NAME", "2:$MAIN_PAGE_NAME"),
            fixtureApi.homeRequests.toList())
        onMain {
            (readField(shell!!, "expandedHomeRailDialog") as? AlertDialog)?.dismiss()
        }
        await("the expanded grid closes before route navigation") {
            readField(shell!!, "expandedHomeRailDialog") == null
        }

        val routeCycles = InstrumentationRegistry.getArguments().getString("orbitRouteCycles", "1").toInt()
        require(routeCycles in 1..200)
        val routeBegin = SystemClock.elapsedRealtime()
        val pssBefore = android.os.Debug.getPss()
        var peakPss = pssBefore
        repeat(routeCycles) { cycle ->
            clickRoute("nav_SEARCH", ShellRoute.SEARCH)
            clickRoute("nav_LIBRARY", ShellRoute.LIBRARY)
            clickRoute("nav_HOME", ShellRoute.HOME)
            assertHomeFeedStillRetained(initialBatch)
            if ((cycle + 1) % 10 == 0 || cycle + 1 == routeCycles) {
                peakPss = maxOf(peakPss, android.os.Debug.getPss())
            }
        }
        Log.i("OrbitRouteEndurance", "cycles=$routeCycles elapsedMs=${SystemClock.elapsedRealtime()-routeBegin} pssBeforeKb=$pssBefore peakSampledPssKb=$peakPss pssAfterKb=${android.os.Debug.getPss()} requests=${fixtureApi.homeRequests.size}")

        // Exercise the ordinary stop/start path used when Orbit loses the foreground. onStop
        // clears pending UI callbacks, so onStart must refresh the retained batch snapshot.
        invokeLifecycle("onStop")
        invokeLifecycle("onStart")
        await("the retained feed must be visible again after Activity start") {
            findHomeText(shell!!, SHELF_TITLE) != null
        }
        assertHomeFeedStillRetained(initialBatch)

        // Match the player handoff branch: it preserves an open Details surface while Orbit
        // is stopped, then Home/Search/Library navigation happens after the player returns.
        onMain {
            setField(shell!!, "providerTitleDetailsOpen", true)
            setField(shell!!, "providerDetailsHandoffPending", true)
        }
        invokeLifecycle("onStop")
        invokeLifecycle("onStart")
        onMain {
            setField(shell!!, "providerTitleDetailsOpen", false)
            setField(shell!!, "providerDetailsHandoffPending", false)
        }
        clickRoute("nav_SEARCH", ShellRoute.SEARCH)
        clickRoute("nav_LIBRARY", ShellRoute.LIBRARY)
        clickRoute("nav_HOME", ShellRoute.HOME)
        assertHomeFeedStillRetained(initialBatch)

        val activityBeforeOrientationChange = shell!!
        val previousRequestedOrientation = activityBeforeOrientationChange.requestedOrientation
        val previousOrientation = activityBeforeOrientationChange.resources.configuration.orientation
        val expectedOrientation = if (previousOrientation == Configuration.ORIENTATION_LANDSCAPE) {
            Configuration.ORIENTATION_PORTRAIT
        } else {
            Configuration.ORIENTATION_LANDSCAPE
        }
        val requestedOrientation = if (expectedOrientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val previousRouteScroll = findTagged(activityBeforeOrientationChange, "route_page_scroll")
        val orientationViewport = previousRouteScroll as? RecyclerView
            ?: throw AssertionError("the current Home route viewport is a RecyclerView")
        val orientationAdapter = orientationViewport.adapter
            ?: throw AssertionError("the Home row adapter stays mounted before rotation")
        val orientationRows = readField(orientationAdapter, "rows") as? List<*>
            ?: throw AssertionError("the Home adapter exposes semantic rows before rotation")
        val anchorTitle = "$EXTRA_SHELF_PREFIX 5"
        val anchorPosition = orientationRows.indexOfFirst { row ->
            row != null && readField(row, "title") == anchorTitle
        }
        assertTrue("the provider-backed Home fixture exposes the anchor shelf", anchorPosition >= 0)
        onMain {
            (orientationViewport.layoutManager as LinearLayoutManager)
                .scrollToPositionWithOffset(anchorPosition, 0)
        }
        val anchorBeforeRotation = orientationAdapter.getItemId(anchorPosition) to 0
        await("the provider shelf becomes the first visible Home anchor") {
            verticalHomeAnchor(orientationViewport).rowId == anchorBeforeRotation.first
        }
        val orientationRail = findHomeRail(activityBeforeOrientationChange, anchorTitle)
            ?: throw AssertionError("the anchored provider shelf exposes its horizontal rail")
        val focusTarget = onMainValue {
            val holder = orientationRail.findViewHolderForAdapterPosition(0)
                ?: throw AssertionError("the first card in the anchored shelf is attached")
            findView(holder.itemView) { it.isFocusable && it.isClickable }
                ?: throw AssertionError("the anchored provider card is a focus target")
        }
        onMain { assertTrue("the anchored provider card receives focus", focusTarget.requestFocus()) }
        val focusTagBeforeRotation = focusTarget.tag as? String
            ?: throw AssertionError("the provider card has a stable focus tag")
        val anchorBefore = verticalHomeAnchor(orientationViewport)
        assertEquals("rotation starts with the selected provider shelf as its anchor",
            anchorBeforeRotation.first, anchorBefore.rowId)
        try {
            onMain { activityBeforeOrientationChange.requestedOrientation = requestedOrientation }
            await("orientation changes without recreating the shell Activity") {
                !activityBeforeOrientationChange.isDestroyed
                    && activityBeforeOrientationChange.resources.configuration.orientation == expectedOrientation
            }
            await("the shell remounts responsive route content for the new orientation") {
                val viewport = findTagged(
                    activityBeforeOrientationChange, "route_page_scroll") as? RecyclerView
                    ?: return@await false
                if (viewport === previousRouteScroll) return@await false
                val adapter = viewport.adapter ?: return@await false
                val rows = readField(adapter, "rows") as? List<*>
                    ?: return@await false
                rows.any { row -> row != null && readField(row, "title") == SHELF_TITLE }
            }
            assertFalse("orientation changes keep the existing Activity instance alive",
                activityBeforeOrientationChange.isDestroyed)
            assertSame("orientation changes retain the same Home provider batch", initialBatch,
                readField(activityBeforeOrientationChange, "homeProviderBatch"))
            val viewportAfterRotation = findTagged(
                activityBeforeOrientationChange, "route_page_scroll") as? RecyclerView
                ?: throw AssertionError("the responsive Home viewport remains a RecyclerView")
            var anchorRestoreDiagnostics = ""
            try {
                await("orientation changes restore the visible provider shelf anchor") {
                    onMainValue {
                        val layout = viewportAfterRotation.layoutManager as LinearLayoutManager
                        val position = layout.findFirstVisibleItemPosition()
                        val rows = readField(viewportAfterRotation.adapter!!, "rows") as List<*>
                        val row = rows.getOrNull(position)
                        val pendingFocus = readField(
                            activityBeforeOrientationChange, "pendingFocusTag") as? String
                        val focusRowPositions = rows.mapIndexedNotNull { index, candidate ->
                            if (candidate != null && pendingFocus != null
                                && pendingFocus.startsWith(readField(candidate, "focusPrefix") as String)) {
                                index
                            } else null
                        }
                        anchorRestoreDiagnostics = "visible=$position, " +
                            "rowKey=${row?.let { readField(it, "key") }}, " +
                            "savedKey=${readField(activityBeforeOrientationChange, "homeTopRowAnchorKey")}, " +
                            "pendingRestore=${readField(activityBeforeOrientationChange, "pendingTopLevelScrollRestore")}, " +
                            "pendingFocus=$pendingFocus focusRows=$focusRowPositions, " +
                            "rememberedFocus=${readField(readField(activityBeforeOrientationChange, "shellState")!!, "focusByRoute")}, " +
                            "railRow=${findViewOnUi(activityBeforeOrientationChange.window.decorView) { it.tag == focusTagBeforeRotation }}"
                        verticalHomeAnchor(viewportAfterRotation) == anchorBefore
                    }
                }
            } catch (failure: AssertionError) {
                throw AssertionError("${failure.message}; $anchorRestoreDiagnostics", failure)
            }
            val anchorAfterRotation = verticalHomeAnchor(viewportAfterRotation)
            val adapterAfterRotation = viewportAfterRotation.adapter
                ?: throw AssertionError("the responsive Home viewport retains its adapter")
            val rowsAfterRotation = readField(adapterAfterRotation, "rows") as? List<*>
                ?: throw AssertionError("the responsive Home adapter retains semantic rows")
            val restoredAnchorRow = rowsAfterRotation.firstOrNull { row ->
                row != null && readField(row, "stableId") == anchorAfterRotation.rowId
            }
            val restoredAnchorTitle = restoredAnchorRow?.let { readField(it, "title") }
            val focusDiagnostics = onMainValue {
                val state = readField(activityBeforeOrientationChange, "shellState")
                "focus=${activityBeforeOrientationChange.currentFocus?.tag}, " +
                    "pending=${readField(activityBeforeOrientationChange, "pendingFocusTag")}, " +
                    "remembered=${readField(state!!, "focusByRoute")}"
            }
            assertEquals("orientation changes restore the stable row and decorated offset; " +
                    "expectedTitle=$anchorTitle, actualTitle=$restoredAnchorTitle, $focusDiagnostics",
                anchorBefore, anchorAfterRotation)
            try {
                await("orientation changes restore the tagged provider card focus") {
                    onMainValue {
                        activityBeforeOrientationChange.currentFocus?.tag == focusTagBeforeRotation
                    }
                }
            } catch (failure: AssertionError) {
                val focusState = onMainValue {
                    val target = findViewOnUi(activityBeforeOrientationChange.window.decorView) {
                        it.tag == focusTagBeforeRotation
                    }
                    val state = readField(activityBeforeOrientationChange, "shellState")
                        ?: return@onMainValue "shellState=<missing>"
                    val route = readField(state, "route")
                    val viewport = findTagged(activityBeforeOrientationChange, "route_page_scroll")
                    "current=${activityBeforeOrientationChange.currentFocus?.tag}, " +
                        "pending=${readField(activityBeforeOrientationChange, "pendingFocusTag")}, " +
                        "remembered=${readField(state, "focusByRoute")}, route=$route, " +
                        "target=$target attached=${target?.isAttachedToWindow}, " +
                        "focusable=${target?.isFocusable}, enabled=${target?.isEnabled}, " +
                        "viewport=${viewport?.javaClass?.simpleName}"
                }
                throw AssertionError("${failure.message}; $focusState", failure)
            }
            assertEquals("orientation changes do not repeat Home requests", 3,
                fixtureApi.homeRequests.size)
        } finally {
            if (!activityBeforeOrientationChange.isDestroyed) {
                onMain {
                    activityBeforeOrientationChange.requestedOrientation = previousRequestedOrientation
                }
                await("the TV shell returns to its starting orientation after the check") {
                    !activityBeforeOrientationChange.isDestroyed
                        && (activityBeforeOrientationChange.resources.configuration.orientation
                            == previousOrientation)
                }
            }
        }

        invokeMetadataChanged("unrelated-profile")
        assertEquals("metadata for another profile does not reload this Home feed", 3,
            fixtureApi.homeRequests.size)

        // This fixture sends a notification without changing provider selection/configuration.
        // The optimized Home must retain the current feed rather than restart it.
        invokeMetadataChanged(profileId)
        await("the unchanged provider notification is processed") {
            readField(shell!!, "providerMetadataUiRefreshScheduled") == false
        }
        assertEquals("unchanged provider metadata does not restart Home", 3,
            fixtureApi.homeRequests.size)
        assertTrue("the unchanged notification preserves the existing Home batch",
            readField(shell!!, "homeProviderBatch") === initialBatch)

        scrollHomeShelfToTop(shell!!, LONG_SHELF_TITLE)
        val refreshedLongRail = findHomeRail(shell!!, LONG_SHELF_TITLE)
            ?: throw AssertionError("the refreshed long-shelf rail is attached")
        onMain {
            val layout = refreshedLongRail.layoutManager as? LinearLayoutManager
                ?: throw AssertionError("the refreshed Home rail keeps a linear layout manager")
            layout.scrollToPositionWithOffset(0, 0)
        }
        try {
            await("the refreshed long-shelf poster is attached before save checks") {
                onMainValue {
                    findViewOnUi(shell!!.window.decorView) {
                        it.tag is String && it.contentDescription?.toString()
                            ?.startsWith("$TITLE 0, from $PROVIDER_NAME") == true
                    } != null
                }
            }
        } catch (failure: AssertionError) {
            throw AssertionError("the refreshed long-shelf poster is not attached; "
                + mountedProviderPosterDiagnostics(shell!!), failure)
        }
        val savePoster = findView(shell!!.window.decorView) {
            it.tag is String && it.contentDescription?.toString()
                ?.startsWith("$TITLE 0, from $PROVIDER_NAME") == true
        } ?: throw AssertionError("the refreshed Home rail exposes its provider poster; "
                + mountedProviderPosterDiagnostics(shell!!))
        val savePosterTag = savePoster.tag as String
        assertTrue("the poster announces the hold-Select gesture to screen readers",
            savePoster.contentDescription?.toString()
                ?.contains("Hold Select to save with Save & organize") == true)
        val posterSaveAction = onMainValue {
            savePoster.createAccessibilityNodeInfo().actionList.firstOrNull {
                it.label?.toString() == "Save & organize"
            }
        }
        assertNotNull("screen readers can invoke Save & organize on the poster itself",
            posterSaveAction)
        onMain {
            assertTrue("the poster accessibility action opens Save & organize",
                savePoster.performAccessibilityAction(posterSaveAction!!.id, Bundle()))
        }
        await("the accessibility action shows Save & organize") {
            activeWindowHasExactText("Save & organize")
        }
        assertFalse("saving from the accessibility action does not open title details",
            readField(shell!!, "providerTitleDetailsOpen") as Boolean)
        assertTrue("Save & organize can be dismissed with Cancel",
            clickActiveWindowText("Cancel"))
        await("Cancel closes the save dialog") {
            !activeWindowHasExactText("Save & organize")
                && shell!!.currentFocus?.tag == savePosterTag
        }

        val selectDownTime = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(selectDownTime, selectDownTime,
            KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout() + 250L)
        instrumentation.sendKeySync(KeyEvent(selectDownTime, SystemClock.uptimeMillis(),
            KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        await("a held remote Select opens Save & organize") {
            activeWindowHasExactText("Save & organize")
        }
        assertFalse("held remote Select does not open title details",
            readField(shell!!, "providerTitleDetailsOpen") as Boolean)
        assertTrue("the remote long-press dialog can be canceled",
            clickActiveWindowText("Cancel"))
        await("canceling remote long-press save restores focus to the poster") {
            !activeWindowHasExactText("Save & organize")
                && shell!!.currentFocus?.tag == savePosterTag
        }

        onMain {
            assertTrue("holding Select on the Home poster opens Save & organize",
                savePoster.performLongClick())
        }
        await("the Home poster long-press shows Save & organize") {
            activeWindowHasExactText("Save & organize")
        }
        assertFalse("poster long-press does not also open title details",
            readField(shell!!, "providerTitleDetailsOpen") as Boolean)
        assertTrue("the poster long-press dialog can be canceled",
            clickActiveWindowText("Cancel"))
        await("canceling long-press save restores focus to the poster") {
            !activeWindowHasExactText("Save & organize")
                && shell!!.currentFocus?.tag == savePosterTag
        }

        val activity = shell ?: throw AssertionError("the isolated shell must remain open")
        setField(activity, "isTelevision", false)
        onMain { invokeRender(activity) }
        var settledPhoneSaveCue: View? = null
        await("phone Home binds an attached and enabled accessible save button") {
            onMainValue {
                val candidate = findViewOnUi(activity.window.decorView) {
                    it is Button && it.contentDescription?.toString()
                        ?.startsWith("Save or organize $TITLE 0") == true
                }
                if (candidate != null && candidate.isAttachedToWindow && candidate.isShown
                    && candidate.isLaidOut && candidate.isEnabled && !candidate.isLayoutRequested) {
                    val node = candidate.createAccessibilityNodeInfo()
                    if (node.isClickable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) {
                        settledPhoneSaveCue = candidate
                    }
                }
                settledPhoneSaveCue != null
            }
        }
        val phoneSaveCue = settledPhoneSaveCue
            ?: throw AssertionError("phone Home retains the poster save button")
        assertTrue("phone Home keeps its save button focusable", phoneSaveCue.isFocusable)
        assertTrue("phone Home keeps its save button clickable", phoneSaveCue.isClickable)
        assertTrue("phone Home keeps the save button in accessibility traversal",
            phoneSaveCue.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        val phoneSaveNode = onMainValue { phoneSaveCue.createAccessibilityNodeInfo() }
        assertTrue("phone Home exposes an accessibility click for the save button",
            phoneSaveNode.isClickable && phoneSaveNode.actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_CLICK
            })
        onMain { assertTrue("the phone save button opens Save & organize", phoneSaveCue.performClick()) }
        await("phone save button shows Save & organize") { activeWindowHasExactText("Save & organize") }
        assertTrue("phone save dialog can be canceled", clickActiveWindowText("Cancel"))
        await("phone save dialog closes") { !activeWindowHasExactText("Save & organize") }
    }

    @After
    fun rollbackFixtureAndRestorePreferences() {
        fixtureApi.releaseFirstHomePage()
        fixtureApi.releaseSecondHomePage()
        fixtureApi.releaseSecondHomePageRetry()
        fixtureApi.releaseSelectedHeroDetails()
        val activity = shell
        if (activity != null && !activity.isDestroyed) {
            onMain { activity.finish() }
            await("the fixture shell must finish before provider rollback") { activity.isDestroyed }
        }

        var cleanupFailure: Throwable? = null
        try {
            if (fixtureTransaction != null) {
                registry.blockPluginCalls(FIXTURE_PLUGIN_ID)
                assertTrue("fixture provider calls drain before rollback",
                    registry.pauseAndAwaitPluginCalls(FIXTURE_PLUGIN_ID, PROVIDER_DRAIN_TIMEOUT_MS))
                assertTrue("all provider work drains before rollback",
                    registry.awaitAllProviderWorkQuiesced(PROVIDER_DRAIN_TIMEOUT_MS))
                assertTrue("provider snapshots drain before rollback",
                    registry.awaitProviderSnapshotsQuiesced(PROVIDER_DRAIN_TIMEOUT_MS))
                if (runtime.isLoaded(FIXTURE_PLUGIN_ID)) {
                    assertTrue("the runtime releases its fixture handle",
                        runtime.deactivateIfClean(FIXTURE_PLUGIN_ID))
                } else {
                    fixtureTransaction!!.rollback()
                    registry.onPluginCleanupFinished(FIXTURE_PLUGIN_ID)
                }
                fixtureTransaction = null
            }
        } catch (error: Throwable) {
            cleanupFailure = error
        }

        try {
            fixtureMarker?.let { marker ->
                assertTrue("the exact marker file is removed", marker.delete() || !marker.exists())
                val directory = marker.parentFile
                assertTrue("the fixture marker directory is removed",
                    directory == null || directory.delete() || !directory.exists())
            }
            if (originalRuntimeProfileId != runtime.activeProfileId) {
                val failures = runtime.reconcileProfile(originalRuntimeProfileId, extensionManager)
                assertTrue("the original runtime profile is restored", failures.isEmpty())
            }
            if (fixtureExtensionWritten && extensionSnapshot != null) {
                restorePreferences(extensionSnapshot!!, extensionPreferences)
            }
            if (fixtureSelectionWritten && providerSnapshot != null) {
                restorePreferences(providerSnapshot!!, providerPreferences)
            }
            if (fixtureProfileWritten && profileSnapshot != null) {
                restorePreferences(profileSnapshot!!, profilePreferences)
            }
            heroArtworkFixture?.close()
            heroArtworkFixture = null
            assertFalse("the test never enables the CS3 canary", BuildConfig.CS3_CANARY_BUILD)
        } catch (error: Throwable) {
            val previous = cleanupFailure
            if (previous == null) cleanupFailure = error else previous.addSuppressed(error)
        }
        cleanupFailure?.let { throw AssertionError("Home retention fixture cleanup failed", it) }
    }

    private fun assertHomeFeedStillRetained(initialBatch: Any?) {
        await("Home returns with its provider shelf") {
            shellState(shell!!) == ShellRoute.HOME && findHomeText(shell!!, SHELF_TITLE) != null
        }
        assertSame("route changes retain the same provider batch", initialBatch,
            readField(shell!!, "homeProviderBatch"))
        assertEquals("route changes do not reload the selected provider after pagination", 3,
            fixtureApi.homeRequests.size)
    }

    private fun clickRoute(tag: String, expected: ShellRoute) {
        onMain {
            val routeButton = findTagged(shell!!, tag)
            assertNotNull("$tag remains available", routeButton)
            assertTrue("$tag accepts the route change", routeButton!!.performClick())
        }
        await("$expected route opens") { shellState(shell!!) == expected }
    }

    private fun invokeLifecycle(name: String) {
        val method = OrbitShellActivity::class.java.getDeclaredMethod(name)
        method.isAccessible = true
        onMain { method.invoke(shell!!) }
    }

    private fun invokeMetadataChanged(profileId: String) {
        val method = OrbitShellActivity::class.java.getDeclaredMethod(
            "onProviderMetadataChanged", String::class.java)
        method.isAccessible = true
        onMain { method.invoke(shell!!, profileId) }
    }

    private fun shellState(activity: OrbitShellActivity): ShellRoute {
        val state = readField(activity, "shellState") ?: throw AssertionError("shell state is missing")
        val route = state.javaClass.getMethod("getRoute").invoke(state)
        return route as ShellRoute
    }

    private fun invokeRender(activity: OrbitShellActivity) {
        OrbitShellActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }
            .invoke(activity)
    }

    private fun addFixtureExtensionGrant(profileId: String, pluginId: String) {
        val installedKey = "installed_plugins_json"
        val enabledKey = "profile_enabled_plugins_json"
        val installed = JSONArray(extensionPreferences.getString(installedKey, "[]"))
        for (index in 0 until installed.length()) {
            assertFalse("the fixture plugin ID must not collide with installed metadata",
                pluginId == installed.optJSONObject(index)?.optString("id"))
        }
        installed.put(JSONObject()
            .put("id", pluginId)
            .put("repositoryUrl", FIXTURE_REPOSITORY_URL)
            .put("name", PROVIDER_NAME)
            .put("internalName", PROVIDER_NAME)
            .put("hasMainPage", true)
            .put("version", 1L)
            .put("sha256", "0".repeat(64))
            .put("hashWasPublished", false)
            .put("pluginClassName", "fixture.HomeFeedRetentionNeverLoaded")
            .put("requiresResources", false)
            .put("fileName", "home-feed-retention-fixture.cs3")
            .put("activationError", JSONObject.NULL)
            .put("installedAt", 1L))

        val enabled = JSONObject(extensionPreferences.getString(enabledKey, "{}") ?: "{}")
        val profileIds = enabled.optJSONArray(profileId) ?: JSONArray()
        profileIds.put(pluginId)
        enabled.put(profileId, profileIds)
        assertTrue("fixture metadata and its disposable profile grant are stored",
            extensionPreferences.edit()
                .putString(installedKey, installed.toString())
                .putString(enabledKey, enabled.toString())
                .commit())
        assertNotNull("the metadata-only provider appears installed",
            extensionManager.getInstalledPlugin(pluginId))
        assertTrue("the fixture provider is enabled for its disposable profile",
            extensionManager.isEnabledForProfile(profileId, pluginId))
    }

    private fun seedLoadedPluginHandle(
        plugin: BasePlugin,
        markerFile: File,
        transaction: OrbitCs3HostServices.LoadTransaction,
        pluginId: String,
    ) {
        val loadedType = Class.forName("com.auras.orbit.extensions.CS3PluginRuntime\$LoadedPlugin")
        val constructor = loadedType.getDeclaredConstructor(
            Any::class.java,
            dalvik.system.PathClassLoader::class.java,
            File::class.java,
            OrbitCs3HostServices.LoadTransaction::class.java,
            android.content.res.AssetManager::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val loaded = constructor.newInstance(plugin, null, markerFile, transaction, null, pluginId)
        @Suppress("UNCHECKED_CAST")
        val loadedPlugins = CS3PluginRuntime::class.java.getDeclaredField("loadedPlugins")
            .apply { isAccessible = true }.get(runtime) as MutableMap<String, Any>
        loadedPlugins[pluginId] = loaded
    }

    private fun snapshotPreferences(name: String, preferences: SharedPreferences): PreferenceSnapshot {
        val file = preferencesFile(name)
        return PreferenceSnapshot(name, preferences.all.mapValues { (_, value) ->
            if (value is Set<*>) value.toSet() else value
        }, file.isFile, file.takeIf { it.isFile }?.readBytes())
    }

    private fun restorePreferences(snapshot: PreferenceSnapshot, preferences: SharedPreferences) {
        val editor = preferences.edit().clear()
        for ((key, value) in snapshot.values) when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Float -> editor.putFloat(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            else -> throw AssertionError("unsupported preference type ${value?.javaClass?.name} for $key")
        }
        assertTrue("${snapshot.name} preferences restore synchronously", editor.commit())
        val file = preferencesFile(snapshot.name)
        if (snapshot.existed) {
            FileOutputStream(file, false).use { output ->
                output.write(snapshot.bytes!!)
                output.flush()
                output.fd.sync()
            }
        } else {
            assertTrue("a fixture-created preference file is removed",
                target.deleteSharedPreferences(snapshot.name))
        }
    }

    private fun preferencesFile(name: String) =
        File(target.applicationInfo.dataDir, "shared_prefs/$name.xml")

    private fun readField(instance: Any, name: String): Any? {
        var type: Class<*>? = instance.javaClass
        while (type != null) {
            try {
                return type.getDeclaredField(name).apply { isAccessible = true }.get(instance)
            } catch (_: NoSuchFieldException) {
                type = type.superclass
            }
        }
        throw NoSuchFieldException(name)
    }

    @Suppress("UNCHECKED_CAST")
    private fun mutableListField(instance: Any, name: String): MutableList<Any?> =
        readField(instance, name) as MutableList<Any?>

    @Suppress("UNCHECKED_CAST")
    private fun mutableMapField(instance: Any, name: String): MutableMap<Any?, Any?> =
        readField(instance, name) as MutableMap<Any?, Any?>

    private fun setField(instance: Any, name: String, value: Any?) {
        var type: Class<*>? = instance.javaClass
        while (type != null) {
            try {
                type.getDeclaredField(name).apply { isAccessible = true }.set(instance, value)
                return
            } catch (_: NoSuchFieldException) {
                type = type.superclass
            }
        }
        throw NoSuchFieldException(name)
    }

    private fun findTagged(activity: OrbitShellActivity, tag: String): View? = onUiValue {
        findView(activity.window.decorView) { it.tag == tag }
    }

    private fun homeRailFocusDiagnostics(
        activity: OrbitShellActivity,
        rail: RecyclerView,
        target: View,
    ): String = onUiValue {
        val item = rail.findContainingItemView(target)
        val focused = activity.currentFocus
        "rail(attached=${rail.isAttachedToWindow}, shown=${rail.isShown}, " +
            "windowFocus=${rail.hasWindowFocus()}, size=${rail.width}x${rail.height}), " +
            "touchMode=${activity.window.decorView.isInTouchMode}, " +
            "target(attached=${target.isAttachedToWindow}, shown=${target.isShown}, " +
            "focusable=${target.isFocusable}, focusableInTouchMode=${target.isFocusableInTouchMode}, " +
            "enabled=${target.isEnabled}, " +
            "size=${target.width}x${target.height}, itemPosition=" +
            "${if (item == null) RecyclerView.NO_POSITION else rail.getChildAdapterPosition(item)}), " +
            "currentFocusTag=${focused?.tag}"
    }

    private fun awaitHomeRailFocusReady(
        activity: OrbitShellActivity,
        rail: RecyclerView,
        target: View,
        expectedAdapterPosition: Int,
        message: String,
    ) {
        try {
            await(message) {
                onMainValue {
                    val item = rail.findContainingItemView(target) ?: return@onMainValue false
                    rail.isAttachedToWindow && rail.isShown && rail.hasWindowFocus()
                        && target.isAttachedToWindow && target.isShown
                        && target.isFocusable && target.isEnabled
                        && target.width > 0 && target.height > 0
                        && rail.getChildAdapterPosition(item) == expectedAdapterPosition
                }
            }
        } catch (failure: AssertionError) {
            throw AssertionError("$message: ${homeRailFocusDiagnostics(activity, rail, target)}", failure)
        }
    }

    private fun findText(activity: OrbitShellActivity, text: String): TextView? = onUiValue {
        findView(activity.window.decorView) {
            it is TextView && it.text?.toString() == text
        } as? TextView
    }

    private fun countText(activity: OrbitShellActivity, expected: String): Int = onUiValue {
        var matches = 0
        fun count(view: View) {
            if (view is TextView && view.text?.toString() == expected) matches++
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                count(view.getChildAt(index))
            }
        }
        count(activity.window.decorView)
        matches
    }

    private fun activeWindowHasExactText(expectedText: String): Boolean {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return false
        return root.findAccessibilityNodeInfosByText(expectedText).any { node ->
            node.text?.toString() == expectedText
                || node.contentDescription?.toString() == expectedText
        }
    }

    private fun clickActiveWindowText(expectedText: String): Boolean {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return false
        val target = root.findAccessibilityNodeInfosByText(expectedText).firstOrNull { node ->
            node.text?.toString()?.equals(expectedText, ignoreCase = true) == true
                || node.contentDescription?.toString()
                    ?.equals(expectedText, ignoreCase = true) == true
        } ?: return false
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun activeWindowTextDiagnostics(expectedText: String): String {
        val root = instrumentation.uiAutomation.rootInActiveWindow
            ?: return "no active accessibility window"
        val matches = root.findAccessibilityNodeInfosByText(expectedText)
        return "root=$root; matches=${matches.joinToString { it.toString() }}"
    }

    private fun fixtureArtworkColor(image: ImageView): Int? = onUiValue {
        val bitmap = (image.drawable as? BitmapDrawable)?.bitmap ?: return@onUiValue null
        if (bitmap.width <= 0 || bitmap.height <= 0) return@onUiValue null
        bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    }

    private fun fixtureArtworkFixtureRequestCount(path: String): Int =
        heroArtworkFixture?.requestCount(path) ?: 0

    private fun findView(root: View, predicate: (View) -> Boolean): View? = onUiValue {
        findViewOnUi(root, predicate)
    }

    private fun findViewOnUi(root: View, predicate: (View) -> Boolean): View? {
        if (predicate(root)) return root
        if (root is ViewGroup) for (index in 0 until root.childCount) {
            // RecyclerView can detach a child after childCount is read while the UI updates.
            val child = root.getChildAt(index)
            if (child != null) findViewOnUi(child, predicate)?.let { return it }
        }
        return null
    }

    private fun mountedProviderPosterDiagnostics(activity: OrbitShellActivity): String = onUiValue {
        val labels = ArrayList<String>()
        val viewport = findTagged(activity, "route_page_scroll") as? RecyclerView
        val viewportDetails = if (viewport == null) "<no Home viewport>" else {
            val layout = viewport.layoutManager as? LinearLayoutManager
            val adapter = viewport.adapter
            val rows = if (adapter == null) emptyList<Any?>()
                else readField(adapter, "rows") as? List<*> ?: emptyList<Any?>()
            val row = rows.firstOrNull { it != null
                && readField(it, "title") == LONG_SHELF_TITLE }
            val state = if (row == null) null else readField(row, "railState")
            val items = if (state == null) emptyList<Any?>()
                else readField(state, "items") as? List<*> ?: emptyList<Any?>()
            "visible=${layout?.findFirstVisibleItemPosition()}..${layout?.findLastVisibleItemPosition()}, " +
                "longRowIndex=${rows.indexOf(row)}, longRow=$row, " +
                "longItems=${items.size}, loading=${state?.let { readField(it, "loading") }}, " +
                "failed=${state?.let { readField(it, "failed") }}"
        }
        fun inspect(view: View) {
            val description = view.contentDescription?.toString()
            val tag = view.tag?.toString()
            if ((description?.contains(TITLE) == true)
                || (tag?.startsWith("home_provider_") == true)) {
                labels.add("tag=$tag, description=$description, shown=${view.isShown}, "
                    + "attached=${view.isAttachedToWindow}")
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                inspect(view.getChildAt(index))
            }
        }
        inspect(activity.window.decorView)
        "route=${shellState(activity)}, television=${readField(activity, "isTelevision")}, " +
            "viewport=$viewportDetails, posters=$labels"
    }

    private fun await(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(50L)
        }
        assertTrue(message, predicate())
    }

    private fun awaitNextAnimationFrame(view: View) {
        val frameLatch = CountDownLatch(1)
        onMain {
            view.postOnAnimation {
                view.postOnAnimation { frameLatch.countDown() }
            }
        }
        assertTrue("the attached Home view advances through two animation frames",
            frameLatch.await(3, TimeUnit.SECONDS))
    }

    private fun onMain(action: () -> Unit) {
        instrumentation.runOnMainSync(action)
    }

    private fun <T> onUiValue(action: () -> T): T =
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            action()
        } else {
            onMainValue(action)
        }

    private fun <T> onMainValue(action: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = action() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun scrollHomeShelfIntoView(activity: OrbitShellActivity, sectionTitle: String) {
        if (findText(activity, sectionTitle) != null) return
        val action: () -> Unit = action@{
            val viewport = findTagged(activity, "route_page_scroll") as? RecyclerView ?: return@action
            val adapter = viewport.adapter ?: return@action
            val rows = readField(adapter, "rows") as? List<*> ?: return@action
            val position = rows.indexOfFirst { row ->
                row != null && readField(row, "title") == sectionTitle
            }
            if (position >= 0) viewport.scrollToPosition(position)
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            action()
        } else {
            onMain(action)
            await("the Home shelf row attaches after programmatic positioning") {
                onMainValue { findText(activity, sectionTitle) != null }
            }
        }
    }

    private fun scrollHomeShelfToTop(activity: OrbitShellActivity, sectionTitle: String) {
        val viewport = findTagged(activity, "route_page_scroll") as? RecyclerView
            ?: throw AssertionError("the Home viewport must be a vertical RecyclerView")
        val adapter = viewport.adapter
            ?: throw AssertionError("the Home viewport must expose its row adapter")
        val rows = readField(adapter, "rows") as? List<*>
            ?: throw AssertionError("the Home viewport must expose semantic rows")
        val position = rows.indexOfFirst { row ->
            row != null && readField(row, "title") == sectionTitle
        }
        assertTrue("the refreshed Home rows include $sectionTitle", position >= 0)
        onMain {
            val layout = viewport.layoutManager as? LinearLayoutManager
                ?: throw AssertionError("the Home viewport keeps a linear layout manager")
            layout.scrollToPositionWithOffset(position, 0)
        }
        await("$sectionTitle attaches at the top of the Home viewport") {
            onMainValue {
                val heading = findText(activity, sectionTitle) ?: return@onMainValue false
                heading.isAttachedToWindow && heading.isShown
                    && viewport.findContainingViewHolder(heading) != null
            }
        }
    }

    private fun findHomeText(activity: OrbitShellActivity, sectionTitle: String): TextView? {
        findText(activity, sectionTitle)?.let { return it }
        scrollHomeShelfIntoView(activity, sectionTitle)
        return findText(activity, sectionTitle)
    }

    private data class VerticalHomeAnchor(val rowId: Long, val decoratedTopOffset: Int)

    private fun verticalHomeAnchor(viewport: RecyclerView): VerticalHomeAnchor = onUiValue {
        val layout = viewport.layoutManager as? LinearLayoutManager
            ?: throw AssertionError("the Home viewport keeps a linear layout manager")
        val position = layout.findFirstVisibleItemPosition()
        val child = layout.findViewByPosition(position)
            ?: throw AssertionError("the top Home row remains attached")
        VerticalHomeAnchor(viewport.adapter!!.getItemId(position),
            layout.getDecoratedTop(child) - viewport.paddingTop)
    }

    private fun findHomeRailAttached(activity: OrbitShellActivity, sectionTitle: String): RecyclerView? {
        val heading = findView(activity.window.decorView) {
            it is TextView && it.text?.toString() == sectionTitle
        } as? TextView ?: return null
        var parent = heading.parent
        while (parent is View) {
            val rail = findView(parent) {
                it is RecyclerView && it.tag is String
                    && (it.tag as String).startsWith("provider_rail_view_")
            } as? RecyclerView
            if (rail != null) return rail
            parent = parent.parent
        }
        return null
    }

    private fun findHomeRail(activity: OrbitShellActivity, sectionTitle: String): RecyclerView? {
        onUiValue { findHomeRailAttached(activity, sectionTitle) }?.let { return it }
        scrollHomeShelfIntoView(activity, sectionTitle)
        return onUiValue { findHomeRailAttached(activity, sectionTitle) }
    }

    private fun findHomeViewAllAttached(activity: OrbitShellActivity, sectionTitle: String): View? {
        val heading = findView(activity.window.decorView) {
            it is TextView && it.text?.toString() == sectionTitle
        } as? TextView ?: return null
        var parent = heading.parent
        while (parent is View) {
            val action = findView(parent) {
                (it.tag as? String)?.startsWith("home_view_all_") == true
            }
            if (action != null) return action
            parent = parent.parent
        }
        return null
    }

    private fun findHomeViewAllButton(activity: OrbitShellActivity, sectionTitle: String): View? {
        onUiValue { findHomeViewAllAttached(activity, sectionTitle) }?.let { return it }
        scrollHomeShelfIntoView(activity, sectionTitle)
        return onUiValue { findHomeViewAllAttached(activity, sectionTitle) }
    }

    private data class RailViewportAnchor(
        val adapterPosition: Int,
        val leftOnScreen: Int,
        val rightOnScreen: Int,
    )

    private fun horizontalRailViewportAnchors(rail: RecyclerView): List<RailViewportAnchor> {
        val layoutManager = rail.layoutManager as? LinearLayoutManager ?: return emptyList()
        val first = layoutManager.findFirstVisibleItemPosition()
        val last = layoutManager.findLastVisibleItemPosition()
        if (first < 0 || last < 0) return emptyList()
        return listOf(first, last).distinct().mapNotNull { position ->
            val child = layoutManager.findViewByPosition(position) ?: return@mapNotNull null
            val location = IntArray(2)
            child.getLocationOnScreen(location)
            RailViewportAnchor(position, location[0], location[0] + child.width)
        }
    }

    private fun homeFeedDiagnostics(activity: OrbitShellActivity): String = onMainValue {
        fun field(instance: Any?, name: String): Any? = try {
            if (instance == null) "<no instance>" else readField(instance, name)
        } catch (error: Throwable) {
            "<${error.javaClass.simpleName}: ${error.message}>"
        }

        fun outcomes(value: Any?): String {
            val entries = value as? List<*> ?: return value?.toString() ?: "<null>"
            return entries.joinToString(prefix = "[", postfix = "]") { outcome ->
                val provider = field(outcome, "provider")
                val providerId = field(provider, "id")
                "{id=$providerId, status=${field(outcome, "status")}, message=${field(outcome, "message")}}"
            }
        }

        fun rendered(value: Any?): String {
            val entries = value as? Map<*, *> ?: return value?.toString() ?: "<null>"
            return entries.entries.joinToString(prefix = "{", postfix = "}") { entry ->
                val outcome = entry.value
                "${entry.key}={status=${field(outcome, "status")}, message=${field(outcome, "message")}}"
            }
        }

        fun descendantTexts(root: View): String {
            val labels = ArrayList<String>()
            fun collect(view: View) {
                if (view is TextView) view.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let(labels::add)
                if (view is ViewGroup) for (index in 0 until view.childCount) {
                    collect(view.getChildAt(index))
                }
            }
            collect(root)
            return labels.take(20).joinToString(" | ")
        }

        val hosts = field(activity, "homeProviderFeedHosts") as? Map<*, *>
        val hostDetails = hosts?.entries?.joinToString(prefix = "[", postfix = "]") { entry ->
            val host = entry.value as? View
            val tag = host?.tag as? String
            val mounted = tag?.let { findTagged(activity, it) }
            "{id=${entry.key}, attached=${host?.isAttachedToWindow}, " +
                "tagMatchesMounted=${host != null && host === mounted}, " +
                "text=${host?.let(::descendantTexts) ?: "<no host>"}}"
        } ?: "<no host map>"
        val feedsHost = field(activity, "homeProviderFeedsHost") as? View
        val feedsHostTag = feedsHost?.tag as? String
        val feedsHostMounted = feedsHostTag?.let { findTagged(activity, it) }
        val shellState = field(activity, "shellState")
        val route = try {
            shellState?.javaClass?.getMethod("getRoute")?.invoke(shellState)
        } catch (error: Throwable) {
            "<${error.javaClass.simpleName}: ${error.message}>"
        }
        val selectedKey = try {
            OrbitShellActivity::class.java.getDeclaredMethod(
                "selectedHomeProviderBatchKey", String::class.java).apply { isAccessible = true }
                .invoke(activity, fixtureProfileId)
        } catch (error: Throwable) {
            "<${error.javaClass.simpleName}: ${error.message}>"
        }
        listOf(
            "requests=${fixtureApi.homeRequests.toList()}",
            "outcomes=${outcomes(field(activity, "homeProviderOutcomes"))}",
            "profileConfirmed=${field(activity, "profileConfirmed")}",
            "route=$route",
            "providerTitleDetailsOpen=${field(activity, "providerTitleDetailsOpen")}",
            "batchGeneration=${field(activity, "homeProviderBatchGeneration")}",
            "batchKey=${field(activity, "homeProviderBatchKey")}",
            "selectedHomeBatchKey=$selectedKey",
            "feedsHostAttached=${feedsHost?.isAttachedToWindow}, " +
                "feedsHostTagMatchesMounted=${feedsHost != null && feedsHost === feedsHostMounted}",
            "providerHosts=$hostDetails",
            "rendered=${rendered(field(activity, "homeProviderRenderedOutcomes"))}",
        ).joinToString("; ")
    }

    private data class PreferenceSnapshot(
        val name: String,
        val values: Map<String, Any?>,
        val existed: Boolean,
        val bytes: ByteArray?,
    )

    private class RetentionMainApi : MainAPI() {
        val homeRequests = CopyOnWriteArrayList<String>()
        val detailsRequests = CopyOnWriteArrayList<String>()
        private val firstHomePageGate = CountDownLatch(1)
        private val secondHomePageGate = CountDownLatch(1)
        private val secondHomePageRetryGate = CountDownLatch(1)
        private val selectedHeroDetailsGate = CountDownLatch(1)
        private val secondHomePageAttempts = AtomicInteger()
        val firstHomePageReleasedAtMs = AtomicLong(0L)
        val selectedHeroDetailsStartedAtMs = AtomicLong(0L)
        val selectedHeroDetailsReleasedAtMs = AtomicLong(0L)
        val selectedHeroDetailsCompletedAtMs = AtomicLong(0L)
        @Volatile var heroBackgroundUrl = HERO_BACKGROUND_URL
        @Volatile var heroLogoUrl = ""
        @Volatile var railPosterUrls: List<String> = emptyList()
        @Volatile var additionalHomeShelfCount: Int = 0
        @Volatile var lastReturnedHomeSectionCount: Int = 0
        @Volatile var firstHomePageHasNext = false
        @Volatile var failFirstSecondHomePage = true
        @Volatile var pauseFirstHomePage = false
        @Volatile var pauseSecondHomePage = false
        @Volatile var pauseSecondHomePageRetry = false
        @Volatile var pauseSelectedHeroDetails = false
        @Volatile var metaSecondPageDelayMs = 0L
        @Volatile var metaDuplicateSecondPage = false
        @Volatile var metaExtraDescriptors = 0
        @Volatile var metaVerticalDelayMs = 0L

        fun releaseFirstHomePage() {
            firstHomePageReleasedAtMs.compareAndSet(0L, SystemClock.elapsedRealtime())
            firstHomePageGate.countDown()
        }
        fun releaseSecondHomePage() { secondHomePageGate.countDown() }
        fun releaseSecondHomePageRetry() { secondHomePageRetryGate.countDown() }
        fun releaseSelectedHeroDetails() {
            selectedHeroDetailsReleasedAtMs.compareAndSet(0L, SystemClock.elapsedRealtime())
            selectedHeroDetailsGate.countDown()
        }

        override fun getName(): String = PROVIDER_NAME
        override fun getMainUrl(): String = FIXTURE_PROVIDER_URL
        override fun getSupportedTypes(): Set<TvType> = setOf(TvType.Movie)
        override fun getHasMainPage(): Boolean = true
        override fun getMainPage(): List<MainPageData> =
            listOf(MainPageData(MAIN_PAGE_NAME, "home-retention-feed", true)) +
                (0 until metaExtraDescriptors).map { MainPageData("Buffer catalog $it", "buffer-$it", true) }

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
            homeRequests.add("$page:${request.name}")
            if (request.name.startsWith("Buffer catalog ")) {
                if (metaVerticalDelayMs > 0) SystemClock.sleep(metaVerticalDelayMs)
                val index = request.name.substringAfterLast(" ")
                val item = MovieSearchResponse("Buffer title $index", "$FIXTURE_TITLE_URL/buffer-$index",
                    PROVIDER_NAME, TvType.Movie, null, 2026, null, null, emptyMap(), null)
                return HomePageResponse(listOf(HomePageList("Buffer shelf $index", listOf(item), true)), false)
            }
            val pageTwoAttempt = if (page == 2) secondHomePageAttempts.incrementAndGet() else 0
            if (page == 1 && pauseFirstHomePage) {
                check(firstHomePageGate.await(30, TimeUnit.SECONDS)) {
                    "the fixture's initial Home page was not released"
                }
            }
            if (pageTwoAttempt == 1 && pauseSecondHomePage) {
                check(secondHomePageGate.await(30, TimeUnit.SECONDS)) {
                    "the fixture's second Home page was not released"
                }
            }
            if (pageTwoAttempt > 1 && pauseSecondHomePageRetry) {
                check(secondHomePageRetryGate.await(30, TimeUnit.SECONDS)) {
                    "the fixture's Home page retry was not released"
                }
            }
            if (pageTwoAttempt == 1 && failFirstSecondHomePage) {
                throw IllegalStateException("fixture page-two failure before retry")
            }
            if (page == 2 && metaSecondPageDelayMs > 0) {
                SystemClock.sleep(metaSecondPageDelayMs)
            }
            val duplicate = page == 2 && metaDuplicateSecondPage
            val shortPageSuffix = if (page == 1 || duplicate) "" else " Page $page"
            val shortPageUrl = if (page == 1 || duplicate) "$FIXTURE_TITLE_URL/short"
                else "$FIXTURE_TITLE_URL/short-$page"
            val shortItem = MovieSearchResponse(
                "$TITLE Short$shortPageSuffix", shortPageUrl, PROVIDER_NAME, TvType.Movie,
                "https://images.fixture.invalid/hero-poster.jpg", null, null, null, emptyMap(), null,
            )
            val itemStart = if (page == 1) 0 else HOME_ITEM_COUNT
            val itemCount = if (page == 1) HOME_ITEM_COUNT else HOME_NEXT_PAGE_ITEM_COUNT
            val items = (0 until itemCount).map { offset ->
                val index = itemStart + offset
                MovieSearchResponse(
                    "$TITLE $index", "$FIXTURE_TITLE_URL/$index", PROVIDER_NAME, TvType.Movie,
                    railPosterUrls.getOrNull(index), 2026, null, null, emptyMap(), null,
                )
            }
            val sections = ArrayList<HomePageList>()
            sections.add(HomePageList(SHELF_TITLE, listOf(shortItem), true))
            if (metaExtraDescriptors == 0) sections.add(HomePageList(LONG_SHELF_TITLE, items, true))
            for (index in 0 until additionalHomeShelfCount) {
                val extra = MovieSearchResponse(
                    "$TITLE Extra $index", "$FIXTURE_TITLE_URL/extra-$index",
                    PROVIDER_NAME, TvType.Movie, null, null, null, null, emptyMap(), null,
                )
                sections.add(HomePageList("$EXTRA_SHELF_PREFIX $index", listOf(extra), true))
            }
            lastReturnedHomeSectionCount = sections.size
            return HomePageResponse(sections, (page == 1 && firstHomePageHasNext) || duplicate)
        }

        override suspend fun load(url: String): LoadResponse? {
            detailsRequests.add(url)
            if (pauseSelectedHeroDetails && url == "$FIXTURE_TITLE_URL/short") {
                selectedHeroDetailsStartedAtMs.compareAndSet(0L, SystemClock.elapsedRealtime())
                check(selectedHeroDetailsGate.await(30, TimeUnit.SECONDS)) {
                    "the selected hero details request was not released"
                }
                selectedHeroDetailsCompletedAtMs.set(SystemClock.elapsedRealtime())
            }
            return MovieLoadResponse(
                "$TITLE Short", url, PROVIDER_NAME, TvType.Movie, url,
                "https://images.fixture.invalid/poster.jpg", HERO_DETAILS_YEAR,
                HERO_DETAILS_OVERVIEW, null,
                emptyList(), HERO_DETAILS_RUNTIME_MINUTES, emptyList(), emptyList(), emptyList(), false,
                emptyMap(), emptyMap(), heroBackgroundUrl, heroLogoUrl, null, url,
            )
        }
    }

    /** Small test-only image server; no external image service or network timing is involved. */
    private class HeroArtworkFixtureServer : Closeable {
        private val images = LinkedHashMap<String, ByteArray>().apply {
            put("/hero-background.png", solidPng(80, 45, Color.BLUE))
            put("/hero-logo.png", solidPng(80, 20, Color.WHITE))
            for (index in 0 until HOME_ITEM_COUNT) {
                val color = when (index) {
                    0 -> Color.RED
                    1 -> Color.GREEN
                    else -> Color.rgb(
                        24 + (index * 29) % 208,
                        24 + (index * 47) % 208,
                        24 + (index * 71) % 208,
                    )
                }
            put("/rail-poster-$index.png", solidPng(496, 972, color))
            }
        }
        private val socket = ServerSocket(0, 4,
            InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        private val requests = CopyOnWriteArrayList<String>()
        @Volatile private var closed = false
        private val thread = Thread(::serve, "orbit-home-hero-artwork-fixture").apply {
            isDaemon = true
        }

        init {
            socket.soTimeout = 500
            thread.start()
        }

        fun url(path: String): String {
            require(images.containsKey(path))
            return "http://127.0.0.1:${socket.localPort}$path"
        }

        fun missingUrl(): String = "http://127.0.0.1:${socket.localPort}/missing-catalog.png"

        fun hasServed(path: String): Boolean = requests.contains(path)

        fun requestCount(path: String): Int = requests.count { it == path }

        override fun close() {
            closed = true
            try {
                socket.close()
            } catch (_: Exception) { }
            try {
                thread.join(1_000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        private fun serve() {
            while (!closed) {
                try {
                    socket.accept().use { client ->
                        client.soTimeout = 3_000
                        val reader = BufferedReader(InputStreamReader(
                            client.getInputStream(), StandardCharsets.US_ASCII))
                        val request = reader.readLine()?.split(' ')
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val path = request?.getOrNull(1).orEmpty()
                        val body = images[path]
                        requests.add(path)
                        val status = if (body == null) "404 Not Found" else "200 OK"
                        val output = client.getOutputStream()
                        output.write(("HTTP/1.1 $status\r\n"
                            + "Content-Type: image/png\r\n"
                            + "Content-Length: ${body?.size ?: 0}\r\n"
                            + "Connection: close\r\n\r\n").toByteArray(StandardCharsets.US_ASCII))
                        if (body != null) output.write(body)
                        output.flush()
                    }
                } catch (_: SocketTimeoutException) {
                    // Poll the close flag so fixture cleanup does not wait on accept().
                } catch (_: SocketException) {
                    if (!closed) throw AssertionError("hero artwork fixture socket failed")
                } catch (error: Throwable) {
                    if (!closed) throw AssertionError("hero artwork fixture failed", error)
                }
            }
        }

        private fun solidPng(width: Int, height: Int, color: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            return try {
                ByteArrayOutputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        "the tiny hero artwork fixture must encode"
                    }
                    output.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private val fixtureApi = RetentionMainApi()

    companion object {
        private const val FIXTURE_PLUGIN_ID = "orbit-home-feed-route-retention-fixture"
        private const val PROVIDER_ID_PREFIX = "cs3:"
        private const val FIXTURE_DIRECTORY_NAME = "home-feed-route-retention-fixture"
        private const val PROVIDER_NAME = "Home Retention Fixture"
        private const val FIXTURE_REPOSITORY_URL = "https://example.invalid/home-retention-repository.json"
        private const val FIXTURE_PROVIDER_URL = "https://home-retention.example"
        private const val FIXTURE_TITLE_URL = "https://home-retention.example/title"
        private const val MAIN_PAGE_NAME = "Home Retention"
        private const val SHELF_TITLE = "Retained Route Shelf"
        private const val LONG_SHELF_TITLE = "Retained Long Route Shelf"
        private const val EXTRA_SHELF_PREFIX = "Virtualized Fixture Shelf"
        private const val EXTRA_HOME_SHELF_COUNT = 18
        private const val TITLE = "Retained Provider Title"
        private const val HERO_BACKGROUND_URL = "https://images.fixture.invalid/hero-background.jpg"
        private const val CONTROLLED_HERO_DETAILS_DELAY_MS = 750L
        private const val HERO_DETAILS_YEAR = 2019
        private const val HERO_DETAILS_RUNTIME_MINUTES = 42
        private const val HERO_DETAILS_OVERVIEW = "Controlled provider synopsis for timing."
        private const val HOME_ITEM_COUNT = 32
        private const val HOME_NEXT_PAGE_ITEM_COUNT = 3
        private const val EXTENSION_PREFERENCES = "orbit_cloudstream_extensions_v1"
        private const val PROVIDER_PREFERENCES = "orbit_provider_selection_v1"
        private const val PROFILE_PREFERENCES = "orbit_shell_local_profiles_v1"
        private const val PROVIDER_DRAIN_TIMEOUT_MS = 5_000L
    }
}
