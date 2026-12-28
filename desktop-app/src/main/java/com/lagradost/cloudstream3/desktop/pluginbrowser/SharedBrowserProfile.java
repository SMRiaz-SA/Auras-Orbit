package com.lagradost.cloudstream3.desktop.pluginbrowser;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * One persistent browser data folder per explicitly provisioned worker identity.
 * All views must belong to the same outer Windows worker job; individual view
 * closure never terminates the shared browser process.
 */
final class SharedBrowserProfile implements AutoCloseable {
    private final Path binaries, work;
    private Path profile;
    private final Path appData, archive;
    private FileChannel leaseChannel;
    private FileLock lease;
    private final Set<ProcessHandle> browsers=new HashSet<>();
    private boolean closed;
    private InlineBrowserSession cookieController;

    SharedBrowserProfile(Path binaries,Path work,Path profile) {
        this.binaries=binaries;this.work=work;this.profile=profile;
        this.appData=null;this.archive=null;
    }
    SharedBrowserProfile(Path binaries,Path work,Path appData,Path archive) {
        this.binaries=binaries;this.work=work;this.appData=appData;this.archive=archive;
    }
    synchronized InlineBrowserSession existingCookieController()throws IOException{
        if(closed)throw new IOException("Browser profile owner closed");
        if(profile==null)profile=appData.resolve("plugin-browser-profiles").resolve(BrowserWorkerRuntime.profileIdentity(archive));
        if(lease==null&&!Files.exists(profile))return null;
        return cookieController();
    }
    synchronized InlineBrowserSession open() throws IOException {
        if(closed)throw new IOException("Browser profile owner closed");
        if(lease==null){
            if(profile==null)profile=appData.resolve("plugin-browser-profiles").resolve(BrowserWorkerRuntime.profileIdentity(archive));
            Files.createDirectories(profile);
            Path lockPath=profile.resolve(".orbit-owner.lock");
            leaseChannel=FileChannel.open(lockPath,StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            try{
                lease=leaseChannel.tryLock();
                if(lease==null)throw new IOException("Browser profile already has an active worker owner");
            }catch(IOException|RuntimeException failure){
                leaseChannel.close();leaseChannel=null;throw failure;
            }
        }
        InlineBrowserSession session=new InlineBrowserSession(binaries,work,true,profile.toRealPath());
        try {
            ProcessHandle browser=session.browserProcess();
            browsers.add(browser);
            return session;
        } catch(IOException|RuntimeException failure){session.close();throw failure;}
    }
    // A non-navigating controller avoids reentering the view whose callback
    // requested a cookie operation. It is created only on explicit cookie use.
    synchronized InlineBrowserSession cookieController() throws IOException {
        if(closed)throw new IOException("Browser profile owner closed");
        if(cookieController==null||!cookieController.isOpen()){
            if(cookieController!=null)cookieController.close();
            cookieController=open();
        }
        return cookieController;
    }
    @Override public synchronized void close() throws IOException {
        if(closed)return;
        closed=true;
        try{
            if(cookieController!=null)cookieController.close();
            // Scope must have closed all its native controllers first. Wait
            // for native Chromium to finish normal persistent profile writes.
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
            for(ProcessHandle browser:browsers){
                if(browser.isAlive()){
                    long remaining=deadline-System.nanoTime();
                    if(remaining<=0)throw new IOException("Browser profile shutdown deadline");
                    try{browser.onExit().get(remaining,TimeUnit.NANOSECONDS);}
                    catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("Profile shutdown interrupted",e);}
                    catch(ExecutionException|TimeoutException e){throw new IOException("Browser profile shutdown incomplete",e);}
                }
            }
        }finally{
            if(lease!=null)lease.release();
            if(leaseChannel!=null)leaseChannel.close();
        }
    }
}
