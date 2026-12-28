package com.auras.orbit.extensions;

import android.content.Context;
import com.auras.orbit.providers.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Host-owned movie-only adapter. No plugin objects or executable hooks enter the host. */
public final class IsolatedMediaProvider implements MediaProvider {
    private final Context context;
    private final File archive;
    private final String digest, entry, plugin, profile;
    private final int index;
    private final Set<String> origins;
    private final BooleanSupplier current;
    private final ProviderDescriptor descriptor;
    private final long archiveLength, archiveModified;
    private final Object archiveFileKey;
    private final okhttp3.OkHttpClient playbackClient = IsolatedPlaybackCapability.newClient();

    IsolatedMediaProvider(Context context, File archive, String digest, String entry, String plugin,
            String profile, int index, String name, boolean home, Set<String> origins, BooleanSupplier current) {
        this.context = context.getApplicationContext(); this.archive = archive; this.digest = digest;
        this.entry = entry; this.plugin = plugin; this.profile = profile; this.index = index;
        this.origins = IsolatedHttpsCapability.normalizeOrigins(origins); this.current = current;
        this.archiveLength = archive.length(); this.archiveModified = archive.lastModified();
        this.archiveFileKey = fileKey(archive);
        this.descriptor = isolatedDescriptor("cs3:" + plugin + ":provider-" + index, name, home);
    }
    static ProviderDescriptor isolatedDescriptor(String id, String name, boolean home) {
        return new ProviderDescriptor(id, name, home, true, false, true, true, true, false);
    }
    @Override public ProviderDescriptor descriptor() { return descriptor; }
    @Override public String owningPluginId() { return plugin; }
    @Override public String profileScopeId() { return profile; }
    @Override public String registeredPluginArchiveSha256() { return digest; }
    @Override public boolean isRegistrationCurrent() {
        return archiveFileKey != null && archiveFileKey.equals(fileKey(archive))
                && archive.isFile() && archive.length() == archiveLength && archive.lastModified() == archiveModified
                && current.getAsBoolean();
    }
    private static Object fileKey(File file) {
        try {
            return Files.readAttributes(file.toPath(), BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey();
        } catch (IOException | RuntimeException unavailable) { return null; }
    }
    private JSONObject call(String operation, String argument) throws Exception {
        if (!isRegistrationCurrent()) throw new IllegalStateException("Isolated registration expired");
        JSONObject result = IsolatedPluginClient.operation(context, archive, digest, entry, index,
                operation, argument, descriptor.name, origins);
        if (!isRegistrationCurrent()) throw new IllegalStateException("Isolated registration expired");
        return result;
    }
    private String url(JSONObject row, String key, int limit) throws Exception {
        String value = row.getString(key);
        if (value.length() > limit || value.indexOf('\0') >= 0) throw new IllegalArgumentException("Invalid field");
        return value;
    }
    private String artwork(JSONObject row) throws Exception {
        // The general image loader does not enforce the isolated broker policy.
        return "";
    }
    private String id(String url) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                (descriptor.id + "\n" + url).getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (byte b : hash) out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }
    private MediaItem item(JSONObject row, boolean details) throws Exception {
        String locator = url(row, "url", 2048), name = url(row, "name", 256);
        if (locator.isEmpty() || name.isEmpty()) throw new IllegalArgumentException("Invalid movie identity");
        String payload = "";
        int year = details ? row.getInt("year") : 0;
        MediaKind kind = MediaKind.valueOf(url(row, "kind", 16));
        if (kind != MediaKind.MOVIE && kind != MediaKind.SERIES) throw new IllegalArgumentException("Invalid kind");
        ArrayList<MediaItem.EpisodeItem> episodes = new ArrayList<>();
        if (details) {
            JSONArray rows = row.getJSONArray("episodes");
            if (rows.length() > 64 || (kind == MediaKind.MOVIE && rows.length() != 0))
                throw new IllegalArgumentException("Episode budget");
            HashSet<String> coordinates = new HashSet<>();
            for (int i=0; i<rows.length(); i++) {
                JSONObject ep = rows.getJSONObject(i);
                int season = ep.getInt("season"), number = ep.getInt("number");
                String key = season + ":" + number;
                if (season < 0 || season > 999 || number < 0 || number > 9999 || !coordinates.add(key))
                    throw new IllegalArgumentException("Invalid episode identity");
                episodes.add(new MediaItem.EpisodeItem(id(locator + "\n" + key), url(ep, "name", 240),
                            season, number, "", "", 0, "", 0, "", url(ep, "data", 2048)));
            }
        }
        if (details && kind == MediaKind.MOVIE) payload = url(row, "data", 2048);
        return new MediaItem(id(locator), name, kind, locator, artwork(row),
                year >= 1800 && year <= 3000 ? Integer.toString(year) : "",
                details ? url(row, "plot", 8192) : "", payload, Collections.emptyList(), 0,
                "", "", "", Collections.emptyMap(), "", Collections.emptyList(),
                Collections.emptyList(), episodes);
    }
    @Override public List<MediaItem> search(SearchRequest request) throws Exception {
        if (request.page != 1) throw new UnsupportedOperationException("Isolated search supports one complete page");
        JSONArray rows = call("search", request.query).getJSONArray("items");
        if (rows.length() > 32) throw new IllegalArgumentException("Search budget");
        ArrayList<MediaItem> results = new ArrayList<>();
        for (int i=0; i<rows.length(); i++) {
            MediaItem item = item(rows.getJSONObject(i), false);
            if (request.type == SearchType.ALL || (request.type == SearchType.MOVIES && item.kind == MediaKind.MOVIE)
                    || (request.type == SearchType.SERIES && item.kind == MediaKind.SERIES)) results.add(item);
        }
        return Collections.unmodifiableList(results);
    }
    @Override public List<HomeSection> loadHome(HomeRequest request) throws Exception {
        if (!descriptor.homeFeed || request.page != 1 || request.isSectionRequest()
                || request.isProviderContinuationRequest() || !request.cursor.isEmpty())
            throw new UnsupportedOperationException("Isolated Home supports the initial complete page");
        JSONArray sections = call("home", "1").getJSONArray("sections");
        if (sections.length() > 16) throw new IllegalArgumentException("Home section budget");
        ArrayList<HomeSection> result = new ArrayList<>();
        for (int i=0; i<sections.length(); i++) {
            JSONObject section = sections.getJSONObject(i);
            JSONArray rows = section.getJSONArray("items");
            if (rows.length() > 16) throw new IllegalArgumentException("Home item budget");
            ArrayList<MediaItem> items = new ArrayList<>();
            for (int j=0; j<rows.length(); j++) {
                MediaItem item = item(rows.getJSONObject(j), false);
                if (request.mediaKinds.isEmpty() || request.mediaKinds.contains(item.kind)) items.add(item);
            }
            result.add(new HomeSection(descriptor.id + ":home-" + i, url(section, "name", 256), items, ""));
        }
        return Collections.unmodifiableList(result);
    }
    @Override public ProviderSearchPage searchPage(SearchRequest request) throws Exception {
        return new ProviderSearchPage(search(request), 0);
    }
    @Override public MediaItem loadDetails(String locator) throws Exception {
        MediaItem result = item(call("details", locator), true);
        if (!locator.equals(result.detailUrl))
            throw new IllegalArgumentException("Movie identity changed");
        return result;
    }
    static String playbackMimeType(String type) {
        if ("M3U8".equals(type)) return "application/x-mpegurl";
        if ("VIDEO".equals(type)) return "video/mp4";
        throw new IllegalArgumentException("Unsupported playback type");
    }
    @Override public ProviderLinkResult resolveLinks(String payload, boolean casting) throws Exception {
        if (casting || payload == null || payload.isEmpty() || payload.length() > 2048 || origins.isEmpty())
            throw new UnsupportedOperationException("Isolated playback requires an approved direct origin");
        JSONObject result = call("links", payload);
        JSONArray rows = result.getJSONArray("links");
        if (rows.length() < 1 || rows.length() > 16) throw new IllegalArgumentException("Link budget");
        ArrayList<ProviderLinkCandidate> links = new ArrayList<>();
        ArrayList<ProviderSubtitleCandidate> subtitles = new ArrayList<>();
        Map<String, String> subtitleUrls = new HashMap<>();
        JSONArray tracks = result.getJSONArray("subtitles");
        if (tracks.length() > 16) throw new IllegalArgumentException("Subtitle budget");
        for (int i=0; i<tracks.length(); i++) {
            JSONObject track = tracks.getJSONObject(i);
            String target = url(track, "url", 2048);
            String mime = com.auras.orbit.player.SubtitleFormat.mimeType(target, url(track, "mime", 128));
            if (mime == null || !IsolatedHttpsCapability.permits(origins, target))
                throw new IllegalArgumentException("Unsupported subtitle");
            String token = "https://orbit-isolated.invalid/subtitle/" + UUID.randomUUID();
            subtitleUrls.put(token, target);
            subtitles.add(new ProviderSubtitleCandidate("isolated-subtitle-" + i,
                    url(track, "language", 32), token, Collections.emptyMap(), mime));
        }
        for (int i=0; i<rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String root = url(row, "url", 2048), type = url(row, "type", 16);
                if ((!type.equals("VIDEO") && !type.equals("M3U8")) || !IsolatedHttpsCapability.permits(origins, root))
                    throw new IllegalArgumentException("Unsupported playback source");
                String token = "https://orbit-isolated.invalid/" + UUID.randomUUID();
                IsolatedPlaybackCapability capability = new IsolatedPlaybackCapability(root, profile, origins,
                        () -> isRegistrationCurrent(), playbackClient, subtitleUrls);
                links.add(new ProviderLinkCandidate(token, url(row, "name", 256), descriptor.name,
                        token, "", row.getInt("quality"), type, "", Collections.emptyMap(),
                        Collections.emptyList(), null, playbackMimeType(type), "", capability));
        }
        if (!isRegistrationCurrent()) throw new IllegalStateException("Isolated registration expired");
        return new ProviderLinkResult(true, links, subtitles, "");
    }
}
