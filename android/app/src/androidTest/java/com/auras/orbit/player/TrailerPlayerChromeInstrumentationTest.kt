package com.auras.orbit.player

import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.window.OnBackInvokedCallback
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.auras.orbit.metadata.YOUTUBE_TRAILER_PAGE_BASE_ORIGIN
import com.auras.orbit.metadata.TmdbTrailerVideo
import com.auras.orbit.metadata.createYouTubeTrailerEmbedHtml
import com.auras.orbit.ui.OrbitShellActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.lang.reflect.Field
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class TrailerPlayerChromeInstrumentationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val targetContext = instrumentation.targetContext

    @Test
    fun trailerBackStaysOutsideTheVideoAndRemoteSelectReturnsToTitle() {
        val activity = openTrailerFixture()
        try {
            val back = findTagged(activity, "youtube_trailer_back")
                ?: throw AssertionError("the trailer header exposes an Orbit Back button")
            val viewport = findTagged(activity, "youtube_trailer_viewport")
                ?: throw AssertionError("the embedded trailer has a separate viewport")
            val title = findTagged(activity, "youtube_trailer_title") as? TextView
                ?: throw AssertionError("the trailer header exposes its title")
            await("the Orbit Back button and 16:9 viewport are laid out") {
                onMainValue {
                    back.isShown && back.width > 0 && back.height > 0
                        && viewport.isShown && viewport.width > 0 && viewport.height > 0
                }
            }

            val geometry = onMainValue {
                val backBounds = Rect()
                val videoBounds = Rect()
                val hasBackBounds = back.getGlobalVisibleRect(backBounds)
                val hasVideoBounds = viewport.getGlobalVisibleRect(videoBounds)
                Triple(hasBackBounds && hasVideoBounds && !Rect.intersects(backBounds, videoBounds),
                    viewport.width.toFloat() / viewport.height.toFloat(),
                    title.text.toString())
            }
            assertTrue("Back does not cover any part of the embedded YouTube player", geometry.first)
            assertEquals("the embedded trailer remains 16:9", 16f / 9f, geometry.second, 0.03f)
            assertEquals("the Orbit header shows the requested title", "Trailer layout fixture",
                geometry.third)

            val television = getField(activity, "television") as Boolean
            if (television) {
                await("TV gives initial focus to its visible Back button") {
                    onMainValue { back.hasFocus() }
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            } else {
                onMain { assertTrue("the phone Back button is clickable", back.performClick()) }
            }
            await("Back returns to the title by finishing the trailer activity") {
                activity.isFinishing
            }
        } finally {
            finishIfNeeded(activity)
        }
    }

    @Test
    fun systemBackAlsoReturnsFromTheEmbeddedTrailerToTheTitle() {
        val activity = openTrailerFixture()
        try {
            assertNotNull("the embedded trailer viewport is mounted",
                findTagged(activity, "youtube_trailer_viewport"))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val callback = getField(activity, "api33BackCallback") as? OnBackInvokedCallback
                    ?: throw AssertionError("the activity registers its Android system Back callback")
                onMain { callback.onBackInvoked() }
            } else {
                onMain { activity.onBackPressed() }
            }
            await("system Back returns to the title by finishing the trailer activity") {
                activity.isFinishing
            }
        } finally {
            finishIfNeeded(activity)
        }
    }

    @Test
    fun remoteBackKeyReturnsFromTheEmbeddedTrailerToTheTitle() {
        val activity = openTrailerFixture()
        try {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("the TV remote Back key exits the trailer activity") {
                activity.isFinishing
            }
        } finally {
            finishIfNeeded(activity)
        }
    }

    @Test
    fun remoteBackReturnsToTheShellActivityThatOpenedTheTrailer() {
        val shell = instrumentation.startActivitySync(
            Intent(targetContext, OrbitShellActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as? OrbitShellActivity
            ?: throw AssertionError("the app shell opens beneath the trailer")
        val monitor = instrumentation.addMonitor(
            OrbitPlayerActivity::class.java.name, null, false)
        var player: OrbitPlayerActivity? = null
        try {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            onMain { shell.startActivity(Intent(shell, OrbitPlayerActivity::class.java)) }
            val trailerActivity = instrumentation.waitForMonitorWithTimeout(monitor, 5_000)
                as? OrbitPlayerActivity
                ?: throw AssertionError("the trailer activity opens from the existing shell")
            player = trailerActivity
            onMain {
                setField(trailerActivity, "youtubeTrailerTitle", "Trailer return fixture")
                val method = trailerActivity.javaClass.getDeclaredMethod(
                    "showYouTubeTrailerPlayer", List::class.java)
                method.isAccessible = true
                method.invoke(trailerActivity, listOf(
                    TmdbTrailerVideo("A0000000001", "Fixture", "en", "US"),
                ))
            }

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("Back closes the trailer and restores the same shell activity") {
                trailerActivity.isFinishing && onMainValue { shell.hasWindowFocus() }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            player?.let(::finishIfNeeded)
            if (!shell.isFinishing && !shell.isDestroyed) onMain { shell.finish() }
        }
    }

    @Test
    fun pausingATrailerClearsItsCandidateFallbackTimer() {
        val activity = openPlayerHost()
        var webView: WebView? = null
        try {
            webView = openFakeIframePage(activity, errorBeforeReady = false)
            awaitJavascript(webView, "window.__readyCalled === true")

            val result = evaluateJavascript(webView,
                "window.__fixtureEvents.onStateChange({data:2, target:window.__fixturePlayer});"
                    + "candidateTimeout===null")

            assertEquals("the paused event cancels the candidate fallback timer", "true", result)
        } finally {
            destroyWebView(activity, webView)
        }
    }

    @Test
    fun errorBeforeIframeReadinessAdvancesAfterThePlayerCanAcceptCalls() {
        val activity = openPlayerHost()
        var webView: WebView? = null
        try {
            webView = openFakeIframePage(activity, errorBeforeReady = true)
            awaitJavascript(webView, "window.__readyCalled === true")

            val result = evaluateJavascript(webView,
                "window.__loadedVideoId==='B0000000002'"
                    + "&& candidateFallbackPending===false")

            assertEquals("the pending fallback loads the next trailer and clears its flag",
                "true", result)
        } finally {
            destroyWebView(activity, webView)
        }
    }

    private fun openTrailerFixture(): OrbitPlayerActivity {
        val activity = openPlayerHost()
        try {
            onMain {
                setField(activity, "youtubeTrailerTitle", "Trailer layout fixture")
                val method = activity.javaClass.getDeclaredMethod(
                    "showYouTubeTrailerPlayer", List::class.java)
                method.isAccessible = true
                method.invoke(activity, listOf(
                    TmdbTrailerVideo("A0000000001", "Fixture", "en", "US"),
                ))
            }
            return activity
        } catch (failure: Throwable) {
            finishIfNeeded(activity)
            throw AssertionError("the embedded trailer fixture can be opened", failure)
        }
    }

    private fun openPlayerHost(): OrbitPlayerActivity {
        val intent = Intent(targetContext, OrbitPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = instrumentation.startActivitySync(intent)
        return started as? OrbitPlayerActivity
            ?: throw AssertionError("OrbitPlayerActivity launches for the trailer fixture")
    }

    private fun openFakeIframePage(activity: OrbitPlayerActivity,
            errorBeforeReady: Boolean): WebView {
        val webView = onMainValue {
            WebView(activity).apply {
                settings.javaScriptEnabled = true
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val url = request?.url?.toString().orEmpty()
                        if (!url.startsWith("https://www.youtube.com/iframe_api")) {
                            return super.shouldInterceptRequest(view, request)
                        }
                        return WebResourceResponse("application/javascript", "UTF-8",
                            ByteArrayInputStream(
                                fakeIframeApiScript(errorBeforeReady).toByteArray()))
                    }
                }
            }
        }
        onMain { activity.setContentView(webView) }
        val videos = listOf(
            TmdbTrailerVideo("A0000000001", "First", "en", "US"),
            TmdbTrailerVideo("B0000000002", "Second", "en", "US"),
        )
        val html = createYouTubeTrailerEmbedHtml(videos)
        onMain {
            webView.loadDataWithBaseURL(YOUTUBE_TRAILER_PAGE_BASE_ORIGIN,
                html, "text/html", "UTF-8", null)
        }
        return webView
    }

    private fun fakeIframeApiScript(errorBeforeReady: Boolean): String = """
        (function() {
          window.YT = {};
          window.YT.Player = function(elementId, config) {
            var player = this;
            player.getCurrentTime = function() { return 30; };
            player.getPlayerState = function() { return 1; };
            player.playVideo = function() {};
            player.pauseVideo = function() {};
            player.stopVideo = function() {};
            player.seekTo = function() {};
            player.loadVideoById = function(id) { window.__loadedVideoId = id; };
            window.__fixturePlayer = player;
            window.__fixtureEvents = config.events;
            ${if (errorBeforeReady) "config.events.onError({target:player, data:100});" else ""}
            window.setTimeout(function() {
              config.events.onReady({target:player});
              window.__readyCalled = true;
            }, 0);
          };
          window.onYouTubeIframeAPIReady();
        })();
    """.trimIndent()

    private fun awaitJavascript(webView: WebView, condition: String) {
        await("the fake YouTube IFrame API reaches the expected callback") {
            evaluateJavascript(webView, condition) == "true"
        }
    }

    private fun evaluateJavascript(webView: WebView, script: String): String {
        val result = AtomicReference<String>()
        val latch = CountDownLatch(1)
        onMain {
            webView.evaluateJavascript(script) { value ->
                result.set(value)
                latch.countDown()
            }
        }
        assertTrue("embedded trailer JavaScript responds", latch.await(5, TimeUnit.SECONDS))
        return result.get().orEmpty()
    }

    private fun destroyWebView(activity: OrbitPlayerActivity, webView: WebView?) {
        if (webView == null) return
        onMain {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.removeAllViews()
            webView.destroy()
            activity.finish()
        }
    }

    private fun findTagged(activity: OrbitPlayerActivity, tag: String): View? = onMainValue {
        fun find(view: View): View? {
            if (view.tag == tag) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                find(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        find(activity.window.decorView)
    }

    private fun setField(target: Any, name: String, value: Any?) {
        field(target, name).set(target, value)
    }

    private fun getField(target: Any, name: String): Any? = field(target, name).get(target)

    private fun field(target: Any, name: String): Field =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }

    private fun onMain(block: () -> Unit) {
        instrumentation.runOnMainSync(block)
    }

    private fun <T> onMainValue(block: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(block()) }
        return result.get()
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            instrumentation.waitForIdleSync()
            SystemClock.sleep(50)
        }
        throw AssertionError(message)
    }

    private fun finishIfNeeded(activity: OrbitPlayerActivity) {
        if (!activity.isFinishing && !activity.isDestroyed) onMain { activity.finish() }
    }
}
