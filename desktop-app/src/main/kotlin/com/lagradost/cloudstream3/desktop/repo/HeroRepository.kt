package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.desktop.di.AppContainerHolder
import com.lagradost.common.collections.BoundedLruCache
import com.lagradost.common.storage.WatchHistory
import kotlinx.coroutines.flow.Flow
import com.lagradost.cloudstream3.desktop.domain.hero.repository.HeroRepository as DomainHeroRepository

data class HeroMeta(
    val title: String?,
    val backdropUrl: String?,
    val logoUrl: String?,
    val tags: List<String>?,
    val plot: String?,
    val score: String?,
    val year: Int?,
    val type: com.lagradost.cloudstream3.TvType?,
    val contentRating: String?,
    val duration: Int?,
    val cachedAtMs: Long = 0L,
)

internal const val HERO_CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000 // 30 days for successful backdrop metadata
internal const val HERO_MISS_CACHE_TTL_MS = 6L * 60 * 60 * 1000 // 6 hours for confirmed misses

internal fun isHeroMetaFresh(meta: HeroMeta, nowMs: Long): Boolean {
    if (meta.cachedAtMs <= 0L || nowMs < meta.cachedAtMs) return false
    val ttl = if (!meta.backdropUrl.isNullOrBlank()) HERO_CACHE_TTL_MS else HERO_MISS_CACHE_TTL_MS
    return nowMs - meta.cachedAtMs < ttl
}

internal fun mergeHeroMetaPreservingArtwork(refreshed: HeroMeta, previous: HeroMeta?): HeroMeta {
    if (previous == null) return refreshed
    return refreshed.copy(
        title = refreshed.title.takeIf { !it.isNullOrBlank() } ?: previous.title,
        backdropUrl = refreshed.backdropUrl.takeIf { !it.isNullOrBlank() } ?: previous.backdropUrl,
        logoUrl = refreshed.logoUrl.takeIf { !it.isNullOrBlank() } ?: previous.logoUrl,
        tags = refreshed.tags.takeIf { !it.isNullOrEmpty() } ?: previous.tags,
        plot = refreshed.plot.takeIf { !it.isNullOrBlank() } ?: previous.plot,
        score = refreshed.score.takeIf { !it.isNullOrBlank() } ?: previous.score,
        year = refreshed.year ?: previous.year,
        type = refreshed.type ?: previous.type,
        contentRating = refreshed.contentRating.takeIf { !it.isNullOrBlank() } ?: previous.contentRating,
        duration = refreshed.duration.takeIf { it != null && it > 0 } ?: previous.duration,
        cachedAtMs = refreshed.cachedAtMs.takeIf { it > 0L } ?: previous.cachedAtMs,
    )
}

object HeroCache {
    private val lock = Any()
    private val cache = BoundedLruCache<String, HeroMeta>(512)
    fun get(key: String): HeroMeta? = synchronized(lock) { cache[key] }

    /** Reads persisted metadata into memory without allowing a stale read to replace a newer write. */
    fun getOrLoadPersisted(key: String): HeroMeta? = synchronized(lock) {
        cache[key] ?: HeroMetaPersistenceStore.get(key)?.also { cache[key] = it }
    }

    fun put(key: String, meta: HeroMeta): HeroMeta = synchronized(lock) {
        val stored = mergeHeroMetaPreservingArtwork(meta, cache[key])
        cache[key] = stored
        stored
    }

    /** Serializes cache merge, persisted read, and durable write so stale writers cannot win. */
    fun putAndPersist(key: String, meta: HeroMeta): HeroMeta = synchronized(lock) {
        val memory = cache[key]
        val persisted = HeroMetaPersistenceStore.get(key)
        val previous = memory?.let { mergeHeroMetaPreservingArtwork(it, persisted) } ?: persisted
        val merged = mergeHeroMetaPreservingArtwork(meta, previous)
        val stored = merged.takeIf { it.cachedAtMs > 0L }
            ?: merged.copy(cachedAtMs = System.currentTimeMillis())
        HeroMetaPersistenceStore.put(key, stored)
        cache[key] = stored
        stored
    }

    fun remove(key: String) = synchronized(lock) {
        cache.remove(key)
        HeroMetaPersistenceStore.remove(key)
    }
}

/**
 * Backward-compatible delegation wrapper routing to the DI-managed instance in [AppContainerHolder].
 */
object HeroRepository : DomainHeroRepository {
    typealias HeroUpdate = DomainHeroRepository.HeroUpdate

    private val delegate: DomainHeroRepository
        get() = AppContainerHolder.container.heroRepository

    override fun cleanHeroTitle(title: String): String = delegate.cleanHeroTitle(title)

    override suspend fun prefetchTopHistory(topHistory: List<WatchHistory>, providers: List<MainAPI>) =
        delegate.prefetchTopHistory(topHistory, providers)

    override fun prefetchHeroItem(provider: MainAPI?, item: SearchResponse): Flow<DomainHeroRepository.HeroUpdate> =
        delegate.prefetchHeroItem(provider, item)
}
