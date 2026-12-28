package com.lagradost.cloudstream3.desktop.torrent

import com.lagradost.cloudstream3.desktop.pluginworker.ScopedPluginHttpBroker
import com.lagradost.common.net.readBoundedBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val MAX_PROVIDER_TORRENT_BYTES = 4 * 1024 * 1024
internal const val MAX_PROVIDER_HEADER_COUNT = 64
internal const val MAX_PROVIDER_HEADER_BYTES = 16 * 1024

/** Keep provider metadata fetches bounded, and validate tracker URL syntax for the native backend. */
internal object TorrentDestinationPolicy {
    fun isSafeAddress(address: InetAddress): Boolean =
        ScopedPluginHttpBroker.isPublic(address) && !address.isAnyLocalAddress &&
            !address.isLoopbackAddress && !address.isLinkLocalAddress &&
            !address.isSiteLocalAddress && !address.isMulticastAddress

    fun isSafeHost(host: String, resolver: Dns, addressAllowed: (InetAddress) -> Boolean = ::isSafeAddress): Boolean = try {
        val addresses = resolver.lookup(host.removePrefix("[").removeSuffix("]"))
        addresses.isNotEmpty() && addresses.all(addressAllowed)
    } catch (_: Exception) {
        false
    }

    /** Preserve the tracker hostname so the native dial guard can validate each actual connection. */
    fun normalizeTrackerUrl(
        rawUrl: String,
        schemes: Set<String>,
    ): String? {
        return try {
            val uri = URI(rawUrl)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            val authority = uri.rawAuthority ?: return null
            val authorityHostPort = authority.substringAfterLast('@')
            val emptyPort = if (authorityHostPort.startsWith("[")) {
                val closingBracket = authorityHostPort.indexOf(']')
                closingBracket < 0 || authorityHostPort.substring(closingBracket + 1) == ":"
            } else {
                authorityHostPort.endsWith(':')
            }
            if (!uri.isAbsolute || scheme !in schemes.map { it.lowercase(Locale.ROOT) } || uri.host == null ||
                uri.userInfo != null || uri.fragment != null || emptyPort ||
                (uri.port != -1 && uri.port !in 1..65535)
            ) {
                return null
            }
            rawUrl
        } catch (_: Exception) {
            null
        }
    }

    fun publicIpv4Literal(host: String, addressAllowed: (InetAddress) -> Boolean = ::isSafeAddress): String? =
        parseIpv4Literal(host)?.takeIf(addressAllowed)?.hostAddress

    private fun parseIpv4Literal(host: String): Inet4Address? {
        val value = host.removePrefix("[").removeSuffix("]")
        if (!value.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))) return null
        return try {
            (InetAddress.getByName(value) as? Inet4Address)?.takeIf { it.hostAddress == value }
        } catch (_: Exception) {
            null
        }
    }
}

internal sealed interface ProviderTorrentSource {
    data class Metainfo(val bytes: ByteArray) : ProviderTorrentSource
    data class Magnet(val url: String) : ProviderTorrentSource
}

/** Fetch provider metainfo once, with bounded network work and no ambient credentials. */
internal class ProviderTorrentMetainfo(
    private val resolver: Dns = Dns.SYSTEM,
    private val addressAllowed: (InetAddress) -> Boolean = TorrentDestinationPolicy::isSafeAddress,
) {
    private data class Hop(val location: String?, val bytes: ByteArray?)

    suspend fun fetch(rawUrl: String, providerHeaders: Map<String, String>): ProviderTorrentSource = withTimeout(35_000) {
        var url = checkedUrl(rawUrl)
        var headers = checkedHeaders(providerHeaders)
        val visited = mutableSetOf<HttpUrl>()
        repeat(6) {
            require(visited.add(url)) { "Torrent metadata redirect loop" }
            require(url.isHttps || (url.query == null && headers.keys.all { it.lowercase() in cleartextHeaders })) {
                "Torrent metadata credentials require HTTPS"
            }
            val host = url.host
            val addresses = runInterruptible(Dispatchers.IO) { resolver.lookup(host) }
            require(addresses.isNotEmpty() && addresses.all(addressAllowed)) { "Torrent metadata destination denied" }
            val client = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .dns { name -> if (name.equals(host, ignoreCase = true)) addresses else throw UnknownHostException() }
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder().url(url)
            headers.forEach { (key, value) -> request.header(key, value) }
            val hop = try {
                execute(client.newCall(request.build()))
            } finally {
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
            val bytes = hop.bytes
            if (bytes != null) {
                val safeBytes = runInterruptible(Dispatchers.IO) {
                    BencodeValidator.sanitizeTorrent(bytes) { raw, schemes ->
                        TorrentDestinationPolicy.normalizeTrackerUrl(raw, schemes)
                    }
                }
                return@withTimeout ProviderTorrentSource.Metainfo(safeBytes)
            }
            val location = checkNotNull(hop.location) { "Missing torrent metadata redirect" }
            if (location.startsWith("magnet:?", ignoreCase = true)) {
                val magnet = extractTorrentMagnet(location)
                require(magnet != null && magnet.startsWith("magnet:?xt=")) { "Invalid torrent magnet redirect" }
                return@withTimeout ProviderTorrentSource.Magnet(TorrentMagnetUri.sanitize(magnet, resolver, addressAllowed))
            }
            val next = checkedUrl(url.resolve(location)?.toString().orEmpty())
            require(!url.isHttps || next.isHttps) { "Insecure torrent metadata redirect" }
            if (next.scheme != url.scheme || next.host != url.host || next.port != url.port) {
                headers = emptyMap()
            }
            url = next
        }
        throw IOException("Too many torrent metadata redirects")
    }

    private fun checkedHeaders(providerHeaders: Map<String, String>): Map<String, String> {
        require(providerHeaders.size <= MAX_PROVIDER_HEADER_COUNT) { "Torrent metadata headers exceed size limit" }
        val headers = providerHeaders.filterKeys { it.lowercase() !in forbiddenHeaders }
        var totalBytes = 0
        headers.forEach { (name, value) ->
            totalBytes += utf8ByteCount(name, MAX_PROVIDER_HEADER_BYTES - totalBytes)
            totalBytes += utf8ByteCount(value, MAX_PROVIDER_HEADER_BYTES - totalBytes)
        }
        return headers
    }

    private fun utf8ByteCount(value: String, remainingBytes: Int): Int {
        var byteCount = 0
        var index = 0
        while (index < value.length) {
            val character = value[index]
            val width = when {
                character.code <= 0x7f -> 1
                character.code <= 0x7ff -> 2
                Character.isHighSurrogate(character) && index + 1 < value.length && Character.isLowSurrogate(value[index + 1]) -> {
                    index++
                    4
                }
                Character.isSurrogate(character) -> 1
                else -> 3
            }
            byteCount += width
            require(byteCount <= remainingBytes) { "Torrent metadata headers exceed size limit" }
            index++
        }
        return byteCount
    }

    private fun checkedUrl(raw: String): HttpUrl {
        require(raw.length in 1..8192) { "Invalid torrent metadata URL" }
        val parsed = raw.toHttpUrlOrNull()
        require(parsed != null && parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.fragment == null) {
            "Invalid torrent metadata URL"
        }
        return parsed
    }

    private suspend fun execute(call: Call): Hop = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(IOException("Torrent metadata request failed"))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val hop = response.use {
                        if (it.code in setOf(301, 302, 303, 307, 308)) {
                            Hop(it.header("Location"), null)
                        } else {
                            if (!it.isSuccessful) throw IOException("Torrent metadata HTTP ${it.code}")
                            val body = it.body
                            if (body.contentLength() > MAX_PROVIDER_TORRENT_BYTES) throw IOException("Torrent metadata exceeds size limit")
                            Hop(null, body.byteStream().readBoundedBytes(MAX_PROVIDER_TORRENT_BYTES))
                        }
                    }
                    continuation.resume(hop)
                } catch (_: Exception) {
                    continuation.resumeWithException(IOException("Torrent metadata response invalid or unavailable"))
                }
            }
        })
    }

    private companion object {
        val forbiddenHeaders = setOf("host", "connection", "content-length", "transfer-encoding", "proxy-authorization", "proxy-connection", "upgrade", "expect", "range")
        val cleartextHeaders = setOf("user-agent", "accept", "accept-language", "accept-encoding")
    }
}

/** Bounded structural and BitTorrent v1 validation before provider bytes reach TorrServer. */
private object BencodeValidator {
    private const val MAX_DEPTH = 64
    private const val MAX_TOKENS = 100_000
    private const val MAX_FILES = 10_000

    private sealed interface Value {
        data class Integer(val value: Long) : Value
        data class Bytes(val value: ByteArray) : Value
        data class ListValue(val values: List<Value>) : Value
        data class Dictionary(val values: Map<String, Value>) : Value
    }

    fun sanitizeTorrent(bytes: ByteArray, pinEndpoint: (String, Set<String>) -> String?): ByteArray {
        require(bytes.size in 2..MAX_PROVIDER_TORRENT_BYTES) { "Invalid torrent metadata" }
        val reader = Reader(bytes)
        val root = reader.readRootDictionary()
        require(reader.atEnd()) { "Trailing data in torrent metadata" }
        val info = root.values["info"] as? Value.Dictionary
            ?: throw IllegalArgumentException("Torrent info must be a dictionary")
        require(info.values.isNotEmpty()) { "Torrent info must be a non-empty dictionary" }
        validateInfo(info)

        val safe = root.values.toMutableMap()
        val announce = safe["announce"]?.normalizeTrackerUrl(pinEndpoint, TRACKER_SCHEMES)
        if (announce == null) safe.remove("announce") else safe["announce"] = announce
        safe["announce-list"]?.let { value ->
            val tiers = (value as? Value.ListValue)?.values.orEmpty().mapNotNull { tier ->
                val urls = (tier as? Value.ListValue)?.values.orEmpty().mapNotNull { it.normalizeTrackerUrl(pinEndpoint, TRACKER_SCHEMES) }
                urls.takeIf { it.isNotEmpty() }?.let(Value::ListValue)
            }
            if (tiers.isEmpty()) safe.remove("announce-list") else safe["announce-list"] = Value.ListValue(tiers)
        }
        // The pinned MatriX dependency has no active BEP19 webseed fetch implementation.
        safe.remove("url-list")
        safe.remove("httpseeds")
        // BEP 5 bootstrap nodes are direct destinations outside the tracker and DHT
        // bootstrap list controlled by MatriX. Drop provider-supplied node hints.
        safe.remove("nodes")
        return encode(Value.Dictionary(safe))
    }

    private fun Value.normalizeTrackerUrl(
        normalizeTrackerUrl: (String, Set<String>) -> String?,
        schemes: Set<String>,
    ): Value.Bytes? = (this as? Value.Bytes)?.utf8OrNull()?.let { raw ->
        normalizeTrackerUrl(raw, schemes)?.toByteArray(Charsets.UTF_8)?.let(Value::Bytes)
    }

    private fun Value.Bytes.utf8OrNull(): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(value))
            .toString()
    } catch (_: Exception) {
        null
    }

    private fun encode(value: Value): ByteArray = ByteArrayOutputStream().apply { writeValue(value) }.toByteArray()

    private fun ByteArrayOutputStream.writeValue(value: Value) {
        when (value) {
            is Value.Integer -> write("i${value.value}e".toByteArray(Charsets.US_ASCII))
            is Value.Bytes -> {
                write("${value.value.size}:".toByteArray(Charsets.US_ASCII))
                write(value.value)
            }
            is Value.ListValue -> {
                write('l'.code)
                value.values.forEach { writeValue(it) }
                write('e'.code)
            }
            is Value.Dictionary -> {
                write('d'.code)
                value.values.entries.sortedWith { left, right ->
                    compareBytes(
                        left.key.toByteArray(Charsets.ISO_8859_1),
                        right.key.toByteArray(Charsets.ISO_8859_1),
                    )
                }.forEach { (key, child) ->
                    writeValue(Value.Bytes(key.toByteArray(Charsets.ISO_8859_1)))
                    writeValue(child)
                }
                write('e'.code)
            }
        }
    }

    private fun validateInfo(info: Value.Dictionary) {
        require(info.values["meta version"] == null) { "BitTorrent v2 and hybrid metadata are not supported" }

        val name = info.requiredBytes("name")
        validatePathComponent(name)
        info.values["name.utf-8"]?.let { value ->
            val utf8Name = (value as? Value.Bytes)?.value
                ?: throw IllegalArgumentException("Invalid UTF-8 torrent name")
            validatePathComponent(utf8Name)
        }
        val pieceLength = info.requiredInteger("piece length")
        require(pieceLength > 0) { "Invalid torrent piece length" }
        val pieces = info.requiredBytes("pieces")

        val singleLength = info.values["length"]
        val files = info.values["files"]
        val totalLength = when {
            singleLength != null && files != null ->
                throw IllegalArgumentException("Torrent cannot contain both length and files")
            singleLength != null -> {
                val length = (singleLength as? Value.Integer)?.value
                    ?: throw IllegalArgumentException("Invalid torrent file length")
                require(length >= 0) { "Invalid torrent file length" }
                length
            }
            files != null -> validateFiles(files)
            else -> throw IllegalArgumentException("Torrent file length is missing")
        }

        val expectedPieceCount = if (totalLength == 0L) 0L else 1L + (totalLength - 1L) / pieceLength
        require(expectedPieceCount <= Int.MAX_VALUE / 20L) { "Torrent has too many pieces" }
        require(pieces.size.toLong() == expectedPieceCount * 20L) { "Torrent piece count does not match its file length" }
    }

    private fun validateFiles(value: Value): Long {
        val files = (value as? Value.ListValue)?.values
            ?: throw IllegalArgumentException("Invalid torrent file list")
        require(files.isNotEmpty() && files.size <= MAX_FILES) { "Invalid torrent file list" }

        var totalLength = 0L
        val paths = PathNode()
        files.forEach { fileValue ->
            val file = fileValue as? Value.Dictionary
                ?: throw IllegalArgumentException("Invalid torrent file entry")
            val length = file.requiredInteger("length")
            require(length >= 0) { "Invalid torrent file length" }
            totalLength = try {
                Math.addExact(totalLength, length)
            } catch (_: ArithmeticException) {
                throw IllegalArgumentException("Torrent file lengths are too large")
            }

            val legacyPath = file.normalizedPathComponents("path")
            val effectivePath = file.values["path.utf-8"]?.let {
                file.normalizedPathComponents("path.utf-8")
            } ?: legacyPath
            addFilePath(paths, effectivePath)
        }

        return totalLength
    }

    private class PathNode {
        val children = mutableMapOf<String, PathNode>()
        var isFile = false
    }

    private fun addFilePath(root: PathNode, components: List<String>) {
        var node = root
        components.forEachIndexed { index, component ->
            require(!node.isFile) { "Conflicting torrent file paths" }
            node = node.children.getOrPut(component) { PathNode() }
            if (index < components.lastIndex) {
                require(!node.isFile) { "Conflicting torrent file paths" }
            }
        }
        require(!node.isFile) { "Duplicate torrent file path" }
        require(node.children.isEmpty()) { "Conflicting torrent file paths" }
        node.isFile = true
    }

    private fun validatePathComponent(bytes: ByteArray): String {
        require(bytes.isNotEmpty()) { "Empty torrent path component" }
        val component = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid torrent path encoding")
        }
        require(component != "." && component != "..") { "Unsafe torrent path component" }
        require(component.none { it == '/' || it == '\\' || it == ':' || it == '<' || it == '>' || it == '"' || it == '|' || it == '?' || it == '*' || Character.isISOControl(it) }) {
            "Unsafe torrent path component"
        }
        require(!component.endsWith('.') && !component.endsWith(' ')) { "Unsafe torrent path component" }
        val deviceName = component.substringBefore('.').uppercase(Locale.ROOT)
        require(deviceName !in reservedWindowsNames && !deviceName.matches(Regex("(?:COM|LPT)[1-9]"))) {
            "Unsafe torrent path component"
        }
        return component
    }

    private fun Value.Dictionary.normalizedPathComponents(key: String): List<String> {
        val components = (values[key] as? Value.ListValue)?.values
            ?: throw IllegalArgumentException("Invalid torrent file $key")
        require(components.isNotEmpty()) { "Invalid torrent file $key" }
        return components.map { component ->
            val bytes = (component as? Value.Bytes)?.value
                ?: throw IllegalArgumentException("Invalid torrent file $key")
            validatePathComponent(bytes).lowercase(Locale.ROOT)
        }
    }

    private fun Value.Dictionary.requiredBytes(key: String): ByteArray =
        (values[key] as? Value.Bytes)?.value ?: throw IllegalArgumentException("Torrent $key is missing or invalid")

    private fun Value.Dictionary.requiredInteger(key: String): Long =
        (values[key] as? Value.Integer)?.value ?: throw IllegalArgumentException("Torrent $key is missing or invalid")

    private val reservedWindowsNames = setOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$")

    private class Reader(private val bytes: ByteArray) {
        private var offset = 0
        private var tokens = 0

        fun atEnd(): Boolean = offset == bytes.size

        fun readRootDictionary(): Value.Dictionary {
            require(readByte() == 'd'.code) { "Torrent metadata root must be a dictionary" }
            val result = readDictionaryEntries(0)
            require(result.values.isNotEmpty() && result.values.containsKey("info")) { "Invalid torrent metadata" }
            return result
        }

        private fun readValue(depth: Int): Value {
            require(depth <= MAX_DEPTH) { "Torrent metadata nesting is too deep" }
            countToken()
            return when (peekByte()) {
                'd'.code -> {
                    readByte()
                    readDictionaryEntries(depth)
                }
                'l'.code -> {
                    readByte()
                    val values = mutableListOf<Value>()
                    while (peekByte() != 'e'.code) {
                        values += readValue(depth + 1)
                    }
                    readByte()
                    Value.ListValue(values)
                }
                'i'.code -> Value.Integer(readInteger())
                in '0'.code..'9'.code -> Value.Bytes(readByteString())
                else -> throw IllegalArgumentException("Invalid bencode token")
            }
        }

        private fun readDictionaryEntries(depth: Int): Value.Dictionary {
            require(depth <= MAX_DEPTH) { "Torrent metadata nesting is too deep" }
            var previousKey: ByteArray? = null
            val values = linkedMapOf<String, Value>()
            while (peekByte() != 'e'.code) {
                countToken()
                val key = readByteString()
                val keyText = key.toString(Charsets.ISO_8859_1)
                require(!values.containsKey(keyText)) { "Duplicate torrent metadata key" }
                previousKey?.let { require(compareBytes(it, key) < 0) { "Unordered torrent metadata keys" } }
                previousKey = key
                values[keyText] = readValue(depth + 1)
            }
            readByte()
            return Value.Dictionary(values)
        }

        private fun readInteger(): Long {
            require(readByte() == 'i'.code) { "Invalid bencode integer" }
            val start = offset
            while (peekByte() != 'e'.code) {
                val value = readByte()
                require(value == '-'.code || value in '0'.code..'9'.code) { "Invalid bencode integer" }
            }
            val length = offset - start
            require(length in 1..20) { "Invalid bencode integer" }
            val text = String(bytes, start, length, Charsets.US_ASCII)
            require(
                text != "-0" && (text == "0" || !text.startsWith('0')) &&
                    (!text.startsWith("-0") || text == "-0"),
            ) { "Non-canonical bencode integer" }
            val value = text.toLongOrNull() ?: throw IllegalArgumentException("Bencode integer is out of range")
            readByte()
            return value
        }

        private fun readByteString(): ByteArray {
            val start = offset
            while (peekByte() != ':'.code) {
                val value = readByte()
                require(value in '0'.code..'9'.code) { "Invalid bencode byte-string length" }
            }
            val digits = offset - start
            require(digits in 1..10) { "Invalid bencode byte-string length" }
            val lengthText = String(bytes, start, digits, Charsets.US_ASCII)
            require(lengthText == "0" || !lengthText.startsWith('0')) { "Non-canonical bencode byte-string length" }
            val length = lengthText.toIntOrNull() ?: throw IllegalArgumentException("Bencode byte-string is too large")
            readByte() // ':'
            require(length <= bytes.size - offset) { "Truncated bencode byte-string" }
            val value = bytes.copyOfRange(offset, offset + length)
            offset += length
            return value
        }

        private fun countToken() {
            tokens++
            require(tokens <= MAX_TOKENS) { "Torrent metadata has too many values" }
        }

        private fun peekByte(): Int {
            require(offset < bytes.size) { "Truncated torrent metadata" }
            return bytes[offset].toInt() and 0xff
        }

        private fun readByte(): Int = peekByte().also { offset++ }
    }

    private fun compareBytes(left: ByteArray, right: ByteArray): Int {
        val common = minOf(left.size, right.size)
        for (index in 0 until common) {
            val result = (left[index].toInt() and 0xff).compareTo(right[index].toInt() and 0xff)
            if (result != 0) return result
        }
        return left.size.compareTo(right.size)
    }

    private val TRACKER_SCHEMES = setOf("udp", "udp4", "udp6", "http", "https")
}
