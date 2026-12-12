package com.lagradost.runtime.executor

import java.time.Instant

/**
 * Passive resource observation; never changes admission, priority, timeouts,
 * networking or process lifetime. ProcessHandle exposes CPU time but not RSS.
 * The process tree can change during a sample; unavailable values remain null.
 */
data class PluginWorkerResourceSnapshot(
    val processId: Long,
    val sampledAt: Instant,
    val observedDescendants: Int,
    val totalCpuTimeMs: Long?,
)

internal object PluginWorkerResourceObserver {
    fun sample(process: Process): PluginWorkerResourceSnapshot? {
        if (!process.isAlive) return null
        return try {
            val root = process.toHandle()
            val descendants = root.descendants().use { it.toList() }
            val processes = listOf(root) + descendants
            val times = processes.map { it.info().totalCpuDuration().orElse(null)?.toMillis() }
            PluginWorkerResourceSnapshot(
                processId = root.pid(),
                sampledAt = Instant.now(),
                observedDescendants = descendants.size,
                totalCpuTimeMs = if (times.all { it != null }) times.filterNotNull().sum() else null,
            ).takeIf { process.isAlive }
        } catch (_: Exception) {
            // Diagnostics are best-effort, not a condition of plugin execution.
            null
        }
    }
}
