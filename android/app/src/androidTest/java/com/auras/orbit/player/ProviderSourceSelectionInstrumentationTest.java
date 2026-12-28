package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.auras.orbit.providers.ProviderLinkCandidate;
import com.auras.orbit.providers.ProviderLinkResult;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Verifies a provider source row remains bound to its exact Media3 URI and display identity. */
@RunWith(AndroidJUnit4.class)
public final class ProviderSourceSelectionInstrumentationTest {
    private static final long ACTIVITY_WAIT_MS = 15_000L;
    private static final long ITEM_WAIT_MS = 5_000L;
    private static final String TITLE = "Selected Feature Film";
    private static final String PROVIDER = "Northstar Provider";
    private static final String LOW_SOURCE_ID = "provider-source-0";

    @Test public void selectedProviderRowLoadsItsUriAndShowsProviderAndTitle() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        try (StalledHttpServer endpoint = new StalledHttpServer()) {
            String lowUri = endpoint.url("/low-mirror.mp4");
            String highUri = endpoint.url("/high-mirror.mp4");
            ProviderLinkCandidate low = new ProviderLinkCandidate("callback-low", "Low Mirror 720p",
                    "West CDN", lowUri, "", 720, "MP4", "", Collections.emptyMap());
            ProviderLinkCandidate high = new ProviderLinkCandidate("callback-high", "High Mirror 1080p",
                    "East CDN", highUri, "", 1080, "MP4", "", Collections.emptyMap());
            ProviderLinkResult links = new ProviderLinkResult(true, Arrays.asList(low, high),
                    Collections.emptyList(), "");
            PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(
                    "northstar-selected-film", "northstar-provider", TITLE, "MOVIE", "2025",
                    "Provider source selection fixture.", "");
            PlaybackRequest request = PlaybackRequest.fromProviderLinkResult(
                    "provider-source-selection-" + System.nanoTime(), media,
                    new PlaybackRequest.EpisodeMetadata("northstar-selected-film", "", -1, -1),
                    links, PROVIDER, 0L);

            Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                    OrbitPlayerActivity.class.getName(), null, false);
            Activity activity = null;
            try {
                target.startActivity(request.intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                activity = instrumentation.waitForMonitorWithTimeout(monitor, ACTIVITY_WAIT_MS);
                assertNotNull("Orbit Player opens for provider links", activity);
                assertTrue("the provider links open in Orbit Player", activity instanceof OrbitPlayerActivity);
                instrumentation.waitForIdleSync();
                final Activity player = activity;

                instrumentation.runOnMainSync(() -> {
                    PlaybackRequest.Source initiallyPlaying = (PlaybackRequest.Source) field(player,
                            "currentSource");
                    assertNotNull(initiallyPlaying);
                    assertEquals("the higher quality result is the initial source",
                            "provider-source-1", initiallyPlaying.id);
                    Button sourcesButton = (Button) field(player, "sourcesButton");
                    assertTrue("source chooser opens", sourcesButton.performClick());
                });
                instrumentation.waitForIdleSync();

                instrumentation.runOnMainSync(() -> {
                    RecyclerView rows = (RecyclerView) field(player, "providerSourceRows");
                    assertNotNull("source chooser has provider rows", rows);
                    View lowRow = rows.findViewWithTag(
                            OrbitPlayerActivity.providerSourceRowFocusTag(LOW_SOURCE_ID));
                    assertNotNull("the lower quality provider result is selectable", lowRow);
                    assertTrue("provider source row is rendered as a button", lowRow instanceof Button);
                    String visibleRowText = ((Button) lowRow).getText().toString();
                    assertTrue("provider identity is displayed in the visible source row",
                            visibleRowText.contains(PROVIDER));
                    assertTrue("provider link name is displayed in the visible source row",
                            visibleRowText.contains("Low Mirror"));
                    CharSequence rowDescription = lowRow.getContentDescription();
                    assertNotNull("provider source row has an accessibility label", rowDescription);
                    assertTrue("provider identity is displayed on the source row",
                            rowDescription.toString().contains(PROVIDER));
                    assertTrue("provider link name is displayed on the source row",
                            rowDescription.toString().contains("Low Mirror"));
                    assertTrue("provider source row selects the result", lowRow.performClick());

                    Dialog dialog = (Dialog) field(player, "sourcesDialog");
                    assertNotNull("source chooser remains open until Apply", dialog);
                    Button apply = findButtonWithText(dialog.getWindow().getDecorView(), "Apply & play");
                    assertNotNull("source chooser exposes Apply & play", apply);
                    assertTrue("selected provider source applies", apply.performClick());
                });

                assertTrue("selected source is installed into Media3", awaitCurrentMediaItem(
                        player, LOW_SOURCE_ID, lowUri));
                instrumentation.runOnMainSync(() -> {
                    PlaybackRequest.Source current = (PlaybackRequest.Source) field(player,
                            "currentSource");
                    assertEquals("selected provider source ID is retained", LOW_SOURCE_ID, current.id);
                    assertEquals("selected provider source URI is retained", lowUri, current.uri);
                    ExoPlayer engine = (ExoPlayer) field(player, "player");
                    MediaItem item = engine.getCurrentMediaItem();
                    assertNotNull("Media3 has a current provider item", item);
                    assertEquals("Media3 item ID matches the selected provider row",
                            LOW_SOURCE_ID, item.mediaId);
                    assertNotNull("Media3 item retains its URI", item.localConfiguration);
                    assertEquals("Media3 loads the exact selected provider URI", lowUri,
                            item.localConfiguration.uri.toString());
                    TextView title = (TextView) field(player, "titleView");
                    assertEquals("player title remains the selected media title", TITLE,
                            title.getText().toString());
                });
            } finally {
                instrumentation.removeMonitor(monitor);
                if (activity != null && !activity.isFinishing()) {
                    Activity closing = activity;
                    instrumentation.runOnMainSync(closing::finish);
                }
            }
        }
    }

    private static boolean awaitCurrentMediaItem(Activity activity, String mediaId, String uri) {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        long deadline = SystemClock.elapsedRealtime() + ITEM_WAIT_MS;
        do {
            final boolean[] matches = {false};
            instrumentation.runOnMainSync(() -> {
                ExoPlayer engine = (ExoPlayer) field(activity, "player");
                MediaItem item = engine == null ? null : engine.getCurrentMediaItem();
                matches[0] = item != null && item.localConfiguration != null
                        && mediaId.equals(item.mediaId)
                        && uri.equals(item.localConfiguration.uri.toString());
            });
            if (matches[0]) return true;
            SystemClock.sleep(20L);
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }

    private static Button findButtonWithText(View view, String expectedText) {
        if (view instanceof Button && expectedText.contentEquals(((Button) view).getText())) {
            return (Button) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                Button found = findButtonWithText(group.getChildAt(index), expectedText);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Object field(Activity activity, String name) {
        try {
            java.lang.reflect.Field field = OrbitPlayerActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(activity);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("player exposes its live " + name + " field", error);
        }
    }

    /** Accepts source requests without serving media so the test can inspect the loaded item. */
    private static final class StalledHttpServer implements Closeable {
        private final ServerSocket server;
        private final CopyOnWriteArrayList<Socket> clients = new CopyOnWriteArrayList<>();
        private final Thread worker;
        private volatile boolean closed;

        StalledHttpServer() throws IOException {
            server = new ServerSocket(0, 8, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
            worker = new Thread(this::accept, "orbit-provider-source-selection-fixture");
            worker.setDaemon(true);
            worker.start();
        }

        String url(String path) {
            return "http://127.0.0.1:" + server.getLocalPort() + path;
        }

        private void accept() {
            while (!closed) {
                try {
                    Socket client = server.accept();
                    clients.add(client);
                } catch (SocketException stopped) {
                    if (!closed) throw new AssertionError("provider fixture server stopped unexpectedly", stopped);
                    return;
                } catch (IOException failure) {
                    if (!closed) throw new AssertionError("provider fixture server failed", failure);
                    return;
                }
            }
        }

        @Override public void close() throws IOException {
            closed = true;
            server.close();
            for (Socket client : clients) client.close();
            try {
                worker.join(1_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
