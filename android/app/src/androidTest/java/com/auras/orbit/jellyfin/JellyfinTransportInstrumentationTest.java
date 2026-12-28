package com.auras.orbit.jellyfin;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(AndroidJUnit4.class)
public final class JellyfinTransportInstrumentationTest {
    @Test public void acceptsHttpsAndLiteralLoopbackOnly() throws Exception {
        assertEquals("https://example.com/", JellyfinClient.normalizeServerUrl("https://example.com"));
        assertEquals("http://127.0.0.1:8096/", JellyfinClient.normalizeServerUrl("http://127.0.0.1:8096"));
        assertEquals("http://[::1]:8096/", JellyfinClient.normalizeServerUrl("http://[::1]:8096"));
        for (String address : new String[] {"http://example.com", "http://localhost", "http://192.168.1.2",
                "http://127.0.0.1.example.com"}) {
            try {
                JellyfinClient.normalizeServerUrl(address);
                fail("Cleartext address accepted: " + address);
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("HTTPS"));
            }
        }
    }

    @Test public void savedCleartextSessionAndSignInAreRejectedBeforeNetworkAccess() throws Exception {
        try (JellyfinClient client = new JellyfinClient()) {
            JellyfinModels.Connection saved = new JellyfinModels.Connection("http://example.com", "", "user",
                    "", "", "device", "synthetic-token");
            try {
                client.validate(saved).get(5, TimeUnit.SECONDS);
                fail("Cleartext session accepted");
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause() instanceof IOException);
                assertTrue(expected.getCause().getMessage().contains("HTTPS"));
            }
            try {
                client.authenticate("http://example.com", "user", "synthetic-password").get(5, TimeUnit.SECONDS);
                fail("Cleartext sign-in accepted");
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause() instanceof IOException);
                assertTrue(expected.getCause().getMessage().contains("HTTPS"));
            }
        }
    }
}
