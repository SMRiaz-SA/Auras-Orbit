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
    private static final long RETRY_MS=5*60*1000L;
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
    private static boolean grant(Context c,Uri uri) {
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
    static synchronized void begin(Context c) {
        building.clear();currentKeys.clear();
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
        File output=new File(directory(c),name);
        File marker=new File(directory(c),name+".retry");
        boolean refresh=marker.isFile() && System.currentTimeMillis()-marker.lastModified()>=RETRY_MS;
        if(output.isFile() && !refresh){
            Uri u=versionedUri(c,output);
            if(grant(c,u)){
                displayed.put(key,name);
                return u.toString();
            }
        }
        if(!queued.contains(name) && queued.size()<26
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
    static synchronized void end(Context c) {
        active.clear();active.addAll(building);
        displayed.keySet().retainAll(currentKeys);
        android.content.SharedPreferences.Editor editor=c.getSharedPreferences(
                "orbit_tv_home_displayed",Context.MODE_PRIVATE).edit().clear();
        for(Map.Entry<String,String> e:displayed.entrySet())editor.putString(e.getKey(),e.getValue());
        editor.apply();
        for(Uri stale:grantsToRevoke){
            try{c.revokeUriPermission(stale,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(RuntimeException ignored){}
        }
        grantsToRevoke.clear();
        retryAfter.keySet().retainAll(active);
        File[] files=directory(c).listFiles();
        if(files==null)return;
        for(File f:files)if(f.getName().matches("[0-9a-f]{64}\\.jpg")&&!active.contains(f.getName())){
            try{
                c.revokeUriPermission(versionedUri(c,f),Intent.FLAG_GRANT_READ_URI_PERMISSION);
                c.revokeUriPermission(uri(c,f),Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            catch(RuntimeException ignored){}
            f.delete();
            new File(directory(c),f.getName()+".retry").delete();
        }
    }
    private static synchronized boolean wanted(String name){return active.contains(name)||building.contains(name);}
    private static boolean publicArtwork(String value){
        return value!=null && value.startsWith("https://image.tmdb.org/") && !safeReference(value).isEmpty();
    }
    private static Bitmap load(Context c,String profile,String provider,String raw,boolean logo) {
        if(raw==null||raw.isEmpty())return null;
        File f=source(c,profile,provider,raw);
        byte[] bytes=ArtworkRepository.readBoundedFile(f);
        if(bytes==null && !safeReference(raw).isEmpty()
                && raw.startsWith("https://image.tmdb.org/")){
            try {
                // The existing repository validates the public TMDB origin and bounds downloads.
                ArtworkRepository.Candidate candidate=ArtworkRepository.Candidate.tmdb(
                    ArtworkRepository.Role.BACKDROP,provider,raw);
                bytes=ArtworkRepository.fetch(candidate,3500,null);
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
            if(!wanted(name))return;
            art=load(c,profile,provider,still,false);
            incomplete=art==null && publicArtwork(still);
            if(art==null){
                art=load(c,profile,provider,backdrop,false);
                incomplete|=art==null && publicArtwork(backdrop);
            }
            if(art==null){
                art=load(c,profile,provider,poster,false);
                incomplete|=art==null && publicArtwork(poster);
            }
            if(!wanted(name))return;
            if(episode==null||episode.isEmpty()){
                mark=load(c,profile,provider,logo,true);
                incomplete|=mark==null && publicArtwork(logo);
            }
            result=compose(art,mark,title,episode);
            temp=File.createTempFile("render-",".tmp",directory(c));
            try(OutputStream os=new FileOutputStream(temp)){
                if(!result.compress(Bitmap.CompressFormat.JPEG,88,os))return;
            }
            synchronized(TvHomeArtwork.class){
                if(wanted(name)){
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
            synchronized(TvHomeArtwork.class){
                queued.remove(name);
                if(!published&&wanted(name))retryAfter.put(name,android.os.SystemClock.elapsedRealtime()+60000L);
            }
            if(published)TvHomeIntegration.schedule(c);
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
