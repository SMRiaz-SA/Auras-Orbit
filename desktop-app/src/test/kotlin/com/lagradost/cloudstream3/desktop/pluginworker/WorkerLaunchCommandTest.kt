package com.lagradost.cloudstream3.desktop.pluginworker

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.HexFormat
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WorkerLaunchCommandTest {
    @TempDir lateinit var root: File

    private fun decode(value: String): String =
        String(HexFormat.of().parseHex(value.removePrefix("h")), Charsets.UTF_8)

    @Test fun compatibilityRetainsLegacyArgumentProtocol() {
        val command = listOf("worker.exe", "a b", "quoted\"value")
        assertEquals(command, WorkerLaunchCommand.wrap(command, null))
        root.resolve("OrbitWorkerHost.exe").createNewFile()
        val wrapped = WorkerLaunchCommand.wrap(command, root)
        assertEquals("--hex", wrapped[3])
        assertEquals(command, wrapped.drop(4).map(::decode))
    }

    @Test fun isolatedModeRetainsScopeAndNeverFallsBack() {
        val staged = root.resolve("staged space").apply { mkdir() }
        val command = listOf(staged.resolve("worker.exe").absolutePath, "sample argument")
        val sid = "S-1-15-2-100-200-300-400-500-600-700"
        assertFailsWith<IllegalArgumentException> {
            WorkerLaunchCommand.wrapAppContainer(command, root, sid, staged)
        }
        root.resolve("OrbitWorkerHost.exe").createNewFile()
        // A user-created temporary launcher cannot establish trusted installation.
        kotlin.test.assertFails {
            WorkerLaunchCommand.wrapAppContainer(command, root, sid, staged)
        }
        assertFailsWith<IllegalArgumentException> {
            WorkerLaunchCommand.wrapAppContainer(command, root, "S-1-5-32", staged)
        }
    }
}
