package com.auras.orbit.extensions;

import android.net.Uri;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.exoplayer.hls.HlsDataSourceFactory;
import com.auras.orbit.player.PlaybackDnsPinning;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.util.Collections;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Host-issued, in-memory playback authority. The plugin never supplies a transport. */
@OptIn(markerClass = UnstableApi.class)
public final class IsolatedPlaybackCapability {
    private final String root;
    private final String profile;
    private final Set<String> origins;
    private final BooleanSupplier current;
    private final OkHttpClient client;
    private final Map<String, String> subtitles;

    IsolatedPlaybackCapability(String root, String profile, Set<String> origins, BooleanSupplier current, OkHttpClient client) {
        this(root, profile, origins, current, client, Collections.emptyMap());
    }
    IsolatedPlaybackCapability(String root, String profile, Set<String> origins, BooleanSupplier current,
            OkHttpClient client, Map<String, String> subtitles) {
        if (!IsolatedHttpsCapability.permits(origins, root)) throw new IllegalArgumentException("Playback origin denied");
        if (subtitles.size() > 16) throw new IllegalArgumentException("Subtitle budget");
        for (Map.Entry<String, String> subtitle : subtitles.entrySet()) {
            if (!isToken(subtitle.getKey()) || !IsolatedHttpsCapability.permits(origins, subtitle.getValue()))
                throw new IllegalArgumentException("Subtitle origin denied");
        }
        this.root = root;
        this.profile = profile;
        this.origins = origins;
        this.current = current;
        this.client = client;
        this.subtitles = Collections.unmodifiableMap(new HashMap<>(subtitles));
    }

    static OkHttpClient newClient() {
        // HTTP/1 prevents cross-origin HTTP/2 connection coalescing. DNS answers are
        // public-validated and pinned for this registration's lifetime.
        return new OkHttpClient.Builder().dns(PlaybackDnsPinning.newDns(false))
                .proxy(Proxy.NO_PROXY).cookieJar(CookieJar.NO_COOKIES)
                .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build();
    }

    public String rootUri() { return root; }
    public boolean belongsTo(String activeProfile) { return profile.equals(activeProfile) && current.getAsBoolean(); }
    public boolean permitted(String url) {
        return current.getAsBoolean() && IsolatedHttpsCapability.permits(origins, url);
    }
    public String subtitleUri(String token) {
        String url = subtitles.get(token);
        if (url == null || !permitted(url)) throw new IllegalStateException("Subtitle authority expired");
        return url;
    }
    private boolean permittedSubtitle(String url) {
        return subtitles.containsValue(url) && permitted(url);
    }
    public DataSource.Factory subtitleDataSourceFactory() {
        return () -> new Transport(this, 2L * 1024 * 1024, true);
    }
    public DataSource.Factory dataSourceFactory() { return () -> new Transport(this, Long.MAX_VALUE); }
    public HlsDataSourceFactory hlsDataSourceFactory() {
        return type -> new Transport(this, type == C.DATA_TYPE_MANIFEST ? 2L * 1024 * 1024 :
                type == C.DATA_TYPE_DRM ? 64L * 1024 : Long.MAX_VALUE);
    }
    public static boolean isToken(String uri) {
        return uri != null && uri.startsWith("https://orbit-isolated.invalid/");
    }

    private static final class Transport extends BaseDataSource {
        private static final Pattern RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)");
        private final IsolatedPlaybackCapability authority;
        private final long byteLimit;
        private final boolean subtitle;
        private Response response;
        private InputStream input;
        private Uri uri;
        private long remaining;
        private long received;
        private long nextAuthorityCheck;
        private boolean started;

        Transport(IsolatedPlaybackCapability authority, long byteLimit) {
            this(authority, byteLimit, false);
        }
        Transport(IsolatedPlaybackCapability authority, long byteLimit, boolean subtitle) {
            super(true); this.authority = authority; this.byteLimit = byteLimit; this.subtitle = subtitle;
        }
        private boolean permitted(String url) {
            return subtitle ? authority.permittedSubtitle(url) : authority.permitted(url);
        }

        @Override public long open(DataSpec spec) throws IOException {
            if (response != null || spec.httpMethod != DataSpec.HTTP_METHOD_GET
                    || !permitted(spec.uri.toString())) throw new IOException("Playback request denied");
            transferInitializing(spec);
            Request.Builder request = new Request.Builder().url(spec.uri.toString())
                    .header("Accept-Encoding", "identity").header("User-Agent", "Auras-Orbit-Isolated/1");
            if (spec.position > 0 || spec.length != C.LENGTH_UNSET) {
                String range = "bytes=" + spec.position + "-";
                if (spec.length != C.LENGTH_UNSET) {
                    if (spec.length <= 0 || spec.position > Long.MAX_VALUE - (spec.length - 1))
                        throw new IOException("Invalid playback range");
                    range += (spec.position + spec.length - 1);
                }
                request.header("Range", range);
            }
            try {
                response = authority.client.newCall(request.build()).execute();
                if (!permitted(spec.uri.toString()) || !response.request().url().toString().equals(
                        okhttp3.HttpUrl.get(spec.uri.toString()).toString())
                        || (response.code() != 200 && response.code() != 206))
                    throw new IOException("Playback response denied");
                String encoding = response.header("Content-Encoding");
                if (encoding != null && !encoding.equalsIgnoreCase("identity"))
                    throw new IOException("Encoded playback response denied");
                if (response.code() == 206) {
                    Matcher range = RANGE.matcher(response.header("Content-Range", ""));
                    if (!range.matches() || Long.parseLong(range.group(1)) != spec.position
                            || Long.parseLong(range.group(2)) < spec.position)
                        throw new IOException("Invalid playback response range");
                } else if (spec.position != 0) throw new IOException("Playback range not supported");
                ResponseBody body = response.body();
                if (body == null) throw new IOException("Empty playback response");
                long size = body.contentLength();
                if (size > byteLimit || (spec.length != C.LENGTH_UNSET && spec.length > byteLimit))
                    throw new IOException("Playback response exceeds its safety budget");
                remaining = spec.length == C.LENGTH_UNSET ? size :
                        (size == C.LENGTH_UNSET ? spec.length : Math.min(size, spec.length));
                input = body.byteStream();
                uri = spec.uri;
                received = 0;
                nextAuthorityCheck = 0;
                started = true;
                transferStarted(spec);
                return remaining;
            } catch (IOException | RuntimeException failure) {
                close();
                if (failure instanceof IOException) throw (IOException) failure;
                throw new IOException("Playback request failed", failure);
            }
        }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            long now = android.os.SystemClock.elapsedRealtime();
            if (input == null || uri == null || (now >= nextAuthorityCheck && !permitted(uri.toString()))) {
                close();
                throw new IOException("Playback authority revoked");
            }
            if (now >= nextAuthorityCheck) nextAuthorityCheck = now + 250;
            if (remaining == 0) return C.RESULT_END_OF_INPUT;
            if (received >= byteLimit) throw new IOException("Playback response exceeds its safety budget");
            long available = Math.min(byteLimit - received, length);
            if (remaining != C.LENGTH_UNSET) available = Math.min(available, remaining);
            int count = input.read(buffer, offset, (int) available);
            if (count == -1) return C.RESULT_END_OF_INPUT;
            received += count;
            if (remaining != C.LENGTH_UNSET) remaining -= count;
            bytesTransferred(count);
            return count;
        }
        @Override public Uri getUri() { return uri; }
        @Override public void close() {
            if (response != null) response.close();
            response = null; input = null; uri = null; remaining = 0;
            if (started) { started = false; transferEnded(); }
        }
    }
}
