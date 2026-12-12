package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.webkit.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class WebResourceInterceptionProof {
    static String next(BlockingQueue<String> q)throws Exception{
        String item=q.poll(45,TimeUnit.SECONDS);
        if(item==null)throw new AssertionError("Callback deadline");
        return item;
    }
    static void equal(Object a,Object b){
        if(!Objects.equals(a,b))throw new AssertionError("Expected "+a+" got "+b);
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("orbit-interception-proof-");
        Path work=Files.createDirectory(root.resolve("browser"));
        ExecutorService callbacks=Executors.newSingleThreadExecutor();
        BlockingQueue<String> events=new LinkedBlockingQueue<>();
        HttpServer http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicInteger interceptedNetwork=new AtomicInteger(), passedNetwork=new AtomicInteger();
        AtomicBoolean streamClosed=new AtomicBoolean();
        AtomicBoolean badStreamClosed=new AtomicBoolean();
        CountDownLatch slowReadStarted=new CountDownLatch(1), slowStreamClosed=new CountDownLatch(1);
        http.createContext("/page",e->{
            byte[] bytes="<title>Intercept fixture</title>".getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type","text/html");
            e.sendResponseHeaders(200,bytes.length);
            try(var out=e.getResponseBody()){out.write(bytes);}
        });
        http.createContext("/replace",e->{interceptedNetwork.incrementAndGet();e.sendResponseHeaders(500,-1);e.close();});
        http.createContext("/pass",e->{
            passedNetwork.incrementAndGet();
            byte[] bytes="network".getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200,bytes.length);
            try(var out=e.getResponseBody()){out.write(bytes);}
        });
        http.start();
        String origin="http://127.0.0.1:"+http.getAddress().getPort();
        byte[] replacement=new byte[400*1024];
        replacement[0]=23;replacement[replacement.length-1]=(byte)255;
        try(var scope=new InlineWebViewWorkerScope(
                ()->new InlineBrowserSession(Path.of(args[0]),work,true),
                root.resolve("context"),callbacks,(op,err)->events.add("ERROR:"+op+":"+err.getMessage()))){
            WebView view=new WebView(scope.context());
            view.getSettings().setJavaScriptEnabled(true);
            view.setWebViewClient(new WebViewClient(){
                @Override public void onPageFinished(WebView v,String url){events.add("loaded");}
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,String url){
                    if(url.equals(origin+"/broken"))throw new IllegalStateException("fixture response failure");
                    if(url.equals(origin+"/slow")){
                        var stream=new java.io.InputStream(){
                            @Override public int read() throws java.io.IOException {
                                slowReadStarted.countDown();
                                try{
                                    // Exercise close-based cancellation even if the
                                    // plugin stream does not respond to interruption.
                                    while(!slowStreamClosed.await(1,TimeUnit.SECONDS)){}
                                }catch(InterruptedException ignored){
                                    while(slowStreamClosed.getCount()!=0){
                                        try{Thread.sleep(10);}catch(InterruptedException again){}
                                    }
                                }
                                return -1;
                            }
                            @Override public void close(){slowStreamClosed.countDown();}
                        };
                        return new WebResourceResponse("application/octet-stream",null,stream);
                    }
                    if(url.equals(origin+"/invalid-header")){
                        var stream=new java.io.ByteArrayInputStream(replacement){
                            @Override public void close(){badStreamClosed.set(true);}
                        };
                        return new WebResourceResponse("application/octet-stream",null,200,"OK",
                            Map.of("X-Fixture","bad\r\nvalue"),stream);
                    }
                    if(!url.equals(origin+"/replace"))return null;
                    equal(view,v);
                    equal("orbit-web-resource",Thread.currentThread().getName());
                    var stream=new java.io.ByteArrayInputStream(replacement){
                        @Override public void close(){streamClosed.set(true);}
                    };
                    return new WebResourceResponse("application/octet-stream",null,201,"Created",
                        Map.of("X-Fixture","intercepted"),stream);
                }
            });
            view.addJavascriptInterface(new Object(){
                @JavascriptInterface public void report(String result){events.add(result);}
            },"Fixture");
            view.loadUrl(origin+"/page");
            equal("loaded",next(events));
            // Completion occurs asynchronously, with two independent deferred requests.
            view.evaluateJavascript("Promise.all([fetch('/replace'),fetch('/pass')]).then(async ([r,p])=>{let a=new Uint8Array(await r.arrayBuffer());Fixture.report(JSON.stringify([r.status,r.headers.get('X-Fixture'),a.length,a[0],a[a.length-1],await p.text()]))}); 'scheduled'",events::add);
            String first=next(events),second=next(events);
            String scheduled="\"scheduled\"";
            if(first.equals(scheduled))equal("[201,\"intercepted\",409600,23,255,\"network\"]",second);
            else{equal(scheduled,second);equal("[201,\"intercepted\",409600,23,255,\"network\"]",first);}
            equal(0,interceptedNetwork.get());equal(1,passedNetwork.get());equal(true,streamClosed.get());
            // The response body must not remain on disk for the lifetime of a live view.
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            boolean spoolPresent=true;
            while(System.nanoTime()<deadline){
                try(var files=Files.walk(work)){
                    spoolPresent=files.anyMatch(file->file.getFileName().toString().matches("resource-[0-9]+\\.body"));
                }
                if(!spoolPresent)break;
                Thread.sleep(100);
            }
            equal(false,spoolPresent);
            // A failed callback must fail only that request, not the browser.
            view.evaluateJavascript("fetch('/broken').then(r=>Fixture.report('broken:'+r.status)); 'started'",events::add);
            first=next(events);second=next(events);
            if(first.equals("\"started\""))equal("broken:502",second);
            else{equal("broken:502",first);equal("\"started\"",second);}
            view.evaluateJavascript("fetch('/invalid-header').then(r=>Fixture.report('invalid:'+r.status)); 'started'",events::add);
            first=next(events);second=next(events);
            if(first.equals("\"started\""))equal("invalid:502",second);
            else{equal("invalid:502",first);equal("\"started\"",second);}
            equal(true,badStreamClosed.get());
            try(var files=Files.walk(work)){
                equal(false,files.anyMatch(file->file.getFileName().toString().matches("resource-[0-9]+\\.body")));
            }
            view.evaluateJavascript("fetch('/slow').then(r=>Fixture.report('slow:'+r.status)); 'scheduled slow'",events::add);
            equal("\"scheduled slow\"",next(events));
            equal(true,slowReadStarted.await(10,TimeUnit.SECONDS));
            equal("slow:504",next(events));
            equal(true,slowStreamClosed.await(5,TimeUnit.SECONDS));
            view.evaluateJavascript("6*7",events::add);
            equal("42",next(events));
            System.out.println("RESOURCE_FAILURE_ISOLATION_PASSED");
            System.out.println("RESOURCE_TIMEOUT_CANCELLATION_PASSED");
            // Verify the modern Android ABI against actual native requests.
            var requests=new LinkedBlockingQueue<WebResourceRequest>();
            view.setWebViewClient(new WebViewClient(){
                @Override public void onPageFinished(WebView v,String url){events.add("modern-loaded");}
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
                    requests.add(request);
                    if(request.getUrl().toString().equals(origin+"/modern-post"))
                        return new WebResourceResponse("text/plain","UTF-8",
                            new java.io.ByteArrayInputStream("modern".getBytes(StandardCharsets.UTF_8)));
                    return null;
                }
            });
            view.loadUrl(origin+"/page?modern",Map.of("X-Orbit-Request","main"));
            equal("modern-loaded",next(events));
            WebResourceRequest main=requests.poll(10,TimeUnit.SECONDS);
            if(main==null)throw new AssertionError("No modern request");
            equal(origin+"/page?modern",main.getUrl().toString());
            equal("GET",main.getMethod());equal(true,main.isForMainFrame());
            equal(false,main.isRedirect());
            equal("main",main.getRequestHeaders().get("x-orbit-request"));
            view.evaluateJavascript("fetch('/modern-post',{method:'POST',headers:{'X-Orbit-Request':'sub'},body:'data'}).then(r=>r.text()).then(t=>Fixture.report(t));'modern scheduled'",events::add);
            first=next(events);second=next(events);
            if(first.equals("\"modern scheduled\""))equal("modern",second);
            else{equal("modern",first);equal("\"modern scheduled\"",second);}
            WebResourceRequest post=null;
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(System.nanoTime()<until){
                var req=requests.poll(1,TimeUnit.SECONDS);
                if(req!=null&&req.getUrl().toString().endsWith("/modern-post")){post=req;break;}
            }
            if(post==null)throw new AssertionError("No modern POST");
            equal("POST",post.getMethod());equal(false,post.isForMainFrame());
            equal("sub",post.getRequestHeaders().get("X-Orbit-Request"));
            try{post.getRequestHeaders().put("X-Bad","bad");throw new AssertionError("Mutable native request");}
            catch(UnsupportedOperationException expected){}
            System.out.println("MODERN_REQUEST_METADATA_PASSED");

            System.out.println("WEB_RESOURCE_INTERCEPTION_PROOF_PASSED");
        }finally{
            http.stop(0);callbacks.shutdownNow();
            try(var files=Files.walk(root)){for(Path f:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(f);}
        }
    }
}
