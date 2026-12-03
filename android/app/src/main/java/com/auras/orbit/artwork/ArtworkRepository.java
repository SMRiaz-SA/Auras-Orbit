package com.auras.orbit.artwork;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Shared Android boundary for artwork role, source, safe request headers, and retained bytes. */
public final class ArtworkRepository {
    private static final String SOURCE_REFERENCE_PREFIX = "orbit-artwork:";
    private static final String LIBRARY_REFERENCE_PREFIX = "orbit-library-artwork:";
    private static final String LIBRARY_DIRECTORY = "provider-library-artwork";
    private static final String CACHE_DIRECTORY = "provider-artwork";
    private static final int MAX_ARTWORK_BYTES = 6 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 4;
    private static final long MAX_PROFILE_BYTES = 48L * 1024L * 1024L;
    private static final int MAX_HEADER_COUNT = 64;
    private static final int MAX_HEADER_TOTAL_CHARS = 16 * 1024;
    private static final Object RETENTION_LOCK = new Object();

    private ArtworkRepository() { }

    /** Shared with Shell's quota maintenance so Player writes cannot race profile eviction. */
    public static Object retentionLock() { return RETENTION_LOCK; }

    public enum Role {
        POSTER,
        BACKDROP,
        LOGO,
        EPISODE_STILL
    }

    private enum SourceKind {
        PROVIDER,
        TMDB
    }

    /** A display-art candidate. Its credentials remain bound to the candidate's HTTPS origin. */
    public static final class Candidate {
        private final Role role;
        private final SourceKind sourceKind;
        private final String sourceId;
        private final String url;
        private final String headerOrigin;
        private final Map<String, String> headers;

        private Candidate(Role role, SourceKind sourceKind, String sourceId, String url,
                String headerOrigin, Map<String, String> headers) {
            if (role == null || sourceKind == null || isBlank(sourceId)
                    || sourceId.trim().length() > 256) {
                throw new IllegalArgumentException("Artwork role and source identity are required.");
            }
            String cleanUrl = url == null ? "" : url.trim();
            int maxUrlLength = sourceKind == SourceKind.TMDB ? 512
                    : role == Role.EPISODE_STILL ? 2048 : 8192;
            if (cleanUrl.length() > maxUrlLength
                    || (sourceKind == SourceKind.TMDB
                            ? !isSafeTmdbUrl(role, cleanUrl)
                            : !isSafeProviderUrl(cleanUrl, role))) {
                throw new IllegalArgumentException("Artwork candidate URL is not allowed.");
            }
            this.role = role;
            this.sourceKind = sourceKind;
            this.sourceId = sourceId.trim();
            this.url = cleanUrl;
            this.headerOrigin = headerOrigin == null ? "" : headerOrigin.trim();
            this.headers = sanitizeHeaders(headers);
        }

        public static Candidate provider(Role role, String sourceId, String url,
                String headerOrigin, Map<String, String> headers) {
            return new Candidate(role, SourceKind.PROVIDER, sourceId, url, headerOrigin, headers);
        }

        public static Candidate tmdb(Role role, String sourceId, String url) {
            return new Candidate(role, SourceKind.TMDB, sourceId, url, "",
                    Collections.emptyMap());
        }

        public Role role() { return role; }
        public String sourceId() { return sourceId; }
        public String url() { return url; }
        public String headerOrigin() { return headerOrigin; }
        public boolean isProviderSource() { return sourceKind == SourceKind.PROVIDER; }

        /** Returns provider credentials only for the original HTTPS artwork origin. */
        public Map<String, String> headersFor(String targetUrl) {
            if (sourceKind != SourceKind.PROVIDER || headers.isEmpty()) {
                return Collections.emptyMap();
            }
            URI image = parseUri(url);
            URI origin = parseUri(headerOrigin);
            URI target = parseUri(targetUrl);
            if (!isHttps(image) || !isHttps(origin) || !isHttps(target)
                    || image.getRawUserInfo() != null || origin.getRawUserInfo() != null
                    || target.getRawUserInfo() != null
                    || isTmdbHost(image.getHost()) || isTmdbHost(origin.getHost())
                    || isTmdbHost(target.getHost())
                    || !sameOrigin(image, origin) || !sameOrigin(image, target)) {
                return Collections.emptyMap();
            }
            return headers;
        }
    }

    /** Active connection callbacks let a caller cancel a blocked read by disconnecting it. */
    public interface FetchObserver {
        boolean isCancelled();
        void onConnectionOpened(HttpURLConnection connection);
        default void onResponseBodyReadStarted() { }
        void onConnectionClosed(HttpURLConnection connection);
    }

    /**
     * Fetches bounded image bytes with redirects pinned to the candidate origin. Provider
     * credentials are re-evaluated against each destination before every request. Poster-like
     * fetches leave MIME validation to their decoder; episode stills keep their stricter MIME gate.
     */
    public static byte[] fetch(Candidate candidate, long timeoutMillis, FetchObserver observer) {
        if (candidate == null || timeoutMillis <= 0L
                || timeoutMillis > Long.MAX_VALUE / 1_000_000L) return null;
        URI initial = parseUri(candidate.url);
        if (initial == null || isCleartextArtworkWithQuery(initial)) return null;
        long startedNanos = System.nanoTime();
        long timeoutNanos = timeoutMillis * 1_000_000L;
        URI current = initial;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            if (isFetchCancelled(observer) || remainingMillis(startedNanos, timeoutNanos) <= 0L
                    || !sameOrigin(initial, current)) return null;
            HttpURLConnection connection = null;
            try {
                URL url = current.toURL();
                connection = (HttpURLConnection) url.openConnection();
                if (observer != null) observer.onConnectionOpened(connection);
                if (isFetchCancelled(observer)) return null;

                int remaining = remainingMillis(startedNanos, timeoutNanos);
                if (remaining <= 0L) return null;
                boolean episodeStill = candidate.role == Role.EPISODE_STILL;
                int connectTimeoutLimit = episodeStill ? 2_500 : 5_000;
                int readTimeoutLimit = episodeStill ? 2_500 : 7_000;
                int connectTimeout = (int) Math.min(connectTimeoutLimit,
                        Math.max(1L, remaining / 2L));
                int responseTimeout = (int) Math.min(readTimeoutLimit,
                        Math.max(1L, remaining - connectTimeout));
                connection.setConnectTimeout(Math.max(1, connectTimeout));
                connection.setReadTimeout(responseTimeout);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setRequestMethod("GET");
                if (episodeStill) connection.setRequestProperty("Accept", "image/*");
                for (Map.Entry<String, String> header : candidate.headersFor(current.toString())
                        .entrySet()) {
                    if ("accept".equalsIgnoreCase(header.getKey())) {
                        if (!episodeStill) {
                            connection.setRequestProperty(header.getKey(), header.getValue());
                        }
                        continue;
                    }
                    if ("host".equalsIgnoreCase(header.getKey())) continue;
                    connection.setRequestProperty(header.getKey(), header.getValue());
                }

                int status = connection.getResponseCode();
                if (isFetchCancelled(observer)
                        || remainingMillis(startedNanos, timeoutNanos) <= 0L) return null;
                if (isRedirect(status)) {
                    if (redirect == MAX_REDIRECTS) return null;
                    String location = connection.getHeaderField("Location");
                    if (isBlank(location) || location.length() > 8_192) return null;
                    URI next = current.resolve(location.trim()).normalize();
                    if (!isSafeRedirect(candidate, initial, next)) return null;
                    current = next;
                    continue;
                }
                if (status < HttpURLConnection.HTTP_OK
                        || status >= HttpURLConnection.HTTP_MULT_CHOICE) return null;
                String contentType = connection.getContentType();
                if (candidate.role == Role.EPISODE_STILL && contentType != null
                        && !contentType.trim().toLowerCase(Locale.ROOT).startsWith("image/")) {
                    return null;
                }
                int contentLength = connection.getContentLength();
                if (contentLength > MAX_ARTWORK_BYTES) return null;
                remaining = remainingMillis(startedNanos, timeoutNanos);
                if (remaining <= 0L) return null;
                connection.setReadTimeout((int) Math.min(readTimeoutLimit, remaining));
                ByteArrayOutputStream output = new ByteArrayOutputStream(
                        contentLength > 0 ? contentLength : 16 * 1024);
                try (InputStream input = connection.getInputStream()) {
                    byte[] buffer = new byte[8 * 1024];
                    int total = 0;
                    int count;
                    boolean notifiedReadStart = false;
                    while (true) {
                        if (isFetchCancelled(observer)) return null;
                        remaining = remainingMillis(startedNanos, timeoutNanos);
                        if (remaining <= 0L) return null;
                        connection.setReadTimeout((int) Math.min(readTimeoutLimit, remaining));
                        if (!notifiedReadStart) {
                            if (observer != null) observer.onResponseBodyReadStarted();
                            notifiedReadStart = true;
                        }
                        count = input.read(buffer);
                        if (count == -1) break;
                        if (isFetchCancelled(observer)
                                || remainingMillis(startedNanos, timeoutNanos) <= 0L
                                || count > MAX_ARTWORK_BYTES - total) return null;
                        if (count == 0) continue;
                        output.write(buffer, 0, count);
                        total += count;
                    }
                }
                byte[] bytes = output.toByteArray();
                return bytes.length == 0 ? null : bytes;
            } catch (Exception unavailable) {
                return null;
            } finally {
                if (connection != null) {
                    try {
                        if (observer != null) observer.onConnectionClosed(connection);
                    } catch (RuntimeException ignored) {
                        // Connection disconnect remains mandatory even if an observer fails.
                    }
                    connection.disconnect();
                }
            }
        }
        return null;
    }

    /** Stable opaque source identity, compatible with Orbit's existing Android artwork refs. */
    public static String sourceReference(String profileId, Candidate candidate) {
        if (isBlank(profileId) || candidate == null) return "";
        try {
            String digest = artworkDigest(profileId, candidate.sourceId, candidate.url);
            return SOURCE_REFERENCE_PREFIX + sha256(profileId) + ":" + digest;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Orbit could not identify artwork.");
        }
    }

    public static String sourceReference(String profileId, String sourceId, String url) {
        try {
            return sourceReference(profileId, Candidate.provider(Role.POSTER, sourceId, url,
                    url, Collections.emptyMap()));
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }

    /** Profile-scoped retained reference; the URL, query, and request headers are not stored. */
    public static String libraryReference(String profileId, Candidate candidate) {
        String source = sourceReference(profileId, candidate);
        return libraryReference(profileId, source);
    }

    public static String libraryReference(String profileId, String sourceReference) {
        if (isBlank(profileId)) return "";
        try {
            String profileHash = sha256(profileId);
            if (isLibraryReference(sourceReference)) {
                return profileHash.equals(profileHash(sourceReference, true))
                        ? sourceReference : "";
            }
            if (!isSourceReference(sourceReference)) return "";
            String sourceProfile = profileHash(sourceReference, false);
            if (!sourceProfile.isEmpty() && !profileHash.equals(sourceProfile)) return "";
            return LIBRARY_REFERENCE_PREFIX + profileHash + ":" + digest(sourceReference, false);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Orbit could not identify retained artwork.");
        }
    }

    public static String retainDownloadedBytes(Context context, String profileId,
            Candidate candidate, byte[] bytes) {
        return retainDownloadedBytes(context, profileId, candidate, bytes, null);
    }

    public static String retainDownloadedBytes(Context context, String profileId,
            Candidate candidate, byte[] bytes, Set<String> pinnedReferences) {
        if (candidate == null) return "";
        String source = sourceReference(profileId, candidate);
        String retained = libraryReference(profileId, source);
        return retainReferenceBytes(context, profileId, source, retained, bytes,
                pinnedReferences) ? retained : "";
    }

    /** Retains bytes fetched elsewhere only after image validation and profile/reference checks. */
    public static boolean retainReferenceBytes(Context context, String profileId,
            String sourceReference, String retainedReference, byte[] bytes) {
        return retainReferenceBytes(context, profileId, sourceReference, retainedReference,
                bytes, null);
    }

    public static boolean retainReferenceBytes(Context context, String profileId,
            String sourceReference, String retainedReference, byte[] bytes,
            Set<String> pinnedReferences) {
        if (context == null || isBlank(profileId) || !isSourceReference(sourceReference)
                || !isLibraryReference(retainedReference) || !isValidImageBytes(bytes)) return false;
        try {
            String expectedProfile = sha256(profileId);
            String sourceProfile = profileHash(sourceReference, false);
            if ((!sourceProfile.isEmpty() && !expectedProfile.equals(sourceProfile))
                    || !expectedProfile.equals(profileHash(retainedReference, true))
                    || !digest(sourceReference, false).equals(digest(retainedReference, true))) {
                return false;
            }
            synchronized (RETENTION_LOCK) {
                File target = retainedFile(context, retainedReference);
                if (target == null) return false;
                if (isValidRetainedFile(target)) return true;
                if (target.exists() && !target.delete()) return false;
                if (!makeProfileCapacityAvailable(target.getParentFile(), bytes.length,
                        retainedReference, pinnedReferences)) return false;
                return writeValidatedBytes(target, bytes);
            }
        } catch (NoSuchAlgorithmException | IOException ignored) {
            return false;
        }
    }

    public static String libraryReferenceFromUrl(String profileId, String sourceId, String url) {
        try {
            return libraryReference(profileId, Candidate.provider(Role.POSTER, sourceId,
                    url, url, Collections.emptyMap()));
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }

    public static boolean isSourceReference(String reference) {
        return isReference(reference, SOURCE_REFERENCE_PREFIX, true);
    }

    public static boolean isLibraryReference(String reference) {
        return isReference(reference, LIBRARY_REFERENCE_PREFIX, false);
    }

    public static boolean isLibraryReferenceForProfile(String profileId, String reference) {
        if (isBlank(profileId) || !isLibraryReference(reference)) return false;
        try {
            return sha256(profileId).equals(profileHash(reference, true));
        } catch (NoSuchAlgorithmException impossible) {
            return false;
        }
    }

    public static boolean isSha256Hex(String value) { return isSha256(value); }

    public static String digest(String reference, boolean libraryReference) {
        String prefix = libraryReference ? LIBRARY_REFERENCE_PREFIX : SOURCE_REFERENCE_PREFIX;
        if (!isReference(reference, prefix, !libraryReference)) return "";
        String encoded = reference.substring(prefix.length());
        int separator = encoded.indexOf(':');
        return separator < 0 ? encoded : encoded.substring(separator + 1);
    }

    public static String profileHash(String reference, boolean libraryReference) {
        String prefix = libraryReference ? LIBRARY_REFERENCE_PREFIX : SOURCE_REFERENCE_PREFIX;
        if (!isReference(reference, prefix, !libraryReference)) return "";
        String encoded = reference.substring(prefix.length());
        int separator = encoded.indexOf(':');
        return separator < 0 ? "" : encoded.substring(0, separator);
    }

    public static File retainedFile(Context context, String reference) {
        if (context == null || !isLibraryReference(reference)) return null;
        String profileHash = profileHash(reference, true);
        String digest = digest(reference, true);
        if (!isSha256(profileHash) || !isSha256(digest)) return null;
        File directory = retainedDirectory(context, profileHash);
        if (directory == null) return null;
        return new File(directory, digest + ".img");
    }

    public static File retainedDirectory(Context context, String profileHash) {
        if (context == null || !isSha256(profileHash)) return null;
        File directory = new File(context.getApplicationContext().getFilesDir(),
                LIBRARY_DIRECTORY + File.separator + profileHash);
        if (!directory.isDirectory() && !directory.mkdirs()) return null;
        return directory;
    }

    public static File sourceCacheFile(Context context, String reference) {
        if (context == null || !isSourceReference(reference)) return null;
        String digest = digest(reference, false);
        if (!isSha256(digest)) return null;
        File directory = new File(context.getApplicationContext().getCacheDir(), CACHE_DIRECTORY);
        if (!directory.isDirectory() && !directory.mkdirs()) return null;
        return new File(directory, digest + ".img");
    }

    public static boolean isRetainedFileAvailable(Context context, String reference) {
        synchronized (RETENTION_LOCK) {
            File file = retainedFile(context, reference);
            if (isValidRetainedFile(file)) return true;
            if (file != null && file.exists()) file.delete();
            return false;
        }
    }

    public static boolean isValidImageBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_ARTWORK_BYTES) return false;
        Bitmap decoded = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                    || bounds.outWidth > 16_384 || bounds.outHeight > 16_384) return false;
            int sample = 1;
            while (Math.max(bounds.outWidth / sample, bounds.outHeight / sample) > 64) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            return decoded != null;
        } catch (RuntimeException invalidImage) {
            return false;
        } finally {
            if (decoded != null && !decoded.isRecycled()) decoded.recycle();
        }
    }

    public static byte[] readBoundedFile(File source) {
        if (source == null || !source.isFile() || source.length() <= 0
                || source.length() > MAX_ARTWORK_BYTES) return null;
        try (InputStream input = new java.io.FileInputStream(source);
                java.io.ByteArrayOutputStream output =
                        new java.io.ByteArrayOutputStream((int) source.length())) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count <= 0 || count > MAX_ARTWORK_BYTES - total) return null;
                output.write(buffer, 0, count);
                total += count;
            }
            return output.size() == 0 ? null : output.toByteArray();
        } catch (IOException ignored) {
            return null;
        }
    }

    private static boolean isValidRetainedFile(File file) {
        if (file == null || !file.isFile() || file.length() <= 0
                || file.length() > MAX_ARTWORK_BYTES) return false;
        return isValidImageBytes(readBoundedFile(file));
    }

    private static boolean writeValidatedBytes(File target, byte[] bytes) throws IOException {
        File parent = target.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) return false;
        File temporary = File.createTempFile(target.getName() + ".", ".tmp", parent);
        try {
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes);
                output.flush();
                output.getFD().sync();
            }
            temporary.setLastModified(System.currentTimeMillis());
            if (target.exists() && !target.delete()) return false;
            if (!temporary.renameTo(target)) return false;
            target.setLastModified(System.currentTimeMillis());
            return isValidRetainedFile(target);
        } finally {
            if (temporary.exists()) temporary.delete();
        }
    }

    private static boolean makeProfileCapacityAvailable(File directory, long incomingBytes,
            String protectedReference, Set<String> pinnedReferences) {
        if (directory == null || incomingBytes < 0L || incomingBytes > MAX_ARTWORK_BYTES) return false;
        File[] files = directory.listFiles();
        if (files == null) return false;
        boolean preserveExisting = pinnedReferences == null;
        Set<String> pinned = preserveExisting ? Collections.emptySet() : pinnedReferences;
        long total = 0L;
        LinkedHashMap<File, String> unpinned = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        for (File file : files) {
            if (!file.isFile()) continue;
            if (file.getName().endsWith(".tmp")) {
                if (file.lastModified() <= 0L
                        || now - file.lastModified() > 60L * 60L * 1000L) file.delete();
                continue;
            }
            if (!file.getName().endsWith(".img")) continue;
            String digest = file.getName().substring(0, file.getName().length() - 4);
            if (!isSha256(digest) || file.length() <= 0L
                    || file.length() > MAX_ARTWORK_BYTES || !isValidRetainedFile(file)) {
                file.delete();
                continue;
            }
            String reference = LIBRARY_REFERENCE_PREFIX + directory.getName() + ":" + digest;
            if (preserveExisting || reference.equals(protectedReference) || pinned.contains(reference)) {
                total += file.length();
            } else {
                unpinned.put(file, reference);
            }
        }
        if (preserveExisting) return total + incomingBytes <= MAX_PROFILE_BYTES;
        if (total + incomingBytes <= MAX_PROFILE_BYTES) {
            for (File file : unpinned.keySet()) file.delete();
            return true;
        }
        ArrayList<File> oldestFirst = new ArrayList<>(unpinned.keySet());
        Collections.sort(oldestFirst, (left, right) ->
                Long.compare(left.lastModified(), right.lastModified()));
        for (File file : oldestFirst) {
            if (total + incomingBytes <= MAX_PROFILE_BYTES) break;
            if (file.delete()) unpinned.remove(file);
        }
        return total + incomingBytes <= MAX_PROFILE_BYTES;
    }

    private static boolean isReference(String value, String prefix, boolean allowLegacy) {
        if (value == null || !value.startsWith(prefix)) return false;
        String encoded = value.substring(prefix.length());
        if (allowLegacy && encoded.length() == 64) return isSha256(encoded);
        return encoded.length() == 129 && encoded.charAt(64) == ':'
                && isSha256(encoded.substring(0, 64))
                && isSha256(encoded.substring(65));
    }

    private static String artworkDigest(String profileId, String sourceId, String url)
            throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        updateLengthPrefixed(digest, profileId);
        updateLengthPrefixed(digest, sourceId);
        updateLengthPrefixed(digest, url.trim());
        return hex(digest.digest());
    }

    private static String sha256(String value) throws NoSuchAlgorithmException {
        return hex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static void updateLengthPrefixed(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update((byte) (bytes.length >>> 24));
        digest.update((byte) (bytes.length >>> 16));
        digest.update((byte) (bytes.length >>> 8));
        digest.update((byte) bytes.length);
        digest.update(bytes);
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return result.toString();
    }

    private static boolean isSha256(String value) {
        if (value == null || value.length() != 64) return false;
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (!((current >= '0' && current <= '9') || (current >= 'a' && current <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, String> sanitizeHeaders(Map<String, String> supplied) {
        if (supplied == null || supplied.isEmpty()) return Collections.emptyMap();
        LinkedHashMap<String, String> safe = new LinkedHashMap<>();
        int totalChars = 0;
        for (Map.Entry<String, String> entry : supplied.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (isBlank(name) || value == null || name.length() > 256 || value.length() > 2048
                    || !isHeaderName(name) || hasHeaderControl(value)) continue;
            String lower = name.toLowerCase(Locale.ROOT);
            if ("host".equals(lower) || "connection".equals(lower)
                    || "proxy-authorization".equals(lower) || "proxy-connection".equals(lower)
                    || "content-length".equals(lower) || "transfer-encoding".equals(lower)
                    || "upgrade".equals(lower)) continue;
            totalChars += name.length() + value.length();
            if (totalChars > MAX_HEADER_TOTAL_CHARS) break;
            safe.put(name, value);
            if (safe.size() >= MAX_HEADER_COUNT) break;
        }
        return safe.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(safe);
    }

    private static boolean isHeaderName(String name) {
        for (int index = 0; index < name.length(); index++) {
            char current = name.charAt(index);
            if (!((current >= 'a' && current <= 'z') || (current >= 'A' && current <= 'Z')
                    || (current >= '0' && current <= '9')
                    || "!#$%&'*+-.^_`|~".indexOf(current) >= 0)) return false;
        }
        return true;
    }

    private static boolean hasHeaderControl(String value) {
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current == '\r' || current == '\n' || current == '\u0000'
                    || (Character.isISOControl(current) && current != '\t')) return true;
        }
        return false;
    }

    private static boolean isSafeProviderUrl(String value, Role role) {
        int maxLength = role == Role.EPISODE_STILL ? 2048 : 8192;
        if (value.length() > maxLength) return false;
        URI uri = parseUri(value);
        if (uri == null || uri.getHost() == null || uri.getHost().isEmpty()
                || uri.getRawUserInfo() != null || uri.getPort() == 0 || uri.getPort() > 65535) {
            return false;
        }
        if (role == Role.EPISODE_STILL && uri.getRawFragment() != null) return false;
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) return false;
        return "https".equalsIgnoreCase(scheme) || uri.getRawQuery() == null;
    }

    private static boolean isSafeRedirect(Candidate candidate, URI initial, URI next) {
        if (candidate == null || next == null || !sameOrigin(initial, next)) return false;
        String target = next.toString();
        return candidate.sourceKind == SourceKind.TMDB
                ? isSafeTmdbUrl(candidate.role, target)
                : isSafeProviderUrl(target, candidate.role) && !isCleartextArtworkWithQuery(next);
    }

    private static boolean isCleartextArtworkWithQuery(URI uri) {
        return uri != null && "http".equalsIgnoreCase(uri.getScheme())
                && uri.getRawQuery() != null;
    }

    private static boolean isRedirect(int status) {
        return status == HttpURLConnection.HTTP_MOVED_PERM
                || status == HttpURLConnection.HTTP_MOVED_TEMP
                || status == HttpURLConnection.HTTP_SEE_OTHER
                || status == 307 || status == 308;
    }

    private static boolean isFetchCancelled(FetchObserver observer) {
        return Thread.currentThread().isInterrupted()
                || observer != null && observer.isCancelled();
    }

    private static int remainingMillis(long startedNanos, long timeoutNanos) {
        long elapsedNanos = System.nanoTime() - startedNanos;
        long remainingNanos = timeoutNanos - elapsedNanos;
        if (remainingNanos <= 0L) return 0;
        long remainingMillis = (remainingNanos + 999_999L) / 1_000_000L;
        return (int) Math.min(Integer.MAX_VALUE, remainingMillis);
    }

    private static boolean isSafeTmdbUrl(Role role, String value) {
        URI uri = parseUri(value);
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())
                || !"image.tmdb.org".equalsIgnoreCase(uri.getHost())
                || uri.getPort() != -1 || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) return false;
        String path = uri.getPath();
        if (path == null || !path.matches("/t/p/[A-Za-z0-9._/-]{1,400}") || path.contains("..")) {
            return false;
        }
        if (role == Role.EPISODE_STILL) {
            if (value.length() < 32 || value.length() > 512
                    || !path.startsWith("/t/p/original/")) return false;
            String stillPath = path.substring("/t/p/original/".length());
            return stillPath.length() >= 2 && stillPath.length() <= 201;
        }
        return role == Role.POSTER || role == Role.BACKDROP;
    }

    private static boolean isTmdbHost(String host) {
        if (host == null) return false;
        String normalized = host.toLowerCase(Locale.ROOT);
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return "tmdb.org".equals(normalized) || normalized.endsWith(".tmdb.org")
                || "themoviedb.org".equals(normalized)
                || normalized.endsWith(".themoviedb.org");
    }

    private static URI parseUri(String value) {
        if (isBlank(value)) return null;
        try {
            return new URI(value.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean isHttps(URI uri) {
        return uri != null && "https".equalsIgnoreCase(uri.getScheme());
    }

    private static boolean sameOrigin(URI left, URI right) {
        if (left == null || right == null || left.getHost() == null || right.getHost() == null) {
            return false;
        }
        String leftScheme = left.getScheme().toLowerCase(Locale.ROOT);
        String rightScheme = right.getScheme().toLowerCase(Locale.ROOT);
        return leftScheme.equals(rightScheme)
                && left.getHost().equalsIgnoreCase(right.getHost())
                && effectivePort(left) == effectivePort(right);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
