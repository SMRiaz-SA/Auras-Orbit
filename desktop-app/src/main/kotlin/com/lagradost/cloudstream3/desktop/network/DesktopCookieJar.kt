package com.lagradost.cloudstream3.desktop.network

import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.mapper
import com.lagradost.common.platform.PlatformPaths
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.io.File

/**
 * A persistent CookieJar that saves Cloudflare clearance tokens and session
 * cookies across application restarts using a local JSON file.
 */
internal class ScopedCookieCapture(private val jar: DesktopCookieJar) : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response = jar.captureResponse(chain)
}

class DesktopCookieJar : CookieJar {
    companion object {
        private val diskLock = Any()

        @Volatile
        var activeInstance: DesktopCookieJar? = null
            internal set
    }

    private val cookieCache = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, Cookie>>()
    private val cacheFile: File
    internal val usesNativeStore = com.lagradost.cloudstream3.desktop.pluginbrowser.BrowserWorkerRuntime.hasCookieProfile()
    internal fun captureResponse(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val response = chain.proceed(chain.request())
        // Process each actual network response once, including redirects.
        // Cache hits must not replay old Set-Cookie values into the native store.
        if (usesNativeStore) {
            try {
                response.headers("Set-Cookie").forEach { NativeCookieInterop.writeRaw(response.request.url, it) }
            } catch (failure: Exception) {
                response.close()
                throw java.io.IOException("Native cookie response update failed", failure)
            }
        }
        return response
    }

    init {
        val cacheDir = File(PlatformPaths.appDataDir, "network")
        if (!usesNativeStore && !cacheDir.exists()) cacheDir.mkdirs()
        cacheFile = File(cacheDir, "cookies.json")
        activeInstance = this
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        // Native workers import only raw headers from the actual network
        // exchange, never the lossy CookieJar callback (including cached replies).
        if (usesNativeStore) return
        saveCookiesInternal(cookies)
    }

    /**
     * Direct injection of fully qualified OkHttp Cookies (e.g. captured from CDP).
     */
    @Synchronized
    fun saveCookies(cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        if (usesNativeStore) {
            cookies.forEach { NativeCookieInterop.write(it) }
        } else {
            saveCookiesInternal(cookies)
        }
    }

    private fun <T> withStore(operation: () -> T): T = synchronized(diskLock) {
        val lockFile = File(cacheFile.parentFile, "cookies.lock").toPath()
        java.nio.channels.FileChannel.open(
            lockFile,
            java.nio.file.StandardOpenOption.CREATE,
            java.nio.file.StandardOpenOption.WRITE,
            java.nio.file.LinkOption.NOFOLLOW_LINKS,
        ).use { channel ->
            channel.lock().use {
                cookieCache.clear()
                loadFromDisk()
                operation()
            }
        }
    }

    private fun saveCookiesInternal(cookies: List<Cookie>) = withStore {
        var changed = false
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            val domain = cookie.domain.lowercase().trimStart('.')
            val domainCookies = cookieCache.getOrPut(domain) { java.util.concurrent.ConcurrentHashMap() }
            val cookieKey = "${cookie.name}#${cookie.path}"
            if (cookie.expiresAt <= now) {
                if (domainCookies.remove(cookieKey) != null) {
                    changed = true
                }
            } else {
                domainCookies[cookieKey] = cookie
                changed = true
            }
        }
        if (changed) {
            saveToDisk()
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (usesNativeStore) {
            return NativeCookieInterop.read(url.toString()).map(NativeCookieInterop::toHttp)
                .filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
                .sortedByDescending { it.path.length }
        }
        return loadLegacyForRequest(url)
    }

    private fun loadLegacyForRequest(url: HttpUrl): List<Cookie> = withStore {
        val validCookies = mutableListOf<Cookie>()
        val now = System.currentTimeMillis()

        // Build candidate domains matching RFC 6265 hierarchy (e.g. tv.sub.domain.com -> tv.sub.domain.com, sub.domain.com, domain.com)
        val candidateDomains = buildList {
            val host = url.host.lowercase()
            add(host)
            val parts = host.split(".")
            if (parts.size > 2) {
                for (i in 1 until parts.size - 1) {
                    add(parts.subList(i, parts.size).joinToString("."))
                }
            }
        }

        var changed = false
        for (domain in candidateDomains) {
            val domainCookies = cookieCache[domain] ?: continue
            val iterator = domainCookies.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val cookie = entry.value
                if (cookie.expiresAt <= now) {
                    iterator.remove()
                    changed = true
                } else if (cookie.matches(url)) {
                    validCookies.add(cookie)
                }
            }
        }

        if (changed) {
            saveToDisk()
        }

        validCookies.sortedByDescending { it.path.length }
    }

    @Synchronized
    fun getAllStoredCookies(): Map<String, List<Cookie>> {
        if (usesNativeStore) {
            return NativeCookieInterop.read("").map(NativeCookieInterop::toHttp)
                .filter { it.expiresAt > System.currentTimeMillis() }.groupBy { it.domain }
        }
        return getLegacyStoredCookies()
    }

    private fun getLegacyStoredCookies(): Map<String, List<Cookie>> = withStore {
        val now = System.currentTimeMillis()
        val result = mutableMapOf<String, List<Cookie>>()
        for ((domain, map) in cookieCache) {
            val valid = map.values.filter { it.expiresAt > now }
            if (valid.isNotEmpty()) {
                result[domain] = valid
            }
        }
        result
    }

    @Synchronized
    fun removeCookiesForDomain(domain: String) {
        val canonical = domain.lowercase().trimStart('.')
        if (usesNativeStore) {
            NativeCookieInterop.read("").filter { it.domain().trimStart('.').equals(canonical, ignoreCase = true) }
                .forEach { com.lagradost.cloudstream3.desktop.pluginbrowser.BrowserWorkerRuntime.setCookie(it, true) }
        } else {
            withStore {
                cookieCache.remove(canonical)
                saveToDisk()
            }
        }
    }

    @Synchronized
    fun removeAll() {
        removeAllCookies()
    }

    fun removeAllCookies(): Boolean {
        if (usesNativeStore) return com.lagradost.cloudstream3.desktop.pluginbrowser.BrowserWorkerRuntime.clearCookies(false)
        return removeLegacyAllCookies()
    }

    private fun removeLegacyAllCookies(): Boolean = withStore {
        val removed = cookieCache.values.any { map -> map.values.any { it.expiresAt > System.currentTimeMillis() } }
        cookieCache.clear()
        saveToDisk()
        removed
    }

    fun removeSessionCookies(): Boolean {
        if (usesNativeStore) return com.lagradost.cloudstream3.desktop.pluginbrowser.BrowserWorkerRuntime.clearCookies(true)
        return removeLegacySessionCookies()
    }

    private fun removeLegacySessionCookies(): Boolean = withStore {
        val changed = cookieCache.values.map { map -> map.entries.removeIf { !it.value.persistent } }.any { it }
        if (changed) saveToDisk()
        changed
    }

    private fun loadFromDisk() {
        if (!cacheFile.exists()) return
        try {
            val json = cacheFile.readText()
            val serialized: Map<String, List<SerializedCookie>> = mapper.readValue(json)

            for ((domain, cookies) in serialized) {
                val canonicalDomain = domain.lowercase().trimStart('.')
                val map = cookieCache.getOrPut(canonicalDomain) { java.util.concurrent.ConcurrentHashMap() }
                for (sc in cookies) {
                    val builder = Cookie.Builder()
                        .name(sc.name)
                        .value(sc.value)
                        .domain(sc.domain)
                        .path(sc.path)
                    if (sc.persistent) builder.expiresAt(sc.expiresAt)
                    if (sc.secure) builder.secure()
                    if (sc.httpOnly) builder.httpOnly()
                    if (sc.hostOnly) builder.hostOnlyDomain(sc.domain)
                    val cookie = builder.build()
                    map["${sc.name}#${sc.path}"] = cookie
                }
            }
        } catch (e: Exception) {
            throw IllegalStateException("Cookie store could not be read; existing file preserved", e)
        }
    }

    private fun saveToDisk() {
        try {
            val serialized = cookieCache.mapValues { (_, cookies) ->
                cookies.values.map {
                    SerializedCookie(
                        name = it.name,
                        value = it.value,
                        domain = it.domain,
                        path = it.path,
                        expiresAt = it.expiresAt,
                        secure = it.secure,
                        httpOnly = it.httpOnly,
                        hostOnly = it.hostOnly,
                        persistent = it.persistent,
                    )
                }
            }
            val tmp = java.nio.file.Files.createTempFile(cacheFile.parentFile.toPath(), "cookies-", ".tmp")
            try {
                val bytes = mapper.writeValueAsBytes(serialized)
                java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE).use {
                    val buffer = java.nio.ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) it.write(buffer)
                    it.force(true)
                }
                java.nio.file.Files.move(
                    tmp,
                    cacheFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } finally {
                java.nio.file.Files.deleteIfExists(tmp)
            }
        } catch (e: Exception) {
            throw IllegalStateException("Cookie store update failed; existing file preserved", e)
        }
    }

    data class SerializedCookie(
        val name: String,
        val value: String,
        val domain: String,
        val path: String,
        val expiresAt: Long,
        val secure: Boolean,
        val httpOnly: Boolean,
        val hostOnly: Boolean,
        val persistent: Boolean = expiresAt < 253402300799999L,
    )
}
