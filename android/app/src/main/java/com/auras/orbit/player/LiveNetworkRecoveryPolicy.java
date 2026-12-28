package com.auras.orbit.player;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException;

import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CancellationException;

/** Bounded retry policy for transient live-stream network failures. */
public final class LiveNetworkRecoveryPolicy {
    public static final int MAX_RETRIES = 3;
    private static final int MAX_CAUSE_DEPTH = 16;
    private static final long[] RETRY_DELAYS_MS = {1_000L, 3_000L, 7_000L};

    private LiveNetworkRecoveryPolicy() { }

    /**
     * Returns whether a failed live stream may retry its current source. Callers should try
     * provider-source failover after this bounded recovery budget is exhausted.
     *
     * @param isLiveStream false for on-demand media and other non-live sources
     * @param retriesUsed number of recovery retries already attempted for this source
     */
    public static boolean shouldRetry(boolean isLiveStream, int retriesUsed,
                                      PlaybackException error) {
        if (error == null) return false;
        return shouldRetry(isLiveStream, retriesUsed, error, error.errorCode);
    }

    static boolean shouldRetry(boolean isLiveStream, int retriesUsed, Throwable error,
            int errorCode) {
        return isLiveStream && retriesUsed >= 0 && retriesUsed < MAX_RETRIES
                && isTransientNetworkFailure(error, errorCode);
    }

    /** Caps recovery from an adaptive live window that has moved past the playback position. */
    public static boolean shouldRecoverBehindLiveWindow(boolean isLiveStream,
            int recoveriesUsed) {
        return isLiveStream && recoveriesUsed >= 0 && recoveriesUsed < MAX_RETRIES;
    }

    /** Returns the delay before retry number 1, 2, or 3. */
    public static long delayBeforeRetryMs(int retryNumber) {
        if (retryNumber < 1 || retryNumber > MAX_RETRIES) {
            throw new IllegalArgumentException("Retry number is outside the bounded recovery policy.");
        }
        return RETRY_DELAYS_MS[retryNumber - 1];
    }

    /** Classifies network failures without treating source, decoder, DRM, or HTTP 4xx errors as transient. */
    public static boolean isTransientNetworkFailure(PlaybackException error) {
        if (error == null) return false;
        return isTransientNetworkFailure((Throwable) error, error.errorCode);
    }

    static boolean isTransientNetworkFailure(Throwable error, int errorCode) {
        if (error == null) return false;

        Throwable cause = error;
        boolean transientNetworkCause = false;
        boolean nonTransientSocketCause = false;
        boolean canceled = false;
        boolean permanentLocalFailure = false;
        Integer httpStatus = null;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int depth = 0; cause != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (!visited.add(cause)) break;

            if (cause instanceof InvalidResponseCodeException && httpStatus == null) {
                httpStatus = ((InvalidResponseCodeException) cause).responseCode;
            }
            canceled |= cause instanceof CancellationException;
            canceled |= cause instanceof InterruptedIOException
                    && isInterruptedCancellation((InterruptedIOException) cause);
            permanentLocalFailure |= cause instanceof SecurityException
                    || cause instanceof java.io.FileNotFoundException;
            if (cause instanceof SocketTimeoutException
                    || cause instanceof UnknownHostException
                    || cause instanceof ConnectException
                    || cause instanceof NoRouteToHostException) {
                transientNetworkCause = true;
            }
            if (cause instanceof SocketException) {
                SocketException socketError = (SocketException) cause;
                canceled |= isCanceledSocket(socketError);
                boolean transientSocket = isTransientSocket(socketError);
                transientNetworkCause |= transientSocket;
                nonTransientSocketCause |= !transientSocket && !isCanceledSocket(socketError);
            }
            cause = cause.getCause();
        }

        if (canceled || permanentLocalFailure) return false;
        if (nonTransientSocketCause) return false;
        if (httpStatus != null) return isTransientHttpStatus(httpStatus);
        if (transientNetworkCause) return true;
        return errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                || errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                || errorCode == PlaybackException.ERROR_CODE_TIMEOUT;
    }

    private static boolean isTransientHttpStatus(int code) {
        return code == 408 || code == 425 || code == 429
                || code == 500 || code == 502 || code == 503 || code == 504;
    }

    private static boolean isCanceledSocket(SocketException error) {
        String message = error.getMessage();
        if (message == null) return false;
        String normalized = message.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("socket closed") || normalized.contains("canceled")
                || normalized.contains("cancelled");
    }

    private static boolean isInterruptedCancellation(InterruptedIOException error) {
        if (error instanceof SocketTimeoutException) return false;
        String message = error.getMessage();
        if (message == null) return true;
        String normalized = message.toLowerCase(java.util.Locale.ROOT);
        return !normalized.contains("timeout") && !normalized.contains("timed out");
    }

    private static boolean isTransientSocket(SocketException error) {
        if (error instanceof ConnectException || error instanceof NoRouteToHostException) return true;
        String message = error.getMessage();
        if (message == null) return false;
        String normalized = message.toLowerCase(java.util.Locale.ROOT);
        if (normalized.contains("permission denied") || normalized.contains("operation not permitted")
                || normalized.contains("bad file descriptor") || normalized.contains("invalid argument")
                || normalized.contains("address already in use") || isCanceledSocket(error)) return false;
        return normalized.contains("connection reset") || normalized.contains("connection aborted")
                || normalized.contains("software caused connection abort")
                || normalized.contains("network is unreachable") || normalized.contains("network is down")
                || normalized.contains("no route to host") || normalized.contains("host is down")
                || normalized.contains("connection refused") || normalized.contains("broken pipe")
                || normalized.contains("timed out") || normalized.contains("temporarily unavailable");
    }
}
