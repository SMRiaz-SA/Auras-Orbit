package com.auras.orbit.stremio;

import static org.junit.Assert.*;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import okhttp3.OkHttpClient;
import okhttp3.Response;
import org.junit.Test;

public final class CatalogHttpTransportTest {
    @Test public void stalledDnsFailsWithinDeadline() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CatalogHttpTransport transport = new CatalogHttpTransport(host -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
            return InetAddress.getAllByName("127.0.0.1");
        }, 250);
        try {
            try (Response ignored = transport.execute(new OkHttpClient(), URI.create("http://localhost/"))) {
                fail("Stalled DNS accepted");
            } catch (IOException expected) {
                assertEquals(0, entered.getCount());
            }
        } finally {
            release.countDown();
        }
    }

    @Test public void rejectsNonPublicAddresses() throws Exception {
        for (String address : new String[] {"127.0.0.1", "10.1.2.3", "169.254.169.254",
                "172.16.0.1", "192.168.1.1", "100.64.0.1", "0.0.0.0", "224.0.0.1",
                "::1", "fe80::1", "fc00::1", "2001:db8::1", "2002::1"}) {
            assertFalse(address, CatalogHttpTransport.isPublicAddress(InetAddress.getByName(address)));
        }
        assertTrue(CatalogHttpTransport.isPublicAddress(InetAddress.getByName("8.8.8.8")));
        assertTrue(CatalogHttpTransport.isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")));
    }

    @Test public void publicTargetsRequireHttpsAndNoCredentialsOrFragments() throws Exception {
        CatalogHttpTransport.validateTarget(new URI("https://catalog.example/path"), false);
        for (String target : new String[] {"http://catalog.example/path", "https://user@catalog.example/",
                "https://catalog.example/#fragment", "file:///etc/passwd", "https://localhost/"}) {
            try {
                CatalogHttpTransport.validateTarget(new URI(target), false);
                fail(target);
            } catch (IOException expected) { }
        }
    }

    @Test public void fixtureRedirectResolvesRelativeAndRejectsDnsChange() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            Future<?> serving = executor.submit(() -> {
                try (Socket socket = server.accept()) {
                    consumeRequest(socket);
                    socket.getOutputStream().write(("HTTP/1.1 307 Temporary Redirect\r\n"
                            + "Location: /next\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                } catch (IOException e) { throw new RuntimeException(e); }
            });
            int[] resolutions = {0};
            CatalogHttpTransport transport = new CatalogHttpTransport(host -> InetAddress.getAllByName(
                    ++resolutions[0] == 1 ? "127.0.0.1" : "10.0.0.1"));
            try (Response ignored = transport.execute(new OkHttpClient(),
                    URI.create("http://localhost:" + server.getLocalPort() + "/start"))) {
                fail("DNS change accepted");
            } catch (IOException expected) {
                if (resolutions[0] != 2) throw new AssertionError("Failed before redirect", expected);
            }
            serving.get();
        } finally {
            executor.shutdownNow();
        }
    }

    private static void consumeRequest(Socket socket) throws IOException {
        socket.setSoTimeout(5000);
        BufferedReader input = new BufferedReader(new InputStreamReader(
                socket.getInputStream(), StandardCharsets.US_ASCII));
        String line;
        while ((line = input.readLine()) != null && !line.isEmpty()) { }
    }

    @Test public void fixtureRedirectCannotLeaveOriginOrLoop() throws Exception {
        for (String location : new String[] {"/start", "https://example.com/", "http://127.0.0.1:1/"}) {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try (ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
                Future<?> serving = executor.submit(() -> {
                    try (Socket socket = server.accept()) {
                        consumeRequest(socket);
                        socket.getOutputStream().write(("HTTP/1.1 302 Found\r\nLocation: " + location
                                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                    } catch (IOException e) { throw new RuntimeException(e); }
                });
                try (Response ignored = new CatalogHttpTransport().execute(new OkHttpClient(),
                        URI.create("http://127.0.0.1:" + server.getLocalPort() + "/start"))) {
                    fail(location);
                } catch (IOException expected) { }
                serving.get();
            } finally {
                executor.shutdownNow();
            }
        }
    }
}
