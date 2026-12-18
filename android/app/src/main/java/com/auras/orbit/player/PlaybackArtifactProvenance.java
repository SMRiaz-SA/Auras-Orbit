package com.auras.orbit.player;

import java.util.Locale;

/** Credential-free correlation of a playback failure with its captured plugin registration. */
final class PlaybackArtifactProvenance {
    private PlaybackArtifactProvenance() {}

    static String resolve(String owner, String hook) {
        String a = normalize(owner);
        String b = normalize(hook);
        if (a == null || b == null) return "unknown";
        if (!a.isEmpty() && !b.isEmpty() && !a.equals(b)) return "conflict";
        if (!a.isEmpty()) return a;
        if (!b.isEmpty()) return b;
        return "unknown";
    }

    // Invalid supplied evidence is not silently discarded in favor of another identity.
    private static String normalize(String value) {
        if (value == null || value.isEmpty()) return "";
        if (!value.matches("[0-9a-fA-F]{64}")) return null;
        return value.toLowerCase(Locale.ROOT);
    }
}
