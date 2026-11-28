package com.auras.orbit.extensions;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class CloudStreamExtensionManagerReplacementRecoveryTest {
    private static final String REPOSITORY = "https://plugins.example/repo.json";
    private static final String PLUGIN_ID = REPOSITORY + "|streamplayforauras";
    private static final String PLUGIN_CLASS = "com.phisher98.StreamPlayPlugin";

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void sameVersionLocalRepairRequiresActivationFailureAndDifferentPackageBytes() {
        String oldHash = repeat('a');
        String replacementHash = repeat('b');
        assertTrue(CloudStreamExtensionManager.isCompatibleLocalRepair(
                "StreamplayForAuras", 719L, PLUGIN_CLASS, "StreamplayForAuras",
                "StreamplayForAuras", PLUGIN_CLASS, 719L,
                "VerifyError: rejected plugin class", oldHash, replacementHash));

        assertFalse(CloudStreamExtensionManager.isCompatibleLocalRepair(
                "StreamplayForAuras", 719L, PLUGIN_CLASS, "StreamplayForAuras",
                "StreamplayForAuras", PLUGIN_CLASS, 719L, null, oldHash, replacementHash));
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalRepair(
                "StreamplayForAuras", 719L, PLUGIN_CLASS, "StreamplayForAuras",
                "StreamplayForAuras", PLUGIN_CLASS, 719L,
                "VerifyError", oldHash, oldHash));
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalRepair(
                "StreamplayForAuras", 718L, PLUGIN_CLASS, "StreamplayForAuras",
                "StreamplayForAuras", PLUGIN_CLASS, 719L,
                "VerifyError", oldHash, replacementHash));
        assertFalse(CloudStreamExtensionManager.isCompatibleLocalRepair(
                "OtherPlugin", 719L, PLUGIN_CLASS, "StreamplayForAuras",
                "StreamplayForAuras", PLUGIN_CLASS, 719L,
                "VerifyError", oldHash, replacementHash));
    }

    @Test
    public void reloadFailureRollbackRestoresPriorArchiveAndVersionWithoutChangingProfileAssignment() throws Exception {
        File destination = temporary.newFile("plugin.cs3");
        File backup = new File(destination.getParentFile(), destination.getName() + ".txn-previous");
        File staging = new File(destination.getParentFile(), "cs3-update.staging");
        byte[] previousBytes = "previous-version-718".getBytes(StandardCharsets.UTF_8);
        byte[] updatedBytes = "updated-version-719".getBytes(StandardCharsets.UTF_8);
        Files.write(destination.toPath(), updatedBytes);
        Files.write(backup.toPath(), previousBytes);
        Files.write(staging.toPath(), "unused-stage".getBytes(StandardCharsets.UTF_8));

        String previousInstalled = "[{\"id\":\"" + PLUGIN_ID
                + "\",\"version\":718,\"sha256\":\"" + sha256(previousBytes) + "\"}]";
        String updatedInstalled = "[{\"id\":\"" + PLUGIN_ID
                + "\",\"version\":719,\"sha256\":\"" + sha256(updatedBytes) + "\"}]";
        String enabledProfiles = "{\"profile-1\":[\"" + PLUGIN_ID + "\"]}";
        FakeInstallTransactionStore store = new FakeInstallTransactionStore(updatedInstalled, enabledProfiles);
        JSONObject transaction = transaction(previousInstalled, previousBytes, updatedBytes);

        assertTrue(CloudStreamExtensionManager.PackageInstallTransaction.rollback(
                transaction, destination, staging, backup, store));

        assertArrayEquals(previousBytes, Files.readAllBytes(destination.toPath()));
        assertFalse(backup.exists());
        assertFalse(staging.exists());
        assertEquals(previousInstalled, store.installedJson);
        assertEquals("profile enablement is stored separately and survives package rollback",
                enabledProfiles, store.enabledProfilesJson);
        assertFalse(store.transactionPresent);
    }

    @Test
    public void successfulReloadFinalizationKeepsNewArchiveAndRemovesPreviousPackageBackup() throws Exception {
        File destination = temporary.newFile("plugin.cs3");
        File backup = new File(destination.getParentFile(), destination.getName() + ".txn-previous");
        File staging = new File(destination.getParentFile(), "cs3-update.staging");
        byte[] previousBytes = "previous-version-718".getBytes(StandardCharsets.UTF_8);
        byte[] updatedBytes = "updated-version-719".getBytes(StandardCharsets.UTF_8);
        Files.write(destination.toPath(), updatedBytes);
        Files.write(backup.toPath(), previousBytes);
        Files.write(staging.toPath(), "unused-stage".getBytes(StandardCharsets.UTF_8));

        String installed = "[{\"id\":\"" + PLUGIN_ID
                + "\",\"version\":719,\"sha256\":\"" + sha256(updatedBytes) + "\"}]";
        String enabledProfiles = "{\"profile-1\":[\"" + PLUGIN_ID + "\"]}";
        FakeInstallTransactionStore store = new FakeInstallTransactionStore(installed, enabledProfiles);
        JSONObject transaction = transaction(installed, previousBytes, updatedBytes);

        assertTrue(CloudStreamExtensionManager.PackageInstallTransaction.finish(
                transaction, destination, staging, backup, store));

        assertArrayEquals(updatedBytes, Files.readAllBytes(destination.toPath()));
        assertFalse(backup.exists());
        assertFalse(staging.exists());
        assertEquals(installed, store.installedJson);
        assertEquals(enabledProfiles, store.enabledProfilesJson);
        assertFalse(store.transactionPresent);
    }

    @Test
    public void genericRecoveryKeepsPendingReplacementBackupUntilHostValidation() throws Exception {
        File pluginDirectory = temporary.newFolder("recovery");
        File destination = new File(pluginDirectory, pluginFileName(PLUGIN_ID));
        File backup = new File(pluginDirectory, destination.getName() + ".txn-previous");
        File staging = new File(pluginDirectory, "cs3-update.staging");
        byte[] previousBytes = "previous-version-718".getBytes(StandardCharsets.UTF_8);
        byte[] updatedBytes = "updated-version-719".getBytes(StandardCharsets.UTF_8);
        Files.write(destination.toPath(), updatedBytes);
        Files.write(backup.toPath(), previousBytes);
        Files.write(staging.toPath(), "pending-stage".getBytes(StandardCharsets.UTF_8));

        JSONObject transaction = transaction("[]", previousBytes, updatedBytes);
        transaction.put("destinationName", destination.getName());
        transaction.put("stagingName", staging.getName());
        transaction.put("backupName", backup.getName());
        transaction.put("awaitingRuntimeValidation", true);
        Map<String, String> expectedHashes = new LinkedHashMap<>();
        expectedHashes.put(destination.getName(), sha256(updatedBytes));
        Set<String> activePluginIds = new HashSet<>(Collections.singletonList(PLUGIN_ID));

        Set<String> protectedArtifacts = CloudStreamExtensionManager.PackageInstallTransaction
                .runtimeValidationArtifactNames(transaction, activePluginIds);
        assertTrue("journal-referenced files are protected while host loading is pending",
                protectedArtifacts.contains(backup.getName()) && protectedArtifacts.contains(staging.getName()));
        assertTrue(CloudStreamExtensionManager.recoverPluginStorageFiles(
                pluginDirectory, expectedHashes, Collections.<String>emptySet(), protectedArtifacts));
        assertTrue("the previous package must remain available for a failed-load rollback", backup.exists());
        assertTrue("the transaction's staging reference is retained while recovery is pending", staging.exists());

        transaction.put("awaitingRuntimeValidation", false);
        protectedArtifacts = CloudStreamExtensionManager.PackageInstallTransaction
                .runtimeValidationArtifactNames(transaction, activePluginIds);
        assertTrue(protectedArtifacts.isEmpty());
        assertTrue(CloudStreamExtensionManager.recoverPluginStorageFiles(
                pluginDirectory, expectedHashes, Collections.<String>emptySet(), protectedArtifacts));
        assertFalse("after validation, generic recovery may reclaim the previous package", backup.exists());
        assertFalse(staging.exists());
    }

    @Test
    public void updateWithUnfinalizedRecoveryJournalIsClassifiedAsFailed() throws Exception {
        java.lang.reflect.Method classify = ExtensionOperationController.class
                .getDeclaredMethod("classify", String.class);
        classify.setAccessible(true);
        ExtensionOperationController.Status result = (ExtensionOperationController.Status) classify.invoke(
                null, "Updated StreamPlay and reloaded it, but Orbit could not finalize the package recovery journal. Restart Orbit before another package change.");
        assertEquals(ExtensionOperationController.Status.FAILED, result);
    }

    @Test
    public void failedFinalizationBlocksFurtherPackageChangesUntilProcessRecovery() {
        CloudStreamExtensionManager.PackageStorageGate currentProcess =
                new CloudStreamExtensionManager.PackageStorageGate();
        assertTrue(currentProcess.permitsPackageChanges());
        currentProcess.blockAfterFinalizationFailure(PLUGIN_ID);
        assertFalse("a failed finalization must not let the next update overwrite its journal",
                currentProcess.permitsPackageChanges());

        CloudStreamExtensionManager.PackageStorageGate restartedProcess =
                new CloudStreamExtensionManager.PackageStorageGate();
        assertTrue("a new process can run journal recovery before accepting package operations",
                restartedProcess.permitsPackageChanges());
    }

    private static JSONObject transaction(String previousInstalled, byte[] previousBytes,
            byte[] updatedBytes) throws Exception {
        JSONObject transaction = new JSONObject();
        transaction.put("pluginId", PLUGIN_ID);
        transaction.put("newSha256", sha256(updatedBytes));
        transaction.put("previousSha256", sha256(previousBytes));
        transaction.put("previousFileExisted", true);
        transaction.put("previousInstalledJson", previousInstalled);
        return transaction;
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder value = new StringBuilder(digest.length * 2);
        for (byte item : digest) value.append(String.format(java.util.Locale.ROOT, "%02x", item & 0xff));
        return value.toString();
    }

    private static String pluginFileName(String pluginId) throws Exception {
        String hash = sha256(pluginId.getBytes(StandardCharsets.UTF_8));
        return "plugin-" + hash.substring(0, 20) + ".cs3";
    }

    private static String repeat(char value) {
        StringBuilder output = new StringBuilder(64);
        for (int index = 0; index < 64; index++) output.append(value);
        return output.toString();
    }

    private static final class FakeInstallTransactionStore
            implements CloudStreamExtensionManager.PackageInstallTransactionStore {
        String installedJson;
        final String enabledProfilesJson;
        boolean transactionPresent = true;

        FakeInstallTransactionStore(String installedJson, String enabledProfilesJson) {
            this.installedJson = installedJson;
            this.enabledProfilesJson = enabledProfilesJson;
        }

        @Override public boolean saveInstalledJson(String value) {
            installedJson = value;
            return true;
        }

        @Override public boolean clearTransaction() {
            transactionPresent = false;
            return true;
        }
    }
}
