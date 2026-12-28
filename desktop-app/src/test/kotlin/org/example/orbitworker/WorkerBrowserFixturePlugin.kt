package org.example.orbitworker

import android.content.Context
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.plugins.Plugin
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Independently packaged fixture using only ordinary Android APIs. */
class WorkerBrowserFixturePlugin : Plugin() {
    override fun load(context: Context) {
        check(context is AppCompatActivity) { "Context activity ABI missing" }
        check(javaClass.classLoader != ClassLoader.getSystemClassLoader()) { "Fixture loaded from parent classpath" }
        val cookieManager = android.webkit.CookieManager.getInstance()
        val cookieUrl = "https://worker-browser-fixture.invalid/"
        cookieManager.setCookie(cookieUrl, "orbit_fixture=retained; Path=/; Max-Age=3600; Secure; HttpOnly")
        cookieManager.setCookie(cookieUrl, "orbit_session=temporary; Path=/; Secure")
        check(cookieManager.hasCookies())
        check(cookieManager.getCookie(cookieUrl)?.contains("orbit_fixture=retained") == true)
        val removedSession = CompletableFuture<Boolean>()
        check(
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                cookieManager.removeSessionCookies {
                    check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                    removedSession.complete(it)
                }
            },
        )
        check(removedSession.get(30, TimeUnit.SECONDS))
        check(cookieManager.getCookie(cookieUrl)?.contains("orbit_session") != true)
        cookieManager.removeAllCookie()
        check(!cookieManager.hasCookies())
        val view = WebView(context)
        check(view.javaClass == WebView::class.java) { "Not an ordinary WebView" }
        try {
            view.settings.javaScriptEnabled = true
            val answer = CompletableFuture<String>()
            view.loadDataWithBaseURL(null, "<script>window.answer=42</script>", "text/html", "UTF-8", null)
            view.evaluateJavascript("window.answer") { result ->
                check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                answer.complete(result)
            }
            val result = answer.get(45, TimeUnit.SECONDS)
            check(result == "42") { "Unexpected browser fixture result" }
            registerMainAPI(Provider(result))
        } finally {
            view.destroy()
        }
    }

    class Provider(private val answer: String) : MainAPI() {
        override var name = "Browser Worker Fixture $answer"
        override var mainUrl = "https://worker-browser-fixture.invalid"
        override suspend fun search(query: String): List<SearchResponse> =
            listOf(newMovieSearchResponse("Browser result $answer", "$mainUrl/$query"))
    }
}
