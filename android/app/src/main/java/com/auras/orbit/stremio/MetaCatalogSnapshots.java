package com.auras.orbit.stremio;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Disposable, bounded snapshots of typed public previews, never raw responses. */
final class MetaCatalogSnapshots extends SQLiteOpenHelper {
    private static final int MAX_ROW_BYTES = 256 * 1024;
    private static final int MAX_TOTAL_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ROWS = 128;
    private static final Type LIST_TYPE = new TypeToken<List<StremioModels.MetaPreview>>() {}.getType();
    private static final Gson GSON = new Gson();
    private static MetaCatalogSnapshots shared;
    private final Context context;
    private final String dbName;
    private long generation;

    static synchronized MetaCatalogSnapshots shared(Context context) {
        if (shared == null) shared = new MetaCatalogSnapshots(context, "orbit_meta_catalog_snapshots.db");
        return shared;
    }

    MetaCatalogSnapshots(Context context, String name) {
        super(context.getApplicationContext(), name, null, 1);
        this.context = context.getApplicationContext();
        this.dbName = name;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE snapshots (key TEXT PRIMARY KEY, stored INTEGER NOT NULL,"
                + " expires INTEGER NOT NULL, max_age INTEGER NOT NULL, payload BLOB NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS snapshots");
        onCreate(db);
    }

    synchronized long generation() { return generation; }

    static String key(String profile, String addon, String configuration, String version,
                      String type, String catalog, Map<String, String> args) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : new String[]{profile, addon, configuration, version, type, catalog})
                append(digest, value);
            TreeMap<String, String> ordered = new TreeMap<>();
            if (args != null) ordered.putAll(args);
            for (Map.Entry<String, String> entry : ordered.entrySet()) {
                append(digest, entry.getKey()); append(digest, entry.getValue());
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void append(MessageDigest digest, String value) {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
        digest.update(bytes);
    }

    synchronized StremioModels.CatalogResponse read(String key, long now) {
        try (Cursor rows = getReadableDatabase().query("snapshots",
                new String[]{"stored","expires","max_age","length(payload)","payload"},
                "key=?", new String[]{key}, null, null, null)) {
            if (!rows.moveToFirst() || now < rows.getLong(0) || now >= rows.getLong(1)
                    || rows.getLong(1) - rows.getLong(0) > MetaCatalogCachePolicy.MAX_TTL_MS
                    || rows.getInt(3) <= 0 || rows.getInt(3) > MAX_ROW_BYTES) return null;
            List<StremioModels.MetaPreview> previews = GSON.fromJson(
                    new String(rows.getBlob(4), StandardCharsets.UTF_8), LIST_TYPE);
            int maxAge = rows.getInt(2);
            if (!safe(previews) || maxAge <= 0) return null;
            return new StremioModels.CatalogResponse(previews, maxAge);
        } catch (SQLiteException corrupt) {
            recover();
            return null;
        } catch (RuntimeException invalid) { return null; }
    }

    synchronized void write(String key, StremioModels.CatalogResponse result, long now,
                            long expectedGeneration) {
        if (expectedGeneration != generation || result == null || result.cacheMaxAge == null
                || result.cacheMaxAge <= 0 || result.metaPublicCacheExpiresAtMs <= now
                || result.metaPublicCacheExpiresAtMs - now > MetaCatalogCachePolicy.MAX_TTL_MS
                || !safe(result.metas)) return;
        byte[] bytes = GSON.toJson(result.metas, LIST_TYPE).getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_ROW_BYTES) return;
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete("snapshots", "expires<=? OR stored>?", new String[]{
                        Long.toString(now), Long.toString(now)});
                ContentValues values = new ContentValues();
                values.put("key", key); values.put("stored", now);
                values.put("expires", result.metaPublicCacheExpiresAtMs);
                values.put("max_age", result.cacheMaxAge); values.put("payload", bytes);
                db.insertWithOnConflict("snapshots", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                ArrayList<String> evict = new ArrayList<>();
                long total = 0;
                int count = 0;
                try (Cursor rows = db.rawQuery("SELECT key,length(payload) FROM snapshots "
                        + "ORDER BY stored DESC,key", null)) {
                    while (rows.moveToNext()) {
                        total += rows.getLong(1);
                        if (++count > MAX_ROWS || total > MAX_TOTAL_BYTES) evict.add(rows.getString(0));
                    }
                }
                for (String old : evict) db.delete("snapshots", "key=?", new String[]{old});
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        } catch (SQLiteException corrupt) { recover(); }
    }

    private static boolean safe(List<StremioModels.MetaPreview> previews) {
        return previews != null && !previews.isEmpty() && previews.size() <= 100
                && previews.stream().allMatch(MetaCatalogCachePolicy::safePreview);
    }

    synchronized void clear() {
        generation++;
        try { getWritableDatabase().delete("snapshots", null, null); }
        catch (SQLiteException corrupt) { recover(); }
    }

    private void recover() {
        generation++;
        try { close(); context.deleteDatabase(dbName); }
        catch (RuntimeException ignored) { /* Disposable cache: callers use live providers. */ }
    }
}
