package com.auras.orbit.ui;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.artwork.ArtworkRepository;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class ContinueArtworkFallbackInstrumentationTest {
    private static byte[] image(int color) {
        Bitmap bitmap=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        bitmap.recycle();
        return out.toByteArray();
    }
    private static SavedTitle title(String source,String episode,String poster,String fallback)throws Exception{
        for(Constructor<?> constructor:SavedTitle.class.getDeclaredConstructors()){
            if(constructor.getParameterCount()!=23 || constructor.getParameterTypes()[21]!=String.class || constructor.getParameterTypes()[22]!=String.class)continue;
            constructor.setAccessible(true);
            return (SavedTitle)constructor.newInstance("fixture",source,"Fixture","SERIES","",""+poster,
                    "","","","",0L,false,"",1L,100L,"episode","Episode",episode,1,1,0L,fallback,"IN_PROGRESS");
        }
        throw new AssertionError("SavedTitle constructor missing");
    }
    @Test public void corruptEpisodeFallsBackAndOtherProfileIsNotRead()throws Exception{
        Instrumentation instrumentation=InstrumentationRegistry.getInstrumentation();
        Context context=instrumentation.getTargetContext();
        assertEquals("com.auras.orbit.meta",context.getPackageName());
        OrbitShellActivity activity=(OrbitShellActivity)instrumentation.startActivitySync(
                new Intent(context,OrbitShellActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        String profile="artwork-audit-"+UUID.randomUUID(),other=profile+"-other";
        String source="fixture-artwork";
        var episode=ArtworkRepository.Candidate.tmdb(ArtworkRepository.Role.POSTER,source,
                "https://image.tmdb.org/t/p/w500/audit-episode.jpg");
        var poster=ArtworkRepository.Candidate.tmdb(ArtworkRepository.Role.POSTER,source,
                "https://image.tmdb.org/t/p/w500/audit-title.jpg");
        String episodeRef=ArtworkRepository.libraryReference(profile,episode);
        String posterRef=ArtworkRepository.libraryReference(profile,poster);
        String foreignRef=ArtworkRepository.libraryReference(other,episode);
        try{
            assertEquals(episodeRef,ArtworkRepository.retainDownloadedBytes(context,profile,episode,image(Color.RED)));
            assertEquals(posterRef,ArtworkRepository.retainDownloadedBytes(context,profile,poster,image(Color.GREEN)));
            assertEquals(foreignRef,ArtworkRepository.retainDownloadedBytes(context,other,episode,image(Color.BLUE)));
            Files.write(ArtworkRepository.retainedFile(context,episodeRef).toPath(),new byte[]{1,2,3});
            Method load=OrbitShellActivity.class.getDeclaredMethod("loadHomeContinueWatchingArtwork",
                    SavedTitle.class,String.class,int.class,int.class);
            load.setAccessible(true);
            Bitmap fallback=(Bitmap)load.invoke(activity,title(source,episodeRef,posterRef,""),profile,32,32);
            assertNotNull("corrupt episode must not hide title artwork",fallback);
            assertEquals(Color.GREEN,fallback.getPixel(0,0));
            Bitmap foreign=(Bitmap)load.invoke(activity,title(source,foreignRef,"",posterRef),profile,32,32);
            assertNotNull(foreign);assertEquals(Color.GREEN,foreign.getPixel(0,0));
            assertNull(load.invoke(activity,title(source,foreignRef,"",""),profile,32,32));
            Files.deleteIfExists(ArtworkRepository.retainedFile(context,episodeRef).toPath());
            assertEquals(episodeRef,ArtworkRepository.retainDownloadedBytes(context,profile,episode,image(Color.RED)));
            Bitmap preferred=(Bitmap)load.invoke(activity,title(source,episodeRef,posterRef,""),profile,32,32);
            assertNotNull(preferred);assertEquals(Color.RED,preferred.getPixel(0,0));
        }finally{
            for(String ref:new String[]{episodeRef,posterRef,foreignRef}){
                File file=ArtworkRepository.retainedFile(context,ref);
                if(file!=null)Files.deleteIfExists(file.toPath());
            }
            instrumentation.runOnMainSync(activity::finish);
        }
    }
}
