package com.auras.orbit.ui;

import java.util.LinkedHashMap;

/** Main-thread access-ordered retention for positive, negative and partial card reads. */
final class ProviderCardRetention {
    private final int capacity;
    private final LinkedHashMap<String, Long> deadlines = new LinkedHashMap<>(64, .75f, true);

    ProviderCardRetention(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity");
        this.capacity = capacity;
    }

    String remember(String key, long now, long ttl) {
        deadlines.put(key, now + ttl);
        if (deadlines.size() <= capacity) return null;
        String oldest = deadlines.keySet().iterator().next();
        deadlines.remove(oldest);
        return oldest;
    }

    boolean expire(String key, long now) {
        Long deadline = deadlines.get(key);
        if (deadline == null || now < deadline) return false;
        deadlines.remove(key);
        return true;
    }

    void removePrefix(String prefix) {
        deadlines.keySet().removeIf(key -> key.startsWith(prefix));
    }

    void clear() { deadlines.clear(); }
}
