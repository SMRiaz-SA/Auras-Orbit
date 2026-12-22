package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.StuckPlayerException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.StandaloneMediaClock;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class ReadyNoProgressQualificationTest {
    @Test public void frozenReadyRecoversToAlternate() throws Exception { exercise(false); }
    @Test public void finishingFrozenReadyCancelsRecovery() throws Exception { exercise(true); }
    @Test public void switchingFrozenReadyCancelsOldRecovery() throws Exception { exercise(false, true); }

    private void exercise(boolean finishEarly) throws Exception {
        exercise(finishEarly, false);
    }

    private void exercise(boolean finishEarly, boolean switchEarly) throws Exception {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Context target = inst.getTargetContext();
        AtomicReference<StuckPlayerException> stuck = new AtomicReference<>();
        AtomicBoolean alternateFrame = new AtomicBoolean();
        AtomicInteger errors = new AtomicInteger();
        AtomicReference<ClockFreeze> freeze = new AtomicReference<>();
        OrbitPlayerActivity activity = null;
        try (Fixture fixture = new Fixture(inst.getContext())) {
            PlaybackRequest.Source first = new PlaybackRequest.Source("frozen", "Frozen",
                    fixture.url("/healthy.m3u8"), "application/x-mpegurl",
                    Collections.emptyMap(), Collections.emptyList());
            PlaybackRequest.Source second = new PlaybackRequest.Source("alternate", "Alternate",
                    fixture.url("/alternate.m3u8"), "application/x-mpegurl",
                    Collections.emptyMap(), Collections.emptyList());
            PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(
                    "ready-freeze", "fixture", "Ready freeze", "MOVIE", "", "", "");
            PlaybackRequest request = new PlaybackRequest("fixture", "", media,
                    new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                    Arrays.asList(first, second), first.id, Collections.emptyList(),
                    Collections.emptyList(), 0L);
            Instrumentation.ActivityMonitor monitor = inst.addMonitor(OrbitPlayerActivity.class.getName(), null, false);
            try {
                target.startActivity(request.intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                Activity opened = inst.waitForMonitorWithTimeout(monitor, 30_000L);
                assertTrue(opened instanceof OrbitPlayerActivity);
                activity = (OrbitPlayerActivity) opened;
            } finally { inst.removeMonitor(monitor); }
            OrbitPlayerActivity active = activity;
            AtomicBoolean ready = new AtomicBoolean();
            long deadline = SystemClock.elapsedRealtime() + 20_000;
            while (!ready.get() && SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync(() -> {
                    Player player = (Player) field(active, "player");
                    if (player != null && player.getPlaybackState() == Player.STATE_READY && player.isPlaying()) {
                        player.addListener(new Player.Listener() {
                            @Override public void onPlayerError(androidx.media3.common.PlaybackException error) {
                                errors.incrementAndGet();
                                for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                                    if (cause instanceof StuckPlayerException) stuck.set((StuckPlayerException) cause);
                                }
                                ClockFreeze current = freeze.get();
                                if (current != null) current.restoreAsync();
                            }
                        });
                        ((ExoPlayer) player).addAnalyticsListener(new AnalyticsListener() {
                            @Override public void onRenderedFirstFrame(EventTime time, Object output, long renderTimeMs) {
                                if (time.windowIndex < 0 || time.windowIndex >= time.timeline.getWindowCount()) return;
                                androidx.media3.common.MediaItem item =
                                        time.timeline.getWindow(time.windowIndex, new Timeline.Window()).mediaItem;
                                if ("alternate".equals(item.mediaId) && item.localConfiguration != null
                                        && fixture.url("/alternate.m3u8").equals(item.localConfiguration.uri.toString())) {
                                    alternateFrame.set(true);
                                }
                            }
                        });
                        ready.set(true);
                    }
                });
                SystemClock.sleep(20);
            }
            assertTrue("native player started", ready.get());
            AtomicReference<ExoPlayer> exo = new AtomicReference<>();
            inst.runOnMainSync(() -> {
                ExoPlayer player = (ExoPlayer) field(active, "player");
                assertNotNull("player before freeze", player);
                assertTrue("fixture duration must exceed detector budget", player.getDuration() >= 300_000L);
                exo.set(player);
            });
            ClockFreeze clockFreeze = new ClockFreeze(exo.get());
            freeze.set(clockFreeze);
            clockFreeze.freeze();
            long freezeStarted = SystemClock.elapsedRealtime();
            AtomicLong position = new AtomicLong();
            // The application looper may still hold a position extrapolated before the
            // playback clock stopped. Wait for that position to converge before measuring.
            long settleDeadline = SystemClock.elapsedRealtime() + 4_000L;
            int stableSamples = 0;
            while (stableSamples < 3 && SystemClock.elapsedRealtime() < settleDeadline) {
                AtomicLong sample = new AtomicLong();
                inst.runOnMainSync(() -> {
                    Player player = (Player) field(active, "player");
                    assertNotNull("player during clock settling", player);
                    assertEquals(Player.STATE_READY, player.getPlaybackState());
                    assertTrue(player.getPlayWhenReady());
                    assertTrue(player.isPlaying());
                    sample.set(player.getCurrentPosition());
                });
                if (Math.abs(sample.get() - position.get()) <= 1) stableSamples++;
                else stableSamples = 0;
                position.set(sample.get());
                if (stableSamples < 3) SystemClock.sleep(100);
            }
            assertTrue("frozen position must converge", stableSamples >= 3);
            SystemClock.sleep(2_000);
            inst.runOnMainSync(() -> {
                Player player = (Player) field(active, "player");
                assertNotNull("activity must remain alive during freeze", player);
                assertEquals(Player.STATE_READY, player.getPlaybackState());
                assertTrue(player.getPlayWhenReady());
                assertTrue("player must remain actively playing", player.isPlaying());
                assertTrue("position must remain frozen", Math.abs(player.getCurrentPosition() - position.get()) <= 1);
                System.out.println("READY_CLOCK_FREEZE positionMs=" + player.getCurrentPosition()
                        + " durationMs=" + player.getDuration() + " playing=" + player.isPlaying());
            });
            if (switchEarly) {
                // Switch shortly before the native no-progress deadline.
                SystemClock.sleep(Math.max(0L, freezeStarted
                        + PlaybackRecoveryPolicy.NATIVE_PLAYING_LIMIT_MS - 7_000L
                        - SystemClock.elapsedRealtime()));
                assertNull("old source still pending", stuck.get());
                inst.runOnMainSync(() -> {
                    Player player = (Player) field(active, "player");
                    assertNotNull(player);
                    assertEquals(Player.STATE_READY, player.getPlaybackState());
                    assertTrue(player.isPlaying());
                    assertTrue(Math.abs(player.getCurrentPosition() - position.get()) <= 1);
                });
                clockFreeze.restoreAsync();
                clockFreeze.awaitPlaybackThread();
                inst.runOnMainSync(() -> {
                    try {
                        java.lang.reflect.Method load = OrbitPlayerActivity.class.getDeclaredMethod(
                                "loadSource", PlaybackRequest.Source.class, long.class, boolean.class);
                        load.setAccessible(true);
                        load.invoke(active, second, 0L, true);
                    } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
                });
                long end = SystemClock.elapsedRealtime() + 20_000L;
                while (!alternateFrame.get() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(20);
                assertTrue("switched source rendered", alternateFrame.get());
                assertTrue("alternate playlist requested", fixture.alternateRequests.get() > 0);
                AtomicLong switchedPosition = new AtomicLong();
                inst.runOnMainSync(() -> {
                    Player player = (Player) field(active, "player");
                    assertNotNull(player.getCurrentMediaItem());
                    assertNotNull(player.getCurrentMediaItem().localConfiguration);
                    assertEquals(fixture.url("/alternate.m3u8"),
                            player.getCurrentMediaItem().localConfiguration.uri.toString());
                    switchedPosition.set(player.getCurrentPosition());
                });
                int requestsAfterSwitch = fixture.alternateRequests.get();
                SystemClock.sleep(PlaybackRecoveryPolicy.NATIVE_PLAYING_LIMIT_MS + 1_000L);
                assertNull("old frozen source must not trigger recovery after switch", stuck.get());
                assertEquals("no duplicate alternate requests", requestsAfterSwitch, fixture.alternateRequests.get());
                inst.runOnMainSync(() -> {
                    assertEquals("alternate", ((PlaybackRequest.Source) field(active, "currentSource")).id);
                    Player player = (Player) field(active, "player");
                    assertNotNull(player);
                    assertTrue("replacement is playing", player.isPlaying());
                    assertTrue("replacement advances", player.getCurrentPosition() > switchedPosition.get() + 1_000L);
                });
            } else if (finishEarly) {
                clockFreeze.restoreAsync();
                inst.runOnMainSync(active::finish);
                long end = SystemClock.elapsedRealtime() + 10_000;
                while (!active.isDestroyed() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(20);
                assertTrue(active.isDestroyed());
                int alternateRequestsAtFinish = fixture.alternateRequests.get();
                SystemClock.sleep(PlaybackRecoveryPolicy.NATIVE_PLAYING_LIMIT_MS + 1_000L);
                assertNull("no stuck-player recovery after finish", stuck.get());
                assertEquals("no alternate requests", 0, alternateRequestsAtFinish);
                assertEquals("no late alternate requests", alternateRequestsAtFinish, fixture.alternateRequests.get());
                System.out.println("READY_FINISH_DIAGNOSTIC otherPlayerErrors=" + errors.get());
            } else {
                long end = SystemClock.elapsedRealtime() + PlaybackRecoveryPolicy.NATIVE_PLAYING_LIMIT_MS + 20_000L;
                long frozenPosition = position.get();
                while (!alternateFrame.get() && SystemClock.elapsedRealtime() < end) {
                    if (stuck.get() == null) {
                        inst.runOnMainSync(() -> {
                            Player player = (Player) field(active, "player");
                            if (stuck.get() != null) return;
                            assertNotNull("player retained until native error", player);
                            assertEquals(Player.STATE_READY, player.getPlaybackState());
                            assertTrue(player.isPlaying());
                            assertTrue("position advanced during freeze: " + player.getCurrentPosition(),
                                    Math.abs(player.getCurrentPosition() - frozenPosition) <= 1);
                        });
                    }
                    SystemClock.sleep(250);
                }
                assertNotNull("native stuck-playing error", stuck.get());
                assertEquals(StuckPlayerException.STUCK_PLAYING_NO_PROGRESS, stuck.get().stuckType);
                assertTrue("alternate rendered", alternateFrame.get());
            }
        } finally {
            if (freeze.get() != null) freeze.get().restoreAsync();
            if (activity != null && !activity.isFinishing()) {
                OrbitPlayerActivity active = activity;
                inst.runOnMainSync(active::finish);
            }
        }
    }

    /** Only the video-only standalone media clock is frozen. Detector scheduling stays real. */
    private static final class ClockFreeze {
        private final ExoPlayer player;
        private final android.os.Handler handler;
        private StandaloneMediaClock standalone;
        private java.lang.reflect.Field startedField;
        private Object mediaClock;
        private boolean wasStarted;

        ClockFreeze(ExoPlayer player) {
            this.player = player;
            handler = new android.os.Handler(player.getPlaybackLooper());
        }

        void freeze() throws Exception {
            FutureTask<Void> task = new FutureTask<>(() -> {
                Object internal = field(player, "internalPlayer");
                mediaClock = field(internal, "mediaClock");
                standalone = (StandaloneMediaClock) field(mediaClock, "standaloneClock");
                // A reflective replacement of the final Clock field can be ignored by ART.
                // Stop the standalone clock and prevent syncClocks from restarting it.
                startedField = mediaClock.getClass().getDeclaredField("standaloneClockIsStarted");
                startedField.setAccessible(true);
                wasStarted = startedField.getBoolean(mediaClock);
                assertTrue("standalone clock was running", wasStarted);
                startedField.setBoolean(mediaClock, false);
                standalone.stop();
                return null;
            });
            handler.post(task);
            task.get(5, TimeUnit.SECONDS);
        }

        void restoreAsync() {
            handler.post(() -> {
                if (startedField == null || mediaClock == null || standalone == null) return;
                try {
                    startedField.setBoolean(mediaClock, wasStarted);
                    if (wasStarted) standalone.start();
                    startedField = null;
                } catch (IllegalAccessException error) { throw new AssertionError(error); }
            });
        }

        void awaitPlaybackThread() throws Exception {
            FutureTask<Void> barrier = new FutureTask<>(() -> null);
            handler.post(barrier);
            barrier.get(5, TimeUnit.SECONDS);
        }
    }

    private static Object field(Object obj, String name) {
        try {
            java.lang.reflect.Field field = obj.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(obj);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    private static final class Fixture implements AutoCloseable {
        final ServerSocket server;
        final Thread accept;
        final ExecutorService workers=Executors.newFixedThreadPool(4);
        final CountDownLatch requested=new CountDownLatch(1),release=new CountDownLatch(1);
        final AtomicInteger failures=new AtomicInteger(),success=new AtomicInteger();
        final AtomicInteger alternateRequests=new AtomicInteger();
        final Map<String,byte[]> bodies=new HashMap<>();
        Fixture(Context test) throws IOException {
            StringBuilder playlist=new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-MAP:URI=\"init.mp4\"\n");
            bodies.put("/init.mp4",asset(test,"video_init.mp4"));
            // Each group contains three seconds of CMAF media. Discontinuities
            // allow the timestamps in the same fixture assets to restart.
            for(int i=1;i<=12;i++){
                String segment="video_"+i+".m4s";
                bodies.put("/"+segment,asset(test,segment));
            }
            for(int group=0;group<120;group++){
                if(group>0) playlist.append("#EXT-X-DISCONTINUITY\n");
                for(int i=1;i<=12;i++){
                    String segment="video_"+i+".m4s";
                    playlist.append(i%2==1?"#EXTINF:0.266666,\n":"#EXTINF:0.233334,\n")
                            .append(segment).append('\n');
                }
            }
            playlist.append("#EXT-X-ENDLIST\n");
            bodies.put("/healthy.m3u8",playlist.toString().getBytes(StandardCharsets.UTF_8));
            bodies.put("/alternate.m3u8",bodies.get("/healthy.m3u8"));
            server=new ServerSocket(0,16,InetAddress.getByName("127.0.0.1"));
            accept=new Thread(()->{
                while(!server.isClosed()){
                    try{Socket s=server.accept();workers.execute(()->serve(s));}
                    catch(IOException closed){if(!server.isClosed())throw new RuntimeException(closed);}
                }
            },"matched-failover-accept");accept.setDaemon(true);accept.start();
        }
        String url(String path){return "http://127.0.0.1:"+server.getLocalPort()+path;}
        void serve(Socket socket){
            try(Socket s=socket){
                s.setSoTimeout(8000);
                BufferedReader r=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.US_ASCII));
                String request=r.readLine();if(request==null)return;
                String path=request.split(" ")[1];String header;while((header=r.readLine())!=null&&!header.isEmpty()){}
                if(path.equals("/alternate.m3u8")) alternateRequests.incrementAndGet();
                boolean fail=path.equals("/failed.m3u8");
                if(fail){failures.incrementAndGet();requested.countDown();if(!release.await(15,TimeUnit.SECONDS))return;}
                byte[] bytes=bodies.get(path);int code=fail?403:bytes==null?404:200;
                if(bytes==null)bytes=new byte[0];
                String type=path.endsWith(".m3u8")?"application/vnd.apple.mpegurl":"video/mp4";
                OutputStream out=s.getOutputStream();
                out.write(("HTTP/1.1 "+code+(code==200?" OK":" Error")+"\r\nContent-Type: "+type+"\r\nContent-Length: "+bytes.length+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(bytes);out.flush();
                if(code==200 && path.endsWith(".m4s"))success.incrementAndGet();
            }catch(IOException ignored){}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        }
        static byte[] asset(Context c,String n)throws IOException{
            try(InputStream in=c.getAssets().open("live-hls-cmaf/"+n);ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] b=new byte[8192];int k;while((k=in.read(b))!=-1)out.write(b,0,k);return out.toByteArray();
            }
        }
        public void close()throws Exception{release.countDown();server.close();accept.join(3000);workers.shutdownNow();assertTrue(workers.awaitTermination(10,TimeUnit.SECONDS));}
    }
}
