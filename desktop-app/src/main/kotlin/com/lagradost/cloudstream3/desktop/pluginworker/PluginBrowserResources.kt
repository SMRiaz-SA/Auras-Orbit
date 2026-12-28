package com.lagradost.cloudstream3.desktop.pluginworker

import com.lagradost.common.platform.PlatformPaths
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Discover native worker resources from the application-owned resource root, never from a plugin. */
internal object PluginBrowserResources {
    private val required = listOf("OrbitWorkerHost.exe", "OrbitInlineBrowserHost.exe", "WebView2Loader.dll")

    fun discover(): File? {
        if (PlatformPaths.currentOS != PlatformPaths.OS.WINDOWS) return null
        val explicit = System.getProperty("auras.plugin.browser.dir")?.takeIf(String::isNotBlank)
        val resources = System.getProperty("compose.application.resources.dir")?.takeIf(String::isNotBlank)
        val packaged = ProcessHandle.current().info().command().orElse(null)
            ?.let(::File)?.name?.equals("Auras-Orbit.exe", ignoreCase = true) == true
        val candidate = explicit?.let(::File) ?: resources?.let { File(it, "plugin-browser") }
        if (candidate == null) {
            check(!packaged) { "Packaged Orbit requires its native worker host" }
            return null
        }
        return validate(candidate)
    }

    internal fun validate(directory: File): File {
        val root = directory.canonicalFile
        require(root.isDirectory) { "Orbit native plugin runtime is missing from application resources" }
        require(
            required.all {
                val binary = root.resolve(it)
                Files.isRegularFile(binary.toPath(), LinkOption.NOFOLLOW_LINKS) && binary.length() > 0
            },
        ) { "Orbit native plugin runtime resources are incomplete" }
        return root
    }
}
