package com.lagradost.cloudstream3.desktop.pluginworker

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.runtime.executor.PluginWorkerSessionAccess
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** A capability belongs to one worker session and is revoked when it closes. */
internal class ScopedWorkerAccess private constructor(
    private val source: String,
    private val broker: ScopedPluginHttpBroker,
    val scope: WindowsPluginIsolationProvision.Scope,
) : PluginWorkerSessionAccess {
    init {
        active[broker.capability] = this
    }

    override fun prepareRequest(bytes: ByteArray): ByteArray {
        val request = ProviderRpcJson.mapper.readTree(bytes) as com.fasterxml.jackson.databind.node.ObjectNode
        request.put("brokerCapability", broker.capability)
        return request.toString().toByteArray(Charsets.UTF_8)
    }

    override fun close() {
        active.remove(broker.capability, this)
        broker.close()
    }

    companion object {
        private val active = ConcurrentHashMap<String, ScopedWorkerAccess>()

        fun provision(plugin: File, profile: File): ScopedWorkerAccess? {
            if (!WindowsPluginIsolationProvision.required) return null
            val scope = requireNotNull(WindowsPluginIsolationProvision.resolve(plugin, profile))
            val origins = WindowsPluginIsolationProvision.approvedOrigins(scope)
            return ScopedWorkerAccess(plugin.canonicalPath, ScopedPluginHttpBroker(origins), scope)
        }

        fun handle(source: String, request: JsonNode): JsonNode {
            val access = active[request.path("capability").asText()]
            if (access == null || access.source != File(source).canonicalPath) {
                return ProviderRpcJson.mapper.createObjectNode()
                    .put("hostResponseId", request.path("requestId").asText().take(80))
                    .put("ok", false).put("error", "Broker request denied")
            }
            return access.broker.handle(request)
        }
    }
}
