package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import androidx.media3.common.Player;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

/** Identical local fixture for matched .34/.35 native failover timing; no external content. */
@RunWith(AndroidJUnit4.class)
public final class MatchedFailoverInstrumentationTest {
    private static final String FAIL = "benchmark-failed";
    private static final String GOOD = "benchmark-healthy";

    @Test public void thirtyMatchedNativeFailovers() throws Exception {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Context target = inst.getTargetContext();
        assertEquals("disposable benchmark only", "com.auras.orbit.metabench", target.getPackageName());
        int version = (int) target.getPackageManager().getPackageInfo(target.getPackageName(),0).getLongVersionCode();
        assertTrue(version == 100000034 || version == 100000035);
        for (int i=0; i<=30; i++) {
            try (Fixture fixture = new Fixture(inst.getContext())) {
                measure(inst, target, fixture, version, i);
            }
        }
    }

    private void measure(Instrumentation inst, Context target, Fixture fixture, int version, int i) throws Exception {
        AtomicLong terminal = new AtomicLong(), firstFrame = new AtomicLong(), started = new AtomicLong();
        AtomicInteger starts = new AtomicInteger(), errors = new AtomicInteger();
        String key = OrbitPlayerActivity.registerPlaybackObserver(new OrbitPlayerActivity.PlaybackObserver() {
            public void onPlaybackReady(OrbitPlayerActivity.PlaybackSnapshot s) {}
            public void onPlaybackStarted(OrbitPlayerActivity.PlaybackSnapshot s) { starts.incrementAndGet(); started.compareAndSet(0,SystemClock.elapsedRealtimeNanos()); }
            public void onPlaybackProgress(OrbitPlayerActivity.PlaybackSnapshot s) {}
            public void onPlaybackError(OrbitPlayerActivity.PlaybackSnapshot s) {}
            public void onPlaybackStopped(OrbitPlayerActivity.PlaybackSnapshot s,OrbitPlayerActivity.StopReason reason) {}
        });
        PlaybackRequest.Source bad = new PlaybackRequest.Source(FAIL,"Failed fixture",fixture.url("/failed.m3u8"),"application/x-mpegurl",Collections.emptyMap(),Collections.emptyList());
        PlaybackRequest.Source good = new PlaybackRequest.Source(GOOD,"Healthy fixture",fixture.url("/healthy.m3u8"),"application/x-mpegurl",Collections.emptyMap(),Collections.emptyList());
        PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata("benchmark-item-"+i,"benchmark-fixture","Matched failover","MOVIE","","Test only","");
        PlaybackRequest request = new PlaybackRequest("benchmark-fixture-profile",key,media,new PlaybackRequest.EpisodeMetadata("","",-1,-1),Arrays.asList(bad,good),FAIL,Collections.emptyList(),Collections.emptyList(),0L);
        Instrumentation.ActivityMonitor monitor = inst.addMonitor(OrbitPlayerActivity.class.getName(),null,false);
        OrbitPlayerActivity activity = null;
        try {
            long launch = SystemClock.elapsedRealtimeNanos();
            target.startActivity(request.intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Activity opened=inst.waitForMonitorWithTimeout(monitor,15000);
            assertTrue(opened instanceof OrbitPlayerActivity);
            activity=(OrbitPlayerActivity)opened;
            final OrbitPlayerActivity active=activity;
            assertTrue("failed source requested",fixture.requested.await(10,TimeUnit.SECONDS));
            inst.runOnMainSync(()->{
                Player player=(Player)field(active,"player");
                assertNotNull(player);
                assertEquals(FAIL,source(active));
                player.addListener(new Player.Listener(){
                    @Override public void onPlayerError(androidx.media3.common.PlaybackException error) {
                        errors.incrementAndGet();
                        terminal.compareAndSet(0,SystemClock.elapsedRealtimeNanos());
                    }
                    @Override public void onRenderedFirstFrame() {
                        if(GOOD.equals(source(active))) firstFrame.compareAndSet(0,SystemClock.elapsedRealtimeNanos());
                    }
                });
            });
            fixture.release.countDown();
            long end=SystemClock.elapsedRealtime()+30000;
            while((firstFrame.get()==0 || starts.get()==0)&&SystemClock.elapsedRealtime()<end) SystemClock.sleep(10);
            assertTrue("native terminal error",terminal.get()>0);
            assertTrue("healthy decoded frame",firstFrame.get()>=terminal.get());
            assertTrue("logical playback start",started.get()>0);
            assertEquals(1,starts.get());
            assertTrue(errors.get()>=1);
            assertTrue(fixture.success.get()>0);
            inst.runOnMainSync(()->assertEquals(GOOD,source(active)));
            System.out.printf(Locale.ROOT,"MATCHED_FAILOVER version=%d sample=%d terminal_to_frame_ms=%.3f launch_to_frame_ms=%.3f failed_requests=%d%n",version,i,(firstFrame.get()-terminal.get())/1e6,(firstFrame.get()-launch)/1e6,fixture.failures.get());
        } finally {
            fixture.release.countDown();
            inst.removeMonitor(monitor);
            if(activity!=null){
                final OrbitPlayerActivity active=activity;
                inst.runOnMainSync(active::finish);
                long end=SystemClock.elapsedRealtime()+10000;
                while(!active.isDestroyed()&&SystemClock.elapsedRealtime()<end)SystemClock.sleep(10);
                assertTrue("player released",active.isDestroyed());
            }
            OrbitPlayerActivity.unregisterPlaybackObserver(key);
        }
    }
    private static Object field(Object obj,String name){
        try { java.lang.reflect.Field f=obj.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(obj); }
        catch(Exception e){throw new AssertionError(name,e);}
    }
    private static String source(OrbitPlayerActivity activity){Object s=field(activity,"currentSource");return s instanceof PlaybackRequest.Source?((PlaybackRequest.Source)s).id:"";}

    private static final class Fixture implements AutoCloseable {
        final ServerSocket server;
        final Thread accept;
        final ExecutorService workers=Executors.newFixedThreadPool(4);
        final CountDownLatch requested=new CountDownLatch(1),release=new CountDownLatch(1);
        final AtomicInteger failures=new AtomicInteger(),success=new AtomicInteger();
        final Map<String,byte[]> bodies=new HashMap<>();
        Fixture(Context test) throws IOException {
            StringBuilder playlist=new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-MAP:URI=\"init.mp4\"\n");
            bodies.put("/init.mp4",asset(test,"video_init.mp4"));
            for(int i=1;i<=12;i++){
                String segment="video_"+i+".m4s";
                playlist.append(i%2==1?"#EXTINF:0.266666,\n":"#EXTINF:0.233334,\n").append(segment).append('\n');
                bodies.put("/"+segment,asset(test,segment));
            }
            playlist.append("#EXT-X-ENDLIST\n");
            bodies.put("/healthy.m3u8",playlist.toString().getBytes(StandardCharsets.UTF_8));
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
