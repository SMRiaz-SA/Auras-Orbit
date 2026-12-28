package com.lagradost.cloudstream3.desktop.repo

import com.fasterxml.jackson.core.type.TypeReference
import com.lagradost.cloudstream3.desktop.utils.KeyedMutex
import com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData
import com.lagradost.common.collections.BoundedLruCache
import com.lagradost.common.logging.AppLogger
import com.lagradost.common.net.readBoundedBytes
import com.lagradost.runtime.loader.ExtensionLoader
import com.lagradost.runtime.loader.PluginArchiveFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

internal fun selectPluginUpdateArchive(candidates: List<File>, loadedPath: File?): File? {
    val ordered = candidates.sortedWith(
        compareByDescending<File> { it.lastModified() }.thenBy(::canonicalPluginArchivePath),
    )
    val loadedCanonicalPath = loadedPath?.let(::canonicalPluginArchivePath)
    return ordered.firstOrNull { loadedCanonicalPath != null && canonicalPluginArchivePath(it) == loadedCanonicalPath }
        ?: ordered.firstOrNull()
}

private fun canonicalPluginArchivePath(file: File): String =
    runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

internal fun repositoryWithConflictingStorageFolder(
    repositories: List<RepositoryData>,
    incomingName: String,
    incomingUrl: String,
): RepositoryData? {
    val incomingKey = PluginFileUtils.repositoryDirectoryCollisionKey(incomingName)
    return repositories.firstOrNull {
        it.url != incomingUrl && (
            PluginFileUtils.repositoryDirectoryCollisionKey(it.name) == incomingKey ||
                PluginFileUtils.repositoryDirectoryCollisionKey(it.storageName) == incomingKey
            )
    }
}

internal fun uniqueRepositoryDisplayName(
    preferredName: String,
    repositoryUrl: String,
    repositories: List<RepositoryData>,
): String {
    val baseName = preferredName.trim().ifEmpty { repositoryUrl }
    fun isAvailable(candidate: String): Boolean {
        val key = PluginFileUtils.repositoryDirectoryCollisionKey(candidate)
        return repositories.none {
            it.url != repositoryUrl && (
                PluginFileUtils.repositoryDirectoryCollisionKey(it.name) == key ||
                    PluginFileUtils.repositoryDirectoryCollisionKey(it.storageName) == key
                )
        }
    }

    if (isAvailable(baseName)) return baseName
    var suffix = 2
    while (!isAvailable("$baseName ($suffix)")) suffix++
    return "$baseName ($suffix)"
}

internal fun uniqueRepositoryStorageName(
    preferredName: String,
    repositoryUrl: String,
    repositories: List<RepositoryData>,
): String {
    val baseName = preferredName.trim().ifEmpty { repositoryUrl }
    fun isAvailable(candidate: String): Boolean {
        val key = PluginFileUtils.repositoryDirectoryCollisionKey(candidate)
        return repositories.none {
            it.url != repositoryUrl && PluginFileUtils.repositoryDirectoryCollisionKey(it.storageName) == key
        }
    }

    if (isAvailable(baseName)) return baseName
    var suffix = 2
    while (!isAvailable("$baseName ($suffix)")) suffix++
    return "$baseName ($suffix)"
}

internal fun normalizeRepositoryRows(repositories: List<RepositoryData>): List<RepositoryData> {
    val normalized = mutableListOf<RepositoryData>()
    for (repository in repositories) {
        if (normalized.any { it.url == repository.url }) continue
        val icon = repository.iconUrl?.trim()?.takeIf { it.isNotEmpty() }
        val preferredName = repository.name.trim().ifEmpty { repository.url }
        val name = uniqueRepositoryDisplayName(preferredName, repository.url, normalized)
        normalized += repository.copy(iconUrl = icon, name = name).also {
            // Legacy metadata repair must not guess which existing plugin files belong to a row.
            it.storageName = repository.storageName
        }
    }
    return normalized
}

internal fun markUpdatedPluginArchivePreferred(file: File, newestDuplicateTimestamp: Long?) {
    val now = System.currentTimeMillis()
    val afterNewestDuplicate = newestDuplicateTimestamp?.let { timestamp ->
        if (timestamp > Long.MAX_VALUE - 5_000L) Long.MAX_VALUE else timestamp + 5_000L
    }
    val preferredTimestamp = afterNewestDuplicate?.let { maxOf(now, it) } ?: now
    if (!file.setLastModified(preferredTimestamp) ||
        (newestDuplicateTimestamp != null && file.lastModified() <= newestDuplicateTimestamp)
    ) {
        throw java.io.IOException("Could not prioritize updated plugin archive '${file.name}'.")
    }
}

object DesktopRepositoryManager {
    private val reposFile by lazy { File(getExtensionsDir(), "repos.json") }
    private val repoCacheFile by lazy { File(getExtensionsDir(), "repo_cache.json") }
    private val pluginsCacheFile by lazy { File(getExtensionsDir(), "plugins_cache.json") }

    private val repoCache = java.util.concurrent.ConcurrentHashMap<String, Repository>()
    private val pluginsCache = java.util.concurrent.ConcurrentHashMap<String, List<SitePlugin>>()

    private val _savedRepositories = MutableStateFlow<List<RepositoryData>>(emptyList())
    val savedRepositories: StateFlow<List<RepositoryData>> = _savedRepositories.asStateFlow()

    private val _remotePluginIcons = MutableStateFlow<Map<String, String>>(emptyMap())
    val remotePluginIcons: StateFlow<Map<String, String>> = _remotePluginIcons.asStateFlow()

    fun getPluginIcon(providerName: String?): String? {
        if (providerName.isNullOrBlank()) return null
        val icons = _remotePluginIcons.value
        icons[providerName]?.let { return it }
        val sanitizeRegex = Regex("[^a-zA-Z0-9]")
        val pName = providerName.lowercase().replace(sanitizeRegex, "").replace("provider", "").replace("plugin", "")
        return icons.entries.firstOrNull { (k, _) ->
            val kName = k.lowercase().replace(sanitizeRegex, "").replace("provider", "").replace("plugin", "")
            if (kName.length < 3) return@firstOrNull false
            pName.isNotEmpty() && (pName.contains(kName) || kName.contains(pName))
        }?.value
    }

    private val _syncGeneration = MutableStateFlow(0)
    val syncGeneration: StateFlow<Int> = _syncGeneration.asStateFlow()

    fun incrementSyncGeneration() {
        _syncGeneration.update { it + 1 }
    }

    private val fetchMutexes = KeyedMutex<String>()
    private val autoUpdateMutex = Mutex()
    private val syncMutex = Mutex()

    private val _failedIconUrls = BoundedLruCache<String, Boolean>(512)
    fun isIconFailed(url: String): Boolean = _failedIconUrls[url] == true
    fun markIconFailed(url: String) {
        _failedIconUrls[url] = true
    }

    data class SyncReport(
        val reposRefreshed: Int,
        val catalogPlugins: Int,
        val pluginsUpdated: Int,
        val iconsCached: Int,
        val newPluginsLoaded: Int,
    ) {
        val summary: String
            get() = "Sync done: $reposRefreshed repos, $catalogPlugins plugins listed, $pluginsUpdated updated, $iconsCached icons, $newPluginsLoaded newly loaded."
    }

    private data class LocalPluginUpdateCandidate(
        val file: File,
        val manifest: Map<String, Any>,
        val internalName: String,
    )

    suspend fun initialize() = withContext(Dispatchers.IO) {
        PluginMutationLock.own(getExtensionsDir()) { refreshSavedRepositoriesFromDisk() }
        loadCachesFromDisk()
    }

    private fun loadCachesFromDisk() {
        try {
            if (repoCacheFile.exists()) {
                val data: Map<String, Repository> = PluginNetworkClient.mapper.readValue(
                    repoCacheFile,
                    object : TypeReference<Map<String, Repository>>() {},
                )
                repoCache.putAll(data)
            }
            if (pluginsCacheFile.exists()) {
                val data: Map<String, List<SitePlugin>> = PluginNetworkClient.mapper.readValue(
                    pluginsCacheFile,
                    object : TypeReference<Map<String, List<SitePlugin>>>() {},
                )
                pluginsCache.putAll(data)
            }
        } catch (e: Exception) {
            AppLogger.e("Failed to load repository caches from disk", e)
        }
    }

    private fun saveCachesToDisk() {
        try {
            repoCacheFile.parentFile?.mkdirs()
            PluginFileUtils.writeAtomicBytes(repoCacheFile, PluginNetworkClient.mapper.writeValueAsBytes(HashMap(repoCache)))
            PluginFileUtils.writeAtomicBytes(pluginsCacheFile, PluginNetworkClient.mapper.writeValueAsBytes(HashMap(pluginsCache)))
        } catch (e: Exception) {
            AppLogger.e("Failed to save repository caches to disk", e)
        }
    }

    fun getSavedRepositories(): List<RepositoryData> = _savedRepositories.value

    fun getRepositoryManifest(url: String): Repository? = repoCache[url]

    fun getPluginsJsonUrl(repoUrl: String): String {
        val cached = repoCache[repoUrl]?.pluginLists?.firstOrNull()
        if (!cached.isNullOrBlank()) return cached
        if (repoUrl.endsWith("repo.json", ignoreCase = true)) {
            return repoUrl.replace("repo.json", "builds/plugins.json", ignoreCase = true)
        }
        return repoUrl
    }

    private fun refreshSavedRepositoriesFromDisk() {
        _savedRepositories.value = readRepositoriesFromDisk()
    }

    private fun readRepositoriesFromDisk(): List<RepositoryData> {
        if (!reposFile.exists()) return emptyList()
        return try {
            val root = PluginNetworkClient.mapper.readTree(reposFile.readText())
            require(root.isArray) { "Invalid repository metadata" }
            if (root.size() > 0 && root[0].isTextual) {
                val urls = PluginNetworkClient.mapper.readValue(root.toString(), object : TypeReference<List<String>>() {})
                val migrated = urls.map { url -> RepositoryData(name = url, url = url) }
                writeRepositoriesToDisk(migrated)
                migrated
            } else {
                val stored = PluginNetworkClient.mapper.readValue(
                    root.toString(),
                    object : TypeReference<List<RepositoryData>>() {},
                )
                val normalized = normalizeRepositoryRows(stored)
                val changed = stored.size != normalized.size || stored.zip(normalized).any { (before, after) ->
                    before.name != after.name || before.iconUrl != after.iconUrl || before.storageName != after.storageName
                }
                if (changed) writeRepositoriesToDisk(normalized)
                normalized
            }
        } catch (e: Exception) {
            throw java.io.IOException("Repository metadata is unreadable; existing file preserved", e)
        }
    }

    private fun writeRepositoriesToDisk(repos: List<RepositoryData>) {
        reposFile.parentFile?.mkdirs()
        PluginFileUtils.writeAtomicBytes(reposFile, PluginNetworkClient.mapper.writeValueAsBytes(repos))
        _savedRepositories.value = repos
    }

    private fun normalizeRepositoryData(data: RepositoryData): RepositoryData {
        val icon = data.iconUrl?.trim()?.takeIf { it.isNotEmpty() }
        val name = data.name.trim().ifEmpty { data.url }
        return data.copy(iconUrl = icon, name = name).also { it.storageName = data.storageName }
    }

    suspend fun saveRepository(repository: RepositoryData) = syncMutex.withLock {
        PluginMutationLock.own(getExtensionsDir()) {
            PluginRecoveryJournal.requireNoPendingRecovery(getExtensionsDir())
            val incoming = normalizeRepositoryData(repository)
            val current = readRepositoriesFromDisk().toMutableList()
            val index = current.indexOfFirst { it.url == incoming.url }
            val existing = current.getOrNull(index)
            val requestedName = if (existing != null && incoming.name == incoming.url) existing.name else incoming.name
            val displayName = uniqueRepositoryDisplayName(requestedName, incoming.url, current)
            if (index >= 0) {
                requireNotNull(existing)
                current[index] = existing.copy(
                    name = displayName,
                    iconUrl = incoming.iconUrl ?: existing.iconUrl,
                ).also { it.storageName = existing.storageName }
            } else {
                current.add(
                    incoming.copy(name = displayName).also {
                        it.storageName = uniqueRepositoryStorageName(incoming.storageName, incoming.url, current)
                    },
                )
            }
            writeRepositoriesToDisk(current.distinctBy { it.url })
        }
    }

    suspend fun removeRepository(url: String) = syncMutex.withLock {
        PluginMutationLock.own(getExtensionsDir()) {
            PluginRecoveryJournal.requireNoPendingRecovery(getExtensionsDir())
            val currentList = readRepositoriesFromDisk()
            val repoToRemove = currentList.find { it.url == url }

            val current = currentList.filter { it.url != url }
            val nameToUse = repoToRemove?.storageName
            val folder = nameToUse?.let { name ->
                val folderKey = PluginFileUtils.repositoryDirectoryCollisionKey(name)
                if (current.none { PluginFileUtils.repositoryDirectoryCollisionKey(it.storageName) == folderKey }) {
                    val root = getExtensionsDir().canonicalFile
                    val candidate = root.resolve(PluginFileUtils.safeDirectoryName(name))
                    require(candidate.canonicalFile == candidate && candidate.parentFile == root)
                    candidate
                } else {
                    null
                }
            }
            val artifacts = if (folder?.exists() == true) {
                require(java.nio.file.Files.isDirectory(folder.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                // Only known plugin artifacts are removed. Preserve unrelated files.
                folder.listFiles()?.filter { it.isFile && it.name.matches(Regex("(?i).+\\.(jar|cs3|dex)(\\.identity)?")) }
                    ?: error("Cannot enumerate repository artifacts")
            } else {
                emptyList()
            }
            val active = artifacts.filter {
                PluginArchiveFilter.isLoadablePluginArchive(it) &&
                    ExtensionLoader.getLoadedPluginPath(readPluginManifest(it)?.get("internalName") as? String ?: "")?.canonicalFile == it.canonicalFile
            }
            PluginFileUtils.removeOwnedArtifacts(
                root = getExtensionsDir(),
                files = artifacts,
                before = { active.forEach { ExtensionLoader.unloadPlugin(it.absolutePath) } },
                afterRestore = { active.filter(File::isFile).forEach { ExtensionLoader.loadAndInit(it) } },
                repositoryMetadata = PluginNetworkClient.mapper.writeValueAsBytes(current),
            )
            _savedRepositories.value = current
            if (folder?.isDirectory == true && folder.list()?.isEmpty() == true) folder.delete()

            val repo = repoCache.remove(url)
            if (repo != null) {
                for (listUrl in repo.pluginLists) {
                    pluginsCache.remove(listUrl)
                }
            }
            saveCachesToDisk()

            // Shared folders and unrelated files are intentionally retained.
        }
    }

    suspend fun addRepositoryFromInput(inputUrl: String): List<Repository>? = withContext(Dispatchers.IO) {
        val trimmed = inputUrl.trim()
        if (trimmed.isEmpty()) return@withContext null
        val resolvedUrl = PluginNetworkClient.parseRepoUrl(trimmed) ?: return@withContext null

        // Check if the URL resolves to a Mega Repo (JSON array)
        val request = okhttp3.Request.Builder().url(resolvedUrl).build()
        var body: String? = null
        try {
            PluginNetworkClient.redirectClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) body = response.body.byteStream().readBoundedBytes(8 * 1024 * 1024).toString(Charsets.UTF_8)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.i("Failed to fetch $resolvedUrl: ${e.message}")
        }

        if (body != null && body!!.trimStart().startsWith("[")) {
            try {
                val nodes = PluginNetworkClient.mapper.readTree(body!!)
                val urls = nodes.mapNotNull { it.get("url")?.asText() }
                val addedRepos = mutableListOf<Repository>()
                for (url in urls) {
                    addSingleRepository(url)?.let { addedRepos.add(it) }
                }
                if (addedRepos.isNotEmpty()) {
                    rebuildRemotePluginCatalog()
                    incrementSyncGeneration()
                }
                return@withContext addedRepos.takeIf { it.isNotEmpty() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                AppLogger.i("Failed to parse MegaRepo: ${e.message}")
            }
        }

        val repo = addSingleRepository(resolvedUrl)
        if (repo != null) {
            rebuildRemotePluginCatalog()
            incrementSyncGeneration()
        }
        return@withContext if (repo != null) listOf(repo) else null
    }

    private suspend fun addSingleRepository(url: String): Repository? {
        val resolvedUrl = PluginNetworkClient.parseRepoUrl(url) ?: return null
        val manifest = PluginNetworkClient.fetchRepository(resolvedUrl) ?: return null

        repoCache[resolvedUrl] = manifest
        saveRepository(RepositoryData(iconUrl = manifest.iconUrl, name = manifest.name, url = resolvedUrl))

        manifest.pluginLists.forEach { listUrl ->
            try {
                getCachedPlugins(listUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("Failed to pre-fetch plugins for $listUrl", e)
            }
        }
        saveCachesToDisk()
        incrementSyncGeneration()
        return manifest
    }

    suspend fun getCachedRepository(url: String): Repository? {
        if (repoCache.containsKey(url)) return repoCache[url]
        val repo = PluginNetworkClient.fetchRepository(url)
        if (repo != null) {
            repoCache[url] = repo
            saveCachesToDisk()
        }
        return repo
    }

    suspend fun getCachedPlugins(listUrl: String): List<SitePlugin> {
        pluginsCache[listUrl]?.let { return it }
        val plugins = fetchMutexes.withLock(listUrl) {
            pluginsCache[listUrl]?.let { return@withLock it }
            val fetched = PluginNetworkClient.fetchPlugins(listUrl) ?: return@withLock emptyList()
            pluginsCache[listUrl] = fetched
            saveCachesToDisk()
            fetched
        }

        val newIcons = _remotePluginIcons.value.toMutableMap()
        plugins.forEach { remotePlugin ->
            val remoteIcon = remotePlugin.iconUrl
            if (!remoteIcon.isNullOrEmpty()) {
                newIcons[remotePlugin.internalName] = remoteIcon
                newIcons[remotePlugin.name] = remoteIcon
            }
        }
        _remotePluginIcons.value = newIcons

        return plugins
    }

    private val manifestCache = BoundedLruCache<String, Pair<Long, Map<String, Any>>>(256)

    fun readPluginManifest(jarFile: File): Map<String, Any>? {
        val lastModified = jarFile.lastModified()
        val cached = manifestCache[jarFile.absolutePath]
        if (cached != null && cached.first == lastModified) {
            return cached.second
        }
        try {
            java.util.zip.ZipFile(jarFile).use { zip ->
                val manifestEntry = zip.getEntry("manifest.json") ?: return null
                zip.getInputStream(manifestEntry).use { input ->
                    val data: Map<String, Any> = PluginNetworkClient.mapper.readValue(input, object : TypeReference<Map<String, Any>>() {})
                    manifestCache[jarFile.absolutePath] = Pair(lastModified, data)
                    return data
                }
            }
        } catch (e: Exception) {
            return null
        }
    }

    fun getExtensionsDir(): File = PluginFileUtils.getExtensionsDir()

    suspend fun downloadPlugin(repoName: String, plugin: SitePlugin): File? =
        if (hasRepositoryFolderCollision(repoName)) {
            AppLogger.w("Blocked plugin install from '$repoName' because its folder is shared by another repository.")
            null
        } else {
            PluginMutationLock.own(getExtensionsDir()) {
                PluginRecoveryJournal.requireNoPendingRecovery(getExtensionsDir())
                PluginFileUtils.downloadPlugin(repoName, plugin)
            }
        }

    private fun hasRepositoryFolderCollision(repoName: String): Boolean {
        return PluginFileUtils.hasRepositoryFolderCollision(getSavedRepositories(), repoName)
    }

    suspend fun installCandidate(repoName: String, plugin: SitePlugin, currentJar: File?): File? {
        require(!hasRepositoryFolderCollision(repoName)) { "Repository folder collision" }
        val target = PluginFileUtils.pluginFile(repoName, plugin.internalName, ".jar")
        val alternateUrls = PluginFileUtils.alternatePluginUrls(plugin, getAllPlugins())
        return PluginCandidateTransaction.install(
            destination = target,
            expectedInternalName = plugin.internalName,
            current = { ExtensionLoader.getLoadedPluginPath(plugin.internalName) ?: currentJar },
            stagingRoot = com.lagradost.common.platform.PlatformPaths.appDataDir.resolve("plugin-candidates"),
            rollbackRoot = getExtensionsDir(),
            download = { candidate, stage ->
                PluginFileUtils.downloadPlugin(
                    plugin,
                    candidate,
                    (listOf(plugin.url) + alternateUrls).distinct(),
                    PluginNetworkClient.pluginDownloadClient,
                    backupRoot = stage,
                )
            },
            validate = com.lagradost.cloudstream3.desktop.pluginworker.PluginProviderWorkerRegistry::validateCandidate,
            unload = { ExtensionLoader.unloadPlugin(it.absolutePath) },
            activate = { ExtensionLoader.loadAndInit(it) },
            afterActivation = { markUpdatedPluginArchivePreferred(it, newestDuplicatePluginArchiveTimestamp(plugin.internalName, it)) },
        )
    }

    private suspend fun installPluginUpdateWithRollback(
        repoName: String,
        plugin: SitePlugin,
        currentJar: File,
    ): File {
        return installCandidate(repoName, plugin, currentJar)
            ?: throw java.io.IOException("Plugin update download failed")
    }

    private fun newestDuplicatePluginArchiveTimestamp(internalName: String, updatedFile: File): Long? {
        val identity = PluginFileUtils.installedPluginIdentity(internalName)
        return getExtensionsDir().walkTopDown()
            .filter(PluginArchiveFilter::isLoadablePluginArchive)
            .filter { canonicalPluginArchivePath(it) != canonicalPluginArchivePath(updatedFile) }
            .mapNotNull { archive ->
                val manifest = readPluginManifest(archive) ?: return@mapNotNull null
                val name = manifest["name"] as? String ?: archive.nameWithoutExtension
                val archiveIdentity = manifest["internalName"] as? String ?: name
                archive.lastModified().takeIf {
                    PluginFileUtils.installedPluginIdentity(archiveIdentity) == identity
                }
            }
            .maxOrNull()
    }

    private fun selectPluginUpdateCandidate(candidates: List<LocalPluginUpdateCandidate>): LocalPluginUpdateCandidate? {
        val first = candidates.firstOrNull() ?: return null
        val selectedPath = selectPluginUpdateArchive(
            candidates = candidates.map { it.file },
            loadedPath = ExtensionLoader.getLoadedPluginPath(first.internalName),
        ) ?: return null
        val selectedCanonicalPath = canonicalPluginArchivePath(selectedPath)
        return candidates.firstOrNull { canonicalPluginArchivePath(it.file) == selectedCanonicalPath }
    }

    private fun selectedLocalPluginUpdateCandidates(extensionsDir: File): List<LocalPluginUpdateCandidate> {
        if (!extensionsDir.exists()) return emptyList()
        val candidates = extensionsDir.walkTopDown()
            .filter(PluginArchiveFilter::isLoadablePluginArchive)
            .mapNotNull { jar ->
                val manifest = readPluginManifest(jar) ?: return@mapNotNull null
                val name = manifest["name"] as? String ?: jar.nameWithoutExtension
                val internalName = manifest["internalName"] as? String ?: name
                LocalPluginUpdateCandidate(jar, manifest, internalName)
            }
            .toList()
        return candidates
            .groupBy { PluginFileUtils.installedPluginIdentity(it.internalName) }
            .toSortedMap()
            .values
            .mapNotNull(::selectPluginUpdateCandidate)
    }

    fun clearCaches() {
        repoCache.clear()
        pluginsCache.clear()
    }

    suspend fun checkAndApplyPluginUpdates() {
        val extensionsDir = getExtensionsDir()
        if (!extensionsDir.exists()) return

        val allRemote = getAllPlugins()
        val collidingRepositoryKeys = getSavedRepositories()
            .groupBy { PluginFileUtils.repositoryDirectoryCollisionKey(it.storageName) }
            .filterValues { it.size > 1 }
            .keys
        val selectedCandidates = selectedLocalPluginUpdateCandidates(extensionsDir)

        var updatedCount = 0
        for (candidate in selectedCandidates) {
            val jar = candidate.file
            val manifest = candidate.manifest
            val internalName = candidate.internalName
            val localVersion = manifest["version"]?.toString()?.toIntOrNull() ?: 0

            val localRepoDirName = jar.parentFile?.name
            if (localRepoDirName != null && localRepoDirName.lowercase(java.util.Locale.ROOT) in collidingRepositoryKeys) {
                AppLogger.w("Skipping plugin update in ambiguous shared repository folder '$localRepoDirName'.")
                continue
            }
            val remoteMatch = allRemote.find { (repoName, sitePlugin) ->
                sitePlugin.internalName == internalName &&
                    (localRepoDirName == null || PluginFileUtils.repositoryDirectory(repoName).name.equals(localRepoDirName, ignoreCase = true))
            } ?: if (localRepoDirName == null || localRepoDirName.equals("extensions", ignoreCase = true)) {
                allRemote.find { it.second.internalName == internalName }
            } else {
                null
            }

            if (remoteMatch != null) {
                val repoName = remoteMatch.first
                val sitePlugin = remoteMatch.second
                if (sitePlugin.version > localVersion) {
                    AppLogger.i("Auto-updating plugin: $internalName in $localRepoDirName from v$localVersion to v${sitePlugin.version}")
                    try {
                        installPluginUpdateWithRollback(repoName, sitePlugin, jar)
                        updatedCount++
                    } catch (e: Throwable) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        AppLogger.e("Failed to auto-update plugin $internalName in $localRepoDirName", e)
                    }
                }
            }
        }
        if (updatedCount > 0) {
            AppLogger.i("Auto-updated $updatedCount plugins successfully.")
            _syncGeneration.update { it + 1 }
        }
    }

    private fun scanLocalPluginIcons(): Map<String, String> {
        val icons = mutableMapOf<String, String>()
        val extensionsDir = getExtensionsDir()
        if (!extensionsDir.exists()) return icons
        extensionsDir.walkTopDown()
            .filter(PluginArchiveFilter::isLoadablePluginArchive)
            .forEach { jar ->
                val manifest = readPluginManifest(jar) ?: return@forEach
                val iconUrl = manifest["iconUrl"] as? String ?: return@forEach
                val internalName = manifest["internalName"] as? String
                val name = manifest["name"] as? String
                if (internalName != null) icons[internalName] = iconUrl
                if (name != null) icons[name] = iconUrl
            }
        return icons
    }

    suspend fun refreshAllRepositoryMetadata(): Int = withContext(Dispatchers.IO) {
        val updates = java.util.concurrent.ConcurrentHashMap<String, Pair<String?, String>>()
        coroutineScope {
            getSavedRepositories().map { saved ->
                async {
                    val manifest = PluginNetworkClient.fetchRepository(saved.url) ?: return@async
                    repoCache[saved.url] = manifest
                    updates[saved.url] = Pair(manifest.iconUrl, manifest.name)
                    AppLogger.i("Refreshed repo metadata: ${manifest.name}")
                }
            }.awaitAll()
        }
        if (updates.isNotEmpty()) {
            PluginMutationLock.own(getExtensionsDir()) {
                val current = readRepositoriesFromDisk().toMutableList()
                for ((url, pair) in updates) {
                    val (iconUrl, name) = pair
                    val index = current.indexOfFirst { it.url == url }
                    if (index >= 0) {
                        val existing = current[index]
                        val requestedName = if (name.isNotBlank() && name != url) name else existing.name
                        current[index] = existing.copy(
                            name = uniqueRepositoryDisplayName(requestedName, url, current),
                            iconUrl = iconUrl ?: existing.iconUrl,
                        ).also { it.storageName = existing.storageName }
                    }
                }
                writeRepositoriesToDisk(current.distinctBy { it.url })
            }
        }
        updates.size
    }

    suspend fun rebuildRemotePluginCatalog(onRepoFetched: (suspend (repoName: String, completed: Int, total: Int) -> Unit)? = null): Int = withContext(Dispatchers.IO) {
        val iconMap = java.util.concurrent.ConcurrentHashMap<String, String>()
        val total = java.util.concurrent.atomic.AtomicInteger(0)
        val savedRepos = getSavedRepositories()
        val completedCounter = java.util.concurrent.atomic.AtomicInteger(0)

        coroutineScope {
            savedRepos.map { saved ->
                async {
                    try {
                        val repo = PluginNetworkClient.fetchRepository(saved.url)
                        if (repo != null) {
                            repoCache[saved.url] = repo
                            repo.pluginLists.map { listUrl ->
                                async {
                                    try {
                                        val plugins = PluginNetworkClient.fetchPlugins(listUrl) ?: pluginsCache[listUrl].orEmpty()
                                        pluginsCache[listUrl] = plugins
                                        plugins.forEach { plugin ->
                                            val icon = plugin.iconUrl
                                            if (!icon.isNullOrEmpty()) {
                                                iconMap[plugin.internalName] = icon
                                                iconMap[plugin.name] = icon
                                            }
                                        }
                                        total.addAndGet(plugins.size)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {}
                                }
                            }.awaitAll()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    } finally {
                        val done = completedCounter.incrementAndGet()
                        _remotePluginIcons.value = iconMap + scanLocalPluginIcons()
                        _syncGeneration.update { it + 1 }
                        onRepoFetched?.invoke(saved.name, done, savedRepos.size)
                    }
                }
            }.awaitAll()
        }

        _remotePluginIcons.value = iconMap + scanLocalPluginIcons()
        total.get()
    }

    private val lastAutoUpdateTime = AtomicLong(0L)
    private val autoUpdateCooldown = 15 * 60 * 1000L

    suspend fun autoUpdatePlugins(force: Boolean = false): List<com.lagradost.common.storage.PluginUpdateRecord> = withContext(Dispatchers.IO) {
        autoUpdateMutex.withLock {
            val now = System.currentTimeMillis()
            val last = lastAutoUpdateTime.get()
            if (!force && now - last < autoUpdateCooldown) return@withContext emptyList()
            lastAutoUpdateTime.set(now)

            val updatedList = mutableListOf<com.lagradost.common.storage.PluginUpdateRecord>()
            val savedRepos = getSavedRepositories()
            val extensionsDir = getExtensionsDir()
            val selectedCandidatesByIdentity = selectedLocalPluginUpdateCandidates(extensionsDir)
                .associateBy { PluginFileUtils.installedPluginIdentity(it.internalName) }

            savedRepos.forEach { saved ->
                try {
                    if (hasRepositoryFolderCollision(saved.name)) {
                        AppLogger.w("Skipping plugin updates from '${saved.name}' because its folder is shared by another repository.")
                        return@forEach
                    }
                    val repo = PluginNetworkClient.fetchRepository(saved.url) ?: return@forEach
                    val remotePlugins = coroutineScope {
                        repo.pluginLists.map { listUrl -> async { getCachedPlugins(listUrl) } }.awaitAll().flatten()
                    }.distinctBy { it.internalName }

                    val repoDir = PluginFileUtils.repositoryDirectory(saved.name)
                    if (!repoDir.exists()) repoDir.mkdirs()

                    remotePlugins.forEach remotePluginLoop@{ remotePlugin ->
                        val selectedCandidate = selectedCandidatesByIdentity[
                            PluginFileUtils.installedPluginIdentity(remotePlugin.internalName),
                        ] ?: return@remotePluginLoop
                        val selectedParent = selectedCandidate.file.parentFile?.canonicalFile
                        if (selectedParent != repoDir.canonicalFile) return@remotePluginLoop

                        val localJar = selectedCandidate.file
                        val localVersion = selectedCandidate.manifest["version"]?.toString()?.toIntOrNull() ?: 0
                        if (remotePlugin.version > localVersion) {
                            AppLogger.i("Auto-updating ${remotePlugin.internalName} in ${saved.name} from v$localVersion to v${remotePlugin.version}...")
                            try {
                                installPluginUpdateWithRollback(saved.name, remotePlugin, localJar)
                                updatedList.add(
                                    com.lagradost.common.storage.PluginUpdateRecord(
                                        pluginName = remotePlugin.name,
                                        version = remotePlugin.version,
                                        iconUrl = remotePlugin.iconUrl,
                                        timestamp = System.currentTimeMillis(),
                                        isSuccess = true,
                                        errorMessage = null,
                                    ),
                                )
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                AppLogger.e("Failed to auto-update ${remotePlugin.internalName}", e)
                                updatedList.add(
                                    com.lagradost.common.storage.PluginUpdateRecord(
                                        pluginName = remotePlugin.name,
                                        version = remotePlugin.version,
                                        iconUrl = remotePlugin.iconUrl,
                                        timestamp = System.currentTimeMillis(),
                                        isSuccess = false,
                                        errorMessage = e.message ?: "Failed to install update",
                                    ),
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
            if (updatedList.isNotEmpty()) {
                com.lagradost.common.storage.DesktopDataStore.addUpdateHistory(updatedList)
                com.lagradost.common.storage.DesktopDataStore.setUnreadUpdates(true)
            }
            updatedList
        }
    }

    /**
     * Returns all remote plugins across all active repositories.
     * When multiple repositories host the same plugin, intelligent deduplication selects
     * the candidate with a valid HTTPS download URL and the highest version.
     */
    fun getAllPlugins(): List<Pair<String, SitePlugin>> {
        val list = mutableListOf<Pair<String, SitePlugin>>()
        for (saved in getSavedRepositories()) {
            val repo = repoCache[saved.url] ?: continue
            for (listUrl in repo.pluginLists) {
                pluginsCache[listUrl]?.forEach { list.add(Pair(saved.name, it)) }
            }
        }
        return list.distinctBy { Pair(it.first, it.second.internalName) }
            .sortedWith(compareBy({ it.second.name.lowercase() }, { it.first }))
    }

    suspend fun syncAll(onProgress: (suspend (completed: Int, total: Int) -> Unit)? = null): SyncReport = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val reposRefreshed = refreshAllRepositoryMetadata()
            val catalogPlugins = rebuildRemotePluginCatalog { _, done, total ->
                onProgress?.invoke(done, total)
            }
            val pluginsUpdated = autoUpdatePlugins(force = true)
            val newPluginsLoaded = com.lagradost.runtime.loader.ExtensionLoader.rescanAndLoadNewPlugins(getExtensionsDir())
            val iconsCached = _remotePluginIcons.value.size

            _syncGeneration.update { it + 1 }
            saveCachesToDisk()

            SyncReport(
                reposRefreshed = reposRefreshed,
                catalogPlugins = catalogPlugins,
                pluginsUpdated = pluginsUpdated.size,
                iconsCached = iconsCached,
                newPluginsLoaded = newPluginsLoaded,
            )
        }
    }
}
