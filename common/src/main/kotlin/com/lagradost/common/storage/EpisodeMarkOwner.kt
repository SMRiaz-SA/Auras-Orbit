package com.lagradost.common.storage

/** Keep the existing database key while separating marks for distinct plugin archives. */
object EpisodeMarkOwner {
    fun name(providerName: String, sourceId: String?): String =
        if (sourceId == null) providerName else "$providerName\u001f$sourceId"
}
