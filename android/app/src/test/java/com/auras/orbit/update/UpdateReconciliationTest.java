package com.auras.orbit.update;

import org.junit.Test;
import static org.junit.Assert.*;

public final class UpdateReconciliationTest {
    @Test public void liveDownloadAndTerminalStatesAvoidInstallerQueries() {
        assertFalse(UpdateReconciliation.needsInstallerReconciliation("", false));
        assertFalse(UpdateReconciliation.needsInstallerReconciliation("downloading", true));
        assertFalse(UpdateReconciliation.needsInstallerReconciliation("success", false));
        assertTrue(UpdateReconciliation.needsInstallerReconciliation("downloading", false));
        assertTrue(UpdateReconciliation.needsInstallerReconciliation("committing", true));
        assertTrue(UpdateReconciliation.needsInstallerReconciliation("confirmation", false));
        assertFalse(UpdateReconciliation.needsInstallerReconciliation("failed", false));
        assertFalse(UpdateReconciliation.needsInstallerReconciliation("unknown", false));
    }

    @Test public void onlyMonotonicBoundedProgressIsPublished() {
        assertTrue(UpdateReconciliation.shouldPublishProgress(-1, 0));
        assertTrue(UpdateReconciliation.shouldPublishProgress(95, 100));
        assertFalse(UpdateReconciliation.shouldPublishProgress(100, 100));
        assertFalse(UpdateReconciliation.shouldPublishProgress(50, 49));
        assertFalse(UpdateReconciliation.shouldPublishProgress(-1, -1));
        assertFalse(UpdateReconciliation.shouldPublishProgress(99, 101));
    }

    @Test public void uncommittedSessionIsAbandonedOnlyAfterWorkerIsGone() {
        assertFalse(UpdateReconciliation.commitOrphaned(true, false));
        assertFalse(UpdateReconciliation.commitOrphaned(true, true));
        assertFalse(UpdateReconciliation.commitOrphaned(false, true));
        assertTrue(UpdateReconciliation.commitOrphaned(false, false));
    }

    @Test public void confirmationFromDeadProcessIsRecovered() {
        assertTrue(UpdateReconciliation.confirmationLost(false, false, false));
        assertTrue(UpdateReconciliation.confirmationLost(false, false, true));
        assertTrue(UpdateReconciliation.confirmationLost(true, false, false));
        assertFalse(UpdateReconciliation.confirmationLost(true, true, false));
        assertFalse(UpdateReconciliation.confirmationLost(true, false, true));
    }

    @Test public void lateInstallerEventsCannotResurrectTerminalOrUncommittedState() {
        for (String phase : new String[]{"", "downloading", "failed", "success"}) {
            assertFalse(UpdateReconciliation.acceptInstallerStatus(phase, true));
            assertFalse(UpdateReconciliation.acceptInstallerStatus(phase, false));
        }
        assertTrue(UpdateReconciliation.acceptInstallerStatus("committing", true));
        assertTrue(UpdateReconciliation.acceptInstallerStatus("committing", false));
        assertFalse(UpdateReconciliation.acceptInstallerStatus("confirmation", true));
        assertTrue(UpdateReconciliation.acceptInstallerStatus("confirmation", false));
        assertEquals("success", UpdateReconciliation.resolve("failed", 31, 31, false, false));
    }

    @Test public void installedVersionWinsEvenWhenCallbackWasLost() {
        assertEquals("success", UpdateReconciliation.resolve("committing", 31, 31, false, false));
    }

    @Test public void liveSessionPreventsDuplicateInstall() {
        assertEquals("committing", UpdateReconciliation.resolve("committing", 31, 30, true, false));
        assertEquals("downloading", UpdateReconciliation.resolve("downloading", 31, 30, true, true));
    }

    @Test public void orphanedWorkFailsWithoutAutomaticRetry() {
        assertEquals("failed", UpdateReconciliation.resolve("downloading", 31, 30, true, false));
        assertEquals("failed", UpdateReconciliation.resolve("committing", 31, 30, false, false));
    }

    @Test public void terminalFailureIsPreservedUntilTargetIsInstalled() {
        assertEquals("failed", UpdateReconciliation.resolve("failed", 31, 30, false, false));
    }
}
