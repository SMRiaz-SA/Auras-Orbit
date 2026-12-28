package com.auras.orbit.security;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Host controlled Android 17 LAN permission probe for the isolated target 37 lane. */
@RunWith(AndroidJUnit4.class)
public final class LocalNetworkPermissionQualificationInstrumentationTest {
    @Test public void publicHttpsDoesNotRequireLocalNetworkPermission() throws Exception {
        org.junit.Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments()
                .getString("orbitPublicProbe")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue("An Android 17 target is required", Build.VERSION.SDK_INT >= 37
                && context.getApplicationInfo().targetSdkVersion >= 37);
        String permission = "android.permission.ACCESS_LOCAL_NETWORK";
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(permission));
        HttpsURLConnection connection = (HttpsURLConnection) new URL("https://example.com/").openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            assertEquals(200, connection.getResponseCode());
        } finally {
            connection.disconnect();
        }
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(permission));
    }

    @Test public void localEndpointFollowsPermissionState() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue("An Android 17 device is required", Build.VERSION.SDK_INT >= 37);
        assertTrue("The isolated app must target Android 17", context.getApplicationInfo().targetSdkVersion >= 37);
        String expected = InstrumentationRegistry.getArguments().getString("expectedLocalNetwork", "");
        assertTrue("Specify granted or denied", expected.equals("granted") || expected.equals("denied"));
        int port = Integer.parseInt(InstrumentationRegistry.getArguments().getString("localFixturePort", "0"));
        assertTrue("A host fixture port is required", port > 1023 && port <= 65535);
        boolean granted = context.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK")
                == PackageManager.PERMISSION_GRANTED;
        assertEquals("Unexpected permission state", expected.equals("granted"), granted);
        boolean reached = false;
        try (Socket socket = new Socket()) {
            // The Android emulator maps this private address to the host loopback fixture.
            socket.connect(new InetSocketAddress("10.0.2.2", port), 2500);
            socket.setSoTimeout(2500);
            BufferedReader response = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            reached = "ORBIT_LAN_OK".equals(response.readLine());
        } catch (IOException blockedOrUnavailable) {
            // A successful granted probe establishes fixture reachability for denied probes.
        }
        assertEquals("Local fixture access must follow the permission", granted, reached);
    }
}
