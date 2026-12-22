package com.auras.orbit.player;

import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import java.io.IOException;

/** Conservative remote VOD recovery. Media3 retains its native track/location fallback. */
@UnstableApi
final class PlaybackRecoveryPolicy extends DefaultLoadErrorHandlingPolicy {
    // The player is reused across media types. Allow the existing 120s torrent read.
    static final int NATIVE_BUFFERING_LIMIT_MS = 150_000;
    static final int NATIVE_PLAYING_LIMIT_MS = 30_000;

    @Override public long getRetryDelayMsFor(LoadErrorInfo info) {
        long inherited = super.getRetryDelayMsFor(info);
        if (inherited == C.TIME_UNSET || info.mediaLoadData == null) return inherited;
        int type = info.mediaLoadData.dataType;
        if (type != C.DATA_TYPE_MEDIA && type != C.DATA_TYPE_MANIFEST) return inherited;
        return retryDelay(httpStatus(info.exception), info.errorCount, inherited);
    }

    static long retryDelay(int status, int errorCount, long inherited) {
        if (inherited == C.TIME_UNSET) return inherited;
        // A repeated identical request cannot ordinarily repair these responses.
        if (status == 401 || status == 403 || status == 404 || status == 410) {
            return C.TIME_UNSET;
        }
        // Permit two transient HTTP server-error retries. No change for throttling,
        // network loss, optional resources or engine-diagnosed permanent failures.
        if ((status == 500 || status == 502 || status == 503 || status == 504)
                && errorCount >= 3) return C.TIME_UNSET;
        return inherited;
    }

    static int httpStatus(IOException error) {
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 16; depth++) {
            if (cause instanceof InvalidResponseCodeException) {
                return ((InvalidResponseCodeException) cause).responseCode;
            }
            Throwable next = cause.getCause();
            if (next == cause) break;
            cause = next;
        }
        return 0;
    }
}
