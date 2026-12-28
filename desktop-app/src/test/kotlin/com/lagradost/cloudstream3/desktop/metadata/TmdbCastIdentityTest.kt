package com.lagradost.cloudstream3.desktop.metadata

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.desktop.ui.screens.details.TmdbCastIdentity
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TmdbCastIdentityTest {
    @Test
    fun equalDisplayObjectsDoNotInheritPersonIdentity() {
        val official = ActorData(Actor("Same Name", null))
        val other = ActorData(Actor("Same Name", null))
        TmdbCastIdentity.remember(official, 42)
        assertEquals(42, TmdbCastIdentity.personId(official))
        assertNull(TmdbCastIdentity.personId(other))
        TmdbCastIdentity.remember(other, 84)
        assertEquals(42, TmdbCastIdentity.personId(official))
        assertEquals(84, TmdbCastIdentity.personId(other))
        assertEquals(2, listOf(official, other, official).distinctBy { TmdbCastIdentity.personKey(it) }.size)
    }
}
