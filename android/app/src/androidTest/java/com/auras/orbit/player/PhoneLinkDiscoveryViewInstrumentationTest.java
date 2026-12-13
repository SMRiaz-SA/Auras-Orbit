package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderDescriptor;
import com.auras.orbit.providers.ProviderLinkResult;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class PhoneLinkDiscoveryViewInstrumentationTest {
    private static final long ACTIVITY_WAIT_MS = 15_000L;

    private PhoneLinkDiscoveryView create(boolean loading, Runnable primary, Runnable back) {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        return new PhoneLinkDiscoveryView(context,
                new PlaybackRequest.MediaMetadata("title", "provider", "A test series", "SERIES", "2026", "", ""),
                new PlaybackRequest.EpisodeMetadata("episode", "The beginning", 1, 2),
                "Test provider", loading ? "Finding links…" : "No playable links available.",
                loading, primary, back);
    }

    @Test public void rendersPhoneSizesWithPinnedEqualTouchTargets() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            PhoneLinkDiscoveryView view = create(true, () -> {}, () -> {});
            for (int[] size : new int[][]{{640, 320}, {800, 360}, {360, 640}, {480, 270}}) {
                int w = dp(view, size[0]), h = dp(view, size[1]);
                view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                view.layout(0, 0, w, h);
                assertEquals(dp(view, 48), view.primary.getHeight());
                assertEquals(view.primary.getHeight(), view.back.getHeight());
                assertTrue(Math.abs(view.primary.getWidth() - view.back.getWidth()) <= 1);
                assertTrue(view.primary.getWidth() >= dp(view, 48));
                int[] xy = new int[2];
                view.back.getLocationOnScreen(xy);
                assertTrue(xy[1] + view.back.getHeight() <= h);
                assertNotNull(view.findViewWithTag("player_discovery_poster"));
                assertNotNull(view.findViewWithTag("player_discovery_backdrop"));
            }
            assertFalse(view.primary.isEnabled());
            assertTrue(view.back.isEnabled());
        });
    }

    @Test public void displaysPlayableCountAndDistinctQuality() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            PhoneLinkDiscoveryView view = create(true, () -> {}, () -> {});
            view.updateSources(Collections.emptyList());
            assertEquals("0 playable links found", text(view, "player_discovery_count"));
            PlaybackRequest.Source one = source("one", 1080);
            PlaybackRequest.Source two = source("two", 720);
            PlaybackRequest.Source three = source("three", 1080);
            view.updateSources(Collections.singletonList(one));
            assertEquals("1 playable link found", text(view, "player_discovery_count"));
            view.updateSources(Arrays.asList(one, two, three));
            assertEquals("3 playable links found", text(view, "player_discovery_count"));
            String qualities = text(view, "player_discovery_qualities");
            assertTrue(qualities, qualities.contains("1080"));
            assertTrue(qualities, qualities.contains("720"));
            assertEquals(qualities.indexOf("1080"), qualities.lastIndexOf("1080"));
        });
    }

    @Test public void failureRetainsArtworkAndInvokesRetryAndBack() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AtomicInteger retry = new AtomicInteger(), back = new AtomicInteger();
            PhoneLinkDiscoveryView view = create(false, retry::incrementAndGet, back::incrementAndGet);
            assertEquals("Retry", view.primary.getText().toString());
            assertTrue(view.primary.isEnabled());
            assertEquals("No playable links available.", text(view, "player_discovery_count"));
            view.updateSources(Collections.singletonList(source("ignored", 1080)));
            assertEquals("No playable links available.", text(view, "player_discovery_count"));
            view.primary.performClick();
            view.back.performClick();
            assertEquals(1, retry.get());
            assertEquals(1, back.get());
        });
    }

    @Test public void phoneActivityRoutesDeferredLinksAndRetryBackCancelLookup() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        org.junit.Assume.assumeFalse("phone link discovery requires a handheld device",
                target.getPackageManager().hasSystemFeature("android.software.leanback"));

        SharedPreferences preferences = target.getSharedPreferences(
                "orbit_shell_local_profiles_v1", Context.MODE_PRIVATE);
        boolean hadProfiles = preferences.contains("profiles_json");
        String previousProfiles = preferences.getString("profiles_json", null);
        boolean hadActiveProfile = preferences.contains("active_profile_id");
        String previousActiveProfile = preferences.getString("active_profile_id", null);
        LocalProfileStore profiles = new LocalProfileStore(target);
        CountDownLatch retryRelease = new CountDownLatch(1);
        Instrumentation.ActivityMonitor monitor = null;
        OrbitPlayerActivity activity = null;
        try {
            LocalProfileStore.Profile fixtureProfile = profiles.createProfile(
                    "Phone link discovery fixture " + UUID.randomUUID());
            assertNotNull("the phone test creates an isolated playback profile", fixtureProfile);
            profiles.selectProfile(fixtureProfile.id);

            CountDownLatch firstLookupStarted = new CountDownLatch(1);
            CountDownLatch retryStarted = new CountDownLatch(1);
            CountDownLatch retryCancelled = new CountDownLatch(1);
            AtomicInteger calls = new AtomicInteger();
            String providerId = "phone-discovery-" + UUID.randomUUID();
            MediaProvider provider = new MediaProvider() {
                @Override public ProviderDescriptor descriptor() {
                    return new ProviderDescriptor(providerId, "Phone Discovery Fixture",
                            false, false, false, true, false);
                }

                @Override public String profileScopeId() { return fixtureProfile.id; }

                @Override public boolean isRegistrationCurrent() { return true; }

                @Override public ProviderLinkResult resolveLinks(String payload, boolean casting,
                        LinkProgressListener progressListener) throws Exception {
                    if (calls.incrementAndGet() == 1) {
                        firstLookupStarted.countDown();
                        return new ProviderLinkResult(false, Collections.emptyList(),
                                Collections.emptyList(), "Fixture has no playable links");
                    }
                    retryStarted.countDown();
                    try {
                        if (!retryRelease.await(ACTIVITY_WAIT_MS, TimeUnit.MILLISECONDS)) {
                            throw new AssertionError("the phone retry fixture was not cancelled or released");
                        }
                    } catch (InterruptedException expected) {
                        retryCancelled.countDown();
                        Thread.currentThread().interrupt();
                        throw expected;
                    }
                    return new ProviderLinkResult(false, Collections.emptyList(),
                            Collections.emptyList(), "Fixture retry has no playable links");
                }
            };

            monitor = instrumentation.addMonitor(
                    OrbitPlayerActivity.class.getName(), null, false);
            PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(
                    providerId, providerId, "Phone Discovery Fixture", "Movie", "2026", "", "");
            Intent request = OrbitPlayerActivity.createDeferredProviderPlaybackIntent(
                    target, fixtureProfile.id, provider, "fixture-item", media,
                    new PlaybackRequest.EpisodeMetadata("fixture-episode", "", -1, -1), 0L,
                    (profileId, candidate) -> fixtureProfile.id.equals(profileId) && candidate == provider)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            target.startActivity(request);
            Activity launched = instrumentation.waitForMonitorWithTimeout(monitor, ACTIVITY_WAIT_MS);
            assertNotNull("the deferred phone playback opens Orbit Player", launched);
            assertTrue("the deferred phone playback launches Orbit Player", launched instanceof OrbitPlayerActivity);
            activity = (OrbitPlayerActivity) launched;
            OrbitPlayerActivity player = activity;
            assertTrue("the first provider lookup starts",
                    firstLookupStarted.await(ACTIVITY_WAIT_MS, TimeUnit.MILLISECONDS));

            awaitTaggedView(player, "player_discovery_retry");
            instrumentation.runOnMainSync(() -> {
                View content = player.findViewById(android.R.id.content);
                assertNotNull("phone discovery screen is selected", content.findViewWithTag("player_phone_link_discovery"));
                assertNull("phone discovery does not use the TV screen",
                        content.findViewWithTag("player_tv_link_discovery"));
                View retry = content.findViewWithTag("player_discovery_retry");
                assertTrue("provider failure exposes Retry", retry.isEnabled());
            });

            clickTaggedView(player, "player_discovery_retry");
            assertTrue("Retry starts a second provider lookup",
                    retryStarted.await(ACTIVITY_WAIT_MS, TimeUnit.MILLISECONDS));
            awaitTaggedView(player, "player_skip_link_loading");
            instrumentation.runOnMainSync(() -> {
                View content = player.findViewById(android.R.id.content);
                assertNotNull("phone Retry returns to the phone discovery screen",
                        content.findViewWithTag("player_phone_link_discovery"));
                assertFalse("Skip Loading is disabled before a playable source arrives",
                        content.findViewWithTag("player_skip_link_loading").isEnabled());
                assertNotNull("Back remains available during provider lookup",
                        content.findViewWithTag("player_discovery_back"));
            });

            clickTaggedView(player, "player_discovery_back");
            assertTrue("Back exits phone link discovery", waitUntilFinishing(player));
            assertTrue("Back cancels the in-flight provider retry",
                    retryCancelled.await(ACTIVITY_WAIT_MS, TimeUnit.MILLISECONDS));
            assertEquals("only the initial attempt and explicit retry ran", 2, calls.get());
        } finally {
            retryRelease.countDown();
            if (activity != null && !activity.isFinishing()) {
                OrbitPlayerActivity finished = activity;
                instrumentation.runOnMainSync(finished::finish);
            }
            if (monitor != null) instrumentation.removeMonitor(monitor);
            SharedPreferences.Editor editor = preferences.edit();
            if (hadProfiles) editor.putString("profiles_json", previousProfiles);
            else editor.remove("profiles_json");
            if (hadActiveProfile) editor.putString("active_profile_id", previousActiveProfile);
            else editor.remove("active_profile_id");
            assertTrue("the phone fixture restores the original profile state", editor.commit());
        }
    }

    private static void awaitTaggedView(Activity activity, String tag) throws InterruptedException {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        long deadline = SystemClock.elapsedRealtime() + ACTIVITY_WAIT_MS;
        do {
            AtomicReference<View> found = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> {
                View content = activity.findViewById(android.R.id.content);
                if (content != null) found.set(content.findViewWithTag(tag));
            });
            if (found.get() != null) return;
            SystemClock.sleep(50L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Timed out waiting for phone player view tag " + tag);
    }

    private static void clickTaggedView(Activity activity, String tag) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View content = activity.findViewById(android.R.id.content);
            View target = content == null ? null : content.findViewWithTag(tag);
            assertNotNull("phone player exposes " + tag, target);
            assertTrue("phone player action is clickable: " + tag, target.performClick());
        });
    }

    private static boolean waitUntilFinishing(Activity activity) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + ACTIVITY_WAIT_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (activity.isFinishing()) return true;
            SystemClock.sleep(40L);
        }
        return activity.isFinishing();
    }

    private static PlaybackRequest.Source source(String id, int quality) {
        PlaybackRequest.Source source = new PlaybackRequest.Source(id, "Source", "https://example.com/video.mp4",
                "video/mp4", Collections.emptyMap(), Collections.emptyList());
        source.setProviderLinkMetadata("Source", "Test", quality, "MP4", "Test provider");
        return source;
    }
    private static String text(PhoneLinkDiscoveryView view, String tag) {
        return ((TextView) view.findViewWithTag(tag)).getText().toString();
    }
    private static int dp(View view, int n) {
        return Math.round(n * view.getResources().getDisplayMetrics().density);
    }
}
