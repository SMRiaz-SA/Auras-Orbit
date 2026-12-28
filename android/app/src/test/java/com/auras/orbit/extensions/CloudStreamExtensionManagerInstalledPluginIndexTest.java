package com.auras.orbit.extensions;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public final class CloudStreamExtensionManagerInstalledPluginIndexTest {
    @Test
    public void coldIndexParsesValidatedMetadataWithoutResolvingPackagePaths() {
        String installedJson = "[" + pluginRecord("provider-one", "https://repo.example/plugins.json")
                + "," + pluginRecord("invalid-provider", "file:///plugins.json") + "]";
        CloudStreamExtensionManager.InstalledPluginIdIndex first =
                CloudStreamExtensionManager.InstalledPluginIdIndex.getOrBuildFromJson(installedJson, null);
        assertTrue(first.contains("provider-one"));
        assertFalse("existing installed-record validation must still reject invalid repositories",
                first.contains("invalid-provider"));

        CloudStreamExtensionManager.InstalledPluginIdIndex reused =
                CloudStreamExtensionManager.InstalledPluginIdIndex.getOrBuildFromJson(installedJson, first);
        assertSame("same metadata must reuse the cold-built index", first, reused);
    }

    @Test
    public void installedIdIndexIsRebuiltWhenStoredMetadataChanges() {
        String firstJson = "[" + pluginRecord("provider-one", "https://repo.example/plugins.json") + "]";
        CloudStreamExtensionManager.InstalledPluginIdIndex first =
                CloudStreamExtensionManager.InstalledPluginIdIndex.getOrBuildFromJson(firstJson, null);
        assertTrue(first.contains("provider-one"));
        assertFalse(first.contains("provider-two"));

        String updatedJson = "[" + pluginRecord("provider-two", "https://repo.example/plugins.json") + "]";
        CloudStreamExtensionManager.InstalledPluginIdIndex updated =
                CloudStreamExtensionManager.InstalledPluginIdIndex.getOrBuildFromJson(updatedJson, first);
        assertNotSame("changed installed metadata must invalidate the index", first, updated);
        assertFalse(updated.contains("provider-one"));
        assertTrue(updated.contains("provider-two"));
    }

    @Test
    public void nullStoredMetadataCanBeCachedAsAnEmptyInstalledIndex() {
        CloudStreamExtensionManager.InstalledPluginIdIndex empty =
                CloudStreamExtensionManager.InstalledPluginIdIndex.getOrBuildFromJson(null, null);
        assertTrue(empty.matches(null));
        assertFalse(empty.contains("missing-plugin"));
    }

    private static String pluginRecord(String id, String repositoryUrl) {
        return "{\"id\":\"" + id + "\",\"repositoryUrl\":\"" + repositoryUrl
                + "\",\"name\":\"" + id + "\",\"internalName\":\"" + id + "\"}";
    }
}
