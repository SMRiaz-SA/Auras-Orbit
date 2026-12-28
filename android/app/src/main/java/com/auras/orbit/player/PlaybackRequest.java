package com.auras.orbit.player;

import android.content.Context;
import android.content.Intent;

import androidx.media3.common.util.UnstableApi;

import com.auras.orbit.providers.Cs3PlaybackHooks;
import com.auras.orbit.providers.ProviderLinkCandidate;
import com.auras.orbit.providers.ProviderLinkResult;
import com.auras.orbit.providers.ProviderLinkLabelFormatter;
import com.auras.orbit.providers.ProviderMediaTypeMapper;
import com.auras.orbit.providers.ProviderSubtitleCandidate;
import com.auras.orbit.providers.ProviderOperationCoordinator;
import com.auras.orbit.providers.ProviderOutcome;
import com.auras.orbit.providers.ResolvedProviderTarget;
import com.auras.orbit.providers.UnifiedPlaybackDiscovery;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import androidx.annotation.OptIn;

/**
 * Versioned, in-process contract for handing resolved media playback to Orbit's player.
 * URLs and headers are deliberately never included in display labels or diagnostic messages.
 */
public final class PlaybackRequest {
    public static final int SCHEMA_VERSION = 1;
    public static final String EXTRA_REQUEST_KEY = "com.auras.orbit.player.extra.PLAYBACK_REQUEST_KEY_V1";
    private static final int MAX_JSON_CHARS = 262_144;
    private static final int MAX_PROVIDER_URI_CHARS = ProviderLinkCandidate.MAX_URI_CHARS;
    /** Bounds the in-process object graph; Intent handoff itself contains only a random key. */
    private static final long MAX_IN_PROCESS_SOURCE_METADATA_CHARS = 32L * 1024L * 1024L;
    private static final int MAX_SUBTITLES = 30;
    private static final int MAX_REJECTED_PROVIDER_SUBTITLES =
            ProviderLinkResult.MAX_SUBTITLES * 2;
    public static final int MAX_AUDIO_TRACKS = 16;
    public static final int MAX_QUEUE_ITEMS = 50;
    public static final int MAX_QUEUE_PROVIDER_DATA_CHARS = 65_536;
    /** Serialized queue metadata stays well below Android's 512 KiB transaction ceiling. */
    public static final int MAX_QUEUE_SERIALIZED_BYTES = 192 * 1024;
    /** Full TV episode lists are optional and independently bounded from the autoplay queue. */
    public static final int MAX_EPISODE_CATALOGUE_ITEMS = 500;
    public static final int MAX_EPISODE_CATALOGUE_SERIALIZED_BYTES = 160 * 1024;
    private static final int MAX_HEADERS = 64;
    private static final long MAX_SKIP_TIME_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final String LIBRARY_ARTWORK_REFERENCE_PREFIX = "orbit-library-artwork:";
    private static final Pattern HEADER_NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,256}");
    private static final Pattern MIME_TYPE = Pattern.compile("[A-Za-z0-9!#$&^_.+-]{1,127}/[A-Za-z0-9!#$&^_.+-]{1,127}");
    private static final Set<String> SUBTITLE_MIMES;

    static {
        HashSet<String> types = new HashSet<>();
        types.add("text/vtt");
        types.add("application/x-subrip");
        types.add("application/ttml+xml");
        types.add("text/x-ssa");
        types.add(SubtitleFormat.UNKNOWN_MIME_TYPE);
        SUBTITLE_MIMES = Collections.unmodifiableSet(types);
    }

    public final String profileId;
    /** Random, in-process correlation key; it is not a playback URL or provider credential. */
    public final String observerKey;
    /** Trailer requests are transient and must never enter title progress/history paths. */
    public final boolean ephemeral;
    public final MediaMetadata media;
    public final EpisodeMetadata episode;
    /** Immutable snapshot replaced as a progressive provider publishes additional candidates. */
    public volatile List<Source> sources;
    public volatile String defaultSourceId;
    /** Requested in-episode resume position for the first source load. */
    public final long initialPositionMs;
    public final List<SkipSegment> skipSegments;
    public final List<QueueItem> queue;
    /** Optional full episode list for TV navigation; the autoplay queue remains separately capped. */
    public final List<EpisodeCatalogueItem> episodeCatalogue;
    private final Map<Source, Cs3PlaybackHooks> providerHookSessions = new IdentityHashMap<>();
    private ProviderOperationCoordinator providerHookCoordinator;

    public PlaybackRequest(String profileId, MediaMetadata media, EpisodeMetadata episode,
            List<Source> sources, String defaultSourceId, List<SkipSegment> skipSegments,
            List<QueueItem> queue) {
        this(profileId, "", media, episode, sources, defaultSourceId, skipSegments, queue, 0L);
    }

    public PlaybackRequest(String profileId, MediaMetadata media, EpisodeMetadata episode,
            List<Source> sources, String defaultSourceId, List<SkipSegment> skipSegments,
            List<QueueItem> queue, long initialPositionMs) {
        this(profileId, "", media, episode, sources, defaultSourceId, skipSegments, queue,
                initialPositionMs);
    }

    public PlaybackRequest(String profileId, String observerKey, MediaMetadata media,
            EpisodeMetadata episode, List<Source> sources, String defaultSourceId,
            List<SkipSegment> skipSegments, List<QueueItem> queue) {
        this(profileId, observerKey, media, episode, sources, defaultSourceId, skipSegments,
                queue, 0L);
    }

    public PlaybackRequest(String profileId, String observerKey, MediaMetadata media,
            EpisodeMetadata episode, List<Source> sources, String defaultSourceId,
            List<SkipSegment> skipSegments, List<QueueItem> queue, long initialPositionMs) {
        this(profileId, observerKey, media, episode, sources, defaultSourceId, skipSegments,
                queue, initialPositionMs, false);
    }

    private PlaybackRequest(String profileId, String observerKey, MediaMetadata media,
            EpisodeMetadata episode, List<Source> sources, String defaultSourceId,
            List<SkipSegment> skipSegments, List<QueueItem> queue, long initialPositionMs,
            boolean ephemeral) {
        this(profileId, observerKey, media, episode, sources, defaultSourceId, skipSegments,
                queue, initialPositionMs, ephemeral, Collections.emptyList());
    }

    private PlaybackRequest(String profileId, String observerKey, MediaMetadata media,
            EpisodeMetadata episode, List<Source> sources, String defaultSourceId,
            List<SkipSegment> skipSegments, List<QueueItem> queue, long initialPositionMs,
            boolean ephemeral, List<EpisodeCatalogueItem> episodeCatalogue) {
        this.profileId = identity(profileId, "profileId", 160);
        this.ephemeral = ephemeral;
        this.observerKey = ephemeral || observerKey == null || observerKey.isEmpty()
                ? "" : identity(observerKey, "observerKey", 80);
        if (media == null) throw new IllegalArgumentException("Media metadata is required.");
        this.media = media;
        this.episode = episode == null ? EpisodeMetadata.EMPTY : episode;
        this.sources = immutableSources(sources);
        if (this.sources.isEmpty()) throw new IllegalArgumentException("At least one source is required.");
        String selectedId = identity(defaultSourceId, "defaultSourceId", 160);
        if (!containsSource(this.sources, selectedId)) {
            throw new IllegalArgumentException("The default source must identify a source in this request.");
        }
        this.defaultSourceId = selectedId;
        this.initialPositionMs = Math.max(0L, initialPositionMs);
        this.skipSegments = immutableList(skipSegments, 200, "skipSegments");
        this.queue = immutableQueue(queue, this.media);
        this.episodeCatalogue = boundedEpisodeCatalogue(episodeCatalogue, this.media,
                this.queue);
        requireUniqueIds(this.sources, this.skipSegments, this.queue);
    }

    public Source getDefaultSource() {
        for (Source source : sources) if (source.id.equals(defaultSourceId)) return source;
        return sources.get(0);
    }

    /** Create an explicit non-exported Activity handoff. */
    @OptIn(markerClass = UnstableApi.class)
    public Intent intent(Context context) {
        validateInProcessSourceMetadataBudget();
        return OrbitPlayerActivity.createPlaybackIntent(context, this);
    }

    /** Returns a copy tied to an observer previously registered in this app process. */
    public PlaybackRequest withObserverKey(String key) {
        return new PlaybackRequest(profileId, key, media, episode, sources, defaultSourceId,
                skipSegments, queue, initialPositionMs, ephemeral, episodeCatalogue);
    }

    /** Add a safe optional TV catalogue without changing the existing following queue. */
    public PlaybackRequest withEpisodeCatalogue(List<EpisodeCatalogueItem> catalogue) {
        return new PlaybackRequest(profileId, observerKey, media, episode, sources,
                defaultSourceId, skipSegments, queue, initialPositionMs, ephemeral, catalogue);
    }

    /** Remember the hook coordinator and prepare only the initially selected source. */
    public synchronized void activateProviderHooks(ProviderOperationCoordinator coordinator) {
        if (coordinator == null) throw new IllegalArgumentException("Provider coordinator is required.");
        providerHookCoordinator = coordinator;
        try {
            activateProviderHooksFor(getDefaultSource(), coordinator);
        } catch (RuntimeException error) {
            providerHookCoordinator = null;
            throw error;
        }
    }

    private Cs3PlaybackHooks activateProviderHooksFor(Source source,
            ProviderOperationCoordinator coordinator) {
        if (source == null || source.cs3PlaybackHooks == null) return null;
        Cs3PlaybackHooks existing = providerHookSessions.get(source);
        if (existing != null) return existing;
        Cs3PlaybackHooks session = source.cs3PlaybackHooks.fork();
        try {
            session.activate(coordinator);
            providerHookSessions.put(source, session);
            return session;
        } catch (RuntimeException error) {
            session.close();
            throw error;
        }
    }

    /**
     * Builds an in-memory request from provider results, using CloudStream's descending quality
     * priority. The stable sort retains callback order among equal-quality candidates.
     */
    public static PlaybackRequest fromProviderLinkResult(String profileId, MediaMetadata media,
            EpisodeMetadata episode, ProviderLinkResult result, String providerName,
            long initialPositionMs) {
        return fromProviderLinkResult(profileId, "", media, episode, result, providerName,
                initialPositionMs, Collections.emptyList());
    }

    /** Builds a provider request while retaining a bounded lazy episode queue. */
    public static PlaybackRequest fromProviderLinkResult(String profileId, String observerKey,
            MediaMetadata media, EpisodeMetadata episode, ProviderLinkResult result,
            String providerName, long initialPositionMs, List<QueueItem> queue) {
        if (result == null) throw new IllegalArgumentException("Provider links are required.");
        List<Subtitle> providerSubtitles = normalizeProviderSubtitles(result.subtitles);
        ArrayList<Source> sources = providerSources(result, providerName, providerSubtitles);
        if (sources.isEmpty()) throw new IllegalArgumentException("No Orbit-compatible provider links were returned.");
        return new PlaybackRequest(profileId, observerKey, media, episode, sources,
                sources.get(0).id, Collections.emptyList(), queue, initialPositionMs);
    }

    /** Build a bounded owner-separated snapshot. No global subtitle or credential merge. */
    public static List<Source> ownedSources(List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes) {
        return collectOwnedSources(outcomes,PlaybackRequest::ownedSources,MAX_IN_PROCESS_SOURCE_METADATA_CHARS);
    }

    /** UI-only memoization. Never activate hooks or reuse these objects for the final handoff. */
    public static final class OwnedSourceProjection {
        private IdentityHashMap<UnifiedPlaybackDiscovery.OwnedResult,List<Source>> previous=new IdentityHashMap<>();
        public void clear(){previous.clear();}
        public List<Source> project(List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes){
            IdentityHashMap<UnifiedPlaybackDiscovery.OwnedResult,List<Source>> next=new IdentityHashMap<>();
            List<Source> result=collectOwnedSources(outcomes,owned->{
                List<Source> sources=previous.get(owned);
                if(sources==null)sources=ownedSources(owned);
                next.put(owned,sources);
                return sources;
            },MAX_IN_PROCESS_SOURCE_METADATA_CHARS);
            // The cache must not retain unadmitted groups when the combined budget is exhausted.
            long count=0;
            for(List<Source> group:next.values())count+=group.size();
            previous=count==result.size()?next:new IdentityHashMap<>();
            return result;
        }
    }

    private static boolean currentOwned(ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> outcome){
        return outcome!=null&&outcome.status!=ProviderOutcome.Status.CANCELLED&&outcome.value!=null
                &&outcome.value.target.isCurrent()
                &&outcome.provider.id.equals(outcome.value.target.provider.descriptor().id);
    }

    private static List<Source> collectOwnedSources(List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes,
            java.util.function.Function<UnifiedPlaybackDiscovery.OwnedResult,List<Source>> convert,long limit){
        ArrayList<Source> combined=new ArrayList<>();
        if(outcomes==null)return combined;
        long[] total={0L};
        IdentityHashMap<Source,Boolean> countedSources=new IdentityHashMap<>();
        IdentityHashMap<Subtitle,Boolean> countedSubtitles=new IdentityHashMap<>();
        IdentityHashMap<AudioTrack,Boolean> countedAudio=new IdentityHashMap<>();
        HashSet<String> ids=new HashSet<>();
        for(ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> outcome:outcomes){
            if(!currentOwned(outcome))continue;
            for(Source source:convert.apply(outcome.value)){
                if(!ids.add(source.id))continue;
                try{
                    addSourceMetadataBudget(source,total,countedSources,countedSubtitles,countedAudio);
                    if(total[0]>limit)throw new IllegalArgumentException("Combined source budget");
                }catch(IllegalArgumentException exceeded){
                    return fairOwnedSources(outcomes,limit);
                }
                combined.add(source);
            }
        }
        return Collections.unmodifiableList(combined);
    }

    /** Rare overflow path: reserve an admissible source per owner, then fill in stable owner order. */
    private static List<Source> fairOwnedSources(
            List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes,long limit){
        Map<String,List<Source>> groups=new LinkedHashMap<>();
        SourceAdmissionBudget budget=new SourceAdmissionBudget(limit);
        for(ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> outcome:outcomes){
            if(!currentOwned(outcome))continue;
            List<Source> group=groups.computeIfAbsent(outcome.provider.id,key->new ArrayList<>());
            if(!group.isEmpty())continue;
            for(Source source:ownedSources(outcome.value)){
                if(budget.add(source)){group.add(source);break;}
            }
        }
        for(ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult> outcome:outcomes){
            if(!currentOwned(outcome))continue;
            List<Source> group=groups.computeIfAbsent(outcome.provider.id,key->new ArrayList<>());
            for(Source source:ownedSources(outcome.value)){
                if(budget.ids.contains(source.id))continue;
                if(!budget.add(source))break;
                group.add(source);
            }
        }
        ArrayList<Source> result=new ArrayList<>();
        for(List<Source> group:groups.values())
            for(Source source:group)if(source.playbackOwner.isCurrent())result.add(source);
        return Collections.unmodifiableList(result);
    }

    private static final class SourceAdmissionBudget {
        final long limit;
        long total;
        final Set<String> ids=new HashSet<>();
        final IdentityHashMap<Subtitle,Boolean> subtitles=new IdentityHashMap<>();
        final IdentityHashMap<AudioTrack,Boolean> audio=new IdentityHashMap<>();
        SourceAdmissionBudget(long limit){this.limit=limit;}
        boolean add(Source source){
            if(ids.contains(source.id))return false;
            long[] trial={total};
            IdentityHashMap<Subtitle,Boolean> seenSubs=new IdentityHashMap<>();
            IdentityHashMap<AudioTrack,Boolean> seenAudio=new IdentityHashMap<>();
            for(Subtitle sub:source.subtitles)if(subtitles.containsKey(sub))seenSubs.put(sub,Boolean.TRUE);
            for(AudioTrack track:source.audioTracks)if(audio.containsKey(track))seenAudio.put(track,Boolean.TRUE);
            try{
                addSourceMetadataBudget(source,trial,new IdentityHashMap<>(),seenSubs,seenAudio);
            }catch(IllegalArgumentException tooLarge){return false;}
            if(trial[0]>limit)return false;
            total=trial[0];
            subtitles.putAll(seenSubs);audio.putAll(seenAudio);ids.add(source.id);
            return true;
        }
    }

    /** Convert only this owner's result; never use another provider's subtitles or context. */
    private static List<Source> ownedSources(UnifiedPlaybackDiscovery.OwnedResult owned) {
        if (!owned.target.isCurrent()) return Collections.emptyList();
        List<Subtitle> subs = normalizeProviderSubtitles(owned.result.subtitles);
        ArrayList<Source> incoming = providerSources(owned.result, owned.target.provider.descriptor().name, subs);
        ArrayList<Source> result = new ArrayList<>();
        String ownerPrefix="owned-"+UUID.nameUUIDFromBytes(owned.target.provider.descriptor().id
                .getBytes(StandardCharsets.UTF_8))+"-";
        for (Source candidate : incoming) {
            String id=ownerPrefix+candidate.id;
            Source source = new Source(id, candidate.label, candidate.uri, candidate.mimeType,
                    candidate.headers, candidate.subtitles, candidate.audioTracks, candidate.cs3PlaybackHooks);
            source.copyProviderLinkMetadata(candidate);
            source.isolatedPlayback = candidate.isolatedPlayback;
            source.unsupportedSubtitleCount = candidate.unsupportedSubtitleCount;
            source.playbackOwner = owned.target;
            source.fromPlaybackCache = owned.fromCache;
            result.add(source);
        }
        return result;
    }

    /** Refresh only the expired registration's sources. Other providers keep their own context. */
    public PlaybackRequest refreshOwnedSources(ResolvedProviderTarget owner, ProviderLinkResult result,
            long position) {
        if (owner == null || !profileId.equals(owner.profileId) || !owner.isCurrent())
            throw new IllegalArgumentException("Expired playback owner");
        List<Source> fresh = ownedSources(new UnifiedPlaybackDiscovery.OwnedResult(owner, result));
        if (fresh.isEmpty()) throw new IllegalArgumentException("No refreshed sources");
        ArrayList<Source> combined = new ArrayList<>(fresh);
        for (Source previous : sources) {
            if (previous.playbackOwner != null && previous.playbackOwner.provider != owner.provider
                    && previous.playbackOwner.isCurrent()) combined.add(previous);
        }
        PlaybackRequest refreshed = new PlaybackRequest(profileId, observerKey, media, episode, combined,
                fresh.get(0).id, skipSegments, queue, position, ephemeral, episodeCatalogue);
        refreshed.validateInProcessSourceMetadataBudget();
        return refreshed;
    }

    /** Create the next request from the frozen owner-bound sources without changing history identity. */
    public PlaybackRequest startOwnedEpisode(QueueItem item, List<Source> resolved, boolean catalogue) {
        if (item == null || resolved == null || resolved.isEmpty()
                || (catalogue ? !containsEpisodeCatalogueItem(item)
                        : queue.isEmpty() || !queue.get(0).id.equals(item.id))) {
            throw new IllegalArgumentException("Invalid resolved episode");
        }
        PlaybackRequest next = new PlaybackRequest(profileId, observerKey, item.media, item.episode, resolved,
                resolved.get(0).id, item.skipSegments, queueAfterEpisode(item.episode.id), 0L,
                ephemeral, episodeCatalogue);
        next.validateInProcessSourceMetadataBudget();
        return next;
    }

    /** Merges one full provider callback snapshot while preserving published Source identities. */
    public synchronized void mergeProviderLinkResult(ProviderLinkResult result, String providerName,
            ProviderOperationCoordinator coordinator) {
        if (result == null) throw new IllegalArgumentException("Provider links are required.");
        for (Source source : sources) {
            if (source.playbackOwner != null) throw new IllegalStateException("Use owner-bound discovery snapshots");
        }
        List<Subtitle> providerSubtitles = normalizeProviderSubtitles(result.subtitles);
        List<Source> previousSources = sources;
        LinkedHashMap<String, Source> previousById = new LinkedHashMap<>();
        for (Source source : previousSources) previousById.put(source.id, source);

        ArrayList<Source> incomingSources = providerSources(result, providerName, providerSubtitles);
        ArrayList<Source> mergedSources = new ArrayList<>();
        HashSet<String> includedIds = new HashSet<>();
        LinkedHashMap<Source, Source> pendingMetadataUpdates = new LinkedHashMap<>();
        for (Source incoming : incomingSources) {
            Source existing = previousById.get(incoming.id);
            Source selected = existing == null ? incoming : existing;
            if (existing != null) pendingMetadataUpdates.put(existing, incoming);
            if (includedIds.add(selected.id)) {
                mergedSources.add(selected);
            }
        }

        // Keep earlier safe candidates if a provider publishes a non-monotonic callback snapshot.
        for (Source existing : previousSources) {
            if (includedIds.add(existing.id)) {
                mergedSources.add(existing);
            }
        }

        // Validate the complete bounded union before changing any published Source objects.
        for (Map.Entry<Source, Source> update : pendingMetadataUpdates.entrySet()) {
            update.getKey().mergeProviderMetadata(update.getValue());
        }

        // CS3 subtitles are provider-level callbacks, so attach them to already-published links
        // even when the newest callback contains subtitles but no new link candidates.
        if (!providerSubtitles.isEmpty()) {
            for (Source source : mergedSources) {
                source.mergeProviderSubtitles(providerSubtitles(providerSubtitles));
            }
        }

        // Preserve the Source instances that playback and provider hooks already reference.
        sources = immutableSourceSnapshot(mergedSources);
        if (coordinator != null) activateProviderHooks(coordinator);
    }

    private static ArrayList<Source> providerSources(ProviderLinkResult result,
            String providerName, List<Subtitle> providerSubtitles) {
        ArrayList<Source> sources = new ArrayList<>();
        HashSet<List<Object>> admitted = new HashSet<>();
        Set<String> scopedOwners=new HashSet<>();
        for(ProviderSubtitleCandidate subtitle:result.subtitles)
            if(subtitle!=null&&!subtitle.ownerLinkId.isEmpty())scopedOwners.add(subtitle.ownerLinkId);
        Map<String,List<Subtitle>> scopedTracks=new LinkedHashMap<>();
        for (Integer callbackIndex : result.orderedLinkIndexesByQuality()) {
            ProviderLinkCandidate candidate = result.links.get(callbackIndex);
            List<Subtitle> scopedSubtitles = providerSubtitles;
            if (scopedOwners.contains(candidate.id)) {
                scopedSubtitles=scopedTracks.get(candidate.id);
                if(scopedSubtitles==null){
                    ArrayList<ProviderSubtitleCandidate> selected = new ArrayList<>();
                    for (ProviderSubtitleCandidate subtitle : result.subtitles)
                        if (subtitle != null && (subtitle.ownerLinkId.isEmpty()
                                || candidate.id.equals(subtitle.ownerLinkId))) selected.add(subtitle);
                    scopedSubtitles = normalizeProviderSubtitlesForSource(selected);
                    scopedTracks.put(candidate.id,scopedSubtitles);
                }
            }
            Source source = providerSource(candidate, callbackIndex,
                    scopedSubtitles, providerName);
            if (source == null) continue;
            ArrayList<Object> audio = new ArrayList<>();
            for (AudioTrack track : source.audioTracks) {
                audio.add(java.util.Arrays.asList(track.uri, track.headers));
            }
            ArrayList<Object> subtitleContext = new ArrayList<>();
            for (Subtitle subtitle : source.subtitles)
                subtitleContext.add(java.util.Arrays.asList(subtitle.uri, subtitle.mimeType, subtitle.headers, subtitle.language));
            List<Object> identity = java.util.Arrays.asList(source.uri, source.mimeType,
                    source.headers, audio, subtitleContext, candidate.extractorData, candidate.unavailableReason);
            // Interceptor/verifier callbacks may have different per-link execution semantics.
            if (source.cs3PlaybackHooks != null || admitted.add(identity)) sources.add(source);
        }
        int unsupportedSubtitleCount = countRejectedProviderSubtitles(result.subtitles,
                result.rejectedSubtitleCount);
        for (Source source : sources) source.unsupportedSubtitleCount = unsupportedSubtitleCount;
        return sources;
    }

    /** Counts only unsafe candidates and safe candidates beyond the accepted-track ceiling. */
    public static int countRejectedProviderSubtitles(List<ProviderSubtitleCandidate> candidates) {
        return countRejectedProviderSubtitles(candidates, 0);
    }

    /** Adds callbacks rejected before candidate construction to the bounded candidate diagnostics. */
    public static int countRejectedProviderSubtitles(List<ProviderSubtitleCandidate> candidates,
            int preMaterializationRejectedCount) {
        int skipped = Math.max(0, Math.min(ProviderLinkResult.MAX_SUBTITLES,
                preMaterializationRejectedCount));
        int accepted = 0;
        if (candidates != null) {
            for (ProviderSubtitleCandidate candidate : candidates) {
                ProviderSubtitleAssessment assessment = assessProviderSubtitle(candidate);
                if (!assessment.accepted || accepted >= MAX_SUBTITLES) {
                    skipped++;
                } else {
                    accepted++;
                }
            }
        }
        return Math.min(MAX_REJECTED_PROVIDER_SUBTITLES, skipped);
    }

    /** Compatibility alias for older in-process diagnostic callers. */
    @Deprecated
    static int countSkippedProviderSubtitles(List<ProviderSubtitleCandidate> candidates) {
        return countRejectedProviderSubtitles(candidates);
    }

    private static ProviderSubtitleAssessment assessProviderSubtitle(
            ProviderSubtitleCandidate candidate) {
        URI uri = candidate == null ? null : providerHttpUri(candidate.uri);
        boolean uriValid = uri != null;
        boolean headersValid = candidate != null
                && (candidate.headers == null || candidate.headers.size() <= MAX_HEADERS);
        String mimeType = uriValid && candidate != null
                ? SubtitleFormat.providerMimeType(uri.toASCIIString(), candidate.mimeType) : null;
        Map<String, String> headers = candidate == null || !headersValid
                ? Collections.emptyMap() : providerHeaders(candidate.headers, null);
        boolean transportSafe = uriValid && headersValid
                && !isUnsafeProviderSubtitleTransport(uri, headers);
        boolean accepted = SubtitleCandidatePolicy.isAccepted(uriValid, headersValid, transportSafe);
        return new ProviderSubtitleAssessment(uri, mimeType, headers, uriValid,
                headersValid, transportSafe, accepted);
    }

    private static boolean isUnsafeProviderSubtitleTransport(URI uri,
            Map<String, String> headers) {
        return uri != null && "http".equalsIgnoreCase(uri.getScheme())
                && ((headers != null && !headers.isEmpty()) || uri.getRawQuery() != null);
    }

    private static final class ProviderSubtitleAssessment {
        final URI uri;
        final String mimeType;
        final Map<String, String> headers;
        final boolean uriValid;
        final boolean headersValid;
        final boolean transportSafe;
        final boolean accepted;

        ProviderSubtitleAssessment(URI uri, String mimeType, Map<String, String> headers,
                boolean uriValid, boolean headersValid,
                boolean transportSafe, boolean accepted) {
            this.uri = uri;
            this.mimeType = mimeType;
            this.headers = headers;
            this.uriValid = uriValid;
            this.headersValid = headersValid;
            this.transportSafe = transportSafe;
            this.accepted = accepted;
        }
    }

    private static Source providerSource(ProviderLinkCandidate candidate, int index,
            List<Subtitle> providerSubtitles, String providerName) {
        if (candidate == null || !candidate.unavailableReason.isEmpty()) return null;
        String type = candidate.type == null ? "" : candidate.type.trim().toUpperCase(Locale.ROOT);
        boolean magnetUri = candidate.uri != null && candidate.uri.regionMatches(true, 0,
                "magnet:", 0, "magnet:".length());
        String format = ProviderLinkLabelFormatter.displayFormat(candidate);
        List<Subtitle> subtitles = providerSubtitles(providerSubtitles);
        ProviderLinkLabelFormatter.DisplayParts parts =
                ProviderLinkLabelFormatter.format(candidate, providerName);
        if (magnetUri || "MAGNET".equals(type)) {
            // Magnet links use their own validated URI format. Provider HTTP headers and
            // referers have no meaning here and must not be carried into torrent playback.
            if (candidate.headers != null && !candidate.headers.isEmpty()
                    || candidate.referer != null && !candidate.referer.isEmpty()
                    || !OrbitTorrentEngine.isValidMagnetSource(candidate.uri)) return null;
            try {
                Source source = new Source("provider-source-" + index, parts.mainLabel,
                        candidate.uri, "", Collections.emptyMap(), subtitles,
                        Collections.emptyList(), candidate.cs3PlaybackHooks);
                source.setProviderLinkMetadata(candidate.name, candidate.source,
                        candidate.quality, format, providerName);
                return source;
            } catch (RuntimeException ignored) {
                return null;
            }
        }

        URI uri = providerHttpUri(candidate.uri);
        if (uri == null || "EXTERNAL".equals(type) || "UNSUPPORTED".equals(type)) return null;
        boolean torrentMetainfo = "TORRENT".equals(type);
        String mimeType = torrentMetainfo ? "application/x-bittorrent"
                : ProviderMediaTypeMapper.mimeType(type, candidate.mimeType);

        Map<String, String> sourceHeaders = providerHeaders(candidate.headers, candidate.referer);
        if ("http".equalsIgnoreCase(uri.getScheme()) && (!sourceHeaders.isEmpty() || uri.getRawQuery() != null)) return null;
        List<AudioTrack> audioTracks = providerAudioTracks(candidate.audioTracks);
        try {
            Source source = new Source("provider-source-" + index, parts.mainLabel,
                    uri.toASCIIString(), mimeType,
                    sourceHeaders, subtitles, audioTracks, candidate.cs3PlaybackHooks);
            source.isolatedPlayback = candidate.isolatedPlayback;
            source.setProviderLinkMetadata(candidate.name, candidate.source, candidate.quality,
                    format, providerName);
            return source;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Normalizes safe provider subtitle callbacks for either CS3 playback entry point. */
    public static List<Subtitle> normalizeProviderSubtitles(
            List<ProviderSubtitleCandidate> candidates) {
        if (candidates == null) return Collections.emptyList();
        ArrayList<ProviderSubtitleCandidate> general = new ArrayList<>();
        for (ProviderSubtitleCandidate candidate : candidates)
            if (candidate != null && candidate.ownerLinkId.isEmpty()) general.add(candidate);
        return normalizeProviderSubtitlesForSource(general);
    }

    private static List<Subtitle> normalizeProviderSubtitlesForSource(
            List<ProviderSubtitleCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        ArrayList<Subtitle> subtitles = new ArrayList<>();
        HashSet<List<Object>> admitted = new HashSet<>();
        int candidateIndex = 0;
        for (ProviderSubtitleCandidate candidate : candidates) {
            candidateIndex++;
            ProviderSubtitleAssessment assessment = assessProviderSubtitle(candidate);
            if (!assessment.accepted || subtitles.size() >= MAX_SUBTITLES) continue;
            String language = safeSubtitleLanguage(candidate.language);
            if (!admitted.add(java.util.Arrays.asList(assessment.uri.toASCIIString(),
                    assessment.mimeType, assessment.headers, language.toLowerCase(Locale.ROOT)))) continue;
            String label = language.isEmpty() ? "Subtitle " + candidateIndex : language;
            try {
                Subtitle subtitle = new Subtitle("provider-subtitle-" + candidateIndex, label,
                        language, assessment.uri.toASCIIString(), assessment.mimeType, 0,
                        assessment.headers);
                subtitles.add(subtitle);
            } catch (RuntimeException ignored) {
                // Invalid optional subtitle metadata must not discard a playable video source.
            }
        }
        return subtitles.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(subtitles);
    }

    private static List<Subtitle> providerSubtitles(List<Subtitle> candidates) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        ArrayList<Subtitle> subtitles = new ArrayList<>();
        for (Subtitle candidate : candidates) {
            if (subtitles.size() >= MAX_SUBTITLES) break;
            subtitles.add(candidate);
        }
        return subtitles.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(subtitles);
    }

    private static List<AudioTrack> providerAudioTracks(
            List<ProviderLinkCandidate.AudioTrackCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        ArrayList<AudioTrack> tracks = new ArrayList<>();
        for (ProviderLinkCandidate.AudioTrackCandidate candidate : candidates) {
            if (tracks.size() >= MAX_AUDIO_TRACKS) break;
            if (candidate == null || candidate.headers != null && candidate.headers.size() > MAX_HEADERS) continue;
            URI uri = providerHttpUri(candidate.uri);
            if (uri == null) continue;
            try {
                tracks.add(new AudioTrack(candidate.id, uri.toASCIIString(),
                        providerHeaders(candidate.headers, null)));
            } catch (RuntimeException ignored) {
                // Invalid optional audio metadata must not discard a playable video source.
            }
        }
        return tracks.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(tracks);
    }

    private static Map<String, String> providerHeaders(Map<String, String> candidateHeaders,
            String referer) {
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        boolean safeReferer = providerHttpUri(referer) != null;
        int maximum = safeReferer ? MAX_HEADERS - 1 : MAX_HEADERS;
        if (candidateHeaders != null) {
            for (Map.Entry<String, String> entry : candidateHeaders.entrySet()) {
                if (headers.size() >= maximum || entry == null) break;
                String name = entry.getKey();
                String value = entry.getValue();
                if (!safeProviderHeaderName(name) || !safeProviderHeaderValue(value)
                        || hopByHopHeader(name)) continue;
                if ("referer".equalsIgnoreCase(name) && providerHttpUri(value) == null) continue;
                putProviderHeader(headers, name, value);
            }
        }
        if (safeReferer) putProviderHeader(headers, "Referer", referer.trim());
        return headers.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(headers);
    }

    private static URI providerHttpUri(String value) {
        if (value == null || value.length() > MAX_PROVIDER_URI_CHARS || value.trim().isEmpty()
                || value.contains("\\")
                || containsWhitespace(value)) return null;
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if (scheme == null || uri.getUserInfo() != null || uri.getHost() == null
                    || uri.getHost().isEmpty() || uri.getPort() < -1 || uri.getPort() > 65535
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) return null;
            return uri;
        } catch (URISyntaxException ignored) {
            return null;
        }
    }

    private static boolean safeProviderHeaderName(String name) {
        if (name == null || name.trim().isEmpty() || name.length() > 256) return false;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (!(ch >= 'A' && ch <= 'Z') && !(ch >= 'a' && ch <= 'z')
                    && !(ch >= '0' && ch <= '9') && "!#$%&'*+-.^_`|~".indexOf(ch) < 0) return false;
        }
        return true;
    }

    private static boolean safeProviderHeaderValue(String value) {
        if (value == null || value.length() > 8192) return false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\u0000'
                    || Character.isISOControl(ch) && ch != '\t') return false;
        }
        return true;
    }

    private static boolean hopByHopHeader(String name) {
        return name.regionMatches(true, 0, "proxy-", 0, 6)
                || "expect".equalsIgnoreCase(name) || "proxy-connection".equalsIgnoreCase(name)
                || "connection".equalsIgnoreCase(name) || "host".equalsIgnoreCase(name)
                || "content-length".equalsIgnoreCase(name) || "transfer-encoding".equalsIgnoreCase(name)
                || "keep-alive".equalsIgnoreCase(name) || "te".equalsIgnoreCase(name)
                || "trailer".equalsIgnoreCase(name) || "upgrade".equalsIgnoreCase(name);
    }

    private static void putProviderHeader(Map<String, String> headers, String name, String value) {
        String existing = null;
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) { existing = key; break; }
        }
        if (existing != null) headers.remove(existing);
        headers.put(name, value);
    }

    private static String safeSubtitleLanguage(String language) {
        if (language == null || language.isEmpty() || language.length() > 24) return "";
        for (int i = 0; i < language.length(); i++) {
            char ch = language.charAt(i);
            if (!(Character.isLetterOrDigit(ch) || ch == '-' || ch == '_')) return "";
        }
        return language.trim();
    }

    /** Builds a user-facing source label while retaining CloudStream's per-link names. */
    public static String providerSourceLabel(String providerName, String linkName, String linkSource,
            int quality, String format) {
        ArrayList<String> parts = new ArrayList<>(3);
        appendProviderLabelPart(parts, linkName);
        appendProviderLabelPart(parts, linkSource);
        appendProviderLabelPart(parts, providerName);
        if (parts.isEmpty()) parts.add("Provider");

        StringBuilder label = new StringBuilder();
        for (String part : parts) {
            if (label.length() > 0) label.append(" · ");
            label.append(part);
        }
        if (quality > 0) label.append(" · ").append(quality).append('p');
        String safeFormat = safeProviderLabelPart(format);
        if (!safeFormat.isEmpty()) label.append(" · ").append(safeFormat);
        return label.toString();
    }

    private static void appendProviderLabelPart(List<String> parts, String value) {
        String part = safeProviderLabelPart(value);
        if (part.isEmpty()) return;
        for (String existing : parts) {
            if (existing.equalsIgnoreCase(part)) return;
        }
        parts.add(part);
    }

    private static String safeProviderLabelPart(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder cleaned = new StringBuilder(value.length());
        boolean pendingSpace = false;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                pendingSpace = cleaned.length() > 0;
            } else {
                if (pendingSpace) cleaned.append(' ');
                cleaned.append(character);
                pendingSpace = false;
            }
        }
        String result = cleaned.toString().trim();
        String lower = result.toLowerCase(Locale.ROOT);
        if (result.isEmpty() || lower.contains("://") || lower.contains("magnet:")) return "";
        int codePoints = result.codePointCount(0, result.length());
        if (codePoints > 48) {
            result = result.substring(0, result.offsetByCodePoints(0, 47)) + "…";
        }
        return result;
    }

    /** Returns the runtime owner for a source, or null for a native/non-CS3 source. */
    public synchronized Cs3PlaybackHooks providerHooksFor(Source source) {
        Cs3PlaybackHooks existing = providerHookSessions.get(source);
        if (existing != null || source == null || providerHookCoordinator == null) return existing;
        try {
            return activateProviderHooksFor(source, providerHookCoordinator);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Releases all plugin references and verifier jobs when playback ends or its handoff expires. */
    public void closeProviderHooks() {
        List<Cs3PlaybackHooks> sessions;
        synchronized (this) {
            sessions = new ArrayList<>(providerHookSessions.values());
            providerHookSessions.clear();
            providerHookCoordinator = null;
            for (Source source : sources) source.cs3PlaybackHooks = null;
        }
        for (Cs3PlaybackHooks session : sessions) session.close();
    }

    /** Parse only the versioned string extra. Invalid requests return null and disclose no URL data. */
    @OptIn(markerClass = UnstableApi.class)
    public static PlaybackRequest fromIntent(Intent intent) {
        if (intent == null) return null;
        try {
            String requestKey = intent.getStringExtra(EXTRA_REQUEST_KEY);
            if (requestKey == null || requestKey.length() > 80) return null;
            return OrbitPlayerActivity.consumePlaybackRequest(requestKey);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Internal serialization for aggregate-size validation only; never log or forward this string. */
    private String toJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("schemaVersion", SCHEMA_VERSION);
            root.put("profileId", profileId);
            root.put("observerKey", observerKey);
            root.put("ephemeral", ephemeral);
            root.put("media", media.toJson());
            root.put("episode", episode.toJson());
            root.put("sources", sourcesToJson(sources));
            root.put("defaultSourceId", defaultSourceId);
            root.put("initialPositionMs", initialPositionMs);
            JSONArray skips = new JSONArray();
            for (SkipSegment segment : skipSegments) skips.put(segment.toJson());
            root.put("skipSegments", skips);
            JSONArray next = new JSONArray();
            for (QueueItem item : queue) next.put(item.toJson(media));
            root.put("queue", next);
            JSONArray catalogue = new JSONArray();
            for (EpisodeCatalogueItem item : episodeCatalogue) catalogue.put(item.toJson());
            root.put("episodeCatalogue", catalogue);
            String json = root.toString();
            if (json.length() > MAX_JSON_CHARS) throw new IllegalArgumentException("Playback request is too large.");
            return json;
        } catch (JSONException impossible) {
            throw new IllegalStateException("Playback request could not be encoded.");
        }
    }

    private static PlaybackRequest fromJson(String json) throws JSONException {
        if (json == null || json.length() > MAX_JSON_CHARS) throw new IllegalArgumentException("Invalid playback request.");
        JSONObject root = new JSONObject(json);
        if (root.optInt("schemaVersion", -1) != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported playback request version.");
        }
        MediaMetadata media = MediaMetadata.fromJson(root.getJSONObject("media"));
        List<Source> sources = parseSources(root.optJSONArray("sources"));
        List<SkipSegment> skips = new ArrayList<>();
        JSONArray skipArray = root.optJSONArray("skipSegments");
        if (skipArray != null) {
            if (skipArray.length() > 200) throw new IllegalArgumentException("Too many skip segments.");
            for (int i = 0; i < skipArray.length(); i++) skips.add(SkipSegment.fromJson(skipArray.getJSONObject(i)));
        }
        List<QueueItem> queue = new ArrayList<>();
        JSONArray queueArray = root.optJSONArray("queue");
        if (queueArray != null) {
            if (queueArray.length() > MAX_QUEUE_ITEMS) throw new IllegalArgumentException("Queue is too large.");
            for (int i = 0; i < queueArray.length(); i++) {
                queue.add(QueueItem.fromJson(queueArray.getJSONObject(i), media));
            }
        }
        List<EpisodeCatalogueItem> episodeCatalogue = new ArrayList<>();
        JSONArray catalogueArray = root.optJSONArray("episodeCatalogue");
        if (catalogueArray != null) {
            if (catalogueArray.length() > MAX_EPISODE_CATALOGUE_ITEMS) {
                throw new IllegalArgumentException("Episode catalogue is too large.");
            }
            for (int i = 0; i < catalogueArray.length(); i++) {
                episodeCatalogue.add(EpisodeCatalogueItem.fromJson(
                        catalogueArray.getJSONObject(i)));
            }
        }
        return new PlaybackRequest(root.getString("profileId"), root.optString("observerKey", ""),
                media,
                EpisodeMetadata.fromJson(root.optJSONObject("episode")), sources,
                root.getString("defaultSourceId"), skips, queue,
                Math.max(0L, root.optLong("initialPositionMs", 0L)),
                root.optBoolean("ephemeral", false), episodeCatalogue);
    }

    public PlaybackRequest startNext(QueueItem item) {
        if (item == null || queue.isEmpty() || !queue.get(0).id.equals(item.id)) {
            throw new IllegalArgumentException("The next episode is not at the head of the queue.");
        }
        if (item.isLazy()) {
            throw new IllegalArgumentException("The next episode's links have not been resolved.");
        }
        List<QueueItem> remaining = queueAfterEpisode(item.episode.id);
        return new PlaybackRequest(profileId, observerKey, item.media, item.episode, item.sources,
                item.defaultSourceId, item.skipSegments, remaining, 0L, ephemeral,
                episodeCatalogue);
    }

    /** Resolves one lazy queue descriptor and carries the remaining queue into the next item. */
    public PlaybackRequest startNext(QueueItem item, ProviderLinkResult result,
            String providerName, ProviderOperationCoordinator coordinator) {
        if (item == null || queue.isEmpty() || !queue.get(0).id.equals(item.id)) {
            throw new IllegalArgumentException("The next episode is not at the head of the queue.");
        }
        if (!item.isLazy()) return startNext(item);
        List<QueueItem> remaining = queueAfterEpisode(item.episode.id);
        PlaybackRequest next = fromProviderLinkResult(profileId, observerKey, item.media,
                item.episode, result, providerName, 0L, remaining);
        next = next.withEpisodeCatalogue(episodeCatalogue);
        if (coordinator != null) next.activateProviderHooks(coordinator);
        return next;
    }

    /** Resolve a user-selected episode from the full catalogue and retain its later autoplay items. */
    public PlaybackRequest startCatalogueEpisode(QueueItem item, ProviderLinkResult result,
            String providerName, ProviderOperationCoordinator coordinator) {
        if (item == null || result == null || !containsEpisodeCatalogueItem(item)) {
            throw new IllegalArgumentException("The selected episode is not in the catalogue.");
        }
        List<QueueItem> remaining = queueAfterEpisode(item.episode.id);
        PlaybackRequest next = fromProviderLinkResult(profileId, observerKey, item.media,
                item.episode, result, providerName, 0L, remaining)
                .withEpisodeCatalogue(episodeCatalogue);
        if (coordinator != null) next.activateProviderHooks(coordinator);
        return next;
    }

    public boolean containsEpisodeCatalogueItem(QueueItem item) {
        if (item == null || item.episode.id.isEmpty()) return false;
        for (EpisodeCatalogueItem entry : episodeCatalogue) {
            if (entry.episode.id.equals(item.episode.id)
                    && entry.providerData.equals(item.providerData)
                    && entry.alternativeOnly == item.alternativeOnly) return true;
        }
        return false;
    }

    private List<QueueItem> queueAfterEpisode(String episodeId) {
        int catalogueIndex = -1;
        for (int index = 0; index < episodeCatalogue.size(); index++) {
            EpisodeCatalogueItem entry = episodeCatalogue.get(index);
            if (entry.episode.id.equals(episodeId)) {
                catalogueIndex = index;
                break;
            }
        }
        if (catalogueIndex >= 0) {
            ArrayList<QueueItem> remaining = new ArrayList<>();
            long serializedBytes = 0L;
            for (int index = catalogueIndex + 1;
                    index < episodeCatalogue.size() && remaining.size() < MAX_QUEUE_ITEMS;
                    index++) {
                EpisodeCatalogueItem candidate = episodeCatalogue.get(index);
                if (!candidate.isPlayable()) continue;
                QueueItem queued = new QueueItem("episode-" + UUID.randomUUID(),
                        media.providerId, candidate.providerData, media, candidate.episode,
                        Collections.emptyList(), candidate.alternativeOnly);
                int bytes = queued.serializedSizeBytes(media);
                if (bytes > MAX_QUEUE_SERIALIZED_BYTES - serializedBytes) continue;
                remaining.add(queued);
                serializedBytes += bytes;
            }
            return remaining;
        }
        if (queue.isEmpty()) return Collections.emptyList();
        for (int index = 0; index < queue.size(); index++) {
            if (queue.get(index).episode.id.equals(episodeId)) {
                return new ArrayList<>(queue.subList(index + 1, queue.size()));
            }
        }
        return new ArrayList<>(queue.subList(1, queue.size()));
    }

    private static JSONArray sourcesToJson(List<Source> sources) throws JSONException {
        JSONArray result = new JSONArray();
        for (Source source : sources) result.put(source.toJson());
        return result;
    }

    private static List<Source> parseSources(JSONArray array) throws JSONException {
        if (array == null || array.length() < 1) {
            throw new IllegalArgumentException("Invalid source list.");
        }
        List<Source> result = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) result.add(Source.fromJson(array.getJSONObject(i)));
        return result;
    }

    private static boolean containsSource(List<Source> sources, String id) {
        for (Source source : sources) if (source.id.equals(id)) return true;
        return false;
    }

    private static void requireUniqueIds(List<Source> sources, List<SkipSegment> skips, List<QueueItem> queue) {
        ensureUnique(sources, "source id");
        ensureUnique(skips, "skip segment id");
        ensureUnique(queue, "queue item id");
    }

    private static void ensureUnique(List<? extends HasId> items, String label) {
        Set<String> ids = new HashSet<>();
        for (HasId item : items) if (!ids.add(item.id())) throw new IllegalArgumentException("Duplicate " + label + ".");
    }

    private static <T> List<T> immutableList(List<T> input, int maximum, String label) {
        if (input == null) return Collections.emptyList();
        // A caller-provided List may report a small size but expose an unbounded
        // iterator or a pathological toArray(). Snapshot the size once and
        // perform exactly that many indexed reads after validating the budget.
        int count = input.size();
        if (count < 0 || count > maximum) throw new IllegalArgumentException(label + " is too large.");
        if (count == 0) return Collections.emptyList();
        ArrayList<T> copy = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            T item = input.get(index);
            if (item == null) throw new IllegalArgumentException(label + " contains an empty entry.");
            copy.add(item);
        }
        return Collections.unmodifiableList(copy);
    }

    private static List<QueueItem> immutableQueue(List<QueueItem> input,
            MediaMetadata sharedMedia) {
        List<QueueItem> copy = immutableList(input, MAX_QUEUE_ITEMS, "queue");
        long serializedBytes = 0L;
        for (QueueItem item : copy) {
            serializedBytes += item.serializedSizeBytes(sharedMedia);
            if (serializedBytes > MAX_QUEUE_SERIALIZED_BYTES) {
                throw new IllegalArgumentException("Episode queue metadata is too large.");
            }
        }
        return copy;
    }

    /**
     * The full TV list is optional: reject it as a whole when its count, payloads, or combined
     * queue budget are unsafe so playback and the existing autoplay queue still work unchanged.
     */
    public static List<EpisodeCatalogueItem> boundedEpisodeCatalogue(
            List<EpisodeCatalogueItem> input,
            MediaMetadata sharedMedia, List<QueueItem> queue) {
        if (input == null || input.isEmpty()) return Collections.emptyList();
        int count = input.size();
        if (count < 0 || count > MAX_EPISODE_CATALOGUE_ITEMS) return Collections.emptyList();
        try {
            ArrayList<EpisodeCatalogueItem> copy = new ArrayList<>(count);
            HashSet<String> episodeIds = new HashSet<>();
            long catalogueBytes = 0L;
            for (int index = 0; index < count; index++) {
                EpisodeCatalogueItem item = input.get(index);
                if (item == null || item.episode.id.isEmpty()
                        || !episodeIds.add(item.episode.id)) return Collections.emptyList();
                catalogueBytes += item.serializedSizeBytes();
                if (catalogueBytes > MAX_EPISODE_CATALOGUE_SERIALIZED_BYTES) {
                    return Collections.emptyList();
                }
                copy.add(item);
            }
            long queueBytes = 0L;
            for (QueueItem item : queue) queueBytes += item.serializedSizeBytes(sharedMedia);
            // Leave room under MAX_JSON_CHARS for request metadata and normal source descriptors.
            if (catalogueBytes + queueBytes > 224L * 1024L) return Collections.emptyList();
            return Collections.unmodifiableList(copy);
        } catch (RuntimeException unsafeCatalogue) {
            return Collections.emptyList();
        }
    }

    private static List<Source> immutableSources(List<Source> input) {
        if (input == null) return Collections.emptyList();
        int count = input.size();
        if (count < 0) throw new IllegalArgumentException("sources has an invalid count.");
        if (count == 0) return Collections.emptyList();
        ArrayList<Source> copy = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            Source source = input.get(index);
            if (source == null) throw new IllegalArgumentException("sources contains an empty entry.");
            Source retained = new Source(source.id, source.label, source.uri, source.mimeType,
                    source.headers, source.subtitles, source.audioTracks, source.cs3PlaybackHooks);
            retained.unsupportedSubtitleCount = source.unsupportedSubtitleCount;
            retained.copyProviderLinkMetadata(source);
            retained.playbackOwner = source.playbackOwner;
            retained.isolatedPlayback = source.isolatedPlayback;
            retained.fromPlaybackCache = source.fromPlaybackCache;
            copy.add(retained);
        }
        return Collections.unmodifiableList(copy);
    }

    /** Immutable snapshot that deliberately preserves published Source identities. */
    private static List<Source> immutableSourceSnapshot(List<Source> input) {
        if (input == null) return Collections.emptyList();
        int count = input.size();
        if (count < 0) throw new IllegalArgumentException("sources has an invalid count.");
        if (count == 0) return Collections.emptyList();
        ArrayList<Source> copy = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            Source source = input.get(index);
            if (source == null) throw new IllegalArgumentException("sources contains an empty entry.");
            copy.add(source);
        }
        return Collections.unmodifiableList(copy);
    }

    /**
     * The player handoff stays key-only, so do not serialize every link to test its size.
     * All source fields are individually validated and capped; this aggregate budget prevents
     * a large combination of sources, headers, subtitles, and audio tracks from retaining an
     * unreasonable in-process request graph. Provider-level subtitles shared between sources
     * are counted once because the request stores those immutable objects once.
     */
    private void validateInProcessSourceMetadataBudget() {
        long[] total = {0L};
        IdentityHashMap<Source, Boolean> countedSources = new IdentityHashMap<>();
        IdentityHashMap<Subtitle, Boolean> countedSubtitles = new IdentityHashMap<>();
        IdentityHashMap<AudioTrack, Boolean> countedAudioTracks = new IdentityHashMap<>();
        for (Source source : sources) {
            addSourceMetadataBudget(source, total, countedSources, countedSubtitles,
                    countedAudioTracks);
        }
        for (QueueItem item : queue) {
            for (Source source : item.sources) {
                addSourceMetadataBudget(source, total, countedSources, countedSubtitles,
                        countedAudioTracks);
            }
        }
    }

    private static void addSourceMetadataBudget(Source source, long[] total,
            IdentityHashMap<Source, Boolean> countedSources,
            IdentityHashMap<Subtitle, Boolean> countedSubtitles,
            IdentityHashMap<AudioTrack, Boolean> countedAudioTracks) {
        if (source == null || countedSources.put(source, Boolean.TRUE) != null) return;
        addMetadataBudget(total, 256L); // conservative allowance for the source and its list entries
        addMetadataTextBudget(total, source.id);
        addMetadataTextBudget(total, source.label);
        addMetadataTextBudget(total, source.uri);
        addMetadataTextBudget(total, source.mimeType);
        addHeaderMetadataBudget(total, source.headers);
        for (Subtitle subtitle : source.subtitles) {
            if (subtitle == null || countedSubtitles.put(subtitle, Boolean.TRUE) != null) continue;
            addMetadataBudget(total, 128L);
            addMetadataTextBudget(total, subtitle.id);
            addMetadataTextBudget(total, subtitle.label);
            addMetadataTextBudget(total, subtitle.language);
            addMetadataTextBudget(total, subtitle.uri);
            addMetadataTextBudget(total, subtitle.mimeType);
            addHeaderMetadataBudget(total, subtitle.headers);
        }
        if (source.providerLinkMetadataAvailable) {
            addMetadataBudget(total, 8L);
            addMetadataTextBudget(total, source.providerLinkName);
            addMetadataTextBudget(total, source.providerLinkSource);
            addMetadataTextBudget(total, source.providerLinkFormat);
            addMetadataTextBudget(total, source.providerAttribution);
        }
        for (AudioTrack track : source.audioTracks) {
            if (track == null || countedAudioTracks.put(track, Boolean.TRUE) != null) continue;
            addMetadataBudget(total, 96L);
            addMetadataTextBudget(total, track.id);
            addMetadataTextBudget(total, track.uri);
            addHeaderMetadataBudget(total, track.headers);
        }
    }

    private static void addHeaderMetadataBudget(long[] total, Map<String, String> headers) {
        if (headers == null) return;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            addMetadataBudget(total, 32L);
            addMetadataTextBudget(total, entry.getKey());
            addMetadataTextBudget(total, entry.getValue());
        }
    }

    private static void addMetadataTextBudget(long[] total, String value) {
        if (value != null) addMetadataBudget(total, value.length());
    }

    private static void addMetadataBudget(long[] total, long amount) {
        total[0] += amount;
        if (total[0] > MAX_IN_PROCESS_SOURCE_METADATA_CHARS) {
            throw new IllegalArgumentException("Playback source metadata is too large.");
        }
    }

    private static String text(String value, String label, int max, boolean required) {
        String clean = value == null ? "" : value.trim();
        if (required && clean.isEmpty()) throw new IllegalArgumentException(label + " is required.");
        if (clean.length() > max) throw new IllegalArgumentException(label + " is too long.");
        for (int i = 0; i < clean.length(); i++) {
            char ch = clean.charAt(i);
            if (ch == '\u0000' || (Character.isISOControl(ch) && ch != '\n' && ch != '\t')) {
                throw new IllegalArgumentException(label + " contains an invalid character.");
            }
        }
        return clean;
    }

    private static String required(String value, String label, int max) {
        return text(value, label, max, true);
    }

    private static String identity(String value, String label, int max) {
        String result = required(value, label, max);
        for (int i = 0; i < result.length(); i++) {
            if (Character.isISOControl(result.charAt(i))) {
                throw new IllegalArgumentException(label + " contains an invalid character.");
            }
        }
        return result;
    }

    private static String optional(String value, String label, int max) {
        return text(value, label, max, false);
    }

    private static String mime(String value, boolean subtitle) {
        String result = required(value, "mimeType", 255).toLowerCase(Locale.ROOT);
        if (!MIME_TYPE.matcher(result).matches() || (subtitle && !SUBTITLE_MIMES.contains(result))) {
            throw new IllegalArgumentException("Unsupported media type.");
        }
        return result;
    }

    private static boolean containsWhitespace(String value) {
        for (int index = 0; index < value.length(); index++) {
            if (Character.isWhitespace(value.charAt(index))) return true;
        }
        return false;
    }

    private static URI safeUri(String value) {
        String source = required(value, "uri", MAX_PROVIDER_URI_CHARS);
        if (source.contains("\\") || containsWhitespace(source)) {
            throw new IllegalArgumentException("Invalid media URI.");
        }
        try {
            URI parsed = new URI(source);
            String scheme = parsed.getScheme();
            if (scheme == null || parsed.getUserInfo() != null) throw new IllegalArgumentException("Invalid media URI.");
            String lower = scheme.toLowerCase(Locale.ROOT);
            if ("http".equals(lower) || "https".equals(lower)) {
                if (parsed.getHost() == null || parsed.getHost().isEmpty()
                        || (parsed.getPort() != -1 && (parsed.getPort() < 1 || parsed.getPort() > 65535))) {
                    throw new IllegalArgumentException("Invalid media URI.");
                }
            } else if ("magnet".equals(lower)) {
                if (!OrbitTorrentEngine.isValidMagnetSource(source)) {
                    throw new IllegalArgumentException("Invalid torrent URI.");
                }
            } else if ("orbit-library-artwork".equals(lower)) {
                if (!isSafeLibraryArtworkReference(source)) {
                    throw new IllegalArgumentException("Invalid artwork reference.");
                }
            } else if (!("content".equals(lower) || "file".equals(lower))) {
                throw new IllegalArgumentException("Unsupported media URI scheme.");
            }
            if ("content".equals(lower) && parsed.getAuthority() == null) throw new IllegalArgumentException("Invalid media URI.");
            return URI.create(parsed.toASCIIString());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid media URI.");
        }
    }

    /** True only for an opaque, profile-scoped retained-artwork cache reference. */
    public static boolean isSafeLibraryArtworkReference(String value) {
        if (value == null || !value.startsWith(LIBRARY_ARTWORK_REFERENCE_PREFIX)) return false;
        String encoded = value.substring(LIBRARY_ARTWORK_REFERENCE_PREFIX.length());
        if (encoded.length() != 129 || encoded.charAt(64) != ':') return false;
        for (int index = 0; index < encoded.length(); index++) {
            if (index == 64) continue;
            char current = encoded.charAt(index);
            if (!((current >= '0' && current <= '9')
                    || (current >= 'a' && current <= 'f'))) return false;
        }
        return true;
    }

    /** Only exact TMDB episode still URLs may cross the player handoff for lazy display loads. */
    public static boolean isSafeTmdbEpisodeArtworkUrl(String value) {
        if (value == null || value.length() < 32 || value.length() > 512) return false;
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"image.tmdb.org".equalsIgnoreCase(uri.getHost())
                    || uri.getPort() != -1 || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null) return false;
            String path = uri.getPath();
            String prefix = "/t/p/original/";
            if (path == null || !path.startsWith(prefix)) return false;
            String stillPath = path.substring(prefix.length());
            if (stillPath.length() < 2 || stillPath.length() > 201
                    || stillPath.contains("..")) return false;
            for (int index = 0; index < stillPath.length(); index++) {
                char current = stillPath.charAt(index);
                if (!((current >= 'A' && current <= 'Z')
                        || (current >= 'a' && current <= 'z')
                        || (current >= '0' && current <= '9')
                        || current == '.' || current == '_' || current == '-' || current == '/')) {
                    return false;
                }
            }
            return true;
        } catch (URISyntaxException invalidUrl) {
            return false;
        }
    }

    /**
     * Provider episode artwork is fetched only while a drawer row is bound. Keep the
     * handoff to ordinary HTTP(S) image URLs and reject user-info, fragments, and
     * cleartext URLs with query tokens.
     */
    public static boolean isSafeProviderEpisodeArtworkUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > 2048) return false;
        try {
            URI uri = new URI(value.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            int port = uri.getPort();
            if (scheme == null || host == null || host.isEmpty()
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || port == 0 || port > 65535
                    || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))) {
                return false;
            }
            return !("http".equalsIgnoreCase(scheme) && uri.getRawQuery() != null);
        } catch (URISyntaxException invalidUrl) {
            return false;
        }
    }

    /** Provider series artwork may be handed off transiently to retain a resume-card fallback. */
    public static boolean isSafeProviderArtworkFallbackUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > 8192) return false;
        try {
            URI uri = new URI(value.trim());
            String scheme = uri.getScheme();
            if (scheme == null || uri.getHost() == null || uri.getHost().isEmpty()
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535
                    || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))) {
                return false;
            }
            return !("http".equalsIgnoreCase(scheme) && uri.getRawQuery() != null);
        } catch (URISyntaxException invalidUrl) {
            return false;
        }
    }

    /** Apply supplied artwork headers only to the exact HTTPS origin that supplied them. */
    public static boolean isSameHttpsArtworkOrigin(String artworkUrl, String headerOrigin) {
        if (artworkUrl == null || headerOrigin == null) return false;
        try {
            URI artwork = new URI(artworkUrl);
            URI origin = new URI(headerOrigin);
            if (!"https".equalsIgnoreCase(artwork.getScheme())
                    || !"https".equalsIgnoreCase(origin.getScheme())
                    || artwork.getHost() == null || origin.getHost() == null) return false;
            int artworkPort = artwork.getPort() == -1 ? 443 : artwork.getPort();
            int originPort = origin.getPort() == -1 ? 443 : origin.getPort();
            return artwork.getHost().equalsIgnoreCase(origin.getHost())
                    && artworkPort == originPort;
        } catch (URISyntaxException invalidUrl) {
            return false;
        }
    }

    /** Redirects for provider artwork must preserve scheme, host, and effective port. */
    public static boolean isSameArtworkOrigin(String leftUrl, String rightUrl) {
        if (leftUrl == null || rightUrl == null) return false;
        try {
            URI left = new URI(leftUrl);
            URI right = new URI(rightUrl);
            String leftScheme = left.getScheme();
            String rightScheme = right.getScheme();
            if (leftScheme == null || rightScheme == null
                    || !("https".equalsIgnoreCase(leftScheme)
                            || "http".equalsIgnoreCase(leftScheme))
                    || !leftScheme.equalsIgnoreCase(rightScheme)
                    || left.getHost() == null || right.getHost() == null
                    || left.getRawUserInfo() != null || right.getRawUserInfo() != null) {
                return false;
            }
            int leftPort = left.getPort() == -1
                    ? ("https".equalsIgnoreCase(leftScheme) ? 443 : 80) : left.getPort();
            int rightPort = right.getPort() == -1
                    ? ("https".equalsIgnoreCase(rightScheme) ? 443 : 80) : right.getPort();
            return left.getHost().equalsIgnoreCase(right.getHost()) && leftPort == rightPort;
        } catch (URISyntaxException invalidUrl) {
            return false;
        }
    }

    private static Map<String, String> headers(Map<String, String> input) {
        if (input == null || input.isEmpty()) return Collections.emptyMap();
        if (input.size() > MAX_HEADERS) throw new IllegalArgumentException("Too many request headers.");
        Map<String, String> result = new LinkedHashMap<>();
        Set<String> lowerNames = new HashSet<>();
        for (Map.Entry<String, String> entry : input.entrySet()) {
            String name = required(entry.getKey(), "header name", 256);
            String value = entry.getValue();
            if (value == null || value.length() > 8192) throw new IllegalArgumentException("Invalid request header.");
            if (!HEADER_NAME.matcher(name).matches() || !lowerNames.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Invalid request header.");
            }
            for (int i = 0; i < value.length(); i++) {
                char ch = value.charAt(i);
                if (ch == '\r' || ch == '\n' || ch == '\u0000' || (Character.isISOControl(ch) && ch != '\t')) {
                    throw new IllegalArgumentException("Invalid request header.");
                }
            }
            result.put(name, value);
        }
        return Collections.unmodifiableMap(result);
    }

    private interface HasId { String id(); }

    public static final class MediaMetadata {
        public final String stableId, providerId, title, mediaType, year, summary, posterUri,
                creator, resumeArtworkRef, imdbId, detailUrl, releaseDate, rating, logoUri,
                logoHeaderOrigin, providerFallbackArtworkUrl;
        public final Map<String, String> logoHeaders;
        /** Sanitized provider poster headers, applied only to the episode URL's own origin. */
        public final Map<String, String> posterHeaders;
        /** Positive MyAnimeList ID when supplied; zero means this title has no MAL identity. */
        public final int malId;
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri) {
            this(stableId, providerId, title, mediaType, year, summary, posterUri, "", "");
        }
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri, String creator) {
            this(stableId, providerId, title, mediaType, year, summary, posterUri, creator, "");
        }
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri, String creator,
                String resumeArtworkRef) {
            this(stableId, providerId, title, mediaType, year, summary, posterUri, creator,
                    resumeArtworkRef, "");
        }
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri, String creator,
                String resumeArtworkRef, String imdbId) {
            this(stableId, providerId, title, mediaType, year, summary, posterUri, creator,
                    resumeArtworkRef, imdbId, 0);
        }
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri, String creator,
                String resumeArtworkRef, String imdbId, int malId) {
            this(stableId, providerId, title, mediaType, year, summary, posterUri, creator,
                    resumeArtworkRef, imdbId, malId, "");
        }
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri, String creator,
                String resumeArtworkRef, String imdbId, int malId, String detailUrl) {
            this(stableId, providerId, title, mediaType, year, summary, posterUri, creator,
                    resumeArtworkRef, imdbId, malId, detailUrl, "", "", "",
                    Collections.emptyMap(), "");
        }
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri, String creator,
                String resumeArtworkRef, String imdbId, int malId, String detailUrl,
                String releaseDate, String rating, String logoUri,
                Map<String, String> logoHeaders, String logoHeaderOrigin) {
            this(stableId, providerId, title, mediaType, year, summary, posterUri, creator,
                    resumeArtworkRef, imdbId, malId, detailUrl, releaseDate, rating, logoUri,
                    logoHeaders, logoHeaderOrigin, Collections.emptyMap());
        }
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri, String creator,
                String resumeArtworkRef, String imdbId, int malId, String detailUrl,
                String releaseDate, String rating, String logoUri,
                Map<String, String> logoHeaders, String logoHeaderOrigin,
                Map<String, String> posterHeaders) {
            this(stableId, providerId, title, mediaType, year, summary, posterUri, creator,
                    resumeArtworkRef, imdbId, malId, detailUrl, releaseDate, rating, logoUri,
                    logoHeaders, logoHeaderOrigin, posterHeaders, "");
        }
        public MediaMetadata(String stableId, String providerId, String title, String mediaType,
                String year, String summary, String posterUri, String creator,
                String resumeArtworkRef, String imdbId, int malId, String detailUrl,
                String releaseDate, String rating, String logoUri,
                Map<String, String> logoHeaders, String logoHeaderOrigin,
                Map<String, String> posterHeaders, String providerFallbackArtworkUrl) {
            this.stableId = identity(stableId, "stableId", 256);
            this.providerId = optional(providerId, "providerId", 256);
            this.title = required(title, "title", 512);
            this.mediaType = required(mediaType, "mediaType", 32);
            this.year = optional(year, "year", 20);
            this.summary = optional(summary, "summary", 5000);
            this.posterUri = posterUri == null || posterUri.trim().isEmpty() ? "" : safeUri(posterUri).toString();
            this.creator = optional(creator, "creator", 512);
            String retainedArtwork = optional(resumeArtworkRef, "resume artwork reference", 200);
            if (!retainedArtwork.isEmpty() && !isSafeLibraryArtworkReference(retainedArtwork)) {
                throw new IllegalArgumentException("Resume artwork must use a retained local reference.");
            }
            this.resumeArtworkRef = retainedArtwork;
            String retainedImdbId = optional(imdbId, "IMDb ID", 16);
            this.imdbId = retainedImdbId.matches("tt[0-9]{7,8}") ? retainedImdbId : "";
            if (malId < 0) throw new IllegalArgumentException("MAL ID must be a positive integer.");
            this.malId = malId;
            this.detailUrl = optionalTitleLocator(detailUrl);
            this.releaseDate = optional(releaseDate, "release date", 128);
            this.rating = optionalNumericRating(rating);
            this.logoUri = optionalHttpsArtworkUri(logoUri);
            this.logoHeaderOrigin = matchingHttpsArtworkOrigin(this.logoUri, logoHeaderOrigin);
            this.logoHeaders = safeLogoHeaders(logoHeaders, this.logoUri,
                    this.logoHeaderOrigin);
            this.posterHeaders = safeArtworkHeaders(posterHeaders);
            String safeFallbackArtwork = optional(providerFallbackArtworkUrl,
                    "provider fallback artwork URL", 8192);
            if (!safeFallbackArtwork.isEmpty()
                    && !isSafeProviderArtworkFallbackUrl(safeFallbackArtwork)) {
                throw new IllegalArgumentException("Provider fallback artwork URL is invalid.");
            }
            this.providerFallbackArtworkUrl = safeFallbackArtwork;
        }
        private static String optionalTitleLocator(String value) {
            String locator = value == null ? "" : value.trim();
            if (locator.length() > 8192) return "";
            for (int i = 0; i < locator.length(); i++) {
                if (Character.isISOControl(locator.charAt(i))) return "";
            }
            return locator;
        }
        private static String optionalNumericRating(String value) {
            String score = value == null ? "" : value.trim();
            if (score.length() > 16 || score.isEmpty()
                    || !score.matches("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")) return "";
            try {
                double numeric = Double.parseDouble(score);
                return Double.isNaN(numeric) || Double.isInfinite(numeric)
                        || numeric < 0d || numeric > 10d ? "" : score;
            } catch (NumberFormatException invalid) {
                return "";
            }
        }
        private static String optionalHttpsArtworkUri(String value) {
            String locator = optionalTitleLocator(value);
            if (locator.isEmpty()) return "";
            try {
                URI uri = new URI(locator);
                if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                        || uri.getHost().isEmpty() || uri.getUserInfo() != null
                        || (uri.getPort() != -1 && (uri.getPort() < 1 || uri.getPort() > 65535))) {
                    return "";
                }
                return uri.toASCIIString();
            } catch (URISyntaxException invalid) {
                return "";
            }
        }
        private static String matchingHttpsArtworkOrigin(String artworkUrl, String originUrl) {
            String origin = optionalHttpsArtworkUri(originUrl);
            if (artworkUrl.isEmpty() || origin.isEmpty()) return "";
            try {
                URI artwork = new URI(artworkUrl);
                URI headerOrigin = new URI(origin);
                return sameHttpsArtworkOrigin(artwork, headerOrigin) ? origin : "";
            } catch (URISyntaxException invalid) {
                return "";
            }
        }
        private static boolean sameHttpsArtworkOrigin(URI left, URI right) {
            return "https".equalsIgnoreCase(left.getScheme())
                    && "https".equalsIgnoreCase(right.getScheme())
                    && left.getHost() != null && right.getHost() != null
                    && left.getHost().equalsIgnoreCase(right.getHost())
                    && (left.getPort() == -1 ? 443 : left.getPort())
                            == (right.getPort() == -1 ? 443 : right.getPort());
        }
        private static Map<String, String> safeLogoHeaders(Map<String, String> supplied,
                String artworkUrl, String originUrl) {
            if (supplied == null || supplied.isEmpty() || artworkUrl.isEmpty()
                    || originUrl.isEmpty()) return Collections.emptyMap();
            try {
                if (!sameHttpsArtworkOrigin(new URI(artworkUrl), new URI(originUrl))) {
                    return Collections.emptyMap();
                }
            } catch (URISyntaxException invalid) {
                return Collections.emptyMap();
            }
            return safeArtworkHeaders(supplied);
        }
        private static Map<String, String> safeArtworkHeaders(Map<String, String> supplied) {
            if (supplied == null || supplied.isEmpty()) return Collections.emptyMap();
            LinkedHashMap<String, String> safe = new LinkedHashMap<>();
            int totalChars = 0;
            for (Map.Entry<String, String> entry : supplied.entrySet()) {
                if (safe.size() >= MAX_HEADERS || entry == null) break;
                String name = entry.getKey();
                String value = entry.getValue();
                if (name == null || value == null || name.isEmpty() || name.length() > 256
                        || value.length() > 2048 || !HEADER_NAME.matcher(name).matches()) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if ("host".equals(lower) || "connection".equals(lower)
                        || "proxy-authorization".equals(lower) || "proxy-connection".equals(lower)
                        || "content-length".equals(lower) || "transfer-encoding".equals(lower)
                        || "upgrade".equals(lower)) continue;
                boolean hasControl = false;
                for (int index = 0; index < value.length(); index++) {
                    char current = value.charAt(index);
                    if (current == '\r' || current == '\n' || current == '\u0000'
                            || (Character.isISOControl(current) && current != '\t')) {
                        hasControl = true;
                        break;
                    }
                }
                if (hasControl) continue;
                totalChars += name.length() + value.length();
                if (totalChars > 16 * 1024) break;
                safe.put(name, value);
            }
            return safe.isEmpty() ? Collections.emptyMap()
                    : Collections.unmodifiableMap(safe);
        }
        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject(); o.put("stableId", stableId); o.put("providerId", providerId);
            o.put("title", title); o.put("mediaType", mediaType); o.put("year", year);
            o.put("summary", summary); o.put("posterUri", posterUri); o.put("creator", creator);
            o.put("resumeArtworkRef", resumeArtworkRef); o.put("imdbId", imdbId);
            o.put("detailUrl", detailUrl);
            o.put("releaseDate", releaseDate); o.put("rating", rating); o.put("logoUri", logoUri);
            o.put("logoHeaderOrigin", logoHeaderOrigin);
            JSONObject logoHeaderObject = new JSONObject();
            for (Map.Entry<String, String> entry : logoHeaders.entrySet()) {
                logoHeaderObject.put(entry.getKey(), entry.getValue());
            }
            o.put("logoHeaders", logoHeaderObject);
            JSONObject posterHeaderObject = new JSONObject();
            for (Map.Entry<String, String> entry : posterHeaders.entrySet()) {
                posterHeaderObject.put(entry.getKey(), entry.getValue());
            }
            o.put("posterHeaders", posterHeaderObject);
            o.put("providerFallbackArtworkUrl", providerFallbackArtworkUrl);
            o.put("malId", malId); return o;
        }
        static MediaMetadata fromJson(JSONObject o) throws JSONException {
            return new MediaMetadata(o.getString("stableId"), o.optString("providerId", ""),
                    o.getString("title"), o.getString("mediaType"), o.optString("year", ""),
                    o.optString("summary", ""), o.optString("posterUri", ""),
                    o.optString("creator", ""), o.optString("resumeArtworkRef", ""),
                    o.optString("imdbId", ""), optionalMalId(o),
                    o.optString("detailUrl", ""), o.optString("releaseDate", ""),
                    o.optString("rating", ""), o.optString("logoUri", ""),
                    optionalLogoHeaders(o), o.optString("logoHeaderOrigin", ""),
                    optionalPosterHeaders(o), o.optString("providerFallbackArtworkUrl", ""));
        }

        private static Map<String, String> optionalLogoHeaders(JSONObject o) throws JSONException {
            JSONObject headers = o.optJSONObject("logoHeaders");
            if (headers == null || headers.length() == 0) return Collections.emptyMap();
            if (headers.length() > MAX_HEADERS) throw new IllegalArgumentException("Too many logo headers.");
            LinkedHashMap<String, String> result = new LinkedHashMap<>();
            for (int index = 0; index < headers.length(); index++) {
                String name = headers.names().getString(index);
                result.put(name, headers.getString(name));
            }
            return result;
        }

        private static Map<String, String> optionalPosterHeaders(JSONObject o) throws JSONException {
            JSONObject headers = o.optJSONObject("posterHeaders");
            if (headers == null || headers.length() == 0) return Collections.emptyMap();
            if (headers.length() > MAX_HEADERS) {
                throw new IllegalArgumentException("Too many poster headers.");
            }
            LinkedHashMap<String, String> result = new LinkedHashMap<>();
            for (int index = 0; index < headers.length(); index++) {
                String name = headers.names().getString(index);
                result.put(name, headers.getString(name));
            }
            return result;
        }

        private static int optionalMalId(JSONObject o) throws JSONException {
            Object value = o.opt("malId");
            if (value == null || value == JSONObject.NULL) return 0;
            if (!(value instanceof Number)) throw new IllegalArgumentException("Invalid MAL ID.");
            double number = ((Number) value).doubleValue();
            if (Double.isNaN(number) || Double.isInfinite(number) || number < 0d
                    || number > Integer.MAX_VALUE || number != Math.rint(number)) {
                throw new IllegalArgumentException("Invalid MAL ID.");
            }
            return (int) number;
        }
    }

    public static final class EpisodeMetadata {
        static final EpisodeMetadata EMPTY = new EpisodeMetadata("", "", -1, -1);
        public final String id, title, artworkRef, tmdbStillUrl, providerArtworkUrl,
                providerArtworkHeaderOrigin,
                airDate, rating, overview;
        /** Season and episode numbers are conventional one-based values; -1 means unknown. */
        public final int season, number;
        public EpisodeMetadata(String id, String title, int season, int number) {
            this(id, title, season, number, "", "", "");
        }
        public EpisodeMetadata(String id, String title, int season, int number, String artworkRef) {
            this(id, title, season, number, artworkRef, "", "");
        }
        public EpisodeMetadata(String id, String title, int season, int number, String artworkRef,
                String airDate, String rating) {
            this(id, title, season, number, artworkRef, airDate, rating, "");
        }
        public EpisodeMetadata(String id, String title, int season, int number, String artworkRef,
                String airDate, String rating, String overview) {
            this(id, title, season, number, artworkRef, airDate, rating, overview, "");
        }
        public EpisodeMetadata(String id, String title, int season, int number, String artworkRef,
                String airDate, String rating, String overview, String tmdbStillUrl) {
            this(id, title, season, number, artworkRef, airDate, rating, overview,
                    tmdbStillUrl, "");
        }
        public EpisodeMetadata(String id, String title, int season, int number, String artworkRef,
                String airDate, String rating, String overview, String tmdbStillUrl,
                String providerArtworkUrl) {
            this.id = id == null || id.isEmpty() ? "" : identity(id, "episodeId", 256);
            this.title = optional(title, "episodeTitle", 512);
            if (season < -1 || season > 999 || number < -1 || number > 9999) {
                throw new IllegalArgumentException("Episode numbering is outside supported bounds.");
            }
            this.season = season; this.number = number;
            String retainedArtwork = optional(artworkRef, "episode artwork reference", 200);
            if (!retainedArtwork.isEmpty() && !isSafeLibraryArtworkReference(retainedArtwork)) {
                throw new IllegalArgumentException("Episode artwork must use a retained local reference.");
            }
            this.artworkRef = retainedArtwork;
            String safeTmdbStill = optional(tmdbStillUrl, "TMDB episode still URL", 512);
            if (!safeTmdbStill.isEmpty() && !isSafeTmdbEpisodeArtworkUrl(safeTmdbStill)) {
                throw new IllegalArgumentException("Episode still URL must use the TMDB image host.");
            }
            this.tmdbStillUrl = safeTmdbStill;
            String safeProviderArtwork = optional(providerArtworkUrl,
                    "provider episode artwork URL", 2048);
            if (!safeProviderArtwork.isEmpty()
                    && !isSafeProviderEpisodeArtworkUrl(safeProviderArtwork)) {
                throw new IllegalArgumentException("Provider episode artwork URL is invalid.");
            }
            this.providerArtworkUrl = safeProviderArtwork;
            this.providerArtworkHeaderOrigin = safeProviderArtwork;
            this.airDate = optional(airDate, "episode air date", 128);
            this.rating = MediaMetadata.optionalNumericRating(rating);
            this.overview = optional(overview, "episode overview", 5000);
        }
        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject(); o.put("id", id); o.put("title", title);
            o.put("season", season); o.put("number", number);
            o.put("artworkRef", artworkRef); o.put("airDate", airDate);
            o.put("rating", rating); o.put("overview", overview);
            o.put("tmdbStillUrl", tmdbStillUrl);
            o.put("providerArtworkUrl", providerArtworkUrl); return o;
        }
        static EpisodeMetadata fromJson(JSONObject o) throws JSONException {
            if (o == null) return EMPTY;
            return new EpisodeMetadata(o.optString("id", ""), o.optString("title", ""),
                    o.optInt("season", -1), o.optInt("number", -1),
                    o.optString("artworkRef", ""), o.optString("airDate", ""),
                    o.optString("rating", ""), o.optString("overview", ""),
                    o.optString("tmdbStillUrl", ""),
                    o.optString("providerArtworkUrl", ""));
        }
    }

    /** Bounded provider episode display data retained separately from the capped autoplay queue. */
    public static final class EpisodeCatalogueItem {
        public final EpisodeMetadata episode;
        /** Opaque provider payload used only to resolve this episode after explicit selection. */
        public final String providerData;

        /** Alternative-only descriptor: no manufactured provider payload. */
        public final boolean alternativeOnly;
        public EpisodeCatalogueItem(EpisodeMetadata episode, String providerData) {
            this(episode, providerData, false);
        }
        public EpisodeCatalogueItem(EpisodeMetadata episode, String providerData, boolean alternativeOnly) {
            if (episode == null || episode.id.isEmpty()) {
                throw new IllegalArgumentException("A catalogue episode needs a stable identity.");
            }
            this.episode = episode;
            String opaque = providerData == null ? "" : providerData;
            if (opaque.length() > MAX_QUEUE_PROVIDER_DATA_CHARS)
                throw new IllegalArgumentException("Catalogue provider data is too large.");
            this.providerData = opaque;
            this.alternativeOnly = alternativeOnly && opaque.trim().isEmpty();
        }

        public boolean isPlayable() { return alternativeOnly || !providerData.trim().isEmpty(); }

        int serializedSizeBytes() {
            try {
                return toJson().toString().getBytes(StandardCharsets.UTF_8).length;
            } catch (JSONException impossible) {
                throw new IllegalStateException("Episode catalogue metadata could not be encoded.");
            }
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("episode", episode.toJson());
            o.put("providerData", providerData);
            if (alternativeOnly) o.put("alternativeOnly", true);
            return o;
        }

        static EpisodeCatalogueItem fromJson(JSONObject o) throws JSONException {
            return new EpisodeCatalogueItem(EpisodeMetadata.fromJson(o.optJSONObject("episode")),
                    o.optString("providerData", ""), o.optBoolean("alternativeOnly", false));
        }
    }

    public static final class Subtitle implements HasId {
        public final String id, label, language, uri, mimeType;
        public final Map<String, String> headers;
        public final int selectionFlags;
        public Subtitle(String id, String label, String language, String uri, String mimeType, int selectionFlags) {
            this(id, label, language, uri, mimeType, selectionFlags, Collections.emptyMap());
        }
        public Subtitle(String id, String label, String language, String uri, String mimeType,
                int selectionFlags, Map<String, String> headers) {
            this.id = identity(id, "subtitle id", 160);
            this.label = required(label, "subtitle label", 200);
            this.language = optional(language, "subtitle language", 64);
            this.uri = safeUri(uri).toString();
            this.mimeType = mime(mimeType, true);
            this.headers = PlaybackRequest.headers(headers);
            if ((selectionFlags & ~7) != 0) throw new IllegalArgumentException("Invalid subtitle flags.");
            this.selectionFlags = selectionFlags;
        }
        @Override public String id() { return id; }
        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject(); o.put("id", id); o.put("label", label);
            o.put("language", language); o.put("uri", uri); o.put("mimeType", mimeType);
            o.put("selectionFlags", selectionFlags);
            JSONObject h = new JSONObject();
            for (Map.Entry<String, String> entry : headers.entrySet()) h.put(entry.getKey(), entry.getValue());
            o.put("headers", h);
            return o;
        }
        static Subtitle fromJson(JSONObject o) throws JSONException {
            Map<String, String> headers = new LinkedHashMap<>();
            JSONObject h = o.optJSONObject("headers");
            if (h != null) {
                if (h.length() > MAX_HEADERS) throw new IllegalArgumentException("Too many request headers.");
                JSONArray names = h.names();
                if (names != null) for (int i = 0; i < names.length(); i++) {
                    String name = names.getString(i);
                    headers.put(name, h.getString(name));
                }
            }
            return new Subtitle(o.getString("id"), o.getString("label"), o.optString("language", ""),
                    o.getString("uri"), o.getString("mimeType"), o.optInt("selectionFlags", 0), headers);
        }
    }

    /** A separate audio file supplied alongside a CS3 video link. URLs are never displayed. */
    public static final class AudioTrack implements HasId {
        public final String id;
        public final String uri;
        public final Map<String, String> headers;

        public AudioTrack(String id, String uri, Map<String, String> headers) {
            this.id = identity(id, "audio track id", 160);
            this.uri = safeUri(uri).toString();
            this.headers = PlaybackRequest.headers(headers);
        }

        @Override public String id() { return id; }
        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("uri", uri);
            JSONObject h = new JSONObject();
            for (Map.Entry<String, String> entry : headers.entrySet()) h.put(entry.getKey(), entry.getValue());
            o.put("headers", h);
            return o;
        }

        static AudioTrack fromJson(JSONObject o) throws JSONException {
            Map<String, String> headers = new LinkedHashMap<>();
            JSONObject h = o.optJSONObject("headers");
            if (h != null) {
                if (h.length() > MAX_HEADERS) throw new IllegalArgumentException("Too many request headers.");
                JSONArray names = h.names();
                if (names != null) for (int i = 0; i < names.length(); i++) {
                    String name = names.getString(i);
                    headers.put(name, h.getString(name));
                }
            }
            return new AudioTrack(o.getString("id"), o.getString("uri"), headers);
        }
    }

    /** Subtitle requests keep their own headers, which playback scopes to the subtitle resource. */
    public static final class Source implements HasId {
        public final String id, uri, mimeType;
        public volatile String label;
        /** Original provider-declared fields retained across in-process Source copies. */
        public volatile boolean providerLinkMetadataAvailable;
        public volatile String providerLinkName = "";
        public volatile String providerLinkSource = "";
        public volatile int providerLinkQuality;
        public volatile String providerLinkFormat = "";
        public volatile String providerAttribution = "";
        /** Unsupported provider subtitle candidates for a visible player diagnostic. */
        public volatile int unsupportedSubtitleCount;
        public final Map<String, String> headers;
        public volatile List<Subtitle> subtitles;
        public volatile List<AudioTrack> audioTracks;
        /** Ephemeral provider hook seed; it is intentionally excluded from the request JSON. */
        public Cs3PlaybackHooks cs3PlaybackHooks;
        /** In-process only. A serialized token cannot restore this authority. */
        public com.auras.orbit.extensions.IsolatedPlaybackCapability isolatedPlayback;
        /** Exact in-process registration and payload; never serialized. */
        public ResolvedProviderTarget playbackOwner;
        public boolean fromPlaybackCache;
        public Source(String id, String label, String uri, String mimeType,
                Map<String, String> headers, List<Subtitle> subtitles) {
            this(id, label, uri, mimeType, headers, subtitles, Collections.emptyList(), null);
        }
        public Source(String id, String label, String uri, String mimeType,
                Map<String, String> headers, List<Subtitle> subtitles, List<AudioTrack> audioTracks) {
            this(id, label, uri, mimeType, headers, subtitles, audioTracks, null);
        }
        public Source(String id, String label, String uri, String mimeType,
                Map<String, String> headers, List<Subtitle> subtitles, List<AudioTrack> audioTracks,
                Cs3PlaybackHooks cs3PlaybackHooks) {
            this.id = identity(id, "source id", 160);
            this.label = required(label, "source label", 200);
            this.uri = safeUri(uri).toString();
            this.mimeType = mimeType == null || mimeType.trim().isEmpty() ? "" : mime(mimeType, false);
            this.headers = PlaybackRequest.headers(headers);
            this.subtitles = immutableList(subtitles, MAX_SUBTITLES, "subtitles");
            this.audioTracks = immutableList(audioTracks, MAX_AUDIO_TRACKS, "audioTracks");
            this.cs3PlaybackHooks = cs3PlaybackHooks;
            ensureUnique(this.subtitles, "subtitle id");
            ensureUnique(this.audioTracks, "audio track id");
        }
        @Override public String id() { return id; }
        public synchronized void setProviderLinkMetadata(String linkName, String source,
                int quality, String format, String providerName) {
            providerLinkName = optional(linkName, "provider link name", 512);
            providerLinkSource = optional(source, "provider link source", 512);
            providerLinkQuality = quality;
            providerLinkFormat = optional(format, "provider link format", 255);
            providerAttribution = optional(providerName, "provider attribution", 512);
            providerLinkMetadataAvailable = true;
            label = ProviderLinkLabelFormatter.format(providerLinkName, providerLinkSource,
                    providerLinkQuality, providerLinkFormat, providerAttribution, uri).mainLabel;
        }
        public ProviderLinkLabelFormatter.DisplayParts providerLinkDisplayParts() {
            if (!providerLinkMetadataAvailable) return null;
            return ProviderLinkLabelFormatter.format(providerLinkName, providerLinkSource,
                    providerLinkQuality, providerLinkFormat, providerAttribution, uri);
        }
        /** Stable, bounded identity derived only from provider-declared link metadata. */
        public synchronized String stableProviderLinkFingerprint() {
            if (!providerLinkMetadataAvailable) return "";
            String name = fingerprintPart(providerLinkName);
            String source = fingerprintPart(providerLinkSource);
            String format = fingerprintPart(providerLinkFormat);
            if (name.isEmpty() && source.isEmpty() && format.isEmpty() && providerLinkQuality <= 0)
                return "";
            String material = "orbit-provider-link-v1\n"
                    + name.length() + ":" + name + "\n"
                    + source.length() + ":" + source + "\n"
                    + providerLinkQuality + "\n"
                    + format.length() + ":" + format;
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(material.getBytes(StandardCharsets.UTF_8));
                StringBuilder result = new StringBuilder("pl1-");
                for (byte value : digest) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
                return result.toString();
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("SHA-256 is unavailable", impossible);
            }
        }

        private static String fingerprintPart(String value) {
            if (value == null || value.trim().isEmpty()) return "";
            return value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        }
        private void copyProviderLinkMetadata(Source source) {
            if (source != null && source.providerLinkMetadataAvailable) {
                setProviderLinkMetadata(source.providerLinkName, source.providerLinkSource,
                        source.providerLinkQuality, source.providerLinkFormat,
                        source.providerAttribution);
            }
        }
        private synchronized void mergeProviderMetadata(Source incoming) {
            if (incoming == null) return;
            if (incoming.label != null && !incoming.label.isEmpty()) label = incoming.label;
            if (incoming.providerLinkMetadataAvailable) copyProviderLinkMetadata(incoming);
            unsupportedSubtitleCount = Math.max(unsupportedSubtitleCount,
                    incoming.unsupportedSubtitleCount);
            mergeProviderSubtitles(incoming.subtitles);
            mergeProviderAudioTracks(incoming.audioTracks);
            if (cs3PlaybackHooks == null) cs3PlaybackHooks = incoming.cs3PlaybackHooks;
        }
        private synchronized void mergeProviderSubtitles(List<Subtitle> incoming) {
            if (incoming == null || incoming.isEmpty()) return;
            LinkedHashMap<String, Subtitle> merged = new LinkedHashMap<>();
            for (Subtitle subtitle : subtitles) merged.put(subtitle.id, subtitle);
            for (Subtitle subtitle : incoming) {
                if (merged.size() >= MAX_SUBTITLES) break;
                if (subtitle != null) merged.putIfAbsent(subtitle.id, subtitle);
            }
            subtitles = immutableList(new ArrayList<>(merged.values()), MAX_SUBTITLES, "subtitles");
        }
        public synchronized void addSubtitles(List<Subtitle> incoming) {
            mergeProviderSubtitles(incoming);
        }
        private synchronized void mergeProviderAudioTracks(List<AudioTrack> incoming) {
            if (incoming == null || incoming.isEmpty()) return;
            LinkedHashMap<String, AudioTrack> merged = new LinkedHashMap<>();
            for (AudioTrack track : audioTracks) merged.put(track.id, track);
            for (AudioTrack track : incoming) {
                if (merged.size() >= MAX_AUDIO_TRACKS) break;
                if (track != null) merged.putIfAbsent(track.id, track);
            }
            audioTracks = immutableList(new ArrayList<>(merged.values()), MAX_AUDIO_TRACKS,
                    "audioTracks");
        }
        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject(); o.put("id", id); o.put("label", label);
            o.put("uri", uri); o.put("mimeType", mimeType);
            o.put("providerLinkMetadataAvailable", providerLinkMetadataAvailable);
            if (providerLinkMetadataAvailable) {
                o.put("providerLinkName", providerLinkName);
                o.put("providerLinkSource", providerLinkSource);
                o.put("providerLinkQuality", providerLinkQuality);
                o.put("providerLinkFormat", providerLinkFormat);
                o.put("providerAttribution", providerAttribution);
            }
            JSONObject h = new JSONObject(); for (Map.Entry<String, String> entry : headers.entrySet()) h.put(entry.getKey(), entry.getValue());
            o.put("headers", h); JSONArray caps = new JSONArray();
            for (Subtitle subtitle : subtitles) caps.put(subtitle.toJson()); o.put("subtitles", caps);
            o.put("unsupportedSubtitleCount", unsupportedSubtitleCount);
            JSONArray audio = new JSONArray();
            for (AudioTrack track : audioTracks) audio.put(track.toJson());
            o.put("audioTracks", audio);
            return o;
        }
        static Source fromJson(JSONObject o) throws JSONException {
            Map<String, String> headers = new LinkedHashMap<>();
            JSONObject h = o.optJSONObject("headers");
            if (h != null) {
                if (h.length() > MAX_HEADERS) throw new IllegalArgumentException("Too many request headers.");
                JSONArray names = h.names(); if (names != null) for (int i = 0; i < names.length(); i++) {
                    String name = names.getString(i); headers.put(name, h.getString(name));
                }
            }
            List<Subtitle> subtitles = new ArrayList<>(); JSONArray a = o.optJSONArray("subtitles");
            if (a != null) {
                if (a.length() > MAX_SUBTITLES) throw new IllegalArgumentException("Too many subtitles.");
                for (int i = 0; i < a.length(); i++) subtitles.add(Subtitle.fromJson(a.getJSONObject(i)));
            }
            List<AudioTrack> audioTracks = new ArrayList<>();
            JSONArray audio = o.optJSONArray("audioTracks");
            if (audio != null) {
                if (audio.length() > MAX_AUDIO_TRACKS) throw new IllegalArgumentException("Too many audio tracks.");
                for (int i = 0; i < audio.length(); i++) audioTracks.add(AudioTrack.fromJson(audio.getJSONObject(i)));
            }
            Source source = new Source(o.getString("id"), o.getString("label"), o.getString("uri"),
                    o.optString("mimeType", ""), headers, subtitles, audioTracks);
            if (o.optBoolean("providerLinkMetadataAvailable", false)) {
                source.setProviderLinkMetadata(o.optString("providerLinkName", ""),
                        o.optString("providerLinkSource", ""),
                        o.optInt("providerLinkQuality", 0),
                        o.optString("providerLinkFormat", ""),
                        o.optString("providerAttribution", ""));
            }
            source.unsupportedSubtitleCount = Math.max(0, Math.min(MAX_REJECTED_PROVIDER_SUBTITLES,
                    o.optInt("unsupportedSubtitleCount", 0)));
            return source;
        }
    }

    public static final class SkipSegment implements HasId {
        public final String id, kind, label;
        public final long startMs, endMs;
        public SkipSegment(String id, String kind, String label, long startMs, long endMs) {
            this.id = identity(id, "skip segment id", 160);
            this.kind = required(kind, "skip segment kind", 32).toLowerCase(Locale.ROOT);
            if (!("intro".equals(this.kind) || "recap".equals(this.kind) || "credits".equals(this.kind))) {
                throw new IllegalArgumentException("Unsupported skip segment kind.");
            }
            this.label = required(label, "skip segment label", 100);
            if (startMs < 0 || endMs <= startMs || endMs > MAX_SKIP_TIME_MS) {
                throw new IllegalArgumentException("Skip segment timing is outside supported bounds.");
            }
            this.startMs = startMs; this.endMs = endMs;
        }
        @Override public String id() { return id; }
        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject(); o.put("id", id); o.put("kind", kind); o.put("label", label);
            o.put("startMs", startMs); o.put("endMs", endMs); return o;
        }
        static SkipSegment fromJson(JSONObject o) throws JSONException {
            return new SkipSegment(o.getString("id"), o.getString("kind"), o.getString("label"),
                    o.getLong("startMs"), o.getLong("endMs"));
        }
    }

    public static final class QueueItem implements HasId {
        public final String id;
        /** Provider and opaque episode payload used only while resolving a lazy descriptor. */
        public final String providerId;
        public final String providerData;
        public final boolean alternativeOnly;
        public final MediaMetadata media;
        public final EpisodeMetadata episode;
        public final List<Source> sources;
        public final String defaultSourceId;
        public final List<SkipSegment> skipSegments;
        public QueueItem(String id, MediaMetadata media, EpisodeMetadata episode, List<Source> sources,
                String defaultSourceId, List<SkipSegment> skipSegments) {
            this(id, media, episode, sources, defaultSourceId, skipSegments, "", "", false);
        }
        /** Creates an unresolved provider episode; stream links are fetched only when needed. */
        public QueueItem(String id, String providerId, String providerData, MediaMetadata media,
                EpisodeMetadata episode, List<SkipSegment> skipSegments) {
            this(id, providerId, providerData, media, episode, skipSegments, false);
        }
        public QueueItem(String id, String providerId, String providerData, MediaMetadata media,
                EpisodeMetadata episode, List<SkipSegment> skipSegments, boolean alternativeOnly) {
            this(id, media, episode, Collections.emptyList(), "", skipSegments,
                    providerId, providerData, alternativeOnly);
        }
        private QueueItem(String id, MediaMetadata media, EpisodeMetadata episode,
                List<Source> sources, String defaultSourceId, List<SkipSegment> skipSegments,
                String providerId, String providerData, boolean alternativeOnly) {
            this.id = identity(id, "queue item id", 160);
            if (media == null) throw new IllegalArgumentException("Media metadata is required.");
            this.media = media; this.episode = episode == null ? EpisodeMetadata.EMPTY : episode;
            this.sources = immutableSources(sources);
            this.providerId = optional(providerId, "providerId", 256);
            String opaqueData = providerData == null ? "" : providerData;
            if (opaqueData.length() > MAX_QUEUE_PROVIDER_DATA_CHARS) {
                throw new IllegalArgumentException("Queued provider episode data is too large.");
            }
            this.providerData = opaqueData;
            this.alternativeOnly = alternativeOnly && opaqueData.trim().isEmpty() && !this.episode.id.isEmpty();
            if (this.sources.isEmpty()) {
                if (this.providerId.isEmpty() || (this.providerData.trim().isEmpty() && !this.alternativeOnly)) {
                    throw new IllegalArgumentException("A lazy episode needs provider and episode data.");
                }
                this.defaultSourceId = "";
            } else {
                if (!this.providerId.isEmpty() || !this.providerData.isEmpty()) {
                    throw new IllegalArgumentException("A resolved episode cannot retain provider payload data.");
                }
                this.defaultSourceId = identity(defaultSourceId, "defaultSourceId", 160);
                if (!containsSource(this.sources, this.defaultSourceId)) {
                    throw new IllegalArgumentException("Invalid default source.");
                }
            }
            this.skipSegments = immutableList(skipSegments, 200, "skipSegments");
            ensureUnique(this.sources, "source id"); ensureUnique(this.skipSegments, "skip segment id");
        }
        public boolean isLazy() { return sources.isEmpty(); }
        @Override public String id() { return id; }
        public int serializedSizeBytes(MediaMetadata sharedMedia) {
            try {
                return toJson(sharedMedia).toString().getBytes(StandardCharsets.UTF_8).length;
            } catch (JSONException impossible) {
                throw new IllegalStateException("Episode queue metadata could not be encoded.");
            }
        }
        JSONObject toJson(MediaMetadata sharedMedia) throws JSONException {
            JSONObject o = new JSONObject(); o.put("id", id);
            if (media == sharedMedia) o.put("sharedMedia", true);
            else o.put("media", media.toJson());
            o.put("episode", episode.toJson()); o.put("sources", sourcesToJson(sources));
            o.put("defaultSourceId", defaultSourceId); o.put("providerId", providerId);
            o.put("providerData", providerData);
            if (alternativeOnly) o.put("alternativeOnly", true);
            JSONArray skips = new JSONArray();
            for (SkipSegment segment : skipSegments) skips.put(segment.toJson()); o.put("skipSegments", skips); return o;
        }
        static QueueItem fromJson(JSONObject o, MediaMetadata sharedMedia) throws JSONException {
            JSONArray sourceArray = o.optJSONArray("sources");
            List<Source> sources = sourceArray == null || sourceArray.length() == 0
                    ? Collections.emptyList() : parseSources(sourceArray);
            List<SkipSegment> skips = new ArrayList<>(); JSONArray a = o.optJSONArray("skipSegments");
            if (a != null) {
                if (a.length() > 200) throw new IllegalArgumentException("Too many skip segments.");
                for (int i = 0; i < a.length(); i++) skips.add(SkipSegment.fromJson(a.getJSONObject(i)));
            }
            MediaMetadata itemMedia = o.optBoolean("sharedMedia", false)
                    ? sharedMedia : MediaMetadata.fromJson(o.getJSONObject("media"));
            EpisodeMetadata episode = EpisodeMetadata.fromJson(o.optJSONObject("episode"));
            if (sources.isEmpty()) {
                return new QueueItem(o.getString("id"), o.optString("providerId", ""),
                        o.optString("providerData", ""), itemMedia, episode, skips,
                        o.optBoolean("alternativeOnly", false));
            }
            return new QueueItem(o.getString("id"), itemMedia, episode, sources,
                    o.getString("defaultSourceId"), skips);
        }
    }
}
