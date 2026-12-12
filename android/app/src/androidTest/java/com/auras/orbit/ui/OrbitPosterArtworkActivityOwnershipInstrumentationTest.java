package com.auras.orbit.ui;

import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.widget.ImageView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Checks that coalesced poster waiters resolve ownership from each view after recreation. */
@RunWith(AndroidJUnit4.class)
public final class OrbitPosterArtworkActivityOwnershipInstrumentationTest {
    @Test
    public void posterWaiterUsesItsOwnWrappedActivityContextAfterRecreation() {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        assertEquals("the ownership probe must use the isolated QueueRender app",
                "com.auras.orbit.queuerender", target.getPackageName());

        OrbitShellActivity firstActivity = launch(instrumentation, target);
        AtomicReference<OrbitShellActivity> firstOwner = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            ImageView waiter = new ImageView(new ContextWrapper(
                    new ContextWrapper(firstActivity)));
            firstOwner.set(OrbitShellActivity.activityForPosterArtworkView(waiter));
        });
        assertSame("the first waiter resolves to the Activity that created its view",
                firstActivity, firstOwner.get());

        instrumentation.runOnMainSync(firstActivity::finish);
        long deadline = SystemClock.uptimeMillis() + 5_000L;
        while (!firstActivity.isDestroyed() && SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync();
            SystemClock.sleep(20L);
        }
        assertTrue("the first Activity must be destroyed before recreation",
                firstActivity.isDestroyed());

        OrbitShellActivity recreatedActivity = launch(instrumentation, target);
        try {
            AtomicReference<OrbitShellActivity> recreatedOwner = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> {
                ImageView waiter = new ImageView(new ContextWrapper(
                        new ContextWrapper(recreatedActivity)));
                recreatedOwner.set(OrbitShellActivity.activityForPosterArtworkView(waiter));
            });
            assertNotSame("recreation must create a new Activity instance",
                    firstActivity, recreatedActivity);
            assertSame("the new waiter resolves to its current Activity, not the old request owner",
                    recreatedActivity, recreatedOwner.get());
        } finally {
            if (!recreatedActivity.isDestroyed()) {
                instrumentation.runOnMainSync(recreatedActivity::finish);
            }
        }
    }

    private static OrbitShellActivity launch(Instrumentation instrumentation, Context target) {
        Intent intent = new Intent(target, OrbitShellActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return (OrbitShellActivity) instrumentation.startActivitySync(intent);
    }
}
