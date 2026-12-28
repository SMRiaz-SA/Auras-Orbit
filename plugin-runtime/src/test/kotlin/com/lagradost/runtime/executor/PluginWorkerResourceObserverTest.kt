package com.lagradost.runtime.executor

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.*

class PluginWorkerResourceObserverTest {
    @Test
    fun passiveSamplesDoNotStartStopOrThrottleWorker() = runBlocking {
        val java = File(
            System.getProperty("java.home"),
            if (System.getProperty("os.name").startsWith("Windows", true)) "bin/java.exe" else "bin/java",
        )
        val command = listOf(
            java.absolutePath,
            "-cp",
            System.getProperty("java.class.path"),
            PluginWorkerFixture::class.java.name,
            "framed-echo",
        )
        val worker = RestartablePluginWorker(command = { command }, workerKey = "resource-observation-fixture")
        try {
            assertNull(worker.resourceSnapshot())
            assertContentEquals(byteArrayOf(1), worker.request(byteArrayOf(1), 5000))
            val snapshot = assertNotNull(worker.resourceSnapshot())
            assertEquals(worker.processId, snapshot.processId)
            assertTrue(snapshot.observedDescendants >= 0)
            snapshot.totalCpuTimeMs?.let { assertTrue(it >= 0) }
            assertContentEquals(byteArrayOf(2), worker.request(byteArrayOf(2), 5000))
            assertEquals(1L, worker.workerStarts)
        } finally {
            worker.close()
        }
        assertNull(worker.resourceSnapshot())
    }
}
