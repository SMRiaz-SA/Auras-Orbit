package com.lagradost.common.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class EpisodeMarkOwnerTest {
    @Test fun separatesOwnersAndPreservesLegacyNames() {
        assertEquals("StreamPlay", EpisodeMarkOwner.name("StreamPlay", null))
        assertNotEquals(EpisodeMarkOwner.name("StreamPlay", "first"), EpisodeMarkOwner.name("StreamPlay", "second"))
        assertNotEquals(EpisodeMarkOwner.name("StreamPlay", "first"), EpisodeMarkOwner.name("StreamPlay", null))
    }
}
