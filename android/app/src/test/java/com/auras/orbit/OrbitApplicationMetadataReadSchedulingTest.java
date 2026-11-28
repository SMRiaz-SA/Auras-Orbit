package com.auras.orbit;

import org.junit.Test;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class OrbitApplicationMetadataReadSchedulingTest {
    @Test
    public void rejectedReadCompletesWithUnavailableSnapshot() {
        Executor rejectingWorker = command -> { throw new RejectedExecutionException(); };
        AtomicReference<OrbitApplication.MetadataDisplaySnapshot> delivered =
                new AtomicReference<>();
        Consumer<Runnable> runOnMain = Runnable::run;
        Consumer<OrbitApplication.MetadataDisplaySnapshot> receive = delivered::set;
        boolean accepted = OrbitApplication.submitSafeMetadataRead(rejectingWorker, runOnMain,
                () -> { throw new AssertionError("rejected work must not run"); }, receive);

        assertFalse(accepted);
        OrbitApplication.MetadataDisplaySnapshot snapshot = delivered.get();
        assertNotNull(snapshot);
        assertNull(snapshot.cache);
        assertNull(snapshot.userTitle);
        assertNull(snapshot.userSynopsis);
        assertNull(snapshot.tmdbLink);
        assertFalse(snapshot.tmdbDecisionReadSucceeded);
    }

    @Test
    public void acceptedReadIsSubmittedWithoutSyntheticFailure() {
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AtomicReference<OrbitApplication.MetadataDisplaySnapshot> delivered =
                new AtomicReference<>();
        Executor worker = queued::set;
        Consumer<Runnable> runOnMain = Runnable::run;
        Consumer<OrbitApplication.MetadataDisplaySnapshot> receive = delivered::set;
        boolean accepted = OrbitApplication.submitSafeMetadataRead(worker, runOnMain,
                (Runnable) () -> { }, receive);

        assertTrue(accepted);
        assertNotNull(queued.get());
        assertNull(delivered.get());
    }
}
