package com.auras.orbit.performance;

import android.os.Build;
import android.os.Trace;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local Android system-trace markers for startup and loading investigations.
 *
 * <p>Names are deliberately fixed. This class never writes logs, uploads data, or includes
 * profiles, providers, titles, URLs, request values, or other content in trace names.</p>
 */
public final class OrbitStartupDiagnostics {
    public enum SectionStage {
        APPLICATION_INITIALIZATION("Orbit.Application.Initialization"),
        HOME_TV_ROWS_BUILD("Orbit.Home.TvRowsBuild"),
        HOME_TV_ROW_BIND("Orbit.Home.TvRowBind"),
        HOME_TV_ROW_CONTENT_CREATE("Orbit.Home.TvRowContentCreate"),
        HOME_TV_FEATURED_ROW_CONTENT_CREATE("Orbit.Home.TvFeaturedRowContentCreate"),
        HOME_TV_CONTINUE_ROW_CONTENT_CREATE("Orbit.Home.TvContinueRowContentCreate"),
        HOME_TV_CONTINUE_CARD_BIND("Orbit.Home.TvContinueCardBind"),
        HOME_TV_OTHER_ROW_CONTENT_CREATE("Orbit.Home.TvOtherRowContentCreate"),
        HOME_PROVIDER_PAGE_CALL("Orbit.Provider.HomePageCall"),
        HOME_ADAPTER_PAGE_REQUEST("Orbit.Provider.HomeAdapterPageRequest"),
        PROVIDER_CALL_ADMISSION("Orbit.Provider.CallAdmission"),
        PROVIDER_CALL_EXECUTION("Orbit.Provider.CallExecution"),
        CACHED_CARD_READ("Orbit.Metadata.CachedCardRead"),
        POSTER_REQUEST_FETCH_AND_DECODE("Orbit.Artwork.PosterRequestFetchDecode"),
        PLAYER_ACTIVITY_INITIALIZATION("Orbit.Player.ActivityInitialization");

        final String traceName;

        SectionStage(String traceName) {
            this.traceName = traceName;
        }
    }

    public enum AsyncStage {
        PROFILE_CONFIRM_TO_HOME("Orbit.ProfileConfirmToHome"),
        HOME_PROVIDER_BATCH_WAIT("Orbit.Home.ProviderBatchWait"),
        HOME_FIRST_SUCCESSFUL_CONTENT_WAIT("Orbit.Home.FirstSuccessfulContentWait"),
        CACHED_CARD_QUEUE_WAIT("Orbit.Metadata.CachedCardQueueWait"),
        TMDB_TITLE_ENRICHMENT("Orbit.Metadata.TmdbTitleEnrichment"),
        FIRST_HOME_POSTER_REQUEST_QUEUE_WAIT("Orbit.Artwork.FirstHomePosterRequestQueueWait"),
        PLAYER_PROVIDER_LINK_RESOLUTION("Orbit.Player.ProviderLinkResolution"),
        PLAYER_FIRST_STREAM_LOAD("Orbit.Player.FirstStreamLoad"),
        PLAYER_FIRST_RENDERED_FRAME("Orbit.Player.FirstRenderedFrame");

        final String traceName;

        AsyncStage(String traceName) {
            this.traceName = traceName;
        }
    }

    public enum InstantStage {
        HOME_ROOT_DRAWN("Orbit.Home.RootDrawn"),
        HOME_USEFUL_READY("Orbit.Home.UsefulReady"),
        TV_HOME_FOCUS_READY("Orbit.Home.TvFocusReady"),
        HOME_PROVIDER_TERMINAL_RESULT("Orbit.Home.ProviderTerminalResult"),
        HOME_FIRST_SUCCESSFUL_CONTENT("Orbit.Home.FirstSuccessfulContent"),
        HOME_PROVIDER_BATCH_TERMINAL_WITHOUT_CONTENT(
                "Orbit.Home.ProviderBatchTerminalWithoutContent"),
        HOME_PROVIDER_BATCH_CANCELLED("Orbit.Home.ProviderBatchCancelled"),
        HOME_PROVIDER_METADATA_UPDATED("Orbit.Home.ProviderMetadataUpdated"),
        HOME_PROVIDER_BATCH_CLEAR_EXPLICIT_HOME_INVALIDATION(
                "Orbit.Home.ProviderBatchClearExplicitHomeInvalidation"),
        HOME_PROVIDER_BATCH_CLEAR_AGGREGATE_REKEY(
                "Orbit.Home.ProviderBatchClearAggregateRekey"),
        HOME_PROVIDER_BATCH_CLEAR_UI_OPERATION_CANCELLATION(
                "Orbit.Home.ProviderBatchClearUiOperationCancellation"),
        STREMIO_PROVIDER_CONFIGURATION_CHANGED(
                "Orbit.Stremio.ProviderConfigurationChanged"),
        STREMIO_PROVIDER_CONFIGURATION_UNCHANGED(
                "Orbit.Stremio.ProviderConfigurationUnchanged"),
        TV_HOME_INITIAL_FOCUS_ATTEMPTED("Orbit.Home.TvInitialFocusAttempted"),
        TV_HOME_INITIAL_FOCUS_SUCCEEDED("Orbit.Home.TvInitialFocusSucceeded"),
        TV_HOME_INITIAL_FOCUS_FAILED("Orbit.Home.TvInitialFocusFailed"),
        TV_HOME_INITIAL_FOCUS_WINDOW_FOCUSED("Orbit.Home.TvInitialFocusWindowFocused"),
        TV_HOME_INITIAL_FOCUS_WINDOW_UNFOCUSED("Orbit.Home.TvInitialFocusWindowUnfocused"),
        TV_HOME_INITIAL_FOCUS_TARGET_ATTACHED("Orbit.Home.TvInitialFocusTargetAttached"),
        TV_HOME_INITIAL_FOCUS_TARGET_UNAVAILABLE("Orbit.Home.TvInitialFocusTargetUnavailable"),
        WINDOW_FOCUS_WHILE_PROFILE_TO_HOME_PENDING(
                "Orbit.Home.WindowFocusWhileProfileToHomePending"),
        FIRST_HOME_POSTER_REQUEST_MEMORY_CACHE_HIT("Orbit.Artwork.FirstHomePosterRequestMemoryCacheHit"),
        FIRST_HOME_POSTER_ARTWORK_VISIBLE("Orbit.Artwork.FirstHomePosterArtworkVisible"),
        CONTINUE_RESUME_SELECTED("Orbit.Continue.ResumeSelected"),
        CONTINUE_RESUME_INTENT("Orbit.Continue.ResumeIntent"),
        CONTINUE_RESUME_SCREEN_DRAWN("Orbit.Continue.ResumeScreenDrawn"),
        CONTINUE_RESUME_DETAILS_CACHE_HIT("Orbit.Continue.ResumeDetailsCacheHit"),
        CONTINUE_RESUME_DETAILS_REQUEST("Orbit.Continue.ResumeDetailsRequest"),
        CONTINUE_RESUME_SEARCH_REQUEST("Orbit.Continue.ResumeSearchRequest"),
        CONTINUE_RESUME_IDENTITY_READY("Orbit.Continue.ResumeIdentityReady"),
        PLAYER_ACTIVITY_READY("Orbit.Player.ActivityReady"),
        PLAYER_MEDIA_READY("Orbit.Player.MediaReady"),
        PLAYER_FIRST_STREAM_LOAD_STARTED("Orbit.Player.FirstStreamLoadStarted"),
        PLAYER_FIRST_STREAM_LOAD_COMPLETED("Orbit.Player.FirstStreamLoadCompleted"),
        PLAYER_FIRST_STREAM_LOAD_CANCELLED("Orbit.Player.FirstStreamLoadCancelled"),
        PLAYER_FIRST_STREAM_LOAD_FAILED("Orbit.Player.FirstStreamLoadFailed"),
        PLAYER_VIDEO_DECODER_INITIALIZED("Orbit.Player.VideoDecoderInitialized"),
        PLAYER_FIRST_PROVIDER_LINK("Orbit.Player.FirstProviderLink"),
        PLAYER_PROVIDER_LINK_RESOLUTION_CANCELLED(
                "Orbit.Player.ProviderLinkResolutionCancelled"),
        PLAYER_FIRST_RENDERED_FRAME_CANCELLED(
                "Orbit.Player.FirstRenderedFrameCancelled");

        final String traceName;

        InstantStage(String traceName) {
            this.traceName = traceName;
        }
    }

    public enum CounterStage {
        PLAYER_VIDEO_DECODER_INITIALIZATION_MS("Orbit.Player.VideoDecoderInitializationMs");

        final String traceName;

        CounterStage(String traceName) {
            this.traceName = traceName;
        }
    }

    private static final AtomicInteger NEXT_ASYNC_COOKIE = new AtomicInteger(1);

    private OrbitStartupDiagnostics() { }

    // Ownership transfers to Section.close(); callers use finally or try-with-resources.
    @android.annotation.SuppressLint("UnclosedTrace")
    public static Section beginSection(SectionStage stage) {
        if (stage == null) throw new IllegalArgumentException("A trace section stage is required");
        boolean started = false;
        try {
            Trace.beginSection(stage.traceName);
            started = true;
        } catch (RuntimeException ignored) {
            // Diagnostics must never break the work they are measuring.
        }
        return new Section(started);
    }

    public static AsyncToken beginAsync(AsyncStage stage) {
        if (stage == null) throw new IllegalArgumentException("An async trace stage is required");
        int cookie = NEXT_ASYNC_COOKIE.getAndIncrement();
        boolean supported = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                Trace.beginAsyncSection(stage.traceName, cookie);
                supported = true;
            } catch (RuntimeException ignored) {
                // Android trace APIs can be unavailable in local JVM tests.
            }
        }
        return new AsyncToken(stage.traceName, cookie, supported);
    }

    public static void mark(InstantStage stage) {
        if (stage == null) throw new IllegalArgumentException("A trace marker stage is required");
        try {
            Trace.beginSection(stage.traceName);
            try {
                // A marker intentionally has no body.
            } finally {
                Trace.endSection();
            }
        } catch (RuntimeException ignored) {
            // Diagnostics must never break the work they are measuring.
        }
    }

    public static void setCounter(CounterStage stage, long value) {
        if (stage == null) throw new IllegalArgumentException("A trace counter stage is required");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                Trace.setCounter(stage.traceName, value);
            } catch (RuntimeException ignored) {
                // Android trace APIs can be unavailable in local JVM tests.
            }
        }
    }

    public static final class Section implements AutoCloseable {
        private final boolean started;
        private boolean closed;

        private Section(boolean started) {
            this.started = started;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (!started) return;
            try {
                Trace.endSection();
            } catch (RuntimeException ignored) {
                // Diagnostics must never break the work they are measuring.
            }
        }
    }

    public static final class AsyncToken {
        private final String traceName;
        private final int cookie;
        private final boolean supported;
        private final AtomicBoolean finished = new AtomicBoolean();

        private AsyncToken(String traceName, int cookie, boolean supported) {
            this.traceName = traceName;
            this.cookie = cookie;
            this.supported = supported;
        }

        public void finish() {
            if (!finished.compareAndSet(false, true)) return;
            if (supported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    Trace.endAsyncSection(traceName, cookie);
                } catch (RuntimeException ignored) {
                    // Android trace APIs can be unavailable in local JVM tests.
                }
            }
        }
    }
}
