package com.auras.orbit.ui;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.auras.orbit.library.LocalLibraryStore;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Exercises virtualization through the production TV Continue Watching rail builder. */
@RunWith(AndroidJUnit4.class)
public final class HomeContinueWatchingRailVirtualizationInstrumentationTest {
    private static final int CONTINUE_TITLE_COUNT = 8;
    private static final String TEST_PROFILE_ID = "continue-rail-virtualization-fixture";

    @Test
    public void televisionRailAttachesViewportCardsAndScrollsToClearAll() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        assertEquals("the test must use the isolated QueueRender app",
                "com.auras.orbit.queuerender", target.getPackageName());
        OrbitShellActivity activity = (OrbitShellActivity) instrumentation.startActivitySync(
                new Intent(target, OrbitShellActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        assertNotNull("OrbitShellActivity must launch", activity);

        AtomicReference<RecyclerView> railReference = new AtomicReference<>();
        AtomicInteger initialAttachedChildren = new AtomicInteger();
        AtomicInteger initialLastVisiblePosition = new AtomicInteger();
        AtomicInteger recycledInitialCardCleaned = new AtomicInteger();
        AtomicReference<Button> homeNavigationReference = new AtomicReference<>();
        AtomicReference<View> firstCardReference = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            instrumentation.runOnMainSync(() -> {
                try {
                    LinearLayout host = new LinearLayout(activity);
                    host.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout railRow = new LinearLayout(activity);
                    railRow.setOrientation(LinearLayout.HORIZONTAL);
                    Button homeNavigation = new Button(activity);
                    homeNavigation.setTag("nav_HOME");
                    homeNavigation.setText("Home");
                    float density = activity.getResources().getDisplayMetrics().density;
                    int siblingWidth = Math.round(64 * density);
                    railRow.addView(homeNavigation, new LinearLayout.LayoutParams(
                            siblingWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
                    homeNavigationReference.set(homeNavigation);
                    List<LocalLibraryStore.SavedTitle> titles = syntheticTitles();
                    Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                            "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                            boolean.class, String.class);
                    addRail.setAccessible(true);
                    addRail.invoke(activity, railRow, titles, true, TEST_PROFILE_ID);

                    View railView = railRow.getChildAt(1);
                    assertTrue("TV Continue Watching must use a horizontal RecyclerView",
                            railView instanceof RecyclerView);
                    RecyclerView rail = (RecyclerView) railView;
                    assertTrue("the rail must use a horizontal layout manager",
                            rail.getLayoutManager() instanceof LinearLayoutManager
                                    && ((LinearLayoutManager) rail.getLayoutManager())
                                            .getOrientation() == RecyclerView.HORIZONTAL);
                    assertEquals("all Continue Watching cards and Clear All remain available",
                            CONTINUE_TITLE_COUNT + 1, rail.getAdapter().getItemCount());
                    LinearLayout.LayoutParams railParams =
                            (LinearLayout.LayoutParams) rail.getLayoutParams();
                    railParams.width = 0;
                    railParams.weight = 1f;
                    rail.setLayoutParams(railParams);
                    Button nextControl = new Button(activity);
                    nextControl.setTag("next_control");
                    nextControl.setText("Next");
                    railRow.addView(nextControl, new LinearLayout.LayoutParams(
                            siblingWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
                    host.addView(railRow, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));

                    activity.setContentView(host);
                    railReference.set(rail);
                } catch (Throwable error) {
                    failure.set(error);
                }
            });
            if (failure.get() != null) {
                throw new AssertionError("Could not build the TV Continue Watching rail",
                        failure.get());
            }

            RecyclerView rail = railReference.get();
            assertNotNull("the production rail must be available", rail);
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() ->
                    initialAttachedChildren.set(rail.getChildCount()));
            assertTrue("the rail must attach at least one visible card",
                    initialAttachedChildren.get() > 0);
            assertTrue("initial layout must attach only viewport cards; attached="
                            + initialAttachedChildren.get(),
                    initialAttachedChildren.get() < CONTINUE_TITLE_COUNT + 1);

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                assertFalse("TV remote focus coverage must run outside touch mode",
                        activity.getWindow().getDecorView().isInTouchMode());
                LinearLayoutManager layoutManager =
                        (LinearLayoutManager) rail.getLayoutManager();
                initialLastVisiblePosition.set(layoutManager.findLastVisibleItemPosition());
                RecyclerView.ViewHolder firstHolder = rail.findViewHolderForAdapterPosition(0);
                assertNotNull("the first Continue Watching card must be attached", firstHolder);
                ViewGroup item = (ViewGroup) firstHolder.itemView;
                View firstCard = item.getChildAt(0);
                firstCardReference.set(firstCard);
                ImageView firstArtwork = findFirstImageView(firstCard);
                assertNotNull("the first card retains its artwork view", firstArtwork);
                firstArtwork.setTag("fixed-test-art-key");
                firstArtwork.setImageDrawable(new ColorDrawable(Color.RED));
                assertNotNull("the first card retains its accessibility description",
                        firstCard.getContentDescription());
                assertTrue("the first card has its focus binding", firstCard.requestFocus());
                assertSame("D-pad left at the rail start targets Home navigation",
                        homeNavigationReference.get(), layoutManager.onInterceptFocusSearch(
                                firstCard, View.FOCUS_LEFT));
            });

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            instrumentation.waitForIdleSync();
            AtomicReference<View> startEdgeFocus = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> startEdgeFocus.set(activity.getCurrentFocus()));
            assertSame("D-pad left at the rail start focuses Home navigation",
                    homeNavigationReference.get(), startEdgeFocus.get());
            instrumentation.runOnMainSync(() -> assertTrue(
                    "the first card can regain focus", firstCardReference.get().requestFocus()));

            for (int index = 0; index < CONTINUE_TITLE_COUNT; index++) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
                instrumentation.waitForIdleSync();
            }

            AtomicInteger focusedPosition = new AtomicInteger(RecyclerView.NO_POSITION);
            AtomicInteger finalLastVisiblePosition = new AtomicInteger(RecyclerView.NO_POSITION);
            AtomicReference<View> clearAll = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> {
                LinearLayoutManager layoutManager =
                        (LinearLayoutManager) rail.getLayoutManager();
                View focused = activity.getCurrentFocus();
                View focusedItem = focused == null ? null : rail.findContainingItemView(focused);
                if (focusedItem != null) {
                    focusedPosition.set(rail.getChildAdapterPosition(focusedItem));
                }
                finalLastVisiblePosition.set(layoutManager.findLastVisibleItemPosition());
                clearAll.set(rail.findViewWithTag("home_continue_clear_all"));
                assertSame("D-pad right at the rail end stays on Clear All",
                        clearAll.get(), layoutManager.onInterceptFocusSearch(
                                clearAll.get(), View.FOCUS_RIGHT));
            });
            assertNotNull("scrolling must bind the later Clear All tile", clearAll.get());
            assertEquals("D-pad right advances focus through every saved item and Clear All",
                    CONTINUE_TITLE_COUNT, focusedPosition.get());
            assertTrue("D-pad focus must advance the rail viewport",
                    finalLastVisiblePosition.get() > initialLastVisiblePosition.get());

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            instrumentation.waitForIdleSync();
            AtomicReference<View> endEdgeFocus = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> endEdgeFocus.set(activity.getCurrentFocus()));
            assertSame("D-pad right at the rail end keeps focus on Clear All",
                    clearAll.get(), endEdgeFocus.get());

            instrumentation.runOnMainSync(() -> {
                try {
                    RecyclerView.Adapter<?> adapter = rail.getAdapter();
                    Method createHolder = adapter.getClass().getDeclaredMethod(
                            "onCreateViewHolder", ViewGroup.class, int.class);
                    createHolder.setAccessible(true);
                    RecyclerView.ViewHolder holder = (RecyclerView.ViewHolder)
                            createHolder.invoke(adapter, rail, 0);
                    Method bindHolder = null;
                    for (Method method : adapter.getClass().getDeclaredMethods()) {
                        if ("onBindViewHolder".equals(method.getName())
                                && method.getParameterTypes().length == 2
                                && method.getParameterTypes()[0].isInstance(holder)) {
                            bindHolder = method;
                            break;
                        }
                    }
                    assertNotNull("the production Continue adapter exposes onBindViewHolder",
                            bindHolder);
                    bindHolder.setAccessible(true);
                    bindHolder.invoke(adapter, holder, 0);

                    ViewGroup holderContent = (ViewGroup) holder.itemView;
                    View boundCard = holderContent.getChildAt(0);
                    ImageView artwork = findFirstImageView(boundCard);
                    assertNotNull("the fresh production-bound card retains its artwork view",
                            artwork);
                    artwork.setTag("fixed-test-art-key");
                    artwork.setImageDrawable(new ColorDrawable(Color.RED));
                    Field boundCardField = holder.getClass().getDeclaredField("boundCard");
                    boundCardField.setAccessible(true);
                    assertSame("the recycle callback holder must still own the inspected card",
                            boundCard, boundCardField.get(holder));

                    Method recycleCallback = null;
                    for (Method method : adapter.getClass().getDeclaredMethods()) {
                        if ("onViewRecycled".equals(method.getName())
                                && method.getParameterTypes().length == 1
                                && method.getParameterTypes()[0].isInstance(holder)) {
                            recycleCallback = method;
                            break;
                        }
                    }
                    assertNotNull("the production Continue adapter exposes onViewRecycled",
                            recycleCallback);
                    recycleCallback.setAccessible(true);
                    recycleCallback.invoke(adapter, holder);

                    int cleanFlags = 0;
                    if (boundCard.getParent() == null) cleanFlags |= 1;
                    if (boundCard.getTag() == null) cleanFlags |= 2;
                    if (boundCard.getContentDescription() == null) cleanFlags |= 4;
                    if (!boundCard.isClickable()) cleanFlags |= 8;
                    if (!boundCard.isFocusable()) cleanFlags |= 16;
                    if (!boundCard.hasOnClickListeners() && !boundCard.performClick()) {
                        cleanFlags |= 32;
                    }
                    if (!boundCard.isLongClickable()) cleanFlags |= 64;
                    if (artwork.getTag() == null) cleanFlags |= 128;
                    if (artwork.getDrawable() == null) cleanFlags |= 256;
                    recycledInitialCardCleaned.set(cleanFlags);
                } catch (Throwable error) {
                    failure.set(error);
                }
            });
            instrumentation.waitForIdleSync();
            if (failure.get() != null) {
                throw new AssertionError("Could not invoke Continue adapter recycling cleanup",
                        failure.get());
            }
            assertEquals("adapter onViewRecycled must clear all card bindings and artwork state",
                    511, recycledInitialCardCleaned.get());

            AtomicReference<View> phoneRailReference = new AtomicReference<>();
            AtomicInteger phoneCardWidthPx = new AtomicInteger();
            instrumentation.runOnMainSync(() -> {
                try {
                    LinearLayout phoneHost = new LinearLayout(activity);
                    phoneHost.setOrientation(LinearLayout.VERTICAL);
                    Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                            "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                            boolean.class, String.class);
                    addRail.setAccessible(true);
                    addRail.invoke(activity, phoneHost, syntheticTitles(), false, TEST_PROFILE_ID);
                    View phoneRail = phoneHost.getChildAt(0);
                    phoneRailReference.set(phoneRail);
                    LinearLayout cards = (LinearLayout)
                            ((HorizontalScrollView) phoneRail).getChildAt(0);
                    phoneCardWidthPx.set(cards.getChildAt(0).getLayoutParams().width);
                } catch (Throwable error) {
                    throw new AssertionError("Could not build the phone Continue Watching rail",
                            error);
                }
            });
            assertTrue("phone Continue Watching remains a horizontal scroll view",
                    phoneRailReference.get() instanceof HorizontalScrollView);
            assertEquals("phone cards retain their existing width",
                    Math.round(176 * activity.getResources().getDisplayMetrics().density),
                    phoneCardWidthPx.get());
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }

    @Test
    public void televisionRowUpdateRestoresFocusToAnOffscreenContinueCard() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        assertEquals("the test must use the isolated QueueRender app",
                "com.auras.orbit.queuerender", target.getPackageName());
        OrbitShellActivity activity = (OrbitShellActivity) instrumentation.startActivitySync(
                new Intent(target, OrbitShellActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        assertNotNull("OrbitShellActivity must launch", activity);
        AtomicReference<RecyclerView> viewportReference = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<LocalLibraryStore.SavedTitle> titles = syntheticTitles();
        String focusTag = continueFocusTag(activity, titles.get(CONTINUE_TITLE_COUNT - 1));
        try {
            instrumentation.runOnMainSync(() -> {
                try {
                    RecyclerView viewport = createSyntheticHomeViewport(activity, titles);
                    LinearLayout host = new LinearLayout(activity);
                    host.setOrientation(LinearLayout.VERTICAL);
                    host.addView(viewport, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    activity.setContentView(host);
                    setActivityField(activity, "homeFeedRowsViewport", viewport);
                    setActivityField(activity, "homeFeedRowsAdapter", viewport.getAdapter());
                    viewportReference.set(viewport);
                } catch (Throwable error) {
                    failure.set(error);
                }
            });
            if (failure.get() != null) {
                throw new AssertionError("Could not build the synthetic TV Home row",
                        failure.get());
            }

            RecyclerView viewport = viewportReference.get();
            assertNotNull("the synthetic TV Home viewport must be available", viewport);
            instrumentation.waitForIdleSync();
            AtomicReference<RecyclerView> continueRailReference = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> {
                View rail = findViewWithTag(viewport, "home_continue_rail");
                assertTrue("the Continue row exposes its fixed focus rail tag",
                        rail instanceof RecyclerView);
                continueRailReference.set((RecyclerView) rail);
            });
            RecyclerView continueRail = continueRailReference.get();
            assertNotNull(continueRail);
            assertNull("the target card starts outside the inner viewport",
                    continueRail.findViewWithTag(focusTag));
            assertEquals("the adapter resolves an offscreen title focus tag",
                    CONTINUE_TITLE_COUNT - 1,
                    continueRailPositionForFocusTag(continueRail, focusTag));
            assertEquals("the adapter resolves Clear All after every title",
                    CONTINUE_TITLE_COUNT,
                    continueRailPositionForFocusTag(continueRail, "home_continue_clear_all"));

            Method restore = OrbitShellActivity.class.getDeclaredMethod(
                    "restoreTvHomeFocusAfterUpdate", String.class);
            restore.setAccessible(true);
            instrumentation.runOnMainSync(() -> {
                try {
                    restore.invoke(activity, focusTag);
                } catch (Exception error) {
                    throw new AssertionError("Could not request offscreen Continue focus", error);
                }
            });
            // An idle main queue is not evidence that Choreographer has delivered
            // both the outer and inner RecyclerView layout frames.
            AtomicReference<View> focused = new AtomicReference<>();
            long deadline = android.os.SystemClock.uptimeMillis() + 5_000L;
            do {
                instrumentation.runOnMainSync(() -> focused.set(activity.getCurrentFocus()));
                if (focused.get() != null && focusTag.equals(focused.get().getTag())) break;
                android.os.SystemClock.sleep(25L);
            } while (android.os.SystemClock.uptimeMillis() < deadline);
            assertNotNull("the offscreen target must receive focus after the inner scroll",
                    focused.get());
            assertEquals("focus returns to the requested Continue card",
                    focusTag, focused.get().getTag());
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }

    private static RecyclerView createSyntheticHomeViewport(OrbitShellActivity activity,
            List<LocalLibraryStore.SavedTitle> titles) throws Exception {
        String nestedName = OrbitShellActivity.class.getName();
        Class<?> factoryType = Class.forName(nestedName + "$TvHomeRowFactory");
        Object factory = Proxy.newProxyInstance(factoryType.getClassLoader(),
                new Class<?>[]{factoryType}, (proxy, method, arguments) -> {
                    if ("create".equals(method.getName())) {
                        LinearLayout content = new LinearLayout(activity);
                        content.setOrientation(LinearLayout.VERTICAL);
                        Method addRail = OrbitShellActivity.class.getDeclaredMethod(
                                "addHomeContinueWatchingRail", LinearLayout.class, List.class,
                                boolean.class, String.class);
                        addRail.setAccessible(true);
                        addRail.invoke(activity, content, titles, true, TEST_PROFILE_ID);
                        return content;
                    }
                    if ("toString".equals(method.getName())) return "synthetic-tv-home-row";
                    if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                    if ("equals".equals(method.getName())) return proxy == arguments[0];
                    return null;
                });

        Class<?> rowType = Class.forName(nestedName + "$TvHomeRowSpec");
        Class<?> railStateType = Class.forName(nestedName + "$HomeRailState");
        Constructor<?> rowConstructor = rowType.getDeclaredConstructor(OrbitShellActivity.class,
                String.class, String.class, railStateType, String.class, String.class,
                int.class, int.class, factoryType);
        rowConstructor.setAccessible(true);
        Object row = rowConstructor.newInstance(activity, "home:continue", "Continue Watching",
                null, "home_continue_", "synthetic-continue-row", 0, 0, factory);

        Class<?> adapterType = Class.forName(nestedName + "$TvHomeRowsAdapter");
        Constructor<?> adapterConstructor = adapterType.getDeclaredConstructor(
                OrbitShellActivity.class);
        adapterConstructor.setAccessible(true);
        Object adapter = adapterConstructor.newInstance(activity);
        Method submitRows = adapterType.getDeclaredMethod("submitRows", ArrayList.class);
        submitRows.setAccessible(true);
        ArrayList<Object> rows = new ArrayList<>();
        rows.add(row);
        submitRows.invoke(adapter, rows);

        Class<?> viewportType = Class.forName(nestedName + "$HomeContinuationRecyclerView");
        Constructor<?> viewportConstructor = viewportType.getDeclaredConstructor(
                OrbitShellActivity.class);
        viewportConstructor.setAccessible(true);
        RecyclerView viewport = (RecyclerView) viewportConstructor.newInstance(activity);
        viewport.setLayoutManager(new LinearLayoutManager(
                activity, RecyclerView.VERTICAL, false));
        viewport.setItemAnimator(null);
        viewport.setAdapter((RecyclerView.Adapter<?>) adapter);
        return viewport;
    }

    private static void setActivityField(OrbitShellActivity activity, String name, Object value)
            throws Exception {
        Field field = OrbitShellActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(activity, value);
    }

    private static String continueFocusTag(OrbitShellActivity activity,
            LocalLibraryStore.SavedTitle title) throws Exception {
        Method method = OrbitShellActivity.class.getDeclaredMethod(
                "homeContinueWatchingFocusTag", LocalLibraryStore.SavedTitle.class);
        method.setAccessible(true);
        return (String) method.invoke(activity, title);
    }

    private static int continueRailPositionForFocusTag(RecyclerView rail, String focusTag)
            throws Exception {
        Method method = rail.getAdapter().getClass().getDeclaredMethod(
                "positionForFocusTag", String.class);
        method.setAccessible(true);
        return (Integer) method.invoke(rail.getAdapter(), focusTag);
    }

    private static View findViewWithTag(View view, String tag) {
        if (tag.equals(view.getTag())) return view;
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int index = 0; index < group.getChildCount(); index++) {
            View found = findViewWithTag(group.getChildAt(index), tag);
            if (found != null) return found;
        }
        return null;
    }

    private static List<LocalLibraryStore.SavedTitle> syntheticTitles() {
        ArrayList<LocalLibraryStore.SavedTitle> titles = new ArrayList<>();
        for (int index = 0; index < CONTINUE_TITLE_COUNT; index++) {
            String fixtureId = "continue-virtualization-fixture-" + index;
            titles.add(new LocalLibraryStore.SavedTitle(fixtureId, "", "Fixture", "MOVIE",
                    "", "", "", ""));
        }
        return titles;
    }

    private static ImageView findFirstImageView(View view) {
        if (view instanceof ImageView) return (ImageView) view;
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int index = 0; index < group.getChildCount(); index++) {
            ImageView image = findFirstImageView(group.getChildAt(index));
            if (image != null) return image;
        }
        return null;
    }
}
