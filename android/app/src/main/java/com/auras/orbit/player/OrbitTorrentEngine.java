package com.auras.orbit.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;

import com.auras.orbit.BuildConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import go.Seq;
import torrServer.TorrServer;

/**
 * Orbit's consent-gated, process-local wrapper around its loopback-only Torrentserver build.
 * Magnet and private staged-metainfo input is held only while a playback request is active. The
 * native server is intentionally left running for the app process: the upstream stop entry point
 * is unsafe on Android.
 */
public final class OrbitTorrentEngine {
    public static final String TORRENT_AUTH_HEADER = "X-Orbit-Torrent-Token";
    public static final String SESSION_AUTH_HEADER = "X-Orbit-Torrent-Session";
    private static final String TAG = "OrbitTorrentEngine";

    private static final int MAX_MAGNET_LENGTH = 8192;
    private static final int MAX_MAGNET_TRACKERS = 32;
    private static final int MAX_MAGNET_COMPONENTS = 64;
    private static final int MAX_TRACKER_LENGTH = 2048;
    private static final int MAX_TORRENT_FILE_INDEX = 1_000_000;
    private static final int MAX_TORRENT_PATH_LENGTH = 4096;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_RAW_STREAM_PATH_LENGTH = 4096;
    private static final int SERVER_CONNECT_TIMEOUT_MS = 1500;
    private static final int SERVER_START_TIMEOUT_MS = 10000;
    private static final int API_CONNECT_TIMEOUT_MS = 5000;
    private static final int API_READ_TIMEOUT_MS = 60000;
    private static final int CLEANUP_CONNECT_TIMEOUT_MS = 1500;
    private static final int CLEANUP_READ_TIMEOUT_MS = 3000;
    private static final long MAX_CLEANUP_BACKOFF_MS = 5000L;
    private static final String ENGINE_DIRECTORY = "orbit-torrent-engine";
    private static final String PEER_BLOCKLIST_CONTENT =
            "# Auras Orbit peer exclusions v1\n"
            + "0.0.0.0/8\n"
            + "10.0.0.0/8\n"
            + "100.64.0.0/10\n"
            + "127.0.0.0/8\n"
            + "169.254.0.0/16\n"
            + "172.16.0.0/12\n"
            + "192.0.0.0/29\n"
            + "192.0.0.8/32\n"
            + "192.0.0.11/32\n"
            + "192.0.0.12/30\n"
            + "192.0.0.16/28\n"
            + "192.0.0.32/27\n"
            + "192.0.0.64/26\n"
            + "192.0.0.128/25\n"
            + "192.0.2.0/24\n"
            + "192.88.99.0/24\n"
            + "192.168.0.0/16\n"
            + "198.18.0.0/15\n"
            + "198.51.100.0/24\n"
            + "203.0.113.0/24\n"
            + "224.0.0.0/4\n"
            + "240.0.0.0/4\n"
            + "::/128\n"
            + "::1/128\n"
            + "64:ff9b:1::/48\n"
            + "100::/64\n"
            + "100:0:0:1::/64\n"
            + "2001::/23\n"
            + "2001:db8::/32\n"
            + "2002::/16\n"
            + "3fff::/20\n"
            + "5f00::/16\n"
            + "fc00::/7\n"
            + "fe80::/10\n"
            + "fec0::/10\n"
            + "ff00::/8\n";
    private static final Pattern BTIH = Pattern.compile("(?i)^urn:btih:([0-9a-f]{40}|[a-z2-7]{32})$");
    private static final Pattern HASH = Pattern.compile("(?i)^[0-9a-f]{40}$");
    private static final Pattern HEX_TOKEN = Pattern.compile("(?i)^[0-9a-f]{64}$");
    private static final int MAX_SOURCE_LENGTH = 8192;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object SERVER_LOCK = new Object();
    private static final Object SESSION_LOCK = new Object();
    private static final Map<String, Integer> ACTIVE_SESSIONS = new HashMap<>();
    private static final Map<String, Map<String, Integer>> ACTIVE_SESSION_CAPABILITIES = new HashMap<>();
    private static final Map<String, File> ACTIVE_SESSION_FILE_BY_CAPABILITY = new HashMap<>();
    private static final Map<String, PendingSessionCleanup> PENDING_SESSION_CLEANUPS = new HashMap<>();
    private static final Map<String, PendingTorrentRemoval> PENDING_TORRENT_REMOVALS = new HashMap<>();
    private static final Map<String, TorrentOperationGate> TORRENT_OPERATION_GATES = new HashMap<>();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "orbit-torrent-engine");
            thread.setDaemon(true);
            return thread;
        }
    });
    private static final ScheduledExecutorService CLEANUP_RETRY = Executors.newSingleThreadScheduledExecutor(
            new ThreadFactory() {
                @Override public Thread newThread(Runnable runnable) {
                    Thread thread = new Thread(runnable, "orbit-torrent-cleanup-retry");
                    thread.setDaemon(true);
                    return thread;
                }
            });

    private static volatile Server server;
    private static final SecureRandom RANDOM = new SecureRandom();

    private OrbitTorrentEngine() {}

    public interface ConsentGate {
        void requestConsent(ConsentCallback callback);
    }

    public interface ConsentCallback {
        void onDecision(boolean accepted);
    }

    public interface PlaybackCallback {
        void onReady(Session session);
        void onDenied();
        void onError(String safeMessage);
    }

    /** Result of validating and releasing a loopback stream handed to the player. */
    public enum StreamSessionRelease {
        NOT_ORBIT_STREAM,
        UNTRUSTED_ORBIT_STREAM,
        SCHEDULED,
        ALREADY_INACTIVE
    }

    /** In-memory playback identity. The token is available only as a request header. */
    public static final class Session {
        public final String streamUri;
        public final Map<String, String> requestHeaders;
        public final String infoHash;
        public final String filePath;
        public final int fileIndex;
        private final String sessionCapability;
        private final AtomicBoolean released = new AtomicBoolean();

        private Session(String streamUri, String token, String sessionCapability,
                String infoHash, String filePath, int fileIndex) {
            this.streamUri = streamUri;
            this.infoHash = infoHash;
            this.filePath = filePath;
            this.fileIndex = fileIndex;
            this.sessionCapability = sessionCapability;
            Map<String, String> headers = new HashMap<>();
            headers.put(TORRENT_AUTH_HEADER, token);
            headers.put(SESSION_AUTH_HEADER, sessionCapability);
            this.requestHeaders = Collections.unmodifiableMap(headers);
        }

        public String getStreamUri() { return streamUri; }
        public Map<String, String> getRequestHeaders() { return requestHeaders; }
        public String getInfoHash() { return infoHash; }
        public String getFilePath() { return filePath; }
        public int getFileIndex() { return fileIndex; }
    }

    private static final class StreamSessionIdentity {
        final String infoHash;
        final int fileIndex;
        final String sessionCapability;
        StreamSessionIdentity(String infoHash, int fileIndex, String sessionCapability) {
            this.infoHash = infoHash;
            this.fileIndex = fileIndex;
            this.sessionCapability = sessionCapability;
        }
    }

    /**
     * Validates a magnet, obtains this playback's UI consent, then starts the engine and adds
     * the torrent. Calling this method alone never starts native code or peer activity.
     */
    public static void playAfterConsent(Context context, String magnetUri,
            ConsentGate consentGate, PlaybackCallback callback) {
        playSourceAfterConsent(context, magnetUri, consentGate, callback);
    }

    /** Validates a BTIH magnet or private staged .torrent URI, obtains consent, then starts playback. */
    public static void playSourceAfterConsent(Context context, String source,
            ConsentGate consentGate, PlaybackCallback callback) {
        if (callback == null) return;
        if (context == null || consentGate == null) {
            postError(callback, "Torrent playback is unavailable.");
            return;
        }

        final TorrentInput input;
        try {
            input = validateSource(context, source);
        } catch (RuntimeException invalid) {
            TorrentLibraryStore.discardUnreferencedStagedSource(context, source);
            postError(callback, "The torrent source is invalid or unsupported.");
            return;
        }

        AtomicBoolean decided = new AtomicBoolean();
        Context appContext = context.getApplicationContext();
        MAIN.post(() -> {
            try {
                consentGate.requestConsent(accepted -> {
                    if (!decided.compareAndSet(false, true)) return;
                    if (!accepted) {
                        TorrentLibraryStore.removeStagedFileIfUnreferenced(appContext, input.file);
                        MAIN.post(callback::onDenied);
                        return;
                    }
                    WORKER.execute(() -> startPlayback(appContext, input, callback));
                });
            } catch (RuntimeException rejected) {
                if (decided.compareAndSet(false, true)) {
                    TorrentLibraryStore.removeStagedFileIfUnreferenced(appContext, input.file);
                    postError(callback, "Torrent playback could not be authorized.");
                }
            }
        });
    }

    /** Validates a source before the library persists it; no native code or peer activity starts. */
    static boolean isValidSource(Context context, String source) {
        try {
            validateSource(context, source);
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    /** Checks a magnet with playback's parser without starting the torrent engine or network work. */
    public static boolean isValidMagnetSource(String source) {
        try {
            validateMagnet(source);
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    /** Releases only this playback's torrent record and cache after player completion or exit. */
    public static boolean release(Context context, Session session) {
        if (context == null || session == null || !session.released.compareAndSet(false, true)) return false;
        return releaseByInfoHash(context, session.infoHash, session.sessionCapability, session.fileIndex);
    }

    /** Used by the player observer when it has no in-memory Session handle. */
    public static boolean releaseByInfoHash(Context context, String infoHash) {
        return releaseByInfoHash(context, infoHash, null, null);
    }

    private static boolean releaseByInfoHash(Context context, String infoHash, String sessionCapability) {
        return releaseByInfoHash(context, infoHash, sessionCapability, null);
    }

    private static boolean releaseByInfoHash(Context context, String infoHash, String sessionCapability,
            Integer expectedFileIndex) {
        if (context == null || infoHash == null || !HASH.matcher(infoHash).matches()) return false;
        String canonicalHash = infoHash.toLowerCase(Locale.ROOT);
        Context appContext = context.getApplicationContext();
        if (appContext == null) appContext = context;
        Server activeServer = server;
        final String capabilityToRevoke;
        final PendingSessionCleanup pending;
        synchronized (SESSION_LOCK) {
            Integer count = ACTIVE_SESSIONS.get(canonicalHash);
            if (count == null || count <= 0) return false;
            Map<String, Integer> capabilities = ACTIVE_SESSION_CAPABILITIES.get(canonicalHash);
            if (capabilities == null || capabilities.isEmpty()) return false;
            if (sessionCapability == null) {
                // Hash-only observer callbacks have no ownership proof. Never pick an
                // arbitrary session when another player may still be using this torrent.
                if (capabilities.size() != 1) return false;
                capabilityToRevoke = capabilities.keySet().iterator().next();
            } else {
                Integer registeredFileIndex = capabilities.get(sessionCapability);
                if (registeredFileIndex == null || (expectedFileIndex != null
                        && !expectedFileIndex.equals(registeredFileIndex))) return false;
                capabilityToRevoke = sessionCapability;
            }
            capabilities.remove(capabilityToRevoke);
            boolean remove = capabilities.isEmpty();
            if (remove) {
                ACTIVE_SESSIONS.remove(canonicalHash);
                ACTIVE_SESSION_CAPABILITIES.remove(canonicalHash);
            } else {
                ACTIVE_SESSIONS.put(canonicalHash, capabilities.size());
            }
            File stagedFile = ACTIVE_SESSION_FILE_BY_CAPABILITY.remove(capabilityToRevoke);
            pending = new PendingSessionCleanup(appContext, activeServer, canonicalHash,
                    capabilityToRevoke, stagedFile, remove);
            PENDING_SESSION_CLEANUPS.put(capabilityToRevoke, pending);
        }
        queueSessionCleanup(pending, 0);
        return true;
    }

    /** Binds the Player's local HTTP exception to this live engine and an active playback. */
    public static boolean isTrustedStreamRequest(String streamUri, Map<String, String> headers) {
        StreamSessionIdentity identity = streamSessionIdentity(server, streamUri, headers);
        if (identity == null) return false;
        synchronized (SESSION_LOCK) {
            Integer count = ACTIVE_SESSIONS.get(identity.infoHash);
            Map<String, Integer> capabilities = ACTIVE_SESSION_CAPABILITIES.get(identity.infoHash);
            return count != null && count > 0 && capabilities != null
                    && Integer.valueOf(identity.fileIndex).equals(
                            capabilities.get(identity.sessionCapability));
        }
    }

    /**
     * Releases the opaque capability already attached to a trusted player source. The result
     * separates non-Orbit sources, untrusted Orbit-shaped handoffs, scheduled cleanup, and an
     * already inactive capability so callers cannot route bad Orbit credentials through fallback.
     */
    public static StreamSessionRelease releaseTrustedStreamSource(Context context, String streamUri,
            Map<String, String> headers) {
        Server active = server;
        if (context == null || !isCurrentOrbitStreamUri(active, streamUri)) {
            return StreamSessionRelease.NOT_ORBIT_STREAM;
        }
        StreamSessionIdentity identity = streamSessionIdentity(active, streamUri, headers);
        if (identity == null) return StreamSessionRelease.UNTRUSTED_ORBIT_STREAM;
        synchronized (SESSION_LOCK) {
            Map<String, Integer> capabilities = ACTIVE_SESSION_CAPABILITIES.get(identity.infoHash);
            Integer registeredFileIndex = capabilities == null
                    ? null : capabilities.get(identity.sessionCapability);
            if (registeredFileIndex == null) {
                for (Map<String, Integer> activeCapabilities : ACTIVE_SESSION_CAPABILITIES.values()) {
                    if (activeCapabilities.containsKey(identity.sessionCapability)) {
                        return StreamSessionRelease.UNTRUSTED_ORBIT_STREAM;
                    }
                }
            }
            if (registeredFileIndex != null && registeredFileIndex != identity.fileIndex) {
                return StreamSessionRelease.UNTRUSTED_ORBIT_STREAM;
            }
        }
        boolean released = releaseByInfoHash(context, identity.infoHash,
                identity.sessionCapability, identity.fileIndex);
        return released ? StreamSessionRelease.SCHEDULED : StreamSessionRelease.ALREADY_INACTIVE;
    }

    /** Identifies a current server's stream route even when the handed-off headers are invalid. */
    public static boolean isCurrentOrbitStreamUri(String streamUri) {
        return isCurrentOrbitStreamUri(server, streamUri);
    }

    private static boolean isCurrentOrbitStreamUri(Server active, String streamUri) {
        if (active == null || streamUri == null || streamUri.length() > 8192) return false;
        final URI uri;
        try {
            uri = new URI(streamUri);
        } catch (URISyntaxException invalid) {
            return false;
        }
        String path = uri.getPath();
        return sameServerOrigin(active, uri) && path != null
                && ("/stream".equals(path) || path.startsWith("/stream/"));
    }

    private static StreamSessionIdentity streamSessionIdentity(Server active, String streamUri,
            Map<String, String> headers) {
        if (active == null || !active.ready || !isStrictLoopbackStreamUri(streamUri)
                || headers == null || headers.size() != 2) return null;
        final URI uri;
        try {
            uri = new URI(streamUri);
        } catch (URISyntaxException invalid) {
            return null;
        }
        if (!sameServerOrigin(active, uri)) return null;

        String providedToken = null;
        String sessionCapability = null;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() == null) return null;
            if (TORRENT_AUTH_HEADER.equalsIgnoreCase(entry.getKey())) {
                providedToken = entry.getValue();
            } else if (SESSION_AUTH_HEADER.equalsIgnoreCase(entry.getKey())) {
                sessionCapability = entry.getValue();
            } else {
                return null;
            }
        }
        if (!constantTimeEquals(providedToken, active.token)
                || sessionCapability == null || !HEX_TOKEN.matcher(sessionCapability).matches()) return null;

        String query = uri.getRawQuery();
        int indexDelimiter = query.indexOf("&index=");
        int playDelimiter = query.lastIndexOf("&play");
        if (!query.startsWith("link=") || indexDelimiter <= 5 || playDelimiter <= indexDelimiter) return null;
        String hash = query.substring(5, indexDelimiter).toLowerCase(Locale.ROOT);
        if (!HASH.matcher(hash).matches()) return null;
        final int fileIndex;
        try {
            fileIndex = Integer.parseInt(query.substring(indexDelimiter + 7, playDelimiter));
        } catch (NumberFormatException invalid) {
            return null;
        }
        return new StreamSessionIdentity(hash, fileIndex, sessionCapability);
    }

    private static void startPlayback(Context context, TorrentInput input, PlaybackCallback callback) {
        Context applicationContext = context.getApplicationContext();
        final Context appContext = applicationContext == null ? context : applicationContext;
        String stage = "verify_source";
        String addedHash = null;
        boolean addRequestAttempted = false;
        File stagedFile = null;
        boolean stagedRetained = false;
        boolean readyPosted = false;
        boolean sessionRegistered = false;
        boolean sessionCapabilityRegistered = false;
        boolean sessionFileRetained = false;
        String sessionCapability = null;
        Server activeServer = null;
        TorrentOperationGate operationGate = null;
        String operationHash = null;
        try {
            TorrentInput verified = input.file == null
                    ? input : validateStagedFile(appContext, input.file.toURI().toString());
            stagedFile = verified.file;
            stage = "retain_metainfo";
            if (stagedFile != null) {
                TorrentLibraryStore.retainForPlayback(appContext, stagedFile);
                stagedRetained = true;
            }
            stage = "start_server";
            activeServer = ensureServer(appContext);
            operationHash = verified.infoHash;
            operationGate = acquireTorrentOperationGate(operationHash);
            stage = "add_torrent";
            JSONObject add = new JSONObject();
            add.put("action", "add");
            add.put("link", verified.engineUri);
            add.put("save_to_db", false);
            addRequestAttempted = true;
            JSONObject status = postJson(activeServer, "/torrents", add);
            String hash = status.optString("hash", "").toLowerCase(Locale.ROOT);
            if (!HASH.matcher(hash).matches() || !hash.equals(verified.infoHash)) {
                throw new IOException("invalid local torrent status");
            }
            addedHash = hash;
            stage = "select_file";
            JSONObject file = selectFile(status.optJSONArray("file_stats"), verified.preferredFileIndex);
            String path = file.getString("path");
            int index = file.getInt("id");
            stage = "build_stream";
            String streamUri = buildStreamUri(activeServer, hash, path, index);
            stage = "register_session_capability";
            sessionCapability = createToken();
            registerSessionCapability(activeServer, hash, index, sessionCapability);
            sessionCapabilityRegistered = true;
            stage = "register_session";
            if (verified.file != null) {
                TorrentLibraryStore.retainForPlayback(appContext, verified.file);
                sessionFileRetained = true;
            }
            Session session = new Session(streamUri, activeServer.token,
                    sessionCapability, hash, path, index);
            synchronized (SESSION_LOCK) {
                Map<String, Integer> capabilities = ACTIVE_SESSION_CAPABILITIES.get(hash);
                if (capabilities == null) {
                    capabilities = new HashMap<>();
                    ACTIVE_SESSION_CAPABILITIES.put(hash, capabilities);
                }
                if (capabilities.put(sessionCapability, index) != null) {
                    throw new IOException("duplicate torrent session capability");
                }
                ACTIVE_SESSIONS.put(hash, capabilities.size());
                if (verified.file != null) {
                    ACTIVE_SESSION_FILE_BY_CAPABILITY.put(sessionCapability, verified.file);
                    sessionFileRetained = false;
                }
            }
            sessionRegistered = true;
            releaseTorrentOperationGate(operationHash, operationGate);
            operationGate = null;
            stage = "post_callback";
            if (stagedRetained) {
                File callbackFile = stagedFile;
                if (!MAIN.post(() -> {
                    try {
                        callback.onReady(session);
                    } finally {
                        TorrentLibraryStore.releaseRetain(callbackFile);
                        TorrentLibraryStore.removeStagedFileIfUnreferenced(appContext, callbackFile);
                    }
                })) throw new IOException("playback callback unavailable");
                stagedRetained = false;
            } else if (!MAIN.post(() -> callback.onReady(session))) {
                throw new IOException("playback callback unavailable");
            }
            readyPosted = true;
        } catch (Exception | LinkageError failed) {
            if (sessionRegistered) {
                releaseByInfoHash(appContext, addedHash, sessionCapability);
            } else if (sessionCapabilityRegistered) {
                File cleanupFile = sessionFileRetained ? stagedFile : null;
                if (cleanupFile == null && stagedRetained) {
                    cleanupFile = stagedFile;
                    stagedRetained = false;
                }
                enqueueFailedSessionRegistrationCleanup(appContext, activeServer, addedHash,
                        sessionCapability, cleanupFile);
                sessionFileRetained = false;
            } else if (addedHash == null && addRequestAttempted) {
                addedHash = input.infoHash;
            }
            if (!sessionRegistered && !sessionCapabilityRegistered
                    && addedHash != null && !hasActiveSession(addedHash)) {
                queueTorrentRemoval(appContext, activeServer, addedHash, 0);
            }
            if (BuildConfig.DEBUG) Log.w(TAG, stage + " " + failed.getClass().getSimpleName());
            postError(callback, "Torrent playback could not be prepared.");
        } finally {
            if (operationGate != null) releaseTorrentOperationGate(operationHash, operationGate);
            if (stagedRetained) TorrentLibraryStore.releaseRetain(stagedFile);
            if (!readyPosted) TorrentLibraryStore.removeStagedFileIfUnreferenced(appContext, stagedFile);
        }
    }

    private static TorrentInput validateSource(Context context, String source) {
        if (source == null || source.isEmpty() || source.length() > MAX_SOURCE_LENGTH
                || !source.equals(source.trim()) || source.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("invalid torrent source");
        }
        if (source.regionMatches(true, 0, "magnet:", 0, 7)) {
            MagnetInput magnet = validateMagnet(source);
            return new TorrentInput(magnet.engineUri, magnet.infoHash, null, magnet.preferredFileIndex);
        }
        try {
            URI uri = new URI(source);
            if (!"file".equalsIgnoreCase(uri.getScheme()) || uri.isOpaque()
                    || uri.getRawAuthority() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || uri.getUserInfo() != null
                    || (uri.getHost() != null && !uri.getHost().isEmpty())) {
                throw new IllegalArgumentException("invalid private torrent file URI");
            }
            return validateStagedFile(context, source);
        } catch (URISyntaxException | IOException | SecurityException invalid) {
            throw new IllegalArgumentException("invalid private torrent file URI", invalid);
        }
    }

    private static TorrentInput validateStagedFile(Context context, String source)
            throws URISyntaxException, IOException {
        URI uri = new URI(source);
        if (!"file".equalsIgnoreCase(uri.getScheme()) || uri.isOpaque()
                || uri.getRawAuthority() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || uri.getUserInfo() != null
                || (uri.getHost() != null && !uri.getHost().isEmpty())) {
            throw new IOException("invalid private torrent file URI");
        }
        File candidate;
        try {
            candidate = new File(uri).getCanonicalFile();
        } catch (IllegalArgumentException invalid) {
            throw new IOException("invalid private torrent file URI", invalid);
        }
        File directory = TorrentLibraryStore.stagedDirectory(context).getCanonicalFile();
        if (!directory.equals(candidate.getParentFile()) || !candidate.isFile()
                || candidate.length() <= 0L
                || candidate.length() > TorrentLibraryStore.MAX_TORRENT_FILE_BYTES) {
            throw new IOException("torrent file is outside private staging or has an invalid size");
        }
        String infoHash = TorrentLibraryStore.readValidatedInfoHash(candidate);
        return new TorrentInput(candidate.toURI().toString(), infoHash, candidate, null);
    }

    private static Server ensureServer(Context context) throws IOException {
        Server active = server;
        if (active != null) {
            awaitServer(active);
            return active;
        }
        synchronized (SERVER_LOCK) {
            active = server;
            if (active != null) {
                awaitServer(active);
                return active;
            }

            File cacheDirectory = new File(context.getCacheDir(), ENGINE_DIRECTORY);
            if (!cacheDirectory.isDirectory() && !cacheDirectory.mkdirs()) {
                throw new IOException("private torrent cache unavailable");
            }
            ensurePeerBlocklist(cacheDirectory);

            String token = createToken();
            Seq.load();
            final long result;
            try {
                result = TorrServer.startTorrentServer(cacheDirectory.getAbsolutePath(), 0L, token);
            } catch (LinkageError | RuntimeException nativeFailure) {
                throw new IOException("native torrent server unavailable");
            }
            if (result < 1024L || result > 65535L) {
                throw new IOException("native torrent server unavailable");
            }
            active = new Server("http://127.0.0.1:" + result, token);
            server = active;
            awaitServer(active);
            return active;
        }
    }

    private static void awaitServer(Server active) throws IOException {
        long deadline = System.currentTimeMillis() + SERVER_START_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpResponse response = request(active, "GET", "/echo", null, SERVER_CONNECT_TIMEOUT_MS,
                        SERVER_CONNECT_TIMEOUT_MS);
                if (response.statusCode == HttpURLConnection.HTTP_OK) {
                    active.ready = true;
                    return;
                }
            } catch (IOException ignored) {
                // The native HTTP server starts on its own goroutine after the port is returned.
            }
            try {
                Thread.sleep(200L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("torrent server startup interrupted");
            }
        }
        throw new IOException("native torrent server unavailable");
    }

    private static JSONObject postJson(Server active, String path, JSONObject body) throws IOException, JSONException {
        HttpResponse response = request(active, "POST", path, body, API_CONNECT_TIMEOUT_MS, API_READ_TIMEOUT_MS);
        if (response.statusCode != HttpURLConnection.HTTP_OK) {
            throw new IOException("local torrent request failed");
        }
        return new JSONObject(new String(response.body, StandardCharsets.UTF_8));
    }

    private static void registerSessionCapability(Server activeServer, String hash, int index,
            String capability) throws IOException, JSONException {
        JSONObject body = new JSONObject();
        body.put("action", "register");
        body.put("hash", hash);
        body.put("index", index);
        body.put("capability", capability);
        HttpResponse response = request(activeServer, "POST", "/orbit/session", body,
                API_CONNECT_TIMEOUT_MS, API_READ_TIMEOUT_MS);
        if (response.statusCode != HttpURLConnection.HTTP_OK) {
            throw new IOException("local torrent session registration failed");
        }
    }

    private static boolean revokeSessionCapability(Server activeServer, String capability) {
        if (activeServer == null || capability == null) return false;
        try {
            JSONObject body = new JSONObject();
            body.put("action", "revoke");
            body.put("capability", capability);
            HttpResponse response = request(activeServer, "POST", "/orbit/session", body,
                    CLEANUP_CONNECT_TIMEOUT_MS, CLEANUP_READ_TIMEOUT_MS);
            return response.statusCode == HttpURLConnection.HTTP_OK;
        } catch (Exception | LinkageError ignored) {
            return false;
        }
    }

    private static void enqueueFailedSessionRegistrationCleanup(Context context, Server activeServer,
            String hash, String capability, File stagedFile) {
        if (context == null || activeServer == null || capability == null) return;
        String canonicalHash = hash != null && HASH.matcher(hash).matches()
                ? hash.toLowerCase(Locale.ROOT) : "";
        boolean removeTorrent;
        synchronized (SESSION_LOCK) {
            removeTorrent = !canonicalHash.isEmpty()
                    && !ACTIVE_SESSION_CAPABILITIES.containsKey(canonicalHash);
            PendingSessionCleanup pending = new PendingSessionCleanup(context, activeServer,
                    canonicalHash, capability, stagedFile, removeTorrent);
            PENDING_SESSION_CLEANUPS.put(capability, pending);
        }
        PendingSessionCleanup pending;
        synchronized (SESSION_LOCK) { pending = PENDING_SESSION_CLEANUPS.get(capability); }
        if (pending != null) queueSessionCleanup(pending, 0);
    }

    private static void queueSessionCleanup(PendingSessionCleanup pending, int attempt) {
        synchronized (SESSION_LOCK) {
            if (PENDING_SESSION_CLEANUPS.get(pending.capability) != pending || pending.retryScheduled) return;
            pending.retryScheduled = true;
        }
        try {
            WORKER.execute(() -> attemptSessionCleanup(pending, attempt));
        } catch (RuntimeException rejected) {
            synchronized (SESSION_LOCK) { pending.retryScheduled = false; }
            scheduleSessionRetry(pending, attempt + 1);
        }
    }

    private static void attemptSessionCleanup(PendingSessionCleanup pending, int attempt) {
        synchronized (SESSION_LOCK) {
            if (PENDING_SESSION_CLEANUPS.get(pending.capability) != pending) return;
            pending.retryScheduled = false;
        }
        if (server != pending.server || !revokeSessionCapability(pending.server, pending.capability)) {
            scheduleSessionRetry(pending, attempt + 1);
            return;
        }

        synchronized (SESSION_LOCK) {
            if (PENDING_SESSION_CLEANUPS.get(pending.capability) != pending) return;
            PENDING_SESSION_CLEANUPS.remove(pending.capability);
        }
        if (pending.stagedFile != null) {
            TorrentLibraryStore.releaseRetain(pending.stagedFile);
            TorrentLibraryStore.removeStagedFileIfUnreferenced(pending.context, pending.stagedFile);
        }
        if (pending.removeTorrentAfter && !pending.infoHash.isEmpty()) {
            queueTorrentRemoval(pending.context, pending.server, pending.infoHash, 0);
        }
    }

    private static void scheduleSessionRetry(PendingSessionCleanup pending, int attempt) {
        synchronized (SESSION_LOCK) {
            if (PENDING_SESSION_CLEANUPS.get(pending.capability) != pending || pending.retryScheduled) return;
            pending.retryScheduled = true;
        }
        CLEANUP_RETRY.schedule(() -> {
            try {
                WORKER.execute(() -> attemptSessionCleanup(pending, attempt));
            } catch (RuntimeException rejected) {
                synchronized (SESSION_LOCK) { pending.retryScheduled = false; }
                scheduleSessionRetry(pending, attempt + 1);
            }
        }, cleanupBackoffMillis(attempt), TimeUnit.MILLISECONDS);
    }

    private static void queueTorrentRemoval(Context context, Server activeServer, String hash, int attempt) {
        if (context == null || activeServer == null || hash == null || !HASH.matcher(hash).matches()) return;
        String canonicalHash = hash.toLowerCase(Locale.ROOT);
        PendingTorrentRemoval pending;
        synchronized (SESSION_LOCK) {
            if (hasActiveSessionLocked(canonicalHash)) return;
            pending = PENDING_TORRENT_REMOVALS.get(canonicalHash);
            if (pending == null || pending.server != activeServer) {
                pending = new PendingTorrentRemoval(context, activeServer, canonicalHash);
                PENDING_TORRENT_REMOVALS.put(canonicalHash, pending);
            }
            if (pending.retryScheduled) return;
            pending.retryScheduled = true;
        }
        final PendingTorrentRemoval queued = pending;
        try {
            WORKER.execute(() -> attemptTorrentRemoval(queued, attempt));
        } catch (RuntimeException rejected) {
            synchronized (SESSION_LOCK) { queued.retryScheduled = false; }
            scheduleTorrentRemovalRetry(queued, attempt + 1);
        }
    }

    private static void attemptTorrentRemoval(PendingTorrentRemoval pending, int attempt) {
        TorrentOperationGate operationGate = acquireTorrentOperationGate(pending.infoHash);
        try {
            synchronized (SESSION_LOCK) {
                if (PENDING_TORRENT_REMOVALS.get(pending.infoHash) != pending) return;
                pending.retryScheduled = false;
                if (hasActiveSessionLocked(pending.infoHash)) {
                    PENDING_TORRENT_REMOVALS.remove(pending.infoHash);
                    return;
                }
                if (hasPendingSessionCleanupLocked(pending.infoHash)) {
                    scheduleTorrentRemovalRetry(pending, attempt + 1);
                    return;
                }
            }
            if (server != pending.server) {
                scheduleTorrentRemovalRetry(pending, attempt + 1);
                return;
            }
            if (removeTorrent(pending.server, pending.infoHash)) {
                synchronized (SESSION_LOCK) {
                    if (PENDING_TORRENT_REMOVALS.get(pending.infoHash) == pending) {
                        PENDING_TORRENT_REMOVALS.remove(pending.infoHash);
                    }
                }
            } else {
                scheduleTorrentRemovalRetry(pending, attempt + 1);
            }
        } finally {
            releaseTorrentOperationGate(pending.infoHash, operationGate);
        }
    }

    private static TorrentOperationGate acquireTorrentOperationGate(String infoHash) {
        TorrentOperationGate operationGate;
        synchronized (SESSION_LOCK) {
            operationGate = TORRENT_OPERATION_GATES.get(infoHash);
            if (operationGate == null) {
                operationGate = new TorrentOperationGate();
                TORRENT_OPERATION_GATES.put(infoHash, operationGate);
            }
            operationGate.references++;
        }
        operationGate.lock.lock();
        return operationGate;
    }

    private static void releaseTorrentOperationGate(String infoHash, TorrentOperationGate operationGate) {
        if (operationGate == null) return;
        operationGate.lock.unlock();
        synchronized (SESSION_LOCK) {
            operationGate.references--;
            if (operationGate.references == 0 && TORRENT_OPERATION_GATES.get(infoHash) == operationGate) {
                TORRENT_OPERATION_GATES.remove(infoHash);
            }
        }
    }

    private static void scheduleTorrentRemovalRetry(PendingTorrentRemoval pending, int attempt) {
        synchronized (SESSION_LOCK) {
            if (PENDING_TORRENT_REMOVALS.get(pending.infoHash) != pending || pending.retryScheduled) return;
            pending.retryScheduled = true;
        }
        CLEANUP_RETRY.schedule(() -> {
            try {
                WORKER.execute(() -> attemptTorrentRemoval(pending, attempt));
            } catch (RuntimeException rejected) {
                synchronized (SESSION_LOCK) { pending.retryScheduled = false; }
                scheduleTorrentRemovalRetry(pending, attempt + 1);
            }
        }, cleanupBackoffMillis(attempt), TimeUnit.MILLISECONDS);
    }

    private static long cleanupBackoffMillis(int attempt) {
        int shift = Math.max(0, Math.min(attempt, 6));
        return Math.min(MAX_CLEANUP_BACKOFF_MS, 100L << shift);
    }

    private static boolean hasActiveSessionLocked(String hash) {
        Integer count = ACTIVE_SESSIONS.get(hash);
        return count != null && count > 0;
    }

    private static boolean hasPendingSessionCleanupLocked(String hash) {
        for (PendingSessionCleanup pending : PENDING_SESSION_CLEANUPS.values()) {
            if (hash.equals(pending.infoHash)) return true;
        }
        return false;
    }

    private static HttpResponse request(Server active, String method, String path, JSONObject body,
            int connectTimeout, int readTimeout) throws IOException {
        if (active == null || !path.startsWith("/") || path.startsWith("//")) {
            throw new IOException("invalid local torrent request");
        }
        URL url = new URL(active.baseUrl + path);
        if (!"http".equalsIgnoreCase(url.getProtocol()) || !"127.0.0.1".equals(url.getHost())
                || url.getPort() < 1024 || url.getPort() > 65535) {
            throw new IOException("invalid local torrent endpoint");
        }

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(readTimeout);
            connection.setRequestMethod(method);
            connection.setRequestProperty(TORRENT_AUTH_HEADER, active.token);
            connection.setRequestProperty("Accept", "application/json, text/plain");
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] encoded = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(encoded.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(encoded);
                }
            }

            int status = connection.getResponseCode();
            if (status >= 300 && status < 400) throw new IOException("local torrent redirect rejected");
            InputStream input = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            byte[] bytes = input == null ? new byte[0] : readBounded(input, MAX_RESPONSE_BYTES);
            return new HttpResponse(status, bytes);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static byte[] readBounded(InputStream input, int maximum) throws IOException {
        try (InputStream source = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = source.read(buffer)) != -1) {
                if (count == 0) throw new IOException("Input stream made no progress.");
                total += count;
                if (total > maximum) throw new IOException("local torrent response too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static JSONObject selectFile(JSONArray files, Integer preferredFileIndex)
            throws IOException {
        if (files == null) {
            throw fileSelectionFailure(files, preferredFileIndex,
                    "file_stats_missing", false, false);
        }
        if (files.length() == 0) {
            throw fileSelectionFailure(files, preferredFileIndex,
                    "file_stats_empty", false, false);
        }
        if (files.length() > 10000) {
            throw fileSelectionFailure(files, preferredFileIndex,
                    "file_count_out_of_range", false, false);
        }
        Set<Integer> seenIds = new HashSet<>();
        for (int i = 0; i < files.length(); i++) {
            JSONObject file = files.optJSONObject(i);
            int id = torrentFileId(file, i);
            if (file == null || id < 0 || id > MAX_TORRENT_FILE_INDEX || !seenIds.add(id)) {
                throw fileSelectionFailure(files, preferredFileIndex,
                        "file_id_invalid_or_duplicate", false, false);
            }
        }
        if (preferredFileIndex != null) {
            if (preferredFileIndex < 0 || preferredFileIndex > MAX_TORRENT_FILE_INDEX) {
                throw fileSelectionFailure(files, preferredFileIndex,
                        "requested_index_out_of_range", false, false);
            }
            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.optJSONObject(i);
                int id = torrentFileId(file, i);
                if (id != preferredFileIndex) continue;
                String path = file.optString("path", "");
                if (!isSafeTorrentPath(path)) {
                    throw fileSelectionFailure(files, preferredFileIndex,
                            "requested_path_unsafe", true, false);
                }
                if (!isVideoPath(path)) {
                    throw fileSelectionFailure(files, preferredFileIndex,
                            "requested_file_not_video", true, true);
                }
                return normalizeImplicitZeroId(file, i);
            }
            throw fileSelectionFailure(files, preferredFileIndex,
                    "requested_index_not_found", false, false);
        }
        for (int i = 0; i < files.length(); i++) {
            JSONObject file = files.optJSONObject(i);
            String path = file.optString("path", "");
            if (isSafeTorrentPath(path) && isVideoPath(path)) return normalizeImplicitZeroId(file, i);
        }
        throw fileSelectionFailure(files, null, "no_supported_video_file", false, false);
    }

    /** Torrentserver's Go JSON omitempty omits ID 0, so only the first entry implies zero. */
    private static int torrentFileId(JSONObject file, int position) {
        if (file == null) return -1;
        if (!file.has("id")) return position == 0 ? 0 : -1;
        return file.optInt("id", -1);
    }

    private static JSONObject normalizeImplicitZeroId(JSONObject file, int position)
            throws IOException {
        if (position != 0 || file.has("id")) return file;
        try {
            file.put("id", 0);
            return file;
        } catch (JSONException invalid) {
            throw new IOException("torrent files unavailable");
        }
    }

    private static IOException fileSelectionFailure(JSONArray files, Integer requestedIndex,
            String category, boolean requestedIdMatched, boolean selectedPathSafe) {
        if (BuildConfig.DEBUG) {
            int fileCount = files == null ? -1 : files.length();
            StringBuilder ids = new StringBuilder("[");
            int idCount = files == null ? 0 : Math.min(files.length(), 16);
            for (int i = 0; i < idCount; i++) {
                if (i > 0) ids.append(',');
                JSONObject file = files.optJSONObject(i);
                ids.append(file == null ? -1 : file.optInt("id", -1));
            }
            ids.append(']');
            Log.w(TAG, "select_file category=" + category
                    + " requestedIndex=" + (requestedIndex == null ? "none" : requestedIndex)
                    + " fileCount=" + fileCount
                    + " ids=" + ids
                    + " requestedIdMatched=" + requestedIdMatched
                    + " selectedPathSafe=" + selectedPathSafe);
        }
        return new IOException("torrent files unavailable");
    }

    private static String buildStreamUri(Server active, String hash, String path, int index) throws IOException {
        if (!HASH.matcher(hash).matches() || index < 0 || index > 1_000_000 || !isSafeTorrentPath(path)) {
            throw new IOException("invalid local torrent stream");
        }
        final String encodedPath;
        try {
            encodedPath = URLEncoder.encode(path, "UTF-8");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IOException("invalid local torrent stream");
        }
        String result = active.baseUrl + "/stream/" + encodedPath + "?link=" + hash + "&index=" + index + "&play";
        if (!isStrictLoopbackStreamUri(result)) throw new IOException("invalid local torrent stream");
        return result;
    }

    private static boolean isStrictLoopbackStreamUri(String value) {
        if (value == null || value.length() > 8192) return false;
        final URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException invalid) {
            return false;
        }
        if (!"http".equalsIgnoreCase(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost())
                || uri.getPort() < 1024 || uri.getPort() > 65535 || uri.getUserInfo() != null
                || uri.getRawFragment() != null || uri.getRawQuery() == null) return false;
        String rawPath = uri.getRawPath();
        if (rawPath == null || !rawPath.startsWith("/stream/") || rawPath.length() <= 8
                || rawPath.length() > MAX_RAW_STREAM_PATH_LENGTH || rawPath.indexOf('\\') >= 0) return false;
        try {
            if (!isSafeTorrentPath(URLDecoder.decode(rawPath.substring("/stream/".length()), "UTF-8"))) return false;
        } catch (IllegalArgumentException | java.io.UnsupportedEncodingException invalid) {
            return false;
        }
        String query = uri.getRawQuery();
        return query.matches("link=(?i:[0-9a-f]{40})&index=[0-9]{1,7}&play")
                && Integer.parseInt(query.substring(query.indexOf("index=") + 6,
                        query.lastIndexOf("&play"))) <= 1_000_000;
    }

    private static boolean sameServerOrigin(Server active, URI uri) {
        try {
            URI expected = new URI(active.baseUrl);
            return "http".equalsIgnoreCase(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getPort() == expected.getPort()
                    && uri.getHost().equalsIgnoreCase(expected.getHost());
        } catch (URISyntaxException invalid) {
            return false;
        }
    }

    private static boolean constantTimeEquals(String candidate, String expected) {
        if (candidate == null || expected == null) return false;
        byte[] candidateBytes = candidate.getBytes(StandardCharsets.US_ASCII);
        byte[] expectedBytes = expected.getBytes(StandardCharsets.US_ASCII);
        return candidateBytes.length == expectedBytes.length
                && MessageDigest.isEqual(candidateBytes, expectedBytes);
    }

    private static boolean isSafeTorrentPath(String path) {
        if (path == null || path.isEmpty() || path.length() > MAX_TORRENT_PATH_LENGTH
                || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf('\u0000') >= 0) return false;
        for (int i = 0; i < path.length(); i++) {
            if (Character.isISOControl(path.charAt(i))) return false;
        }
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) return false;
        }
        return true;
    }

    private static boolean isVideoPath(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot < 0) return false;
        String extension = lower.substring(dot + 1);
        return extension.equals("mkv") || extension.equals("mp4") || extension.equals("avi")
                || extension.equals("mov") || extension.equals("webm") || extension.equals("ts")
                || extension.equals("m4v");
    }

    private static MagnetInput validateMagnet(String source) {
        if (source == null || source.isEmpty() || source.length() > MAX_MAGNET_LENGTH
                || !source.equals(source.trim()) || source.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("invalid magnet");
        }
        final URI uri;
        try {
            uri = new URI(source);
        } catch (URISyntaxException invalid) {
            throw new IllegalArgumentException("invalid magnet");
        }
        if (!"magnet".equalsIgnoreCase(uri.getScheme()) || uri.getRawAuthority() != null
                || (uri.getRawPath() != null && !uri.getRawPath().isEmpty()) || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("invalid magnet");
        }

        // magnet:?xt=... is opaque to java.net.URI, so read its query from the scheme-specific part.
        String rawQuery = uri.getRawQuery();
        if (uri.isOpaque()) {
            String schemeSpecificPart = uri.getRawSchemeSpecificPart();
            if (schemeSpecificPart == null || !schemeSpecificPart.startsWith("?")) {
                throw new IllegalArgumentException("invalid magnet");
            }
            rawQuery = schemeSpecificPart.substring(1);
        }
        if (rawQuery == null || rawQuery.isEmpty()) throw new IllegalArgumentException("invalid magnet");

        String infoHash = null;
        int infoHashComponent = -1;
        int trackerCount = 0;
        boolean displayNameSeen = false;
        boolean fileIndexSeen = false;
        Integer preferredFileIndex = null;
        String[] components = rawQuery.split("&", -1);
        if (components.length > MAX_MAGNET_COMPONENTS) throw new IllegalArgumentException("invalid magnet");
        boolean[] engineComponents = new boolean[components.length];
        for (int componentIndex = 0; componentIndex < components.length; componentIndex++) {
            String component = components[componentIndex];
            int equals = component.indexOf('=');
            if (equals <= 0 || equals == component.length() - 1) throw new IllegalArgumentException("invalid magnet");
            String key = decodeQueryPart(component.substring(0, equals));
            String value = decodeQueryPart(component.substring(equals + 1));
            if ("xt".equals(key)) {
                java.util.regex.Matcher match = BTIH.matcher(value);
                if (infoHash != null || !match.matches()) throw new IllegalArgumentException("invalid magnet");
                infoHash = canonicalBtih(match.group(1));
                if (infoHash == null) throw new IllegalArgumentException("invalid magnet");
                infoHashComponent = componentIndex;
                engineComponents[componentIndex] = true;
            } else if ("dn".equals(key)) {
                if (displayNameSeen || value.length() > 512 || containsControl(value)) {
                    throw new IllegalArgumentException("invalid magnet");
                }
                displayNameSeen = true;
                engineComponents[componentIndex] = true;
            } else if ("tr".equals(key)) {
                if (++trackerCount > MAX_MAGNET_TRACKERS || value.length() > MAX_TRACKER_LENGTH
                        || !isSafeTrackerUri(value)) throw new IllegalArgumentException("invalid magnet");
                engineComponents[componentIndex] = true;
            } else if ("index".equals(key)) {
                if (fileIndexSeen || value.length() > 7 || !isAsciiDigits(value)) {
                    throw new IllegalArgumentException("invalid magnet");
                }
                try {
                    preferredFileIndex = Integer.parseInt(value);
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("invalid magnet");
                }
                if (preferredFileIndex > MAX_TORRENT_FILE_INDEX) {
                    throw new IllegalArgumentException("invalid magnet");
                }
                fileIndexSeen = true;
                engineComponents[componentIndex] = true;
            }
        }
        if (infoHash == null) throw new IllegalArgumentException("invalid magnet");
        return new MagnetInput(normalizeMagnetForEngine(source, components, engineComponents,
                infoHashComponent, infoHash),
                infoHash, preferredFileIndex);
    }

    private static boolean isAsciiDigits(String value) {
        if (value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character < '0' || character > '9') return false;
        }
        return true;
    }

    /** Converts accepted BTIH encodings to the engine's canonical lowercase hexadecimal form. */
    private static String canonicalBtih(String value) {
        if (value.length() == 40) return value.toLowerCase(Locale.ROOT);
        if (value.length() != 32) return null;

        byte[] decoded = new byte[20];
        int buffer = 0;
        int bitsAvailable = 0;
        int outputIndex = 0;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character >= 'a' && character <= 'z') character = (char) (character - ('a' - 'A'));
            int digit;
            if (character >= 'A' && character <= 'Z') digit = character - 'A';
            else if (character >= '2' && character <= '7') digit = character - '2' + 26;
            else return null;

            buffer = (buffer << 5) | digit;
            bitsAvailable += 5;
            if (bitsAvailable >= 8) {
                bitsAvailable -= 8;
                if (outputIndex >= decoded.length) return null;
                decoded[outputIndex++] = (byte) ((buffer >> bitsAvailable) & 0xff);
            }
            buffer &= (1 << bitsAvailable) - 1;
        }
        if (outputIndex != decoded.length || bitsAvailable != 0 || buffer != 0) return null;

        final char[] hexDigits = "0123456789abcdef".toCharArray();
        StringBuilder hex = new StringBuilder(40);
        for (byte octet : decoded) {
            int unsigned = octet & 0xff;
            hex.append(hexDigits[unsigned >>> 4]).append(hexDigits[unsigned & 0x0f]);
        }
        return hex.toString();
    }

    /** Keeps supported fields, dropping optional metadata that the engine does not consume. */
    private static String normalizeMagnetForEngine(String source, String[] components,
            boolean[] engineComponents, int infoHashComponent, String infoHash) {
        int queryStart = source.indexOf('?');
        int schemeEnd = source.indexOf(':');
        if (queryStart < 0 || schemeEnd <= 0 || schemeEnd > queryStart || infoHashComponent < 0) {
            throw new IllegalArgumentException("invalid magnet");
        }

        StringBuilder normalized = new StringBuilder(source.length() + 8);
        normalized.append("magnet").append(source, schemeEnd, queryStart + 1);
        int appended = 0;
        for (int index = 0; index < components.length; index++) {
            if (!engineComponents[index]) continue;
            if (appended++ > 0) normalized.append('&');
            String component = components[index];
            if (index == infoHashComponent) {
                int equals = component.indexOf('=');
                if (equals <= 0) throw new IllegalArgumentException("invalid magnet");
                normalized.append(component, 0, equals + 1).append("urn:btih:").append(infoHash);
            } else {
                normalized.append(component);
            }
        }
        return normalized.toString();
    }

    private static String decodeQueryPart(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (IllegalArgumentException | java.io.UnsupportedEncodingException invalid) {
            throw new IllegalArgumentException("invalid magnet");
        }
    }

    private static boolean isSafeTrackerUri(String value) {
        if (value.isEmpty() || containsControl(value) || value.indexOf('\\') >= 0) return false;
        final URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException invalid) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("udp".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme)
                || "https".equalsIgnoreCase(scheme)) || uri.getHost() == null || uri.getHost().isEmpty()
                || uri.getUserInfo() != null || uri.getRawFragment() != null
                || (uri.getPort() != -1 && (uri.getPort() < 1 || uri.getPort() > 65535))) return false;
        return !isBlockedTrackerLiteral(uri.getHost());
    }

    private static void ensurePeerBlocklist(File cacheDirectory) throws IOException {
        File destination = new File(cacheDirectory, "blocklist");
        byte[] expected = PEER_BLOCKLIST_CONTENT.getBytes(StandardCharsets.UTF_8);
        if (peerBlocklistMatches(destination, expected)) return;

        AtomicFile atomicFile = new AtomicFile(destination);
        FileOutputStream output = null;
        try {
            output = atomicFile.startWrite();
            output.write(expected);
            atomicFile.finishWrite(output);
            output = null;
        } catch (IOException failure) {
            if (output != null) atomicFile.failWrite(output);
            throw new IOException("private torrent peer policy unavailable", failure);
        }
        if (!peerBlocklistMatches(destination, expected)) {
            throw new IOException("private torrent peer policy verification failed");
        }
    }

    private static boolean peerBlocklistMatches(File file, byte[] expected) {
        if (file == null || !file.isFile() || file.length() != expected.length) return false;
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream actual = new ByteArrayOutputStream(expected.length);
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (actual.size() + count > expected.length) return false;
                actual.write(buffer, 0, count);
            }
            return MessageDigest.isEqual(expected, actual.toByteArray());
        } catch (IOException invalid) {
            return false;
        }
    }

    private static boolean isBlockedTrackerLiteral(String rawHost) {
        if (rawHost == null || rawHost.isEmpty()) return true;
        String host = rawHost;
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        boolean ipv4Candidate = host.matches("[0-9.]+");
        boolean ipv6Candidate = host.indexOf(':') >= 0;
        if (!ipv4Candidate && !ipv6Candidate) return false;
        if (host.indexOf('%') >= 0) return true;
        try {
            InetAddress address = InetAddress.getByName(host);
            if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                    || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                    || address.isMulticastAddress()) return true;
            byte[] bytes = address.getAddress();
            if (address instanceof Inet4Address && bytes.length == 4) {
                int first = bytes[0] & 0xff;
                int second = bytes[1] & 0xff;
                int third = bytes[2] & 0xff;
                int fourth = bytes[3] & 0xff;
                return first == 0 || (first == 100 && second >= 64 && second <= 127)
                        || (first == 192 && second == 0 && third == 0
                                && fourth != 9 && fourth != 10)
                        || (first == 192 && second == 0 && third == 2)
                        || (first == 192 && second == 88 && third == 99)
                        || (first == 198 && (second == 18 || second == 19))
                        || (first == 198 && second == 51 && third == 100)
                        || (first == 203 && second == 0 && third == 113)
                        || first >= 224;
            }
            if (address instanceof Inet6Address && bytes.length == 16) {
                int first = bytes[0] & 0xff;
                int second = bytes[1] & 0xff;
                int third = bytes[2] & 0xff;
                int fourth = bytes[3] & 0xff;
                int fifth = bytes[4] & 0xff;
                int sixth = bytes[5] & 0xff;
                return (first & 0xfe) == 0xfc
                        || (first == 0 && second == 0x64 && third == 0xff && fourth == 0x9b
                                && bytes[4] == 0 && bytes[5] == 1)
                        || (first == 1 && second == 0 && bytes[2] == 0 && bytes[3] == 0)
                        || (first == 0x01 && second == 0 && third == 0 && fourth == 1)
                        || (first == 0x20 && second == 1 && (third & 0xfe) == 0
                                && !isPublic2001Address(bytes, third, fourth, fifth, sixth))
                        || (first == 0x20 && second == 1 && third == 0x0d && fourth == 0xb8)
                        || (first == 0x20 && second == 2)
                        || (first == 0x3f && second == 0xff && (third & 0xf0) == 0)
                        || (first == 0x5f && second == 0);
            }
            return true;
        } catch (IOException invalid) {
            return true;
        }
    }

    private static boolean isPublic2001Address(byte[] bytes, int third, int fourth,
            int fifth, int sixth) {
        if (third == 0 && fourth == 1) {
            for (int index = 4; index < 15; index++) {
                if (bytes[index] != 0) return false;
            }
            int tail = bytes[15] & 0xff;
            return tail >= 1 && tail <= 3;
        }
        if (third == 0 && fourth == 3) return true;
        if (third == 0 && (fourth == 0x20 || fourth == 0x30)
                && fifth == 0 && (sixth & 0xf0) == 0) return true;
        return third == 0 && fourth == 4 && fifth == 1 && sixth == 0x12;
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) return true;
        }
        return false;
    }

    private static String createToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        char[] hex = new char[bytes.length * 2];
        char[] alphabet = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            hex[i * 2] = alphabet[value >>> 4];
            hex[i * 2 + 1] = alphabet[value & 0x0f];
        }
        String token = new String(hex);
        if (!HEX_TOKEN.matcher(token).matches()) throw new IllegalStateException("token generation failed");
        return token;
    }

    /** Returns true only after both idempotent native removal actions are confirmed. */
    private static boolean removeTorrent(Server active, String hash) {
        if (active == null || hash == null || !HASH.matcher(hash).matches()) return false;
        boolean dropAccepted = false;
        boolean removeAccepted = false;
        try {
            JSONObject drop = new JSONObject();
            drop.put("action", "drop");
            drop.put("hash", hash);
            postJsonWithoutResponseBody(active, "/torrents", drop,
                    CLEANUP_CONNECT_TIMEOUT_MS, CLEANUP_READ_TIMEOUT_MS);
            dropAccepted = true;
        } catch (Exception | LinkageError ignored) {
            // Keep trying the upstream removal action and never disclose the torrent identity.
        }
        try {
            JSONObject remove = new JSONObject();
            remove.put("action", "rem");
            remove.put("hash", hash);
            postJsonWithoutResponseBody(active, "/torrents", remove,
                    CLEANUP_CONNECT_TIMEOUT_MS, CLEANUP_READ_TIMEOUT_MS);
            removeAccepted = true;
        } catch (Exception | LinkageError ignored) {
            // Cleanup failures are reported by callers without the torrent identity.
        }
        return dropAccepted && removeAccepted;
    }

    private static void postJsonWithoutResponseBody(Server active, String path, JSONObject body)
            throws IOException {
        HttpResponse response = request(active, "POST", path, body, API_CONNECT_TIMEOUT_MS,
                API_READ_TIMEOUT_MS);
        if (response.statusCode != HttpURLConnection.HTTP_OK) {
            throw new IOException("local torrent cleanup request failed");
        }
    }

    private static void postJsonWithoutResponseBody(Server active, String path, JSONObject body,
            int connectTimeout, int readTimeout) throws IOException {
        HttpResponse response = request(active, "POST", path, body, connectTimeout, readTimeout);
        if (response.statusCode != HttpURLConnection.HTTP_OK) {
            throw new IOException("local torrent cleanup request failed");
        }
    }

    private static boolean hasActiveSession(String hash) {
        synchronized (SESSION_LOCK) {
            Integer count = ACTIVE_SESSIONS.get(hash);
            Map<String, Integer> capabilities = ACTIVE_SESSION_CAPABILITIES.get(hash);
            return count != null && count > 0 && capabilities != null && !capabilities.isEmpty();
        }
    }

    private static void postError(PlaybackCallback callback, String message) {
        MAIN.post(() -> callback.onError(message));
    }

    private static final class MagnetInput {
        final String engineUri;
        final String infoHash;
        final Integer preferredFileIndex;
        MagnetInput(String engineUri, String infoHash, Integer preferredFileIndex) {
            this.engineUri = engineUri;
            this.infoHash = infoHash;
            this.preferredFileIndex = preferredFileIndex;
        }
    }

    private static final class TorrentInput {
        final String engineUri;
        final String infoHash;
        final File file;
        final Integer preferredFileIndex;

        TorrentInput(String engineUri, String infoHash, File file, Integer preferredFileIndex) {
            this.engineUri = engineUri;
            this.infoHash = infoHash;
            this.file = file;
            this.preferredFileIndex = preferredFileIndex;
        }
    }

    private static final class PendingSessionCleanup {
        final Context context;
        final Server server;
        final String infoHash;
        final String capability;
        final File stagedFile;
        final boolean removeTorrentAfter;
        boolean retryScheduled;

        PendingSessionCleanup(Context context, Server server, String infoHash, String capability,
                File stagedFile, boolean removeTorrentAfter) {
            this.context = context;
            this.server = server;
            this.infoHash = infoHash;
            this.capability = capability;
            this.stagedFile = stagedFile;
            this.removeTorrentAfter = removeTorrentAfter;
        }
    }

    private static final class PendingTorrentRemoval {
        final Context context;
        final Server server;
        final String infoHash;
        boolean retryScheduled;

        PendingTorrentRemoval(Context context, Server server, String infoHash) {
            this.context = context;
            this.server = server;
            this.infoHash = infoHash;
        }
    }

    private static final class TorrentOperationGate {
        final ReentrantLock lock = new ReentrantLock();
        int references;
    }

    private static final class Server {
        final String baseUrl;
        final String token;
        volatile boolean ready;
        Server(String baseUrl, String token) {
            this.baseUrl = baseUrl;
            this.token = token;
        }
    }

    private static final class HttpResponse {
        final int statusCode;
        final byte[] body;
        HttpResponse(int statusCode, byte[] body) {
            this.statusCode = statusCode;
            this.body = body;
        }
    }
}
