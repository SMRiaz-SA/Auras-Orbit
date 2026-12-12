package com.lagradost.cloudstream3.desktop.repo

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * Durable rollback metadata for the existing file transaction. Recovery is
 * automatic only for new owned transactions under the common mutation lock.
 * Never infer recovery of overlapping/legacy journals from directory timestamps.
 */
internal object PluginRecoveryJournal {
    private const val MANIFEST = "transaction.properties"
    private const val FORMAT = "2"
    private const val OWNED_FORMAT = "3"
    private const val ABSENT = "absent"
    private const val MAX_TARGETS = 4096
    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024L

    internal data class Entry(val target: File, val backup: File?, val hash: String?)

    fun prepare(directory: File, snapshots: List<Pair<File, File?>>, promotedHashes: Map<File, String?>? = null) {
        val expected = promotedHashes?.mapKeys { it.key.canonicalFile }
        require(expected == null || expected.keys == snapshots.map { it.first.canonicalFile }.toSet())
        require(expected == null || expected.values.all { it == null || it.matches(Regex("sha256-[0-9a-f]{64}")) })
        require(snapshots.size in 1..MAX_TARGETS) { "Invalid rollback target count" }
        val props = Properties()
        props.setProperty("format", if (expected == null) FORMAT else OWNED_FORMAT)
        props.setProperty("state", "prepared")
        props.setProperty("count", snapshots.size.toString())
        snapshots.forEachIndexed { index, (target, backup) ->
            props.setProperty("target.$index", target.canonicalPath)
            props.setProperty("existed.$index", (backup != null).toString())
            if (expected != null) props.setProperty("promoted.$index", expected.getValue(target.canonicalFile) ?: ABSENT)
            if (backup != null) {
                java.nio.channels.FileChannel.open(backup.toPath(), java.nio.file.StandardOpenOption.WRITE).use {
                    it.force(true)
                }
                props.setProperty("sha256.$index", PluginFileUtils.sha256(backup))
            }
        }
        publish(directory, props)
    }

    fun finish(directory: File, state: String) {
        require(state == "committed" || state == "restored")
        val props = read(directory)
        require(props.getProperty("format") in setOf(FORMAT, OWNED_FORMAT) && props.getProperty("state") == "prepared")
        props.setProperty("state", state)
        publish(directory, props)
    }

    private fun read(directory: File): Properties {
        val file = directory.resolve(MANIFEST)
        require(
            Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                file.length() in 1..MAX_MANIFEST_BYTES,
        ) { "Invalid rollback manifest" }
        return Properties().apply { file.inputStream().use(::load) }
    }

    private fun publish(directory: File, props: Properties) {
        val temp = Files.createTempFile(directory.toPath(), ".transaction-", ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { output ->
                props.store(output, "Orbit plugin update recovery")
                output.fd.sync()
            }
            // A journal transition must never degrade to a non-atomic replace.
            Files.move(
                temp,
                directory.resolve(MANIFEST).toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /**
     * Explicit offline recovery of a single journal, after all update workers
     * have stopped. Refuses legacy, overlapping or malformed journals. No
     * automatic execution during startup; no network or plugin execution.
     */
    fun recoverOffline(extensionsRoot: File, journal: File): Boolean = recover(extensionsRoot, journal, false)

    // Caller must hold the common mutation lock and must not have loaded any
    // plugin workers from this profile yet. Never apply old unowned journals.
    fun requireNoPendingRecovery(extensionsRoot: File) {
        val journals = extensionsRoot.listFiles { file -> file.name.startsWith(".plugin-rollback-") && file.isDirectory }
            ?: error("Cannot enumerate plugin recovery directories")
        check(journals.isEmpty()) { "Plugin recovery must be reconciled before changing installed files" }
    }

    fun recoverStartup(extensionsRoot: File, checkpoint: (String) -> Unit = {}): Boolean {
        val journals = extensionsRoot.listFiles { file ->
            file.name.startsWith(".plugin-rollback-") && file.isDirectory
        } ?: error("Cannot enumerate plugin recovery directories")
        if (journals.isEmpty()) return false
        require(journals.size == 1) { "Multiple rollback journals require ordered reconciliation" }
        val journal = journals.single()
        val restored = recover(extensionsRoot, journal, true, checkpoint)
        // Terminal journals no longer need their snapshots. Refuse to follow
        // junctions or symlinks when cleaning an owned journal directory.
        retireOwnedTerminal(extensionsRoot, journal, checkpoint)
        return restored
    }

    fun retireOwnedTerminal(extensionsRoot: File, journal: File, checkpoint: (String) -> Unit = {}) {
        val props = read(journal)
        if (props.getProperty("format") == OWNED_FORMAT && props.getProperty("state") in setOf("restored", "committed")) {
            require(journal.canonicalFile.parentFile == extensionsRoot.canonicalFile)
            val children = journal.listFiles() ?: error("Cannot enumerate recovery snapshots")
            val count = props.getProperty("count")?.toIntOrNull()
            require(count != null && count in 1..MAX_TARGETS)
            require(
                children.all { file ->
                    Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        file.canonicalFile.parentFile == journal.canonicalFile &&
                        (file.name == MANIFEST || file.name.toIntOrNull()?.let { it in 0 until count && it.toString() == file.name } == true)
                },
            ) { "Unexpected recovery directory contents" }
            // Atomically retire the terminal journal before removing its snapshots.
            // A crash during cleanup cannot make a prepared journal appear corrupt.
            val retired = extensionsRoot.resolve(".orbit-retired-" + java.util.UUID.randomUUID())
            checkpoint("terminal")
            Files.move(journal.toPath(), retired.toPath(), StandardCopyOption.ATOMIC_MOVE)
            checkpoint("retired")
            children.forEach { Files.deleteIfExists(retired.resolve(it.name).toPath()) }
            Files.deleteIfExists(retired.toPath())
        }
    }

    private fun recover(extensionsRoot: File, journal: File, requireOwned: Boolean, checkpoint: (String) -> Unit = {}): Boolean {
        val root = extensionsRoot.canonicalFile
        val directory = journal.canonicalFile
        require(
            directory.parentFile == root && directory.name.startsWith(".plugin-rollback-") &&
                Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS),
        ) { "Invalid journal location" }
        val journals = root.listFiles { file ->
            file.name.startsWith(".plugin-rollback-") && file.isDirectory
        }.orEmpty()
        // Nested rollback is supported at runtime, but crash recovery must not
        // guess ordering or clobber a later independent update.
        require(journals.size == 1 && journals.single().canonicalFile == directory) {
            "Multiple rollback journals require ordered reconciliation"
        }
        val props = read(directory)
        val format = props.getProperty("format")
        require(format in setOf(FORMAT, OWNED_FORMAT)) { "Legacy journal requires manual reconciliation" }
        require(!requireOwned || format == OWNED_FORMAT) { "Unowned rollback journal requires manual reconciliation" }
        val state = props.getProperty("state")
        if (state == "committed" || state == "restored") return false
        require(state == "prepared") { "Unknown transaction state" }
        val count = props.getProperty("count")?.toIntOrNull()
        require(count != null && count in 1..MAX_TARGETS) { "Invalid rollback target count" }
        val entries = (0 until count).map { index ->
            val raw = File(requireNotNull(props.getProperty("target.$index")))
            val target = raw.canonicalFile
            val targetPath = target.toPath()
            require(
                raw.isAbsolute && raw.absoluteFile.toPath().normalize() == targetPath &&
                    targetPath.startsWith(root.toPath()) && target != root &&
                    !targetPath.startsWith(directory.toPath()) &&
                    (
                        target.name.matches(Regex("(?i).+\\.(jar|cs3|dex)(\\.identity)?")) ||
                            (format == OWNED_FORMAT && target == root.resolve("repos.json"))
                        ),
            ) {
                "Recovery target outside permitted plugin artifacts"
            }
            require(!target.exists() || Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                "Recovery target is not a regular file"
            }
            when (props.getProperty("existed.$index")) {
                "true" -> {
                    val backup = directory.resolve(index.toString())
                    val hash = requireNotNull(props.getProperty("sha256.$index"))
                    require(
                        Files.isRegularFile(backup.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                            PluginFileUtils.sha256(backup) == hash,
                    ) { "Recovery snapshot invalid" }
                    Entry(target, backup, hash)
                }
                "false" -> Entry(target, null, null)
                else -> error("Invalid recovery existence flag")
            }
        }
        require(entries.map { it.target }.distinct().size == count) { "Duplicate recovery targets" }
        if (format == OWNED_FORMAT) {
            entries.forEachIndexed { index, entry ->
                val expected = requireNotNull(props.getProperty("promoted.$index"))
                require(expected == ABSENT || expected.matches(Regex("sha256-[0-9a-f]{64}"))) {
                    "Invalid promoted artifact identity"
                }
                val actual = if (entry.target.isFile) PluginFileUtils.sha256(entry.target) else ABSENT
                require(actual == ABSENT || actual == expected || actual == entry.hash) {
                    "Current artifact does not belong to interrupted transaction: " + entry.target.name
                }
            }
        }
        // Validate every entry first. If a restore fails, retain the prepared
        // journal and all snapshots, making recovery repeatable.
        entries.forEachIndexed { index, entry ->
            if (entry.backup == null) {
                Files.deleteIfExists(entry.target.toPath())
            } else {
                entry.target.parentFile.mkdirs()
                val temp = Files.createTempFile(entry.target.parentFile.toPath(), ".recovery-", ".tmp")
                try {
                    Files.copy(entry.backup.toPath(), temp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
                    require(PluginFileUtils.sha256(temp.toFile()) == entry.hash)
                    java.nio.channels.FileChannel.open(temp, java.nio.file.StandardOpenOption.WRITE).use { it.force(true) }
                    Files.move(temp, entry.target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(temp)
                }
            }
            checkpoint("restore-$index")
        }
        finish(directory, "restored")
        return true
    }
}
