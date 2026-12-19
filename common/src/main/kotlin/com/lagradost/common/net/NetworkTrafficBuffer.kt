package com.lagradost.common.net

import com.lagradost.common.logging.LogBuffer
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe ring buffer and reactive dispatcher for HTTP network requests in DevStudio.
 */
object NetworkTrafficBuffer {
    const val DEFAULT_MAX_CAPACITY: Int = 500

    private val idCounter = AtomicLong(1)
    private val buffer = ConcurrentLinkedDeque<NetworkRequestEntry>()
    private val activeRequests = ConcurrentHashMap<Long, NetworkRequestEntry>()
    private val SENSITIVE_HEADER_NAME = Regex(
        "(?i)(authorization|cookie|token|secret|password|api[-_]?key|auth[-_]?key|access[-_]?key)",
    )

    private fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapValues { (name, value) ->
            if (SENSITIVE_HEADER_NAME.containsMatchIn(name)) "***MASKED***" else LogBuffer.sanitize(value)
        }

    private val _networkFlow = MutableSharedFlow<NetworkRequestEntry>(
        replay = 0,
        extraBufferCapacity = 200,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val networkFlow: SharedFlow<NetworkRequestEntry> = _networkFlow.asSharedFlow()

    private fun trimBuffer() {
        while (buffer.size > DEFAULT_MAX_CAPACITY) {
            buffer.pollFirst()?.let { activeRequests.remove(it.id) }
        }
    }

    @Synchronized
    fun recordStart(
        method: String,
        url: String,
        host: String,
        path: String,
        requestHeaders: Map<String, String>,
        requestBody: String? = null,
    ): Long {
        val id = idCounter.getAndIncrement()
        val entry = NetworkRequestEntry(
            id = id,
            timestamp = System.currentTimeMillis(),
            method = method,
            url = LogBuffer.sanitize(url),
            host = LogBuffer.sanitize(host),
            path = LogBuffer.sanitize(path),
            requestHeaders = sanitizeHeaders(requestHeaders),
            requestBody = requestBody?.let(LogBuffer::sanitize),
        )

        activeRequests[id] = entry
        buffer.addLast(entry)
        trimBuffer()

        _networkFlow.tryEmit(entry)
        return id
    }

    @Synchronized
    fun recordComplete(
        id: Long,
        statusCode: Int,
        statusMessage: String,
        durationMs: Long,
        responseHeaders: Map<String, String>,
        responseBody: String? = null,
        responseSize: Long = 0L,
        contentType: String? = null,
        error: String? = null,
    ) {
        // An evicted or cleared request must not reappear after it completes.
        val original = activeRequests.remove(id) ?: return
        val updated = original.copy(
            statusCode = statusCode,
            statusMessage = LogBuffer.sanitize(statusMessage),
            durationMs = durationMs,
            responseHeaders = sanitizeHeaders(responseHeaders),
            responseBody = responseBody?.let(LogBuffer::sanitize),
            responseSize = responseSize,
            contentType = contentType?.let(LogBuffer::sanitize),
            error = error?.let(LogBuffer::sanitize),
        )

        // Replace in buffer
        val list = buffer.toList()
        val index = list.indexOfFirst { it.id == id }
        if (index >= 0) {
            buffer.clear()
            for (i in list.indices) {
                if (i == index) {
                    buffer.addLast(updated)
                } else {
                    buffer.addLast(list[i])
                }
            }
        } else {
            buffer.addLast(updated)
            trimBuffer()
        }

        _networkFlow.tryEmit(updated)
    }

    @Synchronized
    fun getSnapshot(): List<NetworkRequestEntry> {
        return buffer.toList()
    }

    @Synchronized
    fun clear() {
        buffer.clear()
        activeRequests.clear()
    }

    fun filter(
        snapshot: List<NetworkRequestEntry>,
        query: String? = null,
        methodFilter: String? = null,
        errorsOnly: Boolean = false,
    ): List<NetworkRequestEntry> {
        val cleanQuery = query?.trim()?.lowercase()
        return snapshot.filter { entry ->
            if (errorsOnly && !entry.isError) return@filter false
            if (!methodFilter.isNullOrBlank() && !entry.method.equals(methodFilter, ignoreCase = true)) return@filter false
            if (!cleanQuery.isNullOrBlank()) {
                val matches = entry.url.lowercase().contains(cleanQuery) ||
                    entry.host.lowercase().contains(cleanQuery) ||
                    entry.path.lowercase().contains(cleanQuery) ||
                    entry.statusCode.toString().contains(cleanQuery) ||
                    entry.method.lowercase().contains(cleanQuery) ||
                    (entry.error?.lowercase()?.contains(cleanQuery) == true)
                if (!matches) return@filter false
            }
            true
        }
    }

    fun exportAsText(entries: List<NetworkRequestEntry>): String {
        return buildString {
            for (entry in entries) {
                appendLine("[${entry.formattedTime}] [${entry.method}] [${entry.statusCode}] ${entry.durationMs}ms - ${entry.url}")
                if (entry.error != null) {
                    appendLine("  Error: ${entry.error}")
                }
            }
        }
    }
}
