package com.lagradost.cloudstream3.desktop.ui.screens.player

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.desktop.ui.VideoLaunchData
import java.io.File
import java.security.MessageDigest

/** Preserve the selected instance. Legacy history without an owner is safe only when unique. */
internal object ProviderOwnership {
    fun sourceId(provider: MainAPI): String? {
        val path = provider.sourcePlugin?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path)
        val parent = file.parentFile?.name
        val identity = if (path == "built-in") {
            "builtin:built-in"
        } else {
            (parent ?: return null) + "/" + file.name
        }
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun resolve(data: VideoLaunchData): MainAPI? {
        val name = data.loadResponse?.apiName ?: data.history.apiName
        return resolve(data.provider, name, data.history.sourcePluginId, APIHolder.allProviders)
    }

    internal fun resolve(selected: MainAPI?, name: String?, sourceId: String?, registered: List<MainAPI>): MainAPI? {
        if (selected != null) return selected.takeIf { owner -> registered.any { it === owner } }
        val candidates = registered.filter { it.name == name }
        return if (sourceId != null) {
            candidates.filter { this.sourceId(it) == sourceId }.singleOrNull()
        } else {
            candidates.singleOrNull()
        }
    }
    fun markName(provider: MainAPI): String =
        com.lagradost.common.storage.EpisodeMarkOwner.name(provider.name, sourceId(provider))

    fun marks(profileId: Int, provider: MainAPI, showUrl: String): List<com.lagradost.common.storage.EpisodeWatchMark> {
        val scopedName = markName(provider)
        val marks = com.lagradost.common.storage.DesktopDataStore.getEpisodeWatchMarks(profileId, scopedName, showUrl)
        if (scopedName == provider.name || APIHolder.allProviders.count { it.name == provider.name } != 1) return marks
        return (marks + com.lagradost.common.storage.DesktopDataStore.getEpisodeWatchMarks(profileId, provider.name, showUrl))
            .distinctBy { it.episodeKey }
    }
}
