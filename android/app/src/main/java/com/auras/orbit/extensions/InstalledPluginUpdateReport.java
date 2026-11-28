package com.auras.orbit.extensions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable result of a user-started installed-plugin update check.
 *
 * <p>{@link #check(CloudStreamExtensionManager)} performs blocking repository refreshes and must
 * be called from the app's serialized extension-operation worker, never from the UI thread. It
 * refreshes each registered repository once and never installs or activates a package.</p>
 */
public final class InstalledPluginUpdateReport {
    /** Bounds result memory even if local installed-plugin metadata is unexpectedly large. */
    public static final int MAX_ENTRIES = 5_000;

    public enum Status {
        AVAILABLE,
        UP_TO_DATE,
        UNABLE_TO_CHECK
    }

    public final List<Entry> entries;
    public final int omittedEntryCount;
    public final long checkedAtMs;

    private InstalledPluginUpdateReport(List<Entry> entries, int omittedEntryCount,
                                        long checkedAtMs) {
        this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
        this.omittedEntryCount = Math.max(0, omittedEntryCount);
        this.checkedAtMs = Math.max(0L, checkedAtMs);
    }

    /**
     * Refreshes registered repositories sequentially and reports one status per installed plugin.
     * A repository refresh failure affects only plugins from that repository; other repositories
     * continue to be checked. A partial repository refresh is treated as uncertain because a
     * failed plugin list might contain a newer version than the lists that did load.
     */
    public static InstalledPluginUpdateReport check(CloudStreamExtensionManager manager) {
        if (manager == null) throw new IllegalArgumentException("Extension manager is required.");

        long checkedAtMs = System.currentTimeMillis();
        List<CloudStreamExtensionManager.InstalledPlugin> installed;
        List<CloudStreamExtensionManager.RepositoryInfo> repositories;
        try {
            installed = manager.getInstalledPlugins();
            repositories = manager.getRepositories();
        } catch (RuntimeException unavailable) {
            return unableForAll(safeInstalledPlugins(manager), checkedAtMs);
        }

        LinkedHashMap<String, CloudStreamExtensionManager.RepositoryInfo> registered =
                new LinkedHashMap<>();
        for (CloudStreamExtensionManager.RepositoryInfo repository : repositories) {
            if (repository == null) continue;
            String canonical = CloudStreamExtensionManager.canonicalize(repository.url);
            if (canonical != null) registered.putIfAbsent(canonical, repository);
        }

        LinkedHashMap<String, RepositoryCheck> checks = new LinkedHashMap<>();
        for (Map.Entry<String, CloudStreamExtensionManager.RepositoryInfo> item
                : registered.entrySet()) {
            String repositoryUrl = item.getKey();
            RepositoryCheck check = refresh(manager, repositoryUrl);
            checks.put(repositoryUrl, check);
        }

        ArrayList<Entry> results = new ArrayList<>(Math.min(installed.size(), MAX_ENTRIES));
        int omitted = 0;
        for (CloudStreamExtensionManager.InstalledPlugin plugin : installed) {
            if (plugin == null) continue;
            if (results.size() >= MAX_ENTRIES) {
                omitted++;
                continue;
            }
            String repositoryUrl = CloudStreamExtensionManager.canonicalize(plugin.repositoryUrl);
            RepositoryCheck repositoryCheck = repositoryUrl == null
                    ? null : checks.get(repositoryUrl);
            results.add(classify(plugin, repositoryCheck));
        }
        return new InstalledPluginUpdateReport(results, omitted, checkedAtMs);
    }

    private static List<CloudStreamExtensionManager.InstalledPlugin> safeInstalledPlugins(
            CloudStreamExtensionManager manager) {
        try {
            List<CloudStreamExtensionManager.InstalledPlugin> installed = manager.getInstalledPlugins();
            return installed == null ? Collections.emptyList() : installed;
        } catch (RuntimeException unavailable) {
            return Collections.emptyList();
        }
    }

    private static InstalledPluginUpdateReport unableForAll(
            List<CloudStreamExtensionManager.InstalledPlugin> installed, long checkedAtMs) {
        ArrayList<Entry> results = new ArrayList<>(Math.min(installed.size(), MAX_ENTRIES));
        int omitted = 0;
        for (CloudStreamExtensionManager.InstalledPlugin plugin : installed) {
            if (plugin == null) continue;
            if (results.size() >= MAX_ENTRIES) {
                omitted++;
                continue;
            }
            results.add(new Entry(plugin.id, plugin.name, plugin.version, 0L,
                    Status.UNABLE_TO_CHECK));
        }
        return new InstalledPluginUpdateReport(results, omitted, checkedAtMs);
    }

    private static RepositoryCheck refresh(CloudStreamExtensionManager manager, String repositoryUrl) {
        try {
            CloudStreamExtensionManager.RepositoryInfo refreshed = manager.refreshRepository(repositoryUrl);
            if (refreshed == null
                    || !repositoryUrl.equals(CloudStreamExtensionManager.canonicalize(refreshed.url))) {
                return RepositoryCheck.unavailable();
            }
            // A partial catalog can omit a higher version, so do not report UP_TO_DATE or
            // AVAILABLE from an incomplete view. The individual repository operation remains
            // successful and the catalog's safe merged cache is left intact by the manager.
            boolean complete = "Available".equalsIgnoreCase(refreshed.status);
            List<CloudStreamExtensionManager.PluginInfo> catalog = manager.getCatalog(repositoryUrl);
            if (catalog == null) catalog = Collections.emptyList();
            return new RepositoryCheck(complete, catalog);
        } catch (IOException | RuntimeException unavailable) {
            return RepositoryCheck.unavailable();
        }
    }

    private static Entry classify(CloudStreamExtensionManager.InstalledPlugin installed,
                                  RepositoryCheck repositoryCheck) {
        if (repositoryCheck == null || !repositoryCheck.complete) {
            return new Entry(installed.id, installed.name, installed.version, 0L,
                    Status.UNABLE_TO_CHECK);
        }

        long highestActiveVersion = Long.MIN_VALUE;
        for (CloudStreamExtensionManager.PluginInfo candidate : repositoryCheck.catalog) {
            if (candidate == null || candidate.status == 0 || !installed.id.equals(candidate.id)) continue;
            if (candidate.version > highestActiveVersion) highestActiveVersion = candidate.version;
        }
        if (highestActiveVersion == Long.MIN_VALUE || highestActiveVersion <= 0L) {
            return new Entry(installed.id, installed.name, installed.version, 0L,
                    Status.UNABLE_TO_CHECK);
        }

        return new Entry(installed.id, installed.name, installed.version, highestActiveVersion,
                highestActiveVersion > installed.version ? Status.AVAILABLE : Status.UP_TO_DATE);
    }

    private static final class RepositoryCheck {
        final boolean complete;
        final List<CloudStreamExtensionManager.PluginInfo> catalog;

        RepositoryCheck(boolean complete, List<CloudStreamExtensionManager.PluginInfo> catalog) {
            this.complete = complete;
            this.catalog = catalog == null ? Collections.emptyList() : catalog;
        }

        static RepositoryCheck unavailable() {
            return new RepositoryCheck(false, Collections.emptyList());
        }
    }

    public static final class Entry {
        public final String pluginId;
        public final String pluginName;
        public final long installedVersion;
        /** Zero means that the repository did not provide a trustworthy version. */
        public final long availableVersion;
        public final Status status;

        private Entry(String pluginId, String pluginName, long installedVersion,
                      long availableVersion, Status status) {
            this.pluginId = bounded(pluginId, 2_048);
            this.pluginName = bounded(pluginName, 512);
            this.installedVersion = Math.max(0L, installedVersion);
            this.availableVersion = Math.max(0L, availableVersion);
            this.status = status == null ? Status.UNABLE_TO_CHECK : status;
        }

        public String statusLabel() {
            switch (status) {
                case AVAILABLE: return "Update available";
                case UP_TO_DATE: return "Up to date";
                default: return "Unable to check";
            }
        }

        private static String bounded(String value, int maximum) {
            if (value == null) return "";
            String cleaned = value.trim();
            return cleaned.length() <= maximum ? cleaned : cleaned.substring(0, maximum);
        }
    }
}
