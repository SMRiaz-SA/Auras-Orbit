package com.lagradost.cloudstream3.desktop.reset

import com.lagradost.runtime.loader.NoFollowTreeDeletion
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FactoryResetWorkerTest {
    @Test fun failedResetLaunchRestoresApplicationAccess() {
        val parent = Files.createTempDirectory("orbit-lifecycle-test-").toRealPath()
        val previous = System.getProperty("auras.data.dir")
        try {
            System.setProperty("auras.data.dir", parent.resolve("AurasOrbitData").toString())
            assertNull(AppDataLifecycle.enterApplication())
            assertFailsWith<IllegalStateException> {
                AppDataLifecycle.beginReset("a".repeat(64)) { error("launch failed") }
            }
            assertFailsWith<IllegalStateException> {
                AppDataLifecycle.beginReset("b".repeat(64)) { error("launch failed again") }
            }
        } finally {
            AppDataLifecycle.leaveApplication()
            if (previous == null) System.clearProperty("auras.data.dir") else System.setProperty("auras.data.dir", previous)
            NoFollowTreeDeletion.deleteIfPossible(parent)
        }
    }

    @Test fun requiresAnOrdinaryRootAndMatchingResetMarker() {
        val parent = Files.createTempDirectory("orbit-reset-validation-").toRealPath()
        val root = Files.createDirectory(parent.resolve("AurasOrbitData"))
        val token = "a".repeat(64)
        try {
            assertTrue(FactoryResetWorker.ordinaryRoot(root))
            assertFalse(FactoryResetWorker.validMarker(root, token))
            val marker = Files.writeString(root.resolve(".orbit-reset-$token"), token)
            assertTrue(FactoryResetWorker.validMarker(root, token))
            Files.writeString(marker, "b".repeat(64))
            assertFalse(FactoryResetWorker.validMarker(root, token))
            assertFalse(FactoryResetWorker.validMarker(root, "../outside"))
            assertFalse(FactoryResetWorker.ordinaryRoot(root.root))
            assertFalse(FactoryResetWorker.ordinaryRoot(Path.of(System.getProperty("user.home"))))
            assertFalse(FactoryResetWorker.ordinaryRoot(Path.of(System.getProperty("user.dir"))))
            assertFalse(FactoryResetWorker.ordinaryRoot(parent))
        } finally {
            NoFollowTreeDeletion.deleteIfPossible(parent)
        }
    }
}
