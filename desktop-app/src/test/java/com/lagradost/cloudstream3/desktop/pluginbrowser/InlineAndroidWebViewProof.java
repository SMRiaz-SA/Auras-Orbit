package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.content.Context;
import android.graphics.Bitmap;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.nio.file.*;
import java.util.Comparator;
import java.util.concurrent.*;

public final class InlineAndroidWebViewProof {
    private static void equal(Object expected,Object actual) {
        if(!java.util.Objects.equals(expected,actual)) throw new AssertionError("Expected "+expected+", got "+actual);
    }
    private static void unsupported(Runnable call) {
        try { call.run(); throw new AssertionError("Unsupported call accepted"); }
        catch (UnsupportedOperationException expected) {}
    }
    private static String next(BlockingQueue<String> events) throws Exception {
        String event=events.poll(40,TimeUnit.SECONDS);
        if(event==null)throw new AssertionError("Callback deadline");
        return event;
    }
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("orbit-android-webview-proof-");
        Path work=Files.createDirectory(root.resolve("browser"));
        ExecutorService dispatch=Executors.newSingleThreadExecutor(r->new Thread(r,"fixture-callback"));
        BlockingQueue<String> events=new LinkedBlockingQueue<>();
        InlineAndroidWebView view=null;
        try {
            Context context=new Context(root.resolve("context").toFile());
            view=new InlineAndroidWebView(context,new InlineBrowserSession(Path.of(args[0]),work),dispatch,
                (operation,failure)->events.add("error:"+operation+":"+Thread.currentThread().getName()));
            final InlineAndroidWebView v=view;
            equal(context,v.getContext());
            equal(v.getSettings(),v.getSettings());
            equal(false,v.getSettings().getJavaScriptEnabled());
            v.setWebViewClient(new WebViewClient(){
                @Override public void onPageStarted(WebView web,String url,Bitmap icon){
                    events.add("start:"+url+":"+Thread.currentThread().getName());
                }
                @Override public void onPageFinished(WebView web,String url){
                    events.add("finish:"+url+":"+Thread.currentThread().getName());
                }
            });
            String html="<title>Before</title><script>document.title='After';window.answer=42</script>";
            v.loadDataWithBaseURL(null,html,"text/html","UTF-8",null);
            equal("start:about:blank:fixture-callback",next(events));
            equal("finish:about:blank:fixture-callback",next(events));
            equal("Before",v.getTitle());
            equal("about:blank",v.getUrl());
            v.evaluateJavascript("window.answer",result->events.add("unexpected-success"));
            equal("error:evaluate:fixture-callback",next(events));
            v.getSettings().setJavaScriptEnabled(true);
            equal(true,v.getSettings().getJavaScriptEnabled());
            // Enabling after navigation does not claim to enable the old document.
            v.evaluateJavascript("window.answer",result->events.add("unexpected-success"));
            equal("error:evaluate:fixture-callback",next(events));
            v.loadDataWithBaseURL("about:blank",html,null,null,"about:blank");
            v.evaluateJavascript("window.answer",result->events.add("result:"+result+":"+Thread.currentThread().getName()));
            equal("start:about:blank:fixture-callback",next(events));
            equal("finish:about:blank:fixture-callback",next(events));
            equal("result:42:fixture-callback",next(events));
            equal("After",v.getTitle());
            // A new document must honor a transition back to disabled scripts.
            v.getSettings().setJavaScriptEnabled(false);
            v.loadDataWithBaseURL(null,html,"text/html","UTF-8",null);
            equal("start:about:blank:fixture-callback",next(events));
            equal("finish:about:blank:fixture-callback",next(events));
            equal("Before",v.getTitle());
            unsupported(()->v.loadDataWithBaseURL("https://fixture.invalid/",html,"text/html","UTF-8",null));
            unsupported(()->v.loadDataWithBaseURL(null,html,"text/plain","UTF-8",null));
            unsupported(()->v.loadDataWithBaseURL(null,html,"text/html","base64",null));
            unsupported(()->v.addJavascriptInterface(new Object(),"fixture"));
            unsupported(()->v.getSettings().setAllowFileAccess(true));
            unsupported(()->v.getSettings().setDomStorageEnabled(true));
            unsupported(()->v.loadUrl("https://fixture.invalid/"));
            v.destroy();
            v.destroy();
            v.whenClosed().toCompletableFuture().get(45,TimeUnit.SECONDS);
            try { v.evaluateJavascript("42",null); throw new AssertionError("Destroyed WebView accepted a request"); }
            catch (IllegalStateException expected) {}
            try(var files=Files.list(work)){if(files.findAny().isPresent())throw new AssertionError("Browser profile not cleaned");}
            if(!events.isEmpty())throw new AssertionError("Unexpected callbacks: "+events);
            // A callback queued before destroy must not be delivered afterward.
            BlockingQueue<Runnable> pending = new LinkedBlockingQueue<>();
            java.util.concurrent.atomic.AtomicInteger delivered = new java.util.concurrent.atomic.AtomicInteger();
            InlineAndroidWebView deferred = new InlineAndroidWebView(context,
                new InlineBrowserSession(Path.of(args[0]),work),pending::add,
                (operation,failure)->delivered.incrementAndGet());
            try {
                deferred.setWebViewClient(new WebViewClient(){
                    @Override public void onPageStarted(WebView web,String url,Bitmap icon){delivered.incrementAndGet();}
                    @Override public void onPageFinished(WebView web,String url){delivered.incrementAndGet();}
                });
                deferred.loadDataWithBaseURL(null,"<title>Deferred</title>","text/html","UTF-8",null);
                Runnable start = pending.poll(40,TimeUnit.SECONDS);
                Runnable finish = pending.poll(40,TimeUnit.SECONDS);
                if(start==null || finish==null)throw new AssertionError("Callbacks not queued");
                deferred.destroy();
                deferred.whenClosed().toCompletableFuture().get(45,TimeUnit.SECONDS);
                start.run();finish.run();
                equal(0,delivered.get());
            } finally {deferred.destroy();deferred.whenClosed().toCompletableFuture().get(45,TimeUnit.SECONDS);}

            // A dead browser session must report a failed load, never a success.
            InlineBrowserSession dead = new InlineBrowserSession(Path.of(args[0]),work);
            dead.close();
            InlineAndroidWebView failed = new InlineAndroidWebView(context,dead,dispatch,
                (operation,failure)->events.add("error:"+operation));
            try {
                failed.setWebViewClient(new WebViewClient(){
                    @Override public void onPageStarted(WebView web,String url,Bitmap icon){events.add("start");}
                    @Override public void onPageFinished(WebView web,String url){events.add("unexpected-finish");}
                });
                failed.loadDataWithBaseURL(null,"<title>Never loaded</title>","text/html","UTF-8",null);
                equal("start",next(events));
                equal("error:load",next(events));
                equal(null,failed.getTitle());
                equal(null,failed.getUrl());
            } finally {failed.destroy();failed.whenClosed().toCompletableFuture().get(45,TimeUnit.SECONDS);}
            try(var files=Files.list(work)){if(files.findAny().isPresent())throw new AssertionError("Browser profile not cleaned");}
            System.out.println("ANDROID_INLINE_WEBVIEW_ADAPTER_PROOF_PASSED");
        } finally {
            if(view!=null){view.destroy();view.whenClosed().toCompletableFuture().get(45,TimeUnit.SECONDS);}
            dispatch.shutdownNow();
            try(var files=Files.walk(root)){
                for(Path path:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
}
