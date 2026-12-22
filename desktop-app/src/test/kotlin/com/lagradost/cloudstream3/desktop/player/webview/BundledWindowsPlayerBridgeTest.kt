package com.lagradost.cloudstream3.desktop.player.webview

import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BundledWindowsPlayerBridgeTest {
    @Test fun requiresAbsoluteResourcesAndBundledBridge() {
        val root = Files.createTempDirectory("orbit-bridge-test-")
        val directory = root.resolve("jni")
        val library = directory.resolve("player_bridge.dll")
        try {
            assertFailsWith<IllegalStateException> { bundledWindowsPlayerBridge(null) }
            assertFailsWith<IllegalArgumentException> { bundledWindowsPlayerBridge("relative") }
            assertFailsWith<IllegalArgumentException> { bundledWindowsPlayerBridge(root.toString()) }
            Files.createDirectory(directory)
            Files.createFile(library)
            assertFailsWith<IllegalArgumentException> { bundledWindowsPlayerBridge(root.toString()) }
            Files.write(library, byteArrayOf(1))
            assertEquals(library.toFile().canonicalFile, bundledWindowsPlayerBridge(root.toString()))
        } finally {
            Files.deleteIfExists(library)
            Files.deleteIfExists(directory)
            Files.deleteIfExists(root)
        }
    }
}
