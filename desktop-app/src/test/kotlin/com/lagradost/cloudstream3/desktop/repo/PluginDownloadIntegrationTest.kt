package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.common.logging.LogBuffer
import com.lagradost.common.net.NetworkTrafficBuffer
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PluginDownloadIntegrationTest {
    @Test
    fun `repository diagnostics redact credentialed URLs and response details`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/repo/path-secret") { exchange ->
            val bytes = "{\"name\":\"repository_body_secret\"".toByteArray()
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/plugins/path-secret") { exchange ->
            val bytes = "[{\"name\":\"plugin_body_secret\"".toByteArray()
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val firstEntryId = LogBuffer.getSnapshot().maxOfOrNull { it.id } ?: 0L
        val firstNetworkEntryId = NetworkTrafficBuffer.getSnapshot().maxOfOrNull { it.id } ?: 0L
        val base = "http://repo_user:repo_password_secret@127.0.0.1:${server.address.port}"
        try {
            assertEquals(null, PluginNetworkClient.fetchRepository("$base/repo/path-secret?token=repo_query_secret#repo_fragment_secret"))
            assertEquals(null, PluginNetworkClient.fetchPlugins("$base/plugins/path-secret?key=plugin_query_secret#plugin_fragment_secret"))

            val exported = LogBuffer.exportLogsAsText(LogBuffer.getSnapshot().filter { it.id > firstEntryId })
            val exportedTraffic = NetworkTrafficBuffer.exportAsText(
                NetworkTrafficBuffer.getSnapshot().filter { it.id > firstNetworkEntryId },
            )
            assertTrue(exported.contains("127.0.0.1"), "sanitized diagnostics should retain endpoint host")
            listOf(
                "repo_user",
                "repo_password_secret",
                "repo_query_secret",
                "repo_fragment_secret",
                "repo_body_secret",
                "plugin_query_secret",
                "plugin_fragment_secret",
                "plugin_body_secret",
            ).forEach { secret -> assertFalse(exported.contains(secret), "log export leaked $secret") }
            listOf(
                "repo_user",
                "repo_password_secret",
                "repo_query_secret",
                "repo_fragment_secret",
                "plugin_query_secret",
                "plugin_fragment_secret",
            ).forEach { secret -> assertFalse(exportedTraffic.contains(secret), "network log export leaked $secret") }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `relative plugin lists resolve against final URL after repository redirect`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = CopyOnWriteArrayList<String>()
        val base = "http://127.0.0.1:${server.address.port}"
        server.createContext("/short/aura") { exchange ->
            requests += exchange.requestURI.path
            exchange.responseHeaders.add("Location", "$base/repositories/aura/repo.json")
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_MOVED_TEMP, -1)
            exchange.close()
        }
        server.createContext("/repositories/aura/repo.json") { exchange ->
            requests += exchange.requestURI.path
            val bytes = """{"name":"Auras Fixture","pluginLists":["plugins.json"]}""".toByteArray()
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/repositories/aura/plugins.json") { exchange ->
            requests += exchange.requestURI.path
            val bytes = """[{"name":"StreamPlay Fixture","internalName":"StreamPlayFixture","url":"streamplay.cs3","version":743,"status":1}]""".toByteArray()
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val repository = assertNotNull(PluginNetworkClient.fetchRepository("$base/short/aura"))
            val pluginListUrl = "$base/repositories/aura/plugins.json"
            assertEquals(pluginListUrl, repository.pluginLists.single())
            val plugins = assertNotNull(PluginNetworkClient.fetchPlugins(pluginListUrl))

            assertEquals(1, plugins.size)
            assertEquals("StreamPlayFixture", plugins.single().internalName)
            assertEquals("$base/repositories/aura/streamplay.cs3", plugins.single().url)
            assertEquals(
                listOf("/short/aura", "/repositories/aura/repo.json", "/repositories/aura/plugins.json"),
                requests,
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `remote repository traffic requires HTTPS while loopback HTTP remains available`() {
        assertFalse(PluginNetworkClient.isAllowedRepositoryUrl("http://repo.example/plugins.json"))
        assertFalse(PluginNetworkClient.isAllowedRepositoryUrl("http://192.0.2.10/plugins.json"))
        assertTrue(PluginNetworkClient.isAllowedRepositoryUrl("https://repo.example/plugins.json"))
        assertTrue(PluginNetworkClient.isAllowedRepositoryUrl("http://127.0.0.1:8080/plugins.json"))
        assertTrue(PluginNetworkClient.isAllowedRepositoryUrl("http://localhost:8080/plugins.json"))
    }

    @Test
    fun `remote HTTPS redirects cannot downgrade to loopback HTTP`() {
        assertFalse(
            PluginNetworkClient.isAllowedRepositoryRequest(
                "http://127.0.0.1:8080/plugins.json",
                "https://repo.example/plugins.json",
            ),
        )
        assertFalse(
            PluginNetworkClient.isAllowedRepositoryRequest(
                "https://localhost/plugins.json",
                "https://repo.example/plugins.json",
            ),
        )
        assertTrue(
            PluginNetworkClient.isAllowedRepositoryRequest(
                "http://127.0.0.1:8080/plugins.json",
                "http://localhost:8080/repo.json",
            ),
        )
        assertTrue(
            PluginNetworkClient.isAllowedRepositoryRequest(
                "https://cdn.example/plugins.json",
                "http://localhost:8080/repo.json",
            ),
        )
    }

    @Test
    fun `repository input parser rejects remote HTTP`() = runBlocking {
        assertEquals(null, PluginNetworkClient.parseRepoUrl("http://repo.example/repo.json"))
        assertEquals(
            "http://127.0.0.1:8080/repo.json",
            PluginNetworkClient.parseRepoUrl("http://127.0.0.1:8080/repo.json"),
        )
        assertEquals(
            "https://repo.example/repo.json",
            PluginNetworkClient.parseRepoUrl("https://repo.example/repo.json"),
        )
    }

    @Test
    fun `repository manifests cannot point plugin lists at remote HTTP`() {
        assertEquals(
            "https://repo.example/plugins.json",
            PluginNetworkClient.resolveUrl("https://repo.example/repo.json", "plugins.json"),
        )
        assertEquals(
            "http://127.0.0.1:8080/plugins.json",
            PluginNetworkClient.resolveUrl("http://127.0.0.1:8080/repo.json", "plugins.json"),
        )
        assertFailsWith<IllegalArgumentException> {
            PluginNetworkClient.resolveUrl("https://repo.example/repo.json", "http://repo.example/plugins.json")
        }
        assertFailsWith<IllegalArgumentException> {
            PluginNetworkClient.resolveUrl("https://repo.example/repo.json", "http://127.0.0.1:8080/plugins.json")
        }
    }

    @Test
    fun `corrupt primary download falls back to a verified mirror`() = runBlocking {
        val pluginBytes = testPluginArchive()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = CopyOnWriteArrayList<String>()
        server.createContext("/primary.jar") { exchange ->
            requests += exchange.requestURI.path
            val bytes = "corrupt package".toByteArray()
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/mirror.jar") { exchange ->
            requests += exchange.requestURI.path
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, pluginBytes.size.toLong())
            exchange.responseBody.use { it.write(pluginBytes) }
        }
        server.start()

        val directory = Files.createTempDirectory("plugin-download-mirror-test").toFile()
        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val pluginFile = File(directory, "Fixture.jar")
            val plugin = SitePlugin(
                name = "Fixture",
                internalName = "Fixture",
                url = "$baseUrl/primary.jar",
                version = 1,
                fileHash = hash(pluginBytes),
            )
            val mirror = plugin.copy(url = "$baseUrl/mirror.jar")
            val candidateUrls = listOf(plugin.url) + PluginFileUtils.alternatePluginUrls(plugin, listOf("Mirror" to mirror))

            val downloaded = PluginFileUtils.downloadPlugin(
                plugin,
                pluginFile,
                candidateUrls,
                client,
            )

            assertEquals(pluginFile.canonicalFile, assertNotNull(downloaded).canonicalFile)
            assertContentEquals(pluginBytes, pluginFile.readBytes())
            assertEquals(listOf("/primary.jar", "/mirror.jar"), requests)
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            server.stop(0)
            directory.deleteRecursively()
        }
    }

    @Test
    fun `remote HTTP precompiled sidecar is rejected and stale cache artifacts are removed`() = runBlocking {
        val pluginBytes = testPluginArchive()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/fixture.jar") { exchange ->
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, pluginBytes.size.toLong())
            exchange.responseBody.use { it.write(pluginBytes) }
        }
        server.start()

        val directory = Files.createTempDirectory("plugin-download-sidecar-policy-test").toFile()
        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        try {
            val pluginFile = File(directory, "Fixture.jar")
            val sidecar = File(directory, "Fixture-jvm.jar").apply { writeText("installed JVM sidecar") }
            val sidecarIdentity = File(sidecar.path + ".identity").apply { writeText("old source identity") }
            val sourceIdentity = File(pluginFile.path + ".identity").apply { writeText("obsolete marker") }
            val secureCache = File(directory, "Fixture-secure.jar").apply { writeText("old secure cache") }
            val secureIdentity = File(secureCache.path + ".identity").apply { writeText("old source identity") }
            val oldDexPackage = File(directory, "Fixture.cs3").apply { writeText("old source archive") }
            val oldExtractedDex = File(directory, "Fixture.dex").apply { writeText("old extracted dex") }
            val plugin = SitePlugin(
                name = "Fixture",
                internalName = "Fixture",
                url = "http://127.0.0.1:${server.address.port}/fixture.jar",
                jarUrl = "http://repo.example/fixture-jvm.jar",
                version = 1,
                fileHash = hash(pluginBytes),
                jarHash = hash(pluginBytes),
            )

            val downloaded = PluginFileUtils.downloadPlugin(plugin, pluginFile, listOf(plugin.url), client)

            assertEquals(pluginFile.canonicalFile, assertNotNull(downloaded).canonicalFile)
            assertContentEquals(pluginBytes, pluginFile.readBytes())
            assertFalse(sidecar.exists())
            assertFalse(sidecarIdentity.exists())
            assertFalse(sourceIdentity.exists())
            assertFalse(secureCache.exists())
            assertFalse(secureIdentity.exists())
            assertFalse(oldDexPackage.exists())
            assertFalse(oldExtractedDex.exists())
            assertEquals(
                listOf("Fixture.jar"),
                directory.listFiles().orEmpty()
                    .filter { it.extension.lowercase() in setOf("jar", "cs3", "dex") }
                    .map { it.name }
                    .sorted(),
            )
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            server.stop(0)
            directory.deleteRecursively()
        }
    }

    @Test
    fun `precompiled sidecar and identity are committed against the replacement package`() = runBlocking {
        val pluginBytes = testPluginArchive()
        val jvmBytes = testPluginArchive()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/fixture.jar") { exchange ->
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, pluginBytes.size.toLong())
            exchange.responseBody.use { it.write(pluginBytes) }
        }
        server.createContext("/fixture-jvm.jar") { exchange ->
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, jvmBytes.size.toLong())
            exchange.responseBody.use { it.write(jvmBytes) }
        }
        server.start()

        val directory = Files.createTempDirectory("plugin-download-precompiled-cache-test").toFile()
        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val pluginFile = File(directory, "Fixture.jar")
            val plugin = SitePlugin(
                name = "Fixture",
                internalName = "Fixture",
                url = "$baseUrl/fixture.jar",
                jarUrl = "$baseUrl/fixture-jvm.jar",
                version = 1,
                fileHash = hash(pluginBytes),
                jarHash = hash(jvmBytes),
            )

            val downloaded = PluginFileUtils.downloadPlugin(plugin, pluginFile, listOf(plugin.url), client)

            val sidecar = File(directory, "Fixture-jvm.jar")
            val identity = File(sidecar.path + ".identity")
            assertEquals(pluginFile.canonicalFile, assertNotNull(downloaded).canonicalFile)
            assertContentEquals(pluginBytes, pluginFile.readBytes())
            assertTrue(sidecar.isFile)
            assertTrue(identity.isFile)
            val identityParts = identity.readText().split(':')
            assertEquals(3, identityParts.size)
            assertEquals(hash(pluginFile.readBytes()).removePrefix("sha256-"), identityParts[1])
            assertEquals(hash(sidecar.readBytes()).removePrefix("sha256-"), identityParts[2])
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            server.stop(0)
            directory.deleteRecursively()
        }
    }

    @Test
    fun `alternate plugin urls require the same identity and verified hash`() {
        val plugin = SitePlugin(
            name = "Fixture",
            internalName = "Fixture",
            url = "https://primary.example/fixture.jar",
            version = 1,
            fileHash = "sha256-expected",
        )
        val matchingMirror = plugin.copy(url = "https://mirror.example/fixture.jar")
        val wrongIdentity = plugin.copy(internalName = "Other", url = "https://mirror.example/other.jar")
        val wrongHash = plugin.copy(url = "https://mirror.example/wrong-hash.jar", fileHash = "sha256-other")
        val insecureMirror = plugin.copy(url = "ftp://mirror.example/fixture.jar")

        assertEquals(
            listOf(matchingMirror.url),
            PluginFileUtils.alternatePluginUrls(
                plugin,
                listOf(
                    "Mirror" to matchingMirror,
                    "Other identity" to wrongIdentity,
                    "Wrong hash" to wrongHash,
                    "Insecure scheme" to insecureMirror,
                ),
            ),
        )
    }

    @Test
    fun `failed primary and mirror preserve installed plugin and remove temp files`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/primary.jar") { exchange ->
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_UNAVAILABLE, -1)
            exchange.close()
        }
        server.createContext("/mirror.jar") { exchange ->
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_UNAVAILABLE, -1)
            exchange.close()
        }
        server.start()

        val directory = Files.createTempDirectory("plugin-download-failure-test").toFile()
        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val pluginFile = File(directory, "Fixture.jar").apply { writeText("installed version") }
            val plugin = SitePlugin(
                name = "Fixture",
                internalName = "Fixture",
                url = "$baseUrl/primary.jar",
                version = 2,
            )

            assertEquals(
                null,
                PluginFileUtils.downloadPlugin(
                    plugin,
                    pluginFile,
                    listOf(plugin.url, "$baseUrl/mirror.jar"),
                    client,
                ),
            )

            assertEquals("installed version", pluginFile.readText())
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            server.stop(0)
            directory.deleteRecursively()
        }
    }

    @Test
    fun invalidDexCandidateNeverReplacesInstalledPluginOrCache() = runBlocking {
        val pluginBytes = ByteArrayOutputStream().use { buffer ->
            ZipOutputStream(buffer).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write("""{"name":"Fixture","internalName":"Fixture","version":2}""".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("classes.dex"))
                zip.write("not a valid DEX".toByteArray())
                zip.closeEntry()
            }
            buffer.toByteArray()
        }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/candidate.cs3") { exchange ->
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, pluginBytes.size.toLong())
            exchange.responseBody.use { it.write(pluginBytes) }
        }
        server.start()
        val directory = Files.createTempDirectory("orbit-staged-invalid-dex-").toFile()
        val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()
        try {
            val source = File(directory, "Fixture.jar").apply { writeText("old source") }
            val sidecar = File(directory, "Fixture-jvm.jar").apply { writeText("old cache") }
            val marker = File(sidecar.path + ".identity").apply { writeText("old identity") }
            val plugin = SitePlugin(
                name = "Fixture",
                internalName = "Fixture",
                url = "http://127.0.0.1:" + server.address.port + "/candidate.cs3",
                version = 2,
                fileHash = hash(pluginBytes),
            )
            val failure = assertFailsWith<PluginFileUtils.ConversionFailure> {
                PluginFileUtils.downloadPlugin(plugin, source, listOf(plugin.url), client)
            }
            assertTrue(failure.message.orEmpty().contains("DEX conversion"))
            assertEquals("old source", source.readText())
            assertEquals("old cache", sidecar.readText())
            assertEquals("old identity", marker.readText())
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            server.stop(0)
            directory.deleteRecursively()
        }
    }

    @Test
    fun interruptedDownloadPreservesInstalledVersion() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/partial.cs3") { exchange ->
            try {
                exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, 1024)
                exchange.responseBody.write(byteArrayOf(1, 2, 3))
            } finally {
                exchange.close()
            }
        }
        server.start()
        val directory = Files.createTempDirectory("plugin-interrupted-test").toFile()
        val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        try {
            val installed = directory.resolve("StreamPlay.jar").apply { writeText("working") }
            val plugin = SitePlugin(
                name = "StreamPlay",
                internalName = "StreamPlay",
                version = 2,
                url = "http://127.0.0.1:${server.address.port}/partial.cs3",
            )
            assertEquals(null, PluginFileUtils.downloadPlugin(plugin, installed, listOf(plugin.url), client))
            assertEquals("working", installed.readText())
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            server.stop(0)
            directory.deleteRecursively()
        }
    }

    private fun testPluginArchive(): ByteArray = ByteArrayOutputStream().use { output ->
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write("""{"name":"Fixture","internalName":"Fixture","version":1}""".toByteArray())
            zip.closeEntry()
        }
        output.toByteArray()
    }

    private fun hash(bytes: ByteArray): String = "sha256-" + java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
