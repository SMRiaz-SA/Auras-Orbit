package com.auras.orbit.player;

import android.content.Context;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Fetches provider torrent metainfo through Orbit's guarded HTTP path, then stages it privately. */
public final class TorrentMetainfoFetcher {
    private static final int MAX_SOURCE_LENGTH = 16_384;
    private static final int MAX_REDIRECTS = 5;
    private static final long MAX_CALL_MILLIS = 60_000L;
    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int READ_TIMEOUT_MILLIS = 15_000;

    private TorrentMetainfoFetcher() { }

    /** A per-playback cancellation signal that also interrupts the active HTTP request. */
    public static final class Cancellation implements TorrentLibraryStore.StageCancellation {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile Call activeCall;

        public void cancel() {
            cancelled.set(true);
            Call call = activeCall;
            if (call != null) call.cancel();
        }

        @Override public boolean isCancelled() { return cancelled.get(); }

        private void attach(Call call) {
            activeCall = call;
            if (cancelled.get()) call.cancel();
        }

        private void clear(Call call) {
            if (activeCall == call) activeCall = null;
        }
    }

    /**
     * Fetches one remote .torrent file. The returned file is validated and lives in Orbit's
     * private staging directory. The URL and request headers are never written to disk or logs.
     */
    public static java.io.File fetchAndStage(Context context, String source,
            Map<String, String> providerHeaders, Cancellation cancellation) throws IOException {
        if (context == null || cancellation == null) throw new IOException("torrent source unavailable");
        URI current = safeHttpUri(source);
        LinkedHashMap<String, String> redirectHeaders = new LinkedHashMap<>();
        if (providerHeaders != null) {
            if (providerHeaders.size() > 64) throw new IOException("too many torrent request headers");
            redirectHeaders.putAll(providerHeaders);
        }
        requireCleartextPolicy(current, redirectHeaders);

        Dns pinnedDns = PlaybackDnsPinning.newDns(false);
        OkHttpClient client = new OkHttpClient.Builder()
                .dns(pinnedDns)
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .readTimeout(READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .build();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MAX_CALL_MILLIS);
        try {
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                checkCancelled(cancellation);
                requireCleartextPolicy(current, redirectHeaders);
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) throw new InterruptedIOException("torrent metainfo request timed out");

                Request.Builder request = new Request.Builder()
                        .url(current.toASCIIString())
                        .get()
                        .header("Accept-Encoding", "identity")
                        .header("User-Agent", "AurasOrbit/1.0");
                for (Map.Entry<String, String> header : redirectHeaders.entrySet()) {
                    if (header.getKey() == null || header.getValue() == null) {
                        throw new IOException("invalid torrent request header");
                    }
                    try {
                        request.header(header.getKey(), header.getValue());
                    } catch (IllegalArgumentException invalid) {
                        throw new IOException("invalid torrent request header", invalid);
                    }
                }
                Request builtRequest;
                try {
                    builtRequest = request.build();
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("invalid torrent request header", invalid);
                }
                // OkHttp does not invoke a custom Dns resolver for IP literals.
                try {
                    pinnedDns.lookup(builtRequest.url().host());
                } catch (IOException | RuntimeException denied) {
                    throw new IOException("torrent host has no permitted public address", denied);
                }

                Call call = client.newCall(builtRequest);
                call.timeout().timeout(remaining, TimeUnit.NANOSECONDS);
                cancellation.attach(call);
                try (Response response = call.execute()) {
                    checkCancelled(cancellation);
                    int code = response.code();
                    if (isRedirect(code)) {
                        if (hop == MAX_REDIRECTS) {
                            throw new IOException("torrent source redirected too many times");
                        }
                        String location = response.header("Location");
                        if (location == null || location.trim().isEmpty()) {
                            throw new IOException("torrent source returned an invalid redirect");
                        }
                        URI next;
                        try {
                            next = safeHttpUri(current.resolve(new URI(location)).toString());
                        } catch (URISyntaxException invalid) {
                            throw new IOException("torrent source returned an invalid redirect", invalid);
                        }
                        if ("https".equalsIgnoreCase(current.getScheme())
                                && "http".equalsIgnoreCase(next.getScheme())) {
                            throw new IOException("torrent source redirected to cleartext HTTP");
                        }
                        if (!sameOrigin(current, next)) redirectHeaders.clear();
                        current = next;
                        continue;
                    }
                    if (code != 200) throw new IOException("torrent source did not return a complete file");
                    String encoding = response.header("Content-Encoding");
                    if (encoding != null && !encoding.trim().isEmpty()
                            && !"identity".equalsIgnoreCase(encoding.trim())) {
                        throw new IOException("torrent source returned encoded metainfo");
                    }
                    ResponseBody body = response.body();
                    if (body == null) throw new IOException("torrent source returned an empty response");
                    String contentLength = response.header("Content-Length");
                    if (contentLength != null) {
                        long size;
                        try { size = Long.parseLong(contentLength.trim()); }
                        catch (NumberFormatException invalid) {
                            throw new IOException("torrent source returned an invalid size", invalid);
                        }
                        if (size < 0L || size > TorrentLibraryStore.MAX_TORRENT_FILE_BYTES) {
                            throw new IOException("torrent metainfo exceeds the allowed size");
                        }
                    }
                    java.io.File staged = TorrentLibraryStore.stageRemoteTorrent(
                            context, body.byteStream(), cancellation);
                    if (cancellation.isCancelled()) {
                        TorrentLibraryStore.removeStagedFileIfUnreferenced(context, staged);
                        throw new InterruptedIOException("torrent metainfo fetch cancelled");
                    }
                    return staged;
                } finally {
                    cancellation.clear(call);
                }
            }
            throw new IOException("torrent source redirected too many times");
        } finally {
            redirectHeaders.clear();
            client.connectionPool().evictAll();
            client.dispatcher().executorService().shutdown();
        }
    }

    private static URI safeHttpUri(String value) throws IOException {
        if (value == null || value.length() > MAX_SOURCE_LENGTH || value.indexOf('\\') >= 0) {
            throw new IOException("invalid torrent source URL");
        }
        try {
            URI parsed = new URI(value.trim()).normalize();
            String scheme = parsed.getScheme();
            if (parsed.isOpaque() || parsed.getHost() == null || parsed.getUserInfo() != null
                    || parsed.getRawFragment() != null || scheme == null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || parsed.getPort() == 0 || parsed.getPort() > 65_535) {
                throw new IOException("invalid torrent source URL");
            }
            return parsed;
        } catch (URISyntaxException invalid) {
            throw new IOException("invalid torrent source URL", invalid);
        }
    }

    private static void requireCleartextPolicy(URI uri, Map<String, String> headers)
            throws IOException {
        if ("http".equalsIgnoreCase(uri.getScheme())
                && (uri.getRawQuery() != null || !headers.isEmpty())) {
            throw new IOException("cleartext torrent sources cannot use request headers or query values");
        }
    }

    private static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    private static boolean sameOrigin(URI first, URI second) {
        return first.getScheme().equalsIgnoreCase(second.getScheme())
                && first.getHost().equalsIgnoreCase(second.getHost())
                && effectivePort(first) == effectivePort(second);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equals(uri.getScheme().toLowerCase(Locale.ROOT)) ? 443 : 80;
    }

    private static void checkCancelled(Cancellation cancellation) throws InterruptedIOException {
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("torrent metainfo fetch cancelled");
        }
    }
}
