package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.Socket;
import java.net.ServerSocket;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashMap;
import java.util.Enumeration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises packaged native listener authentication without contacting a swarm. */
@RunWith(AndroidJUnit4.class)
public final class OrbitTorrentServerSecurityInstrumentationTest {
    @Test
    public void nativeListenerRequiresTokenAndDoesNotExposeWildcardCors() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Method ensureServer = OrbitTorrentEngine.class.getDeclaredMethod("ensureServer", Context.class);
        ensureServer.setAccessible(true);
        Object server = ensureServer.invoke(null, context);
        File blocklist = new File(new File(context.getCacheDir(), "orbit-torrent-engine"), "blocklist");
        String policy = new String(Files.readAllBytes(blocklist.toPath()), StandardCharsets.UTF_8);
        assertEquals("native server startup must provision the exact versioned dual-stack policy",
                "# Auras Orbit peer exclusions v1\n"
                        + "0.0.0.0/8\n"
                        + "10.0.0.0/8\n"
                        + "100.64.0.0/10\n"
                        + "127.0.0.0/8\n"
                        + "169.254.0.0/16\n"
                        + "172.16.0.0/12\n"
                        + "192.0.0.0/29\n"
                        + "192.0.0.8/32\n"
                        + "192.0.0.11/32\n"
                        + "192.0.0.12/30\n"
                        + "192.0.0.16/28\n"
                        + "192.0.0.32/27\n"
                        + "192.0.0.64/26\n"
                        + "192.0.0.128/25\n"
                        + "192.0.2.0/24\n"
                        + "192.88.99.0/24\n"
                        + "192.168.0.0/16\n"
                        + "198.18.0.0/15\n"
                        + "198.51.100.0/24\n"
                        + "203.0.113.0/24\n"
                        + "224.0.0.0/4\n"
                        + "240.0.0.0/4\n"
                        + "::/128\n"
                        + "::1/128\n"
                        + "64:ff9b:1::/48\n"
                        + "100::/64\n"
                        + "100:0:0:1::/64\n"
                        + "2001::/23\n"
                        + "2001:db8::/32\n"
                        + "2002::/16\n"
                        + "3fff::/20\n"
                        + "5f00::/16\n"
                        + "fc00::/7\n"
                        + "fe80::/10\n"
                        + "fec0::/10\n"
                        + "ff00::/8\n",
                policy);
        String baseUrl = (String) field(server, "baseUrl");
        String token = (String) field(server, "token");
        URL endpoint = new URL(baseUrl + "/echo");
        assertEquals("127.0.0.1", endpoint.getHost());
        assertTrue("native port must be valid", endpoint.getPort() >= 1024 && endpoint.getPort() <= 65535);
        assertTrue("native token must have expected format", token.matches("[0-9a-f]{64}"));

        checkResponse(endpoint, token, "GET", true);
        checkResponse(endpoint, (String) null, "GET", false);
        checkResponse(endpoint, "invalid-token", "GET", false);
        checkResponse(endpoint, (String) null, "OPTIONS", false);
        String managementBody = "{\"action\":\"register\",\"hash\":\""
                + "0123456789abcdef0123456789abcdef01234567"
                + "\",\"index\":0,\"capability\":\""
                + "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\"}";
        assertEquals("session management must reject a missing process token",
                HttpURLConnection.HTTP_UNAUTHORIZED,
                postSessionAction(new URL(baseUrl + "/orbit/session"), null, managementBody));
        assertEquals("session management must reject an incorrect process token",
                HttpURLConnection.HTTP_UNAUTHORIZED,
                postSessionAction(new URL(baseUrl + "/orbit/session"), "invalid-token", managementBody));

        File staged = null;
        CallbackState callbackState = new CallbackState();
        CountDownLatch callbackFinished = new CountDownLatch(1);
        try {
            staged = File.createTempFile("orbit-auth-fixture-", ".torrent",
                    TorrentLibraryStore.stagedDirectory(context));
            Files.write(staged.toPath(), privateSingleFileTorrent());
            OrbitTorrentEngine.playSourceAfterConsent(context, staged.toURI().toString(),
                    decision -> decision.onDecision(true), new OrbitTorrentEngine.PlaybackCallback() {
                        @Override
                        public void onReady(OrbitTorrentEngine.Session session) {
                            boolean release;
                            synchronized (callbackState) {
                                release = callbackState.closed;
                                if (!release) callbackState.session = session;
                                callbackFinished.countDown();
                            }
                            if (release) OrbitTorrentEngine.release(context, session);
                        }

                        @Override
                        public void onDenied() {
                            synchronized (callbackState) {
                                callbackState.error = "consent denied";
                                callbackFinished.countDown();
                            }
                        }

                        @Override
                        public void onError(String safeMessage) {
                            synchronized (callbackState) {
                                callbackState.error = safeMessage;
                                callbackFinished.countDown();
                            }
                        }
                    });

            assertTrue("torrent playback callback timed out",
                    callbackFinished.await(90, TimeUnit.SECONDS));
            OrbitTorrentEngine.Session session;
            synchronized (callbackState) {
                assertTrue("private torrent did not register", callbackState.error == null);
                session = callbackState.session;
            }
            assertTrue("registered session is required", session != null);
            assertTrue("playback session must carry the native token",
                    token.equals(session.requestHeaders.get(OrbitTorrentEngine.TORRENT_AUTH_HEADER)));
            assertTrue("playback session must carry a random native stream capability",
                    session.requestHeaders.get(OrbitTorrentEngine.SESSION_AUTH_HEADER)
                            .matches("[0-9a-f]{64}"));
            assertTrue("registered stream capability must be trusted while active",
                    OrbitTorrentEngine.isTrustedStreamRequest(session.streamUri, session.requestHeaders));
            assertFalse("invalid token must not be trusted while session is active",
                    OrbitTorrentEngine.isTrustedStreamRequest(session.streamUri,
                            Collections.singletonMap(OrbitTorrentEngine.TORRENT_AUTH_HEADER,
                                    "invalid-token")));
            assertTrue("session stream must contain its registered torrent identity",
                    session.streamUri.contains("?link=" + session.infoHash + "&index="
                            + session.fileIndex + "&play"));
            String wrongHash = (session.infoHash.startsWith("0") ? "1" : "0")
                    + session.infoHash.substring(1);
            String wrongHashUri = session.streamUri.replace(
                    "?link=" + session.infoHash + "&index=",
                    "?link=" + wrongHash + "&index=");
            assertFalse("capability must not authorize a different torrent hash",
                    OrbitTorrentEngine.isTrustedStreamRequest(wrongHashUri, session.requestHeaders));
            checkResponse(new URL(wrongHashUri), session.requestHeaders, "HEAD", false);
            int wrongIndex = session.fileIndex == 0 ? 1 : 0;
            String wrongIndexUri = session.streamUri.replace("&index=" + session.fileIndex + "&play",
                    "&index=" + wrongIndex + "&play");
            assertFalse("capability must not authorize a different file index",
                    OrbitTorrentEngine.isTrustedStreamRequest(wrongIndexUri, session.requestHeaders));
            checkResponse(new URL(wrongIndexUri), session.requestHeaders, "HEAD", false);
            String sessionToken = session.requestHeaders.get(OrbitTorrentEngine.TORRENT_AUTH_HEADER);

            URL statEndpoint = new URL(statUriFor(session.streamUri));
            checkResponse(statEndpoint, session.requestHeaders, "GET", true);
            checkResponse(new URL(session.streamUri), session.requestHeaders, "HEAD", true);
            Map<String, String> missingProcessToken = new HashMap<>(session.requestHeaders);
            missingProcessToken.remove(OrbitTorrentEngine.TORRENT_AUTH_HEADER);
            checkResponse(new URL(session.streamUri), missingProcessToken, "GET", false);
            Map<String, String> wrongProcessToken = new HashMap<>(session.requestHeaders);
            wrongProcessToken.put(OrbitTorrentEngine.TORRENT_AUTH_HEADER, "invalid-token");
            checkResponse(new URL(session.streamUri), wrongProcessToken, "GET", false);
            checkResponse(new URL(session.streamUri),
                    Collections.singletonMap(OrbitTorrentEngine.TORRENT_AUTH_HEADER, sessionToken),
                    "GET", false);
            Map<String, String> invalidCapability = new HashMap<>(session.requestHeaders);
            invalidCapability.put(OrbitTorrentEngine.SESSION_AUTH_HEADER, "invalid-token");
            checkResponse(new URL(session.streamUri), invalidCapability, "GET", false);
            assertTrue("TorrServer did not accept a torrent cleanup request",
                    requestTorrentRemoval(server, session.infoHash));
            assertEquals("Orbit TorrServer exposes no read-only torrent lookup",
                    HttpURLConnection.HTTP_BAD_REQUEST,
                    postTorrentAction(new URL(baseUrl + "/torrents"), token, "get", session.infoHash));
        } finally {
            OrbitTorrentEngine.Session session;
            synchronized (callbackState) {
                callbackState.closed = true;
                session = callbackState.session;
                callbackState.session = null;
            }
            try {
                if (session != null) OrbitTorrentEngine.release(context, session);
                if (staged != null) {
                    assertTrue("session release did not remove staged torrent before cleanup timeout",
                            awaitStagedFileRemoval(staged));
                }
                if (session != null) {
                    assertFalse("released stream capability must no longer be trusted",
                            OrbitTorrentEngine.isTrustedStreamRequest(session.streamUri,
                                    session.requestHeaders));
                    checkResponse(new URL(session.streamUri), session.requestHeaders, "GET", false);
                    checkResponse(new URL(statUriFor(session.streamUri)),
                            session.requestHeaders, "GET", false);
                }
            } finally {
                if (staged != null) Files.deleteIfExists(staged.toPath());
            }
        }
        assertNoNonLoopbackIpv4Listener(endpoint.getPort());
    }

    @Test
    public void trackerValidationRejectsPrivateAndReservedAddressLiterals() throws Exception {
        Method validator = OrbitTorrentEngine.class.getDeclaredMethod("isSafeTrackerUri", String.class);
        validator.setAccessible(true);
        assertFalse("loopback tracker literal must be rejected",
                (Boolean) validator.invoke(null, "http://127.0.0.1:8080/announce"));
        assertFalse("private IPv4 tracker literal must be rejected",
                (Boolean) validator.invoke(null, "udp://10.1.2.3:6969/announce"));
        assertFalse("link-local tracker literal must be rejected",
                (Boolean) validator.invoke(null, "https://169.254.169.254/announce"));
        assertFalse("private IPv6 tracker literal must be rejected",
                (Boolean) validator.invoke(null, "udp://[fd00::1]:6969/announce"));
        assertTrue("public tracker IP literal remains supported",
                (Boolean) validator.invoke(null, "http://8.8.8.8:8080/announce"));
        assertFalse("192.0.0.0/29 must be rejected",
                (Boolean) validator.invoke(null, "http://192.0.0.7/announce"));
        assertFalse("192.0.0.8 must be rejected",
                (Boolean) validator.invoke(null, "http://192.0.0.8/announce"));
        assertFalse("192.0.0.170/31 must be rejected",
                (Boolean) validator.invoke(null, "http://192.0.0.170/announce"));
        assertTrue("globally reachable 192.0.0.9 must remain usable",
                (Boolean) validator.invoke(null, "http://192.0.0.9/announce"));
        assertTrue("globally reachable 192.0.0.10 must remain usable",
                (Boolean) validator.invoke(null, "http://192.0.0.10/announce"));
        assertFalse("192.0.0.11 must be rejected",
                (Boolean) validator.invoke(null, "http://192.0.0.11/announce"));
        assertFalse("192.0.0.169 must be rejected",
                (Boolean) validator.invoke(null, "http://192.0.0.169/announce"));
        assertFalse("192.0.0.172 must be rejected",
                (Boolean) validator.invoke(null, "http://192.0.0.172/announce"));
        assertFalse("192.0.0.255 must be rejected",
                (Boolean) validator.invoke(null, "http://192.0.0.255/announce"));
        assertFalse("100:0:0:1::/64 must be rejected",
                (Boolean) validator.invoke(null, "http://[100:0:0:1::1]/announce"));
        assertFalse("3fff::/20 must be rejected",
                (Boolean) validator.invoke(null, "http://[3fff::1]/announce"));
        assertTrue("address after the 3fff::/20 special-use range must remain usable",
                (Boolean) validator.invoke(null, "http://[3fff:1000::1]/announce"));
        assertFalse("5f00::/16 must be rejected",
                (Boolean) validator.invoke(null, "http://[5f00::1]/announce"));
        assertFalse("IETF special-use 2001 range must remain blocked",
                (Boolean) validator.invoke(null, "http://[2001:2::1]/announce"));
        assertTrue("global 2001:1 allocation exceptions must remain usable",
                (Boolean) validator.invoke(null, "http://[2001:1::1]/announce"));
        assertTrue("global 2001:3 allocation must remain usable",
                (Boolean) validator.invoke(null, "http://[2001:3::1]/announce"));
        assertTrue("global 2001:4:112 allocation must remain usable",
                (Boolean) validator.invoke(null, "http://[2001:4:112::1]/announce"));
        assertTrue("global 2001:20 allocation must remain usable",
                (Boolean) validator.invoke(null, "http://[2001:20::1]/announce"));
        assertTrue("global 2001:30 allocation must remain usable",
                (Boolean) validator.invoke(null, "http://[2001:30::1]/announce"));
        assertFalse("IPv4-mapped private tracker literal must be rejected",
                (Boolean) validator.invoke(null, "http://[::ffff:127.0.0.1]/announce"));
        assertTrue("IPv4-mapped public tracker literal must remain usable",
                (Boolean) validator.invoke(null, "http://[::ffff:8.8.8.8]/announce"));
        assertTrue("public tracker hostname remains supported and is checked after native DNS resolution",
                (Boolean) validator.invoke(null, "https://tracker.example.org/announce"));
    }

    @Test
    public void shellHandoffSwitchAndCloseReleaseOnlyItsSameTorrentSession() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File staged = File.createTempFile("orbit-shared-session-", ".torrent",
                TorrentLibraryStore.stagedDirectory(context));
        Files.write(staged.toPath(), privateSingleFileTorrent());
        OrbitTorrentEngine.Session first = null;
        OrbitTorrentEngine.Session second = null;
        try {
            first = startPrivateSession(context, staged);
            second = startPrivateSession(context, staged);
            assertEquals("both playback sessions must refer to the same torrent",
                    first.infoHash, second.infoHash);
            assertFalse("playback sessions need independent capabilities",
                    first.requestHeaders.get(OrbitTorrentEngine.SESSION_AUTH_HEADER).equals(
                            second.requestHeaders.get(OrbitTorrentEngine.SESSION_AUTH_HEADER)));
            assertTrue("first same-hash session must be active",
                    OrbitTorrentEngine.isTrustedStreamRequest(first.streamUri, first.requestHeaders));
            assertTrue("second same-hash session must be active",
                    OrbitTorrentEngine.isTrustedStreamRequest(second.streamUri, second.requestHeaders));

            assertFalse("ambiguous hash-only release must be refused",
                    OrbitTorrentEngine.releaseByInfoHash(context, first.infoHash));
            awaitEngineWorkerIdle();
            assertTrue("ambiguous hash-only release must preserve the first live session",
                    OrbitTorrentEngine.isTrustedStreamRequest(first.streamUri, first.requestHeaders));
            assertTrue("ambiguous hash-only release must preserve the second live session",
                    OrbitTorrentEngine.isTrustedStreamRequest(second.streamUri, second.requestHeaders));

            PlaybackRequest.Source shellHandoff = new PlaybackRequest.Source("shell-handoff",
                    "Torrent stream", first.streamUri, "video/mp4", first.requestHeaders,
                    Collections.emptyList(), Collections.emptyList());
            Map<String, String> untrustedHeaders = new HashMap<>(first.requestHeaders);
            untrustedHeaders.put(OrbitTorrentEngine.TORRENT_AUTH_HEADER, "invalid-token");
            PlaybackRequest.Source untrustedHandoff = new PlaybackRequest.Source("untrusted-handoff",
                    "Torrent stream", first.streamUri, "video/mp4", untrustedHeaders,
                    Collections.emptyList(), Collections.emptyList());
            assertEquals("Orbit-shaped handoff with a wrong process token must be untrusted",
                    OrbitTorrentEngine.StreamSessionRelease.UNTRUSTED_ORBIT_STREAM,
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            context, untrustedHandoff.uri, untrustedHandoff.headers));
            Map<String, String> malformedCapabilityHeaders = new HashMap<>(first.requestHeaders);
            malformedCapabilityHeaders.put(OrbitTorrentEngine.SESSION_AUTH_HEADER, "invalid");
            PlaybackRequest.Source malformedCapabilityHandoff = new PlaybackRequest.Source(
                    "malformed-capability-handoff", "Torrent stream", first.streamUri, "video/mp4",
                    malformedCapabilityHeaders, Collections.emptyList(), Collections.emptyList());
            assertEquals("Orbit-shaped handoff with a malformed capability must be untrusted",
                    OrbitTorrentEngine.StreamSessionRelease.UNTRUSTED_ORBIT_STREAM,
                    OrbitTorrentEngine.releaseTrustedStreamSource(context,
                            malformedCapabilityHandoff.uri, malformedCapabilityHandoff.headers));
            Map<String, String> missingCapabilityHeaders = new HashMap<>(first.requestHeaders);
            missingCapabilityHeaders.remove(OrbitTorrentEngine.SESSION_AUTH_HEADER);
            PlaybackRequest.Source missingCapabilityHandoff = new PlaybackRequest.Source(
                    "missing-capability-handoff", "Torrent stream", first.streamUri, "video/mp4",
                    missingCapabilityHeaders, Collections.emptyList(), Collections.emptyList());
            assertEquals("Orbit-shaped handoff without a capability must be untrusted",
                    OrbitTorrentEngine.StreamSessionRelease.UNTRUSTED_ORBIT_STREAM,
                    OrbitTorrentEngine.releaseTrustedStreamSource(context,
                            missingCapabilityHandoff.uri, missingCapabilityHandoff.headers));
            String wrongIndexUri = first.streamUri.replace("&index=" + first.fileIndex + "&play",
                    "&index=" + (first.fileIndex == 0 ? 1 : 0) + "&play");
            PlaybackRequest.Source wrongIndexHandoff = new PlaybackRequest.Source("wrong-index-handoff",
                    "Torrent stream", wrongIndexUri, "video/mp4", first.requestHeaders,
                    Collections.emptyList(), Collections.emptyList());
            assertEquals("handoff release must not reuse a capability for another file index",
                    OrbitTorrentEngine.StreamSessionRelease.UNTRUSTED_ORBIT_STREAM,
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            context, wrongIndexHandoff.uri, wrongIndexHandoff.headers));
            String wrongHash = (first.infoHash.startsWith("0") ? "1" : "0")
                    + first.infoHash.substring(1);
            String wrongHashUri = first.streamUri.replace(
                    "?link=" + first.infoHash + "&index=",
                    "?link=" + wrongHash + "&index=");
            PlaybackRequest.Source wrongHashHandoff = new PlaybackRequest.Source("wrong-hash-handoff",
                    "Torrent stream", wrongHashUri, "video/mp4", first.requestHeaders,
                    Collections.emptyList(), Collections.emptyList());
            assertEquals("handoff release must not reuse a capability for another torrent",
                    OrbitTorrentEngine.StreamSessionRelease.UNTRUSTED_ORBIT_STREAM,
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            context, wrongHashHandoff.uri, wrongHashHandoff.headers));
            assertTrue("rejected handoff must preserve its source session",
                    OrbitTorrentEngine.isTrustedStreamRequest(first.streamUri, first.requestHeaders));
            assertEquals("trusted shell handoff must schedule release of its own capability",
                    OrbitTorrentEngine.StreamSessionRelease.SCHEDULED,
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            context, shellHandoff.uri, shellHandoff.headers));
            // The first release models switching away; the retained immutable handoff source
            // is then presented again during close, where it must not fall back to the hash.
            awaitEngineWorkerIdle();
            assertEquals("repeat handoff release must be idempotent",
                    OrbitTorrentEngine.StreamSessionRelease.ALREADY_INACTIVE,
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            context, shellHandoff.uri, shellHandoff.headers));
            awaitEngineWorkerIdle();
            assertFalse("shell handoff must revoke only its own session",
                    OrbitTorrentEngine.isTrustedStreamRequest(first.streamUri, first.requestHeaders));
            assertTrue("shell handoff must preserve the other same-hash session",
                    OrbitTorrentEngine.isTrustedStreamRequest(second.streamUri, second.requestHeaders));

            Map<String, String> badProcessToken = new HashMap<>(second.requestHeaders);
            badProcessToken.put(OrbitTorrentEngine.TORRENT_AUTH_HEADER, "invalid-token");
            PlaybackRequest.Source untrustedSoloHandoff = new PlaybackRequest.Source(
                    "untrusted-solo-handoff", "Torrent stream", second.streamUri, "video/mp4",
                    badProcessToken, Collections.emptyList(), Collections.emptyList());
            assertEquals("bad credentials on an Orbit URI must block stable-id fallback",
                    OrbitTorrentEngine.StreamSessionRelease.UNTRUSTED_ORBIT_STREAM,
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            context, untrustedSoloHandoff.uri, untrustedSoloHandoff.headers));
            assertTrue("untrusted Orbit handoff must not release the lone active session",
                    OrbitTorrentEngine.isTrustedStreamRequest(second.streamUri, second.requestHeaders));

            PlaybackRequest.Source nonOrbitSource = new PlaybackRequest.Source("ordinary-source",
                    "HTTPS source", "https://media.example.invalid/video.mp4", "video/mp4",
                    Collections.emptyMap(), Collections.emptyList(), Collections.emptyList());
            assertEquals("genuinely non-Orbit source must remain eligible for legacy fallback",
                    OrbitTorrentEngine.StreamSessionRelease.NOT_ORBIT_STREAM,
                    OrbitTorrentEngine.releaseTrustedStreamSource(
                            context, nonOrbitSource.uri, nonOrbitSource.headers));
            assertTrue("legacy hash fallback should release the sole remaining session",
                    OrbitTorrentEngine.releaseByInfoHash(context, second.infoHash));
            awaitEngineWorkerIdle();
            assertFalse("legacy fallback for a non-Orbit source must revoke the remaining session",
                    OrbitTorrentEngine.isTrustedStreamRequest(second.streamUri, second.requestHeaders));
            assertTrue("staged torrent must be removed after its last session releases",
                    awaitStagedFileRemoval(staged));
        } finally {
            if (first != null) OrbitTorrentEngine.release(context, first);
            if (second != null) OrbitTorrentEngine.release(context, second);
            awaitEngineWorkerIdle();
            Files.deleteIfExists(staged.toPath());
        }
    }

    @Test
    public void cleanupWaitsForSameHashStartReservationBeforeRemovingTorrent() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String infoHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String capability = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        AtomicInteger requests = new AtomicInteger();
        ServerSocket listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        AtomicBoolean stopping = new AtomicBoolean();
        Thread acceptor = new Thread(() -> {
            while (!stopping.get()) {
                try (Socket socket = listener.accept()) {
                    requests.incrementAndGet();
                    BufferedReader input = new BufferedReader(new InputStreamReader(
                            socket.getInputStream(), StandardCharsets.US_ASCII));
                    String line;
                    while ((line = input.readLine()) != null && !line.isEmpty()) { }
                    OutputStream output = socket.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    output.flush();
                } catch (java.io.IOException closed) {
                    if (!stopping.get()) throw new AssertionError(closed);
                }
            }
        }, "orbit-cleanup-gate-test");
        acceptor.setDaemon(true);

        Field serverField = OrbitTorrentEngine.class.getDeclaredField("server");
        serverField.setAccessible(true);
        Object previousServer = serverField.get(null);
        Class<?> serverType = Class.forName(OrbitTorrentEngine.class.getName() + "$Server");
        java.lang.reflect.Constructor<?> serverConstructor = serverType.getDeclaredConstructor(
                String.class, String.class);
        serverConstructor.setAccessible(true);
        Object fakeServer = serverConstructor.newInstance(
                "http://127.0.0.1:" + listener.getLocalPort(),
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc");
        serverField.set(null, fakeServer);

        Field capabilitiesField = OrbitTorrentEngine.class.getDeclaredField("ACTIVE_SESSION_CAPABILITIES");
        Field sessionsField = OrbitTorrentEngine.class.getDeclaredField("ACTIVE_SESSIONS");
        Field removalsField = OrbitTorrentEngine.class.getDeclaredField("PENDING_TORRENT_REMOVALS");
        capabilitiesField.setAccessible(true);
        sessionsField.setAccessible(true);
        removalsField.setAccessible(true);
        @SuppressWarnings("unchecked") Map<String, Map<String, Integer>> activeCapabilities =
                (Map<String, Map<String, Integer>>) capabilitiesField.get(null);
        @SuppressWarnings("unchecked") Map<String, Integer> activeSessions =
                (Map<String, Integer>) sessionsField.get(null);
        @SuppressWarnings("unchecked") Map<String, Object> pendingRemovals =
                (Map<String, Object>) removalsField.get(null);
        Object sessionLock = staticField(OrbitTorrentEngine.class, "SESSION_LOCK");

        Method acquireGate = OrbitTorrentEngine.class.getDeclaredMethod(
                "acquireTorrentOperationGate", String.class);
        acquireGate.setAccessible(true);
        Object startReservation = acquireGate.invoke(null, infoHash);
        Method releaseGate = OrbitTorrentEngine.class.getDeclaredMethod(
                "releaseTorrentOperationGate", String.class, startReservation.getClass());
        releaseGate.setAccessible(true);
        Method queueRemoval = OrbitTorrentEngine.class.getDeclaredMethod(
                "queueTorrentRemoval", Context.class, serverType, String.class, int.class);
        queueRemoval.setAccessible(true);
        acceptor.start();
        try {
            queueRemoval.invoke(null, context, fakeServer, infoHash, 0);
            Map<String, Integer> owner = new HashMap<>();
            owner.put(capability, 0);
            synchronized (sessionLock) {
                activeCapabilities.put(infoHash, owner);
                activeSessions.put(infoHash, 1);
            }
            releaseGate.invoke(null, infoHash, startReservation);
            startReservation = null;
            awaitEngineWorkerIdle();
            assertEquals("cleanup must not call native removal after a same-hash start reserves ownership",
                    0, requests.get());
            assertFalse("removal reservation should retire after active playback wins",
                    pendingRemovals.containsKey(infoHash));
        } finally {
            if (startReservation != null) releaseGate.invoke(null, infoHash, startReservation);
            synchronized (sessionLock) {
                activeCapabilities.remove(infoHash);
                activeSessions.remove(infoHash);
                pendingRemovals.remove(infoHash);
            }
            serverField.set(null, previousServer);
            stopping.set(true);
            listener.close();
            acceptor.join(3000);
        }
    }

    @Test
    public void transientNativeRevocationFailureRetainsFileAndEventuallyDeniesStreamAndStat()
            throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String infoHash = "dddddddddddddddddddddddddddddddddddddddd";
        String capability = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee";
        String token = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";
        File staged = File.createTempFile("orbit-revoke-retry-", ".torrent",
                TorrentLibraryStore.stagedDirectory(context));
        Files.write(staged.toPath(), privateSingleFileTorrent());
        TorrentLibraryStore.retainForPlayback(context, staged);

        RetryingSessionServer nativeFixture = new RetryingSessionServer(token, capability);
        nativeFixture.start();
        Class<?> serverType = Class.forName(OrbitTorrentEngine.class.getName() + "$Server");
        java.lang.reflect.Constructor<?> serverConstructor = serverType.getDeclaredConstructor(
                String.class, String.class);
        serverConstructor.setAccessible(true);
        Object fakeServer = serverConstructor.newInstance(nativeFixture.baseUrl(), token);
        Field ready = serverType.getDeclaredField("ready");
        ready.setAccessible(true);
        ready.setBoolean(fakeServer, true);
        Field serverField = OrbitTorrentEngine.class.getDeclaredField("server");
        serverField.setAccessible(true);
        Object previousServer = serverField.get(null);
        serverField.set(null, fakeServer);

        String streamUri = nativeFixture.baseUrl() + "/stream/fixture.mp4?link=" + infoHash
                + "&index=0&play";
        Class<?> sessionType = Class.forName(OrbitTorrentEngine.class.getName() + "$Session");
        java.lang.reflect.Constructor<?> sessionConstructor = sessionType.getDeclaredConstructor(
                String.class, String.class, String.class, String.class, String.class, int.class);
        sessionConstructor.setAccessible(true);
        OrbitTorrentEngine.Session session = (OrbitTorrentEngine.Session) sessionConstructor.newInstance(
                streamUri, token, capability, infoHash, "fixture.mp4", 0);

        Field capabilitiesField = OrbitTorrentEngine.class.getDeclaredField("ACTIVE_SESSION_CAPABILITIES");
        Field sessionsField = OrbitTorrentEngine.class.getDeclaredField("ACTIVE_SESSIONS");
        Field filesField = OrbitTorrentEngine.class.getDeclaredField("ACTIVE_SESSION_FILE_BY_CAPABILITY");
        Field pendingField = OrbitTorrentEngine.class.getDeclaredField("PENDING_SESSION_CLEANUPS");
        capabilitiesField.setAccessible(true);
        sessionsField.setAccessible(true);
        filesField.setAccessible(true);
        pendingField.setAccessible(true);
        @SuppressWarnings("unchecked") Map<String, Map<String, Integer>> activeCapabilities =
                (Map<String, Map<String, Integer>>) capabilitiesField.get(null);
        @SuppressWarnings("unchecked") Map<String, Integer> activeSessions =
                (Map<String, Integer>) sessionsField.get(null);
        @SuppressWarnings("unchecked") Map<String, File> activeFiles =
                (Map<String, File>) filesField.get(null);
        @SuppressWarnings("unchecked") Map<String, Object> pendingCleanups =
                (Map<String, Object>) pendingField.get(null);
        Object sessionLock = staticField(OrbitTorrentEngine.class, "SESSION_LOCK");
        try {
            synchronized (sessionLock) {
                Map<String, Integer> owned = new HashMap<>();
                owned.put(capability, 0);
                activeCapabilities.put(infoHash, owned);
                activeSessions.put(infoHash, 1);
                activeFiles.put(capability, staged);
            }
            assertTrue("test session should begin as a trusted source",
                    OrbitTorrentEngine.isTrustedStreamRequest(streamUri, session.requestHeaders));
            assertTrue("session release should immediately revoke Java-side trust",
                    OrbitTorrentEngine.release(context, session));
            assertFalse("local authorization must stop before native retry completes",
                    OrbitTorrentEngine.isTrustedStreamRequest(streamUri, session.requestHeaders));

            assertTrue("native fixture did not receive the first transient failure",
                    nativeFixture.firstRevocation.await(5, TimeUnit.SECONDS));
            assertTrue("staged metainfo must remain retained while native revocation is uncertain",
                    staged.exists());
            checkResponse(new URL(streamUri), session.requestHeaders, "HEAD", true);
            checkResponse(new URL(statUriFor(streamUri)), session.requestHeaders, "GET", true);

            assertTrue("native capability was not revoked on retry",
                    nativeFixture.revocationSucceeded.await(10, TimeUnit.SECONDS));
            assertTrue("stale direct stream route must deny after retry succeeds",
                    awaitResponseRejected(new URL(streamUri), session.requestHeaders, "HEAD"));
            assertTrue("stale stat route must deny after retry succeeds",
                    awaitResponseRejected(new URL(statUriFor(streamUri)), session.requestHeaders, "GET"));
            assertTrue("staged metainfo was not released after native denial",
                    awaitStagedFileRemoval(staged));
        } finally {
            synchronized (sessionLock) {
                activeCapabilities.remove(infoHash);
                activeSessions.remove(infoHash);
                activeFiles.remove(capability);
                pendingCleanups.remove(capability);
            }
            TorrentLibraryStore.releaseRetain(staged);
            Files.deleteIfExists(staged.toPath());
            serverField.set(null, previousServer);
            nativeFixture.close();
        }
    }

    @Test
    public void releaseDuringQueuedReadyCallbackRevokesCapabilityAndStagedFile() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Method ensureServer = OrbitTorrentEngine.class.getDeclaredMethod("ensureServer", Context.class);
        ensureServer.setAccessible(true);
        Object server = ensureServer.invoke(null, context);
        String baseUrl = (String) field(server, "baseUrl");
        String serverToken = (String) field(server, "token");
        File staged = File.createTempFile("orbit-race-fixture-", ".torrent",
                TorrentLibraryStore.stagedDirectory(context));
        Files.write(staged.toPath(), privateSingleFileTorrent());
        String infoHash = TorrentLibraryStore.readValidatedInfoHash(staged);
        String streamUri = baseUrl + "/stream/fixture.mp4?link=" + infoHash + "&index=0&play";
        CallbackState callbackState = new CallbackState();
        CountDownLatch mainBlocked = new CountDownLatch(1);
        CountDownLatch releaseMain = new CountDownLatch(1);
        CountDownLatch callbackFinished = new CountDownLatch(1);
        Handler main = new Handler(Looper.getMainLooper());
        try {
            OrbitTorrentEngine.playSourceAfterConsent(context, staged.toURI().toString(), consent -> {
                // Queue the barrier before consent starts worker setup so onReady cannot run yet.
                main.post(() -> {
                    mainBlocked.countDown();
                    try {
                        releaseMain.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
                consent.onDecision(true);
            }, new OrbitTorrentEngine.PlaybackCallback() {
                @Override public void onReady(OrbitTorrentEngine.Session session) {
                    boolean release;
                    synchronized (callbackState) {
                        release = callbackState.closed;
                        callbackState.deliveredSession = session;
                        if (!release) callbackState.session = session;
                    }
                    if (release) OrbitTorrentEngine.release(context, session);
                    callbackFinished.countDown();
                }

                @Override public void onDenied() {
                    synchronized (callbackState) { callbackState.error = "consent denied"; }
                    callbackFinished.countDown();
                }

                @Override public void onError(String safeMessage) {
                    synchronized (callbackState) { callbackState.error = safeMessage; }
                    callbackFinished.countDown();
                }
            });

            assertTrue("main callback was not held", mainBlocked.await(5, TimeUnit.SECONDS));
            String sessionCapability = awaitSessionCapability(infoHash);
            assertNotNull("worker did not register the pending session", sessionCapability);
            Map<String, String> requestHeaders = sessionHeaders(serverToken, sessionCapability);
            assertTrue("registered capability must authorize its stream before close",
                    OrbitTorrentEngine.isTrustedStreamRequest(streamUri, requestHeaders));

            synchronized (callbackState) { callbackState.closed = true; }
            OrbitTorrentEngine.releaseByInfoHash(context, infoHash);
            assertTrue("release did not revoke the queued callback capability",
                    awaitCapabilityRevocation(streamUri, requestHeaders));
            assertTrue("native stream capability was not revoked",
                    awaitResponseRejected(new URL(streamUri), requestHeaders, "HEAD"));
            assertTrue("native stat capability was not revoked",
                    awaitResponseRejected(new URL(statUriFor(streamUri)), requestHeaders, "GET"));

            releaseMain.countDown();
            assertTrue("queued callback did not finish", callbackFinished.await(10, TimeUnit.SECONDS));
            assertTrue("callback was delivered after close", callbackState.deliveredSession != null);
            assertTrue("stale callback must not retain a live player session", callbackState.session == null);
            assertTrue("callback failed", callbackState.error == null);
            assertTrue("staged source remained retained after queued callback release",
                    awaitStagedFileRemoval(staged));
            assertFalse("queued callback resurrected stream authorization",
                    OrbitTorrentEngine.isTrustedStreamRequest(streamUri, requestHeaders));
        } finally {
            synchronized (callbackState) { callbackState.closed = true; }
            releaseMain.countDown();
            OrbitTorrentEngine.releaseByInfoHash(context, infoHash);
            callbackFinished.await(10, TimeUnit.SECONDS);
            OrbitTorrentEngine.Session delivered;
            synchronized (callbackState) {
                delivered = callbackState.deliveredSession;
            }
            if (delivered != null) OrbitTorrentEngine.release(context, delivered);
            awaitStagedFileRemoval(staged);
            Files.deleteIfExists(staged.toPath());
        }
    }

    private static final class CallbackState {
        OrbitTorrentEngine.Session session;
        OrbitTorrentEngine.Session deliveredSession;
        String error;
        boolean closed;
    }

    private static Map<String, String> sessionHeaders(String serverToken, String capability) {
        Map<String, String> headers = new HashMap<>();
        headers.put(OrbitTorrentEngine.TORRENT_AUTH_HEADER, serverToken);
        headers.put(OrbitTorrentEngine.SESSION_AUTH_HEADER, capability);
        return headers;
    }

    @SuppressWarnings("unchecked")
    private static String awaitSessionCapability(String infoHash) throws Exception {
        Object lock = staticField(OrbitTorrentEngine.class, "SESSION_LOCK");
        Map<String, Map<String, Integer>> capabilities = (Map<String, Map<String, Integer>>) staticField(
                OrbitTorrentEngine.class, "ACTIVE_SESSION_CAPABILITIES");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            synchronized (lock) {
                Map<String, Integer> active = capabilities.get(infoHash);
                if (active != null && !active.isEmpty()) return active.keySet().iterator().next();
            }
            TimeUnit.MILLISECONDS.sleep(25);
        }
        return null;
    }

    private static OrbitTorrentEngine.Session startPrivateSession(Context context, File staged)
            throws Exception {
        CountDownLatch completed = new CountDownLatch(1);
        final OrbitTorrentEngine.Session[] session = new OrbitTorrentEngine.Session[1];
        final String[] error = new String[1];
        OrbitTorrentEngine.playSourceAfterConsent(context, staged.toURI().toString(),
                consent -> consent.onDecision(true), new OrbitTorrentEngine.PlaybackCallback() {
                    @Override public void onReady(OrbitTorrentEngine.Session ready) {
                        session[0] = ready;
                        completed.countDown();
                    }
                    @Override public void onDenied() {
                        error[0] = "consent denied";
                        completed.countDown();
                    }
                    @Override public void onError(String safeMessage) {
                        error[0] = safeMessage;
                        completed.countDown();
                    }
                });
        assertTrue("same-torrent session callback timed out", completed.await(90, TimeUnit.SECONDS));
        assertTrue("same-torrent session failed to start", error[0] == null && session[0] != null);
        return session[0];
    }

    private static void awaitEngineWorkerIdle() throws Exception {
        ExecutorService worker = (ExecutorService) staticField(OrbitTorrentEngine.class, "WORKER");
        Future<?> barrier = worker.submit(() -> { });
        barrier.get(15, TimeUnit.SECONDS);
    }

    private static int postSessionAction(URL endpoint, String token, String body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection(Proxy.NO_PROXY);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            connection.setRequestMethod("POST");
            if (token != null) connection.setRequestProperty(OrbitTorrentEngine.TORRENT_AUTH_HEADER, token);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setDoOutput(true);
            byte[] encoded = body.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(encoded.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(encoded);
            }
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }

    private static boolean awaitCapabilityRevocation(String streamUri, Map<String, String> headers)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (!OrbitTorrentEngine.isTrustedStreamRequest(streamUri, headers)) return true;
            TimeUnit.MILLISECONDS.sleep(25);
        }
        return false;
    }

    private static boolean awaitResponseRejected(URL endpoint, Map<String, String> headers,
            String method) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection(Proxy.NO_PROXY);
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(1000);
                connection.setReadTimeout(1000);
                connection.setRequestMethod(method);
                for (Map.Entry<String, String> header : headers.entrySet()) {
                    connection.setRequestProperty(header.getKey(), header.getValue());
                }
                int status = connection.getResponseCode();
                if (status == 401 || status == 403) return true;
            } catch (java.io.IOException ignored) {
                // Retry while the player worker completes its loopback revocation request.
            } finally {
                connection.disconnect();
            }
            TimeUnit.MILLISECONDS.sleep(25);
        }
        return false;
    }

    private static byte[] privateSingleFileTorrent() throws Exception {
        byte[] payload = new byte[16 * 1024];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i % 251);
        byte[] pieceHash = MessageDigest.getInstance("SHA-1").digest(payload);
        ByteArrayOutputStream metainfo = new ByteArrayOutputStream();
        metainfo.write(("d4:infod6:lengthi16384e4:name11:fixture.mp4"
                + "12:piece lengthi16384e6:pieces20:").getBytes(StandardCharsets.US_ASCII));
        metainfo.write(pieceHash);
        metainfo.write("7:privatei1eee".getBytes(StandardCharsets.US_ASCII));
        return metainfo.toByteArray();
    }

    private static String statUriFor(String streamUri) {
        if (!streamUri.endsWith("&play")) {
            throw new AssertionError("registered stream URI must use play mode");
        }
        return streamUri.substring(0, streamUri.length() - "&play".length()) + "&stat";
    }

    private static boolean awaitStagedFileRemoval(File staged) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (staged.exists() && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(50);
        }
        return !staged.exists();
    }

    private static boolean requestTorrentRemoval(Object server, String infoHash) throws Exception {
        Method removeTorrent = OrbitTorrentEngine.class.getDeclaredMethod(
                "removeTorrent", server.getClass(), String.class);
        removeTorrent.setAccessible(true);
        return (Boolean) removeTorrent.invoke(null, server, infoHash);
    }

    private static int postTorrentAction(URL endpoint, String token, String action, String infoHash)
            throws Exception {
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection(Proxy.NO_PROXY);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty(OrbitTorrentEngine.TORRENT_AUTH_HEADER, token);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setDoOutput(true);
            byte[] body = ("{\"action\":\"" + action + "\",\"hash\":\"" + infoHash + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }

    private static Object field(Object instance, String name) throws Exception {
        Field field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    private static Object staticField(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static void checkResponse(URL endpoint, String token, String method, boolean authorized)
            throws Exception {
        Map<String, String> headers = token == null ? Collections.emptyMap()
                : Collections.singletonMap(OrbitTorrentEngine.TORRENT_AUTH_HEADER, token);
        checkResponse(endpoint, headers, method, authorized);
    }

    private static void checkResponse(URL endpoint, Map<String, String> headers,
            String method, boolean authorized) throws Exception {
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
            for (Map.Entry<String, String> header : headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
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

    private static final class RetryingSessionServer implements AutoCloseable {
        final String token;
        final String capability;
        final ServerSocket listener;
        final CountDownLatch firstRevocation = new CountDownLatch(1);
        final CountDownLatch revocationSucceeded = new CountDownLatch(1);
        final AtomicInteger revokeCount = new AtomicInteger();
        volatile boolean capabilityActive = true;
        volatile boolean stopping;
        Thread worker;

        RetryingSessionServer(String token, String capability) throws Exception {
            this.token = token;
            this.capability = capability;
            listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        }

        String baseUrl() {
            return "http://127.0.0.1:" + listener.getLocalPort();
        }

        void start() {
            worker = new Thread(() -> {
                while (!stopping) {
                    try (Socket socket = listener.accept()) {
                        serve(socket);
                    } catch (java.io.IOException closed) {
                        if (!stopping) throw new AssertionError(closed);
                    }
                }
            }, "orbit-session-revocation-fixture");
            worker.setDaemon(true);
            worker.start();
        }

        private void serve(Socket socket) throws java.io.IOException {
            InputStream input = new BufferedInputStream(socket.getInputStream());
            String requestLine = readLine(input);
            if (requestLine == null) return;
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                int delimiter = line.indexOf(':');
                if (delimiter > 0) {
                    headers.put(line.substring(0, delimiter).trim().toLowerCase(java.util.Locale.ROOT),
                            line.substring(delimiter + 1).trim());
                }
            }
            int length = 0;
            try { length = Integer.parseInt(headers.getOrDefault("content-length", "0")); }
            catch (NumberFormatException ignored) { }
            for (int index = 0; index < length; index++) {
                if (input.read() == -1) return;
            }

            String[] requestParts = requestLine.split(" ", 3);
            String path = requestParts.length > 1 ? requestParts[1] : "/";
            String processToken = headers.get(OrbitTorrentEngine.TORRENT_AUTH_HEADER.toLowerCase(
                    java.util.Locale.ROOT));
            String sessionToken = headers.get(OrbitTorrentEngine.SESSION_AUTH_HEADER.toLowerCase(
                    java.util.Locale.ROOT));
            int status = HttpURLConnection.HTTP_UNAUTHORIZED;
            if (path.startsWith("/orbit/session") && token.equals(processToken)) {
                int call = revokeCount.incrementAndGet();
                if (call == 1) {
                    firstRevocation.countDown();
                    status = HttpURLConnection.HTTP_UNAVAILABLE;
                } else {
                    capabilityActive = false;
                    revocationSucceeded.countDown();
                    status = HttpURLConnection.HTTP_OK;
                }
            } else if (path.startsWith("/stream/") && token.equals(processToken)
                    && capability.equals(sessionToken) && capabilityActive) {
                status = HttpURLConnection.HTTP_OK;
            } else if (path.startsWith("/torrents") && token.equals(processToken)) {
                status = HttpURLConnection.HTTP_OK;
            }
            String statusText = status == HttpURLConnection.HTTP_OK ? "OK"
                    : status == HttpURLConnection.HTTP_UNAVAILABLE ? "Service Unavailable" : "Unauthorized";
            OutputStream output = socket.getOutputStream();
            output.write(("HTTP/1.1 " + status + " " + statusText
                    + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            output.flush();
        }

        private static String readLine(InputStream input) throws java.io.IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            boolean sawData = false;
            int value;
            while ((value = input.read()) != -1) {
                if (value == '\n') break;
                if (value != '\r') bytes.write(value);
                sawData = true;
            }
            if (!sawData && value == -1) return null;
            return new String(bytes.toByteArray(), StandardCharsets.US_ASCII);
        }

        @Override public void close() throws Exception {
            stopping = true;
            listener.close();
            if (worker != null) worker.join(3000);
        }
    }
}
