package com.lagradost.cloudstream3.desktop.pluginworker

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorkerBootstrapFailureTest {
    @Test
    fun consumedRequestReceivesFailureWithoutAnotherRead() {
        val output = ByteArrayOutputStream()
        PluginProviderWorkerMain.reportBootstrapFailure(
            DataInputStream(ByteArrayInputStream(byteArrayOf())),
            DataOutputStream(output),
            IllegalStateException("fixture"),
            requestConsumed = true,
        )
        val input = DataInputStream(ByteArrayInputStream(output.toByteArray()))
        val frame = ByteArray(input.readInt()).also(input::readFully)
        val response = ProviderRpcJson.mapper.readTree(frame)
        assertFalse(response.path("ok").asBoolean())
        assertTrue(response.path("errorMessage").asText().contains("fixture"))
    }
}
