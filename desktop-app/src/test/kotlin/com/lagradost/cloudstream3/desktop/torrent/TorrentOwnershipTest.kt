package com.lagradost.cloudstream3.desktop.torrent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TorrentOwnershipTest {
    @Test
    fun failedDropIsRetriedBeforeAnotherAcquire() = runBlocking {
        val retryStarted = CompletableDeferred<Unit>()
        val finishRetry = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        var attempts = 0
        val ownership = TorrentOwnership(
            add = { _, _ ->
                events += "add"
                "hash"
            },
            drop = {
                attempts++
                events += "drop"
                if (attempts == 1) {
                    false
                } else {
                    retryStarted.complete(Unit)
                    finishRetry.await()
                    true
                }
            },
        )
        val first = TorrentStreamOwner()
        ownership.acquire(first, "link", "title")
        val retirement = launch { ownership.release(first) }
        retryStarted.await()
        val next = async { ownership.acquire(TorrentStreamOwner(), "link", "title") }
        assertFalse(next.isCompleted)
        finishRetry.complete(Unit)
        retirement.join()
        assertEquals("hash", next.await())
        assertEquals(listOf("add", "drop", "drop", "add"), events)
    }

    @Test
    fun dropExceptionIsRetriedAndFailureIsBounded() = runBlocking {
        var attempts = 0
        val ownership = TorrentOwnership(
            add = { _, _ -> "hash" },
            drop = {
                attempts++
                throw IllegalStateException("fixture failure")
            },
        )
        val owner = TorrentStreamOwner()
        ownership.acquire(owner, "link", "title")
        ownership.release(owner)
        assertEquals(2, attempts)
        assertTrue(ownership.acquire(TorrentStreamOwner(), "link", "title") == "hash")
        assertEquals(3, attempts)
    }

    @Test
    fun pendingRetirementIsRetriedWithoutDroppingAnOwnedHash() = runBlocking {
        val drops = mutableListOf<String>()
        val ownership = TorrentOwnership(
            add = { link, _ -> link },
            drop = { hash ->
                drops += hash
                hash != "old" || drops.count { it == "old" } >= 3
            },
        )
        val old = TorrentStreamOwner()
        val live = TorrentStreamOwner()
        ownership.acquire(old, "old", "title")
        ownership.acquire(live, "live", "title")
        ownership.release(old)
        assertEquals(listOf("old", "old"), drops)
        val another = TorrentStreamOwner()
        ownership.acquire(another, "live", "title")
        ownership.release(live)
        assertEquals(listOf("old", "old", "old"), drops)
        ownership.release(another)
        assertEquals(listOf("old", "old", "old", "live"), drops)
    }

    @Test
    fun extractsMixedCaseMagnetsFromLinks() {
        assertEquals("magnet:?xt=urn:btih:ABC&dn=Title", extractTorrentMagnet("MAGNET:?XT=urn:btih:ABC&dn=Title"))
        assertEquals("magnet:?xt=urn:btih:ABC", extractTorrentMagnet("prefix MaGnEt:?xT=urn:btih:ABC"))
        assertEquals(null, extractTorrentMagnet("https://example.test/file.torrent"))
    }

    @Test
    fun delayedDropFinishesBeforeNewAdd() = runBlocking {
        val dropping = CompletableDeferred<Unit>()
        val finishDrop = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val ownership = TorrentOwnership(
            add = { _, _ ->
                events += "add"
                "hash"
            },
            drop = {
                events += "drop-start"
                dropping.complete(Unit)
                finishDrop.await()
                events += "drop-end"
                true
            },
        )
        val first = TorrentStreamOwner()
        val second = TorrentStreamOwner()
        ownership.acquire(first, "link", "title")
        val retirement = launch { ownership.release(first) }
        dropping.await()
        val next = async { ownership.acquire(second, "link", "title") }
        assertFalse(next.isCompleted)
        finishDrop.complete(Unit)
        retirement.join()
        assertEquals("hash", next.await())
        assertEquals(listOf("add", "drop-start", "drop-end", "add"), events)
    }

    @Test
    fun overlappingConsumersKeepTorrentUntilLastRelease() = runBlocking {
        val drops = mutableListOf<String>()
        val ownership = TorrentOwnership({ _, _ -> "hash" }, {
            drops += it
            true
        })
        val playback = TorrentStreamOwner()
        val download = TorrentStreamOwner()
        ownership.acquire(playback, "link", "title")
        ownership.acquire(download, "link", "title")
        ownership.release(playback)
        assertEquals(emptyList(), drops)
        ownership.release(download)
        ownership.release(download)
        assertEquals(listOf("hash"), drops)
    }

    @Test
    fun cancelledAddIsRecordedAndCanBeRetired() = runBlocking {
        val adding = CompletableDeferred<Unit>()
        val finishAdd = CompletableDeferred<Unit>()
        val drops = mutableListOf<String>()
        val ownership = TorrentOwnership(
            add = { _, _ ->
                adding.complete(Unit)
                finishAdd.await()
                "hash"
            },
            drop = {
                drops += it
                true
            },
        )
        val owner = TorrentStreamOwner()
        val job = launch {
            try {
                ownership.acquire(owner, "link", "title")
                ensureActive()
            } finally {
                withContext(NonCancellable) { ownership.release(owner) }
            }
        }
        adding.await()
        job.cancel()
        finishAdd.complete(Unit)
        job.cancelAndJoin()
        assertEquals(listOf("hash"), drops)
    }
}
