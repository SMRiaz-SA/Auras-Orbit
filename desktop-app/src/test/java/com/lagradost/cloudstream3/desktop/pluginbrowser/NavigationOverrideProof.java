package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.webkit.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class NavigationOverrideProof {
    static void equal(Object wanted,Object actual){
        if(!Objects.equals(wanted,actual))throw new AssertionError("Expected "+wanted+", got "+actual);
    }
    static void verify(Path binaries)throws Exception{
        Path root=Files.createTempDirectory("orbit-override-proof-"),work=Files.createDirectory(root.resolve("work"));
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var callbacks=Executors.newSingleThreadExecutor(r->new Thread(r,"override-owner"));
        var executor=Executors.newCachedThreadPool();
        server.setExecutor(executor);
        AtomicInteger blocked=new AtomicInteger(),allowed=new AtomicInteger();
        server.createContext("/start",e->html(e,"<title>Original</title><a href='/blocked' id='link'>Blocked</a>"));
        server.createContext("/blocked",e->{blocked.incrementAndGet();html(e,"<title>Blocked endpoint</title>");});
        server.createContext("/allowed",e->{allowed.incrementAndGet();html(e,"<title>Allowed</title>");});
        server.start();String origin="http://127.0.0.1:"+server.getAddress().getPort();
        var events=new LinkedBlockingQueue<String>();
        var decisions=new LinkedBlockingQueue<String>();
        try(var scope=new InlineWebViewWorkerScope(()->new InlineBrowserSession(binaries,work,true),
                root.resolve("context"),callbacks,(op,error)->events.add("error:"+op+":"+error))){
            WebView view=new WebView(scope.context());
            view.getSettings().setJavaScriptEnabled(true);
            view.setWebViewClient(new WebViewClient(){
                @Override public void onPageFinished(WebView v,String url){events.add("finish:"+url);}
                @Override public void onReceivedError(WebView v,WebResourceRequest request,WebResourceError error){
                    equal("override-owner",Thread.currentThread().getName());
                    equal(true,request.isForMainFrame());equal("GET",request.getMethod());
                    events.add("web-error:"+error.getErrorCode()+":"+request.getUrl());
                }
                @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest request){
                    equal("override-owner",Thread.currentThread().getName());
                    equal(true,request.isForMainFrame());equal("GET",request.getMethod());
                    String url=request.getUrl().toString();
                    decisions.add(url);
                    return url.endsWith("/blocked");
                }
            });
            try{
                view.loadUrl(origin+"/start");
                equal("finish:"+origin+"/start",events.poll(45,TimeUnit.SECONDS));
                equal(null,decisions.poll(250,TimeUnit.MILLISECONDS));
                view.evaluateJavascript("setTimeout(()=>document.getElementById('link').click(),100);'scheduled'",events::add);
                equal("\"scheduled\"",events.poll(15,TimeUnit.SECONDS));
                equal(origin+"/blocked",decisions.poll(15,TimeUnit.SECONDS));
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
                while(!Objects.equals(view.getUrl(),origin+"/start")&&System.nanoTime()<deadline)Thread.sleep(25);
                equal(origin+"/start",view.getUrl());equal("Original",view.getTitle());equal(0,blocked.get());
                view.evaluateJavascript("setTimeout(()=>location.href='/allowed',100);'scheduled'",events::add);
                equal("\"scheduled\"",events.poll(15,TimeUnit.SECONDS));
                equal(origin+"/allowed",decisions.poll(15,TimeUnit.SECONDS));
                equal("finish:"+origin+"/allowed",events.poll(30,TimeUnit.SECONDS));
                equal(1,allowed.get());equal(0,blocked.get());
                System.out.println("NATIVE_NAVIGATION_OVERRIDE_PASSED");
                int closedPort;
                try(var socket=new java.net.ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){closedPort=socket.getLocalPort();}
                String unavailable="http://127.0.0.1:"+closedPort+"/unavailable";
                view.loadUrl(unavailable);
                String failure=events.poll(45,TimeUnit.SECONDS);
                if(failure==null||!failure.startsWith("web-error:")||!failure.endsWith(":"+unavailable))
                    throw new AssertionError("Native error callback absent: "+failure);
                String next=events.poll(15,TimeUnit.SECONDS);
                if(next==null||!next.startsWith("error:load:"))throw new AssertionError("Expected existing operation failure diagnostic");
                System.out.println("NATIVE_NAVIGATION_ERROR_CALLBACK_PASSED");
            }finally{view.destroy();}
        }finally{
            server.stop(0);executor.shutdownNow();callbacks.shutdownNow();
            try(var paths=Files.walk(root)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
        }
    }
    private static void html(com.sun.net.httpserver.HttpExchange e,String value)throws java.io.IOException{
        byte[] data=value.getBytes(StandardCharsets.UTF_8);
        e.getResponseHeaders().set("Content-Type","text/html");
        e.getResponseHeaders().set("Cache-Control","no-store");
        e.sendResponseHeaders(200,data.length);try(var out=e.getResponseBody()){out.write(data);}
    }
    public static void main(String[] args)throws Exception{verify(Path.of(args[0]));}
}
