package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.ConnectException;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;

/** Exercises the packaged native listener without adding a torrent or contacting a swarm. */
@RunWith(AndroidJUnit4.class)
public final class OrbitTorrentServerSecurityInstrumentationTest {
    @Test
    public void nativeListenerRequiresTokenAndDoesNotExposeWildcardCors() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Method ensureServer = OrbitTorrentEngine.class.getDeclaredMethod("ensureServer", Context.class);
        ensureServer.setAccessible(true);
        Object server = ensureServer.invoke(null, context);
        String baseUrl = (String) field(server, "baseUrl");
        String token = (String) field(server, "token");
        URL endpoint = new URL(baseUrl + "/echo");
        assertEquals("127.0.0.1", endpoint.getHost());
        assertTrue("native port must be valid", endpoint.getPort() >= 1024 && endpoint.getPort() <= 65535);
        assertTrue("native token must have expected format", token.matches("[0-9a-f]{64}"));

        checkResponse(endpoint, token, "GET", true);
        checkResponse(endpoint, null, "GET", false);
        checkResponse(endpoint, "invalid-token", "GET", false);
        checkResponse(endpoint, null, "OPTIONS", false);
        assertNoNonLoopbackIpv4Listener(endpoint.getPort());
    }

    private static Object field(Object instance, String name) throws Exception {
        Field field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    private static void checkResponse(URL endpoint, String token, String method, boolean authorized)
            throws Exception {
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection(Proxy.NO_PROXY);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Origin", "https://untrusted.example");
            if ("OPTIONS".equals(method)) {
                connection.setRequestProperty("Access-Control-Request-Method", "GET");
                connection.setRequestProperty("Access-Control-Request-Headers", OrbitTorrentEngine.TORRENT_AUTH_HEADER);
            }
            if (token != null) connection.setRequestProperty(OrbitTorrentEngine.TORRENT_AUTH_HEADER, token);
            int status = connection.getResponseCode();
            if (authorized) {
                assertEquals(HttpURLConnection.HTTP_OK, status);
            } else {
                assertTrue("unauthorized request must be rejected", status == 401 || status == 403);
            }
            for (String value : connection.getHeaderFields().getOrDefault("Access-Control-Allow-Origin",
                    Collections.emptyList())) {
                assertFalse("wildcard CORS is forbidden", "*".equals(value.trim()));
            }
            String cors = connection.getHeaderField("Access-Control-Allow-Origin");
            assertFalse("wildcard CORS is forbidden", cors != null && "*".equals(cors.trim()));
            assertFalse("untrusted origin must not be allowed", "https://untrusted.example".equals(cors));
        } finally {
            connection.disconnect();
        }
    }

    private static void assertNoNonLoopbackIpv4Listener(int port) throws Exception {
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces == null) return;
        for (NetworkInterface network : Collections.list(interfaces)) {
            if (!network.isUp() || network.isLoopback()) continue;
            for (InetAddress address : Collections.list(network.getInetAddresses())) {
                if (!(address instanceof Inet4Address) || address.isLoopbackAddress()
                        || address.isLinkLocalAddress()) continue;
                // Connect only to an address assigned to this device, never to a remote host.
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(address, port), 1500);
                    throw new AssertionError("native listener accepts non-loopback connections");
                } catch (ConnectException | SocketTimeoutException expected) {
                    // A loopback-only listener does not accept connections on this address.
                }
            }
        }
    }
}
