package com.auras.orbit.player;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Profile-scoped preferred source name and quality ceiling; defaults preserve quality ordering. */
public final class SourcePreferences {
    private static final String PREFS = "orbit_profile_playback_preferences_v1";
    public static final int[] QUALITIES = {0, 480, 720, 1080, 2160};
    private SourcePreferences() {}
    public static int quality(Context context, String profile) {
        int q = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt("source_quality:" + profile, 0);
        for (int value : QUALITIES) if (value == q) return q;
        return 0;
    }
    public static String server(Context context, String profile) {
        String s = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("source_server:" + profile, "");
        return s == null ? "" : s;
    }
    public static void save(Context context, String profile, int quality, String server) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("source_quality:" + profile, quality)
                .putString("source_server:" + profile, server == null ? "" : server.trim()).apply();
    }
    public static void apply(Context context, PlaybackRequest request) {
        if (request == null) return;
        List<PlaybackRequest.Source> sorted = order(request.sources, quality(context, request.profileId),
                server(context, request.profileId));
        if (!sorted.isEmpty()) {
            request.sources = sorted;
            request.defaultSourceId = sorted.get(0).id;
        }
    }
    public static List<PlaybackRequest.Source> order(List<PlaybackRequest.Source> sources,
            int cap, String server) {
        ArrayList<PlaybackRequest.Source> sorted = new ArrayList<>(sources);
        String preferred = server == null ? "" : server.trim();
        sorted.sort(Comparator.<PlaybackRequest.Source>comparingInt(s ->
                !preferred.isEmpty() && preferred.equalsIgnoreCase(s.providerLinkSource) ? 0 : 1)
                .thenComparingInt(s -> cap == 0 || s.providerLinkQuality <= cap ? 0 : 1)
                .thenComparingInt(s -> cap > 0 && s.providerLinkQuality > cap
                        ? s.providerLinkQuality : -Math.max(0, s.providerLinkQuality)));
        return Collections.unmodifiableList(sorted);
    }
}
