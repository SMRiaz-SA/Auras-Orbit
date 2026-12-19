package com.lagradost.runtime.executor

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

interface PluginWorkerSessionAccess : Closeable {
    fun prepareRequest(request: ByteArray): ByteArray
}

/** Owns one persistent worker session and starts a replacement after a crash or hard deadline. */
class RestartablePluginWorker(
    private val command: () -> List<String>,
    private val workingDirectory: File? = null,
    private val environment: Map<String, String> = emptyMap(),
    private val maxResponseBytes: Int = 1024 * 1024,
    private val maxStderrBytes: Int = 256 * 1024,
    private val workerKey: String = "default",
    private val sessionAccessFactory: () -> PluginWorkerSessionAccess? = { null },
    private val sessionCommand: ((PluginWorkerSessionAccess?) -> List<String>)? = null,
) : Closeable {
    private val requestLock = Mutex()
    private val currentSession = AtomicReference<PluginWorkerSession?>()
    private val starts = AtomicLong()
    private val lastProcessId = AtomicLong(-1)
    private val leaseLock = Any()
    private val lifecycleLock = Any()
    private var closed = false
    private var leases = 0

    /** Keep a worker resident across a logical operation, including preparation RPCs. */
    suspend fun <T> withLease(operation: suspend () -> T): T {
        synchronized(lifecycleLock) { check(!closed) { "Plugin worker has been closed" } }
        synchronized(leaseLock) { leases++ }
        try {
            return operation()
        } finally {
            synchronized(leaseLock) { leases-- }
        }
    }

    fun resourceSnapshot(): PluginWorkerResourceSnapshot? = currentSession.get()?.resourceSnapshot()

    val workerStarts: Long get() = starts.get()

    val processId: Long? get() = currentSession.get()?.processId

    val isAlive: Boolean get() = currentSession.get()?.isAlive == true

    val lastStartedProcessId: Long? get() = lastProcessId.get().takeIf { it >= 0 }

    suspend fun request(
        request: ByteArray,
        timeoutMs: Long,
        onIntermediateFrame: ((ByteArray) -> Boolean)? = null,
        onWorkerRequest: ((ByteArray) -> ByteArray?)? = null,
    ): ByteArray {
        require(timeoutMs in 1..PluginWorkerProcess.MAX_TIMEOUT_MS) { "Worker timeout is outside the allowed range" }
        val response = withTimeoutOrNull(timeoutMs) {
            withLease {
                requestLock.withLock {
                    val session = currentSession.get()?.takeIf(PluginWorkerSession::isAlive)
                        ?: launchReplacement()
                    try {
                        session.request(request, timeoutMs, onIntermediateFrame, onWorkerRequest)
                    } catch (failure: Throwable) {
                        currentSession.compareAndSet(session, null)
                        session.close()
                        throw failure
                    }
                }
            }
        }
        return response ?: throw PluginWorkerTimeoutException(lastProcessId.get(), timeoutMs)
    }

    suspend fun restart() {
        requestLock.withLock {
            currentSession.getAndSet(null)?.close()
        }
    }

    private fun detachForClose(): PluginWorkerSession? = synchronized(lifecycleLock) {
        closed = true
        currentSession.getAndSet(null)
    }

    override fun close() {
        detachForClose()?.close()
    }

    fun closeGracefully() {
        detachForClose()?.closeGracefully()
    }

    private suspend fun launchReplacement(): PluginWorkerSession {
        synchronized(lifecycleLock) { check(!closed) { "Plugin worker has been closed" } }
        currentSession.getAndSet(null)?.close()
        val access = sessionAccessFactory()
        val replacement = try {
            PluginWorkerSession.launch(
                command = sessionCommand?.invoke(access) ?: command(),
                workingDirectory = workingDirectory,
                environment = environment,
                maxResponseBytes = maxResponseBytes,
                maxStderrBytes = maxStderrBytes,
                workerKey = workerKey,
                access = access,
                evictIfIdle = { evict ->
                    synchronized(leaseLock) {
                        if (leases != 0) {
                            false
                        } else {
                            evict()
                            true
                        }
                    }
                },
            )
        } catch (failure: Throwable) {
            access?.close()
            throw failure
        }
        val published = synchronized(lifecycleLock) {
            if (closed) {
                false
            } else {
                currentSession.set(replacement)
                lastProcessId.set(replacement.processId)
                starts.incrementAndGet()
                true
            }
        }
        if (!published) {
            replacement.close()
            throw IllegalStateException("Plugin worker closed during launch")
        }
        return replacement
    }
}
