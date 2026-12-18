package com.lagradost.cloudstream3.desktop.network

import com.lagradost.common.collections.BoundedLruCache
import com.lagradost.common.logging.AppLogger
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class SettledEntry(
    val url: String,
    val html: String,
    val userAgent: String,
    val timestamp: Long = System.currentTimeMillis(),
    internal val createdNanos: Long = System.nanoTime(),
)

object SettledPageCache {
    private const val TAG = "SettledPageCache"
    private const val TTL_MS = 60_000L // 60 seconds TTL
    private const val MAX_CACHED_HTML_CHARS = 512 * 1024

    private val cache = BoundedLruCache<String, SettledEntry>(16)
    private val cacheLock = Any()

    private fun normalizeUrl(url: String): String? {
        // Preserve path separators, query and browser fragment: distinct routes must not
        // consume one another's captured content. Never retain credentials in cache keys.
        val httpUrl = url.trim().toHttpUrlOrNull() ?: return null
        if (httpUrl.username.isNotEmpty() || httpUrl.password.isNotEmpty()) return null
        return httpUrl.toString()
    }

    private fun expired(entry: SettledEntry): Boolean =
        System.nanoTime() - entry.createdNanos >= TTL_MS * 1_000_000L

    fun put(url: String, html: String, userAgent: String) {
        if (url.isBlank() || html.isBlank()) return
        if (html.length > MAX_CACHED_HTML_CHARS) {
            AppLogger.d("$TAG: Skipping oversized settled page (length=${html.length})")
            return
        }

        // If the HTML looks like the browser's JSON viewer (<pre>{...}</pre>), do not cache it
        if (html.contains("<pre") && (html.contains("{\"") || html.contains("[{"))) {
            AppLogger.d("$TAG: Skipping caching browser JSON-in-DOM viewer wrapper")
            return
        }

        val normalized = normalizeUrl(url) ?: return
        AppLogger.d("$TAG: Caching settled HTML (length=${html.length})")
        synchronized(cacheLock) {
            cache[normalized] = SettledEntry(url = normalized, html = html, userAgent = userAgent)
        }
    }

    /**
     * Consumes and removes a settled entry atomically for the exact URL.
     * This is intended for the post-clearance retry so that the HTML captured
     * during clearance is used exactly once and does not poison subsequent requests.
     */
    fun consume(url: String): SettledEntry? {
        val normalized = normalizeUrl(url) ?: return null
        val entry = synchronized(cacheLock) { cache.remove(normalized) } ?: return null
        if (expired(entry)) {
            AppLogger.d("$TAG: Cache entry expired during consume")
            return null
        }
        AppLogger.d("$TAG: Cache consumed (length=${entry.html.length})")
        return entry
    }

    fun get(url: String): SettledEntry? {
        val normalized = normalizeUrl(url) ?: return null
        val entry = synchronized(cacheLock) {
            val cached = cache[normalized]
            if (cached != null && expired(cached)) {
                cache.remove(normalized)
                null
            } else {
                cached
            }
        } ?: run {
            AppLogger.d("$TAG: Cache miss (cached entries=${cache.size()})")
            return null
        }
        AppLogger.d("$TAG: Cache hit (length=${entry.html.length})")
        return entry
    }

    fun remove(url: String) {
        val normalized = normalizeUrl(url) ?: return
        synchronized(cacheLock) { cache.remove(normalized) }
    }

    fun clear() {
        synchronized(cacheLock) { cache.clear() }
    }
}
