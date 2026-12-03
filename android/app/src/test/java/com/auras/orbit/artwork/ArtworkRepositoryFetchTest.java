package com.auras.orbit.artwork;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded artwork transport stays on the candidate origin and supports cancellation. */
public final class ArtworkRepositoryFetchTest {
    private static final long FETCH_TIMEOUT_MS = 3_000L;
    private static final int MAX_ARTWORK_BYTES = 6 * 1024 * 1024;

    @Test
    public void fetchAllowsOnlySameOriginRedirects() throws Exception {
        byte[] imageBytes = new byte[] {1, 2, 3, 4};
        try (TestServer server = new TestServer(2, requestPath -> {
            if ("/redirect".equals(requestPath)) {
                return new Response(302, "image/jpeg", new byte[0], "/image");
            }
            return new Response(200, "image/jpeg", imageBytes, null);
        })) {
            ArtworkRepository.Candidate candidate = providerCandidate(server.url("/redirect"));
            assertArrayEquals(imageBytes, ArtworkRepository.fetch(candidate, FETCH_TIMEOUT_MS, null));
        }

        try (TestServer destination = new TestServer(1, requestPath ->
                new Response(200, "image/jpeg", new byte[] {9}, null));
             TestServer origin = new TestServer(1, requestPath ->
                     new Response(302, "image/jpeg", new byte[0], destination.url("/image")))) {
            ArtworkRepository.Candidate candidate = providerCandidate(origin.url("/redirect"));
            assertNull(ArtworkRepository.fetch(candidate, FETCH_TIMEOUT_MS, null));
            assertEquals(0, destination.requestCount());
        }
    }

    @Test
    public void fetchPreservesPosterMimeFallbackAndRejectsNonImageEpisodeStills()
            throws Exception {
        byte[] mislabeledBytes = new byte[] {1, 2, 3};
        try (TestServer server = new TestServer(1, requestPath ->
                new Response(200, "text/html", mislabeledBytes, null))) {
            assertArrayEquals(mislabeledBytes, ArtworkRepository.fetch(
                    providerCandidate(server.url("/html")),
                    FETCH_TIMEOUT_MS, null));
        }

        try (TestServer server = new TestServer(1, requestPath ->
                new Response(200, "text/html", mislabeledBytes, null))) {
            assertNull(ArtworkRepository.fetch(providerCandidate(server.url("/episode-html"),
                    ArtworkRepository.Role.EPISODE_STILL), FETCH_TIMEOUT_MS, null));
        }

        try (TestServer server = new TestServer(1, requestPath ->
                new Response(200, "image/jpeg", new byte[0], null,
                        MAX_ARTWORK_BYTES + 1))) {
            assertNull(ArtworkRepository.fetch(providerCandidate(server.url("/large")),
                    FETCH_TIMEOUT_MS, null));
        }
    }

    @Test
    public void fetchCancellationStopsBeforeOpeningAConnection() throws Exception {
        try (TestServer server = new TestServer(1, requestPath ->
                new Response(200, "image/jpeg", new byte[] {1}, null))) {
            AtomicInteger openedConnections = new AtomicInteger();
            ArtworkRepository.FetchObserver cancelled = new ArtworkRepository.FetchObserver() {
                @Override public boolean isCancelled() { return true; }
                @Override public void onConnectionOpened(HttpURLConnection connection) {
                    openedConnections.incrementAndGet();
                }
                @Override public void onConnectionClosed(HttpURLConnection connection) { }
            };

            assertNull(ArtworkRepository.fetch(providerCandidate(server.url("/cancel")),
                    FETCH_TIMEOUT_MS, cancelled));
            assertEquals(0, openedConnections.get());
            assertEquals(0, server.requestCount());
        }
    }

    @Test
    public void fetchCancellationDisconnectsAnActiveBodyRead() throws Exception {
        BlockingBodyServer server = new BlockingBodyServer();
        AtomicReference<HttpURLConnection> activeConnection = new AtomicReference<>();
        AtomicBoolean cancelled = new AtomicBoolean();
        CountDownLatch connectionClosed = new CountDownLatch(1);
        CountDownLatch bodyReadStarted = new CountDownLatch(1);
        ArtworkRepository.FetchObserver observer = new ArtworkRepository.FetchObserver() {
            @Override public boolean isCancelled() { return cancelled.get(); }
            @Override public void onConnectionOpened(HttpURLConnection connection) {
                activeConnection.set(connection);
            }
            @Override public void onResponseBodyReadStarted() {
                bodyReadStarted.countDown();
            }
            @Override public void onConnectionClosed(HttpURLConnection connection) {
                activeConnection.compareAndSet(connection, null);
                connectionClosed.countDown();
            }
        };
        FutureTask<byte[]> fetch = new FutureTask<>(() -> ArtworkRepository.fetch(
                providerCandidate(server.url(), ArtworkRepository.Role.EPISODE_STILL),
                FETCH_TIMEOUT_MS, observer));
        Thread fetchThread = new Thread(fetch, "artwork-fetch-cancel-test");
        fetchThread.setDaemon(true);
        fetchThread.start();
        try {
            assertTrue(server.awaitHeaders(2, TimeUnit.SECONDS));
            assertTrue(bodyReadStarted.await(2, TimeUnit.SECONDS));
            assertNotNull(activeConnection.get());
            assertFalse(fetch.isDone());

            cancelled.set(true);
            activeConnection.get().disconnect();

            assertNull(fetch.get(2, TimeUnit.SECONDS));
            assertTrue(connectionClosed.await(2, TimeUnit.SECONDS));
        } finally {
            server.releaseBody();
            HttpURLConnection active = activeConnection.get();
            if (active != null) active.disconnect();
            server.close();
            fetchThread.interrupt();
        }
    }

    private static ArtworkRepository.Candidate providerCandidate(String url) {
        return providerCandidate(url, ArtworkRepository.Role.POSTER);
    }

    private static ArtworkRepository.Candidate providerCandidate(String url,
            ArtworkRepository.Role role) {
        return ArtworkRepository.Candidate.provider(role, "transport-fixture", url, url, null);
    }

    private interface ResponseFactory {
        Response forPath(String path);
    }

    private static final class Response {
        final int status;
        final String contentType;
        final byte[] body;
        final String location;
        final int declaredLength;

        Response(int status, String contentType, byte[] body, String location) {
            this(status, contentType, body, location, body.length);
        }

        Response(int status, String contentType, byte[] body, String location,
                int declaredLength) {
            this.status = status;
            this.contentType = contentType;
            this.body = body;
            this.location = location;
            this.declaredLength = declaredLength;
        }
    }

    private static final class TestServer implements AutoCloseable {
        private final ServerSocket socket;
        private final AtomicInteger requests = new AtomicInteger();
        private final Thread worker;

        TestServer(int maxRequests, ResponseFactory responses) throws IOException {
            socket = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            worker = new Thread(() -> {
                for (int index = 0; index < maxRequests; index++) {
                    try (Socket client = socket.accept()) {
                        String path = readRequestPath(client);
                        requests.incrementAndGet();
                        writeResponse(client, responses.forPath(path));
                    } catch (IOException stopped) {
                        return;
                    }
                }
            }, "artwork-repository-test-server");
            worker.setDaemon(true);
            worker.start();
        }

        String url(String path) {
            return "http://127.0.0.1:" + socket.getLocalPort() + path;
        }

        int requestCount() { return requests.get(); }

        @Override public void close() throws IOException {
            socket.close();
        }

        private static String readRequestPath(Socket socket) throws IOException {
            BufferedReader input = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.US_ASCII));
            String requestLine = input.readLine();
            if (requestLine == null) throw new IOException("Missing request line.");
            String[] requestParts = requestLine.split(" ", 3);
            String line;
            while ((line = input.readLine()) != null && !line.isEmpty()) { }
            return requestParts.length > 1 ? requestParts[1] : "";
        }

        private static void writeResponse(Socket socket, Response response) throws IOException {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            output.write(("HTTP/1.1 " + response.status + " " + reasonPhrase(response.status)
                    + "\r\nContent-Type: " + response.contentType
                    + "\r\nContent-Length: " + response.declaredLength
                    + "\r\nConnection: close\r\n").getBytes(StandardCharsets.US_ASCII));
            if (response.location != null) {
                output.write(("Location: " + response.location + "\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
            }
            output.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            output.write(response.body);
            socket.getOutputStream().write(output.toByteArray());
            socket.getOutputStream().flush();
        }

        private static String reasonPhrase(int status) {
            if (status == 200) return "OK";
            if (status == 302) return "Found";
            return "Test";
        }
    }

    private static final class BlockingBodyServer implements AutoCloseable {
        private final ServerSocket socket;
        private final CountDownLatch headersSent = new CountDownLatch(1);
        private final CountDownLatch bodyReleased = new CountDownLatch(1);
        private final Thread worker;

        BlockingBodyServer() throws IOException {
            socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            worker = new Thread(this::serve, "artwork-blocking-body-test-server");
            worker.setDaemon(true);
            worker.start();
        }

        String url() { return "http://127.0.0.1:" + socket.getLocalPort() + "/episode.jpg"; }

        boolean awaitHeaders(long timeout, TimeUnit unit) throws InterruptedException {
            return headersSent.await(timeout, unit);
        }

        void releaseBody() { bodyReleased.countDown(); }

        private void serve() {
            try (Socket client = socket.accept()) {
                TestServer.readRequestPath(client);
                OutputStream output = client.getOutputStream();
                output.write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\n"
                        + "Content-Length: 4\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                output.flush();
                headersSent.countDown();
                bodyReleased.await(5, TimeUnit.SECONDS);
                output.write(new byte[] {1, 2, 3, 4});
                output.flush();
            } catch (Exception disconnectedOrStopped) {
                // Cancellation intentionally closes the client's active body read.
            } finally {
                headersSent.countDown();
            }
        }

        @Override public void close() throws IOException {
            releaseBody();
            socket.close();
            try {
                worker.join(1_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
