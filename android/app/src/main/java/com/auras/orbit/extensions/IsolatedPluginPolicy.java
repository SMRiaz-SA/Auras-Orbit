package com.auras.orbit.extensions;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Durable, host-owned consent. Strict mode survives updates, while grants are archive-pinned. */
public final class IsolatedPluginPolicy {
    private static final Object LOCK = new Object();
    private static final int MAX_BYTES = 64 * 1024;
    private final File file;
    interface Mover { void replace(File temporary, File destination) throws IOException; }
    private final Mover mover;
    public IsolatedPluginPolicy(Context context) {
        this(new File(context.getApplicationContext().getFilesDir(), "isolated-plugin-policy.json"));
    }
    IsolatedPluginPolicy(File file) {
        this(file, (temporary, destination) -> Files.move(temporary.toPath(), destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
    }
    IsolatedPluginPolicy(File file, Mover mover) { this.file = file; this.mover = mover; }
    private static String key(String plugin, String profile) {
        if (plugin == null || profile == null || plugin.isEmpty() || profile.isEmpty()
                || plugin.length() > 256 || profile.length() > 256) throw new IllegalArgumentException("Invalid scope");
        return plugin.length() + ":" + plugin + profile;
    }
    private static String digest(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{64}")) throw new IllegalArgumentException("Invalid archive digest");
        return value.toLowerCase(Locale.ROOT);
    }
    private JSONObject read() throws IOException, JSONException {
        if (!file.exists()) return new JSONObject();
        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_BYTES) throw new IOException("Invalid policy file");
        byte[] bytes = Files.readAllBytes(file.toPath());
        if (bytes.length > MAX_BYTES) throw new IOException("Policy exceeds budget");
        JSONObject root = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        if (root.length() > 256) throw new IOException("Policy exceeds budget");
        java.util.Iterator<String> keys = root.keys();
        while (keys.hasNext()) {
            JSONObject record = root.getJSONObject(keys.next());
            record.getBoolean("strict");
            digest(record.getString("digest"));
            JSONArray origins = record.getJSONArray("origins");
            if (origins.length() > 16) throw new IOException("Origin budget");
            HashSet<String> values = new HashSet<>();
            for (int i = 0; i < origins.length(); i++) values.add(origins.getString(i));
            IsolatedHttpsCapability.normalizeOrigins(values);
        }
        return root;
    }
    public boolean required(String plugin, String profile) {
        if (profile == null) return true;
        synchronized (LOCK) {
            try {
                JSONObject record = read().optJSONObject(key(plugin, profile));
                return record != null && record.getBoolean("strict");
            } catch (IOException | JSONException | RuntimeException invalid) { return true; }
        }
    }
    /** An explicit trusted decision applies only to the archive that was reviewed. */
    public boolean required(String plugin, String profile, String archive) {
        if (profile == null) return true;
        synchronized (LOCK) {
            try {
                JSONObject record = read().optJSONObject(key(plugin, profile));
                return record != null && (record.getBoolean("strict")
                        || !digest(archive).equals(record.getString("digest")));
            } catch (IOException | JSONException | RuntimeException invalid) { return true; }
        }
    }
    public boolean approved(String plugin, String profile, String archive) {
        synchronized (LOCK) {
            try {
                JSONObject record = read().optJSONObject(key(plugin, profile));
                return record != null && record.getBoolean("strict") && digest(archive).equals(record.getString("digest"));
            } catch (IOException | JSONException | RuntimeException invalid) { return false; }
        }
    }
    public Set<String> grantedOrigins(String plugin, String profile, String archive) {
        synchronized (LOCK) {
            try {
                JSONObject record = read().optJSONObject(key(plugin, profile));
                if (record == null || !record.getBoolean("strict") || !digest(archive).equals(record.getString("digest")))
                    return Collections.emptySet();
                JSONArray array = record.getJSONArray("origins");
                HashSet<String> values = new HashSet<>();
                for (int i=0; i<array.length(); i++) values.add(array.getString(i));
                return IsolatedHttpsCapability.normalizeOrigins(values);
            } catch (IOException | JSONException | RuntimeException invalid) { return Collections.emptySet(); }
        }
    }
    public boolean configure(String plugin, String profile, String archive, boolean required, Set<String> origins) {
        String key = key(plugin, profile), hash = digest(archive);
        Set<String> safe = IsolatedHttpsCapability.normalizeOrigins(origins);
        synchronized (LOCK) {
            File temporary = null;
            try {
                JSONObject root = read();
                if (!root.has(key) && root.length() >= 256) return false;
                root.put(key, new JSONObject().put("strict", required).put("digest", hash)
                        .put("origins", new JSONArray(required ? safe : Collections.emptySet())));
                byte[] data = root.toString().getBytes(StandardCharsets.UTF_8);
                if (data.length > MAX_BYTES) return false;
                temporary = File.createTempFile("isolated-policy-", ".tmp", file.getParentFile());
                try (FileOutputStream out = new FileOutputStream(temporary)) {
                    out.write(data);
                    out.getFD().sync();
                }
                mover.replace(temporary, file);
                return true;
            } catch (IOException | JSONException | RuntimeException failed) {
                return false;
            } finally {
                if (temporary != null && temporary.exists()) temporary.delete();
            }
        }
    }
}
