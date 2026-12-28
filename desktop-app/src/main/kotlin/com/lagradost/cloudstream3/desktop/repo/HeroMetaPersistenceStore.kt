package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.common.storage.DesktopDataStore
import java.util.LinkedHashMap

private const val MAX_PERSISTED_HERO_CACHE_ENTRIES = 512
private const val MAX_PERSISTED_HERO_CACHE_KEY_LENGTH = 2048
private const val HERO_CACHE_KEY_PREFIX = "herometa_"

/** Bounded durable store for hero metadata and backdrop URLs. */
internal object HeroMetaPersistenceStore {
    private val lock = Any()
    private val entries = LinkedHashMap<String, Long>()
    private var initialized = false

    fun get(cacheKey: String): HeroMeta? {
        val storageKey = storageKey(cacheKey) ?: return null
        synchronized(lock) {
            ensureBoundedLocked()
            val meta = DesktopDataStore.getKey<HeroMeta>(storageKey) ?: return null
            if (shouldRetain(meta, System.currentTimeMillis())) return meta
            DesktopDataStore.removeKey(storageKey)
            entries.remove(storageKey)
            return null
        }
    }

    fun put(cacheKey: String, meta: HeroMeta) {
        val storageKey = storageKey(cacheKey) ?: return
        synchronized(lock) {
            ensureBoundedLocked()
            val updated = LinkedHashMap(entries)
            updated[storageKey] = meta.cachedAtMs
            val removedKeys = buildSet {
                while (updated.size > MAX_PERSISTED_HERO_CACHE_ENTRIES) {
                    val oldestKey = updated.minByOrNull { it.value }?.key ?: break
                    updated.remove(oldestKey)
                    add(oldestKey)
                }
            }
            DesktopDataStore.setKeys(mapOf(storageKey to meta), removedKeys)
            entries.clear()
            entries.putAll(updated)
        }
    }

    fun remove(cacheKey: String) {
        val storageKey = storageKey(cacheKey) ?: return
        synchronized(lock) {
            DesktopDataStore.removeKey(storageKey)
            entries.remove(storageKey)
        }
    }

    private fun storageKey(cacheKey: String): String? {
        val key = "$HERO_CACHE_KEY_PREFIX$cacheKey"
        return key.takeIf { it.length <= MAX_PERSISTED_HERO_CACHE_KEY_LENGTH }
    }

    private fun ensureBoundedLocked() {
        if (initialized) return
        val now = System.currentTimeMillis()
        val allKeys = DesktopDataStore.getAllKeysWithPrefix(HERO_CACHE_KEY_PREFIX)
        val retained = allKeys.mapNotNull { key ->
            val meta = DesktopDataStore.getKey<HeroMeta>(key)
            if (meta == null || !shouldRetain(meta, now)) null else key to meta.cachedAtMs
        }.sortedByDescending { it.second }.take(MAX_PERSISTED_HERO_CACHE_ENTRIES)
        val retainedKeys = retained.mapTo(HashSet()) { it.first }
        val removedKeys = allKeys.filterNot(retainedKeys::contains).toSet()
        if (removedKeys.isNotEmpty()) DesktopDataStore.setKeys(emptyMap(), removedKeys)
        entries.clear()
        retained.forEach { (key, timestamp) -> entries[key] = timestamp }
        initialized = true
    }

    private fun shouldRetain(meta: HeroMeta, nowMs: Long): Boolean =
        meta.cachedAtMs > 0L &&
            (!meta.backdropUrl.isNullOrBlank() || isHeroMetaFresh(meta, nowMs))
}
