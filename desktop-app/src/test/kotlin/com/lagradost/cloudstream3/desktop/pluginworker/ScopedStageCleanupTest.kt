package com.lagradost.cloudstream3.desktop.pluginworker

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ScopedStageCleanupTest {
    @TempDir lateinit var root: Path

    @Test fun cleanupRequiresTheOriginalStageIdentity() {
        val stage = Files.createTempDirectory(root, "plugin-")
        val key = ScopedWorkerStageCleanup.identity(stage)
        Files.writeString(Files.createDirectory(stage.resolve("cache")).resolve("file"), "fixture")
        val unrelated = Files.writeString(root.resolve("unrelated"), "keep")
        ScopedWorkerStageCleanup.clean(stage, Any())
        assertTrue(Files.exists(stage))
        ScopedWorkerStageCleanup.clean(stage, key)
        assertFalse(Files.exists(stage))
        assertTrue(Files.exists(unrelated))
    }

    @Test fun retainedStagesPreventUnboundedCreation() {
        repeat(32) { Files.createTempDirectory(root, "plugin-") }
        assertThrows(IllegalArgumentException::class.java) { ScopedWorkerStageCleanup.create(root) }
    }
}
