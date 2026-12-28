package com.lagradost.common.storage

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WatchHistoryProvenanceTest {
    private val mapper = jacksonObjectMapper()

    @Test
    fun legacyHistoryWithoutSourceRemainsReadable() {
        val json = """{"parentId":"id","showName":"Movie","showUrl":"url","apiName":"Provider","position":12,"duration":60}"""
        val history = mapper.readValue<WatchHistory>(json)
        assertNull(history.sourcePluginId)
        assertEquals(12L, history.position)
    }

    @Test
    fun sourceIdentitySurvivesRoundTrip() {
        val history = WatchHistory(
            parentId = "id", showName = "Movie", showUrl = "url", apiName = "Provider",
            posterUrl = null, episodeThumbnailUrl = null, screenshotUrl = null,
            episode = null, season = null, episodeId = null, position = 12, duration = 60,
            sourcePluginId = "source-id",
        )
        assertEquals("source-id", mapper.readValue<WatchHistory>(mapper.writeValueAsString(history)).sourcePluginId)
    }
}
