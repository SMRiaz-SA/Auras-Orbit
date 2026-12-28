package com.auras.orbit.update;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

/** Disposable state and real, uncommitted installer sessions. Never installs an APK. */
@RunWith(AndroidJUnit4.class)
public final class OrbitUpdateLifecycleInstrumentationTest {
    private Context target;
    private Context fixture;
    private String prefsName;
    private SharedPreferences prefs;
    private PackageInstaller installer;
    private long installed;
    private final List<Integer> sessions = new ArrayList<>();

    @Before public void setUp() throws Exception {
        target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("isolated test application required", "com.auras.orbit.meta", target.getPackageName());
        prefsName = "orbit_update_fixture_" + UUID.randomUUID();
        prefs = target.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
        fixture = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                if (!"orbit_app_update".equals(name)) throw new AssertionError("Unexpected preference store");
                return prefs;
            }
        };
        installer = target.getPackageManager().getPackageInstaller();
        installed = target.getPackageManager().getPackageInfo(target.getPackageName(), 0).getLongVersionCode();
    }

    @After public void tearDown() {
        if (fixture == null) return;
        for (int session : sessions) {
            if (installer.getSessionInfo(session) != null) {
                try { installer.abandonSession(session); } catch (IllegalStateException ignored) { }
            }
        }
        OrbitUpdateState.workerFinished(fixture, new IOException("fixture cleanup"));
        OrbitUpdateState.reconcile(fixture);
        assertTrue(target.deleteSharedPreferences(prefsName));
    }

    @Test public void monotonicDownloadProgressAndRetryAfterWorkerFailure() {
        begin();
        assertFalse("duplicate worker rejected", OrbitUpdateState.begin(fixture, installed + 1, "duplicate"));
        OrbitUpdateState.progress(fixture, 75);
        OrbitUpdateState.progress(fixture, 35);
        OrbitUpdateState.progress(fixture, 101);
        assertTrue(OrbitUpdateState.snapshot(fixture).status.endsWith("75%"));
        OrbitUpdateState.progress(fixture, 100);
        assertTrue(OrbitUpdateState.snapshot(fixture).status.endsWith("100%"));
        OrbitUpdateState.workerFinished(fixture, new IOException("interrupted download"));
        OrbitUpdateState.Snapshot failed = OrbitUpdateState.snapshot(fixture);
        assertFalse(failed.busy);
        assertTrue(failed.needsDialog);
        assertTrue(failed.status.contains("interrupted download"));
        OrbitUpdateState.acknowledge(fixture);
        assertFalse(OrbitUpdateState.snapshot(fixture).needsDialog);
        begin();
        assertFalse("new download does not inherit stale percent",
                OrbitUpdateState.snapshot(fixture).status.contains("100%"));
    }

    @Test public void uncommittedInstallerSessionIsAbandonedAfterWorkerExit() throws Exception {
        begin();
        int session = createSession();
        OrbitUpdateState.sessionCreated(fixture, session);
        OrbitUpdateState.committing(fixture, session);
        assertEquals("committing", prefs.getString("phase", ""));
        assertFalse(OrbitUpdateState.begin(fixture, installed + 1, "duplicate"));
        assertNotNull(installer.getSessionInfo(session));
        OrbitUpdateState.workerFinished(fixture, null);
        assertFalse(OrbitUpdateState.snapshot(fixture).busy);
        assertEquals("failed", prefs.getString("phase", ""));
        awaitAbandoned(session);
    }

    @Test public void duplicateAndLateCallbacksCannotReopenTerminalState() throws Exception {
        begin();
        int session = createSession();
        OrbitUpdateState.sessionCreated(fixture, session);
        OrbitUpdateState.installerStatus(fixture, session, PackageInstaller.STATUS_PENDING_USER_ACTION,
                null, new Intent("fixture.confirmation"));
        assertEquals("downloading", prefs.getString("phase", ""));
        OrbitUpdateState.committing(fixture, session);
        OrbitUpdateState.installerStatus(fixture, session + 1, PackageInstaller.STATUS_FAILURE,
                "unrelated callback", null);
        assertEquals("committing", prefs.getString("phase", ""));
        OrbitUpdateState.installerStatus(fixture, session, PackageInstaller.STATUS_PENDING_USER_ACTION,
                null, new Intent("fixture.confirmation"));
        assertEquals("confirmation", prefs.getString("phase", ""));
        OrbitUpdateState.installerStatus(fixture, session, PackageInstaller.STATUS_PENDING_USER_ACTION,
                null, null);
        assertEquals("duplicate pending callback is ignored", "confirmation", prefs.getString("phase", ""));
        OrbitUpdateState.installerStatus(fixture, session, PackageInstaller.STATUS_FAILURE_ABORTED,
                "fixture cancelled installation", null);
        OrbitUpdateState.workerFinished(fixture, null);
        assertEquals("failed", prefs.getString("phase", ""));
        OrbitUpdateState.installerStatus(fixture, session, PackageInstaller.STATUS_PENDING_USER_ACTION,
                null, new Intent("fixture.late"));
        OrbitUpdateState.installerStatus(fixture, session, PackageInstaller.STATUS_SUCCESS, null, null);
        assertEquals("late callback cannot resurrect retired state", "failed", prefs.getString("phase", ""));
        assertTrue(OrbitUpdateState.snapshot(fixture).status.contains("fixture cancelled installation"));
    }

    @Test public void missingConfirmationAbandonsSessionAndRejectsLateCallback() throws Exception {
        begin();
        int session = createSession();
        OrbitUpdateState.sessionCreated(fixture, session);
        OrbitUpdateState.committing(fixture, session);
        OrbitUpdateState.installerStatus(fixture, session, PackageInstaller.STATUS_PENDING_USER_ACTION,
                null, null);
        OrbitUpdateState.workerFinished(fixture, null);
        assertEquals("failed", prefs.getString("phase", ""));
        awaitAbandoned(session);
        OrbitUpdateState.installerStatus(fixture, session, PackageInstaller.STATUS_PENDING_USER_ACTION,
                null, new Intent("fixture.late"));
        assertFalse(OrbitUpdateState.snapshot(fixture).busy);
        assertTrue(OrbitUpdateState.snapshot(fixture).status.contains("did not provide"));
    }

    @Test public void persistedInterruptedDownloadAndInstalledVersionReconcile() throws Exception {
        int session = createSession();
        assertTrue(prefs.edit().putString("phase", "downloading").putLong("target", installed + 1)
                .putString("version", "fixture").putInt("session", session).commit());
        OrbitUpdateState.reconcile(fixture);
        assertFalse("persisted download without a live worker is failed",
                OrbitUpdateState.snapshot(fixture).busy);
        assertEquals("failed", prefs.getString("phase", ""));
        awaitAbandoned(session);
        assertTrue(prefs.edit().putString("phase", "committing").putLong("target", installed)
                .putInt("session", -1).commit());
        OrbitUpdateState.reconcile(fixture);
        assertFalse(OrbitUpdateState.snapshot(fixture).busy);
        assertEquals("success", prefs.getString("phase", ""));
    }

    private void begin() {
        assertTrue(OrbitUpdateState.begin(fixture, installed + 1, "fixture"));
        assertTrue(OrbitUpdateState.snapshot(fixture).busy);
    }

    private int createSession() throws Exception {
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(target.getPackageName());
        int id = installer.createSession(params);
        sessions.add(id);
        assertNotNull(installer.getSessionInfo(id));
        return id;
    }

    private void awaitAbandoned(int session) {
        long deadline = SystemClock.elapsedRealtime() + 5_000L;
        while (installer.getSessionInfo(session) != null && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(25L);
        }
        assertNull("fixture session was abandoned", installer.getSessionInfo(session));
    }
}
