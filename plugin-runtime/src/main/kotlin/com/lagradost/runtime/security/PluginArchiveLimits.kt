package com.lagradost.runtime.security

import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

object PluginArchiveLimits {
    fun verify(file: File) {
        require(file.length() <= 64L * 1024 * 1024) { "Plugin archive exceeds compressed size limit" }
        ZipFile(file).use { zip ->
            var total = 0L
            var count = 0
            val names = HashSet<String>()
            val windowsNames = HashSet<String>()
            val buffer = ByteArray(8192)
            zip.entries().asSequence().forEach { entry ->
                require(++count <= 20_000 && names.add(entry.name)) { "Too many or duplicate archive entries" }
                // Reject alternate Windows path spellings and names that become
                // aliases when archive entries are staged on a case-insensitive filesystem.
                val path = entry.name.removeSuffix("/")
                require(
                    path.isNotEmpty() && path.length <= 2048 &&
                        !path.startsWith("/") && '\\' !in path &&
                        path.none {
                            it.isISOControl() || it == ':' || it == '*' || it == '?' ||
                                it == '"' || it == '<' || it == '>' || it == '|'
                        } &&
                        path.split('/').all { part ->
                            part.isNotEmpty() && part != "." && part != ".." &&
                                part.length <= 255 && !part.endsWith('.') && !part.endsWith(' ')
                        },
                ) { "Invalid archive path" }
                require(windowsNames.add(path.lowercase(Locale.ROOT))) { "Ambiguous archive path" }
                require(
                    entry.size <= 64L * 1024 * 1024 &&
                        (entry.size < 0L || entry.size <= 256L * 1024 * 1024 - total),
                ) { "Expanded plugin archive exceeds limit" }
                var entryBytes = 0L
                zip.getInputStream(entry).use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        require(read > 0) { "Plugin archive read made no progress" }
                        entryBytes += read
                        total += read
                        require(entryBytes <= 64L * 1024 * 1024 && total <= 256L * 1024 * 1024) { "Expanded plugin archive exceeds limit" }
                    }
                }
                require(entry.size < 0 || entryBytes == entry.size) { "Plugin archive entry size mismatch" }
            }
        }
    }
}
