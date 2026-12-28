package com.auras.orbit.tvhome;

import java.util.function.BooleanSupplier;

/** Persist before dispatch to respect launcher preferences, and undo failed requests. */
final class TvHomeChannelVisibility {
    private TvHomeChannelVisibility() {}

    static void request(BooleanSupplier persist, Runnable dispatch, Runnable rollback) {
        try {
            if (!persist.getAsBoolean())
                throw new IllegalStateException("Could not persist channel visibility request");
            dispatch.run();
        } catch (RuntimeException failure) {
            try {
                rollback.run();
            } catch (RuntimeException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
    }
}
