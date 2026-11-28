package com.auras.orbit.extensions;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class ActivePackageDownloadCancellationTest {
    @Test
    public void cancelClosesBlockedLocalInputAndPreventsCommit() throws Exception {
        BlockingInputStream input = new BlockingInputStream();
        AtomicReference<CloudStreamExtensionManager.ActivePackageDownload> transferRef = new AtomicReference<>();
        AtomicReference<Throwable> workerFailure = new AtomicReference<>();
        AtomicBoolean providerCanceled = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            CloudStreamExtensionManager.ActivePackageDownload transfer =
                    new CloudStreamExtensionManager.ActivePackageDownload(
                            "local-cancel-test", new File("unused.staging"), null,
                            () -> providerCanceled.set(true));
            transferRef.set(transfer);
            try {
                transfer.attachInputStream(input);
                input.read();
            }
            catch (Throwable failure) { workerFailure.set(failure); }
        }, "cs3-local-import-test");
        worker.start();
        assertTrue("the simulated SAF read must be in progress before cancellation",
                input.readStarted.await(2, TimeUnit.SECONDS));

        CloudStreamExtensionManager.ActivePackageDownload transfer = transferRef.get();
        assertNotNull(transfer);
        CloudStreamExtensionManager.CancelResources signal = transfer.requestCancellation();
        assertNotNull("first cancellation should return the transfer's cleanup signal", signal);
        signal.cancelAndClose();

        worker.join(2000L);
        assertFalse("closing the active SAF stream must release the worker read", worker.isAlive());
        assertTrue("cancel must mark the operation before a package commit can begin",
                transfer.isCancellationRequested());
        assertTrue("cancel must close the stream that owns the blocked read", input.closed);
        assertTrue("cancel must notify the SAF provider", providerCanceled.get());
        assertNotNull("the blocked read should exit with a close/cancel error", workerFailure.get());
        assertFalse("cancelled local transfers must not enter package commit", transfer.commitStarted);
    }

    @Test
    public void cancelInterruptsAStalledSourceOpenBeforeThePluginIsChanged() throws Exception {
        CountDownLatch openStarted = new CountDownLatch(1);
        CountDownLatch openExited = new CountDownLatch(1);
        AtomicReference<CloudStreamExtensionManager.ActivePackageDownload> transferRef = new AtomicReference<>();
        AtomicReference<Throwable> openFailure = new AtomicReference<>();
        AtomicBoolean providerCanceled = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            CloudStreamExtensionManager.ActivePackageDownload transfer =
                    new CloudStreamExtensionManager.ActivePackageDownload(
                            "local-open-cancel-test", new File("unused-open.staging"), null,
                            () -> providerCanceled.set(true));
            transferRef.set(transfer);
            openStarted.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (Throwable failure) {
                openFailure.set(failure);
            } finally {
                openExited.countDown();
            }
        }, "cs3-local-open-test");
        worker.start();
        assertTrue("source open must start before cancellation",
                openStarted.await(2, TimeUnit.SECONDS));
        CloudStreamExtensionManager.ActivePackageDownload transfer = transferRef.get();
        assertNotNull(transfer);

        CloudStreamExtensionManager.CancelResources signal = transfer.requestCancellation();
        assertNotNull(signal);
        signal.cancelAndClose();

        assertTrue("cancel must interrupt a stalled SAF open", openExited.await(2, TimeUnit.SECONDS));
        worker.join(1000L);
        assertFalse(worker.isAlive());
        assertNotNull(openFailure.get());
        assertTrue(transfer.isCancellationRequested());
        assertTrue("cancel must signal the source-open provider", providerCanceled.get());
        assertFalse("the prior package must remain before commit begins", transfer.commitStarted);
    }

    private static final class BlockingInputStream extends InputStream {
        final CountDownLatch readStarted = new CountDownLatch(1);
        final CountDownLatch released = new CountDownLatch(1);
        volatile boolean closed;

        @Override public int read() throws IOException {
            readStarted.countDown();
            try {
                released.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("blocked read interrupted", interrupted);
            }
            if (closed) throw new IOException("source closed");
            return -1;
        }

        @Override public void close() {
            closed = true;
            released.countDown();
        }
    }
}
