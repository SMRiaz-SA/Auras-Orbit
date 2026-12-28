package com.lagradost.cloudstream3.desktop.player

import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BundledWindowsMpvTest {
    @Test fun requiresAbsoluteResourcesAndBundledLibrary() {
        val root = Files.createTempDirectory("orbit-mpv-test-")
        val directory = root.resolve("mpv")
        val library = directory.resolve("libmpv-2.dll")
        try {
            assertFailsWith<IllegalStateException> { bundledWindowsMpv(null) }
            assertFailsWith<IllegalArgumentException> { bundledWindowsMpv("relative") }
            assertFailsWith<IllegalArgumentException> { bundledWindowsMpv(root.toString()) }
            Files.createDirectory(directory)
            Files.createFile(library)
            assertFailsWith<IllegalArgumentException> { bundledWindowsMpv(root.toString()) }
            Files.write(library, byteArrayOf(1))
            assertEquals(library.toFile().canonicalFile, bundledWindowsMpv(root.toString()))
        } finally {
            Files.deleteIfExists(library)
            Files.deleteIfExists(directory)
            Files.deleteIfExists(root)
        }
    }
}
