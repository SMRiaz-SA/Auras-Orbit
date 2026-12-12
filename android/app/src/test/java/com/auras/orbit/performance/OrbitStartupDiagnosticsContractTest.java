package com.auras.orbit.performance;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class OrbitStartupDiagnosticsContractTest {
    @Test
    public void televisionHomeRowStagesUseFixedNames() {
        assertEquals("Orbit.Home.TvRowsBuild",
                OrbitStartupDiagnostics.SectionStage.HOME_TV_ROWS_BUILD.traceName);
        assertEquals("Orbit.Home.TvRowBind",
                OrbitStartupDiagnostics.SectionStage.HOME_TV_ROW_BIND.traceName);
        assertEquals("Orbit.Home.TvRowContentCreate",
                OrbitStartupDiagnostics.SectionStage.HOME_TV_ROW_CONTENT_CREATE.traceName);
        assertEquals("Orbit.Home.TvFeaturedRowContentCreate",
                OrbitStartupDiagnostics.SectionStage.HOME_TV_FEATURED_ROW_CONTENT_CREATE.traceName);
        assertEquals("Orbit.Home.TvContinueRowContentCreate",
                OrbitStartupDiagnostics.SectionStage.HOME_TV_CONTINUE_ROW_CONTENT_CREATE.traceName);
        assertEquals("Orbit.Home.TvContinueCardBind",
                sectionTraceName("HOME_TV_CONTINUE_CARD_BIND"));
        assertEquals("Orbit.Home.TvOtherRowContentCreate",
                OrbitStartupDiagnostics.SectionStage.HOME_TV_OTHER_ROW_CONTENT_CREATE.traceName);
    }

    @Test
    public void providerCallStagesUseFixedNames() {
        assertEquals("Orbit.Provider.HomeAdapterPageRequest",
                OrbitStartupDiagnostics.SectionStage.HOME_ADAPTER_PAGE_REQUEST.traceName);
        assertEquals("Orbit.Provider.CallAdmission",
                OrbitStartupDiagnostics.SectionStage.PROVIDER_CALL_ADMISSION.traceName);
        assertEquals("Orbit.Provider.CallExecution",
                OrbitStartupDiagnostics.SectionStage.PROVIDER_CALL_EXECUTION.traceName);
    }

    private static String sectionTraceName(String enumName) {
        for (OrbitStartupDiagnostics.SectionStage stage :
                OrbitStartupDiagnostics.SectionStage.values()) {
            if (stage.name().equals(enumName)) return stage.traceName;
        }
        return "<missing>";
    }

    @Test
    public void playerLoadAndDecoderStagesUseFixedNames() {
        assertEquals("Orbit.Player.FirstStreamLoad",
                OrbitStartupDiagnostics.AsyncStage.PLAYER_FIRST_STREAM_LOAD.traceName);
        assertEquals("Orbit.Player.FirstStreamLoadStarted",
                OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_STREAM_LOAD_STARTED.traceName);
        assertEquals("Orbit.Player.FirstStreamLoadCompleted",
                OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_STREAM_LOAD_COMPLETED.traceName);
        assertEquals("Orbit.Player.FirstStreamLoadCancelled",
                OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_STREAM_LOAD_CANCELLED.traceName);
        assertEquals("Orbit.Player.FirstStreamLoadFailed",
                OrbitStartupDiagnostics.InstantStage.PLAYER_FIRST_STREAM_LOAD_FAILED.traceName);
        assertEquals("Orbit.Player.VideoDecoderInitialized",
                OrbitStartupDiagnostics.InstantStage.PLAYER_VIDEO_DECODER_INITIALIZED.traceName);
        assertEquals("Orbit.Player.VideoDecoderInitializationMs",
                OrbitStartupDiagnostics.CounterStage.PLAYER_VIDEO_DECODER_INITIALIZATION_MS.traceName);
    }

    @Test
    public void firstVisibleHomePosterArtworkUsesFixedName() {
        assertEquals("Orbit.Artwork.FirstHomePosterArtworkVisible",
                OrbitStartupDiagnostics.InstantStage.FIRST_HOME_POSTER_ARTWORK_VISIBLE.traceName);
    }

    @Test
    public void traceCallsAreSafeWhenAndroidTraceIsUnavailable() {
        try (OrbitStartupDiagnostics.Section ignored = OrbitStartupDiagnostics.beginSection(
                OrbitStartupDiagnostics.SectionStage.PROVIDER_CALL_EXECUTION)) {
            OrbitStartupDiagnostics.mark(OrbitStartupDiagnostics.InstantStage
                    .PLAYER_VIDEO_DECODER_INITIALIZED);
            OrbitStartupDiagnostics.AsyncToken token = OrbitStartupDiagnostics.beginAsync(
                    OrbitStartupDiagnostics.AsyncStage.PLAYER_FIRST_STREAM_LOAD);
            token.finish();
            OrbitStartupDiagnostics.setCounter(OrbitStartupDiagnostics.CounterStage
                    .PLAYER_VIDEO_DECODER_INITIALIZATION_MS, 1L);
        }
    }
}
