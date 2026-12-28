package com.lagradost.cloudstream3.desktop.torrent

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DesktopTorrentSelectionTest {
    private val zero = TorrServerFileStat(0, "episode-one.mp4", 100)
    private val one = TorrServerFileStat(1, "episode-two.mkv", 200)
    private val text = TorrServerFileStat(2, "readme.txt", 999)

    @Test
    fun preservesZeroAndExplicitEpisode() {
        assertEquals(zero, selectTorrentVideoFile(listOf(one, zero, text), 0))
        assertEquals(one, selectTorrentVideoFile(listOf(zero, one, text), 1))
        assertEquals(one, selectTorrentVideoFile(listOf(zero, one, text), null))
    }

    @Test
    fun supportsOneBasedServerWithoutSubstitutingInvalidEpisode() {
        val first = zero.copy(id = 1)
        val second = one.copy(id = 2)
        assertEquals(first, selectTorrentVideoFile(listOf(second, first), 0))
        assertNull(selectTorrentVideoFile(listOf(first, second), 2))
        assertNull(selectTorrentVideoFile(listOf(zero, text), 1))
        assertNull(selectTorrentVideoFile(listOf(text), null))
        assertNull(selectTorrentVideoFile(emptyList(), null))
    }

    @Test
    fun acceptsOmittedZeroOnlyWhenUnambiguous() {
        val omitted = zero.copy(id = -1)
        assertEquals(zero, selectTorrentVideoFile(listOf(omitted, one, text), 0))
        assertEquals(zero, selectTorrentVideoFile(listOf(omitted), null))
        assertNull(selectTorrentVideoFile(listOf(one, omitted), 0))
        assertNull(selectTorrentVideoFile(listOf(omitted, zero, one), 0))
        assertNull(selectTorrentVideoFile(listOf(zero, zero), null))
    }

    @Test
    fun streamReferencesExistingTorrentByHashAndPreservesZero() {
        val hash = "0123456789abcdef0123456789abcdef01234567"
        assertEquals("http://127.0.0.1:8091/stream?link=$hash&index=0&play", torrentStreamUrl("http://127.0.0.1:8091", hash, 0))
        assertFailsWith<IllegalArgumentException> { torrentStreamUrl("http://127.0.0.1:8091", "bad", 0) }
    }
}
