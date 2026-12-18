package com.lagradost.cloudstream3.desktop.pluginworker

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Native lifecycle wrapper for a provisioned host build. */
internal object WorkerLaunchCommand {
    fun wrap(command: List<String>, hostDirectory: File?): List<String> {
        com.lagradost.runtime.security.PluginIsolationPolicy.requireCompatibilityAllowed("Compatibility worker launch")
        if (hostDirectory == null) return command
        return nativeCommand(command, hostDirectory, listOf("--hex"))
    }

    /** Requires pre-provisioned SID and staged ACLs. Never falls back to unrestricted execution. */
    fun wrapAppContainer(command: List<String>, hostDirectory: File, packageSid: String, scopedDirectory: File): List<String> {
        require(command.isNotEmpty() && File(command.first()).isAbsolute)
        require(scopedDirectory.isDirectory && !Files.isSymbolicLink(scopedDirectory.toPath()))
        require(packageSid.startsWith("S-1-15-2-"))
        val launcher = hostDirectory.absoluteFile.resolve("OrbitWorkerHost.exe")
        require(Files.isRegularFile(launcher.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Missing required Orbit worker launcher" }
        WindowsTrustedLauncher.pin(launcher)
        return nativeCommand(command, hostDirectory, listOf("--appcontainer-hex", encode(packageSid), encode(scopedDirectory.absolutePath)))
    }

    private fun encode(value: String) = "h" + java.util.HexFormat.of().formatHex(value.toByteArray(Charsets.UTF_8))

    private fun nativeCommand(command: List<String>, hostDirectory: File, mode: List<String>): List<String> {
        val launcher = hostDirectory.canonicalFile.resolve("OrbitWorkerHost.exe")
        require(Files.isRegularFile(launcher.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            "Missing required Orbit worker launcher"
        }
        val parent = ProcessHandle.current()
        val started = parent.info().startInstant().orElseThrow {
            IllegalStateException("Cannot determine worker supervisor identity")
        }.toEpochMilli()
        // Java ProcessBuilder on Windows can reinterpret embedded quotes when
        // launching an intermediary executable. Encode each token losslessly.
        val encoded = command.map(::encode)
        return listOf(launcher.absolutePath, parent.pid().toString(), started.toString()) + mode + encoded
    }
}
