package com.auras.orbit.player;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException;

import org.junit.Test;

import java.io.FileNotFoundException;
import java.io.InterruptedIOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class LiveNetworkRecoveryPolicyTest {
    @Test public void retriesOnlyTransientFailuresForLiveSourcesWithinTheBound() {
        Throwable timeout = new SocketTimeoutException("read timed out");
        int timeoutCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT;

        assertFalse(LiveNetworkRecoveryPolicy.shouldRetry(false, 0, timeout, timeoutCode));
        assertFalse(LiveNetworkRecoveryPolicy.shouldRetry(true, -1, timeout, timeoutCode));
        assertTrue(LiveNetworkRecoveryPolicy.shouldRetry(true, 0, timeout, timeoutCode));
        assertTrue(LiveNetworkRecoveryPolicy.shouldRetry(true, 2, timeout, timeoutCode));
        assertFalse(LiveNetworkRecoveryPolicy.shouldRetry(true,
                LiveNetworkRecoveryPolicy.MAX_RETRIES, timeout, timeoutCode));
        assertFalse(LiveNetworkRecoveryPolicy.shouldRetry(true, 0, null, timeoutCode));
    }

    @Test public void retryDelaysUseTheBoundedBackoffAndRejectInvalidNumbers() {
        assertEquals(1_000L, LiveNetworkRecoveryPolicy.delayBeforeRetryMs(1));
        assertEquals(3_000L, LiveNetworkRecoveryPolicy.delayBeforeRetryMs(2));
        assertEquals(7_000L, LiveNetworkRecoveryPolicy.delayBeforeRetryMs(3));
        assertInvalidRetryNumber(0);
        assertInvalidRetryNumber(LiveNetworkRecoveryPolicy.MAX_RETRIES + 1);
    }

    @Test public void identifiesNestedTransientNetworkFailures() {
        Throwable unknownHost = new IllegalStateException("wrapped",
                new UnknownHostException("offline"));
        Throwable resetSocket = new SocketException("Connection reset");

        assertTrue(LiveNetworkRecoveryPolicy.isTransientNetworkFailure(unknownHost,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED));
        assertTrue(LiveNetworkRecoveryPolicy.isTransientNetworkFailure(resetSocket,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED));
        assertTrue(LiveNetworkRecoveryPolicy.isTransientNetworkFailure(
                new IllegalStateException("framework error without a nested cause"),
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT));
    }

    @Test public void retriesTransientHttpStatuses() {
        for (int statusCode : new int[]{408, 425, 429, 500, 502, 503, 504}) {
            assertTrue("HTTP " + statusCode + " is transient",
                    LiveNetworkRecoveryPolicy.isTransientNetworkFailure(httpFailure(statusCode),
                            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        }
    }

    @Test public void doesNotRetryPermanentHttpStatuses() {
        for (int statusCode : new int[]{401, 404}) {
            assertFalse("HTTP " + statusCode + " is permanent",
                    LiveNetworkRecoveryPolicy.isTransientNetworkFailure(httpFailure(statusCode),
                            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        }
    }

    @Test public void excludesCancellationPermanentIoAndNonTransientSocketErrors() {
        int networkFailureCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED;
        assertFalse(LiveNetworkRecoveryPolicy.isTransientNetworkFailure(
                new CancellationException("cancelled"), networkFailureCode));
        assertFalse(LiveNetworkRecoveryPolicy.isTransientNetworkFailure(
                new InterruptedIOException("interrupted"), networkFailureCode));
        assertFalse(LiveNetworkRecoveryPolicy.isTransientNetworkFailure(
                new FileNotFoundException("missing"), networkFailureCode));
        assertFalse(LiveNetworkRecoveryPolicy.isTransientNetworkFailure(
                new SocketException("Permission denied"), networkFailureCode));
    }

    @Test public void behindLiveWindowRecoveryIsLiveOnlyAndBounded() {
        assertFalse(LiveNetworkRecoveryPolicy.shouldRecoverBehindLiveWindow(false, 0));
        assertFalse(LiveNetworkRecoveryPolicy.shouldRecoverBehindLiveWindow(true, -1));
        assertTrue(LiveNetworkRecoveryPolicy.shouldRecoverBehindLiveWindow(true, 0));
        assertTrue(LiveNetworkRecoveryPolicy.shouldRecoverBehindLiveWindow(true, 2));
        assertFalse(LiveNetworkRecoveryPolicy.shouldRecoverBehindLiveWindow(
                true, LiveNetworkRecoveryPolicy.MAX_RETRIES));
    }

    private static Throwable httpFailure(int statusCode) {
        return new InvalidResponseCodeException(statusCode, "fixture response", null,
                Collections.emptyMap(), null, new byte[0]);
    }

    private static void assertInvalidRetryNumber(int retryNumber) {
        try {
            LiveNetworkRecoveryPolicy.delayBeforeRetryMs(retryNumber);
            fail("retry number " + retryNumber + " must be rejected");
        } catch (IllegalArgumentException expected) {
            // The policy does not silently pick a delay outside the retry budget.
        }
    }
}
