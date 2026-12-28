package com.auras.orbit.extensions;

import static org.junit.Assert.*;
import android.net.Uri;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@OptIn(markerClass = UnstableApi.class)
public final class IsolatedPlaybackCapabilityTest {
    private static final String ROOT = "https://media.example.org/movie.mp4";

    @Test public void requestsAreOriginBoundAndRevocable() throws Exception {
        AtomicBoolean current = new AtomicBoolean(true);
        AtomicReference<Request> sent = new AtomicReference<>();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            sent.set(chain.request());
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(ResponseBody.create(
                            MediaType.parse("video/mp4"), new byte[] {1, 2, 3})).build();
        }).build();
        IsolatedPlaybackCapability authority = new IsolatedPlaybackCapability(ROOT, "profile",
                Collections.singleton("https://media.example.org"), current::get, client);
        assertTrue(authority.belongsTo("profile"));
        assertFalse(authority.belongsTo("other"));
        DataSource source = authority.dataSourceFactory().createDataSource();
        try {
            source.open(new DataSpec.Builder().setUri(Uri.parse("https://other.example.org/key")).build());
            fail("Unapproved segment or key must be denied");
        } catch (IOException expected) { assertNull(sent.get()); }
        source.close();
        assertEquals(3, source.open(new DataSpec.Builder().setUri(Uri.parse(ROOT)).build()));
        assertNull(sent.get().header("Cookie"));
        assertNull(sent.get().header("Authorization"));
        current.set(false);
        try {
            source.read(new byte[8], 0, 8);
            fail("Revoked authority must stop streaming");
        } catch (IOException expected) { }
        source.close();
    }

    @Test public void redirectsAndIncorrectRangesAreRejected() throws Exception {
        for (int code : new int[] {302, 206}) {
            OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain ->
                    new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(code).message("fixture").header("Location", "https://other.example.org/")
                            .header("Content-Range", "bytes 0-2/3")
                            .body(ResponseBody.create(MediaType.parse("video/mp4"), new byte[] {1, 2, 3}))
                            .build()).build();
            IsolatedPlaybackCapability authority = new IsolatedPlaybackCapability(ROOT, "profile",
                    Collections.singleton("https://media.example.org"), () -> true, client);
            DataSource source = authority.dataSourceFactory().createDataSource();
            try {
                source.open(new DataSpec.Builder().setUri(Uri.parse(ROOT)).setPosition(1).build());
                fail("Unexpected response accepted");
            } catch (IOException expected) { }
            finally { source.close(); }
        }
    }

    @Test public void subtitlesRequireIssuedTokenAndBoundedExactOriginTransport() throws Exception {
        String token = "https://orbit-isolated.invalid/subtitle/one";
        String track = "https://media.example.org/subtitle.vtt";
        AtomicBoolean current = new AtomicBoolean(true);
        AtomicReference<Request> sent = new AtomicReference<>();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            sent.set(chain.request());
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(ResponseBody.create(MediaType.parse("text/vtt"),
                            new byte[2 * 1024 * 1024 + 1])).build();
        }).build();
        IsolatedPlaybackCapability authority = new IsolatedPlaybackCapability(ROOT, "profile",
                Collections.singleton("https://media.example.org"), current::get, client,
                Collections.singletonMap(token, track));
        assertEquals(track, authority.subtitleUri(token));
        try {
            authority.subtitleUri("https://orbit-isolated.invalid/subtitle/unknown");
            fail("Unissued subtitle token");
        } catch (IllegalStateException expected) { }
        DataSource source = authority.subtitleDataSourceFactory().createDataSource();
        try {
            source.open(new DataSpec.Builder().setUri(Uri.parse(ROOT)).build());
            fail("A media URL is not a subtitle authority");
        } catch (IOException expected) { assertNull(sent.get()); }
        source.close();
        try {
            source.open(new DataSpec.Builder().setUri(Uri.parse(track)).build());
            fail("Oversized subtitle");
        } catch (IOException expected) { assertEquals(track, sent.get().url().toString()); }
        finally { source.close(); }
        current.set(false);
        try {
            authority.subtitleUri(token);
            fail("Revoked subtitle authority");
        } catch (IllegalStateException expected) { }
    }
}
