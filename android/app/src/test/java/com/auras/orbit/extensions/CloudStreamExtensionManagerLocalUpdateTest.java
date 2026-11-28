package com.auras.orbit.extensions;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class CloudStreamExtensionManagerLocalUpdateTest {
    private static final String CLASS_NAME = "com.phisher98.StreamPlayPlugin";

    @Test
    public void localUpdateMustMatchPluginNameAndClassAndIncreaseVersion() {
        assertTrue(CloudStreamExtensionManager.isCompatibleLocalUpdate(
                "StreamplayForAuras", 719, CLASS_NAME,
                "StreamplayForAuras", "StreamplayForAuras", CLASS_NAME, 716));
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalUpdate(
                "StreamplayForAuras", 716, CLASS_NAME,
                "StreamplayForAuras", "StreamplayForAuras", CLASS_NAME, 716));
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalUpdate(
                "OtherPlugin", 719, CLASS_NAME,
                "StreamplayForAuras", "StreamplayForAuras", CLASS_NAME, 716));
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalUpdate(
                "StreamplayForAuras", 719, "com.example.OtherPlugin",
                "StreamplayForAuras", "StreamplayForAuras", CLASS_NAME, 716));
    }

    @Test
    public void localUpdateRequiresACompleteHigherVersionManifest() {
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalUpdate(
                "", 719, CLASS_NAME, "StreamplayForAuras", "StreamplayForAuras", CLASS_NAME, 716));
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalUpdate(
                "StreamplayForAuras", 0, CLASS_NAME,
                "StreamplayForAuras", "StreamplayForAuras", CLASS_NAME, 716));
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalUpdate(
                "StreamplayForAuras", 719, CLASS_NAME,
                "StreamplayForAuras", "StreamplayForAuras", "", 716));
    }

    @Test
    public void replacementMustRetainCanonicalRepositoryAndInternalNameIdentity() {
        String repository = CloudStreamExtensionManager.canonicalize("HTTPS://Repo.Example/plugins.json");
        assertTrue(CloudStreamExtensionManager.hasCanonicalInstalledIdentity(
                repository + "|streamplayforauras", repository, "StreamplayForAuras"));
        assertFalse(CloudStreamExtensionManager.hasCanonicalInstalledIdentity(
                "https://other.example/plugins.json|streamplayforauras", repository, "StreamplayForAuras"));
        assertFalse(CloudStreamExtensionManager.hasCanonicalInstalledIdentity(
                repository + "|anotherplugin", repository, "StreamplayForAuras"));
        assertFalse(CloudStreamExtensionManager.hasCanonicalInstalledIdentity(
                repository + "|streamplayforauras", "file:///plugins.json", "StreamplayForAuras"));
    }
}
