package com.lagradost.cloudstream3.desktop.pluginbrowser

import com.lagradost.cloudstream3.desktop.pluginworker.WorkerLaunchCommand
import com.sun.net.httpserver.HttpServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

object SharedBrowserProfileProof {
    private fun syncCookies(binaries: Path, root: Path, origin: String) {
        val appData = Files.createDirectories(root.resolve("sync-app"))
        System.setProperty("auras.data.dir", appData.toString())
        val archive = root.resolve("sync-fixture.cs3")
        java.util.zip.ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
            zip.write("""{"internalName":"cookie-sync-fixture"}""".toByteArray())
            zip.closeEntry()
        }
        val legacy = com.lagradost.cloudstream3.desktop.network.DesktopCookieJar()
        val target = origin.toHttpUrl()
        legacy.saveCookies(listOf(okhttp3.Cookie.Builder().name("global_only").value("private").hostOnlyDomain(target.host).path("/").build()))
        BrowserWorkerRuntime.run(binaries, appData, archive) { context ->
            val jar = com.lagradost.cloudstream3.desktop.network.DesktopCookieJar()
            check(jar.usesNativeStore)
            check(jar.loadForRequest(target).none { it.name == "global_only" })
            val client = okhttp3.OkHttpClient.Builder().cookieJar(jar)
                .addNetworkInterceptor(com.lagradost.cloudstream3.desktop.network.ScopedCookieCapture(jar)).build()
            fun request(path: String): String = client.newCall(okhttp3.Request.Builder().url(origin + path).build()).execute().use {
                check(it.isSuccessful)
                it.body?.string().orEmpty()
            }
            val view = android.webkit.WebView(context)
            val events = java.util.concurrent.LinkedBlockingQueue<String>()
            view.getSettings().setJavaScriptEnabled(true)
            view.setWebViewClient(object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: android.webkit.WebView, url: String) {
                    events.add(url)
                }
            })
            fun load(path: String) {
                view.loadUrl(origin + path)
                check(events.poll(45, TimeUnit.SECONDS) == origin + path) { "Cookie sync page deadline" }
            }
            fun eval(script: String): String {
                view.evaluateJavascript(script) { events.add(it) }
                return checkNotNull(events.poll(15, TimeUnit.SECONDS))
            }
            try {
                request("/http-set")
                val cookie = BrowserWorkerRuntime.getCookies(origin).single { it.name() == "http_sync" }
                check(cookie.httpOnly() && cookie.persistent() && cookie.sameSite() == 2)
                check(BrowserWorkerRuntime.getCookies(origin).none { it.name() == "http_partitioned" })
                load("/sync-check")
                check(view.title.contains("http_sync=from-http"))
                check(!view.title.contains("global_only"))
                load("/browser-set")
                check(request("/sync-check").contains("browser_sync=from-browser"))
                check(jar.getAllStoredCookies().values.flatten().any { it.name == "browser_sync" })
                check(eval("document.cookie='browser_sync=; Max-Age=0; Path=/';document.cookie").contains("browser_sync=").not())
                check(!request("/sync-check").contains("browser_sync="))
                request("/http-delete")
                load("/sync-check")
                check(!view.title.contains("http_sync="))
                check(!request("/sync-check").contains("http_sync="))
                check(legacy.loadForRequest(target).any { it.name == "global_only" })
                val interop = com.lagradost.cloudstream3.desktop.network.NativeCookieInterop
                check(interop.writeRaw(target, "short_lived=1; Path=/; Max-Age=3"))
                check(jar.loadForRequest(target).any { it.name == "short_lived" })
                Thread.sleep(3500)
                check(jar.loadForRequest(target).none { it.name == "short_lived" })
                load("/sync-check")
                check(!view.title.contains("short_lived="))
                val https = origin.replace("http:", "https:").toHttpUrl()
                check(interop.writeRaw(https, "secure_overlay=original; Path=/; Secure; Max-Age=60"))
                check(!interop.writeRaw(target, "secure_overlay=changed; Path=/"))
                check(!interop.writeRaw(target, "secure_overlay=; Path=/; Max-Age=0"))
                check(BrowserWorkerRuntime.getCookies("").single { it.name() == "secure_overlay" }.value() == "original")
                check(!interop.writeRaw(target, "partitioned=1; Path=/; Partitioned"))
                println("COOKIE_EXPIRY_AND_SECURE_OVERLAY_PASSED")
                println("AUTOMATIC_SCOPED_COOKIE_SYNC_PASSED")
            } finally {
                view.destroy()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    private fun child(args: Array<String>) {
        val binaries = Path.of(args[1])
        val root = Path.of(args[2])
        val origin = args[3]
        val mode = args[4]
        if (mode == "sync") {
            syncCookies(binaries, root, origin)
            println("SHARED_PROFILE_CHILD_PASSED $mode")
            return
        }
        val work = Files.createTempDirectory(root, "view-work-")
        try {
            SharedBrowserProfile(binaries, work, root.resolve(if (mode == "separate")"other-profile" else "shared-profile")).use { owner ->
                owner.open().use { first ->
                    first.setScriptEnabled(true)
                    if (mode == "write") {
                        first.navigate("$origin/set")
                        check(first.evaluate("localStorage.setItem('orbit','retained'); localStorage.getItem('orbit')") == "\"retained\"")
                        val browser = first.browserProcess()
                        val cookies = owner.cookieController()
                        val existing = cookies.getNativeCookies(origin).single { it.name() == "orbit_profile" }
                        check(existing.httpOnly() && existing.persistent() && existing.value() == "retained")
                        cookies.setNativeCookie(
                            InlineBrowserSession.NativeCookie(
                                "fixture_session", "temporary", "127.0.0.1", "/", 0, false, false, false, -1,
                            ),
                            false,
                        )
                        check(cookies.hasNativeCookies())
                        check(cookies.getNativeCookies(origin).any { it.name() == "fixture_session" && !it.persistent() })
                        // A second independent owner cannot open the active persistent profile.
                        SharedBrowserProfile(binaries, work, root.resolve("shared-profile")).use { competitor ->
                            check(runCatching { competitor.open().close() }.isFailure)
                        }
                        owner.open().use { second ->
                            check(browser == second.browserProcess()) { "Views did not share native browser process" }
                            second.setScriptEnabled(true)
                            second.navigate("$origin/check")
                            check(second.title() == "Cookie")
                            check(second.evaluate("localStorage.getItem('orbit')") == "\"retained\"")
                            check(second.evaluate("document.cookie.includes('fixture_session=temporary')") == "true")
                            check(cookies.clearNativeCookies(true))
                            check(!cookies.clearNativeCookies(true))
                            check(second.evaluate("document.cookie.includes('fixture_session=temporary')") == "false")
                            check(cookies.getNativeCookies(origin).any { it.name() == "orbit_profile" })
                            first.close()
                            check(browser.isAlive)
                            second.navigate("$origin/check")
                            check(second.title() == "Cookie")
                            check(second.evaluate("localStorage.getItem('orbit')") == "\"retained\"")
                        }
                    } else {
                        first.navigate("$origin/check")
                        val expected = if (mode == "read")"Cookie" else "NoCookie"
                        check(first.title() == expected) { "Expected $expected, got " + first.title() }
                        val storage = if (mode == "read")"\"retained\"" else "null"
                        check(first.evaluate("localStorage.getItem('orbit')") == storage)
                        if (mode == "read") {
                            val cookies = owner.cookieController()
                            check(cookies.hasNativeCookies())
                            check(cookies.clearNativeCookies(false))
                            check(!cookies.hasNativeCookies())
                            first.navigate("$origin/check")
                            check(first.title() == "NoCookie")
                        }
                    }
                }
            }
            check(Files.list(work).use { !it.findAny().isPresent })
        } finally {
            work.toFile().deleteRecursively()
        }
        println("SHARED_PROFILE_CHILD_PASSED $mode")
    }

    @JvmStatic fun main(args: Array<String>) {
        if (args.size == 5 && args[0] == "--child") {
            child(args)
            return
        }
        require(args.size == 1)
        val root = Files.createTempDirectory("orbit-shared-profile-proof-").toFile()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/set") { e ->
            e.responseHeaders.set("Content-Type", "text/html")
            e.responseHeaders.set("Set-Cookie", "orbit_profile=retained; Path=/; Max-Age=3600; HttpOnly; SameSite=Lax")
            val bytes = "<title>Set</title>".toByteArray()
            e.sendResponseHeaders(200, bytes.size.toLong())
            e.responseBody.use { it.write(bytes) }
        }
        server.createContext("/check") { e ->
            e.responseHeaders.set("Content-Type", "text/html")
            val has = e.requestHeaders.getFirst("Cookie")?.split(';')?.any { it.trim() == "orbit_profile=retained" } == true
            val bytes = ("<title>" + (if (has)"Cookie" else "NoCookie") + "</title>").toByteArray()
            e.sendResponseHeaders(200, bytes.size.toLong())
            e.responseBody.use { it.write(bytes) }
        }
        server.createContext("/http-set") { e ->
            e.responseHeaders.add("Set-Cookie", "http_sync=from-http; Path=/; Max-Age=3600; HttpOnly; SameSite=Strict")
            e.responseHeaders.add("Set-Cookie", "http_partitioned=private; Path=/; Partitioned")
            e.sendResponseHeaders(200, -1)
            e.close()
        }
        server.createContext("/http-delete") { e ->
            e.responseHeaders.add("Set-Cookie", "http_sync=; Path=/; Max-Age=0")
            e.sendResponseHeaders(200, -1)
            e.close()
        }
        server.createContext("/browser-set") { e ->
            e.responseHeaders.set("Content-Type", "text/html")
            e.responseHeaders.set("Set-Cookie", "browser_sync=from-browser; Path=/; Max-Age=3600; SameSite=Lax")
            val bytes = "<title>Browser cookie set</title>".toByteArray()
            e.sendResponseHeaders(200, bytes.size.toLong())
            e.responseBody.use { it.write(bytes) }
        }
        server.createContext("/sync-check") { e ->
            e.responseHeaders.set("Content-Type", "text/html")
            val cookie = e.requestHeaders.getFirst("Cookie").orEmpty()
            val bytes = "<title>$cookie</title>".toByteArray()
            e.sendResponseHeaders(200, bytes.size.toLong())
            e.responseBody.use { it.write(bytes) }
        }
        server.start()
        val origin = "http://127.0.0.1:" + server.address.port
        try {
            val cp = root.resolve("classpath.jar")
            val manifest = Manifest().apply {
                mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
                mainAttributes[Attributes.Name.CLASS_PATH] = System.getProperty("java.class.path").split(File.pathSeparator)
                    .joinToString(" ") { File(it).absoluteFile.toURI().toASCIIString() }
            }
            JarOutputStream(cp.outputStream(), manifest).close()
            val java = File(System.getProperty("java.home"), "bin/java.exe")
            for (mode in listOf("write", "read", "separate", "sync")) {
                val log = root.resolve("$mode.log")
                val command = WorkerLaunchCommand.wrap(
                    listOf(
                        java.absolutePath, "-cp", cp.absolutePath, javaClass.name,
                        "--child", args[0], root.absolutePath, origin, mode,
                    ),
                    File(args[0]),
                )
                val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start()
                try {
                    check(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0) { log.readText().takeLast(4000) }
                    val output = log.readText()
                    check(output.contains("SHARED_PROFILE_CHILD_PASSED $mode"))
                    print(output)
                } finally {
                    if (process.isAlive)process.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
                }
            }
            println("SHARED_BROWSER_PROFILE_PROOF_PASSED")
        } finally {
            server.stop(0)
            root.deleteRecursively()
        }
    }
}
