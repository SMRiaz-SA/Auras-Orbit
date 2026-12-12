package com.lagradost.cloudstream3.desktop.pluginbrowser

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.*
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/** Bootstrap only: disposable packages and profiles; no provider or playback requests. */
object OriginalPluginBootstrapProof {
    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 3) { "Expected native binaries, package input list, output JSON" }
        val binaries = File(args[0]).canonicalFile
        val originals = File(args[1]).readLines().filter { it.isNotBlank() }.map { File(it).canonicalFile }
        require(originals.isNotEmpty() && originals.size <= 32 && originals.all { it.isFile })
        val report = File(args[2]).canonicalFile
        require(report !in originals)
        val root = Files.createTempDirectory("orbit-original-bootstrap-").toFile()
        val mapper = ObjectMapper()
        val results = mutableListOf<Map<String, Any?>>()
        try {
            val cp = root.resolve("classpath.jar")
            val manifest = Manifest().apply {
                mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
                mainAttributes[Attributes.Name.CLASS_PATH] =
                    System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotBlank() }
                        .joinToString(" ") { File(it).absoluteFile.toURI().toASCIIString() }
            }
            JarOutputStream(cp.outputStream(), manifest).use {}
            val java = File(System.getProperty("java.home"), "bin/java.exe")
            for ((index, original) in originals.withIndex()) {
                val sha = hash(original)
                val folder = root.resolve("package-$index").apply { mkdir() }
                val candidate = original.copyTo(folder.resolve(original.name))
                val profile = folder.resolve("profile").apply { mkdir() }
                val log = folder.resolve("stderr.log")
                val result = linkedMapOf<String, Any?>("package" to original.name, "sha256" to sha)
                val io = Executors.newSingleThreadExecutor()
                var process: Process? = null
                try {
                    val oldCp = System.getProperty("java.class.path")
                    val oldResources = System.getProperty("compose.application.resources.dir")
                    val oldOverride = System.getProperty("auras.plugin.browser.dir")
                    val command = try {
                        System.setProperty("java.class.path", cp.absolutePath)
                        System.setProperty("compose.application.resources.dir", binaries.parentFile.absolutePath)
                        System.clearProperty("auras.plugin.browser.dir")
                        com.lagradost.cloudstream3.desktop.pluginworker.PluginProviderWorkerRegistry.workerCommand(candidate, -1, profile)
                    } finally {
                        System.setProperty("java.class.path", oldCp)
                        if (oldResources == null) {
                            System.clearProperty("compose.application.resources.dir")
                        } else {
                            System.setProperty("compose.application.resources.dir", oldResources)
                        }
                        if (oldOverride != null)System.setProperty("auras.plugin.browser.dir", oldOverride)
                    }
                    check(File(command.first()).canonicalFile == binaries.resolve("OrbitWorkerHost.exe"))
                    val child = ProcessBuilder(command)
                        .directory(folder).redirectError(log).start()
                    process = child
                    val input = DataInputStream(child.inputStream)
                    val output = DataOutputStream(child.outputStream)
                    fun request(operation: String): JsonNode = io.submit<JsonNode> {
                        val bytes = mapper.writeValueAsBytes(
                            mapper.createObjectNode()
                                .put("operation", operation).put("providerIndex", -1).put("providerClass", "")
                                .set<JsonNode>("arguments", mapper.createObjectNode()),
                        )
                        output.writeInt(bytes.size)
                        output.write(bytes)
                        output.flush()
                        while (true) {
                            val size = input.readInt()
                            check(size in 1..4 * 1024 * 1024) { "Invalid RPC frame length" }
                            val frame = mapper.readTree(input.readNBytes(size))
                            if (frame.has("event")) continue
                            return@submit frame
                        }
                        error("unreachable")
                    }.get(240, TimeUnit.SECONDS)
                    val response = request("describeProviders")
                    if (response.path("ok").asBoolean()) {
                        val value = response.path("value")
                        result["providerCount"] = value.path("providerCount").asInt()
                        result["extractorCount"] = value.path("extractorCount").asInt()
                        result["status"] = "INITIALIZED"
                        val shutdown = request("shutdown")
                        check(shutdown.path("ok").asBoolean())
                        output.close()
                        check(child.waitFor(60, TimeUnit.SECONDS) && child.exitValue() == 0) { "Worker shutdown failed" }
                        result["cleanShutdown"] = true
                    } else {
                        result["status"] = "BOOTSTRAP_FAILED"
                        result["errorType"] = response.path("errorType").asText()
                        result["errorMessage"] = response.path("errorMessage").asText().take(1200)
                    }
                } catch (failure: Exception) {
                    result["status"] = "FAILED"
                    result["errorType"] = failure.javaClass.simpleName
                    result["errorMessage"] = (failure.cause?.message ?: failure.message ?: "").take(1200)
                } finally {
                    process?.let { child ->
                        if (child.isAlive) {
                            child.descendants().use { it.forEach(ProcessHandle::destroyForcibly) }
                            child.destroyForcibly()
                            child.waitFor(10, TimeUnit.SECONDS)
                        }
                    }
                    io.shutdownNow()
                }
                check(hash(original) == sha) { "Original package changed" }
                results.add(result)
                println("${original.name}: ${result["status"]}, providers=${result["providerCount"]}, extractors=${result["extractorCount"]}, error=${result["errorType"]}")
                mapper.writerWithDefaultPrettyPrinter().writeValue(
                    report,
                    mapOf(
                        "scope" to "Isolated plugin bootstrap and registration only; no provider requests",
                        "packages" to results,
                    ),
                )
            }
        } finally {
            root.deleteRecursively()
        }
        check(results.all { it["status"] == "INITIALIZED" }) { "Original package bootstrap gate failed; see report" }
    }
}
