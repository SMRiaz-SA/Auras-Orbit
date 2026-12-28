package com.auras.orbit.providers;

import java.lang.ref.WeakReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import com.auras.orbit.performance.OrbitStartupDiagnostics;

/** Bounded worker pool for independent provider calls. Snapshots always retain caller source order. */
public final class ProviderOperationCoordinator implements AutoCloseable {
    /** Bound aggregate provider fan-out before allocating or iterating caller collections. */
    public static final int MAX_PROVIDERS_PER_BATCH = 256;
    private final DetailsRequestSingleFlight<MediaItem> detailsSingleFlight = new DetailsRequestSingleFlight<>();
    private final PlaybackLinkCache playbackLinks = new PlaybackLinkCache();
    private final PlaybackIdentityVerificationCache identityVerification = new PlaybackIdentityVerificationCache();
    private final VerifiedPlaybackReferenceCache verifiedReferences = new VerifiedPlaybackReferenceCache(
            (owner, operation) -> invokeProvider(owner.owningPluginId(), operation));
    private final MetaSessionHomeCache metaHomeCache = new MetaSessionHomeCache();
    private final boolean metaSessionEnabled;
    private final boolean metaPredictiveEnabled;
    public void clearMetaHomeSessionCache() { metaHomeCache.clear(); }
    public PlaybackLinkCache playbackLinkCache() { return playbackLinks; }

    public ProviderOutcome<ProviderLinkResult> cachedPlaybackOutcome(MediaProvider provider,
            String profile, String payload, boolean completeOnly) {
        if (closed) return null;
        synchronized (providerCallMonitor) {
            if (!providerCallAdmissionOpen || blockedPluginCalls.contains(provider.owningPluginId())) return null;
        }
        ProviderLinkResult value = playbackLinks.get(provider, profile, payload,
                playbackClock.getAsLong(), completeOnly);
        return value == null ? null : new ProviderOutcome<>(provider.descriptor(), 0, 0,
                value.resolved ? ProviderOutcome.Status.SUCCESS : ProviderOutcome.Status.LOADING,
                value, "");
    }

    private final java.util.function.LongSupplier playbackClock;
    private final ExecutorService workers;
    private final ExecutorService discoveryPreparation;
    private final ThreadPoolExecutor discoveryVerification;
    private final PlaybackExtractionFlights extractionFlights;
    private final ScheduledExecutorService timer;
    /** Registration/close handshake prevents callbacks from running before tracking begins. */
    private final Object batchRegistrationLock = new Object();
    private final Object providerCallMonitor = new Object();
    private int activeProviderCalls;
    private final Map<String, Integer> activeProviderCallsByPlugin = new HashMap<>();
    private final Set<String> blockedPluginCalls = new HashSet<>();
    private boolean providerCallAdmissionOpen = true;
    /** Weak ownership: completed batches may be collected when their UI owner releases them. */
    private final Set<WeakReference<ProviderBatch<?>>> batches = Collections.newSetFromMap(
            new ConcurrentHashMap<WeakReference<ProviderBatch<?>>, Boolean>());
    private final ReferenceQueue<ProviderBatch<?>> expiredBatches = new ReferenceQueue<>();
    private final Set<ProviderResource> providerResources = Collections.newSetFromMap(
            new ConcurrentHashMap<ProviderResource, Boolean>());
    /** Candidate hooks are weakly owned until playback/download takes ownership of a link. */
    private final Set<WeakReference<ProviderResource>> candidateProviderResources =
            Collections.newSetFromMap(new ConcurrentHashMap<WeakReference<ProviderResource>, Boolean>());
    private volatile boolean closed;

    public ProviderOperationCoordinator(int maxConcurrentProviders) {
        this(maxConcurrentProviders, false);
    }

    public ProviderOperationCoordinator(int maxConcurrentProviders, boolean metaPriorityEnabled) {
        this(maxConcurrentProviders, metaPriorityEnabled, false);
    }

    public ProviderOperationCoordinator(int maxConcurrentProviders, boolean metaPriorityEnabled,
                                        boolean metaPredictiveEnabled) {
        this(maxConcurrentProviders,metaPriorityEnabled,metaPredictiveEnabled,android.os.SystemClock::elapsedRealtime);
    }

    ProviderOperationCoordinator(int maxConcurrentProviders,boolean metaPriorityEnabled,
            boolean metaPredictiveEnabled,java.util.function.LongSupplier playbackClock){
        this.playbackClock=java.util.Objects.requireNonNull(playbackClock);
        this.metaSessionEnabled = metaPriorityEnabled;
        this.metaPredictiveEnabled = metaPredictiveEnabled;
        if (maxConcurrentProviders < 1 || maxConcurrentProviders > 64) {
            throw new IllegalArgumentException("maxConcurrentProviders must be between 1 and 64");
        }
        // A stalled provider must not create an unbounded heap of queued requests. Reject
        // overflow promptly; the affected batch can be retried after capacity returns.
        int maxQueuedCalls = Math.min(512, Math.max(32, maxConcurrentProviders * 32));
        final MetaProviderQueue priorityQueue = metaPriorityEnabled
                ? new MetaProviderQueue(maxQueuedCalls, metaPredictiveEnabled
                        ? Math.max(1, maxConcurrentProviders - 1) : Integer.MAX_VALUE) : null;
        ThreadPoolExecutor pool = new ThreadPoolExecutor(maxConcurrentProviders, maxConcurrentProviders,
                0L, TimeUnit.MILLISECONDS, priorityQueue != null
                        ? priorityQueue : new LinkedBlockingQueue<Runnable>(maxQueuedCalls),
                namedFactory("orbit-provider"), new ThreadPoolExecutor.AbortPolicy()) {
            @Override protected void afterExecute(Runnable task, Throwable failure) {
                try {
                    if (priorityQueue != null) priorityQueue.completed(task);
                } finally { super.afterExecute(task, failure); }
            }
        };
        this.workers = pool;
        int preparationThreads=Math.max(1,Math.min(2,maxConcurrentProviders-1));
        discoveryPreparation=new ThreadPoolExecutor(preparationThreads,preparationThreads,0L,
                TimeUnit.MILLISECONDS,new LinkedBlockingQueue<Runnable>(maxQueuedCalls),
                namedFactory("orbit-playback-prepare"),new ThreadPoolExecutor.AbortPolicy());
        discoveryVerification = new ThreadPoolExecutor(preparationThreads, preparationThreads,
                0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>(maxQueuedCalls),
                namedFactory("orbit-playback-evidence"), new ThreadPoolExecutor.AbortPolicy());
        extractionFlights = new PlaybackExtractionFlights(new ThreadPoolExecutor(
                Math.max(1, Math.min(4, maxConcurrentProviders)), Math.max(1, Math.min(4, maxConcurrentProviders)),
                0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>(32),
                namedFactory("orbit-shared-extraction"), new ThreadPoolExecutor.AbortPolicy()));
        if (metaPredictiveEnabled) pool.prestartAllCoreThreads();
        java.util.concurrent.ScheduledThreadPoolExecutor scheduler =
                new java.util.concurrent.ScheduledThreadPoolExecutor(1, namedFactory("orbit-provider-timeout"));
        // Removing cancelled timeouts is essential during fast typing / profile transitions.
        scheduler.setRemoveOnCancelPolicy(true);
        this.timer = scheduler;
    }

    public ProviderBatch<List<AttributedHomeSection>> loadHome(
            List<MediaProvider> orderedProviders, HomeRequest request, long timeoutMs,
            ProviderBatch.Listener<List<AttributedHomeSection>> listener) {
        if (request == null) throw new IllegalArgumentException("home request is required");
        ensureOpen();
        final List<MediaProvider> providerOrder = copyProviderOrder(orderedProviders);
        ProviderBatch<List<AttributedHomeSection>> batch = new ProviderBatch<>(providerOrder,
                workers, timer, timeoutMs, provider -> {
                    if (!provider.descriptor().homeFeed) {
                        throw new UnsupportedOperationException("Provider does not offer a Home feed");
                    }
                    List<HomeSection> sections = invokeProvider(provider.owningPluginId(),
                            () -> provider.loadHome(request));
                    if (sections == null) throw new IllegalStateException("Provider returned no Home response");
                    return ProviderResultBudget.home(provider.descriptor(),
                            sourceOrderOf(providerOrder, provider), sections);
                }, listener, this::removeBatch);
        return registerAndStart(batch.withMetaPriority(metaPredictiveEnabled ? (request.speculative ? 2 : 0) : (request.isSectionRequest() ? 2 : 1)));
    }

    /** Home page-aware path; the legacy loadHome() API remains available to existing callers. */
    public ProviderBatch<AttributedHomePage> loadHomePages(
            List<MediaProvider> orderedProviders, HomeRequest request, long timeoutMs,
            ProviderBatch.Listener<AttributedHomePage> listener) {
        if (request == null) throw new IllegalArgumentException("home request is required");
        ensureOpen();
        final List<MediaProvider> providerOrder = copyProviderOrder(orderedProviders);
        ProviderBatch<AttributedHomePage> batch = new ProviderBatch<>(providerOrder,
                workers, timer, timeoutMs, provider -> {
                    if (!provider.descriptor().homeFeed) {
                        throw new UnsupportedOperationException("Provider does not offer a Home feed");
                    }
                    HomePage page;
                    try (OrbitStartupDiagnostics.Section ignored = OrbitStartupDiagnostics
                            .beginSection(OrbitStartupDiagnostics.SectionStage.HOME_PROVIDER_PAGE_CALL)) {
                        long started = System.nanoTime();
                        page = invokeProvider(provider.owningPluginId(),
                                () -> metaHomePage(provider, request));
                        if (metaPredictiveEnabled) android.util.Log.d("MetaProviderTiming",
                                "homeCallMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                                        + " speculative=" + request.speculative);
                    }
                    if (page == null) throw new IllegalStateException("Provider returned no Home response");
                    return ProviderResultBudget.homePage(provider.descriptor(),
                            sourceOrderOf(providerOrder, provider), page);
                }, listener, this::removeBatch);
        return registerAndStart(batch.withMetaPriority(metaPredictiveEnabled ? (request.speculative ? 2 : 0) : (request.isProviderContinuationRequest() ? 2 : 1)));
    }

    private HomePage metaHomePage(MediaProvider provider, HomeRequest request) throws Exception {
        if (!metaSessionEnabled || !(provider instanceof Cs3MediaProviderAdapter)
                || request.isSectionRequest() || request.isProviderContinuationRequest()
                || request.page != 1 || !request.cursor.isEmpty() || !request.mediaKinds.isEmpty()) {
            return provider.loadHomePage(request);
        }
        Cs3MediaProviderAdapter adapter = (Cs3MediaProviderAdapter) provider;
        Object key = adapter.sessionHomeCacheKey();
        if (!adapter.isRegistrationCurrent()) throw new CancellationException("Home registration expired");
        long generation = metaHomeCache.generation();
        HomePage cached = request.allowSessionHomeCache
                ? metaHomeCache.read(key, android.os.SystemClock.elapsedRealtime()) : null;
        if (cached != null && adapter.isRegistrationCurrent()) {
            android.util.Log.d("MetaHomeCache", "session hit");
            return cached;
        }
        HomePage page = provider.loadHomePage(request);
        if (adapter.isRegistrationCurrent() && !Thread.currentThread().isInterrupted()) {
            metaHomeCache.write(key, page, android.os.SystemClock.elapsedRealtime(), generation);
        }
        return page;
    }

    public ProviderBatch<List<AttributedSearchHit>> search(
            List<MediaProvider> orderedProviders, SearchRequest request, long timeoutMs,
            ProviderBatch.Listener<List<AttributedSearchHit>> listener) {
        if (request == null) throw new IllegalArgumentException("search request is required");
        ensureOpen();
        final List<MediaProvider> providerOrder = copyProviderOrder(orderedProviders);
        ProviderBatch<List<AttributedSearchHit>> batch = new ProviderBatch<>(providerOrder,
                workers, timer, timeoutMs, provider -> {
                    if (!provider.descriptor().titleSearch) {
                        throw new UnsupportedOperationException("Provider does not offer title search");
                    }
                    List<MediaItem> items = invokeProvider(provider.owningPluginId(),
                            () -> provider.search(request));
                    if (items == null) throw new IllegalStateException("Provider returned no search response");
                    return ProviderResultBudget.search(provider.descriptor(), items, request.type);
                }, listener, this::removeBatch);
        return registerAndStart(batch);
    }

    /** Provider-scoped Home quick search, separate from paginated universal title search. */
    public ProviderBatch<List<AttributedSearchHit>> quickSearch(
            List<MediaProvider> orderedProviders, SearchRequest request, long timeoutMs,
            ProviderBatch.Listener<List<AttributedSearchHit>> listener) {
        if (request == null) throw new IllegalArgumentException("quick-search request is required");
        if (request.page != 1) throw new IllegalArgumentException("quick search does not accept a page after 1");
        ensureOpen();
        final List<MediaProvider> providerOrder = copyProviderOrder(orderedProviders);
        ProviderBatch<List<AttributedSearchHit>> batch = new ProviderBatch<>(providerOrder,
                workers, timer, timeoutMs, provider -> {
                    if (!provider.descriptor().quickSearch) {
                        throw new UnsupportedOperationException("Provider does not offer Home quick search");
                    }
                    List<MediaItem> items = invokeProvider(provider.owningPluginId(),
                            () -> provider.quickSearch(request));
                    if (items == null) throw new IllegalStateException("Provider returned no quick-search response");
                    return ProviderResultBudget.search(provider.descriptor(), items, request.type);
                }, listener, this::removeBatch);
        return registerAndStart(batch);
    }

    /** Loads details from one provider while retaining its identity in the batch outcome. */
    public ProviderBatch<MediaItem> loadDetails(
            MediaProvider provider, String providerItemId, long timeoutMs,
            ProviderBatch.Listener<MediaItem> listener) {
        return loadDetailsInternal(provider, providerItemId, timeoutMs, listener, 0);
    }

    public ProviderBatch<MediaItem> loadBackgroundDetails(
            MediaProvider provider, String providerItemId, long timeoutMs,
            ProviderBatch.Listener<MediaItem> listener) {
        return loadDetailsInternal(provider, providerItemId, timeoutMs, listener, 3);
    }

    private ProviderBatch<MediaItem> loadDetailsInternal(
            MediaProvider provider, String providerItemId, long timeoutMs,
            ProviderBatch.Listener<MediaItem> listener, int metaPriority) {
        if (provider == null || provider.descriptor() == null) {
            throw new IllegalArgumentException("provider and descriptor are required");
        }
        if (providerItemId == null || providerItemId.trim().isEmpty()) {
            throw new IllegalArgumentException("provider item id is required");
        }
        final String selectedItemId = providerItemId.trim();
        ensureOpen();
        final List<MediaProvider> providerOrder = copyProviderOrder(
                Collections.singletonList(provider));
        ProviderBatch<MediaItem> batch = new ProviderBatch<>(providerOrder,
                workers, timer, timeoutMs, selectedProvider -> {
                    if (!selectedProvider.descriptor().details) {
                        throw new UnsupportedOperationException(
                                "Provider does not offer title details");
                    }
                    MediaItem details = detailsSingleFlight.execute(selectedProvider,
                            selectedProvider.profileScopeId(), selectedItemId,
                            () -> invokeProvider(selectedProvider.owningPluginId(),
                                    () -> selectedProvider.loadDetails(selectedItemId)), timeoutMs);
                    if (details == null) {
                        throw new IllegalStateException("Provider returned no title details");
                    }
                    return details;
                }, listener, this::removeBatch);
        return registerAndStart(batch.withMetaPriority(metaPriority));
    }

    /** Bounded discovery of independently owned playback targets in the existing worker pool. */
    public ProviderBatch<UnifiedPlaybackDiscovery.OwnedResult> discoverPlaybackLinks(
            List<MediaProvider> orderedProviders, ResolvedProviderTarget original, String profile,
            PlaybackTargetIdentity identity, long timeoutMs,
            ProviderBatch.Listener<UnifiedPlaybackDiscovery.OwnedResult> listener) {
        return discoverPlaybackLinks(orderedProviders, original, profile, identity, null, timeoutMs, listener);
    }

    public ProviderBatch<UnifiedPlaybackDiscovery.OwnedResult> discoverPlaybackLinks(
            List<MediaProvider> orderedProviders, ResolvedProviderTarget original, String profile,
            PlaybackTargetIdentity identity, com.auras.orbit.metadata.TmdbTitleMetadataRepository metadata,
            long timeoutMs, ProviderBatch.Listener<UnifiedPlaybackDiscovery.OwnedResult> listener) {
        if (identity == null || profile == null || profile.isEmpty()) {
            throw new IllegalArgumentException("Playback identity and profile are required");
        }
        ensureOpen();
        final List<MediaProvider> requested = copyProviderOrder(orderedProviders);
        final List<MediaProvider> admitted = new ArrayList<>();
        final Set<String> ids = new HashSet<>();
        if (original != null) {
            boolean exactRegistration = false;
            for (MediaProvider provider : requested) {
                if (provider == original.provider) exactRegistration = true;
            }
            if (!profile.equals(original.profileId) || !original.isCurrent()
                    || !identity.originalProviderId.equals(original.provider.descriptor().id)
                    || !exactRegistration) {
                throw new IllegalArgumentException("Original provider registration expired");
            }
            admitted.add(original.provider);
            ids.add(original.provider.descriptor().id);
        }
        for (MediaProvider provider : requested) {
            if (!profile.equals(provider.profileScopeId()) || !provider.isRegistrationCurrent()
                    || !provider.descriptor().playback || !provider.descriptor().links
                    || provider.descriptor().id.equals(identity.originalProviderId)
                    || !ids.add(provider.descriptor().id)) continue;
            admitted.add(provider);
        }
        final SharedDiscoveryVerification<PlaybackTargetIdentity> verified =
                new SharedDiscoveryVerification<>(discoveryVerification, () -> {
                    long verificationStarted=System.nanoTime();
                    try {
                    PlaybackTargetIdentity evidence;
                    try { evidence=identityVerification.verify(profile, identity, metadata); }
                    catch (CancellationException cancelled) { throw cancelled; }
                    catch (java.io.IOException | RuntimeException unavailable) {
                        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                        return identity;
                    }
                    if(!evidence.verifiedCanonicalEpisode||!evidence.canonicalStremioVideoId.isEmpty())return evidence;
                    // Reuse at most two installed canonical metadata providers, including
                    // metadata-only origins. Do not synthesize a video ID from TMDB numbering.
                    int attempted=0;
                    for(MediaProvider candidate:requested){
                        if(Thread.currentThread().isInterrupted())throw new CancellationException();
                        if(!profile.equals(candidate.profileScopeId())||!candidate.isRegistrationCurrent()
                                ||!candidate.canSupplyCanonicalEpisodeEvidence(evidence))continue;
                        if(++attempted>2)break;
                        final PlaybackTargetIdentity lookup=evidence;
                        try{
                            MediaItem details=invokeProvider(candidate.owningPluginId(),
                                    ()->candidate.loadDetailsByExternalIdentity(lookup));
                            UnifiedPlaybackDiscovery.requireCurrent(candidate,profile);
                            evidence=evidence.withCanonicalDetails(details);
                            if(!evidence.canonicalStremioVideoId.isEmpty())break;
                        }catch(CancellationException cancelled){if(Thread.currentThread().isInterrupted())throw cancelled;}
                        catch(InterruptedException interrupted){
                            Thread.currentThread().interrupt();
                            throw new CancellationException();
                        }
                        catch(Exception unavailable){
                            if(Thread.currentThread().isInterrupted())throw new CancellationException();
                            /* Fail closed for this namespace. */
                        }
                    }
                    return evidence;
                    } finally { DiscoveryTiming.record(-1,0,"shared-verification",System.nanoTime()-verificationStarted); }
                });
        ProviderBatch.ProgressCall<UnifiedPlaybackDiscovery.OwnedResult> originalCall=(provider,progress)->
                extractOwnedLinks(provider,profile,original,progress);
        ProviderBatch<UnifiedPlaybackDiscovery.OwnedResult> batch = new ProviderBatch<>(
                admitted, workers, timer, timeoutMs, originalCall, listener, closedBatch -> {
                    verified.cancel();
                    removeBatch(closedBatch);
                });
        batch.withPreparation(discoveryPreparation,provider->original==null||provider!=original.provider,provider->{
            UnifiedPlaybackDiscovery.requireCurrent(provider,profile);
            PlaybackTargetIdentity evidence;
            try { evidence=metadata == null || identity.claimedImdbId.isEmpty() ? identity : verified.await(); }
            catch(java.util.concurrent.ExecutionException unavailable){
                Throwable cause = unavailable.getCause();
                if (Thread.currentThread().isInterrupted() || cause instanceof CancellationException
                        || cause instanceof InterruptedException) throw new CancellationException();
                if (cause instanceof Error) throw (Error) cause;
                evidence=identity;
            }
            UnifiedPlaybackDiscovery.requireCurrent(provider,profile);
            ResolvedProviderTarget target=verifiedReferences.resolve(provider,profile,evidence);
            if(target==null)throw new UnifiedPlaybackDiscovery.NoVerifiedMatch();
            return (owner,progress)->extractOwnedLinks(owner,profile,target,progress);
        });
        long sessionMs = timeoutMs;
        for (MediaProvider provider : admitted)
            sessionMs = Math.max(sessionMs, boundedLinkResolutionTimeoutMs(provider));
        return registerAndStart(batch.withDiscoveryDeadlines(60_000L, sessionMs + 60_000L)
                .withDiscoveryExpiry(verified::cancel));
    }

    private UnifiedPlaybackDiscovery.OwnedResult extractOwnedLinks(MediaProvider provider,String profile,
            ResolvedProviderTarget target,ProviderBatch.ProgressListener<UnifiedPlaybackDiscovery.OwnedResult> progress)
            throws Exception {
        {
            UnifiedPlaybackDiscovery.requireCurrent(provider,profile);
            String payload=target.payloadFor(provider);
            ProviderOutcome<ProviderLinkResult> cached=invokeProvider(provider.owningPluginId(),()->
                    target.permitsCacheReuse()?cachedPlaybackOutcome(provider,profile,payload,true):null);
            if(cached!=null){
                UnifiedPlaybackDiscovery.requireCurrent(provider,profile);
                return new UnifiedPlaybackDiscovery.OwnedResult(target,cached.value,true);
            }
            progress.onProgress(new UnifiedPlaybackDiscovery.OwnedResult(target,
                    new ProviderLinkResult(false,Collections.emptyList(),Collections.emptyList(),"")));
            ProviderLinkResult result=resolveProviderLinks(provider,payload,false,partial->{
                if(partial!=null&&target.isCurrent()&&!Thread.currentThread().isInterrupted())
                    progress.onProgress(new UnifiedPlaybackDiscovery.OwnedResult(target,partial));
            });
            UnifiedPlaybackDiscovery.requireCurrent(provider,profile);
            if(result!=null&&!result.resolved&&result.links.isEmpty())throw new UnifiedPlaybackDiscovery.NoPlayableLinks();
            return new UnifiedPlaybackDiscovery.OwnedResult(target,requireResolvedLinkResult(result));
        }
    }

    private ProviderLinkResult resolveProviderLinks(MediaProvider provider,String payload,boolean casting,
            MediaProvider.LinkProgressListener progress) throws Exception {
        // CS3 action contexts and verifier seeds are deliberately never shared across requests.
        // The built-in Stremio adapter returns immutable direct metadata, without those objects.
        if(provider.supportsSharedLinkExtraction()
                && provider.profileScopeId()!=null && provider.isRegistrationCurrent()) {
            return invokeProvider(provider.owningPluginId(),()->
                    extractionFlights.execute(provider,provider.profileScopeId(),payload,casting,
                        listener->invokeProvider(provider.owningPluginId(),
                                ()->provider.resolveLinks(payload,casting,listener)),progress));
        }
        return invokeProvider(provider.owningPluginId(),()->progress==null
                ?provider.resolveLinks(payload,casting):provider.resolveLinks(payload,casting,progress));
    }

    /** Resolves links for one provider item; callers decide separately whether to open playback. */
    public ProviderBatch<ProviderLinkResult> loadLinks(
            MediaProvider provider, String providerItemId, boolean isCasting, long timeoutMs,
            ProviderBatch.Listener<ProviderLinkResult> listener) {
        return loadLinks(provider, providerItemId, isCasting, timeoutMs, listener, false);
    }

    /** Resolves links and publishes each provider callback snapshot while the operation is loading. */
    public ProviderBatch<ProviderLinkResult> loadLinksProgressively(
            MediaProvider provider, String providerItemId, boolean isCasting, long timeoutMs,
            ProviderBatch.Listener<ProviderLinkResult> listener) {
        return loadLinks(provider, providerItemId, isCasting, timeoutMs, listener, true);
    }

    /** Resolves the exact provider payload carried by a title, publishing callback snapshots. */
    public ProviderBatch<ProviderLinkResult> loadLinksProgressively(
            MediaProvider provider, MediaItem item, boolean isCasting, long timeoutMs,
            ProviderBatch.Listener<ProviderLinkResult> listener) {
        if (item == null) throw new IllegalArgumentException("media item is required");
        if (item.providerData == null || item.providerData.trim().isEmpty()) {
            throw new UnsupportedOperationException(
                    "This item has no provider link-resolution payload");
        }
        return loadLinks(provider, item.providerData, isCasting, timeoutMs, listener, true);
    }

    /** Provider override bounded to CloudStream's five-second to eight-minute range. */
    public static long boundedLinkResolutionTimeoutMs(MediaProvider provider) {
        long requested = provider == null
                ? MediaProvider.DEFAULT_LINK_RESOLUTION_TIMEOUT_MS
                : provider.linkResolutionTimeoutMs();
        return Math.max(MediaProvider.MIN_LINK_RESOLUTION_TIMEOUT_MS,
                Math.min(MediaProvider.MAX_LINK_RESOLUTION_TIMEOUT_MS, requested));
    }

    private ProviderBatch<ProviderLinkResult> loadLinks(
            MediaProvider provider, String providerItemId, boolean isCasting, long timeoutMs,
            ProviderBatch.Listener<ProviderLinkResult> listener, boolean progressive) {
        if (provider == null || provider.descriptor() == null) {
            throw new IllegalArgumentException("provider and descriptor are required");
        }
        if (providerItemId == null || providerItemId.trim().isEmpty()) {
            throw new IllegalArgumentException("provider item id is required");
        }
        // Provider data is opaque. Validate that it contains content without rewriting it.
        final String selectedItemId = providerItemId;
        ensureOpen();
        final List<MediaProvider> providerOrder = copyProviderOrder(
                Collections.singletonList(provider));
        ProviderBatch<ProviderLinkResult> batch;
        if (progressive) {
            batch = new ProviderBatch<>(providerOrder, workers, timer, timeoutMs,
                    (providerRef, progress) -> {
                        if (!providerRef.descriptor().links) {
                            throw new UnsupportedOperationException(
                                    "Provider does not offer link resolution");
                        }
                        ProviderLinkResult result = resolveProviderLinks(providerRef,selectedItemId,isCasting,progress::onProgress);
                        return requireResolvedLinkResult(result);
                    }, listener, this::removeBatch);
        } else {
            batch = new ProviderBatch<>(providerOrder, workers, timer, timeoutMs, providerRef -> {
                    if (!providerRef.descriptor().links) {
                        throw new UnsupportedOperationException(
                                "Provider does not offer link resolution");
                    }
                    ProviderLinkResult result = resolveProviderLinks(providerRef,selectedItemId,isCasting,null);
                    return requireResolvedLinkResult(result);
                }, listener, this::removeBatch);
        }
        return registerAndStart(batch);
    }

    private static ProviderLinkResult requireResolvedLinkResult(ProviderLinkResult result) {
        if (result == null) {
            throw new IllegalStateException("Provider returned no link-resolution result");
        }
        if (!result.resolved) {
            throw new UnsupportedOperationException(result.diagnostic.isEmpty()
                    ? "Provider did not resolve any playable links" : result.diagnostic);
        }
        return result;
    }

    /** Resolves the opaque provider payload carried by a details result, without opening a link. */
    public ProviderBatch<ProviderLinkResult> loadLinks(
            MediaProvider provider, MediaItem item, boolean isCasting, long timeoutMs,
            ProviderBatch.Listener<ProviderLinkResult> listener) {
        if (item == null) throw new IllegalArgumentException("media item is required");
        if (item.providerData == null || item.providerData.trim().isEmpty()) {
            throw new UnsupportedOperationException(
                    "This item has no provider link-resolution payload");
        }
        return loadLinks(provider, item.providerData, isCasting, timeoutMs, listener, false);
    }

    /** Cancels every in-flight batch before a profile reconciliation changes the active source set. */
    public int cancelAll() {
        playbackLinks.clear(); verifiedReferences.clear(); identityVerification.clear();
        extractionFlights.cancelAll();
        metaHomeCache.clear();
        int cancelled = 0;
        for (ProviderBatch<?> batch : liveBatches()) {
            if (!batch.isComplete()) {
                batch.close();
                cancelled++;
            }
        }
        return cancelled;
    }

    /** Closes provider-call admission before cancelling batches for a profile transition. */
    public int pauseProviderCallsAndCancelAll() {
        synchronized (providerCallMonitor) {
            providerCallAdmissionOpen = false;
        }
        cancelProviderResources(null, null);
        return cancelAll();
    }

    /** Blocks one plugin before canceling every aggregate operation that includes it. */
    public int pausePluginProviderCallsAndCancel(String pluginId) {
        if (pluginId == null) return 0;
        synchronized (providerCallMonitor) {
            blockedPluginCalls.add(pluginId);
        }
        return cancelForPlugin(pluginId);
    }

    /** Waits until every admitted MediaProvider invocation has left its call boundary. */
    public boolean awaitProviderCallsQuiesced(long timeoutMs) throws InterruptedException {
        if (timeoutMs <= 0L) throw new IllegalArgumentException("provider-call wait must be positive");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        synchronized (providerCallMonitor) {
            while (activeProviderCalls > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) return false;
                TimeUnit.NANOSECONDS.timedWait(providerCallMonitor, remaining);
            }
            return true;
        }
    }

    /** Waits until all admitted calls owned by one plugin have exited. */
    public boolean awaitPluginProviderCallsQuiesced(String pluginId, long timeoutMs)
            throws InterruptedException {
        if (pluginId == null) throw new IllegalArgumentException("plugin ID is required");
        if (timeoutMs <= 0L) throw new IllegalArgumentException("provider-call wait must be positive");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        synchronized (providerCallMonitor) {
            while (activeProviderCallsByPlugin.getOrDefault(pluginId, 0) > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) return false;
                TimeUnit.NANOSECONDS.timedWait(providerCallMonitor, remaining);
            }
            return true;
        }
    }

    /** Reopens provider-call admission only after the runtime transition has returned. */
    public void resumeProviderCalls() {
        synchronized (providerCallMonitor) {
            if (!closed) providerCallAdmissionOpen = true;
            providerCallMonitor.notifyAll();
        }
    }

    /** Reopens one plugin only after its cleanup/rollback has fully completed. */
    public void resumePluginProviderCalls(String pluginId) {
        if (pluginId == null) return;
        synchronized (providerCallMonitor) {
            blockedPluginCalls.remove(pluginId);
            providerCallMonitor.notifyAll();
        }
    }

    /** Cancels any aggregate batch that contains a provider from the changed plugin. */
    public int cancelForPlugin(String pluginId) {
        if (pluginId == null) return 0;
        playbackLinks.clear(); verifiedReferences.clear(); identityVerification.clear();
        metaHomeCache.clear();
        cancelProviderResources(pluginId, null);
        int cancelled = 0;
        for (ProviderBatch<?> batch : liveBatches()) {
            if (batch.usesPlugin(pluginId)) {
                batch.close();
                cancelled++;
            }
        }
        return cancelled;
    }

    /** Cancels every aggregate batch tied to the profile being left or reconciled. */
    public int cancelForProfile(String profileId) {
        if (profileId == null) return 0;
        playbackLinks.clear(); verifiedReferences.clear(); identityVerification.clear();
        extractionFlights.cancelProfile(profileId);
        metaHomeCache.clear();
        cancelProviderResources(null, profileId);
        int cancelled = 0;
        for (ProviderBatch<?> batch : liveBatches()) {
            if (batch.usesProfile(profileId)) {
                batch.close();
                cancelled++;
            }
        }
        return cancelled;
    }

    private static int sourceOrderOf(List<MediaProvider> providers, MediaProvider wanted) {
        if (providers == null) return 0;
        for (int i = 0; i < providers.size(); i++) {
            MediaProvider provider = providers.get(i);
            if (provider != null && provider.descriptor().id.equals(wanted.descriptor().id)) return i;
        }
        return 0;
    }

    private static List<MediaProvider> copyProviderOrder(List<MediaProvider> providers) {
        if (providers == null) throw new IllegalArgumentException("provider order is required");
        int count = providers.size();
        if (count > MAX_PROVIDERS_PER_BATCH) {
            throw new IllegalArgumentException("Too many providers in one operation");
        }
        ArrayList<MediaProvider> copy = new ArrayList<>(count);
        // Index by the validated size. A plugin-supplied List may report a small size but
        // expose a nonterminating iterator; do not trust that iterator for admission.
        for (int index = 0; index < count; index++) {
            MediaProvider provider = providers.get(index);
            if (provider == null || provider.descriptor() == null) {
                throw new IllegalArgumentException("provider and descriptor are required");
            }
            copy.add(provider);
        }
        return Collections.unmodifiableList(copy);
    }

    private <T> T invokeProvider(String pluginId, Callable<T> operation) throws Exception {
        try (OrbitStartupDiagnostics.Section admission = OrbitStartupDiagnostics.beginSection(
                OrbitStartupDiagnostics.SectionStage.PROVIDER_CALL_ADMISSION)) {
            synchronized (providerCallMonitor) {
                if (closed || !providerCallAdmissionOpen
                        || (pluginId != null && blockedPluginCalls.contains(pluginId))) {
                    throw new CancellationException("Provider calls are paused for a profile transition");
                }
                activeProviderCalls++;
                if (pluginId != null) {
                    activeProviderCallsByPlugin.put(pluginId,
                            activeProviderCallsByPlugin.getOrDefault(pluginId, 0) + 1);
                }
            }
        }
        try {
            try (OrbitStartupDiagnostics.Section execution = OrbitStartupDiagnostics.beginSection(
                    OrbitStartupDiagnostics.SectionStage.PROVIDER_CALL_EXECUTION)) {
                return operation.call();
            }
        } finally {
            synchronized (providerCallMonitor) {
                activeProviderCalls--;
                if (pluginId != null) {
                    int remaining = activeProviderCallsByPlugin.getOrDefault(pluginId, 0) - 1;
                    if (remaining <= 0) activeProviderCallsByPlugin.remove(pluginId);
                    else activeProviderCallsByPlugin.put(pluginId, remaining);
                }
                providerCallMonitor.notifyAll();
            }
        }
    }

    /** Registers a revocable player/download owner with the profile/plugin cleanup boundary. */
    public ProviderResource registerProviderResource(String pluginId, String profileId,
                                                     Runnable onRevoked) {
        if (pluginId == null || pluginId.trim().isEmpty()
                || profileId == null || profileId.trim().isEmpty() || onRevoked == null) {
            throw new IllegalArgumentException("Plugin, profile, and revoke callback are required");
        }
        synchronized (providerCallMonitor) {
            ensureOwnedProviderAdmission(pluginId);
            ProviderResource resource = new ProviderResource(this, pluginId, profileId, onRevoked);
            providerResources.add(resource);
            return resource;
        }
    }

    /**
     * Registers a revocable candidate hook without pinning its link result in the coordinator.
     * The candidate retains this handle while live; profile/plugin transitions can still revoke it.
     */
    public ProviderResource registerWeakProviderResource(String pluginId, String profileId,
                                                         Runnable onRevoked) {
        if (pluginId == null || pluginId.trim().isEmpty()
                || profileId == null || profileId.trim().isEmpty() || onRevoked == null) {
            throw new IllegalArgumentException("Plugin, profile, and revoke callback are required");
        }
        synchronized (providerCallMonitor) {
            ensureOwnedProviderAdmission(pluginId);
            pruneCandidateProviderResources();
            ProviderResource resource = new ProviderResource(this, pluginId, profileId, onRevoked);
            candidateProviderResources.add(new WeakReference<>(resource));
            return resource;
        }
    }

    /** Begins one synchronous hook call or suspend verifier job owned by a plugin/profile pair. */
    public ProviderOperation beginOwnedProviderOperation(String pluginId, String profileId) {
        if (pluginId == null || pluginId.trim().isEmpty()
                || profileId == null || profileId.trim().isEmpty()) {
            throw new IllegalArgumentException("Plugin and profile are required");
        }
        synchronized (providerCallMonitor) {
            ensureOwnedProviderAdmission(pluginId);
            activeProviderCalls++;
            activeProviderCallsByPlugin.put(pluginId,
                    activeProviderCallsByPlugin.getOrDefault(pluginId, 0) + 1);
        }
        return new ProviderOperation(this, pluginId);
    }

    private void ensureOwnedProviderAdmission(String pluginId) {
        if (closed || !providerCallAdmissionOpen || blockedPluginCalls.contains(pluginId)) {
            throw new CancellationException("Provider hooks are paused for a profile or plugin transition");
        }
    }

    private void finishOwnedProviderOperation(String pluginId) {
        synchronized (providerCallMonitor) {
            activeProviderCalls--;
            int remaining = activeProviderCallsByPlugin.getOrDefault(pluginId, 0) - 1;
            if (remaining <= 0) activeProviderCallsByPlugin.remove(pluginId);
            else activeProviderCallsByPlugin.put(pluginId, remaining);
            providerCallMonitor.notifyAll();
        }
    }

    private int cancelProviderResources(String pluginId, String profileId) {
        int cancelled = 0;
        for (ProviderResource resource : new ArrayList<>(providerResources)) {
            if ((pluginId == null || pluginId.equals(resource.pluginId))
                    && (profileId == null || profileId.equals(resource.profileId))) {
                resource.revoke();
                cancelled++;
            }
        }
        for (WeakReference<ProviderResource> reference : new ArrayList<>(candidateProviderResources)) {
            ProviderResource resource = reference.get();
            if (resource == null) {
                candidateProviderResources.remove(reference);
            } else if ((pluginId == null || pluginId.equals(resource.pluginId))
                    && (profileId == null || profileId.equals(resource.profileId))) {
                resource.revoke();
                cancelled++;
            }
        }
        return cancelled;
    }

    private void removeProviderResource(ProviderResource resource) {
        providerResources.remove(resource);
        for (WeakReference<ProviderResource> reference : new ArrayList<>(candidateProviderResources)) {
            ProviderResource registered = reference.get();
            if (registered == null || registered == resource) candidateProviderResources.remove(reference);
        }
    }

    private void pruneCandidateProviderResources() {
        for (WeakReference<ProviderResource> reference : candidateProviderResources) {
            if (reference.get() == null) candidateProviderResources.remove(reference);
        }
    }

    private static boolean matches(SearchType type, MediaKind kind) {
        if (type == SearchType.ALL) return true;
        if (type == SearchType.MOVIES) return kind == MediaKind.MOVIE;
        return kind == MediaKind.SERIES;
    }

    private <T> ProviderBatch<T> registerAndStart(ProviderBatch<T> batch) {
        synchronized (batchRegistrationLock) {
            if (closed) {
                batch.close();
                throw new IllegalStateException("Provider operation coordinator is closed");
            }
            pruneBatches();
            batches.add(new WeakReference<ProviderBatch<?>>(batch, expiredBatches));
        }
        // The first callback is emitted only after the close boundary can see this batch.
        batch.begin();
        return batch;
    }

    private List<ProviderBatch<?>> liveBatches() {
        List<ProviderBatch<?>> current = new ArrayList<>();
        for (WeakReference<ProviderBatch<?>> reference : batches) {
            ProviderBatch<?> batch = reference.get();
            if (batch == null) batches.remove(reference);
            else current.add(batch);
        }
        return current;
    }

    private void pruneBatches() {
        Reference<? extends ProviderBatch<?>> expired;
        while ((expired = expiredBatches.poll()) != null) batches.remove(expired);
    }

    private void removeBatch(ProviderBatch<?> batch) {
        for (WeakReference<ProviderBatch<?>> reference : batches) {
            ProviderBatch<?> registered = reference.get();
            if (registered == null || registered == batch) batches.remove(reference);
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Provider operation coordinator is closed");
    }

    private static ThreadFactory namedFactory(String prefix) {
        AtomicInteger next = new AtomicInteger();
        return task -> {
            Thread thread = new Thread(task, prefix + "-" + next.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    @Override public void close() {
        synchronized (batchRegistrationLock) {
            if (closed) return;
            closed = true;
        }
        synchronized (providerCallMonitor) {
            providerCallAdmissionOpen = false;
        }
        playbackLinks.clear(); verifiedReferences.clear(); identityVerification.clear();
        metaHomeCache.clear();
        cancelProviderResources(null, null);
        for (ProviderBatch<?> batch : liveBatches()) batch.close();
        batches.clear();
        discoveryPreparation.shutdownNow();
        discoveryVerification.shutdownNow();
        extractionFlights.close();
        workers.shutdownNow();
        timer.shutdownNow();
    }

    /** A long-lived provider-owned resource that can revoke itself without holding the coordinator. */
    public static final class ProviderResource implements AutoCloseable {
        private final ProviderOperationCoordinator owner;
        private final String pluginId;
        private final String profileId;
        private final Runnable onRevoked;
        private final AtomicBoolean closed = new AtomicBoolean();

        private ProviderResource(ProviderOperationCoordinator owner, String pluginId,
                                 String profileId, Runnable onRevoked) {
            this.owner = owner;
            this.pluginId = pluginId;
            this.profileId = profileId;
            this.onRevoked = onRevoked;
        }

        private void revoke() {
            if (!closed.compareAndSet(false, true)) return;
            try {
                onRevoked.run();
            } catch (Throwable ignored) {
                // Revocation is a trust boundary: extension-owned cleanup can throw
                // RuntimeException, LinkageError, or other user-code failures.
                // Never let one broken owner prevent other resources from being
                // revoked or leave the coordinator worker/timer pools running.
            } finally {
                owner.removeProviderResource(this);
            }
        }

        @Override public void close() {
            if (closed.compareAndSet(false, true)) owner.removeProviderResource(this);
        }
    }

    /** Quiescence token counted by existing plugin/provider cleanup waits. */
    public static final class ProviderOperation implements AutoCloseable {
        private final ProviderOperationCoordinator owner;
        private final String pluginId;
        private final AtomicBoolean closed = new AtomicBoolean();

        private ProviderOperation(ProviderOperationCoordinator owner, String pluginId) {
            this.owner = owner;
            this.pluginId = pluginId;
        }

        @Override public void close() {
            if (closed.compareAndSet(false, true)) owner.finishOwnedProviderOperation(pluginId);
        }
    }
}
