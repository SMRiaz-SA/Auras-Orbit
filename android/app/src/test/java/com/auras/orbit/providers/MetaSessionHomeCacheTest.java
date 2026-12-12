package com.auras.orbit.providers;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class MetaSessionHomeCacheTest {
    private HomePage page() {
        MediaItem item = new MediaItem("one","Title",MediaKind.MOVIE,
                "https://example.invalid/title", "", "2026", "");
        return new HomePage(List.of(new HomeSection("catalog","Catalog",List.of(item),"2")), "");
    }
    @Test public void isolatesRegistrationAndExpires() {
        MetaSessionHomeCache cache = new MetaSessionHomeCache();
        HomePage page = page();
        cache.write("profile-a:registration-1",page,100,cache.generation());
        assertSame(page,cache.read("profile-a:registration-1",101));
        assertNull(cache.read("profile-b:registration-1",101));
        assertNull(cache.read("profile-a:registration-2",101));
        assertNull(cache.read("profile-a:registration-1",30100));
    }
    @Test public void invalidationPreventsOldPublication() {
        MetaSessionHomeCache cache = new MetaSessionHomeCache();
        long before = cache.generation();
        cache.clear();
        cache.write("a",page(),100,before);
        assertNull(cache.read("a",100));
        cache.write("a",page(),100,cache.generation());
        assertNotNull(cache.read("a",100));
        cache.clear();
        assertNull(cache.read("a",100));
    }
    @Test public void noEmptyOrPartialCacheAndBoundedEntries() {
        MetaSessionHomeCache cache = new MetaSessionHomeCache();
        cache.write("empty",new HomePage(Collections.emptyList(),""),100,cache.generation());
        cache.write("partial",new HomePage(page().sections,"next","retry",false,true),100,cache.generation());
        assertNull(cache.read("empty",100)); assertNull(cache.read("partial",100));
        for(int i=0;i<5;i++) cache.write("key"+i,page(),100,cache.generation());
        assertNull(cache.read("key0",100)); assertNotNull(cache.read("key4",100));
    }
}
