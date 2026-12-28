package com.lagradost.cloudstream3.desktop.ui.screens.details

import com.lagradost.cloudstream3.ActorData
import java.lang.ref.WeakReference
import java.util.ArrayDeque

/** Retains TMDB person IDs on the exact returned cast objects without altering plugin ABI. */
internal object TmdbCastIdentity {
    private const val MAX_ENTRIES = 2048
    private data class Entry(val actor: WeakReference<ActorData>, val id: Int)
    private val entries = ArrayDeque<Entry>()

    private class UnverifiedKey(private val actor: ActorData) {
        override fun equals(other: Any?): Boolean = other is UnverifiedKey && actor === other.actor
        override fun hashCode(): Int = System.identityHashCode(actor)
    }

    private data class RowKey(val person: Any, val role: String?)

    fun personKey(actor: ActorData): Any = personId(actor)?.let { "tmdb:$it" } ?: UnverifiedKey(actor)
    fun rowKey(actor: ActorData): Any = RowKey(personKey(actor), actor.roleString)

    @Synchronized fun remember(actor: ActorData, id: Int?): ActorData {
        if (id == null || id <= 0 || actor.voiceActor != null) return actor
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val current = iterator.next().actor.get()
            if (current == null || current === actor) iterator.remove()
        }
        while (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast(Entry(WeakReference(actor), id))
        return actor
    }

    @Synchronized fun personId(actor: ActorData): Int? {
        if (actor.voiceActor != null) return null
        val iterator = entries.descendingIterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val current = entry.actor.get()
            if (current == null) {
                iterator.remove()
            } else if (current === actor) {
                return entry.id
            }
        }
        return null
    }
}
