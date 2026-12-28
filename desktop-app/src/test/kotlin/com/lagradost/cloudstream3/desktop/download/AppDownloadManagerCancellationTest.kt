package com.lagradost.cloudstream3.desktop.download

import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class AppDownloadManagerCancellationTest {
    @Test
    fun cancelDownloadJobCancelsRegisteredHttpCallAndRemovesStagingFile() = runBlocking {
        val root = Files.createTempDirectory("orbit-download-cancel-").toFile()
        val id = "cancel-${System.nanoTime()}"
        val server = StreamingHttpResponse()
        val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        try {
            val taskJob = AppDownloadManager.startDownload(
                id = id,
                title = "Cancellation fixture",
                url = "https://github.com/example/fixture/releases/download/v1/fixture.exe",
                targetFile = root.resolve("fixture.exe"),
                startImmediately = false,
            )
            val task = checkNotNull(AppDownloadManager.getTask(id))
            task.tempFile.writeBytes(byteArrayOf(1, 2, 3))

            val call = client.newCall(Request.Builder().url("http://127.0.0.1:${server.port}/asset").build())
            val responseReadStarted = CountDownLatch(1)
            val responseReadCancelled = CountDownLatch(1)
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        responseReadCancelled.countDown()
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use {
                            responseReadStarted.countDown()
                            try {
                                val input = it.body.byteStream()
                                while (input.read() != -1) {}
                            } catch (_: IOException) {
                                responseReadCancelled.countDown()
                            }
                        }
                    }
                },
            )
            registerForGeneration(task.generationId, call)

            assertTrue(server.responseStarted.await(3, TimeUnit.SECONDS), "Fixture did not send the response")
            assertTrue(responseReadStarted.await(3, TimeUnit.SECONDS), "OkHttp did not begin reading the response")

            AppDownloadManager.cancelDownload(taskJob)

            assertEquals(TaskStatus.CANCELLED, AppDownloadManager.getTask(id)?.status)
            assertTrue(responseReadCancelled.await(2, TimeUnit.SECONDS), "cancelDownload(job) did not cancel the registered HTTP call")
            assertTrue(server.clientDisconnected.await(2, TimeUnit.SECONDS), "The HTTP response socket stayed open after cancellation")
            assertTrue(waitUntil(2_000) { !task.tempFile.exists() }, "The partial staging file was not removed")
        } finally {
            AppDownloadManager.dismissTask(id)
            server.close()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            root.deleteRecursively()
        }
    }

    @Test
    fun staleDownloadJobCannotCancelReplacementGeneration() {
        val root = Files.createTempDirectory("orbit-download-replacement-").toFile()
        val id = "replacement-${System.nanoTime()}"
        try {
            val oldJob = AppDownloadManager.startDownload(
                id = id,
                title = "Old fixture",
                url = "https://github.com/example/fixture/releases/download/v1/old.exe",
                targetFile = root.resolve("old.exe"),
                startImmediately = false,
            )
            val replacementJob = AppDownloadManager.startDownload(
                id = id,
                title = "Replacement fixture",
                url = "https://github.com/example/fixture/releases/download/v1/new.exe",
                targetFile = root.resolve("new.exe"),
                startImmediately = false,
            )

            val replacement = checkNotNull(AppDownloadManager.getTask(id))
            assertNotSame(oldJob, replacementJob)
            assertEquals("Replacement fixture", replacement.title)
            assertEquals(TaskStatus.RUNNING, replacement.status)

            AppDownloadManager.cancelDownload(oldJob)

            val stillCurrent = checkNotNull(AppDownloadManager.getTask(id))
            assertEquals(replacement.generationId, stillCurrent.generationId)
            assertEquals(TaskStatus.RUNNING, stillCurrent.status)
            assertFalse(replacementJob.isCancelled)
            assertFalse(replacementJob.isCompleted)
        } finally {
            AppDownloadManager.getTask(id)?.job?.let(AppDownloadManager::cancelDownload)
            AppDownloadManager.dismissTask(id)
            root.deleteRecursively()
        }
    }

    /** Attach a controlled real OkHttp call to the exact manager generation under test. */
    @Suppress("UNCHECKED_CAST")
    private fun registerForGeneration(generationId: String, call: Call) {
        val field = AppDownloadManager::class.java.getDeclaredField("activeCalls").apply { isAccessible = true }
        val registry = field.get(AppDownloadManager) as ConcurrentHashMap<String, MutableSet<Call>>
        registry.computeIfAbsent(generationId) { ConcurrentHashMap.newKeySet() }.add(call)
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (predicate()) return true
            Thread.sleep(10)
        }
        return predicate()
    }

    private class StreamingHttpResponse : AutoCloseable {
        private val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        private val executor = Executors.newSingleThreadExecutor()
        val port: Int get() = server.localPort
        val responseStarted = CountDownLatch(1)
        val clientDisconnected = CountDownLatch(1)

        @Volatile private var accepted: Socket? = null

        init {
            executor.execute {
                try {
                    server.accept().use { socket ->
                        accepted = socket
                        val input = socket.getInputStream()
                        readHeaders(input)
                        val output = socket.getOutputStream()
                        output.write(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 1048576\r\nConnection: keep-alive\r\n\r\n".toByteArray(Charsets.US_ASCII),
                        )
                        output.write(0x41)
                        output.flush()
                        responseStarted.countDown()
                        val block = ByteArray(8192)
                        repeat(1024) {
                            output.write(block)
                            output.flush()
                            Thread.sleep(5)
                        }
                    }
                } catch (_: IOException) {
                    clientDisconnected.countDown()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally {
                    executor.shutdown()
                }
            }
        }

        private fun readHeaders(input: java.io.InputStream) {
            val bytes = ByteArrayOutputStream()
            var match = 0
            while (match < 4) {
                val next = input.read()
                if (next < 0) throw IOException("Client closed before completing request headers")
                bytes.write(next)
                match = when {
                    match == 0 && next == '\r'.code -> 1
                    match == 1 && next == '\n'.code -> 2
                    match == 2 && next == '\r'.code -> 3
                    match == 3 && next == '\n'.code -> 4
                    next == '\r'.code -> 1
                    else -> 0
                }
            }
        }

        override fun close() {
            try {
                accepted?.close()
            } catch (_: IOException) {
                // The test has already observed the expected peer disconnect.
            }
            try {
                server.close()
            } catch (_: IOException) {
                // The listener is local to this fixture.
            }
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
    }
}
