package com.auras.orbit.stremio;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Collections;
import java.util.Map;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MetaCatalogSnapshotsInstrumentationTest {
    @Test public void freshPublicPreviewSurvivesStoreRestartAndInvalidatesSafely() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.auras.orbit.meta", context.getPackageName());
        String name = "meta_snapshot_fixture.db";
        context.deleteDatabase(name);
        MetaCatalogSnapshots store = new MetaCatalogSnapshots(context, name);
        long now = System.currentTimeMillis();
        String key = MetaCatalogSnapshots.key("profile-one","addon","fingerprint","1","movie","home",Map.of());
        String other = MetaCatalogSnapshots.key("profile-two","addon","fingerprint","1","movie","home",Map.of());
        StremioModels.MetaPreview preview = new StremioModels.MetaPreview(
                "tt1234567","movie","Fixture","https://image.tmdb.org/t/p/w342/fixture.jpg",
                null,null,"Synopsis","2026","8",Collections.emptyList());
        StremioModels.CatalogResponse response = new StremioModels.CatalogResponse(
                Collections.singletonList(preview),60,now+60_000);
        try {
            store.write(key,response,now,store.generation());
            store.close();
            store = new MetaCatalogSnapshots(context,name);
            assertEquals("Fixture", store.read(key,now+1).metas.get(0).name);
            assertNull(store.read(other,now+1));
            assertNull(store.read(key,now+60_000));
            assertNull(store.read(key,now-1));
            long oldGeneration=store.generation();
            store.clear();
            store.write(key,response,now,oldGeneration);
            assertNull(store.read(key,now+1));
        } finally { store.close(); context.deleteDatabase(name); }
    }
}
