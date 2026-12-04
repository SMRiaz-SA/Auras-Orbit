package com.auras.orbit.providers

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
        assertEquals("the Home retention fixture must use the isolated queueRender app",
            "com.auras.orbit.queuerender", target.packageName)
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
    fun nonScrollableHomeRailLoadsNextPageOnDpadRightAndKeepsFocus() {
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

        await("the fixture provider must start its initial Home request") {
            fixtureApi.homeRequests.size == 1
        }
        await("the one-item Home shelf must be mounted") {
            findText(shell!!, SHELF_TITLE) != null
                && findHomeRail(shell!!, SHELF_TITLE)?.adapter?.itemCount == 1
        }
        val rail = findHomeRail(shell!!, SHELF_TITLE)
            ?: throw AssertionError("the one-item provider Home rail must be mounted")
        onMain {
            rail.layoutDirection = View.LAYOUT_DIRECTION_LTR
            rail.requestLayout()
        }
        instrumentation.waitForIdleSync()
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
        onMain {
            assertTrue("the first Home card can receive remote focus", firstCard.requestFocus())
        }
        val homeNavigationTarget = findTagged(shell!!, "nav_HOME")
            ?: throw AssertionError("the Home navigation target must be mounted")
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        assertSame("DPAD_LEFT at the LTR rail start returns to Home navigation",
            homeNavigationTarget, onMainValue { shell!!.currentFocus })
        onMain {
            assertTrue("the first Home card can regain remote focus", firstCard.requestFocus())
        }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        await("DPAD_RIGHT at a non-scrollable shelf end requests the next provider page") {
            fixtureApi.homeRequests.size == 2
        }
        assertSame("focus stays on the one visible card while the page loads",
            firstCard, onMainValue { shell!!.currentFocus })
        assertEquals("the focused edge requests exactly page two",
            listOf("1:$MAIN_PAGE_NAME", "2:$MAIN_PAGE_NAME"), fixtureApi.homeRequests.toList())

        fixtureApi.releaseSecondHomePage()
        await("the next page appends a new card to the same non-scrollable rail") {
            rail.adapter?.itemCount == 2
        }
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
        val homePageBeforeResult = homeScrollBeforeResult.let { scroll ->
            (scroll as? ViewGroup)?.getChildAt(0)
                ?: throw AssertionError("the Home page body must be mounted before provider results")
        }
        val featuredHostBeforeResult = findTagged(shell!!, "home_featured_host")
            ?: throw AssertionError("the stable featured host must be mounted before provider results")
        fixtureApi.releaseFirstHomePage()

        try {
            await("the selected provider Home shelf must arrive") {
                findText(shell!!, SHELF_TITLE) != null
            }
        } catch (failure: AssertionError) {
            throw AssertionError(
                "Initial Home shelf diagnostics: ${homeFeedDiagnostics(shell!!)}", failure)
        }
        assertSame("initial provider results update the existing Home page body",
            homePageBeforeResult, (homeScrollBeforeResult as ViewGroup).getChildAt(0))
        assertSame("initial provider results fill the existing featured host",
            featuredHostBeforeResult, findTagged(shell!!, "home_featured_host"))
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
        assertEquals("the selected hero and its two prefetch candidates load once",
            listOf("$FIXTURE_TITLE_URL/short", "$FIXTURE_TITLE_URL/0", "$FIXTURE_TITLE_URL/1"),
            initialHeroDetailRequests)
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
            it.contentDescription?.toString() == "$TITLE Short, from $PROVIDER_NAME"
        } ?: throw AssertionError("the provider short-title tile must be mounted")
        assertNull("hero detail metadata must not supply a Home poster caption year",
            findView(shortTitleTile) {
                it is TextView && it.text?.toString() == HERO_DETAILS_YEAR.toString()
            })
        val longTitleTile = findView(shell!!.window.decorView) {
            it.contentDescription?.toString() == "$TITLE 0, from $PROVIDER_NAME"
        } ?: throw AssertionError("the provider long-shelf first tile must be mounted")
        assertNotNull("a non-empty provider item year remains visible in its caption",
            findView(longTitleTile) {
                it is TextView && it.text?.toString() == "2026"
            })
        onMain { invokeRender(shell!!) }
        instrumentation.waitForIdleSync()
        assertEquals("recomposing Home with a fresh CS3 adapter must not reload hero details",
            initialHeroDetailRequests, fixtureApi.detailsRequests.toList())
        val homePageBeforePagination = (findTagged(shell!!, "route_page_scroll") as? ViewGroup)
            ?.getChildAt(0)
            ?: throw AssertionError("the Home page body must remain mounted before pagination")
        instrumentation.waitForIdleSync()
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
        onMain {
            rail.layoutDirection = View.LAYOUT_DIRECTION_RTL
            rail.requestLayout()
        }
        instrumentation.waitForIdleSync()
        fixtureApi.pauseSecondHomePage = true
        var observedScrollDx = 0
        var laterAdapterItemsWereVisible = false
        onMain {
            rail.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    observedScrollDx += dx
                    val count = recyclerView.adapter?.itemCount ?: 0
                    val layoutManager = recyclerView.layoutManager
                    if (layoutManager != null) {
                        laterAdapterItemsWereVisible = (maxOf(0, count - 7) until count).any {
                            layoutManager.findViewByPosition(it) != null
                        }
                    }
                }
            })
            rail.scrollBy(-100_000, 0)
        }
        assertTrue("the RTL fixture must move left, observed dx=$observedScrollDx",
            observedScrollDx < 0)
        assertTrue("the RTL scroll must expose later adapter items", laterAdapterItemsWereVisible)
        await("scrolling toward the end of an RTL Home rail loads its next page") {
            fixtureApi.homeRequests.size == 2
        }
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
        instrumentation.waitForIdleSync()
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
        onMain {
            val viewAll = findHomeViewAllButton(shell!!, LONG_SHELF_TITLE)
                ?: throw AssertionError("the target shelf View all action must be mounted")
            assertTrue("the target shelf opens its expanded View all grid", viewAll.performClick())
        }
        await("the expanded Home grid must be mounted while page two is loading") {
            readField(shell!!, "expandedHomeRailList") is RecyclerView
        }
        val expandedList = readField(shell!!, "expandedHomeRailList") as RecyclerView
        val expandedAdapter = expandedList.adapter
            ?: throw AssertionError("the expanded Home grid adapter must be mounted")
        assertEquals("the expanded grid has one loading footer after its first page",
            HOME_ITEM_COUNT + 1, expandedAdapter.itemCount)
        assertEquals("the loading footer occupies exactly the final grid row", 1,
            expandedAdapter.getItemViewType(HOME_ITEM_COUNT))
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
        instrumentation.waitForIdleSync()
        val railViewportBeforeAppend = onMainValue { horizontalRailViewportAnchors(rail) }
        assertFalse("the target rail has visible item anchors before append",
            railViewportBeforeAppend.isEmpty())
        assertTrue("viewport preservation is measured away from the RTL continuation edge",
            railViewportBeforeAppend.all { it.adapterPosition < HOME_ITEM_COUNT - 1 })
        fixtureApi.releaseSecondHomePageRetry()
        await("the retry appends unique items and removes its loading footer") {
            rail.adapter?.itemCount == HOME_ITEM_COUNT + HOME_NEXT_PAGE_ITEM_COUNT
                && expandedAdapter.itemCount == HOME_ITEM_COUNT + HOME_NEXT_PAGE_ITEM_COUNT
        }
        instrumentation.waitForIdleSync()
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
        assertSame("page-two append keeps the same Home page body",
            homePageBeforePagination, homeScrollBeforeResult.getChildAt(0))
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
                + "railRegistered=$homeRailViewRegistered",
            railViewportBeforeAppend, railViewportAfterAppend)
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

        clickRoute("nav_SEARCH", ShellRoute.SEARCH)
        clickRoute("nav_LIBRARY", ShellRoute.LIBRARY)
        clickRoute("nav_HOME", ShellRoute.HOME)
        assertHomeFeedStillRetained(initialBatch)

        // Exercise the ordinary stop/start path used when Orbit loses the foreground. onStop
        // clears pending UI callbacks, so onStart must refresh the retained batch snapshot.
        invokeLifecycle("onStop")
        invokeLifecycle("onStart")
        await("the retained feed must be visible again after Activity start") {
            findText(shell!!, SHELF_TITLE) != null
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
        assertNotNull("the current route scroll view is mounted before rotation", previousRouteScroll)
        try {
            onMain { activityBeforeOrientationChange.requestedOrientation = requestedOrientation }
            await("orientation changes without recreating the shell Activity") {
                !activityBeforeOrientationChange.isDestroyed
                    && activityBeforeOrientationChange.resources.configuration.orientation == expectedOrientation
            }
            await("the shell remounts responsive route content for the new orientation") {
                findTagged(activityBeforeOrientationChange, "route_page_scroll") !== previousRouteScroll
                    && findText(activityBeforeOrientationChange, SHELF_TITLE) != null
            }
            assertFalse("orientation changes keep the existing Activity instance alive",
                activityBeforeOrientationChange.isDestroyed)
            assertSame("orientation changes retain the same Home provider batch", initialBatch,
                readField(activityBeforeOrientationChange, "homeProviderBatch"))
            assertEquals("orientation changes do not repeat Home requests", 3,
                fixtureApi.homeRequests.size)
        } finally {
            if (!activityBeforeOrientationChange.isDestroyed) {
                onMain {
                    activityBeforeOrientationChange.requestedOrientation = previousRequestedOrientation
                }
            }
        }

        invokeMetadataChanged("unrelated-profile")
        assertEquals("metadata for another profile does not reload this Home feed", 3,
            fixtureApi.homeRequests.size)

        invokeMetadataChanged(profileId)
        await("a real provider metadata change must refresh Home") {
            fixtureApi.homeRequests.size == 4 && findText(shell!!, SHELF_TITLE) != null
        }
        assertEquals("the metadata refresh starts one replacement request", 4,
            fixtureApi.homeRequests.size)
        assertTrue("the metadata refresh replaces the old Home batch",
            readField(shell!!, "homeProviderBatch") !== initialBatch)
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
            shellState(shell!!) == ShellRoute.HOME && findText(shell!!, SHELF_TITLE) != null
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

    private fun findTagged(activity: OrbitShellActivity, tag: String): View? =
        findView(activity.window.decorView) { it.tag == tag }

    private fun findText(activity: OrbitShellActivity, text: String): TextView? =
        findView(activity.window.decorView) { it is TextView && it.text?.toString() == text } as? TextView

    private fun findView(root: View, predicate: (View) -> Boolean): View? {
        if (predicate(root)) return root
        if (root is ViewGroup) for (index in 0 until root.childCount) {
            // RecyclerView can detach a child after childCount is read while the UI updates.
            val child = root.getChildAt(index)
            if (child != null) findView(child, predicate)?.let { return it }
        }
        return null
    }

    private fun await(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(50L)
        }
        assertTrue(message, predicate())
    }

    private fun onMain(action: () -> Unit) {
        instrumentation.runOnMainSync(action)
    }

    private fun <T> onMainValue(action: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = action() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun findHomeRail(activity: OrbitShellActivity, sectionTitle: String): RecyclerView? {
        val heading = findText(activity, sectionTitle) ?: return null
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

    private fun findHomeViewAllButton(activity: OrbitShellActivity, sectionTitle: String): View? {
        val heading = findText(activity, sectionTitle) ?: return null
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
        @Volatile var firstHomePageHasNext = false
        @Volatile var failFirstSecondHomePage = true
        @Volatile var pauseFirstHomePage = false
        @Volatile var pauseSecondHomePage = false
        @Volatile var pauseSecondHomePageRetry = false
        @Volatile var pauseSelectedHeroDetails = false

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
            listOf(MainPageData(MAIN_PAGE_NAME, "home-retention-feed", true))

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
            homeRequests.add("$page:${request.name}")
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
            val shortPageSuffix = if (page == 1) "" else " Page $page"
            val shortPageUrl = if (page == 1) "$FIXTURE_TITLE_URL/short"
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
                    null, 2026, null, null, emptyMap(), null,
                )
            }
            return HomePageResponse(listOf(
                HomePageList(SHELF_TITLE, listOf(shortItem), true),
                HomePageList(LONG_SHELF_TITLE, items, true),
            ),
                page == 1 && firstHomePageHasNext)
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
        private val images = mapOf(
            "/hero-background.png" to solidPng(80, 45, Color.BLUE),
            "/hero-logo.png" to solidPng(80, 20, Color.WHITE),
        )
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

        fun hasServed(path: String): Boolean = requests.contains(path)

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
                        if (body != null) requests.add(path)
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
