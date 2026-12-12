package com.lagradost.cloudstream3.desktop.pluginworker

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Native lifecycle wrapper for a provisioned host build. */
internal object WorkerLaunchCommand {
    fun wrap(command: List<String>, hostDirectory: File?): List<String> {
        if (hostDirectory == null) return command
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
        val encoded = command.map { "h" + java.util.HexFormat.of().formatHex(it.toByteArray(Charsets.UTF_8)) }
        return listOf(launcher.absolutePath, parent.pid().toString(), started.toString(), "--hex") + encoded
    }
}
