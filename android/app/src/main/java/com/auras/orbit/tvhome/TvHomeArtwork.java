package com.auras.orbit.tvhome;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.*;
import android.net.Uri;
import androidx.core.content.FileProvider;
import com.auras.orbit.R;
import com.auras.orbit.artwork.ArtworkRepository;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Produces only bounded, display-only 16:9 cards. No stream data or credentials leave Orbit. */
public final class TvHomeArtwork {
    static final int WIDTH=1280, HEIGHT=720;
    private static final String DIRECTORY="tv_home_artwork";
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r -> {
        Thread t=new Thread(r,"orbit-tv-home-artwork");t.setDaemon(true);return t;
    });
    private static final Set<String> queued=new HashSet<>();
    private static final Map<String,Long> retryAfter=new HashMap<>();
    private static final Set<String> active=new HashSet<>();
    private static final Set<String> building=new HashSet<>();
    private static final Map<String,String> displayed=new HashMap<>();
    private static final Set<String> currentKeys=new HashSet<>();
    private static final Set<Uri> supersededGrants=new HashSet<>();
    private static final Set<Uri> grantsToRevoke=new HashSet<>();
    private static final Set<Uri> failedRevocations=new HashSet<>();
    private static final long RETRY_MS=30_000L;
    private static final Map<String,Integer> attempts=new HashMap<>();
    // Only in-process candidates; stored launcher hints remain opaque references.
    private static final LinkedHashMap<String,ArtworkRepository.Candidate> candidates=new LinkedHashMap<>();
    private static final Set<String> desiredReferences=new HashSet<>();
    private static final Map<String,String> renderKeys=new HashMap<>();
    private static final Map<String,Set<String>> renderReferences=new HashMap<>();
    private static final Map<String,Long> candidateExpiry=new HashMap<>();
    private static final int MAX_CANDIDATES=96;

    static synchronized String captureReference(Context c,String profile,String provider,String raw,
            ArtworkRepository.Role role,Map<String,String> headers,String origin){
        String reference=reference(profile,provider,raw);
        if(reference.isEmpty()||!ArtworkRepository.isSourceReference(reference)
                ||ArtworkRepository.isSourceReference(raw)||ArtworkRepository.isLibraryReference(raw))
            return reference;
        try{
            ArtworkRepository.Candidate candidate=ArtworkRepository.Candidate.provider(role,provider,raw,
                    origin,headers);
            if(reference.equals(ArtworkRepository.sourceReference(profile,candidate))){
                // Do not replace a credential-bearing candidate with a bare history URL.
                ArtworkRepository.Candidate previous=candidates.get(reference);
                if(previous==null||!candidate.headersFor(candidate.url()).isEmpty()
                        ||previous.headersFor(previous.url()).isEmpty()){
                    long now=android.os.SystemClock.elapsedRealtime();
                    boolean renewed=previous==null||now>=candidateExpiry.getOrDefault(reference,0L)
                            ||!previous.headersFor(previous.url()).equals(candidate.headersFor(candidate.url()));
                    candidates.put(reference,candidate);
                    candidateExpiry.put(reference,now+300_000L);
                    if(renewed){
                        // The persisted reference can be unchanged when a provider supplies
                        // fresh credentials. Reopen only the affected card's retry budget.
                        boolean affected=false;
                        for(Map.Entry<String,Set<String>> entry:renderReferences.entrySet()){
                            if(!entry.getValue().contains(reference))continue;
                            attempts.remove(entry.getKey());retryAfter.remove(entry.getKey());
                            File marker=new File(directory(c),entry.getKey()+".retry");
                            if(marker.isFile()){marker.setLastModified(0L);affected=true;}
                            else if(!new File(directory(c),entry.getKey()).isFile())affected=true;
                        }
                        if(affected)TvHomeIntegration.schedule(c);
                    }
                }
                while(candidates.size()>MAX_CANDIDATES){
                    String oldest=candidates.keySet().iterator().next();
                    candidates.remove(oldest);candidateExpiry.remove(oldest);
                }
            }
        }catch(IllegalArgumentException ignored){}
        return reference;
    }

    private static synchronized ArtworkRepository.Candidate candidate(String profile,String ref){
        // The caller already checks exact card authorization; a concurrent begin() must not hide a live candidate.
        if(ArtworkRepository.libraryReference(profile,ref).isEmpty())return null;
        if(android.os.SystemClock.elapsedRealtime()>=candidateExpiry.getOrDefault(ref,0L)){
            candidates.remove(ref);candidateExpiry.remove(ref);return null;
        }
        return candidates.get(ref);
    }
    private static boolean current(Context c,String profile){
        if(!(c.getApplicationContext() instanceof com.auras.orbit.OrbitApplication))return false;
        com.auras.orbit.OrbitApplication app=(com.auras.orbit.OrbitApplication)c.getApplicationContext();
        return !app.isArchiveRecoveryBlocked()&&profile.equals(app.getLocalProfileStore().getActiveProfileId())
                &&(TvHomeIntegration.enabled(c,profile,false)||TvHomeIntegration.enabled(c,profile,true));
    }
    private TvHomeArtwork() {}
    public static final class Provider extends FileProvider {}

    private static File directory(Context c) {
        File dir=new File(c.getFilesDir(),DIRECTORY);
        if(!dir.isDirectory()) dir.mkdirs();
        return dir;
    }
    private static File source(Context c,String profile,String provider,String raw) {
        if(raw==null || raw.isEmpty()) return null;
        if(ArtworkRepository.isSourceReference(raw) && ArtworkRepository.profileHash(raw,false).isEmpty())return null;
        if(ArtworkRepository.isLibraryReference(raw) && !ArtworkRepository.isLibraryReferenceForProfile(profile,raw))return null;
        String ref=ArtworkRepository.isLibraryReferenceForProfile(profile,raw)?raw:
            ArtworkRepository.isSourceReference(raw)?raw:ArtworkRepository.sourceReference(profile,provider,raw);
        String retained=ArtworkRepository.libraryReference(profile,ref);
        if(retained.isEmpty()) return null;
        File f=ArtworkRepository.retainedFile(c,retained);
        if(f!=null && f.isFile()) return f;
        f=ArtworkRepository.sourceCacheFile(c,ref);
        return f!=null && f.isFile()?f:null;
    }
    /** Opaque provider references need a fresh in-memory request after a cold start. */
    static boolean needsReferenceRefresh(Context c,String profile,String provider,String raw) {
        return ArtworkRepository.isSourceReference(raw)
                && !ArtworkRepository.libraryReference(profile,raw).isEmpty()
                && source(c,profile,provider,raw)==null && candidate(profile,raw)==null;
    }
    static String safeReference(String raw) {
        if(raw==null || raw.length()>8192) return "";
        if(ArtworkRepository.isLibraryReference(raw))return raw;
        if(ArtworkRepository.isSourceReference(raw)){
            // Legacy unscoped cache references are not eligible for public launcher projection.
            return ArtworkRepository.profileHash(raw,false).isEmpty()?"":raw;
        }
        // Only public TMDB URLs can be fetched independently. Other URLs are converted to
        // profile-scoped cache references before passing them to this component.
        try {return ArtworkRepository.Candidate.tmdb(ArtworkRepository.Role.BACKDROP,"tv-home",raw).url();}
        catch(IllegalArgumentException invalid){return "";}
    }
    static String reference(String profile,String provider,String raw) {
        String safe=safeReference(raw);
        if(!safe.isEmpty()){
            if(ArtworkRepository.isLibraryReference(safe)||ArtworkRepository.isSourceReference(safe))
                return ArtworkRepository.libraryReference(profile,safe).isEmpty()?"":safe;
            return safe;
        }
        if(ArtworkRepository.isSourceReference(raw)||ArtworkRepository.isLibraryReference(raw))return "";
        return ArtworkRepository.sourceReference(profile,provider,raw);
    }
    private static String digest(String... values) {
        try {
            MessageDigest md=MessageDigest.getInstance("SHA-256");
            for(String value:values){
                byte[] b=(value==null?"":value).getBytes(StandardCharsets.UTF_8);
                md.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array());md.update(b);
            }
            StringBuilder out=new StringBuilder();
            for(byte b:md.digest())out.append(String.format(Locale.ROOT,"%02x",b&255));
            return out.toString();
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    private static String stamp(Context c,String profile,String provider,String raw) {
        File f=source(c,profile,provider,raw);
        return raw==null?"":raw+(f==null?"":":"+f.length()+":"+f.lastModified());
    }
    private static Uri uri(Context c,File file) {
        return FileProvider.getUriForFile(c,c.getPackageName()+".tvhome.artwork",file);
    }
    private static Uri versionedUri(Context c,File file){
        return uri(c,file).buildUpon().appendQueryParameter("rev",Long.toString(file.lastModified())).build();
    }
    private static final String REVOCATION_PREFS="orbit_tv_home_pending_revocations";
    private static Set<String> pendingRevocations(Context c) {
        return new HashSet<>(c.getSharedPreferences(REVOCATION_PREFS,Context.MODE_PRIVATE)
                .getStringSet("uris",Collections.emptySet()));
    }
    private static boolean persistRevocations(Context c,Set<String> pending) {
        return c.getSharedPreferences(REVOCATION_PREFS,Context.MODE_PRIVATE).edit()
                .putStringSet("uris",new HashSet<>(pending)).commit();
    }
    private static boolean localCardUri(Context c,Uri uri) {
        return uri!=null && (c.getPackageName()+".tvhome.artwork").equals(uri.getAuthority())
                && uri.getLastPathSegment()!=null && uri.getLastPathSegment().matches("[0-9a-f]{64}\\.jpg");
    }
    /** Keep revocation evidence durably, never keep private artwork solely as a retry record. */
    private static synchronized boolean revokeCardUri(Context c,Uri uri) {
        if(!localCardUri(c,uri))return false;
        Set<String> pending=pendingRevocations(c);
        try {
            c.revokeUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if(pending.remove(uri.toString())&&!persistRevocations(c,pending)){
                failedRevocations.add(uri);return false;
            }
            grantsToRevoke.remove(uri);failedRevocations.remove(uri);
            return true;
        }catch(RuntimeException denied){
            grantsToRevoke.add(uri);failedRevocations.add(uri);
            pending.add(uri.toString());
            persistRevocations(c,pending);
            return false;
        }
    }
    private static synchronized boolean retryPendingRevocations(Context c) {
        boolean clean=true;
        Set<String> retry=new HashSet<>(pendingRevocations(c));
        for(Uri uri:failedRevocations)retry.add(uri.toString());
        for(String value:retry){
            Uri uri=Uri.parse(value);
            if(!localCardUri(c,uri)){
                Set<String> pending=pendingRevocations(c);pending.remove(value);
                if(!persistRevocations(c,pending))clean=false;
            }else if(!revokeCardUri(c,uri))clean=false;
        }
        return clean;
    }
    private static synchronized boolean pendingCard(Context c,String name) {
        for(String value:pendingRevocations(c))if(name.equals(Uri.parse(value).getLastPathSegment()))return true;
        for(Uri uri:failedRevocations)if(name.equals(uri.getLastPathSegment()))return true;
        return false;
    }
    private static boolean grant(Context c,Uri uri) {
        if(pendingCard(c,uri.getLastPathSegment()))return false;
        boolean granted=false;
        Intent home=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo selected=c.getPackageManager().resolveActivity(home,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        if(selected!=null && selected.activityInfo!=null){
            String pkg=selected.activityInfo.packageName;
            // Do not grant artwork to every app that merely declares a HOME activity.
            if(!"android".equals(pkg)){
                try{c.grantUriPermission(pkg,uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);granted=true;}
                catch(RuntimeException ignored){}
            }
        }
        android.content.pm.ProviderInfo p=c.getPackageManager().resolveContentProvider("android.media.tv",0);
        if(p!=null)try {c.grantUriPermission(p.packageName,uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        catch(RuntimeException ignored){}
        return granted;
    }
    /** Fail closed on a profile transition even if the launcher database is unavailable. */
    static synchronized void prepareProfile(Context c,String profile){
        android.content.SharedPreferences prefs=c.getSharedPreferences("orbit_tv_home_art_owner",Context.MODE_PRIVATE);
        String owner=profile==null?"":digest(profile);
        boolean pendingClean=retryPendingRevocations(c);
        if(owner.equals(prefs.getString("owner","uninitialised"))){
            if(!pendingClean)TvHomeIntegration.scheduleArtworkRetry(c,RETRY_MS);
            return;
        }
        active.clear();building.clear();currentKeys.clear();renderKeys.clear();renderReferences.clear();desiredReferences.clear();
        displayed.clear();retryAfter.clear();attempts.clear();
        // Preserve only newly captured in-memory candidates that prove the new profile.
        candidates.keySet().removeIf(ref->profile==null||ArtworkRepository.libraryReference(profile,ref).isEmpty());
        candidateExpiry.keySet().retainAll(candidates.keySet());
        Set<Uri> stale=new HashSet<>(supersededGrants);stale.addAll(grantsToRevoke);
        boolean clean=pendingClean;
        for(Uri u:stale){
            if(revokeCardUri(c,u))supersededGrants.remove(u);
            else clean=false;
        }
        File dir=directory(c);
        File[] files=dir.listFiles();
        if(files==null)clean=false;
        else for(File f:files)if(f.getName().matches("[0-9a-f]{64}\\.jpg")){
            if(!revokeCardUri(c,versionedUri(c,f)))clean=false;
            if(!revokeCardUri(c,uri(c,f)))clean=false;
            // Delete private bytes even if permission revocation failed; the URI journal
            // preserves the retry without leaving stale-profile artwork readable.
            if(!f.delete()&&f.exists())clean=false;
            File retry=new File(dir,f.getName()+".retry");
            if(retry.exists()&&!retry.delete())clean=false;
        }
        if(!c.getSharedPreferences("orbit_tv_home_displayed",Context.MODE_PRIVATE).edit().clear().commit())clean=false;
        if(!clean||!prefs.edit().putString("owner",owner).commit())
            throw new IllegalStateException("Launcher artwork owner transition incomplete");
    }

    static synchronized void begin(Context c) {
        building.clear();currentKeys.clear();desiredReferences.clear();
        grantsToRevoke.addAll(supersededGrants);supersededGrants.clear();
        // Retain only files actually published by Orbit across process death.
        displayed.clear();
        for(Map.Entry<String,?> e:c.getSharedPreferences("orbit_tv_home_displayed",Context.MODE_PRIVATE).getAll().entrySet()){
            if(e.getKey().matches("orbit_tv_[0-9a-f]{64}") && e.getValue() instanceof String
                    && ((String)e.getValue()).matches("[0-9a-f]{64}\\.jpg"))
                displayed.put(e.getKey(),(String)e.getValue());
        }
    }
    static synchronized String card(Context context,String key,String profile,String provider,
            String title,String episode,String still,String backdrop,String poster,String logo) {
        Context c=context.getApplicationContext();
        String name=digest("landscape-v3",key,title,episode,stamp(c,profile,provider,still),
                stamp(c,profile,provider,backdrop),stamp(c,profile,provider,poster),
                stamp(c,profile,provider,logo))+".jpg";
        building.add(name); currentKeys.add(key);
        renderKeys.put(name,key);
        renderReferences.put(name,new HashSet<>(Arrays.asList(still,backdrop,poster,logo)));
        Collections.addAll(desiredReferences,still,backdrop,poster,logo);
        File output=new File(directory(c),name);
        File marker=new File(directory(c),name+".retry");
        boolean refresh=marker.isFile() && System.currentTimeMillis()-marker.lastModified()>=RETRY_MS
                && attempts.getOrDefault(name,0)<3;
        if(output.isFile() && !refresh){
            Uri u=versionedUri(c,output);
            if(grant(c,u)){
                displayed.put(key,name);
                return u.toString();
            }
        }
        if(!queued.contains(name) && queued.size()<26 && attempts.getOrDefault(name,0)<3
                && android.os.SystemClock.elapsedRealtime()>=retryAfter.getOrDefault(name,0L)){
            queued.add(name);
            WORKER.execute(() -> render(c,name,profile,provider,title,episode,still,backdrop,poster,logo));
        }
        // Keep the last rendered image while its replacement is prepared.
        String previous=output.isFile()?name:displayed.get(key);
        if(previous!=null){
            File old=new File(directory(c),previous);
            if(old.isFile()){
                building.add(previous);
                Uri u=versionedUri(c,old);
                if(grant(c,u)){
                    displayed.put(key,previous);
                    return u.toString();
                }
            }
        }
        return "android.resource://"+c.getPackageName()+"/"+R.drawable.orbit_tv_banner;
    }
    /** Keep artwork for existing, still-authorised previews during a deferred channel lookup. */
    static synchronized void retainDisplayed(String key) {
        currentKeys.add(key);
        String name=displayed.get(key);
        if(name!=null) building.add(name);
    }
    static synchronized void end(Context c,Set<Uri> committedUris) {
        active.clear();active.addAll(building);
        // Read-back may show a still-authorised prior revision during deferred reconciliation.
        for(Uri committed:committedUris){
            if(committed.getAuthority()!=null && committed.getAuthority().equals(c.getPackageName()+".tvhome.artwork")
                    && committed.getLastPathSegment()!=null
                    && committed.getLastPathSegment().matches("[0-9a-f]{64}\\.jpg"))
                active.add(committed.getLastPathSegment());
        }
        displayed.keySet().retainAll(currentKeys);
        android.content.SharedPreferences.Editor editor=c.getSharedPreferences(
                "orbit_tv_home_displayed",Context.MODE_PRIVATE).edit().clear();
        for(Map.Entry<String,String> e:displayed.entrySet())editor.putString(e.getKey(),e.getValue());
        editor.apply();
        boolean cleanupRetry=false;
        for(Uri stale:new HashSet<>(grantsToRevoke)){
            if(committedUris.contains(stale))continue;
            if(!revokeCardUri(c,stale))cleanupRetry=true;
        }
        retryAfter.keySet().retainAll(active);
        attempts.keySet().retainAll(active);
        candidateExpiry.entrySet().removeIf(e->android.os.SystemClock.elapsedRealtime()>=e.getValue());
        candidates.keySet().retainAll(candidateExpiry.keySet());
        if(currentKeys.isEmpty()){candidates.clear();candidateExpiry.clear();}
        renderKeys.keySet().retainAll(active);
        renderReferences.keySet().retainAll(active);
        File[] files=directory(c).listFiles();
        if(files==null)return;
        for(File f:files)if(f.getName().matches("[0-9a-f]{64}\\.jpg")&&!active.contains(f.getName())){
            if(!revokeCardUri(c,versionedUri(c,f)))cleanupRetry=true;
            if(!revokeCardUri(c,uri(c,f)))cleanupRetry=true;
            if(!f.delete()&&f.exists()){cleanupRetry=true;continue;}
            File marker=new File(directory(c),f.getName()+".retry");
            if(marker.exists()&&!marker.delete())cleanupRetry=true;
        }
        if(cleanupRetry)TvHomeIntegration.scheduleArtworkRetry(c,RETRY_MS);
    }
    private static synchronized boolean wanted(String name){return active.contains(name)||building.contains(name);}
    private static boolean authorized(Context c,String profile,String name){
        String key;
        synchronized(TvHomeArtwork.class){key=renderKeys.get(name);}
        return key!=null&&current(c,profile)&&TvHomeIntegration.isArtworkAuthorized(c,profile,key);
    }
    private static boolean hasArtwork(String value){return value!=null&&!value.isEmpty();}
    private static boolean publicArtwork(String value){
        return value!=null && value.startsWith("https://image.tmdb.org/") && !safeReference(value).isEmpty();
    }
    private static Bitmap load(Context c,String name,String profile,String provider,String raw,boolean logo) {
        if(raw==null||raw.isEmpty()||!authorized(c,profile,name))return null;
        File f=source(c,profile,provider,raw);
        byte[] bytes=ArtworkRepository.readBoundedFile(f);
        if(bytes!=null&&!ArtworkRepository.isValidImageBytes(bytes))bytes=null;
        if(bytes==null && authorized(c,profile,name)){
            try {
                ArtworkRepository.Candidate request=candidate(profile,raw);
                ArtworkRepository.Candidate retained=request;
                if(publicArtwork(raw)){
                    ArtworkRepository.Role role=ArtworkRepository.Role.BACKDROP;
                    retained=ArtworkRepository.Candidate.tmdb(role,provider,raw);
                    // Fetch a TV-sized public variant, retain under the original scoped identity.
                    String sized=raw.replaceFirst("/t/p/(original|w[0-9]+)/","/t/p/"+(logo?"w500":"w1280")+"/");
                    request=ArtworkRepository.Candidate.tmdb(role,provider,sized);
                }
                if(request!=null){
                    bytes=ArtworkRepository.fetch(request,6000,null);
                    if(!authorized(c,profile,name)||!ArtworkRepository.isValidImageBytes(bytes))return null;
                    ArtworkRepository.retainDownloadedBytes(c,profile,retained,bytes);
                }
            }catch(IllegalArgumentException ignored){}
        }
        if(bytes==null)return null;
        BitmapFactory.Options bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
        if(bounds.outWidth<=0||bounds.outHeight<=0||bounds.outWidth>16384||bounds.outHeight>16384)return null;
        BitmapFactory.Options opts=new BitmapFactory.Options();
        int sample=1;
        while(Math.max(bounds.outWidth/sample,bounds.outHeight/sample)>1920)sample*=2;
        opts.inSampleSize=sample;opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
    }
    private static void render(Context c,String name,String profile,String provider,String title,
            String episode,String still,String backdrop,String poster,String logo) {
        Bitmap art=null,mark=null,result=null;
        File temp=null;
        boolean published=false, incomplete=false;
        try{
            if(!wanted(name)||!authorized(c,profile,name))return;
            art=load(c,name,profile,provider,still,false);
            incomplete=art==null && hasArtwork(still);
            if(art==null){
                art=load(c,name,profile,provider,backdrop,false);
                incomplete|=art==null && hasArtwork(backdrop);
            }
            if(art==null){
                art=load(c,name,profile,provider,poster,false);
                incomplete|=art==null && hasArtwork(poster);
            }
            if(!wanted(name)||!authorized(c,profile,name))return;
            if(episode==null||episode.isEmpty()){
                mark=load(c,name,profile,provider,logo,true);
                incomplete|=mark==null && hasArtwork(logo);
            }
            result=compose(art,mark,title,episode);
            temp=File.createTempFile("render-",".tmp",directory(c));
            try(OutputStream os=new FileOutputStream(temp)){
                if(!result.compress(Bitmap.CompressFormat.JPEG,88,os))return;
            }
            synchronized(TvHomeArtwork.class){
                if(wanted(name)&&authorized(c,profile,name)&&!pendingCard(c,name)){
                    File output=new File(directory(c),name);
                    Uri oldUri=output.isFile()?versionedUri(c,output):null;
                    published=temp.renameTo(output);
                    // The published row can still reference this revision until sync commits.
                    if(published && oldUri!=null) supersededGrants.add(oldUri);
                    if(published){
                        File marker=new File(directory(c),name+".retry");
                        if(incomplete){
                            try(FileOutputStream ignored=new FileOutputStream(marker)){ }
                            marker.setLastModified(System.currentTimeMillis());
                        }else marker.delete();
                    }
                }
            }
        }catch(IOException|RuntimeException ignored){}
        finally{
            if(temp!=null)temp.delete();
            if(art!=null)art.recycle();if(mark!=null)mark.recycle();if(result!=null)result.recycle();
            boolean retry=false;
            synchronized(TvHomeArtwork.class){
                queued.remove(name);
                if(wanted(name)&&(!published||incomplete)){
                    int count=attempts.getOrDefault(name,0)+1;
                    attempts.put(name,count);
                    retryAfter.put(name,android.os.SystemClock.elapsedRealtime()+RETRY_MS);
                    retry=count<3;
                }else if(published){attempts.remove(name);retryAfter.remove(name);}
            }
            if(published)TvHomeIntegration.schedule(c);
            if(retry)TvHomeIntegration.scheduleArtworkRetry(c,RETRY_MS);
        }
    }
    private static final int SAFE_LEFT=180, SAFE_RIGHT=1120, SAFE_BOTTOM=632;
    static Bitmap compose(Bitmap art,Bitmap logo,String title,String episode){
        Bitmap out=Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(out);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        canvas.drawColor(Color.rgb(14,24,33));
        boolean portrait=art!=null && art.getWidth()<art.getHeight();
        if(art!=null&&!portrait){
            drawCover(canvas,art,new RectF(0,0,WIDTH,HEIGHT),paint);
        }else if(portrait){
            Bitmap soft=Bitmap.createScaledBitmap(art,32,48,true);
            try { drawCover(canvas,soft,new RectF(0,0,WIDTH,HEIGHT),paint); }
            finally { if(soft!=art)soft.recycle(); }
            paint.setColor(0x88101820);canvas.drawRect(0,0,WIDTH,HEIGHT,paint);
        }else{
            paint.setShader(new LinearGradient(0,0,WIDTH,HEIGHT,0xff233d49,0xff101923,Shader.TileMode.CLAMP));
            canvas.drawRect(0,0,WIDTH,HEIGHT,paint);paint.setShader(null);
        }
        float luminance=titleRegionLuminance(out);
        int shade=Math.round(52+132*luminance);
        paint.setColor(Color.WHITE);
        paint.setShader(new LinearGradient(0,HEIGHT*.45f,0,HEIGHT,
                Color.TRANSPARENT,Color.argb(shade,0,0,0),Shader.TileMode.CLAMP));
        canvas.drawRect(0,0,WIDTH,HEIGHT,paint);paint.setShader(null);
        if(portrait){
            RectF slot=new RectF(810,64,SAFE_RIGHT,656);
            float scale=Math.min(slot.width()/art.getWidth(),slot.height()/art.getHeight());
            float w=art.getWidth()*scale,h=art.getHeight()*scale;
            RectF dest=new RectF(slot.centerX()-w/2,slot.centerY()-h/2,slot.centerX()+w/2,slot.centerY()+h/2);
            paint.setColor(0x77000000);canvas.drawRect(dest.left-8,dest.top-8,dest.right+8,dest.bottom+8,paint);
            paint.setColor(Color.WHITE);canvas.drawBitmap(art,null,dest,paint);
        }
        float maxWidth=portrait?570:800;
        Rect logoBounds=logo==null?null:visibleLogoBounds(logo);
        if(logoBounds!=null){
            RectF slot=new RectF(SAFE_LEFT,SAFE_BOTTOM-176,
                    SAFE_LEFT+Math.min(maxWidth,590),SAFE_BOTTOM);
            float scale=Math.min(slot.width()/logoBounds.width(),slot.height()/logoBounds.height());
            float w=logoBounds.width()*scale,h=logoBounds.height()*scale;
            paint.setColor(Color.WHITE);
            canvas.drawBitmap(logo,logoBounds,new RectF(slot.left,slot.bottom-h,slot.left+w,slot.bottom),paint);
        }else{
            paint.setColor(Color.WHITE);paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
            String clean=title==null?"":title.trim().replaceAll("\\s+"," ");
            if(clean.isEmpty())clean="Auras Orbit";
            android.text.StaticLayout layout=null;
            for(int size=80;size>=52;size-=4){
                paint.setTextSize(size);
                android.text.TextPaint tp=new android.text.TextPaint(paint);
                layout=android.text.StaticLayout.Builder.obtain(clean,0,clean.length(),tp,(int)maxWidth)
                    .setMaxLines(3).setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .setIncludePad(false).setLineSpacing(1,1).build();
                if(layout.getEllipsisCount(layout.getLineCount()-1)==0)break;
            }
            float baseline=SAFE_BOTTOM-(episode==null||episode.isEmpty()?0:48);
            canvas.save();canvas.translate(SAFE_LEFT,baseline-layout.getHeight());layout.draw(canvas);canvas.restore();
            if(episode!=null&&!episode.isEmpty()){
                paint.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));paint.setTextSize(36);
                canvas.drawText(android.text.TextUtils.ellipsize(episode,new android.text.TextPaint(paint),maxWidth,android.text.TextUtils.TruncateAt.END).toString(),SAFE_LEFT,SAFE_BOTTOM,paint);
            }
        }
        return out;
    }
    private static float titleRegionLuminance(Bitmap b){
        float sum=0;int n=0;
        for(int y=420;y<=640;y+=44)for(int x=SAFE_LEFT;x<=760;x+=58){
            int color=b.getPixel(x,y);
            sum+=(0.2126f*Color.red(color)+0.7152f*Color.green(color)+0.0722f*Color.blue(color))/255f;
            n++;
        }
        return n==0?0:sum/n;
    }
    private static Rect visibleLogoBounds(Bitmap b){
        int w=b.getWidth(),h=b.getHeight();
        if(w<=0||h<=0)return null;
        int left=w,top=h,right=-1,bottom=-1;
        int[] row=new int[w];
        for(int y=0;y<h;y++){
            b.getPixels(row,0,w,0,y,w,1);
            for(int x=0;x<w;x++)if(Color.alpha(row[x])>24){
                left=Math.min(left,x);right=Math.max(right,x);
                top=Math.min(top,y);bottom=Math.max(bottom,y);
            }
        }
        return right<left||bottom<top?null:new Rect(left,top,right+1,bottom+1);
    }
    private static void drawCover(Canvas c,Bitmap b,RectF slot,Paint p){
        float scale=Math.max(slot.width()/b.getWidth(),slot.height()/b.getHeight());
        float w=b.getWidth()*scale,h=b.getHeight()*scale;
        c.save();c.clipRect(slot);p.setColor(Color.WHITE);
        c.drawBitmap(b,null,new RectF(slot.centerX()-w/2,slot.centerY()-h/2,slot.centerX()+w/2,slot.centerY()+h/2),p);c.restore();
    }
    private static void drawFit(Canvas c,Bitmap b,RectF slot,Paint p){
        float scale=Math.min(slot.width()/b.getWidth(),slot.height()/b.getHeight());
        float w=b.getWidth()*scale,h=b.getHeight()*scale;p.setColor(Color.WHITE);
        c.drawBitmap(b,null,new RectF(slot.left,slot.bottom-h,slot.left+w,slot.bottom),p);
    }
}
