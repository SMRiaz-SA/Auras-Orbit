package com.lagradost.cloudstream3.desktop.torrent

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.desktop.download.AppDownloadManager
import com.lagradost.cloudstream3.desktop.download.DownloadSizeLimits
import com.lagradost.cloudstream3.desktop.player.ytdl.WindowsJobProcess
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.platform.PlatformPaths
import com.lagradost.common.storage.DesktopDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.HexFormat
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class TorrServerEndpoint(val baseUrl: String, val authorization: String) {
    override fun toString(): String = "TorrServerEndpoint(loopback)"
}

internal interface TorrServerRuntime {
    suspend fun resolveBinary(fallback: suspend () -> File): File

    fun launch(command: List<String>, workingDirectory: File, logFile: File): Process

    fun isHealthy(endpoint: TorrServerEndpoint): Boolean
}

private object ProductionTorrServerRuntime : TorrServerRuntime {
    private val healthClient = HttpClient.newBuilder()
        .proxy(ProxySelector.of(null))
        .connectTimeout(Duration.ofMillis(500))
        .build()

    override suspend fun resolveBinary(fallback: suspend () -> File): File = fallback()

    override fun launch(command: List<String>, workingDirectory: File, logFile: File): Process =
        if (com.sun.jna.Platform.isWindows()) {
            WindowsJobOwnedProcess.start(command, workingDirectory, logFile)
        } else {
            ProcessBuilder(command)
                .directory(workingDirectory)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
                .start()
        }

    override fun isHealthy(endpoint: TorrServerEndpoint): Boolean = try {
        fun status(authorized: Boolean): Int {
            val request = HttpRequest.newBuilder(URI.create("${endpoint.baseUrl}/torrents"))
                .timeout(Duration.ofMillis(1000))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"action":"list"}"""))
            if (authorized) request.header("Authorization", endpoint.authorization)
            return healthClient.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
        }
        status(true) == 200 && status(false) == 401
    } catch (_: Exception) {
        false
    }
}

internal data class VerifiedTorrServerExecutable(val file: File, val version: String)

/** Reuse only a file whose bytes match the trusted release asset for an exact recorded version. */
internal suspend fun resolveVerifiedTorrServerExecutable(
    targetFile: File,
    installedVersion: String,
    downloadVersion: String,
    verifyReleaseAsset: suspend (File, String) -> Boolean,
    downloadReleaseAsset: suspend (String) -> Unit,
): VerifiedTorrServerExecutable {
    require(downloadVersion.matches(TORRSERVER_RELEASE_VERSION)) { "Invalid TorrServer release version" }

    suspend fun isVerified(version: String): Boolean {
        if (!version.matches(TORRSERVER_RELEASE_VERSION) || !targetFile.isFile) return false
        if (targetFile.length() !in DownloadSizeLimits.MIN_VERIFIED_EXECUTABLE_BYTES..DownloadSizeLimits.EXECUTABLE_BYTES) {
            return false
        }
        return verifyReleaseAsset(targetFile, version)
    }

    val verifiedVersion = if (isVerified(installedVersion)) {
        installedVersion
    } else {
        downloadReleaseAsset(downloadVersion)
        if (!isVerified(downloadVersion)) {
            throw IllegalStateException("TorrServer release asset could not be verified")
        }
        downloadVersion
    }
    targetFile.setExecutable(true)
    return VerifiedTorrServerExecutable(targetFile, verifiedVersion)
}

private val TORRSERVER_RELEASE_VERSION = Regex("MatriX\\.[0-9]+(?:\\.[0-9]+)*")

internal data class PackagedTorrServerExecutable(val file: File, val version: String, val sha256: String)

private const val PACKAGED_TORRSERVER_DIRECTORY = "torrserver"
private const val PACKAGED_TORRSERVER_FILENAME = "TorrServer-windows-amd64.exe"
private const val PACKAGED_TORRSERVER_MANIFEST_FILENAME = "TorrServer-build.json"
private const val PACKAGED_TORRSERVER_VERSION = "MatriX.152"
private const val PACKAGED_TORRSERVER_SOURCE_COMMIT = "cfefc6c99699471d96d781fe3a3e30f300fc56a5"
private const val PACKAGED_TORRSERVER_DEPENDENCY_COMMIT = "0da80895fafaa007c8814c3d54382cd32b7922ab"
private const val MAX_PACKAGED_TORRSERVER_BYTES = 256L * 1024 * 1024

/** Return null only when no patched engine was packaged; an incomplete or mismatched package is an error. */
internal fun resolvePackagedTorrServerExecutable(resourcesRoot: File?): PackagedTorrServerExecutable? {
    resourcesRoot ?: return null
    val directory = File(resourcesRoot, PACKAGED_TORRSERVER_DIRECTORY)
    val executable = File(directory, PACKAGED_TORRSERVER_FILENAME)
    val manifestFile = File(directory, PACKAGED_TORRSERVER_MANIFEST_FILENAME)
    val executableExists = Files.exists(executable.toPath(), LinkOption.NOFOLLOW_LINKS)
    val manifestExists = Files.exists(manifestFile.toPath(), LinkOption.NOFOLLOW_LINKS)
    if (!executableExists && !manifestExists) return null

    require(
        Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(directory.toPath()),
    ) { "Packaged TorrServer resource directory is invalid" }
    require(executableExists && manifestExists) { "Packaged TorrServer executable and manifest must both be present" }
    require(Files.isRegularFile(executable.toPath(), LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(executable.toPath())) {
        "Packaged TorrServer executable is not a regular file"
    }
    require(Files.isRegularFile(manifestFile.toPath(), LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(manifestFile.toPath())) {
        "Packaged TorrServer manifest is not a regular file"
    }

    val manifest = try {
        jacksonObjectMapper().readTree(manifestFile)
    } catch (error: Exception) {
        throw IllegalStateException("Packaged TorrServer manifest is invalid JSON", error)
    }
    require(manifest.isObject) { "Packaged TorrServer manifest must be an object" }
    require(manifest.path("formatVersion").takeIf { it.isIntegralNumber }?.asInt() == 1) {
        "Packaged TorrServer manifest version is unsupported"
    }
    val version = manifest.path("version").asText().trim()
    require(version == PACKAGED_TORRSERVER_VERSION) { "Packaged TorrServer version is unsupported" }
    require(manifest.path("binaryFilename").asText() == PACKAGED_TORRSERVER_FILENAME) {
        "Packaged TorrServer manifest filename does not match the executable"
    }
    require(manifest.path("sourceCommit").asText() == PACKAGED_TORRSERVER_SOURCE_COMMIT) {
        "Packaged TorrServer source commit is unsupported"
    }
    require(manifest.path("dependencyCommit").asText() == PACKAGED_TORRSERVER_DEPENDENCY_COMMIT) {
        "Packaged TorrServer dependency commit is unsupported"
    }
    require(manifest.path("buildId").asText().isNotBlank()) { "Packaged TorrServer build ID is missing" }

    val expectedSize = manifest.path("sizeBytes").takeIf { it.isIntegralNumber }?.asLong()
        ?: throw IllegalArgumentException("Packaged TorrServer size is missing")
    val actualSize = Files.size(executable.toPath())
    require(expectedSize in 1..MAX_PACKAGED_TORRSERVER_BYTES && actualSize == expectedSize) {
        "Packaged TorrServer executable size does not match its manifest"
    }
    val expectedSha256 = manifest.path("sha256").asText()
    require(expectedSha256.matches(Regex("[0-9a-f]{64}"))) { "Packaged TorrServer SHA-256 is invalid" }
    val actualSha256 = sha256File(executable)
    require(actualSha256 == expectedSha256) { "Packaged TorrServer executable checksum does not match its manifest" }

    return PackagedTorrServerExecutable(executable, version, actualSha256)
}

private fun sha256File(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Process facade for the Windows job-contained TorrServer child. The native job is
 * assigned during CreateProcess, so closing Orbit also closes the job and kills
 * TorrServer's descendants instead of leaving an orphaned server behind.
 */
private class WindowsJobOwnedProcess private constructor(
    private val owned: WindowsJobProcess,
    private val logOutput: FileOutputStream,
) : Process() {
    private val processLock = Any()
    private val outputLock = Any()
    private val remainingReaders = AtomicInteger(2)

    @Volatile private var cachedExitCode: Int? = null

    @Volatile private var nativeClosed = false

    init {
        Thread({ drain(owned.stdout) }, "torrserver-stdout").apply {
            isDaemon = true
            start()
        }
        Thread({ drain(owned.stderr) }, "torrserver-stderr").apply {
            isDaemon = true
            start()
        }
    }

    override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

    override fun getInputStream(): InputStream = owned.stdout

    override fun getErrorStream(): InputStream = owned.stderr

    override fun waitFor(): Int {
        while (!observeExit()) {
            owned.waitFor(TimeUnit.MILLISECONDS.toNanos(25))
        }
        return checkNotNull(cachedExitCode)
    }

    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
        val timeoutNanos = unit.toNanos(timeout).coerceAtLeast(0)
        val deadline = System.nanoTime() + timeoutNanos
        while (!observeExit()) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) return false
            owned.waitFor(remaining.coerceAtMost(TimeUnit.MILLISECONDS.toNanos(25)))
        }
        return true
    }

    override fun exitValue(): Int {
        if (!observeExit()) throw IllegalThreadStateException("TorrServer process is still running")
        return checkNotNull(cachedExitCode)
    }

    override fun destroy() {
        owned.closeJob()
    }

    override fun destroyForcibly(): Process {
        destroy()
        return this
    }

    override fun isAlive(): Boolean = !observeExit()

    private fun observeExit(): Boolean = synchronized(processLock) {
        cachedExitCode?.let { return@synchronized true }
        if (!owned.waitFor(TimeUnit.MILLISECONDS.toNanos(1))) return@synchronized false
        cachedExitCode = owned.exitCode()
        if (!nativeClosed) {
            nativeClosed = true
            owned.close()
        }
        true
    }

    private fun drain(input: InputStream) {
        var logAvailable = true
        try {
            input.use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (logAvailable) {
                        try {
                            synchronized(outputLock) {
                                logOutput.write(buffer, 0, count)
                                logOutput.flush()
                            }
                        } catch (_: IOException) {
                            // Continue draining the child even if the log destination fails.
                            logAvailable = false
                        }
                    }
                }
            }
        } catch (_: IOException) {
            // Process shutdown closes the inherited pipe handles.
        } finally {
            if (remainingReaders.decrementAndGet() == 0) {
                synchronized(outputLock) { runCatching { logOutput.close() } }
            }
        }
    }

    companion object {
        fun start(command: List<String>, workingDirectory: File, logFile: File): WindowsJobOwnedProcess {
            logFile.parentFile?.let { Files.createDirectories(it.toPath()) }
            val logOutput = FileOutputStream(logFile, true)
            val owned = try {
                WindowsJobProcess.start(command, workingDirectory)
            } catch (error: Throwable) {
                runCatching { logOutput.close() }
                throw error
            }
            return try {
                WindowsJobOwnedProcess(owned, logOutput)
            } catch (error: Throwable) {
                runCatching { owned.close() }
                runCatching { logOutput.close() }
                throw error
            }
        }
    }
}

/** MatriX.152's `blocklist` parser accepts PeerGuardian P2P IPv4 start-end ranges. */
internal const val TORRSERVER_PEER_BLOCKLIST = """
Orbit unspecified:0.0.0.0-0.255.255.255
Orbit private:10.0.0.0-10.255.255.255
Orbit shared carrier space:100.64.0.0-100.127.255.255
Orbit loopback:127.0.0.0-127.255.255.255
Orbit link local:169.254.0.0-169.254.255.255
Orbit private:172.16.0.0-172.31.255.255
Orbit protocol assignments:192.0.0.0-192.0.0.8
Orbit protocol assignments:192.0.0.11-192.0.0.255
Orbit documentation:192.0.2.0-192.0.2.255
Orbit deprecated relay:192.88.99.0-192.88.99.255
Orbit private:192.168.0.0-192.168.255.255
Orbit benchmark:198.18.0.0-198.19.255.255
Orbit documentation:198.51.100.0-198.51.100.255
Orbit documentation:203.0.113.0-203.0.113.255
Orbit multicast:224.0.0.0-239.255.255.255
Orbit reserved:240.0.0.0-255.255.255.255
""".trimIndent() + "\n"

/** Fresh session settings preserve public retracker behavior; private torrent trackers are enforced natively. */
internal const val TORRSERVER_SESSION_SETTINGS = """
{"BitTorr":{
  "CacheSize":67108864,
  "ReaderReadAHead":95,
  "PreloadCache":50,
  "UseDisk":false,
  "TorrentsSavePath":"",
  "RemoveCacheOnDrop":false,
  "ForceEncrypt":false,
  "RetrackersMode":1,
  "TrackersListURL":"",
  "TorrentDisconnectTimeout":30,
  "EnableDebug":false,
  "EnableDLNA":false,
  "EnableBonjour":false,
  "FriendlyName":"",
  "EnableRutorSearch":false,
  "EnableTorznabSearch":false,
  "TorznabUrls":[],
  "TMDBSettings":{"APIKey":"","APIURL":"https://api.themoviedb.org","ImageURL":"https://image.tmdb.org","ImageURLRu":"https://imagetmdb.com"},
  "EnableIPv6":false,
  "DisableTCP":false,
  "DisableUTP":false,
  "DisableUPNP":true,
  "DisableDHT":false,
  "DisablePEX":false,
  "DisableUpload":false,
  "DownloadRateLimit":0,
  "UploadRateLimit":0,
  "ConnectionsLimit":25,
  "PeersListenPort":0,
  "EnableLPD":false,
  "LPDIPv6":false,
  "SslPort":0,
  "SslCert":"",
  "SslKey":"",
  "ResponsiveMode":true,
  "ShowFSActiveTorr":true,
  "StoreSettingsInJson":true,
  "StoreViewedInJson":false,
  "TrackTimecode":false,
  "MergeAllM3U":false
}}
""".trimIndent()

internal fun writeTorrServerNetworkPolicy(directory: Path) {
    Files.writeString(
        directory.resolve("blocklist"),
        TORRSERVER_PEER_BLOCKLIST,
        Charsets.UTF_8,
        java.nio.file.StandardOpenOption.CREATE_NEW,
        java.nio.file.StandardOpenOption.WRITE,
    )
    Files.writeString(
        directory.resolve("settings.json"),
        TORRSERVER_SESSION_SETTINGS,
        Charsets.UTF_8,
        java.nio.file.StandardOpenOption.CREATE_NEW,
        java.nio.file.StandardOpenOption.WRITE,
    )
}

private const val TORRSERVER_SESSION_OWNER_MARKER = ".orbit-owner"
private const val TORRSERVER_SESSION_OWNER_MARKER_VERSION = "1"
private const val TORRSERVER_SESSION_OWNER_MARKER_MAX_BYTES = 256

internal data class TorrServerSessionOwnerIdentity(val processId: Long, val processStartTimeMillis: Long)

internal sealed class TorrServerOwnerProcessStatus {
    data class Running(val processStartTimeMillis: Long?) : TorrServerOwnerProcessStatus()
    object NotRunning : TorrServerOwnerProcessStatus()
}

internal data class TorrServerSessionReapResult(
    val removed: Int = 0,
    val failed: Int = 0,
    val retainedLive: Int = 0,
    val ignoredUnknown: Int = 0,
)

/** Non-Windows child processes are not kill-on-close contained, so their sessions are unsafe to reap. */
internal fun reapStaleTorrServerSessionsIfSafe(
    platformIsWindows: Boolean,
    root: Path,
    ownerStatus: (Long) -> TorrServerOwnerProcessStatus,
    removeDirectory: (Path) -> Boolean,
): TorrServerSessionReapResult {
    if (!platformIsWindows) return TorrServerSessionReapResult()
    return reapStaleTorrServerSessions(root, ownerStatus, removeDirectory)
}

internal fun currentTorrServerSessionOwnerIdentity(): TorrServerSessionOwnerIdentity {
    val process = ProcessHandle.current()
    val processStartTimeMillis = process.info().startInstant().orElse(null)?.toEpochMilli()
        ?: error("Current process start identity is unavailable")
    return TorrServerSessionOwnerIdentity(process.pid(), processStartTimeMillis)
}

internal fun lookupTorrServerOwnerProcess(processId: Long): TorrServerOwnerProcessStatus {
    val process = ProcessHandle.of(processId).orElse(null)
        ?: return TorrServerOwnerProcessStatus.NotRunning
    if (!process.isAlive) return TorrServerOwnerProcessStatus.NotRunning
    return TorrServerOwnerProcessStatus.Running(process.info().startInstant().orElse(null)?.toEpochMilli())
}

/** Atomically write the PID/start-time pair so a killed owner leaves a verifiable marker. */
internal fun writeTorrServerSessionOwnerMarker(directory: Path, identity: TorrServerSessionOwnerIdentity) {
    require(identity.processId > 0 && identity.processStartTimeMillis > 0) { "Invalid TorrServer session owner identity" }
    require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(directory)) {
        "TorrServer session directory must be a real directory"
    }

    val marker = directory.resolve(TORRSERVER_SESSION_OWNER_MARKER)
    val temporary = directory.resolve("$TORRSERVER_SESSION_OWNER_MARKER-${java.util.UUID.randomUUID()}.tmp")
    val content = "version=$TORRSERVER_SESSION_OWNER_MARKER_VERSION\npid=${identity.processId}\nstart=${identity.processStartTimeMillis}\n"
    try {
        FileChannel.open(
            temporary,
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS,
        ).use { channel ->
            val bytes = StandardCharsets.UTF_8.encode(content)
            while (bytes.hasRemaining()) channel.write(bytes)
            channel.force(true)
        }
        Files.move(temporary, marker, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(temporary)
    }
}

private fun readTorrServerSessionOwnerMarker(directory: Path): TorrServerSessionOwnerIdentity? {
    return try {
        val marker = directory.resolve(TORRSERVER_SESSION_OWNER_MARKER)
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(marker)) return null
        val bytes = ByteBuffer.allocate(TORRSERVER_SESSION_OWNER_MARKER_MAX_BYTES + 1)
        Files.newByteChannel(marker, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
            while (bytes.hasRemaining() && channel.read(bytes) > 0) Unit
        }
        if (bytes.position() > TORRSERVER_SESSION_OWNER_MARKER_MAX_BYTES) return null
        bytes.flip()
        val lines = StandardCharsets.UTF_8.decode(bytes).toString()
            .split('\n')
            .dropLastWhile { it.isEmpty() }
            .map { it.removeSuffix("\r") }
        if (lines.size != 3 || lines[0] != "version=$TORRSERVER_SESSION_OWNER_MARKER_VERSION") return null
        val processId = lines[1].removePrefix("pid=").takeIf { it != lines[1] }?.toLongOrNull() ?: return null
        val processStartTimeMillis = lines[2].removePrefix("start=").takeIf { it != lines[2] }?.toLongOrNull() ?: return null
        if (processId <= 0 || processStartTimeMillis <= 0) return null
        TorrServerSessionOwnerIdentity(processId, processStartTimeMillis)
    } catch (_: Exception) {
        null
    }
}

/** Reap only direct, marked Orbit session directories whose recorded owner is definitely stale. */
internal fun reapStaleTorrServerSessions(
    root: Path,
    ownerStatus: (Long) -> TorrServerOwnerProcessStatus,
    removeDirectory: (Path) -> Boolean,
): TorrServerSessionReapResult {
    val normalizedRoot = root.toAbsolutePath().normalize()
    if (!Files.isDirectory(normalizedRoot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(normalizedRoot)) {
        return TorrServerSessionReapResult()
    }

    var removed = 0
    var failed = 0
    var retainedLive = 0
    var ignoredUnknown = 0
    Files.list(normalizedRoot).use { entries ->
        entries.forEach { entry ->
            val candidate = entry.toAbsolutePath().normalize()
            if (candidate.parent != normalizedRoot || !candidate.fileName.toString().startsWith("orbit-session-")) {
                return@forEach
            }
            if (Files.isSymbolicLink(candidate) || !Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
                ignoredUnknown++
                return@forEach
            }
            val identity = readTorrServerSessionOwnerMarker(candidate)
            if (identity == null) {
                ignoredUnknown++
                return@forEach
            }
            val status = try {
                ownerStatus(identity.processId)
            } catch (_: Exception) {
                ignoredUnknown++
                return@forEach
            }
            val isDefinitelyStale = when (status) {
                TorrServerOwnerProcessStatus.NotRunning -> true
                is TorrServerOwnerProcessStatus.Running -> status.processStartTimeMillis?.let { it != identity.processStartTimeMillis } ?: false
            }
            if (!isDefinitelyStale) {
                retainedLive++
                return@forEach
            }
            val deleted = try {
                removeDirectory(candidate)
            } catch (_: Exception) {
                false
            }
            if (deleted) removed++ else failed++
        }
    }
    return TorrServerSessionReapResult(removed, failed, retainedLive, ignoredUnknown)
}

class DesktopTorrServerBinary internal constructor(
    private val runtime: TorrServerRuntime = ProductionTorrServerRuntime,
    private val binaryFileOverride: (() -> File)? = null,
    private val startupDownloadStarter: ((String, File) -> Job)? = null,
    private val startupDownloadCanceller: ((Job) -> Unit)? = null,
    private val portOverride: (() -> Int)? = null,
    private val portProbe: ((Int) -> Boolean)? = null,
    private val installedVersionReader: (() -> String)? = null,
    private val requestedVersionReader: (() -> String)? = null,
    private val installedVersionWriter: ((String) -> Unit)? = null,
    private val sessionDirectoryRemovalHook: ((Path) -> Unit)? = null,
    private val stopStartupTimeoutMs: Long = STOP_STARTUP_TIMEOUT_MS,
    private val sessionDirectoryRoot: (() -> Path)? = null,
    private val logFileOverride: (() -> File)? = null,
) {
    private class Session(val process: Process, val endpoint: TorrServerEndpoint, val directory: Path) {
        val retired = AtomicBoolean(false)

        @Volatile var ready = false
    }

    @Volatile private var active: Session? = null

    @Volatile private var stopRequested = false

    @Volatile private var startupDownloadJob: Job? = null
    private val lifecycleLock = Any()
    private val stopLock = Any()
    private val sessionDirectoryCleanupLock = Any()
    private var pendingSessionDirectory: Path? = null
    private var startupCompletion: CountDownLatch? = null
    private var stopInProgress = false
    private val isStarting = AtomicBoolean(false)
    private val startupDownloadTaskId = "torrserver-startup-${java.util.UUID.randomUUID()}"

    val port: Int
        get() = portOverride?.invoke() ?: DesktopDataStore.getKey<Int>(DesktopDataStore.PREF_P2P_PORT) ?: 8091

    val baseUrl: String
        get() = active?.endpoint?.baseUrl ?: "http://127.0.0.1:$port"

    internal fun requireEndpoint(): TorrServerEndpoint = active?.takeIf { it.ready && it.process.isAlive && !it.retired.get() }?.endpoint
        ?: error("Authenticated TorrServer session is unavailable")

    init {
        Runtime.getRuntime().addShutdownHook(
            Thread {
                runCatching { stop() }
            }.apply {
                name = "cloudstream-torrserver-shutdown"
            },
        )
    }

    suspend fun start(): Unit = withContext(Dispatchers.IO) {
        if (isRunning()) return@withContext
        val attemptCompletion = CountDownLatch(1)
        val acquiredStart = synchronized(lifecycleLock) {
            check(!stopInProgress) { "TorrServer stop is still in progress" }
            if (!isStarting.compareAndSet(false, true)) {
                false
            } else {
                stopRequested = false
                startupCompletion = attemptCompletion
                true
            }
        }
        if (!acquiredStart) {
            repeat(450) {
                if (isRunning()) return@withContext
                if (!isStarting.get()) throw IllegalStateException("The TorrServer start attempt did not become healthy")
                delay(200)
            }
            throw IllegalStateException("The TorrServer start attempt did not become healthy within 90 seconds")
        }

        var createdDirectory: Path? = null
        var started: Session? = null
        var ready = false
        try {
            val stale = synchronized(lifecycleLock) {
                active?.also {
                    check(!it.process.isAlive) { "Existing TorrServer process is still alive after stop; retry cleanup after it exits" }
                }
            }
            stale?.let(::retire)
            check(retryPendingSessionDirectoryRemoval()) {
                "Existing TorrServer session directory cleanup is still pending; retry stop before starting"
            }
            check(synchronized(lifecycleLock) { active == null }) {
                "Existing TorrServer session cleanup is still pending; retry stop before starting"
            }
            check(!stopRequested) { "TorrServer startup was stopped" }
            val selectedPort = port
            require(selectedPort in 1024..65535) { "Invalid TorrServer port" }
            val portOccupied = portProbe?.invoke(selectedPort) ?: isPortAcceptingConnections(selectedPort)
            check(!portOccupied) { "The TorrServer port is already occupied by another process. Choose another port." }
            val binaryFile = runtime.resolveBinary { resolveOrDownloadBinary() }
            check(!stopRequested) { "TorrServer startup was stopped" }

            val cacheRoot = sessionDirectoryRoot?.invoke()
                ?: File(PlatformPaths.appDataDir, "torrserver/cache").toPath()
            Files.createDirectories(cacheRoot)
            val reaped = runCatching {
                reapStaleTorrServerSessionsIfSafe(
                    platformIsWindows = com.sun.jna.Platform.isWindows(),
                    root = cacheRoot,
                    ownerStatus = ::lookupTorrServerOwnerProcess,
                    removeDirectory = ::removeSessionDirectory,
                )
            }.onFailure {
                AppLogger.w("Could not inspect stale TorrServer session directories")
            }.getOrNull()
            if ((reaped?.removed ?: 0) > 0) {
                AppLogger.i("Removed stale TorrServer session data")
            }
            if ((reaped?.failed ?: 0) > 0) {
                AppLogger.w("Could not remove stale TorrServer session data")
            }
            val directory = Files.createTempDirectory(cacheRoot, "orbit-session-")
            createdDirectory = directory
            writeTorrServerSessionOwnerMarker(directory, currentTorrServerSessionOwnerIdentity())
            val secret = HexFormat.of().formatHex(ByteArray(32).also { SecureRandom().nextBytes(it) })
            Files.writeString(directory.resolve("accs.db"), """{"orbit":"$secret"}""")
            writeTorrServerNetworkPolicy(directory)
            val authorization = "Basic " + Base64.getEncoder().encodeToString("orbit:$secret".toByteArray(Charsets.US_ASCII))
            val endpoint = TorrServerEndpoint("http://127.0.0.1:$selectedPort", authorization)
            val logFile = logFileOverride?.invoke() ?: File(PlatformPaths.logsDir, "torrserver.log")
            val command = listOf(
                binaryFile.absolutePath, "-p", selectedPort.toString(), "--ip", "127.0.0.1",
                "-d", directory.toString(), "--ssl=false", "--httpauth",
            )
            AppLogger.i("Starting authenticated TorrServer")
            val proc = runtime.launch(command, binaryFile.parentFile, logFile)
            val session = Session(proc, endpoint, directory)
            started = session
            synchronized(lifecycleLock) {
                active = session
                check(!stopRequested) { "TorrServer startup was stopped before registration" }
            }
            val startTime = System.nanoTime()
            while (System.nanoTime() - startTime < TimeUnit.MILLISECONDS.toNanos(STARTUP_TIMEOUT_MS)) {
                check(!stopRequested) { "TorrServer startup was stopped" }
                check(proc.isAlive) { "TorrServer process exited prematurely" }
                if (runtime.isHealthy(endpoint)) {
                    ready = synchronized(lifecycleLock) {
                        (active === session && !stopRequested && proc.isAlive).also { session.ready = it }
                    }
                    check(ready) { "TorrServer stopped before startup completed" }
                    AppLogger.i("Authenticated TorrServer started successfully")
                    return@withContext
                }
                delay(HEALTH_CHECK_INTERVAL_MS)
            }
            throw IllegalStateException("TorrServer authenticated health check timed out")
        } finally {
            try {
                if (!ready) {
                    val session = started
                    if (session != null) {
                        synchronized(lifecycleLock) {
                            session.ready = false
                            session.retired.set(true)
                        }
                        retire(session)
                    } else {
                        createdDirectory?.let(::retainAndRemoveSessionDirectory)
                    }
                }
            } finally {
                synchronized(lifecycleLock) {
                    isStarting.set(false)
                    if (startupCompletion === attemptCompletion) startupCompletion = null
                }
                attemptCompletion.countDown()
            }
        }
    }

    fun isRunning(): Boolean {
        val session = active ?: return false
        return session.ready && session.process.isAlive && !session.retired.get() && runtime.isHealthy(session.endpoint)
    }

    fun stop() {
        synchronized(stopLock) {
            val (download, startupAttempt) = synchronized(lifecycleLock) {
                stopInProgress = true
                val startupAttempt = startupCompletion.also {
                    if (isStarting.get()) stopRequested = true
                }
                val download = startupDownloadJob.also { startupDownloadJob = null }
                active?.also {
                    it.ready = false
                    it.retired.set(true)
                }
                download to startupAttempt
            }
            try {
                download?.let(::cancelStartupDownload)
                startupAttempt?.let {
                    val startupCompleted = try {
                        it.await(stopStartupTimeoutMs, TimeUnit.MILLISECONDS)
                    } catch (error: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IllegalStateException("Interrupted while waiting for TorrServer startup to stop", error)
                    }
                    check(startupCompleted) {
                        "TorrServer startup did not stop within ${stopStartupTimeoutMs}ms"
                    }
                }

                val remaining = synchronized(lifecycleLock) {
                    active?.also {
                        it.ready = false
                        it.retired.set(true)
                    }
                }
                val sessionCleanupComplete = remaining?.let(::retire) ?: true
                val directoryCleanupComplete = retryPendingSessionDirectoryRemoval()
                val startupStillActive = synchronized(lifecycleLock) { isStarting.get() || active != null }
                check(sessionCleanupComplete && directoryCleanupComplete && !startupStillActive) {
                    "TorrServer stop could not complete session cleanup"
                }
                AppLogger.d("TorrServer stopped")
            } finally {
                synchronized(lifecycleLock) { stopInProgress = false }
            }
        }
    }

    private fun isPortAcceptingConnections(selectedPort: Int): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", selectedPort), PORT_PROBE_TIMEOUT_MS)
        }
    }.isSuccess

    private fun retire(session: Session): Boolean = synchronized(session) {
        session.ready = false
        session.retired.set(true)
        val owned = session.process
        try {
            if (owned.isAlive) {
                owned.destroy()
                if (!owned.waitFor(2_000L, TimeUnit.MILLISECONDS) && owned.isAlive) {
                    owned.destroyForcibly()
                    owned.waitFor(2_000L, TimeUnit.MILLISECONDS)
                }
            }
        } catch (_: Exception) {
            if (owned.isAlive) runCatching { owned.destroyForcibly() }
        }
        if (owned.isAlive) {
            AppLogger.w("TorrServer process is still alive; session cleanup remains pending")
            false
        } else if (!removeSessionDirectory(session.directory)) {
            AppLogger.w("TorrServer session directory cleanup remains pending")
            false
        } else {
            synchronized(lifecycleLock) {
                if (active === session) active = null
            }
            true
        }
    }

    private fun removeSessionDirectory(directory: Path): Boolean {
        if (Files.notExists(directory)) return true
        try {
            sessionDirectoryRemovalHook?.invoke(directory)
        } catch (error: Exception) {
            AppLogger.w("Could not remove retired TorrServer session directory (${error::class.simpleName})")
            return false
        }

        var lastError: Exception? = null
        repeat(10) { attempt ->
            try {
                if (!Files.notExists(directory)) {
                    Files.walk(directory).use { paths ->
                        paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                    }
                }
                return true
            } catch (error: Exception) {
                lastError = error
                if (attempt < 9) {
                    try {
                        Thread.sleep(100)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        AppLogger.w(
                            "Could not remove retired TorrServer session directory (${interrupted::class.simpleName})",
                        )
                        return false
                    }
                }
            }
        }
        val error = checkNotNull(lastError)
        AppLogger.w("Could not remove retired TorrServer session directory (${error::class.simpleName})")
        return false
    }

    private fun retainAndRemoveSessionDirectory(directory: Path) {
        synchronized(sessionDirectoryCleanupLock) {
            pendingSessionDirectory = directory
            if (removeSessionDirectory(directory) && pendingSessionDirectory == directory) {
                pendingSessionDirectory = null
            }
        }
    }

    private fun retryPendingSessionDirectoryRemoval(): Boolean = synchronized(sessionDirectoryCleanupLock) {
        val directory = pendingSessionDirectory ?: return@synchronized true
        if (!removeSessionDirectory(directory)) return@synchronized false
        if (pendingSessionDirectory == directory) pendingSessionDirectory = null
        true
    }

    fun getBinaryFile(): File {
        val binDir = File(PlatformPaths.appDataDir, "torrserver/bin")
        val exeName = if (PlatformPaths.currentOS == PlatformPaths.OS.WINDOWS) "TorrServer.exe" else "TorrServer"
        return File(binDir, exeName)
    }

    fun isInstalled(): Boolean {
        val file = getBinaryFile()
        return file.exists() && file.length() > 1_000_000L
    }

    fun getFileSizeMB(): Float {
        val file = getBinaryFile()
        return if (file.exists()) file.length().toFloat() / (1024f * 1024f) else 0f
    }

    fun deleteBinary(): Boolean {
        stop()
        val file = getBinaryFile()
        return if (file.exists()) file.delete() else false
    }

    fun downloadWithManager(
        version: String = com.lagradost.cloudstream3.desktop.updates.UnifiedUpdateManager.DEFAULT_TORRSERVER_VERSION,
        onComplete: ((File) -> Unit)? = null,
    ): kotlinx.coroutines.Job {
        require(version.matches(Regex("MatriX\\.[0-9]+(?:\\.[0-9]+)*"))) { "Invalid TorrServer release version" }
        val target = getBinaryFile()
        val downloadUrl = getReleaseDownloadUrl(version)
        return com.lagradost.cloudstream3.desktop.download.AppDownloadManager.startDownload(
            id = "torrserver",
            title = "TorrServer P2P Engine",
            url = downloadUrl,
            targetFile = target,
            onComplete = { file ->
                com.lagradost.cloudstream3.desktop.updates.UnifiedUpdateManager.setTorrServerInstalledVersion(version)
                onComplete?.invoke(file)
            },
        )
    }

    private suspend fun resolveOrDownloadBinary(): File = withContext(Dispatchers.IO) {
        if (PlatformPaths.currentOS == PlatformPaths.OS.WINDOWS) {
            val resourcesRoot = System.getProperty("compose.application.resources.dir")
                ?.takeIf(String::isNotBlank)
                ?.let(::File)
            val packaged = resolvePackagedTorrServerExecutable(resourcesRoot)
            if (packaged != null) {
                AppLogger.i("Using checksum-verified packaged TorrServer ${packaged.version}")
                return@withContext packaged.file
            }
        }

        val targetFile = binaryFileOverride?.invoke() ?: getBinaryFile()
        val currentVersion = installedVersionReader?.invoke()
            ?: com.lagradost.cloudstream3.desktop.updates.UnifiedUpdateManager.getTorrServerInstalledVersion()
        val requestedVersion = requestedVersionReader?.invoke()
            ?: com.lagradost.cloudstream3.desktop.updates.UnifiedUpdateManager.DEFAULT_TORRSERVER_VERSION
        val resolved = resolveVerifiedTorrServerExecutable(
            targetFile = targetFile,
            installedVersion = currentVersion,
            downloadVersion = requestedVersion,
            verifyReleaseAsset = { file, version ->
                AppDownloadManager.verifyExistingReleaseAsset(getReleaseDownloadUrl(version), file)
            },
            downloadReleaseAsset = { version ->
                // The downloader stages and verifies new bytes before its atomic replacement.
                // If it fails, the old file remains and is checked again against the target version.
                AppLogger.i("Verifying cached TorrServer release before use")
                downloadStartupBinary(version, targetFile)
            },
        )
        synchronized(lifecycleLock) {
            check(!stopRequested) { "TorrServer startup was stopped" }
            if (currentVersion != resolved.version) {
                installedVersionWriter?.invoke(resolved.version)
                    ?: com.lagradost.cloudstream3.desktop.updates.UnifiedUpdateManager.setTorrServerInstalledVersion(resolved.version)
            }
        }
        resolved.file
    }

    private suspend fun downloadStartupBinary(version: String, targetFile: File) {
        val job = startupDownloadStarter?.invoke(version, targetFile) ?: AppDownloadManager.startDownload(
            id = startupDownloadTaskId,
            title = "TorrServer P2P Engine",
            url = getReleaseDownloadUrl(version),
            targetFile = targetFile,
            startImmediately = false,
        )
        val registered = synchronized(lifecycleLock) {
            if (stopRequested) {
                false
            } else {
                startupDownloadJob = job
                true
            }
        }
        if (!registered) {
            cancelStartupDownload(job)
            throw CancellationException("TorrServer startup was stopped during binary download")
        }

        try {
            // The task is now visible to stop(); a cancellation before this call leaves
            // the reserved job canceled and it cannot enter its download body.
            job.start()
            job.join()
            currentCoroutineContext().ensureActive()
            synchronized(lifecycleLock) {
                check(!stopRequested) { "TorrServer startup was stopped during binary download" }
            }
        } finally {
            synchronized(lifecycleLock) {
                if (startupDownloadJob === job) startupDownloadJob = null
            }
            // This exact-job cancellation is harmless after completion and also retires the
            // manager task if the parent startup coroutine was cancelled while joining it.
            cancelStartupDownload(job)
        }
    }

    private fun cancelStartupDownload(job: Job) {
        startupDownloadCanceller?.invoke(job) ?: AppDownloadManager.cancelDownload(job)
    }

    private fun getReleaseDownloadUrl(version: String): String {
        require(version.matches(TORRSERVER_RELEASE_VERSION)) { "Invalid TorrServer release version" }
        val os = PlatformPaths.currentOS
        val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
        val archName = when {
            arch.contains("aarch64") || arch.contains("arm64") -> "arm64"
            arch.contains("64") -> "amd64"
            else -> "386"
        }

        return when (os) {
            PlatformPaths.OS.WINDOWS -> "https://github.com/YouROK/TorrServer/releases/download/$version/TorrServer-windows-$archName.exe"
            PlatformPaths.OS.MACOS -> "https://github.com/YouROK/TorrServer/releases/download/$version/TorrServer-darwin-$archName"
            PlatformPaths.OS.LINUX -> "https://github.com/YouROK/TorrServer/releases/download/$version/TorrServer-linux-$archName"
            else -> "https://github.com/YouROK/TorrServer/releases/download/$version/TorrServer-windows-amd64.exe"
        }
    }

    companion object {
        private const val PORT_PROBE_TIMEOUT_MS = 300
        private const val STARTUP_TIMEOUT_MS = 15_000L
        private const val HEALTH_CHECK_INTERVAL_MS = 250L
        private const val STOP_STARTUP_TIMEOUT_MS = 30_000L
    }
}
