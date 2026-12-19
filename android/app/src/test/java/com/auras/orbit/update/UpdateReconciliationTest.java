package com.auras.orbit.update;

import org.junit.Test;
import static org.junit.Assert.*;

public final class UpdateReconciliationTest {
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
