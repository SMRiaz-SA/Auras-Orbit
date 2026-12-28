package com.lagradost.cloudstream3.desktop.ui.screens.player

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.util.LinkedHashMap

object LinkCache {
    /** Provider payloads are opaque and may be identical across owners, titles or profiles. */
    class Key(val provider: MainAPI, val profileId: Int, val showUrl: String, val episodeId: String) {
        override fun equals(other: Any?): Boolean =
            other is Key && provider === other.provider && profileId == other.profileId &&
                showUrl == other.showUrl && episodeId == other.episodeId

        override fun hashCode(): Int =
            31 * (31 * (31 * System.identityHashCode(provider) + profileId) + showUrl.hashCode()) + episodeId.hashCode()
    }
    data class CachedLinks(
        val links: List<ExtractorLink>,
        val subtitles: List<SubtitleFile>,
        val timestampNanos: Long,
    )

    private const val CACHE_DURATION_NANOS = 5 * 60 * 1_000_000_000L // 5 minutes
    private const val MAX_ENTRIES = 20
    private val cache = object : LinkedHashMap<Key, CachedLinks>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, CachedLinks>?): Boolean =
            size > MAX_ENTRIES
    }

    @Synchronized
    fun get(key: Key): CachedLinks? {
        val entry = cache[key] ?: return null
        if (System.nanoTime() - entry.timestampNanos >= CACHE_DURATION_NANOS) {
            cache.remove(key)
            return null
        }
        return entry
    }

    @Synchronized
    fun remove(key: Key) {
        cache.remove(key)
    }

    @Synchronized
    fun clearAll() {
        cache.clear()
    }

    @Synchronized
    fun set(key: Key, links: List<ExtractorLink>, subtitles: List<SubtitleFile>) {
        val now = System.nanoTime()

        cache.entries.removeIf { now - it.value.timestampNanos >= CACHE_DURATION_NANOS }
        cache[key] = CachedLinks(
            links = links.toList(),
            subtitles = subtitles.toList(),
            timestampNanos = now,
        )
    }
}
