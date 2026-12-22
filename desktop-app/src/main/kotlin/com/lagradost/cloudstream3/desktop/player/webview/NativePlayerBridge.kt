package com.lagradost.cloudstream3.desktop.player.webview

import com.lagradost.common.logging.AppLogger
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.atomic.AtomicBoolean

/** Resolve the Windows bridge only from application resources. */
internal fun bundledWindowsPlayerBridge(resources: String?): File {
    val root = resources?.takeIf(String::isNotBlank)?.let(::File)
        ?: error("Windows player bridge requires application resources")
    require(root.isAbsolute) { "Application resources must be an absolute path" }
    val directory = root.resolve("jni")
    val library = directory.resolve("player_bridge.dll")
    require(
        Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isRegularFile(library.toPath(), LinkOption.NOFOLLOW_LINKS) && library.length() > 0,
    ) {
        "Bundled Windows player bridge is missing"
    }
    return library.canonicalFile
}

/** Serializes native warmup with shutdown, including a preload that arrives late. */
internal class WarmupLifecycle {
    private var stopped = false

    @Synchronized fun warmup(start: () -> Unit) {
        if (!stopped) start()
    }

    @Synchronized fun shutdown(stop: () -> Unit) {
        if (stopped) return
        stopped = true
        stop()
    }
}

object NativePlayerBridge {
    private val preloadStarted = AtomicBoolean(false)
    private val warmupLifecycle = WarmupLifecycle()

    init {
        try {
            val resourcesDir = System.getProperty("compose.application.resources.dir")

            if (com.sun.jna.Platform.isWindows()) {
                System.load(bundledWindowsPlayerBridge(resourcesDir).absolutePath)
            } else {
                // Try absolute paths first (Release mode / AppImage)
                val webviewDll = if (resourcesDir != null) java.io.File(resourcesDir, "jni/WebView2Loader.dll") else null
                val playerDll = if (resourcesDir != null) java.io.File(resourcesDir, "jni/player_bridge.dll") else null

                if (webviewDll?.exists() == true && playerDll?.exists() == true) {
                    System.load(webviewDll.absolutePath)
                    System.load(playerDll.absolutePath)
                } else {
                    // Fallback to java.library.path (Dev mode)
                    System.loadLibrary("WebView2Loader")
                    System.loadLibrary("player_bridge")
                }
            }
            AppLogger.i("Successfully loaded player_bridge native library")
        } catch (e: Throwable) {
            AppLogger.e("Failed to load player_bridge native library: ${e.message}")
        }
    }

    /**
     * Initializes the native child window.
     * @param hostHwnd The HWND of the AWT Canvas.
     * @return The HWND of the new child window, or 0 if failed.
     */
    external fun initWebView(hostHwnd: Long, width: Int, height: Int): Long

    /**
     * Resizes the native child window.
     */
    external fun resizeWebView(width: Int, height: Int)

    /**
     * Enables or disables true borderless fullscreen on the native window.
     * Uses per-window state tracking (thread-safe).
     */
    @JvmStatic
    external fun setFullscreen(hwnd: Long, fullscreen: Boolean, x: Int, y: Int, width: Int, height: Int)

    /**
     * Installs/removes the PiP-only top-level window subclass that blocks
     * WM_DPICHANGED to prevent AWT from resizing the PiP window on monitor change.
     */
    @JvmStatic
    external fun setPipSubclass(hwnd: Long, enable: Boolean)

    /**
     * Applies DWM window chrome: dark mode title bar and optional caption/border/text colours.
     * No-op on Windows versions that don't support these DWM attributes.
     */
    @JvmStatic
    external fun applyWindowChrome(hwnd: Long, darkMode: Boolean, captionColorRgb: Int, borderColorRgb: Int, textColorRgb: Int)

    /**
     * Destroys the native child window.
     */
    external fun destroyWebView()

    /**
     * Forces OS focus onto the WebView container so keyboard events route properly.
     */
    external fun focusWebView()

    /**
     * Sends a JSON state string to the WebView.
     */
    external fun executeScript(script: String)

    /**
     * Posts a JSON message directly to the WebView2 control using postWebMessageAsJson.
     */
    external fun postMessage(json: String)

    /**
     * Posts a JSON message directly to the WebView2 control using postWebMessageAsJson.
     */
    external fun notifyThemeChange(isDarkMode: Boolean)

    /**
     * Initializes an invisible WebView2 instance in the background to warm up Chromium.
     */
    external fun warmupWebView2(controlsUrl: String? = null)

    /**
     * Shuts down the background warmup thread.
     */
    external fun shutdownWebView2Warmup()

    fun loadPlayerUiResource(path: String): String {
        NativePlayerBridge::class.java.getResourceAsStream(path)?.use {
            return it.readBytes().toString(Charsets.UTF_8)
        }
        if (System.getProperty("compose.application.resources.dir") != null) return ""
        val devFile = java.io.File("desktop-app/src/main/resources$path")
        if (devFile.exists()) {
            val content = runCatching { devFile.readText(Charsets.UTF_8) }.getOrNull()
            if (!content.isNullOrEmpty()) return content
        }
        return ""
    }

    /**
     * Asynchronously warms up the WebView2 environment if running on Windows.
     * Prevents the 2-second stutter and unrendered DOM flashes when opening the player.
     */
    fun preloadAsync() {
        if (!preloadStarted.compareAndSet(false, true)) return

        Runtime.getRuntime().addShutdownHook(
            Thread {
                warmupLifecycle.shutdown { runCatching { shutdownWebView2Warmup() } }
            }.apply {
                name = "cloudstream-webview2-warmup-shutdown"
            },
        )

        Thread {
            runCatching {
                AppLogger.i("Starting NativePlayerBridge warmup...")
                val webView2DataDir = java.io.File(System.getProperty("java.io.tmpdir"), "CloudStreamWebView2")
                webView2DataDir.mkdirs()
                val tempFile = java.io.File(webView2DataDir, "cloudstream_controls_warmup.html")

                val htmlTemplate = loadPlayerUiResource("/player-ui/player.html")
                val cssContent = loadPlayerUiResource("/player-ui/player.css")
                val jsContent = loadPlayerUiResource("/player-ui/player.js")

                val htmlContent = htmlTemplate
                    .replace("/* CSS_INJECT */", cssContent)
                    .replace("/* JS_INJECT */", jsContent)
                    .replace("{{ACCENT_COLOR}}", "#7C4DFF")
                    .replace("{{ACCENT_COLOR_RGB}}", "124, 77, 255")
                    .replace("{{INITIAL_BACKDROP_URL}}", "")
                    .replace("{{INITIAL_BACKDROP_CLASS}}", "")
                    .replace("{{INITIAL_LOGO_URL}}", "")
                    .replace("{{INITIAL_LOGO_STYLE}}", "display: none;")
                    .replace("{{INITIAL_TITLE}}", "Auras Orbit")
                    .replace("{{INITIAL_TITLE_STYLE}}", "display: block;")
                    .replace("{{INITIAL_SUBTITLE}}", "")
                    .replace("{{INITIAL_SUBTITLE_STYLE}}", "display: none;")

                if (htmlContent.isNotEmpty()) {
                    tempFile.writeText(htmlContent, Charsets.UTF_8)
                }
                val url = if (tempFile.exists()) tempFile.toURI().toString() else null
                warmupLifecycle.warmup { warmupWebView2(url) }
            }.onFailure {
                AppLogger.e("Failed to warmup NativePlayerBridge: ${it.message}")
            }
        }.apply {
            name = "cloudstream-native-player-preload"
            isDaemon = true
            start()
        }
    }

    /**
     * Navigates the WebView to a specific URL (like file:///...)
     */
    external fun loadUrl(url: String)

    /**
     * Starts a direct C++ sync timer for mpv properties (bypassing Kotlin loop overhead).
     */
    external fun startMpvSync(mpvHandle: Long)

    /**
     * Stops the direct C++ sync timer before destroying the mpv handle to prevent dangling pointer crashes.
     */
    external fun stopMpvSync()

    /** Detach only this engine; a delayed teardown cannot stop a newer engine's sync. */
    external fun stopMpvSyncForHandle(mpvHandle: Long)

    /**
     * Opens the WebView devtools.
     */
    external fun openDevTools()

    /**
     * Registers a listener to receive events from the WebView JS bridge.
     */
    external fun setEventListener(listener: NativePlayerEventListener?)

    interface NativePlayerEventListener {
        fun onPlayerEvent(type: String, value: String)
    }
}
