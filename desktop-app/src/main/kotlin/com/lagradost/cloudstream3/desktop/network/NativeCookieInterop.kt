package com.lagradost.cloudstream3.desktop.network

import com.lagradost.cloudstream3.desktop.pluginbrowser.BrowserWorkerRuntime
import com.lagradost.cloudstream3.desktop.pluginbrowser.InlineBrowserSession.NativeCookie
import okhttp3.Cookie
import okhttp3.HttpUrl
import java.io.IOException

/** One authoritative cookie store inside the browser-provisioned worker profile. */
internal object NativeCookieInterop {
    fun read(url: String): List<NativeCookie> =
        BrowserWorkerRuntime.getCookies(url) ?: throw IOException("Native cookie profile is closed")

    fun toHttp(cookie: NativeCookie): Cookie {
        val builder = Cookie.Builder().name(cookie.name()).value(cookie.value()).path(cookie.path())
        if (cookie.domain().startsWith(".")) {
            builder.domain(cookie.domain().removePrefix("."))
        } else {
            builder.hostOnlyDomain(cookie.domain())
        }
        if (cookie.persistent()) builder.expiresAt(cookie.expiresAt())
        if (cookie.secure()) builder.secure()
        if (cookie.httpOnly()) builder.httpOnly()
        return builder.build()
    }

    fun write(cookie: Cookie, sameSite: Int = -1) {
        check(BrowserWorkerRuntime.hasCookieProfile()) { "Native cookie profile is closed" }
        BrowserWorkerRuntime.setCookie(
            NativeCookie(
                cookie.name, cookie.value, if (cookie.hostOnly) cookie.domain else ".${cookie.domain}",
                cookie.path, cookie.expiresAt, cookie.secure, cookie.httpOnly, cookie.persistent, sameSite,
            ),
            cookie.expiresAt <= System.currentTimeMillis(),
        )
    }

    @Synchronized
    fun writeRaw(url: HttpUrl, value: String): Boolean {
        val cookie = Cookie.parse(url, value) ?: return false
        val attributes = value.split(';').drop(1).map { it.trim() }
        if (attributes.any { it.substringBefore('=').trim().equals("Partitioned", ignoreCase = true) }) return false
        if (cookie.secure && !url.isHttps) return false
        if (!url.isHttps) {
            // The privileged native cookie API does not have a response origin.
            // Enforce the secure-cookie overlay rule before a cleartext write.
            val shadowsSecure = read("").any { existing ->
                val domain = existing.domain().trimStart('.')
                val related = domain == cookie.domain || domain.endsWith("." + cookie.domain) ||
                    cookie.domain.endsWith("." + domain)
                val path = existing.path()
                val matchesPath = cookie.path == path || (
                    cookie.path.startsWith(path) &&
                        (path.endsWith("/") || cookie.path.getOrNull(path.length) == '/')
                    )
                existing.secure() && existing.name() == cookie.name && related && matchesPath
            }
            if (shadowsSecure) return false
        }
        val sameSite = when (
            attributes.lastOrNull { it.substringBefore('=').trim().equals("SameSite", ignoreCase = true) }
                ?.substringAfter('=', "")?.trim()?.lowercase()
        ) {
            "none" -> 0
            "lax" -> 1
            "strict" -> 2
            else -> -1
        }
        if (sameSite == 0 && !cookie.secure) return false
        if (cookie.name.startsWith("__Secure-", ignoreCase = true) && !cookie.secure) return false
        if (cookie.name.startsWith("__Host-", ignoreCase = true) &&
            (
                !cookie.secure || !cookie.hostOnly || cookie.path != "/" ||
                    attributes.none { it.equals("Path=/", ignoreCase = true) } ||
                    attributes.any { it.substringBefore('=').trim().equals("Domain", ignoreCase = true) }
                )
        ) {
            return false
        }
        write(cookie, sameSite)
        return true
    }
}
