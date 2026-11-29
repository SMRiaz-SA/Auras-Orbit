package com.lagradost.cloudstream3.desktop.data.hero

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.desktop.repo.HERO_CACHE_TTL_MS
import com.lagradost.cloudstream3.desktop.repo.HERO_MISS_CACHE_TTL_MS
import com.lagradost.cloudstream3.desktop.repo.HeroCache
import com.lagradost.cloudstream3.desktop.repo.HeroMeta
import com.lagradost.cloudstream3.desktop.repo.isHeroMetaFresh
import com.lagradost.cloudstream3.desktop.repo.mergeHeroMetaPreservingArtwork
import com.lagradost.common.storage.DesktopDataStore
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeroArtworkCachePolicyTest {
    @Test
    fun positiveBackdropMetadataStaysFreshForThirtyDays() {
        val cached = heroMeta(backdropUrl = "https://image.test/backdrop.jpg", cachedAtMs = 1_000L)

        assertTrue(isHeroMetaFresh(cached, 1_000L + HERO_CACHE_TTL_MS - 1L))
        assertFalse(isHeroMetaFresh(cached, 1_000L + HERO_CACHE_TTL_MS))
    }

    @Test
    fun missingBackdropResultRetriesAfterSixHours() {
        val cached = heroMeta(backdropUrl = null, cachedAtMs = 1_000L)

        assertTrue(isHeroMetaFresh(cached, 1_000L + HERO_MISS_CACHE_TTL_MS - 1L))
        assertFalse(isHeroMetaFresh(cached, 1_000L + HERO_MISS_CACHE_TTL_MS))
    }

    @Test
    fun refreshedMetadataKeepsPreviouslyKnownBackdropWhenRefreshHasNone() {
        val previous = heroMeta(backdropUrl = "https://image.test/old.jpg", cachedAtMs = 1_000L)
            .copy(logoUrl = "https://image.test/logo.png")
        val refreshed = heroMeta(backdropUrl = null, cachedAtMs = 0L)

        assertEquals("https://image.test/old.jpg", mergeHeroMetaPreservingArtwork(refreshed, previous).backdropUrl)
        assertEquals("https://image.test/logo.png", mergeHeroMetaPreservingArtwork(refreshed, previous).logoUrl)
        assertEquals(1_000L, mergeHeroMetaPreservingArtwork(refreshed, previous).cachedAtMs)
    }

    @Test
    fun refreshedBackdropReplacesOldArtworkWithoutDroppingOtherKnownImages() {
        val previous = heroMeta(backdropUrl = "https://image.test/old.jpg", cachedAtMs = 1_000L)
            .copy(logoUrl = "https://image.test/logo.png")
        val refreshed = heroMeta(backdropUrl = "https://image.test/new.jpg", cachedAtMs = 2_000L)

        val merged = mergeHeroMetaPreservingArtwork(refreshed, previous)

        assertEquals("https://image.test/new.jpg", merged.backdropUrl)
        assertEquals("https://image.test/logo.png", merged.logoUrl)
    }

    @Test
    fun genericCacheWriteKeepsPositiveBackdropAndTimestampWhenIncomingMetadataOmitsThem() {
        val key = "hero-cache-merge-test"
        val previous = heroMeta(backdropUrl = "https://image.test/known.jpg", cachedAtMs = 1_000L)
        val incoming = heroMeta(backdropUrl = null, cachedAtMs = 0L)
        HeroCache.remove(key)

        try {
            HeroCache.put(key, previous)
            val stored = HeroCache.put(key, incoming)

            assertEquals("https://image.test/known.jpg", stored.backdropUrl)
            assertEquals(1_000L, stored.cachedAtMs)
            assertEquals(stored, HeroCache.get(key))
        } finally {
            HeroCache.remove(key)
        }
    }

    @Test
    fun coldCacheWriteMergesPersistedPositiveBackdropAndPersistsTheSameEntry() {
        val key = "hero-cache-cold-merge-${System.nanoTime()}"
        val persistedKey = "herometa_$key"
        val previousCachedAtMs = System.currentTimeMillis()
        val previous = heroMeta(backdropUrl = "https://image.test/persisted.jpg", cachedAtMs = previousCachedAtMs)
        val incoming = heroMeta(backdropUrl = null, cachedAtMs = 0L)
        HeroCache.remove(key)
        DesktopDataStore.setKey(persistedKey, previous)

        try {
            val stored = HeroCache.putAndPersist(key, incoming)

            assertEquals("https://image.test/persisted.jpg", stored.backdropUrl)
            assertEquals(previousCachedAtMs, stored.cachedAtMs)
            assertEquals(stored, DesktopDataStore.getKey<HeroMeta>(persistedKey))
        } finally {
            HeroCache.remove(key)
            DesktopDataStore.removeKey(persistedKey)
        }
    }

    @Test
    fun concurrentPersistentCacheWritesCannotEraseAUsefulBackdrop() {
        val key = "hero-cache-concurrent-merge-${System.nanoTime()}"
        val persistedKey = "herometa_$key"
        val backdrop = heroMeta(backdropUrl = "https://image.test/concurrent.jpg", cachedAtMs = 2_000L)
        val incomplete = heroMeta(backdropUrl = null, cachedAtMs = 0L)
        val start = CountDownLatch(1)
        HeroCache.remove(key)
        DesktopDataStore.removeKey(persistedKey)

        try {
            val backdropWriter = thread {
                start.await()
                repeat(20) { HeroCache.putAndPersist(key, backdrop) }
            }
            val incompleteWriter = thread {
                start.await()
                repeat(20) { HeroCache.putAndPersist(key, incomplete) }
            }
            start.countDown()
            backdropWriter.join()
            incompleteWriter.join()

            assertEquals("https://image.test/concurrent.jpg", HeroCache.get(key)?.backdropUrl)
            assertEquals("https://image.test/concurrent.jpg", DesktopDataStore.getKey<HeroMeta>(persistedKey)?.backdropUrl)
        } finally {
            HeroCache.remove(key)
            DesktopDataStore.removeKey(persistedKey)
        }
    }

    @Test
    fun lookaheadIncludesCurrentAndNextTwoAndWrapsAtEnd() {
        assertEquals(listOf(4, 0, 1), heroPrefetchIndices(itemCount = 5, currentIndex = 4))
        assertEquals(listOf(1, 2, 3), heroPrefetchIndices(itemCount = 5, currentIndex = 1))
    }

    @Test
    fun lookaheadIsBoundedByAvailableItems() {
        assertEquals(listOf(0, 1), heroPrefetchIndices(itemCount = 2, currentIndex = 0))
        assertEquals(emptyList(), heroPrefetchIndices(itemCount = 0, currentIndex = 0))
    }

    private fun heroMeta(backdropUrl: String?, cachedAtMs: Long) = HeroMeta(
        title = "Test title",
        backdropUrl = backdropUrl,
        logoUrl = null,
        tags = emptyList(),
        plot = null,
        score = null,
        year = 2026,
        type = TvType.Movie,
        contentRating = null,
        duration = null,
        cachedAtMs = cachedAtMs,
    )
}
