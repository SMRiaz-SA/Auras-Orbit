package com.lagradost.cloudstream3.desktop

import com.lagradost.cloudstream3.desktop.network.DesktopCookieJar
import com.lagradost.common.storage.DesktopBookmark
import com.lagradost.common.storage.DesktopDataStore
import com.lagradost.common.storage.FollowedShow
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/** Real multi-JVM acceptance: no network requests or user profile access. */
object SharedDataConsistencyProof {
    private const val profile = 99
    private const val key = "audit_setting"
    private val url = "https://example.invalid/".toHttpUrl()

    private fun cookie(name: String, persistent: Boolean): Cookie {
        val builder = Cookie.Builder().name(name).value("fixture").hostOnlyDomain(url.host).path("/")
        if (persistent) builder.expiresAt(System.currentTimeMillis() + 3_600_000)
        return builder.build()
    }

    private fun await(file: File) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!file.isFile) {
            check(System.nanoTime() < deadline) { "Missing child signal: ${file.name}" }
            Thread.sleep(25)
        }
    }

    private fun child(root: File, role: String) {
        val jar = DesktopCookieJar()
        DesktopDataStore.init()
        val bookmark = DesktopBookmark("fixture", "Fixture", url.toString(), "Fixture", null)
        val followed = FollowedShow(profile, "Fixture", url.toString(), "Fixture")
        when (role) {
            "writer" -> {
                DesktopDataStore.setKeys(mapOf(key to "old", "$profile/initial" to "old"))
                DesktopDataStore.addBookmark(bookmark, profile)
                DesktopDataStore.followShow(followed)
                root.resolve("writer.ready").writeText("ready")
                await(root.resolve("reader.ready"))
                jar.saveFromResponse(url, listOf(cookie("writer", true)))
                DesktopDataStore.setKey(key, "new")
                DesktopDataStore.deleteProfileData(profile, emptyMap())
                root.resolve("writer.done").writeText("done")
            }
            "reader" -> {
                check(DesktopDataStore.getKey<String>(key) == "old")
                check(!DesktopDataStore.isProfileDeleted(profile))
                root.resolve("reader.ready").writeText("ready")
                await(root.resolve("writer.done"))
                check(DesktopDataStore.getKey<String>(key) == "new")
                check(DesktopDataStore.isProfileDeleted(profile))
                check(runCatching { DesktopDataStore.setKey("$profile/resurrected", "bad") }.isFailure)
                DesktopDataStore.addBookmark(bookmark, profile)
                DesktopDataStore.followShow(followed)
                check(runCatching { DesktopDataStore.createCustomList("Fixture", profile) }.isFailure)
                jar.saveFromResponse(url, listOf(cookie("reader", false)))
                check(jar.loadForRequest(url).map { it.name }.toSet() == setOf("writer", "reader"))
            }
            "observer" -> {
                check(DesktopDataStore.getKey<String>(key) == "new")
                check(DesktopDataStore.isProfileDeleted(profile))
                check(DesktopDataStore.getKey<String>("$profile/resurrected") == null)
                check(DesktopDataStore.getKey<String>("$profile/initial") == null)
                check(DesktopDataStore.getBookmarks(profile).isEmpty())
                check(DesktopDataStore.getFollowedShows(profile).isEmpty())
                check(jar.loadForRequest(url).map { it.name }.toSet() == setOf("writer", "reader"))
                check(jar.removeSessionCookies())
                check(jar.loadForRequest(url).single().name == "writer")
                check(jar.removeAllCookies())
                check(!jar.removeAllCookies())
            }
            else -> error("Unknown fixture role")
        }
        println("SHARED_DATA_CHILD_PASSED $role")
    }

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size == 2) {
            child(File(args[0]), args[1])
            return
        }
        require(args.isEmpty())
        val root = Files.createTempDirectory("orbit-shared-data-proof-").toFile()
        val processes = mutableListOf<Process>()
        try {
            val cp = root.resolve("classpath.jar")
            val manifest = Manifest().apply {
                mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
                mainAttributes[Attributes.Name.CLASS_PATH] = System.getProperty("java.class.path")
                    .split(File.pathSeparator).filter(String::isNotBlank)
                    .joinToString(" ") { File(it).absoluteFile.toURI().toASCIIString() }
            }
            JarOutputStream(cp.outputStream(), manifest).close()
            val java = File(System.getProperty("java.home"), "bin/java.exe")
            fun launch(role: String): Process = ProcessBuilder(
                java.absolutePath,
                "-Dauras.data.dir=${root.absolutePath}",
                "-Dauras.logs.dir=${root.resolve("logs").absolutePath}",
                "-cp",
                cp.absolutePath,
                javaClass.name,
                root.absolutePath,
                role,
            ).directory(root).redirectErrorStream(true).redirectOutput(root.resolve("$role.log"))
                .apply {
                    environment()["APPDATA"] = root.resolve("roaming").absolutePath
                    environment()["LOCALAPPDATA"] = root.resolve("local").absolutePath
                }.start().also { processes.add(it) }
            fun collect(process: Process, role: String) {
                val log = root.resolve("$role.log")
                check(process.waitFor(45, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    "$role failed: ${log.readText().takeLast(3000)}"
                }
                check(log.readText().contains("SHARED_DATA_CHILD_PASSED $role"))
                print(log.readText())
            }
            val writer = launch("writer")
            await(root.resolve("writer.ready"))
            val reader = launch("reader")
            collect(reader, "reader")
            collect(writer, "writer")
            collect(launch("observer"), "observer")
            println("SHARED_DATA_CONSISTENCY_PROOF_PASSED")
        } finally {
            processes.forEach { if (it.isAlive) it.destroyForcibly().waitFor(10, TimeUnit.SECONDS) }
            root.deleteRecursively()
        }
    }
}
