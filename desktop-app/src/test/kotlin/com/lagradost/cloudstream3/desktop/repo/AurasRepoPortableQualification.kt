package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.desktop.init.initPlugins
import com.lagradost.cloudstream3.desktop.pluginworker.WorkerBackedMainAPI
import com.lagradost.common.platform.PlatformPaths
import com.lagradost.runtime.loader.ExtensionLoader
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
        try {
            runBlocking {
                val manager = DesktopRepositoryManager
                manager.initialize()
                check(manager.getSavedRepositories().isEmpty())
                initPlugins()
                val repoStart = System.nanoTime()
                checkNotNull(
                    manager.addRepositoryFromInput(
                        "https://raw.githubusercontent.com/SMRiaz-SA/Auras-Orbit-Extensions/builds/repo.json",
                    ),
                ) { "Repository addition failed" }
                val repositoryMs = (System.nanoTime() - repoStart) / 1_000_000
                val (repositoryName, plugin) = manager.getAllPlugins()
                    .single { it.second.internalName == "StreamplayForAuras" }
                val installStart = System.nanoTime()
                val installed = checkNotNull(manager.installCandidate(repositoryName, plugin, null)) { "Install failed" }
                val installMs = (System.nanoTime() - installStart) / 1_000_000
                try {
                    PluginFileUtils.requireCandidateIdentity(installed, plugin.internalName)
                    check(installed.canonicalFile.toPath().startsWith(PlatformPaths.extensionsDir.canonicalFile.toPath()))
                    check(ExtensionLoader.getLoadedPluginPath(plugin.internalName)?.canonicalFile == installed.canonicalFile)
                    val providers = APIHolder.allProviders.filterIsInstance<WorkerBackedMainAPI>()
                        .filter { it.sourcePlugin?.let(::File)?.canonicalFile == installed.canonicalFile }
                    check(providers.isNotEmpty()) { "No worker-backed provider registered" }
                    val liveReport = StringBuilder()
                    liveReport.appendLine("RepositoryMs: $repositoryMs")
                    liveReport.appendLine("InstallMs: $installMs")
                    if (System.getenv("AURAS_LIVE_CATALOGUE") == "1") {
                        val provider = providers.first { it.hasMainPage && it.mainPage.isNotEmpty() }
                        val page = provider.mainPage.first()
                        val start = System.nanoTime()
                        val home = checkNotNull(provider.getMainPage(1, MainPageRequest(page.name, page.data, page.horizontalImages)))
                        val items = home.items.flatMap { it.list }
                        check(items.isNotEmpty()) { "Live catalogue empty" }
                        liveReport.appendLine("HomeMs: ${(System.nanoTime() - start) / 1_000_000}")
                        liveReport.appendLine("HomeRows: ${home.items.size}")
                        liveReport.appendLine("HomeItems: ${items.size}")
                        val searchStart = System.nanoTime()
                        val hits = checkNotNull(provider.search(items.first().name, 1)).items
                        check(hits.isNotEmpty()) { "Live search empty" }
                        liveReport.appendLine("SearchMs: ${(System.nanoTime() - searchStart) / 1_000_000}")
                        liveReport.appendLine("SearchItems: ${hits.size}")
                        val detailStart = System.nanoTime()
                        checkNotNull(provider.load(items.first().url)) { "Live details empty" }
                        liveReport.appendLine("DetailsMs: ${(System.nanoTime() - detailStart) / 1_000_000}")
                        liveReport.appendLine("LiveCatalogue: PASS")
                    }
                    profile.resolve("qualification-result.txt").writeText(
                        "PASS\nRepository: $repositoryName\nIdentity: ${plugin.internalName}\nVersion: ${plugin.version}\n" +
                            "Archive: $installed\nSHA-256: ${PluginFileUtils.sha256(installed)}\n" +
                            "Providers: ${providers.joinToString { it.name }}\n" + liveReport,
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
