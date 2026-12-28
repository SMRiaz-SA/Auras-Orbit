package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import com.auras.orbit.performance.OrbitStartupDiagnostics;
import com.auras.orbit.providers.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Exercises the player resume handoff with a scoped provider and loopback media.
 * The selection marker represents the test handoff, not a Home UI click.
 */
@RunWith(AndroidJUnit4.class)
public final class MatchedContinueInstrumentationTest {
    @Test public void matchedResume() throws Exception {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Context target = inst.getTargetContext();
        assertEquals("com.auras.orbit.metabench", target.getPackageName());
        OrbitApplication app = (OrbitApplication) target.getApplicationContext();
        String profile = app.getActiveProfileId();
        if (profile == null || profile.isEmpty()) {
            com.auras.orbit.profile.LocalProfileStore.Profile created =
                    app.getLocalProfileStore().createProfile("B03 disposable benchmark");
            assertNotNull(created);
            assertTrue(app.getLocalProfileStore().mergeArchiveProfiles(
                    new org.json.JSONArray(), created.id));
            profile = app.getActiveProfileId();
        }
        assertFalse(profile.isEmpty());
        final String activeProfile = profile;
        try (MediaFixture media = new MediaFixture(inst.getContext())) {
            for (boolean series : new boolean[]{false,true}) {
                for (boolean warm : new boolean[]{false,true}) {
                    for (int sample=0;sample<=30;sample++) {
                        measure(inst,target,app,activeProfile,media,series,warm,sample);
                    }
                }
            }
        }
    }

    private void measure(Instrumentation inst, Context target, OrbitApplication app,
            String profile, MediaFixture media, boolean series, boolean warm, int sample) throws Exception {
        // Each handoff has its own saved identity so a previous player's asynchronous
        // progress write cannot invalidate the next sample's snapshot.
        String id = (series ? "b03-series" : "b03-movie") + "-" + warm + "-" + sample;
        MediaKind kind = series ? MediaKind.SERIES : MediaKind.MOVIE;
        String locator = "fixture:" + id;
        MediaItem.EpisodeItem ep = new MediaItem.EpisodeItem("e03","Episode 3",1,3,
                "","",0,"",0L,"","payload-e03");
        MediaItem details = new MediaItem(id,id,kind,locator,"","2025","",
                "payload-movie",Collections.emptyList(),0,"","","",Collections.emptyMap(),
                "",Collections.emptyList(),Collections.emptyList(),
                series ? Collections.singletonList(ep) : Collections.emptyList());
        ProviderLinkCandidate fixtureLink = new ProviderLinkCandidate("fixture","Fixture","Fixture",
                media.url(),"",0,"hls","",Collections.emptyMap(),Collections.emptyList(),
                null,"application/x-mpegurl");
        MediaProvider provider = new MediaProvider() {
            public ProviderDescriptor descriptor() {
                return new ProviderDescriptor("b03-fixture","B03 fixture",false,true,true,true,true,true,false);
            }
            public String profileScopeId() { return profile; }
            public boolean isRegistrationCurrent() { return true; }
            public boolean isLoadedDetailsContextCurrent(MediaItem item) { return item == details; }
            public MediaItem loadDetails(String locator) { return details; }
            public ProviderLinkResult resolveLinks(String payload, boolean casting) {
                if (!payload.equals(series ? "payload-e03" : "payload-movie"))
                    throw new IllegalArgumentException("Incorrect resume payload");
                return new ProviderLinkResult(true,Collections.singletonList(fixtureLink),Collections.emptyList(),"");
            }
        };
        PlaybackRequest.Source expectedSource = new PlaybackRequest.Source("resume-source-fixture",
                "Fixture", fixtureLink.uri, "application/x-mpegurl", Collections.emptyMap(),
                Collections.emptyList());
        expectedSource.setProviderLinkMetadata(fixtureLink.name, fixtureLink.source,
                fixtureLink.quality, ProviderLinkLabelFormatter.displayFormat(fixtureLink),
                provider.descriptor().name);
        SavedTitle seed = new SavedTitle(id,"b03-fixture",id,series?"SERIES":"MOVIE",
                locator,"","2025","");
        assertTrue(app.getLocalLibraryStore().recordPlaybackProgress(profile,seed,1000L,60000L,
                series?"e03":"",series?"Episode 3":"",series?1:-1,series?3:-1,
                null,expectedSource.stableProviderLinkFingerprint()));
        SavedTitle saved = app.getLocalLibraryStore().getContinueWatchingTitle(profile,id);
        assertNotNull(saved);
        ProviderDetailsMemoryCache cache = new ProviderDetailsMemoryCache();
        MediaItem key = new MediaItem(id,id,kind,locator,"","2025","");
        if (warm) assertTrue(cache.put(provider,profile,key,details,SystemClock.elapsedRealtime()));
        Instrumentation.ActivityMonitor monitor = inst.addMonitor(OrbitPlayerActivity.class.getName(),null,false);
        Activity activity = null;
        try {
            System.out.printf(Locale.ROOT,"B03_BEGIN kind=%s cache=%s sample=%d%n",
                    series?"series":"movie",warm?"warm":"cold",sample);
            OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.CONTINUE_RESUME_SELECTED);
            Intent intent = OrbitPlayerActivity.createContinueResumeIntent(target,profile,provider,
                    Collections.singletonList(provider),saved,cache).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage.CONTINUE_RESUME_INTENT);
            target.startActivity(intent);
            activity = inst.waitForMonitorWithTimeout(monitor,15000);
            assertTrue(activity instanceof OrbitPlayerActivity);
            long deadline = SystemClock.elapsedRealtime()+30000;
            final Activity active = activity;
            AtomicBoolean playing = new AtomicBoolean();
            inst.runOnMainSync(()->{});
            while (!playing.get() && SystemClock.elapsedRealtime()<deadline) {
                inst.runOnMainSync(()->{
                    androidx.media3.common.Player player = (androidx.media3.common.Player) field(active,"player");
                    if (player != null && player.isPlaying()) playing.set(true);
                });
                // Avoid starving view traversal with synchronous main-thread polls.
                if (!playing.get()) SystemClock.sleep(250);
            }
            if (!playing.get()) {
                SavedTitle latest = app.getLocalLibraryStore().getContinueWatchingTitle(profile,id);
                System.out.printf(Locale.ROOT,"B03_FAILURE kind=%s warm=%s sample=%d savedPresent=%s%n",
                        kind, warm, sample, latest != null);
                inst.runOnMainSync(() -> {
                    androidx.media3.common.Player player = (androidx.media3.common.Player) field(active,"player");
                    System.out.printf(Locale.ROOT,"B03_STATE finishing=%s destroyed=%s requestPresent=%s playerPresent=%s state=%d error=%s%n",
                            active.isFinishing(), active.isDestroyed(), field(active,"request") != null,
                            player != null, player == null ? -1 : player.getPlaybackState(),
                            player == null || player.getPlayerError() == null ? "none" : player.getPlayerError().getErrorCodeName());
                });
            }
            assertTrue("native playback started",playing.get());
            inst.runOnMainSync(()->{
                PlaybackRequest request = (PlaybackRequest) field(active,"request");
                assertNotNull(request);
                assertEquals(id,request.media.stableId);
                assertEquals(series?"e03":"",request.episode.id);
                assertEquals(1000L,request.initialPositionMs);
            });        } finally {
            inst.removeMonitor(monitor);
            if (activity != null) {
                final Activity active = activity;
                inst.runOnMainSync(active::finish);
                long deadline = SystemClock.elapsedRealtime()+10000;
                while (!active.isDestroyed() && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(20);
            }

        }
    }

    private static Object field(Object obj, String name) {
        try {
            java.lang.reflect.Field f=OrbitPlayerActivity.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(obj);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private static final class MediaFixture implements AutoCloseable {
        final ServerSocket server;
        final Thread thread;
        final Map<String,byte[]> bodies = new HashMap<>();
        MediaFixture(Context context) throws Exception {
            StringBuilder playlist = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:1\n#EXT-X-MAP:URI=\"init.mp4\"\n");
            bodies.put("/init.mp4",asset(context,"video_init.mp4"));
            for(int i=1;i<=12;i++) {
                String name="video_"+i+".m4s";
                playlist.append(i%2==1?"#EXTINF:0.266666,\n":"#EXTINF:0.233334,\n").append(name).append('\n');
                bodies.put("/"+name,asset(context,name));
            }
            playlist.append("#EXT-X-ENDLIST\n");
            bodies.put("/media.m3u8",playlist.toString().getBytes("UTF-8"));
            server = new ServerSocket(0,16,InetAddress.getByName("127.0.0.1"));
            thread = new Thread(()->{
                while(!server.isClosed()) {
                    try(Socket socket=server.accept()) { serve(socket); }
                    catch(IOException e) { if(server.isClosed()) return; }
                }
            });
            thread.setDaemon(true); thread.start();
        }
        String url() { return "http://127.0.0.1:"+server.getLocalPort()+"/media.m3u8"; }
        void serve(Socket socket) throws IOException {
            socket.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(),"US-ASCII"));
            String request=in.readLine();
            if(request==null) return;
            String[] parts=request.split(" ");
            if(parts.length<2) return;
            String line;
            while((line=in.readLine())!=null && !line.isEmpty()) {}
            byte[] body=bodies.get(parts[1]);
            boolean found=body!=null;
            if(!found) body=new byte[0];
            OutputStream out=socket.getOutputStream();
            out.write(("HTTP/1.1 "+(found?"200 OK":"404 Not Found")+"\r\nContent-Length: "+body.length+
                    "\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
            out.write(body); out.flush();
        }
        static byte[] asset(Context c,String name) throws IOException {
            try(InputStream in=c.getAssets().open("live-hls-cmaf/"+name);
                    ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] buffer=new byte[8192]; int n;
                while((n=in.read(buffer))!=-1) out.write(buffer,0,n);
                return out.toByteArray();
            }
        }
        public void close() throws Exception { server.close(); thread.join(6000); }
    }
}



