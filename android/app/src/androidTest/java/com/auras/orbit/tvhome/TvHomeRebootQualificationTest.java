package com.auras.orbit.tvhome;

import static org.junit.Assert.*;

import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;
import android.provider.Settings;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Run each phase separately with an actual host reboot between seed and verify. */
@RunWith(AndroidJUnit4.class)
public final class TvHomeRebootQualificationTest {
    private static final Uri WATCH=Uri.parse("content://android.media.tv/watch_next_program");
    private static final Uri PREVIEW=Uri.parse("content://android.media.tv/preview_program");
    private static final Uri CHANNEL=Uri.parse("content://android.media.tv/channel");
    private static final String JOURNAL="orbit_tv_reboot_fixture_v1";

    @Test public void phase() throws Exception {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String phase=InstrumentationRegistry.getArguments().getString("orbitTvRebootPhase");
        Assume.assumeTrue("explicit disposable lane opt-in required",
                "com.auras.orbit.queuerender".equals(c.getPackageName())
                && "true".equals(InstrumentationRegistry.getArguments().getString("orbitTvRebootFixture"))
                && phase!=null);
        assertTrue(TvHomeIntegration.supported(c));
        switch(phase) {
            case "seed": seed(c); break;
            case "verify": verify(c,false); break;
            case "verifyReplacement": verify(c,true); break;
            case "cleanup": cleanup(c); break;
            default: fail("Unknown fixture phase");
        }
    }

    private static OrbitApplication app(Context c){return (OrbitApplication)c.getApplicationContext();}
    private static android.content.SharedPreferences journal(Context c){
        return c.getSharedPreferences(JOURNAL,Context.MODE_PRIVATE);
    }
    private static long packageUpdate(Context c) throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getPackageInfo(c.getPackageName(),0).lastUpdateTime;
    }
    private static int bootCount(Context c){
        int count=Settings.Global.getInt(c.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
        assertTrue("boot count unavailable",count>=0); return count;
    }
    private static Map<String,Long> rows(Context c,Uri uri){
        Map<String,Long> out=new LinkedHashMap<>();
        try(Cursor r=c.getContentResolver().query(uri,new String[]{"_id","internal_provider_id","package_name"},null,null,null)){
            assertNotNull(r);
            while(r.moveToNext()){
                String key=r.getString(1);
                if(c.getPackageName().equals(r.getString(2))&&key!=null&&key.startsWith("orbit_tv_")){
                    assertNull("duplicate key",out.put(key,r.getLong(0)));
                }
            }
        }
        return out;
    }
    private static void awaitCounts(Context c,int w,int p,int ch){
        long end=SystemClock.elapsedRealtime()+30000;
        do {
            if(rows(c,WATCH).size()==w && rows(c,PREVIEW).size()==p && rows(c,CHANNEL).size()==ch)return;
            SystemClock.sleep(250);
        } while(SystemClock.elapsedRealtime()<end);
        fail("Timed out waiting for TV Home rows "+w+"/"+p+"/"+ch);
    }
    private static JSONArray keys(Map<String,Long> rows){return new JSONArray(rows.keySet());}
    private static JSONObject ids(Map<String,Long> rows) throws Exception {
        JSONObject result=new JSONObject();
        for(Map.Entry<String,Long> row:rows.entrySet())result.put(row.getKey(),row.getValue());
        return result;
    }
    private static void assertKeys(Map<String,Long> rows,JSONArray expected) throws Exception {
        Set<String> keys=new HashSet<>();
        for(int i=0;i<expected.length();i++)keys.add(expected.getString(i));
        assertEquals(keys,rows.keySet());
    }
    private static void removeRows(Context c,Uri uri){
        for(long id:rows(c,uri).values())
            assertEquals(1,c.getContentResolver().delete(ContentUris.withAppendedId(uri,id),null,null));
    }
    private static void seed(Context c) throws Exception {
        assertFalse("Existing fixture requires cleanup",journal(c).contains("profile"));
        assertTrue("Refuse to touch existing launcher rows",rows(c,WATCH).isEmpty()
                &&rows(c,PREVIEW).isEmpty()&&rows(c,CHANNEL).isEmpty());
        LocalProfileStore profiles=app(c).getLocalProfileStore();
        String previous=profiles.getActiveProfileId();
        assertNotNull(previous);
        assertFalse(TvHomeIntegration.enabled(c,previous,false));
        assertFalse(TvHomeIntegration.enabled(c,previous,true));
        int boot=bootCount(c);
        long update=packageUpdate(c);
        LocalProfileStore.Profile p=profiles.createProfile("Disposable TV reboot "+UUID.randomUUID());
        assertNotNull(p);
        try{
            assertTrue(journal(c).edit().putString("profile",p.id).putString("previous",previous)
                    .putInt("boot",boot).putLong("packageUpdate",update).commit());
        }catch(Exception|AssertionError failure){
            // The journal may have failed to commit, so roll back using the known new ID.
            try{
                assertTrue("Could not remove the new fixture profile",
                        profiles.rollbackArchiveProfileMerge(Collections.singleton(p.id),previous));
                assertTrue("Could not clear the failed fixture journal",journal(c).edit().clear().commit());
            }catch(Exception|AssertionError cleanupFailure){failure.addSuppressed(cleanupFailure);}
            throw failure;
        }
        try{
            profiles.selectProfile(p.id);
            SavedTitle title=new SavedTitle("reboot-watch","fixture-provider","Reboot watch fixture","MOVIE",
                    "https://example.invalid/reboot-watch","","2026","");
            assertTrue(app(c).getLocalLibraryStore().recordPlaybackProgress(p.id,title,900000,3600000,"","",-1,-1,null));
            TvHomeIntegration.setEnabled(c,p.id,false,true);
            TvHomeIntegration.setEnabled(c,p.id,true,true);
            TvHomeIntegration.captureFeatured(c,p.id,Collections.singletonList(new TvHomeIntegration.Featured(
                    "fixture-provider",new MediaItem("reboot-featured","Reboot featured fixture",MediaKind.MOVIE,
                    "https://example.invalid/reboot-featured","","2026",""))));
            awaitCounts(c,1,1,1);
            Map<String,Long> watch=rows(c,WATCH),preview=rows(c,PREVIEW),channel=rows(c,CHANNEL);
            assertEquals(1,watch.size());assertEquals(1,preview.size());assertEquals(1,channel.size());
            assertTrue(journal(c).edit().putString("watch",keys(watch).toString())
                    .putString("preview",keys(preview).toString())
                    .putString("channel",keys(channel).toString())
                    .putString("watchIds",ids(watch).toString())
                    .putString("previewIds",ids(preview).toString())
                    .putString("channelIds",ids(channel).toString()).commit());
            ComponentName receiver=new ComponentName(c,TvHomeBootReceiver.class);
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,c.getPackageManager().getComponentEnabledSetting(receiver));
            // Leave the published projection in place. Pending application reconciliation may
            // republish deleted rows before a reboot, making a deletion-based seed racy.
            Log.i("OrbitTvReboot","seed watch="+watch+" preview="+preview+" channel="+channel);
        }catch(Exception|AssertionError failure){cleanup(c);throw failure;}
    }
    private static void verify(Context c,boolean replacement) throws Exception {
        String p=journal(c).getString("profile",null);
        assertNotNull("seed first",p);
        if(replacement) {
            assertTrue("actual package replacement required",packageUpdate(c)>journal(c).getLong("packageUpdate",Long.MAX_VALUE));
        } else {
            assertTrue("actual reboot required",bootCount(c)>journal(c).getInt("boot",Integer.MAX_VALUE));
        }
        assertEquals(p,app(c).getLocalProfileStore().getActiveProfileId());
        assertTrue(TvHomeIntegration.enabled(c,p,false));assertTrue(TvHomeIntegration.enabled(c,p,true));
        // No scheduling, setting changes, or capture calls are made during verification.
        awaitCounts(c,1,1,1);
        Map<String,Long> watch=rows(c,WATCH),preview=rows(c,PREVIEW);
        assertKeys(watch,new JSONArray(journal(c).getString("watch","[]")));
        assertKeys(preview,new JSONArray(journal(c).getString("preview","[]")));
        assertKeys(rows(c,CHANNEL),new JSONArray(journal(c).getString("channel","[]")));
        reportIds("watch",watch,new JSONObject(journal(c).getString("watchIds","{}")));
        reportIds("preview",preview,new JSONObject(journal(c).getString("previewIds","{}")));
        reportIds("channel",rows(c,CHANNEL),new JSONObject(journal(c).getString("channelIds","{}")));
        for(String k:watch.keySet())assertNotNull(TvHomeIntegration.resolveWatch(c,p,k));
        for(String k:preview.keySet())assertNotNull(TvHomeIntegration.resolveFeatured(c,p,k));
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,c.getPackageManager()
                .getComponentEnabledSetting(new ComponentName(c,TvHomeBootReceiver.class)));
        Log.i("OrbitTvReboot","verified "+(replacement?"package replacement":"boot")
                +" bootCount="+bootCount(c)+" packageUpdate="+packageUpdate(c)
                +"; published keys resolve. Receiver delivery is not proven by row presence.");
    }
    private static void reportIds(String kind,Map<String,Long> current,JSONObject seed) throws Exception {
        assertEquals(current.size(),seed.length());
        for(Map.Entry<String,Long> row:current.entrySet()){
            assertTrue(row.getValue()>0);
            long prior=seed.getLong(row.getKey());
            assertTrue(prior>0);
            Log.i("OrbitTvReboot",kind+" key="+row.getKey()+" seedId="+prior+" currentId="+row.getValue());
        }
    }
    private static void cleanup(Context c) {
        String p=journal(c).getString("profile",null), previous=journal(c).getString("previous",null);
        if(p==null || previous==null)return;
        LocalProfileStore profiles=app(c).getLocalProfileStore();
        TvHomeIntegration.setEnabled(c,p,false,false);
        TvHomeIntegration.setEnabled(c,p,true,false);
        if(p.equals(profiles.getActiveProfileId()))awaitCounts(c,0,0,0);
        app(c).getLocalLibraryStore().clearContinueWatching(p);
        String active=profiles.getActiveProfileId();
        assertTrue(profiles.rollbackArchiveProfileMerge(Collections.singleton(p),p.equals(active)?previous:active));
        assertTrue(journal(c).edit().clear().commit());
    }
}

