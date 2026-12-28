package com.auras.orbit.stremio;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

public class TvHomeStremioResolverTest {
    @Test public void scopedIdentityMatchesHomeAndSeparatesProfiles() throws Exception {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(
                "profile-a\nstremio-install".getBytes(StandardCharsets.UTF_8));
        StringBuilder expected=new StringBuilder("stremio-");
        for(int i=0;i<16;i++)expected.append(String.format(Locale.ROOT,"%02x",digest[i]&255));
        assertEquals(expected.toString(),TvHomeStremioResolver.scopedId("profile-a","install"));
        assertNotEquals(expected.toString(),TvHomeStremioResolver.scopedId("profile-b","install"));
        assertNotEquals(expected.toString(),TvHomeStremioResolver.scopedId("profile-a","other"));
    }
}
