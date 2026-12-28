package com.lagradost.cloudstream3.desktop.player.ytdl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal object BoundedProcessOutput {
    suspend fun run(args: List<String>, timeoutMs: Long, maxBytes: Int = 32 * 1024 * 1024): String? {
        require(timeoutMs > 0 && maxBytes > 0)
        if (com.sun.jna.Platform.isWindows()) return runWindows(args, timeoutMs, maxBytes)
        val process = ProcessBuilder(args).redirectErrorStream(false).start()
        val readers = Executors.newFixedThreadPool(2) { task ->
            Thread(task, "metadata-process-reader").apply { isDaemon = true }
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val descendants = java.util.concurrent.ConcurrentHashMap<Long, ProcessHandle>()
        try {
            val output = readers.submit<String> {
                try {
                    process.inputStream.use { stream ->
                        val bytes = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            if (count > maxBytes - bytes.size()) throw IOException("Metadata output limit exceeded")
                            bytes.write(buffer, 0, count)
                        }
                        bytes.toString(Charsets.UTF_8.name())
                    }
                } catch (error: IOException) {
                    process.destroyForcibly()
                    throw error
                }
            }
            val errors = readers.submit<Unit> {
                process.errorStream.use { stream ->
                    val buffer = ByteArray(8192)
                    while (stream.read(buffer) >= 0) { /* Drain without retaining potentially private output. */ }
                }
            }
            return try {
                runInterruptible(Dispatchers.IO) {
                    fun remaining(): Long = (deadline - System.nanoTime()).coerceAtLeast(1)
                    while (true) {
                        process.descendants().forEach { descendants[it.pid()] = it }
                        if (process.waitFor(remaining().coerceAtMost(TimeUnit.MILLISECONDS.toNanos(25)), TimeUnit.NANOSECONDS)) break
                        if (System.nanoTime() >= deadline) return@runInterruptible null
                    }
                    val result = output.get(remaining(), TimeUnit.NANOSECONDS)
                    errors.get(remaining(), TimeUnit.NANOSECONDS)
                    if (process.exitValue() == 0) result else null
                }
            } catch (_: TimeoutException) {
                null
            } catch (_: ExecutionException) {
                null
            }
        } finally {
            process.descendants().forEach { descendants[it.pid()] = it }
            descendants.values.forEach { if (it.isAlive) it.destroyForcibly() }
            if (process.isAlive) process.destroyForcibly()
            // A descendant can inherit a pipe after the parent exits. Closing a
            // stream while a reader holds its monitor must not block cancellation.
            listOf(process.inputStream, process.errorStream, process.outputStream).forEach { stream ->
                Thread({ runCatching { stream.close() } }, "metadata-pipe-close").apply { isDaemon = true }.start()
            }
            readers.shutdownNow()
        }
    }

    private suspend fun runWindows(args: List<String>, timeoutMs: Long, maxBytes: Int): String? {
        val process = WindowsJobProcess.start(args)
        val readers = try {
            Executors.newFixedThreadPool(2) { task ->
                Thread(task, "metadata-process-reader").apply { isDaemon = true }
            }
        } catch (error: Throwable) {
            process.close()
            throw error
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        try {
            val output = readers.submit<String> {
                try {
                    process.stdout.use { stream ->
                        val bytes = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count < 0) break
                            if (count > maxBytes - bytes.size()) throw IOException("Metadata output limit exceeded")
                            bytes.write(buffer, 0, count)
                        }
                        bytes.toString(Charsets.UTF_8.name())
                    }
                } catch (error: IOException) {
                    process.closeJob()
                    throw error
                }
            }
            val errors = readers.submit<Unit> {
                process.stderr.use { stream ->
                    val buffer = ByteArray(8192)
                    while (stream.read(buffer) >= 0) { /* Drain without retaining output. */ }
                }
            }
            return try {
                runInterruptible(Dispatchers.IO) {
                    fun remaining() = (deadline - System.nanoTime()).coerceAtLeast(1)
                    while (!process.waitFor(remaining().coerceAtMost(TimeUnit.MILLISECONDS.toNanos(25)))) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        if (System.nanoTime() >= deadline) return@runInterruptible null
                    }
                    val result = output.get(remaining(), TimeUnit.NANOSECONDS)
                    errors.get(remaining(), TimeUnit.NANOSECONDS)
                    if (process.exitCode() == 0) result else null
                }
            } catch (_: TimeoutException) {
                null
            } catch (_: ExecutionException) {
                null
            }
        } finally {
            process.close()
            readers.shutdownNow()
        }
    }
}

/** Windows x64 process created atomically in a non-breakaway, kill-on-close job. */
internal class WindowsJobProcess private constructor(
    private val job: com.sun.jna.platform.win32.WinNT.HANDLE,
    private val process: com.sun.jna.platform.win32.WinNT.HANDLE,
    val stdout: java.io.InputStream,
    val stderr: java.io.InputStream,
) : AutoCloseable {
    private val jobClosed = java.util.concurrent.atomic.AtomicBoolean(false)

    fun closeJob() {
        if (jobClosed.compareAndSet(false, true)) com.sun.jna.platform.win32.Kernel32.INSTANCE.CloseHandle(job)
    }

    fun waitFor(nanos: Long): Boolean {
        val millis = ((nanos + 999_999) / 1_000_000).coerceIn(1, 25).toInt()
        return when (com.sun.jna.platform.win32.Kernel32.INSTANCE.WaitForSingleObject(process, millis)) {
            0 -> true
            258 -> false
            else -> throw IOException("Waiting for metadata process failed")
        }
    }

    fun exitCode(): Int {
        val code = com.sun.jna.ptr.IntByReference()
        if (!com.sun.jna.platform.win32.Kernel32.INSTANCE.GetExitCodeProcess(process, code)) {
            throw IOException("Reading metadata process exit code failed")
        }
        return code.value
    }

    override fun close() {
        closeJob()
        com.sun.jna.platform.win32.Kernel32.INSTANCE.CloseHandle(process)
        listOf(stdout, stderr).forEach { stream ->
            Thread({ runCatching { stream.close() } }, "metadata-pipe-close").apply { isDaemon = true }.start()
        }
    }

    companion object {
        private val kernel get() = com.sun.jna.platform.win32.Kernel32.INSTANCE

        @com.sun.jna.Structure.FieldOrder("startup", "attributes")
        class StartupInfoEx : com.sun.jna.Structure() {
            @JvmField var startup = com.sun.jna.platform.win32.WinBase.STARTUPINFO()

            @JvmField var attributes: com.sun.jna.Pointer? = null
        }

        interface JobApi : com.sun.jna.win32.StdCallLibrary {
            fun CreateJobObjectW(attributes: com.sun.jna.Pointer?, name: com.sun.jna.WString?): com.sun.jna.platform.win32.WinNT.HANDLE?
            fun SetInformationJobObject(job: com.sun.jna.platform.win32.WinNT.HANDLE, infoClass: Int, info: com.sun.jna.Pointer, size: Int): Boolean
            fun InitializeProcThreadAttributeList(list: com.sun.jna.Pointer?, count: Int, flags: Int, size: com.sun.jna.Pointer): Boolean
            fun UpdateProcThreadAttribute(
                list: com.sun.jna.Pointer,
                flags: Int,
                attribute: com.sun.jna.platform.win32.BaseTSD.ULONG_PTR,
                value: com.sun.jna.Pointer,
                size: com.sun.jna.platform.win32.BaseTSD.SIZE_T,
                previous: com.sun.jna.Pointer?,
                returned: com.sun.jna.Pointer?,
            ): Boolean
            fun DeleteProcThreadAttributeList(list: com.sun.jna.Pointer)
            fun CreateProcessW(
                application: com.sun.jna.WString,
                command: CharArray,
                processAttributes: com.sun.jna.Pointer?,
                threadAttributes: com.sun.jna.Pointer?,
                inheritHandles: Boolean,
                flags: Int,
                environment: com.sun.jna.Pointer?,
                directory: com.sun.jna.WString?,
                startup: com.sun.jna.Pointer,
                result: com.sun.jna.platform.win32.WinBase.PROCESS_INFORMATION,
            ): Boolean
        }

        internal fun quoteArgument(argument: String): String {
            require(0.toChar() !in argument)
            val result = StringBuilder("\"")
            var slashes = 0
            for (char in argument) {
                when (char) {
                    '\\' -> slashes++
                    '"' -> {
                        repeat(slashes * 2 + 1) { result.append('\\') }
                        result.append('"')
                        slashes = 0
                    }
                    else -> {
                        repeat(slashes) { result.append('\\') }
                        result.append(char)
                        slashes = 0
                    }
                }
            }
            repeat(slashes * 2) { result.append('\\') }
            return result.append('"').toString()
        }

        private class Pipe(private val handle: com.sun.jna.platform.win32.WinNT.HANDLE) : java.io.InputStream() {
            private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
            }

            @Synchronized override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
                if (length == 0) return 0
                if (closed.get()) return -1
                val target = if (offset == 0) buffer else ByteArray(length)
                val count = com.sun.jna.ptr.IntByReference()
                if (!kernel.ReadFile(handle, target, length, count, null)) {
                    val error = com.sun.jna.Native.getLastError()
                    if (error == 109 || error == 232) return -1
                    throw IOException("Reading metadata pipe failed ($error)")
                }
                if (count.value == 0) return -1
                if (offset != 0) target.copyInto(buffer, offset, 0, count.value)
                return count.value
            }

            @Synchronized override fun close() {
                if (closed.compareAndSet(false, true)) kernel.CloseHandle(handle)
            }
        }

        fun start(args: List<String>, workingDirectory: java.io.File? = null): WindowsJobProcess {
            require(com.sun.jna.Native.POINTER_SIZE == 8) { "Metadata containment requires Windows x64" }
            require(args.isNotEmpty() && java.io.File(args[0]).isAbsolute) { "An absolute executable is required" }
            val api = com.sun.jna.Native.load("kernel32", JobApi::class.java)
            val owned = mutableListOf<com.sun.jna.platform.win32.WinNT.HANDLE>()
            fun own(handle: com.sun.jna.platform.win32.WinNT.HANDLE?): com.sun.jna.platform.win32.WinNT.HANDLE {
                if (handle == null || handle.pointer == null || com.sun.jna.Pointer.nativeValue(handle.pointer) == -1L) {
                    throw IOException("Creating metadata process resources failed")
                }
                owned.add(handle)
                return handle
            }
            fun checkCall(ok: Boolean, operation: String) {
                if (!ok) throw IOException("$operation failed (" + com.sun.jna.Native.getLastError() + ")")
            }
            val security = com.sun.jna.platform.win32.WinBase.SECURITY_ATTRIBUTES().apply {
                dwLength = com.sun.jna.platform.win32.WinDef.DWORD(size().toLong())
                bInheritHandle = true
            }
            try {
                val job = own(api.CreateJobObjectW(null, null))
                // Win64 JOBOBJECT_EXTENDED_LIMIT_INFORMATION, with LimitFlags at offset 16.
                val limits = com.sun.jna.Memory(144).apply {
                    clear()
                    setInt(16, 0x2000)
                }
                checkCall(api.SetInformationJobObject(job, 9, limits, 144), "Setting job limits")
                fun pipe(): Pair<com.sun.jna.platform.win32.WinNT.HANDLE, com.sun.jna.platform.win32.WinNT.HANDLE> {
                    val read = com.sun.jna.platform.win32.WinNT.HANDLEByReference()
                    val write = com.sun.jna.platform.win32.WinNT.HANDLEByReference()
                    checkCall(kernel.CreatePipe(read, write, security, 0), "Creating pipe")
                    val r = own(read.value)
                    val w = own(write.value)
                    checkCall(kernel.SetHandleInformation(r, 1, 0), "Restricting pipe inheritance")
                    return r to w
                }
                val (outRead, outWrite) = pipe()
                val (errRead, errWrite) = pipe()
                val input = own(kernel.CreateFile("NUL", 0x80000000.toInt(), 3, security, 3, 0x80, null))
                val size = com.sun.jna.Memory(8).apply { clear() }
                api.InitializeProcThreadAttributeList(null, 2, 0, size)
                val bytes = size.getLong(0)
                if (bytes <= 0 || bytes > 65536) throw IOException("Invalid process attribute size")
                val attributeList = com.sun.jna.Memory(bytes)
                checkCall(api.InitializeProcThreadAttributeList(attributeList, 2, 0, size), "Initializing process attributes")
                val jobs = com.sun.jna.Memory(8).apply { setPointer(0, job.pointer) }
                val handles = com.sun.jna.Memory(24).apply {
                    setPointer(0, input.pointer)
                    setPointer(8, outWrite.pointer)
                    setPointer(16, errWrite.pointer)
                }
                try {
                    fun attribute(id: Long, value: com.sun.jna.Pointer, bytes: Long) {
                        checkCall(
                            api.UpdateProcThreadAttribute(
                                attributeList,
                                0,
                                com.sun.jna.platform.win32.BaseTSD.ULONG_PTR(id),
                                value,
                                com.sun.jna.platform.win32.BaseTSD.SIZE_T(bytes),
                                null,
                                null,
                            ),
                            "Setting process attribute",
                        )
                    }
                    attribute(0x2000d, jobs, 8)
                    attribute(0x20002, handles, 24)
                    val startup = StartupInfoEx().apply {
                        attributes = attributeList
                        startup.cb = com.sun.jna.platform.win32.WinDef.DWORD(size().toLong())
                        startup.dwFlags = 0x100
                        startup.hStdInput = input
                        startup.hStdOutput = outWrite
                        startup.hStdError = errWrite
                        write()
                    }
                    val result = com.sun.jna.platform.win32.WinBase.PROCESS_INFORMATION()
                    val command = (args.joinToString(" ", transform = ::quoteArgument) + 0.toChar()).toCharArray()
                    val started = api.CreateProcessW(
                        com.sun.jna.WString(args[0]), command, null, null, true,
                        0x80000 or 0x08000000, null, workingDirectory?.absolutePath?.let { com.sun.jna.WString(it) },
                        startup.pointer, result,
                    )
                    checkCall(started, "Starting contained metadata process")
                    val process = own(result.hProcess)
                    own(result.hThread)
                    val managed = WindowsJobProcess(job, process, Pipe(outRead), Pipe(errRead))
                    owned.remove(job)
                    owned.remove(process)
                    owned.remove(outRead)
                    owned.remove(errRead)
                    return managed
                } finally {
                    api.DeleteProcThreadAttributeList(attributeList)
                    jobs.close()
                    handles.close()
                    attributeList.close()
                }
            } finally {
                owned.asReversed().forEach { kernel.CloseHandle(it) }
            }
        }
    }
}
