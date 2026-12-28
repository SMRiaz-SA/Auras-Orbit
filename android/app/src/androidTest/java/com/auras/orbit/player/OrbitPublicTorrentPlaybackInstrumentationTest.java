package com.auras.orbit.player;

import static org.junit.Assert.*;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Bounded live-swarm check for the supplied public BTIH magnet. */
@RunWith(AndroidJUnit4.class)
public final class OrbitPublicTorrentPlaybackInstrumentationTest {
    private static final String MAGNET = "magnet:?xt=urn:btih:508749B5B6794FB5C38FF7DE55EA903B359709D9"
            + "&dn=Viewpoint+%282026%29+%5B720p%5D+%5BYTS.GG%5D"
            + "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"
            + "&tr=udp%3A%2F%2Ftracker.torrent.eu.org%3A451%2Fannounce"
            + "&tr=udp%3A%2F%2Ftracker.dler.org%3A6969%2Fannounce"
            + "&tr=udp%3A%2F%2Fopen.stealth.si%3A80%2Fannounce"
            + "&tr=https%3A%2F%2Ftracker.moeblog.cn%3A443%2Fannounce"
            + "&dk=x4AQT0wRfajRvFg4turj9Ey17wdPQFDaFEC9cKgeL1tPwuk0"
            + "&tr=https%3A%2F%2Ftracker.zhuqiy.com%3A443%2Fannounce";
    private static final int MAX_BYTES = 131072;

    @Test public void suppliedPublicMagnetStreamsBoundedBytes() throws Exception {
        int userId = android.os.Process.myUserHandle().hashCode();
        assertTrue("live torrent qualification must run in a disposable Android user", userId != 0);
        assertEquals("explicit disposable Android user ID required", String.valueOf(userId),
                InstrumentationRegistry.getArguments().getString("disposableUserId", ""));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        CountDownLatch ready = new CountDownLatch(1);
        OrbitTorrentEngine.Session[] session = new OrbitTorrentEngine.Session[1];
        String[] error = new String[1];
        OrbitTorrentEngine.playAfterConsent(context, MAGNET,
                callback -> callback.onDecision(true), new OrbitTorrentEngine.PlaybackCallback() {
                    public void onReady(OrbitTorrentEngine.Session value) {
                        session[0] = value;
                        ready.countDown();
                    }
                    public void onDenied() {
                        error[0] = "consent denied";
                        ready.countDown();
                    }
                    public void onError(String message) {
                        error[0] = message;
                        ready.countDown();
                    }
                });
        assertTrue("torrent playback callback timed out", ready.await(180, TimeUnit.SECONDS));
        assertNull("torrent engine error", error[0]);
        assertNotNull(session[0]);
        assertEquals("508749b5b6794fb5c38ff7de55ea903b359709d9", session[0].infoHash);
        assertTrue(OrbitTorrentEngine.isTrustedStreamRequest(session[0].streamUri,
                session[0].requestHeaders));
        HttpURLConnection connection = (HttpURLConnection) new URL(session[0].streamUri)
                .openConnection(Proxy.NO_PROXY);
        int status;
        int count = 0;
        try {
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(180000);
            connection.setRequestProperty("Range", "bytes=0-" + (MAX_BYTES - 1));
            for (Map.Entry<String, String> header : session[0].requestHeaders.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            status = connection.getResponseCode();
            assertEquals("range request must return Partial Content", 206, status);
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                while (count < MAX_BYTES) {
                    int read = input.read(buffer, 0, Math.min(buffer.length, MAX_BYTES - count));
                    if (read < 0) break;
                    count += read;
                }
            }
        } finally {
            connection.disconnect();
            OrbitTorrentEngine.release(context, session[0]);
        }
        assertEquals("range probe must return the complete requested byte window", MAX_BYTES, count);
        System.out.println("PUBLIC_TORRENT_PROBE hash=" + session[0].infoHash
                + " http=" + status + " bytes=" + count + " max=" + MAX_BYTES);
    }
}
