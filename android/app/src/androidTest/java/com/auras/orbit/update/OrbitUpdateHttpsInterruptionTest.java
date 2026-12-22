package com.auras.orbit.update;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.Certificate;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.net.ssl.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Real TLS and installer-session interruption. Trust is limited to this test connection. */
@RunWith(AndroidJUnit4.class)
public final class OrbitUpdateHttpsInterruptionTest {
    @Test public void interruptedTlsTransferAbandonsRealSession() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.auras.orbit.meta", target.getPackageName());
        char[] password = "orbit-fixture".toCharArray();
        OrbitTestTlsIdentity identity = OrbitTestTlsIdentity.create(password);
        KeyStore keys = identity.keys;
        KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, password);
        SSLContext serverTls = SSLContext.getInstance("TLS");
        serverTls.init(km.getKeyManagers(), null, null);
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        trust.setCertificateEntry("fixture", identity.certificate);
        TrustManagerFactory tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(trust);
        SSLContext clientTls = SSLContext.getInstance("TLS");
        clientTls.init(null, tm.getTrustManagers(), null);

        String name = "orbit_tls_fixture_" + UUID.randomUUID();
        SharedPreferences prefs = target.getSharedPreferences(name, Context.MODE_PRIVATE);
        Context fixture = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String key, int mode) {
                if (!"orbit_app_update".equals(key)) throw new AssertionError(key);
                return prefs;
            }
        };
        byte[] data = new byte[2 * 1024 * 1024];
        StringBuilder encoded = new StringBuilder("sha256:");
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data))
            encoded.append(String.format(Locale.ROOT, "%02x", b & 255));
        CountDownLatch received = new CountDownLatch(1);
        AtomicLong transferred = new AtomicLong();
        AtomicReference<Throwable> serverFailure = new AtomicReference<>();
        try (SSLServerSocket server = (SSLServerSocket) serverTls.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(15000);
            Thread thread = new Thread(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    socket.setSoTimeout(15000);
                    socket.startHandshake();
                    BufferedReader request = new BufferedReader(new InputStreamReader(socket.getInputStream(), "US-ASCII"));
                    String line;
                    while ((line = request.readLine()) != null && !line.isEmpty()) { }
                    OutputStream out = socket.getOutputStream();
                    out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + data.length
                            + "\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
                    out.write(data, 0, 65536);
                    out.flush();
                    if (!received.await(10, TimeUnit.SECONDS)) throw new IOException("Client did not receive data");
                } catch (Throwable e) { serverFailure.set(e); }
            }, "orbit-test-tls-server");
            thread.start();
            assertTrue(OrbitUpdateState.begin(fixture, 100000035L, "fixture"));
            URL url = new URL("https://localhost:" + server.getLocalPort() + "/fixture.apk");
            HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
            connection.setSSLSocketFactory(clientTls.getSocketFactory());
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(15000);
            OrbitAppUpdater.Update update = new OrbitAppUpdater.Update("fixture", "fixture", 100000035L,
                    "", "fixture.apk", url.toString(), encoded.toString(), data.length, "");
            Exception failure = null;
            try {
                OrbitAppUpdater.installFromConnection(fixture, update, OrbitAppUpdater.Digest.parse(encoded.toString()),
                        connection, (n, total) -> { transferred.set(n); received.countDown(); });
                fail("Interrupted TLS transfer must not commit");
            } catch (IOException expected) { failure = expected; }
            finally { OrbitUpdateState.workerFinished(fixture, failure); }
            thread.join(16000);
            assertFalse("server finished", thread.isAlive());
            assertNull(serverFailure.get());
            assertNotNull(failure);
            assertTrue("partial TLS body received", transferred.get() > 0 && transferred.get() < data.length);
            assertEquals("failed", prefs.getString("phase", ""));
            int session = prefs.getInt("session", -1);
            assertTrue("real session created", session >= 0);
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (target.getPackageManager().getPackageInstaller().getSessionInfo(session) != null
                    && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25);
            assertNull("session abandoned", target.getPackageManager().getPackageInstaller().getSessionInfo(session));
        } finally {
            OrbitUpdateState.workerFinished(fixture, new IOException("fixture cleanup"));
            OrbitUpdateState.reconcile(fixture);
            target.deleteSharedPreferences(name);
        }
    }
}

