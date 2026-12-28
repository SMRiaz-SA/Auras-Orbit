package com.auras.orbit.metadata.store;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;

import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.metadata.TitleCatalogRecord;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Disposable, metadata-only, Android-owned cache. This database is intentionally separate
 * from the durable Library and from explicitly accepted user identity/correction records.
 * Never save plugin callbacks, episode.data, URLs to playback, cookies, headers or credentials.
 * Run writes/maintenance on a worker, never Android's UI thread.
 */
public final class OrbitMetadataCacheDatabase extends SQLiteOpenHelper {
    public static final String DATABASE_NAME = "orbit_metadata_cache.db";
    public static final int SCHEMA_VERSION = 3;
    private static final long FRESH_MS = 6L * 60 * 60_000L;
    private static final long STALE_MS = 7L * 24 * 60 * 60_000L;
    private static final long RETAIN_MS = 30L * 24 * 60 * 60_000L;
    private static final int MAX_SNAPSHOTS = 2500;
    private static final long MAX_BYTES = 8L * 1024L * 1024L;
    private static final long EPISODE_ARTWORK_RETAIN_MS = 30L * 24 * 60 * 60_000L;
    private static final int MAX_EPISODE_ARTWORK_SNAPSHOTS = 1000;
    private static final long MAX_EPISODE_ARTWORK_BYTES = 4L * 1024L * 1024L;
    private static final long PROVIDER_CATALOG_IDENTITY_TTL_MS = 7L * 24 * 60 * 60_000L;
    private static final long PROVIDER_CATALOG_MISS_TTL_MS = 24L * 60 * 60_000L;
    private static final int MAX_PROVIDER_CATALOG_IDENTITIES = 2500;
    private static final int MAX_CATALOG_TITLES = 2500;
    private static final long MAX_CATALOG_BYTES = 8L * 1024L * 1024L;
    private static final int CATALOG_FIELD_OVERHEAD = 256;
    // A long-lived WAL reader can pin old frames despite the logical row quotas.
    // Optional metadata must yield rather than consuming unbounded disk space.
    private static final long WAL_SOFT_LIMIT_BYTES = 32L * 1024L * 1024L;

    private static boolean admitDisposableWrite(SQLiteDatabase db) {
        if (!db.isWriteAheadLoggingEnabled()
                || new java.io.File(db.getPath() + "-wal").length() < WAL_SOFT_LIMIT_BYTES)
            return true;
        // PASSIVE never waits for a pinned reader. Only resume after all existing
        // frames are checkpointable; do not block the serialized user-decision lane.
        try (Cursor result = db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null)) {
            return result.moveToFirst() && result.getInt(0) == 0
                    && result.getInt(1) >= 0 && result.getInt(2) >= result.getInt(1);
        } catch (android.database.sqlite.SQLiteDatabaseCorruptException corrupt) {
            throw corrupt;
        } catch (RuntimeException unavailable) {
            return false; // Disposable write is retryable; no durable decisions are touched.
        }
    }
    // Only changed under this helper's lock, after a successful transaction.
    private int catalogTitlesRemaining;
    private long catalogBytesRemaining;

    public static final class Display {
        public final String title;
        public final String synopsis;
        public final String year;
        public final String posterUrl;
        public final boolean fresh;
        public Display(String title, String synopsis, String year, String posterUrl, boolean fresh) {
            this.title = title; this.synopsis = synopsis; this.year = year;
            this.posterUrl = posterUrl; this.fresh = fresh;
        }
    }

    /** Disposable exact external-ID match; never contains provider action or URL data. */
    public static final class ProviderCatalogIdentity {
        public final String imdbId;
        public final String mediaKind;
        /** Zero means a valid lookup completed without one unambiguous result. */
        public final int catalogId;
        public final long expiresAtMs;
        public ProviderCatalogIdentity(String imdbId, String mediaKind, int catalogId,
                                       long expiresAtMs) {
            this.imdbId = imdbId;
            this.mediaKind = mediaKind;
            this.catalogId = catalogId;
            this.expiresAtMs = expiresAtMs;
        }
        public boolean matched() { return catalogId > 0; }
    }

    public OrbitMetadataCacheDatabase(Context context) {
        super(context, DATABASE_NAME, null, SCHEMA_VERSION);
        setWriteAheadLoggingEnabled(true);
    }

    /** Reset ONLY disposable catalog/display cache after a confirmed SQLite corruption. */
    public synchronized boolean recoverCorruptCache(Context context) {
        if (context == null) return false;
        catalogTitlesRemaining = 0;
        catalogBytesRemaining = 0;
        try {
            close(); // Also closes the WAL connection before deleting the cache database.
            context.deleteDatabase(DATABASE_NAME);
            getWritableDatabase(); // Recreates the schema; no Library or user decisions touched.
            return true;
        } catch (RuntimeException cannotRebuild) {
            return false;
        }
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE source_display ("
                + "source_key TEXT PRIMARY KEY NOT NULL CHECK(length(source_key)=64),"
                + "profile_scope TEXT NOT NULL CHECK(length(profile_scope)=64),"
                + "provider_scope TEXT NOT NULL CHECK(length(provider_scope)=64),"
                + "kind TEXT NOT NULL CHECK(kind IN ('MOVIE','SERIES','LIVE','UNKNOWN')) ,"
                + "title TEXT NOT NULL CHECK(length(title) BETWEEN 1 AND 1024),"
                + "synopsis TEXT NOT NULL DEFAULT '' CHECK(length(synopsis)<=24000),"
                + "year TEXT NOT NULL DEFAULT '' CHECK(length(year)<=16),"
                + "poster_url_public TEXT NOT NULL DEFAULT '' CHECK(length(poster_url_public)<=2048),"
                + "fetched_ms INTEGER NOT NULL, fresh_until_ms INTEGER NOT NULL,"
                + "stale_until_ms INTEGER NOT NULL, retain_until_ms INTEGER NOT NULL,"
                + "measured_bytes INTEGER NOT NULL CHECK(measured_bytes>0),"
                + "CHECK(fetched_ms<=fresh_until_ms AND fresh_until_ms<=stale_until_ms "
                + "AND stale_until_ms<=retain_until_ms))");
        db.execSQL("CREATE INDEX source_display_profile ON source_display(profile_scope,provider_scope)");
        db.execSQL("CREATE INDEX source_display_retention ON source_display(retain_until_ms)");
        db.execSQL("CREATE TABLE catalog_field ("
                + "catalog_scope TEXT NOT NULL CHECK(length(catalog_scope)=64),"
                + "field TEXT NOT NULL CHECK(field IN ('title','synopsis','year','genre','cast',"
                + "'backdrop','poster','rating','release_date','language','original_title')) ,"
                + "origin TEXT NOT NULL CHECK(origin IN ('TMDB','JELLYFIN_PUBLIC','OTHER_CATALOG')) ,"
                + "locale TEXT NOT NULL DEFAULT '' CHECK(length(locale)<=32),"
                + "value TEXT NOT NULL CHECK(length(value)<=24000),"
                + "source_ref TEXT NOT NULL CHECK(length(source_ref) BETWEEN 1 AND 256),"
                + "verified_at_ms INTEGER NOT NULL, expires_at_ms INTEGER NOT NULL,"
                + "PRIMARY KEY(catalog_scope,field,origin,locale,source_ref))");
        db.execSQL("CREATE INDEX catalog_expiry ON catalog_field(expires_at_ms)");
        createProviderCatalogIdentityTable(db);
        createEpisodeArtworkTables(db);
    }

    private static void createProviderCatalogIdentityTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS provider_catalog_identity ("
                + "source_key TEXT PRIMARY KEY NOT NULL CHECK(length(source_key)=64),"
                + "profile_scope TEXT NOT NULL CHECK(length(profile_scope)=64),"
                + "provider_scope TEXT NOT NULL CHECK(length(provider_scope)=64),"
                + "stable_id_hash TEXT NOT NULL CHECK(length(stable_id_hash)=64),"
                + "imdb_id TEXT NOT NULL CHECK(length(imdb_id) BETWEEN 9 AND 10),"
                + "media_kind TEXT NOT NULL CHECK(media_kind IN ('MOVIE','SERIES')) ,"
                + "catalog_id INTEGER NOT NULL CHECK(catalog_id>=0),"
                + "resolved_ms INTEGER NOT NULL, expires_at_ms INTEGER NOT NULL CHECK(expires_at_ms>resolved_ms))");
        db.execSQL("CREATE INDEX IF NOT EXISTS provider_catalog_identity_profile "
                + "ON provider_catalog_identity(profile_scope,provider_scope)");
        db.execSQL("CREATE INDEX IF NOT EXISTS provider_catalog_identity_expiry "
                + "ON provider_catalog_identity(expires_at_ms)");
    }

    private static void createEpisodeArtworkTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS episode_artwork_snapshot ("
                + "source_key TEXT NOT NULL CHECK(length(source_key)=64),"
                + "catalog_id INTEGER NOT NULL CHECK(catalog_id>0),"
                + "profile_scope TEXT NOT NULL CHECK(length(profile_scope)=64),"
                + "fetched_ms INTEGER NOT NULL, retain_until_ms INTEGER NOT NULL,"
                + "measured_bytes INTEGER NOT NULL CHECK(measured_bytes>0),"
                + "PRIMARY KEY(source_key,catalog_id))");
        db.execSQL("CREATE INDEX IF NOT EXISTS episode_artwork_retention "
                + "ON episode_artwork_snapshot(retain_until_ms)");
        db.execSQL("CREATE TABLE IF NOT EXISTS episode_artwork_item ("
                + "source_key TEXT NOT NULL, catalog_id INTEGER NOT NULL,"
                + "season_number INTEGER NOT NULL CHECK(season_number BETWEEN 0 AND 999),"
                + "episode_number INTEGER NOT NULL CHECK(episode_number BETWEEN 1 AND 9999),"
                + "still_url_public TEXT NOT NULL CHECK(length(still_url_public)<=2048),"
                + "PRIMARY KEY(source_key,catalog_id,season_number,episode_number),"
                + "FOREIGN KEY(source_key,catalog_id) REFERENCES episode_artwork_snapshot(source_key,catalog_id) ON DELETE CASCADE)");
    }

    /** Additive only within the disposable cache; Library and user decisions stay separate. */
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion >= newVersion) return;
        if (oldVersion < 2) createEpisodeArtworkTables(db);
        if (oldVersion < 3) createProviderCatalogIdentityTable(db);
    }

    /** Store a short-lived exact IMDb-to-TMDB lookup keyed only by safe provider identity. */
    public synchronized void saveProviderCatalogIdentity(String profileId, String providerId,
            String stableId, String imdbId, String mediaKind, int catalogId, long nowMs) {
        if (profileId == null || providerId == null || stableId == null
                || !isValidImdbId(imdbId)
                || !("MOVIE".equals(mediaKind) || "SERIES".equals(mediaKind))
                || catalogId < 0) return;
        long ttl = catalogId > 0 ? PROVIDER_CATALOG_IDENTITY_TTL_MS
                : PROVIDER_CATALOG_MISS_TTL_MS;
        String source = stableSourceKey(profileId, providerId, stableId);
        ContentValues row = new ContentValues();
        row.put("source_key", source);
        row.put("profile_scope", digest(profileId));
        row.put("provider_scope", digest(providerId));
        row.put("stable_id_hash", digest(stableId));
        row.put("imdb_id", imdbId);
        row.put("media_kind", mediaKind);
        row.put("catalog_id", catalogId);
        row.put("resolved_ms", nowMs);
        row.put("expires_at_ms", nowMs + ttl);
        SQLiteDatabase db = getWritableDatabase();
        if (!admitDisposableWrite(db)) return;
        db.beginTransaction();
        Throwable primaryFailure = null;
        try {
            db.insertWithOnConflict("provider_catalog_identity", null, row,
                    SQLiteDatabase.CONFLICT_REPLACE);
            pruneProviderCatalogIdentitiesLocked(db, nowMs);
            db.setTransactionSuccessful();
        } catch (RuntimeException | Error failure) {
            primaryFailure = failure;
            throw failure;
        } finally { endTransactionPreservingFailure(db, primaryFailure); }
    }

    /** Returns only an unexpired match for the same provider identity, IMDb ID and media kind. */
    public ProviderCatalogIdentity readProviderCatalogIdentity(String profileId,
            String providerId, String stableId, String imdbId, String mediaKind, long nowMs) {
        if (profileId == null || providerId == null || stableId == null
                || !isValidImdbId(imdbId)
                || !("MOVIE".equals(mediaKind) || "SERIES".equals(mediaKind))) return null;
        String source = stableSourceKey(profileId, providerId, stableId);
        try (Cursor cursor = getReadableDatabase().query("provider_catalog_identity",
                new String[]{"imdb_id", "media_kind", "catalog_id", "expires_at_ms"},
                "source_key=? AND expires_at_ms>=?", new String[]{source, Long.toString(nowMs)},
                null, null, null, "1")) {
            if (!cursor.moveToFirst() || !imdbId.equals(cursor.getString(0))
                    || !mediaKind.equals(cursor.getString(1))) return null;
            return new ProviderCatalogIdentity(cursor.getString(0), cursor.getString(1),
                    cursor.getInt(2), cursor.getLong(3));
        }
    }

    /** Cache-only card lookup when the provider listing does not expose its IMDb ID. */
    public ProviderCatalogIdentity readProviderCatalogIdentity(String profileId,
            String providerId, String stableId, String mediaKind, long nowMs) {
        if (profileId == null || providerId == null || stableId == null
                || !("MOVIE".equals(mediaKind) || "SERIES".equals(mediaKind))) return null;
        String source = stableSourceKey(profileId, providerId, stableId);
        try (Cursor cursor = getReadableDatabase().query("provider_catalog_identity",
                new String[]{"imdb_id", "media_kind", "catalog_id", "expires_at_ms"},
                "source_key=? AND expires_at_ms>=?", new String[]{source, Long.toString(nowMs)},
                null, null, null, "1")) {
            if (!cursor.moveToFirst() || !mediaKind.equals(cursor.getString(1))) return null;
            return new ProviderCatalogIdentity(cursor.getString(0), cursor.getString(1),
                    cursor.getInt(2), cursor.getLong(3));
        }
    }

    private static boolean isValidImdbId(String value) {
        return value != null && value.matches("tt[0-9]{7,8}");
    }

    private static void pruneProviderCatalogIdentitiesLocked(SQLiteDatabase db, long nowMs) {
        db.delete("provider_catalog_identity", "expires_at_ms<?",
                new String[]{Long.toString(nowMs)});
        try (Cursor rows = db.rawQuery("SELECT COUNT(*) FROM provider_catalog_identity", null)) {
            if (!rows.moveToFirst() || rows.getLong(0) <= MAX_PROVIDER_CATALOG_IDENTITIES) return;
        }
        db.execSQL("DELETE FROM provider_catalog_identity WHERE source_key IN ("
                + "SELECT source_key FROM provider_catalog_identity ORDER BY resolved_ms ASC "
                + "LIMIT MAX(0,(SELECT COUNT(*) FROM provider_catalog_identity)-?))",
                new Object[]{MAX_PROVIDER_CATALOG_IDENTITIES});
    }

    private static String stableSourceKey(String profileId, String providerId, String stableId) {
        return digest(lengthDelimited(profileId, providerId, stableId));
    }

    /** An untrusted provider's content is never persisted beyond a safe display projection. */
    public synchronized void saveProviderDisplay(String profileId, String providerId, MediaItem seed,
            MediaItem details, long nowMs) {
        if (seed == null || details == null || profileId == null || providerId == null
                || profileId.isEmpty() || providerId.isEmpty() || !seed.stableId.equals(details.stableId)) return;
        String title = safe(details.title, 1024);
        if (title.isEmpty()) return;
        String synopsis = safe(details.overview, 24000);
        String year = safe(details.year, 16);
        String poster = verifiedPublicArtwork(details.posterUrl);
        long measured = Math.max(1L, 2L * (title.length() + synopsis.length()
                + year.length() + poster.length()) + 512L);
        ContentValues row = new ContentValues();
        row.put("source_key", sourceKey(profileId, providerId, seed.stableId, seed.detailUrl));
        row.put("profile_scope", digest(profileId));
        row.put("provider_scope", digest(providerId));
        row.put("kind", details.kind.name());
        row.put("title", title);
        row.put("synopsis", synopsis);
        row.put("year", year);
        row.put("poster_url_public", poster);
        row.put("fetched_ms", nowMs);
        row.put("fresh_until_ms", nowMs + FRESH_MS);
        row.put("stale_until_ms", nowMs + STALE_MS);
        row.put("retain_until_ms", nowMs + RETAIN_MS);
        row.put("measured_bytes", measured);
        SQLiteDatabase db = getWritableDatabase();
        if (!admitDisposableWrite(db)) return;
        db.beginTransaction();
        Throwable primaryFailure = null;
        try {
            db.insertWithOnConflict("source_display", null, row, SQLiteDatabase.CONFLICT_REPLACE);
            pruneLocked(db, nowMs);
            db.setTransactionSuccessful();
        } catch (RuntimeException | Error failure) {
            primaryFailure = failure;
            throw failure;
        } finally { endTransactionPreservingFailure(db, primaryFailure); }
    }

    /** Display-only stale reads; never used to authorize Play or provider availability. */
    public Display readProviderDisplay(String profileId, String providerId, MediaItem seed, long nowMs) {
        if (seed == null || profileId == null || providerId == null) return null;
        String key = sourceKey(profileId, providerId, seed.stableId, seed.detailUrl);
        try (Cursor cursor = getReadableDatabase().query("source_display",
                new String[]{"title","synopsis","year","poster_url_public","fresh_until_ms"},
                "source_key=? AND retain_until_ms>=?", new String[]{key, Long.toString(nowMs)},
                null, null, null, "1")) {
            if (!cursor.moveToFirst()) return null;
            return new Display(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                    cursor.getString(3), nowMs <= cursor.getLong(4));
        }
    }

    /** Public, disposable catalog display fields; scoped by typed TMDB ID, not plugin URL. */
    public synchronized void saveCatalogTitle(TitleCatalogRecord title, long nowMs) {
        if (title == null || title.title.isEmpty()) return;
        // Charge even replacements in full. This can only underestimate available space.
        int titlesRemaining = catalogTitlesRemaining - 1;
        long bytesRemaining = catalogBytesRemaining;
        String scope = digest("TMDB:" + title.kind + ":" + title.catalogId);
        String ref = "tmdb:" + title.kind.toLowerCase(Locale.ROOT) + ":" + title.catalogId;
        SQLiteDatabase db = getWritableDatabase();
        if (!admitDisposableWrite(db)) return;
        db.beginTransaction();
        Throwable primaryFailure = null;
        try {
            String[][] fields = {{"title", title.title}, {"synopsis", title.synopsis},
                    {"year", title.year}, {"poster", title.posterUrl},
                    {"backdrop", title.backdropUrl}};
            // A refresh is a complete snapshot. Missing artwork or text must disappear too.
            db.delete("catalog_field", "catalog_scope=? AND source_ref=? AND origin='TMDB' "
                    + "AND locale='en-US'", new String[]{scope, ref});
            for (String[] field : fields) {
                if (field[1].isEmpty()) continue;
                bytesRemaining -= field[1].getBytes(StandardCharsets.UTF_8).length + CATALOG_FIELD_OVERHEAD;
                ContentValues values = new ContentValues();
                values.put("catalog_scope", scope);
                values.put("field", field[0]);
                values.put("origin", "TMDB");
                values.put("locale", "en-US");
                values.put("value", field[1]);
                values.put("source_ref", ref);
                values.put("verified_at_ms", nowMs);
                values.put("expires_at_ms", nowMs + 7L * 24 * 60 * 60_000L);
                db.insertOrThrow("catalog_field", null, values);
            }
            db.delete("catalog_field", "expires_at_ms<?", new String[]{Long.toString(nowMs)});
            if (titlesRemaining < 0 || bytesRemaining < 0) {
                // Inventory on first write and when the conservative allowance runs out.
                // Leave 10% free after eviction to amortize the scan across subsequent writes.
                titlesRemaining = MAX_CATALOG_TITLES;
                bytesRemaining = MAX_CATALOG_BYTES;
                ArrayList<String> evict = new ArrayList<>();
                try (Cursor rows = db.rawQuery("SELECT catalog_scope, SUM(length(CAST(value AS BLOB))), "
                        + "COUNT(*) FROM catalog_field GROUP BY catalog_scope "
                        + "ORDER BY MAX(verified_at_ms) DESC, catalog_scope=? DESC, catalog_scope",
                        new String[]{scope})) {
                    while (rows.moveToNext()) {
                        long cost = rows.getLong(1) + rows.getLong(2) * CATALOG_FIELD_OVERHEAD;
                        if (!evict.isEmpty() || titlesRemaining <= MAX_CATALOG_TITLES / 10
                                || bytesRemaining - cost < MAX_CATALOG_BYTES / 10) {
                            evict.add(rows.getString(0));
                        } else {
                            titlesRemaining--;
                            bytesRemaining -= cost;
                        }
                    }
                }
                for (String expired : evict) {
                    db.delete("catalog_field", "catalog_scope=?", new String[]{expired});
                }
            }
            db.setTransactionSuccessful();
        } catch (RuntimeException | Error failure) {
            primaryFailure = failure;
            throw failure;
        } finally { endTransactionPreservingFailure(db, primaryFailure); }
        catalogTitlesRemaining = titlesRemaining;
        catalogBytesRemaining = bytesRemaining;
    }

    public TitleCatalogRecord readCatalogTitle(int catalogId, String mediaKind, long nowMs) {
        if (catalogId <= 0 || !("MOVIE".equals(mediaKind) || "SERIES".equals(mediaKind))) return null;
        String scope = digest("TMDB:" + mediaKind + ":" + catalogId);
        String ref = "tmdb:" + mediaKind.toLowerCase(Locale.ROOT) + ":" + catalogId;
        String title = "", synopsis = "", year = "", poster = "", backdrop = "";
        try (Cursor cursor = getReadableDatabase().query("catalog_field",
                new String[]{"field", "value"},
                "catalog_scope=? AND source_ref=? AND origin='TMDB' AND locale='en-US' AND expires_at_ms>=?",
                new String[]{scope, ref, Long.toString(nowMs)}, null, null, null)) {
            while (cursor.moveToNext()) {
                String field = cursor.getString(0), value = cursor.getString(1);
                if ("title".equals(field)) title = value;
                else if ("synopsis".equals(field)) synopsis = value;
                else if ("year".equals(field)) year = value;
                else if ("poster".equals(field)) poster = value;
                else if ("backdrop".equals(field)) backdrop = value;
            }
        }
        return title.isEmpty() ? null : new TitleCatalogRecord(catalogId, mediaKind,
                title, synopsis, year, poster, backdrop);
    }

    /** Cached public TMDB still URLs keyed only by an exact saved provider title and TMDB ID. */
    public Map<Long, String> readEpisodeArtwork(String profileId, String providerId,
            MediaItem seed, int catalogId, long nowMs) {
        if (seed == null || profileId == null || providerId == null || catalogId <= 0) return null;
        String source = sourceKey(profileId, providerId, seed.stableId, seed.detailUrl);
        try (Cursor snapshot = getReadableDatabase().query("episode_artwork_snapshot",
                new String[]{"retain_until_ms"},
                "source_key=? AND catalog_id=?", new String[]{source, Integer.toString(catalogId)},
                null, null, null, "1")) {
            if (!snapshot.moveToFirst() || snapshot.getLong(0) < nowMs) return null;
        }
        HashMap<Long, String> artwork = new HashMap<>();
        try (Cursor rows = getReadableDatabase().query("episode_artwork_item",
                new String[]{"season_number", "episode_number", "still_url_public"},
                "source_key=? AND catalog_id=?", new String[]{source, Integer.toString(catalogId)},
                null, null, null)) {
            while (rows.moveToNext()) {
                String url = verifiedPublicArtwork(rows.getString(2));
                if (url.isEmpty()) continue;
                long key = ((long) rows.getInt(0) << 32)
                        | (rows.getInt(1) & 0xffffffffL);
                artwork.put(key, url);
            }
        }
        return Collections.unmodifiableMap(artwork);
    }

    /** Stores only public still URLs; no episode payload or provider action data is persisted. */
    public synchronized void saveEpisodeArtwork(String profileId, String providerId, MediaItem seed,
            int catalogId, Map<Long, String> artwork, long nowMs) {
        if (seed == null || profileId == null || providerId == null || catalogId <= 0
                || artwork == null || artwork.size() > 5000) return;
        String source = sourceKey(profileId, providerId, seed.stableId, seed.detailUrl);
        long measured = 256L;
        HashMap<Long, String> accepted = new HashMap<>();
        for (Map.Entry<Long, String> item : artwork.entrySet()) {
            long key = item.getKey() == null ? -1L : item.getKey();
            int season = (int) (key >>> 32);
            int episode = (int) key;
            String url = verifiedPublicArtwork(item.getValue());
            if (season < 0 || season > 999 || episode < 1 || episode > 9999 || url.isEmpty()) continue;
            accepted.put(key, url);
            measured += 2L * url.length() + 96L;
        }
        ContentValues snapshot = new ContentValues();
        snapshot.put("source_key", source);
        snapshot.put("catalog_id", catalogId);
        snapshot.put("profile_scope", digest(profileId));
        snapshot.put("fetched_ms", nowMs);
        snapshot.put("retain_until_ms", nowMs + EPISODE_ARTWORK_RETAIN_MS);
        snapshot.put("measured_bytes", measured);
        SQLiteDatabase db = getWritableDatabase();
        if (!admitDisposableWrite(db)) return;
        db.beginTransaction();
        Throwable primaryFailure = null;
        try {
            db.delete("episode_artwork_snapshot", "source_key=? AND catalog_id=?",
                    new String[]{source, Integer.toString(catalogId)});
            db.insertOrThrow("episode_artwork_snapshot", null, snapshot);
            for (Map.Entry<Long, String> item : accepted.entrySet()) {
                long key = item.getKey();
                ContentValues row = new ContentValues();
                row.put("source_key", source);
                row.put("catalog_id", catalogId);
                row.put("season_number", (int) (key >>> 32));
                row.put("episode_number", (int) key);
                row.put("still_url_public", item.getValue());
                db.insertOrThrow("episode_artwork_item", null, row);
            }
            pruneEpisodeArtworkLocked(db, nowMs);
            db.setTransactionSuccessful();
        } catch (RuntimeException | Error failure) {
            primaryFailure = failure;
            throw failure;
        } finally { endTransactionPreservingFailure(db, primaryFailure); }
    }

    private static void pruneEpisodeArtworkLocked(SQLiteDatabase db, long nowMs) {
        db.delete("episode_artwork_snapshot", "retain_until_ms<?", new String[]{Long.toString(nowMs)});
        try (Cursor stats = db.rawQuery("SELECT COUNT(*), COALESCE(SUM(measured_bytes),0) "
                + "FROM episode_artwork_snapshot", null)) {
            if (!stats.moveToFirst()) return;
            long count = stats.getLong(0), bytes = stats.getLong(1);
            if (count <= MAX_EPISODE_ARTWORK_SNAPSHOTS && bytes <= MAX_EPISODE_ARTWORK_BYTES) return;
            try (Cursor oldest = db.rawQuery("SELECT source_key,catalog_id,measured_bytes "
                    + "FROM episode_artwork_snapshot ORDER BY fetched_ms ASC", null)) {
                while ((count > MAX_EPISODE_ARTWORK_SNAPSHOTS
                        || bytes > MAX_EPISODE_ARTWORK_BYTES) && oldest.moveToNext()) {
                    db.delete("episode_artwork_snapshot", "source_key=? AND catalog_id=?",
                            new String[]{oldest.getString(0), Integer.toString(oldest.getInt(1))});
                    bytes -= oldest.getLong(2);
                    count--;
                }
            }
        }
    }

    public synchronized void resetCacheOnly() {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        Throwable primaryFailure = null;
        try {
            db.delete("catalog_field", null, null);
            db.delete("source_display", null, null);
            db.delete("provider_catalog_identity", null, null);
            db.delete("episode_artwork_item", null, null);
            db.delete("episode_artwork_snapshot", null, null);
            db.setTransactionSuccessful();
        } catch (RuntimeException | Error failure) {
            primaryFailure = failure;
            throw failure;
        } finally { endTransactionPreservingFailure(db, primaryFailure); }
        catalogTitlesRemaining = MAX_CATALOG_TITLES;
        catalogBytesRemaining = MAX_CATALOG_BYTES;
    }

    private static void endTransactionPreservingFailure(SQLiteDatabase db, Throwable primaryFailure) {
        try {
            db.endTransaction();
        } catch (RuntimeException | Error cleanupFailure) {
            if (primaryFailure == null) throw cleanupFailure;
            if (cleanupFailure != primaryFailure) primaryFailure.addSuppressed(cleanupFailure);
        }
    }

    public void clearProfile(String profileId) {
        if (profileId == null) return;
        getWritableDatabase().delete("source_display", "profile_scope=?",
                new String[]{digest(profileId)});
        getWritableDatabase().delete("provider_catalog_identity", "profile_scope=?",
                new String[]{digest(profileId)});
        getWritableDatabase().delete("episode_artwork_snapshot", "profile_scope=?",
                new String[]{digest(profileId)});
    }

    private static void pruneLocked(SQLiteDatabase db, long now) {
        db.delete("source_display", "retain_until_ms < ?", new String[]{Long.toString(now)});
        db.delete("catalog_field", "expires_at_ms < ?", new String[]{Long.toString(now)});
        pruneProviderCatalogIdentitiesLocked(db, now);
        // Both quota decisions are against actual stored text estimates, independent of UI paging.
        try (Cursor stats = db.rawQuery("SELECT COUNT(*), COALESCE(SUM(measured_bytes),0) FROM source_display", null)) {
            if (!stats.moveToFirst()) return;
            long count = stats.getLong(0), bytes = stats.getLong(1);
            if (count <= MAX_SNAPSHOTS && bytes <= MAX_BYTES) return;
            try (Cursor oldest = db.rawQuery("SELECT source_key,measured_bytes FROM source_display "
                    + "ORDER BY fetched_ms ASC", null)) {
                while ((count > MAX_SNAPSHOTS || bytes > MAX_BYTES) && oldest.moveToNext()) {
                    db.delete("source_display", "source_key=?", new String[]{oldest.getString(0)});
                    bytes -= oldest.getLong(1); count--;
                }
            }
        }
    }

    public static String sourceKey(String profile, String provider, String stableId, String detailUrl) {
        return digest(lengthDelimited(profile, provider, stableId, detailUrl));
    }

    private static String lengthDelimited(String... fields) {
        StringBuilder out = new StringBuilder();
        for (String f : fields) {
            String value = f == null ? "" : f;
            out.append(value.length()).append(':').append(value);
        }
        return out.toString();
    }

    private static String digest(String input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            String hex = "0123456789abcdef";
            for (byte b : hash) sb.append(hex.charAt((b & 255) >>> 4)).append(hex.charAt(b & 15));
            return sb.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static String safe(String s, int max) {
        if (s == null) return "";
        String normalized = s.trim();
        // Reject instead of silently truncating metadata facts (provider output is unaffected).
        return normalized.length() > max ? "" : normalized;
    }

    /** Unknown provider poster URLs could embed signed credentials even in the path. */
    private static String verifiedPublicArtwork(String raw) {
        if (raw == null || raw.length() > 2048) return "";
        try {
            Uri uri = Uri.parse(raw);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                    || uri.getEncodedQuery() != null || uri.getEncodedFragment() != null) return "";
            String host = uri.getHost();
            if (host == null || !host.equalsIgnoreCase("image.tmdb.org")) return "";
            return raw;
        } catch (RuntimeException ignored) { return ""; }
    }
}
