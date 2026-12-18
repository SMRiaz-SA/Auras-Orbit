package com.auras.orbit;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.auras.orbit.BuildConfig;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.profile.ProviderSelectionStore;
import com.auras.orbit.extensions.CloudStreamExtensionManager;
import com.auras.orbit.extensions.CS3PluginRuntime;
import com.auras.orbit.extensions.ExtensionOperationController;
import com.auras.orbit.extensions.OrbitCs3HostServices;
import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.backup.OrbitLibraryArchiveService;
import com.auras.orbit.jellyfin.JellyfinClient;
import com.auras.orbit.jellyfin.JellyfinCredentialStore;
import com.auras.orbit.downloads.DownloadQueueManager;
import com.auras.orbit.metadata.store.OrbitMetadataCacheDatabase;
import com.auras.orbit.metadata.store.OrbitMetadataUserDecisions;
import com.auras.orbit.metadata.TitleCatalogRecord;
import com.auras.orbit.metadata.TmdbApiKeyStore;
import com.auras.orbit.metadata.TmdbTrailerRepository;
import com.auras.orbit.metadata.TmdbTrailerVideo;
import com.auras.orbit.metadata.TmdbEpisodeArtworkRepository;
import com.auras.orbit.metadata.TmdbTitleMetadataRepository;
import com.auras.orbit.metadata.TmdbImdbIdentityResolver;
import com.auras.orbit.metadata.MetadataFieldPolicy;
import com.auras.orbit.providers.DetailsRequestSingleFlight;
import com.auras.orbit.providers.Cs3ProviderRegistry;
import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderOperationCoordinator;
import com.auras.orbit.performance.OrbitStartupDiagnostics;
import com.auras.orbit.performance.TvPerformancePolicy;
import com.lagradost.cloudstream3.LoadResponse;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class OrbitApplication extends Application {
    private static final long PROFILE_PROVIDER_QUIESCE_TIMEOUT_MS = 15_000L;
    private static final int PROVIDER_CARD_READ_CHUNK_SIZE = 4;
    private TvPerformancePolicy tvPerformancePolicy;
    private volatile java.util.function.IntConsumer tvArtworkTrimmer;

    public TvPerformancePolicy getTvPerformancePolicy() {
        if (tvPerformancePolicy == null) tvPerformancePolicy = TvPerformancePolicy.detect(this);
        return tvPerformancePolicy;
    }

    /** Release nonessential browsing cache headroom while a TV player owns the screen. */
    public void trimTvBrowsingArtworkForPlayback() {
        java.util.function.IntConsumer trimmer = tvArtworkTrimmer;
        if (trimmer != null && getTvPerformancePolicy().isTelevision()) trimmer.accept(50);
    }

    public void setTvArtworkTrimmer(java.util.function.IntConsumer trimmer) {
        tvArtworkTrimmer = trimmer;
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                && level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                && providerOperationCoordinator != null) providerOperationCoordinator.clearMetaHomeSessionCache();
        java.util.function.IntConsumer trimmer = tvArtworkTrimmer;
        if (trimmer != null) trimmer.accept(getTvPerformancePolicy().trimPercent(level));
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        if (providerOperationCoordinator != null) providerOperationCoordinator.clearMetaHomeSessionCache();
        java.util.function.IntConsumer trimmer = tvArtworkTrimmer;
        if (trimmer != null) trimmer.accept(25);
    }

    private LocalProfileStore localProfileStore;
    private ProviderSelectionStore providerSelectionStore;
    private CloudStreamExtensionManager cloudStreamExtensionManager;
    private CS3PluginRuntime cs3PluginRuntime;
    private ExtensionOperationController extensionOperationController;
    private LocalLibraryStore localLibraryStore;
    private OrbitMetadataCacheDatabase metadataCacheDatabase;
    private OrbitMetadataUserDecisions metadataUserDecisions;
    private final TmdbImdbIdentityResolver tmdbImdbIdentityResolver = new TmdbImdbIdentityResolver();
    private final TmdbTitleMetadataRepository tmdbTitleMetadataRepository =
            new TmdbTitleMetadataRepository(tmdbImdbIdentityResolver);
    private final TmdbTrailerRepository tmdbTrailerRepository =
            new TmdbTrailerRepository(tmdbImdbIdentityResolver);
    private final TmdbEpisodeArtworkRepository tmdbEpisodeArtworkRepository =
            new TmdbEpisodeArtworkRepository();
    private final DetailsRequestSingleFlight<TitleCatalogRecord> tmdbTitleSingleFlight =
            new DetailsRequestSingleFlight<>();
    private final DetailsRequestSingleFlight<ProviderCatalogResolution> tmdbIdentitySingleFlight =
            new DetailsRequestSingleFlight<>();
    private final ExecutorService metadataCatalogWorker = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32), runnable -> {
        Thread worker = new Thread(runnable, "orbit-tmdb-catalog");
        worker.setDaemon(true);
        return worker;
    }, new ThreadPoolExecutor.AbortPolicy());
    /** Trailer metadata lookups are isolated from details, catalog and playback workers. */
    private final ExecutorService metadataTrailerWorker = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8), runnable -> {
        Thread worker = new Thread(runnable, "orbit-tmdb-trailer");
        worker.setDaemon(true);
        return worker;
    }, new ThreadPoolExecutor.AbortPolicy());
    private final ExecutorService metadataEpisodeArtworkWorker = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8), runnable -> {
        Thread worker = new Thread(runnable, "orbit-tmdb-episode-artwork");
        worker.setDaemon(true);
        return worker;
    }, new ThreadPoolExecutor.AbortPolicy());
    /** Explicit decisions have reserved capacity and priority on the serialized store. */
    private final MetadataStoreScheduler metadataWorker = new MetadataStoreScheduler(128, 32, 32);
    private OrbitLibraryArchiveService libraryArchiveService;
    private String archiveRecoveryFailure;
    private JellyfinClient jellyfinClient;
    private JellyfinCredentialStore jellyfinCredentialStore;
    private DownloadQueueManager downloadQueueManager;
    private ProviderOperationCoordinator providerOperationCoordinator;
    private Cs3ProviderRegistry cs3ProviderRegistry;
    private final ExecutorService extensionExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "orbit-cs3-extension-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService libraryArchiveExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "orbit-library-archive-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService jellyfinUiExecutor = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "orbit-jellyfin-ui-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService jellyfinArtworkExecutor = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(96), runnable -> {
        Thread thread = new Thread(runnable, "orbit-jellyfin-artwork-worker");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());
    private final ExecutorService downloadActionExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "orbit-download-action-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final Object profileReconcileLock = new Object();
    private String requestedPluginProfileId;
    private String deferredPluginProfileId;
    private String reconciledPluginProfileId;
    private boolean profileReconcileCompleting;
    private boolean lastProfileReconcileSucceeded;
    private boolean streamPlayCanaryInProgress;
    private List<String> lastProfileReconcileFailures = Collections.emptyList();
    private final ArrayList<PluginProfileReconcileCallback> profileReconcileCallbacks = new ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate() {
        super.onCreate();
        // Isolated worker must never initialize the ordinary profile, databases, host services or keys.
        if (android.os.Process.myUid() != getApplicationInfo().uid
                || com.auras.orbit.extensions.IsolatedPluginRegistration.isWorkerProcess(getPackageName())) return;
        OrbitStartupDiagnostics.Section startupSection = OrbitStartupDiagnostics.beginSection(
                OrbitStartupDiagnostics.SectionStage.APPLICATION_INITIALIZATION);
        try {
            TmdbApiKeyStore.initialize(this);
            LoadResponse.initializeSyncIdPrefixes();
            localProfileStore = new LocalProfileStore(this);
            localLibraryStore = new LocalLibraryStore(this);
            // Separate databases and failure domains: corrupt metadata must never affect Library.
            metadataCacheDatabase = new OrbitMetadataCacheDatabase(this);
            metadataUserDecisions = new OrbitMetadataUserDecisions(this);
            libraryArchiveService = new OrbitLibraryArchiveService(localProfileStore, localLibraryStore);
            try {
                libraryArchiveService.recoverInterruptedImport();
            } catch (com.auras.orbit.backup.OrbitLibraryArchiveCodec.ArchiveException error) {
                archiveRecoveryFailure = error.getMessage();
                LocalProfileStore.setArchiveRecoveryBlocked(true);
                com.auras.orbit.tvhome.TvHomeIntegration.schedule(this);
                return;
            }
            providerSelectionStore = new ProviderSelectionStore(this);
            cloudStreamExtensionManager = new CloudStreamExtensionManager(this);
            OrbitCs3HostServices hostServices = OrbitCs3HostServices.install(this, cloudStreamExtensionManager);
            registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(android.app.Activity activity, android.os.Bundle state) { }
                @Override public void onActivityStarted(android.app.Activity activity) { hostServices.onActivityStarted(activity); }
                @Override public void onActivityResumed(android.app.Activity activity) { hostServices.onActivityResumed(activity); }
                @Override public void onActivityPaused(android.app.Activity activity) { hostServices.onActivityPaused(activity); }
                @Override public void onActivityStopped(android.app.Activity activity) { hostServices.onActivityStopped(activity); }
                @Override public void onActivitySaveInstanceState(android.app.Activity activity, android.os.Bundle state) { }
                @Override public void onActivityDestroyed(android.app.Activity activity) { hostServices.onActivityStopped(activity); }
            });
            cs3PluginRuntime = new CS3PluginRuntime(this);
            extensionOperationController = new ExtensionOperationController(extensionExecutor,
                cloudStreamExtensionManager, cs3PluginRuntime, localProfileStore,
                profileId -> mainHandler.post(() -> {
                    LocalProfileStore.Profile active = localProfileStore.getActiveProfile();
                    if (active != null && profileId.equals(active.id)) {
                        reconcilePluginsForProfile(profileId);
                    }
                }));
            providerOperationCoordinator = new ProviderOperationCoordinator(getTvPerformancePolicy().providerWorkers,
                    getTvPerformancePolicy().isTelevision() && !BuildConfig.META_LOOKAHEAD.equals("baseline"),
                    getTvPerformancePolicy().isTelevision() && (BuildConfig.META_LOOKAHEAD.equals("predictive") || BuildConfig.META_LOOKAHEAD.equals("buffered")));
            cs3ProviderRegistry = new Cs3ProviderRegistry(hostServices, cloudStreamExtensionManager,
                providerSelectionStore, providerOperationCoordinator, cs3PluginRuntime);
            cs3PluginRuntime.setPluginCleanupBarrier(new CS3PluginRuntime.PluginCleanupBarrier() {
                @Override public void blockPluginCalls(String pluginId) {
                    cs3ProviderRegistry.blockPluginCalls(pluginId);
                }

                @Override public boolean scheduleCleanupRetry(String pluginId, Runnable cleanup) {
                    try {
                        extensionExecutor.execute(cleanup);
                        return true;
                    } catch (RuntimeException rejected) {
                        return false;
                    }
                }

                @Override public boolean pauseAndAwaitPluginCalls(String pluginId, long timeoutMs)
                        throws InterruptedException {
                    return cs3ProviderRegistry.pauseAndAwaitPluginCalls(pluginId, timeoutMs);
                }

                @Override public void pluginCleanupSucceeded(String pluginId) {
                    cs3ProviderRegistry.onPluginCleanupFinished(pluginId);
                }
            });
            hostServices.setProviderLifecycleListener(cs3ProviderRegistry::onPluginProviderChange);
            jellyfinClient = new JellyfinClient();
            jellyfinCredentialStore = new JellyfinCredentialStore(this);
            com.auras.orbit.downloads.DownloadFolderSelection.reconcilePending(this);
            downloadQueueManager = new DownloadQueueManager(this);
            downloadQueueManager.setProviderHookRestorer(cs3ProviderRegistry::restoreVerifierOnlyHooks);
            com.auras.orbit.tvhome.TvHomeIntegration.schedule(this);
        } finally {
            startupSection.close();
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (cs3PluginRuntime != null) cs3PluginRuntime.refreshPluginResources();
    }

    /** Read-only status for a fail-closed startup screen; exposes no archive contents. */
    public boolean isArchiveRecoveryBlocked() {
        return archiveRecoveryFailure != null || LocalProfileStore.isArchiveRecoveryBlocked();
    }

    public OrbitMetadataCacheDatabase getMetadataCacheDatabase() {
        requireArchiveRecovery();
        return metadataCacheDatabase;
    }

    public OrbitMetadataUserDecisions getMetadataUserDecisions() {
        requireArchiveRecovery();
        return metadataUserDecisions;
    }

    /** Never block Details/Play or the main thread on an optional display cache. */
    public void recordSafeMetadataDisplay(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed, com.auras.orbit.providers.MediaItem details) {
        if (metadataCacheDatabase == null) return;
        try {
            metadataWorker.execute(() -> {
                try {
                    metadataCacheDatabase.saveProviderDisplay(profileId, providerId, seed,
                            details, System.currentTimeMillis());
                } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
                    metadataCacheDatabase.recoverCorruptCache(this);
                } catch (RuntimeException ignored) {
                    // Disposable metadata failure must never block provider actions.
                }
            });
        } catch (RuntimeException ignored) { /* Worker stopping, skip optional cache. */ }
    }

    /** An immutable background-read result, never a provider Details or playback object. */
    public static final class MetadataDisplaySnapshot {
        public final OrbitMetadataCacheDatabase.Display cache;
        public final String userTitle;
        public final String userSynopsis;
        public final OrbitMetadataUserDecisions.TmdbLink tmdbLink;
        public final boolean tmdbDecisionReadSucceeded;
        public final String resolvedDecisionKey;
        public MetadataDisplaySnapshot(OrbitMetadataCacheDatabase.Display cache,
                                       String userTitle, String userSynopsis,
                                       OrbitMetadataUserDecisions.TmdbLink tmdbLink,
                                       boolean tmdbDecisionReadSucceeded) {
            this(cache, userTitle, userSynopsis, tmdbLink, tmdbDecisionReadSucceeded, null);
        }
        public MetadataDisplaySnapshot(OrbitMetadataCacheDatabase.Display cache,
                String userTitle, String userSynopsis, OrbitMetadataUserDecisions.TmdbLink tmdbLink,
                boolean tmdbDecisionReadSucceeded, String resolvedDecisionKey) {
            this.cache = cache;
            this.userTitle = userTitle;
            this.userSynopsis = userSynopsis;
            this.tmdbLink = tmdbLink;
            this.tmdbDecisionReadSucceeded = tmdbDecisionReadSucceeded;
            this.resolvedDecisionKey = resolvedDecisionKey;
        }
    }

    /** One provider-owned card identity for an asynchronous, cache-only display batch. */
    public static final class ProviderCatalogCardSeed {
        public final String providerId;
        public final com.auras.orbit.providers.MediaItem item;
        public ProviderCatalogCardSeed(String providerId,
                com.auras.orbit.providers.MediaItem item) {
            this.providerId = providerId == null ? "" : providerId;
            this.item = item;
        }
    }

    /** Immutable display-only projection shared by cards; contains no provider action data. */
    public static final class ProviderCatalogCardDisplay {
        public final OrbitMetadataCacheDatabase.Display providerCache;
        public final String userTitle;
        public final String userSynopsis;
        public final TitleCatalogRecord catalog;
        public final boolean catalogMatchVerified;
        public final String resolvedDecisionKey;
        public final String mediaKind;
        public final OrbitMetadataUserDecisions.TmdbLink manualTmdbLink;
        public ProviderCatalogCardDisplay(OrbitMetadataCacheDatabase.Display providerCache,
                String userTitle, String userSynopsis, TitleCatalogRecord catalog,
                boolean catalogMatchVerified) {
            this(providerCache, userTitle, userSynopsis, catalog, catalogMatchVerified, null);
        }
        public ProviderCatalogCardDisplay(OrbitMetadataCacheDatabase.Display providerCache,
                String userTitle, String userSynopsis, TitleCatalogRecord catalog,
                boolean catalogMatchVerified, String resolvedDecisionKey) {
            this(providerCache, userTitle, userSynopsis, catalog, catalogMatchVerified,
                    resolvedDecisionKey, null, null);
        }
        public ProviderCatalogCardDisplay(OrbitMetadataCacheDatabase.Display providerCache,
                String userTitle, String userSynopsis, TitleCatalogRecord catalog,
                boolean catalogMatchVerified, String resolvedDecisionKey, String mediaKind,
                OrbitMetadataUserDecisions.TmdbLink manualTmdbLink) {
            this.providerCache = providerCache;
            this.userTitle = userTitle;
            this.userSynopsis = userSynopsis;
            this.catalog = catalog;
            this.catalogMatchVerified = catalogMatchVerified;
            this.resolvedDecisionKey = resolvedDecisionKey;
            this.mediaKind = mediaKind;
            this.manualTmdbLink = manualTmdbLink;
        }
    }

    /** Completed cache-only card reads, delivered in bounded updates on the main thread. */
    public static final class ProviderCatalogCardReadUpdate {
        public final Map<String, ProviderCatalogCardDisplay> records;
        public final List<String> completedKeys;
        public final boolean complete;

        ProviderCatalogCardReadUpdate(Map<String, ProviderCatalogCardDisplay> records,
                List<String> completedKeys, boolean complete) {
            this.records = Collections.unmodifiableMap(new HashMap<>(records));
            this.completedKeys = Collections.unmodifiableList(new ArrayList<>(completedKeys));
            this.complete = complete;
        }
    }

    /** Collects a small group of finished reads before publishing them to the UI. */
    static final class ProviderCatalogCardReadBatch {
        private final int chunkSize;
        private final Consumer<ProviderCatalogCardReadUpdate> callback;
        private final HashMap<String, ProviderCatalogCardDisplay> records = new HashMap<>();
        private final ArrayList<String> completedKeys = new ArrayList<>();

        ProviderCatalogCardReadBatch(int chunkSize,
                Consumer<ProviderCatalogCardReadUpdate> callback) {
            if (chunkSize < 1) throw new IllegalArgumentException("chunkSize must be positive");
            if (callback == null) throw new IllegalArgumentException("callback is required");
            this.chunkSize = chunkSize;
            this.callback = callback;
        }

        void complete(String key, ProviderCatalogCardDisplay display) {
            if (key == null || key.isEmpty()) return;
            completedKeys.add(key);
            if (display != null) records.put(key, display);
            if (completedKeys.size() >= chunkSize) publish(false);
        }

        // A partial record can still display a correction. Only complete reads, including
        // confirmed misses, may suppress future requests for this key.
        void partial(String key, ProviderCatalogCardDisplay display) {
            if (display != null) records.put(key, display);
        }

        void schedule(Executor worker, int count, java.util.function.IntConsumer read) {
            schedule(worker, count, read, 0);
        }

        private void schedule(Executor worker, int count, java.util.function.IntConsumer read,
                int start) {
            OrbitStartupDiagnostics.AsyncToken wait = OrbitStartupDiagnostics.beginAsync(
                    OrbitStartupDiagnostics.AsyncStage.CACHED_CARD_QUEUE_WAIT);
            try {
                worker.execute(() -> {
                    wait.finish();
                    int end = Math.min(count, start + chunkSize);
                    try (OrbitStartupDiagnostics.Section trace = OrbitStartupDiagnostics.beginSection(
                            OrbitStartupDiagnostics.SectionStage.CACHED_CARD_READ)) {
                        for (int i = start; i < end; i++) {
                            try {
                                read.accept(i);
                            } catch (RuntimeException unavailable) {
                                // Leave this key retryable without dropping the rest of the page.
                            }
                        }
                    }
                    if (end == count) {
                        finish();
                    } else {
                        if (!records.isEmpty() || !completedKeys.isEmpty()) publish(false);
                        // Requeue at the tail so a queued user edit can run before the next slice.
                        schedule(worker, count, read, end);
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException rejected) {
                wait.finish();
                finish();
            }
        }

        void finish() {
            publish(true);
        }

        private void publish(boolean complete) {
            callback.accept(new ProviderCatalogCardReadUpdate(records, completedKeys, complete));
            records.clear();
            completedKeys.clear();
        }
    }

    /** Attach exact catalog data without dropping an already-loaded card projection. */
    public static ProviderCatalogCardDisplay withProviderCatalogCard(
            ProviderCatalogCardDisplay existing, MetadataDisplaySnapshot snapshot,
            TitleCatalogRecord catalog) {
        if (catalog == null) return existing;
        OrbitMetadataCacheDatabase.Display providerCache = snapshot != null
                && snapshot.cache != null ? snapshot.cache
                : existing == null ? null : existing.providerCache;
        String userTitle = snapshot != null && (snapshot.resolvedDecisionKey != null || snapshot.userTitle != null)
                ? snapshot.userTitle : existing == null ? null : existing.userTitle;
        String userSynopsis = snapshot != null && (snapshot.resolvedDecisionKey != null || snapshot.userSynopsis != null)
                ? snapshot.userSynopsis : existing == null ? null : existing.userSynopsis;
        return new ProviderCatalogCardDisplay(providerCache, userTitle, userSynopsis,
                catalog, true, snapshot != null && snapshot.resolvedDecisionKey != null
                        ? snapshot.resolvedDecisionKey : existing == null ? null : existing.resolvedDecisionKey,
                existing == null ? catalog.kind : existing.mediaKind,
                snapshot != null && snapshot.resolvedDecisionKey != null ? snapshot.tmdbLink
                        : existing == null ? null : existing.manualTmdbLink);
    }

    static ProviderCatalogCardDisplay providerCatalogDisplayWithCatalogFallback(
            OrbitMetadataCacheDatabase.Display providerCache, String userTitle,
            String userSynopsis, int catalogId, boolean identityVerified,
            TitleCatalogRecord catalog, String kind) {
        boolean verifiedCatalog = identityVerified && catalogId > 0 && catalog != null
                && catalog.catalogId == catalogId && kind != null && kind.equals(catalog.kind);
        if (providerCache == null && (userTitle == null || userTitle.isEmpty())
                && (userSynopsis == null || userSynopsis.isEmpty()) && !verifiedCatalog) {
            return null;
        }
        return new ProviderCatalogCardDisplay(providerCache, userTitle, userSynopsis,
                verifiedCatalog ? catalog : null, verifiedCatalog);
    }

    /** Separates a completed exact identity lookup from optional display-data availability. */
    private static final class ProviderCatalogResolution {
        final Integer catalogId;
        final TitleCatalogRecord catalog;
        ProviderCatalogResolution(Integer catalogId, TitleCatalogRecord catalog) {
            this.catalogId = catalogId;
            this.catalog = catalog;
        }
    }

    public static String providerCatalogDisplayKey(String profileId, String providerId,
            String stableId) {
        return OrbitMetadataUserDecisions.decisionKey(profileId, providerId, stableId);
    }

    /** Legacy decisions can be recovered only by reading each exact previous URL. */
    public static String providerCatalogReadKey(String profileId, String providerId,
            String stableId, String detailUrl) {
        return providerCatalogDisplayKey(profileId, providerId, stableId) + "/"
                + OrbitMetadataCacheDatabase.sourceKey(profileId, providerId, stableId, detailUrl);
    }

    public void readSafeMetadataDisplay(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed, Consumer<MetadataDisplaySnapshot> callback) {
        if (seed == null || profileId == null || providerId == null || callback == null) return;
        Runnable read = () -> {
            OrbitMetadataCacheDatabase.Display cached = null;
            String title = null, synopsis = null;
            OrbitMetadataUserDecisions.TmdbLink tmdbLink = null;
            boolean tmdbDecisionReadSucceeded = false;
            String decisionKey = null;
            boolean displayDecisionsRead = false;
            try {
                cached = metadataCacheDatabase.readProviderDisplay(profileId, providerId,
                        seed, System.currentTimeMillis());
            } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
                metadataCacheDatabase.recoverCorruptCache(this);
            } catch (RuntimeException ignored) {
                // Optional cached artwork/text can fail without suppressing user decisions.
            }
            try {
                title = metadataUserDecisions.read(profileId, providerId, seed.stableId,
                        seed.detailUrl, OrbitMetadataUserDecisions.Field.TITLE);
                synopsis = metadataUserDecisions.read(profileId, providerId, seed.stableId,
                        seed.detailUrl, OrbitMetadataUserDecisions.Field.SYNOPSIS);
                displayDecisionsRead = true;
            } catch (RuntimeException ignored) {
                // Display corrections fail independently from the TMDB decision read.
            }
            try {
                tmdbLink = metadataUserDecisions.readTmdbLink(profileId, providerId,
                        seed.stableId, seed.detailUrl, seed.kind.name());
                tmdbDecisionReadSucceeded = true;
            } catch (RuntimeException ignored) {
                // A failed decision read cannot authorize IMDb-based trailer lookup.
            }
            if (displayDecisionsRead && tmdbDecisionReadSucceeded) {
                try {
                    decisionKey = metadataUserDecisions.resolvedDecisionKey(profileId, providerId,
                            seed.stableId, seed.detailUrl);
                } catch (RuntimeException ignored) { /* Leave reconciliation disabled. */ }
            }
            MetadataDisplaySnapshot snapshot = new MetadataDisplaySnapshot(cached, title,
                    synopsis, tmdbLink, tmdbDecisionReadSucceeded, decisionKey);
            mainHandler.post(() -> callback.accept(snapshot));
        };
        submitSafeMetadataRead(metadataWorker::executeForeground, mainHandler::post, read, callback);
    }

    static boolean submitSafeMetadataRead(Executor worker, Consumer<Runnable> mainPoster,
            Runnable read, Consumer<MetadataDisplaySnapshot> callback) {
        if (worker == null || mainPoster == null || read == null || callback == null) return false;
        try {
            worker.execute(read);
            return true;
        } catch (RuntimeException rejected) {
            MetadataDisplaySnapshot unavailable = new MetadataDisplaySnapshot(
                    null, null, null, null, false);
            mainPoster.accept(() -> callback.accept(unavailable));
            return false;
        }
    }

    /**
     * Read exact catalog records already on disk for a set of cards. This path never calls TMDB,
     * and explicit links or rejections take precedence over automatic identity mappings.
     */
    public void readCachedProviderCardDisplays(String profileId,
            List<ProviderCatalogCardSeed> seeds,
            Consumer<ProviderCatalogCardReadUpdate> callback) {
        if (callback == null) return;
        ProviderCatalogCardReadBatch results = new ProviderCatalogCardReadBatch(
                PROVIDER_CARD_READ_CHUNK_SIZE,
                update -> mainHandler.post(() -> callback.accept(update)));
        if (profileId == null || profileId.trim().isEmpty() || seeds == null || seeds.isEmpty()
                || metadataCacheDatabase == null || metadataUserDecisions == null) {
            results.finish();
            return;
        }
        final ArrayList<ProviderCatalogCardSeed> request = new ArrayList<>(seeds);
        results.schedule(metadataWorker, request.size(),
                index -> readProviderCard(profileId, request.get(index), results));
    }

    private void readProviderCard(String profileId, ProviderCatalogCardSeed seed,
            ProviderCatalogCardReadBatch results) {
        long now = System.currentTimeMillis();
        if (seed == null || seed.item == null || seed.providerId.trim().isEmpty()
                || seed.item.stableId == null || seed.item.stableId.trim().isEmpty()
                || (seed.item.kind != com.auras.orbit.providers.MediaKind.MOVIE
                        && seed.item.kind != com.auras.orbit.providers.MediaKind.SERIES)) {
            return;
        }
        String key = providerCatalogReadKey(profileId, seed.providerId,
                seed.item.stableId, seed.item.detailUrl);
        String kind = seed.item.kind.name();
        boolean complete = true;
        OrbitMetadataCacheDatabase.Display providerCache = null;
        try {
            providerCache = metadataCacheDatabase.readProviderDisplay(profileId,
                    seed.providerId, seed.item, now);
        } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
            complete = false;
            try {
                metadataCacheDatabase.recoverCorruptCache(this);
            } catch (RuntimeException ignored) {
                // A damaged optional cache cannot suppress provider card fields.
            }
        } catch (RuntimeException unavailable) {
            complete = false;
            // A single provider cache failure must not delay later cards.
        }
        String userTitle = null;
        String userSynopsis = null;
        String decisionKey = null;
        try {
            userTitle = metadataUserDecisions.read(profileId, seed.providerId,
                    seed.item.stableId, seed.item.detailUrl,
                    OrbitMetadataUserDecisions.Field.TITLE);
            userSynopsis = metadataUserDecisions.read(profileId, seed.providerId,
                    seed.item.stableId, seed.item.detailUrl,
                    OrbitMetadataUserDecisions.Field.SYNOPSIS);
            decisionKey = metadataUserDecisions.resolvedDecisionKey(profileId, seed.providerId,
                    seed.item.stableId, seed.item.detailUrl);
        } catch (RuntimeException unavailable) {
            complete = false;
            // A missed user correction cannot grant any catalog identity.
        }

        int catalogId = 0;
        boolean identityVerified = false;
        TitleCatalogRecord catalog = null;
        OrbitMetadataUserDecisions.TmdbLink link = null;
        boolean linkReadSucceeded = false;
        try {
            link = metadataUserDecisions.readTmdbLink(profileId, seed.providerId,
                            seed.item.stableId, seed.item.detailUrl, kind);
            linkReadSucceeded = true;
            if (link != null && !link.rejected && link.id > 0
                    && kind.equals(link.kind)) {
                catalogId = link.id;
                identityVerified = true;
            } else if (link == null) {
                String imdbId = seed.item.imdbId;
                OrbitMetadataCacheDatabase.ProviderCatalogIdentity identity =
                        imdbId != null && !imdbId.isEmpty()
                                ? metadataCacheDatabase.readProviderCatalogIdentity(profileId,
                                        seed.providerId, seed.item.stableId, imdbId, kind, now)
                                : metadataCacheDatabase.readProviderCatalogIdentity(profileId,
                                        seed.providerId, seed.item.stableId, kind, now);
                if (identity != null && identity.matched()) {
                    catalogId = identity.catalogId;
                    identityVerified = true;
                }
            }
            if (catalogId > 0) {
                catalog = metadataCacheDatabase.readCatalogTitle(catalogId, kind, now);
            }
        } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
            complete = false;
            try {
                metadataCacheDatabase.recoverCorruptCache(this);
            } catch (RuntimeException ignored) {
                // Catalog failure stays isolated from provider cache and corrections.
            }
        } catch (RuntimeException ignored) {
            complete = false;
            // Fail closed for catalog identity while retaining provider display data.
        }
        ProviderCatalogCardDisplay display = providerCatalogDisplayWithCatalogFallback(
                providerCache, userTitle, userSynopsis, catalogId, identityVerified,
                catalog, kind);
        if (decisionKey != null && linkReadSucceeded) {
            display = new ProviderCatalogCardDisplay(providerCache, userTitle, userSynopsis,
                    display == null ? null : display.catalog,
                    display != null && display.catalogMatchVerified, decisionKey, kind, link);
        }
        if (complete) results.complete(key, display);
        else results.partial(key, display);
    }

    /** Durable corrections are explicit, revertible user operations, never automatic matching. */
    public void updateUserDisplayCorrection(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed, OrbitMetadataUserDecisions.Field field,
            String value, Consumer<Boolean> callback) {
        if (seed == null || profileId == null || providerId == null || field == null) {
            if (callback != null) mainHandler.post(() -> callback.accept(false));
            return;
        }
        try {
            metadataWorker.executeDecision(() -> {
                boolean saved = false;
                try {
                    if (value == null) metadataUserDecisions.clear(profileId, providerId,
                            seed.stableId, seed.detailUrl, field);
                    else metadataUserDecisions.put(profileId, providerId, seed.stableId,
                            seed.detailUrl, field, value, System.currentTimeMillis());
                    saved = true;
                } catch (RuntimeException ignored) { /* Report failure to user. */ }
                final boolean result = saved;
                if (callback != null) mainHandler.post(() -> callback.accept(result));
            });
        } catch (RuntimeException ignored) {
            if (callback != null) mainHandler.post(() -> callback.accept(false));
        }
    }

    /** Undo the last explicit display change on the durable metadata worker. */
    public void undoUserDisplayCorrection(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed, OrbitMetadataUserDecisions.Field field,
            Consumer<Boolean> callback) {
        if (seed == null || profileId == null || providerId == null || field == null) {
            if (callback != null) mainHandler.post(() -> callback.accept(false));
            return;
        }
        try {
            metadataWorker.executeDecision(() -> {
                boolean undone = false;
                try {
                    undone = metadataUserDecisions.undoLastDisplayChange(profileId, providerId,
                            seed.stableId, seed.detailUrl, field, System.currentTimeMillis());
                } catch (RuntimeException ignored) { /* Report failure, never change provider state. */ }
                boolean result = undone;
                if (callback != null) mainHandler.post(() -> callback.accept(result));
            });
        } catch (RuntimeException ignored) {
            if (callback != null) mainHandler.post(() -> callback.accept(false));
        }
    }

    /**
     * Independent title-identity comparison for an explicitly selected filmography candidate.
     * Null means unavailable/unverified, false means a known conflicting typed catalogue ID.
     * Does not save a link, override user metadata decisions, or grant playback authority.
     */
    public void verifyFilmographyIdentity(String imdbId, String kind, int expectedId,
            Consumer<Boolean> callback) {
        if (callback == null) return;
        if (expectedId <= 0 || imdbId == null || !imdbId.matches("tt[0-9]{7,8}")
                || !("MOVIE".equals(kind) || "SERIES".equals(kind))) {
            mainHandler.post(() -> callback.accept(null));
            return;
        }
        try {
            metadataCatalogWorker.execute(() -> {
                Boolean match = null;
                try {
                    match = tmdbImdbIdentityResolver.compare(imdbId, kind, expectedId);
                } catch (Exception | LinkageError unavailable) { /* No identity proof. */ }
                final Boolean result = match;
                mainHandler.post(() -> callback.accept(result));
            });
        } catch (RuntimeException rejected) {
            mainHandler.post(() -> callback.accept(null));
        }
    }

    /** Load catalog display data for a manually linked, exact typed TMDB ID. */
    public void loadVerifiedTmdbTitle(OrbitMetadataUserDecisions.TmdbLink link,
                                      Consumer<TitleCatalogRecord> callback) {
        if (callback == null) return;
        if (link == null || link.rejected || link.id <= 0) {
            mainHandler.post(() -> callback.accept(null));
            return;
        }
        loadCatalogTitle(link.id, link.kind, callback);
    }

    /**
     * Resolve a provider's validated IMDb identity only after full provider Details are available.
     * A manual link/rejection always wins; this optional lookup never runs on the UI thread and
     * its durable mapping contains no provider URL or action payload.
     */
    public void loadProviderTmdbTitleFromImdb(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed,
            com.auras.orbit.providers.MediaItem details,
            OrbitMetadataUserDecisions.TmdbLink expectedDecision,
            Consumer<TitleCatalogRecord> callback) {
        if (callback == null) return;
        if (seed == null || details == null || profileId == null || providerId == null
                || profileId.trim().isEmpty() || providerId.trim().isEmpty()
                || !seed.stableId.equals(details.stableId)
                || seed.kind != details.kind
                || (details.kind != com.auras.orbit.providers.MediaKind.MOVIE
                        && details.kind != com.auras.orbit.providers.MediaKind.SERIES)
                || details.imdbId == null || !details.imdbId.matches("tt[0-9]{7,8}")
                || expectedDecision != null) {
            mainHandler.post(() -> callback.accept(null));
            return;
        }
        OrbitStartupDiagnostics.AsyncToken enrichment = OrbitStartupDiagnostics.beginAsync(
                OrbitStartupDiagnostics.AsyncStage.TMDB_TITLE_ENRICHMENT);
        Consumer<TitleCatalogRecord> tracedCallback = record -> {
            enrichment.finish();
            callback.accept(record);
        };
        final String imdbId = details.imdbId;
        final String mediaKind = details.kind.name();
        final long now = System.currentTimeMillis();
        try {
            metadataWorker.executeForeground(() -> {
                OrbitMetadataUserDecisions.TmdbLink currentDecision = null;
                OrbitMetadataCacheDatabase.ProviderCatalogIdentity cachedIdentity = null;
                boolean decisionReadSucceeded = false;
                try {
                    currentDecision = metadataUserDecisions.readTmdbLink(profileId, providerId,
                            seed.stableId, seed.detailUrl, mediaKind);
                    decisionReadSucceeded = true;
                } catch (RuntimeException ignored) { /* Fail closed when user intent is unknown. */ }
                if (!decisionReadSucceeded) {
                    mainHandler.post(() -> tracedCallback.accept(null));
                    return;
                }
                if (currentDecision != null) {
                    mainHandler.post(() -> tracedCallback.accept(null));
                    return;
                }
                try {
                    cachedIdentity = metadataCacheDatabase.readProviderCatalogIdentity(profileId,
                            providerId, seed.stableId, imdbId, mediaKind, now);
                } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
                    metadataCacheDatabase.recoverCorruptCache(this);
                } catch (RuntimeException ignored) { /* Cache is disposable. */ }
                if (cachedIdentity != null) {
                    if (!cachedIdentity.matched()) {
                        mainHandler.post(() -> tracedCallback.accept(null));
                    } else {
                        loadCatalogTitle(cachedIdentity.catalogId, mediaKind, tracedCallback);
                    }
                    return;
                }
                try {
                    metadataCatalogWorker.execute(() -> {
                        ProviderCatalogResolution resolution = null;
                        boolean lookupCompleted = false;
                        try {
                            resolution = tmdbIdentitySingleFlight.execute(
                                    tmdbTitleMetadataRepository, mediaKind, imdbId,
                                    () -> {
                                        Integer catalogId =
                                                tmdbTitleMetadataRepository.resolveCatalogIdFromImdbId(
                                                        imdbId, mediaKind);
                                        if (catalogId == null) {
                                            return new ProviderCatalogResolution(null, null);
                                        }
                                        TitleCatalogRecord catalog = null;
                                        try {
                                            catalog = tmdbTitleSingleFlight.execute(
                                                    tmdbTitleMetadataRepository, mediaKind,
                                                    Integer.toString(catalogId),
                                                    () -> tmdbTitleMetadataRepository.load(
                                                            catalogId, mediaKind));
                                        } catch (Exception | LinkageError ignored) {
                                            // Preserve an exact resolved ID if optional display data fails.
                                        }
                                        return new ProviderCatalogResolution(catalogId, catalog);
                                    });
                            lookupCompleted = true;
                        } catch (Exception | LinkageError ignored) {
                            // A network/key failure is retryable and must not be cached as a miss.
                        }
                        if (lookupCompleted && resolution != null && resolution.catalog != null
                                && (resolution.catalogId == null || resolution.catalogId <= 0
                                        || resolution.catalog.catalogId != resolution.catalogId
                                        || !mediaKind.equals(resolution.catalog.kind))) {
                            resolution = new ProviderCatalogResolution(
                                    resolution.catalogId, null);
                        }
                        boolean currentUnlinked = isCurrentUnlinkedProviderCatalog(profileId,
                                providerId, seed, mediaKind);
                        final ProviderCatalogResolution resolvedResult = resolution;
                        final boolean completedLookup = lookupCompleted;
                        if (currentUnlinked && completedLookup) {
                            final int catalogId = resolvedResult == null
                                    || resolvedResult.catalogId == null
                                    ? 0 : resolvedResult.catalogId;
                            try {
                                metadataWorker.execute(() -> {
                                    try {
                                        metadataCacheDatabase.saveProviderCatalogIdentity(
                                                profileId, providerId, seed.stableId, imdbId,
                                                mediaKind, catalogId,
                                                System.currentTimeMillis());
                                        if (resolvedResult != null && resolvedResult.catalog != null) {
                                            metadataCacheDatabase.saveCatalogTitle(resolvedResult.catalog,
                                                    System.currentTimeMillis());
                                        }
                                    } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
                                        metadataCacheDatabase.recoverCorruptCache(this);
                                    } catch (RuntimeException ignored) { /* Optional cache. */ }
                                });
                            } catch (RuntimeException ignored) { /* Worker busy; display still works. */ }
                        }
                        TitleCatalogRecord delivered = currentUnlinked && resolvedResult != null
                                ? resolvedResult.catalog : null;
                        mainHandler.post(() -> tracedCallback.accept(delivered));
                    });
                } catch (RuntimeException rejected) {
                    mainHandler.post(() -> tracedCallback.accept(null));
                }
            });
        } catch (RuntimeException rejected) {
            enrichment.finish();
            mainHandler.post(() -> callback.accept(null));
        }
    }

    private boolean isCurrentUnlinkedProviderCatalog(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed, String mediaKind) {
        if (profileId == null || !profileId.equals(getActiveProfileId())
                || cs3PluginRuntime == null
                || !profileId.equals(cs3PluginRuntime.getActiveProfileId())
                || metadataUserDecisions == null) return false;
        try {
            return metadataUserDecisions.readTmdbLink(profileId, providerId, seed.stableId,
                    seed.detailUrl, mediaKind) == null;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void loadCatalogTitle(int catalogId, String mediaKind,
            Consumer<TitleCatalogRecord> callback) {
        if (callback == null) return;
        if (catalogId <= 0 || !("MOVIE".equals(mediaKind) || "SERIES".equals(mediaKind))) {
            mainHandler.post(() -> callback.accept(null));
            return;
        }
        try {
            metadataWorker.executeForeground(() -> {
                TitleCatalogRecord cached = null;
                try {
                    cached = metadataCacheDatabase.readCatalogTitle(catalogId, mediaKind,
                            System.currentTimeMillis());
                } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
                    metadataCacheDatabase.recoverCorruptCache(this);
                } catch (RuntimeException ignored) { /* Cache is disposable. */ }
                if (cached != null) {
                    final TitleCatalogRecord ready = cached;
                    mainHandler.post(() -> callback.accept(ready));
                    return;
                }
                try {
                    metadataCatalogWorker.execute(() -> {
                        TitleCatalogRecord fetched = null;
                        try {
                            fetched = tmdbTitleSingleFlight.execute(tmdbTitleMetadataRepository,
                                    mediaKind, Integer.toString(catalogId),
                                    () -> tmdbTitleMetadataRepository.load(catalogId, mediaKind));
                            if (fetched != null && fetched.catalogId == catalogId
                                    && mediaKind.equals(fetched.kind)) {
                                final TitleCatalogRecord accepted = fetched;
                                try {
                                    metadataWorker.execute(() -> {
                                        try { metadataCacheDatabase.saveCatalogTitle(accepted,
                                                System.currentTimeMillis()); }
                                        catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
                                            metadataCacheDatabase.recoverCorruptCache(this);
                                        } catch (RuntimeException ignored) { /* Optional cache. */ }
                                    });
                                } catch (RuntimeException ignored) { /* Worker busy. */ }
                            } else fetched = null;
                        } catch (Exception | LinkageError ignored) {
                            // Failure remains a missing catalog field, not unavailable playback.
                        }
                        final TitleCatalogRecord result = fetched;
                        mainHandler.post(() -> callback.accept(result));
                    });
                } catch (RuntimeException rejected) {
                    mainHandler.post(() -> callback.accept(null));
                }
            });
        } catch (RuntimeException rejected) { mainHandler.post(() -> callback.accept(null)); }
    }

    /** Reads a cached display-only overlay for this exact saved link; never fetches the network. */
    public void readCachedProviderTmdbEpisodeArtwork(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed,
            OrbitMetadataUserDecisions.TmdbLink expectedLink,
            Consumer<Map<Long, String>> callback) {
        if (callback == null) return;
        if (!isEligibleTmdbEpisodeArtworkLink(seed, expectedLink)
                || profileId == null || providerId == null) {
            mainHandler.post(() -> callback.accept(null));
            return;
        }
        try {
            metadataWorker.executeForeground(() -> {
                Map<Long, String> cached = null;
                if (isCurrentTmdbEpisodeArtworkLink(profileId, providerId, seed, expectedLink)) {
                    try {
                        cached = metadataCacheDatabase.readEpisodeArtwork(profileId, providerId,
                                seed, expectedLink.id, System.currentTimeMillis());
                    } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
                        metadataCacheDatabase.recoverCorruptCache(this);
                    } catch (RuntimeException ignored) { /* Optional display cache. */ }
                }
                final Map<Long, String> result = isCurrentTmdbEpisodeArtworkLink(
                        profileId, providerId, seed, expectedLink) ? cached : null;
                mainHandler.post(() -> callback.accept(result));
            });
        } catch (RuntimeException rejected) { mainHandler.post(() -> callback.accept(null)); }
    }

    /** Refreshes stills only for provider episode coordinates and a current exact series link. */
    public void refreshProviderTmdbEpisodeArtwork(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed,
            OrbitMetadataUserDecisions.TmdbLink expectedLink, Set<Long> providerPositions,
            Consumer<Map<Long, String>> callback) {
        if (callback == null) return;
        if (!isEligibleTmdbEpisodeArtworkLink(seed, expectedLink)
                || profileId == null || providerId == null
                || providerPositions == null || providerPositions.isEmpty()) {
            mainHandler.post(() -> callback.accept(null));
            return;
        }
        final Set<Long> positions = Collections.unmodifiableSet(new HashSet<>(providerPositions));
        tmdbEpisodeArtworkRepository.cancelActiveCall();
        try {
            metadataEpisodeArtworkWorker.execute(() -> {
                Map<Long, String> result = null;
                if (isCurrentTmdbEpisodeArtworkLink(profileId, providerId, seed, expectedLink)) {
                    try {
                        Map<Long, String> refreshed = tmdbEpisodeArtworkRepository.load(
                                expectedLink.id, positions);
                        if (isCurrentTmdbEpisodeArtworkLink(profileId, providerId, seed, expectedLink)) {
                            Map<Long, String> cached = null;
                            boolean cacheReadFailed = false;
                            try {
                                cached = metadataCacheDatabase.readEpisodeArtwork(profileId,
                                        providerId, seed, expectedLink.id,
                                        System.currentTimeMillis());
                            } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
                                cacheReadFailed = true;
                                metadataCacheDatabase.recoverCorruptCache(this);
                            } catch (RuntimeException ignored) {
                                cacheReadFailed = true;
                            }
                            if (isCurrentTmdbEpisodeArtworkLink(profileId, providerId,
                                    seed, expectedLink)) {
                                if (cacheReadFailed) {
                                    // Display the fresh subset, but never persist it as a complete
                                    // snapshot when other cached seasons could not be read.
                                    result = refreshed == null ? null
                                            : Collections.unmodifiableMap(new HashMap<>(refreshed));
                                } else {
                                    HashMap<Long, String> merged = new HashMap<>();
                                    if (cached != null) merged.putAll(cached);
                                    for (Long position : positions) {
                                        if (position != null) merged.remove(position);
                                    }
                                    if (refreshed != null) merged.putAll(refreshed);
                                    metadataCacheDatabase.saveEpisodeArtwork(profileId, providerId,
                                            seed, expectedLink.id, merged, System.currentTimeMillis());
                                    result = Collections.unmodifiableMap(merged);
                                }
                            } else {
                                result = null;
                            }
                        } else {
                            result = null;
                        }
                    } catch (Exception | LinkageError ignored) {
                        result = null;
                    }
                }
                final Map<Long, String> delivered = isCurrentTmdbEpisodeArtworkLink(
                        profileId, providerId, seed, expectedLink) ? result : null;
                mainHandler.post(() -> callback.accept(delivered));
            });
        } catch (RuntimeException rejected) { mainHandler.post(() -> callback.accept(null)); }
    }

    /** Stops the active Retrofit season-details call when the title page is replaced or closed. */
    public void cancelTmdbEpisodeArtworkNetwork() {
        tmdbEpisodeArtworkRepository.cancelActiveCall();
    }

    private static boolean isEligibleTmdbEpisodeArtworkLink(
            com.auras.orbit.providers.MediaItem seed,
            OrbitMetadataUserDecisions.TmdbLink link) {
        return seed != null && seed.kind == com.auras.orbit.providers.MediaKind.SERIES
                && link != null && !link.rejected && link.id > 0
                && "SERIES".equals(link.kind);
    }

    private boolean isCurrentTmdbEpisodeArtworkLink(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed,
            OrbitMetadataUserDecisions.TmdbLink expected) {
        if (profileId == null || !profileId.equals(getActiveProfileId())
                || cs3PluginRuntime == null
                || !profileId.equals(cs3PluginRuntime.getActiveProfileId())
                || seed == null || metadataUserDecisions == null) return false;
        try {
            OrbitMetadataUserDecisions.TmdbLink current = metadataUserDecisions.readTmdbLink(
                    profileId, providerId, seed.stableId, seed.detailUrl, seed.kind.name());
            return current != null && expected != null && current.id == expected.id
                    && current.revision == expected.revision
                    && current.rejected == expected.rejected
                    && current.kind.equals(expected.kind)
                    && !current.rejected && "SERIES".equals(current.kind);
        } catch (RuntimeException unavailable) { return false; }
    }

    /**
     * Loads trailer metadata only after Watch trailer is tapped. An accepted explicit link wins;
     * absent or unusable links may use the loaded details item's typed IMDb ID. Rejected saved
     * links block both sources and are never replaced by an inferred user decision.
     */
    public Future<?> loadProviderTrailerVideos(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed, String loadedImdbId,
            OrbitMetadataUserDecisions.TmdbLink expectedDecision,
            Consumer<List<TmdbTrailerVideo>> callback) {
        if (callback == null) return null;
        if (!isEligibleProviderTrailerIdentity(seed, loadedImdbId, expectedDecision)
                || profileId == null || providerId == null || providerId.trim().isEmpty()) {
            mainHandler.post(() -> callback.accept(null));
            return null;
        }
        try {
            return metadataTrailerWorker.submit(() -> {
                List<TmdbTrailerVideo> result = null;
                if (isCurrentProviderTrailerDecision(profileId, providerId, seed,
                        expectedDecision)) {
                    try {
                        if (expectedDecision != null && expectedDecision.rejected) {
                            result = Collections.emptyList();
                        } else if (isEligibleTmdbTrailerLink(seed, expectedDecision)) {
                            result = tmdbTrailerRepository.load(
                                    expectedDecision.id, expectedDecision.kind);
                        } else if (isValidProviderImdbId(loadedImdbId)) {
                            result = tmdbTrailerRepository.loadFromImdbId(
                                    loadedImdbId, seed.kind.name());
                        } else {
                            result = Collections.emptyList();
                        }
                    } catch (Exception | LinkageError ignored) {
                        result = Collections.emptyList();
                    }
                    if (!isCurrentProviderTrailerDecision(profileId, providerId, seed,
                            expectedDecision)) result = null;
                }
                if (Thread.currentThread().isInterrupted()) return;
                List<TmdbTrailerVideo> delivered = result;
                mainHandler.post(() -> callback.accept(delivered));
            });
        } catch (RuntimeException rejected) {
            mainHandler.post(() -> callback.accept(null));
            return null;
        }
    }

    private static boolean isEligibleProviderTrailerIdentity(
            com.auras.orbit.providers.MediaItem seed, String imdbId,
            OrbitMetadataUserDecisions.TmdbLink decision) {
        if (seed == null || (seed.kind != com.auras.orbit.providers.MediaKind.MOVIE
                && seed.kind != com.auras.orbit.providers.MediaKind.SERIES)) return false;
        return decision != null && decision.rejected
                || isEligibleTmdbTrailerLink(seed, decision) || isValidProviderImdbId(imdbId);
    }

    private static boolean isValidProviderImdbId(String imdbId) {
        return imdbId != null && imdbId.matches("tt[0-9]{7,8}");
    }

    private boolean isCurrentProviderTrailerDecision(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed,
            OrbitMetadataUserDecisions.TmdbLink expected) {
        if (profileId == null || !profileId.equals(getActiveProfileId())
                || cs3PluginRuntime == null
                || !profileId.equals(cs3PluginRuntime.getActiveProfileId())
                || seed == null || metadataUserDecisions == null) return false;
        try {
            OrbitMetadataUserDecisions.TmdbLink current = metadataUserDecisions.readTmdbLink(
                    profileId, providerId, seed.stableId, seed.detailUrl, seed.kind.name());
            if (current == null) return expected == null;
            return expected != null && current.id == expected.id
                    && current.revision == expected.revision
                    && current.rejected == expected.rejected
                    && current.kind.equals(expected.kind);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean isEligibleTmdbTrailerLink(
            com.auras.orbit.providers.MediaItem seed,
            OrbitMetadataUserDecisions.TmdbLink link) {
        return seed != null && (seed.kind == com.auras.orbit.providers.MediaKind.MOVIE
                || seed.kind == com.auras.orbit.providers.MediaKind.SERIES)
                && link != null && !link.rejected && link.id > 0
                && seed.kind.name().equals(link.kind);
    }

    /** Stops the active TMDB call belonging to Orbit's trailer worker only. */
    public void cancelTmdbTrailerNetwork() {
        tmdbTrailerRepository.cancelActiveResolution();
    }

    public void updateUserTmdbLink(String profileId, String providerId,
            com.auras.orbit.providers.MediaItem seed, Integer tmdbId,
            boolean reject, Consumer<Boolean> callback) {
        if (seed == null || profileId == null || providerId == null) {
            if (callback != null) mainHandler.post(() -> callback.accept(false));
            return;
        }
        try {
            metadataWorker.executeDecision(() -> {
                boolean saved = false;
                try {
                    if (tmdbId == null) metadataUserDecisions.clearTmdbLink(profileId,
                            providerId, seed.stableId, seed.detailUrl, seed.kind.name());
                    else metadataUserDecisions.putTmdbLink(profileId, providerId, seed.stableId,
                            seed.detailUrl, seed.kind.name(), tmdbId, reject, System.currentTimeMillis());
                    saved = true;
                } catch (RuntimeException ignored) { /* Notify caller. */ }
                final boolean result = saved;
                if (callback != null) mainHandler.post(() -> callback.accept(result));
            });
        } catch (RuntimeException rejected) {
            if (callback != null) mainHandler.post(() -> callback.accept(false));
        }
    }

    public MetadataFieldPolicy.Mode getMetadataMode(String profileId) {
        if (profileId == null) return MetadataFieldPolicy.Mode.INTELLIGENT_HYBRID;
        String key = "metadata_mode:" + OrbitMetadataCacheDatabase.sourceKey(profileId, "", "", "");
        String value = getSharedPreferences("orbit_metadata_modes_v1", MODE_PRIVATE)
                .getString(key, MetadataFieldPolicy.Mode.INTELLIGENT_HYBRID.name());
        try { return MetadataFieldPolicy.Mode.valueOf(value); }
        catch (RuntimeException ignored) { return MetadataFieldPolicy.Mode.INTELLIGENT_HYBRID; }
    }

    public void setMetadataMode(String profileId, MetadataFieldPolicy.Mode mode) {
        if (profileId == null || mode == null) throw new IllegalArgumentException("Profile and mode required");
        String key = "metadata_mode:" + OrbitMetadataCacheDatabase.sourceKey(profileId, "", "", "");
        if (!getSharedPreferences("orbit_metadata_modes_v1", MODE_PRIVATE)
                .edit().putString(key, mode.name()).commit())
            throw new IllegalStateException("Could not save metadata display mode");
    }

    public LocalProfileStore getLocalProfileStore() {
        requireArchiveRecovery();
        return localProfileStore;
    }

    public ProviderSelectionStore getProviderSelectionStore() {
        return providerSelectionStore;
    }

    public CloudStreamExtensionManager getCloudStreamExtensionManager() {
        return cloudStreamExtensionManager;
    }

    public CS3PluginRuntime getCS3PluginRuntime() {
        return cs3PluginRuntime;
    }

    public ExtensionOperationController getExtensionOperationController() {
        return extensionOperationController;
    }

    public LocalLibraryStore getLocalLibraryStore() {
        requireArchiveRecovery();
        return localLibraryStore;
    }

    public OrbitLibraryArchiveService getLibraryArchiveService() {
        requireArchiveRecovery();
        return libraryArchiveService;
    }

    private void requireArchiveRecovery() {
        if (archiveRecoveryFailure != null || LocalProfileStore.isArchiveRecoveryBlocked()) {
            throw new IllegalStateException("Orbit could not recover the library import. Restart the app to retry.",
                    archiveRecoveryFailure == null ? null : new IllegalStateException(archiveRecoveryFailure));
        }
    }

    public ExecutorService getLibraryArchiveExecutor() {
        return libraryArchiveExecutor;
    }

    public JellyfinClient getJellyfinClient() {
        return jellyfinClient;
    }

    public JellyfinCredentialStore getJellyfinCredentialStore() {
        return jellyfinCredentialStore;
    }

    public ExecutorService getJellyfinUiExecutor() {
        return jellyfinUiExecutor;
    }

    public ExecutorService getJellyfinArtworkExecutor() {
        return jellyfinArtworkExecutor;
    }

    public DownloadQueueManager getDownloadQueueManager() {
        return downloadQueueManager;
    }

    public TmdbTitleMetadataRepository getTmdbTitleMetadataRepository() {
        return tmdbTitleMetadataRepository;
    }

    public ProviderOperationCoordinator getProviderOperationCoordinator() {
        return providerOperationCoordinator;
    }

    public Cs3ProviderRegistry getCs3ProviderRegistry() {
        return cs3ProviderRegistry;
    }

    /** Returns the ordered CS3 providers only for the fully reconciled active profile. */
    public List<MediaProvider> getMediaProvidersForProfile(String profileId) {
        requireArchiveRecovery();
        return cs3ProviderRegistry == null ? Collections.emptyList()
                : cs3ProviderRegistry.getProviders(profileId);
    }

    public ExecutorService getDownloadActionExecutor() {
        return downloadActionExecutor;
    }

    public ExecutorService getExtensionExecutor() {
        return extensionExecutor;
    }

    /** Queues the test-only one-shot canary on the serialized extension worker. */
    public Future<CS3PluginRuntime.CanaryResult> enqueueDebugStreamPlayV694Canary() {
        if (!BuildConfig.CS3_CANARY_BUILD
                || (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            throw new UnsupportedOperationException(
                    "StreamPlay v694 canary loads are available only in the isolated debuggable canary build.");
        }
        final String activeProfileId;
        synchronized (profileReconcileLock) {
            if (streamPlayCanaryInProgress || requestedPluginProfileId != null) {
                throw new IllegalStateException("A profile reconciliation or StreamPlay canary is already in progress.");
            }
            if (cs3PluginRuntime == null || !cs3PluginRuntime.hasFreshStreamPlayV694CanaryAuthorization()) {
                throw new IllegalStateException("A new unique StreamPlay v694 authorization marker is required.");
            }
            if (extensionOperationController == null || extensionOperationController.getSnapshot().isRunning()) {
                throw new IllegalStateException("The extension worker is busy; the StreamPlay canary was not queued.");
            }
            if (cloudStreamExtensionManager == null
                    || !cloudStreamExtensionManager.isStorageRecoveryReady()) {
                throw new IllegalStateException(
                        "The StreamPlay canary is blocked until CS3 package storage recovery completes.");
            }
            if (localProfileStore == null) {
                throw new IllegalStateException("Orbit profile state is unavailable for the StreamPlay canary.");
            }
            LocalProfileStore.Profile activeProfile = localProfileStore.getActiveProfile();
            if (activeProfile == null) {
                throw new IllegalStateException("The StreamPlay canary requires a resolved active profile.");
            }
            activeProfileId = activeProfile.id;
            if (cloudStreamExtensionManager.isEnabledForProfile(
                    activeProfileId, CS3PluginRuntime.STREAMPLAY_V694_CANARY_PLUGIN_ID)) {
                throw new IllegalStateException(
                        "The active profile has a StreamPlay grant; the canary was not started.");
            }
            if (!cs3PluginRuntime.armStreamPlayV694DebugCanaryOnce()) {
                throw new IllegalStateException("The new unique StreamPlay v694 authorization marker is unavailable.");
            }
            streamPlayCanaryInProgress = true;
        }

        FutureTask<CS3PluginRuntime.CanaryResult> task = new FutureTask<>(() -> {
            CS3PluginRuntime.CanaryResult result = null;
            try {
                result = cs3PluginRuntime.runStreamPlayV694DebugCanary(
                        cloudStreamExtensionManager.getInstalledPlugin(
                                CS3PluginRuntime.STREAMPLAY_V694_CANARY_PLUGIN_ID),
                        activeProfileId);
                return result;
            } finally {
                if (result != null && result.cleanupComplete) {
                    synchronized (profileReconcileLock) { streamPlayCanaryInProgress = false; }
                }
            }
        });
        try {
            extensionExecutor.execute(task);
        } catch (RuntimeException rejected) {
            cs3PluginRuntime.disarmUnscheduledStreamPlayV694DebugCanary();
            synchronized (profileReconcileLock) { streamPlayCanaryInProgress = false; }
            throw rejected;
        }
        return task;
    }
    /** Reconcile exactly one installed-plugin set after the user confirms a profile. */
    public void reconcilePluginsForProfile(String profileId) {
        reconcilePluginsForProfile(profileId, null);
    }

    /**
     * Reconciles before the caller commits its selected profile. Callback delivery
     * occurs on the main thread and reports whether the requested plugin set is live.
     */
    public void reconcilePluginsForProfile(String profileId, PluginProfileReconcileCallback callback) {
        requireArchiveRecovery();
        if (profileId == null || profileId.isEmpty()) {
            dispatchProfileReconcileCallback(callback, false,
                    Collections.singletonList("A profile must be selected before plugin reconciliation."));
            return;
        }
        boolean start = false;
        synchronized (profileReconcileLock) {
            if (streamPlayCanaryInProgress) {
                if (callback != null) dispatchProfileReconcileCallback(callback, false,
                        Collections.singletonList("Profile reconciliation is blocked while the StreamPlay canary runs."));
                return;
            }
            if (profileId.equals(requestedPluginProfileId)) {
                if (callback != null) {
                    if (profileReconcileCompleting) {
                        boolean success = lastProfileReconcileSucceeded;
                        List<String> failures = lastProfileReconcileFailures;
                        mainHandler.post(() -> callback.onComplete(success, failures));
                    } else profileReconcileCallbacks.add(callback);
                }
                return;
            }
            if (requestedPluginProfileId != null) {
                LocalProfileStore.Profile active = localProfileStore.getActiveProfile();
                if (active != null && profileId.equals(active.id)) {
                    deferredPluginProfileId = profileId;
                }
                if (callback != null) dispatchProfileReconcileCallback(callback, false,
                        Collections.singletonList("Another profile change is still reconciling. Please retry after it finishes."));
                return;
            }
            if (profileId.equals(reconciledPluginProfileId)
                    && profileId.equals(cs3PluginRuntime.getActiveProfileId())
                    && !cs3PluginRuntime.hasPendingPluginProfileReconcile()
                    && lastProfileReconcileSucceeded
                    && cs3ProviderRegistry != null
                    && !cs3ProviderRegistry.isProfileReconcileInProgress()) {
                dispatchProfileReconcileCallback(callback, true, Collections.emptyList());
                return;
            }
            requestedPluginProfileId = profileId;
            profileReconcileCallbacks.clear();
            if (callback != null) profileReconcileCallbacks.add(callback);
            start = true;
        }
        if (!start) return;
        if (cs3ProviderRegistry != null) cs3ProviderRegistry.onProfileReconcileStarted();
        try {
            extensionExecutor.execute(() -> {
                try {
                    if (cs3ProviderRegistry == null
                            || !cs3ProviderRegistry.awaitAllProviderWorkQuiesced(
                                    PROFILE_PROVIDER_QUIESCE_TIMEOUT_MS)) {
                        finishProfileReconcile(profileId, false,
                                Collections.singletonList("Provider calls did not quiesce within 15 seconds; plugin profile reconciliation was skipped. Retry after the active provider call returns."));
                        return;
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    finishProfileReconcile(profileId, false,
                            Collections.singletonList("Provider call quiescence was interrupted; plugin profile reconciliation was skipped. Retry."));
                    return;
                }
                List<String> failures;
                try {
                    failures = cs3PluginRuntime.reconcileProfileForOrbitApplication(
                            profileId, cloudStreamExtensionManager);
                } catch (Throwable error) {
                    String message = error.getMessage();
                    if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
                    failures = Collections.singletonList("Plugin profile reconciliation failed: " + message);
                }
                boolean succeeded = failures.isEmpty() && profileId.equals(cs3PluginRuntime.getActiveProfileId());
                finishProfileReconcile(profileId, succeeded, failures);
            });
        } catch (RuntimeException error) {
            String message = error.getMessage();
            if (message == null || message.trim().isEmpty()) message = error.getClass().getSimpleName();
            finishProfileReconcile(profileId, false,
                    Collections.singletonList("Orbit could not schedule plugin reconciliation: " + message));
        }
    }

    private void finishProfileReconcile(String profileId, boolean succeeded, List<String> failures) {
        List<String> immutableFailures = Collections.unmodifiableList(new ArrayList<>(failures));
        mainHandler.post(() -> {
            List<PluginProfileReconcileCallback> callbacks;
            synchronized (profileReconcileLock) {
                if (!profileId.equals(requestedPluginProfileId)) return;
                profileReconcileCompleting = true;
                lastProfileReconcileSucceeded = succeeded;
                lastProfileReconcileFailures = immutableFailures;
                if (succeeded) reconciledPluginProfileId = profileId;
                callbacks = new ArrayList<>(profileReconcileCallbacks);
                profileReconcileCallbacks.clear();
            }
            // The runtime attempt either completed or was skipped before changing runtime state.
            // In both cases the same active plugin set is safe for provider calls again.
            if (cs3ProviderRegistry != null) {
                cs3ProviderRegistry.onProfileReconcileFinished();
            }
            try {
                for (PluginProfileReconcileCallback callback : callbacks) {
                    try { callback.onComplete(succeeded, immutableFailures); }
                    catch (Throwable ignored) { }
                }
            } finally {
                String deferredProfile = null;
                synchronized (profileReconcileLock) {
                    if (profileId.equals(requestedPluginProfileId)) requestedPluginProfileId = null;
                    profileReconcileCompleting = false;
                    LocalProfileStore.Profile active = localProfileStore.getActiveProfile();
                    if (deferredPluginProfileId != null && active != null
                            && deferredPluginProfileId.equals(active.id)) {
                        deferredProfile = deferredPluginProfileId;
                    }
                    deferredPluginProfileId = null;
                }
                if (deferredProfile != null) {
                    String retryProfile = deferredProfile;
                    mainHandler.post(() -> reconcilePluginsForProfile(retryProfile));
                }
            }
        });
    }

    /** Returns the active Orbit profile only after it resolves to a valid stored profile. */
    public String getActiveProfileId() {
        LocalProfileStore store = localProfileStore;
        if (store == null) return null;
        try {
            LocalProfileStore.Profile active = store.getActiveProfile();
            return active == null ? null : active.id;
        } catch (RuntimeException unavailableProfileState) {
            return null;
        }
    }

    private void dispatchProfileReconcileCallback(PluginProfileReconcileCallback callback,
                                                  boolean succeeded, List<String> failures) {
        if (callback != null) mainHandler.post(() -> callback.onComplete(succeeded, failures));
    }

    public interface PluginProfileReconcileCallback {
        void onComplete(boolean succeeded, List<String> failures);
    }

    @Override
    public void onTerminate() {
        if (providerOperationCoordinator != null) providerOperationCoordinator.close();
        extensionExecutor.shutdownNow();
        metadataWorker.shutdownNow();
        metadataCatalogWorker.shutdownNow();
        metadataTrailerWorker.shutdownNow();
        tmdbEpisodeArtworkRepository.cancelActiveCall();
        metadataEpisodeArtworkWorker.shutdownNow();
        if (metadataCacheDatabase != null) metadataCacheDatabase.close();
        if (metadataUserDecisions != null) metadataUserDecisions.close();
        libraryArchiveExecutor.shutdownNow();
        jellyfinUiExecutor.shutdownNow();
        jellyfinArtworkExecutor.shutdownNow();
        downloadActionExecutor.shutdownNow();
        super.onTerminate();
    }
}
