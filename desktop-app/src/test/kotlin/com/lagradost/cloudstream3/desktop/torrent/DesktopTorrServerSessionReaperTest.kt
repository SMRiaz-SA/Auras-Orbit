package com.lagradost.cloudstream3.desktop.torrent

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopTorrServerSessionReaperTest {
    @TempDir
    lateinit var tempDirectory: Path

    @Test
    fun reapsDeadAndPidReusedOwnersButIgnoresUnknownDirectories() {
        val cacheRoot = Files.createDirectory(tempDirectory.resolve("cache"))
        val deadOwner = session(cacheRoot, "orbit-session-dead", TorrServerSessionOwnerIdentity(101, 1_000))
        val reusedPid = session(cacheRoot, "orbit-session-reused", TorrServerSessionOwnerIdentity(202, 2_000))
        val unmarked = Files.createDirectory(cacheRoot.resolve("orbit-session-unmarked"))
        val unrelated = Files.createDirectory(cacheRoot.resolve("other-directory"))
        Files.writeString(deadOwner.resolve("accs.db"), "disposable")
        Files.writeString(reusedPid.resolve("accs.db"), "disposable")

        val result = reapStaleTorrServerSessions(
            cacheRoot,
            ownerStatus = { pid ->
                when (pid) {
                    101L -> TorrServerOwnerProcessStatus.NotRunning
                    202L -> TorrServerOwnerProcessStatus.Running(3_000)
                    else -> error("Unexpected owner PID: $pid")
                }
            },
            removeDirectory = ::removeTree,
        )

        assertEquals(TorrServerSessionReapResult(removed = 2, ignoredUnknown = 1), result)
        assertFalse(Files.exists(deadOwner))
        assertFalse(Files.exists(reusedPid), "A reused PID with a different start identity is stale")
        assertTrue(Files.exists(unmarked), "Unmarked session directories must be ignored")
        assertTrue(Files.exists(unrelated), "Directories outside the known session namespace must be ignored")
    }

    @Test
    fun preservesLiveAndUnverifiableOwners() {
        val cacheRoot = Files.createDirectory(tempDirectory.resolve("cache"))
        val live = session(cacheRoot, "orbit-session-live", TorrServerSessionOwnerIdentity(303, 3_000))
        val startUnavailable = session(cacheRoot, "orbit-session-no-start-time", TorrServerSessionOwnerIdentity(404, 4_000))
        val malformed = Files.createDirectory(cacheRoot.resolve("orbit-session-malformed"))
        Files.writeString(malformed.resolve(".orbit-owner"), "not-an-owner-marker")

        val result = reapStaleTorrServerSessions(
            cacheRoot,
            ownerStatus = { pid ->
                when (pid) {
                    303L -> TorrServerOwnerProcessStatus.Running(3_000)
                    404L -> TorrServerOwnerProcessStatus.Running(null)
                    else -> error("Unexpected owner PID: $pid")
                }
            },
            removeDirectory = { error("Live or unknown sessions must never be removed") },
        )

        assertEquals(TorrServerSessionReapResult(retainedLive = 2, ignoredUnknown = 1), result)
        assertTrue(Files.exists(live), "The exact live owner identity must be preserved")
        assertTrue(Files.exists(startUnavailable), "A live PID without start time must be preserved conservatively")
        assertTrue(Files.exists(malformed), "Malformed markers must be treated as unknown")
    }

    @Test
    fun nonWindowsStartupPreservesMarkedSessionBecauseTorrentChildMaySurviveOwner() {
        val cacheRoot = Files.createDirectory(tempDirectory.resolve("cache"))
        val staleOwnerSession = session(cacheRoot, "orbit-session-owner-gone", TorrServerSessionOwnerIdentity(505, 5_000))
        Files.writeString(staleOwnerSession.resolve("accs.db"), "still in use by orphan child")
        var ownerLookups = 0
        var removalAttempts = 0
        val orphanTorrentChildMaySurvive = true

        val result = reapStaleTorrServerSessionsIfSafe(
            platformIsWindows = false,
            root = cacheRoot,
            ownerStatus = {
                ownerLookups++
                TorrServerOwnerProcessStatus.NotRunning
            },
            removeDirectory = {
                removalAttempts++
                !orphanTorrentChildMaySurvive && removeTree(it)
            },
        )

        assertEquals(TorrServerSessionReapResult(), result)
        assertEquals(0, ownerLookups, "Non-Windows startup must not infer child shutdown from the Orbit PID")
        assertEquals(0, removalAttempts, "Non-Windows startup must preserve directories an orphan child may still use")
        assertTrue(Files.exists(staleOwnerSession.resolve("accs.db")))
    }

    private fun session(root: Path, name: String, owner: TorrServerSessionOwnerIdentity): Path {
        val directory = Files.createDirectory(root.resolve(name))
        writeTorrServerSessionOwnerMarker(directory, owner)
        return directory
    }

    private fun removeTree(directory: Path): Boolean = try {
        Files.walk(directory).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
        true
    } catch (_: Exception) {
        false
    }
}
