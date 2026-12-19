package com.auras.orbit.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.util.UUID;

/** Durable state shared by the download worker, installer receiver and foreground shell. */
public final class OrbitUpdateState {
    private static final String PREFS = "orbit_app_update";
    private static final String PROCESS_ID = UUID.randomUUID().toString();
    private static boolean workerLive;
    private static int downloadPercent = -1;
    private static Intent pendingConfirmation;
    private static int pendingSession = -1;
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    private static WeakReference<Runnable> listener = new WeakReference<>(null);

    private OrbitUpdateState() { }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static synchronized boolean begin(Context context, long target, String version) {
        reconcile(context);
        String phase = prefs(context).getString("phase", "");
        if (workerLive || "committing".equals(phase) || "confirmation".equals(phase)) return false;
        workerLive = true;
        downloadPercent = -1;
        prefs(context).edit().clear().putString("phase", "downloading")
                .putLong("target", target).putString("version", version).putInt("session", -1).apply();
        return true;
    }

    static synchronized void sessionCreated(Context context, int session) {
        persistInstallerBoundary(prefs(context).edit().putInt("session", session));
    }

    static synchronized void committing(Context context, int session) {
        persistInstallerBoundary(prefs(context).edit().putInt("session", session).putString("phase", "committing"));
        changed();
    }

    // Called on the download worker before proceeding with the installer session.
    // Persist synchronously so process death cannot lose the session boundary.
    @android.annotation.SuppressLint("ApplySharedPref")
    private static void persistInstallerBoundary(SharedPreferences.Editor editor) {
        if (!editor.commit()) {
            throw new IllegalStateException("Could not save the installation session state.");
        }
    }

    public static synchronized void workerFinished(Context context, Exception failure) {
        workerLive = false;
        if (failure != null && "downloading".equals(prefs(context).getString("phase", ""))) {
            fail(context, failure.getMessage());
        } else if (failure != null && "committing".equals(prefs(context).getString("phase", ""))) {
            fail(context, failure.getMessage());
        }
        changed();
    }

    public static synchronized void progress(Context context, int percent) {
        if (!workerLive || !"downloading".equals(prefs(context).getString("phase", ""))) return;
        downloadPercent = percent;
        changed();
    }

    public static synchronized void clearResult(Context context) {
        if (!busy(context)) prefs(context).edit().clear().apply();
    }

    static synchronized void installerStatus(Context context, int session, int status,
            String message, Intent confirmation) {
        SharedPreferences p = prefs(context);
        if (session < 0 || p.getInt("session", -1) != session) return;
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (confirmation == null) {
                fail(context, "Android did not provide an installation confirmation.");
            } else {
                p.edit().putString("phase", "confirmation").putBoolean("confirmationLaunched", false)
                        .putString("confirmationProcess", PROCESS_ID).apply();
                pendingConfirmation = confirmation;
                pendingSession = session;
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            clearConfirmation();
            p.edit().putString("phase", "success").apply();
        } else {
            clearConfirmation();
            fail(context, message);
        }
        changed();
    }

    private static void fail(Context context, String message) {
        clearConfirmation();
        prefs(context).edit().putString("phase", "failed")
                .putString("error", message == null ? "Installation did not complete." : message).apply();
    }

    private static void clearConfirmation() {
        pendingConfirmation = null;
        pendingSession = -1;
    }

    public static synchronized void reconcile(Context context) {
        SharedPreferences p = prefs(context);
        String phase = p.getString("phase", "");
        if (phase.isEmpty()) return;
        long installed = 0;
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            installed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? info.getLongVersionCode() : info.versionCode;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        int session = p.getInt("session", -1);
        PackageInstaller.SessionInfo info = session >= 0
                ? context.getPackageManager().getPackageInstaller().getSessionInfo(session) : null;
        boolean live = info != null;
        String resolved = UpdateReconciliation.resolve(phase, p.getLong("target", 0), installed, live, workerLive);
        if (!"success".equals(resolved) && "committing".equals(phase) && live) {
            boolean committed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? info.isCommitted() : info.isSealed();
            if (UpdateReconciliation.commitOrphaned(workerLive, committed)) resolved = "failed";
        }
        if (!"success".equals(resolved) && "confirmation".equals(phase)
                && UpdateReconciliation.confirmationLost(
                        PROCESS_ID.equals(p.getString("confirmationProcess", "")),
                        pendingConfirmation != null, p.getBoolean("confirmationLaunched", false))) {
            resolved = "failed";
        }
        if (!resolved.equals(phase)) {
            if ("failed".equals(resolved) || "success".equals(resolved)) clearConfirmation();
            if ("failed".equals(resolved)) {
                if (session >= 0 && live) {
                    try { context.getPackageManager().getPackageInstaller().abandonSession(session); }
                    catch (RuntimeException ignored) { }
                }
                fail(context, "The update did not finish. You can try again.");
            } else {
                p.edit().putString("phase", resolved).apply();
            }
        }
    }

    public static synchronized String status(Context context) {
        reconcile(context);
        SharedPreferences p = prefs(context);
        String version = p.getString("version", "");
        switch (p.getString("phase", "")) {
            case "downloading": return "Downloading and verifying version " + version + "…"
                    + (downloadPercent >= 0 ? " " + downloadPercent + "%" : "");
            case "committing": return "Installing version " + version + " with Android…";
            case "confirmation": return "Waiting for Android's installation confirmation…";
            case "success": return "Version " + version + " was installed.";
            case "failed": return "Could not install update: " + p.getString("error", "Installation did not complete.");
            default: return null;
        }
    }

    public static synchronized boolean busy(Context context) {
        reconcile(context);
        String phase = prefs(context).getString("phase", "");
        return "downloading".equals(phase) || "committing".equals(phase) || "confirmation".equals(phase);
    }

    public static synchronized boolean needsDialog(Context context) {
        reconcile(context);
        SharedPreferences p = prefs(context);
        return !p.getBoolean("acknowledged", false) && !p.getString("phase", "").isEmpty();
    }

    public static synchronized void acknowledge(Context context) {
        if (!busy(context)) prefs(context).edit().putBoolean("acknowledged", true).apply();
    }

    /** Called on the main thread while the shell is resumed. */
    public static synchronized void attach(Activity activity, Runnable callback) {
        foreground = new WeakReference<>(activity);
        listener = new WeakReference<>(callback);
        deliver();
    }

    public static synchronized void detach(Activity activity) {
        if (foreground.get() == activity) {
            foreground.clear();
            listener.clear();
        }
    }

    private static void changed() {
        new Handler(Looper.getMainLooper()).post(OrbitUpdateState::deliver);
    }

    private static synchronized void deliver() {
        Activity activity = foreground.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        reconcile(activity);
        if (pendingConfirmation != null) {
            SharedPreferences p = prefs(activity);
            if (!"confirmation".equals(p.getString("phase", ""))
                    || pendingSession < 0 || pendingSession != p.getInt("session", -1)) {
                clearConfirmation();
            } else {
                Intent confirmation = pendingConfirmation;
                int session = pendingSession;
                clearConfirmation();
                try {
                    p.edit().putBoolean("confirmationLaunched", true).apply();
                    activity.startActivity(confirmation);
                } catch (RuntimeException failure) {
                    try { activity.getPackageManager().getPackageInstaller().abandonSession(session); }
                    catch (RuntimeException ignored) { }
                    fail(activity, "Could not open Android's installation confirmation.");
                }
            }
        }
        Runnable callback = listener.get();
        if (callback != null) callback.run();
    }
}
