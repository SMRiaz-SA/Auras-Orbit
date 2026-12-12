package com.lagradost.cloudstream3.desktop.pluginbrowser

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.desktop.pluginworker.PluginProviderWorkerMain
import org.example.orbitworker.WorkerBrowserFixturePlugin
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.system.exitProcess

/** The opt-in worker entry exists in test sources only; no installed app opt-in. */
object BrowserWorkerDevelopmentMain {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 4)
        val profile = Path.of(args[2])
        System.setProperty("auras.data.dir", profile.toString())
        Files.createDirectories(profile)
        val work = Files.createDirectory(profile.resolve("browser"))
        val callbacks = Executors.newSingleThreadExecutor()
        try {
            InlineWebViewWorkerScope(Path.of(args[3]), work, profile, callbacks) { operation, failure ->
                System.err.println("Fixture browser failure: $operation: ${failure.javaClass.simpleName}")
            }.use { scope ->
                PluginProviderWorkerMain.runWithContext(args.copyOfRange(0, 3), scope.context())
            }
            check(Files.list(work).use { !it.findAny().isPresent }) { "Worker browser profile leaked" }
        } finally {
            callbacks.shutdownNow()
        }
        exitProcess(0)
    }
}

/** Real framed worker initialization, registration and search on a synthetic JAR. */
object BrowserWorkerIntegrationProof {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 1)
        val root = Files.createTempDirectory("orbit-browser-worker-proof-").toFile()
        val profile = root.resolve("profile")
        val fixture = root.resolve("candidate.jar")
        val prior = root.resolve("last-known-good.jar").apply { writeText("prior fixture bytes") }
        val priorBytes = prior.readBytes()
        val cls = WorkerBrowserFixturePlugin::class.java
        val packagePath = cls.name.substringBeforeLast('.').replace('.', '/')
        val classes = File(cls.classLoader.getResource(packagePath)!!.toURI())
        ZipOutputStream(fixture.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write("""{"pluginClassName":"${cls.name}","internalName":"BrowserWorkerFixture"}""".toByteArray())
            zip.closeEntry()
            classes.listFiles().orEmpty().filter {
                it.name == "${cls.simpleName}.class" || it.name.startsWith("${cls.simpleName}\$")
            }.forEach {
                zip.putNextEntry(ZipEntry("$packagePath/${it.name}"))
                it.inputStream().use { stream -> stream.copyTo(zip) }
                zip.closeEntry()
            }
        }
        // Exclude the original test class directory: the child must load the
        // plugin implementation from its packaged archive, not its parent classpath.
        val testClasses = File(cls.protectionDomain.codeSource.location.toURI()).canonicalFile
        val stagedClasses = root.resolve("worker-entry-classes").apply { mkdir() }
        val entryClass = BrowserWorkerDevelopmentMain::class.java
        val entryPackage = entryClass.name.substringBeforeLast('.').replace('.', '/')
        val entryDirectory = testClasses.resolve(entryPackage)
        val destination = stagedClasses.resolve(entryPackage).apply { mkdirs() }
        entryDirectory.listFiles().orEmpty().filter {
            it.name == "${entryClass.simpleName}.class" || it.name.startsWith("${entryClass.simpleName}\$")
        }.forEach { it.copyTo(destination.resolve(it.name)) }
        check(destination.resolve("${entryClass.simpleName}.class").isFile)
        val cp = root.resolve("classpath.jar")
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.CLASS_PATH] = System.getProperty("java.class.path").split(File.pathSeparator)
                .filter { it.isNotBlank() && File(it).canonicalFile != testClasses }
                .map { File(it).absoluteFile }.plus(stagedClasses)
                .joinToString(" ") { it.toURI().toASCIIString() }
        }
        JarOutputStream(cp.outputStream(), manifest).use {}
        val java = File(System.getProperty("java.home"), "bin/java.exe")
        val log = root.resolve("worker-stderr.log")
        // Exercise the same command builder as normal provider registration.
        // The resource directory is a standard Compose property, not a browser override.
        val originalCp = System.getProperty("java.class.path")
        val originalResources = System.getProperty("compose.application.resources.dir")
        val originalOverride = System.getProperty("auras.plugin.browser.dir")
        val binaries = File(args[0]).canonicalFile
        val command = try {
            System.setProperty("java.class.path", cp.absolutePath)
            System.setProperty("compose.application.resources.dir", binaries.parentFile.absolutePath)
            System.clearProperty("auras.plugin.browser.dir")
            check(com.lagradost.cloudstream3.desktop.pluginworker.PluginBrowserResources.discover() == binaries)
            com.lagradost.cloudstream3.desktop.pluginworker.PluginProviderWorkerRegistry.workerCommand(fixture, -1, profile)
        } finally {
            System.setProperty("java.class.path", originalCp)
            if (originalResources == null) {
                System.clearProperty("compose.application.resources.dir")
            } else {
                System.setProperty("compose.application.resources.dir", originalResources)
            }
            if (originalOverride != null) System.setProperty("auras.plugin.browser.dir", originalOverride)
        }
        check(File(command.first()).canonicalFile == binaries.resolve("OrbitWorkerHost.exe"))
        val process = ProcessBuilder(command)
            .directory(root).redirectError(log).start()
        val io = Executors.newSingleThreadExecutor()
        val mapper = ObjectMapper()
        val input = DataInputStream(process.inputStream)
        val output = DataOutputStream(process.outputStream)
        fun request(operation: String, index: Int = -1, className: String = "", query: String = ""): JsonNode {
            val request = mapper.createObjectNode().put("operation", operation).put("providerIndex", index)
                .put("providerClass", className)
            request.putObject("arguments").put("query", query)
            val bytes = mapper.writeValueAsBytes(request)
            return io.submit<JsonNode> {
                output.writeInt(bytes.size)
                output.write(bytes)
                output.flush()
                while (true) {
                    val size = input.readInt()
                    check(size in 1..4 * 1024 * 1024) { "Invalid frame size" }
                    val response = mapper.readTree(input.readNBytes(size))
                    if (response.has("event")) continue
                    check(response.path("ok").asBoolean()) { "Worker reported ${response.path("errorType").asText()}: ${response.path("errorMessage").asText()}" }
                    return@submit response.path("value")
                }
                error("unreachable")
            }.get(120, TimeUnit.SECONDS)
        }
        try {
            val descriptors = request("describeProviders")
            check(descriptors.path("providerCount").asInt() == 1)
            val provider = descriptors.path("providers").get(0)
            check(provider.path("name").asText() == "Browser Worker Fixture 42")
            check(prior.readBytes().contentEquals(priorBytes)) { "Active fixture changed before validation" }
            val search = request("search", 0, provider.path("className").asText(), "local")
            check(search.get(0).path("kind").asText() == "movie" && search.get(0).path("value").path("name").asText() == "Browser result 42") { "Unexpected search RPC envelope" }
            check(request("shutdown").path("shutdown").asBoolean())
            output.close() // clean EOF lets the development scope finish cleanup
            check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "Worker did not close cleanly" }
            check(Files.list(profile.toPath()).use { files -> files.noneMatch { it.fileName.toString().startsWith(".orbit-browser-worker-") } })
            check(prior.readBytes().contentEquals(priorBytes))
            val persistent = profile.resolve("plugin-browser-profiles").resolve(BrowserWorkerRuntime.profileIdentity(fixture.toPath()))
            check(persistent.isDirectory) { "Worker did not use managed persistent profile" }
            println("BROWSER_WORKER_INTEGRATION_PROOF_PASSED")
            println("DEFAULT_BROWSER_RESOURCE_DISCOVERY_PASSED")
        } catch (failure: Throwable) {
            if (log.isFile) System.err.println(log.readText().takeLast(8000))
            throw failure
        } finally {
            if (process.isAlive) {
                process.descendants().use { it.forEach(ProcessHandle::destroyForcibly) }
                process.destroyForcibly()
                process.waitFor(10, TimeUnit.SECONDS)
            }
            io.shutdownNow()
            runCatching { output.close() }
            runCatching { input.close() }
            root.deleteRecursively()
        }
    }
}
