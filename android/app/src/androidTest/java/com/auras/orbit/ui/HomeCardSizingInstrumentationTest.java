package com.auras.orbit.ui;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.auras.orbit.OrbitApplication;
import com.auras.orbit.artwork.ArtworkRepository;
import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.metadata.ActorMetadata;
import com.auras.orbit.metadata.MetadataDisplayProjection;
import com.auras.orbit.metadata.store.OrbitMetadataUserDecisions;
import com.auras.orbit.navigation.ShellRoute;
import com.auras.orbit.navigation.ShellState;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderDescriptor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Covers phone Home card sizes at the requested mockup viewport. */
@RunWith(AndroidJUnit4.class)
public final class HomeCardSizingInstrumentationTest {
    private static final long UI_TIMEOUT_MS = 8_000L;

    private Instrumentation instrumentation;
    private Context target;
    private OrbitShellActivity activity;
    private LocalLibraryStore library;
    private String profileId;

    @Before public void launchOrbitHome() {
        instrumentation = InstrumentationRegistry.getInstrumentation();
        target = instrumentation.getTargetContext();
        assertEquals("Home sizing tests must use the isolated QueueRender app",
                "com.auras.orbit.meta", target.getPackageName());
        OrbitApplication application = (OrbitApplication) target.getApplicationContext();
        if (application.getLocalProfileStore().getActiveProfile() == null) {
            LocalProfileStore.Profile fixture =
                    application.getLocalProfileStore().createProfile("Home sizing fixture");
            assertNotNull("the fixture must create a local profile", fixture);
            application.getLocalProfileStore().selectProfile(fixture.id);
        }
        LocalProfileStore.Profile activeProfile = application.getLocalProfileStore().getActiveProfile();
        assertNotNull("the test profile must remain available", activeProfile);
        profileId = activeProfile.id;
        library = application.getLocalLibraryStore();
        Intent launch = new Intent(target, OrbitShellActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity = (OrbitShellActivity) instrumentation.startActivitySync(launch);
        assertNotNull("OrbitShellActivity must launch", activity);
        // Cold profile reconciliation may wait for provider quiescence for up to
        // 15 seconds. Do not apply the ordinary layout assertion's 8s deadline.
        long deadline = android.os.SystemClock.uptimeMillis() + 45_000L;
        long lastContinue = 0L;
        while (findTagged("nav_HOME") == null
                && android.os.SystemClock.uptimeMillis() < deadline) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastContinue >= 1000L) {
                instrumentation.runOnMainSync(() -> {
                    View button = findTagged(activity.getWindow().getDecorView(), "profile_continue");
                    if (button != null && button.isShown() && button.isEnabled()) button.performClick();
                });
                lastContinue = now;
            }
            android.os.SystemClock.sleep(100L);
        }
        assertNotNull("Cold profile reconciliation must complete before Home sizing assertions",
                findTagged("nav_HOME"));
    }

    @After public void finishFixtureActivity() {
        if (activity != null) {
            instrumentation.runOnMainSync(() -> activity.finish());
            instrumentation.waitForIdleSync();
        }
    }

    @Test public void continueWatchingCardUsesEpisodeCardWidthAnd16To9ArtworkAtPhoneWidths()
            throws Exception {
        int[] cardWidthsPx = new int[2];
        int[] artworkHeightsPx = new int[2];
        AtomicReference<Throwable> failure = new AtomicReference<>();

        instrumentation.runOnMainSync(() -> {
            DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
            int originalWidthPx = metrics.widthPixels;
            float density = metrics.density;
            try {
                int[] viewportWidthsDp = {360, 411};
                for (int index = 0; index < viewportWidthsDp.length; index++) {
                    metrics.widthPixels = Math.round(viewportWidthsDp[index] * density);
                    LinearLayout page = new LinearLayout(activity);
                    page.setOrientation(LinearLayout.VERTICAL);
                    LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(
                            "home-sizing-fixture-" + viewportWidthsDp[index], "fixture",
                            "Sizing Fixture", "MOVIE", "", "", "", "");
                    Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                            "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                            boolean.class, String.class);
                    addRail.setAccessible(true);
                    addRail.invoke(activity, page, Collections.singletonList(title), false,
                            "fixture");

                    HorizontalScrollView rail = (HorizontalScrollView) page.getChildAt(0);
                    LinearLayout cards = (LinearLayout) rail.getChildAt(0);
                    View card = cards.getChildAt(0);
                    int actualWidthPx = card.getLayoutParams().width;
                    cardWidthsPx[index] = actualWidthPx;
                    View artwork = ((ViewGroup) card).getChildAt(0);
                    artwork.measure(View.MeasureSpec.makeMeasureSpec(actualWidthPx -
                                    Math.round(8 * density),
                                    View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0,
                                    View.MeasureSpec.UNSPECIFIED));
                    artworkHeightsPx[index] = artwork.getMeasuredHeight();
                }
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                metrics.widthPixels = originalWidthPx;
            }
        });

        if (failure.get() != null) throw new AssertionError("Could not inspect Home card layout", failure.get());
        float density = activity.getResources().getDisplayMetrics().density;
        int expectedWidthPx = Math.round(176 * density);
        int[] viewportWidthsDp = {360, 411};
        for (int index = 0; index < viewportWidthsDp.length; index++) {
            assertEquals("Continue Watching matches the 176dp provider episode card at "
                            + viewportWidthsDp[index] + "dp phone width",
                    expectedWidthPx, cardWidthsPx[index]);
            assertEquals("Continue Watching artwork preserves 16:9 at "
                            + viewportWidthsDp[index] + "dp phone width",
                    Math.round((cardWidthsPx[index] - Math.round(8 * density)) * 9f / 16f),
                    artworkHeightsPx[index]);
        }
    }

    @Test public void televisionContinueWatchingShowsReadableEpisodeCardAtBothTvWidths()
            throws Exception {
        LocalLibraryStore.SavedTitle series = new LocalLibraryStore.SavedTitle(
                "tv-cw-sizing-fixture", "fixture", "Sizing Fixture Series", "SERIES", "",
                "", "2025", "");
        library.saveTitle(profileId, series);
        assertTrue("episode progress fixture must persist", library.recordPlaybackProgress(
                profileId, series, 12 * 60_000L, 48 * 60_000L, "fixture-episode-7",
                "The Long Black Night", 1, 7));
        LocalLibraryStore.SavedTitle progress = findProgress("tv-cw-sizing-fixture");
        assertNotNull("episode progress fixture must be available", progress);

        int[] viewportWidthsDp = {960, 540};
        int[] expectedCardWidthsDp = {237, 145};
        int[] cardWidthsPx = new int[viewportWidthsDp.length];
        int[] artworkHeightsPx = new int[viewportWidthsDp.length];
        boolean[] progressIndicators = new boolean[viewportWidthsDp.length];
        boolean[] focusableCards = new boolean[viewportWidthsDp.length];
        List<List<String>> visibleLabels = new ArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        instrumentation.runOnMainSync(() -> {
            DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
            int originalWidthPx = metrics.widthPixels;
            float density = metrics.density;
            try {
                for (int index = 0; index < viewportWidthsDp.length; index++) {
                    metrics.widthPixels = Math.round(viewportWidthsDp[index] * density);
                    LinearLayout page = new LinearLayout(activity);
                    page.setOrientation(LinearLayout.VERTICAL);
                    Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                            "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                            boolean.class, String.class);
                    addRail.setAccessible(true);
                    addRail.invoke(activity, page, Collections.singletonList(progress), true,
                            profileId);

                    View card = boundTelevisionContinueCard(page);
                    int actualWidthPx = ((View) card.getParent()).getLayoutParams().width;
                    cardWidthsPx[index] = actualWidthPx;
                    focusableCards[index] = card.isFocusable();
                    progressIndicators[index] = findTagged(card,
                            "home_continue_progress") != null;
                    View artwork = findTagged(card, "home_continue_art");
                    if (artwork != null) {
                        int artworkWidthPx = actualWidthPx - Math.round(8 * density);
                        artwork.measure(View.MeasureSpec.makeMeasureSpec(artworkWidthPx,
                                        View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                        artworkHeightsPx[index] = artwork.getMeasuredHeight();
                    } else {
                        artworkHeightsPx[index] = -1;
                    }
                    ArrayList<String> labels = new ArrayList<>();
                    collectText(card, labels);
                    visibleLabels.add(labels);
                }
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                metrics.widthPixels = originalWidthPx;
            }
        });

        if (failure.get() != null) {
            throw new AssertionError("Could not inspect TV Continue Watching episode card",
                    failure.get());
        }
        float density = activity.getResources().getDisplayMetrics().density;
        for (int index = 0; index < viewportWidthsDp.length; index++) {
            assertEquals("TV Continue Watching uses a readable episode-card width at "
                            + viewportWidthsDp[index] + "dp screen width",
                    Math.round(expectedCardWidthsDp[index] * density), cardWidthsPx[index]);
            assertEquals("TV Continue Watching artwork preserves 16:9 at "
                            + viewportWidthsDp[index] + "dp screen width",
                    Math.round((cardWidthsPx[index] - Math.round(8 * density)) * 9f / 16f),
                    artworkHeightsPx[index]);
            assertTrue("series title remains visible on TV", visibleLabels.get(index)
                    .contains("Sizing Fixture Series"));
            assertTrue("season and episode remain readable as their own label on TV",
                    visibleLabels.get(index).contains("S1 · E07"));
            assertTrue("episode title remains readable as its own label on TV",
                    visibleLabels.get(index).contains("The Long Black Night"));
            assertTrue("remaining time remains visible on TV",
                    visibleLabels.get(index).contains("36 min left"));
            assertTrue("TV episode artwork retains its playback progress indicator",
                    progressIndicators[index]);
            assertTrue("TV episode cards remain reachable by remote focus",
                    focusableCards[index]);
        }
    }

    @Test public void continueWatchingRestoresCachedEpisodeArtworkAndKeepsLegacyTitleArt()
            throws Exception {
        String episodeArtworkRef = libraryArtworkReference('b');
        String titleArtworkRef = libraryArtworkReference('d');
        writeLibraryArtwork(episodeArtworkRef, Color.rgb(35, 190, 80));
        writeLibraryArtwork(titleArtworkRef, Color.rgb(205, 45, 35));

        LocalLibraryStore.SavedTitle series = new LocalLibraryStore.SavedTitle(
                "cw-artwork-series-fixture", "fixture", "Fixture Series", "SERIES", "",
                titleArtworkRef, "2024", "");
        LocalLibraryStore.SavedTitle movie = new LocalLibraryStore.SavedTitle(
                "cw-artwork-movie-fixture", "fixture", "Fixture Movie", "MOVIE", "",
                titleArtworkRef, "2024", "");
        LocalLibraryStore.SavedTitle legacy = new LocalLibraryStore.SavedTitle(
                "cw-artwork-legacy-fixture", "fixture", "Legacy Movie", "MOVIE", "",
                titleArtworkRef, "2024", "");
        LocalLibraryStore.SavedTitle correctedTuple = new LocalLibraryStore.SavedTitle(
                "cw-artwork-tie-fixture", "fixture", "Tie Fixture Series", "SERIES", "",
                "", "2024", "");
        library.saveTitle(profileId, series);
        library.saveTitle(profileId, movie);
        library.saveTitle(profileId, correctedTuple);
        Method recordProgress = LocalLibraryStore.class.getMethod("recordPlaybackProgress",
                String.class, LocalLibraryStore.SavedTitle.class, long.class, long.class,
                String.class, String.class, int.class, int.class, String.class);
        assertEquals(Boolean.TRUE, recordProgress.invoke(library, profileId, series, 500_000L,
                1_800_000L, "fixture-episode-7", "The Still", 1, 7, episodeArtworkRef));
        assertEquals(Boolean.TRUE, recordProgress.invoke(library, profileId, movie, 300_000L,
                1_200_000L, "", "", -1, -1, titleArtworkRef));
        assertEquals(Boolean.TRUE, recordProgress.invoke(library, profileId, correctedTuple,
                400_000L, 1_800_000L, "fixture-episode-7", "The Still", 1, 7,
                episodeArtworkRef));
        assertTrue("legacy progress fixture must persist",
                library.recordPlaybackProgress(profileId, legacy, 200_000L, 1_000_000L,
                        "", "", -1, -1));

        LocalLibraryStore.SavedTitle savedSeries = findProgress("cw-artwork-series-fixture");
        LocalLibraryStore.SavedTitle savedMovie = findProgress("cw-artwork-movie-fixture");
        assertNotNull("series progress must be retained", savedSeries);
        assertNotNull("movie progress must be retained", savedMovie);
        Field artworkRef = LocalLibraryStore.SavedTitle.class.getField("resumeArtworkRef");
        assertEquals("series must retain its active episode still", episodeArtworkRef,
                artworkRef.get(savedSeries));
        assertEquals("movies must retain their landscape title artwork", titleArtworkRef,
                artworkRef.get(savedMovie));
        LocalLibraryStore.SavedTitle savedLegacy = findProgress("cw-artwork-legacy-fixture");
        assertNotNull("legacy progress must remain available", savedLegacy);
        assertEquals("legacy rows have no episode resume reference", "",
                artworkRef.get(savedLegacy));

        JSONObject archive = exportFixtureProfileArchive();
        JSONObject archiveRow = findArchiveProgress(archive, "cw-artwork-series-fixture");
        assertTrue("archives must omit device-local resume image refs",
                !archiveRow.has("resumeArtworkRef"));
        assertEquals("archives must omit device-local title art refs", "",
                archiveRow.optString("posterUrl"));
        JSONObject savedTitleRow = findArchiveSavedTitle(archive, "cw-artwork-series-fixture");
        assertTrue("saved-title archive rows must omit device-local resume refs",
                !savedTitleRow.has("resumeArtworkRef"));
        assertEquals("saved-title archive rows must omit local image refs", "",
                savedTitleRow.optString("posterUrl"));
        validateArchiveRow(archiveRow);
        JSONObject legacyRow = new JSONObject(archiveRow.toString());
        legacyRow.remove("resumeArtworkRef");
        validateArchiveRow(legacyRow);
        assertEquals("old archives default to no resume artwork", "",
                importResumeArtworkValue(legacyRow));
        JSONObject sameEpisodeArchive = new JSONObject(archive.toString());
        setArchiveResumeEpisode(findArchiveProgress(sameEpisodeArchive,
                        "cw-artwork-series-fixture"),
                "fixture-episode-7", "The Still", 1, 7);
        setArchiveResumeEpisode(findArchiveSavedTitle(sameEpisodeArchive,
                        "cw-artwork-series-fixture"),
                "fixture-episode-7", "The Still", 1, 7);
        Set<String> knownProfileIds = knownProfileIds();
        Set<String> archiveProfileIds = archiveProfileIds(sameEpisodeArchive);
        assertTrue("every exported profile must be present before merging; known="
                        + knownProfileIds + ", archive=" + archiveProfileIds,
                knownProfileIds.containsAll(archiveProfileIds));
        library.mergeArchiveState(sameEpisodeArchive, knownProfileIds,
                UUID.randomUUID().toString());
        assertEquals("archive merge must retain episode art", episodeArtworkRef,
                artworkRef.get(findProgress("cw-artwork-series-fixture")));
        assertEquals("archive merge must retain saved-title episode art", episodeArtworkRef,
                artworkRef.get(library.getSavedTitle(profileId, "cw-artwork-series-fixture")));

        JSONObject correctedTupleArchive = new JSONObject(archive.toString());
        JSONObject correctedTupleProgress = findArchiveProgress(correctedTupleArchive,
                "cw-artwork-tie-fixture");
        JSONObject correctedTupleTitle = findArchiveSavedTitle(correctedTupleArchive,
                "cw-artwork-tie-fixture");
        long equalUpdatedAt = correctedTupleProgress.getLong("updatedAt");
        setArchiveResumeEpisodeTuple(correctedTupleProgress, "fixture-episode-7", "The Still", 1, 8);
        setArchiveResumeEpisodeTuple(correctedTupleTitle, "fixture-episode-7", "The Still", 1, 8);
        assertEquals("corrected tuple import must retain the current timestamp", equalUpdatedAt,
                correctedTupleProgress.getLong("updatedAt"));
        assertEquals("tie fixture must be an equal-timestamp merge", equalUpdatedAt,
                findProgress("cw-artwork-tie-fixture").updatedAt);
        LocalLibraryStore.SavedTitle currentSavedTitle =
                library.getSavedTitle(profileId, "cw-artwork-tie-fixture");
        assertNotNull("saved-title tie fixture must exist before archive merge", currentSavedTitle);
        assertEquals("saved-title archive row must match the current row timestamp",
                correctedTupleTitle.getLong("updatedAt"), currentSavedTitle.updatedAt);
        library.mergeArchiveState(correctedTupleArchive, knownProfileIds(),
                UUID.randomUUID().toString());
        LocalLibraryStore.SavedTitle correctedProgress = findProgress("cw-artwork-tie-fixture");
        assertEquals("the greater corrected episode number must win an equal-timestamp tie", 8,
                correctedProgress.resumeEpisodeNumber);
        assertEquals("same episode ID correction must preserve its local still", episodeArtworkRef,
                artworkRef.get(correctedProgress));
        LocalLibraryStore.SavedTitle correctedSavedTitle =
                library.getSavedTitle(profileId, "cw-artwork-tie-fixture");
        assertEquals("saved-title tie correction must be applied", 8,
                correctedSavedTitle.resumeEpisodeNumber);
        assertEquals("saved-title same-episode correction must preserve its still", episodeArtworkRef,
                artworkRef.get(correctedSavedTitle));

        JSONObject newerMovieArchive = new JSONObject(archive.toString());
        advanceArchiveUpdatedAt(findArchiveProgress(newerMovieArchive,
                "cw-artwork-movie-fixture"));
        advanceArchiveUpdatedAt(findArchiveSavedTitle(newerMovieArchive,
                "cw-artwork-movie-fixture"));
        library.mergeArchiveState(newerMovieArchive, knownProfileIds(),
                UUID.randomUUID().toString());
        assertEquals("newer movie progress without an episode tuple must retain landscape art",
                titleArtworkRef, artworkRef.get(findProgress("cw-artwork-movie-fixture")));
        assertEquals("newer movie saved-title row must retain landscape art", titleArtworkRef,
                artworkRef.get(library.getSavedTitle(profileId, "cw-artwork-movie-fixture")));

        ArrayList<LocalLibraryStore.SavedTitle> titles = new ArrayList<>();
        titles.add(findProgress("cw-artwork-series-fixture"));
        titles.add(findProgress("cw-artwork-movie-fixture"));
        titles.add(findProgress("cw-artwork-legacy-fixture"));
        AtomicReference<View[]> cards = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            LinearLayout page = new LinearLayout(activity);
            Method addRail = null;
            try {
                addRail = OrbitShellActivity.class.getDeclaredMethod(
                        "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                        boolean.class, String.class);
                addRail.setAccessible(true);
                addRail.invoke(activity, page, titles, false, profileId);
                measureAndLayout(page);
                HorizontalScrollView rail = (HorizontalScrollView) page.getChildAt(0);
                LinearLayout row = (LinearLayout) rail.getChildAt(0);
                cards.set(new View[]{row.getChildAt(0), row.getChildAt(1), row.getChildAt(2)});
            } catch (Throwable error) {
                throw new AssertionError("Could not build artwork fixture cards", error);
            }
        });
        assertNotNull("the Home rail must create both artwork cards", cards.get());
        awaitUi("episode still artwork", () -> hasLoadedArtwork(cards.get()[0]));
        awaitUi("movie backdrop artwork", () -> hasLoadedArtwork(cards.get()[1]));
        awaitUi("legacy title artwork", () -> hasLoadedArtwork(cards.get()[2]));
        Bitmap episodeBitmap = ((BitmapDrawable) continueArtworkImage(cards.get()[0])
                .getDrawable()).getBitmap();
        int episodeColor = episodeBitmap.getPixel(10, 10);
        assertTrue("series cards must show the cached episode still ahead of title art",
                Color.green(episodeColor) > Color.red(episodeColor));
        Bitmap movieBitmap = ((BitmapDrawable) continueArtworkImage(cards.get()[1])
                .getDrawable()).getBitmap();
        int movieColor = movieBitmap.getPixel(10, 10);
        assertTrue("movie cards must show their retained landscape backdrop",
                Color.red(movieColor) > Color.green(movieColor));
        Bitmap legacyBitmap = ((BitmapDrawable) continueArtworkImage(cards.get()[2])
                .getDrawable()).getBitmap();
        int legacyColor = legacyBitmap.getPixel(10, 10);
        assertTrue("legacy rows must fall back to their retained title art",
                Color.red(legacyColor) > Color.green(legacyColor));
        assertNotNull("episode-card progress must remain visible",
                findTagged(cards.get()[0], "home_continue_progress"));

        JSONObject nextEpisodeArchive = new JSONObject(sameEpisodeArchive.toString());
        JSONObject nextEpisodeProgress = findArchiveProgress(nextEpisodeArchive,
                "cw-artwork-series-fixture");
        JSONObject nextEpisodeTitle = findArchiveSavedTitle(nextEpisodeArchive,
                "cw-artwork-series-fixture");
        setArchiveResumeEpisode(nextEpisodeProgress, "fixture-episode-8", "Next Still", 1, 8);
        setArchiveResumeEpisode(nextEpisodeTitle, "fixture-episode-8", "Next Still", 1, 8);
        library.mergeArchiveState(nextEpisodeArchive, knownProfileIds(),
                UUID.randomUUID().toString());
        LocalLibraryStore.SavedTitle changedEpisode = findProgress("cw-artwork-series-fixture");
        assertEquals("a different imported episode must clear its stale playback artwork", "",
                artworkRef.get(changedEpisode));
        assertEquals("saved-title progress must clear stale episode artwork too", "",
                artworkRef.get(library.getSavedTitle(profileId, "cw-artwork-series-fixture")));
        assertEquals("the newer imported episode tuple must be applied", "fixture-episode-8",
                changedEpisode.resumeEpisodeId);

        AtomicReference<View> changedEpisodeCard = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            LinearLayout page = new LinearLayout(activity);
            try {
                Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                        "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                        boolean.class, String.class);
                addRail.setAccessible(true);
                addRail.invoke(activity, page, Collections.singletonList(changedEpisode), false,
                        profileId);
                measureAndLayout(page);
                HorizontalScrollView rail = (HorizontalScrollView) page.getChildAt(0);
                changedEpisodeCard.set(((LinearLayout) rail.getChildAt(0)).getChildAt(0));
            } catch (Throwable error) {
                throw new AssertionError("Could not build changed-episode fallback card", error);
            }
        });
        awaitUi("changed episode title-art fallback", () -> hasLoadedArtwork(changedEpisodeCard.get()));
        Bitmap changedEpisodeFallback = ((BitmapDrawable) continueArtworkImage(
                changedEpisodeCard.get()).getDrawable()).getBitmap();
        int changedEpisodeFallbackColor = changedEpisodeFallback.getPixel(10, 10);
        assertTrue("a changed episode without retained still art must fall back to title art",
                Color.red(changedEpisodeFallbackColor) > Color.green(changedEpisodeFallbackColor));
    }

    @Test public void continueWatchingFallsBackToTheSavedListPosterWhenPlaybackArtIsEmpty()
            throws Exception {
        String stableId = "cw-saved-poster-fallback-fixture";
        String savedPosterRef = libraryArtworkReference('e');
        writeLibraryArtwork(savedPosterRef, Color.rgb(205, 45, 35));
        LocalLibraryStore.SavedTitle listedSeries = new LocalLibraryStore.SavedTitle(
                stableId, "fixture-provider", "Saved Poster Series", "SERIES", "",
                savedPosterRef, "2026", "");
        library.saveTitle(profileId, listedSeries);
        assertNotNull("the series poster must be saved to My Lists",
                library.getSavedTitle(profileId, stableId));

        LocalLibraryStore.SavedTitle progressMetadata = new LocalLibraryStore.SavedTitle(
                stableId, "fixture-provider", "Saved Poster Series", "SERIES", "",
                "", "2026", "");
        assertTrue("episode progress must be recorded without a still reference",
                library.recordPlaybackProgress(profileId, progressMetadata, 400_000L,
                        1_800_000L, "episode-without-still", "The Missing Still", 1, 4, ""));

        LocalLibraryStore.SavedTitle progress = findProgress(stableId);
        assertNotNull("the episode must remain in Continue Watching", progress);
        assertEquals("Continue Watching must use the saved list poster when episode art is absent",
                savedPosterRef, progress.posterUrl);

        AtomicReference<View> card = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            LinearLayout page = new LinearLayout(activity);
            try {
                Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                        "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                        boolean.class, String.class);
                addRail.setAccessible(true);
                addRail.invoke(activity, page, Collections.singletonList(progress), true, profileId);
                card.set(boundTelevisionContinueCard(page));
            } catch (Throwable error) {
                throw new AssertionError("Could not build TV Continue Watching fallback card", error);
            }
        });
        awaitUi("saved poster fallback on the TV Continue Watching card",
                () -> hasLoadedArtwork(card.get()));
        Bitmap fallback = ((BitmapDrawable) continueArtworkImage(card.get()).getDrawable())
                .getBitmap();
        int fallbackColor = fallback.getPixel(10, 10);
        assertTrue("the episode card must render its saved series poster as fallback",
                Color.red(fallbackColor) > Color.green(fallbackColor));
    }

    @Test public void tvContinueWatchingUsesSavedPosterWhenLegacyProgressPosterIsUncached()
            throws Exception {
        String stableId = "cw-uncached-progress-poster-" + UUID.randomUUID();
        String providerId = "fixture-provider";
        String savedPosterRef = libraryArtworkReference('8');
        String legacyPosterUrl = "https://provider.invalid/legacy-series-poster.jpg";
        writeLibraryArtwork(savedPosterRef, Color.rgb(205, 45, 35));
        LocalLibraryStore.SavedTitle listedSeries = new LocalLibraryStore.SavedTitle(
                stableId, providerId, "Legacy Poster Series", "SERIES", "",
                savedPosterRef, "2026", "");
        library.saveTitle(profileId, listedSeries);

        LocalLibraryStore.SavedTitle progressMetadata = new LocalLibraryStore.SavedTitle(
                stableId, providerId, "Legacy Poster Series", "SERIES", "",
                legacyPosterUrl, "2026", "");
        assertTrue("legacy episode progress records with its old provider poster URL",
                library.recordPlaybackProgress(profileId, progressMetadata, 400_000L,
                        1_800_000L, "episode-legacy-poster", "The Missing Still", 1, 4, ""));

        LocalLibraryStore.SavedTitle progress = findProgress(stableId);
        assertNotNull("the episode must remain in Continue Watching", progress);
        assertEquals("the uncached legacy progress poster remains available as metadata",
                legacyPosterUrl, progress.posterUrl);
        assertEquals("the same-provider saved poster is kept as a separate fallback",
                savedPosterRef, progress.savedPosterFallbackUrl);

        AtomicReference<View> card = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            LinearLayout page = new LinearLayout(activity);
            try {
                Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                        "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                        boolean.class, String.class);
                addRail.setAccessible(true);
                addRail.invoke(activity, page, Collections.singletonList(progress), true, profileId);
                card.set(boundTelevisionContinueCard(page));
            } catch (Throwable error) {
                throw new AssertionError("Could not build legacy-poster TV Continue Watching card",
                        error);
            }
        });
        awaitUi("retained saved poster on a TV Continue Watching card with an uncached legacy URL",
                () -> hasLoadedArtwork(card.get()));
        Bitmap fallback = ((BitmapDrawable) continueArtworkImage(card.get()).getDrawable())
                .getBitmap();
        int fallbackColor = fallback.getPixel(10, 10);
        assertTrue("the card renders the retained saved poster instead of the uncached legacy URL",
                Color.red(fallbackColor) > Color.green(fallbackColor));
    }

    @Test public void continueWatchingNeverUsesSavedPosterFromAnotherProviderOrProfile()
            throws Exception {
        String stableId = "cw-provider-isolation-fixture";
        String otherProfile = "unrelated-profile-" + UUID.randomUUID();
        try {
            String savedPosterRef = libraryArtworkReference('f');
            LocalLibraryStore.SavedTitle listedSeries = new LocalLibraryStore.SavedTitle(
                    stableId, "saved-provider", "Isolated Poster Series", "SERIES", "",
                    savedPosterRef, "2026", "");
            library.saveTitle(profileId, listedSeries);

            LocalLibraryStore.SavedTitle differentProviderProgress = new LocalLibraryStore.SavedTitle(
                    stableId, "progress-provider", "Isolated Poster Series", "SERIES", "",
                    "", "2026", "");
            assertTrue(library.recordPlaybackProgress(profileId, differentProviderProgress,
                    400_000L, 1_800_000L, "episode-provider-mismatch", "Episode", 1, 4, ""));
            LocalLibraryStore.SavedTitle providerMismatch = findProgress(stableId);
            assertNotNull(providerMismatch);
            assertEquals("saved artwork must not cross provider identity", "",
                    providerMismatch.posterUrl);
            assertEquals("saved poster fallback must not cross provider identity", "",
                    providerMismatch.savedPosterFallbackUrl);

            LocalLibraryStore.SavedTitle otherProfileMetadata = new LocalLibraryStore.SavedTitle(
                    stableId, "saved-provider", "Isolated Poster Series", "SERIES", "",
                    "", "2026", "");
            assertTrue(library.recordPlaybackProgress(otherProfile, otherProfileMetadata,
                    400_000L, 1_800_000L, "episode-profile-mismatch", "Episode", 1, 4, ""));
            List<LocalLibraryStore.SavedTitle> otherProfileProgress =
                    library.getContinueWatching(otherProfile, 5);
            assertEquals(1, otherProfileProgress.size());
            assertEquals("saved artwork must not cross profile identity", "",
                    otherProfileProgress.get(0).posterUrl);
            assertEquals("saved poster fallback must not cross profile identity", "",
                    otherProfileProgress.get(0).savedPosterFallbackUrl);
        } finally {
            library.removeContinueWatching(otherProfile, stableId);
            library.removeSavedTitle(otherProfile, stableId);
            library.getWritableDatabase().delete("episode_watch_states",
                    "profile_id=? AND title_stable_id=?", new String[]{otherProfile, stableId});
            library.removeContinueWatching(profileId, stableId);
            library.removeSavedTitle(profileId, stableId);
        }
    }

    @Test public void providerPosterRailsMatchHomeSizingAcrossPhoneAndTv()
            throws Exception {
        AtomicInteger homeWidthPx = new AtomicInteger();
        AtomicInteger searchWidthPx = new AtomicInteger();
        AtomicInteger similarPhoneWidthPx = new AtomicInteger();
        AtomicInteger televisionHomeWidthPx = new AtomicInteger();
        AtomicInteger televisionSearchWidthPx = new AtomicInteger();
        AtomicInteger similarTelevisionWidthPx = new AtomicInteger();
        AtomicInteger homeRailContentWidthPx = new AtomicInteger();
        AtomicInteger searchRailContentWidthPx = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        instrumentation.runOnMainSync(() -> {
            try {
                homeWidthPx.set(providerRailCardWidthPx(ShellRoute.HOME, false, false));
                searchWidthPx.set(providerRailCardWidthPx(ShellRoute.SEARCH, false, false));
                similarPhoneWidthPx.set(((ViewGroup.LayoutParams)
                        createProviderSimilarPosterCard(false, ShellRoute.SEARCH)
                                .getLayoutParams()).width);
                televisionHomeWidthPx.set(providerRailCardWidthPx(ShellRoute.HOME, true, true));
                televisionSearchWidthPx.set(providerRailCardWidthPx(ShellRoute.SEARCH, true, false));
                similarTelevisionWidthPx.set(((ViewGroup.LayoutParams)
                        createProviderSimilarPosterCard(true, ShellRoute.SEARCH)
                                .getLayoutParams()).width);
                homeRailContentWidthPx.set(televisionPosterRailContentWidthPx(ShellRoute.HOME));
                searchRailContentWidthPx.set(televisionPosterRailContentWidthPx(ShellRoute.SEARCH));
            } catch (Throwable error) {
                failure.set(error);
            }
        });

        if (failure.get() != null) throw new AssertionError("Could not inspect provider rail card", failure.get());
        float density = activity.getResources().getDisplayMetrics().density;
        assertEquals("Home phone posters must match the 114dp mockup width",
                Math.round(114 * density), homeWidthPx.get());
        assertEquals("phone Search posters match the 114dp Home poster width",
                Math.round(114 * density), searchWidthPx.get());
        assertEquals("phone Similar posters match the 114dp Home poster width",
                homeWidthPx.get(), similarPhoneWidthPx.get());
        assertEquals("TV Search posters match the six-across Home poster width",
                televisionHomeWidthPx.get(), televisionSearchWidthPx.get());
        assertEquals("TV Similar posters match the six-across Home poster width",
                televisionHomeWidthPx.get(), similarTelevisionWidthPx.get());
        assertEquals("TV Search keeps the same usable poster width as Home",
                homeRailContentWidthPx.get(), searchRailContentWidthPx.get());

        int gapPx = Math.round(11 * density);
        int availableWidthPx = homeRailContentWidthPx.get();
        int sixPosterExtentPx = televisionHomeWidthPx.get() * 6 + gapPx * 5;
        int sevenPosterExtentPx = televisionHomeWidthPx.get() * 7 + gapPx * 6;
        assertTrue("six larger TV Home posters and five gaps fit in the rail",
                sixPosterExtentPx <= availableWidthPx);
        assertTrue("a seventh TV Home poster falls beyond the viewport",
                sevenPosterExtentPx > availableWidthPx);
    }

    @Test public void similarTitlesKeepHomePosterWidthAfterAttachedNarrowLayout()
            throws Exception {
        AtomicInteger expectedWidthPx = new AtomicInteger();
        AtomicInteger actualWidthPx = new AtomicInteger(-1);
        AtomicInteger homeRailContentWidthPx = new AtomicInteger();
        AtomicInteger similarViewportWidthPx = new AtomicInteger(-1);
        AtomicReference<Boolean> similarRailCanScroll = new AtomicReference<>(false);
        AtomicReference<View> similarCard = new AtomicReference<>();
        AtomicReference<HorizontalScrollView> similarScroller = new AtomicReference<>();
        AtomicReference<FrameLayout> hostReference = new AtomicReference<>();
        AtomicReference<ViewGroup> contentReference = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch postLayoutFrames = new CountDownLatch(1);

        instrumentation.runOnMainSync(() -> {
            try {
                expectedWidthPx.set(providerRailCardWidthPx(ShellRoute.HOME, true, true));
                homeRailContentWidthPx.set(televisionPosterRailContentWidthPx(ShellRoute.HOME));
                LinearLayout similarPage = createProviderSimilarPosterPage(true,
                        ShellRoute.SEARCH, 7);
                FrameLayout host = new FrameLayout(activity);
                host.setVisibility(View.INVISIBLE);
                host.setFocusable(false);
                host.addView(similarPage, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                ViewGroup content = (ViewGroup) activity.findViewById(android.R.id.content);
                int narrowViewportWidth = Math.min(Math.round(600 * activity.getResources()
                        .getDisplayMetrics().density), homeRailContentWidthPx.get() * 2 / 3);
                int viewportHeight = Math.round(420 * activity.getResources()
                        .getDisplayMetrics().density);
                content.addView(host, new FrameLayout.LayoutParams(narrowViewportWidth,
                        viewportHeight, Gravity.BOTTOM | Gravity.END));
                similarCard.set(findTagged(similarPage, "provider_similar_0"));
                ViewGroup cardRow = (ViewGroup) similarCard.get().getParent();
                HorizontalScrollView scroller = (HorizontalScrollView) cardRow.getParent();
                similarScroller.set(scroller);
                hostReference.set(host);
                contentReference.set(content);
                // Production previously resized cards in a postOnAnimation callback. Wait
                // through attached layout and subsequent frames before checking their width.
                scroller.postOnAnimation(() -> scroller.postOnAnimation(
                        () -> scroller.postOnAnimation(postLayoutFrames::countDown)));
            } catch (Throwable error) {
                failure.set(error);
            }
        });

        if (failure.get() != null) {
            throw new AssertionError("Could not attach a narrow Similar Titles viewport",
                    failure.get());
        }
        assertNotNull("attached Similar Titles fixture must contain its poster",
                similarCard.get());
        try {
            assertTrue("Similar Titles viewport must finish attached layout callbacks",
                    postLayoutFrames.await(UI_TIMEOUT_MS, TimeUnit.MILLISECONDS));
            instrumentation.runOnMainSync(() -> {
                HorizontalScrollView scroller = similarScroller.get();
                actualWidthPx.set(similarCard.get().getLayoutParams().width);
                similarViewportWidthPx.set(scroller.getWidth() - scroller.getPaddingLeft()
                        - scroller.getPaddingRight());
                similarRailCanScroll.set(scroller.canScrollHorizontally(1));
            });
        } finally {
            instrumentation.runOnMainSync(() -> {
                FrameLayout host = hostReference.get();
                ViewGroup content = contentReference.get();
                if (host != null && content != null) content.removeView(host);
            });
        }
        assertTrue("fixture viewport is narrower than the Home poster rail",
                similarViewportWidthPx.get() < homeRailContentWidthPx.get());
        assertEquals("Similar Titles stays at Home poster width in a narrower viewport",
                expectedWidthPx.get(), actualWidthPx.get());
        assertTrue("Similar Titles remains horizontally scrollable at Home poster width",
                similarRailCanScroll.get());
    }

    @Test public void searchAndSimilarCaptionsMatchHomePosterMetadataOnPhoneAndTv()
            throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                for (boolean television : new boolean[] {false, true}) {
                    View searchCard = createProviderSearchPosterTile(television);
                    assertPosterCaption(searchCard, television,
                            "Movie", "Fixture Search Title, Movie, 2025, rating 8.4 out of 10, from Fixture Provider");
                    View similarCard = createProviderSimilarPosterCard(television);
                    assertPosterCaption(similarCard, television,
                            "Series", "Fixture Similar Title, Series, 2025, rating 8.4 out of 10, similar title");
                    if (television) {
                        assertNotNull("focused TV Search posters use the Home teal underline",
                                findTagged(searchCard, "home_rail_focus_indicator"));
                        View similarUnderline = similarPosterFocusUnderline(similarCard);
                        assertNotNull("TV Similar posters keep their teal underline",
                                similarUnderline);
                        assertEquals("unfocused Similar poster underline starts hidden",
                                View.GONE, similarUnderline.getVisibility());
                        assertEquals("TV Search and Similar use the same teal underline color",
                                activityIntField("accentColor"),
                                ((android.graphics.drawable.ColorDrawable)
                                        similarUnderline.getBackground()).getColor());
                    }
                }
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) {
            throw new AssertionError("Could not inspect Search and Similar poster captions",
                    failure.get());
        }
    }

    @Test public void posterCaptionTitlesUseHomeTvLineAlignmentAcrossRenderers()
            throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                for (boolean television : new boolean[] {false, true}) {
                    View homeCard = createProviderHomePosterTile(television);
                    View searchCard = createProviderSearchPosterTile(television);
                    View similarCard = createProviderSimilarPosterCard(television);
                    View savedTitleCard = createSavedTitlePosterCard(television);
                    View actorCreditCard = createProviderActorCreditCard(television);
                    assertPosterTitleGravity(homeCard,
                            television, Gravity.START | Gravity.CENTER_VERTICAL);
                    assertPosterTitleGravity(searchCard,
                            television, Gravity.START | Gravity.CENTER_VERTICAL);
                    assertPosterTitleGravity(similarCard,
                            television, Gravity.START | Gravity.CENTER_VERTICAL);
                    assertPosterTitleGravity(savedTitleCard,
                            television, Gravity.START | Gravity.TOP);
                    assertPosterTitleGravity(actorCreditCard,
                            television, Gravity.START | Gravity.CENTER_VERTICAL);
                    if (television) {
                        assertTvPosterCaptionLinePlacement(homeCard);
                        assertTvPosterCaptionLinePlacement(searchCard);
                        assertTvPosterCaptionLinePlacement(similarCard);
                        assertTvPosterCaptionLinePlacement(savedTitleCard);
                        assertTvPosterCaptionLinePlacement(actorCreditCard);
                    }
                }
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) {
            throw new AssertionError("Could not inspect shared poster title alignment",
                    failure.get());
        }
    }

    @Test public void savedChangeAfterClosingDetailsQueuesFreshHomeRead() {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                MediaItem seed = new MediaItem("edited-" + UUID.randomUUID(), "Listed",
                        MediaKind.MOVIE, "", "", "", "Listed synopsis");
                String key = OrbitApplication.providerCatalogReadKey(profileId, "fixture",
                        seed.stableId, seed.detailUrl);
                String pendingKey = OrbitShellActivity.ProviderCatalogCardRequestBatch
                        .providerCatalogCardPendingKey(ShellRoute.HOME, key);
                @SuppressWarnings("unchecked")
                Map<String, Object> pending =
                        (Map<String, Object>) activityField("providerCatalogCardPending");
                Object stale = new Object();
                pending.put(pendingKey, stale);
                Method saved = OrbitShellActivity.class.getDeclaredMethod(
                        "onProviderDisplayChangeSaved", String.class, String.class, MediaItem.class);
                saved.setAccessible(true);
                saved.invoke(activity, profileId, "fixture", seed);
                assertNotNull("Home must request the saved projection", pending.get(pendingKey));
                assertFalse("the stale read cannot own the new projection", pending.get(pendingKey) == stale);
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError("Post-save read failed", failure.get());
    }

    @Test public void synopsisEditorAndDetailsUseTheSameListingFallback() {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                setActivityField("providerDetailsSeedItem", new MediaItem("fixture", "Listed",
                        MediaKind.MOVIE, "", "", "", "Listed synopsis"));
                Method project = OrbitShellActivity.class.getDeclaredMethod("providerDisplayValue",
                        OrbitMetadataUserDecisions.Field.class);
                project.setAccessible(true);
                MetadataDisplayProjection.Value value = (MetadataDisplayProjection.Value)
                        project.invoke(activity, OrbitMetadataUserDecisions.Field.SYNOPSIS);
                assertEquals("Listed synopsis", value.text);
                assertEquals(MetadataDisplayProjection.Provenance.LISTING, value.provenance);
                setActivityField("providerDetailsSeedItem", null);
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError("Synopsis projection failed", failure.get());
    }

    @Test public void invalidatingCardProjectionDiscardsCachedDataAndInFlightReads()
            throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try {
                String providerId = "sizing-fixture";
                String stableId = "card-correction-fixture";
                String key = OrbitApplication.providerCatalogReadKey(profileId, providerId, stableId,
                        "https://provider.example/first");
                String variantKey = OrbitApplication.providerCatalogReadKey(profileId, providerId,
                        stableId, "https://provider.example/second");
                @SuppressWarnings("unchecked")
                Map<String, OrbitApplication.ProviderCatalogCardDisplay> records =
                        (Map<String, OrbitApplication.ProviderCatalogCardDisplay>) activityField(
                                "providerCatalogCardRecords");
                @SuppressWarnings("unchecked")
                Set<String> checks = (Set<String>) activityField("providerCatalogCardChecks");
                @SuppressWarnings("unchecked")
                Map<String, Object> pending =
                        (Map<String, Object>) activityField("providerCatalogCardPending");
                String pendingKey = OrbitShellActivity.ProviderCatalogCardRequestBatch
                        .providerCatalogCardPendingKey(ShellRoute.HOME, key);
                String variantPendingKey = OrbitShellActivity.ProviderCatalogCardRequestBatch
                        .providerCatalogCardPendingKey(ShellRoute.SEARCH, variantKey);
                Object oldRead = new Object();
                records.put(key, new OrbitApplication.ProviderCatalogCardDisplay(
                        null, "Old correction", null, null, false));
                records.put(variantKey, new OrbitApplication.ProviderCatalogCardDisplay(
                        null, "Old correction", null, null, false));
                checks.add(key);
                checks.add(variantKey);
                pending.put(pendingKey, oldRead);
                pending.put(variantPendingKey, oldRead);
                pending.put("other-in-flight-key", oldRead);
                int previousGeneration = activityIntField("providerCatalogCardRequestGeneration");

                Method invalidate = OrbitShellActivity.class.getDeclaredMethod(
                        "invalidateProviderCatalogCard", String.class, String.class, String.class);
                invalidate.setAccessible(true);
                invalidate.invoke(activity, profileId, providerId, stableId);

                assertFalse("the corrected title must no longer use its cached card projection",
                        records.containsKey(key));
                assertFalse("the corrected title must be eligible for a fresh cache read",
                        checks.contains(key));
                assertFalse("other URL variants must discard their old projections",
                        records.containsKey(variantKey));
                assertFalse("other URL variants must be eligible for fresh reads",
                        checks.contains(variantKey));
                assertFalse("the stale card read was cancelled", pending.containsKey(pendingKey));
                assertFalse("the other URL's stale read was cancelled", pending.containsKey(variantPendingKey));
                assertTrue("unrelated cards stay in flight", pending.remove("other-in-flight-key", oldRead));
                pending.put(pendingKey, new Object());
                assertFalse("old callbacks cannot finish a newer read", pending.remove(pendingKey, oldRead));
                pending.remove(pendingKey);
                assertEquals("editing a card should not invalidate the whole profile",
                        previousGeneration,
                        activityIntField("providerCatalogCardRequestGeneration"));
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        if (failure.get() != null)
            throw new AssertionError("Card projection invalidation failed", failure.get());
    }

    private void assertPosterTitleGravity(View card, boolean television, int phoneGravity) {
        assertNotNull("poster card must be created", card);
        assertTrue("poster card exposes its child layout", card instanceof ViewGroup);
        TextView title = posterCaptionTitle(card);
        assertEquals("TV one-line titles sit on line two; phone gravity is preserved",
                television ? Gravity.START | Gravity.BOTTOM : phoneGravity,
                title.getGravity());
        assertEquals("poster titles reserve the Home two-line caption height",
                2, title.getMinLines());
        assertEquals("poster titles keep the Home two-line cap", 2, title.getMaxLines());
    }

    private void assertTvPosterCaptionLinePlacement(View card) {
        TextView title = posterCaptionTitle(card);
        int widthPx = Math.round(200 * activity.getResources().getDisplayMetrics().density);
        title.setText("Single title");
        measurePosterCaptionTitle(title, widthPx);
        assertEquals("a short TV poster title uses one rendered line",
                1, title.getLayout().getLineCount());
        int singleLineBaseline = title.getBaseline();

        title.setText("First title line\nSecond title line");
        measurePosterCaptionTitle(title, widthPx);
        assertEquals("a two-line TV poster title uses both caption lines",
                2, title.getLayout().getLineCount());
        int firstLineBaseline = title.getBaseline();
        int lineBaselineDelta = title.getLayout().getLineBaseline(1)
                - title.getLayout().getLineBaseline(0);
        int secondLineBaseline = firstLineBaseline + lineBaselineDelta;
        assertTrue("the first title line occupies the upper caption row",
                firstLineBaseline < secondLineBaseline);
        assertEquals("a one-line title sits on the same baseline as line two",
                secondLineBaseline, singleLineBaseline);
    }

    private void measurePosterCaptionTitle(TextView title, int widthPx) {
        title.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        title.layout(0, 0, widthPx, title.getMeasuredHeight());
    }

    private TextView posterCaptionTitle(View card) {
        ViewGroup cardGroup = (ViewGroup) card;
        View artwork = cardGroup.getChildAt(0);
        if ("saved_title_poster_art".equals(artwork.getTag())) {
            ViewGroup captions = (ViewGroup) cardGroup.getChildAt(1);
            return (TextView) captions.getChildAt(0);
        }
        if ("provider_actor_credit_poster_0".equals(artwork.getTag())) {
            return (TextView) cardGroup.getChildAt(1);
        }
        ViewGroup cardContent = (ViewGroup) artwork;
        return (TextView) cardContent.getChildAt(1);
    }

    private View createSavedTitlePosterCard(boolean television) throws Exception {
        LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(
                "poster-gravity-fixture", "fixture", "Fixture Saved Title", "MOVIE",
                "", "", "2025", "");
        Method create = OrbitShellActivity.class.getDeclaredMethod("savedTitlePosterCard",
                LocalLibraryStore.SavedTitle.class, boolean.class, String.class, Runnable.class);
        create.setAccessible(true);
        return (View) create.invoke(activity, title, television, null, null);
    }

    private View createProviderActorCreditCard(boolean television) throws Exception {
        ActorMetadata.Credit credit = new ActorMetadata.Credit(
                "Fixture Actor Credit", "2025", "MOVIE", "Fixture role");
        Method policy = OrbitShellActivity.class.getDeclaredMethod("newTvHomePosterCardSizingPolicy");
        policy.setAccessible(true);
        Object sizing = policy.invoke(activity);
        Method width = sizing.getClass().getDeclaredMethod("getCardWidthPx");
        width.setAccessible(true);
        Method create = OrbitShellActivity.class.getDeclaredMethod(
                "createProviderActorCreditCard", ActorMetadata.Credit.class,
                int.class, boolean.class, int.class);
        create.setAccessible(true);
        return (View) create.invoke(activity, credit, 0, television,
                television ? (Integer) width.invoke(sizing) : 0);
    }

    private void assertPosterCaption(View card, boolean television, String expectedKind,
            String expectedDescription) {
        assertNotNull("poster card must be created", card);
        assertEquals("accessibility label follows the visible title and metadata",
                expectedDescription, card.getContentDescription().toString());
        ViewGroup cardContent = (ViewGroup) ((ViewGroup) card).getChildAt(0);
        assertEquals("artwork, title and metadata are separate rows",
                3, cardContent.getChildCount());
        TextView title = (TextView) cardContent.getChildAt(1);
        float expectedTitleSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                television ? 14f : 10f,
                activity.getResources().getDisplayMetrics());
        assertEquals("title text matches the Home poster size on this form factor",
                expectedTitleSizePx, title.getTextSize(), 0.5f);
        LinearLayout metadata = (LinearLayout) cardContent.getChildAt(2);
        assertEquals("type is shown in the caption row", expectedKind,
                ((TextView) metadata.getChildAt(0)).getText().toString());
        assertEquals("year is shown in the caption row", "2025",
                ((TextView) metadata.getChildAt(2)).getText().toString());
        assertEquals("valid rating is shown in the caption row", "★ 8.4",
                ((TextView) metadata.getChildAt(4)).getText().toString());
    }

    private View createProviderHomePosterTile(boolean television) throws Exception {
        return createProviderPosterTile(television, ShellRoute.HOME);
    }

    private View createProviderSearchPosterTile(boolean television) throws Exception {
        return createProviderPosterTile(television, ShellRoute.SEARCH);
    }

    private View createProviderPosterTile(boolean television, ShellRoute route) throws Exception {
        Field shellStateField = OrbitShellActivity.class.getDeclaredField("shellState");
        shellStateField.setAccessible(true);
        ShellState shellState = (ShellState) shellStateField.get(activity);
        ShellRoute previousRoute = shellState.getRoute();
        shellState.navigateTo(route);
        try {
            MediaProvider provider = sizingFixtureProvider();
            MediaItem item = sizingFixtureItem("search", "Fixture Search Title",
                    MediaKind.MOVIE, "fixture://search", Collections.emptyList());
            Class<?> railItemType = Class.forName(
                    OrbitShellActivity.class.getName() + "$ProviderRailItem");
            Constructor<?> railItemConstructor = railItemType.getDeclaredConstructor(
                    MediaProvider.class, MediaItem.class, String.class);
            railItemConstructor.setAccessible(true);
            Object railItem = railItemConstructor.newInstance(provider, item, "search_fixture");
            Method create = OrbitShellActivity.class.getDeclaredMethod(
                    "createProviderMediaRailTile", railItemType, boolean.class,
                    boolean.class, boolean.class);
            create.setAccessible(true);
            return (View) create.invoke(activity, railItem, television,
                    route == ShellRoute.HOME, false);
        } finally {
            shellState.navigateTo(previousRoute);
        }
    }

    private View createProviderSimilarPosterCard(boolean television) throws Exception {
        return createProviderSimilarPosterCard(television, ShellRoute.HOME);
    }

    private View createProviderSimilarPosterCard(boolean television, ShellRoute route)
            throws Exception {
        return findTagged(createProviderSimilarPosterPage(television, route),
                "provider_similar_0");
    }

    private LinearLayout createProviderSimilarPosterPage(boolean television, ShellRoute route)
            throws Exception {
        return createProviderSimilarPosterPage(television, route, 1);
    }

    private LinearLayout createProviderSimilarPosterPage(boolean television, ShellRoute route,
            int relatedTitleCount) throws Exception {
        Field shellStateField = OrbitShellActivity.class.getDeclaredField("shellState");
        shellStateField.setAccessible(true);
        ShellState shellState = (ShellState) shellStateField.get(activity);
        ShellRoute previousRoute = shellState.getRoute();
        MediaProvider provider = sizingFixtureProvider();
        ArrayList<MediaItem> relatedTitles = new ArrayList<>();
        for (int index = 0; index < Math.max(1, relatedTitleCount); index++) {
            String recommendationTitle = index == 0 ? "Fixture Similar Title"
                    : "Fixture Similar Title " + index;
            relatedTitles.add(sizingFixtureItem("similar-" + index,
                    recommendationTitle, MediaKind.SERIES,
                    "fixture://similar/" + index, Collections.emptyList()));
        }
        MediaItem details = sizingFixtureItem("details", "Fixture Details Title",
                MediaKind.MOVIE, "fixture://details", relatedTitles);
        setActivityField("providerDetailsItem", details);
        setActivityField("providerDetailsProvider", provider);
        setActivityField("providerDetailsProfileId", profileId);
        setActivityField("providerDetailsReturnFocusTag", "fixture_return");
        shellState.navigateTo(route);
        boolean previousTelevision = (Boolean) activityField("isTelevision");
        setActivityField("isTelevision", television);
        try {
            LinearLayout page = new LinearLayout(activity);
            page.setOrientation(LinearLayout.VERTICAL);
            Method addSimilar = OrbitShellActivity.class.getDeclaredMethod(
                    "addProviderRelatedTitles", LinearLayout.class, boolean.class);
            addSimilar.setAccessible(true);
            addSimilar.invoke(activity, page, television);
            return page;
        } finally {
            setActivityField("isTelevision", previousTelevision);
            shellState.navigateTo(previousRoute);
        }
    }

    private MediaProvider sizingFixtureProvider() {
        ProviderDescriptor descriptor = new ProviderDescriptor("sizing-fixture",
                "Fixture Provider", false, true, false, false, false, false, false);
        return new MediaProvider() {
            @Override public ProviderDescriptor descriptor() { return descriptor; }
            @Override public String profileScopeId() { return profileId; }
        };
    }

    private MediaItem sizingFixtureItem(String suffix, String title, MediaKind kind,
            String detailUrl, List<MediaItem> relatedTitles) {
        return new MediaItem("poster-fixture-" + suffix, title, kind, detailUrl, "", "2025", "",
                "", Collections.emptyList(), 0, "", "", "", Collections.emptyMap(), "8.4",
                Collections.emptyList(), relatedTitles);
    }

    private void setActivityField(String name, Object value) throws Exception {
        Field field = OrbitShellActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(activity, value);
    }

    private Object activityField(String name) throws Exception {
        Field field = OrbitShellActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(activity);
    }

    private View similarPosterFocusUnderline(View card) {
        ViewGroup cardContent = (ViewGroup) ((ViewGroup) card).getChildAt(0);
        ViewGroup artwork = (ViewGroup) cardContent.getChildAt(0);
        return artwork.getChildAt(artwork.getChildCount() - 1);
    }

    private int activityIntField(String name) throws Exception {
        Field field = OrbitShellActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(activity);
    }

    private int providerRailCardWidthPx(ShellRoute route, boolean television, boolean homeFeed)
            throws Exception {
        Field shellStateField = OrbitShellActivity.class.getDeclaredField("shellState");
        shellStateField.setAccessible(true);
        ShellState shellState = (ShellState) shellStateField.get(activity);
        ShellRoute previousRoute = shellState.getRoute();
        shellState.navigateTo(route);
        boolean previousTelevision = (Boolean) activityField("isTelevision");
        setActivityField("isTelevision", television);
        try {
            LinearLayout page = new LinearLayout(activity);
            List<MediaItem> items = Collections.singletonList(new MediaItem(
                    "home-sizing-provider-fixture", "Provider Sizing Fixture", MediaKind.MOVIE,
                    "", "", "", ""));
            if (homeFeed) {
                Class<?> railItemType = Class.forName(
                        OrbitShellActivity.class.getName() + "$ProviderRailItem");
                Constructor<?> railItemConstructor = railItemType.getDeclaredConstructor(
                        MediaProvider.class, MediaItem.class, String.class);
                railItemConstructor.setAccessible(true);
                Object railItem = railItemConstructor.newInstance(null, items.get(0),
                        "home_sizing_fixture");

                Class<?> homeStateType = Class.forName(
                        OrbitShellActivity.class.getName() + "$HomeRailState");
                Constructor<?> homeStateConstructor = homeStateType.getDeclaredConstructor(
                        String.class, String.class, MediaProvider.class, String.class,
                        String.class, String.class, int.class);
                homeStateConstructor.setAccessible(true);
                Object homeState = homeStateConstructor.newInstance("fixture-key", "fixture-profile",
                        null, "fixture-section", "Fixture", "home_sizing_fixture", 0);
                Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                        "addProviderMediaRailItems", LinearLayout.class, List.class,
                        boolean.class, boolean.class, homeStateType);
                addRail.setAccessible(true);
                addRail.invoke(activity, page, Collections.singletonList(railItem), true, true,
                        homeState);
            } else {
                Method addRail = OrbitShellActivity.class.getDeclaredMethod("addProviderMediaRail",
                        LinearLayout.class, List.class, MediaProvider.class, boolean.class, String.class);
                addRail.setAccessible(true);
                addRail.invoke(activity, page, items, null, television, "home_sizing_fixture");
            }

            RecyclerView rail = (RecyclerView) page.getChildAt(0);
            int viewportWidthPx = television
                    ? televisionHomeViewportWidthPx()
                    : activity.getResources().getDisplayMetrics().widthPixels;
            rail.measure(View.MeasureSpec.makeMeasureSpec(viewportWidthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
            rail.layout(0, 0, viewportWidthPx, 600);
            RecyclerView.ViewHolder card = rail.getAdapter().createViewHolder(rail, 0);
            return card.itemView.getLayoutParams().width;
        } finally {
            setActivityField("isTelevision", previousTelevision);
            shellState.navigateTo(previousRoute);
        }
    }

    private int televisionHomeViewportWidthPx() throws Exception {
        DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        int screenWidthDp = Math.round(metrics.widthPixels / metrics.density);
        Method railWidth = OrbitShellActivity.class.getDeclaredMethod("televisionRailWidthDp");
        Method pagePadding = OrbitShellActivity.class.getDeclaredMethod(
                "televisionPageHorizontalPaddingDp");
        railWidth.setAccessible(true);
        pagePadding.setAccessible(true);
        int contentWidthDp = screenWidthDp - (Integer) railWidth.invoke(activity)
                - 2 * (Integer) pagePadding.invoke(activity);
        return Math.round(contentWidthDp * metrics.density);
    }

    private int televisionPosterRailContentWidthPx(ShellRoute route) throws Exception {
        Field shellStateField = OrbitShellActivity.class.getDeclaredField("shellState");
        shellStateField.setAccessible(true);
        ShellState shellState = (ShellState) shellStateField.get(activity);
        ShellRoute previousRoute = shellState.getRoute();
        shellState.navigateTo(route);
        boolean previousTelevision = (Boolean) activityField("isTelevision");
        setActivityField("isTelevision", true);
        try {
            int horizontalPaddingDp;
            if (route == ShellRoute.SEARCH) {
                Method searchPadding = OrbitShellActivity.class.getDeclaredMethod(
                        "televisionSearchPosterRailHorizontalPaddingDp");
                searchPadding.setAccessible(true);
                horizontalPaddingDp = (Integer) searchPadding.invoke(activity);
            } else {
                Field paddingField = OrbitShellActivity.class.getDeclaredField(
                        "TV_PROVIDER_RAIL_HORIZONTAL_PADDING_DP");
                paddingField.setAccessible(true);
                horizontalPaddingDp = paddingField.getInt(null);
            }
            float density = activity.getResources().getDisplayMetrics().density;
            return televisionHomeViewportWidthPx() - 2 * Math.round(horizontalPaddingDp * density);
        } finally {
            setActivityField("isTelevision", previousTelevision);
            shellState.navigateTo(previousRoute);
        }
    }

    private LocalLibraryStore.SavedTitle findProgress(String stableId) {
        for (LocalLibraryStore.SavedTitle title : library.getContinueWatching(profileId, 50)) {
            if (stableId.equals(title.stableId)) return title;
        }
        return null;
    }

    private JSONObject findArchiveProgress(JSONObject archive, String stableId) throws Exception {
        JSONArray rows = archive.getJSONArray("playbackProgress");
        for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.getJSONObject(index);
            if (stableId.equals(row.optString("stableId"))) return row;
        }
        throw new AssertionError("Could not find archived playback row " + stableId);
    }

    private JSONObject findArchiveSavedTitle(JSONObject archive, String stableId) throws Exception {
        JSONArray rows = archive.getJSONArray("savedTitles");
        for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.getJSONObject(index);
            if (stableId.equals(row.optString("stableId"))) return row;
        }
        throw new AssertionError("Could not find archived saved title " + stableId);
    }

    private void validateArchiveRow(JSONObject row) throws Exception {
        Class<?> archiveService = Class.forName(
                "com.auras.orbit.backup.OrbitLibraryArchiveService");
        Method validate = archiveService.getDeclaredMethod("validateTitleRow",
                JSONObject.class, java.util.Set.class);
        validate.setAccessible(true);
        validate.invoke(null, row, Collections.singleton(profileId));
    }

    private String importResumeArtworkValue(JSONObject row) throws Exception {
        Method convert = LocalLibraryStore.class.getDeclaredMethod("titleValues",
                JSONObject.class, boolean.class);
        convert.setAccessible(true);
        ContentValues values = (ContentValues) convert.invoke(null, row, false);
        return values.getAsString("resume_artwork_ref");
    }

    private void setArchiveResumeEpisode(JSONObject row, String id, String title, int season,
            int episodeNumber) throws Exception {
        setArchiveResumeEpisodeTuple(row, id, title, season, episodeNumber);
        advanceArchiveUpdatedAt(row);
    }

    private void setArchiveResumeEpisodeTuple(JSONObject row, String id, String title, int season,
            int episodeNumber) throws Exception {
        row.put("resumeEpisodeId", id);
        row.put("resumeEpisodeTitle", title);
        row.put("resumeSeason", season);
        row.put("resumeEpisodeNumber", episodeNumber);
    }

    private void advanceArchiveUpdatedAt(JSONObject row) throws Exception {
        row.put("updatedAt", row.getLong("updatedAt") + 1_000L);
    }

    private String libraryArtworkReference(char digestChar) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] profileBytes = digest.digest(profileId.getBytes(StandardCharsets.UTF_8));
        StringBuilder profileHash = new StringBuilder(64);
        for (byte value : profileBytes) profileHash.append(String.format(java.util.Locale.ROOT,
                "%02x", value & 0xff));
        return "orbit-library-artwork:" + profileHash + ":" + repeated(digestChar, 64);
    }

    /** Scope the merge test to the profile it owns, not rows from unrelated test classes. */
    private JSONObject exportFixtureProfileArchive() throws Exception {
        JSONObject state = library.exportArchiveState();
        for (String table : new String[] {"savedTitles", "playbackProgress", "collections",
                "collectionMemberships", "episodeWatchStates"}) {
            JSONArray rows = state.getJSONArray(table);
            JSONArray scoped = new JSONArray();
            for (int index = 0; index < rows.length(); index++) {
                JSONObject row = rows.getJSONObject(index);
                if (profileId.equals(row.getString("profileId"))) scoped.put(row);
            }
            state.put(table, scoped);
        }
        return state;
    }

    private View boundTelevisionContinueCard(LinearLayout page) {
        measureAndLayout(page);
        assertTrue("TV Continue Watching uses a virtualized rail",
                page.getChildAt(0) instanceof RecyclerView);
        RecyclerView rail = (RecyclerView) page.getChildAt(0);
        RecyclerView.ViewHolder holder = rail.findViewHolderForAdapterPosition(0);
        assertNotNull("first TV card is bound by RecyclerView layout", holder);
        View card = ((ViewGroup) holder.itemView).getChildAt(0);
        assertNotNull("first TV holder contains its real card", card);
        return card;
    }

    private Set<String> knownProfileIds() {
        Set<String> profileIds = new HashSet<>();
        OrbitApplication application = (OrbitApplication) target.getApplicationContext();
        for (LocalProfileStore.Profile profile : application.getLocalProfileStore().getProfiles()) {
            profileIds.add(profile.id);
        }
        return profileIds;
    }

    private Set<String> archiveProfileIds(JSONObject archive) throws Exception {
        Set<String> profileIds = new HashSet<>();
        String[] tables = {"savedTitles", "playbackProgress", "collections",
                "collectionMemberships", "episodeWatchStates"};
        for (String table : tables) {
            JSONArray rows = archive.getJSONArray(table);
            for (int index = 0; index < rows.length(); index++) {
                profileIds.add(rows.getJSONObject(index).getString("profileId"));
            }
        }
        return profileIds;
    }

    private String repeated(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int index = 0; index < count; index++) result.append(value);
        return result.toString();
    }

    private void writeLibraryArtwork(String reference, int color) throws Exception {
        File outputFile = ArtworkRepository.retainedFile(target, reference);
        assertNotNull("the artwork reference must map to a retained image", outputFile);
        File directory = outputFile.getParentFile();
        assertTrue("artwork cache directory must be writable",
                directory.isDirectory() || directory.mkdirs());
        Bitmap bitmap = Bitmap.createBitmap(96, 54, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        try (FileOutputStream output = new FileOutputStream(outputFile)) {
            assertTrue("test artwork must encode", bitmap.compress(Bitmap.CompressFormat.PNG,
                    100, output));
        } finally {
            bitmap.recycle();
        }
        assertTrue("the retained artwork fixture must be a decodable image",
                ArtworkRepository.isRetainedFileAvailable(target, reference));
    }

    private void measureAndLayout(View view) {
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, width, view.getMeasuredHeight());
    }

    private boolean hasLoadedArtwork(View card) {
        AtomicReference<Boolean> loaded = new AtomicReference<>(false);
        instrumentation.runOnMainSync(() -> {
            ImageView candidate = continueArtworkImage(card);
            loaded.set(candidate.getDrawable() instanceof BitmapDrawable);
        });
        return loaded.get();
    }

    private ImageView continueArtworkImage(View card) {
        View artwork = ((ViewGroup) card).getChildAt(0);
        return (ImageView) ((ViewGroup) artwork).getChildAt(1);
    }

    private void awaitUi(String description, Condition condition) {
        long deadline = android.os.SystemClock.uptimeMillis() + UI_TIMEOUT_MS;
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (condition.isTrue()) return;
            android.os.SystemClock.sleep(40L);
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private View findTagged(String tag) {
        AtomicReference<View> match = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> match.set(findTagged(
                activity.getWindow().getDecorView(), tag)));
        return match.get();
    }

    private View findTagged(View root, String tag) {
        if (root == null) return null;
        if (tag.equals(root.getTag())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int index = 0; index < group.getChildCount(); index++) {
                View match = findTagged(group.getChildAt(index), tag);
                if (match != null) return match;
            }
        }
        return null;
    }

    private void collectText(View root, List<String> labels) {
        if (root instanceof TextView) {
            labels.add(((TextView) root).getText().toString());
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int index = 0; index < group.getChildCount(); index++) {
                collectText(group.getChildAt(index), labels);
            }
        }
    }

    private View findText(String text) {
        AtomicReference<View> match = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> match.set(findText(
                activity.getWindow().getDecorView(), text)));
        return match.get();
    }

    private View findText(View root, String text) {
        if (root == null) return null;
        if (root instanceof android.widget.TextView
                && text.contentEquals(((android.widget.TextView) root).getText())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int index = 0; index < group.getChildCount(); index++) {
                View match = findText(group.getChildAt(index), text);
                if (match != null) return match;
            }
        }
        return null;
    }

    private void click(View view) {
        instrumentation.runOnMainSync(() -> view.performClick());
    }

    private interface Condition { boolean isTrue(); }
}
