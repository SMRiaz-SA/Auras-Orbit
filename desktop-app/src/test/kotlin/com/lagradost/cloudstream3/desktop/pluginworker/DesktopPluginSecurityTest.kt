package com.lagradost.cloudstream3.desktop.pluginworker

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopPluginSecurityTest {
    @TempDir lateinit var directory: Path

    @Test fun compatibilityRequiresExplicitPersistedChoice() {
        val path = directory.resolve("security.txt")
        assertFalse(DesktopPluginSecurity.readCompatibility(path))
        DesktopPluginSecurity.writeCompatibility(path, true)
        assertTrue(DesktopPluginSecurity.readCompatibility(path))
        DesktopPluginSecurity.writeCompatibility(path, false)
        assertFalse(DesktopPluginSecurity.readCompatibility(path))
        Files.writeString(path, "invalid")
        assertFalse(DesktopPluginSecurity.readCompatibility(path))
    }

    @Test fun strictAndInvalidConfigurationCannotDowngrade() {
        assertFalse(DesktopPluginSecurity.selectCompatibility(null, false))
        assertTrue(DesktopPluginSecurity.selectCompatibility(null, true))
        assertFalse(DesktopPluginSecurity.selectCompatibility("true", true))
        assertFalse(DesktopPluginSecurity.selectCompatibility("invalid", true))
    }
}
