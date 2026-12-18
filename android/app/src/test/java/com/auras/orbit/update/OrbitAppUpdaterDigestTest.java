package com.auras.orbit.update;

import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public final class OrbitAppUpdaterDigestTest {
    @Test public void validSha256AndSha512() throws IOException {
        assertEquals(32, OrbitAppUpdater.Digest.parse("sha256:" + hex(64)).bytes.length);
        assertEquals(64, OrbitAppUpdater.Digest.parse("sha512:" + hex(128)).bytes.length);
    }
    @Test public void invalidDigestsFailClosed() {
        for (String value : new String[] {null, "", " ", "garbage", "sha256:00",
                "sha256:" + hex(63) + "z", "md5:" + hex(32),
                "sha256:" + hex(63) + "\uFF11", "sha256:" + hex(1000)}) {
            try {
                OrbitAppUpdater.Digest.parse(value);
                fail("Expected rejection: " + value);
            } catch (IOException expected) { }
        }
    }
    @Test public void onlyTrustedHttpsReleaseAndAssetOriginsAreAccepted() throws Exception {
        assertTrue(OrbitAppUpdater.isReleaseAssetUrl(new java.net.URL("https://github.com/SMRiaz-SA/Auras-Orbit/releases/download/v1.0.0.31/Auras-Orbit.apk"), true));
        assertTrue(OrbitAppUpdater.isReleaseAssetUrl(new java.net.URL("https://release-assets.githubusercontent.com/asset?signature=fixture"), false));
        assertFalse(OrbitAppUpdater.isReleaseAssetUrl(new java.net.URL("https://release-assets.githubusercontent.com/asset"), true));
        assertFalse(OrbitAppUpdater.isReleaseAssetUrl(new java.net.URL("http://release-assets.githubusercontent.com/asset"), false));
        assertFalse(OrbitAppUpdater.isReleaseAssetUrl(new java.net.URL("https://github.com/other/repo/releases/download/v1/test.apk"), true));
        assertFalse(OrbitAppUpdater.isReleaseAssetUrl(new java.net.URL("https://github.com.example.invalid/asset"), false));
        assertFalse(OrbitAppUpdater.isReleaseAssetUrl(new java.net.URL("https://fixture@release-assets.githubusercontent.com/asset"), false));
        assertFalse(OrbitAppUpdater.isReleaseAssetUrl(new java.net.URL("https://release-assets.githubusercontent.com:444/asset"), false));
    }

    private static String hex(int count) {
        StringBuilder value = new StringBuilder();
        while (value.length() < count) value.append('a');
        return value.toString();
    }
}