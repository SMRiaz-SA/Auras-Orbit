package com.lagradost.runtime.security

/**
 * Host qualification policy. Freeze the launch requirement once, rather than
 * allowing an individual compatibility path to silently downgrade the process.
 * The OS token is still verified by the native launcher, not by this property.
 */
object PluginIsolationPolicy {
    @Volatile private var verifiedContainer = false
    const val PROPERTY = "auras.plugin.worker.requireAppContainer"

    internal fun parse(value: String?): Boolean = when (value) {
        null, "false" -> false
        "true" -> true
        else -> throw IllegalArgumentException("Invalid plugin isolation policy")
    }

    val requiresAppContainer: Boolean = parse(System.getProperty(PROPERTY))
    val requiresExternalWorker: Boolean get() = requiresAppContainer && !verifiedContainer

    /** Only a Windows AppContainer process with no capabilities may enable local conversion. */
    @Synchronized
    fun enterVerifiedContainer() {
        check(System.getProperty("os.name").startsWith("Windows", ignoreCase = true))
        WindowsContainerToken.verify()
        verifiedContainer = true
    }

    internal fun requireCompatibilityAllowed(required: Boolean, operation: String) {
        check(!required) { "$operation is unavailable without AppContainer provisioning" }
    }

    fun requireCompatibilityAllowed(operation: String) =
        requireCompatibilityAllowed(requiresExternalWorker, operation)
}
