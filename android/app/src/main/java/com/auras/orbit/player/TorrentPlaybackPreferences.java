package com.auras.orbit.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;

import java.util.concurrent.atomic.AtomicBoolean;

/** App-wide, one-time consent for provider and library torrent playback. */
public final class TorrentPlaybackPreferences {
    private static final String PREFS = "orbit_torrent_playback_v1";
    private static final String ENABLED = "enabled";

    private TorrentPlaybackPreferences() {}

    public static boolean isEnabled(Context context) {
        return context != null && context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, false);
    }

    public static boolean setEnabled(Context context, boolean enabled) {
        if (context == null) return false;
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(ENABLED, enabled).commit();
    }

    /** Requests the single app-level approval. No peer activity starts before approval. */
    public static void requestPermission(Activity activity,
            OrbitTorrentEngine.ConsentCallback callback) {
        if (callback == null) return;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            callback.onDecision(false);
            return;
        }
        if (isEnabled(activity)) {
            callback.onDecision(true);
            return;
        }

        AtomicBoolean decided = new AtomicBoolean();
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Peer-to-peer playback")
                .setMessage("Torrent playback connects to other peers. Your network address may be visible to those peers, and your device may upload pieces while playback is active. Continue only if you accept this peer-to-peer traffic.")
                .setNegativeButton("Cancel", (shown, which) -> {
                    if (decided.compareAndSet(false, true)) callback.onDecision(false);
                })
                .setPositiveButton("I understand, continue", (shown, which) -> {
                    if (!decided.compareAndSet(false, true)) return;
                    boolean stored = setEnabled(activity, true);
                    callback.onDecision(stored);
                })
                .create();
        dialog.setOnCancelListener(shown -> {
            if (decided.compareAndSet(false, true)) callback.onDecision(false);
        });
        dialog.show();
    }
}
