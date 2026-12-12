package android.webkit

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@android.annotation.Implemented
class CookieManager {
    companion object {
        @JvmStatic
        private val INSTANCE = CookieManager()

        @JvmStatic
        fun getInstance(): CookieManager = INSTANCE

        @JvmStatic
        @Volatile
        var setCookieHandler: ((String, String) -> Boolean)? = null

        @JvmStatic
        @Volatile
        var getCookieHandler: ((String) -> String?)? = null

        @JvmStatic
        @Volatile
        var removeAllCookiesHandler: (() -> Boolean)? = null

        @JvmStatic
        @Volatile
        var removeSessionCookiesHandler: (() -> Boolean)? = null

        @JvmStatic
        @Volatile
        var hasCookiesHandler: (() -> Boolean)? = null

        // Serialize explicit CookieManager operations without blocking the caller's
        // Looper during callback-based operations. Idle threads are reclaimed.
        private val operations = ThreadPoolExecutor(
            1,
            1,
            10,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            { task -> Thread(task, "orbit-cookie-manager").apply { isDaemon = true } },
        ).apply { allowCoreThreadTimeOut(true) }

        private fun <T> sync(operation: () -> T): T {
            try {
                return operations.submit(Callable { operation() }).get()
            } catch (failure: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IllegalStateException("Cookie operation interrupted", failure)
            } catch (failure: ExecutionException) {
                throw failure.cause ?: failure
            }
        }

        private fun async(callback: ValueCallback<Boolean>?, operation: () -> Boolean) {
            val target = callback?.let {
                Handler(checkNotNull(Looper.myLooper()) { "Cookie callback requires a prepared Looper" })
            }
            operations.execute {
                val result = try {
                    operation()
                } catch (failure: Exception) {
                    System.err.println("Orbit CookieManager operation failed: ${failure.javaClass.simpleName}")
                    false
                }
                if (callback != null && target != null && !target.post { callback.onReceiveValue(result) }) {
                    System.err.println("Orbit CookieManager callback Looper closed")
                }
            }
        }

        /** Host lifecycle barrier; not a claim of native persistent-disk flush. */
        @JvmStatic
        fun awaitPendingOperations() {
            sync {}
        }
    }

    // Native Chromium policy enforcement is not yet equivalent to Android.
    fun setAcceptCookie(accept: Boolean) {
        if (!accept) System.err.println("Orbit CookieManager: disabling browser cookie acceptance is not supported")
    }

    fun acceptCookie(): Boolean = true

    fun setAcceptThirdPartyCookies(webView: WebView, accept: Boolean) {
        System.err.println("Orbit CookieManager: per-view third-party cookie policy is not supported")
    }

    fun setCookie(url: String, value: String) {
        sync { setCookieHandler?.invoke(url, value) ?: false }
    }

    fun setCookie(url: String, value: String, callback: ValueCallback<Boolean>?) {
        async(callback) { setCookieHandler?.invoke(url, value) ?: false }
    }

    fun getCookie(url: String): String? = sync { getCookieHandler?.invoke(url) }

    fun removeAllCookies(callback: ValueCallback<Boolean>?) {
        async(callback) { removeAllCookiesHandler?.invoke() ?: false }
    }

    fun removeSessionCookies(callback: ValueCallback<Boolean>?) {
        async(callback) { removeSessionCookiesHandler?.invoke() ?: false }
    }

    fun removeAllCookie() {
        sync { removeAllCookiesHandler?.invoke() ?: false }
    }
    fun removeSessionCookie() {
        sync { removeSessionCookiesHandler?.invoke() ?: false }
    }

    fun hasCookies(): Boolean = sync { hasCookiesHandler?.invoke() ?: false }

    // HTTP persistence is synchronous; WebView2 owns native disk persistence.
    // This drains explicit operations, but native flush remains unavailable.
    fun flush() {
        awaitPendingOperations()
    }
}
