package com.auras.orbit.player;

import androidx.media3.common.C;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class PlaybackRecoveryPolicyTest {
    @Test public void permanentHttpResponsesDoNotRetry() {
        for (int status : new int[]{401, 403, 404, 410}) {
            assertEquals(C.TIME_UNSET, PlaybackRecoveryPolicy.retryDelay(status, 1, 0));
        }
    }

    @Test public void transientServerErrorsAllowTwoRetries() {
        for (int status : new int[]{500, 502, 503, 504}) {
            assertEquals(0L, PlaybackRecoveryPolicy.retryDelay(status, 1, 0));
            assertEquals(1000L, PlaybackRecoveryPolicy.retryDelay(status, 2, 1000));
            assertEquals(C.TIME_UNSET, PlaybackRecoveryPolicy.retryDelay(status, 3, 2000));
        }
    }

    @Test public void otherErrorsAndEngineTerminalDecisionsStayUnchanged() {
        for (int status : new int[]{0, 400, 408, 416, 429, 501}) {
            assertEquals(2000L, PlaybackRecoveryPolicy.retryDelay(status, 3, 2000));
            assertEquals(C.TIME_UNSET, PlaybackRecoveryPolicy.retryDelay(status, 1, C.TIME_UNSET));
        }
    }

    @Test public void nativeBufferingLimitPreservesTorrentReadBudget() {
        org.junit.Assert.assertTrue(PlaybackRecoveryPolicy.NATIVE_BUFFERING_LIMIT_MS > 120000);
        org.junit.Assert.assertTrue(PlaybackRecoveryPolicy.NATIVE_BUFFERING_LIMIT_MS < 600000);
        org.junit.Assert.assertTrue(PlaybackRecoveryPolicy.NATIVE_PLAYING_LIMIT_MS > 0);
    }
}
