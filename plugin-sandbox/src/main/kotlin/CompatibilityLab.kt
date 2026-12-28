import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.runtime.loader.ExtensionLoader
import com.lagradost.runtime.loader.PluginAbiAnalyzer
import com.lagradost.runtime.loader.PluginFailureDiagnostics
import com.lagradost.runtime.security.PluginArchiveLimits
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.system.exitProcess

/**
 * Static-only local laboratory. Do not initialize the app, load plugin classes,
 * invoke providers, or contact plugin sites. Work on disposable copies.
 */
fun main(args: Array<String>) {
    require(args.size == 2) { "Expected input-list file and report path" }
    val inputList = File(args[0]).canonicalFile
    val reportFile = File(args[1]).canonicalFile
    require(inputList.isFile && inputList.length() <= 64 * 1024) { "Invalid input list" }
    val inputs = inputList.readLines().map { it.trim().removePrefix("\uFEFF").trim() }.filter { it.isNotBlank() }.map { File(it).canonicalFile }
    require(inputs.isNotEmpty() && inputs.size <= 32) { "Provide between 1 and 32 packages" }
    require(inputs.all { it != reportFile }) { "Report must not replace an input" }
    val root = Files.createTempDirectory("orbit-compatibility-lab-").toFile()
    System.setProperty("auras.data.dir", root.resolve("profile").absolutePath)
    System.setProperty("auras.logs.dir", root.resolve("logs").absolutePath.replace('\\', '/'))
    val results = mutableListOf<Map<String, Any?>>()
    try {
        inputs.forEachIndexed { index, input ->
            val result = linkedMapOf<String, Any?>("package" to input.name, "stage" to "validation")
            try {
                require(input.isFile) { "Input is missing" }
                PluginArchiveLimits.verify(input)
                val originalHash = digest(input)
                result["sha256"] = originalHash
                val directory = root.resolve("candidate-$index").apply { mkdir() }
                val source = directory.resolve("source.cs3")
                Files.copy(input.toPath(), source.toPath())
                val output = directory.resolve("candidate-jvm.jar")
                result["stage"] = "conversion"
                if (!ExtensionLoader.prepareDexJvmJarIfNeeded(source, output)) {
                    require(ZipFile(source).use { zip -> zip.entries().asSequence().any { it.name.endsWith(".class") } }) {
                        "Package contains no supported executable classes"
                    }
                    Files.copy(source.toPath(), output.toPath())
                    ExtensionLoader.preparePrecompiledJvmJar(source, output)
                }
                result["stage"] = "analysis"
                val analysis = PluginAbiAnalyzer.scan(output)
                result["classesScanned"] = analysis.classesScanned
                result["potentialIssues"] = analysis.issues.size
                result["issues"] = analysis.issues.map { mapOf("kind" to it.kind.name, "symbol" to it.symbol, "caller" to it.caller) }
                require(digest(input) == originalHash) { "Original package changed during assessment" }
                result["stage"] = "complete"
                result["status"] = "STATIC_ANALYSIS_COMPLETE"
            } catch (failure: Exception) {
                result["status"] = "FAILED"
                result["failureCategory"] = PluginFailureDiagnostics.classify(failure).name
            }
            results += result
            println(
                input.name + ": " + result["status"] + ", stage=" + result["stage"] +
                    ", classes=" + (result["classesScanned"] ?: 0) + ", potential issues=" + (result["potentialIssues"] ?: 0),
            )
        }
        reportFile.parentFile.mkdirs()
        val temporary = Files.createTempFile(reportFile.parentFile.toPath(), ".compatibility-report-", ".tmp").toFile()
        try {
            ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                temporary,
                mapOf(
                    "schemaVersion" to 1,
                    "assessment" to "Static analysis only; unresolved references may be optional, resolved symbols may be incomplete stubs.",
                    "pluginExecutionTested" to false,
                    "packages" to results,
                ),
            )
            Files.move(temporary.toPath(), reportFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
        println("Report: " + reportFile.absolutePath)
    } finally {
        root.deleteRecursively()
    }
    if (results.any { it["status"] == "FAILED" }) exitProcess(1)
}

private fun digest(file: File): String {
    val hash = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { stream ->
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            hash.update(buffer, 0, count)
        }
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}
