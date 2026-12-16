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
    // Accessed only on WORKER, which serializes channel reconciliation.
    private static long logoChannelId = -1;
    private static int logoAttempts;
    private static boolean logoWritten;
    private static boolean browsableRequested;
    private static long logoRetryAfter;
    private TvHomeIntegration() {}
    public static boolean supported(Context c) {
        return c.getPackageManager().hasSystemFeature("android.software.leanback");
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
            && ("MOVIE".equalsIgnoreCase(t.mediaType) || "SERIES".equalsIgnoreCase(t.mediaType));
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
        return new Intent(Intent.ACTION_VIEW, Uri.parse("aurasorbit://tv-home/" + k))
            .setClass(c, OrbitShellActivity.class).toUri(Intent.URI_INTENT_SCHEME);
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
        public final String backdrop, poster, logo;
        public Featured(String provider, MediaItem item) {
            this(provider,item,item.backgroundPosterUrl,item.posterUrl,item.logoUrl);
        }
        public Featured(String provider, MediaItem item,String backdrop,String poster,String logo) {
            this.provider=provider;this.item=item;this.backdrop=backdrop;this.poster=poster;this.logo=logo;
        }
    }
    private static JSONArray featured(Context c, String p) {
        try { return new JSONArray(prefs(c).getString("items:"+p,"[]")); }
        catch (JSONException e) { return new JSONArray(); }
    }
    public static void captureFeatured(Context c, String p, List<Featured> items) {
        if (!enabled(c,p,true) || items == null || !currentProfile(c,p)) return;
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (Featured f : items) {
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
                j.put("poster",TvHomeArtwork.reference(p,f.provider,f.poster));
                j.put("backdrop",TvHomeArtwork.reference(p,f.provider,f.backdrop));
                j.put("logo",TvHomeArtwork.reference(p,f.provider,f.logo));
                j.put("year",t.year); out.put(j);
            } catch (JSONException ignored) {}
            if (out.length()>=8) break;
        }
        String data = out.toString();
        if (!data.equals(prefs(c).getString("items:"+p,"[]"))) {
            prefs(c).edit().putString("items:"+p,data).apply(); schedule(c);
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
    private static boolean dismissed(Context c,String k) { return prefs(c).getBoolean("dismiss:"+k,false); }
    public static void captureWatchArtwork(Context c,String profile,SavedTitle t,String backdrop,String poster,String logo) {
        if(!enabled(c,profile,false)||t==null||!currentProfile(c,profile))return;
        try{
            JSONObject j=new JSONObject();
            j.put("backdrop",TvHomeArtwork.reference(profile,t.sourceId,backdrop));
            String safePoster=TvHomeArtwork.reference(profile,t.sourceId,poster);
            if(!safePoster.isEmpty())j.put("poster",safePoster);
            j.put("logo",TvHomeArtwork.reference(profile,t.sourceId,logo));
            String k="art:"+watchKey(c,profile,t);
            String data=j.toString();
            if(!data.equals(prefs(c).getString(k,""))){
                prefs(c).edit().putString(k,data).putLong("time:"+k,System.currentTimeMillis()).apply();schedule(c);
            }
        }catch(JSONException ignored){}
    }
    private static JSONObject watchHints(Context c,String p,SavedTitle t){
        try{return new JSONObject(prefs(c).getString("art:"+watchKey(c,p,t),"{}"));}
        catch(JSONException invalid){return new JSONObject();}
    }
    public static synchronized void schedule(Context context) {
        if (!supported(context)) return;
        Context c=context.getApplicationContext();
        if(pending!=null) pending.cancel(false);
        pending=WORKER.schedule(() -> sync(c),500,TimeUnit.MILLISECONDS);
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
        v.put("title",title); v.put("type",episode?3:0);
        v.put("poster_art_uri",poster); v.put("poster_art_aspect_ratio",0);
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
        ContentResolver cr=c.getContentResolver();
        for(Row r:rows(c,uri)) {
            ContentValues v=desired.remove(r.key);
            Uri item=ContentUris.withAppendedId(uri,r.id);
            if(v==null || dismissed(c,r.key)) cr.delete(item,null,null);
            else if (!sameValues(cr,item,v)) cr.update(item,v,null,null);
        }
        for(Map.Entry<String,ContentValues> e:desired.entrySet())
            if(!dismissed(c,e.getKey())) cr.insert(uri,e.getValue());
    }
    private static boolean sameValues(ContentResolver cr, Uri uri, ContentValues values) {
        String[] columns=values.keySet().toArray(new String[0]);
        try(Cursor cursor=cr.query(uri,columns,null,null,null)) {
            if(cursor==null || !cursor.moveToFirst()) return false;
            for(int i=0;i<columns.length;i++)
                if(!Objects.equals(values.getAsString(columns[i]),cursor.getString(i))) return false;
            return true;
        } catch(RuntimeException ignored) { return false; }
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
        ContentValues v=new ContentValues();
        v.put("type","TYPE_PREVIEW"); v.put("display_name","Auras Orbit");
        v.put("internal_provider_id",PREFIX+"channel");
        v.put("app_link_intent_uri",new Intent(Intent.ACTION_MAIN).setClass(c,OrbitShellActivity.class)
                .toUri(Intent.URI_INTENT_SCHEME));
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
            owned=row!=null && row.moveToFirst() && c.getPackageName().equals(row.getString(0))
                    && (PREFIX+"channel").equals(row.getString(1));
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
    private static void removeChannel(Context c) {
        try {
            channel(c,false);
        } catch(Exception e) {
            Log.w("OrbitTvHome","Channel cleanup unavailable: "+e.getClass().getSimpleName());
        } finally {
            logoChannelId=-1; logoAttempts=0; logoWritten=false;
            browsableRequested=false; logoRetryAfter=0;
            prefs(c).edit().remove("requestedChannel").apply();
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
            TvContract.requestChannelBrowsable(c,id);
            browsableRequested=true;
            prefs(c).edit().putLong("requestedChannel",id).apply();
        } catch(Exception e) {
            // Keep the valid channel so preview publication can continue. Retry on the
            // serialized worker, which also checks whether the channel is still enabled.
            Log.w("OrbitTvHome","Channel logo or browsable request unavailable: "+e.getClass().getSimpleName());
            if(logoAttempts<3) WORKER.schedule(() -> sync(c.getApplicationContext()),
                    logoAttempts==1?500:2000,TimeUnit.MILLISECONDS);
            else logoRetryAfter=android.os.SystemClock.elapsedRealtime()+60_000;
        }
    }
    private static void sync(Context c) {
        try {
            if(!(c instanceof OrbitApplication))return;
            OrbitApplication a=(OrbitApplication)c;
            if(a.isArchiveRecoveryBlocked()){
                if(prefs(c).getBoolean("published",false)){
                    reconcile(c,WATCH,new LinkedHashMap<>());
                    reconcile(c,PREVIEW,new LinkedHashMap<>());
                    removeChannel(c);
                    TvHomeArtwork.begin(c);TvHomeArtwork.end(c);
                }
                return;
            }
            Profile p=a.getLocalProfileStore().getActiveProfile();
            String profile=p==null?null:p.id;
            boolean anyEnabled=enabled(c,profile,false)||enabled(c,profile,true);
            if(!anyEnabled && !prefs(c).getBoolean("published",false)) return;
            if(anyEnabled) prefs(c).edit().putBoolean("published",true).apply();
            TvHomeArtwork.begin(c);
            Map<String,ContentValues> watch=new LinkedHashMap<>(), preview=new LinkedHashMap<>();
            Set<String> watchIds=new HashSet<>();
            if(enabled(c,profile,false)) {
                for(SavedTitle t:a.getLocalLibraryStore().getContinueWatching(profile,40)) {
                    if(!eligible(t)) continue;
                    String k=watchKey(c,profile,t);
                    if(dismissed(c,k)) continue;
                    boolean series="SERIES".equalsIgnoreCase(t.mediaType);
                    String poster=TvHomeArtwork.reference(profile,t.sourceId,t.posterUrl);
                    if(poster.isEmpty())poster=TvHomeArtwork.reference(profile,t.sourceId,t.savedPosterFallbackUrl);
                    String still=TvHomeArtwork.reference(profile,t.sourceId,t.resumeArtworkRef);
                    JSONObject hints=watchHints(c,profile,t);
                    String episode=series?(t.resumeEpisodeTitle==null||t.resumeEpisodeTitle.isEmpty()
                            ?"S"+t.resumeSeason+" E"+t.resumeEpisodeNumber:t.resumeEpisodeTitle):"";
                    ContentValues v=base(c,k,t.title,TvHomeArtwork.card(c,k,profile,t.sourceId,t.title,
                            episode,series?still:"",hints.optString("backdrop",still),
                            hints.optString("poster",poster),hints.optString("logo")),series);
                    v.put("watch_next_type",t.isNextEpisode()?1:0);
                    v.put("last_engagement_time_utc_millis",t.updatedAt);
                    if(t.durationMs>0 && t.durationMs<=Integer.MAX_VALUE) v.put("duration_millis",(int)t.durationMs);
                    v.put("last_playback_position_millis",(int)Math.max(0,Math.min(Integer.MAX_VALUE,t.progressMs)));
                    if(series) {v.put("episode_title",t.resumeEpisodeTitle);v.put("season_display_number",String.valueOf(t.resumeSeason));v.put("episode_display_number",String.valueOf(t.resumeEpisodeNumber));}
                    watch.put(k,v); watchIds.add(t.sourceId+"\u001f"+t.stableId);
                    if(watch.size()>=5) break;
                }
            }
            if(!currentProfile(c,profile)){schedule(c);return;}
            reconcile(c,WATCH,watch);
            boolean show=enabled(c,profile,true);
            long channel;
            if(show) {
                try { channel=channel(c,true); }
                catch(Exception e) {
                    Log.w("OrbitTvHome","Channel publication unavailable: "+e.getClass().getSimpleName());
                    channel=-1;
                }
            }
            else { removeChannel(c); channel=-1; }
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
                    if("SERIES".equals(j.optString("kind"))) v.put("type",1);
                    v.put("channel_id",channel); v.put("weight",8-i); preview.put(k,v);
                }
            }
            if(!currentProfile(c,profile)){schedule(c);return;}
            reconcile(c,PREVIEW,preview);
            TvHomeArtwork.end(c);
            prunePreferences(c,a.getLocalProfileStore().getProfiles());
            if(!anyEnabled) prefs(c).edit().putBoolean("published",false).apply();
            setBootReconciliation(c,anyEnabled);
        } catch(Exception e) { Log.w("OrbitTvHome","Launcher publication unavailable: "+e.getClass().getSimpleName()); }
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
