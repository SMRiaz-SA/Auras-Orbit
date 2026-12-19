package com.lagradost.cloudstream3.desktop.pluginworker

import com.lagradost.common.platform.PlatformPaths
import com.lagradost.runtime.security.PluginIsolationPolicy
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Windows compatibility mode requires an explicit choice and takes effect after restart. */
internal object DesktopPluginSecurity {
    val isWindows get() = PlatformPaths.currentOS == PlatformPaths.OS.WINDOWS
    var configurationForcesIsolation: Boolean = false
        private set
    private val preference get() = PlatformPaths.appDataDir.resolve("plugin-security-mode.txt").toPath()

    fun compatibilitySelected(): Boolean = readCompatibility(preference)

    internal fun readCompatibility(path: Path): Boolean = runCatching {
        Files.readString(path).trim() == "compatibility"
    }.getOrDefault(false)

    fun initialize() {
        if (!isWindows) return
        val configured = System.getProperty(PluginIsolationPolicy.PROPERTY)
        configurationForcesIsolation = configured != null && configured != "false"
        if (!Files.exists(preference) && configured == null) {
            val choice = javax.swing.JOptionPane.showOptionDialog(
                null,
                "Windows plugins require an administrator-provisioned isolated worker by default. " +
                    "Without provisioning, plugins cannot run. Compatibility mode runs plugins with your account's access and can expose your files and credentials. " +
                    "Choose compatibility only for plugins you trust. You can change this in Advanced settings.",
                "Windows plugin security",
                javax.swing.JOptionPane.DEFAULT_OPTION,
                javax.swing.JOptionPane.WARNING_MESSAGE,
                null,
                arrayOf("Use isolated mode", "Allow compatibility mode"),
                "Use isolated mode",
            )
            runCatching { saveCompatibility(choice == 1) }
        }
        // An absent, invalid or unreadable preference always selects isolation.
        // An explicit strict or invalid host configuration also forbids downgrade.
        val compatibility = selectCompatibility(configured, compatibilitySelected())
        System.setProperty(PluginIsolationPolicy.PROPERTY, (!compatibility).toString())
    }

    internal fun selectCompatibility(configured: String?, selected: Boolean): Boolean =
        (configured == null || configured == "false") && selected

    fun saveCompatibility(enabled: Boolean) = writeCompatibility(preference, enabled)

    internal fun writeCompatibility(path: Path, enabled: Boolean) {
        Files.createDirectories(path.parent)
        val temporary = Files.createTempFile(path.parent, "plugin-security-", ".tmp")
        try {
            Files.writeString(temporary, if (enabled) "compatibility" else "isolated")
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
