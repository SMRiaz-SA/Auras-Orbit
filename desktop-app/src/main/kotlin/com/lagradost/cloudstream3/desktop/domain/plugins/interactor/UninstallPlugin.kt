package com.lagradost.cloudstream3.desktop.domain.plugins.interactor

import com.lagradost.cloudstream3.desktop.domain.plugins.repository.PluginRepository
import com.lagradost.cloudstream3.desktop.repo.PluginFileUtils
import com.lagradost.runtime.loader.ExtensionLoader
import java.io.File

class UninstallPlugin(
    private val repository: PluginRepository,
) {
    suspend fun await(file: File, internalName: String, name: String): Boolean {
        try {
            return com.lagradost.cloudstream3.desktop.repo.PluginMutationLock.own(repository.getExtensionsDir()) {
                com.lagradost.cloudstream3.desktop.repo.PluginRecoveryJournal.requireNoPendingRecovery(repository.getExtensionsDir())
                PluginFileUtils.removeOwnedArtifacts(
                    root = repository.getExtensionsDir(),
                    files = PluginFileUtils.pluginArtifactFiles(file),
                    before = { ExtensionLoader.unloadPlugin(file.absolutePath) },
                    afterRestore = { if (file.isFile) ExtensionLoader.loadAndInit(file) },
                )
                ExtensionLoader.removeTrusted(file, internalName, manifestName = name)
                repository.incrementSyncGeneration()
                true
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return false
        }
    }
}
