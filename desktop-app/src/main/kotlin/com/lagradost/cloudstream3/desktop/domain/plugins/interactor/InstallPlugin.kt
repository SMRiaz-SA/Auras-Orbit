package com.lagradost.cloudstream3.desktop.domain.plugins.interactor

import com.lagradost.cloudstream3.desktop.domain.plugins.repository.PluginRepository
import com.lagradost.cloudstream3.desktop.repo.SitePlugin
import java.io.File

class InstallPlugin(
    private val repository: PluginRepository,
) {
    suspend fun await(repoName: String, plugin: SitePlugin, currentJar: File? = null): File? {
        val jar = repository.installCandidate(repoName, plugin, currentJar)
        if (jar != null) {
            repository.incrementSyncGeneration()
        }
        return jar
    }
}
