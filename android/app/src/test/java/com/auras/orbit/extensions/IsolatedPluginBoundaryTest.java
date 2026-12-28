package com.auras.orbit.extensions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class IsolatedPluginBoundaryTest {
    @Test public void isolatedDescriptorAdvertisesMediatedPlaybackWithoutDownloads() {
        com.auras.orbit.providers.ProviderDescriptor descriptor =
                IsolatedMediaProvider.isolatedDescriptor("fixture", "Fixture", false);
        assertTrue(descriptor.titleSearch);
        assertTrue(descriptor.details);
        assertTrue(descriptor.playback);
        assertTrue(descriptor.links);
        assertFalse(descriptor.downloads);
    }

    @Test public void isolatedHomeDescriptorDoesNotAdvertiseQuickSearchOrDownloads() {
        com.auras.orbit.providers.ProviderDescriptor descriptor =
                IsolatedMediaProvider.isolatedDescriptor("fixture", "Fixture", true);
        assertTrue(descriptor.homeFeed);
        assertFalse(descriptor.quickSearch);
        assertFalse(descriptor.downloads);
    }
    @Test public void exactHttpsOriginOnlyNoImplicitSubdomainOrCredentials() {
        Set<String> grants = IsolatedHttpsCapability.normalizeOrigins(Collections.singleton("https://example.org"));
        assertTrue(IsolatedHttpsCapability.permits(grants, "https://example.org/resource"));
        assertFalse(IsolatedHttpsCapability.permits(grants, "https://sub.example.org/resource"));
        assertFalse(IsolatedHttpsCapability.permits(grants, "https://example.org.evil.org/resource"));
        assertFalse(IsolatedHttpsCapability.permits(grants, "http://example.org/resource"));
        assertFalse(IsolatedHttpsCapability.permits(grants, "https://example.org:8443/resource"));
        assertFalse(IsolatedHttpsCapability.permits(grants, "https://user:secret@example.org/resource"));
        assertFalse(IsolatedHttpsCapability.permits(Collections.emptySet(), "https://example.org/resource"));
    }

    @Test public void extensionlessHlsRetainsManifestMimeHint() {
        String mime = IsolatedMediaProvider.playbackMimeType("M3U8");
        assertEquals("application/x-mpegurl",
                com.auras.orbit.providers.ProviderMediaTypeMapper.mimeType("M3U8", mime));
        assertEquals("application/x-mpegurl",
                com.auras.orbit.providers.ProviderMediaTypeMapper.mimeType("", mime));
        assertEquals("video/mp4", IsolatedMediaProvider.playbackMimeType("VIDEO"));
    }

    @Test public void archiveReaderRejectsExpansionBeyondBudget() throws Exception {
        assertArrayEquals(new byte[]{1,2}, IsolatedPluginService.readBounded(
                new ByteArrayInputStream(new byte[]{1,2}), 2));
        try {
            IsolatedPluginService.readBounded(new ByteArrayInputStream(new byte[]{1,2,3}), 2);
            fail("Expanded bytes exceed budget");
        } catch (IOException expected) { }
    }

    @Test public void workerResultIsReprojectedWithoutExecutableOrCredentialFields() throws Exception {
        JSONObject result = IsolatedPluginClient.validateResponse(
                "{\"ok\":true,\"providers\":[{\"name\":\"Fixture\",\"home\":false,"
                        + "\"quickSearch\":false,\"token\":\"private\"}],"
                        + "\"search\":[{\"name\":\"Title\",\"type\":\"Movie\","
                        + "\"url\":\"https://example.invalid\"}]}", true);
        assertFalse(result.getJSONArray("providers").getJSONObject(0).has("token"));
        assertFalse(result.getJSONArray("search").getJSONObject(0).has("url"));
    }

    @Test public void deeplyNestedWorkerDataRejectedBeforeParsing() throws Exception {
        String nested = "{\"ok\":false,\"ignored\":" + String.join("", Collections.nCopies(100, "["))
                + "0" + String.join("", Collections.nCopies(100, "]")) + "}";
        try {
            IsolatedPluginClient.validateResponse(nested, false);
            fail("Deep worker JSON must be rejected");
        } catch (IOException expected) { }
    }

    @Test public void failureDoesNotReturnPluginExceptionText() throws Exception {
        JSONObject result = IsolatedPluginClient.validateResponse(
                "{\"ok\":false,\"error\":\"private error detail\"}", false);
        assertEquals("ISOLATED_EXECUTION_REJECTED", result.getString("error"));
    }
}
