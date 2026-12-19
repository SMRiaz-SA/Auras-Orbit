package com.lagradost.cloudstream3.desktop.repo

import com.lagradost.cloudstream3.desktop.pluginworker.PluginBrowserResources
import com.lagradost.cloudstream3.desktop.pluginworker.PluginProviderWorkerRegistry
import kotlinx.coroutines.runBlocking
import org.example.orbitworker.WorkerBrowserFixturePlugin
import java.io.File
import java.nio.file.Files
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Opt-in Windows proof using the real candidate transaction and native browser worker. */
object LongPathPluginInstallProof {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        require(args.size == 1)
        val binaries = File(args[0]).canonicalFile
        require(PluginBrowserResources.validate(binaries) == binaries)
        val root = Files.createTempDirectory("orbit-long-install-").toFile()
        val properties = listOf("java.class.path", "compose.application.resources.dir", "auras.plugin.browser.dir")
            .associateWith(System::getProperty)
        try {
            var portable = root
            while (portable.absolutePath.length < 180) {
                portable = portable.resolve("portable-application-data")
            }
            val extensions = portable.resolve("extensions").apply { mkdirs() }
            val stage = portable.resolve("plugin-candidates").apply { mkdirs() }
            val active = extensions.resolve("fixture.jar").apply { writeText("previous") }
            val archive = root.resolve("fixture.jar")
            val cls = WorkerBrowserFixturePlugin::class.java
            val packagePath = cls.name.substringBeforeLast('.').replace('.', '/')
            val classes = File(cls.getResource("")!!.toURI())
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write("""{"pluginClassName":"${cls.name}","internalName":"BrowserWorkerFixture"}""".toByteArray())
                zip.closeEntry()
                val files = classes.listFiles().orEmpty().filter {
                    it.name == "${cls.simpleName}.class" || it.name.startsWith("${cls.simpleName}\$")
                }
                check(files.isNotEmpty())
                files.forEach {
                    zip.putNextEntry(ZipEntry("$packagePath/${it.name}"))
                    it.inputStream().use { input -> input.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            // The worker must load the plugin from the archive, never the test classpath.
            val testClasses = File(cls.protectionDomain.codeSource.location.toURI()).canonicalFile
            val manifest = Manifest().apply {
                mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
                mainAttributes[Attributes.Name.CLASS_PATH] = properties.getValue("java.class.path")!!
                    .split(File.pathSeparator).filter { it.isNotBlank() && File(it).canonicalFile != testClasses }
                    .joinToString(" ") { File(it).absoluteFile.toURI().toASCIIString() }
            }
            val cp = root.resolve("worker-classpath.jar")
            JarOutputStream(cp.outputStream(), manifest).use {}
            System.setProperty("java.class.path", cp.absolutePath)
            System.setProperty("auras.plugin.browser.dir", binaries.absolutePath)
            var validationData: File? = null
            val result = PluginCandidateTransaction.install(
                active, { active }, stage, extensions,
                download = { candidate, _ -> archive.copyTo(candidate) },
                validate = { candidate, data ->
                    validationData = data
                    check(candidate.absolutePath.length > 200)
                    check(!data.toPath().startsWith(portable.toPath()))
                    check(active.readText() == "previous")
                    PluginProviderWorkerRegistry.validateCandidate(candidate, data)
                    check(active.readText() == "previous")
                },
                unload = {},
                activate = { check(it.readBytes().contentEquals(archive.readBytes())) },
                expectedInternalName = "BrowserWorkerFixture",
            )
            check(result?.canonicalFile == active.canonicalFile) {
                "Installed destination mismatch: result=$result expected=${active.canonicalFile}"
            }
            check(active.readBytes().contentEquals(archive.readBytes())) { "Installed archive differs from fixture" }
            check(validationData != null && !validationData!!.exists())
            check(stage.listFiles().orEmpty().isEmpty())
            println("LONG_PATH_PLUGIN_INSTALL_PROOF_PASSED")
        } finally {
            properties.forEach { (key, value) ->
                if (value == null) System.clearProperty(key) else System.setProperty(key, value)
            }
            root.deleteRecursively()
        }
    }
}
