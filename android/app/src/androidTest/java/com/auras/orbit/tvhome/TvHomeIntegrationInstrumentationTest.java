package com.auras.orbit.tvhome;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class TvHomeIntegrationInstrumentationTest {
    private static final Uri WATCH=Uri.parse("content://android.media.tv/watch_next_program");
    private static final Uri PREVIEW=Uri.parse("content://android.media.tv/preview_program");
    private static final Uri CHANNEL=Uri.parse("content://android.media.tv/channel");
    private Map<String,String> published(Context c,Uri uri) {
        Map<String,String> result=new LinkedHashMap<>();
        String[] projection=uri.equals(CHANNEL)?new String[]{"internal_provider_id","package_name"}:
                new String[]{"internal_provider_id","package_name","intent_uri"};
        try(Cursor rows=c.getContentResolver().query(uri,projection,null,null,null)){
            assertNotNull(rows);
            while(rows.moveToNext()) if(c.getPackageName().equals(rows.getString(1))
                    && rows.getString(0)!=null && rows.getString(0).startsWith("orbit_tv_"))
                result.put(rows.getString(0),uri.equals(CHANNEL)?"":rows.getString(2));
        }
        return result;
    }
    private void awaitCount(Context c,Uri uri,int count) {
        long end=SystemClock.elapsedRealtime()+12000;
        do {
            if(published(c,uri).size()==count) return;
            SystemClock.sleep(250);
        } while(SystemClock.elapsedRealtime()<end);
        assertEquals(uri.toString(),count,published(c,uri).size());
    }
    private long channelId(Context c){
        try(Cursor rows=c.getContentResolver().query(CHANNEL,
                new String[]{"_id","package_name","internal_provider_id"},null,null,null)){
            assertNotNull(rows);
            while(rows.moveToNext())if(c.getPackageName().equals(rows.getString(1))
                    &&"orbit_tv_channel".equals(rows.getString(2)))return rows.getLong(0);
        }
        throw new AssertionError("Owned channel missing");
    }
    private void awaitChannelLogo(Context c) throws Exception {
        long end=SystemClock.elapsedRealtime()+15000;
        do {
            try(Cursor rows=c.getContentResolver().query(CHANNEL,
                    new String[]{"_id","package_name","internal_provider_id"},null,null,null)) {
                assertNotNull(rows);
                while(rows.moveToNext()) {
                    if(!c.getPackageName().equals(rows.getString(1)) ||
                            !"orbit_tv_channel".equals(rows.getString(2))) continue;
                    try(java.io.InputStream logo=c.getContentResolver().openInputStream(
                            android.media.tv.TvContract.buildChannelLogoUri(rows.getLong(0)))) {
                        android.graphics.Bitmap image=logo==null?null:android.graphics.BitmapFactory.decodeStream(logo);
                        if(image!=null) { image.recycle(); return; }
                    } catch(java.io.IOException notYetAvailable) { /* Logo write may still be pending. */ }
                }
            }
            SystemClock.sleep(250);
        } while(SystemClock.elapsedRealtime()<end);
        fail("The owned preview channel must retain a readable logo");
    }
    @Test public void landscapeComposerPreservesPortraitAndProducesExactDimensions() {
        android.graphics.Bitmap poster=android.graphics.Bitmap.createBitmap(300,450,android.graphics.Bitmap.Config.ARGB_8888);
        poster.eraseColor(android.graphics.Color.RED);
        android.graphics.Bitmap rendered=TvHomeArtwork.compose(poster,null,"A title with a long name that must fit", "");
        try {
            assertEquals(1280,rendered.getWidth()); assertEquals(720,rendered.getHeight());
            assertEquals(android.graphics.Color.RED,rendered.getPixel(1000,350));
        } finally {poster.recycle();rendered.recycle();}
    }
    @Test public void artworkLogoHasSafeMarginsAndDarkScenesRetainDetail() {
        android.graphics.Bitmap art=android.graphics.Bitmap.createBitmap(1280,720,android.graphics.Bitmap.Config.ARGB_8888);
        art.eraseColor(android.graphics.Color.rgb(40,40,40));
        android.graphics.Bitmap logo=android.graphics.Bitmap.createBitmap(400,200,android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c=new android.graphics.Canvas(logo);
        android.graphics.Paint p=new android.graphics.Paint();p.setColor(android.graphics.Color.RED);
        c.drawRect(100,60,300,140,p);
        android.graphics.Bitmap output=TvHomeArtwork.compose(art,logo,"Fixture","");
        try {
            assertEquals(1280,output.getWidth());assertEquals(720,output.getHeight());
            assertTrue(android.graphics.Color.red(output.getPixel(90,610))<50);
            assertEquals(android.graphics.Color.RED,output.getPixel(300,590));
            assertTrue(android.graphics.Color.red(output.getPixel(1000,680))>=28);
        } finally {art.recycle();logo.recycle();output.recycle();}
    }
    @Test public void rejectsMalformedLauncherUrisAndForeignArtworkReferences() {
        String k="orbit_tv_"+String.join("",Collections.nCopies(64,"a"));
        assertEquals(k,TvHomeIntegration.incomingKey(new Intent(Intent.ACTION_VIEW,Uri.parse("aurasorbit://tv-home/"+k))));
        for(String invalid:new String[]{"aurasorbit://user@tv-home/"+k,"aurasorbit://tv-home:80/"+k,
                "aurasorbit://tv-home/"+k+"?x=1","aurasorbit://tv-home/"+k+"#x",
                "aurasorbit://tv-home/%6f"+k.substring(1),"aurasorbit://tv-home/"+k+"/other"})
            assertNull(invalid,TvHomeIntegration.incomingKey(new Intent(Intent.ACTION_VIEW,Uri.parse(invalid))));
        String ref=com.auras.orbit.artwork.ArtworkRepository.sourceReference("alpha","provider","https://example.invalid/poster.jpg");
        assertFalse(ref.isEmpty());
        assertEquals(ref,TvHomeArtwork.reference("alpha","provider",ref));
        assertEquals("",TvHomeArtwork.reference("beta","provider",ref));
    }
    @Test public void distinctTitleArtworkSurvivesComposition(){
        for(int color:new int[]{0xffcc2020,0xff20cc20,0xff2020cc,0xffccaa20}){
            android.graphics.Bitmap input=android.graphics.Bitmap.createBitmap(640,360,android.graphics.Bitmap.Config.ARGB_8888);
            input.eraseColor(color);
            android.graphics.Bitmap card=TvHomeArtwork.compose(input,null,"Distinct fixture","");
            try{
                assertEquals(1280,card.getWidth());assertEquals(720,card.getHeight());
                assertEquals(color,card.getPixel(640,80));
            }finally{card.recycle();input.recycle();}
        }
    }

    private void awaitArtwork(Context c,Uri uri,int count) throws Exception {
        long end=SystemClock.elapsedRealtime()+20000;
        do {
            int ready=0;
            try(Cursor rows=c.getContentResolver().query(uri,
                    new String[]{"package_name","poster_art_uri","poster_art_aspect_ratio"},null,null,null)){
                while(rows!=null&&rows.moveToNext()){
                    if(!c.getPackageName().equals(rows.getString(0)))continue;
                    String raw=rows.getString(1);
                    assertEquals(0,rows.getInt(2));
                    if(raw==null||!raw.startsWith("content://"+c.getPackageName()+".tvhome.artwork/"))continue;
                    try(java.io.InputStream in=c.getContentResolver().openInputStream(Uri.parse(raw))){
                        android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();
                        bounds.inJustDecodeBounds=true;
                        android.graphics.BitmapFactory.decodeStream(in,null,bounds);
                        assertEquals(1280,bounds.outWidth);assertEquals(720,bounds.outHeight);
                    }
                    ready++;
                }
            }
            if(ready==count)return;
            SystemClock.sleep(300);
        }while(SystemClock.elapsedRealtime()<end);
        fail("Expected "+count+" composed artwork URIs for "+uri);
    }
    @Test public void publishesBoundedRowsAndRemovesOnOptOut() throws Exception {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.auras.orbit.queuerender",c.getPackageName());
        org.junit.Assume.assumeTrue(TvHomeIntegration.supported(c));
        OrbitApplication app=(OrbitApplication)c.getApplicationContext();
        LocalProfileStore profiles=app.getLocalProfileStore();
        LocalProfileStore.Profile previous=profiles.getActiveProfile();
        LocalProfileStore.Profile p=profiles.createProfile("Synthetic TV Home qualification");
        profiles.selectProfile(p.id);
        LocalLibraryStore lib=app.getLocalLibraryStore();
        try {
            assertFalse(TvHomeIntegration.enabled(c,p.id,false));
            assertFalse(TvHomeIntegration.enabled(c,p.id,true));
            for(int i=0;i<7;i++){
                SavedTitle t=new SavedTitle("fixture"+i,"fixture-provider","Synthetic Movie "+i,"MOVIE",
                        "https://example.invalid/movie/"+i,"","2026","");
                assertTrue(lib.recordPlaybackProgress(p.id,t,900000,3600000,"","",-1,-1,null));
            }
            TvHomeIntegration.setEnabled(c,p.id,false,true);
            awaitCount(c,WATCH,5);
            Map<String,String> watch=published(c,WATCH);
            for(Map.Entry<String,String> e:watch.entrySet()){
                Intent intent=Intent.parseUri(e.getValue(),Intent.URI_INTENT_SCHEME);
                assertEquals(e.getKey(),TvHomeIntegration.incomingKey(intent));
                assertNotNull(TvHomeIntegration.resolveWatch(c,p.id,e.getKey()));
                assertFalse(e.getValue().contains("example.invalid"));
            }
            assertNull(TvHomeIntegration.incomingKey(new Intent(Intent.ACTION_VIEW,
                Uri.parse("aurasorbit://tv-home/invalid"))));
            TvHomeIntegration.setEnabled(c,p.id,true,true);
            ArrayList<TvHomeIntegration.Featured> featured=new ArrayList<>();
            for(int i=0;i<10;i++) featured.add(new TvHomeIntegration.Featured("fixture-provider",
                new MediaItem("featured"+i,"Featured "+i,MediaKind.MOVIE,
                    "https://example.invalid/featured/"+i,"","2026","")));
            TvHomeIntegration.captureFeatured(c,p.id,featured);
            awaitCount(c,CHANNEL,1); awaitCount(c,PREVIEW,8); awaitArtwork(c,WATCH,5); awaitArtwork(c,PREVIEW,8);
            awaitChannelLogo(c);
            long channelId=channelId(c);
            android.net.Uri channelUri=android.content.ContentUris.withAppendedId(CHANNEL,channelId);
            try(Cursor row=c.getContentResolver().query(channelUri,
                    new String[]{"input_id","app_link_icon_uri","type","package_name"},null,null,null)){
                assertNotNull(row); assertTrue(row.moveToFirst());
                assertEquals(android.media.tv.TvContract.buildInputId(new android.content.ComponentName(c,
                        com.auras.orbit.ui.OrbitShellActivity.class)),row.getString(0));
                assertEquals("android.resource://"+c.getPackageName()+"/"+c.getApplicationInfo().icon,row.getString(1));
                assertEquals(android.media.tv.TvContract.Channels.TYPE_PREVIEW,row.getString(2));
                assertEquals(c.getPackageName(),row.getString(3));
            }
            try(Cursor rows=c.getContentResolver().query(WATCH,
                    new String[]{"package_name","watch_next_type","duration_millis",
                        "last_playback_position_millis","last_engagement_time_utc_millis","poster_art_uri","thumbnail_uri"},null,null,null)){
                assertNotNull(rows);
                int checked=0;
                while(rows.moveToNext()){
                    if(!c.getPackageName().equals(rows.getString(0)))continue;
                    assertEquals(0,rows.getInt(1));assertEquals(3600000,rows.getInt(2));
                    assertEquals(900000,rows.getInt(3));assertTrue(rows.getLong(4)>0L);
                    assertEquals(rows.getString(5),rows.getString(6));
                    checked++;
                }
                assertEquals(5,checked);
            }
            android.content.ComponentName boot=new android.content.ComponentName(c,TvHomeBootReceiver.class);
            assertEquals(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    c.getPackageManager().getComponentEnabledSetting(boot));
            for(Map.Entry<String,String> e:published(c,PREVIEW).entrySet()){
                assertNotNull(TvHomeIntegration.resolveFeatured(c,p.id,e.getKey()));
                assertFalse(e.getValue().contains("example.invalid"));
            }
            TvHomeIntegration.schedule(c);
            SystemClock.sleep(1200);
            assertEquals(watch,published(c,WATCH));
            assertEquals(channelId,channelId(c));
            assertEquals(8,published(c,PREVIEW).size());
            // Stale keys must not be accepted when the active profile has changed.
            LocalProfileStore.Profile second=profiles.createProfile("TV Home isolation fixture");
            profiles.selectProfile(second.id);
            for(String k:watch.keySet())assertNull(TvHomeIntegration.resolveWatch(c,p.id,k));
            TvHomeIntegration.schedule(c);
            awaitCount(c,WATCH,0);awaitCount(c,PREVIEW,0);awaitCount(c,CHANNEL,0);
            profiles.selectProfile(p.id);TvHomeIntegration.schedule(c);
            awaitCount(c,WATCH,5);awaitCount(c,PREVIEW,8);
            TvHomeIntegration.captureFeatured(c,p.id,Collections.emptyList());
            awaitCount(c,PREVIEW,0);
            lib.clearContinueWatching(p.id);
            TvHomeIntegration.schedule(c); awaitCount(c,WATCH,0);
        } finally {
            profiles.selectProfile(p.id);
            TvHomeIntegration.setEnabled(c,p.id,false,false);
            TvHomeIntegration.setEnabled(c,p.id,true,false);
            awaitCount(c,WATCH,0); awaitCount(c,PREVIEW,0); awaitCount(c,CHANNEL,0);
            lib.clearContinueWatching(p.id);
            if(previous!=null) profiles.selectProfile(previous.id);
        }
    }
}
