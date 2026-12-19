package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.desktop.init.initPlugins
import com.lagradost.cloudstream3.desktop.pluginworker.WorkerBackedMainAPI
import com.lagradost.cloudstream3.desktop.pluginworker.DesktopPluginSecurity
import com.lagradost.common.platform.PlatformPaths
import com.lagradost.runtime.loader.ExtensionLoader
import com.lagradost.runtime.security.PluginIsolationPolicy
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Entry point for an isolated copy of the packaged launcher. Add the compiled test
 * classes to that copy's launcher classpath and point its mainclass at this object.
 * Worker launches delegate to the normal application entry point.
 */
object AurasRepoPortableQualification {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.firstOrNull() in setOf("--auras-plugin-worker", "--auras-dex-conversion-worker")) {
            com.lagradost.cloudstream3.desktop.main(args)
            return
        }
        val exitCode = try {
            qualify(args)
            0
        } catch (failure: Throwable) {
            failure.printStackTrace()
            1
        }
        // Desktop libraries may retain non-daemon threads after qualification.
        kotlin.system.exitProcess(exitCode)
    }

    private fun qualify(args: Array<String>) {
        check(args.contentEquals(arrayOf("--qualify-auras-repo"))) { "Qualification argument required" }
        val profile = File(requireNotNull(System.getenv("AURAS_QUALIFICATION_PROFILE"))).canonicalFile
        check(profile.isDirectory && profile.list()?.isEmpty() == true) { "Profile must be an existing empty directory" }
        check(ProcessHandle.current().info().command().orElse("").let { File(it).name.equals("Auras-Orbit.exe", true) }) {
            "Qualification requires the packaged launcher"
        }
        System.setProperty("auras.data.dir", profile.absolutePath)
        check(PlatformPaths.appDataDir.canonicalFile == profile)
        System.setProperty(PluginIsolationPolicy.PROPERTY, "true")
        DesktopPluginSecurity.initialize()
        check(PluginIsolationPolicy.requiresAppContainer) { "Strict isolation must be enabled" }
        try {
            runBlocking {
                val manager = DesktopRepositoryManager
                manager.initialize()
                check(manager.getSavedRepositories().isEmpty())
                initPlugins()
                checkNotNull(manager.addRepositoryFromInput(
                    "https://raw.githubusercontent.com/SMRiaz-SA/Auras-Orbit-Extensions/builds/repo.json",
                )) { "Repository addition failed" }
                val (repositoryName, plugin) = manager.getAllPlugins()
                    .single { it.second.internalName == "StreamplayForAuras" }
                val installed = checkNotNull(manager.installCandidate(repositoryName, plugin, null)) { "Install failed" }
                try {
                    PluginFileUtils.requireCandidateIdentity(installed, plugin.internalName)
                    check(installed.canonicalFile.toPath().startsWith(PlatformPaths.extensionsDir.canonicalFile.toPath()))
                    check(ExtensionLoader.getLoadedPluginPath(plugin.internalName)?.canonicalFile == installed.canonicalFile)
                    val providers = APIHolder.allProviders.filterIsInstance<WorkerBackedMainAPI>()
                        .filter { it.sourcePlugin?.let(::File)?.canonicalFile == installed.canonicalFile }
                    check(providers.isNotEmpty()) { "No isolated provider registered" }
                    profile.resolve("qualification-result.txt").writeText(
                        "PASS\nRepository: $repositoryName\nIdentity: ${plugin.internalName}\nVersion: ${plugin.version}\n" +
                            "Archive: $installed\nSHA-256: ${PluginFileUtils.sha256(installed)}\n" +
                            "Providers: ${providers.joinToString { it.name }}\n",
                    )
                } finally {
                    ExtensionLoader.unloadPlugin(installed.absolutePath)
                }
            }
        } catch (failure: Throwable) {
            profile.resolve("qualification-failure.txt").writeText(failure.stackTraceToString())
            throw failure
        }
    }
}
