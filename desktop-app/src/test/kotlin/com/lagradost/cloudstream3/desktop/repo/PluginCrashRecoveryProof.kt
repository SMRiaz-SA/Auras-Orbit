package com.lagradost.cloudstream3.desktop.repo

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/** Actual process-death tests using the real candidate transaction and mutation lock. */
object PluginCrashRecoveryProof {
    private fun signal(directory: File, name: String) {
        val temporary = directory.resolve("$name.tmp")
        temporary.writeText("ready")
        Files.move(temporary.toPath(), directory.resolve(name).toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun pause(directory: File, name: String) {
        signal(directory, name)
        Thread.sleep(120_000)
        error("Fixture was not terminated")
    }

    private fun child(root: File, mode: String) = runBlocking {
        val extensions = root.resolve("extensions")
        val active = extensions.resolve("fixture.jar")
        when (mode) {
            "recover", "recover-interrupted" -> PluginMutationLock.own(extensions) {
                PluginRecoveryJournal.recoverStartup(extensions) { point ->
                    if (mode == "recover-interrupted" && point == "restore-0") pause(root, "recovery-boundary")
                }
                signal(root, "recovered")
            }
            "uninstall-0", "uninstall-1", "repository-metadata", "removal-terminal" -> PluginMutationLock.own(extensions) {
                PluginRecoveryJournal.requireNoPendingRecovery(extensions)
                PluginFileUtils.removeOwnedArtifacts(
                    extensions,
                    PluginFileUtils.pluginArtifactFiles(active),
                    checkpoint = { point ->
                        if (point == mode || (mode == "removal-terminal" && point == "terminal")) pause(root, "boundary")
                    },
                    repositoryMetadata = if (mode.startsWith("repository-") || mode == "removal-terminal") "[]".toByteArray() else null,
                )
            }
            "contender" -> {
                signal(root, "attempted")
                PluginMutationLock.own(extensions) {
                    PluginRecoveryJournal.recoverStartup(extensions)
                    signal(root, "acquired")
                }
            }
            else -> {
                PluginCandidateTransaction.install(
                    active, { active }, root.resolve("stage"), extensions,
                    download = { candidate, _ ->
                        candidate.writeText("candidate")
                        candidate.parentFile.resolve("fixture-jvm.jar").writeText("candidate-jvm")
                        candidate.parentFile.resolve("fixture-jvm.jar.identity").writeText("candidate-marker")
                        if (mode == "download") pause(root, "boundary")
                        candidate
                    },
                    validate = { _, _ -> if (mode == "validate") pause(root, "boundary") },
                    unload = { if (mode == "prepared") pause(root, "boundary") },
                    activate = {
                        check(it.readText() == "candidate")
                        if (mode == "promoted") pause(root, "boundary")
                    },
                    afterActivation = { if (mode == "activated") pause(root, "boundary") },
                    checkpoint = { point -> if (point == mode) pause(root, "boundary") },
                )
                if (mode == "committed") pause(root, "boundary")
            }
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        if (args.size == 2) {
            child(File(args[0]), args[1])
            return
        }
        require(args.isEmpty())
        val root = Files.createTempDirectory("orbit-crash-proof-").toFile()
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.CLASS_PATH] =
                System.getProperty("java.class.path").split(File.pathSeparator)
                    .joinToString(" ") { File(it).absoluteFile.toURI().toASCIIString() }
        }
        val cp = root.resolve("classpath.jar")
        JarOutputStream(cp.outputStream(), manifest).close()
        val java = File(System.getProperty("java.home"), "bin/java.exe")
        val processes = mutableListOf<Process>()
        fun spawn(dir: File, mode: String): Process {
            val p = ProcessBuilder(
                java.absolutePath,
                "-cp",
                cp.absolutePath,
                javaClass.name,
                dir.absolutePath,
                mode,
            ).redirectErrorStream(true)
                .redirectOutput(dir.resolve("$mode.log")).start()
            processes += p
            return p
        }
        fun await(dir: File, name: String, p: Process) {
            val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (!dir.resolve(name).isFile) {
                check(p.isAlive) { "Child exited before $name: " + dir.listFiles().orEmpty().filter { it.extension == "log" }.joinToString { it.readText().takeLast(1200) } }
                check(System.nanoTime() < limit) { "Timed out waiting for $name" }
                Thread.sleep(25)
            }
        }
        fun kill(p: Process) {
            check(p.destroyForcibly().waitFor(10, TimeUnit.SECONDS)) { "Child did not exit" }
        }
        fun success(p: Process) {
            check(p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0)
        }
        try {
            for (mode in listOf("download", "validate", "published", "prepared", "delete-0", "delete-3", "promote-0", "promote-1", "promote-2", "promoted", "activated", "terminal", "retired", "committed")) {
                val dir = root.resolve(mode).apply { mkdir() }
                val extensions = dir.resolve("extensions").apply { mkdir() }
                val active = extensions.resolve("fixture.jar").apply { writeText("working") }
                val jvm = extensions.resolve("fixture-jvm.jar").apply { writeText("working-jvm") }
                val marker = extensions.resolve("fixture-jvm.jar.identity").apply { writeText("working-marker") }
                val unrelated = extensions.resolve("unrelated.jar").apply { writeText("unrelated") }
                val updater = spawn(dir, mode)
                await(dir, "boundary", updater)
                if (mode == "prepared") {
                    val contender = spawn(dir, "contender")
                    await(dir, "attempted", contender)
                    Thread.sleep(350)
                    check(!dir.resolve("acquired").exists()) { "Concurrent process bypassed mutation lock" }
                    kill(updater)
                    await(dir, "acquired", contender)
                    success(contender)
                } else {
                    kill(updater)
                }
                if (mode == "promote-1") {
                    val recovery = spawn(dir, "recover-interrupted")
                    await(dir, "recovery-boundary", recovery)
                    kill(recovery)
                    println("RECOVERY_INTERRUPTION_PASSED")
                }
                repeat(2) { success(spawn(dir, "recover")) }
                val committed = mode in setOf("committed", "terminal", "retired")
                check(active.readText() == if (committed) "candidate" else "working") { "Incorrect recovery: $mode" }
                check(jvm.readText() == if (committed) "candidate-jvm" else "working-jvm")
                check(marker.readText() == if (committed) "candidate-marker" else "working-marker")
                check(unrelated.readText() == "unrelated")
                check(extensions.listFiles().orEmpty().none { it.name.startsWith(".plugin-rollback-") })
                println("CRASH_BOUNDARY_PASSED $mode")
            }
            for (mode in listOf("uninstall-0", "uninstall-1", "repository-metadata", "removal-terminal")) {
                val dir = root.resolve(mode).apply { mkdir() }
                val extensions = dir.resolve("extensions").apply { mkdir() }
                val active = extensions.resolve("fixture.jar").apply { writeText("working") }
                val sidecar = extensions.resolve("fixture-jvm.jar").apply { writeText("working-jvm") }
                val marker = extensions.resolve("fixture-jvm.jar.identity").apply { writeText("working-marker") }
                val meta = extensions.resolve("repos.json").apply { writeText("[{}]") }
                val unrelated = extensions.resolve("unrelated.jar").apply { writeText("untouched") }
                val remover = spawn(dir, mode)
                await(dir, "boundary", remover)
                kill(remover)
                repeat(2) { success(spawn(dir, "recover")) }
                if (mode == "removal-terminal") {
                    check(!active.exists() && !sidecar.exists() && !marker.exists())
                    check(meta.readText() == "[]")
                } else {
                    check(active.readText() == "working")
                    check(sidecar.readText() == "working-jvm")
                    check(marker.readText() == "working-marker")
                    check(meta.readText() == "[{}]")
                }
                check(unrelated.readText() == "untouched")
                check(extensions.listFiles().orEmpty().none { it.name.startsWith(".plugin-rollback-") })
                println("REMOVAL_CRASH_BOUNDARY_PASSED $mode")
            }
            println("PLUGIN_CRASH_RECOVERY_PROOF_PASSED")
        } finally {
            processes.filter(Process::isAlive).forEach { it.destroyForcibly().waitFor(10, TimeUnit.SECONDS) }
            root.deleteRecursively()
        }
    }
}
