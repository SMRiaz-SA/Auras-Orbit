package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.webkit.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class BrowserSettingsProof {
    private static void equal(Object expected,Object actual){
        if(!Objects.equals(expected,actual))throw new AssertionError("Expected "+expected+", got "+actual);
    }
    private static void respond(com.sun.net.httpserver.HttpExchange e,String type,byte[] data,String cache)throws java.io.IOException{
        e.getResponseHeaders().set("Content-Type",type);
        e.getResponseHeaders().set("Cache-Control",cache);
        e.sendResponseHeaders(200,data.length);
        try(var out=e.getResponseBody()){out.write(data);}
    }
    public static void main(String[] args)throws Exception{verify(Path.of(args[0]));}
    static void verify(Path binaries)throws Exception{
        Path root=Files.createTempDirectory("orbit-settings-proof-"),work=Files.createDirectory(root.resolve("work"));
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        ExecutorService callbacks=Executors.newSingleThreadExecutor(),http=Executors.newCachedThreadPool();
        server.setExecutor(http);
        var events=new LinkedBlockingQueue<String>();
        var scriptRequests=new AtomicInteger();
        server.createContext("/cachepage",e->respond(e,"text/html",
                "<title>Start</title><script src='/cached.js'></script>".getBytes(StandardCharsets.UTF_8),"no-store"));
        server.createContext("/cached.js",e->respond(e,"application/javascript",
                ("document.title='Cache "+scriptRequests.incrementAndGet()+"'").getBytes(StandardCharsets.UTF_8),"public, max-age=3600"));
        server.start();String origin="http://127.0.0.1:"+server.getAddress().getPort();
        try(var scope=new InlineWebViewWorkerScope(()->new InlineBrowserSession(binaries,work,true),
                root.resolve("context"),callbacks,(op,error)->events.add("error:"+op+":"+error))){
            WebView view=new WebView(scope.context());
            view.getSettings().setJavaScriptEnabled(true);
            view.setWebViewClient(new WebViewClient(){
                @Override public void onPageFinished(WebView v,String url){events.add("finish:"+url);}
            });
            try{
                var settings=view.getSettings();
                equal(WebSettings.LOAD_DEFAULT,settings.getCacheMode());
                load(view,events,origin+"/cachepage?one");equal("Cache 1",view.getTitle());
                load(view,events,origin+"/cachepage?two");equal("Cache 1",view.getTitle());
                settings.setCacheMode(WebSettings.LOAD_NO_CACHE);equal(WebSettings.LOAD_NO_CACHE,settings.getCacheMode());
                load(view,events,origin+"/cachepage?three");equal("Cache 2",view.getTitle());
                load(view,events,origin+"/cachepage?four");equal("Cache 3",view.getTitle());
                settings.setCacheMode(WebSettings.LOAD_DEFAULT);view.clearCache(true);
                load(view,events,origin+"/cachepage?five");equal("Cache 4",view.getTitle());
                equal(4,scriptRequests.get());
                settings.setAllowFileAccess(false);equal(false,settings.getAllowFileAccess());
                settings.setAllowContentAccess(false);equal(false,settings.getAllowContentAccess());
                settings.setSupportMultipleWindows(false);equal(false,settings.supportMultipleWindows());
                settings.setJavaScriptCanOpenWindowsAutomatically(false);equal(false,settings.getJavaScriptCanOpenWindowsAutomatically());
                try{settings.setBlockNetworkImage(true);throw new AssertionError("Unsupported image block claimed success");}
                catch(UnsupportedOperationException expected){}
                try{settings.setLoadsImagesAutomatically(false);throw new AssertionError("Unsupported all-image block claimed success");}
                catch(UnsupportedOperationException expected){}
                try{view.clearCache(false);throw new AssertionError("Unsupported memory-only cache clear claimed success");}
                catch(UnsupportedOperationException expected){}
                System.out.println("NATIVE_CACHE_POLICY_PASSED");
            }finally{view.destroy();}
        }finally{
            server.stop(0);http.shutdownNow();callbacks.shutdownNow();
            try(var paths=Files.walk(root)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
        }
    }
    private static void load(WebView v,BlockingQueue<String> q,String url)throws Exception{
        v.loadUrl(url);equal("finish:"+url,q.poll(45,TimeUnit.SECONDS));
    }
}
