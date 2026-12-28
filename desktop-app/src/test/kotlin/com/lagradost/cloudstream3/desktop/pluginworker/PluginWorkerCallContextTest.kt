package com.lagradost.cloudstream3.desktop.pluginworker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PluginWorkerCallContextTest {
    @Test fun coroutineOperationsKeepIndependentHostChannels() = runBlocking {
        val frame = ProviderRpcJson.mapper.createObjectNode()
        val first = async(
            Dispatchers.Default + PluginWorkerCallContext(listOf("first")) {
                ProviderRpcJson.mapper.createObjectNode().put("owner", "first")
            },
        ) {
            yield()
            assertEquals(listOf("first"), PluginWorkerCallContext.current())
            PluginWorkerCallContext.request(frame).path("owner").asText()
        }
        val second = async(
            Dispatchers.Default + PluginWorkerCallContext(listOf("second")) {
                ProviderRpcJson.mapper.createObjectNode().put("owner", "second")
            },
        ) {
            yield()
            assertEquals(listOf("second"), PluginWorkerCallContext.current())
            PluginWorkerCallContext.request(frame).path("owner").asText()
        }
        assertEquals("first", first.await())
        assertEquals("second", second.await())
        assertFailsWith<PluginProviderRpcException> { PluginWorkerCallContext.request(frame) }
        Unit
    }
}
