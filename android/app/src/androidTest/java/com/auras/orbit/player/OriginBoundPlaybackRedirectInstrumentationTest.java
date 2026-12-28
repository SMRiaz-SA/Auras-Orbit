package com.auras.orbit.player;

import android.net.Uri;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.auras.orbit.player.OrbitPlayerActivity.OriginBoundHttpDataSourceFactory;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.Dns;
import okhttp3.Interceptor;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Exercises the production Media3 data source and OkHttp policy against local endpoints. */
@RunWith(AndroidJUnit4.class)
public final class OriginBoundPlaybackRedirectInstrumentationTest {
    private static final byte[] BODY = "ok".getBytes(StandardCharsets.US_ASCII);

    @Test public void sameOriginHttpsRedirectRetainsProviderAndSourceHeaders() throws Exception {
        TlsIdentity identity = TlsIdentity.create();
        AtomicInteger providerCalls = new AtomicInteger();
        try (LocalEndpoint endpoint = LocalEndpoint.tls(identity.serverContext, 2,
                request -> request.path.equals("/start")
                        ? Response.redirect("/media") : Response.ok())) {
            OriginBoundHttpDataSourceFactory factory = factory(endpoint.url("/start"),
                    Collections.singletonMap("X-Provider-Token", "source-token"),
                    providerInterceptor(providerCalls), identity);
            HttpDataSource source = factory.createDataSource();
            try {
                assertBody(source, endpoint.url("/start"));
            } finally {
                source.close();
            }

            List<Request> requests = endpoint.awaitRequests();
            assertEquals(2, requests.size());
            assertEquals("source-token", requests.get(0).header("X-Provider-Token"));
            assertEquals("source-token", requests.get(1).header("X-Provider-Token"));
            assertEquals("hook-token", requests.get(0).header("X-Provider-Hook"));
            assertEquals("hook-token", requests.get(1).header("X-Provider-Hook"));
            assertEquals(2, providerCalls.get());
        }
    }

    @Test public void crossOriginHttpsRedirectStripsSourceHeadersAndSkipsProviderHook() throws Exception {
        TlsIdentity identity = TlsIdentity.create();
        AtomicInteger providerCalls = new AtomicInteger();
        try (LocalEndpoint target = LocalEndpoint.tls(identity.serverContext, 1,
                     request -> Response.ok());
             LocalEndpoint origin = LocalEndpoint.tls(identity.serverContext, 1,
                     request -> Response.redirect(target.url("/media")))) {
            OriginBoundHttpDataSourceFactory factory = factory(origin.url("/start"),
                    Collections.singletonMap("X-Provider-Token", "source-token"),
                    providerInterceptor(providerCalls), identity);
            HttpDataSource source = factory.createDataSource();
            try {
                assertBody(source, origin.url("/start"));
            } finally {
                source.close();
            }

            Request first = origin.awaitRequests().get(0);
            Request redirected = target.awaitRequests().get(0);
            assertEquals("source-token", first.header("X-Provider-Token"));
            assertEquals("hook-token", first.header("X-Provider-Hook"));
            assertEquals(null, redirected.header("X-Provider-Token"));
            assertEquals(null, redirected.header("X-Provider-Hook"));
            assertEquals(1, providerCalls.get());
        }
    }

    @Test public void crossOriginHttpRedirectIsRejectedBeforeTargetRequest() throws Exception {
        TlsIdentity identity = TlsIdentity.create();
        try (LocalEndpoint target = LocalEndpoint.http(1, request -> Response.ok());
             LocalEndpoint origin = LocalEndpoint.tls(identity.serverContext, 1,
                     request -> Response.redirect(target.url("/media")))) {
            OriginBoundHttpDataSourceFactory factory = factory(origin.url("/start"),
                    Collections.emptyMap(), null, identity);
            HttpDataSource source = factory.createDataSource();
            try {
                try {
                    source.open(dataSpec(origin.url("/start")));
                    fail("Cross-origin HTTP redirect must be rejected");
                } catch (IOException expected) { /* The target request count below is the security assertion. */ }
            } finally {
                source.close();
            }

            assertEquals(1, origin.awaitRequests().size());
            target.stopAccepting();
            assertEquals(0, target.acceptedRequests());
        }
    }

    @Test public void closingDataSourceCancelsAnInFlightLocalRequest() throws Exception {
        TlsIdentity identity = TlsIdentity.create();
        CountDownLatch requestReceived = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);
        try (LocalEndpoint endpoint = LocalEndpoint.tls(identity.serverContext, 1, request -> {
            requestReceived.countDown();
            try {
                releaseServer.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return Response.ok();
        })) {
            HttpDataSource source = factory(endpoint.url("/hold"),
                    Collections.emptyMap(), null, identity).createDataSource();
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<Long> opening = executor.submit(() -> source.open(dataSpec(endpoint.url("/hold"))));
                assertTrue(requestReceived.await(5, TimeUnit.SECONDS));
                source.close();
                try {
                    opening.get(5, TimeUnit.SECONDS);
                    fail("Closing the data source must cancel the request");
                } catch (java.util.concurrent.ExecutionException expected) {
                    assertNotNull(expected.getCause());
                }
            } finally {
                releaseServer.countDown();
                executor.shutdownNow();
            }
        }
    }

    private static OriginBoundHttpDataSourceFactory factory(String sourceUrl,
            Map<String, String> sourceHeaders, Interceptor providerInterceptor,
            TlsIdentity identity) {
        return factory(sourceUrl, sourceHeaders, providerInterceptor,
                identity.dns, identity.clientSocketFactory, identity.trustManager);
    }

    private static OriginBoundHttpDataSourceFactory factory(String sourceUrl,
            Map<String, String> sourceHeaders, Interceptor providerInterceptor,
            Dns dns, SSLSocketFactory sslSocketFactory, X509TrustManager trustManager) {
        return new OriginBoundHttpDataSourceFactory(sourceUrl, sourceHeaders, providerInterceptor,
                Collections.emptyMap(), Collections.emptySet(), dns, sslSocketFactory, trustManager);
    }

    private static Interceptor providerInterceptor(AtomicInteger calls) {
        return chain -> {
            calls.incrementAndGet();
            return chain.proceed(chain.request().newBuilder()
                    .header("X-Provider-Hook", "hook-token").build());
        };
    }

    private static void assertBody(HttpDataSource source, String url) throws IOException {
        long length = source.open(dataSpec(url));
        assertEquals(BODY.length, length);
        byte[] received = new byte[BODY.length];
        assertEquals(BODY.length, source.read(received, 0, received.length));
        assertEquals("ok", new String(received, StandardCharsets.US_ASCII));
    }

    private static DataSpec dataSpec(String url) {
        return new DataSpec.Builder().setUri(Uri.parse(url)).build();
    }

    private interface ResponseHandler {
        Response respond(Request request) throws Exception;
    }

    private static final class Request {
        final String path;
        final Map<String, String> headers;
        Request(String path, Map<String, String> headers) {
            this.path = path;
            this.headers = headers;
        }
        String header(String name) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) return entry.getValue();
            }
            return null;
        }
    }

    private static final class Response {
        final String location;
        private Response(String location) { this.location = location; }
        static Response redirect(String location) { return new Response(location); }
        static Response ok() { return new Response(null); }
    }

    private static final class LocalEndpoint implements AutoCloseable {
        final ServerSocket server;
        final ResponseHandler handler;
        final int expectedRequests;
        final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger accepted = new AtomicInteger();
        final AtomicInteger requestCount = new AtomicInteger();
        final CountDownLatch firstRequest = new CountDownLatch(1);
        final Thread worker;
        volatile Throwable failure;
        volatile boolean stopping;

        static LocalEndpoint tls(SSLContext serverContext, int expectedRequests,
                ResponseHandler handler) throws IOException {
            ServerSocket server = serverContext.getServerSocketFactory()
                    .createServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            return new LocalEndpoint(server, expectedRequests, handler);
        }

        static LocalEndpoint http(int expectedRequests, ResponseHandler handler) throws IOException {
            return new LocalEndpoint(new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")),
                    expectedRequests, handler);
        }

        private LocalEndpoint(ServerSocket server, int expectedRequests, ResponseHandler handler) {
            this.server = server;
            this.expectedRequests = expectedRequests;
            this.handler = handler;
            worker = new Thread(this::serve, "orbit-playback-redirect-fixture");
            worker.setDaemon(true);
            worker.start();
        }

        String url(String path) {
            return (server instanceof SSLServerSocket ? "https" : "http")
                    + "://localhost:" + server.getLocalPort() + path;
        }

        private void serve() {
            try {
                server.setSoTimeout(8000);
                while (!stopping && requestCount.get() < expectedRequests) {
                    try (Socket socket = server.accept()) {
                        accepted.incrementAndGet();
                        socket.setSoTimeout(8000);
                        if (socket instanceof SSLSocket) ((SSLSocket) socket).startHandshake();
                        Request request = readRequest(socket);
                        requests.add(request);
                        firstRequest.countDown();
                        requestCount.incrementAndGet();
                        Response response = handler.respond(request);
                        writeResponse(socket, response);
                    }
                }
            } catch (Throwable error) {
                if (!stopping) failure = error;
            }
        }

        List<Request> awaitRequests() throws Exception {
            worker.join(8000);
            assertFalse("endpoint did not finish its expected requests", worker.isAlive());
            if (failure != null) throw new AssertionError("local endpoint failed", failure);
            return new ArrayList<>(requests);
        }

        int acceptedRequests() { return accepted.get(); }

        void stopAccepting() throws Exception {
            stopping = true;
            server.close();
            worker.join(1000);
        }

        @Override public void close() throws Exception {
            stopAccepting();
        }

        private static Request readRequest(Socket socket) throws IOException {
            BufferedReader input = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.US_ASCII));
            String first = input.readLine();
            if (first == null) throw new IOException("Missing HTTP request line");
            String[] words = first.split(" ", 3);
            if (words.length < 2) throw new IOException("Malformed HTTP request line");
            LinkedHashMap<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = input.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) headers.put(line.substring(0, colon).trim(),
                        line.substring(colon + 1).trim());
            }
            return new Request(words[1], headers);
        }

        private static void writeResponse(Socket socket, Response response) throws IOException {
            if (response.location != null) {
                socket.getOutputStream().write(("HTTP/1.1 302 Found\r\nLocation: "
                        + response.location + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
            } else {
                socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: "
                        + BODY.length + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().write(BODY);
            }
            socket.getOutputStream().flush();
        }
    }

    private static final class TlsIdentity {
        final SSLContext serverContext;
        final SSLSocketFactory clientSocketFactory;
        final X509TrustManager trustManager;
        final Dns dns = hostname -> Collections.singletonList(
                InetAddress.getByName("127.0.0.1"));

        private TlsIdentity(SSLContext serverContext, SSLContext clientContext,
                X509TrustManager trustManager) {
            this.serverContext = serverContext;
            this.clientSocketFactory = clientContext.getSocketFactory();
            this.trustManager = trustManager;
        }

        static TlsIdentity create() throws Exception {
            char[] password = "orbit-redirect-fixture".toCharArray();
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            byte[] algorithm = seq(hex("06092a864886f70d01010b"), hex("0500"));
            byte[] name = seq(der(0x31, seq(hex("0603550403"),
                    der(0x0c, "localhost".getBytes(StandardCharsets.UTF_8)))));
            byte[] validity = seq(der(0x17, ascii("200101000000Z")), der(0x17, ascii("450101000000Z")));
            byte[] san = seq(hex("0603551d11"), der(0x04, seq(der(0x82, ascii("localhost")))));
            byte[] body = seq(der(0xa0, hex("020102")),
                    der(0x02, new BigInteger(128, new SecureRandom()).add(BigInteger.ONE).toByteArray()),
                    algorithm, name, validity, name, pair.getPublic().getEncoded(), der(0xa3, seq(san)));
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(pair.getPrivate());
            signer.update(body);
            byte[] signature = signer.sign();
            byte[] bits = new byte[signature.length + 1];
            System.arraycopy(signature, 0, bits, 1, signature.length);
            X509Certificate certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(seq(body, algorithm, der(0x03, bits))));
            certificate.verify(pair.getPublic());

            KeyStore serverKeys = KeyStore.getInstance(KeyStore.getDefaultType());
            serverKeys.load(null, null);
            serverKeys.setKeyEntry("fixture", pair.getPrivate(), password,
                    new java.security.cert.Certificate[] {certificate});
            KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(
                    KeyManagerFactory.getDefaultAlgorithm());
            keyManagers.init(serverKeys, password);
            SSLContext serverContext = SSLContext.getInstance("TLS");
            serverContext.init(keyManagers.getKeyManagers(), null, null);

            KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
            trustStore.load(null, null);
            trustStore.setCertificateEntry("fixture", certificate);
            TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trustStore);
            X509TrustManager trustManager = (X509TrustManager) trustManagers.getTrustManagers()[0];
            SSLContext clientContext = SSLContext.getInstance("TLS");
            clientContext.init(null, new X509TrustManager[] {trustManager}, null);
            return new TlsIdentity(serverContext, clientContext, trustManager);
        }

        private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
        private static byte[] hex(String value) {
            byte[] result = new byte[value.length() / 2];
            for (int index = 0; index < result.length; index++) {
                result[index] = (byte) Integer.parseInt(value.substring(index * 2, index * 2 + 2), 16);
            }
            return result;
        }
        private static byte[] seq(byte[]... values) { return der(0x30, join(values)); }
        private static byte[] join(byte[]... values) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            for (byte[] value : values) out.write(value, 0, value.length);
            return out.toByteArray();
        }
        private static byte[] der(int tag, byte[] value) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            out.write(tag);
            if (value.length < 128) out.write(value.length);
            else {
                int count = 0;
                for (int size = value.length; size > 0; size >>>= 8) count++;
                out.write(0x80 | count);
                for (int index = count - 1; index >= 0; index--) out.write(value.length >>> (8 * index));
            }
            out.write(value, 0, value.length);
            return out.toByteArray();
        }
    }
}
