package com.lagradost.cloudstream3.desktop.pluginworker

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.test.*

class WindowsPluginIsolationProvisionTest {
    @TempDir lateinit var temp: File
    private fun digest(bytes: ByteArray) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test fun requiredProvisionIsBoundToArchiveAndProfile() {
        val root = temp.resolve("provision").apply { mkdirs() }.canonicalFile
        val archive = temp.resolve("fixture.cs3").apply { writeText("fixture") }
        val profile = temp.resolve("host-profile").apply { mkdirs() }
        root.resolve(digest(archive.readBytes())).apply {
            mkdirs()
            resolve("plugin.cs3").writeBytes(archive.readBytes())
        }
        val scope = root.resolve(digest(archive.readBytes()))
            .resolve(digest(profile.canonicalPath.toByteArray(Charsets.UTF_8))).apply { mkdirs() }
        val storage = scope.resolve("data").apply { mkdirs() }
        val sid = "S-1-15-2-1-2-3-4-5-6-7"
        scope.resolve("sid.txt").writeText(sid)
        val admitted = WindowsPluginIsolationProvision.resolveProvisioned(root, archive, profile)
        assertEquals(archive.readText(), admitted.archive.readText())
        assertEquals(sid, admitted.packageSid)
        assertEquals(storage.canonicalFile, admitted.storage)
        assertFailsWith<IllegalArgumentException> {
            WindowsPluginIsolationProvision.resolveProvisioned(root, archive, temp.resolve("other-profile"))
        }
        archive.writeText("changed")
        assertFailsWith<IllegalArgumentException> {
            WindowsPluginIsolationProvision.resolveProvisioned(root, archive, profile)
        }
    }

    @Test fun tamperedStagedArchiveIsRejected() {
        val root = temp.resolve("provision").apply { mkdirs() }.canonicalFile
        val archive = temp.resolve("fixture.cs3").apply { writeText("original") }
        root.resolve(digest(archive.readBytes())).apply {
            mkdirs()
            resolve("plugin.cs3").writeText("tampered")
        }
        assertFailsWith<IllegalArgumentException> {
            WindowsPluginIsolationProvision.resolveProvisioned(root, archive, temp.resolve("profile"))
        }
    }

    @Test fun missingProvisionCannotSelectCompatibilityWorker() {
        val root = temp.resolve("provision").apply { mkdirs() }.canonicalFile
        val archive = temp.resolve("fixture.cs3").apply { writeText("fixture") }
        assertFailsWith<IllegalArgumentException> {
            WindowsPluginIsolationProvision.resolveProvisioned(root, archive, temp.resolve("profile"))
        }
    }
}
