package com.auras.orbit.jellyfin;

import android.app.Activity;
import android.app.UiAutomation;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.media3.exoplayer.ExoPlayer;

import com.auras.orbit.OrbitApplication;
import com.auras.orbit.jellyfin.JellyfinFixtureServer.CapturedRequest;
import com.auras.orbit.jellyfin.JellyfinModels.Connection;
import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.player.OrbitPlayerActivity;
import com.auras.orbit.player.OrbitPlayerActivity.PlaybackObserver;
import com.auras.orbit.player.OrbitPlayerActivity.PlaybackSnapshot;
import com.auras.orbit.player.OrbitPlayerActivity.StopReason;
import com.auras.orbit.player.PlaybackRequest;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.profile.LocalProfileStore.Profile;
import com.auras.orbit.ui.OrbitShellActivity;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Drives real Orbit Jellyfin UI and ExoPlayer against an isolated HTTPS test server. */
@RunWith(AndroidJUnit4.class)
public final class JellyfinUiPlayerInstrumentationTest {
    private static final String TARGET_PACKAGE = "com.auras.orbit.queuerender";
    private static final String PROFILE_PREFERENCES = "orbit_shell_local_profiles_v1";
    private static final String PROFILES_JSON_KEY = "profiles_json";
    private static final String ACTIVE_PROFILE_KEY = "active_profile_id";
    private static final String[] PROFILE_LIBRARY_CLEANUP_ORDER = {
            "collection_memberships", "collections", "episode_watch_states", "saved_titles",
            "playback_progress"
    };
    private static final String SCREENSHOT_DIR = "jellyfin-ui-player-fixture";
    private static final int PLAYER_TITLE_TEXT_COLOR = Color.rgb(243, 244, 241);
    private static final long UI_WAIT_MS = 15_000L;
    private static final long REQUEST_WAIT_MS = 20_000L;

    private Context target;
    private Context testContext;
    private SharedPreferences profilePreferences;
    private LocalLibraryStore libraryStore;
    private OrbitShellActivity shellActivity;
    private JellyfinFixtureServer fixture;
    private JellyfinCredentialStore credentials;
    private Connection previousSyntheticConnection;
    private String fixtureProfileId;
    private boolean fixtureLibraryScopeValidated;
    private String previousProfilesJson;
    private String previousActiveProfileId;
    private boolean hadProfilesJson;
    private boolean hadActiveProfileId;
    private boolean profileStateCaptured;
    private boolean television;
    private UiAutomation ui;
    private final ArrayList<String> layoutObservations = new ArrayList<>();

    @Before public void prepareDisposableOrbitTarget() throws Exception {
        target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        testContext = InstrumentationRegistry.getInstrumentation().getContext();
        assertEquals("Jellyfin UI fixture must use the disposable queueRender variant",
                TARGET_PACKAGE, target.getPackageName());
        profilePreferences = target.getSharedPreferences(PROFILE_PREFERENCES, Context.MODE_PRIVATE);
        hadProfilesJson = profilePreferences.contains(PROFILES_JSON_KEY);
        previousProfilesJson = profilePreferences.getString(PROFILES_JSON_KEY, null);
        hadActiveProfileId = profilePreferences.contains(ACTIVE_PROFILE_KEY);
        previousActiveProfileId = profilePreferences.getString(ACTIVE_PROFILE_KEY, null);
        profileStateCaptured = true;
        television = target.getPackageManager().hasSystemFeature("android.software.leanback");
        ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        AccessibilityServiceInfo serviceInfo = ui.getServiceInfo();
        assertNotNull("UI automation service information is available", serviceInfo);
        serviceInfo.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        ui.setServiceInfo(serviceInfo);

        LocalProfileStore profiles = new LocalProfileStore(target);
        Set<String> previousProfileIds = new HashSet<>();
        for (Profile profile : profiles.getProfiles()) previousProfileIds.add(profile.id);
        Profile active = profiles.createProfile("Jellyfin UI Fixture " + UUID.randomUUID());
        assertNotNull("the disposable package can create a local test profile", active);
        assertFalse("the fixture profile ID must not belong to an existing profile",
                previousProfileIds.contains(active.id));
        fixtureProfileId = active.id;
        profiles.selectProfile(fixtureProfileId);
        assertEquals("the test package selects its unique disposable playback profile",
                fixtureProfileId, profiles.getActiveProfileId());
        System.out.println("JELLYFIN_PROFILE_SETUP active=" + (active == null ? "<none>" : active.name)
                + " profiles=" + profiles.getProfiles().size()
                + " activeId=" + profiles.getActiveProfileId());

        libraryStore = ((OrbitApplication) target.getApplicationContext()).getLocalLibraryStore();
        assertNoLibraryRowsForProfile(fixtureProfileId);
        fixtureLibraryScopeValidated = true;

        credentials = new JellyfinCredentialStore(target);
        com.auras.orbit.jellyfin.JellyfinModels.Connection previous = credentials.load();
        if (previous != null) {
            assertEquals("existing target-package connection must be this synthetic fixture",
                    JellyfinFixtureServer.ACCESS_TOKEN, previous.accessToken);
            previousSyntheticConnection = previous;
            credentials.disconnect();
        }
        fixture = new JellyfinFixtureServer(testContext, television);
    }

    @After public void cleanFixtureConnectionAndTransport() throws Exception {
        try {
            if (shellActivity != null && !shellActivity.isFinishing()) {
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            }
        } finally {
            try {
                restoreFixtureConnectionState();
            } finally {
                try {
                    if (fixture != null) fixture.close();
                } finally {
                    try {
                        finishAndAwaitDestroyed(shellActivity);
                    } finally {
                        try {
                            cleanFixtureLibraryRows();
                        } finally {
                            restoreProfileState();
                        }
                    }
                }
            }
        }
    }

    private void restoreFixtureConnectionState() throws Exception {
        if (credentials == null) return;
        Connection connection = credentials.load();
        if (connection != null && JellyfinFixtureServer.ACCESS_TOKEN.equals(connection.accessToken)) {
            credentials.disconnect();
        }
        if (previousSyntheticConnection != null) credentials.save(previousSyntheticConnection);
    }

    private void restoreProfileState() {
        if (!profileStateCaptured || profilePreferences == null) return;
        SharedPreferences.Editor editor = profilePreferences.edit();
        if (hadProfilesJson) editor.putString(PROFILES_JSON_KEY, previousProfilesJson);
        else editor.remove(PROFILES_JSON_KEY);
        if (hadActiveProfileId) editor.putString(ACTIVE_PROFILE_KEY, previousActiveProfileId);
        else editor.remove(ACTIVE_PROFILE_KEY);
        assertTrue("Jellyfin fixture restores the original profile list and active selection",
                editor.commit());
    }

    private void assertNoLibraryRowsForProfile(String profileId) {
        SQLiteDatabase database = libraryStore.getReadableDatabase();
        for (String tableName : new String[]{
                "playback_progress", "saved_titles", "episode_watch_states", "collections",
                "collection_memberships"}) {
            try (android.database.Cursor cursor = database.rawQuery(
                    "SELECT COUNT(*) FROM \"" + tableName + "\" WHERE profile_id=?",
                    new String[]{profileId})) {
                assertTrue("library row count is available for " + tableName, cursor.moveToFirst());
                assertEquals("new fixture profile has no preexisting " + tableName + " rows",
                        0L, cursor.getLong(0));
            }
        }
    }

    private void cleanFixtureLibraryRows() {
        if (!fixtureLibraryScopeValidated || fixtureProfileId == null || libraryStore == null) return;
        SQLiteDatabase database = libraryStore.getWritableDatabase();
        database.beginTransaction();
        try {
            for (String tableName : PROFILE_LIBRARY_CLEANUP_ORDER) {
                database.delete(tableName, "profile_id=?", new String[]{fixtureProfileId});
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    @Test public void settingsMyMediaLibraryAndPlayerUseRealJellyfinPlayback() throws Exception {
        layoutObservations.clear();
        shellActivity = startNormalOrbitShell();
        confirmFixtureProfileAndAwaitShell();
        clickExact("Settings");
        clickExact("Connections");
        awaitExact("Connect server", UI_WAIT_MS);
        clickExact("Connect server");
        setTextByHint("Server URL", fixture.baseUrl());
        setTextByHint("Username", JellyfinFixtureServer.USERNAME);
        setTextByHint("Password", JellyfinFixtureServer.PASSWORD);
        clickExact("CONNECT");

        CapturedRequest authRequest = fixture.awaitRequest("POST",
                "/jellyfin/Users/AuthenticateByName", REQUEST_WAIT_MS);
        assertNotNull("Orbit UI must authenticate against the fixture; rejected TLS handshakes=" + fixture.rejectedTlsHandshakes() + ", I/O failures=" + fixture.ioFailures(), authRequest);
        CapturedRequest serverInfo = fixture.awaitRequest("GET",
                "/jellyfin/System/Info/Public", REQUEST_WAIT_MS);
        assertNotNull("Orbit UI must read the Jellyfin server's public display name", serverInfo);
        assertEquals("public Jellyfin server info returns successfully", 200, serverInfo.responseStatus);
        CapturedRequest validateRequest = fixture.awaitRequest("GET",
                "/jellyfin/Users/Me", REQUEST_WAIT_MS);
        assertNotNull("Orbit UI must validate the saved fixture account", validateRequest);
        assertEquals("fixture authentication returns success", 200, authRequest.responseStatus);
        assertEquals("fixture identity validation returns success", 200, validateRequest.responseStatus);
        awaitExact("Connected to Jellyfin", UI_WAIT_MS);
        SystemClock.sleep(2_500L);
        capture("settings-connections");
        assertNoCleartextConnectionSecret();

        CapturedRequest libraries = fixture.awaitRequest("GET", "/jellyfin/UserViews", REQUEST_WAIT_MS);
        assertNotNull("Orbit UI must query Jellyfin libraries", libraries);
        assertEquals("Jellyfin library response succeeds", 200, libraries.responseStatus);
        assertEquals("Jellyfin library requests include ChildCount", "ChildCount",
                libraries.queryParameter("Fields"));
        CapturedRequest continueWatching = fixture.awaitRequest("GET",
                "/jellyfin/UserItems/Resume", REQUEST_WAIT_MS);
        assertNotNull("Orbit UI must query Continue Watching", continueWatching);
        assertEquals("Continue Watching response succeeds", 200, continueWatching.responseStatus);
        CapturedRequest recentlyAdded = fixture.awaitRequest("GET", "/jellyfin/Items/Latest", REQUEST_WAIT_MS);
        assertNotNull("Orbit UI must query Recently Added", recentlyAdded);
        assertEquals("Recently Added response succeeds", 200, recentlyAdded.responseStatus);
        int expectedContinueWatchingVisibleCount = television ? 4 : 3;
        int expectedRecentlyAddedVisibleCount = television ? 6 : 4;
        assertEquals("the loopback response matches the device Continue Watching target",
                expectedContinueWatchingVisibleCount, fixture.continueWatchingItemCount());
        assertEquals("the loopback response matches the device Recently Added target",
                expectedRecentlyAddedVisibleCount, fixture.recentlyAddedItemCount());
        assertEquals("the My Media inventory stays at the two approved libraries",
                2, fixture.libraryCount());
        System.out.println("JELLYFIN_MY_MEDIA_MOCKUP_COUNTS device=" + (television ? "tv" : "phone")
                + " continueWatchingVisibleTarget=" + expectedContinueWatchingVisibleCount
                + " recentlyAddedVisibleTarget=" + expectedRecentlyAddedVisibleCount
                + " libraryCount=2");

        clickFirstAvailable("Library", "My Library");
        clickExact("My Media");
        awaitExact("My Media", UI_WAIT_MS);
        awaitExact("Living Room Server, Jellyfin · Alex, Connected", UI_WAIT_MS);
        awaitExact("Continue watching Silent Meridian, Series · S1 E4, 32% watched", UI_WAIT_MS);
        awaitExact("Continue watching Northbound, 2025, 78% watched", UI_WAIT_MS);
        awaitExact("Continue watching The Glass Sea, Series · S2 E2, 14% watched", UI_WAIT_MS);
        awaitExact("Play Amber Sky, 2026", UI_WAIT_MS);
        awaitExact("Play After the Tide, 2026", UI_WAIT_MS);
        awaitExact("Play Winter Line, 2025", UI_WAIT_MS);
        awaitExact("Play Harbor Lights, 2025", UI_WAIT_MS);
        if (television) {
            awaitExact("Continue watching Harbor Lights, Series · S1 E5, 61% watched", UI_WAIT_MS);
            awaitExact("Play Northbound, 2025", UI_WAIT_MS);
            awaitExact("Play The Glass Sea, 2024", UI_WAIT_MS);
        }
        SystemClock.sleep(2_500L);
        capture("my-media-top");
        scrollUntilVisible("Browse Libraries");
        scrollUntilVisible("Movies, 126 titles, open library");
        awaitExact("Movies, 126 titles, open library", UI_WAIT_MS);
        awaitExact("TV Shows, 48 series, open library", UI_WAIT_MS);
        clickExact("Movies, 126 titles, open library");
        awaitExact("Movies", UI_WAIT_MS);
        if (!television) {
            awaitExact("Browse and play videos from this server library", UI_WAIT_MS);
        }
        CapturedRequest libraryRequest = fixture.awaitRequest("GET", "/jellyfin/Items", REQUEST_WAIT_MS);
        assertNotNull("opening a server library must request its items", libraryRequest);
        assertEquals("the selected Jellyfin library request succeeds", 200, libraryRequest.responseStatus);
        assertEquals("opening Movies sends its identifier through Jellyfin ParentId",
                JellyfinFixtureServer.MOVIES_LIBRARY_ID, libraryRequest.queryParameter("ParentId"));
        JSONArray selectedMovieItems = new JSONObject(libraryRequest.responseBody).getJSONArray("Items");
        assertEquals("Movies returns the device's expected movie count", television ? 3 : 2,
                selectedMovieItems.length());
        for (int index = 0; index < selectedMovieItems.length(); index++) {
            assertEquals("the Movies parent returns Movie items",
                    "Movie", selectedMovieItems.getJSONObject(index).getString("Type"));
        }
        scrollToTop();
        scrollUntilVisible("Amber Sky");
        awaitExact("Amber Sky", UI_WAIT_MS);
        AccessibilityNodeInfo movieLibraryTile = awaitExact("Play Amber Sky, 2026", UI_WAIT_MS);
        android.graphics.Rect movieLibraryTileBounds = new android.graphics.Rect();
        movieLibraryTile.getBoundsInScreen(movieLibraryTileBounds);
        float density = target.getResources().getDisplayMetrics().density;
        float tileWidthDp = movieLibraryTileBounds.width() / density;
        float tileHeightDp = movieLibraryTileBounds.height() / density;
        capture("selected-library");
        System.out.println("JELLYFIN_MOVIE_LIBRARY_TILE_NODE class="
                + movieLibraryTile.getClassName() + " label=" + movieLibraryTile.getContentDescription()
                + " text=" + movieLibraryTile.getText() + " density=" + density
                + " bounds=" + movieLibraryTileBounds.toShortString()
                + " widthDp=" + tileWidthDp + " heightDp=" + tileHeightDp);
        dumpAccessibilityNode(movieLibraryTile, "JELLYFIN_MOVIE_LIBRARY_TILE_CHILD", 0, 3);
        assertEquals("the compact poster keeps its complete title and year in the accessibility label",
                "Play Amber Sky, 2026", String.valueOf(movieLibraryTile.getContentDescription()));
        assertTrue("a Jellyfin Movie remains a compact poster tile (width <= 120dp; actual "
                        + tileWidthDp + "dp)", tileWidthDp <= 120f);
        assertTrue("a Jellyfin Movie remains a compact poster tile (height <= 190dp; actual "
                        + tileHeightDp + "dp)", tileHeightDp <= 190f);
        System.out.println("JELLYFIN_MOVIE_LIBRARY_TILE_BOUNDS widthDp=" + tileWidthDp
                + " heightDp=" + tileHeightDp);

        clickExact("Amber Sky");
        awaitExact("Play", UI_WAIT_MS);
        awaitExact("Overview", UI_WAIT_MS);
        assertSelectedTitleRuntime(2026, "Runtime <1 min");
        CapturedRequest poster = fixture.awaitRequest("GET", "/jellyfin/Items/"
                + JellyfinFixtureServer.ITEM_ID + "/Images/Primary", REQUEST_WAIT_MS);
        assertNotNull("title detail artwork must load from Jellyfin", poster);
        assertEquals("Jellyfin poster response succeeds", 200, poster.responseStatus);
        assertEquals("Jellyfin sends the complete synthetic poster", fixture.posterBytes(), poster.responseBytes);
        capture("title-details");

        System.out.println("JELLYFIN_UI_PHASE play-action");
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.app.Instrumentation.ActivityMonitor playerMonitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        OrbitPlayerActivity playerActivity = null;
        try {
            clickExact("Play");
            Activity startedPlayer = instrumentation.waitForMonitorWithTimeout(
                    playerMonitor, UI_WAIT_MS);
            assertNotNull("the title Play action starts OrbitPlayerActivity", startedPlayer);
            assertTrue("the title Play action opens the Orbit player",
                    startedPlayer instanceof OrbitPlayerActivity);
            playerActivity = (OrbitPlayerActivity) startedPlayer;
        } finally {
            instrumentation.removeMonitor(playerMonitor);
        }
        CapturedRequest stream = fixture.awaitRequest("GET", "/jellyfin/Videos/"
                + JellyfinFixtureServer.ITEM_ID + "/stream", REQUEST_WAIT_MS);
        assertNotNull("the normal title Play action must request the selected Jellyfin stream", stream);
        assertEquals("the fixture returns a playable video response", 200, stream.responseStatus);
        assertEquals("the fixture serves the complete test-only MP4", fixture.videoBytes(), stream.responseBytes);
        assertFixtureAuthorization(stream);
        assertFalse("the stream URL must not carry a credential query parameter",
                stream.target.toLowerCase(java.util.Locale.ROOT).contains("api_key"));

        CapturedRequest started = fixture.awaitRequest("POST", "/jellyfin/Sessions/Playing",
                REQUEST_WAIT_MS);
        assertNotNull("Media3 playback start must reach the Jellyfin observer", started);
        assertEquals("the fixture accepts the playback start event", 200, started.responseStatus);
        assertSessionEvent(started, JellyfinFixtureServer.ITEM_ID, false);
        JSONObject startedBody = started.jsonBody();
        long startedPositionTicks = startedBody.getLong("PositionTicks");
        dismissFullscreenPromptIfVisible();

        // Let the transient "Preparing Jellyfin playback…" toast expire before the TV focus capture.
        // This stays inside the player's 5.5s control-visibility window.
        if (television) SystemClock.sleep(2_500L);

        // Check TV directional focus before the progress wait can outlast the controls timeout.
        assertTvFocusedTransportMatchesMockup(playerActivity);

        long replayMinimumPositionTicks = Math.max(startedPositionTicks, 10_000_000L);
        CapturedRequest firstProgress = awaitProgressAdvancingBeyond(
                replayMinimumPositionTicks, REQUEST_WAIT_MS + 5_000L);
        assertNotNull("real player playback must produce an observer progress event", firstProgress);
        assertEquals("the fixture accepts the first playback progress event", 200,
                firstProgress.responseStatus);
        assertSessionEvent(firstProgress, JellyfinFixtureServer.ITEM_ID, false);
        long firstProgressPositionTicks = firstProgress.jsonBody().getLong("PositionTicks");
        assertTrue("first playback progress follows the start position",
                firstProgressPositionTicks > startedPositionTicks);
        if (television && findExact("Pause playback") == null) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
            awaitExact("Pause playback", UI_WAIT_MS);
        }
        awaitExact(television ? "≋  Sources · 1" : "Sources · 1", UI_WAIT_MS);
        SystemClock.sleep(350L);
        capture("player-playing");
        assertTrue("Replay is exercised after playback has advanced beyond one second",
                firstProgressPositionTicks > 10_000_000L);
        int requestCountBeforeReplay = fixture.requests().size();
        tapControlCenter("Replay from beginning");
        assertPlaybackAccessibilityState(true);
        CapturedRequest replayProgress = awaitProgressAtOrBefore(
                requestCountBeforeReplay, 0L, REQUEST_WAIT_MS);
        assertNotNull("tapping Replay must report a playback position of zero",
                replayProgress);
        long replayPositionTicks = replayProgress.jsonBody().getLong("PositionTicks");
        assertEquals("Replay resets the playback observer position exactly to zero",
                0L, replayPositionTicks);
        System.out.println("JELLYFIN_PLAYER_REPLAY_POSITION device="
                + (television ? "tv" : "phone") + " before=" + firstProgressPositionTicks
                + " after=" + replayPositionTicks);
        awaitExact("Stop playback and return to title details", UI_WAIT_MS);
        assertPlayerControlsMatchMockup(playerActivity);
        assertPlaybackAccessibilityState(true);
        if (!television) assertPrimaryTransportVisualState(false, "playing");
        clickExact("Pause playback");
        awaitExact("Resume playback", UI_WAIT_MS);
        assertPlaybackAccessibilityState(false);
        assertPrimaryTransportVisualState(television, "paused");
        clickExact("Resume playback");
        awaitExact("Pause playback", UI_WAIT_MS);
        assertPlaybackAccessibilityState(true);
        assertPrimaryTransportVisualState(television, "playing");
        if (television) {
            // TV now has dedicated cycling controls rather than a settings dialog.
            clickExact("Speed 1×");
            awaitExact("Speed 1.25×", UI_WAIT_MS);
            clickExact("Speed 1.25×");
            awaitExact("Speed 1.5×", UI_WAIT_MS);
            clickExact("Fit");
            awaitExact("Fill", UI_WAIT_MS);
            clickExact("Fill");
            awaitExact("Zoom", UI_WAIT_MS);
        } else {
            assertEquals("phone player removes the settings button", null,
                    findExact("Player settings"));
            clickExact("1×");
            awaitExact("1.25×", UI_WAIT_MS);
            clickExact("1.25×");
            awaitExact("1.5×", UI_WAIT_MS);
            clickExact("Fit");
            awaitExact("Fill", UI_WAIT_MS);
            clickExact("Fill");
            awaitExact("Zoom", UI_WAIT_MS);
            clickExact("Move subtitles later by 0.25 seconds");
            awaitExact("Subtitle delay, +0.25 seconds", UI_WAIT_MS);
            clickExact("Move subtitles earlier by 0.25 seconds");
            awaitExact("Subtitle delay, at video timing", UI_WAIT_MS);
            SystemClock.sleep(300L);
            capture("player-inline-controls");
        }

        CapturedRequest progress = awaitProgressAdvancingBeyond(
                firstProgressPositionTicks, REQUEST_WAIT_MS);
        assertNotNull("real playback progress must advance across successive observer events", progress);
        assertEquals("the fixture accepts the playback progress event", 200, progress.responseStatus);
        assertSessionEvent(progress, JellyfinFixtureServer.ITEM_ID, false);
        JSONObject progressBody = progress.jsonBody();
        long progressPositionTicks = progressBody.getLong("PositionTicks");
        assertTrue("playback position advances after the start event",
                firstProgressPositionTicks > startedPositionTicks);
        assertTrue("successive progress events report strictly advancing playback position",
                progressPositionTicks > firstProgressPositionTicks);

        tapBackControlCenterWhenVisible();
        CapturedRequest stopped = fixture.awaitRequest("POST",
                "/jellyfin/Sessions/Playing/Stopped", REQUEST_WAIT_MS);
        assertNotNull("leaving the real player must stop the Jellyfin session", stopped);
        assertEquals("the fixture accepts the playback stop event", 200, stopped.responseStatus);
        assertSessionEvent(stopped, JellyfinFixtureServer.ITEM_ID, true);
        JSONObject stoppedBody = stopped.jsonBody();
        assertFalse("user exit is reported as a successful stop", stoppedBody.getBoolean("Failed"));
        long stoppedPositionTicks = stoppedBody.getLong("PositionTicks");
        assertTrue("stopped position advances beyond the last progress event",
                stoppedPositionTicks > progressPositionTicks);

        System.out.println("JELLYFIN_PLAYER_OBSERVER_POSITIONS device=" + (television ? "tv" : "phone")
                + " start=" + startedPositionTicks + " firstProgress=" + firstProgressPositionTicks
                + " progress=" + progressPositionTicks + " stop=" + stoppedPositionTicks);
        logLayoutObservations();
        assertTrue("fixture requests contain authenticated API and media calls",
                fixture.requests().size() >= 9);
        System.out.println("JELLYFIN_UI_PLAYER_ACCEPTED_TEST_DEVICE="
                + (television ? "tv" : "phone")
                + " requests=" + fixture.requests().size()
                + " videoBytes=" + fixture.videoBytes()
                + " posterBytes=" + fixture.posterBytes()
                + " rejectedTls=" + fixture.rejectedTlsHandshakes()
                + " ioFailures=" + fixture.ioFailures()
                + " streamStatus=" + stream.responseStatus
                + " startPositionTicks=" + startedPositionTicks
                + " firstProgressPositionTicks=" + firstProgressPositionTicks
                + " progressPositionTicks=" + progressPositionTicks
                + " stopPositionTicks=" + stoppedPositionTicks
                + " events=started,progress,stopped screenshots=" + screenshotNames());
    }

    @Test public void phoneSeriesToolbarContainsDynamicLabelsAndPreservesTitleSpace() throws Exception {
        org.junit.Assume.assumeFalse("phone toolbar is handheld-only", television);
        shellActivity = startNormalOrbitShell();
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity activity = null;
        try {
            String title = "Dexter: Resurrection — Long Series Fixture";
            PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(
                    "phone-toolbar-series", "fixture", title, "Series", "2026", "", "");
            ArrayList<PlaybackRequest.Source> sources = new ArrayList<>();
            for (int i=0; i<123; i++) {
                sources.add(new PlaybackRequest.Source("toolbar-source-"+i,
                        "Synthetic source "+i, fixture.directMp4Url(), "video/mp4",
                        Collections.emptyMap(), Collections.emptyList()));
            }
            PlaybackRequest.QueueItem next = new PlaybackRequest.QueueItem("toolbar-next", media,
                    new PlaybackRequest.EpisodeMetadata("toolbar-e2", "A second episode",1,2),
                    Collections.singletonList(sources.get(0)),sources.get(0).id,Collections.emptyList());
            PlaybackRequest request = new PlaybackRequest(fixtureProfileId, observerKey, media,
                    new PlaybackRequest.EpisodeMetadata("toolbar-e1","A Beating Heart — Long Episode Fixture",1,1),
                    sources,sources.get(0).id,Collections.emptyList(),Collections.singletonList(next),0L);
            activity = startDirectFixturePlayer(request);
            assertTrue("synthetic series plays",observer.awaitStarted(UI_WAIT_MS));
            awaitSnapshotState(observer,true,UI_WAIT_MS);
            clickExact("Pause playback");
            awaitSnapshotState(observer,false,UI_WAIT_MS);
            awaitExact("Sources · 123",UI_WAIT_MS);
            clickExact("1×");
            awaitExact("1.25×",UI_WAIT_MS);
            clickExact("Screen fit is Fit. Tap to cycle screen fit.");
            awaitExact("Screen fit is Fill. Tap to cycle screen fit.",UI_WAIT_MS);
            clickExact("Move subtitles earlier by 0.25 seconds");
            awaitExact("Subtitle delay, −0.25 seconds",UI_WAIT_MS);
            OrbitPlayerActivity current = activity;
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (String field : new String[]{"sourcesButton","captionsButton","phonePlaybackSpeedButton",
                        "phoneScreenFitButton","pictureInPictureButton"}) {
                    android.widget.TextView button = (android.widget.TextView) toolbarField(current,field);
                    if (button == null) continue;
                    assertTrue(field+" touch target height",button.getHeight()>=dpPixels(48));
                    assertTrue(field+" touch target width",button.getWidth()>=dpPixels(48));
                    assertTrue(field+" left padding survives background replacement",
                            button.getPaddingLeft()>=dpPixels(6));
                    assertTrue(field+" right padding survives background replacement",
                            button.getPaddingRight()>=dpPixels(6));
                    if (button.getText().length()>0) {
                        float textWidth=button.getPaint().measureText(button.getText().toString());
                        assertTrue(field+" text and compound icon fit with padding",
                                textWidth<=button.getWidth()-button.getCompoundPaddingLeft()
                                        -button.getCompoundPaddingRight()+1);
                    }
                }
                android.widget.TextView titleView=(android.widget.TextView)toolbarField(current,"titleView");
                android.widget.TextView episodeView=(android.widget.TextView)toolbarField(current,"episodeView");
                assertTrue("title has meaningful reserved width",titleView.getWidth()>=dpPixels(150));
                android.widget.LinearLayout header=(android.widget.LinearLayout)toolbarField(current,"topBar");
                assertEquals("single-row on the 923dp phone",android.widget.LinearLayout.HORIZONTAL,header.getOrientation());
                assertTrue("episode has meaningful reserved width",episodeView.getWidth()>=dpPixels(150));
                assertNotNull("Next episode is present",toolbarField(current,"nextEpisodeButton"));
                android.widget.TextView delay=(android.widget.TextView)toolbarField(current,"phoneSubtitleDelayValue");
                assertTrue("timing value reserves largest signed number",
                        delay.getWidth()>=delay.getPaint().measureText("−10.00s")+dpPixels(10));
            });
            SystemClock.sleep(2200L);
            capture("icon-series-toolbar");
        } finally {
            finishTestPlayer(activity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    private Object toolbarField(OrbitPlayerActivity activity,String name) {
        try {
            java.lang.reflect.Field field=OrbitPlayerActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(activity);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(name,error);
        }
    }

    @Test public void directHeaderlessMp4ScrubShowsFramesAndClearsThemOnRelease() throws Exception {
        org.junit.Assume.assumeFalse("seek-frame preview is phone-only", television);
        shellActivity = startNormalOrbitShell();
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity playerActivity = null;
        try {
            PlaybackRequest request = directFixtureRequest(observerKey, "preview-item",
                    "Direct Preview Fixture", "direct-preview-fixture");
            playerActivity = startDirectFixturePlayer(request);
            assertTrue("the direct MP4 test stream starts Orbit Player",
                    observer.awaitStarted(UI_WAIT_MS));
            PlaybackSnapshot ready = awaitSnapshotDuration(observer, UI_WAIT_MS);
            assertTrue("the direct MP4 reports a positive duration", ready.durationMs > 0L);
            awaitExact("Playback timeline", UI_WAIT_MS);
            awaitSnapshotState(observer, true, UI_WAIT_MS);
            clickExact("Pause playback");
            awaitSnapshotState(observer, false, UI_WAIT_MS);

            Rect timeline = visibleBounds("Playback timeline");
            Rect screen = playerWindowBounds(UI_WAIT_MS);
            Rect play = visibleBounds("Resume playback");
            Rect rewind = visibleBounds("Rewind 10 seconds");
            Rect forward = visibleBounds("Forward 10 seconds");
            assertTrue("transport is centered horizontally",
                    Math.abs(play.centerX() - screen.centerX()) <= dpPixels(2));
            assertTrue("transport is symmetric",
                    Math.abs((play.centerX() - rewind.centerX()) - (forward.centerX() - play.centerX()))
                            <= dpPixels(2));
            assertTrue("timeline is close to the bottom edge",
                    screen.bottom - timeline.bottom <= dpPixels(24));
            capture("redesigned-player");
            int y = timeline.centerY();
            float firstTargetX = timeline.left + Math.round(timeline.width() * 0.25f);
            float secondTargetX = timeline.left + Math.round(timeline.width() * 0.72f);
            long downTime = SystemClock.uptimeMillis();
            injectMotionEvent(MotionEvent.ACTION_DOWN, firstTargetX, y, downTime, downTime,
                    "seek-preview scrub start");
            injectMotionEvent(MotionEvent.ACTION_MOVE, firstTargetX, y, downTime,
                    SystemClock.uptimeMillis() + 20L, "first seek-preview target");
            AccessibilityNodeInfo firstFrame = awaitExact("Video frame at seek target", UI_WAIT_MS);
            Rect firstPreview = awaitExpandedPhonePreview(UI_WAIT_MS);
            assertTrue("preview follows first seek position", Math.abs(firstPreview.centerX() - firstTargetX) <= dpPixels(20));
            assertTrue("preview stays above timeline", firstPreview.bottom <= timeline.top);
            capture("redesigned-seek-preview");
            String firstTargetTime = previewTargetTime(firstFrame);
            assertFalse("the first frame exposes a target-time label", firstTargetTime.isEmpty());

            SystemClock.sleep(450L);
            long secondMoveTime = Math.max(SystemClock.uptimeMillis(), downTime + 40L);
            injectMotionEvent(MotionEvent.ACTION_MOVE, secondTargetX, y, downTime, secondMoveTime,
                    "second seek-preview target");
            String secondTargetTime = awaitDifferentPreviewTargetTime(firstTargetTime, UI_WAIT_MS);
            assertFalse("moving the scrubber changes the displayed seek target",
                    firstTargetTime.equals(secondTargetTime));
            Rect secondPreview = awaitExpandedPhonePreview(UI_WAIT_MS);
            assertTrue("preview moves with the scrubber", secondPreview.centerX() > firstPreview.centerX());
            assertTrue("preview remains inside the phone window", screen.contains(secondPreview));

            long upTime = Math.max(SystemClock.uptimeMillis(), secondMoveTime + 20L);
            injectMotionEvent(MotionEvent.ACTION_UP, secondTargetX, y, downTime, upTime,
                    "seek-preview scrub release");
            long clearDeadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
            while (findExact("Video frame at seek target") != null
                    && SystemClock.elapsedRealtime() < clearDeadline) {
                SystemClock.sleep(40L);
            }
            assertEquals("the preview frame disappears when scrubbing ends", null,
                    findExact("Video frame at seek target"));

            PlaybackSnapshot beforeDoubleTap = awaitSnapshotPosition(observer,
                    ready.durationMs * 65L / 100L, UI_WAIT_MS);
            assertNotNull("the scrub leaves the paused fixture far enough into the video to rewind",
                    beforeDoubleTap);
            assertTrue("the fixture position permits a full ten-second rewind",
                    beforeDoubleTap.positionMs >= 10_000L);
            OrbitPlayerActivity gesturePlayer = playerActivity;
            setPlayerControlsVisibleForAcceptance(gesturePlayer, false);
            awaitPhonePlayerControlsHidden(UI_WAIT_MS);
            Rect playerBounds = playerWindowBounds(UI_WAIT_MS);
            float leftGestureX = playerBounds.left + playerBounds.width() * 0.20f;
            float gestureY = playerBounds.top + playerBounds.height() * 0.50f;
            injectDoubleTap(leftGestureX, gestureY, "left-side rewind gesture");
            PlaybackSnapshot rewound = awaitPausedPositionNear(observer,
                    Math.max(0L, beforeDoubleTap.positionMs - 10_000L), UI_WAIT_MS);
            assertNotNull("left-side double-tap moves playback backward", rewound);
            assertTrue("left-side double-tap rewinds approximately ten seconds",
                    Math.abs((beforeDoubleTap.positionMs - rewound.positionMs) - 10_000L) <= 1_500L);

            setPlayerControlsVisibleForAcceptance(gesturePlayer, false);
            awaitPhonePlayerControlsHidden(UI_WAIT_MS);
            playerBounds = playerWindowBounds(UI_WAIT_MS);
            float rightGestureX = playerBounds.left + playerBounds.width() * 0.80f;
            gestureY = playerBounds.top + playerBounds.height() * 0.50f;
            injectDoubleTap(rightGestureX, gestureY, "right-side advance gesture");
            PlaybackSnapshot advanced = awaitPausedPositionNear(observer,
                    Math.min(ready.durationMs, rewound.positionMs + 10_000L), UI_WAIT_MS);
            assertNotNull("right-side double-tap moves playback forward", advanced);
            assertTrue("right-side double-tap advances approximately ten seconds",
                    Math.abs((advanced.positionMs - rewound.positionMs) - 10_000L) <= 1_500L);
            System.out.println("JELLYFIN_DIRECT_MP4_PREVIEW_ACCEPTED first=" + firstTargetTime
                    + " second=" + secondTargetTime + " released=true"
                    + " doubleTapBefore=" + beforeDoubleTap.positionMs
                    + " afterLeft=" + rewound.positionMs + " afterRight=" + advanced.positionMs);
        } finally {
            finishTestPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    @Test public void linkDiscoveryWaitsForCompletionBeforeSelectingHighestQuality() throws Exception {
        verifyDeferredLinkGate(false);
    }

    @Test public void skipLinkLoadingCancelsDiscoveryAndRejectsLateResults() throws Exception {
        verifyDeferredLinkGate(true);
    }

    @Test public void tvDiscoveryFailureRetryAndBackCancel() throws Exception {
        org.junit.Assume.assumeTrue(television);
        shellActivity = startNormalOrbitShell();
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch firstRelease = new CountDownLatch(1);
        final CountDownLatch retryStarted = new CountDownLatch(1);
        final CountDownLatch retryRelease = new CountDownLatch(1);
        final CountDownLatch retryCancelled = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        final String id = "discovery-failure-" + UUID.randomUUID();
        final com.auras.orbit.providers.MediaProvider provider = new com.auras.orbit.providers.MediaProvider() {
            @Override public com.auras.orbit.providers.ProviderDescriptor descriptor() {
                return new com.auras.orbit.providers.ProviderDescriptor(id, "Retry Fixture",
                        false, false, false, true, false);
            }
            @Override public String profileScopeId() { return fixtureProfileId; }
            @Override public boolean isRegistrationCurrent() { return true; }
            @Override public com.auras.orbit.providers.ProviderLinkResult resolveLinks(
                    String payload, boolean casting, LinkProgressListener listener) throws Exception {
                if (calls.incrementAndGet() == 1) {
                    firstStarted.countDown();
                    if (!firstRelease.await(30, TimeUnit.SECONDS)) throw new AssertionError("first gate timed out");
                } else {
                    retryStarted.countDown();
                    try {
                        if (!retryRelease.await(30, TimeUnit.SECONDS)) throw new AssertionError("retry gate timed out");
                    } catch (InterruptedException expected) { retryCancelled.countDown(); }
                }
                return new com.auras.orbit.providers.ProviderLinkResult(false,
                        Collections.emptyList(), Collections.emptyList(), "Fixture has no links");
            }
        };
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.app.Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        OrbitPlayerActivity activity = null;
        try {
            PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(id, id,
                    "A very long episode series title used to exercise the discovery layout",
                    "Series", "2026", "", "");
            PlaybackRequest.EpisodeMetadata episode = new PlaybackRequest.EpisodeMetadata(
                    "episode-1", "A long episode title for the fixture", 2, 5);
            target.startActivity(OrbitPlayerActivity.createDeferredProviderPlaybackIntent(
                    target, fixtureProfileId, provider, "fixture-data", media, episode, 0L,
                    (profile, candidate) -> fixtureProfileId.equals(profile) && candidate == provider)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            activity = (OrbitPlayerActivity) instrumentation.waitForMonitorWithTimeout(monitor, UI_WAIT_MS);
            assertNotNull(activity);
            assertTrue(firstStarted.await(UI_WAIT_MS, TimeUnit.MILLISECONDS));
            final OrbitPlayerActivity launched = activity;
            awaitExact("Skip Loading (0)", UI_WAIT_MS);
            awaitDiscoveryFocus(launched, "player_discovery_back");
            instrumentation.runOnMainSync(() -> {
                View screen = launched.findViewById(android.R.id.content).findViewWithTag("player_tv_link_discovery");
                View skip = screen.findViewWithTag("player_skip_link_loading");
                View back = screen.findViewWithTag("player_discovery_back");
                assertFalse(skip.isEnabled());
                assertTrue(back.hasFocus());
            });
            firstRelease.countDown();
            awaitExact("Retry", UI_WAIT_MS);
            awaitExact("No links found", UI_WAIT_MS);
            awaitDiscoveryFocus(launched, "player_discovery_retry");
            instrumentation.runOnMainSync(() -> assertEquals("player_discovery_retry",
                    launched.getCurrentFocus().getTag()));
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue("Retry starts a new lookup", retryStarted.await(UI_WAIT_MS, TimeUnit.MILLISECONDS));
            awaitExact("Skip Loading (0)", UI_WAIT_MS);
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            assertTrue("Back cancels outstanding provider work", retryCancelled.await(UI_WAIT_MS, TimeUnit.MILLISECONDS));
            assertEquals("exactly two lookups", 2, calls.get());
            finishAndAwaitDestroyed(launched);
        } finally {
            firstRelease.countDown();
            retryRelease.countDown();
            finishTestPlayer(activity);
            instrumentation.removeMonitor(monitor);
        }
    }

    private void awaitDiscoveryFocus(OrbitPlayerActivity activity, String expectedTag) {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        long deadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
        AtomicReference<String> actual = new AtomicReference<>();
        do {
            instrumentation.runOnMainSync(() -> {
                View focused = activity.getCurrentFocus();
                actual.set(activity.hasWindowFocus() && focused != null
                        ? String.valueOf(focused.getTag()) : "window not focused");
            });
            if (expectedTag.equals(actual.get())) return;
            SystemClock.sleep(40L);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertEquals("Discovery action receives focus without injected navigation", expectedTag, actual.get());
    }

    private void verifyDeferredLinkGate(boolean skip) throws Exception {
        shellActivity = startNormalOrbitShell();
        final CountDownLatch first = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch cancelled = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        final String id = "link-gate-" + UUID.randomUUID();
        final String uri = fixture.directMp4Url();
        final com.auras.orbit.providers.ProviderLinkCandidate low =
                new com.auras.orbit.providers.ProviderLinkCandidate("low", "Low", "Fixture",
                        uri, "", 360, "VIDEO", "", Collections.emptyMap());
        final com.auras.orbit.providers.ProviderLinkCandidate high =
                new com.auras.orbit.providers.ProviderLinkCandidate("high", "High", "Fixture",
                        uri, "", 1080, "VIDEO", "", Collections.singletonMap("X-Fixture-Mirror", "high"));
        final com.auras.orbit.providers.MediaProvider provider = new com.auras.orbit.providers.MediaProvider() {
            @Override public com.auras.orbit.providers.ProviderDescriptor descriptor() {
                return new com.auras.orbit.providers.ProviderDescriptor(id, "Link Gate Fixture",
                        false, false, false, true, false);
            }
            @Override public String profileScopeId() { return fixtureProfileId; }
            @Override public boolean isRegistrationCurrent() { return true; }
            @Override public com.auras.orbit.providers.ProviderLinkResult resolveLinks(
                    String payload, boolean casting, LinkProgressListener listener) throws Exception {
                try {
                    listener.onProgress(new com.auras.orbit.providers.ProviderLinkResult(false,
                            Collections.singletonList(low), Collections.emptyList(), ""));
                    first.countDown();
                    try {
                        if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("fixture gate timed out");
                    } catch (InterruptedException expected) {
                        cancelled.countDown();
                    }
                    // Deliberately publish after cancellation to exercise late-callback rejection.
                    com.auras.orbit.providers.ProviderLinkResult terminal =
                            new com.auras.orbit.providers.ProviderLinkResult(true,
                                    java.util.Arrays.asList(low, high), Collections.emptyList(), "");
                    listener.onProgress(terminal);
                    return terminal;
                } finally { finished.countDown(); }
            }
        };
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.app.Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        OrbitPlayerActivity activity = null;
        try {
            PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(id, id,
                    "Link Gate Fixture", "Movie", "2026", "", "");
            target.startActivity(OrbitPlayerActivity.createDeferredProviderPlaybackIntent(
                    target, fixtureProfileId, provider, "fixture-data", media, null, 0L,
                    (profile, candidate) -> fixtureProfileId.equals(profile) && candidate == provider)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            activity = (OrbitPlayerActivity) instrumentation.waitForMonitorWithTimeout(monitor, UI_WAIT_MS);
            assertNotNull(activity);
            assertTrue("provider publishes first source", first.await(UI_WAIT_MS, TimeUnit.MILLISECONDS));
            final OrbitPlayerActivity launched = activity;
            java.lang.reflect.Field requestField = OrbitPlayerActivity.class.getDeclaredField("request");
            java.lang.reflect.Field playerField = OrbitPlayerActivity.class.getDeclaredField("player");
            requestField.setAccessible(true);
            playerField.setAccessible(true);
            awaitExact("Skip Loading (1)", UI_WAIT_MS);
            instrumentation.runOnMainSync(() -> {
                try {
                    assertEquals("no playback request before handoff", null, requestField.get(launched));
                    assertEquals("no decoder before handoff", null, playerField.get(launched));
                } catch (IllegalAccessException e) { throw new AssertionError(e); }
            });
            if (television) {
                awaitDiscoveryFocus(launched, "player_skip_link_loading");
                instrumentation.runOnMainSync(() -> {
                    View screen = launched.findViewById(android.R.id.content)
                            .findViewWithTag("player_tv_link_discovery");
                    assertNotNull("TV discovery uses the cinematic screen", screen);
                    android.widget.TextView counter = screen.findViewWithTag("player_discovery_count");
                    android.widget.TextView providerStatus = screen.findViewWithTag("player_discovery_provider_status");
                    android.widget.TextView quality = screen.findViewWithTag("player_discovery_qualities");
                    View skipButton = screen.findViewWithTag("player_skip_link_loading");
                    View back = screen.findViewWithTag("player_discovery_back");
                    assertTrue(counter.getText().toString().startsWith("1 link found"));
                    assertTrue(providerStatus.getText().toString().contains("1 link"));
                    assertTrue(quality.getText().toString().contains("360p"));
                    assertTrue("skip is available and focused", skipButton.isEnabled() && skipButton.hasFocus());
                    assertEquals(skipButton.getWidth(), back.getWidth());
                    assertEquals(skipButton.getHeight(), back.getHeight());
                    Rect screenBounds = new Rect();
                    assertTrue(screen.getGlobalVisibleRect(screenBounds));
                    for (View visible : new View[]{counter, providerStatus, quality, skipButton, back}) {
                        Rect bounds = new Rect();
                        assertTrue(visible.getGlobalVisibleRect(bounds));
                        assertTrue("discovery element fits screen", screenBounds.contains(bounds));
                    }
                });
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
                instrumentation.runOnMainSync(() -> assertEquals("player_discovery_back",
                        launched.getCurrentFocus().getTag()));
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
                instrumentation.runOnMainSync(() -> assertEquals("player_skip_link_loading",
                        launched.getCurrentFocus().getTag()));
                SystemClock.sleep(1200L);
                instrumentation.waitForIdleSync();
                capture(skip ? "discovery-skip" : "discovery-complete");
            } else {
                instrumentation.runOnMainSync(() -> assertEquals(null,
                        launched.findViewById(android.R.id.content).findViewWithTag("player_tv_link_discovery")));
            }
            if (skip) {
                if (television) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
                else clickPlayerViewField(launched, "skipLinkLoadingButton");
                assertTrue("worker receives cancellation", cancelled.await(UI_WAIT_MS, TimeUnit.MILLISECONDS));
            } else {
                release.countDown();
            }
            assertTrue("fixture finishes", finished.await(UI_WAIT_MS, TimeUnit.MILLISECONDS));
            final AtomicReference<PlaybackRequest> actual = new AtomicReference<>();
            final AtomicReference<Boolean> playing = new AtomicReference<>(false);
            long deadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
            do {
                instrumentation.runOnMainSync(() -> {
                    try {
                        actual.set((PlaybackRequest) requestField.get(launched));
                        ExoPlayer player = (ExoPlayer) playerField.get(launched);
                        playing.set(player != null && player.isPlaying());
                    } catch (IllegalAccessException e) { throw new AssertionError(e); }
                });
                if (Boolean.TRUE.equals(playing.get())) break;
                SystemClock.sleep(50);
            } while (SystemClock.elapsedRealtime() < deadline);
            assertNotNull("playback request after handoff", actual.get());
            assertTrue("real player starts fixture media", playing.get());
            assertEquals("frozen source count", skip ? 1 : 2, actual.get().sources.size());
            assertEquals("selected source quality", skip ? "provider-source-0" : "provider-source-1",
                    actual.get().getDefaultSource().id);
            if (!skip) assertEquals("natural completion does not cancel provider", 1L, cancelled.getCount());
            System.out.println("LINK_GATE_ACCEPTED skip=" + skip + " sources=" + actual.get().sources.size());
        } finally {
            release.countDown();
            finishTestPlayer(activity);
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test public void completedQueuedEpisodesAreWatchedWhenPlayerExitsDuringTheNextEpisode()
            throws Exception {
        shellActivity = startNormalOrbitShell();
        String seriesId = "fixture-completed-episode-watch-state";
        String firstEpisodeId = "fixture-completed-episode-watch-s01e01";
        String secondEpisodeId = "fixture-completed-episode-watch-s01e02";
        String thirdEpisodeId = "fixture-completed-episode-watch-s01e03";
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity playerActivity = null;
        try {
            PlaybackRequest request = queuedEpisodeWatchStateRequest(observerKey, seriesId,
                    firstEpisodeId, secondEpisodeId, thirdEpisodeId);
            playerActivity = startDirectFixturePlayer(request);
            PlaybackSnapshot first = awaitPlayingEpisode(observer, firstEpisodeId, UI_WAIT_MS);
            assertTrue("the first fixture episode has a known duration", first.durationMs > 0L);

            seekCurrentPlaybackToEnd(playerActivity);
            PlaybackSnapshot second = awaitPlayingEpisode(observer, secondEpisodeId, UI_WAIT_MS);
            assertTrue("the first completed episode is marked watched before the next plays",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, firstEpisodeId));
            assertFalse("the current second episode is not marked watched early",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, secondEpisodeId));

            seekCurrentPlaybackToEnd(playerActivity);
            PlaybackSnapshot third = awaitPlayingEpisode(observer, thirdEpisodeId, UI_WAIT_MS);
            assertTrue("the second completed episode is marked watched before the third plays",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, secondEpisodeId));
            assertFalse("the third episode starts as unwatched",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, thirdEpisodeId));

            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            awaitPlayerFinishing(playerActivity, UI_WAIT_MS);
            assertTrue("episode one remains watched after exiting the third episode",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, firstEpisodeId));
            assertTrue("episode two remains watched after exiting the third episode",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, secondEpisodeId));
            assertFalse("exiting partway through episode three does not mark it watched",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, thirdEpisodeId));
            System.out.println("EPISODE_WATCH_STATE_ACCEPTED completed=e01,e02 current=e03"
                    + " watchedAfterExit=true,true,false device="
                    + (television ? "tv" : "phone") + " secondDurationMs=" + second.durationMs
                    + " thirdDurationMs=" + third.durationMs);
        } finally {
            finishTestPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    @Test public void finalEpisodeCompletionMarksItWatched() throws Exception {
        shellActivity = startNormalOrbitShell();
        String seriesId = "fixture-final-episode-watch-state";
        String episodeId = "fixture-final-episode-watch-s01e01";
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity playerActivity = null;
        try {
            PlaybackRequest request = finalEpisodeWatchStateRequest(observerKey, seriesId,
                    episodeId);
            playerActivity = startDirectFixturePlayer(request);
            PlaybackSnapshot episode = awaitPlayingEpisode(observer, episodeId, UI_WAIT_MS);
            assertTrue("the final fixture episode has a known duration", episode.durationMs > 0L);

            seekCurrentPlaybackToEnd(playerActivity);
            awaitPlayerFinishing(playerActivity, UI_WAIT_MS);
            assertTrue("natural completion marks the final episode watched",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, episodeId));
        } finally {
            finishTestPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    @Test public void movieCompletionDoesNotCreateEpisodeWatchedState() throws Exception {
        shellActivity = startNormalOrbitShell();
        String movieId = "fixture-movie-with-invalid-episode-metadata";
        String invalidEpisodeId = movieId + "-episode";
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity playerActivity = null;
        try {
            PlaybackRequest request = directFixtureRequest(observerKey, movieId,
                    "Movie with Invalid Episode Metadata", "movie-invalid-episode-fixture");
            playerActivity = startDirectFixturePlayer(request);
            PlaybackSnapshot movie = awaitPlayingEpisode(observer, invalidEpisodeId, UI_WAIT_MS);
            assertTrue("the fixture movie has a known duration", movie.durationMs > 0L);

            seekCurrentPlaybackToEnd(playerActivity);
            awaitPlayerFinishing(playerActivity, UI_WAIT_MS);
            assertFalse("movie completion does not create an episode watched marker",
                    libraryStore.isEpisodeWatched(fixtureProfileId, movieId, invalidEpisodeId));
        } finally {
            finishTestPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    @Test public void nextEpisodePromptCommitsTheCurrentEpisodeAsWatched() throws Exception {
        shellActivity = startNormalOrbitShell();
        String seriesId = "fixture-next-prompt-watch-state";
        String firstEpisodeId = "fixture-next-prompt-s01e01";
        String secondEpisodeId = "fixture-next-prompt-s01e02";
        String thirdEpisodeId = "fixture-next-prompt-s01e03";
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity playerActivity = null;
        try {
            PlaybackRequest request = queuedEpisodeWatchStateRequest(observerKey, seriesId,
                    firstEpisodeId, secondEpisodeId, thirdEpisodeId);
            playerActivity = startDirectFixturePlayer(request);
            awaitPlayingEpisode(observer, firstEpisodeId, UI_WAIT_MS);

            clickPlayerViewField(playerActivity, "promptButton");
            awaitPlayingEpisode(observer, secondEpisodeId, UI_WAIT_MS);
            assertTrue("choosing the end-of-episode prompt commits the current episode as watched",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, firstEpisodeId));
        } finally {
            finishTestPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    @Test public void manualNextBeforeCompletionLeavesTheCurrentEpisodeUnwatched()
            throws Exception {
        shellActivity = startNormalOrbitShell();
        String seriesId = "fixture-manual-next-watch-state";
        String firstEpisodeId = "fixture-manual-next-s01e01";
        String secondEpisodeId = "fixture-manual-next-s01e02";
        String thirdEpisodeId = "fixture-manual-next-s01e03";
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity playerActivity = null;
        try {
            PlaybackRequest request = queuedEpisodeWatchStateRequest(observerKey, seriesId,
                    firstEpisodeId, secondEpisodeId, thirdEpisodeId);
            playerActivity = startDirectFixturePlayer(request);
            awaitPlayingEpisode(observer, firstEpisodeId, UI_WAIT_MS);

            clickPlayerViewField(playerActivity, "nextEpisodeButton");
            awaitPlayingEpisode(observer, secondEpisodeId, UI_WAIT_MS);
            assertFalse("manual Next does not mark an unfinished episode as watched",
                    libraryStore.isEpisodeWatched(fixtureProfileId, seriesId, firstEpisodeId));
        } finally {
            finishTestPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    @Test public void tvSkipPromptKeepsPausedPlaybackAndRestoresRemoteFocus() throws Exception {
        org.junit.Assume.assumeTrue("skip-prompt focus regression is TV-only", television);
        shellActivity = startNormalOrbitShell();
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity playerActivity = null;
        try {
            List<PlaybackRequest.SkipSegment> skipSegments = Collections.singletonList(
                    new PlaybackRequest.SkipSegment(
                            "fixture-intro", "intro", "Skip intro", 250L, 8_000L));
            PlaybackRequest request = directFixtureRequest(observerKey, "tv-skip-focus",
                    "TV Skip Focus Fixture", "direct-tv-skip-focus", skipSegments);
            playerActivity = startDirectFixturePlayer(request);
            assertTrue("the direct MP4 test stream starts Orbit Player",
                    observer.awaitStarted(UI_WAIT_MS));
            awaitSnapshotDuration(observer, UI_WAIT_MS);
            awaitExact("Skip intro", UI_WAIT_MS);
            AccessibilityNodeInfo initialPlayControl = awaitActualTvFocus(
                    playerActivity, "Pause playback");
            assertTrue("TV player initially focuses Play/Pause", initialPlayControl.isFocused());
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(
                    KeyEvent.KEYCODE_DPAD_CENTER);
            PlaybackSnapshot paused = awaitSnapshotState(observer, false, UI_WAIT_MS);
            assertNotNull("D-pad Center pauses playback before activating Skip intro", paused);

            java.lang.reflect.Field playField = OrbitPlayerActivity.class.getDeclaredField("playPauseButton");
            java.lang.reflect.Field promptField = OrbitPlayerActivity.class.getDeclaredField("promptButton");
            playField.setAccessible(true);
            promptField.setAccessible(true);
            final View playView = (View) playField.get(playerActivity);
            final View promptView = (View) promptField.get(playerActivity);
            AccessibilityNodeInfo skipButton = awaitExact("Skip intro", UI_WAIT_MS);
            assertTrue("the TV skip prompt accepts D-pad focus",
                    skipButton.performAction(AccessibilityNodeInfo.ACTION_FOCUS));
            awaitConfirmedInputFocus(promptView, "Skip intro",
                    "Skip intro is focused before remote activation");
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(
                    KeyEvent.KEYCODE_DPAD_CENTER);

            PlaybackSnapshot skippedPaused = awaitSnapshotPosition(observer, 7_900L, UI_WAIT_MS);
            assertNotNull("skipping while paused does not resume playback", skippedPaused);
            assertFalse("skipping while paused leaves playback paused", skippedPaused.isPlaying);
            assertTrue("the skip seeks to the segment end", skippedPaused.positionMs >= 7_900L);
            // Button activation is posted by Android after key-up. Verify the
            // completed action, not a pre-click accessibility cache snapshot.
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                assertFalse("the skipped prompt disappears", promptView.isShown());
                assertTrue("focus returns to Play/Pause after Skip intro disappears", playView.hasFocus());
            });
            awaitConfirmedInputFocus(playView, "Resume playback",
                    "accessible Play/Pause reports restored focus");

            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(
                    KeyEvent.KEYCODE_DPAD_RIGHT);
            PlaybackSnapshot firstForward = awaitSnapshotPosition(observer,
                    skippedPaused.positionMs + 9_000L, UI_WAIT_MS);
            assertNotNull("Right immediately seeks forward by about ten seconds while paused",
                    firstForward);
            assertFalse("a forward seek preserves paused playback", firstForward.isPlaying);

            dispatchTvDpadRepeat(playerActivity, KeyEvent.KEYCODE_DPAD_RIGHT, 1);
            PlaybackSnapshot heldForward = awaitSnapshotPosition(observer,
                    firstForward.positionMs + 9_000L, UI_WAIT_MS);
            assertNotNull("a held Right repeat applies another ten-second seek", heldForward);
            assertFalse("held seeking preserves paused playback", heldForward.isPlaying);

            dispatchTvDpadRepeat(playerActivity, KeyEvent.KEYCODE_DPAD_LEFT, 1);
            PlaybackSnapshot heldRewind = awaitSnapshotPositionAtMost(observer,
                    heldForward.positionMs - 9_000L, UI_WAIT_MS);
            assertNotNull("a held Left repeat immediately seeks back by about ten seconds",
                    heldRewind);
            assertFalse("held rewind preserves paused playback", heldRewind.isPlaying);
            awaitConfirmedInputFocus(playView, "Resume playback",
                    "linked transport keeps focus on Play/Pause while seeking");

            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(
                    KeyEvent.KEYCODE_DPAD_CENTER);
            PlaybackSnapshot resumed = awaitSnapshotState(observer, true, UI_WAIT_MS);
            assertNotNull("D-pad center on restored Play/Pause resumes the episode", resumed);
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(
                    KeyEvent.KEYCODE_DPAD_LEFT);
            PlaybackSnapshot playingRewind = awaitSnapshotPositionAtMost(observer,
                    resumed.positionMs - 9_000L, UI_WAIT_MS);
            assertNotNull("Left immediately seeks back by about ten seconds while playing",
                    playingRewind);
            PlaybackSnapshot rewoundPlaying = awaitSnapshotState(observer, true, UI_WAIT_MS);
            assertNotNull("playback resumes after the rewind", rewoundPlaying);
            awaitConfirmedInputFocus(playView, "Pause playback",
                    "linked transport keeps focus on Play/Pause after a playing seek");
            System.out.println("JELLYFIN_TV_LINKED_TRANSPORT_ACCEPTED pausedPosition="
                    + paused.positionMs + " skippedPosition=" + skippedPaused.positionMs
                    + " firstForward=" + firstForward.positionMs
                    + " heldForward=" + heldForward.positionMs
                    + " heldRewind=" + heldRewind.positionMs
                    + " playingRewind=" + playingRewind.positionMs
                    + " focusRestored=true resumed=" + resumed.isPlaying);
        } finally {
            finishTestPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    @Test public void pictureInPictureReceiverSeeksAndTogglesPlayback() throws Exception {
        org.junit.Assume.assumeFalse("picture-in-picture is phone-only", television);
        org.junit.Assume.assumeTrue("the phone device supports picture-in-picture",
                OrbitPlayerActivity.isPictureInPictureAvailable(target));
        shellActivity = startNormalOrbitShell();
        TestPlaybackObserver observer = new TestPlaybackObserver();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        OrbitPlayerActivity playerActivity = null;
        try {
            PlaybackRequest request = directFixtureRequest(observerKey, "pip-item",
                    "Picture in Picture Fixture", "direct-pip-fixture");
            playerActivity = startDirectFixturePlayer(request);
            assertTrue("the direct MP4 test stream starts Orbit Player",
                    observer.awaitStarted(UI_WAIT_MS));
            awaitSnapshotState(observer, true, UI_WAIT_MS);
            clickExact("Pause playback");
            PlaybackSnapshot paused = awaitSnapshotState(observer, false, UI_WAIT_MS);
            assertNotNull("the player reports its paused position before PiP", paused);

            clickExact("Enter picture-in-picture");
            long pipDeadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
            while (findExact("Enter picture-in-picture") != null
                    && SystemClock.elapsedRealtime() < pipDeadline) {
                SystemClock.sleep(60L);
            }
            assertEquals("full-player controls hide after entering PiP", null,
                    findExact("Enter picture-in-picture"));

            // Recreate the exact player action PendingIntent identity and send it through
            // Android's broadcast dispatcher while the player is actually in PiP.
            sendConfiguredPipAction("ACTION_PIP_FORWARD", "PIP_REQUEST_FORWARD");
            PlaybackSnapshot forwarded = awaitSnapshotPosition(observer,
                    paused.positionMs + 9_000L, UI_WAIT_MS);
            assertNotNull("PiP Forward 10 seconds advances the actual playback position", forwarded);

            sendConfiguredPipAction("ACTION_PIP_REWIND", "PIP_REQUEST_REWIND");
            PlaybackSnapshot rewound = awaitSnapshotPositionAtMost(observer,
                    forwarded.positionMs - 9_000L, UI_WAIT_MS);
            assertNotNull("PiP Back 10 seconds rewinds the actual playback position", rewound);

            sendConfiguredPipAction("ACTION_PIP_TOGGLE", "PIP_REQUEST_TOGGLE");
            PlaybackSnapshot resumed = awaitSnapshotState(observer, true, UI_WAIT_MS);
            assertNotNull("PiP Play resumes the current video", resumed);
            sendConfiguredPipAction("ACTION_PIP_TOGGLE", "PIP_REQUEST_TOGGLE");
            PlaybackSnapshot pausedAgain = awaitSnapshotState(observer, false, UI_WAIT_MS);
            assertNotNull("PiP Pause stops the current video", pausedAgain);

            Rect pipBounds = awaitPipWindowBounds(UI_WAIT_MS);
            injectTap(pipBounds.centerX(), pipBounds.centerY(), "show picture-in-picture controls");
            clickPipExpandAction(UI_WAIT_MS);
            long expandedDeadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
            while (playerActivity.isInPictureInPictureMode()
                    && SystemClock.elapsedRealtime() < expandedDeadline) {
                SystemClock.sleep(60L);
            }
            assertFalse("expanding PiP returns the same Activity to full-player mode",
                    playerActivity.isInPictureInPictureMode());
            awaitExact("Playback timeline", UI_WAIT_MS);
            awaitExact("Resume playback", UI_WAIT_MS);
            assertNotNull("the video remains paused when full-player controls return",
                    awaitSnapshotState(observer, false, UI_WAIT_MS));
            System.out.println("JELLYFIN_PIP_ACTIONS_ACCEPTED before=" + paused.positionMs
                    + " afterForward=" + forwarded.positionMs
                    + " afterRewind=" + rewound.positionMs
                    + " resumed=" + resumed.isPlaying + " paused=" + !pausedAgain.isPlaying
                    + " exitedToFullPlayer=true controlsVisible=true");
        } finally {
            finishTestPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
        }
    }

    private void confirmFixtureProfileAndAwaitShell() {
        // A singleTask launch can return before its profile picker has rendered.
        // Wait for the actual picker or navigation, then confirm the exact
        // disposable profile rather than clicking a possibly stale Continue node.
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        long deadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
        AtomicReference<Boolean> pickerReady = new AtomicReference<>(false);
        AtomicReference<Boolean> shellReady = new AtomicReference<>(false);
        do {
            instrumentation.runOnMainSync(() -> {
                View picker = shellActivity.findViewById(android.R.id.content)
                        .findViewWithTag("profile_select_" + fixtureProfileId);
                View nav = shellActivity.findViewById(android.R.id.content)
                        .findViewWithTag("nav_SETTINGS");
                pickerReady.set(picker != null && picker.isShown() && picker.isEnabled());
                shellReady.set(nav != null && nav.isShown() && nav.isEnabled());
            });
            if (pickerReady.get() || shellReady.get()) break;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertTrue("fixture profile picker or shell navigation becomes available",
                pickerReady.get() || shellReady.get());
        if (pickerReady.get()) {
            instrumentation.runOnMainSync(() -> {
                View row = shellActivity.findViewById(android.R.id.content)
                        .findViewWithTag("profile_select_" + fixtureProfileId);
                assertNotNull("exact fixture profile is selectable", row);
                assertTrue("select the fixture profile", row.performClick());
            });
            instrumentation.runOnMainSync(() -> {
                View confirm = shellActivity.findViewById(android.R.id.content)
                        .findViewWithTag("profile_continue");
                assertNotNull("profile confirmation is available", confirm);
                assertTrue("confirm fixture profile", confirm.performClick());
            });
        }
        awaitExact("Settings", UI_WAIT_MS);
        assertEquals("the selected profile is the fixture profile",
                fixtureProfileId, new LocalProfileStore(target).getActiveProfileId());
    }

    private OrbitShellActivity startNormalOrbitShell() {
        Intent intent = new Intent(target, OrbitShellActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        Activity launched = InstrumentationRegistry.getInstrumentation().startActivitySync(intent);
        assertNotNull("normal Orbit shell launch must succeed", launched);
        assertTrue("normal OrbitShellActivity must render the screen", launched instanceof OrbitShellActivity);
        return (OrbitShellActivity) launched;
    }

    private PlaybackRequest directFixtureRequest(String observerKey, String itemId,
            String title, String sourceId) {
        return directFixtureRequest(observerKey, itemId, title, sourceId, Collections.emptyList());
    }

    private PlaybackRequest directFixtureRequest(String observerKey, String itemId,
            String title, String sourceId, List<PlaybackRequest.SkipSegment> skipSegments) {
        PlaybackRequest.Source source = new PlaybackRequest.Source(sourceId,
                "Direct MP4 fixture", fixture.directMp4Url(), "video/mp4",
                Collections.emptyMap(), Collections.emptyList());
        PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(itemId,
                "fixture", title, "Movie", "2026", "Synthetic test-only MP4.", "");
        return new PlaybackRequest(fixtureProfileId, observerKey, media,
                new PlaybackRequest.EpisodeMetadata(itemId + "-episode", "", -1, -1),
                Collections.singletonList(source), source.id, skipSegments,
                Collections.emptyList(), 0L);
    }

    private PlaybackRequest queuedEpisodeWatchStateRequest(String observerKey, String seriesId,
            String firstEpisodeId, String secondEpisodeId, String thirdEpisodeId) {
        PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(seriesId,
                "fixture-provider", "Queued Watch State Fixture", "Series", "2026", "", "");
        PlaybackRequest.EpisodeMetadata first = fixtureEpisode(firstEpisodeId, 1);
        PlaybackRequest.Source firstSource = episodeFixtureSource(firstEpisodeId);
        PlaybackRequest.Source secondSource = episodeFixtureSource(secondEpisodeId);
        PlaybackRequest.Source thirdSource = episodeFixtureSource(thirdEpisodeId);
        ArrayList<PlaybackRequest.QueueItem> queue = new ArrayList<>();
        queue.add(new PlaybackRequest.QueueItem("queue-" + secondEpisodeId, media,
                fixtureEpisode(secondEpisodeId, 2), Collections.singletonList(secondSource),
                secondSource.id, Collections.emptyList()));
        queue.add(new PlaybackRequest.QueueItem("queue-" + thirdEpisodeId, media,
                fixtureEpisode(thirdEpisodeId, 3), Collections.singletonList(thirdSource),
                thirdSource.id, Collections.emptyList()));
        return new PlaybackRequest(fixtureProfileId, observerKey, media, first,
                Collections.singletonList(firstSource), firstSource.id, Collections.emptyList(),
                queue, 0L);
    }

    private PlaybackRequest finalEpisodeWatchStateRequest(String observerKey, String seriesId,
            String episodeId) {
        PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(seriesId,
                "fixture-provider", "Final Episode Watch State Fixture", "Series", "2026", "", "");
        PlaybackRequest.Source source = episodeFixtureSource(episodeId);
        return new PlaybackRequest(fixtureProfileId, observerKey, media,
                fixtureEpisode(episodeId, 1), Collections.singletonList(source), source.id,
                Collections.emptyList(), Collections.emptyList(), 0L);
    }

    private PlaybackRequest.EpisodeMetadata fixtureEpisode(String id, int number) {
        return new PlaybackRequest.EpisodeMetadata(id, "Fixture Episode " + number, 1, number);
    }

    private PlaybackRequest.Source episodeFixtureSource(String episodeId) {
        return new PlaybackRequest.Source("source-" + episodeId,
                "Direct MP4 fixture", fixture.directMp4Url(), "video/mp4",
                Collections.emptyMap(), Collections.emptyList());
    }

    private void clickPlayerViewField(OrbitPlayerActivity activity, String fieldName)
            throws Exception {
        java.lang.reflect.Field field = OrbitPlayerActivity.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        Object value = field.get(activity);
        assertTrue("the player exposes its " + fieldName + " control", value instanceof View);
        View control = (View) value;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            assertTrue("the " + fieldName + " control is visible", control.isShown());
            assertTrue("the " + fieldName + " control is enabled", control.isEnabled());
            assertTrue("the " + fieldName + " control accepts the action", control.performClick());
        });
    }

    private PlaybackSnapshot awaitPlayingEpisode(TestPlaybackObserver observer, String episodeId,
            long timeoutMs) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        PlaybackSnapshot latest = null;
        do {
            latest = observer.latest.get();
            if (latest != null && episodeId.equals(latest.episodeId) && latest.isPlaying) {
                return latest;
            }
            SystemClock.sleep(50L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Timed out waiting for playback of " + episodeId
                + "; latest episode was " + (latest == null ? "<none>" : latest.episodeId));
    }

    private void seekCurrentPlaybackToEnd(OrbitPlayerActivity activity) {
        AtomicReference<ExoPlayer> activePlayer = new AtomicReference<>();
        AtomicReference<Long> durationMs = new AtomicReference<>(0L);
        AtomicReference<Exception> failure = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                java.lang.reflect.Field field = OrbitPlayerActivity.class.getDeclaredField("player");
                field.setAccessible(true);
                Object value = field.get(activity);
                if (!(value instanceof ExoPlayer)) {
                    throw new AssertionError("Orbit exposes its active ExoPlayer for this fixture");
                }
                activePlayer.set((ExoPlayer) value);
                durationMs.set(activePlayer.get().getDuration());
            } catch (Exception error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError("Could not access fixture player", failure.get());
        assertNotNull("the fixture player is active", activePlayer.get());
        assertTrue("the active fixture episode has a duration", durationMs.get() > 0L);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                activePlayer.get().seekTo(durationMs.get()));
    }

    private void awaitPlayerFinishing(OrbitPlayerActivity player, long timeoutMs)
            throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (!player.isFinishing() && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50L);
        }
        assertTrue("the player exits after completion or Back", player.isFinishing());
    }

    private void sendConfiguredPipAction(String actionField, String requestCodeField)
            throws Exception {
        String action = privatePlayerString(actionField);
        int requestCode = privatePlayerInt(requestCodeField);
        Intent intent = new Intent(target, OrbitPlayerActivity.PipActionReceiver.class)
                .setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent actionIntent = PendingIntent.getBroadcast(target, requestCode, intent, flags);
        actionIntent.send();
    }

    private static String privatePlayerString(String fieldName) throws Exception {
        java.lang.reflect.Field field = OrbitPlayerActivity.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(null).toString();
    }

    private static int privatePlayerInt(String fieldName) throws Exception {
        java.lang.reflect.Field field = OrbitPlayerActivity.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.getInt(null);
    }

    private Rect awaitPipWindowBounds(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        android.util.DisplayMetrics display = target.getResources().getDisplayMetrics();
        do {
            Rect candidate = null;
            int candidateArea = Integer.MAX_VALUE;
            for (AccessibilityWindowInfo window : ui.getWindows()) {
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) continue;
                CharSequence packageName = root.getPackageName();
                if (packageName == null || !target.getPackageName().contentEquals(packageName)) continue;
                Rect bounds = new Rect();
                window.getBoundsInScreen(bounds);
                if (bounds.isEmpty() || bounds.width() >= display.widthPixels * 0.9f
                        || bounds.height() >= display.heightPixels * 0.9f) continue;
                int area = bounds.width() * bounds.height();
                if (area < candidateArea) {
                    candidate = bounds;
                    candidateArea = area;
                }
            }
            if (candidate != null) return candidate;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Android did not expose the player PiP window bounds.");
    }

    private void clickPipExpandAction(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            for (AccessibilityWindowInfo window : ui.getWindows()) {
                AccessibilityNodeInfo root = window.getRoot();
                AccessibilityNodeInfo action = findPipExpandNode(root);
                if (action == null) continue;
                AccessibilityNodeInfo clickable = action;
                while (clickable != null && !clickable.isClickable()) {
                    clickable = clickable.getParent();
                }
                if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return;
                }
            }
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        dumpAccessibilityFailureState("Android PiP expand control is unavailable");
        throw new AssertionError("Could not activate Android's PiP expand-to-full-screen control.");
    }

    private AccessibilityNodeInfo findPipExpandNode(AccessibilityNodeInfo node) {
        if (node == null) return null;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        if (node.isVisibleToUser() && (isPipExpandLabel(text) || isPipExpandLabel(description))) {
            return node;
        }
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo found = findPipExpandNode(node.getChild(index));
            if (found != null) return found;
        }
        return null;
    }

    private boolean isPipExpandLabel(CharSequence label) {
        if (label == null) return false;
        String normalized = label.toString().trim().toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("expand") || normalized.contains("full screen")
                || normalized.contains("fullscreen");
    }

    private OrbitPlayerActivity startDirectFixturePlayer(PlaybackRequest request) throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.app.Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        try {
            target.startActivity(request.intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Activity activity = instrumentation.waitForMonitorWithTimeout(monitor, UI_WAIT_MS);
            assertNotNull("the explicit playback request starts OrbitPlayerActivity", activity);
            assertTrue("the started activity is OrbitPlayerActivity",
                    activity instanceof OrbitPlayerActivity);
            return (OrbitPlayerActivity) activity;
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private void finishTestPlayer(OrbitPlayerActivity player) {
        if (player == null) return;
        finishAndAwaitDestroyed(player);
    }

    private void finishAndAwaitDestroyed(Activity activity) {
        if (activity == null) return;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) activity.finish();
        });
        long deadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
        while (!activity.isDestroyed() && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(40L);
        }
        assertTrue("fixture activity must finish destruction before another case",
                activity.isDestroyed());
    }

    private void setPlayerControlsVisibleForAcceptance(OrbitPlayerActivity player, boolean visible)
            throws Exception {
        java.lang.reflect.Method method = OrbitPlayerActivity.class.getDeclaredMethod(
                "setControlsVisible", boolean.class);
        method.setAccessible(true);
        AtomicReference<Exception> invocationFailure = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                method.invoke(player, visible);
            } catch (Exception failure) {
                invocationFailure.set(failure);
            }
        });
        if (invocationFailure.get() != null) throw invocationFailure.get();
    }

    private void awaitPhonePlayerControlsHidden(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            AccessibilityWindowInfo playerWindow = findTopmostOrbitApplicationWindow();
            AccessibilityNodeInfo playerRoot = playerWindow == null ? null : playerWindow.getRoot();
            if (playerRoot != null
                    && findExact(playerRoot, "Playback timeline") == null
                    && findExact(playerRoot, "Pause playback") == null
                    && findExact(playerRoot, "Resume playback") == null) return;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Phone player transport controls did not hide before double-tap input.");
    }

    private Rect playerWindowBounds(long timeoutMs) {
        AccessibilityWindowInfo playerWindow = awaitOrbitApplicationWindow(timeoutMs);
        Rect bounds = new Rect();
        playerWindow.getBoundsInScreen(bounds);
        assertTrue("Orbit player window bounds are available for touch gestures", !bounds.isEmpty());
        return bounds;
    }

    private void injectDoubleTap(float x, float y, String targetName) {
        // Queue the input rather than waiting for a rendered frame after each event.
        // Frame synchronization can stretch a synthetic double tap into two single taps.
        for (int tap=0;tap<2;tap++) {
            long downTime=SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}) {
                MotionEvent event=MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),action,x,y,0);
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                try {
                    assertTrue("double-tap input queued: "+targetName,ui.injectInputEvent(event,false));
                } finally { event.recycle(); }
                if (action==MotionEvent.ACTION_DOWN) SystemClock.sleep(30L);
            }
            if(tap==0) SystemClock.sleep(80L);
        }
    }

    private PlaybackSnapshot awaitSnapshotDuration(TestPlaybackObserver observer, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            PlaybackSnapshot snapshot = observer.latest.get();
            if (snapshot != null && snapshot.durationMs > 0L) return snapshot;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Orbit Player did not publish a positive MP4 duration.");
    }

    private PlaybackSnapshot awaitSnapshotState(TestPlaybackObserver observer,
            boolean isPlaying, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            PlaybackSnapshot snapshot = observer.latest.get();
            if (snapshot != null && snapshot.isPlaying == isPlaying) return snapshot;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Playback did not reach the expected isPlaying=" + isPlaying
                + " state. Latest=" + describeSnapshot(observer.latest.get()));
    }

    private PlaybackSnapshot awaitSnapshotPosition(TestPlaybackObserver observer,
            long minimumPositionMs, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            PlaybackSnapshot snapshot = observer.latest.get();
            if (snapshot != null && snapshot.positionMs >= minimumPositionMs) return snapshot;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        return null;
    }

    /** A seek may publish intermediate progress; require the settled paused target. */
    private PlaybackSnapshot awaitPausedPositionNear(TestPlaybackObserver observer,
            long targetMs, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            PlaybackSnapshot snapshot = observer.latest.get();
            if (snapshot != null && !snapshot.isPlaying
                    && Math.abs(snapshot.positionMs - targetMs) <= 1_500L) return snapshot;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Paused seek did not settle near " + targetMs
                + ". Latest=" + describeSnapshot(observer.latest.get()));
    }

    private PlaybackSnapshot awaitSnapshotPositionAtMost(TestPlaybackObserver observer,
            long maximumPositionMs, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            PlaybackSnapshot snapshot = observer.latest.get();
            if (snapshot != null && snapshot.positionMs <= maximumPositionMs) return snapshot;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        return null;
    }

    private void dispatchTvDpadRepeat(OrbitPlayerActivity activity, int keyCode, int repeatCount) {
        long eventTime = SystemClock.uptimeMillis();
        KeyEvent event = new KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN,
                keyCode, repeatCount);
        AtomicReference<Boolean> handled = new AtomicReference<>(false);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                handled.set(activity.dispatchKeyEvent(event)));
        assertTrue("TV transport handles repeated D-pad key " + keyCode
                + " at repeat " + repeatCount, handled.get());
    }

    private static String describeSnapshot(PlaybackSnapshot snapshot) {
        return snapshot == null ? "<none>" : "positionMs=" + snapshot.positionMs
                + " durationMs=" + snapshot.durationMs + " isPlaying=" + snapshot.isPlaying;
    }

    private Rect awaitExpandedPhonePreview(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        Rect bounds = new Rect();
        while (SystemClock.elapsedRealtime() < deadline) {
            AccessibilityNodeInfo frame = findExact("Video frame at seek target");
            if (frame != null) {
                frame.getBoundsInScreen(bounds);
                if (bounds.height() >= dpPixels(88)) {
                    SystemClock.sleep(120L);
                    return bounds;
                }
            }
            SystemClock.sleep(40L);
        }
        throw new AssertionError("phone seek thumbnail did not expand: " + bounds);
    }

    private String previewTargetTime(AccessibilityNodeInfo frameNode) {
        if (frameNode == null) return "";
        AccessibilityNodeInfo previewBlock = frameNode.getParent();
        if (previewBlock == null) return "";
        for (int index = 0; index < previewBlock.getChildCount(); index++) {
            AccessibilityNodeInfo child = previewBlock.getChild(index);
            CharSequence text = child.getText();
            if (text != null && !text.toString().trim().isEmpty()) return text.toString().trim();
        }
        return "";
    }

    private String awaitDifferentPreviewTargetTime(String previous, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            String current = previewTargetTime(findExact("Video frame at seek target"));
            if (!current.isEmpty() && !previous.equals(current)) return current;
            SystemClock.sleep(60L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("The seek-preview target time did not change from " + previous + ".");
    }

    private void injectMotionEvent(int action, float x, float y, long downTime,
            long eventTime, String targetName) {
        MotionEvent event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            assertTrue("touch event is injected for " + targetName, ui.injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    private void clickFirstAvailable(String... labels) {
        for (String label : labels) {
            if (findExact(label) != null) {
                clickExact(label);
                return;
            }
        }
        throw new AssertionError("None of the expected main navigation labels is visible.");
    }

    private void clickExact(String label) {
        AccessibilityNodeInfo node = awaitExact(label, UI_WAIT_MS);
        AccessibilityNodeInfo clickable = node;
        while (clickable != null && !clickable.isClickable()) clickable = clickable.getParent();
        assertNotNull("visible Orbit control is actionable: " + label, clickable);
        assertTrue("Orbit control click succeeds: " + label,
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        SystemClock.sleep(250L);
    }

    private void dismissFullscreenPromptIfVisible() {
        if (findExact("Got it") != null) clickExact("Got it");
    }


    // ACTION_FOCUS may return before the accessibility cache observes the
    // change. Read-only synchronization; never re-request focus to hide a bug.
    private void awaitConfirmedInputFocus(View view, String label, String message) {
        long deadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
        AtomicReference<Boolean> actual = new AtomicReference<>(false);
        boolean reported = false;
        do {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    actual.set(view.isShown() && view.isEnabled() && view.hasFocus()));
            AccessibilityNodeInfo node = findExact(label);
            reported = node != null && node.refresh() && node.isFocused();
            if (actual.get() && reported) return;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        dumpAccessibilityFailureState(message + " actualViewFocus=" + actual.get()
                + " accessibilityInputFocus=" + reported);
        assertTrue(message + " (actual View input focus)", actual.get());
        assertTrue(message + " (refreshed accessibility input focus)", reported);
    }

    private AccessibilityNodeInfo awaitExact(String label, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        AccessibilityNodeInfo node;
        do {
            node = findExact(label);
            if (node != null) return node;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        dumpAccessibilityFailureState("missing visible text: " + label);
        throw new AssertionError("Expected visible text is missing from the Orbit UI: " + label);
    }

    private void dumpAccessibilityFailureState(String message) {
        System.out.println("JELLYFIN_UI_FAILURE=" + message);
        AccessibilityNodeInfo activeRoot = ui.getRootInActiveWindow();
        if (activeRoot == null) {
            System.out.println("JELLYFIN_UI_FAILURE_ACTIVE_ROOT=<none>");
        } else {
            System.out.println("JELLYFIN_UI_FAILURE_ACTIVE_PACKAGE=" + activeRoot.getPackageName());
            dumpAccessibilityNode(activeRoot, "JELLYFIN_UI_FAILURE_ACTIVE", 0, 5);
        }
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            AccessibilityNodeInfo windowRoot = window.getRoot();
            if (windowRoot == null) continue;
            System.out.println("JELLYFIN_UI_FAILURE_WINDOW type=" + window.getType()
                    + " layer=" + window.getLayer() + " package=" + windowRoot.getPackageName());
            dumpAccessibilityNode(windowRoot, "JELLYFIN_UI_FAILURE_WINDOW", 0, 3);
        }
    }

    private View navigationView(OrbitPlayerActivity activity, String label) {
        ArrayList<View> matches = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(matches, label,
                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (View candidate : matches)
            if (label.contentEquals(candidate.getContentDescription())) return candidate;
        throw new AssertionError("Missing navigation control " + label);
    }

    private void assertTvNavigationFocusSize(OrbitPlayerActivity activity) {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.setInTouchMode(false);
        // Accessibility inspection can outlast the normal auto-hide deadline. A real
        // remote key reveals or refreshes the controls before asserting focus.
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
        awaitExact("Stop playback and return to title details", UI_WAIT_MS);
        AtomicReference<View> previous = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            previous.set(activity.getCurrentFocus());
            View back = navigationView(activity, "Stop playback and return to title details");
            assertTrue("Back receives D-pad focus", back.requestFocus());
            assertEquals(1.13f, back.getScaleX(), .001f);
            assertEquals(0xFF343B40, ((android.graphics.drawable.GradientDrawable)
                    back.getBackground()).getColor().getDefaultColor());
        });
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        instrumentation.runOnMainSync(() -> {
            View replay = navigationView(activity, "Replay from beginning");
            assertTrue("D-pad right moves Back to Replay", replay.hasFocus());
            assertEquals(1.13f, replay.getScaleX(), .001f);
            assertEquals(0xFF343B40, ((android.graphics.drawable.GradientDrawable)
                    replay.getBackground()).getColor().getDefaultColor());
        });
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        instrumentation.runOnMainSync(() -> {
            assertTrue("D-pad left returns Replay to Back",
                    navigationView(activity, "Stop playback and return to title details").hasFocus());
            if (previous.get() != null) previous.get().requestFocus();
        });
    }

    private void assertPlayerControlsMatchMockup(OrbitPlayerActivity playerActivity) throws Exception {
        Rect screen = new Rect();
        AccessibilityNodeInfo rootNode = ui.getRootInActiveWindow();
        assertNotNull("player accessibility root is available", rootNode);
        rootNode.getBoundsInScreen(screen);

        AccessibilityNodeInfo backNode = awaitExact(
                "Stop playback and return to title details", UI_WAIT_MS);
        AccessibilityNodeInfo replayNode = awaitExact("Replay from beginning", UI_WAIT_MS);
        Rect back = visibleBounds("Stop playback and return to title details");
        Rect replay = visibleBounds("Replay from beginning");
        Rect playPause = visibleBounds(television ? "Pause playback" : "Ⅱ");
        Rect timeline = visibleBounds("Playback timeline");
        System.out.println("JELLYFIN_PLAYER_NAV_BOUNDS device=" + (television ? "tv" : "phone")
                + " screen=" + screen.toShortString() + " back=" + back.toShortString()
                + " replay=" + replay.toShortString());
        // The focused TV view is visually scaled, so inspect its actual layout
        // dimensions instead of conflating accessibility bounds and hit geometry.
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View backView = navigationView(playerActivity, "Stop playback and return to title details");
            View replayView = navigationView(playerActivity, "Replay from beginning");
            int size = dpPixels(television ? 32 : 48);
            assertEquals(size, backView.getWidth());
            assertEquals(size, backView.getHeight());
            assertEquals(size, replayView.getWidth());
            assertEquals(size, replayView.getHeight());
            assertTrue("navigation hit areas do not overlap", backView.getRight() <= replayView.getLeft());
        });
        assertTrue("Back remains clickable and focusable",
                backNode.isClickable() && backNode.isFocusable());
        assertTrue("Replay remains clickable and focusable",
                replayNode.isClickable() && replayNode.isFocusable());
        recordMockup("Back and Replay icon surfaces are clickable and focusable",
                backNode.isClickable() && backNode.isFocusable()
                        && replayNode.isClickable() && replayNode.isFocusable(),
                "backClickable=" + backNode.isClickable() + " backFocusable=" + backNode.isFocusable()
                        + " replayClickable=" + replayNode.isClickable()
                        + " replayFocusable=" + replayNode.isFocusable());
        recordMockup("Back and Replay use equal, non-overlapping platform hit areas",
                true, "back=" + back.toShortString() + " replay=" + replay.toShortString());
        if (television) assertTvNavigationFocusSize(playerActivity);
        recordMockup("Back and Replay are grouped together at the top-left of the player",
                back.left < replay.left
                        && replay.right <= screen.left + Math.round(screen.width() * 0.30f)
                        && Math.abs(back.centerY() - replay.centerY()) <= dpPixels(24)
                        && back.top <= screen.top + Math.round(screen.height() * 0.20f),
                "back=" + back.toShortString() + " replay=" + replay.toShortString());

        if (television) {
            AccessibilityNodeInfo playPauseNode = awaitExact("Pause playback", UI_WAIT_MS);
            assertEquals("TV removes the visible center rewind control", null,
                    findExact("Rewind 10 seconds"));
            assertEquals("TV removes the visible center forward control", null,
                    findExact("Forward 10 seconds"));
            assertTrue("TV Play/Pause remains actionable and focusable",
                    playPauseNode.isClickable() && playPauseNode.isFocusable());
            float controlDensity = target.getResources().getDisplayMetrics().density;
            float playPauseWidthDp = playPause.width() / controlDensity;
            float playPauseHeightDp = playPause.height() / controlDensity;
            recordMockup("TV timeline Play/Pause remains a compact 32dp control",
                    playPauseWidthDp >= 30f && playPauseWidthDp <= 34f
                            && playPauseHeightDp >= 32f && playPauseHeightDp <= 36f,
                    "widthDp=" + playPauseWidthDp + " heightDp=" + playPauseHeightDp
                            + " bounds=" + playPause.toShortString());
            Rect elapsedTime = visibleBoundsStartingWith("0:");
            recordMockup("TV Play/Pause and elapsed time sit before the timeline on one row",
                    playPause.right < elapsedTime.left && elapsedTime.right < timeline.left
                            && Math.abs(playPause.centerY() - timeline.centerY()) <= dpPixels(3)
                            && Math.abs(elapsedTime.centerY() - timeline.centerY()) <= dpPixels(3),
                    "playPause=" + playPause.toShortString()
                            + " elapsed=" + elapsedTime.toShortString()
                            + " timeline=" + timeline.toShortString());
        } else {
            Rect rewind = visibleBounds("↶\n10");
            Rect forward = visibleBounds("↷\n10");
            AccessibilityNodeInfo rewindNode = awaitExact("Rewind 10 seconds", UI_WAIT_MS);
            AccessibilityNodeInfo forwardNode = awaitExact("Forward 10 seconds", UI_WAIT_MS);
            int sideTransport = dpPixels(52);
            int mainTransport = dpPixels(64);
            System.out.println("JELLYFIN_PLAYER_CENTER_BOUNDS device=phone rewind="
                    + rewind.toShortString() + " playPause=" + playPause.toShortString()
                    + " forward=" + forward.toShortString());
            assertTrue("Phone rewind circle is 52dp square within 1dp",
                    Math.abs(rewind.width() - sideTransport) <= dpPixels(1)
                            && Math.abs(rewind.height() - sideTransport) <= dpPixels(1));
            assertTrue("Phone Play/Pause circle is 64dp square within 1dp",
                    Math.abs(playPause.width() - mainTransport) <= dpPixels(1)
                            && Math.abs(playPause.height() - mainTransport) <= dpPixels(1));
            assertTrue("Phone forward circle is 52dp square within 1dp",
                    Math.abs(forward.width() - sideTransport) <= dpPixels(1)
                            && Math.abs(forward.height() - sideTransport) <= dpPixels(1));
            recordControlSize("rewind", rewind, sideTransport);
            recordControlSize("play/pause", playPause, mainTransport);
            recordControlSize("forward", forward, sideTransport);
            int expectedCenterOffset = 0;
            int observedCenterOffset = playPause.centerX() - screen.centerX();
            recordMockup("phone center transport group is centered on the screen",
                    Math.abs(observedCenterOffset - expectedCenterOffset) <= dpPixels(2),
                    "playPauseCenterX=" + playPause.centerX()
                            + " screenCenterX=" + screen.centerX()
                            + " observedOffsetPx=" + observedCenterOffset
                            + " expectedOffsetPx=" + expectedCenterOffset);
            assertEquals("Phone Rewind retains its visible 10-second label", "↶\n10",
                    rewindNode.getText().toString());
            assertEquals("Phone Forward retains its visible 10-second label", "↷\n10",
                    forwardNode.getText().toString());
            assertTrue("Phone Rewind remains clickable and focusable",
                    rewindNode.isClickable() && rewindNode.isFocusable());
            assertTrue("Phone Forward remains clickable and focusable",
                    forwardNode.isClickable() && forwardNode.isFocusable());
            recordMockup("phone seek controls flank Play/Pause on one horizontal line",
                    rewind.right < playPause.left && playPause.right < forward.left
                            && Math.abs(rewind.centerY() - playPause.centerY()) <= dpPixels(2)
                            && Math.abs(playPause.centerY() - forward.centerY()) <= dpPixels(2),
                    "rewind=" + rewind.toShortString() + " play=" + playPause.toShortString()
                            + " forward=" + forward.toShortString());
        }

        Rect title = visibleBounds("Amber Sky");
        Rect sources = visibleBounds(television ? "≋  Sources · 1" : "Sources · 1");
        Rect tracks = visibleBounds(television ? "♫  Tracks" : "Tracks");
        Rect options = visibleBounds(television ? "Subs 0.00s" : "1×");
        int actionHeight = dpPixels(television ? 33 : 48);
        recordMockup("Source and Tracks action heights match the scaled mockup",
                Math.abs(sources.height() - actionHeight) <= 1
                        && Math.abs(tracks.height() - actionHeight) <= 1,
                "sources=" + sources.toShortString() + " tracks=" + tracks.toShortString());
        recordMockup("Options action height matches the scaled mockup",
                Math.abs(options.height() - actionHeight) <= 1,
                "options=" + options.toShortString());
        System.out.println("JELLYFIN_PLAYER_ACTION_BOUNDS device=" + (television ? "tv" : "phone")
                + " title=" + title.toShortString() + " sources=" + sources.toShortString()
                + " tracks=" + tracks.toShortString() + " options=" + options.toShortString()
                + " timeline=" + timeline.toShortString());
        recordMockup("movie title is vertically centered with Back and Replay when no episode caption exists",
                Math.abs(title.centerY() - back.centerY()) <= dpPixels(2),
                "title=" + title.toShortString() + " back=" + back.toShortString()
                        + " verticalDeltaPx=" + (title.centerY() - back.centerY()));
        if (television) {
            AccessibilityNodeInfo orbitMarkNode = findExact("Auras Orbit");
            Rect orbitMark = new Rect();
            if (orbitMarkNode != null) orbitMarkNode.getBoundsInScreen(orbitMark);
            recordMockup("TV topbar contains the visible Orbit mark at the scaled mockup size",
                    !orbitMark.isEmpty()
                            && Math.abs(orbitMark.width() - dpPixels(32)) <= dpPixels(2)
                            && Math.abs(orbitMark.height() - dpPixels(32)) <= dpPixels(2),
                    "mark=" + orbitMark.toShortString());
            recordMockup("TV title block follows Back/Replay and the Orbit mark at the top",
                    replay.right <= title.left
                            && (!orbitMark.isEmpty() && replay.right <= orbitMark.left
                                && orbitMark.right <= title.left)
                            && title.top <= screen.top + Math.round(screen.height() * 0.20f),
                    "replay=" + replay.toShortString() + " mark=" + orbitMark.toShortString()
                            + " title=" + title.toShortString());
            recordMockup("TV source, tracks, and options controls are ordered on the bottom row",
                    sources.left < tracks.left && tracks.left < options.left
                            && timeline.bottom <= sources.top
                            && options.bottom >= screen.bottom - Math.round(screen.height() * 0.05f),
                    "timeline=" + timeline.toShortString() + " sources=" + sources.toShortString()
                            + " tracks=" + tracks.toShortString() + " options=" + options.toShortString());
            Rect actionGroup = new Rect(sources);
            actionGroup.union(tracks);
            actionGroup.union(options);
            int centerTolerance = dpPixels(24);
            recordMockup("TV bottom actions are centered in the timeline area",
                    Math.abs(actionGroup.centerX() - screen.centerX()) <= centerTolerance,
                    "actions=" + actionGroup.toShortString() + " screen=" + screen.toShortString()
                            + " centerDeltaPx=" + (actionGroup.centerX() - screen.centerX()));
            Rect timeBounds = visibleBoundsStartingWith("0:");
            float density = target.getResources().getDisplayMetrics().density;
            float titleHeightDp = title.height() / density;
            recordMockup("TV title typography follows the scaled 13sp target",
                    titleHeightDp <= 22f, "heightDp=" + titleHeightDp);
            float elapsedTextSizeSp = playerTextSizeSp(playerActivity, "currentTimeView");
            recordMockup("TV elapsed-time text retains the established 8sp target",
                    Math.abs(elapsedTextSizeSp - 8f) <= 0.1f,
                    "textSizeSp=" + elapsedTextSizeSp + " slot=" + timeBounds.toShortString());
        } else {
            Rect captions = visibleBounds("Captions off");
            Rect fit = visibleBounds("Fit");
            Rect subtitleDelay = visibleBounds("0.00s");
            AccessibilityNodeInfo speedNode = awaitExact("1×", UI_WAIT_MS);
            AccessibilityNodeInfo fitNode = awaitExact("Fit", UI_WAIT_MS);
            AccessibilityNodeInfo decreaseDelayNode = awaitExact(
                    "Move subtitles earlier by 0.25 seconds", UI_WAIT_MS);
            AccessibilityNodeInfo increaseDelayNode = awaitExact(
                    "Move subtitles later by 0.25 seconds", UI_WAIT_MS);
            AccessibilityNodeInfo subtitleDelayNode = awaitExact(
                    "Subtitle delay, at video timing", UI_WAIT_MS);
            AccessibilityNodeInfo orbitMarkNode = awaitExact("Auras Orbit", UI_WAIT_MS);
            Rect orbitMark = new Rect();
            orbitMarkNode.getBoundsInScreen(orbitMark);
            AccessibilityNodeInfo sourcesNode = awaitExact("Sources · 1", UI_WAIT_MS);
            AccessibilityNodeInfo captionsNode = awaitExact("Captions off", UI_WAIT_MS);
            AccessibilityNodeInfo tracksNode = awaitExact("Tracks", UI_WAIT_MS);
            AccessibilityNodeInfo subtitleDelayDecreaseNode = awaitExact(
                    "Move subtitles earlier by 0.25 seconds", UI_WAIT_MS);
            AccessibilityNodeInfo subtitleDelayIncreaseNode = awaitExact(
                    "Move subtitles later by 0.25 seconds", UI_WAIT_MS);
            AccessibilityNodeInfo pictureInPictureNode = findExact("Enter picture-in-picture");
            assertPhoneTouchTargetAtLeast48dp("Sources", sourcesNode);
            assertPhoneTouchTargetAtLeast48dp("Captions", captionsNode);
            assertPhoneTouchTargetAtLeast48dp("Tracks", tracksNode);
            assertPhoneTouchTargetAtLeast48dp("Playback speed", speedNode);
            assertPhoneTouchTargetAtLeast48dp("Screen fit", fitNode);
            assertPhoneTouchTargetAtLeast48dp("Subtitle delay earlier", subtitleDelayDecreaseNode);
            assertPhoneTouchTargetAtLeast48dp("Subtitle delay later", subtitleDelayIncreaseNode);
            if (pictureInPictureNode != null) {
                assertPhoneTouchTargetAtLeast48dp("Picture-in-picture", pictureInPictureNode);
            }
            recordMockup("Phone topbar contains the visible Auras Orbit mark",
                    !orbitMark.isEmpty()
                            && Math.abs(orbitMark.width() - dpPixels(42)) <= dpPixels(2)
                            && Math.abs(orbitMark.height() - dpPixels(42)) <= dpPixels(2),
                    "mark=" + orbitMark.toShortString());
            assertEquals("Phone player removes the Settings action", null,
                    findExact("Player settings"));
            recordMockup("phone playback speed, screen fit, and subtitle delay are directly actionable",
                    speedNode.isClickable() && speedNode.isFocusable()
                            && fitNode.isClickable() && fitNode.isFocusable()
                            && decreaseDelayNode.isClickable() && increaseDelayNode.isClickable()
                            && "Subtitle delay, at video timing".contentEquals(
                                    subtitleDelayNode.getContentDescription()),
                    "speed=" + speedNode.isClickable() + "/" + speedNode.isFocusable()
                            + " fit=" + fitNode.isClickable() + "/" + fitNode.isFocusable()
                            + " delayDecrease=" + decreaseDelayNode.isClickable()
                            + " delayIncrease=" + increaseDelayNode.isClickable()
                            + " delay=" + subtitleDelayNode.getText());
            recordMockup("phone playback action touch targets are at least 48dp",
                    hasAtLeast48dp(sourcesNode) && hasAtLeast48dp(captionsNode)
                            && hasAtLeast48dp(tracksNode) && hasAtLeast48dp(speedNode)
                            && hasAtLeast48dp(fitNode)
                            && hasAtLeast48dp(subtitleDelayDecreaseNode)
                            && hasAtLeast48dp(subtitleDelayIncreaseNode)
                            && (pictureInPictureNode == null
                                || hasAtLeast48dp(pictureInPictureNode)),
                    "sources=" + nodeBounds(sourcesNode).toShortString()
                            + " captions=" + nodeBounds(captionsNode).toShortString()
                            + " tracks=" + nodeBounds(tracksNode).toShortString()
                            + " speed=" + nodeBounds(speedNode).toShortString()
                            + " fit=" + nodeBounds(fitNode).toShortString()
                            + " delay−=" + nodeBounds(subtitleDelayDecreaseNode).toShortString()
                            + " delay+=" + nodeBounds(subtitleDelayIncreaseNode).toShortString()
                            + (pictureInPictureNode == null ? " pip=unavailable"
                                : " pip=" + nodeBounds(pictureInPictureNode).toShortString()));
            Rect rightActionGroup = new Rect(sources);
            rightActionGroup.union(tracks);
            rightActionGroup.union(captions);
            rightActionGroup.union(options);
            rightActionGroup.union(fit);
            rightActionGroup.union(subtitleDelay);
            int freeLaneLeft = orbitMark.right + dpPixels(8);
            int freeLaneRight = rightActionGroup.top >= title.bottom
                    ? screen.right - dpPixels(3) : rightActionGroup.left - dpPixels(3);
            Rect freeLane = new Rect(freeLaneLeft, title.top, freeLaneRight, title.bottom);
            Bitmap titleScreenshot = ui.takeScreenshot();
            assertNotNull("player screenshot is available to measure rendered title ink", titleScreenshot);
            Rect titleInk;
            try {
                titleInk = renderedTextInkBounds(titleScreenshot, freeLane,
                        PLAYER_TITLE_TEXT_COLOR, 24);
            } finally {
                titleScreenshot.recycle();
            }
            assertTrue("phone title begins beside the Auras mark and stays clear of right actions",
                    !titleInk.isEmpty()
                            && titleInk.left >= orbitMark.right + dpPixels(3)
                            && Math.abs(titleInk.left - freeLane.left) <= dpPixels(3)
                            && titleInk.right <= freeLaneRight
                            && titleInk.right <= freeLane.right);
            System.out.println("JELLYFIN_PLAYER_PHONE_TITLE_INK lane=" + freeLane.toShortString()
                    + " renderedInk=" + titleInk.toShortString()
                    + " logo=" + orbitMark.toShortString()
                    + " rightActions=" + rightActionGroup.toShortString());
            recordMockup("phone rendered title follows the Auras mark and stays clear of right actions",
                    !titleInk.isEmpty()
                            && titleInk.left >= orbitMark.right + dpPixels(3)
                            && Math.abs(titleInk.left - freeLane.left) <= dpPixels(3)
                            && titleInk.right <= freeLaneRight
                            && titleInk.right <= freeLane.right,
                    "renderedInk=" + titleInk.toShortString()
                            + " lane=" + freeLane.toShortString()
                            + " logo=" + orbitMark.toShortString()
                            + " rightActions=" + rightActionGroup.toShortString());
            recordMockup("phone Sources, captions, Tracks, speed, fit, and subtitle delay stay ordered across the top-right",
                    sources.left < captions.left && captions.left < tracks.left
                            && tracks.left < options.left && options.left < fit.left
                            && fit.left < subtitleDelay.left
                            && Math.abs(sources.top - tracks.top) <= dpPixels(12)
                            && Math.abs(tracks.top - options.top) <= dpPixels(12)
                            && Math.abs(options.top - fit.top) <= dpPixels(12)
                            && Math.abs(fit.top - subtitleDelay.top) <= dpPixels(12),
                    "sources=" + sources.toShortString() + " captions=" + captions.toShortString()
                            + " tracks=" + tracks.toShortString() + " speed=" + options.toShortString()
                            + " fit=" + fit.toShortString()
                            + " subtitleDelay=" + subtitleDelay.toShortString());
            recordMockup("phone timeline remains near the bottom edge",
                    timeline.bottom >= screen.bottom - Math.round(screen.height() * 0.20f),
                    "timeline=" + timeline.toShortString() + " screen=" + screen.toShortString());
            float density = target.getResources().getDisplayMetrics().density;
            float titleHeightDp = title.height() / density;
            recordMockup("phone title typography follows the 19sp target",
                    titleHeightDp <= 32f, "heightDp=" + titleHeightDp);
        }
    }

    private void assertPlaybackAccessibilityState(boolean isPlaying) throws Exception {
        assertPlaybackAccessibilityState(isPlaying,
                awaitExact(isPlaying ? "Pause playback" : "Resume playback", UI_WAIT_MS));
    }

    private void assertPlaybackAccessibilityState(boolean isPlaying, AccessibilityNodeInfo control) {
        String description = isPlaying ? "Pause playback" : "Resume playback";
        String visibleGlyph = isPlaying ? "Ⅱ" : "▶";
        assertTrue(description + " remains clickable", control.isClickable());
        assertTrue(description + " remains focusable", control.isFocusable());
        assertEquals(description + " exposes the current playing state", isPlaying, control.isSelected());
        assertEquals(description + " keeps the matching visible glyph", visibleGlyph,
                control.getText().toString().trim());
        System.out.println("JELLYFIN_PLAYER_ACCESSIBLE_STATE description=" + description
                + " selected=" + control.isSelected() + " clickable=" + control.isClickable()
                + " focusable=" + control.isFocusable() + " glyph=" + visibleGlyph);
    }

    private void assertPrimaryTransportVisualState(boolean focused, String playbackState)
            throws Exception {
        String description = "paused".equals(playbackState) ? "Resume playback" : "Pause playback";
        AccessibilityNodeInfo control = awaitExact(description, UI_WAIT_MS);
        if (television) {
            assertEquals("TV primary transport has the expected natural focus state",
                    focused, control.isFocused());
        }
        Rect bounds = new Rect();
        control.getBoundsInScreen(bounds);
        int expectedSurface = focused ? Color.WHITE : 0xFFF2F3F0;
        int inset = dpPixels(4);
        int sampleOffset = Math.min(dpPixels(24), Math.max(0, bounds.width() / 2 - inset));
        int actualSurface = sampleTransportSurfaceColor(bounds, sampleOffset, 0);
        recordMockup("primary transport uses the mockup " + (focused ? "focused" : "base")
                        + " light surface while " + playbackState,
                isNearColor(actualSurface, expectedSurface, focused ? 1 : 18),
                "focused=" + focused + " expected=" + colorHex(expectedSurface)
                        + " actual=" + colorHex(actualSurface) + " bounds=" + bounds.toShortString());
        boolean darkGlyph = hasDarkPrimaryGlyph(bounds);
        recordMockup("primary transport keeps its dark glyph visible while " + playbackState,
                darkGlyph, "focused=" + focused + " bounds=" + bounds.toShortString());
        System.out.println("JELLYFIN_PRIMARY_VISUAL_STATE device=" + (television ? "tv" : "phone")
                + " state=" + playbackState + " focused=" + focused
                + " surface=" + colorHex(actualSurface) + " darkGlyph=" + darkGlyph
                + " bounds=" + bounds.toShortString());
    }

    private void assertTvFocusedTransportMatchesMockup(OrbitPlayerActivity playerActivity) throws Exception {
        if (!television) return;
        AccessibilityNodeInfo mainControl = awaitActualTvFocus(playerActivity, "Pause playback");
        System.out.println("JELLYFIN_TV_DPAD_INITIAL mainFocused=" + mainControl.isFocused()
                + " focusable=" + mainControl.isFocusable() + " current=" + mainControl.getContentDescription());
        assertTrue("TV player opens with the main transport focused", mainControl.isFocused());
        AccessibilityNodeInfo timeline = awaitExact("Playback timeline", UI_WAIT_MS);
        assertFalse("TV timeline remains exposed to accessibility without a separate remote focus stop",
                timeline.isFocusable());
        Rect mainBounds = new Rect();
        mainControl.getBoundsInScreen(mainBounds);

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        SystemClock.sleep(150L);
        AccessibilityNodeInfo sources = awaitActualTvFocus(playerActivity, "≋  Sources · 1");
        assertTrue("TV D-pad down moves from the main transport to the lower action row",
                sources.isFocused());

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        SystemClock.sleep(150L);
        AccessibilityNodeInfo captions = awaitActualTvFocus(playerActivity, "Captions off");
        assertTrue("TV D-pad right moves from Sources to Captions", captions.isFocused());

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        SystemClock.sleep(150L);
        AccessibilityNodeInfo tracks = awaitActualTvFocus(playerActivity, "♫  Tracks");
        assertTrue("TV D-pad right moves from Captions to Tracks", tracks.isFocused());

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        SystemClock.sleep(150L);
        AccessibilityNodeInfo options = awaitActualTvFocus(playerActivity, "Speed 1×");
        assertTrue("TV D-pad right moves from Tracks to Speed", options.isFocused());

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        SystemClock.sleep(150L);
        tracks = awaitActualTvFocus(playerActivity, "♫  Tracks");
        assertTrue("TV D-pad left returns from Speed to Tracks", tracks.isFocused());

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        SystemClock.sleep(150L);
        captions = awaitActualTvFocus(playerActivity, "Captions off");
        assertTrue("TV D-pad left returns from Tracks to Captions", captions.isFocused());

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        SystemClock.sleep(150L);
        sources = awaitActualTvFocus(playerActivity, "≋  Sources · 1");
        assertTrue("TV D-pad left returns from Captions to Sources", sources.isFocused());

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
        SystemClock.sleep(150L);
        AccessibilityNodeInfo returnedMainControl = awaitActualTvFocus(playerActivity, "Pause playback");
        assertTrue("TV D-pad up returns directly from lower actions to Play/Pause",
                returnedMainControl.isFocused());
        assertPlaybackAccessibilityState(true, returnedMainControl);

        System.out.println("JELLYFIN_TV_TRANSPORT_FOCUS_ACCEPTED playPause="
                + mainBounds.toShortString() + " timeline=" + bounds(timeline)
                + " sourcesFocused=" + sources.isFocused()
                + " captionsFocused=" + captions.isFocused()
                + " tracksFocused=" + tracks.isFocused()
                + " optionsFocused=" + options.isFocused()
                + " playbackRunning=true");
    }

    // Read the focused View and its fresh accessibility snapshot together.
    // UiAutomation window-root queries may wait for idle while playback is
    // producing timeline events; that can exceed the real 5.5s auto-hide.
    // No focus is requested and no keys are repeated by this assertion.
    private AccessibilityNodeInfo awaitActualTvFocus(OrbitPlayerActivity activity, String label) {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        long deadline = SystemClock.elapsedRealtime() + 1_500L;
        AtomicReference<AccessibilityNodeInfo> observed = new AtomicReference<>();
        AtomicReference<String> detail = new AtomicReference<>("<none>");
        do {
            instrumentation.runOnMainSync(() -> {
                View focus = activity.getWindow().getDecorView().findFocus();
                if (focus == null) {
                    detail.set("<no focused View>");
                    return;
                }
                AccessibilityNodeInfo node = focus.createAccessibilityNodeInfo();
                CharSequence text = node.getText();
                CharSequence description = node.getContentDescription();
                detail.set("text=" + text + " description=" + description
                        + " shown=" + focus.isShown() + " actualFocus=" + focus.hasFocus()
                        + " nodeFocus=" + node.isFocused());
                boolean exact = matchesExactUiLabel(text, label)
                        || matchesExactUiLabel(description, label);
                Rect visible = new Rect();
                if (exact && focus.hasFocus() && focus.isShown() && focus.isEnabled()
                        && focus.isFocusable() && focus.getGlobalVisibleRect(visible)
                        && !visible.isEmpty() && node.isFocused() && node.isVisibleToUser()) {
                    observed.set(node);
                } else {
                    node.recycle();
                }
            });
            if (observed.get() != null) return observed.get();
            SystemClock.sleep(30L);
        } while (SystemClock.elapsedRealtime() < deadline);
        dumpAccessibilityFailureState("expected focused TV control " + label + "; " + detail.get());
        throw new AssertionError("expected visible, enabled, actually focused TV control "
                + label + "; " + detail.get());
    }
    private float playerTextSizeSp(OrbitPlayerActivity playerActivity, String fieldName)
            throws Exception {
        java.lang.reflect.Field field = OrbitPlayerActivity.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        Object value = field.get(playerActivity);
        assertTrue("player " + fieldName + " is a TextView", value instanceof android.widget.TextView);
        float pixelsPerSp = android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP, 1f,
                target.getResources().getDisplayMetrics());
        return ((android.widget.TextView) value).getTextSize() / pixelsPerSp;
    }

    private String describeTransportFocus() {
        String[] labels = {"Stop playback and return to title details", "Replay from beginning",
                "Pause playback", "Resume playback", "Playback timeline", "≋  Sources · 1", "Options"};
        for (String label : labels) {
            AccessibilityNodeInfo node = findExact(label);
            if (node != null && node.isFocused()) return label;
        }
        return "none";
    }

    private static Rect bounds(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        if (node != null) node.getBoundsInScreen(bounds);
        return bounds;
    }

    private int sampleTransportSurfaceColor(Rect bounds, int horizontalOffset, int verticalOffset) {
        Bitmap screenshot = ui.takeScreenshot();
        assertNotNull("TV focus screenshot is available", screenshot);
        try {
            int x = Math.max(0, Math.min(screenshot.getWidth() - 1,
                    bounds.centerX() + horizontalOffset));
            int y = Math.max(0, Math.min(screenshot.getHeight() - 1,
                    bounds.centerY() + verticalOffset));
            return screenshot.getPixel(x, y);
        } finally {
            screenshot.recycle();
        }
    }

    private boolean hasDarkPrimaryGlyph(Rect bounds) {
        Bitmap screenshot = ui.takeScreenshot();
        assertNotNull("primary transport glyph screenshot is available", screenshot);
        try {
            int radius = dpPixels(18);
            int left = Math.max(bounds.left, bounds.centerX() - radius);
            int right = Math.min(bounds.right - 1, bounds.centerX() + radius);
            int top = Math.max(bounds.top, bounds.centerY() - radius);
            int bottom = Math.min(bounds.bottom - 1, bounds.centerY() + radius);
            for (int y = top; y <= bottom; y++) {
                for (int x = left; x <= right; x++) {
                    if (isNearColor(screenshot.getPixel(x, y), 0xFF101316, 28)) return true;
                }
            }
            return false;
        } finally {
            screenshot.recycle();
        }
    }

    private Rect focusedTransportSurfaceBounds(Rect semanticBounds, int expectedColor,
                                               int colorTolerance) {
        Bitmap screenshot = ui.takeScreenshot();
        assertNotNull("TV focused transport screenshot is available", screenshot);
        try {
            int radius = dpPixels(45);
            int left = Math.max(0, semanticBounds.centerX() - radius);
            int right = Math.min(screenshot.getWidth() - 1, semanticBounds.centerX() + radius);
            int top = Math.max(0, semanticBounds.centerY() - radius);
            int bottom = Math.min(screenshot.getHeight() - 1, semanticBounds.centerY() + radius);
            int width = right - left + 1;
            int height = bottom - top + 1;
            boolean[] visited = new boolean[width * height];
            int[] queue = new int[width * height];
            int seedX = Math.min(right, semanticBounds.centerX() + dpPixels(15));
            int seedY = semanticBounds.centerY();
            int seed = (seedY - top) * width + seedX - left;
            if (!isNearColor(screenshot.getPixel(seedX, seedY), expectedColor, colorTolerance)) {
                return new Rect();
            }
            queue[0] = seed;
            visited[seed] = true;
            int read = 0;
            int write = 1;
            int minX = seedX;
            int minY = seedY;
            int maxX = seedX;
            int maxY = seedY;
            while (read < write) {
                int index = queue[read++];
                int x = left + index % width;
                int y = top + index / width;
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                int[] neighbors = {index - 1, index + 1, index - width, index + width};
                for (int neighbor : neighbors) {
                    if (neighbor < 0 || neighbor >= visited.length || visited[neighbor]) continue;
                    int neighborX = left + neighbor % width;
                    int neighborY = top + neighbor / width;
                    if (Math.abs(neighborX - x) + Math.abs(neighborY - y) != 1) continue;
                    visited[neighbor] = true;
                    if (isNearColor(screenshot.getPixel(neighborX, neighborY),
                            expectedColor, colorTolerance)) {
                        queue[write++] = neighbor;
                    }
                }
            }
            Rect bounds = new Rect(minX, minY, maxX + 1, maxY + 1);
            System.out.println("JELLYFIN_TV_FOCUSED_TRANSPORT_PIXELS expected=" + colorHex(expectedColor)
                    + " bounds=" + bounds.toShortString());
            return bounds;
        } finally {
            screenshot.recycle();
        }
    }

    private boolean isNearColor(int actual, int expected, int tolerance) {
        return Math.abs(Color.red(actual) - Color.red(expected)) <= tolerance
                && Math.abs(Color.green(actual) - Color.green(expected)) <= tolerance
                && Math.abs(Color.blue(actual) - Color.blue(expected)) <= tolerance;
    }

    private String colorHex(int color) {
        return String.format(java.util.Locale.ROOT, "#%02X%02X%02X",
                Color.red(color), Color.green(color), Color.blue(color));
    }

    private void assertSelectedTitleRuntime(int expectedYear, String expectedRuntime) {
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        String prefix = expectedYear + "  ·  Movie  ·  Runtime ";
        AccessibilityNodeInfo metadata = findTextStartingWith(root,
                prefix);
        assertNotNull("selected title details show runtime metadata in the active window", metadata);
        String actual = metadata.getText().toString().trim();
        String expected = expectedYear + "  ·  Movie  ·  " + expectedRuntime;
        assertEquals("selected title runtime must match its positive sub-minute duration",
                expected, actual);
    }

    private AccessibilityNodeInfo findTextStartingWith(AccessibilityNodeInfo node, String prefix) {
        if (node == null) return null;
        CharSequence text = node.getText();
        if (node.isVisibleToUser() && text != null && text.toString().trim().startsWith(prefix)) {
            return node;
        }
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo found = findTextStartingWith(node.getChild(index), prefix);
            if (found != null) return found;
        }
        return null;
    }

    private Rect visibleBounds(String label) {
        AccessibilityNodeInfo node = awaitExact(label, UI_WAIT_MS);
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        assertTrue("player control bounds are non-empty for " + label, !bounds.isEmpty());
        return bounds;
    }

    private void tapControlCenter(String label) {
        Rect bounds = visibleBounds(label);
        injectTap(bounds.centerX(), bounds.centerY(), label);
    }

    private void tapBackControlCenterWhenVisible() throws Exception {
        String label = "Stop playback and return to title details";
        AccessibilityWindowInfo playerWindow = awaitOrbitApplicationWindow(UI_WAIT_MS);
        AccessibilityNodeInfo playerRoot = playerWindow.getRoot();
        AccessibilityNodeInfo backControl = playerRoot == null ? null : findExact(playerRoot, label);
        if (backControl == null) {
            Rect playerBounds = new Rect();
            playerWindow.getBoundsInScreen(playerBounds);
            assertTrue("player surface bounds are available to reveal controls", !playerBounds.isEmpty());
            // Stay below the top bar and above the centered transport controls.
            int revealControlsY = playerBounds.top + Math.round(playerBounds.height() * 0.25f);
            injectTap(playerBounds.centerX(), revealControlsY, "empty upper-middle video area");
            backControl = awaitExactInOrbitApplicationWindow(label, UI_WAIT_MS);
            assertPlaybackAccessibilityState(true);
        }
        Rect backBounds = new Rect();
        backControl.getBoundsInScreen(backBounds);
        assertTrue("player back control bounds are available", !backBounds.isEmpty());
        injectTap(backBounds.centerX(), backBounds.centerY(), label);
    }

    private AccessibilityWindowInfo awaitOrbitApplicationWindow(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            AccessibilityWindowInfo playerWindow = findTopmostOrbitApplicationWindow();
            if (playerWindow != null) return playerWindow;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        dumpAccessibilityFailureState("Orbit player application window is unavailable");
        throw new AssertionError("No visible application window belongs to the Orbit target package.");
    }

    private AccessibilityWindowInfo findTopmostOrbitApplicationWindow() {
        AccessibilityWindowInfo candidate = null;
        int highestLayer = Integer.MIN_VALUE;
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            Rect bounds = new Rect();
            window.getBoundsInScreen(bounds);
            if (bounds.isEmpty()) continue;
            AccessibilityNodeInfo rootNode = window.getRoot();
            if (rootNode == null) continue;
            CharSequence packageName = rootNode.getPackageName();
            if (packageName == null || !target.getPackageName().contentEquals(packageName)) continue;
            if (window.getLayer() > highestLayer) {
                candidate = window;
                highestLayer = window.getLayer();
            }
        }
        return candidate;
    }

    private AccessibilityNodeInfo awaitExactInOrbitApplicationWindow(String label, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            AccessibilityWindowInfo playerWindow = findTopmostOrbitApplicationWindow();
            AccessibilityNodeInfo rootNode = playerWindow == null ? null : playerWindow.getRoot();
            AccessibilityNodeInfo node = rootNode == null ? null : findExact(rootNode, label);
            if (node != null) return node;
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        dumpAccessibilityFailureState("missing visible Orbit player control: " + label);
        throw new AssertionError("Expected visible control is missing from the Orbit player window: "
                + label);
    }

    private void injectTap(float x, float y, String targetName) {
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        MotionEvent up = null;
        try {
            assertTrue("touch down is injected for " + targetName, ui.injectInputEvent(down, true));
            long upTime = Math.max(downTime, SystemClock.uptimeMillis());
            up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0);
            up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            assertTrue("touch up is injected for " + targetName, ui.injectInputEvent(up, true));
        } finally {
            if (up != null) up.recycle();
            down.recycle();
        }
    }

    private Rect renderedTextInkBounds(Bitmap screenshot, Rect region, int textColor, int tolerance) {
        int left = Math.max(0, region.left);
        int top = Math.max(0, region.top);
        int right = Math.min(screenshot.getWidth(), region.right);
        int bottom = Math.min(screenshot.getHeight(), region.bottom);
        int minX = right;
        int minY = bottom;
        int maxX = -1;
        int maxY = -1;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                if (!isNearColor(screenshot.getPixel(x, y), textColor, tolerance)) continue;
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
            }
        }
        return maxX < minX || maxY < minY
                ? new Rect() : new Rect(minX, minY, maxX + 1, maxY + 1);
    }

    private Rect visibleBoundsStartingWith(String prefix) {
        long deadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
        do {
            AccessibilityNodeInfo node = findTextStartingWith(ui.getRootInActiveWindow(), prefix);
            if (node != null) {
                Rect bounds = new Rect();
                node.getBoundsInScreen(bounds);
                if (!bounds.isEmpty()) return bounds;
            }
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Expected visible text beginning with " + prefix + " is missing");
    }

    private int dpPixels(float value) {
        return Math.round(value * target.getResources().getDisplayMetrics().density);
    }

    private void assertPhoneTouchTargetAtLeast48dp(String label,
                                                    AccessibilityNodeInfo node) {
        Rect bounds = nodeBounds(node);
        int minimum = dpPixels(48);
        assertTrue(label + " touch target is at least 48dp",
                bounds.width() >= minimum && bounds.height() >= minimum);
    }

    private boolean hasAtLeast48dp(AccessibilityNodeInfo node) {
        Rect bounds = nodeBounds(node);
        int minimum = dpPixels(48);
        return bounds.width() >= minimum && bounds.height() >= minimum;
    }

    private Rect nodeBounds(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return bounds;
    }

    private void recordControlSize(String name, Rect bounds, int expectedPx) {
        recordMockup(name + " control matches the scaled mockup " + expectedPx + "px square",
                Math.abs(bounds.width() - expectedPx) <= dpPixels(1)
                        && Math.abs(bounds.height() - expectedPx) <= dpPixels(1),
                "actual=" + bounds.toShortString());
    }

    private void recordMockup(String requirement, boolean passed, String actual) {
        layoutObservations.add(requirement + " referenceStatus="
                + (passed ? "WITHIN_REFERENCE" : "OUTSIDE_REFERENCE") + " [" + actual + "]");
    }

    private void recordMockup(String requirement, boolean passed) {
        recordMockup(requirement, passed, "observed bounds/position did not match");
    }

    private void logLayoutObservations() {
        for (String observation : layoutObservations) {
            System.out.println("JELLYFIN_LAYOUT_OBSERVATION=" + observation);
        }
    }

    private CapturedRequest awaitProgressAdvancingBeyond(long previousPositionTicks, long timeoutMs)
            throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            for (CapturedRequest request : fixture.requests()) {
                if (!"POST".equals(request.method)
                        || !"/jellyfin/Sessions/Playing/Progress".equals(request.path)) continue;
                if (request.jsonBody().optLong("PositionTicks", -1L) > previousPositionTicks) {
                    return request;
                }
            }
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        return null;
    }

    private CapturedRequest awaitProgressAtOrBefore(int firstRequestIndex, long maximumPositionTicks,
                                                     long timeoutMs) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            List<CapturedRequest> requests = fixture.requests();
            for (int index = Math.max(0, firstRequestIndex); index < requests.size(); index++) {
                CapturedRequest request = requests.get(index);
                if (!"POST".equals(request.method)
                        || !"/jellyfin/Sessions/Playing/Progress".equals(request.path)) continue;
                if (request.jsonBody().optLong("PositionTicks", Long.MAX_VALUE) <= maximumPositionTicks) {
                    return request;
                }
            }
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        return null;
    }

    // Android accessibility collapses presentation whitespace in button text.
    // Compare the complete label, including glyphs and words, not a substring.
    private static boolean matchesExactUiLabel(CharSequence actual, String expected) {
        return actual != null && normalizeUiLabel(actual).equals(normalizeUiLabel(expected));
    }

    private static String normalizeUiLabel(CharSequence text) {
        return text.toString().replaceAll("[\\s\\p{Z}]+", " ").trim();
    }

    private AccessibilityNodeInfo findExact(String label) {
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        AccessibilityNodeInfo found = root == null ? null : findExact(root, label);
        if (found != null) return found;
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            AccessibilityNodeInfo windowRoot = window.getRoot();
            if (windowRoot == null) continue;
            found = findExact(windowRoot, label);
            if (found != null) return found;
        }
        return null;
    }

    private AccessibilityNodeInfo findExact(AccessibilityNodeInfo node, String label) {
        if (node == null) return null;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        boolean matchesText = matchesExactUiLabel(text, label);
        boolean matchesDescription = matchesExactUiLabel(description, label);
        if (node.isVisibleToUser() && (matchesText || matchesDescription)) {
            return node;
        }
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo found = findExact(node.getChild(index), label);
            if (found != null) return found;
        }
        return null;
    }

    private void setTextByHint(String hintFragment, String value) {
        long deadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
        do {
            AccessibilityNodeInfo root = ui.getRootInActiveWindow();
            AccessibilityNodeInfo field = findHint(root, hintFragment);
            if (field != null) {
                Bundle arguments = new Bundle();
                arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
                assertTrue("visible input accepts test text for " + hintFragment,
                        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments));
                return;
            }
            SystemClock.sleep(80L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("The Jellyfin sign-in field is not visible: " + hintFragment);
    }

    private AccessibilityNodeInfo findHint(AccessibilityNodeInfo node, String hintFragment) {
        if (node == null) return null;
        CharSequence hint = node.getHintText();
        if (hint != null && hint.toString().contains(hintFragment)) return node;
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo found = findHint(node.getChild(index), hintFragment);
            if (found != null) return found;
        }
        return null;
    }

    private void scrollUntilVisible(String label) {
        long deadline = SystemClock.elapsedRealtime() + UI_WAIT_MS;
        do {
            if (findExact(label) != null) return;
            AccessibilityNodeInfo root = ui.getRootInActiveWindow();
            AccessibilityNodeInfo scrollable = findScrollable(root);
            if (scrollable == null || !scrollable.performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.getId())) break;
            SystemClock.sleep(180L);
        } while (SystemClock.elapsedRealtime() < deadline);
        awaitExact(label, 2_000L);
    }

    private void scrollToTop() {
        for (int page = 0; page < 12; page++) {
            AccessibilityNodeInfo scrollable = findScrollable(ui.getRootInActiveWindow());
            if (scrollable == null || !scrollable.performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.getId())) return;
            SystemClock.sleep(100L);
        }
    }

    private AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isScrollable()) return node;
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo found = findScrollable(node.getChild(index));
            if (found != null) return found;
        }
        return null;
    }


    private void capture(String name) throws Exception {
        Bitmap bitmap = ui.takeScreenshot();
        assertNotNull("UI screenshot capture succeeds for " + name, bitmap);
        File directory = new File(target.getCacheDir(), SCREENSHOT_DIR);
        assertTrue("test screenshot directory is app-private and available",
                directory.isDirectory() || directory.mkdirs());
        File destination = new File(directory, "jellyfin-" + (television ? "tv" : "phone")
                + "-" + name + ".png").getAbsoluteFile();
        assertEquals("screenshot path stays directly in the fixture cache directory",
                directory.getCanonicalFile(), destination.getCanonicalFile().getParentFile());
        try (FileOutputStream output = new FileOutputStream(destination)) {
            assertTrue("captured screen is written as PNG", bitmap.compress(Bitmap.CompressFormat.PNG,
                    100, output));
            output.flush();
        } finally {
            bitmap.recycle();
        }
        System.out.println("JELLYFIN_UI_SCREENSHOT name=" + destination.getName()
                + " bytes=" + destination.length() + " sha256=" + sha256(destination));
    }

    private static void dumpAccessibilityNode(AccessibilityNodeInfo node, String label,
            int depth, int maxDepth) {
        if (node == null || depth > maxDepth) return;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        System.out.println(label + " depth=" + depth + " class=" + node.getClassName()
                + " description=" + node.getContentDescription() + " text=" + node.getText()
                + " clickable=" + node.isClickable() + " focusable=" + node.isFocusable()
                + " bounds=" + bounds.toShortString());
        if (depth == maxDepth) return;
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo child = node.getChild(index);
            dumpAccessibilityNode(child, label, depth + 1, maxDepth);
        }
    }

    private void assertNoCleartextConnectionSecret() {
        android.content.SharedPreferences prefs = target.getSharedPreferences(
                "orbit_jellyfin_connection_v1", Context.MODE_PRIVATE);
        assertTrue("Jellyfin connection storage contains only encrypted fields",
                prefs.contains("iv") && prefs.contains("ciphertext") && prefs.getAll().size() == 2);
        for (Object value : prefs.getAll().values()) {
            String serialized = String.valueOf(value);
            assertFalse("credentials are not present in cleartext preferences",
                    serialized.contains(JellyfinFixtureServer.PASSWORD)
                            || serialized.contains(JellyfinFixtureServer.ACCESS_TOKEN));
        }
    }

    private void assertFixtureAuthorization(CapturedRequest request) {
        assertTrue("fixture API and media requests use the authenticated Jellyfin header",
                request.header("authorization").contains(JellyfinFixtureServer.ACCESS_TOKEN));
        assertFalse("the fixture token is not copied into the request URL",
                request.target.toLowerCase(java.util.Locale.ROOT).contains("api_key"));
    }

    private void assertSessionEvent(CapturedRequest request, String itemId, boolean stopped)
            throws Exception {
        assertFixtureAuthorization(request);
        JSONObject body = request.jsonBody();
        assertEquals(itemId, body.getString("ItemId"));
        assertEquals(JellyfinFixtureServer.MEDIA_SOURCE_ID, body.getString("MediaSourceId"));
        assertEquals(JellyfinFixtureServer.PLAY_SESSION_ID, body.getString("PlaySessionId"));
        assertEquals("DirectPlay", body.getString("PlayMethod"));
        assertTrue("Orbit reports a seekable fixture video", body.getBoolean("CanSeek"));
        if (stopped) assertTrue("stopped event has a terminal failure state", body.has("Failed"));
        else assertFalse("start and progress have no stop-only Failed field", body.has("Failed"));
    }

    private String screenshotNames() {
        File directory = new File(target.getCacheDir(), SCREENSHOT_DIR);
        StringBuilder names = new StringBuilder();
        File[] screenshots = directory.listFiles((parent, filename) -> filename.endsWith(".png"));
        if (screenshots != null) {
            for (File screenshot : screenshots) {
                if (names.length() > 0) names.append(',');
                names.append(screenshot.getName());
            }
        }
        return names.toString();
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream input = new java.io.FileInputStream(file)) {
            byte[] bytes = new byte[8192];
            int count;
            while ((count = input.read(bytes)) != -1) digest.update(bytes, 0, count);
        }
        StringBuilder result = new StringBuilder();
        for (byte value : digest.digest()) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static final class TestPlaybackObserver implements PlaybackObserver {
        final AtomicReference<PlaybackSnapshot> latest = new AtomicReference<>();
        private final CountDownLatch started = new CountDownLatch(1);

        boolean awaitStarted(long timeoutMs) throws InterruptedException {
            return started.await(timeoutMs, TimeUnit.MILLISECONDS);
        }

        @Override public void onPlaybackReady(PlaybackSnapshot snapshot) { latest.set(snapshot); }
        @Override public void onPlaybackStarted(PlaybackSnapshot snapshot) {
            latest.set(snapshot);
            started.countDown();
        }
        @Override public void onPlaybackProgress(PlaybackSnapshot snapshot) { latest.set(snapshot); }
        @Override public void onPlaybackError(PlaybackSnapshot snapshot) { latest.set(snapshot); }
        @Override public void onPlaybackStopped(PlaybackSnapshot snapshot, StopReason reason) {
            latest.set(snapshot);
        }
    }
}
