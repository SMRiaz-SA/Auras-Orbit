package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.stremio.StremioAddonRegistry;
import com.auras.orbit.stremio.StremioAddonService;
import com.auras.orbit.stremio.StremioMediaProvider;
import com.auras.orbit.ui.OrbitShellActivity;
import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Actual Home card click through the installed, loopback Stremio adapter and native player.
 * Only the isolated metaBenchmark application is eligible. The expired case retries by
 * returning to Home and selecting the card again, which must obtain a fresh stream.
 */
@RunWith(AndroidJUnit4.class)
public final class HomeSeriesPlaybackQualificationTest {
    @Test public void seriesHomeResume() throws Exception { exercise(false); }
    @Test public void expiredStreamThenHomeRetry() throws Exception { exercise(true); }

    private void exercise(boolean expired) throws Exception {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Context target = inst.getTargetContext();
        assertEquals("com.auras.orbit.metabench", target.getPackageName());
        OrbitApplication app = (OrbitApplication) target.getApplicationContext();
        String profile = app.getActiveProfileId();
        if (profile == null || profile.isEmpty()) {
            com.auras.orbit.profile.LocalProfileStore.Profile created =
                    app.getLocalProfileStore().createProfile("Home playback fixture");
            assertNotNull(created);
            assertTrue(app.getLocalProfileStore().mergeArchiveProfiles(new org.json.JSONArray(), created.id));
            profile = app.getActiveProfileId();
        }
        assertNotNull(profile);
        assertFalse(profile.isEmpty());
        try (Fixture server = new Fixture(inst.getContext(), expired)) {
            StremioAddonService service = new StremioAddonService(target);
            StremioAddonService.Preview preview = service.previewManifest(server.base() + "/manifest.json");
            StremioAddonRegistry.InstalledAddon addon = service.install(preview);
            OrbitShellActivity shell = null;
            try {
                StremioMediaProvider provider = new StremioMediaProvider(service, addon, service.refresh(addon));
                String token = "stremio1." + addon.installationId + ".meta.c2VyaWVz.Zml4dHVyZS1zZXJpZXM";
                MediaItem details = provider.loadDetails(token);
                assertEquals(1, details.episodes.size());
                MediaItem.EpisodeItem episode = details.episodes.get(0);
                String sourceId = "stremio-" + hash(profile + "\n" + provider.descriptor().id).substring(0, 32);
                SavedTitle seed = new SavedTitle(details.stableId, sourceId, details.title, "SERIES",
                        details.detailUrl, "", "2025", "");
                assertTrue(app.getLocalLibraryStore().recordPlaybackProgress(profile, seed, 1000L, 60000L,
                        episode.stableId, episode.title, episode.season, episode.number));
                shell = (OrbitShellActivity) inst.startActivitySync(new Intent(target, OrbitShellActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                final OrbitShellActivity home = shell;
                View proceed = awaitView(inst, home, null, "Continue", 5000);
                if (proceed != null) inst.runOnMainSync(() -> proceed.performClick());
                String tag = (String) invokeStaticTag(home, seed);
                for (int attempt = 0; attempt < (expired ? 2 : 1); attempt++) {
                    View card = awaitView(inst, home, tag, null, 30000);
                    assertNotNull("actual Home Continue Watching card", card);
                    Instrumentation.ActivityMonitor monitor = inst.addMonitor(OrbitPlayerActivity.class.getName(), null, false);
                    Activity player = null;
                    try {
                        inst.runOnMainSync(() -> assertTrue("Home card click", card.performClick()));
                        player = inst.waitForMonitorWithTimeout(monitor, 30000);
                        assertTrue("native player opened from Home", player instanceof OrbitPlayerActivity);
                        final Activity current = player;
                        AtomicBoolean reached = new AtomicBoolean();
                        long deadline = SystemClock.elapsedRealtime() + 45000;
                        while (!reached.get() && SystemClock.elapsedRealtime() < deadline) {
                            inst.runOnMainSync(() -> {
                                androidx.media3.common.Player p = (androidx.media3.common.Player) field(current, "player");
                                if (p != null && (expired && server.expiredRequests.get() > 0
                                        && p.getPlayerError() != null || p.isPlaying())) reached.set(true);
                            });
                            if (!reached.get()) SystemClock.sleep(200);
                        }
                        assertTrue("native playback or expired response observed", reached.get());
                        inst.runOnMainSync(() -> {
                            PlaybackRequest request = (PlaybackRequest) field(current, "request");
                            assertNotNull(request);
                            assertEquals(details.stableId, request.media.stableId);
                            assertEquals(episode.stableId, request.episode.id);
                            if (!expired) assertEquals(1000L, request.initialPositionMs);
                        });
                        if (expired && attempt == 0) assertTrue("expired URL was requested", server.expiredRequests.get() > 0);
                        else assertTrue("fresh media requested", server.mediaRequests.get() > 0);
                    } finally {
                        inst.removeMonitor(monitor);
                        if (player != null) {
                            Activity current = player;
                            inst.runOnMainSync(current::finish);
                            long deadline = SystemClock.elapsedRealtime() + 10000;
                            while (!current.isDestroyed() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
                        }
                    }
                }
            } finally {
                if (shell != null) { OrbitShellActivity current = shell; inst.runOnMainSync(current::finish); }
                service.uninstall(addon.installationId);
            }
        }
    }

    private static Object invokeStaticTag(OrbitShellActivity shell, SavedTitle title) throws Exception {
        Method m = OrbitShellActivity.class.getDeclaredMethod("homeContinueWatchingFocusTag", SavedTitle.class);
        m.setAccessible(true);
        return m.invoke(shell, title);
    }
    private static Object field(Object obj, String name) {
        try {
            Field f = OrbitPlayerActivity.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(obj);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private static View awaitView(Instrumentation inst, Activity activity, String tag, String text, long timeout) {
        AtomicReference<View> found = new AtomicReference<>();
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (found.get() == null && SystemClock.elapsedRealtime() < deadline) {
            inst.runOnMainSync(() -> found.set(find(activity.getWindow().getDecorView(), tag, text)));
            if (found.get() == null) SystemClock.sleep(150);
        }
        return found.get();
    }
    private static View find(View view, String tag, String text) {
        if (tag != null && tag.equals(view.getTag())) return view;
        if (text != null && view instanceof android.widget.TextView && text.contentEquals(((android.widget.TextView) view).getText())
                && view.isClickable()) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), tag, text);
                if (found != null) return found;
            }
        }
        return null;
    }
    private static String hash(String text) throws Exception {
        StringBuilder out = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)))
            out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }
    private static final class Fixture implements AutoCloseable {
        final ServerSocket socket;
        final Thread thread;
        final Map<String,byte[]> assets = new HashMap<>();
        final AtomicInteger streams = new AtomicInteger(), expiredRequests = new AtomicInteger(), mediaRequests = new AtomicInteger();
        final boolean expire;
        Fixture(Context context, boolean expire) throws Exception {
            this.expire = expire;
            StringBuilder playlist = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:1\n#EXT-X-MAP:URI=\"init.mp4\"\n");
            assets.put("/init.mp4", asset(context, "video_init.mp4"));
            for (int i=1; i<=12; i++) {
                String name = "video_" + i + ".m4s";
                playlist.append(i%2==1 ? "#EXTINF:0.266666,\n" : "#EXTINF:0.233334,\n").append(name).append('\n');
                assets.put("/"+name, asset(context, name));
            }
            playlist.append("#EXT-X-ENDLIST\n");
            assets.put("/media.m3u8", playlist.toString().getBytes(StandardCharsets.UTF_8));
            socket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                while (!socket.isClosed()) {
                    try (Socket client = socket.accept()) { serve(client); }
                    catch (IOException e) { if (socket.isClosed()) return; }
                }
            });
            thread.setDaemon(true);
            thread.start();
        }
        String base() { return "http://127.0.0.1:" + socket.getLocalPort(); }
        void serve(Socket client) throws IOException {
            client.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
            String line = in.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            while ((line=in.readLine()) != null && !line.isEmpty()) { }
            String path = parts[1];
            String body = null;
            if (path.equals("/manifest.json")) body = "{\"id\":\"test.home.playback\",\"name\":\"Home playback fixture\",\"description\":\"Local test\",\"version\":\"1.0.0\",\"types\":[\"series\"],\"resources\":[\"meta\",\"stream\"],\"catalogs\":[]}";
            else if (path.startsWith("/meta/series/")) body = "{\"meta\":{\"id\":\"fixture-series\",\"type\":\"series\",\"name\":\"Home fixture series\",\"videos\":[{\"id\":\"fixture-episode\",\"title\":\"Episode 1\",\"season\":1,\"episode\":1}]}}";
            else if (path.startsWith("/stream/series/")) {
                int count = streams.incrementAndGet();
                body = "{\"streams\":[{\"name\":\"Fixture HLS\",\"url\":\"" + base()
                        + (expire && count == 1 ? "/expired.m3u8" : "/media.m3u8") + "\"}]}";
            } else if (path.equals("/expired.m3u8")) expiredRequests.incrementAndGet();
            else if (path.equals("/media.m3u8")) mediaRequests.incrementAndGet();
            byte[] bytes = body == null ? assets.get(path) : body.getBytes(StandardCharsets.UTF_8);
            boolean ok = bytes != null;
            if (!ok) bytes = new byte[0];
            OutputStream out = client.getOutputStream();
            out.write(("HTTP/1.1 " + (ok ? "200 OK" : "404 Not Found") + "\r\nContent-Length: "
                    + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(bytes);
            out.flush();
        }
        static byte[] asset(Context c, String name) throws IOException {
            try (InputStream in=c.getAssets().open("live-hls-cmaf/"+name); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] buffer=new byte[8192]; int n;
                while ((n=in.read(buffer)) != -1) out.write(buffer,0,n);
                return out.toByteArray();
            }
        }
        public void close() throws Exception { socket.close(); thread.join(6000); }
    }
}
