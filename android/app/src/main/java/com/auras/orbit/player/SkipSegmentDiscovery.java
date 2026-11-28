package com.auras.orbit.player;

import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Optional, bounded lookup for community skip intervals. Failures never block playback. */
public final class SkipSegmentDiscovery {
    private static final String ENDPOINT = "https://api.introdb.app/segments";
    private static final String ANISKIP_ENDPOINT = "https://api.aniskip.com/v2/skip-times/";
    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 3500;
    private static final int TOTAL_LOOKUP_TIMEOUT_MS = 10_000;
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_CACHE_ENTRIES = 128;
    private static final int MAX_ANISKIP_RESULTS = 128;
    private static final double MAX_ANISKIP_DURATION_DIFFERENCE_SECONDS = 2d;
    private static final long RESULT_TTL_MS = TimeUnit.HOURS.toMillis(12);
    private static final long EMPTY_TTL_MS = TimeUnit.MINUTES.toMillis(30);
    private static final long MAX_SEGMENT_END_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long MIN_SEGMENT_LENGTH_MS = 1000L;

    private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(
            1, 2, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), runnable -> {
                Thread thread = new Thread(runnable, "orbit-skip-segment-lookup");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, CacheEntry> CACHE =
            new LinkedHashMap<>(32, 0.75f, true);

    private SkipSegmentDiscovery() { }

    public interface Callback {
        void onSegments(List<PlaybackRequest.SkipSegment> segments);
    }

    /**
     * Schedules a lookup. Only a typed IMDb ID is accepted; unsupported identity or type returns
     * an empty result asynchronously. Callback delivery uses the supplied executor.
     */
    public static Future<?> fetch(String imdbId, String mediaType, int season, int episode,
            Executor callbackExecutor, Callback callback) {
        if (callbackExecutor == null || callback == null) return null;
        Query query = Query.create(imdbId, mediaType, season, episode);
        if (query == null) return deliverEmpty(callbackExecutor, callback);
        return fetchWithCache(query.key, callbackExecutor, callback, () -> fetchIntroDbNow(query));
    }

    /** Looks up AniSkip only when a supplied MAL ID and known on-demand duration are available. */
    public static Future<?> fetchAniSkip(int malId, int episodeNumber, long durationMs,
            Executor callbackExecutor, Callback callback) {
        if (callbackExecutor == null || callback == null) return null;
        AniSkipQuery query = AniSkipQuery.create(malId, episodeNumber, durationMs);
        if (query == null) return deliverEmpty(callbackExecutor, callback);
        return fetchWithCache(query.key, callbackExecutor, callback, () -> fetchAniSkipNow(query));
    }

    private static Future<?> deliverEmpty(Executor callbackExecutor, Callback callback) {
        CancellationGate cancellation = new CancellationGate();
        FutureTask<Void> task = cancellableTask(cancellation,
                () -> deliver(callbackExecutor, callback, Collections.emptyList(), cancellation));
        task.run();
        return task;
    }

    private static Future<?> fetchWithCache(String key, Executor callbackExecutor,
            Callback callback, Lookup lookup) {
        CancellationGate cancellation = new CancellationGate();
        List<PlaybackRequest.SkipSegment> cached = cached(key);
        if (cached != null) {
            FutureTask<Void> cachedTask = cancellableTask(cancellation,
                    () -> deliver(callbackExecutor, callback, cached, cancellation));
            cachedTask.run();
            return cachedTask;
        }
        FutureTask<Void> task = cancellableTask(cancellation, () -> {
            if (shouldStop(cancellation)) return;
            List<PlaybackRequest.SkipSegment> result;
            try {
                result = lookup.fetch();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (InterruptedIOException interruptedIo) {
                if (!(interruptedIo instanceof SocketTimeoutException)) {
                    Thread.currentThread().interrupt();
                    return;
                }
                result = null;
            } catch (Exception ignored) {
                // Network and optional metadata failures do not affect playback or enter cache.
                result = null;
            }
            if (shouldStop(cancellation)) return;
            List<PlaybackRequest.SkipSegment> callbackResult = result == null
                    ? Collections.emptyList() : result;
            if (shouldStop(cancellation)) return;
            deliver(callbackExecutor, callback, callbackResult, cancellation,
                    result == null ? null : key);
        });
        try {
            EXECUTOR.execute(task);
            return task;
        } catch (RejectedExecutionException busy) {
            FutureTask<Void> rejectedTask = cancellableTask(cancellation,
                    () -> deliver(callbackExecutor, callback, Collections.emptyList(), cancellation));
            rejectedTask.run();
            return rejectedTask;
        }
    }

    private static List<PlaybackRequest.SkipSegment> fetchIntroDbNow(Query query) throws Exception {
        HttpURLConnection connection = null;
        long deadlineMs = SystemClock.elapsedRealtime() + TOTAL_LOOKUP_TIMEOUT_MS;
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            URL url = new URL(query.url);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            int remainingTimeoutMs = remainingTimeoutMs(deadlineMs);
            if (remainingTimeoutMs <= 0) return null;
            connection.setReadTimeout(remainingTimeoutMs);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "AurasOrbit/Android");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            if (remainingTimeoutMs(deadlineMs) <= 0) return null;
            String contentType = connection.getContentType();
            if (contentType == null
                    || !contentType.toLowerCase(Locale.ROOT).startsWith("application/json")) {
                return null;
            }
            remainingTimeoutMs = remainingTimeoutMs(deadlineMs);
            if (remainingTimeoutMs <= 0) return null;
            connection.setReadTimeout(remainingTimeoutMs);
            byte[] bytes;
            try (InputStream input = connection.getInputStream()) {
                bytes = readBounded(connection, input, deadlineMs);
            }
            if (bytes == null || bytes.length == 0) return null;
            JSONObject root = new JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            if (!query.imdbId.equals(root.optString("imdb_id", ""))) return null;
            String returnedType = root.optString("media_type", "");
            Object movieValue = root.opt("is_movie");
            if (!query.apiType.equals(returnedType) || !(movieValue instanceof Boolean)
                    || ((Boolean) movieValue) != query.movie) {
                return null;
            }
            if (!query.movie) {
                Long returnedSeason = integer(root, "season");
                Long returnedEpisode = integer(root, "episode");
                if (returnedSeason == null || returnedEpisode == null
                        || returnedSeason != query.season || returnedEpisode != query.episode) {
                    return null;
                }
            }

            ArrayList<PlaybackRequest.SkipSegment> segments = new ArrayList<>(3);
            appendSegment(root, "intro", "intro", "Skip intro", segments);
            appendSegment(root, "recap", "recap", "Skip recap", segments);
            appendSegment(root, "outro", "credits", "Skip credits", segments);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (segments.isEmpty()) return Collections.emptyList();
            Collections.sort(segments, (left, right) -> Long.compare(left.startMs, right.startMs));
            return Collections.unmodifiableList(segments);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static List<PlaybackRequest.SkipSegment> fetchAniSkipNow(AniSkipQuery query)
            throws Exception {
        HttpURLConnection connection = null;
        long deadlineMs = SystemClock.elapsedRealtime() + TOTAL_LOOKUP_TIMEOUT_MS;
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            connection = (HttpURLConnection) new URL(query.url).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            int remainingTimeoutMs = remainingTimeoutMs(deadlineMs);
            if (remainingTimeoutMs <= 0) return null;
            connection.setReadTimeout(remainingTimeoutMs);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "AurasOrbit/Android");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            if (remainingTimeoutMs(deadlineMs) <= 0) return null;
            String contentType = connection.getContentType();
            if (contentType == null
                    || !contentType.toLowerCase(Locale.ROOT).startsWith("application/json")) {
                return null;
            }
            remainingTimeoutMs = remainingTimeoutMs(deadlineMs);
            if (remainingTimeoutMs <= 0) return null;
            connection.setReadTimeout(remainingTimeoutMs);
            byte[] bytes;
            try (InputStream input = connection.getInputStream()) {
                bytes = readBounded(connection, input, deadlineMs);
            }
            if (bytes == null || bytes.length == 0) return null;
            List<PlaybackRequest.SkipSegment> segments = parseAniSkipResponse(
                    new String(bytes, java.nio.charset.StandardCharsets.UTF_8), query.durationMs);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            return segments;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /** Parses AniSkip's response independently of transport so type and timing rules stay testable. */
    static List<PlaybackRequest.SkipSegment> parseAniSkipResponse(String responseBody,
            long durationMs) throws org.json.JSONException {
        if (responseBody == null || responseBody.isEmpty() || durationMs <= 0L) return null;
        JSONObject root = new JSONObject(responseBody);
        Object foundValue = root.opt("found");
        JSONArray results = root.optJSONArray("results");
        if (!(foundValue instanceof Boolean) || results == null
                || results.length() > MAX_ANISKIP_RESULTS) return null;
        if (!((Boolean) foundValue)) return Collections.emptyList();

        double durationSeconds = durationMs / 1000d;
        ArrayList<PlaybackRequest.SkipSegment> segments = new ArrayList<>();
        for (int index = 0; index < results.length(); index++) {
            JSONObject result = results.optJSONObject(index);
            if (result == null) continue;
            String skipType = result.optString("skipType", "").toLowerCase(Locale.ROOT);
            String kind;
            String label;
            if ("op".equals(skipType)) {
                kind = "intro";
                label = "Skip opening";
            } else if ("ed".equals(skipType)) {
                kind = "credits";
                label = "Skip ending";
            } else {
                continue;
            }
            Double resultDurationSeconds = decimal(result, "episodeLength");
            if (resultDurationSeconds == null || resultDurationSeconds <= 0d
                    || Math.abs(resultDurationSeconds - durationSeconds)
                            > MAX_ANISKIP_DURATION_DIFFERENCE_SECONDS) continue;
            JSONObject interval = result.optJSONObject("interval");
            if (interval == null) continue;
            Double startSeconds = decimal(interval, "startTime");
            Double endSeconds = decimal(interval, "endTime");
            if (startSeconds == null || endSeconds == null || startSeconds < 0d
                    || endSeconds <= startSeconds || endSeconds > durationSeconds) continue;
            long startMs = Math.round(startSeconds * 1000d);
            long endMs = Math.round(endSeconds * 1000d);
            if (startMs < 0L || endMs <= startMs || endMs > durationMs
                    || endMs - startMs < MIN_SEGMENT_LENGTH_MS) continue;
            try {
                segments.add(new PlaybackRequest.SkipSegment("aniskip:" + skipType + ":" + index,
                        kind, label, startMs, endMs));
            } catch (IllegalArgumentException invalid) {
                // A malformed interval is omitted without discarding valid results.
            }
        }
        if (segments.isEmpty()) return Collections.emptyList();
        Collections.sort(segments, (left, right) -> Long.compare(left.startMs, right.startMs));
        return Collections.unmodifiableList(segments);
    }

    private static void appendSegment(JSONObject root, String field, String kind, String label,
            List<PlaybackRequest.SkipSegment> output) {
        JSONObject segment = root.optJSONObject(field);
        if (segment == null) return;
        Long start = integer(segment, "start_ms");
        Long end = integer(segment, "end_ms");
        Double confidence = decimal(segment, "confidence");
        Long submissions = integer(segment, "submission_count");
        if (start == null || end == null || confidence == null || submissions == null
                || start < 0L || end <= start || end > MAX_SEGMENT_END_MS
                || end - start < MIN_SEGMENT_LENGTH_MS || confidence < 0.5d
                || confidence > 1.0d || submissions < 1L) return;
        try {
            output.add(new PlaybackRequest.SkipSegment("introdb:" + field, kind, label,
                    start, end));
        } catch (IllegalArgumentException invalid) {
            // Invalid intervals are omitted individually.
        }
    }

    private static Long integer(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Number)) return null;
        double number = ((Number) value).doubleValue();
        if (Double.isNaN(number) || Double.isInfinite(number) || number < 0d || number > Long.MAX_VALUE
                || number != Math.rint(number)) return null;
        return (long) number;
    }

    private static Double decimal(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Number)) return null;
        double number = ((Number) value).doubleValue();
        return !Double.isNaN(number) && !Double.isInfinite(number) ? number : null;
    }

    private static byte[] readBounded(HttpURLConnection connection, InputStream input,
            long deadlineMs) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream(4096);
        byte[] buffer = new byte[4096];
        int total = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int remainingTimeoutMs = remainingTimeoutMs(deadlineMs);
            if (remainingTimeoutMs <= 0) return null;
            connection.setReadTimeout(remainingTimeoutMs);
            int read = input.read(buffer);
            if (SystemClock.elapsedRealtime() >= deadlineMs) return null;
            if (read < 0) break;
            if (read == 0) continue;
            total += read;
            if (total > MAX_RESPONSE_BYTES) return null;
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static int remainingTimeoutMs(long deadlineMs) {
        long remaining = deadlineMs - SystemClock.elapsedRealtime();
        return remaining <= 0L ? 0 : (int) Math.min(READ_TIMEOUT_MS, remaining);
    }

    private static List<PlaybackRequest.SkipSegment> cached(String key) {
        synchronized (CACHE_LOCK) {
            CacheEntry entry = CACHE.get(key);
            if (entry == null) return null;
            if (SystemClock.elapsedRealtime() - entry.createdAtMs >= entry.ttlMs) {
                CACHE.remove(key);
                return null;
            }
            return entry.segments;
        }
    }

    private static void remember(String key, List<PlaybackRequest.SkipSegment> segments) {
        List<PlaybackRequest.SkipSegment> copy = segments == null || segments.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(segments));
        long ttl = copy.isEmpty() ? EMPTY_TTL_MS : RESULT_TTL_MS;
        synchronized (CACHE_LOCK) {
            CACHE.put(key, new CacheEntry(copy, SystemClock.elapsedRealtime(), ttl));
            while (CACHE.size() > MAX_CACHE_ENTRIES) {
                Iterator<String> oldest = CACHE.keySet().iterator();
                if (!oldest.hasNext()) break;
                oldest.next();
                oldest.remove();
            }
        }
    }

    private static boolean shouldStop(CancellationGate cancellation) {
        return Thread.currentThread().isInterrupted() || cancellation.isCancelled();
    }

    private static FutureTask<Void> cancellableTask(CancellationGate cancellation, Runnable action) {
        return new FutureTask<Void>(action, null) {
            @Override public boolean cancel(boolean mayInterruptIfRunning) {
                boolean deliveryCancelled = cancellation.cancel();
                return super.cancel(mayInterruptIfRunning) || deliveryCancelled;
            }

            @Override public boolean isCancelled() {
                return cancellation.isCancelled() || super.isCancelled();
            }
        };
    }

    private static void deliver(Executor executor, Callback callback,
            List<PlaybackRequest.SkipSegment> segments, CancellationGate cancellation) {
        deliver(executor, callback, segments, cancellation, null);
    }

    private static void deliver(Executor executor, Callback callback,
            List<PlaybackRequest.SkipSegment> segments, CancellationGate cancellation,
            String successfulCacheKey) {
        try {
            executor.execute(() -> {
                cancellation.runIfActive(() -> {
                    if (successfulCacheKey != null && !Thread.currentThread().isInterrupted()) {
                        remember(successfulCacheKey, segments);
                    }
                    try {
                        callback.onSegments(segments == null ? Collections.emptyList() : segments);
                    } catch (RuntimeException ignored) {
                        // UI teardown can race an optional lookup callback.
                    }
                });
            });
        } catch (RuntimeException ignored) {
            // The receiving activity may already have shut down its callback executor.
        }
    }

    private static final class CancellationGate {
        private boolean cancelled;
        private boolean delivered;

        synchronized boolean cancel() {
            if (cancelled || delivered) return false;
            cancelled = true;
            return true;
        }

        synchronized boolean isCancelled() { return cancelled; }

        synchronized void runIfActive(Runnable action) {
            if (cancelled || action == null) return;
            delivered = true;
            action.run();
        }
    }

    private interface Lookup {
        List<PlaybackRequest.SkipSegment> fetch() throws Exception;
    }

    private static final class CacheEntry {
        final List<PlaybackRequest.SkipSegment> segments;
        final long createdAtMs;
        final long ttlMs;

        CacheEntry(List<PlaybackRequest.SkipSegment> segments, long createdAtMs, long ttlMs) {
            this.segments = segments;
            this.createdAtMs = createdAtMs;
            this.ttlMs = ttlMs;
        }
    }

    private static final class Query {
        final String imdbId;
        final String apiType;
        final boolean movie;
        final int season;
        final int episode;
        final String key;
        final String url;

        private Query(String imdbId, String apiType, boolean movie, int season, int episode) {
            this.imdbId = imdbId;
            this.apiType = apiType;
            this.movie = movie;
            this.season = season;
            this.episode = episode;
            this.key = imdbId + ":" + apiType + ":" + season + ":" + episode;
            this.url = ENDPOINT + "?imdb_id=" + imdbId + (movie
                    ? "&is_movie=true" : "&season=" + season + "&episode=" + episode);
        }

        static Query create(String imdbId, String mediaType, int season, int episode) {
            if (imdbId == null || !imdbId.matches("tt[0-9]{7,8}")) return null;
            String type = mediaType == null ? "" : mediaType.trim().toLowerCase(Locale.ROOT);
            if ("movie".equals(type) || "movies".equals(type)) {
                return new Query(imdbId, "movie", true, 0, 0);
            }
            if (("series".equals(type) || "tv".equals(type) || "anime".equals(type))
                    && season >= 1 && season <= 999 && episode >= 1 && episode <= 9999) {
                return new Query(imdbId, "tv", false, season, episode);
            }
            return null;
        }
    }

    private static final class AniSkipQuery {
        final int malId;
        final int episodeNumber;
        final long durationMs;
        final double durationSeconds;
        final String key;
        final String url;

        private AniSkipQuery(int malId, int episodeNumber, long durationMs) {
            this.malId = malId;
            this.episodeNumber = episodeNumber;
            this.durationMs = durationMs;
            this.durationSeconds = durationMs / 1000d;
            this.key = "aniskip:" + malId + ":" + episodeNumber + ":" + durationMs;
            String episodeLength = String.format(Locale.ROOT, "%.3f", durationSeconds);
            this.url = ANISKIP_ENDPOINT + malId + "/" + episodeNumber
                    + "?types=op&types=ed&episodeLength=" + episodeLength;
        }

        static AniSkipQuery create(int malId, int episodeNumber, long durationMs) {
            if (malId <= 0 || episodeNumber < 1 || episodeNumber > 9999
                    || durationMs <= 0L || durationMs > MAX_SEGMENT_END_MS) return null;
            return new AniSkipQuery(malId, episodeNumber, durationMs);
        }
    }
}
