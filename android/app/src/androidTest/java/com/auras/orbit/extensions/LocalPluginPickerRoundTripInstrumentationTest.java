package com.auras.orbit.extensions;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.test.platform.app.InstrumentationRegistry;

import com.auras.orbit.ui.OrbitShellActivity;

import org.junit.After;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Verifies the real Orbit TV import picker handoff with a selectable content provider. */
public final class LocalPluginPickerRoundTripInstrumentationTest {
    private static final long UI_TIMEOUT_MS = 10_000L;

    @After public void disablePickerFixtureComponents() {
        Context testContext = InstrumentationRegistry.getInstrumentation().getContext();
        setPickerFixtureComponentsEnabled(testContext, false);

    }

    @Test public void selectedTvDocumentReturnsToOrbitWithReadGrant() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        Context testContext = instrumentation.getContext();
        assertEquals("the SAF handoff fixture must use an isolated app package",
                "com.auras.orbit.queuerender", target.getPackageName());
        setPickerFixtureComponentsEnabled(testContext, true);

        Intent launch = new Intent(target, OrbitShellActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        Activity started = instrumentation.startActivitySync(launch);
        assertTrue(started instanceof OrbitShellActivity);
        OrbitShellActivity shell = (OrbitShellActivity) started;
        try {
            pickerControl(target, testContext, "prepareDocument");
            Object plugin = fixtureInstalledPlugin();
            Method openPicker = OrbitShellActivity.class.getDeclaredMethod(
                    "launchLocalPluginUpdatePicker",
                    Class.forName("com.auras.orbit.extensions.CloudStreamExtensionManager$InstalledPlugin"));
            openPicker.setAccessible(true);
            instrumentation.runOnMainSync(() -> {
                try {
                    openPicker.invoke(shell, plugin);
                } catch (ReflectiveOperationException failure) {
                    throw new AssertionError(failure);
                }
            });

            chooseFixture(instrumentation, target, testContext);
            await(instrumentation, () -> pickerControl(target, testContext, "observe").getInt("queryCount") > 0,
                    "Orbit must query the selected document name through the granted URI");
            assertEquals("Orbit launches the standard import content action",
                    Intent.ACTION_GET_CONTENT, pickerControl(target, testContext, "observe").getString("action"));
            assertEquals("Orbit permits arbitrary CS3 archive MIME types",
                    "application/*", pickerControl(target, testContext, "observe").getString("type"));
            assertTrue("Orbit marks its SAF request openable",
                    pickerControl(target, testContext, "observe").getBoolean("openable"));
            assertEquals("the provider sees the isolated Orbit caller",
                    target.getPackageName(), pickerControl(target, testContext, "observe").getString("callingPackage"));
            assertNull("the selected result clears Orbit's pending picker target",
                    readField(shell, "pendingLocalPluginUpdate"));
            await(instrumentation, () -> activeWindowContains(instrumentation,
                    "fixture.cs3"), "Orbit must show the selected archive confirmation");
        } finally {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            instrumentation.runOnMainSync(shell::finish);
        }
    }

    @Test public void cancelingTvDocumentPickerLeavesNoPendingPluginUpdate() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        Context testContext = instrumentation.getContext();
        assertEquals("the SAF handoff fixture must use an isolated app package",
                "com.auras.orbit.queuerender", target.getPackageName());
        setPickerFixtureComponentsEnabled(testContext, true);

        Activity started = instrumentation.startActivitySync(new Intent(target,
                OrbitShellActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        assertTrue(started instanceof OrbitShellActivity);
        OrbitShellActivity shell = (OrbitShellActivity) started;
        try {
            pickerControl(target, testContext, "prepareCancel");
            Object plugin = fixtureInstalledPlugin();
            Method openPicker = OrbitShellActivity.class.getDeclaredMethod(
                    "launchLocalPluginUpdatePicker",
                    Class.forName("com.auras.orbit.extensions.CloudStreamExtensionManager$InstalledPlugin"));
            openPicker.setAccessible(true);
            instrumentation.runOnMainSync(() -> {
                try {
                    openPicker.invoke(shell, plugin);
                } catch (ReflectiveOperationException failure) {
                    throw new AssertionError(failure);
                }
            });

            chooseFixture(instrumentation, target, testContext);
            await(instrumentation, () -> Intent.ACTION_GET_CONTENT.equals(
                            pickerControl(target, testContext, "observe").getString("action")),
                    "the fixture picker must receive Orbit's cancellation request");
            await(instrumentation, () -> fieldIsNull(shell, "pendingLocalPluginUpdate"),
                    "cancel must clear the pending plugin and return to Orbit");
            assertEquals("the cancel result comes from the selected document picker fixture",
                    Intent.ACTION_GET_CONTENT,
                    pickerControl(target, testContext, "observe").getString("action"));
            assertEquals("cancel does not query or import any selected document", 0,
                    pickerControl(target, testContext, "observe").getInt("queryCount"));
        } finally {
            instrumentation.runOnMainSync(shell::finish);
        }
    }

    private static Object fixtureInstalledPlugin() throws Exception {
        Class<?> type = Class.forName(
                "com.auras.orbit.extensions.CloudStreamExtensionManager$InstalledPlugin");
        Constructor<?> constructor = type.getDeclaredConstructor(String.class, String.class,
                String.class, String.class, String.class, long.class, String.class,
                boolean.class, String.class, boolean.class, String.class, String.class, long.class);
        constructor.setAccessible(true);
        return constructor.newInstance("fixture-plugin", "https://repo.fixture.invalid/plugins.json",
                "Fixture plugin", "FixturePlugin", "https://repo.fixture.invalid/plugin.cs3", 1L,
                "", false, "com.example.FixturePlugin", false,
                "/tmp/fixture.cs3", null, 0L);
    }

    private static void setPickerFixtureComponentsEnabled(Context testContext,
            boolean enabled) {
        PackageManager packageManager = testContext.getPackageManager();
        int state = enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        int flags = PackageManager.DONT_KILL_APP;
        assertEquals("only the isolated instrumentation package may be enabled",
                "com.auras.orbit.meta.test", testContext.getPackageName());
        android.app.UiAutomation automation = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation();
        automation.adoptShellPermissionIdentity("android.permission.CHANGE_COMPONENT_ENABLED_STATE");
        try {
            packageManager.setComponentEnabledSetting(new ComponentName(testContext,
                    LocalPluginPickerFixtureActivity.class), state, flags);
            packageManager.setComponentEnabledSetting(new ComponentName(testContext,
                    LocalPluginPickerFixtureProvider.class), state, flags);
        } finally {
            automation.dropShellPermissionIdentity();
        }
    }

    // Instrumentation runs in the target UID; the external document picker runs
    // in the test APK UID. Read and set its fixture state over Binder, not statics.
    private static Bundle pickerControl(Context target, Context testContext, String method) {
        Bundle result = target.getContentResolver().call(
                LocalPluginPickerFixtureActivity.documentUri(testContext), method, null, null);
        if (result == null) throw new AssertionError("Missing external picker fixture response");
        return result;
    }

    private static void chooseFixture(Instrumentation instrumentation, Context target, Context testContext) {
        await(instrumentation, () -> {
            if (Intent.ACTION_GET_CONTENT.equals(pickerControl(target, testContext, "observe").getString("action"))) {
                return true;
            }
            AccessibilityNodeInfo root = instrumentation.getUiAutomation().getRootInActiveWindow();
            if (root == null) return false;
            for (AccessibilityNodeInfo label : root.findAccessibilityNodeInfosByText("Orbit Test Document Picker")) {
                AccessibilityNodeInfo current = label;
                while (current != null) {
                    if (current.isClickable() && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) break;
                    current = current.getParent();
                }
            }
            for (AccessibilityNodeInfo once : root.findAccessibilityNodeInfosByText("Just once")) {
                if (once.isClickable()) once.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            return false;
        }, "The system chooser must launch the selected external test file manager");
    }

    private static void await(Instrumentation instrumentation, Condition condition,
            String message) {
        long deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition.isTrue()) return;
            SystemClock.sleep(50L);
            instrumentation.waitForIdleSync();
        }
        assertTrue(message, condition.isTrue());
    }

    private static boolean activeWindowContains(Instrumentation instrumentation, String text) {
        AccessibilityNodeInfo root = instrumentation.getUiAutomation().getRootInActiveWindow();
        if (root == null) return false;
        try {
            return !root.findAccessibilityNodeInfosByText(text).isEmpty();
        } finally {
        }
    }

    private static Object readField(Object owner, String name)
            throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static boolean fieldIsNull(Object owner, String name) {
        try {
            return readField(owner, name) == null;
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private interface Condition { boolean isTrue(); }
}
