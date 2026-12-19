package com.auras.orbit.tvhome;

import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.media.tv.TvContract;
import android.net.Uri;
import android.util.Log;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.R;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import com.auras.orbit.profile.LocalProfileStore.Profile;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import com.auras.orbit.ui.OrbitShellActivity;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Local, bounded, opt-in projection of existing Orbit data to a compatible launcher. */
public final class TvHomeIntegration {
    private static final String PREFIX = "orbit_tv_";
    private static final Uri WATCH = Uri.parse("content://android.media.tv/watch_next_program");
    private static final Uri PREVIEW = Uri.parse("content://android.media.tv/preview_program");
    private static final Uri CHANNEL = Uri.parse("content://android.media.tv/channel");
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "orbit-tv-home"); t.setDaemon(true); return t;
    });
    private static ScheduledFuture<?> pending;
    private static final Object FEATURED_LOCK = new Object();
    private static ScheduledFuture<?> reconciliationRetry;
    private static int reconciliationAttempts;
    // Accessed only on WORKER, which serializes channel reconciliation.
    private static long logoChannelId = -1;
    private static int logoAttempts;
    private static boolean logoWritten;
    private static boolean browsableRequested;
    private static long logoRetryAfter;
    private TvHomeIntegration() {}
    public static boolean supported(Context c) {
        return c != null
                && c.getPackageManager().hasSystemFeature("android.software.leanback");
    }
    private static volatile boolean shellForeground;
    private static volatile String watchStatus="Not yet checked";
    public static void shellForeground(Context c,boolean foreground) {
        shellForeground=foreground;
        if(foreground) schedule(c);
    }
    private static String launcher(Context c) {
        try {
            android.content.pm.ResolveInfo home=c.getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            return home!=null && home.activityInfo!=null ? home.activityInfo.packageName : "unknown";
        } catch(RuntimeException unavailable) { return "unknown"; }
    }
    public static String watchStatus(Context c,String profile) {
        if(!supported(c))return "Native continuation unavailable on this device";
        if(!enabled(c,profile,false))return "Disabled";
        if(c.getPackageManager().resolveContentProvider("android.media.tv",0)==null)
            return "TV provider unavailable";
        return watchStatus+" (API "+android.os.Build.VERSION.SDK_INT+"; "+launcher(c)+")";
    }
    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("orbit_tv_home_v1", Context.MODE_PRIVATE);
    }
    public static boolean enabled(Context c, String profile, boolean featured) {
        return supported(c) && profile != null && prefs(c).getBoolean((featured ? "featured:" : "watch:") + profile, false);
    }
    public static void setEnabled(Context c, String profile, boolean featured, boolean on) {
        if (!supported(c) || profile == null) return;
        if(featured && enabled(c,profile,true)!=on) clearChannelVerificationBackoff(c);
        prefs(c).edit().putBoolean((featured ? "featured:" : "watch:") + profile, on).apply();
        if(!featured)watchStatus=on?"Publication pending":"Disabled";
        schedule(c);
    }
    private static synchronized String salt(Context c) {
        String salt = prefs(c).getString("salt", "");
        if (salt.isEmpty()) {
            salt = UUID.randomUUID().toString();
            prefs(c).edit().putString("salt", salt).apply();
        }
        return salt;
    }
    private static String key(Context c, String profile, String kind, String provider, String id, String episode) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String s : new String[]{salt(c), profile, kind, provider, id, episode}) {
                byte[] b = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
                md.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array()); md.update(b);
            }
            StringBuilder out = new StringBuilder(PREFIX);
            for (byte b : md.digest()) out.append(String.format(Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
    private static String watchKey(Context c, String p, SavedTitle t) {
        String episode=t.resumeEpisodeId;
        if((episode==null||episode.isEmpty()) && "SERIES".equalsIgnoreCase(t.mediaType))
            episode="season:"+t.resumeSeason+":episode:"+t.resumeEpisodeNumber;
        return key(c, p, "watch", t.sourceId, t.stableId, episode);
    }
    private static boolean eligible(SavedTitle t) {
        return t != null && t.stableId != null && !t.stableId.isEmpty() && t.sourceId != null
            && !t.sourceId.isEmpty() && !"orbit-torrent".equals(t.sourceId)
            && TvHomeContinuationPolicy.eligible(t.mediaType,t.title,t.resumeEpisodeId,
                    t.isNextEpisode(),t.progressMs,t.durationMs,t.updatedAt);
    }
    public static boolean isTvHomeIntent(Intent intent) {
        Uri u = intent == null ? null : intent.getData();
        return u != null && "aurasorbit".equals(u.getScheme()) && "tv-home".equals(u.getHost());
    }
    public static String incomingKey(Intent intent) {
        if (!isTvHomeIntent(intent) || !Intent.ACTION_VIEW.equals(intent.getAction())) return null;
        Uri u = intent.getData();
        if (!"tv-home".equals(u.getEncodedAuthority()) || u.getEncodedQuery()!=null
                || u.getEncodedFragment()!=null || u.getPathSegments().size()!=1) return null;
        String k = u.getLastPathSegment();
        return k != null && k.matches("orbit_tv_[0-9a-f]{64}") && ("/"+k).equals(u.getEncodedPath()) ? k : null;
    }
    private static String intentUri(Context c, String k) {
        // A plain ACTION_VIEW URI matches the exported, strictly validated manifest route.
        return "aurasorbit://tv-home/" + k;
    }
    private static boolean currentProfile(Context c,String profile) {
        if(!(c.getApplicationContext() instanceof OrbitApplication))return false;
        OrbitApplication a=(OrbitApplication)c.getApplicationContext();
        if(a.isArchiveRecoveryBlocked())return false;
        Profile active=a.getLocalProfileStore().getActiveProfile();
        return Objects.equals(profile,active==null?null:active.id);
    }
    public static SavedTitle resolveWatch(Context c, String p, String k) {
        if (!enabled(c,p,false) || k == null || !currentProfile(c,p)) return null;
        OrbitApplication a = (OrbitApplication)c.getApplicationContext();
        int count=0;
        for (SavedTitle t : a.getLocalLibraryStore().getContinueWatching(p,40)) {
            if (!eligible(t)) continue;
            String candidate=watchKey(c,p,t);
            if(dismissed(c,candidate)) continue;
            if(k.equals(candidate)) return t;
            if(++count>=5) break;
        }
        return null;
    }
    public static final class Featured {
        public final String provider;
        public final MediaItem item;
        public final String backdrop, poster, logo, headerOrigin;
        public final Map<String,String> headers;
        private final ArtworkAuth backdropAuth, posterAuth, logoAuth;
        private static final class ArtworkAuth {
            final Map<String,String> headers;
            final String origin;
            ArtworkAuth(Map<String,String> headers,String origin){
                this.headers=headers==null?Collections.emptyMap():headers;
                this.origin=origin;
            }
            static ArtworkAuth forUrl(MediaItem owner,String selected,String original){
                return owner!=null && selected!=null && selected.equals(original)
                        ?new ArtworkAuth(owner.posterHeaders,owner.posterUrl)
                        :new ArtworkAuth(Collections.emptyMap(),"");
            }
        }
        public Featured(String provider, MediaItem item) {
            this(provider,item,item.backgroundPosterUrl,item.posterUrl,item.logoUrl);
        }
        public Featured(String provider, MediaItem item,String backdrop,String poster,String logo) {
            this(provider,item,backdrop,poster,logo,item.posterHeaders,item.posterUrl);
        }
        public Featured(String provider,MediaItem item,String backdrop,String poster,String logo,
                Map<String,String> headers,String headerOrigin){
            this.provider=provider;this.item=item;this.backdrop=backdrop;this.poster=poster;this.logo=logo;
            this.headers=headers==null?Collections.emptyMap():headers;
            this.headerOrigin=headerOrigin;
            this.backdropAuth=this.posterAuth=this.logoAuth=new ArtworkAuth(this.headers,headerOrigin);
        }
        /** A detail response and its preview can carry different artwork credentials. */
        public Featured(String provider,MediaItem item,String backdrop,String poster,String logo,
                MediaItem backdropOwner,MediaItem posterOwner,MediaItem logoOwner){
            this.provider=provider;this.item=item;this.backdrop=backdrop;this.poster=poster;this.logo=logo;
            this.headers=Collections.emptyMap();this.headerOrigin="";
            this.backdropAuth=ArtworkAuth.forUrl(backdropOwner,backdrop,
                    backdropOwner==null?null:backdropOwner.backgroundPosterUrl);
            this.posterAuth=ArtworkAuth.forUrl(posterOwner,poster,posterOwner==null?null:posterOwner.posterUrl);
            this.logoAuth=ArtworkAuth.forUrl(logoOwner,logo,logoOwner==null?null:logoOwner.logoUrl);
        }
    }
    private static JSONArray featured(Context c, String p) {
        try { return new JSONArray(prefs(c).getString("items:"+p,"[]")); }
        catch (JSONException e) { return new JSONArray(); }
    }
    public static void captureFeatured(Context c, String p, List<Featured> items) {
        if (!enabled(c,p,true) || items == null || !currentProfile(c,p)) return;
        synchronized (FEATURED_LOCK) {
        JSONArray previous = featured(c,p);
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (Featured f : items) {
            if(f==null)continue;
            MediaItem t = f.item;
            if (t == null || f.provider == null || t.stableId.isEmpty() || t.title.isEmpty()
                    || t.detailUrl.isEmpty() || t.detailUrl.length()>8192
                    || (t.kind != MediaKind.MOVIE && t.kind != MediaKind.SERIES)
                    || !seen.add(f.provider+"\u001f"+t.stableId)) continue;
            try {
                JSONObject j = new JSONObject();
                j.put("key",key(c,p,"featured",f.provider,t.stableId,""));
                j.put("provider",f.provider); j.put("id",t.stableId); j.put("title",t.title);
                j.put("kind",t.kind.name()); j.put("detail",t.detailUrl);
                j.put("poster",TvHomeArtwork.captureReference(c,p,f.provider,f.poster,
                        com.auras.orbit.artwork.ArtworkRepository.Role.POSTER,f.posterAuth.headers,f.posterAuth.origin));
                j.put("backdrop",TvHomeArtwork.captureReference(c,p,f.provider,f.backdrop,
                        com.auras.orbit.artwork.ArtworkRepository.Role.BACKDROP,f.backdropAuth.headers,f.backdropAuth.origin));
                j.put("logo",TvHomeArtwork.captureReference(c,p,f.provider,f.logo,
                        com.auras.orbit.artwork.ArtworkRepository.Role.LOGO,f.logoAuth.headers,f.logoAuth.origin));
                // A later lightweight Home response must not discard artwork obtained
                // from a validated detail response for this same title.
                JSONObject old = featuredEntry(previous,j.optString("key"),t.detailUrl);
                if(old!=null) {
                    for(String field:new String[]{"backdrop","logo"})
                        if(j.optString(field).isEmpty()&&!old.optString(field).isEmpty())
                            j.put(field,old.optString(field));
                }
                j.put("year",t.year);
                if(t.overview!=null&&!t.overview.trim().isEmpty())
                    j.put("description",t.overview.substring(0,Math.min(240,t.overview.length())));
                if(t.durationMinutes>0&&t.durationMinutes<=1000)j.put("duration",t.durationMinutes*60_000);
                out.put(j);
            } catch (JSONException ignored) {}
            if (out.length()>=8) break;
        }
        String data = out.toString();
        if (!data.equals(prefs(c).getString("items:"+p,"[]"))) {
            prefs(c).edit().putString("items:"+p,data).apply(); schedule(c);
        }
        }
        restoreFeaturedEnrichment(c.getApplicationContext(),p);
    }
    private static JSONObject featuredEntry(JSONArray items,String key,String detail) {
        for(int i=0;i<items.length();i++) {
            JSONObject item=items.optJSONObject(i);
            if(item!=null && key.equals(item.optString("key")) && detail.equals(item.optString("detail")))
                return item;
        }
        return null;
    }
    static boolean needsFeaturedEnrichment(Context c,String profile,String provider,MediaItem seed) {
        if(seed==null||!enabled(c,profile,true)||!currentProfile(c,profile))return false;
        String k=key(c,profile,"featured",provider,seed.stableId,"");
        JSONObject item=featuredEntry(featured(c,profile),k,seed.detailUrl);
        if(item==null||dismissed(c,k))return false;
        String backdrop=item.optString("backdrop"),logo=item.optString("logo");
        return backdrop.isEmpty()||TvHomeArtwork.needsReferenceRefresh(c,profile,provider,backdrop)
                ||logo.isEmpty()||TvHomeArtwork.needsReferenceRefresh(c,profile,provider,logo);
    }
    /** Restore missing launcher artwork without requiring the Home screen to be open. */
    private static void restoreFeaturedEnrichment(Context c,String profile) {
        if(profile==null||!enabled(c,profile,true)||!currentProfile(c,profile))return;
        JSONArray items=featured(c,profile);
        List<Featured> cards=new ArrayList<>();
        for(int i=0;i<items.length()&&cards.size()<8;i++) {
            JSONObject item=items.optJSONObject(i);
            if(item==null||dismissed(c,item.optString("key")))continue;
            try {
                MediaItem seed=new MediaItem(item.getString("id"),item.getString("title"),
                        MediaKind.valueOf(item.getString("kind")),item.getString("detail"),
                        "","", "");
                String provider=item.getString("provider");
                if(needsFeaturedEnrichment(c,profile,provider,seed))
                    cards.add(new Featured(provider,seed,"",item.optString("poster"),item.optString("logo")));
            } catch(JSONException|IllegalArgumentException ignored) {}
        }
        if(!cards.isEmpty())TvHomeFeaturedEnricher.enrich(c,profile,cards);
    }
    /** Accept display artwork only for an unchanged, currently authorized featured title. */
    public static void applyEnrichedFeatured(Context c,String p,String provider,
            MediaItem seed,MediaItem details) {
        synchronized (FEATURED_LOCK) {
        if(seed==null||details==null||provider==null||!currentProfile(c,p)||!enabled(c,p,true)
                ||!seed.stableId.equals(details.stableId)||!seed.detailUrl.equals(details.detailUrl)
                ||!com.auras.orbit.providers.ProviderDetailsKindCompatibility.isCompatible(seed.kind,details.kind))
            return;
        JSONArray items=featured(c,p);
        String k=key(c,p,"featured",provider,seed.stableId,"");
        if(dismissed(c,k))return;
        JSONObject item=featuredEntry(items,k,seed.detailUrl);
        if(item==null||!seed.kind.name().equals(item.optString("kind")))return;
        boolean changed=false;
        try {
            if(item.optString("backdrop").isEmpty()||TvHomeArtwork.needsReferenceRefresh(
                    c,p,provider,item.optString("backdrop"))) {
                String ref=TvHomeArtwork.captureReference(c,p,provider,details.backgroundPosterUrl,
                        com.auras.orbit.artwork.ArtworkRepository.Role.BACKDROP,details.posterHeaders,details.posterUrl);
                if(!ref.isEmpty()){item.put("backdrop",ref);changed=true;}
            }
            if(item.optString("logo").isEmpty()||TvHomeArtwork.needsReferenceRefresh(
                    c,p,provider,item.optString("logo"))) {
                String ref=TvHomeArtwork.captureReference(c,p,provider,details.logoUrl,
                        com.auras.orbit.artwork.ArtworkRepository.Role.LOGO,details.posterHeaders,details.posterUrl);
                if(!ref.isEmpty()){item.put("logo",ref);changed=true;}
            }
            if(changed) {prefs(c).edit().putString("items:"+p,items.toString()).apply();schedule(c);}
        } catch(JSONException ignored) {}
        }
    }
    public static Featured resolveFeatured(Context c, String p, String k) {
        if (!enabled(c,p,true) || k == null || !currentProfile(c,p) || dismissed(c,k)) return null;
        JSONArray arr=featured(c,p);
        for(int i=0;i<arr.length();i++) {
            JSONObject j=arr.optJSONObject(i);
            if(j==null || !k.equals(j.optString("key"))) continue;
            try {
                return new Featured(j.getString("provider"),new MediaItem(j.getString("id"),
                    j.getString("title"),MediaKind.valueOf(j.getString("kind")),j.getString("detail"),
                    "",j.optString("year"),""));
            } catch(Exception ignored) { return null; }
        }
        return null;
    }
    static boolean isArtworkAuthorized(Context c,String profile,String key){
        return resolveWatch(c,profile,key)!=null||resolveFeatured(c,profile,key)!=null;
    }
    private static boolean dismissed(Context c,String k) { return prefs(c).getBoolean("dismiss:"+k,false); }
    public static void captureWatchArtwork(Context c,String profile,SavedTitle t,String backdrop,String poster,String logo) {
        if(!enabled(c,profile,false)||t==null||!currentProfile(c,profile))return;
        try{
            JSONObject j=new JSONObject();
            j.put("backdrop",TvHomeArtwork.captureReference(c,profile,t.sourceId,backdrop,
                    com.auras.orbit.artwork.ArtworkRepository.Role.BACKDROP,Collections.emptyMap(),backdrop));
            String safePoster=TvHomeArtwork.captureReference(c,profile,t.sourceId,poster,
                    com.auras.orbit.artwork.ArtworkRepository.Role.POSTER,Collections.emptyMap(),poster);
            if(!safePoster.isEmpty())j.put("poster",safePoster);
            j.put("logo",TvHomeArtwork.reference(profile,t.sourceId,logo));
            String k="art:"+watchKey(c,profile,t);
            String data=j.toString();
            if(!data.equals(prefs(c).getString(k,""))){
                prefs(c).edit().putString(k,data).putLong("time:"+k,System.currentTimeMillis()).apply();schedule(c);
            }
        }catch(JSONException ignored){}
    }
    private static String firstNonempty(String preferred,String fallback){
        return preferred==null||preferred.trim().isEmpty()?fallback:preferred;
    }
    private static JSONObject watchHints(Context c,String p,SavedTitle t){
        try{return new JSONObject(prefs(c).getString("art:"+watchKey(c,p,t),"{}"));}
        catch(JSONException invalid){return new JSONObject();}
    }
    public static synchronized void schedule(Context context) {
        if (!supported(context)) return;
        Context c=context.getApplicationContext();
        // The immediate worker keeps playback updates responsive. A system job
        // survives ordinary process death while that work is pending.
        if (prefs(c).getBoolean("published",false) || prefs(c).getAll().entrySet().stream()
                .anyMatch(e -> (e.getKey().startsWith("watch:") || e.getKey().startsWith("featured:"))
                        && Boolean.TRUE.equals(e.getValue()))) {
            TvHomePublishJob.schedule(c);
        }
        // Coalesce without pushing the deadline out during sustained progress saves.
        if(pending!=null && !pending.isDone()) return;
        pending=WORKER.schedule(() -> {
            synchronized(TvHomeIntegration.class){pending=null;}
            sync(c);
        },500,TimeUnit.MILLISECONDS);
    }
    static void reconcileFromJob(Context context,java.util.function.Consumer<Boolean> finished) {
        Context c=context.getApplicationContext();
        WORKER.execute(() -> {
            boolean complete=false;
            try { complete=sync(c); } finally { finished.accept(complete); }
        });
    }

    private static ScheduledFuture<?> artworkRetry;
    static synchronized void scheduleArtworkRetry(Context context,long delay){
        if(artworkRetry!=null&&!artworkRetry.isDone())return;
        Context c=context.getApplicationContext();
        artworkRetry=WORKER.schedule(()->{
            synchronized(TvHomeIntegration.class){artworkRetry=null;}
            schedule(c);
        },delay,TimeUnit.MILLISECONDS);
    }

    static void reconcileAfterBoot(Context context,Runnable finished){
        Context c=context.getApplicationContext();
        if(!supported(c)||!prefs(c).getBoolean("published",false)){finished.run();return;}
        WORKER.execute(() -> {try{sync(c);}finally{finished.run();}});
    }
    private static void setBootReconciliation(Context c,boolean enabled){
        android.content.pm.PackageManager pm=c.getPackageManager();
        ComponentName component=new ComponentName(c,TvHomeBootReceiver.class);
        int state=enabled?android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED:
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        if(pm.getComponentEnabledSetting(component)!=state)
            pm.setComponentEnabledSetting(component,state,android.content.pm.PackageManager.DONT_KILL_APP);
    }
    private static ContentValues base(Context c,String k,String title,String poster,boolean episode) {
        ContentValues v=new ContentValues();
        v.put("internal_provider_id",k); v.put("content_id",k);
        v.put("title",title); v.put("type",episode?TvContract.WatchNextPrograms.TYPE_TV_EPISODE:TvContract.WatchNextPrograms.TYPE_MOVIE);
        v.put("poster_art_uri",poster); v.put("poster_art_aspect_ratio",TvContract.WatchNextPrograms.ASPECT_RATIO_16_9);
        v.put("thumbnail_uri",poster);
        v.put("thumbnail_aspect_ratio",TvContract.WatchNextPrograms.ASPECT_RATIO_16_9);
        v.put("intent_uri",intentUri(c,k));
        return v;
    }
    private static final class Row {
        long id; String key; int browsable;
        Row(long id,String key,int browsable){this.id=id;this.key=key;this.browsable=browsable;}
    }
    private static List<Row> rows(Context c,Uri uri) {
        List<Row> result=new ArrayList<>();
        try(Cursor cur=c.getContentResolver().query(uri,new String[]{"_id","internal_provider_id","browsable","package_name"},null,null,null)) {
            if(cur==null) throw new IllegalStateException("TV provider unavailable");
            while(cur.moveToNext()) {
                String k=cur.getString(1);
                if(c.getPackageName().equals(cur.getString(3)) && k!=null && k.startsWith(PREFIX))
                    result.add(new Row(cur.getLong(0),k,cur.getInt(2)));
            }
        }
        return result;
    }
    private static void reconcile(Context c,Uri uri,Map<String,ContentValues> desired) {
        reconcile(c,uri,desired,null,false,false);
    }
    private static void reconcile(Context c,Uri uri,Map<String,ContentValues> desired,
            String profile,boolean checkProfile,boolean expectedEnabled) {
        if(c.getPackageManager().resolveContentProvider("android.media.tv",0)==null)
            throw new IllegalStateException("TV provider unavailable");
        ContentResolver cr=c.getContentResolver();
        TvHomeRowReconciler.reconcile(desired,new TvHomeRowReconciler.Port<ContentValues>() {
            public List<TvHomeRowReconciler.Row> read(){
                List<TvHomeRowReconciler.Row> result=new ArrayList<>();
                for(Row row:rows(c,uri))result.add(new TvHomeRowReconciler.Row(row.id,row.key));
                return result;
            }
            public boolean current(){return !checkProfile||(currentProfile(c,profile)
                    && enabled(c,profile,PREVIEW.equals(uri))==expectedEnabled);}
            public boolean dismissed(String key){return TvHomeIntegration.dismissed(c,key);}
            public void delete(long id){cr.delete(ContentUris.withAppendedId(uri,id),null,null);}
            public boolean same(long id,ContentValues values){
                return sameValues(cr,ContentUris.withAppendedId(uri,id),values);
            }
            public void update(long id,ContentValues values){
                cr.update(ContentUris.withAppendedId(uri,id),values,null,null);
            }
            public void insert(String key,ContentValues values){
                Uri inserted=cr.insert(uri,values);
                if(inserted==null)throw new IllegalStateException("TV insert unconfirmed");
                try(Cursor row=cr.query(inserted,new String[]{"package_name","internal_provider_id"},null,null,null)){
                    if(row==null||!row.moveToFirst()||!c.getPackageName().equals(row.getString(0))
                            ||!key.equals(row.getString(1)))
                        throw new IllegalStateException("TV inserted row ownership unconfirmed");
                }
            }
        });
    }
    private static boolean sameValues(ContentResolver cr, Uri uri, ContentValues values) {
        String[] columns=values.keySet().toArray(new String[0]);
        try(Cursor cursor=cr.query(uri,columns,null,null,null)) {
            if(cursor==null || !cursor.moveToFirst()) throw new IllegalStateException("TV row unavailable");
            for(int i=0;i<columns.length;i++)
                if(!Objects.equals(values.getAsString(columns[i]),cursor.getString(i))) return false;
            return true;
        }
    }
    static ContentValues channelMetadata(Context c) {
        ContentValues v=new ContentValues();
        v.put("type",TvContract.Channels.TYPE_PREVIEW);
        v.put("display_name","Auras Orbit");
        v.put("internal_provider_id",PREFIX+"channel");
        v.put("input_id",TvContract.buildInputId(new ComponentName(c,OrbitShellActivity.class)));
        v.put("app_link_icon_uri","android.resource://"+c.getPackageName()+"/"+c.getApplicationInfo().icon);
        v.put("app_link_intent_uri",new Intent(Intent.ACTION_MAIN).setClass(c,OrbitShellActivity.class)
                .toUri(Intent.URI_INTENT_SCHEME));
        return v;
    }
    private static long channel(Context c,boolean enabled) throws Exception {
        ContentResolver cr=c.getContentResolver();
        long id=-1;
        boolean browsable=false;
        for(Row r:rows(c,CHANNEL)) {
            if(!r.key.equals(PREFIX+"channel")) continue;
            if(!enabled || id!=-1) cr.delete(ContentUris.withAppendedId(CHANNEL,r.id),null,null);
            else { id=r.id; browsable=r.browsable!=0; }
        }
        if(!enabled) {
            return -1;
        }
        if(id!=-1) {
            int owned=0;
            for(Row row:rows(c,CHANNEL))if((PREFIX+"channel").equals(row.key)){
                if(row.id!=id)throw new IllegalStateException("Duplicate channel cleanup unconfirmed");
                owned++;
            }
            if(owned!=1)throw new IllegalStateException("Channel lookup changed during reconciliation");
            // Repair the existing owned .30 channel without resetting launcher preferences.
            Uri existing=ContentUris.withAppendedId(CHANNEL,id);
            ContentValues expected=channelMetadata(c);
            if(!sameValues(cr,existing,expected)) {
                cr.update(existing,expected,null,null);
                if(!sameValues(cr,existing,expected))
                    throw new IllegalStateException("Channel metadata migration unconfirmed");
            }
            clearChannelVerificationBackoff(c);
            if(browsable) {
                logoChannelId=id; browsableRequested=true;
                prefs(c).edit().putLong("requestedChannel",id).apply();
            }
            ensureChannelLogo(c,id);
            return id;
        }
        long now=System.currentTimeMillis();
        // Stop after three unverifiable insertions until the user changes the
        // featured-channel opt-in. The provider may have created foreign rows.
        if(prefs(c).getInt("channelVerifyFailures",0)>=3) return -1;
        long retryAfter=prefs(c).getLong("channelVerifyAfter",0);
        // Bound the wait even if the wall clock has moved backwards.
        if(retryAfter>now && retryAfter-now<=TimeUnit.HOURS.toMillis(1)) return -1;
        ContentValues v=channelMetadata(c);
        Uri inserted;
        try {
            inserted=cr.insert(CHANNEL,v);
        } catch(RuntimeException e) {
            // The provider may have committed before reporting an error.
            deferChannelVerification(c);
            return -1;
        }
        if(inserted==null) {
            deferChannelVerification(c);
            return -1;
        }
        boolean owned=false;
        try(Cursor row=cr.query(inserted,new String[]{"package_name","internal_provider_id"},null,null,null)) {
            if(row!=null && row.moveToFirst()) {
                String actualPackage=row.getString(0);
                boolean expectedKey=(PREFIX+"channel").equals(row.getString(1));
                owned=c.getPackageName().equals(actualPackage) && expectedKey;
                if(!owned) {
                    Log.w("OrbitTvHome","Channel ownership mismatch: package="+actualPackage
                            +" expectedKey="+expectedKey);
                    // A confirmed foreign row cannot be safely deleted or adopted.
                    // Stop inserting until the user changes the channel preference.
                    prefs(c).edit().putInt("channelVerifyFailures",3).apply();
                    return -1;
                }
            } else Log.w("OrbitTvHome","Inserted channel readback unavailable");
            if(owned) id=ContentUris.parseId(inserted);
        } catch(RuntimeException e) {
            owned=false;
            Log.w("OrbitTvHome","Channel ownership unavailable: "+e.getClass().getSimpleName());
        }
        if(!owned) {
            // Some providers return a channel attributed to another package. Never
            // delete or publish against that row, and avoid repeatedly inserting it.
            deferChannelVerification(c);
            return -1;
        }
        clearChannelVerificationBackoff(c);
        ensureChannelLogo(c,id);
        return id;
    }
    private static void clearChannelVerificationBackoff(Context c) {
        SharedPreferences p=prefs(c);
        if(p.contains("channelVerifyAfter") || p.contains("channelVerifyFailures"))
            p.edit().remove("channelVerifyAfter").remove("channelVerifyFailures").apply();
    }
    private static boolean removeChannel(Context c) {
        try {
            channel(c,false);
            for(Row row:rows(c,CHANNEL)) {
                if((PREFIX+"channel").equals(row.key)) return false;
            }
            logoChannelId=-1; logoAttempts=0; logoWritten=false;
            browsableRequested=false; logoRetryAfter=0;
            prefs(c).edit().remove("requestedChannel").apply();
            return true;
        } catch(Exception e) {
            Log.w("OrbitTvHome","Channel cleanup unavailable: "+e.getClass().getSimpleName());
            return false;
        }
    }
    private static void deferChannelVerification(Context c) {
        SharedPreferences p=prefs(c);
        int failures=Math.min(3,p.getInt("channelVerifyFailures",0)+1);
        long delay=TimeUnit.SECONDS.toMillis(failures==1?60:failures==2?300:3600);
        p.edit().putInt("channelVerifyFailures",failures)
                .putLong("channelVerifyAfter",System.currentTimeMillis()+delay).apply();
        Log.w("OrbitTvHome","Channel ownership could not be verified; insertion deferred");
    }
    private static void ensureChannelLogo(Context c,long id) {
        if(logoChannelId!=id) {
            logoChannelId=id; logoAttempts=0; logoWritten=false;
            browsableRequested=false; logoRetryAfter=0;
            long requested=prefs(c).getLong("requestedChannel",-1);
            if(requested==id) browsableRequested=true;
            else if(requested!=-1) prefs(c).edit().remove("requestedChannel").apply();
        }
        if(browsableRequested) return;
        if(logoAttempts>=3) {
            if(android.os.SystemClock.elapsedRealtime()<logoRetryAfter) return;
            logoAttempts=0;
        }
        logoAttempts++;
        try {
            if(!logoWritten) {
                Drawable icon=c.getApplicationInfo().loadIcon(c.getPackageManager());
                Bitmap b=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888);
                try {
                    icon.setBounds(0,0,128,128); icon.draw(new Canvas(b));
                    // TvContract documents an asset descriptor opened in "rw" mode for logo writes.
                    try(AssetFileDescriptor fd=c.getContentResolver().openAssetFileDescriptor(
                            TvContract.buildChannelLogoUri(id),"rw")) {
                        if(fd==null) throw new java.io.FileNotFoundException("No channel logo descriptor");
                        try(OutputStream os=fd.createOutputStream()) {
                            if(!b.compress(Bitmap.CompressFormat.PNG,100,os))
                                throw new java.io.IOException("No channel logo");
                        }
                    }
                } finally {b.recycle();}
                logoWritten=true;
            }
            // Never request visibility from a boot/background reconciliation.
            // The shell schedules another reconciliation on foreground entry.
            if(!shellForeground) { logoAttempts=0; return; }
            // Persist before dispatch to avoid repeatedly requesting user-hidden channels.
            TvHomeChannelVisibility.request(
                    () -> prefs(c).edit().putLong("requestedChannel",id).commit(),
                    () -> {
                        if(!shellForeground)throw new IllegalStateException("Shell no longer foreground");
                        TvContract.requestChannelBrowsable(c,id);
                    },
                    () -> {
                        if (!prefs(c).edit().remove("requestedChannel").commit())
                            throw new IllegalStateException("Could not clear channel visibility request");
                    });
            browsableRequested=true;
        } catch(Exception e) {
            // Keep the valid channel so preview publication can continue. Retry on the
            // serialized worker, which also checks whether the channel is still enabled.
            Log.w("OrbitTvHome","Channel logo or browsable request unavailable: "+e.getClass().getSimpleName()
                    +" (rollback failures: "+e.getSuppressed().length+")");
            if(logoAttempts<3) WORKER.schedule(() -> sync(c.getApplicationContext()),
                    logoAttempts==1?500:2000,TimeUnit.MILLISECONDS);
            else logoRetryAfter=android.os.SystemClock.elapsedRealtime()+60_000;
        }
    }
    // Only the serialized worker accesses this retry state.
    private static void retryReconciliation(Context c) {
        if(reconciliationRetry!=null && !reconciliationRetry.isDone()) return;
        if(reconciliationAttempts>=3) return;
        long delay=new long[]{1000,5000,30000}[reconciliationAttempts++];
        // An unverified insertion may have committed. Wait for its verification
        // backoff before looking again, so a temporary failure can recover without
        // requiring another application event.
        delay=TvHomeRowReconciler.retryDelay(delay,prefs(c).getInt("channelVerifyFailures",0),
                prefs(c).getLong("channelVerifyAfter",0),System.currentTimeMillis());
        reconciliationRetry=WORKER.schedule(() -> {
            reconciliationRetry=null;
            sync(c);
        },delay,TimeUnit.MILLISECONDS);
    }
    private static void clearReconciliationRetry() {
        if(reconciliationRetry!=null) reconciliationRetry.cancel(false);
        reconciliationRetry=null;
        reconciliationAttempts=0;
    }
    private static void requireEmpty(Context c,Uri uri) {
        if(!rows(c,uri).isEmpty()) throw new IllegalStateException("TV cleanup not confirmed");
    }
    /** Only return fixed, app-owned codes. Provider exception messages can contain URLs. */
    private static String failureCode(Throwable error) {
        if(error instanceof SecurityException)return "permission";
        if(error.getClass()==IllegalStateException.class && error.getMessage()!=null) {
            switch(error.getMessage()) {
                case "TV provider unavailable": return "provider-unavailable";
                case "TV row unavailable": return "readback-unavailable";
                case "TV insert unconfirmed": return "insert-unconfirmed";
                case "TV inserted row ownership unconfirmed": return "ownership-unconfirmed";
                case "TV row reconciliation unconfirmed": return "readback-mismatch";
                case "TV row missing after reconciliation": return "row-missing";
                case "TV profile changed": return "profile-changed";
                case "TV reconciliation not confirmed": return "reconciliation-unconfirmed";
            }
        }
        return error.getClass().getSimpleName();
    }
    private static Set<Uri> committedArtworkUris(Context c){
        Set<Uri> result=new HashSet<>();
        for(Uri table:new Uri[]{WATCH,PREVIEW}){
            try(Cursor cur=c.getContentResolver().query(table,
                    new String[]{"package_name","internal_provider_id","poster_art_uri"},null,null,null)){
                if(cur==null)throw new IllegalStateException("TV art read-back unavailable");
                while(cur.moveToNext()){
                    if(!c.getPackageName().equals(cur.getString(0))||cur.getString(1)==null
                            ||!cur.getString(1).startsWith(PREFIX)||cur.getString(2)==null)continue;
                    Uri uri=Uri.parse(cur.getString(2));
                    if("content".equals(uri.getScheme())
                            &&(c.getPackageName()+".tvhome.artwork").equals(uri.getAuthority()))result.add(uri);
                }
            }
        }
        return result;
    }
    private static boolean sync(Context c) {
        String stage="startup";
        try {
            if(!(c instanceof OrbitApplication))return false;
            OrbitApplication a=(OrbitApplication)c;
            if(a.isArchiveRecoveryBlocked()){
                if(prefs(c).getBoolean("published",false)
                        || !prefs(c).getBoolean("legacyCleanupChecked",false)){
                    if(!prefs(c).edit().putBoolean("published",true).commit())
                        throw new IllegalStateException("Could not persist pending launcher cleanup");
                    setBootReconciliation(c,true);
                    TvHomeArtwork.prepareProfile(c,null);
                    reconcile(c,WATCH,new LinkedHashMap<>());
                    reconcile(c,PREVIEW,new LinkedHashMap<>());
                    requireEmpty(c,WATCH);
                    requireEmpty(c,PREVIEW);
                    if(!removeChannel(c)) throw new IllegalStateException("Channel cleanup not confirmed");
                    TvHomeArtwork.begin(c);TvHomeArtwork.end(c,committedArtworkUris(c));
                    prefs(c).edit().putBoolean("legacyCleanupChecked",true).apply();
                    clearReconciliationRetry();
                }
                return true;
            }
            Profile p=a.getLocalProfileStore().getActiveProfile();
            String profile=p==null?null:p.id;
            boolean watchEnabled=enabled(c,profile,false);
            boolean show=enabled(c,profile,true);
            boolean anyEnabled=watchEnabled||show;
            if(show)restoreFeaturedEnrichment(c,profile);
            if(!anyEnabled && !prefs(c).getBoolean("published",false)
                    && prefs(c).getBoolean("legacyCleanupChecked",false)) return true;
            // Potentially published state survives opt-out and failed cleanup.
            if(!prefs(c).edit().putBoolean("published",true).commit())
                throw new IllegalStateException("Could not persist launcher publication state");
            setBootReconciliation(c,true);
            stage="artwork-prepare";
            TvHomeArtwork.prepareProfile(c,anyEnabled?profile:null);
            TvHomeArtwork.begin(c);
            Map<String,ContentValues> watch=new LinkedHashMap<>(), preview=new LinkedHashMap<>();
            Set<String> watchIds=new HashSet<>();
            if(watchEnabled) {
                for(SavedTitle t:a.getLocalLibraryStore().getContinueWatching(profile,40)) {
                    if(!eligible(t)) continue;
                    String k=watchKey(c,profile,t);
                    if(dismissed(c,k)) continue;
                    boolean series="SERIES".equalsIgnoreCase(t.mediaType);
                    String poster=TvHomeArtwork.captureReference(c,profile,t.sourceId,t.posterUrl,
                            com.auras.orbit.artwork.ArtworkRepository.Role.POSTER,Collections.emptyMap(),t.posterUrl);
                    if(poster.isEmpty())poster=TvHomeArtwork.captureReference(c,profile,t.sourceId,t.savedPosterFallbackUrl,
                            com.auras.orbit.artwork.ArtworkRepository.Role.POSTER,Collections.emptyMap(),t.savedPosterFallbackUrl);
                    String still=TvHomeArtwork.reference(profile,t.sourceId,t.resumeArtworkRef);
                    JSONObject hints=watchHints(c,profile,t);
                    String episode=series?(t.resumeEpisodeTitle==null||t.resumeEpisodeTitle.isEmpty()
                            ?"S"+t.resumeSeason+" E"+t.resumeEpisodeNumber:t.resumeEpisodeTitle):"";
                    ContentValues v=base(c,k,t.title,TvHomeArtwork.card(c,k,profile,t.sourceId,t.title,
                            episode,series?still:"",firstNonempty(hints.optString("backdrop"),still),
                            firstNonempty(hints.optString("poster"),poster),hints.optString("logo")),series);
                    v.put("watch_next_type",t.isNextEpisode()
                            ?TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT
                            :TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE);
                    if(t.synopsis!=null&&!t.synopsis.trim().isEmpty())
                        v.put("short_description",t.synopsis.substring(0,Math.min(240,t.synopsis.length())));
                    else v.putNull("short_description");
                    v.put("last_engagement_time_utc_millis",t.updatedAt);
                    // Explicit null clears stale fields when a completed episode becomes NEXT.
                    if(t.durationMs>0 && t.durationMs<=Integer.MAX_VALUE) v.put("duration_millis",(int)t.durationMs);
                    else v.putNull("duration_millis");
                    v.put("last_playback_position_millis",(int)Math.max(0,Math.min(Integer.MAX_VALUE,t.progressMs)));
                    if(series) {
                        if(t.resumeEpisodeTitle!=null&&!t.resumeEpisodeTitle.isEmpty())v.put("episode_title",t.resumeEpisodeTitle);
                        else v.putNull("episode_title");
                        if(t.resumeSeason>=0)v.put("season_display_number",String.valueOf(t.resumeSeason));
                        else v.putNull("season_display_number");
                        if(t.resumeEpisodeNumber>=0)v.put("episode_display_number",String.valueOf(t.resumeEpisodeNumber));
                        else v.putNull("episode_display_number");
                    }else{v.putNull("episode_title");v.putNull("season_display_number");v.putNull("episode_display_number");}
                    watch.put(k,v); watchIds.add(t.sourceId+"\u001f"+t.stableId);
                    if(watch.size()>=5) break;
                }
            }
            if(!currentProfile(c,profile)){schedule(c);return false;}
            stage="watch-reconcile";
            boolean watchConfirmed=false;
            try{
                reconcile(c,WATCH,watch,profile,true,watchEnabled);
                watchConfirmed=true;
                watchStatus=!enabled(c,profile,false)?"Disabled":watch.isEmpty()
                        ?"No eligible continuation":"Published "+watch.size()+" to TV provider; launcher display unverified";
            }catch(SecurityException denied){
                watchStatus="TV provider permission denied";
                Log.w("OrbitTvHome","Watch Next stage=permission error="+denied.getClass().getSimpleName());
            }catch(RuntimeException unavailable){
                watchStatus="TV provider publication unconfirmed";
                Log.w("OrbitTvHome","Watch Next stage=reconcile error="+failureCode(unavailable));
            }
            if(!currentProfile(c,profile)||enabled(c,profile,true)!=show){schedule(c);return false;}
            stage="channel";
            long channel;
            boolean channelCleanupConfirmed=true;
            if(show) {
                try { channel=channel(c,true); }
                catch(Exception e) {
                    Log.w("OrbitTvHome","Channel stage=reconcile error="+failureCode(e));
                    channel=-1;
                }
            }
            else { channelCleanupConfirmed=removeChannel(c); channel=-1; }
            if(show && channel>=0) {
                JSONArray arr=featured(c,profile);
                for(int i=0;i<arr.length();i++) {
                    JSONObject j=arr.optJSONObject(i);
                    if(j==null || watchIds.contains(j.optString("provider")+"\u001f"+j.optString("id"))) continue;
                    String k=j.optString("key");
                    if(!k.startsWith(PREFIX) || dismissed(c,k)) continue;
                    String image=TvHomeArtwork.card(c,k,profile,j.optString("provider"),j.optString("title"),
                            "","",j.optString("backdrop"),j.optString("poster"),j.optString("logo"));
                    ContentValues v=base(c,k,j.optString("title"),image,false);
                    if("SERIES".equals(j.optString("kind"))) v.put("type",TvContract.PreviewPrograms.TYPE_TV_SERIES);
                    String description=j.optString("description","");
                    if(description.isEmpty())v.putNull("short_description");
                    else v.put("short_description",description.substring(0,Math.min(240,description.length())));
                    int duration=j.optInt("duration",0);
                    if(duration>0&&duration<=60_000_000)v.put("duration_millis",duration);
                    else v.putNull("duration_millis");
                    v.put("channel_id",channel); v.put("weight",8-i); preview.put(k,v);
                }
            }
            if(!currentProfile(c,profile)){schedule(c);return false;}
            if(show && channel<0) {
                // A failed lookup or unverified insertion is not an empty catalogue.
                // Retain only currently authorised keys; old-profile and dismissed rows
                // are never eligible for preservation.
                Set<String> authorised=new HashSet<>();
                JSONArray arr=featured(c,profile);
                for(int i=0;i<arr.length();i++) {
                    JSONObject j=arr.optJSONObject(i);
                    if(j==null) continue;
                    String k=j.optString("key");
                    String expected=key(c,profile,"featured",j.optString("provider"),j.optString("id"),"");
                    if(k.equals(expected) && !dismissed(c,k)) authorised.add(k);
                }
                for(Row row:rows(c,PREVIEW)) {
                    if(!currentProfile(c,profile)||!enabled(c,profile,true)){schedule(c);return false;}
                    if(authorised.contains(row.key)) TvHomeArtwork.retainDisplayed(row.key);
                    else c.getContentResolver().delete(ContentUris.withAppendedId(PREVIEW,row.id),null,null);
                }
                // Verify that stale-profile rows did not survive the removal attempt.
                for(Row row:rows(c,PREVIEW)) {
                    if(!currentProfile(c,profile)||!enabled(c,profile,true)){schedule(c);return false;}
                    if(!authorised.contains(row.key)) throw new IllegalStateException("Stale preview cleanup not confirmed");
                }
                if(!currentProfile(c,profile)||!enabled(c,profile,true)){schedule(c);return false;}
                if(watchConfirmed)TvHomeArtwork.end(c,committedArtworkUris(c));
                retryReconciliation(c);
                return false;
            }
            stage="preview-reconcile";
            reconcile(c,PREVIEW,preview,profile,true,show);
            if(!show) requireEmpty(c,PREVIEW);
            if(!enabled(c,profile,false)) requireEmpty(c,WATCH);
            if(!channelCleanupConfirmed || !watchConfirmed || !currentProfile(c,profile)
                    || enabled(c,profile,false)!=watchEnabled || enabled(c,profile,true)!=show)
                throw new IllegalStateException("TV reconciliation not confirmed");
            stage="artwork-commit";
            TvHomeArtwork.end(c,committedArtworkUris(c));
            prunePreferences(c,a.getLocalProfileStore().getProfiles());
            if(!prefs(c).edit().putBoolean("legacyCleanupChecked",true)
                    .putBoolean("published",anyEnabled).commit())
                throw new IllegalStateException("Could not persist verified launcher state");
            setBootReconciliation(c,anyEnabled);
            clearReconciliationRetry();
            return true;
        } catch(Exception e) {
            Log.w("OrbitTvHome","Launcher stage="+stage+" error="+failureCode(e));
            retryReconciliation(c);
            return false;
        }
    }
    private static void prunePreferences(Context c,List<Profile> profiles){
        SharedPreferences p=prefs(c);
        Map<String,?> all=p.getAll();
        Set<String> valid=new HashSet<>();
        for(Profile profile:profiles)valid.add(profile.id);
        SharedPreferences.Editor edit=p.edit();
        for(String k:all.keySet()){
            if(k.startsWith("items:")||k.startsWith("featured:")||k.startsWith("watch:")){
                if(!valid.contains(k.substring(k.indexOf(':')+1)))edit.remove(k);
            }
        }
        for(String prefix:new String[]{"art:","dismiss:"}){
            ArrayList<String> keys=new ArrayList<>();
            for(String k:all.keySet())if(k.startsWith(prefix))keys.add(k);
            keys.sort((x,y)->Long.compare(p.getLong("time:"+y,0),p.getLong("time:"+x,0)));
            for(int i=256;i<keys.size();i++)edit.remove(keys.get(i)).remove("time:"+keys.get(i));
        }
        edit.apply();
    }
    public static void dismissedByLauncher(Context context,boolean watch,long id, Runnable finished) {
        if(!supported(context) || id<0) { finished.run(); return; }
        Context c=context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                Uri uri=watch?WATCH:PREVIEW;
                for(Row row:rows(c,uri)) if(row.id==id && row.browsable==0) {
                    prefs(c).edit().putBoolean("dismiss:"+row.key,true).putLong("time:dismiss:"+row.key,System.currentTimeMillis()).apply();
                    c.getContentResolver().delete(ContentUris.withAppendedId(uri,id),null,null); break;
                }
            } catch(RuntimeException ignored) {} finally {finished.run();}
        });
    }
}
