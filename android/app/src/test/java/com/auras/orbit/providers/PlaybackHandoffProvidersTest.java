package com.auras.orbit.providers;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PlaybackHandoffProvidersTest {
    private static final class Fake implements MediaProvider {
        final String id, plugin, profile;
        boolean current = true;
        Fake(String id, String plugin, String profile) { this.id=id; this.plugin=plugin; this.profile=profile; }
        public ProviderDescriptor descriptor() { return new ProviderDescriptor(id,id,false,true,true,true,false); }
        public String owningPluginId() { return plugin; }
        public String profileScopeId() { return profile; }
        public boolean isRegistrationCurrent() { return current; }
    }
    @Test public void recreatedCs3AdapterPreservesOriginalAndOtherProviders() {
        Fake original=new Fake("id","plugin","profile"), recreated=new Fake("id","plugin","profile");
        Fake other=new Fake("other","other-plugin","profile");
        List<MediaProvider> result=PlaybackHandoffProviders.snapshot("profile",original,Arrays.asList(other,recreated));
        assertSame(other,result.get(0)); assertSame(original,result.get(1));
        original.current=false;
        try { PlaybackHandoffProviders.snapshot("profile",original,Arrays.asList(recreated)); fail(); }
        catch (IllegalStateException expected) { }
    }
    @Test public void rejectsDifferentPluginProfileAndRecreatedUnscopedOwner() {
        Fake original=new Fake("id","plugin","profile");
        for (Fake candidate : Arrays.asList(new Fake("id","different","profile"),new Fake("id","plugin","other"))) {
            try { PlaybackHandoffProviders.snapshot("profile",original,Arrays.asList(candidate)); fail(); }
            catch (IllegalStateException expected) { }
        }
        Fake stremio=new Fake("id",null,"profile");
        assertSame(stremio,PlaybackHandoffProviders.snapshot("profile",stremio,Arrays.asList(stremio)).get(0));
        try { PlaybackHandoffProviders.snapshot("profile",stremio,Arrays.asList(new Fake("id",null,"profile"))); fail(); }
        catch (IllegalStateException expected) { }
    }
}
