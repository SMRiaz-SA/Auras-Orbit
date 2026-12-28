package com.auras.orbit.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import com.auras.orbit.providers.ProviderLinkResult;
import com.auras.orbit.stremio.StremioAddonRegistry;
import com.auras.orbit.stremio.StremioAddonService;
import com.auras.orbit.stremio.StremioMediaProvider;
import com.auras.orbit.stremio.StremioModels;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.json.JSONArray;
import org.json.JSONObject;
import static org.junit.Assert.*;

/** Explicit disposable-lane fixture. Each phase may run in a new process. */
@RunWith(AndroidJUnit4.class)
public final class TvHomeStremioColdFixtureTest {
    private static final String URL="http://127.0.0.1:18765/manifest.json";
    private static final String MANIFEST="com.auras.orbit.fixture.tv.cold";
    private static final String JOURNAL="orbit_tv_stremio_cold_fixture_v1";
    private static final String TV_PREFS="orbit_tv_home_v1";
    private static final String[] GLOBAL_PREFS={"salt","published","requestedChannel","channelVerifyFailures","channelVerifyAfter"};
    private static final Uri[] ROWS={Uri.parse("content://android.media.tv/watch_next_program"),
            Uri.parse("content://android.media.tv/preview_program"),Uri.parse("content://android.media.tv/channel")};

    @Test public void phase() throws Exception {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String phase=InstrumentationRegistry.getArguments().getString("orbitTvStremioPhase");
        Assume.assumeTrue("explicit disposable lane required", "com.auras.orbit.queuerender".equals(c.getPackageName())
                && "true".equals(InstrumentationRegistry.getArguments().getString("orbitTvStremioFixture"))
                && phase!=null);
        assertTrue(TvHomeIntegration.supported(c));
        if("seed".equals(phase)) seed(c);
        else if("verify".equals(phase)) verify(c);
        else if("removeRows".equals(phase)) removeRows(c);
        else if("cleanup".equals(phase)) cleanup(c);
        else fail("Unknown phase");
    }

    private static SharedPreferences journal(Context c){return c.getSharedPreferences(JOURNAL,Context.MODE_PRIVATE);}
    private static OrbitApplication app(Context c){return (OrbitApplication)c.getApplicationContext();}
    private static String hash(String value) throws Exception {
        return hash(value.getBytes(StandardCharsets.UTF_8));
    }
    private static String hash(byte[] value) throws Exception {
        byte[] bytes=MessageDigest.getInstance("SHA-256").digest(value);
        StringBuilder out=new StringBuilder();
        for(byte b:bytes)out.append(String.format(Locale.ROOT,"%02x",b & 255));
        return out.toString();
    }
    private static SharedPreferences tvPrefs(Context c){return c.getSharedPreferences(TV_PREFS,Context.MODE_PRIVATE);}
    private static JSONObject globalSnapshot(Context c) throws Exception {
        JSONObject out=new JSONObject();
        for(String k:GLOBAL_PREFS)out.put(k,tvPrefs(c).contains(k)?tvPrefs(c).getAll().get(k):JSONObject.NULL);
        return out;
    }
    private static String watchKey(String salt,String profile,SavedTitle t) throws Exception {
        String episode=t.resumeEpisodeId;
        if((episode==null||episode.isEmpty()) && "SERIES".equalsIgnoreCase(t.mediaType))
            episode="season:"+t.resumeSeason+":episode:"+t.resumeEpisodeNumber;
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            for(String s:new String[]{salt,profile,"watch",t.sourceId,t.stableId,episode}){
                byte[] part=(s==null?"":s).getBytes(StandardCharsets.UTF_8);
                out.writeInt(part.length);out.write(part);
            }
        }
        return "orbit_tv_"+hash(bytes.toByteArray());
    }
    private static void rememberTvKeys(Context c,String p) throws Exception {
        Set<String> keys=new HashSet<>();
        JSONArray prior=new JSONArray(journal(c).getString("tvKeys","[]"));
        for(int i=0;i<prior.length();i++)keys.add(prior.getString(i));
        String salt=tvPrefs(c).getString("salt","");
        if(!salt.isEmpty())for(SavedTitle t:app(c).getLocalLibraryStore().getContinueWatching(p,40))
            keys.add(watchKey(salt,p,t));
        JSONArray items=new JSONArray(tvPrefs(c).getString("items:"+p,"[]"));
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item!=null)keys.add(item.optString("key"));
        }
        JSONArray saved=new JSONArray();
        for(String key:keys)if(key.matches("orbit_tv_[0-9a-f]{64}"))saved.put(key);
        assertTrue(journal(c).edit().putString("tvKeys",saved.toString()).commit());
    }
    private static void removeProfileLibrary(Context c,String p){
        SQLiteDatabase db=app(c).getLocalLibraryStore().getWritableDatabase();
        db.beginTransaction();
        try{
            // There is no public profile-wide delete for the independent episode table.
            for(String table:new String[]{"collection_memberships","collections","episode_watch_states",
                    "playback_progress","saved_titles","recent_searches"})
                db.delete(table,"profile_id=?",new String[]{p});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    private static void restoreTvPrefs(Context c,String p) throws Exception {
        SharedPreferences.Editor edit=tvPrefs(c).edit();
        for(String prefix:new String[]{"watch:","featured:","items:"})edit.remove(prefix+p);
        JSONArray keys=new JSONArray(journal(c).getString("tvKeys","[]"));
        for(int i=0;i<keys.length();i++){
            String key=keys.getString(i);
            if(!key.matches("orbit_tv_[0-9a-f]{64}"))continue;
            for(String prefix:new String[]{"art:","time:art:","dismiss:","time:dismiss:"})edit.remove(prefix+key);
        }
        JSONObject globals=new JSONObject(journal(c).getString("tvGlobals","{}"));
        for(String k:GLOBAL_PREFS){
            if(globals.isNull(k))edit.remove(k);
            else if("salt".equals(k))edit.putString(k,globals.getString(k));
            else if("published".equals(k))edit.putBoolean(k,globals.getBoolean(k));
            else if("channelVerifyFailures".equals(k))edit.putInt(k,globals.getInt(k));
            else edit.putLong(k,globals.getLong(k));
        }
        assertTrue("Could not restore TV preferences",edit.commit());
    }
    private static void drainTvWorker() throws Exception {
        // The production reconciler has a 500 ms debounce and uses one scheduled worker.
        // Queue a bounded barrier after its pending work before restoring the baseline.
        java.lang.reflect.Field field=TvHomeIntegration.class.getDeclaredField("WORKER");
        field.setAccessible(true);
        ScheduledExecutorService worker=(ScheduledExecutorService)field.get(null);
        worker.schedule(() -> {},750,TimeUnit.MILLISECONDS).get(30,TimeUnit.SECONDS);
    }
    private static String encoded(String value){return Base64.encodeToString(value.getBytes(StandardCharsets.UTF_8),
            Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);}
    private static String token(String installation,String type,String id){
        return "stremio1."+installation+".meta."+encoded(type)+"."+encoded(id);
    }
    private static List<String> rows(Context c,Uri uri){
        List<String> result=new ArrayList<>();
        try(Cursor r=c.getContentResolver().query(uri,new String[]{"internal_provider_id","package_name"},null,null,null)){
            assertNotNull(r);
            while(r.moveToNext())if(c.getPackageName().equals(r.getString(1)) && r.getString(0)!=null
                    && r.getString(0).startsWith("orbit_tv_"))result.add(r.getString(0));
        }
        return result;
    }
    private static void awaitRows(Context c,int watch,int preview,int channel){
        long end=SystemClock.elapsedRealtime()+30000;
        do {
            if(rows(c,ROWS[0]).size()==watch && rows(c,ROWS[1]).size()==preview
                    && rows(c,ROWS[2]).size()==channel)return;
            SystemClock.sleep(250);
        }while(SystemClock.elapsedRealtime()<end);
        fail("Timed out waiting for TV rows "+watch+"/"+preview+"/"+channel);
    }
    private static void seed(Context c) throws Exception {
        StremioAddonService service=new StremioAddonService(c);
        assertFalse("clean up prior fixture first",journal(c).contains("profile"));
        assertTrue("fixture requires an empty add-on registry",service.getInstalledAddons().isEmpty());
        for(Uri uri:ROWS)assertTrue("existing launcher rows must be preserved",rows(c,uri).isEmpty());
        LocalProfileStore profiles=app(c).getLocalProfileStore();
        String previous=profiles.getActiveProfileId();
        assertNotNull(previous);
        assertFalse(TvHomeIntegration.enabled(c,previous,false));
        assertFalse(TvHomeIntegration.enabled(c,previous,true));
        StremioAddonService.Preview preview=service.previewManifest(URL);
        assertEquals(MANIFEST,preview.manifest.id);
        String tvGlobals=globalSnapshot(c).toString();
        LocalProfileStore.Profile profile=profiles.createProfile("Disposable TV Stremio "+UUID.randomUUID());
        assertNotNull(profile);
        String installation=hash(URL);
        if(!journal(c).edit().putString("profile",profile.id).putString("previous",previous)
                .putString("installation",installation).putString("tvGlobals",tvGlobals).commit()){
            profiles.rollbackArchiveProfileMerge(Collections.singleton(profile.id),previous);
            fail("Could not persist fixture ownership");
        }
        try {
            StremioAddonRegistry.InstalledAddon addon=service.install(preview);
            assertEquals(installation,addon.installationId);
            StremioModels.Manifest manifest=service.refresh(addon);
            StremioMediaProvider provider=new StremioMediaProvider(service,addon,manifest);
            String scoped="stremio-"+hash(profile.id+"\n"+provider.descriptor().id).substring(0,32);
            MediaItem movie=provider.loadDetails(token(installation,"movie","orbit-cold-movie"));
            MediaItem series=provider.loadDetails(token(installation,"series","orbit-cold-series"));
            MediaItem featuredMovie=provider.loadDetails(token(installation,"movie","orbit-featured-movie"));
            MediaItem featuredSeries=provider.loadDetails(token(installation,"series","orbit-featured-series"));
            assertEquals(MediaKind.MOVIE,movie.kind); assertEquals(MediaKind.SERIES,series.kind);
            assertFalse(series.episodes.isEmpty());
            MediaItem.EpisodeItem episode=series.episodes.get(0);
            for(String data:new String[]{movie.providerData,episode.providerData}){
                ProviderLinkResult links=provider.resolveLinks(data,false);
                assertTrue(links.resolved && links.links.stream().anyMatch(l -> l.uri.equals("http://127.0.0.1:18765/fixture.mp4")));
            }
            profiles.selectProfile(profile.id);
            for(MediaItem item:new MediaItem[]{movie,series}){
                SavedTitle title=new SavedTitle(item.stableId,scoped,item.title,item.kind.name(),item.detailUrl,
                        item.posterUrl,item.year,item.overview);
                boolean isSeries=item.kind==MediaKind.SERIES;
                // Synthetic qualifying history; this fixture tests cold launcher routing,
                // not sustained playback duration of the short local video fixture.
                assertTrue(app(c).getLocalLibraryStore().recordPlaybackProgress(profile.id,title,180000,1800000,
                        isSeries?episode.stableId:"",isSeries?episode.title:"",isSeries?episode.season:-1,
                        isSeries?episode.number:-1,null));
            }
            TvHomeIntegration.setEnabled(c,profile.id,false,true);
            TvHomeIntegration.setEnabled(c,profile.id,true,true);
            // Publish a lightweight catalogue card. The launcher must obtain the
            // missing backdrop from the installed add-on without a hero UI request.
            MediaItem lightMovie=new MediaItem(featuredMovie.stableId,featuredMovie.title,
                    featuredMovie.kind,featuredMovie.detailUrl,"","","");
            TvHomeIntegration.captureFeatured(c,profile.id,Arrays.asList(
                    new TvHomeIntegration.Featured(scoped,lightMovie),new TvHomeIntegration.Featured(scoped,featuredSeries)));
            long artworkDeadline=SystemClock.elapsedRealtime()+45000;
            while(TvHomeIntegration.needsFeaturedEnrichment(c,profile.id,scoped,lightMovie)
                    &&SystemClock.elapsedRealtime()<artworkDeadline)SystemClock.sleep(250);
            org.json.JSONArray savedCards=new org.json.JSONArray(c.getSharedPreferences(
                    "orbit_tv_home_v1",Context.MODE_PRIVATE).getString("items:"+profile.id,"[]"));
            assertEquals(2,savedCards.length());
            assertEquals("https://image.tmdb.org/t/p/w1280/fixture.jpg",
                    savedCards.getJSONObject(0).getString("backdrop"));
            awaitRows(c,2,2,1);
            verify(c);
        } catch(Exception|AssertionError failure){
            try{cleanup(c);}catch(Exception|AssertionError cleanupFailure){failure.addSuppressed(cleanupFailure);}
            throw failure;
        }
    }
    private static void verify(Context c) throws Exception {
        String p=journal(c).getString("profile",null);
        assertNotNull("seed first",p);
        assertEquals(p,app(c).getLocalProfileStore().getActiveProfileId());
        assertTrue(TvHomeIntegration.enabled(c,p,false));assertTrue(TvHomeIntegration.enabled(c,p,true));
        awaitRows(c,2,2,1);
        for(String key:rows(c,ROWS[0])){
            SavedTitle title=TvHomeIntegration.resolveWatch(c,p,key);assertNotNull(title);
            Log.i("OrbitTvStremioCold","watch "+title.mediaType+" "+key);
        }
        for(String key:rows(c,ROWS[1])){
            TvHomeIntegration.Featured item=TvHomeIntegration.resolveFeatured(c,p,key);assertNotNull(item);
            Log.i("OrbitTvStremioCold","featured "+item.item.kind+" "+key);
        }
        StremioAddonRegistry.InstalledAddon addon=new StremioAddonRegistry(c).findInstalled(journal(c).getString("installation",null));
        assertNotNull(addon);assertEquals(MANIFEST,addon.manifestId);
    }

    /** Remove only this disposable fixture's published rows before a real boot or replacement. */
    private static void removeRows(Context c) throws Exception {
        String profile=journal(c).getString("profile",null);
        assertNotNull("seed first",profile);
        assertEquals(profile,app(c).getLocalProfileStore().getActiveProfileId());
        assertTrue(TvHomeIntegration.enabled(c,profile,false));
        assertTrue(TvHomeIntegration.enabled(c,profile,true));
        awaitRows(c,2,2,1);
        java.lang.reflect.Field pending=TvHomeIntegration.class.getDeclaredField("pending");
        pending.setAccessible(true);
        synchronized(TvHomeIntegration.class) {
            java.util.concurrent.ScheduledFuture<?> task=
                    (java.util.concurrent.ScheduledFuture<?>)pending.get(null);
            if(task!=null)task.cancel(false);
        }
        drainTvWorker();
        String installation=journal(c).getString("installation",null);
        assertEquals(hash(URL),installation);
        String source="stremio-"+hash(profile+"\n"+"stremio-"+installation).substring(0,32);
        JSONArray prior=new JSONArray();
        Map<Uri,List<Long>> owned=new LinkedHashMap<>();
        for(int index:new int[]{1,0,2}) {
            Uri uri=ROWS[index];
            List<String> keys=rows(c,uri);
            assertEquals(index==2?1:2,keys.size());
            List<Long> ids=new ArrayList<>();
            try(Cursor cursor=c.getContentResolver().query(uri,
                    new String[]{"_id","internal_provider_id","package_name"},null,null,null)) {
                assertNotNull(cursor);
                while(cursor.moveToNext()) {
                    String key=cursor.getString(1);
                    if(c.getPackageName().equals(cursor.getString(2)) && keys.contains(key)) {
                        if(index==0) {
                            SavedTitle title=TvHomeIntegration.resolveWatch(c,profile,key);
                            assertNotNull(title);
                            assertEquals(source,title.sourceId);
                            assertTrue("Cold fixture movie".equals(title.title)
                                    || "Cold fixture series".equals(title.title));
                        } else if(index==1) {
                            TvHomeIntegration.Featured item=TvHomeIntegration.resolveFeatured(c,profile,key);
                            assertNotNull(item);
                            assertEquals(source,item.provider);
                            assertTrue("Featured fixture movie".equals(item.item.title)
                                    || "Featured fixture series".equals(item.item.title));
                        } else assertEquals("orbit_tv_channel",key);
                        ids.add(cursor.getLong(0));
                        prior.put(key);
                    }
                }
            }
            assertEquals(keys.size(),ids.size());
            owned.put(uri,ids);
        }
        for(Map.Entry<Uri,List<Long>> entry:owned.entrySet()) {
            for(long id:entry.getValue()) {
                Uri uri=entry.getKey();
                Uri row=android.content.ContentUris.withAppendedId(uri,id);
                assertEquals("Only fixture rows may be removed",1,c.getContentResolver().delete(row,null,null));
            }
            assertTrue("Fixture rows still present",rows(c,entry.getKey()).isEmpty());
        }
        assertTrue(journal(c).edit().putString("removedKeys",prior.toString()).commit());
        Log.i("OrbitTvStremioCold","Removed fixture rows "+prior.length());
    }
    private static void cleanup(Context c) throws Exception {
        String p=journal(c).getString("profile",null), previous=journal(c).getString("previous",null);
        if(p==null || previous==null)return;
        String installation=journal(c).getString("installation",null);
        assertEquals(hash(URL),installation);
        assertNotEquals(p,previous);
        assertNotNull("Missing TV preference baseline",journal(c).getString("tvGlobals",null));
        LocalProfileStore profiles=app(c).getLocalProfileStore();
        String activeBeforeCleanup=profiles.getActiveProfileId();
        assertTrue("Refuse cleanup while another profile is active",p.equals(activeBeforeCleanup)
                || previous.equals(activeBeforeCleanup));
        assertFalse("Previous profile now has TV projection enabled",TvHomeIntegration.enabled(c,previous,false));
        assertFalse("Previous profile now has TV projection enabled",TvHomeIntegration.enabled(c,previous,true));
        rememberTvKeys(c,p);
        TvHomeIntegration.setEnabled(c,p,false,false);TvHomeIntegration.setEnabled(c,p,true,false);
        if(p.equals(profiles.getActiveProfileId()))awaitRows(c,0,0,0);
        removeProfileLibrary(c,p);
        String active=profiles.getActiveProfileId();
        assertTrue(profiles.rollbackArchiveProfileMerge(Collections.singleton(p),p.equals(active)?previous:active));
        StremioAddonRegistry registry=new StremioAddonRegistry(c);
        StremioAddonRegistry.InstalledAddon addon=registry.findInstalled(installation);
        if(addon!=null){assertEquals(MANIFEST,addon.manifestId);registry.remove(installation);}
        // Allow the scheduled reconciliation to drain before restoring its global preferences.
        TvHomeIntegration.schedule(c);
        drainTvWorker();
        // This disposable lane began with no launcher rows. Retire its catch-up
        // job before restoring the saved global preferences.
        c.getSystemService(android.app.job.JobScheduler.class).cancel(TvHomePublishJob.JOB_ID);
        for(Uri uri:ROWS)assertTrue("TV rows remain",rows(c,uri).isEmpty());
        restoreTvPrefs(c,p);
        assertTrue(journal(c).edit().clear().commit());
    }
}
